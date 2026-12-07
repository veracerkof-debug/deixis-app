package app.deixis.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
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
     *
     * Поток привязан к одному адресу: JmDNS открывается на его интерфейсе. Сменилась сеть — поток закрывают и открывают заново
     * на новом адресе (пульт делает это по [netFlow]). [prefix] — длина маски сети адреса (опрос не шире /22). [known] — последние
     * известные адреса запомненных экранов: их спрашивают в первую очередь, даже вне подсети. [calm] — «все запомненные экраны
     * на связи»: тогда опрос редкий. Периоды — [scanDelayMs].
     */
    fun browse(
        address: InetAddress? = localAddress(),
        prefix: Int = 24,
        known: () -> List<HostPort> = { emptyList() },
        calm: () -> Boolean = { false },
    ): Flow<List<FoundReceiver>> = callbackFlow {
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
            var emptySince = System.currentTimeMillis()
            while (isActive) {
                // Без адреса сети опрашивать нечего: ждём, а не гоняем пустой цикл.
                if (me != null) {
                    val hits = runCatching { scanSubnet(me, ReceiverServer.DEFAULT_PORT, prefix, known()) }.getOrDefault(emptyList())
                    synchronized(byName) {
                        val next = hits.associateBy { it.id }
                        if (next != byScan) { byScan.clear(); byScan.putAll(next); publish() }
                    }
                }
                val now = System.currentTimeMillis()
                val any = synchronized(byName) { byScan.isNotEmpty() || byName.isNotEmpty() }
                if (any) emptySince = now
                delay(if (me == null) SCAN_NO_NET_MS else scanDelayMs(now - emptySince, runCatching { calm() }.getOrDefault(false)))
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

    private const val SCAN_CONNECT_MS = 350
    private const val SCAN_HTTP_MS = 1_200
    private const val SCAN_PARALLEL = 64

    /** Экраны не найдены: первые [SCAN_FAST_FOR_MS] опрос частый, дальше реже. */
    private const val SCAN_FAST_MS = 4_000L
    private const val SCAN_FAST_FOR_MS = 90_000L
    private const val SCAN_SLOW_MS = 15_000L
    /** Часть экранов найдена, но не все запомненные на связи. */
    private const val SCAN_NORMAL_MS = 10_000L
    /** Все запомненные экраны на связи: опрос лишь на случай появления нового. */
    private const val SCAN_CALM_MS = 45_000L
    private const val SCAN_NO_NET_MS = 15_000L
    /** Как часто проверять адрес сети, если система не сообщает о смене сама. */
    private const val NET_POLL_MS = 5_000L
    /** События сети приходят пачкой (потеря старой, появление новой): после первого ждём, пока схлынут. */
    private const val NET_SETTLE_MS = 400L

    /** Самая широкая подсеть для опроса: /22 — 1022 адреса; шире (/16 в корпоративной сети) не обходим. */
    const val SCAN_MAX_WIDE_PREFIX = 22

    /**
     * Через сколько секунд опрашивать подсеть снова. Список экранов пуст — часто (4 с, после полутора минут 15 с, чтобы не
     * гонять сотни запросов вхолостую); часть найдена — раз в 10 с; все запомненные на связи ([calm]) — раз в 45 с.
     */
    fun scanDelayMs(emptyForMs: Long, calm: Boolean): Long = when {
        calm -> SCAN_CALM_MS
        emptyForMs <= 0 -> SCAN_NORMAL_MS
        emptyForMs < SCAN_FAST_FOR_MS -> SCAN_FAST_MS
        else -> SCAN_SLOW_MS
    }

    /**
     * Адреса опроса вокруг [me] по маске [prefix] без самого [me]. Маска приводится к [SCAN_MAX_WIDE_PREFIX]…30:
     * неверная или слишком узкая точка-точка (/31, /32) — /24, слишком широкая — /22 (1022 адреса вокруг [me], не вся сеть).
     */
    fun subnetHosts(me: Inet4Address, prefix: Int): List<String> {
        val p = when {
            prefix !in 1..30 -> 24
            prefix < SCAN_MAX_WIDE_PREFIX -> SCAN_MAX_WIDE_PREFIX
            else -> prefix
        }
        val b = me.address
        val ip = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        val mask = (-1 shl (32 - p))
        val net = ip and mask
        val broadcast = net or mask.inv()
        val out = ArrayList<String>()
        var x = net + 1
        while (x < broadcast) {
            if (x != ip) out += "${(x ushr 24) and 0xFF}.${(x ushr 16) and 0xFF}.${(x ushr 8) and 0xFF}.${x and 0xFF}"
            x++
        }
        return out
    }

    /**
     * Опрос своей подсети по порту по умолчанию: `GET /info` у каждого, кто отвечает. Подсеть — по маске [prefix] (по умолчанию /24,
     * не шире /22), 64 запроса сразу, короткое ожидание — около секунды на 254 адреса. Сначала [known] — запомненные адреса
     * экранов (host:port), в том числе на нестандартном порту и вне подсети. Остальные экраны на других портах — через mDNS.
     */
    suspend fun scanSubnet(
        me: Inet4Address,
        port: Int = ReceiverServer.DEFAULT_PORT,
        prefix: Int = 24,
        known: List<HostPort> = emptyList(),
    ): List<FoundReceiver> = coroutineScope {
        val gate = kotlinx.coroutines.sync.Semaphore(SCAN_PARALLEL)
        val targets = (known.map { it.host to it.port } + subnetHosts(me, prefix).map { it to port }).distinct()
        targets.map { (ip, p) ->
            async(kotlinx.coroutines.Dispatchers.IO) { gate.withPermit { probe(ip, p) } }
        }.awaitAll().filterNotNull().distinctBy { it.id }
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
     * Сеть, откуда платформа берёт адрес точнее, чем перебор интерфейсов (Android: ConnectivityManager, `AndroidNet.install`).
     * null или не задано — работает общий выбор [localNet]. Не должна падать: сбой считается «источник не знает».
     */
    @Volatile var netSource: (() -> LocalNet?)? = null

    /** Адрес этого устройства в локальной сети; подробности выбора — [localNet]. */
    fun localAddress(): InetAddress? = localNet()?.address

    /**
     * Адрес и маска в локальной сети: Wi-Fi, проводная сеть или своя точка доступа; не петля, не мобильные данные, не VPN.
     * Порядок: источник платформы ([netSource]) → маршрут по умолчанию, если он идёт через нормальный интерфейс → лучший
     * из нормальных интерфейсов → любой оставшийся ([chooseNet]). Маршрут на 1.1.1.1 больше не главный: при мобильных данных или
     * VPN он указывал на чужой интерфейс, а у телефона-раздатчика точки доступа — на мобильную сеть.
     */
    fun localNet(): LocalNet? = runCatching { netSource?.invoke() }.getOrNull() ?: chooseNet(routeAddress(), scanCandidates())

    /**
     * Выбор сети из [route] (адрес маршрута по умолчанию; null — маршрута нет) и [candidates] (адреса интерфейсов).
     * Маршрут берётся, если его интерфейс не из «нижних» (rmnet, tun, p2p, docker…) или если интерфейс неизвестен (старое поведение).
     * Иначе — лучший из нормальных интерфейсов, затем лучший из любых. Порядок внутри — [pickLocalAddress].
     */
    fun chooseNet(route: Inet4Address?, candidates: List<AddressCandidate>): LocalNet? {
        if (route != null && usable(route)) {
            val own = candidates.firstOrNull { it.address == route }
            if (own == null) return LocalNet(route, 24)
            if (interfaceRank(own) < 2) return own.toNet()
        }
        return (pickLocalCandidate(candidates, goodOnly = true) ?: pickLocalCandidate(candidates))?.toNet()
    }

    private fun AddressCandidate.toNet() = LocalNet(address, if (prefix in 1..30) prefix else 24)

    /**
     * Поток «сеть этого устройства»: сразу текущая, дальше — при каждой смене адреса или маски; null — сети нет (ждать, не опрашивать).
     * Адрес проверяется раз в [pollMs] и сразу после события из [kicks] (на Android — NetworkCallback: Wi-Fi включили, сменили, пропал).
     * События приходят пачкой, поэтому после первого короткая пауза. Опрос нужен всегда: раздача точки доступа самим устройством
     * системой не сообщается.
     */
    fun netFlow(pollMs: Long = NET_POLL_MS, kicks: Flow<Unit> = emptyFlow()): Flow<LocalNet?> = channelFlow {
        val wake = Channel<Unit>(Channel.CONFLATED)
        launch { kicks.collect { wake.trySend(Unit) } }
        var first = true
        var last: LocalNet? = null
        while (isActive) {
            val now = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { localNet() }.getOrNull() }
            if (first || now != last) { first = false; last = now; send(now) }
            if (withTimeoutOrNull(pollMs) { wake.receive() } != null) { delay(NET_SETTLE_MS); wake.tryReceive() }
        }
    }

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

    /**
     * Адрес интерфейса, которым система реально ходит наружу (маршрут по умолчанию). Пакеты не отправляются:
     * UDP `connect` только выбирает маршрут. На Windows имена интерфейсов в Java (eth0, eth1…) ничего не значат,
     * и перебор по именам мог взять виртуальный адаптер (VPN, Hyper-V, VirtualBox) вместо Wi-Fi — поэтому маршрут
     * по-прежнему первый, но только если его интерфейс не «нижний» ([chooseNet]).
     */
    private fun routeAddress(): Inet4Address? = runCatching {
        java.net.DatagramSocket().use { s ->
            s.connect(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)), 9)
            (s.localAddress as? Inet4Address)?.takeIf { usable(it) }
        }
    }.getOrNull()

    /** Все IPv4-адреса поднятых интерфейсов с длиной маски. */
    private fun scanCandidates(): List<AddressCandidate> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp }.getOrDefault(false) }
            .flatMap { nif ->
                val demoted = runCatching { nif.isLoopback || nif.isVirtual || nif.isPointToPoint }.getOrDefault(false)
                val name = nif.name.orEmpty()
                runCatching {
                    nif.interfaceAddresses.mapNotNull { ia ->
                        (ia.address as? Inet4Address)?.let { AddressCandidate(name, it, demoted, ia.networkPrefixLength.toInt()) }
                    }
                }.getOrElse { nif.inetAddresses.toList().filterIsInstance<Inet4Address>().map { AddressCandidate(name, it, demoted) } }
            }
    }.getOrDefault(emptyList())

    /**
     * Лучший адрес из кандидатов или null. Сначала интерфейс: wlan*, eth* и подобные, затем прочие,
     * в конце p2p*, rmnet*, tun* и помеченные [AddressCandidate.demoted]. Внутри — частная сеть
     * (10/8, 172.16/12, 192.168/16), затем 100.64.0.0/10 (CGNAT у некоторых роутеров и точек доступа),
     * затем любой другой. Петля, 169.254/16, 0.0.0.0 и групповые адреса не подходят.
     */
    fun pickLocalAddress(candidates: List<AddressCandidate>): Inet4Address? = pickLocalCandidate(candidates)?.address

    /** То же, что [pickLocalAddress], но с именем интерфейса и маской; [goodOnly] — без «нижних» интерфейсов (VPN, мобильные, p2p). */
    fun pickLocalCandidate(candidates: List<AddressCandidate>, goodOnly: Boolean = false): AddressCandidate? = candidates
        .filter { usable(it.address) && (!goodOnly || interfaceRank(it) < 2) }
        // При равенстве остаётся первый по порядку: minWithOrNull берёт первый минимальный.
        .minWithOrNull(compareBy<AddressCandidate>({ interfaceRank(it) }, { addressRank(it.address) }))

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

/** Адрес-кандидат: имя интерфейса, IPv4, признак «интерфейс подозрительный» (VPN, точка-точка, виртуальный) и длина маски. */
data class AddressCandidate(val interfaceName: String, val address: Inet4Address, val demoted: Boolean = false, val prefix: Int = 24)

/** Адрес устройства в локальной сети и длина маски (24 — /24). */
data class LocalNet(val address: Inet4Address, val prefix: Int = 24)

/** Адрес экрана: хост и порт. */
data class HostPort(val host: String, val port: Int)
