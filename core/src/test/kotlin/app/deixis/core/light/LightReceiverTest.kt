package app.deixis.core.light

import app.deixis.core.AccessPolicy
import app.deixis.core.Ecosystem

import app.deixis.core.Connection
import app.deixis.core.DeixisJson
import app.deixis.core.FileStore
import app.deixis.core.MemoryTokenStore
import app.deixis.core.Pairing
import app.deixis.core.ReceiverCore
import app.deixis.core.ReceiverInfo
import app.deixis.core.ReceiverServer
import app.deixis.core.ReceiverState
import app.deixis.core.SenderClient
import app.deixis.core.Show
import app.deixis.core.TextContent
import app.deixis.core.SetMode
import app.deixis.core.Mode
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Светильник в приёмнике: маршруты, права, сохранение между запусками, поведение при показе слайдов. */
class LightReceiverTest {
    private val KEY = "ABCD-EFGH-JKLM-NPQR"
    private fun core(dir: File) = ReceiverCore(ReceiverInfo("pc", "Проектор", "test", "0"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()).also { it.setPolicy(AccessPolicy(ecosystemKey = KEY)) })
    private val warm = LightState(on = true, mode = LightMode.CANDLE, brightness = 0.4f)

    @Test
    fun serializationKeepsTheStateAndToleratesUnknownKeys() {
        val s = LightState(on = true, mode = LightMode.AURORA, hue = 200f, sat = 0.5f, kelvin = 3300, brightness = 0.25f, speed = 0.8f)
        val text = DeixisJson.encodeToString(LightInfo.serializer(), LightInfo(true, s))
        assertTrue(text.contains("\"aurora\""))
        assertEquals(LightInfo(true, s), DeixisJson.decodeFromString(LightInfo.serializer(), text))
        assertEquals(LightInfo(), DeixisJson.decodeFromString(LightInfo.serializer(), """{"future":1}"""))
    }

    @Test
    fun withoutEnableThereIsNoLight() = runBlocking {
        val dir = createTempDirectory("light").toFile()
        val core = core(dir)
        val server = ReceiverServer(core, port = 0)
        val port = server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val c = SenderClient("127.0.0.1", port, "Пульт", scope)
            c.edition = "dev"; c.connect(c.pair(Ecosystem.proof(KEY, "Пульт")))
            withTimeout(5_000) { while (c.connection.value !is Connection.Connected) delay(20) }
            assertNull(c.light(), "не Dev — 404")
            assertNull(c.light(LightPut(warm)), "и записать нельзя")
            assertNull(core.state.value.light)
            c.close()
        } finally { scope.cancel(); server.stop() }
    }

    @Test
    fun adminSetsLightAndStrangerIsRefused() = runBlocking {
        val dir = createTempDirectory("light").toFile()
        val core = core(dir).also { it.enableLight() }
        val server = ReceiverServer(core, port = 0)
        val port = server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val c = SenderClient("127.0.0.1", port, "Пульт", scope)
            c.edition = "dev"; c.connect(c.pair(Ecosystem.proof(KEY, "Пульт")))
            withTimeout(5_000) { while (c.connection.value !is Connection.Connected) delay(20) }
            assertEquals(LightInfo(), c.light())
            val set = c.light(LightPut(warm, luminaire = true))
            assertEquals(LightInfo(true, warm), set)
            assertEquals(warm, core.state.value.light, "экран светит")
            assertEquals(warm, c.light()?.state)
            val stranger = HttpClient(CIO)
            assertEquals(401, stranger.get("http://127.0.0.1:$port/api/light").status.value)
            assertEquals(401, stranger.put("http://127.0.0.1:$port/api/light") { setBody("{}") }.status.value)
            stranger.close()
            assertEquals(warm, core.state.value.light, "чужой не погасил")
            // Выключение — только командой; светильник сам не гаснет.
            assertEquals(false, c.light(LightPut(warm.copy(on = false)))?.state?.on)
            assertNull(core.state.value.light)
            c.close()
        } finally { scope.cancel(); server.stop() }
    }

    @Test
    fun luminaireRestoresItsLightAfterRestartButAPlainScreenDoesNot() {
        val dir = createTempDirectory("light").toFile()
        val a = core(dir).also { it.enableLight() }
        a.applyLight(LightPut(warm, luminaire = true))
        val b = core(dir).also { it.enableLight() }
        assertEquals(warm, b.state.value.light, "телефон-ночник светит сразу после запуска")
        assertTrue(b.isLuminaire())
        b.applyLight(LightPut(luminaire = false))
        assertNotNull(b.state.value.light, "снятие назначения свет не гасит")
        val c = core(dir).also { it.enableLight() }
        assertNull(c.state.value.light, "обычный экран после запуска не светит")
        assertFalse(c.lightInfo().state.on)
        assertEquals(warm.copy(on = false), c.lightInfo().state, "настройки помнит")
    }

    @Test
    fun slideResetsPlainScreenLightButNotALuminaires() {
        val dir = createTempDirectory("light").toFile()
        val plain = core(dir).also { it.enableLight() }
        plain.applyLight(LightPut(warm))
        assertNull(plain.apply(Show(TextContent("Слово"))), "текстовый слайд принимается без файлов")
        assertNull(plain.state.value.light, "оператор показал слайд — светильник погас")
        assertFalse(plain.lightInfo().state.on)

        val lamp = core(createTempDirectory("light2").toFile()).also { it.enableLight() }
        lamp.applyLight(LightPut(warm, luminaire = true))
        lamp.apply(Show(TextContent("Слово")))
        lamp.apply(SetMode(Mode.BLACK))
        assertEquals(warm, lamp.state.value.light, "светильник чужой слайд и режим не гасят")
        assertTrue(lamp.state.value.content != null, "слайд при этом принят")
    }

    @Test
    fun brokenSavedFileFallsBackToDefaults() {
        val dir = createTempDirectory("light").toFile()
        File(dir, "light.json").writeText("не json")
        val c = core(dir).also { it.enableLight() }
        assertEquals(LightInfo(), c.lightInfo())
        assertEquals(ReceiverState().light, c.state.value.light)
    }
}
