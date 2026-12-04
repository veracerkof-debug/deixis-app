package app.deixis.core.sync

import app.deixis.core.Ecosystem
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Лёгкий сервер глубинной синхронизации для устройств без пульта-сервера (телефон, ТВ). Поднимается только при включённой
 * «Глубокой синхронизации» и только когда задан ключ экосистемы; выключили — порт закрыт и объявление снято.
 * Без PIN: вход — доказательство HMAC от ключа ([syncAuthorized]), поэтому чужое устройство получает 401.
 * Ключ читается на каждый запрос ([key]): сменили ключ — старые доказательства перестают проходить сразу.
 */
class SyncHost(
    private val store: SyncStore,
    private val key: () -> String?,
    private val deviceId: String,
    private val deviceName: String,
    private val port: Int = 0,
    /** Объявлять ли в сети (в тестах без сети — нет). */
    private val advertise: Boolean = true,
    private val autoLimit: Long = SYNC_AUTO_LIMIT_BYTES,
    private val tmpDir: File? = null,
) {
    private var server: EmbeddedServer<*, *>? = null
    private var announce: AutoCloseable? = null

    /** Порт, на котором слушает сервер; 0 — не запущен. */
    @Volatile var boundPort: Int = 0
        private set

    val running: Boolean get() = server != null

    /** Запустить. null — ключа нет или он неверный: сервер не поднимается. Повторный вызов ничего не меняет. */
    @Synchronized
    fun start(): Int? {
        if (server != null) return boundPort
        if (key()?.let { Ecosystem.valid(it) } != true) return null
        val s = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            routing { syncRoutes(store, key, autoLimit, tmpDir) }
        }.start(wait = false)
        boundPort = runBlocking { s.engine.resolvedConnectors().first().port }
        server = s
        if (advertise) {
            announce = runCatching { SyncDiscovery.advertise(deviceId, deviceName, boundPort) }
                .onFailure { app.deixis.diag.Log.w("sync", "объявить синхронизацию в сети не удалось", it) }
                .getOrNull()
        }
        app.deixis.diag.Log.i("sync", "сервер синхронизации запущен, порт $boundPort")
        return boundPort
    }

    @Synchronized
    fun stop() {
        runCatching { announce?.close() }
        announce = null
        server?.stop(100, 500)
        server = null
        boundPort = 0
    }
}
