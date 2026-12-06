package app.deixis.core

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Вход администратора (Deixis Dev автора) на любое устройство Deixis без PIN. Доказательство — подпись ECDSA закрытым
 * ключом автора от имени отправителя и текущей минуты; проверяется открытым ключом, вшитым в программу ([License.PUBLIC_KEY]).
 * Самообъявленной строки «я Dev» недостаточно: без закрытого ключа подделать нельзя, а Dev-сборка публична.
 */
object DevAuth {
    const val PREFIX = "dev:"
    private const val WINDOW_MS = 60_000L
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    /** Доказательство для PIN-поля первого сообщения: `dev:<подпись>`; null — ключ не годится. */
    fun proof(privateKeyB64: String, sender: String, now: Long = System.currentTimeMillis()): String? = runCatching {
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(privateKeyB64.trim())))
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(data(sender, now / WINDOW_MS).toByteArray()); sign() }
        PREFIX + enc.encodeToString(sig)
    }.getOrNull()

    /** Верно ли доказательство (минута назад, эта, следующая). */
    fun verify(sender: String, claim: String, now: Long = System.currentTimeMillis(), publicKeyB64: String = License.PUBLIC_KEY): Boolean {
        if (!claim.startsWith(PREFIX)) return false
        return runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(publicKeyB64)))
            val sig = dec.decode(claim.removePrefix(PREFIX))
            val m = now / WINDOW_MS
            (-1L..1L).any { d ->
                Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(data(sender, m + d).toByteArray()); verify(sig) }
            }
        }.getOrDefault(false)
    }

    private fun data(sender: String, minute: Long) = "deixis-dev|$sender|$minute"
}
