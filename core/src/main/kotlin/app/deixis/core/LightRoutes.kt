package app.deixis.core

import app.deixis.core.light.LightInfo
import app.deixis.core.light.LightPut
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put

/**
 * Светильник (команды только от Deixis Dev; светить может экран любой версии): GET /api/light — назначен ли экран светильником и его состояние; PUT /api/light — новое
 * состояние и/или назначение (тело — [LightPut]). Только администратору: гость открытого экрана светом не управляет.
 * Пока светильник не включён платформой ([ReceiverCore.lightEnabled] = false), отвечает 404.
 */
internal fun Route.lightRoutes(core: ReceiverCore, authorized: ApplicationCall.() -> Boolean) {
    suspend fun ApplicationCall.reply(info: LightInfo) =
        respondText(DeixisJson.encodeToString(LightInfo.serializer(), info), ContentType.Application.Json)
    get("/api/light") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        if (!core.lightEnabled) return@get call.respondText("", status = HttpStatusCode.NotFound)
        call.reply(core.lightInfo())
    }
    put("/api/light") {
        if (!call.authorized()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
        if (!core.lightEnabled) return@put call.respondText("", status = HttpStatusCode.NotFound)
        val put = runCatching { DeixisJson.decodeFromString(LightPut.serializer(), call.receiveText()) }.getOrNull()
            ?: return@put call.respondText("", status = HttpStatusCode.BadRequest)
        call.reply(core.applyLight(put))
    }
}
