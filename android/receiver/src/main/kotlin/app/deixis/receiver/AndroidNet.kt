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
    }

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
