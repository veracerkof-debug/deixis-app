package app.deixis.core.quiz

import kotlin.random.Random

/** Итог проверки одного ответа. [earned] из [max] очков вопроса; [correct] — полностью верно. */
data class QuestionResult(
    val questionId: String,
    val earned: Int,
    val max: Int,
    val correct: Boolean,
    /** Какие варианты были верными (для показа после ответа). */
    val correctChoices: Set<String>,
)

/**
 * Проверка ответа. [chosen] — id выбранных вариантов; у truefalse это [QuizTypes.CHOICE_TRUE] или
 * [QuizTypes.CHOICE_FALSE]. Чистая функция: правильные ответы живут только на стороне, которая проверяет
 * (приёмник), и уходят игроку после открытия результата.
 */
fun grade(q: QuizQuestion, chosen: Set<String>): QuestionResult {
    when (q.type) {
        QuizTypes.ORDER, QuizTypes.MATCH, QuizTypes.FILL, QuizTypes.INPUT, QuizTypes.POLL, QuizTypes.WORDCLOUD -> return gradeOpen(q, chosen)
    }
    val right: Set<String> = when (q.type) {
        QuizTypes.TRUE_FALSE -> setOf(if (q.answer == true) QuizTypes.CHOICE_TRUE else QuizTypes.CHOICE_FALSE)
        else -> q.options.filter { it.correct }.map { it.id }.toSet()
    }
    // Чужие id не засчитываются и не мешают: считаем только известные варианты.
    val known = if (q.type == QuizTypes.TRUE_FALSE) setOf(QuizTypes.CHOICE_TRUE, QuizTypes.CHOICE_FALSE) else q.options.map { it.id }.toSet()
    val picked = chosen.intersect(known)
    val exact = picked == right
    val earned = when {
        exact -> q.points
        q.type == QuizTypes.MULTIPLE && q.scoring == QuizQuestion.SCORING_PARTIAL && right.isNotEmpty() -> {
            val net = picked.count { it in right } - picked.count { it !in right }
            (q.points * net.coerceAtLeast(0) / right.size)
        }
        else -> 0
    }
    return QuestionResult(q.id, earned, q.points, exact, right)
}

/**
 * Остальные типы. Ответ — список слов-«жетонов» в порядке, как прислал игрок: порядок — id в его порядке;
 * сопоставление — `левыйId=правыйId`; пропуски — `номер=слово`; ввод — само слово; опрос — id варианта; облако — слова.
 * Опрос и облако слов очков не дают.
 */
private fun gradeOpen(q: QuizQuestion, chosen: Set<String>): QuestionResult {
    val given = chosen.toList()
    fun fraction(ok: Int, of: Int, right: Set<String>): QuestionResult {
        val exact = of > 0 && ok == of && given.size <= of
        val earned = when {
            exact -> q.points
            q.scoring == QuizQuestion.SCORING_PARTIAL && of > 0 -> q.points * ok / of
            else -> 0
        }
        return QuestionResult(q.id, earned, q.points, exact, right)
    }
    return when (q.type) {
        QuizTypes.ORDER -> {
            val ids = q.options.map { it.id }
            val ok = ids.indices.count { given.getOrNull(it) == ids[it] }
            fraction(ok, ids.size, LinkedHashSet(ids))
        }
        QuizTypes.MATCH -> {
            val right = q.pairs.map { "${it.id}=${it.id}" }.toSet()
            fraction(given.toSet().count { it in right }, q.pairs.size, right)
        }
        QuizTypes.FILL -> {
            val blanks = QuizText.fillBlanks(q.text)
            val byIndex = given.mapNotNull { t -> t.substringBefore('=', "").toIntOrNull()?.let { i -> i to t.substringAfter('=') } }.toMap()
            val ok = blanks.indices.count { i -> byIndex[i]?.let { w -> blanks[i].any { QuizText.normalize(it) == QuizText.normalize(w) } } == true }
            fraction(ok, blanks.size, blanks.indices.map { "$it=${blanks[it].firstOrNull().orEmpty()}" }.toSet())
        }
        QuizTypes.INPUT -> {
            val word = given.firstOrNull()?.let(QuizText::normalize)
            val ok = word != null && q.accepted.any { QuizText.normalize(it) == word }
            QuestionResult(q.id, if (ok) q.points else 0, q.points, ok, q.accepted.toSet())
        }
        else -> QuestionResult(q.id, 0, 0, given.isNotEmpty(), emptySet())   // опрос, облако слов
    }
}

/**
 * Годится ли ответ [chosen] для вопроса: тип, состав и длина. Проверка в одном месте для игры и самостоятельного
 * прохождения; лишнее и чужое отвергается, а не обрезается молча.
 */
fun isValidAnswer(q: QuizQuestion, chosen: Collection<String>): Boolean {
    if (chosen.isEmpty()) return false
    return when (q.type) {
        QuizTypes.TRUE_FALSE -> chosen.size == 1 && chosen.first() in setOf(QuizTypes.CHOICE_TRUE, QuizTypes.CHOICE_FALSE)
        QuizTypes.SINGLE, QuizTypes.POLL -> chosen.size == 1 && chosen.first() in q.options.map { it.id }
        QuizTypes.MULTIPLE -> q.options.map { it.id }.toSet().containsAll(chosen)
        QuizTypes.ORDER -> chosen.size == q.options.size && chosen.toSet() == q.options.map { it.id }.toSet()
        QuizTypes.MATCH -> {
            val ids = q.pairs.map { it.id }.toSet()
            val lefts = chosen.map { it.substringBefore('=') }
            chosen.all { it.substringBefore('=') in ids && it.substringAfter('=', "") in ids } && lefts.toSet().size == lefts.size
        }
        QuizTypes.FILL -> {
            val n = QuizText.fillBlanks(q.text).size
            chosen.all { t -> t.substringBefore('=', "").toIntOrNull()?.let { it in 0 until n } == true && t.substringAfter('=').length <= MAX_WORD }
        }
        QuizTypes.INPUT -> chosen.size == 1 && chosen.first().length <= MAX_INPUT
        QuizTypes.WORDCLOUD -> chosen.size <= q.maxWords.coerceIn(1, 5) && chosen.all { it.isNotBlank() && it.length <= MAX_WORD }
        else -> false
    }
}

const val MAX_WORD = 40
const val MAX_INPUT = 120

/** Итог прохождения. */
data class QuizScore(val earned: Int, val max: Int, val percent: Int, val passed: Boolean?)

/**
 * Самостоятельное прохождение без ведущего: порядок вопросов и вариантов, ответы, итог.
 * Данных об учениках не хранит; живёт, пока открыт плеер.
 */
class QuizRun(val quiz: QuizFile, random: Random = Random.Default) {
    /** Вопросы в том порядке, в каком их увидит ученик; варианты перемешаны, если так задано. */
    val questions: List<QuizQuestion> = quiz.questions.let { qs ->
        val ordered = if (quiz.settings.shuffleQuestions) qs.shuffled(random) else qs
        if (quiz.settings.shuffleOptions) ordered.map { if (it.options.size > 1) it.copy(options = it.options.shuffled(random)) else it } else ordered
    }

    private val results = LinkedHashMap<String, QuestionResult>()

    var index = 0
        private set

    val current: QuizQuestion? get() = questions.getOrNull(index)
    val finished: Boolean get() = index >= questions.size

    /** Время на текущий вопрос, секунд; null — без ограничения. */
    val currentTimeLimitSec: Int? get() = current?.let { it.timeLimitSec ?: quiz.settings.defaultTimeLimitSec }

    /** Принять ответ на текущий вопрос. Повторный ответ на тот же вопрос не принимается. */
    fun answer(chosen: Set<String>): QuestionResult? {
        val q = current ?: return null
        if (q.id in results) return results[q.id]
        return grade(q, chosen).also { results[q.id] = it }
    }

    /** Время вышло: вопрос без ответа засчитывается как неверный. */
    fun timeUp(): QuestionResult? = answer(emptySet())

    /** К следующему вопросу; без ответа на текущий не уходит. */
    fun next(): Boolean {
        val q = current ?: return false
        if (q.id !in results) return false
        index++
        return !finished
    }

    fun result(questionId: String): QuestionResult? = results[questionId]

    fun score(): QuizScore {
        val earned = results.values.sumOf { it.earned }
        val max = questions.filter { QuizTypes.isScored(it.type) }.sumOf { it.points }
        val percent = if (max == 0) 0 else earned * 100 / max
        val pass = quiz.settings.passPercent
        return QuizScore(earned, max, percent, if (pass > 0) percent >= pass else null)
    }
}
