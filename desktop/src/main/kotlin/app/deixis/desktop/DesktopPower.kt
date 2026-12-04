package app.deixis.desktop

import app.deixis.core.PowerAction
import app.deixis.core.PowerControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

/**
 * Питание компьютера с дистанции — только Deixis Dev. Команды системы, без прав администратора и без root:
 * Windows (`rundll32`, `shutdown`), Linux (`loginctl`, `systemctl`, `xset`), macOS (`pmset`, `osascript`).
 * Что нельзя сделать на этой системе, в [supported] не входит (например, погасить монитор на Wayland).
 */
class DesktopPower(private val os: String = System.getProperty("os.name").lowercase(), private val run: (List<String>) -> Boolean = ::runCommand) : PowerControl {
    private val windows = os.contains("win")
    private val mac = os.contains("mac")

    private fun command(a: PowerAction): List<String>? = when {
        windows -> when (a) {
            PowerAction.SCREEN_OFF -> listOf(
                "powershell", "-NoProfile", "-Command",
                "(Add-Type '[DllImport(\"user32.dll\")]public static extern int SendMessage(int h,int m,int w,int l);' -Name n -PassThru)::SendMessage(-1,0x0112,0xF170,2)",
            )
            PowerAction.LOCK -> listOf("rundll32.exe", "user32.dll,LockWorkStation")
            PowerAction.SLEEP -> listOf("rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0")
            PowerAction.SHUTDOWN -> listOf("shutdown", "/s", "/t", "0")
            PowerAction.RESTART -> listOf("shutdown", "/r", "/t", "0")
            PowerAction.WAKE -> null
        }
        mac -> when (a) {
            PowerAction.SCREEN_OFF -> listOf("pmset", "displaysleepnow")
            PowerAction.LOCK -> listOf("/System/Library/CoreServices/Menu Extras/User.menu/Contents/Resources/CGSession", "-suspend")
            PowerAction.SLEEP -> listOf("pmset", "sleepnow")
            PowerAction.SHUTDOWN -> listOf("osascript", "-e", "tell application \"System Events\" to shut down")
            PowerAction.RESTART -> listOf("osascript", "-e", "tell application \"System Events\" to restart")
            PowerAction.WAKE -> null
        }
        else -> when (a) {
            // xset работает на X11; на Wayland монитор из программы не погасить, и пункта не будет.
            PowerAction.SCREEN_OFF -> if (System.getenv("DISPLAY") != null && System.getenv("WAYLAND_DISPLAY") == null) listOf("xset", "dpms", "force", "off") else null
            PowerAction.LOCK -> listOf("loginctl", "lock-session")
            PowerAction.SLEEP -> listOf("systemctl", "suspend")
            PowerAction.SHUTDOWN -> listOf("systemctl", "poweroff")
            PowerAction.RESTART -> listOf("systemctl", "reboot")
            PowerAction.WAKE -> null
        }
    }

    override val supported: Set<PowerAction> = PowerAction.entries.filter { command(it) != null }.toSet()

    override suspend fun perform(action: PowerAction): Boolean {
        val cmd = command(action) ?: return false
        return withContext(Dispatchers.IO) { run(cmd) }
    }

    companion object {
        /** Запускает команду и ждёт до 10 секунд; true — завершилась с кодом 0 (или ещё идёт: выключение само рвёт процессы). */
        fun runCommand(cmd: List<String>): Boolean = runCatching {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            if (p.waitFor(10, TimeUnit.SECONDS)) p.exitValue() == 0 else true
        }.getOrDefault(false)

        /** MAC первой работающей сетевой карты (не петля, не виртуальная) для Wake-on-LAN; пусто — не нашли. */
        fun primaryMac(): String = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual && it.inetAddresses.toList().any { a -> a is java.net.Inet4Address && !a.isLinkLocalAddress } }
                .firstNotNullOfOrNull { n -> n.hardwareAddress?.takeIf { it.size == 6 && it.any { b -> b != 0.toByte() } } }
                ?.joinToString(":") { "%02x".format(it) }
        }.getOrNull().orEmpty()
    }
}
