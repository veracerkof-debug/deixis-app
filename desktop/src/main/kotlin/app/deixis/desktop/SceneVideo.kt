package app.deixis.desktop

import app.deixis.core.SceneBackground
import app.deixis.core.effects.SceneRenderer
import app.deixis.core.effects.SceneText
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_FLAG_GLOBAL_HEADER
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_encoder
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_encoder_by_name
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_parameters_from_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_packet
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_frame
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_rescale_ts
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.AV_CODEC_ID_H264
import org.bytedeco.ffmpeg.global.avformat.AVFMT_GLOBALHEADER
import org.bytedeco.ffmpeg.global.avformat.AVIO_FLAG_WRITE
import org.bytedeco.ffmpeg.global.avformat.av_interleaved_write_frame
import org.bytedeco.ffmpeg.global.avformat.av_write_trailer
import org.bytedeco.ffmpeg.global.avformat.avformat_alloc_output_context2
import org.bytedeco.ffmpeg.global.avformat.avformat_free_context
import org.bytedeco.ffmpeg.global.avformat.avformat_new_stream
import org.bytedeco.ffmpeg.global.avformat.avformat_write_header
import org.bytedeco.ffmpeg.global.avformat.avio_closep
import org.bytedeco.ffmpeg.global.avformat.avio_open
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EAGAIN
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGRA
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_YUV420P
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_frame_get_buffer
import org.bytedeco.ffmpeg.global.avutil.av_frame_make_writable
import org.bytedeco.ffmpeg.global.avutil.av_make_q
import org.bytedeco.ffmpeg.global.swscale.SWS_BILINEAR
import org.bytedeco.ffmpeg.global.swscale.sws_freeContext
import org.bytedeco.ffmpeg.global.swscale.sws_getContext
import org.bytedeco.ffmpeg.global.swscale.sws_scale
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.PointerPointer
import java.io.File
import java.nio.ByteOrder

/**
 * Живой фон в видеофайл: для слабых экранов (проектор, дешёвый ТВ-бокс, интерактивная панель), которые сцену
 * сами не потянут, а видеофон играют нормально. Считает сильное устройство (компьютер), файл уходит на экран
 * как обычный видеофон темы. Ролик зациклен без шва: последние кадры плавно переходят в первые.
 * Кодер — H.264 из сборки FFmpeg (libopenh264, лицензия BSD), запасной — MPEG-4; MP4 играет любое устройство.
 */
object SceneVideo {
    /** Есть ли чем кодировать. */
    val available: Boolean get() = runCatching { encoder() != null }.getOrDefault(false)

    private fun encoder() = avcodec_find_encoder_by_name("libopenh264") ?: avcodec_find_encoder(AV_CODEC_ID_H264) ?: avcodec_find_encoder_by_name("mpeg4")

    /**
     * Нарисовать ролик [loopSec] секунд для [bg] в [out]. Энергия постоянная ([SceneBackground.energy]): ролик не слышит зал.
     * [onProgress] — доля готового 0…1. Возвращает true, если файл готов; при сбое файл удаляется.
     */
    fun render(bg: SceneBackground, out: File, w: Int = 960, h: Int = 540, fps: Int = 15, loopSec: Double = 8.0, fadeSec: Double = 1.5, onProgress: (Float) -> Unit = {}): Boolean {
        val scene = SceneText.sceneFor(bg) ?: return false
        val codec = encoder() ?: return false
        val fade = (fadeSec * fps).toInt().coerceAtLeast(2)
        val total = (loopSec * fps).toInt() + fade          // кадров сцены всего; в файл идут total - fade
        val outFrames = total - fade
        val renderer = SceneRenderer(scene, w, h, 192)
        renderer.quiet = bg.quiet?.toDouble() ?: scene.quiet
        renderer.jumpEnergy(bg.energy.toDouble())

        var oc: AVFormatContext? = null
        var ctx: AVCodecContext? = null
        val pkt = av_packet_alloc()
        val src = av_frame_alloc()
        val dst = av_frame_alloc()
        var sws: org.bytedeco.ffmpeg.swscale.SwsContext? = null
        var ok = false
        try {
            out.parentFile?.mkdirs()
            oc = AVFormatContext(null)
            if (avformat_alloc_output_context2(oc, null, "mp4", out.path) < 0) return false
            val st = avformat_new_stream(oc, null) ?: return false
            ctx = avcodec_alloc_context3(codec)
            ctx.width(w); ctx.height(h)
            ctx.time_base(av_make_q(1, fps)); ctx.framerate(av_make_q(fps, 1))
            ctx.pix_fmt(AV_PIX_FMT_YUV420P)
            ctx.gop_size(fps * 2)
            ctx.bit_rate(1_800_000L)
            if (oc.oformat().flags() and AVFMT_GLOBALHEADER != 0) ctx.flags(ctx.flags() or AV_CODEC_FLAG_GLOBAL_HEADER)
            if (avcodec_open2(ctx, codec, null as org.bytedeco.ffmpeg.avutil.AVDictionary?) < 0) return false
            if (avcodec_parameters_from_context(st.codecpar(), ctx) < 0) return false
            st.time_base(ctx.time_base())
            val pb = org.bytedeco.ffmpeg.avformat.AVIOContext(null)
            if (avio_open(pb, out.path, AVIO_FLAG_WRITE) < 0) return false
            oc.pb(pb)
            if (avformat_write_header(oc, null as org.bytedeco.ffmpeg.avutil.AVDictionary?) < 0) return false

            src.format(AV_PIX_FMT_BGRA); src.width(w); src.height(h)
            dst.format(AV_PIX_FMT_YUV420P); dst.width(w); dst.height(h)
            if (av_frame_get_buffer(src, 1) < 0 || av_frame_get_buffer(dst, 0) < 0) return false
            sws = sws_getContext(w, h, AV_PIX_FMT_BGRA, w, h, AV_PIX_FMT_YUV420P, SWS_BILINEAR, null, null, null as DoublePointer?) ?: return false

            val pixels = IntArray(w * h)
            val head = ArrayList<IntArray>(fade)
            var pts = 0L

            fun drain(flush: Boolean) {
                var r = avcodec_send_frame(ctx, if (flush) null else dst)
                if (r < 0 && r != AVERROR_EOF) error("кодер не принял кадр ($r)")
                while (true) {
                    r = avcodec_receive_packet(ctx, pkt)
                    if (r == AVERROR_EAGAIN() || r == AVERROR_EOF) break
                    if (r < 0) error("кодер вернул ошибку ($r)")
                    av_packet_rescale_ts(pkt, ctx.time_base(), st.time_base())
                    pkt.stream_index(st.index())
                    av_interleaved_write_frame(oc, pkt)
                    av_packet_unref(pkt)
                }
            }

            fun write(px: IntArray) {
                val buf = src.data(0).capacity(src.linesize(0).toLong() * h).asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer()
                buf.put(px, 0, w * h)
                av_frame_make_writable(dst)
                sws_scale(sws, PointerPointer<org.bytedeco.javacpp.Pointer>(src), src.linesize(), 0, h, PointerPointer<org.bytedeco.javacpp.Pointer>(dst), dst.linesize())
                dst.pts(pts++)
                drain(false)
            }

            for (i in 0 until total) {
                renderer.advance(1.0 / fps, bg.energy.toDouble())
                renderer.render(pixels, null)
                when {
                    i < fade -> head += pixels.copyOf()                       // начало: нужно для шва, в файл не идёт
                    i < outFrames -> write(pixels)                            // середина: как есть
                    else -> {                                                 // хвост: плавный переход в начало
                        val j = i - outFrames
                        val a = (j + 1).toFloat() / fade
                        val h0 = head[j]
                        for (k in pixels.indices) pixels[k] = mix(pixels[k], h0[k], a)
                        write(pixels)
                    }
                }
                if (i % 5 == 0) onProgress(i.toFloat() / total)
            }
            drain(true)
            av_write_trailer(oc)
            ok = true
        } catch (e: Throwable) {
            app.deixis.diag.Log.w("scenevideo", "видео из живого фона не вышло", e)
        } finally {
            runCatching { sws?.let { sws_freeContext(it) } }
            runCatching { av_frame_free(src); av_frame_free(dst) }
            runCatching { av_packet_free(pkt) }
            runCatching { ctx?.let { avcodec_free_context(it) } }
            runCatching { oc?.let { c -> if (c.pb() != null && !c.pb().isNull) avio_closep(c.pb()); avformat_free_context(c) } }
            if (!ok) out.delete()
        }
        return ok
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int { val x = (a shr shift) and 255; val y = (b shr shift) and 255; return (x + (y - x) * t).toInt().coerceIn(0, 255) shl shift }
        return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }
}
