package app.deixis.core.classroom

import app.deixis.core.DeixisJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer

/**
 * Сервер «Класса» на устройстве учителя: свой порт, только адреса `/api/class/…`. Запускается по кнопке «Открыть класс»
 * и гасится вместе с ней: без действия учителя в сеть ничего не слушает. Журнал и итоги по сети читаются с [adminToken];
 * учитель-ядро в том же процессе обращается к [session] напрямую.
 */
class ClassHost(val session: ClassSession, private val port: Int = 0, private val host: String = "0.0.0.0") : AutoCloseable {
    val adminToken: String = ClassSession.newCode(java.security.SecureRandom()) + java.util.UUID.randomUUID().toString().replace("-", "")
    private var server: EmbeddedServer<*, *>? = null

    /** Книга для чтения учениками в браузере (`/class/book`) и ссылка на идущую трансляцию (`/view`); ставит учитель. */
    @Volatile var book: app.deixis.core.book.BookFile? = null
    @Volatile var viewUrl: String? = null

    /** Запускает и возвращает фактический порт. */
    fun start(): Int {
        val s = embeddedServer(io.ktor.server.cio.CIO, port = port, host = host) {
            routing { classRoutes({ session }, { request.headers["Authorization"] == "Bearer $adminToken" }, { book }, { viewUrl }) }
        }
        s.start(wait = false)
        server = s
        return runBlocking { s.engine.resolvedConnectors().first().port }
    }

    override fun close() { server?.stop(200, 500); server = null }
}

/**
 * Телефон ученика: четыре запроса к учителю. Сбой сети — null, а не исключение: приложение ученика повторяет
 * запрос и ничего не роняет. Секрет входа хранит вызывающий и передаёт в каждый вызов.
 */
class ClassClient(private val host: String, private val port: Int) : AutoCloseable {
    private val http = HttpClient(CIO) { install(HttpTimeout) { requestTimeoutMillis = TIMEOUT_MS; connectTimeoutMillis = TIMEOUT_MS } }

    private suspend fun <I, O> call(path: String, ser: KSerializer<I>, body: I, out: KSerializer<O>): O? = try {
        val r = http.post("http://$host:$port$path") { setBody(DeixisJson.encodeToString(ser, body)) }
        if (r.status == HttpStatusCode.OK) DeixisJson.decodeFromString(out, r.bodyAsText()) else null
    } catch (e: Exception) { null }

    suspend fun join(code: String, deviceId: String, name: String): JoinOut? = call("/api/class/join", JoinIn.serializer(), JoinIn(code, deviceId, name), JoinOut.serializer())
    suspend fun question(deviceId: String, key: String): QuestionOut? = call("/api/class/question", QuestionIn.serializer(), QuestionIn(deviceId, key), QuestionOut.serializer())
    suspend fun answer(deviceId: String, key: String, token: String, choices: List<String>): AnswerOut? =
        call("/api/class/answer", AnswerIn.serializer(), AnswerIn(deviceId, key, token, choices), AnswerOut.serializer())

    /** Актуальный ник (учитель мог его сменить). */
    suspend fun me(deviceId: String, key: String): MeOut? = call("/api/class/me", QuestionIn.serializer(), QuestionIn(deviceId, key), MeOut.serializer())

    /** «left_app» или «returned»; без ответа не страшно — учитель просто не увидит событие. */
    suspend fun report(deviceId: String, key: String, kind: String): Boolean = try {
        http.post("http://$host:$port/api/class/events") { setBody(DeixisJson.encodeToString(EventIn.serializer(), EventIn(deviceId, key, kind))) }.status == HttpStatusCode.NoContent
    } catch (e: Exception) { false }

    override fun close() = http.close()

    private companion object { const val TIMEOUT_MS = 5_000L }
}
