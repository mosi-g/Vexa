package dev.vexa.vpn.domain.cores

import dev.vexa.vpn.data.update.UpdateChecker

/** What the store should do with one core, given installed state + manifest. */
sealed interface CoreDecision {
    val id: String

    /** Not installed, present in manifest: download + install [item]. */
    data class Install(override val id: String, val item: CoreCatalogItem) : CoreDecision

    /** Installed version is older than the manifest: replace with [item]. */
    data class Update(
        override val id: String,
        val installed: CoreInstalled,
        val item: CoreCatalogItem,
    ) : CoreDecision

    /**
     * Same version but different hash/entry/kind than the manifest
     * (rebuilt or corrupted payload): treat as an update, never as
     * up-to-date.
     */
    data class Reinstall(
        override val id: String,
        val installed: CoreInstalled,
        val item: CoreCatalogItem,
    ) : CoreDecision

    /** Installed payload exactly matches the manifest item. */
    data class UpToDate(
        override val id: String,
        val installed: CoreInstalled,
        val item: CoreCatalogItem,
    ) : CoreDecision

    /**
     * Manifest version is older than installed. Never auto-downgrade;
     * downgrading is only possible through an explicit rollback.
     */
    data class DowngradeBlocked(
        override val id: String,
        val installed: CoreInstalled,
        val item: CoreCatalogItem,
    ) : CoreDecision

    /** Installed but no longer published in the manifest: remove it. */
    data class Remove(override val id: String, val installed: CoreInstalled) : CoreDecision

    /** Neither installed nor published: nothing to do. */
    data class Absent(override val id: String) : CoreDecision
}

/**
 * Pure store logic over the unified schema: decisions, hash checks,
 * slot promotion/rollback and the fail-closed gate. No IO, no platform
 * crypto — callers supply the computed SHA-256 (hex) of the asset zip
 * they downloaded. The app layer (CoreStore) owns downloading, unpacking
 * and the on-disk current/prev layout and mirrors these decisions.
 */
object CoreStoreLogic {

    // ---- Decisions -------------------------------------------------------

    fun decide(id: String, slot: CoreSlotState, item: CoreCatalogItem?): CoreDecision {
        val coreId = CoreId.normalize(id)
        val installed = slot.current
        return when {
            installed == null && item == null -> CoreDecision.Absent(coreId)
            installed == null && item != null -> CoreDecision.Install(coreId, item)
            installed != null && item == null -> CoreDecision.Remove(coreId, installed)
            else -> {
                installed!!
                item!!
                val cmp = UpdateChecker.compareVersions(item.version, installed.version)
                when {
                    cmp > 0 -> CoreDecision.Update(coreId, installed, item)
                    cmp < 0 -> CoreDecision.DowngradeBlocked(coreId, installed, item)
                    matchesItem(installed, item) ->
                        CoreDecision.UpToDate(coreId, installed, item)
                    else -> CoreDecision.Reinstall(coreId, installed, item)
                }
            }
        }
    }

    /** Decisions for every known core, in [CoreId] declaration order. */
    fun decideAll(state: CoreInstallState, manifest: CoreManifest): List<CoreDecision> =
        CoreId.entries.map { core ->
            decide(core.wireName, state.slot(core.wireName), manifest.item(core.wireName))
        }

    /** True when the installed record is exactly the manifest payload. */
    fun matchesItem(installed: CoreInstalled, item: CoreCatalogItem): Boolean =
        installed.id == item.id &&
            installed.version == item.version &&
            installed.sha256 == item.sha256 &&
            installed.entry == item.entry &&
            installed.kind == item.kind

    // ---- Hash / size verification ---------------------------------------

    /**
     * Verifies a downloaded asset zip against its manifest item.
     * [computedSha256Hex] is the caller-computed SHA-256 of the zip;
     * [actualSizeBytes] may be omitted if the caller hashed a stream of
     * unknown length. Fails closed on any mismatch or malformed hash.
     */
    fun verifyPayload(
        item: CoreCatalogItem,
        computedSha256Hex: String,
        actualSizeBytes: Long? = null,
    ): Result<Unit> {
        if (actualSizeBytes != null && item.sizeBytes > 0 &&
            actualSizeBytes != item.sizeBytes
        ) {
            return Result.failure(
                CoreStoreException.SizeMismatch(item.id, item.sizeBytes, actualSizeBytes),
            )
        }
        val actual = computedSha256Hex.trim().lowercase()
        if (!CoreManifestParser.isValidSha256(actual) ||
            !constantTimeEquals(actual, item.sha256)
        ) {
            return Result.failure(
                CoreStoreException.HashMismatch(item.id, item.sha256, actual),
            )
        }
        return Result.success(Unit)
    }

    /**
     * Byte-array convenience form: [sha256Hex] is the platform hasher
     * injected by the caller (common code has no crypto of its own).
     */
    fun verifyPayloadBytes(
        item: CoreCatalogItem,
        bytes: ByteArray,
        sha256Hex: (ByteArray) -> String,
    ): Result<Unit> = verifyPayload(item, sha256Hex(bytes), bytes.size.toLong())

    // ---- Slot promotion / rollback --------------------------------------

    /**
     * Records a freshly verified install: it becomes current, the old
     * current (if any, and if different) becomes the rollback target.
     * Call only after [verifyPayload] succeeded for the new payload.
     */
    fun promote(slot: CoreSlotState, newlyInstalled: CoreInstalled): CoreSlotState {
        val old = slot.current
        return CoreSlotState(
            current = newlyInstalled,
            previous = when {
                old == null -> slot.previous
                old == newlyInstalled -> slot.previous
                else -> old
            },
        )
    }

    /**
     * Explicit rollback: previous becomes current and the displaced
     * current becomes the new previous (so rollback is reversible).
     * Fails if there is no previous slot — never silently keeps a
     * broken current pretending it rolled back.
     */
    fun rollback(id: String, slot: CoreSlotState): Result<CoreSlotState> {
        val previous = slot.previous
            ?: return Result.failure(CoreStoreException.NoRollbackAvailable(CoreId.normalize(id)))
        return Result.success(
            CoreSlotState(current = previous, previous = slot.current),
        )
    }

    /** Removes both slots (uninstall). */
    fun cleared(): CoreSlotState = CoreSlotState()

    // ---- Fail-closed gate ------------------------------------------------

    /**
     * The only door to using a core. Returns the installed record the IO
     * layer may resolve to a file, or a clear [CoreStoreException]:
     *
     * - not installed            -> [CoreStoreException.NotInstalled]
     * - absent from [manifest]   -> [CoreStoreException.NotInManifest]
     * - installed != manifest    -> Hash/Kind mismatch
     * - [computedSha256Hex] given and != manifest hash -> HashMismatch
     *
     * There is deliberately no fallback: no direct path, no silent use
     * of the previous slot, no "best effort".
     */
    fun requireUsable(
        id: String,
        slot: CoreSlotState,
        manifest: CoreManifest,
        computedSha256Hex: String? = null,
    ): Result<CoreInstalled> {
        val coreId = CoreId.normalize(id)
        val installed = slot.current
            ?: return Result.failure(CoreStoreException.NotInstalled(coreId))
        val item = manifest.item(coreId)
            ?: return Result.failure(CoreStoreException.NotInManifest(coreId))
        if (installed.kind != item.kind) {
            return Result.failure(
                CoreStoreException.KindMismatch(coreId, item.kind, installed.kind),
            )
        }
        if (!constantTimeEquals(installed.sha256, item.sha256)) {
            return Result.failure(
                CoreStoreException.HashMismatch(coreId, item.sha256, installed.sha256),
            )
        }
        if (computedSha256Hex != null) {
            verifyPayload(item, computedSha256Hex).onFailure { return Result.failure(it) }
        }
        return Result.success(installed)
    }

    /** Length-checked constant-time comparison for hex digests. */
    internal fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}
