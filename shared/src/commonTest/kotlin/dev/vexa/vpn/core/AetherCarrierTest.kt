package dev.vexa.vpn.core

import dev.vexa.vpn.domain.model.AetherRouteTarget
import dev.vexa.vpn.domain.model.AetherRouting
import dev.vexa.vpn.domain.model.AetherRoutingState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AetherCarrierTest {

    private var starts = 0
    private var closes = 0

    @BeforeTest
    fun setUp() {
        starts = 0
        closes = 0
        AetherCarrier.closeAll()
        AetherRoutingState.update(AetherRouting())
    }

    @AfterTest
    fun tearDown() {
        AetherCarrier.starter = null
        AetherCarrier.closeAll()
        AetherRoutingState.update(AetherRouting())
    }

    private fun fakeStarter(port: Int = 10808) {
        AetherCarrier.starter = {
            starts++
            AetherCarrier.Handle(port) { closes++ }
        }
    }

    @Test
    fun sectionOffRunsPlainlyWithoutCarrier() = runBlocking {
        fakeStarter()
        val value = AetherCarrier.routed(AetherRouteTarget.Proton) { 42 }
        assertEquals(42, value)
        assertEquals(0, starts)
        // Off: the ordinary sensitive-traffic rule (direct while
        // disconnected in the test process).
        assertNull(
            AetherCarrier.socksPortFor(AetherRouteTarget.Proton, "test"),
        )
    }

    @Test
    fun sectionOnWithoutStarterFailsClosed() = runBlocking {
        AetherCarrier.starter = null
        AetherRoutingState.update(AetherRouting(proton = true))
        var ran = false
        assertFailsWith<AetherCarrier.AetherCarrierException> {
            AetherCarrier.routed(AetherRouteTarget.Proton) { ran = true }
        }
        assertTrue(!ran)
    }

    @Test
    fun sectionOnCarrierRefusingFailsClosed() = runBlocking {
        AetherCarrier.starter = { null }
        AetherRoutingState.update(AetherRouting(windscribe = true))
        var ran = false
        assertFailsWith<AetherCarrier.AetherCarrierException> {
            AetherCarrier.routed(AetherRouteTarget.Windscribe) { ran = true }
        }
        assertTrue(!ran)
    }

    @Test
    fun sectionOnRequestsNameTheCarrierPort() = runBlocking {
        fakeStarter(port = 10999)
        AetherRoutingState.update(AetherRouting(firefox = true))
        // No carrier running yet: a request is refused, not direct.
        assertFailsWith<IllegalStateException> {
            AetherCarrier.socksPortFor(AetherRouteTarget.Firefox, "test")
        }
        AetherCarrier.routed(AetherRouteTarget.Firefox) {
            assertEquals(
                10999,
                AetherCarrier.socksPortFor(AetherRouteTarget.Firefox, "test"),
            )
            // Reentrant: nested routed reuses the same carrier.
            AetherCarrier.routed(AetherRouteTarget.Firefox) {
                assertEquals(1, starts)
            }
        }
        assertEquals(1, starts)
    }

    @Test
    fun carrierStaysWarmForTheNextCall() = runBlocking {
        fakeStarter()
        AetherRoutingState.update(AetherRouting(firefox = true))
        AetherCarrier.routed(AetherRouteTarget.Firefox) { }
        // Linger: still up right after the first call, so the
        // next step of the flow reuses it instead of restarting.
        assertEquals(
            10808, AetherCarrier.activePort(AetherRouteTarget.Firefox),
        )
        AetherCarrier.routed(AetherRouteTarget.Firefox) { }
        assertEquals(1, starts)
        assertEquals(0, closes)
    }

    @Test
    fun setupTestUnavailableWithoutStarter() = runBlocking {
        AetherCarrier.starter = null
        assertEquals(
            AetherCarrier.TestResult.Unavailable,
            AetherCarrier.testConnection(),
        )
    }
}
