package dev.vexa.vpn.core.store

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.util.encoders.Base64

/**
 * Ed25519 signature of cores-manifest.json — the root of trust for core
 * downloads, with a two-key overlap for rotation.
 *
 * The `cores-update` workflow (.github/workflows/cores.yml) signs the
 * exact bytes of the manifest it publishes and uploads the detached
 * signature next to it as `cores-manifest.json.sig`. Two pinned public
 * keys are trusted during the overlap ([KEY_ID_1] / [KEY_ID_2]):
 *
 *  - Legacy form (key 1 only, what older apps read): one line of
 *    standard base64, the raw 64-byte Ed25519 signature.
 *  - Envelope form (once the second secret is added in CI): one line
 *    per signature, `keyId=<id> sig=<base64>`. A manifest signed by
 *    either key, or by both, verifies — that is the overlap window.
 *    Retiring a key is a later app release that drops its pin; until
 *    then either key alone is enough, by design, so rotation never
 *    bricks core downloads. Ship the app with both pins BEFORE adding
 *    the second CI secret, because older apps cannot read the
 *    envelope form (docs/BUILD.md, "Signing the cores manifest").
 *
 * The private keys exist only as the `CORES_MANIFEST_SIGNING_KEY` and
 * `CORES_MANIFEST_SIGNING_KEY_2` GitHub Actions secrets; the constants
 * below are their public halves, pinned in the app.
 *
 * Anti-rollback / forced-upgrade fields live INSIDE the signed
 * manifest (so they cannot be edited without invalidating the
 * signature): `sequence` (monotonic; a downloaded manifest with a
 * lower sequence than the highest already accepted is refused) and
 * `minSecureVersion` (lowest app versionCode allowed to use the
 * manifest). An optional manifest `keyId`, when present, must match
 * the key that actually verified. Legacy manifests without these
 * fields read as sequence 0 / minSecureVersion 0, so they verify
 * until the first sequenced manifest is accepted, after which a
 * legacy replay is refused as a rollback.
 *
 * Verification is fail-closed: a missing, malformed, or non-matching
 * signature means the manifest is refused and no core is downloaded
 * from it. This check always runs before the manifest is parsed for
 * use, cached, or acted on.
 *
 * Bouncy Castle's lightweight Ed25519 is used (already a dependency)
 * because `java.security` Ed25519 is not available on every Android
 * version this app supports (minSdk 24).
 */
object CoreManifestSignature {

    /** Detached signature asset published beside cores-manifest.json. */
    const val SIGNATURE_ASSET = "cores-manifest.json.sig"

    const val KEY_ID_1 = "vexa-cores-1"
    const val KEY_ID_2 = "vexa-cores-2"

    /**
     * Pinned Ed25519 public key 1: base64 of the raw 32-byte key.
     * tools/sign-cores-manifest.sh reads these exact constants and
     * refuses to sign with a secret whose public half differs.
     */
    const val PINNED_PUBLIC_KEY_BASE64 = "0VMSR9jsjOw299uNJdy6M4GtqpfZjCX500IY5dh+XC8="

    /** Pinned Ed25519 public key 2 (rotation overlap; see above). */
    const val PINNED_PUBLIC_KEY_2_BASE64 = "dAfc2E7eInh9evlf+HI428Mdht3BeJhqjEpd40pNxJ0="

    /** keyId -> pinned public key, both trusted during the overlap. */
    val PINNED_PUBLIC_KEYS: Map<String, String> = mapOf(
        KEY_ID_1 to PINNED_PUBLIC_KEY_BASE64,
        KEY_ID_2 to PINNED_PUBLIC_KEY_2_BASE64,
    )

    private const val PUBLIC_KEY_BYTES = 32
    private const val SIGNATURE_BYTES = 64

    // Canonical standard base64 with padding, nothing else: a raw
    // 32-byte key is 44 chars ending "=", a 64-byte signature is 88
    // chars ending "==". Anything looser is rejected, not repaired.
    private val PUBLIC_KEY_BASE64 = Regex("[A-Za-z0-9+/]{43}=")
    private val SIGNATURE_BASE64 = Regex("[A-Za-z0-9+/]{86}==")
    private val ENVELOPE_LINE =
        Regex("keyId=([A-Za-z0-9._-]{1,64}) sig=([A-Za-z0-9+/]{86}==)")

    /** Trust fields read from inside the signed manifest bytes. */
    data class Trust(
        /** keyId that verified; "" when unknown/legacy-unlabelled. */
        val verifiedKeyId: String,
        val sequence: Long,
        val minSecureVersion: Int,
    )

    /**
     * True only when [signatureText] carries a well-formed signature
     * of the exact [manifestBytes] under [publicKeyBase64] (the first
     * pinned key by default). Kept for single-key callers/tests; the
     * store gate is [requireValid], which trusts both pinned keys.
     */
    fun verify(
        manifestBytes: ByteArray,
        signatureText: String?,
        publicKeyBase64: String = PINNED_PUBLIC_KEY_BASE64,
    ): Boolean {
        if (manifestBytes.isEmpty()) return false
        return parseEntries(signatureText).any { (_, signature) ->
            verifyRaw(manifestBytes, signature, publicKeyBase64)
        }
    }

    /**
     * True when any entry verifies under its pinned key (either key,
     * or both, during the overlap) and, if the manifest declares a
     * `keyId`, the verifying entry is that key. Unknown keyIds never
     * verify. [trustedKeys] is injectable for tests.
     */
    fun verifyAny(
        manifestBytes: ByteArray,
        signatureText: String?,
        trustedKeys: Map<String, String> = PINNED_PUBLIC_KEYS,
    ): Boolean = verifiedTrust(manifestBytes, signatureText, trustedKeys) != null

    /**
     * The [Trust] of a verified manifest, or null when no entry
     * verifies. Sequence/minSecureVersion are read from the signed
     * bytes; malformed (negative/non-numeric) values refuse the
     * manifest instead of being guessed at.
     */
    fun verifiedTrust(
        manifestBytes: ByteArray,
        signatureText: String?,
        trustedKeys: Map<String, String> = PINNED_PUBLIC_KEYS,
    ): Trust? {
        if (manifestBytes.isEmpty()) return null
        val text = manifestBytes.toString(Charsets.UTF_8)
        val sequence = longField(text, "sequence") ?: return null
        val minSecure = longField(text, "minSecureVersion") ?: return null
        if (sequence < 0 || minSecure < 0 || minSecure > Int.MAX_VALUE) return null
        val declaredKeyId = stringField(text, "keyId")
        for ((keyId, signature) in parseEntries(signatureText)) {
            // Legacy unlabelled line: try every trusted key; the one
            // that verifies becomes its keyId.
            val candidates = if (keyId == null) {
                trustedKeys.entries.map { it.key to it.value }
            } else {
                trustedKeys[keyId]?.let { listOf(keyId to it) }.orEmpty()
            }
            for ((candidateId, publicKey) in candidates) {
                if (!verifyRaw(manifestBytes, signature, publicKey)) continue
                if (declaredKeyId != null && declaredKeyId != candidateId) continue
                return Trust(candidateId, sequence, minSecure.toInt())
            }
        }
        return null
    }

    /**
     * The gate [CoreStore] puts in front of every manifest it
     * downloads or loads from cache. Throws with a user-readable
     * reason; returns the [Trust] so the caller can persist the
     * highest accepted sequence.
     *
     * [appVersionCode] 0 disables the minSecureVersion check (tests /
     * callers that do not know it); [highestSeenSequence] is the
     * highest sequence accepted before, 0 when none.
     */
    fun requireValid(
        manifestBytes: ByteArray,
        signatureText: String?,
        appVersionCode: Int = 0,
        highestSeenSequence: Long = 0,
        trustedKeys: Map<String, String> = PINNED_PUBLIC_KEYS,
    ): Trust {
        val trust = verifiedTrust(manifestBytes, signatureText, trustedKeys)
        check(trust != null) {
            "cores manifest signature verification failed: the manifest " +
                "is unsigned or was not signed with a pinned Ed25519 " +
                "key, so it is refused and no core will be downloaded " +
                "from it (the cores release must carry a valid " +
                "$SIGNATURE_ASSET; see docs/BUILD.md)"
        }
        check(trust.sequence >= highestSeenSequence) {
            "cores manifest sequence ${trust.sequence} is older than " +
                "the sequence $highestSeenSequence already accepted; " +
                "refusing a rolled-back manifest"
        }
        check(appVersionCode <= 0 || trust.minSecureVersion <= appVersionCode) {
            "cores manifest requires app versionCode " +
                "${trust.minSecureVersion} or newer (this build is " +
                "$appVersionCode); update the app to download cores"
        }
        return trust
    }

    /**
     * Entries of a .sig file: (keyId or null for the legacy line,
     * raw signature). Malformed lines yield no entry; a file with no
     * well-formed entry verifies nothing.
     */
    private fun parseEntries(signatureText: String?): List<Pair<String?, ByteArray>> {
        val lines = signatureText.orEmpty().lines().map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty() || lines.size > 4) return emptyList()
        return lines.mapNotNull { line ->
            val envelope = ENVELOPE_LINE.matchEntire(line)
            when {
                envelope != null -> decodeCanonical(
                    envelope.groupValues[2], SIGNATURE_BASE64, SIGNATURE_BYTES,
                )?.let { envelope.groupValues[1] to it }
                lines.size == 1 -> decodeCanonical(
                    line, SIGNATURE_BASE64, SIGNATURE_BYTES,
                )?.let { null to it }
                else -> null
            }
        }
    }

    private fun verifyRaw(
        manifestBytes: ByteArray,
        signature: ByteArray,
        publicKeyBase64: String,
    ): Boolean {
        val publicKey = decodeCanonical(
            publicKeyBase64, PUBLIC_KEY_BASE64, PUBLIC_KEY_BYTES,
        ) ?: return false
        return runCatching {
            val signer = Ed25519Signer()
            signer.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            signer.update(manifestBytes, 0, manifestBytes.size)
            signer.verifySignature(signature)
        }.getOrDefault(false)
    }

    // Top-level trust fields only; names are unique in the schema.
    // Absent reads as 0 (legacy); present-but-malformed reads as null
    // (refuse). A quoted number is malformed, not repaired.
    private fun longField(text: String, name: String): Long? {
        val match = Regex("\"$name\"\\s*:\\s*(-?\\d+)").find(text)
            ?: return if (Regex("\"$name\"\\s*:").containsMatchIn(text)) {
                null
            } else {
                0L
            }
        return match.groupValues[1].toLongOrNull()
    }

    private fun stringField(text: String, name: String): String? =
        Regex("\"$name\"\\s*:\\s*\"([A-Za-z0-9._-]{1,64})\"")
            .find(text)?.groupValues?.get(1)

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
