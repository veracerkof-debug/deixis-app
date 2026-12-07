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
    private val core = ReceiverCore(ReceiverInfo("tv-1", "Зал", "test", "0"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()))
    private val server = ReceiverServer(core, port = 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @AfterTest
    fun stop() { scope.cancel(); server.stop() }

    @Test
    fun lostClientMovesToNewAddress() = runBlocking {
        val port = server.start()
        val token = SenderClient("127.0.0.1", port, "Телефон", scope).pair(core.pairing.pin)
        val dead = ServerSocket(0).use { it.localPort }
        val c = SenderClient("127.0.0.1", dead, "Телефон", scope)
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
    fun localScreenKeepsItsAddress() {
        val c = SenderClient("127.0.0.1", 1, "Телефон", scope).apply { sameDevice = true }
        assertFalse(c.relocate("10.0.0.5", 47820))
    }
}
