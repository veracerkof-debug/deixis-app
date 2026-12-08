package app.deixis.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.deixis.core.book.BookFile
import app.deixis.core.book.BookKinds
import app.deixis.core.book.BookTexts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Блок «Книги» на вкладке «Уроки»: свои книги, книга из файла, встроенный пример. */
@Composable
fun BooksSection(c: Controller, ui: Ui) {
    val list by c.books.list.collectAsState()
    val acts = LocalActs.current
    val platform = LocalHost.current.platform
    val scope = rememberCoroutineScope()
    var problems by remember { mutableStateOf<List<app.deixis.core.quiz.QuizIssue>>(emptyList()) }
    GHead(L.booksTitle)
    TextbookSyncBar(rememberTextbookSync(c, ui))
    // Продолжить с места, где остановились: книга, урок и страница; пока книга есть на телефоне. Книга читается только по нажатию.
    val settingsNow = c.settings.collectAsState().value
    val resume = remember(list) { c.lastLesson()?.takeIf { p -> list.any { it.id == p.bookId } } }
    if (resume != null) Group(Modifier.padding(top = T.gapS)) {
        Cell(L.bookResume, resume.title.takeIf { it.isNotBlank() }, "pres", onClick = {
            scope.launch {
                val b = withContext(Dispatchers.IO) { c.books.read(resume.bookId) } ?: return@launch
                c.book.open(b, resume.chapterId, resume.lessonId, settingsNow.bookDark, resume.page); ui.closeAll(); ui.reader = true
            }
        })
    }
    if (list.isNotEmpty()) Group(Modifier.padding(top = T.gapS)) {
        list.forEachIndexed { i, m ->
            if (i > 0) Sep(T.gutter)
            Cell(m.title, listOf(m.subtitle.takeIf { it.isNotBlank() }, L.bookCounts(m.chapters, m.lessons)).filterNotNull().joinToString(" · "), kind = "lib", onClick = { ui.sheet(m.title, big = true) { BookSheet(c, ui, m.id) } })
        }
    }
    Group(Modifier.padding(top = T.gapS)) {
        Cell(L.bookSample, L.bookSampleSub, "pres", onClick = { c.books.installSample()?.let { id -> val t = c.books.list.value.firstOrNull { it.id == id }?.title ?: ""; ui.sheet(t) { BookSheet(c, ui, id) } } })
        Sep(T.gutter)
        Cell(L.bookFromFile, null, "file", onClick = {
            problems = emptyList()
            acts.pick(arrayOf("application/json", "text/plain", "*/*"), false) { item ->
                val uri = item.uri ?: return@pick
                scope.launch {
                    val text = withContext(Dispatchers.IO) { runCatching { platform.open(uri)?.use { it.readNBytes(1024 * 1024 * 100).decodeToString() } }.getOrNull() }
                    if (text == null) { ui.toast(L.quizNotFound); return@launch }
                    val (id, report) = withContext(Dispatchers.Default) { c.books.import(text) }
                    if (id == null) problems = report.errors else ui.toast(L.bookAdded)
                }
            }
        })
    }
    if (problems.isNotEmpty()) {
        GHead(L.lessonBad)
        Group { problems.take(6).forEachIndexed { i, it -> if (i > 0) Sep(T.gutter); Cell(L.quizIssue(it.code, it.path), null, "info", chevron = null) } }
    }
}

/**
 * Оглавление книги в виде учебника: бумажный фон и бронзовый акцент, как на сайте; разделы и главы с надписью над названием,
 * уроки по номерам с сутью одной фразой, поиск по названиям, главы сворачиваются. Обновление учебника — кнопка наверху.
 */
@Composable
fun BookSheet(c: Controller, ui: Ui, id: String) {
    val book = remember(id) { c.books.read(id) }
    if (book == null) { Note(L.lessonBad); return }
    val scope = rememberCoroutineScope()
    val sync = rememberTextbookSync(c, ui)
    val settings = c.settings.collectAsState().value
    val dark = settings.bookDark
    val paper = remember(dark) { paletteOf(if (dark) "dark" else "paper") }
    androidx.compose.runtime.CompositionLocalProvider(P provides paper) {
        var query by remember { mutableStateOf("") }
        val open = remember { mutableStateOf(setOf<String>()) }
        val q = query.trim().lowercase()
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(T.rCard)).background(paper.bg).padding(vertical = T.gap)) {
            Txt(BookText.plain(book.title), T.fSheet, paper.ink, androidx.compose.ui.text.font.FontWeight.Bold, Modifier.padding(horizontal = T.gutter))
            BookText.plain(book.subtitle).takeIf { it.isNotBlank() }?.let { Txt(it, T.fLabel, paper.l2, modifier = Modifier.padding(horizontal = T.gutter, vertical = T.gapXs)) }
            Txt(L.bookCounts(book.chapters.size, book.chapters.sumOf { it.lessons.size }), T.fLabel, paper.tintText, androidx.compose.ui.text.font.FontWeight.SemiBold, Modifier.padding(horizontal = T.gutter, vertical = T.gapXs))
            Spacer(Modifier.height(T.gap))
            androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = T.gutter)) {
                TextbookSyncBar(sync)
                Field(query, L.bookSearchHint) { query = it }
            }
            Spacer(Modifier.height(T.gap))
            val parts = book.parts.ifEmpty { listOf(app.deixis.core.book.BookPart("all", "", book.chapters.map { it.id })) }
            parts.forEach { part ->
                if (part.title.isNotBlank()) GHead(BookText.plain(part.title))
                part.chapters.mapNotNull { cid -> book.chapters.firstOrNull { it.id == cid } }.forEach { ch ->
                    val chapterHit = q.isNotEmpty() && BookText.plain(ch.title).lowercase().contains(q)
                    val lessons = ch.lessons.withIndex().filter { q.isEmpty() || chapterHit || BookText.plain(it.value.title).lowercase().contains(q) }
                    if (q.isNotEmpty() && lessons.isEmpty()) return@forEach
                    val expanded = q.isNotEmpty() || ch.id in open.value
                    androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = T.gutter).padding(bottom = T.gapS)) {
                        Group(Modifier.padding(bottom = 0.dp)) {
                            androidx.compose.foundation.layout.Column(Modifier.clickable { open.value = if (ch.id in open.value) open.value - ch.id else open.value + ch.id }.padding(T.gap)) {
                                BookText.plain(ch.kicker).takeIf { it.isNotBlank() }?.let { Txt(it.uppercase(), T.fTag, paper.tintText, androidx.compose.ui.text.font.FontWeight.SemiBold) }
                                Txt(BookText.plain(ch.title), T.fSheet, paper.ink, androidx.compose.ui.text.font.FontWeight.Bold)
                                BookText.plain(ch.subtitle).takeIf { it.isNotBlank() }?.let { Txt(it, T.fLabel, paper.l2, modifier = Modifier.padding(top = T.gapXs)) }
                                Txt(L.lessonsN(ch.lessons.size) + (if (ch.exercises.isNotEmpty()) " · " + L.exercisesShort(ch.exercises.size) else ""), T.fTag, paper.l2, modifier = Modifier.padding(top = T.gapXs))
                            }
                            if (expanded) lessons.forEach { (i, l) ->
                                Sep(T.gutter)
                                Cell("${i + 1}. ${BookText.plain(l.title)}", BookText.plain(l.summary).takeIf { it.isNotBlank() }?.take(140), kind = "pres", onClick = {
                                    scope.launch { c.book.open(book, ch.id, l.id, dark); ui.closeAll(); ui.reader = true }
                                })
                            }
                        }
                    }
                }
            }
            if (book.credits.isNotBlank()) Note(BookText.plain(book.credits), Modifier.padding(horizontal = T.gutter))
        }
    }
    Group(Modifier.padding(top = T.gap)) { Cell(L.bookDelete, null, "trash", onClick = { c.books.delete(id); ui.closeAll() }) }
}

/** Ведение урока: страница на экране зала, «назад / дальше», упражнения с ответами, части урока, тренажёр как игра. */
@Composable
fun LessonPlayer(c: Controller, ui: Ui) {
    val st by c.book.state.collectAsState()
    val s = st
    if (s == null) { Note(L.lessonBad); return }
    val scope = rememberCoroutineScope()
    val settings by c.settings.collectAsState()
    val page = s.page
    val kindsPresent = s.lesson.sections.map { it.kind }.toSet() - BookKinds.FULL
    var liveError by remember { mutableStateOf<String?>(null) }

    // Страница, как её видит зал.
    if (page != null) BookCanvas(if (s.answers && page.answerOps.isNotEmpty()) page.answerOps else page.ops, s.ratio, s.dark, Modifier.fillMaxWidth().aspectRatio(s.ratio).clip(RoundedCornerShape(T.rSlide)))
    Row(Modifier.fillMaxWidth().padding(top = T.gapS), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Txt("${s.position + 1} / ${s.visible.size}", T.fSub, P.current.l2, modifier = Modifier.weight(1f))
        page?.title?.takeIf { it.isNotBlank() }?.let { Txt(it, T.fLabel, P.current.l2, lines = 1, modifier = Modifier.weight(2f)) }
    }
    Row(Modifier.fillMaxWidth().padding(top = T.gapS), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
        Btn(L.bookPrev, Modifier.weight(1f), icon = "prev", enabled = s.position > 0) { c.book.go(-1) }
        Btn(L.bookNext, Modifier.weight(1f), icon = "next", kind = BtnKind.TINT, enabled = s.position < s.visible.size - 1) { c.book.go(1) }
    }
    if (page != null && s.pages.any { it.answerOps.isNotEmpty() || it.answersOnly }) {
        Btn(if (s.answers) L.bookHideAnswers else L.bookShowAnswers, Modifier.fillMaxWidth().padding(top = T.gapS), icon = "check", kind = if (s.answers) BtnKind.TINT else BtnKind.PLAIN) { c.book.toggleAnswers() }
    }
    // Миниатюры: быстрый переход.
    GHead(L.bookPages)
    val pagesRow = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyRow(Modifier.mouseScrollX(pagesRow), pagesRow, horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
        itemsIndexed(s.pages) { i, p ->
            if (!s.answers && p.answersOnly) return@itemsIndexed
            val sel = i == s.index
            BookCanvas(p.ops, s.ratio, s.dark, Modifier.width(132.dp).aspectRatio(s.ratio).clip(RoundedCornerShape(T.rSlide)).then(if (sel) Modifier.border(2.dp, P.current.tint, RoundedCornerShape(T.rSlide)) else Modifier).clickable { c.book.jump(i) })
        }
    }

    GHead(L.bookWhat)
    Seg(listOf(L.bookTheory, L.bookExercises), if (s.mode == BookSession.Mode.THEORY) 0 else 1, Modifier.fillMaxWidth()) { i ->
        scope.launch { c.book.setMode(if (i == 0) BookSession.Mode.THEORY else BookSession.Mode.EXERCISES) }
    }
    if (kindsPresent.isNotEmpty() && s.mode == BookSession.Mode.THEORY) Group(Modifier.padding(top = T.gap)) {
        kindsPresent.sorted().forEachIndexed { i, k ->
            if (i > 0) Sep(T.gutter)
            SwitchRow(BookTexts.kind(s.book.language, k), k in s.kinds) { on -> scope.launch { c.book.setKinds(if (on) s.kinds + k else s.kinds - k) } }
        }
    }
    Group(Modifier.padding(top = T.gap)) {
        SwitchRow(L.bookDark, settings.bookDark) { v -> c.setSettings { it.copy(bookDark = v) }; scope.launch { c.book.reflow(v) } }
    }

    // Тренажёр — живой урок для класса: ученики входят по QR и отвечают на телефонах.
    val quizzes = s.chapter.quizzes.filter { it.lesson == null || it.lesson == s.lesson.id }
    if (quizzes.isNotEmpty() && c.can(RoleFeature.QUIZ_HOST)) {
        GHead(L.bookTrainer)
        Group {
            quizzes.forEachIndexed { i, q ->
                if (i > 0) Sep(T.gutter)
                Cell(q.title, if (c.canHostQuiz()) L.quizQuestionsN(q.questions.size) else L.quizNoScreen, "people", onClick = if (c.canHostQuiz()) ({
                    liveError = null
                    scope.launch {
                        val json = BookSession.quizJson(s.book, q)
                        when (val r = c.quizHost.open(BookSession.quizFile(s.book, q), json)) {
                            is app.deixis.core.SenderClient.QuizOpenResult.Ok -> { ui.closeAll(); ui.sheet(L.quizTitle) { QuizSheet(c, ui) } }
                            is app.deixis.core.SenderClient.QuizOpenResult.Invalid -> liveError = L.quizIssue(r.issues.firstOrNull()?.code ?: "", r.issues.firstOrNull()?.path ?: "")
                            else -> liveError = L.quizLiveFailed
                        }
                    }
                }) else null)
            }
        }
        liveError?.let { Note(it) }
        Note(L.bookTrainerNote)
    }
    Btn(L.bookEnd, Modifier.padding(top = T.gap)) { c.book.close(); ui.closeAll() }
}

/** Текст книги без разметки (для названий и подписей на пульте). */
object BookText {
    fun plain(s: String): String = app.deixis.core.book.BookInline.plain(s)
}
