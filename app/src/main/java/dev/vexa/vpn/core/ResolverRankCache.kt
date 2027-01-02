package dev.vexa.vpn.core

import java.io.File

/**
 * Proven-resolver ranking shared by MasterDNS and CottenDNS.
 *
 * The cache never replaces the config's resolver list: every
 * connect merges the cached ranking with the current list
 * (cached-and-still-listed first, then everything else in the
 * list, including resolvers added since the cache was written)
 * and probes the whole merged set. The cache only decides the
 * order resolvers are queued in, so a resolver added to the
 * list is tested on the very next connect instead of waiting
 * for a cache expiry, and a resolver removed from the list is
 * dropped even if it is still cached.
 */
object ResolverRankCache {
    const val TTL_MS = 6 * 60 * 60 * 1000L

    /** Keyed by domain + probe settings only, deliberately not by
     *  the resolver list: editing the list must not throw the
     *  ranking away, it must merge with it. */
    fun key(domain: String, parallelism: Int, pingTimeoutMs: Int): String =
        (domain.lowercase() + "|merge|" + parallelism + "|" + pingTimeoutMs)
            .hashCode().toString()

    fun read(file: File, key: String): List<String> {
        if (!file.exists()) return emptyList()
        val lines = runCatching { file.readLines() }.getOrNull() ?: return emptyList()
        if (lines.size < 3 || lines[0] != key) return emptyList()
        val at = lines[1].toLongOrNull() ?: return emptyList()
        if (System.currentTimeMillis() - at > TTL_MS) return emptyList()
        return lines.drop(2).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun write(file: File, key: String, ranked: List<String>) {
        if (ranked.isEmpty()) return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(
                key + "\n" + System.currentTimeMillis() + "\n" +
                    ranked.distinct().joinToString("\n") + "\n",
            )
        }
    }

    /** Cached resolvers that are still in the current list first
     *  (proven order), then the rest of the current list in its
     *  own order. Nothing from the list is dropped, nothing
     *  outside the list is added. */
    fun merge(cached: List<String>, current: List<String>): List<String> {
        val distinctCurrent = current.distinct()
        val currentSet = distinctCurrent.toSet()
        val proven = cached.distinct().filter { it in currentSet }
        val provenSet = proven.toSet()
        return proven + distinctCurrent.filter { it !in provenSet }
    }
}
