package app.deixis.core

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DurableTest {
    private val dir = createTempDirectory("durable").toFile()

    @Test
    fun writeReplacesWholeFileAndLeavesNoTemp() {
        val f = File(dir, "sub/a.json")
        writeDurably(f, "первый")
        writeDurably(f, "второй")
        assertEquals("второй", f.readText())
        assertEquals(listOf("a.json"), f.parentFile.list()!!.toList())
    }

    @Test
    fun brokenFileGoesToBadCopyAndIsLogged() {
        val f = File(dir, "x.json").apply { writeText("{не json") }
        val r = readDurably(f, "тест") { DeixisJson.decodeFromString(DeviceSettings.serializer(), it) }
        assertNull(r)
        assertEquals("{не json", File(dir, "x.json.bad").readText())
    }

    @Test
    fun missingFileIsNotAnError() {
        assertNull(readDurably(File(dir, "none")) { it })
        assertFalse(File(dir, "none.bad").exists())
    }

    @Test
    fun emptyIdIsCreatedAgain() {
        val f = File(dir, "id").apply { writeText("  \n") }
        val id = loadOrCreateId(f)
        assertTrue(id.isNotBlank())
        assertEquals(id, loadOrCreateId(f), "второй раз тот же")
        assertEquals(id, f.readText())
    }

    @Test
    fun brokenTokensFileIsKeptAsBad() {
        val f = File(dir, "tokens.json").apply { writeText("[обрыв") }
        val s = FileTokenStore(f)
        assertTrue(s.all().isEmpty())
        assertEquals("[обрыв", File(dir, "tokens.json.bad").readText())
        s.add(PairedSender("t", "p", 1))
        assertEquals("t", FileTokenStore(f).all().single().token)
    }

    @Test
    fun tokenUpdateIsAtomicAndKeepsOrder() {
        val s = FileTokenStore(File(dir, "t.json"))
        s.add(PairedSender("a", "A", 1)); s.add(PairedSender("b", "B", 2))
        val seen = java.util.concurrent.atomic.AtomicBoolean(true)
        val reader = Thread { repeat(2000) { if (s.all().none { it.token == "a" }) seen.set(false) } }.also { it.start() }
        repeat(300) { i -> s.update("a") { it.copy(usedAt = i.toLong()) } }
        reader.join()
        assertTrue(seen.get(), "токен ни на миг не пропадает при обновлении")
        assertEquals(listOf("a", "b"), s.all().map { it.token })
    }

    @Test
    fun brokenDeviceSettingsFallBackToDefaultsAndKeepCopy() {
        val f = File(dir, "device-settings.json").apply { writeText("""{"defaultVolume":500}""") }
        assertEquals(DeviceSettings(), DeviceSettingsStore(f).settings.value)
        assertTrue(File(dir, "device-settings.json.bad").isFile)
        val store = DeviceSettingsStore(f)
        assertTrue(store.set(DeviceSettings(name = "Зал", defaultVolume = 40)))
        assertEquals(40, DeviceSettingsStore(f).settings.value.defaultVolume)
        assertNotEquals("", DeviceSettingsStore(f).settings.value.name)
    }

    @Test
    fun updateModeDefaultsToManualButKeepsSavedChoice() {
        assertEquals(UpdateMode.MANUAL, UpdateSettings().mode)
        val f = File(dir, "update-settings.json").apply { writeText("""{"mode":"AUTO","channel":"STABLE"}""") }
        assertEquals(UpdateMode.AUTO, DeixisJson.decodeFromString(UpdateSettings.serializer(), f.readText()).mode)
    }
}
