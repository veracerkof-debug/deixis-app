package app.deixis.core.airplay

import app.deixis.core.AacDecoder
import app.deixis.core.AacFactory
import app.deixis.core.AudioChunk
import app.deixis.core.AudioFormat
import app.deixis.core.MirrorSink
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AirPlayAudioTest {
    private val key = ByteArray(16) { (it * 7).toByte() }
    private val ivBytes = ByteArray(16) { (it * 3 + 1).toByte() }

    private fun fixtureFrames(): List<ByteArray> {
        val b = ByteBuffer.wrap(javaClass.getResourceAsStream("/airplay/alac-frames.bin")!!.readBytes())
        b.position(24)
        val n = b.int
        return List(n) { ByteArray(b.int).also(b::get) }
    }

    private fun rtp(seq: Int, ts: Long, plain: ByteArray, type: Int = 0x60): ByteArray {
        val whole = plain.size and 0xF.inv()
        val enc = Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ivBytes)) }
        val payload = (if (whole > 0) enc.doFinal(plain, 0, whole) else ByteArray(0)) + plain.copyOfRange(whole, plain.size)
        return ByteBuffer.allocate(12 + payload.size).put(0x80.toByte()).put(type.toByte()).putShort(seq.toShort()).putInt(ts.toInt()).putInt(5).put(payload).array()
    }

    @Test
    fun `пакеты расшифровываются, декодируются и режутся на куски не длиннее предела`() {
        val got = ArrayList<AudioChunk>()
        val a = AirPlayAudio(AirPlayAudio.CT_ALAC, 4096, key, ivBytes, null) { got += it }
        assertTrue(a.supported)
        val frames = fixtureFrames()
        var bytes = 0
        for ((i, f) in frames.withIndex()) { val p = rtp(100 + i, i * 4096L, f); a.packet(p, p.size) }
        for (c in got) { assertTrue(c.pcm.size <= AudioFormat.MAX_CHUNK_BYTES); assertEquals(0, c.pcm.size % 4); bytes += c.pcm.size }
        // 8292 отсчёта при 44100 Гц → около 9025 при 48000 Гц.
        val frames48 = bytes / 4
        assertTrue(frames48 in 9000..9050, "отсчётов $frames48")
    }

    @Test
    fun `повторные, старые и чужие пакеты и мусор пропускаются`() {
        var n = 0
        val a = AirPlayAudio(AirPlayAudio.CT_ALAC, 4096, key, ivBytes, null) { n++ }
        val f = fixtureFrames()[2]
        val p10 = rtp(10, 0, f); val p9 = rtp(9, 0, f); val p11 = rtp(11, 0, f, type = 0x56)
        a.packet(p10, p10.size); val first = n
        assertTrue(first > 0)
        a.packet(p10, p10.size); a.packet(p9, p9.size); a.packet(p11, p11.size)
        a.packet(ByteArray(5), 5); a.packet(ByteArray(300) { 1 }, 300)
        assertEquals(first, n)
        val p12 = rtp(12, 0, f); a.packet(p12, p12.size)
        assertTrue(n > first)
    }

    @Test
    fun `счёт номеров переходит через 65535`() {
        var n = 0
        val a = AirPlayAudio(AirPlayAudio.CT_ALAC, 4096, key, ivBytes, null) { n++ }
        val f = fixtureFrames()[2]
        for (seq in listOf(65534, 65535, 0, 1)) { val p = rtp(seq, 0, f); a.packet(p, p.size) }
        assertTrue(n >= 4)
    }

    @Test
    fun `AAC без декодера платформы не играется и не падает`() {
        var n = 0
        val a = AirPlayAudio(AirPlayAudio.CT_AAC_ELD, 480, key, ivBytes, null) { n++ }
        assertFalse(a.supported)
        val p = rtp(1, 0, ByteArray(100)); a.packet(p, p.size)
        assertEquals(0, n)
    }

    @Test
    fun `AAC идёт через декодер платформы`() {
        val asc = ArrayList<ByteArray>()
        val factory = AacFactory { asc += it; object : AacDecoder {
            override fun decode(frame: ByteArray) = ByteArray(480 * 4)
            override fun close() {}
        } }
        var bytes = 0
        val a = AirPlayAudio(AirPlayAudio.CT_AAC_ELD, 480, key, ivBytes, factory) { bytes += it.pcm.size }
        val p = rtp(1, 0, ByteArray(100)); a.packet(p, p.size)
        assertContentEquals(AirPlayAudio.ASC_AAC_ELD, asc.single())
        assertTrue(bytes in 520 * 4..525 * 4)
    }

    @Test
    fun `громкость iPhone ослабляет звук`() {
        assertEquals(1f, AirPlayAudio.gainFromDb(0f))
        assertEquals(0f, AirPlayAudio.gainFromDb(-144f))
        assertEquals(0.0316f, AirPlayAudio.gainFromDb(-30f), 0.001f)
        val src = ByteArray(40) { if (it % 2 == 1) 0x10 else 0 } // 4096 в каждом отсчёте
        val loud = LinearResampler().process(src, 1f)
        val quiet = LinearResampler().process(src, 0.5f)
        fun last(b: ByteArray) = (b[b.size - 4].toInt() and 0xFF) or (b[b.size - 3].toInt() shl 8)
        assertEquals(last(loud) / 2.0, last(quiet).toDouble(), 2.0)
    }

    @Test
    fun `пересчёт 44100 в 48000 даёт нужное число отсчётов без щелчков`() {
        val r = LinearResampler()
        val src = ByteArray(4410 * 4)
        for (i in 0 until 4410) { val v = (i * 5).coerceAtMost(30000); src[i * 4] = v.toByte(); src[i * 4 + 1] = (v shr 8).toByte(); src[i * 4 + 2] = src[i * 4]; src[i * 4 + 3] = src[i * 4 + 1] }
        val out = ByteArrayOutputStreamHelper.concat(r.process(src.copyOfRange(0, 1000 * 4)), r.process(src.copyOfRange(1000 * 4, src.size)))
        val frames = out.size / 4
        assertTrue(frames in 4795..4805, "отсчётов $frames")
        // Монотонный подъём не прерывается на стыке пакетов.
        var prev = -1
        for (i in 0 until frames) { val v = (out[i * 4].toInt() and 0xFF) or (out[i * 4 + 1].toInt() shl 8); assertTrue(v >= prev, "скачок на $i"); prev = v }
    }

    @Test
    fun `затвор держит картинку до разрешения и повторяет её от последнего ключевого кадра`() {
        val log = ArrayList<String>()
        val gate = MirrorGate(object : MirrorSink {
            override fun config(annexB: ByteArray, width: Int, height: Int) { log += "config" }
            override fun frame(annexB: ByteArray, key: Boolean, ptsUs: Long) { log += "frame ${annexB[0]}${if (key) "K" else ""}" }
            override fun audio(chunk: AudioChunk) { log += "audio" }
            override fun stopped() { log += "stopped" }
        })
        gate.config(byteArrayOf(1), 10, 10)
        gate.frame(byteArrayOf(1), true, 0); gate.frame(byteArrayOf(2), false, 1)
        gate.frame(byteArrayOf(3), true, 2); gate.frame(byteArrayOf(4), false, 3)
        gate.audio(AudioChunk(0, ByteArray(4)))
        assertEquals(emptyList(), log)
        gate.allow()
        assertEquals(listOf("config", "frame 3K", "frame 4"), log)
        gate.audio(AudioChunk(0, ByteArray(4)))
        gate.stopped()
        assertEquals(listOf("config", "frame 3K", "frame 4", "audio", "stopped"), log)
        // Разрешение сохраняется: iPhone начал показ заново на том же соединении.
        gate.config(byteArrayOf(1), 10, 10)
        assertEquals("config", log.last())
    }

    private object ByteArrayOutputStreamHelper {
        fun concat(a: ByteArray, b: ByteArray) = a + b
    }
}
