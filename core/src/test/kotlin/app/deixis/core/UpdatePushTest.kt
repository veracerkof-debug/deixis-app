package app.deixis.core

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking

/** Обновление без интернета: Dev передаёт установщик на экран и просит его поставить. */
class UpdatePushTest {
    private val dir = createTempDirectory("push").toFile()
    private val key = "ABCD-EFGH-JKLM-NPQR"
    private val pairing = Pairing(MemoryTokenStore()).also { it.setPolicy(AccessPolicy(ecosystemKey = key)) }
    private val core = ReceiverCore(ReceiverInfo("pc", "Компьютер", "linux", "0"), FileStore(File(dir, "files")), pairing)
    private val server = ReceiverServer(core, port = 0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var port = 0
    private var busy = false
    private val got = mutableListOf<Pair<ByteArray, String>>()

    private val host = object : UpdateHost {
        override val state: StateFlow<UpdateState> = MutableStateFlow(UpdateState("0"))
        override fun check() = Unit
        override fun install() = Unit
        override fun setSettings(s: UpdateSettings) = Unit
        override fun installPackage(file: File, version: String): Boolean { if (busy) return false; got += file.readBytes() to version; return true }
    }

    @BeforeTest
    fun start() { port = runBlocking { server.start() }; core.updates = host }

    @AfterTest
    fun stop() { server.stop(); scope.cancel() }

    private fun client(edition: String?): SenderClient = runBlocking {
        val c = SenderClient("127.0.0.1", port, "пульт", scope).apply { if (edition != null) this.edition = edition }
        c.pair(Ecosystem.proof(key, "пульт"))
        c
    }

    private fun pkg(name: String, bytes: ByteArray) = File(dir, name).also { it.writeBytes(bytes) }

    @Test
    fun devPushesInstallerAndScreenInstallsIt() = runBlocking {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        val err = client("dev").pushUpdate(pkg("Deixis-0.10.99.deb", data), "0.10.99")
        assertNull(err)
        assertEquals(1, got.size)
        assertContentEquals(data, got.single().first)
        assertEquals("0.10.99", got.single().second)
    }

    @Test
    fun wrongPlatformFileAndBusyScreenAreRefused() = runBlocking {
        val c = client("dev")
        assertNotNull(c.pushUpdate(pkg("Deixis-0.10.99.msi", ByteArray(10)), "0.10.99"))
        busy = true
        assertNotNull(c.pushUpdate(pkg("Deixis-0.10.98.deb", ByteArray(10)), "0.10.98"))
        assertEquals(0, got.size)
    }

    @Test
    fun ordinaryPultCannotPush() = runBlocking {
        // Без версии «dev» (и без проверки ключа экосистемы) права нет.
        val err = client(null).pushUpdate(pkg("Deixis-0.10.97.deb", ByteArray(10)), "0.10.97")
        assertNotNull(err)
        assertEquals(0, got.size)
    }
}
