package app.deixis.core

import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Вход администратора (Deixis Dev автора) на любое устройство Deixis без PIN. Доказательство — подпись ECDSA закрытым
 * ключом автора от имени отправителя и текущей минуты; проверяется открытым ключом, вшитым в программу ([License.PUBLIC_KEY]).
 * Самообъявленной строки «я Dev» недостаточно: без закрытого ключа подделать нельзя, а Dev-сборка публична.
 *
 * Два вида доказательства. `dev:<подпись>` — прежний (отправитель + минута): подпись, подслушанная у одного экрана, годится на любом
 * другом в течение трёх минут. `dev2:<nonce>:<подпись>` — подпись ещё и от кода экрана и случайного числа: на чужом экране не пройдёт,
 * а второй раз на этом же — не примут ([Replay]). Прежний вид принимается ради экранов и пультов старых версий; отправлять новый вид
 * можно только экрану не старее [NEW_FORMAT_FROM], а доказательство вообще — не старее [PROOF_FROM] ([proofFor] выбирает сам):
 * старый экран принял бы чужой вид за неверный PIN и потратил бы попытки. `PROTOCOL_VERSION` не меняется: доказательство едет в том же поле PIN.
 */
object DevAuth {
    const val PREFIX = "dev:"
    const val PREFIX2 = "dev2:"
    /** С этой версии экран понимает `dev:` (до неё любое доказательство — неверный PIN, и попытки тратятся). */
    const val PROOF_FROM = "0.10.59"
    /** С этой версии экран понимает `dev2:`. */
    const val NEW_FORMAT_FROM = "0.10.65"
    private const val WINDOW_MS = 60_000L
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    /** Доказательство для PIN-поля первого сообщения: `dev:<подпись>`; null — ключ не годится. */
    fun proof(privateKeyB64: String, sender: String, now: Long = System.currentTimeMillis()): String? = runCatching {
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(privateKeyB64.trim())))
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(data(sender, now / WINDOW_MS).toByteArray()); sign() }
        PREFIX + enc.encodeToString(sig)
    }.getOrNull()

    /** Закрытый ключ в виде одной строки Base64: убирает строки «-----BEGIN/END …-----» и все пробелы и переводы строк. */
    fun normalizeKey(raw: String): String =
        raw.lines().filterNot { it.trim().startsWith("-----") }.joinToString("").filterNot { it.isWhitespace() }

    /**
     * Проверка ключа при сохранении: он читается как закрытый ключ EC (PKCS#8) и подпись им сверяется открытым [publicKeyB64].
     * null — ключ годится; иначе причина для оператора («не ключ», «не ключ автора»).
     */
    fun keyError(privateKeyB64: String, publicKeyB64: String = License.PUBLIC_KEY): String? {
        if (privateKeyB64.isBlank()) return "Ключ пуст"
        val claim = proof(privateKeyB64, "проверка ключа") ?: return "Это не закрытый ключ: нужна одна строка Base64 (PKCS#8, EC)"
        return if (verify("проверка ключа", claim, publicKeyB64 = publicKeyB64)) null else "Ключ не от автора: его подпись не сходится с открытым ключом программы"
    }

    /** Одно доказательство (по подписи и nonce) принимается один раз за окно в три минуты. */
    class Replay {
        private val seen = LinkedHashMap<String, Long>()

        /** true — такого доказательства ещё не было (и теперь оно записано); false — повтор. */
        @Synchronized
        fun fresh(id: String, now: Long = System.currentTimeMillis()): Boolean {
            seen.entries.removeAll { it.value < now }
            if (seen.containsKey(id)) return false
            if (seen.size >= MAX_SEEN) seen.remove(seen.keys.first())
            seen[id] = now + 4 * WINDOW_MS
            return true
        }

        private companion object { const val MAX_SEEN = 256 }
    }

    /**
     * Какое доказательство отправить экрану версии [screenVersion] с кодом [screenId]; null — не отправлять вовсе (старый экран
     * посчитает его неверным PIN). Пустая или нераспознанная версия — осторожно: прежний вид. Сборка проверок (0.1.0) — новый.
     */
    fun proofFor(privateKeyB64: String, sender: String, screenId: String, screenVersion: String, now: Long = System.currentTimeMillis()): String? {
        val v = screenVersion.trim()
        if (v == DEV_BUILD_VERSION) return proof(privateKeyB64, sender, screenId, now)
        if (parseVersion(v) == null) return proof(privateKeyB64, sender, now)
        return when {
            compareVersions(v, PROOF_FROM) < 0 -> null
            compareVersions(v, NEW_FORMAT_FROM) < 0 -> proof(privateKeyB64, sender, now)
            else -> proof(privateKeyB64, sender, screenId, now)
        }
    }

    /** Новый вид: подпись от отправителя, [screenId] экрана, случайного числа и минуты. */
    fun proof(privateKeyB64: String, sender: String, screenId: String, now: Long = System.currentTimeMillis(), nonce: String = newNonce()): String? = runCatching {
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(privateKeyB64.trim())))
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(data2(sender, screenId, nonce, now / WINDOW_MS).toByteArray()); sign() }
        PREFIX2 + nonce + ":" + enc.encodeToString(sig)
    }.getOrNull()

    private fun newNonce(): String = enc.encodeToString(ByteArray(12).also(SecureRandom()::nextBytes))

    /** Верно ли доказательство (минута назад, эта, следующая). [screenId] — код этого экрана: для `dev2:` обязателен, иначе вид не принимается. [replay] — память повторов. */
    fun verify(
        sender: String,
        claim: String,
        now: Long = System.currentTimeMillis(),
        publicKeyB64: String = License.PUBLIC_KEY,
        screenId: String? = null,
        replay: Replay? = null,
    ): Boolean {
        val ok = when {
            claim.startsWith(PREFIX2) -> {
                val id = screenId?.takeIf { it.isNotEmpty() } ?: return false
                val rest = claim.removePrefix(PREFIX2)
                val nonce = rest.substringBefore(':', "")
                val sigPart = rest.substringAfter(':', "")
                nonce.isNotEmpty() && nonce.length <= 64 && check(publicKeyB64, sigPart, now) { m -> data2(sender, id, nonce, m) }
            }
            claim.startsWith(PREFIX) -> check(publicKeyB64, claim.removePrefix(PREFIX), now) { m -> data(sender, m) }
            else -> false
        }
        // Повтор тем же доказательством — отказ; записывается только настоящее (иначе чужой мусор вытеснил бы память).
        return ok && (replay == null || replay.fresh(claim, now))
    }

    private fun check(publicKeyB64: String, sigB64: String, now: Long, data: (Long) -> String): Boolean = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(publicKeyB64)))
        val sig = dec.decode(sigB64)
        val m = now / WINDOW_MS
        (-1L..1L).any { d ->
            Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(data(m + d).toByteArray()); verify(sig) }
        }
    }.getOrDefault(false)

    private fun data(sender: String, minute: Long) = "deixis-dev|$sender|$minute"
    private fun data2(sender: String, screenId: String, nonce: String, minute: Long) = "deixis-dev2|$sender|$screenId|$nonce|$minute"
}
