package app.deixis.core.classroom

import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizQuestion
import app.deixis.core.quiz.QuizTypes
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Задание, которое учитель раздаёт классу. Состоит из «слотов»: слот — это место в задании, у которого есть один или
 * несколько равноценных вопросов (пул). Ученику на слот выпадает один вопрос из пула; при повторном входе — другой.
 *
 * Из файла викторины задание собирается так: вопросы с id вида `q1#a`, `q1#b` — один слот `q1` (пул из двух);
 * вопрос без `#` — слот из одного вопроса. Типы без верного ответа (опрос, облако слов) в класс не берутся.
 */
class ClassTask(
    val id: String,
    val title: String,
    /** Слоты: у каждого хотя бы один вопрос. */
    val slots: List<List<QuizQuestion>>,
    val lang: String = "ru",
    /** Время на вопрос, если у вопроса своего нет, секунд. Бессрочного вопроса в классе нет: у токена всегда есть срок. */
    val defaultLimitSec: Int = DEFAULT_LIMIT_SEC,
    /** Сколько попыток у ученика на задание (первая и повторные входы). */
    val maxAttempts: Int = 3,
    /**
     * Античит, два независимых переключателя учителя (по умолчанию оба включены): свой порядок вопросов у каждого ученика
     * и свой порядок вариантов ответа. Срок, одноразовый токен и журнал от них не зависят и работают всегда.
     */
    val shuffleQuestions: Boolean = true,
    val shuffleOptions: Boolean = true,
    /** Показывать ученику верный ответ и пояснение сразу после его ответа. */
    val showResult: Boolean = true,
    val passPercent: Int = 0,
) {
    init {
        require(slots.isNotEmpty() && slots.all { it.isNotEmpty() }) { "в задании нет вопросов" }
        require(maxAttempts >= 1) { "попыток меньше одной" }
    }

    val size: Int get() = slots.size

    fun limitSec(q: QuizQuestion): Int = (q.timeLimitSec ?: defaultLimitSec).coerceIn(MIN_LIMIT_SEC, MAX_LIMIT_SEC)

    companion object {
        const val DEFAULT_LIMIT_SEC = 60
        const val MIN_LIMIT_SEC = 5
        const val MAX_LIMIT_SEC = 3600

        /** Типы, которые класс умеет выдавать и проверять. */
        val SUPPORTED = setOf(
            QuizTypes.SINGLE, QuizTypes.MULTIPLE, QuizTypes.TRUE_FALSE, QuizTypes.ORDER, QuizTypes.MATCH, QuizTypes.FILL, QuizTypes.INPUT,
        )

        /** Слоты из вопросов файла по правилу `id#вариант`. Null — в файле нечего раздавать. */
        fun fromQuiz(
            id: String, quiz: QuizFile, maxAttempts: Int = 3, showResult: Boolean = true,
            shuffleQuestions: Boolean = true, shuffleOptions: Boolean = true,
        ): ClassTask? {
            val slots = LinkedHashMap<String, MutableList<QuizQuestion>>()
            for (q in quiz.questions) if (q.type in SUPPORTED) slots.getOrPut(q.id.substringBefore('#')) { ArrayList() }.add(q)
            if (slots.isEmpty()) return null
            return ClassTask(
                id = id, title = quiz.title, slots = slots.values.map { it.toList() }, lang = quiz.language,
                defaultLimitSec = quiz.settings.defaultTimeLimitSec ?: DEFAULT_LIMIT_SEC, maxAttempts = maxAttempts,
                shuffleQuestions = shuffleQuestions, shuffleOptions = shuffleOptions,
                showResult = showResult && quiz.settings.showExplanations, passPercent = quiz.settings.passPercent,
            )
        }
    }
}

/**
 * Как выглядит одна попытка одного ученика: порядок слотов, вопрос из пула в каждом слоте, порядок вариантов.
 * Считается чисто из зерна (ID устройства + номер попытки + номер перебора), поэтому воспроизводим и проверяем без хранения.
 */
internal class AttemptPlan(
    /** Индексы слотов в том порядке, в каком их увидит ученик. */
    val slotOrder: List<Int>,
    /** Номер вопроса в пуле для каждого слота. */
    val variant: List<Int>,
    /** Показанный порядок настоящих id: ключ — id вопроса (для match: `id:L` и `id:R`). */
    val shown: Map<String, List<String>>,
) {
    fun question(task: ClassTask, position: Int): QuizQuestion = task.slots[slotOrder[position]][variant[slotOrder[position]]]

    /** Отпечаток раскладки: две попытки считаются разными, если отпечатки различаются. */
    val signature: String by lazy { "$slotOrder|$variant|" + shown.toSortedMap().entries.joinToString(";") { "${it.key}=${it.value}" } }
}

internal object ClassPlanner {
    /** 64 бита из SHA-256: одинаковые на любом устройстве и в любой версии JVM (в отличие от hashCode). */
    fun seed(vararg parts: Any): Long {
        val d = MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0000").toByteArray(Charsets.UTF_8))
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (d[i].toLong() and 0xff)
        return v
    }

    /**
     * Раскладка попытки [attemptNo] (с единицы). Вопрос из пула — сдвиг на номер попытки от стартовой точки ученика,
     * поэтому при пуле больше одного вопрос в соседних попытках гарантированно разный. Если пул один — различаются
     * порядок слотов и порядок вариантов: раскладки, уже бывшие у ученика ([avoid]), по возможности не повторяются.
     */
    fun plan(task: ClassTask, deviceId: String, attemptNo: Int, avoid: List<AttemptPlan>): AttemptPlan {
        val last = avoid.lastOrNull()?.signature
        val used = avoid.map { it.signature }.toSet()
        var fallback: AttemptPlan? = null
        for (k in 0 until TRIES) {
            val p = build(task, deviceId, attemptNo, k)
            if (p.signature !in used) return p
            if (fallback == null && p.signature != last) fallback = p
        }
        return fallback ?: build(task, deviceId, attemptNo, 0)
    }

    private fun build(task: ClassTask, deviceId: String, attemptNo: Int, k: Int): AttemptPlan {
        val rnd = Random(seed(task.id, deviceId, attemptNo, k))
        val variant = task.slots.mapIndexed { i, pool ->
            if (pool.size == 1) 0 else (Random(seed(task.id, deviceId, "slot", i)).nextInt(pool.size) + attemptNo - 1) % pool.size
        }
        val order = task.slots.indices.toList().let { if (task.shuffleQuestions) it.shuffled(rnd) else it }
        val shown = LinkedHashMap<String, List<String>>()
        for (si in task.slots.indices) {
            val q = task.slots[si][variant[si]]
            fun mix(ids: List<String>, mustDiffer: Boolean): List<String> {
                // Перемешивание выключено: у всех учеников один порядок. «Порядок» и правая часть «соответствия» всё равно
                // не показываются в файловом (верном) порядке — их сдвигает одинаково для всех.
                if (!task.shuffleOptions) return if (mustDiffer && ids.size > 1) ids.drop(1) + ids.first() else ids
                var r = ids.shuffled(rnd)
                if (mustDiffer && ids.size > 1 && r == ids) r = ids.drop(1) + ids.first()
                return r
            }
            when (q.type) {
                QuizTypes.SINGLE, QuizTypes.MULTIPLE -> shown[q.id] = mix(q.options.map { it.id }, false)
                QuizTypes.TRUE_FALSE -> shown[q.id] = mix(listOf(QuizTypes.CHOICE_TRUE, QuizTypes.CHOICE_FALSE), false)
                // Порядок в файле — верный: ученику он не показывается никогда.
                QuizTypes.ORDER -> shown[q.id] = mix(q.options.map { it.id }, true)
                QuizTypes.MATCH -> {
                    shown[q.id + ":L"] = mix(q.pairs.map { it.id }, false)
                    shown[q.id + ":R"] = mix(q.pairs.map { it.id }, true)
                }
            }
        }
        return AttemptPlan(order, variant, shown)
    }

    private const val TRIES = 64
}
