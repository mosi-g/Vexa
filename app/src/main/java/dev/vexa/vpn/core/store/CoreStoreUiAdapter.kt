package dev.vexa.vpn.core.store

import android.content.Context
import dev.vexa.vpn.domain.cores.CoreId
import dev.vexa.vpn.ui.cores.CoreStoreUi
import dev.vexa.vpn.ui.cores.CoreUiItem
import dev.vexa.vpn.ui.cores.CoreUiState
import dev.vexa.vpn.ui.cores.DohTestState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Bridges the real [CoreStore] to the shared UI contract
 * ([CoreStoreUi]): catalog/installed state, download progress, errors,
 * and the missing-core banner for the active profile. Provided to the
 * composition by MainScaffold via LocalCoreStoreUi.
 */
class CoreStoreUiAdapter(context: Context) : CoreStoreUi {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _cores = MutableStateFlow<List<CoreUiItem>>(emptyList())
    override val cores: StateFlow<List<CoreUiItem>> = _cores.asStateFlow()

    private val _missingActiveCore = MutableStateFlow<CoreUiItem?>(null)
    override val missingActiveCore: StateFlow<CoreUiItem?> = _missingActiveCore.asStateFlow()

    override val dohEnabled: StateFlow<Boolean> get() = CoreStore.dohEnabled
    override val lastDohProvider: StateFlow<String?> get() = CoreStore.lastDohProvider

    override fun setDohEnabled(enabled: Boolean) = CoreStore.setDohEnabled(enabled)

    private val _dohTestState = MutableStateFlow(DohTestState())
    override val dohTestState: StateFlow<DohTestState> = _dohTestState.asStateFlow()

    override fun testDoh() {
        if (_dohTestState.value.status == DohTestState.Status.Testing) return
        _dohTestState.value = DohTestState(DohTestState.Status.Testing)
        scope.launch(Dispatchers.IO) {
            _dohTestState.value = try {
                DohTestState(
                    status = DohTestState.Status.Ok,
                    provider = CoreStore.testDoh(),
                )
            } catch (e: Exception) {
                DohTestState(
                    status = DohTestState.Status.Failed,
                    error = e.message ?: "DoH test failed",
                )
            }
        }
    }

    @Volatile private var requiredCoreIds: List<String> = emptyList()
    private val downloading = HashMap<String, Float?>()
    private val errors = HashMap<String, String>()

    init {
        CoreStore.ensure(appContext)
        scope.launch {
            CoreStore.statesFlow.collect { publish() }
        }
        publish()
    }

    override fun setRequiredCores(coreIds: List<String>) {
        requiredCoreIds = coreIds
        publish()
    }

    override fun refresh() {
        CoreStore.ensure(appContext)
        publish()
        scope.launch(Dispatchers.IO) {
            CoreStore.refreshCatalog()
                .onFailure { e ->
                    // Offline / release not published yet: keep the
                    // cached catalog and say so on the affected rows
                    // only when there is nothing cached to show.
                    if (CoreStore.catalog().isEmpty()) {
                        synchronized(errors) {
                            errors[CATALOG_ERROR_KEY] =
                                "could not fetch the cores catalog: ${e.message}"
                        }
                    }
                }
                .onSuccess {
                    synchronized(errors) { errors.remove(CATALOG_ERROR_KEY) }
                }
            publish()
        }
    }

    override fun download(coreId: String) = install(coreId)

    override fun update(coreId: String) = install(coreId)

    private fun install(coreId: String) {
        val id = CoreStoreLogic.normalizeId(coreId)
        if (CoreId.fromWireName(id)?.published == false) return
        synchronized(downloading) {
            if (id in downloading) return
            downloading[id] = null
        }
        synchronized(errors) { errors.remove(id) }
        publish()
        scope.launch(Dispatchers.IO) {
            // A first download may happen before any catalog refresh.
            if (CoreStore.catalog().none { it.id == id }) {
                CoreStore.refreshCatalog()
            }
            CoreStore.install(id) { downloaded, total ->
                synchronized(downloading) {
                    downloading[id] =
                        if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f)
                        else null
                }
                publish()
            }.onFailure { e ->
                synchronized(errors) { errors[id] = e.message ?: "download failed" }
            }
            synchronized(downloading) { downloading.remove(id) }
            publish()
        }
    }

    override fun remove(coreId: String) {
        val id = CoreStoreLogic.normalizeId(coreId)
        scope.launch(Dispatchers.IO) {
            runCatching { CoreStore.uninstall(id) }
                .onFailure { e ->
                    synchronized(errors) { errors[id] = e.message ?: "remove failed" }
                }
            publish()
        }
    }

    private fun publish() {
        val states = CoreStore.states()
        val items = states.map { state -> state.toUiItem() }
        _cores.value = items
        // First required core (gate order) that cannot run: not
        // installed, or quarantined after a crash. An update being
        // available does not block the connection, so it is not
        // "missing".
        _missingActiveCore.value = requiredCoreIds.firstNotNullOfOrNull { id ->
            val state = states.firstOrNull { it.id == CoreStoreLogic.normalizeId(id) }
            if (state == null || state.status == CoreStore.Status.NotInstalled ||
                state.status == CoreStore.Status.Quarantined
            ) {
                items.firstOrNull { it.id == CoreStoreLogic.normalizeId(id) }
                    ?: CoreUiItem(
                        id = CoreStoreLogic.normalizeId(id),
                        name = CoreId.fromWireName(id)?.displayName ?: id,
                        installedVersion = null,
                        availableVersion = null,
                        sizeBytes = null,
                        state = CoreUiState.NotInstalled,
                    )
            } else {
                null
            }
        }
    }

    private fun CoreStore.CoreState.toUiItem(): CoreUiItem {
        val known = CoreId.fromWireName(id)
        val progress = synchronized(downloading) { downloading[id] }
        val isDownloading = synchronized(downloading) { id in downloading }
        val error = synchronized(errors) { errors[id] ?: errors[CATALOG_ERROR_KEY] }
        val uiState = when {
            known?.published == false -> CoreUiState.Unavailable
            isDownloading -> CoreUiState.Downloading
            status == CoreStore.Status.Quarantined -> CoreUiState.Error
            error != null && catalog == null && installed == null -> CoreUiState.Error
            error != null && status == CoreStore.Status.NotInstalled -> CoreUiState.Error
            else -> when (status) {
                CoreStore.Status.NotInstalled -> CoreUiState.NotInstalled
                CoreStore.Status.Installed -> CoreUiState.Installed
                CoreStore.Status.UpdateAvailable -> CoreUiState.UpdateAvailable
                CoreStore.Status.Quarantined -> CoreUiState.Error
            }
        }
        return CoreUiItem(
            id = id,
            name = displayName,
            installedVersion = installedVersion,
            availableVersion = availableVersion,
            sizeBytes = catalog?.sizeBytes?.takeIf { it > 0 },
            state = uiState,
            downloadProgress = progress,
            errorMessage = when {
                known?.published == false -> NO_SOURCE_MESSAGE
                status == CoreStore.Status.Quarantined ->
                    "quarantined after a crash; update or reinstall this core"
                else -> error
            },
        )
    }

    private companion object {
        const val CATALOG_ERROR_KEY = "__catalog__"
        const val NO_SOURCE_MESSAGE =
            "No buildable upstream source yet, so this core is not published. " +
                "It stays off instead of using a third-party prebuilt."
    }
}
