package app.deixis.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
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
class PowerRoutesTest {
    private val dir = createTempDirectory("power").toFile()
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

    private suspend fun post(q: String, token: String? = admin) = http.post("http://127.0.0.1:$port/api/power$q") { token?.let { header("Authorization", "Bearer $it") } }.status
    private suspend fun waitFor(n: Int) { repeat(40) { if (done.size >= n) return; delay(50) } }

    @Test
    fun withoutPowerControlRouteIsAbsent() = runBlocking {
        assertEquals(HttpStatusCode.NotFound, post("?action=lock"))
        assertEquals(HttpStatusCode.NotFound, http.get("http://127.0.0.1:$port/api/power") { header("Authorization", "Bearer $admin") }.status)
    }

    @Test
    fun adminCanListAndLock() = runBlocking {
        core.power = fake
        val r = http.get("http://127.0.0.1:$port/api/power") { header("Authorization", "Bearer $admin") }
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals(setOf("screen-off", "lock", "shutdown"), DeixisJson.decodeFromString(PowerState.serializer(), r.bodyAsText()).actions.toSet())
        assertEquals(HttpStatusCode.Accepted, post("?action=lock"))
        waitFor(1)
        assertEquals(listOf(PowerAction.LOCK), done.toList())
    }

    @Test
    fun anonymousAndGuestAreRefused() = runBlocking {
        core.power = fake
        assertEquals(HttpStatusCode.Unauthorized, post("?action=lock", token = null))
        pairing.setPolicy(AccessPolicy(AccessMode.OPEN))
        val guest = (pairing.pair("", "гость") as Pairing.Result.Ok).token
        assertEquals(HttpStatusCode.Unauthorized, post("?action=lock", token = guest))
        delay(600)
        assertTrue(done.isEmpty())
    }

    @Test
    fun dangerousNeedsConfirm() = runBlocking {
        core.power = fake
        assertEquals(HttpStatusCode.Conflict, post("?action=shutdown"))
        delay(600)
        assertTrue(done.isEmpty(), "без confirm=1 выключение не исполняется")
        assertEquals(HttpStatusCode.Accepted, post("?action=shutdown&confirm=1"))
        waitFor(1)
        assertEquals(listOf(PowerAction.SHUTDOWN), done.toList())
    }

    @Test
    fun unsupportedUnknownAndWakeAreRefused() = runBlocking {
        core.power = fake
        assertEquals(HttpStatusCode.NotFound, post("?action=sleep"))
        assertEquals(HttpStatusCode.BadRequest, post("?action=nope"))
        assertEquals(HttpStatusCode.BadRequest, post("?action=wake"), "будит пульт магическим пакетом, не экран")
        assertEquals(HttpStatusCode.BadRequest, post(""))
        delay(600)
        assertTrue(done.isEmpty())
    }

    @Test
    fun wakeOnLanPacket() {
        val mac = WakeOnLan.parseMac("AA:bb:cc:dd:ee:0f")!!
        val p = WakeOnLan.packet(mac)
        assertEquals(102, p.size)
        assertContentEquals(ByteArray(6) { 0xFF.toByte() }, p.copyOf(6))
        assertContentEquals(mac, p.copyOfRange(96, 102))
        assertNull(WakeOnLan.parseMac("не-mac"))
        assertNull(WakeOnLan.parseMac("aa:bb:cc:dd:ee"))
        assertEquals("192.168.1.255", WakeOnLan.subnetBroadcast("192.168.1.20"))
        assertNull(WakeOnLan.subnetBroadcast("fe80::1"))
    }
}
