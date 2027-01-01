@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.vexa.vpn.crypto

import kotlin.io.encoding.Base64

/**
 * Encryption for everything that only ever lives in app-private
 * storage on this device: every KV string (profiles, subscriptions,
 * account sessions, SSH host keys and secrets), proxy passwords,
 * LocalSecrets and the pending-config handoff file.
 *
 * Stored forms, distinguished unambiguously by prefix:
 *  - `ks2:` + Base64(version byte 2 || IV || AES-GCM ciphertext) —
 *    current. The GCM additional authenticated data binds the value
 *    to its storage slot: AAD = "vexa-at-rest-v2" || 0 || context,
 *    where context names the slot (e.g. "kv:vexa_configs:profiles").
 *    Copying a sealed blob into another key therefore fails to open
 *    instead of silently transplanting a secret.
 *  - `ks1:` — previous device-bound form (fixed AAD, no slot
 *    binding). Still opened so existing installs keep working;
 *    [migrated] / the KV sweep rewrite it to `ks2:`.
 *  - `zsx:` — legacy portable obfuscation (key derived from a fixed
 *    public string; anyone with the value and the source can open
 *    it). Still opened for migration, and still written ONLY by
 *    [portable] for values that leave the device inside the
 *    password-encrypted `.vexa` backup. Never written at rest.
 *  - anything else — legacy plaintext from before sealing. Opened
 *    unchanged so migration can read it; never written again.
 *
 * Fail-closed contract: sealing either produces `ks2:` or throws
 * [SealException] after reporting to [SealAlerts]. There is NO
 * silent fallback to `zsx:` obfuscation or plaintext when the
 * platform key is missing or the Keystore operation fails — the
 * caller must surface the error and keep the previous stored value.
 */
object AtRestSecret {
    const val PREFIX = "ks2:"
    const val KS1_PREFIX = "ks1:"
    const val LEGACY_PREFIX = "zsx:"

    private const val VERSION: Byte = 2
    private const val KS1_VERSION: Byte = 1
    private val KS1_AAD = "vexa-at-rest-v1".encodeToByteArray()

    /** AAD for a `ks2:` value bound to storage slot [context]. */
    internal fun aadFor(context: String): ByteArray =
        "vexa-at-rest-v2".encodeToByteArray() + byteArrayOf(0) + context.encodeToByteArray()

    /** True when this platform can seal with a device-held key. */
    val platformBacked: Boolean get() = platformSecretAvailable()

    fun isCurrent(stored: String): Boolean = stored.startsWith(PREFIX)

    /** True when [stored] is a sealed form of any generation. */
    fun isSealed(stored: String): Boolean =
        stored.startsWith(PREFIX) || stored.startsWith(KS1_PREFIX) ||
            stored.startsWith(LEGACY_PREFIX)

    /**
     * Seal [plain] for app-private storage slot [context]. Blank
     * stays blank and an already-`ks2:` value is returned as-is (a
     * legacy sealed value is upgraded), matching the inner-secret
     * helpers' contract. Throws [SealException] on any failure —
     * never returns a weaker form.
     */
    fun seal(plain: String, context: String = ""): String {
        if (plain.isBlank()) return ""
        if (plain.startsWith(PREFIX)) return plain
        if (plain.startsWith(KS1_PREFIX) || plain.startsWith(LEGACY_PREFIX)) {
            val opened = openStrict(plain, context)
            if (opened.isEmpty()) {
                SealAlerts.report(SealFailureKind.Seal, context.ifBlank { "secret" })
                throw SealException("legacy sealed value is unreadable; refusing to overwrite it")
            }
            return sealRaw(opened, context)
        }
        return sealRaw(plain, context)
    }

    /**
     * Seal [plain] unconditionally (blank and `ks2:`-looking user
     * data included) for slot [context]. This is the KV/file layer:
     * the stored bytes are always a fresh `ks2:` blob, so a profile
     * JSON or checkpoint that merely starts with "ks2:" is data,
     * not a seal. Throws [SealException] on failure.
     */
    fun sealRaw(plain: String, context: String): String {
        if (!platformBacked) {
            SealAlerts.report(SealFailureKind.Seal, context)
            throw SealException("no device-held key available to seal $context")
        }
        val sealed = try {
            val blob = platformSecretEncrypt(plain.encodeToByteArray(), aadFor(context))
                ?: error("platform returned no ciphertext")
            PREFIX + Base64.encode(byteArrayOf(VERSION) + blob)
        } catch (e: Exception) {
            SealAlerts.report(SealFailureKind.Seal, context)
            throw SealException("could not seal $context with the device key", e)
        }
        // Round-trip before the caller replaces anything: a sealed
        // value that does not open back to the same plaintext must
        // never reach disk.
        if (openStrict(sealed, context) != plain) {
            SealAlerts.report(SealFailureKind.Seal, context)
            throw SealException("sealed $context did not round-trip; refusing to store it")
        }
        return sealed
    }

    /**
     * Open a stored value from slot [context]. Returns "" for a
     * sealed value that cannot be read (wrong device, dropped key,
     * tampering, wrong slot) after reporting to [SealAlerts], and
     * the input unchanged when it was never sealed (legacy
     * plaintext, readable only so migration can rewrite it).
     */
    fun open(stored: String, context: String = ""): String =
        try {
            openStrict(stored, context)
        } catch (e: SealException) {
            "" // already reported by openStrict
        }

    /**
     * Like [open] but throws [SealException] (after reporting) when
     * a sealed value cannot be opened. Legacy plaintext still
     * passes through unchanged. Storage layers use this so an
     * unreadable blob is never mistaken for "no value" and then
     * overwritten.
     */
    fun openStrict(stored: String, context: String = ""): String = when {
        stored.startsWith(PREFIX) -> decrypt(stored, PREFIX, VERSION, aadFor(context), context)
        stored.startsWith(KS1_PREFIX) -> decrypt(stored, KS1_PREFIX, KS1_VERSION, KS1_AAD, context)
        stored.startsWith(LEGACY_PREFIX) -> try {
            ZsxCrypto.open(Base64.decode(stored.removePrefix(LEGACY_PREFIX)), password = null)
        } catch (e: Exception) {
            SealAlerts.report(SealFailureKind.Open, context.ifBlank { "secret" })
            throw SealException("legacy sealed value in $context is unreadable", e)
        }
        else -> stored
    }

    private fun decrypt(
        stored: String,
        prefix: String,
        version: Byte,
        aad: ByteArray,
        context: String,
    ): String = try {
        val blob = Base64.decode(stored.removePrefix(prefix))
        require(blob.size > 1 && blob[0] == version) { "unsupported at-rest version" }
        val plain = platformSecretDecrypt(blob.copyOfRange(1, blob.size), aad)
            ?: error("no platform key for this value")
        plain.decodeToString()
    } catch (e: Exception) {
        SealAlerts.report(SealFailureKind.Open, context.ifBlank { "secret" })
        throw SealException("sealed value in $context cannot be opened", e)
    }

    /**
     * True when [stored] is a legacy sealed form (`ks1:`/`zsx:`)
     * that [migrated] can rewrite as `ks2:`. Plaintext is not
     * "migrated" here — the KV sweep seals it via [sealRaw].
     */
    fun needsMigration(stored: String): Boolean =
        stored.startsWith(KS1_PREFIX) || stored.startsWith(LEGACY_PREFIX)

    /**
     * Rewrite a legacy sealed value in current `ks2:` form for slot
     * [context]. Returns [stored] unchanged when it is not legacy,
     * when it cannot be opened, or when sealing fails — the
     * replacement is only handed back after it round-trips to the
     * same plaintext, so migration can never lose the secret. The
     * failure is reported via [SealAlerts], never silent.
     */
    fun migrated(stored: String, context: String = ""): String {
        if (!needsMigration(stored)) return stored
        val plain = try {
            openStrict(stored, context)
        } catch (e: SealException) {
            return stored // reported; keep the original bytes
        }
        // A sealed blank was never written (seal("") == ""), so an
        // empty open here means the legacy value is unreadable; keep
        // it untouched rather than overwriting it with a sealed "".
        if (plain.isEmpty()) {
            SealAlerts.report(SealFailureKind.Migration, context.ifBlank { "secret" })
            return stored
        }
        return try {
            sealRaw(plain, context) // round-trips internally
        } catch (e: SealException) {
            stored // reported; keep the original bytes
        }
    }

    /**
     * Rewrite a value in the portable legacy form for export inside
     * the password-encrypted `.vexa` backup, where the recipient
     * device has no access to this device's key. This is the ONLY
     * place `zsx:` is still written, and the backup container's
     * Argon2id + AES-GCM is the real protection there. A sealed
     * value that cannot be opened is returned unchanged (and
     * reported) rather than blanked, so an export never silently
     * destroys a secret it cannot read. Blank stays blank.
     */
    fun portable(stored: String, context: String = ""): String {
        if (stored.isBlank()) return ""
        if (stored.startsWith(LEGACY_PREFIX)) return stored
        val plain = if (isSealed(stored)) {
            try {
                openStrict(stored, context)
            } catch (e: SealException) {
                return stored
            }
        } else {
            stored
        }
        if (plain.isEmpty()) return stored
        return legacySeal(plain)
    }

    private fun legacySeal(plain: String): String =
        LEGACY_PREFIX + Base64.encode(
            ZsxCrypto.seal(
                ZsxSealRequest(
                    configPayload = plain,
                    nameEn = "", nameFa = "", note = "", expiresAt = null, password = null,
                ),
            ),
        )
}

/** True when a device-held key (e.g. Android Keystore) is usable. */
internal expect fun platformSecretAvailable(): Boolean

/**
 * Encrypt with the device-held key. Returns IV || ciphertext, or null
 * when this platform has no device key. Throws on key failure; the
 * caller turns that into an explicit [SealException] — no fallback.
 */
internal expect fun platformSecretEncrypt(plain: ByteArray, aad: ByteArray): ByteArray?

/** Decrypt IV || ciphertext with the device-held key; null if none. */
internal expect fun platformSecretDecrypt(blob: ByteArray, aad: ByteArray): ByteArray?
