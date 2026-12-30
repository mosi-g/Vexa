package dev.vexa.vpn.ui.cores

import kotlin.test.Test
import kotlin.test.assertEquals

class CoreAddStatusTest {

    private fun item(id: String, state: CoreUiState, installed: String? = null) =
        CoreUiItem(id, id, installed, null, null, state)

    @Test
    fun missingCoreWinsOverInstalled() {
        val cores = listOf(
            item("xray", CoreUiState.Installed, "1.0"),
            item("tor", CoreUiState.NotInstalled),
        )
        assertEquals(
            CoreAddStatus.Missing,
            CoreAddStatusLogic.of(cores, listOf("tor", "xray")),
        )
    }

    @Test
    fun unknownCoreIdIsMissing() {
        val cores = listOf(item("xray", CoreUiState.Installed, "1.0"))
        assertEquals(
            CoreAddStatus.Missing,
            CoreAddStatusLogic.of(cores, listOf("geph")),
        )
    }

    @Test
    fun updateAvailableWhenAllInstalledButOneStale() {
        val cores = listOf(
            item("xray", CoreUiState.UpdateAvailable, "1.0"),
            item("hev", CoreUiState.Installed, "2.0"),
        )
        assertEquals(
            CoreAddStatus.UpdateAvailable,
            CoreAddStatusLogic.of(cores, listOf("xray", "hev")),
        )
    }

    @Test
    fun installedWhenEveryCoreInstalled() {
        val cores = listOf(item("xray", CoreUiState.Installed, "1.0"))
        assertEquals(
            CoreAddStatus.Installed,
            CoreAddStatusLogic.of(cores, listOf("xray")),
        )
    }

    @Test
    fun errorWithoutInstallIsMissingButWithInstallIsNot() {
        assertEquals(
            CoreAddStatus.Missing,
            CoreAddStatusLogic.of(
                listOf(item("xray", CoreUiState.Error)),
                listOf("xray"),
            ),
        )
        assertEquals(
            CoreAddStatus.Installed,
            CoreAddStatusLogic.of(
                listOf(item("xray", CoreUiState.Error, "1.0")),
                listOf("xray"),
            ),
        )
    }

    @Test
    fun emptyCatalogIsUnknown() {
        assertEquals(
            CoreAddStatus.Unknown,
            CoreAddStatusLogic.of(emptyList(), listOf("xray")),
        )
    }

    @Test
    fun eachKeepsPerCoreStatusSeparate() {
        val cores = listOf(
            item("dnstt", CoreUiState.NotInstalled),
            item("xray", CoreUiState.Installed, "26.12.22"),
            item("aether", CoreUiState.UpdateAvailable, "2.5.0"),
        )
        assertEquals(
            listOf(
                "dnstt" to CoreAddStatus.Missing,
                "xray" to CoreAddStatus.Installed,
            ),
            CoreAddStatusLogic.each(cores, listOf("dnstt", "xray")),
        )
        assertEquals(
            listOf("aether" to CoreAddStatus.UpdateAvailable),
            CoreAddStatusLogic.each(cores, listOf("aether")),
        )
        assertEquals(
            emptyList(),
            CoreAddStatusLogic.each(emptyList(), listOf("xray")),
        )
    }

    @Test
    fun chipToneMapsStatusToColour() {
        assertEquals(CoreChipTone.Blue, CoreAddStatusLogic.chipTone(CoreAddStatus.Installed))
        assertEquals(CoreChipTone.Red, CoreAddStatusLogic.chipTone(CoreAddStatus.Missing))
        assertEquals(CoreChipTone.Amber, CoreAddStatusLogic.chipTone(CoreAddStatus.UpdateAvailable))
        assertEquals(null, CoreAddStatusLogic.chipTone(CoreAddStatus.Unknown))
    }

    @Test
    fun chipsKeepNameStatusAndTonePerCore() {
        val cores = listOf(
            CoreUiItem("xray", "Xray", "26.12.22", null, null, CoreUiState.Installed),
            CoreUiItem("dnstt", "dnstt", null, null, null, CoreUiState.NotInstalled),
            CoreUiItem("aether", "Aether", "2.5.0", "2.6.0", null, CoreUiState.UpdateAvailable),
        )
        assertEquals(
            listOf(
                CoreAddChip("dnstt", "dnstt", CoreAddStatus.Missing, CoreChipTone.Red),
                CoreAddChip("xray", "Xray", CoreAddStatus.Installed, CoreChipTone.Blue),
                CoreAddChip("aether", "Aether", CoreAddStatus.UpdateAvailable, CoreChipTone.Amber),
            ),
            CoreAddStatusLogic.chips(cores, listOf("dnstt", "xray", "aether")),
        )
    }

    @Test
    fun chipsFallBackToIdAndStayEmptyWhenCatalogUnknown() {
        val cores = listOf(item("xray", CoreUiState.Installed, "1.0"))
        assertEquals(
            listOf(CoreAddChip("geph", "geph", CoreAddStatus.Missing, CoreChipTone.Red)),
            CoreAddStatusLogic.chips(cores, listOf("geph")),
        )
        assertEquals(emptyList(), CoreAddStatusLogic.chips(emptyList(), listOf("xray")))
        assertEquals(emptyList(), CoreAddStatusLogic.chips(cores, emptyList()))
    }
}
