package dev.vexa.vpn.core.store

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.util.encoders.Base64

/**
 * Ed25519 signature of cores-manifest.json — the root of trust for core
 * downloads.
 *
 * The `cores-update` workflow (.github/workflows/cores.yml) signs the
 * exact bytes of the manifest it publishes and uploads the detached
 * signature next to it as `cores-manifest.json.sig` (one line of
 * standard base64, the raw 64-byte Ed25519 signature). The private key
 * exists only as the `CORES_MANIFEST_SIGNING_KEY` GitHub Actions
 * secret; [PINNED_PUBLIC_KEY_BASE64] below is its public half, pinned
 * in the app. See docs/BUILD.md ("Signing the cores manifest") for how
 * the pair was made, how to put the secret in place, and how to rotate.
 *
 * Verification is fail-closed: a missing, malformed, or non-matching
 * signature means the manifest is refused and no core is downloaded
 * from it. The per-core SHA-256 in the manifest only means something
 * once the manifest itself is authenticated, so this check always runs
 * before the manifest is parsed, cached, or acted on.
 *
 * Bouncy Castle's lightweight Ed25519 is used (already a dependency)
 * because `java.security` Ed25519 is not available on every Android
 * version this app supports (minSdk 24).
 */
object CoreManifestSignature {

    /** Detached signature asset published beside cores-manifest.json. */
    const val SIGNATURE_ASSET = "cores-manifest.json.sig"

    /**
     * Pinned Ed25519 public key: base64 of the raw 32-byte key.
     * tools/sign-cores-manifest.sh reads this exact constant and
     * refuses to sign with a secret whose public half differs, so a
     * mismatched secret can never publish a manifest the app rejects.
     * Rotating the key means changing this constant, the GitHub
     * secret, and the copy in docs/BUILD.md together (see there).
     */
    const val PINNED_PUBLIC_KEY_BASE64 = "0VMSR9jsjOw299uNJdy6M4GtqpfZjCX500IY5dh+XC8="

    private const val PUBLIC_KEY_BYTES = 32
    private const val SIGNATURE_BYTES = 64

    // Canonical standard base64 with padding, nothing else: a raw
    // 32-byte key is 44 chars ending "=", a 64-byte signature is 88
    // chars ending "==". Anything looser is rejected, not repaired.
    private val PUBLIC_KEY_BASE64 = Regex("[A-Za-z0-9+/]{43}=")
    private val SIGNATURE_BASE64 = Regex("[A-Za-z0-9+/]{86}==")

    /**
     * True only when [signatureText] is a well-formed detached
     * signature of the exact [manifestBytes] under [publicKeyBase64]
     * (the pinned key by default). Every failure — blank, malformed,
     * wrong length, wrong key, tampered manifest — is simply false;
     * callers must treat false as "refuse the manifest".
     */
    fun verify(
        manifestBytes: ByteArray,
        signatureText: String?,
        publicKeyBase64: String = PINNED_PUBLIC_KEY_BASE64,
    ): Boolean {
        if (manifestBytes.isEmpty()) return false
        val signature = decodeCanonical(signatureText, SIGNATURE_BASE64, SIGNATURE_BYTES)
            ?: return false
        val publicKey = decodeCanonical(publicKeyBase64, PUBLIC_KEY_BASE64, PUBLIC_KEY_BYTES)
            ?: return false
        return runCatching {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            signer.update(manifestBytes, 0, manifestBytes.size)
            signer.verifySignature(signature)
        }.getOrDefault(false)
    }

    /**
     * [verify], but throws with a user-readable reason. This is the
     * gate [CoreStore] puts in front of every manifest it downloads or
     * loads from cache.
     */
    fun requireValid(manifestBytes: ByteArray, signatureText: String?) {
        check(verify(manifestBytes, signatureText)) {
            "cores manifest signature verification failed: the manifest " +
                "is unsigned or was not signed with the pinned Ed25519 " +
                "key, so it is refused and no core will be downloaded " +
                "from it (the cores release must carry a valid " +
                "$SIGNATURE_ASSET; see docs/BUILD.md)"
        }
    }

    /** Strict base64: exact shape, exact length, canonical re-encode. */
    private fun decodeCanonical(
        text: String?,
        shape: Regex,
        expectedBytes: Int,
    ): ByteArray? {
        val trimmed = text?.trim().orEmpty()
        if (!shape.matches(trimmed)) return null
        val decoded = runCatching { Base64.decode(trimmed) }.getOrNull() ?: return null
        if (decoded.size != expectedBytes) return null
        if (Base64.toBase64String(decoded) != trimmed) return null
        return decoded
    }
}
