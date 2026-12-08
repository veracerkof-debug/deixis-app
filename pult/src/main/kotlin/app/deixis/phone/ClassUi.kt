package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.deixis.core.Discovery
import app.deixis.core.classroom.AnswerOut
import app.deixis.core.classroom.ClassBoard
import app.deixis.core.classroom.ClassClient
import app.deixis.core.classroom.ClassEvent
import app.deixis.core.classroom.ClassEventKind
import app.deixis.core.classroom.ClassHost
import app.deixis.core.classroom.ClassSession
import app.deixis.core.classroom.ClassTask
import app.deixis.core.classroom.JoinOut
import app.deixis.core.classroom.QuestionOut
import app.deixis.core.classroom.RosterEntry
import app.deixis.core.quiz.QuizTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val classCol = Modifier.widthIn(max = 900.dp)
private const val POLL_MS = 2_000L

// ——— Учитель ———

/** Комната учителя: состояние экрана. Сеть открывается по кнопке и закрывается вместе с классом. */
private class TeacherModel(private val c: Controller) {
    var session by mutableStateOf<ClassSession?>(null)
    var address by mutableStateOf("")
    var board by mutableStateOf<ClassBoard?>(null)
    var events by mutableStateOf<List<ClassEvent>>(emptyList())
    var roster by mutableStateOf<List<RosterEntry>>(emptyList())
    var namesLocked by mutableStateOf(false)
    var editing by mutableStateOf<String?>(null)
    var draft by mutableStateOf("")
    var nickError by mutableStateOf(false)
    /** Античит: два отдельных переключателя, оба включены по умолчанию. */
    var shuffleQuestions by mutableStateOf(true)
    var shuffleOptions by mutableStateOf(true)
    var bookId by mutableStateOf<String?>(null)
    private var host: ClassHost? = null

    suspend fun open() = withContext(Dispatchers.IO) {
        val s = ClassSession(L.tabLessons)
        val h = ClassHost(s)
        val port = h.start()
        h.viewUrl = c.viewUrl.value
        host = h
        address = "${Discovery.localAddress()?.hostAddress ?: "?"}:$port"
        session = s
    }

    fun refresh() {
        val s = session ?: return
        roster = s.students()
        namesLocked = s.namesAreLocked
        board = s.board()
        events = s.events().takeLast(60).reversed()
        host?.viewUrl = c.viewUrl.value
    }

    /** Книга для чтения учениками в браузере (`/class/book`); null — не показывать. */
    fun shareBook(id: String?) {
        bookId = id
        host?.book = id?.let { c.books.read(it) }
    }

    fun give(lessonId: String): Boolean {
        val file = c.lessons.read(lessonId) ?: return false
        val task = ClassTask.fromQuiz(Store.newId(), file, shuffleQuestions = shuffleQuestions, shuffleOptions = shuffleOptions) ?: return false
        return session?.assign(task) == true
    }

    fun startEdit(e: RosterEntry) { editing = e.deviceId; draft = e.name; nickError = false }

    fun saveNick() {
        val id = editing ?: return
        if (session?.rename(id, draft) == null) { nickError = true; return }
        editing = null; nickError = false; refresh()
    }

    fun kick(id: String) { session?.kick(id); if (editing == id) editing = null; refresh() }
    fun allow(id: String) { session?.allow(id); refresh() }
    fun toggleLock() { session?.lockNames(!namesLocked); refresh() }

    fun close() {
        session?.close()
        host?.close()
        host = null
        session = null
    }
}

/** Результаты класса слайдами для зала: лучшие сверху, по шесть строк на слайд; первый слайд — заголовок и среднее. */
internal fun resultSlides(b: ClassBoard): List<String> {
    val rows = b.rows.filter { it.officialPercent != null }.sortedByDescending { it.officialPercent }
    val head = b.title + b.averagePercent?.let { "\n" + CL.average + ": " + it + " %" }.orEmpty()
    if (rows.isEmpty()) return listOf(head)
    return rows.chunked(6).mapIndexed { page, part ->
        val lines = part.mapIndexed { i, r -> "${page * 6 + i + 1}. ${r.name} — ${r.officialPercent} %" }
        (if (page == 0) head + "\n\n" else "") + lines.joinToString("\n")
    }
}

/** Точка доступа учителя: Android не отдаёт имя и пароль обычной точки, поэтому они вводятся один раз; QR подключает ученика к сети. */
@Composable
private fun WifiQr(c: Controller) {
    val prefs = remember { c.platform.prefs("class-wifi") }
    var ssid by remember { mutableStateOf(prefs.getString("ssid", "") ?: "") }
    var pass by remember { mutableStateOf(prefs.getString("pass", "") ?: "") }
    GHead(CL.wifi)
    c.platform.hotspot?.let { hs -> Group { Cell(L.hotspot, L.hotspotSub, kind = "devs", onClick = { hs.openSettings() }) } }
    Field(ssid, CL.wifiName) { ssid = it; prefs.edit { putString("ssid", it) } }
    Field(pass, CL.wifiPass) { pass = it; prefs.edit { putString("pass", it) } }
    if (ssid.isNotBlank()) {
        fun esc(x: String) = x.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")
        val payload = if (pass.isBlank()) "WIFI:T:nopass;S:${esc(ssid)};;" else "WIFI:T:WPA;S:${esc(ssid)};P:${esc(pass)};;"
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(top = T.gapS), horizontalArrangement = Arrangement.Center) { Qr(payload) }
        Note(CL.wifiNote)
    }
}

@Composable
fun ClassTeacherScreen(c: Controller, assignLessonId: String? = null) {
    val m = remember { TeacherModel(c) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { m.close() } }
    LaunchedEffect(m.session) { while (m.session != null) { m.refresh(); delay(POLL_MS) } }
    // Тест из учебника: класс открывается сразу, задание уже выдано.
    LaunchedEffect(assignLessonId) { if (assignLessonId != null) { m.open(); if (m.give(assignLessonId)) m.refresh() } }
    val s = m.session
    Column(classCol.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = T.gutter)) {
        if (s == null) {
            GHead(CL.teacher)
            Btn(CL.open, kind = BtnKind.TINT) { scope.launch { m.open() } }
            Note(CL.openNote)
            return@Column
        }
        GHead(CL.teacher)
        Group {
            Cell(CL.address, m.address, kind = null, chevron = null)
            Sep(T.gutter)
            Cell(CL.code, s.code, kind = null, chevron = null)
        }
        Note(CL.webNote)
        // QR входа в класс и QR точки доступа: ученики наводят камеру, а не вводят адрес.
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(top = T.gapS), horizontalArrangement = Arrangement.Center) { Qr("http://${m.address}/class") }
        WifiQr(c)
        GHead(CL.anticheat)
        Group {
            SwitchRow(CL.shuffleQ, m.shuffleQuestions) { m.shuffleQuestions = it }
            Sep(T.gutter)
            SwitchRow(CL.shuffleO, m.shuffleOptions) { m.shuffleOptions = it }
        }
        Note(CL.shuffleNote)
        val books by c.books.list.collectAsState()
        if (books.isNotEmpty()) {
            GHead(CL.book)
            Group {
                books.forEachIndexed { i, b ->
                    if (i > 0) Sep(T.gutter)
                    Cell(b.title, if (m.bookId == b.id) "✓" else null, chevron = null, onClick = { m.shareBook(if (m.bookId == b.id) null else b.id) })
                }
            }
        }
        GHead(CL.lessons)
        val lessons by c.lessons.list.collectAsState()
        if (lessons.isEmpty()) Note(CL.noLessons)
        else Group {
            lessons.forEachIndexed { i, l ->
                if (i > 0) Sep(T.gutter)
                Cell(l.title.ifBlank { L.lessonUntitled }, L.lessonQuestionsN(l.questions), kind = "quiz", onClick = { if (m.give(l.id)) m.refresh() })
            }
        }
        m.board?.let { b ->
            GHead(b.title)
            Group {
                Cell(CL.finished(b.finished, b.students), b.averagePercent?.let { "${CL.average}: $it %" }, chevron = null)
                b.rows.forEach { r ->
                    Sep(T.gutter)
                    val sub = listOfNotNull(
                        r.officialPercent?.let { "$it %" },
                        CL.attempts(r.attempts.size).takeIf { r.reentries > 0 },
                        CL.leftApp(r.leftDuringQuestion).takeIf { r.leftDuringQuestion > 0 },
                    ).joinToString(" · ")
                    Cell(r.name, sub, chevron = null, mark = if (r.flagged) P.current.gold else null)
                }
            }
            if (b.rows.any { it.flagged }) Note(CL.flagged)
            Btn(CL.showResults, Modifier.padding(top = T.gapS), icon = "show", kind = BtnKind.TINT, enabled = b.rows.any { it.officialPercent != null }) { c.showSlides(b.title, resultSlides(b), null) }
            Btn(CL.endTask, kind = BtnKind.RED) { s.endTask(); m.refresh() }
        }
        GHead(CL.students)
        if (m.roster.isEmpty()) Note(CL.noStudents)
        else {
            Group {
                m.roster.forEachIndexed { i, e ->
                    if (i > 0) Sep(T.gutter)
                    val sub = listOfNotNull(CL.nickByTeacher.takeIf { e.byTeacher }, CL.kickedMark.takeIf { e.kicked }).joinToString(" · ").ifEmpty { null }
                    Cell(e.name, sub, chevron = null, onClick = { if (!e.kicked) m.startEdit(e) })
                    if (m.editing == e.deviceId) {
                        Field(m.draft, CL.nick, modifier = Modifier.padding(horizontal = T.gutter, vertical = T.gap)) { m.draft = it; m.nickError = false }
                        if (m.nickError) Txt(CL.nickRejected, T.fSub, P.current.red, modifier = Modifier.padding(horizontal = T.gutter))
                        Row(Modifier.padding(horizontal = T.gutter, vertical = T.gap), horizontalArrangement = Arrangement.spacedBy(T.gap)) {
                            Btn(CL.save, kind = BtnKind.TINT, modifier = Modifier.weight(1f), enabled = m.draft.isNotBlank()) { m.saveNick() }
                            Btn(CL.kick, kind = BtnKind.DANGER, modifier = Modifier.weight(1f)) { m.kick(e.deviceId) }
                        }
                    }
                    if (e.kicked) Btn(CL.allow, modifier = Modifier.padding(horizontal = T.gutter, vertical = T.gap)) { m.allow(e.deviceId) }
                }
            }
            Btn(if (m.namesLocked) CL.unlockNames else CL.lockNames, modifier = Modifier.padding(vertical = T.gap)) { m.toggleLock() }
        }
        GHead(CL.journal)
        if (m.events.isEmpty()) Note(CL.noEvents)
        else Group {
            m.events.forEachIndexed { i, e ->
                if (i > 0) Sep(T.gutter)
                Cell(e.name.ifBlank { "—" }, CL.event(e), chevron = null, mark = if (e.suspicious) P.current.gold else null)
            }
        }
        Btn(CL.closeClass, kind = BtnKind.DANGER, modifier = Modifier.padding(vertical = T.gutter)) { m.close() }
    }
}

// ——— Ученик ———

private sealed interface Shown {
    data object Wait : Shown
    data class Ask(val q: QuestionOut.Question, val shownAt: Long) : Shown
    data class Reply(val res: AnswerOut) : Shown
    data class End(val d: QuestionOut.Done) : Shown
}

private class StudentModel(private val c: Controller) {
    private val prefs = c.platform.prefs("class")
    val deviceId: String = prefs.getString("device", null) ?: Store.newId().also { id -> prefs.edit { putString("device", id) } }
    var name by mutableStateOf(prefs.getString("name", "") ?: "")
    var address by mutableStateOf(prefs.getString("address", "") ?: "")
    var code by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var joined by mutableStateOf(false)
    var byTeacher by mutableStateOf(false)
    var shown by mutableStateOf<Shown>(Shown.Wait)
    private var client: ClassClient? = null
    private var key = ""

    suspend fun join() {
        error = null
        val (host, port) = address.trim().split(':', limit = 2).let { it[0] to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
        if (host.isEmpty() || port !in 1..65535) { error = CL.noNet; return }
        val cl = ClassClient(host, port)
        when (val r = cl.join(code.trim(), deviceId, name)) {
            is JoinOut.Joined -> {
                client?.close(); client = cl; key = r.key; joined = true; name = r.name; byTeacher = r.nameByTeacher
                prefs.edit { putString("name", r.name); putString("address", address.trim()) }
            }
            is JoinOut.Error -> { cl.close(); error = when (r.code) { "bad_code" -> CL.wrongCode; "locked" -> CL.locked; "name_taken" -> CL.nameTaken; "full" -> CL.full; "closed" -> CL.closed; "kicked" -> CL.kickedJoin; else -> CL.noNet } }
            null -> { cl.close(); error = CL.noNet }
        }
    }

    /** Спросить учителя о текущем вопросе; без связи прежний экран остаётся как был. */
    suspend fun poll() {
        val cl = client ?: return
        // Ник могла сменить учитель: подтягиваем актуальный. Нет связи — остаётся прежний.
        cl.me(deviceId, key)?.takeIf { it.error.isEmpty() }?.let { me -> name = me.name; byTeacher = me.byTeacher; prefs.edit { putString("name", me.name) } }
        if (shown is Shown.Reply) return
        when (val r = cl.question(deviceId, key)) {
            is QuestionOut.Question -> { val cur = shown; if (!(cur is Shown.Ask && cur.q.token == r.token)) shown = Shown.Ask(r, System.currentTimeMillis()) }
            is QuestionOut.Done -> shown = Shown.End(r)
            QuestionOut.Waiting -> shown = Shown.Wait
            is QuestionOut.Error -> { joined = false; error = when (r.code) { "closed" -> CL.closed; "unknown_student" -> CL.removedNow; else -> CL.noNet } }
            null -> Unit
        }
    }

    suspend fun answer(choices: List<String>) {
        val cur = shown as? Shown.Ask ?: return
        val r = client?.answer(deviceId, key, cur.q.token, choices) ?: return
        shown = Shown.Reply(r)
    }

    /** Свернул или вернулся в приложение: учитель увидит это в журнале. */
    suspend fun report(kind: String) { client?.report(deviceId, key, kind) }

    fun next() { shown = Shown.Wait }

    suspend fun again() { joined = false; shown = Shown.Wait; join() }

    fun leave() { client?.close(); client = null; joined = false; shown = Shown.Wait }
}

@Composable
fun ClassStudentScreen(c: Controller) {
    val m = remember { StudentModel(c) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { m.leave() } }
    LaunchedEffect(m.joined) { while (m.joined) { m.poll(); delay(POLL_MS) } }
    Column(classCol.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = T.gutter)) {
        if (!m.joined) {
            JoinForm(m) { scope.launch { m.join() } }
            return@Column
        }
        Txt(m.name, T.fSub, P.current.l2, modifier = Modifier.padding(top = T.gutter))
        if (m.byTeacher) Txt(CL.nickByTeacher, T.fLabel, P.current.l2)
        when (val s = m.shown) {
            Shown.Wait -> Txt(CL.waiting, color = P.current.l2, modifier = Modifier.padding(vertical = T.gutter))
            is Shown.Ask -> AskView(m, s) { choices -> scope.launch { m.answer(choices) } }
            is Shown.Reply -> ReplyView(s.res) { m.next(); scope.launch { m.poll() } }
            is Shown.End -> {
                Txt(CL.result(s.d.percent, s.d.earned, s.d.max), T.fTitle, weight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = T.gutter))
                s.d.passed?.let { Tag(if (it) CL.passed else CL.failed, it) }
                Note(CL.attemptsLeft(s.d.attemptsLeft))
                if (s.d.attemptsLeft > 0) Btn(CL.rejoin, kind = BtnKind.TINT) { scope.launch { m.again() } }
            }
        }
        Btn(CL.leave, modifier = Modifier.padding(vertical = T.gutter)) { m.leave() }
    }
}

@Composable
private fun JoinForm(m: StudentModel, onJoin: () -> Unit) {
    val found by remember { Discovery.browse() }.let { f -> androidx.compose.runtime.produceState(emptyList<app.deixis.core.FoundReceiver>(), f) { runCatching { f.collect { value = it } } } }
    GHead(CL.join)
    Field(m.name, CL.name) { m.name = it }
    Field(m.address, CL.addressHint, modifier = Modifier.padding(top = T.gap)) { m.address = it }
    Field(m.code, CL.code, modifier = Modifier.padding(top = T.gap), keyboard = androidx.compose.ui.text.input.KeyboardType.NumberPassword, code = true) { m.code = it.filter(Char::isDigit).take(6) }
    m.error?.let { Txt(it, T.fSub, P.current.red, modifier = Modifier.padding(top = T.gap)) }
    Btn(CL.join, kind = BtnKind.TINT, enabled = m.name.isNotBlank() && m.code.length == 6, modifier = Modifier.padding(vertical = T.gap), onClick = onJoin)
    if (found.isNotEmpty()) {
        GHead(CL.found)
        Group { found.forEachIndexed { i, f -> if (i > 0) Sep(T.gutter); Cell(f.name, "${f.host}:${f.port}", onClick = { m.address = "${f.host}:${f.port}" }) } }
    }
}

@Composable
private fun AskView(m: StudentModel, s: Shown.Ask, onSend: (List<String>) -> Unit) {
    val q = s.q
    var picked by remember(q.token) { mutableStateOf<List<String>>(emptyList()) }
    var typed by remember(q.token) { mutableStateOf("") }
    var left by remember(q.token) { mutableStateOf(q.remainingMs) }
    // Время тикает по часам телефона от момента показа; срок решает учитель, здесь — только подсказка.
    LaunchedEffect(q.token, s.shownAt) { while (left > 0) { left = (q.remainingMs - (System.currentTimeMillis() - s.shownAt)).coerceAtLeast(0); delay(250) } }
    Row(Modifier.padding(top = T.gutter), horizontalArrangement = Arrangement.SpaceBetween) {
        Txt(CL.question(q.index, q.total), T.fLabel, P.current.l2, modifier = Modifier.weight(1f))
        Txt(CL.seconds(left), T.fLabel, if (left < 10_000) P.current.red else P.current.l2)
    }
    Txt(q.text, T.fSheet, weight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = T.gap))
    when (q.kind) {
        QuizTypes.FILL -> { Field(typed, CL.fillHint) { typed = it }; Btn(CL.send, kind = BtnKind.TINT, enabled = typed.isNotBlank(), modifier = Modifier.padding(top = T.gap)) {
            onSend(typed.split(',').mapIndexed { i, w -> "$i=${w.trim()}" }.filter { !it.endsWith("=") })
        } }
        QuizTypes.INPUT -> { Field(typed, CL.typeAnswer) { typed = it }; Btn(CL.send, kind = BtnKind.TINT, enabled = typed.isNotBlank(), modifier = Modifier.padding(top = T.gap)) { onSend(listOf(typed.trim())) } }
        QuizTypes.MATCH -> {
            // Пары собираются по очереди: левая часть, затем правая.
            Group { q.lefts.forEach { Cell("${it.mark}  ${it.text}", chevron = null); Sep(T.gutter) } }
            var left1 by remember(q.token) { mutableStateOf<String?>(null) }
            Group { q.options.forEachIndexed { i, o ->
                if (i > 0) Sep(T.gutter)
                val used = picked.firstOrNull { it.endsWith("=${o.id}") }
                Cell("${o.mark}  ${o.text}", used?.let { u -> q.lefts.firstOrNull { it.id == u.substringBefore('=') }?.mark }, chevron = null, onClick = {
                    val l = left1
                    if (l != null && used == null) { picked = picked + "$l=${o.id}"; left1 = null }
                })
            } }
            Note(CL.matchHint)
            Group { q.lefts.forEachIndexed { i, l ->
                if (i > 0) Sep(T.gutter)
                val done = picked.any { it.startsWith("${l.id}=") }
                Cell(l.text, if (left1 == l.id) "…" else null, chevron = null, onClick = { if (!done) left1 = l.id })
            } }
            Btn(CL.send, kind = BtnKind.TINT, enabled = picked.size == q.lefts.size) { onSend(picked) }
        }
        QuizTypes.ORDER -> {
            Note(CL.orderHint)
            Group { q.options.forEachIndexed { i, o ->
                if (i > 0) Sep(T.gutter)
                val pos = picked.indexOf(o.id)
                Cell(o.text, if (pos >= 0) "${pos + 1}" else null, chevron = null, onClick = { if (pos < 0) picked = picked + o.id })
            } }
            Row(horizontalArrangement = Arrangement.spacedBy(T.gap)) {
                Btn(L.cancelShort, modifier = Modifier.weight(1f), enabled = picked.isNotEmpty()) { picked = emptyList() }
                Btn(CL.send, kind = BtnKind.TINT, modifier = Modifier.weight(1f), enabled = picked.size == q.options.size) { onSend(picked) }
            }
        }
        else -> {
            Group { q.options.forEachIndexed { i, o ->
                if (i > 0) Sep(T.gutter)
                val on = o.id in picked
                Cell("${o.mark}  ${o.text}", if (on) "✓" else null, chevron = null, open = on, onClick = {
                    if (q.multiple) picked = if (on) picked - o.id else picked + o.id else onSend(listOf(o.id))
                })
            } }
            if (q.multiple) Btn(CL.send, kind = BtnKind.TINT, enabled = picked.isNotEmpty()) { onSend(picked) }
        }
    }
}

@Composable
private fun ReplyView(res: AnswerOut, onNext: () -> Unit) {
    when (res) {
        is AnswerOut.Result -> {
            val text = if (!res.revealed) CL.answerHidden else if (res.correct) CL.right else CL.wrong
            Txt(text, T.fTitle, if (res.revealed && !res.correct) P.current.red else P.current.ink, FontWeight.SemiBold, modifier = Modifier.padding(vertical = T.gutter))
            if (res.solution.isNotEmpty()) Note(res.solution.joinToString("\n"))
            if (res.explanation.isNotBlank()) Note(res.explanation)
        }
        is AnswerOut.Error -> Txt(if (res.code == "late") CL.late else CL.stale, T.fTitle, P.current.red, FontWeight.SemiBold, modifier = Modifier.padding(vertical = T.gutter))
    }
    Btn(CL.nextQ, kind = BtnKind.TINT, onClick = onNext)
}
