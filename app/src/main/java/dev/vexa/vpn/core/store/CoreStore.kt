package dev.vexa.vpn.core.store

import android.content.Context
import android.os.Process
import dev.vexa.vpn.BuildConfig
import dev.vexa.vpn.core.AppLog as Log
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Well-known core ids in the manifest. The manifest is the source of
 * truth for versions; these are just the names controllers ask for. */
typealias CatalogItem = CoreStoreLogic.CatalogItem
typealias InstalledCore = CoreStoreLogic.InstalledCore

object CoreIds {
    const val XRAY = "xray"
    const val SING_BOX = "singbox"
    const val PSIPHON = "psiphon"
    const val TOR = "tor"
    const val GEPH = "geph"
    const val LANTERN = "lantern"
    const val AETHER = "aether"
    const val DNSTT = "dnstt"
    const val COTTENDNS = "cottendns"
    const val MASTERDNS = "masterdns"
    const val RAKHSH = "rakhsh"
    const val OPENCONNECT = "openconnect"
    const val HEV = "hev"
    const val ZEPTUN = "zeptun"

}

/**
 * The modular core store: engine cores are no longer bundled in the
 * APK. They are downloaded on demand into filesDir/store, only from
 * mosi's own pinned GitHub release (never a user-supplied URL),
 * verified by SHA-256 against the manifest from that same release, and installed
 * atomically with the previous version kept for rollback. The manifest
 * itself must carry a valid Ed25519 signature
 * (cores-manifest.json.sig, see [CoreManifestSignature]): an unsigned
 * or wrongly signed manifest is refused and no core is downloaded
 * from it.
 *
 * UI API:
 *  - [init] once at app start (also runs the JNI crash quarantine).
 *  - [states] / [statesFlow] for the Cores screen.
 *  - [refreshCatalog] to fetch cores-manifest.json.
 *  - [install] / [uninstall] / [rollback] (suspend; install reports
 *    download progress).
 *  - [isInstalled] / [entryFile] / [requireEntry] for controllers:
 *    a missing core is an explicit "core not installed" failure,
 *    never a silent fallback to a bundled or direct path.
 */
object CoreStore {

    private const val TAG = "CoreStore"

    /**
     * The only origin cores may come from. Fixed in code on purpose.
     *
     * Cores live as assets of the `cores` release of the
     * Vexa repo (published by the cores workflow, only the
     * latest build of each core is kept) -- never in the source
     * tree and never inside the APK. The repo must be public for
     * the app to download them without authentication.
     * If the repo gets another name, change this one constant (and the
     * repo references in README/PRIVACY/UpdateChecker).
     */
    const val BASE_URL =
        "https://github.com/mosi-g/Vexa/releases/download/cores/"

    /**
     * Core ABI for this device: arm64-v8a on modern phones,
     * armeabi-v7a on 32-bit devices (e.g. Huawei Y7 Prime 2019).
     * Each ABI has its own signed manifest in the same release
     * (CoreManifest.manifestAsset); a device with neither ABI gets
     * no catalog at all (fail closed, never the wrong ABI's cores).
     */
    fun deviceAbi(): String? =
        dev.vexa.vpn.domain.cores.CoreManifest.deviceAbi(
            android.os.Build.SUPPORTED_ABIS.toList(),
        )

    private fun manifestAsset(): String =
        dev.vexa.vpn.domain.cores.CoreManifest.manifestAsset(
            deviceAbi() ?: dev.vexa.vpn.domain.cores.CoreManifest.ABI_ARM64,
        )

    val manifestUrl: String get() = BASE_URL + manifestAsset()

    /** Detached Ed25519 signature of the manifest, same release. */
    val manifestSignatureUrl: String get() = BASE_URL + manifestAsset() + ".sig"

    /** Highest accepted manifest `sequence` (anti-rollback), per ABI:
     * arm64 keeps the historical key; armeabi-v7a gets its own
     * watermark so the two manifests never block each other. */
    private const val PREF_MANIFEST_SEQUENCE = "manifest_sequence"

    private fun sequencePrefKey(): String =
        if (deviceAbi() == dev.vexa.vpn.domain.cores.CoreManifest.ABI_ARMV7) {
            PREF_MANIFEST_SEQUENCE + "_armeabi_v7a"
        } else {
            PREF_MANIFEST_SEQUENCE
        }

    private const val MAX_MANIFEST_BYTES = 1024 * 1024
    private const val MAX_SIGNATURE_BYTES = 4 * 1024
    private const val MAX_ASSET_BYTES = 512L * 1024 * 1024

    enum class Status { NotInstalled, Installed, UpdateAvailable, Quarantined }

    data class CoreState(
        val id: String,
        val catalog: CatalogItem?,
        val installed: InstalledCore?,
        val status: Status,
    ) {
        val displayName: String
            get() = catalog?.displayName
                ?: dev.vexa.vpn.domain.cores.CoreId.fromWireName(id)?.displayName
                ?: id
        val installedVersion: String? get() = installed?.version
        val availableVersion: String? get() = catalog?.version
        val canRollback: Boolean get() = installed?.prevVersion != null
    }

    @Volatile private var rootDir: File? = null
    @Volatile private var catalog: List<CatalogItem> = emptyList()

    /**
     * True only while [catalog] came from a manifest whose Ed25519
     * signature verified (fresh download or verified cache). Installs
     * refuse to run without it, so no code path can download a core
     * from an unauthenticated manifest.
     */
    @Volatile private var catalogVerified: Boolean = false
    @Volatile private var installed: Map<String, InstalledCore> = emptyMap()

    private val lock = Any()
    private val installLocks = HashMap<String, Any>()

    private val _statesFlow = MutableStateFlow<List<CoreState>>(emptyList())
    val statesFlow: StateFlow<List<CoreState>> = _statesFlow.asStateFlow()

    // Relay-style DoH-pinned download (see DohPinnedDownloader):
    // on by default, since it only helps on censored lines and falls
    // back to a normal download when every provider fails.
    @Volatile private var prefs: android.content.SharedPreferences? = null
    private val _dohEnabled = MutableStateFlow(true)
    val dohEnabled: StateFlow<Boolean> = _dohEnabled.asStateFlow()
    private val _lastDohProvider = MutableStateFlow<String?>(null)
    val lastDohProvider: StateFlow<String?> = _lastDohProvider.asStateFlow()

    fun setDohEnabled(enabled: Boolean) {
        _dohEnabled.value = enabled
        prefs?.edit()?.putBoolean("doh_download", enabled)?.apply()
    }

    private fun noteDohProvider(name: String) {
        _lastDohProvider.value = name
        // Shared pinned fetches order providers by the same
        // last-good name.
        dev.vexa.vpn.domain.model.DohRoutingState.lastProvider = name
        prefs?.edit()?.putString("doh_last_provider", name)?.apply()
    }

    /**
     * Setup-page DoH test (blocking; call off the main thread):
     * resolve github.com through the DoH providers, remember the
     * one that answered as [lastDohProvider], and return its name.
     * Throws with the per-provider reasons when none could.
     */
    fun testDoh(): String {
        val provider = DohPinnedDownloader(_lastDohProvider.value).testResolve()
        noteDohProvider(provider)
        return provider
    }

    val isInitialized: Boolean get() = rootDir != null

    /**
     * Binds the store to filesDir/store, loads installed.json and the
     * cached catalog, and quarantines any JNI core whose crash marker
     * survived from a dead process (rolling back to prev). Safe to
     * call repeatedly; controllers also call it lazily via [ensure].
     */
    fun init(context: Context) {
        val sp = context.applicationContext
            .getSharedPreferences("core_store", Context.MODE_PRIVATE)
        prefs = sp
        _dohEnabled.value = sp.getBoolean("doh_download", true)
        _lastDohProvider.value = sp.getString("doh_last_provider", null)
        if (dev.vexa.vpn.domain.model.DohRoutingState.lastProvider == null) {
            dev.vexa.vpn.domain.model.DohRoutingState.lastProvider =
                _lastDohProvider.value
        }
        val root = File(context.applicationContext.filesDir, "store")
        synchronized(lock) {
            if (rootDir == root) return
            root.mkdirs()
            rootDir = root
            installed = CoreStoreLogic.parseInstalled(
                runCatching { File(root, "installed.json").readText() }.getOrNull(),
            )
            // Cached catalog: only trusted with its cached signature.
            // A cache written before manifest signing existed, or one
            // whose signature is missing/wrong, is ignored (empty
            // catalog, refresh required) -- never used to download.
            val cachedManifest = runCatching {
                File(root, "catalog.json").readBytes()
            }.getOrNull()
            val cachedSignature = runCatching {
                File(root, "catalog.json.sig").readText()
            }.getOrNull()
            val cachedTrust = cachedManifest?.let {
                runCatching {
                    CoreManifestSignature.requireValid(
                        it, cachedSignature,
                        appVersionCode = BuildConfig.VERSION_CODE,
                        highestSeenSequence = sp.getLong(
                            sequencePrefKey(), 0L,
                        ),
                    )
                }.getOrNull()
            }
            if (cachedManifest != null && cachedTrust != null) {
                // A cached manifest for the other ABI parses to an
                // empty catalog here and is never offered.
                catalog = CoreStoreLogic.parseManifest(
                    cachedManifest.toString(Charsets.UTF_8),
                    deviceAbi()
                        ?: dev.vexa.vpn.domain.cores.CoreManifest.ABI_ARM64,
                )
                catalogVerified = catalog.isNotEmpty()
            } else {
                if (cachedManifest != null) {
                    Log.w(
                        TAG,
                        "cached cores manifest has no valid signature; " +
                            "ignoring it until the catalog is refreshed",
                    )
                }
                catalog = emptyList()
                catalogVerified = false
            }
            runQuarantineLocked(root)
            publishLocked()
        }
    }

    fun ensure(context: Context) {
        if (rootDir == null) init(context)
    }

    private fun root(): File =
        rootDir ?: throw IllegalStateException("CoreStore.init(context) was not called")

    /** Store root for path building in controllers (may not exist yet). */
    fun rootOrNull(): File? = rootDir

    // ---- queries ----------------------------------------------------

    fun catalog(): List<CatalogItem> = catalog

    fun installed(id: String): InstalledCore? = installed[CoreStoreLogic.normalizeId(id)]

    fun isInstalled(id: String): Boolean =
        rootDir?.let { CoreStoreLogic.entryFile(it, installed[CoreStoreLogic.normalizeId(id)]) != null } ?: false

    fun installedVersion(id: String): String? = installed[CoreStoreLogic.normalizeId(id)]?.version

    /** Entry file of the live version, or null when not installed /
     * quarantined. Controllers fail closed on null. */
    fun entryFile(id: String): File? =
        rootDir?.let { CoreStoreLogic.entryFile(it, installed[CoreStoreLogic.normalizeId(id)]) }

    /** Like [entryFile] but throws with a user-readable reason. */
    fun requireEntry(id: String): File =
        CoreStoreLogic.requireEntry(root(), installed[CoreStoreLogic.normalizeId(id)], CoreStoreLogic.normalizeId(id))

    /** Directory holding the live version's files (transports, …). */
    fun currentDir(id: String): File? =
        entryFile(id)?.let { CoreStoreLogic.currentDir(root(), CoreStoreLogic.normalizeId(id)) }

    /** A sibling file of the entry (e.g. tor transports), or null. */
    fun siblingFile(id: String, name: String): File? {
        if (!CoreStoreLogic.isValidRelativePath(name)) return null
        val dir = currentDir(id) ?: return null
        return File(dir, name).takeIf { it.isFile && it.length() > 0 }
    }

    fun states(): List<CoreState> {
        // Every known core is listed even before the first catalog
        // refresh (and dnsscan, which is never published), so the
        // Cores screen never hides a core the app may ask for.
        val abi = deviceAbi()
            ?: dev.vexa.vpn.domain.cores.CoreManifest.ABI_ARM64
        val known = dev.vexa.vpn.domain.cores.CoreId.entries
            .map { it.wireName }
            .filter {
                dev.vexa.vpn.domain.cores.CoreManifest.coreAvailableOn(it, abi)
            }
        val ids = (known + catalog.map { it.id } + installed.keys).distinct()
        return ids.map { id ->
            val item = catalog.firstOrNull { it.id == id }
            val core = installed[id]
            val status = when {
                core == null -> Status.NotInstalled
                core.quarantined -> Status.Quarantined
                item != null && item.version != core.version -> Status.UpdateAvailable
                else -> Status.Installed
            }
            CoreState(id, item, core, status)
        }
    }

    fun state(id: String): CoreState =
        states().firstOrNull { it.id == CoreStoreLogic.normalizeId(id) }
            ?: CoreState(CoreStoreLogic.normalizeId(id), null, null, Status.NotInstalled)

    private fun publishLocked() {
        _statesFlow.value = states()
    }

    private fun persistLocked() {
        CoreStoreLogic.writeAtomically(
            File(root(), "installed.json"),
            CoreStoreLogic.encodeInstalled(installed),
        )
        publishLocked()
    }

    // ---- catalog / install -------------------------------------------

    /**
     * Fetches cores-manifest.json and its detached Ed25519 signature
     * from the pinned cores release. The signature is verified over
     * the exact manifest bytes before anything is parsed, cached, or
     * offered for download: an unsigned or wrongly signed manifest
     * fails the refresh and leaves the previous (verified) catalog —
     * or no catalog — in place.
     */
    suspend fun refreshCatalog(): Result<List<CatalogItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val abi = deviceAbi()
                ?: throw IllegalStateException(
                    "no Vexa cores for this device ABI " +
                        "(${android.os.Build.SUPPORTED_ABIS.joinToString()}); " +
                        "arm64-v8a or armeabi-v7a required",
                )
            val manifestBytes = downloadBytes(
                manifestUrl, MAX_MANIFEST_BYTES, "cores manifest",
            )
            val signatureText = downloadText(
                manifestSignatureUrl, MAX_SIGNATURE_BYTES,
                "cores manifest signature (${CoreManifestSignature.SIGNATURE_ASSET})",
            )
            val trust = CoreManifestSignature.requireValid(
                manifestBytes, signatureText,
                appVersionCode = BuildConfig.VERSION_CODE,
                highestSeenSequence = prefs?.getLong(
                    sequencePrefKey(), 0L,
                ) ?: 0L,
            )
            val text = manifestBytes.toString(Charsets.UTF_8)
            // Anti-replay: a validly signed but stale manifest must
            // not replace the catalog. Cache/installed cores are
            // untouched either way (see ManifestFreshness).
            val freshnessManifest =
                dev.vexa.vpn.domain.cores.CoreManifestParser.parse(text, abi)
            dev.vexa.vpn.domain.cores.ManifestFreshness.requireFresh(
                freshnessManifest.generatedAt,
                freshnessManifest.expiresAt,
                System.currentTimeMillis(),
            )
            val parsed = CoreStoreLogic.parseManifest(text, abi)
            check(parsed.isNotEmpty()) { "cores manifest is empty or invalid" }
            synchronized(lock) {
                catalog = parsed
                catalogVerified = true
                // Signature first: a crash between the two writes
                // leaves a mismatched pair, which init then refuses.
                CoreStoreLogic.writeAtomically(
                    File(root(), "catalog.json.sig"), signatureText,
                )
                CoreStoreLogic.writeAtomically(File(root(), "catalog.json"), text)
                // Anti-rollback watermark: only ever moves forward,
                // and only for a manifest that verified above.
                val seen = prefs?.getLong(sequencePrefKey(), 0L) ?: 0L
                if (trust.sequence > seen) {
                    prefs?.edit()
                        ?.putLong(sequencePrefKey(), trust.sequence)
                        ?.apply()
                }
                publishLocked()
            }
            parsed
        }
    }

    /**
     * Downloads and installs [id] (also used for updates). The asset
     * URL is built here from the pinned [BASE_URL] plus the bare file
     * name in the manifest; no caller can influence the origin.
     * SHA-256 is verified before unpacking; the swap keeps the old
     * version as prev. [onProgress] receives (downloaded, total)
     * bytes, total 0 when unknown.
     */
    suspend fun install(
        id: String,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): Result<InstalledCore> = withContext(Dispatchers.IO) {
        runCatching { installBlocking(id, onProgress) }
    }

    fun installBlocking(
        id: String,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): InstalledCore {
        @Suppress("NAME_SHADOWING") val id = CoreStoreLogic.normalizeId(id)
        val itemLock = synchronized(installLocks) { installLocks.getOrPut(id) { Any() } }
        synchronized(itemLock) {
            val root = root()
            // Fail closed: only a signature-verified catalog may
            // drive a download (see refreshCatalog / init).
            check(catalogVerified) {
                "cores catalog is not signature-verified; refresh the " +
                    "catalog first (an unsigned manifest is refused)"
            }
            val item = catalog.firstOrNull { it.id == id }
                ?: throw IllegalStateException(
                    "core $id is not in the catalog; refresh the catalog first",
                )
            val itemDir = CoreStoreLogic.itemDir(root, id).apply { mkdirs() }
            val download = File(itemDir, "download-" + System.nanoTime() + ".part")
            val staging = File(itemDir, "staging-" + System.nanoTime())
            try {
                downloadAsset(BASE_URL + item.asset, download, item.sizeBytes, onProgress)
                val digest = CoreStoreLogic.sha256Hex(download)
                check(digest == item.sha256) {
                    "SHA-256 mismatch for ${item.asset}: manifest ${item.sha256}, got $digest"
                }
                CoreStoreLogic.unpackZip(download, staging)
                CoreStoreLogic.verifyStaged(staging, item)
                val previous = installed[id]
                val record = synchronized(lock) {
                    val swapped = CoreStoreLogic.swapIn(root, item, staging, System.currentTimeMillis())
                    val withPrev = if (previous != null &&
                        CoreStoreLogic.prevDir(root, id).isDirectory
                    ) {
                        swapped.copy(
                            prevVersion = previous.version,
                            prevSha256 = previous.sha256,
                            prevEntry = previous.entry,
                        )
                    } else {
                        swapped
                    }
                    installed = installed + (id to withPrev)
                    persistLocked()
                    withPrev
                }
                Log.i(TAG, "installed $id ${item.version}")
                return record
            } finally {
                download.delete()
                staging.deleteRecursively()
            }
        }
    }

    /** Removes current+prev and the installed record. Running cores
     * keep their open files on Linux; the next start fails closed. */
    fun uninstall(id: String): Boolean {
        @Suppress("NAME_SHADOWING") val id = CoreStoreLogic.normalizeId(id)
        val itemLock = synchronized(installLocks) { installLocks.getOrPut(id) { Any() } }
        synchronized(itemLock) {
            synchronized(lock) {
                val root = rootDir ?: return false
                CoreStoreLogic.itemDir(root, id).deleteRecursively()
                CoreStoreLogic.markerFile(root, id).delete()
                if (id !in installed) {
                    publishLocked()
                    return false
                }
                installed = installed - id
                persistLocked()
                Log.i(TAG, "uninstalled $id")
                return true
            }
        }
    }

    /** Swaps current <-> prev. False when there is no prev. */
    fun rollback(id: String): Boolean {
        @Suppress("NAME_SHADOWING") val id = CoreStoreLogic.normalizeId(id)
        val itemLock = synchronized(installLocks) { installLocks.getOrPut(id) { Any() } }
        synchronized(itemLock) {
            synchronized(lock) {
                val root = rootDir ?: return false
                val core = installed[id] ?: return false
                if (core.prevVersion == null) return false
                if (!CoreStoreLogic.swapCurrentAndPrev(root, id)) return false
                installed = installed + (id to core.copy(
                    version = core.prevVersion,
                    sha256 = core.prevSha256,
                    entry = core.prevEntry.ifBlank { core.entry },
                    prevVersion = core.version,
                    prevSha256 = core.sha256,
                    prevEntry = core.entry,
                    quarantinedVersion = core.quarantinedVersion
                        ?.takeIf { it != core.prevVersion },
                    quarantineReason = if (core.quarantinedVersion == core.prevVersion) {
                        ""
                    } else {
                        core.quarantineReason
                    },
                ))
                persistLocked()
                Log.i(TAG, "rolled back $id to ${core.prevVersion}")
                return true
            }
        }
    }

    // ---- JNI crash marker / quarantine --------------------------------

    /**
     * Loads a JNI core with System.load under the crash marker: the
     * marker (pid + version) is written before the load and cleared
     * when it returns. If the process dies inside native code, the
     * next [init] sees a marker from a dead pid, quarantines that
     * version and rolls back to prev. A clean UnsatisfiedLinkError
     * quarantines immediately and rethrows as
     * [CoreStoreLogic.CoreQuarantinedException].
     */
    fun loadJni(id: String): File {
        @Suppress("NAME_SHADOWING") val id = CoreStoreLogic.normalizeId(id)
        val entry = requireEntry(id)
        beginJniUse(id)
        // Dependency libraries shipped beside the entry (OpenConnect's
        // GnuTLS stack, zeptun's libzeptun.so) must be loaded first;
        // the dynamic linker will not search filesDir on its own.
        // CLI siblings (*_cli.so) are executables, not libraries.
        val dir = entry.parentFile
        if (dir != null) {
            for (name in installed[id]?.files.orEmpty()) {
                if (name == entry.name || !name.endsWith(".so")) continue
                if (name.contains("_cli")) continue
                val sibling = File(dir, name)
                if (sibling.isFile) {
                    runCatching { System.load(sibling.absolutePath) }
                        .onFailure { Log.w(TAG, "sibling $name of $id did not load: ${it.message}") }
                }
            }
        }
        try {
            System.load(entry.absolutePath)
        } catch (e: UnsatisfiedLinkError) {
            endJniUse(id)
            quarantineNow(id, "System.load failed: ${e.message}")
            throw CoreStoreLogic.CoreQuarantinedException(
                id, installed[id]?.quarantinedVersion, e.message.orEmpty(),
            )
        }
        endJniUse(id)
        return entry
    }

    /** Marker around a native call that can crash the process
     * (e.g. Rakhsh nativeStart), not just the load. */
    fun beginJniUse(id: String) {
        @Suppress("NAME_SHADOWING") val id = CoreStoreLogic.normalizeId(id)
        val root = rootDir ?: return
        val marker = CoreStoreLogic.markerFile(root, id)
        marker.parentFile?.mkdirs()
        runCatching {
            CoreStoreLogic.writeAtomically(
                marker,
                "${Process.myPid()}\n${installed[id]?.version.orEmpty()}\n",
            )
        }
    }

    fun endJniUse(id: String) {
        @Suppress("NAME_SHADOWING") val id = CoreStoreLogic.normalizeId(id)
        val root = rootDir ?: return
        runCatching { CoreStoreLogic.markerFile(root, id).delete() }
    }

    fun quarantineNow(id: String, reason: String) {
        @Suppress("NAME_SHADOWING") val id = CoreStoreLogic.normalizeId(id)
        synchronized(lock) {
            val root = rootDir ?: return
            val core = installed[id] ?: return
            installed = installed + (id to CoreStoreLogic.quarantine(root, core, reason))
            persistLocked()
            Log.e(TAG, "quarantined $id ${core.version}: $reason")
        }
    }

    private fun runQuarantineLocked(root: File) {
        val markers = File(root, "markers").listFiles().orEmpty()
        var changed = false
        for (marker in markers) {
            if (!marker.name.endsWith(".pid")) continue
            val id = marker.name.removeSuffix(".pid")
            val lines = runCatching { marker.readLines() }.getOrDefault(emptyList())
            val pid = lines.firstOrNull()?.trim()?.toIntOrNull()
            val version = lines.getOrNull(1)?.trim().orEmpty()
            marker.delete()
            if (pid == null || pid == Process.myPid()) continue
            val core = installed[id] ?: continue
            // Only the version that was live when the marker was
            // written can be blamed; an update since then is innocent.
            if (version.isNotEmpty() && version != core.version) continue
            installed = installed + (id to CoreStoreLogic.quarantine(
                root, core, "process died while the JNI core was in use (pid $pid)",
            ))
            changed = true
            Log.e(TAG, "quarantined $id ${core.version} after crash marker from pid $pid")
        }
        if (changed) persistLocked()
    }

    // ---- download ------------------------------------------------------

    private fun openPinned(url: String): HttpURLConnection {
        check(url.startsWith(BASE_URL)) { "core download origin is pinned" }
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Vexa")
        return connection
    }

    private fun downloadText(url: String, maxBytes: Int, label: String): String =
        downloadBytes(url, maxBytes, label).toString(Charsets.UTF_8)

    /**
     * Exact bytes of a small pinned-release file (manifest or its
     * signature). Bytes, not text, because the signature is verified
     * over exactly what was downloaded.
     */
    private fun downloadBytes(url: String, maxBytes: Int, label: String): ByteArray {
        if (_dohEnabled.value) {
            try {
                var out = java.io.ByteArrayOutputStream()
                val result = DohPinnedDownloader(_lastDohProvider.value)
                    .get(url, { java.io.ByteArrayOutputStream().also { out = it } }, maxBytes.toLong())
                noteDohProvider(result.providerName)
                return out.toByteArray()
            } catch (e: Exception) {
                Log.w(TAG, "DoH $label download failed, falling back: ${e.message}")
            }
        }
        val connection = openPinned(url)
        try {
            check(connection.responseCode in 200..299) {
                if (connection.responseCode == 404) {
                    "HTTP 404 fetching $label: the cores release " +
                        "does not exist yet or is unsigned (run the " +
                        "cores-update workflow with force; it needs the " +
                        "CORES_MANIFEST_SIGNING_KEY secret) or the " +
                        "repository is private, so the app cannot " +
                        "download cores without authentication"
                } else {
                    "HTTP ${connection.responseCode} fetching $label"
                }
            }
            check(connection.url.protocol == "https") { "$label redirect left https" }
            val out = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    check(out.size() <= maxBytes) { "$label is too large" }
                }
            }
            return out.toByteArray()
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadAsset(
        url: String,
        target: File,
        expectedBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ) {
        if (_dohEnabled.value) {
            try {
                val result = DohPinnedDownloader(_lastDohProvider.value)
                    .get(url, { FileOutputStream(target) }, MAX_ASSET_BYTES) { downloaded, total ->
                        onProgress(downloaded, if (total > 0) total else expectedBytes)
                    }
                noteDohProvider(result.providerName)
                check(target.length() > 0) { "core asset download was empty" }
                return
            } catch (e: Exception) {
                Log.w(TAG, "DoH asset download failed, falling back: ${e.message}")
                target.delete()
            }
        }
        val connection = openPinned(url)
        try {
            check(connection.responseCode in 200..299) {
                if (connection.responseCode == 404) {
                    "HTTP 404 downloading core asset: the cores release " +
                        "does not exist yet (run the cores-update workflow " +
                        "with force) or the repository is private"
                } else {
                    "HTTP ${connection.responseCode} downloading core asset"
                }
            }
            check(connection.url.protocol == "https") { "core download redirect left https" }
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: expectedBytes
            check(total <= MAX_ASSET_BYTES) { "core asset is too large" }
            var downloaded = 0L
            connection.inputStream.use { input ->
                FileOutputStream(target).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        check(downloaded <= MAX_ASSET_BYTES) { "core asset is too large" }
                        out.write(buffer, 0, read)
                        onProgress(downloaded, total)
                    }
                    out.fd.sync()
                }
            }
            check(downloaded > 0) { "core asset download was empty" }
            if (total > 0) {
                check(downloaded == total) {
                    "core asset download incomplete: $downloaded of $total bytes"
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}
