package app.deixis.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Питание с дистанции (Dev): права администратора, подтверждение «опасных» действий, список поддерживаемых. */
class AudioOutRoutesTest {
    private val dir = createTempDirectory("audioout").toFile()
    private val key = "ABCD-EFGH-JKLM-NPQR"
    private val pairing = Pairing(MemoryTokenStore()).also { it.setPolicy(AccessPolicy(ecosystemKey = key)) }
    private val core = ReceiverCore(ReceiverInfo("pc", "Компьютер", "test", "0"), FileStore(File(dir, "files")), pairing)
    private val server = ReceiverServer(core, port = 0)
    private val http = HttpClient(CIO) { expectSuccess = false }
    private val done = CopyOnWriteArrayList<PowerAction>()
    private var port = 0
    private lateinit var admin: String

    private val fake = object : PowerControl {
        override val supported = setOf(PowerAction.SCREEN_OFF, PowerAction.LOCK, PowerAction.SHUTDOWN)
        override suspend fun perform(action: PowerAction): Boolean { done += action; return true }
    }

    @BeforeTest
    fun start() = runBlocking {
        port = server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        admin = SenderClient("127.0.0.1", port, "пульт", scope).apply { edition = "dev" }.let { c -> c.pair(Ecosystem.proof(key, "пульт")).also { c.close() } }
        scope.cancel()
    }

    @AfterTest
    fun stop() { http.close(); server.stop() }

    private val host = object : AudioOutHost {
        var sel: String? = null
        override fun devices() = listOf("Колонки", "USB")
        override fun selected() = sel
        override fun select(name: String?) { sel = name }
    }
    private suspend fun put(q: String, token: String? = admin) = http.put("http://127.0.0.1:$port/api/audio-out$q") { token?.let { header("Authorization", "Bearer $it") } }.status

    @Test
    fun absentWithoutHost() = runBlocking {
        assertEquals(HttpStatusCode.NotFound, http.get("http://127.0.0.1:$port/api/audio-out") { header("Authorization", "Bearer $admin") }.status)
    }

    @Test
    fun adminSelectsKnownDeviceOnly() = runBlocking {
        core.audioOut = host
        val r = http.get("http://127.0.0.1:$port/api/audio-out") { header("Authorization", "Bearer $admin") }
        assertEquals(listOf("Колонки", "USB"), DeixisJson.decodeFromString(AudioOutState.serializer(), r.bodyAsText()).devices)
        assertEquals(HttpStatusCode.OK, put("?name=USB"))
        assertEquals("USB", host.sel)
        assertEquals(HttpStatusCode.BadRequest, put("?name=нет"))
        assertEquals("USB", host.sel)
        assertEquals(HttpStatusCode.OK, put("?name="))
        assertNull(host.sel)
        assertEquals(HttpStatusCode.Unauthorized, put("?name=USB", token = null))
    }
}
