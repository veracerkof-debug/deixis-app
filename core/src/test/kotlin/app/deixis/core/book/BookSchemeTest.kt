package app.deixis.core.book

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BookSchemeTest {
    private val json = """
    {"format":"deixis-book","version":1,"id":"t","title":"T","chapters":[{"id":"c","title":"C","lessons":[{"id":"l","title":"L","sections":[{"kind":"full","blocks":[
      {"type":"paragraph","text":"Вступление."},
      {"type":"scheme","id":"spr","title":"Спряжение","reveal":"rows",
       "variants":[
         {"id":"chit","label":"читать","head":["","ед. ч.","мн. ч."],"rows":[["1 лицо","чита{m|ю}","чита{m|ем}"],["2 лицо","чита{m|ешь}","чита{m|ете}"],["3 лицо","чита{m|ет}","чита{m|ют}"]]},
         {"id":"pis","label":"писать","head":["","ед. ч.","мн. ч."],"rows":[["1 лицо","пиш{m|у}","пиш{m|ем}"]]}],
       "layers":[{"id":"end","label":"Окончания","default":false}],
       "fallback":[{"type":"paragraph","text":"таблица"}]},
      {"type":"drill","id":"inf","title":"Начальная форма","items":[{"w":"Они {m|несут} воду.","why":"нести","steps":[{"q":"Начальная форма?","options":["нести","носить"],"answer":"нести"}]}]},
      {"type":"paragraph","text":"Конец."}
    ]}]}]}]}
    """

    private val book = BookValidator.validate(json).also { r -> assertTrue(r.errors.isEmpty(), r.errors.joinToString()) }.book!!
    private val ch = book.chapters[0]
    private val lesson = ch.lessons[0]

    private fun text(p: BookPage) = p.ops.filterIsInstance<OpText>().joinToString(" ") { o -> o.runs.joinToString("") { it.text } }
    private fun marked(p: BookPage) = p.ops.filterIsInstance<OpText>().flatMap { it.runs }.filter { it.role == "mark" }.joinToString("") { it.text }

    @Test
    fun schemeIsOwnPageTaggedAndFollowsState() {
        val base = BookPaginator.lesson(book, ch, lesson, profile = BookProfile())
        val page = base.first { it.action == "scheme:spr" }
        assertTrue(text(page).contains("чита"), text(page))
        assertTrue(!text(page).contains("ешь"), "строки открываются по одной: ${text(page)}")
        assertEquals("", marked(page), "слой выключен: выделения нет")

        val live = BookLive(schemes = mapOf("spr" to SchemeState(variant = "chit", layers = setOf("end"), rows = 3)))
        val open = BookPaginator.lesson(book, ch, lesson, profile = BookProfile(live = live)).first { it.action == "scheme:spr" }
        assertTrue(text(open).contains("ешь") && text(open).contains("ют"), text(open))
        assertTrue(marked(open).contains("ют"), "слой включён: окончания выделены (${marked(open)})")

        val other = BookPaginator.lesson(book, ch, lesson, profile = BookProfile(live = BookLive(schemes = mapOf("spr" to SchemeState(variant = "pis", rows = 1))))).first { it.action == "scheme:spr" }
        assertTrue(text(other).contains("пиш") && !text(other).contains("чита"), text(other))
    }

    @Test
    fun drillShowsQuestionThenColoursThePickedOption() {
        val before = BookPaginator.lesson(book, ch, lesson, profile = BookProfile()).first { it.action == "drill:inf" }
        assertTrue(text(before).contains("Начальная форма?") && text(before).contains("носить"))
        val live = BookLive(drills = mapOf("inf" to DrillState(picked = mapOf(0 to "носить"))))
        val after = BookPaginator.lesson(book, ch, lesson, profile = BookProfile(live = live)).first { it.action == "drill:inf" }
        val roles = after.ops.filterIsInstance<OpText>().flatMap { it.runs }
        assertTrue(roles.any { it.role == "ok" && it.text.contains("нести") }, "верный — зелёным")
        assertTrue(roles.any { it.role == "warn" && it.text.contains("носить") }, "неверный выбранный — красным")
        assertNotNull(roles.firstOrNull())
    }

    @Test
    fun badSchemeIsRejected() {
        val bad = json.replace("\"rows\":[[\"1 лицо\",\"пиш{m|у}\",\"пиш{m|ем}\"]]", "\"rows\":[]")
        assertTrue(BookValidator.validate(bad).errors.any { it.code == "empty_table" })
        val bad2 = json.replace("\"answer\":\"нести\"", "\"answer\":\"нет\"")
        assertTrue(BookValidator.validate(bad2).errors.any { it.code == "no_answer" })
    }
}
