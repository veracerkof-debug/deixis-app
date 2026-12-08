package app.deixis.core.book

/** Вкладки урока, как в учебнике на сайте: теория, тренажёр, упражнения, тесты. */
enum class BookTab { THEORY, TRAINER, EXERCISES, TESTS }

/**
 * Отрывок урока: блоки, которые уходят в зал одним касанием. [key] — устойчивый ключ (раздел:блок; у добавленных из главы — `ex:` и `qz:`),
 * [kind] — часть урока (`full`, `lite`…), [tab] — вкладка, на которой он лежит.
 */
data class BookFragment(val key: String, val blocks: List<BookBlock>, val kind: String, val tab: BookTab)

/**
 * Раскладка урока по вкладкам. Теория — текст, врезки, таблицы, шаги, картинки и схемы-таблицы; тренажёр — упражнения у доски (`drill`)
 * и интерактивные схемы (`interactive`); упражнения — `exercise` и упражнения главы, привязанные к уроку; тесты — `quiz` и наборы вопросов
 * главы этого урока (или всей главы). Заголовок идёт вместе с блоком под ним, поэтому «Упражнения» окажется на вкладке упражнений.
 * Пустые вкладки не показываются: [present] отдаёт только те, где есть отрывки.
 */
object BookTabs {
    private val KIND_ORDER = listOf(BookKinds.FULL, BookKinds.LITE, BookKinds.DEEP, BookKinds.EASY, BookKinds.FIX)

    fun tabOf(b: BookBlock): BookTab = when (b) {
        is BDrill, is BInteractive -> BookTab.TRAINER
        is BExerciseRef -> BookTab.EXERCISES
        is BQuizRef -> BookTab.TESTS
        else -> BookTab.THEORY
    }

    fun fragments(lesson: BookLesson, chapter: BookChapter, kinds: Set<String>): List<BookFragment> {
        val out = ArrayList<BookFragment>()
        val usedEx = HashSet<String>()
        val usedQz = HashSet<String>()
        for (kind in KIND_ORDER) {
            if (kind !in kinds) continue
            lesson.sections.forEachIndexed { si, sec ->
                if (sec.kind != kind) return@forEachIndexed
                // Теория идёт отрывками-разделами: заголовок и всё под ним до следующего заголовка — один слайд (длинный раздел
                // верстальщик режет на страницы сам). Упражнение, тренажёр и вопросы — каждый своим отрывком на своей вкладке.
                var group = ArrayList<BookBlock>()
                var groupKey: String? = null
                fun flush() {
                    if (group.isNotEmpty()) out.add(BookFragment(groupKey!!, group.toList(), kind, BookTab.THEORY))
                    group = ArrayList(); groupKey = null
                }
                sec.blocks.forEachIndexed { bi, b ->
                    if (b is BHeading) {
                        if (group.any { it !is BHeading }) flush()
                        if (groupKey == null) groupKey = "$si:$bi"
                        group.add(b)
                        return@forEachIndexed
                    }
                    val tab = tabOf(b)
                    if (tab == BookTab.THEORY) {
                        if (groupKey == null) groupKey = "$si:$bi"
                        group.add(b)
                        return@forEachIndexed
                    }
                    if (group.any { it !is BHeading }) flush()
                    if (b is BExerciseRef) usedEx.add(b.ref)
                    if (b is BQuizRef) usedQz.add(b.ref)
                    out.add(BookFragment(groupKey ?: "$si:$bi", group + b, kind, tab))
                    group = ArrayList(); groupKey = null
                }
                flush()
            }
        }
        // Упражнения и наборы вопросов главы, которых в тексте урока нет ссылкой, всё равно лежат на своих вкладках.
        if (BookKinds.FULL in kinds) {
            chapter.exercises.filter { it.lesson == lesson.id && it.id !in usedEx }
                .forEach { out.add(BookFragment("ex:${it.id}", listOf(BExerciseRef(it.id)), BookKinds.FULL, BookTab.EXERCISES)) }
            chapter.quizzes.filter { (it.lesson == null || it.lesson == lesson.id) && it.id !in usedQz }
                .forEach { out.add(BookFragment("qz:${it.id}", listOf(BQuizRef(it.id)), BookKinds.FULL, BookTab.TESTS)) }
        }
        return out
    }

    /** Вкладки, на которых есть отрывки, в порядке сайта. Теория первая, даже когда она пуста, если вкладок нет совсем. */
    fun present(fragments: List<BookFragment>): List<BookTab> =
        BookTab.entries.filter { t -> fragments.any { it.tab == t } }.ifEmpty { listOf(BookTab.THEORY) }

    /** Соседняя вкладка среди [present]: [delta] = +1 вправо, -1 влево; на краю остаётся на месте. */
    fun neighbour(present: List<BookTab>, current: BookTab, delta: Int): BookTab {
        val i = present.indexOf(current).let { if (it < 0) 0 else it }
        return present.getOrElse((i + delta).coerceIn(0, present.lastIndex)) { current }
    }
}
