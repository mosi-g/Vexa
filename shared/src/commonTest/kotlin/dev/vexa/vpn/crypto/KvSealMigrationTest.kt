package dev.vexa.vpn.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Dummy-data migration test for the full-KV seal sweep.
 *
 * A fake cipher stands in for Android Keystore (unavailable on the
 * host): it "seals" as `ks2:` + reversed plaintext tagged with the
 * slot key, and opening with the wrong slot (the AAD analogue) or
 * a tampered body fails. The properties under test are the sweep
 * contract itself: legacy profiles/subscriptions/SSH values end up
 * sealed and readable, originals are replaced only after a proven
 * round-trip, and a seal failure leaves the original bytes intact
 * with no plaintext/obfuscation fallback written.
 */
class KvSealMigrationTest {
    private fun fakeSeal(key: String, plain: String): String =
        "ks2:" + key + "|" + plain.reversed()

    private fun fakeOpen(key: String, sealed: String): String {
        check(sealed.startsWith("ks2:$key|")) { "wrong slot or tampered" }
        return sealed.removePrefix("ks2:$key|").reversed()
    }

    private fun dummyStore(): MutableMap<String, String> = mutableMapOf(
        // Legacy plaintext, as 2.0.3 stored them.
        "profiles" to """[{"id":"p1","name":"dummy","link":"vless://uuid@host:443#x"}]""",
        "subscriptions" to """[{"id":"s1","url":"https://example.invalid/sub?token=dummy"}]""",
        "active_id" to "p1",
        "ssh_host_keys" to """{"host:22":[{"fingerprint":"SHA256:dummy"}]}""",
        "proton_auth_s1" to "zsx:dummy-legacy-obfuscated",
        // Already sealed by a previous sweep.
        "geph_secret_s1" to fakeSeal("geph_secret_s1", "dummy-geph-secret"),
    )

    private fun sweep(
        store: MutableMap<String, String>,
        seal: (String, String) -> String = ::fakeSeal,
    ): KvSealMigration.Report = KvSealMigration.sweep(
        entries = store.map { KvSealMigration.Entry(it.key, it.value) },
        isCurrent = { it.startsWith("ks2:") },
        openLegacy = { _, stored ->
            // Legacy plaintext passes through; the dummy zsx value
            // opens to its payload.
            if (stored.startsWith("zsx:")) stored.removePrefix("zsx:") else stored
        },
        seal = seal,
        openSealed = ::fakeOpen,
        replace = { key, sealed -> store[key] = sealed },
    )

    @Test
    fun dummyLegacyDataMigratesAndStaysReadable() {
        val store = dummyStore()
        val before = store.toMap()
        val report = sweep(store)

        assertTrue(report.complete, "failures: ${report.failures}")
        assertEquals(listOf("geph_secret_s1"), report.alreadyCurrent)
        assertEquals(
            setOf("profiles", "subscriptions", "active_id", "ssh_host_keys", "proton_auth_s1"),
            report.migrated.toSet(),
        )
        // Everything at rest is sealed now; no plaintext remains.
        assertTrue(store.values.all { it.startsWith("ks2:") })
        assertFalse(store.values.any { it.contains("vless://") })
        assertFalse(store.values.any { it.contains("token=dummy") })
        // And every value still opens to exactly what it was.
        assertEquals(before["profiles"], fakeOpen("profiles", store.getValue("profiles")))
        assertEquals(before["subscriptions"], fakeOpen("subscriptions", store.getValue("subscriptions")))
        assertEquals(before["ssh_host_keys"], fakeOpen("ssh_host_keys", store.getValue("ssh_host_keys")))
        assertEquals("dummy-legacy-obfuscated", fakeOpen("proton_auth_s1", store.getValue("proton_auth_s1")))
        assertEquals("dummy-geph-secret", fakeOpen("geph_secret_s1", store.getValue("geph_secret_s1")))
    }

    @Test
    fun sweepIsIdempotent() {
        val store = dummyStore()
        sweep(store)
        val sealedOnce = store.toMap()
        val report = sweep(store)
        assertTrue(report.complete)
        assertTrue(report.migrated.isEmpty())
        assertEquals(store.keys.toSet(), report.alreadyCurrent.toSet())
        assertEquals(sealedOnce, store)
    }

    @Test
    fun sealFailureKeepsOriginalAndWritesNoFallback() {
        val store = dummyStore()
        val profilesBefore = store.getValue("profiles")
        val report = sweep(store) { key, plain ->
            if (key == "profiles") throw SealException("keystore unavailable (dummy)")
            fakeSeal(key, plain)
        }

        assertFalse(report.complete)
        assertEquals(listOf("profiles"), report.failures)
        // The failed entry is byte-identical to before — not
        // plaintext-rewritten, not obfuscated, not blanked — so
        // profiles cannot be lost by a failed migration, and the
        // next sweep can retry it.
        assertEquals(profilesBefore, store.getValue("profiles"))
        // Other entries still migrated.
        assertTrue(store.getValue("subscriptions").startsWith("ks2:"))
        // Retry with a working seal completes the job.
        val retry = sweep(store)
        assertTrue(retry.complete)
        assertEquals(profilesBefore, fakeOpen("profiles", store.getValue("profiles")))
    }

    @Test
    fun roundTripMismatchNeverReplacesOriginal() {
        val store = dummyStore()
        val before = store.toMap()
        // A seal that produces current-looking output which does
        // not open back to the plaintext (corrupt Keystore op).
        val report = sweep(store) { key, _ -> "ks2:$key|garbage" }
        assertEquals(
            setOf("profiles", "subscriptions", "active_id", "ssh_host_keys", "proton_auth_s1"),
            report.failures.toSet(),
        )
        assertEquals(before, store)
    }

    @Test
    fun sealedBlobTransplantedToAnotherKeyDoesNotOpen() {
        val store = dummyStore()
        sweep(store)
        // Copying the profiles blob over subscriptions (slot/AAD
        // mismatch) must fail, not transplant the secret.
        val transplanted = store.getValue("profiles")
        val opened = runCatching { fakeOpen("subscriptions", transplanted) }
        assertTrue(opened.isFailure)
    }

    @Test
    fun replaceFailureIsReportedAndOriginalKept() {
        val store = dummyStore()
        val before = store.toMap()
        val report = KvSealMigration.sweep(
            entries = store.map { KvSealMigration.Entry(it.key, it.value) },
            isCurrent = { it.startsWith("ks2:") },
            openLegacy = { _, stored -> stored },
            seal = ::fakeSeal,
            openSealed = ::fakeOpen,
            replace = { key, _ -> throw SealException("disk full (dummy) for $key") },
        )
        assertFalse(report.complete)
        assertEquals(before, store)
    }
}
