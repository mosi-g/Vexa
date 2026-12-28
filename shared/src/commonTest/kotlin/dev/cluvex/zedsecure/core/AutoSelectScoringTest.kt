package dev.cluvex.zedsecure.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoSelectScoringTest {

    private fun assertClose(expected: Double, actual: Double?, eps: Double = 1e-9) {
        assertTrue(actual != null && abs(expected - actual) <= eps, "expected $expected, got $actual")
    }

    @Test
    fun weightsSumToOne() {
        val sum = AutoSelectScoring.WEIGHT_SUCCESS + AutoSelectScoring.WEIGHT_LOSS +
            AutoSelectScoring.WEIGHT_SPEED + AutoSelectScoring.WEIGHT_LATENCY +
            AutoSelectScoring.WEIGHT_STABILITY
        assertClose(1.0, sum)
    }

    @Test
    fun perfectCandidateScoresOneAndWorstScoresNearZero() {
        val perfect = AutoSelectScoring.Metrics(
            successRatio = 1.0, lossRatio = 0.0, speedMbps = 10_000.0,
            latencyMs = 1.0, stabilityRatio = 1.0,
        )
        assertTrue((AutoSelectScoring.score(perfect) ?: 0.0) > 0.99)
        val worst = AutoSelectScoring.Metrics(
            successRatio = 0.0, lossRatio = 1.0, speedMbps = 0.01,
            latencyMs = 10_000.0, stabilityRatio = 0.0,
        )
        assertTrue((AutoSelectScoring.score(worst) ?: 1.0) < 0.01)
    }

    @Test
    fun successOutweighsLatency() {
        // Same everything except: A always connects at 200ms,
        // B connects half the time at 50ms. Ping-only picks B;
        // the composite must pick A (success 30% > latency 15%).
        val a = AutoSelectScoring.Metrics(
            successRatio = 1.0, lossRatio = 0.0, speedMbps = 25.0,
            latencyMs = 200.0, stabilityRatio = 1.0,
        )
        val b = a.copy(successRatio = 0.5, latencyMs = 50.0)
        assertTrue(AutoSelectScoring.score(a)!! > AutoSelectScoring.score(b)!!)
        assertEquals(listOf("a", "b"), AutoSelectScoring.ranked(listOf("b", "a")) {
            if (it == "a") a else b
        })
    }

    @Test
    fun missingMetricsRenormaliseInsteadOfZeroPenalising() {
        // Only latency measured, at the half point: sub-score 0.5,
        // renormalised over the 15% latency weight alone -> 0.5,
        // not 0.15 * 0.5.
        val onlyLatency = AutoSelectScoring.Metrics(latencyMs = AutoSelectScoring.LATENCY_HALF_MS)
        assertClose(0.5, AutoSelectScoring.score(onlyLatency))
        val breakdown = AutoSelectScoring.breakdown(onlyLatency)!!
        assertClose(AutoSelectScoring.WEIGHT_LATENCY, breakdown.presentWeight)
        assertNull(breakdown.success)
        assertNull(breakdown.speed)

        // A candidate with one excellent metric is not dragged
        // below a fully-measured mediocre one by missing data.
        val sparse = AutoSelectScoring.Metrics(successRatio = 1.0)
        val mediocre = AutoSelectScoring.Metrics(
            successRatio = 0.6, lossRatio = 0.4, speedMbps = 10.0,
            latencyMs = 200.0, stabilityRatio = 0.6,
        )
        assertClose(1.0, AutoSelectScoring.score(sparse))
        assertTrue(AutoSelectScoring.score(sparse)!! > AutoSelectScoring.score(mediocre)!!)
    }

    @Test
    fun noMetricsIsUnrankedAndSortsLast() {
        assertNull(AutoSelectScoring.score(AutoSelectScoring.Metrics()))
        val ranked = AutoSelectScoring.ranked(listOf("unknown", "known", "alsoUnknown")) {
            if (it == "known") AutoSelectScoring.Metrics(latencyMs = 500.0)
            else AutoSelectScoring.Metrics()
        }
        assertEquals(listOf("known", "unknown", "alsoUnknown"), ranked)
        // Proven-dead (score 0) ranks below never-measured.
        val withDead = AutoSelectScoring.ranked(listOf("dead", "unknown")) {
            if (it == "dead") AutoSelectScoring.Metrics(successRatio = 0.0)
            else AutoSelectScoring.Metrics()
        }
        assertEquals(listOf("unknown", "dead"), withDead)
    }

    @Test
    fun invalidValuesAreMissingNotZero() {
        val m = AutoSelectScoring.Metrics(
            successRatio = Double.NaN,
            lossRatio = Double.POSITIVE_INFINITY,
            speedMbps = -5.0,
            latencyMs = 0.0,
            stabilityRatio = null,
        )
        assertNull(AutoSelectScoring.score(m))
        // Out-of-range ratios clamp instead of exploding the score.
        assertClose(1.0, AutoSelectScoring.score(AutoSelectScoring.Metrics(successRatio = 7.0)))
        assertClose(0.0, AutoSelectScoring.score(AutoSelectScoring.Metrics(successRatio = -2.0)))
    }

    @Test
    fun subScoreCurvesAreMonotonic() {
        fun lat(ms: Double) = AutoSelectScoring.score(AutoSelectScoring.Metrics(latencyMs = ms))!!
        assertTrue(lat(20.0) > lat(100.0) && lat(100.0) > lat(400.0))
        fun spd(mbps: Double) = AutoSelectScoring.score(AutoSelectScoring.Metrics(speedMbps = mbps))!!
        assertTrue(spd(100.0) > spd(25.0) && spd(25.0) > spd(5.0))
        assertClose(0.5, spd(AutoSelectScoring.SPEED_HALF_MBPS))
        fun loss(r: Double) = AutoSelectScoring.score(AutoSelectScoring.Metrics(lossRatio = r))!!
        assertClose(1.0, loss(0.0))
        assertClose(0.0, loss(1.0))
    }

    @Test
    fun storedPingAdapter() {
        assertNull(AutoSelectScoring.score(AutoSelectScoring.metricsOfStoredPing(null)))
        // Failed probe: measured-bad, ranks below any reachable one.
        assertClose(0.0, AutoSelectScoring.score(AutoSelectScoring.metricsOfStoredPing(-1)))
        val fast = AutoSelectScoring.score(AutoSelectScoring.metricsOfStoredPing(40))!!
        val slow = AutoSelectScoring.score(AutoSelectScoring.metricsOfStoredPing(400))!!
        assertTrue(fast > slow)
    }

    @Test
    fun liveMemberAdapterUsesFailRatioDelayAndJitter() {
        val steady = AutoSelect.Member(
            tag = "proxy@0", state = "alive", delayMs = 120, jitterMs = 5,
            samples = 10, failRatio = 0.0,
        )
        val flakyFast = AutoSelect.Member(
            tag = "proxy@1", state = "suspect", delayMs = 40, jitterMs = 90,
            samples = 10, failRatio = 0.5,
        )
        val steadyScore = AutoSelectScoring.score(AutoSelectScoring.metricsOfLiveMember(steady))!!
        val flakyScore = AutoSelectScoring.score(AutoSelectScoring.metricsOfLiveMember(flakyFast))!!
        assertTrue(steadyScore > flakyScore, "steady $steadyScore should beat flaky $flakyScore")

        // No samples yet: only the stored ping fallback counts.
        val fresh = AutoSelect.Member(tag = "proxy@2", state = "unknown", jitterMs = 0, samples = 0)
        val freshMetrics = AutoSelectScoring.metricsOfLiveMember(fresh, storedPingMs = 80)
        assertNull(freshMetrics.successRatio)
        assertNull(freshMetrics.stabilityRatio)
        assertClose(80.0, freshMetrics.latencyMs)
        // A single sample proves success but says nothing about
        // jitter: stability stays unknown, not perfect.
        val single = AutoSelect.Member(tag = "proxy@4", state = "alive", delayMs = 90, jitterMs = 0, samples = 1)
        val singleMetrics = AutoSelectScoring.metricsOfLiveMember(single)
        assertClose(1.0, singleMetrics.successRatio)
        assertNull(singleMetrics.stabilityRatio)

        // Known-dead with no samples is measured-bad, not missing.
        val dead = AutoSelect.Member(tag = "proxy@3", state = "dead", samples = 0)
        assertClose(0.0, AutoSelectScoring.metricsOfLiveMember(dead).successRatio)

        // Loss and speed are not reported by the core: missing,
        // never invented from failRatio or traffic volume.
        val m = AutoSelectScoring.metricsOfLiveMember(steady)
        assertNull(m.lossRatio)
        assertNull(m.speedMbps)
    }
}
