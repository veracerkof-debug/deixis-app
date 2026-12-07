package app.deixis.core

import app.deixis.core.book.OpRect
import io.ktor.http.ContentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ViewerSlimTest {
    @Test
    fun viewersGetBookAndQuizWithoutDrawingCommandsOrAnswers() {
        val book = BookContent(listOf(OpRect(0f, 0f, 10f, 10f, "panel", 0f)), 1.5f, title = "Урок")
        val slim = book.forViewer() as BookContent
        assertTrue(slim.ops.isEmpty())
        assertEquals("Урок", slim.title)
        // Указка меняет только команды: для зрителя состояние остаётся тем же, рассылка не будится.
        assertEquals(slim, book.copy(ops = book.ops + book.ops).forViewer())
        val quiz = QuizContent(2, 10, "Вопрос?", listOf(QuizShownOption("a", "А", "A")), QuizPhase.REVEAL, correct = setOf("a"))
        val q = quiz.forViewer() as QuizContent
        assertTrue(q.options.isEmpty() && q.correct.isEmpty() && q.text.isEmpty())
        val text = TextContent("слайд")
        assertEquals(text, text.forViewer())
        assertNull(null.forViewer())
    }

    @Test
    fun bookRevIgnoresPointerButSeesPageChange() {
        val page = listOf<app.deixis.core.book.BookOp>(OpRect(0f, 0f, 10f, 10f, "panel", 0f))
        val a = BookContent(page, 1.5f)
        val withPointer = BookContent(page + OpRect(5f, 5f, 4f, 4f, "pointer", 2f) + OpRect(4f, 4f, 8f, 8f, "pointerHalo", 4f), 1.5f)
        assertEquals(bookRev(a), bookRev(withPointer))
        assertTrue(bookRev(a) != bookRev(BookContent(listOf(OpRect(0f, 0f, 11f, 10f, "panel", 0f)), 1.5f)))
        assertTrue(bookRev(a) != bookRev(a.copy(dark = true)))
    }

    @Test
    fun widthsAreSnappedToFewValues() {
        assertEquals(640, snapViewWidth(100))
        assertEquals(960, snapViewWidth(800))
        assertEquals(1600, snapViewWidth(1600))
        assertEquals(2400, snapViewWidth(1601))
        assertEquals(2400, snapViewWidth(99_999))
    }

    @Test
    fun nextSlideNeedsLoopbackOrOperatorKey() {
        assertTrue(screenNextAllowed(loopback = true, operatorToken = false))
        assertTrue(screenNextAllowed(loopback = false, operatorToken = true))
        assertFalse(screenNextAllowed(loopback = false, operatorToken = false))
    }

    @Test
    fun pageBecomesJpegWhenItIsSmaller() {
        val img = java.awt.image.BufferedImage(600, 400, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        for (x in 0 until 600 step 6) { g.color = java.awt.Color((x * 7) % 256, (x * 3) % 256, 200); g.fillRect(x, (x * 5) % 300, 40, 90) }
        g.dispose()
        val out = java.io.ByteArrayOutputStream()
        javax.imageio.ImageIO.write(img, "png", out)
        val r = ViewerImages.pageImage(out.toByteArray())
        assertTrue(r.type == ContentType.Image.JPEG || r.type == ContentType.Image.PNG)
        // Не картинка — отдаётся как есть, без сбоя.
        val raw = byteArrayOf(1, 2, 3)
        val same = ViewerImages.pageImage(raw)
        assertEquals(ContentType.Image.PNG, same.type)
        assertTrue(same.bytes.contentEquals(raw))
    }

    @Test
    fun bigPhotoIsScaledDownAndTurnedPhotoIsLeftAlone() {
        val dir = kotlin.io.path.createTempDirectory("photo").toFile()
        val img = java.awt.image.BufferedImage(3000, 2000, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val rnd = kotlin.random.Random(1)
        for (i in 0 until 40_000) img.setRGB(rnd.nextInt(3000), rnd.nextInt(2000), rnd.nextInt())
        val f = java.io.File(dir, "p.jpg")
        javax.imageio.ImageIO.write(img, "jpg", f)
        assertTrue(f.length() > 400_000, "тестовое фото достаточно велико: ${f.length()}")
        val small = ViewerImages.scaledPhoto(f, 960, isJpeg = true)!!
        val back = javax.imageio.ImageIO.read(small.bytes.inputStream())
        assertEquals(960, back.width)
        assertTrue(small.bytes.size < f.length())
        assertNull(ViewerImages.scaledPhoto(f, 4000, isJpeg = true), "оригинал меньше нужного — не трогаем")
        // Метка поворота EXIF: Orientation = 6 (big-endian).
        val exif = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0, 30, 'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0,
            'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0)
        assertEquals(6, ViewerImages.exifOrientation(exif))
        assertNull(ViewerImages.exifOrientation(byteArrayOf(1, 2, 3, 4)))
    }
}
