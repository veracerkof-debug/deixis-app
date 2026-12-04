package app.deixis.core

import app.deixis.core.quiz.AnswerResult
import app.deixis.core.quiz.GamePhase
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizGame
import app.deixis.core.quiz.QuizOption
import app.deixis.core.quiz.QuizPair
import app.deixis.core.quiz.QuizQuestion
import app.deixis.core.quiz.QuizSettings
import app.deixis.core.quiz.QuizText
import app.deixis.core.quiz.QuizTypes
import app.deixis.core.quiz.QuizValidator
import app.deixis.core.quiz.grade
import app.deixis.core.quiz.isValidAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Остальные типы вопросов: порядок, сопоставление, пропуски, ввод, опрос, облако слов. */
class QuizMoreTypesTest {
    private val order = QuizQuestion("o", QuizTypes.ORDER, "Расставьте", points = 4, options = listOf(QuizOption("a", "один"), QuizOption("b", "два"), QuizOption("c", "три"), QuizOption("d", "четыре")))
    private val match = QuizQuestion("m", QuizTypes.MATCH, "Соедините", points = 3, scoring = QuizQuestion.SCORING_PARTIAL, pairs = listOf(QuizPair("x", "Волга", "река"), QuizPair("y", "Эльбрус", "гора"), QuizPair("z", "Байкал", "озеро")))
    private val fill = QuizQuestion("f", QuizTypes.FILL, "{{Волга|волга}} впадает в {{Каспийское}} море", points = 2, scoring = QuizQuestion.SCORING_PARTIAL)
    private val input = QuizQuestion("i", QuizTypes.INPUT, "Столица Франции?", accepted = listOf("Париж"))
    private val poll = QuizQuestion("p", QuizTypes.POLL, "Любимый цвет?", options = listOf(QuizOption("r", "красный"), QuizOption("g", "зелёный")))
    private val cloud = QuizQuestion("w", QuizTypes.WORDCLOUD, "Одним словом о дне", maxWords = 2)
    private fun file(vararg q: QuizQuestion) = QuizFile(title = "T", questions = q.toList(), settings = QuizSettings())

    @Test
    fun orderIsRightOnlyInTheFileOrderAndPartialByPosition() {
        assertTrue(grade(order, linkedSetOf("a", "b", "c", "d")).correct)
        assertEquals(0, grade(order, linkedSetOf("b", "a", "c", "d")).earned)
        val partial = order.copy(scoring = QuizQuestion.SCORING_PARTIAL)
        assertEquals(2, grade(partial, linkedSetOf("b", "a", "c", "d")).earned)   // на местах c и d: 2 из 4 очков
    }

    @Test
    fun matchCountsPairsAndFillIgnoresCaseYoAndBlanksOrder() {
        assertEquals(3, grade(match, linkedSetOf("x=x", "y=y", "z=z")).earned)
        assertEquals(1, grade(match, linkedSetOf("x=x", "y=z", "z=y")).earned)      // 1 из 3 пар, очки по доле
        assertTrue(grade(fill, linkedSetOf("0=ВОЛГА", "1= каспийское ")).correct)
        assertEquals(1, grade(fill, linkedSetOf("0=волга", "1=чёрное")).earned)
        assertTrue(grade(input, linkedSetOf(" париж ")).correct)
        assertFalse(grade(input, linkedSetOf("Лион")).correct)
        assertEquals(setOf("Париж"), grade(input, emptySet()).correctChoices)
    }

    @Test
    fun pollAndWordCloudGiveNoPoints() {
        assertEquals(0, grade(poll, setOf("r")).max)
        assertEquals(0, grade(cloud, setOf("радость")).earned)
        val run = app.deixis.core.quiz.QuizRun(file(poll, order))
        assertEquals(4, run.score().max)   // в сумму входят только вопросы с очками
    }

    @Test
    fun answerShapesAreCheckedPerType() {
        assertTrue(isValidAnswer(order, listOf("d", "c", "b", "a")))
        assertFalse(isValidAnswer(order, listOf("a", "b")))              // не все пункты
        assertFalse(isValidAnswer(order, listOf("a", "a", "b", "c")))
        assertTrue(isValidAnswer(match, listOf("x=y", "y=x")))
        assertFalse(isValidAnswer(match, listOf("x=y", "x=z")))          // одна левая часть дважды
        assertFalse(isValidAnswer(match, listOf("q=x")))
        assertTrue(isValidAnswer(fill, listOf("0=слово")))
        assertFalse(isValidAnswer(fill, listOf("5=слово")))              // такого пропуска нет
        assertFalse(isValidAnswer(input, listOf("x".repeat(500))))
        assertTrue(isValidAnswer(cloud, listOf("a", "b")))
        assertFalse(isValidAnswer(cloud, listOf("a", "b", "c")))         // больше maxWords
        assertTrue(isValidAnswer(poll, listOf("g")))
        assertFalse(isValidAnswer(poll, listOf("r", "g")))
    }

    @Test
    fun validatorKnowsTheNewTypesAndTheirMistakes() {
        fun check(q: QuizQuestion) = QuizValidator.validate(DeixisJson.encodeToString(QuizFile.serializer(), file(q)))
        for (q in listOf(order, match, fill, input, poll, cloud)) assertTrue(check(q).ok, "${q.type}: " + check(q).issues.joinToString { it.code })
        assertEquals("no_blanks", check(fill.copy(text = "Без пропусков")).errors.first().code)
        assertEquals("bad_accepted", check(input.copy(accepted = emptyList())).errors.first().code)
        assertEquals("bad_pair_count", check(match.copy(pairs = match.pairs.take(1))).errors.first().code)
        assertEquals("bad_max_words", check(cloud.copy(maxWords = 9)).errors.first().code)
    }

    @Test
    fun hallShowsEachTypeThroughTheSameOptionRows() {
        val q = quizContent(order, 0, 1, null)
        assertEquals(setOf("a", "b", "c", "d"), q.options.map { it.id }.toSet())
        assertTrue(q.text.contains("порядку"))
        val rev = quizContent(order, 0, 1, null, QuizPhase.REVEAL)
        assertEquals(listOf("a", "b", "c", "d"), rev.options.map { it.id })       // верный порядок
        assertEquals(listOf("1", "2", "3", "4"), rev.options.map { it.mark })
        val m = quizContent(match, 0, 1, null)
        assertEquals(6, m.options.size)                                          // три левых и три правых
        val f = quizContent(fill, 0, 1, null)
        assertTrue(f.text.startsWith("_____ впадает в _____ море"))
        assertEquals("Волга", quizContent(fill, 0, 1, null, QuizPhase.REVEAL).options.first().text.substringBefore(" /"))
        val p = quizContent(poll, 0, 1, null, QuizPhase.REVEAL, tally = mapOf("r" to 3, "g" to 1))
        assertTrue(p.neutral); assertTrue(p.options.first().text.contains("75 %"))
        val w = quizContent(cloud, 0, 1, null, QuizPhase.REVEAL, tally = mapOf("радость" to 5, "усталость" to 2))
        assertEquals("радость — 5", w.options.first().text)
    }

    @Test
    fun theSameShuffleForHallAndPhones() {
        assertEquals(QuizText.stableShuffle(order.options, order.id), QuizText.stableShuffle(order.options, order.id))
    }

    @Test
    fun liveGameTakesOrderAnswersAndWordCloudCounts() {
        var now = 0L
        val g = QuizGame(file(order, cloud), { now })
        val a = (g.join("Аня") as app.deixis.core.quiz.JoinResult.Ok).token
        val b = (g.join("Боря") as app.deixis.core.quiz.JoinResult.Ok).token
        g.start()
        assertEquals(AnswerResult.ACCEPTED, g.answer(a, linkedSetOf("a", "b", "c", "d")))
        assertEquals(AnswerResult.BAD_CHOICE, g.answer(b, linkedSetOf("a", "b")))
        g.closeQuestion()
        assertEquals(4, g.standings().first { it.name == "Аня" }.score)
        g.next()
        assertEquals(AnswerResult.ACCEPTED, g.answer(a, linkedSetOf("Радость", "дом")))
        assertEquals(AnswerResult.ACCEPTED, g.answer(b, linkedSetOf("радость")))
        assertEquals(mapOf("радость" to 2, "дом" to 1), g.tally())
        g.closeQuestion()
        assertEquals(GamePhase.REVEAL, g.phase)
        assertEquals(4, g.standings().first { it.name == "Аня" }.score)           // облако очков не даёт
    }
}
