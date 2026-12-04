package app.deixis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AccessPolicyTest {
    @Test
    fun fixedPinStaysAfterUseAndIsValidated() {
        val p = Pairing(MemoryTokenStore())
        assertFalse(p.setPolicy(AccessPolicy(fixedPin = "12")), "слишком короткий")
        assertTrue(p.setPolicy(AccessPolicy(fixedPin = "123456")))
        assertEquals("123456", p.pin)
        assertIs<Pairing.Result.Ok>(p.pair("123456", "a"))
        assertEquals("123456", p.pin, "свой PIN не меняется после входа")
    }

    @Test
    fun openScreenAcceptsAnyone() {
        val p = Pairing(MemoryTokenStore())
        p.setPolicy(AccessPolicy(AccessMode.OPEN))
        assertIs<Pairing.Result.Ok>(p.pair("", "гость"))
    }

    @Test
    fun alwaysModeDropsOldTokens() {
        val p = Pairing(MemoryTokenStore())
        val t = (p.pair(p.pin, "a") as Pairing.Result.Ok).token
        p.setPolicy(AccessPolicy(AccessMode.PIN_ALWAYS))
        assertFalse(p.isValid(t))
    }

    @Test
    fun ecosystemKeyReplacesPin() {
        var now = 10_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        p.setPolicy(AccessPolicy(ecosystemKey = "ABCD-EFGH-JKLM-NPQR"))
        assertIs<Pairing.Result.Denied>(p.pair(Ecosystem.proof("other-key-123", "tel", now), "tel"))
        assertIs<Pairing.Result.Ok>(p.pair(Ecosystem.proof("ABCD-EFGH-JKLM-NPQR", "tel", now), "tel"))
        assertIs<Pairing.Result.Denied>(p.pair(Ecosystem.proof("ABCD-EFGH-JKLM-NPQR", "tel", now), "другое-имя"), "доказательство привязано к имени")
        now += 5 * 60_000
        assertIs<Pairing.Result.Denied>(p.pair(Ecosystem.proof("ABCD-EFGH-JKLM-NPQR", "tel", now - 5 * 60_000), "tel"), "старое доказательство")
    }

    @Test
    fun openScreenGuestsAreNotAdmins() {
        val p = Pairing(MemoryTokenStore())
        p.setPolicy(AccessPolicy(AccessMode.OPEN))
        val guest = (p.pair("", "гость") as Pairing.Result.Ok).token
        val owner = (p.pair(p.pin, "хозяин") as Pairing.Result.Ok).token
        assertTrue(p.isGuest(guest))
        assertFalse(p.isGuest(owner), "верный PIN даёт полные права и на открытом экране")
    }
}
