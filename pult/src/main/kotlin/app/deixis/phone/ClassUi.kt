package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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

/** Строки «Класса»: русский, узбекский латиницей, английский; без «ты» и «вы». */
private object CL {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) { Lang.RU -> ru; Lang.UZ -> uz; Lang.EN -> en }

    // i18n:off
    val teacher get() = t("Класс", "Sinf", "Class")
    val open get() = t("Открыть класс", "Sinfni ochish", "Open class")
    val closeClass get() = t("Закрыть класс", "Sinfni yopish", "Close class")
    val code get() = t("Код", "Kod", "Code")
    val address get() = t("Адрес", "Manzil", "Address")
    val openNote get() = t("Ученики входят по адресу и коду. Сеть открыта, пока класс не закрыт.", "O‘quvchilar manzil va kod orqali kiradi. Sinf yopilguncha tarmoq ochiq.", "Students join by address and code. The network stays open until the class is closed.")
    val anticheat get() = t("Античит", "Antichit", "Anti-cheat")
    val shuffleQ get() = t("Свой порядок вопросов у каждого", "Har kimda savollar tartibi o‘zgacha", "Own question order for each student")
    val shuffleO get() = t("Свой порядок вариантов у каждого", "Har kimda variantlar tartibi o‘zgacha", "Own answer order for each student")
    val shuffleNote get() = t("Срок, одноразовый токен и журнал работают всегда. Ученик видит только факт перемешивания.", "Muddat, bir martalik token va jurnal doim ishlaydi. O‘quvchi faqat aralashtirilganini ko‘radi.", "The time limit, one-time token and log always work. Students only see that answers are shuffled.")
    val book get() = t("Учебник для чтения в браузере", "Brauzerda o‘qish uchun darslik", "Textbook to read in the browser")
    val webNote get() = t("iPhone: открыть в Safari адрес класса с /class", "iPhone: Safari’da sinf manzilini /class bilan ochish", "iPhone: open the class address with /class in Safari")
    val lessons get() = t("Выдать урок", "Dars berish", "Give a lesson")
    val noLessons get() = t("Нет уроков для раздачи: в урок нужны вопросы с вариантами или вводом.", "Berish uchun dars yo‘q: darsda variantli yoki kiritiladigan savollar kerak.", "No lessons to give: a lesson needs choice or input questions.")
    val students get() = t("Ученики", "O‘quvchilar", "Students")
    val noStudents get() = t("Пока никого", "Hozircha hech kim yo‘q", "Nobody yet")
    val endTask get() = t("Закончить задание", "Topshiriqni tugatish", "End task")
    val journal get() = t("Журнал", "Jurnal", "Log")
    val noEvents get() = t("Событий нет", "Voqealar yo‘q", "No events")
    val average get() = t("Средний результат", "O‘rtacha natija", "Average result")
    fun finished(n: Int, of: Int) = t("Закончили: $n из $of", "Tugatdi: $n / $of", "Finished: $n of $of")
    fun attempts(n: Int) = t("попыток: $n", "urinish: $n", "attempts: $n")
    fun leftApp(n: Int) = t("выходов из приложения: $n", "ilovadan chiqish: $n", "left the app: $n")
    val flagged get() = t("Стоит взглянуть в журнал", "Jurnalga qarash kerak", "Worth a look in the log")
    fun event(e: ClassEvent): String = when (e.kind) {
        ClassEventKind.JOINED -> t("вошёл", "kirdi", "joined")
        ClassEventKind.REJOINED -> t("вошёл заново: новая попытка", "qayta kirdi: yangi urinish", "re-entered: new attempt")
        ClassEventKind.RESUMED -> t("вернулся, попытка продолжена", "qaytdi, urinish davom etdi", "came back, attempt resumed")
        ClassEventKind.NAME_TAKEN -> t("пытался занять чужое имя", "birovning ismini olmoqchi bo‘ldi", "tried to take another name")
        ClassEventKind.RENAME_IGNORED -> t("пытался сменить имя", "ismini almashtirmoqchi bo‘ldi", "tried to change the name")
        ClassEventKind.BAD_CODE -> t("неверный код", "noto‘g‘ri kod", "wrong code")
        ClassEventKind.TASK_ASSIGNED -> t("задание выдано", "topshiriq berildi", "task given")
        ClassEventKind.QUESTION_ISSUED -> t("вопрос ${e.questionIndex + 1} показан", "${e.questionIndex + 1}-savol ko‘rsatildi", "question ${e.questionIndex + 1} shown")
        ClassEventKind.ANSWERED -> t("ответил на ${e.questionIndex + 1} (${e.detail})", "${e.questionIndex + 1}-savolga javob berdi (${e.detail})", "answered ${e.questionIndex + 1} (${e.detail})")
        ClassEventKind.TIMEOUT -> t("не успел на ${e.questionIndex + 1}", "${e.questionIndex + 1}-savolga ulgurmadi", "ran out of time on ${e.questionIndex + 1}")
        ClassEventKind.LATE_ANSWER -> t("ответ после срока на ${e.questionIndex + 1}", "${e.questionIndex + 1}-savolga muddatdan keyin javob", "late answer on ${e.questionIndex + 1}")
        ClassEventKind.STALE_TOKEN -> t("ответ со старым токеном", "eski tokenli javob", "answer with a stale token")
        ClassEventKind.BAD_ANSWER -> t("неверный формат ответа", "javob formati noto‘g‘ri", "malformed answer")
        ClassEventKind.LEFT_APP -> if (e.duringQuestion) t("вышел из приложения во время вопроса", "savol vaqtida ilovadan chiqdi", "left the app during a question") else t("вышел из приложения", "ilovadan chiqdi", "left the app")
        ClassEventKind.RETURNED -> t("вернулся в приложение", "ilovaga qaytdi", "returned to the app")
        ClassEventKind.ABANDONED -> t("попытка закрыта", "urinish yopildi", "attempt closed")
        ClassEventKind.RENAMED -> t("учитель сменил ник (было: ${e.detail})", "o‘qituvchi nikni almashtirdi (avval: ${e.detail})", "teacher changed the nick (was: ${e.detail})")
        ClassEventKind.KICKED -> if (e.detail.isEmpty()) t("исключён из класса", "sinfdan chiqarildi", "removed from the class") else t("вход закрыт: исключён", "kirish yopiq: chiqarilgan", "entry refused: removed")
        ClassEventKind.ALLOWED -> t("вход снова открыт", "kirish yana ochildi", "entry reopened")
        ClassEventKind.NAMES_LOCKED -> if (e.detail == "true") t("смена ников закрыта", "nikni almashtirish yopildi", "nick changes locked") else t("смена ников открыта", "nikni almashtirish ochildi", "nick changes unlocked")
    }

    val nickByTeacher get() = t("ник задан учителем", "nikni o‘qituvchi bergan", "nick set by teacher")
    val nick get() = t("Ник", "Nik", "Nick")
    val save get() = t("Сохранить", "Saqlash", "Save")
    val kick get() = t("Исключить", "Chiqarish", "Remove")
    val allow get() = t("Вернуть", "Qaytarish", "Allow back")
    val kickedMark get() = t("исключён", "chiqarilgan", "removed")
    val lockNames get() = t("Закрыть смену ников ученикам", "O‘quvchilarga nikni almashtirishni yopish", "Lock nick changes for students")
    val unlockNames get() = t("Открыть смену ников ученикам", "O‘quvchilarga nikni almashtirishni ochish", "Unlock nick changes for students")
    val nickRejected get() = t("Ник: от 1 до 24 знаков, без управляющих", "Nik: 1–24 belgi, boshqaruv belgilarisiz", "Nick: 1 to 24 characters, no control characters")
    val kickedJoin get() = t("Учитель закрыл вход с этого устройства", "O‘qituvchi bu qurilmadan kirishni yopgan", "The teacher closed entry from this device")
    val removedNow get() = t("Исключён из класса", "Sinfdan chiqarildi", "Removed from the class")

    val join get() = t("Войти в класс", "Sinfga kirish", "Join class")
    val name get() = t("Имя", "Ism", "Name")
    val addressHint get() = t("Адрес учителя", "O‘qituvchi manzili", "Teacher address")
    val found get() = t("Найдено в сети", "Tarmoqda topildi", "Found on the network")
    val wrongCode get() = t("Неверный код", "Noto‘g‘ri kod", "Wrong code")
    val locked get() = t("Слишком много попыток. Подождать минуту.", "Urinishlar juda ko‘p. Bir daqiqa kutish kerak.", "Too many tries. Wait a minute.")
    val nameTaken get() = t("Такое имя уже занято", "Bu ism band", "That name is taken")
    val full get() = t("Класс заполнен", "Sinf to‘la", "The class is full")
    val closed get() = t("Класс закрыт", "Sinf yopilgan", "The class is closed")
    val noNet get() = t("Нет связи с учителем", "O‘qituvchi bilan aloqa yo‘q", "No connection to the teacher")
    val waiting get() = t("Ждём задание от учителя", "O‘qituvchidan topshiriq kutilmoqda", "Waiting for the teacher")
    val send get() = t("Ответить", "Javob berish", "Answer")
    val nextQ get() = t("Дальше", "Keyingisi", "Next")
    val right get() = t("Верно", "To‘g‘ri", "Correct")
    val wrong get() = t("Неверно", "Noto‘g‘ri", "Incorrect")
    val late get() = t("Время вышло", "Vaqt tugadi", "Time is up")
    val stale get() = t("Ответ не принят", "Javob qabul qilinmadi", "Answer not accepted")
    val answerHidden get() = t("Ответ принят", "Javob qabul qilindi", "Answer accepted")
    val typeAnswer get() = t("Ответ", "Javob", "Answer")
    val fillHint get() = t("Слова по порядку, через запятую", "So‘zlar tartibda, vergul bilan", "Words in order, comma-separated")
    val matchHint get() = t("Каждой букве — цифра: A1, B2…", "Har bir harfga raqam: A1, B2…", "A letter for each number: A1, B2…")
    val orderHint get() = t("Порядок: нажимать варианты по очереди", "Tartib: variantlarni navbat bilan bosish", "Order: tap the options in turn")
    fun attemptLabel(n: Int) = t("Попытка $n", "$n-urinish", "Attempt $n")
    fun question(i: Int, n: Int) = t("Вопрос ${i + 1} из $n", "${i + 1}-savol, jami $n", "Question ${i + 1} of $n")
    fun seconds(ms: Long) = t("${(ms + 999) / 1000} с", "${(ms + 999) / 1000} s", "${(ms + 999) / 1000} s")
    fun result(percent: Int, earned: Int, max: Int) = t("Результат: $percent % ($earned из $max)", "Natija: $percent % ($earned / $max)", "Result: $percent % ($earned of $max)")
    val passed get() = t("Зачтено", "Qabul qilindi", "Passed")
    val failed get() = t("Не зачтено", "Qabul qilinmadi", "Not passed")
    fun attemptsLeft(n: Int) = t("Осталось попыток: $n", "Qolgan urinishlar: $n", "Attempts left: $n")
    val rejoin get() = t("Пройти заново", "Qayta o‘tish", "Try again")
    val leave get() = t("Выйти", "Chiqish", "Leave")
    // i18n:on
}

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

@Composable
fun ClassTeacherScreen(c: Controller) {
    val m = remember { TeacherModel(c) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { m.close() } }
    LaunchedEffect(m.session) { while (m.session != null) { m.refresh(); delay(POLL_MS) } }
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
