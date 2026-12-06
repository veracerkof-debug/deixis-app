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
import app.deixis.core.DevInfo
import app.deixis.core.GitHubReleases
import app.deixis.core.UpdateChannel
import app.deixis.core.UpdateTarget
import app.deixis.core.editionOfTag
import app.deixis.core.editionSuffix
import app.deixis.core.latestFor
import app.deixis.core.packageExtension
import app.deixis.core.pickAsset
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Какой пакет нужен устройству по его платформе из [DevInfo]. */
private fun targetOf(platform: String): UpdateTarget? = when {
    platform.contains("tv", ignoreCase = true) && platform.startsWith("android") -> UpdateTarget.TV
    platform.startsWith("android") -> UpdateTarget.PHONE
    platform.contains("win", ignoreCase = true) -> UpdateTarget.WINDOWS
    platform.contains("mac", ignoreCase = true) || platform.contains("darwin", ignoreCase = true) -> UpdateTarget.MAC
    platform.contains("linux", ignoreCase = true) -> UpdateTarget.LINUX
    else -> null
}

// i18n:off
/**
 * Deixis Dev: обновить другое устройство без интернета. Установщик лежит на этом устройстве (скачан заранее с GitHub или положен
 * в папку `update-packages`), уходит на выбранный экран по сети и ставится там. Нужен ключ «Моих устройств» (как у остальных
 * прав Dev). Интернет нужен только для кнопки «Скачать последнюю версию».
 */
@Composable
fun UpdatePushSheet(c: Controller, t: Target, info: DevInfo) {
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val dir = remember { File(c.platform.filesDir, "update-packages").also { it.mkdirs() } }
    val ext = packageExtension(info.platform)
    var tick by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // Файлы подходящего расширения: dir/<версия>/<имя>.
    val files = remember(tick, ext) {
        if (ext == null) emptyList() else dir.listFiles { f -> f.isDirectory }.orEmpty()
            .flatMap { d -> d.listFiles { f -> f.isFile && f.name.endsWith(ext, ignoreCase = true) }.orEmpty().map { d.name to it } }
            .sortedByDescending { it.first }
    }
    Note("Обновить «${info.device}» (${info.platform}, сейчас ${info.appVersion}) без интернета: установщик уходит с этого устройства по сети.")
    if (ext == null) { Note("Это устройство нельзя обновить по сети."); return }
    GHead("Пакеты на этом устройстве")
    Group {
        if (files.isEmpty()) Cell("Пока нет", "Скачайте ниже (нужен интернет) или положите файл ${ext} в папку ${dir.absolutePath}/<версия>/", chevron = null)
        files.forEachIndexed { i, (version, f) ->
            if (i > 0) Sep()
            Cell("${f.name}", "версия $version · ${f.length() / 1_048_576} МБ — нажать, чтобы поставить на ${info.device}", kind = "info", chevron = null, onClick = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        val client = c.clientOf(t)
                        val err = if (client == null) "Нет связи с устройством" else withContext(Dispatchers.IO) {
                            client.pushUpdate(f, version) { sent, total -> status = "Передача: ${sent / 1_048_576} из ${total / 1_048_576} МБ" }
                        }
                        status = err ?: "Отправлено: устройство ставит обновление"
                        busy = false
                        ui.toast(status)
                    }
                }
            })
        }
    }
    Btn("Скачать последнюю версию с GitHub", modifier = Modifier.fillMaxWidth().padding(top = T.gapS), enabled = !busy) {
        busy = true
        status = "Проверка выпусков…"
        scope.launch {
            status = runCatching {
                withContext(Dispatchers.IO) {
                    val target = targetOf(info.platform) ?: error("Платформа не определена")
                    val ed = editionSuffix(info.edition)
                    val all = GitHubReleases().releases().filter { editionOfTag(it.tag) == ed }
                    val release = latestFor(all, if (ed.isEmpty()) UpdateChannel.STABLE else UpdateChannel.TEST) ?: error("Выпусков нет")
                    val asset = pickAsset(release, target, emptyList(), ed) ?: error("В выпуске ${release.version} нет файла для этого устройства")
                    val dest = File(File(dir, release.version).also { it.mkdirs() }, asset.name)
                    GitHubReleases().download(asset.url, dest) { n -> status = "Скачано ${n / 1_048_576} МБ" }
                    "Скачано: ${asset.name}"
                }
            }.getOrElse { "Не вышло: ${it.message ?: "нет связи"}" }
            tick++
            busy = false
        }
    }
    if (status.isNotBlank()) Note(status)
}
// i18n:on
