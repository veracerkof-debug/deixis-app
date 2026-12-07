package app.deixis.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Книга с ответами, вшитая в Dev-APK, лежит зашифрованной (AES-256-GCM): APK и репозиторий публичны.
 * Ключ шифрования выводится (HKDF-SHA256) из закрытого ключа автора — того, что вставляется в Dev «Лицензии → Ключ автора».
 * Формат файла: `DXBK1` + nonce (12 байт) + шифртекст с тегом GCM; в AAD идёт строка версии (textbook.version),
 * поэтому подмена версии рядом с файлом тоже ломает расшифровку. Содержимое — gzip книги.
 * Тот же формат пишет `tools/book/encrypt-bundled.js`.
 */
object BundledBook {
    private val MAGIC = "DXBK1".toByteArray(Charsets.US_ASCII)
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private val SALT = "deixis-bundled-book-v1".toByteArray()
    private val INFO = "aes-256-gcm".toByteArray()

    /** Зашифрован ли файл (по началу потока; поток возвращается к началу — нужен `markSupported`). */
    fun isEncrypted(head: ByteArray): Boolean = head.size >= MAGIC.size && head.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    /** Читает весь поток целиком; null — поток пуст. */
    fun readAll(input: InputStream): ByteArray = ByteArrayOutputStream().also { input.use { s -> s.copyTo(it) } }.toByteArray()

    /** Ключ AES из закрытого ключа автора (Base64 PKCS#8, пробелы и переносы допустимы); null — это не Base64. */
    fun deriveKey(authorKeyB64: String): ByteArray? = runCatching {
        val ikm = Base64.getMimeDecoder().decode(authorKeyB64.trim())
        require(ikm.size >= 32)
        val prk = hmac(SALT, ikm)
        hmac(prk, INFO + byteArrayOf(1)) // HKDF-Expand, один блок = 32 байта
    }.getOrNull()

    fun encrypt(plain: ByteArray, authorKeyB64: String, version: String, nonce: ByteArray = SecureRandom().generateSeed(NONCE)): ByteArray {
        val key = requireNotNull(deriveKey(authorKeyB64)) { "bad key" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        c.updateAAD(version.trim().toByteArray())
        return MAGIC + nonce + c.doFinal(plain)
    }

    /** Расшифровка; null — файл не в этом формате, ключ неверный или данные повреждены (мусор не возвращается никогда). */
    fun decrypt(data: ByteArray, authorKeyB64: String, version: String): ByteArray? = runCatching {
        if (!isEncrypted(data) || data.size < MAGIC.size + NONCE + TAG_BITS / 8) return null
        val key = deriveKey(authorKeyB64) ?: return null
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, data.copyOfRange(MAGIC.size, MAGIC.size + NONCE)))
        c.updateAAD(version.trim().toByteArray())
        c.doFinal(data, MAGIC.size + NONCE, data.size - MAGIC.size - NONCE)
    }.getOrNull()

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}
