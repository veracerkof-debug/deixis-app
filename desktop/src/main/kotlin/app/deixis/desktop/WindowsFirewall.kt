package app.deixis.desktop

import java.util.concurrent.TimeUnit

/**
 * Брандмауэр Windows. Окно «Разрешить доступ» при первом запуске часто закрывают, не заметив, что оно по умолчанию
 * открывает доступ только в частных сетях; домашний Wi-Fi нередко помечен «общедоступным», и тогда телефон и iPhone
 * не могут подключиться к компьютеру ни по поиску, ни по адресу (KNOWLEDGE, 2026-12-02). Здесь — проверка и правило
 * на программу для всех профилей (один запрос прав администратора, по кнопке оператора).
 */
object WindowsFirewall {
    const val RULE = "Deixis"

    val isWindows: Boolean get() = System.getProperty("os.name").orEmpty().lowercase().contains("win")

    /** Путь к программе, которой нужен доступ: запущенный Deixis.exe (или java при запуске из сборки). */
    private fun program(): String? = ProcessHandle.current().info().command().orElse(null)

    private fun run(vararg cmd: String, seconds: Long = 20): Pair<Int, String> = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroyForcibly(); -1 to out } else p.exitValue() to out
    }.getOrDefault(-1 to "")

    private fun ps(script: String) = run("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)))

    /** Есть ли правило Deixis для входящих. */
    fun allowed(): Boolean = isWindows && run("netsh", "advfirewall", "firewall", "show", "rule", "name=$RULE").let { it.first == 0 && it.second.contains(RULE) }

    /** Категория сети (Public, Private, DomainAuthenticated) — для журнала; null, если узнать не вышло. */
    fun networkProfiles(): String? = if (!isWindows) null else ps("(Get-NetConnectionProfile | ForEach-Object { \$_.Name + ':' + \$_.NetworkCategory }) -join ', '")
        .takeIf { it.first == 0 }?.second?.trim()?.takeIf { it.isNotEmpty() }

    /** Записать в журнал, как обстоят дела с доступом: без этого «телефон не подключается» не разобрать. */
    fun logState() {
        if (!isWindows) return
        app.deixis.diag.Log.i("firewall", "правило «$RULE»: ${if (allowed()) "есть" else "нет"}; сети: ${networkProfiles() ?: "не узнать"}; программа: ${program()}")
    }

    /** Добавить правило для всех профилей (окно прав администратора). Истина — правило появилось. */
    fun allow(): Boolean {
        val exe = program() ?: return false
        fun q(s: String) = "'" + s.replace("'", "''") + "'"
        val inner = "Get-NetFirewallRule -DisplayName ${q(RULE)} -ErrorAction SilentlyContinue | Remove-NetFirewallRule; " +
            "New-NetFirewallRule -DisplayName ${q(RULE)} -Direction Inbound -Action Allow -Program ${q(exe)} -Profile Any | Out-Null"
        val enc = java.util.Base64.getEncoder().encodeToString(inner.toByteArray(Charsets.UTF_16LE))
        val outer = "try { \$p = Start-Process -FilePath powershell -ArgumentList '-NoProfile','-EncodedCommand','$enc' -Verb RunAs -Wait -PassThru -WindowStyle Hidden -ErrorAction Stop; exit \$p.ExitCode } catch { exit 1223 }"
        val (code, _) = ps(outer).let { it.first to it.second }
        app.deixis.diag.Log.i("firewall", "добавление правила: код $code")
        return code == 0 && allowed()
    }
}
