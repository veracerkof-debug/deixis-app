package app.deixis.desktop

import app.deixis.core.BookContent
import app.deixis.core.Content
import app.deixis.core.book.BookKinds
import app.deixis.core.quiz.QuizValidator
import app.deixis.phone.BookSession
import app.deixis.phone.BookStore
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Книга в программе: встроенный пример ставится, урок ведётся по страницам, упражнения открывают ответы, тренажёр — живая игра. */
class BookSessionTest {
    private fun store() = BookStore(File(createTempDirectory("books").toFile(), "books"))

    @Test
    fun theSampleInstallsAndTheLessonRunsPageByPage() = runBlocking {
        val st = store()
        val id = st.installSample()
        assertNotNull(id)
        assertEquals(1, st.list.value.size)
        val book = st.read(id)!!
        val shown = ArrayList<Content>()
        val session = BookSession({ shown += it }, { 16f / 9f })
        session.open(book, book.chapters[0].id, book.chapters[0].lessons[0].id, dark = false)
        val s0 = session.state.value!!
        assertTrue(s0.pages.size >= 8, "страниц: ${s0.pages.size}")
        assertEquals(1, shown.size)
        assertTrue(shown[0] is BookContent)

        session.go(1); session.go(1)
        assertEquals(2, session.state.value!!.position)
        assertEquals(3, shown.size)
        session.go(-5)
        assertEquals(0, session.state.value!!.position)

        // Упражнения: ответы закрыты, пока ведущий их не откроет.
        session.setMode(BookSession.Mode.EXERCISES)
        val ex = session.state.value!!
        assertTrue(ex.pages.isNotEmpty())
        val before = (shown.last() as BookContent).ops
        session.toggleAnswers()
        val after = (shown.last() as BookContent).ops
        val withAnswers = ex.pages.any { it.answerOps.isNotEmpty() }
        if (withAnswers && ex.pages[0].answerOps.isNotEmpty()) assertTrue(after.size > before.size, "с ответами команд рисования должно быть больше")

        // Другой формат экрана — страницы делятся заново.
        val tall = BookSession({ shown += it }, { 9f / 16f })
        tall.open(book, book.chapters[0].id, book.chapters[0].lessons[0].id, dark = true)
        assertTrue(tall.state.value!!.pages.size > s0.pages.size)
        assertTrue((shown.last() as BookContent).dark)
    }

    @Test
    fun theLiveLessonOfTheSampleIsAValidQuizWithManyTypes() {
        val st = store()
        val book = st.read(st.installSample()!!)!!
        val q = book.chapters[0].quizzes.first { it.id == "live" }
        val json = BookSession.quizJson(book, q)
        val r = QuizValidator.validate(json)
        assertTrue(r.ok, r.errors.joinToString { "${it.code} ${it.path}" })
        assertTrue(r.quiz!!.questions.map { it.type }.toSet().size >= 8, "в живом уроке должны быть разные типы вопросов")
    }

    @Test
    fun theLessonCanIncludeLiteAndDeepParts() = runBlocking {
        val st = store(); val book = st.read(st.installSample()!!)!!
        val session = BookSession({ }, { 16f / 9f })
        session.open(book, book.chapters[0].id, book.chapters[0].lessons[0].id, false)
        val full = session.state.value!!.pages.size
        session.setKinds(setOf(BookKinds.FULL, BookKinds.LITE, BookKinds.DEEP))
        assertTrue(session.state.value!!.pages.size > full)
    }
}
