package app.deixis.core

import app.deixis.core.book.BookAnnotate
import app.deixis.core.book.OpRect
import app.deixis.core.book.OpText
import app.deixis.core.book.OpRun
import app.deixis.core.book.BookMark
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BookPointerTest {
    @Test
    fun pointerAddsTwoOpsAndDoesNotTouchTheRest() {
        val base = listOf<app.deixis.core.book.BookOp>(OpRect(0f, 0f, 10f, 10f, "panel", 0f))
        val with = BookAnnotate.withPointer(base, 0.5f, 0.5f, 16f / 9f)
        assertEquals(base.size + 2, with.size)
        assertEquals(base, with.take(base.size))
    }

    @Test
    fun aMarkContinuedOnTheNextLineIsHighlightedOnBothLines() {
        val l1 = OpText(0f, 100f, 40f, listOf(OpRun("Это длинное слово")), 900f)
        val l2 = OpText(0f, 160f, 40f, listOf(OpRun("разрезано на две строки")), 900f)
        val out = BookAnnotate.decorate(listOf(l1, l2), listOf(BookMark("слово разрезано")), null, 16f / 9f)
        assertEquals(2, out.count { it is OpRect }, "полоса на каждой из двух строк")
        assertTrue(out.indexOfFirst { it is OpRect } < out.indexOf(l1), "полоса под текстом")
    }
}
