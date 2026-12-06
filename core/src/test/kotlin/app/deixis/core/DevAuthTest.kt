package app.deixis.core

import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DevAuthTest {
    private val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val priv = Base64.getEncoder().encodeToString(kp.private.encoded)
    private val pub = Base64.getEncoder().encodeToString(kp.public.encoded)

    @Test fun validProofPasses() {
        val p = assertNotNull(DevAuth.proof(priv, "Алексей", 1_000_000))
        assertTrue(DevAuth.verify("Алексей", p, 1_000_000, pub))
        assertTrue(DevAuth.verify("Алексей", p, 1_000_000 + 60_000, pub))
    }

    @Test fun wrongSenderOrLateOrOtherKeyFails() {
        val p = assertNotNull(DevAuth.proof(priv, "Алексей", 1_000_000))
        assertFalse(DevAuth.verify("Другой", p, 1_000_000, pub))
        assertFalse(DevAuth.verify("Алексей", p, 1_000_000 + 10 * 60_000, pub))
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        assertFalse(DevAuth.verify("Алексей", p, 1_000_000, Base64.getEncoder().encodeToString(other.public.encoded)))
        assertFalse(DevAuth.verify("Алексей", "dev:мусор", 1_000_000, pub))
        assertFalse(DevAuth.verify("Алексей", "1234", 1_000_000, pub))
    }

    @Test fun badKeyGivesNull() = assertEquals(null, DevAuth.proof("не ключ", "x"))
}
