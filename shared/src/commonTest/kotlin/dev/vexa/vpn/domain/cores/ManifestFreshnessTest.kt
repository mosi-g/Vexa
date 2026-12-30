package dev.vexa.vpn.domain.cores

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ManifestFreshnessTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = ManifestFreshness.parseIsoUtcMs("2026-12-30T00:00:00Z")!!

    @Test
    fun parsesIsoUtc() {
        assertEquals(0L, ManifestFreshness.parseIsoUtcMs("1970-01-01T00:00:00Z"))
        assertEquals(day, ManifestFreshness.parseIsoUtcMs("1970-01-02T00:00Z"))
        assertEquals(null, ManifestFreshness.parseIsoUtcMs("yesterday"))
        assertEquals(null, ManifestFreshness.parseIsoUtcMs(""))
    }

    @Test
    fun freshWithinWindow() {
        assertEquals(
            ManifestFreshness.Verdict.Fresh,
            ManifestFreshness.check("2026-12-29T00:00:00Z", "", now),
        )
        // 44 days old: still inside the generous window.
        assertEquals(
            ManifestFreshness.Verdict.Fresh,
            ManifestFreshness.check("2026-11-16T00:00:00Z", "", now),
        )
    }

    @Test
    fun staleReplayRefused() {
        assertEquals(
            ManifestFreshness.Verdict.Stale,
            ManifestFreshness.check("2026-10-01T00:00:00Z", "", now),
        )
        assertFailsWith<CoreStoreException.InvalidManifest> {
            ManifestFreshness.requireFresh("2026-10-01T00:00:00Z", "", now)
        }
    }

    @Test
    fun explicitExpiryWins() {
        assertEquals(
            ManifestFreshness.Verdict.Stale,
            ManifestFreshness.check(
                "2026-12-29T00:00:00Z", "2026-12-20T00:00:00Z", now,
            ),
        )
        assertEquals(
            ManifestFreshness.Verdict.Fresh,
            ManifestFreshness.check(
                "2026-12-29T00:00:00Z", "2027-02-12T00:00:00Z", now,
            ),
        )
    }

    @Test
    fun futureAndUnparseableRefused() {
        // 3 days of clock skew is tolerated, 30 is not.
        assertEquals(
            ManifestFreshness.Verdict.Fresh,
            ManifestFreshness.check("2027-01-02T00:00:00Z", "", now),
        )
        assertEquals(
            ManifestFreshness.Verdict.FromFuture,
            ManifestFreshness.check("2027-01-29T00:00:00Z", "", now),
        )
        assertEquals(
            ManifestFreshness.Verdict.Unparseable,
            ManifestFreshness.check("", "", now),
        )
    }
}
