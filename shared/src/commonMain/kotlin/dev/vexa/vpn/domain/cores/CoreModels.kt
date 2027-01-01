package dev.vexa.vpn.domain.cores

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Canonical model of the modular core store — the ONE manifest schema
 * every side speaks (app store, UI, tools/build-cores.sh, cores.yml):
 *
 * ```json
 * {
 *   "schema": 1,
 *   "abi": "arm64-v8a",
 *   "generatedAt": "2026-12-29T00:00:00Z",
 *   "items": [
 *     {
 *       "id": "tor", "displayName": "Tor", "version": "0.4.9.18",
 *       "kind": "exec", "entry": "libtor.so",
 *       "asset": "tor-0.4.9.18-android-arm64-v8a.zip",
 *       "sha256": "<64 lowercase hex of the asset zip>",
 *       "sizeBytes": 12345678,
 *       "files": ["libobfs4proxy.so", "libsnowflake.so", "libconjure.so",
 *                 "libdnstt.so", "geoip", "geoip6"],
 *       "sourceUrl": "https://gitlab.torproject.org/tpo/core/tor",
 *       "sourceRef": "tor-0.4.9.18"
 *     }
 *   ]
 * }
 * ```
 *
 * A core is a zip asset in the pinned `cores` release;
 * [CoreCatalogItem.entry] is the file inside the unpacked zip that gets
 * exec'd (kind=exec, through the system linker) or System.load'ed (kind=jni).
 * [CoreCatalogItem.files] lists sibling files that must also be present
 * after unpacking (Tor transports, JNI dependency libraries, …).
 * sha256/sizeBytes describe the zip itself. This package is
 * platform-free: downloading, file IO and process/JNI loading live in
 * the app layer, which delegates manifest parsing here so there is
 * exactly one parser and one validation rule set.
 */

/** How a core payload is consumed once installed. Wire names are lowercase. */
@Serializable
enum class CoreKind {
    /** Standalone PIE executable, started via the system linker. */
    @SerialName("exec")
    EXEC,

    /** Shared library loaded in-process via System.load + JNI. */
    @SerialName("jni")
    JNI,

    /** Plain data files; never executed. */
    @SerialName("data")
    DATA,
    ;

    val wireName: String get() = name.lowercase()

    companion object {
        fun fromWireName(name: String): CoreKind? =
            entries.firstOrNull { it.wireName == name.trim().lowercase() }
    }
}

/**
 * Every core id the app knows about, published or not. The manifest is
 * authoritative for versions; this list only names what controllers may
 * ask for and what the Cores screen shows. [published] is false for a
 * core with no buildable upstream source yet: it is shown as
 * unavailable and never substituted with a third-party prebuilt.
 */
enum class CoreId(
    val wireName: String,
    val displayName: String,
    val defaultKind: CoreKind,
    /** Entry file inside the zip, as build-cores.sh packages it. */
    val defaultEntry: String,
    val published: Boolean = true,
) {
    XRAY("xray", "Xray", CoreKind.EXEC, "libxray.so"),
    SINGBOX("singbox", "sing-box", CoreKind.EXEC, "libsing-box.so"),
    PSIPHON("psiphon", "Psiphon", CoreKind.EXEC, "libpsiphon.so"),
    TOR("tor", "Tor", CoreKind.EXEC, "libtor.so"),
    GEPH("geph", "Geph", CoreKind.EXEC, "libgeph.so"),
    LANTERN("lantern", "Lantern", CoreKind.EXEC, "liblantern.so"),
    AETHER("aether", "Aether", CoreKind.EXEC, "libaether.so"),
    DNSTT("dnstt", "dnstt", CoreKind.EXEC, "libdnstt.so"),
    COTTENDNS("cottendns", "CottenDNS", CoreKind.EXEC, "libcottedns.so"),
    MASTERDNS("masterdns", "MasterDNS", CoreKind.EXEC, "libmasterdns.so"),
    RAKHSH("rakhsh", "Rakhsh", CoreKind.JNI, "librakhsh_jni.so"),
    OPENCONNECT("openconnect", "OpenConnect", CoreKind.JNI, "libopenconnect.so"),
    HEV("hev", "hev-socks5-tunnel", CoreKind.JNI, "libhev-socks5-tunnel.so"),
    ZEPTUN("zeptun", "zeptun", CoreKind.JNI, "libzeptun-jni.so"),

    // The DNS scanner is built into the app (pure Kotlin), not a core.
    ;

    companion object {
        /** Canonical wire name; "sing-box" is accepted as an alias. */
        fun normalize(wireName: String): String =
            if (wireName.trim().lowercase() == "sing-box") "singbox"
            else wireName.trim().lowercase()

        fun fromWireName(name: String): CoreId? =
            entries.firstOrNull { it.wireName == normalize(name) }
    }
}

/** One downloadable core as published in cores-manifest.json. */
@Serializable
data class CoreCatalogItem(
    val id: String,
    val version: String,
    val kind: CoreKind,
    /** Entry file inside the unpacked zip, e.g. "libtor.so". */
    val entry: String,
    /** Bare asset file name in the pinned release, e.g. "tor-….zip". */
    val asset: String,
    /** Lowercase hex SHA-256 of the asset zip, 64 chars. */
    val sha256: String,
    /** Download size of the asset zip in bytes; 0 when unknown. */
    val sizeBytes: Long = 0,
    /** Sibling files that must exist after unpacking. */
    val files: List<String> = emptyList(),
    val displayName: String = id,
    /** Upstream source the core was built from (informational). */
    val sourceUrl: String = "",
    /** Exact upstream tag/commit the core was built from. */
    val sourceRef: String = "",
)

/** Published list of downloadable cores for one ABI. */
@Serializable
data class CoreManifest(
    val schema: Int = CURRENT_SCHEMA,
    /** ABI the payloads are built for (arm64-v8a or armeabi-v7a). */
    val abi: String = ABI_ARM64,
    val generatedAt: String = "",
    /** Anti-replay expiry (generatedAt + 45 days); "" on old manifests. */
    val expiresAt: String = "",
    /** Monotonic anti-rollback sequence; 0 on legacy manifests. */
    val sequence: Long = 0,
    /** Lowest app versionCode allowed to use this manifest; 0 = any. */
    val minSecureVersion: Int = 0,
    /** Declared signing keyId when single-key signed; "" when dual/legacy. */
    val keyId: String = "",
    val items: List<CoreCatalogItem> = emptyList(),
) {
    fun item(id: String): CoreCatalogItem? =
        items.firstOrNull { it.id == CoreId.normalize(id) }

    companion object {
        const val CURRENT_SCHEMA: Int = 1
        const val ABI_ARM64: String = "arm64-v8a"
        const val ABI_ARMV7: String = "armeabi-v7a"

        /** ABIs with a published core set, best first. */
        val SUPPORTED_ABIS: List<String> = listOf(ABI_ARM64, ABI_ARMV7)

        /**
         * Manifest asset name for [abi] in the pinned cores release.
         * arm64 keeps the historical name so already-installed apps
         * keep working; other ABIs get a suffixed manifest (+ .sig).
         */
        fun manifestAsset(abi: String): String =
            if (abi == ABI_ARM64) "cores-manifest.json"
            else "cores-manifest-$abi.json"

        /** First supported ABI in the device's preference order, or null. */
        fun deviceAbi(supportedAbis: List<String>): String? =
            supportedAbis.firstOrNull { it in SUPPORTED_ABIS }

        /**
         * Whether [coreId] can exist on [abi]. Aether is arm64-only
         * (upstream Android builds target API 29+ / aarch64), so the
         * armeabi-v7a manifest simply has no aether item and every
         * Aether/Over-Aether path fails closed there.
         */
        fun coreAvailableOn(coreId: String, abi: String): Boolean =
            !(abi == ABI_ARMV7 && CoreId.normalize(coreId) == CoreId.AETHER.wireName)
    }
}

/** A core payload verified and recorded as installed on this device. */
@Serializable
data class CoreInstalled(
    val id: String,
    val version: String,
    val sha256: String = "",
    val entry: String = "",
    val kind: CoreKind = CoreKind.EXEC,
    val files: List<String> = emptyList(),
    /** Epoch millis when this slot was promoted; 0 if unknown. */
    val installedAtEpochMs: Long = 0L,
) {
    companion object {
        fun fromItem(item: CoreCatalogItem, installedAtEpochMs: Long = 0L): CoreInstalled =
            CoreInstalled(
                id = item.id,
                version = item.version,
                sha256 = item.sha256,
                entry = item.entry,
                kind = item.kind,
                files = item.files,
                installedAtEpochMs = installedAtEpochMs,
            )
    }
}

/**
 * Install slots for one core: [current] is the only usable payload,
 * [previous] is kept solely so an explicit rollback can restore it.
 */
@Serializable
data class CoreSlotState(
    val current: CoreInstalled? = null,
    val previous: CoreInstalled? = null,
) {
    val isInstalled: Boolean get() = current != null
    val canRollback: Boolean get() = previous != null
}

/** All slot states keyed by core id; missing key means never installed. */
@Serializable
data class CoreInstallState(
    val slots: Map<String, CoreSlotState> = emptyMap(),
) {
    fun slot(id: String): CoreSlotState = slots[CoreId.normalize(id)] ?: CoreSlotState()

    fun withSlot(id: String, slot: CoreSlotState): CoreInstallState =
        copy(slots = slots + (CoreId.normalize(id) to slot))
}
