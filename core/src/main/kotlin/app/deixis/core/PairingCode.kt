package app.deixis.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Адрес для QR-кода на экране приёмника. Это обычная веб-ссылка на пульт в браузере: камера любого телефона,
 * включая iPhone, откроет её сразу. Приложение Deixis понимает и её, и прежнюю ссылку deixis://.
 */
data class PairingCode(
    val host: String, val port: Int, val pin: String, val id: String, val name: String,
    /** Шифрованный вход экрана и отпечаток его сертификата: приложение сразу знает, кому верить. */
    val tlsPort: Int = 0, val fingerprint: String = "",
    /**
     * Остальные IPv4-адреса экрана (второй интерфейс, своя точка доступа), тот же порт. Основной адрес — [host]: старые версии
     * приложения читают только его и пропускают параметр `a`. Новый пульт пробует все адреса сразу ([hosts]).
     */
    val alt: List<String> = emptyList(),
) {

    private fun tlsQuery() = (if (tlsPort > 0 && fingerprint.isNotEmpty()) "&tp=$tlsPort&fp=$fingerprint" else "") +
        (if (alt.isNotEmpty()) "&a=" + alt.joinToString(",") else "")

    /** Все адреса экрана: основной первым. */
    fun hosts(): List<String> = (listOf(host) + alt).distinct()

    fun toUri(): String = "http://$host:$port/remote?pin=$pin&id=${enc(id)}&name=${enc(name)}${tlsQuery()}"

    /** Ссылка для приложения Deixis (кнопка «Открыть в приложении» на веб-пульте). */
    fun toAppUri(): String = "deixis://$host:$port?pin=$pin&id=${enc(id)}&name=${enc(name)}${tlsQuery()}"

    companion object {
        fun parse(uri: String): PairingCode? = try {
            val u = URI(uri)
            val web = (u.scheme == "http" || u.scheme == "https") && u.path == "/remote"
            if ((u.scheme != "deixis" && !web) || u.host == null || u.port <= 0) null
            else {
                val q = u.rawQuery.orEmpty().split('&').mapNotNull {
                    val i = it.indexOf('=')
                    if (i <= 0) null else it.substring(0, i) to URLDecoder.decode(it.substring(i + 1), "UTF-8")
                }.toMap()
                val pin = q["pin"]
                if (pin == null || !pin.matches(Regex("\\d{4}|\\d{${Pairing.ADMIN_CODE_LENGTH}}|\\d{${Pairing.GUEST_CODE_LENGTH}}"))) null
                else PairingCode(
                    u.host, u.port, pin, q["id"].orEmpty(), q["name"].orEmpty(),
                    q["tp"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 0,
                    q["fp"]?.takeIf { FP.matches(it) }.orEmpty(),
                    q["a"].orEmpty().split(',').map { it.trim() }.filter { IPV4.matches(it) && it != u.host }.distinct().take(MAX_ALT),
                )
            }
        } catch (e: Exception) {
            null
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private val FP = Regex("^[A-Za-z0-9_-]{43}$")
        private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
        /** Больше адресов в QR не нужно: он растёт, а камера читает хуже. */
        const val MAX_ALT = 5
    }
}

/** Матрица QR-кода: true — тёмный модуль. Рисует её каждая платформа сама. */
fun qrMatrix(text: String): Array<BooleanArray> {
    val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0, EncodeHintType.CHARACTER_SET to "UTF-8")
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    return Array(m.height) { y -> BooleanArray(m.width) { x -> m.get(x, y) } }
}
