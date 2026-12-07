package app.deixis.core

import app.deixis.diag.Log
import app.deixis.diag.SystemInfo
import app.deixis.diag.SystemSnapshot
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable

/** Сколько записей журнала отдаётся за один запрос. */
private const val DEV_LOG_DEFAULT = 500
private const val DEV_LOG_MAX = 5_000

/** Сколько байт журнала-файла отдаётся целиком: хвост, если журнал больше. */
private const val DEV_LOG_FILE_DEFAULT = 8L * 1_048_576
private const val DEV_LOG_FILE_MAX = 32L * 1_048_576

/** Состояние журнала устройства: сколько занимает и какие у него пределы. */
@Serializable
data class DevLogStats(val diskUsed: Long, val diskLimit: Long, val memoryEntries: Int, val memoryLimit: Long, val minLevel: String)

/** Что Deixis Dev видит о подключённом устройстве: железо, память, диск, сеть, кто на связи, что показывается (без названий). */
@Serializable
data class DevInfo(
    val device: String,
    val platform: String,
    val appVersion: String,
    val edition: String,
    val system: SystemSnapshot,
    /** Файлы показа на устройстве: занято и лимит. */
    val storageUsed: Long,
    val storageLimit: Long,
    val connected: List<ConnectedRemote>,
    val viewers: Int,
    val showing: String,
    val log: DevLogStats,
    val at: Long,
)

/** Часть журнала устройства (из памяти): новые в конце. */
@Serializable
data class DevLog(val entries: List<Log.Entry>, val stats: DevLogStats, val at: Long)

/**
 * Маршруты администратора-разработчика (только токен Deixis Dev с проверенным ключом экосистемы, иначе 401):
 * GET /api/dev/info — устройство и его состояние; GET /api/dev/log?since=<мс>&level=<DEBUG|INFO|WARN|ERROR>&limit=&q= — журнал;
 * GET /api/dev/log/file?max=<байт> — файл журнала целиком (хвост не больше max).
 * Журнал не содержит названий и текстов материалов; маршруты ничего не меняют (питание — в отдельных маршрутах за той же проверкой).
 */
internal fun Route.devRoutes(core: ReceiverCore, dev: ApplicationCall.() -> Boolean) {
    get("/api/dev/info") {
        if (!call.dev()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        call.response.header("Cache-Control", "no-store")
        call.respondText(DeixisJson.encodeToString(DevInfo.serializer(), core.devInfo()), ContentType.Application.Json)
    }
    get("/api/dev/log") {
        if (!call.dev()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val q = call.request.queryParameters
        val body = core.devLog(
            since = q["since"]?.toLongOrNull() ?: 0L,
            level = Log.Level.parse(q["level"]) ?: Log.Level.DEBUG,
            limit = (q["limit"]?.toIntOrNull() ?: DEV_LOG_DEFAULT).coerceIn(1, DEV_LOG_MAX),
            text = q["q"],
        )
        call.response.header("Cache-Control", "no-store")
        call.respondText(DeixisJson.encodeToString(DevLog.serializer(), body), ContentType.Application.Json)
    }
    get("/api/dev/log/file") {
        if (!call.dev()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val max = (call.request.queryParameters["max"]?.toLongOrNull() ?: DEV_LOG_FILE_DEFAULT).coerceIn(1_024L, DEV_LOG_FILE_MAX)
        call.response.header("Content-Disposition", "attachment; filename=\"deixis-${core.info.platform}-log.txt\"")
        call.response.header("Cache-Control", "no-store")
        call.respondText(Log.fullText(max), ContentType.Text.Plain.withParameter("charset", "utf-8"))
    }
}

private fun logStats() = Log.limits.let { l ->
    DevLogStats(Log.diskUsed(), l.diskBytes, Log.recent(Int.MAX_VALUE).size, l.memoryBytes, l.minLevel.name)
}

/** Сводка устройства для Deixis Dev. */
fun ReceiverCore.devInfo(): DevInfo = DevInfo(
    device = deviceSettings.settings.value.name.ifBlank { info.name },
    platform = info.platform,
    appVersion = info.appVersion,
    edition = edition,
    system = SystemInfo.snapshot(files.root),
    storageUsed = files.used(),
    storageLimit = files.limitBytes,
    connected = peers.state.value.connected,
    viewers = state.value.viewers,
    showing = state.value.content.logLabel(),
    log = logStats(),
    at = System.currentTimeMillis(),
)

/** Выборка журнала для Deixis Dev. */
fun ReceiverCore.devLog(since: Long = 0L, level: Log.Level = Log.Level.DEBUG, limit: Int = DEV_LOG_DEFAULT, text: String? = null): DevLog =
    DevLog(Log.query(since, level, limit, text), logStats(), System.currentTimeMillis())

/**
 * Как показ выглядит в журнале: вид и размеры, без названий и текстов материалов (песни, слайды, имена файлов — частное дело
 * оператора). Файл — коротким отпечатком.
 */
fun Content?.logLabel(): String = when (this) {
    null -> "ничего (чёрный)"
    is TextContent -> "текст, ${text.length} зн."
    is PdfContent -> "PDF, страница $page, файл ${file.sha256.take(8)}"
    else -> {
        val kind = javaClass.simpleName.removeSuffix("Content").lowercase()
        val fs = files
        if (fs.isEmpty()) kind else "$kind, файлов ${fs.size}, ${fs.sumOf { it.size } / 1024} КБ (${fs.joinToString(",") { it.sha256.take(8) }})"
    }
}

/** Что экран добавляет к строке «перф» журнала раз в 30 с: кто на связи и что в зале (без названий). */
fun ReceiverCore.logExtra(): String =
    "пультов ${peers.state.value.connected.size} · зрителей ${state.value.viewers} · в зале: ${state.value.content.logLabel()}"
