package dev.vexa.vpn.ui.cores

/**
 * Status shown next to an Add-server option that needs downloadable
 * cores. Each required core keeps its own status chip (core name on a
 * coloured capsule), so a missing core never makes an installed one
 * look missing; the aggregate [CoreAddStatusLogic.of] (worst state
 * wins) is only for deciding whether tapping the option goes to the
 * Cores page.
 */
enum class CoreAddStatus { Missing, UpdateAvailable, Installed, Unknown }

/**
 * Chip colour for a core status: installed is blue, missing is red,
 * update-needed is amber (yellow/orange). The UI maps each tone to a
 * concrete colour for the current theme; the mapping itself is pure
 * so it can be unit-tested without Compose.
 */
enum class CoreChipTone { Blue, Red, Amber }

/** One core chip on an Add-server row: display name plus its status. */
data class CoreAddChip(
    val id: String,
    val name: String,
    val status: CoreAddStatus,
    val tone: CoreChipTone,
)

object CoreAddStatusLogic {

    /** Per-core status in [requiredIds] order; empty when unknown. */
    fun each(cores: List<CoreUiItem>, requiredIds: List<String>): List<Pair<String, CoreAddStatus>> {
        if (requiredIds.isEmpty() || cores.isEmpty()) return emptyList()
        return requiredIds.map { id ->
            val item = cores.firstOrNull { it.id == id }
            val status = when {
                item == null -> CoreAddStatus.Missing
                item.state == CoreUiState.NotInstalled ||
                    item.state == CoreUiState.Unavailable -> CoreAddStatus.Missing
                item.state == CoreUiState.Error && item.installedVersion == null ->
                    CoreAddStatus.Missing
                item.state == CoreUiState.UpdateAvailable -> CoreAddStatus.UpdateAvailable
                else -> CoreAddStatus.Installed
            }
            id to status
        }
    }

    fun of(cores: List<CoreUiItem>, requiredIds: List<String>): CoreAddStatus {
        val statuses = each(cores, requiredIds).map { it.second }
        return when {
            statuses.isEmpty() -> CoreAddStatus.Unknown
            CoreAddStatus.Missing in statuses -> CoreAddStatus.Missing
            CoreAddStatus.UpdateAvailable in statuses -> CoreAddStatus.UpdateAvailable
            else -> CoreAddStatus.Installed
        }
    }

    /** Chip tone for [status], or null when there is nothing to show. */
    fun chipTone(status: CoreAddStatus): CoreChipTone? = when (status) {
        CoreAddStatus.Installed -> CoreChipTone.Blue
        CoreAddStatus.Missing -> CoreChipTone.Red
        CoreAddStatus.UpdateAvailable -> CoreChipTone.Amber
        CoreAddStatus.Unknown -> null
    }

    /**
     * Chips for an Add-server row, in [requiredIds] order. Empty when
     * the catalog is unknown (no store on this platform), matching
     * [each]: no chip is better than a guessed colour. A core absent
     * from the catalog still gets a red chip labelled with its id.
     */
    fun chips(cores: List<CoreUiItem>, requiredIds: List<String>): List<CoreAddChip> =
        each(cores, requiredIds).mapNotNull { (id, status) ->
            val tone = chipTone(status) ?: return@mapNotNull null
            CoreAddChip(
                id = id,
                name = cores.firstOrNull { it.id == id }?.name ?: id,
                status = status,
                tone = tone,
            )
        }
}
