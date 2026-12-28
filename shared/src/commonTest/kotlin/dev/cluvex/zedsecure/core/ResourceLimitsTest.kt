package dev.cluvex.zedsecure.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ResourceLimitsTest {

    @Test
    fun globalCapFollowsUserSettingForRealDelay() {
        assertEquals(16, ProbeLimits.globalCap(16, useRealDelay = true))
        assertEquals(1, ProbeLimits.globalCap(1, useRealDelay = true))
        assertEquals(32, ProbeLimits.globalCap(32, useRealDelay = true))
    }

    @Test
    fun globalCapDoublesForCheapTcpProbes() {
        assertEquals(32, ProbeLimits.globalCap(16, useRealDelay = false))
        assertEquals(2, ProbeLimits.globalCap(1, useRealDelay = false))
    }

    @Test
    fun globalCapIsHardClamped() {
        assertEquals(
            ProbeLimits.MAX_GLOBAL_CONCURRENCY,
            ProbeLimits.globalCap(128, useRealDelay = true),
        )
        assertEquals(
            ProbeLimits.MAX_GLOBAL_CONCURRENCY,
            ProbeLimits.globalCap(128, useRealDelay = false),
        )
    }

    @Test
    fun globalCapFallsBackOnOutOfRangeSetting() {
        assertEquals(ProbeLimits.DEFAULT_CONCURRENCY, ProbeLimits.globalCap(0, useRealDelay = true))
        assertEquals(ProbeLimits.DEFAULT_CONCURRENCY, ProbeLimits.globalCap(-5, useRealDelay = true))
        assertEquals(ProbeLimits.DEFAULT_CONCURRENCY, ProbeLimits.globalCap(129, useRealDelay = true))
        assertEquals(ProbeLimits.DEFAULT_CONCURRENCY * 2, ProbeLimits.globalCap(0, useRealDelay = false))
    }

    @Test
    fun trimToLastKeepsNewestEntries() {
        val list = mutableListOf(1, 2, 3, 4, 5)
        list.trimToLast(3)
        assertEquals(listOf(3, 4, 5), list)
        list.trimToLast(10)
        assertEquals(listOf(3, 4, 5), list)
        list.trimToLast(0)
        assertTrue(list.isEmpty())
    }

    @Test
    fun cappedPlusStopsGrowingAtCap() {
        var tags = emptySet<String>()
        repeat(200) { tags = tags.cappedPlus("tag$it", cap = 128) }
        assertEquals(128, tags.size)
        assertTrue("tag0" in tags)
        assertTrue("tag199" !in tags)
        // Known entries stay; re-adding one is a no-op.
        assertEquals(tags, tags.cappedPlus("tag0", cap = 128))
    }
}
