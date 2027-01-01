package com.danielsapps.suite1337.ui.system.maid

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.text.format.Formatter
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.system.maid.AppCacheCleanerEngine
import com.danielsapps.suite1337.core.system.maid.AppCacheFinding
import com.danielsapps.suite1337.core.system.maid.BiggestAndRecentFilesScanner
import com.danielsapps.suite1337.core.system.maid.BiggestRecentSnapshot
import com.danielsapps.suite1337.core.system.maid.BuiltInCleanerRuleId
import com.danielsapps.suite1337.core.system.maid.CorpseFinderScanner
import com.danielsapps.suite1337.core.system.maid.CorpseFinding
import com.danielsapps.suite1337.core.system.maid.CustomCleanerRule
import com.danielsapps.suite1337.core.system.maid.MaidExclusionKind
import com.danielsapps.suite1337.core.system.maid.MaidModuleId
import com.danielsapps.suite1337.core.system.maid.MaidPrivilegeTier
import com.danielsapps.suite1337.core.system.maid.MaidProtectedContext
import com.danielsapps.suite1337.core.system.maid.MaidScheduleConfig
import com.danielsapps.suite1337.core.system.maid.SqliteDatabaseFinding
import com.danielsapps.suite1337.core.system.maid.SqliteVacuumOptimizer
import com.danielsapps.suite1337.core.system.maid.StorageForecastEngine
import com.danielsapps.suite1337.core.system.maid.StorageForecastResult
import com.danielsapps.suite1337.core.system.maid.SystemCleanerFinding
import com.danielsapps.suite1337.core.system.maid.SystemFilterCleanerEngine
import com.danielsapps.suite1337.core.system.maid.SystemMaidConfig
import com.danielsapps.suite1337.core.system.maid.SystemMaidConfigRepository
import com.danielsapps.suite1337.core.system.maid.SystemMaidWorkScheduler
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.StorageSnapshotDao
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class BiggestRecentFilter { BIGGEST, LAST_24H, LAST_7D }

data class SystemMaidUiState(
    val config: SystemMaidConfig = SystemMaidConfig(),
    val privilegeTier: MaidPrivilegeTier = MaidPrivilegeTier.UNPRIVILEGED,
    val hasUsageAccess: Boolean = false,
    val rootEnabledInSettings: Boolean = false,
    val forecast: StorageForecastResult? = null,
    val scanningModules: Set<MaidModuleId> = emptySet(),
    val isScanningBiggestRecent: Boolean = false,
    val isCleaning: Boolean = false,
    val statusText: String = "",
    val corpseFindings: List<CorpseFinding> = emptyList(),
    val corpseScanned: Boolean = false,
    val appCacheFindings: List<AppCacheFinding> = emptyList(),
    val appCacheScanned: Boolean = false,
    val systemFindings: List<SystemCleanerFinding> = emptyList(),
    val systemScanned: Boolean = false,
    val sqliteFindings: List<SqliteDatabaseFinding> = emptyList(),
    val sqliteScanned: Boolean = false,
    val biggestRecent: BiggestRecentSnapshot = BiggestRecentSnapshot(),
    val biggestRecentFilter: BiggestRecentFilter = BiggestRecentFilter.BIGGEST,
    val reviewSheetModule: MaidModuleId? = null,
    val showExclusionsSheet: Boolean = false,
    val showRulesSheet: Boolean = false,
    val showScheduleSheet: Boolean = false,
    val snackbarMessage: UiText? = null
)

class SystemMaidViewModel(
    private val appContext: Context,
    private val configRepository: SystemMaidConfigRepository,
    private val corpseFinderScanner: CorpseFinderScanner,
    private val appCacheCleanerEngine: AppCacheCleanerEngine,
    private val systemFilterCleanerEngine: SystemFilterCleanerEngine,
    private val sqliteVacuumOptimizer: SqliteVacuumOptimizer,
    private val storageSnapshotDao: StorageSnapshotDao,
    private val mountRegistry: MountRegistry,
    private val settingsPreferences: AppSettingsPreferences,
    private val editConversionRegistry: UnifiedEditConversionRegistry,
    private val mediaStoreRepository: MediaStoreRepository?,
    private val thumbDbStoreProvider: () -> MirroredThumbDbStore?
) : ViewModel() {

    private val localState = MutableStateFlow(SystemMaidUiState())

    val uiState: StateFlow<SystemMaidUiState> = combine(
        configRepository.configFlow,
        settingsPreferences.settingsFlow,
        localState
    ) { config, settings, local ->
        local.copy(
            config = config,
            privilegeTier = appCacheCleanerEngine.detectPrivilegeTier(),
            hasUsageAccess = appCacheCleanerEngine.hasUsageAccessPermission(),
            rootEnabledInSettings = settings.explorerEnableRoot
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SystemMaidUiState()
    )

    init {
        viewModelScope.launch {
            configRepository.awaitLoadedConfig()
            refreshForecastAndUsageAccess()
            scanBiggestAndRecent()
        }
    }

    fun refreshForecastAndUsageAccess() {
        viewModelScope.launch {
            val primaryDir = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
            val fc = if (primaryDir != null && primaryDir.isDirectory) {
                runCatching {
                    StorageForecastEngine.recordDailyInternalSnapshot(storageSnapshotDao, primaryDir)
                }.getOrNull()
            } else null
            localState.update {
                it.copy(
                    forecast = fc ?: it.forecast,
                    hasUsageAccess = appCacheCleanerEngine.hasUsageAccessPermission(),
                    privilegeTier = appCacheCleanerEngine.detectPrivilegeTier()
                )
            }
        }
    }

    private fun buildProtectedContext(): MaidProtectedContext {
        val settings = settingsPreferences.settingsState.value
        val config = configRepository.configFlow.value
        return MaidProtectedContext(
            thumbnailsRootPath = settings.thumbnailsRootFolderPath,
            apkBackupFolderPath = settings.apkBackupFolderPath,
            recycleBinDirPath = File(appContext.filesDir, "recycle_bin").absolutePath,
            exclusions = config.exclusions
        )
    }

    private fun resolveLocalStorageRoots(): List<Pair<File, Boolean>> {
        val mounts = mountRegistry.mounts.value
        val local = mounts.filter { it.providerType == ExplorerProviderType.LOCAL_DIRECT && it.isGrantValid }
            .map { File(it.rootPath) to it.isRemovable }
            .filter { it.first.isDirectory && it.first.canRead() }
        return if (local.isNotEmpty()) local else CorpseFinderScanner.defaultStorageRoots()
    }

    fun scanAll() {
        scanCorpseFinder()
        scanAppCleaner()
        scanSystemCleaner()
        scanSqliteDatabases()
        scanBiggestAndRecent()
    }

    fun scanCorpseFinder() {
        if (MaidModuleId.CORPSE_FINDER in localState.value.scanningModules) return
        viewModelScope.launch {
            localState.update { it.copy(scanningModules = it.scanningModules + MaidModuleId.CORPSE_FINDER) }
            runCatching {
                val settings = settingsPreferences.settingsState.value
                corpseFinderScanner.scan(
                    protectedContext = buildProtectedContext(),
                    storageRoots = resolveLocalStorageRoots(),
                    includeShizuku = settings.explorerEnableShizuku,
                    includeRoot = settings.explorerEnableRoot,
                    onProgress = { status -> localState.update { it.copy(statusText = status) } }
                )
            }.onSuccess { found ->
                localState.update {
                    it.copy(
                        corpseFindings = found,
                        corpseScanned = true,
                        scanningModules = it.scanningModules - MaidModuleId.CORPSE_FINDER,
                        statusText = ""
                    )
                }
            }.onFailure { err ->
                localState.update {
                    it.copy(
                        scanningModules = it.scanningModules - MaidModuleId.CORPSE_FINDER,
                        statusText = "",
                        snackbarMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun scanAppCleaner() {
        if (MaidModuleId.APP_CLEANER in localState.value.scanningModules) return
        viewModelScope.launch {
            localState.update {
                it.copy(
                    scanningModules = it.scanningModules + MaidModuleId.APP_CLEANER,
                    hasUsageAccess = appCacheCleanerEngine.hasUsageAccessPermission()
                )
            }
            runCatching {
                appCacheCleanerEngine.scan(
                    protectedContext = buildProtectedContext(),
                    includeSystemApps = false,
                    onProgress = { pkg -> localState.update { it.copy(statusText = pkg) } }
                )
            }.onSuccess { found ->
                localState.update {
                    it.copy(
                        appCacheFindings = found,
                        appCacheScanned = true,
                        scanningModules = it.scanningModules - MaidModuleId.APP_CLEANER,
                        statusText = ""
                    )
                }
            }.onFailure { err ->
                localState.update {
                    it.copy(
                        scanningModules = it.scanningModules - MaidModuleId.APP_CLEANER,
                        statusText = "",
                        snackbarMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun scanSystemCleaner() {
        if (MaidModuleId.SYSTEM_CLEANER in localState.value.scanningModules) return
        viewModelScope.launch {
            localState.update { it.copy(scanningModules = it.scanningModules + MaidModuleId.SYSTEM_CLEANER) }
            runCatching {
                val cfg = configRepository.awaitLoadedConfig()
                val installedVersions = withContext(Dispatchers.IO) { queryInstalledVersionCodes() }
                systemFilterCleanerEngine.scan(
                    roots = resolveLocalStorageRoots().map { it.first },
                    enabledBuiltInRules = cfg.enabledBuiltInRules,
                    customRules = cfg.customRules,
                    protectedContext = buildProtectedContext(),
                    installedPackageVersions = installedVersions,
                    onProgress = { p -> localState.update { it.copy(statusText = p) } }
                )
            }.onSuccess { found ->
                localState.update {
                    it.copy(
                        systemFindings = found,
                        systemScanned = true,
                        scanningModules = it.scanningModules - MaidModuleId.SYSTEM_CLEANER,
                        statusText = ""
                    )
                }
            }.onFailure { err ->
                localState.update {
                    it.copy(
                        scanningModules = it.scanningModules - MaidModuleId.SYSTEM_CLEANER,
                        statusText = "",
                        snackbarMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun scanSqliteDatabases() {
        if (MaidModuleId.SQLITE_VACUUM in localState.value.scanningModules) return
        viewModelScope.launch {
            localState.update { it.copy(scanningModules = it.scanningModules + MaidModuleId.SQLITE_VACUUM) }
            runCatching {
                val cfg = configRepository.awaitLoadedConfig()
                val settings = settingsPreferences.settingsState.value
                val defaultFolders = buildList {
                    cfg.customSqliteFolders.forEach { p -> add(File(p)) }
                    if (isEmpty()) {
                        resolveLocalStorageRoots().firstOrNull()?.first?.let { root ->
                            val dl = File(root, "Download")
                            if (dl.isDirectory) add(dl)
                            val docs = File(root, "Documents")
                            if (docs.isDirectory) add(docs)
                        }
                    }
                }
                sqliteVacuumOptimizer.scanDatabases(
                    localFolders = defaultFolders,
                    protectedContext = buildProtectedContext(),
                    includeRootAppDatabases = cfg.includeRootSqliteDatabases && settings.explorerEnableRoot,
                    onProgress = { p -> localState.update { it.copy(statusText = p) } }
                )
            }.onSuccess { found ->
                localState.update {
                    it.copy(
                        sqliteFindings = found,
                        sqliteScanned = true,
                        scanningModules = it.scanningModules - MaidModuleId.SQLITE_VACUUM,
                        statusText = ""
                    )
                }
            }.onFailure { err ->
                localState.update {
                    it.copy(
                        scanningModules = it.scanningModules - MaidModuleId.SQLITE_VACUUM,
                        statusText = "",
                        snackbarMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun scanBiggestAndRecent() {
        if (localState.value.isScanningBiggestRecent) return
        viewModelScope.launch {
            localState.update { it.copy(isScanningBiggestRecent = true) }
            val snap = runCatching {
                BiggestAndRecentFilesScanner.scan(
                    roots = resolveLocalStorageRoots().map { it.first },
                    protectedContext = buildProtectedContext()
                )
            }.getOrDefault(BiggestRecentSnapshot())
            localState.update { it.copy(biggestRecent = snap, isScanningBiggestRecent = false) }
        }
    }

    fun setBiggestRecentFilter(filter: BiggestRecentFilter) {
        localState.update { it.copy(biggestRecentFilter = filter) }
    }

    fun openReviewSheet(module: MaidModuleId?) {
        localState.update { it.copy(reviewSheetModule = module) }
    }

    fun setShowExclusionsSheet(show: Boolean) {
        localState.update { it.copy(showExclusionsSheet = show) }
    }

    fun setShowRulesSheet(show: Boolean) {
        localState.update { it.copy(showRulesSheet = show) }
    }

    fun setShowScheduleSheet(show: Boolean) {
        localState.update { it.copy(showScheduleSheet = show) }
    }

    fun toggleCorpseSelected(id: String) {
        localState.update { st ->
            st.copy(corpseFindings = st.corpseFindings.map { if (it.id == id) it.copy(isSelected = !it.isSelected) else it })
        }
    }

    fun toggleAppCacheSelected(id: String) {
        localState.update { st ->
            st.copy(appCacheFindings = st.appCacheFindings.map { if (it.id == id) it.copy(isSelected = !it.isSelected) else it })
        }
    }

    fun toggleSystemFindingSelected(id: String) {
        localState.update { st ->
            st.copy(systemFindings = st.systemFindings.map { if (it.id == id) it.copy(isSelected = !it.isSelected) else it })
        }
    }

    fun toggleSqliteFindingSelected(id: String) {
        localState.update { st ->
            st.copy(sqliteFindings = st.sqliteFindings.map {
                if (it.id == id && !it.isLockedOrActive) it.copy(isSelected = !it.isSelected) else it
            })
        }
    }

    fun setAllSelectedForModule(module: MaidModuleId, selected: Boolean) {
        localState.update { st ->
            when (module) {
                MaidModuleId.CORPSE_FINDER -> st.copy(corpseFindings = st.corpseFindings.map { it.copy(isSelected = selected) })
                MaidModuleId.APP_CLEANER -> st.copy(appCacheFindings = st.appCacheFindings.map {
                    if (it.accessibleCachePaths.isNotEmpty() || !selected) it.copy(isSelected = selected) else it
                })
                MaidModuleId.SYSTEM_CLEANER -> st.copy(systemFindings = st.systemFindings.map { it.copy(isSelected = selected) })
                MaidModuleId.SQLITE_VACUUM -> st.copy(sqliteFindings = st.sqliteFindings.map {
                    if (it.isLockedOrActive) it.copy(isSelected = false) else it.copy(isSelected = selected)
                })
                MaidModuleId.SWIPER -> st
            }
        }
    }

    fun excludeItemAndRemove(kind: MaidExclusionKind, value: String) {
        viewModelScope.launch {
            configRepository.addExclusion(kind, value)
            localState.update { st ->
                st.copy(
                    corpseFindings = st.corpseFindings.filterNot {
                        (kind == MaidExclusionKind.PACKAGE_NAME && it.attributedPackage.equals(value, ignoreCase = true)) ||
                            (kind == MaidExclusionKind.PATH_PREFIX && it.path.startsWith(value, ignoreCase = true))
                    },
                    appCacheFindings = st.appCacheFindings.filterNot {
                        kind == MaidExclusionKind.PACKAGE_NAME && it.packageName.equals(value, ignoreCase = true)
                    },
                    systemFindings = st.systemFindings.filterNot {
                        kind == MaidExclusionKind.PATH_PREFIX && it.path.startsWith(value, ignoreCase = true)
                    },
                    sqliteFindings = st.sqliteFindings.filterNot {
                        kind == MaidExclusionKind.PATH_PREFIX && it.path.startsWith(value, ignoreCase = true)
                    },
                    snackbarMessage = UiText.StringResource(R.string.system_maid_exclusion_added, value)
                )
            }
        }
    }

    fun addExclusion(kind: MaidExclusionKind, value: String) {
        viewModelScope.launch { configRepository.addExclusion(kind, value) }
    }

    fun removeExclusion(id: String) {
        viewModelScope.launch { configRepository.removeExclusion(id) }
    }

    fun setBuiltInRuleEnabled(ruleId: BuiltInCleanerRuleId, enabled: Boolean) {
        viewModelScope.launch { configRepository.setBuiltInRuleEnabled(ruleId, enabled) }
    }

    fun upsertCustomRule(rule: CustomCleanerRule) {
        viewModelScope.launch { configRepository.upsertCustomRule(rule) }
    }

    fun deleteCustomRule(ruleId: String) {
        viewModelScope.launch { configRepository.deleteCustomRule(ruleId) }
    }

    fun addCustomSqliteFolder(path: String) {
        viewModelScope.launch { configRepository.addCustomSqliteFolder(path) }
    }

    fun removeCustomSqliteFolder(path: String) {
        viewModelScope.launch { configRepository.removeCustomSqliteFolder(path) }
    }

    fun setIncludeRootSqliteDatabases(enabled: Boolean) {
        viewModelScope.launch { configRepository.setIncludeRootSqliteDatabases(enabled) }
    }

    fun saveSchedule(schedule: MaidScheduleConfig) {
        viewModelScope.launch {
            configRepository.updateSchedule(schedule)
            val s = settingsPreferences.settingsState.value
            SystemMaidWorkScheduler.syncSchedule(
                context = appContext,
                schedule = schedule,
                isFeatureVisible = s.isFeatureVisible(AppFeature.FILE_EXPLORER) && s.isFeatureVisible(AppFeature.SYSTEM_MAID)
            )
            localState.update {
                it.copy(
                    showScheduleSheet = false,
                    snackbarMessage = UiText.StringResource(R.string.system_maid_sched_saved)
                )
            }
        }
    }

    fun runScheduledMaintenanceNow() {
        SystemMaidWorkScheduler.runNowOnce(appContext)
        localState.update {
            it.copy(
                showScheduleSheet = false,
                snackbarMessage = UiText.StringResource(R.string.system_maid_sched_started_now)
            )
        }
    }

    fun cleanSelectedForModule(module: MaidModuleId) {
        if (localState.value.isCleaning) return
        viewModelScope.launch {
            val jobId = "maid_${module.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"
            val label = appContext.getString(
                when (module) {
                    MaidModuleId.CORPSE_FINDER -> R.string.system_maid_mod_corpse_title
                    MaidModuleId.APP_CLEANER -> R.string.system_maid_mod_appcache_title
                    MaidModuleId.SYSTEM_CLEANER -> R.string.system_maid_mod_sysfilter_title
                    MaidModuleId.SQLITE_VACUUM -> R.string.system_maid_mod_sqlite_title
                    MaidModuleId.SWIPER -> R.string.system_maid_mod_swiper_title
                }
            )
            editConversionRegistry.register(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.SYSTEM_MAID,
                    rootLabel = label,
                    activePath = appContext.getString(R.string.system_maid_status_cleaning),
                    state = EditConversionJobState.RUNNING,
                    percent = 15,
                    unitsDone = 0,
                    unitsTotal = 1
                ),
                object : EditConversionJobActions {
                    override fun pause() {}
                    override fun resume() {}
                    override fun cancel() {}
                    override fun retry() {}
                }
            )
            localState.update { it.copy(isCleaning = true, reviewSheetModule = null) }
            val protectedCtx = buildProtectedContext()
            val thumbStore = thumbDbStoreProvider()

            val resultMsg: UiText = runCatching {
                when (module) {
                    MaidModuleId.CORPSE_FINDER -> {
                        val targets = localState.value.corpseFindings.filter { it.isSelected }
                        val sum = corpseFinderScanner.cleanSelected(targets, protectedCtx, thumbStore)
                        val deletedSet = sum.deletedPaths.toSet()
                        localState.update { st ->
                            st.copy(corpseFindings = st.corpseFindings.filterNot { it.path in deletedSet })
                        }
                        if (sum.deletedCount > 0) mediaStoreRepository?.refresh()
                        UiText.StringResource(
                            R.string.system_maid_clean_result,
                            sum.deletedCount,
                            Formatter.formatShortFileSize(appContext, sum.reclaimedBytes)
                        )
                    }
                    MaidModuleId.APP_CLEANER -> {
                        val targets = localState.value.appCacheFindings.filter { it.isSelected }
                        val sum = appCacheCleanerEngine.cleanSelected(targets, protectedCtx, thumbStore)
                        val deletedSet = sum.deletedPaths.toSet()
                        localState.update { st ->
                            st.copy(appCacheFindings = st.appCacheFindings.filterNot { f ->
                                f.accessibleCachePaths.isNotEmpty() && f.accessibleCachePaths.all { it in deletedSet }
                            })
                        }
                        if (sum.deletedCount > 0) mediaStoreRepository?.refresh()
                        UiText.StringResource(
                            R.string.system_maid_clean_result,
                            sum.deletedCount,
                            Formatter.formatShortFileSize(appContext, sum.reclaimedBytes)
                        )
                    }
                    MaidModuleId.SYSTEM_CLEANER -> {
                        val targets = localState.value.systemFindings.filter { it.isSelected }
                        val sum = systemFilterCleanerEngine.cleanSelected(targets, protectedCtx, thumbStore)
                        val deletedSet = sum.deletedPaths.toSet()
                        localState.update { st ->
                            st.copy(systemFindings = st.systemFindings.filterNot { it.path in deletedSet })
                        }
                        if (sum.deletedCount > 0) mediaStoreRepository?.refresh()
                        UiText.StringResource(
                            R.string.system_maid_clean_result,
                            sum.deletedCount,
                            Formatter.formatShortFileSize(appContext, sum.reclaimedBytes)
                        )
                    }
                    MaidModuleId.SQLITE_VACUUM -> {
                        val targets = localState.value.sqliteFindings.filter { it.isSelected && !it.isLockedOrActive }
                        val outcomes = sqliteVacuumOptimizer.vacuumSelected(targets, protectedCtx)
                        val okCount = outcomes.count { it.succeeded }
                        val freed = outcomes.sumOf { it.reclaimedBytes }
                        val updatedMap = outcomes.associateBy { it.path }
                        localState.update { st ->
                            st.copy(sqliteFindings = st.sqliteFindings.map { f ->
                                val out = updatedMap[f.path]
                                if (out != null && out.succeeded) {
                                    f.copy(sizeBytes = out.afterBytes, freelistCount = 0L, reclaimableBytes = 0L, isSelected = false)
                                } else f
                            })
                        }
                        UiText.StringResource(
                            R.string.system_maid_vacuum_result,
                            okCount,
                            Formatter.formatShortFileSize(appContext, freed)
                        )
                    }
                    MaidModuleId.SWIPER -> UiText.DynamicString("")
                }
            }.getOrElse { err -> UserFriendlyErrorMapper.map(err) }

            val detail = when (resultMsg) {
                is UiText.StringResource -> appContext.getString(resultMsg.id, *resultMsg.args)
                is UiText.DynamicString -> resultMsg.value
                is UiText.PluralResource -> appContext.resources.getQuantityString(resultMsg.id, resultMsg.count, *resultMsg.args)
            }
            editConversionRegistry.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.SYSTEM_MAID,
                    rootLabel = label,
                    activePath = detail,
                    state = EditConversionJobState.COMPLETED,
                    percent = 100,
                    unitsDone = 1,
                    unitsTotal = 1
                )
            )
            localState.update { it.copy(isCleaning = false, snackbarMessage = resultMsg) }
            refreshForecastAndUsageAccess()
        }
    }

    fun clearMessage() {
        localState.update { it.copy(snackbarMessage = null) }
    }

    private fun queryInstalledVersionCodes(): Map<String, Long> = runCatching {
        val pm = appContext.packageManager
        val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }
        list.associate { it.packageName to it.longVersionCode }
    }.getOrDefault(emptyMap())

    companion object {
        fun factory(
            context: Context,
            configRepository: SystemMaidConfigRepository,
            corpseFinderScanner: CorpseFinderScanner,
            appCacheCleanerEngine: AppCacheCleanerEngine,
            systemFilterCleanerEngine: SystemFilterCleanerEngine,
            sqliteVacuumOptimizer: SqliteVacuumOptimizer,
            storageSnapshotDao: StorageSnapshotDao,
            mountRegistry: MountRegistry,
            settingsPreferences: AppSettingsPreferences,
            editConversionRegistry: UnifiedEditConversionRegistry,
            mediaStoreRepository: MediaStoreRepository?,
            thumbDbStoreProvider: () -> MirroredThumbDbStore?
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SystemMaidViewModel(
                    appContext = context.applicationContext,
                    configRepository = configRepository,
                    corpseFinderScanner = corpseFinderScanner,
                    appCacheCleanerEngine = appCacheCleanerEngine,
                    systemFilterCleanerEngine = systemFilterCleanerEngine,
                    sqliteVacuumOptimizer = sqliteVacuumOptimizer,
                    storageSnapshotDao = storageSnapshotDao,
                    mountRegistry = mountRegistry,
                    settingsPreferences = settingsPreferences,
                    editConversionRegistry = editConversionRegistry,
                    mediaStoreRepository = mediaStoreRepository,
                    thumbDbStoreProvider = thumbDbStoreProvider
                ) as T
        }
    }
}
