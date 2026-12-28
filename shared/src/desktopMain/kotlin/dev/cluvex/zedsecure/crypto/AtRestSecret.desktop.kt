package dev.cluvex.zedsecure.crypto

/**
 * Desktop actual for [AtRestSecret]: no device-held key yet.
 *
 * The JVM desktop build runs on Windows/macOS/Linux, whose credential
 * stores (DPAPI, Keychain, Secret Service) have no common API and no
 * dependency in this project wraps them; inventing a key file next to
 * the data would be obfuscation with extra steps. Until a real OS
 * keyring integration lands, desktop keeps the legacy `zsx:` form
 * (see [AtRestSecret.seal]) — unchanged behaviour, honestly labelled
 * as obfuscation rather than encryption at rest. A `ks1:` value
 * copied from Android cannot be opened here; backups and share links
 * are downgraded to the portable form on export so that path works.
 */
internal actual fun platformSecretAvailable(): Boolean = false

internal actual fun platformSecretEncrypt(plain: ByteArray, aad: ByteArray): ByteArray? = null

internal actual fun platformSecretDecrypt(blob: ByteArray, aad: ByteArray): ByteArray? = null
