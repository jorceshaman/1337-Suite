package com.danielsapps.suite1337.ui.settings

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagLiveProgress
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuStatus
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthLockoutState
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMusicFolder
import com.danielsapps.suite1337.core.remote.navidrome.OpenSubsonicCapabilities
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierDiagnosticReport
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilities
import com.danielsapps.suite1337.core.remote.oauth.OAuthProviderSpec
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.core.storage.StorageAnalysisReport
import com.danielsapps.suite1337.core.storage.StorageBucketId
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StableSearchTextField
import com.danielsapps.suite1337.ui.settings.sections.AiModelsSettingsSection
import com.danielsapps.suite1337.ui.settings.sections.GalleryViewerPrivacySettingsSection
import com.danielsapps.suite1337.ui.settings.sections.NavigationLanguageSettingsSection
import com.danielsapps.suite1337.ui.settings.sections.PlaybackAudioSettingsSection
import com.danielsapps.suite1337.ui.settings.sections.StorageExportsSettingsSection
import com.danielsapps.suite1337.ui.settings.sections.SystemBackupAboutSettingsSection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreenContent(
    initialCategory: SettingsCategory? = null,
    settings: AppSettings,
    dropdownCallbacks: SettingsDropdownCallbacks = SettingsDropdownCallbacks(),
    installedAiModels: List<LocalAiModelState> = emptyList(),
    availableAiCapabilities: Set<LocalAiCapability> = emptySet(),
    folders: List<GalleryFolder>,
    query: String,
    storageReport: StorageAnalysisReport? = null,
    isScanningStorage: Boolean = false,
    storageStatusMessage: UiText? = null,
    onQueryChange: (String) -> Unit,
    onRefreshStorage: () -> Unit = {},
    onClearStorageBucket: (StorageBucketId) -> Unit = {},
    onClearAllSafeCaches: () -> Unit = {},
    onPickCustomExportFolder: () -> Unit,
    onResetExportFolder: () -> Unit,
    onSaveFilenameTemplate: (String) -> Unit,
    onSelectCollisionRule: (ExportCollisionRule) -> Unit,
    onSetRequirePrivacyAuth: (Boolean) -> Unit,
    onRerunSetupWizard: (() -> Unit)?,
    onSetAiModelSelectionAuto: (Boolean) -> Unit = {},
    onSetPreferredAiModel: (LocalAiCapability, String?) -> Unit = { _, _ -> },
    onSetAllowMobileDataTransfers: (Boolean) -> Unit = {},
    onSetAutoTagNewPhotosWhenCharging: (Boolean) -> Unit = {},
    onOpenOnnxModelManager: ((LocalAiCapability?) -> Unit)? = null,
    autoTagProgress: LibraryAutoTagLiveProgress = LibraryAutoTagLiveProgress(),
    onOpenAutoTagLibrary: (() -> Unit)? = null,
    onPauseAutoTagLibrary: (() -> Unit)? = null,
    onResumeAutoTagLibrary: (() -> Unit)? = null,
    onCancelAutoTagLibrary: (() -> Unit)? = null,
    onSetShowAllFeatures: (Boolean) -> Unit,
    onSetFeatureEnabled: (AppFeature, Boolean) -> Unit,
    onResetHiddenFeatures: () -> Unit,
    onSetDefaultStartDestination: (String) -> Unit = {},
    onSetDrawerSectionOrder: (List<String>) -> Unit = {},
    onSetDrawerSubItemOrder: (String, List<String>) -> Unit = { _, _ -> },
    onResetNavigationOrder: () -> Unit = {},
    onSetFeatureIdEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onSetFeatureIdsEnabled: (Collection<String>, Boolean) -> Unit = { _, _ -> },
    onSetViewMode: (GalleryViewMode) -> Unit,
    onSetGridColumns: (Int) -> Unit,
    onSetFolderGridColumns: (Int) -> Unit = {},
    onSetMediaGridColumns: (Int) -> Unit = onSetGridColumns,
    onSetThumbnailFitMode: (ThumbnailFitMode) -> Unit = {},
    onAddNomediaSafTree: (Uri) -> Unit = {},
    onRefreshGalleryMedia: () -> Unit = {},
    onSetSortOption: (GallerySortOption) -> Unit,
    onSetShowHiddenFolders: (Boolean) -> Unit,
    onSetHiddenFoldersAutoHidePolicy: (HiddenFoldersAutoHidePolicy) -> Unit = {},
    onSetLanGalleryVisibilityPolicy: (com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy) -> Unit = {},
    onSetVideoControlsAutoHideSeconds: (Int) -> Unit = {},
    onSetCollapseSystemAudioFolders: (Boolean) -> Unit = {},
    onSetCollapseNestedFolderTrees: (Boolean) -> Unit = {},
    onSetRecycleBinEnabled: (Boolean) -> Unit,
    onSetRecycleBinRetentionDays: (Int) -> Unit,
    onSetProtectedFolder: (String, Boolean) -> Unit,
    onResetFolderFilters: () -> Unit,
    onSetDefaultVideoCodec: (VideoCodecOption) -> Unit,
    onSetDefaultAudioCodec: (AudioCodecOption) -> Unit,
    onSetDefaultImageFormat: (ImageOutputFormat) -> Unit,
    onSetStrictSizeCapDefault: (Boolean) -> Unit,
    onSetSaveSmartShareToGalleryDefault: (Boolean) -> Unit,
    onSetEnableCustomFfmpegConsole: (Boolean) -> Unit = {},
    onSetDefaultPlayerEngine: (PlayerEnginePreference) -> Unit,
    onSetAutoPipEnabled: (Boolean) -> Unit,
    onSetBackgroundAudioEnabled: (Boolean) -> Unit,
    onPickMidiSoundFont: () -> Unit,
    onClearMidiSoundFont: () -> Unit,
    onSetScanExactDuplicatesDefault: (Boolean) -> Unit,
    onSetScanSimilarPhotosDefault: (Boolean) -> Unit,
    onSetScanCorruptFilesDefault: (Boolean) -> Unit,
    onSetDeepCorruptDecodeDefault: (Boolean) -> Unit,
    onSetDefaultDuplicateStrategy: (DuplicateSelectionStrategy) -> Unit,
    onOpenLicenses: () -> Unit,
    shizukuStatus: ShizukuStatus = ShizukuStatus.DISABLED,
    shizukuError: String? = null,
    rootStatus: RootStatus = RootStatus.DISABLED,
    rootError: String? = null,
    hasAllFilesAccess: Boolean = false,
    onOpenAllFilesAccessSettings: () -> Unit = {},
    onSetExplorerEnableShizuku: (Boolean) -> Unit = {},
    onRequestOrConnectShizuku: () -> Unit = {},
    onDisconnectShizuku: () -> Unit = {},
    onSetExplorerEnableRoot: (Boolean) -> Unit = {},
    onVerifyAndConnectRoot: () -> Unit = {},
    onDisconnectRoot: () -> Unit = {},
    onOpenLanFileServer: (() -> Unit)? = null,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig> = emptyMap(),
    endpointSnapshots: Map<RemoteServiceId, EndpointResolutionSnapshot> = emptyMap(),
    serviceQuotas: List<ServiceQuotaSnapshot> = emptyList(),
    diagnosticReports: Map<RemoteServiceId, TwoTierDiagnosticReport> = emptyMap(),
    testingServices: Set<RemoteServiceId> = emptySet(),
    orphanedVaultServices: Set<RemoteServiceId> = emptySet(),
    onDismissOrphanedVaultNotice: () -> Unit = {},
    onSetAutoUploadExportsEnabled: (Boolean) -> Unit = {},
    onSetAutoUploadTargetServiceId: (String?) -> Unit = {},
    onSetAutoUploadRemotePath: (String) -> Unit = {},
    onSetAllowByokCloudAi: (Boolean) -> Unit = {},
    onSetHardBlockCloudAi: (Boolean) -> Unit = {},
    onSaveServerConfig: (RemoteServiceConfig) -> Unit = {},
    onTestTwoTierConnection: (RemoteServiceConfig) -> Unit = {},
    onRetryServiceNow: (RemoteServiceId) -> Unit = {},
    onRecheckLocalIp: (RemoteServiceId) -> Unit = {},
    onClearServiceCredentials: (RemoteServiceId) -> Unit = {},
    oauthRedirectUri: String = OAuthProviderSpec.buildRedirectUri(),
    onStartOAuthPkceSignIn: ((RemoteServiceConfig) -> Unit)? = null,
    onDisconnectOAuthService: ((RemoteServiceId) -> Unit)? = null,
    onOpenCloudAccounts: (() -> Unit)? = null,
    onOpenFolderSync: (() -> Unit)? = null,
    onOpenGuidedAddServer: (() -> Unit)? = null,
    onOpenThumbnailDatabases: (() -> Unit)? = null,
    navidromeLockoutState: NavidromeAuthLockoutState = NavidromeAuthLockoutState(),
    navidromeCapabilities: OpenSubsonicCapabilities = OpenSubsonicCapabilities(),
    navidromeResolvedUser: String? = null,
    navidromeMusicFolders: List<NavidromeMusicFolder> = emptyList(),
    isLoadingNavidromeFolders: Boolean = false,
    onLoadNavidromeFolders: (RemoteServiceConfig) -> Unit = {},
    onManualRetryNavidromeAuth: (RemoteServiceConfig) -> Unit = {},
    onSetNavidromeWifiQuality: (String) -> Unit = {},
    onSetNavidromeRemoteQuality: (String) -> Unit = {},
    onSetStreamReadAheadBufferSec: (Int) -> Unit = {},
    onSetNavidromeOfflineCacheCapGb: (Int) -> Unit = {},
    nextcloudCapabilities: NextcloudCapabilities? = null,
    isNextcloudLoginPolling: Boolean = false,
    onStartNextcloudLoginFlow: ((RemoteServiceConfig) -> Unit)? = null,
    onCancelNextcloudLoginFlow: () -> Unit = {},
    onConnectNextcloudMusicSubsonic: ((RemoteServiceConfig) -> Unit)? = null,
    onOpenNextcloudNotes: (() -> Unit)? = null,
    jellyfinQuickConnectCode: String? = null,
    isJellyfinQuickConnectPolling: Boolean = false,
    isJellyfinSigningIn: Boolean = false,
    onSignInJellyfinByName: (RemoteServiceConfig, String, String) -> Unit = { _, _, _ -> },
    onStartJellyfinQuickConnect: (RemoteServiceConfig) -> Unit = {},
    onCancelJellyfinQuickConnect: () -> Unit = {},
    onSetJellyfinRemoteMaxBitrateMbps: (Int) -> Unit = {},
    onSetJellyfinRemoteMaxResolutionHeight: (Int) -> Unit = {},
    onSetJellyfinOfflineCacheCapGb: (Int) -> Unit = {},
    isAudiobookshelfSigningIn: Boolean = false,
    onSignInAudiobookshelf: (RemoteServiceConfig, String, String) -> Unit = { _, _, _ -> },
    onSetAudiobookshelfOfflineCacheCapGb: (Int) -> Unit = {},
    listenBrainzPendingCount: Int = 0,
    onSaveAndValidateListenBrainz: (RemoteServiceConfig) -> Unit = {},
    onFlushListenBrainzPending: () -> Unit = {},
    onClearListenBrainzCredentials: () -> Unit = {},
    activeRemoteServices: Set<RemoteServiceId> = emptySet(),
    onOpenMusicSurface: (() -> Unit)? = null,
    onSetMusicSourceFilter: (String) -> Unit = {},
    onResetMusicCatalogScope: () -> Unit = {},
    backupUiState: BackupRestoreUiState = BackupRestoreUiState(),
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit = { _, onUnlocked -> onUnlocked() },
    onExportBackupToUri: (Uri, String, Boolean) -> Unit = { _, _, _ -> },
    onStageBackupImportUri: (Uri) -> Unit = {},
    onDismissPendingBackupImport: () -> Unit = {},
    onConfirmBackupImport: (String, BackupRestoreMode, Boolean) -> Unit = { _, _, _ -> },
    onConfirmUnattendedBackupImport: (Uri, String, BackupRestoreMode, Boolean) -> Unit = { _, _, _, _ -> },
    onGeneratePqRecoveryKey: (Uri, String) -> Unit = { _, _ -> },
    onSetPqAutoBackupFolderUri: (Uri) -> Unit = {},
    onSetPqAutoBackupIntervalHours: (Int) -> Unit = {},
    onSetPqAutoBackupIncludeCredentials: (Boolean) -> Unit = {},
    onRunPqBackupNow: () -> Unit = {},
    onRevokePqPublicKey: () -> Unit = {},
    automationTokenMasked: String = "••••",
    onSetExternalAutomationEnabled: (Boolean) -> Unit = {},
    onSetAutomationAllowSyncPair: (Boolean) -> Unit = {},
    onSetAutomationAllowAiWorkflow: (Boolean) -> Unit = {},
    onSetAutomationAllowLocalServer: (Boolean) -> Unit = {},
    onCopyAutomationToken: ((String) -> Unit) -> Unit = {},
    onRotateAutomationToken: (() -> Unit) -> Unit = {},
    onBack: () -> Unit
) {
    val resources = LocalResources.current
    val q = query.trim().lowercase()
    var activeCategory by rememberSaveable(initialCategory) { mutableStateOf(initialCategory) }
    val allSearchEntries = remember(resources) { SettingsSearchCatalog.buildEntries { resId -> resources.getString(resId) } }
    val matchingSearchEntries = remember(allSearchEntries, q, resources) {
        SettingsSearchCatalog.filter(allSearchEntries, q) { cat -> resources.getString(cat.titleRes) }
    }
    val handleBack: () -> Unit = { if (activeCategory != null && initialCategory == null) activeCategory = null else onBack() }
    BackHandler(enabled = activeCategory != null && initialCategory == null) { activeCategory = null }

    Scaffold(
        topBar = {
            AppTopBar(title = activeCategory?.let { stringResource(it.titleRes) } ?: stringResource(R.string.settings_title), onBack = handleBack)
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).imePadding().navigationBarsPadding()) {
            if (activeCategory == null) {
                StableSearchTextField(
                    initialQuery = query,
                    onQueryChanged = onQueryChange,
                    placeholderText = stringResource(R.string.settings_search_placeholder),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (activeCategory == null && q.isBlank()) {
                    SettingsCategory.entries.forEach { category ->
                        SettingsCategoryHubCard(
                            category = category,
                            summarySubtitle = SettingsCategorySummaryText(category, settings, installedAiModels, serverConfigs),
                            onClick = { activeCategory = category }
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                } else {
                    if (activeCategory == null && q.isNotBlank()) {
                        if (matchingSearchEntries.isEmpty()) {
                            Text(stringResource(R.string.settings_search_no_results, query.trim()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                        } else {
                            Text(stringResource(R.string.settings_search_results_heading, matchingSearchEntries.size), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            matchingSearchEntries.forEach { entry -> SettingsSearchResultRow(entry = entry, onOpenCategory = { activeCategory = it }) }
                        }
                    }

                    val cat = activeCategory
                    val filterQ = if (cat != null) "" else q

                    if (cat == null || cat == SettingsCategory.NAVIGATION_FEATURES_LANGUAGE) {
                        NavigationLanguageSettingsSection(
                            settings, cat == SettingsCategory.NAVIGATION_FEATURES_LANGUAGE, onRerunSetupWizard,
                            dropdownCallbacks.onSetAppThemeMode, onSetDefaultStartDestination, onSetShowAllFeatures,
                            onSetFeatureEnabled, onResetHiddenFeatures, onSetDrawerSectionOrder, onSetDrawerSubItemOrder,
                            onResetNavigationOrder, onSetFeatureIdEnabled, onSetFeatureIdsEnabled, filterQ
                        )
                    }
                    if (cat == null || cat == SettingsCategory.GALLERY_VIEWER_PRIVACY) {
                        GalleryViewerPrivacySettingsSection(
                            settings, folders, onSetViewMode, onSetFolderGridColumns, onSetMediaGridColumns, onSetThumbnailFitMode,
                            onAddNomediaSafTree, onRefreshGalleryMedia, onSetSortOption, onSetShowHiddenFolders,
                            onSetHiddenFoldersAutoHidePolicy, onSetLanGalleryVisibilityPolicy, onSetVideoControlsAutoHideSeconds,
                            dropdownCallbacks.onSetOpenedMediaBrightnessMode, dropdownCallbacks.onSetOpenedMediaCustomBrightnessPercent,
                            onSetCollapseSystemAudioFolders,
                            onSetCollapseNestedFolderTrees, dropdownCallbacks.onSetSubfolderGroupingMaxDepth,
                            dropdownCallbacks.onSetFolderDetailSubfolderLayout, onSetRecycleBinEnabled, onSetRecycleBinRetentionDays,
                            onSetProtectedFolder, onResetFolderFilters, onSetRequirePrivacyAuth, filterQ
                        )
                    }
                    if (cat == null || cat == SettingsCategory.STORAGE_EXPORTS) {
                        StorageExportsSettingsSection(
                            settings, storageReport, isScanningStorage, storageStatusMessage, onRefreshStorage, onClearStorageBucket,
                            onClearAllSafeCaches, onPickCustomExportFolder, onResetExportFolder, onSaveFilenameTemplate, onSelectCollisionRule,
                            onRerunSetupWizard, serverConfigs, onSetAutoUploadExportsEnabled, onSetAutoUploadTargetServiceId, onSetAutoUploadRemotePath,
                            onOpenOnnxModelManager?.let { open -> { open(null) } }, onOpenThumbnailDatabases,
                            dropdownCallbacks.onSetExplorerBackScrollBehavior, dropdownCallbacks.onSetExplorerViewMode, dropdownCallbacks.onSetExplorerSort,
                            onSetDefaultVideoCodec, onSetDefaultAudioCodec, onSetDefaultImageFormat, onSetStrictSizeCapDefault,
                            onSetSaveSmartShareToGalleryDefault, onSetEnableCustomFfmpegConsole, filterQ,
                            onSetGenerateHashesWithThumbnails = dropdownCallbacks.onSetGenerateHashesWithThumbnails,
                            onSetThumbHashScopeMode = dropdownCallbacks.onSetThumbHashScopeMode,
                            onSetThumbHashFullReadThreshold = dropdownCallbacks.onSetThumbHashFullReadThreshold,
                        )
                    }
                    if (cat == null || cat == SettingsCategory.PLAYBACK_AUDIO_CASTING) {
                        PlaybackAudioSettingsSection(
                            settings, onSetVideoControlsAutoHideSeconds, onSetDefaultPlayerEngine, onSetAutoPipEnabled, onSetBackgroundAudioEnabled,
                            onPickMidiSoundFont, onClearMidiSoundFont, onSetScanExactDuplicatesDefault, onSetScanSimilarPhotosDefault,
                            onSetScanCorruptFilesDefault, onSetDeepCorruptDecodeDefault, onSetDefaultDuplicateStrategy,
                            dropdownCallbacks.onSetMusicReplayGainMode, dropdownCallbacks.onSetMusicCrossfadeSeconds,
                            dropdownCallbacks.onSetMusicPlayerSkin, dropdownCallbacks.onSetMusicVisualizerStyle,
                            dropdownCallbacks.onSetAudiobookSmartRewindMode, dropdownCallbacks.onSetSkipSilenceThresholdMode,
                            serverConfigs, listenBrainzPendingCount, onSaveAndValidateListenBrainz, onFlushListenBrainzPending,
                            onClearListenBrainzCredentials, activeRemoteServices, onOpenMusicSurface, onSetMusicSourceFilter, onResetMusicCatalogScope,
                            dropdownCallbacks.onSetRadioHeadsetPauseBehavior, dropdownCallbacks.onSetRadioHideStationLogos,
                            dropdownCallbacks, filterQ
                        )
                    }
                    if (cat == SettingsCategory.NETWORK_SERVERS_SYNC ||
                        (cat == null && settingsQueryMatches(filterQ, "network", "server", "remote", "tier", "immich", "jellyfin", "emby", "audiobookshelf", "tv", "dlna", "cast", "navidrome", "subsonic", "opensubsonic", "music", "smb", "sftp", "ssh", "ftps", "ftp", "webdav", "nextcloud", "owncloud", "nas", "thumbs", "drive", "dropbox", "onedrive", "box", "s3", "minio", "r2", "backblaze", "b2", "oauth", "pkce", "cloud", "vault", "auto upload", "mobile data", "wi-fi", "wifi", "quota", "read-ahead", "buffer", "sync", "scan", "discover", "lan", "add server", "history", "retention", "conflict", "hash", "sha256", "1337hash", "duplicate"))
                    ) {
                        NetworkServersSettingsSection(
                            settings, serverConfigs, endpointSnapshots, serviceQuotas, diagnosticReports, testingServices, orphanedVaultServices,
                            onDismissOrphanedVaultNotice, onSetAllowMobileDataTransfers, onSetAutoUploadExportsEnabled, onSetAutoUploadTargetServiceId,
                            onSetAutoUploadRemotePath, onSetAllowByokCloudAi, onSetHardBlockCloudAi, onSaveServerConfig, onTestTwoTierConnection,
                            onRetryServiceNow, onRecheckLocalIp, onClearServiceCredentials, oauthRedirectUri, onStartOAuthPkceSignIn,
                            onDisconnectOAuthService, onOpenCloudAccounts, onOpenFolderSync, navidromeLockoutState, navidromeCapabilities,
                            navidromeResolvedUser, navidromeMusicFolders, isLoadingNavidromeFolders, onLoadNavidromeFolders,
                            onManualRetryNavidromeAuth, onSetNavidromeWifiQuality, onSetNavidromeRemoteQuality, onSetStreamReadAheadBufferSec,
                            onSetNavidromeOfflineCacheCapGb, nextcloudCapabilities, isNextcloudLoginPolling, onStartNextcloudLoginFlow,
                            onCancelNextcloudLoginFlow, onConnectNextcloudMusicSubsonic, onOpenNextcloudNotes, jellyfinQuickConnectCode,
                            isJellyfinQuickConnectPolling, isJellyfinSigningIn, onSignInJellyfinByName, onStartJellyfinQuickConnect,
                            onCancelJellyfinQuickConnect, onSetJellyfinRemoteMaxBitrateMbps, onSetJellyfinRemoteMaxResolutionHeight,
                            onSetJellyfinOfflineCacheCapGb, isAudiobookshelfSigningIn, onSignInAudiobookshelf, onSetAudiobookshelfOfflineCacheCapGb,
                            showTransferPolicies = true, showAiPrivacyPolicy = false, serviceFilter = { it !in AI_REMOTE_SERVICE_IDS },
                            onOpenGuidedAddServer = onOpenGuidedAddServer,
                            onSetExplorerShowThumbnails = dropdownCallbacks.onSetExplorerShowThumbnails,
                            onSetDefaultSyncConflictPolicy = dropdownCallbacks.onSetDefaultSyncConflictPolicy,
                            onSetTransferHistoryRetentionDays = dropdownCallbacks.onSetTransferHistoryRetentionDays,
                            onSetSaveTransferConversionHistory = dropdownCallbacks.onSetSaveTransferConversionHistory,
                            onSetExcludePrivateHiddenFromHistory = dropdownCallbacks.onSetExcludePrivateHiddenFromHistory,
                            onSetGenerateHashesWithThumbnails = dropdownCallbacks.onSetGenerateHashesWithThumbnails,
                            onSetThumbHashScopeMode = dropdownCallbacks.onSetThumbHashScopeMode,
                            onSetThumbHashFullReadThreshold = dropdownCallbacks.onSetThumbHashFullReadThreshold,
                            onSetDefaultSyncUseHashVerification = dropdownCallbacks.onSetDefaultSyncUseHashVerification,
                            onSetDefaultSyncIgnoreDuplicateHashFiles = dropdownCallbacks.onSetDefaultSyncIgnoreDuplicateHashFiles,
                            onSetDefaultSameNameDifferentHashPolicy = dropdownCallbacks.onSetDefaultSameNameDifferentHashPolicy,
                        )
                    }
                    if (cat == null || cat == SettingsCategory.AI_MODELS_REMOTE_AI) {
                        AiModelsSettingsSection(
                            settings, installedAiModels, availableAiCapabilities, onSetAiModelSelectionAuto, onSetPreferredAiModel,
                            onSetAllowMobileDataTransfers, onSetAutoTagNewPhotosWhenCharging, onOpenOnnxModelManager, autoTagProgress,
                            onOpenAutoTagLibrary, onPauseAutoTagLibrary, onResumeAutoTagLibrary, onCancelAutoTagLibrary,
                            dropdownCallbacks.onSetRemoteAiReadTimeoutSec, dropdownCallbacks.onSetRemoteAiTierPreference, filterQ
                        )
                        if (cat == SettingsCategory.AI_MODELS_REMOTE_AI || settingsQueryMatches(filterQ, "iopaint", "comfyui", "forge", "snapotter", "whisper", "ollama", "llm", "gemini", "openai", "byok", "cloud ai", "kill switch", "gpu")) {
                            NetworkServersSettingsSection(
                                settings, serverConfigs, endpointSnapshots, serviceQuotas, diagnosticReports, testingServices, orphanedVaultServices,
                                onDismissOrphanedVaultNotice, onSetAllowMobileDataTransfers, onSetAutoUploadExportsEnabled, onSetAutoUploadTargetServiceId,
                                onSetAutoUploadRemotePath, onSetAllowByokCloudAi, onSetHardBlockCloudAi, onSaveServerConfig, onTestTwoTierConnection,
                                onRetryServiceNow, onRecheckLocalIp, onClearServiceCredentials, oauthRedirectUri, onStartOAuthPkceSignIn,
                                onDisconnectOAuthService, showTransferPolicies = false, showAiPrivacyPolicy = true, serviceFilter = { it in AI_REMOTE_SERVICE_IDS }
                            )
                        }
                    }
                    if (cat == null || cat == SettingsCategory.SYSTEM_BACKUP_ABOUT) {
                        SystemBackupAboutSettingsSection(
                            settings, shizukuStatus, shizukuError, rootStatus, rootError, hasAllFilesAccess, onOpenAllFilesAccessSettings,
                            onSetExplorerEnableShizuku, onRequestOrConnectShizuku, onDisconnectShizuku, onSetExplorerEnableRoot,
                            onVerifyAndConnectRoot, onDisconnectRoot, onOpenLanFileServer, onOpenLicenses, backupUiState,
                            onRequestPrivacyUnlock, onExportBackupToUri, onStageBackupImportUri, onDismissPendingBackupImport,
                            onConfirmBackupImport, onConfirmUnattendedBackupImport, onGeneratePqRecoveryKey, onSetPqAutoBackupFolderUri,
                            onSetPqAutoBackupIntervalHours, onSetPqAutoBackupIncludeCredentials, onRunPqBackupNow, onRevokePqPublicKey,
                            automationTokenMasked, onSetExternalAutomationEnabled, onSetAutomationAllowSyncPair, onSetAutomationAllowAiWorkflow,
                            onSetAutomationAllowLocalServer, onCopyAutomationToken, onRotateAutomationToken, filterQ
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
}
