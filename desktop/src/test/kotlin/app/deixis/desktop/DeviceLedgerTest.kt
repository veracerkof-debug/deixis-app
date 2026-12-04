package app.deixis.desktop

import app.deixis.core.DevInfo
import app.deixis.core.DevLogStats
import app.deixis.diag.SystemSnapshot
import app.deixis.phone.DeviceLedger
import app.deixis.phone.LedgerLog
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceLedgerTest {
    private fun dir(): File = Files.createTempDirectory("ledger").toFile().apply { deleteOnExit() }

    private fun info(name: String = "Экран") = DevInfo(
        device = name, platform = "android-tv", appVersion = "0.10.52", edition = "dev",
        system = SystemSnapshot("Android 13", "arm64", "ART", "cpu", 4, 0.5, 10, 100, 2_000, 1_000, 8_000_000_000, 5_000_000_000, 60, listOf("192.168.0.5")),
        storageUsed = 1, storageLimit = 2, connected = emptyList(), viewers = 0, showing = "ничего", log = DevLogStats(1, 2, 3, 4, "INFO"), at = 1,
    )

    @Test fun connectionSnapshotAndLogSurviveRestartOffline() {
        val d = dir()
        val a = DeviceLedger(d) { 1_000 }
        a.connected("tv1", "ТВ зала", "android-tv", "0.10.52", "192.168.0.5", at = 1_000)
        a.recordInfo("tv1", info("ТВ зала"), at = 2_000)
        a.appendLog("tv1", "12:00:00.000 I app: старт\n12:00:01.000 E net: сбой", lastEntryAt = 9_000, at = 2_000)
        a.disconnected("tv1", at = 3_000)
        val b = DeviceLedger(d)
        val x = assertNotNull(b.device("tv1"))
        assertFalse(b.isOnline("tv1"))
        assertEquals(3_000, x.lastConnectedAt)
        assertEquals(2_000, x.infoAt)
        assertEquals(2_000, x.lastSyncAt)
        assertEquals(9_000, x.logSince)
        assertEquals("ТВ зала", x.info?.device)
        assertEquals(8_000_000_000, x.info?.system?.diskTotal)
        assertTrue(b.log("tv1").contains("сбой"))
    }

    @Test fun syncByNameThenRealConnectionMerges() {
        val l = DeviceLedger(dir()) { 10 }
        l.synced("Кухня", at = 500)
        assertEquals(1, l.devices().size)
        l.connected("id-9", "кухня", "android-tv", "1", at = 700)
        assertEquals(1, l.devices().size)
        val x = assertNotNull(l.device("id-9"))
        assertEquals(500, x.lastSyncAt)
        assertEquals(700, x.lastConnectedAt)
        l.synced("id-9", at = 900)
        assertEquals(900, l.device("id-9")?.lastSyncAt)
    }

    @Test fun deviceCountLimitEvictsOldest() {
        val l = DeviceLedger(dir())
        for (i in 1..DeviceLedger.MAX_DEVICES + 5) l.connected("d$i", "Устройство $i", "desktop", "1", at = i * 1_000L)
        assertEquals(DeviceLedger.MAX_DEVICES, l.devices().size)
        assertNull(l.device("d1"))
        assertNotNull(l.device("d6"))
        assertNotNull(l.device("d${DeviceLedger.MAX_DEVICES + 5}"))
    }

    @Test fun logTailIsCappedOnLineBoundary() {
        val l = DeviceLedger(dir())
        l.connected("a", "A", "desktop", "1", at = 1)
        val line = "12:00:00.000 I app: " + "x".repeat(1_000)
        repeat(1_500) { l.appendLog("a", line, lastEntryAt = it.toLong()) }
        val t = l.log("a")
        assertTrue(t.toByteArray().size <= DeviceLedger.MAX_LOG_BYTES)
        assertTrue(t.length > DeviceLedger.MAX_LOG_BYTES / 2)
        assertTrue(t.lineSequence().all { it.isEmpty() || it == line })
    }

    @Test fun totalLimitEvictsOldestDeviceKeepingFresh() {
        val l = DeviceLedger(dir())
        val line = "12:00:00.000 I app: " + "y".repeat(1_000)
        val text = (1..500).joinToString("\n") { line }
        for (i in 1..45) {
            l.connected("d$i", "D$i", "desktop", "1", at = i * 1_000L)
            l.appendLog("d$i", text, lastEntryAt = i.toLong(), at = i * 1_000L)
            l.disconnected("d$i", at = i * 1_000L)
        }
        assertTrue(l.totalBytes() <= DeviceLedger.MAX_TOTAL_BYTES)
        assertNotNull(l.device("d45"))
        assertNull(l.device("d1"))
        assertTrue(l.devices().size < 45)
    }

    @Test fun backwardCompatibleAndCorruptFiles() {
        val d = dir()
        File(d, "ledger.json").writeText("""{"v":1,"future":true,"devices":[{"id":"old","name":"Старое","novel":123,"lastConnectedAt":5,"infoJson":{"broken":1}},{"name":"без id"},"мусор"]}""")
        val l = DeviceLedger(d)
        assertEquals(listOf("old"), l.devices().map { it.id })
        assertEquals(5, l.device("old")?.lastConnectedAt)
        assertNull(l.device("old")?.info)
        File(d, "ledger.json").writeText("не json {{{")
        assertTrue(DeviceLedger(d).devices().isEmpty())
        File(d, "ledger.json").writeText("""[{"id":"bare"}]""")
        assertEquals("bare", DeviceLedger(d).devices().single().id)
    }

    @Test fun forgetRemovesLog() {
        val l = DeviceLedger(dir())
        l.connected("a", "A", "desktop", "1")
        l.appendLog("a", "12:00:00.000 I app: x", 1)
        l.forget("a")
        assertTrue(l.devices().isEmpty())
        assertEquals("", l.log("a"))
    }

    @Test fun logParseAndFilter() {
        val lines = LedgerLog.parse("12:00:00.000 I app: старт\n12:00:01.000 E net: сбой\n  at Foo.bar\n12:00:02.000 W conn: тихо")
        assertEquals(listOf('I', 'E', 'E', 'W'), lines.map { it.level })
        assertEquals(3, LedgerLog.filter(lines, 'W').size)
        assertEquals(1, LedgerLog.filter(lines, 'D', "тихо").size)
        assertEquals(2, LedgerLog.filter(lines, 'E').size)
    }
}
