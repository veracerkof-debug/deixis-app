package app.deixis.core

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Кэш файлов приёмника. Файл лежит под именем своего SHA-256, недокачанный — с суффиксом `.part`.
 * Готовым файл становится только после проверки хэша. Старые файлы удаляются первыми, когда кэш переполнен.
 */
class FileStore(private val dir: File, @Volatile var limitBytes: Long = DEFAULT_LIMIT) {

    /** Папка хранилища (в ней же лежат загрузки из браузера). */
    val root: File get() = dir

    private val writing = ConcurrentHashMap.newKeySet<String>()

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
     */
    fun append(sha256: String, size: Long, offset: Long, input: InputStream): FileStatus {
        requireSha(sha256)
        require(size >= 0) { "size < 0" }
        if (complete(sha256).isFile) return status(sha256)
        if (!writing.add(sha256)) throw StoreException("busy", "Файл уже передаётся")
        try {
            val part = part(sha256)
            val have = if (part.isFile) part.length() else 0
            if (offset != have) throw StoreException("offset", "Ожидалось смещение $have, получено $offset")
            ensureSpace(size - have)
            FileOutputStream(part, true).use { out ->
                val buf = ByteArray(64 * 1024)
                var total = have
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > size) throw StoreException("size", "Получено больше заявленного размера")
                    out.write(buf, 0, n)
                }
            }
            if (part.length() == size) finish(sha256, part)
            return status(sha256)
        } finally {
            writing.remove(sha256)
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
        if (!writing.add(sha256)) throw StoreException("busy", "Файл уже передаётся")
        try {
            ensureSpace(source.length())
            try {
                java.nio.file.Files.move(source.toPath(), done.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                // Другая файловая система: копия, но только в этом редком случае.
                source.copyTo(done, overwrite = true)
                source.delete()
            }
            return status(sha256)
        } finally {
            writing.remove(sha256)
        }
    }

    /**
     * Удаляет файлы, которые не показывались дольше [maxAgeMs], и брошенные недокачки.
     * [keep] — то, что сейчас на экране: его не трогаем, даже если показ идёт очень долго.
     * Возвращает число удалённых файлов.
     */
    fun purgeOlderThan(maxAgeMs: Long, keep: Set<String> = emptySet(), now: Long = System.currentTimeMillis()): Int {
        var removed = 0
        dir.listFiles()?.forEach { f ->
            val sha = f.name.removeSuffix(".part")
            if (!f.isFile || sha in keep || sha in writing) return@forEach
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

    /**
     * Освобождает место под [needed] байт, удаляя давно не показанные файлы. Файл больше всего кэша
     * отклоняется сразу, ничего не удаляя; то, что на экране, и то, что сейчас пишется, не трогается.
     */
    @Synchronized
    private fun ensureSpace(needed: Long) {
        if (needed <= 0) return
        if (needed > limitBytes) throw StoreException("space", "Файл больше, чем весь кэш приёмника")
        val keep = runCatching { protect() }.getOrDefault(emptySet()).map { it.lowercase() }.toSet()
        val files = dir.listFiles { f -> f.isFile && !f.name.endsWith(".part") && f.name !in keep && f.name !in writing }
            ?.sortedBy { it.lastModified() } ?: return
        // Недокачанные загрузки из браузера (вложенная папка) не вытесняются, поэтому и в расчёт вытеснения
        // не входят: иначе одна большая загрузка опустошала бы кэш. Их чистит своя очистка по времени.
        var used = dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0
        for (f in files) {
            if (used + needed <= limitBytes) break
            used -= f.length()
            f.delete()
        }
        if (used + needed > limitBytes) throw StoreException("space", "Не хватает места в кэше приёмника")
    }

    /** Файл кэша для списка «Хранилище»: хэш, размер, когда последний раз показывали. */
    data class Entry(val sha: String, val size: Long, val usedAt: Long, val onScreen: Boolean)

    /** Занято готовыми файлами (без недокачек). */
    fun used(): Long = dir.listFiles { f -> f.isFile && !f.name.endsWith(".part") }?.sumOf { it.length() } ?: 0L

    fun entries(): List<Entry> {
        val keep = runCatching { protect() }.getOrDefault(emptySet()).map { it.lowercase() }.toSet()
        return dir.listFiles { f -> f.isFile && !f.name.endsWith(".part") && isSha(f.name) }.orEmpty()
            .map { Entry(it.name, it.length(), it.lastModified(), it.name in keep) }.sortedByDescending { it.size }
    }

    /** Удаляет один файл кэша; то, что на экране или пишется сейчас, не трогает. */
    fun delete(sha256: String): Boolean {
        if (!isSha(sha256) || sha256.lowercase() in writing) return false
        val keep = runCatching { protect() }.getOrDefault(emptySet()).map { it.lowercase() }
        if (sha256.lowercase() in keep) return false
        return complete(sha256).delete()
    }

    /** Очищает кэш, кроме того, что на экране; возвращает освобождённые байты. */
    fun clear(): Long = entries().filter { !it.onScreen }.sumOf { e -> if (delete(e.sha)) e.size else 0L }

    private fun complete(sha256: String) = File(dir, sha256.lowercase())
    private fun part(sha256: String) = File(dir, sha256.lowercase() + ".part")

    private fun isSha(sha256: String) = SHA_RE.matches(sha256)

    private fun requireSha(sha256: String) {
        if (!isSha(sha256)) throw StoreException("sha", "Неверный идентификатор файла")
    }

    companion object {
        const val DEFAULT_LIMIT = 10L * 1024 * 1024 * 1024
        private val SHA_RE = Regex("^[0-9a-fA-F]{64}$")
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
