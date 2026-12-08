package app.deixis.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.deixis.core.light.LightColors
import app.deixis.core.light.LightEngine
import app.deixis.core.light.LightInfo
import app.deixis.core.light.LightMode
import app.deixis.core.light.LightPut
import app.deixis.core.light.LightState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private val wide = Modifier.widthIn(max = 900.dp)

/** Страница «Свет» есть только в версии Dev; в остальных вкладки нет и ничего не опрашивается. */
fun lightTabVisible(edition: Edition): Boolean = edition == Edition.DEV

/**
 * Состояние страницы «Свет»: какие устройства светят и что у них сейчас. Команды применяются на странице сразу
 * (не ждут ответа), уходят на устройство с короткой паузой и только последней версией — ползунок не засыпает экран запросами.
 * Опрос устройств идёт, пока страница открыта; пока на устройство идёт команда, его состояние опросом не перетирается.
 */
internal class LightModel(private val c: Controller, private val scope: CoroutineScope) {
    val lamps = mutableStateMapOf<String, LightInfo>()
    var asked by mutableStateOf(false)
    private val pending = HashMap<String, LightPut>()
    private val busy = HashSet<String>()

    suspend fun refresh(targets: List<Target>) {
        val ids = targets.map { it.id }.toSet()
        lamps.keys.filter { it !in ids }.forEach { lamps.remove(it) }
        for (t in targets) {
            if (t.id in busy || t.id in pending) continue
            val info = c.screenLight(t)
            if (t.id in busy || t.id in pending) continue
            if (info != null) lamps[t.id] = info else lamps.remove(t.id)
        }
        asked = true
    }

    fun send(t: Target, put: LightPut) {
        lamps[t.id]?.let { cur -> lamps[t.id] = LightInfo(put.luminaire ?: cur.luminaire, put.state ?: cur.state) }
        pending[t.id] = pending[t.id]?.let { LightPut(put.state ?: it.state, put.luminaire ?: it.luminaire) } ?: put
        if (!busy.add(t.id)) return
        scope.launch {
            try {
                while (true) {
                    val next = pending.remove(t.id) ?: break
                    val answer = c.screenLight(t, next)
                    if (answer != null && t.id !in pending) lamps[t.id] = answer
                    delay(T.lightSendMs)
                }
            } finally { busy.remove(t.id) }
        }
    }
}

/** Страница «Свет»: устройства со светом, «всем сразу», режимы, цвет, температура, яркость, скорость. Только Deixis Dev. */
@Composable
fun LightScreen(c: Controller) {
    val outputs by c.outputs.collectAsState()
    val scope = rememberCoroutineScope()
    val model = remember { LightModel(c, scope) }
    val online = outputs.filter { it.state == OutState.ONLINE }.map { it.target }
    LaunchedEffect(online) {
        while (true) {
            model.refresh(online)
            delay(T.refreshMs)
        }
    }
    val lit = online.filter { it.id in model.lamps }
    // null — все сразу; иначе id выбранного устройства (пропало — снова «все»).
    var picked by remember { mutableStateOf<String?>(null) }
    val selected = picked?.takeIf { id -> lit.any { it.id == id } }
    val targets = if (selected == null) lit else lit.filter { it.id == selected }
    val shown = targets.firstOrNull()?.let { model.lamps[it.id]?.state } ?: LightState()
    // Любая правка (режим, цвет, яркость) заодно включает светильник: выключают только переключателем.
    fun change(f: (LightState) -> LightState) {
        for (t in targets) {
            val cur = model.lamps[t.id]?.state ?: continue
            model.send(t, LightPut(state = f(cur).copy(on = true)))
        }
    }
    val p = P.current
    Column(Modifier.fillMaxSize()) {
        Header(L.tabLight) {}
        Column(wide.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = T.gutter)) {
            // Устройства в сети, которые на запрос света не ответили (старая версия, ТВ): видны, а не пропадают молча.
            val silent = if (model.asked) online.filter { it.id !in model.lamps } else emptyList()
            if (silent.isNotEmpty()) {
                GHead(L.lightUnsupportedHead)
                Group {
                    silent.forEachIndexed { i, t ->
                        if (i > 0) Sep()
                        Cell(t.name, L.lightUnsupported, kind = t.icon)
                    }
                }
            }
            if (lit.isEmpty()) {
                Note(if (model.asked) L.lightNone else L.lightSearching, Modifier.padding(top = T.gap))
                return@Column
            }
            Group {
                if (lit.size > 1) {
                    val anyOn = lit.any { model.lamps[it.id]?.state?.on == true }
                    Cell(L.lightAll, L.lightAllSub, kind = "light", open = selected == null, chevron = null, onClick = { picked = null }) {
                        Switch(anyOn, L.lightAll) { v -> for (t in lit) model.lamps[t.id]?.let { model.send(t, LightPut(state = it.state.copy(on = v))) } }
                    }
                    Sep()
                }
                lit.forEachIndexed { i, t ->
                    if (i > 0) Sep()
                    val info = model.lamps[t.id] ?: return@forEachIndexed
                    val sub = if (info.state.on) L.lightDeviceSub(L.lightMode(info.state.mode), (info.state.brightness * 100).roundToInt()) else L.lightOff
                    Cell(t.name, sub, kind = t.icon, open = lit.size == 1 || selected == t.id, chevron = null, onClick = { picked = t.id }) {
                        Switch(info.state.on, t.name) { v -> model.send(t, LightPut(state = info.state.copy(on = v))) }
                    }
                }
            }
            val name = if (selected == null) (if (lit.size > 1) L.lightAll else lit.first().name) else lit.first { it.id == selected }.name
            GHead(L.lightControlsFor(name))
            // Режимы плитками.
            Group {
                Column(Modifier.padding(T.gutter), verticalArrangement = Arrangement.spacedBy(T.gap)) {
                    LightMode.entries.chunked(T.lightCols).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(T.gap)) {
                            row.forEach { m ->
                                ModeTile(m, shown, shown.on && shown.mode == m, Modifier.weight(1f)) { change { it.copy(mode = m) } }
                            }
                            repeat(T.lightCols - row.size) { Box(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            // Цвет: круг для режимов с цветом, температура — для белого и ночника.
            if (shown.mode == LightMode.COLOR || shown.mode == LightMode.BREATH) {
                GHead(L.lightColor)
                Group {
                    Box(Modifier.fillMaxWidth().padding(vertical = T.gutter), contentAlignment = Alignment.Center) {
                        ColorWheel(shown.hue, shown.sat, L.lightWheelLabel) { h, s -> change { it.copy(hue = h, sat = s) } }
                    }
                }
            }
            if (shown.mode == LightMode.WHITE || shown.mode == LightMode.NIGHT) {
                GHead(L.lightTemp)
                Group {
                    Column(Modifier.padding(T.gutter), verticalArrangement = Arrangement.spacedBy(T.gap)) {
                        val span = LightState.KELVIN_MAX - LightState.KELVIN_MIN
                        val colors = remember { List(8) { Color(LightColors.kelvinToRgb(LightState.KELVIN_MIN + span * it / 7)) } }
                        Row(Modifier.fillMaxWidth()) {
                            Txt(L.lightTempLabel, T.fBody, modifier = Modifier.weight(1f), lines = 1)
                            Txt(L.lightKelvin(shown.kelvin), T.fSub, p.l2, lines = 1)
                        }
                        GradientBar(colors, (shown.kelvin - LightState.KELVIN_MIN).toFloat() / span, L.lightTempLabel) { f ->
                            change { it.copy(kelvin = LightState.KELVIN_MIN + (f * span).roundToInt()) }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
                            for (k in LightState.KELVIN_STEPS) Pill(L.lightKelvin(k), tint = kotlin.math.abs(shown.kelvin - k) < NEAR_KELVIN) { change { it.copy(kelvin = k) } }
                        }
                    }
                }
            }
            Group {
                Column(Modifier.padding(horizontal = T.gutter, vertical = T.gapS)) {
                    ParamSlider(L.lightBrightness, L.lightPercent((shown.brightness * 100).roundToInt()), shown.brightness,
                        { f -> change { it.copy(brightness = f.coerceAtLeast(MIN_BRIGHTNESS)) } }, { change { it.copy(brightness = LightState().brightness) } })
                    if (shown.mode.animated) ParamSlider(L.lightSpeed, L.lightPercent((shown.speed * 100).roundToInt()), shown.speed,
                        { f -> change { it.copy(speed = f) } }, { change { it.copy(speed = LightState().speed) } })
                }
            }
            // Назначение светильником — у одного устройства: «светит само после запуска».
            if (selected != null || lit.size == 1) {
                val t = lit.first { selected == null || it.id == selected }
                val info = model.lamps[t.id]
                if (info != null) Group {
                    SwitchRow(L.lightLuminaire, info.luminaire, L.lightLuminaireSub, kind = "light") { v -> model.send(t, LightPut(luminaire = v)) }
                }
            }
            Note(L.lightNote)
        }
    }
}

/** Плитка режима: полоса его цветов и название; выбранный обведён. */
@Composable
private fun ModeTile(mode: LightMode, like: LightState, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = P.current
    val shape = RoundedCornerShape(T.rCard)
    val colors = remember(mode, like.hue, like.sat, like.kelvin) { LightEngine.palette(mode, like).map { Color(it) } }
    val name = L.lightMode(mode)
    Column(
        modifier.clip(shape).background(p.fill).then(if (selected) Modifier.border(T.outline, p.tint, shape) else Modifier).press(label = name, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(T.lightTile).background(if (colors.size > 1 && colors.distinct().size > 1) Brush.horizontalGradient(colors) else Brush.horizontalGradient(listOf(colors.first(), colors.first()))))
        Txt(name, T.fLabel, p.ink, if (selected) FontWeight.SemiBold else FontWeight.Normal, Modifier.padding(horizontal = T.gapS, vertical = T.gapS), lines = 1, align = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** Цветовой круг: угол — оттенок, расстояние от центра — насыщенность. Касание и протяжка выбирают цвет. */
@Composable
private fun ColorWheel(hue: Float, sat: Float, label: String, onPick: (Float, Float) -> Unit) {
    val p = P.current
    val pick = androidx.compose.runtime.rememberUpdatedState(onPick)
    var size by remember { mutableStateOf(0) }
    fun at(o: Offset) {
        if (size <= 0) return
        val r = size / 2f
        val dx = o.x - r
        val dy = o.y - r
        val h = (atan2(dy, dx) * 180f / PI.toFloat() + 360f) % 360f
        pick.value(h, (hypot(dx, dy) / r).coerceIn(0f, 1f))
    }
    val hues = remember { List(7) { Color(LightColors.hsvToRgb(it * 60f, 1f, 1f)) } }
    Box(
        Modifier.size(T.lightWheel).onSizeChanged { size = it.width }
            .pointerInput(Unit) { detectTapGestures { at(it) } }
            .pointerInput(Unit) { detectDragGestures(onDragStart = { at(it) }) { change, _ -> change.consume(); at(change.position) } }
            .semantics { contentDescription = label },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(this.size.width / 2f, this.size.height / 2f)
            val r = this.size.minDimension / 2f
            drawCircle(Brush.sweepGradient(hues, c), r, c)
            drawCircle(Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), c, r), r, c)
            val a = hue * PI.toFloat() / 180f
            val k = Offset(c.x + cos(a) * sat * r, c.y + sin(a) * sat * r)
            val knob = T.lightKnob.toPx()
            drawCircle(Color(LightColors.hsvToRgb(hue, sat, 1f)), knob / 2f, k)
            drawCircle(p.ink, knob / 2f, k, style = androidx.compose.ui.graphics.drawscope.Stroke(width = T.outline.toPx()))
        }
    }
}

/** Полоса с градиентом и ручкой: положение 0…1; касание и протяжка. */
@Composable
private fun GradientBar(colors: List<Color>, frac: Float, label: String, onFrac: (Float) -> Unit) {
    val p = P.current
    val set = androidx.compose.runtime.rememberUpdatedState(onFrac)
    var width by remember { mutableStateOf(0) }
    Box(
        Modifier.fillMaxWidth().height(T.lightBar).onSizeChanged { width = it.width }
            .clip(RoundedCornerShape(T.rPill)).background(Brush.horizontalGradient(colors))
            .pointerInput(Unit) { detectTapGestures { if (width > 0) set.value((it.x / width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) { detectDragGestures { change, _ -> change.consume(); if (width > 0) set.value((change.position.x / width).coerceIn(0f, 1f)) } }
            .semantics { contentDescription = label },
    ) {
        val knobPx = with(androidx.compose.ui.platform.LocalDensity.current) { T.lightKnob.toPx() }
        Box(
            Modifier.padding(vertical = (T.lightBar - T.lightKnob) / 2)
                .offset { IntOffset((frac.coerceIn(0f, 1f) * (width - knobPx)).roundToInt(), 0) }
                .size(T.lightKnob).clip(RoundedCornerShape(T.rPill)).background(Color.White).border(T.outline, p.ink, RoundedCornerShape(T.rPill)),
        )
    }
}

/** Ступень температуры считается «выбранной», если до неё меньше этого, К. */
private const val NEAR_KELVIN = 150
/** Ползунок яркости не доходит до нуля: чёрный экран при включённом свете путает. */
private const val MIN_BRIGHTNESS = 0.02f
