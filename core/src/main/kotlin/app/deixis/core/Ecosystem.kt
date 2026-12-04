package app.deixis.core

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Общий ключ «моих устройств»: человек задаёт его один раз в настройках каждого своего устройства. Устройство с таким же
 * ключом входит в экран без PIN. Сам ключ по сети не ходит: уходит доказательство HMAC от имени и текущей минуты;
 * экран принимает минуту назад, эту и следующую. Это для домашней и рабочей сети оператора; чужой ключ не угадать.
 */
object Ecosystem {
    const val PREFIX = "eco:"
    private const val WINDOW_MS = 60_000L

    /** Доказательство для PIN-поля первого сообщения: `eco:<hex>`. */
    fun proof(key: String, sender: String, now: Long = System.currentTimeMillis()): String = PREFIX + mac(key, sender, now / WINDOW_MS)

    /** Верно ли доказательство ключом экрана (минута назад, эта, следующая). */
    fun verify(key: String, sender: String, claim: String, now: Long = System.currentTimeMillis()): Boolean {
        if (!claim.startsWith(PREFIX)) return false
        val m = now / WINDOW_MS
        return (-1L..1L).any { MessageDigest.isEqual(mac(key, sender, m + it).toByteArray(), claim.removePrefix(PREFIX).toByteArray()) }
    }

    /** Новый ключ: читаемый, 16 знаков без похожих (0/O, 1/I). */
    fun newKey(random: java.security.SecureRandom = java.security.SecureRandom()): String {
        val a = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        return (1..16).map { a[random.nextInt(a.length)] }.chunked(4).joinToString("-") { it.joinToString("") }
    }

    fun valid(key: String) = key.length in 8..64

    private fun mac(key: String, sender: String, minute: Long): String {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
        return m.doFinal("$sender|$minute".toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
