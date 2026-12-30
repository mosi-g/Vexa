package dev.vexa.vpn.core.store

import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CoreStoreLogicTest {

    private fun tempDir(): File = Files.createTempDirectory("corestore-test").toFile()

    private fun zipOf(dir: File, name: String, entries: Map<String, String>): File {
        val zip = File(dir, name)
        ZipOutputStream(zip.outputStream()).use { out ->
            for ((entryName, content) in entries) {
                out.putNextEntry(ZipEntry(entryName))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
        return zip
    }

    private fun item(version: String = "1.0", entry: String = "xray") =
        CoreStoreLogic.CatalogItem(
            id = "xray",
            version = version,
            kind = CoreStoreLogic.Kind.EXEC,
            entry = entry,
            asset = "xray.zip",
            sha256 = "a".repeat(64),
        )

    @Test
    fun manifestDropsUnsafeEntries() {
        val manifest = """
            {"schema":1,"items":[
              {"id":"xray","version":"v1","kind":"exec","entry":"xray",
               "asset":"xray.zip","sha256":"${"a".repeat(64)}","sizeBytes":10},
              {"id":"evil","version":"v1","kind":"exec","entry":"../x",
               "asset":"evil.zip","sha256":"${"b".repeat(64)}"},
              {"id":"evil2","version":"v1","kind":"exec","entry":"x",
               "asset":"https://example.com/x.zip","sha256":"${"c".repeat(64)}"},
              {"id":"evil3","version":"v1","kind":"exec","entry":"x",
               "asset":"x.zip","sha256":"not-a-hash"},
              {"id":"xray","version":"v2","kind":"exec","entry":"xray",
               "asset":"xray.zip","sha256":"${"d".repeat(64)}"}
            ]}
        """.trimIndent()
        val parsed = CoreStoreLogic.parseManifest(manifest)
        assertEquals(listOf("xray"), parsed.map { it.id })
        assertEquals("v1", parsed.single().version)
    }

    @Test
    fun installSwapKeepsPrevAndRollbackRestores() {
        val root = tempDir()
        val staging1 = File(root, "staging1").apply { mkdirs() }
        File(staging1, "xray").writeText("v1-binary")
        val first = CoreStoreLogic.swapIn(root, item("1.0"), staging1, now = 1)
        assertEquals("1.0", first.version)
        assertEquals(
            "v1-binary",
            CoreStoreLogic.entryFile(root, first)?.readText(),
        )

        val staging2 = File(root, "staging2").apply { mkdirs() }
        File(staging2, "xray").writeText("v2-binary")
        val second = CoreStoreLogic.swapIn(root, item("2.0"), staging2, now = 2)
            .copy(prevVersion = "1.0", prevEntry = "xray")
        assertEquals("v2-binary", CoreStoreLogic.entryFile(root, second)?.readText())
        assertEquals(
            "v1-binary",
            File(CoreStoreLogic.prevDir(root, "xray"), "xray").readText(),
        )

        assertTrue(CoreStoreLogic.swapCurrentAndPrev(root, "xray"))
        val rolledBack = second.copy(version = "1.0", prevVersion = "2.0")
        assertEquals("v1-binary", CoreStoreLogic.entryFile(root, rolledBack)?.readText())
    }

    @Test
    fun notInstalledGateIsExplicit() {
        val root = tempDir()
        assertNull(CoreStoreLogic.entryFile(root, null))
        try {
            CoreStoreLogic.requireEntry(root, null, "xray")
            fail("expected CoreNotInstalledException")
        } catch (e: CoreStoreLogic.CoreNotInstalledException) {
            assertTrue(e.message!!.contains("core not installed: xray"))
        }
    }

    @Test
    fun quarantineRollsBackToPrevAndGatesCrashedVersion() {
        val root = tempDir()
        val staging1 = File(root, "s1").apply { mkdirs() }
        File(staging1, "librakhsh_jni.so").writeText("v1")
        CoreStoreLogic.swapIn(
            root,
            item("1.0", entry = "librakhsh_jni.so").copy(id = "rakhsh"),
            staging1, now = 1,
        )
        val staging2 = File(root, "s2").apply { mkdirs() }
        File(staging2, "librakhsh_jni.so").writeText("v2")
        val installed = CoreStoreLogic.swapIn(
            root,
            item("2.0", entry = "librakhsh_jni.so").copy(id = "rakhsh"),
            staging2, now = 2,
        ).copy(prevVersion = "1.0", prevEntry = "librakhsh_jni.so")

        val after = CoreStoreLogic.quarantine(root, installed, "crash")
        assertEquals("1.0", after.version)
        assertEquals("2.0", after.quarantinedVersion)
        assertFalse(after.quarantined)
        assertEquals("v1", CoreStoreLogic.entryFile(root, after)?.readText())

        // No prev: the crashed version itself is gated.
        val noPrev = installed.copy(prevVersion = null)
        val gated = CoreStoreLogic.quarantine(root, noPrev, "crash")
        assertTrue(gated.quarantined)
        assertNull(CoreStoreLogic.entryFile(root, gated))
    }

    @Test
    fun unpackRejectsZipSlip() {
        val dir = tempDir()
        val zip = zipOf(dir, "evil.zip", mapOf("../escape" to "x", "xray" to "y"))
        try {
            CoreStoreLogic.unpackZip(zip, File(dir, "staging"))
            fail("expected zip-slip rejection")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("unsafe path"))
        }
        assertFalse(File(dir, "escape").exists())
    }

    @Test
    fun unpackAndVerifyStaged() {
        val dir = tempDir()
        val zip = zipOf(dir, "xray.zip", mapOf("xray" to "binary", "geoip.dat" to "geo"))
        val staging = File(dir, "staging")
        CoreStoreLogic.unpackZip(zip, staging)
        CoreStoreLogic.verifyStaged(staging, item().copy(files = listOf("geoip.dat")))
        assertTrue(File(staging, "xray").canExecute())
        try {
            CoreStoreLogic.verifyStaged(staging, item().copy(files = listOf("missing.so")))
            fail("expected missing-file rejection")
        } catch (e: IllegalStateException) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun installedRoundTrip() {
        val installed = mapOf(
            "xray" to CoreStoreLogic.InstalledCore(
                id = "xray", version = "2.0", sha256 = "a".repeat(64),
                entry = "xray", installedAt = 42,
                prevVersion = "1.0", prevEntry = "xray",
                quarantinedVersion = "3.0", quarantineReason = "crash",
            ),
        )
        val parsed = CoreStoreLogic.parseInstalled(CoreStoreLogic.encodeInstalled(installed))
        assertEquals(installed, parsed)
    }

    @Test
    fun sha256MatchesKnownVector() {
        val dir = tempDir()
        val file = File(dir, "abc").apply { writeText("abc") }
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            CoreStoreLogic.sha256Hex(file),
        )
    }
}
