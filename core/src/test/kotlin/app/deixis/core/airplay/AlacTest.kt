package app.deixis.core.airplay

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * ALAC без потерь: кадры закодированы кодером ALAC из FFmpeg (3 кадра, последний неполный), эталон — то же аудио,
 * декодированное FFmpeg. Совпадение должно быть побитовым.
 */
class AlacTest {
    private fun fixture(): Pair<AlacConfig, List<ByteArray>> {
        val b = ByteBuffer.wrap(javaClass.getResourceAsStream("/airplay/alac-frames.bin")!!.readBytes())
        val cookie = ByteArray(24).also(b::get)
        val n = b.int
        val frames = List(n) { ByteArray(b.int).also(b::get) }
        return AlacConfig.fromCookie(cookie)!! to frames
    }

    @Test
    fun `декодирует кадры FFmpeg без потерь`() {
        val (cfg, frames) = fixture()
        assertEquals(4096, cfg.frameLength)
        val dec = AlacDecoder(cfg)
        val out = java.io.ByteArrayOutputStream()
        for (f in frames) out.write(assertNotNull(dec.decode(f)))
        val ref = javaClass.getResourceAsStream("/airplay/alac-ref.pcm")!!.readBytes()
        assertEquals(ref.size, out.size())
        assertContentEquals(ref, out.toByteArray())
    }

    @Test
    fun `кадры независимы друг от друга`() {
        val (cfg, frames) = fixture()
        val a = AlacDecoder(cfg).decode(frames[1])
        val b = AlacDecoder(cfg).also { it.decode(frames[0]) }.decode(frames[1])
        assertContentEquals(a, b)
    }

    @Test
    fun `испорченный и обрезанный пакет не роняет`() {
        val (cfg, frames) = fixture()
        val dec = AlacDecoder(cfg)
        assertNull(dec.decode(frames[0].copyOf(40)))
        assertNull(dec.decode(ByteArray(0)))
        assertNull(dec.decode(ByteArray(50) { 0x5A }))
        assertNotNull(dec.decode(frames[0])) // после мусора декодер работает
    }

    @Test
    fun `куки iPhone разбирается`() {
        val c = ByteArray(24)
        ByteBuffer.wrap(c).putInt(352).put(0).put(16).put(40).put(10).put(14).put(2).putShort(255).putInt(0).putInt(0).putInt(44100)
        val cfg = AlacConfig.fromCookie(c)!!
        assertEquals(352, cfg.frameLength); assertEquals(2, cfg.channels); assertEquals(44100, cfg.sampleRate)
        assertNull(AlacConfig.fromCookie(ByteArray(5)))
    }
}
