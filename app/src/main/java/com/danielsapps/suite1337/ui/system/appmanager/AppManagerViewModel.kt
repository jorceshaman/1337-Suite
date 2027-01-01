package com.danielsapps.suite1337.ui.system.appmanager

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.apk.ApkPackageInstallerCoordinator
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.system.appbackup.ApkAutoBackupMode
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupCatalogClassifier
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupCatalogScanner
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupFolderLayout
import com.danielsapps.suite1337.core.system.appbackup.AppBackupOptions
import com.danielsapps.suite1337.core.system.appbackup.ApkBackupVersionsToKeep
import com.danielsapps.suite1337.core.system.appbackup.ApkBatchRestoreInstaller
import com.danielsapps.suite1337.core.system.appbackup.ApkIncrementalDeltaPlanner
import com.danielsapps.suite1337.core.system.appbackup.AppBackupCoordinator
import com.danielsapps.suite1337.core.system.appbackup.AppBackupDestinationWriter
import com.danielsapps.suite1337.core.system.appbackup.AppBackupWorkScheduler
import com.danielsapps.suite1337.core.system.appbackup.BackedUpApkVersion
import com.danielsapps.suite1337.core.system.appbackup.BackedUpAppGroup
import com.danielsapps.suite1337.core.system.appbackup.BatchRestoreQueueState
import com.danielsapps.suite1337.core.system.appbackup.GuidedDowngradeState
import com.danielsapps.suite1337.core.system.appmanager.AppControlOutcome
import com.danielsapps.suite1337.core.system.appmanager.AppInventoryQueryEngine
import com.danielsapps.suite1337.core.system.appmanager.AppManagerFilter
import com.danielsapps.suite1337.core.system.appmanager.AppManagerSort
import com.danielsapps.suite1337.core.system.appmanager.AppPrivilegedActionsController
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppInventoryRepository
import com.danielsapps.suite1337.core.system.appmanager.InstalledAppRecord
import com.danielsapps.suite1337.core.system.appmanager.PackageChangeEventBus
import com.danielsapps.suite1337.core.system.appmanager.PrivilegedControlBackend
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppManagerTab(val routeArg: String) {
    INSTALLED("installed"),
    BACKUPS("backups");

    companion object {
        fun fromRouteArg(raw: String?): AppManagerTab =
            if (raw.equals(BACKUPS.routeArg, ignoreCase = true)) BACKUPS else INSTALLED
    }
}

data class AppManagerUiState(
    val activeTab: AppManagerTab = AppManagerTab.INSTALLED,
    val isLoadingApps: Boolean = false,
    val isScanningBackups: Boolean = false,
    val isWorking: Boolean = false,
    val allApps: List<InstalledAppRecord> = emptyList(),
    val visibleApps: List<InstalledAppRecord> = emptyList(),
    val backupGroups: List<BackedUpAppGroup> = emptyList(),
    val filter: AppManagerFilter = AppManagerFilter.USER,
    val sort: AppManagerSort = AppManagerSort.NAME,
    val searchQuery: String = "",
    val selectedPackages: Set<String> = emptySet(),
    val selectedBackupKeys: Set<String> = emptySet(),
    val controlBackend: PrivilegedControlBackend = PrivilegedControlBackend.STOCK_UNPRIVILEGED,
    val availableMounts: List<ExplorerMount> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val activeDetailApp: InstalledAppRecord? = null,
    val batchRestoreState: BatchRestoreQueueState = BatchRestoreQueueState(),
    val guidedDowngrade: GuidedDowngradeState? = null,
    val pendingLaunchIntent: Intent? = null,
    val statusNotice: UiText? = null,
    val incrementalCandidateCount: Int = 0
)

class AppManagerViewModel(
    private val appContext: Context,
    private val inventoryRepository: InstalledAppInventoryRepository,
    private val actionsController: AppPrivilegedActionsController,
    private val destinationWriter: AppBackupDestinationWriter,
    private val catalogScanner: ApkBackupCatalogScanner,
    private val backupCoordinator: AppBackupCoordinator,
    private val restoreInstaller: ApkBatchRestoreInstaller,
    private val apkInstallerCoordinator: ApkPackageInstallerCoordinator,
    private val mountRegistry: MountRegistry,
    private val settingsPreferences: AppSettingsPreferences,
    initialTab: AppManagerTab = AppManagerTab.INSTALLED,
    private val initialPackage: String? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(AppManagerUiState(activeTab = initialTab))
    val uiState: StateFlow<AppManagerUiState> = _uiState.asStateFlow()

    private val iconCache = HashMap<String, Bitmap?>()
    private var auditJob: Job? = null
    private var consumedInitialPackage = false

    init {
        viewModelScope.launch {
            settingsPreferences.settingsFlow.collectLatest { settings ->
                _uiState.update { state ->
                    val starred = settings.apkBackupStarredPackages
                    val updatedAll = state.allApps.map { it.copy(isWatchlisted = it.packageName.lowercase() in starred) }
                    val detail = state.activeDetailApp?.let { d -> updatedAll.firstOrNull { it.packageName == d.packageName } ?: d }
                    state.copy(
                        settings = settings,
                        allApps = updatedAll,
                        visibleApps = applyQuery(updatedAll, state.searchQuery, state.filter, state.sort),
                        activeDetailApp = detail
                    )
                }
            }
        }
        viewModelScope.launch {
            mountRegistry.mounts.collectLatest { mounts ->
                _uiState.update { it.copy(availableMounts = mounts) }
            }
        }
        viewModelScope.launch {
            restoreInstaller.queueState.collectLatest { q ->
                _uiState.update { it.copy(batchRestoreState = q) }
            }
        }
        viewModelScope.launch {
            restoreInstaller.guidedDowngrade.collectLatest { g ->
                _uiState.update { it.copy(guidedDowngrade = g) }
            }
        }
        viewModelScope.launch {
            PackageChangeEventBus.events.collectLatest {
                refreshAll()
            }
        }
        refreshAll()
    }

    fun selectTab(tab: AppManagerTab) {
        _uiState.update { it.copy(activeTab = tab) }
        if (tab == AppManagerTab.BACKUPS && _uiState.value.backupGroups.isEmpty()) {
            scanBackups()
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            val settings = settingsPreferences.awaitLoadedSettings()
            _uiState.update {
                it.copy(
                    isLoadingApps = true,
                    controlBackend = actionsController.detectBackend(),
                    settings = settings
                )
            }
            val apps = inventoryRepository.loadInstalledApps(settings.apkBackupStarredPackages)
            val groups = runCatching {
                catalogScanner.scanCatalog(settings.apkBackupMountId, settings.apkBackupFolderPath, apps)
            }.getOrDefault(emptyList())
            val mergedApps = mergeBackupBadges(apps, groups)
            val deltaCount = ApkIncrementalDeltaPlanner.selectPackagesNeedingBackup(
                mergedApps,
                groups.associateBy { it.packageName.lowercase() }
            ).size

            _uiState.update { state ->
                state.copy(
                    isLoadingApps = false,
                    allApps = mergedApps,
                    visibleApps = applyQuery(mergedApps, state.searchQuery, state.filter, state.sort),
                    backupGroups = groups,
                    incrementalCandidateCount = deltaCount,
                    activeDetailApp = state.activeDetailApp?.let { d ->
                        mergedApps.firstOrNull { it.packageName == d.packageName }
                    } ?: if (!consumedInitialPackage && !initialPackage.isNullOrBlank()) {
                        consumedInitialPackage = true
                        mergedApps.firstOrNull { it.packageName.equals(initialPackage, ignoreCase = true) }
                    } else null
                )
            }
            scheduleNativeAudits(mergedApps)
        }
    }

    fun scanBackups() {
        viewModelScope.launch {
            val settings = settingsPreferences.awaitLoadedSettings()
            _uiState.update { it.copy(isScanningBackups = true) }
            val apps = _uiState.value.allApps.ifEmpty {
                inventoryRepository.loadInstalledApps(settings.apkBackupStarredPackages)
            }
            val groups = runCatching {
                catalogScanner.scanCatalog(settings.apkBackupMountId, settings.apkBackupFolderPath, apps)
            }.getOrElse { err ->
                _uiState.update { it.copy(statusNotice = UserFriendlyErrorMapper.map(err)) }
                emptyList()
            }
            val mergedApps = mergeBackupBadges(apps, groups)
            val deltaCount = ApkIncrementalDeltaPlanner.selectPackagesNeedingBackup(
                mergedApps,
                groups.associateBy { it.packageName.lowercase() }
            ).size
            _uiState.update { state ->
                state.copy(
                    isScanningBackups = false,
                    backupGroups = groups,
                    allApps = mergedApps,
                    visibleApps = applyQuery(mergedApps, state.searchQuery, state.filter, state.sort),
                    incrementalCandidateCount = deltaCount
                )
            }
        }
    }

    private fun scheduleNativeAudits(apps: List<InstalledAppRecord>) {
        auditJob?.cancel()
        auditJob = viewModelScope.launch {
            inventoryRepository.runNativeAlignmentAudits(apps) { updates ->
                _uiState.update { state ->
                    val nextAll = state.allApps.map { app ->
                        val audit = updates[app.packageName] ?: return@map app
                        app.copy(
                            detectedAbis = audit.detectedAbis,
                            pageAlignmentStatus = audit.pageAlignmentStatus
                        )
                    }
                    state.copy(
                        allApps = nextAll,
                        visibleApps = applyQuery(nextAll, state.searchQuery, state.filter, state.sort),
                        activeDetailApp = state.activeDetailApp?.let { d ->
                            nextAll.firstOrNull { it.packageName == d.packageName } ?: d
                        }
                    )
                }
            }
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                visibleApps = applyQuery(state.allApps, query, state.filter, state.sort)
            )
        }
    }

    fun setFilter(filter: AppManagerFilter) {
        _uiState.update { state ->
            state.copy(
                filter = filter,
                visibleApps = applyQuery(state.allApps, state.searchQuery, filter, state.sort)
            )
        }
    }

    fun setSort(sort: AppManagerSort) {
        _uiState.update { state ->
            state.copy(
                sort = sort,
                visibleApps = applyQuery(state.allApps, state.searchQuery, state.filter, sort)
            )
        }
    }

    fun toggleSelectPackage(packageName: String) {
        _uiState.update { state ->
            val next = if (packageName in state.selectedPackages) {
                state.selectedPackages - packageName
            } else {
                state.selectedPackages + packageName
            }
            state.copy(selectedPackages = next)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedPackages = emptySet(), selectedBackupKeys = emptySet()) }
    }

    fun toggleSelectBackupKey(archivePath: String) {
        _uiState.update { state ->
            val next = if (archivePath in state.selectedBackupKeys) {
                state.selectedBackupKeys - archivePath
            } else {
                state.selectedBackupKeys + archivePath
            }
            state.copy(selectedBackupKeys = next)
        }
    }

    fun openDetail(app: InstalledAppRecord) {
        _uiState.update { it.copy(activeDetailApp = app) }
    }

    fun dismissDetail() {
        _uiState.update { it.copy(activeDetailApp = null) }
    }

    fun loadAppIcon(packageName: String): Bitmap? =
        iconCache.getOrPut(packageName) { inventoryRepository.loadAppIconBitmap(packageName, 96) }

    fun toggleWatchlist(packageName: String) {
        viewModelScope.launch {
            settingsPreferences.toggleApkBackupStarredPackage(packageName)
        }
    }

    fun backUpSelected() {
        val pkgs = _uiState.value.selectedPackages.toList()
        if (pkgs.isEmpty()) return
        clearSelection()
        enqueueBackup(pkgs, appContext.getString(R.string.app_backup_job_selected, pkgs.size))
    }

    fun backUpIncremental() {
        val s = _uiState.value.settings
        val isRemote = s.apkBackupMountId != AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID &&
            !s.apkBackupMountId.startsWith("local_")
        AppBackupWorkScheduler.enqueueIncrementalBackup(
            context = appContext,
            isRemoteDestination = isRemote,
            requireWifiForRemote = s.apkBackupRequireWifiForRemote,
            jobLabel = appContext.getString(R.string.app_backup_job_incremental)
        )
        _uiState.update { it.copy(statusNotice = UiText.StringResource(R.string.app_backup_notice_enqueued)) }
    }

    fun backUpSingle(record: InstalledAppRecord, includeObb: Boolean, includeExternal: Boolean, includeRoot: Boolean) {
        val s = _uiState.value.settings
        viewModelScope.launch {
            _uiState.update { it.copy(isWorking = true) }
            val opts = AppBackupOptions(
                includeObb = includeObb,
                includeExternalData = includeExternal,
                includeRootData = includeRoot && s.explorerEnableRoot,
                folderLayout = s.apkBackupFolderLayout,
                versionsToKeep = s.apkBackupVersionsToKeep,
                targetMountId = s.apkBackupMountId,
                targetFolderPath = s.apkBackupFolderPath
            )
            val summary = backupCoordinator.backUpPackages(listOf(record.packageName), opts, record.appLabel)
            _uiState.update {
                it.copy(
                    isWorking = false,
                    statusNotice = if (summary.succeededCount > 0) {
                        UiText.StringResource(R.string.app_backup_notice_single_done, record.appLabel)
                    } else {
                        UiText.DynamicString(summary.errors.firstOrNull().orEmpty().ifBlank { "Backup failed" })
                    }
                )
            }
            scanBackups()
        }
    }

    fun shareInstalledApp(record: InstalledAppRecord, onReady: (List<Uri>) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isWorking = true) }
            runCatching {
                val file = inventoryRepository.stagePackageForShare(record)
                FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
            }.onSuccess { uri ->
                _uiState.update { it.copy(isWorking = false) }
                onReady(listOf(uri))
            }.onFailure { err ->
                _uiState.update { it.copy(isWorking = false, statusNotice = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun performUninstall(packageName: String) {
        viewModelScope.launch {
            handleControlOutcome(actionsController.uninstall(packageName))
            dismissDetail()
        }
    }

    fun performFreezeToggle(packageName: String, freeze: Boolean) {
        viewModelScope.launch {
            handleControlOutcome(actionsController.setFrozen(packageName, freeze))
            dismissDetail()
        }
    }

    fun performForceStop(packageName: String) {
        viewModelScope.launch {
            handleControlOutcome(actionsController.forceStop(packageName))
        }
    }

    private fun handleControlOutcome(outcome: AppControlOutcome) {
        when (outcome) {
            is AppControlOutcome.Succeeded -> _uiState.update { it.copy(statusNotice = outcome.message) }
            is AppControlOutcome.LaunchIntent -> _uiState.update { it.copy(pendingLaunchIntent = outcome.intent) }
            is AppControlOutcome.Failed -> _uiState.update { it.copy(statusNotice = outcome.error) }
        }
    }

    fun inspectBackupVersion(version: BackedUpApkVersion) {
        viewModelScope.launch {
            _uiState.update { it.copy(isWorking = true) }
            runCatching {
                val localFile = restoreInstaller.stageArchiveLocally(version, _uiState.value.settings.apkBackupFolderPath)
                apkInstallerCoordinator.openForIncomingFileOrUri(Uri.fromFile(localFile), version.fileName, localFile)
            }.onFailure { err ->
                _uiState.update { it.copy(statusNotice = UserFriendlyErrorMapper.map(err)) }
            }
            _uiState.update { it.copy(isWorking = false) }
        }
    }

    fun installOrRollbackVersion(version: BackedUpApkVersion, restoreRootData: Boolean = false) {
        viewModelScope.launch {
            _uiState.update { it.copy(isWorking = true) }
            val res = restoreInstaller.installOrRollbackSingle(
                version = version,
                rootFolderPath = _uiState.value.settings.apkBackupFolderPath,
                restoreRootData = restoreRootData,
                onLaunchUninstallIntent = { intent -> _uiState.update { it.copy(pendingLaunchIntent = intent) } }
            )
            res.onFailure { err ->
                _uiState.update { it.copy(statusNotice = UserFriendlyErrorMapper.map(err)) }
            }
            _uiState.update { it.copy(isWorking = false) }
        }
    }

    fun continueGuidedDowngrade() {
        viewModelScope.launch {
            restoreInstaller.continueGuidedDowngradeInstall().onFailure { err ->
                _uiState.update { it.copy(statusNotice = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun dismissGuidedDowngrade() = restoreInstaller.dismissGuidedDowngrade()

    fun startBatchRestoreSelected() {
        val keys = _uiState.value.selectedBackupKeys
        val versions = _uiState.value.backupGroups.flatMap { it.versions }.filter { it.archivePath in keys }
        if (versions.isEmpty()) return
        clearSelection()
        restoreInstaller.startBatchRestore(versions, _uiState.value.settings.apkBackupFolderPath)
    }

    fun skipBatchRestoreCurrent() = restoreInstaller.skipCurrent()
    fun cancelBatchRestore() = restoreInstaller.cancelBatchRestore()

    fun shareBackupVersion(version: BackedUpApkVersion, onReady: (List<Uri>) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isWorking = true) }
            runCatching {
                val file = restoreInstaller.stageArchiveLocally(version, _uiState.value.settings.apkBackupFolderPath)
                FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
            }.onSuccess { uri ->
                _uiState.update { it.copy(isWorking = false) }
                onReady(listOf(uri))
            }.onFailure { err ->
                _uiState.update { it.copy(isWorking = false, statusNotice = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun deleteBackupVersion(version: BackedUpApkVersion) {
        viewModelScope.launch {
            val s = _uiState.value.settings
            val ok = withContext(Dispatchers.IO) {
                destinationWriter.deleteBackupEntry(s.apkBackupMountId, s.apkBackupFolderPath, version)
            }
            _uiState.update {
                it.copy(
                    statusNotice = UiText.StringResource(
                        if (ok) R.string.app_backup_deleted_ok else R.string.app_backup_deleted_failed
                    )
                )
            }
            scanBackups()
        }
    }

    fun saveBackupSettings(
        mountId: String,
        folderPath: String,
        folderLabel: String,
        layout: ApkBackupFolderLayout,
        autoMode: ApkAutoBackupMode,
        keep: ApkBackupVersionsToKeep,
        includeObb: Boolean,
        includeExternal: Boolean,
        includeRoot: Boolean,
        requireWifiForRemote: Boolean
    ) {
        viewModelScope.launch {
            settingsPreferences.setApkBackupDestination(mountId, folderPath, folderLabel)
            settingsPreferences.setApkBackupFolderLayout(layout)
            settingsPreferences.setApkAutoBackupMode(autoMode)
            settingsPreferences.setApkBackupVersionsToKeep(keep)
            settingsPreferences.setApkBackupIncludeObb(includeObb)
            settingsPreferences.setApkBackupIncludeExternalData(includeExternal)
            settingsPreferences.setApkBackupIncludeRootData(includeRoot)
            settingsPreferences.setApkBackupRequireWifiForRemote(requireWifiForRemote)
            scanBackups()
        }
    }

    fun consumePendingIntent() = _uiState.update { it.copy(pendingLaunchIntent = null) }
    fun clearNotice() = _uiState.update { it.copy(statusNotice = null) }

    private fun enqueueBackup(pkgs: List<String>, label: String) {
        val s = _uiState.value.settings
        val isRemote = s.apkBackupMountId != AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID &&
            !s.apkBackupMountId.startsWith("local_")
        AppBackupWorkScheduler.enqueuePackagesBackup(
            context = appContext,
            packageNames = pkgs,
            isRemoteDestination = isRemote,
            requireWifiForRemote = s.apkBackupRequireWifiForRemote,
            jobLabel = label
        )
        _uiState.update { it.copy(statusNotice = UiText.StringResource(R.string.app_backup_notice_enqueued)) }
    }

    private fun mergeBackupBadges(
        apps: List<InstalledAppRecord>,
        groups: List<BackedUpAppGroup>
    ): List<InstalledAppRecord> {
        val byPkg = groups.associateBy { it.packageName.lowercase() }
        return apps.map { app ->
            val group = byPkg[app.packageName.lowercase()]
            app.copy(
                backupBadge = ApkBackupCatalogClassifier.badgeForInstalledApp(app.versionCode, group),
                latestBackedUpVersionCode = group?.latestVersion?.versionCode
            )
        }
    }

    private fun applyQuery(
        apps: List<InstalledAppRecord>,
        query: String,
        filter: AppManagerFilter,
        sort: AppManagerSort
    ): List<InstalledAppRecord> =
        AppInventoryQueryEngine.sortApps(AppInventoryQueryEngine.filterApps(apps, query, filter), sort)

    companion object {
        fun factory(
            context: Context,
            inventoryRepository: InstalledAppInventoryRepository,
            actionsController: AppPrivilegedActionsController,
            destinationWriter: AppBackupDestinationWriter,
            catalogScanner: ApkBackupCatalogScanner,
            backupCoordinator: AppBackupCoordinator,
            restoreInstaller: ApkBatchRestoreInstaller,
            apkInstallerCoordinator: ApkPackageInstallerCoordinator,
            mountRegistry: MountRegistry,
            settingsPreferences: AppSettingsPreferences,
            initialTab: AppManagerTab = AppManagerTab.INSTALLED,
            initialPackage: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AppManagerViewModel(
                appContext = context.applicationContext,
                inventoryRepository = inventoryRepository,
                actionsController = actionsController,
                destinationWriter = destinationWriter,
                catalogScanner = catalogScanner,
                backupCoordinator = backupCoordinator,
                restoreInstaller = restoreInstaller,
                apkInstallerCoordinator = apkInstallerCoordinator,
                mountRegistry = mountRegistry,
                settingsPreferences = settingsPreferences,
                initialTab = initialTab,
                initialPackage = initialPackage
            ) as T
        }
    }
}
