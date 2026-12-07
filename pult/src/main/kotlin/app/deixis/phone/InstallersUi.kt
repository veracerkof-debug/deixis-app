package app.deixis.phone

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.deixis.core.GitHubReleases
import app.deixis.core.UpdateChannel
import app.deixis.core.UpdateTarget
import app.deixis.core.editionOfTag
import app.deixis.core.latestFor
import app.deixis.core.pickAsset
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// i18n:off
/**
 * Deixis Dev: свой склад установщиков. Все нужные сборки (Android-телефон, Android TV, Windows, Mac, Linux; обычная версия и Dev) качаются
 * с GitHub одной кнопкой и лежат на этом устройстве (папка `update-packages/<версия>/`). Дальше любое устройство обновляется отсюда
 * по Wi-Fi («Обновить устройство без интернета»), а ссылку у GitHub и переустановку вручную больше не просят. Сеть — только по кнопке.
 */
@Composable
fun InstallersSheet(c: Controller) {
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val dir = remember { File(c.platform.filesDir, "update-packages").also { it.mkdirs() } }
    var tick by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val files = remember(tick) {
        dir.listFiles { f -> f.isDirectory }.orEmpty().flatMap { d -> d.listFiles { f -> f.isFile }.orEmpty().map { d.name to it } }
            .sortedWith(compareByDescending<Pair<String, File>> { it.first }.thenBy { it.second.name })
    }
    val total = files.sumOf { it.second.length() }
    Note("Установщики хранятся на этом устройстве и уходят на другие по Wi-Fi: ни ссылок, ни GitHub каждый раз. Занято ${total / 1_048_576} МБ.")
    Btn(if (busy) "Идёт загрузка…" else "Скачать свежие для всех устройств", Modifier.fillMaxWidth().padding(top = T.gapS), kind = BtnKind.TINT, icon = "refresh", enabled = !busy) {
        busy = true
        status = "Проверка выпусков…"
        scope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val source = GitHubReleases()
                    val all = source.releases()
                    var got = 0; var have = 0
                    for (ed in listOf("", "dev")) {
                        val release = latestFor(all.filter { editionOfTag(it.tag) == ed }, if (ed.isEmpty()) UpdateChannel.STABLE else UpdateChannel.TEST) ?: continue
                        for (target in UpdateTarget.values()) {
                            val asset = pickAsset(release, target, emptyList(), ed) ?: continue
                            val dest = File(File(dir, release.version).also { it.mkdirs() }, asset.name)
                            if (dest.isFile && dest.length() == asset.size && asset.size > 0) { have++; continue }
                            status = "Скачивается ${asset.name}…"
                            val part = File(dest.parentFile, dest.name + ".part")
                            source.download(asset.url, part) { n -> status = "${asset.name}: ${n / 1_048_576} МБ" }
                            if (!part.renameTo(dest)) { part.delete(); error("Не сохранился ${asset.name}") }
                            got++
                        }
                    }
                    "Готово: скачано $got, уже было $have"
                }
            }.getOrElse { "Не вышло: ${it.message ?: "нет связи"}" }
            status = r; tick++; busy = false; ui.toast(r)
        }
    }
    if (status.isNotBlank()) Note(status, Modifier.padding(top = T.gapS))
    GHead("Сохранено")
    Group {
        if (files.isEmpty()) Cell("Пока пусто", "Нажмите «Скачать свежие для всех устройств» (нужен интернет, один раз)", chevron = null)
        files.forEachIndexed { i, (version, f) ->
            if (i > 0) Sep()
            Cell(f.name, "версия $version · ${f.length() / 1_048_576} МБ — нажать, чтобы удалить", kind = "info", chevron = null, onClick = { f.delete(); f.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete(); tick++ })
        }
    }
}
// i18n:on
