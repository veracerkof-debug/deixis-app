package app.deixis.core.airplay

import app.deixis.core.AudioChunk
import app.deixis.core.AudioFormat
import app.deixis.core.MirrorSink
import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Подтверждение оператором и звук: «iPhone» по настоящему TCP и UDP. */
class AirPlayAccessTest {
    private val rnd = SecureRandom()

    private class Sink : MirrorSink {
        val events = LinkedBlockingQueue<String>()
        val audio = LinkedBlockingQueue<AudioChunk>()
        override fun config(annexB: ByteArray, width: Int, height: Int) { events += "config" }
        override fun frame(annexB: ByteArray, key: Boolean, ptsUs: Long) { events += "frame key=$key" }
        override fun audio(chunk: AudioChunk) { audio += chunk }
        override fun stopped() { events += "stopped" }
    }

    /** Уже прошедший сопряжение «iPhone»: ключ звука и видео, порты потоков. */
    private class Phone(val rtsp: Rtsp, val key: ByteArray, val iv: ByteArray, val mirrorPort: Int, val audioPort: Int)

    private class Rtsp(port: Int) : AutoCloseable {
        val socket = Socket(InetAddress.getLoopbackAddress(), port)
        private val input = BufferedInputStream(socket.getInputStream())
        private var cseq = 0

        fun call(method: String, url: String, body: ByteArray = ByteArray(0)): Pair<Int, ByteArray> {
            socket.getOutputStream().apply {
                write("$method $url RTSP/1.0\r\nCSeq: ${++cseq}\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray()); write(body); flush()
            }
            val head = ByteArrayOutputStream()
            while (!head.toString().endsWith("\r\n\r\n")) head.write(input.read().also { check(it >= 0) { "закрыто" } })
            val text = head.toString()
            val len = Regex("Content-Length: (\\d+)").find(text)!!.groupValues[1].toInt()
            val out = ByteArray(len); var r = 0
            while (r < len) r += input.read(out, r, len - r)
            return text.substringAfter(" ").substringBefore(" ").toInt() to out
        }

        fun isClosedByServer(timeoutMs: Int): Boolean {
            socket.soTimeout = timeoutMs
            return try { input.read() < 0 } catch (_: java.net.SocketTimeoutException) { false } catch (_: java.io.IOException) { true }
        }

        override fun close() = socket.close()
    }

    private fun connect(server: AirPlayServer, name: String = "Алексей iPhone", audioCt: Long? = null): Phone {
        val c = Rtsp(server.port)
        val edSeed = ByteArray(32).also(rnd::nextBytes)
        val ed = ByteArray(32).also { Ed25519.generatePublicKey(edSeed, 0, it, 0) }
        c.call("POST", "/pair-setup", ed)
        val x = ByteArray(32).also(rnd::nextBytes)
        val xPub = ByteArray(32).also { X25519.scalarMultBase(x, 0, it, 0) }
        val r1 = c.call("POST", "/pair-verify", byteArrayOf(1, 0, 0, 0) + xPub + ed).second
        val serverX = r1.copyOfRange(0, 32)
        val secret = ByteArray(32).also { X25519.calculateAgreement(x, 0, serverX, 0, it, 0) }
        val sha = MessageDigest.getInstance("SHA-512")
        val ctr = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(sha.digest("Pair-Verify-AES-Key".toByteArray() + secret).copyOf(16), "AES"),
                IvParameterSpec(sha.digest("Pair-Verify-AES-IV".toByteArray() + secret).copyOf(16)))
        }
        ctr.update(r1.copyOfRange(32, 96))
        val sig = ByteArray(64).also { val m = xPub + serverX; Ed25519.sign(edSeed, 0, m, 0, m.size, it, 0) }
        c.call("POST", "/pair-verify", byteArrayOf(0, 0, 0, 0) + ctr.update(sig))
        c.call("POST", "/fp-setup", ByteArray(16).also { it[4] = 3 })
        val m3 = ByteArray(164).also(rnd::nextBytes).also { it[4] = 3; it[12] = 1 }
        c.call("POST", "/fp-setup", m3)
        val ekey = ByteArray(72).also(rnd::nextBytes)
        val eiv = ByteArray(16).also(rnd::nextBytes)
        c.call("SETUP", "rtsp://x/1", Bplist.write(mapOf("ekey" to ekey, "eiv" to eiv, "timingPort" to 0L, "name" to name, "model" to "iPhone14,2")))
        val streams = ArrayList<Any?>()
        streams += mapOf("type" to 110L, "streamConnectionID" to 77L)
        if (audioCt != null) streams += mapOf("type" to 96L, "ct" to audioCt, "spf" to 352L)
        val setup = Bplist.parse(c.call("SETUP", "rtsp://x/1", Bplist.write(mapOf("streams" to streams))).second) as Map<*, *>
        val list = setup["streams"] as List<*>
        val mirror = ((list[0] as Map<*, *>)["dataPort"] as Long).toInt()
        val audio = if (audioCt != null) ((list[1] as Map<*, *>)["dataPort"] as Long).toInt() else 0
        return Phone(c, airPlaySessionKey(FairPlay.decryptKey(m3, ekey), secret), eiv, mirror, audio)
    }

    private fun packet(type: Int, option: Int, payload: ByteArray, w: Float = 0f, h: Float = 0f): ByteArray {
        val hdr = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(0, payload.size); hdr.put(4, type.toByte()); hdr.put(6, option.toByte())
        hdr.putFloat(56, w); hdr.putFloat(60, h)
        return hdr.array() + payload
    }

    private fun sendPicture(p: Phone, out: java.io.OutputStream) {
        val enc = MirrorCipher(p.key, 77L)
        val sps = byteArrayOf(0x67, 0x42, 0, 0x1f); val pps = byteArrayOf(0x68, 1)
        out.write(packet(1, 0x16, byteArrayOf(1, 0x42, 0, 0x1f, -1, -31, 0, 4) + sps + byteArrayOf(1, 0, 2) + pps, 1280f, 720f))
        val idr = byteArrayOf(0x65) + ByteArray(40) { it.toByte() }
        out.write(packet(0, 0, enc.decrypt(ByteBuffer.allocate(4).putInt(idr.size).array() + idr)))
        out.flush()
    }

    private fun server(sink: MirrorSink, approve: ((AirPlayGuest) -> Boolean)?): AirPlayServer =
        AirPlayServer("Зал", AirPlayIdentity.of(ByteArray(38).also(rnd::nextBytes)), sink, approve = approve).also {
            it.start(InetAddress.getLoopbackAddress(), preferredPort = 0, advertise = false)
        }

    @Test
    fun `отказ оператора закрывает соединение и ничего не выводит`() {
        val sink = Sink()
        val asked = LinkedBlockingQueue<AirPlayGuest>()
        server(sink) { asked += it; Thread.sleep(400); false }.use { s ->
            val p = connect(s)
            p.rtsp.use {
                Socket(InetAddress.getLoopbackAddress(), p.mirrorPort).use { d -> sendPicture(p, d.getOutputStream()) }
                val g = asked.poll(5, TimeUnit.SECONDS)!!
                assertEquals("Алексей iPhone", g.name)
                assertTrue(p.rtsp.isClosedByServer(5000), "после отказа соединение закрыто")
                assertNull(sink.events.poll(300, TimeUnit.MILLISECONDS), "в зал ничего не ушло")
            }
        }
    }

    @Test
    fun `до ответа оператора в зал ничего нет, после разрешения картинка появляется сразу`() {
        val sink = Sink()
        val answer = CountDownLatch(1)
        server(sink) { answer.await(10, TimeUnit.SECONDS) }.use { s ->
            val p = connect(s)
            p.rtsp.use {
                Socket(InetAddress.getLoopbackAddress(), p.mirrorPort).use { d ->
                    sendPicture(p, d.getOutputStream())
                    assertNull(sink.events.poll(600, TimeUnit.MILLISECONDS), "пока оператор думает — чёрный экран")
                    answer.countDown()
                    assertEquals("config", sink.events.poll(5, TimeUnit.SECONDS))
                    assertEquals("frame key=true", sink.events.poll(5, TimeUnit.SECONDS))
                }
            }
        }
    }

    @Test
    fun `звук ALAC доходит до приёмника, а повторный пакет пропускается`() {
        val sink = Sink()
        server(sink, null).use { s ->
            val p = connect(s, audioCt = 2)
            p.rtsp.use {
                Socket(InetAddress.getLoopbackAddress(), p.mirrorPort).use { d ->
                    sendPicture(p, d.getOutputStream())
                    assertEquals("config", sink.events.poll(5, TimeUnit.SECONDS))
                    // Кадр ALAC без сжатия: 2 канала, 352 отсчёта.
                    val frame = verbatimAlac(352)
                    fun rtp(seq: Int): ByteArray {
                        val enc = Cipher.getInstance("AES/CBC/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(p.key, "AES"), IvParameterSpec(p.iv)) }
                        val whole = frame.size and 0xF.inv()
                        val payload = enc.doFinal(frame, 0, whole) + frame.copyOfRange(whole, frame.size)
                        return ByteBuffer.allocate(12 + payload.size).put(0x80.toByte()).put(0x60).putShort(seq.toShort()).putInt(seq * 352).putInt(1).put(payload).array()
                    }
                    DatagramSocket().use { u ->
                        val to = InetAddress.getLoopbackAddress()
                        for (seq in listOf(10, 11, 11, 12)) rtp(seq).let { u.send(DatagramPacket(it, it.size, to, p.audioPort)) }
                    }
                    var frames = 0
                    while (true) { val c = sink.audio.poll(1, TimeUnit.SECONDS) ?: break; frames += c.pcm.size / AudioFormat.BYTES_PER_FRAME }
                    // 3 пакета по 352 отсчёта 44100 Гц → около 1149 отсчётов 48000 Гц.
                    assertTrue(frames in 1140..1160, "получено $frames отсчётов")
                }
            }
        }
    }

    /** Кадр ALAC «без сжатия»: звук — пила в обоих каналах. */
    private fun verbatimAlac(n: Int): ByteArray {
        val bits = StringBuilder()
        fun put(v: Int, w: Int) { for (i in w - 1 downTo 0) bits.append((v shr i) and 1) }
        put(1, 3); put(0, 4); put(0, 12); put(0, 1); put(0, 2); put(1, 1) // CPE, без сжатия
        for (i in 0 until n) { put((i * 50) and 0xFFFF, 16); put((-i * 30) and 0xFFFF, 16) }
        put(7, 3)
        while (bits.length % 8 != 0) bits.append('0')
        return ByteArray(bits.length / 8) { bits.substring(it * 8, it * 8 + 8).toInt(2).toByte() }
    }
}
