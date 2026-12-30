package dev.vexa.vpn.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RouteFailoverTest {
    @Test
    fun dohRetriesBoundedRoundsWithBackoff() {
        assertTrue(RouteFailover.dohShouldRetry(0))
        assertTrue(RouteFailover.dohShouldRetry(RouteFailover.DOH_ROUNDS - 1))
        assertFalse(RouteFailover.dohShouldRetry(RouteFailover.DOH_ROUNDS))
        assertEquals(2_000L, RouteFailover.dohBackoffMs(1))
        assertEquals(4_000L, RouteFailover.dohBackoffMs(2))
        assertEquals(8_000L, RouteFailover.dohBackoffMs(99))
    }

    @Test
    fun carrierRotatesFromChosenAndWraps() {
        assertEquals(1, RouteFailover.carrierIndex(chosenIndex = 1, candidateCount = 3, attempt = 0))
        assertEquals(2, RouteFailover.carrierIndex(chosenIndex = 1, candidateCount = 3, attempt = 1))
        assertEquals(0, RouteFailover.carrierIndex(chosenIndex = 1, candidateCount = 3, attempt = 2))
        assertEquals(1, RouteFailover.carrierIndex(chosenIndex = 1, candidateCount = 3, attempt = 3))
    }

    @Test
    fun carrierFallsBackToFirstOrSynthetic() {
        assertEquals(0, RouteFailover.carrierIndex(chosenIndex = -1, candidateCount = 2, attempt = 0))
        assertEquals(1, RouteFailover.carrierIndex(chosenIndex = 9, candidateCount = 2, attempt = 1))
        assertEquals(-1, RouteFailover.carrierIndex(chosenIndex = 0, candidateCount = 0, attempt = 5))
    }

    @Test
    fun failoverStateCountsAndResets() {
        RouteFailoverState.reset()
        RouteFailoverState.noteCarrierFailure()
        RouteFailoverState.noteCarrierFailure()
        assertEquals(2, RouteFailoverState.carrierAttempt)
        RouteFailoverState.reset()
        assertEquals(0, RouteFailoverState.carrierAttempt)
    }
}
