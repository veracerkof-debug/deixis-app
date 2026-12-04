package app.deixis.phone

import app.deixis.core.DevInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Запись на одно устройство в журнале устройств Deixis Dev: что известно о нём, даже когда оно сейчас не подключено.
 * Все поля имеют умолчания, неизвестные поля при чтении игнорируются — файл остаётся читаемым при смене версии.
 */
@Serializable
data class LedgerDevice(
    val id: String,
    val name: String = "",
    val platform: String = "",
    val edition: String = "",
    val appVersion: String = "",
    val address: String = "",
    val firstSeenAt: Long = 0,
    /** Последний миг, когда устройство было на связи (при подключении, обновлении и отключении). */
    val lastConnectedAt: Long = 0,
    /** Последняя синхронизация: глубокая или обмен Dev (снимок и журнал). */
    val lastSyncAt: Long = 0,
    /** Последний обмен Dev: снимок и журнал получены. */
    val lastDevAt: Long = 0,
    /** Последний снимок `GET /api/dev/info` (сырой JSON — чтобы смена формата не ломала остальное). */
    val infoJson: JsonElement? = null,
    val infoAt: Long = 0,
    /** Время последней записи журнала, уже сохранённой у пульта: следующий запрос идёт с неё. */
    val logSince: Long = 0,
    val logAt: Long = 0,
) {
    /** Время, по которому устройство «старое» или «свежее»: самое позднее из известных. */
    val lastSeen: Long get() = maxOf(lastConnectedAt, lastSyncAt, lastDevAt, infoAt, logAt, firstSeenAt)

    /** Снимок как объект; null — снимка нет или его формат устарел. */
    val info: DevInfo? get() = infoJson?.let { runCatching { LedgerJson.decodeFromJsonElement(DevInfo.serializer(), it) }.getOrNull() }
}

/** Что показывает страница: записи и какие устройства подключены сейчас (в памяти, не сохраняется). */
data class LedgerState(val devices: List<LedgerDevice> = emptyList(), val online: Set<String> = emptySet())

internal val LedgerJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

/**
 * Хранилище устройств Deixis Dev у пульта (`<dir>/ledger.json` + `<dir>/logs/<id>.txt`).
 * Пределы: до [MAX_DEVICES] устройств, хвост журнала каждого — до [MAX_LOG_BYTES], всё вместе — до [MAX_TOTAL_BYTES];
 * сверх предела вытесняется самое давнее устройство (подключённое сейчас и только что обновлённое — последними).
 * Повреждённый или неизвестной версии файл читается как пустой, не роняя пульт.
 */
class DeviceLedger(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private val items = LinkedHashMap<String, LedgerDevice>()
    private val online = HashSet<String>()
    private val _state = MutableStateFlow(LedgerState())
    val state: StateFlow<LedgerState> get() = _state

    init { load(); publish() }

    private val file: File get() = File(dir, "ledger.json")
    private val logDir: File get() = File(dir, "logs")

    fun devices(): List<LedgerDevice> = synchronized(lock) { items.values.toList() }
    fun device(id: String): LedgerDevice? = synchronized(lock) { items[id] }
    fun isOnline(id: String): Boolean = synchronized(lock) { id in online }

    /** Устройство подключилось (или подтверждено, что на связи). */
    fun connected(id: String, name: String, platform: String, appVersion: String, address: String = "", at: Long = now()) = synchronized(lock) {
        val d = touch(id, name, at)
        online += d.id
        items[d.id] = d.copy(
            platform = platform.ifBlank { d.platform }, appVersion = appVersion.ifBlank { d.appVersion },
            address = address.ifBlank { d.address }, lastConnectedAt = at,
        )
        commit(d.id)
    }

    /** Связь прервалась: последний миг «на связи» запоминается. */
    fun disconnected(id: String, at: Long = now()) = synchronized(lock) {
        val d = items[id] ?: return@synchronized
        online -= id
        items[id] = d.copy(lastConnectedAt = maxOf(d.lastConnectedAt, at))
        commit(id)
    }

    /** Свежий снимок устройства; ставит и время обмена Dev, и время синхронизации. */
    fun recordInfo(id: String, info: DevInfo, at: Long = now()) = synchronized(lock) {
        val d = items[id] ?: return@synchronized
        val json = runCatching { LedgerJson.encodeToJsonElement(DevInfo.serializer(), info) }.getOrNull()
        items[id] = d.copy(
            name = info.device.ifBlank { d.name }, platform = info.platform.ifBlank { d.platform },
            edition = info.edition.ifBlank { d.edition }, appVersion = info.appVersion.ifBlank { d.appVersion },
            infoJson = json ?: d.infoJson, infoAt = at, lastDevAt = at, lastSyncAt = maxOf(d.lastSyncAt, at),
            lastConnectedAt = if (id in online) maxOf(d.lastConnectedAt, at) else d.lastConnectedAt,
        )
        commit(id)
    }

    /**
     * Дописать к журналу устройства новые строки ([text]); [lastEntryAt] — время последней записи в них.
     * Хвост журнала держится не больше [MAX_LOG_BYTES]: лишнее спереди отбрасывается по границе строки.
     */
    fun appendLog(id: String, text: String, lastEntryAt: Long, at: Long = now()) = synchronized(lock) {
        val d = items[id] ?: return@synchronized
        if (text.isNotEmpty()) {
            val f = logFile(id)
            runCatching {
                f.parentFile?.mkdirs()
                val old = if (f.isFile) f.readText() else ""
                f.writeText(tail(if (old.isEmpty() || old.endsWith("\n")) old + text else old + "\n" + text, MAX_LOG_BYTES))
            }
        }
        items[id] = d.copy(logSince = maxOf(d.logSince, lastEntryAt), logAt = at)
        commit(id)
    }

    /** Журнал устройства (хвост); пусто — ничего не сохранено. */
    fun log(id: String): String = synchronized(lock) { logFile(id).takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }.orEmpty() }

    fun logFile(id: String): File = File(logDir, safe(id) + ".txt")

    /** Глубокая синхронизация с устройством: по id или по имени (у синхронизации свой id). Неизвестное устройство заводится. */
    fun synced(nameOrId: String, at: Long = now()) = synchronized(lock) {
        val d = items[nameOrId] ?: items.values.firstOrNull { it.name.equals(nameOrId, true) } ?: touch("$SYNC_PREFIX$nameOrId", nameOrId, at)
        items[d.id] = d.copy(lastSyncAt = maxOf(d.lastSyncAt, at))
        commit(d.id)
    }

    /** Убрать устройство и его журнал. */
    fun forget(id: String) = synchronized(lock) {
        drop(id)
        save(); publish()
    }

    /** Занято на диске: файл записей и журналы. */
    fun totalBytes(): Long = synchronized(lock) { total() }

    // ——— Внутреннее ———

    /** Найти или завести запись; запись синхронизации («sync:имя») перенимает настоящий id при подключении. */
    private fun touch(id: String, name: String, at: Long): LedgerDevice {
        items[id]?.let { return if (name.isNotBlank() && it.name != name) it.copy(name = name).also { n -> items[id] = n } else it }
        val twin = if (id.startsWith(SYNC_PREFIX)) null else items.values.firstOrNull { it.id.startsWith(SYNC_PREFIX) && it.name.equals(name, true) }
        if (twin != null) {
            items.remove(twin.id)
            val moved = logFile(twin.id)
            if (moved.isFile) runCatching { moved.renameTo(logFile(id)) }
            return twin.copy(id = id, name = name.ifBlank { twin.name }).also { items[id] = it }
        }
        return LedgerDevice(id = id, name = name, firstSeenAt = at).also { items[id] = it }
    }

    private fun commit(keep: String) {
        enforce(keep)
        save(); publish()
    }

    private fun publish() {
        _state.value = LedgerState(items.values.toList(), online.toSet())
    }

    private fun total(): Long = (if (file.isFile) file.length() else 0L) + (logDir.listFiles()?.sumOf { it.length() } ?: 0L)

    /** Пределы: число устройств и общий объём; вытесняется самое давнее, [keep] и подключённые — в последнюю очередь. */
    private fun enforce(keep: String) {
        fun victim() = items.values.filter { it.id != keep }.minWithOrNull(compareBy<LedgerDevice>({ it.id in online }, { it.lastSeen }))
        while (items.size > MAX_DEVICES) { val v = victim() ?: break; drop(v.id) }
        save()
        while (total() > MAX_TOTAL_BYTES) { val v = victim() ?: break; drop(v.id); save() }
    }

    private fun drop(id: String) { items.remove(id); online -= id; runCatching { logFile(id).delete() } }

    private fun load() {
        items.clear()
        val root = runCatching { LedgerJson.parseToJsonElement(file.readText()) }.getOrNull() ?: return
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> root["devices"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return
            else -> return
        }
        for (e in arr) {
            val d = runCatching { LedgerJson.decodeFromJsonElement(LedgerDevice.serializer(), e.jsonObject) }.getOrNull() ?: continue
            if (d.id.isNotBlank()) items[d.id] = d
        }
    }

    private fun save() {
        runCatching {
            dir.mkdirs()
            val body = LedgerJson.encodeToString(ListSerializer(LedgerDevice.serializer()), items.values.toList())
            val tmp = File(dir, "ledger.json.tmp")
            tmp.writeText("{\"v\":1,\"devices\":$body}")
            if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
        }
    }

    companion object {
        const val MAX_DEVICES = 50
        const val MAX_LOG_BYTES = 512 * 1024
        const val MAX_TOTAL_BYTES = 20L * 1024 * 1024
        private const val SYNC_PREFIX = "sync:"

        private fun safe(id: String) = id.map { if (it.isLetterOrDigit() || it in "-_") it else '_' }.joinToString("").take(80).ifEmpty { "device" }

        /** Хвост текста не больше [max] байт (UTF-8), начиная с целой строки. */
        internal fun tail(text: String, max: Int): String {
            if (text.toByteArray().size <= max) return text
            var s = text.takeLast(max)
            while (s.toByteArray().size > max) s = s.drop(maxOf(1, (s.toByteArray().size - max) / 2))
            val nl = s.indexOf('\n')
            return if (nl in 0 until s.length - 1) s.substring(nl + 1) else s
        }
    }
}

/** Строка журнала для просмотра: уровень (D/I/W/E) и текст; продолжения многострочной записи наследуют уровень. */
data class LedgerLine(val level: Char, val text: String)

object LedgerLog {
    private val head = Regex("""^\S+ ([DIWE]) \S+: """)

    fun parse(text: String): List<LedgerLine> {
        var lv = 'I'
        return text.lineSequence().filter { it.isNotEmpty() }.map { line ->
            head.find(line)?.let { lv = it.groupValues[1][0] }
            LedgerLine(lv, line)
        }.toList()
    }

    /** Фильтр: [minLevel] — D/I/W/E (не ниже), [query] — подстрока без учёта регистра. */
    fun filter(lines: List<LedgerLine>, minLevel: Char = 'D', query: String = ""): List<LedgerLine> {
        val order = "DIWE"
        val q = query.trim()
        return lines.filter { order.indexOf(it.level) >= order.indexOf(minLevel) && (q.isEmpty() || it.text.contains(q, true)) }
    }
}
