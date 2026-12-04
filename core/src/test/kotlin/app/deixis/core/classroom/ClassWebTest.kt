package app.deixis.core.classroom

import app.deixis.core.DeixisJson
import app.deixis.core.book.BookFile
import app.deixis.core.book.BookHtml
import app.deixis.core.book.BookValidator
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Веб-клиент класса для iPhone: страница, скрипт, учебник и сведения о комнате отдаются по настоящей сети (петля). */
class ClassWebTest {
    private var book: BookFile? = null
    private var view: String? = null
    private val room = ClassSession("Класс 5А", "424242", TestClock())
    private val server = embeddedServer(io.ktor.server.cio.CIO, port = 0, host = "127.0.0.1") {
        routing { classRoutes({ room }, { false }, { book }, { view }) }
    }.also { it.start(wait = false) }
    private val port = runBlocking { server.engine.resolvedConnectors().first().port }
    private val http = HttpClient(CIO)

    @AfterTest
    fun stop() { http.close(); server.stop(0, 0) }

    private fun url(p: String) = "http://127.0.0.1:$port$p"

    @Test
    fun classPageIsServedAsSelfContainedHtml() = runBlocking<Unit> {
        val r = http.get(url("/class"))
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.headers["Content-Type"].orEmpty().startsWith("text/html"))
        assertTrue(r.headers["Content-Security-Policy"].orEmpty().contains("default-src 'none'"))
        val html = r.bodyAsText()
        for (part in listOf("<!doctype html>", "viewport", "prefers-color-scheme: dark", "--bg:", "/class/app.js", "id=\"app\"")) assertTrue(html.contains(part), "нет «$part»")
        assertFalse(html.contains("http://") || html.contains("https://"), "внешний адрес в странице")
    }

    @Test
    fun scriptHasEveryPartOfTheClient() = runBlocking<Unit> {
        val r = http.get(url("/class/app.js"))
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.headers["Content-Type"].orEmpty().contains("javascript"))
        val js = r.bodyAsText()
        for (api in listOf("/api/class/join", "/api/class/question", "/api/class/answer", "/api/class/events", "/api/class/me", "/api/class/nick", "/api/class/info"))
            assertTrue(js.contains(api), "нет запроса $api")
        for (kind in listOf("single", "multiple", "order", "match", "fill", "input", "poll")) assertTrue(js.contains("'$kind'"), "нет типа вопроса $kind")
        for (part in listOf("viewJoin", "viewAsk", "viewReply", "viewDone", "viewWait", "left_app", "returned", "kicked", "navigator.language", "remainingMs"))
            assertTrue(js.contains(part), "нет части $part")
        // Три языка с одинаковым набором ключей.
        val blocks = Regex("\\n    (ru|uz|en): \\{(.*?)\\n    \\},", RegexOption.DOT_MATCHES_ALL).findAll(js)
            .map { m -> Regex("(?<=[\\s,])([a-zA-Z_]+): '").findAll(m.groupValues[2]).map { it.groupValues[1] }.toSet() }.toList()
        assertEquals(3, blocks.size, "в словаре должно быть три языка")
        assertEquals(blocks[0], blocks[1], "ключи ru и uz расходятся")
        assertEquals(blocks[0], blocks[2], "ключи ru и en расходятся")
        assertFalse(js.contains("http://") || js.contains("https://"), "внешний адрес в скрипте")
        assertFalse(js.contains("innerHTML"), "данные учителя не должны попадать в разметку")
        assertFalse(Regex("(analytics|gtag|fbq)", RegexOption.IGNORE_CASE).containsMatchIn(js))
        for ((o, c) in listOf('{' to '}', '(' to ')', '[' to ']')) assertEquals(js.count { it == o }, js.count { it == c }, "скобки $o$c не сходятся")
        // Если на машине есть node — настоящая проверка синтаксиса.
        val node = listOf("/opt/node22/bin/node", "/usr/bin/node", "/usr/local/bin/node").firstOrNull { File(it).canExecute() }
        if (node != null) {
            val tmp = File.createTempFile("class", ".js").apply { writeText(js); deleteOnExit() }
            val p = ProcessBuilder(node, "--check", tmp.path).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            assertEquals(0, p.waitFor(), "ошибка синтаксиса JS: $out")
        }
    }

    @Test
    fun infoTellsTheStudentPageAboutBookAndBroadcast() = runBlocking<Unit> {
        var j = DeixisJson.decodeFromString(ClassInfo.serializer(), http.get(url("/api/class/info")).bodyAsText())
        assertEquals(ClassInfo("Класс 5А", false, null), j)
        book = sampleBook(); view = "http://192.168.0.5:8080/view?k=abc"
        j = DeixisJson.decodeFromString(ClassInfo.serializer(), http.get(url("/api/class/info")).bodyAsText())
        assertEquals(ClassInfo("Класс 5А", true, "http://192.168.0.5:8080/view?k=abc"), j)
    }

    @Test
    fun bookPageExistsOnlyWhenTeacherSharesABook() = runBlocking<Unit> {
        assertEquals(HttpStatusCode.NotFound, http.get(url("/class/book")).status)
        book = sampleBook()
        val r = http.get(url("/class/book?lang=en"))
        assertEquals(HttpStatusCode.OK, r.status)
        val html = r.bodyAsText()
        assertTrue(html.startsWith("<!doctype html>"))
        assertTrue(html.contains("Contents") && html.contains("<h1>") && html.contains("<h3>") && html.contains("<p>"))
        assertFalse(html.contains("<script"))
    }

    @Test
    fun bookHtmlEscapesMarkup() {
        assertEquals("&lt;b&gt; &amp; &quot;", BookHtml.escape("<b> & \""))
        assertEquals("<b>жирный</b> и <span class=\"ex\">пример</span>", BookHtml.inline("**жирный** и {ex|пример}"))
        assertEquals("&lt;script&gt;", BookHtml.inline("<script>"))
        // Сломанная разметка не роняет страницу.
        assertEquals("**не закрыто", BookHtml.inline("**не закрыто"))
        assertTrue(BookHtml.render(sampleBook()).length > 1000)
    }

    private fun sampleBook(): BookFile = BookValidator.validate(File("../docs/book/sample-nn.deixis-book.json").readText()).book!!
}
