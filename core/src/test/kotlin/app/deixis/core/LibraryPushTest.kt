package app.deixis.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** PUT /api/library: телефон отдаёт библиотеку компьютеру — только администратору, через хук ядра. */
class LibraryPushTest {
    @Test
    fun adminPushLandsInInboxAndStrangerIsRefused() = runBlocking {
        val dir = createTempDirectory("libpush").toFile()
        val core = ReceiverCore(ReceiverInfo("pc", "Компьютер", "test", "0"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()))
        val server = ReceiverServer(core, port = 0)
        val port = server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val c = SenderClient("127.0.0.1", port, "Телефон", scope)
            c.connect(c.pair(core.pairing.pin))
            withTimeout(5_000) { while (c.connection.value !is Connection.Connected) delay(20) }
            assertFalse(c.pushLibrary("""{"items":[]}"""), "экран без библиотеки не принимает")
            val got = mutableListOf<String>()
            core.libraryInbox = { got += it; true }
            assertTrue(c.pushLibrary("""{"items":[]}"""))
            assertEquals(listOf("""{"items":[]}"""), got)
            val stranger = HttpClient(CIO)
            val code = stranger.put("http://127.0.0.1:$port/api/library") { setBody("{}") }.status.value
            stranger.close()
            assertEquals(401, code, "без сопряжения — нет")
            assertEquals(1, got.size)
            c.close()
        } finally {
            scope.cancel(); server.stop()
        }
    }
}
