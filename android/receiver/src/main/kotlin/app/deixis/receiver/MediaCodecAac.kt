package app.deixis.receiver

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import app.deixis.core.AacDecoder
import app.deixis.core.AacFactory
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Звук AirPlay в AAC (AAC-ELD, AAC-LC) на Android: системный декодер MediaCodec с AudioSpecificConfig из SETUP.
 * Нет декодера на устройстве или он не открылся — звука AAC не будет, картинка идёт как обычно.
 * Не проверено на устройстве: на ТВ с живым iPhone посмотреть журнал (метка airplay) и послушать звук.
 */
class MediaCodecAac private constructor(private val codec: MediaCodec) : AacDecoder {
    private val info = MediaCodec.BufferInfo()
    private var channels = 2

    override fun decode(frame: ByteArray): ByteArray? {
        val i = codec.dequeueInputBuffer(IN_TIMEOUT_US)
        if (i < 0) return null
        val input = codec.getInputBuffer(i) ?: return null
        input.clear()
        input.put(frame)
        codec.queueInputBuffer(i, 0, frame.size, 0, 0)
        var out: ByteArrayOutputStream? = null
        var wait = OUT_TIMEOUT_US // первый кадр ждём: он только что поставлен в очередь; остальные — без ожидания
        while (true) {
            val o = codec.dequeueOutputBuffer(info, wait)
            wait = 0
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                continue
            }
            if (o < 0) break
            val buf = codec.getOutputBuffer(o)
            if (buf != null && info.size > 0) {
                buf.position(info.offset)
                buf.limit(info.offset + info.size)
                val pcm = ByteArray(info.size)
                buf.get(pcm)
                (out ?: ByteArrayOutputStream().also { out = it }).write(if (channels == 1) mono(pcm) else pcm)
            }
            codec.releaseOutputBuffer(o, false)
        }
        return out?.toByteArray()
    }

    /** Один канал → два: приёмник ждёт стерео. */
    private fun mono(pcm: ByteArray): ByteArray {
        val s = ByteArray(pcm.size * 2)
        for (k in 0 until pcm.size / 2) {
            s[k * 4] = pcm[k * 2]; s[k * 4 + 1] = pcm[k * 2 + 1]
            s[k * 4 + 2] = pcm[k * 2]; s[k * 4 + 3] = pcm[k * 2 + 1]
        }
        return s
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    companion object {
        private const val MIME = "audio/mp4a-latm"
        private const val IN_TIMEOUT_US = 10_000L
        private const val OUT_TIMEOUT_US = 10_000L

        /** Для приёма AirPlay: [asc] AAC-ELD (первый байт 0xF8…) или AAC-LC. */
        val factory = AacFactory { asc ->
            try {
                val eld = (asc[0].toInt() and 0xF8) == 0xF8
                val format = MediaFormat.createAudioFormat(MIME, 44_100, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, if (eld) MediaCodecInfo.CodecProfileLevel.AACObjectELD else MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_IS_ADTS, 0)
                    setByteBuffer("csd-0", ByteBuffer.wrap(asc))
                }
                val codec = MediaCodec.createDecoderByType(MIME)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    MediaCodecAac(codec)
                } catch (e: Exception) { runCatching { codec.release() }; throw e }
            } catch (e: Exception) {
                app.deixis.diag.Log.w("airplay", "декодер AAC на этом устройстве не открылся: звук AirPlay без AAC", e)
                null
            }
        }
    }
}
