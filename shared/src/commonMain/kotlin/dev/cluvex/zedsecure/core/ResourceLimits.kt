package dev.cluvex.zedsecure.core

/**
 * Shared bounds for work that can otherwise grow or fan out without
 * limit in a long-lived process (the VPN service keeps the process
 * alive for hours): concurrent network probes and in-memory
 * collections that only ever append.
 *
 * Pure logic, unit-tested in ResourceLimitsTest.
 */
object ProbeLimits {
    /** Fallback when the user setting is missing/out of range,
     * matching the historical real-delay default. */
    const val DEFAULT_CONCURRENCY = 16

    /** Hard ceiling for simultaneous probes across *all* buckets of
     * one batch test, however the user setting is configured. Each
     * probe holds a socket (and, for real delay, a core outbound),
     * so an unbounded fan-out costs file descriptors, threads and
     * radio wakeups long after it stops buying speed. */
    const val MAX_GLOBAL_CONCURRENCY = 64

    /** Cap for small ad-hoc test batches (DoH presets, Tor bridges)
     * that previously launched every target at once. */
    const val SMALL_BATCH_CONCURRENCY = 8

    /**
     * Total probes allowed in flight for one batch test.
     *
     * The user's [concurrency] setting was historically applied per
     * bucket (Lantern 16 + Firefox 16 + hide.me 8 + the rest at the
     * setting, doubled for TCP), so a mixed list could run far more
     * probes at once than the setting suggests. The global cap is
     * the setting itself (doubled for cheap TCP connects, as the
     * rest bucket already was), clamped to
     * [1, MAX_GLOBAL_CONCURRENCY].
     */
    fun globalCap(concurrency: Int, useRealDelay: Boolean): Int {
        val base = concurrency.takeIf { it in 1..128 } ?: DEFAULT_CONCURRENCY
        val scaled = if (useRealDelay) base else base * 2
        return scaled.coerceIn(1, MAX_GLOBAL_CONCURRENCY)
    }
}

/** Drop oldest entries until at most [cap] remain (ring-buffer
 * semantics for append-only histories). A non-positive cap clears. */
fun <T> MutableList<T>.trimToLast(cap: Int) {
    if (cap <= 0) {
        clear()
        return
    }
    while (size > cap) removeAt(0)
}

/** This set plus [item], bounded to [cap] entries: once full, new
 * items are dropped rather than evicting known ones (callers use
 * this for "tags we have seen" sets where forgetting a known entry
 * is worse than ignoring a new one). */
fun <T> Set<T>.cappedPlus(item: T, cap: Int): Set<T> =
    if (item in this || size >= cap) this else this + item
