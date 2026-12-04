package app.deixis.core.book

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookTest {
    private fun codes(json: String) = BookValidator.validate(json).issues.map { it.code }

    private fun book(blocks: String, extra: String = "") = """{"format":"deixis-book","version":1,"id":"b","title":"Книга","chapters":[{"id":"c1","title":"Глава","lessons":[
        {"id":"l1","title":"Урок","sections":[{"kind":"full","blocks":[$blocks]}]}]$extra}],"glossary":{"osnova":{"title":"Основа","text":"Слово без окончания"}}}"""

    @Test
    fun inlineMarkupParsesNestsAndEscapes() {
        val r = BookInline.parse("Слово **жирное**, {ex|кожа → **кожаный**}, буква {m|н} и {term|osnova|основа}, a\\*b")
        assertNull(r.error)
        assertEquals("Слово жирное, кожа → кожаный, буква н и основа, a*b", r.runs.joinToString("") { it.text })
        assertTrue(r.runs.any { it.kind == RunKind.EXAMPLE && it.bold && it.text == "кожаный" })
        assertTrue(r.runs.any { it.kind == RunKind.TERM && it.ref == "osnova" })
        assertTrue(r.runs.any { it.kind == RunKind.MARK && it.text == "н" })
    }

    @Test
    fun brokenMarkupIsAnErrorNotGarbageOnTheScreen() {
        for (bad in listOf("**не закрыто", "{ex|не закрыто", "лишняя }", "{unknown|x}", "{term|id}", "хвост\\")) assertTrue(BookInline.parse(bad).error != null, bad)
    }

    @Test
    fun aSmallBookIsValid() {
        val r = BookValidator.validate(book("""
            {"type":"heading","level":2,"text":"Правило"},
            {"type":"paragraph","text":"Текст с {term|osnova|основой} и **жирным**."},
            {"type":"list","items":["один","два"],"ordered":true},
            {"type":"callout","kind":"key","title":"Главное","blocks":[{"type":"paragraph","text":"Коротко."}]},
            {"type":"examples","items":["{ex|кожаный}","{ex|стеклянный}"]},
            {"type":"table","head":["Суффикс","Примеры"],"rows":[["-ан-","кожаный"],[{"text":"итого","colspan":2}]]},
            {"type":"steps","items":[{"text":"Найти основу"},{"text":"Выбрать суффикс"}]},
            {"type":"break"}
        """))
        assertTrue(r.ok, r.errors.joinToString { "${it.code} ${it.path}" })
        val t = r.book!!.chapters[0].lessons[0].sections[0].blocks.filterIsInstance<BTable>().single()
        assertEquals(2, t.rows[1][0].colspan)
    }

    @Test
    fun unknownBlockTypesAreSkippedWithAWarning() {
        val r = BookValidator.validate(book("""{"type":"paragraph","text":"ok"},{"type":"hologram","x":1}"""))
        assertTrue(r.ok)
        assertTrue(r.warnings.any { it.code == "unknown_block" })
    }

    @Test
    fun mistakesAreNamedByCodeAndPath() {
        assertEquals(listOf("bad_markup"), codes(book("""{"type":"paragraph","text":"**нет конца"}""")))
        assertEquals(listOf("missing_exercise"), codes(book("""{"type":"exercise","ref":"e9"}""")))
        assertEquals(listOf("nested_callout"), codes(book("""{"type":"callout","kind":"key","blocks":[{"type":"callout","kind":"tip","blocks":[{"type":"paragraph","text":"x"}]}]}""")))
        assertEquals(listOf("bad_table"), codes(book("""{"type":"table","head":["a"],"rows":[["1","2"]]}""")))
        assertEquals(listOf("bad_level"), codes(book("""{"type":"heading","level":7,"text":"x"}""")))
        assertTrue(codes(book("""{"type":"paragraph","text":"{term|net|слово}"}""")).contains("unknown_term"))
        assertEquals(listOf("newer_version"), codes("""{"format":"deixis-book","version":2,"id":"b","title":"t","chapters":[{"id":"c","title":"c","lessons":[{"id":"l","title":"l","sections":[{"blocks":[{"type":"paragraph","text":"x"}]}]}]}]}"""))
    }

    @Test
    fun exercisesAndQuizzesAreCheckedToo() {
        val ok = book("""{"type":"paragraph","text":"x"}""", ""","exercises":[{"id":"e1","lesson":"l1","number":1,"stars":2,"task":"Вставить буквы","items":["Кож..ный","Стекля..ый"],"answers":["Кожаный","Стеклянный"]}],
            "quizzes":[{"id":"q1","title":"Тренажёр","lesson":"l1","questions":[{"id":"b1","type":"single","text":"кожа_ый","options":[{"id":"a","text":"н","correct":true},{"id":"b","text":"нн"}]}]}]""")
        assertTrue(BookValidator.validate(ok).ok, BookValidator.validate(ok).errors.joinToString { "${it.code} ${it.path}" })
        val bad = book("""{"type":"paragraph","text":"x"}""", ""","exercises":[{"id":"e1","stars":9,"task":"т"}]""")
        assertTrue(codes(bad).containsAll(listOf("bad_stars", "empty_exercise")))
    }

    @Test
    fun theSampleLessonFromTheTextbookIsValid() {
        val r = BookValidator.validate(File("../docs/book/sample-nn.deixis-book.json").readText())
        assertTrue(r.ok, r.errors.joinToString { "${it.code} ${it.path}" })
        val lesson = r.book!!.chapters[0].lessons[0]
        assertTrue(lesson.sections[0].blocks.any { it is BTable } && lesson.sections[0].blocks.any { it is BCallout })
        assertTrue(r.book!!.chapters[0].exercises.isNotEmpty() && r.book!!.chapters[0].quizzes.isNotEmpty())
    }

    /** Выгрузка учебника: если задан DEIXIS_BOOK_FILE — файл должен пройти проверку (ручной прогон на всех главах). */
    @Test
    fun anExportedTextbookValidatesWhenProvided() {
        val path = System.getenv("DEIXIS_BOOK_FILE") ?: return
        val r = BookValidator.validate(File(path).readText())
        val summary = r.issues.groupingBy { it.code + " " + it.level }.eachCount()
        println("BOOK ${r.ok} errors=${r.errors.size} warnings=${r.warnings.size} $summary")
        r.errors.take(15).forEach { println("BOOKERR ${it.code} ${it.path} ${it.message}") }
        assertNotNull(r.book, r.errors.take(5).joinToString { "${it.code} ${it.path}" })
    }
}

class BookSampleCopyTest {
    @Test
    fun theBundledSampleMatchesTheDocsCopy() {
        assertEquals(File("../docs/book/sample-nn.deixis-book.json").readText(), File("src/main/resources/book/sample-nn.deixis-book.json").readText())
    }
}
