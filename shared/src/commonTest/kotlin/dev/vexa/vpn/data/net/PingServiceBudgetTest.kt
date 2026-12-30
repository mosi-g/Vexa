package dev.vexa.vpn.data.net

import dev.vexa.vpn.domain.config.AetherProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PingServiceBudgetTest {

    // v29: over-Aether Proton connected and verified, but every
    // real-delay ping read Timeout. The probe's fixed 8s socket
    // timeout was shorter than the sidecar's DNS deadline, and the
    // 15s cap could not fit process start + a cold attempt + a
    // warm one. Budgets must fit two attempts and exceed the 4s
    // sidecar DNS timeout with handshake/TLS headroom.
    @Test
    fun carrierAndUdpBudgetsFitColdTunnelProbe() {
        for ((carrier, udp) in listOf(true to true, true to false, false to true)) {
            val (attemptMs, limitMs) = PingService.probeBudget(carrier, udp)
            assertTrue(attemptMs > 4_000, "attempt budget must exceed DNS timeout")
            assertTrue(
                limitMs >= 2L * attemptMs + 5_000,
                "cap must fit process start + two attempts",
            )
        }
        val (plainAttempt, plainLimit) =
            PingService.probeBudget(carrier = false, udp = false)
        assertTrue(plainLimit >= 2L * plainAttempt)
    }

    // One batch, one carrier: default-equivalent unnormalized
    // settings and the synthetic normalized default must group
    // together instead of starting two carriers.
    @Test
    fun normalizedCarrierSettingsGroupTogether() {
        val raw = AetherProfile(echDns = "udp://1.1.1.1")
        assertEquals(AetherProfile().normalized(), raw.normalized())
    }
}
