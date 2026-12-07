package app.deixis.core.airplay

import app.deixis.core.AacFactory
import app.deixis.core.ConnectRequest
import app.deixis.core.MirrorOutput
import app.deixis.core.ReceiverCore
import java.io.File
import java.net.InetAddress

/**
 * Кого пускать на показ. [ASK] — по умолчанию: каждый новый iPhone ждёт «Пустить?» у оператора, в зал до ответа ничего не идёт.
 * [OPEN] — без вопроса и без пароля (только своя сеть, где чужих нет). [PASSWORD] — iPhone спрашивает пароль, оператор не спрашивается.
 */
enum class AirPlayAccess(val id: String) {
    ASK("ask"), OPEN("open"), PASSWORD("password");

    companion object {
        fun of(id: String?): AirPlayAccess = entries.firstOrNull { it.id == id } ?: ASK
    }
}

/**
 * Включение приёма AirPlay на экране Deixis. По умолчанию выключен: экран зала не принимает
 * картинку от любого iPhone в сети, пока оператор сам этого не разрешил.
 * Выбор хранится в [dataDir]; ключ AirPlay — там же, чтобы iPhone узнавал этот экран.
 * [aac] — декодер AAC платформы (звук AAC-ELD и AAC-LC); без него звук играет только в ALAC.
 */
class AirPlayHost(
    private val core: ReceiverCore,
    private val dataDir: File,
    private val address: () -> InetAddress?,
    private val aac: AacFactory? = null,
) {
    private val flag = File(dataDir, "airplay-on")
    private val accessFile = File(dataDir, "airplay-access")
    private val passwordFile = File(dataDir, "airplay-password")
    private var server: AirPlayServer? = null
    private var output: MirrorOutput? = null

    val enabled: Boolean get() = flag.isFile

    /** Режим допуска; без выбора — [AirPlayAccess.ASK]. */
    val access: AirPlayAccess get() = AirPlayAccess.of(runCatching { accessFile.takeIf { it.isFile }?.readText()?.trim() }.getOrNull())

    /** Пароль для режима [AirPlayAccess.PASSWORD]: 4 цифры, создаются один раз и хранятся; в других режимах null. */
    val password: String? @Synchronized get() = if (access == AirPlayAccess.PASSWORD) loadPassword() else null

    private fun loadPassword(): String {
        runCatching { passwordFile.takeIf { it.isFile }?.readText()?.trim() }.getOrNull()?.takeIf(::validPassword)?.let { return it }
        return newPassword()
    }

    private fun newPassword(): String {
        val p = "%04d".format(java.security.SecureRandom().nextInt(10_000))
        app.deixis.core.tryWriteDurably(passwordFile, p, "пароль AirPlay")
        return p
    }

    /** Запуск приёмника: AirPlay начинает слушать, только если его включали. */
    @Synchronized
    fun start() {
        if (enabled && server == null) runCatching { open() }.onFailure { System.err.println("AirPlay: ${it.message}"); close() }
    }

    @Synchronized
    fun setEnabled(on: Boolean) {
        if (on) { dataDir.mkdirs(); flag.writeText("1") } else flag.delete()
        if (on) start() else close()
    }

    /** Меняет режим; работающий приём перезапускается (пароль и «Пустить?» объявляются в сети при старте). */
    @Synchronized
    fun setAccess(a: AirPlayAccess) {
        if (a == access) return
        dataDir.mkdirs()
        app.deixis.core.writeDurably(accessFile, a.id)
        if (a == AirPlayAccess.PASSWORD) newPassword()
        if (server != null) { close(); start() }
    }

    /**
     * Задаёт пароль режима «по паролю» (ровно 4 цифры). false — пароль не принят (не цифры, другой режим или файл не записался);
     * прежний остаётся. Работающий приём перезапускается: пароль объявляется в сети при старте.
     */
    @Synchronized
    fun setPassword(p: String): Boolean {
        if (access != AirPlayAccess.PASSWORD || !validPassword(p)) return false
        dataDir.mkdirs()
        if (!app.deixis.core.tryWriteDurably(passwordFile, p, "пароль AirPlay")) return false
        if (server != null) { close(); start() }
        return true
    }

    private fun open() {
        val out = MirrorOutput(core)
        output = out
        val mode = access
        val ask: ((AirPlayGuest) -> Boolean)? = if (mode != AirPlayAccess.ASK) null else { g ->
            // Спрашивать некого (нет подключённого пульта оператора и окна подтверждения на мониторе) — отказ: без оператора в зал не пускаем.
            val r = kotlinx.coroutines.runBlocking { core.peers.ask("AirPlay · ${g.name}", g.address, kind = ConnectRequest.AIRPLAY) }
            if (r == null) app.deixis.diag.Log.w("airplay", "спрашивать некого: подключите пульт или выберите режим «Без вопроса»")
            r == true
        }
        val s = AirPlayServer(core.info.name, AirPlayIdentity.load(File(dataDir, "airplay-key")), out,
            password = if (mode == AirPlayAccess.PASSWORD) loadPassword() else null,
            width = core.info.screenWidth.takeIf { it > 0 } ?: 1920, height = core.info.screenHeight.takeIf { it > 0 } ?: 1080,
            approve = ask, aac = aac)
        server = s
        s.start(address())
    }

    @Synchronized
    fun close() {
        runCatching { server?.close() }
        runCatching { output?.close() }
        server = null; output = null
    }
}

/** Пароль AirPlay: ровно 4 цифры. */
fun validPassword(p: String): Boolean = p.length == 4 && p.all { it in '0'..'9' }

/**
 * Состояние приёма AirPlay для пульта. [access] — "ask", "open" или "password"; в запросе null — не менять.
 * [password] приходит только в режиме «по паролю» и только авторизованному пульту; в запросе (режим «по паролю») задаёт новый пароль.
 */
@kotlinx.serialization.Serializable
data class AirPlayState(val enabled: Boolean, val access: String? = null, val password: String? = null)
