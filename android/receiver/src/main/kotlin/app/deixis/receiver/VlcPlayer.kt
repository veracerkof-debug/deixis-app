package app.deixis.receiver

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import app.deixis.core.VideoAction
import app.deixis.core.VideoCommand
import app.deixis.core.VideoState
import androidx.compose.runtime.mutableStateOf
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Видео через libVLC: играет почти любой формат, аппаратное декодирование включено,
 * а если устройство не справляется, VLC переходит на программное.
 */
class VlcPlayer(context: Context, private val onError: (String) -> Unit) {

    private val libVlc = LibVLC(context.applicationContext, arrayListOf(
            "--no-sub-autodetect-file", "--audio-time-stretch",
            // Чересстрочное видео без «гребёнки»; никаких надписей VLC поверх зала.
            "--deinterlace=-1", "--deinterlace-mode=yadif", "--no-osd", "--no-video-title-show",
        ))
    private val player = MediaPlayer(libVlc)
    private val main = Handler(Looper.getMainLooper())

    /**
     * Все команды плееру (play/stop/pause/seek/громкость), чтение размера кадра из файла и освобождение идут в одном
     * потоке по очереди: libVLC может блокировать вызов на сотни миллисекунд, а в главном потоке это зависший
     * показ и пропущенные кадры. Один поток сохраняет порядок команд (stop перед play, а не наоборот).
     */
    private val exec = Executors.newSingleThreadExecutor { Thread(it, "deixis-vlc").apply { isDaemon = true } }

    private fun onPlayer(block: () -> Unit) {
        try {
            exec.execute { runCatching(block).onFailure { android.util.Log.w("DeixisVlc", "Команда плееру не выполнена", it) } }
        } catch (_: RejectedExecutionException) {
            // плеер уже освобождён
        }
    }

    /** Громкость нового видео, 0–100 (настройка устройства из Dev); пульт после начала меняет её командой. */
    @Volatile var defaultVolume: Int = 100

    @Volatile private var volumePending = false

    private var name = ""
    private var loop = false
    private var startedAt = 0L
    private var userPaused = false
    private var stuckReported = false
    @Volatile private var resumeAfterHide = false
    private var attached = false

    /**
     * Пропорции картинки с учётом поворота (вертикальное видео с телефона хранится повёрнутым).
     * Экран ставит под видео окно ровно этих пропорций, поэтому кадр целиком вписан, а не обрезан.
     */
    val aspect = mutableStateOf<Float?>(null)

    /** Размер кадра для показа (с пропорциями пикселя и поворотом): для режима «Исходный размер». */
    val size = mutableStateOf<Pair<Float, Float>?>(null)

    /** Текущий файл: для размытых полей (кадр берётся из файла, а не с экрана). */
    var file: File? = null
        private set

    /** Растянуть кадр на окно без сохранения пропорций; иначе кадр вписан в окно своих пропорций. */
    fun setStretch(stretch: Boolean) {
        if (attached) player.videoScale = if (stretch) MediaPlayer.ScaleType.SURFACE_FILL else MediaPlayer.ScaleType.SURFACE_BEST_FIT
    }

    init {
        player.setEventListener { event ->
            when (event.type) {
                MediaPlayer.Event.Vout -> main.post { trackSize()?.let { size.value = it; aspect.value = it.first / it.second } }
                MediaPlayer.Event.EncounteredError -> main.post { onError("Не удалось воспроизвести «$name»") }
                MediaPlayer.Event.Playing -> if (volumePending) { volumePending = false; onPlayer { player.volume = defaultVolume.coerceIn(0, 100) } }
                MediaPlayer.Event.EndReached -> if (loop) onPlayer { player.stop(); player.play() }
            }
        }
    }

    fun attach(layout: VLCVideoLayout) {
        if (attached) player.detachViews()
        player.attachViews(layout, null, false, false)
        player.videoScale = MediaPlayer.ScaleType.SURFACE_BEST_FIT
        attached = true
    }

    fun detach() {
        if (attached) player.detachViews()
        attached = false
    }

    fun play(file: File, name: String, loop: Boolean, startMs: Long) {
        this.name = name
        this.loop = loop
        startedAt = System.currentTimeMillis()
        userPaused = false
        stuckReported = false
        resumeAfterHide = false
        this.file = file
        size.value = null
        aspect.value = null
        volumePending = true
        onPlayer {
            // Размер кадра читается из файла здесь, не в главном потоке; точнее его даёт дорожка VLC (Vout) — она не перетирается.
            val sz = fileSize(file)
            if (sz != null) main.post { if (this.file == file && size.value == null) { size.value = sz; aspect.value = sz.first / sz.second } }
            val media = Media(libVlc, file.absolutePath)
            media.setHWDecoderEnabled(true, false)
            if (startMs > 0) media.addOption(":start-time=${startMs / 1000.0}")
            player.setMedia(media)
            media.release()
            player.play()
        }
    }

    /** Предпросмотр на пульте: файл телефона по дескриптору (content://), без копирования. */
    fun play(fd: java.io.FileDescriptor, name: String, startMs: Long = 0) {
        this.name = name
        loop = false
        startedAt = System.currentTimeMillis()
        userPaused = false
        stuckReported = false
        resumeAfterHide = false
        aspect.value = null
        size.value = null
        file = null
        onPlayer {
            val media = Media(libVlc, fd)
            media.setHWDecoderEnabled(true, false)
            if (startMs > 0) media.addOption(":start-time=${startMs / 1000.0}")
            player.setMedia(media)
            media.release()
            player.play()
        }
    }

    fun apply(cmd: VideoCommand) {
        when (cmd.action) {
            VideoAction.PLAY -> { userPaused = false; onPlayer { player.play() } }
            VideoAction.PAUSE -> { userPaused = true; onPlayer { player.pause() } }
            VideoAction.SEEK -> cmd.positionMs?.let { onPlayer { player.setTime(it.coerceAtLeast(0)) } }
            VideoAction.VOLUME -> cmd.volume?.let { onPlayer { player.setVolume(it.coerceIn(0, 200)) } }
            VideoAction.LOOP -> cmd.loop?.let { loop = it }
        }
    }

    /** На «Чёрный» и «Логотип» фильм встаёт на паузу и продолжается, когда картинку вернули. */
    fun hide() = onPlayer {
        resumeAfterHide = player.isPlaying
        if (resumeAfterHide) player.pause()
    }

    fun unhide() = onPlayer {
        if (resumeAfterHide) player.play()
        resumeAfterHide = false
    }

    fun stop() {
        startedAt = 0L
        resumeAfterHide = false
        volumePending = false
        onPlayer { player.stop() }
    }

    fun state(): VideoState {
        checkStuck()
        return VideoState(
            playing = player.isPlaying,
            positionMs = player.time.coerceAtLeast(0),
            durationMs = player.length.coerceAtLeast(0),
            volume = player.volume.coerceAtLeast(0),
            loop = loop,
        )
    }

    /** Файл без воспроизводимых дорожек не начинает играть и сам об ошибке не сообщает. */
    private fun checkStuck() {
        if (stuckReported || userPaused || resumeAfterHide || startedAt == 0L || player.isPlaying) return
        if (System.currentTimeMillis() - startedAt > 5_000 && player.time <= 0 && player.length <= 0) {
            stuckReported = true
            onError("Не удалось воспроизвести «$name»: нет поддерживаемых дорожек")
        }
    }

    private fun fileSize(file: File): Pair<Float, Float>? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return@runCatching null
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return@runCatching null
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (w <= 0 || h <= 0) null else app.deixis.core.displaySize(w, h, rotated = rot % 180 != 0)
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    /** Размер из дорожки VLC — точнее (пропорции пикселя) и для редких контейнеров. */
    private fun trackSize(): Pair<Float, Float>? = runCatching {
        val t = player.currentVideoTrack ?: return@runCatching null
        if (t.width <= 0 || t.height <= 0) return@runCatching null
        val rotated = t.orientation == IMedia.VideoTrack.Orientation.RightTop || t.orientation == IMedia.VideoTrack.Orientation.LeftBottom ||
            t.orientation == IMedia.VideoTrack.Orientation.LeftTop || t.orientation == IMedia.VideoTrack.Orientation.RightBottom
        app.deixis.core.displaySize(t.width, t.height, t.sarNum, t.sarDen, rotated)
    }.getOrNull()

    fun release() {
        detach()
        onPlayer { player.release(); libVlc.release() }
        exec.shutdown()
    }
}

/** Проигрыватель видеофона: без звука, по кругу, заполняет экран (лишнее по краям обрезается). */
class BackdropPlayer(context: Context) {
    private val libVlc = LibVLC(context.applicationContext, arrayListOf("--no-osd", "--no-video-title-show", "--no-audio", "--deinterlace=-1", "--input-repeat=65535"))
    private val player = MediaPlayer(libVlc)
    private var attached = false

    init {
        // Конец файла — снова сначала, без паузы: фон не замирает.
        player.setEventListener { e -> if (e.type == MediaPlayer.Event.EndReached) Handler(Looper.getMainLooper()).post { player.stop(); player.play() } }
    }

    fun attach(layout: VLCVideoLayout) {
        if (attached) player.detachViews()
        player.attachViews(layout, null, false, false)
        player.videoScale = MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
        attached = true
    }

    fun detach() { if (attached) player.detachViews(); attached = false }

    fun play(file: File) {
        val media = Media(libVlc, file.absolutePath)
        media.setHWDecoderEnabled(true, false)
        media.addOption(":no-audio")
        media.addOption(":input-repeat=65535")
        player.media = media
        media.release()
        player.volume = 0
        player.play()
    }

    fun release() {
        detach()
        runCatching { player.stop() }
        player.release()
        libVlc.release()
    }
}
