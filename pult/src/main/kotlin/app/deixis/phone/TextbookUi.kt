package app.deixis.phone

import androidx.compose.foundation.background
import app.deixis.core.Mode
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import app.deixis.core.DeixisJson
import app.deixis.core.SenderClient
import app.deixis.core.book.BHeading
import app.deixis.core.book.BList
import app.deixis.core.book.BParagraph
import app.deixis.core.book.BookBlock
import app.deixis.core.book.BookFile
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Номер книги учебника «Интерактивный русский» в файле и на устройстве: её открывает сайт внутри пульта. */
const val TEXTBOOK_ID = "interactive-russian"

/** Оформление слайдов в духе учебника (результаты класса и т. п.): светлая бумага, тёмный текст, без тени. */
internal val TEXTBOOK_PAPER = app.deixis.core.TextStyle(background = 0xFFF6F2E8, color = 0xFF1F1C17, shadow = false, outline = false)

/** Адрес страницы сайта `ch-zvuki/theory/zv1` → (глава `zvuki`, урок `zv1`). */
internal fun textbookRoute(route: String): Pair<String, String>? {
    val p = route.trim('#', '/').split('/')
    if (p.size < 3 || !p[0].startsWith("ch-")) return null
    return p[0].removePrefix("ch-") to p[2]
}

/** Строки от страницы (`h|…`, `p|…`, `li|…`) → блоки книги; соседние пункты складываются в один список. */
internal fun textbookBlocks(lines: List<String>): List<BookBlock> {
    val out = ArrayList<BookBlock>()
    val items = ArrayList<String>()
    fun flush() { if (items.isNotEmpty()) { out += BList(items.toList()); items.clear() } }
    for (l in lines) {
        val i = l.indexOf('|')
        if (i <= 0) continue
        val text = l.substring(i + 1).trim()
        if (text.isEmpty()) continue
        when (l.substring(0, i)) {
            "li" -> items += text
            "h" -> { flush(); out += BHeading(3, text) }
            else -> { flush(); out += BParagraph(text) }
        }
    }
    flush()
    return out
}

/** Мост между страницей учебника и пультом: отрывок — слайдом в зал, тест — настройка и QR на экран. */
class TextbookWebBridge(private val c: Controller, private val ui: Ui, private val scope: CoroutineScope) : TextbookBridge {
    /**
     * Книга, глава и урок страницы. Если выгрузка книги главы ещё не знает (новые главы сайта), берётся первый урок:
     * отрывок — просто текст, ему нужен лишь заголовок урока; [exact] говорит, нашлись ли именно эти глава и урок.
     */
    private suspend fun session(route: String): Session? {
        val (ch, les) = textbookRoute(route) ?: return null
        val book = withContext(Dispatchers.IO) { c.books.read(TEXTBOOK_ID) } ?: return null
        val chapter = book.chapters.firstOrNull { it.id == ch }
        val lesson = chapter?.lessons?.firstOrNull { it.id == les }
        if (chapter != null && lesson != null) return Session(book, chapter.id, lesson.id, true)
        val first = book.chapters.firstOrNull { it.lessons.isNotEmpty() } ?: return null
        return Session(book, first.id, first.lessons.first().id, false)
    }

    private class Session(val book: BookFile, val chapterId: String, val lessonId: String, val exact: Boolean)

    override fun show(route: String, blocks: List<String>) {
        scope.launch {
            val ss = session(route) ?: return@launch
            val (book, ch, les) = Triple(ss.book, ss.chapterId, ss.lessonId)
            val parsed = textbookBlocks(blocks).ifEmpty { return@launch }
            val dark = c.settings.value.bookDark
            if (c.book.state.value?.let { it.book.id == book.id && it.lesson.id == les } != true) c.book.open(book, ch, les, dark, 0)
            val key = "web:" + blocks.hashCode()
            shownKey = key
            c.book.showFragment(key, parsed, force = true)
        }
    }

    /** Отрывок, который сейчас в зале: на него ложится маркер. */
    private var shownKey: String? = null

    override fun mark(text: String) {
        scope.launch {
            val key = shownKey?.takeIf { c.book.state.value?.frag == it }
            if (key == null) { ui.toast(L.textbookMarkNone); return@launch }
            val t = text.replace(Regex("\\s+"), " ").trim()
            if (c.book.marks.value[key].orEmpty().any { it.text == t }) c.book.removeMark(key, t) else c.book.addMark(key, t, "hlY")
        }
    }

    override fun test(route: String, quizJson: String) {
        scope.launch {
            val file = withContext(Dispatchers.Default) { runCatching { DeixisJson.decodeFromString(QuizFile.serializer(), quizJson) }.getOrNull() }
            if (file == null || file.questions.isEmpty()) { ui.toast(L.textbookNoTest); return@launch }
            ui.sheet(L.textbookTestTitle) { TestSetup(c, ui, file) }
        }
    }
}

/** Настройка теста перед показом: сколько вопросов, таймер на вопрос; «QR на экран зала» открывает игру на экране. */
@Composable
private fun TestSetup(c: Controller, ui: Ui, file: QuizFile) {
    val scope = rememberCoroutineScope()
    val total = file.questions.size
    val counts = remember(total) { listOf(5, 10, 15).filter { it < total } + total }
    var countIx by remember { mutableStateOf(counts.indexOfFirst { it >= 10 }.let { if (it < 0) counts.lastIndex else it }) }
    val timers = listOf(0, 15, 30, 60)
    var timerIx by remember { mutableStateOf(2) }
    var error by remember { mutableStateOf<String?>(null) }
    Note(file.title)
    GHead(L.textbookQuestions)
    Seg(counts.mapIndexed { i, n -> if (i == counts.lastIndex && n == total) L.textbookAll(n) else n.toString() }, countIx, Modifier.fillMaxWidth()) { countIx = it }
    GHead(L.textbookTimer)
    Seg(timers.map { if (it == 0) L.textbookNoTimer else L.secondsShort(it) }, timerIx, Modifier.fillMaxWidth()) { timerIx = it }
    Btn(L.textbookQr, Modifier.padding(top = T.gap), icon = "people", kind = BtnKind.TINT, enabled = c.canHostQuiz()) {
        error = null
        scope.launch {
            val picked = file.copy(
                settings = file.settings.copy(defaultTimeLimitSec = timers[timerIx].takeIf { it > 0 }, hallStyle = "paper"),
                questions = file.questions.shuffled().take(counts[countIx]),
            )
            val json = DeixisJson.encodeToString(QuizFile.serializer(), picked)
            when (val r = c.quizHost.open(picked, json)) {
                is SenderClient.QuizOpenResult.Ok -> { ui.closeAll(); ui.sheet(L.quizTitle) { QuizSheet(c, ui) } }
                is SenderClient.QuizOpenResult.Invalid -> error = L.quizIssue(r.issues.firstOrNull()?.code ?: "", r.issues.firstOrNull()?.path ?: "")
                else -> error = L.quizLiveFailed
            }
        }
    }
    Btn(L.textbookClass, Modifier.padding(top = T.gapS), icon = "phone") {
        val picked = file.copy(
            settings = file.settings.copy(defaultTimeLimitSec = timers[timerIx].takeIf { it > 0 }, hallStyle = "paper"),
            questions = file.questions.shuffled().take(counts[countIx]),
        )
        val id = c.lessons.create(picked)
        ui.closeAll(); ui.sheet(L.classTitle, big = true) { ClassTeacherScreen(c, id) }
    }
    Note(L.textbookClassNote)
    if (!c.canHostQuiz()) Note(L.quizNoScreen)
    error?.let { Note(it) }
}

private const val TB_ZOOM_MIN = 70
private const val TB_ZOOM_MAX = 220
private const val TB_ZOOM_STEP = 10

@Composable
private fun Box2(modifier: Modifier, content: @Composable () -> Unit) = androidx.compose.foundation.layout.Box(modifier) { content() }

/** Учебник как сайт: сверху тонкая полоса Deixis (назад, связь с залом), ниже страница. */
@Composable
fun TextbookWebScreen(c: Controller, ui: Ui) {
    val host = LocalHost.current
    val web = host.textbookWeb
    if (web == null) { ui.web = false; return }
    val dark = c.settings.collectAsState().value.bookDark
    val paper = remember(dark) { paletteOf(if (dark) "dark" else "paper") }
    val scope = rememberCoroutineScope()
    val bridge = remember { TextbookWebBridge(c, ui, scope) }
    val noLink by c.linkLost.collectAsState()
    // При входе зал не должен показывать прежний слайд книги: заставка учебника, дальше — только выбранное.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        c.book.close()
        val splash = c.importBundledImage("textbook-splash.png", "image/png")
        if (splash != null) { c.logoOverride = splash; c.showLogo() }
        else c.showSlides(L.textbookSplashTitle, listOf(L.textbookSplashTitle + "\n\n" + L.textbookSplashSub), null)
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { c.logoOverride = null } }
    val settings = c.settings.collectAsState().value
    // Тема страниц зала: бумага, чистый белый или тёмная (одна настройка на всю книгу).
    androidx.compose.runtime.LaunchedEffect(settings.bookDark, settings.bookWhite) { c.book.setTheme(settings.bookDark, settings.bookWhite) }
    val bookState by c.book.state.collectAsState()
    val hallMode by c.mode.collectAsState()
    var reading by remember { mutableStateOf(false) }   // чтение: учебник на весь экран, без полосы и кнопок показа
    var more by remember { mutableStateOf(false) }
    androidx.compose.runtime.CompositionLocalProvider(P provides paper) {
      androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(paper.bg).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            if (!reading) Row(Modifier.fillMaxWidth().background(paper.ink).padding(horizontal = T.gutter, vertical = T.gapS), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gap)) {
                Txt("‹ " + L.back, T.fLabel, paper.bg, FontWeight.SemiBold, Modifier.press(label = L.back) { ui.web = false })
                Txt(if (noLink) L.bookNoLink else L.textbookHallOk, T.fLabel, if (noLink) Color.White else paper.bg, modifier = Modifier.weight(1f), lines = 1)
            }
            web(bridge, Modifier.weight(1f).fillMaxWidth(), settings.bookZoom.coerceIn(TB_ZOOM_MIN, TB_ZOOM_MAX)) { z -> c.setSettings { it.copy(bookZoom = z.coerceIn(TB_ZOOM_MIN, TB_ZOOM_MAX)) } }
            if (!reading) {
                // Управление залом внизу, под большим пальцем: страницы отрывка, чёрный экран, логотип; остальное — под «⋯».
                Row(Modifier.fillMaxWidth().padding(horizontal = T.gutter, vertical = T.gapS), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                    val bs = bookState
                    val pages = bs?.fragPages?.size ?: 0
                    Pill("‹", label = L.textbookPrevPage) { c.book.fragStep(-1) }
                    Txt(if (pages > 1) "${(bs?.fragIndex ?: 0) + 1}/$pages" else "", T.fLabel, paper.ink, FontWeight.SemiBold)
                    Pill("›", label = L.textbookNextPage) { c.book.fragStep(1) }
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    Pill(L.black, tint = hallMode == Mode.BLACK) { c.mode(Mode.BLACK) }
                    Pill(L.logo, tint = hallMode == Mode.LOGO) { c.mode(Mode.LOGO) }
                    IconBtn("more", L.textbookMore) { more = !more }
                }
                if (more) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = T.gutter, vertical = T.gapS), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                    Pill("A−", label = L.textbookSmaller) { c.setSettings { it.copy(bookZoom = (it.bookZoom - TB_ZOOM_STEP).coerceIn(TB_ZOOM_MIN, TB_ZOOM_MAX)) } }
                    Txt("${settings.bookZoom}%", T.fLabel, paper.ink, FontWeight.SemiBold, Modifier.press(label = L.textbookZoomReset) { c.setSettings { it.copy(bookZoom = 100) } })
                    Pill("A+", label = L.textbookLarger) { c.setSettings { it.copy(bookZoom = (it.bookZoom + TB_ZOOM_STEP).coerceIn(TB_ZOOM_MIN, TB_ZOOM_MAX)) } }
                    val themeNow = if (settings.bookDark) 2 else if (settings.bookWhite) 1 else 0
                    Seg(listOf(L.textbookThemePaper, L.textbookThemeWhite, L.textbookThemeDark), themeNow) { i -> c.setSettings { it.copy(bookDark = i == 2, bookWhite = i == 1) } }
                    Pill(L.textbookRead, tint = false) { reading = true; more = false }
                }
            }
        }
        if (reading) Box2(Modifier.align(Alignment.BottomStart).padding(start = T.gap, bottom = T.rowMin * 2)) { Pill("✕ " + L.textbookReadExit, tint = true) { reading = false } }
      }
    }
}
