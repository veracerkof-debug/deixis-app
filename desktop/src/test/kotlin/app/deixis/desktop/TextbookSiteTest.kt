package app.deixis.desktop

import app.deixis.phone.TextbookSite
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TextbookSiteTest {
    private val index = ("<html>" + "x".repeat(120_000) +
        "\"narech\":{\"nc\":111,\"hc\":\"da672718\",\"adv\":1,\"ha\":\"64b286db\"},\"mest\":{\"nc\":9,\"hc\":\"2255cc84\"}},\"big\":{\"n\":6407,\"h\":\"72dbabca\"}</html>").toByteArray()

    @Test fun chunkNamesFollowTheSiteMeta() {
        assertEquals(
            setOf("narech.classic.da672718.js", "narech.adv.64b286db.js", "mest.classic.2255cc84.js", "big.big.72dbabca.js"),
            TextbookSite.chunkNames(index.toString(Charsets.UTF_8)),
        )
    }

    @Test fun updateDownloadsEverythingAndFailureKeepsTheOldCopy() {
        val files = mapOf("/index.html" to index) + TextbookSite.chunkNames(index.toString(Charsets.UTF_8)).associate { "/chunks/$it" to "code $it".toByteArray() }
        var broken = false
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/") { ex ->
            val b = files[ex.requestURI.path]
            if (b == null || (broken && ex.requestURI.path.startsWith("/chunks/big"))) { ex.sendResponseHeaders(404, -1) } else { ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.write(b) }
            ex.close()
        }
        srv.start()
        try {
            val dir = Files.createTempDirectory("tbsite").toFile()
            val site = TextbookSite(dir, "http://127.0.0.1:${srv.address.port}/")
            assertNull(site.file("index.html"))
            broken = true
            assertNull(site.update { _, _ -> })
            assertNull(site.file("index.html"), "обрыв не должен подменять копию")
            broken = false
            val v = site.update { _, _ -> }
            assertNotNull(v)
            assertTrue(site.file("index.html") != null && site.file("chunks/narech.adv.64b286db.js") != null)
            assertNull(site.file("../etc/passwd"))
            assertEquals(false, site.hasNewer())
        } finally { srv.stop(0) }
    }
}
