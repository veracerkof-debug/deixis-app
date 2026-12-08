package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.deixis.core.quiz.QuizAsset
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizIssue
import app.deixis.core.quiz.QuizOption
import app.deixis.core.quiz.QuizQuestion
import app.deixis.core.quiz.QuizText
import app.deixis.core.quiz.QuizTypes
import app.deixis.core.quiz.QuizValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val wideCol = Modifier.widthIn(max = 900.dp)

/** Все типы вопросов в порядке меню: сначала выбор, потом ответы своими словами, потом опросы. */
private val ALL_TYPES = listOf(QuizTypes.SINGLE, QuizTypes.MULTIPLE, QuizTypes.TRUE_FALSE, QuizTypes.ORDER, QuizTypes.MATCH, QuizTypes.FILL, QuizTypes.INPUT, QuizTypes.POLL, QuizTypes.WORDCLOUD)

/** Вкладка «Уроки»: свои уроки (викторины и задания для зала), новый, из файла, пример. */
@Composable
fun LessonsScreen(c: Controller, ui: Ui) {
    val list by c.lessons.list.collectAsState()
    val acts = LocalActs.current
    val platform = LocalHost.current.platform
    val scope = rememberCoroutineScope()
    var problems by remember { mutableStateOf<List<QuizIssue>>(emptyList()) }
    fun newLesson(file: QuizFile) { val id = c.lessons.create(file); ui.sheet(L.lessonEdit) { LessonEditor(c, ui, id) } }
    val canEdit = c.can(RoleFeature.LESSON_EDIT)
    fun lessonFromFile() {
        problems = emptyList()
        acts.pick(arrayOf("application/json", "text/plain", "*/*"), false) { item ->
            val uri = item.uri ?: return@pick
            scope.launch {
                val text = withContext(Dispatchers.IO) { runCatching { platform.open(uri)?.use { it.readNBytes(QuizValidator.MAX_FILE_BYTES.toInt() + 1).decodeToString() } }.getOrNull() }
                if (text == null) { ui.toast(L.quizNotFound); return@launch }
                val (id, report) = c.lessons.import(text)
                if (id == null) problems = report.errors else ui.toast(L.lessonQuestionsN(report.quiz?.questions?.size ?: 0))
            }
        }
    }
    // «+» у учителя: всё добавляемое в одном меню; на экране остаются учебник, класс и свои уроки.
    fun addMenu() = ui.sheet(L.lessonsAdd) {
        Group {
            Cell(L.lessonNew, null, "plus", onClick = { ui.closeAll(); newLesson(blankLesson(L.lessonUntitled)) })
            Sep(T.gutter)
            Cell(L.lessonFromFile, null, "file", onClick = { ui.closeAll(); lessonFromFile() })
            Sep(T.gutter)
            Cell(L.lessonExample, null, "pres", onClick = { ui.closeAll(); newLesson(sampleLesson()) })
            Sep(T.gutter)
            Cell(L.bookFromFile, null, "lib", onClick = { ui.closeAll(); pickBookFile(c, ui, acts, platform, scope) { problems = it } })
            Sep(T.gutter)
            Cell(L.bookSampleShort, null, "pres", onClick = { ui.closeAll(); openBookSample(c, ui) })
        }
    }
    Column(Modifier.fillMaxSize()) {
        Header(L.tabLessons) {
            if (canEdit) IconBtn("plus", L.lessonsAdd) { addMenu() }
            IconBtn("gear", L.settings) { ui.sheet(L.settings, big = c.platform.features.desktop) { SettingsSheet(c) } }
        }
        Column(wideCol.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = T.gutter)) {
            // Главное — учебник; обновление учебника и версия — в его оглавлении.
            BooksSection(c, ui)
            // Класс: учитель открывает комнату и раздаёт задания, ученик входит по адресу и коду (сеть по действию, без экрана).
            Group(Modifier.padding(top = T.gap)) {
                if (c.isTeacher) Cell(L.classOpen, null, kind = "quiz", onClick = { ui.sheet(L.classTitle, big = true) { ClassTeacherScreen(c) } })
                else Cell(L.classJoin, null, kind = "quiz", onClick = { ui.sheet(L.classTitle, big = true) { ClassStudentScreen(c) } })
            }
            // Ученик читает книги и участвует в играх по QR; свои уроки — у учителя.
            if (canEdit && list.isNotEmpty()) {
                GHead(L.myLessons)
                Group {
                    list.forEachIndexed { i, m ->
                        if (i > 0) Sep(T.gutter)
                        Cell(m.title.ifBlank { L.lessonUntitled }, L.lessonQuestionsN(m.questions), kind = "quiz", onClick = { ui.sheet(m.title) { LessonMenu(c, ui, m) } })
                    }
                }
            }
            if (problems.isNotEmpty()) {
                GHead(L.lessonBad)
                Group {
                    problems.take(6).forEachIndexed { i, it ->
                        if (i > 0) Sep(T.gutter)
                        Cell(L.quizIssue(it.code, it.path), null, "info", chevron = null)
                    }
                }
            }
            Spacer(Modifier.height(T.gap))
        }
    }
}

/** Что можно сделать с уроком: играть, пройти, править, отправить, дублировать, удалить. */
@Composable
fun LessonMenu(c: Controller, ui: Ui, m: LessonStore.Meta) {
    val scope = rememberCoroutineScope()
    val platform = LocalHost.current.platform
    var liveError by remember { mutableStateOf<String?>(null) }
    val draft = c.lessonDraft(m.id)
    val issues = remember(m) { draft?.issues()?.filter { it.level == app.deixis.core.quiz.IssueLevel.ERROR }.orEmpty() }
    val file = draft?.file?.value
    if (issues.isNotEmpty()) {
        Group { Cell(L.edIssuesN(issues.size), issues.first().let { L.quizIssue(it.code, it.path) }, "info", chevron = null) }
    }
    val canPlay = file != null && issues.isEmpty()
    GHead(m.title)
    Group {
        Cell(L.lessonPlayLive, if (c.canHostQuiz()) L.lessonPlayLiveSub else L.quizNoScreen, "people", onClick = if (canPlay && c.canHostQuiz()) ({
            liveError = null
            scope.launch {
                draft?.flush()
                val json = c.lessons.json(m.id) ?: return@launch
                when (val r = c.quizHost.open(file!!, json)) {
                    is app.deixis.core.SenderClient.QuizOpenResult.Ok -> { ui.closeAll(); ui.sheet(L.quizTitle) { QuizSheet(c, ui) } }
                    is app.deixis.core.SenderClient.QuizOpenResult.Invalid -> liveError = L.quizIssue(r.issues.firstOrNull()?.code ?: "", r.issues.firstOrNull()?.path ?: "")
                    else -> liveError = L.quizLiveFailed
                }
            }
        }) else null)
        Sep(T.gutter)
        val soloOk = file?.questions?.all { QuizTypes.isChoice(it.type) } == true
        Cell(L.lessonPlaySolo, if (soloOk || file == null) null else L.quizSoloLimit, "play", onClick = if (canPlay && soloOk) ({ c.quiz.start(file!!); ui.closeAll(); ui.sheet(L.quizTitle) { QuizSheet(c, ui) } }) else null)
        Sep(T.gutter)
        Cell(L.lessonEdit, null, "edit", onClick = { ui.push(L.lessonEdit) { LessonEditor(c, ui, m.id) } })
    }
    liveError?.let { Note(it) }
    Group(Modifier.padding(top = T.gap)) {
        Cell(L.lessonShare, null, "send", onClick = {
            draft?.flush()
            c.lessons.json(m.id)?.let { platform.shareFile(m.title, m.title.filter { it.isLetterOrDigit() || it in " -_" }.trim().ifEmpty { "lesson" } + QuizFile.FILE_SUFFIX, it) }
        })
        Sep(T.gutter)
        Cell(L.lessonDuplicate, null, "copy", onClick = { draft?.flush(); c.lessons.duplicate(m.id, L.lessonCopySuffix); ui.closeAll() })
        Sep(T.gutter)
        Cell(L.lessonDelete, null, "trash", onClick = {
            ui.push(L.lessonDelete) {
                Note(L.lessonDeleteAsk(m.title), Modifier.padding(bottom = T.gap))
                Btn(L.lessonDelete, kind = BtnKind.RED) { c.dropLessonDraft(m.id); c.lessons.delete(m.id); ui.closeAll() }
            }
        })
    }
}

// ——— Редактор ———

@Composable
fun LessonEditor(c: Controller, ui: Ui, id: String) {
    val draft = c.lessonDraft(id)
    if (draft == null) { Note(L.lessonBad); return }
    val file by draft.file.collectAsState()
    val issues = remember(file) { draft.issues().filter { it.level == app.deixis.core.quiz.IssueLevel.ERROR } }
    Field(file.title, L.edTitle) { v -> draft.edit { it.copy(title = v) } }
    Group(Modifier.padding(top = T.gapS)) {
        Cell(if (issues.isEmpty()) L.edAllGood else L.edIssuesN(issues.size), issues.firstOrNull()?.let { L.quizIssue(it.code, it.path) }, if (issues.isEmpty()) "check" else "info", chevron = null)
    }
    GHead(L.edQuestions)
    Group {
        file.questions.forEachIndexed { i, q ->
            if (i > 0) Sep(T.gutter)
            Cell("${i + 1}. ${q.text.ifBlank { L.edNoText }.take(70)}", "${L.edTypeName(q.type)} · ${q.points}", kind = "edit", onClick = { ui.push(L.edQuestionN + " ${i + 1}") { QuestionEditor(c, ui, id, q.id) } }) {
                Row(horizontalArrangement = Arrangement.spacedBy(T.gapXs)) {
                    if (i > 0) IconBtn("up", L.edMoveUp) { draft.edit { f -> f.copy(questions = f.questions.toMutableList().also { l -> l.add(i - 1, l.removeAt(i)) }) } }
                    if (i < file.questions.size - 1) IconBtn("down", L.edMoveDown) { draft.edit { f -> f.copy(questions = f.questions.toMutableList().also { l -> l.add(i + 1, l.removeAt(i)) }) } }
                }
            }
        }
    }
    GHead(L.edAddQuestion)
    Group {
        ALL_TYPES.forEachIndexed { i, type ->
            if (i > 0) Sep(T.gutter)
            Cell(L.edTypeName(type), null, "plus", chevron = null, onClick = {
                val q = newQuestion(type, file)
                draft.edit { it.copy(questions = it.questions + q) }
                ui.push(L.edQuestionN + " ${file.questions.size + 1}") { QuestionEditor(c, ui, id, q.id) }
            })
        }
    }
    GHead(L.edSettings)
    Group {
        SwitchRow(L.edShuffleQ, file.settings.shuffleQuestions) { v -> draft.edit { it.copy(settings = it.settings.copy(shuffleQuestions = v)) } }
        Sep(T.gutter)
        SwitchRow(L.edShuffleO, file.settings.shuffleOptions) { v -> draft.edit { it.copy(settings = it.settings.copy(shuffleOptions = v)) } }
        Sep(T.gutter)
        SwitchRow(L.edExplain, file.settings.showExplanations) { v -> draft.edit { it.copy(settings = it.settings.copy(showExplanations = v)) } }
    }
    GHead(L.edTime)
    val times = listOf<Int?>(null, 15, 30, 60, 120)
    Seg(times.map { it?.let { s -> "$s" } ?: L.edNoTime }, times.indexOf(file.settings.defaultTimeLimitSec).coerceAtLeast(0), Modifier.fillMaxWidth(), scroll = true) { i ->
        draft.edit { it.copy(settings = it.settings.copy(defaultTimeLimitSec = times[i])) }
    }
    GHead(L.edPass)
    val passes = listOf(0, 50, 70, 90)
    Seg(passes.map { if (it == 0) L.edPassNone else "$it %" }, passes.indexOf(file.settings.passPercent).coerceAtLeast(0), Modifier.fillMaxWidth()) { i ->
        draft.edit { it.copy(settings = it.settings.copy(passPercent = passes[i])) }
    }
    Note(L.edAutosave, Modifier.padding(top = T.gap))
}

@Composable
fun QuestionEditor(c: Controller, ui: Ui, lessonId: String, qid: String) {
    val draft = c.lessonDraft(lessonId)
    if (draft == null) { Note(L.lessonBad); return }
    val file by draft.file.collectAsState()
    val q = file.questions.firstOrNull { it.id == qid }
    if (q == null) { Note(L.lessonBad); return }
    val acts = LocalActs.current
    val platform = LocalHost.current.platform
    fun edit(change: (QuizQuestion) -> QuizQuestion) = draft.editQuestion(qid, change)
    Field(q.text, L.edQText, single = false, minHeight = T.btn * 2) { v -> edit { it.copy(text = v) } }

    GHead(L.edType)
    Group {
        ALL_TYPES.forEachIndexed { i, to ->
            if (i > 0) Sep(T.gutter)
            Cell(L.edTypeName(to), null, kind = if (to == q.type) "check" else null, chevron = null, onClick = { if (to != q.type) edit { old -> convertQuestion(old, to, file) } })
        }
    }

    when (q.type) {
        QuizTypes.TRUE_FALSE -> {
            GHead(L.edCorrect)
            Seg(listOf(L.quizTrue, L.quizFalse), if (q.answer == false) 1 else 0, Modifier.fillMaxWidth()) { i -> edit { it.copy(answer = i == 0) } }
        }
        QuizTypes.ORDER -> OrderForm(q, ::edit)
        QuizTypes.MATCH -> MatchForm(q, ::edit)
        QuizTypes.FILL -> {
            Note(L.edFillNote, Modifier.padding(top = T.gapS))
            Tag(L.edBlanksN(app.deixis.core.quiz.QuizText.fillBlanks(q.text).size), false)
        }
        QuizTypes.INPUT -> AcceptedForm(q, ::edit)
        QuizTypes.WORDCLOUD -> {
            GHead(L.edMaxWords)
            val ns = listOf(1, 2, 3, 4, 5)
            Seg(ns.map { "$it" }, ns.indexOf(q.maxWords).coerceAtLeast(0), Modifier.fillMaxWidth()) { i -> edit { it.copy(maxWords = ns[i]) } }
        }
        else -> ChoiceForm(q, ::edit)
    }

    if (QuizTypes.isScored(q.type)) {
        GHead(L.edPoints)
        val points = listOf(1, 2, 3, 5, 10)
        Seg(points.map { "$it" }, points.indexOf(q.points).coerceAtLeast(0), Modifier.fillMaxWidth()) { i -> edit { it.copy(points = points[i]) } }
    }
    // Частичные очки: у порядка, пар и пропусков — по доле верного.
    if (q.type == QuizTypes.ORDER || q.type == QuizTypes.MATCH || q.type == QuizTypes.FILL) {
        Group(Modifier.padding(top = T.gap)) {
            SwitchRow(L.edPartial, q.scoring == QuizQuestion.SCORING_PARTIAL) { v -> edit { it.copy(scoring = if (v) QuizQuestion.SCORING_PARTIAL else QuizQuestion.SCORING_ALL) } }
        }
    }

    GHead(L.edQTime)
    val times = listOf<Int?>(null, 10, 20, 30, 60)
    Seg(times.map { it?.let { s -> "$s" } ?: L.edByDefault }, times.indexOf(q.timeLimitSec).coerceAtLeast(0), Modifier.fillMaxWidth(), scroll = true) { i -> edit { it.copy(timeLimitSec = times[i]) } }

    GHead(L.edExplanation)
    Field(q.explanation, L.edExplanation, single = false, minHeight = T.btn * 2) { v -> edit { it.copy(explanation = v) } }

    GHead(L.edImage)
    Group {
        if (q.image == null) Cell(L.edImagePick, null, "photo", onClick = {
            acts.pick(arrayOf("image/*"), false) { item ->
                val uri = item.uri ?: return@pick
                val mime = platform.meta(uri).mime?.lowercase() ?: "image/jpeg"
                val bytes = runCatching { platform.open(uri)?.use { it.readNBytes(QuizValidator.MAX_ASSET_BYTES + 1) } }.getOrNull()
                when {
                    bytes == null || mime !in QuizValidator.IMAGE_TYPES -> ui.toast(L.quizNotFound)
                    bytes.size > QuizValidator.MAX_ASSET_BYTES -> ui.toast(L.edImageBig)
                    else -> {
                        val assetId = generateSequence(1) { it + 1 }.map { n -> "img$n" }.first { it !in file.assets }
                        draft.edit { f -> f.copy(assets = f.assets + (assetId to QuizAsset(mime, java.util.Base64.getEncoder().encodeToString(bytes))), questions = f.questions.map { if (it.id == qid) it.copy(image = assetId) else it }) }
                    }
                }
            }
        }) else Cell(L.edImageRemove, q.image, "photo", chevron = null, onClick = {
            draft.edit { f -> val img = q.image; f.copy(questions = f.questions.map { if (it.id == qid) it.copy(image = null) else it }).let { n -> if (img != null && n.questions.none { it.image == img }) n.copy(assets = n.assets - img) else n } }
        })
    }

    Btn(L.edDeleteQ, Modifier.padding(top = T.gap), kind = BtnKind.RED, enabled = file.questions.size > 1) {
        draft.edit { f -> f.copy(questions = f.questions.filter { it.id != qid }) }
        ui.close()
    }
}

/** Небольшой пример для кнопки «Пример урока»: три вопроса трёх типов, чтобы сразу было что играть и править. */
fun sampleLesson(): QuizFile = QuizFile(
    title = L.sampleLessonTitle,
    description = "",
    settings = app.deixis.core.quiz.QuizSettings(defaultTimeLimitSec = 30, shuffleOptions = true),
    questions = listOf(
        QuizQuestion("q1", QuizTypes.SINGLE, L.sampleQ1, explanation = L.sampleQ1Exp, options = listOf(QuizOption("a", L.sampleQ1A, true), QuizOption("b", L.sampleQ1B), QuizOption("c", L.sampleQ1C), QuizOption("d", L.sampleQ1D))),
        QuizQuestion("q2", QuizTypes.MULTIPLE, L.sampleQ2, points = 2, scoring = QuizQuestion.SCORING_PARTIAL, options = listOf(QuizOption("a", "2", true), QuizOption("b", "9"), QuizOption("c", "11", true), QuizOption("d", "15"))),
        QuizQuestion("q3", QuizTypes.TRUE_FALSE, L.sampleQ3, answer = true),
    ),
)

// ——— Формы типов ———

/** Перевод вопроса в другой тип: общее (текст, пояснение, картинка, очки) остаётся, остальное — заготовки нового типа. */
private fun convertQuestion(old: QuizQuestion, to: String, file: QuizFile): QuizQuestion {
    val fresh = newQuestion(to, file)
    val keepsOptions = (old.type != QuizTypes.TRUE_FALSE && old.options.size >= 2 && old.options.all { it.text.isNotBlank() }) && to in setOf(QuizTypes.SINGLE, QuizTypes.MULTIPLE, QuizTypes.ORDER, QuizTypes.POLL)
    val options = if (keepsOptions) old.options else fresh.options
    return when (to) {
        QuizTypes.SINGLE -> old.copy(type = to, options = options.mapIndexed { i, o -> o.copy(correct = if (keepsOptions) (old.options.firstOrNull { it.correct }?.id == o.id || (old.options.none { it.correct } && i == 0)) else o.correct) }, answer = null, scoring = QuizQuestion.SCORING_ALL)
        QuizTypes.MULTIPLE -> old.copy(type = to, options = options, answer = null)
        QuizTypes.TRUE_FALSE -> old.copy(type = to, options = emptyList(), answer = old.answer ?: true)
        QuizTypes.ORDER, QuizTypes.POLL -> old.copy(type = to, options = options.map { it.copy(correct = false) }, answer = null)
        QuizTypes.MATCH -> old.copy(type = to, options = emptyList(), answer = null, pairs = old.pairs.ifEmpty { fresh.pairs })
        QuizTypes.FILL -> old.copy(type = to, options = emptyList(), answer = null, text = if (QuizText.fillBlanks(old.text).isEmpty()) old.text else old.text)
        QuizTypes.INPUT -> old.copy(type = to, options = emptyList(), answer = null, accepted = old.accepted.ifEmpty { listOf("") })
        else -> old.copy(type = to, options = emptyList(), answer = null, maxWords = old.maxWords)
    }
}

@Composable
private fun ChoiceForm(q: QuizQuestion, edit: ((QuizQuestion) -> QuizQuestion) -> Unit) {
    val choice = q.type == QuizTypes.SINGLE || q.type == QuizTypes.MULTIPLE
    GHead(if (choice) L.edOptions else L.edOptionsPlain)
    Group {
        q.options.forEachIndexed { i, o ->
            if (i > 0) Sep(T.gutter)
            androidx.compose.runtime.key(o.id) {
                Row(Modifier.fillMaxWidth().padding(horizontal = T.gapS, vertical = T.gapXs), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Field(o.text, "${L.edOptionHint} ${i + 1}") { v -> edit { it.copy(options = it.options.map { x -> if (x.id == o.id) x.copy(text = v) else x }) } } }
                    if (choice) IconBtn("check", L.edCorrect, color = if (o.correct) P.current.ok else P.current.l3) {
                        edit { old ->
                            old.copy(options = old.options.map { x ->
                                when {
                                    x.id == o.id -> x.copy(correct = if (old.type == QuizTypes.MULTIPLE) !x.correct else true)
                                    old.type == QuizTypes.SINGLE -> x.copy(correct = false)
                                    else -> x
                                }
                            })
                        }
                    }
                    if (q.options.size > QuizValidator.MIN_OPTIONS) IconBtn("trash", L.lessonDelete, color = P.current.red) {
                        edit { old -> old.copy(options = old.options.filter { x -> x.id != o.id }.let { l -> if (old.type == QuizTypes.SINGLE && l.none { it.correct }) l.mapIndexed { n, x -> if (n == 0) x.copy(correct = true) else x } else l }) }
                    }
                }
            }
        }
    }
    if (q.options.size < QuizValidator.MAX_OPTIONS) Btn(L.edAddOption, Modifier.padding(top = T.gapS), icon = "plus") {
        edit { old -> old.copy(options = old.options + QuizOption(generateSequence(0) { it + 1 }.map { n -> "o$n" }.first { id -> old.options.none { it.id == id } }, "")) }
    }
    if (q.type == QuizTypes.MULTIPLE) {
        Group(Modifier.padding(top = T.gap)) {
            SwitchRow(L.edPartial, q.scoring == QuizQuestion.SCORING_PARTIAL) { v -> edit { it.copy(scoring = if (v) QuizQuestion.SCORING_PARTIAL else QuizQuestion.SCORING_ALL) } }
        }
    }
}

/** Порядок: варианты стоят в верном порядке сверху вниз; игрокам показываются перемешанными. */
@Composable
private fun OrderForm(q: QuizQuestion, edit: ((QuizQuestion) -> QuizQuestion) -> Unit) {
    GHead(L.edOrderHead)
    Group {
        q.options.forEachIndexed { i, o ->
            if (i > 0) Sep(T.gutter)
            androidx.compose.runtime.key(o.id) {
                Row(Modifier.fillMaxWidth().padding(horizontal = T.gapS, vertical = T.gapXs), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Txt("${i + 1}", T.fSub, P.current.l2, modifier = Modifier.padding(horizontal = T.gapS))
                    Column(Modifier.weight(1f)) { Field(o.text, "${L.edOptionHint} ${i + 1}") { v -> edit { it.copy(options = it.options.map { x -> if (x.id == o.id) x.copy(text = v) else x }) } } }
                    if (i > 0) IconBtn("up", L.edMoveUp) { edit { old -> old.copy(options = old.options.toMutableList().also { l -> l.add(i - 1, l.removeAt(i)) }) } }
                    if (i < q.options.size - 1) IconBtn("down", L.edMoveDown) { edit { old -> old.copy(options = old.options.toMutableList().also { l -> l.add(i + 1, l.removeAt(i)) }) } }
                    if (q.options.size > QuizValidator.MIN_OPTIONS) IconBtn("trash", L.lessonDelete, color = P.current.red) { edit { old -> old.copy(options = old.options.filter { x -> x.id != o.id }) } }
                }
            }
        }
    }
    if (q.options.size < QuizValidator.MAX_OPTIONS) Btn(L.edAddOption, Modifier.padding(top = T.gapS), icon = "plus") {
        edit { old -> old.copy(options = old.options + QuizOption(generateSequence(0) { it + 1 }.map { n -> "o$n" }.first { id -> old.options.none { it.id == id } }, "")) }
    }
}

/** Сопоставление: пары «левое — правое»; игрокам правые части показываются перемешанными. */
@Composable
private fun MatchForm(q: QuizQuestion, edit: ((QuizQuestion) -> QuizQuestion) -> Unit) {
    GHead(L.edPairsHead)
    Group {
        q.pairs.forEachIndexed { i, pr ->
            if (i > 0) Sep(T.gutter)
            androidx.compose.runtime.key(pr.id) {
                Row(Modifier.fillMaxWidth().padding(horizontal = T.gapS, vertical = T.gapXs), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gapXs)) {
                    Column(Modifier.weight(1f)) { Field(pr.left, L.edLeft) { v -> edit { it.copy(pairs = it.pairs.map { x -> if (x.id == pr.id) x.copy(left = v) else x }) } } }
                    Txt("↔", T.fBody, P.current.l2)
                    Column(Modifier.weight(1f)) { Field(pr.right, L.edRight) { v -> edit { it.copy(pairs = it.pairs.map { x -> if (x.id == pr.id) x.copy(right = v) else x }) } } }
                    if (q.pairs.size > QuizValidator.MIN_OPTIONS) IconBtn("trash", L.lessonDelete, color = P.current.red) { edit { old -> old.copy(pairs = old.pairs.filter { x -> x.id != pr.id }) } }
                }
            }
        }
    }
    if (q.pairs.size < QuizValidator.MAX_OPTIONS) Btn(L.edAddPair, Modifier.padding(top = T.gapS), icon = "plus") {
        edit { old -> old.copy(pairs = old.pairs + app.deixis.core.quiz.QuizPair(generateSequence(0) { it + 1 }.map { n -> "p$n" }.first { id -> old.pairs.none { it.id == id } }, "", "")) }
    }
}

/** Ввод ответа: список принимаемых написаний. */
@Composable
private fun AcceptedForm(q: QuizQuestion, edit: ((QuizQuestion) -> QuizQuestion) -> Unit) {
    GHead(L.edAcceptedHead)
    Group {
        q.accepted.forEachIndexed { i, a ->
            if (i > 0) Sep(T.gutter)
            Row(Modifier.fillMaxWidth().padding(horizontal = T.gapS, vertical = T.gapXs), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Field(a, L.edAcceptedHint) { v -> edit { it.copy(accepted = it.accepted.mapIndexed { n, x -> if (n == i) v else x }) } } }
                if (q.accepted.size > 1) IconBtn("trash", L.lessonDelete, color = P.current.red) { edit { old -> old.copy(accepted = old.accepted.filterIndexed { n, _ -> n != i }) } }
            }
        }
    }
    if (q.accepted.size < 10) Btn(L.edAddAccepted, Modifier.padding(top = T.gapS), icon = "plus") { edit { old -> old.copy(accepted = old.accepted + "") } }
    Note(L.edAcceptedNote, Modifier.padding(top = T.gapS))
}
