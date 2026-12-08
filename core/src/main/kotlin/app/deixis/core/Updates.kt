package app.deixis.core

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/*
 * Обновления через выпуски GitHub: телефон, ТВ, Windows, Mac. Сеть — только по действию оператора:
 * «Проверить» или включённое им «Автоматически». Файл выпуска проверяется по SHA-256 из выпуска
 * до установки; оборванная загрузка ничего не трогает — работает прежняя версия.
 */

/** Канал выпусков. Версия одна для всех — приложения берут только стабильные; поле осталось ради старых настроек и пультов. */
@Serializable
/** Версия сборок разработчика и проверок: сами не обновляются. */
const val DEV_BUILD_VERSION = "0.1.0"

enum class UpdateChannel { STABLE, TEST }

/**
 * По кнопке (умолчание) — сеть только когда оператор нажал «Проверить»; автоматически — проверка при запуске и раз в сутки,
 * включается самим оператором (DECISIONS 2026-10-24, правило «сеть только по действию оператора»).
 */
@Serializable
enum class UpdateMode { MANUAL, AUTO }

@Serializable
data class UpdateSettings(val mode: UpdateMode = UpdateMode.MANUAL, val channel: UpdateChannel = UpdateChannel.STABLE)

/** Что обновляется: от этого зависит, какой файл выпуска нужен. */
enum class UpdateTarget { PHONE, TV, WINDOWS, MAC, LINUX }

data class ReleaseAsset(val name: String, val url: String, val size: Long, val sha256: String?)

data class Release(val version: String, val tag: String, val test: Boolean, val notes: String, val assets: List<ReleaseAsset>)

/** Версия «1.2.3» как числа; «v» в начале и хвост после «-» не учитываются. null — не версия. */
fun parseVersion(s: String): List<Int>? {
    val core = s.trim().removePrefix("v").substringBefore('-').substringBefore('+')
    val parts = core.split('.').map { it.toIntOrNull() ?: return null }
    return parts.takeIf { it.isNotEmpty() }
}

fun compareVersions(a: String, b: String): Int {
    val x = parseVersion(a) ?: emptyList()
    val y = parseVersion(b) ?: emptyList()
    for (i in 0 until maxOf(x.size, y.size)) {
        val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
        if (c != 0) return c
    }
    return 0
}

@Serializable
private data class GhAsset(
    val name: String,
    val size: Long = 0,
    @SerialName("browser_download_url") val url: String,
    /** «sha256:…» — GitHub считает сам для каждого файла выпуска. */
    val digest: String? = null,
)

@Serializable
private data class GhRelease(
    @SerialName("tag_name") val tag: String,
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val body: String? = null,
    val assets: List<GhAsset> = emptyList(),
)

/** Ответ GitHub `GET /repos/…/releases`. Черновики и метки не-версии пропускаются. */
fun parseReleases(json: String): List<Release> =
    DeixisJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(GhRelease.serializer()), json)
        .filter { !it.draft && parseVersion(it.tag) != null }
        .map { r ->
            Release(
                version = r.tag.removePrefix("v"),
                tag = r.tag,
                test = r.prerelease,
                notes = r.body.orEmpty(),
                assets = r.assets.map { a ->
                    ReleaseAsset(a.name, a.url, a.size, a.digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase())
                },
            )
        }

/** Версия программы по метке выпуска: «v1.2.3» — обычная (""), «v1.2.3-teacher» / «-student» — Teacher и Student, «v1.2.3-dev» — Dev. */
fun editionSuffix(editionId: String): String = when (editionId) { "education" -> "edu"; "teacher" -> "teacher"; "student" -> "student"; "dev" -> "dev"; else -> "" }

fun editionOfTag(tag: String): String = tag.substringAfter('-', "").takeIf { it == "edu" || it == "teacher" || it == "student" || it == "dev" } ?: ""

/** Стабильный канал видит только стабильные выпуски; пробный — все, самый новый. */
fun latestFor(releases: List<Release>, channel: UpdateChannel): Release? =
    releases.filter { channel == UpdateChannel.TEST || !it.test }.maxWithOrNull { a, b -> compareVersions(a.version, b.version) }

/**
 * Файл выпуска для этого устройства. Android: сборка под первый подходящий процессор из [abis]
 * (как его называет система), иначе общая `all`. Имена — из release.yml.
 */
fun pickAsset(release: Release, target: UpdateTarget, abis: List<String> = emptyList(), edition: String = ""): ReleaseAsset? {
    // У выпусков версий (Dev, Education…) метка «v0.10.53-dev», а в именах файлов — «0.10.53»: суффикс отбрасывается.
    val v = Regex.escape(release.version.substringBefore('-'))
    fun apk(prefix: String): ReleaseAsset? {
        val re = Regex("^${Regex.escape(prefix)}-$v-(.+)\\.apk$")
        val byAbi = release.assets.mapNotNull { a -> re.find(a.name)?.let { it.groupValues[1] to a } }.toMap()
        return abis.firstNotNullOfOrNull { byAbi[it] } ?: byAbi["all"]
    }
    return when (target) {
        UpdateTarget.PHONE -> apk(when (edition) { "edu" -> "Deixis-Education"; "teacher" -> "Deixis-Teacher"; "student" -> "Deixis-Student"; "dev" -> "Deixis-Dev"; else -> "Deixis" })
        UpdateTarget.TV -> apk("Deixis-TV")
        UpdateTarget.WINDOWS -> release.assets.firstOrNull { it.name.endsWith(".msi", true) }
        UpdateTarget.MAC -> release.assets.firstOrNull { it.name.endsWith(".dmg", true) }
        UpdateTarget.LINUX -> release.assets.firstOrNull { it.name.endsWith(".deb", true) }
    }
}

/** `SHA256SUMS.txt` выпуска: «хэш  имя» в строке, как у sha256sum. */
fun parseSha256Sums(text: String): Map<String, String> = text.lines().mapNotNull { line ->
    val m = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$").find(line.trim()) ?: return@mapNotNull null
    m.groupValues[2].trim() to m.groupValues[1].lowercase()
}.toMap()

/** Раздел журнала изменений: версия и её строки. */
data class ChangelogEntry(val version: String, val lines: List<String>)

/** `CHANGELOG.md`: разделы «## 0.9.2», под ними строки «- …». */
fun parseChangelog(text: String): List<ChangelogEntry> {
    val out = ArrayList<ChangelogEntry>()
    var version: String? = null
    var lines = ArrayList<String>()
    fun flush() { version?.let { out += ChangelogEntry(it, lines) }; lines = ArrayList() }
    for (raw in text.lines()) {
        val line = raw.trimEnd()
        val head = Regex("^##\\s+v?(\\d+(?:\\.\\d+)*)").find(line)
        if (head != null) { flush(); version = head.groupValues[1]; continue }
        if (version != null && line.isNotBlank() && !line.startsWith("#")) lines += line.trim().removePrefix("- ").removePrefix("* ")
    }
    flush()
    return out
}

/** «Что нового» между установленной раньше версией [from] (не включая) и текущей [to], новые сверху. */
fun whatsNew(changelog: String, from: String, to: String): List<ChangelogEntry> =
    parseChangelog(changelog)
        .filter { compareVersions(it.version, from) > 0 && compareVersions(it.version, to) <= 0 }
        .sortedWith { a, b -> compareVersions(b.version, a.version) }

/** Журнал изменений, вшитый в приложение: «Что нового» видно и после установки с флешки, без сети. */
fun bundledChangelog(): String =
    ReceiverCore::class.java.getResourceAsStream("/changelog.md")?.use { it.readBytes().decodeToString() }.orEmpty()

/** Состояние обновления для экрана настроек и для пульта (`/api/update`). */
@Serializable
data class UpdateState(
    val current: String,
    val settings: UpdateSettings = UpdateSettings(),
    /** idle, checking, uptodate, available, downloading, ready, installing, confirm (ждёт подтверждения оператора на самом экране), error. */
    val phase: String = "idle",
    val available: String? = null,
    val notes: List<String> = emptyList(),
    val progress: Float = 0f,
    val error: String? = null,
    /** Дата последней проверки (мс). */
    val checkedAt: Long = 0,
)

@Serializable
data class UpdateRequest(val action: String, val mode: UpdateMode? = null, val channel: UpdateChannel? = null)

/** Обновления приёмника, которыми управляет пульт: ТВ без своего экрана настроек, компьютер. */
interface UpdateHost {
    val state: StateFlow<UpdateState>
    fun check()
    fun install()
    fun setSettings(s: UpdateSettings)
    /** Установить готовый файл, присланный Deixis Dev по сети (без интернета). false — нельзя сейчас (идёт показ, нет поддержки). */
    fun installPackage(file: File, version: String): Boolean = false
}

internal fun Route.updateRoutes(core: ReceiverCore, authorized: ApplicationCall.() -> Boolean) {
    suspend fun ApplicationCall.reply(host: UpdateHost) =
        respondText(DeixisJson.encodeToString(UpdateState.serializer(), host.state.value), ContentType.Application.Json)
    get("/api/update") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val host = core.updates ?: return@get call.respondText("", status = HttpStatusCode.NotImplemented)
        call.reply(host)
    }
    post("/api/update") {
        if (!call.authorized()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val host = core.updates ?: return@post call.respondText("", status = HttpStatusCode.NotImplemented)
        val req = DeixisJson.decodeFromString(UpdateRequest.serializer(), call.receiveText())
        if (req.mode != null || req.channel != null) {
            val s = host.state.value.settings
            host.setSettings(s.copy(mode = req.mode ?: s.mode, channel = req.channel ?: s.channel))
        }
        when (req.action) {
            "check" -> host.check()
            "install" -> host.install()
        }
        call.reply(host)
    }
}

/** Расширение установочного файла для платформы приёмника (`ReceiverInfo.platform`); null — платформа не обновляется так. */
fun packageExtension(platform: String): String? = when {
    platform.startsWith("android") -> ".apk"
    platform.contains("win", ignoreCase = true) -> ".msi"
    platform.contains("mac", ignoreCase = true) || platform.contains("darwin", ignoreCase = true) -> ".dmg"
    platform.contains("linux", ignoreCase = true) -> ".deb"
    else -> null
}

/** Вид APK по имени файла выпуска: "" — Deixis, "edu", "teacher", "student", "dev", "tv"; null — имя не APK Deixis. Вторым — версия из имени. */
fun apkKindOfName(name: String): Pair<String, String>? {
    val m = Regex("^Deixis(?:-(Education|Teacher|Student|Dev|TV))?-(\\d+(?:\\.\\d+)*)(?:-.+)?\\.apk$", RegexOption.IGNORE_CASE).find(name) ?: return null
    val kind = when (m.groupValues[1].lowercase()) { "education" -> "edu"; "teacher" -> "teacher"; "student" -> "student"; "dev" -> "dev"; "tv" -> "tv"; else -> "" }
    return kind to m.groupValues[2]
}

/** Вид APK, который нужен экрану Android по сведениям [DevInfo]; null — экран не сообщил версию программы (старый), по ней не судим. */
fun screenApkKind(edition: String): String? = when (edition) {
    "" -> null
    "tv" -> "tv"
    else -> editionSuffix(edition)
}

/**
 * Можно ли ставить файл [fileName] версии [version] на экран ([platform], [edition] по `DevInfo`, [installedVersion] — установленная).
 * null — можно; иначе причина для оператора. Работает до передачи файла: 100 МБ не уходят зря. Для не-APK проверяется только версия.
 * «Откат» не делается понижением: нужна версия с НОВЫМ номером (Android не ставит APK с меньшим versionCode).
 */
fun checkUpdatePackage(fileName: String, version: String, platform: String, edition: String, installedVersion: String): String? {
    if (parseVersion(version) == null) return "Версия «$version» не распознана"
    if (installedVersion != DEV_BUILD_VERSION && parseVersion(installedVersion) != null && compareVersions(version, installedVersion) < 0)
        return "Версия $version старее установленной на экране ($installedVersion): Android не ставит старее. Для отката выпускается новая версия с новым номером"
    if (!platform.startsWith("android")) return null
    val (kind, fileVersion) = apkKindOfName(fileName) ?: return "Файл «$fileName» не похож на APK Deixis"
    if (compareVersions(fileVersion, version) != 0) return "Версия в имени файла ($fileVersion) не совпадает с заявленной ($version)"
    val want = screenApkKind(edition)
    if (want != null && want != kind) return "Файл для другой версии программы: на экране «${kindTitle(want)}», в файле «${kindTitle(kind)}»"
    if (kind == "tv" && !platform.contains("tv", ignoreCase = true)) return "Файл Deixis TV не подходит устройству, которое не телевизор"
    return null
}

private fun kindTitle(kind: String) = when (kind) { "" -> "Deixis"; "edu" -> "Deixis Education"; "teacher" -> "Deixis Teacher"; "student" -> "Deixis Student"; "dev" -> "Deixis Dev"; "tv" -> "Deixis TV"; else -> kind }

/** Что видит оператор после «Отправлено»: этап установки на экране. */
enum class InstallStage { INSTALLING, CONFIRM, DONE, ERROR, RESTARTING, UNKNOWN }

/** Итог опроса установки: этап и человеческий текст ([text] — причина при ERROR). */
data class InstallOutcome(val stage: InstallStage, val text: String)

/** Разбор одного ответа `/api/update` (null — экран не ответил) после того, как он принял файл версии [version]. [lost] — связь уже пропадала. */
fun installOutcomeOf(state: UpdateState?, version: String, lost: Boolean): InstallOutcome = when {
    state == null -> if (lost) InstallOutcome(InstallStage.RESTARTING, "Экран не отвечает: перезапускается после установки") else InstallOutcome(InstallStage.RESTARTING, "Экран не отвечает")
    parseVersion(state.current) != null && compareVersions(state.current, version) >= 0 && state.current != DEV_BUILD_VERSION -> InstallOutcome(InstallStage.DONE, "Установлено: на экране ${state.current}")
    state.phase == "confirm" -> InstallOutcome(InstallStage.CONFIRM, "Установщик ждёт подтверждения на самом экране: нажмите «Установить» там")
    state.error != null -> InstallOutcome(InstallStage.ERROR, state.error)
    state.phase == "error" -> InstallOutcome(InstallStage.ERROR, "Обновление не установилось")
    state.phase == "installing" -> InstallOutcome(InstallStage.INSTALLING, "Экран ставит обновление…")
    else -> InstallOutcome(InstallStage.UNKNOWN, "Экран не сообщил о ходе установки")
}

/**
 * После «202 Accepted» опрашивает экран, пока установка не закончится ([InstallStage.DONE], [InstallStage.ERROR]) или не выйдет время.
 * Экран закрывается при установке — пропажа связи после этапа «ставится» считается перезапуском, возврат с новой версией — успехом.
 * [onStage] вызывается при каждом опросе: оператор видит, ждёт ли экран подтверждения.
 */
suspend fun watchInstall(
    version: String,
    fetch: suspend () -> UpdateState?,
    onStage: (InstallOutcome) -> Unit = {},
    timeoutMs: Long = 180_000,
    intervalMs: Long = 2_000,
): InstallOutcome {
    val end = System.currentTimeMillis() + timeoutMs
    var lost = false
    var last = InstallOutcome(InstallStage.INSTALLING, "Экран ставит обновление…")
    while (System.currentTimeMillis() < end) {
        val s = runCatching { fetch() }.getOrNull()
        if (s == null) lost = true
        val o = installOutcomeOf(s, version, lost)
        if (o.stage == InstallStage.UNKNOWN) { onStage(last); delay(intervalMs); continue }
        last = o
        onStage(o)
        if (o.stage == InstallStage.DONE || o.stage == InstallStage.ERROR) return o
        delay(intervalMs)
    }
    return if (lost) InstallOutcome(InstallStage.RESTARTING, "Экран перезапускается; версию проверьте через минуту (кнопка «Устройство»)")
    else InstallOutcome(InstallStage.UNKNOWN, if (last.stage == InstallStage.CONFIRM) last.text else "Экран не подтвердил установку за ${timeoutMs / 1000} с: проверьте экран")
}

/**
 * Обновление без интернета (только Deixis Dev, ключ экосистемы): файл установщика сначала уходит на экран обычной передачей
 * (`PUT /files/<sha>`, с докачкой и проверкой SHA-256), затем `POST /api/update/package?sha=&name=&version=` просит его поставить.
 * Имя должно совпадать с платформой экрана; идёт показ — 409, программа не закрывается посреди показа.
 */
internal fun Route.updatePackageRoutes(core: ReceiverCore, dev: ApplicationCall.() -> Boolean) {
    post("/api/update/package") {
        if (!call.dev()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val host = core.updates ?: return@post call.respondText("", status = HttpStatusCode.NotImplemented)
        val q = call.request.queryParameters
        val name = q["name"].orEmpty()
        val version = q["version"].orEmpty().takeIf { parseVersion(it) != null } ?: return@post call.respondText("version", status = HttpStatusCode.BadRequest)
        val ext = packageExtension(core.info.platform)
        if (ext == null || !name.endsWith(ext, ignoreCase = true)) return@post call.respondText("platform", status = HttpStatusCode.BadRequest)
        // Сверка на самом экране: редакция APK и версия не старее установленной (отказ до установки, не после неё).
        checkUpdatePackage(name, version, core.info.platform, core.edition, core.info.appVersion)?.let { return@post call.respondText(it, status = HttpStatusCode.BadRequest) }
        val file = core.files.file(q["sha"].orEmpty()) ?: return@post call.respondText("file", status = HttpStatusCode.NotFound)
        if (!host.installPackage(file, version)) return@post call.respondText("busy", status = HttpStatusCode.Conflict)
        call.respondText("", status = HttpStatusCode.Accepted)
    }
}

/** Сеть для обновлений: список выпусков и загрузка файла. В проверках подменяется. */
interface ReleaseSource {
    suspend fun releases(): List<Release>
    /** Список выпусков для версии программы ([edition]: "", "dev", "edu"…); источник без особого пути отдаёт общий список. */
    suspend fun releases(edition: String): List<Release> = releases()
    suspend fun text(url: String): String
    suspend fun download(url: String, dest: File, onProgress: (Long) -> Unit)
}

/**
 * Выпуски проекта на GitHub. Без входа в учётную запись API даёт 60 запросов в час на адрес, а у мобильного
 * оператора один адрес на многих абонентов — лимит бывает исчерпан чужими запросами. Тогда описание берётся
 * из файла `release.json` последнего выпуска: это обычная загрузка файла, лимита API у неё нет.
 */
class GitHubReleases(private val repo: String = REPO) : ReleaseSource {
    // Условный запрос (If-None-Match): ответ 304 в лимит GitHub (60 в час) не засчитывается — как в Melete.
    private var etag: String? = null
    private var cached: List<Release>? = null

    private suspend fun apiReleases(): List<Release> = withContext(Dispatchers.IO) {
        val c = URL("https://api.github.com/repos/$repo/releases?per_page=30").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = TIMEOUT_MS; c.readTimeout = TIMEOUT_MS
            c.setRequestProperty("Accept", "application/vnd.github+json"); c.setRequestProperty("User-Agent", "Deixis")
            val known = etag
            val have = cached
            if (known != null && have != null) c.setRequestProperty("If-None-Match", known)
            when (val code = c.responseCode) {
                304 -> have ?: throw java.io.IOException("GitHub: нет сохранённого списка")
                in 200..299 -> parseReleases(c.inputStream.use { it.readBytes().decodeToString() }).also { etag = c.getHeaderField("ETag"); cached = it }
                403, 429 -> throw java.io.IOException("GitHub временно ограничил проверки, попробуйте позже")
                else -> throw java.io.IOException("GitHub ответил $code")
            }
        } finally { c.disconnect() }
    }

    override suspend fun releases(): List<Release> = releases("")

    override suspend fun releases(edition: String): List<Release> = releasesWithFallback(
        { apiReleases() },
        { fallbackReleases(repo, edition) { url -> text(url) } },
    )

    override suspend fun text(url: String): String = withContext(Dispatchers.IO) {
        open(url).let { c -> try { c.inputStream.use { it.readBytes().decodeToString() } } finally { c.disconnect() } }
    }

    /** Докачка: если [dest] уже частично скачан, просит у сервера остаток (Range); ответ без поддержки — качает заново. */
    override suspend fun download(url: String, dest: File, onProgress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val have = if (dest.isFile) dest.length() else 0L
        // Сервер не принял остаток (416 и т. п.) — файл качается заново.
        val c = try { open(url, from = have) } catch (e: java.io.IOException) { if (have > 0) { dest.delete(); open(url) } else throw e }
        try {
            val resumed = have > 0 && c.responseCode == 206
            (if (resumed) java.io.FileOutputStream(dest, true) else dest.outputStream()).use { out ->
                c.inputStream.use { inp ->
                    val buf = ByteArray(64 * 1024)
                    var total = if (resumed) have else 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        onProgress(total)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String, from: Long = 0): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS
        c.instanceFollowRedirects = true
        c.setRequestProperty("Accept", if (url.contains("api.github.com")) "application/vnd.github+json" else "*/*")
        c.setRequestProperty("User-Agent", "Deixis")
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        if (c.responseCode !in 200..299) {
            val code = c.responseCode
            c.disconnect()
            throw java.io.IOException(if (code == 403 || code == 429) "GitHub временно ограничил проверки, попробуйте позже" else "GitHub ответил $code")
        }
        return c
    }

    companion object {
        const val REPO = "veracerkof-debug/deixis-app"
        /** Описание выпуска в том же виде, что ответ API (release.yml кладёт его в каждый выпуск). */
        const val RELEASE_FILE = "release.json"
        private const val TIMEOUT_MS = 20_000
    }
}

/**
 * Список выпусков: сначала [primary] (API GitHub со всеми выпусками, и пробными), при ошибке — [fallback]
 * (последний стабильный выпуск). Не вышло и так — видна ошибка основного пути: она понятнее.
 */
/**
 * Запасной путь без API (лимит 60 запросов в час на адрес): `release.json` выпуска. «Последний» выпуск GitHub — всегда
 * обычная версия, а у Dev, Education, Teacher и Student метка со своим суффиксом, поэтому для них берётся версия обычного
 * выпуска и пробуется метка «v<версия>-<суффикс>», при отсутствии — на несколько выпусков назад. Не нашли — ошибка:
 * тихое «установлена последняя версия» вводило в заблуждение.
 */
/** Сколько номеров выше версии обычного выпуска пробуется при запасном поиске выпуска версии (Dev и др.). */
private const val FALLBACK_AHEAD = 30

suspend fun fallbackReleases(repo: String, edition: String, fetch: suspend (String) -> String): List<Release> {
    val latest = parseReleases(fetch("https://github.com/$repo/releases/latest/download/${GitHubReleases.RELEASE_FILE}"))
    if (edition.isEmpty()) return latest
    val v = parseVersion(latest.firstOrNull()?.version ?: throw java.io.IOException("GitHub: нет выпусков"))!!
    val (major, minor, patch) = Triple(v.getOrElse(0) { 0 }, v.getOrElse(1) { 0 }, v.getOrElse(2) { 0 })
    // Версии Dev выходят чаще обычных: «последний» выпуск GitHub может отставать на много номеров, поэтому ищем и вперёд (сверху вниз — первая находка самая новая).
    for (p in (patch + FALLBACK_AHEAD) downTo (patch - 12).coerceAtLeast(0)) {
        val ok = runCatching { parseReleases(fetch("https://github.com/$repo/releases/download/v$major.$minor.$p-$edition/${GitHubReleases.RELEASE_FILE}")) }.getOrNull()
        if (!ok.isNullOrEmpty()) return ok
    }
    throw java.io.IOException("GitHub временно ограничил проверки, попробуйте позже")
}

suspend fun releasesWithFallback(primary: suspend () -> List<Release>, fallback: suspend () -> List<Release>): List<Release> =
    try {
        primary()
    } catch (e: java.io.IOException) {
        try { fallback() } catch (_: Exception) { throw e }
    }

fun sha256File(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { inp ->
        val buf = ByteArray(64 * 1024)
        while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/** Файл [f] целый: размер и (если известна) контрольная сумма совпадают с файлом выпуска [asset]. [sums] — разобранный `SHA256SUMS.txt`. */
fun isIntact(f: File, asset: ReleaseAsset, sums: Map<String, String> = emptyMap()): Boolean {
    if (!f.isFile) return false
    if (asset.size > 0 && f.length() != asset.size) return false
    val expected = asset.sha256 ?: sums[asset.name]
    if (expected != null) return sha256File(f) == expected
    return asset.size > 0
}

/**
 * Скачивает файл выпуска в `<dest>.part`, проверяет размер и SHA-256 (из выпуска или из `SHA256SUMS.txt`) и только потом
 * переименовывает: на складе не бывает оборванных или повреждённых установщиков под настоящим именем. Нет ни суммы, ни размера — отказ.
 * Возвращает true, если файл скачан, false — уже лежал целый.
 */
suspend fun fetchVerified(source: ReleaseSource, release: Release, asset: ReleaseAsset, dest: File, onProgress: (Long) -> Unit = {}): Boolean {
    val sums = if (asset.sha256 != null) emptyMap() else release.assets.firstOrNull { it.name == Updater.SUMS }
        ?.let { runCatching { parseSha256Sums(source.text(it.url)) }.getOrNull() }.orEmpty()
    val expected = asset.sha256 ?: sums[asset.name]
    if (expected == null && asset.size <= 0) throw java.io.IOException("У файла ${asset.name} нет ни контрольной суммы, ни размера: проверить нечем")
    if (dest.isFile && isIntact(dest, asset, sums)) return false
    dest.parentFile?.mkdirs()
    val part = File(dest.path + ".part")
    part.delete()
    try {
        source.download(asset.url, part, onProgress)
        if (asset.size > 0 && part.length() != asset.size) throw java.io.IOException("${asset.name}: скачался не полностью (${part.length()} из ${asset.size} байт)")
        if (expected != null && sha256File(part) != expected) throw java.io.IOException("${asset.name}: контрольная сумма не совпала, файл повреждён")
        dest.delete()
        if (!part.renameTo(dest)) throw java.io.IOException("${asset.name}: не удалось сохранить файл")
    } catch (e: Throwable) {
        part.delete()
        throw e
    }
    return true
}

/**
 * Обновление одного приложения: проверка, загрузка с проверкой SHA-256, передача файла установщику
 * платформы. Когда ставить — решает платформа ([install] вызывает она или оператор), чтобы обновление
 * не началось посреди показа.
 */
class Updater(
    private val current: String,
    private val target: UpdateTarget,
    private val dir: File,
    private val scope: CoroutineScope,
    private val abis: List<String> = emptyList(),
    private val source: ReleaseSource = GitHubReleases(),
    /** Версия программы: "" (Deixis), "edu", "teacher", "student", "dev" — берутся только свои выпуски. */
    private val edition: String = "",
    /** Ставит проверенный файл. Ошибку бросает — она видна в настройках. */
    private val installer: suspend (File, Release) -> Unit,
) : UpdateHost {
    private val settingsFile = File(dir, "update-settings.json")
    private val seenFile = File(dir, "seen-version")
    private val _state = MutableStateFlow(UpdateState(current, loadSettings()))
    override val state: StateFlow<UpdateState> = _state
    private val lock = Mutex()
    private var release: Release? = null
    private var file: File? = null
    private var auto: Job? = null

    init {
        dir.mkdirs()
        // Файлы прошлых обновлений не копятся.
        dir.listFiles()?.filter { it.name.startsWith("update-") && !it.name.endsWith(".json") }?.forEach { it.delete() }
    }

    private fun loadSettings(): UpdateSettings =
        readDurably(settingsFile, "настройки обновлений") { DeixisJson.decodeFromString(UpdateSettings.serializer(), it) } ?: UpdateSettings()

    /** Автоматически: проверка сейчас и раз в сутки, пока приложение открыто. По кнопке — ничего. */
    fun start() {
        auto?.cancel()
        if (_state.value.settings.mode != UpdateMode.AUTO) return
        // Сборка разработчика и проверок (версия 0.1.0) сама не обновляется: установщик перекрыл бы проверяемую программу.
        if (current == DEV_BUILD_VERSION) return
        auto = scope.launch {
            while (isActive) {
                runCheck(download = true)
                delay(AUTO_PERIOD_MS)
            }
        }
    }

    override fun setSettings(s: UpdateSettings) {
        val old = _state.value.settings
        tryWriteDurably(settingsFile, DeixisJson.encodeToString(UpdateSettings.serializer(), s), "настройки обновлений")
        _state.value = _state.value.copy(settings = s)
        if (old.mode != s.mode) start()
    }

    override fun check() {
        scope.launch { runCheck(download = _state.value.settings.mode == UpdateMode.AUTO) }
    }

    override fun install() {
        scope.launch {
            lock.withLock {
                if (release == null) checkLocked()
                val r = release ?: return@withLock
                val f = file ?: downloadLocked(r) ?: return@withLock
                _state.value = _state.value.copy(phase = "installing", error = null)
                try {
                    installer(f, r)
                } catch (e: Throwable) {
                    _state.value = _state.value.copy(phase = "error", error = e.message ?: "Обновление не установилось")
                }
            }
        }
    }

    /** Файл, присланный Deixis Dev: копируется в папку обновлений (там его видит установщик системы) и ставится. */
    override fun installPackage(file: File, version: String): Boolean {
        val copy = File(dir, "update-push." + file.name.substringAfterLast('.', "bin"))
        // Фаза выставляется сразу: пульт, опрашивающий экран после «принято», не увидит «ничего не происходит».
        _state.value = _state.value.copy(phase = "installing", available = version, error = null)
        scope.launch {
            lock.withLock {
                _state.value = _state.value.copy(phase = "installing", available = version, error = null)
                try {
                    withContext(Dispatchers.IO) { file.copyTo(copy, overwrite = true) }
                    installer(copy, Release(version, "v$version", false, "", emptyList()))
                } catch (e: Throwable) {
                    _state.value = _state.value.copy(phase = "error", error = e.message ?: "Обновление не установилось")
                }
            }
        }
        return true
    }

    /** Системный установщик ждёт подтверждения оператора на самом экране (первое обновление ТВ, Android до 12): пульт видит это в `/api/update`. */
    fun installAwaitingConfirm() {
        if (_state.value.phase == "installing") _state.value = _state.value.copy(phase = "confirm", error = null)
    }

    /** Установщик вернул управление, а приложение продолжает работать (оператор отменил установку). */
    fun installCancelled(reason: String? = null) {
        _state.value = _state.value.copy(phase = if (file != null) "ready" else "available", error = reason)
    }

    private suspend fun runCheck(download: Boolean) = lock.withLock {
        checkLocked()
        val r = release
        if (download && r != null && file == null) downloadLocked(r)
    }

    private suspend fun checkLocked() {
        _state.value = _state.value.copy(phase = "checking", error = null)
        try {
            val all = source.releases(edition)
            // Версия одна для всех: пробные сборки не предлагаются (прежняя настройка «Пробные» не действует).
            val latest = latestFor(all.filter { editionOfTag(it.tag) == edition }, if (edition.isEmpty()) UpdateChannel.STABLE else UpdateChannel.TEST)
            val now = System.currentTimeMillis()
            if (latest == null || compareVersions(latest.version, current) <= 0 || pickAsset(latest, target, abis, edition) == null) {
                release = null
                file = null
                _state.value = _state.value.copy(phase = "uptodate", available = null, notes = emptyList(), checkedAt = now)
                return
            }
            if (release?.version != latest.version) file = null
            release = latest
            val notes = whatsNewOf(all, latest)
            _state.value = _state.value.copy(phase = if (file != null) "ready" else "available", available = latest.version, notes = notes, checkedAt = now)
        } catch (e: Throwable) {
            _state.value = _state.value.copy(phase = "error", error = netError(e))
        }
    }

    /** Строки «Что нового» из выпусков между текущей версией и новой. */
    private fun whatsNewOf(all: List<Release>, latest: Release): List<String> =
        all.filter { compareVersions(it.version, current) > 0 && compareVersions(it.version, latest.version) <= 0 }
            .sortedWith { a, b -> compareVersions(b.version, a.version) }
            .flatMap { r -> notesLines(r.notes) }

    private suspend fun downloadLocked(r: Release): File? {
        val asset = pickAsset(r, target, abis, edition) ?: return null
        val dest = File(dir, "update-${r.version}-${asset.name}")
        try {
            val expected = asset.sha256 ?: r.assets.firstOrNull { it.name == SUMS }?.let { parseSha256Sums(source.text(it.url))[asset.name] }
                ?: throw java.io.IOException("В выпуске нет контрольной суммы файла: установка отменена")
            _state.value = _state.value.copy(phase = "downloading", progress = 0f, error = null)
            val part = File(dest.path + ".part")
            // Обрыв связи не стирает скачанное: до пяти попыток с паузой, каждая докачивает с места обрыва.
            var attempt = 0
            while (true) {
                try {
                    source.download(asset.url, part) { n ->
                        if (asset.size > 0) _state.value = _state.value.copy(progress = (n.toFloat() / asset.size).coerceIn(0f, 1f))
                    }
                    break
                } catch (e: java.io.IOException) {
                    if (++attempt >= DOWNLOAD_ATTEMPTS || e.message?.contains("ограничил") == true) throw e
                    kotlinx.coroutines.delay(DOWNLOAD_RETRY_MS * attempt)
                }
            }
            if (asset.size > 0 && part.length() != asset.size) { part.delete(); throw java.io.IOException("Файл скачался не полностью") }
            if (sha256File(part) != expected) { part.delete(); throw java.io.IOException("Файл повреждён при загрузке (контрольная сумма не совпала)") }
            dest.delete()
            if (!part.renameTo(dest)) throw java.io.IOException("Не удалось сохранить файл обновления")
            file = dest
            _state.value = _state.value.copy(phase = "ready", progress = 1f)
            return dest
        } catch (e: Throwable) {
            _state.value = _state.value.copy(phase = "error", error = netError(e))
            return null
        }
    }

    private fun netError(e: Throwable): String = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> "Нет связи с GitHub"
        else -> e.message ?: "Не удалось проверить обновления"
    }

    /**
     * «Что нового» один раз после обновления: разделы журнала между прошлой запущенной версией и этой.
     * Первый запуск после установки с нуля — пусто. Отмечает версию просмотренной.
     */
    fun takeWhatsNew(changelog: String = bundledChangelog()): List<ChangelogEntry> {
        val seen = runCatching { seenFile.readText().trim() }.getOrNull()
        tryWriteDurably(seenFile, current, "последняя запущенная версия")
        if (seen.isNullOrBlank() || compareVersions(seen, current) >= 0) return emptyList()
        return whatsNew(changelog, seen, current)
    }

    companion object {
        const val SUMS = "SHA256SUMS.txt"
        private const val AUTO_PERIOD_MS = 24L * 60 * 60 * 1000
        private const val DOWNLOAD_ATTEMPTS = 5
        private const val DOWNLOAD_RETRY_MS = 3_000L
    }
}

/** Строки списка из описания выпуска (Markdown): «- …» без разметки. */
fun notesLines(body: String): List<String> =
    body.lines().map { it.trim() }.filter { it.startsWith("- ") || it.startsWith("* ") }
        .map { it.drop(2).replace("**", "").replace("`", "") }
