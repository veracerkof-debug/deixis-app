package app.deixis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Секретный вход учителя: одноразовый код администратора со сроком. */
class AdminCodeTest {
    private val ip = "192.168.1.40"

    @Test
    fun adminCodeGivesAdminTokenNotGuest() {
        val p = Pairing(MemoryTokenStore())
        p.setPolicy(AccessPolicy(AccessMode.OPEN))
        val issued = p.issueAdminCode()
        assertEquals(Pairing.ADMIN_CODE_LENGTH, issued.code.length)
        val r = assertIs<Pairing.Result.Ok>(p.pair(issued.code, "Учитель", ip))
        assertTrue(p.isValid(r.token))
        assertFalse(p.isGuest(r.token), "по коду администратора входит админ, а не гость")
        assertEquals(r.token, p.lastAdmin)
    }

    @Test
    fun guestStaysGuestOnOpenScreen() {
        val p = Pairing(MemoryTokenStore())
        p.setPolicy(AccessPolicy(AccessMode.OPEN))
        p.issueAdminCode()
        val g = assertIs<Pairing.Result.Ok>(p.pair("0000", "Гость", ip))
        assertTrue(p.isGuest(g.token))
        assertNull(p.lastAdmin)
    }

    @Test
    fun usedCodeIsDead() {
        val p = Pairing(MemoryTokenStore())
        val code = p.issueAdminCode().code
        assertIs<Pairing.Result.Ok>(p.redeemAdminCode(code, "Учитель", ip))
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.redeemAdminCode(code, "Другой", ip), "повторный вход по тому же коду")
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.pair(code, "Другой", ip))
        assertFalse(p.adminCodeActive())
    }

    @Test
    fun expiredCodeIsRejected() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        val issued = p.issueAdminCode()
        assertEquals(now + Pairing.ADMIN_CODE_TTL_MS, issued.expiresAt)
        now += Pairing.ADMIN_CODE_TTL_MS + 1
        assertFalse(p.adminCodeActive())
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.redeemAdminCode(issued.code, "Учитель", ip))
    }

    @Test
    fun justBeforeExpiryStillWorks() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        val issued = p.issueAdminCode()
        now += Pairing.ADMIN_CODE_TTL_MS
        assertIs<Pairing.Result.Ok>(p.redeemAdminCode(issued.code, "Учитель", ip))
    }

    @Test
    fun newCodeKillsOldOne() {
        val p = Pairing(MemoryTokenStore())
        val old = p.issueAdminCode().code
        val fresh = p.issueAdminCode().code
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.redeemAdminCode(old, "Учитель", ip))
        assertIs<Pairing.Result.Ok>(p.redeemAdminCode(fresh, "Учитель", ip))
    }

    @Test
    fun wrongCodesAreThrottledAndDoNotBurnTheCode() {
        val now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        val code = p.issueAdminCode().code
        val wrong = if (code == "0000000000") "0000000001" else "0000000000"
        repeat(4) { assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.redeemAdminCode(wrong, "x", ip)) }
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.redeemAdminCode(wrong, "x", ip))
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.redeemAdminCode(code, "x", ip), "в паузе даже верный не принимается")
        assertIs<Pairing.Result.Ok>(p.redeemAdminCode(code, "Учитель", "192.168.1.41"), "чужой перебор не закрывает учителю вход")
    }

    @Test
    fun noCodeNoEntryAndRevoke() {
        val p = Pairing(MemoryTokenStore())
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.pair("1234567890", "x", ip))
        val code = p.issueAdminCode().code
        p.revokeAdminCode()
        assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.redeemAdminCode(code, "x", ip))
    }

    @Test
    fun linkRoundTripsThroughParser() {
        val p = Pairing(MemoryTokenStore())
        val code = p.issueAdminCode().code
        val uri = PairingCode("192.168.1.20", 8080, code, "id", "Экран").toUri()
        assertEquals(code, PairingCode.parse(uri)?.pin)
    }
}
