package app.deixis.phone

import app.deixis.core.BookContent
import app.deixis.core.Content
import app.deixis.core.DeixisJson
import app.deixis.core.book.BookChapter
import app.deixis.core.book.BookFile
import app.deixis.core.book.BookJson
import app.deixis.core.book.BookKinds
import app.deixis.core.book.BookLesson
import app.deixis.core.book.BookPage
import app.deixis.core.book.BookPaginator
import app.deixis.core.book.BookProfile
import app.deixis.core.book.BookQuiz
import app.deixis.core.book.BookReport
import app.deixis.core.book.BookValidator
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Книги пульта: файлы `*.deixis-book.json` в папке `books`, рядом — маленький `*.meta` с названием и числом глав (список
 * показывается мгновенно, большую книгу целиком не читаем). Открытая книга держится в памяти одна.
 */
class BookStore(private val dir: File) {
    data class Meta(val id: String, val title: String, val subtitle: String, val chapters: Int, val lessons: Int, val modified: Long)

    private val _list = MutableStateFlow(scan())
    val list: StateFlow<List<Meta>> get() = _list

    private fun fileOf(id: String) = File(dir, "$id${BookFile.FILE_SUFFIX}")
    private fun metaOf(id: String) = File(dir, "$id.meta")

    private fun scan(): List<Meta> = dir.listFiles { f -> f.name.endsWith(".meta") }.orEmpty().mapNotNull { m ->
        runCatching {
            val id = m.name.removeSuffix(".meta")
            val p = m.readText().split('\n')
            Meta(id, p[0], p.getOrElse(1) { "" }, p.getOrElse(2) { "0" }.toInt(), p.getOrElse(3) { "0" }.toInt(), fileOf(id).lastModified()).takeIf { fileOf(id).isFile }
        }.getOrNull()
    }.sortedByDescending { it.modified }

    fun reload() { _list.value = scan() }

    @Volatile private var cached: Pair<String, BookFile>? = null

    fun read(id: String): BookFile? {
        cached?.takeIf { it.first == id }?.let { return it.second }
        return runCatching { BookJson.decodeFromString(BookFile.serializer(), fileOf(id).readText()) }.getOrNull()?.also { cached = id to it }
    }

    /** Принять файл книги: проверка как у любого файла; без ошибок — книга в списке (одноимённая заменяется). */
    fun import(text: String): Pair<String?, BookReport> {
        val report = BookValidator.validate(text)
        val b = report.book ?: return null to report
        val id = b.id
        dir.mkdirs()
        val tmp = File(dir, "$id.part")
        tmp.writeText(text)
        if (!tmp.renameTo(fileOf(id))) { fileOf(id).writeText(text); tmp.delete() }
        metaOf(id).writeText(listOf(b.title, b.subtitle.replace('\n', ' '), b.chapters.size, b.chapters.sumOf { it.lessons.size }).joinToString("\n"))
        cached = id to b
        reload()
        return id to report
    }

    /** Встроенный пример: урок «Прилагательные от существительных» с теорией, таблицами, упражнениями и живым уроком. */
    fun installSample(): String? = BookStore::class.java.getResourceAsStream("/book/sample-nn.deixis-book.json")?.use { it.readBytes().decodeToString() }?.let { import(it).first }

    fun delete(id: String) { runCatching { fileOf(id).delete(); metaOf(id).delete() }; if (cached?.first == id) cached = null; reload() }
}

/**
 * Урок книги на экране: страницы под экран главного устройства, шаги «дальше / назад», упражнения с ответами. Каждая
 * страница уходит в зал готовыми командами рисования ([BookContent]); сбой связи урок не прерывает — ведёт пульт.
 */
class BookSession(private val show: (Content) -> Unit, private val ratio: () -> Float) {
    enum class Mode { THEORY, EXERCISES }

    data class State(
        val book: BookFile, val chapter: BookChapter, val lesson: BookLesson,
        val kinds: Set<String>, val mode: Mode, val pages: List<BookPage>, val index: Int, val answers: Boolean, val dark: Boolean, val ratio: Float,
    ) {
        /** Страницы, которые сейчас видны: «только ответы» скрыты, пока ответы закрыты. */
        val visible: List<Int> get() = pages.indices.filter { answers || !pages[it].answersOnly }
        val page: BookPage? get() = pages.getOrNull(index)
        val position: Int get() = visible.indexOf(index).coerceAtLeast(0)
    }

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> get() = _state

    private suspend fun paginate(book: BookFile, ch: BookChapter, l: BookLesson, kinds: Set<String>, mode: Mode, dark: Boolean, r: Float): List<BookPage> = withContext(Dispatchers.Default) {
        val profile = BookProfile(r, dark = dark)
        if (mode == Mode.EXERCISES) BookPaginator.exercises(book, ch, l.id, profile) else BookPaginator.lesson(book, ch, l, kinds, profile)
    }

    suspend fun open(book: BookFile, chapterId: String, lessonId: String, dark: Boolean) {
        val ch = book.chapters.firstOrNull { it.id == chapterId } ?: return
        val l = ch.lessons.firstOrNull { it.id == lessonId } ?: return
        val r = ratio()
        val kinds = setOf(BookKinds.FULL)
        _state.value = State(book, ch, l, kinds, Mode.THEORY, paginate(book, ch, l, kinds, Mode.THEORY, dark, r), 0, false, dark, r)
        publish()
    }

    suspend fun setKinds(kinds: Set<String>) = rebuild { it.copy(kinds = kinds.ifEmpty { setOf(BookKinds.FULL) }, mode = Mode.THEORY) }
    suspend fun setMode(mode: Mode) = rebuild { it.copy(mode = mode) }

    /** Экран сменился (другой формат) или переключили тему: страницы делятся заново, место сохраняется по возможности. */
    suspend fun reflow(dark: Boolean) { val s = _state.value ?: return; val r = ratio(); if (r != s.ratio || dark != s.dark) rebuild { it.copy(dark = dark, ratio = r) } }

    private suspend fun rebuild(change: (State) -> State) {
        val s = change(_state.value ?: return)
        val pages = paginate(s.book, s.chapter, s.lesson, s.kinds, s.mode, s.dark, s.ratio)
        val keep = if (pages.size == _state.value?.pages?.size) s.index.coerceIn(0, pages.lastIndex.coerceAtLeast(0)) else 0
        _state.value = s.copy(pages = pages, index = keep, answers = false)
        publish()
    }

    fun go(delta: Int) {
        val s = _state.value ?: return
        val v = s.visible
        val next = (s.position + delta).coerceIn(0, (v.size - 1).coerceAtLeast(0))
        _state.value = s.copy(index = v.getOrElse(next) { s.index })
        publish()
    }

    fun jump(pageIndex: Int) { val s = _state.value ?: return; if (pageIndex in s.pages.indices) { _state.value = s.copy(index = pageIndex); publish() } }

    fun toggleAnswers() {
        val s = _state.value ?: return
        val on = !s.answers
        // Ответы закрыли, а мы стоим на странице «только ответы» — вернуться к ближайшей видимой.
        val idx = if (!on && s.pages.getOrNull(s.index)?.answersOnly == true) (s.index downTo 0).firstOrNull { !s.pages[it].answersOnly } ?: 0 else s.index
        _state.value = s.copy(answers = on, index = idx)
        publish()
    }

    fun close() { _state.value = null }

    /** Заново отправить текущую страницу (переподключился экран). */
    fun publish() {
        val s = _state.value ?: return
        val p = s.page ?: return
        show(BookContent(if (s.answers && p.answerOps.isNotEmpty()) p.answerOps else p.ops, s.ratio, s.dark, p.title))
    }

    companion object {
        /** Набор вопросов книги как файл урока-викторины: открывается живой игрой и самостоятельным прохождением. */
        fun quizFile(book: BookFile, q: BookQuiz): QuizFile =
            QuizFile(title = q.title, language = book.language, settings = QuizSettings(defaultTimeLimitSec = 30, shuffleOptions = true), questions = q.questions)

        fun quizJson(book: BookFile, q: BookQuiz): String = DeixisJson.encodeToString(QuizFile.serializer(), quizFile(book, q))
    }
}
