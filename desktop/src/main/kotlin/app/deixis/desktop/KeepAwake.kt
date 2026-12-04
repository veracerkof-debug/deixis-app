package app.deixis.desktop

/**
 * Не даёт компьютеру погасить экран и уснуть, пока светит светильник (только Deixis Dev): отдельный маленький процесс держит
 * запрет сна системы — PowerShell на Windows, systemd-inhibit на Linux, caffeinate на macOS. Не получилось запустить —
 * тихо ничего (светильник работает, а сон решает система). Держателей может быть несколько (окна на разных мониторах):
 * запрет снимается, когда ушёл последний.
 */
object KeepAwake {
    private val owners = HashSet<Any>()
    private var proc: Process? = null
    private var hooked = false

    @Synchronized
    fun hold(owner: Any, on: Boolean) {
        if (on) owners.add(owner) else owners.remove(owner)
        if (owners.isNotEmpty()) start() else stop()
    }

    @Synchronized
    private fun start() {
        if (proc?.isAlive == true) return
        val cmd = command() ?: return
        proc = runCatching {
            ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        }.getOrNull()
        if (proc != null && !hooked) {
            hooked = true
            Runtime.getRuntime().addShutdownHook(Thread { runCatching { proc?.destroy() } })
        }
    }

    @Synchronized
    private fun stop() {
        runCatching { proc?.destroy() }
        proc = null
    }

    /** Команда, которая живёт, пока держит запрет; null — на этой системе её нет. */
    internal fun command(os: String = System.getProperty("os.name").lowercase()): List<String>? = when {
        "win" in os -> listOf(
            "powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command",
            "\$d='[DllImport(\"kernel32.dll\")] public static extern uint SetThreadExecutionState(uint f);'; " +
                "\$t=Add-Type -MemberDefinition \$d -Name W -Namespace K -PassThru; " +
                // ES_CONTINUOUS | ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED: запрет действует, пока жив этот поток.
                "\$null=\$t::SetThreadExecutionState(0x80000003); Start-Sleep -Seconds 2147483",
        )
        "mac" in os || "darwin" in os -> listOf("caffeinate", "-d", "-i")
        "linux" in os || "nix" in os -> listOf("systemd-inhibit", "--what=idle:sleep", "--who=Deixis", "--why=Light", "sleep", "infinity")
        else -> null
    }
}
