package dev.vexa.vpn.core.store

import java.security.SecureRandom
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.util.encoders.Base64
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

    @Test
    fun pinnedPublicKeyIsWellFormed() {
        // Shape only: the real private key is not available to tests.
        val pinned = CoreManifestSignature.PINNED_PUBLIC_KEY_BASE64
        assertTrue(pinned.matches(Regex("[A-Za-z0-9+/]{43}=")))
        assertTrue(Base64.decode(pinned).size == 32)
    }
}
