package app.deixis.phone

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Учебник обновляется с сайта по кнопке в версиях Dev, Teacher и Education (у ученика и в обычном Deixis — нет). */
val Edition.textbookSync: Boolean get() = this == Edition.DEV || this == Edition.TEACHER || this == Edition.EDUCATION

// i18n:off
/** Состояние обновления учебника: версия на устройстве и запуск проверки. Сеть — только по нажатию (CLAUDE.md). */
class TextbookSync(private val c: Controller, private val ui: Ui, private val scope: kotlinx.coroutines.CoroutineScope) {
    private val prefs = c.platform.prefs("textbook-sync")
    var have by mutableStateOf(prefs.getString("version", "") ?: "")
    var busy by mutableStateOf(false)
    var progress by mutableStateOf("")

    /** Вшитый в сборку учебник (с ответами) ставится сам при первом входе и при новой сборке: ни сети, ни GitHub. */
    suspend fun installBundled() {
        val (version, raw) = c.platform.bundledTextbook() ?: return
        if (have == version && c.books.list.value.isNotEmpty()) { raw.close(); return }
        busy = true; progress = "Установка учебника…"
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                var bytes = app.deixis.core.BundledBook.readAll(raw)
                if (app.deixis.core.BundledBook.isEncrypted(bytes)) {
                    // Зашифрованная книга: без ключа автора не открывается (ничего не ставится), с ним — расшифровывается один раз.
                    val key = c.platform.prefs("license-dev").getString("priv", "") ?: ""
                    bytes = app.deixis.core.BundledBook.decrypt(bytes, key, version) ?: return@runCatching null
                }
                val out = java.io.File(java.io.File(c.platform.cacheDir, "textbook").also { it.mkdirs() }, "bundled.json")
                java.util.zip.GZIPInputStream(bytes.inputStream().buffered()).use { z -> out.outputStream().buffered().use { z.copyTo(it) } }
                c.books.importTrusted(out).also { out.delete() }
            }.getOrNull() != null
        }
        if (ok) { prefs.edit { putString("version", version) }; have = version }
        progress = ""; busy = false
    }

    fun run() {
        if (busy) return
        // Вшитая версия — с ответами к упражнениям; на сайте книга без ответов, поэтому заменять её нельзя (обновляется новой сборкой).
        if (have.endsWith("+otvety")) { ui.toast("Вшита версия учебника с ответами; она обновляется вместе с новой сборкой"); return }
        busy = true
        progress = "Проверка версии…"
        scope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val meta = app.deixis.core.book.BookSync.remote()
                    if (meta.version == have && c.books.list.value.isNotEmpty()) return@withContext "Учебник последней версии ($have)"
                    progress = "Загрузка учебника…"
                    val dir = java.io.File(c.platform.cacheDir, "textbook").also { it.mkdirs() }
                    val out = java.io.File(dir, "book.json")
                    app.deixis.core.book.BookSync.fetchTo(java.io.File(dir, "book.gz"), out) { n -> progress = "Загружено ${n / 1_048_576} МБ" }
                    progress = "Установка…"
                    val id = c.books.importTrusted(out)
                    out.delete()
                    if (id == null) "Файл учебника не прошёл проверку"
                    else { prefs.edit { putString("version", meta.version) }; have = meta.version; "Учебник обновлён: версия ${meta.version}" }
                }
            }.getOrElse { "Не вышло: ${it.message ?: "нет связи"}" }
            prefs.edit { putString("checked", java.text.SimpleDateFormat("d.MM HH:mm", java.util.Locale.ROOT).format(java.util.Date())) }
            progress = ""
            busy = false
            ui.toast(r)
        }
    }
}

@Composable
fun rememberTextbookSync(c: Controller, ui: Ui): TextbookSync? {
    if (!c.platform.edition.textbookSync) return null
    val scope = rememberCoroutineScope()
    val sync = remember { TextbookSync(c, ui, scope) }
    androidx.compose.runtime.LaunchedEffect(Unit) { sync.installBundled() }
    return sync
}

/** Маленькая строка обновления учебника: версия мелким шрифтом и значок «обновить» (в шапке раздела, а не карточкой на пол-экрана). */
@Composable
fun TextbookSyncBar(sync: TextbookSync?) {
    if (sync == null) return
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(horizontal = T.gutter), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Txt(
            if (sync.busy) sync.progress else if (sync.have.isBlank()) "Учебник не загружен" else "Версия учебника ${sync.have}",
            T.fLabel, P.current.l2, modifier = Modifier.weight(1f), lines = 1,
        )
        IconBtn("refresh", if (sync.busy) "Идёт загрузка" else "Проверить и обновить учебник") { sync.run() }
    }
}
// i18n:on
