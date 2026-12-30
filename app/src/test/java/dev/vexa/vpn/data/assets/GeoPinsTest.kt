package dev.vexa.vpn.data.assets

import dev.vexa.vpn.domain.model.GeoFilesSource
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pinned SHA-256 gate for downloadable geo data (see GeoPins). */
class GeoPinsTest {

    @Test
    fun bundledSourceIsPinnedToExactTagAndHash() {
        for (name in GeoAssets.FILES) {
            val pin = GeoPins.pinFor(GeoFilesSource.FDeghy, name)
            assertNotNull("missing pin for $name", pin)
            assertTrue(GeoPins.isValidSha256(pin!!.sha256))
            assertTrue(pin.tag.isNotBlank())
            assertTrue(GeoPins.matches(GeoFilesSource.FDeghy, name, pin.sha256))
            // Case/whitespace from a computed digest is normalised.
            assertTrue(
                GeoPins.matches(
                    GeoFilesSource.FDeghy, name, "  " + pin.sha256.uppercase() + " ",
                ),
            )
            val url = GeoPins.downloadUrl(GeoFilesSource.FDeghy, name)
            assertEquals(
                "https://github.com/FDeghy/Iran-v2ray-rules/releases/" +
                    "download/${pin.tag}/$name",
                url,
            )
            assertFalse(url!!.contains("latest"))
        }
    }

    @Test
    fun wrongOrMalformedHashIsRefused() {
        val pin = GeoPins.pinFor(GeoFilesSource.FDeghy, GeoAssets.GEOIP)!!
        val wrong = (if (pin.sha256.first() == '0') '1' else '0') + pin.sha256.drop(1)
        assertFalse(GeoPins.matches(GeoFilesSource.FDeghy, GeoAssets.GEOIP, wrong))
        // The other file's hash is not this file's hash.
        val other = GeoPins.pinFor(GeoFilesSource.FDeghy, GeoAssets.GEOSITE)!!
        assertFalse(GeoPins.matches(GeoFilesSource.FDeghy, GeoAssets.GEOIP, other.sha256))
        for (bad in listOf("", "not-a-hash", pin.sha256.dropLast(1), "z".repeat(64))) {
            assertFalse(GeoPins.matches(GeoFilesSource.FDeghy, GeoAssets.GEOIP, bad))
        }
    }

    @Test
    fun unpinnedSourceOrFileIsRefusedBeforeDownload() {
        // No reviewed pin yet: no URL, no match, whatever the hash.
        for (source in listOf(GeoFilesSource.Loyalsoldier, GeoFilesSource.Runetfreedom)) {
            for (name in GeoAssets.FILES) {
                assertNull(GeoPins.pinFor(source, name))
                assertNull(GeoPins.downloadUrl(source, name))
                assertFalse(GeoPins.matches(source, name, "a".repeat(64)))
            }
        }
        assertNull(GeoPins.downloadUrl(GeoFilesSource.FDeghy, "geoip6.dat"))
        assertNull(GeoPins.downloadUrl(GeoFilesSource.FDeghy, "../geoip.dat"))
        assertFalse(GeoPins.matches(GeoFilesSource.FDeghy, "../geoip.dat", "a".repeat(64)))
    }

    @Test
    fun sha256AndVerifyFile() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            GeoPins.sha256Hex("abc".toByteArray(Charsets.UTF_8)),
        )
        val dir = Files.createTempDirectory("geopins-test").toFile()
        val file = File(dir, "geoip.dat").apply { writeText("not the pinned geo data") }
        assertEquals(GeoPins.sha256Hex(file), GeoPins.sha256Hex(file.readBytes()))
        assertFalse(GeoPins.verifyFile(GeoFilesSource.FDeghy, GeoAssets.GEOIP, file))
        assertFalse(
            GeoPins.verifyFile(
                GeoFilesSource.FDeghy, GeoAssets.GEOIP, File(dir, "missing.dat"),
            ),
        )
        assertFalse(GeoPins.verifyFile(GeoFilesSource.Loyalsoldier, GeoAssets.GEOIP, file))
    }
}
