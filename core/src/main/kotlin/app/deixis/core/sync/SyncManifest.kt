package app.deixis.core.sync

import kotlinx.serialization.Serializable
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Одна запись манифеста: что есть у устройства. Ядро синхронизации не знает, что внутри (профиль, сетлист, модуль Библии,
 * тема, файл): [kind] — просто метка для показа, [id] — стабильный ключ, [sha256] — отпечаток содержимого.
 * Удалённое остаётся меткой ([deleted], tombstone): без содержимого, [size] = 0, [sha256] пустой; [modified] — миг удаления.
 */
@Serializable
data class SyncEntry(
    val id: String,
    val kind: String,
    val modified: Long,
    val size: Long,
    val sha256: String = "",
    val deleted: Boolean = false,
)

/**
 * Манифест устройства: все записи с метками удалений и сколько памяти устройство готово ещё принять ([freeBytes];
 * лимит ставится с главного устройства, Long.MAX_VALUE — без лимита). Передаётся как JSON.
 */
@Serializable
data class SyncManifest(
    val device: String,
    val entries: List<SyncEntry> = emptyList(),
    val freeBytes: Long = Long.MAX_VALUE,
    val v: Int = 1,
)

/** SHA-256 в шестнадцатеричном виде. */
object SyncHash {
    fun of(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun of(file: File): String = file.inputStream().use { of(it) }

    fun of(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return hex(md.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
