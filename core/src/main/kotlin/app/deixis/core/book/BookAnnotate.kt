package app.deixis.core.book

/** Выделенный отрывок: [text] — как он стоит в тексте страницы, [role] — цвет маркера (`hlY` жёлтый, `hlG` зелёный, `hlB` синий, `hlR` красный). */
data class BookMark(val text: String, val role: String = "hlY") {
    companion object { val ROLES = listOf("hlY", "hlG", "hlB", "hlR") }
}

/**
 * Пометки ведущего поверх страницы: цветное выделение отрывков и указка. Это те же команды рисования ([BookOp]), поэтому
 * зал рисует их как обычную страницу, а пульт видит то же, что экран. Страница-образец не меняется: пометки добавляются в копию.
 */
object BookAnnotate {
    /** Цвет маркера по кругу: жёлтый → зелёный → синий → красный. */
    fun nextRole(role: String): String = BookMark.ROLES[(BookMark.ROLES.indexOf(role) + 1) % BookMark.ROLES.size]

    fun decorate(ops: List<BookOp>, marks: List<BookMark>, pointer: Pair<Float, Float>?, ratio: Float): List<BookOp> {
        if (marks.isEmpty() && pointer == null) return ops
        val out = ArrayList<BookOp>(ops.size + 8)
        for (op in ops) {
            if (op is OpText && marks.isNotEmpty()) highlights(op, marks, out)
            out += op
        }
        pointer?.let { (fx, fy) ->
            val x = fx.coerceIn(0f, 1f) * 1000f * ratio
            val y = fy.coerceIn(0f, 1f) * 1000f
            out += OpRect(x - HALO, y - HALO, HALO * 2, HALO * 2, "pointerHalo", HALO)
            out += OpRect(x - DOT, y - DOT, DOT * 2, DOT * 2, "pointer", DOT)
        }
        return out
    }

    /** Полосы под найденным в строке отрывком (ширины знаков — по метрикам шрифта слайдов, как при делении на строки). */
    private fun highlights(op: OpText, marks: List<BookMark>, out: MutableList<BookOp>) {
        val plain = op.runs.joinToString("") { it.text }
        if (plain.isBlank()) return
        for (m in marks) {
            if (m.text.isBlank()) continue
            var from = 0
            while (true) {
                val at = plain.indexOf(m.text, from)
                if (at < 0) break
                val before = widthOf(op, 0, at)
                val w = widthOf(op, at, at + m.text.length)
                out += OpRect(op.x + before - op.size * 0.05f, op.y - op.size * 0.88f, w + op.size * 0.1f, op.size * 1.18f, m.role, op.size * 0.12f)
                from = at + m.text.length
            }
        }
    }

    private fun widthOf(op: OpText, start: Int, end: Int): Float {
        var pos = 0
        var sum = 0f
        for (r in op.runs) {
            val a = maxOf(start, pos); val b = minOf(end, pos + r.text.length)
            if (b > a) sum += BookMetrics.width(r.text.substring(a - pos, b - pos), op.size, r.bold)
            pos += r.text.length
        }
        return sum
    }

    private const val DOT = 9f
    private const val HALO = 26f
}
