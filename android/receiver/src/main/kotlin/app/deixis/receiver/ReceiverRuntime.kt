package app.deixis.receiver

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import app.deixis.core.AddressCandidate
import app.deixis.core.Discovery
import app.deixis.core.FileStore
import app.deixis.core.FileTokenStore
import app.deixis.core.PageRenderer
import app.deixis.core.loadViewKey
import app.deixis.core.logExtra
import app.deixis.core.Pairing
import app.deixis.core.PairingCode
import app.deixis.core.ReceiverCore
import app.deixis.core.ReceiverInfo
import app.deixis.core.TlsIdentity
import app.deixis.core.ReceiverServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Приёмник на Android: ядро, сервер и объявление в сети. Его используют Deixis TV
 * и телефон для вывода по кабелю (тогда [loopbackOnly] = true и в сети он не виден).
 */
class ReceiverRuntime(
    context: Context,
    name: String,
    platform: String,
    dataDir: File,
    private val port: Int = ReceiverServer.DEFAULT_PORT,
    private val loopbackOnly: Boolean = false,
    /** Размер экрана вывода, если это не экран самого устройства (кабель, Миракаст). */
    screen: Pair<Int, Int>? = null,
) {
    private val appContext = context.applicationContext
    /** Ключ экрана для шифрованного входа пультов; у приёмника этого же телефона по кабелю шифрование не нужно. */
    private val tlsId: TlsIdentity? = if (loopbackOnly) null else runCatching { TlsIdentity.loadOrCreate(File(dataDir, "tls"), name) }.getOrNull()
    val core: ReceiverCore
    @Volatile private var server: ReceiverServer

    private val _pin: MutableStateFlow<String>
    val pin: StateFlow<String>

    private val _address = MutableStateFlow<String?>(null)
    /** Адрес в локальной сети для экрана ожидания; null, если сети нет. */
    val address: StateFlow<String?> = _address.asStateFlow()

    private val _diag = MutableStateFlow("")
    /** Строка состояния сервера для экрана ожидания: слушает ли порт и приходили ли запросы по сети. */
    val diag: StateFlow<String> = _diag.asStateFlow()

    var actualPort: Int = 0
        private set

    private var advertisement: AutoCloseable? = null
    private var advertised: InetAddress? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private val connectivity: ConnectivityManager? = appContext.getSystemService(ConnectivityManager::class.java)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var wifiLock: WifiManager.WifiLock? = null
    // Свой поток: JmDNS открывается и закрывается долго, поток событий сети занимать нельзя.
    private val net = Executors.newSingleThreadScheduledExecutor { Thread(it, "deixis-net").apply { isDaemon = true } }
    @Volatile private var stopped = false

    init {
        dataDir.mkdirs()
        val idFile = File(dataDir, "id")
        val id = idFile.takeIf { it.isFile }?.readText()?.trim() ?: UUID.randomUUID().toString().also { idFile.writeText(it) }
        val metrics = appContext.resources.displayMetrics
        // Презентации PPTX и документы DOCX экран переводит сам (встроенный перевод), без компьютера.
        val (w, h) = screen ?: (metrics.widthPixels to metrics.heightPixels)
        val info = ReceiverInfo(id, name, platform, ApkUpdates.currentVersion(appContext), w, h, convert = true, documents = true)
        val pairing = Pairing(FileTokenStore(File(dataDir, "tokens.json")), policyFile = File(dataDir, "access.json"))
        core = ReceiverCore(info, FileStore(File(dataDir, "files"), limitBytes = cacheLimit(dataDir)), pairing, loadViewKey(File(dataDir, "view-key")))
        _pin = MutableStateFlow(pairing.pin)
        pin = _pin.asStateFlow()
        pairing.onPinChanged = { _pin.value = it }
        server = ReceiverServer(core, port, if (loopbackOnly) "127.0.0.1" else "0.0.0.0", tls = tlsId)
        core.pageRenderer = PageRenderer { file, page, width ->
            val bmp = renderPdfPage(file, page, width, width * 4)
            // Страница — из общей памяти страниц PDF (её же показывает зал): не освобождается здесь.
            java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        // Страница учебника — картинкой для зрителей в браузере (экран зала рисует её сам, BookCanvas).
        app.deixis.core.BookImages.renderer = app.deixis.core.BookRenderer { book, width -> BookBitmap.png(appContext, book, width) }
        // Для веб-пульта (iPhone): модули Библии хранятся на ТВ, страницы PDF считаются здесь.
        core.bible = app.deixis.core.BibleStore(File(dataDir, "bible")) { AndroidSql(it) }
        core.conversions = app.deixis.core.Conversions(core, PptxPdf.converter(appContext), File(dataDir, "convert"))
        // AirPlay — в сборках с GitHub и F-Droid; в сборке для Google Play его нет (DECISIONS.md, NOTICE).
        if (BuildConfig.AIRPLAY && !loopbackOnly) core.airPlay = app.deixis.core.airplay.AirPlayHost(core, dataDir, { advertised }, MediaCodecAac.factory)
        core.pairingUri = ::pairingUri
        if (!loopbackOnly) AndroidAudioOut(appContext, File(dataDir, "audio-out.txt")).also { core.audioOut = it; ScreenSoundRoute.current = it }
        core.pairingAppUri = ::pairingAppUri
        // Журнал экрана — в файл; диагностика экрана — общие проверки и Android (Wi-Fi, проигрыватель, экран).
        app.deixis.diag.Log.toFile(dataDir)
        app.deixis.diag.Log.catchUncaught()
        app.deixis.diag.Log.started("Deixis ${core.info.platform}", core.info.appVersion)
        app.deixis.diag.Log.startMonitor { core.logExtra() }
        core.diagChecks = {
            app.deixis.diag.Checks.common(dataDir) +
                listOf(AndroidChecks.device(), AndroidChecks.wifi(appContext), AndroidChecks.screen(appContext), AndroidChecks.player(appContext))
        }
        core.pageCounter = { f -> PdfPages.count(f) }
    }

    suspend fun start() = withContext(Dispatchers.IO) {
        actualPort = try {
            server.start()
        } catch (e: java.net.BindException) {
            // Порт занят (на ТВ стоят и Deixis TV, и универсальный Deixis): экран берёт свободный порт —
            // адрес в QR и в объявлении по сети всё равно берётся из фактического порта.
            if (port == 0) throw e
            runCatching { server.stop() }
            server = ReceiverServer(core, 0, if (loopbackOnly) "127.0.0.1" else "0.0.0.0", tls = tlsId, tlsPort = 0)
            server.start()
        }
        if (loopbackOnly) return@withContext
        holdWifi()
        refresh()
        // Проектор мог запуститься раньше, чем подключился Wi-Fi, а роутер — сменить адрес: следим за сетью.
        watchNetwork()
    }

    /**
     * Wi-Fi без сна, пока работает экран: приставки и проекторы иначе усыпляют радио между пакетами,
     * пульт теряет связь, а передача файла рвётся на середине.
     */
    private fun holdWifi() {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        @Suppress("DEPRECATION")
        val mode = if (android.os.Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = runCatching { wifi.createWifiLock(mode, "deixis-screen").apply { setReferenceCounted(false); acquire() } }.getOrNull()
    }

    private fun watchNetwork() {
        val cm = connectivity
        if (cm != null) {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = scheduleRefresh()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = scheduleRefresh()
                override fun onLost(network: Network) = scheduleRefresh()
            }
            // Сеть без выхода в интернет (роутер в зале без провайдера) тоже годится.
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching { cm.registerNetworkCallback(request, callback) }.onSuccess { networkCallback = callback }
        }
        // Запас на прошивки, где события сети не приходят, и на раздачу Wi-Fi с самого приёмника.
        runCatching { net.scheduleWithFixedDelay(Runnable { runCatching { refresh() } }, 15, 15, TimeUnit.SECONDS) }
    }

    private fun scheduleRefresh() {
        runCatching { net.schedule(Runnable { runCatching { refresh() } }, 300, TimeUnit.MILLISECONDS) }
    }

    /**
     * Сервер экрана обязан слушать свой порт: на проекторе он мог пропасть (сбой, система сняла сокет), а экран при этом
     * показывает адрес и PIN, и телефон получает «соединение отклонено». Порт закрыт — сервер поднимается заново.
     */
    private var deadChecks = 0

    private fun ensureListening() {
        if (loopbackOnly || actualPort == 0) return
        val alive = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", actualPort), 2_000); true } }.getOrDefault(false)
        val lan = currentAddress()?.let { a -> runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(a, actualPort), 700); true } }.getOrDefault(false) }
        _diag.value = if (!alive) "порт закрыт" else "порт открыт${when (lan) { true -> " и по адресу сети"; false -> ", но не по адресу сети"; null -> "" }} · входов ${core.inbound.get()}"
        if (alive) { deadChecks = 0; return }
        // Одна неудачная проверка — не повод перезапускать сервер: перезапуск рвёт все связи, а телефон в спящем режиме или без сети
        // отвечает не сразу (в журнале автора сервер перезапускался десятки раз без причины). Перезапуск — после трёх подряд (≈45 с)
        // и только при живой сети.
        if (currentAddress() == null) return
        if (++deadChecks < 3) { app.deixis.diag.Log.w("net", "Порт $actualPort не отвечает ($deadChecks из 3)"); return }
        deadChecks = 0
        app.deixis.diag.Log.w("net", "Порт $actualPort не отвечает три проверки подряд: сервер экрана перезапускается")
        runCatching {
            runCatching { server.stop() }
            server = ReceiverServer(core, port, "0.0.0.0", tls = tlsId)
            actualPort = runBlocking { server.start() }
            // Адрес в объявлении и QR берётся из фактического порта: объявляем заново.
            advertised = null
        }.onFailure { app.deixis.diag.Log.w("net", "Сервер экрана не перезапустился: ${it.message}") }
    }

    /** Сверяет адрес с текущей сетью; при смене переобъявляет приёмник, без сети — снимает объявление. */
    @Synchronized
    private fun refresh() {
        if (stopped) return
        ensureListening()
        val addr = currentAddress()
        _address.value = addr?.hostAddress?.let { "$it:$actualPort" }
        if (addr == advertised && (addr == null || advertisement != null)) return
        runCatching { advertisement?.close() }
        advertisement = null
        advertised = addr
        runCatching { multicastLock?.release() }
        if (addr == null) return
        // Без этой блокировки Android отбрасывает групповые пакеты, и телефон не найдёт приёмник.
        val lock = multicastLock ?: (appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
            ?.createMulticastLock("deixis")?.apply { setReferenceCounted(false) }?.also { multicastLock = it }
        runCatching { lock?.acquire() }
        advertisement = runCatching { Discovery.advertise(core.publicInfo(), actualPort, addr) }.getOrNull()
        // AirPlay объявляет себя на новом адресе: iPhone найдёт экран и после смены сети.
        core.airPlay?.let { ap -> ap.close(); ap.start() }
    }

    /** Адрес из ConnectivityManager (Wi-Fi или провод, без VPN), иначе — перебор интерфейсов. */
    private fun currentAddress(): InetAddress? = runCatching {
        val cm = connectivity ?: return@runCatching null
        @Suppress("DEPRECATION")
        val networks = (listOfNotNull(cm.activeNetwork) + cm.allNetworks).distinct()
        val candidates = networks.flatMap { n ->
            val caps = cm.getNetworkCapabilities(n)
            val local = caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            val lp = if (local) cm.getLinkProperties(n) else null
            lp?.linkAddresses.orEmpty().mapNotNull { it.address as? Inet4Address }.map { AddressCandidate(lp?.interfaceName.orEmpty(), it) }
        }
        Discovery.pickLocalAddress(candidates)
    }.getOrNull() ?: Discovery.localAddress()

    fun pairingUri(): String? {
        val addr = _address.value ?: return null
        return PairingCode(addr.substringBefore(':'), actualPort, _pin.value, core.info.id, core.info.name, core.tls?.port ?: 0, core.tls?.fingerprint.orEmpty()).toUri()
    }

    /** Ссылка для приложения Deixis (`deixis://…`): QR «для приложения» на заставке подключения. */
    fun pairingAppUri(): String? {
        val addr = _address.value ?: return null
        return PairingCode(addr.substringBefore(':'), actualPort, _pin.value, core.info.id, core.info.name, core.tls?.port ?: 0, core.tls?.fingerprint.orEmpty()).toAppUri()
    }

    fun stop() {
        stopped = true
        networkCallback?.let { cb -> runCatching { connectivity?.unregisterNetworkCallback(cb) } }
        networkCallback = null
        net.shutdownNow()
        synchronized(this) {
            runCatching { advertisement?.close() }
            advertisement = null
            advertised = null
            runCatching { multicastLock?.release() }
        }
        runCatching { wifiLock?.release() }
        wifiLock = null
        runCatching { core.airPlay?.close() }
        runCatching { server.stop() }
    }

    private fun cacheLimit(dir: File): Long {
        // Не больше 10 ГБ и не больше половины свободного места.
        val free = dir.usableSpace
        return minOf(10L * 1024 * 1024 * 1024, free / 2).coerceAtLeast(256L * 1024 * 1024)
    }
}

