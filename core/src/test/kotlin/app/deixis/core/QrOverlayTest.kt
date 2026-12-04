package app.deixis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QrOverlayTest {
    private fun q(kind: QrKind, pos: QrPosition = QrPosition.BOTTOM_RIGHT, size: QrSize = QrSize.M, cap: String? = null) =
        QrOverlay(kind, "http://192.168.1.20:8080/${kind.name}", cap, size, pos)

    @Test
    fun targetsBuildFromOneList() {
        val base = QrTargets.baseOf("http://192.168.1.20:8080/view?k=abc")
        assertEquals("http://192.168.1.20:8080", base)
        assertEquals("http://192.168.1.20:8080/class", QrTargets.classUrl(base!!, null))
        assertEquals("http://192.168.1.20:8080/class?code=123456", QrTargets.classUrl(base, " 123456 "))
        assertEquals("http://192.168.1.20:8080/class", QrTargets.classUrl(base, "12ab"), "мусор вместо кода не попадает в адрес")
        assertEquals("http://192.168.1.20:8080/class/book", QrTargets.bookUrl(base))
        val watch = "http://192.168.1.20:8080/view?k=abc"
        assertEquals(watch, QrTargets.text(QrKind.WATCH, base, watch, null, null))
        assertNull(QrTargets.text(QrKind.CLASS, null, null, null, null), "без адреса экрана строить нечего")
        assertEquals("привет", QrTargets.text(QrKind.CUSTOM, null, null, null, " привет "))
        assertNull(QrTargets.text(QrKind.CUSTOM, null, null, null, "  "))
        assertNull(QrTargets.text(QrKind.CUSTOM, null, null, null, "x".repeat(QR_TEXT_MAX + 1)))
        assertNull(QrTargets.baseOf(null))
    }

    @Test
    fun layerHoldsAtMostThreeOnePerKind() {
        var o = Overlays()
        o = o.withQr(q(QrKind.CLASS))!!
        o = o.withQr(q(QrKind.WATCH))!!
        o = o.withQr(q(QrKind.BOOK))!!
        assertNull(o.withQr(q(QrKind.CUSTOM)), "четвёртый QR не помещается")
        assertEquals(3, o.withQr(q(QrKind.CLASS, size = QrSize.L))!!.qrs.size, "тот же вид заменяется")
        assertEquals(2, o.withoutQr(QrKind.WATCH).qrs.size)
        assertFalse(o.isEmpty)
        assertTrue(Overlays().isEmpty)
        // Приёмник не верит чужому слою: лишнее, пустое и повторы отсекаются.
        val dirty = Overlays(qrs = listOf(q(QrKind.CLASS), q(QrKind.CLASS), q(QrKind.WATCH), q(QrKind.BOOK), q(QrKind.CUSTOM), QrOverlay(QrKind.CUSTOM, " ")))
        assertEquals(3, dirty.sanitized().qrs.size)
    }

    @Test
    fun sanitizerKeepsAdminCodeOutOfTheHall() {
        val p = Pairing(MemoryTokenStore())
        val issued = p.issueAdminCode()
        val link = "http://192.168.1.20:8080/remote?pin=${issued.code}&id=x"
        val o = Overlays(qrs = listOf(q(QrKind.CUSTOM).copy(text = link), q(QrKind.WATCH)))
        val clean = o.sanitized { p.leaksAdminCode(it) }
        assertEquals(listOf(QrKind.WATCH), clean.qrs.map { it.kind })
    }

    @Test
    fun receiverDropsAdminCodeFromOverlay() {
        val core = ReceiverCore(ReceiverInfo("tv", "ТВ", "test", "0"), FileStore(kotlin.io.path.createTempDirectory("qr").toFile()), Pairing(MemoryTokenStore()))
        val code = core.pairing.issueAdminCode().code
        core.apply(SetOverlays(Overlays(qrs = listOf(q(QrKind.CUSTOM).copy(text = "http://x/remote?pin=$code"), q(QrKind.WATCH)))))
        assertEquals(listOf(QrKind.WATCH), core.state.value.overlays.qrs.map { it.kind })
    }

    @Test
    fun noKindCanCarryTheTeacherSecret() {
        assertEquals(setOf("CLASS", "WATCH", "BOOK", "CUSTOM"), QrKind.entries.map { it.name }.toSet())
    }

    @Test
    fun serializesAndOldLayersStillRead() {
        val o = Overlays(qrs = listOf(q(QrKind.CLASS, QrPosition.CENTER, QrSize.FULL, "Войти")))
        assertEquals(o, DeixisJson.decodeFromString(Overlays.serializer(), DeixisJson.encodeToString(Overlays.serializer(), o)))
        assertTrue(DeixisJson.decodeFromString(Overlays.serializer(), "{}").qrs.isEmpty(), "слой прежних версий читается")
    }

    @Test
    fun cornersStayInsideAndRowsSitSideBySide() {
        val w = 1920f; val h = 1080f
        val items = listOf(q(QrKind.CLASS), q(QrKind.WATCH), q(QrKind.BOOK))
        val cards = qrCards(w, h, items)
        assertEquals(3, cards.size)
        val m = overlayMargin(w, h)
        for (c in cards) {
            assertTrue(c.card.left >= m - 0.01f && c.card.right <= w - m + 0.01f && c.card.top >= m - 0.01f && c.card.bottom <= h - m + 0.01f, "$c")
        }
        val sorted = cards.sortedBy { it.card.left }
        for (i in 1 until sorted.size) assertTrue(sorted[i].card.left >= sorted[i - 1].card.right, "ряд без наложений")
        assertEquals(w - m, sorted.last().card.right, 0.01f, "правый нижний ряд упирается в правое поле")
    }

    @Test
    fun wideRowShrinksToFitPortraitScreen() {
        val items = listOf(q(QrKind.CLASS, size = QrSize.L), q(QrKind.WATCH, size = QrSize.L), q(QrKind.BOOK, size = QrSize.L))
        val m = overlayMargin(600f, 1000f)
        for (c in qrCards(600f, 1000f, items)) assertTrue(c.card.left >= m - 0.01f && c.card.right <= 600f - m + 0.01f)
    }

    @Test
    fun fullScreenIsCenteredAndCaptionFitsBelow() {
        val c = qrCards(1920f, 1080f, listOf(q(QrKind.CLASS, QrPosition.CENTER, QrSize.FULL, "Войти в класс"))).single()
        assertEquals((1920f - c.card.width) / 2, c.card.left, 0.01f)
        assertEquals((1080f - c.card.height) / 2, c.card.top, 0.01f)
        assertTrue(c.card.height <= 1080f)
        val cap = assertNotNull(c.caption)
        assertEquals(c.qr.bottom, cap.top, 0.01f)
        assertEquals(c.card.bottom, cap.bottom, 0.01f)
    }

    @Test
    fun tickerLiftsBottomCodes() {
        val a = qrCards(1920f, 1080f, listOf(q(QrKind.CLASS))).single()
        val b = qrCards(1920f, 1080f, listOf(q(QrKind.CLASS)), lift = 80f).single()
        assertEquals(a.card.top - 80f, b.card.top, 0.01f)
        val top = qrCards(1920f, 1080f, listOf(q(QrKind.CLASS, QrPosition.TOP_LEFT)), lift = 80f).single()
        assertEquals(overlayMargin(1920f, 1080f), top.card.top, 0.01f)
    }

    @Test
    fun quietZoneIsFourModules() {
        val m = qrMatrix("http://192.168.1.20:8080/class")
        val side = 800f
        assertEquals(4f * qrCell(side, m.size), qrInset(side, m.size), 0.001f)
        assertEquals(side, qrInset(side, m.size) * 2 + qrCell(side, m.size) * m.size, 0.01f)
    }

    @Test
    fun motionShowsAndHidesTheLayer() {
        val m = OverlayMotion(durationMs = 100)
        m.update(Overlays(qrs = listOf(q(QrKind.CLASS))), 0)
        assertTrue(m.frame(0).qr != null && m.frame(0).moving)
        assertEquals(1f, m.frame(1000).qr!!.presence, 0.001f)
        m.update(Overlays(), 1000)
        assertNull(m.frame(1200).qr)
    }
}
