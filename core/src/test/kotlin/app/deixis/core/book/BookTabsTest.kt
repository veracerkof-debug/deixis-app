package app.deixis.core.book

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BookTabsTest {
    private fun lesson(vararg blocks: BookBlock) = BookLesson("l1", "Урок", sections = listOf(BookSection(BookKinds.FULL, "", blocks.toList())))
    private fun chapter(l: BookLesson, ex: List<BookExercise> = emptyList(), quizzes: List<BookQuiz> = emptyList()) = BookChapter("c", "Глава", lessons = listOf(l), exercises = ex, quizzes = quizzes)

    @Test
    fun blocksLandOnTheirTabsHeadingsTravelWithNextBlock() {
        val l = lesson(
            BHeading(2, "Правило"), BParagraph("Текст."), BTable(rows = listOf(listOf(BookCell("а")))),
            BHeading(2, "Упражнения"), BExerciseRef("e1"),
            BDrill("d", items = emptyList()), BInteractive("схема"),
            BQuizRef("q1"),
        )
        val ex = BookExercise("e1", task = "Задание")
        val f = BookTabs.fragments(l, chapter(l, listOf(ex), listOf(BookQuiz("q1", "Тест", questions = emptyList()))), setOf(BookKinds.FULL))
        assertEquals(listOf(BookTab.THEORY, BookTab.EXERCISES, BookTab.TRAINER, BookTab.TRAINER, BookTab.TESTS), f.map { it.tab })
        assertEquals(3, f[0].blocks.size, "раздел теории — один слайд: заголовок, абзац и таблица")
        assertTrue(f[1].blocks.first() is BHeading && f[1].blocks.last() is BExerciseRef, "заголовок «Упражнения» на своей вкладке")
        assertEquals(f.map { it.key }.toSet().size, f.size, "ключи различны")
    }

    @Test
    fun chapterExercisesAndQuizzesOfThisLessonAreAddedOnce() {
        val l = lesson(BParagraph("Текст."), BExerciseRef("e1"))
        val ch = chapter(
            l,
            listOf(BookExercise("e1", lesson = "l1", task = "а"), BookExercise("e2", lesson = "l1", task = "б"), BookExercise("e3", lesson = "другой", task = "в")),
            listOf(BookQuiz("q1", "по уроку", lesson = "l1", questions = emptyList()), BookQuiz("q2", "чужой", lesson = "x", questions = emptyList()), BookQuiz("q3", "по главе", questions = emptyList())),
        )
        val f = BookTabs.fragments(l, ch, setOf(BookKinds.FULL))
        assertEquals(listOf("ex:e2"), f.filter { it.key.startsWith("ex:") }.map { it.key }, "e1 уже есть ссылкой, e3 чужое")
        assertEquals(listOf("qz:q1", "qz:q3"), f.filter { it.key.startsWith("qz:") }.map { it.key })
        // Без полной части (только «Проще») добавленные не появляются.
        val lite = BookLesson("l1", "Урок", sections = listOf(BookSection(BookKinds.LITE, "", listOf(BParagraph("Коротко.")))))
        assertTrue(BookTabs.fragments(lite, chapter(lite, ch.exercises, ch.quizzes), setOf(BookKinds.LITE)).none { it.key.contains(':') && (it.key.startsWith("ex:") || it.key.startsWith("qz:")) })
    }

    @Test
    fun emptyTabsAreHiddenAndNeighboursStopAtEdges() {
        val l = lesson(BParagraph("Текст."), BQuizRef("q1"))
        val f = BookTabs.fragments(l, chapter(l, quizzes = listOf(BookQuiz("q1", "Т", questions = emptyList()))), setOf(BookKinds.FULL))
        val tabs = BookTabs.present(f)
        assertEquals(listOf(BookTab.THEORY, BookTab.TESTS), tabs)
        assertEquals(BookTab.TESTS, BookTabs.neighbour(tabs, BookTab.THEORY, 1))
        assertEquals(BookTab.TESTS, BookTabs.neighbour(tabs, BookTab.TESTS, 1))
        assertEquals(BookTab.THEORY, BookTabs.neighbour(tabs, BookTab.THEORY, -1))
        assertEquals(listOf(BookTab.THEORY), BookTabs.present(emptyList()))
    }
}
