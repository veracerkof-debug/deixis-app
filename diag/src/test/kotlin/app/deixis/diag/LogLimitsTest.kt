package app.deixis.diag

import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Журнал: потолок по памяти и по диску, ротация сегментов, уровни, выборка, приватность строк. */
class LogLimitsTest {
    @AfterTest fun reset() {
        Log.detach(); Log.clearMemory()
        Log.configure()
    }

    @Test
    fun memoryRingIsBoundedAndKeepsNewest() {
        Log.detach(); Log.clearMemory()
        Log.configure(memoryBytes = 8_192)
        repeat(2_000) { Log.i("t", "запись номер $it") }
        val all = Log.recent(Int.MAX_VALUE)
        assertTrue(all.size < 200, "кольцо ограничено: ${all.size}")
        assertTrue(all.sumOf { it.size() } <= 8_192 + 400)
        assertEquals("запись номер 1999", all.last().message, "новое не потеряно")
        assertFalse(all.any { it.message == "запись номер 0" }, "старое вытеснено")
    }

    @Test
    fun diskIsBoundedAndRotates() {
        Log.detach(); Log.clearMemory()
        val dir = createTempDirectory("logrot").toFile()
        Log.configure(diskBytes = 16_384, memoryBytes = 8_192)
        Log.toFile(dir)
        repeat(3_000) { Log.i("t", "строка журнала с некоторым содержанием $it") }
        val files = Log.files()
        assertTrue(files.size in 2..4, "сегменты: ${files.map { it.name }}")
        assertTrue(Log.diskUsed() <= 16_384, "на диске ${Log.diskUsed()} <= 16384")
        assertNotNull(Log.previousFile, "прежний сегмент называется log.old.txt")
        val text = Log.fullText()
        assertTrue(text.contains("содержанием 2999"), "самое новое в файле")
        assertFalse(text.contains("содержанием 0\n"), "самое старое вытеснено с диска")
        val tail = Log.fullText(2_000)
        assertTrue(tail.toByteArray().size <= 2_000 && tail.contains("содержанием 2999"), "хвост по размеру")
        assertTrue(tail.lines().first().matches(Regex("\\d\\d-\\d\\d .*")), "обрезка по границе строки: ${tail.lines().first()}")
    }

    @Test
    fun lowerLimitAtStartTrimsOldSegments() {
        Log.detach(); Log.clearMemory()
        val dir = createTempDirectory("logtrim").toFile()
        listOf("log.txt", "log.old.txt", "log.old2.txt").forEach { java.io.File(dir, it).writeText("x".repeat(5_000)) }
        Log.configure(diskBytes = 8_192)
        Log.toFile(dir)
        assertTrue(Log.diskUsed() <= 8_192, "после запуска ${Log.diskUsed()}")
    }

    @Test
    fun levelsFilterAndMinLevel() {
        Log.detach(); Log.clearMemory()
        Log.configure()
        Log.d("a", "отладка"); Log.i("a", "инфо"); Log.w("b", "предупреждение"); Log.e("b", "ошибка", IllegalStateException("причина"))
        assertEquals(4, Log.query().size)
        assertEquals(listOf("предупреждение"), Log.query(minLevel = Log.Level.WARN).take(1).map { it.message })
        assertEquals(2, Log.query(text = "b").size, "по тегу")
        assertEquals(1, Log.query(text = "ИНФО").size, "по тексту без учёта регистра")
        assertEquals(0, Log.query(since = System.currentTimeMillis() + 10_000).size)
        assertEquals(1, Log.query(limit = 1).size)
        assertEquals(Log.Level.WARN, Log.Level.parse("warn"))
        assertEquals(Log.Level.ERROR, Log.Level.parse("e"))
        assertEquals(null, Log.Level.parse("громко"))
        Log.configure(minLevel = Log.Level.WARN)
        Log.d("a", "не попадёт"); Log.i("a", "и это тоже")
        assertEquals(4, Log.query().size, "ниже порога не пишется")
    }

    @Test
    fun longMessageIsClipped() {
        Log.detach(); Log.clearMemory()
        Log.configure()
        Log.i("t", "я".repeat(50_000))
        assertTrue(Log.recent(1).single().message.length < 4_100)
    }

    @Test
    fun sampleWritesPerfAndNetwork() {
        Log.detach(); Log.clearMemory()
        Log.configure()
        Log.sample { "пультов 1" }
        val perf = Log.query(text = "perf").last().message
        assertTrue(perf.contains("куча") && perf.contains("пультов 1"), perf)
    }

    @Test
    fun uncleanExitIsNoticedNextLaunch() {
        Log.detach(); Log.clearMemory()
        val dir = createTempDirectory("logmark").toFile()
        Log.toFile(dir)
        Log.detach() // без exited: маркер остался
        Log.clearMemory()
        Log.toFile(dir)
        assertTrue(Log.query().any { it.message.contains("без записи «Выход»") })
        Log.exited("тест")
        Log.detach(); Log.clearMemory()
        Log.toFile(dir)
        assertFalse(Log.query().any { it.message.contains("без записи «Выход»") }, "после честного выхода — чисто")
    }
}
