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
    fun shippableNeedsPrimaryAndBackup() {
        assertFalse(SpkiPins.isShippable("api.github.com", listOf(pinA)))
        assertTrue(SpkiPins.isShippable("api.github.com", listOf(pinA, pinB)))
        assertFalse(SpkiPins.isShippable("api.github.com", listOf(pinA, pinA)))
        assertFalse(SpkiPins.isShippable("example.com", listOf(pinA, pinB)))
        assertFalse(SpkiPins.isShippable("dns.google", listOf(pinA, "junk")))
    }
}
