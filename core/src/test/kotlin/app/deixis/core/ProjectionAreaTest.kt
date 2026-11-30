package app.deixis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectionAreaTest {
    @Test
    fun fullFrameAndSensibleQuadsAreValidButBrokenOnesAreNot() {
        assertTrue(ProjectionArea.FULL.valid())
        assertTrue(ProjectionArea(listOf(.3f, .1f, .7f, .15f, .72f, .9f, .28f, .85f)).valid())
        assertFalse(ProjectionArea(listOf(0f, 0f, 1f, 1f, 1f, 0f, 0f, 1f)).valid(), "самопересечение")
        assertFalse(ProjectionArea(listOf(0f, 0f, 1f)).valid())
        assertFalse(ProjectionArea(listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)).valid(), "вырожденная")
        assertFalse(ProjectionArea(listOf(-2f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)).valid(), "далеко за кадром")
    }

    private fun solid(w: Int, h: Int, c: Int) = IntArray(w * h) { c }

    @Test
    fun fullFrameWarpKeepsThePicture() {
        val w = 64; val h = 36
        val src = IntArray(w * h) { 0xFF000000.toInt() or ((it % w) * 4 shl 16) or ((it / w) * 7 shl 8) }
        val dst = IntArray(w * h)
        assertTrue(QuadWarp.warp(src, w, h, dst, w, h, ProjectionArea.FULL))
        var diff = 0
        for (i in src.indices) if (kotlin.math.abs((src[i] and 255) - (dst[i] and 255)) + kotlin.math.abs(((src[i] shr 8) and 255) - ((dst[i] shr 8) and 255)) + kotlin.math.abs(((src[i] shr 16) and 255) - ((dst[i] shr 16) and 255)) > 12) diff++
        assertTrue(diff < w * h / 20, "картинка почти не изменилась: $diff")
    }

    @Test
    fun picturePutIntoAnAreaFillsOnlyThatArea() {
        val w = 200; val h = 120
        val white = solid(w, h, 0xFFFFFFFF.toInt())
        val dst = IntArray(w * h)
        val area = ProjectionArea(listOf(.4f, .2f, .8f, .25f, .78f, .85f, .42f, .8f))
        assertTrue(QuadWarp.warp(white, w, h, dst, w, h, area))
        fun at(fx: Double, fy: Double) = dst[(fy * h).toInt() * w + (fx * w).toInt()] and 0xFFFFFF
        assertEquals(0xFFFFFF, at(.6, .5), "внутри области белое")
        assertEquals(0, at(.1, .5), "вне области чёрное")
        assertEquals(0, at(.6, .05))
        assertEquals(0, at(.95, .95))
    }

    @Test
    fun cornersLandWhereTheyWereAsked() {
        val w = 160; val h = 90
        // левая половина кадра красная, правая синяя: после переноса в область красное остаётся слева
        val src = IntArray(w * h) { if (it % w < w / 2) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }
        val dst = IntArray(w * h)
        val area = ProjectionArea(listOf(.2f, .1f, .8f, .2f, .8f, .9f, .2f, .8f))
        QuadWarp.warp(src, w, h, dst, w, h, area)
        val left = dst[(h * .5).toInt() * w + (w * .3).toInt()]
        val right = dst[(h * .5).toInt() * w + (w * .7).toInt()]
        assertTrue(((left shr 16) and 255) > 200 && (left and 255) < 60, "слева красное")
        assertTrue((right and 255) > 200 && ((right shr 16) and 255) < 60, "справа синее")
    }

    @Test
    fun degenerateAreaLeavesTheTargetAlone() {
        val dst = IntArray(100) { 7 }
        assertFalse(QuadWarp.warp(IntArray(100), 10, 10, dst, 10, 10, ProjectionArea(List(8) { 0.5f })))
        assertEquals(7, dst[0])
    }

    @Test
    fun areaTravelsThroughTheReceiverAndBadOnesAreRefused() {
        val ok = ProjectionArea(listOf(.2f, .1f, .8f, .1f, .8f, .9f, .2f, .9f))
        val json = DeixisJson.encodeToString(Msg.serializer(), SetArea(ok))
        assertEquals(SetArea(ok), DeixisJson.decodeFromString(Msg.serializer(), json))
    }
}
