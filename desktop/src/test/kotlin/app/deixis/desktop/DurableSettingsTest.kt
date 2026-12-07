package app.deixis.desktop

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DurableSettingsTest {
    private fun dir(): File = createTempDirectory("durable").toFile()

    @Test
    fun roleRoundTripAndBadFile() {
        val f = File(dir(), "sub/role")
        val s = RoleStore(f)
        s.save(Role.SCREEN)
        assertEquals(Role.SCREEN, s.load())
        f.writeText("мусор")
        assertNull(s.load())
        assertTrue(File(f.path + ".bad").isFile)
    }

    @Test
    fun monitorSettingsBadFileGivesDefaults() {
        val f = File(dir(), "monitors.json")
        val s = MonitorSettingsStore(f)
        val saved = MonitorSettings(mapOf("a" to SavedMonitor(enabled = true)))
        s.save(saved)
        assertEquals(saved, s.load())
        f.writeText("{не json")
        assertEquals(MonitorSettings(), s.load())
        assertTrue(File(f.path + ".bad").isFile)
    }
}
