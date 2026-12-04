package app.deixis.core.book

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BookAnnotateTest {
    private val line = OpText(100f, 200f, 40f, listOf(OpRun("Слово "), OpRun("главное", bold = true), OpRun(" тут")))

    @Test fun markGoesUnderTheText() {
        val out = BookAnnotate.decorate(listOf(line), listOf(BookMark("главное", "hlG")), null, 1.78f)
        assertEquals(2, out.size)
        val r = out[0] as OpRect
        assertEquals("hlG", r.role)
        assertTrue(r.x > 100f && r.w > 100f, "полоса начинается после «Слово » и покрывает слово")
        assertEquals(line, out[1])
    }

    @Test fun pointerIsLastAndInsidePage() {
        val out = BookAnnotate.decorate(listOf(line), emptyList(), 0.5f to 0.5f, 2f)
        assertEquals("pointer", (out.last() as OpRect).role)
        assertEquals(1000f, (out.last() as OpRect).let { it.x + it.w / 2 }, 0.1f)
    }

    @Test fun nothingToDoKeepsPage() {
        val ops = listOf<BookOp>(line)
        assertTrue(BookAnnotate.decorate(ops, emptyList(), null, 1f) === ops)
    }

    @Test fun roleCycles() = assertEquals("hlG", BookAnnotate.nextRole("hlY"))
}
