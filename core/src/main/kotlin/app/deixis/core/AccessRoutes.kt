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
 * Доступ к экрану с пульта администратора: GET /api/access — политика (режим, свой PIN, ключ «Мои устройства»);
 * PUT /api/access — новая политика. Нужно у экранов без своей клавиатуры (ТВ, проектор): настроить их иначе нечем.
 * Только администратору: гость открытого экрана политику не видит и не меняет.
 */
internal fun Route.accessRoutes(core: ReceiverCore, authorized: ApplicationCall.() -> Boolean) {
    get("/api/access") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        call.respondText(DeixisJson.encodeToString(AccessPolicy.serializer(), core.pairing.policy), ContentType.Application.Json)
    }
    put("/api/access") {
        if (!call.authorized()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
        val next = runCatching { DeixisJson.decodeFromString(AccessPolicy.serializer(), call.receiveText()) }.getOrNull()
            ?: return@put call.respondText("", status = HttpStatusCode.BadRequest)
        if (!core.pairing.setPolicy(next)) return@put call.respondText("", status = HttpStatusCode.BadRequest)
        call.respondText(DeixisJson.encodeToString(AccessPolicy.serializer(), core.pairing.policy), ContentType.Application.Json)
    }
}
