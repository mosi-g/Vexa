package dev.vexa.vpn.domain.cores

/**
 * Anti-replay freshness gate for a freshly downloaded cores
 * manifest. The Ed25519 signature proves who signed it; this
 * proves it is not an old signed manifest being replayed to roll
 * users back to stale (possibly vulnerable) cores.
 *
 * Checked ONLY on download/refresh, never on the cached catalog
 * or installed cores: an expired manifest must not brick a
 * working install, it only refuses to replace the catalog until
 * the cores workflow publishes a fresh manifest.
 *
 * Windows are generous on purpose: the workflow runs weekly, so
 * 45 days of age and 7 days of future clock skew are tolerated.
 * A manifest with no parseable generatedAt is refused on
 * download (fail closed); every manifest the workflow has ever
 * published carries generatedAt, so this is not a migration break.
 */
object ManifestFreshness {

    const val MAX_AGE_MS: Long = 45L * 24 * 60 * 60 * 1000
    const val MAX_FUTURE_SKEW_MS: Long = 7L * 24 * 60 * 60 * 1000

    enum class Verdict { Fresh, Stale, FromFuture, Unparseable }

    fun check(generatedAt: String, expiresAt: String, nowMs: Long): Verdict {
        val generated = parseIsoUtcMs(generatedAt) ?: return Verdict.Unparseable
        if (generated - nowMs > MAX_FUTURE_SKEW_MS) return Verdict.FromFuture
        val expires = parseIsoUtcMs(expiresAt)
        if (expires != null) {
            // Explicit expiry from the publisher wins, still with
            // the future-skew margin so a slightly-off phone clock
            // does not reject a just-published manifest.
            return if (nowMs - MAX_FUTURE_SKEW_MS > expires) Verdict.Stale
            else Verdict.Fresh
        }
        return if (nowMs - generated > MAX_AGE_MS) Verdict.Stale else Verdict.Fresh
    }

    fun requireFresh(generatedAt: String, expiresAt: String, nowMs: Long) {
        when (check(generatedAt, expiresAt, nowMs)) {
            Verdict.Fresh -> Unit
            Verdict.Stale -> throw CoreStoreException.InvalidManifest(
                "cores manifest is stale (generatedAt=$generatedAt); " +
                    "refusing it as a possible replay. Installed cores " +
                    "keep working; run the cores workflow to publish " +
                    "a fresh manifest.",
            )
            Verdict.FromFuture -> throw CoreStoreException.InvalidManifest(
                "cores manifest generatedAt=$generatedAt is too far in " +
                    "the future; refusing it (check the device clock).",
            )
            Verdict.Unparseable -> throw CoreStoreException.InvalidManifest(
                "cores manifest has no parseable generatedAt; refusing it.",
            )
        }
    }

    /** Parses "2026-12-30T03:23:00Z" (seconds optional) to epoch ms. */
    fun parseIsoUtcMs(value: String): Long? {
        val m = ISO.matchEntire(value.trim()) ?: return null
        val (y, mo, d, h, mi, s) = m.destructured
        val year = y.toInt(); val month = mo.toInt(); val day = d.toInt()
        if (month !in 1..12 || day !in 1..31) return null
        val days = daysFromCivil(year, month, day)
        return (((days * 24 + h.toInt()) * 60 + mi.toInt()) * 60 + (s.toIntOrNull() ?: 0)) * 1000L
    }

    private val ISO = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?Z""")

    // Howard Hinnant's days-from-civil; no platform date APIs in common code.
    private fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (m + 9) % 12
        val doy = (153 * mp + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468L
    }
}
