package app.deixis.core.classroom

import app.deixis.core.DeixisJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Адреса «Класса» по настоящей сети (петля), как их дёргает телефон ученика. */
class ClassRoutesTest {
    private val clock = TestClock()
    private var room: ClassSession? = ClassSession("Класс", "424242", clock)
    private val server = embeddedServer(io.ktor.server.cio.CIO, port = 0, host = "127.0.0.1") {
        routing { classRoutes({ room }, { request.headers["Authorization"] == "Bearer teacher" }, { book }) }
    }.also { it.start(wait = false) }
    private val port = runBlocking { server.engine.resolvedConnectors().first().port }
    private val http = HttpClient(CIO)
    private var book: app.deixis.core.book.BookFile? = null

    @AfterTest
    fun stop() { http.close(); server.stop(0, 0) }

    private suspend fun <T> post(path: String, body: String, ser: KSerializer<T>): T =
        DeixisJson.decodeFromString(ser, http.post("http://127.0.0.1:$port$path") { setBody(body) }.also { assertEquals(HttpStatusCode.OK, it.status) }.bodyAsText())

    private suspend fun join(device: String, name: String, code: String = "424242") =
        post("/api/class/join", DeixisJson.encodeToString(JoinIn.serializer(), JoinIn(code, device, name)), JoinOut.serializer())

    private fun url(p: String) = "http://127.0.0.1:$port$p"

    private val quiz = ClassTask("t1", "Урок", listOf(listOf(single("q1", "Какая река длиннее?", "Волга", "Дон", "Урал"))))

    @Test
    fun bookIsRenderedOncePerBookAndLanguage() = runBlocking<Unit> {
        assertEquals(HttpStatusCode.NotFound, http.get(url("/class/book")).status)
        book = app.deixis.core.book.BookFile(id = "b1", title = "Первая", chapters = emptyList())
        val a = http.get(url("/class/book?lang=ru")).bodyAsText()
        assertTrue(a.contains("Первая"))
        assertEquals(a, http.get(url("/class/book?lang=ru")).bodyAsText())
        // Другая книга — другой текст: кэш не залипает.
        book = app.deixis.core.book.BookFile(id = "b2", title = "Вторая", chapters = emptyList())
        val b = http.get(url("/class/book?lang=ru")).bodyAsText()
        assertTrue(b.contains("Вторая") && !b.contains("Первая"))
        book = null
        assertEquals(HttpStatusCode.NotFound, http.get(url("/class/book")).status)
    }

    @Test
    fun studentPlaysARoundOverHttpAndTeacherSeesIt() = runBlocking<Unit> {
        room!!.assign(quiz)
        assertEquals(JoinOut.Error("bad_code"), join("a", "Анна", code = "000000"))
        val j = assertIs<JoinOut.Joined>(join("a", "Анна"))
        val qBody = DeixisJson.encodeToString(QuestionIn.serializer(), QuestionIn("a", j.key))
        val raw = http.post(url("/api/class/question")) { setBody(qBody) }.bodyAsText()
        assertFalse(raw.contains("correct") || raw.contains("explanation"), raw)
        val q = assertIs<QuestionOut.Question>(DeixisJson.decodeFromString(QuestionOut.serializer(), raw))
        val right = q.options.first { it.text == "Волга" }.id
        // Выход из приложения во время вопроса.
        val ev = http.post(url("/api/class/events")) { setBody(DeixisJson.encodeToString(EventIn.serializer(), EventIn("a", j.key, "left_app"))) }
        assertEquals(HttpStatusCode.NoContent, ev.status)
        val bad = post("/api/class/answer", DeixisJson.encodeToString(AnswerIn.serializer(), AnswerIn("a", j.key, "чужой", listOf(right))), AnswerOut.serializer())
        assertEquals(AnswerOut.Error("stale_token"), bad)
        val ok = post("/api/class/answer", DeixisJson.encodeToString(AnswerIn.serializer(), AnswerIn("a", j.key, q.token, listOf(right))), AnswerOut.serializer())
        assertTrue(assertIs<AnswerOut.Result>(ok).correct)

        // Журнал и итоги — только с токеном учителя.
        assertEquals(HttpStatusCode.Unauthorized, http.get(url("/api/class/events")).status)
        assertEquals(HttpStatusCode.Unauthorized, http.get(url("/api/class/board")).status)
        val events = DeixisJson.decodeFromString(ListSerializer(ClassEvent.serializer()), http.get(url("/api/class/events")) { header("Authorization", "Bearer teacher") }.bodyAsText())
        assertTrue(events.any { it.kind == ClassEventKind.LEFT_APP && it.duringQuestion })
        assertTrue(events.any { it.kind == ClassEventKind.STALE_TOKEN })
        val board = DeixisJson.decodeFromString(ClassBoard.serializer(), http.get(url("/api/class/board")) { header("Authorization", "Bearer teacher") }.bodyAsText())
        assertEquals(100, board.rows.single().officialPercent)
        assertTrue(board.rows.single().flagged)
    }

    @Test
    fun badBodiesAndMissingRoomAreRefused() = runBlocking<Unit> {
        assertEquals(HttpStatusCode.BadRequest, http.post(url("/api/class/join")) { setBody("не json") }.status)
        assertEquals(HttpStatusCode.BadRequest, http.post(url("/api/class/answer")) { setBody("x".repeat(5000)) }.status)
        assertEquals(HttpStatusCode.Forbidden, http.post(url("/api/class/events")) { setBody("""{"deviceId":"a","key":"k","kind":"left_app"}""") }.status)
        room = null
        assertEquals(HttpStatusCode.NotFound, http.post(url("/api/class/join")) { setBody("{}") }.status)
        assertEquals(HttpStatusCode.NotFound, http.get(url("/api/class/board")) { header("Authorization", "Bearer teacher") }.status)
    }

    @Test
    fun clientAndHostPlayTogetherAndNetworkFailureIsQuiet() = runBlocking<Unit> {
        val session = ClassSession("Класс", "777777", clock)
        session.assign(quiz)
        ClassHost(session).use { host ->
            val client = ClassClient("127.0.0.1", host.start())
            val j = assertIs<JoinOut.Joined>(client.join("777777", "dev", "Дима"))
            val q = assertIs<QuestionOut.Question>(client.question("dev", j.key))
            val res = assertIs<AnswerOut.Result>(client.answer("dev", j.key, q.token, listOf(q.options.first { it.text == "Волга" }.id)))
            assertTrue(res.correct)
            assertTrue(client.report("dev", j.key, "left_app"))
            client.close()
        }
        // Сервер закрыт: клиент отвечает null, а не падает.
        val dead = ClassClient("127.0.0.1", 1)
        assertEquals(null, dead.join("777777", "dev", "Дима"))
        assertFalse(dead.report("dev", "k", "left_app"))
        dead.close()
    }
}
