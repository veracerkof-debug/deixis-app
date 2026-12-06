package app.deixis.core

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveStream
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import java.io.File
import kotlinx.serialization.Serializable

/** Запись о файле или папке в данных программы на устройстве. */
@Serializable
data class DevFileEntry(val name: String, val dir: Boolean, val size: Long, val modified: Long)

/** Содержимое папки данных устройства. */
@Serializable
data class DevFileList(val path: String, val entries: List<DevFileEntry>)

private const val DEV_FILE_MAX = 512L * 1_048_576

/**
 * Файлы данных программы на устройстве — для Deixis Dev (только токен администратора по подписи автора или PIN):
 * GET /api/dev/files?path= — список папки или содержимое файла; PUT — записать файл (папки создаются); DELETE — удалить.
 * Корень — папка данных программы (над файлами показа); выйти за неё нельзя. Каждая запись и удаление идут в журнал.
 */
internal fun Route.devFilesRoutes(core: ReceiverCore, dev: ApplicationCall.() -> Boolean) {
    val root = (core.files.root.parentFile ?: core.files.root).canonicalFile
    fun resolve(rel: String?): File? {
        val f = File(root, rel.orEmpty().trimStart('/', '\\')).canonicalFile
        return if (f == root || f.path.startsWith(root.path + File.separator)) f else null
    }
    fun relOf(f: File) = f.relativeTo(root).path.replace(File.separatorChar, '/')

    get("/api/dev/files") {
        if (!call.dev()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val f = resolve(call.request.queryParameters["path"]) ?: return@get call.respondText("", status = HttpStatusCode.BadRequest)
        when {
            f.isDirectory -> call.respondText(
                DeixisJson.encodeToString(DevFileList.serializer(), DevFileList(relOf(f), f.listFiles().orEmpty().sortedBy { it.name }
                    .map { DevFileEntry(it.name, it.isDirectory, if (it.isFile) it.length() else 0L, it.lastModified()) })),
                ContentType.Application.Json,
            )
            f.isFile -> if (f.length() > DEV_FILE_MAX) call.respondText("", status = HttpStatusCode.PayloadTooLarge) else call.respondBytes(f.readBytes(), ContentType.Application.OctetStream)
            else -> call.respondText("", status = HttpStatusCode.NotFound)
        }
    }
    put("/api/dev/files") {
        if (!call.dev()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
        val f = resolve(call.request.queryParameters["path"])?.takeIf { it != root && !it.isDirectory }
            ?: return@put call.respondText("", status = HttpStatusCode.BadRequest)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".part")
        tmp.outputStream().use { out -> call.receiveStream().use { it.copyTo(out) } }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        app.deixis.diag.Log.i(app.deixis.diag.Log.Tag.CONN, "Dev записал файл ${relOf(f)} (${f.length()} Б)")
        call.respondText("", status = HttpStatusCode.NoContent)
    }
    delete("/api/dev/files") {
        if (!call.dev()) return@delete call.respondText("", status = HttpStatusCode.Unauthorized)
        val f = resolve(call.request.queryParameters["path"])?.takeIf { it != root }
            ?: return@delete call.respondText("", status = HttpStatusCode.BadRequest)
        val ok = if (f.isDirectory) f.deleteRecursively() else f.delete()
        app.deixis.diag.Log.i(app.deixis.diag.Log.Tag.CONN, "Dev удалил ${relOf(f)}: $ok")
        call.respondText("", status = if (ok) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
    }
}
