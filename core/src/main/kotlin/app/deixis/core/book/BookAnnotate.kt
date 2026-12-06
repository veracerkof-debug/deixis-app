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
        if (marks.isNotEmpty()) highlightAll(ops, marks, out) else out.addAll(ops)
        pointer?.let { (fx, fy) -> out += pointerOps(fx, fy, ratio) }
        return out
    }

    /** Указка: ореол и точка в долях страницы. */
    fun pointerOps(fx: Float, fy: Float, ratio: Float): List<BookOp> {
        val x = fx.coerceIn(0f, 1f) * 1000f * ratio
        val y = fy.coerceIn(0f, 1f) * 1000f
        return listOf(OpRect(x - HALO, y - HALO, HALO * 2, HALO * 2, "pointerHalo", HALO), OpRect(x - DOT, y - DOT, DOT * 2, DOT * 2, "pointer", DOT))
    }

    /** Страница с указкой (экран зала дорисовывает точку на готовой странице). */
    fun withPointer(ops: List<BookOp>, fx: Float, fy: Float, ratio: Float): List<BookOp> = ops + pointerOps(fx, fy, ratio)

    /**
     * Полосы под выделенным отрывком. Отрывок, начатый в конце строки и продолженный в следующих, выделяется по частям:
     * в зале абзац разбит на строки иначе, чем на телефоне. Ширины знаков — по метрикам шрифта слайдов.
     */
    private fun highlightAll(ops: List<BookOp>, marks: List<BookMark>, out: MutableList<BookOp>) {
        val pending = HashMap<BookMark, String>()
        for (op in ops) {
            if (op !is OpText) { out += op; continue }
            val plain = op.runs.joinToString("") { it.text }
            if (plain.isNotBlank()) for (m in marks) {
                if (m.text.isBlank()) continue
                val rem = pending[m]
                if (rem != null) {
                    // Продолжение отрывка с предыдущей строки.
                    val n = plain.trimStart().commonPrefixWith(rem).length
                    val lead = plain.length - plain.trimStart().length
                    if (n > 0) {
                        bar(op, lead, lead + n, m.role, out)
                        val left = rem.substring(n).trimStart()
                        if (left.isEmpty() || lead + n < plain.trimEnd().length) pending.remove(m) else pending[m] = left
                    } else pending.remove(m)
                    continue
                }
                var from = 0
                var found = false
                while (true) {
                    val at = plain.indexOf(m.text, from)
                    if (at < 0) break
                    bar(op, at, at + m.text.length, m.role, out); found = true
                    from = at + m.text.length
                }
                if (!found) {
                    // Отрывок начинается в этой строке и уходит на следующую: ищем самый ранний хвост строки, с которого он начинается.
                    for (i in plain.indices) {
                        if (i > 0 && plain[i - 1] != ' ') continue
                        val tail = plain.substring(i).trimEnd()
                        if (tail.length >= 2 && tail.length < m.text.length && m.text.startsWith(tail)) {
                            bar(op, i, i + tail.length, m.role, out)
                            pending[m] = m.text.substring(tail.length).trimStart()
                            break
                        }
                    }
                }
            }
            out += op
        }
    }

    private fun bar(op: OpText, start: Int, end: Int, role: String, out: MutableList<BookOp>) {
        val before = widthOf(op, 0, start)
        val w = widthOf(op, start, end)
        out += OpRect(op.x + before - op.size * 0.05f, op.y - op.size * 0.88f, w + op.size * 0.1f, op.size * 1.18f, role, op.size * 0.12f)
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
