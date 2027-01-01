package dev.vexa.vpn.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AtRestSecretFormatTest {
    @Test
    fun aadBindsValueToItsSlot() {
        val profiles = AtRestSecret.aadFor("kv:vexa_configs:profiles")
        val subs = AtRestSecret.aadFor("kv:vexa_configs:subscriptions")
        val ssh = AtRestSecret.aadFor("kv:vexa_ssh_keys:ssh_host_keys")
        assertFalse(profiles.contentEquals(subs))
        assertFalse(profiles.contentEquals(ssh))
        assertTrue(profiles.contentEquals(AtRestSecret.aadFor("kv:vexa_configs:profiles")))
    }

    @Test
    fun storedFormsAreClassified() {
        assertTrue(AtRestSecret.isCurrent("ks2:AAAA"))
        assertFalse(AtRestSecret.isCurrent("ks1:AAAA"))
        assertTrue(AtRestSecret.isSealed("ks2:AAAA"))
        assertTrue(AtRestSecret.isSealed("ks1:AAAA"))
        assertTrue(AtRestSecret.isSealed("zsx:AAAA"))
        assertFalse(AtRestSecret.isSealed("""[{"id":"p1"}]"""))
        assertTrue(AtRestSecret.needsMigration("ks1:AAAA"))
        assertTrue(AtRestSecret.needsMigration("zsx:AAAA"))
        assertFalse(AtRestSecret.needsMigration("ks2:AAAA"))
        assertFalse(AtRestSecret.needsMigration("plaintext"))
    }

    @Test
    fun legacyPlaintextOpensUnchangedForMigration() {
        assertEquals("dummy-plain", AtRestSecret.open("dummy-plain", "kv:x:y"))
    }

    @Test
    fun unreadableSealedValueOpensBlankAndReports() {
        val before = SealAlerts.count.value
        assertEquals("", AtRestSecret.open("ks2:not-valid-base64!!!", "kv:x:profiles"))
        assertTrue(SealAlerts.count.value > before)
        assertEquals("kv:x:profiles", SealAlerts.latest.value?.detail)
    }

    @Test
    fun migratedLeavesNonLegacyUntouched() {
        assertEquals("ks2:AAAA", AtRestSecret.migrated("ks2:AAAA"))
        assertEquals("plain", AtRestSecret.migrated("plain"))
        assertEquals("", AtRestSecret.migrated(""))
    }

    @Test
    fun portableIsTheOnlyZsxWriterAndRoundTrips() {
        val portable = AtRestSecret.portable("dummy-password")
        assertTrue(portable.startsWith("zsx:"))
        assertEquals("dummy-password", AtRestSecret.open(portable))
        assertEquals("", AtRestSecret.portable(""))
        // Already portable stays as-is.
        assertEquals(portable, AtRestSecret.portable(portable))
    }

    @Test
    fun sealNeverFallsBackToWeakerForm() {
        // On a host without Android Keystore the seal must throw
        // (explicit error); on a device it must produce ks2: that
        // round-trips under its slot and no other. Either way the
        // result is never zsx: obfuscation or plaintext.
        val result = runCatching {
            AtRestSecret.sealRaw("dummy-secret", "kv:vexa_configs:profiles")
        }
        result.onSuccess { sealed ->
            assertTrue(sealed.startsWith("ks2:"))
            assertEquals(
                "dummy-secret",
                AtRestSecret.openStrict(sealed, "kv:vexa_configs:profiles"),
            )
            assertEquals(
                "",
                AtRestSecret.open(sealed, "kv:vexa_configs:subscriptions"),
            )
        }.onFailure { error ->
            assertTrue(error is SealException, "unexpected failure: $error")
        }
    }
}
