package app.deixis.core

import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BundledBookTest {
    private fun newKey() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        .private.encoded.let { Base64.getEncoder().encodeToString(it) }

    private val key = newKey()
    private val plain = "книга с ответами".repeat(100).toByteArray()

    @Test fun roundTrip() {
        val enc = BundledBook.encrypt(plain, key, "v1+otvety")
        assertTrue(BundledBook.isEncrypted(enc))
        assertFalse(enc.decodeToString().contains("книга"))
        assertContentEquals(plain, BundledBook.decrypt(enc, key, "v1+otvety"))
        // пробелы и переносы в ключе допустимы (вставка из буфера)
        assertContentEquals(plain, BundledBook.decrypt(enc, key.chunked(40).joinToString("\n") + "\n", "v1+otvety"))
    }

    @Test fun wrongKeyMissingKeyTamperedOrWrongVersionGiveNullNotGarbage() {
        val enc = BundledBook.encrypt(plain, key, "v1")
        assertNull(BundledBook.decrypt(enc, newKey(), "v1"))
        assertNull(BundledBook.decrypt(enc, "", "v1"))
        assertNull(BundledBook.decrypt(enc, "не base64!", "v1"))
        assertNull(BundledBook.decrypt(enc, key, "v2"))
        val bad = enc.copyOf().also { it[it.size - 3] = (it[it.size - 3] + 1).toByte() }
        assertNull(BundledBook.decrypt(bad, key, "v1"))
        assertNull(BundledBook.decrypt(plain, key, "v1"))
        assertNull(BundledBook.decrypt(enc.copyOf(10), key, "v1"))
    }

    /** Файл, записанный tools/book/encrypt-bundled.js (Node), открывается этим кодом: форматы совпадают. */
    @Test fun readsFileMadeByNodeTool() {
        val k = "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgv2gnKzn7G9NArgIyrXgzLE57MDrzbi3rIYZMRdHJfRShRANCAASBI3bTh8fpUOwQPChmaIdmXSnE5k9dvV3rR6y4izffSmWSpGw/13tCVGJkNa9mLvSxkVlMLCi2t5xpR4UhmmnP"
        val f = "RFhCSzGbGuyNXN5wrmFc7QmOoLYxTXqBbAKRL5a4jMk105t3LgoL+YTaPGJi/NrfRqNACWf3W4nxjMqThQR+3Mg7N9Oc+Sfu"
        val out = assertNotNull(BundledBook.decrypt(Base64.getDecoder().decode(f), k, "v1+otvety"))
        assertEquals("hello book gz bytes", GZIPInputStream(out.inputStream()).readBytes().decodeToString())
    }
}
