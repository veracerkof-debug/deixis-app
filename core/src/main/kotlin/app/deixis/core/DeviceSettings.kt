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
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<DeviceSettings> get() = _settings

    private fun load(): DeviceSettings = runCatching {
        file.takeIf { it.isFile }?.let { DeixisJson.decodeFromString(DeviceSettings.serializer(), it.readText()) }?.takeIf { it.valid() }
    }.getOrNull() ?: DeviceSettings()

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
        val ok = runCatching {
            if (cleaned == DeviceSettings()) file.delete()
            else {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".part")
                tmp.writeText(DeixisJson.encodeToString(DeviceSettings.serializer(), cleaned))
                if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
            }
        }.isSuccess
        if (ok) _settings.value = cleaned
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
