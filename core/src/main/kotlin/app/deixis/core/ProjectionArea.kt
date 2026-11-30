package app.deixis.core

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Область показа: картинка зала помещается в четырёхугольник [corners] (углы в долях кадра 0…1: верхний левый, верхний
 * правый, нижний правый, нижний левый). Дверная арка, окно, участок стены — любой перекошенный прямоугольник.
 * [grid] — сетка настройки: пока оператор подгоняет углы, на экране видна сетка, чтобы совместить её с предметом.
 */
@Serializable
data class ProjectionArea(val corners: List<Float>, val grid: Boolean = false) {
    /** Углы годятся: восемь чисел в разумных пределах и выпуклый четырёхугольник без самопересечения. */
    fun valid(): Boolean {
        if (corners.size != 8 || corners.any { it.isNaN() || it < -0.5f || it > 1.5f }) return false
        val p = (0 until 4).map { corners[it * 2] to corners[it * 2 + 1] }
        var sign = 0
        for (i in 0 until 4) {
            val a = p[i]; val b = p[(i + 1) % 4]; val c = p[(i + 2) % 4]
            val cross = (b.first - a.first) * (c.second - b.second) - (b.second - a.second) * (c.first - b.first)
            if (abs(cross) < MIN_CROSS) return false
            val s = if (cross > 0) 1 else -1
            if (sign == 0) sign = s else if (s != sign) return false
        }
        return true
    }

    /** Угол [i] (0…3) в долях кадра. */
    fun x(i: Int) = corners[i * 2]
    fun y(i: Int) = corners[i * 2 + 1]

    companion object {
        /** Весь кадр: область по умолчанию. */
        val FULL = ProjectionArea(listOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f))
        private const val MIN_CROSS = 1e-4f
    }
}

/**
 * Перенос кадра в четырёхугольник (проективное преобразование): для каждой точки области берётся соответствующая точка исходного
 * кадра, с мягким сглаживанием. Чистый код, без графики платформы: одинаков на компьютере и Android, проверяется тестами.
 */
object QuadWarp {
    /** Матрица 3×3 (по строкам), переводящая точку области [a] в долю кадра (u, v) 0…1; null — область вырождена. */
    fun inverse(a: ProjectionArea, w: Int, h: Int): DoubleArray? {
        // Прямое преобразование квадрата (0,0)-(1,1) в углы области, затем обращаем.
        val x0 = a.x(0) * w.toDouble(); val y0 = a.y(0) * h.toDouble()
        val x1 = a.x(1) * w.toDouble(); val y1 = a.y(1) * h.toDouble()
        val x2 = a.x(2) * w.toDouble(); val y2 = a.y(2) * h.toDouble()
        val x3 = a.x(3) * w.toDouble(); val y3 = a.y(3) * h.toDouble()
        val dx1 = x1 - x2; val dx2 = x3 - x2; val dx3 = x0 - x1 + x2 - x3
        val dy1 = y1 - y2; val dy2 = y3 - y2; val dy3 = y0 - y1 + y2 - y3
        val det = dx1 * dy2 - dx2 * dy1
        if (abs(det) < 1e-9) return null
        val g = (dx3 * dy2 - dx2 * dy3) / det
        val hh = (dx1 * dy3 - dx3 * dy1) / det
        val m = doubleArrayOf(x1 - x0 + g * x1, x3 - x0 + hh * x3, x0, y1 - y0 + g * y1, y3 - y0 + hh * y3, y0, g, hh, 1.0)
        return invert(m)
    }

    private fun invert(m: DoubleArray): DoubleArray? {
        val (a, b, c, d, e, f, g, h, i) = m.toList()
        val A = e * i - f * h; val B = -(d * i - f * g); val C = d * h - e * g
        val det = a * A + b * B + c * C
        if (abs(det) < 1e-12) return null
        val k = 1.0 / det
        return doubleArrayOf(A * k, -(b * i - c * h) * k, (b * f - c * e) * k, B * k, (a * i - c * g) * k, -(a * f - c * d) * k, C * k, -(a * h - b * g) * k, (a * e - b * d) * k)
    }

    private operator fun <T> List<T>.component6() = this[5]
    private operator fun <T> List<T>.component7() = this[6]
    private operator fun <T> List<T>.component8() = this[7]
    private operator fun <T> List<T>.component9() = this[8]

    /**
     * Нарисовать [src] ([sw]×[sh]) в четырёхугольник области внутри [dst] ([dw]×[dh]); вне области — чёрное.
     * Пиксели `0xAARRGGBB`. Возвращает false, если область вырождена (тогда [dst] не тронут).
     */
    fun warp(src: IntArray, sw: Int, sh: Int, dst: IntArray, dw: Int, dh: Int, area: ProjectionArea): Boolean {
        val inv = inverse(area, dw, dh) ?: return false
        java.util.Arrays.fill(dst, 0, dw * dh, 0xFF000000.toInt())
        val minX = (0 until 4).minOf { area.x(it) * dw }.toInt().coerceIn(0, dw - 1)
        val maxX = (0 until 4).maxOf { area.x(it) * dw }.toInt().coerceIn(0, dw - 1)
        val minY = (0 until 4).minOf { area.y(it) * dh }.toInt().coerceIn(0, dh - 1)
        val maxY = (0 until 4).maxOf { area.y(it) * dh }.toInt().coerceIn(0, dh - 1)
        for (y in minY..maxY) {
            for (x in minX..maxX) {
                val px = x + 0.5; val py = y + 0.5
                val wz = inv[6] * px + inv[7] * py + inv[8]
                if (wz == 0.0) continue
                val u = (inv[0] * px + inv[1] * py + inv[2]) / wz
                val v = (inv[3] * px + inv[4] * py + inv[5]) / wz
                if (u < 0 || u > 1 || v < 0 || v > 1) continue
                dst[y * dw + x] = sample(src, sw, sh, u * sw - 0.5, v * sh - 0.5)
            }
        }
        return true
    }

    private fun sample(src: IntArray, w: Int, h: Int, fx: Double, fy: Double): Int {
        val x0 = Math.floor(fx).toInt(); val y0 = Math.floor(fy).toInt()
        val tx = fx - x0; val ty = fy - y0
        fun px(x: Int, y: Int) = src[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
        val a = px(x0, y0); val b = px(x0 + 1, y0); val c = px(x0, y0 + 1); val d = px(x0 + 1, y0 + 1)
        fun ch(shift: Int): Int {
            val top = ((a ushr shift) and 255) * (1 - tx) + ((b ushr shift) and 255) * tx
            val bot = ((c ushr shift) and 255) * (1 - tx) + ((d ushr shift) and 255) * tx
            return (top * (1 - ty) + bot * ty).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
