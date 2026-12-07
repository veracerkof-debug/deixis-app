package app.deixis.core.book

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Под какой экран делить: формат ([ratio] = ширина / высота), базовый кегль в единицах страницы (высота 1000) и тема. */
data class BookProfile(val ratio: Float = 16f / 9f, val base: Float = 38f, val dark: Boolean = false, val live: BookLive = BookLive()) {
    val width: Float get() = 1000f * ratio
}

/** Подписи частей урока на языке книги. */
object BookTexts {
    private fun pick(lang: String, ru: String, uz: String, en: String) = when (lang) { "uz" -> uz; "en" -> en; else -> ru }
    fun kind(lang: String, kind: String) = when (kind) {
        BookKinds.LITE -> pick(lang, "Проще", "Soddaroq", "In short")
        BookKinds.DEEP -> pick(lang, "Тонкости", "Nozikliklar", "Fine points")
        BookKinds.EASY -> pick(lang, "На пальцах", "Oddiy tushuntirish", "Plain words")
        BookKinds.FIX -> pick(lang, "Если не получается", "Agar chiqmasa", "If it does not work")
        else -> ""
    }
    fun interactive(lang: String) = pick(lang, "Интерактивная схема", "Interaktiv sxema", "Interactive scheme")
    fun interactiveHint(lang: String, name: String) = pick(lang, "«$name» работает в учебнике на сайте: на экране зала её показать нельзя.", "«$name» saytdagi darslikda ishlaydi: zal ekranida ko‘rsatib bo‘lmaydi.", "“$name” works in the textbook on the website; it cannot be shown on the hall screen.")
    fun exercise(lang: String) = pick(lang, "Упражнение", "Mashq", "Exercise")
    fun difficulty(lang: String, n: Int) = pick(lang, "Сложность: $n из 5", "Qiyinlik: 5 dan $n", "Difficulty: $n of 5")
    fun sample(lang: String) = pick(lang, "Образец", "Namuna", "Sample")
    fun answers(lang: String) = pick(lang, "Ответы", "Javoblar", "Answers")
    fun quiz(lang: String) = pick(lang, "Тренажёр", "Trenajyor", "Trainer")
    fun questionsN(lang: String, n: Int) = pick(lang, "вопросов: $n — запуск с пульта", "savollar: $n — pultdan ishga tushiring", "questions: $n — start from the remote")
}

/**
 * Деление урока на страницы под экран. Чистая функция: тот же вход даёт те же страницы везде. Правила — docs/dev/BOOK.md:
 * заголовок не остаётся один; врезка и примеры не рвутся, пока помещаются; таблица сначала уменьшается, потом делится по строкам с
 * повтором заголовка, на узком экране становится карточками; упражнения — по несколько пунктов, ответы скрыты.
 */
object BookPaginator {
    private const val LH = 1.32f
    private const val H = 1000f

    // ——— Текст ———

    private class Seg(val text: String, val bold: Boolean, val italic: Boolean, val underline: Boolean, val role: String)

    private fun segs(text: String, bold: Boolean = false, italic: Boolean = false, role: String = "ink"): List<Seg> {
        val r = BookInline.parse(text)
        val runs = if (r.error != null) listOf(Run(text)) else r.runs
        return runs.map { run ->
            val roleOf = when (run.kind) { RunKind.EXAMPLE -> "example"; RunKind.MARK -> "mark"; RunKind.GO -> "accent"; else -> role }
            Seg(run.text, bold || run.bold || run.kind == RunKind.MARK, italic || run.italic, run.underline || run.kind == RunKind.TERM || run.kind == RunKind.GO, roleOf)
        }
    }

    private class Line(val runs: List<OpRun>, val width: Float)

    /** Перенос по словам по таблице ширин. Слово длиннее строки рубится по знакам. */
    private fun wrap(parts: List<Seg>, size: Float, maxW: Float): List<Line> {
        val lines = ArrayList<Line>()
        var cur = ArrayList<OpRun>()
        var w = 0f
        fun runOf(s: Seg, t: String) = OpRun(t, s.bold, s.italic, s.underline, s.role)
        fun push(s: Seg, t: String, tw: Float) {
            val last = cur.lastOrNull()
            if (last != null && last.bold == s.bold && last.italic == s.italic && last.underline == s.underline && last.role == s.role) cur[cur.lastIndex] = last.copy(text = last.text + t) else cur.add(runOf(s, t))
            w += tw
        }
        fun endLine() {
            while (cur.isNotEmpty() && cur.last().text.isBlank()) { w -= BookMetrics.width(cur.last().text, size, cur.last().bold); cur.removeAt(cur.lastIndex) }
            if (cur.isNotEmpty()) { val l = cur.last(); val t = l.text.trimEnd(); if (t.length != l.text.length) { w -= BookMetrics.width(l.text.substring(t.length), size, l.bold); cur[cur.lastIndex] = l.copy(text = t) } }
            lines.add(Line(cur, max(0f, w))); cur = ArrayList(); w = 0f
        }
        for (s in parts) {
            val tokens = Regex("\n|[  \t]+|[^  \t\n]+").findAll(s.text).map { it.value }.toList()
            for (tk in tokens) {
                if (tk == "\n") { endLine(); continue }
                val isSpace = tk[0] == ' ' || tk[0] == ' ' || tk[0] == '\t'
                val tw = BookMetrics.width(tk, size, s.bold)
                if (isSpace) { if (cur.isNotEmpty()) push(s, " ", BookMetrics.width(" ", size, s.bold)); continue }
                if (w + tw > maxW && cur.isNotEmpty()) endLine()
                if (tw > maxW) {
                    // Слово шире строки: режем по знакам.
                    var chunk = StringBuilder(); var cw = 0f
                    for (ch in tk) {
                        val chw = BookMetrics.width(ch.toString(), size, s.bold)
                        if (w + cw + chw > maxW && chunk.isNotEmpty()) { push(s, chunk.toString(), cw); endLine(); chunk = StringBuilder(); cw = 0f }
                        chunk.append(ch); cw += chw
                    }
                    if (chunk.isNotEmpty()) push(s, chunk.toString(), cw)
                } else push(s, tk, tw)
            }
        }
        if (cur.isNotEmpty() || lines.isEmpty()) endLine()
        return lines
    }

    private fun baseline(top: Float, size: Float) = top + size * (0.5f * (LH - 1f) + 0.98f)

    // ——— Атомы: неделимые куски ———

    private class Atom(
        val h: Float,
        val keepNext: Boolean = false,
        val action: String? = null,
        val answer: ((Float, Float) -> List<BookOp>)? = null,
        val draw: (Float, Float) -> List<BookOp>,
    )

    private sealed interface Item {
        class One(val atom: Atom) : Item
        /** Таблица: заголовок повторяется на каждой странице. */
        class Group(val header: Atom?, val rows: List<Atom>) : Item
        data object PageBreak : Item
        /** Дальше идут страницы только с ответами. */
        data object AnswersOnly : Item
    }

    private class Ctx(val w: Float, val s: Float, val ratio: Float, val contentH: Float, val lang: String, val live: BookLive = BookLive())

    private fun textAtom(parts: List<Seg>, size: Float, ctx: Ctx, width: Float = ctx.w, x0: Float = 0f, keepNext: Boolean = false, topPad: Float = 0f, botPad: Float = 0f): Atom {
        val lines = wrap(parts, size, width)
        val h = topPad + lines.size * size * LH + botPad
        return Atom(h, keepNext) { x, y -> lines.mapIndexed { i, l -> OpText(x + x0, baseline(y + topPad + i * size * LH, size), size, l.runs, width) } }
    }

    private fun linesAtoms(parts: List<Seg>, size: Float, ctx: Ctx, width: Float = ctx.w): List<Item> {
        val lines = wrap(parts, size, width)
        val total = lines.size * size * LH
        if (total <= ctx.contentH * 0.55f) return listOf(Item.One(Atom(total) { x, y -> lines.mapIndexed { i, l -> OpText(x, baseline(y + i * size * LH, size), size, l.runs, width) } }))
        // Длинный абзац: делим по строкам, лучше по концу предложения.
        return lines.mapIndexed { i, l -> Item.One(Atom(size * LH) { x, y -> listOf(OpText(x, baseline(y, size), size, l.runs, width)) }) }
    }

    private fun roleBg(kind: String) = when (kind) { "key" -> "panelKey"; "norm" -> "panelNorm"; "tip" -> "panelTip"; "warning" -> "panelWarn"; else -> "panel" }
    private fun roleBar(kind: String) = when (kind) { "key" -> "barKey"; "norm" -> "barNorm"; "tip" -> "barTip"; "warning" -> "barWarn"; else -> "barNote" }

    private fun items(b: BookBlock, ctx: Ctx, book: BookFile, ch: BookChapter, depth: Int = 0): List<Item> {
        val s = ctx.s
        return when (b) {
            is BHeading -> {
                val size = when (b.level) { 1 -> s * 1.9f; 2 -> s * 1.5f; else -> s * 1.25f }
                val role = if (b.level == 3) "ink" else "accent"
                listOf(Item.One(textAtom(segs(b.text, bold = true, role = role), size, ctx, keepNext = true, topPad = s * 0.45f, botPad = s * 0.1f)))
            }
            is BParagraph -> linesAtoms(segs(b.text), s, ctx)
            is BList -> b.items.mapIndexed { i, t ->
                val mark = if (b.ordered) "${i + 1}." else "•"
                val ind = max(BookMetrics.width("00.", s, true), s * 1.1f) + s * 0.25f
                val lines = wrap(segs(t), s, ctx.w - ind)
                if (lines.size * s * LH > ctx.contentH * 0.55f) {
                    // Пункт длиннее полстраницы (узкий экран): делим по строкам, значок — у первой.
                    return@mapIndexed lines.mapIndexed { k, l ->
                        Item.One(Atom(s * LH + (if (k == lines.lastIndex) s * 0.12f else 0f)) { x, y ->
                            (if (k == 0) listOf<BookOp>(OpText(x, baseline(y, s), s, listOf(OpRun(mark, true, role = "accent")), ind)) else emptyList()) +
                                OpText(x + ind, baseline(y, s), s, l.runs, ctx.w - ind)
                        })
                    }
                }
                listOf(Item.One(Atom(lines.size * s * LH + s * 0.12f) { x, y ->
                    listOf<BookOp>(OpText(x, baseline(y, s), s, listOf(OpRun(mark, true, role = "accent")), ind)) +
                        lines.mapIndexed { k, l -> OpText(x + ind, baseline(y + k * s * LH, s), s, l.runs, ctx.w - ind) }
                }))
            }.flatten()
            is BExamples -> examplesItems(b, ctx)
            is BCallout -> calloutItems(b, ctx, book, ch)
            is BTable -> tableItems(b, ctx)
            is BSteps -> b.items.mapIndexed { i, st ->
                val d = s * 1.7f
                val parts = (if (st.title.isNotEmpty()) segs(st.title, bold = true) + Seg("  ", false, false, false, "ink") else emptyList()) + segs(st.text)
                val lines = wrap(parts, s, ctx.w - d - s * 0.3f)
                Item.One(Atom(max(d, lines.size * s * LH) + s * 0.2f) { x, y ->
                    listOf<BookOp>(
                        OpRect(x, y + s * 0.05f, d, d, "accent", d / 2f),
                        OpText(x + d / 2f - BookMetrics.width("${i + 1}", s, true) / 2f, baseline(y + s * 0.05f + (d - s * LH) / 2f, s), s, listOf(OpRun("${i + 1}", true, role = "panel")), d),
                    ) + lines.mapIndexed { k, l -> OpText(x + d + s * 0.3f, baseline(y + k * s * LH, s), s, l.runs, ctx.w - d - s * 0.3f) }
                })
            }
            is BColumns -> columnsItems(b, ctx, book, ch, depth)
            is BExerciseRef -> ch.exercises.firstOrNull { it.id == b.ref }?.let { listOf(Item.PageBreak) + exerciseItems(it, ctx) + Item.PageBreak } ?: emptyList()
            is BQuizRef -> ch.quizzes.firstOrNull { it.id == b.ref }?.let { q ->
                val pad = s * 0.7f
                val title = wrap(segs("${BookTexts.quiz(ctx.lang)}: ${q.title}", bold = true), s * 1.1f, ctx.w - pad * 2)
                val sub = wrap(segs(BookTexts.questionsN(ctx.lang, q.questions.size), role = "muted"), s * 0.9f, ctx.w - pad * 2)
                val h = pad * 2 + title.size * s * 1.1f * LH + sub.size * s * 0.9f * LH
                listOf(Item.One(Atom(h, action = "quiz:${q.id}") { x, y ->
                    val ops = ArrayList<BookOp>()
                    ops += OpRect(x, y, ctx.w, h, "panelKey", s * 0.4f)
                    ops += OpRect(x, y, s * 0.28f, h, "barKey", s * 0.14f)
                    title.forEachIndexed { i, l -> ops += OpText(x + pad, baseline(y + pad + i * s * 1.1f * LH, s * 1.1f), s * 1.1f, l.runs, ctx.w - pad * 2) }
                    sub.forEachIndexed { i, l -> ops += OpText(x + pad, baseline(y + pad + title.size * s * 1.1f * LH + i * s * 0.9f * LH, s * 0.9f), s * 0.9f, l.runs, ctx.w - pad * 2) }
                    ops
                }))
            } ?: emptyList()
            is BInteractive -> if (b.fallback.isNotEmpty()) b.fallback.flatMap { items(it, ctx, book, ch, depth) }
            else items(BCallout("note", BookTexts.interactive(book.language), listOf(BParagraph(BookTexts.interactiveHint(book.language, b.name)))), ctx, book, ch, depth)
            is BScheme -> schemeItems(b, ctx, book, ch)
            is BDrill -> drillItems(b, ctx)
            is BImage, is BUnknown -> emptyList()
            BBreak -> listOf(Item.PageBreak)
        }
    }

    /** Схема-таблица в текущем состоянии на отдельной странице; страница несёт метку `scheme:<id>` (по ней пульт показывает кнопки). */
    private fun schemeItems(b: BScheme, ctx: Ctx, book: BookFile, ch: BookChapter): List<Item> {
        if (b.variants.isEmpty()) return b.fallback.flatMap { items(it, ctx, book, ch) }
        val st = ctx.live.scheme(b.id)
        val v = SchemeView.variantOf(b, st)
        val levels = SchemeView.levels(b, st)
        val open = SchemeView.rowsOpen(b, st, v)
        val out = ArrayList<Item>()
        out += Item.PageBreak
        out += Item.One(Atom(0f, action = "scheme:${b.id}") { _, _ -> emptyList() })
        val title = listOf(b.title, if (b.variants.size > 1) v.label else "").filter { it.isNotBlank() }.joinToString(" — ")
        if (title.isNotBlank()) out += Item.One(textAtom(segs(title, bold = true, role = "accent"), ctx.s * 1.3f, ctx, keepNext = true, botPad = ctx.s * 0.2f))
        if (open > 0) out += tableItems(BTable(head = v.head.map { SchemeView.cell(it, levels) }, rows = v.rows.take(open).map { r -> r.map { it.copy(text = SchemeView.cell(it.text, levels)) } }, keepTogether = true), ctx)
        if (b.note.isNotBlank()) out += Item.One(textAtom(segs(b.note, role = "muted", italic = true), ctx.s * 0.85f, ctx, topPad = ctx.s * 0.3f))
        out += Item.PageBreak
        return out
    }

    /** Упражнение у доски: пример, пройденные шаги с ответами, текущий вопрос и варианты; выбранный вариант окрашен. */
    private fun drillItems(b: BDrill, ctx: Ctx): List<Item> {
        val st = ctx.live.drill(b.id)
        val it = b.items.getOrNull(st.item) ?: return emptyList()
        val s = ctx.s
        val out = ArrayList<Item>()
        out += Item.PageBreak
        out += Item.One(Atom(0f, action = "drill:${b.id}") { _, _ -> emptyList() })
        if (b.title.isNotBlank()) out += Item.One(textAtom(segs(b.title, bold = true, role = "accent"), s * 1.1f, ctx, botPad = s * 0.2f))
        out += Item.One(textAtom(segs(it.w, bold = true), s * 1.3f, ctx, botPad = s * 0.3f))
        val step = it.steps.getOrNull(st.step)
        for (k in 0 until minOf(st.step, it.steps.size)) {
            val d = it.steps[k]
            out += Item.One(textAtom(segs(d.q + " — ", role = "muted") + segs(d.answer, bold = true, role = "ok"), s * 0.9f, ctx))
        }
        if (step != null) {
            out += Item.One(textAtom(segs(step.q, bold = true), s * 1.05f, ctx, topPad = s * 0.3f, botPad = s * 0.2f, keepNext = true))
            val picked = st.picked[st.step]
            step.options.forEachIndexed { i, o ->
                val role = when { picked == null -> "ink"; o == step.answer -> "ok"; o == picked -> "warn"; else -> "muted" }
                val mark = when { picked == null -> ""; o == step.answer -> "✓ "; o == picked -> "✗ "; else -> "" }
                out += Item.One(textAtom(segs(mark + o, bold = picked != null && (o == step.answer || o == picked), role = role), s, ctx, x0 = s * 0.5f, width = ctx.w - s * 0.5f))
            }
        } else if (it.why.isNotBlank()) out += Item.One(textAtom(segs(it.why, role = "muted", italic = true), s * 0.9f, ctx, topPad = s * 0.3f))
        out += Item.PageBreak
        return out
    }

    private fun examplesItems(b: BExamples, ctx: Ctx): List<Item> {
        val s = ctx.s
        val size = s * 1.12f
        val parts = b.items.map { segs(it, bold = true, role = "example") }
        val widths = parts.map { p -> p.sumOf { BookMetrics.width(it.text, size, true).toDouble() }.toFloat() }
        val gapX = s * 1.0f
        val cols = max(1, min(4, ((ctx.w + gapX) / ((widths.maxOrNull() ?: 0f) + gapX)).toInt())).coerceAtMost(parts.size.coerceAtLeast(1))
        val colW = (ctx.w - gapX * (cols - 1)) / cols
        val out = ArrayList<Item>()
        if (b.title.isNotEmpty()) out += Item.One(textAtom(segs(b.title, role = "muted"), s * 0.9f, ctx, keepNext = true))
        val rows = parts.chunked(cols)
        val rowH = size * LH + s * 0.2f
        // Все примеры — одним куском, если помещаются на страницу; иначе по строкам.
        val all = Atom(rows.size * rowH) { x, y ->
            rows.flatMapIndexed { r, row -> row.mapIndexed { c, p ->
                val lines = wrap(p, size, colW)
                OpText(x + c * (colW + gapX), baseline(y + r * rowH, size), size, lines.first().runs, colW)
            } }
        }
        if (all.h <= ctx.contentH * 0.8f) out += Item.One(all)
        else rows.forEachIndexed { r, row -> out += Item.One(Atom(rowH) { x, y -> row.mapIndexed { c, p -> OpText(x + c * (colW + gapX), baseline(y, size), size, wrap(p, size, colW).first().runs, colW) } }) }
        return out
    }

    private fun stackOf(list: List<Item>, gap: Float): Triple<Float, (Float, Float) -> List<BookOp>, List<Item>> {
        val atoms = list.filterIsInstance<Item.One>().map { it.atom }
        val h = atoms.sumOf { it.h.toDouble() }.toFloat() + gap * max(0, atoms.size - 1)
        return Triple(h, { x, y -> var yy = y; atoms.flatMap { a -> a.draw(x, yy).also { yy += a.h + gap } } }, list)
    }

    private fun calloutItems(b: BCallout, ctx: Ctx, book: BookFile, ch: BookChapter): List<Item> {
        val s = ctx.s
        val pad = s * 0.65f
        val barW = s * 0.26f
        val innerW = ctx.w - pad * 2 - barW
        val inner = Ctx(innerW, s * 0.96f, ctx.ratio, ctx.contentH, ctx.lang, ctx.live)
        val innerItems = b.blocks.flatMap { items(it, inner, book, ch, 1) }
        val title = if (b.title.isNotEmpty()) wrap(segs(b.title, bold = true, role = "accent"), s * 0.9f, innerW) else emptyList()
        val titleH = title.size * s * 0.9f * LH + (if (title.isNotEmpty()) s * 0.15f else 0f)
        val gap = s * 0.25f
        val stack = stackOf(innerItems, gap)
        val total = pad * 2 + titleH + stack.first
        fun frame(h: Float, x: Float, y: Float) = listOf<BookOp>(OpRect(x, y, ctx.w, h, roleBg(b.kind), s * 0.4f), OpRect(x, y, barW, h, roleBar(b.kind), barW / 2f))
        if (total <= ctx.contentH * 0.92f) return listOf(Item.One(Atom(total + s * 0.2f) { x, y ->
            val ops = ArrayList<BookOp>(frame(total, x, y))
            title.forEachIndexed { i, l -> ops += OpText(x + barW + pad, baseline(y + pad + i * s * 0.9f * LH, s * 0.9f), s * 0.9f, l.runs, innerW) }
            ops += stack.second(x + barW + pad, y + pad + titleH)
            ops
        }))
        // Врезка длиннее страницы: делим по внутренним блокам, каждый кусок — в своей рамке.
        val out = ArrayList<Item>()
        innerItems.filterIsInstance<Item.One>().forEachIndexed { i, one ->
            val a = one.atom
            val th = if (i == 0) titleH else 0f
            val h = pad + th + a.h + pad * 0.5f
            out += Item.One(Atom(h + s * 0.15f, a.keepNext) { x, y ->
                val ops = ArrayList<BookOp>(frame(h, x, y))
                if (i == 0) title.forEachIndexed { k, l -> ops += OpText(x + barW + pad, baseline(y + pad + k * s * 0.9f * LH, s * 0.9f), s * 0.9f, l.runs, innerW) }
                ops += a.draw(x + barW + pad, y + pad + th)
                ops
            })
        }
        return out
    }

    private fun columnsItems(b: BColumns, ctx: Ctx, book: BookFile, ch: BookChapter, depth: Int): List<Item> {
        val n = b.cols.size
        if (ctx.ratio < 1.2f || n < 2) return b.cols.flatMap { c -> c.blocks.flatMap { items(it, ctx, book, ch, depth + 1) } }
        val gap = ctx.s * 1.2f
        val colW = (ctx.w - gap * (n - 1)) / n
        val inner = Ctx(colW, ctx.s * 0.94f, ctx.ratio, ctx.contentH, ctx.lang, ctx.live)
        val stacks = b.cols.map { c ->
            val head = if (c.title.isNotEmpty()) listOf<Item>(Item.One(textAtom(segs(c.title, bold = true, role = "accent"), ctx.s, inner))) else emptyList()
            stackOf(head + c.blocks.flatMap { items(it, inner, book, ch, depth + 1) }, ctx.s * 0.25f)
        }
        val h = stacks.maxOf { it.first }
        if (h > ctx.contentH * 0.95f) return b.cols.flatMap { c -> c.blocks.flatMap { items(it, ctx, book, ch, depth + 1) } }
        return listOf(Item.One(Atom(h + ctx.s * 0.2f) { x, y -> stacks.flatMapIndexed { i, st -> st.second(x + i * (colW + gap), y) } }))
    }

    // ——— Таблицы ———

    private fun tableItems(b: BTable, ctx: Ctx): List<Item> {
        val rowsText = b.rows.map { r -> r.map { it.text } }
        val cols = if (b.head.isNotEmpty()) b.head.size else b.rows.maxOfOrNull { r -> r.sumOf { it.colspan } } ?: 1
        val cards = b.mode == "cards" || ctx.ratio < 0.9f
        if (!cards) {
            var size = ctx.s * 0.9f
            while (true) {
                val t = layoutTable(b, cols, size, ctx)
                if (t != null || size <= ctx.s * 0.62f) { if (t != null) return t; break }
                size *= 0.94f
            }
        }
        return cardsItems(b, rowsText, ctx)
    }

    /** Раскладка таблицы кеглем [size]; null — минимальные ширины столбцов не влезают в страницу. */
    private fun layoutTable(b: BTable, cols: Int, size: Float, ctx: Ctx): List<Item>? {
        val pad = size * 0.45f
        fun natural(t: String, bold: Boolean) = segs(t, bold = bold).sumOf { BookMetrics.width(it.text, size, it.bold || bold).toDouble() }.toFloat()
        fun longest(t: String, bold: Boolean) = segs(t, bold = bold).flatMap { sg -> sg.text.split(Regex("\\s+")).map { BookMetrics.width(it, size, sg.bold || bold) } }.maxOrNull() ?: 0f
        val minW = FloatArray(cols); val natW = FloatArray(cols)
        fun scan(cells: List<BookCell>, bold: Boolean) {
            var c = 0
            for (cell in cells) {
                if (c >= cols) break
                if (cell.colspan == 1) { minW[c] = max(minW[c], longest(cell.text, bold) + pad * 2); natW[c] = max(natW[c], natural(cell.text, bold) + pad * 2) }
                c += cell.colspan
            }
        }
        if (b.head.isNotEmpty()) scan(b.head.map { BookCell(it) }, true)
        b.rows.forEach { scan(it, false) }
        if (minW.sum() > ctx.w) return null
        val widths = FloatArray(cols) { minW[it] }
        var extra = ctx.w - minW.sum()
        val want = FloatArray(cols) { max(0f, natW[it] - minW[it]) }
        val wantSum = want.sum()
        if (wantSum > 0f) for (i in 0 until cols) widths[i] += min(want[i], extra * want[i] / wantSum).let { if (extra >= wantSum) want[i] else it }
        // Остаток поровну между столбцами — таблица занимает всю ширину.
        val left = ctx.w - widths.sum()
        if (left > 0f) for (i in 0 until cols) widths[i] += left / cols
        val xs = FloatArray(cols + 1); for (i in 0 until cols) xs[i + 1] = xs[i] + widths[i]

        class Cell(val x: Float, val w: Float, val lines: List<Line>)
        fun rowOf(cells: List<BookCell>, bold: Boolean, role: String): Pair<Float, List<Cell>> {
            var c = 0
            val out = ArrayList<Cell>()
            var h = 0f
            for (cell in cells) {
                if (c >= cols) break
                val w = xs[min(cols, c + cell.colspan)] - xs[c]
                val lines = wrap(segs(cell.text, bold = bold, role = role), size, w - pad * 2)
                h = max(h, lines.size * size * LH)
                out += Cell(xs[c], w, lines)
                c += cell.colspan
            }
            return (h + pad * 1.1f) to out
        }
        fun atomOf(h: Float, cells: List<Cell>, bg: String?, striped: Boolean): Atom = Atom(h) { x, y ->
            val ops = ArrayList<BookOp>()
            if (bg != null) ops += OpRect(x, y, ctx.w, h, bg)
            ops += OpLine(x, y + h, x + ctx.w, y + h, 1.2f, "line")
            cells.forEach { cell -> cell.lines.forEachIndexed { i, l -> ops += OpText(x + cell.x + pad, baseline(y + pad * 0.55f + i * size * LH, size), size, l.runs, cell.w - pad * 2) } }
            ops
        }
        val header = if (b.head.isNotEmpty()) rowOf(b.head.map { BookCell(it) }, true, "ink").let { (h, cells) -> atomOf(h, cells, "head", false) } else null
        val rows = b.rows.mapIndexed { i, r -> rowOf(r, false, "ink").let { (h, cells) -> atomOf(h, cells, if (i % 2 == 1) "stripe" else null, i % 2 == 1) } }
        val out = ArrayList<Item>()
        if (b.caption.isNotEmpty()) out += Item.One(textAtom(segs(b.caption, role = "muted"), size * 0.95f, ctx, keepNext = true))
        // Таблица, которая помещается на страницу, не делится: она целиком переходит на следующую (одна строка отдельно — хуже, чем пустое место).
        val total = (header?.h ?: 0f) + rows.sumOf { it.h.toDouble() }.toFloat()
        if (total <= ctx.contentH * 0.94f) out += Item.One(Atom(total + size * 0.3f) { x, y ->
            var yy = y
            (listOfNotNull(header) + rows).flatMap { a -> a.draw(x, yy).also { yy += a.h } }
        }) else out += Item.Group(header, rows)
        return out
    }

    /** Узкий экран: строка таблицы — карточка «заголовок — значение». */
    private fun cardsItems(b: BTable, rows: List<List<String>>, ctx: Ctx): List<Item> {
        val s = ctx.s * 0.92f
        val pad = s * 0.55f
        val innerW = ctx.w - pad * 2
        return rows.mapIndexed { r, cells ->
            val title = wrap(segs(cells.firstOrNull().orEmpty(), bold = true, role = "accent"), s * 1.05f, innerW)
            val lines = cells.drop(1).mapIndexedNotNull { k, t ->
                if (t.isBlank()) null else wrap((if (b.head.size > k + 1) segs(b.head[k + 1] + ": ", role = "muted") else emptyList()) + segs(t), s, innerW)
            }
            val h = pad * 2 + title.size * s * 1.05f * LH + lines.sumOf { it.size * s * LH.toDouble() }.toFloat()
            Item.One(Atom(h + s * 0.25f) { x, y ->
                val ops = ArrayList<BookOp>()
                ops += OpRect(x, y, ctx.w, h, "panel", s * 0.35f)
                var yy = y + pad
                title.forEach { l -> ops += OpText(x + pad, baseline(yy, s * 1.05f), s * 1.05f, l.runs, innerW); yy += s * 1.05f * LH }
                lines.forEach { ls -> ls.forEach { l -> ops += OpText(x + pad, baseline(yy, s), s, l.runs, innerW); yy += s * LH } }
                ops
            })
        }
    }

    // ——— Упражнения ———

    private fun exerciseItems(ex: BookExercise, ctx: Ctx): List<Item> {
        val s = ctx.s
        val lang = ctx.lang
        val out = ArrayList<Item>()
        out += Item.One(textAtom(segs("${BookTexts.exercise(lang)}${if (ex.number > 0) " " + ex.number else ""}", bold = true, role = "accent"), s * 1.3f, ctx, keepNext = true))
        out += Item.One(textAtom(segs(BookTexts.difficulty(lang, ex.stars), role = "muted"), s * 0.8f, ctx, keepNext = true, botPad = s * 0.1f))
        out += linesAtoms(segs(ex.task), s, ctx)
        if (ex.sample.isNotEmpty()) out += linesAtoms(segs("${BookTexts.sample(lang)}: ${ex.sample}", italic = true, role = "muted"), s * 0.88f, ctx)
        val size = s * 0.95f
        if (ex.items.isNotEmpty()) {
            val hasAns = ex.answers.size == ex.items.size
            val textW = if (hasAns) ctx.w * 0.58f else ctx.w
            val ansX = ctx.w * 0.62f
            val ansW = ctx.w - ansX
            val numW = BookMetrics.width("00.", size, true) + size * 0.2f
            ex.items.forEachIndexed { i, t ->
                val lines = wrap(segs(t), size, textW - numW)
                val ans = if (hasAns) wrap(segs(ex.answers[i], bold = true, role = "ok"), size, ansW) else emptyList()
                val h = max(lines.size, ans.size) * size * LH + size * 0.22f
                out += Item.One(Atom(h, answer = if (hasAns) ({ x, y -> ans.mapIndexed { k, l -> OpText(x + ansX, baseline(y + k * size * LH, size), size, l.runs, ansW) } }) else null) { x, y ->
                    listOf<BookOp>(OpText(x, baseline(y, size), size, listOf(OpRun("${i + 1}.", true, role = "accent")), numW)) +
                        lines.mapIndexed { k, l -> OpText(x + numW, baseline(y + k * size * LH, size), size, l.runs, textW - numW) }
                })
            }
            if (!hasAns && ex.key.isNotBlank()) { out += Item.AnswersOnly; out += answersPage(ex.key, ctx) }
        } else {
            ex.text.split(Regex("\n\\s*\n|\n")).map { it.trim() }.filter { it.isNotEmpty() }.forEach { out += linesAtoms(segs(it), size, ctx) }
            if (ex.key.isNotBlank()) { out += Item.AnswersOnly; out += answersPage(ex.key, ctx) }
        }
        return out
    }

    private fun answersPage(key: String, ctx: Ctx): List<Item> =
        listOf<Item>(Item.One(textAtom(segs(BookTexts.answers(ctx.lang), bold = true, role = "ok"), ctx.s * 1.2f, ctx, keepNext = true))) +
            key.split(Regex("\n\\s*\n|\n")).map { it.trim() }.filter { it.isNotEmpty() }.flatMap { linesAtoms(segs(it), ctx.s * 0.95f, ctx) }

    // ——— Страницы ———

    private class Packer(val profile: BookProfile, val lessonTitle: String) {
        val w = profile.width
        val mx = max(40f, w * 0.055f)
        val top = 70f
        val fullBottom = H - 86f
        /** Нижняя граница текущего отрывка: ниже полной, когда страницы выравниваются по заполнению. */
        var bottom = fullBottom
        val pages = ArrayList<BookPage>()
        var ops = ArrayList<BookOp>(); var aops = ArrayList<BookOp>()
        var y = top; var action: String? = null; var answersOnly = false; var hasContent = false; var gap = 0f

        fun newPage() {
            if (hasContent) pages.add(BookPage(ops, if (aops.size != ops.size || aops != ops) aops else emptyList(), answersOnly, action, titleOf(ops)))
            ops = ArrayList(); aops = ArrayList(); y = top; action = null; hasContent = false
        }

        fun place(a: Atom) {
            val o = a.draw(mx, y)
            ops += o
            aops += a.answer?.let { o + it(mx, y) } ?: o
            if (a.action != null) action = a.action
            y += a.h + gap
            hasContent = true
        }

        fun fits(h: Float) = y + h <= bottom || !hasContent

        private fun titleOf(list: List<BookOp>): String =
            list.filterIsInstance<OpText>().firstOrNull { it.runs.any { r -> r.text.isNotBlank() } }?.runs?.joinToString("") { it.text }?.trim()?.take(60).orEmpty()
    }

    /**
     * Страницы выравниваются по заполнению: отрывок между принудительными разрывами сначала раскладывается как обычно (сколько получилось
     * страниц), потом заново с самой высокой границей, при которой страниц столько же. Выходит ровно, а не «страница полная, потом три строки».
     */
    private fun flow(list: List<Item>, pk: Packer) {
        var from = 0
        fun run(to: Int) {
            val seg = list.subList(from, to)
            if (seg.isEmpty()) return
            fun trial(bottom: Float): Int {
                val t = Packer(pk.profile, "").also { it.gap = pk.gap; it.bottom = bottom }
                flowItems(seg, t)
                return t.pages.size + if (t.hasContent) 1 else 0
            }
            val n = trial(pk.fullBottom)
            if (n >= 2) {
                var lo = pk.top + 120f; var hi = pk.fullBottom
                repeat(9) { val mid = (lo + hi) / 2f; if (trial(mid) <= n) hi = mid else lo = mid }
                pk.bottom = hi
            }
            flowItems(seg, pk)
            pk.bottom = pk.fullBottom
        }
        list.forEachIndexed { idx, it ->
            if (it === Item.PageBreak || it === Item.AnswersOnly) { run(idx); pk.newPage(); if (it === Item.AnswersOnly) pk.answersOnly = true; from = idx + 1 }
        }
        run(list.size)
    }

    private fun flowItems(list: List<Item>, pk: Packer) {
        var i = 0
        while (i < list.size) {
            when (val it = list[i]) {
                is Item.One -> {
                    val a = it.atom
                    var need = a.h
                    if (a.keepNext) { val nx = list.getOrNull(i + 1); need += pk.gap + when (nx) { is Item.One -> nx.atom.h; is Item.Group -> (nx.header?.h ?: 0f) + (nx.rows.firstOrNull()?.h ?: 0f); else -> 0f } }
                    if (!pk.fits(min(need, bottomLimit(pk)))) pk.newPage()
                    pk.place(a)
                }
                is Item.Group -> {
                    var headerOnPage = false
                    for (row in it.rows) {
                        val need = (if (headerOnPage) 0f else (it.header?.h ?: 0f)) + row.h
                        if (!pk.fits(need)) { pk.newPage(); headerOnPage = false }
                        if (!headerOnPage) { it.header?.let(pk::place); headerOnPage = true }
                        pk.place(row)
                    }
                    pk.y += 0f
                }
                Item.PageBreak -> pk.newPage()
                Item.AnswersOnly -> { pk.newPage(); pk.answersOnly = true }
            }
            i++
        }
    }

    private fun bottomLimit(pk: Packer) = pk.bottom - pk.top

    private fun finish(pk: Packer, title: String, profile: BookProfile): List<BookPage> {
        pk.newPage()
        val n = pk.pages.size
        return pk.pages.mapIndexed { i, p ->
            val footer = listOf<BookOp>(
                OpText(pk.mx, H - 34f, 20f, listOf(OpRun(title.take(80), role = "muted")), pk.w * 0.7f),
                OpText(pk.w - pk.mx - BookMetrics.width("${i + 1} / $n", 20f), H - 34f, 20f, listOf(OpRun("${i + 1} / $n", role = "muted")), BookMetrics.width("${i + 1} / $n", 20f) + 2f),
            )
            p.copy(ops = p.ops + footer, answerOps = if (p.answerOps.isEmpty()) emptyList() else p.answerOps + footer)
        }
    }

    private fun contextOf(profile: BookProfile, lang: String): Ctx {
        val mx = max(40f, profile.width * 0.055f)
        // На узкой странице (портрет, телефон) кегль меньше: иначе в строке остаётся десяток знаков.
        return Ctx(profile.width - mx * 2, profile.base * min(1f, kotlin.math.sqrt(profile.ratio)), profile.ratio, H - 70f - 86f, lang, profile.live)
    }

    private fun titlePage(book: BookFile, ch: BookChapter, lesson: BookLesson, profile: BookProfile, ctx: Ctx): BookPage {
        val mx = max(40f, profile.width * 0.055f)
        var k = min(1f, kotlin.math.sqrt(profile.ratio))
        // Длинное название на узком экране: кегль уменьшается, пока всё не поместится.
        while (true) {
            val s = profile.base * k
            val kick = wrap(segs(listOf(ch.kicker, ch.title).filter { it.isNotBlank() }.joinToString(" · "), role = "accent", bold = true), s * 0.95f, ctx.w)
            val title = wrap(segs(lesson.title, bold = true), s * 2.1f, ctx.w)
            val summ = if (lesson.summary.isNotBlank()) wrap(segs(lesson.summary, role = "muted", italic = true), s * 0.95f, ctx.w) else emptyList()
            val total = kick.size * s * 0.95f * LH + s * 0.5f + title.size * s * 2.1f * LH + (if (summ.isNotEmpty()) s * 0.6f + summ.size * s * 0.95f * LH else 0f)
            if (total > H - 200f && k > 0.4f) { k *= 0.92f; continue }
            var y = max(60f, (H - total) / 2f - 20f)
            val ops = ArrayList<BookOp>()
            kick.forEach { l -> ops += OpText(mx, baseline(y, s * 0.95f), s * 0.95f, l.runs, ctx.w); y += s * 0.95f * LH }
            y += s * 0.5f
            title.forEach { l -> ops += OpText(mx, baseline(y, s * 2.1f), s * 2.1f, l.runs, ctx.w); y += s * 2.1f * LH }
            if (summ.isNotEmpty()) { y += s * 0.6f; summ.forEach { l -> ops += OpText(mx, baseline(y, s * 0.95f), s * 0.95f, l.runs, ctx.w); y += s * 0.95f * LH } }
            return BookPage(ops, title = lesson.title)
        }
    }

    // ——— Публичное ———

    /** Страницы урока: титульная, затем выбранные части (по умолчанию полная теория). */
    fun lesson(book: BookFile, ch: BookChapter, lesson: BookLesson, kinds: Set<String> = setOf(BookKinds.FULL), profile: BookProfile = BookProfile()): List<BookPage> {
        val ctx = contextOf(profile, book.language)
        val pk = Packer(profile, lesson.title).also { it.gap = profile.base * 0.5f }
        val list = ArrayList<Item>()
        for (kind in listOf(BookKinds.FULL, BookKinds.LITE, BookKinds.DEEP, BookKinds.EASY, BookKinds.FIX)) {
            if (kind !in kinds) continue
            for (sec in lesson.sections.filter { it.kind == kind }) {
                val label = sec.title.ifBlank { BookTexts.kind(book.language, kind) }
                if (kind != BookKinds.FULL || sec.title.isNotBlank()) { list += Item.PageBreak; list += Item.One(textAtom(segs(label, bold = true, role = "accent"), profile.base * 1.6f, ctx, keepNext = true)) }
                sec.blocks.forEach { list += items(it, ctx, book, ch) }
            }
        }
        flow(list, pk)
        return listOf(titlePage(book, ch, lesson, profile, ctx)).let { first -> first + finish(pk, lesson.title, profile) }.let { all ->
            // Номера «n / N» считаются без титульной страницы: у неё подписи нет.
            all
        }
    }

    /** Упражнения урока (или главы целиком, если [lessonId] пусто). Ответы — в [BookPage.answerOps]. */
    fun exercises(book: BookFile, ch: BookChapter, lessonId: String?, profile: BookProfile = BookProfile()): List<BookPage> {
        val ctx = contextOf(profile, book.language)
        val pk = Packer(profile, BookTexts.exercise(book.language)).also { it.gap = profile.base * 0.45f }
        val list = ArrayList<Item>()
        ch.exercises.filter { lessonId == null || it.lesson == lessonId }.forEach { list += Item.PageBreak; list += exerciseItems(it, ctx) }
        flow(list, pk)
        return finish(pk, BookTexts.exercise(book.language), profile)
    }

    /** Условное число страниц при данных размерах (для тестов и подсказок). */
    fun countPages(book: BookFile, ch: BookChapter, lesson: BookLesson, profile: BookProfile) = lesson(book, ch, lesson, profile = profile).size
}
