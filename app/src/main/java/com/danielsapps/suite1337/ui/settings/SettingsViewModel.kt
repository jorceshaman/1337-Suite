package com.danielsapps.suite1337.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.AutoTagWorkScheduler
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.automation.ExternalAutomationManager
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.backup.SuiteBackupManager
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuStatus
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.music.stats.ListenBrainzScrobbleManager
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfApiClient
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfOfflineCacheManager
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinApiClient
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinOfflineDownloadManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeApiClient
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthLockoutState
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMusicFolder
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeOfflineCacheManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSyncEngine
import com.danielsapps.suite1337.core.remote.navidrome.OpenSubsonicCapabilities
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierDiagnosticReport
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilities
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudOcsClient
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.oauth.OAuthProviderSpec
import com.danielsapps.suite1337.core.remote.oauth.OAuthUiFlowState
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.AppThemeMode
import com.danielsapps.suite1337.core.settings.AudiobookSmartRewindMode
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.settings.ExplorerBackScrollBehavior
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.core.settings.RadioHeadsetPauseBehavior
import com.danielsapps.suite1337.core.settings.RemoteAiTierPreference
import com.danielsapps.suite1337.core.settings.SkipSilenceThresholdMode
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.StorageAnalysisReport
import com.danielsapps.suite1337.core.storage.StorageBucketId
import com.danielsapps.suite1337.core.storage.StorageCacheAnalyzer
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    internal val settingsPrefs: AppSettingsPreferences,
    private val mediaStoreRepository: MediaStoreRepository,
    private val exportDestinationManager: ExportDestinationManager? = null,
    private val storageCacheAnalyzer: StorageCacheAnalyzer? = null,
    private val localAiModelRepository: LocalAiModelRepository? = null,
    internal val appContext: Context? = null,
    internal val shizukuPrivilegeManager: ShizukuPrivilegeManager? = null,
    internal val rootPrivilegeManager: RootPrivilegeManager? = null,
    internal val serverConfigRepository: ServerConfigRepository? = null,
    internal val endpointResolver: TwoTierEndpointResolver? = null,
    private val networkChangeMonitor: NetworkChangeMonitor? = null,
    private val serviceQuotaMonitor: ServiceQuotaMonitor? = null,
    private val remoteTransferQueue: RemoteTransferQueue? = null,
    internal val onClearImmichCaches: (() -> Unit)? = null,
    internal val onRefreshImmichQuota: (suspend () -> Unit)? = null,
    internal val onClearRemoteServiceCaches: ((RemoteServiceId) -> Unit)? = null,
    internal val onRefreshRemoteServiceQuota: (suspend (RemoteServiceId) -> Unit)? = null,
    internal val oauth2PkceCoordinator: OAuth2PkceCoordinator? = null,
    private val cloudAiPrivacyGuard: CloudAiPrivacyGuard? = null,
    internal val suiteBackupManager: SuiteBackupManager? = null,
    internal val navidromeApiClient: NavidromeApiClient? = null,
    internal val navidromeSyncEngine: NavidromeSyncEngine? = null,
    internal val navidromeOfflineCacheManager: NavidromeOfflineCacheManager? = null,
    internal val onClearNavidromeCaches: (() -> Unit)? = null,
    internal val nextcloudOcsClient: NextcloudOcsClient? = null,
    internal val onClearNextcloudCaches: (suspend () -> Unit)? = null,
    internal val jellyfinApiClient: JellyfinApiClient? = null,
    internal val jellyfinOfflineDownloadManager: JellyfinOfflineDownloadManager? = null,
    internal val onClearJellyfinCaches: (suspend () -> Unit)? = null,
    internal val audiobookshelfApiClient: AudiobookshelfApiClient? = null,
    internal val audiobookshelfOfflineCacheManager: AudiobookshelfOfflineCacheManager? = null,
    internal val onClearAudiobookshelfCaches: (suspend () -> Unit)? = null,
    internal val listenBrainzScrobbleManager: ListenBrainzScrobbleManager? = null,
    private val externalAutomationManager: ExternalAutomationManager? = null,
    private val onPurgeFinalizedHistory: (suspend () -> Unit)? = null
) : ViewModel() {

    private val _automationTokenMasked = MutableStateFlow("••••")
    val automationTokenMasked: StateFlow<String> = _automationTokenMasked.asStateFlow()

    val nextcloudCapabilities: StateFlow<NextcloudCapabilities?> =
        nextcloudOcsClient?.capabilitiesFlow ?: MutableStateFlow(null)

    internal val _isNextcloudLoginPolling = MutableStateFlow(false)
    val isNextcloudLoginPolling: StateFlow<Boolean> = _isNextcloudLoginPolling.asStateFlow()
    internal var nextcloudLoginJob: Job? = null

    internal val _jellyfinQuickConnectCode = MutableStateFlow<String?>(null)
    val jellyfinQuickConnectCode: StateFlow<String?> = _jellyfinQuickConnectCode.asStateFlow()

    internal val _isJellyfinQuickConnectPolling = MutableStateFlow(false)
    val isJellyfinQuickConnectPolling: StateFlow<Boolean> = _isJellyfinQuickConnectPolling.asStateFlow()

    internal val _isJellyfinSigningIn = MutableStateFlow(false)
    val isJellyfinSigningIn: StateFlow<Boolean> = _isJellyfinSigningIn.asStateFlow()
    internal var jellyfinQuickConnectJob: Job? = null

    internal val _isAudiobookshelfSigningIn = MutableStateFlow(false)
    val isAudiobookshelfSigningIn: StateFlow<Boolean> = _isAudiobookshelfSigningIn.asStateFlow()

    val listenBrainzPendingCount: StateFlow<Int> =
        listenBrainzScrobbleManager?.observePendingCount()
            ?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
            ?: MutableStateFlow(0)

    val navidromeLockoutState: StateFlow<NavidromeAuthLockoutState> =
        navidromeApiClient?.circuitBreaker?.state ?: MutableStateFlow(NavidromeAuthLockoutState())

    val navidromeCapabilities: StateFlow<OpenSubsonicCapabilities> =
        navidromeApiClient?.capabilities ?: MutableStateFlow(OpenSubsonicCapabilities())

    val navidromeResolvedUser: StateFlow<String?> =
        navidromeApiClient?.resolvedUsername ?: MutableStateFlow(null)

    internal val _navidromeMusicFolders = MutableStateFlow<List<NavidromeMusicFolder>>(emptyList())
    val navidromeMusicFolders: StateFlow<List<NavidromeMusicFolder>> = _navidromeMusicFolders.asStateFlow()

    internal val _isLoadingNavidromeFolders = MutableStateFlow(false)
    val isLoadingNavidromeFolders: StateFlow<Boolean> = _isLoadingNavidromeFolders.asStateFlow()

    internal val _backupUiState = MutableStateFlow(BackupRestoreUiState())
    val backupUiState: StateFlow<BackupRestoreUiState> = _backupUiState.asStateFlow()
    internal var stagedImportBytes: ByteArray? = null

    val settings: StateFlow<AppSettings> = settingsPrefs.settingsState
    val shizukuStatus: StateFlow<ShizukuStatus> =
        shizukuPrivilegeManager?.status ?: MutableStateFlow(ShizukuStatus.DISABLED)
    val shizukuError: StateFlow<String?> =
        shizukuPrivilegeManager?.lastError ?: MutableStateFlow(null)
    val rootStatus: StateFlow<RootStatus> =
        rootPrivilegeManager?.status ?: MutableStateFlow(RootStatus.DISABLED)
    val rootError: StateFlow<String?> =
        rootPrivilegeManager?.lastError ?: MutableStateFlow(null)

    internal val _hasAllFilesAccess = MutableStateFlow(LocalDirectFileSystem.hasAllFilesAccess())
    val hasAllFilesAccess: StateFlow<Boolean> = _hasAllFilesAccess.asStateFlow()

    val installedAiModels: StateFlow<List<LocalAiModelState>> =
        localAiModelRepository?.installedModels ?: MutableStateFlow(emptyList())
    val availableAiCapabilities: StateFlow<Set<LocalAiCapability>> =
        localAiModelRepository?.availableCapabilities ?: MutableStateFlow(emptySet())
    val allFolders: StateFlow<List<GalleryFolder>> = mediaStoreRepository
        .observeAllDiscoveredFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()
    private val _storageReport = MutableStateFlow<StorageAnalysisReport?>(null)
    val storageReport: StateFlow<StorageAnalysisReport?> = _storageReport.asStateFlow()
    private val _isScanningStorage = MutableStateFlow(false)
    val isScanningStorage: StateFlow<Boolean> = _isScanningStorage.asStateFlow()
    internal val _storageStatusMessage = MutableStateFlow<UiText?>(null)
    val storageStatusMessage: StateFlow<UiText?> = _storageStatusMessage.asStateFlow()

    val serverConfigs: StateFlow<Map<RemoteServiceId, RemoteServiceConfig>> =
        serverConfigRepository?.configsFlow ?: MutableStateFlow(ServerConfigRepository.defaultConfigMap())
    val endpointSnapshots: StateFlow<Map<RemoteServiceId, EndpointResolutionSnapshot>> =
        endpointResolver?.statesFlow ?: MutableStateFlow(emptyMap())
    val serviceQuotas: StateFlow<List<ServiceQuotaSnapshot>> =
        serviceQuotaMonitor?.quotas ?: MutableStateFlow(emptyList())
    val orphanedVaultServices: StateFlow<Set<RemoteServiceId>> =
        serverConfigRepository?.orphanedServicesFlow ?: MutableStateFlow(emptySet())
    val oauthFlowState: StateFlow<OAuthUiFlowState> =
        oauth2PkceCoordinator?.flowState ?: MutableStateFlow(OAuthUiFlowState.Idle)

    val oauthRedirectUri: String
        get() = oauth2PkceCoordinator?.redirectUri
            ?: OAuthProviderSpec.buildRedirectUri(appContext?.packageName ?: OAuthProviderSpec.DEFAULT_APPLICATION_ID)

    internal val _diagnosticReports = MutableStateFlow<Map<RemoteServiceId, TwoTierDiagnosticReport>>(emptyMap())
    val diagnosticReports: StateFlow<Map<RemoteServiceId, TwoTierDiagnosticReport>> = _diagnosticReports.asStateFlow()
    internal val _testingServices = MutableStateFlow<Set<RemoteServiceId>>(emptySet())
    val testingServices: StateFlow<Set<RemoteServiceId>> = _testingServices.asStateFlow()

    init {
        refreshStorageReport()
    }

    fun setSearchQuery(q: String) { _searchQuery.value = q }

    fun refreshAutomationTokenPreview() {
        val mgr = externalAutomationManager ?: return
        viewModelScope.launch {
            _automationTokenMasked.value = ExternalAutomationManager.maskedPreview(mgr.getTokenOrNull())
        }
    }

    fun setExternalAutomationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsPrefs.setExternalAutomationEnabled(enabled)
            if (enabled) {
                _automationTokenMasked.value =
                    ExternalAutomationManager.maskedPreview(externalAutomationManager?.getOrCreateToken())
            }
        }
    }

    fun setAutomationAllowSyncPair(enabled: Boolean) { viewModelScope.launch { settingsPrefs.setAutomationAllowSyncPair(enabled) } }
    fun setAutomationAllowAiWorkflow(enabled: Boolean) { viewModelScope.launch { settingsPrefs.setAutomationAllowAiWorkflow(enabled) } }
    fun setAutomationAllowLocalServer(enabled: Boolean) { viewModelScope.launch { settingsPrefs.setAutomationAllowLocalServer(enabled) } }

    fun copyAutomationToken(onCopied: (String) -> Unit) {
        val mgr = externalAutomationManager ?: return
        viewModelScope.launch {
            val tok = mgr.getOrCreateToken()
            _automationTokenMasked.value = ExternalAutomationManager.maskedPreview(tok)
            onCopied(tok)
        }
    }

    fun rotateAutomationToken(onRotated: () -> Unit) {
        val mgr = externalAutomationManager ?: return
        viewModelScope.launch {
            _automationTokenMasked.value = ExternalAutomationManager.maskedPreview(mgr.rotateToken())
            onRotated()
        }
    }

    fun refreshStorageReport() {
        val analyzer = storageCacheAnalyzer ?: return
        viewModelScope.launch {
            _isScanningStorage.value = true
            runCatching { analyzer.analyze() }.onSuccess { _storageReport.value = it }
            _isScanningStorage.value = false
        }
    }

    fun clearStorageBucket(bucketId: StorageBucketId) {
        val analyzer = storageCacheAnalyzer ?: return
        viewModelScope.launch {
            _isScanningStorage.value = true
            runCatching { analyzer.clearBucket(bucketId) }
                .onSuccess { freed ->
                    _storageStatusMessage.value = UiText.StringResource(
                        R.string.settings_cache_cleared_bucket,
                        UiText.StringResource(bucketId.titleRes),
                        MediaMetadataInfo.formatBytes(freed)
                    )
                    _storageReport.value = analyzer.analyze()
                }
                .onFailure { _storageStatusMessage.value = UserFriendlyErrorMapper.map(it) }
            _isScanningStorage.value = false
        }
    }

    fun clearAllSafeCaches() {
        val analyzer = storageCacheAnalyzer ?: return
        viewModelScope.launch {
            _isScanningStorage.value = true
            runCatching { analyzer.clearAllSafeCaches() }
                .onSuccess { freed ->
                    _storageStatusMessage.value = UiText.StringResource(
                        R.string.settings_cache_cleared_all,
                        MediaMetadataInfo.formatBytes(freed)
                    )
                    _storageReport.value = analyzer.analyze()
                }
                .onFailure { _storageStatusMessage.value = UserFriendlyErrorMapper.map(it) }
            _isScanningStorage.value = false
        }
    }

    // ---- Storage, Export, Theme & Explorer Preferences ----
    fun setCustomExportTreeUri(treeUri: Uri) = viewModelScope.launch {
        val fallbackName = appContext?.getString(R.string.common_custom_folder_fallback).orEmpty()
        val displayName = exportDestinationManager?.resolveTreeDisplayName(treeUri)
            ?: treeUri.lastPathSegment?.substringAfter(':')?.ifBlank { fallbackName }
            ?: fallbackName
        settingsPrefs.setCustomExportTreeUri(treeUri.toString(), displayName)
    }

    fun resetExportDestinationToDefault() = viewModelScope.launch { settingsPrefs.resetExportDestinationToDefault() }
    fun setExportFilenameTemplate(template: String) = viewModelScope.launch { settingsPrefs.setExportFilenameTemplate(template) }
    fun setExportCollisionRule(rule: ExportCollisionRule) = viewModelScope.launch { settingsPrefs.setExportCollisionRule(rule) }
    fun setRequirePrivacyAuth(required: Boolean) = viewModelScope.launch { settingsPrefs.setRequirePrivacyAuth(required) }
    fun setAppThemeMode(mode: AppThemeMode) = viewModelScope.launch { settingsPrefs.setAppThemeMode(mode) }
    fun setExplorerBackScrollBehavior(behavior: ExplorerBackScrollBehavior) = viewModelScope.launch { settingsPrefs.setExplorerBackScrollBehavior(behavior) }
    fun setExplorerViewMode(mode: String) = viewModelScope.launch { settingsPrefs.setExplorerViewMode(mode) }
    fun setExplorerSort(field: String, ascending: Boolean, foldersFirst: Boolean) = viewModelScope.launch { settingsPrefs.setExplorerSort(field, ascending, foldersFirst) }
    fun setExplorerRemoteThumbMode(mode: String) = viewModelScope.launch { settingsPrefs.setExplorerRemoteThumbMode(mode) }
    fun setExplorerShowThumbnails(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setExplorerShowThumbnails(enabled) }
    fun setGenerateHashesWithThumbnails(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setGenerateHashesWithThumbnails(enabled) }
    fun setThumbHashScopeMode(mode: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode) = viewModelScope.launch { settingsPrefs.setThumbHashScopeMode(mode) }
    fun setThumbHashFullReadThreshold(threshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold) = viewModelScope.launch { settingsPrefs.setThumbHashFullReadThreshold(threshold) }
    fun setDefaultSyncUseHashVerification(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setDefaultSyncUseHashVerification(enabled) }
    fun setDefaultSyncIgnoreDuplicateHashFiles(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setDefaultSyncIgnoreDuplicateHashFiles(enabled) }
    fun setDefaultSameNameDifferentHashPolicy(policyName: String) = viewModelScope.launch { settingsPrefs.setDefaultSameNameDifferentHashPolicy(policyName) }

    // ---- Feature Visibility & Navigation ----
    private suspend fun syncChargingAutoTagFromPrefs() {
        val ctx = appContext ?: return
        val current = settingsPrefs.awaitLoadedSettings()
        AutoTagWorkScheduler.syncChargingAutoTagWorker(
            ctx,
            current.autoTagNewPhotosWhenCharging && current.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)
        )
    }

    fun setShowAllFeatures(showAll: Boolean) = viewModelScope.launch { settingsPrefs.setShowAllFeatures(showAll); syncChargingAutoTagFromPrefs() }
    fun setFeatureEnabled(feature: AppFeature, enabled: Boolean) = viewModelScope.launch { settingsPrefs.setFeatureEnabled(feature, enabled); syncChargingAutoTagFromPrefs() }
    fun resetHiddenFeatures() = viewModelScope.launch { settingsPrefs.resetHiddenFeatures(); syncChargingAutoTagFromPrefs() }
    fun setDefaultStartDestination(destination: String) = viewModelScope.launch { settingsPrefs.setDefaultStartDestination(destination) }
    fun setDrawerSectionOrder(sectionIds: List<String>) = viewModelScope.launch { settingsPrefs.setDrawerSectionOrder(sectionIds) }
    fun setDrawerSubItemOrder(groupId: String, itemIds: List<String>) = viewModelScope.launch { settingsPrefs.setDrawerSubItemOrder(groupId, itemIds) }
    fun resetNavigationOrder() = viewModelScope.launch { settingsPrefs.resetNavigationOrder() }
    fun setFeatureIdEnabled(featureId: String, enabled: Boolean) = viewModelScope.launch { settingsPrefs.setFeatureIdEnabled(featureId, enabled); syncChargingAutoTagFromPrefs() }
    fun setFeatureIdsEnabled(featureIds: Collection<String>, enabled: Boolean) = viewModelScope.launch { settingsPrefs.setFeatureIdsEnabled(featureIds, enabled); syncChargingAutoTagFromPrefs() }

    // ---- Gallery & Editing ----
    fun setViewMode(mode: GalleryViewMode) = viewModelScope.launch { settingsPrefs.setViewMode(mode) }
    fun setShowHiddenFolders(show: Boolean) = viewModelScope.launch { settingsPrefs.setShowHiddenFolders(show) }
    fun setHiddenFoldersAutoHidePolicy(policy: HiddenFoldersAutoHidePolicy) = viewModelScope.launch { settingsPrefs.setHiddenFoldersAutoHidePolicy(policy) }
    fun setLanGalleryVisibilityPolicy(policy: com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy) = viewModelScope.launch { settingsPrefs.setLanGalleryVisibilityPolicy(policy) }
    fun setVideoControlsAutoHideSeconds(seconds: Int) = viewModelScope.launch { settingsPrefs.setVideoControlsAutoHideSeconds(seconds) }
    fun setOpenedMediaBrightnessMode(mode: com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode) = viewModelScope.launch { settingsPrefs.setOpenedMediaBrightnessMode(mode) }
    fun setOpenedMediaCustomBrightnessPercent(percent: Int) = viewModelScope.launch { settingsPrefs.setOpenedMediaCustomBrightnessPercent(percent) }
    fun setVideoHorizontalDragSeekEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setVideoHorizontalDragSeekEnabled(enabled) }
    fun setAllowVolumeKeyBoostOver100(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAllowVolumeKeyBoostOver100(enabled) }
    fun setCollapseSystemAudioFolders(collapse: Boolean) = viewModelScope.launch { settingsPrefs.setCollapseSystemAudioFolders(collapse) }
    fun setCollapseNestedFolderTrees(collapse: Boolean) = viewModelScope.launch { settingsPrefs.setCollapseNestedFolderTrees(collapse) }
    fun setSubfolderGroupingMaxDepth(depth: Int) = viewModelScope.launch { settingsPrefs.setSubfolderGroupingMaxDepth(depth) }
    fun setFolderDetailSubfolderLayout(layout: com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout) = viewModelScope.launch { settingsPrefs.setFolderDetailSubfolderLayout(layout) }
    fun setGridColumns(cols: Int) = viewModelScope.launch { settingsPrefs.setMediaGridColumns(cols) }
    fun setFolderGridColumns(cols: Int) = viewModelScope.launch { settingsPrefs.setFolderGridColumns(cols) }
    fun setMediaGridColumns(cols: Int) = viewModelScope.launch { settingsPrefs.setMediaGridColumns(cols) }
    fun setThumbnailFitMode(mode: ThumbnailFitMode) = viewModelScope.launch { settingsPrefs.setThumbnailFitMode(mode) }
    fun addNomediaSafTree(uri: Uri) = viewModelScope.launch { settingsPrefs.addNomediaSafTree(uri.toString()); mediaStoreRepository.refresh() }
    fun refreshGalleryMedia() { mediaStoreRepository.refresh() }
    fun setSortOption(option: GallerySortOption) {
        if (option != settingsPrefs.settingsState.value.sortOption) {
            com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator.Default
                .clearScopesWithPrefix("gallery:")
        }
        viewModelScope.launch { settingsPrefs.setSortOption(option) }
    }
    fun setRecycleBinEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setRecycleBinEnabled(enabled) }
    fun setRecycleBinRetentionDays(days: Int) = viewModelScope.launch { settingsPrefs.setRecycleBinRetentionDays(days) }
    fun setProtectedFolder(bucketId: String, isProtected: Boolean) = viewModelScope.launch { settingsPrefs.setProtectedFolder(bucketId, isProtected) }
    fun resetFolderFilters() = viewModelScope.launch { settingsPrefs.resetFolderFilters() }
    fun setDefaultVideoCodec(codec: VideoCodecOption) = viewModelScope.launch { settingsPrefs.setDefaultVideoCodec(codec) }
    fun setDefaultAudioCodec(codec: AudioCodecOption) = viewModelScope.launch { settingsPrefs.setDefaultAudioCodec(codec) }
    fun setDefaultImageFormat(format: ImageOutputFormat) = viewModelScope.launch { settingsPrefs.setDefaultImageFormat(format) }
    fun setStrictSizeCapDefault(strict: Boolean) = viewModelScope.launch { settingsPrefs.setStrictSizeCapDefault(strict) }
    fun setSaveSmartShareToGalleryDefault(save: Boolean) = viewModelScope.launch { settingsPrefs.setSaveSmartShareToGalleryDefault(save) }
    fun setEnableCustomFfmpegConsole(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setEnableCustomFfmpegConsole(enabled) }

    // ---- Playback, Audio, Sync, History & AI Dropdown Preferences ----
    fun setDefaultPlayerEngine(pref: PlayerEnginePreference) = viewModelScope.launch { settingsPrefs.setDefaultPlayerEngine(pref) }
    fun setAutoPipEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAutoPipEnabled(enabled) }
    fun setBackgroundAudioEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setBackgroundAudioEnabled(enabled) }
    fun importMidiSoundFont(uri: Uri, displayName: String?) = viewModelScope.launch { settingsPrefs.importMidiSoundFontFromUri(uri, displayName) }
    fun clearMidiSoundFont() = viewModelScope.launch { settingsPrefs.clearMidiSoundFont() }
    fun setMusicReplayGainMode(modeName: String) = viewModelScope.launch { settingsPrefs.setMusicReplayGainMode(modeName) }
    fun setMusicCrossfadeSeconds(seconds: Int) = viewModelScope.launch { settingsPrefs.setMusicCrossfadeSeconds(seconds) }
    fun setMusicPlayerSkin(skinName: String) = viewModelScope.launch { settingsPrefs.setMusicPlayerSkin(skinName) }
    fun setMusicVisualizerStyle(styleName: String) = viewModelScope.launch { settingsPrefs.setMusicVisualizerStyle(styleName) }
    fun setAudiobookSmartRewindMode(mode: AudiobookSmartRewindMode) = viewModelScope.launch { settingsPrefs.setAudiobookSmartRewindMode(mode) }
    fun setAudiobookSleepTimerDefaultPreset(preset: String) = viewModelScope.launch { settingsPrefs.setAudiobookSleepTimerDefaultPreset(preset) }
    fun setAudiobookSleepFadeOutEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAudiobookSleepFadeOutEnabled(enabled) }
    fun setAudiobookSleepChimeEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAudiobookSleepChimeEnabled(enabled) }
    fun setAudiobookShakeToExtendEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAudiobookShakeToExtendEnabled(enabled) }
    fun setAudiobookShakeSensitivity(sensitivity: String) = viewModelScope.launch { settingsPrefs.setAudiobookShakeSensitivity(sensitivity) }
    fun setAudiobookFaceDownPauseEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAudiobookFaceDownPauseEnabled(enabled) }
    fun setAudiobookFaceDownAutoResumeEnabled(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAudiobookFaceDownAutoResumeEnabled(enabled) }
    fun setSkipSilenceThresholdMode(mode: SkipSilenceThresholdMode) = viewModelScope.launch { settingsPrefs.setSkipSilenceThresholdMode(mode) }
    fun setDefaultSyncConflictPolicy(policyName: String) = viewModelScope.launch { settingsPrefs.setDefaultSyncConflictPolicy(policyName) }
    fun setTransferHistoryRetentionDays(days: Int) = viewModelScope.launch { settingsPrefs.setTransferHistoryRetentionDays(days) }
    fun setSaveTransferConversionHistory(enabled: Boolean) = viewModelScope.launch {
        settingsPrefs.setSaveTransferConversionHistory(enabled)
        if (!enabled) onPurgeFinalizedHistory?.invoke()
    }
    fun setExcludePrivateHiddenFromHistory(exclude: Boolean) = viewModelScope.launch { settingsPrefs.setExcludePrivateHiddenFromHistory(exclude) }
    fun setRemoteAiReadTimeoutSec(seconds: Int) = viewModelScope.launch { settingsPrefs.setRemoteAiReadTimeoutSec(seconds) }
    fun setRemoteAiTierPreference(pref: RemoteAiTierPreference) = viewModelScope.launch { settingsPrefs.setRemoteAiTierPreference(pref) }
    fun setRadioHeadsetPauseBehavior(behavior: RadioHeadsetPauseBehavior) = viewModelScope.launch { settingsPrefs.setRadioHeadsetPauseBehavior(behavior) }
    fun setRadioHideStationLogos(hide: Boolean) = viewModelScope.launch { settingsPrefs.setRadioHideStationLogos(hide) }
    fun setShowVideosInAndroidAuto(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setShowVideosInAndroidAuto(enabled) }
    fun setAutoVoiceFocusInCar(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAutoVoiceFocusInCar(enabled) }
    fun setIncludeUnlockedHiddenInAndroidAuto(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setIncludeUnlockedHiddenInAndroidAuto(enabled) }
    fun setScanExactDuplicatesDefault(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setScanExactDuplicatesDefault(enabled) }
    fun setScanSimilarPhotosDefault(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setScanSimilarPhotosDefault(enabled) }
    fun setScanCorruptFilesDefault(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setScanCorruptFilesDefault(enabled) }
    fun setDeepCorruptDecodeDefault(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setDeepCorruptDecodeDefault(enabled) }
    fun setDefaultDuplicateStrategy(strategy: DuplicateSelectionStrategy) = viewModelScope.launch { settingsPrefs.setDefaultDuplicateStrategy(strategy) }
    fun setAiModelSelectionAuto(auto: Boolean) = viewModelScope.launch { settingsPrefs.setAiModelSelectionAuto(auto) }
    fun setPreferredAiModelForCapability(capability: LocalAiCapability, modelId: String?) = viewModelScope.launch { settingsPrefs.setPreferredAiModelForCapability(capability.id, modelId) }
    fun setAllowMobileDataTransfers(allow: Boolean) = viewModelScope.launch { settingsPrefs.setAllowMobileDataTransfers(allow); remoteTransferQueue?.syncNetworkConstraints(allow) }
    fun setAutoTagNewPhotosWhenCharging(enabled: Boolean) = viewModelScope.launch { settingsPrefs.setAutoTagNewPhotosWhenCharging(enabled); syncChargingAutoTagFromPrefs() }
    fun setAllowByokCloudAi(allow: Boolean) = viewModelScope.launch { settingsPrefs.setAllowByokCloudAi(allow); if (!allow) revokeActiveExternalCloudState() }
    fun setHardBlockCloudAi(blocked: Boolean) = viewModelScope.launch { settingsPrefs.setHardBlockCloudAi(blocked); if (blocked) revokeActiveExternalCloudState() }
    fun setMusicSourceFilter(sourceFilter: String) = viewModelScope.launch { settingsPrefs.setMusicSourceFilter(sourceFilter) }
    fun resetMusicCatalogScope() = viewModelScope.launch { settingsPrefs.resetMusicCatalogScope() }

    private suspend fun revokeActiveExternalCloudState() {
        cloudAiPrivacyGuard?.clearSessionOverrides()
        endpointResolver?.clearState(RemoteServiceId.GEMINI_CLOUD)
        val openAiCfg = serverConfigs.value[RemoteServiceId.OPENAI_COMPATIBLE]
        if (openAiCfg == null || !openAiCfg.hasTier1Endpoint || openAiCfg.tier2HostedUrl.isNotBlank()) {
            endpointResolver?.clearState(RemoteServiceId.OPENAI_COMPATIBLE)
        }
    }

    fun setAutoUploadExportsEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsPrefs.setAutoUploadExportsEnabled(enabled)
        if (enabled && settings.value.autoUploadTargetServiceId.isNullOrBlank()) {
            val defaultTarget = serverConfigs.value.values
                .firstOrNull { it.serviceId.supportsTransferUploads && it.isEnabled && it.hasSavedCredentials }
                ?.serviceId?.id ?: RemoteServiceId.IMMICH.id
            settingsPrefs.setAutoUploadTargetServiceId(defaultTarget)
        }
    }

    fun setAutoUploadTargetServiceId(serviceId: String?) = viewModelScope.launch { settingsPrefs.setAutoUploadTargetServiceId(serviceId) }
    fun setAutoUploadRemotePath(path: String) = viewModelScope.launch { settingsPrefs.setAutoUploadRemotePath(path) }
    fun setNavidromeWifiStreamQuality(qualityKey: String) = viewModelScope.launch { settingsPrefs.setNavidromeWifiStreamQuality(qualityKey) }
    fun setNavidromeRemoteStreamQuality(qualityKey: String) = viewModelScope.launch { settingsPrefs.setNavidromeRemoteStreamQuality(qualityKey) }
    fun setStreamReadAheadBufferSec(seconds: Int) = viewModelScope.launch { settingsPrefs.setStreamReadAheadBufferSec(seconds) }
    fun setNavidromeOfflineCacheCapGb(capGb: Int) = viewModelScope.launch { settingsPrefs.setNavidromeOfflineCacheCapGb(capGb); runCatching { navidromeOfflineCacheManager?.publishQuotaToMonitor() } }
    fun setJellyfinRemoteMaxBitrateMbps(mbps: Int) = viewModelScope.launch { settingsPrefs.setJellyfinRemoteMaxBitrateMbps(mbps) }
    fun setJellyfinRemoteMaxResolutionHeight(height: Int) = viewModelScope.launch { settingsPrefs.setJellyfinRemoteMaxResolutionHeight(height) }
    fun setJellyfinOfflineCacheCapGb(capGb: Int) = viewModelScope.launch { settingsPrefs.setJellyfinOfflineCacheCapGb(capGb); runCatching { jellyfinOfflineDownloadManager?.publishQuotaToMonitor() } }
    fun setAudiobookshelfOfflineCacheCapGb(capGb: Int) = viewModelScope.launch { settingsPrefs.setAudiobookshelfOfflineCacheCapGb(capGb); runCatching { audiobookshelfOfflineCacheManager?.publishQuotaToMonitor() } }
    fun retryServiceNow(serviceId: RemoteServiceId) = viewModelScope.launch { networkChangeMonitor?.retryNow(serviceId) ?: endpointResolver?.resolve(serviceId) }
    fun recheckLocalIp(serviceId: RemoteServiceId) = viewModelScope.launch { networkChangeMonitor?.recheckLocalIpNow(serviceId) ?: endpointResolver?.recheckLocalTier1(serviceId) }
    fun cancelNextcloudLoginFlowV2() { _isNextcloudLoginPolling.value = false; nextcloudLoginJob?.cancel(); nextcloudLoginJob = null }
    fun cancelJellyfinQuickConnect() { _isJellyfinQuickConnectPolling.value = false; _jellyfinQuickConnectCode.value = null; jellyfinQuickConnectJob?.cancel(); jellyfinQuickConnectJob = null }
    fun dismissOrphanedVaultNotice() { serverConfigRepository?.dismissOrphanedNotice() }
    fun disconnectShizuku() { shizukuPrivilegeManager?.disconnect() }
    fun disconnectRoot() { rootPrivilegeManager?.disconnect() }
    fun dismissPendingBackupImport() { stagedImportBytes = null; _backupUiState.value = _backupUiState.value.copy(pendingImportUri = null, pendingImportHeader = null) }

    // ---- Delegated Server, Backup & Privilege Actions ----
    fun saveServerConfig(config: RemoteServiceConfig) = saveServerConfigImpl(config)
    fun testTwoTierConnection(config: RemoteServiceConfig) = testTwoTierConnectionImpl(config)
    fun loadNavidromeMusicFolders(config: RemoteServiceConfig) = loadNavidromeMusicFoldersImpl(config)
    fun manualRetryNavidromeAuth(config: RemoteServiceConfig) = manualRetryNavidromeAuthImpl(config)
    fun clearServiceCredentials(serviceId: RemoteServiceId) = clearServiceCredentialsImpl(serviceId)
    fun startNextcloudLoginFlowV2(context: Context, draftConfig: RemoteServiceConfig) = startNextcloudLoginFlowV2Impl(context, draftConfig)
    fun signInJellyfinByName(draftConfig: RemoteServiceConfig, username: String, password: String) = signInJellyfinByNameImpl(draftConfig, username, password)
    fun startJellyfinQuickConnect(draftConfig: RemoteServiceConfig) = startJellyfinQuickConnectImpl(draftConfig)
    fun signInAudiobookshelf(draftConfig: RemoteServiceConfig, username: String, password: String) = signInAudiobookshelfImpl(draftConfig, username, password)
    fun saveAndValidateListenBrainz(config: RemoteServiceConfig) = saveAndValidateListenBrainzImpl(config)
    fun flushListenBrainzPending() = flushListenBrainzPendingImpl()
    fun clearListenBrainzCredentials() = clearServiceCredentialsImpl(RemoteServiceId.LISTENBRAINZ).also { _storageStatusMessage.value = UiText.StringResource(R.string.listenbrainz_status_disconnected) }
    fun connectNextcloudMusicSubsonic(draftConfig: RemoteServiceConfig) = connectNextcloudMusicSubsonicImpl(draftConfig)
    fun startOAuthPkceSignIn(context: Context, draftConfig: RemoteServiceConfig) = startOAuthPkceSignInImpl(context, draftConfig)
    fun disconnectOAuthService(serviceId: RemoteServiceId) = disconnectOAuthServiceImpl(serviceId)
    fun refreshExplorerPrivilegeState() = refreshExplorerPrivilegeStateImpl()
    fun setExplorerEnableShizuku(enabled: Boolean) = setExplorerEnableShizukuImpl(enabled)
    fun requestOrConnectShizuku() = requestOrConnectShizukuImpl()
    fun setExplorerEnableRoot(enabled: Boolean) = setExplorerEnableRootImpl(enabled)
    fun verifyAndConnectRoot() = verifyAndConnectRootImpl()
    fun exportSuiteBackupToUri(targetUri: Uri, passphrase: String, includeServerCredentials: Boolean) = exportSuiteBackupToUriImpl(targetUri, passphrase, includeServerCredentials)
    fun stageSuiteBackupImportUri(sourceUri: Uri) = stageSuiteBackupImportUriImpl(sourceUri)
    fun confirmSuiteBackupImport(passphrase: String, restoreMode: BackupRestoreMode, importServerCredentials: Boolean) = confirmSuiteBackupImportImpl(passphrase, restoreMode, importServerCredentials)
    fun confirmUnattendedBackupImport(recoveryKeyUri: Uri, recoveryPassphrase: String, restoreMode: BackupRestoreMode, importServerCredentials: Boolean) = confirmUnattendedBackupImportImpl(recoveryKeyUri, recoveryPassphrase, restoreMode, importServerCredentials)
    fun generateAndSavePqRecoveryKey(targetUri: Uri, passphrase: String) = generateAndSavePqRecoveryKeyImpl(targetUri, passphrase)
    fun setUnattendedAutoBackupFolderUri(treeUri: Uri) = setUnattendedAutoBackupFolderUriImpl(treeUri)
    fun setUnattendedAutoBackupIntervalHours(hours: Int) = setUnattendedAutoBackupIntervalHoursImpl(hours)
    fun setUnattendedAutoBackupIncludeCredentials(include: Boolean) = viewModelScope.launch { settingsPrefs.setUnattendedAutoBackupIncludeCredentials(include) }
    fun runUnattendedBackupNow() = runUnattendedBackupNowImpl()
    fun revokeUnattendedPqPublicKey() = revokeUnattendedPqPublicKeyImpl()

    companion object {
        fun factory(
            settingsPrefs: AppSettingsPreferences, mediaStoreRepository: MediaStoreRepository,
            exportDestinationManager: ExportDestinationManager? = null, storageCacheAnalyzer: StorageCacheAnalyzer? = null,
            localAiModelRepository: LocalAiModelRepository? = null, appContext: Context? = null,
            shizukuPrivilegeManager: ShizukuPrivilegeManager? = null, rootPrivilegeManager: RootPrivilegeManager? = null,
            serverConfigRepository: ServerConfigRepository? = null, endpointResolver: TwoTierEndpointResolver? = null,
            networkChangeMonitor: NetworkChangeMonitor? = null, serviceQuotaMonitor: ServiceQuotaMonitor? = null,
            remoteTransferQueue: RemoteTransferQueue? = null, onClearImmichCaches: (() -> Unit)? = null,
            onRefreshImmichQuota: (suspend () -> Unit)? = null, onClearRemoteServiceCaches: ((RemoteServiceId) -> Unit)? = null,
            onRefreshRemoteServiceQuota: (suspend (RemoteServiceId) -> Unit)? = null, oauth2PkceCoordinator: OAuth2PkceCoordinator? = null,
            cloudAiPrivacyGuard: CloudAiPrivacyGuard? = null, suiteBackupManager: SuiteBackupManager? = null,
            navidromeApiClient: NavidromeApiClient? = null, navidromeSyncEngine: NavidromeSyncEngine? = null,
            navidromeOfflineCacheManager: NavidromeOfflineCacheManager? = null, onClearNavidromeCaches: (() -> Unit)? = null,
            nextcloudOcsClient: NextcloudOcsClient? = null, onClearNextcloudCaches: (suspend () -> Unit)? = null,
            jellyfinApiClient: JellyfinApiClient? = null, jellyfinOfflineDownloadManager: JellyfinOfflineDownloadManager? = null,
            onClearJellyfinCaches: (suspend () -> Unit)? = null, audiobookshelfApiClient: AudiobookshelfApiClient? = null,
            audiobookshelfOfflineCacheManager: AudiobookshelfOfflineCacheManager? = null, onClearAudiobookshelfCaches: (suspend () -> Unit)? = null,
            listenBrainzScrobbleManager: ListenBrainzScrobbleManager? = null, externalAutomationManager: ExternalAutomationManager? = null,
            onPurgeFinalizedHistory: (suspend () -> Unit)? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = SettingsViewModel(
                settingsPrefs, mediaStoreRepository, exportDestinationManager, storageCacheAnalyzer, localAiModelRepository,
                appContext?.applicationContext, shizukuPrivilegeManager, rootPrivilegeManager, serverConfigRepository,
                endpointResolver, networkChangeMonitor, serviceQuotaMonitor, remoteTransferQueue, onClearImmichCaches,
                onRefreshImmichQuota, onClearRemoteServiceCaches, onRefreshRemoteServiceQuota, oauth2PkceCoordinator,
                cloudAiPrivacyGuard, suiteBackupManager, navidromeApiClient, navidromeSyncEngine, navidromeOfflineCacheManager,
                onClearNavidromeCaches, nextcloudOcsClient, onClearNextcloudCaches, jellyfinApiClient, jellyfinOfflineDownloadManager,
                onClearJellyfinCaches, audiobookshelfApiClient, audiobookshelfOfflineCacheManager, onClearAudiobookshelfCaches,
                listenBrainzScrobbleManager, externalAutomationManager, onPurgeFinalizedHistory
            ) as T
        }
    }
}
