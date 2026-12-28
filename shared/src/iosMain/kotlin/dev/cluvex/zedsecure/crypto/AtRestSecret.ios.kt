package dev.cluvex.zedsecure.crypto

/**
 * iOS actual for [AtRestSecret]: no device-held key yet.
 *
 * The iOS equivalent would be a Keychain-held key (ideally Secure
 * Enclave) via Security-framework cinterop, which this codebase does
 * not currently use anywhere and which cannot be exercised without an
 * iOS build/device. Shipping untested cinterop for the one path that
 * guards every stored secret risks locking users out of their
 * sessions, so iOS keeps the legacy `zsx:` form (see
 * [AtRestSecret.seal]) — unchanged behaviour, honestly labelled as
 * obfuscation rather than encryption at rest. A `ks1:` value copied
 * from Android cannot be opened here; backups and share links are
 * downgraded to the portable form on export so that path works.
 */
internal actual fun platformSecretAvailable(): Boolean = false

internal actual fun platformSecretEncrypt(plain: ByteArray, aad: ByteArray): ByteArray? = null

internal actual fun platformSecretDecrypt(blob: ByteArray, aad: ByteArray): ByteArray? = null
