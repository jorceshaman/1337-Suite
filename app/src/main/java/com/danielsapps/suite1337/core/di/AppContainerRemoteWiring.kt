package com.danielsapps.suite1337.core.di

import android.content.Context
import android.os.Environment
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.music.podcasts.GpodderSyncEngine
import com.danielsapps.suite1337.core.music.podcasts.PodcastFeedClient
import com.danielsapps.suite1337.core.music.podcasts.PodcastRepository
import com.danielsapps.suite1337.core.music.stats.ListenBrainzScrobbleManager
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfApiClient
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfCoilCacheHygiene
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfOfflineCacheManager
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfProtocol
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfSessionSyncManager
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfTransferExecutor
import com.danielsapps.suite1337.core.remote.auth.AndroidKeystoreAesGcmCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.remote.documents.OpdsCatalogClient
import com.danielsapps.suite1337.core.remote.documents.OpdsTransferExecutor
import com.danielsapps.suite1337.core.remote.documents.PaperlessNgxApiClient
import com.danielsapps.suite1337.core.remote.immich.CompositeRemoteTransferExecutor
import com.danielsapps.suite1337.core.remote.immich.ImmichApiClient
import com.danielsapps.suite1337.core.remote.immich.ImmichCoilCacheHygiene
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.immich.ImmichSyncStorageProvider
import com.danielsapps.suite1337.core.remote.immich.ImmichTransferExecutor
import com.danielsapps.suite1337.core.remote.immich.ImmichWorkingCacheManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinApiClient
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinCoilCacheHygiene
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinOfflineDownloadManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinProgressSyncManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinProtocol
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinTransferExecutor
import com.danielsapps.suite1337.core.remote.localsend.LocalSendController
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeApiClient
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthCircuitBreaker
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCoverArtCacheHygiene
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeInteractionSyncManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeOfflineCacheManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSyncEngine
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeTransferExecutor
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNotesRepository
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudPreviewCacheHygiene
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.LocalStorageSyncProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.transfer.AndroidStatFsSpaceProbe
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.TransferPolicySettingsSnapshot
import com.danielsapps.suite1337.core.remote.transfer.TransfersShortcutSummary
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.remote.transfer.WorkManagerTransferScheduler
import com.danielsapps.suite1337.data.local.RemoteTransferStatus
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal class AppContainerRemoteWiring(
    private val appContext: Context,
    private val maintenanceScope: CoroutineScope,
    private val host: AppContainer,
    private val configuredRemoteServicesFlow: MutableStateFlow<Set<RemoteServiceId>>,
    private val remoteTransfersRunningAndQueued: MutableStateFlow<Pair<Int, Int>>,
    private val transfersShortcutSummaryFlow: MutableStateFlow<TransfersShortcutSummary>
) {
    init {
        LocalNetworkPermissionCoordinator.installApplicationContext(appContext)
        LocalNetworkPermissionCoordinator.registerOnPermissionGrantedListener {
            if (isTwoTierEndpointResolverInitialized) {
                twoTierEndpointResolver.invalidateAllCachedEndpoints()
            }
            if (isRemoteStorageCoordinatorInitialized) {
                remoteStorageCoordinator.evictIdleSessions(forceAll = true)
            }
            if (isUnifiedTransferRegistryInitialized) {
                maintenanceScope.launch {
                    runCatching { unifiedTransferRegistry.onLocalNetworkPermissionGranted() }
                }
            }
        }
    }
    val serverConfigRepositoryLazy = lazy {
        ServerConfigRepository(appContext).also { repo ->
            maintenanceScope.launch {
                combine(repo.configsFlow, host.appSettingsPreferences.settingsFlow) { configs, settings ->
                    configs.values
                        .filter { it.isActivelyConfigured(settings) }
                        .map { it.serviceId }
                        .toSet()
                }.collect { configuredRemoteServicesFlow.value = it }
            }
        }
    }
    val serverConfigRepository: ServerConfigRepository get() = serverConfigRepositoryLazy.value
    val isServerConfigRepositoryInitialized: Boolean get() = serverConfigRepositoryLazy.isInitialized()

    val oauth2PkceCoordinator: OAuth2PkceCoordinator by lazy {
        OAuth2PkceCoordinator(
            serverConfigRepository = serverConfigRepository,
            applicationId = appContext.packageName,
            onTokensUpdated = { serviceId ->
                runCatching { twoTierEndpointResolver.resolve(serviceId) }
                runCatching { remoteStorageCoordinator.refreshQuotaForService(serviceId) }
            },
            onDisconnected = { serviceId ->
                twoTierEndpointResolver.clearState(serviceId)
                remoteStorageCoordinator.evictCachesForService(serviceId)
                if (serviceId == RemoteServiceId.IMMICH) {
                    if (host.isRemoteImageLoaderInitialized) {
                        ImmichCoilCacheHygiene.evictAllImmichEntries(host.remoteImageLoader)
                    }
                    ImmichMedia3StreamFactory.clearRegisteredStreams()
                }
            }
        )
    }

    val twoTierEndpointResolverLazy = lazy {
        TwoTierEndpointResolver(
            configRepository = serverConfigRepository,
            oauthTokenProvider = { serviceId ->
                runCatching { oauth2PkceCoordinator.getValidAccessToken(serviceId) }.getOrNull()
            }
        )
    }
    val twoTierEndpointResolver: TwoTierEndpointResolver get() = twoTierEndpointResolverLazy.value
    val isTwoTierEndpointResolverInitialized: Boolean get() = twoTierEndpointResolverLazy.isInitialized()

    val networkChangeMonitorLazy = lazy {
        NetworkChangeMonitor(
            context = appContext,
            configRepository = serverConfigRepository,
            resolver = twoTierEndpointResolver,
            isServicePermitted = { serviceId ->
                val s = host.appSettingsPreferences.settingsState.value
                (!serviceId.isCloudByok || s.isExternalCloudByokPermitted) &&
                    serviceId.featureIds.all { s.isFeatureIdVisible(it) }
            },
            isConfigActivelyPermitted = { cfg ->
                cfg.isActivelyConfigured(host.appSettingsPreferences.settingsState.value)
            }
        ).also { monitor ->
            monitor.registerTopologyEvictionListener {
                if (isRemoteStorageCoordinatorInitialized) {
                    remoteStorageCoordinator.smbSessionPool.evictAllAsync()
                    remoteStorageCoordinator.evictIdleSessions(forceAll = false)
                }
            }
        }
    }
    val networkChangeMonitor: NetworkChangeMonitor get() = networkChangeMonitorLazy.value
    val isNetworkChangeMonitorInitialized: Boolean get() = networkChangeMonitorLazy.isInitialized()

    val serviceTransferPolicy: ServiceTransferPolicy by lazy {
        ServiceTransferPolicy().also {
            maintenanceScope.launch {
                host.appSettingsPreferences.settingsFlow
                    .map { it.remoteAiReadTimeoutSec }
                    .distinctUntilChanged()
                    .collect { sec ->
                        ServiceTransferPolicy.configuredRemoteAiReadTimeoutMs =
                            if (sec <= 0) 0L else sec * 1_000L
                    }
            }
        }
    }

    val foregroundServiceQuotaTracker: ForegroundServiceQuotaTracker by lazy {
        ForegroundServiceQuotaTracker(usageDao = host.appDatabase.serviceUsageDao())
    }

    val serviceQuotaMonitor: ServiceQuotaMonitor by lazy {
        ServiceQuotaMonitor(
            configRepository = serverConfigRepository,
            hiddenFeatureIdsFlow = host.appSettingsPreferences.settingsFlow.map { settings ->
                if (settings.showAllFeatures) emptySet() else settings.hiddenFeatureIds
            },
            endpointResolver = twoTierEndpointResolver,
            transferPolicy = serviceTransferPolicy,
            usageDao = host.appDatabase.serviceUsageDao(),
            fgsQuotaTracker = foregroundServiceQuotaTracker,
            cloudByokPermittedFlow = host.appSettingsPreferences.settingsFlow
                .map { it.isExternalCloudByokPermitted }
                .distinctUntilChanged(),
            radioDataUsageFlow = host.radioDataUsageTracker.usageState
        )
    }

    val localDiskSpaceProbe: AndroidStatFsSpaceProbe by lazy { AndroidStatFsSpaceProbe(appContext) }

    val resumableTransferLedgerLazy = lazy {
        ResumableTransferLedger(host.appDatabase.resumableTransferDao()).also { ledger ->
            registerRemotePartialCleanupHandlers(ledger)
        }
    }
    val resumableTransferLedger: ResumableTransferLedger get() = resumableTransferLedgerLazy.value
    val isResumableTransferLedgerInitialized: Boolean get() = resumableTransferLedgerLazy.isInitialized()

    val unifiedTransferRegistryLazy = lazy {
        UnifiedTransferRegistry(
            ledger = resumableTransferLedger,
            networkChangeMonitor = networkChangeMonitor,
            notificationController = host.transferNotificationController,
            scope = maintenanceScope,
            ownsScope = false,
            awaitServerConfigs = { serverConfigRepository.awaitInitialSnapshot() }
        ).also { reg ->
            reg.start()
            maintenanceScope.launch {
                reg.shortcutSummary.collect { transfersShortcutSummaryFlow.value = it }
            }
        }
    }
    val unifiedTransferRegistry: UnifiedTransferRegistry get() = unifiedTransferRegistryLazy.value
    val isUnifiedTransferRegistryInitialized: Boolean get() = unifiedTransferRegistryLazy.isInitialized()

    private fun registerRemotePartialCleanupHandlers(ledger: ResumableTransferLedger) {
        ledger.registerCustomCleanupHandler("smb_remote_part") { entity ->
            if (entity.directionEnum != TransferRecordDirection.UPLOAD ||
                !entity.protocolLabel.contains("SMB", ignoreCase = true)
            ) return@registerCustomCleanupHandler false
            val partPath = entity.partUriOrToken?.takeIf {
                it.endsWith(ResumableTransferLedger.PART_SUFFIX, ignoreCase = true)
            } ?: return@registerCustomCleanupHandler false
            val directFs = entity.serverId?.let { host.mountRegistry.getFileSystem(it) }
            if (directFs != null && directFs.providerType == ExplorerProviderType.SMB) {
                return@registerCustomCleanupHandler runCatching { directFs.delete(partPath, recursive = false) }.getOrDefault(false)
            }
            host.mountRegistry.mounts.value
                .filter { it.providerType == ExplorerProviderType.SMB }
                .any { mount ->
                    val fs = host.mountRegistry.getFileSystem(mount.mountId) ?: return@any false
                    runCatching { fs.delete(partPath, recursive = false) }.getOrDefault(false)
                }
        }
        ledger.registerCustomCleanupHandler("sftp_remote_part") { entity ->
            if (entity.directionEnum != TransferRecordDirection.UPLOAD ||
                !entity.protocolLabel.contains("SFTP", ignoreCase = true)
            ) return@registerCustomCleanupHandler false
            val partPath = entity.partUriOrToken?.takeIf {
                it.endsWith(ResumableTransferLedger.PART_SUFFIX, ignoreCase = true)
            } ?: return@registerCustomCleanupHandler false
            val directFs = entity.serverId?.let { host.mountRegistry.getFileSystem(it) }
            if (directFs != null && directFs.providerType == ExplorerProviderType.SFTP) {
                return@registerCustomCleanupHandler runCatching { directFs.delete(partPath, recursive = false) }.getOrDefault(false)
            }
            host.mountRegistry.mounts.value
                .filter { it.providerType == ExplorerProviderType.SFTP }
                .any { mount ->
                    val fs = host.mountRegistry.getFileSystem(mount.mountId) ?: return@any false
                    runCatching { fs.delete(partPath, recursive = false) }.getOrDefault(false)
                }
        }
        ledger.registerCustomCleanupHandler("nextcloud_chunk_uuid") { entity ->
            if (entity.directionEnum != TransferRecordDirection.UPLOAD ||
                !entity.protocolLabel.contains("Nextcloud", ignoreCase = true)
            ) return@registerCustomCleanupHandler false
            val token = entity.partUriOrToken?.trim().orEmpty()
            if (token.isEmpty() || ResumableTransferLedger.looksLikeLocalFilePath(token) || token.contains("://")) {
                return@registerCustomCleanupHandler false
            }
            runCatching { remoteStorageCoordinator.nextcloudClient.abortChunkUploadByUuid(token) }.getOrDefault(false)
        }
    }

    val remoteStorageCoordinatorLazy = lazy {
        RemoteStorageCoordinator(
            serverConfigRepository = serverConfigRepository,
            endpointResolver = twoTierEndpointResolver,
            transferPolicy = serviceTransferPolicy,
            quotaMonitor = serviceQuotaMonitor,
            appContext = appContext,
            oauthCoordinator = oauth2PkceCoordinator,
            settingsPreferences = host.appSettingsPreferences,
            nextcloudDao = host.appDatabase.nextcloudDao(),
            networkChangeMonitor = networkChangeMonitor
        )
    }
    val remoteStorageCoordinator: RemoteStorageCoordinator get() = remoteStorageCoordinatorLazy.value
    val isRemoteStorageCoordinatorInitialized: Boolean get() = remoteStorageCoordinatorLazy.isInitialized()

    val immichApiClient: ImmichApiClient by lazy {
        ImmichApiClient(serverConfigRepository, twoTierEndpointResolver, serviceTransferPolicy, serviceQuotaMonitor)
    }
    val navidromeAuthCircuitBreaker: NavidromeAuthCircuitBreaker by lazy { NavidromeAuthCircuitBreaker() }
    val navidromeApiClient: NavidromeApiClient by lazy {
        NavidromeApiClient(serverConfigRepository, twoTierEndpointResolver, serviceTransferPolicy, serviceQuotaMonitor, navidromeAuthCircuitBreaker)
    }
    val navidromeOfflineCacheManager: NavidromeOfflineCacheManager by lazy {
        NavidromeOfflineCacheManager(
            context = appContext,
            navidromeDao = host.appDatabase.navidromeDao(),
            musicLibraryDao = host.appDatabase.musicLibraryDao(),
            settingsPreferences = host.appSettingsPreferences,
            quotaMonitor = serviceQuotaMonitor,
            localSpaceProbe = localDiskSpaceProbe,
            remoteTransferQueueProvider = { remoteTransferQueue }
        )
    }
    val navidromeInteractionSyncManager: NavidromeInteractionSyncManager by lazy {
        NavidromeInteractionSyncManager(navidromeApiClient, host.appDatabase.navidromeDao(), host.appDatabase.musicLibraryDao(), twoTierEndpointResolver)
    }
    val navidromeSyncEngine: NavidromeSyncEngine by lazy {
        NavidromeSyncEngine(
            apiClient = navidromeApiClient,
            configRepository = serverConfigRepository,
            musicLibraryDao = host.appDatabase.musicLibraryDao(),
            navidromeDao = host.appDatabase.navidromeDao(),
            offlineCacheManager = navidromeOfflineCacheManager,
            interactionSyncManager = navidromeInteractionSyncManager,
            playlistDao = host.appDatabase.playlistDao()
        )
    }
    val navidromeMedia3StreamFactory: NavidromeMedia3StreamFactory by lazy {
        NavidromeMedia3StreamFactory(appContext, navidromeApiClient, twoTierEndpointResolver, navidromeOfflineCacheManager, host.appDatabase.musicLibraryDao(), host.appSettingsPreferences, serviceQuotaMonitor)
    }
    val navidromeTransferExecutor: NavidromeTransferExecutor by lazy {
        NavidromeTransferExecutor(navidromeApiClient, navidromeOfflineCacheManager, host.appDatabase.musicLibraryDao(), host.exportDestinationManager, appContext.cacheDir)
    }
    fun clearNavidromeCaches() {
        if (host.isRemoteImageLoaderInitialized) NavidromeCoverArtCacheHygiene.evictAll(host.remoteImageLoader)
    }

    val jellyfinApiClient: JellyfinApiClient by lazy {
        JellyfinApiClient(serverConfigRepository, twoTierEndpointResolver, serviceTransferPolicy, serviceQuotaMonitor)
    }
    val jellyfinOfflineDownloadManager: JellyfinOfflineDownloadManager by lazy {
        JellyfinOfflineDownloadManager(
            context = appContext,
            jellyfinDao = host.appDatabase.jellyfinDao(),
            settingsPreferences = host.appSettingsPreferences,
            quotaMonitor = serviceQuotaMonitor,
            localSpaceProbe = localDiskSpaceProbe,
            remoteTransferQueueProvider = { remoteTransferQueue }
        )
    }
    val jellyfinProgressSyncManager: JellyfinProgressSyncManager by lazy {
        JellyfinProgressSyncManager(jellyfinApiClient, host.appDatabase.jellyfinDao(), twoTierEndpointResolver)
    }
    val jellyfinMedia3StreamFactory: JellyfinMedia3StreamFactory by lazy {
        JellyfinMedia3StreamFactory(
            context = appContext,
            apiClient = jellyfinApiClient,
            offlineDownloadManager = jellyfinOfflineDownloadManager,
            settingsPreferences = host.appSettingsPreferences,
            isCellularOrMeteredProvider = {
                val topo = networkChangeMonitor.topologyFlow.value
                !topo.isUnmetered && !topo.hasLanOrVpn
            }
        )
    }
    val jellyfinTransferExecutor: JellyfinTransferExecutor by lazy {
        JellyfinTransferExecutor(jellyfinApiClient, jellyfinOfflineDownloadManager, host.exportDestinationManager, appContext.cacheDir)
    }
    val dlnaCastSessionController: DlnaCastSessionController by lazy {
        DlnaCastSessionController(
            context = appContext,
            localFileServerController = host.localFileServerController,
            settingsPreferences = host.appSettingsPreferences,
            endpointResolver = twoTierEndpointResolver,
            jellyfinApiClientProvider = { jellyfinApiClient },
            jellyfinOfflineManagerProvider = { jellyfinOfflineDownloadManager },
            immichStreamFactoryProvider = { immichMedia3StreamFactory },
            navidromeStreamFactoryProvider = { navidromeMedia3StreamFactory },
            ensureRemoteStreamRegistryReady = { remoteStorageCoordinator },
            mountRegistryProvider = { host.mountRegistry }
        ).also { ctrl ->
            ctrl.unifiedCastControllerProvider = { host.unifiedCastSessionController }
        }
    }
    suspend fun clearJellyfinCaches() {
        if (host.isRemoteImageLoaderInitialized) JellyfinCoilCacheHygiene.evictAll(host.remoteImageLoader)
        runCatching { jellyfinOfflineDownloadManager.clearPinnedCache() }
        runCatching { host.appDatabase.jellyfinDao().clearPendingSyncForServer(JellyfinProtocol.DEFAULT_SERVER_ID) }
    }

    val audiobookshelfApiClient: AudiobookshelfApiClient by lazy {
        AudiobookshelfApiClient(serverConfigRepository, twoTierEndpointResolver, serviceTransferPolicy, serviceQuotaMonitor)
    }
    val audiobookshelfOfflineCacheManager: AudiobookshelfOfflineCacheManager by lazy {
        AudiobookshelfOfflineCacheManager(
            context = appContext,
            absDao = host.appDatabase.audiobookshelfDao(),
            settingsPreferences = host.appSettingsPreferences,
            quotaMonitor = serviceQuotaMonitor,
            localSpaceProbe = localDiskSpaceProbe,
            remoteTransferQueueProvider = { remoteTransferQueue }
        )
    }
    val audiobookshelfSessionSyncManager: AudiobookshelfSessionSyncManager by lazy {
        AudiobookshelfSessionSyncManager(audiobookshelfApiClient, host.appDatabase.audiobookshelfDao(), host.playbackProgressStore, twoTierEndpointResolver)
    }
    val audiobookshelfMedia3StreamFactory: AudiobookshelfMedia3StreamFactory by lazy {
        AudiobookshelfMedia3StreamFactory(audiobookshelfApiClient, audiobookshelfOfflineCacheManager, serviceQuotaMonitor)
    }
    val audiobookshelfTransferExecutor: AudiobookshelfTransferExecutor by lazy {
        AudiobookshelfTransferExecutor(audiobookshelfApiClient, audiobookshelfOfflineCacheManager)
    }
    suspend fun clearAudiobookshelfCaches() {
        if (host.isRemoteImageLoaderInitialized) AudiobookshelfCoilCacheHygiene.evictAll(host.remoteImageLoader)
        runCatching { audiobookshelfOfflineCacheManager.clearPinnedCache() }
        runCatching { host.appDatabase.audiobookshelfDao().clearPendingSyncForServer(AudiobookshelfProtocol.DEFAULT_SERVER_ID) }
    }

    val podcastFeedClient: PodcastFeedClient by lazy { PodcastFeedClient() }
    val podcastRepository: PodcastRepository by lazy {
        PodcastRepository(
            context = appContext,
            podcastDao = host.appDatabase.podcastDao(),
            feedClient = podcastFeedClient,
            progressStore = host.playbackProgressStore,
            settingsPreferences = host.appSettingsPreferences,
            unifiedTransferRegistry = unifiedTransferRegistry
        )
    }
    val gpodderSyncEngine: GpodderSyncEngine by lazy {
        GpodderSyncEngine(
            configRepository = serverConfigRepository,
            endpointResolver = twoTierEndpointResolver,
            transferPolicy = serviceTransferPolicy,
            podcastDao = host.appDatabase.podcastDao(),
            onSubscribeRemoteFeed = { feedUrl -> runCatching { podcastRepository.subscribeByUrl(feedUrl, enqueueSyncAction = false) }.isSuccess },
            onUnsubscribeRemoteFeed = { feedUrl -> podcastRepository.unsubscribe(feedUrl, enqueueSyncAction = false) }
        )
    }
    val listenBrainzScrobbleManager: ListenBrainzScrobbleManager by lazy {
        ListenBrainzScrobbleManager(serverConfigRepository, twoTierEndpointResolver, serviceTransferPolicy, host.appDatabase.playbackSessionLogDao())
    }

    val nextcloudNotesRepository: NextcloudNotesRepository by lazy {
        NextcloudNotesRepository(remoteStorageCoordinator.nextcloudOcsClient, host.appDatabase.nextcloudDao(), networkChangeMonitor)
    }
    suspend fun clearNextcloudCaches() {
        if (host.isRemoteImageLoaderInitialized) NextcloudPreviewCacheHygiene.evictAll(host.remoteImageLoader)
        remoteStorageCoordinator.evictCachesForService(RemoteServiceId.NEXTCLOUD)
        runCatching { host.appDatabase.nextcloudDao().clearChunkSessions() }
        runCatching { nextcloudNotesRepository.clearAllLocalCache() }
    }

    val localSendControllerLazy = lazy {
        LocalSendController(
            context = appContext,
            exportDestinationManager = host.exportDestinationManager,
            unifiedTransferRegistry = unifiedTransferRegistry
        )
    }
    val localSendController: LocalSendController get() = localSendControllerLazy.value
    val isLocalSendControllerInitialized: Boolean get() = localSendControllerLazy.isInitialized()

    val immichMedia3StreamFactory: ImmichMedia3StreamFactory by lazy {
        ImmichMedia3StreamFactory(appContext, serverConfigRepository, twoTierEndpointResolver)
    }
    val immichWorkingCacheManager: ImmichWorkingCacheManager by lazy {
        ImmichWorkingCacheManager(appContext, immichApiClient, host.scopedMediaStorage, localDiskSpaceProbe)
    }
    val localStorageSyncProvider: LocalStorageSyncProvider by lazy {
        LocalStorageSyncProvider(Environment.getExternalStorageDirectory(), "local:primary", appContext.getString(R.string.common_internal_storage))
    }
    val immichSyncStorageProvider: ImmichSyncStorageProvider by lazy { ImmichSyncStorageProvider(immichApiClient) }
    val syncStorageProviderRegistry: SyncStorageProviderRegistry by lazy {
        SyncStorageProviderRegistry().apply {
            register(localStorageSyncProvider)
            register(immichSyncStorageProvider)
            remoteStorageCoordinator.syncProviders().forEach { register(it) }
        }
    }
    val immichTransferExecutor: ImmichTransferExecutor by lazy {
        ImmichTransferExecutor(immichApiClient, host.scopedMediaStorage, host.exportDestinationManager, appContext.cacheDir)
    }
    val compositeRemoteTransferExecutor: CompositeRemoteTransferExecutor by lazy {
        CompositeRemoteTransferExecutor(
            immichExecutor = immichTransferExecutor,
            providerRegistry = syncStorageProviderRegistry,
            storage = host.scopedMediaStorage,
            exportDestinationManager = host.exportDestinationManager,
            tempRootDir = appContext.cacheDir,
            navidromeExecutor = navidromeTransferExecutor,
            jellyfinExecutor = jellyfinTransferExecutor,
            audiobookshelfExecutor = audiobookshelfTransferExecutor,
            opdsExecutor = opdsTransferExecutor
        )
    }
    val paperlessNgxApiClient: PaperlessNgxApiClient by lazy {
        PaperlessNgxApiClient(appContext, serverConfigRepository, twoTierEndpointResolver, serviceTransferPolicy, serviceQuotaMonitor)
    }
    val opdsCatalogClient: OpdsCatalogClient by lazy {
        OpdsCatalogClient(appContext, serverConfigRepository, twoTierEndpointResolver, serviceTransferPolicy)
    }
    val opdsTransferExecutor: OpdsTransferExecutor by lazy {
        OpdsTransferExecutor(appContext, opdsCatalogClient, host.exportDestinationManager)
    }

    val remoteTransferQueueLazy = lazy {
        RemoteTransferQueue(
            transferDao = host.appDatabase.remoteTransferDao(),
            endpointResolver = twoTierEndpointResolver,
            networkMonitor = networkChangeMonitor,
            transferPolicy = serviceTransferPolicy,
            quotaMonitor = serviceQuotaMonitor,
            privacyGuard = host.cloudAiPrivacyGuard,
            localSpaceProbe = localDiskSpaceProbe,
            workScheduler = WorkManagerTransferScheduler(appContext),
            settingsProvider = {
                val s = host.appSettingsPreferences.awaitLoadedSettings()
                TransferPolicySettingsSnapshot(
                    allowMobileDataTransfers = s.allowMobileDataTransfers,
                    autoUploadExportsEnabled = s.autoUploadExportsEnabled,
                    autoUploadTargetServiceId = RemoteServiceId.fromId(s.autoUploadTargetServiceId),
                    autoUploadRemotePath = s.autoUploadRemotePath,
                    protectedBucketIds = s.protectedBucketIds,
                    hiddenFeatureIds = s.hiddenFeatureIds,
                    showAllFeatures = s.showAllFeatures
                )
            },
            activityHistoryRepository = host.activityHistoryRepository,
            executor = compositeRemoteTransferExecutor,
            sessionUriCipher = AndroidKeystoreAesGcmCipher(keyAlias = "suite1337_transfer_session_aes256"),
            appContext = appContext,
            notificationController = host.transferNotificationController,
            fgsQuotaTracker = foregroundServiceQuotaTracker,
            unifiedTransferRegistry = unifiedTransferRegistry
        ).also { queue ->
            maintenanceScope.launch {
                queue.activeQueueFlow.collect { tasks ->
                    val running = tasks.count { it.statusEnum == RemoteTransferStatus.RUNNING }
                    val queued = tasks.count { it.statusEnum != RemoteTransferStatus.RUNNING }
                    remoteTransfersRunningAndQueued.value = running to queued
                }
            }
        }
    }
    val remoteTransferQueue: RemoteTransferQueue get() = remoteTransferQueueLazy.value

    val transferConversionHistoryManager: com.danielsapps.suite1337.core.transfer.TransferConversionHistoryManager by lazy {
        com.danielsapps.suite1337.core.transfer.TransferConversionHistoryManager(
            activityHistoryRepository = host.activityHistoryRepository,
            resumableTransferLedger = resumableTransferLedger,
            editConversionRegistry = host.unifiedEditConversionRegistry,
            folderSyncDao = host.appDatabase.folderSyncDao(),
            settingsPreferences = host.appSettingsPreferences,
            hiddenLanRootsProvider = {
                host.lanGalleryRepository.currentHiddenTiedRoots()
            }
        )
    }
}
