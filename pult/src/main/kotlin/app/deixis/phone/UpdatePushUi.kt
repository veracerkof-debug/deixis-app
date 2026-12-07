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
import app.deixis.core.checkUpdatePackage
import app.deixis.core.fetchVerified
import app.deixis.core.watchInstall
import app.deixis.core.editionOfTag
import app.deixis.core.editionSuffix
import app.deixis.core.latestFor
import app.deixis.core.packageExtension
import app.deixis.core.pickAsset
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Какой пакет нужен устройству по его платформе и версии программы из [DevInfo]. */
private fun targetOf(info: DevInfo): UpdateTarget? = when {
    info.platform.startsWith("android") && info.edition == "tv" -> UpdateTarget.TV
    // Экран сообщил версию программы и она не Deixis TV: на телевизоре может стоять и обычный Deixis — ему нужен его APK.
    info.platform.startsWith("android") && info.edition.isNotEmpty() -> UpdateTarget.PHONE
    info.platform.contains("tv", ignoreCase = true) && info.platform.startsWith("android") -> UpdateTarget.TV
    info.platform.startsWith("android") -> UpdateTarget.PHONE
    info.platform.contains("win", ignoreCase = true) -> UpdateTarget.WINDOWS
    info.platform.contains("mac", ignoreCase = true) || info.platform.contains("darwin", ignoreCase = true) -> UpdateTarget.MAC
    info.platform.contains("linux", ignoreCase = true) -> UpdateTarget.LINUX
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
                    // Сверка до передачи: не та версия программы или версия старее установленной — отказ сразу, а не после 100 МБ.
                    val refusal = checkUpdatePackage(f.name, version, info.platform, info.edition, info.appVersion)
                    if (refusal != null) { status = refusal; ui.toast(refusal) } else {
                    busy = true
                    scope.launch {
                        val client = c.clientOf(t)
                        val err = if (client == null) "Нет связи с устройством" else withContext(Dispatchers.IO) {
                            client.pushUpdate(f, version) { sent, total -> status = "Передача: ${sent / 1_048_576} из ${total / 1_048_576} МБ" }
                        }
                        if (err != null || client == null) status = err ?: "Нет связи с устройством"
                        else {
                            // «Принято» (202) ещё не «поставлено»: опрашиваем экран, пока не станет известен итог.
                            status = "Передано. Экран ставит обновление…"
                            val r = withContext(Dispatchers.IO) { watchInstall(version, { client.update() }, onStage = { o -> status = o.text }) }
                            status = r.text
                        }
                        busy = false
                        ui.toast(status)
                    }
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
                    val target = targetOf(info) ?: error("Платформа не определена")
                    val ed = editionSuffix(info.edition)
                    val source = GitHubReleases()
                    val all = source.releases(ed).filter { editionOfTag(it.tag) == ed }
                    val release = latestFor(all, if (ed.isEmpty()) UpdateChannel.STABLE else UpdateChannel.TEST) ?: error("Выпусков нет")
                    val asset = pickAsset(release, target, emptyList(), ed) ?: error("В выпуске ${release.version} нет файла для этого устройства")
                    val dest = File(File(dir, release.version).also { it.mkdirs() }, asset.name)
                    // В «.part», с проверкой размера и SHA-256, и только потом под настоящим именем: оборванный файл на склад не попадает.
                    val fresh = fetchVerified(source, release, asset, dest) { n -> status = "Скачано ${n / 1_048_576} МБ" }
                    if (fresh) "Скачано и проверено: ${asset.name}" else "Уже есть и цел: ${asset.name}"
                }
            }.getOrElse { "Не вышло: ${it.message ?: "нет связи"}" }
            tick++
            busy = false
        }
    }
    if (status.isNotBlank()) Note(status)
}
// i18n:on
