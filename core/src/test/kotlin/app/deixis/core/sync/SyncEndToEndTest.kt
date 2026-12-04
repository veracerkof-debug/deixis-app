package app.deixis.core.sync

import app.deixis.core.Ecosystem
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Хранилище в памяти для проверки обмена двух устройств. */
private class MemStore(val id: String, var free: Long = Long.MAX_VALUE) : SyncStore {
    val data = HashMap<String, ByteArray>()
    val meta = HashMap<String, SyncEntry>()
    val backups = mutableListOf<String>()

    fun put(id: String, text: String, modified: Long, kind: String = "song") {
        val b = text.toByteArray()
        data[id] = b
        meta[id] = SyncEntry(id, kind, modified, b.size.toLong(), SyncHash.of(b))
    }

    fun remove(id: String, modified: Long) {
        data.remove(id)
        meta[id] = SyncEntry(id, meta[id]?.kind ?: "song", modified, 0, "", true)
    }

    fun text(id: String) = data[id]?.decodeToString()

    override fun manifest() = SyncManifest(id, meta.values.sortedBy { it.id }, free)
    override fun open(id: String): InputStream? = data[id]?.let { ByteArrayInputStream(it) }
    override fun apply(entry: SyncEntry, file: File?): Boolean {
        if (data.containsKey(entry.id)) backups += entry.id
        if (file == null) { data.remove(entry.id); meta[entry.id] = entry; return true }
        data[entry.id] = file.readBytes()
        meta[entry.id] = entry
        return true
    }
}

class SyncEndToEndTest {
    private val key = Ecosystem.newKey()

    private fun client(store: MemStore, key: String?, tmp: File) =
        SyncClient(store, { key }, store.id, tmpDir = tmp, findPeers = { emptyList() })

    @Test
    fun twoDevicesConvergeAndWrongKeyIsRefused() = runBlocking {
        val tmp = createTempDirectory("sync").toFile()
        val phoneA = MemStore("phone-a")
        val phoneB = MemStore("phone-b")
        phoneA.put("s1", "песня А", 10)
        phoneA.put("s2", "старая", 5)
        phoneA.put("s3", "уйдёт", 1)
        phoneB.put("s2", "новая", 20)
        phoneB.put("s4", "только у Б", 7)
        phoneB.put("s3", "уйдёт", 1)
        phoneB.remove("s3", 30)
        val host = SyncHost(phoneB, { key }, "phone-b", "Б", advertise = false, tmpDir = tmp)
        val port = assertNotNull(host.start())
        val a = client(phoneA, key, tmp)
        try {
            val rep = a.syncWith("127.0.0.1", port)
            assertNull(rep.error)
            assertEquals(0, rep.failed)
            assertEquals(3, rep.pulled, "s2 (новее), s3 (удаление), s4")
            assertEquals(1, rep.pushed, "s1")
            assertEquals("новая", phoneA.text("s2"))
            assertEquals("только у Б", phoneA.text("s4"))
            assertNull(phoneA.text("s3"))
            assertTrue(phoneA.meta.getValue("s3").deleted)
            assertEquals("песня А", phoneB.text("s1"))
            assertTrue("s2" in phoneA.backups, "перед заменой своего — копия")
            // Второй обмен — тишина: устройства сошлись.
            val again = a.syncWith("127.0.0.1", port)
            assertEquals(0, again.pulled + again.pushed + again.failed)

            // Чужой ключ: манифест не отдаётся, ничего не меняется.
            val before = phoneB.manifest()
            val bad = client(phoneA, Ecosystem.newKey(), tmp).syncWith("127.0.0.1", port)
            assertEquals("other-key", bad.error)
            assertEquals(before, phoneB.manifest())
            // Без доказательства и с PIN-подобной строкой — 401.
            val raw = HttpClient(CIO)
            assertEquals(401, raw.get("http://127.0.0.1:$port/api/sync/manifest").status.value)
            assertEquals(401, raw.get("http://127.0.0.1:$port/api/sync/manifest") {
                header(SYNC_SENDER_HEADER, "x"); header(SYNC_PROOF_HEADER, "1234")
            }.status.value)
            raw.close()
        } finally {
            a.close(); host.stop(); tmp.deleteRecursively()
        }
    }

    @Test
    fun heavyWaitsAndFullDeviceRefusesPush() = runBlocking {
        val tmp = createTempDirectory("sync").toFile()
        val a = MemStore("a")
        val b = MemStore("b", free = 3)
        a.put("big", "x".repeat(50), 1)
        a.put("small", "ok", 1)
        val host = SyncHost(b, { key }, "b", "Б", advertise = false, autoLimit = 10, tmpDir = tmp)
        val port = assertNotNull(host.start())
        val c = SyncClient(a, { key }, "a", autoLimit = 10, tmpDir = tmp, findPeers = { emptyList() })
        try {
            val r = c.syncWith("127.0.0.1", port)
            assertEquals(1, r.pushed)
            assertEquals(listOf("big"), r.waiting.map { it.entry.id })
            assertEquals(WaitReason.TOO_BIG, r.waiting.single().reason)
            assertNull(b.text("big"))
            // Согласие снимает порог, но памяти у Б нет — ждёт по месту.
            val r2 = c.syncWith("127.0.0.1", port, approved = setOf("big"))
            assertEquals(WaitReason.NO_SPACE, r2.waiting.single().reason)
            assertNull(b.text("big"))
            b.free = 1_000
            val r3 = c.syncWith("127.0.0.1", port, approved = setOf("big"))
            assertEquals(1, r3.pushed)
            assertEquals("x".repeat(50), b.text("big"))
        } finally {
            c.close(); host.stop(); tmp.deleteRecursively()
        }
    }

    @Test
    fun hostDoesNotStartWithoutKeyAndStopsCleanly() {
        val s = MemStore("a")
        assertNull(SyncHost(s, { null }, "a", "А", advertise = false).start())
        assertNull(SyncHost(s, { "short" }, "a", "А", advertise = false).start())
        val h = SyncHost(s, { key }, "a", "А", advertise = false)
        assertNotNull(h.start())
        assertTrue(h.running)
        h.stop()
        assertTrue(!h.running)
    }
}
