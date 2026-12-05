package app.deixis.core

import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LicenseTest {
    private val kp = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private val priv = Base64.getEncoder().encodeToString(kp.private.encoded)
    private val pub = Base64.getEncoder().encodeToString(kp.public.encoded)
    private val now = 1_800_000_000_000L
    private fun claims(edition: String = "education", exp: Long = now + 10 * License.DAY_MS) = LicenseClaims("L1", "Центр", edition, now, exp)

    @Test fun validLicense() {
        val t = License.issue(claims(), priv)
        val s = License.status("education", t, emptySet(), now, now, pub)
        assertTrue(s is LicenseStatus.Valid && s.daysLeft == 10)
    }

    @Test fun expiredRevokedAndWrongEdition() {
        val t = License.issue(claims(), priv)
        assertTrue(License.status("education", t, emptySet(), now, now + 11 * License.DAY_MS, pub) is LicenseStatus.Expired)
        assertTrue(License.status("education", t, setOf("L1"), now, now, pub) is LicenseStatus.Revoked)
        assertTrue(License.status("teacher", t, emptySet(), now, now, pub) is LicenseStatus.Invalid)
        assertTrue(License.status("teacher", License.issue(claims("all"), priv), emptySet(), now, now, pub).allowed)
    }

    @Test fun forgedOrDamagedCodeRejected() {
        val t = License.issue(claims(), priv)
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val forged = License.issue(claims(exp = now + 999 * License.DAY_MS), Base64.getEncoder().encodeToString(other.private.encoded))
        assertNull(License.parse(forged, pub))
        assertNull(License.parse(t.dropLast(4) + "AAAA", pub))
        assertNull(License.parse("мусор", pub))
        assertNotNull(License.parse(" " + t.chunked(20).joinToString("\n") + " ", pub))
    }

    @Test fun trialThenMissing() {
        assertEquals(14, (License.status("student", null, emptySet(), now, now, pub) as LicenseStatus.Trial).daysLeft)
        assertEquals(LicenseStatus.Missing, License.status("student", null, emptySet(), now, now + 15 * License.DAY_MS, pub))
    }

    @Test fun bundledPublicKeyIsValid() {
        assertNull(License.parse("DXL1.e30.AAAA"))
    }
}
