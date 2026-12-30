package dev.vexa.vpn.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AetherPingFilesTest {

    private fun tempDir(): File = Files.createTempDirectory("aether-ping-test").toFile()

    @Test
    fun identityNameDerivesFromConfigName() {
        assertEquals("aether-masque.toml", AetherPingFiles.identityNameFor("aether.toml"))
        assertEquals(
            "aether-36535-masque.toml",
            AetherPingFiles.identityNameFor("aether-36535.toml"),
        )
    }

    // v28: the saved identity was copied as aether-masque.toml
    // beside config aether-<port>.toml, so Aether never found it
    // and provisioned a new MASQUE identity on every ping.
    @Test
    fun preparePlacesSavedIdentityBesidePingConfig() {
        val saved = tempDir()
        val cache = tempDir()
        File(saved, "aether.toml").writeText("config")
        File(saved, "aether-masque.toml").writeText("identity")
        val config = AetherPingFiles.prepare(cache, saved, port = 36535, nowMs = 1_000_000)
        assertEquals("aether-36535.toml", config.name)
        assertEquals("config", config.readText())
        assertEquals(
            "identity",
            File(cache, "aether-36535-masque.toml").readText(),
        )
        // No stale duplicate under the live name, live dir untouched.
        assertFalse(File(cache, "aether-masque.toml").exists())
        assertEquals("identity", File(saved, "aether-masque.toml").readText())
    }

    @Test
    fun prepareReusesProvisionedIdentityWhenNoneSaved() {
        val saved = tempDir()
        val cache = tempDir()
        File(cache, "aether-11111-masque.toml").writeText("provisioned")
        AetherPingFiles.prepare(cache, saved, port = 22222, nowMs = 1_000_000)
        assertEquals(
            "provisioned",
            File(cache, "aether-22222-masque.toml").readText(),
        )
    }

    @Test
    fun sweepRemovesStaleConfigsButKeepsNewestIdentity() {
        val cache = tempDir()
        val now = 30L * 24 * 60 * 60 * 1000
        fun aged(name: String, ageMs: Long) {
            val file = File(cache, name)
            file.writeText("x")
            file.setLastModified(now - ageMs)
        }
        aged("aether-11111.toml", 2L * 60 * 60 * 1000)
        aged("aether-22222.toml", 60_000)
        aged("aether-11111-masque.toml", 20L * 24 * 60 * 60 * 1000)
        aged("aether-22222-masque.toml", 10L * 24 * 60 * 60 * 1000)
        aged("unrelated.txt", 20L * 24 * 60 * 60 * 1000)
        AetherPingFiles.sweepStale(cache, keep = emptySet(), nowMs = now)
        assertFalse(File(cache, "aether-11111.toml").exists())
        assertTrue(File(cache, "aether-22222.toml").exists())
        assertFalse(File(cache, "aether-11111-masque.toml").exists())
        assertTrue(File(cache, "aether-22222-masque.toml").exists())
        assertTrue(File(cache, "unrelated.txt").exists())
    }
}
