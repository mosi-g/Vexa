@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.cluvex.zedsecure.crypto

import kotlin.io.encoding.Base64

/**
 * Encryption for secrets that only ever live in app-private storage on
 * this device: account session tokens, AI API keys, IKEv2
 * passwords/PSKs/user keys, and the stored form of imported locked
 * configs.
 *
 * This is deliberately separate from [ZsxCrypto]. The exported `.zsx`
 * file format is portable by design (its no-password mode derives the
 * key from a fixed public string, so anyone holding the file and the
 * source can open it); that is defensible for a file the user hands to
 * someone else, but it is only obfuscation for data at rest. At-rest
 * secrets instead use a platform-held key that never leaves the
 * device (Android Keystore on Android; see the platform actuals), so a
 * copy of the app's stored data is not enough to recover them.
 *
 * Stored forms, distinguished unambiguously by prefix:
 *  - `ks1:` + Base64(version byte 1 || IV || AES-GCM ciphertext) —
 *    current, bound to this device's platform key.
 *  - `zsx:` + Base64(`.zsx` bytes) — legacy obfuscation, still read so
 *    existing installs keep working; [migrated] rewrites it to `ks1:`
 *    on first read where the caller owns the storage slot.
 *  - anything else — never sealed (legacy plaintext fallback); read
 *    back unchanged, exactly as before.
 *
 * Where no platform key exists (desktop/iOS today) sealing falls back
 * to the legacy `zsx:` form, so behaviour there is unchanged rather
 * than silently storing plaintext. The same fallback applies if the
 * platform key operation fails: a weaker-but-readable value beats
 * losing the secret, and the next successful seal upgrades it.
 *
 * Anything that leaves the device (app/settings backup files, share
 * links) must go through [portable] first: a `ks1:` value restored on
 * another device, or after a reinstall that drops the platform key,
 * can never be opened again.
 */
object AtRestSecret {
    const val PREFIX = "ks1:"
    const val LEGACY_PREFIX = "zsx:"

    private const val VERSION: Byte = 1
    private val AAD = "vexa-at-rest-v1".encodeToByteArray()

    /** True when this platform can seal with a device-held key. */
    val platformBacked: Boolean get() = platformSecretAvailable()

    /**
     * Seal [plain] for app-private storage. Blank stays blank and an
     * already-sealed value is returned as-is (a legacy value is
     * upgraded in place), matching the previous seal helpers' contract.
     */
    fun seal(plain: String): String {
        if (plain.isBlank()) return ""
        if (plain.startsWith(PREFIX)) return plain
        if (plain.startsWith(LEGACY_PREFIX)) return migrated(plain)
        return sealFresh(plain)
    }

    /**
     * Open a stored value. Returns "" for a sealed value that cannot
     * be read (wrong device, dropped key, corruption) and the input
     * unchanged when it was never sealed.
     */
    fun open(stored: String): String = when {
        stored.startsWith(PREFIX) -> runCatching {
            val blob = Base64.decode(stored.removePrefix(PREFIX))
            require(blob.size > 1 && blob[0] == VERSION) { "unsupported at-rest version" }
            val plain = platformSecretDecrypt(blob.copyOfRange(1, blob.size), AAD)
                ?: error("no platform key for this value")
            plain.decodeToString()
        }.getOrDefault("")
        stored.startsWith(LEGACY_PREFIX) -> runCatching {
            ZsxCrypto.open(Base64.decode(stored.removePrefix(LEGACY_PREFIX)), password = null)
        }.getOrDefault("")
        else -> stored
    }

    /** True when [stored] is legacy form and this device can upgrade it. */
    fun needsMigration(stored: String): Boolean =
        stored.startsWith(LEGACY_PREFIX) && platformBacked

    /**
     * Rewrite a legacy `zsx:` value in the current device-bound form.
     * Returns [stored] unchanged when it is not legacy, when this
     * platform has no device key, or when anything fails — the
     * replacement is only handed back after it round-trips to the
     * same plaintext, so migration can never lose the secret.
     */
    fun migrated(stored: String): String {
        if (!needsMigration(stored)) return stored
        val plain = open(stored)
        // A sealed blank was never written (seal("") == ""), so an
        // empty open here means the legacy value is unreadable; keep
        // it untouched rather than overwriting it with a sealed "".
        if (plain.isEmpty()) return stored
        val resealed = sealFresh(plain)
        return if (resealed.startsWith(PREFIX) && open(resealed) == plain) resealed else stored
    }

    /**
     * Rewrite a device-bound value in the portable legacy form for
     * export/share, where the recipient device has no access to this
     * device's key. Non-`ks1:` values pass through; an unreadable
     * `ks1:` value is returned unchanged rather than blanked, so an
     * export never silently destroys a secret it cannot read.
     */
    fun portable(stored: String): String {
        if (!stored.startsWith(PREFIX)) return stored
        val plain = open(stored)
        if (plain.isEmpty()) return stored
        return runCatching { legacySeal(plain) }.getOrDefault(stored)
    }

    private fun sealFresh(plain: String): String {
        val sealed = runCatching {
            platformSecretEncrypt(plain.encodeToByteArray(), AAD)?.let { blob ->
                PREFIX + Base64.encode(byteArrayOf(VERSION) + blob)
            }
        }.getOrNull()
        if (sealed != null) return sealed
        // No platform key (desktop/iOS) or the key operation failed:
        // legacy obfuscation, as before. Plaintext only if even that
        // fails, which is the pre-existing last resort on save paths.
        return runCatching { legacySeal(plain) }.getOrDefault(plain)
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
 * caller falls back to the legacy form.
 */
internal expect fun platformSecretEncrypt(plain: ByteArray, aad: ByteArray): ByteArray?

/** Decrypt IV || ciphertext with the device-held key; null if none. */
internal expect fun platformSecretDecrypt(blob: ByteArray, aad: ByteArray): ByteArray?
