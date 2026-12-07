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
    fun resumeOpensOnTheSavedPageAndCurrentIsWhatTheHallShows() = runBlocking {
        val st = store()
        val id = st.installSample()!!
        val book = st.read(id)!!
        val shown = ArrayList<Content>()
        val session = BookSession({ shown += it }, { 16f / 9f })
        assertEquals(null, session.current(), "урок не открыт — догонять нечем")
        session.open(book, book.chapters[0].id, book.chapters[0].lessons[0].id, dark = false, page = 3)
        assertEquals(3, session.state.value!!.index)
        assertEquals(shown.last(), session.current(), "вернувшийся экран получает ту же страницу")
        // Номер за пределами (страницы делятся заново) не ломает открытие.
        session.open(book, book.chapters[0].id, book.chapters[0].lessons[0].id, dark = false, page = 9999)
        assertTrue(session.state.value!!.index in session.state.value!!.pages.indices)
    }

    @Test
    fun aTappedPassageGoesToTheHallWithMarksAndPointer() = runBlocking {
        val st = store()
        val book = st.read(st.installSample()!!)!!
        val shown = ArrayList<Content>()
        val pointers = ArrayList<Triple<Float, Float, Boolean>>()
        val session = BookSession({ shown += it }, { 16f / 9f }, { x, y, on -> pointers += Triple(x, y, on) })
        val lesson = book.chapters[0].lessons[0]
        session.open(book, book.chapters[0].id, lesson.id, dark = false)
        val blockAt = lesson.sections.first().blocks.indexOfFirst { it is app.deixis.core.book.BParagraph }
        assertTrue(blockAt >= 0)
        val para = lesson.sections.first().blocks[blockAt] as app.deixis.core.book.BParagraph
        session.showFragment("0:$blockAt", listOf(para))
        assertEquals("0:$blockAt", session.state.value!!.frag)
        val plainOps = (shown.last() as BookContent).ops
        val word = app.deixis.core.book.BookInline.plain(para.text).split(' ').first { it.length > 3 }
        session.addMark("0:$blockAt", word, "hlG")
        val marked = (shown.last() as BookContent).ops
        assertTrue(marked.size > plainOps.size, "маркер добавил полосу")
        val before = shown.size
        session.setPointer(0.5f to 0.5f)
        assertEquals(before, shown.size, "указка не пересылает страницу")
        assertEquals(Triple(0.5f, 0.5f, true), pointers.last(), "уходит лёгкая команда указки")
        session.setPointer(null)
        assertEquals(false, pointers.last().third)
        session.leaveFragment()
        assertEquals(null, session.state.value!!.frag)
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
