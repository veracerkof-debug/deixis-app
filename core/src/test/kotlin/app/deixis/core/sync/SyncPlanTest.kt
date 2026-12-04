package app.deixis.core.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SyncPlanTest {
    private fun e(id: String, mod: Long, sha: String = "h$mod", size: Long = 10, deleted: Boolean = false) =
        SyncEntry(id, "song", mod, if (deleted) 0 else size, if (deleted) "" else sha, deleted)

    private fun m(vararg es: SyncEntry, free: Long = Long.MAX_VALUE) = SyncManifest("d", es.toList(), free)

    private fun ids(l: List<PlanItem>) = l.map { it.entry.id }

    @Test
    fun missingOnEitherSideIsTransferred() {
        val p = SyncPlan.diff(m(e("a", 1)), m(e("b", 1)))
        assertEquals(listOf("b"), ids(p.pull))
        assertEquals(listOf("a"), ids(p.push))
    }

    @Test
    fun lastEditWins() {
        val p = SyncPlan.diff(m(e("a", 5), e("b", 9)), m(e("a", 7), e("b", 3)))
        assertEquals(listOf("a"), ids(p.pull))
        assertEquals(listOf("b"), ids(p.push))
        assertEquals(e("a", 5), p.pull.single().replaces, "замена своей живой записи — копия перед заменой")
        assertTrue(p.conflicts.isEmpty())
    }

    @Test
    fun sameContentIsNothing() {
        assertTrue(SyncPlan.diff(m(e("a", 5, sha = "x")), m(e("a", 9, sha = "x"))).isEmpty)
    }

    @Test
    fun tombstoneNewerDeletesAndOlderIsResurrected() {
        val del = SyncPlan.diff(m(e("a", 5)), m(e("a", 8, deleted = true)))
        assertEquals(listOf("a"), ids(del.pull))
        assertTrue(del.pull.single().entry.deleted)
        assertEquals(e("a", 5), del.pull.single().replaces)
        val back = SyncPlan.diff(m(e("a", 9)), m(e("a", 8, deleted = true)))
        assertEquals(listOf("a"), ids(back.push), "правка новее удаления побеждает")
        assertTrue(back.pull.isEmpty())
    }

    @Test
    fun tombstoneForUnknownIsTakenAndBothDeletedIsQuiet() {
        val p = SyncPlan.diff(m(), m(e("a", 3, deleted = true)))
        assertEquals(listOf("a"), ids(p.pull))
        assertTrue(SyncPlan.diff(m(e("a", 3, deleted = true)), m(e("a", 4, deleted = true))).isEmpty)
    }

    @Test
    fun equalTimeConflictIsDeterministicOnBothSides() {
        val a = e("a", 5, sha = "aaa")
        val b = e("a", 5, sha = "bbb")
        val p1 = SyncPlan.diff(m(a), m(b))
        val p2 = SyncPlan.diff(m(b), m(a))
        assertEquals(listOf("a"), p1.conflicts)
        // Побеждает один и тот же вариант с обеих сторон.
        assertEquals(listOf(b), p1.pull.map { it.entry })
        assertEquals(listOf(b), p2.push.map { it.entry })
        // Удаление при равенстве времени сильнее живой записи.
        val d = SyncPlan.diff(m(a), m(e("a", 5, deleted = true)))
        assertTrue(d.pull.single().entry.deleted)
    }

    @Test
    fun heavyFilesWaitForConsentUntilApproved() {
        val big = SYNC_AUTO_LIMIT_BYTES + 1
        val p = SyncPlan.diff(m(e("v", 1, size = big)), m())
        assertTrue(p.push.isEmpty())
        assertEquals(listOf(WaitingItem(e("v", 1, size = big), SyncDirection.PUSH, WaitReason.TOO_BIG)), p.waiting)
        val ok = SyncPlan.diff(m(e("v", 1, size = big)), m(), approved = setOf("v"))
        assertEquals(listOf("v"), ids(ok.push))
        // Ровно 100 МБ — ещё само.
        assertEquals(listOf("v"), ids(SyncPlan.diff(m(e("v", 1, size = SYNC_AUTO_LIMIT_BYTES)), m()).push))
    }

    @Test
    fun deviceMemoryLimitIsRespectedBothWays() {
        // Мы принимаем: 25 байт места, у пира 3 записи по 10 — две влезают (меньшие первыми), третья ждёт.
        val remote = m(e("a", 1, size = 10), e("b", 1, size = 10), e("c", 1, size = 10))
        val p = SyncPlan.diff(m(free = 25), remote)
        assertEquals(listOf("a", "b"), ids(p.pull))
        assertEquals(listOf(WaitReason.NO_SPACE), p.waiting.map { it.reason })
        assertEquals(SyncDirection.PULL, p.waiting.single().direction)
        // Пир принимает: у него места нет — отдавать нечего, всё ждёт.
        val q = SyncPlan.diff(m(e("a", 1)), m(free = 5))
        assertTrue(q.push.isEmpty())
        assertEquals(SyncDirection.PUSH, q.waiting.single().direction)
        // Замена считается разницей размеров: 30 вместо 28 влезает в 2 байта.
        val r = SyncPlan.diff(m(e("a", 1, size = 28), free = 2), m(e("a", 2, size = 30)))
        assertEquals(listOf("a"), ids(r.pull))
        // Метки удалений места не просят.
        assertEquals(listOf("a"), ids(SyncPlan.diff(m(e("a", 1), free = 0), m(e("a", 2, deleted = true))).pull))
    }

    @Test
    fun planConvergesAfterApplying() {
        val a = m(e("x", 5, "ax"), e("y", 9, "ay"), e("z", 2, deleted = true))
        val b = m(e("x", 6, "bx"), e("y", 3, "by"), e("z", 1, "bz"), e("w", 4, "bw"))
        val pa = SyncPlan.diff(a, b)
        val pb = SyncPlan.diff(b, a)
        assertEquals(ids(pa.pull).toSet(), ids(pb.push).toSet(), "что берёт один — то отдаёт другой")
        assertEquals(ids(pa.push).toSet(), ids(pb.pull).toSet())
    }
}
