package app.deixis.core.sync

import app.deixis.core.DeixisJson
import app.deixis.core.Ecosystem
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.utils.io.writeFully
import java.io.File

/** Заголовки доказательства: имя отправителя и `eco:<hmac>` от него и текущей минуты ([Ecosystem.proof]). */
const val SYNC_SENDER_HEADER = "X-Deixis-Sender"
const val SYNC_PROOF_HEADER = "X-Deixis-Proof"

/** Верно ли доказательство ключом экосистемы. Без ключа не пускается никто. Не PIN: PIN виден всем в зале. */
internal fun ApplicationCall.syncAuthorized(key: String?): Boolean {
    val k = key?.takeIf { Ecosystem.valid(it) } ?: return false
    val sender = request.header(SYNC_SENDER_HEADER)?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return false
    val proof = request.header(SYNC_PROOF_HEADER) ?: return false
    return Ecosystem.verify(k, sender, proof)
}

/**
 * Маршруты глубинной синхронизации (защита — HMAC экосистемы, [syncAuthorized]):
 * - GET `/api/sync/manifest` — [SyncManifest] этого устройства;
 * - GET `/api/sync/pull?id=` — содержимое записи (404 — нет, 410 — удалена);
 * - POST `/api/sync/push?id&kind&modified&size&sha256&deleted&approved` — тело — содержимое. 204 принято или уже есть;
 *   401 чужой ключ; 400 не сошлись размер или отпечаток; 409 у этого устройства правка новее;
 *   413 тяжелее порога без согласия; 507 не хватает памяти; 500 хранилище не приняло.
 */
internal fun Route.syncRoutes(
    store: SyncStore,
    key: () -> String?,
    autoLimit: Long = SYNC_AUTO_LIMIT_BYTES,
    tmpDir: File? = null,
) {
    get("/api/sync/manifest") {
        if (!call.syncAuthorized(key())) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val m = runCatching { store.manifest() }.getOrNull()
            ?: return@get call.respondText("", status = HttpStatusCode.InternalServerError)
        call.respondText(DeixisJson.encodeToString(SyncManifest.serializer(), m), ContentType.Application.Json)
    }
    get("/api/sync/pull") {
        if (!call.syncAuthorized(key())) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val id = call.request.queryParameters["id"].orEmpty()
        val e = runCatching { store.entry(id) }.getOrNull()
            ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        if (e.deleted) return@get call.respondText("", status = HttpStatusCode.Gone)
        val input = runCatching { store.open(id) }.getOrNull()
            ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        call.respondBytesWriter(ContentType.Application.OctetStream) {
            input.use { s ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    writeFully(buf, 0, n)
                }
            }
        }
    }
    post("/api/sync/push") {
        if (!call.syncAuthorized(key())) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val q = call.request.queryParameters
        val entry = SyncEntry(
            id = q["id"]?.takeIf { it.isNotEmpty() } ?: return@post call.respondText("", status = HttpStatusCode.BadRequest),
            kind = q["kind"].orEmpty(),
            modified = q["modified"]?.toLongOrNull() ?: return@post call.respondText("", status = HttpStatusCode.BadRequest),
            size = q["size"]?.toLongOrNull()?.takeIf { it >= 0 } ?: return@post call.respondText("", status = HttpStatusCode.BadRequest),
            sha256 = q["sha256"].orEmpty(),
            deleted = q["deleted"] == "1",
        )
        val own = runCatching { store.entry(entry.id) }.getOrNull()
        if (!SyncPlan.incomingWins(own, entry)) {
            // Уже то же самое — не ошибка; своя правка новее — отказ, отправитель возьмёт её при следующем обмене.
            val same = SyncPlan.decide(own, entry) == SyncPlan.Side.NONE
            return@post call.respondText("", status = if (same) HttpStatusCode.NoContent else HttpStatusCode.Conflict)
        }
        if (entry.deleted) {
            val ok = runCatching { store.apply(entry.copy(size = 0, sha256 = ""), null) }.getOrDefault(false)
            return@post call.respondText("", status = if (ok) HttpStatusCode.NoContent else HttpStatusCode.InternalServerError)
        }
        if (entry.size > autoLimit && q["approved"] != "1") return@post call.respondText("", status = HttpStatusCode.PayloadTooLarge)
        val need = (entry.size - (own?.takeIf { !it.deleted }?.size ?: 0L)).coerceAtLeast(0L)
        val free = runCatching { store.manifest().freeBytes }.getOrDefault(0L)
        if (need > free) return@post call.respondText("", status = HttpStatusCode.InsufficientStorage)
        val tmp = File.createTempFile("sync-in", ".part", tmpDir)
        try {
            val written = call.receiveChannel().toInputStream().use { input ->
                tmp.outputStream().use { out -> copyLimited(input, out, entry.size) }
            }
            if (written != entry.size || SyncHash.of(tmp) != entry.sha256) {
                return@post call.respondText("", status = HttpStatusCode.BadRequest)
            }
            val ok = runCatching { store.apply(entry, tmp) }.getOrDefault(false)
            call.respondText("", status = if (ok) HttpStatusCode.NoContent else HttpStatusCode.InternalServerError)
        } finally {
            tmp.delete()
        }
    }
}

/** Копирует не больше [limit] + 1 байта: лишнее видно по результату и не пишется на диск. */
internal fun copyLimited(input: java.io.InputStream, out: java.io.OutputStream, limit: Long): Long {
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (total <= limit) {
        val n = input.read(buf, 0, minOf(buf.size.toLong(), limit + 1 - total).toInt())
        if (n < 0) break
        out.write(buf, 0, n)
        total += n
    }
    return total
}
