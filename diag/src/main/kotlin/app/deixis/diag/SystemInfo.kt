package app.deixis.diag

import kotlinx.serialization.Serializable
import java.io.File

/** Характеристики и состояние устройства для администратора-разработчика (Deixis Dev): без названий материалов. */
@Serializable
data class SystemSnapshot(
    val os: String,
    val arch: String,
    val runtime: String,
    val cpu: String,
    val cores: Int,
    /** Нагрузка процессора за минуту (где ОС её сообщает), иначе -1. */
    val load: Double,
    val heapUsed: Long,
    val heapMax: Long,
    /** Оперативная память устройства: всего и доступно (0 — ОС не сообщает). */
    val ramTotal: Long,
    val ramFree: Long,
    val diskTotal: Long,
    val diskFree: Long,
    val uptimeSec: Long,
    val network: List<String>,
)

object SystemInfo {
    fun snapshot(dataDir: File? = null): SystemSnapshot {
        val rt = Runtime.getRuntime()
        val mem = meminfo()
        val os = osBean()
        return SystemSnapshot(
            os = listOfNotNull(System.getProperty("os.name"), System.getProperty("os.version")).joinToString(" "),
            arch = System.getProperty("os.arch").orEmpty(),
            runtime = "${System.getProperty("java.vm.name").orEmpty()} ${System.getProperty("java.version").orEmpty()}".trim(),
            cpu = cpuName(),
            cores = rt.availableProcessors(),
            load = runCatching { (os?.javaClass?.getMethod("getSystemLoadAverage")?.invoke(os) as? Double) ?: -1.0 }.getOrDefault(-1.0),
            heapUsed = rt.totalMemory() - rt.freeMemory(),
            heapMax = rt.maxMemory(),
            ramTotal = mem?.first ?: osLong(os, "getTotalMemorySize", "getTotalPhysicalMemorySize"),
            ramFree = mem?.second ?: osLong(os, "getFreeMemorySize", "getFreePhysicalMemorySize"),
            diskTotal = dataDir?.let { runCatching { it.totalSpace }.getOrDefault(0L) } ?: 0L,
            diskFree = dataDir?.let { runCatching { it.usableSpace }.getOrDefault(0L) } ?: 0L,
            uptimeSec = (System.currentTimeMillis() - Log.startedAt) / 1000,
            network = Log.networkSignature().split(", ").filter { it.isNotBlank() },
        )
    }

    /** MemTotal и MemAvailable из /proc/meminfo (Linux, Android), в байтах. */
    private fun meminfo(): Pair<Long, Long>? = runCatching {
        val f = File("/proc/meminfo").takeIf { it.isFile } ?: return null
        val kb = f.readLines().associate { l -> l.substringBefore(':') to (l.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L) }
        val total = kb["MemTotal"] ?: return null
        total * 1024 to (kb["MemAvailable"] ?: kb["MemFree"] ?: 0L) * 1024
    }.getOrNull()

    private fun osBean(): Any? = runCatching {
        Class.forName("java.lang.management.ManagementFactory").getMethod("getOperatingSystemMXBean").invoke(null)
    }.getOrNull()

    private fun osLong(os: Any?, vararg names: String): Long {
        os ?: return 0L
        for (n in names) {
            val v = runCatching {
                val m = os.javaClass.getMethod(n).also { it.isAccessible = true }
                (m.invoke(os) as? Number)?.toLong()
            }.getOrNull()
            if (v != null && v > 0) return v
        }
        return 0L
    }

    private fun cpuName(): String {
        val f = File("/proc/cpuinfo").takeIf { it.isFile }
        if (f != null) {
            val lines = runCatching { f.readLines() }.getOrDefault(emptyList())
            for (key in listOf("model name", "Hardware", "Processor")) {
                lines.firstOrNull { it.startsWith(key) }?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        return System.getenv("PROCESSOR_IDENTIFIER") ?: System.getProperty("os.arch").orEmpty()
    }
}
