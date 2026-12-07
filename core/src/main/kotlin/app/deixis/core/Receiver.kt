package app.deixis.core

import app.deixis.core.light.LightInfo
import app.deixis.core.light.LightPut
import app.deixis.diag.Log
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.application.call
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.utils.io.writeFully
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.SecureRandom

/**
 * Логика приёмника без экрана: что показано, какие файлы есть, кто сопряжён.
 * Платформа (Deixis TV, компьютер) рисует [state] и исполняет [videoCommands].
 */
class ReceiverCore(
    val info: ReceiverInfo,
    val files: FileStore,
    val pairing: Pairing,
    /** Ключ страницы для зрителей. Хранится между запусками: перезагрузка ТВ не ломает уже открытые ссылки. */
    val viewKey: String = newViewKey(),
) {
    init { pairing.screenId = info.id }

    private val _state = MutableStateFlow(ReceiverState())
    val state: StateFlow<ReceiverState> = _state.asStateFlow()

    /** Сколько раз по сети (не с этого устройства) приходили запросы: на экране ожидания видно, доходит ли до экрана хоть что-то. */
    val inbound = java.util.concurrent.atomic.AtomicInteger()

    /** Область показа хранится на экране: её видит и меняет любой пульт, и перезапуск её не стирает. */
    private val limitFile = File(files.root.parentFile ?: files.root, "storage-limit.txt")
    init { readDurably(limitFile, "лимит памяти") { it.trim().toLongOrNull() ?: throw IllegalArgumentException("не число") }?.let { files.limitBytes = it } }

    /** Лимит памяти под файлы Deixis на этом экране; хранится и после перезапуска. */
    fun setStorageLimit(bytes: Long) {
        files.limitBytes = bytes
        if (bytes == FileStore.DEFAULT_LIMIT) limitFile.delete() else tryWriteDurably(limitFile, bytes.toString(), "лимит памяти")
    }

    private val areaFile = File(files.root.parentFile ?: files.root, "area.json")
    init {
        readDurably(areaFile, "область показа") { text ->
            DeixisJson.decodeFromString(ProjectionArea.serializer(), text).also { if (!it.valid()) throw IllegalArgumentException("область неверна") }
        }?.let { a -> _state.update { it.copy(area = a.copy(grid = false)) } }
    }

    /** Настройки устройства (название, режим старта, громкость по умолчанию): правит администратор-разработчик, см. [DeviceSettingsStore]. */
    val deviceSettings = DeviceSettingsStore(File(files.root.parentFile ?: files.root, "device-settings.json"))
    init { deviceSettings.startMode()?.let { m -> _state.update { it.copy(mode = m) } } }

    // ——— Светильник (только Deixis Dev: платформа включает его через [enableLight]) ———

    private val lightFile = File(files.root.parentFile ?: files.root, "light.json")
    @Volatile private var lightStored = LightInfo()

    /** Светильник включён в этой сборке (Deixis Dev); иначе маршруты `/api/light` отвечают «нет такого» и ничего не меняется. */
    @Volatile var lightEnabled: Boolean = false
        private set

    /**
     * Включает светильник: читает сохранённое состояние. Экран, назначенный светильником, сразу светит последнее состояние
     * (телефон-ночник после перезапуска); обычный экран после перезапуска не светит.
     */
    fun enableLight() {
        if (lightEnabled) return
        val saved = readDurably(lightFile, "светильник") { DeixisJson.decodeFromString(LightInfo.serializer(), it) }
        lightStored = saved?.let { it.copy(state = it.state.normalized()) } ?: LightInfo()
        if (lightStored.luminaire && lightStored.state.on) _state.update { it.copy(light = lightStored.state) }
        else lightStored = lightStored.copy(state = lightStored.state.copy(on = false))
        lightEnabled = true
    }

    /** Назначен ли экран светильником и его состояние. */
    fun lightInfo(): LightInfo = lightStored

    /** Устройство назначено светильником в сохранённых настройках; для запуска приложения до приёмника (без чтения состояния). */
    fun isLuminaire(): Boolean = lightEnabled && lightStored.luminaire

    /** Применяет команду пульта и сохраняет: светильник не гаснет сам, только по команде. Вызывать, когда [lightEnabled]. */
    @Synchronized
    fun applyLight(put: LightPut): LightInfo {
        val next = LightInfo(put.luminaire ?: lightStored.luminaire, put.state?.normalized() ?: lightStored.state)
        lightStored = next
        _state.update { it.copy(light = next.state.takeIf { s -> s.on }) }
        tryWriteDurably(lightFile, DeixisJson.encodeToString(LightInfo.serializer(), next), "светильник")
        return next
    }

    /**
     * Показ или режим от оператора на обычном экране гасит светильник (оператор явно хочет слайд). Экран, назначенный
     * светильником, продолжает светить: слайд, пришедший с чужого пульта, его не гасит.
     */
    private fun lightOffByShow() {
        if (!lightEnabled || lightStored.luminaire || _state.value.light == null) return
        applyLight(LightPut(state = lightStored.state.copy(on = false)))
    }

    private val _videoCommands = MutableSharedFlow<VideoCommand>(extraBufferCapacity = 16)
    val videoCommands: SharedFlow<VideoCommand> = _videoCommands.asSharedFlow()

    /**
     * Платформа рисует страницу PDF в PNG для браузеров зрителей (Safari не показывает PDF как картинку).
     * Без него страницы PDF зрителям недоступны.
     */
    @Volatile
    var pageRenderer: PageRenderer? = null

    /** Загрузки из браузера пульта: хэш считает приёмник. */
    val uploads = UploadArea(files, File(files.root, "uploads"))

    /** Шифрованный вход, когда он работает: его порт и отпечаток сертификата — в /info, приветствии, QR и mDNS. */
    @Volatile var tls: TlsEndpoint? = null

    /** Версия программы на этом устройстве (`standard`, `tv`, `dev`…) для сводки Deixis Dev; пусто — площадка не сообщила. */
    @Volatile var edition: String = ""

    /** Сведения о приёмнике для пультов: с шифрованным входом, если он есть. */
    fun publicInfo(): ReceiverInfo = tls?.let { info.copy(tlsPort = it.port, fingerprint = it.fingerprint) } ?: info

    /** Файлы, которые сейчас нужны экрану: показ, следующий слайд, наложения, логотип. Очистка кэша их не трогает. */
    fun onScreen(): Set<String> {
        val s = _state.value
        return (s.content?.files.orEmpty() + s.next?.files.orEmpty() + s.overlays.files + listOfNotNull(s.logoImage))
            .map { it.sha256.lowercase() }.toSet()
    }

    init { files.protect = ::onScreen }

    /** Модули Библии на приёмнике для веб-пульта; null — платформа не читает SQLite. */
    @Volatile
    var bible: BibleStore? = null

    /** Число страниц PDF (веб-пульту, чтобы листать); null — не умеет. */
    @Volatile
    var pageCounter: ((File) -> Int)? = null

    /** Перевод презентаций в PDF; null — не умеет (нет LibreOffice, ТВ). */
    @Volatile
    var conversions: Conversions? = null

    /** Несколько выводов (мониторы, пересылка на экраны в сети); null — один вывод (ТВ, телефон). */
    @Volatile
    var outputs: OutputsHost? = null
    /** Обновления этого приёмника; null — пульт не управляет ими (обновляется сам, как телефон). */
    var updates: UpdateHost? = null

    /**
     * Окно пульта на этом же компьютере закрыли (не перезагрузили): [othersConnected] — остались ли
     * другие пульты (телефон, браузер с другого устройства). null — платформе это не нужно (ТВ).
     */
    @Volatile
    var onOperatorClosed: ((othersConnected: Boolean) -> Unit)? = null

    /** Deixis запустили ещё раз на этом же компьютере: вернуть зал на экраны и открыть пульт. */
    @Volatile
    var onActivate: (() -> Unit)? = null

    /** Вернуть зал из «Уйти с экранов»: показ остаётся тем же. */
    /** QR и код подключения на экран (по кнопке оператора) или убрать их. */
    fun connectCard(on: Boolean, kind: String = "web") = _state.update { it.copy(connectCard = on, connectKind = when (kind) { "app" -> "app"; "play" -> "play"; else -> "web" }) }

    fun returnToScreens() = _state.update { if (it.mode == Mode.AWAY) it.copy(mode = Mode.NORMAL) else it }

    /** Трансляция монитора этого компьютера; null — платформа не умеет (ТВ, телефон). */
    @Volatile
    var capture: CaptureHost? = null

    /**
     * Проверки площадки для диагностики экрана (/api/diagnostics): общие ([app.deixis.diag.Checks.common]) и свои —
     * мониторы и VLC на компьютере, проигрыватель и Wi-Fi на ТВ. Задаёт площадка.
     */
    /**
     * Библиотека и сетлисты пульта этого компьютера (`library.json`) — для телефона, который хочет их показывать
     * и вести сам (GET /api/library). null — на этом экране библиотеки нет (ТВ, телефон).
     */
    @Volatile var library: () -> String? = { null }

    /**
     * Входящая библиотека телефона (PUT /api/library, только администратору): текст `library.json`. Ядро формата не знает;
     * площадка с пультом сливает её со своей. true — принято, false — этот экран библиотеку не принимает.
     */
    @Volatile var libraryInbox: suspend (String) -> Boolean = { false }
    @Volatile var diagChecks: () -> List<app.deixis.diag.Check> = { emptyList() }

    /** Питание этого устройства с дистанции (GET и POST /api/power) — только Deixis Dev; null — нет или не Dev. */
    @Volatile var power: PowerControl? = null

    /** Звуковой выход этого экрана (GET и PUT /api/audio-out); null — не поддерживается. */
    @Volatile var audioOut: AudioOutHost? = null

    /** Кто подключён и кто ждёт подтверждения оператора. */
    val peers = PeerDesk()

    /** Ссылка для QR сопряжения с этим экраном (адрес в сети, порт, PIN); null — платформа её не даёт. */
    @Volatile
    var pairingUri: (() -> String?)? = null

    /** Ссылка входа игрока в живую игру (`/play?k=…`) — для QR в зале; null, пока адреса нет. */
    fun playUri(): String? = pairingUri?.invoke()?.let { PairingCode.parse(it) }?.let { "http://${it.host}:${it.port}/play?k=$viewKey" }

    /** Та же ссылка для приложения Deixis (`deixis://…`); null — платформа её не даёт. */
    @Volatile
    var pairingAppUri: (() -> String?)? = null

    /** Приём AirPlay с iPhone, iPad и Mac; null — не поддерживается этой сборкой (Google Play) или устройством. */
    @Volatile
    var airPlay: app.deixis.core.airplay.AirPlayHost? = null

    /** Мост к файлам Holyrics на этом же компьютере; null — не поддерживается (например, на ТВ). */
    @Volatile
    var holyrics: HolyricsBridge? = null

    /** Живая игра-викторина: игроки заходят на /play, ведущий управляет с пульта. Игра и время живут здесь. */
    internal val quiz = app.deixis.core.quiz.QuizHub(
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
        { content -> show(content) },
    )

    /** Поток демонстрации экрана от источника; экран зала и зрители подписываются на него сами. */
    val stream = StreamHub()

    /** Звук трансляции экрана от источника; колонки зала подписываются сами. */
    val audio = AudioHub()

    /** Когда пошёл первый слайд после запуска: от него считается время на виде «Сцена». */
    @Volatile
    var showStartedAt: Long? = null
        private set

    internal fun viewerJoined() = _state.update { it.copy(viewers = it.viewers + 1) }
    internal fun viewerLeft() = _state.update { it.copy(viewers = (it.viewers - 1).coerceAtLeast(0)) }

    /** Применяет команду источника. Возвращает ошибку, если команду выполнить нельзя; показ при этом не меняется. */
    fun apply(msg: Msg): ErrorMsg? = when (msg) {
        is Show -> show(msg.content, msg.next)
        is SetMode -> {
            val missing = msg.logoImage?.takeIf { files.file(it.sha256) == null }
            if (missing != null) { Log.w(Log.Tag.SHOW, "Режим не сменён: нет файла логотипа ${missing.sha256.take(8)}"); ErrorMsg("missing_file", "На приёмнике нет файла «${missing.name}»", missing.name) }
            else {
                Log.d(Log.Tag.SHOW, "Режим: ${msg.mode}")
                msg.logoImage?.let { files.touch(it.sha256) }
                lightOffByShow()
                // Картинка логотипа меняется вместе с его видом: старый пульт вид не шлёт — картинка остаётся.
                _state.update { if (msg.logo != null) it.copy(mode = msg.mode, logo = msg.logo, logoImage = msg.logoImage) else it.copy(mode = msg.mode) }
                null
            }
        }
        is SetTimer -> {
            val t = msg.timer?.anchored(System.currentTimeMillis())
            _state.update { s ->
                val c = s.content
                s.copy(timer = t, content = if (c is CountdownContent && t != null && c.id == t.id) t else c)
            }
            null
        }
        is SetArea -> {
            val a = msg.area
            if (a != null && !a.valid()) ErrorMsg("bad_area", "Область показа задана неверно")
            else {
                _state.update { it.copy(area = a) }
                if (a == null || a.corners == ProjectionArea.FULL.corners) areaFile.delete()
                else tryWriteDurably(areaFile, DeixisJson.encodeToString(ProjectionArea.serializer(), a.copy(grid = false)), "область показа")
                null
            }
        }
        is BookPointer -> {
            // Страница без указки хранится отдельно: точка рисуется поверх неё, а не накапливается в списке команд.
            val c = _state.value.content as? BookContent
            if (c != null) {
                val base = bookBase ?: c.ops
                val ops = if (msg.on) app.deixis.core.book.BookAnnotate.withPointer(base, msg.x, msg.y, c.ratio) else base
                _state.update { it.copy(content = c.copy(ops = ops)) }
            }
            null
        }
        is SetOverlays -> {
            val missing = msg.overlays.files.firstOrNull { files.file(it.sha256) == null }
            if (missing != null) ErrorMsg("missing_file", "На приёмнике нет файла «${missing.name}»", missing.name)
            // QR слоя — только открытые адреса: действующий код администратора в зал не выводится никогда.
            else { _state.update { it.copy(overlays = msg.overlays.sanitized { text -> pairing.leaksAdminCode(text) || pairing.leaksGuestInvite(text) }) }; null }
        }
        is VideoCommand -> {
            if (_state.value.content !is VideoContent) ErrorMsg("no_video", "Сейчас не идёт видео")
            else { _videoCommands.tryEmit(msg); null }
        }
        else -> null
    }

    /** Команды рисования показанной страницы книги без указки. */
    @Volatile private var bookBase: List<app.deixis.core.book.BookOp>? = null

    private fun show(content: Content, next: Content? = null): ErrorMsg? {
        for (ref in content.files) {
            if (files.file(ref.sha256) == null) {
                // В журнал — только отпечаток файла: имя файла — материал пользователя.
                Log.w(Log.Tag.SHOW, "Показ не удался: нет файла ${ref.sha256.take(8)} на экране; остаётся прежний слайд (${_state.value.content.logLabel()})")
                return ErrorMsg("missing_file", "На приёмнике нет файла «${ref.name}»", ref.name)
            }
            files.touch(ref.sha256)
        }
        lightOffByShow()
        Log.i(Log.Tag.SHOW, "Слайд: ${content.logLabel()}; был: ${_state.value.content.logLabel()}")
        if (showStartedAt == null) showStartedAt = System.currentTimeMillis()
        // Отсчёт привязывается к часам этого экрана; уйдя из зала, он остаётся в «Сцене».
        val shown = (content as? CountdownContent)?.anchored(System.currentTimeMillis())
            ?: (content as? QuizContent)?.anchored(System.currentTimeMillis()) ?: content
        bookBase = (shown as? BookContent)?.ops
        _state.update { ReceiverState(content = shown, mode = Mode.NORMAL, video = null, viewers = it.viewers, next = next, timer = (shown as? CountdownContent) ?: it.timer, overlays = it.overlays, logo = it.logo, logoImage = it.logoImage, light = it.light) }
        return null
    }

    /**
     * Трансляция AirPlay закончилась: возвращается то, что было до неё ([before]).
     * Если оператор за это время показал другое, ничего не меняется.
     */
    internal fun endMirror(mirror: Content, before: ReceiverState) {
        if (_state.value.content != mirror) return
        val back = before.content
        if (back == null || show(back, before.next) != null) _state.update { it.copy(content = null, next = null, video = null) }
    }

    /** Платформа сообщает о ходе видео. */
    fun reportVideo(video: VideoState?) = _state.update { it.copy(video = video) }

    /**
     * Платформа сообщает, что показать не удалось (например, файл не декодируется).
     * В зал ошибка не выводится: экран остаётся чёрным, а сообщение уходит на пульт.
     */
    fun reportError(message: String?) = _state.update { it.copy(error = message) }
}

/** Не чаще раза в это время пульту уходит состояние, у которого изменилась только страница книги (указка). */
internal const val BOOK_POINTER_SEND_MS = 100L

/** Рисует страницу [page] PDF-файла шириной не больше [maxWidth] и возвращает PNG. */
fun interface PageRenderer {
    fun render(file: File, page: Int, maxWidth: Int): ByteArray
}

/** Читает ключ зрителей из файла или создаёт новый и сохраняет его. */
fun loadViewKey(file: File): String {
    readDurably(file, "ключ зрителей") { it.trim().takeIf { k -> k.length >= 8 } }?.let { return it }
    return newViewKey().also { tryWriteDurably(file, it, "ключ зрителей") }
}

fun newViewKey(): String {
    val alphabet = "abcdefghijkmnpqrstuvwxyz23456789"
    val r = SecureRandom()
    return (1..12).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("")
}

/** Одноразовая ссылка входа администратором (QR учителя) и когда она гаснет. Только пульту, в зал не уходит. */
@kotlinx.serialization.Serializable
data class AdminCodeInfo(val uri: String, val expiresAt: Long)

/** Сетевой сервер приёмника: WebSocket для команд, HTTP для файлов и страница для зрителей. */
/** [host] = "127.0.0.1" — только для этого устройства (вывод по кабелю с телефона), иначе вся локальная сеть. */
/** PIN и ссылка для QR сопряжения; [approval] — новые устройства ждут «Разрешить» на пульте оператора. */
@kotlinx.serialization.Serializable
data class PairingInfo(val pin: String, val uri: String?, val approval: Boolean, val appUri: String? = null)

/** Шифрованный вход приёмника: порт и отпечаток сертификата. */
data class TlsEndpoint(val port: Int, val fingerprint: String)

class ReceiverServer(
    private val core: ReceiverCore,
    private val port: Int = DEFAULT_PORT,
    private val host: String = "0.0.0.0",
    /** Файлы хранятся сутки после последнего показа, потом удаляются: приёмник не копит чужие фото и видео. */
    private val fileTtlMs: Long = FILE_TTL_MS,
    /** Ключ экрана для шифрованного входа; null — только открытый HTTP (проверки, этот же телефон по кабелю). */
    private val tls: TlsIdentity? = null,
    private val tlsPort: Int = DEFAULT_TLS_PORT,
) {

    private var server: EmbeddedServer<*, *>? = null
    private var gateway: TlsGateway? = null
    /** Внутренний вход только для шифрованного: запрос на нём пришёл через TLS. 0 — шифрования нет. */
    @Volatile private var internalPort = 0
    private var cleaner: kotlinx.coroutines.Job? = null

    /** Запускает сервер и возвращает фактический порт (при port = 0 система выбирает свободный). */
    suspend fun start(): Int {
        val s = embeddedServer(CIO, configure = {
            connector { this.port = this@ReceiverServer.port; this.host = this@ReceiverServer.host }
            if (tls != null) connector { this.port = 0; this.host = "127.0.0.1" }
        }) {
            install(io.ktor.server.plugins.partialcontent.PartialContent)
            install(io.ktor.server.plugins.autohead.AutoHeadResponse)
            // Журнал входящих: первый запрос с каждого адреса и каждое подключение пульта/потока — видно, доходит ли телефон.
            val seenRemotes = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            intercept(io.ktor.server.application.ApplicationCallPipeline.Monitoring) {
                val r = call.request.local
                val path = call.request.local.uri.substringBefore("?")
                val first = seenRemotes.add(r.remoteAddress)
                if (r.remoteAddress !in LOOPBACK) core.inbound.incrementAndGet()
                if (first || path == "/ws" || path == "/stream" || path == "/audio" || path.startsWith("/pair")) {
                    app.deixis.diag.Log.i("net", "вход: ${r.remoteAddress} → ${r.localAddress}:${r.localPort} ${call.request.local.method.value} $path")
                }
            }
            install(WebSockets) {
                pingPeriodMillis = 1_000
                timeoutMillis = 5_000
                maxFrameSize = 8L * 1024 * 1024
            }
            routing {
                get("/info") {
                    call.respondText(DeixisJson.encodeToString(ReceiverInfo.serializer(), core.publicInfo()), ContentType.Application.Json)
                }
                get("/files/{sha}") {
                    if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
                    val sha = call.parameters["sha"].orEmpty()
                    try {
                        call.respondJson(core.files.status(sha))
                    } catch (e: StoreException) {
                        call.respondText(e.message.orEmpty(), status = HttpStatusCode.BadRequest)
                    }
                }
                put("/files/{sha}") {
                    if (!call.authorized()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
                    val sha = call.parameters["sha"].orEmpty()
                    val size = call.request.header(HEADER_SIZE)?.toLongOrNull()
                    val offset = call.request.queryParameters["offset"]?.toLongOrNull() ?: 0
                    if (size == null) return@put call.respondText("Нет $HEADER_SIZE", status = HttpStatusCode.BadRequest)
                    try {
                        val input = call.receiveChannel().toInputStream()
                        // Гость открытого экрана или приглашённый докладчик: квота на размер, чужие файлы не вытесняются.
                        val guest = core.pairing.isGuest(call.request.header("Authorization")?.removePrefix("Bearer ")?.trim())
                        val status = withContext(Dispatchers.IO) { core.files.append(sha, size, offset, input, guest) }
                        call.respondJson(status)
                    } catch (e: StoreException) {
                        val code = when (e.code) {
                            "offset" -> HttpStatusCode.Conflict
                            "busy" -> HttpStatusCode.Conflict
                            "timeout" -> HttpStatusCode.RequestTimeout
                            "space" -> HttpStatusCode.InsufficientStorage
                            else -> HttpStatusCode.BadRequest
                        }
                        call.respondText(e.code + ": " + e.message, status = code)
                    }
                }
                post("/holyrics/media") {
                    if (!call.admin()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
                    val bridge = core.holyrics ?: return@post call.respondText("Этот приёмник не берёт файлы из Holyrics", status = HttpStatusCode.NotImplemented)
                    try {
                        val req = DeixisJson.decodeFromString(HolyricsMediaRequest.serializer(), call.receiveText())
                        val ref = withContext(Dispatchers.IO) { bridge.import(req) }
                        call.respondText(DeixisJson.encodeToString(FileRef.serializer(), ref), ContentType.Application.Json)
                    } catch (e: Exception) {
                        call.respondText(e.message ?: "Не удалось взять файл из Holyrics", status = HttpStatusCode.UnprocessableEntity)
                    }
                }
                // Окно пульта этого компьютера закрывается: страница шлёт об этом сигнал (sendBeacon).
                // Перезагрузка страницы подключается снова за секунды — тогда ничего не происходит.
                post("/remote/closed") {
                    val local = call.request.local.remoteAddress in LOOPBACK && !call.secure()
                    val token = call.request.cookies[REMOTE_COOKIE]
                    if (!local || !core.pairing.isValid(token)) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                    call.application.launch {
                        delay(OPERATOR_CLOSE_GRACE_MS)
                        if (localSessions.get() == 0) core.onOperatorClosed?.invoke(otherSessions.get() > 0)
                    }
                    call.respondText("", status = HttpStatusCode.NoContent)
                }
                // QR и PIN для нового телефона — на пульте оператора, когда в зале их уже не видно.
                get("/api/pairing") {
                    if (!call.admin()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
                    val body = DeixisJson.encodeToString(PairingInfo.serializer(), PairingInfo(core.pairing.pin, core.pairingUri?.invoke(), core.peers.approvalNeeded, core.pairingAppUri?.invoke()))
                    call.response.header("Cache-Control", "no-store")
                    call.respondText(body, ContentType.Application.Json)
                }
                // Секретный вход учителя: одноразовая ссылка администратора (5 минут). Только администратору, только в ответе
                // пульту; на экран зала не передаётся (слой QR её не принимает).
                post("/api/pairing/admin-code") {
                    if (!call.admin()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
                    val base = core.pairingUri?.invoke()?.let { PairingCode.parse(it) }
                        ?: return@post call.respondText("", status = HttpStatusCode.NotImplemented)
                    val issued = core.pairing.issueAdminCode()
                    val body = DeixisJson.encodeToString(AdminCodeInfo.serializer(), AdminCodeInfo(base.copy(pin = issued.code).toUri(), issued.expiresAt))
                    call.response.header("Cache-Control", "no-store")
                    call.respondText(body, ContentType.Application.Json)
                }
                // Приглашение докладчика: одноразовая ссылка гостя на несколько часов (?hours=1..24, по умолчанию 4). Только
                // администратору; гость показывает и шлёт файлы, но не управляет экраном. В зал ссылка не уходит.
                post("/api/pairing/guest-invite") {
                    if (!call.admin()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
                    val base = core.pairingUri?.invoke()?.let { PairingCode.parse(it) }
                        ?: return@post call.respondText("", status = HttpStatusCode.NotImplemented)
                    val hours = call.request.queryParameters["hours"]?.toLongOrNull()
                    val issued = core.pairing.issueGuestInvite(hours?.let { it * 60 * 60_000L } ?: Pairing.GUEST_INVITE_TTL_MS)
                    val body = DeixisJson.encodeToString(AdminCodeInfo.serializer(), AdminCodeInfo(base.copy(pin = issued.code).toUri(), issued.expiresAt))
                    call.response.header("Cache-Control", "no-store")
                    call.respondText(body, ContentType.Application.Json)
                }
                // Отозвать все приглашения гостей, ещё не использованные.
                delete("/api/pairing/guest-invite") {
                    if (!call.admin()) return@delete call.respondText("", status = HttpStatusCode.Unauthorized)
                    core.pairing.revokeGuestInvites()
                    call.respondText("", status = HttpStatusCode.NoContent)
                }
                // QR и код подключения — на экран по кнопке оператора (on=1) и обратно (on=0).
                post("/api/connect-card") {
                    if (!call.admin()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
                    core.connectCard(call.request.queryParameters["on"] == "1", call.request.queryParameters["kind"] ?: "web")
                    call.respondText("", status = HttpStatusCode.NoContent)
                }
                // Второй запуск Deixis на этом компьютере передаёт управление уже работающему.
                post("/api/activate") {
                    val local = call.request.local.remoteAddress in LOOPBACK && !call.secure()
                    if (!local || !call.authorized()) return@post call.respondText("", status = HttpStatusCode.Forbidden)
                    val hook = core.onActivate ?: return@post call.respondText("", status = HttpStatusCode.NotImplemented)
                    hook()
                    call.respondText("", status = HttpStatusCode.NoContent)
                }
                webSocket("/ws") { handleSession(this) }
                webSocket("/stream") { handleStream(this) }
                webSocket("/audio") { handleAudio(this) }
                // Поток экрана для своего же проигрывателя (VLC на компьютере): тот же MP4, что у зрителей,
                // с метками времени — без них VLC играл бы с угаданной частотой кадров и копил отставание.
                get("/stream/mp4") {
                    // Только этому же устройству и только по его же адресу: страница из сети, подменившая имя
                    // своего сайта на 127.0.0.1 (DNS rebinding), поток не получит.
                    val hostOk = call.request.local.serverHost.let { it == "127.0.0.1" || it == "localhost" || it == "::1" }
                    if (call.request.local.remoteAddress !in LOOPBACK || call.secure() || !hostOk) return@get call.respondText("", status = HttpStatusCode.Forbidden)
                    call.response.header("Cache-Control", "no-store")
                    call.respondBytesWriter(ContentType("video", "mp4")) {
                        fmp4Stream(core, onCodec = {}, onData = { writeFully(it); flush() }, endOnNewConfig = true)
                    }
                }
                viewerRoutes(core)
                quizRoutes(core) { authorized() }
                remoteRoutes(core) { admin() }
                outputsRoutes(core) { admin() }
                updateRoutes(core) { admin() }
                airPlayRoutes(core) { admin() }
                captureRoutes(core) { admin() }
                diagRoutes(core) { admin() }
                devRoutes(core) { dev() }
                devFilesRoutes(core) { dev() }
                deviceSettingsRoutes(core) { dev() }
                libraryRoutes(core) { admin() }
                storageRoutes(core) { admin() }
                audioOutRoutes(core) { admin() }
                accessRoutes(core) { admin() }
                powerRoutes(core) { dev() }
                lightRoutes(core) { dev() }
                licenseRoutes { dev() }
                updatePackageRoutes(core) { dev() }
            }
        }
        s.start(wait = false)
        server = s
        cleaner = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
            while (true) {
                runCatching { core.files.purgeOlderThan(fileTtlMs, core.onScreen()) }
                runCatching { core.uploads.purgeOlderThan(fileTtlMs) }
                kotlinx.coroutines.delay(CLEAN_EVERY_MS)
            }
        }
        val connectors = s.engine.resolvedConnectors()
        app.deixis.diag.Log.i("net", "сервер слушает: ${connectors.joinToString { "${it.host}:${it.port}" }}")
        tls?.let { id -> startTls(id, connectors.getOrNull(1)?.port ?: 0) }
        return connectors.first().port
    }

    /**
     * Шифрованный вход на [tlsPort]; занят (два приложения Deixis на одном устройстве) — любой свободный порт:
     * он всё равно есть в QR, /info и mDNS. Не запустился вовсе — приёмник работает по HTTP, как раньше.
     */
    private fun startTls(id: TlsIdentity, inner: Int) {
        if (inner == 0) return
        internalPort = inner
        for (p in listOf(tlsPort, 0)) {
            val g = TlsGateway(id, host, p, { inner })
            val actual = runCatching { g.start() }.getOrNull() ?: continue
            gateway = g
            core.tls = TlsEndpoint(actual, id.fingerprint)
            return
        }
        internalPort = 0
    }

    /** Адрес пульта: для шифрованных запросов — настоящий, со шлюза, а не 127.0.0.1. */
    private fun ApplicationCall.clientAddress(): String =
        if (secure()) gateway?.origins?.get(request.local.remotePort) ?: "tls" else request.local.remoteAddress

    /** Адрес потока экрана для проигрывателя на этом же устройстве. */
    fun localStreamUrl(port: Int) = "http://127.0.0.1:$port/stream/mp4"

    fun stop() {
        cleaner?.cancel()
        cleaner = null
        // Открытые сессии пультов закрываются сразу: пульт видит обрыв, а не ждёт, пока сервер дождётся их.
        sessions.forEach { it.cancel() }
        sessions.clear()
        gateway?.stop()
        gateway = null
        internalPort = 0
        core.tls = null
        server?.stop(500, 2_000)
        server = null
    }

    private val sessions = java.util.concurrent.ConcurrentHashMap.newKeySet<kotlinx.coroutines.Job>()

    private val localSessions = java.util.concurrent.atomic.AtomicInteger()
    private val otherSessions = java.util.concurrent.atomic.AtomicInteger()

    /** Соединений /ws, ещё не вошедших по токену или PIN: чужая программа не займёт ими весь сервер. */
    private val waiting = java.util.concurrent.atomic.AtomicInteger()

    private suspend fun handleSession(ws: io.ktor.server.websocket.DefaultWebSocketServerSession) = with(ws) {
        val job = coroutineContext[kotlinx.coroutines.Job]
        // До входа по токену большие кадры не нужны: чужое соединение не займёт 8 МБ памяти.
        maxFrameSize = PRE_AUTH_FRAME_BYTES
        job?.let(sessions::add)
        // Пульт этого же компьютера (окно браузера по 127.0.0.1) и все остальные считаются отдельно.
        val counter = if (call.request.local.remoteAddress in LOOPBACK && !call.secure()) localSessions else otherSessions
        counter.incrementAndGet()
        try { session(ws) } finally {
            job?.let(sessions::remove)
            // Пропал последний пульт этого компьютера. Сигнал о закрытии окна мог не уйти (браузер закрылся
            // раньше), поэтому смотрим и так: не вернулся за [OPERATOR_GONE_MS] — окно пульта закрыли.
            if (counter.decrementAndGet() == 0 && counter === localSessions) call.application.launch {
                delay(OPERATOR_GONE_MS)
                if (localSessions.get() == 0) core.onOperatorClosed?.invoke(otherSessions.get() > 0)
            }
        }
    }

    private suspend fun session(ws: io.ktor.server.websocket.DefaultWebSocketServerSession) = with(ws) {
        // Первое сообщение — hello с токеном или pair с PIN. Без него сессия закрывается.
        if (waiting.incrementAndGet() > MAX_WAITING) {
            waiting.decrementAndGet()
            return@with close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "busy"))
        }
        val first = try {
            withTimeoutOrNull(10_000) {
                (incoming.receiveCatching().getOrNull() as? Frame.Text)?.readText()?.let(::decodeMsg)
            }
        } finally {
            waiting.decrementAndGet()
        }
        var pairedToken: String? = null
        val ok = when (first) {
            is Hello -> when {
                first.version != PROTOCOL_VERSION -> deny(DenyReason.INCOMPATIBLE_VERSION)
                !core.pairing.isValid(first.token, call.secure()) -> deny(DenyReason.UNKNOWN_TOKEN)
                else -> true
            }
            is PairRequest -> when {
                first.version != PROTOCOL_VERSION -> deny(DenyReason.INCOMPATIBLE_VERSION)
                else -> when (val r = core.pairing.pair(first.pin, first.sender, call.clientAddress(), call.secure(), first.edition)) {
                    is Pairing.Result.Ok -> if (core.pairing.policy.mode == AccessMode.OPEN || core.pairing.skipsApproval(r.token) || approved(first.sender)) { pairedToken = r.token; send(Frame.Text(Paired(r.token).encode())); true }
                        else { core.pairing.forget(r.token); deny(DenyReason.NOT_APPROVED) }
                    is Pairing.Result.Denied -> deny(r.reason)
                }
            }
            else -> false
        }
        if (!ok) return@with close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "denied"))
        maxFrameSize = SESSION_FRAME_BYTES
        val here = call.request.local.remoteAddress in LOOPBACK && !call.secure()
        val token = (first as? Hello)?.token ?: pairedToken
        val sender = (first as? Hello)?.sender ?: (first as? PairRequest)?.sender ?: ""
        val peerId = core.peers.joined(sender, if (here) "" else call.clientAddress(), here, token) {
            launch { close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "kicked")) }
        }
        val addr = if (here) "это устройство" else call.clientAddress()
        Log.i(Log.Tag.CONN, "Пульт подключился: «$sender», $addr${if (call.secure()) ", TLS" else ""}${if (core.pairing.isDev(token)) ", Dev" else ""}")
        try {
            serve(ws, here, core.pairing.isGuest(token), token)
        } finally {
            core.peers.left(peerId)
            Log.i(Log.Tag.CONN, "Пульт отключился: «$sender», $addr")
            // «PIN каждый раз»: сопряжение живёт только пока идёт это подключение.
            if (core.pairing.policy.mode == AccessMode.PIN_ALWAYS) token?.let { core.pairing.forget(it) }
        }
    }

    /** Новое устройство с верным PIN: решает оператор — на самом экране или на уже подключённом пульте. */
    private suspend fun io.ktor.server.websocket.DefaultWebSocketServerSession.approved(sender: String): Boolean {
        val here = call.request.local.remoteAddress in LOOPBACK && !call.secure()
        if (here || !core.peers.approvalNeeded) return true
        send(Frame.Text(AwaitingApproval(PeerDesk.APPROVAL_TIMEOUT_MS).encode()))
        return core.peers.ask(sender, call.clientAddress()) != false
    }

    private suspend fun serve(ws: io.ktor.server.websocket.DefaultWebSocketServerSession, here: Boolean, guest: Boolean = false, token: String? = null) = with(ws) {

        // Подписка — до приветствия, и состояние в приветствии — то же, что первое в подписке. Иначе
        // команда, пришедшая сразу после входа (переподключение шлёт слайд мгновенно), меняла экран
        // раньше, чем начиналась подписка, и пульт так и не узнавал об этом.
        var welcomeState: ReceiverState? = null
        val welcomed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val updates = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            // Указка книги меняет страницу до 30 раз в секунду, и каждый раз это всё состояние со всеми командами
            // рисования. Пульту такие изменения шлются не чаще раза в BOOK_POINTER_SEND_MS (последнее — обязательно).
            var lastSent: ReceiverState? = null
            var lastSentAt = 0L
            var pending: Job? = null
            suspend fun push(s: ReceiverState) {
                lastSent = s
                lastSentAt = System.currentTimeMillis()
                send(Frame.Text(Status(s).encode()))
            }
            core.state.collect { s ->
                if (welcomeState == null) { welcomeState = s; lastSent = s; lastSentAt = System.currentTimeMillis(); return@collect }
                welcomed.await()
                val prev = lastSent
                val prevBook = prev?.content as? BookContent
                val book = s.content as? BookContent
                val onlyPage = prevBook != null && book != null && prev.copy(content = null) == s.copy(content = null) &&
                    prevBook.title == book.title && prevBook.ratio == book.ratio && prevBook.dark == book.dark
                if (!onlyPage) { pending?.cancel(); pending = null; push(s); return@collect }
                pending?.cancel()
                val wait = BOOK_POINTER_SEND_MS - (System.currentTimeMillis() - lastSentAt)
                if (wait <= 0) { pending = null; push(s) }
                else pending = launch { kotlinx.coroutines.delay(wait); push(s) }
            }
        }
        send(Frame.Text(Welcome(PROTOCOL_VERSION, core.publicInfo(), welcomeState ?: core.state.value, core.viewKey).encode()))
        welcomed.complete(Unit)
        // Пульт оператора видит, кто подключён, и решает, кого пустить: пульт этого компьютера — всегда,
        // подключённый — когда сам сказал, что готов (ApproverReady). Пересылка показа между экранами молчит.
        var peersFeed: Job? = null
        fun becomeApprover() {
            if (peersFeed != null) return
            core.peers.approverJoined()
            peersFeed = launch { core.peers.state.collect { send(Frame.Text(Peers(it).encode())) } }
        }
        if (here && !guest) becomeApprover()
        try {
            for (frame in incoming) {
                if (frame !is Frame.Text) continue
                // Гость по приглашению живёт до конца срока: просроченный токен сессию не продолжает.
                if (guest && !core.pairing.isValid(token, call.secure())) return@with close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "expired"))
                val msg = decodeMsg(frame.readText())
                // Гость (открытый экран, приглашённый докладчик) только показывает и шлёт файлы: административные команды
                // игнорируются, пульту уходит ошибка, показ не меняется (DECISIONS: гость открытого экрана).
                if (guest && msg != null && isAdminCommand(msg)) {
                    Log.w(Log.Tag.CONN, "Гость прислал административную команду, отклонено")
                    send(Frame.Text(ErrorMsg("forbidden", "Гостю эта команда недоступна").encode()))
                    continue
                }
                when (msg) {
                    null -> Unit
                    is Ping -> send(Frame.Text(Pong(msg.t).encode()))
                    is ApproverReady -> if (msg.on) becomeApprover()
                    // Решать, кого пустить и кого отключить, могут только пульты оператора.
                    is ConnectAnswer -> if (peersFeed != null) core.peers.answer(msg.id, msg.allow)
                    is Kick -> if (peersFeed != null) core.peers.kick(msg.id) { core.pairing.forget(it) }
                    else -> core.apply(msg)?.let { send(Frame.Text(it.encode())) }
                }
            }
        } finally {
            updates.cancel()
            peersFeed?.let { it.cancel(); core.peers.approverLeft() }
        }
    }

    /**
     * Команды, которые гость не выполняет: управление залом (режим, область, слой, отсчёт «Сцены») и решения оператора
     * (подтверждение входа, отключение). Гость — Show, VideoCommand, BookPointer, Ping и файлы.
     */
    private fun isAdminCommand(msg: Msg) = msg is ApproverReady || msg is ConnectAnswer || msg is Kick ||
        msg is SetArea || msg is SetMode || msg is SetOverlays || msg is SetTimer

    /** Источник шлёт кадры экрана двоичными сообщениями. Новый источник вытесняет прежний. */
    private suspend fun handleStream(ws: io.ktor.server.websocket.DefaultWebSocketServerSession) = with(ws) {
        if (!call.authorized()) return@with close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "denied"))
        val me = core.stream.claim()
        val keys = launch { core.stream.keyRequests.collect { send(Frame.Text(STREAM_KEY_REQUEST)) } }
        try {
            for (frame in incoming) {
                if (!core.stream.owns(me)) break
                if (frame !is Frame.Binary) continue
                val f = StreamFrame.decode(frame.readBytes()) ?: continue
                core.stream.publish(f)
                // Подтверждение: по нему телефон видит настоящее отставание, которое прячут буферы сети.
                if (!f.config) send(Frame.Text("""{"ack":${f.seq}}"""))
            }
        } finally {
            keys.cancel()
            core.stream.release(me)
        }
    }

    private val audioSource = java.util.concurrent.atomic.AtomicInteger()

    /** Звук трансляции: двоичные куски PCM. Новый источник вытесняет прежний. */
    private suspend fun handleAudio(ws: io.ktor.server.websocket.DefaultWebSocketServerSession) = with(ws) {
        if (!call.authorized()) return@with close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "denied"))
        val me = audioSource.incrementAndGet()
        core.audio.start()
        try {
            for (frame in incoming) {
                if (audioSource.get() != me) break
                if (frame !is Frame.Binary) continue
                // Кусок длиннее положенного (больше 40 мс) не играется: он задержал бы звук в зале.
                AudioChunk.decode(frame.readBytes())?.takeIf { it.pcm.size <= AudioFormat.MAX_CHUNK_BYTES }?.let(core.audio::publish)
            }
        } finally {
            if (audioSource.get() == me) core.audio.stop()
        }
    }

    private suspend fun io.ktor.server.websocket.DefaultWebSocketServerSession.deny(reason: DenyReason): Boolean {
        Log.w(Log.Tag.CONN, "Вход отклонён: $reason, адрес ${call.clientAddress()}")
        send(Frame.Text(Denied(reason).encode()))
        return false
    }

    private fun ApplicationCall.authorized(): Boolean =
        core.pairing.isValid(request.header("Authorization")?.removePrefix("Bearer ")?.trim(), secure())

    /** Хозяин экрана: сопряжённый пульт, не гость «открытого экрана». Гость может показывать и слать файлы, но не управлять экраном. */
    private fun ApplicationCall.admin(): Boolean = authorized() && !core.pairing.isGuest(request.header("Authorization")?.removePrefix("Bearer ")?.trim())

    /**
     * Администратор-разработчик: токен Deixis Dev, выданный по ключу экосистемы ([Pairing.isDev]). Только ему открыты `/api/dev/…`
     * (характеристики, память, журнал) и всё, что программа закрывает для остальных версий (питание — через эту же проверку).
     * Версия, объявившая себя Dev без ключа, права не получает.
     */
    private fun ApplicationCall.dev(): Boolean = authorized() && core.pairing.isDev(request.header("Authorization")?.removePrefix("Bearer ")?.trim())

    /** Запрос пришёл через шифрованный вход (TLS на этом же устройстве передаёт его на внутренний порт). */
    private fun ApplicationCall.secure(): Boolean = internalPort != 0 && request.local.localPort == internalPort

    private suspend fun ApplicationCall.respondJson(status: FileStatus) =
        respondText(DeixisJson.encodeToString(FileStatus.serializer(), status), ContentType.Application.Json)

    companion object {
        const val DEFAULT_PORT = 47820
        /** Шифрованный вход пультов. */
        const val DEFAULT_TLS_PORT = 47821
        private const val PRE_AUTH_FRAME_BYTES = 64L * 1024
        /** Сколько соединений одновременно может ждать входа по токену или PIN. */
        private const val MAX_WAITING = 32
        private const val SESSION_FRAME_BYTES = 8L * 1024 * 1024
        const val HEADER_SIZE = "Deixis-Size"
        const val FILE_TTL_MS = 24L * 60 * 60 * 1000
        /** Столько ждать после закрытия окна пульта: перезагруженная страница успевает подключиться снова. */
        const val OPERATOR_CLOSE_GRACE_MS = 4_000L
        /** Связь с пультом этого компьютера пропала без сигнала о закрытии: ждать дольше — пульт сам переподключается. */
        const val OPERATOR_GONE_MS = 8_000L
        private val LOOPBACK = setOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "localhost")
        /** Приёмник просит у источника ключевой кадр: подключился новый зритель. */
        const val STREAM_KEY_REQUEST = """{"key":1}"""
        private const val CLEAN_EVERY_MS = 60L * 60 * 1000
    }
}
