package dev.vexa.vpn.crypto

/**
 * Pure sweep-migration logic for sealing every stored KV string,
 * separated from Android storage so it is unit-testable with dummy
 * data and a fake cipher.
 *
 * Contract, per entry:
 *  - already current (`ks2:`): left alone, counted, never rewritten;
 *  - legacy (plaintext / `ks1:` / `zsx:`): opened, sealed, and the
 *    sealed form verified to round-trip to the exact same plaintext
 *    BEFORE [replace] is called. The original bytes are therefore
 *    only ever replaced by a proven-readable sealed value;
 *  - any failure (open, seal, round-trip, replace): the entry is
 *    recorded in [Report.failures], the original stored value is
 *    left untouched, and the sweep continues with the next entry.
 *    Nothing is written in plaintext or obfuscated form as a
 *    fallback, and a failed entry simply retries on the next sweep.
 */
object KvSealMigration {
    data class Entry(val key: String, val stored: String)

    data class Report(
        val migrated: List<String>,
        val alreadyCurrent: List<String>,
        val failures: List<String>,
    ) {
        val complete: Boolean get() = failures.isEmpty()
    }

    fun sweep(
        entries: List<Entry>,
        isCurrent: (String) -> Boolean,
        openLegacy: (key: String, stored: String) -> String,
        seal: (key: String, plain: String) -> String,
        openSealed: (key: String, sealed: String) -> String,
        replace: (key: String, sealed: String) -> Unit,
    ): Report {
        val migrated = mutableListOf<String>()
        val current = mutableListOf<String>()
        val failures = mutableListOf<String>()
        for (entry in entries) {
            if (isCurrent(entry.stored)) {
                current += entry.key
                continue
            }
            try {
                val plain = openLegacy(entry.key, entry.stored)
                val sealed = seal(entry.key, plain)
                check(isCurrent(sealed)) { "seal did not produce the current form" }
                check(openSealed(entry.key, sealed) == plain) {
                    "sealed value did not round-trip"
                }
                // Only now, with a proven replacement in hand, may
                // the original be replaced.
                replace(entry.key, sealed)
                migrated += entry.key
            } catch (e: Exception) {
                failures += entry.key
            }
        }
        return Report(migrated, current, failures)
    }
}
