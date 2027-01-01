package dev.vexa.vpn.data.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpkiPinsTest {
    private val pinA = "A".repeat(43) + "="
    private val pinB = "B".repeat(43) + "="

    @Test
    fun noPinsShipUntilVerified() {
        // Empty by design: unverified pins must never break traffic.
        assertTrue(SpkiPins.PINS.isEmpty())
        assertEquals(emptyList(), SpkiPins.pinsFor("api.github.com"))
    }

    @Test
    fun verifyInactiveUntilPinsShipThenFailClosed() {
        val pins = mapOf("api.github.com" to listOf(pinA, pinB))
        // No pins recorded for the host: inactive, proceed.
        assertTrue(SpkiPins.verify("api.github.com", listOf(pinA), "2026-12-30"))
        assertTrue(SpkiPins.verify("example.com", listOf(pinA), "2026-12-30", pins))
        // Active pins: leaf or chain (backup) match proceeds,
        // anything else is refused.
        assertTrue(SpkiPins.verify("api.github.com", listOf(pinA), "2026-12-30", pins))
        assertTrue(
            SpkiPins.verify("api.github.com", listOf("C".repeat(43) + "=", pinB), "2026-12-30", pins),
        )
        assertFalse(
            SpkiPins.verify("api.github.com", listOf("C".repeat(43) + "="), "2026-12-30", pins),
        )
        assertFalse(SpkiPins.verify("api.github.com", emptyList(), "2026-12-30", pins))
        // Past expiry the set stops enforcing (fail-open by design,
        // so a missed rotation cannot brick the app forever).
        assertTrue(
            SpkiPins.verify(
                "api.github.com", emptyList(), "2028-01-01", pins,
                expiry = "2027-12-31",
            ),
        )
        // A single-pin set is unshippable and stays inactive.
        assertTrue(
            SpkiPins.verify(
                "api.github.com", emptyList(), "2026-12-30",
                mapOf("api.github.com" to listOf(pinA)),
            ),
        )
    }

    @Test
    fun shippableNeedsPrimaryAndBackup() {
        assertFalse(SpkiPins.isShippable("api.github.com", listOf(pinA)))
        assertTrue(SpkiPins.isShippable("api.github.com", listOf(pinA, pinB)))
        assertFalse(SpkiPins.isShippable("api.github.com", listOf(pinA, pinA)))
        assertFalse(SpkiPins.isShippable("example.com", listOf(pinA, pinB)))
        assertFalse(SpkiPins.isShippable("dns.google", listOf(pinA, "junk")))
    }
}
