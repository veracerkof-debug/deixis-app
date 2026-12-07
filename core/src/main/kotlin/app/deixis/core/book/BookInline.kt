package app.deixis.core.book

/** Вид отрезка текста: обычный, пример, выделенная буква или морфема, ссылка на термин, ссылка на урок или главу. */
enum class RunKind { PLAIN, EXAMPLE, MARK, TERM, GO }

/** Отрезок строки с одним оформлением. [ref] — id термина или урока (для [RunKind.TERM] и [RunKind.GO]). */
data class Run(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val sup: Boolean = false,
    val kind: RunKind = RunKind.PLAIN,
    val ref: String? = null,
)

/**
 * Разметка внутри строки книги — простые знаки вместо HTML, чтобы файл читали и писали и человек, и нейросеть:
 *
 * | знаки | что |
 * |---|---|
 * | `**текст**` | жирный |
 * | `//текст//` | курсив |
 * | `__текст__` | подчёркнутый |
 * | `^^текст^^` | верхний индекс |
 * | `{ex|текст}` | пример (набирается особо) |
 * | `{m|н}` | выделенная буква или морфема |
 * | `{term|id|слово}` | слово-ссылка на термин из `glossary` |
 * | `{go|id|текст}` | ссылка на урок или главу |
 * | `\n` | перенос строки |
 * | `\` + знак | сам знак: `\*`, `\/`, `\_`, `\^`, `\{`, `\}`, `\|`, `\\` |
 *
 * Знаки вкладываются: `{ex|**кожаный**}`. Не закрытый или не к месту закрытый знак — ошибка (файл не принимается):
 * иначе на экране вместо текста оказалась бы чужая разметка.
 */
object BookInline {
    class Result(val runs: List<Run>, val error: String?)

    fun parse(s: String): Result {
        val p = Parser(s)
        return try {
            val runs = p.sequence(Style(), closing = false)
            Result(merge(runs), null)
        } catch (e: BadMarkup) {
            Result(emptyList(), e.message)
        }
    }

    /** Текст без разметки (для оглавления, поиска и подписей). */
    fun plain(s: String): String = parse(s).runs.joinToString("") { it.text }.ifEmpty { s }

    private class BadMarkup(message: String) : Exception(message)

    private data class Style(
        val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val sup: Boolean = false,
        val kind: RunKind = RunKind.PLAIN, val ref: String? = null,
    )

    private val TOGGLES = listOf("**" to 'b', "//" to 'i', "__" to 'u', "^^" to 's')

    private class Parser(val s: String) {
        var i = 0

        /** Разбор до конца строки или до `}` (если [closing]). Знаки-переключатели внутри обязаны закрыться. */
        fun sequence(base: Style, closing: Boolean): List<Run> {
            val out = ArrayList<Run>()
            var st = base
            val open = ArrayList<Char>()
            val buf = StringBuilder()
            fun flush() { if (buf.isNotEmpty()) { out += Run(buf.toString(), st.bold, st.italic, st.underline, st.sup, st.kind, st.ref); buf.setLength(0) } }
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '\\' && i + 1 < s.length -> { buf.append(s[i + 1]); i += 2 }
                    c == '\\' -> throw BadMarkup("Обратная косая черта в конце строки")
                    c == '}' -> {
                        if (!closing) throw BadMarkup("Лишняя «}» в позиции $i")
                        flush()
                        if (open.isNotEmpty()) throw BadMarkup("Внутри {…} не закрыт знак «${marker(open.last())}»")
                        return out
                    }
                    c == '{' -> {
                        flush()
                        val end = s.indexOf('|', i)
                        if (end < 0) throw BadMarkup("После «{» нужно имя и «|»: {ex|…}")
                        val name = s.substring(i + 1, end)
                        i = end + 1
                        when (name) {
                            "ex", "m", "m1", "m2", "m3" -> {
                                val inner = sequence(st.copy(kind = if (name == "ex") RunKind.EXAMPLE else RunKind.MARK), true)
                                i++   // «}»
                                out += inner
                            }
                            "term", "go" -> {
                                val bar = s.indexOf('|', i)
                                if (bar < 0) throw BadMarkup("{$name|id|текст}: не хватает второго «|»")
                                val ref = s.substring(i, bar)
                                if (ref.isBlank() || ref.any { it == '{' || it == '}' || it.isWhitespace() }) throw BadMarkup("{$name|…}: id «$ref» неверный")
                                i = bar + 1
                                val inner = sequence(st.copy(kind = if (name == "term") RunKind.TERM else RunKind.GO, ref = ref), true)
                                i++
                                out += inner
                            }
                            else -> throw BadMarkup("Неизвестный знак {$name|…}: есть ex, m, m2, m3, term, go")
                        }
                    }
                    else -> {
                        val t = TOGGLES.firstOrNull { s.startsWith(it.first, i) }
                        if (t == null) { buf.append(c); i++ }
                        else {
                            flush()
                            i += 2
                            val on = t.second in open
                            if (on) { open.remove(t.second) } else open.add(t.second)
                            st = when (t.second) {
                                'b' -> st.copy(bold = !on); 'i' -> st.copy(italic = !on); 'u' -> st.copy(underline = !on); else -> st.copy(sup = !on)
                            }
                        }
                    }
                }
            }
            flush()
            if (closing) throw BadMarkup("Не закрыта «{…}»")
            if (open.isNotEmpty()) throw BadMarkup("Не закрыт знак «${marker(open.last())}»")
            return out
        }

        private fun marker(c: Char) = TOGGLES.first { it.second == c }.first
    }

    /** Соседние отрезки с одним оформлением склеиваются. */
    private fun merge(runs: List<Run>): List<Run> {
        val out = ArrayList<Run>()
        for (r in runs) {
            val last = out.lastOrNull()
            if (last != null && last.copy(text = "") == r.copy(text = "")) out[out.lastIndex] = last.copy(text = last.text + r.text) else out += r
        }
        return out
    }
}
