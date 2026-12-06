package app.deixis.core

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** Звуковой выход экрана для звука трансляции: колонки проектора, Bluetooth, USB. Выбор хранит сама площадка. */
interface AudioOutHost {
    fun devices(): List<String>
    /** null — выход по умолчанию. */
    fun selected(): String?
    fun select(name: String?)
}

@Serializable
data class AudioOutState(val devices: List<String>, val selected: String? = null)

/** GET /api/audio-out — список и выбор; PUT /api/audio-out?name=… — выбрать (пустое имя — по умолчанию). Только администратору. */
internal fun Route.audioOutRoutes(core: ReceiverCore, authorized: ApplicationCall.() -> Boolean) {
    suspend fun ApplicationCall.reply(h: AudioOutHost) =
        respondText(DeixisJson.encodeToString(AudioOutState.serializer(), AudioOutState(h.devices(), h.selected())), ContentType.Application.Json)
    get("/api/audio-out") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val h = core.audioOut ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        call.reply(h)
    }
    put("/api/audio-out") {
        if (!call.authorized()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
        val h = core.audioOut ?: return@put call.respondText("", status = HttpStatusCode.NotFound)
        val name = call.request.queryParameters["name"].orEmpty()
        if (name.isNotEmpty() && name !in h.devices()) return@put call.respondText("", status = HttpStatusCode.BadRequest)
        h.select(name.ifEmpty { null })
        call.reply(h)
    }
}
