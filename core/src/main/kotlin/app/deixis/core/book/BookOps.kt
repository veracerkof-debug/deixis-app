package app.deixis.core.book

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Страница книги как список команд рисования — одна для компьютера, Android и пульта. Координаты в условных единицах:
 * высота страницы 1000, ширина `1000 × ratio`; рисующий только переводит единицы в пиксели и рисует (шрифт Noto Sans,
 * тот же, по которому программа делила текст на строки). Строки уже разбиты: рисующий ничего не переносит сам.
 */
@Serializable
sealed interface BookOp

@Serializable @SerialName("rect")
data class OpRect(val x: Float, val y: Float, val w: Float, val h: Float, val role: String, val radius: Float = 0f) : BookOp

/** Строка текста: [y] — базовая линия; если строка вышла шире [maxW] (шрифт чуть шире расчёта), её сжимают по ширине. */
@Serializable @SerialName("text")
data class OpText(val x: Float, val y: Float, val size: Float, val runs: List<OpRun>, val maxW: Float = 0f) : BookOp

@Serializable @SerialName("line")
data class OpLine(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val w: Float, val role: String) : BookOp

@Serializable
data class OpRun(val text: String, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val role: String = "ink")

/**
 * Одна страница урока. [ops] — что показать; [answerOps] — то же с ответами (упражнения): ведущий открывает их командой;
 * [answersOnly] — страница с ответами к связному тексту, пропускается, пока ответы закрыты; [action] — действие страницы
 * для пульта («quiz:id» — запустить набор вопросов); [title] — подпись миниатюры.
 */
@Serializable
data class BookPage(
    val ops: List<BookOp>,
    val answerOps: List<BookOp> = emptyList(),
    val answersOnly: Boolean = false,
    val action: String? = null,
    val title: String = "",
)

/** Цвета ролей (ARGB). Светлая тема — бумага для класса, тёмная — для зала с приглушённым светом. */
object BookPalette {
    fun bg(dark: Boolean): Long = if (dark) 0xFF14171CL else 0xFFF6F2E8L
    fun argb(role: String, dark: Boolean): Long = (if (dark) DARK else LIGHT)[role] ?: (if (dark) DARK else LIGHT).getValue("ink")

    private val LIGHT = mapOf(
        "ink" to 0xFF1F1C17L, "muted" to 0xFF6B655AL, "accent" to 0xFF8A5A24L, "example" to 0xFF1F5E9BL, "mark" to 0xFFB8392BL,
        "term" to 0xFF1F1C17L, "ok" to 0xFF2E7D4FL, "warn" to 0xFFB8392BL,
        "panel" to 0xFFEDE6D6L, "panelKey" to 0xFFE4EEDCL, "panelNorm" to 0xFFE2EAF5L, "panelTip" to 0xFFF6E9C8L, "panelWarn" to 0xFFF4DDD7L,
        "barKey" to 0xFF4C8B3FL, "barNorm" to 0xFF3C6FB0L, "barTip" to 0xFFC9962AL, "barWarn" to 0xFFB8392BL, "barNote" to 0xFF8A5A24L,
        "hlY" to 0x99FFD84DL, "hlG" to 0x9966D17AL, "hlB" to 0x996FB6FFL, "hlR" to 0x99FF7A6BL, "pointer" to 0xFFE5352BL, "pointerHalo" to 0x55E5352BL,
        "white" to 0xFFFFFFFFL, "head" to 0xFFDCD3BEL, "stripe" to 0xFFEFE9DAL, "line" to 0xFFC9BFA6L,
    )
    private val DARK = mapOf(
        "ink" to 0xFFEFE9DCL, "muted" to 0xFF9C9686L, "accent" to 0xFFD9A35DL, "example" to 0xFF7DB4F0L, "mark" to 0xFFFF8A78L,
        "term" to 0xFFEFE9DCL, "ok" to 0xFF6FCB94L, "warn" to 0xFFFF8A78L,
        "panel" to 0xFF22262DL, "panelKey" to 0xFF1E2E22L, "panelNorm" to 0xFF1D2A3AL, "panelTip" to 0xFF352D1BL, "panelWarn" to 0xFF3A2320L,
        "barKey" to 0xFF5FAE50L, "barNorm" to 0xFF5B97D8L, "barTip" to 0xFFE0AE3CL, "barWarn" to 0xFFE0705DL, "barNote" to 0xFFD9A35DL,
        "hlY" to 0x99FFD84DL, "hlG" to 0x9966D17AL, "hlB" to 0x996FB6FFL, "hlR" to 0x99FF7A6BL, "pointer" to 0xFFE5352BL, "pointerHalo" to 0x55E5352BL,
        "head" to 0xFF2F343DL, "stripe" to 0xFF1B1F25L, "line" to 0xFF3B414BL,
    )
}

/** Стрелки в тексте (→ ← ↔): в шрифте слайдов их нет, поэтому каждая платформа рисует стрелку линиями шириной 0,9 кегля. */
object BookArrows {
    fun isArrow(c: Char) = c == '\u2192' || c == '\u2190' || c == '\u2194'

    /** Строка по кускам: обычный текст и отдельные стрелки. */
    fun parts(s: String): List<String> {
        val out = ArrayList<String>(); val sb = StringBuilder()
        for (c in s) if (isArrow(c)) { if (sb.isNotEmpty()) { out += sb.toString(); sb.setLength(0) }; out += c.toString() } else sb.append(c)
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }
}

/** Ширины знаков шрифта слайдов (Noto Sans) — для деления текста на строки без платформы: результат одинаков везде. */
object BookMetrics {
    private val table: Pair<Map<Int, Int>, Int> by lazy {
        val text = BookMetrics::class.java.getResourceAsStream("/book/metrics.json")?.use { it.readBytes().decodeToString() }
        if (text == null) emptyMap<Int, Int>() to 560
        else {
            val o: JsonObject = Json.parseToJsonElement(text).jsonObject
            o.getValue("w").jsonObject.mapKeys { it.key.toInt() }.mapValues { it.value.jsonPrimitive.int } to o.getValue("avg").jsonPrimitive.int
        }
    }

    /** Ширина [s] при кегле [size] (в единицах страницы). Жирный шире примерно на 5 %. */
    fun width(s: String, size: Float, bold: Boolean = false): Float {
        var sum = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            sum += table.first[cp] ?: table.second
            i += Character.charCount(cp)
        }
        return sum * size / 1000f * (if (bold) 1.05f else 1f)
    }
}
