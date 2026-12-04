package app.deixis.core.light

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LightEngineTest {
    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun luma(c: Int) = 0.2126 * r(c) + 0.7152 * g(c) + 0.0722 * b(c)
    private fun on(mode: LightMode, brightness: Float = 1f) = LightState(on = true, mode = mode, brightness = brightness)

    @Test
    fun offIsBlackForEveryMode() {
        for (m in LightMode.entries) assertEquals(LightEngine.BLACK, LightEngine.color(LightState(on = false, mode = m), 12_345))
    }

    @Test
    fun kelvinScaleGoesFromAmberToWhite() {
        val warm = LightColors.kelvinToRgb(1800)
        val lamp = LightColors.kelvinToRgb(2700)
        val cold = LightColors.kelvinToRgb(6500)
        assertEquals(255, r(warm)); assertEquals(0, b(warm), "у 1800 К синего нет")
        assertTrue(b(lamp) in 60..110 && g(lamp) in 160..190, "лампа накаливания: ${Integer.toHexString(lamp)}")
        assertTrue(r(cold) >= 250 && g(cold) >= 245 && b(cold) >= 245, "6500 К почти белый: ${Integer.toHexString(cold)}")
        // Чем теплее, тем меньше синего и зелёного.
        val steps = LightState.KELVIN_STEPS.map { LightColors.kelvinToRgb(it) }
        assertTrue(steps.zipWithNext().all { (a, c) -> b(a) <= b(c) && g(a) <= g(c) })
    }

    @Test
    fun whiteModeUsesKelvinAndBrightnessScalesIt() {
        val full = LightEngine.color(LightState(on = true, mode = LightMode.WHITE, kelvin = 4000, brightness = 1f), 0)
        assertEquals(LightColors.kelvinToRgb(4000), full)
        val half = LightEngine.color(LightState(on = true, mode = LightMode.WHITE, kelvin = 4000, brightness = 0.5f), 0)
        assertTrue(abs(r(half) - r(full) / 2) <= 1 && abs(g(half) - g(full) / 2) <= 1)
        assertEquals(LightEngine.BLACK, LightEngine.color(LightState(on = true, mode = LightMode.WHITE, brightness = 0f), 0))
    }

    @Test
    fun solidColorFollowsHsvAndRgbRoundTrips() {
        assertEquals(0xFFFF0000.toInt(), LightEngine.color(LightState(on = true, mode = LightMode.COLOR, hue = 0f, sat = 1f, brightness = 1f), 0))
        assertEquals(0xFF00FF00.toInt(), LightEngine.color(LightState(on = true, mode = LightMode.COLOR, hue = 120f, sat = 1f, brightness = 1f), 0))
        assertEquals(0xFF0000FF.toInt(), LightEngine.color(LightState(on = true, mode = LightMode.COLOR, hue = 240f, sat = 1f, brightness = 1f), 0))
        assertEquals(0xFFFFFFFF.toInt(), LightEngine.color(LightState(on = true, mode = LightMode.COLOR, sat = 0f, brightness = 1f), 0))
        for (rgb in listOf(0x336699, 0xFF8800, 0x10EEAA, 0x808080)) {
            val s = LightState().withRgb(rgb)
            assertEquals(LightMode.COLOR, s.mode)
            assertEquals(0xFF000000.toInt() or rgb, LightColors.hsvToRgb(s.hue, s.sat, LightColors.rgbToHsv(rgb)[2]), "круг RGB→HSV→RGB для ${Integer.toHexString(rgb)}")
        }
    }

    @Test
    fun staticModesDoNotMoveAndLiveModesDo() {
        for (m in LightMode.entries) {
            val s = on(m)
            val a = LightEngine.color(s, 0)
            val later = (1..40).map { LightEngine.color(s, it * 1_700L) }
            if (m.animated) assertTrue(later.any { it != a }, "$m должен меняться") else assertTrue(later.all { it == a }, "$m должен стоять")
        }
    }

    @Test
    fun framesAreDeterministic() {
        for (m in LightMode.entries) for (t in listOf(0L, 777L, 91_234L)) assertEquals(LightEngine.color(on(m), t), LightEngine.color(on(m), t))
    }

    @Test
    fun candleFlickersWithinGentleBoundsAndStaysWarm() {
        val s = on(LightMode.CANDLE)
        val lumas = (0..6_000).map { luma(LightEngine.color(s, it * 20L)) }
        val max = lumas.max(); val min = lumas.min()
        assertTrue(min / max > 0.6, "свеча не гаснет и не вспыхивает: $min…$max")
        assertTrue(max - min > 8, "а мерцает")
        for (t in 0 until 120_000 step 500) {
            val c = LightEngine.color(s, t.toLong())
            assertTrue(r(c) > g(c) && g(c) > b(c), "тёплые тона: ${Integer.toHexString(c)}")
        }
        // Без стробирования: за 50 мс яркость не прыгает больше чем на 8 %.
        val jump = (0 until 6_000).maxOf { abs(luma(LightEngine.color(s, it * 50L + 50)) - luma(LightEngine.color(s, it * 50L))) / max }
        assertTrue(jump < 0.08, "скачок свечи $jump")
    }

    @Test
    fun breathPeriodAndRange() {
        val s = on(LightMode.BREATH).copy(hue = 0f, sat = 1f)
        val lo = r(LightEngine.color(s, 0)); val hi = r(LightEngine.color(s, (LightEngine.BREATH_SEC * 500).toLong()))
        assertTrue(lo in 25..36, "вдох внизу около 12 %: $lo")
        assertEquals(255, hi, "на пике — полная яркость")
        assertEquals(lo, r(LightEngine.color(s, (LightEngine.BREATH_SEC * 1000).toLong())), "период замкнут")
    }

    @Test
    fun sunsetGoesFromBrightDayToDuskAndBack() {
        val s = on(LightMode.SUNSET)
        val day = LightEngine.color(s, 0)
        val dusk = LightEngine.color(s, (LightEngine.SUNSET_SEC * 1000).toLong())
        assertTrue(luma(day) > 200 && luma(dusk) < 50, "день ${luma(day)} сумерки ${luma(dusk)}")
        assertEquals(day, LightEngine.color(s, (LightEngine.SUNSET_SEC * 2000).toLong()), "круг замкнут")
        assertTrue(r(LightEngine.color(s, (LightEngine.SUNSET_SEC * 400).toLong())) > b(LightEngine.color(s, (LightEngine.SUNSET_SEC * 400).toLong())), "в середине — тёплые тона")
    }

    @Test
    fun rainbowCoversTheWheel() {
        val s = on(LightMode.RAINBOW)
        val hues = (0 until 24).map { LightColors.rgbToHsv(LightEngine.color(s, it * 1_000L))[0] }
        assertTrue(hues.any { it < 20 } && hues.any { it in 100f..140f } && hues.any { it in 220f..260f }, "красный, зелёный и синий есть: $hues")
    }

    @Test
    fun auroraStaysInGreenBlueVioletAndNeverGoesDark() {
        val s = on(LightMode.AURORA)
        for (t in 0 until 300_000 step 700) {
            val c = LightEngine.color(s, t.toLong())
            val hsv = LightColors.rgbToHsv(c)
            assertTrue(hsv[0] in 80f..270f, "оттенок ${hsv[0]}")
            assertTrue(hsv[2] >= 0.5f, "яркость ${hsv[2]}")
        }
    }

    @Test
    fun softChangeIsPastel() {
        val s = on(LightMode.SOFT)
        for (t in 0 until 300_000 step 900) assertTrue(LightColors.rgbToHsv(LightEngine.color(s, t.toLong()))[1] < 0.6f)
    }

    @Test
    fun nightLightIsDimAndHasNoBlue() {
        val s = on(LightMode.NIGHT).copy(kelvin = 6500, brightness = 1f)
        for (t in 0 until 60_000 step 500) {
            val c = LightEngine.color(s, t.toLong())
            assertTrue(r(c) <= 0.3 * 255 + 1, "не ярче 30 %: ${r(c)}")
            assertTrue(b(c) <= r(c) / 2, "синего мало: ${Integer.toHexString(c)}")
        }
    }

    @Test
    fun normalizationClampsAndSurvivesGarbage() {
        val n = LightState(hue = 725f, sat = 7f, kelvin = 20_000, brightness = -3f, speed = Float.NaN).normalized()
        assertEquals(5f, n.hue); assertEquals(1f, n.sat); assertEquals(6500, n.kelvin); assertEquals(0f, n.brightness); assertEquals(0.5f, n.speed)
        assertEquals(1800, LightState(kelvin = 100).normalized().kelvin)
        // Мусор не роняет кадр.
        LightEngine.color(LightState(on = true, hue = Float.NaN, sat = Float.POSITIVE_INFINITY, brightness = Float.NaN), -5)
    }

    @Test
    fun speedFactorAndClockKeepColourContinuous() {
        assertEquals(1.0, LightEngine.speedFactor(0.5f), 1e-9)
        assertTrue(LightEngine.speedFactor(1f) > 2.5 && LightEngine.speedFactor(0f) < 0.4)
        val clock = LightClock()
        val s = on(LightMode.RAINBOW)
        var now = 1_000_000L
        clock.time(s, now)
        repeat(100) { now += 100; clock.time(s, now) }
        val before = clock.time(s, now)
        // Скорость выросла втрое: время идёт быстрее, но не прыгает назад и не рвётся.
        val fast = s.copy(speed = 1f)
        val after = clock.time(fast, now)
        assertEquals(before, after, "смена скорости сама время не двигает")
        val next = clock.time(fast, now + 100)
        assertTrue(next - after in 250L..300L, "100 мс при скорости 1 — около 283 мс анимации: ${next - after}")
        // Долгая остановка часов (сон) не перематывает рисунок.
        assertTrue(clock.time(fast, now + 3_600_000) - next < 3_000)
    }

    @Test
    fun paletteSamplesTheModeAlongItsSpan() {
        assertEquals(4, LightEngine.palette(LightMode.RAINBOW).size)
        assertEquals(1, LightEngine.palette(LightMode.SUNSET, n = 1).size)
        val sun = LightEngine.palette(LightMode.SUNSET, n = 5)
        assertTrue(luma(sun.first()) > luma(sun.last()), "закат темнеет вдоль полосы")
        assertTrue(LightEngine.palette(LightMode.WHITE).distinct().size == 1, "белый — один цвет")
        assertTrue(LightEngine.palette(LightMode.RAINBOW, n = 6).distinct().size >= 5, "радуга разноцветная")
        assertTrue(LightEngine.palette(LightMode.BREATH, n = 3).let { luma(it[0]) < luma(it[2]) })
    }

    @Test
    fun previewsAreDistinctAndVisible() {
        val colors = LightMode.entries.associateWith { LightEngine.preview(it) }
        assertTrue(colors.values.all { luma(it) > 20 }, "образцы не чёрные: $colors")
        assertNotEquals(colors[LightMode.CANDLE], colors[LightMode.SUNSET])
        assertNotEquals(colors[LightMode.AURORA], colors[LightMode.RAINBOW])
    }
}
