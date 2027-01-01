package dev.vexa.vpn.platform

import android.content.Context
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.crypto.AtRestSecret
import dev.vexa.vpn.crypto.KvSealMigration
import dev.vexa.vpn.crypto.SealAlerts
import dev.vexa.vpn.crypto.SealException
import dev.vexa.vpn.crypto.SealFailureKind
import java.io.File

/**
 * KV storage with every string sealed at rest.
 *
 * Each string value (profiles, subscriptions, account sessions,
 * SSH host keys/secrets, checkpoints — everything) is stored as a
 * `ks2:` AES-256-GCM blob under the Android Keystore key, with the
 * AAD bound to this store + key (see [AtRestSecret]), in
 * `noBackupFilesDir/kv/<prefsName>/`. Ints/booleans (non-secret
 * flags) stay in SharedPreferences.
 *
 * Legacy layout (plaintext / `ks1:` / `zsx:` strings in
 * SharedPreferences or `filesDir/kv/<prefsName>/<name>.val`) is swept on
 * construction: each entry is opened, sealed, verified to
 * round-trip, and only then replaced (see [KvSealMigration]); the
 * legacy copies are deleted after the sealed file is in place. An
 * entry that fails stays byte-identical for the next sweep and the
 * failure is surfaced via [SealAlerts] + log — never a silent
 * plaintext/obfuscation fallback, and migration cannot lose
 * profiles.
 *
 * Fail-closed writes: [putString] either stores a verified `ks2:`
 * blob or throws [SealException] leaving the previous value
 * untouched. A key whose sealed blob cannot be opened is
 * write-guarded for this process (reads return null + alert) so a
 * degraded start can never overwrite recoverable data with an
 * empty list; an explicit [remove] clears the guard.
 */
class AndroidKeyValueStore(context: Context, private val prefsName: String) : KeyValueStore {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val sealedDir = File(app.noBackupFilesDir, "kv/$prefsName")
    private val legacyDir = File(app.filesDir, "kv/$prefsName")
    private val lock = Any()
    private val unreadable = mutableSetOf<String>()

    init {
        synchronized(lock) { sweepLocked() }
    }

    private fun contextOf(name: String) = "kv:$prefsName:$name"
    private fun sealedFile(name: String) = File(sealedDir, "$name.val")
    private fun legacyFile(name: String) = File(legacyDir, "$name.val")
    private fun nameOf(key: String) = key.replace(UNSAFE_KEY_CHARS, "_")

    override fun getString(key: String): String? = synchronized(lock) {
        val name = nameOf(key)
        val sealed = sealedFile(name)
        if (sealed.isFile) {
            val stored = runCatching { sealed.readText() }.getOrElse {
                unreadable += name
                SealAlerts.report(SealFailureKind.Open, contextOf(name))
                Log.e(TAG, "could not read sealed $prefsName/$name", it)
                return@synchronized null
            }
            if (AtRestSecret.isCurrent(stored)) {
                return@synchronized try {
                    AtRestSecret.openStrict(stored, contextOf(name))
                } catch (e: SealException) {
                    unreadable += name
                    Log.e(TAG, "sealed $prefsName/$name cannot be opened; writes guarded", e)
                    null
                }
            }
            // Non-ks2 content in the sealed dir: treat as legacy
            // and migrate it below rather than trusting it.
            return@synchronized openLegacyLocked(key, name, stored)
        }
        val legacy = legacyFile(name)
        if (legacy.isFile) {
            val stored = runCatching { legacy.readText() }.getOrElse {
                SealAlerts.report(SealFailureKind.Open, contextOf(name))
                Log.e(TAG, "could not read legacy $prefsName/$name", it)
                return@synchronized null
            }
            return@synchronized openLegacyLocked(key, name, stored)
        }
        val stored = runCatching { prefs.getString(key, null) }.getOrNull()
            ?: return@synchronized null
        openLegacyLocked(key, name, stored)
    }

    /** Open a legacy value and migrate it in place; failure keeps the original. */
    private fun openLegacyLocked(key: String, name: String, stored: String): String? {
        val plain = try {
            AtRestSecret.openStrict(stored, contextOf(name))
        } catch (e: SealException) {
            unreadable += name
            Log.e(TAG, "legacy sealed $prefsName/$name cannot be opened; writes guarded", e)
            return null
        }
        try {
            replaceWithSealedLocked(key, name, AtRestSecret.sealRaw(plain, contextOf(name)))
        } catch (e: SealException) {
            // Already reported; the legacy bytes stay for the next
            // sweep and the value is still readable this run.
            Log.e(TAG, "could not migrate $prefsName/$name to sealed storage", e)
        }
        return plain
    }

    override fun putString(key: String, value: String?) {
        if (value == null) {
            remove(key)
            return
        }
        synchronized(lock) {
            val name = nameOf(key)
            if (name in unreadable) {
                SealAlerts.report(SealFailureKind.Write, contextOf(name))
                throw SealException(
                    "refusing to overwrite unreadable sealed $prefsName/$name",
                )
            }
            // sealRaw round-trips before anything on disk changes.
            val sealed = AtRestSecret.sealRaw(value, contextOf(name))
            replaceWithSealedLocked(key, name, sealed)
        }
    }

    /**
     * Put an already-verified sealed blob in place, then remove the
     * legacy copies. The sealed file is written atomically first,
     * so a crash before cleanup still reads the new sealed value
     * and the next sweep finishes the cleanup.
     */
    private fun replaceWithSealedLocked(key: String?, name: String, sealed: String) {
        SealedFile.writeAtomic(sealedFile(name), sealed, contextOf(name))
        runCatching { legacyFile(name).takeIf { it.exists() }?.delete() }
        if (key != null && prefs.contains(key)) {
            if (!prefs.edit().remove(key).commit()) {
                Log.w(TAG, "sealed $prefsName/$name stored but legacy prefs entry remains")
            }
        }
    }

    override fun remove(key: String) {
        synchronized(lock) {
            val name = nameOf(key)
            unreadable -= name
            runCatching { sealedFile(name).takeIf { it.exists() }?.delete() }
            runCatching { legacyFile(name).takeIf { it.exists() }?.delete() }
            prefs.edit().remove(key).commit()
        }
    }

    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)
    override fun putInt(key: String, value: Int) { prefs.edit().putInt(key, value).apply() }
    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }

    /**
     * First-run (and every-run, idempotent) sweep: seal every
     * legacy string in this store. Already-`ks2:` entries are only
     * prefix-checked unless a legacy copy also exists, in which
     * case the sealed blob must prove it opens before the legacy
     * copy is deleted.
     */
    private fun sweepLocked() {
        try {
            // name -> (prefs key if known, legacy stored value)
            val legacy = LinkedHashMap<String, Pair<String?, String>>()
            for ((key, value) in prefs.all) {
                if (value is String) legacy[nameOf(key)] = key to value
            }
            legacyDir.listFiles { f -> f.name.endsWith(".val") }?.forEach { file ->
                val name = file.name.removeSuffix(".val")
                // Legacy file shadowed the prefs entry before; it wins.
                val stored = runCatching { file.readText() }.getOrNull() ?: return@forEach
                legacy[name] = legacy[name]?.first to stored
            }
            // Non-ks2 files that somehow landed in the sealed dir.
            sealedDir.listFiles { f -> f.name.endsWith(".val") }?.forEach { file ->
                val name = file.name.removeSuffix(".val")
                val stored = runCatching { file.readText() }.getOrNull() ?: return@forEach
                if (!AtRestSecret.isCurrent(stored) && name !in legacy) {
                    legacy[name] = null to stored
                }
            }
            if (legacy.isEmpty()) return

            val entries = mutableListOf<KvSealMigration.Entry>()
            val prefsKeys = HashMap<String, String?>()
            for ((name, source) in legacy) {
                val (prefsKey, stored) = source
                prefsKeys[name] = prefsKey
                val sealed = sealedFile(name)
                if (sealed.isFile) {
                    val sealedText = runCatching { sealed.readText() }.getOrNull()
                    if (sealedText != null && AtRestSecret.isCurrent(sealedText)) {
                        // A sealed copy already exists (crash after
                        // replace, before cleanup, or a newer write).
                        // Delete the legacy copy only after the
                        // sealed blob proves it opens; otherwise
                        // keep both and guard the key.
                        try {
                            AtRestSecret.openStrict(sealedText, contextOf(name))
                            runCatching { legacyFile(name).takeIf { it.exists() }?.delete() }
                            if (prefsKey != null && prefs.contains(prefsKey)) {
                                prefs.edit().remove(prefsKey).commit()
                            }
                        } catch (e: SealException) {
                            unreadable += name
                            Log.e(TAG, "sealed $prefsName/$name unreadable; legacy copy kept", e)
                        }
                        continue
                    }
                }
                entries += KvSealMigration.Entry(name, stored)
            }
            if (entries.isEmpty()) return

            val report = KvSealMigration.sweep(
                entries = entries,
                isCurrent = AtRestSecret::isCurrent,
                openLegacy = { name, stored -> AtRestSecret.openStrict(stored, contextOf(name)) },
                seal = { name, plain -> AtRestSecret.sealRaw(plain, contextOf(name)) },
                openSealed = { name, sealed -> AtRestSecret.openStrict(sealed, contextOf(name)) },
                replace = { name, sealed ->
                    replaceWithSealedLocked(prefsKeys[name], name, sealed)
                },
            )
            if (report.migrated.isNotEmpty()) {
                Log.i(TAG, "sealed ${report.migrated.size} legacy $prefsName values with the device key")
            }
            if (report.failures.isNotEmpty()) {
                SealAlerts.report(
                    SealFailureKind.Migration,
                    "$prefsName: ${report.failures.joinToString(", ")}",
                )
                Log.e(
                    TAG,
                    "could not seal ${report.failures.size} $prefsName values " +
                        "(${report.failures.joinToString(", ")}); originals kept, will retry",
                )
            }
        } catch (e: Exception) {
            // The store must still construct so the app starts
            // degraded with a visible error instead of crashing;
            // per-entry failures above already kept originals.
            SealAlerts.report(SealFailureKind.Migration, prefsName)
            Log.e(TAG, "seal sweep for $prefsName failed; legacy values kept", e)
        }
    }

    private companion object {
        const val TAG = "AndroidKeyValueStore"

        // Hoisted: nameOf runs on every KV read/write. The sanitized
        // name is also the AAD slot, so legacy files (which only
        // carry the sanitized name) migrate under the same context
        // future reads use.
        val UNSAFE_KEY_CHARS = Regex("[^A-Za-z0-9._-]")
    }
}
