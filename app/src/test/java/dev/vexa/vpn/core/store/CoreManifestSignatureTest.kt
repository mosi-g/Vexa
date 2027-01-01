package dev.vexa.vpn.core.store

import java.security.SecureRandom
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.util.encoders.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Manifest signature gate. Uses a throwaway Ed25519 key pair generated
 * in the test — never the real signing key, whose private half must
 * not exist anywhere in this tree.
 */
class CoreManifestSignatureTest {

    private class TestKey {
        private val pair = Ed25519KeyPairGenerator()
            .apply { init(Ed25519KeyGenerationParameters(SecureRandom())) }
            .generateKeyPair()

        val publicKeyBase64: String = Base64.toBase64String(
            (pair.public as Ed25519PublicKeyParameters).encoded,
        )

        fun signBase64(bytes: ByteArray): String {
            val signer = Ed25519Signer()
            signer.init(true, pair.private as Ed25519PrivateKeyParameters)
            signer.update(bytes, 0, bytes.size)
            return Base64.toBase64String(signer.generateSignature())
        }
    }

    private val manifest =
        """{"schema":1,"abi":"arm64-v8a","items":[]}""".toByteArray(Charsets.UTF_8)

    @Test
    fun validSignatureVerifies() {
        val key = TestKey()
        val signature = key.signBase64(manifest)
        assertTrue(
            CoreManifestSignature.verify(manifest, signature, key.publicKeyBase64),
        )
        // Trailing newline, as published in cores-manifest.json.sig.
        assertTrue(
            CoreManifestSignature.verify(manifest, signature + "\n", key.publicKeyBase64),
        )
    }

    @Test
    fun tamperedManifestIsRefused() {
        val key = TestKey()
        val signature = key.signBase64(manifest)
        val tampered = manifest.copyOf().also { it[it.lastIndex - 2] = 'x'.code.toByte() }
        assertFalse(
            CoreManifestSignature.verify(tampered, signature, key.publicKeyBase64),
        )
    }

    @Test
    fun wrongKeyIsRefused() {
        val signer = TestKey()
        val other = TestKey()
        val signature = signer.signBase64(manifest)
        assertFalse(
            CoreManifestSignature.verify(manifest, signature, other.publicKeyBase64),
        )
        // And a signature from any other key never verifies under the
        // real pinned key.
        assertFalse(CoreManifestSignature.verify(manifest, signature))
    }

    @Test
    fun missingOrMalformedSignatureIsRefused() {
        val key = TestKey()
        val signature = key.signBase64(manifest)
        for (bad in listOf<String?>(null, "", "  ", "not-base64!!", signature.dropLast(4))) {
            assertFalse(
                "signature <$bad> must be refused",
                CoreManifestSignature.verify(manifest, bad, key.publicKeyBase64),
            )
        }
        // Well-formed base64 of the wrong length / wrong bytes.
        assertFalse(
            CoreManifestSignature.verify(
                manifest,
                Base64.toBase64String(ByteArray(64)),
                key.publicKeyBase64,
            ),
        )
        assertFalse(CoreManifestSignature.verify(ByteArray(0), signature, key.publicKeyBase64))
    }

    @Test
    fun requireValidThrowsWithReason() {
        try {
            CoreManifestSignature.requireValid(manifest, null)
            fail("expected unsigned manifest to be refused")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("signature verification failed"))
            assertTrue(e.message!!.contains(CoreManifestSignature.SIGNATURE_ASSET))
        }
    }

    private fun envelope(keyId: String, signature: String) =
        "keyId=$keyId sig=$signature"

    @Test
    fun dualSignatureEitherOrBothVerify() {
        val k1 = TestKey(); val k2 = TestKey()
        val trusted = mapOf(
            CoreManifestSignature.KEY_ID_1 to k1.publicKeyBase64,
            CoreManifestSignature.KEY_ID_2 to k2.publicKeyBase64,
        )
        val s1 = envelope(CoreManifestSignature.KEY_ID_1, k1.signBase64(manifest))
        val s2 = envelope(CoreManifestSignature.KEY_ID_2, k2.signBase64(manifest))
        // Either alone (overlap), and both together.
        assertTrue(CoreManifestSignature.verifyAny(manifest, s1, trusted))
        assertTrue(CoreManifestSignature.verifyAny(manifest, s2, trusted))
        assertTrue(CoreManifestSignature.verifyAny(manifest, "$s1\n$s2\n", trusted))
        assertEquals(
            CoreManifestSignature.KEY_ID_2,
            CoreManifestSignature.verifiedTrust(manifest, s2, trusted)?.verifiedKeyId,
        )
        // Legacy unlabelled line from either key.
        assertTrue(
            CoreManifestSignature.verifyAny(manifest, k2.signBase64(manifest), trusted),
        )
        // Labelled with the wrong keyId, unknown keyId, stranger key.
        assertFalse(
            CoreManifestSignature.verifyAny(
                manifest,
                envelope(CoreManifestSignature.KEY_ID_1, k2.signBase64(manifest)),
                trusted,
            ),
        )
        assertFalse(
            CoreManifestSignature.verifyAny(
                manifest, envelope("vexa-cores-9", k1.signBase64(manifest)), trusted,
            ),
        )
        assertFalse(
            CoreManifestSignature.verifyAny(
                manifest,
                envelope(CoreManifestSignature.KEY_ID_1, TestKey().signBase64(manifest)),
                trusted,
            ),
        )
    }

    @Test
    fun sequenceAndMinSecureVersionGate() {
        val k1 = TestKey()
        val trusted = mapOf(CoreManifestSignature.KEY_ID_1 to k1.publicKeyBase64)
        fun signed(body: String): Pair<ByteArray, String> {
            val bytes = body.toByteArray(Charsets.UTF_8)
            return bytes to envelope(
                CoreManifestSignature.KEY_ID_1, k1.signBase64(bytes),
            )
        }
        // requireValid uses the real pins, so exercise the gate via
        // verifiedTrust + the same comparisons requireValid makes,
        // and requireValid itself for the refusal messages below.
        val (bytes, sig) = signed(
            "{\"schema\":1,\"sequence\":42,\"minSecureVersion\":210,\"items\":[]}",
        )
        val trust = CoreManifestSignature.verifiedTrust(bytes, sig, trusted)
        assertEquals(42L, trust?.sequence)
        assertEquals(210, trust?.minSecureVersion)
        // Malformed trust fields refuse, never guess.
        for (body in listOf(
            "{\"sequence\":-1,\"items\":[]}",
            "{\"sequence\":\"42\",\"items\":[]}",
            "{\"minSecureVersion\":-5,\"items\":[]}",
        )) {
            val (b, sg) = signed(body)
            assertEquals(null, CoreManifestSignature.verifiedTrust(b, sg, trusted))
        }
        // Declared keyId must match the verifying key.
        val (b2, sg2) = signed(
            "{\"keyId\":\"vexa-cores-2\",\"sequence\":1,\"items\":[]}",
        )
        assertEquals(null, CoreManifestSignature.verifiedTrust(b2, sg2, trusted))
        // Legacy manifest: sequence 0, still verifies.
        val legacy = CoreManifestSignature.verifiedTrust(
            manifest, k1.signBase64(manifest), trusted,
        )
        assertEquals(0L, legacy?.sequence)
        assertEquals(0, legacy?.minSecureVersion)
    }

    @Test
    fun requireValidRefusesRollbackAndOldApp() {
        val k1 = TestKey()
        val trusted = mapOf(CoreManifestSignature.KEY_ID_1 to k1.publicKeyBase64)
        val bytes = ("{\"schema\":1,\"sequence\":42," +
            "\"minSecureVersion\":210,\"items\":[]}")
            .toByteArray(Charsets.UTF_8)
        val sig = envelope(CoreManifestSignature.KEY_ID_1, k1.signBase64(bytes))
        // Fresh sequence + new-enough app: accepted, trust returned.
        val trust = CoreManifestSignature.requireValid(
            bytes, sig, appVersionCode = 210, highestSeenSequence = 42,
            trustedKeys = trusted,
        )
        assertEquals(42L, trust.sequence)
        // Rolled-back sequence refused.
        try {
            CoreManifestSignature.requireValid(
                bytes, sig, appVersionCode = 999, highestSeenSequence = 43,
                trustedKeys = trusted,
            )
            fail("expected rollback refusal")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("rolled-back"))
        }
        // App older than minSecureVersion refused.
        try {
            CoreManifestSignature.requireValid(
                bytes, sig, appVersionCode = 209, highestSeenSequence = 0,
                trustedKeys = trusted,
            )
            fail("expected minSecureVersion refusal")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("versionCode 210"))
        }
        // Unsigned never reaches the sequence check.
        try {
            CoreManifestSignature.requireValid(
                manifest, null, appVersionCode = 1, highestSeenSequence = 99,
            )
            fail("expected refusal")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("signature verification failed"))
        }
    }

    @Test
    fun pinnedPublicKeyIsWellFormed() {
        // Shape only: the real private key is not available to tests.
        for (pinned in listOf(
            CoreManifestSignature.PINNED_PUBLIC_KEY_BASE64,
            CoreManifestSignature.PINNED_PUBLIC_KEY_2_BASE64,
        )) {
            assertTrue(pinned.matches(Regex("[A-Za-z0-9+/]{43}=")))
            assertTrue(Base64.decode(pinned).size == 32)
        }
        // The two overlap keys are distinct slots.
        assertFalse(
            CoreManifestSignature.PINNED_PUBLIC_KEY_BASE64 ==
                CoreManifestSignature.PINNED_PUBLIC_KEY_2_BASE64,
        )
        assertEquals(
            setOf(
                CoreManifestSignature.KEY_ID_1,
                CoreManifestSignature.KEY_ID_2,
            ),
            CoreManifestSignature.PINNED_PUBLIC_KEYS.keys,
        )
    }
}
