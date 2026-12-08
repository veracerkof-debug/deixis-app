package app.deixis.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import kotlin.math.abs
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import app.deixis.core.book.BCallout
import app.deixis.core.book.BColumns
import app.deixis.core.book.BExamples
import app.deixis.core.book.BExerciseRef
import app.deixis.core.book.BHeading
import app.deixis.core.book.BImage
import app.deixis.core.book.BInteractive
import app.deixis.core.book.BList
import app.deixis.core.book.BParagraph
import app.deixis.core.book.BQuizRef
import app.deixis.core.book.BSteps
import app.deixis.core.book.BTable
import app.deixis.core.book.BookBlock
import app.deixis.core.book.BookInline
import app.deixis.core.book.BookKinds
import app.deixis.core.book.BookMark
import app.deixis.core.book.BookTab
import app.deixis.core.book.BookTabs
import app.deixis.core.book.RunKind
import kotlinx.coroutines.launch

private enum class Tool { SHOW, MARK, POINT }

private const val BASE_STEP = 5f

/**
 * Чтение урока на телефоне: сплошной текст, как в учебнике. Каждый отрывок (блок) слева помечен полоской — это то, что
 * уйдёт на экран зала одним касанием; показанный подсвечен. Сверху — уменьшенный экран зала: на нём видно то же, что
 * в зале, и по нему водят указкой. Маркер выделяет слова цветом (долгое касание и протянуть), снять — коснуться выделенного.
 */
@Composable
fun BookReaderScreen(c: Controller, ui: Ui) {
    // Учебник читается на «бумаге» с бронзовым акцентом, как на сайте учебника; тёмная страница — тёмная тема.
    val dark = c.settings.collectAsState().value.bookDark
    androidx.compose.runtime.CompositionLocalProvider(P provides remember(dark) { paletteOf(if (dark) "dark" else "paper") }) { BookReaderBody(c, ui) }
}

@Composable
private fun BookReaderBody(c: Controller, ui: Ui) {
    val st by c.book.state.collectAsState()
    val marks by c.book.marks.collectAsState()
    val s = st
    if (s == null) { ui.reader = false; return }
    val p = P.current
    val scope = rememberCoroutineScope()
    var tool by remember { mutableStateOf(Tool.SHOW) }
    var role by remember { mutableStateOf("hlY") }
    // Отрывок — блок текста; заголовок идёт вместе с блоком под ним (и на телефоне, и на экране зала), а не отдельной полоской.
    // Отрывки раскладываются по вкладкам урока, как в учебнике на сайте: теория, тренажёр, упражнения, тесты; пустые вкладки скрыты.
    val fragments = remember(s.lesson, s.chapter, s.kinds) { BookTabs.fragments(s.lesson, s.chapter, s.kinds) }
    val tabs = remember(fragments) { BookTabs.present(fragments) }
    var tabNow by remember(s.lesson.id) { mutableStateOf(BookTab.THEORY) }
    val tab = if (tabNow in tabs) tabNow else tabs.first()
    val inTab = remember(fragments, tab) { fragments.filter { it.tab == tab } }
    // Смена вкладки показывает в зале первый отрывок новой вкладки: страницы зала идут за вкладкой.
    fun pickTab(t: BookTab) {
        if (t == tab || t !in tabs) return
        tabNow = t
        fragments.firstOrNull { it.tab == t }?.let { f -> scope.launch { c.book.showFragment(f.key, f.blocks) } }
    }
    c.book.fragmentIndex = remember(fragments) { fragments.associate { it.key to it.blocks } }
    // Читалка лежит поверх всего приложения: поля под строку состояния и системную панель берёт сама.
    Box(Modifier.fillMaxSize().background(p.bg).safeDrawingPadding()) {
    Column(Modifier.fillMaxSize()) {
        // Шапка, как в учебнике: «‹ Оглавление» слева, «закончить» справа; под ней «УРОК N  Название».
        Row(Modifier.fillMaxWidth().padding(horizontal = T.gutter, vertical = T.gapS), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(T.pill).press(label = L.bookToc) { ui.reader = false; ui.sheet(BookText.plain(s.book.title)) { BookSheet(c, ui, s.book.id) } }, verticalAlignment = Alignment.CenterVertically) {
                Txt("‹ " + L.bookToc, T.fSheet, p.tintText, FontWeight.SemiBold, lines = 1)
            }
            Pill(L.bookEnd, "close") { c.book.close(); ui.reader = false }
        }
        val lessonNo = s.chapter.lessons.indexOfFirst { it.id == s.lesson.id } + 1
        Row(Modifier.fillMaxWidth().padding(horizontal = T.gutter), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
            if (lessonNo > 0) Txt(L.bookLessonKicker + " " + lessonNo, T.fTag, p.tintText, FontWeight.Bold, lines = 1)
            Txt(BookText.plain(s.lesson.title), T.fSheet, weight = FontWeight.Bold, lines = 2, modifier = Modifier.weight(1f))
        }
        // Связь с экраном потеряна: об этом говорим прямо в читалке, зал остаётся на последней странице.
        val noLink by c.linkLost.collectAsState()
        if (noLink) Txt(L.bookNoLink, T.fLabel, Color.White, FontWeight.SemiBold,
            Modifier.fillMaxWidth().padding(horizontal = T.gutter).clip(RoundedCornerShape(T.rBtn)).background(p.red).padding(horizontal = T.gap, vertical = T.gapS)
                .semantics { liveRegion = LiveRegionMode.Assertive })
        // Экран зала в уменьшении: то же, что видит зал; указка — касанием и движением по нему.
        ReaderPreview(c, s, tool == Tool.POINT)
        Row(Modifier.fillMaxWidth().padding(horizontal = T.gutter, vertical = T.gapS), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
            Seg(listOf(L.bookToolShow, L.bookToolMark, L.bookToolPoint), tool.ordinal, Modifier.weight(1f)) { tool = Tool.entries[it]; if (tool != Tool.POINT) c.book.setPointer(null) }
            // Страницы, части урока, упражнения с ответами, тёмная страница и тренажёр для класса — в одном окне.
            // Масштаб текста на экране зала.
            Pill("A−") { scope.launch { c.book.setBase(s.base - BASE_STEP) } }
            Pill("A+") { scope.launch { c.book.setBase(s.base + BASE_STEP) } }
            Pill(L.bookMore) { ui.push(L.bookMore) { LessonPlayer(c, ui) } }
        }
        if (tool == Tool.MARK) Row(Modifier.fillMaxWidth().padding(horizontal = T.gutter), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gap)) {
            BookMark.ROLES.forEach { r ->
                Box(Modifier.size(T.markDot).clip(RoundedCornerShape(T.rPill)).background(markColor(r, false)).then(if (r == role) Modifier.background(markColor(r, true)) else Modifier).press(label = L.bookMarkColor) { role = r })
            }
            Spacer(Modifier.weight(1f))
            Pill(L.bookMarksClear) { c.book.clearMarks() }
        }
        if (tool == Tool.SHOW) Note(L.bookTapHint, Modifier.padding(horizontal = T.gutter))
        if (tool == Tool.POINT) Note(L.bookPointHint, Modifier.padding(horizontal = T.gutter))
        LazyColumn(Modifier.weight(1f).fillMaxWidth().tabSwipes(onLeft = { pickTab(BookTabs.neighbour(tabs, tab, 1)) }, onRight = { pickTab(BookTabs.neighbour(tabs, tab, -1)) }), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = T.gutter, vertical = T.gap), verticalArrangement = Arrangement.spacedBy(T.gap)) {
            itemsIndexed(inTab, key = { _, f -> f.key }) { _, (key, blocks, kind) ->
                val current = s.frag == key
                val m = marks[key].orEmpty()
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(T.rCard)).background(if (current) p.tint.copy(alpha = T.devFill) else Color.Transparent)
                        .pointerInput(key, tool) { detectTapGestures { scope.launch { c.book.showFragment(key, blocks) } } },
                ) {
                    Box(Modifier.width(T.readerBar).fillMaxSize().background(if (current) p.tint else p.sep))
                    Column(Modifier.weight(1f).padding(start = T.gap, top = T.gapS, bottom = T.gapS, end = T.gapS)) {
                        if (kind != BookKinds.FULL) Txt(app.deixis.core.book.BookTexts.kind(s.book.language, kind), T.fTag, p.tintText, FontWeight.SemiBold)
                        blocks.forEach { block -> BlockView(c, s, block, key, m, tool == Tool.MARK, role, 0) }
                    }
                }
            }
        }
    }
    // Кнопка-компас, как в учебнике: «Куда перейти?» — уроки главы, вкладки урока, другие главы.
    Box(Modifier.align(Alignment.BottomEnd).padding(T.gutter).size(T.readerFab).clip(RoundedCornerShape(T.rPill)).background(p.tint)
        .press(label = L.bookGoto) { ui.push(L.bookGoto) { BookGoto(c, ui, s, tabs, tab) { pickTab(it) } } }, contentAlignment = Alignment.Center) {
        Icon("compass", p.onTint)
    }
    }
}


/** «Куда перейти?»: уроки этой главы, вкладки урока (2×2) и другие главы. Бумажная палитра, как у учебника. */
@Composable
private fun BookGoto(c: Controller, ui: Ui, s: BookSession.State, tabs: List<BookTab>, tab: BookTab, pick: (BookTab) -> Unit) {
    val scope = rememberCoroutineScope()
    val dark = c.settings.collectAsState().value.bookDark
    val paper = remember(dark) { paletteOf(if (dark) "dark" else "paper") }
    fun go(chapterId: String, lessonId: String) {
        ui.closeAll()
        scope.launch { c.book.open(s.book, chapterId, lessonId, dark, 0) }
    }
    androidx.compose.runtime.CompositionLocalProvider(P provides paper) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(T.rCard)).background(paper.bg).padding(vertical = T.gap)) {
            Txt(BookText.plain(s.chapter.kicker).uppercase(), T.fTag, paper.tintText, FontWeight.SemiBold, Modifier.padding(horizontal = T.gutter))
            GHead(BookText.plain(s.chapter.title))
            Group(Modifier.padding(horizontal = T.gutter)) {
                s.chapter.lessons.forEachIndexed { i, l ->
                    if (i > 0) Sep(T.gutter)
                    Cell((i + 1).toString() + ". " + BookText.plain(l.title), null, kind = if (l.id == s.lesson.id) "pres" else null, chevron = null, onClick = { go(s.chapter.id, l.id) })
                }
            }
            GHead(L.bookWhatOpen)
            val all = listOf(
                Triple(BookTab.THEORY, L.bookTabTheory, L.bookSubTheory), Triple(BookTab.TRAINER, L.bookTabTrainer, L.bookSubTrainer),
                Triple(BookTab.EXERCISES, L.bookTabExercises, L.bookSubExercises), Triple(BookTab.TESTS, L.bookTabTests, L.bookSubTests),
            )
            all.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = T.gutter).padding(bottom = T.gapS), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                    row.forEach { (t, name, sub) ->
                        val on = t in tabs
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(T.rCard)).background(if (t == tab) paper.tint.copy(alpha = T.devFill) else paper.fill)
                                .then(if (on) Modifier.press(label = name) { pick(t); ui.closeAll() } else Modifier).padding(T.gap),
                        ) {
                            Txt(name, T.fBody, if (on) paper.ink else paper.l2, FontWeight.Bold, lines = 1)
                            Txt(sub, T.fLabel, paper.l2, lines = 1)
                        }
                    }
                }
            }
            GHead(L.bookOtherChapter)
            Group(Modifier.padding(horizontal = T.gutter)) {
                s.book.chapters.filter { it.id != s.chapter.id && it.lessons.isNotEmpty() }.forEachIndexed { i, ch ->
                    if (i > 0) Sep(T.gutter)
                    Cell(BookText.plain(ch.title), null, kind = null, chevron = null, onClick = { go(ch.id, ch.lessons.first().id) })
                }
            }
        }
    }
}

private fun tabLabel(t: BookTab): String = when (t) {
    BookTab.THEORY -> L.bookTabTheory
    BookTab.TRAINER -> L.bookTabTrainer
    BookTab.EXERCISES -> L.bookTabExercises
    BookTab.TESTS -> L.bookTabTests
}

/**
 * Смахивание влево / вправо по тексту урока — соседняя вкладка (DESIGN.md → «Карта жестов»). Не срабатывает, если горизонтальное движение
 * уже забрал ребёнок (прокрутка широкой таблицы), и если палец шёл больше вверх-вниз, чем вбок (прокрутка текста).
 */
private fun Modifier.tabSwipes(onLeft: () -> Unit, onRight: () -> Unit): Modifier = composed {
    val left by rememberUpdatedState(onLeft)
    val right by rememberUpdatedState(onRight)
    val far = with(LocalDensity.current) { T.tabSwipe.toPx() }
    pointerInput(far) {
        awaitEachGesture {
            val start = awaitFirstDown(requireUnconsumed = false).position
            var end = start
            var taken = false
            while (true) {
                // Конечный проход: видно, что уже забрали дети (прокрутка списка и таблицы).
                val e = awaitPointerEvent(PointerEventPass.Final)
                val ch = e.changes.firstOrNull() ?: break
                end = ch.position
                if (ch.isConsumed && ch.position != ch.previousPosition) taken = true
                if (!ch.pressed) break
            }
            val dx = end.x - start.x
            val dy = end.y - start.y
            if (!taken && abs(dx) > far && abs(dx) > abs(dy) * 2) { if (dx < 0) left() else right() }
        }
    }
}

private fun markColor(role: String, strong: Boolean): Color = when (role) {
    "hlG" -> Color(0xFF66D17A); "hlB" -> Color(0xFF6FB6FF); "hlR" -> Color(0xFFFF7A6B); else -> Color(0xFFFFD84D)
}.let { if (strong) it.copy(alpha = 1f) else it.copy(alpha = 0.6f) }

/** Блок на телефоне; вложенные блоки (врезка, колонки) — тем же путём. */
@Composable
private fun BlockView(c: Controller, s: BookSession.State, b: BookBlock, key: String, marks: List<BookMark>, marking: Boolean, role: String, depth: Int) {
    val p = P.current
    when (b) {
        is BHeading -> MarkableText(b.text, key, marks, marking, role, c, if (b.level <= 1) T.fTitle else if (b.level == 2) T.fSheet else T.fBody, FontWeight.Bold)
        is BParagraph -> MarkableText(b.text, key, marks, marking, role, c, T.fBody, FontWeight.Normal)
        is BList -> Column(verticalArrangement = Arrangement.spacedBy(T.gapXs)) {
            b.items.forEachIndexed { i, t -> Row { Txt(if (b.ordered) "${i + 1}." else "•", T.fBody, p.l2, modifier = Modifier.width(T.readerBullet)); Box(Modifier.weight(1f)) { MarkableText(t, key, marks, marking, role, c, T.fBody, FontWeight.Normal) } } }
        }
        is BCallout -> Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(T.rCard)).background(p.fill).padding(T.gapS), verticalArrangement = Arrangement.spacedBy(T.gapXs)) {
            val title = b.title
            if (title.isNotBlank()) Txt(BookText.plain(title), T.fLabel, p.tintText, FontWeight.Bold)
            b.blocks.forEach { BlockView(c, s, it, key, marks, marking, role, depth + 1) }
        }
        is BExamples -> Column(verticalArrangement = Arrangement.spacedBy(T.gapXs)) {
            if (b.title.isNotBlank()) Txt(BookText.plain(b.title), T.fLabel, p.l2, FontWeight.SemiBold)
            b.items.forEach { MarkableText(it, key, marks, marking, role, c, T.fSheet, FontWeight.SemiBold, tint = true) }
        }
        is BTable -> Column(Modifier.hScroll(), verticalArrangement = Arrangement.spacedBy(T.gapXs)) {
            if (b.caption.isNotBlank()) Txt(BookText.plain(b.caption), T.fLabel, p.l2)
            if (b.head.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(T.gapS)) { b.head.forEach { Txt(BookText.plain(it), T.fSub, p.tintText, FontWeight.Bold, modifier = Modifier.width(T.readerCell)) } }
            b.rows.forEach { r -> Row(horizontalArrangement = Arrangement.spacedBy(T.gapS)) { r.forEach { Txt(BookText.plain(it.text), T.fSub, modifier = Modifier.width(T.readerCell * it.colspan)) } } }
        }
        is BSteps -> Column(verticalArrangement = Arrangement.spacedBy(T.gapXs)) {
            if (b.title.isNotBlank()) Txt(BookText.plain(b.title), T.fLabel, p.l2, FontWeight.SemiBold)
            b.items.forEachIndexed { i, st -> Row { Txt("${i + 1}.", T.fBody, p.tintText, FontWeight.Bold, modifier = Modifier.width(T.readerBullet)); Column(Modifier.weight(1f)) { if (st.title.isNotBlank()) Txt(BookText.plain(st.title), T.fBody, weight = FontWeight.SemiBold); MarkableText(st.text, key, marks, marking, role, c, T.fBody, FontWeight.Normal) } } }
        }
        is BColumns -> Column(verticalArrangement = Arrangement.spacedBy(T.gap)) { b.cols.forEach { col -> Column { if (col.title.isNotBlank()) Txt(BookText.plain(col.title), T.fLabel, p.tintText, FontWeight.Bold); col.blocks.forEach { BlockView(c, s, it, key, marks, marking, role, depth + 1) } } } }
        is BExerciseRef -> s.chapter.exercises.firstOrNull { it.id == b.ref }?.let { ex ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(T.rCard)).background(p.fill).padding(T.gapS)) {
                Txt(L.bookExerciseN(ex.number), T.fLabel, p.tintText, FontWeight.Bold)
                MarkableText(ex.task, key, marks, marking, role, c, T.fBody, FontWeight.Normal)
            }
        }
        is BQuizRef -> s.chapter.quizzes.firstOrNull { it.id == b.ref }?.let { q -> Txt(q.title + " · " + L.bookTrainerHere, T.fBody, p.tintText, FontWeight.Bold) }
        is BImage -> Txt(b.caption.ifBlank { L.bookImage }, T.fLabel, p.l2)
        is app.deixis.core.book.BScheme -> SchemeControls(c, b, key)
        is app.deixis.core.book.BDrill -> DrillControls(c, b, key)
        is BInteractive -> b.fallback.forEach { BlockView(c, s, it, key, marks, marking, role, depth + 1) }
        else -> {}
    }
}

/**
 * Текст с разметкой книги и цветными выделениями. Включён маркер: долгое касание и протянуть выделяют слова, касание по
 * выделенному снимает его. Выделение — это просто отрывок текста: в зале оно ложится на те же слова.
 */
@Composable
private fun MarkableText(src: String, key: String, marks: List<BookMark>, marking: Boolean, role: String, c: Controller, size: androidx.compose.ui.unit.TextUnit, weight: FontWeight, tint: Boolean = false) {
    val p = P.current
    val parsed = remember(src) { BookInline.parse(src) }
    val plain = remember(src) { BookInline.plain(src) }
    val text = remember(src, marks, p) {
        buildAnnotatedString {
            val runs = if (parsed.error == null) parsed.runs else listOf(app.deixis.core.book.Run(plain))
            for (r in runs) withStyle(SpanStyle(
                fontWeight = if (r.bold) FontWeight.Bold else null, fontStyle = if (r.italic) FontStyle.Italic else null,
                textDecoration = if (r.underline || r.kind == RunKind.GO || r.kind == RunKind.TERM) TextDecoration.Underline else null,
                color = when (r.kind) { RunKind.EXAMPLE -> p.tintText; RunKind.MARK -> p.red; else -> Color.Unspecified },
            )) { append(r.text) }
            for (m in marks) { var from = 0; while (true) { val at = plain.indexOf(m.text, from); if (at < 0) break; addStyle(SpanStyle(background = markColor(m.role, false)), at, at + m.text.length); from = at + m.text.length } }
        }
    }
    val scope = rememberCoroutineScope()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    var drag by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val shown = remember(text, drag) { drag?.let { (a, b) -> AnnotatedString.Builder(text).apply { addStyle(SpanStyle(background = markColor(role, true)), minOf(a, b), maxOf(a, b)) }.toAnnotatedString() } ?: text }
    BasicText(
        shown,
        Modifier.fillMaxWidth().then(if (marking) Modifier
            .pointerInput(marks, role) {
                detectTapGestures { pos ->
                    val l = layout ?: return@detectTapGestures
                    val at = l.getOffsetForPosition(pos)
                    marks.firstOrNull { m -> val i = plain.indexOf(m.text); i >= 0 && at in i until i + m.text.length }?.let { c.book.removeMark(key, it.text) }
                }
            }
            .pointerInput(role) {
                var start = 0
                detectDragGesturesAfterLongPress(
                    onDragStart = { pos -> start = layout?.getOffsetForPosition(pos) ?: 0; drag = start to start },
                    onDrag = { ch, _ -> ch.consume(); layout?.let { drag = start to it.getOffsetForPosition(ch.position) } },
                    onDragEnd = { drag?.let { (a, b) -> val sel = plain.substring(minOf(a, b).coerceIn(0, plain.length), maxOf(a, b).coerceIn(0, plain.length)).trim(); if (sel.length > 1) { c.book.addMark(key, sel, role); if (c.book.state.value?.frag != key) scope.launch { c.book.showKey(key) } } }; drag = null },
                    onDragCancel = { drag = null },
                )
            } else Modifier),
        style = TextStyle(fontSize = size, color = if (tint) p.tintText else p.ink, fontWeight = weight),
        onTextLayout = { layout = it },
    )
}


/**
 * Уменьшенный экран зала. Указка — касание и движение по нему. Положение указки читает только этот элемент: остальной экран
 * при движении пальца не перерисовывается (раньше перерисовывался весь урок, и указка отставала).
 */
@Composable
private fun ReaderPreview(c: Controller, s: BookSession.State, pointing: Boolean) {
    val pointer by c.book.pointer.collectAsState()
    val page = s.page
    Box(Modifier.fillMaxWidth().padding(horizontal = T.gutter), contentAlignment = Alignment.Center) {
        if (page != null) BookCanvas(
            remember(s, page, pointer, c.book.marks.collectAsState().value) { c.book.decorated(s, page) }, s.ratio, s.dark,
            Modifier.fillMaxWidth(T.readerPreview).aspectRatio(s.ratio).clip(RoundedCornerShape(T.rSlide))
                .then(if (pointing) Modifier.pointerInput(s.ratio) {
                    detectDragGestures(
                        onDragStart = { o -> c.book.setPointer(o.x / size.width to o.y / size.height) },
                        onDrag = { ch, _ -> ch.consume(); c.book.setPointer((ch.position.x / size.width).coerceIn(0f, 1f) to (ch.position.y / size.height).coerceIn(0f, 1f)) },
                        onDragEnd = { c.book.setPointer(null) }, onDragCancel = { c.book.setPointer(null) },
                    )
                } else Modifier),
        )
    }
}
