package app.deixis.desktop

import app.deixis.core.BookContent
import app.deixis.core.book.OpRect
import app.deixis.core.book.OpRun
import app.deixis.core.book.OpText
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Страница книги картинкой для зрителей в браузере. */
class BookPngTest {
    private val ops = listOf(
        OpRect(0f, 0f, 1500f, 120f, "head", 0f),
        OpText(40f, 80f, 48f, listOf(OpRun("Нейрон", bold = true), OpRun(" → вход", role = "accent")), maxW = 800f),
    )

    @Test
    fun pageIsDrawnWithItsProportions() {
        val png = renderBookPng(BookContent(ops, 1.5f), 900)
        val img = ImageIO.read(png.inputStream())
        assertEquals(900, img.width)
        assertEquals(600, img.height)
        val colors = HashSet<Int>()
        for (x in 0 until img.width step 5) for (y in 0 until img.height step 5) colors.add(img.getRGB(x, y))
        assertTrue(colors.size > 3, "страница не пустая")
    }

    @Test
    fun tallPageIsLimitedAndPointerIsLeftOut() {
        val withPointer = ops + OpRect(700f, 500f, 40f, 40f, "pointer", 20f)
        val a = ImageIO.read(renderBookPng(BookContent(withPointer, 0.3f), 2400).inputStream())
        assertTrue(a.height <= 4096)
        val plain = ImageIO.read(renderBookPng(BookContent(ops, 0.3f), 2400).inputStream())
        assertEquals(plain.getRGB(a.width / 2, a.height / 2), a.getRGB(a.width / 2, a.height / 2))
    }
}
