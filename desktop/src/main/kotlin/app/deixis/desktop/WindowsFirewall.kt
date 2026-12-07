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

    /**
     * Запуск команды с потолком по времени. Вывод читается отдельным потоком, а ждём процесс до чтения: прежде
     * `readBytes` шёл раньше `waitFor`, и зависшая команда держала поток вечно (таймаут не работал).
     */
    private fun run(vararg cmd: String, seconds: Long = 20): Pair<Int, String> = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val buf = java.io.ByteArrayOutputStream()
        val reader = Thread { runCatching { p.inputStream.copyTo(buf) } }.apply { isDaemon = true; start() }
        val done = p.waitFor(seconds, TimeUnit.SECONDS)
        if (!done) { p.descendants().forEach { runCatching { it.destroyForcibly() } }; p.destroyForcibly() }
        reader.join(2_000)
        val out = synchronized(buf) { buf.toString(Charsets.UTF_8) }
        if (done) p.exitValue() to out else -1 to out
    }.getOrDefault(-1 to "")

    private fun ps(script: String) = run("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)))

    /** Итог проверки доступа программы входящим соединениям. */
    enum class Status { OK, NO_RULE, PARTIAL, BLOCKED, UNKNOWN }

    /** Одно правило брандмауэра для программы: включено ли, разрешает или запрещает, входящее ли, для каких сетей. */
    data class Rule(val name: String, val enabled: Boolean, val allow: Boolean, val inbound: Boolean, val profiles: String)

    /** Строки `имя|включено|действие|направление|сети` (их печатает [statusScript]) → правила. Лишнее и мусор пропускаются. */
    fun parseRules(text: String): List<Rule> = text.lineSequence().mapNotNull { line ->
        val f = line.trim().split('|')
        if (f.size < 5) return@mapNotNull null
        Rule(f[0], f[1].equals("True", true), f[2].equals("Allow", true), f[3].equals("Inbound", true), f[4])
    }.toList()

    /** Все три профиля сети: «Any» или перечень Domain, Private, Public. */
    private fun allProfiles(p: String) = p.contains("Any", true) ||
        listOf("Domain", "Private", "Public").all { p.contains(it, true) }

    /**
     * По правилам программы: хоть одно включённое запрещающее входящее — BLOCKED (так выглядит «Отмена» в окне
     * «Разрешить доступ»; запрет сильнее разрешения); разрешающее для всех сетей — OK; только для части (обычно
     * только частные) — PARTIAL; иначе — NO_RULE.
     */
    fun statusOf(rules: List<Rule>): Status {
        val inbound = rules.filter { it.enabled && it.inbound }
        return when {
            inbound.any { !it.allow } -> Status.BLOCKED
            inbound.any { it.allow && allProfiles(it.profiles) } -> Status.OK
            inbound.any { it.allow } -> Status.PARTIAL
            else -> Status.NO_RULE
        }
    }

    private fun q(s: String) = "'" + s.replace("'", "''") + "'"

    private fun statusScript(exe: String) =
        "Get-NetFirewallApplicationFilter -ErrorAction SilentlyContinue | Where-Object { \$_.Program -ieq ${q(exe)} } | ForEach-Object { " +
            "\$r = \$_ | Get-NetFirewallRule -ErrorAction SilentlyContinue; if (\$r) { \$r | ForEach-Object { \$_.DisplayName + '|' + \$_.Enabled + '|' + \$_.Action + '|' + \$_.Direction + '|' + \$_.Profile } } }"

    /** Состояние доступа именно этой программы (путь, включённость, запрещающие правила). UNKNOWN — проверить не вышло. */
    fun status(): Status {
        if (!isWindows) return Status.UNKNOWN
        val exe = program() ?: return Status.UNKNOWN
        val (code, out) = ps(statusScript(exe))
        if (code != 0) return Status.UNKNOWN
        return statusOf(parseRules(out))
    }

    /** Программе открыт вход для всех сетей. */
    fun allowed(): Boolean = status() == Status.OK

    /** Категория сети (Public, Private, DomainAuthenticated) — для журнала; null, если узнать не вышло. */
    fun networkProfiles(): String? = if (!isWindows) null else ps("(Get-NetConnectionProfile | ForEach-Object { \$_.Name + ':' + \$_.NetworkCategory }) -join ', '")
        .takeIf { it.first == 0 }?.second?.trim()?.takeIf { it.isNotEmpty() }

    /** Записать в журнал, как обстоят дела с доступом: без этого «телефон не подключается» не разобрать. */
    fun logState() {
        if (!isWindows) return
        app.deixis.diag.Log.i("firewall", "доступ программы: ${status()}; сети: ${networkProfiles() ?: "не узнать"}; программа: ${program()}")
    }

    /**
     * Добавить правило для всех профилей (окно прав администратора). Прежнее правило «Deixis» и запрещающие правила
     * на эту же программу (их оставляет «Отмена» в окне Windows) убираются: иначе запрет перевесит разрешение.
     * Истина — доступ открыт.
     */
    fun allow(): Boolean {
        val exe = program() ?: return false
        val inner = "Get-NetFirewallRule -DisplayName ${q(RULE)} -ErrorAction SilentlyContinue | Remove-NetFirewallRule; " +
            "Get-NetFirewallApplicationFilter -ErrorAction SilentlyContinue | Where-Object { \$_.Program -ieq ${q(exe)} } | ForEach-Object { " +
            "\$_ | Get-NetFirewallRule -ErrorAction SilentlyContinue | Where-Object { \$_.Direction -eq 'Inbound' -and \$_.Action -eq 'Block' } | Remove-NetFirewallRule }; " +
            "New-NetFirewallRule -DisplayName ${q(RULE)} -Direction Inbound -Action Allow -Program ${q(exe)} -Profile Any | Out-Null"
        val enc = java.util.Base64.getEncoder().encodeToString(inner.toByteArray(Charsets.UTF_16LE))
        val outer = "try { \$p = Start-Process -FilePath powershell -ArgumentList '-NoProfile','-EncodedCommand','$enc' -Verb RunAs -Wait -PassThru -WindowStyle Hidden -ErrorAction Stop; exit \$p.ExitCode } catch { exit 1223 }"
        val (code, _) = ps(outer)
        app.deixis.diag.Log.i("firewall", "добавление правила: код $code")
        return code == 0 && allowed()
    }
}
