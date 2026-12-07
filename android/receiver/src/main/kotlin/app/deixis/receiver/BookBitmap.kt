package app.deixis.receiver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import app.deixis.core.BookContent
import app.deixis.core.book.BookArrows
import app.deixis.core.book.BookPalette
import app.deixis.core.book.OpLine
import app.deixis.core.book.OpRect
import app.deixis.core.book.OpText
import kotlin.math.max
import kotlin.math.min

/**
 * Страница книги картинкой PNG для браузеров зрителей. Рисует те же команды, что [BookCanvas] в зале (тот же шрифт Noto Sans,
 * те же размеры и стрелки линиями), но на обычном Canvas в Bitmap: Compose для этого не нужен. Размер скромнее, чем на
 * компьютере (до 1600 × 3000): память телевизора невелика. Указка в картинку не попадает. Проверено только сборкой (CI),
 * на устройстве не смотрели.
 */
object BookBitmap {
    private const val MAX_W = 1600
    private const val MAX_H = 3000

    @Volatile private var typeface: Typeface? = null

    private fun face(ctx: Context): Typeface =
        typeface ?: (runCatching { ctx.resources.getFont(R.font.noto_sans_semibold) }.getOrNull() ?: Typeface.DEFAULT).also { typeface = it }

    fun png(ctx: Context, book: BookContent, maxWidth: Int): ByteArray {
        val ratio = book.ratio.takeIf { it > 0.05f } ?: 1f
        var w = maxWidth.coerceIn(160, MAX_W)
        var h = Math.round(w / ratio)
        if (h > MAX_H) { h = MAX_H; w = Math.round(h * ratio).coerceAtLeast(1) }
        h = h.coerceAtLeast(1)
        val bmp = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            throw IllegalStateException("не хватает памяти для картинки страницы", e)
        }
        try {
            draw(Canvas(bmp), w, h, book, ratio, face(ctx))
            return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    private fun draw(c: Canvas, w: Int, h: Int, book: BookContent, ratio: Float, face: Typeface) {
        val dark = book.dark
        c.drawColor(Color.BLACK)
        val scale = min(w / (1000f * ratio), h / 1000f)
        val ox = (w - 1000f * ratio * scale) / 2f
        val oy = (h - 1000f * scale) / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        p.typeface = face
        fun col(role: String) = BookPalette.argb(role, dark).toInt()
        p.style = Paint.Style.FILL
        p.color = BookPalette.bg(dark).toInt()
        c.drawRect(ox, oy, ox + 1000f * ratio * scale, oy + 1000f * scale, p)
        for (op in book.ops) when (op) {
            is OpRect -> {
                if (op.role == "pointer" || op.role == "pointerHalo") continue
                p.style = Paint.Style.FILL
                p.color = col(op.role)
                val r = RectF(ox + op.x * scale, oy + op.y * scale, ox + (op.x + op.w) * scale, oy + (op.y + op.h) * scale)
                if (op.radius > 0f) c.drawRoundRect(r, op.radius * scale, op.radius * scale, p) else c.drawRect(r, p)
            }
            is OpLine -> {
                p.style = Paint.Style.STROKE
                p.strokeCap = Paint.Cap.SQUARE
                p.strokeWidth = max(1f, op.w * scale)
                p.color = col(op.role)
                c.drawLine(ox + op.x1 * scale, oy + op.y1 * scale, ox + op.x2 * scale, oy + op.y2 * scale, p)
            }
            is OpText -> drawText(c, p, op, ox, oy, scale, dark)
        }
    }

    private fun style(p: Paint, px: Float, bold: Boolean, italic: Boolean) {
        p.style = Paint.Style.FILL
        p.textSize = px
        p.isFakeBoldText = bold
        p.textSkewX = if (italic) -0.25f else 0f
    }

    private fun drawText(c: Canvas, p: Paint, op: OpText, ox: Float, oy: Float, scale: Float, dark: Boolean) {
        val px = op.size * scale
        // Куски строки: обычный текст и отдельные стрелки (в шрифте их нет — рисуются линиями шириной 0,9 кегля).
        class Part(val text: String, val arrow: Char?, val bold: Boolean, val italic: Boolean, val underline: Boolean, val color: Int)
        val parts = op.runs.flatMap { r ->
            BookArrows.parts(r.text).map { t -> Part(t, t.singleOrNull()?.takeIf(BookArrows::isArrow), r.bold, r.italic, r.underline, BookPalette.argb(r.role, dark).toInt()) }
        }
        val widths = parts.map { part ->
            if (part.arrow != null) px * 0.9f else { style(p, px, part.bold, part.italic); p.measureText(part.text) }
        }
        val total = widths.sum()
        val squeeze = if (op.maxW > 0f && total > op.maxW * scale) (op.maxW * scale / total).coerceAtLeast(0.92f) else 1f
        c.save()
        try {
            c.translate(ox + op.x * scale, oy + op.y * scale)
            if (squeeze < 1f) c.scale(squeeze, 1f)
            var x = 0f
            parts.forEachIndexed { i, part ->
                p.color = part.color
                if (part.arrow != null) {
                    p.style = Paint.Style.STROKE
                    p.strokeCap = Paint.Cap.ROUND
                    p.strokeWidth = max(1.2f, px * 0.07f)
                    val y = -px * 0.3f; val a = x + px * 0.08f; val b = x + px * 0.82f; val hh = px * 0.16f
                    c.drawLine(a, y, b, y, p)
                    if (part.arrow != '←') { c.drawLine(b, y, b - hh, y - hh, p); c.drawLine(b, y, b - hh, y + hh, p) }
                    if (part.arrow != '→') { c.drawLine(a, y, a + hh, y - hh, p); c.drawLine(a, y, a + hh, y + hh, p) }
                } else {
                    style(p, px, part.bold, part.italic)
                    c.drawText(part.text, x, 0f, p)
                    if (part.underline && part.text.isNotBlank()) {
                        p.style = Paint.Style.STROKE
                        p.strokeCap = Paint.Cap.BUTT
                        p.strokeWidth = max(1f, px * 0.05f)
                        c.drawLine(x, px * 0.1f, x + widths[i], px * 0.1f, p)
                    }
                }
                x += widths[i]
            }
        } finally {
            c.restore()
            p.isFakeBoldText = false
            p.textSkewX = 0f
        }
    }
}
