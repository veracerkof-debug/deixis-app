package app.deixis.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/** Ответ экрана на широковещательный запрос: тот же набор, что в mDNS и `/info`, одним пакетом. */
@Serializable
data class BeaconReply(
    val id: String,
    val name: String,
    val platform: String = "",
    /** Порт веб-входа экрана (47820 или запасной). */
    val port: Int,
    /** Шифрованный вход и отпечаток сертификата (как в `/info`): по ним пульт сверяет, что отвечает тот самый экран. */
    val tp: Int = 0,
    val fp: String = "",
    val v: Int = PROTOCOL_VERSION,
)

/**
 * UDP-отклик экрана на постоянном порту [PORT]. Пульт шлёт один короткий пакет «кто тут?» (в широковещательный адрес своей сети
 * и по запомненным адресам), каждый экран отвечает пакетом [BeaconReply] — одно-два движения вместо 254–1022 TCP-соединений
 * при опросе подсети. Отвечает любой экран, у которого сервер уже поднят; ответ — открытые сведения (те же, что в `GET /info` и mDNS),
 * секретов и PIN в нём нет. Старые экраны не отвечают — для них остаётся TCP-опрос порта ([Discovery.scanSubnet]).
 */
object Beacon {
    /** Постоянный UDP-порт отклика (TCP 47820 — веб-вход, 47821 — шифрованный). */
    const val PORT = 47822

    private val REQUEST = "DEIXIS?1".toByteArray()
    private const val MAX_NAME = 80
    /** Не отвечать чаще, чем столько раз в секунду (защита от потока запросов из сети). */
    private const val MAX_PER_SECOND = 100

    /** Запущенный отклик; [port] — порт, на котором он слушает (важно, когда запрошен 0). */
    class Server internal constructor(private val socket: DatagramSocket) : AutoCloseable {
        val port: Int get() = socket.localPort
        override fun close() { runCatching { socket.close() } }
    }

    /**
     * Запускает отклик: [reply] вызывается на каждый запрос, null — «пока отвечать нечем». Бросает исключение, если порт занят
     * (вторая копия на этом компьютере): вызывающий ловит его и работает без отклика, поиск идёт по mDNS и TCP.
     */
    fun serve(port: Int = PORT, reply: () -> BeaconReply?): Server {
        val socket = DatagramSocket(null as java.net.SocketAddress?).apply { bind(InetSocketAddress(port)) }
        val server = Server(socket)
        Thread({
            val buf = ByteArray(64)
            var windowStart = 0L
            var inWindow = 0
            while (!socket.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                try { socket.receive(p) } catch (e: Exception) { if (socket.isClosed) break else continue }
                if (p.length != REQUEST.size || !buf.copyOf(p.length).contentEquals(REQUEST)) continue
                val now = System.currentTimeMillis()
                if (now - windowStart >= 1_000) { windowStart = now; inWindow = 0 }
                if (++inWindow > MAX_PER_SECOND) continue
                runCatching {
                    val r = reply() ?: return@runCatching
                    val bytes = DeixisJson.encodeToString(BeaconReply.serializer(), r.copy(name = r.name.take(MAX_NAME))).toByteArray()
                    socket.send(DatagramPacket(bytes, bytes.size, p.socketAddress))
                }
            }
        }, "deixis-beacon").apply { isDaemon = true; start() }
        return server
    }

    /** Ответ [BeaconReply] из пакета; не наш пакет — null. */
    fun parse(data: ByteArray, length: Int): BeaconReply? = runCatching {
        DeixisJson.decodeFromString(BeaconReply.serializer(), String(data, 0, length, Charsets.UTF_8)).takeIf { it.id.isNotEmpty() && it.port in 1..65535 }
    }.getOrNull()

    /** Широковещательный адрес подсети [net]: `192.168.1.255` для /24. */
    fun broadcastOf(net: LocalNet): InetAddress {
        val b = net.address.address
        val ip = ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
        val p = if (net.prefix in 1..30) net.prefix else 24
        val x = ip or (-1 shl (32 - p)).inv()
        return InetAddress.getByAddress(byteArrayOf((x ushr 24).toByte(), (x ushr 16).toByte(), (x ushr 8).toByte(), x.toByte()))
    }

    /**
     * Спрашивает экраны: пакет «кто тут?» уходит на каждый адрес из [targets] и ещё раз через [RESEND_MS]; ждёт ответы [waitMs].
     * [from] — свой адрес сети: сокет привязывается к нему, чтобы широковещание ушло именно в эту сеть (у компьютера их может быть
     * несколько). Адрес в результате — отправителя ответа (свежий), порт — из ответа. Сбой отправки по одному адресу не мешает остальным.
     */
    suspend fun probe(targets: List<InetAddress>, from: InetAddress? = null, port: Int = PORT, waitMs: Long = 450): List<FoundReceiver> =
        withContext(Dispatchers.IO) {
            if (targets.isEmpty()) return@withContext emptyList()
            val socket = runCatching {
                DatagramSocket(null as java.net.SocketAddress?).apply { broadcast = true; bind(InetSocketAddress(from, 0)) }
            }.getOrElse { runCatching { DatagramSocket().apply { broadcast = true } }.getOrNull() } ?: return@withContext emptyList()
            socket.use { s ->
                Discovery.datagramBinder?.let { b -> runCatching { b(s, from) } }
                fun send() = targets.forEach { t -> runCatching { s.send(DatagramPacket(REQUEST, REQUEST.size, t, port)) } }
                send()
                val end = System.currentTimeMillis() + waitMs
                var resent = false
                val out = LinkedHashMap<String, FoundReceiver>()
                val buf = ByteArray(1500)
                while (true) {
                    val left = end - System.currentTimeMillis()
                    if (left <= 0) break
                    if (!resent && left < waitMs - RESEND_MS) { resent = true; send() }
                    s.soTimeout = minOf(left, 100L).toInt().coerceAtLeast(1)
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (e: SocketTimeoutException) { continue } catch (e: Exception) { break }
                    val r = parse(buf, p.length) ?: continue
                    val host = (p.address as? Inet4Address)?.hostAddress ?: continue
                    out[r.id] = FoundReceiver(r.id, r.name, host, r.port, r.platform)
                }
                out.values.toList()
            }
        }

    private const val RESEND_MS = 150L
}
