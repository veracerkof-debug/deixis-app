package app.deixis.phone

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.deixis.core.Mode
import app.deixis.core.HolyricsKey
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.selection.selectable
import kotlinx.coroutines.delay
import kotlin.math.abs

enum class AppTab(val icon: String) {
    SHOW("show"), BIBLE("bible"), LIBRARY("lib"), LESSONS("quiz"), SETLISTS("list"), DEVICES("devs"), LIGHTS("light");

    val title: String get() = when (this) { SHOW -> L.tabShow; BIBLE -> L.tabBible; LIBRARY -> L.tabLibrary; LESSONS -> L.tabLessons; SETLISTS -> L.tabSets; DEVICES -> L.tabDevices; LIGHTS -> L.tabLight }
}

/** Шторка: заголовок и содержимое. */
class SheetSpec(val title: String, val big: Boolean = false, val content: @Composable ColumnScope.() -> Unit)

/** Куда шторка принимает закреплённую панель действий ([SheetFooter]); null — шторки нет. */
internal val LocalSheetFooter = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.MutableState<(@Composable () -> Unit)?>?> { null }

/**
 * Главные кнопки шторки («Сохранить», «В зал»): закрепляются у нижнего края и не уезжают вместе с длинным списком —
 * иначе их приходится искать в самом конце. Вне шторки рисуются на месте.
 */
@Composable
fun SheetFooter(content: @Composable () -> Unit) {
    val slot = LocalSheetFooter.current
    if (slot == null) { content(); return }
    val latest = androidx.compose.runtime.rememberUpdatedState(content)
    androidx.compose.runtime.DisposableEffect(slot) {
        slot.value = { latest.value() }
        onDispose { slot.value = null }
    }
}

/** Слайд во весь экран: «Сейчас», «Предпросмотр» или элемент библиотеки со своим указателем. */
sealed interface FullSpec {
    data object Live : FullSpec
    data object Preview : FullSpec
    data class Local(val cue: Cue) : FullSpec
    /** Предпросмотр видео: играет на телефоне, «В зал» — с того же места. */
    data class Video(val cue: Cue) : FullSpec
}

internal data class ToastMsg(val id: Long, val text: String)

/** Состояние экрана пульта: вкладка, шторка, полноэкранный слайд, тосты. Вывод от него не зависит. */
class Ui {
    var tab by mutableStateOf(AppTab.SHOW)
    private val stack = mutableStateListOf<SheetSpec>()
    val sheet: SheetSpec? get() = stack.lastOrNull()
    var full by mutableStateOf<FullSpec?>(null)
    /** Чтение урока книги на весь экран ([BookReaderScreen]). */
    var reader by mutableStateOf(false)
    /** Учебник как сайт внутри пульта ([TextbookWebScreen]). */
    var web by mutableStateOf(false)
    internal val toasts = mutableStateListOf<ToastMsg>()
    private var toastId = 0L

    /** Развёрнутый элемент сетлиста. */
    var open by mutableStateOf<String?>(null)
    var listSeg by mutableStateOf(0)
    var libSeg by mutableStateOf<Kind?>(null)
    var libQuery by mutableStateOf("")
    /** Окно Holyrics (церковный раздел). */
    var holyrics by mutableStateOf(false)
    /** Тема, которую тащат из панели тем на песню или слайд. */
    val themeDrag = ThemeDrag()

    /** [big] — широкое окно на компьютере (настройки: меню слева, страница справа); на телефоне не меняет ничего. */
    fun sheet(title: String, big: Boolean = false, content: @Composable ColumnScope.() -> Unit) { stack.clear(); stack += SheetSpec(title, big, content) }
    /** Шторка поверх шторки (например PIN из «Подключить»): закрытие возвращает к прежней. */
    fun push(title: String, content: @Composable ColumnScope.() -> Unit) { stack += SheetSpec(title, stack.lastOrNull()?.big ?: false, content) }
    fun close() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    fun closeAll() = stack.clear()

    fun toast(text: String) { toasts += ToastMsg(++toastId, text) }
}

val LocalUi = staticCompositionLocalOf { Ui() }

@Composable
fun DeixisPhone(controller: Controller, holyrics: HolyricsSource, ui: Ui) {
    val settings by controller.settings.collectAsState()
    val live by controller.live.collectAsState()
    val outputs by controller.outputs.collectAsState()
    // Тема пульта своя и сама не меняется; тёмная на время показа — только если её включили в настройках.
    val showing = live != null && outputs.isNotEmpty()
    val theme = if (settings.darkDuringShow && showing && (settings.theme == "light" || settings.theme == "paper")) "dark" else settings.theme
    LaunchedEffect(controller) { controller.messages.collect { ui.toast(it) } }
    val info by controller.receiverInfo.collectAsState()
    val testRatio by controller.testRatio.collectAsState()
    val profile by controller.profiles.collectAsState()
    val lang by I18n.flow.collectAsState()
    CompositionLocalProvider(P provides paletteOf(theme, profile.current.accent), LocalScreenRatio provides (testRatio ?: screenRatio(info)), LocalUi provides ui, LocalPlatform provides controller.platform, LocalActs provides rememberActs(controller, ui), LocalBackgrounds provides { sha -> controller.localFile(sha) }, LocalLogoStyle provides settings.logo, LocalLogoImage provides settings.logoImage) {
        // Другой профиль — экраны пульта начинаются заново: ничего из прежнего профиля не остаётся на виду.
        // Другой язык — тоже: все строки читаются заново.
        key(profile.current.id, lang) { Root(controller, holyrics, ui) }
    }
}

@Composable
private fun Root(c: Controller, h: HolyricsSource, ui: Ui) {
    val p = P.current
    val settings by c.settings.collectAsState()
    LaunchedEffect(settings.church, settings.workMode) {
        // Пульт Holyrics — часть церковного раздела: без раздела режим возвращается к Deixis.
        if (!settings.church && settings.workMode == WorkMode.HOLYRICS) c.setSettings { it.copy(workMode = WorkMode.DEIXIS) }
        if (!settings.church && ui.tab == AppTab.BIBLE) ui.tab = AppTab.SHOW
        // Режим обучения выключен: вкладки «Уроки» нет, а урок на экране зала не ведётся.
        if (!settings.education && ui.tab == AppTab.LESSONS) ui.tab = AppTab.SHOW
    }
    // Первый запуск: короткое знакомство; «Позже» откладывает до следующего раза в настройках профиля.
    var skipped by remember { mutableStateOf(false) }
    LaunchedEffect(settings.registered, skipped) { if (!settings.registered && !skipped) ui.sheet(L.regTitle) { RegisterSheet(c, ui) { skipped = true } } }
    val needPin by c.needPin.collectAsState()
    LaunchedEffect(needPin) { needPin?.let { t -> ui.push(L.pinFromScreen) { PinSheet(c, t) } } }
    // Кто-то ввёл верный PIN на экране этого пульта: оператор решает здесь (или на самом экране).
    val approvals by c.approvals.collectAsState()
    val asking = approvals.firstOrNull()
    LaunchedEffect(asking?.request?.id) { asking?.let { a -> ui.push(L.newConnect) { ApproveSheet(c, a) } } }
    UpdatesEffects(c, ui)
    // Education/Teacher/Student: лицензия со сроком (без неё после пробного срока программа не работает).
    val edId = c.platform.edition.id
    val licenseGate = remember { if (app.deixis.core.License.required(edId)) LicenseGate(c.platform.prefs("license"), edId) else null }
    LicenseHolder.gate = licenseGate
    licenseGate?.let { LicenseEffects(it) }

    // «Библия» — церковный раздел: без него вкладки нет. В режиме пульта Holyrics она остаётся: стихи идут в Holyrics.
    val holyricsMode = settings.workMode == WorkMode.HOLYRICS
    // Education: учебник первым («в центре»); ученик не ведёт сетлисты — это дело учителя.
    val textbookFirst = c.platform.edition.textbookFixed
    val tabs = remember(settings.church, settings.education, settings.role) {
        AppTab.entries.filter { (settings.church || it != AppTab.BIBLE) && (settings.education || it != AppTab.LESSONS) && (c.isTeacher || it != AppTab.SETLISTS) && (lightTabVisible(c.platform.edition) || it != AppTab.LIGHTS) }
            .let { l -> if (textbookFirst) l.sortedBy { if (it == AppTab.LESSONS) 0 else 1 } else l }
    }
    // Education открывается на учебнике один раз при запуске.
    LaunchedEffect(Unit) { if (textbookFirst) ui.tab = AppTab.LESSONS }
    // Пульт Holyrics опрашивает Holyrics, только пока выбран этот режим.
    val holyricsOn = h.status.collectAsState().value is HolyricsStatus.On
    LaunchedEffect(holyricsMode, holyricsOn) { h.setRemote(holyricsMode && holyricsOn) }
    // Набор вкладок меняется (режим Holyrics, церковный раздел, профиль) — листалка создаётся заново под новый набор:
    // прежняя ещё помнит старое число страниц и обратилась бы к вкладке, которой уже нет.
    val pager = key(tabs) { rememberPagerState(initialPage = tabs.indexOf(ui.tab).coerceAtLeast(0)) { tabs.size } }
    Box(Modifier.fillMaxSize().background(p.bg)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val rail = maxWidth >= 1024.dp
            if (rail) Row(Modifier.fillMaxSize()) {
                Tabs(ui, tabs, pager, vertical = true)
                Box(Modifier.width(T.hair).fillMaxHeight().background(p.sep))
                Box(Modifier.weight(1f)) { Pages(c, h, ui, tabs, pager); HallBlack(c, h, ui, holyricsMode); TransferBar(c, Modifier.align(Alignment.BottomCenter)); SyncOfferBar(c, Modifier.align(Alignment.BottomCenter)) }
            } else Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { Pages(c, h, ui, tabs, pager); HallBlack(c, h, ui, holyricsMode) }
                SyncOfferBar(c)
                TransferBar(c)
                Tabs(ui, tabs, pager, vertical = false)
            }
        }
        FullHost(c, ui)
        if (ui.reader) BookReaderScreen(c, ui)
        if (ui.web) TextbookWebScreen(c, ui)
        SheetHost(ui)
        Toasts(ui)
        ThemeGhost(ui.themeDrag)
        licenseGate?.let { LicenseBar(it); LicenseWall(it, c.platform.edition.appName) }
    }
    if (ui.holyrics) HolyricsDialog(h) { ui.holyrics = false }
    BackHandlerOn(enabled = ui.sheet != null || ui.full != null || ui.reader || ui.web) {
        if (ui.sheet != null) ui.close() else if (ui.full != null) ui.full = null else if (ui.web) ui.web = false else ui.reader = false
    }
}

/**
 * Полоса загрузки внизу пульта: что передаётся на экран, сколько процентов, скорость и сколько ждать. Только на пульте,
 * в зал она не выходит (DESIGN.md: на выводе никогда нет интерфейса). Оператор включил другой элемент — полоса уходит,
 * а передача продолжается в фоне; новая передача снова показывает полосу.
 */
@Composable
fun TransferBar(c: Controller, modifier: Modifier = Modifier) {
    val p = P.current
    val transfers by c.transfers.collectAsState()
    val live by c.live.collectAsState()
    val cur = transfers.values.firstOrNull { !it.queued && !it.preparing } ?: transfers.values.firstOrNull { !it.queued }
    val key = cur?.let { it.outputId + "/" + it.itemId }
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    val liveId = live?.source?.itemId
    var seenLive by remember { mutableStateOf(liveId) }
    // Включили другой элемент: полоса этих передач убирается (загрузка идёт дальше), чтобы не отвлекать от показа.
    LaunchedEffect(liveId) {
        if (liveId != seenLive) {
            seenLive = liveId
            hidden = hidden + transfers.filterValues { !it.queued }.keys
        }
    }
    LaunchedEffect(transfers.isEmpty()) { if (transfers.isEmpty()) hidden = emptySet() }
    // Последнее показанное держится, пока полоса уезжает.
    var shown by remember { mutableStateOf<Controller.Transfer?>(null) }
    if (cur != null) shown = cur
    AnimatedVisibility(cur != null && key !in hidden, modifier, enter = fadeIn(tween(T.mid, easing = T.eOut)), exit = fadeOut(tween(T.mid, easing = T.eIn))) {
        val t = shown ?: return@AnimatedVisibility
        val frac by animateFloatAsState(t.percent / 100f, tween(T.mid, easing = T.eOut), label = "transfer")
        val eta = t.etaSec?.let { sec -> L.etaLeft(if (sec >= 60) "%d:%02d".format(sec / 60, sec % 60) else "$sec ${L.secShort}") }
        val speed = t.speed.takeIf { it > 0 && !t.preparing }?.let { L.perSec(mb(it)) }
        Column(Modifier.fillMaxWidth().background(p.bg).padding(horizontal = T.gutter, vertical = T.gapS)) {
            Txt(L.transferBar(t.title, t.percent, speed, eta), T.fLabel, p.l2, lines = 1)
            Box(Modifier.padding(top = T.gapS).fillMaxWidth().height(T.progressLine).clip(RoundedCornerShape(T.rPill)).background(p.fill)) {
                Box(Modifier.fillMaxWidth(frac).height(T.progressLine).clip(RoundedCornerShape(T.rPill)).background(p.tint))
            }
        }
    }
}

/** Плашка после подключения к экрану: «Синхронизировать текущий сетлист?» — файлы уходят на экран заранее, только с согласия. */
@Composable
fun SyncOfferBar(c: Controller, modifier: Modifier = Modifier) {
    val p = P.current
    val offer by c.syncOffer.collectAsState()
    var shown by remember { mutableStateOf("") }
    offer?.let { shown = it }
    AnimatedVisibility(offer != null, modifier, enter = fadeIn(tween(T.mid, easing = T.eOut)), exit = fadeOut(tween(T.mid, easing = T.eIn))) {
        Column(Modifier.fillMaxWidth().background(p.cell).padding(horizontal = T.gutter, vertical = T.gapS)) {
            Txt(L.syncOffer(shown), T.fBody, p.ink)
            Row(Modifier.padding(top = T.gapS), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                Btn(L.syncYes, Modifier.weight(1f), kind = BtnKind.TINT) { c.answerSyncOffer(true) }
                Btn(L.syncNo, Modifier.weight(1f)) { c.answerSyncOffer(false) }
            }
        }
    }
}

/**
 * «Чёрный экран» с любой вкладки (DESIGN.md: аварийное действие доступно с любого экрана пульта). На «Показе» и
 * в «Библии» он в своей полосе; на остальных вкладках — круглой кнопкой в углу, пока есть куда показывать.
 */
@Composable
private fun BoxScope.HallBlack(c: Controller, h: HolyricsSource, ui: Ui, holyricsMode: Boolean) {
    if (ui.tab == AppTab.SHOW || ui.tab == AppTab.BIBLE) return
    val p = P.current
    val outputs by c.outputs.collectAsState()
    val mode by c.mode.collectAsState()
    val keys by h.keys.collectAsState()
    val holyricsOn = h.status.collectAsState().value is HolyricsStatus.On
    if (if (holyricsMode) !holyricsOn else outputs.isEmpty()) return
    val on = if (holyricsMode) HolyricsKey.F10 in keys else mode == Mode.BLACK
    Box(
        Modifier.align(Alignment.BottomEnd).padding(T.gutter).size(T.barKey).clip(RoundedCornerShape(T.rPill))
            .background(if (on) p.tint else p.cell).border(T.hair, p.sep, RoundedCornerShape(T.rPill))
            .press(label = if (holyricsMode) L.f10Black else L.blackScreen) { if (holyricsMode) h.toggleKey(HolyricsKey.F10) else c.mode(Mode.BLACK) }
            .semantics { selected = on },
        contentAlignment = Alignment.Center,
    ) { Icon("black", if (on) p.onTint else p.ink, T.barIcon) }
}

/**
 * Вкладки листаются смахиванием, как страницы: соседняя выезжает за пальцем. Касание вкладки или переход
 * из кода (ui.tab) доводит страницу плавно. Пока тему несут из панели, страницы не листаются.
 */
@Composable
private fun Pages(c: Controller, h: HolyricsSource, ui: Ui, tabs: List<AppTab>, pager: PagerState) {
    LaunchedEffect(ui.tab, tabs) {
        val i = tabs.indexOf(ui.tab)
        if (i >= 0 && i != pager.targetPage) pager.animateScrollToPage(i, animationSpec = tween(T.slow, easing = T.eOut))
    }
    LaunchedEffect(pager, tabs) {
        snapshotFlow { pager.settledPage }.collect { i -> tabs.getOrNull(i)?.let { if (ui.tab != it) ui.tab = it } }
    }
    HorizontalPager(pager, Modifier.fillMaxSize(), key = { tabs.getOrNull(it) ?: it }, userScrollEnabled = ui.themeDrag.dragged == null) { i ->
        tabs.getOrNull(i)?.let { Screen(c, h, ui, it) }
    }
}

@Composable
private fun Screen(c: Controller, h: HolyricsSource, ui: Ui, tab: AppTab) {
    when (tab) {
        AppTab.SHOW -> ShowScreen(c, h, ui)
        AppTab.BIBLE -> BibleScreen(c, ui)
        AppTab.LIBRARY -> if (holyricsMode(c)) HolyricsLibraryScreen(h, ui) else LibraryScreen(c, h, ui)
        AppTab.LESSONS -> LessonsScreen(c, ui)
        AppTab.SETLISTS -> if (holyricsMode(c)) HolyricsPlaylistsScreen(h, ui) else SetlistsScreen(c, ui)
        AppTab.DEVICES -> DevicesScreen(c, h, ui)
        AppTab.LIGHTS -> LightScreen(c)
    }
}

@Composable
private fun Tabs(ui: Ui, tabs: List<AppTab>, pager: PagerState, vertical: Boolean) {
    val p = P.current
    val content: @Composable (AppTab, Modifier) -> Unit = { t, m ->
        // Отметка идёт за страницей, пока её листают пальцем, а не ждёт остановки.
        val on = tabs.getOrNull(pager.targetPage) == t
        val color by animateColorAsState(if (on) p.tint else p.l2, tween(T.mid, easing = T.eOut), label = "tab")
        val lift by animateFloatAsState(if (on) T.tabLift else 1f, tween(T.mid, easing = T.eSpring), label = "tabLift")
        Column(
            m.heightIn(min = if (vertical) 64.dp else T.tabMin).selectable(selected = on, role = Role.Tab) { ui.tab = t; ui.closeAll() }.padding(top = 7.dp, bottom = T.gapS),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(T.gapXs),
        ) {
            Box(Modifier.scale(lift)) { Icon(t.icon, color) }
            Txt(t.title, T.fTab, color, lines = 1)
        }
    }
    if (vertical) Column(Modifier.width(92.dp).fillMaxHeight().background(p.cell).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(T.gapS)) {
        tabs.forEach { content(it, Modifier.fillMaxWidth()) }
    } else Column(Modifier.fillMaxWidth().background(p.cell)) {
        Box(Modifier.fillMaxWidth().height(T.hair).background(p.sep))
        Row(Modifier.fillMaxWidth()) { tabs.forEach { content(it, Modifier.weight(1f)) } }
    }
}

// ——— Шторки ———

@Composable
private fun SheetHost(ui: Ui) {
    val p = P.current
    val spec = ui.sheet
    // Последняя открытая шторка держится, пока уезжает.
    var shown by remember { mutableStateOf<SheetSpec?>(null) }
    if (spec != null) shown = spec
    AnimatedVisibility(spec != null, enter = fadeIn(tween(T.mid, easing = T.eOut)), exit = fadeOut(tween(T.mid, easing = T.eIn))) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = T.scrim))
                .clickable(remember { MutableInteractionSource() }, null) { ui.close() },
        )
    }
    // Шторку тянут вниз за ручку или заголовок: она идёт за пальцем; отпустили далеко или резко — закрывается.
    val pull = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(spec) { if (spec != null) pull.snapTo(0f) }
    val density = LocalDensity.current
    val far = with(density) { T.sheetDismiss.toPx() }
    val drag = Modifier.draggable(
        rememberDraggableState { d -> scope.launch { pull.snapTo((pull.value + d).coerceAtLeast(0f)) } },
        Orientation.Vertical,
        onDragStopped = { v ->
            if (pull.value > far || v > T.flingClose) ui.close()
            else pull.animateTo(0f, tween(T.mid, easing = T.eSpring))
        },
    )
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 1024.dp
        val maxH = maxHeight * 0.88f
        AnimatedVisibility(
            spec != null,
            enter = if (wide) fadeIn(tween(T.slow, easing = T.eOut)) + scaleIn(tween(T.slow, easing = T.eOut), initialScale = 0.96f)
            else slideInVertically(tween(T.slow, easing = T.eOut)) { it },
            exit = if (wide) fadeOut(tween(T.mid, easing = T.eIn)) else slideOutVertically(tween(T.mid, easing = T.eIn)) { it },
        ) {
            val s = shown ?: return@AnimatedVisibility
            Box(Modifier.fillMaxSize(), contentAlignment = if (wide) Alignment.Center else Alignment.BottomCenter) {
            val shape = if (wide) RoundedCornerShape(T.rBtn) else RoundedCornerShape(topStart = T.rBtn, topEnd = T.rBtn)
            Column(
                Modifier.then(if (wide) Modifier.widthIn(max = if (s.big) 1040.dp else 720.dp).padding(24.dp) else Modifier.fillMaxWidth())
                    .offset { IntOffset(0, if (wide) 0 else pull.value.roundToInt()) }
                    .heightIn(max = maxH).clip(shape).background(p.bg)
                    .clickable(remember { MutableInteractionSource() }, null) {}
                    .safeDrawingPadding().imePadding(),
            ) {
                if (!wide) Box(
                    Modifier.fillMaxWidth().then(drag).padding(top = 8.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(T.grabW, T.grabH).clip(RoundedCornerShape(T.rPill)).background(p.l3)) }
                // Шторка поверх шторки (PIN из «Подключить») въезжает сбоку; возврат — так же мягко.
                AnimatedContent(
                    s, label = "sheet",
                    transitionSpec = {
                        (fadeIn(tween(T.mid, easing = T.eOut)) + slideInHorizontally(tween(T.mid, easing = T.eOut)) { it / 8 }) togetherWith
                            fadeOut(tween(T.fast, easing = T.eIn)) using SizeTransform(clip = false) { _, _ -> tween(T.mid, easing = T.eOut) }
                    },
                ) { cur ->
                    val footer = remember(cur) { mutableStateOf<(@Composable () -> Unit)?>(null) }
                    Column {
                        Row(Modifier.fillMaxWidth().then(if (wide) Modifier else drag).padding(start = T.gutter, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Txt(cur.title, T.fSheet, weight = FontWeight.Bold, modifier = Modifier.weight(1f), lines = 1)
                            IconBtn("close", L.close) { ui.close() }
                        }
                        // Прокручивается только содержимое; панель действий (если есть) остаётся под ним на виду.
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = T.gutter, end = T.gutter, bottom = 20.dp)) {
                            CompositionLocalProvider(LocalSheetFooter provides footer) { cur.content(this) }
                        }
                        footer.value?.let { f ->
                            Box(Modifier.fillMaxWidth().background(p.bg)) {
                                Sep(0.dp)
                                Box(Modifier.fillMaxWidth().padding(start = T.gutter, end = T.gutter, top = T.gap, bottom = T.gap)) { f() }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

// ——— Тосты: коротко, сверху, только на пульте ———

@Composable
private fun Toasts(ui: Ui) {
    val p = P.current
    Column(
        Modifier.fillMaxWidth().safeDrawingPadding().padding(top = T.gap, start = T.gutter, end = T.gutter),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(T.gapS),
    ) {
        ui.toasts.takeLast(3).forEach { t ->
            androidx.compose.runtime.key(t.id) {
                // Тост спускается сверху с лёгким отскоком и уходит, тая.
                val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                LaunchedEffect(t.id) {
                    delay(maxOf(1900L, t.text.length * 60L))
                    shown.targetState = false
                    delay(T.mid.toLong())
                    ui.toasts.remove(t)
                }
                AnimatedVisibility(
                    shown,
                    enter = fadeIn(tween(T.mid, easing = T.eOut)) + slideInVertically(tween(T.slow, easing = T.eSpring)) { -it } + scaleIn(tween(T.slow, easing = T.eSpring), T.popFrom),
                    exit = fadeOut(tween(T.mid, easing = T.eIn)) + scaleOut(tween(T.mid, easing = T.eIn), T.popFrom),
                ) {
                    Box(Modifier.clip(RoundedCornerShape(T.rPill)).background(p.ink).padding(horizontal = T.gutter, vertical = T.gap)) {
                        Txt(t.text, T.fPill, p.bg, FontWeight.Medium)
                    }
                }
            }
        }
    }
}

// ——— Жесты: касание и смахивания (DESIGN.md → «Карта жестов») ———

/** Касание и смахивание в четыре стороны. Порог — 40 dp, касание — сдвиг меньше 10 dp. */
@Composable
fun Modifier.swipes(
    onTap: (() -> Unit)? = null, onLeft: (() -> Unit)? = null, onRight: (() -> Unit)? = null,
    onUp: (() -> Unit)? = null, onDown: (() -> Unit)? = null,
): Modifier {
    val tap by rememberUpdatedState(onTap)
    val left by rememberUpdatedState(onLeft)
    val right by rememberUpdatedState(onRight)
    val up by rememberUpdatedState(onUp)
    val down by rememberUpdatedState(onDown)
    val density = LocalDensity.current
    val far = with(density) { 40.dp.toPx() }
    val near = with(density) { 10.dp.toPx() }
    return this.pointerInput(Unit) {
        awaitEachGesture {
            val start = awaitFirstDown(requireUnconsumed = false).position
            var end = start
            while (true) {
                val e = awaitPointerEvent()
                val ch = e.changes.firstOrNull() ?: break
                end = ch.position
                if (!ch.pressed) break
                // Свой жест: прокрутка списка и листание вкладок вокруг не перехватывают горизонтальное смахивание.
                val hx = abs(end.x - start.x)
                if (hx > near || ((left != null || right != null) && hx > 0f && hx >= abs(end.y - start.y))) ch.consume()
            }
            val dx = end.x - start.x
            val dy = end.y - start.y
            when {
                abs(dx) < near && abs(dy) < near -> tap?.invoke()
                abs(dx) > abs(dy) && abs(dx) > far -> if (dx < 0) left?.invoke() else right?.invoke()
                abs(dy) > far -> if (dy < 0) up?.invoke() else down?.invoke()
            }
        }
    }
}

@Composable
fun Spacer16() = Spacer(Modifier.height(T.gutter))

/** Выбран режим «Пульт Holyrics». */
@Composable
private fun holyricsMode(c: Controller): Boolean = c.settings.collectAsState().value.workMode == WorkMode.HOLYRICS
