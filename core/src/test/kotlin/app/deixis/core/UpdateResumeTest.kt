package app.deixis.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Загрузка обновления докачивается с места обрыва, а не начинается заново. */
class UpdateResumeTest {
    private val body = ByteArray(300_000) { (it % 251).toByte() }

    private fun server(ranges: Boolean, seen: MutableList<String?>): HttpServer {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/f") { ex ->
            val r = ex.requestHeaders.getFirst("Range")
            seen += r
            val from = if (ranges && r != null) r.removePrefix("bytes=").removeSuffix("-").toInt() else 0
            val part = body.copyOfRange(from, body.size)
            ex.sendResponseHeaders(if (from > 0) 206 else 200, part.size.toLong())
            ex.responseBody.use { it.write(part) }
        }
        s.start()
        return s
    }

    @Test
    fun resumesPartialFile() = runBlocking {
        val seen = mutableListOf<String?>()
        val s = server(true, seen)
        try {
            val dest = File.createTempFile("upd", ".part").apply { deleteOnExit(); writeBytes(body.copyOfRange(0, 100_000)) }
            GitHubReleases().download("http://127.0.0.1:${s.address.port}/f", dest) {}
            assertContentEquals(body, dest.readBytes())
            assertEquals("bytes=100000-", seen.single())
        } finally { s.stop(0) }
    }

    @Test
    fun restartsWhenServerIgnoresRange() = runBlocking {
        val seen = mutableListOf<String?>()
        val s = server(false, seen)
        try {
            val dest = File.createTempFile("upd", ".part").apply { deleteOnExit(); writeBytes(body.copyOfRange(0, 100_000)) }
            GitHubReleases().download("http://127.0.0.1:${s.address.port}/f", dest) {}
            assertContentEquals(body, dest.readBytes())
        } finally { s.stop(0) }
    }
}
