package app.deixis.core.classroom

import app.deixis.core.quiz.PlayOption
import app.deixis.core.quiz.QuestionResult
import app.deixis.core.quiz.QuizQuestion
import app.deixis.core.quiz.QuizText
import app.deixis.core.quiz.QuizTexts
import app.deixis.core.quiz.QuizTypes
import app.deixis.core.quiz.grade
import app.deixis.core.quiz.isValidAnswer
import app.deixis.core.quizMark
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom

// ——— Сообщения «ученик ↔ учитель». Верных ответов здесь нет нигде, кроме [AnswerOut.Result] — после ответа ———

@Serializable data class JoinIn(val code: String, val deviceId: String, val name: String)
@Serializable data class QuestionIn(val deviceId: String, val key: String)
@Serializable data class AnswerIn(val deviceId: String, val key: String, val token: String, val choices: List<String>)
@Serializable data class EventIn(val deviceId: String, val key: String, val kind: String)
@Serializable data class NickIn(val deviceId: String, val key: String, val name: String)
/** Учитель: сменить ник ученика. */
@Serializable data class RenameIn(val deviceId: String, val name: String)
/** Учитель: исключить или вернуть ученика. */
@Serializable data class DeviceIn(val deviceId: String)
/** Учитель: закрыть или открыть смену ников самими учениками. */
@Serializable data class LockIn(val locked: Boolean)

/** Ник ученика для него самого. [byTeacher] — ник задан учителем и от ученика не зависит; [error] пуст, если всё принято. */
@Serializable
data class MeOut(val name: String = "", val byTeacher: Boolean = false, val namesLocked: Boolean = false, val error: String = "")

/** Строка списка учеников для учителя. */
@Serializable
data class RosterEntry(val deviceId: String, val name: String, val byTeacher: Boolean, val kicked: Boolean)

/** Ответ на вход. Код ошибки: bad_code, locked, bad_name, bad_device, name_taken, full, closed, kicked. */
@Serializable
sealed interface JoinOut {
    /** [key] — секрет этого входа: без него чужой ID устройства ничего не даёт. */
    @Serializable @SerialName("joined")
    data class Joined(val key: String, val name: String, val room: String, val taskTitle: String?, val attempt: Int, val attemptsLeft: Int, val nameByTeacher: Boolean = false,
        /** Факт для ученика: у каждого свой порядок вопросов и вариантов (настройки учителя; менять их ученик не может). */
        val shuffledQuestions: Boolean = false, val shuffledOptions: Boolean = false) : JoinOut
    @Serializable @SerialName("error") data class Error(val code: String) : JoinOut
}

/**
 * Что ученик видит вместо вопроса. В [Question] — только то, что нужно, чтобы ответить: ID вариантов временные
 * (годны только для этого вопроса этого ученика), верного ответа, пояснения и очков нет.
 */
@Serializable
sealed interface QuestionOut {
    @Serializable @SerialName("question")
    data class Question(
        /** Одноразовый токен: ответ принимается один раз и только с ним. */
        val token: String,
        val attempt: Int, val index: Int, val total: Int,
        val text: String, val kind: String, val multiple: Boolean,
        /** Для order — уже перемешано, для match — правые части. */
        val options: List<PlayOption>,
        /** match: левые части. */
        val lefts: List<PlayOption> = emptyList(),
        /** fill: сколько пропусков. */
        val blanks: Int = 0,
        /** Сколько осталось, миллисекунд, по часам учителя; срок на стороне учителя, а не телефона. */
        val remainingMs: Long, val totalMs: Long,
    ) : QuestionOut
    /** Попытка закончена. */
    @Serializable @SerialName("done")
    data class Done(val attempt: Int, val earned: Int, val max: Int, val percent: Int, val passed: Boolean?, val attemptsLeft: Int) : QuestionOut
    /** Задание ещё не выдано. */
    @Serializable @SerialName("waiting") data object Waiting : QuestionOut
    /** Код: unknown_student, closed. */
    @Serializable @SerialName("error") data class Error(val code: String) : QuestionOut
}

@Serializable
sealed interface AnswerOut {
    /**
     * Ответ принят. Если задание скрывает результат, [revealed] = false и остальное пусто. [correctChoices] —
     * ID вариантов, как их видел этот ученик (для order — в верном порядке).
     */
    @Serializable @SerialName("result")
    data class Result(
        val revealed: Boolean, val correct: Boolean = false, val earned: Int = 0, val max: Int = 0,
        val correctChoices: List<String> = emptyList(), val solution: List<String> = emptyList(),
        val explanation: String = "", val last: Boolean = false,
    ) : AnswerOut
    /** Код: unknown_student, stale_token, late, bad_answer. */
    @Serializable @SerialName("error") data class Error(val code: String) : AnswerOut
}

enum class ClassEventKind {
    JOINED, REJOINED, RESUMED, NAME_TAKEN, RENAME_IGNORED, BAD_CODE,
    /** Учитель сменил ник (detail — прежний), исключил ученика, вернул его или открыл/закрыл смену ников. */
    RENAMED, KICKED, ALLOWED, NAMES_LOCKED,
    TASK_ASSIGNED, QUESTION_ISSUED, ANSWERED, TIMEOUT, LATE_ANSWER, STALE_TOKEN, BAD_ANSWER, LEFT_APP, RETURNED,
    /** Попытка закрыта без завершения: ученик вошёл заново. */
    ABANDONED,
}

/** Запись журнала. [duringQuestion] определяет учитель-ядро по своему состоянию, а не ученик по своим словам. */
@Serializable
data class ClassEvent(
    val seq: Int, val at: Long, val deviceId: String, val name: String, val kind: ClassEventKind,
    val attempt: Int = 0, val questionIndex: Int = -1, val duringQuestion: Boolean = false, val detail: String = "",
) {
    /** Событие, на которое учителю стоит взглянуть. */
    val suspicious: Boolean get() = when (kind) {
        ClassEventKind.REJOINED, ClassEventKind.LATE_ANSWER, ClassEventKind.STALE_TOKEN, ClassEventKind.NAME_TAKEN -> true
        ClassEventKind.KICKED -> detail.isNotEmpty()
        ClassEventKind.LEFT_APP -> duringQuestion
        else -> false
    }
}

/** Как закончился вопрос. */
internal enum class How { ANSWERED, TIMEOUT, ABANDONED }

internal class Outcome(val position: Int, val slot: Int, val question: QuizQuestion, val result: QuestionResult, val how: How)

internal class Issued(
    val token: String, val position: Int, val question: QuizQuestion,
    /** Показанный id → настоящий. */
    val ids: Map<String, String>, val issuedAt: Long, val limitMs: Long, val view: QuestionOut.Question,
) { val deadline: Long get() = issuedAt + limitMs }

internal enum class AttemptStatus { ACTIVE, FINISHED, ABANDONED }

internal class Attempt(val no: Int, val plan: AttemptPlan, val startedAt: Long) {
    var status = AttemptStatus.ACTIVE
    var cursor = 0
    var issued: Issued? = null
    /** Хоть один вопрос уже показан: после этого пересмотр раскладки означал бы подсказку. */
    var seenAny = false
    val outcomes = ArrayList<Outcome>()
}

internal class Student(val deviceId: String, var name: String, var key: String, val joinedAt: Long) {
    /** Ник задан учителем: ученик его не меняет, повторный вход его не трогает. */
    var byTeacher = false
    /** Исключён: ключ мёртв, вход закрыт, пока учитель не вернёт. */
    var kicked = false
    val attempts = HashMap<String, MutableList<Attempt>>()
}

/**
 * Комната учителя («Класс»). Живёт на устройстве учителя, ученики по Wi-Fi входят по [code]. Всё, что решает
 * честность, — здесь: токены, сроки, проверка, попытки, перемешивание. Телефон ученика только показывает и присылает выбор.
 *
 * Потокобезопасно: вся работа — под одним замком (комната на десятки учеников, вызовы короткие).
 */
class ClassSession(
    val title: String,
    val code: String = newCode(),
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    val maxStudents: Int = MAX_STUDENTS,
) {
    private val lock = Any()
    private val students = LinkedHashMap<String, Student>()
    private val log = ArrayList<ClassEvent>()
    private var seq = 0
    private var badCodes = ArrayList<Long>()
    private var lockedUntil = 0L
    private val taskList = LinkedHashMap<String, ClassTask>()
    private var currentTask: ClassTask? = null
    private var open = true
    private var namesLocked = false

    val task: ClassTask? get() = synchronized(lock) { currentTask }
    val isOpen: Boolean get() = synchronized(lock) { open }

    /** Ученики в порядке входа: ID устройства и имя. */
    fun roster(): List<Pair<String, String>> = synchronized(lock) { students.values.filter { !it.kicked }.map { it.deviceId to it.name } }

    /** Ученики с признаками для учителя: в порядке входа, исключённые тоже (их можно вернуть). */
    fun students(): List<RosterEntry> = synchronized(lock) { students.values.map { RosterEntry(it.deviceId, it.name, it.byTeacher, it.kicked) } }

    val namesAreLocked: Boolean get() = synchronized(lock) { namesLocked }

    // ——— Учитель ———

    /**
     * Учитель задаёт ник ученику, в том числе против его воли. Ник «заперт»: ученик не меняет его сам, повторный вход
     * его не трогает. Пусто, длиннее [MAX_NICK] или с управляющими знаками — отказ (null); дубль чужого ника получает
     * суффикс. Возвращает итоговый ник.
     */
    fun rename(deviceId: String, nick: String): String? = synchronized(lock) {
        val s = students[deviceId.trim()] ?: return null
        val n = validNick(nick) ?: return null
        val final = unique(n, s.deviceId)
        val old = s.name
        s.name = final
        s.byTeacher = true
        event(s.deviceId, final, ClassEventKind.RENAMED, detail = old)
        final
    }

    /** Исключить: попытка закрывается, секрет умирает, вход по этому устройству закрыт до [allow]. */
    fun kick(deviceId: String): Boolean = synchronized(lock) {
        val s = students[deviceId.trim()] ?: return false
        if (s.kicked) return false
        currentTask?.let { t -> s.attempts[t.id]?.lastOrNull()?.let { a -> if (a.status == AttemptStatus.ACTIVE) abandon(s, a, t, ClassEventKind.ABANDONED, "исключён") } }
        s.kicked = true
        s.key = newKey()
        event(s.deviceId, s.name, ClassEventKind.KICKED)
        true
    }

    /** Вернуть исключённого: вход снова открыт (войти нужно заново). */
    fun allow(deviceId: String): Boolean = synchronized(lock) {
        val s = students[deviceId.trim()] ?: return false
        if (!s.kicked) return false
        s.kicked = false
        event(s.deviceId, s.name, ClassEventKind.ALLOWED)
        true
    }

    /** Закрыть или открыть смену ников самими учениками для всего класса; ники, заданные учителем, заперты всегда. */
    fun lockNames(locked: Boolean) = synchronized(lock) {
        if (namesLocked == locked) return@synchronized
        namesLocked = locked
        event("", "", ClassEventKind.NAMES_LOCKED, detail = locked.toString())
    }

    /** Ученик меняет ник сам — пока класс и сам ник не заперты. */
    fun studentRename(req: NickIn): MeOut = synchronized(lock) {
        val s = auth(req.deviceId, req.key) ?: return MeOut(error = "unknown_student")
        if (namesLocked || s.byTeacher) {
            event(s.deviceId, s.name, ClassEventKind.RENAME_IGNORED, detail = req.name.take(MAX_NICK))
            return me(s, "locked")
        }
        val n = validNick(req.name) ?: return me(s, "bad_name")
        s.name = unique(n, s.deviceId)
        me(s)
    }

    /** Актуальный ник ученика (в том числе после правки учителя). */
    fun me(deviceId: String, key: String): MeOut = synchronized(lock) {
        val s = auth(deviceId, key) ?: return MeOut(error = "unknown_student")
        me(s)
    }

    private fun me(s: Student, error: String = "") = MeOut(s.name, s.byTeacher, namesLocked, error)

    /** Выдать задание всем. Прежнее закрывается; его результаты остаются в [board]. */
    fun assign(task: ClassTask): Boolean = synchronized(lock) {
        if (!open) return false
        if (currentTask != null) endTask()
        taskList[task.id] = task
        currentTask = task
        event("", "", ClassEventKind.TASK_ASSIGNED, detail = task.id)
        true
    }

    /** Остановить приём ответов: открытые вопросы закрываются как не отвеченные. */
    fun endTask() = synchronized(lock) {
        val t = currentTask ?: return@synchronized
        for (s in students.values) s.attempts[t.id]?.lastOrNull()?.let { a ->
            if (a.status == AttemptStatus.ACTIVE) abandon(s, a, t, ClassEventKind.ABANDONED, "конец задания")
        }
        currentTask = null
    }

    fun close() = synchronized(lock) { endTask(); open = false }

    /** Журнал для учителя: всё или только одного ученика; [afterSeq] — только новое. */
    fun events(afterSeq: Int = 0, deviceId: String? = null): List<ClassEvent> = synchronized(lock) {
        sweep()
        log.filter { it.seq > afterSeq && (deviceId == null || it.deviceId == deviceId) }
    }

    /** Итоги по заданию (по умолчанию — по текущему). */
    fun board(taskId: String? = null): ClassBoard? = synchronized(lock) {
        sweep()
        val t = (taskId?.let { taskList[it] } ?: currentTask ?: taskList.values.lastOrNull()) ?: return@synchronized null
        ClassBoardBuilder.build(t, students.values.toList(), log)
    }

    // ——— Ученик ———

    fun join(req: JoinIn): JoinOut = synchronized(lock) {
        val t = now()
        if (!open) return JoinOut.Error("closed")
        if (t < lockedUntil) return JoinOut.Error("locked")
        val device = req.deviceId.trim()
        if (device.isEmpty() || device.length > MAX_DEVICE_ID) return JoinOut.Error("bad_device")
        if (!codeEquals(req.code.trim(), code)) {
            badCodes.removeAll { it < t - BAD_CODE_WINDOW_MS }
            badCodes.add(t)
            if (badCodes.size >= MAX_BAD_CODES) { lockedUntil = t + LOCK_MS; badCodes.clear() }
            event(device, "", ClassEventKind.BAD_CODE)
            return JoinOut.Error("bad_code")
        }
        val name = cleanName(req.name) ?: return JoinOut.Error("bad_name")
        var s = students[device]
        if (s != null && s.kicked) {
            event(device, s.name, ClassEventKind.KICKED, detail = "вход закрыт")
            return JoinOut.Error("kicked")
        }
        if (s == null) {
            // Один ученик — одно устройство: чужое имя с другого устройства не занять.
            if (students.values.any { !it.kicked && it.name.equals(name, ignoreCase = true) }) {
                event(device, name, ClassEventKind.NAME_TAKEN)
                return JoinOut.Error("name_taken")
            }
            if (students.size >= maxStudents) return JoinOut.Error("full")
            s = Student(device, name, newKey(), t)
            students[device] = s
            event(device, name, ClassEventKind.JOINED)
        } else {
            // То же устройство возвращается: новый секрет (старый перестаёт работать), имя — прежнее.
            s.key = newKey()
            if (!s.name.equals(name, ignoreCase = true)) event(device, s.name, ClassEventKind.RENAME_IGNORED, detail = name.take(MAX_NAME))
        }
        val task = currentTask
        var attemptNo = 0
        var left = 0
        if (task != null) {
            val list = s.attempts.getOrPut(task.id) { ArrayList() }
            val last = list.lastOrNull()
            // Идущая попытка продолжается всегда: тот же вопрос, тот же токен и срок. Закрыли вкладку или потеряли ключ — зачётная
            // попытка не сгорает, а «подсмотреть» другой вопрос пула повторным входом нельзя. Новая попытка — только после конца прежней.
            if (last == null) startAttempt(s, task, list)
            else if (last.status == AttemptStatus.ACTIVE) {
                if (last.seenAny) event(s.deviceId, s.name, ClassEventKind.RESUMED, attempt = last.no, duringQuestion = last.issued != null)
            } else if (list.size < task.maxAttempts) {
                event(s.deviceId, s.name, ClassEventKind.REJOINED, attempt = last.no, detail = "после завершения")
                startAttempt(s, task, list)
            }
            val cur = list.last()
            attemptNo = cur.no
            left = (task.maxAttempts - list.size).coerceAtLeast(0)
        }
        JoinOut.Joined(s.key, s.name, title, task?.title, attemptNo, left, s.byTeacher, task?.shuffleQuestions ?: false, task?.shuffleOptions ?: false)
    }

    /** Текущий вопрос ученика: следующий, а если прежний ещё не отвечен и не просрочен — тот же с тем же токеном. */
    fun question(req: QuestionIn): QuestionOut = synchronized(lock) {
        if (!open) return QuestionOut.Error("closed")
        val s = auth(req.deviceId, req.key) ?: return QuestionOut.Error("unknown_student")
        val task = currentTask ?: return QuestionOut.Waiting
        val list = s.attempts.getOrPut(task.id) { ArrayList() }
        val a = list.lastOrNull() ?: startAttempt(s, task, list)
        resolveExpired(s, a, task)
        if (a.status != AttemptStatus.ACTIVE) return done(a, task, list.size)
        a.issued?.let { return it.view.copy(remainingMs = (it.deadline - now()).coerceIn(0, it.limitMs)) }
        if (a.cursor >= task.size) { finish(a); return done(a, task, list.size) }
        issue(s, a, task).view
    }

    fun answer(req: AnswerIn): AnswerOut = synchronized(lock) {
        val s = auth(req.deviceId, req.key) ?: return AnswerOut.Error("unknown_student")
        val task = currentTask ?: return AnswerOut.Error("stale_token")
        val a = s.attempts[task.id]?.lastOrNull() ?: return AnswerOut.Error("stale_token")
        val iss = a.issued
        // Старый, чужой и уже использованный токены неотличимы: «не тот».
        if (a.status != AttemptStatus.ACTIVE || iss == null || !tokenEquals(req.token, iss.token)) {
            event(s.deviceId, s.name, ClassEventKind.STALE_TOKEN, attempt = a.no, questionIndex = iss?.position ?: -1, duringQuestion = iss != null)
            return AnswerOut.Error("stale_token")
        }
        val t = now()
        if (t > iss.deadline + GRACE_MS) {
            // Опоздал: вопрос закрыт как не отвеченный, верный ответ не раскрывается.
            event(s.deviceId, s.name, ClassEventKind.LATE_ANSWER, attempt = a.no, questionIndex = iss.position, detail = "${t - iss.deadline} мс")
            resolve(s, a, task, iss, How.TIMEOUT, emptySet(), log = false)
            return AnswerOut.Error("late")
        }
        val real = translate(iss, req.choices) ?: run {
            // Мусор не гасит токен: ученик может повторить в срок.
            event(s.deviceId, s.name, ClassEventKind.BAD_ANSWER, attempt = a.no, questionIndex = iss.position)
            return AnswerOut.Error("bad_answer")
        }
        val r = resolve(s, a, task, iss, How.ANSWERED, real, log = true)
        val last = a.status != AttemptStatus.ACTIVE
        if (!task.showResult) return AnswerOut.Result(revealed = false, last = last)
        val q = iss.question
        val back = iss.ids.entries.associate { (shown, realId) -> shown to realId }
        fun shownOf(realId: String) = back.entries.firstOrNull { it.value == realId }?.key
        val choices = when (q.type) {
            QuizTypes.SINGLE, QuizTypes.MULTIPLE, QuizTypes.TRUE_FALSE, QuizTypes.ORDER -> r.correctChoices.mapNotNull(::shownOf)
            else -> emptyList()
        }
        val solution = when (q.type) {
            QuizTypes.MATCH -> q.pairs.map { "${it.left} → ${it.right}" }
            QuizTypes.FILL -> QuizText.fillBlanks(q.text).map { it.firstOrNull().orEmpty() }
            QuizTypes.INPUT -> q.accepted
            else -> emptyList()
        }
        AnswerOut.Result(true, r.correct, r.earned, r.max, choices, solution, q.explanation, last)
    }

    /** Сообщение приложения ученика: `left_app` — свернул или вышел, `returned` — вернулся. */
    fun report(req: EventIn): Boolean = synchronized(lock) {
        val s = auth(req.deviceId, req.key) ?: return false
        val kind = when (req.kind) {
            "left_app" -> ClassEventKind.LEFT_APP
            "returned" -> ClassEventKind.RETURNED
            else -> return false
        }
        val task = currentTask
        val a = task?.let { s.attempts[it.id]?.lastOrNull() }
        val open = a?.takeIf { it.status == AttemptStatus.ACTIVE }?.issued
        event(s.deviceId, s.name, kind, attempt = a?.no ?: 0, questionIndex = open?.position ?: -1, duringQuestion = open != null)
        true
    }

    // ——— Внутреннее ———

    private fun startAttempt(s: Student, task: ClassTask, list: MutableList<Attempt>): Attempt {
        val no = list.size + 1
        val plan = ClassPlanner.plan(task, s.deviceId, no, list.map { it.plan })
        return Attempt(no, plan, now()).also { list.add(it) }
    }

    /** Попытка закрыта без конца: нерешённое — ноль очков, но сама попытка засчитана как сделанная. */
    private fun abandon(s: Student, a: Attempt, task: ClassTask, kind: ClassEventKind, detail: String) {
        a.issued?.let { iss -> a.outcomes.add(Outcome(iss.position, a.plan.slotOrder[iss.position], iss.question, grade(iss.question, emptySet()).zero(), How.ABANDONED)) }
        event(s.deviceId, s.name, kind, attempt = a.no, questionIndex = a.issued?.position ?: -1, duringQuestion = a.issued != null, detail = detail)
        a.issued = null
        a.status = AttemptStatus.ABANDONED
    }

    private fun QuestionResult.zero() = QuestionResult(questionId, 0, max, false, emptySet())

    private fun finish(a: Attempt) { a.status = AttemptStatus.FINISHED; a.issued = null }

    private fun issue(s: Student, a: Attempt, task: ClassTask): Issued {
        val pos = a.cursor
        val q = a.plan.question(task, pos)
        val limit = task.limitSec(q) * 1000L
        val token = newToken()
        val ids = LinkedHashMap<String, String>()
        fun opts(prefix: String, order: List<String>, text: (String) -> String) = order.mapIndexed { i, realId ->
            val sid = "$prefix$i"
            ids[sid] = realId
            PlayOption(sid, text(realId), if (prefix == "o" || prefix == "r") quizMark(i) else "${i + 1}")
        }
        var text = q.text
        var blanks = 0
        var options: List<PlayOption> = emptyList()
        var lefts: List<PlayOption> = emptyList()
        when (q.type) {
            QuizTypes.SINGLE, QuizTypes.MULTIPLE -> options = opts("o", a.plan.shown.getValue(q.id)) { id -> q.options.first { it.id == id }.text }
            QuizTypes.TRUE_FALSE -> options = opts("o", a.plan.shown.getValue(q.id)) { id -> if (id == QuizTypes.CHOICE_TRUE) QuizTexts.trueText(task.lang) else QuizTexts.falseText(task.lang) }
            QuizTypes.ORDER -> options = opts("o", a.plan.shown.getValue(q.id)) { id -> q.options.first { it.id == id }.text }
            QuizTypes.MATCH -> {
                lefts = opts("l", a.plan.shown.getValue(q.id + ":L")) { id -> q.pairs.first { it.id == id }.left }
                options = opts("r", a.plan.shown.getValue(q.id + ":R")) { id -> q.pairs.first { it.id == id }.right }
            }
            QuizTypes.FILL -> { text = QuizText.fillMasked(q.text); blanks = QuizText.fillBlanks(q.text).size }
        }
        val view = QuestionOut.Question(
            token, a.no, pos, task.size, text, q.type, q.type == QuizTypes.MULTIPLE, options, lefts, blanks, limit, limit,
        )
        val iss = Issued(token, pos, q, ids, now(), limit, view)
        a.issued = iss
        a.seenAny = true
        event(s.deviceId, s.name, ClassEventKind.QUESTION_ISSUED, attempt = a.no, questionIndex = pos, duringQuestion = true)
        return iss
    }

    /** Показанные id → настоящие, в виде, который понимает [grade]. Null — ответ не годится. */
    private fun translate(iss: Issued, choices: List<String>): Set<String>? {
        val q = iss.question
        if (choices.size > MAX_CHOICES || choices.any { it.length > MAX_CHOICE_LEN }) return null
        val real: List<String> = when (q.type) {
            QuizTypes.SINGLE, QuizTypes.MULTIPLE, QuizTypes.TRUE_FALSE, QuizTypes.ORDER -> choices.map { iss.ids[it] ?: return null }
            QuizTypes.MATCH -> choices.map { c ->
                val l = iss.ids[c.substringBefore('=')]; val r = iss.ids[c.substringAfter('=', "")]
                if (l == null || r == null) return null
                "$l=$r"
            }
            else -> choices
        }
        // Повтор одного варианта — не «два голоса», а ошибка.
        val set = LinkedHashSet(real)
        if (set.size != real.size) return null
        return set.takeIf { isValidAnswer(q, it) }
    }

    private fun resolve(s: Student, a: Attempt, task: ClassTask, iss: Issued, how: How, chosen: Set<String>, log: Boolean): QuestionResult {
        val r = if (how == How.ANSWERED) grade(iss.question, chosen) else grade(iss.question, emptySet()).zero()
        a.outcomes.add(Outcome(iss.position, a.plan.slotOrder[iss.position], iss.question, r, how))
        a.issued = null
        a.cursor++
        if (log) event(s.deviceId, s.name, ClassEventKind.ANSWERED, attempt = a.no, questionIndex = iss.position, detail = "${r.earned}/${r.max}")
        if (a.cursor >= task.size) finish(a)
        return r
    }

    /** Вопрос просрочен: закрыт как не отвеченный. */
    private fun resolveExpired(s: Student, a: Attempt, task: ClassTask) {
        val iss = a.issued ?: return
        if (a.status == AttemptStatus.ACTIVE && now() > iss.deadline + GRACE_MS) {
            event(s.deviceId, s.name, ClassEventKind.TIMEOUT, attempt = a.no, questionIndex = iss.position)
            resolve(s, a, task, iss, How.TIMEOUT, emptySet(), log = false)
        }
    }

    private fun sweep() {
        val task = currentTask ?: return
        for (s in students.values) s.attempts[task.id]?.lastOrNull()?.let { resolveExpired(s, it, task) }
    }

    private fun done(a: Attempt, task: ClassTask, used: Int): QuestionOut.Done {
        val sc = ClassBoardBuilder.score(a, task)
        return QuestionOut.Done(a.no, sc.earned, sc.max, sc.percent, sc.passed, (task.maxAttempts - used).coerceAtLeast(0))
    }

    private fun auth(deviceId: String, key: String): Student? {
        val s = students[deviceId.trim()] ?: return null
        if (s.kicked) return null
        return s.takeIf { MessageDigest.isEqual(it.key.toByteArray(), key.toByteArray()) }
    }

    private fun event(
        deviceId: String, name: String, kind: ClassEventKind, attempt: Int = 0, questionIndex: Int = -1,
        duringQuestion: Boolean = false, detail: String = "",
    ) {
        log.add(ClassEvent(++seq, now(), deviceId.take(MAX_DEVICE_ID), name, kind, attempt, questionIndex, duringQuestion, detail))
        if (log.size > MAX_LOG) log.subList(0, log.size - MAX_LOG).clear()
    }

    private fun cleanName(raw: String): String? {
        val n = raw.filter { !it.isISOControl() }.trim().replace(Regex("\\s+"), " ").take(MAX_NAME)
        return n.takeIf { it.isNotEmpty() }
    }

    /** Ник: 1–[MAX_NICK] знаков без управляющих; null — не годится. */
    private fun validNick(raw: String): String? {
        val n = raw.trim().replace(Regex("\\s+"), " ")
        if (n.isEmpty() || n.length > MAX_NICK || n.any { it.isISOControl() }) return null
        return n
    }

    /** Свободный ник: дубль чужого получает суффикс « 2», « 3»… в пределах [MAX_NICK]. */
    private fun unique(base: String, except: String): String {
        val taken = students.values.filter { it.deviceId != except && !it.kicked }.map { it.name.lowercase() }.toSet()
        if (base.lowercase() !in taken) return base
        var i = 2
        while (true) {
            val suffix = " $i"
            val c = base.take(MAX_NICK - suffix.length).trimEnd() + suffix
            if (c.lowercase() !in taken) return c
            i++
        }
    }

    private fun newToken(): String = hex(16)
    private fun newKey(): String = hex(16)
    private fun hex(bytes: Int) = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    private fun tokenEquals(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    private fun codeEquals(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        const val MAX_STUDENTS = 60
        const val MAX_NAME = 40
        /** Ник, который задаёт учитель или ученик после входа. */
        const val MAX_NICK = 24
        const val MAX_DEVICE_ID = 64
        const val MAX_LOG = 5000
        private const val MAX_CHOICES = 40
        private const val MAX_CHOICE_LEN = 160
        /** Запас на задержку сети: ответ, отправленный в срок, не должен пропасть. */
        const val GRACE_MS = 1500L
        private const val MAX_BAD_CODES = 10
        private const val BAD_CODE_WINDOW_MS = 60_000L
        private const val LOCK_MS = 60_000L

        /** Шесть цифр: диктуются голосом и вводятся с телефона одним касанием. */
        fun newCode(random: SecureRandom = SecureRandom()): String = "%06d".format(random.nextInt(1_000_000))
    }
}
