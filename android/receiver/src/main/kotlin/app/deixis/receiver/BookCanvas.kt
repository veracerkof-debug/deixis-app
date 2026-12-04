package app.deixis.receiver

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import app.deixis.core.book.BookArrows
import app.deixis.core.book.BookOp
import app.deixis.core.book.BookPalette
import app.deixis.core.book.OpLine
import app.deixis.core.book.OpRect
import app.deixis.core.book.OpText
import kotlin.math.max
import kotlin.math.min

/**
 * Страница книги на экране зала: готовые команды рисования от пульта, шрифт Noto Sans — тот же, по которому пульт делил
 * текст на строки. Страница вписана в экран с её пропорциями, остальное чёрное. Это копия рисования пульта (`BookCanvas`):
 * приёмник не зависит от модуля пульта.
 */
@Composable
fun BookCanvas(ops: List<BookOp>, ratio: Float, dark: Boolean, modifier: Modifier = Modifier, family: FontFamily = NotoSans) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        drawRect(Color.Black)
        val scale = min(size.width / (1000f * ratio), size.height / 1000f)
        val ox = (size.width - 1000f * ratio * scale) / 2f
        val oy = (size.height - 1000f * scale) / 2f
        drawRect(Color(BookPalette.bg(dark).toInt()), Offset(ox, oy), Size(1000f * ratio * scale, 1000f * scale))
        fun col(role: String) = Color(BookPalette.argb(role, dark).toInt())
        for (op in ops) when (op) {
            is OpRect -> drawRoundRect(col(op.role), Offset(ox + op.x * scale, oy + op.y * scale), Size(op.w * scale, op.h * scale), CornerRadius(op.radius * scale))
            is OpLine -> drawLine(col(op.role), Offset(ox + op.x1 * scale, oy + op.y1 * scale), Offset(ox + op.x2 * scale, oy + op.y2 * scale), max(1f, op.w * scale))
            is OpText -> {
                val px = op.size * scale
                class Part(val text: String, val arrow: Char?, val style: TextStyle, val color: Color, val underline: Boolean)
                val parts = op.runs.flatMap { r ->
                    val style = TextStyle(fontFamily = family, fontSize = px.toSp(), fontWeight = if (r.bold) FontWeight.Bold else FontWeight.SemiBold, fontStyle = if (r.italic) FontStyle.Italic else FontStyle.Normal)
                    BookArrows.parts(r.text).map { t -> Part(t, t.singleOrNull()?.takeIf(BookArrows::isArrow), style, col(r.role), r.underline) }
                }
                val layouts = parts.map { p -> if (p.arrow != null) null else measurer.measure(p.text, p.style) }
                val total = parts.indices.sumOf { i -> (layouts[i]?.size?.width ?: (px * 0.9f).toInt()).toDouble() }.toFloat()
                val squeeze = if (op.maxW > 0f && total > op.maxW * scale) (op.maxW * scale / total).coerceAtLeast(0.92f) else 1f
                withTransform({ translate(ox + op.x * scale, oy + op.y * scale); scale(squeeze, 1f, Offset.Zero) }) {
                    var x = 0f
                    parts.forEachIndexed { i, p ->
                        val l = layouts[i]
                        if (l != null) {
                            drawText(l, p.color, Offset(x, -l.firstBaseline))
                            if (p.underline && p.text.isNotBlank()) drawLine(p.color, Offset(x, px * 0.1f), Offset(x + l.size.width, px * 0.1f), max(1f, px * 0.05f))
                            x += l.size.width
                        } else {
                            val y = -px * 0.3f; val a = x + px * 0.08f; val b = x + px * 0.82f; val h = px * 0.16f; val w = max(1.2f, px * 0.07f)
                            drawLine(p.color, Offset(a, y), Offset(b, y), w, StrokeCap.Round)
                            if (p.arrow != '←') { drawLine(p.color, Offset(b, y), Offset(b - h, y - h), w, StrokeCap.Round); drawLine(p.color, Offset(b, y), Offset(b - h, y + h), w, StrokeCap.Round) }
                            if (p.arrow != '→') { drawLine(p.color, Offset(a, y), Offset(a + h, y - h), w, StrokeCap.Round); drawLine(p.color, Offset(a, y), Offset(a + h, y + h), w, StrokeCap.Round) }
                            x += px * 0.9f
                        }
                    }
                }
            }
        }
    }
}
