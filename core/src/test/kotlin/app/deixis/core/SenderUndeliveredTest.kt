package app.deixis.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Команда в мёртвое соединение не считается доставленной; токен «не знаю» один раз сопряжение не стирает. */
class SenderUndeliveredTest {
    private val dir = createTempDirectory("undelivered").toFile()
    private val core = ReceiverCore(ReceiverInfo("tv-1", "Зал", "test", "0"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()))
    private val server = ReceiverServer(core, port = 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** «Дыра»: пересылает байты между пультом и экраном, а после [cut] молча глотает их, не закрывая сокеты (Wi-Fi пропал). */
    private class BlackHole(private val target: Int) {
        private val listener = java.net.ServerSocket(0)
        @Volatile var cut = false
        val port get() = listener.localPort
        private val sockets = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()

        init {
            Thread {
                while (!listener.isClosed) {
                    val a = try { listener.accept() } catch (e: Exception) { break }
                    val b = java.net.Socket("127.0.0.1", target)
                    sockets += a; sockets += b
                    pump(a, b); pump(b, a)
                }
            }.apply { isDaemon = true }.start()
        }

        private fun pump(from: java.net.Socket, to: java.net.Socket) = Thread {
            val buf = ByteArray(8192)
            try {
                while (true) {
                    val n = from.getInputStream().read(buf)
                    if (n < 0) break
                    if (!cut) { to.getOutputStream().write(buf, 0, n); to.getOutputStream().flush() }
                }
            } catch (e: Exception) { }
        }.apply { isDaemon = true }.start()

        fun close() { runCatching { listener.close() }; sockets.forEach { runCatching { it.close() } } }
    }

    private var hole: BlackHole? = null

    @AfterTest
    fun stop() { hole?.close(); scope.cancel(); server.stop() }

    @Test
    fun commandAfterLastPongIsUndeliveredWhenLinkDies() = runBlocking {
        val port = server.start()
        val token = SenderClient("127.0.0.1", port, "Телефон", scope).pair(core.pairing.pin)
        val via = BlackHole(port).also { hole = it }
        val c = SenderClient("127.0.0.1", via.port, "Телефон", scope)
        c.connect(token)
        withTimeout(10_000) { c.connection.first { it is Connection.Connected } }
        // Показ прошёл при живой связи: после следующих ping/pong он подтверждён.
        assertTrue(c.show(TextContent("до")))
        delay(2_500)
        // Экран пропал (питание), пульт об этом ещё не знает: связь формально есть, команда уходит в пустоту.
        via.cut = true
        assertTrue(c.mode(Mode.BLACK))
        withTimeout(15_000) { c.connection.first { it is Connection.Lost } }
        val lost = c.takeUndelivered()
        assertTrue(lost.any { it is SetMode }, "режим после обрыва — недоставленный: $lost")
        assertTrue(lost.none { it is Show }, "подтверждённый показ не считается потерянным: $lost")
        assertTrue(c.takeUndelivered().isEmpty(), "список отдаётся один раз")
        c.close()
    }

    @Test
    fun unknownTokenIsDeniedOnlyAfterSecondAnswer() = runBlocking {
        val port = server.start()
        val c = SenderClient("127.0.0.1", port, "Телефон", scope)
        val seen = java.util.concurrent.ConcurrentLinkedQueue<Connection>()
        val job = scope.launch { c.connection.collect { seen += it } }
        c.connect("0".repeat(64))
        withTimeout(15_000) { c.connection.first { it is Connection.Denied } }
        assertEquals(Connection.Denied(DenyReason.UNKNOWN_TOKEN), c.connection.value)
        // Между двумя ответами связь была в состоянии «потеряна», а не «отказано».
        assertTrue(seen.any { it is Connection.Lost }, "первый ответ не окончателен: $seen")
        job.cancel()
        c.close()
    }
}
