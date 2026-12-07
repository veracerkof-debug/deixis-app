package app.deixis.core.airplay

import app.deixis.core.DeviceSettings
import app.deixis.core.DeviceSettingsStore
import app.deixis.core.FileStore
import app.deixis.core.MemoryTokenStore
import app.deixis.core.Pairing
import app.deixis.core.ReceiverCore
import app.deixis.core.ReceiverInfo
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Режим допуска AirPlay и пароль, которые выбирает пульт: хранение и проверка; сетевое имя из настроек устройства. */
class AirPlayHostTest {
    private fun host(dir: File): AirPlayHost {
        val core = ReceiverCore(ReceiverInfo("pc", "Компьютер", "test", "0.1"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()))
        return AirPlayHost(core, dir, { null })
    }

    @Test
    fun accessAndPasswordPersistAndValidate() {
        val dir = createTempDirectory("aph").toFile()
        val h = host(dir)
        assertEquals(AirPlayAccess.ASK, h.access)
        assertNull(h.password)
        assertFalse(h.setPassword("1234"), "пароль только в режиме «по паролю»")
        h.setAccess(AirPlayAccess.OPEN)
        assertEquals(AirPlayAccess.OPEN, host(dir).access, "режим переживает перезапуск")
        h.setAccess(AirPlayAccess.PASSWORD)
        assertTrue(validPassword(h.password!!), "пароль создан сам")
        assertFalse(h.setPassword("12a4")); assertFalse(h.setPassword("123")); assertFalse(h.setPassword("12345"))
        assertTrue(h.setPassword("0042"))
        assertEquals("0042", host(dir).password)
        h.setAccess(AirPlayAccess.ASK)
        assertNull(h.password)
    }

    @Test
    fun announcedNameComesFromDeviceSettingsOrDefault() {
        val dir = createTempDirectory("ann").toFile()
        assertEquals("ТВ", DeviceSettingsStore.announcedName(dir, "ТВ"), "файла нет — как раньше")
        assertTrue(DeviceSettingsStore(DeviceSettingsStore.fileIn(dir)).set(DeviceSettings(name = "Большой зал")))
        assertEquals("Большой зал", DeviceSettingsStore.announcedName(dir, "ТВ"))
        assertTrue(DeviceSettingsStore(DeviceSettingsStore.fileIn(dir)).set(DeviceSettings()))
        assertEquals("ТВ", DeviceSettingsStore.announcedName(dir, "ТВ"))
    }
}
