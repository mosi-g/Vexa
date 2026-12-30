package dev.vexa.vpn.data.assets

import dev.vexa.vpn.domain.model.GeoFilesSource
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * SHA-256 pins for downloadable geo data (geoip.dat / geosite.dat),
 * pinned in the app source — never fetched from the same release as
 * the data, which would let whoever replaced the data replace the
 * checksum too.
 *
 * A download is only ever made for a (source, file) pair listed here,
 * from the exact release [Pin.tag] (never `latest`), and the bytes are
 * accepted only when their SHA-256 equals [Pin.sha256]. A source with
 * no pin here is refused before any network request: fail closed, the
 * geo files already on the device stay in use. That is currently the
 * case for the Loyalsoldier and Runetfreedom sources — only the
 * FDeghy data bundled in the APK is pinned (same tag and hashes as
 * tools/cores.txt + tools/cores.sha256; tools/check-geo.sh fails the
 * release build if the two copies ever disagree).
 *
 * Updating the geo data therefore means updating the pin in the same
 * change as the bundled copy: bump the tag in tools/cores.txt, run
 * tools/pin-cores.sh, review the hash diff, copy the new tag/hashes
 * here, and refresh app/geo/ with tools/get-cores.sh. Adding a pin
 * for another source is the same review: pick an exact release tag,
 * hash its geoip.dat/geosite.dat from a copy you trust, and add both
 * entries below. See docs/BUILD.md ("Geo data pins").
 *
 * Files the user imports by hand in Settings › Assets are not
 * downloads and are not pinned; they are marked imported and are
 * never silently overwritten by a download.
 */
object GeoPins {

    /** One pinned geo file: exact upstream release + expected hash. */
    data class Pin(
        val tag: String,
        /** Lowercase hex SHA-256 of the file, 64 chars. */
        val sha256: String,
    )

    private val SHA256_HEX = Regex("[0-9a-f]{64}")

    private val PINS: Map<Pair<GeoFilesSource, String>, Pin> = mapOf(
        // FDeghy/Iran-v2ray-rules, the copy bundled in the APK.
        // Keep in sync with tools/cores.txt + tools/cores.sha256
        // (tools/check-geo.sh enforces this in the release workflow).
        (GeoFilesSource.FDeghy to GeoAssets.GEOIP) to Pin(
            tag = "202612251144",
            sha256 = "39336930a1d9c785da3633263353363d6a6c174c42e821fcbbe5e6b12472f946",
        ),
        (GeoFilesSource.FDeghy to GeoAssets.GEOSITE) to Pin(
            tag = "202612251144",
            sha256 = "c6f4733e0f5a5feca7855ca3c78e1511cdb98fe0756b386f4ff5f643ef61c79e",
        ),
        // Loyalsoldier / Runetfreedom: deliberately no pin yet, so
        // downloads from them are refused until a reviewed tag+hash
        // is added here (see the class doc). Do not add a pin copied
        // from an unverified download.
    )

    /** The pin for [name] from [source], or null when unpinned. */
    fun pinFor(source: GeoFilesSource, name: String): Pin? = PINS[source to name]

    /** True when downloads of [name] from [source] are allowed at all. */
    fun isPinned(source: GeoFilesSource, name: String): Boolean =
        pinFor(source, name) != null

    /**
     * Download URL for a pinned file, or null when unpinned. The tag
     * is part of the pin: `latest` is never used, because its bytes
     * are not the bytes the hash was taken from.
     */
    fun downloadUrl(source: GeoFilesSource, name: String): String? {
        val pin = pinFor(source, name) ?: return null
        return "https://github.com/${source.repo}/releases/download/${pin.tag}/$name"
    }

    fun isValidSha256(value: String): Boolean = SHA256_HEX.matches(value)

    /**
     * True only when [computedSha256Hex] is a well-formed hash equal
     * to the pin for (source, name). Unpinned pairs and malformed
     * hashes are false — never "skip the check".
     */
    fun matches(source: GeoFilesSource, name: String, computedSha256Hex: String): Boolean {
        val pin = pinFor(source, name) ?: return false
        val actual = computedSha256Hex.trim().lowercase()
        if (!isValidSha256(actual) || !isValidSha256(pin.sha256)) return false
        return constantTimeEquals(actual, pin.sha256)
    }

    /** [matches] for a downloaded file, hashing it from disk. */
    fun verifyFile(source: GeoFilesSource, name: String, file: File): Boolean =
        file.isFile && file.length() > 0 && matches(source, name, sha256Hex(file))

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Length-checked constant-time comparison for hex digests. */
    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}
