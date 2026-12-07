package app.deixis.core.classroom

import app.deixis.core.DeixisJson
import app.deixis.core.book.BookFile
import app.deixis.core.book.BookHtml
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer

/** Самое длинное тело запроса ученика: вход, ответ или событие — это сотни байт. */
private const val CLASS_BODY_CHARS = 4096

/**
 * Адреса «Класса» на устройстве учителя. Ученик (Deixis Student) шлёт четыре запроса: вход, вопрос, ответ, событие.
 * Они открыты без токена оператора: ученика опознают код комнаты и секрет входа, а не токен пульта. Журнал и итоги
 * для учителя — с токеном оператора (`authorized`). [session] отдаёт текущую комнату; нет комнаты — 404, сеть без
 * действия учителя «Класс» не открывает.
 */
/** Сколько языков книги держать готовыми: ru, uz, en и запас на странные значения `lang`. */
private const val MAX_BOOK_LANGS = 6

internal fun Route.classRoutes(
    session: () -> ClassSession?,
    authorized: ApplicationCall.() -> Boolean,
    /** Книга, открытая учителем для чтения учениками (`/class/book`); null — раздела нет. */
    book: () -> BookFile? = { null },
    /** Адрес страницы зрителя (`/view?k=…`) уже идущей трансляции; null — ссылки нет. */
    viewUrl: () -> String? = { null },
) {
    suspend fun <I> ApplicationCall.body(ser: KSerializer<I>): I? {
        val text = receiveText()
        if (text.length > CLASS_BODY_CHARS) return null
        return try { DeixisJson.decodeFromString(ser, text) } catch (e: SerializationException) { null } catch (e: IllegalArgumentException) { null }
    }
    suspend fun ApplicationCall.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) {
        response.header("Cache-Control", "no-store")
        respondText(text, ContentType.Application.Json, status)
    }

    // Веб-клиент для учеников без приложения (iPhone): страница, скрипт, сведения о комнате. Всё своё, без внешних адресов.
    get("/class") {
        call.response.header("Cache-Control", "no-store")
        call.response.header("Referrer-Policy", "no-referrer")
        call.response.header("Content-Security-Policy", CLASS_CSP)
        call.respondText(ClassWeb.html, ContentType.Text.Html)
    }
    get("/class/app.js") {
        call.response.header("Cache-Control", "no-store")
        call.respondText(ClassWeb.js, ContentType.Application.JavaScript)
    }
    // Книга для учеников рендерится один раз на язык и держится в памяти, пока открыта та же книга (сравнение по ссылке):
    // 30 телефонов — один рендер, а не тридцать. Другая книга или закрытая — кэш сбрасывается.
    val bookLock = Any()
    var cachedBook: BookFile? = null
    val cachedHtml = HashMap<String, String>()
    fun bookHtml(b: BookFile, lang: String): String = synchronized(bookLock) {
        if (cachedBook !== b) { cachedBook = b; cachedHtml.clear() }
        cachedHtml.getOrPut(lang) {
            if (cachedHtml.size >= MAX_BOOK_LANGS) cachedHtml.clear()
            BookHtml.render(b, lang)
        }
    }
    get("/class/book") {
        val b = book() ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        val lang = (call.request.queryParameters["lang"] ?: call.request.header("Accept-Language").orEmpty()).take(2).lowercase()
        call.response.header("Cache-Control", "no-store")
        call.response.header("Referrer-Policy", "no-referrer")
        call.response.header("Content-Security-Policy", CLASS_CSP)
        call.respondText(bookHtml(b, lang), ContentType.Text.Html)
    }
    get("/api/class/info") {
        val s = session() ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        call.json(DeixisJson.encodeToString(ClassInfo.serializer(), ClassInfo(s.title, book() != null, viewUrl())))
    }

    post("/api/class/join") {
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(JoinIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        call.json(DeixisJson.encodeToString(JoinOut.serializer(), s.join(req)))
    }
    post("/api/class/question") {
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(QuestionIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        call.json(DeixisJson.encodeToString(QuestionOut.serializer(), s.question(req)))
    }
    post("/api/class/answer") {
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(AnswerIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        call.json(DeixisJson.encodeToString(AnswerOut.serializer(), s.answer(req)))
    }
    // Ученик → учитель: «вышел из приложения», «вернулся». Что вопрос был открыт, учитель определяет сам.
    post("/api/class/events") {
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(EventIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        call.respondText("", status = if (s.report(req)) HttpStatusCode.NoContent else HttpStatusCode.Forbidden)
    }

    // Ученик: свой ник (после правки учителя) и смена ника, пока не заперто.
    post("/api/class/me") {
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(QuestionIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        call.json(DeixisJson.encodeToString(MeOut.serializer(), s.me(req.deviceId, req.key)))
    }
    post("/api/class/nick") {
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(NickIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        call.json(DeixisJson.encodeToString(MeOut.serializer(), s.studentRename(req)))
    }

    // Учитель: правка класса — ник, исключение, возврат, запрет смены ников.
    post("/api/class/rename") {
        if (!call.authorized()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(RenameIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        val nick = s.rename(req.deviceId, req.name) ?: return@post call.respondText("", status = HttpStatusCode.UnprocessableEntity)
        call.json(DeixisJson.encodeToString(MeOut.serializer(), MeOut(nick, byTeacher = true, namesLocked = s.namesAreLocked)))
    }
    post("/api/class/kick") {
        if (!call.authorized()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(DeviceIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        call.respondText("", status = if (s.kick(req.deviceId)) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
    }
    post("/api/class/allow") {
        if (!call.authorized()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(DeviceIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        call.respondText("", status = if (s.allow(req.deviceId)) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
    }
    post("/api/class/lock") {
        if (!call.authorized()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val s = session() ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val req = call.body(LockIn.serializer()) ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        s.lockNames(req.locked)
        call.respondText("", status = HttpStatusCode.NoContent)
    }
    get("/api/class/students") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val s = session() ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        call.json(DeixisJson.encodeToString(ListSerializer(RosterEntry.serializer()), s.students()))
    }

    // Учитель: журнал (`?after=` — только новое, `?device=` — один ученик) и итоги.
    get("/api/class/events") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val s = session() ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        val list = s.events(call.request.queryParameters["after"]?.toIntOrNull() ?: 0, call.request.queryParameters["device"])
        call.json(DeixisJson.encodeToString(ListSerializer(ClassEvent.serializer()), list))
    }
    get("/api/class/board") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val s = session() ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        val b = s.board(call.request.queryParameters["task"]) ?: return@get call.respondText("", status = HttpStatusCode.NoContent)
        call.json(DeixisJson.encodeToString(ClassBoard.serializer(), b))
    }
}

/** Что страница ученика узнаёт о комнате: название, есть ли книга для чтения, ссылка на трансляцию. Секретов нет. */
@Serializable
internal data class ClassInfo(val room: String, val book: Boolean, val view: String? = null)

/** Страница класса грузит только свои файлы и говорит только со своим сервером. */
private const val CLASS_CSP = "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'"

/** Файлы веб-клиента лежат в ресурсах ядра (`/web/class.html`, `/web/class.js`) и читаются один раз. */
internal object ClassWeb {
    val html: String by lazy { read("/web/class.html") }
    val js: String by lazy { read("/web/class.js") }
    private fun read(path: String): String =
        ClassWeb::class.java.getResourceAsStream(path)?.use { it.readBytes().decodeToString() } ?: error("Нет ресурса $path")
}
