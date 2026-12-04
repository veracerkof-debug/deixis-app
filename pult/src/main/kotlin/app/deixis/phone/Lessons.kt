package app.deixis.phone

import app.deixis.core.DeixisJson
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizOption
import app.deixis.core.quiz.QuizPair
import app.deixis.core.quiz.QuizQuestion
import app.deixis.core.quiz.QuizReport
import app.deixis.core.quiz.QuizSettings
import app.deixis.core.quiz.QuizTypes
import app.deixis.core.quiz.QuizValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Свои уроки пульта: файлы `*.deixis-quiz.json` в папке `lessons` данных пульта. Это те же файлы, что читают плеер и
 * живая игра, — урок можно отправить кому угодно или принять от нейросети. Хранилище ничего не знает об интерфейсе.
 */
class LessonStore(private val dir: File) {
    data class Meta(val id: String, val title: String, val questions: Int, val modified: Long)

    private val _list = MutableStateFlow(scan())
    val list: StateFlow<List<Meta>> get() = _list

    private fun fileOf(id: String) = File(dir, "$id${QuizFile.FILE_SUFFIX}")

    private fun scan(): List<Meta> = dir.listFiles { f -> f.isFile && f.name.endsWith(QuizFile.FILE_SUFFIX) }.orEmpty().mapNotNull { f ->
        runCatching {
            val q = DeixisJson.decodeFromString(QuizFile.serializer(), f.readText())
            Meta(f.name.removeSuffix(QuizFile.FILE_SUFFIX), q.title, q.questions.size, f.lastModified())
        }.getOrNull()
    }.sortedByDescending { it.modified }

    fun reload() { _list.value = scan() }

    fun read(id: String): QuizFile? = runCatching { DeixisJson.decodeFromString(QuizFile.serializer(), fileOf(id).readText()) }.getOrNull()

    fun json(id: String): String? = runCatching { fileOf(id).readText() }.getOrNull()

    fun write(id: String, q: QuizFile) {
        dir.mkdirs()
        val tmp = File(dir, "$id.part")
        tmp.writeText(DeixisJson.encodeToString(QuizFile.serializer(), q))
        // Сначала во временный файл, потом на место: оборванная запись не портит урок.
        if (!tmp.renameTo(fileOf(id))) { fileOf(id).writeText(tmp.readText()); tmp.delete() }
        reload()
    }

    fun create(q: QuizFile): String = Store.newId().also { write(it, q) }

    /** Принять файл урока: проверяется как любой другой; без ошибок — попадает в список. */
    fun import(text: String): Pair<String?, QuizReport> {
        val report = QuizValidator.validate(text)
        val q = report.quiz ?: return null to report
        return create(q) to report
    }

    fun duplicate(id: String, suffix: String): String? = read(id)?.let { create(it.copy(title = it.title + suffix)) }

    fun delete(id: String) { runCatching { fileOf(id).delete() }; reload() }
}

/**
 * Урок в работе редактора. Состояние живёт здесь, а не в экране: вопрос открывается отдельной шторкой, и экран урока
 * на это время уходит из композиции. Каждое изменение сохраняется само через полсекунды — кнопки «Сохранить» нет.
 */
@OptIn(FlowPreview::class)
class LessonDraft(val id: String, initial: QuizFile, private val store: LessonStore, scope: CoroutineScope) {
    val file = MutableStateFlow(initial)

    init { scope.launch { file.drop(1).debounce(500).collect { runCatching { store.write(id, it) } } } }

    fun edit(change: (QuizFile) -> QuizFile) = file.update(change)

    fun editQuestion(qid: String, change: (QuizQuestion) -> QuizQuestion) = edit { f -> f.copy(questions = f.questions.map { if (it.id == qid) change(it) else it }) }

    /** Записать сейчас (закрыли редактор). */
    fun flush() { runCatching { store.write(id, file.value) } }

    /** Замечания проверки к текущему состоянию: путь и понятная фраза. */
    fun issues() = runCatching { QuizValidator.validate(DeixisJson.encodeToString(QuizFile.serializer(), file.value)).issues }.getOrDefault(emptyList())
}

/** Новый пустой вопрос нужного типа с разумными заготовками: сразу открывается в редакторе без ошибок проверки. */
fun newQuestion(type: String, file: QuizFile): QuizQuestion {
    val id = generateSequence(file.questions.size + 1) { it + 1 }.map { "q$it" }.first { n -> file.questions.none { it.id == n } }
    return when (type) {
        QuizTypes.TRUE_FALSE -> QuizQuestion(id = id, type = type, text = "", answer = true)
        QuizTypes.MULTIPLE -> QuizQuestion(id = id, type = type, text = "", options = listOf(QuizOption("a", "", true), QuizOption("b", "", true), QuizOption("c", "")))
        QuizTypes.ORDER -> QuizQuestion(id = id, type = type, text = "", options = listOf(QuizOption("a", ""), QuizOption("b", ""), QuizOption("c", "")))
        QuizTypes.MATCH -> QuizQuestion(id = id, type = type, text = "", pairs = listOf(QuizPair("p1", "", ""), QuizPair("p2", "", ""), QuizPair("p3", "", "")))
        QuizTypes.FILL -> QuizQuestion(id = id, type = type, text = "")
        QuizTypes.INPUT -> QuizQuestion(id = id, type = type, text = "", accepted = listOf(""))
        QuizTypes.POLL -> QuizQuestion(id = id, type = type, text = "", points = 0, options = listOf(QuizOption("a", ""), QuizOption("b", ""), QuizOption("c", "")))
        QuizTypes.WORDCLOUD -> QuizQuestion(id = id, type = type, text = "", points = 0, maxWords = 3)
        else -> QuizQuestion(id = id, type = QuizTypes.SINGLE, text = "", options = listOf(QuizOption("a", "", true), QuizOption("b", ""), QuizOption("c", ""), QuizOption("d", "")))
    }
}

/** Пустой урок для кнопки «Новый урок». */
fun blankLesson(title: String): QuizFile = QuizFile(title = title, questions = listOf(
    QuizQuestion("q1", QuizTypes.SINGLE, "", options = listOf(QuizOption("a", "", true), QuizOption("b", ""), QuizOption("c", ""), QuizOption("d", ""))),
), settings = QuizSettings())
