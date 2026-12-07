package app.deixis.desktop

import app.deixis.core.book.BookArrows
import app.deixis.core.book.BookOp
import app.deixis.core.book.BookPalette
import app.deixis.core.book.OpLine
import app.deixis.core.book.OpRect
import app.deixis.core.book.OpText
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.geom.AffineTransform
import java.awt.geom.Line2D
import java.awt.geom.RoundRectangle2D

/**
 * Страница книги картинкой PNG для браузеров зрителей: ширина [maxWidth] (не больше 2400), высота по пропорциям страницы
 * (не больше 4096: узкая высокая страница уменьшается по ширине). Рисует тот же [BookDraw], что и зал.
 */
fun renderBookPng(book: app.deixis.core.BookContent, maxWidth: Int): ByteArray {
    val ratio = book.ratio.takeIf { it > 0.05f } ?: 1f
    var w = maxWidth.coerceIn(160, 2400)
    var h = Math.round(w / ratio)
    if (h > 4096) { h = 4096; w = Math.round(h * ratio).coerceAtLeast(1) }
    val img = java.awt.image.BufferedImage(w, h.coerceAtLeast(1), java.awt.image.BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    try {
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(java.awt.RenderingHints.KEY_FRACTIONALMETRICS, java.awt.RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        g.color = Color.BLACK
        g.fillRect(0, 0, w, h)
        // Указка — только в зале: зрителям она не нужна (она и в отпечаток страницы не входит).
        BookDraw.draw(g, w, h, book.ops.filterNot { it is OpRect && (it.role == "pointer" || it.role == "pointerHalo") }, ratio, book.dark)
    } finally {
        g.dispose()
    }
    return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(img, "png", it) }.toByteArray()
}

/** Рисование страницы книги: команды ([BookOp]) в пиксели окна. Страница вписывается в окно с её пропорциями, остальное — чёрное. */
object BookDraw {
    fun draw(g: Graphics2D, w: Int, h: Int, ops: List<BookOp>, ratio: Float, dark: Boolean) {
        val scale = minOf(w / (1000f * ratio), h / 1000f)
        val pw = 1000f * ratio * scale
        val ph = 1000f * scale
        val ox = (w - pw) / 2f
        val oy = (h - ph) / 2f
        g.color = Color(BookPalette.bg(dark).toInt(), true)
        g.fillRect(ox.toInt(), oy.toInt(), pw.toInt() + 1, ph.toInt() + 1)
        val base = Fonts.slide
        for (op in ops) when (op) {
            is OpRect -> {
                g.color = Color(BookPalette.argb(op.role, dark).toInt(), true)
                if (op.radius > 0f) g.fill(RoundRectangle2D.Float(ox + op.x * scale, oy + op.y * scale, op.w * scale, op.h * scale, op.radius * 2 * scale, op.radius * 2 * scale))
                else g.fill(java.awt.geom.Rectangle2D.Float(ox + op.x * scale, oy + op.y * scale, op.w * scale, op.h * scale))
            }
            is OpLine -> {
                g.color = Color(BookPalette.argb(op.role, dark).toInt(), true)
                g.stroke = BasicStroke(maxOf(1f, op.w * scale))
                g.draw(Line2D.Float(ox + op.x1 * scale, oy + op.y1 * scale, ox + op.x2 * scale, oy + op.y2 * scale))
            }
            is OpText -> drawText(g, op, base, ox, oy, scale, dark)
        }
    }

    /** Стрелка линиями: в шрифте слайдов её нет. [x] — левый край, ширина 0,9 кегля, средняя высота строчных. */
    private fun arrow(g: Graphics2D, c: Char, x: Float, px: Float) {
        val y = -px * 0.3f
        val a = x + px * 0.08f
        val b = x + px * 0.82f
        g.stroke = BasicStroke(maxOf(1.2f, px * 0.07f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        g.draw(Line2D.Float(a, y, b, y))
        val h = px * 0.16f
        if (c != '\u2190') { g.draw(Line2D.Float(b, y, b - h, y - h)); g.draw(Line2D.Float(b, y, b - h, y + h)) }
        if (c != '\u2192') { g.draw(Line2D.Float(a, y, a + h, y - h)); g.draw(Line2D.Float(a, y, a + h, y + h)) }
    }

    private fun drawText(g: Graphics2D, op: OpText, base: Font, ox: Float, oy: Float, scale: Float, dark: Boolean) {
        val px = op.size * scale
        // Ширина строки по самому шрифту: если вышла шире расчётной, строку сжимают по горизонтали (не больше, чем на 8 %).
        val fonts = op.runs.map { r -> base.deriveFont((if (r.bold) Font.BOLD else Font.PLAIN) or (if (r.italic) Font.ITALIC else Font.PLAIN), px) }
        var total = 0f
        op.runs.forEachIndexed { i, r -> total += g.getFontMetrics(fonts[i]).stringWidth(r.text).toFloat() }
        val squeeze = if (op.maxW > 0f && total > op.maxW * scale) (op.maxW * scale / total).coerceAtLeast(0.92f) else 1f
        val saved = g.transform
        g.translate((ox + op.x * scale).toDouble(), (oy + op.y * scale).toDouble())
        if (squeeze < 1f) g.scale(squeeze.toDouble(), 1.0)
        var x = 0f
        op.runs.forEachIndexed { i, r ->
            g.font = fonts[i]
            g.color = Color(BookPalette.argb(r.role, dark).toInt(), true)
            val start = x
            for (part in BookArrows.parts(r.text)) {
                if (part.length == 1 && BookArrows.isArrow(part[0])) { arrow(g, part[0], x, px); x += px * 0.9f }
                else { g.drawString(part, x, 0f); x += g.getFontMetrics(fonts[i]).stringWidth(part).toFloat() }
            }
            if (r.underline && r.text.isNotBlank()) { g.stroke = BasicStroke(maxOf(1f, px * 0.05f)); g.draw(Line2D.Float(start, px * 0.1f, x, px * 0.1f)) }
        }
        g.transform = saved
    }
}
