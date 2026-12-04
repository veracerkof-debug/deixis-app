package app.deixis.core.sync

import app.deixis.core.Discovery
import app.deixis.core.PROTOCOL_VERSION
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener

/** Отдельный тип службы: у сервера синхронизации свой порт, он не путается с приёмником экрана (`_deixis._tcp`). */
const val SYNC_SERVICE_TYPE = "_deixissync._tcp.local."

/** Устройство с включённой синхронизацией, найденное в сети. Ключ экосистемы по сети не объявляется. */
data class FoundSyncPeer(val id: String, val name: String, val host: String, val port: Int)

/** Поиск и объявление серверов синхронизации через mDNS. На Android нужен `MulticastLock`, как у [Discovery]. */
object SyncDiscovery {
    fun advertise(deviceId: String, name: String, port: Int, address: InetAddress? = Discovery.localAddress()): AutoCloseable {
        val jmdns = JmDNS.create(address)
        jmdns.registerService(ServiceInfo.create(SYNC_SERVICE_TYPE, name, port, 0, 0, mapOf("id" to deviceId, "v" to PROTOCOL_VERSION.toString())))
        app.deixis.diag.Log.i("sync", "синхронизация объявлена в сети (mDNS): «$name», порт $port")
        return AutoCloseable {
            jmdns.unregisterAllServices()
            jmdns.close()
        }
    }

    /** Поток найденных устройств; при каждом изменении приходит полный список. */
    fun browse(address: InetAddress? = Discovery.localAddress()): Flow<List<FoundSyncPeer>> = callbackFlow {
        val jmdns = JmDNS.create(address)
        val found = LinkedHashMap<String, FoundSyncPeer>()
        val listener = object : ServiceListener {
            override fun serviceAdded(event: ServiceEvent) {
                jmdns.requestServiceInfo(event.type, event.name, 1_000)
            }

            override fun serviceRemoved(event: ServiceEvent) {
                synchronized(found) {
                    found.remove(event.name)
                    trySend(found.values.toList())
                }
            }

            override fun serviceResolved(event: ServiceEvent) {
                val info = event.info
                val host = info.inet4Addresses.firstOrNull()?.hostAddress ?: info.hostAddresses.firstOrNull() ?: return
                val peer = FoundSyncPeer(info.getPropertyString("id") ?: event.name, info.name, host, info.port)
                synchronized(found) {
                    found[event.name] = peer
                    trySend(found.values.toList())
                }
            }
        }
        jmdns.addServiceListener(SYNC_SERVICE_TYPE, listener)
        awaitClose {
            jmdns.removeServiceListener(SYNC_SERVICE_TYPE, listener)
            jmdns.close()
        }
    }
}
