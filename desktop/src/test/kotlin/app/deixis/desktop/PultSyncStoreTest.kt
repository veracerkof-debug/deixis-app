package app.deixis.desktop

import app.deixis.core.DeixisJson
import app.deixis.core.Ecosystem
import app.deixis.core.sync.SyncDirection
import app.deixis.core.sync.SyncEntry
import app.deixis.core.sync.SyncHash
import app.deixis.core.sync.SyncPlan
import app.deixis.core.sync.WaitReason
import app.deixis.phone.AppSettings
import app.deixis.phone.Kind
import app.deixis.phone.LibItem
import app.deixis.phone.PultSyncStore
import app.deixis.phone.Setlist
import app.deixis.phone.StoreData
import app.deixis.phone.SyncBibleFiles
import app.deixis.phone.stampChanges
import app.deixis.phone.withDeleted
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Устройство для проверок: данные в памяти, настоящие файлы во временной папке, копии — в список. */
private class Dev(val name: String, var data: StoreData = StoreData(), var free: Long = Long.MAX_VALUE / 2, var limit: Long? = null) {
    val dir: File = createTempDirectory("dev-$name").toFile()
    val bibleDir = File(dir, "bible").apply { mkdirs() }
    val backups = mutableListOf<StoreData>()
    var failBackup = false
    var edits = 0

    val bibles = object : SyncBibleFiles {
        override fun files() = bibleDir.listFiles().orEmpty().filter { it.name.endsWith(".SQLite3") }
        override fun place(name: String, src: File): Boolean { src.copyTo(File(bibleDir, name), overwrite = true); return true }
        override fun remove(name: String) { File(bibleDir, name).delete() }
    }

    val store = PultSyncStore(
        filesDir = dir,
        read = { data },
        edit = { change -> edits++; data = stampChanges(data, change(data)) },
        backup = { d, _ -> if (failBackup) error("нет места"); backups += d },
        bibles = bibles,
        openUri = { u -> File(u.removePrefix("file:")).takeIf { it.isFile }?.inputStream() },
        fileSize = { u -> File(u.removePrefix("file:")).length() },
        fileUri = { "file:" + it.path },
        freeSpace = { free },
        limitBytes = { limit },
    )

    fun file(name: String, text: String): String = File(dir, name).apply { writeText(text) }.let { "file:" + it.path }
    fun text(itemId: String): String? = data.items.firstOrNull { it.id == itemId }?.uri?.let { File(it.removePrefix("file:")).takeIf(File::isFile)?.readText() }
}

/** Обмен двух устройств без сети: тот же план и те же проверки отпечатка, что у настоящего клиента. */
private fun exchange(a: Dev, b: Dev, autoLimit: Long = app.deixis.core.sync.SYNC_AUTO_LIMIT_BYTES, approved: Set<String> = emptySet()): SyncPlan {
    val plan = SyncPlan.diff(a.store.manifest(), b.store.manifest(), autoLimit, approved)
    fun move(from: Dev, to: Dev, e: SyncEntry): Boolean {
        if (e.deleted) return to.store.apply(e.copy(size = 0, sha256 = ""), null)
        val tmp = File.createTempFile("xfer", ".part")
        try {
            from.store.open(e.id)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            assertEquals(e.sha256, SyncHash.of(tmp), "отпечаток ${e.id}")
            return to.store.apply(e, tmp)
        } finally { tmp.delete() }
    }
    plan.pull.forEach { assertTrue(move(b, a, it.entry), "pull ${it.entry.id}") }
    plan.push.forEach { assertTrue(move(a, b, it.entry), "push ${it.entry.id}") }
    return plan
}

private fun song(id: String, title: String, m: Long) = LibItem(id, Kind.SONG, title, slides = listOf(title), modified = m, created = m)

class PultSyncStoreTest {
    @Test fun oldLibraryWithoutTombstonesStillReads() {
        val old = """{"items":[],"setlists":[],"settings":{"theme":"light"}}"""
        val d = DeixisJson.decodeFromString(StoreData.serializer(), old)
        assertTrue(d.deleted.isEmpty())
        assertEquals(0L, d.settingsModified)
    }

    @Test fun deletionsMergeByLastEdit() {
        val a = Dev("a", StoreData(items = listOf(song("s1", "А", 10), song("s2", "Б", 10), song("s3", "В", 10)),
            setlists = listOf(Setlist("l1", "Сет", "2026-01-01", listOf("s1", "s2")))))
        val b = Dev("b", a.data)
        // A удаляет s1 и s2 (метка 100); B правит s2 позже метки (200).
        a.data = a.data.copy(items = a.data.items.filter { it.id != "s1" && it.id != "s2" }).withDeleted("item:s1", 100).withDeleted("item:s2", 100)
        b.data = b.data.copy(items = b.data.items.map { if (it.id == "s2") it.copy(title = "Б правка", modified = 200) else it })
        exchange(a, b)
        assertEquals(listOf("s2", "s3"), b.data.items.map { it.id }.sorted(), "s1 удалена, s2 воскресла (правка новее метки)")
        assertTrue(b.data.deleted.containsKey("item:s1"))
        assertEquals(listOf("s2", "s3"), a.data.items.map { it.id }.sorted(), "A получила воскресшую s2")
        assertFalse(a.data.deleted.containsKey("item:s2"), "метка s2 снята")
        assertEquals("Б правка", a.data.items.first { it.id == "s2" }.title)
        // Выкинутая из сетлиста удалённая песня — тоже правка сетлиста: ещё один обмен выравнивает, дальше тишина.
        exchange(a, b)
        assertTrue(exchange(a, b).isEmpty, "сошлись: обмен — тишина")
        assertEquals(a.data.setlists, b.data.setlists)
    }

    @Test fun deletedSetlistTravels() {
        val a = Dev("a", StoreData(setlists = listOf(Setlist("l1", "Сет", "2026-01-01", listOf("x"))), stamps = mapOf("setlist:l1" to 5)))
        val b = Dev("b")
        exchange(a, b)
        assertEquals(listOf("l1"), b.data.setlists.map { it.id })
        a.data = stampChanges(a.data, a.data.copy(setlists = emptyList()).withDeleted("setlist:l1", 50))
        exchange(a, b)
        assertTrue(b.data.setlists.isEmpty())
        assertEquals(50L, b.data.deleted["setlist:l1"])
    }

    @Test fun secretsNeverLeave() {
        val key = Ecosystem.newKey()
        val a = Dev("a", StoreData(settings = AppSettings(ecosystemKey = key, deviceUid = "dx-secret-uid", registered = true, ownerName = "Алексей",
            nickname = "alex", deviceLabel = "Мой планшет", deepSync = true, theme = "dark", church = true), settingsModified = 10))
        val b = Dev("b", StoreData(settings = AppSettings(ecosystemKey = "", deviceUid = "dx-b", deviceLabel = "Б", theme = "light"), settingsModified = 1))
        for (e in a.store.manifest().entries) {
            val text = a.store.open(e.id)?.use { it.readBytes().decodeToString() }.orEmpty()
            for (secret in listOf(key, "dx-secret-uid", "Алексей", "alex", "Мой планшет")) assertFalse(secret in text, "«$secret» в ${e.id}")
        }
        assertEquals("settings", a.store.manifest().entries.single().id)
        exchange(a, b)
        assertEquals("dark", b.data.settings.theme, "общее пришло")
        assertTrue(b.data.settings.church)
        assertEquals("", b.data.settings.ecosystemKey, "ключ экосистемы не пришёл")
        assertEquals("dx-b", b.data.settings.deviceUid)
        assertEquals("Б", b.data.settings.deviceLabel)
        assertFalse(b.data.settings.deepSync, "тумблер синхронизации — свой у каждого")
        assertEquals(key, a.data.settings.ecosystemKey, "у отправителя всё на месте")
        assertEquals(10L, b.data.settingsModified)
        assertTrue(exchange(a, b).isEmpty, "личные поля отпечаток не меняют: обмен молчит")
    }

    @Test fun backupBeforeApplyAndNothingChangesWithoutIt() {
        val a = Dev("a", StoreData(items = listOf(song("s1", "новая", 20))))
        val b = Dev("b", StoreData(items = listOf(song("s1", "старая", 5), song("s2", "своя", 5))))
        val before = b.data
        b.failBackup = true
        val e = SyncPlan.diff(b.store.manifest(), a.store.manifest()).pull.single().entry
        val tmp = File.createTempFile("xfer", ".part").apply { a.store.open(e.id)!!.use { i -> outputStream().use { i.copyTo(it) } } }
        assertFalse(b.store.apply(e, tmp), "копия не вышла — чужое не применяется")
        assertTrue(b.data === before && b.edits == 0, "данные не тронуты")
        b.failBackup = false
        assertTrue(b.store.apply(e, tmp))
        assertEquals(1, b.backups.size)
        assertEquals(before, b.backups.single(), "копия снята с данных до замены")
        assertEquals("новая", b.data.items.first { it.id == "s1" }.title)
        assertTrue(b.edits > 0)
        tmp.delete()
    }

    @Test fun filesTravelAndKeepThePreviousOne() {
        val a = Dev("a")
        val b = Dev("b")
        val uri = a.file("ph.jpg", "кадр-1")
        a.data = StoreData(items = listOf(LibItem("p1", Kind.PHOTO, "ph.jpg", uri = uri, mime = "image/jpeg", modified = 10, created = 10)))
        val plan = exchange(a, b)
        assertEquals(setOf("file:p1", "item:p1"), plan.push.map { it.entry.id }.toSet())
        assertEquals("кадр-1", b.text("p1"))
        assertNotNull(b.data.hashes["p1"])
        assertTrue(b.data.items.single().uri!!.contains("synced"), "у принявшего файл свой, в папке пульта")
        File(uri.removePrefix("file:")).writeText("кадр-2 длиннее")
        a.data = a.data.copy(items = a.data.items.map { it.copy(modified = 20) }, hashes = emptyMap())
        exchange(a, b)
        assertEquals("кадр-2 длиннее", b.text("p1"))
        assertEquals("кадр-1", File(b.dir, "sync-prev/ph.jpg").readText())
        a.data = a.data.copy(items = emptyList()).withDeleted("item:p1", 99)
        exchange(a, b)
        assertTrue(b.data.items.isEmpty())
        assertFalse(File(b.dir, "synced").walkTopDown().any { it.isFile }, "файл удалён вместе с элементом")
    }

    @Test fun heavyFilesWaitAndMemoryLimitIsKept() {
        val a = Dev("a")
        val b = Dev("b")
        val uri = a.file("big.mp4", "x".repeat(5000))
        a.data = StoreData(items = listOf(LibItem("v1", Kind.VIDEO, "big.mp4", uri = uri, modified = 1, created = 1)))
        var plan = exchange(a, b, autoLimit = 1000)
        assertEquals(listOf("file:v1"), plan.waiting.map { it.entry.id })
        assertEquals(WaitReason.TOO_BIG, plan.waiting.single().reason)
        assertEquals(SyncDirection.PUSH, plan.waiting.single().direction)
        assertNull(b.text("v1"))
        b.limit = 3000
        plan = exchange(a, b, autoLimit = 1000, approved = setOf("file:v1"))
        assertEquals(WaitReason.NO_SPACE, plan.waiting.single().reason)
        assertNull(b.text("v1"))
        // Принимающая сторона и сама не берёт то, что не влезает (запрос в обход плана).
        val e = a.store.manifest().entries.first { it.id == "file:v1" }
        val tmp = File.createTempFile("xfer", ".part").apply { writeText("x".repeat(5000)) }
        assertFalse(b.store.apply(e, tmp))
        b.limit = 100_000
        exchange(a, b, autoLimit = 1000, approved = setOf("file:v1"))
        assertEquals("x".repeat(5000), b.text("v1"))
        assertEquals(100_000L - 5000, b.store.freeBytes())
        tmp.delete()
    }

    @Test fun bibleModulesTravelButBuiltInOnesDoNot() {
        val a = Dev("a")
        val b = Dev("b")
        File(a.bibleDir, "RST.SQLite3").writeText("встроенный")
        File(a.bibleDir, "NIV.SQLite3").writeText("модуль")
        exchange(a, b)
        assertEquals("модуль", File(b.bibleDir, "NIV.SQLite3").readText())
        assertFalse(File(b.bibleDir, "RST.SQLite3").exists(), "встроенные переводы у каждого свои")
        File(b.bibleDir, "NIV.SQLite3").delete()
        b.data = b.data.withDeleted("bible:NIV.SQLite3", System.currentTimeMillis() + 10_000)
        exchange(a, b)
        assertFalse(File(a.bibleDir, "NIV.SQLite3").exists())
        val tmp = File.createTempFile("xfer", ".part").apply { writeText("z") }
        assertFalse(b.store.apply(SyncEntry("bible:../evil.SQLite3", "bible", 1, 1, SyncHash.of(tmp)), tmp))
        tmp.delete()
    }

    @Test fun demoAndLocalOnlyThingsStayHome() {
        val a = Dev("a", StoreData(items = listOf(song("d1", "демо", 1).copy(demo = true), song("s1", "своя", 2)), active = "l1", recent = listOf("s1")))
        assertEquals(listOf("item:s1"), a.store.manifest().entries.map { it.id })
        val itemJson = a.store.open("item:s1")!!.use { it.readBytes().decodeToString() }
        assertFalse("\"uri\":\"" in itemJson, "адрес файла — свой у каждого устройства")
    }
}
