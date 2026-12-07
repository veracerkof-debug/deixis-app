package app.deixis.desktop

/*
 * Звук AirPlay в AAC (AAC-ELD, AAC-LC) на компьютере: декодирует FFmpeg, который уже входит в установщик.
 * Порядок как у UxPlay (GStreamer avdec_aac с AudioSpecificConfig из SETUP), без копирования кода. См. NOTICE.
 */

import app.deixis.core.AacDecoder
import app.deixis.core.AacFactory
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_AAC
import org.bytedeco.ffmpeg.global.avcodec.AV_INPUT_BUFFER_PADDING_SIZE
import org.bytedeco.ffmpeg.global.avcodec.av_new_packet
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_decoder
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_frame
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_packet
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_FLT
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_FLTP
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_S16
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_S16P
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_default
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_log_set_level
import org.bytedeco.ffmpeg.global.avutil.AV_LOG_QUIET
import org.bytedeco.ffmpeg.global.avutil.av_malloc
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.FloatPointer
import org.bytedeco.javacpp.ShortPointer
import java.io.ByteArrayOutputStream

class FfmpegAac private constructor(asc: ByteArray) : AacDecoder {
    private val ctx: AVCodecContext
    private val packet: AVPacket = av_packet_alloc()
    private val frame: AVFrame = av_frame_alloc()
    private val extra: BytePointer

    init {
        av_log_set_level(AV_LOG_QUIET)
        val codec = avcodec_find_decoder(AV_CODEC_ID_AAC)
        if (codec == null) { av_frame_free(frame); av_packet_free(packet); throw IllegalStateException("Нет декодера AAC") }
        ctx = avcodec_alloc_context3(codec)
        // extradata выделяется av_malloc и дополняется нулями: так требует FFmpeg.
        val size = asc.size + AV_INPUT_BUFFER_PADDING_SIZE
        extra = BytePointer(av_malloc(size.toLong()))
        for (i in 0 until size) extra.put(i.toLong(), if (i < asc.size) asc[i] else 0)
        ctx.extradata(extra)
        ctx.extradata_size(asc.size)
        ctx.sample_rate(44_100)
        av_channel_layout_default(ctx.ch_layout(), 2)
        if (avcodec_open2(ctx, codec, null as AVDictionary?) < 0) {
            avcodec_free_context(ctx); av_frame_free(frame); av_packet_free(packet)
            throw IllegalStateException("Декодер AAC не открылся")
        }
    }

    /** Кадр AAC без заголовка → PCM 16 бит стерео. Может вернуть null: декодер ещё не выдал звук. */
    override fun decode(frame: ByteArray): ByteArray? {
        if (av_new_packet(packet, frame.size) < 0) return null
        packet.data().put(frame, 0, frame.size)
        val sent = avcodec_send_packet(ctx, packet)
        av_packet_unref(packet)
        if (sent < 0) return null
        var out: ByteArrayOutputStream? = null
        while (avcodec_receive_frame(ctx, this.frame) == 0) {
            val pcm = pcm() ?: continue
            (out ?: ByteArrayOutputStream().also { out = it }).write(pcm)
        }
        return out?.toByteArray()
    }

    /** Один выданный кадр FFmpeg: плавающая запятая или 16 бит, плоско или вперемешку → 16 бит, каналы чередуются. */
    private fun pcm(): ByteArray? {
        val n = frame.nb_samples()
        val ch = frame.ch_layout().nb_channels()
        if (n <= 0 || ch <= 0) return null
        val out = ByteArray(n * 4)
        fun put(i: Int, c: Int, v: Int) {
            val x = v.coerceIn(-32768, 32767)
            out[i * 4 + c * 2] = x.toByte(); out[i * 4 + c * 2 + 1] = (x shr 8).toByte()
        }
        when (frame.format()) {
            AV_SAMPLE_FMT_FLTP -> for (c in 0..1) {
                val p = FloatPointer(frame.data(minOf(c, ch - 1)))
                for (i in 0 until n) put(i, c, Math.round(p.get(i.toLong()) * 32768f))
            }
            AV_SAMPLE_FMT_FLT -> {
                val p = FloatPointer(frame.data(0))
                for (i in 0 until n) for (c in 0..1) put(i, c, Math.round(p.get((i * ch + minOf(c, ch - 1)).toLong()) * 32768f))
            }
            AV_SAMPLE_FMT_S16P -> for (c in 0..1) {
                val p = ShortPointer(frame.data(minOf(c, ch - 1)))
                for (i in 0 until n) put(i, c, p.get(i.toLong()).toInt())
            }
            AV_SAMPLE_FMT_S16 -> {
                val p = ShortPointer(frame.data(0))
                for (i in 0 until n) for (c in 0..1) put(i, c, p.get((i * ch + minOf(c, ch - 1)).toLong()).toInt())
            }
            else -> return null
        }
        return out
    }

    override fun close() {
        av_frame_free(frame)
        av_packet_free(packet)
        avcodec_free_context(ctx)
    }

    companion object {
        /** Фабрика для приёма AirPlay: нет библиотек FFmpeg или декодер не открылся — звука AAC не будет, картинка идёт. */
        val factory = AacFactory { asc ->
            runCatching { FfmpegAac(asc) }.onFailure { app.deixis.diag.Log.w("airplay", "декодер AAC недоступен: звук AirPlay без AAC", it) }.getOrNull()
        }
    }
}
