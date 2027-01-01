package dev.vexa.vpn.core

/**
 * Pure logic for the release signing-certificate pin.
 *
 * Pins arrive at build time (BuildConfig.RELEASE_CERT_SHA256, from
 * -Pvexa.releaseCertSha256) as a comma/space separated list of
 * SHA-256 certificate fingerprints, hex with optional colons.
 * At runtime a malformed entry is dropped, never guessed at, and
 * debug builds never mismatch (their signing key is not the
 * release key by design). At build time the pin is now mandatory
 * for release packaging: app/build.gradle.kts fails assemble/
 * bundle/packageRelease when -Pvexa.releaseCertSha256 is missing,
 * empty, or malformed ([isValidPinSet] mirrors that rule), so a
 * release can no longer silently ship with the check inert.
 */
object CertPinLogic {

    private val HEX_64 = Regex("[0-9a-f]{64}")

    fun parsePins(raw: String?): Set<String> =
        raw.orEmpty()
            .split(',', ' ', ';', '\n')
            .map { it.replace(":", "").trim().lowercase() }
            .filter { HEX_64.matches(it) }
            .toSet()

    /**
     * Build-time rule (mirrored in app/build.gradle.kts): the raw
     * property must carry at least one pin and every entry must be
     * a well-formed SHA-256 fingerprint. Empty/malformed = invalid.
     */
    fun isValidPinSet(raw: String?): Boolean {
        val entries = raw.orEmpty()
            .split(',', ' ', ';', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return entries.isNotEmpty() && entries.all {
            HEX_64.matches(it.replace(":", "").lowercase())
        }
    }

    fun isMismatch(pins: Set<String>, actual: String?, isDebugBuild: Boolean): Boolean {
        if (isDebugBuild) return false
        if (pins.isEmpty()) return false
        val normalized = actual?.replace(":", "")?.trim()?.lowercase() ?: return false
        if (!HEX_64.matches(normalized)) return false
        return normalized !in pins
    }
}
