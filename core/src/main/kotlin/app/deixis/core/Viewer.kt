package app.deixis.core

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Что получает браузер зрителя: только то, что видит зал. Ошибки и служебные сведения сюда не попадают. */
@Serializable
data class ViewerState(
    val content: Content?,
    val mode: Mode,
    val video: VideoState?,
    /** Следующий слайд — только экрану в браузере (`screen=1`) для вида «Сцена». */
    val next: Content? = null,
    /** Когда начался показ, по часам приёмника: таймер на виде «Сцена». */
    val startedAt: Long? = null,
    /** Часы приёмника в момент отправки: браузер поправляет по ним свои. */
    val now: Long? = null,
    /** Слой поверх показа: и зрителям, и экрану в браузере. */
    val overlays: Overlays = Overlays(),
    /** Вид заставки «Логотип». */
    val logo: LogoStyle = LogoStyle.WORDMARK,
    /** Своя картинка на «Логотипе»: страница берёт её как /view/file/хэш. */
    val logoImage: FileRef? = null,
    /**
     * Отпечаток страницы книги на экране: по нему браузер просит картинку `/view/book/{bookRev}`. Пусто — страницы книги
     * нет или платформа не умеет её рисовать в картинку (браузер пишет «смотрите на экране зала»). Указка в него не входит.
     */
    val bookRev: String = "",
)

/**
 * Что из содержимого уходит браузеру зрителя. Команды рисования страницы книги и тексты вопроса игры до зрителей не
 * доходят: страницу книги приёмник рисует сам в картинку (`/view/book/{rev}`, см. [BookRenderer]), вопрос браузер не
 * показывает («смотрите на экране зала»). Указка, двигающаяся до 30 раз в секунду, зрителей не будит (её нет в [bookRev]),
 * а ответы игры не покидают зал.
 */
internal fun Content?.forViewer(): Content? = when (this) {
    is BookContent -> BookContent(ops = emptyList(), ratio = ratio, dark = dark, title = title)
    is QuizContent -> QuizContent(index = 0, total = 0, text = "", options = emptyList())
    else -> this
}

/** Рисует страницу книги в PNG шириной не больше [maxWidth] (высота — по пропорциям страницы). Платформа задаёт в [BookImages]. */
fun interface BookRenderer {
    fun render(book: BookContent, maxWidth: Int): ByteArray
}

/** Рисующий страницы книги для браузеров зрителей. Нет — страницы книги зрителям не рисуются. */
object BookImages {
    @Volatile var renderer: BookRenderer? = null
}

/**
 * Отпечаток страницы книги без указки: одинаковый, пока меняется только указка. 64 бита из двух сверток по командам
 * рисования, пропорций и темы; по нему кэшируется картинка и проверяется, что браузер просит ту страницу, что сейчас в зале.
 */
internal fun bookRev(b: BookContent): String {
    var h1 = 1L
    var h2 = 1125899906842597L
    for (op in b.ops) {
        if (op is app.deixis.core.book.OpRect && (op.role == "pointer" || op.role == "pointerHalo")) continue
        val h = op.hashCode()
        h1 = 31 * h1 + h
        h2 = 1_000_003L * h2 xor h.toLong()
    }
    h1 = 31 * h1 + b.ratio.toBits()
    h2 = 1_000_003L * h2 xor (if (b.dark) 1L else 0L)
    return java.lang.Long.toHexString(h1) + java.lang.Long.toHexString(h2)
}

/** Экрану в браузере следующий слайд отдаётся только с локального адреса или по ключу оператора (`t=`), не по ключу зрителей. */
internal fun screenNextAllowed(loopback: Boolean, operatorToken: Boolean): Boolean = loopback || operatorToken

/** Код закрытия WebSocket, если ключ в ссылке неверный или устарел. */
const val VIEW_BAD_KEY: Short = 4001

/** Сигнал «связь жива» раз в 2 секунды: браузер переподключается, если его нет 6 секунд. */
internal const val VIEW_TICK_MS = 2_000L
const val VIEW_TICK = """{"tick":1}"""

/**
 * Сколько зрителей одновременно получают видеофайл. Каждый тянет поток с приёмника по Wi-Fi;
 * без предела полсотни телефонов забьют сеть. Остальные видят «Видео идёт на основном экране».
 */
const val MAX_VIDEO_STREAMS = 20

/** Сколько кадров трансляции экрана может быть в пути к браузеру без подтверждения (около трети секунды). */
internal const val VIEW_STREAM_WINDOW = 10

/**
 * Страница для зрителей: любой телефон в той же сети открывает ссылку из QR-кода
 * и смотрит показ в браузере без установки приложения. Только просмотр.
 */
internal fun Route.viewerRoutes(core: ReceiverCore) {
    val videoStreams = java.util.concurrent.atomic.AtomicInteger()
    // Картинки страниц и уменьшенные фото для зрителей. Свой кэш: зал и пульт им не пользуются, зрители не вытесняют зал.
    val pages = object : LinkedHashMap<String, ViewerImage>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ViewerImage>?) = size > VIEW_IMAGE_CACHE
    }
    // Один рендер на ключ: сорок телефонов, открывших одну страницу, ждут один и тот же результат.
    val inflight = HashMap<String, Deferred<ViewerImage?>>()
    val renderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val renderSlots = Semaphore(VIEW_RENDERS)
    suspend fun image(key: String, make: () -> ViewerImage?): ViewerImage? {
        synchronized(pages) { pages[key] }?.let { return it }
        val job = synchronized(inflight) {
            inflight.getOrPut(key) {
                renderScope.async {
                    try {
                        renderSlots.withPermit { make() }?.also { r -> synchronized(pages) { pages[key] = r } }
                    } finally {
                        synchronized(inflight) { inflight.remove(key) }
                    }
                }
            }
        }
        return job.await()
    }

    // `?screen=1` — та же страница в роли экрана вывода (телевизор с браузером, ноутбук, планшет).
    get("/view") {
        call.response.header("Cache-Control", "no-store")
        call.respondText(resource("/web/view.html").decodeToString(), ContentType.Text.Html)
    }
    get("/view/assets/{name}") {
        val name = call.parameters["name"].orEmpty()
        val type = when {
            name.endsWith(".ttf") -> ContentType("font", "ttf")
            else -> return@get call.respondText("", status = HttpStatusCode.NotFound)
        }
        if (name !in ASSETS) return@get call.respondText("", status = HttpStatusCode.NotFound)
        call.response.header("Cache-Control", "public, max-age=86400")
        call.respondBytes(resource("/web/$name"), type)
    }

    webSocket("/view/ws") {
        if (!viewKeyOk(call.request.queryParameters["k"], core.viewKey)) {
            close(CloseReason(VIEW_BAD_KEY, "bad key"))
            return@webSocket
        }
        maxFrameSize = VIEW_FRAME_BYTES // от браузера зрителя приходят только короткие подтверждения
        // Превью в пульте и экран в браузере (`screen=1`) — не зрители: их не считаем.
        val screen = call.request.queryParameters["screen"] == "1"
        val preview = call.request.queryParameters["preview"] == "1" || screen
        if (!preview) core.viewerJoined()
        val withNext = screen && screenNextAllowed(
            call.request.local.remoteAddress in VIEW_LOOPBACK,
            call.request.queryParameters["t"].let { tk -> tk != null && core.pairing.isValid(tk) && !core.pairing.isGuest(tk) },
        )
        val updates = launch {
            core.state
                .map { ViewerState(it.content.forViewer(), it.mode, it.video, next = if (withNext) it.next.forViewer() else null, startedAt = core.showStartedAt, overlays = it.overlays, logo = it.logo, logoImage = it.logoImage, bookRev = (it.content as? BookContent)?.takeIf { BookImages.renderer != null }?.let(::bookRev).orEmpty()) }
                .distinctUntilChanged()
                .collect { send(Frame.Text(DeixisJson.encodeToString(ViewerState.serializer(), it.copy(now = System.currentTimeMillis())))) }
        }
        val ticks = launch {
            while (true) {
                kotlinx.coroutines.delay(VIEW_TICK_MS)
                send(Frame.Text(VIEW_TICK))
            }
        }
        try {
            for (frame in incoming) Unit // зритель ничего не отправляет
        } finally {
            ticks.cancel()
            updates.cancel()
            if (!preview) core.viewerLeft()
        }
    }

    // Демонстрация экрана для браузера: фрагментированный MP4, кадр за кадром. Перед каждым новым набором
    // SPS/PPS идёт текстовое сообщение с кодеком и начальный сегмент.
    webSocket("/view/stream") {
        if (!viewKeyOk(call.request.queryParameters["k"], core.viewKey)) {
            close(CloseReason(VIEW_BAD_KEY, "bad key"))
            return@webSocket
        }
        maxFrameSize = VIEW_FRAME_BYTES // от браузера зрителя приходят только короткие подтверждения
        // Браузер подтверждает каждое полученное сообщение. Буферы сети и браузера способны спрятать
        // секунды видео, поэтому отставание считается по неподтверждённым кадрам, а не по скорости отправки.
        val sent = java.util.concurrent.atomic.AtomicLong()
        val acked = java.util.concurrent.atomic.AtomicLong()
        // Зрителей трансляции — не больше MAX_VIEW_STREAMS: у каждого свой упаковщик видео, память не безразмерна.
        if (viewStreams.incrementAndGet() > MAX_VIEW_STREAMS) {
            viewStreams.decrementAndGet()
            close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "too many viewers"))
            return@webSocket
        }
        val acks = launch { for (frame in incoming) if (frame is Frame.Text) acked.incrementAndGet() }
        try {
            fmp4Stream(core,
                onCodec = { send(Frame.Text("""{"codec":"$it"}""")) },
                onData = { sent.incrementAndGet(); send(Frame.Binary(true, it)) },
                canSend = { sent.get() - acked.get() < VIEW_STREAM_WINDOW })
        } finally {
            acks.cancel()
            viewStreams.decrementAndGet()
        }
    }

    // Отдаётся только файл, который сейчас на экране: по ссылке зрителя нельзя скачать остальной кэш.
    get("/view/file/{sha}") {
        val ref = call.currentFile(core) ?: return@get
        val file = core.files.file(ref.sha256) ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        val type = runCatching { ContentType.parse(ref.mime) }.getOrDefault(ContentType.Application.OctetStream)
        // Фото целиком в оригинале (десятки мегабайт) телефонам не нужны: по `w` отдаётся уменьшенная копия с кэшем.
        val want = call.request.queryParameters["w"]?.toIntOrNull()
        if (want != null && type.contentType == "image" && (type.contentSubtype == "jpeg" || type.contentSubtype == "png")) {
            val w = snapViewWidth(want)
            val small = try { image("photo:${ref.sha256}:$w") { ViewerImages.scaledPhoto(file, w, type.contentSubtype == "jpeg") } } catch (e: Exception) { null }
            if (small != null) {
                call.response.header("Cache-Control", "private, max-age=3600")
                return@get call.respondBytes(small.bytes, small.type)
            }
        }
        val isStream = type.contentType == "video" || type.contentType == "audio"
        if (isStream && videoStreams.incrementAndGet() > MAX_VIDEO_STREAMS) {
            videoStreams.decrementAndGet()
            return@get call.respondText("", status = HttpStatusCode.ServiceUnavailable)
        }
        try {
            call.response.header("Cache-Control", "private, max-age=3600")
            call.respond(LocalFileContent(file, type))
        } finally {
            if (isStream) videoStreams.decrementAndGet()
        }
    }

    // Страница учебника картинкой: зал рисует её по командам пульта, браузер зрителя получает ту же страницу готовой.
    // Просить можно только страницу, что сейчас в зале (по отпечатку): ни прежних, ни чужих. Рендеров одновременно не больше
    // VIEW_RENDERS, один рендер на страницу и ширину, готовое — в кэше.
    get("/view/book/{rev}") {
        if (!viewKeyOk(call.request.queryParameters["k"], core.viewKey)) return@get call.respondText("", status = HttpStatusCode.Forbidden)
        val renderer = BookImages.renderer ?: return@get call.respondText("", status = HttpStatusCode.NotImplemented)
        val book = core.state.value.content as? BookContent
        val rev = call.parameters["rev"].orEmpty()
        if (book == null || bookRev(book) != rev) return@get call.respondText("", status = HttpStatusCode.NotFound)
        val width = snapViewWidth(call.request.queryParameters["w"]?.toIntOrNull() ?: 1280)
        val img = try {
            image("book:$rev:$width") { ViewerImages.pageImage(renderer.render(book, width)) }
        } catch (e: Exception) {
            null
        } ?: return@get call.respondText("", status = HttpStatusCode.UnprocessableEntity)
        call.response.header("Cache-Control", "private, max-age=3600")
        call.respondBytes(img.bytes, img.type)
    }

    get("/view/page/{sha}/{page}") {
        val ref = call.currentFile(core) ?: return@get
        val page = call.parameters["page"]?.toIntOrNull() ?: return@get call.respondText("", status = HttpStatusCode.BadRequest)
        // Ширина округляется до нескольких значений: телефоны с разными окнами делят один рендер и один кэш.
        val width = snapViewWidth(call.request.queryParameters["w"]?.toIntOrNull() ?: 1600)
        val renderer = core.pageRenderer ?: return@get call.respondText("", status = HttpStatusCode.NotImplemented)
        val file = core.files.file(ref.sha256) ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        val key = "${ref.sha256}:$page:$width"
        val img = try {
            image(key) { ViewerImages.pageImage(renderer.render(file, page, width)) }
        } catch (e: Exception) {
            null
        } ?: return@get call.respondText("", status = HttpStatusCode.UnprocessableEntity)
        call.response.header("Cache-Control", "private, max-age=3600")
        call.respondBytes(img.bytes, img.type)
    }
}

/**
 * Поток экрана в виде фрагментированного MP4 для одного подписчика. Перед каждым новым набором SPS/PPS
 * вызывается [onCodec] (строка вроде avc1.42E01F) и отдаётся начальный сегмент, затем — по фрагменту на кадр.
 */
internal suspend fun fmp4Stream(
    core: ReceiverCore,
    onCodec: suspend (String) -> Unit,
    onData: suspend (ByteArray) -> Unit,
    /** Закончить поток при смене SPS/PPS (поворот экрана): проигрыватель откроет его заново с новым размером. */
    endOnNewConfig: Boolean = false,
    /** false — подписчик не успевает: кадры выбрасываются до следующего ключевого. */
    canSend: () -> Boolean = { true },
) {
    var skipping = false
    var mux: Fmp4Muxer? = null
    var sentConfig: ByteArray? = null
    core.stream.subscribe().takeWhile { s ->
        !(endOnNewConfig && sentConfig != null && s.key && s.config != null && !s.config.contentEquals(sentConfig))
    }.collect { s ->
        if (skipping && !s.key) return@collect
        if (!canSend()) { skipping = true; return@collect }
        skipping = false
        val cfg = s.config
        if (s.key && cfg != null && !cfg.contentEquals(sentConfig)) {
            val sps = splitNalUnits(cfg).firstOrNull { nalType(it) == NAL_SPS } ?: return@collect
            val screen = core.state.value.content as? ScreenContent
            val (w, h) = avcFrameSize(sps) ?: ((screen?.width ?: 1280) to (screen?.height ?: 720))
            val m = mux?.takeIf { it.width == w && it.height == h } ?: Fmp4Muxer(w, h)
            val init = m.init(cfg) ?: return@collect
            onCodec(avcCodecString(sps))
            onData(init)
            mux = m
            sentConfig = cfg
        }
        mux?.let { onData(it.fragment(s)) }
    }
}

/** Готовая картинка для зрителя: байты и тип. */
internal class ViewerImage(val bytes: ByteArray, val type: ContentType)

/** Записей в кэше картинок зрителей. */
private const val VIEW_IMAGE_CACHE = 16

/** Сколько страниц и фото рисуется для зрителей одновременно: остальные ждут, зал не задыхается. */
private const val VIEW_RENDERS = 2

private val VIEW_WIDTHS = intArrayOf(640, 960, 1280, 1600, 2400)

/** Ближайшая сверху из нескольких ширин: разные телефоны просят одну и ту же картинку. */
internal fun snapViewWidth(w: Int): Int = VIEW_WIDTHS.firstOrNull { it >= w } ?: VIEW_WIDTHS.last()

private val VIEW_LOOPBACK = setOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "localhost")

/**
 * Перекодирование картинок для зрителей. Там, где нет `javax.imageio` (Android), каждая функция возвращает null,
 * и отдаётся то, что есть: PNG страницы или оригинал фото. Любой сбой — тоже null: зрителю лучше большой файл, чем пустой экран.
 */
internal object ViewerImages {
    private const val PAGE_QUALITY = 0.8f
    private const val PHOTO_QUALITY = 0.85f
    /** Меньше этого фото не трогаем: выигрыш не стоит пересжатия. */
    private const val PHOTO_MIN_BYTES = 400_000L
    /** Больше этого (пикселей) не разбираем: на слабом экране это память. */
    private const val PHOTO_MAX_PIXELS = 60_000_000L

    /** PNG страницы → JPEG (~80). Если JPEG вышел не меньше PNG (чертёж, плоская заливка) — остаётся PNG. */
    fun pageImage(png: ByteArray): ViewerImage {
        val jpeg = try { jpegOf(javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(png)), PAGE_QUALITY) } catch (e: Throwable) { null }
        return if (jpeg != null && jpeg.size < png.size) ViewerImage(jpeg, ContentType.Image.JPEG) else ViewerImage(png, ContentType.Image.PNG)
    }

    /** Уменьшенная до [maxSide] по длинной стороне копия фото; null — отдать оригинал. */
    fun scaledPhoto(file: java.io.File, maxSide: Int, isJpeg: Boolean): ViewerImage? = try {
        if (file.length() < PHOTO_MIN_BYTES || (isJpeg && jpegTurned(file))) null else scale(file, maxSide)
    } catch (e: Throwable) { null }

    private fun scale(file: java.io.File, maxSide: Int): ViewerImage? {
        val input = javax.imageio.ImageIO.createImageInputStream(file) ?: return null
        input.use {
            val reader = javax.imageio.ImageIO.getImageReaders(input).takeIf { r -> r.hasNext() }?.next() ?: return null
            try {
                reader.setInput(input, true, true)
                val w = reader.getWidth(0)
                val h = reader.getHeight(0)
                if (maxOf(w, h) <= maxSide || w.toLong() * h > PHOTO_MAX_PIXELS) return null
                val param = reader.defaultReadParam
                val step = maxOf(1, maxOf(w, h) / (maxSide * 2)) // грубое прореживание при чтении: не держим в памяти весь кадр
                if (step > 1) param.setSourceSubsampling(step, step, 0, 0)
                val src = reader.read(0, param)
                if (src.colorModel.hasAlpha()) return null
                val k = maxSide.toDouble() / maxOf(src.width, src.height)
                val dst = if (k >= 1.0) src else {
                    val nw = maxOf(1, (src.width * k).toInt())
                    val nh = maxOf(1, (src.height * k).toInt())
                    java.awt.image.BufferedImage(nw, nh, java.awt.image.BufferedImage.TYPE_INT_RGB).also { out ->
                        val g = out.createGraphics()
                        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                        g.drawImage(src, 0, 0, nw, nh, null)
                        g.dispose()
                    }
                }
                return jpegOf(dst, PHOTO_QUALITY)?.let { ViewerImage(it, ContentType.Image.JPEG) }
            } finally {
                reader.dispose()
            }
        }
    }

    private fun jpegOf(img: java.awt.image.BufferedImage?, quality: Float): ByteArray? {
        if (img == null) return null
        // JPEG без прозрачности: прозрачное — на белом, как на бумаге.
        val rgb = java.awt.image.BufferedImage(img.width, img.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = rgb.createGraphics()
        g.color = java.awt.Color.WHITE
        g.fillRect(0, 0, img.width, img.height)
        g.drawImage(img, 0, 0, null)
        g.dispose()
        val writer = javax.imageio.ImageIO.getImageWritersByFormatName("jpeg").takeIf { it.hasNext() }?.next() ?: return null
        val out = java.io.ByteArrayOutputStream()
        try {
            val param = writer.defaultWriteParam
            param.compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT
            param.compressionQuality = quality
            javax.imageio.ImageIO.createImageOutputStream(out).use { o ->
                writer.output = o
                writer.write(null, javax.imageio.IIOImage(rgb, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        return out.toByteArray()
    }

    /** У JPEG есть метка поворота (EXIF) не «как есть»: браузер её учтёт, а перекодированная копия — нет, поэтому оригинал. */
    private fun jpegTurned(file: java.io.File): Boolean {
        val head = file.inputStream().use { it.readNBytes(JPEG_HEAD) }
        return exifOrientation(head).let { it != null && it != 1 }
    }

    private const val JPEG_HEAD = 65_536

    /** Значение метки Orientation из EXIF в начале JPEG; null — метки нет. */
    internal fun exifOrientation(b: ByteArray): Int? {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 4 <= b.size && b[i] == 0xFF.toByte()) {
            val marker = b[i + 1].toInt() and 0xFF
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (marker == 0xE1 && i + 10 <= b.size && String(b, i + 4, 4, Charsets.ISO_8859_1) == "Exif") {
                val t = i + 10 // начало TIFF-заголовка
                if (t + 8 > b.size) return null
                val big = b[t] == 'M'.code.toByte()
                fun u16(o: Int) = if (big) ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF) else ((b[o + 1].toInt() and 0xFF) shl 8) or (b[o].toInt() and 0xFF)
                fun u32(o: Int) = if (big) (u16(o) shl 16) or u16(o + 2) else (u16(o + 2) shl 16) or u16(o)
                val ifd = t + u32(t + 4)
                if (ifd < t || ifd + 2 > b.size) return null
                val n = u16(ifd)
                for (e in 0 until n) {
                    val o = ifd + 2 + e * 12
                    if (o + 12 > b.size) return null
                    if (u16(o) == 0x0112) return u16(o + 8)
                }
                return null
            }
            if (marker == 0xDA) return null
            i += 2 + len
        }
        return null
    }
}

private val ASSETS = setOf("GFSDidot-Regular.ttf", "NotoSans-SemiBold.ttf")

private suspend fun ApplicationCall.currentFile(core: ReceiverCore): FileRef? {
    if (!viewKeyOk(request.queryParameters["k"], core.viewKey)) {
        respondText("", status = HttpStatusCode.Forbidden)
        return null
    }
    // Файл показа или картинка фона его оформления; для вида «Сцена» — и следующего слайда; логотип слоя;
    // своя картинка «Логотипа».
    val state = core.state.value
    val ref = (state.content?.files.orEmpty() + state.next?.files.orEmpty() + state.overlays.files + listOfNotNull(state.logoImage))
        .firstOrNull { it.sha256 == parameters["sha"] }
    if (ref == null) {
        respondText("", status = HttpStatusCode.NotFound)
        return null
    }
    return ref
}

private fun resource(path: String): ByteArray =
    ReceiverCore::class.java.getResourceAsStream(path)?.use { it.readBytes() } ?: error("Нет ресурса $path")

/** Самый большой кадр от браузера зрителя: ему нечего слать, кроме подтверждений. */
private const val VIEW_FRAME_BYTES = 64L * 1024

private val viewStreams = java.util.concurrent.atomic.AtomicInteger()
private const val MAX_VIEW_STREAMS = 32

/** Ключ зрителей сравнивается за постоянное время: по времени ответа его не подобрать. */
internal fun viewKeyOk(given: String?, key: String): Boolean =
    given != null && java.security.MessageDigest.isEqual(given.toByteArray(), key.toByteArray())
