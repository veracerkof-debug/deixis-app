package app.deixis.core

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.application
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Питание устройства с дистанции — только Deixis Dev (`Edition.DEV`). [dangerous] действия (выключение, перезапуск)
 * исполняются лишь с подтверждением `confirm=1`. [WAKE] приёмник исполнить не может (он выключен): будит пульт
 * магическим пакетом ([WakeOnLan]).
 */
enum class PowerAction(val id: String, val dangerous: Boolean = false) {
    SCREEN_OFF("screen-off"), LOCK("lock"), SLEEP("sleep"), SHUTDOWN("shutdown", dangerous = true), RESTART("restart", dangerous = true), WAKE("wake");

    companion object {
        fun of(id: String?): PowerAction? = entries.firstOrNull { it.id == id }
    }
}

/** Что устройство умеет из [PowerAction] (GET /api/power). */
@Serializable
data class PowerState(val actions: List<String>)

/** Питание этого устройства. Реализует площадка; в `ReceiverCore.power` null — не поддерживается. */
interface PowerControl {
    /** Действия, которые устройство умеет без root; [PowerAction.WAKE] сюда не входит. */
    val supported: Set<PowerAction>

    /** Исполняет действие. false — не вышло (нет прав, нет команды). Вызывается уже после ответа пульту. */
    suspend fun perform(action: PowerAction): Boolean
}

/**
 * POST /api/power?action=screen-off|lock|sleep|shutdown|restart[&confirm=1]; GET /api/power — список поддерживаемых.
 * Только администратору. 404 — устройство питанием не управляется или не умеет такого; 409 — «опасное» без confirm=1.
 * Ответ 202 уходит до исполнения: иначе пульт не получит его, когда экран уснёт или компьютер выключится.
 */
internal fun Route.powerRoutes(core: ReceiverCore, authorized: ApplicationCall.() -> Boolean) {
    get("/api/power") {
        if (!call.authorized()) return@get call.respondText("", status = HttpStatusCode.Unauthorized)
        val p = core.power ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        call.respondText(DeixisJson.encodeToString(PowerState.serializer(), PowerState(p.supported.map { it.id })), ContentType.Application.Json)
    }
    post("/api/power") {
        if (!call.authorized()) return@post call.respondText("", status = HttpStatusCode.Unauthorized)
        val p = core.power ?: return@post call.respondText("", status = HttpStatusCode.NotFound)
        val a = PowerAction.of(call.request.queryParameters["action"])?.takeIf { it != PowerAction.WAKE }
            ?: return@post call.respondText("", status = HttpStatusCode.BadRequest)
        if (a !in p.supported) return@post call.respondText("", status = HttpStatusCode.NotFound)
        if (a.dangerous && call.request.queryParameters["confirm"] != "1") return@post call.respondText("", status = HttpStatusCode.Conflict)
        call.application.launch { delay(POWER_DELAY_MS); runCatching { p.perform(a) } }
        call.respondText("", status = HttpStatusCode.Accepted)
    }
}

private const val POWER_DELAY_MS = 400L

/** Wake-on-LAN: магический пакет (6 × FF и 16 × MAC) по UDP на широковещательный адрес. */
object WakeOnLan {
    /** MAC вида `aa:bb:cc:dd:ee:ff` или `aa-bb-…` в 6 байт; null — не MAC. */
    fun parseMac(mac: String): ByteArray? {
        val parts = mac.trim().split(':', '-')
        if (parts.size != 6) return null
        return ByteArray(6) { parts[it].takeIf { s -> s.length == 2 }?.toIntOrNull(16)?.toByte() ?: return null }
    }

    fun packet(mac: ByteArray): ByteArray = ByteArray(6) { 0xFF.toByte() } + (0 until 16).flatMap { mac.toList() }.toByteArray()

    /** Шлёт пакет на каждый из [targets] (общий 255.255.255.255 и широковещательный адрес подсети экрана), порты 9 и 7. */
    fun send(mac: String, targets: List<String> = listOf("255.255.255.255")): Boolean {
        val bytes = parseMac(mac)?.let(::packet) ?: return false
        var sent = false
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true
                for (t in targets) for (port in intArrayOf(9, 7)) runCatching {
                    s.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(t), port)); sent = true
                }
            }
        }
        return sent
    }

    /** Широковещательный адрес /24 для [host] (`192.168.1.20` → `192.168.1.255`); null — не IPv4. */
    fun subnetBroadcast(host: String): String? {
        val p = host.split('.')
        return if (p.size == 4 && p.all { it.toIntOrNull() in 0..255 }) "${p[0]}.${p[1]}.${p[2]}.255" else null
    }
}
