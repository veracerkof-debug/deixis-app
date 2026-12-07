package app.deixis.core.book

import app.deixis.core.quiz.QuizAsset
import app.deixis.core.quiz.QuizQuestion
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Книга (`*.deixis-book.json`): учебник, справочник или курс, который ведут с экрана. Файл хранит **смысл**, а не слайды:
 * заголовки, абзацы, правила, таблицы, шаги, упражнения. На слайды его делит сама программа под экран, к которому
 * подключена (формат экрана, расстояние, размер шрифта) — поэтому один файл годится и для проектора, и для телевизора,
 * и для телефона. Описание — docs/book/FORMAT.md, замысел — docs/dev/BOOK.md.
 *
 * Версия растёт только при несовместимой смене; новые необязательные поля версию не меняют (старая программа их
 * пропускает, проверка пишет предупреждение).
 */
@Serializable
data class BookFile(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val id: String,
    val title: String,
    val subtitle: String = "",
    /** Язык содержимого (ru, uz, en). К языку интерфейса не привязан. */
    val language: String = "ru",
    /** Кто написал и по каким источникам; показывается в «О книге», в зал не выходит. */
    val credits: String = "",
    val license: String = "",
    /** Разделы: порядок глав. Нет разделов — главы идут подряд, как в [chapters]. */
    val parts: List<BookPart> = emptyList(),
    val chapters: List<BookChapter>,
    /** Термины для ссылок `{term|id|слово}`: карточка с определением. */
    val glossary: Map<String, BookTerm> = emptyMap(),
    /** Картинки внутри файла (как в викторинах): id → данные. */
    val assets: Map<String, QuizAsset> = emptyMap(),
) {
    companion object {
        const val FORMAT = "deixis-book"
        const val VERSION = 1
        const val FILE_SUFFIX = ".deixis-book.json"
    }
}

@Serializable
data class BookPart(val id: String, val title: String, val chapters: List<String>)

@Serializable
data class BookTerm(val title: String, val text: String, val example: String = "", val category: String = "")

/** Глава: уроки с теорией, упражнения «в тетрадь» и тренажёры (наборы вопросов для живой игры и проверки). */
@Serializable
data class BookChapter(
    val id: String,
    val title: String,
    val subtitle: String = "",
    /** Надпись над названием: «Орфография», «Морфология». */
    val kicker: String = "",
    /** Источники главы. */
    val source: String = "",
    val lessons: List<BookLesson>,
    val exercises: List<BookExercise> = emptyList(),
    val quizzes: List<BookQuiz> = emptyList(),
)

@Serializable
data class BookLesson(
    val id: String,
    val title: String,
    /** Суть урока одной фразой: идёт на титульный слайд и в оглавление. */
    val summary: String = "",
    val sections: List<BookSection>,
)

/**
 * Часть урока. [kind]: `full` — полная теория, `lite` — коротко («Проще»), `deep` — «Тонкости», `easy` — на пальцах,
 * `fix` — «Если не получается». Какие части вести, выбирает преподаватель; по умолчанию — `full`.
 */
@Serializable
data class BookSection(val kind: String = BookKinds.FULL, val title: String = "", val blocks: List<BookBlock>)

object BookKinds {
    const val FULL = "full"
    const val LITE = "lite"
    const val DEEP = "deep"
    const val EASY = "easy"
    const val FIX = "fix"
    val all = setOf(FULL, LITE, DEEP, EASY, FIX)
}

/** Набор вопросов к главе или уроку: открывается как урок-викторина (живая игра, самостоятельное прохождение). */
@Serializable
data class BookQuiz(val id: String, val title: String, val lesson: String? = null, val questions: List<QuizQuestion>)

/**
 * Упражнение «в тетрадь». Задание [task], образец [sample], потом либо [items] (пронумерованные короткие задания),
 * либо [text] (связный текст: диктант, сочинение, текст для разбора). Ответы — [answers] по пунктам или [key] текстом;
 * они не показываются, пока ведущий не откроет. Пропуск в тексте задания — `..`.
 */
@Serializable
data class BookExercise(
    val id: String,
    /** Урок, к которому относится; null — к главе целиком. */
    val lesson: String? = null,
    /** Постоянный номер упражнения: учитель называет его вслух. 0 — без номера. */
    val number: Int = 0,
    /** Сложность 1–5. */
    val stars: Int = 1,
    val task: String,
    val sample: String = "",
    val items: List<String> = emptyList(),
    val text: String = "",
    val answers: List<String> = emptyList(),
    val key: String = "",
)

// ——— Блоки ———

/**
 * Блок содержимого. Все тексты — со знаками разметки внутри строки ([BookInline]): `**жирный**`, `//курсив//`,
 * `{ex|пример}`, `{m|н}`, `{term|id|слово}`.
 */
@Serializable
sealed interface BookBlock

/** Заголовок: 1 — урока, 2 — раздела, 3 — подраздела. Заголовок не остаётся один в конце слайда. */
@Serializable @SerialName("heading")
data class BHeading(val level: Int = 2, val text: String) : BookBlock

@Serializable @SerialName("paragraph")
data class BParagraph(val text: String) : BookBlock

@Serializable @SerialName("list")
data class BList(val items: List<String>, val ordered: Boolean = false) : BookBlock

/**
 * Врезка. [kind]: `key` — «Главное», `norm` — норма, `tip` — совет, `rule` — правило, `warning` — осторожно,
 * `exception` — исключения, `note` — заметка. Вложенное — абзацы, списки, примеры, таблицы (врезка во врезке нельзя).
 * Врезка не разрывается между слайдами, пока помещается на один.
 */
@Serializable @SerialName("callout")
data class BCallout(val kind: String = "note", val title: String = "", val blocks: List<BookBlock>) : BookBlock

/** Примеры столбиком: слова и словосочетания, которые нужно видеть крупно. */
@Serializable @SerialName("examples")
data class BExamples(val items: List<String>, val title: String = "") : BookBlock

/**
 * Таблица. [head] — строка заголовков, [rows] — строки; ячейка — строка или объект `{ "text", "colspan", "rowspan" }`.
 * Слайды делятся по строкам с повтором заголовка; широкая таблица на узком экране переходит в [mode] = `cards`
 * (каждая строка — карточка). [keepTogether] — не делить, а уменьшить шрифт (до предела читаемости).
 */
@Serializable @SerialName("table")
data class BTable(
    val head: List<String> = emptyList(),
    val rows: List<List<BookCell>>,
    val caption: String = "",
    val mode: String = "table",
    val keepTogether: Boolean = false,
) : BookBlock

/** Алгоритм по шагам. При [reveal] ведущий открывает шаги по одному (на слайде видны уже открытые, текущий выделен). */
@Serializable @SerialName("steps")
data class BSteps(val items: List<BStep>, val reveal: Boolean = true, val title: String = "") : BookBlock

@Serializable
data class BStep(val text: String, val title: String = "")

/** Две–три колонки рядом (сравнение, «было — стало»); на узком экране идут друг под другом. */
@Serializable @SerialName("columns")
data class BColumns(val cols: List<BColumn>) : BookBlock

@Serializable
data class BColumn(val blocks: List<BookBlock>, val title: String = "")

/** Упражнение главы по номеру `exercises[].id`: на слайдах — задание, пункты и (по команде) ответы. */
@Serializable @SerialName("exercise")
data class BExerciseRef(val ref: String) : BookBlock

/** Набор вопросов главы по `quizzes[].id`: запускается как урок-викторина. */
@Serializable @SerialName("quiz")
data class BQuizRef(val ref: String) : BookBlock

@Serializable @SerialName("image")
data class BImage(val asset: String, val caption: String = "") : BookBlock

/**
 * Интерактивная схема исходного учебника, которой в зале нет. [fallback] — то, что показать вместо неё
 * (статичная таблица или текст); пусто — блок пропускается.
 */
@Serializable @SerialName("interactive")
data class BInteractive(val name: String, val fallback: List<BookBlock> = emptyList()) : BookBlock

/**
 * Схема-таблица, которой управляют с телефона учителя: зал видит только таблицу в текущем состоянии, кнопки — на пульте, за слайдом.
 * [variants] — варианты содержимого (глагол, слово), [layers] — переключатели подсветки частей слова `{m|…}`/`{m2|…}`/`{m3|…}`,
 * [reveal] — `all` (вся таблица) или `rows` (строки открываются по одной). [fallback] — то же обычными блоками (печать, старые программы).
 */
@Serializable @SerialName("scheme")
data class BScheme(
    val id: String,
    val title: String = "",
    val variants: List<SchemeVariant>,
    val layers: List<SchemeLayer> = emptyList(),
    val reveal: String = "all",
    val note: String = "",
    val fallback: List<BookBlock> = emptyList(),
) : BookBlock

@Serializable
data class SchemeVariant(val id: String, val label: String, val head: List<String> = emptyList(), val rows: List<List<BookCell>>)

/** Слой: [kind] `highlight` подсвечивает части слов уровня [level] (1 — `{m|…}`, 2 — `{m2|…}`, 3 — `{m3|…}`). */
@Serializable
data class SchemeLayer(val id: String, val label: String, val kind: String = "highlight", val level: Int = 1, val default: Boolean = false)

/**
 * Упражнение у доски по шагам: пример, вопрос, варианты; учитель нажимает вариант на телефоне, в зале верный становится зелёным,
 * неверный — красным, затем открывается следующий шаг.
 */
@Serializable @SerialName("drill")
data class BDrill(val id: String, val title: String = "", val items: List<DrillItem>, val fallback: List<BookBlock> = emptyList()) : BookBlock

@Serializable
data class DrillItem(val w: String, val why: String = "", val steps: List<DrillStep>)

@Serializable
data class DrillStep(val q: String, val options: List<String>, val answer: String, val keepOrder: Boolean = false)

/** Подсказка разбивки: с этого места начинается новый слайд. */
@Serializable @SerialName("break")
data object BBreak : BookBlock

/** Ячейка таблицы: строка в JSON или объект с объединением ячеек. */
@Serializable(with = BookCellSerializer::class)
data class BookCell(val text: String, val colspan: Int = 1, val rowspan: Int = 1)

object BookCellSerializer : KSerializer<BookCell> {
    override val descriptor: kotlinx.serialization.descriptors.SerialDescriptor = kotlinx.serialization.json.JsonElement.serializer().descriptor

    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): BookCell {
        val el = (decoder as kotlinx.serialization.json.JsonDecoder).decodeJsonElement()
        return when (el) {
            is JsonPrimitive -> BookCell(el.content)
            is JsonObject -> BookCell(
                (el["text"] as? JsonPrimitive)?.content.orEmpty(),
                (el["colspan"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1,
                (el["rowspan"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1,
            )
            else -> throw kotlinx.serialization.SerializationException("Ячейка таблицы — строка или объект")
        }
    }

    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: BookCell) {
        val out = encoder as kotlinx.serialization.json.JsonEncoder
        // Обычная ячейка пишется строкой — файл остаётся читаемым и коротким.
        out.encodeJsonElement(
            if (value.colspan == 1 && value.rowspan == 1) JsonPrimitive(value.text)
            else kotlinx.serialization.json.buildJsonObject { put("text", JsonPrimitive(value.text)); put("colspan", JsonPrimitive(value.colspan)); put("rowspan", JsonPrimitive(value.rowspan)) },
        )
    }
}
