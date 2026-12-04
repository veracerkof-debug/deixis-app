package app.deixis.core.light

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** Цветовая арифметика светильника: температура белого, HSV, RGB. Цвета — целые 0xFFRRGGBB (непрозрачные). */
object LightColors {
    /**
     * Белый заданной температуры [kelvin] (1000…40000 К, дальше предел) как 0xFFRRGGBB.
     * Приближение Таннера Хелланда: 1800 К — глубокий янтарь, 2700 К — лампа накаливания, 6500 К — почти белый.
     */
    fun kelvinToRgb(kelvin: Int): Int {
        val t = kelvin.coerceIn(1000, 40000) / 100.0
        val r = if (t <= 66) 255.0 else 329.698727446 * (t - 60).pow(-0.1332047592)
        val g = if (t <= 66) 99.4708025861 * ln(t) - 161.1195681661 else 288.1221695283 * (t - 60).pow(-0.0755148492)
        val b = when {
            t >= 66 -> 255.0
            t <= 19 -> 0.0
            else -> 138.5177312231 * ln(t - 10) - 305.0447927307
        }
        return pack(r.coerceIn(0.0, 255.0), g.coerceIn(0.0, 255.0), b.coerceIn(0.0, 255.0))
    }

    /** HSV (оттенок 0…360, насыщенность и яркость 0…1) → 0xFFRRGGBB. */
    fun hsvToRgb(h: Float, s: Float, v: Float): Int {
        val hh = ((h % 360f) + 360f) % 360f / 60f
        val ss = s.coerceIn(0f, 1f)
        val vv = v.coerceIn(0f, 1f)
        val c = vv * ss
        val x = c * (1f - abs(hh % 2f - 1f))
        val m = vv - c
        val (r, g, b) = when (hh.toInt()) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return pack((r + m) * 255.0, (g + m) * 255.0, (b + m) * 255.0)
    }

    /** 0xRRGGBB (старший байт не важен) → [оттенок 0…360, насыщенность 0…1, яркость 0…1]. */
    fun rgbToHsv(rgb: Int): FloatArray {
        val r = ((rgb shr 16) and 0xFF) / 255f
        val g = ((rgb shr 8) and 0xFF) / 255f
        val b = (rgb and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d == 0f -> 0f
            max == r -> 60f * (((g - b) / d) % 6f)
            max == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        return floatArrayOf(((h % 360f) + 360f) % 360f, if (max == 0f) 0f else d / max, max)
    }

    /** Цвет, умноженный на [k] (0…1): темнее без смены оттенка. */
    fun scale(argb: Int, k: Double): Int {
        val f = k.coerceIn(0.0, 1.0)
        return pack(((argb shr 16) and 0xFF) * f, ((argb shr 8) and 0xFF) * f, (argb and 0xFF) * f)
    }

    /** Смесь двух цветов: 0 — [a], 1 — [b]. */
    fun mix(a: Int, b: Int, t: Double): Int {
        val k = t.coerceIn(0.0, 1.0)
        fun ch(shift: Int) = ((a shr shift) and 0xFF) * (1 - k) + ((b shr shift) and 0xFF) * k
        return pack(ch(16), ch(8), ch(0))
    }

    private fun pack(r: Double, g: Double, b: Double): Int =
        (0xFF shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)
}
