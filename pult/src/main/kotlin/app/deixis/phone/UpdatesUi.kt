package app.deixis.phone

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.deixis.core.ChangelogEntry
import app.deixis.core.UpdateMode
import app.deixis.core.UpdateRequest
import app.deixis.core.UpdateState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Строка состояния обновления для пульта: и для этого телефона, и для экрана в «Устройствах». */
fun updateStatus(s: UpdateState): String = when (s.phase) {
    "checking" -> L.checking
    "uptodate" -> L.uptodate
    "available" -> L.versionAvailable(s.available)
    "downloading" -> L.downloadingPct(s.available, (s.progress * 100).toInt())
    "ready" -> L.versionDownloaded(s.available)
    "installing" -> L.installingV(s.available)
    "error" -> s.error ?: L.checkFailed
    else -> if (s.settings.mode == UpdateMode.AUTO) L.autoChecked else L.manualCheck
}

/** Кнопка действия по состоянию: проверить, скачать и установить, установить. null — действие идёт. */
fun updateAction(s: UpdateState): Pair<String, String>? = when (s.phase) {
    "checking", "downloading", "installing" -> null
    "available" -> L.downloadInstall(s.available) to "install"
    "ready" -> L.installV(s.available) to "install"
    else -> L.checkUpdates to "check"
}

/** Раздел «Обновления» в настройках телефона. */
@Composable
fun UpdatesSection() {
    LicenseSettings()
    val host = LocalHost.current
    val u = host.updates
    val s by u.state.collectAsState()
    GHead(L.updates)
    if (host.updatesFromStore) {
        Note(L.playVersion)
        return
    }
    Group {
        Cell("Deixis ${s.current}", updateStatus(s), chevron = null)
    }
    Seg(listOf(L.byButton, L.automatically), if (s.settings.mode == UpdateMode.AUTO) 1 else 0, Modifier.fillMaxWidth().padding(top = T.gap, bottom = T.gap)) { i ->
        u.setSettings(s.settings.copy(mode = if (i == 1) UpdateMode.AUTO else UpdateMode.MANUAL))
    }
    if (s.notes.isNotEmpty() && s.phase in setOf("available", "downloading", "ready")) {
        Group { s.notes.take(MAX_NOTES).forEachIndexed { i, line -> if (i > 0) Sep(T.gutter); Cell(line, chevron = null) } }
    }
    updateAction(s)?.let { (label, action) ->
        Btn(label, Modifier.fillMaxWidth().padding(top = T.gap), kind = if (action == "install") BtnKind.TINT else BtnKind.PLAIN) {
            if (action == "install") u.install() else u.check()
        }
    }
    if (!host.canInstallUpdates) {
        Note(L.installPermission)
    }
    Note(
        if (s.settings.mode == UpdateMode.AUTO) L.autoNote
        else L.manualNoteUpd,
    )
}

/** Окно «Что нового» один раз после обновления. */
@Composable
fun WhatsNewSheet(entries: List<ChangelogEntry>, ui: Ui) {
    entries.forEach { e ->
        GHead(L.versionN(e.version))
        Group { e.lines.forEachIndexed { i, line -> if (i > 0) Sep(T.gutter); Cell(line, chevron = null) } }
    }
    Btn(L.gotIt, Modifier.fillMaxWidth().padding(top = T.gutter), kind = BtnKind.TINT) { ui.close() }
}

/**
 * При запуске: «Что нового» после обновления; в режиме «Автоматически» — установка скачанной версии,
 * когда в зале ничего не показывается (окно установки — на телефоне, не в зале).
 */
@Composable
fun UpdatesEffects(c: Controller, ui: Ui) {
    val app = LocalHost.current
    LaunchedEffect(Unit) {
        val news = app.takeWhatsNew()
        if (news.isNotEmpty()) ui.sheet(L.whatsNew) { WhatsNewSheet(news, ui) }
    }
    val s by app.updates.state.collectAsState()
    val live by c.live.collectAsState()
    // Сайт учебника: версия на устройстве и проверка «есть ли новее» только на Wi-Fi, без загрузки.
    LaunchedEffect(Unit) {
        val site = app.textbookSite ?: return@LaunchedEffect
        TextbookSiteStatus.version = site.version()
        if (!app.platform.metered) TextbookSiteStatus.newer = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { site.hasNewer() }
    }
    LaunchedEffect(s.phase, live) {
        // Один раз на версию: если оператор отменил окно установки, не спрашивать снова до кнопки.
        if (s.phase == "ready" && s.settings.mode == UpdateMode.AUTO && live == null && app.autoInstallTried != s.available) {
            app.autoInstallTried = s.available
            app.updates.install()
        }
    }
}

private const val MAX_NOTES = 8

/** Обновление экрана в сети с пульта: у ТВ и компьютера в зале своих настроек на экране нет. */
@Composable
fun ScreenUpdateSheet(c: Controller, t: Target) {
    var s by remember { mutableStateOf<UpdateState?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(t.id) {
        while (true) {
            s = c.screenUpdate(t)
            loaded = true
            delay(if (s?.phase in setOf("checking", "downloading", "installing")) 1_000L else 4_000L)
        }
    }
    fun send(req: UpdateRequest) { scope.launch { c.screenUpdate(t, req)?.let { s = it } } }
    ScreenIdentity(c, t)
    ScreenPower(c, t)
    ScreenAccess(c, t)
    ScreenStorage(c, t)
    ScreenAudioOut(c, t)
    ScreenLibrary(c, t)
    ScreenInputs(c, t)
    DevToolsEntry(c, t)
    val st = s
    if (st == null) {
        Note(if (loaded) L.screenNoUpdate else L.linkToScreen)
        return
    }
    GHead(L.screenUpdates)
    Group { Cell("Deixis ${st.current}", updateStatus(st), chevron = null) }
    Seg(listOf(L.byButton, L.automatically), if (st.settings.mode == UpdateMode.AUTO) 1 else 0, Modifier.fillMaxWidth().padding(top = T.gap, bottom = T.gap)) { i ->
        send(UpdateRequest("settings", mode = if (i == 1) UpdateMode.AUTO else UpdateMode.MANUAL))
    }
    if (st.notes.isNotEmpty() && st.phase in setOf("available", "downloading", "ready")) {
        Group { st.notes.take(MAX_NOTES).forEachIndexed { i, line -> if (i > 0) Sep(T.gutter); Cell(line, chevron = null) } }
    }
    updateAction(st)?.let { (label, action) ->
        Btn(label, Modifier.fillMaxWidth().padding(top = T.gap), kind = if (action == "install") BtnKind.TINT else BtnKind.PLAIN) { send(UpdateRequest(action)) }
    }
    Note(L.screenUpdateNote)
}

/**
 * Библиотека компьютера на этом телефоне: песни, тексты, Писание и сетлисты компьютера отдельным профилем.
 * Только у компьютера (не ТВ и не телефона): у них своей библиотеки нет.
 */
@Composable
fun ScreenLibrary(c: Controller, t: Target) {
    if (!t.platform.startsWith("desktop")) return
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Boolean?>(null) }
    var pushed by remember { mutableStateOf<Boolean?>(null) }
    GHead(L.computerLibrary)
    Group {
        Cell(L.computerLibraryTake, L.computerLibrarySub, chevron = null) {
            Pill(L.computerLibraryTakeBtn, tint = true) {
                if (!busy) scope.launch {
                    busy = true
                    try { result = c.importComputerLibrary(t) } finally { busy = false }
                }
            }
        }
    }
    Group {
        Cell(L.computerLibraryMerge, L.computerLibraryMergeSub, chevron = null) {
            Pill(L.computerLibraryMergeBtn) {
                if (!busy) scope.launch {
                    busy = true
                    try { result = c.mergeComputerLibrary(t) } finally { busy = false }
                }
            }
        }
    }
    Group {
        Cell(L.computerLibraryPush, L.computerLibraryPushSub, chevron = null) {
            Pill(L.computerLibraryPushBtn) {
                if (!busy) scope.launch {
                    busy = true
                    try { pushed = c.pushLibraryToComputer(t) } finally { busy = false }
                }
            }
        }
    }
    when (pushed) {
        true -> Note(L.computerLibraryPushDone)
        false -> Note(L.computerLibraryPushFail)
        null -> Unit
    }
    when (result) {
        true -> Note(L.computerLibraryDone)
        false -> Note(L.computerLibraryFail)
        null -> Note(L.computerLibraryNote)
    }
}

/**
 * Входы экрана — откуда ещё картинка приходит на него, кроме пультов: монитор или окно программы компьютера,
 * виртуальный экран, AirPlay. Есть только у компьютера (и AirPlay — у ТВ); у остальных блок пустой.
 */
@Composable
fun ScreenInputs(c: Controller, t: Target) {
    val scope = rememberCoroutineScope()
    val ui = LocalUi.current
    // Экран компьютера: какой монитор, окно или виртуальный экран транслировать.
    var cap by remember { mutableStateOf<app.deixis.core.CaptureState?>(null) }
    // Пока экран выполняет выбор (создание виртуального экрана ждёт окна прав Windows), кнопки не жмутся повторно.
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(t.id) { while (true) { cap = c.screenCapture(t); delay(5_000) } }
    cap?.let { st ->
        GHead(L.capTitle)
        Group {
            st.sources.forEachIndexed { i, src ->
                if (i > 0) Sep(T.gutter)
                val on = st.active == src.id
                val sub = "${src.width}×${src.height}" + when {
                    on -> " · ${L.capLive}"
                    src.hall -> " · ${L.capHall}"
                    else -> ""
                }
                Cell(src.name, sub, kind = if (src.kind == app.deixis.core.CaptureSource.WINDOW) "file" else "show", chevron = null) {
                    Pill(if (on) L.capStop else if (src.kind == app.deixis.core.CaptureSource.NEW_VIRTUAL) L.capCreate else L.capStart, tint = !on) {
                        if (!busy) scope.launch {
                            busy = true
                            try { c.screenCapture(t, if (on) "" else src.id)?.let { cap = it } } finally { busy = false }
                        }
                    }
                }
            }
            if (st.sources.any { it.kind == app.deixis.core.CaptureSource.VIRTUAL }) {
                Sep(T.gutter)
                Cell(L.capVirtualRemove, chevron = null, onClick = { scope.launch { c.screenCapture(t, app.deixis.core.CaptureSource.ID_REMOVE_VIRTUAL)?.let { cap = it } } })
            }
        }
        st.error?.let { Note(it) }
        st.note?.let { Note(it) }
        Note(L.capNote)
    }
    var airPlay by remember { mutableStateOf<app.deixis.core.airplay.AirPlayState?>(null) }
    LaunchedEffect(t.id) { airPlay = c.screenAirPlayState(t) }
    airPlay?.let { st ->
        // Запись: включение и режим одним запросом; при отказе остаётся прежнее и показывается сообщение.
        fun send(req: app.deixis.core.airplay.AirPlayState) = scope.launch {
            val got = c.screenAirPlayState(t, req)
            if (got == null) ui.toast(L.failedShort) else airPlay = got
        }
        val modes = listOf("ask", "open", "password")
        GHead("AirPlay")
        Group { SwitchRow(L.airPlayReceive, st.enabled) { v -> send(st.copy(enabled = v, password = null)) } }
        Note(L.airPlayNote)
        GHead(L.airPlayAccess)
        Seg(listOf(L.airPlayAccessAsk, L.airPlayAccessOpen, L.airPlayAccessPassword), modes.indexOf(st.access).coerceAtLeast(0), Modifier.fillMaxWidth()) { i ->
            if (modes[i] != (st.access ?: "ask")) send(st.copy(access = modes[i], password = null))
        }
        Note(L.airPlayAccessNote(st.access))
        if (st.access == "password") {
            var pass by remember(st.password) { mutableStateOf(st.password.orEmpty()) }
            val valid = app.deixis.core.airplay.validPassword(pass)
            Field(pass, L.airPlayPassword, keyboard = androidx.compose.ui.text.input.KeyboardType.NumberPassword) { v -> if (v.length <= 4 && v.all { it in '0'..'9' }) pass = v }
            Spacer(Modifier.height(T.gapS))
            Btn(L.save, Modifier.fillMaxWidth(), icon = "check", kind = BtnKind.TINT, enabled = valid && pass != st.password) { send(st.copy(password = pass)) }
        }
    }
    // Слабый экран (проектор, дешёвый бокс): фоны идут готовым видео. Считает компьютер, поэтому переключатель только у него.
    if (c.platform.sceneVideo != null) {
        var weak by remember(t.id) { mutableStateOf(c.isWeak(t)) }
        GHead(L.weakTitle)
        Group { SwitchRow(L.weakScreen, weak, L.weakScreenSub) { v -> weak = v; c.setWeak(t, v) } }
        Note(L.weakNote)
    }
}

/** Имя и значок устройства: проектор, телевизор, компьютер, телефон. Хранится у этого пульта. */
@Composable
fun ScreenIdentity(c: Controller, t: Target) {
    val st by c.settings.collectAsState()
    var name by remember(t.id) { mutableStateOf(st.deviceNames[t.id].orEmpty()) }
    val icons = listOf(null to L.iconAuto, "proj" to L.iconProjector, "tv" to L.iconTv, "laptop" to L.iconComputer, "phone" to L.iconPhone)
    GHead(L.deviceNameIcon)
    Field(name, c.nameOf(t, null)) { v -> name = v; c.setDevice(t, v, st.deviceIcons[t.id]) }
    Seg(icons.map { it.second }, icons.indexOfFirst { it.first == st.deviceIcons[t.id] }.coerceAtLeast(0), Modifier.fillMaxWidth().padding(top = T.gapS), scroll = true) { i ->
        c.setDevice(t, name, icons[i].first)
    }
    Note(L.deviceNameNote)
}

/** Выходы компьютера: на каких мониторах зал и в какой раскладке («Зал», «Сцена», «Титры», «Хромакей»). */
@Composable
fun ScreenOutputs(c: Controller, t: Target) {
    val scope = rememberCoroutineScope()
    var st by remember { mutableStateOf<app.deixis.core.OutputsState?>(null) }
    LaunchedEffect(t.id) { while (true) { st = c.screenOutputs(t); delay(4_000) } }
    val o = st ?: return
    GHead(L.monitors)
    Group {
        o.monitors.forEachIndexed { i, m ->
            if (i > 0) Sep(T.gutter)
            Column {
                SwitchRow(m.name, m.enabled, "${m.width}×${m.height}" + if (m.primary) " · ${L.primaryMonitor}" else "") { v ->
                    scope.launch { c.screenOutputs(t, app.deixis.core.MonitorRequest(m.id, v, m.layout))?.let { st = it } }
                }
                if (m.enabled) {
                    val layouts = app.deixis.core.OutputLayout.entries
                    Seg(layouts.map { L.layoutName(it) }, layouts.indexOf(m.layout), Modifier.fillMaxWidth().padding(start = T.gutter, end = T.gutter, bottom = T.gapS)) { k ->
                        scope.launch { c.screenOutputs(t, app.deixis.core.MonitorRequest(m.id, true, layouts[k]))?.let { st = it } }
                    }
                    if (m.layout == app.deixis.core.OutputLayout.OVERLAY) {
                        fun dim(v: Int) = scope.launch {
                            c.screenOutputs(t, app.deixis.core.MonitorRequest(m.id, true, m.layout, v.coerceIn(0, 100)))?.let { st = it }
                        }
                        Cell(L.overlayDim, L.overlayDimSub, chevron = null) {
                            Stepper("${m.dim} %", onMinus = { dim(m.dim - T.dimStep) }, onPlus = { dim(m.dim + T.dimStep) })
                        }
                    }
                }
            }
        }
    }
    Note(L.layoutsNote)
}

/** Новая версия есть, скачивается или ждёт установки — по нему красная точка на шестерёнке и полоса на главном. */
fun updatePending(s: UpdateState): Boolean = s.phase in setOf("available", "downloading", "ready", "installing")

/**
 * Полоса обновления на главном (по образцу Melete): «Доступна версия X — Потом / Скачать и установить», ход скачивания,
 * «Готово — Установить». «Потом» убирает полосу до следующей версии. Не показывается, если приложение из магазина.
 */
@Composable
fun UpdateBar() {
    val host = LocalHost.current
    if (host.updatesFromStore) return
    val u = host.updates
    val s by u.state.collectAsState()
    var skipped by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    if (!updatePending(s) || (s.phase == "available" && skipped == s.available)) return
    val p = P.current
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().padding(horizontal = T.gutter, vertical = T.gapS)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(T.rBtn)).background(p.tint.copy(alpha = T.devFill)).padding(start = T.gap, end = T.gapS, top = T.gapS, bottom = T.gapS),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(T.gapS),
    ) {
        Txt(updateStatus(s), T.fSub, modifier = Modifier.weight(1f), lines = 2)
        if (s.phase == "available") Pill(L.updLater, label = L.updLater) { skipped = s.available }
        updateAction(s)?.takeIf { it.second == "install" }?.let { (label, _) -> Pill(label, tint = true, label = label) { u.install() } }
    }
}
