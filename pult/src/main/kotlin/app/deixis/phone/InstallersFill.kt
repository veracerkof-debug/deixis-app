package app.deixis.phone

import app.deixis.core.GitHubReleases
import app.deixis.core.UpdateChannel
import app.deixis.core.UpdateTarget
import app.deixis.core.editionOfTag
import app.deixis.core.fetchVerified
import app.deixis.core.latestFor
import app.deixis.core.pickAsset
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// i18n:off
/**
 * Заполнение склада установщиков: свежие сборки всех версий (телефон, ТВ, Windows, Mac, Linux; обычная и Dev) с GitHub в
 * `update-packages/<версия>/`. Целый файл пропускается, поэтому повторный вызов докачивает только недостающее. Возвращает итог строкой.
 * Нужна сеть; вызывается кнопкой в складе и, в Dev, само в фоне ([Controller.autoFillInstallers]).
 */
suspend fun fillInstallers(dir: File, status: (String) -> Unit = {}): String = runCatching {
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
                            status("Скачивается ${asset.name}…")
                            try {
                                // В «.part», размер и SHA-256 сверяются до переименования; целый файл на складе пропускается.
                                if (fetchVerified(source, release, asset, dest) { n -> status("${asset.name}: ${n / 1_048_576} МБ") }) got++ else have++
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

fun targetTitle(t: UpdateTarget) = when (t) {
    UpdateTarget.PHONE -> "телефон"; UpdateTarget.TV -> "ТВ"; UpdateTarget.WINDOWS -> "Windows"; UpdateTarget.MAC -> "Mac"; UpdateTarget.LINUX -> "Linux"
}
// i18n:on
