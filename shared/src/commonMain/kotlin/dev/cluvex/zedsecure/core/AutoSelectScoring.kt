package dev.cluvex.zedsecure.core

/**
 * Composite Auto Select scoring.
 *
 * The live member choice inside a running group is made by the
 * native autoselect core; this is the Kotlin-side ranking used
 * wherever Kotlin itself picks or orders candidates (the initial
 * member handed to the core, rule-group initials, and the member
 * ordering in the Auto Select sheet). It replaces the old
 * ping-only ordering: a fast-but-flaky server must not beat a
 * slightly slower one that actually connects.
 *
 * Weights are STARTING values only. They are tunable constants in
 * this one place and real on-device testing (different networks,
 * censorship profiles, server pools) must tune them before anyone
 * treats the ranking as authoritative.
 */
object AutoSelectScoring {

    // ---- Tunable weights (must sum to 1.0; see note above) ----
    const val WEIGHT_SUCCESS = 0.30
    const val WEIGHT_LOSS = 0.25
    const val WEIGHT_SPEED = 0.20
    const val WEIGHT_LATENCY = 0.15
    const val WEIGHT_STABILITY = 0.10

    // ---- Tunable normalisation reference points ----
    /** Latency at which the latency sub-score is 0.5. */
    const val LATENCY_HALF_MS = 100.0

    /** Throughput at which the speed sub-score is 0.5. */
    const val SPEED_HALF_MBPS = 25.0

    /** Jitter at which the stability sub-score is 0.5. */
    const val JITTER_HALF_MS = 50.0

    /**
     * One candidate's measured metrics. Every field is nullable:
     * null means "not measured for this candidate", which is NOT
     * the same as measured-bad. Missing metrics are dropped and
     * the remaining weights renormalised (see [score]), so a
     * candidate is never zero-penalised just because, say, no
     * speed test has run against it yet. The trade-off is that a
     * candidate measured on one good metric can outrank one
     * measured on all five; that is deliberate while data is
     * sparse, and the weights above are where to revisit it.
     *
     * Ratios are 0.0..1.0. [latencyMs] is a real-delay / probe
     * round trip, [speedMbps] a measured throughput (not traffic
     * volume), [stabilityRatio] 1.0 = perfectly steady.
     */
    data class Metrics(
        val successRatio: Double? = null,
        val lossRatio: Double? = null,
        val speedMbps: Double? = null,
        val latencyMs: Double? = null,
        val stabilityRatio: Double? = null,
    )

    /** Per-metric sub-scores (0.0..1.0) plus the composite. */
    data class Breakdown(
        val total: Double,
        val success: Double?,
        val loss: Double?,
        val speed: Double?,
        val latency: Double?,
        val stability: Double?,
        /** Sum of the weights that were actually present (<= 1.0). */
        val presentWeight: Double,
    )

    /**
     * Composite score in 0.0..1.0, higher is better, or null when
     * the candidate has no usable metric at all (unranked; callers
     * sort those last rather than treating them as zero).
     *
     * Invalid values (NaN, infinite, negative latency/speed) are
     * treated as missing, not as zero.
     */
    fun score(metrics: Metrics): Double? = breakdown(metrics)?.total

    fun breakdown(metrics: Metrics): Breakdown? {
        val success = ratioOrNull(metrics.successRatio)
        val loss = ratioOrNull(metrics.lossRatio)?.let { 1.0 - it }
        val speed = positiveOrNull(metrics.speedMbps)
            ?.let { it / (it + SPEED_HALF_MBPS) }
        val latency = positiveOrNull(metrics.latencyMs)
            ?.let { LATENCY_HALF_MS / (LATENCY_HALF_MS + it) }
        val stability = ratioOrNull(metrics.stabilityRatio)

        var weighted = 0.0
        var present = 0.0
        fun add(weight: Double, sub: Double?) {
            if (sub != null) {
                weighted += weight * sub
                present += weight
            }
        }
        add(WEIGHT_SUCCESS, success)
        add(WEIGHT_LOSS, loss)
        add(WEIGHT_SPEED, speed)
        add(WEIGHT_LATENCY, latency)
        add(WEIGHT_STABILITY, stability)
        if (present <= 0.0) return null
        // Renormalise over the metrics this candidate actually has.
        return Breakdown(
            total = weighted / present,
            success = success,
            loss = loss,
            speed = speed,
            latency = latency,
            stability = stability,
            presentWeight = present,
        )
    }

    /**
     * Best-first ordering. Unranked candidates (no metrics) sit
     * between scored and measured-worst (score 0.0) candidates:
     * an unmeasured server is a better bet than one proven dead.
     * Ties keep input order, so callers can pre-sort by a
     * secondary key.
     */
    fun <T> ranked(candidates: List<T>, metricsOf: (T) -> Metrics): List<T> =
        candidates
            .map { it to score(metricsOf(it)) }
            .sortedWith(
                compareBy<Pair<T, Double?>> {
                    when (val score = it.second) {
                        null -> 1
                        else -> if (score > 0.0) 0 else 2
                    }
                }.thenByDescending { it.second ?: Double.NEGATIVE_INFINITY },
            )
            .map { it.first }

    /**
     * Metrics from the only per-profile measurement Kotlin stores:
     * the last probe result. A positive [lastPingMs] is one
     * successful probe at that latency; a negative one is a failed
     * probe (success 0, no latency); null is never measured.
     * Loss, speed and stability have no per-profile history in the
     * store today, so they stay missing and renormalise away.
     */
    fun metricsOfStoredPing(lastPingMs: Int?): Metrics = when {
        lastPingMs == null -> Metrics()
        lastPingMs > 0 -> Metrics(successRatio = 1.0, latencyMs = lastPingMs.toDouble())
        else -> Metrics(successRatio = 0.0)
    }

    /**
     * Metrics from a live core member status. The core reports
     * probe delay, jitter, sample count and failure ratio; it does
     * not report packet loss or per-member throughput, so loss and
     * speed stay missing (failRatio already feeds success —
     * counting it again as loss would double-weight one signal).
     * [storedPingMs] is only a latency fallback before the core's
     * first probe lands.
     */
    fun metricsOfLiveMember(member: AutoSelect.Member, storedPingMs: Int? = null): Metrics {
        val probed = member.samples > 0
        val success = when {
            probed -> 1.0 - member.failRatio
            member.health == AutoSelect.Health.Dead -> 0.0
            else -> null
        }
        val latency = when {
            member.delayMs > 0 -> member.delayMs.toDouble()
            member.lastDelayMs > 0 -> member.lastDelayMs.toDouble()
            storedPingMs != null && storedPingMs > 0 -> storedPingMs.toDouble()
            else -> null
        }
        // Jitter needs at least two samples to mean anything; a
        // lone sample's 0 jitter is "unknown", not "perfect".
        val stability = if (member.samples >= 2) {
            val jitter = member.jitterMs.coerceAtLeast(0).toDouble()
            JITTER_HALF_MS / (JITTER_HALF_MS + jitter)
        } else {
            null
        }
        return Metrics(
            successRatio = success,
            latencyMs = latency,
            stabilityRatio = stability,
        )
    }

    private fun ratioOrNull(value: Double?): Double? =
        value?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)

    private fun positiveOrNull(value: Double?): Double? =
        value?.takeIf { it.isFinite() && it > 0.0 }
}
