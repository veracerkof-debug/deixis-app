package app.deixis.core.light

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Светильник (только Deixis Dev): слабый проектор или старый телефон светят цветом, а не показывают слайды.
 * Режимы идут от простых (цвет, белый по температуре) к живым (свеча, закат, дыхание, аврора, радуга, мягкая смена, ночник).
 * Все режимы плавные: резких вспышек нет, самая быстрая часть свечи меняет яркость не больше чем на десяток процентов.
 */
@Serializable
enum class LightMode(val id: String, val animated: Boolean) {
    @SerialName("color") COLOR("color", false),
    @SerialName("white") WHITE("white", false),
    @SerialName("candle") CANDLE("candle", true),
    @SerialName("sunset") SUNSET("sunset", true),
    @SerialName("breath") BREATH("breath", true),
    @SerialName("aurora") AURORA("aurora", true),
    @SerialName("rainbow") RAINBOW("rainbow", true),
    @SerialName("soft") SOFT("soft", true),
    @SerialName("night") NIGHT("night", true);

    companion object {
        fun of(id: String?): LightMode = entries.firstOrNull { it.id == id } ?: WHITE
    }
}

/**
 * Состояние светильника: всё, что пульт может менять. [hue] 0…360 и [sat] 0…1 — цвет (HSV; яркость отдельно, в [brightness]);
 * [kelvin] — температура белого, 1800…6500 К; [speed] 0…1 — скорость живых режимов (0,5 — как задумано).
 */
@Serializable
data class LightState(
    val on: Boolean = false,
    val mode: LightMode = LightMode.WHITE,
    val hue: Float = 30f,
    val sat: Float = 1f,
    val kelvin: Int = DEFAULT_KELVIN,
    val brightness: Float = 0.6f,
    val speed: Float = 0.5f,
) {
    /** Значения в допустимых пределах; нечисла (NaN, бесконечность) заменяются умолчанием. */
    fun normalized(): LightState = copy(
        hue = fix(hue, 30f).let { ((it % 360f) + 360f) % 360f },
        sat = fix(sat, 1f).coerceIn(0f, 1f),
        kelvin = kelvin.coerceIn(KELVIN_MIN, KELVIN_MAX),
        brightness = fix(brightness, 0.6f).coerceIn(0f, 1f),
        speed = fix(speed, 0.5f).coerceIn(0f, 1f),
    )

    /** Цвет по RGB (0xRRGGBB): в состояние попадают оттенок и насыщенность, яркость остаётся прежней. */
    fun withRgb(rgb: Int): LightState {
        val hsv = LightColors.rgbToHsv(rgb)
        return copy(mode = LightMode.COLOR, hue = hsv[0], sat = hsv[1])
    }

    /** Цвет оттенка и насыщенности как 0xFFRRGGBB — для образцов в интерфейсе. */
    val swatch: Int get() = LightColors.hsvToRgb(hue, sat, 1f)

    companion object {
        const val KELVIN_MIN = 1800
        const val KELVIN_MAX = 6500
        const val DEFAULT_KELVIN = 2700
        /** Ступени температуры для кнопок: свеча, лампа накаливания, нейтральный, дневной, холодный. */
        val KELVIN_STEPS: List<Int> = listOf(1800, 2700, 4000, 5000, 6500)

        private fun fix(v: Float, def: Float) = if (v.isNaN() || v.isInfinite()) def else v
    }
}

/** Что экран рассказывает о светильнике: назначен ли он светильником и в каком состоянии. */
@Serializable
data class LightInfo(val luminaire: Boolean = false, val state: LightState = LightState())

/** Команда пульта: новое состояние и/или «назначить светильником» (null — не менять). */
@Serializable
data class LightPut(val state: LightState? = null, val luminaire: Boolean? = null)
