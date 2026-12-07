package app.deixis.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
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

    /** JmDNS после `create` мог стартовать с ошибкой и сразу закрыться (нет интерфейса, сеть пропала): такой объект не годится. */
    private fun inactive(j: JmDNS): Boolean = runCatching {
        val i = j as javax.jmdns.impl.JmDNSImpl
        i.isClosing || i.isClosed || i.isCanceling || i.isCanceled
    }.getOrDefault(false)

    /** `JmDNS.close()` ждёт до 5 с: закрываем в отдельном потоке, чтобы не задерживать новый поиск и поток событий сети. */
    private fun closeAsync(j: JmDNS) {
        runCatching { Thread({ runCatching { j.close() } }, "deixis-jmdns-close").apply { isDaemon = true; start() } }
    }

    /** Объявляет приёмник в сети. Закрыть — вызвать `close()` у результата. */
    fun advertise(info: ReceiverInfo, port: Int, address: InetAddress? = localAddress()): AutoCloseable {
        // Имя в сети вида deixis-ab12.local: его понимают iPhone и компьютеры, и оно не меняется, если роутер выдал новый IP.
        val jmdns = JmDNS.create(address, localHostName(info.id))
        if (inactive(jmdns)) { closeAsync(jmdns); throw java.io.IOException("mDNS не запустился") }
        val props = mapOf("id" to info.id, "v" to PROTOCOL_VERSION.toString(), "platform" to info.platform) +
            (if (info.tlsPort > 0) mapOf("tp" to info.tlsPort.toString(), "fp" to info.fingerprint) else emptyMap())
        // Не вышло зарегистрировать — JmDNS закрывается, иначе его потоки и сокеты остаются жить до конца программы.
        try {
            jmdns.registerService(ServiceInfo.create(SERVICE_TYPE, info.name, port, 0, 0, props))
        } catch (e: Throwable) {
            runCatching { jmdns.unregisterAllServices() }
            closeAsync(jmdns)
            throw e
        }
        app.deixis.diag.Log.i("net", "объявлен в сети (mDNS): «${info.name}», порт $port, адрес ${address?.hostAddress ?: "любой"}")
        return AutoCloseable {
            runCatching { jmdns.unregisterAllServices() }
            closeAsync(jmdns)
        }
    }

    /**
     * Объявляет приёмник на каждом из адресов (Wi-Fi и своя точка доступа, Wi-Fi и кабель): пульты в каждой из сетей его найдут.
     * Адрес, где объявление не вышло, пропускается; не вышло нигде — исключение. Закрыть — `close()` у результата.
     */
    fun advertiseAll(info: ReceiverInfo, port: Int, addresses: List<InetAddress>): AutoCloseable {
        val ads = ArrayList<AutoCloseable>()
        var failure: Throwable? = null
        for (a in addresses.distinct()) {
            try { ads += advertise(info, port, a) } catch (e: Exception) { failure = e; app.deixis.diag.Log.w("net", "объявление на ${a.hostAddress} не удалось", e) }
        }
        if (ads.isEmpty() && failure != null) throw failure
        return AutoCloseable { ads.forEach { runCatching { it.close() } } }
    }

    /**
     * Поток найденных приёмников; при каждом изменении приходит полный список. Три пути одновременно: mDNS (объявления),
     * UDP-отклик ([Beacon]: один широковещательный пакет вместо сотен соединений) и опрос подсети по порту экрана ([scanSubnet]) —
     * для старых экранов без отклика и сетей, где UDP режут. Порядок в каждом цикле: запомненные адреса ([known], быстро) → отклик →
     * подсеть. Опрос находит экран за 1–2 секунды и там, где mDNS режут (брандмауэр, роутер, прошивка проектора) или JmDNS долго
     * стартует (Windows с множеством адаптеров).
     *
     * Поток привязан к адресу: JmDNS открывается на его интерфейсе. Сменилась сеть — поток закрывают и открывают заново
     * на новом адресе (пульт делает это по [netFlow]). [prefix] — длина маски сети адреса (опрос не шире /22). [extra] — остальные
     * годные сети устройства (Wi-Fi и своя точка доступа): в них идёт тот же поиск. [known] — последние известные адреса запомненных
     * экранов: их спрашивают в первую очередь, даже вне подсети, на порту 47820 и всех запасных. [calm] — «все запомненные экраны
     * на связи»: тогда опрос редкий. [sweepWhen] — нужен ли сейчас перебор подсети (компьютеру без открытого пульта он не нужен:
     * иначе это выглядит как сканирование портов). Периоды — [scanDelayMs]. Экран пропадает из списка после [MISS_LIMIT] пропусков
     * подряд, а не после одного. Подсказка «почему не нашлось» — [hint].
     */
    fun browse(
        address: InetAddress? = localAddress(),
        prefix: Int = 24,
        known: () -> List<HostPort> = { emptyList() },
        calm: () -> Boolean = { false },
        extra: List<LocalNet> = emptyList(),
        sweepWhen: () -> Boolean = { true },
    ): Flow<List<FoundReceiver>> = callbackFlow {
        val me = address as? Inet4Address
        val nets = listOfNotNull(me?.let { LocalNet(it, prefix) }) + extra.filter { it.address != me }
        val lock = Any()
        val byName = LinkedHashMap<String, FoundReceiver>()
        val book = ScanBook()
        _hint.value = SearchHint.NONE
        fun publish() {
            val all = LinkedHashMap<String, FoundReceiver>()
            synchronized(lock) {
                byName.values.forEach { all[it.id] = it }
                // Свежий опрос главнее старой записи mDNS: после смены адреса mDNS ещё держит прежний.
                book.values().forEach { all[it.id] = it }
            }
            trySend(all.values.toList())
        }
        val scanJob = launch(Dispatchers.IO) {
            var emptySince = System.currentTimeMillis()
            var cycle = 0
            var lastAlive = -1
            while (isActive) {
                // Без адреса сети опрашивать нечего: ждём, а не гоняем пустой цикл.
                if (nets.isNotEmpty()) {
                    val knownList = runCatching { known() }.getOrDefault(emptyList())
                    val knownTargets = knownTargets(knownList)
                    // 1. Запомненные адреса: экран, который оператор ждёт, появляется в списке до обхода подсети.
                    val kHits = runCatching { probeTargets(knownTargets).found }.getOrDefault(emptyList())
                    if (synchronized(lock) { book.add(kHits, viaBeacon = false) }) publish()
                    // 2. UDP-отклик.
                    val bHits = runCatching { beaconAll(nets, knownList) }.getOrDefault(emptyList())
                    if (synchronized(lock) { book.add(bHits, viaBeacon = true) }) publish()
                    // 3. Подсеть: старым экранам без отклика, и раз в несколько циклов для проверки, пока отклик работает.
                    val sweep = (bHits.isEmpty() || cycle % SWEEP_EVERY == 0) && runCatching { sweepWhen() }.getOrDefault(true)
                    if (sweep) {
                        val r = runCatching { sweepNets(nets) }.getOrNull()
                        if (r != null) {
                            lastAlive = r.alive
                            if (synchronized(lock) { book.add(r.found, viaBeacon = false) }) publish()
                        }
                    }
                    val keys = knownTargets.map { HostPort(it.first, it.second) }.toSet()
                    if (synchronized(lock) { book.endCycle(sweep, keys) }) publish()
                    cycle++
                }
                val now = System.currentTimeMillis()
                val any = synchronized(lock) { book.values().isNotEmpty() || byName.isNotEmpty() }
                if (any) emptySince = now
                _hint.value = when {
                    any || now - emptySince < HINT_AFTER_MS -> SearchHint.NONE
                    else -> {
                        val knownList = runCatching { known() }.getOrDefault(emptyList())
                        diagnose(found = false, hasNet = nets.isNotEmpty(), flags = netFlags(), alive = lastAlive,
                            knownElsewhere = knownList.any { k -> nets.none { n -> sameSubnet(k.host, n) } })
                    }
                }
                delay(if (nets.isEmpty()) SCAN_NO_NET_MS else scanDelayMs(now - emptySince, runCatching { calm() }.getOrDefault(false)))
            }
        }
        val jmdnsList = ArrayList<JmDNS>()
        val listeners = HashMap<JmDNS, ServiceListener>()
        var closed = false
        fun listenerFor(j: JmDNS) = object : ServiceListener {
            override fun serviceAdded(event: ServiceEvent) {
                j.requestServiceInfo(event.type, event.name, 1_000)
            }

            override fun serviceRemoved(event: ServiceEvent) {
                synchronized(lock) { byName.remove(event.name) }
                publish()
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
                synchronized(lock) { byName[event.name] = receiver }
                publish()
            }
        }
        // JmDNS стартует долго и может упасть — опрос подсети от него не зависит. Свой JmDNS на каждый интерфейс.
        val mdnsAddresses: List<InetAddress?> = if (nets.isEmpty()) listOf(address) else nets.map { it.address }
        val mdnsJobs = mdnsAddresses.map { a ->
            launch(Dispatchers.IO) {
                runCatching {
                    val j = JmDNS.create(a)
                    // Закрыт на старте или поток уже закрыли, пока JmDNS поднимался, — закрыть сразу, не оставлять в работе.
                    val keep = !inactive(j) && synchronized(jmdnsList) { if (closed) false else { jmdnsList += j; true } }
                    if (!keep) { closeAsync(j); return@runCatching }
                    val l = listenerFor(j)
                    synchronized(jmdnsList) { listeners[j] = l }
                    j.addServiceListener(SERVICE_TYPE, l)
                }.onFailure { app.deixis.diag.Log.w("net", "поиск mDNS не запустился", it) }
            }
        }
        awaitClose {
            scanJob.cancel()
            mdnsJobs.forEach { it.cancel() }
            _hint.value = SearchHint.NONE
            val toClose = synchronized(jmdnsList) { closed = true; jmdnsList.toList().map { it to listeners[it] } }
            toClose.forEach { (j, l) -> runCatching { if (l != null) j.removeServiceListener(SERVICE_TYPE, l) }; closeAsync(j) }
        }
    }

    private const val SCAN_CONNECT_MS = 350
    private const val SCAN_HTTP_MS = 1_200
    private const val SCAN_PARALLEL = 48

    /** Основной порт экрана и запасные (47830…47839): Android и компьютер берут их, когда основной занят. */
    const val FALLBACK_PORT_FIRST = 47830
    const val FALLBACK_PORT_COUNT = 10
    val ALL_PORTS: List<Int> = listOf(ReceiverServer.DEFAULT_PORT) + (FALLBACK_PORT_FIRST until FALLBACK_PORT_FIRST + FALLBACK_PORT_COUNT)

    /** Пока отклик ([Beacon]) работает, перебор подсети — раз в столько циклов (для экранов без отклика). */
    private const val SWEEP_EVERY = 4
    /** Экран, не ответивший столько циклов подряд, убирается из списка (один пропущенный ответ — не повод). */
    const val MISS_LIMIT = 3
    /** Подсказка «почему не нашлось» появляется, когда список пуст уже столько миллисекунд. */
    private const val HINT_AFTER_MS = 8_000L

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

    /** Куда стучаться по запомненным адресам: порт из записи и все запасные (экран мог уйти на другой порт). */
    internal fun knownTargets(known: List<HostPort>): List<Pair<String, Int>> =
        known.flatMap { k -> (listOf(k.port) + ALL_PORTS).map { k.host to it } }.distinct()

    /**
     * Короткая проба запомненных адресов без обхода подсети: у каждого его порт и запасные 47830–47839 (десяток соединений на экран).
     * Для автопереподключения, когда экран ушёл на другой порт или адрес, а поиск выключен.
     */
    suspend fun probeKnown(known: List<HostPort>): List<FoundReceiver> = probeTargets(knownTargets(known)).found

    /** Результат опроса списка адресов: найденные экраны и число адресов, где вообще кто-то ответил (даже отказом). */
    internal class Sweep(val found: List<FoundReceiver>, val alive: Int)

    private class ProbeResult(val alive: Boolean, val found: FoundReceiver?)

    /**
     * Свой ограниченный пул для опроса: 48 потоков на все соединения сразу. Общий `Dispatchers.IO` пул занимали бы
     * 64 блокирующих `connect`, и остальные задачи приложения (диск, сеть передачи) ждали бы их очереди.
     */
    private val probePool: kotlinx.coroutines.CoroutineDispatcher by lazy {
        val seq = java.util.concurrent.atomic.AtomicInteger()
        java.util.concurrent.ThreadPoolExecutor(
            SCAN_PARALLEL, SCAN_PARALLEL, 10, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue(),
        ) { r -> Thread(r, "deixis-probe-${seq.incrementAndGet()}").apply { isDaemon = true } }
            .apply { allowCoreThreadTimeOut(true) }
            .asCoroutineDispatcher()
    }

    internal suspend fun probeTargets(targets: List<Pair<String, Int>>): Sweep = coroutineScope {
        val all = targets.map { (ip, p) -> async(probePool) { probe(ip, p) } }.awaitAll()
        Sweep(all.mapNotNull { it.found }.distinctBy { it.id }, all.count { it.alive })
    }

    private suspend fun sweepNets(nets: List<LocalNet>): Sweep {
        val hosts = nets.flatMap { subnetHosts(it.address, it.prefix) }.distinct().take(SWEEP_MAX_HOSTS)
        return probeTargets(hosts.map { it to ReceiverServer.DEFAULT_PORT })
    }

    private const val SWEEP_MAX_HOSTS = 2_100

    /** UDP-отклик: широковещание каждой сети и запомненные адреса (в одну из сетей — они общие). */
    private suspend fun beaconAll(nets: List<LocalNet>, known: List<HostPort>): List<FoundReceiver> = coroutineScope {
        val knownHosts = known.map { it.host }.distinct().filter { IPV4_LITERAL.matches(it) }.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
        val limited = runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull()
        nets.mapIndexed { i, n ->
            async {
                val targets = listOfNotNull(runCatching { Beacon.broadcastOf(n) }.getOrNull(), limited.takeIf { i == 0 }) + if (i == 0) knownHosts else emptyList()
                Beacon.probe(targets, from = n.address)
            }
        }.awaitAll().flatten().distinctBy { it.id }
    }

    private val IPV4_LITERAL = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * Опрос своей подсети по порту по умолчанию: `GET /info` у каждого, кто отвечает. Подсеть — по маске [prefix] (по умолчанию /24,
     * не шире /22), до 48 запросов сразу на своём пуле, короткое ожидание — около секунды на 254 адреса. Сначала [known] — запомненные адреса
     * экранов (host:port), в том числе на нестандартном порту и вне подсети; у каждого пробуются и запасные порты. Остальные экраны на других
     * портах — через mDNS и UDP-отклик.
     */
    suspend fun scanSubnet(
        me: Inet4Address,
        port: Int = ReceiverServer.DEFAULT_PORT,
        prefix: Int = 24,
        known: List<HostPort> = emptyList(),
    ): List<FoundReceiver> {
        val targets = (knownTargets(known) + subnetHosts(me, prefix).map { it to port }).distinct()
        return probeTargets(targets).found
    }

    /**
     * Привязка пробных сокетов к сети платформой (Android: Wi-Fi без интернета не «сеть по умолчанию», и обычное соединение в его подсеть
     * уходит в мобильную). Вызывается до `connect`; параметр — адрес, куда пойдёт соединение. Сбой привязки не мешает пробе.
     */
    @Volatile var socketBinder: ((java.net.Socket, String) -> Unit)? = null
    /** То же для UDP-сокета отклика: привязка по своему адресу сети. */
    @Volatile var datagramBinder: ((java.net.DatagramSocket, InetAddress?) -> Unit)? = null
    /** Открытие `GET /info` через нужную сеть платформы; null — открыть обычным путём. */
    @Volatile var urlOpener: ((java.net.URL) -> java.net.URLConnection?)? = null

    private fun openUrl(url: java.net.URL): java.net.HttpURLConnection =
        (runCatching { urlOpener?.invoke(url) }.getOrNull() ?: url.openConnection()) as java.net.HttpURLConnection

    private fun probe(ip: String, port: Int): ProbeResult {
        var alive = false
        val open = try {
            java.net.Socket().use { sock ->
                socketBinder?.let { b -> runCatching { b(sock, ip) } }
                sock.connect(java.net.InetSocketAddress(ip, port), SCAN_CONNECT_MS); true
            }
        } catch (e: java.net.ConnectException) {
            // «Отказано»: адрес жив, порт закрыт. Для вывода «изоляция клиентов» важно отличать это от молчания.
            alive = e.message?.contains("refused", ignoreCase = true) == true
            false
        } catch (e: Exception) { false }
        if (!open) return ProbeResult(alive, null)
        val found = runCatching {
            val c = openUrl(java.net.URL("http://$ip:$port/info"))
            c.connectTimeout = SCAN_HTTP_MS; c.readTimeout = SCAN_HTTP_MS
            try {
                if (c.responseCode != 200) return@runCatching null
                val info = DeixisJson.decodeFromString(ReceiverInfo.serializer(), c.inputStream.readBytes().decodeToString())
                FoundReceiver(info.id, info.name, ip, port, info.platform)
            } finally { c.disconnect() }
        }.getOrNull()
        return ProbeResult(true, found)
    }

    /** Запомненные в списке экраны: счёт пропусков подряд и свежие данные (см. [MISS_LIMIT]). Внутри — без потоков, проверяется тестом. */
    internal class ScanBook(private val limit: Int = MISS_LIMIT) {
        private val items = LinkedHashMap<String, FoundReceiver>()
        private val misses = HashMap<String, Int>()
        private val seen = HashSet<String>()
        private val byBeacon = HashSet<String>()

        fun values(): List<FoundReceiver> = items.values.toList()

        /** Свежие ответы: true — список изменился. [viaBeacon] — ответ пришёл по UDP, а не по TCP. */
        fun add(list: List<FoundReceiver>, viaBeacon: Boolean): Boolean {
            var changed = false
            for (r in list) {
                if (items[r.id] != r) { items[r.id] = r; changed = true }
                misses[r.id] = 0
                seen += r.id
                if (viaBeacon) byBeacon += r.id else byBeacon -= r.id
            }
            return changed
        }

        /**
         * Конец цикла: кто не ответил, но должен был (его канал опрашивался в этом цикле: отклик — каждый раз, подсеть — если шла
         * [swept], запомненный адрес — [probedKnown]), копит пропуск; после [limit] подряд убирается.
         */
        fun endCycle(swept: Boolean, probedKnown: Set<HostPort>): Boolean {
            var changed = false
            for (id in items.keys.toList()) {
                if (id in seen) continue
                val r = items.getValue(id)
                val judged = swept || id in byBeacon || HostPort(r.host, r.port) in probedKnown
                if (!judged) continue
                val m = (misses[id] ?: 0) + 1
                if (m >= limit) { items.remove(id); misses.remove(id); byBeacon -= id; changed = true } else misses[id] = m
            }
            seen.clear()
            return changed
        }
    }

    // ——— Подсказка «почему не нашлось» ———

    /** Вероятная причина, по которой список экранов пуст. Показывается коротко на экране подключения ([hint]). */
    enum class SearchHint { NONE, NO_NET, VPN, MOBILE, ISOLATION, OTHER_SUBNET }

    private val _hint = MutableStateFlow(SearchHint.NONE)
    /** Текущая подсказка; NONE, пока поиск не идёт, что-то найдено или ждать ещё рано. */
    val hint: StateFlow<SearchHint> = _hint.asStateFlow()

    /** Сеть пропала (поиск ждёт её): пульт сообщает, чтобы подсказка была «нет Wi-Fi», а не пустота. */
    fun reportNoNet() { _hint.value = SearchHint.NO_NET }

    /** Что включено в системе помимо Wi-Fi: VPN и мобильные данные. */
    data class NetFlags(val vpn: Boolean = false, val mobile: Boolean = false)

    /**
     * Вывод по признакам: нет сети; включён VPN (часто режет локальную сеть); запомненный экран был в другой сети; в подсети никто не ответил
     * даже отказом ([alive] = 0 — похоже на изоляцию клиентов в гостевой сети, а роутер сам всегда хоть как-то отвечает); включены
     * мобильные данные (Wi-Fi без интернета система нередко бросает ради них). [alive] < 0 — перебор ещё не шёл, вывода по нему нет.
     */
    fun diagnose(found: Boolean, hasNet: Boolean, flags: NetFlags, alive: Int, knownElsewhere: Boolean): SearchHint = when {
        found -> SearchHint.NONE
        !hasNet -> SearchHint.NO_NET
        flags.vpn -> SearchHint.VPN
        knownElsewhere -> SearchHint.OTHER_SUBNET
        alive == 0 -> SearchHint.ISOLATION
        flags.mobile -> SearchHint.MOBILE
        else -> SearchHint.NONE
    }

    /** Признаки VPN и мобильных данных по именам поднятых интерфейсов с адресом. */
    fun netFlags(): NetFlags = netFlagsOf(scanCandidates().map { it.interfaceName })

    fun netFlagsOf(names: List<String>): NetFlags {
        val n = names.map { it.lowercase() }
        return NetFlags(
            vpn = n.any { x -> VPN_INTERFACES.any { x.startsWith(it) } },
            mobile = n.any { x -> MOBILE_INTERFACES.any { x.startsWith(it) } },
        )
    }

    private val VPN_INTERFACES = listOf("tun", "ppp", "wg", "utun", "ipsec", "tap")
    private val MOBILE_INTERFACES = listOf("rmnet", "ccmni", "pdp", "v4-rmnet")

    private fun sameSubnet(host: String, net: LocalNet): Boolean = runCatching {
        if (!IPV4_LITERAL.matches(host)) return@runCatching true
        val a = (InetAddress.getByName(host) as? Inet4Address) ?: return@runCatching true
        sameSubnet(a, net.address, net.prefix)
    }.getOrDefault(true)

    /** Оба адреса в одной подсети с маской [prefix]. */
    fun sameSubnet(a: Inet4Address, b: Inet4Address, prefix: Int): Boolean {
        val p = if (prefix in 1..30) prefix else 24
        val mask = -1 shl (32 - p)
        fun v(x: Inet4Address) = x.address.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }
        return (v(a) and mask) == (v(b) and mask)
    }

    /**
     * Остальные годные сети устройства, кроме сети [primary] (до двух): Wi-Fi и своя точка доступа одновременно, Wi-Fi и кабель.
     * Только нормальные интерфейсы (не VPN, не мобильные данные, не p2p), по одной сети на подсеть.
     */
    fun otherNets(primary: LocalNet, candidates: List<AddressCandidate> = scanCandidates()): List<LocalNet> {
        val out = ArrayList<LocalNet>()
        val sorted = candidates.filter { usable(it.address) && interfaceRank(it) < 2 && it.address != primary.address }
            .sortedWith(compareBy<AddressCandidate>({ interfaceRank(it) }, { addressRank(it.address) }))
        for (c in sorted) {
            val n = c.toNet()
            if (sameSubnet(n.address, primary.address, primary.prefix) || out.any { sameSubnet(n.address, it.address, it.prefix) }) continue
            out += n
            if (out.size >= MAX_OTHER_NETS) break
        }
        return out
    }

    private const val MAX_OTHER_NETS = 2

    /**
     * Все IPv4-адреса устройства для QR: [primary] первым, затем адреса остальных годных интерфейсов (не VPN, не мобильные данные), не более
     * [PairingCode.MAX_ALT] после первого. Пульт, видящий экран по любому из них, подключится.
     */
    fun allHosts(primary: InetAddress?, candidates: List<AddressCandidate> = scanCandidates()): List<String> {
        val rest = candidates.filter { usable(it.address) && interfaceRank(it) < 2 }
            .sortedWith(compareBy<AddressCandidate>({ interfaceRank(it) }, { addressRank(it.address) })).map { it.address.hostAddress }
        return (listOfNotNull(primary?.hostAddress) + rest).distinct().take(1 + PairingCode.MAX_ALT)
    }

    /**
     * Какой из адресов [hosts] принадлежит экрану [id]: все спрашиваются сразу (`GET /info`), берётся первый, чей ответ подходит —
     * тот же id (если он известен) и тот же отпечаток ([fingerprint], если известен). Пульт так выбирает адрес из QR с несколькими
     * адресами: часть из них — другая сеть экрана, недоступная с этого телефона. null — ни один не подошёл.
     */
    suspend fun firstReachable(hosts: List<String>, port: Int, id: String = "", fingerprint: String = "", timeoutMs: Long = 3_000): String? {
        if (hosts.size <= 1) return hosts.firstOrNull()
        val ch = kotlinx.coroutines.channels.Channel<String?>(hosts.size)
        return coroutineScope {
            val jobs = hosts.map { h ->
                launch(probePool) {
                    val info = runCatching { infoOf(h, port) }.getOrNull()
                    val ok = info != null && (id.isEmpty() || info.id == id) &&
                        (fingerprint.isEmpty() || info.fingerprint.isEmpty() || info.fingerprint == fingerprint)
                    ch.trySend(if (ok) h else null)
                }
            }
            var winner: String? = null
            withTimeoutOrNull(timeoutMs) {
                for (i in hosts.indices) { val h = ch.receive(); if (h != null) { winner = h; break } }
            }
            jobs.forEach { it.cancel() }
            winner
        }
    }

    private fun infoOf(ip: String, port: Int): ReceiverInfo? {
        val c = openUrl(java.net.URL("http://$ip:$port/info"))
        c.connectTimeout = FIRST_REACHABLE_MS; c.readTimeout = FIRST_REACHABLE_MS
        return try {
            if (c.responseCode != 200) null else DeixisJson.decodeFromString(ReceiverInfo.serializer(), c.inputStream.readBytes().decodeToString())
        } finally { c.disconnect() }
    }

    private const val FIRST_REACHABLE_MS = 2_000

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
            val now = withContext(Dispatchers.IO) { runCatching { localNet()?.let { it.copy(others = otherNets(it)) } }.getOrNull() }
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

/** Адрес устройства в локальной сети и длина маски (24 — /24); [others] — остальные годные сети устройства (своя точка доступа, второй адаптер). */
data class LocalNet(val address: Inet4Address, val prefix: Int = 24, val others: List<LocalNet> = emptyList())

/** Адрес экрана: хост и порт. */
data class HostPort(val host: String, val port: Int)

/**
 * Окна автопереподключения для запомненных экранов: у каждого потерянного экрана своё окно поиска длиной [windowMs]. Экран вернулся —
 * его окно закрывается, пропал снова — открывается новое. Один экран, которого нет постоянно, не гасит окна остальных
 * (прежний общий признак после первого окна больше не менялся, и автопереподключение глохло).
 */
class LostWindows(private val windowMs: Long) {
    private val until = HashMap<String, Long>()

    /**
     * Обновляет окна по набору [lost] (запомненные экраны без связи) и возвращает момент, до которого поиск нужен; не больше [now] — не нужен.
     * Новый потерянный экран получает окно от [now]; у вернувшегося окно снимается.
     */
    @Synchronized
    fun update(lost: Set<String>, now: Long): Long {
        until.keys.retainAll(lost)
        for (id in lost) until.getOrPut(id) { now + windowMs }
        return until.values.maxOrNull() ?: 0L
    }
}
