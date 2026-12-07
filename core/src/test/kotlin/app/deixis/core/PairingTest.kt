package app.deixis.core

import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val IP = "192.168.1.20"

class PairingTest {
    @Test
    fun lockoutIsPerAddress() {
        val p = Pairing(MemoryTokenStore(), clock = { 1_000_000L })
        repeat(5) { p.pair(if (p.pin == "0000") "0001" else "0000", "x", IP) }
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.pair(p.pin, "x", IP))
        // Чужой перебор не закрывает сопряжение настоящему пульту и этому же компьютеру.
        assertIs<Pairing.Result.Ok>(p.pair(p.pin, "телефон", "192.168.1.30"))
        assertIs<Pairing.Result.Ok>(p.pair(p.pin, "компьютер", "127.0.0.1"))
    }

    @Test
    fun correctPinGivesTokenAndRotatesPin() {
        val p = Pairing(MemoryTokenStore())
        val pin = p.pin
        val r = assertIs<Pairing.Result.Ok>(p.pair(pin, "Телефон"))
        assertTrue(p.isValid(r.token))
        assertNotEquals(pin, p.pin, "PIN меняется после сопряжения")
        assertFalse(p.isValid("чужой"))
        assertFalse(p.isValid(null))
    }

    @Test
    fun pinChangesAfterFiveWrongAttempts() {
        val p = Pairing(MemoryTokenStore())
        val pin = p.pin
        val wrong = if (pin == "1000") "1001" else "1000"
        repeat(4) { assertEquals(Pairing.Result.Denied(DenyReason.WRONG_PIN), p.pair(wrong, "x", IP)) }
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.pair(wrong, "x", IP))
        assertNotEquals(pin, p.pin)
    }

    @Test
    fun attemptsAreLockedOutAfterFiveWrongPins() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        repeat(5) { p.pair(if (p.pin == "0000") "0001" else "0000", "x", IP) }
        // Даже верный PIN не принимается до конца паузы: перебор из сети упирается во время.
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.pair(p.pin, "x", IP))
        now += Pairing.LOCK_FIRST_MS + 1
        assertIs<Pairing.Result.Ok>(p.pair(p.pin, "x", IP))
    }

    @Test
    fun lockoutGrowsWithRepeatedBruteForce() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        repeat(5) { p.pair(if (p.pin == "0000") "0001" else "0000", "x", IP) }
        now += Pairing.LOCK_FIRST_MS + 1
        repeat(5) { p.pair(if (p.pin == "0000") "0001" else "0000", "x", IP) }
        now += Pairing.LOCK_FIRST_MS + 1
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.pair(p.pin, "x", IP), "вторая пауза вдвое дольше")
        now += Pairing.LOCK_FIRST_MS
        assertIs<Pairing.Result.Ok>(p.pair(p.pin, "x", IP))
    }

    @Test
    fun tokenExpiresAfterTtlWithoutUse() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        val token = (p.pair(p.pin, "Телефон") as Pairing.Result.Ok).token
        now += Pairing.TOKEN_TTL_MS - 1
        assertTrue(p.isValid(token), "использование продлевает срок")
        now += Pairing.TOKEN_TTL_MS - 1
        assertTrue(p.isValid(token))
        now += Pairing.TOKEN_TTL_MS + 1
        assertFalse(p.isValid(token), "без использования токен протух")
        assertTrue(p.senders().isEmpty(), "и забыт")
    }

    @Test
    fun forgetAllDropsEveryToken() {
        val p = Pairing(MemoryTokenStore())
        val a = (p.pair(p.pin, "а") as Pairing.Result.Ok).token
        val b = (p.pair(p.pin, "б") as Pairing.Result.Ok).token
        p.forgetAll()
        assertFalse(p.isValid(a) || p.isValid(b))
    }

    @Test
    fun newAddressSurvivesTrimming() {
        val p = Pairing(MemoryTokenStore(), clock = { 1_000_000L })
        repeat(300) { p.pair(if (p.pin == "0000") "0001" else "0000", "x", "10.0.${it / 250}.${it % 250}") }
        val last = "10.9.9.9"
        repeat(5) { p.pair(if (p.pin == "0000") "0001" else "0000", "x", last) }
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.pair(p.pin, "x", last))
    }

    @Test
    fun tokensSurviveRestart() {
        val file = createTempDirectory("tokens").resolve("tokens.json").toFile()
        val p = Pairing(FileTokenStore(file))
        val token = (p.pair(p.pin, "Телефон") as Pairing.Result.Ok).token
        assertTrue(Pairing(FileTokenStore(file)).isValid(token))
    }
}

class ViewKeyTest {
    @Test
    fun viewKeySurvivesRestart() {
        val file = createTempDirectory("vk").resolve("view-key").toFile()
        val first = loadViewKey(file)
        assertEquals(first, loadViewKey(file))
        assertTrue(first.length >= 8)
    }
}

class LocalNameTest {
    @Test
    fun localNameIsStableAndValid() {
        assertEquals("deixis-3f2a", localHostName("3F2A-91c0-ffff"))
        assertEquals("deixis-tv", localHostName("---"))
        assertEquals("deixis-12", localHostName("Ёж-12"), "в имени сети только латиница и цифры")
    }

    @Test
    fun manyAddressesShareOneFailureBudget() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        val wrong = { if (p.pin == "0000") "0001" else "0000" }
        // Двадцать неверных с двадцати разных адресов (каждый — по одному разу, своя пауза не срабатывает).
        repeat(Pairing.GLOBAL_MAX_FAILURES) { i -> p.pair(wrong(), "x", "10.0.0.$i") }
        assertEquals(Pairing.Result.Denied(DenyReason.TOO_MANY_ATTEMPTS), p.pair(p.pin, "телефон", "10.0.1.1"), "общая пауза закрывает и новый адрес")
        assertIs<Pairing.Result.Ok>(p.pair(p.pin, "компьютер", "127.0.0.1"), "этот компьютер паузы не получает")
        now += Pairing.GLOBAL_LOCK_MS + 1
        assertIs<Pairing.Result.Ok>(p.pair(p.pin, "телефон", "10.0.1.1"))
    }

    @Test
    fun fewMistakesNeverTriggerGlobalPause() {
        var now = 1_000_000L
        val p = Pairing(MemoryTokenStore(), clock = { now })
        repeat(30) { i ->
            now += 60_000
            p.pair(if (p.pin == "0000") "0001" else "0000", "x", "10.0.0.${i % 3}")
            assertIs<Pairing.Result.Ok>(p.pair(p.pin, "свой", "10.0.9.9"))
        }
    }

    @Test
    fun approvalFreeTokensAreRemembered() {
        val p = Pairing(MemoryTokenStore())
        val r = assertIs<Pairing.Result.Ok>(p.pair(p.pin, "x"))
        assertFalse(p.skipsApproval(r.token))
        val code = p.issueAdminCode().code
        val a = assertIs<Pairing.Result.Ok>(p.redeemAdminCode(code, "учитель"))
        assertTrue(p.skipsApproval(a.token))
    }
}
