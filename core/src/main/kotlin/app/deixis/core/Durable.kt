package app.deixis.core

import app.deixis.diag.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/*
 * Надёжная запись небольших файлов настроек приёмника: временный файл рядом, fsync, атомарное переименование.
 * Обрыв питания или сбой посреди записи оставляет либо прежний файл, либо новый целиком, но не половину.
 * Чтение битого файла не молчит: строка в журнал и копия `.bad` рядом (чтобы разобрать), дальше — «как по умолчанию».
 */

private val tmpSeq = AtomicLong()

/** Записывает [bytes] в [file] целиком и надёжно. При сбое прежний файл цел, исключение пробрасывается. */
fun writeDurably(file: File, bytes: ByteArray) {
    file.absoluteFile.parentFile?.mkdirs()
    // Имя временного файла уникально: две записи одного файла из разных потоков не портят друг друга.
    val tmp = File(file.absoluteFile.parentFile, file.name + "." + tmpSeq.incrementAndGet() + ".tmp")
    try {
        FileOutputStream(tmp).use { it.write(bytes); it.flush(); it.fd.sync() }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            // Файловая система без атомарного переноса: обычная замена.
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        if (tmp.exists()) tmp.delete()
    }
}

fun writeDurably(file: File, text: String) = writeDurably(file, text.toByteArray(Charsets.UTF_8))

/** Как [writeDurably], но без исключения: false — не записалось (причина в журнале). */
fun tryWriteDurably(file: File, text: String, what: String = file.name): Boolean = try {
    writeDurably(file, text); true
} catch (e: Exception) {
    Log.w(Log.Tag.APP, "Не записан файл $what: ${e.message}")
    false
}

/** Откладывает нечитаемый [file] в `<имя>.bad` (прежняя копия затирается) и пишет причину в журнал. */
fun quarantine(file: File, what: String, cause: Throwable?) {
    Log.w(Log.Tag.APP, "Файл $what нечитаем${cause?.let { " (${it.javaClass.simpleName}: ${it.message})" }.orEmpty()}; копия — ${file.name}.bad, берутся значения по умолчанию")
    runCatching { file.copyTo(File(file.absoluteFile.parentFile, file.name + ".bad"), overwrite = true) }
}

/**
 * Читает и разбирает [file]. Нет файла — null. Не прочитался или [parse] отказал — копия `.bad`, строка в журнал и null:
 * сбой не превращается молча в «пусто».
 */
fun <T : Any> readDurably(file: File, what: String = file.name, parse: (String) -> T?): T? {
    if (!file.isFile) return null
    return try {
        parse(file.readText(Charsets.UTF_8))
    } catch (e: Exception) {
        quarantine(file, what, e)
        null
    }
}

/**
 * Идентификатор из файла или новый: пустой, нечитаемый или отсутствующий файл — создаётся заново (надёжно записывается),
 * так что пустой `id` не остаётся навсегда.
 */
fun loadOrCreateId(file: File, create: () -> String = { UUID.randomUUID().toString() }): String {
    val have = try {
        file.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        quarantine(file, file.name, e); null
    }
    if (have != null) return have
    return create().also { tryWriteDurably(file, it) }
}
