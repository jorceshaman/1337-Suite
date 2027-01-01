package com.danielsapps.suite1337.ui.system.permissions

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.system.appmanager.PackageChangeEventBus
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.system.permissions.ApkBinaryManifestDecoder
import com.danielsapps.suite1337.core.system.permissions.AppOpsModeChoice
import com.danielsapps.suite1337.core.system.permissions.AppPermissionRecord
import com.danielsapps.suite1337.core.system.permissions.AppProfileKind
import com.danielsapps.suite1337.core.system.permissions.OverviewCardKind
import com.danielsapps.suite1337.core.system.permissions.PermissionActionOutcome
import com.danielsapps.suite1337.core.system.permissions.PermissionAppFilter
import com.danielsapps.suite1337.core.system.permissions.PermissionAppSort
import com.danielsapps.suite1337.core.system.permissions.PermissionAppsQueryEngine
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditExporter
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditFormat
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditFormatter
import com.danielsapps.suite1337.core.system.permissions.PermissionAuditScope
import com.danielsapps.suite1337.core.system.permissions.PermissionCatalogBuilder
import com.danielsapps.suite1337.core.system.permissions.PermissionCatalogEntry
import com.danielsapps.suite1337.core.system.permissions.PermissionCatalogGroup
import com.danielsapps.suite1337.core.system.permissions.PermissionInstallSource
import com.danielsapps.suite1337.core.system.permissions.PermissionOverviewAggregator
import com.danielsapps.suite1337.core.system.permissions.PermissionOverviewStats
import com.danielsapps.suite1337.core.system.permissions.PermissionPilotScanner
import com.danielsapps.suite1337.core.system.permissions.PermissionPrivilegedController
import com.danielsapps.suite1337.core.system.permissions.PermissionWatcherRepository
import com.danielsapps.suite1337.core.system.permissions.SpecialAccessKind
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.PermissionWatcherEventEntity
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PermissionPilotTab(val routeArg: String) {
    OVERVIEW("overview"),
    APPS("apps"),
    PERMISSIONS("permissions"),
    WATCHER("watcher");

    companion object {
        fun fromRouteArg(raw: String?): PermissionPilotTab =
            entries.firstOrNull { it.routeArg.equals(raw?.trim(), ignoreCase = true) } ?: OVERVIEW
    }
}

enum class PermissionCatalogFilter {
    ALL,
    DANGEROUS,
    CUSTOM
}

data class PermissionPilotUiState(
    val activeTab: PermissionPilotTab = PermissionPilotTab.OVERVIEW,
    val isScanning: Boolean = false,
    val isMutating: Boolean = false,
    val allApps: List<AppPermissionRecord> = emptyList(),
    val visibleApps: List<AppPermissionRecord> = emptyList(),
    val overviewStats: PermissionOverviewStats? = null,
    val catalogGroups: List<PermissionCatalogGroup> = emptyList(),
    val watcherEvents: List<PermissionWatcherEventEntity> = emptyList(),
    val appsSearchQuery: String = "",
    val appsFilter: PermissionAppFilter = PermissionAppFilter.ALL,
    val appsSort: PermissionAppSort = PermissionAppSort.NAME,
    val cardDrillDown: OverviewCardKind? = null,
    val sourceDrillDown: PermissionInstallSource? = null,
    val profileDrillDown: AppProfileKind? = null,
    val catalogSearchQuery: String = "",
    val catalogFilter: PermissionCatalogFilter = PermissionCatalogFilter.ALL,
    val controlBackend: PrivilegedControlBackend = PrivilegedControlBackend.STOCK_UNPRIVILEGED,
    val settings: AppSettings = AppSettings(),
    val activeDetailApp: AppPermissionRecord? = null,
    val activeDetailAppOpsModes: Map<SpecialAccessKind, AppOpsModeChoice> = emptyMap(),
    val activeCatalogEntry: PermissionCatalogEntry? = null,
    val manifestXmlContent: String? = null,
    val manifestXmlLoading: Boolean = false,
    val manifestXmlError: String? = null,
    val pendingLaunchIntent: Intent? = null,
    val statusNotice: UiText? = null
)

class PermissionPilotViewModel(
    private val appContext: Context,
    private val scanner: PermissionPilotScanner,
    private val privilegedController: PermissionPrivilegedController,
    private val watcherRepository: PermissionWatcherRepository,
    private val auditExporter: PermissionAuditExporter,
    private val settingsPreferences: AppSettingsPreferences,
    initialTab: PermissionPilotTab = PermissionPilotTab.OVERVIEW,
    private val initialPackage: String? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(PermissionPilotUiState(activeTab = initialTab))
    val uiState: StateFlow<PermissionPilotUiState> = _uiState.asStateFlow()

    private val iconCache = HashMap<String, Bitmap?>()
    private var consumedInitialPackage = false

    init {
        viewModelScope.launch {
            settingsPreferences.settingsFlow.collectLatest { settings ->
                _uiState.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            watcherRepository.observeEvents(limit = 500).collectLatest { events ->
                _uiState.update { it.copy(watcherEvents = events) }
            }
        }
        viewModelScope.launch {
            PackageChangeEventBus.events.collectLatest {
                refreshAll(showDiffNotice = false)
            }
        }
        refreshAll(showDiffNotice = false)
    }

    fun selectTab(tab: PermissionPilotTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun clearNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun consumePendingIntent() {
        _uiState.update { it.copy(pendingLaunchIntent = null) }
    }

    fun refreshAll(showDiffNotice: Boolean = false) {
        viewModelScope.launch {
            val backend = privilegedController.detectBackend()
            _uiState.update { it.copy(isScanning = true, controlBackend = backend) }
            val apps = runCatching { scanner.scanAllProfiles() }.getOrDefault(emptyList())
            val diffEvents = runCatching { watcherRepository.syncFullScan(apps) }.getOrDefault(emptyList())
            val (model, release, api) = scanner.deviceSummary()
            val stats = PermissionOverviewAggregator.aggregate(apps, model, release, api)

            _uiState.update { state ->
                val activeDetail = state.activeDetailApp?.let { old ->
                    apps.firstOrNull { it.profileKey == old.profileKey }
                } ?: if (!consumedInitialPackage && !initialPackage.isNullOrBlank()) {
                    consumedInitialPackage = true
                    apps.firstOrNull { it.packageName.equals(initialPackage, ignoreCase = true) }
                } else null

                val nextTab = if (activeDetail != null && state.activeDetailApp == null && !initialPackage.isNullOrBlank()) {
                    PermissionPilotTab.APPS
                } else state.activeTab

                state.copy(
                    isScanning = false,
                    activeTab = nextTab,
                    allApps = apps,
                    visibleApps = filterApps(state, apps),
                    overviewStats = stats,
                    catalogGroups = buildCatalog(state, apps),
                    activeDetailApp = activeDetail,
                    statusNotice = if (showDiffNotice) {
                        UiText.StringResource(R.string.perm_pilot_watcher_diff_done, diffEvents.size)
                    } else state.statusNotice
                )
            }
            _uiState.value.activeDetailApp?.let { detail ->
                loadLiveAppOpsIfPrivileged(detail)
            }
        }
    }

    fun updateAppsSearch(query: String) {
        _uiState.update { state ->
            val updated = state.copy(appsSearchQuery = query)
            updated.copy(visibleApps = filterApps(updated, updated.allApps))
        }
    }

    fun setAppsFilter(filter: PermissionAppFilter) {
        _uiState.update { state ->
            val updated = state.copy(appsFilter = filter)
            updated.copy(visibleApps = filterApps(updated, updated.allApps))
        }
    }

    fun setAppsSort(sort: PermissionAppSort) {
        _uiState.update { state ->
            val updated = state.copy(appsSort = sort)
            updated.copy(visibleApps = filterApps(updated, updated.allApps))
        }
    }

    fun clearDrillDown() {
        _uiState.update { state ->
            val updated = state.copy(
                cardDrillDown = null,
                sourceDrillDown = null,
                profileDrillDown = null
            )
            updated.copy(visibleApps = filterApps(updated, updated.allApps))
        }
    }

    fun drillDownCard(card: OverviewCardKind) {
        _uiState.update { state ->
            val updated = state.copy(
                activeTab = PermissionPilotTab.APPS,
                appsFilter = PermissionAppFilter.ALL,
                cardDrillDown = card,
                sourceDrillDown = null,
                profileDrillDown = AppProfileKind.ACTIVE_PERSONAL
            )
            updated.copy(visibleApps = filterApps(updated, updated.allApps))
        }
    }

    fun drillDownSource(source: PermissionInstallSource) {
        _uiState.update { state ->
            val updated = state.copy(
                activeTab = PermissionPilotTab.APPS,
                appsFilter = PermissionAppFilter.ALL,
                cardDrillDown = null,
                sourceDrillDown = source,
                profileDrillDown = AppProfileKind.ACTIVE_PERSONAL
            )
            updated.copy(visibleApps = filterApps(updated, updated.allApps))
        }
    }

    fun drillDownProfile(profile: AppProfileKind) {
        _uiState.update { state ->
            val updated = state.copy(
                activeTab = PermissionPilotTab.APPS,
                appsFilter = PermissionAppFilter.ALL,
                cardDrillDown = null,
                sourceDrillDown = null,
                profileDrillDown = profile
            )
            updated.copy(visibleApps = filterApps(updated, updated.allApps))
        }
    }

    fun updateCatalogSearch(query: String) {
        _uiState.update { state ->
            val updated = state.copy(catalogSearchQuery = query)
            updated.copy(catalogGroups = buildCatalog(updated, updated.allApps))
        }
    }

    fun setCatalogFilter(filter: PermissionCatalogFilter) {
        _uiState.update { state ->
            val updated = state.copy(catalogFilter = filter)
            updated.copy(catalogGroups = buildCatalog(updated, updated.allApps))
        }
    }

    fun openAppDetail(app: AppPermissionRecord) {
        _uiState.update {
            it.copy(
                activeDetailApp = app,
                activeDetailAppOpsModes = emptyMap(),
                manifestXmlContent = null,
                manifestXmlLoading = false,
                manifestXmlError = null,
                controlBackend = privilegedController.detectBackend()
            )
        }
        loadLiveAppOpsIfPrivileged(app)
    }

    fun openAppDetailByProfileKey(profileKey: String) {
        val target = _uiState.value.allApps.firstOrNull { it.profileKey == profileKey } ?: return
        _uiState.update { it.copy(activeCatalogEntry = null) }
        openAppDetail(target)
    }

    fun dismissAppDetail() {
        _uiState.update {
            it.copy(
                activeDetailApp = null,
                activeDetailAppOpsModes = emptyMap(),
                manifestXmlContent = null,
                manifestXmlLoading = false,
                manifestXmlError = null
            )
        }
    }

    fun openCatalogEntry(entry: PermissionCatalogEntry) {
        _uiState.update { it.copy(activeCatalogEntry = entry) }
    }

    fun dismissCatalogEntry() {
        _uiState.update { it.copy(activeCatalogEntry = null) }
    }

    fun openAppSystemSettings(packageName: String) {
        _uiState.update { it.copy(pendingLaunchIntent = privilegedController.buildAppDetailsIntent(packageName)) }
    }

    fun openSpecialAccessSettings(packageName: String, kind: SpecialAccessKind) {
        _uiState.update { it.copy(pendingLaunchIntent = privilegedController.buildSpecialAccessIntent(packageName, kind)) }
    }

    fun toggleRuntimePermission(app: AppPermissionRecord, permissionName: String, grant: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isMutating = true) }
            val outcome = privilegedController.setRuntimePermission(
                packageName = app.packageName,
                permissionName = permissionName,
                grant = grant,
                userId = app.profileUserId
            )
            handleMutationOutcome(app, outcome)
        }
    }

    fun setSpecialAccessMode(app: AppPermissionRecord, kind: SpecialAccessKind, mode: AppOpsModeChoice) {
        viewModelScope.launch {
            _uiState.update { it.copy(isMutating = true) }
            val outcome = privilegedController.setSpecialAccessOp(
                packageName = app.packageName,
                kind = kind,
                mode = mode,
                userId = app.profileUserId
            )
            handleMutationOutcome(app, outcome)
        }
    }

    fun inspectManifestXml(app: AppPermissionRecord) {
        viewModelScope.launch {
            _uiState.update { it.copy(manifestXmlLoading = true, manifestXmlError = null) }
            val result = withContext(Dispatchers.IO) {
                ApkBinaryManifestDecoder.decodeFromApk(File(app.baseApkPath))
            }
            result.onSuccess { xml ->
                _uiState.update { it.copy(manifestXmlLoading = false, manifestXmlContent = xml, manifestXmlError = null) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        manifestXmlLoading = false,
                        manifestXmlError = err.message ?: err.javaClass.simpleName
                    )
                }
            }
        }
    }

    fun openManifestInEditor(app: AppPermissionRecord, onOpenEditor: (Uri, String) -> Unit) {
        val xml = _uiState.value.manifestXmlContent ?: return
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                ApkBinaryManifestDecoder.stageManifestXmlFile(appContext.cacheDir, app.packageName, xml)
            }
            val uri = runCatching {
                FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
            }.getOrNull() ?: Uri.fromFile(file)
            dismissAppDetail()
            onOpenEditor(uri, "${app.packageName}_AndroidManifest.xml")
        }
    }

    fun setWatcherSilentAlerts(enabled: Boolean) {
        viewModelScope.launch {
            settingsPreferences.setPermissionWatcherSilentAlertsEnabled(enabled)
        }
    }

    fun clearWatcherLog() {
        viewModelScope.launch {
            watcherRepository.clearEvents()
            _uiState.update { it.copy(statusNotice = UiText.StringResource(R.string.perm_pilot_watcher_cleared)) }
        }
    }

    fun exportAudit(scope: PermissionAuditScope, format: PermissionAuditFormat) {
        viewModelScope.launch {
            val content = formatAuditContent(scope, format)
            runCatching {
                auditExporter.exportToDestination(scope, format, content)
            }.onSuccess { (_, fileName) ->
                _uiState.update { it.copy(statusNotice = UiText.StringResource(R.string.perm_pilot_export_saved, fileName)) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusNotice = UiText.StringResource(R.string.perm_pilot_export_failed, err.message ?: "Error"))
                }
            }
        }
    }

    fun shareAudit(scope: PermissionAuditScope, format: PermissionAuditFormat, onShare: (List<Uri>) -> Unit) {
        viewModelScope.launch {
            val content = formatAuditContent(scope, format)
            runCatching {
                val file = auditExporter.stageForShare(scope, format, content)
                FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
            }.onSuccess { uri ->
                onShare(listOf(uri))
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusNotice = UiText.StringResource(R.string.perm_pilot_export_failed, err.message ?: "Error"))
                }
            }
        }
    }

    fun loadAppIcon(packageName: String): Bitmap? {
        if (iconCache.containsKey(packageName)) return iconCache[packageName]
        val bmp = scanner.loadAppIconBitmap(packageName, 96)
        if (iconCache.size > 400) iconCache.clear()
        iconCache[packageName] = bmp
        return bmp
    }

    private suspend fun handleMutationOutcome(app: AppPermissionRecord, outcome: PermissionActionOutcome) {
        when (outcome) {
            is PermissionActionOutcome.Succeeded -> {
                val updated = scanner.scanSingleActivePackage(app.packageName)
                if (updated != null) {
                    watcherRepository.recordManualPermissionChange(updated)
                }
                val apps = runCatching { scanner.scanAllProfiles() }.getOrDefault(_uiState.value.allApps)
                val (model, release, api) = scanner.deviceSummary()
                val stats = PermissionOverviewAggregator.aggregate(apps, model, release, api)
                val refreshedDetail = apps.firstOrNull { it.profileKey == app.profileKey } ?: updated
                _uiState.update { state ->
                    state.copy(
                        isMutating = false,
                        allApps = apps,
                        visibleApps = filterApps(state, apps),
                        overviewStats = stats,
                        catalogGroups = buildCatalog(state, apps),
                        activeDetailApp = refreshedDetail,
                        statusNotice = outcome.message
                    )
                }
                refreshedDetail?.let { loadLiveAppOpsIfPrivileged(it) }
            }
            is PermissionActionOutcome.Failed -> {
                _uiState.update { it.copy(isMutating = false, statusNotice = outcome.error) }
            }
        }
    }

    private fun loadLiveAppOpsIfPrivileged(app: AppPermissionRecord) {
        if (privilegedController.detectBackend() == PrivilegedControlBackend.STOCK_UNPRIVILEGED) return
        viewModelScope.launch {
            val modes = privilegedController.queryLiveAppOpsModes(app.packageName, app.profileUserId)
            _uiState.update { state ->
                if (state.activeDetailApp?.profileKey == app.profileKey) {
                    state.copy(activeDetailAppOpsModes = modes)
                } else state
            }
        }
    }

    private fun filterApps(state: PermissionPilotUiState, apps: List<AppPermissionRecord>): List<AppPermissionRecord> =
        PermissionAppsQueryEngine.filterAndSort(
            apps = apps,
            query = state.appsSearchQuery,
            filter = state.appsFilter,
            sort = state.appsSort,
            cardDrillDown = state.cardDrillDown,
            sourceDrillDown = state.sourceDrillDown,
            profileDrillDown = state.profileDrillDown
        )

    private fun buildCatalog(state: PermissionPilotUiState, apps: List<AppPermissionRecord>): List<PermissionCatalogGroup> =
        PermissionCatalogBuilder.buildCatalog(
            apps = apps,
            query = state.catalogSearchQuery,
            onlyDangerous = state.catalogFilter == PermissionCatalogFilter.DANGEROUS,
            onlyCustom = state.catalogFilter == PermissionCatalogFilter.CUSTOM
        )

    private fun formatAuditContent(scope: PermissionAuditScope, format: PermissionAuditFormat): String {
        val state = _uiState.value
        return when (scope) {
            PermissionAuditScope.APPS -> PermissionAuditFormatter.formatApps(state.visibleApps, format)
            PermissionAuditScope.PERMISSIONS -> PermissionAuditFormatter.formatPermissions(state.catalogGroups, format)
            PermissionAuditScope.WATCHER -> PermissionAuditFormatter.formatWatcher(state.watcherEvents, format)
        }
    }

    companion object {
        fun factory(
            context: Context,
            scanner: PermissionPilotScanner,
            privilegedController: PermissionPrivilegedController,
            watcherRepository: PermissionWatcherRepository,
            auditExporter: PermissionAuditExporter,
            settingsPreferences: AppSettingsPreferences,
            initialTab: PermissionPilotTab = PermissionPilotTab.OVERVIEW,
            initialPackage: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = PermissionPilotViewModel(
                appContext = context.applicationContext,
                scanner = scanner,
                privilegedController = privilegedController,
                watcherRepository = watcherRepository,
                auditExporter = auditExporter,
                settingsPreferences = settingsPreferences,
                initialTab = initialTab,
                initialPackage = initialPackage
            ) as T
        }
    }
}
