package app.deixis.core

import java.net.Inet4Address
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Выбор сети устройства (адрес и маска), границы опроса подсети и периоды опроса. */
class DiscoveryNetTest {
    private fun ip(s: String) = InetAddress.getByName(s) as Inet4Address
    private fun c(name: String, addr: String, prefix: Int = 24, demoted: Boolean = false) = AddressCandidate(name, ip(addr), demoted, prefix)

    @Test
    fun routeThroughWifiIsKept() {
        val net = Discovery.chooseNet(ip("192.168.1.5"), listOf(c("rmnet0", "10.20.30.40", 30), c("wlan0", "192.168.1.5", 23)))
        assertEquals(LocalNet(ip("192.168.1.5"), 23), net)
    }

    @Test
    fun routeThroughMobileOrVpnIsIgnored() {
        // Мобильные данные дают маршрут через rmnet0, а Wi-Fi без интернета — запасной: берётся Wi-Fi.
        val mobile = Discovery.chooseNet(ip("10.20.30.40"), listOf(c("rmnet0", "10.20.30.40", 30), c("wlan0", "192.168.0.7")))
        assertEquals(LocalNet(ip("192.168.0.7"), 24), mobile)
        val vpn = Discovery.chooseNet(ip("10.8.0.2"), listOf(c("tun0", "10.8.0.2"), c("eth0", "192.168.0.10", 22)))
        assertEquals(LocalNet(ip("192.168.0.10"), 22), vpn)
    }

    @Test
    fun hotspotHostPicksAccessPointInterface() {
        // Телефон раздаёт Wi-Fi: маршрут уходит в мобильную сеть, а сеть зала — ap0.
        val net = Discovery.chooseNet(ip("10.20.30.40"), listOf(c("rmnet_data0", "10.20.30.40", 30), c("ap0", "192.168.43.1")))
        assertEquals(LocalNet(ip("192.168.43.1"), 24), net)
    }

    @Test
    fun unknownRouteInterfaceKeepsOldBehaviour() {
        assertEquals(LocalNet(ip("192.168.9.9"), 24), Discovery.chooseNet(ip("192.168.9.9"), emptyList()))
    }

    @Test
    fun onlyBadInterfacesStillBetterThanNothing() {
        assertEquals(LocalNet(ip("10.8.0.2"), 24), Discovery.chooseNet(null, listOf(c("tun0", "10.8.0.2"))))
        assertNull(Discovery.chooseNet(null, listOf(c("lo", "127.0.0.1"))))
        assertNull(Discovery.chooseNet(null, emptyList()))
    }

    @Test
    fun brokenPrefixBecomes24() {
        assertEquals(24, Discovery.chooseNet(null, listOf(c("wlan0", "192.168.1.5", 0)))!!.prefix)
        assertEquals(24, Discovery.chooseNet(null, listOf(c("wlan0", "192.168.1.5", 32)))!!.prefix)
    }

    @Test
    fun subnetHostsByMask() {
        val h24 = Discovery.subnetHosts(ip("192.168.1.20"), 24)
        assertEquals(253, h24.size)
        assertTrue("192.168.1.20" !in h24 && "192.168.1.1" in h24 && "192.168.1.254" in h24 && "192.168.1.0" !in h24 && "192.168.1.255" !in h24)
        // /26 вокруг .70 — это .64–.127: 62 хоста без самого устройства.
        val h26 = Discovery.subnetHosts(ip("192.168.1.70"), 26)
        assertEquals(61, h26.size)
        assertEquals("192.168.1.65", h26.first())
        assertEquals("192.168.1.126", h26.last())
    }

    @Test
    fun wideSubnetClampedTo22() {
        val h = Discovery.subnetHosts(ip("10.1.2.3"), 16)
        // /22 вокруг 10.1.2.3 — это 10.1.0.0–10.1.3.255.
        assertEquals(1021, h.size)
        assertEquals("10.1.0.1", h.first())
        assertEquals("10.1.3.254", h.last())
        assertEquals(h, Discovery.subnetHosts(ip("10.1.2.3"), 22))
    }

    @Test
    fun invalidMaskFallsBackTo24() {
        assertEquals(Discovery.subnetHosts(ip("172.16.5.9"), 24), Discovery.subnetHosts(ip("172.16.5.9"), 32))
        assertEquals(Discovery.subnetHosts(ip("172.16.5.9"), 24), Discovery.subnetHosts(ip("172.16.5.9"), 0))
    }

    @Test
    fun highAddressesDoNotOverflow() {
        val h = Discovery.subnetHosts(ip("200.100.50.60"), 24)
        assertEquals(253, h.size)
        assertEquals("200.100.50.1", h.first())
    }

    @Test
    fun scanPeriods() {
        // Пусто: сначала часто, потом реже; часть найдена — средне; все запомненные на связи — редко.
        assertEquals(4_000, Discovery.scanDelayMs(1_000, calm = false))
        assertEquals(15_000, Discovery.scanDelayMs(120_000, calm = false))
        assertEquals(10_000, Discovery.scanDelayMs(0, calm = false))
        assertEquals(45_000, Discovery.scanDelayMs(0, calm = true))
        assertEquals(45_000, Discovery.scanDelayMs(500_000, calm = true))
    }
}
