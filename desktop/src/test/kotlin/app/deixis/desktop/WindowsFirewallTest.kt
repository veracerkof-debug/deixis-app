package app.deixis.desktop

import app.deixis.desktop.WindowsFirewall.Status
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsFirewallTest {
    private fun status(text: String) = WindowsFirewall.statusOf(WindowsFirewall.parseRules(text))

    @Test
    fun noRulesMeansNoRule() = assertEquals(Status.NO_RULE, status(""))

    @Test
    fun allowForAllNetworksIsOk() {
        assertEquals(Status.OK, status("Deixis|True|Allow|Inbound|Any\n"))
        assertEquals(Status.OK, status("Deixis|True|Allow|Inbound|Domain, Private, Public\r\n"))
    }

    @Test
    fun privateOnlyIsPartial() = assertEquals(Status.PARTIAL, status("Deixis.exe|True|Allow|Inbound|Private\n"))

    @Test
    fun disabledRuleDoesNotCount() = assertEquals(Status.NO_RULE, status("Deixis|False|Allow|Inbound|Any\n"))

    @Test
    fun blockRuleBeatsAllow() {
        // «Отмена» в окне Windows оставляет запрещающие правила на программу — они сильнее разрешения.
        assertEquals(Status.BLOCKED, status("Deixis|True|Allow|Inbound|Any\nDeixis.exe|True|Block|Inbound|Public\n"))
    }

    @Test
    fun outboundAndGarbageAreIgnored() {
        assertEquals(Status.NO_RULE, status("Deixis|True|Allow|Outbound|Any\nпредупреждение без полей\n"))
        assertEquals(Status.OK, status("Deixis|True|Block|Outbound|Any\nDeixis|True|Allow|Inbound|Any"))
    }
}
