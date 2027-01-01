package dev.vexa.vpn

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import dev.vexa.vpn.crypto.SealException
import dev.vexa.vpn.platform.AndroidKeyValueStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device dummy-data migration test for full KV sealing: legacy
 * plaintext profiles/subscriptions/SSH values (2.0.3 layout) must
 * be swept to `ks2:` Keystore blobs on first construction, stay
 * readable, leave no plaintext behind, and a transplanted/tampered
 * blob must fail closed without being overwritten.
 */
@RunWith(AndroidJUnit4::class)
@SmallTest
class KvSealMigrationDeviceTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val prefsName = "vexa_kv_seal_test"
    private val profiles = """[{"id":"p1","name":"dummy","link":"vless://uuid@host:443#x"}]"""
    private val subscriptions = """[{"id":"s1","url":"https://example.invalid/sub?token=dummy"}]"""
    private val sshKeys = """{"host:22":[{"fingerprint":"SHA256:dummy"}]}"""

    @Before
    fun seedLegacyLayout() {
        cleanup()
        // 2.0.3 layout: small strings plaintext in prefs, large
        // strings plaintext in filesDir/kv/<name>/*.val.
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            .putString("subscriptions", subscriptions)
            .putString("active_id", "p1")
            .commit()
        val legacyDir = File(context.filesDir, "kv/$prefsName").apply { mkdirs() }
        File(legacyDir, "profiles.val").writeText(profiles)
        File(legacyDir, "ssh_host_keys.val").writeText(sshKeys)
    }

    @After
    fun cleanup() {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "kv/$prefsName").deleteRecursively()
        File(context.noBackupFilesDir, "kv/$prefsName").deleteRecursively()
    }

    @Test
    fun legacyDummyDataIsSealedAndReadable() {
        val store = AndroidKeyValueStore(context, prefsName)

        assertEquals(profiles, store.getString("profiles"))
        assertEquals(subscriptions, store.getString("subscriptions"))
        assertEquals("p1", store.getString("active_id"))
        assertEquals(sshKeys, store.getString("ssh_host_keys"))

        // No plaintext remains anywhere in the legacy locations.
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        assertFalse(prefs.contains("subscriptions"))
        assertFalse(prefs.contains("active_id"))
        assertFalse(File(context.filesDir, "kv/$prefsName/profiles.val").exists())
        assertFalse(File(context.filesDir, "kv/$prefsName/ssh_host_keys.val").exists())

        // Sealed blobs live in noBackup and carry no plaintext.
        val sealedDir = File(context.noBackupFilesDir, "kv/$prefsName")
        for (name in listOf("profiles", "subscriptions", "active_id", "ssh_host_keys")) {
            val raw = File(sealedDir, "$name.val").readText()
            assertTrue("$name not ks2", raw.startsWith("ks2:"))
            assertFalse(raw.contains("vless://"))
            assertFalse(raw.contains("token=dummy"))
        }

        // A fresh store (next app start) reads the same values and
        // the sweep is a no-op.
        val reopened = AndroidKeyValueStore(context, prefsName)
        assertEquals(profiles, reopened.getString("profiles"))
        assertEquals(subscriptions, reopened.getString("subscriptions"))
    }

    @Test
    fun newWritesAreSealedAndRemoveWorks() {
        val store = AndroidKeyValueStore(context, prefsName)
        store.putString("extra:dummy", "checkpoint-value")
        val raw = File(context.noBackupFilesDir, "kv/$prefsName/extra_dummy.val").readText()
        assertTrue(raw.startsWith("ks2:"))
        assertFalse(raw.contains("checkpoint-value"))
        assertEquals("checkpoint-value", store.getString("extra:dummy"))
        store.remove("extra:dummy")
        assertNull(store.getString("extra:dummy"))
    }

    @Test
    fun transplantedBlobFailsClosedAndIsNotOverwritten() {
        val store = AndroidKeyValueStore(context, prefsName)
        val sealedDir = File(context.noBackupFilesDir, "kv/$prefsName")
        // Transplant profiles blob onto subscriptions (AAD slot
        // mismatch): read must fail closed, and a later write must
        // refuse to overwrite the unreadable blob.
        File(sealedDir, "profiles.val").copyTo(File(sealedDir, "subscriptions.val"), overwrite = true)
        val reopened = AndroidKeyValueStore(context, prefsName)
        assertNull(reopened.getString("subscriptions"))
        try {
            reopened.putString("subscriptions", "[]")
            fail("write to unreadable sealed key must be refused")
        } catch (expected: SealException) {
            // expected
        }
        // Explicit remove is the escape hatch.
        reopened.remove("subscriptions")
        reopened.putString("subscriptions", "[]")
        assertEquals("[]", reopened.getString("subscriptions"))
    }
}
