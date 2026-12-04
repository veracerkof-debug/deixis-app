package app.deixis.desktop

import app.deixis.core.Content
import app.deixis.core.FileStore
import app.deixis.core.HAlign
import app.deixis.core.ImageContent
import app.deixis.core.Margins
import app.deixis.core.Mode
import app.deixis.core.OutputLayout
import app.deixis.core.PdfContent
import app.deixis.core.ScreenContent
import app.deixis.core.ScriptureContent
import app.deixis.core.TextContent
import app.deixis.core.TextStyle
import app.deixis.core.VAlign
import app.deixis.core.VideoContent
import app.deixis.core.VideoState
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.font.TextLayout
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Токены вывода на мониторы. Зал, титры и хромакей — содержимое (DESIGN.md, «Вывод на экран»);
 * вид «Сцена» смотрит только ведущий, его подписи берут оттенки тёмной темы пульта.
 */
object OutputTokens {
    val black = Color(0x000000)
    val ink = Color(0xFFFFFF)
    /** `--l2` тёмной темы: подписи. */
    val l2 = Color(0x8D8D93)
    /** `--cell` тёмной темы: подложка окон «Сейчас» и «Далее». */
    val cell = Color(0x1C1C1E)
    /** `--tint` тёмной темы: время показа, полоса видео. */
    val tint = Color(0xBC9361)
    /** `--live` тёмной темы: метка «в зале чёрный экран» и подобные. */
    val live = Color(0xB96E65)
    /** Хромакей: чистый зелёный для OBS и vMix. */
    const val CHROMA_ARGB = 0xFF00FF00
    const val BLACK_ARGB = 0xFF000000
    const val INK_ARGB = 0xFFFFFFFF
    const val OUTLINE_ARGB = 0xFF000000

    // Доли меньшей стороны экрана.
    const val STAGE_PAD = 0.035f
    const val STAGE_LABEL = 0.032f
    const val STAGE_CLOCK = 0.17f
    const val STAGE_TIMER = 0.085f
    const val STAGE_NOTE = 0.045f
    const val STAGE_RADIUS = 0.018f
    /** Доля ширины под окно «Сейчас». */
    const val STAGE_CURRENT_WIDTH = 0.62f
    /** Вертикальный монитор: доля высоты под окно «Сейчас» (остальное — «Далее»). */
    const val STAGE_CURRENT_HEIGHT = 0.62f

    // Титры: поля в процентах от экрана (низ экрана), предел кегля — доля меньшей стороны.
    val CAPTION_MARGINS = Margins(left = 6f, top = 64f, right = 6f, bottom = 7f)
    const val CAPTION_SIZE = 8f
    const val CAPTION_OUTLINE = 0.08f
}

/** Всё, что нужно для кадра любой раскладки. */
data class FrameState(
    val content: Content?,
    val mode: Mode,
    val next: Content? = null,
    val video: VideoState? = null,
    val startedAt: Long? = null,
    val now: Long = System.currentTimeMillis(),
    val idle: IdleInfo? = null,
    /** Идущий обратный отсчёт — для «Сцены», даже когда в зале уже другое. */
    val timer: app.deixis.core.CountdownContent? = null,
    /** Слой поверх показа; рисуется поверх кадра зала, сам кадр от него не зависит. */
    val overlays: app.deixis.core.Overlays = app.deixis.core.Overlays(),
    /** Вид заставки «Логотип». */
    val logo: app.deixis.core.LogoStyle = app.deixis.core.LogoStyle.WORDMARK,
    /** Своя картинка на «Логотипе» вместо знака. */
    val logoImage: app.deixis.core.FileRef? = null,
    /** Область показа: картинка зала помещается в четырёхугольник (дверной проём, участок стены). */
    val area: app.deixis.core.ProjectionArea? = null,
    /** Светильник (только Deixis Dev): зал заливается цветом по [app.deixis.core.light.LightEngine], остального нет. */
    val light: app.deixis.core.light.LightState? = null,
) {
    /** Что сейчас написано на отсчётах (в зале и в «Сцене»): кадр перерисовывается, только когда это меняется. */
    val countdownText: String?
        get() = listOfNotNull(content as? app.deixis.core.CountdownContent, timer).takeIf { it.isNotEmpty() }
            ?.joinToString("|") { app.deixis.core.countdownFace(it, now).text }
}

/**
 * Текст и Писание титрами внизу экрана: на чёрном (проектор поверх сцены) или на чистом зелёном (хромакей).
 * Фото, PDF и видео в титры не попадают; «Чёрный», «Логотип» и «Очистить» убирают титры.
 */
fun captionContent(content: Content?, mode: Mode, chroma: Boolean): Content? {
    if (mode != Mode.NORMAL) return null
    fun style(src: TextStyle) = TextStyle(
        background = if (chroma) OutputTokens.CHROMA_ARGB else OutputTokens.BLACK_ARGB,
        color = OutputTokens.INK_ARGB,
        sizePercent = OutputTokens.CAPTION_SIZE,
        // Тень на хромакее даёт грязный край после вырезания фона: вместо неё — обводка.
        shadow = !chroma,
        outline = chroma,
        outlineColor = OutputTokens.OUTLINE_ARGB,
        outlineWidth = OutputTokens.CAPTION_OUTLINE,
        caps = src.caps,
        align = HAlign.CENTER,
        valign = VAlign.BOTTOM,
        margins = OutputTokens.CAPTION_MARGINS,
        lineHeight = src.lineHeight,
    )
    return when (content) {
        is TextContent -> content.copy(style = style(content.style))
        is ScriptureContent -> content.copy(style = style(content.style), refPosition = app.deixis.core.RefPosition.BOTTOM)
        else -> null
    }
}

/** Плотность слоя «Наложения» (0–100 %) — в альфу 0–255. */
fun overlayAlpha(dim: Int): Int = (dim.coerceIn(0, 100) * 255 + 50) / 100

/** Что из показа идёт в «Наложение»: текст и Писание — титрами внизу, отсчёт, картинки и PDF — как есть; видео и трансляция — нет. */
fun overlayContent(content: Content): Content? = when (content) {
    is TextContent, is ScriptureContent -> captionContent(content, Mode.NORMAL, chroma = false)
    is app.deixis.core.CountdownContent, is ImageContent, is PdfContent -> content
    else -> null
}

/** Текст для вида «Сцена»: крупно и без оформления зала, чтобы читалось с расстояния. */
internal fun readableContent(content: Content): Content = when (content) {
    is TextContent -> content.copy(style = TextStyle(caps = content.style.caps, shadow = false))
    is ScriptureContent -> content.copy(style = TextStyle(caps = content.style.caps, shadow = false))
    else -> content
}

/**
 * Кадры раскладок монитора. Зал рисует [SlideRenderer] как есть; «Сцена», «Титры» и «Хромакей» — здесь.
 * Один экземпляр на окно: кэш картинок своё у каждого монитора.
 */
class OutputFrames(files: FileStore) {
    private val slides = SlideRenderer(files)
    private val chromaSlides = SlideRenderer(files, refAlpha = 1f)

    /** Прямоугольник текста слайда в долях кадра (для живого фона). */
    fun textBox(width: Int, height: Int, content: Content?): app.deixis.core.effects.TextBox? = slides.textBox(width, height, content)
    private val frc = FontRenderContext(null, true, true)
    private val clock = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

    // Окна «Сейчас» и «Далее» перерисовываются раз в секунду из-за часов: сами слайды берутся из кэша.
    private val panels = object : LinkedHashMap<Triple<Content, Int, Int>, BufferedImage>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<Content, Int, Int>, BufferedImage>?) = size > 6
    }

    @Synchronized
    fun render(layout: OutputLayout, width: Int, height: Int, s: FrameState, dim: Int = app.deixis.core.OVERLAY_DIM_DEFAULT): BufferedImage = when (layout) {
        OutputLayout.OVERLAY -> overlay(width, height, s, dim)
        OutputLayout.HALL -> slides.render(
            width, height,
            s.content.takeUnless { (it is VideoContent || it is ScreenContent) && s.mode == Mode.NORMAL },
            // Экран ожидания (PIN, QR, адрес) — только когда показывать нечего. Пока идёт видео или трансляция,
            // кадр под ними — чёрный: если видео не запустилось, зал видит чёрное, а не PIN для захвата пульта.
            s.mode, s.idle.takeIf { s.content == null }, s.now, s.logo, s.logoImage,
        )
        OutputLayout.LOWER_THIRD -> caption(width, height, s, chroma = false)
        OutputLayout.CHROMA -> caption(width, height, s, chroma = true)
        OutputLayout.STAGE -> stage(width, height, s)
    }

    /**
     * «Наложение»: полупрозрачный слой плотности [dim] % и поверх — элементы показа; текст и Писание — титрами внизу.
     * «Чёрный», «Логотип» и «Уйти» убирают всё — на мониторе то, что под окном; «Очистить» оставляет только слой.
     */
    private fun overlay(w: Int, h: Int, s: FrameState, dim: Int): BufferedImage {
        val img = BufferedImage(w.coerceAtLeast(1), h.coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
        if (s.mode != Mode.NORMAL && s.mode != Mode.CLEAR) return img
        val g = img.createGraphics()
        try {
            g.color = Color(0, 0, 0, overlayAlpha(dim))
            g.fillRect(0, 0, w, h)
            val c = s.content?.takeIf { s.mode == Mode.NORMAL }?.let { overlayContent(it) } ?: return img
            g.drawImage(slides.renderOverlay(w, h, c, s.now), 0, 0, null)
        } finally {
            g.dispose()
        }
        return img
    }

    private fun caption(w: Int, h: Int, s: FrameState, chroma: Boolean): BufferedImage {
        val c = captionContent(s.content, s.mode, chroma)
        if (c != null) return (if (chroma) chromaSlides else slides).render(w, h, c, Mode.NORMAL, null)
        val img = BufferedImage(w.coerceAtLeast(1), h.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(if (chroma) OutputTokens.CHROMA_ARGB.toInt() else OutputTokens.BLACK_ARGB.toInt(), true)
        g.fillRect(0, 0, w, h)
        g.dispose()
        return img
    }

    // Вид «Сцена»: слева крупно то, что сейчас в зале, справа — следующий слайд, часы и время показа.
    // «Чёрный», «Логотип» и «Очистить» видны меткой: сам слайд у ведущего не гаснет никогда.
    private fun stage(w: Int, h: Int, s: FrameState): BufferedImage {
        val img = BufferedImage(w.coerceAtLeast(1), h.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.color = OutputTokens.black
            g.fillRect(0, 0, w, h)
            now = s.now
            val short = minOf(w, h).toFloat()
            val pad = short * OutputTokens.STAGE_PAD
            val label = short * OutputTokens.STAGE_LABEL
            val labelH = label * 2f
            // Вертикальный и квадратный монитор: «Сейчас» сверху, «Далее» и часы под ним.
            if (w < h * app.deixis.core.SIDE_BY_SIDE_MIN_ASPECT) { stageTall(g, w, h, s, short, pad, label, labelH); return img }
            val leftW = w * OutputTokens.STAGE_CURRENT_WIDTH - pad * 1.5f
            val rightX = pad + leftW + pad
            val rightW = w - rightX - pad

            // Сейчас
            drawLabel(g, "Сейчас", pad, pad, label, OutputTokens.l2)
            modeLabel(s.mode)?.let { drawPill(g, it, pad + leftW, pad, label) }
            val curTop = pad + labelH
            drawPanel(g, s.content, s.video, pad, curTop, leftW, h - curTop - pad, short, current = true)

            // Далее
            drawLabel(g, "Далее", rightX, pad, label, OutputTokens.l2)
            val nextH = minOf(rightW * 9f / 16f, (h - curTop - pad) * 0.45f)
            if (s.next != null) drawPanel(g, s.next, null, rightX, curTop, rightW, nextH, short, current = false)
            else drawNote(g, "Нет следующего слайда", rightX, curTop, rightW, nextH, short, OutputTokens.l2)

            // Часы и время с начала показа
            val clockSize = minOf(short * OutputTokens.STAGE_CLOCK, rightW / 3.2f)
            val timerSize = minOf(short * OutputTokens.STAGE_TIMER, rightW / 4.5f)
            val bottom = h - pad
            val timerBase = bottom - label * 1.6f
            drawLabel(g, "С начала показа", rightX, bottom - label * 1.2f, label, OutputTokens.l2)
            drawText(g, elapsed(s.startedAt, s.now), rightX, timerBase, timerSize, OutputTokens.tint)
            drawText(g, clock.format(Instant.ofEpochMilli(s.now)), rightX, timerBase - timerSize * 1.25f, clockSize, OutputTokens.ink)
            drawStageTimer(g, s, rightX, timerBase - timerSize * 1.25f - clockSize * 1.1f, timerSize, rightW)
        } finally {
            g.dispose()
        }
        return img
    }

    private fun stageTall(g: Graphics2D, w: Int, h: Int, s: FrameState, short: Float, pad: Float, label: Float, labelH: Float) {
        val innerW = w - pad * 2
        val clockSize = minOf(short * OutputTokens.STAGE_CLOCK, innerW / 3.2f)
        val timerSize = minOf(short * OutputTokens.STAGE_TIMER, innerW / 4.5f)
        val clockBlock = clockSize * 1.25f + timerSize + label * 2.4f + if (s.timer != null) timerSize * 1.3f else 0f
        val avail = h - pad * 3 - labelH * 2 - clockBlock
        val curH = avail * OutputTokens.STAGE_CURRENT_HEIGHT
        val nextH = avail - curH

        drawLabel(g, "Сейчас", pad, pad, label, OutputTokens.l2)
        modeLabel(s.mode)?.let { drawPill(g, it, pad + innerW, pad, label) }
        val curTop = pad + labelH
        drawPanel(g, s.content, s.video, pad, curTop, innerW, curH, short, current = true)

        val nextLabel = curTop + curH + pad
        drawLabel(g, "Далее", pad, nextLabel, label, OutputTokens.l2)
        val nextTop = nextLabel + labelH
        if (s.next != null) drawPanel(g, s.next, null, pad, nextTop, innerW, nextH, short, current = false)
        else drawNote(g, "Нет следующего слайда", pad, nextTop, innerW, nextH, short, OutputTokens.l2)

        val bottom = h - pad
        val timerBase = bottom - label * 1.6f
        drawLabel(g, "С начала показа", pad, bottom - label * 1.2f, label, OutputTokens.l2)
        drawText(g, elapsed(s.startedAt, s.now), pad, timerBase, timerSize, OutputTokens.tint)
        drawText(g, clock.format(Instant.ofEpochMilli(s.now)), pad, timerBase - timerSize * 1.25f, clockSize, OutputTokens.ink)
        drawStageTimer(g, s, pad, timerBase - timerSize * 1.25f - clockSize * 1.1f, timerSize, innerW)
    }

    private fun modeLabel(mode: Mode): String? = when (mode) {
        Mode.NORMAL -> null
        Mode.BLACK -> "В зале чёрный экран"
        Mode.LOGO -> "В зале логотип"
        Mode.CLEAR -> "В зале текст скрыт"
        Mode.AWAY -> "Deixis ушёл с экранов"
    }

    private var now = System.currentTimeMillis()

    /** Отсчёт в «Сцене» отдельной строкой, если в зале уже не он: «Отсчёт 4:59», после нуля — красным. */
    private fun drawStageTimer(g: Graphics2D, s: FrameState, x: Float, baseline: Float, size: Float, maxW: Float) {
        val t = s.timer ?: return
        if ((s.content as? app.deixis.core.CountdownContent)?.id == t.id) return
        val face = app.deixis.core.countdownFace(t, s.now)
        if (face.hidden) return
        val text = "Отсчёт " + face.text
        // Не шире колонки: кегль уменьшается под длинное время («Отсчёт 1:04:59.3»).
        val adv = font(size).getStringBounds(text, frc).width.toFloat()
        val fitted = if (adv > maxW) size * maxW / adv else size
        drawText(g, text, x, baseline, fitted, if (face.overtime) Color(t.overtimeColor.toInt(), true) else OutputTokens.ink)
    }

    private fun drawPanel(g: Graphics2D, c: Content?, video: VideoState?, x: Float, y: Float, w: Float, h: Float, short: Float, current: Boolean) {
        val radius = short * OutputTokens.STAGE_RADIUS
        when (c) {
            null -> drawNote(g, "Ожидание показа", x, y, w, h, short, OutputTokens.l2)
            is TextContent, is ScriptureContent -> {
                fill(g, x, y, w, h, radius, OutputTokens.black)
                blit(g, readableContent(c), x, y, w, h)
            }
            // Отсчёт меняется каждый миг: рисуется сразу, без запаса готовых картинок.
            is app.deixis.core.CountdownContent, is app.deixis.core.QuizContent, is app.deixis.core.BookContent -> runCatching { slides.render(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1), c, Mode.NORMAL, null, now) }
                .getOrNull()?.let { g.drawImage(it, x.toInt(), y.toInt(), null) }
            // Фото и страница вписываются в окно со своими пропорциями: на любом формате монитора без обрезки.
            is ImageContent, is PdfContent -> blit(g, c, x, y, w, h)
            is VideoContent -> drawVideo(g, c, if (current) video else null, x, y, w, h, short)
            is ScreenContent -> drawNote(g, "Трансляция экрана", x, y, w, h, short, OutputTokens.ink)
        }
    }

    private fun blit(g: Graphics2D, c: Content, x: Float, y: Float, w: Float, h: Float) {
        val pw = w.toInt().coerceAtLeast(1)
        val ph = h.toInt().coerceAtLeast(1)
        val key = Triple(c, pw, ph)
        val img = panels[key] ?: runCatching { slides.render(pw, ph, c, Mode.NORMAL, null) }.getOrNull()?.also { panels[key] = it } ?: return
        g.drawImage(img, x.toInt(), y.toInt(), null)
    }

    private fun drawVideo(g: Graphics2D, c: VideoContent, v: VideoState?, x: Float, y: Float, w: Float, h: Float, short: Float) {
        fill(g, x, y, w, h, short * OutputTokens.STAGE_RADIUS, OutputTokens.cell)
        val size = short * OutputTokens.STAGE_NOTE * 1.4f
        val inner = w * 0.08f
        val left = x + inner
        val right = x + w - inner
        val mid = y + h / 2f
        // Знак «идёт» или «пауза» рисуется фигурой: в шрифте слайдов нет таких символов.
        val icon = size * 0.9f
        g.color = OutputTokens.ink
        if (v?.playing == false) {
            g.fill(RoundRectangle2D.Float(left, mid - size * 1.6f, icon * 0.32f, icon, 2f, 2f))
            g.fill(RoundRectangle2D.Float(left + icon * 0.55f, mid - size * 1.6f, icon * 0.32f, icon, 2f, 2f))
        } else {
            val p = Path2D.Float()
            p.moveTo(left, mid - size * 1.6f); p.lineTo(left + icon * 0.85f, mid - size * 1.6f + icon / 2f); p.lineTo(left, mid - size * 1.6f + icon); p.closePath()
            g.fill(p)
        }
        drawText(g, fitLine(c.file.name, size, right - left - icon * 1.4f), left + icon * 1.4f, mid - size * 1.6f + icon * 0.85f, size, OutputTokens.ink)
        if (v != null) {
            val barY = mid + size * 0.2f
            val barH = size * 0.18f
            fill(g, left, barY, right - left, barH, barH, OutputTokens.l2.darker())
            val part = if (v.durationMs > 0) (v.positionMs.toFloat() / v.durationMs).coerceIn(0f, 1f) else 0f
            if (part > 0f) fill(g, left, barY, (right - left) * part, barH, barH, OutputTokens.tint)
            val time = duration(v.positionMs) + if (v.durationMs > 0) " / " + duration(v.durationMs) else ""
            drawText(g, time, left, barY + barH + size * 1.4f, size, OutputTokens.ink)
        }
    }

    private fun drawNote(g: Graphics2D, text: String, x: Float, y: Float, w: Float, h: Float, short: Float, color: Color) {
        fill(g, x, y, w, h, short * OutputTokens.STAGE_RADIUS, OutputTokens.cell)
        val size = minOf(short * OutputTokens.STAGE_NOTE, h / 4f)
        val line = fitLine(text, size, w * 0.9f)
        val layout = TextLayout(line, font(size), frc)
        g.color = color
        layout.draw(g, x + (w - layout.advance) / 2f, y + h / 2f + layout.ascent / 2f - layout.descent / 2f)
    }

    private fun drawPill(g: Graphics2D, text: String, right: Float, top: Float, size: Float) {
        val layout = TextLayout(text, font(size), frc)
        val padX = size * 0.7f
        val pillH = size * 1.6f
        val pillW = layout.advance + padX * 2
        fill(g, right - pillW, top - size * 0.3f, pillW, pillH, pillH, OutputTokens.live)
        g.color = OutputTokens.ink
        layout.draw(g, right - pillW + padX, top - size * 0.3f + pillH / 2f + layout.ascent / 2f - layout.descent / 2f)
    }

    private fun drawLabel(g: Graphics2D, text: String, x: Float, top: Float, size: Float, color: Color) =
        drawText(g, text, x, top + size, size, color)

    private fun drawText(g: Graphics2D, text: String, x: Float, baseline: Float, size: Float, color: Color) {
        if (text.isEmpty()) return
        g.color = color
        TextLayout(text, font(size), frc).draw(g, x, baseline)
    }

    /** Строка, которая не помещается, укорачивается с многоточием. */
    private fun fitLine(text: String, size: Float, maxW: Float): String {
        val f = font(size)
        fun width(s: String) = f.getStringBounds(s, frc).width.toFloat()
        if (text.isEmpty() || width(text) <= maxW) return text
        var n = text.length
        while (n > 1 && width(text.take(n) + "…") > maxW) n--
        return text.take(n) + "…"
    }

    private fun fill(g: Graphics2D, x: Float, y: Float, w: Float, h: Float, r: Float, color: Color) {
        g.color = color
        g.fill(RoundRectangle2D.Float(x, y, w, h, r, r))
    }

    private fun font(size: Float): Font = Fonts.ui.deriveFont(size)

    companion object {
        /** Время с начала показа: 0:00:00. До первого слайда — нули. */
        fun elapsed(startedAt: Long?, now: Long): String {
            val s = if (startedAt == null) 0 else ((now - startedAt) / 1000).coerceAtLeast(0)
            return "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
        }

        fun duration(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
