package com.danielsapps.suite1337.core.di

import android.content.ComponentCallbacks2
import android.content.Context
import android.net.Uri
import coil3.ImageLoader
import com.danielsapps.suite1337.core.ai.enhancer.AiImageEnhancerEngine
import com.danielsapps.suite1337.core.ai.enhancer.CustomModelConverter
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintApiClient
import com.danielsapps.suite1337.core.ai.local.AutoTagWorkScheduler
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.local.OnnxModelDownloadManager
import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.providers.GeminiCloudByokAdapter
import com.danielsapps.suite1337.core.ai.providers.OpenAiCompatibleByokAdapter
import com.danielsapps.suite1337.core.ai.providers.SelfHostedVisionLlmAdapter
import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiApiClient
import com.danielsapps.suite1337.core.ai.remote.comfyui.SdWebUiForgeApiClient
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterApiClient
import com.danielsapps.suite1337.core.ai.speech.OnnxSpeechTranscriber
import com.danielsapps.suite1337.core.ai.speech.OpenAiCompatibleAiAdapter
import com.danielsapps.suite1337.core.ai.speech.SpeechSubtitleCoordinator
import com.danielsapps.suite1337.core.ai.stems.OnnxAudioStemSeparator
import com.danielsapps.suite1337.core.ai.stems.StemSeparationCoordinator
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagCoordinator
import com.danielsapps.suite1337.core.automation.ExternalAutomationManager
import com.danielsapps.suite1337.core.automation.SuiteShortcutManager
import com.danielsapps.suite1337.core.backup.SuiteBackupManager
import com.danielsapps.suite1337.core.conversion.FormatConversionExecutor
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultManager
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.host.LocalFileServerController
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.explorer.provider.SuiteDocumentsProvider
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataAnalyzer
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.FolderMediaClassifier
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRepository
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFilterPreferences
import com.danielsapps.suite1337.core.gallery.MediaHealthScanner
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.MediaUriMigrationCoordinator
import com.danielsapps.suite1337.core.gallery.OfflineMediaSearchEngine
import com.danielsapps.suite1337.core.gallery.OfflinePlacesClusterer
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.places.NonDestructivePhotoGeotagger
import com.danielsapps.suite1337.core.gallery.places.OfflineGeoNamesReverseGeocoder
import com.danielsapps.suite1337.core.media.FfmpegEngine
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaStreamInspector
import com.danielsapps.suite1337.core.media.MotionPhotoExtractor
import com.danielsapps.suite1337.core.media.UnfinalizedMp4Recoverer
import com.danielsapps.suite1337.core.media.dsp.ChannelBalanceAndGainAudioProcessor
import com.danielsapps.suite1337.core.media.photo.CollageRenderer
import com.danielsapps.suite1337.core.media.photo.LayerCompositor
import com.danielsapps.suite1337.core.media.photo.PhotoStitchSplitProcessor
import com.danielsapps.suite1337.core.media.photo.SvgAndAnimatedFrameProcessor
import com.danielsapps.suite1337.core.media.photo.WatermarkBorderProcessor
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import com.danielsapps.suite1337.core.music.dsp.ParametricEqAndBs2bAudioProcessor
import com.danielsapps.suite1337.core.music.dsp.UsbDacBitPerfectController
import com.danielsapps.suite1337.core.music.library.MusicCatalogRepository
import com.danielsapps.suite1337.core.music.lyrics.LyricsRepository
import com.danielsapps.suite1337.core.music.podcasts.GpodderSyncEngine
import com.danielsapps.suite1337.core.music.podcasts.PodcastFeedClient
import com.danielsapps.suite1337.core.music.podcasts.PodcastRepository
import com.danielsapps.suite1337.core.music.podcasts.PodcastWorkScheduler
import com.danielsapps.suite1337.core.music.stats.ListenBrainzScrobbleManager
import com.danielsapps.suite1337.core.music.tags.AudioTagRepository
import com.danielsapps.suite1337.core.music.tags.CoverArtGrabberClient
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.player.PlaybackAudioEffectsController
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.player.PlaylistStore
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfApiClient
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfOfflineCacheManager
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfSessionSyncManager
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfTransferExecutor
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.remote.documents.OpdsCatalogClient
import com.danielsapps.suite1337.core.remote.documents.OpdsTransferExecutor
import com.danielsapps.suite1337.core.remote.documents.PaperlessNgxApiClient
import com.danielsapps.suite1337.core.remote.immich.CompositeRemoteTransferExecutor
import com.danielsapps.suite1337.core.remote.immich.ImmichApiClient
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.immich.ImmichSyncStorageProvider
import com.danielsapps.suite1337.core.remote.immich.ImmichTransferExecutor
import com.danielsapps.suite1337.core.remote.immich.ImmichWorkingCacheManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinApiClient
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinOfflineDownloadManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinProgressSyncManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinTransferExecutor
import com.danielsapps.suite1337.core.remote.localsend.LocalSendController
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeApiClient
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthCircuitBreaker
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeInteractionSyncManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeOfflineCacheManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSyncEngine
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeTransferExecutor
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNotesRepository
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.LocalStorageSyncProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.sync.FolderSyncEngine
import com.danielsapps.suite1337.core.remote.sync.FolderSyncRunStatus
import com.danielsapps.suite1337.core.remote.sync.FolderSyncWorkScheduler
import com.danielsapps.suite1337.core.remote.sync.SyncProfile
import com.danielsapps.suite1337.core.remote.sync.toDomain
import com.danielsapps.suite1337.core.remote.transfer.AndroidStatFsSpaceProbe
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import com.danielsapps.suite1337.core.remote.transfer.TransfersShortcutSummary
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.scheduler.AvailableRamGate
import com.danielsapps.suite1337.core.scheduler.MultiLaneJobScheduler
import com.danielsapps.suite1337.core.security.SecretVault
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.AppVisibilitySessionObserver
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.core.settings.HiddenSessionTaskWatcherService
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.share.IncomingShareBatch
import com.danielsapps.suite1337.core.share.IncomingShareRouter
import com.danielsapps.suite1337.core.share.ShareDispatcher
import com.danielsapps.suite1337.core.share.SmartShareOptimizer
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.storage.StorageCacheAnalyzer
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.raw.RawDevelopEngine
import com.danielsapps.suite1337.core.workflow.WorkflowExecutionEngine
import com.danielsapps.suite1337.core.workflow.WorkflowPresetRepository
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.AppDatabase
import com.danielsapps.suite1337.data.local.DatabaseRetentionPruner
import com.danielsapps.suite1337.data.presets.PresetRepository
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import com.danielsapps.suite1337.ui.widgets.SuiteMusicWidgetUpdater
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    private val appContext: Context = context.applicationContext
    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deferredMaintenanceStarted = AtomicBoolean(false)
    private val hiddenSessionWatcherStarted = AtomicBoolean(false)
    private val surfaceLodTrimCallbacks = CopyOnWriteArrayList<(Int) -> Unit>()

    // Passive zero-allocation root UI state holders (zero cold-start DB/Keystore touch).
    private val _queueBadgeSummaryFlow = MutableStateFlow(QueueBadgeSummary())
    val queueBadgeSummaryFlow: StateFlow<QueueBadgeSummary> = _queueBadgeSummaryFlow.asStateFlow()
    private val _transfersShortcutSummaryFlow = MutableStateFlow(TransfersShortcutSummary())
    val transfersShortcutSummaryFlow: StateFlow<TransfersShortcutSummary> = _transfersShortcutSummaryFlow.asStateFlow()
    private val _passiveAudioSessionFlow = MutableStateFlow(FolderAudioSessionState())
    val passiveAudioSessionFlow: StateFlow<FolderAudioSessionState> = _passiveAudioSessionFlow.asStateFlow()
    private val _passiveIncomingShareBatchFlow = MutableStateFlow<IncomingShareBatch?>(null)
    val passiveIncomingShareBatchFlow: StateFlow<IncomingShareBatch?> = _passiveIncomingShareBatchFlow.asStateFlow()
    private val _configuredRemoteServicesFlow = MutableStateFlow<Set<RemoteServiceId>>(emptySet())
    val configuredRemoteServicesFlow: StateFlow<Set<RemoteServiceId>> = _configuredRemoteServicesFlow.asStateFlow()
    private val _passiveAiCapabilitiesFlow = MutableStateFlow<Set<LocalAiCapability>>(emptySet())
    val passiveAiCapabilitiesFlow: StateFlow<Set<LocalAiCapability>> = _passiveAiCapabilitiesFlow.asStateFlow()
    private val _passiveInstalledAiModelsFlow = MutableStateFlow<List<LocalAiModelState>>(emptyList())
    val passiveInstalledAiModelsFlow: StateFlow<List<LocalAiModelState>> = _passiveInstalledAiModelsFlow.asStateFlow()
    private val _localJobsRunningAndQueued = MutableStateFlow(0 to 0)
    private val _remoteTransfersRunningAndQueued = MutableStateFlow(0 to 0)
    private val _editConversionRunningAndQueued = MutableStateFlow(0 to 0)
    private val _syncActiveCount = MutableStateFlow(0)

    internal val media = AppContainerMediaWiring(
        appContext, maintenanceScope, this, _passiveAudioSessionFlow, _passiveIncomingShareBatchFlow
    )
    internal val remote = AppContainerRemoteWiring(
        appContext, maintenanceScope, this, _configuredRemoteServicesFlow, _remoteTransfersRunningAndQueued, _transfersShortcutSummaryFlow
    )
    internal val aiAndSync = AppContainerAiAndSyncWiring(
        appContext, maintenanceScope, this, _passiveAiCapabilitiesFlow, _passiveInstalledAiModelsFlow, _localJobsRunningAndQueued, _syncActiveCount
    )
    internal val radioAndCast = AppContainerRadioAndCastWiring(appContext, maintenanceScope, this)

    init {
        maintenanceScope.launch {
            combine(_localJobsRunningAndQueued, _remoteTransfersRunningAndQueued, _editConversionRunningAndQueued, _syncActiveCount) { local, remoteCounts, editCounts, syncActive ->
                val running = local.first + remoteCounts.first + editCounts.first + syncActive
                val queued = local.second + remoteCounts.second + editCounts.second
                QueueBadgeSummary(runningCount = running, queuedCount = queued, activeCount = running + queued)
            }.collect { _queueBadgeSummaryFlow.value = it }
        }
    }

    private val appDatabaseLazy = lazy { AppDatabase.create(appContext) }
    val appDatabase: AppDatabase get() = appDatabaseLazy.value
    val isAppDatabaseInitialized: Boolean get() = appDatabaseLazy.isInitialized()

    val privacyLockManager: PrivacyLockManager by lazy { PrivacyLockManager() }
    val notificationDeepLinkCoordinator = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkCoordinator()
    val pendingQueueFocusFlow = MutableStateFlow<Triple<com.danielsapps.suite1337.ui.transfer.QueueHubTab, String?, String>?>(null)
    val pendingFolderSyncFocusFlow = MutableStateFlow<Pair<String?, String>?>(null)
    val pendingFolderSyncOpenConflictsFlow = MutableStateFlow<String?>(null)

    val appSettingsPreferences: AppSettingsPreferences by lazy {
        AppSettingsPreferences(
            context = appContext,
            folderTagDaoProvider = { appDatabase.folderTagDao() },
            favoriteMediaDaoProvider = { appDatabase.favoriteMediaDao() },
            isPrivacyUnlockedFlow = privacyLockManager.isUnlocked
        )
    }

    private val exportDestinationManagerLazy = lazy {
        ExportDestinationManager(
            context = appContext,
            settingsPreferences = appSettingsPreferences,
            serverConfigRepositoryProvider = { serverConfigRepository }
        ).apply {
            unifiedTransferRegistry = this@AppContainer.unifiedTransferRegistry
            registerExportCompletionHook { event ->
                if (appSettingsPreferences.settingsState.value.autoUploadExportsEnabled) {
                    remoteTransferQueue.autoUploadExportHook.onExportCompleted(event)
                }
            }
        }
    }
    val exportDestinationManager: ExportDestinationManager get() = exportDestinationManagerLazy.value

    val scopedMediaStorage: ScopedMediaStorage by lazy { ScopedMediaStorage(appContext, exportDestinationManager) }
    val gallerySelectionHolder: GallerySelectionHolder by lazy { GallerySelectionHolder() }

    val activityHistoryRepository: ActivityHistoryRepository by lazy {
        ActivityHistoryRepository(appDatabase.activityHistoryDao(), File(appContext.filesDir, "activity_payloads"))
    }
    val databaseRetentionPruner: DatabaseRetentionPruner by lazy {
        DatabaseRetentionPruner(activityHistoryRepository, appDatabase.serviceUsageDao(), appDatabase.remoteTransferDao(), jobQueueRepository, appContext.filesDir)
    }

    fun notifyServerCredentialsSavedForTransfers(serverId: String) {
        if (!isUnifiedTransferRegistryInitialized && !appContext.getDatabasePath(AppDatabase.DB_NAME).exists()) return
        maintenanceScope.launch { runCatching { unifiedTransferRegistry.onServerCredentialsSaved(serverId) } }
    }

    private data class SettingsTriggerSlice(
        val autoTagNewPhotosWhenCharging: Boolean,
        val showAllFeatures: Boolean,
        val hiddenFeatureIds: Set<String>,
        val allowByokCloudAi: Boolean,
        val hardBlockCloudAi: Boolean,
        val allowMobileDataTransfers: Boolean,
        val idleScreenshotOcrIndexingEnabled: Boolean
    )

    private fun reconcileFolderSyncSchedules(
        profiles: List<SyncProfile>,
        settings: AppSettings,
        configs: Map<RemoteServiceId, RemoteServiceConfig>
    ) {
        val folderSyncVisible = settings.isFeatureVisible(AppFeature.FOLDER_SYNC)
        val activeProfiles = mutableListOf<SyncProfile>()
        profiles.forEach { profile ->
            val svc = profile.remoteServiceId
            val targetActive = svc == null || configs[svc]?.isActivelyConfigured(settings) == true
            if (!folderSyncVisible || !targetActive) FolderSyncWorkScheduler.cancelProfileSync(appContext, profile.profileId)
            else activeProfiles += profile
        }
        FolderSyncWorkScheduler.resyncAllPeriodicWorks(appContext, activeProfiles, settings.allowMobileDataTransfers)
    }

    fun runDeferredMaintenanceIfNeeded() {
        if (!deferredMaintenanceStarted.compareAndSet(false, true)) return
        maintenanceScope.launch {
            val initialSettings = runCatching { appSettingsPreferences.awaitLoadedSettings() }.getOrDefault(appSettingsPreferences.settingsState.value)
            runCatching { appSettingsPreferences.syncFolderTagsToRoomIfNeeded() }
            runCatching {
                scopedMediaStorage.cleanupStaleScratchFiles(); scopedMediaStorage.cleanupStaleSmartShareFiles()
                scopedMediaStorage.cleanupStaleIncomingShareFiles(); scopedMediaStorage.cleanupStaleExternalHandoffFiles()
                scopedMediaStorage.cleanupStaleImmichWorkingCacheFiles(); apkPackageInstallerCoordinator.pruneExpiredStagingOnStartup()
            }
            launch { runCatching { runLegacyThumbCacheMigration() } }
            launch { runCatching { AppContainerLanGalleryWiring.runStartupLanAndThumbRepair(this@AppContainer) } }
            if (File(appContext.filesDir, "recycle_bin").exists()) runCatching { recycleBinManager.purgeExpired(initialSettings.recycleBinRetentionDays) }
            runCatching { temporarySmsRoleController.releaseAndDisableComponents(forceDisable = false) }
            val dbExists = appContext.getDatabasePath(AppDatabase.DB_NAME).exists()
            if (dbExists) {
                runCatching { databaseRetentionPruner.pruneAll() }; runCatching { foregroundServiceQuotaTracker.closeDanglingSessionsAsync() }
                jobQueueRepository; unifiedTransferRegistry; runCatching { storageCacheAnalyzer.sweepOrphanedPartAndTempDataFiles() }
            }

            val remoteRelevant = initialSettings.hasAnyVisibleRemoteOrSyncFeature()
            var remoteMonitorsAttached = false
            fun attachRemoteCallbacksIfNeeded() {
                if (remoteMonitorsAttached) return
                remoteMonitorsAttached = true
                remoteTransferQueue.onSyncConstraintsUpdated = { allowMobile ->
                    runCatching {
                        val s = appSettingsPreferences.awaitLoadedSettings()
                        val configs = runCatching { serverConfigRepository.awaitLoadedConfigs() }.getOrDefault(emptyMap())
                        val profiles = appDatabase.folderSyncDao().getAllProfiles().map { it.toDomain() }
                        reconcileFolderSyncSchedules(profiles, s.copy(allowMobileDataTransfers = allowMobile), configs)
                    }
                }
                networkChangeMonitor.registerWakeQueueListener { topology ->
                    if (!topology.hasAnyNetwork) return@registerWakeQueueListener
                    runCatching {
                        val s = appSettingsPreferences.awaitLoadedSettings()
                        val configs = runCatching { serverConfigRepository.awaitLoadedConfigs() }.getOrDefault(emptyMap())
                        if (configs[RemoteServiceId.NAVIDROME]?.isActivelyConfigured(s) == true && !navidromeAuthCircuitBreaker.isTripped) {
                            launch { runCatching { navidromeInteractionSyncManager.flushPendingQueue() } }
                        }
                        if (configs[RemoteServiceId.JELLYFIN]?.isActivelyConfigured(s) == true) {
                            launch { runCatching { jellyfinProgressSyncManager.flushPendingQueue() } }
                        }
                        if (configs[RemoteServiceId.AUDIOBOOKSHELF]?.isActivelyConfigured(s) == true) {
                            launch { runCatching { audiobookshelfSessionSyncManager.flushPendingQueue() } }
                        }
                        if (configs[RemoteServiceId.LISTENBRAINZ]?.isActivelyConfigured(s) == true) {
                            launch { runCatching { listenBrainzScrobbleManager.flushPendingQueue() } }
                        }
                        if (configs[RemoteServiceId.GPODDER]?.isActivelyConfigured(s) == true) {
                            launch { runCatching { gpodderSyncEngine.syncNow() } }
                        }
                        if (!s.isFeatureVisible(AppFeature.FOLDER_SYNC)) return@registerWakeQueueListener
                        val profiles = appDatabase.folderSyncDao().getAllProfiles().map { it.toDomain() }
                        profiles.filter { p ->
                            p.isEnabled && (p.remoteServiceId == null || configs[p.remoteServiceId]?.isActivelyConfigured(s) == true)
                        }.forEach { profile ->
                            val waitingTier1 = profile.lastSyncStatus == FolderSyncRunStatus.DEFERRED_TIER1 &&
                                topology.hasLanOrVpn &&
                                profile.remoteServiceId?.let { svc ->
                                    twoTierEndpointResolver.getSnapshot(svc).state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL
                                } == true
                            val waitingWifi = profile.lastSyncStatus == FolderSyncRunStatus.WAITING_WIFI && topology.isUnmetered
                            if (waitingTier1 || waitingWifi) {
                                FolderSyncWorkScheduler.enqueueImmediateSync(appContext, profile, s.allowMobileDataTransfers, isManualTrigger = false)
                            }
                        }
                    }
                }
            }

            if (remoteRelevant) {
                val initialConfigs = runCatching { serverConfigRepository.awaitLoadedConfigs() }.getOrDefault(emptyMap())
                val activeConfigs = initialConfigs.values.filter { cfg -> cfg.isActivelyConfigured(initialSettings) }
                if (activeConfigs.isNotEmpty()) {
                    attachRemoteCallbacksIfNeeded()
                    networkChangeMonitor.start()
                    activeConfigs.forEach { cfg -> launch { warmRemoteService(cfg) } }
                    runCatching {
                        val syncProfiles = appDatabase.folderSyncDao().getAllProfiles().map { it.toDomain() }
                        reconcileFolderSyncSchedules(syncProfiles, initialSettings, initialConfigs)
                    }
                }
            }

            appSettingsPreferences.settingsFlow
                .map { s ->
                    SettingsTriggerSlice(s.autoTagNewPhotosWhenCharging, s.showAllFeatures, s.hiddenFeatureIds, s.allowByokCloudAi, s.hardBlockCloudAi, s.allowMobileDataTransfers, s.idleScreenshotOcrIndexingEnabled) to s
                }
                .distinctUntilChangedBy { (slice, _) -> slice }
                .collect { (_, settings) ->
                    runCatching {
                        AutoTagWorkScheduler.syncChargingAutoTagWorker(
                            appContext, settings.autoTagNewPhotosWhenCharging && settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)
                        )
                    }
                    runCatching {
                        com.danielsapps.suite1337.core.ai.local.ScreenshotOcrWorkScheduler.syncIdleWorker(
                            appContext, settings.idleScreenshotOcrIndexingEnabled && settings.isFeatureVisible(AppFeature.LOCAL_AI_OCR)
                        )
                    }
                    if (!settings.isFeatureVisible(AppFeature.PODCASTS)) PodcastWorkScheduler.cancel(appContext)
                    if (!settings.isFeatureVisible(AppFeature.INTERNET_RADIO)) radioAndCast.cancelDisabledRadioFeatures(); radioAndCast.syncVolumeBoosterFeatureVisibility(settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER))
                    if (!settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP) && isLocalSendControllerInitialized) localSendController.stopAll()
                    val appManagerEnabled = settings.isFeatureVisible(AppFeature.APP_MANAGER)
                    val permPilotEnabled = settings.isFeatureVisible(AppFeature.PERMISSION_PILOT)
                    val smartOpenEnabled = settings.isFeatureVisible(AppFeature.SMART_OPEN_WITH)
                    if (!smartOpenEnabled) {
                        runCatching { smartOpenAliasController.disableAllAliases() }
                    } else if (smartOpenRulesRepository.hasPersistedConfigFile() || appManagerWiring.isSmartOpenRulesRepositoryInitialized) {
                        runCatching {
                            val enabledCats = smartOpenRulesRepository.awaitLoadedConfig().enabledCategories()
                            smartOpenAliasController.reconcileAliases(enabledCats, isFeatureVisible = true)
                        }
                    }
                    com.danielsapps.suite1337.core.system.appbackup.PackageUpdateEventReceiver.syncEnabledState(appContext, appManagerEnabled || permPilotEnabled)
                    if (!appManagerEnabled) com.danielsapps.suite1337.core.system.appbackup.AppBackupWorkScheduler.cancelAllAutoBackups(appContext)
                    if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) || !settings.isFeatureVisible(AppFeature.SYSTEM_MAID)) {
                        com.danielsapps.suite1337.core.system.maid.SystemMaidWorkScheduler.cancel(appContext)
                    }
                    if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) || !settings.isFeatureVisible(AppFeature.SMS_CALL_BACKUP)) {
                        runCatching { temporarySmsRoleController.releaseAndDisableComponents(forceDisable = true) }
                        com.danielsapps.suite1337.core.backup.telephony.TelephonyBackupWorkScheduler.cancel(appContext)
                    }
                    if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) || !settings.isFeatureVisible(AppFeature.WATCH_FOLDER_RULES) || networkAutomationWiring.hasWatchFolderRulesFile() || networkAutomationWiring.isWatchFolderCoordinatorInitialized) {
                        runCatching { watchFolderCoordinator.reconcileVisibility(settings) }
                    }
                    if (networkAutomationWiring.isP2pSyncControllerInitialized) {
                        runCatching { p2pSyncController.onFolderSyncVisibilityChanged(settings.isFeatureVisible(AppFeature.FOLDER_SYNC)) }
                    }
                    runCatching { keePassAutofillComponentController.syncComponentState(settings) }
                    if ((!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) || !settings.isFeatureVisible(AppFeature.KEEPASS_VAULT)) &&
                        securityWiring.isKeePassRepositoryInitialized
                    ) {
                        keePassVaultRepository.lockAllVaults()
                    }
                    runCatching {
                        SuiteMusicWidgetUpdater.syncWidgetReceiverVisibility(
                            appContext, settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY) || settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)
                        )
                        SuiteMusicWidgetUpdater.requestUpdate(appContext)
                    }
                    runCatching {
                        suiteShortcutManager.syncShortcuts(settings)
                        SuiteDocumentsProvider.notifyRootsChanged(appContext)
                    }
                    if ((!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) || !settings.isFeatureVisible(AppFeature.CRYPTOMATOR_VAULTS)) && isCryptomatorVaultManagerInitialized) {
                        cryptomatorVaultManager.lockAllVaults()
                    }
                    if (!settings.hasAnyVisibleRemoteOrSyncFeature()) {
                        if (isNetworkChangeMonitorInitialized) networkChangeMonitor.stop()
                        if (isRemoteStorageCoordinatorInitialized) remoteStorageCoordinator.evictIdleSessions(forceAll = true)
                        _configuredRemoteServicesFlow.value = emptySet()
                    } else {
                        val configs = if (isServerConfigRepositoryInitialized) serverConfigRepository.configsFlow.value
                        else runCatching { serverConfigRepository.awaitLoadedConfigs() }.getOrDefault(emptyMap())
                        val configuredSet = configs.values.filter { it.isActivelyConfigured(settings) }.map { it.serviceId }.toSet()
                        _configuredRemoteServicesFlow.value = configuredSet
                        if (configuredSet.isNotEmpty()) {
                            attachRemoteCallbacksIfNeeded()
                            networkChangeMonitor.start()
                        } else if (isNetworkChangeMonitorInitialized) networkChangeMonitor.stop()
                        if (isTwoTierEndpointResolverInitialized) {
                            RemoteServiceId.entries.forEach { serviceId -> if (configs[serviceId]?.isActivelyConfigured(settings) != true) runCatching { twoTierEndpointResolver.clearState(serviceId) } }
                        }
                        if (isAppDatabaseInitialized) runCatching { reconcileFolderSyncSchedules(appDatabase.folderSyncDao().getAllProfiles().map { it.toDomain() }, settings, configs) }
                    }
                }
        }
    }

    private suspend fun warmRemoteService(cfg: RemoteServiceConfig) = securityWiring.warmRemoteService(cfg)
    private suspend fun runLegacyThumbCacheMigration() = securityWiring.runLegacyThumbCacheMigration()

    fun registerSurfaceLodTrimCallback(callback: (Int) -> Unit) { if (callback !in surfaceLodTrimCallbacks) surfaceLodTrimCallbacks += callback }
    fun unregisterSurfaceLodTrimCallback(callback: (Int) -> Unit) { surfaceLodTrimCallbacks.remove(callback) }

    fun onTrimMemory(level: Int) {
        if (isOnnxSessionLeaseManagerInitialized) onnxSessionLeaseManager.onTrimMemory(level)
        if (aiAndSync.isReadAlongSyncControllerInitialized) readAlongSyncController.onTrimMemory(level)
        if (media.lutRepositoryLazy.isInitialized()) lutRepository.onTrimMemory(level)
        if (media.rawDevelopEngineLazy.isInitialized()) rawDevelopEngine.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            surfaceLodTrimCallbacks.forEach { cb -> runCatching { cb(level) } }
            if (isApkArchiveIconFetcherInitialized) apkArchiveIconFetcher.onTrimMemory()
            if (isLazyFftSpectrumTapInitialized) lazyFftSpectrumTap.setEnabled(false)
            if (isWideFormatImageLoaderInitialized) runCatching { wideFormatImageLoader.memoryCache?.clear() }
            if (isRemoteImageLoaderInitialized) runCatching { remoteImageLoader.memoryCache?.clear() }
            if (isExplorerThumbnailImageLoaderInitialized) runCatching { explorerThumbnailImageLoader.memoryCache?.clear() }
            if (isRemoteStorageCoordinatorInitialized) {
                remoteStorageCoordinator.universalThumbPackStore.evictMemoryCaches()
                remoteStorageCoordinator.mirroredThumbDbStore.hashListStore.evictMemoryCaches()
                remoteStorageCoordinator.evictIdleSessions(forceAll = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            }
            if (isShizukuPrivilegeManagerInitialized) shizukuPrivilegeManager.disconnectIfIdle(idleTtlMs = if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) 0L else 60_000L)
            if (isRootPrivilegeManagerInitialized) rootPrivilegeManager.disconnectIfIdle(idleTtlMs = if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) 0L else 60_000L)
            if (isFolderAudioSessionControllerInitialized) {
                val audioState = folderAudioSessionController.state.value
                if (!audioState.isPlaying && !audioState.hasActiveSession) folderAudioSessionController.stopSession()
            }
        }
    }

    fun onAppStopped() {
        if (aiAndSync.isReadAlongSyncControllerInitialized) readAlongSyncController.onAppStopped()
        radioAndCast.onAppStopped(isCryptomatorVaultManagerInitialized && cryptomatorVaultManager.unlockedVaultIds.value.isNotEmpty())
        if (isCryptomatorVaultManagerInitialized) cryptomatorVaultManager.lockAllVaults()
        if (securityWiring.isKeePassRepositoryInitialized) keePassVaultRepository.lockAllVaults()
        if (appManagerWiring.isNotepadSessionManagerInitialized) notepadSessionManager.evictPrivateTabsFromRam()
        if (aiAndSync.archiveManagerLazy.isInitialized()) archiveManager.passwordStore.clear()
        runCatching { SuiteDocumentsProvider.notifyRootsChanged(appContext) }
        if (isRemoteStorageCoordinatorInitialized) {
            remoteStorageCoordinator.mirroredThumbDbStore.hashListStore.clearCryptomatorHashes()
            remoteStorageCoordinator.evictIdleSessions(forceAll = false)
        }
        if (isShizukuPrivilegeManagerInitialized) shizukuPrivilegeManager.disconnectIfIdle(idleTtlMs = 300_000L)
        if (isRootPrivilegeManagerInitialized) rootPrivilegeManager.disconnectIfIdle(idleTtlMs = 300_000L)
        if (isFolderAudioSessionControllerInitialized) {
            val audioState = folderAudioSessionController.state.value
            if (!audioState.isPlaying && !audioState.hasActiveSession) folderAudioSessionController.stopSession()
        }
    }

    val visibilitySessionObserver: AppVisibilitySessionObserver by lazy {
        AppVisibilitySessionObserver(
            onResetHiddenFolders = { appSettingsPreferences.resetSessionHiddenFolders() },
            onLockPrivacy = {
                privacyLockManager.lock()
                if (isCryptomatorVaultManagerInitialized) cryptomatorVaultManager.lockAllVaults()
                if (securityWiring.isKeePassRepositoryInitialized) keePassVaultRepository.lockAllVaults()
                if (appManagerWiring.isNotepadSessionManagerInitialized) notepadSessionManager.evictPrivateTabsFromRam()
                if (aiAndSync.archiveManagerLazy.isInitialized()) archiveManager.passwordStore.clear()
                runCatching { SuiteDocumentsProvider.notifyRootsChanged(appContext) }
            },
            onAppBackgrounded = {
                cloudAiPrivacyGuard.clearSessionOverrides()
                if (isFolderAudioSessionControllerInitialized) folderAudioSessionController.onAppBackgrounded()
                onAppStopped()
            },
            onAppForegrounded = { if (isFolderAudioSessionControllerInitialized) folderAudioSessionController.onAppForegrounded() },
            policyProvider = { appSettingsPreferences.settingsState.value.hiddenFoldersAutoHidePolicy }
        )
    }

    fun startHiddenSessionTaskWatcherObserver() {
        if (!hiddenSessionWatcherStarted.compareAndSet(false, true)) return
        maintenanceScope.launch {
            combine(
                appSettingsPreferences.settingsFlow.map { it.showHiddenFolders to it.hiddenFoldersAutoHidePolicy },
                privacyLockManager.isUnlocked
            ) { (showHidden, policy), isUnlocked ->
                policy == HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED && (showHidden || isUnlocked)
            }.distinctUntilChanged().collect { shouldWatch ->
                HiddenSessionTaskWatcherService.syncActiveState(appContext, shouldWatch)
            }
        }
    }

    fun onAppTaskCompletelyClosed(isChangingConfigurations: Boolean = false) {
        visibilitySessionObserver.onAppCompletelyClosed(isChangingConfigurations)
        HiddenSessionTaskWatcherService.syncActiveState(appContext, shouldRun = false)
    }

    // Delegated public API surface — preserved verbatim for all callers.
    val wideFormatImageLoader: ImageLoader get() = media.wideFormatImageLoader
    val isWideFormatImageLoaderInitialized: Boolean get() = media.isWideFormatImageLoaderInitialized
    val remoteImageLoader: ImageLoader get() = media.remoteImageLoader
    val isRemoteImageLoaderInitialized: Boolean get() = media.isRemoteImageLoaderInitialized
    val explorerThumbnailImageLoader: ImageLoader get() = media.explorerThumbnailImageLoader
    val isExplorerThumbnailImageLoaderInitialized: Boolean get() = media.isExplorerThumbnailImageLoaderInitialized
    val folderMediaClassifier: FolderMediaClassifier get() = media.folderMediaClassifier
    val galleryFilterPreferences: GalleryFilterPreferences get() = media.galleryFilterPreferences
    val mediaStoreRepository: MediaStoreRepository get() = media.mediaStoreRepository
    val lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository get() = media.lanGalleryRepository
    val incomingShareRouter: IncomingShareRouter get() = media.incomingShareRouter
    val galleryFileOperations: GalleryFileOperations get() = media.galleryFileOperations
    val mediaUriMigrationCoordinator: MediaUriMigrationCoordinator get() = media.mediaUriMigrationCoordinator
    val transferNotificationController: TransferProgressNotificationController get() = media.transferNotificationController
    val editConversionNotificationController: com.danielsapps.suite1337.core.worker.EditConversionNotificationController get() = media.editConversionNotificationController
    private val recursiveThumbWiring by lazy { AppContainerRecursiveThumbWiring(appContext, this, _editConversionRunningAndQueued) }
    val unifiedEditConversionRegistry: com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry get() = recursiveThumbWiring.unifiedEditConversionRegistry
    val thumbnailLocationQueueCoordinator: com.danielsapps.suite1337.core.explorer.thumbs.ThumbnailLocationQueueCoordinator get() = recursiveThumbWiring.thumbnailLocationQueueCoordinator
    val recursiveThumbnailJobManager: com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailJobManager get() = recursiveThumbWiring.recursiveThumbnailJobManager
    val thumbsDbOrphanPruner: com.danielsapps.suite1337.core.explorer.thumbs.ThumbsDbOrphanPruner get() = recursiveThumbWiring.thumbsDbOrphanPruner
    val fileTransferManager: FileTransferManager get() = media.fileTransferManager
    val playlistStore: PlaylistStore get() = media.playlistStore
    val playbackProgressStore: PlaybackProgressStore get() = media.playbackProgressStore
    val channelBalanceAndGainAudioProcessor: ChannelBalanceAndGainAudioProcessor get() = media.channelBalanceAndGainAudioProcessor
    val parametricEqAndBs2bAudioProcessor: ParametricEqAndBs2bAudioProcessor get() = media.parametricEqAndBs2bAudioProcessor
    val usbDacBitPerfectController: UsbDacBitPerfectController get() = media.usbDacBitPerfectController
    val playbackAudioEffectsController: PlaybackAudioEffectsController get() = media.playbackAudioEffectsController
    val lazyFftSpectrumTap: LazyFftSpectrumTap get() = media.lazyFftSpectrumTap
    val isLazyFftSpectrumTapInitialized: Boolean get() = media.isLazyFftSpectrumTapInitialized
    val lyricsRepository: LyricsRepository get() = media.lyricsRepository
    val coverArtGrabberClient: CoverArtGrabberClient get() = media.coverArtGrabberClient
    val audioTagRepository: AudioTagRepository get() = media.audioTagRepository
    val musicCatalogRepository: MusicCatalogRepository get() = media.musicCatalogRepository
    val isMusicCatalogRepositoryInitialized: Boolean get() = media.isMusicCatalogRepositoryInitialized
    val folderAudioSessionController: FolderAudioSessionController get() = media.folderAudioSessionController
    val isFolderAudioSessionControllerInitialized: Boolean get() = media.isFolderAudioSessionControllerInitialized
    val offlineMediaSearchEngine: OfflineMediaSearchEngine get() = media.offlineMediaSearchEngine
    val offlineGeoNamesReverseGeocoder: OfflineGeoNamesReverseGeocoder get() = media.offlineGeoNamesReverseGeocoder
    val offlinePlacesClusterer: OfflinePlacesClusterer get() = media.offlinePlacesClusterer
    val nonDestructivePhotoGeotagger: NonDestructivePhotoGeotagger get() = media.nonDestructivePhotoGeotagger
    val recycleBinManager: RecycleBinManager get() = media.recycleBinManager
    val mediaHealthScanner: MediaHealthScanner get() = media.mediaHealthScanner
    val batchRenameDateFixer: BatchRenameDateFixer get() = media.batchRenameDateFixer
    val motionPhotoExtractor: MotionPhotoExtractor get() = media.motionPhotoExtractor
    val motionPhotoOperations: com.danielsapps.suite1337.core.media.MotionPhotoOperations get() = media.motionPhotoOperations
    val audioSpectrogramAnalyzer: com.danielsapps.suite1337.core.media.AudioSpectrogramAnalyzer get() = media.audioSpectrogramAnalyzer
    val audioRingtoneSetter: com.danielsapps.suite1337.core.media.AudioRingtoneSetter get() = media.audioRingtoneSetter
    val videoAdvancedToolsEngine: com.danielsapps.suite1337.core.studio.video.VideoAdvancedToolsEngine get() = media.videoAdvancedToolsEngine
    val mediaChapterEditorService: com.danielsapps.suite1337.core.studio.video.MediaChapterEditorService get() = media.mediaChapterEditorService
    val stickerAndIdPhotoEngine: com.danielsapps.suite1337.core.media.photo.StickerAndIdPhotoEngine get() = media.stickerAndIdPhotoEngine
    val unfinalizedMp4Recoverer: UnfinalizedMp4Recoverer get() = media.unfinalizedMp4Recoverer
    val mediaInspector: MediaInspector get() = media.mediaInspector
    val mediaStreamInspector: MediaStreamInspector get() = media.mediaStreamInspector
    val storageCacheAnalyzer: StorageCacheAnalyzer get() = media.storageCacheAnalyzer
    val imageFormatTranscoder: ImageFormatTranscoder get() = media.imageFormatTranscoder
    val photoStitchSplitProcessor: PhotoStitchSplitProcessor get() = media.photoStitchSplitProcessor
    val watermarkBorderProcessor: WatermarkBorderProcessor get() = media.watermarkBorderProcessor
    val svgAndAnimatedFrameProcessor: SvgAndAnimatedFrameProcessor get() = media.svgAndAnimatedFrameProcessor
    val lutRepository: LutRepository get() = media.lutRepository
    val rawDevelopEngine: RawDevelopEngine get() = media.rawDevelopEngine
    val layerCompositor: LayerCompositor get() = media.layerCompositor
    val collageRenderer: CollageRenderer get() = media.collageRenderer
    val ffmpegEngine: FfmpegEngine get() = media.ffmpegEngine
    val mediaJobRouter: MediaJobRouter get() = media.mediaJobRouter
    val mediaEngine: MediaEngine get() = media.mediaJobRouter
    val smartShareOptimizer: SmartShareOptimizer get() = media.smartShareOptimizer
    val shareDispatcher: ShareDispatcher get() = media.shareDispatcher
    val presetRepository: PresetRepository get() = media.presetRepository
    val studioDraftManager: StudioDraftManager get() = media.studioDraftManager
    val folderVisibilityRepository: FolderVisibilityRepository get() = media.folderVisibilityRepository

    val remoteStorageCoordinator: RemoteStorageCoordinator get() = remote.remoteStorageCoordinator; val mirroredThumbDbStore: com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore get() = remote.remoteStorageCoordinator.mirroredThumbDbStore
    val isRemoteStorageCoordinatorInitialized: Boolean get() = remote.isRemoteStorageCoordinatorInitialized; val serverConfigRepository: ServerConfigRepository get() = remote.serverConfigRepository
    val isServerConfigRepositoryInitialized: Boolean get() = remote.isServerConfigRepositoryInitialized
    val oauth2PkceCoordinator: OAuth2PkceCoordinator get() = remote.oauth2PkceCoordinator
    val twoTierEndpointResolver: TwoTierEndpointResolver get() = remote.twoTierEndpointResolver
    val isTwoTierEndpointResolverInitialized: Boolean get() = remote.isTwoTierEndpointResolverInitialized
    val networkChangeMonitor: NetworkChangeMonitor get() = remote.networkChangeMonitor
    val isNetworkChangeMonitorInitialized: Boolean get() = remote.isNetworkChangeMonitorInitialized
    val serviceTransferPolicy: ServiceTransferPolicy get() = remote.serviceTransferPolicy
    val foregroundServiceQuotaTracker: ForegroundServiceQuotaTracker get() = remote.foregroundServiceQuotaTracker
    val serviceQuotaMonitor: ServiceQuotaMonitor get() = remote.serviceQuotaMonitor
    val localDiskSpaceProbe: AndroidStatFsSpaceProbe get() = remote.localDiskSpaceProbe
    val resumableTransferLedger: ResumableTransferLedger get() = remote.resumableTransferLedger
    val isResumableTransferLedgerInitialized: Boolean get() = remote.isResumableTransferLedgerInitialized
    val unifiedTransferRegistry: UnifiedTransferRegistry get() = remote.unifiedTransferRegistry
    val isUnifiedTransferRegistryInitialized: Boolean get() = remote.isUnifiedTransferRegistryInitialized
    val immichApiClient: ImmichApiClient get() = remote.immichApiClient
    val navidromeAuthCircuitBreaker: NavidromeAuthCircuitBreaker get() = remote.navidromeAuthCircuitBreaker
    val navidromeApiClient: NavidromeApiClient get() = remote.navidromeApiClient
    val navidromeOfflineCacheManager: NavidromeOfflineCacheManager get() = remote.navidromeOfflineCacheManager
    val navidromeInteractionSyncManager: NavidromeInteractionSyncManager get() = remote.navidromeInteractionSyncManager
    val navidromeSyncEngine: NavidromeSyncEngine get() = remote.navidromeSyncEngine
    val navidromeMedia3StreamFactory: NavidromeMedia3StreamFactory get() = remote.navidromeMedia3StreamFactory
    val navidromeTransferExecutor: NavidromeTransferExecutor get() = remote.navidromeTransferExecutor
    fun clearNavidromeCaches() = remote.clearNavidromeCaches()
    val jellyfinApiClient: JellyfinApiClient get() = remote.jellyfinApiClient
    val jellyfinOfflineDownloadManager: JellyfinOfflineDownloadManager get() = remote.jellyfinOfflineDownloadManager
    val jellyfinProgressSyncManager: JellyfinProgressSyncManager get() = remote.jellyfinProgressSyncManager
    val jellyfinMedia3StreamFactory: JellyfinMedia3StreamFactory get() = remote.jellyfinMedia3StreamFactory
    val jellyfinTransferExecutor: JellyfinTransferExecutor get() = remote.jellyfinTransferExecutor
    val dlnaCastSessionController: DlnaCastSessionController get() = remote.dlnaCastSessionController
    suspend fun clearJellyfinCaches() = remote.clearJellyfinCaches()
    val audiobookshelfApiClient: AudiobookshelfApiClient get() = remote.audiobookshelfApiClient
    val audiobookshelfOfflineCacheManager: AudiobookshelfOfflineCacheManager get() = remote.audiobookshelfOfflineCacheManager
    val audiobookshelfSessionSyncManager: AudiobookshelfSessionSyncManager get() = remote.audiobookshelfSessionSyncManager
    val audiobookshelfMedia3StreamFactory: AudiobookshelfMedia3StreamFactory get() = remote.audiobookshelfMedia3StreamFactory
    val audiobookshelfTransferExecutor: AudiobookshelfTransferExecutor get() = remote.audiobookshelfTransferExecutor
    suspend fun clearAudiobookshelfCaches() = remote.clearAudiobookshelfCaches()
    val podcastFeedClient: PodcastFeedClient get() = remote.podcastFeedClient
    val podcastRepository: PodcastRepository get() = remote.podcastRepository
    val gpodderSyncEngine: GpodderSyncEngine get() = remote.gpodderSyncEngine
    val listenBrainzScrobbleManager: ListenBrainzScrobbleManager get() = remote.listenBrainzScrobbleManager
    val nextcloudNotesRepository: NextcloudNotesRepository get() = remote.nextcloudNotesRepository
    suspend fun clearNextcloudCaches() = remote.clearNextcloudCaches()
    val localSendController: LocalSendController get() = remote.localSendController
    val isLocalSendControllerInitialized: Boolean get() = remote.isLocalSendControllerInitialized
    val immichMedia3StreamFactory: ImmichMedia3StreamFactory get() = remote.immichMedia3StreamFactory
    val immichWorkingCacheManager: ImmichWorkingCacheManager get() = remote.immichWorkingCacheManager
    val localStorageSyncProvider: LocalStorageSyncProvider get() = remote.localStorageSyncProvider
    val immichSyncStorageProvider: ImmichSyncStorageProvider get() = remote.immichSyncStorageProvider
    val syncStorageProviderRegistry: SyncStorageProviderRegistry get() = remote.syncStorageProviderRegistry
    val immichTransferExecutor: ImmichTransferExecutor get() = remote.immichTransferExecutor
    val compositeRemoteTransferExecutor: CompositeRemoteTransferExecutor get() = remote.compositeRemoteTransferExecutor
    val paperlessNgxApiClient: PaperlessNgxApiClient get() = remote.paperlessNgxApiClient
    val opdsCatalogClient: OpdsCatalogClient get() = remote.opdsCatalogClient
    val opdsTransferExecutor: OpdsTransferExecutor get() = remote.opdsTransferExecutor
    val remoteTransferQueue: RemoteTransferQueue get() = remote.remoteTransferQueue; val transferConversionHistoryManager get() = remote.transferConversionHistoryManager

    val onnxSessionLeaseManager: OnnxSessionLeaseManager get() = aiAndSync.onnxSessionLeaseManager
    val isOnnxSessionLeaseManagerInitialized: Boolean get() = aiAndSync.isOnnxSessionLeaseManagerInitialized
    val onnxSessionPool: OnnxSessionPool get() = aiAndSync.onnxSessionPool
    val isOnnxSessionPoolInitialized: Boolean get() = aiAndSync.isOnnxSessionPoolInitialized
    val onnxModelDownloadManager: OnnxModelDownloadManager get() = aiAndSync.onnxModelDownloadManager
    val availableRamGate: AvailableRamGate get() = aiAndSync.availableRamGate
    val multiLaneJobScheduler: MultiLaneJobScheduler get() = aiAndSync.multiLaneJobScheduler
    val customModelConverter: CustomModelConverter get() = aiAndSync.customModelConverter
    val localAiModelRepository: LocalAiModelRepository get() = aiAndSync.localAiModelRepository
    val isLocalAiModelRepositoryInitialized: Boolean get() = aiAndSync.isLocalAiModelRepositoryInitialized
    val localAiImageEngine: LocalAiImageEngine get() = aiAndSync.localAiImageEngine
    val clipTextEncoderEngine: com.danielsapps.suite1337.core.ai.local.ClipTextEncoderEngine get() = aiAndSync.clipTextEncoderEngine
    val videoSpokenSearchIndexer: com.danielsapps.suite1337.core.ai.speech.VideoSpokenSearchIndexer get() = aiAndSync.videoSpokenSearchIndexer
    val voiceMemoEncoder: com.danielsapps.suite1337.core.studio.audio.VoiceMemoEncoder get() = aiAndSync.voiceMemoEncoder
    val offlineVoiceDictationEngine: com.danielsapps.suite1337.core.studio.audio.OfflineVoiceDictationEngine get() = aiAndSync.offlineVoiceDictationEngine
    val aiImageEnhancerEngine: AiImageEnhancerEngine get() = aiAndSync.aiImageEnhancerEngine
    val cloudAiPrivacyGuard: CloudAiPrivacyGuard get() = aiAndSync.cloudAiPrivacyGuard
    val remoteAiClient: RemoteAiClient get() = aiAndSync.remoteAiClient
    val iopaintApiClient: IOPaintApiClient get() = aiAndSync.iopaintApiClient
    val snapOtterApiClient: SnapOtterApiClient get() = aiAndSync.snapOtterApiClient
    val comfyUiApiClient: ComfyUiApiClient get() = aiAndSync.comfyUiApiClient
    val sdWebUiForgeApiClient: SdWebUiForgeApiClient get() = aiAndSync.sdWebUiForgeApiClient
    val onnxSpeechTranscriber: OnnxSpeechTranscriber get() = aiAndSync.onnxSpeechTranscriber
    val openAiCompatibleAiAdapter: OpenAiCompatibleAiAdapter get() = aiAndSync.openAiCompatibleAiAdapter
    val speechSubtitleCoordinator: SpeechSubtitleCoordinator get() = aiAndSync.speechSubtitleCoordinator
    val onnxAudioStemSeparator: OnnxAudioStemSeparator get() = aiAndSync.onnxAudioStemSeparator
    val stemSeparationCoordinator: StemSeparationCoordinator get() = aiAndSync.stemSeparationCoordinator
    val onnxNeuralTtsEngine: com.danielsapps.suite1337.core.ai.local.tts.OnnxNeuralTtsEngine get() = aiAndSync.onnxNeuralTtsEngine
    val liveReaderAloudController: com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudController get() = aiAndSync.liveReaderAloudController
    val isLiveReaderAloudInitialized: Boolean get() = aiAndSync.isLiveReaderAloudInitialized
    val ebookToM4bGenerator: com.danielsapps.suite1337.core.ai.local.tts.EbookToM4bGenerator get() = aiAndSync.ebookToM4bGenerator
    val cloudAiQuotaManager: CloudAiQuotaManager get() = aiAndSync.cloudAiQuotaManager
    val selfHostedVisionLlmAdapter: SelfHostedVisionLlmAdapter get() = aiAndSync.selfHostedVisionLlmAdapter
    val geminiCloudByokAdapter: GeminiCloudByokAdapter get() = aiAndSync.geminiCloudByokAdapter
    val openAiCompatibleByokAdapter: OpenAiCompatibleByokAdapter get() = aiAndSync.openAiCompatibleByokAdapter
    val aiVisionAndCloudCoordinator: AiVisionAndCloudCoordinator get() = aiAndSync.aiVisionAndCloudCoordinator
    val aiTextAssistantEngine: com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine get() = aiAndSync.aiTextAssistantEngine
    val secretVault: SecretVault get() = aiAndSync.secretVault
    val shizukuPrivilegeManager: ShizukuPrivilegeManager get() = aiAndSync.shizukuPrivilegeManager
    val isShizukuPrivilegeManagerInitialized: Boolean get() = aiAndSync.isShizukuPrivilegeManagerInitialized
    val rootPrivilegeManager: RootPrivilegeManager get() = aiAndSync.rootPrivilegeManager
    val isRootPrivilegeManagerInitialized: Boolean get() = aiAndSync.isRootPrivilegeManagerInitialized
    val mountRegistry: MountRegistry get() = aiAndSync.mountRegistry
    val localFileServerController: LocalFileServerController get() = aiAndSync.localFileServerController
    val archiveManager: ArchiveManager get() = aiAndSync.archiveManager
    val formatConversionExecutor: FormatConversionExecutor get() = aiAndSync.formatConversionExecutor
    val cryptomatorVaultManager: CryptomatorVaultManager get() = aiAndSync.cryptomatorVaultManager
    val isCryptomatorVaultManagerInitialized: Boolean get() = aiAndSync.isCryptomatorVaultManagerInitialized
    val externalAutomationManager: ExternalAutomationManager get() = aiAndSync.externalAutomationManager
    val suiteShortcutManager: SuiteShortcutManager get() = aiAndSync.suiteShortcutManager
    val apkMetadataAnalyzer: ApkMetadataAnalyzer get() = aiAndSync.apkMetadataAnalyzer
    val apkArchiveIconFetcher: com.danielsapps.suite1337.core.explorer.apk.ApkArchiveIconFetcher get() = aiAndSync.apkArchiveIconFetcher
    val isApkArchiveIconFetcherInitialized: Boolean get() = aiAndSync.isApkArchiveIconFetcherInitialized
    val apkPackageInstallerCoordinator: com.danielsapps.suite1337.core.explorer.apk.ApkPackageInstallerCoordinator get() = aiAndSync.apkPackageInstallerCoordinator
    val explorerTransferQueueManager: ExplorerTransferQueueManager get() = aiAndSync.explorerTransferQueueManager
    val blockedAppPrivatePaths: Set<String> get() = aiAndSync.blockedAppPrivatePaths; val folderSyncEngine: FolderSyncEngine get() = aiAndSync.folderSyncEngine
    val jobQueueRepository: JobQueueRepository get() = aiAndSync.jobQueueRepository; val libraryAutoTagCoordinator: LibraryAutoTagCoordinator get() = aiAndSync.libraryAutoTagCoordinator
    val photoLookRepository get() = aiAndSync.photoLookRepository; val photoStackSidecarStore get() = aiAndSync.photoStackSidecarStore; val photoStackExportManager get() = aiAndSync.photoStackExportManager; val photoStackBatchApplier get() = aiAndSync.photoStackBatchApplier; val workflowPresetRepository: WorkflowPresetRepository get() = aiAndSync.workflowPresetRepository; val workflowExecutionEngine: WorkflowExecutionEngine get() = aiAndSync.workflowExecutionEngine; val suiteBackupManager: SuiteBackupManager get() = aiAndSync.suiteBackupManager
    val readAlongPersistenceStore get() = aiAndSync.readAlongPersistenceStore; val readAlongCompanionScanner get() = aiAndSync.readAlongCompanionScanner
    val pdfOcrPageCacheStore get() = aiAndSync.pdfOcrPageCacheStore; val scannedPdfPreOcrAndSyncManager get() = aiAndSync.scannedPdfPreOcrAndSyncManager; val documentTranslationCoordinator get() = aiAndSync.documentTranslationCoordinator
    val readAlongSyncController get() = aiAndSync.readAlongSyncController; val isReadAlongSyncControllerInitialized get() = aiAndSync.isReadAlongSyncControllerInitialized
    val readAlongBookSyncManager get() = aiAndSync.readAlongBookSyncManager; suspend fun loadReadAlongDocumentAdapter(companion: com.danielsapps.suite1337.core.audiobook.readalong.CompanionDescriptor) = aiAndSync.loadReadAlongDocumentAdapter(companion)
    val radioBrowserClient: com.danielsapps.suite1337.core.radio.RadioBrowserClient get() = radioAndCast.radioBrowserClient; val radioUserAgent: String get() = radioAndCast.radioUserAgent
    val radioDataUsageTracker: com.danielsapps.suite1337.core.radio.RadioDataUsageTracker get() = radioAndCast.radioDataUsageTracker; val internetRadioRepository: com.danielsapps.suite1337.core.radio.InternetRadioRepository get() = radioAndCast.internetRadioRepository
    val liveStreamDvrManager: com.danielsapps.suite1337.core.radio.dvr.LiveStreamDvrManager get() = radioAndCast.liveStreamDvrManager; val isLiveStreamDvrManagerInitialized: Boolean get() = radioAndCast.isLiveStreamDvrManagerInitialized
    val radioScheduleCoordinator: com.danielsapps.suite1337.core.radio.schedule.RadioScheduleCoordinator get() = radioAndCast.radioScheduleCoordinator; val isRadioScheduleCoordinatorInitialized: Boolean get() = radioAndCast.isRadioScheduleCoordinatorInitialized
    val radioAlarmCoordinator: com.danielsapps.suite1337.core.radio.alarm.RadioAlarmCoordinator get() = radioAndCast.radioAlarmCoordinator; val isRadioAlarmCoordinatorInitialized: Boolean get() = radioAndCast.isRadioAlarmCoordinatorInitialized; val volumeBoosterEngine: com.danielsapps.suite1337.core.media.booster.VolumeBoosterEngine get() = radioAndCast.volumeBoosterEngine; val isVolumeBoosterEngineInitialized: Boolean get() = radioAndCast.isVolumeBoosterEngineInitialized
    val unifiedCastSessionController: com.danielsapps.suite1337.core.cast.UnifiedCastSessionController get() = radioAndCast.unifiedCastSessionController; val isUnifiedCastSessionControllerInitialized: Boolean get() = radioAndCast.isUnifiedCastSessionControllerInitialized
    private val appManagerWiring by lazy { AppContainerAppManagerWiring(appContext, this) }
    val installedAppInventoryRepository get() = appManagerWiring.installedAppInventoryRepository; val appPrivilegedActionsController get() = appManagerWiring.appPrivilegedActionsController
    val appBackupDestinationWriter get() = appManagerWiring.appBackupDestinationWriter; val apkBackupCatalogScanner get() = appManagerWiring.apkBackupCatalogScanner
    val appBackupCoordinator get() = appManagerWiring.appBackupCoordinator; val apkBatchRestoreInstaller get() = appManagerWiring.apkBatchRestoreInstaller
    val permissionPilotScanner get() = appManagerWiring.permissionPilotScanner; val permissionPrivilegedController get() = appManagerWiring.permissionPrivilegedController
    val permissionWatcherRepository get() = appManagerWiring.permissionWatcherRepository; val permissionAuditExporter get() = appManagerWiring.permissionAuditExporter
    val smartOpenRulesRepository get() = appManagerWiring.smartOpenRulesRepository; val smartOpenAliasController get() = appManagerWiring.smartOpenAliasController; val verifiedAppLinksController get() = appManagerWiring.verifiedAppLinksController
    val systemMaidConfigRepository get() = appManagerWiring.systemMaidConfigRepository; val corpseFinderScanner get() = appManagerWiring.corpseFinderScanner
    val appCacheCleanerEngine get() = appManagerWiring.appCacheCleanerEngine; val systemFilterCleanerEngine get() = appManagerWiring.systemFilterCleanerEngine; val sqliteVacuumOptimizer get() = appManagerWiring.sqliteVacuumOptimizer
    private val telephonyWiring by lazy { AppContainerTelephonyWiring(appContext, this) }
    val telephonyBackupConfigRepository get() = telephonyWiring.telephonyBackupConfigRepository; val temporarySmsRoleController get() = telephonyWiring.temporarySmsRoleController
    val telephonyStoreGateway get() = telephonyWiring.telephonyStoreGateway; val telephonyBackupCoordinator get() = telephonyWiring.telephonyBackupCoordinator
    private val securityWiring by lazy { AppContainerSecurityWiring(appContext, this) }
    val keePassVaultRepository get() = securityWiring.keePassVaultRepository; val keePassAutofillComponentController get() = securityWiring.keePassAutofillComponentController
    val fileCryptoKeyManager get() = securityWiring.fileCryptoKeyManager; val fileCryptoBatchCoordinator get() = securityWiring.fileCryptoBatchCoordinator; val detachedSignatureVerifier get() = securityWiring.detachedSignatureVerifier; val notepadSessionManager get() = appManagerWiring.notepadSessionManager
    private val networkAutomationWiring by lazy { AppContainerNetworkAndAutomationWiring(appContext, this) }
    val sshKeygenAndVaultManager get() = networkAutomationWiring.sshKeygenAndVaultManager; val sshCommandMacroRepository get() = networkAutomationWiring.sshCommandMacroRepository
    val p2pPeerRepository get() = networkAutomationWiring.p2pPeerRepository; val p2pSyncController get() = networkAutomationWiring.p2pSyncController
    val folderVisualDiffEngine get() = networkAutomationWiring.folderVisualDiffEngine; val watchFolderLoopGuard get() = networkAutomationWiring.watchFolderLoopGuard
    val watchFolderRuleRepository get() = networkAutomationWiring.watchFolderRuleRepository; val watchFolderActionExecutor get() = networkAutomationWiring.watchFolderActionExecutor; val watchFolderCoordinator get() = networkAutomationWiring.watchFolderCoordinator
}
