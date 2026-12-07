package app.deixis.core

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Настройки самого устройства-экрана, которые администратор-разработчик читает и правит с пульта (окно «Устройство (Dev)»).
 * Хранятся на экране в `device-settings.json` рядом с областью показа; пусто — «как по умолчанию».
 *
 * [name] — название, под которым устройство видно в «Устройство (Dev)»; сетевое имя (mDNS) платформа берёт при запуске из
 * [DeviceSettingsStore.settings]. [startMode] — что в зале сразу после запуска: `normal` (ничего не показано, как раньше), `black`, `logo`.
 * [defaultVolume] — громкость видео по умолчанию, 0–100; платформа применяет её к новому видео.
 */
@Serializable
data class DeviceSettings(
    val name: String = "",
    val startMode: String = START_NORMAL,
    val defaultVolume: Int = 100,
) {
    /** Годится ли набор: короткое название без служебных знаков, известный режим старта, громкость в пределах. */
    fun valid(): Boolean = name.length <= NAME_MAX && name.none { it.isISOControl() } && startMode in START_MODES && defaultVolume in 0..100

    companion object {
        const val START_NORMAL = "normal"
        const val START_BLACK = "black"
        const val START_LOGO = "logo"
        val START_MODES = setOf(START_NORMAL, START_BLACK, START_LOGO)
        const val NAME_MAX = 64
    }
}

/** Что отдаёт `/api/dev/settings`: настройки устройства и то, что уже настраивается другими окнами (только чтение). */
@Serializable
data class DeviceSettingsInfo(
    val settings: DeviceSettings,
    /** Область показа (`null` — весь экран): меняется в «Область показа» пульта. */
    val area: ProjectionArea? = null,
    /** Лимит памяти файлов, байты: меняется в «Память экрана». */
    val storageLimit: Long = 0,
    /** Сетевое имя устройства, как оно объявлено при запуске. */
    val announcedName: String = "",
)

/** Хранилище настроек устройства: файл, состояние для платформы, проверка при записи. Сбой чтения — настройки по умолчанию. */
class DeviceSettingsStore(private val file: File) {
    companion object {
        /** Файл настроек в каталоге данных экрана (рядом с `files/`: тот же путь, что берёт [ReceiverCore]). */
        fun fileIn(dataDir: File): File = File(dataDir, "device-settings.json")

        /**
         * Сетевое имя экрана до создания [ReceiverCore] (mDNS, приветствие, QR берут его из [ReceiverInfo.name]): название из настроек
         * устройства или [platformDefault], если оно пусто или файла нет. Читает файл один раз при запуске; смена названия вступает в силу после перезапуска.
         */
        fun announcedName(dataDir: File, platformDefault: String): String = DeviceSettingsStore(fileIn(dataDir)).effectiveName(platformDefault)
    }

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<DeviceSettings> get() = _settings

    private val _name = MutableStateFlow(_settings.value.name)
    private val _volume = MutableStateFlow(_settings.value.defaultVolume)

    /** Название устройства, заданное в «Устройство (Dev)»; пусто — «по умолчанию» (платформа берёт своё). Меняется сразу после записи. */
    val name: StateFlow<String> get() = _name

    /** Громкость видео по умолчанию, 0–100: применяется к каждому новому видео (не к уже идущему). */
    val defaultVolume: StateFlow<Int> get() = _volume

    /** Сетевое имя (mDNS и [ReceiverInfo.name]): заданное название или [platformDefault], если пусто. */
    fun effectiveName(platformDefault: String): String = _settings.value.name.ifBlank { platformDefault }

    private fun load(): DeviceSettings = readDurably(file, "настройки устройства") {
        DeixisJson.decodeFromString(DeviceSettings.serializer(), it).also { s -> if (!s.valid()) throw IllegalArgumentException("настройки неверны") }
    } ?: DeviceSettings()

    /** Режим зала на старте; `null` — обычный (ничего не меняется). */
    fun startMode(): Mode? = when (_settings.value.startMode) {
        DeviceSettings.START_BLACK -> Mode.BLACK
        DeviceSettings.START_LOGO -> Mode.LOGO
        else -> null
    }

    /** Записать: false — набор неверный (ничего не меняется) или файл не записался (в памяти прежнее, чтобы экран и файл не расходились). */
    fun set(next: DeviceSettings): Boolean {
        if (!next.valid()) return false
        val cleaned = next.copy(name = next.name.trim())
        val ok = if (cleaned == DeviceSettings()) runCatching { file.delete() }.isSuccess
        else tryWriteDurably(file, DeixisJson.encodeToString(DeviceSettings.serializer(), cleaned), "настройки устройства")
        if (ok) { _settings.value = cleaned; _name.value = cleaned.name; _volume.value = cleaned.defaultVolume }
        return ok
    }
}

/**
 * Настройки устройства для администратора-разработчика: GET /api/dev/settings — [DeviceSettingsInfo]; PUT /api/dev/settings (тело —
 * [DeviceSettings]) — записать и вернуть то же. Только токен Deixis Dev; неверный набор — 400.
 */
internal fun Route.deviceSettingsRoutes(core: ReceiverCore, dev: ApplicationCall.() -> Boolean) {
    suspend fun ApplicationCall.reply() {
        response.header("Cache-Control", "no-store")
        respondText(DeixisJson.encodeToString(DeviceSettingsInfo.serializer(), core.deviceSettingsInfo()), ContentType.Application.Json)
    }
    get("/api/dev/settings") {
        if (!call.dev()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        call.reply()
    }
    put("/api/dev/settings") {
        if (!call.dev()) return@put call.respondText("", status = HttpStatusCode.Unauthorized)
        val next = runCatching { DeixisJson.decodeFromString(DeviceSettings.serializer(), call.receiveText()) }.getOrNull()
            ?: return@put call.respondText("", status = HttpStatusCode.BadRequest)
        if (!core.deviceSettings.set(next)) return@put call.respondText("", status = HttpStatusCode.BadRequest)
        call.reply()
    }
}

fun ReceiverCore.deviceSettingsInfo(): DeviceSettingsInfo =
    DeviceSettingsInfo(deviceSettings.settings.value, state.value.area, files.limitBytes, info.name)
