package app.deixis.core.sync

import app.deixis.core.DeixisJson
import app.deixis.core.Ecosystem
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Итог обмена с одним пиром: сколько записей взято и отдано, что ждёт согласия или места, сколько споров и сбоев. */
data class SyncReport(
    val peer: String,
    val pulled: Int = 0,
    val pushed: Int = 0,
    val waiting: List<WaitingItem> = emptyList(),
    val conflicts: Int = 0,
    val failed: Int = 0,
    /** Пир не отвечает или у него другой ключ (тогда он молча пропускается, это не ошибка оператору). */
    val error: String? = null,
)

/**
 * Клиент глубинной синхронизации: идёт к пиру с тем же ключом экосистемы, сравнивает манифесты ([SyncPlan.diff]),
 * тянет и отдаёт недостающее. Сбой одной записи не обрывает остальные и ничего не портит: принятое сначала целиком
 * ложится во временный файл, сверяется по размеру и SHA-256 и только потом идёт в хранилище ([SyncStore.apply]).
 * Сеть — только по действию оператора: клиент работает, пока включена «Глубокая синхронизация» или нажата «Синхронизировать».
 */
class SyncClient(
    private val store: SyncStore,
    private val key: () -> String?,
    private val deviceId: String,
    private val autoLimit: Long = SYNC_AUTO_LIMIT_BYTES,
    private val http: HttpClient = defaultHttp(),
    private val tmpDir: File? = null,
    /** Поиск пиров; в тестах подменяется. По умолчанию — mDNS. */
    private val findPeers: suspend () -> List<FoundSyncPeer> = { discover() },
) {
    /**
     * Обмен со всеми найденными пирами по очереди. [approved] — id тяжёлых записей, на передачу которых оператор согласился.
     * Свой id и пиры с другим ключом пропускаются.
     */
    suspend fun syncAll(approved: Set<String> = emptySet()): List<SyncReport> =
        findPeers().filter { it.id != deviceId }.distinctBy { it.id }.map { syncWith(it.host, it.port, approved, it.name) }

    /** Обмен с одним пиром по адресу. Манифест читается заново для каждого пира: предыдущий обмен мог его изменить. */
    suspend fun syncWith(host: String, port: Int, approved: Set<String> = emptySet(), name: String = "$host:$port"): SyncReport {
        val k = key()?.takeIf { Ecosystem.valid(it) } ?: return SyncReport(name, error = "no-key")
        val base = "http://$host:$port"
        val remote = try {
            val r = http.get("$base/api/sync/manifest") { auth(k) }
            if (r.status != HttpStatusCode.OK) return SyncReport(name, error = if (r.status == HttpStatusCode.Unauthorized) "other-key" else "http-${r.status.value}")
            DeixisJson.decodeFromString(SyncManifest.serializer(), r.bodyAsText())
        } catch (e: Exception) {
            return SyncReport(name, error = e.message ?: e.javaClass.simpleName)
        }
        val local = store.manifest()
        val plan = SyncPlan.diff(local, remote, autoLimit, approved)
        var pulled = 0
        var pushed = 0
        var failed = 0
        for (item in plan.pull) if (pull(base, k, item.entry)) pulled++ else failed++
        for (item in plan.push) if (push(base, k, item.entry, approved)) pushed++ else failed++
        app.deixis.diag.Log.i("sync", "обмен с «$name»: взято $pulled, отдано $pushed, ждёт ${plan.waiting.size}, споров ${plan.conflicts.size}, сбоев $failed")
        return SyncReport(name, pulled, pushed, plan.waiting, plan.conflicts.size, failed)
    }

    private suspend fun pull(base: String, k: String, e: SyncEntry): Boolean = try {
        if (e.deleted) {
            store.apply(e.copy(size = 0, sha256 = ""), null)
        } else {
            val tmp = File.createTempFile("sync-out", ".part", tmpDir)
            try {
                val got = http.prepareGet("$base/api/sync/pull") { auth(k); parameter("id", e.id) }.execute { resp ->
                    if (resp.status != HttpStatusCode.OK) return@execute -1L
                    withContext(Dispatchers.IO) {
                        resp.bodyAsChannel().toInputStream().use { input -> tmp.outputStream().use { copyLimited(input, it, e.size) } }
                    }
                }
                // Размер и отпечаток обязаны совпасть с манифестом: запись могла измениться на ходу.
                got == e.size && withContext(Dispatchers.IO) { SyncHash.of(tmp) } == e.sha256 && store.apply(e, tmp)
            } finally {
                tmp.delete()
            }
        }
    } catch (ex: Exception) {
        app.deixis.diag.Log.w("sync", "не удалось взять «${e.id}»", ex)
        false
    }

    private suspend fun push(base: String, k: String, e: SyncEntry, approved: Set<String>): Boolean = try {
        val r = http.post("$base/api/sync/push") {
            auth(k)
            parameter("id", e.id); parameter("kind", e.kind); parameter("modified", e.modified)
            parameter("size", e.size); parameter("sha256", e.sha256); parameter("deleted", if (e.deleted) "1" else "0")
            if (e.id in approved) parameter("approved", "1")
            if (!e.deleted) {
                // Тело потоком из хранилища: тяжёлый файл не грузится в память целиком.
                val input = store.open(e.id) ?: throw IllegalStateException("нет содержимого")
                setBody(object : OutgoingContent.ReadChannelContent() {
                    override val contentLength: Long = e.size
                    override val contentType: ContentType = ContentType.Application.OctetStream
                    override fun readFrom(): ByteReadChannel = input.toByteReadChannel()
                })
            }
        }
        // 409: у пира правка новее — не сбой, придёт при следующем обмене.
        r.status == HttpStatusCode.NoContent || r.status == HttpStatusCode.Conflict
    } catch (ex: Exception) {
        app.deixis.diag.Log.w("sync", "не удалось отдать «${e.id}»", ex)
        false
    }

    private fun io.ktor.client.request.HttpRequestBuilder.auth(k: String) {
        header(SYNC_SENDER_HEADER, deviceId)
        header(SYNC_PROOF_HEADER, Ecosystem.proof(k, deviceId))
    }

    fun close() = http.close()

    companion object {
        fun defaultHttp() = HttpClient(CIO) {
            install(HttpTimeout) {
                connectTimeoutMillis = 5_000
                socketTimeoutMillis = 60_000
                requestTimeoutMillis = 30 * 60_000
            }
        }

        /** Ждёт ответов mDNS [windowMs] и отдаёт найденных. */
        suspend fun discover(windowMs: Long = 3_000): List<FoundSyncPeer> {
            var last: List<FoundSyncPeer> = emptyList()
            withTimeoutOrNull(windowMs) { SyncDiscovery.browse().collect { last = it } }
            return last
        }
    }
}
