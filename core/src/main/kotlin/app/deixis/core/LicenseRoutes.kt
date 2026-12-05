package app.deixis.core

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.flow.MutableSharedFlow

/** Команда лицензии от Deixis Dev: поставить код или отозвать лицензию по номеру. */
sealed interface LicenseCommand {
    data class Install(val token: String) : LicenseCommand
    data class Revoke(val id: String) : LicenseCommand
}

/** Шина внутри программы: маршрут принимает команду от Dev, пульт этой же программы её исполняет (у экрана и пульта один процесс). */
object LicenseBus {
    val commands = MutableSharedFlow<LicenseCommand>(replay = 8, extraBufferCapacity = 8)
}

/**
 * Лицензия по сети — только Deixis Dev (проверенный ключ экосистемы):
 * PUT /api/license — тело: код лицензии (продление); POST /api/license/revoke — тело: номер лицензии (досрочный отзыв).
 */
internal fun Route.licenseRoutes(dev: ApplicationCall.() -> Boolean) {
    put("/api/license") {
        if (!call.dev()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
        val body = runCatching { call.receiveText() }.getOrNull()?.trim()?.takeIf { License.parse(it) != null }
            ?: return@put call.respondText("", status = HttpStatusCode.BadRequest)
        LicenseBus.commands.tryEmit(LicenseCommand.Install(body))
        call.respondText("", status = HttpStatusCode.Accepted)
    }
    post("/api/license/revoke") {
        if (!call.dev()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val id = runCatching { call.receiveText() }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 }
            ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        LicenseBus.commands.tryEmit(LicenseCommand.Revoke(id))
        call.respondText("", status = HttpStatusCode.Accepted)
    }
}
