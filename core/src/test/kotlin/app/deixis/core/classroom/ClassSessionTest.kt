package app.deixis.core.classroom

import app.deixis.core.DeixisJson
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizOption
import app.deixis.core.quiz.QuizPair
import app.deixis.core.quiz.QuizQuestion
import app.deixis.core.quiz.QuizTypes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Часы теста: время идёт только когда тест его двигает. */
internal class TestClock(var t: Long = 1_000_000L) : () -> Long {
    override fun invoke() = t
    fun advance(ms: Long) { t += ms }
}

internal fun single(id: String, text: String, right: String, vararg wrong: String, limit: Int? = 30) = QuizQuestion(
    id = id, type = QuizTypes.SINGLE, text = text, points = 10, timeLimitSec = limit, explanation = "Потому что $right",
    options = listOf(QuizOption("ok", right, correct = true)) + wrong.mapIndexed { i, w -> QuizOption("w$i", w) },
)

internal fun task(vararg slots: List<QuizQuestion>, max: Int = 3, show: Boolean = true) =
    ClassTask("t1", "Урок", slots.toList(), maxAttempts = max, showResult = show)

internal class Room(val clock: TestClock = TestClock(), code: String = "123456") {
    val s = ClassSession("Класс 5А", code, clock)
    fun join(device: String, name: String = "Имя $device"): JoinOut.Joined = assertIs(s.join(JoinIn(s.code, device, name)))
    fun q(j: JoinOut.Joined, device: String) = s.question(QuestionIn(device, j.key))
    fun ask(j: JoinOut.Joined, device: String): QuestionOut.Question = assertIs(q(j, device))
    fun answer(j: JoinOut.Joined, device: String, token: String, vararg c: String) = s.answer(AnswerIn(device, j.key, token, c.toList()))
}

class ClassSessionTest {

    private val river = single("q1", "Какая река длиннее?", "Волга", "Дон", "Урал", "Ока")

    @Test
    fun joinListsStudentsAndOneDeviceIsOneStudent() {
        val r = Room()
        val a = r.join("dev-a", "Анна")
        r.join("dev-b", "Борис")
        assertEquals(listOf("dev-a" to "Анна", "dev-b" to "Борис"), r.s.roster())
        // Чужое имя с другого устройства не занять.
        assertEquals(JoinOut.Error("name_taken"), r.s.join(JoinIn("123456", "dev-c", "  анна ")))
        // То же устройство под другим именем остаётся прежним учеником.
        val again = assertIs<JoinOut.Joined>(r.s.join(JoinIn("123456", "dev-a", "Вася")))
        assertEquals("Анна", again.name)
        assertEquals(2, r.s.roster().size)
        // Старый секрет входа после возвращения не годится.
        assertNotEquals(a.key, again.key)
        assertEquals(QuestionOut.Error("unknown_student"), r.s.question(QuestionIn("dev-a", a.key)))
        assertTrue(r.s.events().any { it.kind == ClassEventKind.RENAME_IGNORED })
        assertTrue(r.s.events().any { it.kind == ClassEventKind.NAME_TAKEN && it.suspicious })
        assertEquals(JoinOut.Error("bad_name"), r.s.join(JoinIn("123456", "dev-d", "   ")))
        assertEquals(JoinOut.Error("bad_device"), r.s.join(JoinIn("123456", "", "Имя")))
    }

    @Test
    fun wrongCodeIsRefusedAndBruteForceIsLocked() {
        val r = Room()
        repeat(10) { assertEquals(JoinOut.Error("bad_code"), r.s.join(JoinIn("000000", "d$it", "Имя$it"))) }
        // Десять промахов — комната замирает, даже верный код не пускает.
        assertEquals(JoinOut.Error("locked"), r.s.join(JoinIn("123456", "dev-a", "Анна")))
        r.clock.advance(61_000)
        assertIs<JoinOut.Joined>(r.s.join(JoinIn("123456", "dev-a", "Анна")))
    }

    @Test
    fun roomHasAStudentLimit() {
        val s = ClassSession("К", "111111", TestClock(), maxStudents = 2)
        assertIs<JoinOut.Joined>(s.join(JoinIn("111111", "a", "А")))
        assertIs<JoinOut.Joined>(s.join(JoinIn("111111", "b", "Б")))
        assertEquals(JoinOut.Error("full"), s.join(JoinIn("111111", "c", "В")))
    }

    @Test
    fun noTaskMeansWaiting() {
        val r = Room()
        val j = r.join("a")
        assertEquals(QuestionOut.Waiting, r.q(j, "a"))
        assertNull(r.s.board())
    }

    @Test
    fun issuedQuestionNeverCarriesTheAnswer() {
        val types = listOf(
            single("s", "Какая река длиннее?", "Волга", "Дон", "Урал"),
            QuizQuestion("m", QuizTypes.MULTIPLE, "Какие реки в России?", points = 10, timeLimitSec = 30,
                options = listOf(QuizOption("a", "Волга", true), QuizOption("b", "Нил"), QuizOption("c", "Лена", true))),
            QuizQuestion("tf", QuizTypes.TRUE_FALSE, "Земля круглая", answer = true, points = 10, timeLimitSec = 30),
            QuizQuestion("o", QuizTypes.ORDER, "По порядку", points = 10, timeLimitSec = 30,
                options = listOf(QuizOption("1", "Первый"), QuizOption("2", "Второй"), QuizOption("3", "Третий"), QuizOption("4", "Четвёртый"))),
            QuizQuestion("mt", QuizTypes.MATCH, "Страна — столица", points = 10, timeLimitSec = 30,
                pairs = listOf(QuizPair("p1", "Россия", "Москва"), QuizPair("p2", "Франция", "Париж"), QuizPair("p3", "Италия", "Рим"))),
            QuizQuestion("f", QuizTypes.FILL, "Столица России — {{Москва|москва}}.", points = 10, timeLimitSec = 30),
            QuizQuestion("i", QuizTypes.INPUT, "Назвать реку", points = 10, timeLimitSec = 30, accepted = listOf("Волга", "Нева"), explanation = "Тайное пояснение"),
        )
        val r = Room()
        r.s.assign(ClassTask("t", "Все типы", types.map { listOf(it) }))
        val j = r.join("a")
        var seen = 0
        while (true) {
            val q = r.q(j, "a")
            if (q !is QuestionOut.Question) break
            seen++
            val json = DeixisJson.encodeToString(QuestionOut.serializer(), q)
            for (leak in listOf("correct", "explanation", "accepted", "solution", "Тайное", "answer", "points")) assertFalse(json.contains(leak), "утечка «$leak» в $json")
            if (q.kind == QuizTypes.FILL) {
                assertFalse(json.contains("Москва"), json)
                assertEquals(1, q.blanks)
            }
            if (q.kind == QuizTypes.INPUT) assertTrue(q.options.isEmpty())
            // ID вариантов временные: настоящих id из файла ученик не видит.
            val realIds = types.flatMap { it.options.map { o -> o.id } + it.pairs.map { p -> p.id } }.toSet() - setOf("a", "b", "c") // «a/b/c» слишком короткие для поиска по тексту
            (q.options + q.lefts).forEach { assertTrue(Regex("[olr]\\d+").matches(it.id), it.id) }
            assertTrue(realIds.none { id -> (q.options + q.lefts).any { it.id == id } })
            // Порядок вопроса «по порядку» не совпадает с верным.
            if (q.kind == QuizTypes.ORDER) assertNotEquals(listOf("Первый", "Второй", "Третий", "Четвёртый"), q.options.map { it.text })
            // Отвечаем «чем попало», чтобы перейти дальше.
            val pick = when (q.kind) {
                QuizTypes.FILL -> listOf("0=Омск")
                QuizTypes.INPUT -> listOf("Лена")
                QuizTypes.MATCH -> q.lefts.mapIndexed { i, l -> "${l.id}=${q.options[i].id}" }
                QuizTypes.ORDER, QuizTypes.MULTIPLE -> q.options.map { it.id }
                else -> listOf(q.options.first().id)
            }
            assertIs<AnswerOut.Result>(r.s.answer(AnswerIn("a", j.key, q.token, pick)))
        }
        assertEquals(types.size, seen)
    }

    @Test
    fun correctAnswerAppearsOnlyInTheReplyToTheAnswer() {
        val r = Room()
        r.s.assign(task(listOf(river)))
        val j = r.join("a")
        val q = r.ask(j, "a")
        val right = q.options.first { it.text == "Волга" }.id
        val res = assertIs<AnswerOut.Result>(r.answer(j, "a", q.token, right))
        assertTrue(res.correct)
        assertEquals(10, res.earned)
        assertEquals(listOf(right), res.correctChoices)
        assertEquals("Потому что Волга", res.explanation)
        assertTrue(res.last)
        // Верный вариант в ответе — в тех ID, что видел именно этот ученик, а не настоящих.
        assertNotEquals("ok", right)
    }

    @Test
    fun hiddenResultKeepsTheAnswerSecretEvenAfterwards() {
        val r = Room()
        r.s.assign(task(listOf(river), show = false))
        val j = r.join("a")
        val q = r.ask(j, "a")
        val res = assertIs<AnswerOut.Result>(r.answer(j, "a", q.token, q.options.first().id))
        assertFalse(res.revealed)
        assertTrue(res.correctChoices.isEmpty() && res.explanation.isEmpty() && res.earned == 0)
    }

    @Test
    fun tokenIsOneTimeAndOldOrForeignTokensAreRefused() {
        val r = Room()
        r.s.assign(task(listOf(river), listOf(single("q2", "Столица?", "Москва", "Рим"))))
        val a = r.join("a")
        val b = r.join("b")
        val q1 = r.ask(a, "a")
        // Чужой токен (ученика b) и выдуманный не годятся.
        val qb = r.ask(b, "b")
        assertEquals(AnswerOut.Error("stale_token"), r.answer(a, "a", qb.token, q1.options.first().id))
        assertEquals(AnswerOut.Error("stale_token"), r.answer(a, "a", "000", q1.options.first().id))
        // Ответ принят один раз.
        assertIs<AnswerOut.Result>(r.answer(a, "a", q1.token, q1.options.first().id))
        // Повтор того же токена, даже с другим ответом, отвергнут и ничего не меняет.
        assertEquals(AnswerOut.Error("stale_token"), r.answer(a, "a", q1.token, q1.options.last().id))
        val q2 = r.ask(a, "a")
        assertNotEquals(q1.token, q2.token)
        // Токен предыдущего вопроса на новом вопросе — «старый».
        assertEquals(AnswerOut.Error("stale_token"), r.answer(a, "a", q1.token, q2.options.first().id))
        assertTrue(r.s.events().count { it.kind == ClassEventKind.STALE_TOKEN } >= 4)
        // Без секрета входа ответить за ученика нельзя.
        assertEquals(AnswerOut.Error("unknown_student"), r.s.answer(AnswerIn("a", "чужой", q2.token, listOf("o0"))))
    }

    @Test
    fun repeatedFetchGivesTheSameQuestionAndTokenWithShrinkingTime() {
        val r = Room()
        r.s.assign(task(listOf(river)))
        val j = r.join("a")
        val q1 = r.ask(j, "a")
        r.clock.advance(10_000)
        val q2 = r.ask(j, "a")
        assertEquals(q1.token, q2.token)
        assertEquals(q1.options, q2.options)
        assertEquals(20_000, q2.remainingMs)
        assertEquals(30_000, q2.totalMs)
    }

    @Test
    fun lateAnswerIsRefusedAndSecretStaysSecret() {
        val r = Room()
        r.s.assign(task(listOf(river), listOf(single("q2", "Столица?", "Москва", "Рим"))))
        val j = r.join("a")
        val b = r.join("b")
        val q = r.ask(j, "a")
        val qb = r.ask(b, "b")
        val right = q.options.first { it.text in setOf("Волга", "Москва") }.id
        // Ровно в пределах срока и запаса на сеть ответ ещё принимается.
        r.clock.advance(30_000 + ClassSession.GRACE_MS)
        assertIs<AnswerOut.Result>(r.answer(b, "b", qb.token, qb.options.first().id))
        // За пределами — отказ, без раскрытия верного ответа.
        r.clock.advance(1)
        val late = r.answer(j, "a", q.token, right)
        assertEquals(AnswerOut.Error("late"), late)
        assertTrue(r.s.events().any { it.kind == ClassEventKind.LATE_ANSWER && it.deviceId == "a" && it.suspicious })
        // Вопрос закрыт как не отвеченный, ученик идёт дальше; повтор после срока тоже отказ.
        assertEquals(AnswerOut.Error("stale_token"), r.answer(j, "a", q.token, right))
        val q2 = r.ask(j, "a")
        assertEquals(1, q2.index)
        val row = r.s.board()!!.rows.first { it.deviceId == "a" }
        assertEquals(0, row.attempts.single().earned)
    }

    @Test
    fun silentStudentTimesOutAndNextQuestionComes() {
        val r = Room()
        r.s.assign(task(listOf(river), listOf(single("q2", "Столица?", "Москва", "Рим"))))
        val j = r.join("a")
        r.ask(j, "a")
        r.clock.advance(40_000)
        val q2 = r.ask(j, "a")
        assertEquals(1, q2.index)
        assertTrue(r.s.events().any { it.kind == ClassEventKind.TIMEOUT })
        assertEquals(1, r.s.board()!!.slots.sumOf { it.timeouts })
    }

    @Test
    fun malformedAnswerDoesNotBurnTheToken() {
        val r = Room()
        r.s.assign(task(listOf(river)))
        val j = r.join("a")
        val q = r.ask(j, "a")
        assertEquals(AnswerOut.Error("bad_answer"), r.answer(j, "a", q.token, "w0"))          // настоящий id из файла — не годится
        assertEquals(AnswerOut.Error("bad_answer"), r.answer(j, "a", q.token, "o0", "o1"))    // два варианта на single
        assertEquals(AnswerOut.Error("bad_answer"), r.answer(j, "a", q.token))
        assertIs<AnswerOut.Result>(r.answer(j, "a", q.token, q.options.first().id))
    }

    @Test
    fun rejoinWithAPoolGivesADifferentQuestion() {
        val pool = listOf(single("q1#a", "Река А?", "Волга", "Дон"), single("q1#b", "Река Б?", "Лена", "Нил"), single("q1#c", "Река В?", "Обь", "Рейн"))
        val r = Room()
        r.s.assign(ClassTask("t1", "Пул", listOf(pool)))
        var j = r.join("a")
        var q0 = r.ask(j, "a")
        var prev = q0.text
        val texts = mutableListOf(prev)
        repeat(2) {
            // Новая попытка — только после конца прежней: пока она идёт, повторный вход её продолжает.
            r.answer(j, "a", q0.token, q0.options.first().id)
            j = r.join("a")
            val cur = r.ask(j, "a")
            assertNotEquals(prev, cur.text, "после повторного входа вопрос тот же")
            assertEquals(it + 2, cur.attempt)
            q0 = cur
            prev = cur.text
            texts += cur.text
        }
        // Три попытки — три разных вопроса пула.
        assertEquals(3, texts.toSet().size)
        // Прежние попытки засчитаны как сделанные.
        val row = r.s.board()!!.rows.single()
        assertEquals(listOf("finished", "finished", "active"), row.attempts.map { it.status })
        assertEquals(2, row.reentries)
        assertTrue(row.flagged)
    }

    @Test
    fun rejoinWithASingleQuestionChangesOrder() {
        val q = single("q1", "Какая?", "Волга", "Дон", "Урал", "Ока", "Обь", "Лена")
        val r = Room()
        r.s.assign(task(listOf(q), max = 4))
        var j = r.join("a")
        var cur = r.ask(j, "a")
        val seen = mutableListOf(cur.options.map { it.text })
        repeat(3) {
            r.answer(j, "a", cur.token, cur.options.first().id)
            j = r.join("a")
            cur = r.ask(j, "a")
            seen += cur.options.map { it.text }
        }
        assertEquals(seen.size, seen.toSet().size, "порядок вариантов повторился: $seen")
    }

    @Test
    fun rejoinWithManyQuestionsChangesTheirOrder() {
        val qs = (1..6).map { single("q$it", "Вопрос $it", "Да", "Нет") }
        val r = Room()
        r.s.assign(ClassTask("t1", "Шесть", qs.map { listOf(it) }))
        var j = r.join("a")
        fun order(): List<String> {
            val out = mutableListOf<String>()
            while (true) {
                val q = r.q(j, "a") as? QuestionOut.Question ?: break
                out += q.text
                r.answer(j, "a", q.token, q.options.first().id)
            }
            return out
        }
        val first = order()
        j = r.join("a")        // прежняя попытка кончилась: вход начинает новую
        val second = order()
        assertEquals(first.toSet(), second.toSet())
        assertNotEquals(first, second)
        assertEquals(6, r.s.board()!!.rows.single().attempts.first().answered)
    }

    @Test
    fun reenteringBeforeSeeingAnythingCostsNothing() {
        val r = Room()
        r.s.assign(task(listOf(river)))
        r.join("a")
        r.join("a")
        val row = r.s.board()!!.rows.single()
        assertEquals(1, row.attempts.size)
        assertEquals(0, row.reentries)
        assertFalse(row.flagged)
    }

    @Test
    fun reenteringDuringAnActiveAttemptResumesItEvenWithAttemptsLeft() {
        val r = Room()
        r.s.assign(task(listOf(river), listOf(single("q2", "Столица?", "Москва", "Рим")), max = 3))
        var j = r.join("a")
        val q = r.ask(j, "a")
        r.clock.advance(5_000)
        j = r.join("a")        // вкладку закрыли и открыли снова
        assertEquals(1, j.attempt)
        assertEquals(2, j.attemptsLeft, "зачётная попытка не сгорела")
        val again = r.ask(j, "a")
        assertEquals(q.token, again.token)
        assertEquals(25_000, again.remainingMs)
        assertTrue(r.s.events().any { it.kind == ClassEventKind.RESUMED })
        assertEquals(1, r.s.board()!!.rows.single().attempts.size)
        assertEquals(0, r.s.board()!!.rows.single().reentries)
    }

    @Test
    fun outOfAttemptsResumesInsteadOfGivingAFreshOne() {
        val r = Room()
        r.s.assign(task(listOf(river), listOf(single("q2", "Столица?", "Москва", "Рим")), max = 1))
        var j = r.join("a")
        val q = r.ask(j, "a")
        r.clock.advance(5_000)
        j = r.join("a")
        assertEquals(0, j.attemptsLeft)
        val again = r.ask(j, "a")
        assertEquals(q.token, again.token, "последняя попытка продолжается, а не начинается заново")
        assertEquals(25_000, again.remainingMs, "время идёт с первого показа")
        assertTrue(r.s.events().any { it.kind == ClassEventKind.RESUMED })
    }

    @Test
    fun finishedAttemptShowsDoneAndRetakeUsesAnotherAttempt() {
        val r = Room()
        r.s.assign(task(listOf(river), max = 2))
        var j = r.join("a")
        val q = r.ask(j, "a")
        r.answer(j, "a", q.token, q.options.first { it.text == "Волга" }.id)
        val done = assertIs<QuestionOut.Done>(r.q(j, "a"))
        assertEquals(100, done.percent)
        assertEquals(1, done.attempt)
        assertEquals(1, done.attemptsLeft)
        j = r.join("a")
        assertEquals(2, r.ask(j, "a").attempt)
        val row = r.s.board()!!.rows.single()
        assertEquals(100, row.officialPercent, "зачёт — первая попытка")
    }

    @Test
    fun layoutDiffersPerStudentButIsReproducible() {
        val opts = arrayOf("B", "C", "D", "E", "F", "G", "H")
        val qs = (1..5).map { listOf(single("q$it", "В$it", "A", *opts)) }
        val t = ClassTask("t1", "X", qs)
        val plans = (1..20).map { ClassPlanner.plan(t, "device-$it", 1, emptyList()).signature }
        assertTrue(plans.toSet().size >= 19, "у учеников почти одинаковая раскладка")
        assertEquals(ClassPlanner.plan(t, "device-1", 1, emptyList()).signature, ClassPlanner.plan(t, "device-1", 1, emptyList()).signature)
        assertNotEquals(ClassPlanner.plan(t, "device-1", 1, emptyList()).signature, ClassPlanner.plan(t, "device-1", 2, emptyList()).signature)
        // Порядок слотов: не у всех первый вопрос один и тот же.
        val firsts = (1..20).map { ClassPlanner.plan(t, "device-$it", 1, emptyList()).slotOrder.first() }.toSet()
        assertTrue(firsts.size > 1)
    }

    @Test
    fun leavingTheAppDuringAQuestionIsLoggedForTheTeacher() {
        val r = Room()
        r.s.assign(task(listOf(river)))
        val j = r.join("a")
        assertTrue(r.s.report(EventIn("a", j.key, "left_app")))     // вопроса ещё нет
        assertTrue(r.s.report(EventIn("a", j.key, "returned")))
        r.ask(j, "a")
        assertTrue(r.s.report(EventIn("a", j.key, "left_app")))     // вопрос открыт
        assertFalse(r.s.report(EventIn("a", j.key, "что-то")))
        assertFalse(r.s.report(EventIn("a", "чужой", "left_app")))
        val left = r.s.events().filter { it.kind == ClassEventKind.LEFT_APP }
        assertEquals(listOf(false, true), left.map { it.duringQuestion })
        assertEquals(listOf(false, true), left.map { it.suspicious })
        assertEquals(1, r.s.board()!!.rows.single().leftDuringQuestion)
        assertTrue(r.s.board()!!.rows.single().flagged)
        assertTrue(r.s.events(deviceId = "b").isEmpty())
        val lastSeq = r.s.events().last().seq
        assertTrue(r.s.events(afterSeq = lastSeq).isEmpty())
    }

    @Test
    fun boardSummarisesTheClass() {
        val r = Room()
        val qs = listOf(listOf(river), listOf(single("q2", "Столица?", "Москва", "Рим")))
        r.s.assign(ClassTask("t1", "Урок", qs, passPercent = 50))
        val good = r.join("good", "Анна"); val bad = r.join("bad", "Борис"); r.join("idle", "Вера")
        fun play(j: JoinOut.Joined, dev: String, right: Boolean) {
            while (true) {
                val q = r.q(j, dev) as? QuestionOut.Question ?: break
                val opt = if (right) q.options.first { it.text in setOf("Волга", "Москва") } else q.options.first { it.text !in setOf("Волга", "Москва") }
                r.answer(j, dev, q.token, opt.id)
            }
        }
        play(good, "good", true); play(bad, "bad", false)
        val b = r.s.board()!!
        assertEquals(3, b.students)
        assertEquals(2, b.finished)
        assertEquals(50, b.averagePercent)
        val rows = b.rows.associateBy { it.name }
        assertEquals(100, rows.getValue("Анна").officialPercent)
        assertEquals(true, rows.getValue("Анна").passed)
        assertEquals(0, rows.getValue("Борис").officialPercent)
        assertEquals(false, rows.getValue("Борис").passed)
        assertNotNull(rows.getValue("Вера").let { it.attempts.singleOrNull() }, "не начавший видит свою пустую попытку")
        assertEquals(listOf(1, 1), b.slots.map { it.correct })
        assertEquals(listOf(2, 2), b.slots.map { it.answered })
    }

    @Test
    fun assigningANewTaskClosesTheOldOne() {
        val r = Room()
        r.s.assign(task(listOf(river)))
        val j = r.join("a")
        val q = r.ask(j, "a")
        assertTrue(r.s.assign(ClassTask("t2", "Новое", listOf(listOf(single("n", "Н?", "Да", "Нет"))))))
        // Токен прежнего задания уже не годится.
        assertEquals(AnswerOut.Error("stale_token"), r.answer(j, "a", q.token, q.options.first().id))
        assertEquals("t1", r.s.board("t1")!!.taskId)
        assertEquals("Н?", r.ask(j, "a").text)
        r.s.close()
        assertEquals(QuestionOut.Error("closed"), r.q(j, "a"))
        assertEquals(JoinOut.Error("closed"), r.s.join(JoinIn("123456", "z", "Зоя")))
    }

    @Test
    fun taskFromQuizGroupsPoolsAndSkipsPolls() {
        val file = QuizFile(
            title = "Файл", questions = listOf(
                single("q1#a", "A?", "x", "y"), single("q1#b", "B?", "x", "y"), single("q2", "C?", "x", "y"),
                QuizQuestion("p", QuizTypes.POLL, "Опрос", options = listOf(QuizOption("a", "1"), QuizOption("b", "2"))),
            ),
        )
        val t = assertNotNull(ClassTask.fromQuiz("t", file))
        assertEquals(listOf(2, 1), t.slots.map { it.size })
        assertNull(ClassTask.fromQuiz("t", file.copy(questions = file.questions.takeLast(1))))
    }
}
