package app.deixis.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import app.deixis.core.License
import app.deixis.core.LicenseBus
import app.deixis.core.LicenseClaims
import app.deixis.core.LicenseCommand
import app.deixis.core.LicenseStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Лицензия версий Education, Teacher и Student (код — [License], решение — docs/dev/CLASSROOM.md).
 * Хранится в маленьком хранилище пульта; проверяется без сети. Команды от Deixis Dev (продление, отзыв) приходят по [LicenseBus].
 */
class LicenseGate(private val prefs: Prefs, private val editionId: String, private val clock: () -> Long = System::currentTimeMillis) {
    private val _status = MutableStateFlow(compute())
    val status: StateFlow<LicenseStatus> = _status

    private fun firstRun(): Long {
        val v = prefs.getLong("firstRun", 0L)
        if (v > 0) return v
        val now = clock()
        prefs.edit { putLong("firstRun", now) }
        return now
    }

    private fun revoked(): Set<String> = prefs.getStringSet("revoked", emptySet()) ?: emptySet()

    private fun compute(): LicenseStatus = License.status(editionId, prefs.getString("token", null), revoked(), firstRun(), clock())

    /** Пересчитать (время идёт). */
    fun refresh() { _status.value = compute() }

    /** Ввод кода оператором или команда от Dev. Возвращает итог; негодный код не сохраняется. */
    fun install(token: String): LicenseStatus {
        val s = License.status(editionId, token, revoked(), firstRun(), clock())
        if (s is LicenseStatus.Valid) prefs.edit { putString("token", token.filter { !it.isWhitespace() }) }
        _status.value = if (s is LicenseStatus.Valid) s else compute().let { if (it.allowed || prefs.getString("token", null) != null) it else s }
        return s
    }

    fun revoke(id: String) {
        prefs.edit { putStringSet("revoked", revoked() + id) }
        refresh()
    }

    fun handle(cmd: LicenseCommand) = when (cmd) { is LicenseCommand.Install -> { install(cmd.token); Unit }; is LicenseCommand.Revoke -> revoke(cmd.id) }
}

/** Лицензия этого запуска программы (одна на процесс): её видят и настройки. */
object LicenseHolder { @Volatile var gate: LicenseGate? = null }

// i18n:off
private fun day(ms: Long) = SimpleDateFormat("d.MM.yyyy", Locale.getDefault()).format(Date(ms))

private fun describe(s: LicenseStatus): String = when (s) {
    is LicenseStatus.Valid -> "Лицензия: ${s.claims.org}, до ${day(s.claims.expires)} (дней: ${s.daysLeft})"
    is LicenseStatus.Trial -> "Пробный срок: дней ${s.daysLeft}"
    is LicenseStatus.Expired -> "Срок лицензии (${s.claims.org}) вышел ${day(s.claims.expires)}"
    is LicenseStatus.Revoked -> "Лицензия (${s.claims.org}) отозвана"
    LicenseStatus.Missing -> "Лицензии нет, пробный срок вышел"
    is LicenseStatus.Invalid -> s.reason
}

/** Слежение за лицензией: раз в минуту пересчитывает срок, исполняет команды Dev. Живёт, пока открыт пульт. */
@Composable
fun LicenseEffects(gate: LicenseGate) {
    LaunchedEffect(gate) {
        launch { LicenseBus.commands.collect { gate.handle(it) } }
        while (true) { delay(60_000L); gate.refresh() }
    }
}

/** Полоса сверху: пробный срок или лицензия скоро кончится (14 дней и меньше). */
@Composable
fun LicenseBar(gate: LicenseGate) {
    val s by gate.status.collectAsState()
    val text = when {
        s is LicenseStatus.Trial -> describe(s)
        s is LicenseStatus.Valid && (s as LicenseStatus.Valid).daysLeft <= 14 -> "Лицензия кончается: дней ${(s as LicenseStatus.Valid).daysLeft}. Продление — у поставщика"
        else -> return
    }
    Box(Modifier.fillMaxWidth().background(P.current.fill).padding(horizontal = T.gutter, vertical = T.gapS)) { Txt(text, T.fSub, P.current.l2) }
}

/** Экран-стена: пока лицензии нет или она кончилась, программа не работает — только ввод кода. */
@Composable
fun LicenseWall(gate: LicenseGate, name: String) {
    val s by gate.status.collectAsState()
    if (s.allowed) return
    val p = P.current
    var code by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize().background(p.bg).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(T.gutter), verticalArrangement = Arrangement.Center) {
            Txt(name, T.fTitle, p.ink)
            Txt(describe(s), T.fBody, p.l2, modifier = Modifier.padding(top = T.gapS, bottom = T.gap))
            Field(code, "Код лицензии", single = false, minHeight = T.btn * 2) { code = it.take(1500) }
            Btn("Применить", kind = BtnKind.TINT, modifier = Modifier.padding(top = T.gapS)) {
                val r = gate.install(code)
                msg = if (r is LicenseStatus.Valid) null else describe(r)
            }
            msg?.let { Note(it) }
            Note("Коды выдаёт поставщик программы. Данные на устройстве не затронуты: после ввода кода всё снова доступно.")
        }
    }
}

/** Сведения о лицензии в настройках (Education/Teacher/Student). */
@Composable
fun LicenseSettings() {
    val gate = LicenseHolder.gate ?: return
    val s by gate.status.collectAsState()
    var code by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    GHead("Лицензия")
    Group { Cell(describe(s), null, kind = "info") }
    Field(code, "Новый код лицензии", single = false, minHeight = T.btn * 2) { code = it.take(1500) }
    Btn("Применить код", modifier = Modifier.padding(top = T.gapS)) {
        val r = gate.install(code)
        msg = if (r is LicenseStatus.Valid) "Принято: ${describe(r)}" else describe(r)
        if (r is LicenseStatus.Valid) code = ""
    }
    msg?.let { Note(it) }
}

/** Deixis Dev: выдача кодов лицензий и их отзыв на подключённом экране. Закрытый ключ хранится только здесь. */
@Composable
fun LicenseIssueSheet(c: Controller, t: Target?) {
    val ui = LocalUi.current
    val prefs = remember { c.platform.prefs("license-dev") }
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(prefs.getString("priv", "") ?: "") }
    var org by remember { mutableStateOf("") }
    var ed by remember { mutableStateOf(0) }
    var days by remember { mutableStateOf(1) }
    var token by remember { mutableStateOf("") }
    var lastId by remember { mutableStateOf(prefs.getString("lastId", "") ?: "") }
    val editions = listOf("education", "teacher", "student", "all")
    val dayOpts = listOf(30, 90, 180, 365)
    GHead("Ключ автора")
    if (key.isBlank()) {
        Field("", "Закрытый ключ (вставить один раз)", single = false, minHeight = T.btn * 2) { key = it.filter { ch -> !ch.isWhitespace() }.take(400) }
        Btn("Сохранить ключ", modifier = Modifier.padding(top = T.gapS)) { prefs.edit { putString("priv", key) }; ui.toast("Ключ сохранён") }
    } else {
        Note("Ключ сохранён на этом устройстве.")
        Btn("Стереть ключ") { prefs.edit { remove("priv") }; key = "" }
    }
    GHead("Выдать лицензию")
    Field(org, "Кому (учебный центр)") { org = it.take(80) }
    Seg(listOf("Education", "Teacher", "Student", "Все"), ed, Modifier.fillMaxWidth().padding(top = T.gapS)) { ed = it }
    Seg(dayOpts.map { "$it дн." }, days, Modifier.fillMaxWidth().padding(top = T.gapS)) { days = it }
    Btn("Выдать код", kind = BtnKind.TINT, enabled = key.isNotBlank() && org.isNotBlank(), modifier = Modifier.padding(top = T.gapS)) {
        runCatching {
            val now = System.currentTimeMillis()
            val id = UUID.randomUUID().toString().take(8)
            token = License.issue(LicenseClaims(id, org.trim(), editions[ed], now, now + dayOpts[days] * License.DAY_MS), key)
            lastId = id
            prefs.edit { putString("lastId", id) }
            c.platform.copyText(token)
            ui.toast("Код скопирован")
        }.onFailure { ui.toast("Ключ не подошёл") }
    }
    if (token.isNotBlank()) {
        Note("Номер лицензии: $lastId. Код скопирован; отправьте его учебному центру.")
        t?.let { tg ->
            Btn("Продлить на подключённом экране") { scope.launch { ui.toast(if (withContext(Dispatchers.IO) { c.clientOf(tg)?.licenseInstall(token) } == true) "Экран принял" else "Экран не принял") } }
        }
    }
    GHead("Отозвать")
    var revokeId by remember { mutableStateOf(lastId) }
    Field(revokeId, "Номер лицензии") { revokeId = it.trim().take(64) }
    t?.let { tg ->
        Btn("Отозвать на подключённом экране", modifier = Modifier.padding(top = T.gapS), enabled = revokeId.isNotBlank()) {
            scope.launch { ui.toast(if (withContext(Dispatchers.IO) { c.clientOf(tg)?.licenseRevoke(revokeId) } == true) "Отозвано" else "Экран не принял") }
        }
    } ?: Note("Подключите экран, чтобы отозвать лицензию досрочно. Без подключения лицензия кончится в свой срок.")
}
// i18n:on

// i18n:off
/** Deixis Dev: учебник «Интерактивный русский» с GitHub одной кнопкой (версия сверяется, новая скачивается и ставится в библиотеку). */
@Composable
fun TextbookSyncSheet(c: Controller) {
    val ui = LocalUi.current
    val prefs = remember { c.platform.prefs("textbook-sync") }
    val scope = rememberCoroutineScope()
    var have by remember { mutableStateOf(prefs.getString("version", "") ?: "") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Note("Учебник «Интерактивный русский» берётся с GitHub (сайт учебника, без ответов к упражнениям). Сеть — только по этой кнопке.")
    Group { Cell("На этом устройстве", if (have.isBlank()) "ещё не загружен" else "версия $have", chevron = null, kind = "info") }
    Btn(if (busy) "Идёт загрузка…" else "Проверить и обновить", kind = BtnKind.TINT, enabled = !busy, modifier = Modifier.padding(top = T.gapS)) {
        busy = true
        status = "Проверка версии…"
        scope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val meta = app.deixis.core.book.BookSync.remote()
                    if (meta.version == have && c.books.list.value.isNotEmpty()) return@withContext "Уже последняя версия ($have)"
                    status = "Загрузка учебника…"
                    val text = app.deixis.core.book.BookSync.fetch(java.io.File(c.platform.cacheDir, "textbook.part")) { n -> status = "Загружено ${n / 1_048_576} МБ" }
                    val (id, report) = c.books.import(text)
                    if (id == null) "Файл учебника не прошёл проверку: ${report.errors.size} ошибок"
                    else { prefs.edit { putString("version", meta.version) }; have = meta.version; "Готово: версия ${meta.version}" }
                }
            }.getOrElse { "Не вышло: ${it.message ?: "нет связи"}" }
            status = r
            busy = false
            ui.toast(r)
        }
    }
    if (status.isNotBlank()) Note(status)
}
// i18n:on
