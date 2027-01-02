package dev.vexa.vpn.core

import org.junit.Assert.assertEquals
import org.junit.Test

class DnsProbeRankTest {

    @Test
    fun rankOrderNeverDropsNonAnswerers() {
        // The 2.2.5 regression: only NOERROR answerers reached the
        // core, so real tunnel resolvers (which may not answer a
        // random-label TXT probe) were discarded and every handed
        // resolver was rejected in the MTU scan.
        val candidates = listOf("1.1.1.1", "8.8.8.8", "9.9.9.9")
        assertEquals(
            listOf("8.8.8.8", "1.1.1.1", "9.9.9.9"),
            DnsProbe.rankOrder(candidates, listOf("8.8.8.8")),
        )
    }

    @Test
    fun rankOrderWithNoAnswerersIsTheListItself() {
        val candidates = listOf("1.1.1.1", "8.8.8.8")
        assertEquals(candidates, DnsProbe.rankOrder(candidates, emptyList()))
    }
}
