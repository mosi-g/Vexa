package dev.vexa.vpn.domain.cores

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Every way the core store refuses to proceed. The store is fail-closed:
 * any of these means "do not use the core", never "fall back to a path".
 */
sealed class CoreStoreException(message: String) : Exception(message) {

    /** Manifest JSON is malformed or fails validation; [reason] says why. */
    class InvalidManifest(val reason: String) :
        CoreStoreException("Invalid core manifest: $reason")

    /** Core has no installed current slot. */
    class NotInstalled(val id: String) :
        CoreStoreException("core not installed: $id (download it from the Cores section)")

    /** Core is absent from the manifest it was checked against. */
    class NotInManifest(val id: String) :
        CoreStoreException("Core '$id' is not in the manifest")

    /** Computed/recorded hash does not match the expected SHA-256. */
    class HashMismatch(val id: String, val expectedSha256: String, val actualSha256: String) :
        CoreStoreException(
            "Core '$id' hash mismatch: expected $expectedSha256, got $actualSha256",
        )

    /** Payload size does not match the manifest. */
    class SizeMismatch(val id: String, val expectedBytes: Long, val actualBytes: Long) :
        CoreStoreException(
            "Core '$id' size mismatch: expected $expectedBytes bytes, got $actualBytes",
        )

    /** Installed payload kind differs from the manifest kind. */
    class KindMismatch(val id: String, val expected: CoreKind, val actual: CoreKind) :
        CoreStoreException(
            "Core '$id' kind mismatch: expected $expected, got $actual",
        )

    /** Rollback requested but there is no previous slot to restore. */
    class NoRollbackAvailable(val id: String) :
        CoreStoreException("Core '$id' has no previous version to roll back to")
}

/**
 * The single parser for cores-manifest.json (schema in [CoreModels]).
 * The app store, the UI and the tests all go through here; build-cores.sh
 * emits exactly this shape.
 *
 * Validation is per-item drop, never repair: an entry that tries to point
 * an asset outside the pinned release or an entry outside the item
 * directory simply does not offer that core. A manifest with the wrong
 * schema or ABI offers nothing at all.
 */
object CoreManifestParser {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val ID = Regex("[a-z0-9][a-z0-9._-]{0,63}")
    private val ASSET = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private val SHA256 = Regex("[0-9a-f]{64}")

    fun isValidId(id: String): Boolean = ID.matches(id)

    fun isValidSha256(value: String): Boolean = SHA256.matches(value)

    /** Relative path inside an item: no absolute, no "..", no backslash. */
    fun isValidRelativePath(path: String): Boolean {
        if (path.isBlank() || path.length > 255) return false
        if (path.startsWith("/") || path.contains('\\') || path.contains('\u0000')) return false
        return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    /** Bare asset file name in the pinned release; never a URL or path. */
    fun isValidAsset(asset: String): Boolean =
        ASSET.matches(asset) && !asset.contains("..")

    /**
     * Parses [text]. Returns an empty manifest for malformed JSON, an
     * unsupported schema, or a wrong ABI — callers treat "no items" as
     * "nothing downloadable", never as a reason to fall back.
     */
    fun parse(
        text: String,
        expectedAbi: String = CoreManifest.ABI_ARM64,
    ): CoreManifest {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return CoreManifest(items = emptyList())
        val schema = (root["schema"] as? JsonPrimitive)?.intOrNull
            ?: CoreManifest.CURRENT_SCHEMA
        if (schema != CoreManifest.CURRENT_SCHEMA) return CoreManifest(items = emptyList())
        val abi = root.str("abi")?.trim().orEmpty()
        if (abi.isNotEmpty() && abi != expectedAbi) return CoreManifest(items = emptyList())
        val items = root["items"] as? JsonArray ?: return CoreManifest(items = emptyList())
        val seen = HashSet<String>()
        val parsed = items.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            parseItem(o)?.takeIf { seen.add(it.id) }
        }
        return CoreManifest(
            schema = schema,
            abi = abi.ifEmpty { expectedAbi },
            generatedAt = root.str("generatedAt")?.trim().orEmpty(),
            expiresAt = root.str("expiresAt")?.trim().orEmpty(),
            // Trust fields: malformed/negative reads as 0 here; the
            // signature gate (CoreManifestSignature) is the strict
            // check and refuses malformed values before parsing.
            sequence = (root["sequence"] as? JsonPrimitive)?.longOrNull
                ?.coerceAtLeast(0) ?: 0,
            minSecureVersion = (root["minSecureVersion"] as? JsonPrimitive)
                ?.intOrNull?.coerceAtLeast(0) ?: 0,
            keyId = root.str("keyId")?.trim().orEmpty(),
            items = parsed,
        )
    }

    /** One manifest entry, or null when it fails any validation rule. */
    fun parseItem(o: JsonObject): CoreCatalogItem? {
        val id = CoreId.normalize(o.str("id").orEmpty())
        val version = o.str("version")?.trim().orEmpty()
        val entry = o.str("entry")?.trim().orEmpty()
        val asset = o.str("asset")?.trim().orEmpty()
        val sha = o.str("sha256")?.trim()?.lowercase().orEmpty()
        val kind = CoreKind.fromWireName(o.str("kind").orEmpty()) ?: return null
        if (!isValidId(id)) return null
        if (version.isBlank() || version.length > 64) return null
        if (!isValidRelativePath(entry)) return null
        if (!isValidAsset(asset)) return null
        if (!isValidSha256(sha)) return null
        val files = (o["files"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { isValidRelativePath(it) }
            .orEmpty()
        return CoreCatalogItem(
            id = id,
            version = version,
            kind = kind,
            entry = entry,
            asset = asset,
            sha256 = sha,
            sizeBytes = (o["sizeBytes"] as? JsonPrimitive)?.longOrNull?.coerceAtLeast(0) ?: 0,
            files = files,
            displayName = o.str("displayName")?.trim()?.takeIf { it.isNotBlank() }
                ?: CoreId.fromWireName(id)?.displayName ?: id,
            sourceUrl = o.str("sourceUrl")?.trim().orEmpty(),
            sourceRef = o.str("sourceRef")?.trim().orEmpty(),
        )
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
