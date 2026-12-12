package com.danielsapps.suite1337.ui.remote.sync

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichSyncStorageProvider
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTopologySnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.sync.FolderSyncEngine
import com.danielsapps.suite1337.core.remote.sync.FolderSyncMode
import com.danielsapps.suite1337.core.remote.sync.FolderSyncPlan
import com.danielsapps.suite1337.core.remote.sync.FolderSyncProgress
import com.danielsapps.suite1337.core.remote.sync.FolderSyncWorkScheduler
import com.danielsapps.suite1337.core.remote.sync.HiddenDotfileSyncRule
import com.danielsapps.suite1337.core.remote.sync.LocalSyncDirectFileOps
import com.danielsapps.suite1337.core.remote.sync.MultiFolderLayoutMode
import com.danielsapps.suite1337.core.remote.sync.NomediaSyncRule
import com.danielsapps.suite1337.core.remote.sync.PrivacyVaultContext
import com.danielsapps.suite1337.core.remote.sync.SyncConflictPolicy
import com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra
import com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionState
import com.danielsapps.suite1337.core.remote.sync.SyncPathFilterEngine
import com.danielsapps.suite1337.core.remote.sync.SyncPrivacyVaultGuard
import com.danielsapps.suite1337.core.remote.sync.SyncProfile
import com.danielsapps.suite1337.core.remote.sync.toDomain
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.FolderSyncDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

data class RemoteSyncTargetOption(
    val providerId: String,
    val serviceId: RemoteServiceId?,
    val displayName: String,
    val isConfigured: Boolean,
    val connectionState: TwoTierConnectionState?,
    val supportsTier1: Boolean
)

data class FolderBrowserEntry(
    val name: String,
    val fullPath: String
)

data class FolderPickerBrowserState(
    val isLoading: Boolean = false,
    val currentPath: String = "/",
    val entries: List<FolderBrowserEntry> = emptyList(),
    val errorMessage: UiText? = null
)

data class SyncProfileWizardDraft(
    val isEditing: Boolean = false,
    val profileId: String = UUID.randomUUID().toString(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val name: String = "",
    val isEnabled: Boolean = true,
    val localMountId: String = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
    val localPath: String = "",
    val sourceFolderUris: List<String> = emptyList(),
    val excludedSubfolders: List<String> = emptyList(),
    val multiFolderLayoutMode: MultiFolderLayoutMode = MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE,
    val remoteProviderId: String = "",
    val remotePath: String = "/",
    val syncMode: FolderSyncMode = FolderSyncMode.TWO_WAY,
    val conflictPolicy: SyncConflictPolicy = SyncConflictPolicy.KEEP_BOTH,
    val useHashVerification: Boolean = true,
    val ignoreDuplicateHashFiles: Boolean = true,
    val sameNameDifferentHashPolicy: com.danielsapps.suite1337.core.remote.sync.SameNameDifferentHashPolicy =
        com.danielsapps.suite1337.core.remote.sync.SameNameDifferentHashPolicy.ASK_ON_MANUAL_RENAME_BACKGROUND,
    val includeGlobsText: String = "",
    val excludeGlobsText: String = "",
    val includeRegex: String = "",
    val excludeRegex: String = "",
    val minSizeKbText: String = "",
    val maxSizeKbText: String = "",
    val hiddenDotfileRule: HiddenDotfileSyncRule = HiddenDotfileSyncRule.EXCLUDE_DOTFILES,
    val nomediaRule: NomediaSyncRule = NomediaSyncRule.EXCLUDE_NOMEDIA_FOLDERS,
    val authorizeProtectedVaultFolders: Boolean = false,
    val useRecycleBinForLocalDeletes: Boolean = true,
    val circuitBreakerEnabled: Boolean = true,
    val circuitBreakerMaxDeletePercent: Int = SyncProfile.DEFAULT_CIRCUIT_BREAKER_PERCENT,
    val circuitBreakerMaxDeleteCount: Int = SyncProfile.DEFAULT_CIRCUIT_BREAKER_COUNT,
    val scheduleIntervalMinutes: Int = 0,
    val allowMobileData: Boolean = false,
    val tier1LanOnly: Boolean = false,
    val requiresCharging: Boolean = false,
    val requiresBatteryNotLow: Boolean = true,
    val validationError: UiText? = null
)

data class PendingHashConflictPrompt(
    val profile: SyncProfile,
    val candidates: List<com.danielsapps.suite1337.core.remote.sync.SyncHashConflictCandidate>,
    val forceCellularOverride: Boolean = false,
    val approveCircuitBreakerOnce: Boolean = false
)

data class FolderSyncUiState(
    val profiles: List<SyncProfile> = emptyList(),
    val ledgerCounts: Map<String, Int> = emptyMap(),
    val localMounts: List<ExplorerMount> = emptyList(),
    val remoteTargets: List<RemoteSyncTargetOption> = emptyList(),
    val networkTopology: NetworkTopologySnapshot = NetworkTopologySnapshot(),
    val activeProgress: FolderSyncProgress? = null,
    val activeWorkerProfileIds: Set<String> = emptySet(),
    val dryRunPlan: FolderSyncPlan? = null,
    val pendingHashConflicts: PendingHashConflictPrompt? = null,
    val isComputingDryRun: Boolean = false,
    val wizardDraft: SyncProfileWizardDraft? = null,
    val localBrowser: FolderPickerBrowserState = FolderPickerBrowserState(),
    val remoteBrowser: FolderPickerBrowserState = FolderPickerBrowserState(),
    val settings: AppSettings = AppSettings(),
    val isPrivacyUnlocked: Boolean = true
)

class FolderSyncViewModel(
    private val appContext: Context,
    private val folderSyncDao: FolderSyncDao,
    private val folderSyncEngine: FolderSyncEngine,
    private val providerRegistry: SyncStorageProviderRegistry,
    private val mountRegistry: MountRegistry,
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val networkChangeMonitor: NetworkChangeMonitor,
    private val settingsPreferences: AppSettingsPreferences,
    private val privacyLockManager: PrivacyLockManager,
    private val blockedAppPrivatePaths: Set<String>
) : ViewModel() {

    private val _events = MutableSharedFlow<UiText>(extraBufferCapacity = 16)
    val events: SharedFlow<UiText> = _events.asSharedFlow()

    private val dryRunPlanFlow = MutableStateFlow<FolderSyncPlan?>(null)
    private val pendingHashConflictsFlow = MutableStateFlow<PendingHashConflictPrompt?>(null)
    private val isComputingDryRunFlow = MutableStateFlow(false)
    private val wizardDraftFlow = MutableStateFlow<SyncProfileWizardDraft?>(null)
    private val localBrowserFlow = MutableStateFlow(FolderPickerBrowserState())
    private val remoteBrowserFlow = MutableStateFlow(FolderPickerBrowserState())

    private val activeWorkerProfileIdsFlow: Flow<Set<String>> = runCatching {
        WorkManager.getInstance(appContext)
            .getWorkInfosByTagFlow(FolderSyncWorkScheduler.TAG_FOLDER_SYNC)
            .map { infos ->
                infos.filter { info ->
                    info.state == WorkInfo.State.RUNNING ||
                        (info.state == WorkInfo.State.ENQUEUED &&
                            (FolderSyncWorkScheduler.TAG_IMMEDIATE_SYNC in info.tags || info.runAttemptCount > 0))
                }.mapNotNull { info ->
                    info.progress.getString(FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_ID)
                        ?.takeIf { it.isNotBlank() }
                        ?: info.tags.firstOrNull { it.startsWith(FolderSyncWorkScheduler.TAG_PROFILE_PREFIX) }
                            ?.removePrefix(FolderSyncWorkScheduler.TAG_PROFILE_PREFIX)
                }.toSet()
            }
    }.getOrElse { flowOf(emptySet()) }

    private val remoteTargetsFlow: Flow<List<RemoteSyncTargetOption>> = combine(
        serverConfigRepository.configsFlow,
        endpointResolver.statesFlow,
        settingsPreferences.settingsFlow,
        mountRegistry.mounts
    ) { configs, endpoints, settings, mounts ->
        buildRemoteTargetOptions(configs, endpoints, settings, mounts)
    }

    private val localMountsFlow: Flow<List<ExplorerMount>> = mountRegistry.mounts.map { mounts ->
        mounts.filter {
            (it.providerType.isLocal || it.providerType == ExplorerProviderType.CRYPTOMATOR) &&
                it.providerType != ExplorerProviderType.ARCHIVE &&
                it.isGrantValid
        }
    }

    val uiState: StateFlow<FolderSyncUiState> = combine(
        folderSyncDao.observeProfiles().map { list -> list.map { it.toDomain() } },
        folderSyncDao.observeLedgerCounts().map { rows -> rows.associate { it.profileId to it.entryCount } },
        localMountsFlow,
        remoteTargetsFlow,
        networkChangeMonitor.topologyFlow,
        folderSyncEngine.activeProgressFlow,
        activeWorkerProfileIdsFlow,
        dryRunPlanFlow,
        isComputingDryRunFlow,
        wizardDraftFlow,
        localBrowserFlow,
        remoteBrowserFlow,
        settingsPreferences.settingsFlow,
        privacyLockManager.isUnlocked,
        pendingHashConflictsFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val settings = values[12] as AppSettings
        val unlocked = values[13] as Boolean
        FolderSyncUiState(
            profiles = values[0] as List<SyncProfile>,
            ledgerCounts = values[1] as Map<String, Int>,
            localMounts = values[2] as List<ExplorerMount>,
            remoteTargets = values[3] as List<RemoteSyncTargetOption>,
            networkTopology = values[4] as NetworkTopologySnapshot,
            activeProgress = values[5] as FolderSyncProgress?,
            activeWorkerProfileIds = values[6] as Set<String>,
            dryRunPlan = values[7] as FolderSyncPlan?,
            pendingHashConflicts = values[14] as PendingHashConflictPrompt?,
            isComputingDryRun = values[8] as Boolean,
            wizardDraft = values[9] as SyncProfileWizardDraft?,
            localBrowser = values[10] as FolderPickerBrowserState,
            remoteBrowser = values[11] as FolderPickerBrowserState,
            settings = settings,
            isPrivacyUnlocked = !settings.requirePrivacyAuth || unlocked
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FolderSyncUiState()
    )

    private fun buildRemoteTargetOptions(
        configs: Map<RemoteServiceId, RemoteServiceConfig>,
        endpoints: Map<RemoteServiceId, EndpointResolutionSnapshot>,
        settings: AppSettings,
        mounts: List<ExplorerMount>
    ): List<RemoteSyncTargetOption> {
        val unlockedVaultMountIds = mounts
            .filter { it.providerType == ExplorerProviderType.CRYPTOMATOR && it.isGrantValid }
            .mapTo(HashSet()) { it.mountId }
        return providerRegistry.allProviders()
            .mapNotNull { provider ->
                if (provider.providerId in unlockedVaultMountIds) {
                    if (!settings.isFeatureVisible(com.danielsapps.suite1337.core.settings.AppFeature.CRYPTOMATOR_VAULTS)) {
                        return@mapNotNull null
                    }
                    val svc = provider.remoteServiceId
                    return@mapNotNull RemoteSyncTargetOption(
                        providerId = provider.providerId,
                        serviceId = svc,
                        displayName = "${provider.displayName} (Cryptomator)",
                        isConfigured = true,
                        connectionState = svc?.let { endpoints[it]?.state },
                        supportsTier1 = svc?.supportsTwoTier == true
                    )
                }
                val svc = provider.remoteServiceId ?: return@mapNotNull null
                val cfg = configs[svc] ?: return@mapNotNull null
                if (!cfg.isActivelyConfigured(settings)) return@mapNotNull null
                RemoteSyncTargetOption(
                    providerId = provider.providerId,
                    serviceId = svc,
                    displayName = cfg.displayLabel.takeIf { it.isNotBlank() } ?: svc.displayName,
                    isConfigured = true,
                    connectionState = endpoints[svc]?.state,
                    supportsTier1 = svc.supportsTwoTier
                )
            }
            .sortedBy { it.displayName }
    }

    fun openCreateWizard() {
        val mounts = uiState.value.localMounts
        val defaultMount = mounts.firstOrNull { it.mountId == MountRegistry.PRIMARY_LOCAL_MOUNT_ID }
            ?: mounts.firstOrNull()
        val defaultLocalPath = if (defaultMount != null) {
            if (defaultMount.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                val camera = File(defaultMount.rootPath, "DCIM/Camera")
                if (camera.exists()) camera.absolutePath else defaultMount.rootPath
            } else {
                defaultMount.rootPath
            }
        } else {
            Environment.getExternalStorageDirectory().absolutePath
        }
        val defaultProvider = uiState.value.remoteTargets.firstOrNull()
        val defaultSettings = settingsPreferences.settingsState.value
        val defaultConflictPolicy = SyncConflictPolicy.entries.firstOrNull {
            it.name.equals(defaultSettings.defaultSyncConflictPolicy, ignoreCase = true)
        } ?: SyncConflictPolicy.KEEP_BOTH
        val defaultHashPolicy = com.danielsapps.suite1337.core.remote.sync.SameNameDifferentHashPolicy
            .fromStored(defaultSettings.defaultSameNameDifferentHashPolicy)
        val draft = SyncProfileWizardDraft(
            isEditing = false,
            localMountId = defaultMount?.mountId ?: MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
            localPath = defaultLocalPath,
            sourceFolderUris = if (defaultLocalPath.isNotBlank()) listOf(defaultLocalPath) else emptyList(),
            excludedSubfolders = emptyList(),
            multiFolderLayoutMode = MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE,
            remoteProviderId = defaultProvider?.providerId.orEmpty(),
            conflictPolicy = defaultConflictPolicy,
            useHashVerification = defaultSettings.defaultSyncUseHashVerification,
            ignoreDuplicateHashFiles = defaultSettings.defaultSyncIgnoreDuplicateHashFiles,
            sameNameDifferentHashPolicy = defaultHashPolicy,
            remotePath = if (defaultProvider?.serviceId == RemoteServiceId.IMMICH) {
                "${ImmichSyncStorageProvider.ALBUMS_ROOT_PATH}/Camera"
            } else {
                "/"
            }
        )
        wizardDraftFlow.value = draft
        localBrowserFlow.value = FolderPickerBrowserState(currentPath = draft.localPath)
        remoteBrowserFlow.value = FolderPickerBrowserState(currentPath = draft.remotePath)
    }

    fun openEditWizard(profile: SyncProfile) {
        val resolvedRoots = profile.effectiveSourceRoots
        val draft = SyncProfileWizardDraft(
            isEditing = true,
            profileId = profile.profileId,
            createdAtMs = profile.createdAtMs,
            name = profile.name,
            isEnabled = profile.isEnabled,
            localMountId = profile.localMountId,
            localPath = resolvedRoots.firstOrNull() ?: profile.localPath,
            sourceFolderUris = resolvedRoots,
            excludedSubfolders = profile.excludedSubfolders,
            multiFolderLayoutMode = profile.multiFolderLayoutMode,
            remoteProviderId = profile.remoteProviderId,
            remotePath = profile.normalizedRemotePath,
            syncMode = profile.syncMode,
            conflictPolicy = profile.conflictPolicy,
            useHashVerification = profile.useHashVerification,
            ignoreDuplicateHashFiles = profile.ignoreDuplicateHashFiles,
            sameNameDifferentHashPolicy = profile.sameNameDifferentHashPolicy,
            includeGlobsText = profile.includeGlobs.joinToString("\n"),
            excludeGlobsText = profile.excludeGlobs.joinToString("\n"),
            includeRegex = profile.includeRegex,
            excludeRegex = profile.excludeRegex,
            minSizeKbText = if (profile.minSizeBytes > 0L) (profile.minSizeBytes / 1024L).toString() else "",
            maxSizeKbText = if (profile.maxSizeBytes > 0L) (profile.maxSizeBytes / 1024L).toString() else "",
            hiddenDotfileRule = profile.hiddenDotfileRule,
            nomediaRule = profile.nomediaRule,
            authorizeProtectedVaultFolders = profile.authorizeProtectedVaultFolders,
            useRecycleBinForLocalDeletes = profile.useRecycleBinForLocalDeletes,
            circuitBreakerEnabled = profile.circuitBreakerEnabled,
            circuitBreakerMaxDeletePercent = profile.circuitBreakerMaxDeletePercent,
            circuitBreakerMaxDeleteCount = profile.circuitBreakerMaxDeleteCount,
            scheduleIntervalMinutes = profile.scheduleIntervalMinutes,
            allowMobileData = profile.allowMobileData,
            tier1LanOnly = profile.tier1LanOnly,
            requiresCharging = profile.requiresCharging,
            requiresBatteryNotLow = profile.requiresBatteryNotLow
        )
        wizardDraftFlow.value = draft
        localBrowserFlow.value = FolderPickerBrowserState(currentPath = draft.localPath)
        remoteBrowserFlow.value = FolderPickerBrowserState(currentPath = draft.remotePath)
    }

    fun dismissWizard() {
        wizardDraftFlow.value = null
    }

    fun updateWizardDraft(transform: (SyncProfileWizardDraft) -> SyncProfileWizardDraft) {
        val current = wizardDraftFlow.value ?: return
        wizardDraftFlow.value = transform(current).copy(validationError = null)
    }

    fun saveWizardDraft() = viewModelScope.launch {
        val draft = wizardDraftFlow.value ?: return@launch
        val effectiveRoots = SyncFolderSelectionAlgebra.resolveRoots(draft.sourceFolderUris, draft.localPath)
        val cleanLocal = effectiveRoots.firstOrNull()?.trim().orEmpty()
        if (cleanLocal.isEmpty()) {
            wizardDraftFlow.value = draft.copy(validationError = UiText.StringResource(R.string.sync_vm_err_pick_local))
            return@launch
        }
        val coalescedExclusions = SyncFolderSelectionAlgebra.coalesceExclusions(effectiveRoots, draft.excludedSubfolders)
        if (draft.remoteProviderId.isBlank() ||
            uiState.value.remoteTargets.none { it.providerId == draft.remoteProviderId }
        ) {
            wizardDraftFlow.value = draft.copy(
                validationError = UiText.StringResource(R.string.sync_vm_err_pick_remote)
            )
            return@launch
        }
        val includeGlobsErr = SyncPathFilterEngine.validateGlobSyntax(draft.includeGlobsText)
        if (includeGlobsErr != null) {
            wizardDraftFlow.value = draft.copy(validationError = UiText.DynamicString(includeGlobsErr))
            return@launch
        }
        val excludeGlobsErr = SyncPathFilterEngine.validateGlobSyntax(draft.excludeGlobsText)
        if (excludeGlobsErr != null) {
            wizardDraftFlow.value = draft.copy(validationError = UiText.DynamicString(excludeGlobsErr))
            return@launch
        }
        val includeRegexErr = SyncPathFilterEngine.validateRegexPattern(draft.includeRegex)
        if (includeRegexErr != null) {
            wizardDraftFlow.value = draft.copy(
                validationError = UiText.StringResource(R.string.sync_vm_err_include_regex, includeRegexErr)
            )
            return@launch
        }
        val excludeRegexErr = SyncPathFilterEngine.validateRegexPattern(draft.excludeRegex)
        if (excludeRegexErr != null) {
            wizardDraftFlow.value = draft.copy(
                validationError = UiText.StringResource(R.string.sync_vm_err_exclude_regex, excludeRegexErr)
            )
            return@launch
        }

        val minBytes = (draft.minSizeKbText.trim().toLongOrNull() ?: 0L).coerceAtLeast(0L) * 1024L
        val maxBytes = (draft.maxSizeKbText.trim().toLongOrNull() ?: 0L).coerceAtLeast(0L) * 1024L
        if (minBytes > 0L && maxBytes > 0L && minBytes > maxBytes) {
            wizardDraftFlow.value = draft.copy(validationError = UiText.StringResource(R.string.sync_vm_err_size_bounds))
            return@launch
        }

        val localFolderLabel = if (effectiveRoots.size > 1) {
            "${File(cleanLocal).name.ifBlank { cleanLocal }} +${effectiveRoots.size - 1}"
        } else {
            File(cleanLocal).name.ifBlank { appContext.getString(R.string.sync_vm_folder_fallback) }
        }
        val remoteLabel = uiState.value.remoteTargets
            .firstOrNull { it.providerId == draft.remoteProviderId }
            ?.displayName ?: draft.remoteProviderId
        val resolvedName = draft.name.trim().ifBlank { "$localFolderLabel ↔ $remoteLabel" }

        val existing = folderSyncDao.getProfileById(draft.profileId)?.toDomain()
        val now = System.currentTimeMillis()
        val profile = SyncProfile(
            profileId = draft.profileId,
            name = resolvedName,
            isEnabled = draft.isEnabled,
            localMountId = draft.localMountId,
            localPath = cleanLocal,
            remoteProviderId = draft.remoteProviderId,
            remoteServiceId = providerRegistry.getById(draft.remoteProviderId)?.remoteServiceId
                ?: RemoteServiceId.fromId(draft.remoteProviderId),
            remotePath = draft.remotePath,
            syncMode = draft.syncMode,
            conflictPolicy = draft.conflictPolicy,
            useHashVerification = draft.useHashVerification,
            ignoreDuplicateHashFiles = draft.ignoreDuplicateHashFiles,
            sameNameDifferentHashPolicy = draft.sameNameDifferentHashPolicy,
            includeGlobs = SyncProfile.parseGlobList(draft.includeGlobsText),
            excludeGlobs = SyncProfile.parseGlobList(draft.excludeGlobsText),
            includeRegex = draft.includeRegex.trim(),
            excludeRegex = draft.excludeRegex.trim(),
            minSizeBytes = minBytes,
            maxSizeBytes = maxBytes,
            hiddenDotfileRule = draft.hiddenDotfileRule,
            nomediaRule = draft.nomediaRule,
            authorizeProtectedVaultFolders = draft.authorizeProtectedVaultFolders,
            useRecycleBinForLocalDeletes = draft.useRecycleBinForLocalDeletes,
            circuitBreakerEnabled = draft.circuitBreakerEnabled,
            circuitBreakerMaxDeletePercent = draft.circuitBreakerMaxDeletePercent.coerceIn(1, 100),
            circuitBreakerMaxDeleteCount = draft.circuitBreakerMaxDeleteCount.coerceAtLeast(1),
            scheduleIntervalMinutes = draft.scheduleIntervalMinutes,
            allowMobileData = draft.allowMobileData,
            tier1LanOnly = draft.tier1LanOnly,
            requiresCharging = draft.requiresCharging,
            requiresBatteryNotLow = draft.requiresBatteryNotLow,
            lastSyncAtMs = existing?.lastSyncAtMs ?: 0L,
            lastSyncStatus = existing?.lastSyncStatus ?: com.danielsapps.suite1337.core.remote.sync.FolderSyncRunStatus.IDLE,
            lastSyncSummary = existing?.lastSyncSummary.orEmpty(),
            lastUploadedCount = existing?.lastUploadedCount ?: 0,
            lastDownloadedCount = existing?.lastDownloadedCount ?: 0,
            lastDeletedCount = existing?.lastDeletedCount ?: 0,
            lastConflictCount = existing?.lastConflictCount ?: 0,
            createdAtMs = draft.createdAtMs,
            updatedAtMs = now,
            sourceFolderUris = effectiveRoots,
            excludedSubfolders = coalescedExclusions,
            multiFolderLayoutMode = draft.multiFolderLayoutMode
        )

        val rootError = SyncPrivacyVaultGuard(com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard())
            .evaluateProfileRoot(profile, currentVaultContext())
        if (rootError != null) {
            wizardDraftFlow.value = draft.copy(validationError = UiText.DynamicString(rootError))
            return@launch
        }

        folderSyncDao.upsertProfile(profile.toEntity())
        val settings = settingsPreferences.awaitLoadedSettings()
        FolderSyncWorkScheduler.syncProfilePeriodicWork(
            context = appContext,
            profile = profile,
            globalAllowMobileData = settings.allowMobileDataTransfers
        )
        wizardDraftFlow.value = null
        _events.tryEmit(UiText.StringResource(R.string.sync_vm_saved_profile, profile.name))
    }

    fun browseLocalFolder(mountId: String, path: String) = viewModelScope.launch {
        localBrowserFlow.value = localBrowserFlow.value.copy(isLoading = true, errorMessage = null)
        runCatching {
            withContext(Dispatchers.IO) {
                val fs = mountRegistry.getFileSystem(mountId)
                    ?: throw IllegalStateException("Storage mount '$mountId' is unavailable.")
                val normPath = ExplorerPathUtils.normalizePath(path.ifBlank { fs.rootPath })
                val children = fs.listDirectory(normPath, includeHidden = true)
                    .filter { it.isDirectory }
                    .sortedBy { it.name.lowercase(Locale.US) }
                    .map { FolderBrowserEntry(name = it.name, fullPath = it.path) }
                normPath to children
            }
        }.onSuccess { (resolvedPath, children) ->
            localBrowserFlow.value = FolderPickerBrowserState(
                isLoading = false,
                currentPath = resolvedPath,
                entries = children
            )
            updateWizardDraft {
                it.copy(
                    localMountId = mountId,
                    localPath = resolvedPath,
                    sourceFolderUris = if (it.sourceFolderUris.size <= 1) listOf(resolvedPath) else it.sourceFolderUris
                )
            }
        }.onFailure { err ->
            localBrowserFlow.value = localBrowserFlow.value.copy(
                isLoading = false,
                errorMessage = UserFriendlyErrorMapper.map(err)
            )
        }
    }

    fun mountNewSafTree(treeUri: Uri) = viewModelScope.launch {
        mountRegistry.mountSafTree(treeUri)
            .onSuccess { mount ->
                browseLocalFolder(mount.mountId, mount.rootPath)
                _events.tryEmit(UiText.StringResource(R.string.sync_vm_mounted_folder, mount.displayName))
            }
            .onFailure { err ->
                _events.tryEmit(UserFriendlyErrorMapper.map(err))
            }
    }

    fun browseRemoteFolder(providerId: String, path: String) = viewModelScope.launch {
        remoteBrowserFlow.value = remoteBrowserFlow.value.copy(isLoading = true, errorMessage = null)
        runCatching {
            withContext(Dispatchers.IO) {
                val provider = providerRegistry.getById(providerId)
                    ?: throw IllegalStateException("Provider '$providerId' unavailable.")
                val normPath = ExplorerPathUtils.normalizeVirtualPath(path.ifBlank { "/" })
                val page = provider.listChangesOrChildren(
                    SyncListingRequest(
                        parentPathOrId = normPath,
                        pageSize = 200,
                        includeHidden = false,
                        recursive = false
                    )
                )
                val folders = page.items
                    .filter { it.isFolder }
                    .sortedBy { it.name.lowercase(Locale.US) }
                    .map { FolderBrowserEntry(name = it.name, fullPath = it.path) }
                normPath to folders
            }
        }.onSuccess { (resolvedPath, folders) ->
            remoteBrowserFlow.value = FolderPickerBrowserState(
                isLoading = false,
                currentPath = resolvedPath,
                entries = folders
            )
            updateWizardDraft { it.copy(remoteProviderId = providerId, remotePath = resolvedPath) }
        }.onFailure { err ->
            remoteBrowserFlow.value = remoteBrowserFlow.value.copy(
                isLoading = false,
                errorMessage = UserFriendlyErrorMapper.map(err)
            )
        }
    }

    fun createRemoteSubfolder(providerId: String, parentPath: String, folderName: String) = viewModelScope.launch {
        val clean = folderName.trim()
        if (clean.isEmpty()) return@launch
        runCatching {
            withContext(Dispatchers.IO) {
                val provider = providerRegistry.getById(providerId)
                    ?: throw IllegalStateException("Provider '$providerId' unavailable.")
                provider.createRemoteFolder(parentPath.ifBlank { "/" }, clean)
            }
        }.onSuccess { created ->
            browseRemoteFolder(providerId, created.path)
            _events.tryEmit(UiText.StringResource(R.string.sync_vm_created_remote_folder, created.name))
        }.onFailure { err ->
            _events.tryEmit(UserFriendlyErrorMapper.map(err))
        }
    }

    fun updateDraftFolderSelection(selection: SyncFolderSelectionState) {
        val roots = selection.normalizedRoots
        val exclusions = selection.normalizedExclusions
        updateWizardDraft { draft ->
            draft.copy(
                localPath = roots.firstOrNull().orEmpty(),
                sourceFolderUris = roots,
                excludedSubfolders = exclusions
            )
        }
    }

    suspend fun loadChildFoldersForTree(
        mountId: String,
        folderPath: String,
        includeHidden: Boolean
    ): List<FolderBrowserEntry> = withContext(Dispatchers.IO) {
        val normPath = SyncFolderSelectionAlgebra.normalizeFolderPath(folderPath)
        val fs = mountRegistry.getFileSystem(mountId)
        val useDirect = LocalSyncDirectFileOps.shouldUseDirectFileAccess(
            providerType = fs?.providerType ?: ExplorerProviderType.LOCAL_DIRECT,
            normalizedRoot = normPath
        )
        if (useDirect) {
            val dir = File(normPath)
            val children = runCatching { dir.listFiles() }.getOrNull() ?: return@withContext emptyList()
            return@withContext children
                .filter { child ->
                    child.isDirectory &&
                        (includeHidden || !child.name.startsWith(".")) &&
                        child.canRead()
                }
                .sortedBy { it.name.lowercase(Locale.US) }
                .map { child ->
                    FolderBrowserEntry(
                        name = child.name,
                        fullPath = SyncFolderSelectionAlgebra.normalizeFolderPath(child.absolutePath)
                    )
                }
        }
        val activeFs = fs ?: return@withContext emptyList()
        runCatching {
            activeFs.listDirectory(normPath, includeHidden = includeHidden)
                .filter { it.isDirectory }
                .sortedBy { it.name.lowercase(Locale.US) }
                .map { FolderBrowserEntry(name = it.name, fullPath = it.path) }
        }.getOrDefault(emptyList())
    }

    fun removeProfileExcludedSubfolder(profile: SyncProfile, excludedPath: String) = viewModelScope.launch {
        val updatedSelection = SyncFolderSelectionAlgebra.removeExclusion(
            SyncFolderSelectionState(profile.effectiveSourceRoots, profile.excludedSubfolders),
            excludedPath
        )
        val updated = profile.copy(
            sourceFolderUris = updatedSelection.normalizedRoots,
            excludedSubfolders = updatedSelection.normalizedExclusions,
            updatedAtMs = System.currentTimeMillis()
        )
        folderSyncDao.upsertProfile(updated.toEntity())
    }

    fun toggleProfileEnabled(profile: SyncProfile, enabled: Boolean) = viewModelScope.launch {
        val updated = profile.copy(isEnabled = enabled, updatedAtMs = System.currentTimeMillis())
        folderSyncDao.upsertProfile(updated.toEntity())
        val settings = settingsPreferences.awaitLoadedSettings()
        FolderSyncWorkScheduler.syncProfilePeriodicWork(
            context = appContext,
            profile = updated,
            globalAllowMobileData = settings.allowMobileDataTransfers
        )
    }

    fun deleteProfile(profileId: String) = viewModelScope.launch {
        FolderSyncWorkScheduler.cancelProfileSync(appContext, profileId)
        folderSyncDao.deleteProfileById(profileId)
        _events.tryEmit(UiText.StringResource(R.string.sync_vm_deleted_profile))
    }

    fun resetProfileLedger(profileId: String) = viewModelScope.launch {
        folderSyncDao.clearLedgerForProfile(profileId)
        _events.tryEmit(UiText.StringResource(R.string.sync_vm_cleared_ledger))
    }

    fun runDryRun(profile: SyncProfile, openConflictSheetIfAny: Boolean = false) = viewModelScope.launch {
        isComputingDryRunFlow.value = true
        try {
            val plan = folderSyncEngine.previewDryRun(
                profile = profile,
                vaultContext = currentVaultContext(),
                isInteractiveManualRun = true
            )
            if (openConflictSheetIfAny && plan.hashConflictsRequiringPrompt.isNotEmpty()) {
                pendingHashConflictsFlow.value = PendingHashConflictPrompt(
                    profile = profile,
                    candidates = plan.hashConflictsRequiringPrompt
                )
            } else {
                dryRunPlanFlow.value = plan
            }
        } catch (t: Throwable) {
            _events.tryEmit(UserFriendlyErrorMapper.map(t))
        } finally {
            isComputingDryRunFlow.value = false
        }
    }

    fun dismissDryRun() {
        dryRunPlanFlow.value = null
    }

    fun openHashConflictSheetForPlan(plan: FolderSyncPlan) {
        if (plan.hashConflictsRequiringPrompt.isEmpty()) return
        dryRunPlanFlow.value = null
        pendingHashConflictsFlow.value = PendingHashConflictPrompt(
            profile = plan.profile,
            candidates = plan.hashConflictsRequiringPrompt,
            approveCircuitBreakerOnce = plan.circuitBreakerAlert != null
        )
    }

    fun dismissHashConflictSheet() {
        pendingHashConflictsFlow.value = null
    }

    fun confirmHashConflictChoices(
        choices: Map<String, com.danielsapps.suite1337.core.remote.sync.SameNameConflictChoice>
    ) = viewModelScope.launch {
        val pending = pendingHashConflictsFlow.value ?: return@launch
        pendingHashConflictsFlow.value = null
        com.danielsapps.suite1337.core.remote.sync.FolderSyncConflictResolutionStore
            .putResolutions(pending.profile.profileId, choices)
        enqueueImmediateSyncNow(
            profile = pending.profile,
            forceCellularOverride = pending.forceCellularOverride,
            approveCircuitBreakerOnce = pending.approveCircuitBreakerOnce
        )
    }

    fun syncNow(
        profile: SyncProfile,
        forceCellularOverride: Boolean = false,
        approveCircuitBreakerOnce: Boolean = false
    ) = viewModelScope.launch {
        dryRunPlanFlow.value = null
        if (profile.useHashVerification && profile.sameNameDifferentHashPolicy.asksOnManual) {
            isComputingDryRunFlow.value = true
            try {
                val plan = folderSyncEngine.previewDryRun(
                    profile = profile,
                    vaultContext = currentVaultContext(),
                    isInteractiveManualRun = true
                )
                if (plan.hashConflictsRequiringPrompt.isNotEmpty()) {
                    pendingHashConflictsFlow.value = PendingHashConflictPrompt(
                        profile = profile,
                        candidates = plan.hashConflictsRequiringPrompt,
                        forceCellularOverride = forceCellularOverride,
                        approveCircuitBreakerOnce = approveCircuitBreakerOnce
                    )
                    return@launch
                }
            } catch (t: Throwable) {
                _events.tryEmit(UserFriendlyErrorMapper.map(t))
                return@launch
            } finally {
                isComputingDryRunFlow.value = false
            }
        }
        enqueueImmediateSyncNow(
            profile = profile,
            forceCellularOverride = forceCellularOverride,
            approveCircuitBreakerOnce = approveCircuitBreakerOnce
        )
    }

    private suspend fun enqueueImmediateSyncNow(
        profile: SyncProfile,
        forceCellularOverride: Boolean = false,
        approveCircuitBreakerOnce: Boolean = false
    ) {
        val settings = settingsPreferences.awaitLoadedSettings()
        FolderSyncWorkScheduler.enqueueImmediateSync(
            context = appContext,
            profile = profile,
            globalAllowMobileData = settings.allowMobileDataTransfers,
            forceCellularOverride = forceCellularOverride,
            approveCircuitBreakerOnce = approveCircuitBreakerOnce
        )
        _events.tryEmit(UiText.StringResource(R.string.sync_vm_queued_single, profile.name))
    }

    fun syncAllEnabled() = viewModelScope.launch {
        val settings = settingsPreferences.awaitLoadedSettings()
        val enabled = uiState.value.profiles.filter { it.isEnabled }
        if (enabled.isEmpty()) {
            _events.tryEmit(UiText.StringResource(R.string.sync_vm_no_enabled_profiles))
            return@launch
        }
        enabled.forEach { profile ->
            FolderSyncWorkScheduler.enqueueImmediateSync(
                context = appContext,
                profile = profile,
                globalAllowMobileData = settings.allowMobileDataTransfers
            )
        }
        _events.tryEmit(UiText.PluralResource(R.plurals.sync_vm_queued_multi, enabled.size))
    }

    fun stopActiveSync(profileId: String) {
        FolderSyncWorkScheduler.cancelImmediateSync(appContext, profileId)
        _events.tryEmit(UiText.StringResource(R.string.sync_vm_stopping_checkpoint))
    }

    private fun currentVaultContext(): PrivacyVaultContext {
        val settings = settingsPreferences.settingsState.value
        return PrivacyVaultContext(
            requirePrivacyAuth = settings.requirePrivacyAuth,
            isPrivacyUnlocked = privacyLockManager.isAccessGranted(settings),
            protectedBucketIds = settings.protectedBucketIds,
            appPrivateBlockedPaths = blockedAppPrivatePaths
        )
    }

    companion object {
        fun factory(
            context: Context,
            folderSyncDao: FolderSyncDao,
            folderSyncEngine: FolderSyncEngine,
            providerRegistry: SyncStorageProviderRegistry,
            mountRegistry: MountRegistry,
            serverConfigRepository: ServerConfigRepository,
            endpointResolver: TwoTierEndpointResolver,
            networkChangeMonitor: NetworkChangeMonitor,
            settingsPreferences: AppSettingsPreferences,
            privacyLockManager: PrivacyLockManager,
            blockedAppPrivatePaths: Set<String>
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return FolderSyncViewModel(
                    appContext = context.applicationContext,
                    folderSyncDao = folderSyncDao,
                    folderSyncEngine = folderSyncEngine,
                    providerRegistry = providerRegistry,
                    mountRegistry = mountRegistry,
                    serverConfigRepository = serverConfigRepository,
                    endpointResolver = endpointResolver,
                    networkChangeMonitor = networkChangeMonitor,
                    settingsPreferences = settingsPreferences,
                    privacyLockManager = privacyLockManager,
                    blockedAppPrivatePaths = blockedAppPrivatePaths
                ) as T
            }
        }
    }
}
