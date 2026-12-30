package dev.vexa.vpn.ui.cores

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoreDisplayOrderTest {
    @Test
    fun requiredCoresLeadInOrder() {
        val ids = listOf(
            "xray", "singbox", "psiphon", "tor", "geph", "lantern",
            "aether", "dnstt", "cottendns", "masterdns", "rakhsh",
            "openconnect", "hev", "zeptun",
        )
        val sorted = CoreDisplayOrder.sorted(ids) { it }
        assertEquals(listOf("zeptun", "xray", "singbox", "hev"), sorted.take(4))
        // The rest keep their catalog order.
        assertEquals(ids - setOf("zeptun", "xray", "singbox", "hev"), sorted.drop(4))
    }

    @Test
    fun requiredTagOnlyForTheFour() {
        assertTrue(CoreDisplayOrder.isRequired("zeptun"))
        assertTrue(CoreDisplayOrder.isRequired("xray"))
        assertTrue(CoreDisplayOrder.isRequired("singbox"))
        assertTrue(CoreDisplayOrder.isRequired("hev"))
        assertFalse(CoreDisplayOrder.isRequired("aether"))
    }
}
