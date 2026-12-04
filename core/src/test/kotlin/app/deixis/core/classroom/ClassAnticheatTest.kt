package app.deixis.core.classroom

import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizOption
import app.deixis.core.quiz.QuizQuestion
import app.deixis.core.quiz.QuizTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Античит настраивается двумя отдельными переключателями; срок, токен и журнал работают при любых значениях. */
class ClassAnticheatTest {
    private val devices = listOf("dev-a", "dev-b", "dev-c", "dev-d", "dev-e", "dev-f")

    private val slots = (1..6).map { listOf(single("q$it", "Вопрос $it", "Верно $it", "Неверно A$it", "Неверно B$it", "Неверно C$it")) }

    private fun taskOf(q: Boolean, o: Boolean) = ClassTask("t1", "Урок", slots, shuffleQuestions = q, shuffleOptions = o)

    /** Всё, что увидел каждый ученик: порядок вопросов, порядок вариантов и место верного ответа. */
    private class Seen(val questionOrder: List<String>, val optionOrder: List<List<String>>, val rightPositions: List<Int>)

    private fun play(t: ClassTask, device: String): Seen {
        val r = Room()
        r.s.assign(t)
        val j = r.join(device)
        val order = ArrayList<String>(); val options = ArrayList<List<String>>(); val pos = ArrayList<Int>()
        while (true) {
            val q = r.q(j, device) as? QuestionOut.Question ?: break
            order += q.text; options += q.options.map { it.text }
            val right = q.options.first { it.text.startsWith("Верно") }
            pos += q.options.indexOf(right)
            r.answer(j, device, q.token, right.id)
        }
        return Seen(order, options, pos)
    }

    private fun room(t: ClassTask) = devices.map { play(t, it) }

    @Test
    fun defaultsAreOn() {
        val t = ClassTask("t", "Урок", slots)
        assertTrue(t.shuffleQuestions && t.shuffleOptions)
        val fromQuiz = ClassTask.fromQuiz("t", QuizFile(title = "Урок", questions = slots.flatten()))!!
        assertTrue(fromQuiz.shuffleQuestions && fromQuiz.shuffleOptions)
    }

    @Test
    fun fromQuizTakesTeachersSwitchesNotTheFilesOwn() {
        val off = ClassTask.fromQuiz("t", QuizFile(title = "Урок", questions = slots.flatten()), shuffleQuestions = false, shuffleOptions = false)!!
        assertFalse(off.shuffleQuestions || off.shuffleOptions)
        val onlyQ = ClassTask.fromQuiz("t", QuizFile(title = "Урок", questions = slots.flatten()), shuffleOptions = false)!!
        assertTrue(onlyQ.shuffleQuestions); assertFalse(onlyQ.shuffleOptions)
    }

    @Test
    fun shuffleOnGivesEachStudentTheirOwnLayout() {
        val seen = room(taskOf(q = true, o = true))
        assertTrue(seen.map { it.questionOrder }.toSet().size >= 4, "порядок вопросов почти одинаков")
        assertTrue(seen.map { it.optionOrder }.toSet().size >= 4, "варианты почти одинаковы")
        // Главное: у одного верный ответ «а», у другого «б» и т. д. — позиции верного на первом вопросе различаются.
        val firstRight = seen.map { it.rightPositions.first() }
        assertTrue(firstRight.toSet().size >= 3, "позиции верного на первом вопросе: $firstRight")
        assertTrue(seen.map { it.rightPositions }.toSet().size >= 4, "рисунки позиций: ${seen.map { it.rightPositions }}")
    }

    @Test
    fun shuffleOffGivesEveryoneTheSameLayout() {
        val seen = room(taskOf(q = false, o = false))
        assertEquals(1, seen.map { it.questionOrder }.toSet().size)
        assertEquals(1, seen.map { it.optionOrder }.toSet().size)
        assertEquals(1, seen.map { it.rightPositions }.toSet().size)
        assertEquals((1..6).map { "Вопрос $it" }, seen.first().questionOrder)
        assertEquals(listOf("Верно 1", "Неверно A1", "Неверно B1", "Неверно C1"), seen.first().optionOrder.first())
    }

    @Test
    fun switchesAreIndependent() {
        val onlyQuestions = room(taskOf(q = true, o = false))
        assertTrue(onlyQuestions.map { it.questionOrder }.toSet().size >= 4)
        // Варианты внутри вопроса у всех в файловом порядке, меняется лишь последовательность вопросов.
        assertTrue(onlyQuestions.all { s -> s.optionOrder.all { it.first().startsWith("Верно") } })

        val onlyOptions = room(taskOf(q = false, o = true))
        assertEquals(1, onlyOptions.map { it.questionOrder }.toSet().size)
        assertTrue(onlyOptions.map { it.optionOrder }.toSet().size >= 4)
        assertTrue(onlyOptions.map { it.rightPositions.first() }.toSet().size >= 2)
    }

    @Test
    fun orderIsNeverShownInTheFileOrderEvenWithShuffleOff() {
        val ord = QuizQuestion("o", QuizTypes.ORDER, "Порядок", points = 10, timeLimitSec = 30,
            options = listOf(QuizOption("1", "Первый"), QuizOption("2", "Второй"), QuizOption("3", "Третий")))
        val t = ClassTask("t", "Урок", listOf(listOf(ord)), shuffleQuestions = false, shuffleOptions = false)
        val shown = devices.map { d ->
            val r = Room(); r.s.assign(t); val j = r.join(d); r.ask(j, d).options.map { it.text }
        }
        assertEquals(1, shown.toSet().size, "при выключенном перемешивании у всех один порядок")
        assertNotEquals(listOf("Первый", "Второй", "Третий"), shown.first(), "верный порядок ученику не показывается")
    }

    @Test
    fun deadlineTokenAndLogWorkWithShuffleOff() {
        val r = Room()
        r.s.assign(taskOf(q = false, o = false))
        val j = r.join("dev-a")
        val q = r.ask(j, "dev-a")
        r.clock.advance(31_000 + ClassSession.GRACE_MS)
        assertEquals(AnswerOut.Error("late"), r.answer(j, "dev-a", q.token, q.options.first().id))
        assertEquals(AnswerOut.Error("stale_token"), r.answer(j, "dev-a", "чужой", "o0"))
        assertTrue(r.s.events().any { it.kind == ClassEventKind.LATE_ANSWER })
    }

    @Test
    fun studentSeesOnlyTheFactOfShuffling() {
        for ((q, o) in listOf(true to true, true to false, false to true, false to false)) {
            val r = Room(); r.s.assign(taskOf(q, o))
            val j = r.join("dev-a")
            assertEquals(q, j.shuffledQuestions); assertEquals(o, j.shuffledOptions)
        }
        val r = Room()
        assertIs<JoinOut.Joined>(r.s.join(JoinIn(r.s.code, "x", "Без задания")))
    }
}
