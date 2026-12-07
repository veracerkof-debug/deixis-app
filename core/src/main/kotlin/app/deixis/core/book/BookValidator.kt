package app.deixis.core.book

import app.deixis.core.DeixisJson
import app.deixis.core.quiz.IssueLevel
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizIssue
import app.deixis.core.quiz.QuizValidator
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.Serializable
import java.util.Base64

/** Блок типа, которого эта версия не знает (файл новее программы): читается, на слайдах пропускается, проверка предупреждает. */
@Serializable
data class BUnknown(val ignored: Boolean = true) : BookBlock

/** Json для книг: как [DeixisJson], но неизвестный тип блока не роняет разбор файла. */
val BookJson = Json(DeixisJson) {
    serializersModule = SerializersModule { polymorphicDefaultDeserializer(BookBlock::class) { _ -> BUnknown.serializer() } }
}

data class BookReport(val book: BookFile?, val issues: List<QuizIssue>) {
    val errors get() = issues.filter { it.level == IssueLevel.ERROR }
    val warnings get() = issues.filter { it.level == IssueLevel.WARNING }
    val ok get() = book != null
}

/**
 * Проверка файла книги: структура, ссылки, разметка внутри строк, размеры. Ошибки (файл не открывается) и предупреждения
 * (открывается). Каждое замечание — код и путь вида `chapters[0].lessons[2].sections[0].blocks[5].text`.
 */
object BookValidator {
    const val MAX_FILE_BYTES = 96L * 1024 * 1024
    const val MAX_ASSET_BYTES = 4 * 1024 * 1024
    const val MAX_PARAGRAPH = 12_000
    const val MAX_LINE = 3_000
    const val MAX_BLOCKS_IN_SECTION = 2_000
    const val MAX_SCHEME_VARIANTS = 12
    const val MAX_SCHEME_ROWS = 10
    const val MAX_SCHEME_COLS = 6
    const val MAX_SCHEME_LAYERS = 4
    const val MAX_DRILL_ITEMS = 12
    const val MAX_DRILL_STEPS = 5
    const val MAX_DRILL_OPTIONS = 5
    val CALLOUT_KINDS = setOf("key", "norm", "tip", "rule", "warning", "exception", "note")
    private val ID = Regex("[A-Za-z0-9_.-]{1,64}")
    private val FILE_KEYS = setOf("format", "version", "id", "title", "subtitle", "language", "credits", "license", "parts", "chapters", "glossary", "assets")

    fun validate(text: String): BookReport {
        val issues = mutableListOf<QuizIssue>()
        fun err(code: String, path: String, msg: String) { issues += QuizIssue(IssueLevel.ERROR, code, path, msg) }
        fun warn(code: String, path: String, msg: String) { issues += QuizIssue(IssueLevel.WARNING, code, path, msg) }

        if (text.toByteArray().size > MAX_FILE_BYTES) { err("file_too_big", "", "Файл больше ${MAX_FILE_BYTES / 1024 / 1024} МБ"); return BookReport(null, issues) }
        val root = try { BookJson.parseToJsonElement(text).jsonObject } catch (e: Exception) {
            err("bad_json", "", "Это не JSON или корень не объект: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}"); return BookReport(null, issues)
        }
        for (k in root.keys) if (k !in FILE_KEYS) warn("unknown_key", k, "Поле «$k» неизвестно и будет пропущено — возможно, опечатка")
        val book = try { BookJson.decodeFromJsonElement(BookFile.serializer(), root) } catch (e: SerializationException) {
            err("bad_structure", "", "Не хватает обязательного поля или тип поля неверный: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}"); return BookReport(null, issues)
        } catch (e: IllegalArgumentException) {
            err("bad_structure", "", "Структура файла неверна: ${e.message?.lineSequence()?.firstOrNull().orEmpty()}"); return BookReport(null, issues)
        }

        if (book.format != BookFile.FORMAT) err("wrong_format", "format", "Поле format должно быть \"${BookFile.FORMAT}\"")
        if (book.version > BookFile.VERSION) err("newer_version", "version", "Файл версии ${book.version}, эта программа понимает до ${BookFile.VERSION}")
        else if (book.version < 1) err("bad_version", "version", "Версия должна быть 1 или больше")
        if (!ID.matches(book.id)) err("bad_id", "id", "id книги: латиница, цифры, «_», «-», «.», до 64 знаков")
        if (book.title.isBlank()) err("empty_title", "title", "Нет названия")
        if (book.chapters.isEmpty()) err("no_chapters", "chapters", "В книге нет ни одной главы")

        val chapterIds = HashSet<String>(); val lessonIds = HashSet<String>(); val exerciseIds = HashSet<String>(); val quizIds = HashSet<String>()
        book.chapters.forEachIndexed { ci, ch ->
            val cp = "chapters[$ci]"
            if (!ID.matches(ch.id)) err("bad_id", "$cp.id", "id главы: латиница, цифры, «_», «-», «.», до 64 знаков")
            else if (!chapterIds.add(ch.id)) err("duplicate_id", "$cp.id", "id «${ch.id}» уже занят другой главой")
            if (ch.title.isBlank()) err("empty_title", "$cp.title", "У главы нет названия")
            if (ch.lessons.isEmpty()) err("no_lessons", "$cp.lessons", "В главе нет уроков")
            ch.lessons.forEachIndexed { li, l ->
                if (!ID.matches(l.id)) err("bad_id", "$cp.lessons[$li].id", "id урока: латиница, цифры, «_», «-», «.», до 64 знаков")
                else if (!lessonIds.add(l.id)) err("duplicate_id", "$cp.lessons[$li].id", "id «${l.id}» уже занят другим уроком")
            }
            ch.exercises.forEachIndexed { ei, e -> if (!ID.matches(e.id) || !exerciseIds.add("${ch.id}/${e.id}")) err("duplicate_id", "$cp.exercises[$ei].id", "id упражнения «${e.id}» неверен или повторяется в главе") }
            ch.quizzes.forEachIndexed { qi, q -> if (!ID.matches(q.id) || !quizIds.add("${ch.id}/${q.id}")) err("duplicate_id", "$cp.quizzes[$qi].id", "id набора «${q.id}» неверен или повторяется в главе") }
        }
        val known = chapterIds + lessonIds

        // Разделы и ссылки на главы.
        book.parts.forEachIndexed { pi, p -> p.chapters.forEach { if (it !in chapterIds) err("missing_chapter", "parts[$pi].chapters", "Главы «$it» нет в книге") } }

        // Картинки.
        var assetsTotal = 0L
        for ((id, a) in book.assets) {
            if (a.mime !in QuizValidator.IMAGE_TYPES) { err("bad_mime", "assets.$id.mime", "Тип картинки ${a.mime} не поддерживается (png, jpeg, webp, gif)"); continue }
            val size = try { Base64.getDecoder().decode(a.data).size } catch (e: IllegalArgumentException) { err("bad_base64", "assets.$id.data", "Данные картинки — не base64"); continue }
            if (size > MAX_ASSET_BYTES) err("asset_too_big", "assets.$id", "Картинка больше ${MAX_ASSET_BYTES / 1024 / 1024} МБ")
            assetsTotal += size
        }
        if (assetsTotal > MAX_FILE_BYTES) err("assets_too_big", "assets", "Картинки в сумме больше ${MAX_FILE_BYTES / 1024 / 1024} МБ")

        fun markup(s: String, path: String, limit: Int = MAX_LINE) {
            if (s.length > limit) err("text_too_long", path, "Текст длиннее $limit знаков")
            val r = BookInline.parse(s)
            if (r.error != null) { err("bad_markup", path, "Разметка: ${r.error}"); return }
            for (run in r.runs) when (run.kind) {
                RunKind.TERM -> if (run.ref !in book.glossary) warn("unknown_term", path, "Термина «${run.ref}» нет в glossary")
                RunKind.GO -> if (run.ref !in known) warn("unknown_ref", path, "Урока или главы «${run.ref}» нет в книге")
                else -> {}
            }
        }

        fun blocks(list: List<BookBlock>, path: String, chapter: BookChapter, depth: Int) {
            list.forEachIndexed { i, b ->
                val p = "$path[$i]"
                when (b) {
                    is BHeading -> { if (b.level !in 1..3) err("bad_level", "$p.level", "Уровень заголовка — от 1 до 3"); if (b.text.isBlank()) err("empty_text", "$p.text", "Пустой заголовок") else markup(b.text, "$p.text") }
                    is BParagraph -> if (b.text.isBlank()) err("empty_text", "$p.text", "Пустой абзац") else markup(b.text, "$p.text", MAX_PARAGRAPH)
                    is BList -> { if (b.items.isEmpty()) err("empty_list", "$p.items", "В списке нет пунктов"); b.items.forEachIndexed { k, t -> markup(t, "$p.items[$k]", MAX_PARAGRAPH) } }
                    is BCallout -> {
                        if (depth > 0) err("nested_callout", p, "Врезка внутри врезки не допускается")
                        if (b.kind !in CALLOUT_KINDS) warn("unknown_kind", "$p.kind", "Вид врезки «${b.kind}» неизвестен (есть ${CALLOUT_KINDS.joinToString()}), будет «note»")
                        if (b.blocks.isEmpty()) err("empty_callout", "$p.blocks", "Врезка пуста")
                        if (b.title.isNotEmpty()) markup(b.title, "$p.title")
                        blocks(b.blocks, "$p.blocks", chapter, depth + 1)
                    }
                    is BExamples -> { if (b.items.isEmpty()) err("empty_list", "$p.items", "Нет примеров"); b.items.forEachIndexed { k, t -> markup(t, "$p.items[$k]") } }
                    is BTable -> {
                        if (b.rows.isEmpty()) err("empty_table", "$p.rows", "В таблице нет строк")
                        if (b.mode != "table" && b.mode != "cards") err("bad_mode", "$p.mode", "mode: \"table\" или \"cards\"")
                        val cols = if (b.head.isNotEmpty()) b.head.size else b.rows.maxOfOrNull { r -> r.sumOf { it.colspan } } ?: 0
                        b.head.forEachIndexed { k, t -> markup(t, "$p.head[$k]") }
                        b.rows.forEachIndexed { r, row ->
                            val span = row.sumOf { it.colspan }
                            // Ячейки, занятые rowspan сверху, в строке не пишутся: строка может быть короче, но не длиннее.
                            if (span > cols) err("bad_table", "$p.rows[$r]", "В строке ячеек больше, чем столбцов ($span > $cols)")
                            row.forEachIndexed { k, c -> markup(c.text, "$p.rows[$r][$k]"); if (c.colspan < 1 || c.rowspan < 1) err("bad_table", "$p.rows[$r][$k]", "colspan и rowspan — от 1") }
                        }
                        if (b.caption.isNotEmpty()) markup(b.caption, "$p.caption")
                    }
                    is BSteps -> { if (b.items.isEmpty()) err("empty_list", "$p.items", "Нет шагов"); b.items.forEachIndexed { k, s -> markup(s.text, "$p.items[$k].text", MAX_PARAGRAPH); if (s.title.isNotEmpty()) markup(s.title, "$p.items[$k].title") } }
                    is BColumns -> {
                        if (b.cols.size !in 2..3) err("bad_columns", "$p.cols", "Колонок две или три")
                        if (depth > 0) err("nested_callout", p, "Колонки внутри врезки не допускаются")
                        b.cols.forEachIndexed { k, c -> blocks(c.blocks, "$p.cols[$k].blocks", chapter, depth + 1) }
                    }
                    is BExerciseRef -> if (chapter.exercises.none { it.id == b.ref }) err("missing_exercise", "$p.ref", "Упражнения «${b.ref}» нет в этой главе")
                    is BQuizRef -> if (chapter.quizzes.none { it.id == b.ref }) err("missing_quiz", "$p.ref", "Набора вопросов «${b.ref}» нет в этой главе")
                    is BImage -> if (b.asset !in book.assets) err("missing_asset", "$p.asset", "Картинки «${b.asset}» нет в assets")
                    is BInteractive -> { if (b.name.isBlank()) err("empty_text", "$p.name", "У интерактивной схемы нет имени"); blocks(b.fallback, "$p.fallback", chapter, depth) }
                    is BScheme -> {
                        if (b.id.isBlank() || b.id.length > 64) err("bad_id", "$p.id", "id схемы пуст или длиннее 64 знаков")
                        if (b.variants.isEmpty()) err("empty_table", "$p.variants", "У схемы нет вариантов")
                        if (b.variants.size > MAX_SCHEME_VARIANTS) err("scheme_too_big", "$p.variants", "Вариантов больше $MAX_SCHEME_VARIANTS")
                        if (b.variants.map { it.id }.toSet().size != b.variants.size) err("duplicate_id", "$p.variants", "Повторяется id варианта")
                        if (b.layers.size > MAX_SCHEME_LAYERS) err("scheme_too_big", "$p.layers", "Слоёв больше $MAX_SCHEME_LAYERS")
                        if (b.layers.any { it.level !in 1..3 }) err("bad_level", "$p.layers", "Уровень слоя — от 1 до 3")
                        if (b.reveal != "all" && b.reveal != "rows" && b.reveal != "cells") err("bad_mode", "$p.reveal", "reveal: all, rows или cells")
                        if (b.fallback.isEmpty()) warn("no_fallback", "$p.fallback", "У схемы нет fallback: старая программа и печать покажут пустое место")
                        if (b.note.isNotEmpty()) markup(b.note, "$p.note")
                        b.variants.forEachIndexed { vi, v ->
                            val vp = "$p.variants[$vi]"
                            if (v.rows.isEmpty()) err("empty_table", "$vp.rows", "В варианте нет строк")
                            if (v.rows.size > MAX_SCHEME_ROWS) err("scheme_too_big", "$vp.rows", "Строк больше $MAX_SCHEME_ROWS")
                            val cols = if (v.head.isNotEmpty()) v.head.size else v.rows.maxOfOrNull { r -> r.sumOf { it.colspan } } ?: 0
                            if (cols > MAX_SCHEME_COLS) err("scheme_too_big", "$vp", "Столбцов больше $MAX_SCHEME_COLS")
                            v.head.forEachIndexed { k, t -> markup(t, "$vp.head[$k]") }
                            v.rows.forEachIndexed { r, row ->
                                if (row.sumOf { it.colspan } > cols) err("bad_table", "$vp.rows[$r]", "В строке ячеек больше, чем столбцов")
                                row.forEachIndexed { k, c -> markup(c.text, "$vp.rows[$r][$k]") }
                            }
                        }
                        blocks(b.fallback, "$p.fallback", chapter, depth)
                    }
                    is BDrill -> {
                        if (b.id.isBlank() || b.id.length > 64) err("bad_id", "$p.id", "id упражнения пуст или длиннее 64 знаков")
                        if (b.items.isEmpty()) err("empty_list", "$p.items", "Нет примеров")
                        if (b.items.size > MAX_DRILL_ITEMS) err("scheme_too_big", "$p.items", "Примеров больше $MAX_DRILL_ITEMS")
                        b.items.forEachIndexed { k, it ->
                            val ip = "$p.items[$k]"
                            markup(it.w, "$ip.w"); if (it.why.isNotEmpty()) markup(it.why, "$ip.why")
                            if (it.steps.isEmpty()) err("empty_list", "$ip.steps", "Нет шагов")
                            if (it.steps.size > MAX_DRILL_STEPS) err("scheme_too_big", "$ip.steps", "Шагов больше $MAX_DRILL_STEPS")
                            it.steps.forEachIndexed { j, st ->
                                val sp = "$ip.steps[$j]"
                                markup(st.q, "$sp.q")
                                if (st.options.size !in 2..MAX_DRILL_OPTIONS) err("bad_option_count", "$sp.options", "Вариантов от 2 до $MAX_DRILL_OPTIONS")
                                if (st.answer !in st.options) err("no_answer", "$sp.answer", "Верного ответа нет среди вариантов")
                            }
                        }
                        blocks(b.fallback, "$p.fallback", chapter, depth)
                    }
                    BBreak -> {}
                    is BUnknown -> warn("unknown_block", p, "Блок неизвестного типа (файл новее программы): на слайдах он пропускается")
                }
            }
        }

        book.chapters.forEachIndexed { ci, ch ->
            val cp = "chapters[$ci]"
            ch.lessons.forEachIndexed { li, l ->
                val lp = "$cp.lessons[$li]"
                if (l.title.isBlank()) err("empty_title", "$lp.title", "У урока нет названия")
                if (l.summary.isNotEmpty()) markup(l.summary, "$lp.summary", MAX_PARAGRAPH)
                if (l.sections.isEmpty()) err("no_sections", "$lp.sections", "В уроке нет частей")
                l.sections.forEachIndexed { si, s ->
                    val sp = "$lp.sections[$si]"
                    if (s.kind !in BookKinds.all) err("bad_kind", "$sp.kind", "kind: ${BookKinds.all.joinToString()}")
                    if (s.blocks.isEmpty()) err("empty_section", "$sp.blocks", "Часть урока пуста")
                    if (s.blocks.size > MAX_BLOCKS_IN_SECTION) err("too_many_blocks", "$sp.blocks", "Блоков больше $MAX_BLOCKS_IN_SECTION")
                    blocks(s.blocks, "$sp.blocks", ch, 0)
                }
            }
            ch.exercises.forEachIndexed { ei, e ->
                val ep = "$cp.exercises[$ei]"
                if (e.stars !in 1..5) err("bad_stars", "$ep.stars", "Сложность — от 1 до 5 звёзд")
                if (e.task.isBlank()) err("empty_text", "$ep.task", "Нет задания") else markup(e.task, "$ep.task", MAX_PARAGRAPH)
                if (e.items.isEmpty() && e.text.isBlank()) err("empty_exercise", ep, "Нет ни пунктов (items), ни текста (text)")
                e.items.forEachIndexed { k, t -> markup(t, "$ep.items[$k]", MAX_PARAGRAPH) }
                if (e.text.isNotBlank()) markup(e.text, "$ep.text", MAX_PARAGRAPH * 4)
                if (e.sample.isNotEmpty()) markup(e.sample, "$ep.sample", MAX_PARAGRAPH)
                e.answers.forEachIndexed { k, t -> markup(t, "$ep.answers[$k]", MAX_PARAGRAPH) }
                if (e.key.isNotEmpty()) markup(e.key, "$ep.key", MAX_PARAGRAPH * 4)
                if (e.answers.isNotEmpty() && e.items.isNotEmpty() && e.answers.size != e.items.size) warn("answers_mismatch", "$ep.answers", "Ответов ${e.answers.size}, пунктов ${e.items.size}")
                if (e.lesson != null && e.lesson !in lessonIds) err("missing_lesson", "$ep.lesson", "Урока «${e.lesson}» нет в книге")
            }
            ch.quizzes.forEachIndexed { qi, q ->
                val qp = "$cp.quizzes[$qi]"
                if (q.lesson != null && q.lesson !in lessonIds) err("missing_lesson", "$qp.lesson", "Урока «${q.lesson}» нет в книге")
                // Вопросы — те же, что в уроках-викторинах: та же проверка.
                val json = DeixisJson.encodeToString(QuizFile.serializer(), QuizFile(title = q.title.ifBlank { "quiz" }, questions = q.questions))
                for (is2 in QuizValidator.validate(json).issues) issues += is2.copy(path = "$qp.${is2.path}")
            }
        }
        return BookReport(if (issues.none { it.level == IssueLevel.ERROR }) book else null, issues)
    }
}
