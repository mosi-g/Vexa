package dev.vexa.vpn.core

/**
 * Pure logic for the release signing-certificate pin.
 *
 * Pins arrive at build time (BuildConfig.RELEASE_CERT_SHA256, from
 * -Pvexa.releaseCertSha256) as a comma/space separated list of
 * SHA-256 certificate fingerprints, hex with optional colons.
 * Empty or malformed input means "no pin configured" and the check
 * stays inert; a malformed entry is dropped, never guessed at.
 * Debug builds never mismatch: their signing key is not the
 * release key by design.
 */
object CertPinLogic {

    private val HEX_64 = Regex("[0-9a-f]{64}")

    fun parsePins(raw: String?): Set<String> =
        raw.orEmpty()
            .split(',', ' ', ';', '\n')
            .map { it.replace(":", "").trim().lowercase() }
            .filter { HEX_64.matches(it) }
            .toSet()

    fun isMismatch(pins: Set<String>, actual: String?, isDebugBuild: Boolean): Boolean {
        if (isDebugBuild) return false
        if (pins.isEmpty()) return false
        val normalized = actual?.replace(":", "")?.trim()?.lowercase() ?: return false
        if (!HEX_64.matches(normalized)) return false
        return normalized !in pins
    }
}
