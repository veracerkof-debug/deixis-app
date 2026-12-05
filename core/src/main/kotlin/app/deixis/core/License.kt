package app.deixis.core

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlinx.serialization.Serializable

/**
 * Лицензия версий Education, Teacher и Student: подписанный автором код со сроком. Проверяется без сети
 * (подпись ECDSA P-256, открытый ключ вшит в программу), ничего не отправляет и не собирает.
 * Закрытый ключ — только у автора (Deixis Dev выдаёт коды). Формат: `DXL1.<данные>.<подпись>` (base64url).
 */
@Serializable
data class LicenseClaims(
    /** Номер лицензии: по нему её можно отозвать. */
    val id: String,
    /** Кому выдана (учебный центр). */
    val org: String,
    /** Для каких версий: "education", "teacher", "student" или "all". */
    val edition: String,
    /** Выдана, мс с 1970. */
    val issued: Long,
    /** Действует до, мс с 1970. */
    val expires: Long,
)

sealed interface LicenseStatus {
    /** Лицензия действует; [daysLeft] — сколько дней осталось (округление вверх). */
    data class Valid(val claims: LicenseClaims, val daysLeft: Int) : LicenseStatus
    /** Пробный срок: лицензии ещё нет. */
    data class Trial(val daysLeft: Int) : LicenseStatus
    data class Expired(val claims: LicenseClaims) : LicenseStatus
    data class Revoked(val claims: LicenseClaims) : LicenseStatus
    /** Лицензии нет и пробный срок вышел. */
    data object Missing : LicenseStatus
    /** Код повреждён, не той версии или подпись не сходится. */
    data class Invalid(val reason: String) : LicenseStatus

    /** Можно ли пользоваться программой. */
    val allowed: Boolean get() = this is Valid || this is Trial
}

object License {
    /** Открытый ключ автора (X.509, base64). */
    const val PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEYyx4WhUJiAFpLgqJaX4L/sopLVMHxB6gLXwedbYxP87vhCUnluCBdDCAFWY20aaJgS4l1EwBhVZtygaFzmTyjw=="
    const val PREFIX = "DXL1."
    const val DAY_MS = 24L * 3600 * 1000
    /** Пробный срок после первого запуска без лицензии. */
    const val TRIAL_DAYS = 14

    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    /** Подписать [claims] закрытым ключом [privateKeyB64] (PKCS#8, base64). */
    fun issue(claims: LicenseClaims, privateKeyB64: String): String {
        val data = enc.encodeToString(DeixisJson.encodeToString(LicenseClaims.serializer(), claims).toByteArray())
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(privateKeyB64.trim())))
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(data.toByteArray()); sign() }
        return "$PREFIX$data.${enc.encodeToString(sig)}"
    }

    /** Разобрать и проверить подпись; null — код не настоящий. Срок здесь не проверяется. */
    fun parse(token: String, publicKeyB64: String = PUBLIC_KEY): LicenseClaims? = runCatching {
        val t = token.filter { !it.isWhitespace() }
        require(t.startsWith(PREFIX))
        val (data, sig) = t.removePrefix(PREFIX).split('.').also { require(it.size == 2) }
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(publicKeyB64)))
        val ok = Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(data.toByteArray()); verify(dec.decode(sig)) }
        require(ok)
        DeixisJson.decodeFromString(LicenseClaims.serializer(), String(dec.decode(data)))
    }.getOrNull()

    /**
     * Состояние лицензии. [editionId] — версия программы ("education"…); [token] — сохранённый код или null;
     * [revoked] — отозванные номера; [firstRun] — когда программа запущена впервые (для пробного срока).
     */
    fun status(
        editionId: String, token: String?, revoked: Set<String>, firstRun: Long, now: Long,
        publicKeyB64: String = PUBLIC_KEY,
    ): LicenseStatus {
        if (!token.isNullOrBlank()) {
            val c = parse(token, publicKeyB64) ?: return LicenseStatus.Invalid("Код не настоящий или повреждён")
            if (c.edition != "all" && c.edition != editionId) return LicenseStatus.Invalid("Код выдан для другой версии")
            if (c.id in revoked) return LicenseStatus.Revoked(c)
            if (now >= c.expires) return LicenseStatus.Expired(c)
            return LicenseStatus.Valid(c, ((c.expires - now + DAY_MS - 1) / DAY_MS).toInt())
        }
        val left = firstRun + TRIAL_DAYS * DAY_MS - now
        return if (left > 0) LicenseStatus.Trial(((left + DAY_MS - 1) / DAY_MS).toInt()) else LicenseStatus.Missing
    }

    /** Версии, которым нужна лицензия. */
    fun required(editionId: String): Boolean = editionId == "education" || editionId == "teacher" || editionId == "student"
}
