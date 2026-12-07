package app.deixis.desktop

import app.deixis.core.Content
import app.deixis.core.FileStore
import app.deixis.core.ImageFit
import app.deixis.core.LogoMark
import app.deixis.core.LogoStyle
import app.deixis.core.ImageContent
import app.deixis.core.Mode
import app.deixis.core.PdfContent
import app.deixis.core.ScriptureContent
import app.deixis.core.layoutScripture
import app.deixis.core.TextContent
import app.deixis.core.TextStyle
import app.deixis.core.VideoContent
import app.deixis.core.style
import app.deixis.core.layoutSlideText
import app.deixis.core.qrMatrix
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/** Что показывает экран, пока источник не подключился: знак, имя, PIN и адрес. */
/** Строка под PIN: адрес в сети и версия. */
private fun IdleInfo.addressLine() = address + if (version.isNotEmpty()) " · v$version" else ""

data class IdleInfo(
    val name: String, val pin: String, val address: String, val pairingUri: String?,
    /** «web» — QR открывает пульт в браузере (iPhone); «app» — QR для приложения Deixis. */
    val kind: String = "web",
    /** Версия программы: на экране подключения видна всегда. */
    val version: String = "",
    /** Кнопка «Выйти» на экране подключения: нет / есть / спрашивает подтверждение. */
    val exit: IdleExit = IdleExit.NONE,
)

/** Состояние кнопки «Выйти» на экране подключения. */
enum class IdleExit { NONE, BUTTON, ASK }

/**
 * Раскладка кнопки «Выйти» на экране подключения: общая для рисования ([SlideRenderer]) и для щелчка мышью
 * ([OutputWindow]). Размеры — доли кадра 16:9, как у остальной заставки; чисел в разметке нет.
 */
object ExitLayout {
    enum class Kind { EXIT, CANCEL, CLOSE }
    class Btn(val kind: Kind, val x: Int, val y: Int, val w: Int, val h: Int, val label: String, val text: Float) {
        fun contains(px: Int, py: Int) = px >= x && px < x + w && py >= y && py < y + h
    }

    const val BUTTON_W = 0.17f
    const val BUTTON_H = 0.06f
    const val MARGIN = 0.03f
    const val GAP = 0.015f
    const val TEXT = 0.026f
    const val RADIUS = 0.012f
    const val FILL_ALPHA = 28
    const val FILL_ALPHA_PRIMARY = 70
    const val TEXT_ALPHA = 200
    const val ASK_ALPHA = 150

    /** Единица раскладки: как у заставки подключения (на широком экране — кадр 16:9, на узком — по ширине). */
    fun unit(w: Int, h: Int): Float =
        if (w < h * app.deixis.core.SIDE_BY_SIDE_MIN_ASPECT) minOf(w.toFloat(), h * 9f / 16f) else minOf(h.toFloat(), w * 9f / 16f)

    /** Кнопки в правом нижнем углу; в режиме вопроса — «Отмена» и «Закрыть». */
    fun buttons(w: Int, h: Int, ask: Boolean): List<Btn> {
        val u = unit(w, h)
        val bw = (u * BUTTON_W).toInt()
        val bh = (u * BUTTON_H).toInt()
        val margin = (u * MARGIN).toInt()
        val gap = (u * GAP).toInt()
        val y = h - margin - bh
        val right = w - margin - bw
        val text = u * TEXT
        return if (!ask) listOf(Btn(Kind.EXIT, right, y, bw, bh, Words.exit, text))
        else listOf(Btn(Kind.CANCEL, right - bw - gap, y, bw, bh, Words.cancel, text), Btn(Kind.CLOSE, right, y, bw, bh, Words.close, text))
    }
}

/**
 * Рисует кадр приёмника в картинку. Отдельно от окна, поэтому кадр можно проверить в тесте
 * и сохранить снимком. Видео рисует VLC, сюда оно попадает только чёрным фоном.
 */
class SlideRenderer(
    private val files: FileStore,
    /** Прозрачность подписи (адреса). Для хромакея — 1: полупрозрачный текст после вырезания зелёного становится зелёным. */
    private val refAlpha: Float = REF_ALPHA,
) {

    private val frc = FontRenderContext(null, true, true)
    private var imageCache: Pair<String, BufferedImage>? = null

    /** Бросает исключение, если файл нельзя прочитать: вызывающий покажет чёрный экран и сообщит пульту. */
    fun render(
        width: Int, height: Int, content: Content?, mode: Mode, idle: IdleInfo?, now: Long = System.currentTimeMillis(),
        logo: LogoStyle = LogoStyle.WORDMARK,
        /** Своя картинка на «Логотипе»: вписана целиком на чёрном вместо знака. */
        logoImage: app.deixis.core.FileRef? = null,
    ): BufferedImage {
        // Слайд поверх видеофона — прозрачный: фон рисует окно из кадров видео, здесь только текст.
        val overVideo = (content?.style?.backgroundVideo != null || content?.style?.backgroundScene != null) && (mode == Mode.NORMAL || mode == Mode.CLEAR)
        val img = BufferedImage(width.coerceAtLeast(1), height.coerceAtLeast(1), if (overVideo) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        transparentBackground = overVideo
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            if (!overVideo) {
                g.color = Color.BLACK
                g.fillRect(0, 0, width, height)
            }
            when {
                mode == Mode.BLACK || mode == Mode.AWAY -> Unit
                mode == Mode.LOGO && logoImage != null -> drawFitted(g, width, height, loadCached(logoImage.sha256, logoImage.name))
                mode == Mode.LOGO -> drawLogo(g, width, height, logo)
                content == null -> if (idle != null) { drawIdle(g, width, height, idle); drawExit(g, width, height, idle) }
                content is TextContent -> drawText(g, width, height, content, clear = mode == Mode.CLEAR)
                content is ScriptureContent -> drawScripture(g, width, height, content, clear = mode == Mode.CLEAR)
                content is app.deixis.core.CountdownContent -> drawCountdown(g, width, height, content, now, clear = mode == Mode.CLEAR)
                content is app.deixis.core.QuizContent -> drawQuiz(g, width, height, content, now, clear = mode == Mode.CLEAR)
                content is app.deixis.core.BookContent -> BookDraw.draw(g, width, height, content.ops, content.ratio, content.dark)
                mode == Mode.CLEAR -> Unit
                content is ImageContent -> drawFitted(g, width, height, loadImage(content))
                content is PdfContent -> drawFitted(g, width, height, loadPdfPage(content, width, height))
                content is VideoContent -> Unit
            }
        } finally {
            g.dispose()
        }
        return img
    }

    /**
     * Слайд для превью пульта на этом компьютере — тем же движком, что зал, поэтому превью совпадает с залом.
     * [transparent] — без фона: фон (фото, видеофон) рисует само превью. [logo] — заставка «Логотип».
     */
    fun renderPreview(width: Int, height: Int, content: Content?, clear: Boolean, transparent: Boolean, logo: LogoStyle? = null): BufferedImage {
        val img = BufferedImage(width.coerceAtLeast(1), height.coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
        transparentBackground = transparent
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            when {
                logo != null -> drawLogo(g, width, height, logo)
                content is TextContent -> drawText(g, width, height, content, clear)
                content is ScriptureContent -> drawScripture(g, width, height, content, clear)
            }
        } finally {
            g.dispose()
            transparentBackground = false
        }
        return img
    }

    /**
     * Слой «Наложения» без фона: только сами элементы — текст, Писание, отсчёт, картинка (с её прозрачностью), страница PDF.
     * Видео и трансляция в наложение не идут: под окном и так то, что на мониторе.
     */
    fun renderOverlay(width: Int, height: Int, content: Content, now: Long = System.currentTimeMillis()): BufferedImage {
        val img = BufferedImage(width.coerceAtLeast(1), height.coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
        transparentBackground = true
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            when (content) {
                is TextContent -> drawText(g, width, height, content, clear = false)
                is ScriptureContent -> drawScripture(g, width, height, content, clear = false)
                is app.deixis.core.CountdownContent -> drawCountdown(g, width, height, content, now, clear = false)
                is app.deixis.core.QuizContent -> drawQuiz(g, width, height, content, now, clear = false)
                is app.deixis.core.BookContent -> BookDraw.draw(g, width, height, content.ops, content.ratio, content.dark)
                is ImageContent -> drawFitted(g, width, height, loadImage(content))
                is PdfContent -> drawFitted(g, width, height, loadPdfPage(content, width, height))
                else -> Unit
            }
        } finally {
            g.dispose()
            transparentBackground = false
        }
        return img
    }

    /**
     * Экран ожидания: знак, имя, QR-код и PIN. На широком экране (16:9, 4:3, 32:9) — QR слева от PIN,
     * размеры от высоты 16:9-кадра внутри экрана; на квадратном и вертикальном — всё столбиком по ширине.
     * Строки, которые не помещаются по ширине, уменьшаются, а не обрезаются.
     */
    private fun drawIdle(g: Graphics2D, w: Int, h: Int, idle: IdleInfo) {
        val hint = if (idle.pairingUri != null) (if (idle.kind == "app") "Откройте Deixis на телефоне и наведите камеру на QR-код" else if (idle.kind == "play") "Наведите камеру телефона на QR-код — откроется игра" else "Наведите камеру телефона на QR-код — откроется пульт, приложение не нужно")
        else "Подключите компьютер к сети Wi-Fi, чтобы появился QR-код для телефона"
        val maxW = w * 0.9f
        if (w < h * app.deixis.core.SIDE_BY_SIDE_MIN_ASPECT) { drawIdleTall(g, w, h, idle, hint, maxW); return }
        // Кадр 16:9 внутри экрана: на 32:9 он по высоте, на 4:3 — по ширине.
        val u = minOf(h.toFloat(), w * 9f / 16f)
        val top = (h - u) / 2f
        drawWordmark(g, w, h, top + u * 0.36f, fitMark(u * 0.12f, maxW))
        val ui = Fonts.ui
        drawCentered(g, idle.name, fitFont(idle.name, ui.deriveFont(u * 0.04f), maxW), w, top + u * 0.50f, Color(255, 255, 255, 220))

        val qrSize = (u * 0.18f).toInt()
        val blockTop = (top + u * 0.58f).toInt()
        val textX: Int
        if (idle.pairingUri != null) {
            val qrX = w / 2 - qrSize - (u * 0.03f).toInt()
            drawQr(g, idle.pairingUri, qrX, blockTop, qrSize)
            textX = w / 2 + (u * 0.01f).toInt()
        } else {
            textX = w / 2 - (u * 0.15f).toInt()
        }
        g.color = Color(255, 255, 255, 150)
        g.font = ui.deriveFont(u * 0.025f)
        g.drawString("PIN для подключения", textX, blockTop + (u * 0.04f).toInt())
        g.color = Color.WHITE
        g.font = ui.deriveFont(mapOf(TextAttribute.TRACKING to 0.2f)).deriveFont(u * 0.07f)
        g.drawString(idle.pin.toCharArray().joinToString(" "), textX, blockTop + (u * 0.12f).toInt())
        g.color = Color(255, 255, 255, 150)
        g.font = ui.deriveFont(u * 0.025f)
        g.drawString(idle.addressLine(), textX, blockTop + (u * 0.17f).toInt())
        drawCentered(g, hint, fitFont(hint, ui.deriveFont(u * 0.025f), maxW), w, top + u * 0.88f, Color(255, 255, 255, 110))
    }

    /** «Выйти» в правом нижнем углу экрана подключения; щелчок обрабатывает окно по тем же прямоугольникам ([ExitLayout]). */
    private fun drawExit(g: Graphics2D, w: Int, h: Int, idle: IdleInfo) {
        if (idle.exit == IdleExit.NONE) return
        val ask = idle.exit == IdleExit.ASK
        val buttons = ExitLayout.buttons(w, h, ask)
        val u = ExitLayout.unit(w, h)
        for (b in buttons) {
            g.color = Color(255, 255, 255, if (ask && b.kind == ExitLayout.Kind.CANCEL) ExitLayout.FILL_ALPHA_PRIMARY else ExitLayout.FILL_ALPHA)
            val r = (u * ExitLayout.RADIUS).toInt() * 2
            g.fillRoundRect(b.x, b.y, b.w, b.h, r, r)
            val font = fitFont(b.label, Fonts.ui.deriveFont(b.text), b.w * 0.8f)
            val tl = TextLayout(b.label, font, frc)
            g.color = Color(255, 255, 255, ExitLayout.TEXT_ALPHA)
            tl.draw(g, b.x + (b.w - tl.advance) / 2f, b.y + b.h / 2f + tl.ascent / 2f - tl.descent / 2f)
        }
        if (ask) {
            val first = buttons.first()
            val font = Fonts.ui.deriveFont(u * ExitLayout.TEXT)
            val tl = TextLayout(Words.exitAsk, font, frc)
            g.color = Color(255, 255, 255, ExitLayout.ASK_ALPHA)
            tl.draw(g, first.x - u * ExitLayout.GAP * 2 - tl.advance, first.y + first.h / 2f + tl.ascent / 2f - tl.descent / 2f)
        }
    }

    /** Вертикальный и квадратный экран: знак, имя, QR, PIN, адрес и подсказка столбиком по центру. */
    private fun drawIdleTall(g: Graphics2D, w: Int, h: Int, idle: IdleInfo, hint: String, maxW: Float) {
        val u = minOf(w.toFloat(), h * 9f / 16f)
        val ui = Fonts.ui
        val qr = if (idle.pairingUri != null) (u * 0.5f).toInt() else 0
        // Высота столбика в долях u: знак, имя, QR, подпись PIN, PIN, адрес.
        val total = u * 0.22f + u * 0.1f + qr + u * 0.08f + u * 0.14f + u * 0.08f
        var y = (h - total) / 2f
        drawWordmark(g, w, h, y + u * 0.08f, fitMark(u * 0.16f, maxW))
        y += u * 0.22f
        drawCentered(g, idle.name, fitFont(idle.name, ui.deriveFont(u * 0.06f), maxW), w, y, Color(255, 255, 255, 220))
        y += u * 0.1f
        if (idle.pairingUri != null) { drawQr(g, idle.pairingUri, (w - qr) / 2, y.toInt(), qr); y += qr + u * 0.06f }
        drawCentered(g, "PIN для подключения", ui.deriveFont(u * 0.04f), w, y, Color(255, 255, 255, 150))
        y += u * 0.12f
        val pin = idle.pin.toCharArray().joinToString(" ")
        drawCentered(g, pin, ui.deriveFont(mapOf(TextAttribute.TRACKING to 0.2f)).deriveFont(u * 0.11f), w, y, Color.WHITE)
        y += u * 0.1f
        drawCentered(g, idle.addressLine(), fitFont(idle.addressLine(), ui.deriveFont(u * 0.04f), maxW), w, y, Color(255, 255, 255, 150))
        // Подсказка внизу экрана, в две строки, если не помещается.
        val hf = ui.deriveFont(u * 0.035f)
        val lines = app.deixis.core.wrapLine(hint, maxW) { TextLayout(it, hf, frc).advance }
        lines.forEachIndexed { i, line -> drawCentered(g, line, hf, w, h - u * 0.14f - (lines.size - 1 - i) * u * 0.05f, Color(255, 255, 255, 110)) }
    }

    /** Шрифт уменьшается, пока строка не уместится в [maxW]. */
    private fun fitFont(text: String, font: Font, maxW: Float): Font {
        val adv = TextLayout(text.ifEmpty { " " }, font, frc).advance
        return if (adv <= maxW) font else font.deriveFont(font.size2D * maxW / adv)
    }

    /** Кегль знака ΔΕΙΞΙΣ, при котором он умещается в [maxW]. */
    private fun fitMark(size: Float, maxW: Float): Float = minOf(size, maxW / app.deixis.core.LogoMark.WIDTH_EM)

    /** Заставка «Логотип»: знак ΔΕΙΞΙΣ, большая Δ значка, δεῖξις или Deixis — на всю ширину с полями. */
    private fun drawLogo(g: Graphics2D, w: Int, h: Int, style: LogoStyle) {
        g.color = Color.WHITE
        val text = LogoMark.text(style)
        if (text == null) {
            val (outer, inner) = LogoMark.delta(w.toFloat(), h.toFloat())
            val path = java.awt.geom.Path2D.Float(java.awt.geom.Path2D.WIND_EVEN_ODD)
            for (tri in listOf(outer, inner)) {
                path.moveTo(tri[0].first, tri[0].second)
                tri.drop(1).forEach { (x, y) -> path.lineTo(x, y) }
                path.closePath()
            }
            g.fill(path)
            return
        }
        val track = LogoMark.tracking(style)
        val probe = Fonts.mark.deriveFont(mapOf(TextAttribute.TRACKING to track)).deriveFont(PROBE)
        val em = (TextLayout(text, probe, frc).advance - PROBE * track) / PROBE
        val size = LogoMark.size(w.toFloat(), h.toFloat(), em, style)
        val layout = TextLayout(text, probe.deriveFont(size), frc)
        // Трекинг добавляет пробел и после последней буквы — вычитаем его, чтобы знак стоял ровно по центру.
        layout.draw(g, (w - (layout.advance - size * track)) / 2f, h / 2f + layout.ascent / 2f - layout.descent / 2f)
    }

    private fun drawWordmark(g: Graphics2D, w: Int, h: Int, centerY: Float, size: Float) {
        val font = Fonts.mark.deriveFont(mapOf(TextAttribute.TRACKING to 0.18f)).deriveFont(size)
        val layout = TextLayout("ΔΕΙΞΙΣ", font, frc)
        // Трекинг добавляет пробел и после последней буквы — вычитаем его, чтобы знак стоял ровно по центру.
        val width = layout.advance - size * 0.18f
        g.color = Color.WHITE
        layout.draw(g, (w - width) / 2f, centerY + layout.ascent / 2f - layout.descent / 2f)
    }

    private fun drawQr(g: Graphics2D, text: String, x: Int, y: Int, size: Int) {
        val m = qrMatrix(text)
        val pad = size / 12
        g.color = Color.WHITE
        g.fillRoundRect(x, y, size, size, size / 10, size / 10)
        val cell = (size - 2 * pad).toFloat() / m.size
        g.color = Color.BLACK
        for (r in m.indices) for (c in m[r].indices) if (m[r][c]) {
            g.fillRect((x + pad + c * cell).toInt(), (y + pad + r * cell).toInt(), kotlin.math.ceil(cell).toInt(), kotlin.math.ceil(cell).toInt())
        }
    }

    /** Фон оформления: цвет, поверх — картинка во весь экран с обрезкой краёв, как фон темы. */
    private var transparentBackground = false

    private fun drawBackground(g: Graphics2D, w: Int, h: Int, style: TextStyle) {
        if (transparentBackground) return
        g.color = Color(style.background.toInt(), true)
        g.fillRect(0, 0, w, h)
        val ref = style.backgroundImage ?: return
        val img = runCatching { loadCached(ref.sha256, ref.name) }.onFailure { e ->
            // Фон не читается (нет файла, формат не поддерживается): зал остаётся с цветом темы. Пишем один раз на файл.
            if (badBackgrounds.add(ref.sha256)) app.deixis.diag.Log.w("render", "фон темы «${ref.name}» не нарисован: ${e.message}")
        }.getOrNull() ?: return
        val scale = maxOf(w.toDouble() / img.width, h.toDouble() / img.height)
        val dw = (img.width * scale).toInt()
        val dh = (img.height * scale).toInt()
        g.drawImage(img, (w - dw) / 2, (h - dh) / 2, dw, dh, null)
    }

    private fun drawBox(g: Graphics2D, style: TextStyle, x: Float, y: Float, w: Float, h: Float, size: Float) {
        val box = style.box ?: return
        g.color = Color(box.toInt(), true)
        g.fill(java.awt.geom.RoundRectangle2D.Float(x, y, w, h, size * 0.2f, size * 0.2f))
    }

    /**
     * Оформление с учётом живого фона: образ сцены стоит сбоку, поэтому у слайда без своих полей текст уходит в другую сторону.
     * Поля темы, заданные автором, главнее.
     */
    private fun effectiveStyle(style: TextStyle): TextStyle {
        val bg = style.backgroundScene ?: return style
        if (style.margins != null) return style
        val m = app.deixis.core.effects.SceneText.sceneFor(bg)?.let { app.deixis.core.effects.SceneText.margins(it) } ?: return style
        return style.copy(margins = m)
    }

    /** Где текст слайда на кадре (доли кадра) — по нему живой фон гасит слои под словами. null — текста нет. */
    fun textBox(width: Int, height: Int, content: Content?): app.deixis.core.effects.TextBox? {
        val c = content as? TextContent ?: return null
        val st = effectiveStyle(c.style)
        val base = Fonts.slide
        val layout = layoutSlideText(
            c.text, c.ref, width.toFloat(), height.toFloat(), st,
            measure = { s, size -> base.deriveFont(size).getStringBounds(s, frc).width.toFloat() },
            ascent = { size -> base.deriveFont(size).getLineMetrics("Ag", frc).ascent },
            descent = { size -> base.deriveFont(size).getLineMetrics("Ag", frc).descent },
        )
        val b = layout.block ?: return null
        if (layout.lines.isEmpty() || b.width <= 0f) return null
        return app.deixis.core.effects.TextBox(((b.left + b.right) / 2f / width).toDouble(), ((b.top + b.bottom) / 2f / height).toDouble(), (b.width / 2f / width).toDouble(), (b.height / 2f / height).toDouble())
    }

    private fun drawText(g: Graphics2D, w: Int, h: Int, content: TextContent, clear: Boolean) {
        drawBackground(g, w, h, content.style)
        if (clear) return
        val c = content.copy(style = effectiveStyle(content.style))
        val color = Color(c.style.color.toInt(), true)
        val base = Fonts.slide
        val layout = layoutSlideText(
            c.text, c.ref, w.toFloat(), h.toFloat(), c.style,
            measure = { s, size -> base.deriveFont(size).getStringBounds(s, frc).width.toFloat() },
            ascent = { size -> base.deriveFont(size).getLineMetrics("Ag", frc).ascent },
            descent = { size -> base.deriveFont(size).getLineMetrics("Ag", frc).descent },
        )
        val font = base.deriveFont(layout.fontSize)
        layout.block?.let { b -> drawBox(g, c.style, b.left, b.top, b.width, b.height, layout.fontSize) }
        for (line in layout.lines) {
            drawStyledLine(g, TextLayout(line.text, font, frc), line.x, line.baseline, color, layout.fontSize, c.style)
        }
        layout.ref?.let {
            val ref = TextLayout(it, Fonts.ui.deriveFont(layout.refFontSize), frc)
            g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, refAlpha)
            g.color = color
            ref.draw(g, layout.refRight - ref.advance, layout.refBaseline)
            g.composite = AlphaComposite.SrcOver
        }
    }

    private fun drawScripture(g: Graphics2D, w: Int, h: Int, c: ScriptureContent, clear: Boolean) {
        drawBackground(g, w, h, c.style)
        if (clear) return
        val color = Color(c.style.color.toInt(), true)
        val base = Fonts.slide
        val lines = layoutScripture(
            c, w.toFloat(), h.toFloat(),
            measure = { s, size -> base.deriveFont(size).getStringBounds(s, frc).width.toFloat() },
            ascent = { size -> base.deriveFont(size).getLineMetrics("Ag", frc).ascent },
            descent = { size -> base.deriveFont(size).getLineMetrics("Ag", frc).descent },
        )
        if (c.style.box != null && lines.isNotEmpty()) {
            val size = lines.filter { !it.ref }.maxOfOrNull { it.size } ?: lines.first().size
            val left = lines.minOf { it.x }
            val right = lines.maxOf { it.x + base.deriveFont(it.size).getStringBounds(it.text, frc).width.toFloat() }
            val top = lines.minOf { it.baseline - it.size }
            val bottom = lines.maxOf { it.baseline + it.size * 0.3f }
            val pad = size * 0.35f
            drawBox(g, c.style, left - pad, top - pad * 0.6f, right - left + 2 * pad, bottom - top + 1.2f * pad, size)
        }
        for (l in lines) {
            val layout = TextLayout(l.text, base.deriveFont(l.size), frc)
            if (l.ref) {
                g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, refAlpha)
                g.color = color
                layout.draw(g, l.x, l.baseline)
                g.composite = AlphaComposite.SrcOver
            } else {
                drawStyledLine(g, layout, l.x, l.baseline, color, l.size, c.style)
            }
        }
    }

    /** Обратный отсчёт: цифры в ячейках одной ширины (не дрожат), подпись сверху или снизу, после нуля — свой цвет. */
    private fun drawCountdown(g: Graphics2D, w: Int, h: Int, c: app.deixis.core.CountdownContent, now: Long, clear: Boolean) {
        drawBackground(g, w, h, c.style)
        val face = app.deixis.core.countdownFace(c, now)
        if (clear || face.hidden) return
        val base = if (c.font == "serif") Fonts.mark else Fonts.slide
        val text = if (c.style.caps) face.text.uppercase() else face.text
        val l = app.deixis.core.layoutCountdown(
            c, text, w.toFloat(), h.toFloat(),
            measure = { s, size -> base.deriveFont(size).getStringBounds(s, frc).width.toFloat() },
            ascent = { size -> base.deriveFont(size).getLineMetrics("0", frc).ascent },
            descent = { size -> base.deriveFont(size).getLineMetrics("0", frc).descent },
        )
        val color = Color((if (face.overtime) c.overtimeColor else c.style.color).toInt(), true)
        val font = base.deriveFont(l.size)
        for ((ch, x) in l.cells) drawStyledLine(g, TextLayout(ch, font, frc), x, l.baseline, color, l.size, c.style)
        c.label?.takeIf { it.isNotBlank() }?.let { label ->
            val text2 = if (c.style.caps) label.uppercase() else label
            drawStyledLine(g, TextLayout(text2, Fonts.slide.deriveFont(l.labelSize), frc), l.labelX, l.labelBaseline, Color(c.style.color.toInt(), true), l.labelSize, c.style)
        }
    }

    /** Вопрос викторины: раскладку считает core ([app.deixis.core.layoutQuiz]), здесь только рисование. */
    private fun drawQuiz(g: Graphics2D, w: Int, h: Int, c: app.deixis.core.QuizContent, now: Long, clear: Boolean) {
        drawBackground(g, w, h, c.style)
        if (clear) return
        val base = Fonts.slide
        val l = app.deixis.core.layoutQuiz(
            c, w.toFloat(), h.toFloat(), now,
            measure = { s, size -> base.deriveFont(size).getStringBounds(s, frc).width.toFloat() },
            ascent = { size -> base.deriveFont(size).getLineMetrics("0", frc).ascent },
        )
        val ink = Color(c.style.color.toInt(), true)
        fun alpha(color: Color, a: Float) = Color(color.red, color.green, color.blue, (color.alpha * a).toInt().coerceIn(0, 255))
        fun round(r: app.deixis.core.QuizRect, radius: Float) = java.awt.geom.RoundRectangle2D.Float(r.left, r.top, r.width, r.height, radius, radius)
        fun line(text: String, x: Float, y: Float, size: Float, color: Color) =
            drawStyledLine(g, TextLayout(text, base.deriveFont(size), frc), x, y, color, size, c.style)
        for (q in l.question) line(q.text, q.x, q.baseline, l.questionSize, ink)
        for (o in l.options) {
            val radius = o.box.height * 0.22f
            val st = o.state
            val dim = st == app.deixis.core.QuizOptionState.DIM
            val textColor = if (dim) alpha(ink, app.deixis.core.QuizColors.DIM_ALPHA) else ink
            g.color = when (st) {
                app.deixis.core.QuizOptionState.RIGHT -> Color(app.deixis.core.QuizColors.RIGHT.toInt(), true)
                app.deixis.core.QuizOptionState.WRONG -> Color(app.deixis.core.QuizColors.WRONG.toInt(), true)
                else -> alpha(ink, app.deixis.core.QuizColors.PLATE_ALPHA * (if (dim) app.deixis.core.QuizColors.DIM_ALPHA else 1f))
            }
            g.fill(round(o.box, radius))
            if (st == app.deixis.core.QuizOptionState.PICKED) {
                g.color = Color(app.deixis.core.QuizColors.PICKED_OUTLINE.toInt(), true)
                g.stroke = BasicStroke(o.box.height * 0.05f)
                g.draw(round(o.box, radius))
            }
            g.color = alpha(ink, app.deixis.core.QuizColors.BADGE_ALPHA * (if (dim) app.deixis.core.QuizColors.DIM_ALPHA else 1f))
            g.fill(round(o.badge, o.badge.height * 0.3f))
            line(o.mark, o.markX, o.markBaseline, o.markSize, textColor)
            for (t in o.lines) line(t.text, t.x, t.baseline, o.size, textColor)
        }
        l.meta?.let { line(it.text, it.x, it.baseline, l.metaSize, alpha(ink, 0.75f)) }
        if (c.totalMs > 0) {
            g.color = alpha(ink, app.deixis.core.QuizColors.TRACK_ALPHA)
            g.fill(round(l.barTrack, l.barTrack.height))
            g.color = Color(app.deixis.core.QuizColors.BAR.toInt(), true)
            g.fill(round(l.bar, l.bar.height))
        }
    }

    private fun drawStyledLine(g: Graphics2D, layout: TextLayout, x: Float, y: Float, color: Color, size: Float, style: TextStyle) {
        val shape = layout.getOutline(AffineTransform.getTranslateInstance(x.toDouble(), y.toDouble()))
        if (style.shadow) {
            // Мягкая тень из нескольких полупрозрачных слоёв цвета тени оформления.
            val off = size * 0.04f
            val sc = Color(style.shadowColor.toInt(), true)
            for (i in 3 downTo 1) {
                g.color = Color(sc.red, sc.green, sc.blue, (sc.alpha * 0.28f).toInt().coerceIn(0, 255))
                val t = AffineTransform.getTranslateInstance(off * 0.5, off * i * 0.6)
                g.fill(t.createTransformedShape(shape))
            }
        }
        if (style.outline) {
            g.color = Color(style.outlineColor.toInt(), true)
            g.stroke = BasicStroke(size * style.outlineWidth, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(shape)
        }
        g.color = color
        g.fill(shape)
    }

    private fun drawCentered(g: Graphics2D, text: String, font: Font, w: Int, centerY: Float, color: Color) {
        val layout = TextLayout(text, font, frc)
        g.color = color
        layout.draw(g, (w - layout.advance) / 2f, centerY + layout.ascent / 2f)
    }

    private fun drawFitted(g: Graphics2D, w: Int, h: Int, img: BufferedImage) {
        val scale = minOf(w.toDouble() / img.width, h.toDouble() / img.height)
        val dw = (img.width * scale).toInt()
        val dh = (img.height * scale).toInt()
        g.drawImage(img, (w - dw) / 2, (h - dh) / 2, dw, dh, null)
    }

    private fun loadImage(c: ImageContent): BufferedImage = loadCached(c.file.sha256, c.file.name)

    private val backgrounds = object : LinkedHashMap<String, BufferedImage>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BufferedImage>?) = size > 3
    }

    private val badBackgrounds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun loadCached(sha: String, name: String): BufferedImage {
        imageCache?.let { (key, img) -> if (key == sha) return img }
        synchronized(backgrounds) { backgrounds[sha] }?.let { return it }
        val file = files.file(sha) ?: error("Нет файла «$name»")
        val img = readImage(file) ?: error("Формат «$name» не поддерживается")
        imageCache = sha to img
        synchronized(backgrounds) { backgrounds[sha] = img }
        return img
    }

    /**
     * Картинка читается с прореживанием под самый большой экран ([IMAGE_MAX_W]×[IMAGE_MAX_H]): снимок в 100 Мп или длинная
     * панорама не занимает память целиком. Поворот по метке EXIF применяется, чтобы фото с телефона не лежало на боку.
     */
    private fun readImage(file: java.io.File): BufferedImage? {
        val turn = ImageFit.turn(ImageFit.exifOrientation(file))
        val raw = runCatching { readSubsampled(file, turn) }.getOrNull() ?: ImageIO.read(file) ?: return null
        return turned(raw, turn)
    }

    private fun readSubsampled(file: java.io.File, turn: ImageFit.Turn): BufferedImage? =
        ImageIO.createImageInputStream(file)?.use { input ->
            val readers = ImageIO.getImageReaders(input)
            if (!readers.hasNext()) return null
            val reader = readers.next()
            try {
                reader.setInput(input, true, true)
                val (ow, oh) = ImageFit.orientedSize(reader.getWidth(0), reader.getHeight(0), turn)
                val s = ImageFit.sampleSize(ow, oh, IMAGE_MAX_W, IMAGE_MAX_H)
                val param = reader.defaultReadParam
                if (s > 1) param.setSourceSubsampling(s, s, 0, 0)
                reader.read(0, param)
            } finally {
                reader.dispose()
            }
        }

    private fun turned(src: BufferedImage, turn: ImageFit.Turn): BufferedImage {
        if (turn.identity) return src
        val (ow, oh) = ImageFit.orientedSize(src.width, src.height, turn)
        val out = BufferedImage(ow, oh, if (src.colorModel.hasAlpha()) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        val t = java.awt.geom.AffineTransform()
        t.translate(ow / 2.0, oh / 2.0)
        if (turn.mirror) t.scale(-1.0, 1.0)
        t.rotate(Math.toRadians(turn.degrees.toDouble()))
        t.translate(-src.width / 2.0, -src.height / 2.0)
        val g = out.createGraphics()
        try { g.drawImage(src, t, null) } finally { g.dispose() }
        return out
    }

    private fun loadPdfPage(c: PdfContent, w: Int, h: Int): BufferedImage {
        val file = files.file(c.file.sha256) ?: error("Нет файла «${c.file.name}»")
        return PdfPages.page(file, c.page, w, h, c.file.name)
    }
}

/** Предел размера картинки в памяти: больше 4K экрана читать незачем. */
private const val IMAGE_MAX_W = 3840
private const val IMAGE_MAX_H = 2160

/** Подпись чуть тише основного текста. */
const val REF_ALPHA = 0.75f

object Fonts {
    val mark: Font by lazy { load("/web/GFSDidot-Regular.ttf") }
    val slide: Font by lazy { load("/web/NotoSans-SemiBold.ttf") }
    val ui: Font by lazy { load("/web/NotoSans-SemiBold.ttf") }

    private fun load(path: String): Font =
        Fonts::class.java.getResourceAsStream(path)!!.use { Font.createFont(Font.TRUETYPE_FONT, it) }
}

/** Страница PDF в PNG для браузеров зрителей (из того же открытого документа, что и зал). */
fun renderPdfPagePng(file: java.io.File, page: Int, maxWidth: Int): ByteArray {
    val img = PdfPages.page(file, page, maxWidth, 0)
    return java.io.ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
}

/** Кегль, которым меряется ширина надписи знака. */
private const val PROBE = 100f
