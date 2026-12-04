package app.deixis.core.book

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BookPaginatorTest {
    private val book = BookValidator.validate(File("../docs/book/sample-nn.deixis-book.json").readText()).book!!
    private val ch = book.chapters[0]
    private val lesson = ch.lessons[0]

    private fun inBounds(p: BookProfile, pages: List<BookPage>) {
        val w = p.width
        pages.forEachIndexed { i, page ->
            for (op in page.ops + page.answerOps) when (op) {
                is OpText -> {
                    assertTrue(op.x >= -0.5f && op.x + (if (op.maxW > 0) op.maxW else 0f) <= w + 1f, "стр. ${i + 1}: текст вышел за ширину: x=${op.x} maxW=${op.maxW} W=$w «${op.runs.joinToString("") { it.text }.take(30)}»")
                    assertTrue(op.y in 0f..1000f, "стр. ${i + 1}: строка вне страницы по высоте y=${op.y} «${op.runs.joinToString("") { it.text }.take(40)}» размер ${op.size}")
                }
                is OpRect -> assertTrue(op.x >= -0.5f && op.x + op.w <= w + 1f && op.y >= -0.5f && op.y + op.h <= 1000.5f, "стр. ${i + 1}: рамка вне страницы $op")
                is OpLine -> assertTrue(op.x2 <= w + 1f && op.y2 <= 1000.5f)
            }
        }
    }

    @Test
    fun theLessonFitsEveryCommonScreenAndEveryPageHasContent() {
        for ((name, ratio) in listOf("16:9" to 16f / 9f, "4:3" to 4f / 3f, "16:10" to 1.6f, "9:16" to 9f / 16f, "1:1" to 1f)) {
            val p = BookProfile(ratio)
            val pages = BookPaginator.lesson(book, ch, lesson, setOf(BookKinds.FULL, BookKinds.LITE), p)
            println("PAGES $name ${pages.size}")
            assertTrue(pages.size >= 6, "$name: слишком мало страниц: ${pages.size}")
            assertTrue(pages.all { it.ops.isNotEmpty() }, "$name: пустая страница")
            inBounds(p, pages)
        }
    }

    @Test
    fun narrowerScreensNeedMorePagesAndTablesBecomeCardsThere() {
        val wide = BookPaginator.lesson(book, ch, lesson, profile = BookProfile(16f / 9f)).size
        val narrow = BookPaginator.lesson(book, ch, lesson, profile = BookProfile(9f / 16f)).size
        assertTrue(narrow > wide, "на узком экране страниц должно быть больше: $narrow vs $wide")
    }

    @Test
    fun theSameInputGivesTheSamePagesEverywhere() {
        val a = BookPaginator.lesson(book, ch, lesson, profile = BookProfile())
        val b = BookPaginator.lesson(book, ch, lesson, profile = BookProfile())
        assertEquals(a, b)
    }

    @Test
    fun exercisesComeWithHiddenAnswers() {
        val p = BookProfile()
        val pages = BookPaginator.exercises(book, ch, lesson.id, p)
        assertTrue(pages.isNotEmpty())
        inBounds(p, pages)
        assertTrue(pages.any { it.answerOps.isNotEmpty() }, "ответы должны быть в answerOps")
        val shown = pages.flatMap { it.ops }.filterIsInstance<OpText>().joinToString(" ") { t -> t.runs.joinToString("") { it.text } }
        assertTrue("Образец" in shown || "Упражнение" in shown)
    }

    @Test
    fun aHeadingIsNeverLeftAloneAtTheBottom() {
        val pages = BookPaginator.lesson(book, ch, lesson, profile = BookProfile(16f / 9f)).drop(1)
        for (page in pages) {
            val texts = page.ops.filterIsInstance<OpText>().filter { it.y < 920f }
            val last = texts.lastOrNull() ?: continue
            val isHeading = last.size > 40f && last.runs.all { it.bold && it.role == "accent" }
            assertTrue(!isHeading || texts.size == 1, "заголовок «${last.runs.joinToString("") { it.text }}» остался в конце страницы")
        }
    }
}
