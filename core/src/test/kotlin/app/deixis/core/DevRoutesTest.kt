package app.deixis.core

import app.deixis.diag.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Права Deixis Dev: /api/dev/… открыт только токену, выданному по ключу экосистемы устройству, объявившему себя Dev. */
class DevRoutesTest {
    private val key = "ABCD-EFGH-JKLM-NPQR"

    private fun core(dir: File): ReceiverCore {
        val pairing = Pairing(MemoryTokenStore())
        pairing.setPolicy(AccessPolicy(ecosystemKey = key))
        return ReceiverCore(ReceiverInfo("pc", "Компьютер", "test", "0.1"), FileStore(File(dir, "files")), pairing)
    }

    private suspend fun SenderClient.waitConnected() = withTimeout(5_000) { while (connection.value !is Connection.Connected) delay(20) }

    @Test
    fun devTokenReadsInfoAndLogOthersGet401() = runBlocking {
        Log.clearMemory()
        val c = core(createTempDirectory("dev").toFile())
        val server = ReceiverServer(c, port = 0)
        val port = server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            Log.d("тест", "отладочная запись")
            Log.w("тест", "предупреждение для Dev")

            val dev = SenderClient("127.0.0.1", port, "Dev-телефон", scope).apply { edition = "dev" }
            dev.connect(dev.pair(Ecosystem.proof(key, "Dev-телефон")))
            dev.waitConnected()
            val info = assertNotNull(dev.devInfo())
            assertEquals("Компьютер", info.device)
            assertTrue(info.system.cores > 0 && info.system.heapMax > 0, "характеристики и память")
            assertTrue(info.connected.any { it.sender == "Dev-телефон" }, "список подключённых")
            assertTrue(info.log.diskLimit > 0 && info.log.memoryLimit > 0)
            val all = assertNotNull(dev.devLog())
            assertTrue(all.entries.any { it.message == "отладочная запись" })
            assertTrue(all.entries.any { it.tag == "conn" && it.message.contains("Пульт подключился") }, "подключение записано в журнал")
            val warns = assertNotNull(dev.devLog(level = Log.Level.WARN))
            assertTrue(warns.entries.isNotEmpty() && warns.entries.all { it.level >= Log.Level.WARN }, "фильтр по уровню")
            assertFalse(warns.entries.any { it.message == "отладочная запись" })
            val later = assertNotNull(dev.devLog(since = System.currentTimeMillis() + 60_000))
            assertTrue(later.entries.isEmpty(), "since")
            assertTrue(assertNotNull(dev.devLogFile()).contains("предупреждение для Dev"), "файл журнала")
            dev.close()

            // Свой ключ, но не Dev: администратор экрана, а не разработчик.
            val plain = SenderClient("127.0.0.1", port, "Телефон", scope)
            plain.connect(plain.pair(Ecosystem.proof(key, "Телефон")))
            plain.waitConnected()
            assertNotNull(plain.access(), "обычный пульт — администратор экрана")
            assertNull(plain.devInfo()); assertNull(plain.devLog()); assertNull(plain.devLogFile())
            plain.close()

            // Объявил Dev и вошёл по PIN экрана: Dev управляет всеми версиями по умолчанию.
            val forged = SenderClient("127.0.0.1", port, "Самозванец", scope).apply { edition = "dev" }
            forged.connect(forged.pair(c.pairing.pin))
            forged.waitConnected()
            assertNotNull(forged.devInfo(), "Dev с верным PIN — права разработчика")
            forged.close()

            // Объявил Dev с чужим ключом: не входит вовсе.
            val wrong = SenderClient("127.0.0.1", port, "Самозванец2", scope).apply { edition = "dev" }
            val e = assertFailsWith<PairingException> { wrong.pair(Ecosystem.proof("other-key-123456", "Самозванец2")) }
            assertEquals(DenyReason.WRONG_PIN, e.reason)
            wrong.close()

            // Без токена вовсе.
            val raw = HttpClient(CIO)
            assertEquals(401, raw.get("http://127.0.0.1:$port/api/dev/info").status.value)
            assertEquals(401, raw.get("http://127.0.0.1:$port/api/dev/log") { header("Authorization", "Bearer чужой") }.status.value)
            assertEquals(401, raw.get("http://127.0.0.1:$port/api/dev/log/file").status.value)
            raw.close()
        } finally {
            scope.cancel(); server.stop()
        }
    }

    @Test
    fun pairingGivesDevFlagOnlyWithVerifiedKey() {
        val p = Pairing(MemoryTokenStore(), clock = { 1_000_000L })
        p.setPolicy(AccessPolicy(ecosystemKey = key))
        val viaKey = assertIs<Pairing.Result.Ok>(p.pair(Ecosystem.proof(key, "a", 1_000_000L), "a", edition = "dev"))
        assertTrue(p.isDev(viaKey.token))
        val noEdition = assertIs<Pairing.Result.Ok>(p.pair(Ecosystem.proof(key, "b", 1_000_000L), "b"))
        assertFalse(p.isDev(noEdition.token))
        val viaPin = assertIs<Pairing.Result.Ok>(p.pair(p.pin, "c", edition = "dev"))
        assertTrue(p.isDev(viaPin.token), "Dev с верным PIN — права разработчика")
        val plainPin = assertIs<Pairing.Result.Ok>(p.pair(p.pin, "e"))
        assertFalse(p.isDev(plainPin.token), "обычный пульт прав Dev не получает")
        assertFalse(p.isDev(null)); assertFalse(p.isDev("чужой"))
        // Открытый экран: гость, объявивший Dev, прав не получает.
        p.setPolicy(AccessPolicy(AccessMode.OPEN))
        val guest = assertIs<Pairing.Result.Ok>(p.pair("", "d", edition = "dev"))
        assertFalse(p.isDev(guest.token))
    }

    @Test
    fun logLabelHidesTitlesAndTexts() {
        val text = TextContent("секретная песня").logLabel()
        assertFalse(text.contains("песня") || text.contains("секрет"), text)
        assertTrue(text.contains("15"), "длина текста")
        val img = ImageContent(FileRef("a".repeat(64), "Моя свадьба.jpg", 2048, "image/jpeg")).logLabel()
        assertFalse(img.contains("свадьба") || img.contains(".jpg"), img)
        assertTrue(img.contains("aaaaaaaa"))
    }
}

/** Настройки устройства из окна «Устройство (Dev)»: хранение, проверка и права. */
class DeviceSettingsTest {
    @Test
    fun storeValidatesPersistsAndStartsInMode() {
        val f = File(createTempDirectory("ds").toFile(), "device-settings.json")
        val s = DeviceSettingsStore(f)
        assertEquals(DeviceSettings(), s.settings.value)
        assertNull(s.startMode())
        assertFalse(s.set(DeviceSettings(startMode = "что-то")), "неизвестный режим")
        assertFalse(s.set(DeviceSettings(defaultVolume = 101)), "громкость вне 0–100")
        assertFalse(s.set(DeviceSettings(name = "a\nb")), "служебный знак в названии")
        assertFalse(s.set(DeviceSettings(name = "x".repeat(65))), "длинное название")
        assertTrue(s.set(DeviceSettings(name = "  Зал  ", startMode = "logo", defaultVolume = 40)))
        assertEquals("Зал", s.settings.value.name)
        // После перезапуска — то же самое; режим старта виден ядру.
        val again = DeviceSettingsStore(f)
        assertEquals(DeviceSettings("Зал", "logo", 40), again.settings.value)
        assertEquals(Mode.LOGO, again.startMode())
        // Значения по умолчанию — файл убирается.
        assertTrue(again.set(DeviceSettings()))
        assertFalse(f.exists())
        // Испорченный файл — настройки по умолчанию, а не сбой.
        f.writeText("{не json"); assertEquals(DeviceSettings(), DeviceSettingsStore(f).settings.value)
    }

    @Test
    fun routesNeedDevTokenAndApply() = runBlocking {
        val key = "ABCD-EFGH-JKLM-NPQR"
        val pairing = Pairing(MemoryTokenStore()).apply { setPolicy(AccessPolicy(ecosystemKey = key)) }
        val dir = createTempDirectory("dsr").toFile()
        val c = ReceiverCore(ReceiverInfo("pc", "Компьютер", "test", "0.1"), FileStore(File(dir, "files")), pairing)
        val server = ReceiverServer(c, port = 0)
        val port = server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dev = SenderClient("127.0.0.1", port, "Dev-телефон", scope).apply { edition = "dev" }
            dev.connect(dev.pair(Ecosystem.proof(key, "Dev-телефон")))
            withTimeout(5_000) { while (dev.connection.value !is Connection.Connected) delay(20) }
            val first = assertNotNull(dev.devSettings())
            assertEquals(DeviceSettings(), first.settings)
            assertEquals("Компьютер", first.announcedName)
            assertNull(dev.devSettingsPut(DeviceSettings(defaultVolume = 500)), "неверный набор не принят")
            val after = assertNotNull(dev.devSettingsPut(DeviceSettings(name = "Большой зал", startMode = "black", defaultVolume = 70)))
            assertEquals("Большой зал", after.settings.name)
            assertEquals("Большой зал", assertNotNull(dev.devInfo()).device, "новое название видно в сводке")
            assertEquals(70, c.deviceSettings.settings.value.defaultVolume)
            dev.close()

            val plain = SenderClient("127.0.0.1", port, "Телефон", scope)
            plain.connect(plain.pair(Ecosystem.proof(key, "Телефон")))
            withTimeout(5_000) { while (plain.connection.value !is Connection.Connected) delay(20) }
            assertNull(plain.devSettings(), "обычный пульт настроек устройства не видит")
            assertNull(plain.devSettingsPut(DeviceSettings(name = "Чужое")))
            plain.close()
            val raw = HttpClient(CIO)
            assertEquals(401, raw.get("http://127.0.0.1:$port/api/dev/settings").status.value)
            raw.close()
        } finally {
            scope.cancel(); server.stop()
        }
    }
}
