package app.deixis.core.classroom

import kotlinx.serialization.Serializable

/** Одна попытка ученика в итогах. [percent] — от всех очков задания, а не только от отвеченных. */
@Serializable
data class AttemptSummary(
    val no: Int, val earned: Int, val max: Int, val percent: Int, val answered: Int, val total: Int,
    /** active, finished, abandoned. */
    val status: String,
)

@Serializable
data class BoardRow(
    val deviceId: String, val name: String,
    val attempts: List<AttemptSummary>,
    /**
     * Зачётный результат — первая попытка: повторный вход даёт другой вопрос, но зачёта не улучшает. Остальные попытки
     * учитель видит в [attempts]. Null — ученик ещё ничего не начал.
     */
    val officialPercent: Int?,
    val passed: Boolean?,
    /** Сколько раз ученик входил заново и сколько раз выходил из приложения посреди вопроса. */
    val reentries: Int,
    val leftDuringQuestion: Int,
    /** Есть повод взглянуть в журнал. */
    val flagged: Boolean,
)

/** Как справились с вопросом (слотом): сколько ответили и сколько верно. */
@Serializable
data class SlotStat(val slot: Int, val text: String, val answered: Int, val correct: Int, val timeouts: Int)

@Serializable
data class ClassBoard(
    val taskId: String, val title: String,
    val rows: List<BoardRow>,
    val students: Int,
    /** Закончили первую попытку. */
    val finished: Int,
    /** Средний зачётный результат по тем, кто закончил; null — никто. */
    val averagePercent: Int?,
    val slots: List<SlotStat>,
)

internal data class Score(val earned: Int, val max: Int, val percent: Int, val passed: Boolean?)

internal object ClassBoardBuilder {
    fun score(a: Attempt, task: ClassTask): Score {
        val earned = a.outcomes.sumOf { it.result.earned }
        val max = (0 until task.size).sumOf { a.plan.question(task, it).points }
        val percent = if (max == 0) 0 else earned * 100 / max
        return Score(earned, max, percent, if (task.passPercent > 0) percent >= task.passPercent else null)
    }

    fun build(task: ClassTask, students: List<Student>, log: List<ClassEvent>): ClassBoard {
        val rows = students.map { s ->
            val list = s.attempts[task.id].orEmpty()
            val summaries = list.map { a ->
                val sc = score(a, task)
                AttemptSummary(a.no, sc.earned, sc.max, sc.percent, a.outcomes.count { it.how == How.ANSWERED }, task.size, a.status.name.lowercase())
            }
            val mine = log.filter { it.deviceId == s.deviceId }
            val reentries = mine.count { it.kind == ClassEventKind.REJOINED }
            val left = mine.count { it.kind == ClassEventKind.LEFT_APP && it.duringQuestion }
            val first = list.firstOrNull()
            val official = first?.let { summaries.first().percent }
            BoardRow(
                s.deviceId, s.name, summaries, official,
                if (first != null && task.passPercent > 0 && first.status != AttemptStatus.ACTIVE) summaries.first().percent >= task.passPercent else null,
                reentries, left, mine.any { it.suspicious },
            )
        }
        val done = rows.filter { r -> r.attempts.firstOrNull()?.let { it.status != "active" } == true }
        val slotStats = task.slots.mapIndexed { si, pool ->
            val out = students.flatMap { s -> s.attempts[task.id].orEmpty().flatMap { it.outcomes } }.filter { it.slot == si }
            SlotStat(si, pool.first().text.take(SLOT_TEXT), out.count { it.how == How.ANSWERED }, out.count { it.how == How.ANSWERED && it.result.correct }, out.count { it.how == How.TIMEOUT })
        }
        return ClassBoard(
            task.id, task.title, rows, students.size, done.size,
            done.mapNotNull { it.officialPercent }.let { if (it.isEmpty()) null else it.sum() / it.size },
            slotStats,
        )
    }

    private const val SLOT_TEXT = 80
}
