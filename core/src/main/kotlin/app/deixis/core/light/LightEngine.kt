package app.deixis.core.light

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * Кадр светильника: цвет экрана по состоянию и времени. Чистая функция — одна и та же на компьютере и на Android.
 * [tMs] — время анимации в миллисекундах; чтобы смена скорости не дёргала цвет, его берут у [LightClock].
 */
object LightEngine {
    const val BLACK: Int = 0xFF000000.toInt()

    /** Цвет кадра как 0xFFRRGGBB; выключенный светильник — чёрный. */
    fun color(state: LightState, tMs: Long): Int {
        val s = state.normalized()
        if (!s.on) return BLACK
        val t = tMs / 1000.0
        val frame: Pair<Int, Double> = when (s.mode) {
            LightMode.COLOR -> s.swatch to 1.0
            LightMode.WHITE -> LightColors.kelvinToRgb(s.kelvin) to 1.0
            LightMode.CANDLE -> candle(t)
            LightMode.SUNSET -> sunset(t) to 1.0
            LightMode.BREATH -> s.swatch to breath(t)
            LightMode.AURORA -> aurora(t) to 1.0
            LightMode.RAINBOW -> LightColors.hsvToRgb((t / RAINBOW_SEC * 360.0).toFloat(), 1f, 1f) to 1.0
            LightMode.SOFT -> soft(t) to 1.0
            LightMode.NIGHT -> night(s.kelvin, t)
        }
        return LightColors.scale(frame.first, frame.second * s.brightness)
    }

    /** Образец режима для плитки: цвет в характерный момент, на полной яркости, с оттенком и температурой [like]. */
    fun preview(mode: LightMode, like: LightState = LightState()): Int =
        color(like.copy(on = true, mode = mode, brightness = 1f), PREVIEW_MS[mode] ?: 0L)

    /**
     * Полоса цветов режима для плитки: [n] образцов вдоль характерного отрезка (у заката — от дня к сумеркам, у радуги —
     * круг оттенков), на полной яркости. У неподвижных режимов все образцы одинаковые.
     */
    fun palette(mode: LightMode, like: LightState = LightState(), n: Int = 4): List<Int> {
        val span = PALETTE_MS[mode] ?: 0L
        val count = n.coerceAtLeast(1)
        return List(count) { i -> color(like.copy(on = true, mode = mode, brightness = 1f), if (count == 1) 0L else span * i / (count - 1)) }
    }

    /** Во сколько раз время идёт быстрее при скорости [speed] 0…1: 0,5 — как задумано, 0 — втрое медленнее, 1 — втрое быстрее. */
    fun speedFactor(speed: Float): Double {
        val s = if (speed.isNaN()) 0.5 else speed.coerceIn(0f, 1f).toDouble()
        return 2.0.pow((s - 0.5) * 3.0)
    }

    // ——— Режимы ———

    /** Свеча: янтарный свет 1900–2150 К, яркость мерцает от 72 до 100 %; шум плавный, без резких скачков. */
    private fun candle(t: Double): Pair<Int, Double> {
        val flick = 0.55 * noise(t * 3.1) + 0.30 * noise(t * 7.3 + 19.0) + 0.15 * noise(t * 1.1 + 7.0)
        val kelvin = 1900 + (250 * noise(t * 0.9 + 3.0)).toInt()
        return LightColors.kelvinToRgb(kelvin) to (0.72 + 0.28 * flick)
    }

    private val SUNSET_KEYS = intArrayOf(0xFFFFEDCC.toInt(), 0xFFFFB859.toInt(), 0xFFFF7326.toInt(), 0xFFD93333.toInt(), 0xFF801F59.toInt(), 0xFF2E1450.toInt())

    /** Закат: день, янтарь, красный, пурпур, сумерки и обратно; полный круг — [SUNSET_SEC] секунд. */
    private fun sunset(t: Double): Int {
        val p = (t / SUNSET_SEC) % 2.0
        val tri = if (p < 1.0) p else 2.0 - p
        val k = smooth(tri) * (SUNSET_KEYS.size - 1)
        val i = floor(k).toInt().coerceIn(0, SUNSET_KEYS.size - 2)
        return LightColors.mix(SUNSET_KEYS[i], SUNSET_KEYS[i + 1], k - i)
    }

    /** Дыхание: яркость плавно ходит от 12 до 100 % с периодом [BREATH_SEC] секунд. */
    private fun breath(t: Double): Double = 0.12 + 0.88 * (0.5 - 0.5 * cos(2.0 * PI * t / BREATH_SEC))

    /** Аврора: зелёный, бирюзовый, синий, фиолетовый; медленно плывёт, никогда не гаснет (яркость не ниже 55 %). */
    private fun aurora(t: Double): Int {
        val hue = 175.0 + 50.0 * sin(t / 11.0) + 30.0 * sin(t / 4.7 + 1.1)
        val sat = 0.65 + 0.2 * sin(t / 7.3 + 2.0)
        val v = 0.55 + 0.45 * noise(t * 0.35)
        return LightColors.hsvToRgb(hue.toFloat(), sat.toFloat(), v.toFloat())
    }

    /** Мягкая смена: пастельные цвета, полный круг оттенков за две с половиной минуты. */
    private fun soft(t: Double): Int {
        val hue = t / SOFT_SEC * 360.0 + 40.0 * sin(t / 17.0)
        val sat = 0.40 + 0.15 * sin(t / 23.0)
        return LightColors.hsvToRgb(hue.toFloat(), sat.toFloat(), 1f)
    }

    /** Ночник: только тёплый янтарь, не ярче 30 % и едва заметное дыхание; температуру берёт от 1800 до 2300 К. */
    private fun night(kelvin: Int, t: Double): Pair<Int, Double> =
        LightColors.kelvinToRgb(kelvin.coerceIn(LightState.KELVIN_MIN, 2300)) to (NIGHT_CAP * (0.97 + 0.03 * sin(t / 4.0)))

    // ——— Шум и плавность ———

    private fun hash(n: Int): Double {
        var x = n * 374761393 + 668265263
        x = (x xor (x ushr 13)) * 1274126177
        x = x xor (x ushr 16)
        return (x and 0x7fffffff) / 2147483647.0
    }

    /** Гладкий шум 0…1: значения в целых точках случайные, между ними плавный переход. */
    private fun noise(x: Double): Double {
        val i = floor(x)
        val f = x - i
        val u = f * f * (3.0 - 2.0 * f)
        val n = i.toInt()
        return hash(n) * (1.0 - u) + hash(n + 1) * u
    }

    private fun smooth(x: Double): Double = x * x * (3.0 - 2.0 * x)

    const val SUNSET_SEC = 180.0
    const val BREATH_SEC = 6.0
    const val RAINBOW_SEC = 24.0
    const val SOFT_SEC = 150.0
    /** Ночник не ярче этой доли, как бы ни стоял ползунок. */
    const val NIGHT_CAP = 0.3

    private val PALETTE_MS: Map<LightMode, Long> = mapOf(
        LightMode.CANDLE to 4_000L, LightMode.SUNSET to (SUNSET_SEC * 1000).toLong(), LightMode.BREATH to (BREATH_SEC * 500).toLong(),
        LightMode.AURORA to 40_000L, LightMode.RAINBOW to (RAINBOW_SEC * 900).toLong(), LightMode.SOFT to (SOFT_SEC * 800).toLong(), LightMode.NIGHT to 4_000L,
    )

    private val PREVIEW_MS: Map<LightMode, Long> = mapOf(
        LightMode.CANDLE to 1_300L, LightMode.SUNSET to 60_000L, LightMode.BREATH to 3_000L, LightMode.AURORA to 12_000L,
        LightMode.RAINBOW to 6_000L, LightMode.SOFT to 20_000L, LightMode.NIGHT to 0L,
    )
}

/**
 * Время анимации светильника с учётом скорости: идёт быстрее или медленнее, но не прыгает при смене скорости
 * (цвет продолжается с того же места). Часы остановились надолго (сон) — прыжок вперёд не больше секунды.
 */
class LightClock {
    private var virtual = 0.0
    private var last = -1L

    fun time(state: LightState, nowMs: Long): Long {
        if (last < 0) last = nowMs
        val dt = (nowMs - last).coerceIn(0L, 1_000L)
        last = nowMs
        virtual += dt * LightEngine.speedFactor(state.speed)
        return virtual.toLong()
    }
}
