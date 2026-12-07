package app.deixis.phone

import app.deixis.core.Connection
import app.deixis.core.FileRef
import app.deixis.core.FileStatus
import app.deixis.core.UploadSource
import app.deixis.phone.Controller.Transfer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.InputStream

/**
 * Файлы на экранах (вынесено из Controller без изменения поведения): передача файла элемента на экран, «заранее»,
 * ход передач, сверка с тем, что уже лежит на экране.
 */
internal class FileTransfers(
    private val scope: CoroutineScope,
    private val data: kotlinx.coroutines.flow.StateFlow<StoreData>,
    private val edit: ((StoreData) -> StoreData) -> Unit,
    private val outs: () -> List<Output>,
    private val activeSet: () -> Setlist?,
    private val itemById: (String) -> LibItem?,
    private val messages: kotlinx.coroutines.flow.MutableSharedFlow<String>,
    private val sourceFor: suspend (String, LibItem) -> UploadSource,
) {
    val transfers = MutableStateFlow<Map<String, Transfer>>(emptyMap())
    private val speedMarks = java.util.concurrent.ConcurrentHashMap<String, LongArray>()

    /** Файл элемента на экране: хэш считается один раз, передача — только если файла там ещё нет. */
    suspend fun fileOn(o: Output, item: LibItem): FileRef {
        val known = data.value.hashes[item.id]
        if (known != null && known.sha256 in o.delivered) return known
        // Одна передача на файл и экран: листание во время передачи ждёт её, а не начинает вторую
        // (экран принимает файл один раз и вторую отклонил бы).
        val key = "${o.target.id}/${item.id}"
        val job = synchronized(sending) {
            sending[key]?.takeIf { it.isActive } ?: scope.async {
                try { sendFile(o, item) } finally { synchronized(sending) { sending.remove(key) } }
            }.also { sending[key] = it }
        }
        return job.await()
    }

    private val sending = mutableMapOf<String, Deferred<FileRef>>()
    private val WEAK_LINK_MS = 300
    private val WEAK_LINK_AHEAD = 2

    /**
     * Файлы элемента — на все подключённые экраны заранее, в фоне: в зале остаётся то, что там идёт,
     * а показ потом начинается сразу. Презентация с телефона, PDF, фото и видео.
     */
    fun sendAhead(item: LibItem): Int {
        if (!canSendAhead(item)) return 0
        val ready = outs().filter { it.client.connection.value is Connection.Connected }
        ready.forEach { o ->
            val key = "${o.target.id}/${item.id}"
            val sha = data.value.hashes[item.id]?.sha256
            if (sha != null && sha in o.delivered) return@forEach
            val job = scope.launch {
                var failures = 0
                try {
                    // Очередь переживает обрыв связи: пока экрана нет, она ждёт его возвращения (попытки не тратятся), потом
                    // докачивает с места обрыва. Отказ при живой связи — не больше [AHEAD_FAILURES] раз подряд.
                    while (isActive && o in outs()) {
                        transfers.update { if (key in it) it else it + (key to Transfer(item.id, o.target.id, o.target.name, item.title, 0, item.size, queued = true)) }
                        o.client.connection.first { it is Connection.Connected }
                        try {
                            // По одному файлу на экран: каждый доходит быстрее, чем все вместе по общему каналу.
                            o.ahead.withLock { fileOn(o, item) }
                            return@launch
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (o.client.connection.value !is Connection.Connected) continue
                            if (++failures >= AHEAD_FAILURES) { messages.emit("«${o.target.name}»: ${e.message}"); return@launch }
                            delay(AHEAD_RETRY_MS)
                        }
                    }
                } finally {
                    transfers.update { if (it[key]?.queued == true) it - key else it }
                }
            }
            o.aheadJobs += job
            job.invokeOnCompletion { o.aheadJobs -= job }
        }
        return ready.size
    }

    /** Все фото, видео и PDF выбранного сетлиста — на экраны заранее, по очереди. Возвращает, сколько файлов. */
    fun sendSetAhead(): Int {
        val ids = activeSet()?.items.orEmpty()
        val files = ids.mapNotNull(itemById).filter(::canSendAhead)
        if (outs().none { it.client.connection.value is Connection.Connected }) return -1
        // Связь слабая (отклик экрана ≥ 300 мс): заранее — только ближайшие файлы, остальные уйдут сами, когда понадобятся.
        val weak = outs().any { (it.client.latency.value ?: 0) >= WEAK_LINK_MS }
        val chosen = if (weak) files.take(WEAK_LINK_AHEAD) else files
        chosen.forEach { sendAhead(it) }
        if (weak && chosen.size < files.size) scope.launch { messages.emit(L.weakLinkGentle) }
        return chosen.size
    }

    /** У элемента есть файл, который экран хранит у себя: фото, видео, PDF. */
    fun canSendAhead(item: LibItem): Boolean = item.uri != null && when (item.kind) {
        Kind.PHOTO, Kind.VIDEO -> true
        Kind.PRESENTATION, Kind.FILE -> item.mime == "application/pdf"
        else -> false
    }

    private suspend fun sendFile(o: Output, item: LibItem): FileRef {
        val uri = item.uri ?: error(L.fileNotFound(item.title))
        val source = sourceFor(uri, item)
        // Запомненный хэш годится, пока размер файла тот же: файл пересохранили — хэш считается заново.
        var known = data.value.hashes[item.id]?.takeIf { source.size <= 0 || it.size == source.size }
        val key = "${o.target.id}/${item.id}"
        var shown = -1
        // Ход передачи: только вперёд и не чаще, чем меняется десятая доля процента.
        fun report(bytes: Long, preparing: Boolean) {
            val total = source.size
            val tenths = if (total > 0) (bytes * 1000 / total).toInt() else 1000
            if (!preparing && tenths <= shown) return
            if (!preparing) shown = tenths
            val before = transfers.value[key]
            if (before != null && !preparing && !before.preparing && bytes < before.sent) return
            // Скорость: раз в полсекунды, сглаживание — полоса не прыгает.
            var speed = before?.speed ?: 0L
            if (!preparing) {
                val now = System.currentTimeMillis()
                val mark = speedMarks.getOrPut(key) { longArrayOf(now, bytes) }
                if (now - mark[0] >= 500) {
                    val inst = (bytes - mark[1]).coerceAtLeast(0) * 1000 / (now - mark[0])
                    speed = if (speed == 0L) inst else (speed * 7 + inst * 3) / 10
                    mark[0] = now; mark[1] = bytes
                }
            }
            transfers.update { it + (key to Transfer(item.id, o.target.id, o.target.name, item.title, bytes, total, preparing, speed = speed)) }
        }
        o.syncing.value++
        try {
            report(0, preparing = true)
            // Хэш большого файла считается долго: показываем ход и запоминаем его сразу — второй экран
            // и проверка «что уже на экране» его не считают заново.
            var rehashed = known == null
            while (true) {
                val sha = known?.sha256 ?: withContext(Dispatchers.IO) {
                    var last = -1
                    source.open().use { input ->
                        hashWithProgress(input, source.size) { p -> if (p != last) { last = p; report(source.size * p / 100, preparing = true) } }
                    }
                }.also { sha -> edit { d -> d.copy(hashes = d.hashes + (item.id to FileRef(sha, source.name, source.size, source.mime))) } }
                try {
                    val ref = o.client.upload(source, sha256 = sha) { sent, _ -> report(sent, preparing = false) }
                    o.delivered += ref.sha256
                    noteStored(o, FileStatus(ref.sha256, ref.size, true))
                    return ref
                } catch (e: app.deixis.core.UploadRejectedException) {
                    // Экран не принял файл (хэш или размер не сошлись): запомненный хэш устарел. Сбрасывается и считается один раз заново.
                    if (rehashed || e.noSpace) throw e
                    rehashed = true
                    known = null
                    edit { d -> d.copy(hashes = d.hashes - item.id) }
                    o.delivered -= sha
                    shown = -1
                    report(0, preparing = true)
                }
            }
        } finally {
            o.syncing.value--
            speedMarks.remove(key)
            transfers.update { it - key }
        }
    }

    /** Что лежит на экранах: id экрана → хэш → сколько байт там уже есть. */
    val stored = MutableStateFlow<Map<String, Map<String, FileStatus>>>(emptyMap())

    private fun noteStored(o: Output, st: FileStatus) {
        val id = o.target.id
        stored.update { it + (id to (it[id].orEmpty() + (st.sha256 to st))) }
    }

    /**
     * Экран подключился: спросить, какие файлы библиотеки на нём уже есть (отправленные раньше
     * лежат там сутки). Целиком лежащие больше не передаются — показ начинается сразу.
     */
    fun refreshStored(o: Output) {
        o.refresh?.cancel()
        o.refresh = scope.launch {
            val hashes = data.value.items.filter(::canSendAhead).mapNotNull { data.value.hashes[it.id]?.sha256 }.distinct()
            if (hashes.isEmpty()) return@launch
            // Одним запросом: что на экране лежит целиком (память экрана). Без него (старый экран, нет прав) — по файлу, но пока связь жива.
            val onScreen = withContext(Dispatchers.IO) { try { o.client.storage() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null } }
                ?.files?.associateBy { it.sha.lowercase() }
            val inSet = activeSet()?.items.orEmpty().mapNotNull(itemById).mapNotNull { data.value.hashes[it.id]?.sha256?.lowercase() }.toSet()
            for (sha in hashes) {
                ensureActive()
                if (o.client.connection.value !is Connection.Connected) return@launch
                val file = onScreen?.get(sha.lowercase())
                if (file != null) { o.delivered += sha; noteStored(o, FileStatus(sha, file.size, true)); continue }
                // Целиком файла нет; обрывок (докачка) проверяется только у того, что нужно в ближайшем показе, а не у всей библиотеки.
                if (onScreen != null && sha.lowercase() !in inSet) { noteStored(o, FileStatus(sha, 0, false)); continue }
                val st = try { o.client.fileStatus(sha) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null } ?: continue
                if (st.complete) o.delivered += sha
                noteStored(o, st)
            }
        }
    }

    /** Как файл элемента лежит на подключённых экранах; null — у элемента нет такого файла или экранов нет. */
    fun onScreens(item: LibItem, screens: List<OutputView>, transfers: Map<String, Transfer>, stored: Map<String, Map<String, FileStatus>>): OnScreens? {
        if (!canSendAhead(item)) return null
        val online = screens.filter { it.state == OutState.ONLINE || it.state == OutState.SYNC }.filter { it.target.kind != Target.Kind.DLNA }
        if (online.isEmpty()) return null
        val sha = data.value.hashes[item.id]?.sha256
        val done = online.count { o -> sha != null && stored[o.target.id]?.get(sha)?.complete == true }
        val moving = online.mapNotNull { o -> transfers["${o.target.id}/${item.id}"] }
        val partial = sha != null && online.any { o -> stored[o.target.id]?.get(sha)?.let { !it.complete && it.bytes > 0 } == true }
        return OnScreens(online.size, done, moving.firstOrNull { !it.queued } ?: moving.firstOrNull(), partial)
    }
}

internal fun hashWithProgress(input: InputStream, size: Long, onProgress: (Int) -> Unit): String {
    val md = java.security.MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(1 shl 16)
    var done = 0L
    var last = -1
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        md.update(buf, 0, n)
        done += n
        val p = if (size > 0) (done * 100 / size).toInt() else 0
        if (p != last) { last = p; onProgress(p) }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/** Отправка «заранее»: сколько отказов подряд при живой связи терпится и пауза между ними. */
private const val AHEAD_FAILURES = 3
private const val AHEAD_RETRY_MS = 2_000L
