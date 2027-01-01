package dev.vexa.vpn.domain.cores

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreStoreLogicTest {

    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun item(
        id: String = "xray",
        version: String = "1.2.3",
        sha256: String = hashA,
        sizeBytes: Long = 1024L,
        entry: String = "libxray.so",
        kind: CoreKind = CoreKind.EXEC,
        files: List<String> = emptyList(),
    ) = CoreCatalogItem(
        id = id,
        version = version,
        kind = kind,
        entry = entry,
        asset = "$id-$version-android-arm64-v8a.zip",
        sha256 = sha256,
        sizeBytes = sizeBytes,
        files = files,
    )

    private fun manifestJson(itemsJson: String, abi: String = "arm64-v8a", schema: Int = 1) =
        """{"schema":$schema,"abi":"$abi","generatedAt":"2026-12-29T00:00:00Z","items":[$itemsJson]}"""

    private fun itemJson(
        id: String = "xray",
        version: String = "1.2.3",
        sha256: String = hashA,
        sizeBytes: Long = 1024L,
        entry: String = "libxray.so",
        asset: String = "xray-1.2.3-android-arm64-v8a.zip",
        kind: String = "exec",
        files: String = "[]",
    ) = """{"id":"$id","displayName":"Xray","version":"$version","kind":"$kind",""" +
        """"entry":"$entry","asset":"$asset","sha256":"$sha256","sizeBytes":$sizeBytes,""" +
        """"files":$files,"sourceUrl":"https://example.invalid/xray","sourceRef":"v$version"}"""

    // ---- Manifest parsing ------------------------------------------------

    @Test
    fun parseValidManifest() {
        val manifest = CoreManifestParser.parse(
            manifestJson(
                itemJson() + "," + itemJson(
                    id = "tor", entry = "libtor.so",
                    asset = "tor-1.2.3-android-arm64-v8a.zip",
                    files = """["libobfs4proxy.so","geoip"]""",
                ),
            ),
        )
        assertEquals(2, manifest.items.size)
        assertEquals("xray", manifest.items[0].id)
        assertEquals(CoreKind.EXEC, manifest.items[0].kind)
        assertEquals(listOf("libobfs4proxy.so", "geoip"), manifest.item("tor")?.files)
        assertNull(manifest.item("geph"))
    }

    @Test
    fun parseSingBoxAliasNormalizes() {
        val manifest = CoreManifestParser.parse(
            manifestJson(itemJson(id = "sing-box", entry = "libsing-box.so")),
        )
        assertEquals("singbox", manifest.items.single().id)
        assertEquals("singbox", manifest.item("sing-box")?.id)
    }

    @Test
    fun parseRejectsMalformedWrongSchemaAndWrongAbi() {
        assertTrue(CoreManifestParser.parse("{not json").items.isEmpty())
        assertTrue(CoreManifestParser.parse(manifestJson(itemJson(), schema = 2)).items.isEmpty())
        assertTrue(
            CoreManifestParser.parse(manifestJson(itemJson(), abi = "armeabi-v7a")).items.isEmpty(),
        )
        assertTrue(CoreManifestParser.parse("""{"cores":[]}""").items.isEmpty())
    }

    @Test
    fun armv7ManifestParsesOnlyForArmv7() {
        val json = manifestJson(
            itemJson(asset = "xray-1.2.3-android-armeabi-v7a.zip"),
            abi = "armeabi-v7a",
        )
        assertEquals(
            1,
            CoreManifestParser.parse(json, CoreManifest.ABI_ARMV7).items.size,
        )
        assertTrue(
            CoreManifestParser.parse(json, CoreManifest.ABI_ARM64).items.isEmpty(),
        )
    }

    @Test
    fun deviceAbiAndManifestAssetPerAbi() {
        // 64-bit phone: arm64 first, historical manifest name.
        assertEquals(
            "arm64-v8a",
            CoreManifest.deviceAbi(listOf("arm64-v8a", "armeabi-v7a", "armeabi")),
        )
        assertEquals("cores-manifest.json", CoreManifest.manifestAsset("arm64-v8a"))
        // 32-bit phone (Huawei Y7 Prime 2019): armeabi-v7a only.
        assertEquals(
            "armeabi-v7a",
            CoreManifest.deviceAbi(listOf("armeabi-v7a", "armeabi")),
        )
        assertEquals(
            "cores-manifest-armeabi-v7a.json",
            CoreManifest.manifestAsset("armeabi-v7a"),
        )
        assertNull(CoreManifest.deviceAbi(listOf("x86_64")))
        // Aether never exists on armeabi-v7a; everything else does.
        assertTrue(!CoreManifest.coreAvailableOn("aether", "armeabi-v7a"))
        assertTrue(CoreManifest.coreAvailableOn("aether", "arm64-v8a"))
        assertTrue(CoreManifest.coreAvailableOn("xray", "armeabi-v7a"))
    }

    @Test
    fun parseDropsUnsafeItemsKeepsGoodOnes() {
        val manifest = CoreManifestParser.parse(
            manifestJson(
                listOf(
                    itemJson(),
                    itemJson(id = "evil", entry = "../x"),
                    itemJson(id = "evil2", asset = "https://example.com/x.zip"),
                    itemJson(id = "evil3", sha256 = "not-a-hash"),
                    itemJson(id = "evil4", kind = "process"),
                    itemJson(id = "xray", version = "9.9.9"),
                ).joinToString(","),
            ),
        )
        assertEquals(listOf("xray"), manifest.items.map { it.id })
        assertEquals("1.2.3", manifest.items.single().version)
    }

    @Test
    fun parseDropsUnsafeFilesButKeepsItem() {
        val manifest = CoreManifestParser.parse(
            manifestJson(itemJson(files = """["ok.so","../escape","/abs.so"]""")),
        )
        assertEquals(listOf("ok.so"), manifest.items.single().files)
    }

    @Test
    fun catalogCoversAllKnownCores() {
        assertEquals(14, CoreId.entries.size)
        assertEquals(14, CoreId.entries.count { it.published })
        assertNull(CoreId.fromWireName("dnsscan"))
        assertEquals(CoreId.SINGBOX, CoreId.fromWireName("sing-box"))
        assertNull(CoreId.fromWireName("unknown"))
        assertEquals(CoreKind.JNI, CoreId.RAKHSH.defaultKind)
    }

    // ---- Decisions -------------------------------------------------------

    @Test
    fun decideInstallUpdateUpToDate() {
        val e = item()
        assertIs<CoreDecision.Install>(CoreStoreLogic.decide("xray", CoreSlotState(), e))
        val installedOld = CoreInstalled.fromItem(item(version = "1.2.2", sha256 = hashB))
        val update = CoreStoreLogic.decide("xray", CoreSlotState(current = installedOld), e)
        assertIs<CoreDecision.Update>(update)
        assertEquals("1.2.3", update.item.version)

        val installedSame = CoreInstalled.fromItem(e)
        assertIs<CoreDecision.UpToDate>(
            CoreStoreLogic.decide("xray", CoreSlotState(current = installedSame), e),
        )
    }

    @Test
    fun decideReinstallOnSameVersionDifferentHash() {
        val installed = CoreInstalled.fromItem(item(sha256 = hashB))
        assertIs<CoreDecision.Reinstall>(
            CoreStoreLogic.decide("xray", CoreSlotState(current = installed), item()),
        )
    }

    @Test
    fun decideRemoveAbsentAndDowngradeBlocked() {
        val installed = CoreInstalled.fromItem(item(version = "2.0.0"))
        assertIs<CoreDecision.Remove>(
            CoreStoreLogic.decide("xray", CoreSlotState(current = installed), null),
        )
        assertIs<CoreDecision.Absent>(CoreStoreLogic.decide("xray", CoreSlotState(), null))
        assertIs<CoreDecision.DowngradeBlocked>(
            CoreStoreLogic.decide("xray", CoreSlotState(current = installed), item()),
        )
    }

    @Test
    fun decideAllCoversEveryCore() {
        val manifest = CoreManifest(items = listOf(item()))
        val decisions = CoreStoreLogic.decideAll(CoreInstallState(), manifest)
        assertEquals(CoreId.entries.size, decisions.size) // dnsscan is internal, not a downloadable core
        assertIs<CoreDecision.Install>(decisions.first { it.id == "xray" })
        assertIs<CoreDecision.Absent>(decisions.first { it.id == "tor" })
    }

    // ---- Hash verification ----------------------------------------------

    @Test
    fun verifyPayloadAcceptsMatchingHashAndSize() {
        assertTrue(CoreStoreLogic.verifyPayload(item(), hashA, 1024L).isSuccess)
        // Uppercase hex from a platform hasher is normalized.
        assertTrue(CoreStoreLogic.verifyPayload(item(), hashA.uppercase()).isSuccess)
        val bytes = ByteArray(1024)
        assertTrue(CoreStoreLogic.verifyPayloadBytes(item(), bytes) { hashA }.isSuccess)
    }

    @Test
    fun verifyPayloadRejectsHashAndSizeMismatch() {
        val hashFail = CoreStoreLogic.verifyPayload(item(), hashB, 1024L)
        assertIs<CoreStoreException.HashMismatch>(hashFail.exceptionOrNull())

        val sizeFail = CoreStoreLogic.verifyPayload(item(), hashA, 512L)
        assertIs<CoreStoreException.SizeMismatch>(sizeFail.exceptionOrNull())

        assertTrue(CoreStoreLogic.verifyPayload(item(), "not-a-hash").isFailure)
        assertTrue(CoreStoreLogic.verifyPayloadBytes(item(), ByteArray(10)) { hashA }.isFailure)
    }

    // ---- Promote / rollback ---------------------------------------------

    @Test
    fun promoteKeepsPreviousAndRollbackRestoresIt() {
        val v1 = CoreInstalled.fromItem(item(version = "1.0.0", sha256 = hashB))
        val v2 = CoreInstalled.fromItem(item(version = "1.2.3", sha256 = hashA))

        var slot = CoreStoreLogic.promote(CoreSlotState(), v1)
        assertEquals(v1, slot.current)
        assertNull(slot.previous)

        slot = CoreStoreLogic.promote(slot, v2)
        assertEquals(v2, slot.current)
        assertEquals(v1, slot.previous)
        assertTrue(slot.canRollback)

        val rolled = CoreStoreLogic.rollback("xray", slot).getOrThrow()
        assertEquals(v1, rolled.current)
        assertEquals(v2, rolled.previous)

        // Rollback is reversible.
        val forward = CoreStoreLogic.rollback("xray", rolled).getOrThrow()
        assertEquals(v2, forward.current)
    }

    @Test
    fun rollbackWithoutPreviousFails() {
        val result = CoreStoreLogic.rollback("xray", CoreSlotState())
        assertIs<CoreStoreException.NoRollbackAvailable>(result.exceptionOrNull())

        val onlyCurrent = CoreSlotState(current = CoreInstalled.fromItem(item()))
        assertTrue(CoreStoreLogic.rollback("xray", onlyCurrent).isFailure)
    }

    // ---- Fail-closed gate ------------------------------------------------

    @Test
    fun gateRejectsNotInstalled() {
        val manifest = CoreManifest(items = listOf(item()))
        val result = CoreStoreLogic.requireUsable("xray", CoreSlotState(), manifest)
        assertIs<CoreStoreException.NotInstalled>(result.exceptionOrNull())
    }

    @Test
    fun gateRejectsNotInManifestAndMismatches() {
        val installed = CoreInstalled.fromItem(item())
        val slot = CoreSlotState(current = installed)

        val notInManifest = CoreStoreLogic.requireUsable(
            "xray", slot, CoreManifest(items = emptyList()),
        )
        assertIs<CoreStoreException.NotInManifest>(notInManifest.exceptionOrNull())

        val hashDrift = CoreStoreLogic.requireUsable(
            "xray", slot, CoreManifest(items = listOf(item(sha256 = hashB))),
        )
        assertIs<CoreStoreException.HashMismatch>(hashDrift.exceptionOrNull())

        val kindDrift = CoreStoreLogic.requireUsable(
            "xray", slot, CoreManifest(items = listOf(item(kind = CoreKind.JNI))),
        )
        assertIs<CoreStoreException.KindMismatch>(kindDrift.exceptionOrNull())
    }

    @Test
    fun gateRejectsOnDiskHashMismatchAndAcceptsMatch() {
        val e = item()
        val slot = CoreSlotState(current = CoreInstalled.fromItem(e))
        val manifest = CoreManifest(items = listOf(e))

        val tampered = CoreStoreLogic.requireUsable("xray", slot, manifest, hashB)
        assertIs<CoreStoreException.HashMismatch>(tampered.exceptionOrNull())

        val ok = CoreStoreLogic.requireUsable("xray", slot, manifest, hashA)
        assertEquals(e.entry, ok.getOrThrow().entry)
    }

    @Test
    fun gateNeverFallsBackToPreviousSlot() {
        // Current is broken/absent but a previous exists: still closed.
        val previous = CoreInstalled.fromItem(item())
        val slot = CoreSlotState(current = null, previous = previous)
        val manifest = CoreManifest(items = listOf(item()))
        val result = CoreStoreLogic.requireUsable("xray", slot, manifest, hashA)
        assertIs<CoreStoreException.NotInstalled>(result.exceptionOrNull())
    }

    @Test
    fun exceptionsCarryClearMessages() {
        val e = assertFailsWith<CoreStoreException.NotInstalled> {
            CoreStoreLogic.requireUsable("tor", CoreSlotState(), CoreManifest()).getOrThrow()
        }
        assertTrue(e.message!!.contains("core not installed: tor"))
    }
}
