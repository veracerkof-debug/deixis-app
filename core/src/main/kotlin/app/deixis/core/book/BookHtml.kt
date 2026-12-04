package app.deixis.core.book

/**
 * Книга одной страницей для чтения в браузере (веб-«Учебник» класса, `GET /class/book`): заголовки, абзацы, списки,
 * врезки, примеры, таблицы, шаги. Без интерактива и без скриптов; картинки книги не раздаются (подпись остаётся).
 * Цвета — из одной палитры в начале страницы; тема светлая или тёмная — по настройке браузера.
 */
object BookHtml {
    fun escape(s: String): String = buildString(s.length + 16) {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&#39;")
            else -> append(c)
        }
    }

    /** Строка с разметкой книги → безопасный HTML. Ошибка разметки — просто текст без знаков. */
    fun inline(text: String, book: BookFile? = null): String {
        val r = BookInline.parse(text)
        if (r.error != null) return escape(text).replace("\n", "<br>")
        return r.runs.joinToString("") { run ->
            var h = escape(run.text).replace("\n", "<br>")
            if (run.bold) h = "<b>$h</b>"
            if (run.italic) h = "<i>$h</i>"
            if (run.underline) h = "<u>$h</u>"
            if (run.sup) h = "<sup>$h</sup>"
            when (run.kind) {
                RunKind.EXAMPLE -> "<span class=\"ex\">$h</span>"
                RunKind.MARK -> "<mark>$h</mark>"
                RunKind.TERM -> {
                    val t = run.ref?.let { book?.glossary?.get(it) }
                    "<span class=\"term\"${t?.let { " title=\"${escape(it.title + ": " + it.text)}\"" } ?: ""}>$h</span>"
                }
                else -> h
            }
        }
    }

    private fun block(b: BookBlock, book: BookFile, chapter: BookChapter, out: StringBuilder) {
        when (b) {
            is BHeading -> { val l = (b.level + 2).coerceIn(3, 5); out.append("<h$l>").append(inline(b.text, book)).append("</h$l>\n") }
            is BParagraph -> out.append("<p>").append(inline(b.text, book)).append("</p>\n")
            is BList -> {
                val tag = if (b.ordered) "ol" else "ul"
                out.append("<$tag>"); b.items.forEach { out.append("<li>").append(inline(it, book)).append("</li>") }; out.append("</$tag>\n")
            }
            is BCallout -> {
                out.append("<aside class=\"callout ").append(escape(b.kind)).append("\">")
                if (b.title.isNotBlank()) out.append("<h5>").append(inline(b.title, book)).append("</h5>")
                b.blocks.forEach { block(it, book, chapter, out) }
                out.append("</aside>\n")
            }
            is BExamples -> {
                if (b.title.isNotBlank()) out.append("<h5>").append(inline(b.title, book)).append("</h5>")
                out.append("<ul class=\"examples\">"); b.items.forEach { out.append("<li>").append(inline(it, book)).append("</li>") }; out.append("</ul>\n")
            }
            is BTable -> {
                out.append("<div class=\"tw\"><table>")
                if (b.caption.isNotBlank()) out.append("<caption>").append(inline(b.caption, book)).append("</caption>")
                if (b.head.isNotEmpty()) { out.append("<thead><tr>"); b.head.forEach { out.append("<th>").append(inline(it, book)).append("</th>") }; out.append("</tr></thead>") }
                out.append("<tbody>")
                for (row in b.rows) {
                    out.append("<tr>")
                    for (c in row) {
                        out.append("<td")
                        if (c.colspan > 1) out.append(" colspan=\"${c.colspan.coerceAtMost(20)}\"")
                        if (c.rowspan > 1) out.append(" rowspan=\"${c.rowspan.coerceAtMost(20)}\"")
                        out.append(">").append(inline(c.text, book)).append("</td>")
                    }
                    out.append("</tr>")
                }
                out.append("</tbody></table></div>\n")
            }
            is BSteps -> {
                if (b.title.isNotBlank()) out.append("<h5>").append(inline(b.title, book)).append("</h5>")
                out.append("<ol class=\"steps\">")
                b.items.forEach { st ->
                    out.append("<li>")
                    if (st.title.isNotBlank()) out.append("<b>").append(inline(st.title, book)).append("</b> ")
                    out.append(inline(st.text, book)).append("</li>")
                }
                out.append("</ol>\n")
            }
            is BColumns -> {
                out.append("<div class=\"cols\">")
                b.cols.forEach { col ->
                    out.append("<div>")
                    if (col.title.isNotBlank()) out.append("<h5>").append(inline(col.title, book)).append("</h5>")
                    col.blocks.forEach { block(it, book, chapter, out) }
                    out.append("</div>")
                }
                out.append("</div>\n")
            }
            is BExerciseRef -> chapter.exercises.firstOrNull { it.id == b.ref }?.let { ex ->
                out.append("<aside class=\"callout exercise\"><h5>").append(inline(ex.task, book)).append("</h5>")
                if (ex.sample.isNotBlank()) out.append("<p>").append(inline(ex.sample, book)).append("</p>")
                if (ex.items.isNotEmpty()) { out.append("<ol>"); ex.items.forEach { out.append("<li>").append(inline(it, book)).append("</li>") }; out.append("</ol>") }
                out.append("</aside>\n")
            }
            is BQuizRef -> Unit
            is BImage -> if (b.caption.isNotBlank()) out.append("<p class=\"cap\">").append(inline(b.caption, book)).append("</p>\n")
            is BInteractive -> b.fallback.forEach { block(it, book, chapter, out) }
            else -> Unit
        }
    }

    /** Страница целиком. [lang] — язык интерфейса страницы (`ru`, `uz`, `en`): подпись «Содержание» и «К оглавлению». */
    fun render(book: BookFile, lang: String = "ru"): String {
        val toc = when (lang) { "uz" -> "Mundarija" to "Mundarijaga"; "en" -> "Contents" to "Back to contents"; else -> "Содержание" to "К оглавлению" }
        val o = StringBuilder(32 * 1024)
        o.append("<!doctype html>\n<html lang=\"").append(escape(book.language)).append("\"><head><meta charset=\"utf-8\">")
        o.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\">")
        o.append("<meta name=\"color-scheme\" content=\"light dark\"><title>").append(escape(BookInline.plain(book.title))).append("</title><style>\n").append(CSS).append("\n</style></head><body><main id=\"top\">")
        o.append("<h1>").append(inline(book.title)).append("</h1>")
        if (book.subtitle.isNotBlank()) o.append("<p class=\"sub\">").append(inline(book.subtitle)).append("</p>")
        o.append("<nav><h2>").append(escape(toc.first)).append("</h2><ol>")
        book.chapters.forEach { c -> o.append("<li><a href=\"#c-").append(escape(c.id)).append("\">").append(escape(BookInline.plain(c.title))).append("</a></li>") }
        o.append("</ol></nav>")
        for (c in book.chapters) {
            o.append("<section id=\"c-").append(escape(c.id)).append("\">")
            if (c.kicker.isNotBlank()) o.append("<p class=\"kicker\">").append(inline(c.kicker, book)).append("</p>")
            o.append("<h2>").append(inline(c.title, book)).append("</h2>")
            if (c.subtitle.isNotBlank()) o.append("<p class=\"sub\">").append(inline(c.subtitle, book)).append("</p>")
            for (l in c.lessons) {
                o.append("<article id=\"l-").append(escape(l.id)).append("\"><h3>").append(inline(l.title, book)).append("</h3>")
                if (l.summary.isNotBlank()) o.append("<p class=\"sum\">").append(inline(l.summary, book)).append("</p>")
                for (s in l.sections) {
                    if (s.title.isNotBlank()) o.append("<h4>").append(inline(s.title, book)).append("</h4>")
                    s.blocks.forEach { block(it, book, c, o) }
                }
                o.append("</article>")
            }
            o.append("<p><a class=\"up\" href=\"#top\">").append(escape(toc.second)).append("</a></p></section>")
        }
        o.append("</main></body></html>")
        return o.toString()
    }

    private val CSS = """
:root { --bg: #FFFFFF; --ink: #1C1C1E; --l2: #6B6B70; --cell: #F2F2F7; --line: #D8D8DE; --tint: #8A6A3D; --mark: #F6E7B8; --warn: #A8483D;
        --r: 12px; --gap: 16px; --fs: 17px; --w: 42rem; }
@media (prefers-color-scheme: dark) { :root { --bg: #000000; --ink: #F2F2F7; --l2: #8D8D93; --cell: #1C1C1E; --line: #38383A; --tint: #BC9361; --mark: #4A3B1C; --warn: #D98A80; } }
html { background: var(--bg); color: var(--ink); -webkit-text-size-adjust: 100%; }
body { margin: 0; font: var(--fs)/1.55 -apple-system, "SF Pro Text", Roboto, system-ui, sans-serif; }
main { max-width: var(--w); margin: 0 auto; padding: var(--gap) max(var(--gap), env(safe-area-inset-left)) 64px; }
h1, h2, h3, h4, h5 { line-height: 1.25; margin: 1.4em 0 .5em; }
h1 { font-size: 1.9rem; margin-top: .6em; } h2 { font-size: 1.45rem; } h3 { font-size: 1.2rem; } h4 { font-size: 1.05rem; } h5 { font-size: 1rem; margin: .4em 0; }
.sub, .sum, .cap, .kicker { color: var(--l2); } .kicker { text-transform: uppercase; letter-spacing: .06em; font-size: .8rem; margin-bottom: 0; }
nav ol { padding-left: 1.2em; } a { color: var(--tint); }
.ex { font-weight: 600; color: var(--tint); } mark { background: var(--mark); color: inherit; border-radius: 3px; padding: 0 2px; } .term { border-bottom: 1px dotted var(--l2); }
.callout { background: var(--cell); border-left: 4px solid var(--tint); border-radius: var(--r); padding: 4px var(--gap); margin: var(--gap) 0; }
.callout.warning, .callout.exception { border-left-color: var(--warn); }
.examples { list-style: none; padding: 0; display: flex; flex-wrap: wrap; gap: 8px; } .examples li { background: var(--cell); border-radius: var(--r); padding: 4px 12px; font-weight: 600; }
.tw { overflow-x: auto; margin: var(--gap) 0; } table { border-collapse: collapse; min-width: 100%; } caption { text-align: left; color: var(--l2); padding-bottom: 6px; }
th, td { border: 1px solid var(--line); padding: 6px 10px; text-align: left; vertical-align: top; } th { background: var(--cell); }
.steps li { margin: .4em 0; } .cols { display: grid; grid-template-columns: repeat(auto-fit, minmax(14rem, 1fr)); gap: var(--gap); }
.up { font-size: .9rem; }
"""
}
