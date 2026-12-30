package dev.vexa.vpn.domain.model

/**
 * Automatic failover for the two setup-page routes, so a path that
 * dies mid-work is replaced instead of leaving the user stranded:
 *
 * - DoH pinned download: a body that breaks halfway is restarted
 *   from a clean sink on the next pinned address, then the whole
 *   resolve+download round repeats (fresh provider race) before
 *   the caller falls back to a normal download.
 * - Over Aether: the kill-switch hold already retries with
 *   backoff; each retry rotates to the next Aether carrier profile
 *   when the user has more than one, and never falls back to a
 *   direct connection (fail-closed).
 */
object RouteFailover {
    /** Whole resolve+download rounds for one pinned download. */
    const val DOH_ROUNDS = 3

    /** Backoff before DoH round [attempt] (1-based retry number). */
    fun dohBackoffMs(attempt: Int): Long =
        (1_000L shl attempt.coerceIn(0, 4)).coerceAtMost(8_000L)

    /** Whether another DoH round may start after [failedRounds]. */
    fun dohShouldRetry(failedRounds: Int): Boolean = failedRounds < DOH_ROUNDS

    /**
     * Carrier to use on retry [attempt]: the chosen carrier first,
     * then each other carrier in turn, wrapping around. With no
     * candidates there is no carrier (-1: synthetic default).
     */
    fun carrierIndex(chosenIndex: Int, candidateCount: Int, attempt: Int): Int {
        if (candidateCount <= 0) return -1
        val start = if (chosenIndex in 0 until candidateCount) chosenIndex else 0
        return (start + attempt.coerceAtLeast(0)) % candidateCount
    }
}

/**
 * Process-wide over-Aether carrier failover counter. The VPN
 * service bumps it when a chained session fails into the
 * kill-switch hold and resets it on a verified connect, so the
 * next plan rotates carriers automatically.
 */
object RouteFailoverState {
    @Volatile
    var carrierAttempt: Int = 0
        private set

    fun noteCarrierFailure() {
        carrierAttempt++
    }

    fun reset() {
        carrierAttempt = 0
    }
}
