package app.deixis.core

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Кэш файлов приёмника. Файл лежит под именем своего SHA-256, недокачанный — с суффиксом `.part`.
 * Готовым файл становится только после проверки хэша. Старые файлы удаляются первыми, когда кэш переполнен.
 *
 * Метка «пишется» ([Writer]) у каждого файла одна. Оборванная передача её не запирает: новая передача с верным смещением
 * перехватывает метку, если прежний писатель молчит дольше [takeoverMs]; прежний перед каждой записью проверяет,
 * что метка всё ещё его, и уходит. Писатель, от которого нет ни байта дольше [idleMs], закрывается сторожем.
 */
class FileStore(
    private val dir: File,
    @Volatile var limitBytes: Long = DEFAULT_LIMIT,
    /** Сколько мс тела нет ни байта — передача закрывается (недокачка остаётся и докачивается). */
    private val idleMs: Long = IDLE_MS,
    /** Сколько мс писатель молчит, прежде чем новая передача может перехватить метку. */
    private val takeoverMs: Long = TAKEOVER_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** Папка хранилища (в ней же лежат загрузки из браузера). */
    val root: File get() = dir

    /** Писатель файла: чей это поток, когда пришёл последний байт, перехвачен ли он, закрыт ли сторожем. */
    private class Writer(val input: InputStream, @Volatile var lastByteAt: Long) {
        @Volatile var superseded = false
        @Volatile var timedOut = false
    }

    private val writing = ConcurrentHashMap<String, Writer>()
    private val stripes = Array(16) { Any() }
    private fun lockFor(key: String): Any = stripes[(key.hashCode() and Int.MAX_VALUE) % stripes.size]

    init {
        dir.mkdirs()
    }

    /**
     * Что сейчас на экране и не должно вытесняться новым файлом (показ, следующий слайд, наложения, логотип).
     * Задаёт приёмник.
     */
    @Volatile var protect: () -> Set<String> = { emptySet() }

    /** Готовый файл по хэшу; null — нет такого или это не хэш (имя от пульта не выходит за пределы кэша). */
    fun file(sha256: String): File? = if (isSha(sha256)) complete(sha256).takeIf { it.isFile } else null

    fun status(sha256: String): FileStatus {
        requireSha(sha256)
        val done = complete(sha256)
        if (done.isFile) return FileStatus(sha256, done.length(), true)
        return FileStatus(sha256, part(sha256).takeIf { it.isFile }?.length() ?: 0, false)
    }

    /**
     * Дописывает байты, начиная с [offset]. Смещение должно совпадать с уже полученным объёмом —
     * так докачка после обрыва не портит файл. Когда собрано [size] байт, файл проверяется.
     *
     * [guest] — файл шлёт гость «открытого экрана» или приглашённый докладчик: размер ограничен долей кэша
     * ([guestLimit]), чужие файлы ради него не вытесняются, место берётся только свободное.
     * Место освобождается по мере прихода байт, а не под заявленный размер: заявка «на 10 ГБ» без байтов ничего не стирает.
     */
    fun append(sha256: String, size: Long, offset: Long, input: InputStream, guest: Boolean = false): FileStatus {
        requireSha(sha256)
        require(size >= 0) { "size < 0" }
        if (complete(sha256).isFile) return status(sha256)
        if (guest && size > guestLimit()) throw StoreException("space", "Файл больше, чем гостю позволено передать")
        if (size > limitBytes) throw StoreException("space", "Файл больше, чем весь кэш приёмника")
        val key = sha256.lowercase()
        val part = part(key)
        val me = Writer(input, clock())
        val have: Long
        synchronized(lockFor(key)) {
            val old = writing[key]
            val len = if (part.isFile) part.length() else 0
            if (old != null) {
                if (clock() - old.lastByteAt < takeoverMs) throw StoreException("busy", "Файл уже передаётся")
                if (offset != len) throw StoreException("offset", "Ожидалось смещение $len, получено $offset")
                old.superseded = true
                runCatching { old.input.close() }
            } else if (offset != len) throw StoreException("offset", "Ожидалось смещение $len, получено $offset")
            // Метка занята теперь нами (своя недокачка не считается вытесняемой); полный размер проверяем сразу, ничего не удаляя.
            writing[key] = me
            try { ensureFeasible(size - len, evict = !guest) } catch (e: StoreException) { writing.remove(key, me); throw e }
            have = len
        }
        val guard = watch.scheduleWithFixedDelay({
            if (clock() - me.lastByteAt > idleMs) { me.timedOut = true; runCatching { input.close() } }
        }, (idleMs / 4).coerceAtLeast(20), (idleMs / 4).coerceAtLeast(20), java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
            try {
                FileOutputStream(part, true).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = have
                    var reserved = have
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (me.superseded) throw StoreException("busy", "Передачу перехватила другая")
                        if (total + n > size) throw StoreException("size", "Получено больше заявленного размера")
                        if (total + n > reserved) {
                            val want = maxOf(n.toLong(), RESERVE_STEP).coerceAtMost(size - reserved)
                            ensureSpace(want, evict = !guest)
                            reserved += want
                        }
                        synchronized(lockFor(key)) {
                            if (writing[key] !== me) throw StoreException("busy", "Передачу перехватила другая")
                            out.write(buf, 0, n)
                            me.lastByteAt = clock()
                        }
                        total += n
                    }
                }
            } catch (e: StoreException) {
                throw e
            } catch (e: Exception) {
                if (me.superseded) throw StoreException("busy", "Передачу перехватила другая")
                if (me.timedOut) throw StoreException("timeout", "Нет данных дольше ${idleMs / 1000} с")
                throw e
            }
            if (me.superseded || writing[key] !== me) throw StoreException("busy", "Передачу перехватила другая")
            if (part.length() == size) finish(key, part)
            return status(sha256)
        } finally {
            guard.cancel(false)
            writing.remove(key, me)
        }
    }

    /**
     * Принимает уже собранный файл [source] (хэш известен и проверен вызывающим, он считал его при записи):
     * переносит в кэш без копирования. Такой же файл уже есть — [source] просто удаляется.
     */
    fun adopt(sha256: String, source: File): FileStatus {
        requireSha(sha256)
        val done = complete(sha256)
        if (done.isFile) { source.delete(); return status(sha256) }
        val key = sha256.lowercase()
        val me = Writer(java.io.ByteArrayInputStream(ByteArray(0)), clock())
        synchronized(lockFor(key)) {
            val old = writing[key]
            if (old != null && clock() - old.lastByteAt < takeoverMs) throw StoreException("busy", "Файл уже передаётся")
            old?.let { it.superseded = true; runCatching { it.input.close() } }
            writing[key] = me
        }
        try {
            ensureSpace(source.length(), evict = true)
            try {
                java.nio.file.Files.move(source.toPath(), done.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                // Другая файловая система: копия, но только в этом редком случае.
                source.copyTo(done, overwrite = true)
                source.delete()
            }
            return status(sha256)
        } finally {
            writing.remove(key, me)
        }
    }

    /**
     * Удаляет файлы, которые не показывались дольше [maxAgeMs], и брошенные недокачки.
     * [keep] — то, что сейчас на экране: его не трогаем, даже если показ идёт очень долго.
     * Возвращает число удалённых файлов.
     */
    fun purgeOlderThan(maxAgeMs: Long, keep: Set<String> = emptySet(), now: Long = System.currentTimeMillis()): Int {
        var removed = 0
        val keepLower = keep.map { it.lowercase() }.toSet()
        dir.listFiles()?.forEach { f ->
            val sha = f.name.removeSuffix(".part").lowercase()
            if (!f.isFile || sha in keepLower || writing.containsKey(sha)) return@forEach
            if (now - f.lastModified() > maxAgeMs && f.delete()) removed++
        }
        return removed
    }

    /** Отмечает использование файла, чтобы очистка кэша удаляла давно не нужные. */
    fun touch(sha256: String) {
        if (isSha(sha256)) complete(sha256).takeIf { it.isFile }?.setLastModified(System.currentTimeMillis())
    }

    private fun finish(sha256: String, part: File) {
        val actual = sha256Of(part)
        if (!actual.equals(sha256, ignoreCase = true)) {
            part.delete()
            throw StoreException("hash", "Файл повреждён при передаче, нужно отправить заново")
        }
        if (!part.renameTo(complete(sha256))) throw StoreException("io", "Не удалось сохранить файл")
    }

    /** Файлы кэша, которые можно вытеснить: недокачки, которые сейчас не пишутся (первыми), и давно не показанные готовые. */
    private fun evictable(): List<File> {
        val keep = runCatching { protect() }.getOrDefault(emptySet()).map { it.lowercase() }.toSet()
        // Недокачанные загрузки из браузера (вложенная папка) не вытесняются: файлов-каталогов здесь нет.
        return dir.listFiles { f ->
            f.isFile && f.name.removeSuffix(".part").lowercase().let { it !in keep && !writing.containsKey(it) }
        }.orEmpty().sortedWith(compareBy<File>({ !it.name.endsWith(".part") }, { it.lastModified() }))
    }

    private fun usedAll(): Long = dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    /** Хватило бы места под [needed] байт, если вытеснить всё вытесняемое ([evict]) или ничего? Ничего не удаляет. */
    private fun ensureFeasible(needed: Long, evict: Boolean) {
        if (needed <= 0) return
        if (needed > limitBytes) throw StoreException("space", "Файл больше, чем весь кэш приёмника")
        val free = if (evict) evictable().sumOf { it.length() } else 0L
        if (usedAll() - free + needed > limitBytes) throw StoreException("space", "Не хватает места в кэше приёмника")
    }

    /**
     * Освобождает место под [needed] байт, удаляя сначала брошенные недокачки, затем давно не показанные файлы
     * ([evict] = false — гость: ничего не удаляется, берётся только свободное). Файл больше всего кэша
     * отклоняется сразу, ничего не удаляя; то, что на экране, и то, что сейчас пишется, не трогается.
     */
    @Synchronized
    private fun ensureSpace(needed: Long, evict: Boolean = true) {
        if (needed <= 0) return
        if (needed > limitBytes) throw StoreException("space", "Файл больше, чем весь кэш приёмника")
        var used = usedAll()
        if (evict && used + needed > limitBytes) {
            for (f in evictable()) {
                if (used + needed <= limitBytes) break
                val len = f.length()
                if (f.delete()) used -= len
            }
        }
        if (used + needed > limitBytes) throw StoreException("space", "Не хватает места в кэше приёмника")
    }

    /** Файл кэша для списка «Хранилище»: хэш, размер, когда последний раз показывали. */
    data class Entry(val sha: String, val size: Long, val usedAt: Long, val onScreen: Boolean)

    /** Занято готовыми файлами (без недокачек). */
    fun used(): Long = dir.listFiles { f -> f.isFile && !f.name.endsWith(".part") }?.sumOf { it.length() } ?: 0L

    /** Занято брошенными недокачками (которые сейчас не пишутся); «Очистить память» их удаляет. */
    fun abandonedBytes(): Long = abandonedParts().sumOf { it.length() }

    private fun abandonedParts(): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".part") && f.name.removeSuffix(".part").lowercase().let { k -> !writing.containsKey(k) } }.orEmpty().toList()

    fun entries(): List<Entry> {
        val keep = runCatching { protect() }.getOrDefault(emptySet()).map { it.lowercase() }.toSet()
        return dir.listFiles { f -> f.isFile && !f.name.endsWith(".part") && isSha(f.name) }.orEmpty()
            .map { Entry(it.name, it.length(), it.lastModified(), it.name in keep) }.sortedByDescending { it.size }
    }

    /** Удаляет один файл кэша (и его недокачку); то, что на экране или пишется сейчас, не трогает. */
    fun delete(sha256: String): Boolean {
        if (!isSha(sha256) || writing.containsKey(sha256.lowercase())) return false
        val keep = runCatching { protect() }.getOrDefault(emptySet()).map { it.lowercase() }
        if (sha256.lowercase() in keep) return false
        val dropped = part(sha256).takeIf { it.isFile }?.delete() ?: false
        return complete(sha256).delete() || dropped
    }

    /** Очищает кэш, кроме того, что на экране и что пишется сейчас; брошенные недокачки тоже уходят. Возвращает освобождённые байты. */
    fun clear(): Long {
        val done = entries().filter { !it.onScreen }.sumOf { e -> if (delete(e.sha)) e.size else 0L }
        val parts = abandonedParts().sumOf { f -> val n = f.length(); if (f.delete()) n else 0L }
        return done + parts
    }

    /** Сколько байт может передать один гость: не больше [GUEST_FILE_MAX] и не больше половины кэша. */
    fun guestLimit(): Long = minOf(GUEST_FILE_MAX, limitBytes / 2)

    private fun complete(sha256: String) = File(dir, sha256.lowercase())
    private fun part(sha256: String) = File(dir, sha256.lowercase() + ".part")

    private fun isSha(sha256: String) = SHA_RE.matches(sha256)

    private fun requireSha(sha256: String) {
        if (!isSha(sha256)) throw StoreException("sha", "Неверный идентификатор файла")
    }

    companion object {
        const val DEFAULT_LIMIT = 10L * 1024 * 1024 * 1024
        /** Нет байт тела столько мс — передача закрывается. */
        const val IDLE_MS = 30_000L
        /** Прежний писатель молчит столько мс — новая передача с верным смещением забирает метку. */
        const val TAKEOVER_MS = 2_000L
        /** Один гость передаёт файл не больше 4 ГБ (как загрузка из браузера, `WEB_FILE_LIMIT_BYTES`). */
        const val GUEST_FILE_MAX = 4L * 1024 * 1024 * 1024
        /** Место под файл освобождается порциями по столько байт по мере прихода данных. */
        private const val RESERVE_STEP = 8L * 1024 * 1024
        private val SHA_RE = Regex("^[0-9a-fA-F]{64}$")
        private val watch by lazy {
            java.util.concurrent.ScheduledThreadPoolExecutor(1) { r -> Thread(r, "deixis-store-idle").apply { isDaemon = true } }
                .apply { removeOnCancelPolicy = true }
        }
    }
}

class StoreException(val code: String, message: String) : Exception(message)

fun sha256Of(file: File): String = file.inputStream().use { sha256Of(it) }

fun sha256Of(input: InputStream): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        md.update(buf, 0, n)
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}
