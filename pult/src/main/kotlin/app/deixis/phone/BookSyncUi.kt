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
/**
 * Где учебник «Интерактивный русский» берётся и обновляется: версия на этом устройстве и одна кнопка «Проверить и обновить».
 * Показывается наверху вкладки «Уроки» и в оглавлении книги. Сеть — только по нажатию (CLAUDE.md: сеть по действию оператора).
 */
@Composable
fun TextbookSyncCard(c: Controller) {
    if (!c.platform.edition.textbookSync) return
    val ui = LocalUi.current
    val prefs = remember { c.platform.prefs("textbook-sync") }
    val scope = rememberCoroutineScope()
    var have by remember { mutableStateOf(prefs.getString("version", "") ?: "") }
    var checked by remember { mutableStateOf(prefs.getString("checked", "") ?: "") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Group {
        Cell(
            "Учебник «Интерактивный русский»",
            (if (have.isBlank()) "ещё не загружен" else "версия $have") + (if (checked.isNotBlank()) " · проверено $checked" else "") + "\nИсточник: сайт учебника на GitHub",
            kind = "info", chevron = null,
        )
    }
    Btn(if (busy) "Идёт загрузка…" else "Проверить и обновить", Modifier.fillMaxWidth(), kind = BtnKind.TINT, icon = "refresh", enabled = !busy) {
        busy = true
        status = "Проверка версии…"
        scope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val meta = app.deixis.core.book.BookSync.remote()
                    if (meta.version == have && c.books.list.value.isNotEmpty()) return@withContext "Уже последняя версия ($have)"
                    status = "Загрузка учебника…"
                    val dir = java.io.File(c.platform.cacheDir, "textbook").also { it.mkdirs() }
                    val out = java.io.File(dir, "book.json")
                    app.deixis.core.book.BookSync.fetchTo(java.io.File(dir, "book.gz"), out) { n -> status = "Загружено ${n / 1_048_576} МБ" }
                    status = "Установка…"
                    val id = c.books.importTrusted(out)
                    out.delete()
                    if (id == null) "Файл учебника не прошёл проверку"
                    else { prefs.edit { putString("version", meta.version) }; have = meta.version; "Готово: версия ${meta.version}" }
                }
            }.getOrElse { "Не вышло: ${it.message ?: "нет связи"}" }
            checked = java.text.SimpleDateFormat("d.MM HH:mm", java.util.Locale.ROOT).format(java.util.Date())
            prefs.edit { putString("checked", checked) }
            status = r
            busy = false
            ui.toast(r)
        }
    }
    if (status.isNotBlank()) Note(status, Modifier.padding(top = T.gapS))
}
// i18n:on
