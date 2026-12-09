package app.deixis.core.quiz

import kotlinx.serialization.Serializable

/**
 * Файл викторины (`*.deixis-quiz.json`): вопросы, ответы, оформление. Это данные, а не код: файл от человека
 * и от нейросети читается одинаково и никогда не выполняется. Описание формата — docs/quiz/FORMAT.md.
 *
 * Версионирование: [version] растёт только при несовместимых изменениях. Новые необязательные поля версию
 * не меняют: старый Deixis их пропускает ([app.deixis.core.DeixisJson] с `ignoreUnknownKeys`).
 */
@Serializable
data class QuizFile(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val title: String,
    /** Язык содержимого (ru, uz, en): к языку интерфейса не привязан. */
    val language: String = "ru",
    val description: String = "",
    val settings: QuizSettings = QuizSettings(),
    /** Картинки внутри файла: id → данные. Вопросы ссылаются на них по id. */
    val assets: Map<String, QuizAsset> = emptyMap(),
    val questions: List<QuizQuestion>,
) {
    companion object {
        const val FORMAT = "deixis-quiz"
        const val VERSION = 1
        const val FILE_SUFFIX = ".deixis-quiz.json"
    }
}

@Serializable
data class QuizSettings(
    /** Сколько процентов очков нужно для «сдано»; 0 — зачёта нет. */
    val passPercent: Int = 0,
    val shuffleQuestions: Boolean = false,
    val shuffleOptions: Boolean = false,
    /** Показывать пояснение после ответа. */
    val showExplanations: Boolean = true,
    /** Время на вопрос по умолчанию, секунд; null — без ограничения. У вопроса своё значение главнее. */
    val defaultTimeLimitSec: Int? = null,
    /** Оформление слайдов игры в зале: null — обычное (тёмное), "paper" — бумага учебника (светлый фон, тёмный текст). */
    val hallStyle: String? = null,
)

/** Картинка: тип и данные base64 (без префикса `data:`). */
@Serializable
data class QuizAsset(val mime: String, val data: String)

@Serializable
data class QuizQuestion(
    val id: String,
    /** Тип вопроса: [QuizTypes]. Неизвестный тип читается, но проверку не проходит. */
    val type: String,
    val text: String,
    /** id картинки из [QuizFile.assets]. */
    val image: String? = null,
    val points: Int = 1,
    /** Время на ответ, секунд; null — взять из настроек файла. */
    val timeLimitSec: Int? = null,
    /** Пояснение после ответа. */
    val explanation: String = "",
    /** Варианты для single и multiple. */
    val options: List<QuizOption> = emptyList(),
    /** Верный ответ для truefalse. */
    val answer: Boolean? = null,
    /** Для multiple, order, match, fill: [SCORING_ALL] — очки только за полностью верный ответ, [SCORING_PARTIAL] — по доле верного. */
    val scoring: String = SCORING_ALL,
    /** Пары для match: левое и правое. */
    val pairs: List<QuizPair> = emptyList(),
    /** Принимаемые ответы для input (регистр, пробелы по краям и «ё» не важны). */
    val accepted: List<String> = emptyList(),
    /** Для wordcloud: сколько слов может отправить один игрок. */
    val maxWords: Int = 3,
) {
    companion object {
        const val SCORING_ALL = "all"
        const val SCORING_PARTIAL = "partial"
    }
}

/** Пара для вопроса «сопоставление»: [left] нужно соединить с [right]. */
@Serializable
data class QuizPair(val id: String, val left: String, val right: String)

@Serializable
data class QuizOption(
    val id: String,
    val text: String,
    val correct: Boolean = false,
    val image: String? = null,
)

object QuizTypes {
    const val SINGLE = "single"
    const val MULTIPLE = "multiple"
    const val TRUE_FALSE = "truefalse"

    /** Порядок: варианты в файле стоят в верном порядке, игроку показываются перемешанными. */
    const val ORDER = "order"
    /** Сопоставление: пары «левое — правое». */
    const val MATCH = "match"
    /** Пропуски: слова в тексте вопроса в двойных фигурных скобках `{{Волга|волга}}` (через «|» — допустимые написания). */
    const val FILL = "fill"
    /** Ввод ответа: текст сверяется со списком принимаемых. */
    const val INPUT = "input"
    /** Опрос: без верного ответа, показывается распределение. */
    const val POLL = "poll"
    /** Облако слов: игроки присылают слова, зал показывает самые частые. */
    const val WORDCLOUD = "wordcloud"

    /** Типы, которые понимает эта версия. */
    val supported = setOf(SINGLE, MULTIPLE, TRUE_FALSE, ORDER, MATCH, FILL, INPUT, POLL, WORDCLOUD)

    /** Названы заранее, чтобы файл с ними не читался как опечатка; поддержка — позже. Сейчас таких нет. */
    val reserved: Set<String> = emptySet()

    /** Типы, где ответ — выбор из готовых вариантов (можно пройти самому с пульта). */
    fun isChoice(type: String) = type == SINGLE || type == MULTIPLE || type == TRUE_FALSE
    /** Типы с очками; опрос и облако слов очков не дают. */
    fun isScored(type: String) = type != POLL && type != WORDCLOUD

    /** Идентификаторы выбора для вопроса «верно/неверно». */
    const val CHOICE_TRUE = "true"
    const val CHOICE_FALSE = "false"
}

/** Разбор текста вопроса и сравнение ответов, общие для проверки, игры и показа. */
object QuizText {
    private val BLANK = Regex("""\{\{(.+?)\}\}""")

    /** Сравнивается без регистра, «ё» как «е», лишние пробелы схлопнуты. */
    fun normalize(s: String): String = s.trim().lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ")

    /** Пропуски в тексте: для каждого — допустимые написания. */
    fun fillBlanks(text: String): List<List<String>> = BLANK.findAll(text).map { m -> m.groupValues[1].split('|').map { it.trim() }.filter { it.isNotEmpty() } }.toList()

    /** Текст для показа: каждый пропуск заменён чертой. */
    fun fillMasked(text: String, blank: String = "_____"): String = BLANK.replace(text, blank)

    /** Текст с вписанными верными словами (первые написания). */
    fun fillFilled(text: String): String = BLANK.replace(text) { it.groupValues[1].substringBefore('|').trim() }

    /** Один и тот же «случайный» порядок для зала и телефонов: по id вопроса, без хранения. */
    fun <T> stableShuffle(items: List<T>, seedKey: String): List<T> = items.shuffled(kotlin.random.Random(seedKey.hashCode().toLong()))
}
