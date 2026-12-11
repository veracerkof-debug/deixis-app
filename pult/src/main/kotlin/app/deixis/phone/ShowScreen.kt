package app.deixis.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.selected
import app.deixis.core.Mode
import app.deixis.core.VideoAction

val Kind.icon: String
    get() = when (this) {
        Kind.PRESENTATION -> "pres"
        Kind.VIDEO -> "media"
        Kind.PHOTO -> "photo"
        Kind.FILE -> "file"
        Kind.SONG -> "song"
        Kind.TEXT -> "text"
        Kind.BIBLE -> "bible"
        Kind.COUNTDOWN -> "clock"
    }

fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

fun slidesText(n: Int) = L.slidesN(n)

/** Подпись элемента: первая строка песни, число слайдов, длительность. */
fun subOf(c: Controller, it: LibItem): String = when (it.kind) {
    Kind.SONG, Kind.TEXT -> it.slides.firstOrNull()?.lineSequence()?.firstOrNull().orEmpty()
    Kind.BIBLE -> it.bible?.modules?.joinToString(" · ") { m -> m.substringBefore('.') }.orEmpty()
    Kind.PRESENTATION, Kind.FILE -> {
        val pages = if (it.mime == "application/pdf") it.pages else c.data.value.conversions[it.id]?.pages ?: 0
        when {
            pages > 0 && it.kind == Kind.FILE -> L.pagesN(pages)
            pages > 0 -> slidesText(pages)
            else -> L.convertOnShow
        }
    }
    Kind.VIDEO -> if (it.durationMs > 0) clock(it.durationMs) else L.tVideo
    Kind.COUNTDOWN -> it.countdown?.let { s -> listOfNotNull(s.title, s.label).joinToString(" · ") }.orEmpty()
    Kind.PHOTO -> if (it.title.lowercase().let { t -> t.endsWith(".heic") || t.endsWith(".heif") }) L.heicNote else L.tPhoto
}

@Composable
fun ShowScreen(c: Controller, h: HolyricsSource, ui: Ui) {
    val p = P.current
    // Режим «Пульт Holyrics» (выбран в «Устройствах»): главный экран — Holyrics, его показ и плейлист.
    val holyricsRemote = c.settings.collectAsState().value.workMode == WorkMode.HOLYRICS
    Column(Modifier.fillMaxSize()) {
        TopBar(c, ui)
        UpdateBar()
        TuneBar(c, ui)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val w = maxWidth
            val tall = maxHeight > 500.dp
            val height = maxHeight
            if (w >= 900.dp && c.platform.features.desktop && !holyricsRemote) DesktopShow(c, h, ui)
            else if (w >= 700.dp) Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(minOf(w * 0.42f, 440.dp)).fillMaxHeight()) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        // Два окна друг под другом должны поместиться в колонку вместе с панелью кнопок.
                        val col = minOf(w * 0.42f, 440.dp) - T.gutter * 2
                        val each = (height - T.barKey - MONITOR_CHROME * 2) / 2
                        val slotMin = if (tall && each > 0.dp) col / each else 1f
                        if (holyricsRemote) HolyricsLiveCard(h) else CompositionLocalProvider(LocalSlotMin provides maxOf(1f, slotMin)) { Monitors(c, ui, stacked = tall) }
                    }
                    if (holyricsRemote) HolyricsKeys(h) else ControlBar(c, ui)
                }
                Box(Modifier.width(T.hair).fillMaxHeight().background(p.sep))
                Box(Modifier.weight(1f)) { if (holyricsRemote) HolyricsPlaylistPane(h, ui) else ShowBody(c, h, ui) }
            } else Column(Modifier.fillMaxSize()) {
                if (holyricsRemote) HolyricsLiveCard(h) else Monitors(c, ui, stacked = false)
                Box(Modifier.weight(1f)) { if (holyricsRemote) HolyricsPlaylistPane(h, ui) else ShowBody(c, h, ui) }
                if (holyricsRemote) HolyricsKeys(h) else ControlBar(c, ui)
            }
        }
    }
}

/** Под окнами показа: сетлист и панель тем — узкой полосой справа, на всё место или спрятанная в значок. */
@Composable
private fun ShowBody(c: Controller, h: HolyricsSource, ui: Ui) {
    val st by c.settings.collectAsState()
    when (st.themePanel) {
        ThemePanel.FULL -> ThemeGrid(c, h, ui)
        ThemePanel.STRIP -> SetlistPane(c, ui) { ThemeStrip(c, h, ui) }
        ThemePanel.HIDDEN -> SetlistPane(c, ui)
    }
}

// ——— Верх: знак, экраны, «Подключить», настройки ———

@Composable
private fun TopBar(c: Controller, ui: Ui) {
    val outputs by c.outputs.collectAsState()
    val state by c.receiverState.collectAsState()
    val viewUrl by c.viewUrl.collectAsState()
    Row(
        Modifier.fillMaxWidth().heightIn(min = T.topMin).padding(start = T.gutter, end = 8.dp, top = T.gap, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Mark()
        // Профилей несколько — на главном видно, какой открыт; касание — сменить.
        val book by c.profiles.collectAsState()
        if (book.list.size > 1) Txt(
            book.current.name, T.fSub, P.current.tintText, FontWeight.SemiBold, lines = 1,
            modifier = Modifier.widthIn(max = T.profileMax).clip(RoundedCornerShape(T.rPill)).background(P.current.tint.copy(alpha = T.devFill))
                .press(label = L.profileNamed(book.current.name), onClick = { ui.sheet(L.profiles) { ProfilesSheet(c, ui) } })
                .padding(horizontal = T.gap, vertical = T.gapXs),
        )
        Row(Modifier.weight(1f).hScroll(), horizontalArrangement = Arrangement.spacedBy(T.gapXs, Alignment.End)) {
            val live by c.live.collectAsState()
            val mode by c.mode.collectAsState()
            val onAir = live != null && mode == Mode.NORMAL
            outputs.forEach { o -> Dev(c.iconOf(o.target), o.state, "${c.nameOf(o.target, o.info)}: ${o.state.text}" + if (onAir && o.state == OutState.ONLINE) L.showingSuffix else "", onAir = onAir) { ui.tab = AppTab.DEVICES } }
            if (viewUrl != null) Dev("people", OutState.ONLINE, L.viewersN(state?.viewers ?: 0), count = state?.viewers ?: 0) { ui.tab = AppTab.DEVICES }
        }
        // Помощник — небольшая кнопка, а не плашка посреди экрана.
        if (c.settings.collectAsState().value.let { !it.volunteer && it.workMode != WorkMode.HOLYRICS })
            IconBtn("spark", L.assistant) { ui.sheet(L.assistant) { AssistantChooser(c, ui) } }
        // С меткой профиля места мало: «Подключить» — одним значком, иначе он вытесняет «Настройки» за край.
        Pill(if (outputs.isEmpty() && book.list.size <= 1) L.connect else "", "wifi", tint = true, label = L.connect) { ui.sheet(L.connect) { ConnectSheet(c, ui) } }
        // Красная точка: есть новая версия, она скачивается или ждёт установки.
        val upd by LocalHost.current.updates.state.collectAsState()
        androidx.compose.foundation.layout.Box {
            IconBtn("gear", L.settings) { ui.sheet(L.settings, big = c.platform.features.desktop) { SettingsSheet(c) } }
            if (updatePending(upd)) androidx.compose.foundation.layout.Box(
                Modifier.align(Alignment.TopEnd).padding(top = T.gapS, end = T.gapS).size(T.gap).clip(RoundedCornerShape(T.rPill)).background(P.current.red),
            )
        }
    }
}

/** Значок экрана в полосе: на связи, доставляются файлы (кольцо), нет связи (бледный), нужен PIN (точка). */
@Composable
private fun Dev(icon: String, state: OutState, label: String, count: Int = -1, onAir: Boolean = false, onClick: () -> Unit) {
    val p = P.current
    // Экран на связи — значок акцентом в мягком круге; пока идёт показ, у значка красная точка «в эфире».
    val connected = count < 0 && (state == OutState.ONLINE || state == OutState.SYNC)
    val ring by androidx.compose.animation.animateColorAsState(if (connected) p.tint.copy(alpha = T.devFill) else p.tint.copy(alpha = 0f), tween(T.mid, easing = T.eOut), label = "dev")
    Box(Modifier.size(T.dev).clip(RoundedCornerShape(T.rPill)).background(ring).press(label = label, onClick = onClick), contentAlignment = Alignment.Center) {
        if (state == OutState.SYNC || state == OutState.CONNECTING) {
            val spin = rememberInfiniteTransition(label = "sync")
            val a by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(T.spin, easing = LinearEasing), RepeatMode.Restart), label = "spin")
            Canvas(Modifier.fillMaxSize().padding(3.dp).rotate(a)) {
                drawArc(p.tint, 0f, 270f, false, style = Stroke(2.dp.toPx()))
            }
        }
        Icon(icon, when { state == OutState.OFFLINE -> p.l3; connected -> p.tintText; else -> p.ink })
        if (connected && onAir) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(8.dp).clip(RoundedCornerShape(T.rPill)).background(p.live))
        if (state == OutState.PIN) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(8.dp).clip(RoundedCornerShape(T.rPill)).background(p.red))
        if (count >= 0) Box(Modifier.align(Alignment.BottomEnd).clip(RoundedCornerShape(T.rPill)).background(p.ink).padding(horizontal = 4.dp)) {
            Txt("$count", T.fNum, p.bg, FontWeight.Bold)
        }
    }
}

// ——— «Сейчас» и «Предпросмотр» ———

@Composable
internal fun Monitors(c: Controller, ui: Ui, stacked: Boolean) {
    val p = P.current
    val live by c.live.collectAsState()
    val preview by c.preview.collectAsState()
    val draft by c.draft.collectAsState()
    val mode by c.mode.collectAsState()
    val state by c.receiverState.collectAsState()
    val progress by c.busy.collectAsState()
    val data by c.data.collectAsState()
    val settings by c.settings.collectAsState()
    // Оформление считается здесь, от прочитанных состояний: лямбды окон ниже Compose может не вызывать
    // заново, и тема, сменённая из панели или «Вида», иначе не видна в «Сейчас».
    val liveStyle = remember(live, data, settings) { c.styleFor(live) }
    val shownPre = preview ?: if (draft != null) live else null
    val preStyle = remember(shownPre, data, settings, draft) { c.styleFor(shownPre, withDraft = true) }
    val liveName = when (mode) {
        Mode.BLACK -> L.blackScreen
        Mode.LOGO -> L.logo
        Mode.CLEAR -> L.cleared
        Mode.AWAY -> L.awayNow
        Mode.NORMAL -> live?.let { l -> if (l.source.slides.size > 1) "${l.source.title} · ${l.index + 1}/${l.source.slides.size}" else l.source.title } ?: L.empty
    }
    val video = state?.video?.takeIf { live?.slide is Slide.Movie }
    val liveHint = progress ?: (liveName + (video?.let { " · ${clock(it.positionMs)}" + if (it.playing) "" else L.pausedSuffix } ?: ""))
    val preName = preview?.let { "${it.source.title} · ${it.index + 1}/${it.source.slides.size}" } ?: if (draft != null) L.newStyle else L.noSlide

    val now: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(T.gapS)) {
            Row(Modifier.heightIn(min = 26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                Box(Modifier.size(8.dp).clip(RoundedCornerShape(T.rPill)).background(p.live))
                Txt(L.now, T.fLabel, p.l2, FontWeight.SemiBold)
            }
            Box(contentAlignment = Alignment.Center) {
                CueView(
                    c, live, liveStyle,
                    // Тема на окно «Сейчас» — тому, что в зале.
                    Modifier.themeTarget(ui.themeDrag, "live") { st -> c.applyTheme(st); ui.toast(L.themeLive(st.name ?: L.own)) }
                        .semantics { contentDescription = L.liveNow(liveName) }
                        .swipes(onTap = { ui.full = FullSpec.Live }, onLeft = { c.step(1) }, onRight = { c.step(-1) }),
                    mode = mode, frame = Frame.LIVE,
                )
                // Файл готовится или передаётся: в зале пока прежний слайд, здесь — ход загрузки.
                progress?.let { Loading(it) }
            }
            Txt(liveHint, T.fTag, p.l2, lines = 1)
        }
    }
    val pre: @Composable (Modifier) -> Unit = { m ->
        Column(m, verticalArrangement = Arrangement.spacedBy(T.gapS)) {
            Row(Modifier.heightIn(min = 26.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(L.preview, T.fLabel, p.l2, FontWeight.SemiBold, Modifier.weight(1f), lines = 1)
                val can = preview != null || draft != null
                // Пустому предпросмотру нечего отправлять в зал: кнопка появляется вместе со слайдом.
                if (can) Box(
                    Modifier.height(26.dp).clip(RoundedCornerShape(T.rPill)).background(if (can) p.tint else p.fill)
                        .press(enabled = can, label = L.toHall) { c.previewToLive() }.padding(horizontal = T.gap),
                    contentAlignment = Alignment.Center,
                ) { Txt(L.toHall, T.fLabel, if (can) Color.White else p.l3, FontWeight.SemiBold) }
            }
            val shown = preview ?: if (draft != null) live else null
            CueView(
                c, shown, preStyle,
                Modifier.semantics { contentDescription = L.previewOf(preName) }
                    .swipes(
                        onTap = { preview?.let { pv -> ui.full = if (pv.slide is Slide.Movie) FullSpec.Video(pv) else FullSpec.Preview } },
                        onUp = { c.previewToLive() },
                    ),
                frame = Frame.PREVIEW,
            )
            Txt(preName + if (draft != null && preview != null) L.newStyleSuffix else "", T.fTag, if (draft != null) p.tintText else p.l2, lines = 1)
        }
    }
    if (stacked) Column(Modifier.padding(start = T.gutter, end = T.gutter, top = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        now(Modifier.fillMaxWidth()); pre(Modifier.fillMaxWidth())
    } else Row(Modifier.padding(start = T.gutter, end = T.gutter, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(T.gap)) {
        // Пока предпросмотр пуст, он уже: окно «Сейчас» крупнее и читается.
        val preWeight by androidx.compose.animation.core.animateFloatAsState(
            if (preview == null && draft == null) T.emptyPreview else 1f, tween(T.slow, easing = T.eOut), label = "preWeight",
        )
        now(Modifier.weight(1f)); pre(Modifier.weight(preWeight))
    }
}

/** Слой загрузки поверх окна «Сейчас»: кольцо и проценты. */
@Composable
private fun BoxScope.Loading(text: String) {
    val p = P.current
    val spin = rememberInfiniteTransition(label = "load")
    val a by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(T.spin, easing = LinearEasing), RepeatMode.Restart), label = "spin")
    val percent = Regex("(\\d+)%").find(text)?.groupValues?.get(1)
    Column(
        Modifier.matchParentSize().clip(RoundedCornerShape(T.rSlide)).background(Color.Black.copy(alpha = T.busyDim)).padding(T.gapS),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Canvas(Modifier.size(28.dp).rotate(a)) { drawArc(p.tint, 0f, 270f, false, style = Stroke(3.dp.toPx())) }
        Txt(percent?.let { "$it%" } ?: L.preparing, T.fLabel, Color.White, FontWeight.SemiBold, Modifier.padding(top = 4.dp))
    }
}

// ——— Плитки «Показать» ———

private data class TileSpec(val title: String, val icon: String, val action: () -> Unit)

/**
 * «Показать»: всё, что выводится не из сетлиста, — файл, текст, отсчёт, слой, экран телефона. Открывается
 * плюсом рядом с поиском: главный экран остаётся за показом, без ряда плиток.
 */
@Composable
internal fun ShowMenu(c: Controller, ui: Ui) {
    val host = LocalHost.current
    val features = host.platform.features
    val acts = LocalActs.current
    val settings by c.settings.collectAsState()
    val guest by c.guest.collectAsState()
    val sharing by c.sharing.collectAsState()
    val tiles = buildList {
        add(TileSpec(L.tPres, "pres") { ui.sheet(L.tPres) { PickSheet(c, ui, PickKind.PRESENTATION) } })
        add(TileSpec(L.tVideo, "media") { ui.sheet(L.tVideo) { PickSheet(c, ui, PickKind.VIDEO) } })
        add(TileSpec(L.tPhoto, "photo") { ui.sheet(L.tPhoto) { PickSheet(c, ui, PickKind.PHOTO) } })
        add(TileSpec(L.tText, "text") { ui.sheet(L.tText) { TextSheet(c, ui) } })
        if (!guest) add(TileSpec(L.tCountdown, "clock") { ui.sheet(L.countdown) { CountdownSheet(c, ui) } })
        if (settings.education && !guest) add(TileSpec(L.tQuiz, "pres") { ui.sheet(L.quizTitle) { QuizSheet(c, ui) } })
        if (!guest) add(TileSpec(L.overlay, "layers") { ui.sheet(L.overlayTitle) { OverlaySheet(c, ui) } })
        if (features.screenShare) add(TileSpec(if (sharing) L.stopScreen else L.screenShare, "phone") {
            if (sharing) { ui.closeAll(); host.platform.stopScreenShare() } else ui.sheet(L.screenShare) { MirrorSheet(c, ui) }
        })
        // Компьютер сам не транслирует телефон: плитка нужна, чтобы объяснить, откуда это начинается (иначе кнопки «нет»).
        else if (features.desktop) add(TileSpec(L.screenShare, "phone") { ui.sheet(L.mirrorHelpTitle) { PhoneMirrorHelp(c, ui) } })
        add(TileSpec(L.tFile, "file") { ui.sheet(L.tFile) { PickSheet(c, ui, PickKind.FILE) } })
        // Тяжёлые файлы службы — на экраны заранее, пока в зале идёт другое.
        add(TileSpec(L.sendSetAhead, "send") {
            ui.closeAll()
            val n = c.sendSetAhead()
            ui.toast(when { n < 0 -> L.noScreens; n == 0 -> L.noHeavyFiles; else -> L.sendingAheadN(n) })
        })
        // Церковный раздел: Библия и Holyrics. Выключается в настройках.
        if (settings.church) {
            add(TileSpec(L.tabBible, "bible") { ui.closeAll(); ui.tab = AppTab.BIBLE })
            add(TileSpec("Holyrics", "song") { ui.closeAll(); acts.holyrics() })
        }
        if (features.becomeScreen) add(TileSpec(L.becomeScreen, "tv") { ui.closeAll(); host.becomeScreen() })
    }
    Group {
        tiles.forEachIndexed { i, t ->
            if (i > 0) Sep(T.gutter)
            Cell(t.title, kind = t.icon, onClick = t.action)
        }
    }
}

// ——— Сетлист на главном ———

/** Ячейка группы в ленивом списке: скругление только у первой и последней. */
fun groupShape(first: Boolean, last: Boolean): Shape = RoundedCornerShape(
    topStart = if (first) T.rCard else 0.dp, topEnd = if (first) T.rCard else 0.dp,
    bottomStart = if (last) T.rCard else 0.dp, bottomEnd = if (last) T.rCard else 0.dp,
)

@Composable
fun Modifier.groupCell(first: Boolean, last: Boolean): Modifier =
    this.padding(horizontal = T.gutter).clip(groupShape(first, last)).background(P.current.cell)

@Composable
private fun SetlistPane(c: Controller, ui: Ui, side: (@Composable () -> Unit)? = null) {
    val p = P.current
    val data by c.data.collectAsState()
    val set by c.activeSet.collectAsState()
    val live by c.live.collectAsState()
    val preview by c.preview.collectAsState()
    val mode by c.mode.collectAsState()
    val st by c.settings.collectAsState()
    // Вертикальный экран в зале — плитки узкие: в ряд по три, чтобы песня не растягивалась на всю ленту.
    val cols = if (LocalScreenRatio.current < 1f) 3 else 2
    val ids = if (ui.listSeg == 0) set?.items.orEmpty() else data.recent
    val items = ids.mapNotNull { id -> data.items.firstOrNull { it.id == id } }
    // Строка «Сетлист / Недавнее» — на всю ширину; панель тем, если есть, — справа под ней, до низа.
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = T.gutter, end = 8.dp, bottom = T.gap), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Seg(listOf(L.setlist, L.recent), ui.listSeg, Modifier.weight(1f)) { ui.listSeg = it }
            IconBtn("plus", L.show) { ui.sheet(L.show) { ShowMenu(c, ui) } }
            IconBtn("search", L.find) { ui.sheet(L.find) { FindSheet(c, ui) } }
            // Панель тем спрятана — значок возвращает её.
            if (st.themePanel == ThemePanel.HIDDEN) IconBtn("themes", L.themes) { c.setSettings { it.copy(themePanel = ThemePanel.STRIP) } }
        }
        Row(Modifier.weight(1f)) {
            // На широком экране сетлист не растягивается: строки читаются, справа нет пустоты внутри строки.
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(Modifier.widthIn(max = T.listMax).fillMaxHeight()) {
                if (ui.listSeg == 0) item("pick") {
                    Row(
                        Modifier.padding(start = T.gutter + 4.dp, end = T.gutter, bottom = T.gapS).heightIn(min = T.rowMin)
                            .press(label = L.pickSet) { ui.sheet(L.setlist) { SetPickSheet(c, ui) } },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon("list")
                        Txt(set?.let { "${it.title}, ${it.dateText}" } ?: L.setlist, T.fBody, weight = FontWeight.Bold, lines = 1, modifier = Modifier.weight(1f, fill = false))
                        Icon("down")
                    }
                }
                if (items.isEmpty()) item("empty") {
                    Box(Modifier.fillMaxWidth().groupCell(true, true).padding(horizontal = T.gutter, vertical = T.rowPadV)) {
                        Txt(
                            if (ui.listSeg == 0) L.setEmptyHint else L.recentEmpty,
                            T.fSub, p.l2,
                        )
                    }
                }
                items.forEachIndexed { n, it ->
                    val open = ui.listSeg == 0 && ui.open == it.id
                    val last = n == items.lastIndex
                    setRow(c, ui, it, n == 0, last && !open, open, live, preview, mode, recent = ui.listSeg == 1)
                    if (open) slideGrid(c, ui, it, live, preview, mode, last, cols, st.slideView)
                }
                item("end") { Spacer(Modifier.height(24.dp)) }
            }
            }
            side?.invoke()
        }
    }
}

private fun LazyListScope.setRow(
    c: Controller, ui: Ui, it: LibItem, first: Boolean, last: Boolean, open: Boolean,
    live: Cue?, preview: Cue?, mode: Mode, recent: Boolean,
) = item("row:${it.id}") {
    // Тема, перенесённая из панели, — всей песне или документу.
    // Строки сетлиста появляются, уходят и меняются местами плавно.
    Column(Modifier.animateItem(fadeInSpec = tween(T.mid, easing = T.eOut), fadeOutSpec = tween(T.fast, easing = T.eIn)).fillMaxWidth().groupCell(first, last).themeTarget(ui.themeDrag, "item:${it.id}") { st -> dropped(c, ui, it.id, null, st, it.title) }) {
        if (!first) Sep()
        val isLive = live?.source?.itemId == it.id && mode.inHall()
        val isPre = preview?.source?.itemId == it.id
        // Состояние — полоской слева и подписью, а не плашками: название песни остаётся целиком.
        val count = c.slidesOf(it).size
        val sub = when {
            isLive -> L.inHall + if (count > 1) " · " + L.nOfM(live!!.index + 1, count) else ""
            isPre -> L.preview + if (count > 1) " · " + L.nOfM(preview!!.index + 1, count) else ""
            else -> subOf(c, it)
        }
        val p = P.current
        Cell(
            it.title, sub, it.kind.icon, open = open, item = it, chevron = if (open) "down" else "chev",
            mark = if (isLive) p.live else if (isPre) p.tint else null,
            onLong = if (recent) null else ({ ui.sheet(it.title) { ItemMenu(c, ui, it, inSet = true) } }),
            onClick = {
                if (recent) c.toPreview(Cue(c.sourceOf(it), 0))
                else ui.open = if (ui.open == it.id) null else it.id
            },
        )
    }
}

private fun LazyListScope.slideGrid(c: Controller, ui: Ui, it: LibItem, live: Cue?, preview: Cue?, mode: Mode, last: Boolean, cols: Int, view: String) {
    val slides = c.slidesOf(it)
    // Песня, текст, Писание — строками: номер, подпись и сам текст, без уменьшенного экрана.
    // «Список» — строками всё; «auto» (вид не выбран) — как раньше: только текст строками; «Крупно» и «Мелко» — плитками.
    val textOnly = slides.isNotEmpty() && slides.all { s -> s is Slide.Text || s is Slide.Scripture }
    if (slides.isNotEmpty() && (view == SlideViews.LIST || (view == SlideViews.AUTO && textOnly))) {
        slides.forEachIndexed { i, s ->
            item("row:${it.id}:$i") {
                val isLive = live?.source?.itemId == it.id && live?.index == i && mode.inHall()
                val isPre = preview?.source?.itemId == it.id && preview.index == i
                Box(
                    Modifier.animateItem(fadeInSpec = tween(T.mid, easing = T.eOut), fadeOutSpec = tween(T.fast, easing = T.eIn))
                        .fillMaxWidth().groupCell(false, last && i == slides.lastIndex).background(P.current.fill)
                        .padding(start = T.gutter, end = T.gutter, top = if (i == 0) 4.dp else 0.dp, bottom = if (i == slides.lastIndex) 14.dp else T.gapS),
                ) {
                    val rowFrame = if (isLive) Frame.LIVE else if (isPre) Frame.PREVIEW_TINT else Frame.NONE
                    val rowMod = Modifier.themeTarget(ui.themeDrag, "slide:${it.id}:$i") { st -> dropped(c, ui, it.id, i, st, it.title) }
                        .semantics { contentDescription = L.slideN(i + 1) }
                        .combinedClick(onClick = { tapSlide(c, ui, it, i) }, onDouble = { liveSlide(c, ui, it, i) })
                    if (s is Slide.Text || s is Slide.Scripture) TextSlideRow(i + 1, s, rowFrame, rowMod)
                    else SlideListRow(s, it, c.styleFor(Cue(c.sourceOf(it), i)), i + 1, rowFrame, rowMod)
                }
            }
        }
        return
    }
    // Мелкие плитки — на две больше в ряд.
    val perRow = if (view == SlideViews.SMALL) cols + 2 else cols
    val rows = slides.indices.chunked(perRow)
    rows.forEachIndexed { r, pair ->
        item("grid:${it.id}:$r") {
            Row(
                Modifier.animateItem(fadeInSpec = tween(T.mid, easing = T.eOut), fadeOutSpec = tween(T.fast, easing = T.eIn))
                    .fillMaxWidth().groupCell(false, last && r == rows.lastIndex).background(P.current.fill)
                    .padding(start = T.gutter, end = T.gutter, top = if (r == 0) 4.dp else 0.dp, bottom = if (r == rows.lastIndex) 14.dp else T.gap),
                horizontalArrangement = Arrangement.spacedBy(T.gap),
            ) {
                pair.forEach { i ->
                    val isLive = live?.source?.itemId == it.id && live?.index == i && mode.inHall()
                    val isPre = preview?.source?.itemId == it.id && preview.index == i
                    val cue = Cue(c.sourceOf(it), i)
                    SlideView(
                        slides[i], it, c.styleFor(cue),
                        Modifier.weight(1f).padding(T.gapXs)
                            .themeTarget(ui.themeDrag, "slide:${it.id}:$i") { st -> dropped(c, ui, it.id, i, st, it.title) }
                            .semantics { contentDescription = L.slideN(i + 1) }
                            .combinedClick(onClick = { tapSlide(c, ui, it, i) }, onDouble = { liveSlide(c, ui, it, i) }),
                        num = i + 1, frame = if (isLive) Frame.LIVE else if (isPre) Frame.PREVIEW_TINT else Frame.NONE,
                    )
                }
                repeat(perRow - pair.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Тема брошена на песню (index = null) или на слайд: остаётся у них, а если они в зале — сразу там. */
private fun dropped(c: Controller, ui: Ui, itemId: String, index: Int?, st: app.deixis.core.TextStyle, title: String) {
    c.applyThemeTo(itemId, index, st)
    val name = st.name ?: L.own
    ui.toast(if (index == null) L.themeToItem(name, title) else L.themeToSlide(name, index + 1))
}

/** Текстовый слайд строкой: номер, подпись («Припев») и текст; в зале — рамкой «в зале», в предпросмотре — акцентом. */
@Composable
private fun TextSlideRow(num: Int, slide: Slide, frame: Frame, modifier: Modifier) {
    val p = P.current
    val (label, text) = when (slide) {
        is Slide.Text -> slide.label to slide.text
        is Slide.Scripture -> slide.content.ref to slide.content.blocks.joinToString("\n") { it.text }
        else -> null to ""
    }
    val border = when (frame) { Frame.LIVE -> p.live; Frame.PREVIEW_TINT -> p.tint; else -> null }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(T.rSlide)).background(p.cell)
            .then(if (border != null) Modifier.border(T.outline, border, RoundedCornerShape(T.rSlide)) else Modifier)
            .padding(horizontal = T.gapS, vertical = T.gapS),
        horizontalArrangement = Arrangement.spacedBy(T.gapS),
    ) {
        Txt("$num", T.fLabel, if (border != null) border else p.l2, FontWeight.SemiBold, Modifier.width(T.numCol))
        Column(Modifier.weight(1f)) {
            label?.takeIf { it.isNotBlank() }?.let { Txt(it, T.fTag, p.tintText, FontWeight.SemiBold, lines = 1) }
            Txt(text.ifBlank { L.emptySlide }, T.fSub, if (text.isBlank()) p.l3 else p.ink, lines = 4)
        }
    }
}

/**
 * Касание слайда: в предпросмотр (у элемента, который уже в зале, — сразу в зал).
 * Видео открывается отдельным экраном предпросмотра. Большой файл — через трансляцию экрана.
 */
fun tapSlide(c: Controller, ui: Ui, item: LibItem, index: Int) {
    val big = c.largeFor(item)
    if (big != null) { ui.sheet(L.fileOver1Gb) { LargeSheet(c, ui, big) }; return }
    val cue = Cue(c.sourceOf(item), index)
    if (cue.slide is Slide.Movie) { c.toPreview(cue); ui.full = FullSpec.Video(cue); return }
    c.tap(cue)
}

/** Двойное касание: сразу в зал. */
fun liveSlide(c: Controller, ui: Ui, item: LibItem, index: Int) {
    val big = c.largeFor(item)
    if (big != null) { ui.sheet(L.fileOver1Gb) { LargeSheet(c, ui, big) }; return }
    c.goLive(Cue(c.sourceOf(item), index))
    ui.toast(L.inHall)
}

// ——— Полоса кнопок показа ———

@Composable
fun ControlBar(c: Controller, ui: Ui, extra: (@Composable RowScope.() -> Unit)? = null) {
    val p = P.current
    val live by c.live.collectAsState()
    val mode by c.mode.collectAsState()
    val state by c.receiverState.collectAsState()
    val platform = LocalHost.current.platform
    val guest by c.guest.collectAsState()
    val slide = live?.slide
    Column(Modifier.fillMaxWidth().background(p.cell)) {
        Box(Modifier.fillMaxWidth().height(T.hair).background(p.sep))
        Column(Modifier.padding(horizontal = T.gapS, vertical = T.gapXs), verticalArrangement = Arrangement.spacedBy(T.gapXs)) {
            // Команда не дошла до экрана (связь потеряна): видно сразу, пульт повторит её сам, когда экран вернётся.
            val missed by c.undelivered.collectAsState()
            if (missed.isNotEmpty()) {
                Txt(L.notDelivered(missed.joinToString(", ")), T.fLabel, Color.White, FontWeight.SemiBold,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(T.rBtn)).background(p.red).padding(horizontal = T.gap, vertical = T.gapS)
                        .semantics { liveRegion = LiveRegionMode.Assertive })
            }
            val black: @Composable RowScope.() -> Unit = { if (!guest) BarBtn("black", L.black, mode == Mode.BLACK) { c.mode(Mode.BLACK) } }
            when (slide) {
                is Slide.Movie -> {
                    val v = state?.video
                    val dur = v?.durationMs?.takeIf { it > 0 } ?: c.item(live?.source?.itemId)?.durationMs ?: 0L
                    VideoSeek(v?.positionMs ?: 0L, dur) { c.video(VideoAction.SEEK, positionMs = it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                        black()
                        BarBtn("back10", L.back10) { c.video(VideoAction.SEEK, deltaMs = -10_000) }
                        val playing = v?.playing ?: true
                        BarBtn(if (playing) "pause" else "play", if (playing) L.pause else L.play) { c.video(if (playing) VideoAction.PAUSE else VideoAction.PLAY) }
                        BarBtn("fwd10", L.fwd10) { c.video(VideoAction.SEEK, deltaMs = 10_000) }
                        BarBtn("loop", L.loop, v?.loop == true) { c.video(VideoAction.LOOP) }
                        val vol = v?.volume ?: 100
                        // Касание не обнуляет звук в зале: шаг вверх до максимума, затем вниз на середину, но не ниже VOLUME_MIN.
                        BarBtn("vol", "$vol%") { c.video(VideoAction.VOLUME, volume = nextVolume(vol)) }
                    }
                    // Два экрана и больше: все перематываются на место, где идёт видео на первом (вернувшийся экран мог отстать).
                    val several by c.canSyncVideo.collectAsState()
                    if (several && !guest) Row(horizontalArrangement = Arrangement.spacedBy(T.gapS)) { BarBtn("restart", L.syncVideo) { c.syncVideo() } }
                }
                is Slide.Screen -> Row(horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                    black()
                    BarBtn("stop", L.stopShare, weight = 2f) { platform.stopScreenShare() }
                }
                // Отсчёт в зале: пауза, ±1 мин, заново — на всех экранах сразу.
                is Slide.Countdown -> {
                    val run by c.timer.collectAsState()
                    val left = rememberTimerLeft(c)
                    Txt(timerText(run, left), T.fBody, if (left != null && left <= 0) p.live else p.ink, FontWeight.SemiBold)
                    if (!guest) Row(horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                        black()
                        val running = run?.running ?: true
                        BarBtn(if (running) "pause" else "play", if (running) L.pause else L.play) { c.timerToggle() }
                        BarBtn("back10", L.back1m) { c.timerAdd(-60_000) }
                        BarBtn("fwd10", L.fwd1m) { c.timerAdd(60_000) }
                        BarBtn("restart", L.again) { c.timerRestart() }
                        BarBtn("stop", L.remove) { c.timerStop() }
                    }
                }
                else -> Row(horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                    black()
                    if (!guest) BarBtn("logo", L.logo, mode == Mode.LOGO) { c.mode(Mode.LOGO) }
                    // Слои поверх показа: что в эфире — видно акцентом, касание — поправить, добавить, убрать.
                    val layers by c.overlays.collectAsState()
                    if (!guest) BarBtn("layers", L.layers, !layers.isEmpty) { ui.sheet(L.overlayTitle) { OverlaySheet(c, ui) } }
                    BarBtn("prev", L.prev) { c.step(-1) }
                    BarBtn("next", L.next) { c.step(1) }
                    BarBtn("brush", L.look) { if (c.live.value != null) openTune(c, ui) else openStyle(c, ui) }
                    extra?.invoke(this)
                    // «Уйти с экранов» — не в полосе: рабочий стол в зале от случайного касания. Вход — «Подключённые экраны»,
                    // с подтверждением. Здесь остаётся только возврат, когда Deixis уже ушёл.
                    if (mode == Mode.AWAY) BarBtn("away", L.awayLong, true) {
                        c.mode(Mode.AWAY)
                        ui.toast(L.awayBack)
                    }
                }
            }
        }
    }
}

fun openStyle(c: Controller, ui: Ui) {
    c.startDraft()
    ui.sheet(L.style) { StyleSheet(c, ui) }
}

/**
 * Кнопка полосы показа — только значок, без подписи: шесть в ряд легко нажать вслепую. Подпись
 * остаётся для озвучки и подсказок. Нажатое (чёрный экран, логотип, слой в эфире) — акцентом.
 */
@Composable
internal fun RowScope.BarBtn(icon: String, text: String, pressed: Boolean = false, weight: Float = 1f, onClick: () -> Unit) {
    val p = P.current
    val ui = LocalUi.current
    Box(
        Modifier.weight(weight).height(T.barKey).clip(RoundedCornerShape(T.rPill)).background(if (pressed) p.tint else Color.Transparent)
            // Удержание — подсказка с названием кнопки: значки учатся без подписей.
            .press(scaleTo = 0.9f, label = text, onLong = { ui.toast(text) }, onClick = onClick)
            // Нажатое состояние слышно и в TalkBack, а не только видно цветом.
            .semantics { selected = pressed },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, if (pressed) p.onTint else p.ink, T.barIcon)
    }
}

/** Перемотка видео: позиция двигается пальцем, на экран уходит при отпускании. */
@Composable
private fun VideoSeek(position: Long, duration: Long, onSeek: (Long) -> Unit) {
    val p = P.current
    var drag by remember { mutableStateOf<Float?>(null) }
    val frac = drag ?: if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(T.gap)) {
        Txt(clock(if (drag != null) (frac * duration).toLong() else position), T.fLabel, p.l2)
        BoxWithConstraints(
            Modifier.weight(1f).height(28.dp)
                .pointerInput(duration) {
                    detectTapGestures { o -> if (duration > 0) onSeek((o.x / size.width * duration).toLong()) }
                }
                .pointerInput(duration) {
                    detectHorizontalDragGestures(
                        onDragStart = { o -> drag = (o.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = { drag?.let { if (duration > 0) onSeek((it * duration).toLong()) }; drag = null },
                        onDragCancel = { drag = null },
                    ) { ch, _ -> drag = (ch.position.x / size.width).coerceIn(0f, 1f) }
                }
                .semantics { contentDescription = L.seek },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(T.rPill)).background(p.fill2))
            Box(Modifier.fillMaxWidth(frac).height(4.dp).clip(RoundedCornerShape(T.rPill)).background(p.tint))
            Box(Modifier.offset(x = (maxWidth - 20.dp) * frac).size(20.dp).clip(RoundedCornerShape(T.rPill)).background(Color.White).background(p.tint.copy(alpha = 0.15f)))
        }
        Txt(clock(duration), T.fLabel, p.l2)
    }
}

/** Подписи, подсказка и отступы вокруг окна «Сейчас» или «Предпросмотр». */
internal val MONITOR_CHROME = 72.dp

/**
 * Самое узкое место под превью, чтобы [count] окон друг под другом поместились в колонку [col] шириной и [avail] высотой
 * вместе с подписями: окно ниже квадрата не бывает, поэтому слайд внутри остаётся в своих пропорциях, а лишнее — поля по бокам.
 */
internal fun monitorSlotMin(col: androidx.compose.ui.unit.Dp, avail: androidx.compose.ui.unit.Dp, count: Int = 2): Float {
    val each = (avail - MONITOR_CHROME * count) / count
    return if (each > 0.dp) maxOf(1f, col / each) else 1f
}

/** Показ виден в зале: не «Чёрный» и не «Ушёл с экранов» — по этому отмечается слайд «в зале». */
fun Mode.inHall(): Boolean = this != Mode.BLACK && this != Mode.AWAY

/** На компьютере: как показать сюда экран телефона (Android — с телефона по QR, Apple — AirPlay). */
@Composable
fun PhoneMirrorHelp(c: Controller, ui: Ui) {
    Note(L.mirrorHelpSteps, Modifier)
    Btn(L.connectCodes, Modifier.padding(top = T.gap), icon = "qr", kind = BtnKind.TINT) { ui.push(L.connectCodes) { ConnectCodesSheet(c, ui) } }
    Note(L.mirrorHelpApple, Modifier.padding(top = T.gap))
}

/** Громкость видео по касанию: не ниже [VOLUME_MIN], от максимума — к середине; ноль одним касанием не ставится. */
internal fun nextVolume(vol: Int): Int = if (vol >= VOLUME_MAX) VOLUME_MID else (vol + VOLUME_STEP).coerceIn(VOLUME_MIN, VOLUME_MAX)
private const val VOLUME_MAX = 100
private const val VOLUME_MID = 60
private const val VOLUME_MIN = 20
private const val VOLUME_STEP = 20
