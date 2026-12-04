package app.deixis.core

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put

/**
 * Библиотека и сетлисты пульта этого компьютера для пульта на телефоне: GET /api/library — файл `library.json`
 * как есть (формат пульта, [DeixisJson]). Только сопряжённым пультам. 404 — на этом экране библиотеки нет.
 * PUT /api/library — телефон отдаёт свою библиотеку компьютеру ([ReceiverCore.libraryInbox]); `authorized` здесь — права
 * администратора. 204 — принято, 404 — не принимается, 400 — пусто.
 */
internal fun Route.libraryRoutes(core: ReceiverCore, authorized: ApplicationCall.() -> Boolean) {
    get("/api/library") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val text = runCatching { core.library() }.getOrNull()
            ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        call.respondText(text, ContentType.Application.Json)
    }
    put("/api/library") {
        if (!call.authorized()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
        val body = runCatching { call.receiveText() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return@put call.respondText("", status = HttpStatusCode.BadRequest)
        val taken = runCatching { core.libraryInbox(body) }.getOrDefault(false)
        call.respondText("", status = if (taken) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
    }
}
