package app.deixis.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.Closeable

/** Куда источник зеркала (AirPlay, экран компьютера) отдаёт картинку. Вызовы идут из его потока. */
interface MirrorSink {
    /** Пришли параметры кода: начало трансляции или смена размера. */
    fun config(annexB: ByteArray, width: Int, height: Int)
    fun frame(annexB: ByteArray, key: Boolean, ptsUs: Long)
    /** Звук источника (48 кГц, стерео, 16 бит). Источник без звука его не вызывает. */
    fun audio(chunk: AudioChunk) {}
    /** Трансляция закончилась (источник отключился или соединение оборвалось). */
    fun stopped()
}

/**
 * Картинка источника на самом приёмнике (iPhone по AirPlay, экран этого компьютера) идёт в тот же поток экрана,
 * что и демонстрация с телефона-пульта: зал, мониторы, экраны в сети и зрители по QR показывают её одинаково.
 * Когда источник отключается, возвращается то, что было на экране до него.
 */
class MirrorOutput(private val core: ReceiverCore) : MirrorSink, Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var owner = -1
    private var seq = 0L
    private var before: ReceiverState? = null
    private var shown: ScreenContent? = null
    private var config: ByteArray? = null
    /** Последний ключевой кадр: iPhone шлёт их редко, а новый подписчик (зритель, второй монитор) без него чёрный. */
    private var lastKey: ByteArray? = null
    private var lastPts = 0L

    init {
        scope.launch {
            core.stream.keyRequests.collect {
                synchronized(this@MirrorOutput) {
                    val k = lastKey ?: return@synchronized
                    if (core.stream.owns(owner)) core.stream.publish(StreamFrame(true, false, seq++, lastPts, k))
                }
            }
        }
    }

    @Synchronized
    override fun config(annexB: ByteArray, width: Int, height: Int) {
        if (shown == null || !core.stream.owns(owner)) {
            before = core.state.value
            owner = core.stream.claim()
            lastKey = null
        }
        config = annexB
        core.stream.publish(StreamFrame(false, true, seq, lastPts, annexB))
        val content = ScreenContent(width, height)
        if (content != shown || core.state.value.content != content) {
            shown = content
            core.apply(Show(content))
        }
    }

    /** Картинка источника сейчас в зале: оператор не показал ничего другого поверх неё. */
    @Synchronized
    fun onScreen(): Boolean = shown != null && core.state.value.content == shown && core.stream.owns(owner)

    @Synchronized
    override fun frame(annexB: ByteArray, key: Boolean, ptsUs: Long) {
        if (shown == null || !core.stream.owns(owner)) return
        lastPts = ptsUs
        if (key) lastKey = annexB
        core.stream.publish(StreamFrame(key, false, seq++, ptsUs, annexB))
    }

    /** Звук идёт в тот же поток звука, что и звук телефона; пока источник не в зале, он молчит. */
    override fun audio(chunk: AudioChunk) {
        if (!onScreen()) return
        core.audio.publish(chunk)
    }

    @Synchronized
    override fun stopped() {
        val s = shown ?: return
        core.stream.release(owner)
        before?.let { core.endMirror(s, it) }
        shown = null; before = null; lastKey = null; config = null
    }

    override fun close() {
        stopped()
        scope.cancel()
    }
}

/**
 * Декодер AAC, который даёт платформа для звука AirPlay (MediaCodec на Android, FFmpeg на компьютере): кадр → PCM 16 бит стерео 44100 Гц.
 * Лежит здесь, а не в пакете airplay, чтобы код платформы не тянул пакет AirPlay в сборку для Google Play.
 */
interface AacDecoder : Closeable {
    /** null — кадр не разобран (испорчен или декодер ещё не выдал звук); соседние кадры это не трогает. */
    fun decode(frame: ByteArray): ByteArray?
}

fun interface AacFactory {
    /** [asc] — AudioSpecificConfig. null — платформа этот вид AAC не умеет: звука не будет, картинка идёт. */
    fun create(asc: ByteArray): AacDecoder?
}

