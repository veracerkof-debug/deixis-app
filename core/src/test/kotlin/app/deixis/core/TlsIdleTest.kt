package app.deixis.core

import java.net.ServerSocket
import javax.net.ssl.SSLContext
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

class TlsIdleTest {
    @Test
    fun silentConnectionIsClosedAndSlotFreed() {
        val id = TlsIdentity.loadOrCreate(createTempDirectory("tlsidle").toFile())
        // Внутренний вход: принимает и молчит.
        val inner = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val keep = mutableListOf<java.net.Socket>()
        Thread { while (!inner.isClosed) runCatching { keep += inner.accept() } }.apply { isDaemon = true }.start()
        val gw = TlsGateway(id, "127.0.0.1", 0, { inner.localPort }, maxConnections = 1, idleMs = 400)
        val port = gw.start()
        try {
            val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(PinnedTrustManager(id.fingerprint)), null) }
            val s = ctx.socketFactory.createSocket("127.0.0.1", port)
            s.soTimeout = 5_000
            val t0 = System.currentTimeMillis()
            // Без единого байта сторож закрывает соединение (чтение даёт конец потока или обрыв), а не ждёт вечно.
            val n = try { s.getInputStream().read() } catch (_: java.io.IOException) { -1 }
            assertEquals(-1, n)
            assert(System.currentTimeMillis() - t0 < 4_000)
            // Слот свободен: единственный разрешённый может войти снова.
            var ok = false
            val until = System.currentTimeMillis() + 3_000
            while (!ok && System.currentTimeMillis() < until) {
                val s2 = ctx.socketFactory.createSocket("127.0.0.1", port) as javax.net.ssl.SSLSocket
                s2.soTimeout = 5_000
                ok = runCatching { s2.startHandshake() }.isSuccess
                s2.close()
                if (!ok) Thread.sleep(50)
            }
            assert(ok) { "слот шлюза не освободился" }
        } finally {
            gw.stop(); inner.close()
        }
    }
}
