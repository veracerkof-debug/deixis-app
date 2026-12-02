package app.deixis.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import app.deixis.core.ProjectionArea
import kotlin.math.roundToInt

/**
 * Область показа: оператор тянет четыре угла и совмещает картинку с предметом (дверной проём, окно, участок стены).
 * Изменения идут на экран сразу; «Сетка на экране» рисует на экране зала сетку по области, чтобы было видно, что с чем совпало.
 */
@Composable
fun AreaEditor(c: Controller, ui: Ui, t: Target) {
    val p = P.current
    var area by remember { mutableStateOf(c.areaOf(t) ?: ProjectionArea.FULL) }
    var grid by remember { mutableStateOf(true) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Пока окно открыто, на экране зала — сетка настройки; закрыли — только сама область.
    fun push(a: ProjectionArea, save: Boolean) { area = a; c.setArea(t, a.copy(grid = grid), save) }
    // Закрыли окно: на экране остаётся то, что оператор настроил (сетка уходит). Раньше здесь слалось то, что помнил
    // этот пульт, — и второй телефон, где области не было, стирал настройку первого.
    DisposableEffect(Unit) { onDispose { c.setArea(t, area.copy(grid = false).takeIf { it.corners != ProjectionArea.FULL.corners }, save = true) } }
    Note(L.areaNote, Modifier.padding(bottom = T.gap))
    Box(
        Modifier.fillMaxWidth().aspectRatio(T.wide).clip(RoundedCornerShape(T.rSlide)).background(p.fill).onSizeChanged { size = it },
    ) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(T.wide)) {
            val pts = (0 until 4).map { Offset(area.x(it) * this.size.width, area.y(it) * this.size.height) }
            val path = Path().apply { moveTo(pts[0].x, pts[0].y); for (i in 1..3) lineTo(pts[i].x, pts[i].y); close() }
            drawPath(path, p.tint.copy(alpha = 0.18f))
            drawPath(path, p.tint, style = Stroke(width = T.outline.toPx()))
            // Сетка внутри области — как на экране зала.
            for (i in 1 until 4) {
                val u = i / 4f
                val a1 = pts[0] + (pts[1] - pts[0]) * u; val a2 = pts[3] + (pts[2] - pts[3]) * u
                drawLine(p.tint.copy(alpha = 0.5f), a1, a2, T.hair.toPx())
                val b1 = pts[0] + (pts[3] - pts[0]) * u; val b2 = pts[1] + (pts[2] - pts[1]) * u
                drawLine(p.tint.copy(alpha = 0.5f), b1, b2, T.hair.toPx())
            }
        }
        for (i in 0 until 4) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val knob = T.iconBar
            val knobPx = with(density) { knob.toPx() }
            Box(
                // Сначала сдвиг, потом размер и жесты: иначе область касания оставалась в левом верхнем углу окна,
                // и тянулись только те углы, что случайно оказывались под пальцем (жалоба автора: двигались два угла из четырёх).
                Modifier.offset { androidx.compose.ui.unit.IntOffset((area.x(i) * size.width - T.barKey.toPx() / 2).roundToInt(), (area.y(i) * size.height - T.barKey.toPx() / 2).roundToInt()) }
                    .size(T.barKey)
                    .pointerInput(i) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            if (size.width == 0) return@detectDragGestures
                            val nx = (area.x(i) + drag.x / size.width).coerceIn(-0.2f, 1.2f)
                            val ny = (area.y(i) + drag.y / size.height).coerceIn(-0.2f, 1.2f)
                            val cs = area.corners.toMutableList().also { it[i * 2] = nx; it[i * 2 + 1] = ny }
                            val next = area.copy(corners = cs)
                            if (next.valid()) push(next, save = true)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(knob).clip(RoundedCornerShape(T.rPill)).background(p.tint))
            }
        }
    }
    Row(Modifier.padding(top = T.gap), horizontalArrangement = Arrangement.spacedBy(T.gapS)) {
        Btn(L.areaGrid, Modifier.weight(1f), kind = if (grid) BtnKind.TINT else BtnKind.PLAIN) { grid = !grid; push(area, save = false) }
        Btn(L.areaReset, Modifier.weight(1f)) { push(ProjectionArea.FULL, save = true); c.setArea(t, null) }
    }
    Btn(L.save, Modifier.padding(top = T.gapS), kind = BtnKind.TINT) { ui.close() }
}
