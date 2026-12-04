package app.deixis.core.classroom

import app.deixis.core.DeixisJson
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.KSerializer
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
internal fun Route.classRoutes(session: () -> ClassSession?, authorized: ApplicationCall.() -> Boolean) {
    suspend fun <I> ApplicationCall.body(ser: KSerializer<I>): I? {
        val text = receiveText()
        if (text.length > CLASS_BODY_CHARS) return null
        return try { DeixisJson.decodeFromString(ser, text) } catch (e: SerializationException) { null } catch (e: IllegalArgumentException) { null }
    }
    suspend fun ApplicationCall.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) {
        response.header("Cache-Control", "no-store")
        respondText(text, ContentType.Application.Json, status)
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
