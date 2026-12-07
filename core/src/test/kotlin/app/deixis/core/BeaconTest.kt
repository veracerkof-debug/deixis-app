package app.deixis.core

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** UDP-отклик экрана, ответ с адресом отправителя, широковещательный адрес, подсказки, адреса для QR и счёт пропусков в списке. */
class BeaconTest {
    private fun ip(s: String) = InetAddress.getByName(s) as Inet4Address
    private fun c(name: String, addr: String, prefix: Int = 24) = AddressCandidate(name, ip(addr), false, prefix)
    private fun fr(id: String, host: String = "10.0.0.1", port: Int = 47820) = FoundReceiver(id, "Экран $id", host, port, "test")

    @Test
    fun beaconAnswersWithIdPortAndFingerprint() = runBlocking {
        val server = Beacon.serve(0) { BeaconReply("tv-1", "ТВ в холле", "android-tv", 47831, 47821, "fp".repeat(21) + "x") }
        try {
            val found = Beacon.probe(listOf(InetAddress.getByName("127.0.0.1")), port = server.port, waitMs = 600)
            assertEquals(1, found.size)
            assertEquals("tv-1", found[0].id)
            assertEquals("ТВ в холле", found[0].name)
            assertEquals(47831, found[0].port, "порт берётся из ответа, а не из пакета")
            assertEquals("127.0.0.1", found[0].host, "адрес — отправителя ответа")
        } finally { server.close() }
    }

    @Test
    fun beaconIgnoresForeignPacketsAndSilentReply() = runBlocking {
        val server = Beacon.serve(0) { null }
        try {
            assertTrue(Beacon.probe(listOf(InetAddress.getByName("127.0.0.1")), port = server.port, waitMs = 300).isEmpty())
            val s = java.net.DatagramSocket().apply { soTimeout = 300 }
            s.use {
                val junk = "hello".toByteArray()
                it.send(java.net.DatagramPacket(junk, junk.size, InetAddress.getByName("127.0.0.1"), server.port))
                assertFalse(runCatching { it.receive(java.net.DatagramPacket(ByteArray(10), 10)); true }.getOrDefault(false))
            }
        } finally { server.close() }
    }

    @Test
    fun beaconNothingListeningGivesEmpty() = runBlocking {
        assertTrue(Beacon.probe(listOf(InetAddress.getByName("127.0.0.1")), port = 9, waitMs = 200).isEmpty())
        assertNull(Beacon.parse("не json".toByteArray(), 7))
    }

    @Test
    fun broadcastAddressFollowsPrefix() {
        assertEquals("192.168.1.255", Beacon.broadcastOf(LocalNet(ip("192.168.1.20"), 24)).hostAddress)
        assertEquals("192.168.1.127", Beacon.broadcastOf(LocalNet(ip("192.168.1.20"), 25)).hostAddress)
        assertEquals("10.0.3.255", Beacon.broadcastOf(LocalNet(ip("10.0.1.5"), 22)).hostAddress)
        assertEquals("172.16.5.255", Beacon.broadcastOf(LocalNet(ip("172.16.5.9"), 0)).hostAddress, "неверная маска — /24")
    }

    @Test
    fun missesRemoveReceiverOnlyAfterLimit() {
        val book = Discovery.ScanBook()
        assertTrue(book.add(listOf(fr("a"), fr("b")), viaBeacon = true))
        assertFalse(book.add(listOf(fr("a"), fr("b")), viaBeacon = true), "то же самое — не изменение")
        book.endCycle(swept = false, probedKnown = emptySet())
        // Дальше отвечает только «a»: «b» держится два пропуска и уходит на третьем.
        repeat(Discovery.MISS_LIMIT - 1) {
            book.add(listOf(fr("a")), viaBeacon = true)
            assertFalse(book.endCycle(false, emptySet()))
            assertEquals(listOf("a", "b"), book.values().map { it.id })
        }
        book.add(listOf(fr("a")), viaBeacon = true)
        assertTrue(book.endCycle(false, emptySet()))
        assertEquals(listOf("a"), book.values().map { it.id })
    }

    @Test
    fun missesResetWhenReceiverAnswersAgain() {
        val book = Discovery.ScanBook()
        book.add(listOf(fr("a")), viaBeacon = true); book.endCycle(false, emptySet())
        repeat(Discovery.MISS_LIMIT - 1) { book.endCycle(false, emptySet()) }
        book.add(listOf(fr("a")), viaBeacon = true); book.endCycle(false, emptySet())
        repeat(Discovery.MISS_LIMIT - 1) { book.endCycle(false, emptySet()) }
        assertEquals(listOf("a"), book.values().map { it.id }, "счёт идёт подряд")
    }

    @Test
    fun tcpOnlyReceiverIsJudgedOnlyWhenItsChannelRan() {
        val book = Discovery.ScanBook()
        book.add(listOf(fr("old")), viaBeacon = false); book.endCycle(true, emptySet())
        // Циклы без перебора подсети (отклик работает) старый экран не штрафуют.
        repeat(10) { assertFalse(book.endCycle(false, emptySet())) }
        assertEquals(1, book.values().size)
        // Перебор шёл, а он молчит: три раза подряд — уходит.
        repeat(Discovery.MISS_LIMIT) { book.endCycle(true, emptySet()) }
        assertTrue(book.values().isEmpty())
    }

    @Test
    fun knownAddressIsJudgedEveryCycle() {
        val book = Discovery.ScanBook()
        book.add(listOf(fr("k", "10.1.1.9", 47820)), viaBeacon = false); book.endCycle(true, emptySet())
        repeat(Discovery.MISS_LIMIT) { book.endCycle(false, setOf(HostPort("10.1.1.9", 47820))) }
        assertTrue(book.values().isEmpty())
    }

    @Test
    fun knownTargetsTryOwnAndFallbackPorts() {
        val t = Discovery.knownTargets(listOf(HostPort("10.0.0.7", 47833), HostPort("10.0.0.8", 47820)))
        assertTrue("10.0.0.7" to 47820 in t && "10.0.0.7" to 47833 in t && "10.0.0.7" to 47839 in t)
        assertEquals(11, t.count { it.first == "10.0.0.8" }, "47820 и 47830–47839")
        assertEquals(t.size, t.distinct().size)
    }

    @Test
    fun scanFindsKnownReceiverOnFallbackPortOutsideSubnet() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("scan2").toFile()
        val core = ReceiverCore(ReceiverInfo("fb-id", "Запасной", "android-tv", "1"), FileStore(java.io.File(dir, "files")), Pairing(MemoryTokenStore()))
        val server = ReceiverServer(core, port = 0)
        val port = server.start()
        try {
            // Порт нестандартный и не из запасных, но он записан у экрана — пробуется первым.
            val r = Discovery.probeTargets(Discovery.knownTargets(listOf(HostPort("127.0.0.1", port))))
            assertEquals("fb-id", r.found.single().id)
            assertTrue(r.alive >= 1)
        } finally { server.stop(); dir.deleteRecursively() }
    }

    @Test
    fun otherNetsTakeOwnHotspotButNotVpnMobileOrSameSubnet() {
        val primary = LocalNet(ip("192.168.1.20"), 24)
        val others = Discovery.otherNets(primary, listOf(
            c("wlan0", "192.168.1.20"), c("ap0", "192.168.43.1"), c("eth0", "192.168.1.21"),
            c("tun0", "10.8.0.2"), c("rmnet0", "100.70.1.2", 30), c("lo", "127.0.0.1"),
        ))
        assertEquals(listOf(ip("192.168.43.1")), others.map { it.address })
    }

    @Test
    fun otherNetsAreLimitedAndDistinctBySubnet() {
        val others = Discovery.otherNets(LocalNet(ip("10.0.0.2"), 24), listOf(
            c("eth1", "10.0.1.2"), c("eth2", "10.0.1.3"), c("eth3", "10.0.2.2"), c("eth4", "10.0.3.2"),
        ))
        assertEquals(2, others.size)
        assertEquals(2, others.map { it.address.hostAddress.substringBeforeLast('.') }.distinct().size)
    }

    @Test
    fun allHostsPutPrimaryFirstAndSkipVirtual() {
        val hosts = Discovery.allHosts(ip("192.168.1.20"), listOf(c("wlan0", "192.168.1.20"), c("ap0", "192.168.43.1"), c("tun0", "10.8.0.2"), c("docker0", "172.17.0.1")))
        assertEquals(listOf("192.168.1.20", "192.168.43.1"), hosts)
        assertEquals(listOf("1.2.3.4"), Discovery.allHosts(ip("1.2.3.4"), emptyList()))
    }

    @Test
    fun qrCarriesAllAddressesAndOldReadersUseFirst() {
        val code = PairingCode("192.168.1.20", 47820, "1234", "id", "Экран", 47821, "A".repeat(43), listOf("192.168.43.1", "10.0.0.5"))
        val uri = code.toUri()
        assertTrue("a=192.168.43.1,10.0.0.5" in uri)
        assertEquals(code, PairingCode.parse(uri))
        assertEquals(code, PairingCode.parse(code.toAppUri()))
        assertEquals(listOf("192.168.1.20", "192.168.43.1", "10.0.0.5"), code.hosts())
        // Старый пульт: первый адрес и остальное прежнее; новый читает QR старого экрана без списка.
        val old = PairingCode.parse("http://192.168.1.20:47820/remote?pin=1234&id=id&name=X")!!
        assertEquals(emptyList(), old.alt)
        assertEquals(listOf("192.168.1.20"), old.hosts())
    }

    @Test
    fun qrAlternativesAreFilteredAndLimited() {
        val raw = "http://192.168.1.20:47820/remote?pin=1234&id=i&name=N&a=" +
            "evil.example.com,192.168.1.20,10.0.0.1,10.0.0.1,999999,10.0.0.2,10.0.0.3,10.0.0.4,10.0.0.5,10.0.0.6,10.0.0.7"
        val code = PairingCode.parse(raw)!!
        assertEquals(PairingCode.MAX_ALT, code.alt.size)
        assertTrue(code.alt.none { it == "192.168.1.20" || it.contains("evil") })
    }

    @Test
    fun firstReachablePicksMatchingScreenAndSkipsDeadAddress() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("scan3").toFile()
        val core = ReceiverCore(ReceiverInfo("pick-id", "Выбор", "android-tv", "1"), FileStore(java.io.File(dir, "files")), Pairing(MemoryTokenStore()))
        val server = ReceiverServer(core, port = 0)
        val port = server.start()
        try {
            // 192.0.2.1 — адрес документации, недостижим; 127.0.0.1 — экран.
            assertEquals("127.0.0.1", Discovery.firstReachable(listOf("192.0.2.1", "127.0.0.1"), port, id = "pick-id"))
            assertNull(Discovery.firstReachable(listOf("192.0.2.1", "127.0.0.1"), port, id = "другой-экран"), "чужой id не подходит")
            assertEquals("192.0.2.1", Discovery.firstReachable(listOf("192.0.2.1"), port), "один адрес — как есть")
        } finally { server.stop(); dir.deleteRecursively() }
    }

    @Test
    fun hintFollowsEvidence() {
        val none = Discovery.NetFlags()
        assertEquals(Discovery.SearchHint.NONE, Discovery.diagnose(true, true, Discovery.NetFlags(vpn = true), 0, true))
        assertEquals(Discovery.SearchHint.NO_NET, Discovery.diagnose(false, false, none, -1, false))
        assertEquals(Discovery.SearchHint.VPN, Discovery.diagnose(false, true, Discovery.NetFlags(vpn = true, mobile = true), 0, true))
        assertEquals(Discovery.SearchHint.OTHER_SUBNET, Discovery.diagnose(false, true, none, 5, true))
        assertEquals(Discovery.SearchHint.ISOLATION, Discovery.diagnose(false, true, none, 0, false))
        assertEquals(Discovery.SearchHint.MOBILE, Discovery.diagnose(false, true, Discovery.NetFlags(mobile = true), 3, false))
        assertEquals(Discovery.SearchHint.NONE, Discovery.diagnose(false, true, none, 3, false), "причина не ясна — молчим")
        assertEquals(Discovery.SearchHint.NONE, Discovery.diagnose(false, true, none, -1, false), "перебор ещё не шёл")
    }

    @Test
    fun netFlagsReadInterfaceNames() {
        assertTrue(Discovery.netFlagsOf(listOf("wlan0", "tun0")).vpn)
        assertTrue(Discovery.netFlagsOf(listOf("wlan0", "rmnet_data1")).mobile)
        val plain = Discovery.netFlagsOf(listOf("wlan0", "eth0"))
        assertFalse(plain.vpn || plain.mobile)
    }

    @Test
    fun sameSubnetUsesPrefix() {
        assertTrue(Discovery.sameSubnet(ip("192.168.1.5"), ip("192.168.1.200"), 24))
        assertFalse(Discovery.sameSubnet(ip("192.168.1.5"), ip("192.168.2.5"), 24))
        assertTrue(Discovery.sameSubnet(ip("192.168.1.5"), ip("192.168.2.5"), 22), "/22 охватывает 192.168.0–3")
    }

    @Test
    fun lostWindowsAreIndependentPerScreen() {
        val w = LostWindows(1_000)
        assertEquals(1_000, w.update(setOf("a"), 0), "первое окно")
        assertEquals(1_000, w.update(setOf("a"), 900), "тот же экран не продлевает окно")
        // «a» всё ещё потерян и окно истекло, а потерялся «b»: у него своё свежее окно.
        assertEquals(3_000, w.update(setOf("a", "b"), 2_000))
        // «b» вернулся и снова пропал — окно открывается заново.
        assertEquals(1_000, w.update(setOf("a"), 2_500), "«b» вернулся — его окно снято")
        assertEquals(5_000, w.update(setOf("a", "b"), 4_000), "«b» пропал снова — окно новое")
        assertEquals(0, LostWindows(1_000).update(emptySet(), 10), "потерянных нет — окна нет")
    }

    @Test
    fun browsePublishesKnownReceiverFirst() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("scan4").toFile()
        val core = ReceiverCore(ReceiverInfo("kn-id", "Известный", "android-tv", "1"), FileStore(java.io.File(dir, "files")), Pairing(MemoryTokenStore()))
        val server = ReceiverServer(core, port = 0)
        val port = server.start()
        try {
            val first = kotlinx.coroutines.withTimeout(15_000) {
                Discovery.browse(ip("127.0.0.1"), 24, known = { listOf(HostPort("127.0.0.1", port)) }, sweepWhen = { false })
                    .first { l -> l.any { it.id == "kn-id" } }
            }
            assertEquals(port, first.first { it.id == "kn-id" }.port)
        } finally { server.stop(); dir.deleteRecursively() }
    }
}
