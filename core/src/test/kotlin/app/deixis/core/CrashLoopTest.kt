package app.deixis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CrashLoopTest {
    @Test fun lateCrashAlwaysRestartsAndClearsHistory() {
        val d = CrashLoop.decide(listOf(1L, 2L, 3L), now = 1_000_000L, uptimeMs = 5 * 60_000L)
        assertTrue(d.restart)
        assertTrue(d.history.isEmpty())
    }

    @Test fun earlyCrashesRestartUpToLimit() {
        var h = emptyList<Long>()
        var now = 1_000_000L
        repeat(CrashLoop.MAX_EARLY) {
            val d = CrashLoop.decide(h, now, 2_000)
            assertTrue(d.restart)
            h = d.history
            now += 10_000
        }
        val stop = CrashLoop.decide(h, now, 2_000)
        assertFalse(stop.restart)
    }

    @Test fun oldEarlyRestartsExpire() {
        val old = listOf(0L, 1_000L, 2_000L)
        val d = CrashLoop.decide(old, now = CrashLoop.WINDOW_MS + 100_000, uptimeMs = 1_000)
        assertTrue(d.restart)
        assertEquals(1, d.history.size)
    }

    @Test fun historyRoundTrip() {
        assertEquals(listOf(5L, 7L), CrashLoop.parse(CrashLoop.format(listOf(5L, 7L))))
        assertTrue(CrashLoop.parse(null).isEmpty())
        assertTrue(CrashLoop.parse("мусор").isEmpty())
    }
}
