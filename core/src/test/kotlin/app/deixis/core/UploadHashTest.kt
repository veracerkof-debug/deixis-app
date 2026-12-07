package app.deixis.core

import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Загрузка из браузера: хэш считается на лету, файл переносится в хранилище без второй копии. */
class UploadHashTest {
    private fun area(): Triple<UploadArea, FileStore, File> {
        val root = kotlin.io.path.createTempDirectory("uphash").toFile()
        val files = FileStore(File(root, "files"))
        return Triple(UploadArea(files, File(root, "uploads")), files, root)
    }

    @Test
    fun chunksAreHashedOnTheFlyAndFileIsMoved() {
        val (area, files, root) = area()
        val data = Random(3).nextBytes(300_000)
        val id = "upload-hash-1"
        assertNull(area.append(id, "a.bin", data.size.toLong(), 0, data.copyOfRange(0, 100_000).inputStream()))
        assertNull(area.append(id, "a.bin", data.size.toLong(), 100_000, data.copyOfRange(100_000, 200_000).inputStream()))
        val ref = area.append(id, "a.bin", data.size.toLong(), 200_000, data.copyOfRange(200_000, 300_000).inputStream())
        assertNotNull(ref)
        assertEquals(sha256Of(data.inputStream()), ref.sha256)
        assertTrue(files.file(ref.sha256)!!.readBytes().contentEquals(data))
        assertTrue(File(root, "uploads").listFiles().orEmpty().isEmpty(), "часть перенесена, а не скопирована")
    }

    @Test
    fun hashSurvivesLostStateAfterRestart() {
        val (area, files, root) = area()
        val data = Random(4).nextBytes(120_000)
        val id = "upload-hash-2"
        assertNull(area.append(id, "b.bin", data.size.toLong(), 0, data.copyOfRange(0, 50_000).inputStream()))
        // Новая область над теми же папками: хэш в памяти потерян, часть на диске осталась.
        val again = UploadArea(files, File(root, "uploads"))
        val ref = again.append(id, "b.bin", data.size.toLong(), 50_000, data.copyOfRange(50_000, 120_000).inputStream())
        assertEquals(sha256Of(data.inputStream()), ref!!.sha256)
    }

    @Test
    fun fileBetweenOneAndFourGigabytesIsNotRefusedBySize() {
        val (area, _, _) = area()
        // Заявленный размер 2 ГБ: прежде отказ «больше 1 ГБ». Теперь принимается (первые байты), если на диске есть место.
        val e = runCatching { area.append("upload-big-size", "c.bin", 2L shl 30, 0, "x".byteInputStream()) }.exceptionOrNull()
        assertTrue(e == null || (e as StoreException).code != "size", "2 ГБ не должны отклоняться по размеру: $e")
        val e2 = assertFailsWith<StoreException> { area.append("upload-big-size2", "c.bin", 5L shl 30, 0, "x".byteInputStream()) }
        assertEquals("size", e2.code)
    }

    @Test
    fun adoptKeepsExistingFile() {
        val (_, files, root) = area()
        val data = Random(5).nextBytes(1000)
        val sha = sha256Of(data.inputStream())
        val src1 = File(root, "s1").apply { writeBytes(data) }
        files.adopt(sha, src1)
        val src2 = File(root, "s2").apply { writeBytes(data) }
        assertTrue(files.adopt(sha, src2).complete)
        assertTrue(!src2.exists())
    }

    @Test
    fun macroOfficeNames() {
        assertTrue(isMacroOffice("Урок.PPTM"))
        assertTrue(isMacroOffice("a.docm"))
        assertTrue(!isMacroOffice("a.pptx"))
        assertTrue(!isMacroOffice("pptm"))
    }
}
