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
import app.deixis.core.fetchVerified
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
        dir.listFiles { f -> f.isDirectory }.orEmpty().flatMap { d -> d.listFiles { f -> f.isFile && !f.name.endsWith(".part") }.orEmpty().map { d.name to it } }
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
                    val lacks = mutableListOf<String>()   // чего в выпуске нет совсем
                    val failed = mutableListOf<String>()  // что не скачалось или не прошло проверку
                    // Оборванные загрузки прошлых раз не нужны: докачки у склада нет, файл качается заново.
                    dir.listFiles { f -> f.isDirectory }.orEmpty().forEach { d -> d.listFiles { f -> f.name.endsWith(".part") }.orEmpty().forEach { it.delete() } }
                    for (ed in listOf("", "dev")) {
                        val label = if (ed.isEmpty()) "" else " (Dev)"
                        val release = latestFor(all.filter { editionOfTag(it.tag) == ed }, if (ed.isEmpty()) UpdateChannel.STABLE else UpdateChannel.TEST)
                        if (release == null) { lacks += "выпуск${label.ifEmpty { " Deixis" }}"; continue }
                        for (target in UpdateTarget.values()) {
                            val asset = pickAsset(release, target, emptyList(), ed)
                            if (asset == null) { lacks += targetTitle(target) + label; continue }
                            val dest = File(File(dir, release.version).also { it.mkdirs() }, asset.name)
                            status = "Скачивается ${asset.name}…"
                            try {
                                // В «.part», размер и SHA-256 сверяются до переименования; целый файл на складе пропускается.
                                if (fetchVerified(source, release, asset, dest) { n -> status = "${asset.name}: ${n / 1_048_576} МБ" }) got++ else have++
                            } catch (e: Exception) { failed += "${asset.name} (${e.message ?: "ошибка"})" }
                        }
                    }
                    buildString {
                        append("Готово: скачано $got, уже было $have")
                        if (lacks.isNotEmpty()) append(". Нет в выпуске: ${lacks.joinToString(", ")}")
                        if (failed.isNotEmpty()) append(". Не скачалось или не прошло проверку: ${failed.joinToString("; ")}")
                    }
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
            Cell(f.name, "версия $version · ${f.length() / 1_048_576} МБ", kind = "info", chevron = null) {
                androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(T.gapXs), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Pill(L.sharePackage, icon = "send") { ui.push(f.name) { SharePackageSheet(f, c.platform) } }
                    IconBtn("trash", "Удалить ${f.name}", P.current.red) { f.delete(); f.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete(); tick++ }
                }
            }
        }
    }
}
// i18n:on

/** Постоянный порт раздачи: адрес `ip:47830/d` можно набрать вручную на ТВ без камеры; занят — любой свободный. */
private const val SHARE_PORT = 47830

// i18n:off
private fun targetTitle(t: UpdateTarget) = when (t) {
    UpdateTarget.PHONE -> "телефон"; UpdateTarget.TV -> "ТВ"; UpdateTarget.WINDOWS -> "Windows"; UpdateTarget.MAC -> "Mac"; UpdateTarget.LINUX -> "Linux"
}
// i18n:on

// i18n:off
/**
 * Отдать установщик другому телефону или компьютеру по Wi-Fi: на этом устройстве поднимается раздача файла, а QR открывает её
 * на втором устройстве (скачать и поставить). Файл отдаётся с настоящим именем и версией, рядом — SHA-256 для сверки; короткий адрес
 * `ip:порт/d` набирается руками. Пока окно открыто, устройство не засыпает (иначе Wi-Fi телефона засыпает и раздача умирает).
 * Закрыли окно посреди чужой загрузки — раздача дожидается её конца, а не обрывает.
 */
@Composable
private fun SharePackageSheet(file: File, platform: Platform) {
    val server = remember { app.deixis.core.DlnaFileServer() }
    val bg = remember { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default) }
    var url by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf("") }
    var sha by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(platform) {
        platform.keepAwake(true)
        onDispose { platform.keepAwake(false) }
    }
    androidx.compose.runtime.LaunchedEffect(file) {
        runCatching {
            val address = app.deixis.core.Discovery.localAddress()?.hostAddress ?: error("нет адреса в сети")
            val hash = withContext(Dispatchers.IO) { app.deixis.core.sha256File(file) }
            server.start(SHARE_PORT)
            url = server.shareDownload(file, address, hash, file.parentFile?.name.orEmpty())
            page = server.pageUrl(address).removePrefix("http://")
            sha = hash
        }.onFailure { failed = true }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { runCatching { server.stopWhenIdle(bg) } } }
    val u = url
    when {
        u != null -> {
            Note("Наведите камеру второго устройства на QR (оба в одной сети Wi-Fi) — файл скачается. Пока окно открыто, устройство не засыпает (процессор и Wi-Fi держатся).")
            androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().padding(vertical = T.gap), contentAlignment = androidx.compose.ui.Alignment.Center) { Qr(u) }
            Txt("Без камеры: в браузере набрать $page", T.fLabel, P.current.l2)
            Txt("${file.name}\nSHA-256: $sha", T.fLabel, P.current.l2, modifier = Modifier.padding(top = T.gapS))
        }
        failed -> Note("Не получилось начать раздачу: нет подключения к сети Wi-Fi.")
        else -> Note("Запуск раздачи…")
    }
}
// i18n:on
