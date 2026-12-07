package app.deixis.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener

/** Постоянное имя приёмника в локальной сети без «.local», например deixis-ab12. */
fun localHostName(receiverId: String): String =
    "deixis-" + receiverId.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(4).ifEmpty { "tv" }

/** Приёмник, найденный в сети. */
data class FoundReceiver(val id: String, val name: String, val host: String, val port: Int, val platform: String)

/**
 * Поиск в локальной сети через mDNS (`_deixis._tcp`). На Android перед использованием
 * нужно взять `WifiManager.MulticastLock`, иначе система отбрасывает групповые пакеты.
 */
object Discovery {

    /** Объявляет приёмник в сети. Закрыть — вызвать `close()` у результата. */
    fun advertise(info: ReceiverInfo, port: Int, address: InetAddress? = localAddress()): AutoCloseable {
        // Имя в сети вида deixis-ab12.local: его понимают iPhone и компьютеры, и оно не меняется, если роутер выдал новый IP.
        val jmdns = JmDNS.create(address, localHostName(info.id))
        val props = mapOf("id" to info.id, "v" to PROTOCOL_VERSION.toString(), "platform" to info.platform) +
            (if (info.tlsPort > 0) mapOf("tp" to info.tlsPort.toString(), "fp" to info.fingerprint) else emptyMap())
        jmdns.registerService(ServiceInfo.create(SERVICE_TYPE, info.name, port, 0, 0, props))
        app.deixis.diag.Log.i("net", "объявлен в сети (mDNS): «${info.name}», порт $port, адрес ${address?.hostAddress ?: "любой"}")
        return AutoCloseable {
            jmdns.unregisterAllServices()
            jmdns.close()
        }
    }

    /**
     * Поток найденных приёмников; при каждом изменении приходит полный список. Два пути одновременно: mDNS (объявления)
     * и быстрый опрос своей подсети по порту по умолчанию ([scanSubnet]). Опрос находит экран за 1–2 секунды и там, где mDNS
     * режут (брандмауэр, роутер, прошивка проектора) или JmDNS долго стартует (Windows с множеством адаптеров).
     */
    fun browse(address: InetAddress? = localAddress()): Flow<List<FoundReceiver>> = callbackFlow {
        val byName = LinkedHashMap<String, FoundReceiver>()
        val byScan = LinkedHashMap<String, FoundReceiver>()
        fun publish() {
            val all = LinkedHashMap<String, FoundReceiver>()
            byScan.values.forEach { all[it.id] = it }
            byName.values.forEach { all[it.id] = it }
            trySend(all.values.toList())
        }
        val scanJob = launch(kotlinx.coroutines.Dispatchers.IO) {
            val me = address as? Inet4Address
            while (isActive) {
                if (me != null) {
                    val hits = runCatching { scanSubnet(me) }.getOrDefault(emptyList())
                    synchronized(byName) {
                        val next = hits.associateBy { it.id }
                        if (next != byScan) { byScan.clear(); byScan.putAll(next); publish() }
                    }
                }
                delay(SCAN_EVERY_MS)
            }
        }
        var jmdns: JmDNS? = null
        val listener = object : ServiceListener {
            override fun serviceAdded(event: ServiceEvent) {
                jmdns?.requestServiceInfo(event.type, event.name, 1_000)
            }

            override fun serviceRemoved(event: ServiceEvent) {
                synchronized(byName) {
                    byName.remove(event.name)
                    publish()
                }
            }

            override fun serviceResolved(event: ServiceEvent) {
                val info = event.info
                val host = info.inet4Addresses.firstOrNull()?.hostAddress ?: info.hostAddresses.firstOrNull() ?: return
                val receiver = FoundReceiver(
                    id = info.getPropertyString("id") ?: event.name,
                    name = info.name,
                    host = host,
                    port = info.port,
                    platform = info.getPropertyString("platform").orEmpty(),
                )
                synchronized(byName) {
                    byName[event.name] = receiver
                    publish()
                }
            }
        }
        // JmDNS стартует долго и может упасть — опрос подсети от него не зависит.
        val mdnsJob = launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val j = JmDNS.create(address)
                jmdns = j
                j.addServiceListener(SERVICE_TYPE, listener)
            }.onFailure { app.deixis.diag.Log.w("net", "поиск mDNS не запустился", it) }
        }
        awaitClose {
            scanJob.cancel()
            mdnsJob.cancel()
            jmdns?.let { j -> runCatching { j.removeServiceListener(SERVICE_TYPE, listener); j.close() } }
        }
    }

    private const val SCAN_EVERY_MS = 6_000L
    private const val SCAN_CONNECT_MS = 350
    private const val SCAN_HTTP_MS = 1_200
    private const val SCAN_PARALLEL = 64

    /**
     * Опрос своей подсети (/24 вокруг [me]) по порту по умолчанию: `GET /info` у каждого, кто отвечает. 254 адреса, 64 сразу,
     * короткое ожидание — около секунды. Находит только экраны на порту [ReceiverServer.DEFAULT_PORT]; остальные — через mDNS.
     */
    suspend fun scanSubnet(me: Inet4Address, port: Int = ReceiverServer.DEFAULT_PORT): List<FoundReceiver> = coroutineScope {
        val base = me.address
        val gate = kotlinx.coroutines.sync.Semaphore(SCAN_PARALLEL)
        (1..254).filter { it != (base[3].toInt() and 0xFF) }.map { last ->
            async(kotlinx.coroutines.Dispatchers.IO) {
                gate.withPermit {
                    val ip = "${base[0].toInt() and 0xFF}.${base[1].toInt() and 0xFF}.${base[2].toInt() and 0xFF}.$last"
                    probe(ip, port)
                }
            }
        }.awaitAll().filterNotNull()
    }

    private fun probe(ip: String, port: Int): FoundReceiver? {
        val open = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, port), SCAN_CONNECT_MS); true } }.getOrDefault(false)
        if (!open) return null
        return runCatching {
            val c = java.net.URL("http://$ip:$port/info").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = SCAN_HTTP_MS; c.readTimeout = SCAN_HTTP_MS
            try {
                if (c.responseCode != 200) return@runCatching null
                val info = DeixisJson.decodeFromString(ReceiverInfo.serializer(), c.inputStream.readBytes().decodeToString())
                FoundReceiver(info.id, info.name, ip, port, info.platform)
            } finally { c.disconnect() }
        }.getOrNull()
    }

    /**
     * Адрес в локальной сети: Wi-Fi или проводная сеть, не петля. Порядок выбора — [pickLocalAddress].
     * Флаги интерфейсов на дешёвых прошивках бывают странными, поэтому VPN и точка-точка не отбрасываются, а уходят в конец.
     */
    fun localAddress(): InetAddress? = routeAddress() ?: scanAddress()

    /**
     * Адрес интерфейса, которым система реально ходит наружу (маршрут по умолчанию). Пакеты не отправляются:
     * UDP `connect` только выбирает маршрут. На Windows имена интерфейсов в Java (eth0, eth1…) ничего не значат,
     * и перебор по именам мог взять виртуальный адаптер (VPN, Hyper-V, VirtualBox) вместо Wi-Fi.
     */
    /** Подробный снимок сети в журнал: каждый адаптер, его адреса и флаги, что выбрано и почему. Зовётся при запуске. */
    fun logNetwork(chosen: InetAddress?) {
        runCatching {
            val all = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            app.deixis.diag.Log.i("net", "адаптеров: ${all.size}; выбран адрес: ${chosen?.hostAddress ?: "нет"}; по маршруту: ${routeAddress()?.hostAddress ?: "нет"}")
            for (n in all) {
                val flags = listOf(
                    "up=" + runCatching { n.isUp }.getOrDefault(false),
                    "loop=" + runCatching { n.isLoopback }.getOrDefault(false),
                    "virt=" + runCatching { n.isVirtual }.getOrDefault(false),
                    "p2p=" + runCatching { n.isPointToPoint }.getOrDefault(false),
                    "mcast=" + runCatching { n.supportsMulticast() }.getOrDefault(false),
                )
                val addrs = n.inetAddresses.toList().joinToString(", ") { it.hostAddress.orEmpty() }
                app.deixis.diag.Log.i("net", "${n.name} («${n.displayName}»): ${flags.joinToString(" ")}; адреса: $addrs")
            }
        }.onFailure { app.deixis.diag.Log.w("net", "снимок сети не получен", it) }
    }

    private fun routeAddress(): InetAddress? = runCatching {
        java.net.DatagramSocket().use { s ->
            s.connect(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)), 9)
            (s.localAddress as? Inet4Address)?.takeIf { usable(it) }
        }
    }.getOrNull()

    private fun scanAddress(): InetAddress? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp }.getOrDefault(false) }
            .flatMap { nif ->
                val demoted = runCatching { nif.isLoopback || nif.isVirtual || nif.isPointToPoint }.getOrDefault(false)
                nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { AddressCandidate(nif.name.orEmpty(), it, demoted) }
            }
    }.getOrNull()?.let(::pickLocalAddress)

    /**
     * Лучший адрес из кандидатов или null. Сначала интерфейс: wlan*, eth* и подобные, затем прочие,
     * в конце p2p*, rmnet*, tun* и помеченные [AddressCandidate.demoted]. Внутри — частная сеть
     * (10/8, 172.16/12, 192.168/16), затем 100.64.0.0/10 (CGNAT у некоторых роутеров и точек доступа),
     * затем любой другой. Петля, 169.254/16, 0.0.0.0 и групповые адреса не подходят.
     */
    fun pickLocalAddress(candidates: List<AddressCandidate>): Inet4Address? = candidates
        .filter { usable(it.address) }
        // При равенстве остаётся первый по порядку: minWithOrNull берёт первый минимальный.
        .minWithOrNull(compareBy<AddressCandidate>({ interfaceRank(it) }, { addressRank(it.address) }))
        ?.address

    private fun usable(a: Inet4Address) = !a.isLoopbackAddress && !a.isLinkLocalAddress && !a.isAnyLocalAddress && !a.isMulticastAddress

    private val PREFERRED_INTERFACES = listOf("wlan", "eth", "en", "wl", "ap", "swlan")
    private val DEMOTED_INTERFACES = listOf("p2p", "rmnet", "tun", "ppp", "ccmni", "pdp", "v4-", "dummy", "docker", "veth", "br-", "virbr", "vmnet", "vboxnet", "utun", "wg", "lo")

    private fun interfaceRank(c: AddressCandidate): Int {
        val n = c.interfaceName.lowercase()
        return when {
            c.demoted || DEMOTED_INTERFACES.any { n.startsWith(it) } -> 2
            PREFERRED_INTERFACES.any { n.startsWith(it) } -> 0
            else -> 1
        }
    }

    private fun addressRank(a: Inet4Address): Int {
        val b = a.address
        return when {
            a.isSiteLocalAddress -> 0
            (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64 -> 1
            else -> 2
        }
    }
}

/** Адрес-кандидат: имя интерфейса, IPv4 и признак «интерфейс подозрительный» (VPN, точка-точка, виртуальный). */
data class AddressCandidate(val interfaceName: String, val address: Inet4Address, val demoted: Boolean = false)
