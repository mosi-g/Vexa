package dev.vexa.vpn.domain.model

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DohRoutingTest {

    @AfterTest
    fun restoreState() {
        DohRoutingState.update(DohRouting(), overAether = false)
        DohRoutingState.lastProvider = null
    }

    @Test
    fun defaultsAreCoreDownloadsOnly() {
        // The one remaining DoH switch: core downloads, on by
        // default. There is no routing left for subscriptions or
        // accounts to enable, even from an old stored setting.
        assertTrue(DohRouting().cores)
        assertFalse(DohRouting(cores = false).cores)
    }

    @Test
    fun stateDelegatesToCurrentRouting() {
        DohRoutingState.update(DohRouting(cores = false), overAether = true)
        assertEquals(DohRouting(cores = false), DohRoutingState.current)
        assertTrue(DohRoutingState.overAether)
        DohRoutingState.update(DohRouting())
        assertTrue(DohRoutingState.current.cores)
        // overAether is untouched when not passed.
        assertTrue(DohRoutingState.overAether)
    }
}
