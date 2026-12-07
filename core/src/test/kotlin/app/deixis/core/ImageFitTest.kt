package app.deixis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ImageFitTest {
    @Test fun turnsFollowExif() {
        assertTrue(ImageFit.turn(null).identity)
        assertTrue(ImageFit.turn(1).identity)
        assertEquals(ImageFit.Turn(90, false), ImageFit.turn(6))
        assertEquals(ImageFit.Turn(270, false), ImageFit.turn(8))
        assertEquals(ImageFit.Turn(180, false), ImageFit.turn(3))
        assertTrue(ImageFit.turn(5).swaps)
        assertTrue(ImageFit.turn(7).mirror)
        assertTrue(ImageFit.turn(99).identity)
    }

    @Test fun orientedSizeSwapsOnQuarterTurn() {
        assertEquals(3000 to 4000, ImageFit.orientedSize(4000, 3000, ImageFit.turn(6)))
        assertEquals(4000 to 3000, ImageFit.orientedSize(4000, 3000, ImageFit.turn(3)))
    }

    @Test fun sampleBySmallerRatio() {
        // Панорама: раньше мала высота мешала уменьшить; теперь решает ширина.
        assertEquals(4, ImageFit.sampleSize(10000, 500, 1920, 1080))
        // Фото 48 Мп на Full HD: вписанный размер 1440x1080; в 4 раза даёт 2000x1500, не меньше.
        assertEquals(4, ImageFit.sampleSize(8000, 6000, 1920, 1080))
        // Меньше окна — как есть.
        assertEquals(1, ImageFit.sampleSize(800, 600, 1920, 1080))
        assertEquals(1, ImageFit.sampleSize(0, 0, 1920, 1080))
    }

    @Test fun sampledImageStillCoversFit() {
        for ((w, h) in listOf(10000 to 500, 8000 to 6000, 500 to 10000, 4000 to 3000, 3841 to 2161)) {
            val s = ImageFit.sampleSize(w, h, 1920, 1080)
            val fit = minOf(1920.0 / w, 1080.0 / h)
            assertTrue(w.toDouble() / s >= w * fit - 1e-6 && h.toDouble() / s >= h * fit - 1e-6, "$w x $h s=$s")
        }
    }
}
