package app.deixis.phone

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.deixis.core.DevFileList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// i18n:off
/**
 * «Файлы устройства» (только Deixis Dev): папка данных программы на подключённом устройстве — смотреть, забирать текст,
 * класть файлы с этого устройства, удалять. Нужна, когда другая версия не показывает, что у неё внутри (docs/dev/ECOSYSTEM.md).
 */
@Composable
fun DevFilesSheet(c: Controller, t: Target) {
    val ui = LocalUi.current
    val host = LocalHost.current
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<DevFileList?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<String?>(null) }
    val client = c.clientOf(t)

    val pick = rememberFilePicker { uris -> uris.firstOrNull()?.let { picked = it } }

    LaunchedEffect(t.id, path, tick) {
        loaded = false
        list = if (client == null) null else withContext(Dispatchers.IO) { client.devFiles(path) }
        loaded = true
    }
    // Выбранный файл уходит в открытую папку под своим именем.
    LaunchedEffect(picked) {
        val u = picked ?: return@LaunchedEffect
        picked = null
        val name = java.net.URLDecoder.decode(u.substringAfterLast('/').substringAfterLast(':'), "UTF-8").ifBlank { "file" }
        val ok = withContext(Dispatchers.IO) {
            val bytes = runCatching { host.platform.open(u)?.use { it.readBytes() } }.getOrNull()
            bytes != null && client?.devFilePut(listOf(path, name).filter { it.isNotEmpty() }.joinToString("/"), bytes) == true
        }
        ui.toast(if (ok) "«$name» положен на устройство" else "Не удалось положить «$name»")
        tick++
    }

    val l = list
    if (l == null) {
        Note(if (loaded) "Нет прав или устройство не отвечает." else "Загрузка…")
        Btn("Ещё раз", Modifier.fillMaxWidth().padding(top = T.gap), icon = "refresh") { tick++ }
        return
    }
    Note("«${t.name}» · /${l.path}")
    if (path.isNotEmpty()) Group(Modifier.padding(top = T.gapS)) {
        Cell("..", "Наверх", chevron = null, onClick = { path = path.substringBeforeLast('/', "") })
    }
    if (l.entries.isEmpty()) Note("Пусто", Modifier.padding(top = T.gap))
    else Group(Modifier.padding(top = T.gap)) {
        l.entries.forEachIndexed { n, e ->
            if (n > 0) Sep(T.gutter)
            val full = listOf(path, e.name).filter { it.isNotEmpty() }.joinToString("/")
            Cell(
                if (e.dir) e.name + "/" else e.name,
                if (e.dir) "папка" else "${e.size} Б",
                chevron = null,
                onClick = {
                    if (e.dir) path = full
                    else ui.push(e.name) { DevFileActions(c, t, full, e.size) { tick++ } }
                },
            )
        }
    }
    Btn("Положить файл с этого устройства сюда", Modifier.fillMaxWidth().padding(top = T.gap), icon = "plus") { pick.launch(arrayOf("*/*")) }
    Btn("Обновить", Modifier.fillMaxWidth().padding(top = T.gapS), icon = "refresh") { tick++ }
}

@Composable
private fun DevFileActions(c: Controller, t: Target, path: String, size: Long, changed: () -> Unit) {
    val ui = LocalUi.current
    val host = LocalHost.current
    val scope = rememberCoroutineScope()
    val client = c.clientOf(t)
    Note("$path · $size Б")
    if (size <= TEXT_MAX) Btn("Скопировать как текст", Modifier.fillMaxWidth().padding(top = T.gap), icon = "copy") {
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { client?.devFileGet(path) }
            if (bytes == null) ui.toast("Не удалось прочитать") else { host.platform.copyText(String(bytes, Charsets.UTF_8)); ui.toast("Скопировано") }
        }
    }
    Btn("Удалить с устройства", Modifier.fillMaxWidth().padding(top = T.gapS), icon = "close") {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { client?.devFileDelete(path) == true }
            ui.toast(if (ok) "Удалено" else "Не удалось удалить")
            if (ok) { changed(); ui.close() }
        }
    }
}

private const val TEXT_MAX = 512L * 1024
// i18n:on
