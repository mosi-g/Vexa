package dev.vexa.vpn.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolverRankCacheTest {

    @Test
    fun mergeKeepsProvenFirstAndTestsNewListEntries() {
        val cached = listOf("1.1.1.1", "8.8.8.8")
        val current = listOf("9.9.9.9", "8.8.8.8", "1.0.0.1")
        // 1.1.1.1 was removed from the list: dropped.
        // 9.9.9.9 / 1.0.0.1 are new: kept, after the proven one.
        assertEquals(
            listOf("8.8.8.8", "9.9.9.9", "1.0.0.1"),
            ResolverRankCache.merge(cached, current),
        )
    }

    @Test
    fun mergeWithEmptyCacheIsTheListItself() {
        val current = listOf("9.9.9.9", "8.8.8.8")
        assertEquals(current, ResolverRankCache.merge(emptyList(), current))
    }

    @Test
    fun keyDoesNotDependOnTheList() {
        // Same domain/settings, different lists: the ranking must
        // survive a list edit so it can merge with the new list.
        val a = ResolverRankCache.key("t.example.com", 64, 900)
        val b = ResolverRankCache.key("T.example.com", 64, 900)
        assertEquals(a, b)
    }

    @Test
    fun writeThenReadRoundTrips() {
        val dir = Files.createTempDirectory("resolver-cache-test").toFile()
        val file = File(dir, "prescreen-cache.txt")
        val key = ResolverRankCache.key("t.example.com", 64, 900)
        ResolverRankCache.write(file, key, listOf("8.8.8.8", "1.1.1.1"))
        assertEquals(listOf("8.8.8.8", "1.1.1.1"), ResolverRankCache.read(file, key))
        assertTrue(ResolverRankCache.read(file, "other-key").isEmpty())
    }
}
