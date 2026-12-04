package app.deixis.core

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** Сводка памяти экрана для пульта: сколько занято файлами Deixis, лимит и свободное место устройства. */
@Serializable
data class StorageInfo(val used: Long, val limit: Long, val free: Long, val files: List<StoredFile>)

@Serializable
data class StoredFile(val sha: String, val size: Long, val usedAt: Long, val onScreen: Boolean)

/**
 * Память экрана под управлением пульта: GET /api/storage — сводка; PUT /api/storage?limit=<байты> — лимит (0 — по умолчанию);
 * POST /api/storage/clear — очистить кэш, кроме показываемого; DELETE /api/storage?sha=… — убрать один файл.
 * Только сопряжённым пультам. Названий файлов экран не знает (только хэши): подписи пульт берёт из своей библиотеки.
 */
internal fun Route.storageRoutes(core: ReceiverCore, authorized: ApplicationCall.() -> Boolean) {
    suspend fun ApplicationCall.reply() {
        val fs = core.files
        val body = StorageInfo(fs.used(), fs.limitBytes, fs.root.usableSpace, fs.entries().map { StoredFile(it.sha, it.size, it.usedAt, it.onScreen) })
        respondText(DeixisJson.encodeToString(StorageInfo.serializer(), body), ContentType.Application.Json)
    }
    get("/api/storage") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        call.reply()
    }
    put("/api/storage") {
        if (!call.authorized()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
        val v = call.request.queryParameters["limit"]?.toLongOrNull()
            ?: return@put call.respondText("", status = HttpStatusCode.BadRequest)
        core.setStorageLimit(if (v <= 0) FileStore.DEFAULT_LIMIT else v)
        call.reply()
    }
    post("/api/storage/clear") {
        if (!call.authorized()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        core.files.clear()
        call.reply()
    }
    delete("/api/storage") {
        if (!call.authorized()) return@delete call.respondText("", status = HttpStatusCode.Unauthorized)
        core.files.delete(call.request.queryParameters["sha"].orEmpty())
        call.reply()
    }
}
