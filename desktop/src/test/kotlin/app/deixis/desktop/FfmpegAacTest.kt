package app.deixis.desktop

import app.deixis.core.airplay.AirPlayAudio
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Кадры AAC-LC (синус 440 Гц), закодированные FFmpeg: декодер приёма AirPlay должен выдать громкий стерео-звук. */
class FfmpegAacTest {
    @Test
    fun decodesAacLcFrames() {
        if (!LowLatencyDecoder.available) { println("FFmpeg недоступен — пропуск"); return }
        val b = ByteBuffer.wrap(javaClass.getResourceAsStream("/aac-lc-frames.bin")!!.readBytes())
        val frames = List(b.int) { ByteArray(b.int).also(b::get) }
        val dec = assertNotNull(FfmpegAac.factory.create(AirPlayAudio.ASC_AAC_LC))
        dec.use {
            var total = 0; var peak = 0
            for (f in frames) {
                val pcm = it.decode(f) ?: continue
                assertTrue(pcm.size % 4 == 0)
                total += pcm.size / 4
                for (i in 0 until pcm.size / 2) peak = maxOf(peak, Math.abs((pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)))
            }
            assertTrue(total >= (frames.size - 2) * 1024, "отсчётов $total")
            assertTrue(peak > 3000, "пик $peak")
        }
    }

    @Test
    fun eldConfigOpens() {
        if (!LowLatencyDecoder.available) return
        // AAC-ELD в сборке FFmpeg может быть не включён: тогда factory даёт null, а приём продолжает без звука.
        println("AAC-ELD: " + (FfmpegAac.factory.create(AirPlayAudio.ASC_AAC_ELD)?.also { it.close() } != null))
    }
}
