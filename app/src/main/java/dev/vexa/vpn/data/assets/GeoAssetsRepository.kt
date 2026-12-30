package dev.vexa.vpn.data.assets

import dev.vexa.vpn.platform.disconnectQuietly
import dev.vexa.vpn.platform.platformHttpFailure
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.vexa.vpn.core.AppLog as Log
import dev.vexa.vpn.core.VpnManager
import dev.vexa.vpn.domain.model.GeoFilesSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

class GeoAssetsRepository(private val context: Context) : GeoAssets {
    val assetDir: File
        get() = File(context.filesDir, "assets").apply { if (!exists()) mkdirs() }

    private val origins get() = GeoOrigins(assetDir)

    private val prefs get() = context.getSharedPreferences(SEED_PREFS, Context.MODE_PRIVATE)

    private val bundledSource: GeoFilesSource? by lazy {
        val repo = runCatching { context.assets.open(BUNDLED_FROM).bufferedReader().use { it.readText().trim() } }.getOrNull()
        GeoFilesSource.entries.firstOrNull { it.repo == repo }
    }

    override val unmetered: Boolean
        get() {
            val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
            @Suppress("DEPRECATION")
            return connectivity.allNetworks.mapNotNull(connectivity::getNetworkCapabilities).any { network ->
                network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
        }

    override fun allPresent(): Boolean = state().all { it.present }

    override fun state(): List<GeoAsset> = FILES.map { name ->
        val file = File(assetDir, name)
        val size = if (file.exists()) file.length() else 0L
        val seeded = prefs.getLong(seedSizeKey(name), -1L)
        GeoAsset(
            name = name,
            present = size > 0,
            sizeBytes = size,
            updatedAt = if (file.exists()) file.lastModified() else 0L,
            source = origins.sourceOf(name),
            imported = origins.isImported(name) || !origins.isKnown(name) && seeded > 0L && seeded != size,
        )
    }

    suspend fun seedBundled(installedAt: Long): Unit = withContext(Dispatchers.IO) {
        val updated = prefs.getLong(KEY_SEED_INSTALL, -1L) != installedAt
        for (name in FILES) {
            val size = File(assetDir, name).length()
            val ours = prefs.getLong(seedSizeKey(name), -1L) == size
            if (size <= 0L || updated && ours) copyBundled(name)
        }
        if (updated) prefs.edit().putLong(KEY_SEED_INSTALL, installedAt).apply()
    }

    override suspend fun installBundled(source: GeoFilesSource, names: List<String>): Boolean = withContext(Dispatchers.IO) {
        source == bundledSource && names.all(::copyBundled)
    }

    private fun copyBundled(name: String): Boolean = runCatching {
        val target = File(assetDir, name)
        val temp = File(assetDir, "$name.seed")
        context.assets.open(name).use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        if (temp.length() <= 0L) {
            temp.delete()
            error("bundled asset $name is empty")
        }
        // The bundled copy is held to the same pin as a download
        // (GeoPins): a bundled file that does not match its pinned
        // SHA-256 is refused, and the file already in place stays.
        val source = bundledSource
        if (source == null || !GeoPins.verifyFile(source, name, temp)) {
            temp.delete()
            error(
                "bundled asset $name does not match its pinned SHA-256 " +
                    "for ${source?.repo ?: "an unknown source"}; refusing it",
            )
        }
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) error("could not move seeded $name into place")
        prefs.edit().putLong(seedSizeKey(name), target.length()).apply()
        origins.downloaded(name, bundledSource)
        Log.i(TAG, "$name is the copy from inside the app")
    }.onFailure { Log.w(TAG, "seeding $name failed", it) }.isSuccess

    override suspend fun download(source: GeoFilesSource, names: List<String>): Boolean = withContext(Dispatchers.IO) {
        names.all { name ->
            runCatching {
                // Pinned tag + pinned SHA-256 only (GeoPins): an
                // unpinned source/file is refused before any network
                // request, and `latest` is never fetched.
                val url = GeoPins.downloadUrl(source, name) ?: error(
                    "no pinned SHA-256 for $name from ${source.repo}; " +
                        "download refused (add a reviewed pin in GeoPins " +
                        "first, see docs/BUILD.md)",
                )
                download(url, File(assetDir, name), source, name)
                origins.downloaded(name, source)
            }.onFailure { Log.w(TAG, "could not download $name from ${source.repo}", it) }.isSuccess
        }
    }

    override suspend fun importBytes(bytes: ByteArray, name: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            // A hand import is the user's own file, so no hash pin;
            // but it may only ever replace a known geo file.
            require(name in FILES) { "not a geo file: $name" }
            val target = File(assetDir, name)
            target.outputStream().use { it.write(bytes) }
            origins.imported(name)
            target.length() > 0
        }.getOrDefault(false)
    }

    private fun download(url: String, target: File, source: GeoFilesSource, name: String) {
        // Fail closed: no silent direct retry while a session is
        // up — that would reveal the real IP to the download
        // host. Through the tunnel SOCKS when connected; direct
        // only when no session is active or the tunnel carries
        // this app itself (OpenConnect/IKEv2).
        val socks = VpnManager.sensitiveSocksPort("Geo download")
        if (socks != null) {
            download(url, target, source, name, Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(LOCALHOST, socks)))
        } else {
            download(url, target, source, name, Proxy.NO_PROXY)
        }
    }

    private fun download(
        url: String,
        target: File,
        source: GeoFilesSource,
        name: String,
        proxy: Proxy,
    ) {
        val connection = (URL(url).openConnection(proxy) as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Vexa")
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("HTTP ${connection.responseCode}")
            }

            if (connection.url.protocol != "https") {
                throw IllegalStateException("geo download redirect left https")
            }
            val temp = File(target.parentFile, "${target.name}.part")
            try {
                var got = 0L
                connection.inputStream.use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            got += read
                            if (got > MAX_GEO_BYTES) {
                                throw IllegalStateException("geo download is too large")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                val expected = connection.contentLengthLong
                if (got <= 0 || (expected > 0 && got != expected)) {
                    throw IllegalStateException(if (got <= 0) "empty download" else "incomplete download: $got of $expected bytes")
                }
                // Pinned SHA-256 gate: a mismatch deletes the
                // download and leaves the file in place untouched.
                if (!GeoPins.verifyFile(source, name, temp)) {
                    throw IllegalStateException(
                        "SHA-256 mismatch for $name from ${source.repo}: " +
                            "pinned ${GeoPins.pinFor(source, name)?.sha256}, " +
                            "got ${GeoPins.sha256Hex(temp)}; download refused",
                    )
                }
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    throw IllegalStateException("could not move downloaded $name into place")
                }
            } catch (e: Exception) {
                temp.delete()
                throw e
            }

            context.getSharedPreferences(SEED_PREFS, Context.MODE_PRIVATE)
                .edit().remove(seedSizeKey(target.name)).apply()
        } catch (e: NullPointerException) {
            throw platformHttpFailure(e)
        } finally {
            connection.disconnectQuietly()
        }
    }

    companion object {
        private const val TAG = "GeoAssets"
        private const val LOCALHOST = "127.0.0.1"
        private const val SEED_PREFS = "vexa_geo_seed"
        private const val KEY_SEED_INSTALL = "seeded_install"
        private const val BUNDLED_FROM = "geo.source"

        // Bundled geo files are ~15 MB; this only stops a hostile or
        // broken download from filling the disk before the hash gate.
        private const val MAX_GEO_BYTES = 128L * 1024 * 1024
        private fun seedSizeKey(name: String) = "seed_size_$name"

        const val GEOIP = "geoip.dat"
        const val GEOSITE = "geosite.dat"

        val FILES = listOf(GEOIP, GEOSITE)
    }
}
