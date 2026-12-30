package dev.vexa.vpn.ui.cores

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * UI-side contract for the downloadable-cores store.
 *
 * The Android implementation (CoreStoreUiAdapter over the real
 * CoreStore) is provided once, high in the composition, by
 * MainScaffold:
 *
 *     CompositionLocalProvider(LocalCoreStoreUi provides platform.coreStoreUi) { ... }
 *
 * On platforms without a store [LocalCoreStoreUi] stays null and the
 * Cores page shows an honest "not available yet" message instead of
 * placeholder data.
 */
enum class CoreUiState {
    NotInstalled,
    Installed,
    UpdateAvailable,
    Downloading,
    Error,

    /** Known core with no buildable upstream source; not downloadable. */
    Unavailable,
}

@Immutable
data class CoreUiItem(
    /** Stable core id (store-defined), used for every action below. */
    val id: String,
    /** Display name, e.g. "sing-box". */
    val name: String,
    /** Installed version, or null when not installed. */
    val installedVersion: String?,
    /** Latest downloadable version, or null when unknown. */
    val availableVersion: String?,
    /** Download size in bytes, or null when unknown. */
    val sizeBytes: Long?,
    val state: CoreUiState,
    /** 0f..1f while [CoreUiState.Downloading]; null = indeterminate. */
    val downloadProgress: Float? = null,
    /** Human-readable failure detail for [CoreUiState.Error]. */
    val errorMessage: String? = null,
)

/**
 * Result of the setup-page DoH test: can any provider resolve
 * github.com over DNS-over-HTTPS from this connection?
 */
@Immutable
data class DohTestState(
    val status: Status = Status.Idle,
    /** Provider that answered, when [Status.Ok]. */
    val provider: String? = null,
    /** Human-readable failure detail, when [Status.Failed]. */
    val error: String? = null,
) {
    enum class Status { Idle, Testing, Ok, Failed }
}

interface CoreStoreUi {
    /** All downloadable cores, in display order. */
    val cores: StateFlow<List<CoreUiItem>>

    /**
     * The core required by the active profile when it is not installed,
     * else null. Drives the home-screen warning banner. Blocking the
     * connection itself (fail-closed, no leak) is the store/gate's job;
     * the UI only reports this state.
     */
    val missingActiveCore: StateFlow<CoreUiItem?>

    /** Relay-style DoH-pinned core download on/off. */
    val dohEnabled: StateFlow<Boolean>

    /** Name of the DoH provider that last connected, if any. */
    val lastDohProvider: StateFlow<String?>

    fun setDohEnabled(enabled: Boolean) {}

    /** Setup-page DoH test state; Idle until [testDoh] runs. */
    val dohTestState: StateFlow<DohTestState>
        get() = idleDohTestState

    /** Test the DoH providers (resolve github.com); publishes [dohTestState]. */
    fun testDoh() {}

    /** Start downloading a not-installed core. */
    fun download(coreId: String)

    /** Update an installed core to [CoreUiItem.availableVersion]. */
    fun update(coreId: String)

    /** Remove an installed core. */
    fun remove(coreId: String)

    /** Re-check the catalog / installed state. Called when the page opens. */
    fun refresh() {}

    /**
     * Tells the store which cores the active profile needs (in gate
     * order, see RequiredCores). Drives [missingActiveCore]. Called by
     * MainScaffold whenever the active profile or settings change.
     */
    fun setRequiredCores(coreIds: List<String>) {}
}

val LocalCoreStoreUi = staticCompositionLocalOf<CoreStoreUi?> { null }

/** Shared Idle flow for stores without a DoH test. */
private val idleDohTestState = MutableStateFlow(DohTestState())
