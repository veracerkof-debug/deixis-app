package app.deixis.desktop

import app.deixis.core.book.BookKinds
import app.deixis.core.book.BookPaginator
import app.deixis.core.book.BookProfile
import app.deixis.core.book.BookValidator
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

class BookDrawTest {
    private val book = BookValidator.validate(File("../docs/book/sample-nn.deixis-book.json").readText()).book!!

    private fun render(ops: List<app.deixis.core.book.BookOp>, ratio: Float, w: Int, h: Int, dark: Boolean): BufferedImage {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        g.color = java.awt.Color.BLACK; g.fillRect(0, 0, w, h)
        BookDraw.draw(g, w, h, ops, ratio, dark)
        g.dispose()
        return img
    }

    @Test
    fun theLessonDrawsOnWideAndNarrowScreens() {
        val dump = System.getenv("DEIXIS_BOOK_DUMP")?.let { File(it).apply { mkdirs() } }
        for ((name, ratio, w, h, dark) in listOf(Quad("wide", 16f / 9f, 1280, 720, false), Quad("tall", 9f / 16f, 540, 960, true))) {
            val pages = BookPaginator.lesson(book, book.chapters[0], book.chapters[0].lessons[0], setOf(BookKinds.FULL), BookProfile(ratio, dark = dark))
            pages.forEachIndexed { i, p ->
                val img = render(p.ops, ratio, w, h, dark)
                var colors = HashSet<Int>(); for (x in 0 until w step 7) for (y in 0 until h step 7) colors.add(img.getRGB(x, y))
                assertTrue(colors.size > 3, "$name: страница ${i + 1} пустая")
                dump?.let { ImageIO.write(img, "png", File(it, "$name-${"%02d".format(i + 1)}.png")) }
            }
            val ex = BookPaginator.exercises(book, book.chapters[0], book.chapters[0].lessons[0].id, BookProfile(ratio, dark = dark))
            ex.take(2).forEachIndexed { i, p -> dump?.let { ImageIO.write(render(p.ops, ratio, w, h, dark), "png", File(it, "$name-ex${i + 1}.png")); ImageIO.write(render(p.answerOps.ifEmpty { p.ops }, ratio, w, h, dark), "png", File(it, "$name-ex${i + 1}-ans.png")) } }
        }
    }

    private data class Quad(val a: String, val b: Float, val c: Int, val d: Int, val e: Boolean)
}
