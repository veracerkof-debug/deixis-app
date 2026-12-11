package app.deixis.phone

import app.deixis.core.BookContent
import app.deixis.core.Content
import app.deixis.core.DeixisJson
import app.deixis.core.book.BookAnnotate
import app.deixis.core.book.BookBlock
import app.deixis.core.book.BookChapter
import app.deixis.core.book.BookMark
import app.deixis.core.book.BookOp
import app.deixis.core.book.OpRect
import app.deixis.core.book.BookSection
import app.deixis.core.book.BookFile
import app.deixis.core.book.BookJson
import kotlinx.serialization.json.decodeFromStream
import app.deixis.core.book.BookKinds
import app.deixis.core.book.BookLive
import app.deixis.core.book.DrillState
import app.deixis.core.book.SchemeState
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

    /** Открытая книга — мягкая ссылка: большая книга (учебник) занимает много памяти, и системе должно быть можно её освободить. */
    @Volatile private var cached: java.lang.ref.SoftReference<Pair<String, BookFile>>? = null

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun read(id: String): BookFile? {
        cached?.get()?.takeIf { it.first == id }?.let { return it.second }
        // Потоком из файла: строка на десятки МБ не создаётся.
        return runCatching { fileOf(id).inputStream().buffered().use { BookJson.decodeFromStream(BookFile.serializer(), it) } }.getOrNull()?.also { cached = java.lang.ref.SoftReference(id to it) }
    }

    /**
     * Принять файл книги с проверенного источника (учебник с сайта: выгрузка уже проверена автором) без полной проверки текстом:
     * один проход потоком, без дерева JSON и копий. Файл [src] становится книгой (переносится).
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun importTrusted(src: File): String? {
        val b = runCatching { src.inputStream().buffered().use { BookJson.decodeFromStream(BookFile.serializer(), it) } }.getOrNull() ?: return null
        if (b.id.isBlank() || b.title.isBlank() || b.chapters.isEmpty()) return null
        dir.mkdirs()
        val target = fileOf(b.id)
        if (!src.renameTo(target)) { src.copyTo(target, overwrite = true); src.delete() }
        metaOf(b.id).writeText(listOf(b.title, b.subtitle.replace('\n', ' '), b.chapters.size, b.chapters.sumOf { it.lessons.size }).joinToString("\n"))
        cached = java.lang.ref.SoftReference(b.id to b)
        reload()
        return b.id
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
        cached = java.lang.ref.SoftReference(id to b)
        reload()
        return id to report
    }

    /** Встроенный пример: урок «Прилагательные от существительных» с теорией, таблицами, упражнениями и живым уроком. */
    fun installSample(): String? = BookStore::class.java.getResourceAsStream("/book/sample-nn.deixis-book.json")?.use { it.readBytes().decodeToString() }?.let { import(it).first }

    fun delete(id: String) { runCatching { fileOf(id).delete(); metaOf(id).delete() }; if (cached?.get()?.first == id) cached = null; reload() }
}

/**
 * Урок книги на экране: страницы под экран главного устройства, шаги «дальше / назад», упражнения с ответами. Каждая
 * страница уходит в зал готовыми командами рисования ([BookContent]); сбой связи урок не прерывает — ведёт пульт.
 */
class BookSession(private val show: (Content) -> Unit, private val ratio: () -> Float, private val pointerTo: (Float, Float, Boolean) -> Unit = { _, _, _ -> }) {
    enum class Mode { THEORY, EXERCISES }

    data class State(
        val book: BookFile, val chapter: BookChapter, val lesson: BookLesson,
        val kinds: Set<String>, val mode: Mode, val pages: List<BookPage>, val index: Int, val answers: Boolean, val dark: Boolean, val ratio: Float,
        /** Базовый кегль страниц зала (единицы страницы, высота 1000): масштаб текста на экране зала. */
        val base: Float = BookProfile().base,
        /** Режим чтения: ключ показанного отрывка (блока урока) и его страницы для зала; null — идёт листание страниц. */
        val frag: String? = null, val fragPages: List<BookPage> = emptyList(), val fragIndex: Int = 0,
    ) {
        /** Страницы, которые сейчас видны: «только ответы» скрыты, пока ответы закрыты. */
        val visible: List<Int> get() = pages.indices.filter { answers || !pages[it].answersOnly }
        val page: BookPage? get() = if (frag != null) fragPages.getOrNull(fragIndex) else pages.getOrNull(index)
        val position: Int get() = visible.indexOf(index).coerceAtLeast(0)
    }

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> get() = _state

    private val _live = MutableStateFlow(BookLive())
    /** Состояние схем-таблиц и упражнений у доски открытого урока: кнопки на пульте меняют его, зал видит результат. */
    val live: StateFlow<BookLive> get() = _live

    private suspend fun paginate(book: BookFile, ch: BookChapter, l: BookLesson, kinds: Set<String>, mode: Mode, dark: Boolean, r: Float, base: Float): List<BookPage> = withContext(Dispatchers.Default) {
        val profile = BookProfile(r, base, dark, _live.value)
        if (mode == Mode.EXERCISES) BookPaginator.exercises(book, ch, l.id, profile) else BookPaginator.lesson(book, ch, l, kinds, profile)
    }

    suspend fun open(book: BookFile, chapterId: String, lessonId: String, dark: Boolean, page: Int = 0) {
        val ch = book.chapters.firstOrNull { it.id == chapterId } ?: return
        val l = ch.lessons.firstOrNull { it.id == lessonId } ?: return
        val r = ratio()
        val kinds = setOf(BookKinds.FULL)
        _live.value = BookLive()
        val pages = paginate(book, ch, l, kinds, Mode.THEORY, dark, r, BookProfile().base)
        // Продолжение урока: страницы делятся заново, поэтому номер ограничивается; страница «только ответы» при закрытых ответах не годится.
        val at = page.coerceIn(0, (pages.size - 1).coerceAtLeast(0)).let { i -> if (pages.getOrNull(i)?.answersOnly == true) 0 else i }
        _state.value = State(book, ch, l, kinds, Mode.THEORY, pages, at, false, dark, r)
        publish()
    }

    /** Масштаб текста на экране зала: страницы делятся заново; показанный отрывок остаётся и пересчитывается. */
    suspend fun setBase(base: Float) {
        val s = _state.value ?: return
        val b = base.coerceIn(BASE_MIN, BASE_MAX)
        if (s.base == b) return
        val key = s.frag
        val blocks = fragBlocks
        rebuild { it.copy(base = b) }
        if (key != null && blocks.isNotEmpty()) showFragment(key, blocks, force = true)
    }

    suspend fun setKinds(kinds: Set<String>) = rebuild { it.copy(kinds = kinds.ifEmpty { setOf(BookKinds.FULL) }, mode = Mode.THEORY) }
    suspend fun setMode(mode: Mode) = rebuild { it.copy(mode = mode) }

    /** Экран сменился (другой формат) или переключили тему: страницы делятся заново, место сохраняется по возможности. */
    suspend fun reflow(dark: Boolean) { val s = _state.value ?: return; val r = ratio(); if (r != s.ratio || dark != s.dark) rebuild { it.copy(dark = dark, ratio = r) } }

    private suspend fun rebuild(change: (State) -> State) {
        val s = change(_state.value ?: return)
        val pages = paginate(s.book, s.chapter, s.lesson, s.kinds, s.mode, s.dark, s.ratio, s.base)
        val keep = if (pages.size == _state.value?.pages?.size) s.index.coerceIn(0, pages.lastIndex.coerceAtLeast(0)) else 0
        _state.value = s.copy(pages = pages, index = keep, answers = false, frag = null, fragPages = emptyList(), fragIndex = 0)
        publish()
    }

    /** Страница показанного отрывка: большой отрывок листается кнопками. */
    fun fragStep(delta: Int) {
        val s = _state.value ?: return
        if (s.frag == null || s.fragPages.size < 2) return
        val i = (s.fragIndex + delta).coerceIn(0, s.fragPages.lastIndex)
        if (i == s.fragIndex) return
        _state.value = s.copy(fragIndex = i); _pointer.value = null; publish()
    }

    /** Белая страница вместо бумаги (светлая тема): под страницей рисуется сплошной белый лист. */
    var white = false
        private set

    /** Тема страниц зала: бумага, чистый белый или тёмная. Показанный отрывок остаётся. */
    suspend fun setTheme(dark: Boolean, white: Boolean) {
        this.white = white
        val s = _state.value ?: return
        if (dark != s.dark) {
            val key = s.frag; val blocks = fragBlocks
            reflow(dark)
            if (key != null && blocks.isNotEmpty()) showFragment(key, blocks, force = true)
        } else publish()
    }

    fun go(delta: Int) {
        val s = _state.value ?: return
        if (s.frag != null) { fragStep(delta); return }   // отрывок учебника-сайта: стрелки листают его страницы
        val v = s.visible
        val next = (s.position + delta).coerceIn(0, (v.size - 1).coerceAtLeast(0))
        _state.value = s.copy(index = v.getOrElse(next) { s.index }, frag = null, fragPages = emptyList(), fragIndex = 0)
        publish()
    }

    fun jump(pageIndex: Int) { val s = _state.value ?: return; if (pageIndex in s.pages.indices) { _state.value = s.copy(index = pageIndex, frag = null, fragPages = emptyList(), fragIndex = 0); publish() } }

    fun toggleAnswers() {
        val s = _state.value ?: return
        val on = !s.answers
        // Ответы закрыли, а мы стоим на странице «только ответы» — вернуться к ближайшей видимой.
        val idx = if (!on && s.pages.getOrNull(s.index)?.answersOnly == true) (s.index downTo 0).firstOrNull { !s.pages[it].answersOnly } ?: 0 else s.index
        _state.value = s.copy(answers = on, index = idx)
        publish()
    }

    // ——— Чтение: отрывок на экран одним касанием, маркер и указка ———

    private val _marks = MutableStateFlow<Map<String, List<BookMark>>>(emptyMap())
    /** Выделенные отрывки по ключу блока урока. */
    val marks: StateFlow<Map<String, List<BookMark>>> get() = _marks
    private val _pointer = MutableStateFlow<Pair<Float, Float>?>(null)
    val pointer: StateFlow<Pair<Float, Float>?> get() = _pointer
    private var lastPointerPublish = 0L

    /**
     * Показать отрывок (блок урока) в зале. Повторное касание того же отрывка листает его страницы, если он не поместился
     * на одну (длинная таблица).
     */
    /** Отрывки открытого урока по ключу: чтобы выделение само выводило свой отрывок в зал. */
    @Volatile var fragmentIndex: Map<String, List<BookBlock>> = emptyMap()
    suspend fun showKey(key: String) { fragmentIndex[key]?.let { showFragment(key, it) } }

    /** Блоки показанного отрывка: заголовок идёт вместе с текстом под ним. */
    private var fragBlocks: List<BookBlock> = emptyList()

    suspend fun showFragment(key: String, blocks: List<BookBlock>, force: Boolean = false) {
        val s = _state.value ?: return
        if (!force && s.frag == key && s.fragPages.size > 1) { _state.value = s.copy(fragIndex = (s.fragIndex + 1) % s.fragPages.size); publish(); return }
        val one = BookLesson(s.lesson.id, s.lesson.title, "", listOf(BookSection(BookKinds.FULL, "", blocks)))
        val pages = withContext(Dispatchers.Default) { BookPaginator.lesson(s.book, s.chapter, one, setOf(BookKinds.FULL), BookProfile(s.ratio, s.base, s.dark, _live.value)) }
            .drop(1).ifEmpty { return }   // первая страница — титульная, нужна только сам отрывок
        fragBlocks = blocks
        _state.value = (_state.value ?: return).copy(frag = key, fragPages = pages, fragIndex = 0)
        _pointer.value = null
        publish()
    }

    /**
     * Схема-таблица: кнопка на пульте меняет её состояние, зал сразу получает таблицу в новом виде. Если в зале сейчас другой отрывок,
     * показывается отрывок схемы ([key]).
     */
    suspend fun updateScheme(id: String, key: String, change: (SchemeState) -> SchemeState) {
        _live.value = _live.value.let { it.copy(schemes = it.schemes + (id to change(it.scheme(id)))) }
        relive(key)
    }

    /** Упражнение у доски: выбор варианта, следующий шаг, следующий пример. */
    suspend fun updateDrill(id: String, key: String, change: (DrillState) -> DrillState) {
        _live.value = _live.value.let { it.copy(drills = it.drills + (id to change(it.drill(id)))) }
        relive(key)
    }

    private suspend fun relive(key: String) {
        val blocks = fragmentIndex[key] ?: fragBlocks
        if (blocks.isNotEmpty()) showFragment(key, blocks, force = true)
    }

    /** Вернуться к листанию страниц (после отрывка). */
    fun leaveFragment() { _state.value = _state.value?.copy(frag = null, fragPages = emptyList(), fragIndex = 0); publish() }

    fun addMark(key: String, text: String, role: String) {
        if (text.isBlank()) return
        _marks.value = _marks.value + (key to ((_marks.value[key].orEmpty().filter { it.text != text }) + BookMark(text, role)))
        if (_state.value?.frag == key) publish()
    }

    fun removeMark(key: String, text: String) {
        _marks.value = _marks.value + (key to _marks.value[key].orEmpty().filter { it.text != text })
        if (_state.value?.frag == key) publish()
    }

    fun clearMarks() { _marks.value = emptyMap(); publish() }

    /**
     * Указка: точка на странице в зале (доли страницы 0…1); null — убрать. Страница заново не отправляется: уходит только точка
     * (лёгкая команда), не чаще ~30 раз в секунду; конец — всегда. С той же частотой обновляется и состояние [pointer] —
     * от него пульт пересобирает страницу с указкой, и без этой паузы каждое движение пальца перерисовывало бы её целиком.
     */
    fun setPointer(p: Pair<Float, Float>?) {
        val now = System.currentTimeMillis()
        if (p == null) { _pointer.value = null; lastPointerPublish = now; pointerTo(0f, 0f, false); return }
        if (now - lastPointerPublish < POINTER_EVERY_MS) return
        lastPointerPublish = now
        _pointer.value = p
        pointerTo(p.first, p.second, true)
    }

    fun close() { _state.value = null; _pointer.value = null }

    /** Заново отправить текущую страницу (переподключился экран). */
    fun publish() { current()?.let(show) }

    /** Страница, которая сейчас в зале (без указки): ею же догоняется экран, вернувшийся после обрыва связи. */
    fun current(): Content? {
        val s = _state.value ?: return null
        val p = s.page ?: return null
        return BookContent(decorated(s, p, withPointer = false), s.ratio, s.dark, p.title)
    }

    /** Страница с пометками ведущего: маркер и указка. Отрывки подсвечиваются на странице, где идёт показ отрывка. */
    fun decorated(s: State, p: BookPage, withPointer: Boolean = true): List<BookOp> {
        val base = if (s.answers && p.answerOps.isNotEmpty()) p.answerOps else p.ops
        val marks = (if (s.frag != null) _marks.value[s.frag].orEmpty() else _marks.value.values.flatten())
        val ops = BookAnnotate.decorate(base, marks, if (withPointer) _pointer.value else null, s.ratio)
        return if (white && !s.dark) listOf<BookOp>(OpRect(0f, 0f, 1000f * s.ratio, 1000f, "white")) + ops else ops
    }

    companion object {
        /** Указка обновляется не чаще раза в это время (~30 раз в секунду). */
        const val POINTER_EVERY_MS = 33L
        const val BASE_MIN = 24f
        const val BASE_MAX = 72f

        /** Набор вопросов книги как файл урока-викторины: открывается живой игрой и самостоятельным прохождением. */
        fun quizFile(book: BookFile, q: BookQuiz): QuizFile =
            QuizFile(title = q.title, language = book.language, settings = QuizSettings(defaultTimeLimitSec = 30, shuffleOptions = true), questions = q.questions)

        fun quizJson(book: BookFile, q: BookQuiz): String = DeixisJson.encodeToString(QuizFile.serializer(), quizFile(book, q))
    }
}
