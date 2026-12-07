package app.deixis.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Роль «приглашённый докладчик»: гость по одноразовой ссылке со сроком; гость не управляет экраном, админ управляет. */
class GuestInviteTest {
    private val ip = "192.168.1.40"

    @Test
    fun inviteGivesGuestTokenWithExpiry() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        val issued = p.issueGuestInvite()
        assertEquals(Pairing.GUEST_CODE_LENGTH, issued.code.length)
        assertEquals(now + Pairing.GUEST_INVITE_TTL_MS, issued.expiresAt)
        val r = assertIs<Pairing.Result.Ok>(p.pair(issued.code, "Докладчик", ip))
        assertTrue(p.isValid(r.token))
        assertTrue(p.isGuest(r.token), "по приглашению входит гость, не админ")
        assertFalse(p.isDev(r.token))
        assertEquals(r.token, p.lastInvite)
        assertEquals(issued.expiresAt, p.senders().single().expiresAt)
        now += Pairing.GUEST_INVITE_TTL_MS - 1
        assertTrue(p.isValid(r.token), "до срока токен работает")
        now += 2
        assertFalse(p.isValid(r.token), "после срока приглашения токен гостя гаснет, а не живёт 90 дней")
        assertTrue(p.senders().isEmpty())
    }

    @Test
    fun inviteIsOneTimeAndExpires() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        val a = p.issueGuestInvite()
        assertIs<Pairing.Result.Ok>(p.pair(a.code, "Один", ip))
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.pair(a.code, "Два", ip), "повторный вход по той же ссылке")
        val b = p.issueGuestInvite(Pairing.GUEST_INVITE_MIN_MS)
        now += Pairing.GUEST_INVITE_MIN_MS + 1
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.pair(b.code, "Поздно", ip), "просроченное приглашение")
        assertEquals(0, p.guestInvitesActive())
    }

    @Test
    fun ttlIsClampedAndRevokeWorks() {
        val p = Pairing(MemoryTokenStore(), clock = { 0L })
        assertEquals(Pairing.GUEST_INVITE_MAX_MS, p.issueGuestInvite(10 * Pairing.GUEST_INVITE_MAX_MS).expiresAt)
        val a = p.issueGuestInvite()
        val b = p.issueGuestInvite()
        assertNotEquals(a.code, b.code)
        assertEquals(3, p.guestInvitesActive(), "несколько докладчиков — несколько ссылок")
        p.revokeGuestInvites()
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.pair(a.code, "Гость", ip))
        assertFalse(p.leaksGuestInvite(a.code))
    }

    @Test
    fun wrongInvitesAreRateLimited() {
        val p = Pairing(MemoryTokenStore())
        p.issueGuestInvite()
        val bad = "0".repeat(Pairing.GUEST_CODE_LENGTH)
        repeat(Pairing.MAX_FAILURES - 1) { assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.pair(bad, "x", ip)) }
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.pair(bad, "x", ip))
    }

    @Test
    fun inviteUriRoundTrips() {
        val p = Pairing(MemoryTokenStore())
        val code = p.issueGuestInvite().code
        val uri = PairingCode("192.168.1.5", 47820, code, "id", "Экран").toUri()
        assertEquals(code, PairingCode.parse(uri)?.pin)
    }

    // --- через настоящую сеть ---

    private val dir = createTempDirectory("guest").toFile()
    private val core = ReceiverCore(ReceiverInfo("tv", "ТВ", "test", "0"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()))
    private val server = ReceiverServer(core, port = 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = HttpClient(CIO) { expectSuccess = false }
    private var port = 0

    @BeforeTest
    fun start() = runBlocking { port = server.start() }

    @AfterTest
    fun stop() { http.close(); scope.cancel(); server.stop() }

    private suspend fun connected(token: String, name: String = "пульт"): SenderClient {
        val c = SenderClient("127.0.0.1", port, name, scope)
        c.connect(token)
        withTimeout(10_000) { c.connection.first { it is Connection.Connected } }
        return c
    }

    @Test
    fun guestCannotKickOrChangeAreaAndModeButAdminCan() = runBlocking {
        val adminToken = SenderClient("127.0.0.1", port, "админ", scope).pair(core.pairing.pin)
        val invite = core.pairing.issueGuestInvite().code
        val guestToken = SenderClient("127.0.0.1", port, "гость", scope).pair(invite)
        assertTrue(core.pairing.isGuest(guestToken))

        val guest = connected(guestToken, "гость")
        val admin = connected(adminToken, "админ")

        // Гость: команды отклонены, экран прежний, пульту приходит ошибка.
        val err = scope.async { withTimeout(5_000) { guest.errors.first { it.code == "forbidden" } } }
        delay(200)
        guest.mode(Mode.BLACK)
        guest.area(ProjectionArea(listOf(0f, 0f, 0.5f, 0f, 0.5f, 0.5f, 0f, 0.5f)))
        err.await()
        delay(300)
        assertEquals(Mode.NORMAL, core.state.value.mode)
        assertEquals(null, core.state.value.area)

        // Гость не становится подтверждающим и не отключает админа.
        guest.send(ApproverReady())
        val adminPeer = core.peers.state.value.connected.first { it.sender == "админ" }
        guest.kick(adminPeer.id)
        delay(300)
        assertTrue(core.pairing.isValid(adminToken), "гость не отключил админа")
        assertTrue(core.peers.state.value.connected.any { it.sender == "админ" })

        // Админ: те же команды работают.
        admin.mode(Mode.BLACK)
        withTimeout(5_000) { while (core.state.value.mode != Mode.BLACK) delay(20) }
        assertEquals(Mode.BLACK, core.state.value.mode)
        guest.close(); admin.close()
    }

    @Test
    fun guestInviteRouteIsAdminOnly() = runBlocking {
        core.pairingUri = { "http://127.0.0.1:$port/remote?pin=1234&id=tv&name=%D0%A2%D0%92" }
        val adminToken = SenderClient("127.0.0.1", port, "админ", scope).pair(core.pairing.pin)
        core.pairing.setPolicy(AccessPolicy(AccessMode.OPEN))
        val guestToken = SenderClient("127.0.0.1", port, "гость", scope).pair("")
        assertTrue(core.pairing.isGuest(guestToken))
        val url = "http://127.0.0.1:$port/api/pairing/guest-invite"
        assertEquals(HttpStatusCode.Unauthorized, http.post(url) { header("Authorization", "Bearer $guestToken") }.status)
        assertEquals(HttpStatusCode.Unauthorized, http.post(url).status)
        val ok = http.post("$url?hours=2") { header("Authorization", "Bearer $adminToken") }
        assertEquals(HttpStatusCode.OK, ok.status)
        val info = DeixisJson.decodeFromString(AdminCodeInfo.serializer(), ok.bodyAsText())
        assertTrue(PairingCode.parse(info.uri)!!.pin.length == Pairing.GUEST_CODE_LENGTH)
        assertEquals(1, core.pairing.guestInvitesActive())
        assertEquals(HttpStatusCode.Unauthorized, http.delete(url) { header("Authorization", "Bearer $guestToken") }.status)
        assertEquals(HttpStatusCode.NoContent, http.delete(url) { header("Authorization", "Bearer $adminToken") }.status)
        assertEquals(0, core.pairing.guestInvitesActive())
    }
}
