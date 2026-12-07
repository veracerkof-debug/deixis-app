package app.deixis.core

import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetAddress
import java.net.Inet4Address
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Быстрый опрос подсети находит экран без mDNS: сервер на 0.0.0.0, опрос идёт с 127.0.0.1 по остальным 127.0.0.x. */
class DiscoveryScanTest {
    @Test
    fun scanFindsReceiverByInfo() = runBlocking {
        val dir = createTempDirectory("scan").toFile()
        val core = ReceiverCore(ReceiverInfo("scan-id", "Проектор", "android-tv", "1"), FileStore(File(dir, "files")), Pairing(MemoryTokenStore()))
        val server = ReceiverServer(core, port = 0)
        val port = server.start()
        try {
            val t0 = System.currentTimeMillis()
            val hits = Discovery.scanSubnet(InetAddress.getByName("127.0.0.1") as Inet4Address, port)
            assertTrue(hits.isNotEmpty(), "экран найден опросом")
            assertEquals("scan-id", hits.first().id)
            assertEquals("Проектор", hits.first().name)
            assertTrue(System.currentTimeMillis() - t0 < 10_000, "опрос подсети быстрый")
        } finally { server.stop(); dir.deleteRecursively() }
    }
}
