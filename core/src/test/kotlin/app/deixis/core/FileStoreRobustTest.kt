package app.deixis.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Отдаёт [first] байт, потом молчит, пока поток не закроют (тогда — IOException), как оборванное соединение. */
private class Stalling(private val first: ByteArray) : InputStream() {
    private var pos = 0
    private val closed = CountDownLatch(1)
    override fun read(): Int = throw UnsupportedOperationException()
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (pos < first.size) {
            val n = minOf(len, first.size - pos)
            System.arraycopy(first, pos, b, off, n); pos += n
            return n
        }
        closed.await()
        throw IOException("закрыто")
    }
    override fun close() = closed.countDown()
}

class FileStoreRobustTest {
    private val dir = createTempDirectory("store").toFile()
    private val data = Random(7).nextBytes(300_000)
    private val sha = sha256Of(data.inputStream())

    @Test
    fun newTransferTakesOverStalledOne() {
        val store = FileStore(dir, takeoverMs = 100, idleMs = 60_000)
        val old = Stalling(data.copyOfRange(0, 1000))
        var oldError: Throwable? = null
        val t = thread { try { store.append(sha, data.size.toLong(), 0, old) } catch (e: Throwable) { oldError = e } }
        while (store.status(sha).bytes < 1000) Thread.sleep(10)
        // Пока прежний только что писал — метка занята.
        assertEquals("busy", assertFailsWith<StoreException> { store.append(sha, data.size.toLong(), 1000, data.copyOfRange(1000, data.size).inputStream()) }.code)
        Thread.sleep(250)
        val done = store.append(sha, data.size.toLong(), 1000, data.copyOfRange(1000, data.size).inputStream())
        assertTrue(done.complete)
        t.join(5_000)
        assertEquals("busy", (oldError as? StoreException)?.code, "прежний писатель уходит, файл не портит: $oldError")
        assertTrue(store.file(sha)!!.readBytes().contentEquals(data))
    }

    @Test
    fun takeoverNeedsTheRightOffset() {
        val store = FileStore(dir, takeoverMs = 50, idleMs = 60_000)
        val old = Stalling(data.copyOfRange(0, 500))
        val t = thread { runCatching { store.append(sha, data.size.toLong(), 0, old) } }
        while (store.status(sha).bytes < 500) Thread.sleep(10)
        Thread.sleep(150)
        assertEquals("offset", assertFailsWith<StoreException> { store.append(sha, data.size.toLong(), 0, data.inputStream()) }.code)
        old.close(); t.join(5_000)
    }

    @Test
    fun idleBodyIsClosedAndMarkerFreed() {
        val store = FileStore(dir, idleMs = 200, takeoverMs = 60_000)
        val e = assertFailsWith<StoreException> { store.append(sha, data.size.toLong(), 0, Stalling(data.copyOfRange(0, 100))) }
        assertEquals("timeout", e.code)
        assertEquals(100, store.status(sha).bytes, "принятое остаётся для докачки")
        // Метка свободна сразу: докачка идёт без ожидания.
        assertTrue(store.append(sha, data.size.toLong(), 100, data.copyOfRange(100, data.size).inputStream()).complete)
    }

    @Test
    fun markerIsCaseInsensitive() {
        val store = FileStore(dir, takeoverMs = 60_000)
        val gate = Stalling(data.copyOfRange(0, 10))
        val t = thread { runCatching { store.append(sha.uppercase(), data.size.toLong(), 0, gate) } }
        while (store.status(sha).bytes < 10) Thread.sleep(10)
        assertEquals("busy", assertFailsWith<StoreException> { store.append(sha, data.size.toLong(), 10, data.inputStream()) }.code)
        assertFalse(store.delete(sha), "пишущийся файл не удаляется ни в каком регистре")
        gate.close(); t.join(5_000)
    }

    @Test
    fun abandonedPartIsEvictedAndCleared() {
        val store = FileStore(dir, limitBytes = 700_000)
        val other = Random(8).nextBytes(300_000)
        val otherSha = sha256Of(other.inputStream())
        // Брошенная недокачка занимает 450 КБ.
        File(dir, "${"c".repeat(64)}.part").writeBytes(ByteArray(450_000))
        store.append(otherSha, other.size.toLong(), 0, other.inputStream())
        assertNotNull(store.file(otherSha))
        assertFalse(File(dir, "${"c".repeat(64)}.part").exists(), "место освободили недокачкой, а не готовым файлом")
        File(dir, "${"d".repeat(64)}.part").writeBytes(ByteArray(1000))
        assertEquals(1000, store.abandonedBytes())
        store.clear()
        assertFalse(File(dir, "${"d".repeat(64)}.part").exists(), "«Очистить память» убирает и брошенные недокачки")
    }

    @Test
    fun declaredSizeAloneEvictsNothing() {
        val store = FileStore(dir, limitBytes = 700_000)
        val keep = Random(9).nextBytes(300_000)
        val keepSha = sha256Of(keep.inputStream())
        store.append(keepSha, keep.size.toLong(), 0, keep.inputStream())
        // Заявлено 600 КБ, байт не пришло: ничего не вытеснено.
        store.append("e".repeat(64), 600_000, 0, ByteArray(0).inputStream())
        assertNotNull(store.file(keepSha))
    }

    @Test
    fun guestHasQuotaAndNeverEvictsOthers() {
        val store = FileStore(dir, limitBytes = 700_000)
        assertEquals(350_000, store.guestLimit())
        val keep = Random(9).nextBytes(400_000)
        val keepSha = sha256Of(keep.inputStream())
        store.append(keepSha, keep.size.toLong(), 0, keep.inputStream())
        assertEquals("space", assertFailsWith<StoreException> { store.append(sha, 400_000, 0, ByteArray(0).inputStream(), guest = true) }.code, "квота гостя")
        // 320 КБ влезают в квоту, но свободно только 300 КБ: вытеснять нельзя.
        val big = Random(10).nextBytes(320_000)
        val bigSha = sha256Of(big.inputStream())
        assertEquals("space", assertFailsWith<StoreException> { store.append(bigSha, big.size.toLong(), 0, big.inputStream(), guest = true) }.code)
        assertNotNull(store.file(keepSha), "чужой файл гость не вытеснил")
        // Хозяин тот же файл принимает, вытесняя старое.
        assertTrue(store.append(bigSha, big.size.toLong(), 0, big.inputStream()).complete)
    }
}
