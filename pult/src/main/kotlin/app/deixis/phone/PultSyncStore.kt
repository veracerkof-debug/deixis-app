package app.deixis.phone

import app.deixis.core.DefaultBibles
import app.deixis.core.DeixisJson
import app.deixis.core.FileRef
import app.deixis.core.sync.SyncEntry
import app.deixis.core.sync.SyncHash
import app.deixis.core.sync.SyncManifest
import app.deixis.core.sync.SyncStore
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/** Модули Библии пульта, как их видит синхронизация: только файлы (открытием и кэшем занимается [BibleLibrary]). */
interface SyncBibleFiles {
    /** Файлы модулей, лежащие сейчас в папке пульта. */
    fun files(): List<File>
    /** Поставить модуль [name] из проверенного файла [src] (прежний с тем же именем заменяется). false — не модуль Библии. */
    fun place(name: String, src: File): Boolean
    fun remove(name: String)
}

/** Метка удаления записи [id] (`item:…`, `setlist:…`, `theme:…`, `bible:…`) для глубинной синхронизации. Старые метки (год и старше) уходят. */
fun StoreData.withDeleted(id: String, at: Long = System.currentTimeMillis()): StoreData =
    copy(deleted = (deleted + (id to at)).filterValues { at - it < PultSyncStore.TOMBSTONE_TTL_MS })

/**
 * Данные пульта для глубинной синхронизации ([app.deixis.core.sync.SyncStore]) поверх [StoreData] и файлов.
 *
 * Записи (id → что): `item:<id>` — элемент библиотеки (без адреса файла: он свой у каждого устройства), `file:<id элемента>` —
 * файл элемента, `setlist:<id>`, `theme:<id>`, `settings` — настройки, `bible:<имя файла>` — модуль Библии.
 * Не уходит никогда: ключ экосистемы, регистрация и имя устройства ([LOCAL_SETTINGS]); PIN и ключ помощника в [StoreData]
 * не хранятся вовсе. Демо-материалы и встроенные переводы у каждого устройства свои. Удаления — метками ([StoreData.deleted]):
 * метка новее живой записи удаляет её, старее — запись «воскресает» (последняя правка побеждает).
 * Перед применением чужого — копия библиотеки ([backup]; не чаще раза в [BACKUP_WINDOW_MS]); если копия не вышла, ничего не применяется.
 * Принятый файл вместо своего не затирает прежний молча: прежний откладывается в `sync-prev/`.
 *
 * Зависимости — функции, а не Controller: поэтому слой проверяется без интерфейса. [edit] обязан выполнить правку целиком
 * до возврата (Controller переносит её на главный поток).
 */
class PultSyncStore(
    private val filesDir: File,
    private val read: () -> StoreData,
    private val edit: ((StoreData) -> StoreData) -> Unit,
    private val backup: (StoreData, String) -> Unit,
    private val bibles: SyncBibleFiles,
    /** Открыть файл элемента по его адресу; null — недоступен. */
    private val openUri: (String) -> InputStream?,
    /** Размер файла по адресу; 0 — неизвестен. */
    private val fileSize: (String) -> Long,
    /** Адрес файла из папки пульта в виде, который хранит элемент. */
    private val fileUri: (File) -> String,
    private val isDemo: (LibItem) -> Boolean = { it.demo },
    private val isDemoSetlist: (Setlist) -> Boolean = { false },
    /** Свободно на диске; по умолчанию — свободное место папки данных за вычетом запаса. */
    private val freeSpace: () -> Long = { filesDir.usableSpace - RESERVE_BYTES },
    /** Лимит памяти под чужие данные на этом устройстве (синхронизированные файлы и модули); null — без лимита. */
    private val limitBytes: () -> Long? = { null },
    /** Приведение чужих настроек к версии программы (роль, разделы). */
    private val normalizeSettings: (AppSettings) -> AppSettings = { it },
    /** Принято что-то снаружи библиотеки (модуль Библии): обновить то, что их кэширует. */
    private val onOutside: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) : SyncStore {
    private val lock = Any()
    private val syncedDir get() = File(filesDir, "synced")
    private val prevDir get() = File(filesDir, "sync-prev")
    private var lastBackupAt = 0L

    // Отпечатки тяжёлых файлов считаются один раз: по ключу «что и какого размера».
    private val shaCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val pendingRefs = HashMap<String, FileRef>()
    private var cachedData: StoreData? = null
    private var cachedBible: List<Triple<String, Long, Long>> = emptyList()
    private var cachedEntries: List<SyncEntry> = emptyList()

    // ——— Манифест ———

    override fun manifest(): SyncManifest = SyncManifest(deviceName(), entries(), freeBytes())

    private fun deviceName() = read().settings.deviceUid.ifEmpty { "device" }

    override fun entry(id: String): SyncEntry? = entries().firstOrNull { it.id == id }

    /** Сколько ещё можно принять: свободное место и, если задан, лимит под чужие данные. */
    fun freeBytes(): Long {
        val disk = freeSpace()
        val limit = limitBytes()?.let { it - usedBytes() } ?: Long.MAX_VALUE
        return minOf(disk, limit).coerceAtLeast(0L)
    }

    private fun usedBytes(): Long =
        (syncedDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }) + syncedBibles().sumOf { it.length() }

    private fun syncedBibles(): List<File> = bibles.files().filter { it.name !in DefaultBibles.FILES }

    private fun entries(): List<SyncEntry> = synchronized(lock) {
        val d = read()
        val bible = syncedBibles().sortedBy { it.name }
        // Данные неизменяемы: пока не сменился снимок и модули Библии, готовый список верен.
        val stamp = bible.map { Triple(it.name, it.length(), it.lastModified()) }
        if (cachedData === d && cachedBible == stamp) return cachedEntries
        val live = LinkedHashMap<String, SyncEntry>()
        for (item in d.items) {
            if (isDemo(item)) continue
            live["item:${item.id}"] = json("item", "item:${item.id}", itemStamp(item), encode(item))
            val uri = item.uri ?: continue
            if (item.kind !in FILE_KINDS) continue
            val size = d.hashes[item.id]?.size?.takeIf { it > 0 } ?: fileSize(uri).takeIf { it > 0 } ?: item.size
            if (size <= 0) continue
            val sha = fileSha(item, uri, size, d.hashes[item.id]) ?: continue
            live["file:${item.id}"] = SyncEntry("file:${item.id}", "file", itemStamp(item), size, sha)
        }
        // Пустой сетлист без правки — заготовка первого запуска: она есть у каждого устройства и на другие не расходится.
        for (s in d.setlists) if (!isDemoSetlist(s) && (s.items.isNotEmpty() || d.stamps["setlist:${s.id}"] != null)) live["setlist:${s.id}"] = json("setlist", "setlist:${s.id}", d.stamps["setlist:${s.id}"] ?: 0, encode(s))
        for (t in d.themes) if (!t.demo) live["theme:${t.id}"] = json("theme", "theme:${t.id}", d.stamps["theme:${t.id}"] ?: 0, encode(t.copy(builtIn = false)))
        if (d.settingsModified > 0) {
            val b = encodeSettings(d.settings)
            live["settings"] = SyncEntry("settings", "settings", d.settingsModified, b.size.toLong(), SyncHash.of(b))
        }
        for (f in bible) {
            val sha = shaCache.getOrPut("bible|${f.name}|${f.length()}|${f.lastModified()}") { SyncHash.of(f) }
            live["bible:${f.name}"] = SyncEntry("bible:${f.name}", "bible", f.lastModified(), f.length(), sha)
        }
        // Метки: новее живой записи — запись заменяется меткой; старее — метка не показывается (запись «воскресла»).
        val out = LinkedHashMap(live)
        for ((id, at) in d.deleted) {
            val own = live[id]
            if (own != null && own.modified > at) continue
            val kind = id.substringBefore(':')
            out[id] = SyncEntry(id, kind, at, 0, "", true)
            // Файл элемента удаляется вместе с ним.
            if (kind == "item") out["file:${id.substringAfter(':')}"] = SyncEntry("file:${id.substringAfter(':')}", "file", at, 0, "", true)
        }
        out.values.sortedBy { it.id }.also { cachedData = d; cachedBible = stamp; cachedEntries = it }
    }

    private fun itemStamp(i: LibItem) = i.modified.takeIf { it > 0 } ?: i.created

    private fun json(kind: String, id: String, stamp: Long, bytes: ByteArray) =
        SyncEntry(id, kind, stamp, bytes.size.toLong(), SyncHash.of(bytes))

    private fun fileSha(item: LibItem, uri: String, size: Long, known: FileRef?): String? {
        if (known != null && known.size == size && known.sha256.isNotEmpty()) return known.sha256
        val key = "file|${item.id}|$uri|$size"
        shaCache[key]?.let { return it }
        val sha = runCatching { openUri(uri)?.use { SyncHash.of(it) } }.getOrNull() ?: return null
        shaCache[key] = sha
        return sha
    }

    // ——— Содержимое ———

    private fun encode(i: LibItem) = DeixisJson.encodeToString(LibItem.serializer(), i.copy(uri = null, demo = false)).toByteArray()
    private fun encode(s: Setlist) = DeixisJson.encodeToString(Setlist.serializer(), s).toByteArray()
    private fun encode(t: Theme) = DeixisJson.encodeToString(Theme.serializer(), t).toByteArray()

    private fun encodeSettings(s: AppSettings): ByteArray = DeixisJson.encodeToString(AppSettings.serializer(), shared(s)).toByteArray()

    override fun open(id: String): InputStream? {
        val d = read()
        val key = id.substringAfter(':', "")
        return when (id.substringBefore(':')) {
            "item" -> d.items.firstOrNull { it.id == key && !isDemo(it) }?.let { ByteArrayInputStream(encode(it)) }
            "setlist" -> d.setlists.firstOrNull { it.id == key }?.let { ByteArrayInputStream(encode(it)) }
            "theme" -> d.themes.firstOrNull { it.id == key && !it.demo }?.let { ByteArrayInputStream(encode(it.copy(builtIn = false))) }
            "file" -> d.items.firstOrNull { it.id == key && !isDemo(it) }?.uri?.let { openUri(it) }
            "bible" -> syncedBibles().firstOrNull { it.name == key }?.inputStream()
            else -> if (id == "settings" && d.settingsModified > 0) ByteArrayInputStream(encodeSettings(d.settings)) else null
        }
    }

    // ——— Применение ———

    override fun apply(entry: SyncEntry, file: File?): Boolean = try {
        synchronized(lock) { applyLocked(entry, file) }
    } catch (e: Exception) {
        // i18n:off
        app.deixis.diag.Log.w("sync", "не принято «${entry.id}»", e)
        // i18n:on
        false
    }

    private fun applyLocked(entry: SyncEntry, file: File?): Boolean {
        val kind = entry.id.substringBefore(':')
        val key = entry.id.substringAfter(':', "")
        if (entry.id != "settings" && (key.isEmpty() || kind !in KINDS)) return false
        if (entry.deleted) return applyDeleted(kind, key, entry)
        val src = file ?: return false
        // Сначала разбор и проверки — ничего не тронуто; потом копия; потом замена.
        val need = (src.length() - ownSize(entry.id)).coerceAtLeast(0L)
        if (need > freeBytes()) return false
        return when {
            entry.id == "settings" -> parse(src) { DeixisJson.decodeFromString(AppSettings.serializer(), it) }?.let { incoming ->
                guarded { edit { d -> d.copy(settings = normalizeSettings(merged(incoming, d.settings)), settingsModified = entry.modified) } }
            } ?: false
            kind == "item" -> parse(src) { DeixisJson.decodeFromString(LibItem.serializer(), it) }?.takeIf { it.id == key && it.uri == null }?.let { inc ->
                guarded {
                    edit { d ->
                        val old = d.items.firstOrNull { it.id == key }
                        // Файл мог прийти раньше элемента и лечь под общим именем: теперь, когда название известно, он получает своё.
                        val synced = (if (old?.uri == null) syncedFile(key) else null)?.let { f ->
                            val want = File(f.parentFile, safeName(inc.title))
                            if (f.name != want.name && !want.exists() && f.renameTo(want)) want else f
                        }
                        val item = inc.copy(uri = old?.uri ?: synced?.let { fileUri(it) }, demo = false)
                        // Файл пришёл раньше элемента (записи идут по порядку id): его отпечаток ждал здесь.
                        val ref = pendingRefs.remove(key)?.takeIf { synced != null && d.hashes[key] == null }
                        d.copy(
                            hashes = if (ref != null) d.hashes + (key to ref.copy(mime = inc.mime ?: ref.mime)) else d.hashes,
                            items = if (old != null) d.items.map { if (it.id == key) item else it } else listOf(item) + d.items,
                            deleted = d.deleted - entry.id,
                        )
                    }
                }
            } ?: false
            kind == "setlist" -> parse(src) { DeixisJson.decodeFromString(Setlist.serializer(), it) }?.takeIf { it.id == key }?.let { inc ->
                guarded {
                    edit { d ->
                        d.copy(
                            setlists = if (d.setlists.any { it.id == key }) d.setlists.map { if (it.id == key) inc else it } else listOf(inc) + d.setlists,
                            deleted = d.deleted - entry.id,
                            stamps = d.stamps + (entry.id to entry.modified),
                        )
                    }
                }
            } ?: false
            kind == "theme" -> parse(src) { DeixisJson.decodeFromString(Theme.serializer(), it) }?.takeIf { it.id == key }?.let { inc ->
                val own = inc.copy(builtIn = false, demo = false)
                guarded {
                    edit { d ->
                        d.copy(
                            themes = if (d.themes.any { it.id == key }) d.themes.map { if (it.id == key) own else it } else d.themes + own,
                            deleted = d.deleted - entry.id,
                            stamps = d.stamps + (entry.id to entry.modified),
                        )
                    }
                }
            } ?: false
            kind == "file" -> applyFile(key, entry, src)
            kind == "bible" -> applyBible(key, entry, src)
            else -> false
        }
    }

    /** Копия библиотеки перед первым за окно применением чужого; не вышла — false, и применять нельзя. */
    private inline fun guarded(change: () -> Unit): Boolean {
        if (!ensureBackup()) return false
        change()
        return true
    }

    private fun ensureBackup(): Boolean {
        val t = now()
        if (lastBackupAt != 0L && t - lastBackupAt < BACKUP_WINDOW_MS) return true
        return runCatching { backup(read(), "before-sync") }.onSuccess { lastBackupAt = t }.isSuccess
    }

    private fun applyDeleted(kind: String, key: String, entry: SyncEntry): Boolean {
        if (!ensureBackup()) return false
        when {
            kind == "file" -> {
                // Метка файла приходит вместе с меткой элемента; сам элемент она не трогает, только снимает ссылку на присланный файл.
                val dir = File(syncedDir, safeDir(key))
                val uri = syncedFile(key)?.let { fileUri(it) }
                dir.deleteRecursively()
                if (uri != null) edit { d -> d.copy(items = d.items.map { if (it.id == key && it.uri == uri) it.copy(uri = null) else it }, hashes = d.hashes - key) }
            }
            kind == "item" -> {
                edit { d ->
                    d.copy(
                        items = d.items.filter { it.id != key },
                        setlists = d.setlists.map { s -> s.copy(items = s.items.filter { it != key }) },
                        recent = d.recent - key,
                        styles = d.styles.filterKeys { k -> k != "item:$key" && !k.startsWith("slide:$key:") },
                        hashes = d.hashes - key,
                        conversions = d.conversions - key,
                    ).withDeleted(entry.id, entry.modified)
                }
                File(syncedDir, safeDir(key)).deleteRecursively()
            }
            kind == "setlist" -> edit { d ->
                val rest = d.setlists.filter { it.id != key }
                d.copy(setlists = rest, active = if (d.active == key) rest.firstOrNull()?.id else d.active, styles = d.styles - "set:$key", stamps = d.stamps - entry.id).withDeleted(entry.id, entry.modified)
            }
            kind == "theme" -> edit { d -> d.copy(themes = d.themes.filter { it.id != key }, stamps = d.stamps - entry.id).withDeleted(entry.id, entry.modified) }
            kind == "bible" -> {
                if (!validBibleName(key)) return false
                bibles.remove(key)
                edit { d -> d.withDeleted(entry.id, entry.modified) }
                onOutside()
            }
            else -> return false
        }
        return true
    }

    private fun applyFile(itemId: String, entry: SyncEntry, src: File): Boolean {
        if (!ensureBackup()) return false
        val title = read().items.firstOrNull { it.id == itemId }?.title.orEmpty()
        val dir = File(syncedDir, safeDir(itemId)).apply { mkdirs() }
        val dest = File(dir, safeName(title))
        archive(dir.listFiles().orEmpty().filter { it.isFile })
        val tmp = File(dir, dest.name + ".part")
        src.copyTo(tmp, overwrite = true)
        if (tmp.length() != entry.size || !tmp.renameTo(dest)) { tmp.delete(); return false }
        val uri = fileUri(dest)
        edit { d ->
            val item = d.items.firstOrNull { it.id == itemId }
            if (item == null) { pendingRefs[itemId] = FileRef(entry.sha256, dest.name, entry.size, "application/octet-stream"); d } else d.copy(
                items = d.items.map { if (it.id == itemId) it.copy(uri = uri) else it },
                hashes = d.hashes + (itemId to FileRef(entry.sha256, dest.name, entry.size, item.mime ?: "application/octet-stream")),
                deleted = d.deleted - "file:$itemId",
            )
        }
        shaCache["file|$itemId|$uri|${entry.size}"] = entry.sha256
        return true
    }

    private fun applyBible(name: String, entry: SyncEntry, src: File): Boolean {
        if (!validBibleName(name)) return false
        if (!ensureBackup()) return false
        bibles.files().firstOrNull { it.name == name }?.let { archive(listOf(it), copy = true) }
        if (!bibles.place(name, src)) return false
        bibles.files().firstOrNull { it.name == name }?.setLastModified(entry.modified)
        edit { d -> d.copy(deleted = d.deleted - entry.id) }
        onOutside()
        return true
    }

    // ——— Мелочи ———

    private fun ownSize(id: String): Long = entries().firstOrNull { it.id == id && !it.deleted }?.size ?: 0L

    private fun syncedFile(itemId: String): File? =
        File(syncedDir, safeDir(itemId)).listFiles()?.firstOrNull { it.isFile && !it.name.endsWith(".part") }

    /** Прежнее содержимое — на шаг назад в `sync-prev/`, чтобы замена не стирала его молча. */
    private fun archive(files: List<File>, copy: Boolean = false) {
        if (files.isEmpty()) return
        prevDir.mkdirs()
        for (f in files) runCatching {
            val to = File(prevDir, f.name)
            if (copy) f.copyTo(to, overwrite = true) else { to.delete(); if (!f.renameTo(to)) { f.copyTo(to, overwrite = true); f.delete() } }
        }
    }

    private inline fun <T> parse(f: File, decode: (String) -> T): T? = runCatching { decode(f.readText()) }.getOrNull()

    private fun validBibleName(n: String) =
        n.endsWith(".SQLite3", ignoreCase = true) && n !in DefaultBibles.FILES && n.length <= 120 && NAME_OK.matches(n) && !n.contains("..")

    private fun safeDir(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80).ifEmpty { "_" }

    private fun safeName(title: String) = title.substringAfterLast('/').replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trim().take(100).ifEmpty { "file" }

    companion object {
        const val RESERVE_BYTES = 256L * 1024 * 1024
        const val BACKUP_WINDOW_MS = 5L * 60_000
        const val TOMBSTONE_TTL_MS = 365L * 24 * 60 * 60 * 1000
        private val KINDS = setOf("item", "file", "setlist", "theme", "bible")
        private val FILE_KINDS = setOf(Kind.PRESENTATION, Kind.VIDEO, Kind.PHOTO, Kind.FILE)
        private val NAME_OK = Regex("[\\p{L}\\p{N}._ -]+")

        /**
         * Что остаётся у устройства своим и не передаётся: ключ экосистемы, регистрация, имена устройства, вид работы, роль,
         * язык и сама синхронизация. Всё остальное в настройках общее.
         */
        val LOCAL_SETTINGS = listOf("ecosystemKey", "deviceUid", "registered", "ownerName", "nickname", "deviceLabel", "deepSync", "workMode", "role", "lang")

        /** Настройки в виде, который уходит с устройства: своё обнулено до значений по умолчанию, чтобы отпечатки на всех устройствах совпадали. */
        fun shared(s: AppSettings): AppSettings {
            val d = AppSettings()
            return s.copy(ecosystemKey = d.ecosystemKey, deviceUid = d.deviceUid, registered = d.registered, ownerName = d.ownerName,
                nickname = d.nickname, deviceLabel = d.deviceLabel, deepSync = d.deepSync, workMode = d.workMode, role = d.role, lang = d.lang)
        }

        /** Чужие настройки поверх своих: общее — от присланного, своё — остаётся своим. */
        fun merged(incoming: AppSettings, mine: AppSettings): AppSettings = incoming.copy(
            ecosystemKey = mine.ecosystemKey, deviceUid = mine.deviceUid, registered = mine.registered, ownerName = mine.ownerName,
            nickname = mine.nickname, deviceLabel = mine.deviceLabel, deepSync = mine.deepSync, workMode = mine.workMode, role = mine.role, lang = mine.lang,
        )
    }
}

/**
 * Проставляет миги правок: сетлистам и темам, которые отличаются от [before], и настройкам, если они изменились.
 * Миг, который правка выставила сама (принятое от другого устройства), не трогается. Нечего менять — возвращает [after] как есть.
 */
fun stampChanges(before: StoreData, after: StoreData, at: Long = System.currentTimeMillis()): StoreData {
    if (after === before || (before.setlists === after.setlists && before.themes === after.themes && before.settings === after.settings)) return after
    var stamps = after.stamps
    fun bump(id: String) { if (before.stamps[id] == after.stamps[id]) stamps = stamps + (id to at) }
    if (before.setlists !== after.setlists) {
        val old = before.setlists.associateBy { it.id }
        for (s in after.setlists) if (old[s.id] != s) bump("setlist:${s.id}")
    }
    if (before.themes !== after.themes) {
        val old = before.themes.associateBy { it.id }
        for (t in after.themes) if (old[t.id] != t) bump("theme:${t.id}")
    }
    val settingsAt = if (before.settings !== after.settings && before.settings != after.settings && before.settingsModified == after.settingsModified) at else after.settingsModified
    return if (stamps === after.stamps && settingsAt == after.settingsModified) after else after.copy(stamps = stamps, settingsModified = settingsAt)
}
