package app.deixis.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.ServerSocket
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Экран сменил адрес: пульт, потерявший связь, переходит на новый адрес, а не стучится по старому. */
class SenderRelocateTest {
    private val dir = createTempDirectory("relocate").toFile()
    private val id = TlsIdentity.loadOrCreate(File(dir, "tls"))
    private val core = ReceiverCore(ReceiverInfo("tv-1", "Зал", "test", "0"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()))
    private val server = ReceiverServer(core, port = 0, tls = id, tlsPort = 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterTest
    fun stop() { scope.cancel(); server.stop() }

    @Test
    fun lostClientMovesToNewAddress() = runBlocking {
        val port = server.start()
        val token = SenderClient("127.0.0.1", port, "Телефон", scope).pair(core.pairing.pin)
        val dead = ServerSocket(0).use { it.localPort }
        // Экран найден по другому адресу: отпечаток его сертификата уже запомнен (иначе перейти на непроверенный адрес нельзя).
        val c = SenderClient("127.0.0.1", dead, "Телефон", scope, dead, id.fingerprint)
        c.connect(token)
        withTimeout(10_000) { c.connection.first { it is Connection.Lost } }
        assertTrue(c.relocate("127.0.0.1", port))
        assertEquals(port, c.port)
        withTimeout(10_000) { c.connection.first { it is Connection.Connected } }
        // Тот же адрес повторно — ничего не меняется; пока связь есть, адрес не трогается.
        assertFalse(c.relocate("127.0.0.1", port))
        assertFalse(c.relocate("127.0.0.2", port))
        assertEquals("127.0.0.1", c.host)
        c.close()
    }

    @Test
    fun withoutFingerprintTheAddressIsNotChanged() = runBlocking {
        val port = server.start()
        val dead = ServerSocket(0).use { it.localPort }
        val c = SenderClient("127.0.0.1", dead, "Телефон", scope)
        assertFalse(c.relocate("127.0.0.1", port), "адрес нечем проверить: токен не уходит на непроверенный адрес")
        assertEquals(dead, c.port)
    }

    @Test
    fun untrustedScreenIsRetriedAtNewAddress() = runBlocking {
        val port = server.start()
        val token = SenderClient("127.0.0.1", port, "Телефон", scope).pair(core.pairing.pin)
        val other = TlsIdentity.loadOrCreate(createTempDirectory("other").toFile())
        // Отпечаток в памяти пульта — не этого экрана: «чужой сертификат».
        val c = SenderClient("127.0.0.1", port, "Телефон", scope, core.tls!!.port, other.fingerprint)
        c.connect(token)
        withTimeout(10_000) { c.connection.first { it is Connection.Denied } }
        assertEquals(Connection.Denied(DenyReason.UNTRUSTED_SCREEN), c.connection.value)
        // Новый адрес отказ снимает: подключение начинается заново (здесь отпечаток по-прежнему чужой — отказ повторится).
        assertTrue(c.relocate("127.0.0.2", port))
        assertEquals("127.0.0.2", c.host)
        assertFalse(c.relocate("127.0.0.2", port), "тот же адрес повторно — без перезапуска")
        c.close()
    }

    @Test
    fun localScreenKeepsItsAddress() {
        val c = SenderClient("127.0.0.1", 1, "Телефон", scope).apply { sameDevice = true }
        assertFalse(c.relocate("10.0.0.5", 47820))
    }
}
