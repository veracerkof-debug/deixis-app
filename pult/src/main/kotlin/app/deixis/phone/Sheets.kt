package app.deixis.phone

import kotlinx.coroutines.launch
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import app.deixis.core.LogoStyle
import app.deixis.core.Mode

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.deixis.core.qrMatrix
import java.time.LocalDate

/** Действия, которым нужен системный экран: выбор файлов, разрешение на трансляцию. */
class Acts(
    val pick: (mimes: Array<String>, presentation: Boolean, then: (LibItem) -> Unit) -> Unit,
    val share: (LargeFile?) -> Unit,
    val addBible: () -> Unit,
    val holyrics: () -> Unit,
)

val LocalActs = staticCompositionLocalOf<Acts> { error("Acts") }

// rememberActs(c, ui) — у каждой платформы свой: выбор файлов и трансляция экрана идут через систему.

// ——— Подключить ———

/**
 * Короткая подсказка, почему список экранов пуст ([app.deixis.core.Discovery.hint]: нет Wi-Fi, VPN, мобильные данные, изоляция клиентов,
 * экран в другой сети), и при возможности кнопка «Моя точка доступа». Появляется, когда поиск уже несколько секунд ничего не находит;
 * сеть — только по действию оператора: подсказка читает уже идущий поиск и сама ничего не опрашивает.
 */
@Composable
fun SearchHintNote(ui: Ui, withHotspot: Boolean) {
    val hint by app.deixis.core.Discovery.hint.collectAsState()
    val text = when (hint) {
        app.deixis.core.Discovery.SearchHint.NO_NET -> L.hintNoNet
        app.deixis.core.Discovery.SearchHint.VPN -> L.hintVpn
        app.deixis.core.Discovery.SearchHint.MOBILE -> L.hintMobile
        app.deixis.core.Discovery.SearchHint.ISOLATION -> L.hintIsolation
        app.deixis.core.Discovery.SearchHint.OTHER_SUBNET -> L.hintOtherSubnet
        app.deixis.core.Discovery.SearchHint.NONE -> null
    } ?: return
    Note(text)
    if (withHotspot) LocalHost.current.platform.hotspot?.let { hs -> Group { HotspotCell(hs, ui) } }
}

@Composable
fun ConnectSheet(c: Controller, ui: Ui) {
    androidx.compose.runtime.DisposableEffect(Unit) { c.searching(true); onDispose { c.searching(false) } }
    val targets by c.targets.collectAsState()
    val outputs by c.outputs.collectAsState()
    val host = LocalHost.current
    GHead(L.connectedState)
    Group {
        if (outputs.isEmpty()) Cell(L.noScreenYet, chevron = null)
        outputs.forEachIndexed { i, o ->
            if (i > 0) Sep()
            OutputCell(c, o)
        }
    }
    val free = targets.filter { t -> outputs.none { c.sameScreen(t, it) } }
    GHead(L.foundOnNet)
    Group {
        if (free.isEmpty()) Cell(L.searchingScreens, L.sameWifi, chevron = null)
        free.forEachIndexed { i, t ->
            if (i > 0) Sep()
            Cell(c.nameOf(t), t.via + if (t.host.isNotEmpty() && (t.kind == Target.Kind.NETWORK || t.kind == Target.Kind.MANUAL)) " · ${t.host}" else "", c.iconOf(t), chevron = null) {
                Row(horizontalArrangement = Arrangement.spacedBy(T.gapXs), verticalAlignment = Alignment.CenterVertically) {
                    if (t.kind == Target.Kind.MANUAL) Pill(L.forgetAddress, label = L.forgetAddressLabel(c.nameOf(t))) { c.forgetManual(t) }
                    Pill(L.connect, tint = true) { c.connect(t) }
                }
            }
        }
        Sep()
        Cell(L.manualAddress, kind = "plus", onClick = { ui.push(L.receiverAddress) { ManualSheet(c, ui) } })
        if (host.platform.features.cable) {
            Sep()
            Cell(L.miracastCell, L.miracastSub, "cast", onClick = { host.openCastSettings() })
        }
    }
    if (free.isEmpty()) SearchHintNote(ui, withHotspot = true)
    Note(L.connectNote)
    // «Уйти с экранов» — здесь, а не в полосе показа, и с подтверждением: рабочий стол в зале от случайного касания.
    val mode by c.mode.collectAsState()
    val guestNow by c.guest.collectAsState()
    if (outputs.isNotEmpty() && mode != Mode.AWAY && !guestNow) {
        Group {
            Cell(L.awayLong, kind = "away", onClick = {
                ui.push(L.awayLong) {
                    Note(L.awayConfirm, Modifier.padding(bottom = T.gap))
                    Btn(L.awayLong, kind = BtnKind.DANGER) { c.mode(Mode.AWAY); ui.closeAll(); ui.toast(L.awayToast) }
                }
            })
        }
    }
}

/** Экран в списке подключённых: состояние, повтор, отключение. */
@Composable
fun OutputCell(c: Controller, o: OutputView) {
    val ui = LocalUi.current
    val guest by c.guest.collectAsState()
    // Экран Deixis в сети: касание открывает его обновления.
    val open = if (c.can(RoleFeature.SCREEN_MANAGE) && o.state == OutState.ONLINE && (o.target.kind == Target.Kind.NETWORK || o.target.kind == Target.Kind.MANUAL || o.target.kind == Target.Kind.LOCAL)) ({ ui.push(L.screenNamed(c.nameOf(o.target, o.info))) { ScreenUpdateSheet(c, o.target) } }) else null
    // Имя — то, что сообщил сам экран, а не адрес, по которому его подключили.
    Cell(c.nameOf(o.target, o.info), "${o.target.via} · ${o.state.text}" + (o.info?.appVersion?.let { " · $it" } ?: ""), c.iconOf(o.target), chevron = null, onClick = open) {
        when (o.state) {
            OutState.OFFLINE -> Pill(L.retry) { c.retry(o.target) }
            OutState.PIN -> Pill("PIN", tint = true) { c.needPin.value = o.target }
            else -> Row(horizontalArrangement = Arrangement.spacedBy(T.gapXs), verticalAlignment = Alignment.CenterVertically) {
                o.ms?.takeIf { o.state == OutState.ONLINE || o.state == OutState.SYNC }?.let { SignalBars(it) }
                if (!guest && o.state == OutState.ONLINE && o.target.kind != Target.Kind.CABLE && o.target.kind != Target.Kind.MIRACAST) {
                    Pill(L.areaShort, tint = c.areaOf(o.target) != null, label = L.areaTitle) { ui.push(L.areaTitle) { AreaEditor(c, ui, o.target) } }
                }
                if (o.target.kind != Target.Kind.CABLE && o.target.kind != Target.Kind.MIRACAST && o.target.kind != Target.Kind.LOCAL) Pill(L.disconnect) { c.disconnect(o.target) }
            }
        }
    }
}

@Composable
fun PinSheet(c: Controller, t: Target) {
    val ui = LocalUi.current
    val need by c.needPin.collectAsState()
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(need) { if (need == null) ui.close() }
    DisposableEffect(Unit) { onDispose { if (c.needPin.value == t) c.needPin.value = null } }
    Note(L.pinFor(t.name), Modifier)
    Field(pin, "0000", keyboard = KeyboardType.NumberPassword, code = true) { pin = it.filter(Char::isDigit).take(app.deixis.core.Pairing.GUEST_CODE_LENGTH) }
    Spacer(Modifier.height(12.dp))
    Btn(L.connect, kind = BtnKind.TINT, enabled = pin.length in setOf(4, app.deixis.core.Pairing.ADMIN_CODE_LENGTH, app.deixis.core.Pairing.GUEST_CODE_LENGTH)) { c.pair(t, pin) }
}

/** «Новое подключение»: устройство ввело верный PIN на экране и ждёт решения. Решили на экране — шторка уходит. */
@Composable
fun ApproveSheet(c: Controller, a: Approval) {
    val ui = LocalUi.current
    val list by c.approvals.collectAsState()
    LaunchedEffect(list) { if (list.none { it.request.id == a.request.id }) ui.close() }
    Group { Cell(a.request.sender.ifBlank { L.browserDevice }, L.wantsScreen(a.target.name, a.request.address), "phone", chevron = null) }
    Note(if (a.request.kind == "airplay") L.airPlayAsk else L.newConnectAsk)
    Spacer(Modifier.height(12.dp))
    Btn(L.allow, kind = BtnKind.TINT) { c.answerConnect(a, true); ui.close() }
    Spacer(Modifier.height(8.dp))
    Btn(L.reject) { c.answerConnect(a, false); ui.close() }
}

@Composable
private fun ManualSheet(c: Controller, ui: Ui) {
    var addr by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    val scan = c.platform.qrScan
    if (scan != null) {
        if (scanning) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))) {
                scan.Scanner(Modifier.fillMaxSize()) { code -> scanning = false; c.addManual(code); ui.close() }
            }
            Spacer(Modifier.height(8.dp))
            Btn(L.cancel) { scanning = false }
        } else Btn(L.scanQr, kind = BtnKind.TINT) { scanning = true }
        Spacer(Modifier.height(12.dp))
    }
    Field(addr, "192.168.1.20", keyboard = KeyboardType.Uri) { addr = it.trim() }
    Spacer(Modifier.height(12.dp))
    Btn(L.connect, kind = BtnKind.TINT, enabled = addr.isNotBlank()) { c.addManual(addr); ui.close() }
    Note(L.manualNote)
}

// ——— Настройки ———

/**
 * Разделы настроек, «частое сверху». Телефон: плитки со значком, касание открывает страницу. Компьютер: меню слева, страница справа.
 * «Клавиши» — только на компьютере; режим волонтёра прячет «Данные» и «Помощника».
 */
private enum class SetTab(val icon: String) {
    SHOW("show"), LOOK("themes"), SCREENS("devs"), CTL("keys"), DATA("data"), ASSIST("spark"), UPDATE("refresh"), HELP("info");

    val title: String get() = when (this) {
        SHOW -> L.setShow; LOOK -> L.setTabLook; SCREENS -> L.setTabScreens; CTL -> L.ctlPage
        DATA -> L.setTabData; ASSIST -> L.assistant; UPDATE -> L.setTabUpdate; HELP -> L.setTabAbout
    }
}

/** Настройки: плитки (телефон) или меню слева (компьютер). */
@Composable
fun SettingsSheet(c: Controller) {
    val st by c.settings.collectAsState()
    val desktop = c.platform.features.desktop
    val ui = LocalUi.current
    val tabs = SetTab.entries.filter { (it != SetTab.CTL || desktop) && ((it != SetTab.DATA && it != SetTab.ASSIST) || !st.volunteer) }
    var sel by remember { mutableStateOf(SetTab.SHOW) }
    val cur = if (sel in tabs) sel else SetTab.SHOW
    if (desktop) {
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        // ↑ и ↓ листают разделы, как в любом окне настроек на компьютере.
        Row(
            Modifier.focusRequester(focus).focusable().onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val d = when (e.key) { Key.DirectionDown -> 1; Key.DirectionUp -> -1; else -> return@onPreviewKeyEvent false }
                sel = tabs[(tabs.indexOf(cur) + d + tabs.size) % tabs.size]
                true
            },
            horizontalArrangement = Arrangement.spacedBy(T.gutter),
        ) {
            Column(Modifier.width(T.settingsNav), verticalArrangement = Arrangement.spacedBy(T.gapXs)) {
                tabs.forEach { t -> SettingsNavItem(t, t == cur) { sel = t } }
            }
            Column(Modifier.weight(1f)) { SettingsBody(c, cur) }
        }
    } else {
        SettingsTiles(tabs) { t -> ui.push(t.title) { SettingsBody(c, t) } }
    }
}

@Composable
private fun SettingsBody(c: Controller, tab: SetTab) {
    when (tab) {
        SetTab.SHOW -> SettingsShowPage(c)
        SetTab.LOOK -> { SettingsLookPage(c); SettingsProfilePage(c); SettingsVolunteer(c) }
        SetTab.SCREENS -> SettingsScreensPage(c)
        SetTab.CTL -> SettingsControlsPage(c)
        SetTab.DATA -> SettingsDataPage(c)
        SetTab.ASSIST -> SettingsAssistantPage(c)
        SetTab.UPDATE -> UpdatesSection()
        SetTab.HELP -> SettingsHelpPage(c)
    }
}

/** Главная страница настроек на телефоне: сетка плиток, у каждой значок и одно-два слова. */
@Composable
private fun SettingsTiles(tabs: List<SetTab>, onOpen: (SetTab) -> Unit) {
    Column(Modifier.padding(bottom = T.gutter), verticalArrangement = Arrangement.spacedBy(T.gap)) {
        tabs.chunked(T.setCols).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(T.gap)) {
                row.forEach { t -> SettingsTile(t, Modifier.weight(1f)) { onOpen(t) } }
                repeat(T.setCols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun SettingsTile(t: SetTab, modifier: Modifier, onClick: () -> Unit) {
    val p = P.current
    Column(
        modifier.press(label = t.title, onClick = onClick).heightIn(min = T.setTile).clip(RoundedCornerShape(T.rCard)).background(p.cell).padding(T.gap),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(T.gapS, Alignment.CenterVertically),
    ) {
        Box(Modifier.size(T.setTileIcon).clip(RoundedCornerShape(T.rPill)).background(p.fill), contentAlignment = Alignment.Center) { Icon(t.icon, p.tintText) }
        Txt(t.title, T.fSub, p.ink, FontWeight.Medium, lines = 2, align = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** Пункт меню настроек на компьютере: значок и название. */
@Composable
private fun SettingsNavItem(t: SetTab, selected: Boolean, onClick: () -> Unit) {
    val p = P.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = T.rowMin).clip(RoundedCornerShape(T.rSegIn))
            .background(if (selected) p.fill2 else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick).padding(horizontal = T.gap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gap),
    ) {
        Icon(t.icon, if (selected) p.tintText else p.l2, T.iconS)
        Txt(t.title, T.fSub, p.ink, FontWeight.Medium, lines = 1)
    }
}

/** Режим волонтёра: прячет данные и помощника, чтобы случайный человек за пультом не сбил настройки. */
@Composable
private fun SettingsVolunteer(c: Controller) {
    val st by c.settings.collectAsState()
    val ui = LocalUi.current
    Group {
        if (!st.volunteer) SwitchRow(L.setVolunteer, false, L.setVolunteerSub, "lock") { v -> if (v) c.setSettings { it.copy(volunteer = true) } }
        else Cell(L.setVolunteerOff, L.setVolunteerOffSub, kind = "away", onClick = {
            ui.push(L.setVolunteerOff) { Note(L.setVolunteerOffNote, Modifier.padding(bottom = T.gap)); Btn(L.setVolunteerOff, kind = BtnKind.TINT) { c.setSettings { it.copy(volunteer = false) }; ui.closeAll() } }
        })
    }
}

/** Показ: как слайды идут в зал, управление с телефона, заставка «Логотип». */
@Composable
private fun SettingsShowPage(c: Controller) {
    val st by c.settings.collectAsState()
    val ui = LocalUi.current
    Group {
        SwitchRow(L.alwaysPre, st.alwaysPreview, kind = "eye") { v -> c.setSettings { it.copy(alwaysPreview = v) } }
        Sep()
        SwitchRow(L.darkDuringShow, st.darkDuringShow, kind = "moon") { v -> c.setSettings { it.copy(darkDuringShow = v) } }
        Sep()
        SwitchRow(L.caps, st.caps, kind = "text") { v -> c.setSettings { it.copy(caps = v) } }
        Sep()
        SwitchRow(L.clicker, st.clicker, kind = "next") { v -> c.setSettings { it.copy(clicker = v) } }
        Sep()
        SwitchRow(L.volumeKeys, st.volumeKeys, kind = "vol") { v -> c.setSettings { it.copy(volumeKeys = v) } }
    }
    GHead(L.logoScreen)
    Seg(listOf("ΔΕΙΞΙΣ", "Δ", "δεῖξις", "Deixis"), LogoStyle.entries.indexOf(st.logo), Modifier.fillMaxWidth()) { i ->
        c.setSettings { it.copy(logo = LogoStyle.entries[i]) }
    }
    // Своя картинка вместо знака: логотип церкви, школы, афиша.
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pick = rememberFilePicker { uris ->
        val uri = uris.firstOrNull() ?: return@rememberFilePicker
        scope.launch {
            runCatching { c.backgroundFrom(uri) }
                .onSuccess { ref -> c.setSettings { it.copy(logoImage = ref) } }
                .onFailure { e -> ui.toast(e.message ?: L.pictureNotOpened) }
        }
    }
    Group(Modifier.padding(top = T.gapS)) {
        Cell(
            L.ownPicture, st.logoImage?.name ?: L.ownPictureSub, kind = "photo",
            onClick = { pick.launch(arrayOf("image/*")) },
        ) {
            if (st.logoImage != null) Pill(L.remove) { c.setSettings { it.copy(logoImage = null) } }
        }
    }
    SlideView(null, null, c.styleFor(null), Modifier.padding(bottom = T.gutter), mode = Mode.LOGO, logo = st.logo)
}

/** Экраны и доступ: область показа, кто может подключаться, свои устройства, приём AirPlay, брандмауэр. */
@Composable
private fun SettingsScreensPage(c: Controller) {
    val ui = LocalUi.current
    val outs by c.outputs.collectAsState()
    @Suppress("UNUSED_VARIABLE") val book by c.profiles.collectAsState()
    // Область показа: картинка зала в дверной проём, окно или участок стены — по каждому подключённому экрану.
    val areaOuts = outs.filter { it.state == OutState.ONLINE && it.target.kind != Target.Kind.CABLE && it.target.kind != Target.Kind.MIRACAST }
    val guest by c.guest.collectAsState()
    if (!guest) GHead(L.areaTitle)
    if (!guest) Group {
        if (areaOuts.isEmpty()) Cell(L.noScreenYet, chevron = null)
        areaOuts.forEachIndexed { i, o ->
            if (i > 0) Sep(T.gutter)
            Cell(c.nameOf(o.target, o.info), kind = c.iconOf(o.target), onClick = { ui.push(L.areaTitle) { AreaEditor(c, ui, o.target) } }) { AreaThumb(c.areaOf(o.target)) }
        }
    }
    if (c.isTeacher && !guest) {
        c.platform.access?.let { ac -> AccessBlock(ac, ui) }
        EcosystemBlock(c, ui)
    }
    // Приём AirPlay — только на компьютере; раньше включался лишь в меню значка, и найти его было нечем.
    c.platform.airPlay?.let { ap ->
        var on by remember { mutableStateOf(ap.enabled()) }
        GHead(L.airPlayTitle)
        Group { SwitchRow(L.airPlayTitle, on, L.airPlaySub(ap.name), "cast") { v -> ap.set(v); on = v } }
        Note(L.airPlayLocalNote)
    }
    // Куда выводить звук трансляции на этом компьютере: колонки проектора часто плохие, нужен другой выход.
    c.platform.audioOut?.let { ao ->
        var sel by remember { mutableStateOf(ao.selected()) }
        val devs = remember { ao.devices() }
        // i18n:off
        GHead("Звуковой выход")
        Group {
            Cell("По умолчанию", "Выход, выбранный в системе", if (sel == null) "check" else null, chevron = null, onClick = { ao.select(null); sel = null })
            devs.forEach { d -> Sep(); Cell(d, null, if (sel == d) "check" else null, chevron = null, onClick = { ao.select(d); sel = d }) }
        }
        Note("Звук трансляции экрана и видео играет на выбранном устройстве: другая колонка, Bluetooth, USB-карта, наушники. Отключили устройство — играет выход по умолчанию. Применяется к следующей трансляции.")
        // i18n:on
    }
    // Брандмауэр Windows: окно «Разрешить доступ» часто закрывают, а общедоступная сеть по умолчанию закрыта — телефон не подключается.
    c.platform.firewall?.let { fw ->
        var ok by remember { mutableStateOf<Boolean?>(null) }
        val scopeFw = androidx.compose.runtime.rememberCoroutineScope()
        LaunchedEffect(Unit) { ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fw.allowed() } }
        GHead(L.fwTitle)
        Group {
            Cell(L.fwTitle, when (ok) { true -> L.fwOk; false -> L.fwNo; null -> "…" }, kind = "wifi", chevron = null) {
                if (ok == false) Pill(L.fwAllow, tint = true) {
                    scopeFw.launch {
                        val done = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fw.allow() }
                        ok = done; ui.toast(if (done) L.fwDone else L.fwFail)
                    }
                }
            }
        }
    }
}

/** Образец области показа: рамка экрана и четырёхугольник, в который помещается картинка. */
@Composable
private fun AreaThumb(area: app.deixis.core.ProjectionArea?) {
    val p = P.current
    val pts = area?.corners?.takeIf { it.size == 8 } ?: listOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
    Canvas(Modifier.width(T.areaThumbW).aspectRatio(T.wide).clip(RoundedCornerShape(T.gapS)).background(p.fill)) {
        val path = androidx.compose.ui.graphics.Path()
        for (k in 0 until 4) {
            val x = pts[k * 2] * size.width
            val y = pts[k * 2 + 1] * size.height
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        drawPath(path, p.tint.copy(alpha = T.areaFill))
        drawPath(path, p.tint, style = androidx.compose.ui.graphics.drawscope.Stroke(T.outline.toPx()))
    }
}

/** Вид: тема образцами, язык, оформление по умолчанию. */
@Composable
private fun SettingsLookPage(c: Controller) {
    val st by c.settings.collectAsState()
    val ui = LocalUi.current
    val themes = listOf("light" to L.uiLight, "dark" to L.uiDark, "paper" to L.paper, "oled" to "OLED")
    GHead(L.theme)
    Row(Modifier.fillMaxWidth().padding(bottom = T.gutter), horizontalArrangement = Arrangement.spacedBy(T.gap)) {
        themes.forEach { (key, label) -> ThemeChip(key, label, st.theme == key, Modifier.weight(1f)) { c.setSettings { it.copy(theme = key) } } }
    }
    // Язык пульта: названия языков — на своём языке; «Как в системе» — по языку телефона.
    GHead(L.language)
    val langs = L.languages
    Seg(langs.map { it.second }, langs.indexOfFirst { it.first == st.lang }.coerceAtLeast(0), Modifier.fillMaxWidth().padding(bottom = T.gutter), scroll = true) { i ->
        c.setSettings { it.copy(lang = langs[i].first) }
    }
    Group {
        Cell(L.defaultStyle, L.defaultStyleSub, kind = "brush", onClick = {
            ui.push(L.defaultStyle) { DefaultStyleEditor(c, ui) }
        })
    }
}

/** Образец темы: уменьшенный пульт её цветами (фон, две ячейки, акцент); выбранная обведена акцентом. */
@Composable
private fun ThemeChip(key: String, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = P.current
    val q = paletteOf(key).copy(tint = p.tint)
    val shape = RoundedCornerShape(T.rCard)
    Column(modifier.press(label = label, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(T.gapS)) {
        Box(
            Modifier.fillMaxWidth().height(T.themeChipH).clip(shape).background(q.bg)
                .border(if (selected) T.outline else T.hair, if (selected) p.tint else p.sep, shape),
            contentAlignment = Alignment.Center,
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = T.gapS), verticalArrangement = Arrangement.spacedBy(T.gapXs)) {
                MiniCell(q, accent = true)
                MiniCell(q, accent = false)
            }
        }
        Txt(label, T.fSub, if (selected) p.tintText else p.ink, if (selected) FontWeight.SemiBold else FontWeight.Normal, lines = 1)
    }
}

@Composable
private fun MiniCell(q: Palette, accent: Boolean) {
    Row(
        Modifier.fillMaxWidth().height(T.miniBar).clip(RoundedCornerShape(T.rSegIn)).background(q.cell).padding(horizontal = T.gapS),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gapXs),
    ) {
        if (accent) Box(Modifier.size(T.miniDot).clip(RoundedCornerShape(T.rPill)).background(q.tint))
        Box(Modifier.fillMaxWidth(T.miniLine).height(T.outline).clip(RoundedCornerShape(T.rPill)).background(if (accent) q.ink else q.l2))
    }
}

/** Профиль, разделы, роль. */
@Composable
private fun SettingsProfilePage(c: Controller) {
    val st by c.settings.collectAsState()
    val ui = LocalUi.current
    val book by c.profiles.collectAsState()
    Group {
        Cell(book.current.name, L.profilesSub(book.list.size), book.current.kind.icon, onClick = { ui.push(L.profiles) { ProfilesSheet(c, ui) } })
    }
    val ed = c.platform.edition
    // В Deixis нет учебника, в Education нет церковного раздела: лишнего переключателя нет вовсе.
    if (ed.church || (ed.textbook && !ed.textbookFixed)) {
        Group {
            if (ed.church) SwitchRow(L.church, st.church, L.churchSub, "bible") { v -> c.setSettings { it.copy(church = v) } }
            if (ed.church && ed.textbook && !ed.textbookFixed) Sep()
            if (ed.textbook && !ed.textbookFixed) SwitchRow(L.education, st.education, L.educationSub, "lib") { v -> c.setSettings { it.copy(education = v); } ; if (!v) { c.book.close() } }
        }
    }
    if (ed.roles) {
        GHead(L.roleTitle)
        Group {
            Cell(L.roleTeacher, L.roleTeacherSub, if (st.role == UserRole.TEACHER) "check" else null, chevron = null, onClick = { c.setSettings { it.copy(role = UserRole.TEACHER) } })
            Sep(T.gutter)
            Cell(L.roleStudent, L.roleStudentSub, if (st.role == UserRole.STUDENT) "check" else null, chevron = null, onClick = { c.setSettings { it.copy(role = UserRole.STUDENT) } })
        }
    }
}

/** Данные и память: песни из файла, демо-набор, копии. */
@Composable
private fun SettingsDataPage(c: Controller) {
    val ui = LocalUi.current
    @Suppress("UNUSED_VARIABLE") val book by c.profiles.collectAsState()
    @Suppress("UNUSED_VARIABLE") val data by c.data.collectAsState()
    // Песни из файла deixis-show (их пишет нейросеть или человек): части становятся слайдами с подписями.
    val showPick = rememberFilePicker { uris ->
        val uri = uris.firstOrNull() ?: return@rememberFilePicker
        val text = runCatching { c.platform.open(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
        val (songs, errors) = if (text == null) emptyList<app.deixis.core.effects.ShowImport.Slides>() to listOf(L.pictureNotOpened) else app.deixis.core.effects.ShowImport.parse(text)
        if (songs.isEmpty()) ui.toast(errors.firstOrNull() ?: L.showImportEmpty)
        else { songs.forEach { c.saveItem(LibItem(Store.newId(), Kind.SONG, it.title, slides = it.texts, labels = it.labels)) }; ui.toast(L.showImported(songs.size)) }
    }
    Group { Cell(L.showImport, L.showImportSub, kind = "song", onClick = { showPick.launch(arrayOf("*/*")) }) }
    GHead(L.demo)
    Group {
        if (c.hasDemo()) {
            Cell(L.removeDemo, L.removeDemoSub, kind = "trash", onClick = {
                ui.push(L.removeDemo) {
                    Note(L.removeDemoNote, Modifier.padding(bottom = T.gap))
                    Btn(L.remove, kind = BtnKind.RED) { c.removeDemo(); ui.closeAll(); ui.toast(L.demoRemoved) }
                }
            })
            Sep(T.gutter)
        }
        Cell(if (c.hasDemo()) L.updateDemo else L.restoreDemo, L.restoreDemoSub, kind = "layers", onClick = {
            c.restoreDemo(); ui.closeAll(); ui.toast(L.demoOnMain)
        })
    }
    if (c.can(RoleFeature.BACKUPS)) {
        SyncSettingsBlock(c)
        BackupsSection(c, LocalUi.current)
    }
}

/** Помощь: диагностика, отзыв, версия. */
@Composable
private fun SettingsHelpPage(c: Controller) {
    val host = LocalHost.current
    val ui = LocalUi.current
    if (c.can(RoleFeature.DIAGNOSTICS)) {
        Group { Cell(L.diagnostics, L.diagnosticsSub, kind = "info", onClick = { ui.push(L.diagnostics) { DiagnosticsSheet(c, ui) } }) }
    }
    DevDevicesEntry(c)
    GHead(L.feedback)
    Group {
        Cell(L.reportProblem, L.reportProblemSub, onClick = { ui.sheet(L.reportProblem) { ReportSheet(c, ui, false) } })
        Sep(T.gutter)
        Cell(L.idea, L.ideaSub, onClick = { ui.sheet(L.idea) { ReportSheet(c, ui, true) } })
        if (Links.TESTERS_CHAT.isNotEmpty()) {
            Sep(T.gutter)
            Cell(L.contactAuthor, L.contactAuthorSub, onClick = { host.platform.openUrl(Links.TESTERS_CHAT) })
        }
    }
    Note(L.reportNote)
    val version = host.version
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, top = T.gapS)) {
        Mark(T.fPill, P.current.l2)
        Txt(" · $version · GPL-3.0 · " + L.ethics, T.fSub, P.current.l2)
    }
}


// ——— Плитки «Показать» ———

enum class PickKind(val mimes: Array<String>) {
    PRESENTATION(
        arrayOf(
            "application/pdf", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "application/vnd.ms-powerpoint",
            "application/vnd.oasis.opendocument.presentation", "application/x-iwork-keynote-sffkey", "application/octet-stream",
        ),
    ),
    VIDEO(arrayOf("video/*", "audio/*")),
    PHOTO(arrayOf("image/*")),
    FILE(arrayOf("*/*"));

    /** Какие форматы принимаются: подпись в шторке выбора. */
    val formats: String get() = when (this) { PRESENTATION -> L.fmtPres; VIDEO -> L.fmtVideo; PHOTO -> "JPEG, PNG, WebP, GIF, HEIC"; FILE -> L.fmtFile }
}

private fun PickKind.matches(k: Kind) = when (this) {
    PickKind.PRESENTATION -> k == Kind.PRESENTATION
    PickKind.VIDEO -> k == Kind.VIDEO
    PickKind.PHOTO -> k == Kind.PHOTO
    PickKind.FILE -> k == Kind.FILE || k == Kind.PRESENTATION
}

/** Показать файл: в сетлист и в предпросмотр, слайды раскрываются на главном. */
fun showItem(c: Controller, ui: Ui, item: LibItem) {
    c.addToSet(item.id)
    ui.listSeg = 0
    ui.open = item.id
    ui.tab = AppTab.SHOW
    val big = c.largeFor(item)
    if (big != null) { ui.sheet(L.fileOver1Gb) { LargeSheet(c, ui, big) }; return }
    c.toPreview(Cue(c.sourceOf(item), 0))
}

@Composable
fun PickSheet(c: Controller, ui: Ui, kind: PickKind) {
    val data by c.data.collectAsState()
    val acts = LocalActs.current
    val list = data.items.filter { kind.matches(it.kind) }.take(12)
    if (list.isNotEmpty()) {
        GHead(L.recentPlural)
        Group {
            list.forEachIndexed { i, it ->
                if (i > 0) Sep()
                Cell(it.title, subOf(c, it), it.kind.icon, item = it, onClick = { ui.closeAll(); showItem(c, ui, it) })
            }
        }
    }
    Btn(L.phoneFilesDots, icon = "file") {
        ui.closeAll()
        // Можно выбрать несколько файлов: первый сразу идёт в зал, остальные встают в сетлист по порядку.
        var first = true
        acts.pick(kind.mimes, kind == PickKind.PRESENTATION) { if (first) { first = false; showItem(c, ui, it) } else c.addToSet(it.id) }
    }
    Note(kind.formats)
}

/** «Текст» на главном: разовый показ со своими слайдами, по желанию — в библиотеку. */
@Composable
fun TextSheet(c: Controller, ui: Ui) = SongEditor(c, ui, Kind.TEXT, quick = true)

@Composable
fun MirrorSheet(c: Controller, ui: Ui) {
    val acts = LocalActs.current
    val st by c.settings.collectAsState()
    Note(L.mirrorNote, Modifier)
    // i18n:off
    // Куда транслировать: любой подключённый экран (по умолчанию — главный, первый).
    val outs by c.outputs.collectAsState()
    val chosen by c.mirrorTarget.collectAsState()
    val online = outs.filter { it.state == OutState.ONLINE }
    if (online.size > 1) {
        GHead("Куда")
        Group {
            online.forEachIndexed { i, o ->
                if (i > 0) Sep()
                val on = chosen == o.target.id || (chosen == null && i == 0)
                Cell(o.target.name, if (i == 0) "главный" else null, if (on) "check" else null, chevron = null, onClick = { c.mirrorTarget.value = o.target.id })
            }
        }
    }
    // Смарт-ТВ и любой экран без Deixis: ссылка на трансляцию экрана для браузера.
    val browser = c.mirrorBrowserUrl()
    if (browser != null) {
        GHead("В браузере экрана")
        Note("Открыть ссылку в браузере смарт-ТВ или компьютера в этой сети (или навести камеру на QR) — и запустить трансляцию.", Modifier)
        Group { Cell(browser, null, "cast", chevron = null) }
        Qr(browser)
    }
    // iPhone и iPad: тот же экран принимает «Повтор экрана» (AirPlay) — включается здесь же.
    c.platform.airPlay?.let { ap ->
        var apOn by remember { mutableStateOf(ap.enabled()) }
        Group(Modifier.padding(top = T.gap)) { SwitchRow(L.airPlayReceive, apOn, L.airPlaySub(ap.name), "cast") { v -> ap.set(v); apOn = v } }
    }
    // i18n:on
    Group(Modifier.padding(top = T.gap)) {
        if (LocalHost.current.platform.features.shareSound) {
            SwitchRow(L.withSound, st.shareSound, L.withSoundSub) { v -> c.setSettings { it.copy(shareSound = v) } }
            // i18n:off
            if (st.shareSound) {
                Sep()
                Cell("Звук в зале", "Колонки экрана, куда идёт трансляция", if (!st.soundOnPhone) "check" else null, chevron = null, onClick = { c.setSettings { it.copy(soundOnPhone = false) } })
                Sep()
                Cell("Звук на телефоне", "Динамик, наушники, Bluetooth или USB-выход — как выбрано в системе телефона; в зал звук не идёт", if (st.soundOnPhone) "check" else null, chevron = null, onClick = { c.setSettings { it.copy(soundOnPhone = true) } })
            }
            // i18n:on
        } else {
            Cell(L.noSound, L.noSoundSub, "vol", chevron = null)
        }
    }
    Btn(L.startShare, icon = "phone", kind = BtnKind.TINT) { ui.closeAll(); acts.share(null) }
}

@Composable
fun LargeSheet(c: Controller, ui: Ui, f: LargeFile) {
    val acts = LocalActs.current
    Note(L.largeNote(f.name), Modifier)
    Btn(L.showViaPhone, icon = "phone", kind = BtnKind.TINT) { ui.closeAll(); acts.share(f) }
}

// ——— Найти ———

fun LibItem.matches(q: String): Boolean {
    if (q.isBlank()) return true
    // Без перевода в нижний регистр каждой строки: на тысячах песен это десятки тысяч строк на каждую букву.
    val needle = q.trim()
    return title.contains(needle, ignoreCase = true) || slides.any { it.contains(needle, ignoreCase = true) }
}

@Composable
fun FindSheet(c: Controller, ui: Ui) {
    val data by c.data.collectAsState()
    val set by c.activeSet.collectAsState()
    var q by remember { mutableStateOf("") }
    SearchField(q, L.findHint, Modifier.padding(bottom = T.gap)) { q = it }
    val all = remember(data.items, q) { data.items.filter { it.matches(q) } }
    // Лист не прокручивается списком: при пустом запросе и тысячах песен он строил бы их все сразу.
    val found = all.take(FIND_SHOWN)
    Group {
        if (found.isEmpty()) Cell(L.nothingFound, chevron = null)
        found.forEachIndexed { i, it ->
            if (i > 0) Sep()
            Cell(it.title, subOf(c, it), it.kind.icon, chevron = null, item = it, onClick = {
                ui.closeAll(); ui.tab = AppTab.SHOW
                tapToPreview(c, ui, it)
            }) {
                if (set?.items?.contains(it.id) == true) Tag(L.inSet, false)
                else Pill(L.toSet) { c.addToSet(it.id); ui.toast(L.addedToSet) }
            }
        }
    }
    if (all.size > found.size) Note(L.firstNofM(FIND_SHOWN, all.size), Modifier.padding(top = T.gapS))
    Note(L.findNote)
}

fun tapToPreview(c: Controller, ui: Ui, item: LibItem) {
    val big = c.largeFor(item)
    if (big != null) ui.sheet(L.fileOver1Gb) { LargeSheet(c, ui, big) } else c.toPreview(Cue(c.sourceOf(item), 0))
}

// ——— Сетлисты ———

@Composable
fun SetPickSheet(c: Controller, ui: Ui) {
    val data by c.data.collectAsState()
    Group {
        data.setlists.sortedBy { it.date }.forEachIndexed { i, s ->
            if (i > 0) Sep(T.gutter)
            Cell("${s.title}, ${s.dateText}", L.itemsShort(s.items.size) + if (s.past) L.pastSuffix else "", chevron = null, onClick = {
                c.pickSet(s.id); ui.open = s.items.firstOrNull(); ui.closeAll(); ui.tab = AppTab.SHOW
                ui.toast(L.onMainSet("${s.title}, ${s.dateText}"))
            }) {
                if (s.id == data.active) Tag(L.chosen, false)
                IconBtn("trash", L.deleteSetNamed(s.title), P.current.red) { ui.push(L.deleteSet) { DeleteSetSheet(c, ui, s) } }
            }
        }
    }
    Btn(L.newSet, icon = "plus") { ui.push(L.newSet) { NewSetSheet(c, ui) } }
}

/** Удаление сетлиста — с подтверждением. Песни, файлы и тексты остаются в библиотеке. */
@Composable
fun DeleteSetSheet(c: Controller, ui: Ui, s: Setlist) {
    Note(L.setDeleting("${s.title}, ${s.dateText}"), Modifier.padding(bottom = T.gap))
    Btn(L.delete, kind = BtnKind.RED) { c.deleteSet(s.id); ui.closeAll(); ui.toast(L.setDeleted) }
}

/** Новый сетлист или копия прошлого: название и дата. */
@Composable
fun NewSetSheet(c: Controller, ui: Ui, copyOf: Setlist? = null) {
    var title by remember { mutableStateOf(copyOf?.title ?: "") }
    var date by remember { mutableStateOf(LocalDate.now().let { if (copyOf != null) it.plusDays(7) else it }) }
    Column(verticalArrangement = Arrangement.spacedBy(T.gap)) {
        if (copyOf == null) Field(title, L.setTitleHint) { title = it }
        Group {
            Cell(L.date, Setlist("", "", date.toString()).dateText, chevron = null) {
                Stepper("", { date = date.minusDays(1) }, { date = date.plusDays(1) })
            }
        }
        Btn(if (copyOf == null) L.create else L.duplicate, kind = BtnKind.TINT) {
            if (copyOf != null) { c.duplicateSet(copyOf.id, date); ui.toast(L.copyCreatedFor(Setlist("", "", date.toString()).dateText)) }
            else { c.newSet(title, date); ui.toast(L.setCreated) }
            ui.closeAll()
        }
    }
}

/** Меню элемента: удержание в сетлисте или библиотеке. */
@Composable
fun ItemMenu(c: Controller, ui: Ui, item: LibItem, inSet: Boolean) {
    val set by c.activeSet.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(T.gap)) {
        Btn(L.fullScreen, icon = "show") { ui.closeAll(); ui.full = FullSpec.Local(Cue(c.sourceOf(item), 0)) }
        Btn(L.toPreview, icon = "up") { ui.closeAll(); ui.tab = AppTab.SHOW; tapToPreview(c, ui, item) }
        if (item.kind == Kind.SONG || item.kind == Kind.TEXT) Btn(L.editSlides, icon = "edit") { ui.push(L.edit) { EditSheet(c, ui, item.kind, item) } }
        // Тема на весь документ сразу, как в Holyrics: видно в «Предпросмотре», в зал — по «Применить в зал».
        if (item.kind == Kind.SONG || item.kind == Kind.TEXT || item.kind == Kind.BIBLE) Btn(L.style, icon = "brush") {
            ui.closeAll(); ui.tab = AppTab.SHOW
            c.toPreview(Cue(c.sourceOf(item), 0))
            c.draftScope = Controller.StyleScope.ITEM
            openStyle(c, ui)
        }
        // Большой файл — на экраны заранее, пока в зале идёт другое: потом показ без ожидания.
        if (c.canSendAhead(item)) Btn(L.sendAhead, icon = "tv") {
            ui.closeAll()
            ui.toast(if (c.sendAhead(item) > 0) L.sendingBackground else L.noScreens)
        }
        if (item.kind == Kind.BIBLE) Btn(L.otherPlace, icon = "bible") { ui.push(L.tabBible) { BiblePicker(c, ui, item) } }
        if (inSet) {
            Row(horizontalArrangement = Arrangement.spacedBy(T.gap)) {
                Btn(L.up, Modifier.weight(1f)) { c.moveInSet(item.id, -1) }
                Btn(L.down, Modifier.weight(1f)) { c.moveInSet(item.id, 1) }
            }
            Btn(L.removeFromSet, kind = BtnKind.RED) { c.removeFromSet(item.id); ui.closeAll(); ui.toast(L.removedFromSet) }
        } else {
            if (set?.items?.contains(item.id) != true) Btn(L.toSet, icon = "plus") { c.addToSet(item.id); ui.toast(L.addedToSet) }
            Btn(L.deleteFromLib, icon = "trash", kind = BtnKind.RED) {
                ui.push(L.deleteQ(item.title)) {
                    Note(L.deleteItemNote, Modifier)
                    Row(horizontalArrangement = Arrangement.spacedBy(T.gap)) {
                        Btn(L.cancelShort, Modifier.weight(1f)) { ui.close() }
                        Btn(L.delete, Modifier.weight(1f), kind = BtnKind.DANGER) { c.deleteItem(item.id); ui.closeAll(); ui.toast(L.deleted) }
                    }
                }
            }
        }
    }
}

/** Новая песня или текст и правка своих: редактор слайдов, как в Holyrics. */
@Composable
fun EditSheet(c: Controller, ui: Ui, kind: Kind, item: LibItem? = null) = SongEditor(c, ui, kind, item)

// ——— Оформление ———

private val backgrounds: List<Pair<Long, String>> get() = listOf(0xFF000000 to L.black, 0xFF18233A to L.cNavy, 0xFF4A3420 to L.cWarm, 0xFF20443A to L.cGreen)
private val inks: List<Pair<Long, String>> get() = listOf(0xFFFFFFFF to L.cWhite, 0xFFF4EFE6 to L.paper, 0xFFFFD43B to L.cGold)

@Composable
fun StyleSheet(c: Controller, ui: Ui) {
    val draft by c.draft.collectAsState()
    val d = draft ?: return
    var to by remember { mutableStateOf(c.draftScope) }
    val set = { st: app.deixis.core.TextStyle -> c.draft.value = st }
    GHead(L.themes)
    ThemesRow(c, ui, d) { t -> set(t.style) }
    Note(L.themesHint, Modifier.padding(bottom = T.gapS))
    GHead(L.quickEdit)
    Group {
        Cell(L.background, chevron = null) {
            Row(horizontalArrangement = Arrangement.spacedBy(T.gapXs)) { backgrounds.forEach { (v, n) -> Swatch(Color(v), d.background == v, L.bgNamed(n)) { set(d.copy(background = v)) } } }
        }
        Sep(T.gutter)
        Cell(L.textColor, chevron = null) {
            Row(horizontalArrangement = Arrangement.spacedBy(T.gapXs)) { inks.forEach { (v, n) -> Swatch(Color(v), d.color == v, L.colorNamed(n)) { set(d.copy(color = v)) } } }
        }
        Sep(T.gutter)
        Cell(L.textSize, chevron = null) {
            Stepper("${d.sizePercent.toInt()}", { set(d.copy(sizePercent = textSizeStep(d.sizePercent, up = false))) }, { set(d.copy(sizePercent = textSizeStep(d.sizePercent, up = true))) })
        }
        Sep(T.gutter)
        SwitchRow(L.shadow, d.shadow) { set(d.copy(shadow = it)) }
        Sep(T.gutter)
        SwitchRow(L.outline, d.outline) { set(d.copy(outline = it)) }
        Sep(T.gutter)
        Cell(L.allSettings, L.allSettingsSub, onClick = {
            ui.push(L.allStyleSettings) { DraftControls(c, ui) }
        })
    }
    GHead(L.applyTo)
    val scopes = Controller.StyleScope.entries
    val cue = c.preview.value ?: c.live.value
    val doc = if (cue?.source?.kind == Kind.SONG) L.wholeSong else L.wholeDoc
    Seg(listOf(L.thisSlide, doc, L.setlist, L.byDefault), scopes.indexOf(to), Modifier.fillMaxWidth().padding(bottom = T.gutter), scroll = true) { to = scopes[it]; c.draftScope = scopes[it] }
    Note(
        when (to) {
            Controller.StyleScope.SLIDE -> L.scopeSlide
            Controller.StyleScope.ITEM -> L.scopeItem
            Controller.StyleScope.SET -> L.scopeSet
            Controller.StyleScope.ALL -> L.scopeAll
        } + L.styleNoteSuffix,
        Modifier,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(T.gap)) {
        Btn(L.cancel, Modifier.weight(1f)) { c.cancelDraft(); ui.closeAll() }
        Btn(L.applyHall, Modifier.weight(1f), kind = BtnKind.TINT) { c.applyDraft(to); ui.closeAll(); ui.toast(L.styleLive) }
    }
}

/** Вся правка оформления во время показа: те же настройки, что у темы; видна в «Предпросмотре». */
@Composable
private fun DraftControls(c: Controller, ui: Ui) {
    val draft by c.draft.collectAsState()
    val d = draft ?: return
    SlideView(Slide.Text(L.sample), null, d, Modifier.padding(bottom = T.gutter))
    StyleControls(c, ui, d) { c.draft.value = it }
    Btn(L.done, kind = BtnKind.TINT) { ui.close() }
}

// ——— Библиотека: добавить ———

@Composable
fun AddSheet(c: Controller, ui: Ui) {
    val acts = LocalActs.current
    val st by c.settings.collectAsState()
    Group {
        Cell(L.newSong, kind = "song", onClick = { ui.push(L.newSong) { EditSheet(c, ui, Kind.SONG) } })
        Sep()
        Cell(L.newText, kind = "text", onClick = { ui.push(L.newText) { EditSheet(c, ui, Kind.TEXT) } })
        if (st.church) {
            Sep()
            Cell(L.biblePlace, L.biblePlaceSub, kind = "bible", onClick = { ui.closeAll(); ui.tab = AppTab.BIBLE })
        }
        Sep()
        Cell(L.phoneFiles, L.phoneFilesSub, "file", onClick = {
            ui.closeAll()
            acts.pick(arrayOf("*/*"), false) { ui.toast(L.addedItem(it.title)) }
        })
        if (st.church) {
            Sep()
            Cell(L.modules, L.modulesSub, "bible", onClick = { ui.push(L.modules) { BibleModulesSheet(c) } })
        }
    }
}

@Composable
fun BibleModulesSheet(c: Controller) {
    val modules by c.bibleModules.collectAsState()
    val acts = LocalActs.current
    Group {
        if (modules.isEmpty()) Cell(L.translationsLoading, chevron = null)
        modules.forEachIndexed { i, m ->
            if (i > 0) Sep()
            Cell(m.title, m.abbreviation + if (m.language.isNotBlank()) " · ${m.language}" else "", "bible", chevron = null) {
                IconBtn("trash", L.deleteNamed(m.title), P.current.red) { c.removeBible(m.fileName) }
            }
        }
    }
    Btn(L.addModule, icon = "plus") { acts.addBible() }
    Note(L.modulesNote)
}

// ——— Зрители ———

@Composable
fun Qr(text: String, size: androidx.compose.ui.unit.Dp = T.qr) {
    val matrix = remember(text) { qrMatrix(text) }
    Canvas(Modifier.size(size).clip(RoundedCornerShape(T.rField)).background(Color.White)) {
        val pad = this.size.width / 12f
        val cell = (this.size.width - 2 * pad) / matrix.size
        for (r in matrix.indices) for (col in matrix[r].indices) if (matrix[r][col]) {
            drawRect(Color.Black, Offset(pad + col * cell, pad + r * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

@Composable
fun ViewersBlock(c: Controller) {
    val p = P.current
    val url by c.viewUrl.collectAsState()
    val local by c.viewLocalUrl.collectAsState()
    val state by c.receiverState.collectAsState()
    val u = url
    if (u == null) {
        Group { Cell(L.viewersInBrowser, L.viewersInBrowserSub, "people", chevron = null) }
        return
    }
    Group {
        Row(Modifier.padding(T.gutter), horizontalArrangement = Arrangement.spacedBy(T.gutter), verticalAlignment = Alignment.CenterVertically) {
            Qr(u)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt(L.watchingNow, T.fSub, p.l2)
                Txt("${state?.viewers ?: 0}", T.fTitle, weight = FontWeight.Bold)
                Txt(L.viewersHint, T.fSub, p.l2)
            }
        }
        Sep(T.gutter)
        Cell(u, L.netAddress, chevron = null)
        local?.let { Sep(T.gutter); Cell(it, L.byName, chevron = null) }
    }
}

/** Сколько найденного показывает лист «Найти» сразу. */
private const val FIND_SHOWN = 60

/** «Доступ к этому экрану»: открытый, PIN один раз или PIN каждый раз, свой PIN. Данные экрана приходящим не раскрываются. */
@Composable
internal fun AccessBlock(ac: AccessControl, ui: Ui) {
    var pol by remember { mutableStateOf(ac.policy()) }
    var pin by remember { mutableStateOf(pol.fixedPin.orEmpty()) }
    GHead(L.accessTitle)
    val modes = listOf(
        app.deixis.core.AccessMode.PIN_ONCE to (L.accessOnce to L.accessOnceSub),
        app.deixis.core.AccessMode.PIN_ALWAYS to (L.accessAlways to L.accessAlwaysSub),
        app.deixis.core.AccessMode.OPEN to (L.accessOpen to L.accessOpenSub),
    )
    Seg(modes.map { it.second.first }, modes.indexOfFirst { it.first == pol.mode }.coerceAtLeast(0)) { i ->
        val next = pol.copy(mode = modes[i].first)
        if (ac.set(next)) pol = next
    }
    Note(modes.first { it.first == pol.mode }.second.second, Modifier.padding(top = T.gapS))
    if (pol.mode != app.deixis.core.AccessMode.OPEN) {
        Group(Modifier.padding(top = T.gap)) {
            Field(pin, L.accessPinHint, keyboard = androidx.compose.ui.text.input.KeyboardType.NumberPassword) { v -> pin = v.filter { it.isDigit() }.take(8) }
        }
        Btn(L.accessPinSave) {
            val next = pol.copy(fixedPin = pin.ifEmpty { null })
            if (ac.set(next)) { pol = next; ui.toast(L.accessPinSaved) } else ui.toast(L.accessPinBad)
        }
        Note(L.accessPinNote)
    }
}

/** «Мои устройства»: один ключ на всех своих устройствах — они входят друг в друга без PIN. Ключ по сети не ходит. */
@Composable
private fun EcosystemBlock(c: Controller, ui: Ui) {
    val st by c.settings.collectAsState()
    var key by remember(st.ecosystemKey) { mutableStateOf(st.ecosystemKey) }
    fun save(k: String) {
        if (k.isNotEmpty() && !app.deixis.core.Ecosystem.valid(k)) { ui.toast(L.ecoBad); return }
        c.setSettings { it.copy(ecosystemKey = k) }
        c.platform.access?.let { ac -> ac.set(ac.policy().copy(ecosystemKey = k.ifEmpty { null })) }
        ui.toast(L.saved)
    }
    GHead(L.ecoTitle)
    Group { Field(key, L.ecoHint) { key = it.trim() } }
    Row(Modifier.padding(top = T.gapS), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
        Btn(L.ecoCreate, Modifier.weight(1f)) { key = app.deixis.core.Ecosystem.newKey(); save(key) }
        Btn(L.save, Modifier.weight(1f), kind = BtnKind.TINT) { save(key) }
    }
    Note(L.ecoNote)
}
