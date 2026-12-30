package com.danielsapps.suite1337.core.remote

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.cloud.BoxStorageClient
import com.danielsapps.suite1337.core.remote.cloud.CloudExplorerFileSystem
import com.danielsapps.suite1337.core.remote.cloud.CloudSyncStorageProvider
import com.danielsapps.suite1337.core.remote.cloud.DropboxStorageClient
import com.danielsapps.suite1337.core.remote.cloud.GoogleDriveStorageClient
import com.danielsapps.suite1337.core.remote.cloud.OneDriveStorageClient
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilitiesDecorator
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudOcsClient
import com.danielsapps.suite1337.data.local.InMemoryNextcloudDao
import com.danielsapps.suite1337.data.local.NextcloudDao
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.FtpsStorageClient
import com.danielsapps.suite1337.core.remote.protocols.ProtocolExplorerFileSystem
import com.danielsapps.suite1337.core.remote.protocols.ProtocolSyncStorageProvider
import com.danielsapps.suite1337.core.remote.protocols.RemoteEndpointHelper
import com.danielsapps.suite1337.core.remote.protocols.SftpStorageClient
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.s3.S3StorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem
import com.danielsapps.suite1337.core.remote.smb.SmbSessionPool
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbSyncStorageProvider
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.streaming.ParsedRemoteStreamUri
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamResolverRegistry
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamSessionManager
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Central coordinator owning the SMB2/SMB3, SFTP, FTPS, WebDAV, Consumer Cloud (Google Drive,
 * Dropbox, OneDrive, Box — strictly excluding MEGA), and AWS SigV4 S3 protocol clients, their
 * [ExplorerFileSystem] and [SyncStorageProvider] bridges, `.1337thumbs.pack` cache, and the
 * seekable [RemoteStreamSessionManager] delegate installed into [RemoteStreamResolverRegistry].
 */
class RemoteStorageCoordinator(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    appContext: Context? = null,
    installStreamRegistry: Boolean = true,
    val oauthCoordinator: OAuth2PkceCoordinator = OAuth2PkceCoordinator(serverConfigRepository),
    private val settingsPreferences: AppSettingsPreferences? = null,
    private val nextcloudDao: NextcloudDao = InMemoryNextcloudDao(),
    private val networkChangeMonitor: NetworkChangeMonitor? = null
) {
    private val appContext = appContext?.applicationContext
    private val ioCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun isOnAndroidMainThread(): Boolean =
        runCatching { android.os.Looper.getMainLooper()?.thread === Thread.currentThread() }
            .getOrDefault(false)

    private val thumbPackCacheLazy = lazy { SmbThumbnailPackCache(context = this.appContext) }
    val thumbPackCache: SmbThumbnailPackCache get() = thumbPackCacheLazy.value

    val universalThumbPackStore: com.danielsapps.suite1337.core.explorer.thumbs.UniversalFolderThumbPackStore by lazy {
        val baseDir = this.appContext?.cacheDir
            ?: java.io.File(System.getProperty("java.io.tmpdir", "."), "suite1337_cache")
        RemoteStorageMountSpecs.createUniversalThumbStore(baseDir)
    }

    val mirroredThumbDbStore: com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore by lazy {
        com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore(
            webpMemory = universalThumbPackStore.webpMemory,
            configuredRootProvider = {
                settingsPreferences?.settingsState?.value?.thumbnailsRootFolderPath
                    ?: AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH
            },
            fallbackRootProvider = { this.appContext?.getExternalFilesDir("Thumbnails") },
            onRootChanged = { newPath ->
                settingsPreferences?.let { prefs ->
                    ioCleanupScope.launch { runCatching { prefs.setThumbnailsRootFolderPath(newPath) } }
                }
            },
            canonicalServerSegmentResolver = { mountId, providerType, rawLabel ->
                com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.resolveCanonicalMirroredServerSegment(
                    mountId, providerType, rawLabel,
                    serverConfigRepository.configsFlow.value, serverConfigRepository.extraProfilesFlow.value
                )
            }
        )
    }

    val premadeThumbDbSeeder: com.danielsapps.suite1337.core.explorer.thumbs.PremadeThumbDbSeeder by lazy {
        RemoteStorageMountSpecs.createPremadeThumbDbSeeder(this.appContext, universalThumbPackStore)
    }

    private val thumbPackManagerLazy = lazy {
        val baseDir = this.appContext?.cacheDir
            ?: java.io.File(System.getProperty("java.io.tmpdir", "."), "suite1337_cache")
        SmbThumbnailPackManager(
            localThumbCacheDir = java.io.File(baseDir, "smb_thumb_cache"),
            enableLegacyAppCacheWrites = false,
            universalThumbPackStore = universalThumbPackStore,
            premadeThumbDbSeeder = premadeThumbDbSeeder
        ).also { mgr ->
            mgr.folderScheduler.mirroredThumbDbStore = mirroredThumbDbStore
            mgr.folderScheduler.serverLabelProvider = { mountId -> serverLabelForMountId(mountId) }
        }
    }
    val thumbPackManager: SmbThumbnailPackManager get() = thumbPackManagerLazy.value

    @Volatile
    var thumbnailLocationQueueCoordinator: com.danielsapps.suite1337.core.explorer.thumbs.ThumbnailLocationQueueCoordinator? = null

    private val smbSessionPoolLazy = lazy { SmbSessionPool() }
    val smbSessionPool: SmbSessionPool get() = smbSessionPoolLazy.value

    private val smbClientLazy = lazy {
        SmbStorageClient(
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor,
            sessionPool = smbSessionPool,
            thumbPackCache = thumbPackCache
        ).also { client ->
            client.mirroredThumbDbStoreProvider = { mirroredThumbDbStore }
            client.serverLabelProvider = { serverLabelForMountId(SmbStorageClient.DEFAULT_MOUNT_ID) }
        }
    }
    val smbClient: SmbStorageClient get() = smbClientLazy.value

    private val smbFileSystemLazy = lazy { SmbExplorerFileSystem(smbClient) }
    val smbFileSystem: ExplorerFileSystem get() = smbFileSystemLazy.value

    private val smbSyncProviderLazy = lazy { SmbSyncStorageProvider(smbClient) }
    val smbSyncProvider: SyncStorageProvider get() = smbSyncProviderLazy.value

    private val sftpClientLazy = lazy {
        SftpStorageClient(
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor
        )
    }
    val sftpClient: SftpStorageClient get() = sftpClientLazy.value

    private val sftpFileSystemLazy = lazy { ProtocolExplorerFileSystem(sftpClient) }
    val sftpFileSystem: ExplorerFileSystem get() = sftpFileSystemLazy.value

    private val sftpSyncProviderLazy = lazy { ProtocolSyncStorageProvider(sftpClient) }
    val sftpSyncProvider: SyncStorageProvider get() = sftpSyncProviderLazy.value

    private val ftpsClientLazy = lazy {
        FtpsStorageClient(
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor
        )
    }
    val ftpsClient: FtpsStorageClient get() = ftpsClientLazy.value

    private val ftpsFileSystemLazy = lazy { ProtocolExplorerFileSystem(ftpsClient) }
    val ftpsFileSystem: ExplorerFileSystem get() = ftpsFileSystemLazy.value

    private val ftpsSyncProviderLazy = lazy { ProtocolSyncStorageProvider(ftpsClient) }
    val ftpsSyncProvider: SyncStorageProvider get() = ftpsSyncProviderLazy.value

    private val webDavClientLazy = lazy {
        WebDavStorageClient(
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor
        )
    }
    val webDavClient: WebDavStorageClient get() = webDavClientLazy.value

    private val webDavFileSystemLazy = lazy { ProtocolExplorerFileSystem(webDavClient) }
    val webDavFileSystem: ExplorerFileSystem get() = webDavFileSystemLazy.value

    private val webDavSyncProviderLazy = lazy { ProtocolSyncStorageProvider(webDavClient) }
    val webDavSyncProvider: SyncStorageProvider get() = webDavSyncProviderLazy.value

    private val nextcloudOcsClientLazy = lazy {
        NextcloudOcsClient(
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            quotaMonitor = quotaMonitor,
            networkChangeMonitor = networkChangeMonitor
        )
    }
    val nextcloudOcsClient: NextcloudOcsClient get() = nextcloudOcsClientLazy.value

    private val nextcloudClientLazy = lazy {
        NextcloudCapabilitiesDecorator(
            delegate = webDavClient,
            ocsClient = nextcloudOcsClient,
            serverConfigRepository = serverConfigRepository,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor,
            nextcloudDao = nextcloudDao
        )
    }
    val nextcloudClient: NextcloudCapabilitiesDecorator get() = nextcloudClientLazy.value

    private val nextcloudFileSystemLazy = lazy { ProtocolExplorerFileSystem(nextcloudClient) }
    val nextcloudFileSystem: ExplorerFileSystem get() = nextcloudFileSystemLazy.value

    private val nextcloudSyncProviderLazy = lazy { ProtocolSyncStorageProvider(nextcloudClient) }
    val nextcloudSyncProvider: SyncStorageProvider get() = nextcloudSyncProviderLazy.value

    private val googleDriveClientLazy = lazy {
        GoogleDriveStorageClient(
            serverConfigRepository = serverConfigRepository,
            oauthCoordinator = oauthCoordinator,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor
        )
    }
    val googleDriveClient: GoogleDriveStorageClient get() = googleDriveClientLazy.value

    private val googleDriveFileSystemLazy = lazy { CloudExplorerFileSystem(googleDriveClient) }
    val googleDriveFileSystem: ExplorerFileSystem get() = googleDriveFileSystemLazy.value

    private val googleDriveSyncProviderLazy = lazy { CloudSyncStorageProvider(googleDriveClient) }
    val googleDriveSyncProvider: SyncStorageProvider get() = googleDriveSyncProviderLazy.value

    private val dropboxClientLazy = lazy {
        DropboxStorageClient(
            serverConfigRepository = serverConfigRepository,
            oauthCoordinator = oauthCoordinator,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor
        )
    }
    val dropboxClient: DropboxStorageClient get() = dropboxClientLazy.value

    private val dropboxFileSystemLazy = lazy { CloudExplorerFileSystem(dropboxClient) }
    val dropboxFileSystem: ExplorerFileSystem get() = dropboxFileSystemLazy.value

    private val dropboxSyncProviderLazy = lazy { CloudSyncStorageProvider(dropboxClient) }
    val dropboxSyncProvider: SyncStorageProvider get() = dropboxSyncProviderLazy.value

    private val oneDriveClientLazy = lazy {
        OneDriveStorageClient(
            serverConfigRepository = serverConfigRepository,
            oauthCoordinator = oauthCoordinator,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor
        )
    }
    val oneDriveClient: OneDriveStorageClient get() = oneDriveClientLazy.value

    private val oneDriveFileSystemLazy = lazy { CloudExplorerFileSystem(oneDriveClient) }
    val oneDriveFileSystem: ExplorerFileSystem get() = oneDriveFileSystemLazy.value

    private val oneDriveSyncProviderLazy = lazy { CloudSyncStorageProvider(oneDriveClient) }
    val oneDriveSyncProvider: SyncStorageProvider get() = oneDriveSyncProviderLazy.value

    private val boxClientLazy = lazy {
        BoxStorageClient(
            serverConfigRepository = serverConfigRepository,
            oauthCoordinator = oauthCoordinator,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor
        )
    }
    val boxClient: BoxStorageClient get() = boxClientLazy.value

    private val boxFileSystemLazy = lazy { CloudExplorerFileSystem(boxClient) }
    val boxFileSystem: ExplorerFileSystem get() = boxFileSystemLazy.value

    private val boxSyncProviderLazy = lazy { CloudSyncStorageProvider(boxClient) }
    val boxSyncProvider: SyncStorageProvider get() = boxSyncProviderLazy.value

    private val s3ClientLazy = lazy {
        S3StorageClient(
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            transferPolicy = transferPolicy,
            quotaMonitor = quotaMonitor
        )
    }
    val s3Client: S3StorageClient get() = s3ClientLazy.value

    private val s3FileSystemLazy = lazy { CloudExplorerFileSystem(s3Client) }
    val s3FileSystem: ExplorerFileSystem get() = s3FileSystemLazy.value

    private val s3SyncProviderLazy = lazy { CloudSyncStorageProvider(s3Client) }
    val s3SyncProvider: SyncStorageProvider get() = s3SyncProviderLazy.value

    private val streamSessionManagerLazy = lazy {
        RemoteStreamSessionManager(
            sourceOpener = ::openRandomAccessSourceForStream
        )
    }
    val streamSessionManager: RemoteStreamSessionManager get() = streamSessionManagerLazy.value

    val configsFlow: StateFlow<Map<RemoteServiceId, RemoteServiceConfig>>
        get() = serverConfigRepository.configsFlow

    val extraProfilesFlow: StateFlow<List<SavedRemoteServerProfile>>
        get() = serverConfigRepository.extraProfilesFlow

    val endpointStatesFlow: StateFlow<Map<RemoteServiceId, EndpointResolutionSnapshot>>
        get() = endpointResolver.statesFlow

    private val extraClients = ConcurrentHashMap<String, ExtraClientHandle>()

    private fun getOrCreateExtraHandle(profile: SavedRemoteServerProfile): ExtraClientHandle? =
        extraClients[extraMountIdFor(profile.config.serviceId, profile.profileId)]
            ?.takeIf { it.serviceId == profile.config.serviceId }
            ?: RemoteStorageMountSpecs.createExtraHandle(
                profile = profile,
                serverConfigRepository = serverConfigRepository,
                endpointResolver = endpointResolver,
                transferPolicy = transferPolicy,
                quotaMonitor = quotaMonitor,
                smbSessionPool = smbSessionPool,
                thumbPackCache = thumbPackCache,
                mirroredThumbDbStoreProvider = { mirroredThumbDbStore },
                serverLabelProvider = {
                    serverLabelForMountId(extraMountIdFor(profile.config.serviceId, profile.profileId))
                }
            )?.also { extraClients[it.mountId] = it }

    init {
        endpointResolver.openSmbSessionChecker = { serverId ->
            smbSessionPoolLazy.isInitialized() && smbSessionPool.hasOpenSession(serverId)
        }
        if (installStreamRegistry) {
            RemoteStreamResolverRegistry.install(
                object : RemoteStreamResolverRegistry.StreamDelegate {
                    override val sessionManager: RemoteStreamSessionManager
                        get() = streamSessionManager

                    override fun openDirectStream(
                        parsed: ParsedRemoteStreamUri,
                        offsetBytes: Long
                    ): InputStream = runBlocking(Dispatchers.IO) {
                        openInputStreamForParsedUri(parsed, offsetBytes)
                    }
                }
            )
        }
    }

    fun syncProviders(): List<SyncStorageProvider> = listOf(
        smbSyncProvider,
        sftpSyncProvider,
        ftpsSyncProvider,
        webDavSyncProvider,
        nextcloudSyncProvider,
        googleDriveSyncProvider,
        dropboxSyncProvider,
        oneDriveSyncProvider,
        boxSyncProvider,
        s3SyncProvider
    )

    fun activeExplorerMounts(): List<Pair<ExplorerMount, ExplorerFileSystem>> {
        val settings = settingsPreferences?.settingsState?.value ?: AppSettings()
        if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
            return emptyList()
        }
        val configs = serverConfigRepository.configsFlow.value
        val states = endpointResolver.statesFlow.value
        val result = ArrayList<Pair<ExplorerMount, ExplorerFileSystem>>(8)

        STORAGE_SERVICE_SPECS.forEach { spec ->
            val cfg = configs[spec.serviceId]
            val isMountReady = cfg != null && cfg.isActivelyConfigured(settings)
            if (isMountReady && cfg != null) {
                val snap = states[spec.serviceId]
                val hostLabel = when {
                    spec.serviceId.isOAuthConsumerCloud -> cfg.oauthAccountEmailOrName.trim()
                    spec.serviceId == RemoteServiceId.S3 -> buildString {
                        val b = cfg.effectiveS3Bucket
                        if (b.isNotBlank()) append(b)
                        val p = cfg.effectiveS3Prefix
                        if (p.isNotBlank()) append("/$p")
                    }
                    else -> RemoteEndpointHelper.extractUriHost(
                        snap?.activeBaseUrl ?: cfg.tier1LocalUrl.ifBlank { cfg.effectiveTier2Url }
                    ).orEmpty()
                }
                val ctx = this.appContext
                val subtitle = RemoteStorageMountSpecs.formatMountSubtitle(ctx, spec, cfg, snap, hostLabel)
                val displayLabel = cfg.displayLabel.takeIf {
                    it.isNotBlank() && it != cfg.serviceId.displayName
                } ?: if (hostLabel.isNotBlank()) "${spec.shortLabel} ($hostLabel)" else spec.shortLabel

                val fs = fileSystemForMountId(spec.mountId) ?: return@forEach
                val mount = ExplorerMount(
                    mountId = spec.mountId,
                    displayName = displayLabel,
                    subtitle = subtitle,
                    providerType = spec.providerType,
                    rootPath = "/",
                    rootUriString = RemoteStreamUri.build(spec.providerType, spec.mountId, "/"),
                    isRemovable = false,
                    isReadOnly = false,
                    isGrantValid = true
                )
                result += mount to fs
            }
        }

        val activeExtraIds = HashSet<String>()
        serverConfigRepository.extraProfilesFlow.value.forEach { profile ->
            val cfg = profile.config
            val spec = STORAGE_SERVICE_SPECS.firstOrNull { it.serviceId == cfg.serviceId } ?: return@forEach
            if (!cfg.isActivelyConfigured(settings)) return@forEach
            val handle = getOrCreateExtraHandle(profile) ?: return@forEach
            activeExtraIds += handle.mountId
            val hostLabel = if (cfg.serviceId == RemoteServiceId.S3) {
                buildString {
                    val b = cfg.effectiveS3Bucket
                    if (b.isNotBlank()) append(b)
                    val p = cfg.effectiveS3Prefix
                    if (p.isNotBlank()) append("/$p")
                }
            } else {
                RemoteEndpointHelper.extractUriHost(
                    cfg.tier1LocalUrl.ifBlank { cfg.effectiveTier2Url }
                ).orEmpty()
            }
            val displayLabel = cfg.displayLabel.takeIf { it.isNotBlank() } ?: hostLabel.ifBlank { spec.shortLabel }
            val subtitle = listOfNotNull(
                hostLabel.takeIf { it.isNotBlank() },
                cfg.username.trim().takeIf { it.isNotBlank() }
            ).joinToString("  ").ifBlank { spec.shortLabel }
            result += ExplorerMount(
                mountId = handle.mountId,
                displayName = displayLabel,
                subtitle = subtitle,
                providerType = spec.providerType,
                rootPath = "/",
                rootUriString = RemoteStreamUri.build(spec.providerType, handle.mountId, "/"),
                isRemovable = true,
                isReadOnly = false,
                isGrantValid = true
            ) to handle.fileSystem
        }
        extraClients.keys.filter { it !in activeExtraIds }.forEach { staleId ->
            extraClients.remove(staleId)?.evict?.invoke()
        }
        return result
    }

    /**
     * Suspends until the first DataStore snapshot of saved servers is available, so cold-start
     * transfer reconciliation / WorkManager retries never resolve a mount against the empty
     * default config map.
     */
    suspend fun awaitServerConfigsLoaded(): Boolean = serverConfigRepository.awaitInitialSnapshot()

    /** Off-main-thread callers (transfer coroutines, workers) block briefly until the snapshot exists. */
    private fun ensureServerConfigsLoadedOffMain() {
        if (serverConfigRepository.isInitialSnapshotLoaded || isOnAndroidMainThread()) return
        runBlocking { serverConfigRepository.awaitInitialSnapshot(timeoutMs = 5_000L) }
    }

    fun resolveCanonicalMountId(
        rawMountIdOrAuthority: String,
        preferredService: RemoteServiceId? = null
    ): String? {
        ensureServerConfigsLoadedOffMain()
        return com.danielsapps.suite1337.core.remote.smb.SmbServerAuthorityMatcher.resolveCanonicalMountId(
            rawAuthorityOrMountId = rawMountIdOrAuthority,
            primaryConfigs = serverConfigRepository.configsFlow.value,
            extraProfiles = serverConfigRepository.extraProfilesFlow.value,
            activeMountIds = REMOTE_MOUNT_IDS + extraClients.keys,
            preferredService = preferredService
        )
    }

    fun smbClientForMountId(mountId: String): SmbStorageClient? {
        val canonical = resolveCanonicalMountId(mountId, preferredService = RemoteServiceId.SMB) ?: mountId
        if (canonical == SmbStorageClient.DEFAULT_MOUNT_ID) return smbClient
        extraClients[canonical]?.smbClient?.let { return it }
        val extraProfileId = extraProfileIdFromMountId(canonical) ?: return null
        val profile = serverConfigRepository.extraProfilesFlow.value
            .firstOrNull { it.profileId == extraProfileId && it.config.serviceId == RemoteServiceId.SMB }
            ?: return null
        return getOrCreateExtraHandle(profile)?.smbClient
    }

    fun fileSystemForMountId(mountId: String): ExplorerFileSystem? {
        val canonical = resolveCanonicalMountId(mountId) ?: mountId
        return when (canonical) {
            SmbStorageClient.DEFAULT_MOUNT_ID -> smbFileSystem
            SftpStorageClient.DEFAULT_MOUNT_ID -> sftpFileSystem
            FtpsStorageClient.DEFAULT_MOUNT_ID -> ftpsFileSystem
            WebDavStorageClient.DEFAULT_MOUNT_ID -> webDavFileSystem
            NextcloudCapabilitiesDecorator.DEFAULT_MOUNT_ID -> nextcloudFileSystem
            GoogleDriveStorageClient.DEFAULT_MOUNT_ID -> googleDriveFileSystem
            DropboxStorageClient.DEFAULT_MOUNT_ID -> dropboxFileSystem
            OneDriveStorageClient.DEFAULT_MOUNT_ID -> oneDriveFileSystem
            BoxStorageClient.DEFAULT_MOUNT_ID -> boxFileSystem
            S3StorageClient.DEFAULT_MOUNT_ID -> s3FileSystem
            else -> {
                extraClients[canonical]?.fileSystem ?: run {
                    val extraProfileId = extraProfileIdFromMountId(canonical) ?: return null
                    val profile = serverConfigRepository.extraProfilesFlow.value
                        .firstOrNull { it.profileId == extraProfileId }
                        ?: return null
                    getOrCreateExtraHandle(profile)?.fileSystem
                }
            }
        }
    }

    fun endpointStateForMountId(mountId: String): EndpointResolutionSnapshot? {
        val serviceId = serviceIdForMountId(mountId) ?: return null
        return endpointResolver.getSnapshot(serviceId)
    }

    suspend fun refreshQuotaForService(serviceId: RemoteServiceId): ExplorerStorageQuota? =
        withContext(Dispatchers.IO) {
            val settings = settingsPreferences?.settingsState?.value ?: AppSettings()
            val cfg = serverConfigRepository.configsFlow.value[serviceId]
            if (!serviceId.featureIds.all { settings.isFeatureIdVisible(it) }) return@withContext null
            if (cfg != null && (!cfg.isEnabled || !cfg.hasSavedCredentials || !cfg.hasAnyEndpoint)) return@withContext null
            when (serviceId) {
                RemoteServiceId.SMB -> smbClient.getStorageQuota()
                RemoteServiceId.SFTP -> sftpClient.getStorageQuota()
                RemoteServiceId.FTPS -> ftpsClient.getStorageQuota()
                RemoteServiceId.WEBDAV -> webDavClient.getStorageQuota()
                RemoteServiceId.NEXTCLOUD -> nextcloudClient.getStorageQuota()
                RemoteServiceId.GOOGLE_DRIVE -> googleDriveClient.getStorageQuota()
                RemoteServiceId.DROPBOX -> dropboxClient.getStorageQuota()
                RemoteServiceId.ONEDRIVE -> oneDriveClient.getStorageQuota()
                RemoteServiceId.BOX -> boxClient.getStorageQuota()
                RemoteServiceId.S3 -> s3Client.getStorageQuota()
                else -> null
            }
        }

    fun syncProviderForServiceId(serviceId: RemoteServiceId): SyncStorageProvider? = when (serviceId) {
        RemoteServiceId.SMB -> smbSyncProvider
        RemoteServiceId.SFTP -> sftpSyncProvider
        RemoteServiceId.FTPS -> ftpsSyncProvider
        RemoteServiceId.WEBDAV -> webDavSyncProvider
        RemoteServiceId.NEXTCLOUD -> nextcloudSyncProvider
        RemoteServiceId.GOOGLE_DRIVE -> googleDriveSyncProvider
        RemoteServiceId.DROPBOX -> dropboxSyncProvider
        RemoteServiceId.ONEDRIVE -> oneDriveSyncProvider
        RemoteServiceId.BOX -> boxSyncProvider
        RemoteServiceId.S3 -> s3SyncProvider
        else -> null
    }

    fun evictIdleSessions(forceAll: Boolean = false) {
        if (isOnAndroidMainThread()) {
            ioCleanupScope.launch { evictIdleSessionsBlocking(forceAll) }
        } else {
            evictIdleSessionsBlocking(forceAll)
        }
    }

    private fun evictIdleSessionsBlocking(forceAll: Boolean) {
        if (smbSessionPoolLazy.isInitialized()) {
            if (forceAll) smbSessionPool.evictAll() else smbSessionPool.evictIdleConnections()
        }
        if (sftpClientLazy.isInitialized()) {
            if (forceAll) sftpClient.evictConnections() else sftpClient.evictIdleConnections()
        }
        if (ftpsClientLazy.isInitialized()) {
            if (forceAll) ftpsClient.evictConnections() else ftpsClient.evictIdleConnections()
        }
        if (forceAll) {
            if (webDavClientLazy.isInitialized()) webDavClient.evictConnections()
            if (nextcloudClientLazy.isInitialized()) nextcloudClient.evictConnections()
            if (googleDriveClientLazy.isInitialized()) googleDriveClient.evictConnections()
            if (dropboxClientLazy.isInitialized()) dropboxClient.evictConnections()
            if (oneDriveClientLazy.isInitialized()) oneDriveClient.evictConnections()
            if (boxClientLazy.isInitialized()) boxClient.evictConnections()
            if (s3ClientLazy.isInitialized()) s3Client.evictConnections()
            if (streamSessionManagerLazy.isInitialized()) streamSessionManager.evictAll()
        }
    }

    suspend fun evictCachesForServiceAsync(serviceId: RemoteServiceId) = withContext(Dispatchers.IO) {
        evictCachesForServiceBlocking(serviceId)
    }

    fun evictCachesForService(serviceId: RemoteServiceId) {
        if (isOnAndroidMainThread()) {
            ioCleanupScope.launch { evictCachesForServiceBlocking(serviceId) }
        } else {
            evictCachesForServiceBlocking(serviceId)
        }
    }

    private fun evictCachesForServiceBlocking(serviceId: RemoteServiceId) {
        fun evictStreamIfInitialized(mountId: String) {
            if (streamSessionManagerLazy.isInitialized()) {
                streamSessionManager.evictMount(mountId)
            }
        }
        when (serviceId) {
            RemoteServiceId.SMB -> {
                if (smbSessionPoolLazy.isInitialized()) smbSessionPool.evictAll()
                evictStreamIfInitialized(SmbStorageClient.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.SFTP -> {
                if (sftpClientLazy.isInitialized()) sftpClient.evictConnections()
                evictStreamIfInitialized(SftpStorageClient.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.FTPS -> {
                if (ftpsClientLazy.isInitialized()) ftpsClient.evictConnections()
                evictStreamIfInitialized(FtpsStorageClient.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.WEBDAV -> {
                if (webDavClientLazy.isInitialized()) webDavClient.evictConnections()
                evictStreamIfInitialized(WebDavStorageClient.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.NEXTCLOUD -> {
                if (nextcloudClientLazy.isInitialized()) nextcloudClient.evictConnections()
                if (nextcloudOcsClientLazy.isInitialized()) nextcloudOcsClient.clearSessionCache()
                evictStreamIfInitialized(NextcloudCapabilitiesDecorator.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.GOOGLE_DRIVE -> {
                if (googleDriveClientLazy.isInitialized()) googleDriveClient.evictConnections()
                evictStreamIfInitialized(GoogleDriveStorageClient.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.DROPBOX -> {
                if (dropboxClientLazy.isInitialized()) dropboxClient.evictConnections()
                evictStreamIfInitialized(DropboxStorageClient.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.ONEDRIVE -> {
                if (oneDriveClientLazy.isInitialized()) oneDriveClient.evictConnections()
                evictStreamIfInitialized(OneDriveStorageClient.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.BOX -> {
                if (boxClientLazy.isInitialized()) boxClient.evictConnections()
                evictStreamIfInitialized(BoxStorageClient.DEFAULT_MOUNT_ID)
            }
            RemoteServiceId.S3 -> {
                if (s3ClientLazy.isInitialized()) s3Client.evictConnections()
                evictStreamIfInitialized(S3StorageClient.DEFAULT_MOUNT_ID)
            }
            else -> Unit
        }
    }

    suspend fun evictCachesForExtraProfileAsync(mountId: String) = withContext(Dispatchers.IO) {
        evictCachesForExtraProfileBlocking(mountId)
    }

    fun evictCachesForExtraProfile(mountId: String) {
        if (isOnAndroidMainThread()) {
            ioCleanupScope.launch { evictCachesForExtraProfileBlocking(mountId) }
        } else {
            evictCachesForExtraProfileBlocking(mountId)
        }
    }

    private fun evictCachesForExtraProfileBlocking(mountId: String) {
        extraClients.remove(mountId)?.evict?.invoke()
        if (streamSessionManagerLazy.isInitialized()) {
            streamSessionManager.evictMount(mountId)
        }
    }

    /**
     * Immediately pauses background SMB thumbnail generation for [mountIds], cancels in-flight
     * thumbnail sweeps overlapping [sourcePathsByMount], and closes open thumbnail file handles
     * so `DiskEntry.rename` never hits `STATUS_SHARING_VIOLATION` on TrueNAS/Samba.
     */
    fun beginMoveThumbnailPause(
        mountIds: Set<String>,
        sourcePathsByMount: Map<String, Collection<String>>
    ): java.io.Closeable {
        val pausedMountIds = mountIds.filter { it.isNotBlank() }.distinct()
        pausedMountIds.forEach { mountId ->
            com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity.begin(mountId)
            val paths = sourcePathsByMount[mountId].orEmpty()
            if (thumbPackManagerLazy.isInitialized()) {
                thumbPackManager.folderScheduler.cancelInFlightUnderPaths(mountId, paths)
            }
            smbClientForMountId(mountId)?.closeOpenThumbnailHandlesUnder(paths)
        }
        return java.io.Closeable {
            pausedMountIds.forEach { mountId ->
                runCatching { com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity.end(mountId) }
            }
        }
    }

    fun serverLabelForMountId(mountId: String): String {
        val provider = serviceIdForMountId(mountId)?.let {
            RemoteStorageMountSpecs.SPECS.firstOrNull { spec -> spec.serviceId == it }?.providerType
        } ?: ExplorerProviderType.SMB
        return com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.resolveCanonicalMirroredServerSegment(
            mountId, provider, "",
            serverConfigRepository.configsFlow.value, serverConfigRepository.extraProfilesFlow.value
        )
    }

    suspend fun openInputStreamForParsedUri(
        parsed: ParsedRemoteStreamUri,
        offsetBytes: Long
    ): InputStream = withContext(Dispatchers.IO) {
        when (parsed.mountId) {
            SmbStorageClient.DEFAULT_MOUNT_ID -> smbClient.openInputStream(parsed.virtualPath, offsetBytes)
            SftpStorageClient.DEFAULT_MOUNT_ID -> sftpClient.openInputStream(parsed.virtualPath, offsetBytes)
            FtpsStorageClient.DEFAULT_MOUNT_ID -> ftpsClient.openInputStream(parsed.virtualPath, offsetBytes)
            WebDavStorageClient.DEFAULT_MOUNT_ID -> webDavClient.openInputStream(parsed.virtualPath, offsetBytes)
            NextcloudCapabilitiesDecorator.DEFAULT_MOUNT_ID -> nextcloudClient.openInputStream(parsed.virtualPath, offsetBytes)
            GoogleDriveStorageClient.DEFAULT_MOUNT_ID -> googleDriveClient.openInputStream(parsed.virtualPath, offsetBytes)
            DropboxStorageClient.DEFAULT_MOUNT_ID -> dropboxClient.openInputStream(parsed.virtualPath, offsetBytes)
            OneDriveStorageClient.DEFAULT_MOUNT_ID -> oneDriveClient.openInputStream(parsed.virtualPath, offsetBytes)
            BoxStorageClient.DEFAULT_MOUNT_ID -> boxClient.openInputStream(parsed.virtualPath, offsetBytes)
            S3StorageClient.DEFAULT_MOUNT_ID -> s3Client.openInputStream(parsed.virtualPath, offsetBytes)
            else -> extraClients[parsed.mountId]?.openStream?.invoke(parsed.virtualPath, offsetBytes)
                ?: throw IOException("Unknown remote mountId '${parsed.mountId}'")
        }
    }

    private fun openRandomAccessSourceForStream(parsed: ParsedRemoteStreamUri): RemoteRandomAccessSource =
        runBlocking(Dispatchers.IO) {
            when (parsed.mountId) {
                SmbStorageClient.DEFAULT_MOUNT_ID -> smbClient.openRemoteRandomAccessSource(parsed.virtualPath)
                SftpStorageClient.DEFAULT_MOUNT_ID -> sftpClient.openRemoteRandomAccessSource(parsed.virtualPath)
                FtpsStorageClient.DEFAULT_MOUNT_ID -> ftpsClient.openRemoteRandomAccessSource(parsed.virtualPath)
                WebDavStorageClient.DEFAULT_MOUNT_ID -> webDavClient.openRemoteRandomAccessSource(parsed.virtualPath)
                NextcloudCapabilitiesDecorator.DEFAULT_MOUNT_ID -> nextcloudClient.openRemoteRandomAccessSource(parsed.virtualPath)
                GoogleDriveStorageClient.DEFAULT_MOUNT_ID -> googleDriveClient.openRemoteRandomAccessSource(parsed.virtualPath)
                DropboxStorageClient.DEFAULT_MOUNT_ID -> dropboxClient.openRemoteRandomAccessSource(parsed.virtualPath)
                OneDriveStorageClient.DEFAULT_MOUNT_ID -> oneDriveClient.openRemoteRandomAccessSource(parsed.virtualPath)
                BoxStorageClient.DEFAULT_MOUNT_ID -> boxClient.openRemoteRandomAccessSource(parsed.virtualPath)
                S3StorageClient.DEFAULT_MOUNT_ID -> s3Client.openRemoteRandomAccessSource(parsed.virtualPath)
                else -> extraClients[parsed.mountId]?.openRandomAccess?.invoke(parsed.virtualPath)
                    ?: throw IOException("Unknown remote stream mountId '${parsed.mountId}'")
            }
        }

    companion object {
        private val STORAGE_SERVICE_SPECS: List<StorageServiceSpec> get() = RemoteStorageMountSpecs.SPECS

        val REMOTE_MOUNT_IDS: Set<String> get() = RemoteStorageMountSpecs.REMOTE_MOUNT_IDS

        fun extraMountIdFor(serviceId: RemoteServiceId, profileId: String): String =
            "${serviceId.id}_extra_$profileId"

        fun extraProfileIdFromMountId(mountId: String?): String? {
            val raw = mountId ?: return null
            val idx = raw.indexOf("_extra_")
            return if (idx > 0 && idx + 7 < raw.length) raw.substring(idx + 7) else null
        }

        fun isRemoteMountId(mountId: String?): Boolean =
            mountId != null && (mountId in REMOTE_MOUNT_IDS || "_extra_" in mountId)

        fun serviceIdForMountId(mountId: String?): RemoteServiceId? {
            val raw = mountId ?: return null
            STORAGE_SERVICE_SPECS.firstOrNull { it.mountId == raw }?.let { return it.serviceId }
            val prefix = raw.substringBefore("_extra_", "")
            return if (prefix.isNotEmpty()) RemoteServiceId.fromId(prefix) else null
        }
    }
}
