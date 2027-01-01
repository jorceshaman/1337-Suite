package com.danielsapps.suite1337.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagLiveProgress
import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuStatus
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierDiagnosticReport
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthLockoutState
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMusicFolder
import com.danielsapps.suite1337.core.remote.navidrome.OpenSubsonicCapabilities
import com.danielsapps.suite1337.core.remote.oauth.OAuthProviderSpec
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import com.danielsapps.suite1337.core.storage.StorageAnalysisReport
import com.danielsapps.suite1337.core.storage.StorageBucketId
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    initialCategory: SettingsCategory? = null,
    onOpenLicenses: () -> Unit,
    onRerunSetupWizard: (() -> Unit)? = null,
    onOpenOnnxModelManager: ((LocalAiCapability?) -> Unit)? = null,
    autoTagProgress: LibraryAutoTagLiveProgress = LibraryAutoTagLiveProgress(),
    onOpenAutoTagLibrary: (() -> Unit)? = null,
    onPauseAutoTagLibrary: (() -> Unit)? = null,
    onResumeAutoTagLibrary: (() -> Unit)? = null,
    onCancelAutoTagLibrary: (() -> Unit)? = null,
    onOpenLanFileServer: (() -> Unit)? = null,
    onOpenCloudAccounts: (() -> Unit)? = null,
    onOpenFolderSync: (() -> Unit)? = null,
    onOpenThumbnailDatabases: (() -> Unit)? = null,
    onOpenGuidedAddServer: (() -> Unit)? = null,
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
    nextcloudCapabilities: com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilities? = null,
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
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit = { _, onGranted -> onGranted() },
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val installedAiModels by viewModel.installedAiModels.collectAsStateWithLifecycle()
    val availableAiCapabilities by viewModel.availableAiCapabilities.collectAsStateWithLifecycle()
    val folders by viewModel.allFolders.collectAsStateWithLifecycle()
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val storageReport by viewModel.storageReport.collectAsStateWithLifecycle()
    val isScanningStorage by viewModel.isScanningStorage.collectAsStateWithLifecycle()
    val storageStatusMessage by viewModel.storageStatusMessage.collectAsStateWithLifecycle()
    val shizukuStatus by viewModel.shizukuStatus.collectAsStateWithLifecycle()
    val shizukuError by viewModel.shizukuError.collectAsStateWithLifecycle()
    val rootStatus by viewModel.rootStatus.collectAsStateWithLifecycle()
    val rootError by viewModel.rootError.collectAsStateWithLifecycle()
    val hasAllFilesAccess by viewModel.hasAllFilesAccess.collectAsStateWithLifecycle()
    val serverConfigs by viewModel.serverConfigs.collectAsStateWithLifecycle()
    val endpointSnapshots by viewModel.endpointSnapshots.collectAsStateWithLifecycle()
    val serviceQuotas by viewModel.serviceQuotas.collectAsStateWithLifecycle()
    val diagnosticReports by viewModel.diagnosticReports.collectAsStateWithLifecycle()
    val testingServices by viewModel.testingServices.collectAsStateWithLifecycle()
    val orphanedVaultServices by viewModel.orphanedVaultServices.collectAsStateWithLifecycle()
    val backupUiState by viewModel.backupUiState.collectAsStateWithLifecycle()
    val navidromeLockoutState by viewModel.navidromeLockoutState.collectAsStateWithLifecycle()
    val navidromeCapabilities by viewModel.navidromeCapabilities.collectAsStateWithLifecycle()
    val navidromeResolvedUser by viewModel.navidromeResolvedUser.collectAsStateWithLifecycle()
    val navidromeMusicFolders by viewModel.navidromeMusicFolders.collectAsStateWithLifecycle()
    val isLoadingNavidromeFolders by viewModel.isLoadingNavidromeFolders.collectAsStateWithLifecycle()
    val nextcloudCapabilities by viewModel.nextcloudCapabilities.collectAsStateWithLifecycle()
    val isNextcloudLoginPolling by viewModel.isNextcloudLoginPolling.collectAsStateWithLifecycle()
    val jellyfinQuickConnectCode by viewModel.jellyfinQuickConnectCode.collectAsStateWithLifecycle()
    val isJellyfinQuickConnectPolling by viewModel.isJellyfinQuickConnectPolling.collectAsStateWithLifecycle()
    val isJellyfinSigningIn by viewModel.isJellyfinSigningIn.collectAsStateWithLifecycle()
    val isAudiobookshelfSigningIn by viewModel.isAudiobookshelfSigningIn.collectAsStateWithLifecycle()
    val listenBrainzPendingCount by viewModel.listenBrainzPendingCount.collectAsStateWithLifecycle()
    val automationTokenMasked by viewModel.automationTokenMasked.collectAsStateWithLifecycle()
    val markTransientSystemLaunch = LocalMarkTransientSystemLaunch.current

    LaunchedEffect(settings.externalAutomationEnabled) {
        viewModel.refreshAutomationTokenPreview()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshExplorerPrivilegeState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val allFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshExplorerPrivilegeState()
    }

    val exportFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            viewModel.setCustomExportTreeUri(treeUri)
        }
    }

    val soundFontPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { sf2Uri ->
        if (sf2Uri != null) {
            val displayName = runCatching {
                context.contentResolver.query(
                    sf2Uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()
            viewModel.importMidiSoundFont(sf2Uri, displayName)
        }
    }

    val dropdownCallbacks = remember(viewModel) {
        SettingsDropdownCallbacks(
            onSetAppThemeMode = viewModel::setAppThemeMode,
            onSetExplorerBackScrollBehavior = viewModel::setExplorerBackScrollBehavior,
            onSetExplorerViewMode = viewModel::setExplorerViewMode,
            onSetExplorerSort = viewModel::setExplorerSort,
            onSetExplorerRemoteThumbMode = viewModel::setExplorerRemoteThumbMode,
            onSetExplorerShowThumbnails = viewModel::setExplorerShowThumbnails,
            onSetGenerateHashesWithThumbnails = viewModel::setGenerateHashesWithThumbnails,
            onSetThumbHashScopeMode = viewModel::setThumbHashScopeMode,
            onSetThumbHashFullReadThreshold = viewModel::setThumbHashFullReadThreshold,
            onSetDefaultSyncUseHashVerification = viewModel::setDefaultSyncUseHashVerification,
            onSetDefaultSyncIgnoreDuplicateHashFiles = viewModel::setDefaultSyncIgnoreDuplicateHashFiles,
            onSetDefaultSameNameDifferentHashPolicy = viewModel::setDefaultSameNameDifferentHashPolicy,
            onSetMusicReplayGainMode = viewModel::setMusicReplayGainMode,
            onSetMusicCrossfadeSeconds = viewModel::setMusicCrossfadeSeconds,
            onSetMusicPlayerSkin = viewModel::setMusicPlayerSkin,
            onSetMusicVisualizerStyle = viewModel::setMusicVisualizerStyle,
            onSetAudiobookSmartRewindMode = viewModel::setAudiobookSmartRewindMode,
            onSetAudiobookSleepTimerDefaultPreset = viewModel::setAudiobookSleepTimerDefaultPreset,
            onSetAudiobookSleepFadeOutEnabled = viewModel::setAudiobookSleepFadeOutEnabled,
            onSetAudiobookSleepChimeEnabled = viewModel::setAudiobookSleepChimeEnabled,
            onSetAudiobookShakeToExtendEnabled = viewModel::setAudiobookShakeToExtendEnabled,
            onSetAudiobookShakeSensitivity = viewModel::setAudiobookShakeSensitivity,
            onSetAudiobookFaceDownPauseEnabled = viewModel::setAudiobookFaceDownPauseEnabled,
            onSetAudiobookFaceDownAutoResumeEnabled = viewModel::setAudiobookFaceDownAutoResumeEnabled,
            onSetSkipSilenceThresholdMode = viewModel::setSkipSilenceThresholdMode,
            onSetDefaultSyncConflictPolicy = viewModel::setDefaultSyncConflictPolicy,
            onSetTransferHistoryRetentionDays = viewModel::setTransferHistoryRetentionDays,
            onSetSaveTransferConversionHistory = viewModel::setSaveTransferConversionHistory,
            onSetExcludePrivateHiddenFromHistory = viewModel::setExcludePrivateHiddenFromHistory,
            onSetSubfolderGroupingMaxDepth = viewModel::setSubfolderGroupingMaxDepth,
            onSetFolderDetailSubfolderLayout = viewModel::setFolderDetailSubfolderLayout,
            onSetRemoteAiReadTimeoutSec = viewModel::setRemoteAiReadTimeoutSec,
            onSetRemoteAiTierPreference = viewModel::setRemoteAiTierPreference,
            onSetRadioHeadsetPauseBehavior = viewModel::setRadioHeadsetPauseBehavior,
            onSetRadioHideStationLogos = viewModel::setRadioHideStationLogos,
            onSetShowVideosInAndroidAuto = viewModel::setShowVideosInAndroidAuto,
            onSetAutoVoiceFocusInCar = viewModel::setAutoVoiceFocusInCar,
            onSetIncludeUnlockedHiddenInAndroidAuto = viewModel::setIncludeUnlockedHiddenInAndroidAuto,
            onSetOpenedMediaBrightnessMode = viewModel::setOpenedMediaBrightnessMode,
            onSetOpenedMediaCustomBrightnessPercent = viewModel::setOpenedMediaCustomBrightnessPercent,
            onSetVideoHorizontalDragSeekEnabled = viewModel::setVideoHorizontalDragSeekEnabled,
            onSetAllowVolumeKeyBoostOver100 = viewModel::setAllowVolumeKeyBoostOver100
        )
    }

    SettingsScreenContent(
        initialCategory = initialCategory,
        settings = settings,
        dropdownCallbacks = dropdownCallbacks,
        installedAiModels = installedAiModels,
        availableAiCapabilities = availableAiCapabilities,
        folders = folders,
        query = query,
        storageReport = storageReport,
        isScanningStorage = isScanningStorage,
        storageStatusMessage = storageStatusMessage,
        onQueryChange = viewModel::setSearchQuery,
        onRefreshStorage = viewModel::refreshStorageReport,
        onClearStorageBucket = viewModel::clearStorageBucket,
        onClearAllSafeCaches = viewModel::clearAllSafeCaches,
        onPickCustomExportFolder = { exportFolderPicker.launch(null) },
        onResetExportFolder = viewModel::resetExportDestinationToDefault,
        onSaveFilenameTemplate = viewModel::setExportFilenameTemplate,
        onSelectCollisionRule = viewModel::setExportCollisionRule,
        onSetRequirePrivacyAuth = { enabled ->
            if (!enabled && settings.requirePrivacyAuth) {
                onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_disable_lock)) {
                    viewModel.setRequirePrivacyAuth(false)
                }
            } else {
                viewModel.setRequirePrivacyAuth(enabled)
            }
        },
        onRerunSetupWizard = onRerunSetupWizard,
        onSetAiModelSelectionAuto = viewModel::setAiModelSelectionAuto,
        onSetPreferredAiModel = viewModel::setPreferredAiModelForCapability,
        onSetAllowMobileDataTransfers = viewModel::setAllowMobileDataTransfers,
        onSetAutoTagNewPhotosWhenCharging = viewModel::setAutoTagNewPhotosWhenCharging,
        onOpenOnnxModelManager = onOpenOnnxModelManager,
        autoTagProgress = autoTagProgress,
        onOpenAutoTagLibrary = onOpenAutoTagLibrary,
        onPauseAutoTagLibrary = onPauseAutoTagLibrary,
        onResumeAutoTagLibrary = onResumeAutoTagLibrary,
        onCancelAutoTagLibrary = onCancelAutoTagLibrary,
        onSetShowAllFeatures = viewModel::setShowAllFeatures,
        onSetFeatureEnabled = viewModel::setFeatureEnabled,
        onResetHiddenFeatures = viewModel::resetHiddenFeatures,
        onSetDefaultStartDestination = viewModel::setDefaultStartDestination,
        onSetDrawerSectionOrder = viewModel::setDrawerSectionOrder,
        onSetDrawerSubItemOrder = viewModel::setDrawerSubItemOrder,
        onResetNavigationOrder = viewModel::resetNavigationOrder,
        onSetFeatureIdEnabled = viewModel::setFeatureIdEnabled,
        onSetFeatureIdsEnabled = viewModel::setFeatureIdsEnabled,
        onSetViewMode = viewModel::setViewMode,
        onSetGridColumns = viewModel::setGridColumns,
        onSetFolderGridColumns = viewModel::setFolderGridColumns,
        onSetMediaGridColumns = viewModel::setMediaGridColumns,
        onSetThumbnailFitMode = viewModel::setThumbnailFitMode,
        onAddNomediaSafTree = viewModel::addNomediaSafTree,
        onRefreshGalleryMedia = viewModel::refreshGalleryMedia,
        onSetSortOption = viewModel::setSortOption,
        onSetCollapseSystemAudioFolders = viewModel::setCollapseSystemAudioFolders,
        onSetCollapseNestedFolderTrees = viewModel::setCollapseNestedFolderTrees,
        onSetShowHiddenFolders = { enabled ->
            if (enabled && settings.requirePrivacyAuth) {
                onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                    viewModel.setShowHiddenFolders(true)
                }
            } else {
                viewModel.setShowHiddenFolders(enabled)
            }
        },
        onSetHiddenFoldersAutoHidePolicy = viewModel::setHiddenFoldersAutoHidePolicy,
        onSetLanGalleryVisibilityPolicy = viewModel::setLanGalleryVisibilityPolicy,
        onSetVideoControlsAutoHideSeconds = viewModel::setVideoControlsAutoHideSeconds,
        onSetRecycleBinEnabled = viewModel::setRecycleBinEnabled,
        onSetRecycleBinRetentionDays = viewModel::setRecycleBinRetentionDays,
        onSetProtectedFolder = viewModel::setProtectedFolder,
        onResetFolderFilters = viewModel::resetFolderFilters,
        onSetDefaultVideoCodec = viewModel::setDefaultVideoCodec,
        onSetDefaultAudioCodec = viewModel::setDefaultAudioCodec,
        onSetDefaultImageFormat = viewModel::setDefaultImageFormat,
        onSetStrictSizeCapDefault = viewModel::setStrictSizeCapDefault,
        onSetSaveSmartShareToGalleryDefault = viewModel::setSaveSmartShareToGalleryDefault,
        onSetEnableCustomFfmpegConsole = viewModel::setEnableCustomFfmpegConsole,
        onSetDefaultPlayerEngine = viewModel::setDefaultPlayerEngine,
        onSetAutoPipEnabled = viewModel::setAutoPipEnabled,
        onSetBackgroundAudioEnabled = viewModel::setBackgroundAudioEnabled,
        onPickMidiSoundFont = { soundFontPicker.launch(arrayOf("*/*")) },
        onClearMidiSoundFont = viewModel::clearMidiSoundFont,
        onSetScanExactDuplicatesDefault = viewModel::setScanExactDuplicatesDefault,
        onSetScanSimilarPhotosDefault = viewModel::setScanSimilarPhotosDefault,
        onSetScanCorruptFilesDefault = viewModel::setScanCorruptFilesDefault,
        onSetDeepCorruptDecodeDefault = viewModel::setDeepCorruptDecodeDefault,
        onSetDefaultDuplicateStrategy = viewModel::setDefaultDuplicateStrategy,
        onOpenLicenses = onOpenLicenses,
        shizukuStatus = shizukuStatus,
        shizukuError = shizukuError,
        rootStatus = rootStatus,
        rootError = rootError,
        hasAllFilesAccess = hasAllFilesAccess,
        onOpenAllFilesAccessSettings = {
            markTransientSystemLaunch()
            runCatching {
                allFilesLauncher.launch(LocalDirectFileSystem.createAllFilesAccessIntent(context.packageName))
            }.onFailure {
                runCatching {
                    allFilesLauncher.launch(LocalDirectFileSystem.createFallbackAllFilesAccessIntent())
                }
            }
        },
        onSetExplorerEnableShizuku = viewModel::setExplorerEnableShizuku,
        onRequestOrConnectShizuku = viewModel::requestOrConnectShizuku,
        onDisconnectShizuku = viewModel::disconnectShizuku,
        onSetExplorerEnableRoot = viewModel::setExplorerEnableRoot,
        onVerifyAndConnectRoot = viewModel::verifyAndConnectRoot,
        onDisconnectRoot = viewModel::disconnectRoot,
        onOpenLanFileServer = onOpenLanFileServer,
        serverConfigs = serverConfigs,
        endpointSnapshots = endpointSnapshots,
        serviceQuotas = serviceQuotas,
        diagnosticReports = diagnosticReports,
        testingServices = testingServices,
        orphanedVaultServices = orphanedVaultServices,
        onDismissOrphanedVaultNotice = viewModel::dismissOrphanedVaultNotice,
        onSetAutoUploadExportsEnabled = viewModel::setAutoUploadExportsEnabled,
        onSetAutoUploadTargetServiceId = viewModel::setAutoUploadTargetServiceId,
        onSetAutoUploadRemotePath = viewModel::setAutoUploadRemotePath,
        onSetAllowByokCloudAi = viewModel::setAllowByokCloudAi,
        onSetHardBlockCloudAi = viewModel::setHardBlockCloudAi,
        onSaveServerConfig = viewModel::saveServerConfig,
        onTestTwoTierConnection = viewModel::testTwoTierConnection,
        onRetryServiceNow = viewModel::retryServiceNow,
        onRecheckLocalIp = viewModel::recheckLocalIp,
        onClearServiceCredentials = viewModel::clearServiceCredentials,
        oauthRedirectUri = viewModel.oauthRedirectUri,
        onStartOAuthPkceSignIn = { draft -> viewModel.startOAuthPkceSignIn(context, draft) },
        onDisconnectOAuthService = viewModel::disconnectOAuthService,
        onOpenCloudAccounts = onOpenCloudAccounts,
        onOpenFolderSync = onOpenFolderSync,
        onOpenThumbnailDatabases = onOpenThumbnailDatabases,
        onOpenGuidedAddServer = onOpenGuidedAddServer,
        navidromeLockoutState = navidromeLockoutState,
        navidromeCapabilities = navidromeCapabilities,
        navidromeResolvedUser = navidromeResolvedUser,
        navidromeMusicFolders = navidromeMusicFolders,
        isLoadingNavidromeFolders = isLoadingNavidromeFolders,
        onLoadNavidromeFolders = viewModel::loadNavidromeMusicFolders,
        onManualRetryNavidromeAuth = viewModel::manualRetryNavidromeAuth,
        onSetNavidromeWifiQuality = viewModel::setNavidromeWifiStreamQuality,
        onSetNavidromeRemoteQuality = viewModel::setNavidromeRemoteStreamQuality,
        onSetStreamReadAheadBufferSec = viewModel::setStreamReadAheadBufferSec,
        onSetNavidromeOfflineCacheCapGb = viewModel::setNavidromeOfflineCacheCapGb,
        nextcloudCapabilities = nextcloudCapabilities,
        isNextcloudLoginPolling = isNextcloudLoginPolling,
        onStartNextcloudLoginFlow = { draft -> viewModel.startNextcloudLoginFlowV2(context, draft) },
        onCancelNextcloudLoginFlow = viewModel::cancelNextcloudLoginFlowV2,
        onConnectNextcloudMusicSubsonic = viewModel::connectNextcloudMusicSubsonic,
        onOpenNextcloudNotes = onOpenNextcloudNotes,
        jellyfinQuickConnectCode = jellyfinQuickConnectCode,
        isJellyfinQuickConnectPolling = isJellyfinQuickConnectPolling,
        isJellyfinSigningIn = isJellyfinSigningIn,
        onSignInJellyfinByName = viewModel::signInJellyfinByName,
        onStartJellyfinQuickConnect = viewModel::startJellyfinQuickConnect,
        onCancelJellyfinQuickConnect = viewModel::cancelJellyfinQuickConnect,
        onSetJellyfinRemoteMaxBitrateMbps = viewModel::setJellyfinRemoteMaxBitrateMbps,
        onSetJellyfinRemoteMaxResolutionHeight = viewModel::setJellyfinRemoteMaxResolutionHeight,
        onSetJellyfinOfflineCacheCapGb = viewModel::setJellyfinOfflineCacheCapGb,
        isAudiobookshelfSigningIn = isAudiobookshelfSigningIn,
        onSignInAudiobookshelf = viewModel::signInAudiobookshelf,
        onSetAudiobookshelfOfflineCacheCapGb = viewModel::setAudiobookshelfOfflineCacheCapGb,
        listenBrainzPendingCount = listenBrainzPendingCount,
        onSaveAndValidateListenBrainz = viewModel::saveAndValidateListenBrainz,
        onFlushListenBrainzPending = viewModel::flushListenBrainzPending,
        onClearListenBrainzCredentials = viewModel::clearListenBrainzCredentials,
        activeRemoteServices = activeRemoteServices,
        onOpenMusicSurface = onOpenMusicSurface,
        onSetMusicSourceFilter = viewModel::setMusicSourceFilter,
        onResetMusicCatalogScope = viewModel::resetMusicCatalogScope,
        backupUiState = backupUiState,
        onRequestPrivacyUnlock = onRequestPrivacyUnlock,
        onExportBackupToUri = viewModel::exportSuiteBackupToUri,
        onStageBackupImportUri = viewModel::stageSuiteBackupImportUri,
        onDismissPendingBackupImport = viewModel::dismissPendingBackupImport,
        onConfirmBackupImport = viewModel::confirmSuiteBackupImport,
        onConfirmUnattendedBackupImport = viewModel::confirmUnattendedBackupImport,
        onGeneratePqRecoveryKey = viewModel::generateAndSavePqRecoveryKey,
        onSetPqAutoBackupFolderUri = viewModel::setUnattendedAutoBackupFolderUri,
        onSetPqAutoBackupIntervalHours = viewModel::setUnattendedAutoBackupIntervalHours,
        onSetPqAutoBackupIncludeCredentials = viewModel::setUnattendedAutoBackupIncludeCredentials,
        onRunPqBackupNow = viewModel::runUnattendedBackupNow,
        onRevokePqPublicKey = viewModel::revokeUnattendedPqPublicKey,
        automationTokenMasked = automationTokenMasked,
        onSetExternalAutomationEnabled = viewModel::setExternalAutomationEnabled,
        onSetAutomationAllowSyncPair = viewModel::setAutomationAllowSyncPair,
        onSetAutomationAllowAiWorkflow = viewModel::setAutomationAllowAiWorkflow,
        onSetAutomationAllowLocalServer = viewModel::setAutomationAllowLocalServer,
        onCopyAutomationToken = viewModel::copyAutomationToken,
        onRotateAutomationToken = viewModel::rotateAutomationToken,
        onBack = onBack
    )
}

