package dev.vexa.vpn.core.store

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Pure filesystem/JSON logic of the modular core store. No Android
 * types here so it is unit-testable on the JVM; [CoreStore] is the
 * Android-facing singleton that owns downloading.
 *
 * Layout under the store root (filesDir/store):
 *   installed.json
 *   catalog.json            (last fetched manifest, cached verbatim)
 *   catalog.json.sig        (its Ed25519 signature; cache is only
 *                            trusted when this verifies, see CoreStore)
 *   items/<id>/current/     (live version, entry file inside)
 *   items/<id>/prev/        (previous version, for rollback)
 *   items/<id>/staging-…/   (unpack target during install)
 *   markers/<id>.pid        (JNI crash marker, see CoreStore)
 *
 * A core is only ever installed from the pinned manifest in
 * [CoreStore]; this logic never sees a user-supplied URL. The asset
 * name from the manifest is a bare file name, the SHA-256 is checked
 * before anything is unpacked, and the swap into current/ happens
 * only after the staged tree verifies.
 */
object CoreStoreLogic {

    enum class Kind { EXEC, JNI, DATA }

    /** One downloadable core from cores-manifest.json. */
    data class CatalogItem(
        val id: String,
        val version: String,
        val kind: Kind,
        /** Entry file inside the unpacked item, e.g. "xray" or "libtor.so". */
        val entry: String,
        /** Bare asset file name in the pinned release, e.g. "xray.zip". */
        val asset: String,
        /** SHA-256 (hex) of the asset zip, from the manifest. */
        val sha256: String,
        /** Download size of the asset in bytes, 0 when unknown. */
        val sizeBytes: Long = 0,
        /** Extra files that must exist after unpacking (transports, …). */
        val files: List<String> = emptyList(),
        val displayName: String = id,
        /** Upstream source the core was built from (informational). */
        val sourceUrl: String = "",
        /** Exact upstream tag/commit the core was built from. */
        val sourceRef: String = "",
    )

    data class InstalledCore(
        val id: String,
        val version: String,
        val sha256: String = "",
        val entry: String = "",
        val kind: Kind = Kind.EXEC,
        val installedAt: Long = 0,
        val prevVersion: String? = null,
        val prevSha256: String = "",
        val prevEntry: String = "",
        val quarantinedVersion: String? = null,
        val quarantineReason: String = "",
        /** Sibling files of the live version (JNI preload, transports). */
        val files: List<String> = emptyList(),
    ) {
        /**
         * True only while the quarantined version is the live one.
         * After a crash rollback, [quarantinedVersion] still records
         * what crashed but the restored prev version runs normally.
         */
        val quarantined: Boolean get() = quarantinedVersion != null && quarantinedVersion == version
    }

    class CoreNotInstalledException(val coreId: String) :
        Exception("core not installed: $coreId (download it from the Cores section)")

    class CoreQuarantinedException(val coreId: String, val version: String?, reason: String) :
        Exception("core quarantined after a crash: $coreId ${version.orEmpty()} $reason".trim())

    // Manifest parsing/validation is NOT reimplemented here: the single
    // canonical parser lives in shared domain/cores (CoreManifestParser)
    // and build-cores.sh emits exactly that schema. This object only
    // adapts its result to the app-layer types below.
    fun isValidId(id: String): Boolean =
        dev.vexa.vpn.domain.cores.CoreManifestParser.isValidId(id)

    /** Relative path inside an item: no absolute, no "..", no backslash. */
    fun isValidRelativePath(path: String): Boolean =
        dev.vexa.vpn.domain.cores.CoreManifestParser.isValidRelativePath(path)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Canonical core id; "sing-box" is accepted as an alias of "singbox". */
    fun normalizeId(id: String): String =
        dev.vexa.vpn.domain.cores.CoreId.normalize(id)

    /**
     * Parses cores-manifest.json (unified schema, see shared
     * domain/cores/CoreModels.kt). Entries that fail validation are
     * dropped, never repaired.
     */
    fun parseManifest(
        text: String,
        expectedAbi: String = dev.vexa.vpn.domain.cores.CoreManifest.ABI_ARM64,
    ): List<CatalogItem> =
        dev.vexa.vpn.domain.cores.CoreManifestParser.parse(text, expectedAbi).items.map { item ->
            CatalogItem(
                id = item.id,
                version = item.version,
                kind = when (item.kind) {
                    dev.vexa.vpn.domain.cores.CoreKind.EXEC -> Kind.EXEC
                    dev.vexa.vpn.domain.cores.CoreKind.JNI -> Kind.JNI
                    dev.vexa.vpn.domain.cores.CoreKind.DATA -> Kind.DATA
                },
                entry = item.entry,
                asset = item.asset,
                sha256 = item.sha256,
                sizeBytes = item.sizeBytes,
                files = item.files,
                displayName = item.displayName,
                sourceUrl = item.sourceUrl,
                sourceRef = item.sourceRef,
            )
        }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    // ---- installed.json -------------------------------------------

    fun parseInstalled(text: String?): Map<String, InstalledCore> {
        if (text.isNullOrBlank()) return emptyMap()
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return emptyMap()
        val items = root["items"] as? JsonObject ?: return emptyMap()
        return items.entries.mapNotNull { (id, element) ->
            val o = element as? JsonObject ?: return@mapNotNull null
            if (!isValidId(id)) return@mapNotNull null
            val version = o.str("version")?.trim().orEmpty()
            if (version.isBlank()) return@mapNotNull null
            id to InstalledCore(
                id = id,
                version = version,
                sha256 = o.str("sha256").orEmpty(),
                entry = o.str("entry").orEmpty(),
                kind = when (o.str("kind")?.lowercase()) {
                    "jni" -> Kind.JNI
                    "data" -> Kind.DATA
                    else -> Kind.EXEC
                },
                installedAt = (o["installedAt"] as? JsonPrimitive)?.longOrNull ?: 0,
                prevVersion = o.str("prevVersion")?.takeIf { it.isNotBlank() },
                prevSha256 = o.str("prevSha256").orEmpty(),
                prevEntry = o.str("prevEntry").orEmpty(),
                quarantinedVersion = o.str("quarantinedVersion")?.takeIf { it.isNotBlank() },
                quarantineReason = o.str("quarantineReason").orEmpty(),
                files = (o["files"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                    ?.filter { isValidRelativePath(it) }
                    .orEmpty(),
            )
        }.toMap()
    }

    fun encodeInstalled(installed: Map<String, InstalledCore>): String = buildJsonObject {
        put("schema", 1)
        putJsonObject("items") {
            for ((id, core) in installed.toSortedMap()) {
                putJsonObject(id) {
                    put("version", core.version)
                    put("sha256", core.sha256)
                    put("entry", core.entry)
                    put("kind", core.kind.name.lowercase())
                    put("installedAt", core.installedAt)
                    core.prevVersion?.let { put("prevVersion", it) }
                    put("prevSha256", core.prevSha256)
                    put("prevEntry", core.prevEntry)
                    core.quarantinedVersion?.let { put("quarantinedVersion", it) }
                    if (core.quarantineReason.isNotBlank()) {
                        put("quarantineReason", core.quarantineReason)
                    }
                    if (core.files.isNotEmpty()) {
                        putJsonArray("files") {
                            for (name in core.files) {
                                add(JsonPrimitive(name))
                            }
                        }
                    }
                }
            }
        }
    }.toString()

    /** Atomic write: tmp file in the same directory, fsync, rename. */
    fun writeAtomically(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp-" + System.nanoTime())
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                target.delete()
                check(tmp.renameTo(target)) { "could not write ${target.name}" }
            }
        } finally {
            tmp.delete()
        }
    }

    // ---- paths ------------------------------------------------------

    fun itemDir(root: File, id: String): File = File(File(root, "items"), id)
    fun currentDir(root: File, id: String): File = File(itemDir(root, id), "current")
    fun prevDir(root: File, id: String): File = File(itemDir(root, id), "prev")
    fun markerFile(root: File, id: String): File = File(File(root, "markers"), "$id.pid")

    /**
     * The gate every controller goes through: the entry file of the
     * installed, non-quarantined version, or null. Null means fail
     * closed with "core not installed" — never a bundled fallback.
     */
    fun entryFile(root: File, installed: InstalledCore?): File? {
        val core = installed ?: return null
        if (core.quarantined) return null
        if (!isValidRelativePath(core.entry)) return null
        val entry = File(currentDir(root, core.id), core.entry)
        return entry.takeIf { it.isFile && it.length() > 0 }
    }

    fun requireEntry(root: File, installed: InstalledCore?, id: String): File {
        if (installed != null && installed.quarantined) {
            throw CoreQuarantinedException(id, installed.quarantinedVersion, installed.quarantineReason)
        }
        return entryFile(root, installed) ?: throw CoreNotInstalledException(id)
    }

    // ---- hashing / unpacking ---------------------------------------

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Unpacks [zip] into [staging] (created fresh). Zip-slip entries
     * abort the whole unpack; symlink entries are written as plain
     * files (their target text), never as links, so nothing can point
     * outside the item directory. Size caps keep a hostile or broken
     * asset from filling the disk: the SHA-256 already matched the
     * manifest, this is defence in depth.
     */
    fun unpackZip(zip: File, staging: File, maxTotalBytes: Long = MAX_UNPACKED_BYTES) {
        staging.deleteRecursively()
        check(staging.mkdirs()) { "could not create staging directory" }
        val stagingPath = staging.canonicalPath
        var total = 0L
        var entries = 0
        ZipInputStream(FileInputStream(zip).buffered()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                entries++
                check(entries <= MAX_ENTRIES) { "core asset has too many files" }
                val name = entry.name.replace('\\', '/')
                check(isValidRelativePath(name.trimEnd('/'))) {
                    "core asset contains an unsafe path: $name"
                }
                val target = File(staging, name)
                check(target.canonicalPath.startsWith(stagingPath + File.separator)) {
                    "core asset escapes its directory: $name"
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            check(total <= maxTotalBytes) { "core asset unpacks too large" }
                            out.write(buffer, 0, read)
                        }
                    }
                    // Cores are executables or JNI libraries in a private
                    // directory; owner-only rwx is the whole surface.
                    target.setReadable(false, false); target.setReadable(true, true)
                    target.setWritable(false, false); target.setWritable(true, true)
                    target.setExecutable(false, false); target.setExecutable(true, true)
                }
                input.closeEntry()
            }
        }
        check(entries > 0) { "core asset is empty" }
    }

    /** Entry + declared files must exist and be non-empty after unpack. */
    fun verifyStaged(staging: File, item: CatalogItem) {
        val entry = File(staging, item.entry)
        check(entry.isFile && entry.length() > 0) {
            "core asset ${item.asset} has no entry file ${item.entry}"
        }
        for (name in item.files) {
            val file = File(staging, name)
            check(file.isFile && file.length() > 0) {
                "core asset ${item.asset} is missing $name"
            }
        }
    }

    // ---- install / rollback / quarantine ----------------------------

    /**
     * Atomic install of an already verified [staging] tree:
     * current -> prev (old prev dropped), staging -> current. On any
     * failure the previous current is restored when possible.
     * Returns the new installed record; the caller persists it.
     */
    fun swapIn(root: File, item: CatalogItem, staging: File, now: Long): InstalledCore {
        val dir = itemDir(root, item.id).apply { mkdirs() }
        val current = File(dir, "current")
        val prev = File(dir, "prev")
        val oldPrev = File(dir, "prev-old-" + System.nanoTime())
        var movedCurrentToPrev = false
        try {
            if (prev.exists()) check(prev.renameTo(oldPrev)) { "could not rotate prev" }
            if (current.exists()) {
                check(current.renameTo(prev)) { "could not rotate current to prev" }
                movedCurrentToPrev = true
            }
            check(staging.renameTo(current)) { "could not move staged core into place" }
        } catch (e: Exception) {
            // Best-effort restore: never leave the item with no current
            // when a working one existed before the swap.
            if (!current.exists() && movedCurrentToPrev && prev.exists()) {
                prev.renameTo(current)
            }
            if (!prev.exists() && oldPrev.exists()) oldPrev.renameTo(prev)
            throw e
        } finally {
            oldPrev.deleteRecursively()
        }
        return InstalledCore(
            id = item.id,
            version = item.version,
            sha256 = item.sha256,
            entry = item.entry,
            kind = item.kind,
            installedAt = now,
            // Filled by the caller from the previous record; swapIn
            // only knows the filesystem.
            prevVersion = null,
            files = item.files,
        )
    }

    /**
     * Swaps current <-> prev. Returns false when there is no prev to
     * roll back to. The caller updates the installed record.
     */
    fun swapCurrentAndPrev(root: File, id: String): Boolean {
        val dir = itemDir(root, id)
        val current = File(dir, "current")
        val prev = File(dir, "prev")
        if (!prev.isDirectory) return false
        val holding = File(dir, "swap-" + System.nanoTime())
        if (current.exists() && !current.renameTo(holding)) return false
        if (!prev.renameTo(current)) {
            if (holding.exists()) holding.renameTo(current)
            return false
        }
        if (holding.exists() && !holding.renameTo(prev)) {
            // Current is the rolled-back version now; the displaced
            // one could not become prev, drop it rather than strand it.
            holding.deleteRecursively()
        }
        return true
    }

    /**
     * Quarantine after a JNI crash: the crashed version is removed
     * and prev (when present) becomes current. Returns the updated
     * record, or null when nothing was installed.
     */
    fun quarantine(root: File, installed: InstalledCore, reason: String): InstalledCore {
        val dir = itemDir(root, installed.id)
        val current = File(dir, "current")
        val prev = File(dir, "prev")
        val crashedVersion = installed.version
        if (installed.prevVersion != null && prev.isDirectory) {
            current.deleteRecursively()
            if (prev.renameTo(current)) {
                return installed.copy(
                    version = installed.prevVersion,
                    sha256 = installed.prevSha256,
                    entry = installed.prevEntry.ifBlank { installed.entry },
                    prevVersion = null,
                    prevSha256 = "",
                    prevEntry = "",
                    quarantinedVersion = crashedVersion,
                    quarantineReason = reason,
                )
            }
        }
        // No usable prev: keep the files for inspection but gate every
        // use through the quarantine flag (entryFile returns null).
        return installed.copy(
            quarantinedVersion = crashedVersion,
            quarantineReason = reason,
        )
    }

    private const val MAX_ENTRIES = 512
    private const val MAX_UNPACKED_BYTES = 512L * 1024 * 1024
}
