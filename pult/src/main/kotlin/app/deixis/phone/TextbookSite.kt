package app.deixis.phone

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Свежая копия сайта учебника «Интерактивный русский» с GitHub Pages: главный файл и куски файлы из папки chunks.
 * Лежит в папке данных и важнее вшитой в сборку копии; сеть — только по кнопке и при запуске на Wi-Fi (проверка без загрузки).
 * Куски названы по хэшу содержимого, поэтому уже скачанные не качаются заново. Главный файл заменяется последним,
 * когда все куски на месте: оборванная загрузка ничего не портит.
 */
class TextbookSite(private val dir: File, private val base: String = SITE_BASE) {
    /** Версия скачанной копии (дата и хэш) или пусто, если вшитая. */
    fun version(): String = runCatching { File(dir, "version.txt").readText().trim() }.getOrDefault("")

    /** Файл скачанной копии для адреса страницы; null — отдавать вшитый. */
    fun file(path: String): File? {
        if (path.contains("..") || path.startsWith("/")) return null
        val f = File(dir, path)
        return if (f.isFile && File(dir, "version.txt").isFile) f else null
    }

    /** Хэш главного файла на сайте или null при сбое сети. Загружает только главный файл (около мегабайта). */
    fun latest(): String? = runCatching { hash(get("index.html")) }.getOrNull()

    /** Есть ли на сайте версия новее скачанной; null — не удалось проверить. */
    fun hasNewer(): Boolean? = latest()?.let { it != installedHash() }

    /** Скачать и поставить. Возвращает версию или null при сбое (прежняя копия остаётся). */
    fun update(progress: (done: Int, total: Int) -> Unit): String? = runCatching {
        val index = get("index.html")
        val text = index.toString(Charsets.UTF_8)
        require(index.size > MIN_INDEX && text.contains("<html", ignoreCase = true)) { "not the textbook" }
        val names = chunkNames(text)
        require(names.isNotEmpty()) { "no chunks" }
        val chunks = File(dir, "chunks").also { it.mkdirs() }
        names.forEachIndexed { n, name ->
            progress(n, names.size)
            val f = File(chunks, name)
            if (!f.isFile || f.length() == 0L) {
                val tmp = File(chunks, "$name.part")
                tmp.writeBytes(get("chunks/$name"))
                check(tmp.renameTo(f)) { "rename" }
            }
        }
        progress(names.size, names.size)
        val tmp = File(dir, "index.html.part")
        tmp.writeBytes(index)
        check(tmp.renameTo(File(dir, "index.html")) || (File(dir, "index.html").delete() && tmp.renameTo(File(dir, "index.html")))) { "rename index" }
        chunks.listFiles()?.filter { it.name !in names }?.forEach { it.delete() }
        val v = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date()) + "-" + hash(index)
        File(dir, "hash.txt").writeText(hash(index))
        File(dir, "version.txt").writeText(v)
        v
    }.getOrNull()

    private fun installedHash(): String = runCatching { File(dir, "hash.txt").readText().trim() }.getOrDefault("")

    private fun get(path: String): ByteArray {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.connectTimeout = TIMEOUT; c.readTimeout = TIMEOUT
        c.setRequestProperty("User-Agent", "Deixis")
        try {
            check(c.responseCode == 200) { "http ${c.responseCode}" }
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    companion object {
        const val SITE_BASE = "https://veracerkof-debug.github.io/interactive.russian/"
        private const val TIMEOUT = 20_000
        private const val MIN_INDEX = 100_000
        private val CH = Regex("\"([a-z0-9_]+)\":\\{\"nc\":\\d+,\"hc\":\"([0-9a-f]{8})\"(?:,\"adv\":1,\"ha\":\"([0-9a-f]{8})\")?")
        private val BIG = Regex("\"big\":\\{\"n\":\\d+,\"h\":\"([0-9a-f]{8})\"")

        /** Имена кусков из главного файла: `<глава>.classic.<хэш>.js`, `<глава>.adv.<хэш>.js`, `big.big.<хэш>.js`. */
        fun chunkNames(index: String): Set<String> {
            val out = linkedSetOf<String>()
            CH.findAll(index).forEach { m ->
                out += "${m.groupValues[1]}.classic.${m.groupValues[2]}.js"
                if (m.groupValues[3].isNotEmpty()) out += "${m.groupValues[1]}.adv.${m.groupValues[3]}.js"
            }
            BIG.find(index)?.let { out += "big.big.${it.groupValues[1]}.js" }
            return out
        }

        fun hash(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).take(4).joinToString("") { "%02x".format(it) }
    }
}
