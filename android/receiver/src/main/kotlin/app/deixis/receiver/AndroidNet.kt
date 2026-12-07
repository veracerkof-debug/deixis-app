package app.deixis.receiver

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.deixis.core.AddressCandidate
import app.deixis.core.Discovery
import app.deixis.core.LocalNet
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import java.net.Inet4Address

/**
 * Сеть устройства по данным системы (ConnectivityManager), а не по маршруту на посторонний адрес: при мобильных данных
 * и VPN маршрут указывает на чужой интерфейс. Нужна пульту: поиск экранов, QR и ссылки раздачи берут адрес Wi-Fi или провода.
 * Точку доступа, которую раздаёт само устройство, система как «сеть» не показывает — её находит перебор интерфейсов в [Discovery.localNet].
 */
object AndroidNet {

    /** Адрес и маска активной Wi-Fi или проводной сети (без VPN); null — такой сети нет. Не бросает исключений. */
    fun localNet(context: Context): LocalNet? = try {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        if (cm == null) null else {
            @Suppress("DEPRECATION")
            val networks = (listOfNotNull(cm.activeNetwork) + cm.allNetworks).distinct()
            val candidates = networks.flatMap { n ->
                val caps = cm.getNetworkCapabilities(n)
                val local = caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                val lp = if (local) cm.getLinkProperties(n) else null
                lp?.linkAddresses.orEmpty().mapNotNull { la ->
                    (la.address as? Inet4Address)?.let { AddressCandidate(lp?.interfaceName.orEmpty(), it, false, la.prefixLength) }
                }
            }
            Discovery.pickLocalCandidate(candidates)?.let { LocalNet(it.address, if (it.prefix in 1..30) it.prefix else 24) }
        }
    } catch (e: Exception) { null }

    /** Подключает этот выбор адреса ко всему приложению (`Discovery.localAddress()` и поиск экранов). Один раз при запуске. */
    fun install(context: Context) {
        val app = context.applicationContext
        Discovery.netSource = { localNet(app) }
        // Пробы поиска идут через Wi-Fi или провод, даже если сетью по умолчанию система выбрала мобильные данные
        // (роутер в зале без интернета). Только для адресов из подсети такой сети: остальные — обычным путём.
        Discovery.socketBinder = { socket, host -> networkFor(app, host)?.bindSocket(socket) }
        Discovery.datagramBinder = { socket, from -> from?.hostAddress?.let { networkFor(app, it) }?.bindSocket(socket) }
        Discovery.urlOpener = { url -> networkFor(app, url.host)?.openConnection(url) }
    }

    private class Link(val network: Network, val address: Inet4Address, val prefix: Int)

    @Volatile private var linksAt = 0L
    @Volatile private var links: List<Link> = emptyList()

    /** Wi-Fi и проводные сети с их IPv4-адресами; обновляется раз в 3 с — проб тысячи, а вызов системы стоит дорого. */
    private fun readLinks(context: Context): List<Link> {
        val now = System.currentTimeMillis()
        if (now - linksAt < LINKS_TTL_MS) return links
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val fresh = runCatching {
            @Suppress("DEPRECATION")
            cm?.allNetworks.orEmpty().flatMap { n ->
                val caps = cm?.getNetworkCapabilities(n)
                val ok = caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                if (!ok) emptyList() else cm?.getLinkProperties(n)?.linkAddresses.orEmpty().mapNotNull { la ->
                    (la.address as? Inet4Address)?.let { Link(n, it, la.prefixLength) }
                }
            }
        }.getOrDefault(emptyList())
        links = fresh
        linksAt = now
        return fresh
    }

    /** Сеть системы, в подсети которой лежит [host] (IPv4); null — такой нет, привязывать нечего. */
    private fun networkFor(context: Context, host: String): Network? {
        if (!IPV4.matches(host)) return null
        val target = runCatching { java.net.InetAddress.getByName(host) as? Inet4Address }.getOrNull() ?: return null
        return readLinks(context).firstOrNull { Discovery.sameSubnet(target, it.address, it.prefix) }?.network
    }

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private const val LINKS_TTL_MS = 3_000L

    /**
     * События сети: Wi-Fi или провод появились, сменились, пропали. Подписка живёт, пока поток собирается. Сами события
     * только повод перечитать адрес ([Discovery.netFlow]): их приходит несколько подряд, а прошивки бывают и совсем без них.
     */
    fun kicks(context: Context): Flow<Unit> = callbackFlow {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) { trySend(Unit) }
            override fun onLost(network: Network) { trySend(Unit) }
        }
        // Сеть без выхода в интернет (роутер в зале без провайдера) тоже годится.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val registered = runCatching { cm?.registerNetworkCallback(request, callback) }.isSuccess
        awaitClose { if (registered) runCatching { cm?.unregisterNetworkCallback(callback) } }
    }.conflate()
}
