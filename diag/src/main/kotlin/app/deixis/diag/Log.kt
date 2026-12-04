package app.deixis.diag

import kotlinx.serialization.Serializable
import java.io.File
import java.io.OutputStream
import java.io.PrintStream
import java.net.NetworkInterface
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Журнал Deixis — один на всех площадках (телефон, ТВ, компьютер), во всех версиях. Подробный, но с жёстким потолком:
 * в памяти — кольцо не больше [DEFAULT_MEMORY_BYTES] (старые записи вытесняются), на диске — не больше
 * [DEFAULT_DISK_BYTES] в нескольких сегментах (log.txt, log.old.txt, log.old2.txt, …: переполнился — самый старый
 * удаляется). Пределы меняет [configure]. Журнал никуда не уходит сам: оператор пересылает отчёт, а Deixis Dev читает
 * журнал подключённого устройства по своему праву (`/api/dev/log`).
 *
 * Приватность: в журнал не идут названия и тексты материалов пользователя (песни, слайды, имена файлов) — только
 * вид, размеры и короткие отпечатки. Это правило тех, кто пишет в журнал; [clip] — общая страховка от длинных строк.
 */
object Log {
    enum class Level {
        DEBUG, INFO, WARN, ERROR;

        companion object {
            /** «warn», «W», «3»-подобные не нужны: имя уровня или его первая буква; неизвестное — null. */
            fun parse(s: String?): Level? {
                val v = s?.trim()?.uppercase().orEmpty()
                if (v.isEmpty()) return null
                return entries.firstOrNull { it.name == v } ?: entries.firstOrNull { v.length == 1 && it.name.startsWith(v) }
            }
        }
    }

    /** Теги-категории: чем занята запись. Тег — свободная строка, эти — общие для всех площадок. */
    object Tag {
        const val APP = "app"
        const val NET = "net"
        const val CONN = "conn"
        const val PAIR = "pair"
        const val SHOW = "show"
        const val PERF = "perf"
        const val CRASH = "crash"
        const val DIAG = "diag"
    }

    @Serializable
    data class Entry(val at: Long, val level: Level, val tag: String, val message: String) {
        override fun toString(): String = "${TIME.format(Instant.ofEpochMilli(at))} ${level.name.first()} $tag: $message"
        internal fun size(): Int = ENTRY_OVERHEAD + (tag.length + message.length) * 2
    }

    /** Пределы журнала. */
    data class Limits(val diskBytes: Long, val memoryBytes: Long, val minLevel: Level)

    private val lock = Any()
    private val ring = ArrayDeque<Entry>()
    private var ringBytes = 0L
    private var diskLimit = DEFAULT_DISK_BYTES
    private var memoryLimit = DEFAULT_MEMORY_BYTES
    @Volatile private var minLevel = Level.DEBUG

    @Volatile private var file: File? = null
    private var dir: File? = null
    private var out: OutputStream? = null
    private var written = 0L

    /** Когда процесс начал работу (для «аптайма»). */
    val startedAt: Long = System.currentTimeMillis()

    val limits: Limits get() = synchronized(lock) { Limits(diskLimit, memoryLimit, minLevel) }

    /**
     * Пределы журнала: [diskBytes] — всё, что лежит на диске (все сегменты вместе), [memoryBytes] — кольцо в памяти,
     * [minLevel] — ниже этого уровня записи отбрасываются. Применяется сразу: лишнее вытесняется.
     */
    fun configure(diskBytes: Long = DEFAULT_DISK_BYTES, memoryBytes: Long = DEFAULT_MEMORY_BYTES, minLevel: Level = Level.DEBUG) = synchronized(lock) {
        diskLimit = diskBytes.coerceAtLeast(MIN_DISK_BYTES)
        memoryLimit = memoryBytes.coerceAtLeast(MIN_MEMORY_BYTES)
        this.minLevel = minLevel
        trimRing()
        dir?.let { d ->
            if (written >= segmentBytes()) rotate(d)
            trimDisk(d)
        }
    }

    /** Писать ещё и в файл [dir]/log.txt; прежний журнал сдвигается в log.old.txt, а тот — дальше по сегментам. */
    fun toFile(dir: File) {
        synchronized(lock) {
            if (file != null) return
            runCatching {
                dir.mkdirs()
                val marker = File(dir, MARKER)
                val unclean = marker.isFile
                shift(dir)
                this.dir = dir
                open(dir)
                trimDisk(dir)
                // То, что записано до файла (запуск, первые ошибки), — в начало файла.
                ring.forEach { writeLine(it.toString()) }
                runCatching { marker.writeText(System.currentTimeMillis().toString()) }
                if (unclean) add(Level.INFO, Tag.APP, "Прошлый запуск завершился без записи «Выход»: сбой, процесс снят системой или потеря питания")
            }
        }
    }

    /** Отвязать журнал от файла (смена папки, тесты). Память не очищается. */
    fun detach() = synchronized(lock) {
        runCatching { out?.close() }
        out = null; file = null; dir = null; written = 0
    }

    /** Очистить кольцо в памяти (тесты). */
    fun clearMemory() = synchronized(lock) { ring.clear(); ringBytes = 0 }

    /** Файл журнала (если пишется). */
    val logFile: File? get() = file

    /**
     * Журнал прошлого запуска (log.old.txt). Новый запуск начинает журнал заново, поэтому после обновления или
     * перезапуска всё, что было до него, лежит здесь: в отчёт идёт и он.
     */
    val previousFile: File? get() = dir?.let { segment(it, 1) }?.takeIf { it.isFile }

    /** Все сегменты на диске, старые первыми. */
    fun files(): List<File> = dir?.let { d -> (SEGMENTS - 1 downTo 0).map { segment(d, it) }.filter { it.isFile } }.orEmpty()

    /** Сколько журнал занимает на диске. */
    fun diskUsed(): Long = files().sumOf { it.length() }

    /**
     * Весь журнал с диска одним текстом, старое первым; если больше [maxBytes] — берётся хвост (с начала строки).
     * Без файла — записи из памяти.
     */
    fun fullText(maxBytes: Long = Long.MAX_VALUE): String {
        val parts = synchronized(lock) { out?.flush(); files() }
        if (parts.isEmpty()) return recent(Int.MAX_VALUE).joinToString("\n").tailBytes(maxBytes)
        val text = StringBuilder()
        val budget = if (maxBytes == Long.MAX_VALUE) Long.MAX_VALUE else maxBytes
        // Идём от нового к старому, пока помещается, потом разворачиваем.
        val chunks = ArrayList<String>()
        var left = budget
        for (f in parts.asReversed()) {
            if (left <= 0) break
            val s = runCatching { f.readText() }.getOrDefault("")
            chunks += s.tailBytes(left)
            left -= s.toByteArray().size
        }
        chunks.asReversed().forEach { text.append(it) }
        return text.toString()
    }

    fun d(tag: String, message: String) = add(Level.DEBUG, tag, message)
    fun i(tag: String, message: String) = add(Level.INFO, tag, message)
    fun w(tag: String, message: String, e: Throwable? = null) = add(Level.WARN, tag, message + (e?.let { ": " + it.brief() } ?: ""))
    fun e(tag: String, message: String, e: Throwable? = null) =
        add(Level.ERROR, tag, message + (e?.let { "\n" + it.stackTraceToString().lines().take(STACK_LINES).joinToString("\n") } ?: ""))

    private fun add(level: Level, tag: String, message: String) {
        if (level < minLevel) return
        val entry = Entry(System.currentTimeMillis(), level, tag.take(MAX_TAG), clip(message))
        synchronized(lock) {
            ring.addLast(entry)
            ringBytes += entry.size()
            trimRing()
            writeLine(entry.toString())
        }
    }

    private fun trimRing() {
        while (ringBytes > memoryLimit && ring.size > 1) ringBytes -= ring.removeFirst().size()
    }

    /** Слишком длинная строка не съедает предел: хвост обрезается. */
    fun clip(s: String, max: Int = MAX_MESSAGE): String = if (s.length <= max) s else s.take(max) + "… (+${s.length - max})"

    private fun writeLine(line: String) {
        val d = dir ?: return
        runCatching {
            val bytes = (line + "\n").toByteArray()
            if (written > 0 && written + bytes.size > segmentBytes()) { rotate(d); trimDisk(d) }
            val o = out ?: return
            o.write(bytes); o.flush()
            written += bytes.size
        }
    }

    // ——— Сегменты: 0 = log.txt, 1 = log.old.txt, k = log.old{k}.txt ———

    private fun segment(d: File, i: Int) = File(d, when (i) { 0 -> NAME; 1 -> OLD; else -> "log.old$i.txt" })

    private fun segmentBytes() = (diskLimit / SEGMENTS).coerceAtLeast(MIN_SEGMENT_BYTES)

    /** Сдвинуть сегменты на один: самый старый удаляется. */
    private fun shift(d: File) {
        segment(d, SEGMENTS - 1).delete()
        for (i in SEGMENTS - 2 downTo 0) {
            val f = segment(d, i)
            if (f.isFile) { val to = segment(d, i + 1); to.delete(); f.renameTo(to) }
        }
    }

    private fun open(d: File) {
        val f = segment(d, 0)
        out = f.outputStream().buffered()
        file = f
        written = 0
    }

    private fun rotate(d: File) {
        runCatching { out?.close() }
        out = null
        shift(d)
        open(d)
    }

    /** Больше предела — удаляются самые старые сегменты. */
    private fun trimDisk(d: File) {
        var i = SEGMENTS - 1
        while (i >= 1 && (1..SEGMENTS - 1).sumOf { segment(d, it).length() } + written > diskLimit) {
            segment(d, i).delete(); i--
        }
    }

    // ——— Выборка ———

    /** Последние [n] записей, старые первыми. */
    fun recent(n: Int = KEEP): List<Entry> = synchronized(lock) { ring.toList() }.takeLast(n)

    /**
     * Выборка из памяти: не старше [since] (мс, Unix), не ниже [minLevel], с [text] в теге или сообщении; последние [limit],
     * старые первыми.
     */
    fun query(since: Long = 0, minLevel: Level = Level.DEBUG, limit: Int = KEEP, text: String? = null): List<Entry> {
        val t = text?.trim()?.takeIf { it.isNotEmpty() }
        return recent(Int.MAX_VALUE).filter {
            it.at >= since && it.level >= minLevel && (t == null || it.tag.contains(t, true) || it.message.contains(t, true))
        }.takeLast(limit.coerceAtLeast(0))
    }

    /** Ошибки и предупреждения последнего времени — для диагностики. */
    fun problems(n: Int = PROBLEMS): List<Entry> = recent(Int.MAX_VALUE).filter { it.level >= Level.WARN }.takeLast(n)

    // ——— Жизнь программы ———

    @Volatile private var hooked = false

    /** Запуск программы: версия, система, железо; запись «Выход» при завершении процесса. */
    fun started(app: String, version: String) {
        val rt = Runtime.getRuntime()
        i(Tag.APP, "Запуск $app $version · ${Diagnostics.system()} · ${System.getProperty("os.arch").orEmpty()} · ядер ${rt.availableProcessors()} · память до ${rt.maxMemory() / MB} МБ · журнал ≤ ${limits.diskBytes / MB} МБ на диске, ≤ ${limits.memoryBytes / 1024} КБ в памяти")
        if (!hooked) {
            hooked = true
            runCatching { rt.addShutdownHook(Thread { exited("процесс завершается") }.apply { name = "deixis-log-exit" }) }
        }
    }

    /** Выход: честное завершение. Без этой записи следующий запуск пометит прошлый как аварийный. */
    fun exited(reason: String) {
        i(Tag.APP, "Выход: $reason · работал ${(System.currentTimeMillis() - startedAt) / 1000} с")
        synchronized(lock) {
            runCatching { out?.flush() }
            dir?.let { runCatching { File(it, MARKER).delete() } }
        }
    }

    // ——— Производительность, память, сеть: раз в 30 с ———

    private var monitor: Thread? = null
    private var netSignature: String? = null

    /** Строка о нагрузке: куча, потоки, нагрузка процессора (где ОС её сообщает), размер журнала. */
    fun perfLine(): String {
        val rt = Runtime.getRuntime()
        val used = (rt.totalMemory() - rt.freeMemory()) / MB
        val load = runCatching {
            val os = Class.forName("java.lang.management.ManagementFactory").getMethod("getOperatingSystemMXBean").invoke(null)
            (os.javaClass.getMethod("getSystemLoadAverage").invoke(os) as Double).takeIf { it >= 0 }
        }.getOrNull()
        return "куча $used/${rt.maxMemory() / MB} МБ · потоков ${Thread.activeCount()}" +
            (load?.let { " · нагрузка ${"%.2f".format(java.util.Locale.ROOT, it)}" } ?: "") +
            " · журнал ${diskUsed() / 1024} КБ на диске, ${ringBytes / 1024} КБ в памяти"
    }

    /**
     * Раз в [periodMs] (30 с) пишет производительность и память; смену сети (адреса интерфейсов) — сразу, когда заметит.
     * [extra] — площадка добавляет своё (сколько пультов на связи, что показывается — без названий).
     */
    fun startMonitor(periodMs: Long = MONITOR_MS, extra: () -> String = { "" }) {
      synchronized(lock) {
        if (monitor != null) return
        monitor = Thread {
            while (!Thread.currentThread().isInterrupted) {
                runCatching { sample(extra) }
                try { Thread.sleep(periodMs) } catch (e: InterruptedException) { break }
            }
        }.apply { isDaemon = true; name = "deixis-log-monitor"; start() }
      }
    }

    fun stopMonitor() = synchronized(lock) { monitor?.interrupt(); monitor = null }

    /** Одна выборка монитора: производительность и проверка смены сети. */
    fun sample(extra: () -> String = { "" }) {
        i(Tag.PERF, perfLine() + extra().let { if (it.isBlank()) "" else " · $it" })
        val net = networkSignature()
        val prev = netSignature
        netSignature = net
        if (prev == null) i(Tag.NET, "Сеть: ${net.ifEmpty { "нет адресов" }}")
        else if (prev != net) w(Tag.NET, "Сеть изменилась: ${prev.ifEmpty { "нет адресов" }} → ${net.ifEmpty { "нет адресов" }}")
    }

    /** Адреса интерфейсов (кроме loopback), по возрастанию — для сравнения «стало иначе». */
    fun networkSignature(): String = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { n -> n.inetAddresses.toList().filterIsInstance<java.net.Inet4Address>().map { "${n.name}=${it.hostAddress}" } }
            .sorted().joinToString(", ")
    }.getOrDefault("")

    // ——— Консоль и необработанные ошибки ———

    /**
     * Компьютер: всё, что программа печатает в консоль, — тоже в журнал (у программы из установщика консоли нет),
     * и необработанные ошибки — с причиной.
     */
    fun captureConsole() {
        System.setErr(PrintStream(LineSink(System.err, Level.WARN), true, "UTF-8"))
        System.setOut(PrintStream(LineSink(System.out, Level.INFO), true, "UTF-8"))
        catchUncaught()
    }

    /** Необработанная ошибка — в журнал до того, как процесс упадёт. */
    fun catchUncaught() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, ex ->
            e(Tag.CRASH, "Необработанная ошибка в потоке ${t.name}", ex)
            previous?.uncaughtException(t, ex)
        }
    }

    /** Поток консоли: печатает как раньше и складывает строки в журнал. */
    private class LineSink(private val pass: OutputStream, private val level: Level) : OutputStream() {
        private val line = java.io.ByteArrayOutputStream()
        override fun write(b: Int) {
            runCatching { pass.write(b) }
            if (b == '\n'.code) flushLine() else line.write(b)
        }
        override fun flush() { runCatching { pass.flush() } }
        @Synchronized private fun flushLine() {
            val s = line.toString(Charsets.UTF_8).trimEnd()
            line.reset()
            if (s.isNotEmpty()) add(level, "console", s)
        }
    }

    private fun String.tailBytes(max: Long): String {
        if (max == Long.MAX_VALUE || toByteArray().size <= max) return this
        val tail = String(toByteArray().takeLast(max.toInt().coerceAtLeast(0)).toByteArray(), Charsets.UTF_8)
        // Обрезанная посередине первая строка отбрасывается.
        return tail.substringAfter('\n', tail)
    }

    private fun Throwable.brief() = "${javaClass.simpleName}: ${message.orEmpty()}"

    private const val NAME = "log.txt"
    private const val OLD = "log.old.txt"
    private const val MARKER = "running.marker"
    private const val KEEP = 400
    private const val PROBLEMS = 20
    private const val STACK_LINES = 14
    private const val MB = 1_048_576L
    private const val ENTRY_OVERHEAD = 64
    private const val MAX_MESSAGE = 4_000
    private const val MAX_TAG = 24
    /** Сегментов на диске: текущий и три прежних. */
    private const val SEGMENTS = 4
    private const val MIN_SEGMENT_BYTES = 1_024L
    private const val MIN_DISK_BYTES = 4L * 1_024
    private const val MIN_MEMORY_BYTES = 4L * 1_024
    const val DEFAULT_DISK_BYTES = 20L * 1_048_576
    const val DEFAULT_MEMORY_BYTES = 2L * 1_048_576
    const val MONITOR_MS = 30_000L
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())
}
