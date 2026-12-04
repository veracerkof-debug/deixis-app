package app.deixis.core

import kotlinx.serialization.Serializable

/**
 * QR-код поверх показа. Нужен тем, у кого нет приложения (iPhone): навёл камеру — открылась веб-версия.
 * Что именно открывается, определяет [QrKind]; сам слой хранит готовый текст ссылки. Секретных кодов
 * (вход учителя администратором) здесь нет и быть не может: слой уходит в зал.
 */
@Serializable
data class QrOverlay(
    val kind: QrKind,
    /** Что зашифровано в QR: ссылка или свой текст. */
    val text: String,
    /** Подпись под QR; null или пусто — без подписи. */
    val caption: String? = null,
    val size: QrSize = QrSize.M,
    val position: QrPosition = QrPosition.BOTTOM_RIGHT,
) {
    val captionText: String? get() = caption?.trim()?.takeIf { it.isNotEmpty() }
}

/** Что показывает QR. Входа администратором среди них нет намеренно. */
@Serializable
enum class QrKind { CLASS, WATCH, BOOK, CUSTOM }

/** Размер QR — доля меньшей стороны экрана; FULL — почти весь экран. */
@Serializable
enum class QrSize(val fraction: Float) { S(0.22f), M(0.32f), L(0.46f), FULL(0.92f) }

@Serializable
enum class QrPosition { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, CENTER }

/** Несколько QR на экране: один слой, одно появление. */
data class QrLayer(val items: List<QrOverlay>)

/** Самое большее QR одновременно: больше не помещаются рядом читаемыми. */
const val QR_MAX = 3

/** Самая длинная ссылка в QR: длиннее — модули мельче, камера не читает. */
const val QR_TEXT_MAX = 600

/** Единый список адресов, которые умеет выводить слой QR, плюс свой текст. */
object QrTargets {
    const val CLASS_PATH = "/class"
    const val BOOK_PATH = "/class/book"

    /** Адрес экрана без пути: `http://192.168.1.20:8080`; null — адреса нет (кабель, нет сети). */
    fun baseOf(url: String?): String? = url?.let { BASE.find(it)?.value }

    /** «Войти в класс»: страница входа ученика и код класса, если он известен. */
    fun classUrl(base: String, code: String?): String =
        base.trimEnd('/') + CLASS_PATH + (code?.trim()?.takeIf { CLASS_CODE.matches(it) }?.let { "?code=$it" } ?: "")

    /** «Открыть учебник» — веб-страница учебника (её делает веб-часть; адрес может отвечать не везде). */
    fun bookUrl(base: String): String = base.trimEnd('/') + BOOK_PATH

    /** Текст для QR по виду; null — для этого вида пока нечего показать (нет адреса или пустой текст). */
    fun text(kind: QrKind, base: String?, watchUrl: String?, classCode: String?, custom: String?): String? = when (kind) {
        QrKind.CLASS -> base?.let { classUrl(it, classCode) }
        QrKind.WATCH -> watchUrl
        QrKind.BOOK -> base?.let(::bookUrl)
        QrKind.CUSTOM -> custom?.trim()?.takeIf { it.isNotEmpty() }
    }?.takeIf { it.length <= QR_TEXT_MAX }

    private val BASE = Regex("^https?://[^/?#]+")
    private val CLASS_CODE = Regex("\\d{4,8}")
}

/** Слой с QR [q]: тот же вид заменяется, новый добавляется; null — больше [QR_MAX] нельзя. */
fun Overlays.withQr(q: QrOverlay): Overlays? {
    val next = qrs.filter { it.kind != q.kind } + q
    return if (next.size > QR_MAX) null else copy(qrs = next)
}

/** Слой без QR этого вида. */
fun Overlays.withoutQr(kind: QrKind): Overlays = copy(qrs = qrs.filter { it.kind != kind })

fun Overlays.qr(kind: QrKind): QrOverlay? = qrs.firstOrNull { it.kind == kind }

/**
 * Слой, безопасный для зала: не больше [QR_MAX] QR, по одному каждого вида, текст не пустой и не длиннее [QR_TEXT_MAX],
 * и без текстов, которые отвергает [forbidden] (действующий код администратора).
 */
fun Overlays.sanitized(forbidden: (String) -> Boolean = { false }): Overlays {
    if (qrs.isEmpty()) return this
    val ok = qrs.distinctBy { it.kind }
        .filter { it.text.isNotBlank() && it.text.length <= QR_TEXT_MAX && !forbidden(it.text) }
        .take(QR_MAX)
    return if (ok == qrs) this else copy(qrs = ok)
}

/** Тихая зона QR — четыре модуля с каждой стороны, как требует стандарт: без неё камеры читают хуже. */
const val QR_QUIET_MODULES = 4

/** Размер модуля внутри квадрата [side] для матрицы из [modules] модулей. */
fun qrCell(side: Float, modules: Int): Float = side / (modules + 2 * QR_QUIET_MODULES)

/** Смещение матрицы от края квадрата: тихая зона. */
fun qrInset(side: Float, modules: Int): Float = qrCell(side, modules) * QR_QUIET_MODULES

/** Подпись под QR: высота полосы и шрифт — доли стороны QR. */
fun qrCaptionHeight(side: Float): Float = side * 0.16f
fun qrCaptionFont(side: Float): Float = side * 0.075f
fun qrCardRadius(side: Float): Float = side * 0.04f

/** Где стоит один QR: [card] — белая плашка целиком, [qr] — квадрат с тихой зоной, [caption] — полоса подписи. */
data class QrCard(val item: QrOverlay, val card: OverlayBox, val qr: OverlayBox, val caption: OverlayBox?)

/**
 * Раскладка QR на экране [width]×[height]. QR с одним углом стоят рядом в ряд (от угла к середине), с центром — по центру.
 * Если ряд не помещается по ширине или высоте, он сжимается целиком. [lift] — на сколько поднято всё, что стоит у нижнего края
 * (бегущая строка).
 */
fun qrCards(width: Float, height: Float, items: List<QrOverlay>, lift: Float = 0f): List<QrCard> {
    if (items.isEmpty() || width <= 0f || height <= 0f) return emptyList()
    val short = minOf(width, height)
    val m = overlayMargin(width, height)
    val gap = short * 0.02f
    val out = ArrayList<QrCard>(items.size)
    for (pos in QrPosition.entries) {
        val row = items.filter { it.position == pos }
        if (row.isEmpty()) continue
        val sides = row.map { short * it.size.fraction }
        val heights = row.mapIndexed { i, q -> sides[i] + if (q.captionText != null) qrCaptionHeight(sides[i]) else 0f }
        val total = sides.sum() + gap * (row.size - 1)
        val tall = heights.max()
        val k = minOf(1f, (width - 2 * m) / total, (height - 2 * m - lift) / tall).coerceAtLeast(0.01f)
        val rowW = total * k
        var x = when (pos) {
            QrPosition.TOP_LEFT, QrPosition.BOTTOM_LEFT -> m
            QrPosition.TOP_RIGHT, QrPosition.BOTTOM_RIGHT -> width - m - rowW
            QrPosition.CENTER -> (width - rowW) / 2
        }
        val rowH = tall * k
        val top = when (pos) {
            QrPosition.TOP_LEFT, QrPosition.TOP_RIGHT -> m
            QrPosition.BOTTOM_LEFT, QrPosition.BOTTOM_RIGHT -> height - m - lift - rowH
            QrPosition.CENTER -> (height - rowH) / 2
        }
        row.forEachIndexed { i, q ->
            val side = sides[i] * k
            val capH = if (q.captionText != null) qrCaptionHeight(side) else 0f
            val y = when (pos) {
                QrPosition.TOP_LEFT, QrPosition.TOP_RIGHT -> top
                QrPosition.BOTTOM_LEFT, QrPosition.BOTTOM_RIGHT -> top + rowH - (side + capH)
                QrPosition.CENTER -> top + (rowH - (side + capH)) / 2
            }
            out += QrCard(
                q,
                OverlayBox(x, y, side, side + capH),
                OverlayBox(x, y, side, side),
                if (capH > 0f) OverlayBox(x, y + side, side, capH) else null,
            )
            x += side + gap * k
        }
    }
    return out
}
