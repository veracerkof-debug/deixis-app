package app.deixis.core

import app.deixis.core.airplay.AirPlayState
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Пульт включает и выключает приём AirPlay на экране (`/api/airplay`). 501 — сборка без AirPlay. */
internal fun Route.airPlayRoutes(core: ReceiverCore, authorized: ApplicationCall.() -> Boolean) {
    suspend fun ApplicationCall.reply(host: app.deixis.core.airplay.AirPlayHost) =
        respondText(DeixisJson.encodeToString(AirPlayState.serializer(), AirPlayState(host.enabled, host.access.id, host.password)), ContentType.Application.Json)
    get("/api/airplay") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val host = core.airPlay ?: return@get call.respondText("", status = HttpStatusCode.NotImplemented)
        call.reply(host)
    }
    post("/api/airplay") {
        if (!call.authorized()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val host = core.airPlay ?: return@post call.respondText("", status = HttpStatusCode.NotImplemented)
        val req = runCatching { DeixisJson.decodeFromString(AirPlayState.serializer(), call.receiveText()) }.getOrNull()
            ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        // Режим и пароль — известные значения; чужое не принимается молча за «спрашивать».
        if (req.access != null && app.deixis.core.airplay.AirPlayAccess.entries.none { it.id == req.access }) return@post call.respondText("", status = HttpStatusCode.BadRequest)
        if (req.password != null && !app.deixis.core.airplay.validPassword(req.password)) return@post call.respondText("", status = HttpStatusCode.BadRequest)
        // Запуск и остановка трогают сеть (mDNS): не в потоке ответа. Сбой записи — 500, прежнее остаётся.
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                req.access?.let { host.setAccess(app.deixis.core.airplay.AirPlayAccess.of(it)) }
                val passwordOk = req.password?.let { host.setPassword(it) } ?: true
                host.setEnabled(req.enabled)
                passwordOk
            }.getOrDefault(false)
        }
        if (!ok) return@post call.respondText("", status = HttpStatusCode.InternalServerError)
        call.reply(host)
    }
}
