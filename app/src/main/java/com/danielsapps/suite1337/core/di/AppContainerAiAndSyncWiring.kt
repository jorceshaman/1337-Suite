package com.danielsapps.suite1337.core.di

import android.content.Context
import android.media.MediaScannerConnection
import com.danielsapps.suite1337.core.ai.enhancer.AiImageEnhancerEngine
import com.danielsapps.suite1337.core.ai.enhancer.CustomModelConverter
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintApiClient
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.local.OnnxModelDownloadManager
import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudByokPolicySnapshot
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
import com.danielsapps.suite1337.core.backup.AndroidSuiteBackupDataSource
import com.danielsapps.suite1337.core.backup.SuiteBackupManager
import com.danielsapps.suite1337.core.conversion.FormatConversionExecutor
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.archive.ArchiveManager
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorVaultManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.host.LocalFileServerController
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.ShizukuPrivilegeManager
import com.danielsapps.suite1337.core.explorer.provider.SuiteDocumentsProvider
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataAnalyzer
import com.danielsapps.suite1337.core.remote.sync.ExplorerFileSystemLocalSyncEndpoint
import com.danielsapps.suite1337.core.remote.sync.FolderSyncEngine
import com.danielsapps.suite1337.core.remote.sync.toDomain
import com.danielsapps.suite1337.core.remote.sync.LocalDeleteOutcome
import com.danielsapps.suite1337.core.remote.sync.LocalSyncDeleteHandler
import com.danielsapps.suite1337.core.scheduler.AndroidMemorySnapshotProvider
import com.danielsapps.suite1337.core.scheduler.AvailableRamGate
import com.danielsapps.suite1337.core.scheduler.MultiLaneJobScheduler
import com.danielsapps.suite1337.core.security.AndroidKeystoreSecretVault
import com.danielsapps.suite1337.core.security.SecretVault
import com.danielsapps.suite1337.core.workflow.AndroidWorkflowStepDriver
import com.danielsapps.suite1337.core.workflow.WorkflowExecutionEngine
import com.danielsapps.suite1337.core.workflow.WorkflowPresetRepository
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal class AppContainerAiAndSyncWiring(
    private val appContext: Context,
    private val maintenanceScope: CoroutineScope,
    private val host: AppContainer,
    private val passiveAiCapabilitiesFlow: MutableStateFlow<Set<LocalAiCapability>>,
    private val passiveInstalledAiModelsFlow: MutableStateFlow<List<LocalAiModelState>>,
    private val localJobsRunningAndQueued: MutableStateFlow<Pair<Int, Int>>,
    private val syncActiveCount: MutableStateFlow<Int>
) {
    val onnxSessionLeaseManagerLazy = lazy { OnnxSessionLeaseManager() }
    val onnxSessionLeaseManager: OnnxSessionLeaseManager get() = onnxSessionLeaseManagerLazy.value
    val isOnnxSessionLeaseManagerInitialized: Boolean get() = onnxSessionLeaseManagerLazy.isInitialized()

    val onnxSessionPoolLazy = lazy { OnnxSessionPool(leaseManager = onnxSessionLeaseManager) }
    val onnxSessionPool: OnnxSessionPool get() = onnxSessionPoolLazy.value
    val isOnnxSessionPoolInitialized: Boolean get() = onnxSessionPoolLazy.isInitialized()

    val onnxModelDownloadManager: OnnxModelDownloadManager by lazy {
        OnnxModelDownloadManager(
            modelsRootDir = File(appContext.filesDir, "ai_models"),
            unifiedTransferRegistry = host.unifiedTransferRegistry
        )
    }

    val availableRamGate: AvailableRamGate by lazy {
        AvailableRamGate(snapshotProvider = AndroidMemorySnapshotProvider(appContext))
    }
    val multiLaneJobScheduler: MultiLaneJobScheduler by lazy {
        MultiLaneJobScheduler(transferPolicy = host.serviceTransferPolicy, availableRamGate = availableRamGate)
    }
    val customModelConverter: CustomModelConverter by lazy { CustomModelConverter(sessionPool = onnxSessionPool) }

    val localAiModelRepositoryLazy = lazy {
        LocalAiModelRepository(appContext, host.appSettingsPreferences, onnxSessionPool, customModelConverter).also { repo ->
            maintenanceScope.launch { repo.availableCapabilities.collect { passiveAiCapabilitiesFlow.value = it } }
            maintenanceScope.launch { repo.installedModels.collect { passiveInstalledAiModelsFlow.value = it } }
        }
    }
    val localAiModelRepository: LocalAiModelRepository get() = localAiModelRepositoryLazy.value
    val isLocalAiModelRepositoryInitialized: Boolean get() = localAiModelRepositoryLazy.isInitialized()

    val localAiImageEngine: LocalAiImageEngine by lazy {
        LocalAiImageEngine(
            context = appContext,
            modelRepository = localAiModelRepository,
            sessionPool = onnxSessionPool,
            mediaTagDao = host.appDatabase.mediaTagDao(),
            exportDestinationManager = host.exportDestinationManager,
            imageTranscoder = host.imageFormatTranscoder,
            mediaClipEmbeddingDao = host.appDatabase.mediaClipEmbeddingDao()
        )
    }
    val clipTextEncoderEngine: com.danielsapps.suite1337.core.ai.local.ClipTextEncoderEngine by lazy {
        com.danielsapps.suite1337.core.ai.local.ClipTextEncoderEngine(localAiModelRepository, onnxSessionPool)
    }
    val videoSpokenSearchIndexer: com.danielsapps.suite1337.core.ai.speech.VideoSpokenSearchIndexer by lazy {
        com.danielsapps.suite1337.core.ai.speech.VideoSpokenSearchIndexer(host.appDatabase.videoTranscriptIndexDao())
    }
    val voiceMemoEncoder: com.danielsapps.suite1337.core.studio.audio.VoiceMemoEncoder by lazy {
        com.danielsapps.suite1337.core.studio.audio.VoiceMemoEncoder(
            context = appContext,
            modelRepository = localAiModelRepository,
            sessionPool = onnxSessionPool,
            exportDestinationManager = host.exportDestinationManager,
            editConversionRegistry = host.unifiedEditConversionRegistry
        )
    }
    val offlineVoiceDictationEngine: com.danielsapps.suite1337.core.studio.audio.OfflineVoiceDictationEngine by lazy {
        com.danielsapps.suite1337.core.studio.audio.OfflineVoiceDictationEngine(
            modelRepository = localAiModelRepository,
            sessionPool = onnxSessionPool,
            onnxTranscriber = onnxSpeechTranscriber,
            openAiAdapter = openAiCompatibleAiAdapter,
            privacyGuard = cloudAiPrivacyGuard
        )
    }
    val aiImageEnhancerEngine: AiImageEnhancerEngine by lazy {
        AiImageEnhancerEngine(appContext, localAiModelRepository, onnxSessionPool, localAiImageEngine, host.exportDestinationManager, iopaintApiClient, host.appSettingsPreferences, availableRamGate)
    }

    val cloudAiPrivacyGuard: CloudAiPrivacyGuard by lazy {
        CloudAiPrivacyGuard(
            privacyLockManager = host.privacyLockManager,
            policyProvider = {
                val s = host.appSettingsPreferences.settingsState.value
                CloudByokPolicySnapshot(allowByokCloudAi = s.allowByokCloudAi, hardBlockCloudAi = s.hardBlockCloudAi)
            },
            isVaultAccessGrantedProvider = { host.privacyLockManager.isAccessGranted(host.appSettingsPreferences.settingsState.value) },
            context = appContext
        )
    }
    val remoteAiClient: RemoteAiClient by lazy {
        RemoteAiClient(host.serverConfigRepository, host.twoTierEndpointResolver, host.serviceTransferPolicy, host.serviceQuotaMonitor, cloudAiPrivacyGuard)
    }
    val iopaintApiClient: IOPaintApiClient by lazy { IOPaintApiClient(remoteAiClient, host.serviceQuotaMonitor) }
    val snapOtterApiClient: SnapOtterApiClient by lazy { SnapOtterApiClient(remoteAiClient, host.serviceQuotaMonitor) }
    val comfyUiApiClient: ComfyUiApiClient by lazy { ComfyUiApiClient(remoteAiClient, host.serviceQuotaMonitor) }
    val sdWebUiForgeApiClient: SdWebUiForgeApiClient by lazy { SdWebUiForgeApiClient(remoteAiClient, host.serviceQuotaMonitor) }
    val onnxSpeechTranscriber: OnnxSpeechTranscriber by lazy { OnnxSpeechTranscriber(localAiModelRepository, onnxSessionPool) }
    val openAiCompatibleAiAdapter: OpenAiCompatibleAiAdapter by lazy { OpenAiCompatibleAiAdapter(remoteAiClient, host.serverConfigRepository, cloudAiQuotaManager) }
    val speechSubtitleCoordinator: SpeechSubtitleCoordinator by lazy { SpeechSubtitleCoordinator(appContext, onnxSpeechTranscriber, openAiCompatibleAiAdapter, cloudAiPrivacyGuard) }
    val onnxAudioStemSeparator: OnnxAudioStemSeparator by lazy { OnnxAudioStemSeparator(localAiModelRepository, onnxSessionPool) }
    val stemSeparationCoordinator: StemSeparationCoordinator by lazy { StemSeparationCoordinator(appContext, onnxAudioStemSeparator, host.exportDestinationManager, remoteAiClient) }
    val onnxNeuralTtsEngine: com.danielsapps.suite1337.core.ai.local.tts.OnnxNeuralTtsEngine by lazy {
        com.danielsapps.suite1337.core.ai.local.tts.OnnxNeuralTtsEngine(localAiModelRepository, onnxSessionPool)
    }
    val liveReaderAloudControllerLazy = lazy {
        com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudController(
            context = appContext,
            ttsEngine = onnxNeuralTtsEngine,
            pauseOtherAudio = {
                if (host.isFolderAudioSessionControllerInitialized) {
                    host.folderAudioSessionController.pause()
                }
            }
        )
    }
    val liveReaderAloudController: com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudController get() = liveReaderAloudControllerLazy.value
    val isLiveReaderAloudInitialized: Boolean get() = liveReaderAloudControllerLazy.isInitialized()
    val ebookToM4bGenerator: com.danielsapps.suite1337.core.ai.local.tts.EbookToM4bGenerator by lazy {
        com.danielsapps.suite1337.core.ai.local.tts.EbookToM4bGenerator(
            context = appContext,
            ttsEngine = onnxNeuralTtsEngine,
            exportDestinationManager = host.exportDestinationManager,
            editConversionRegistry = host.unifiedEditConversionRegistry,
            notificationController = host.editConversionNotificationController,
            imageEngine = localAiImageEngine
        )
    }
    val cloudAiQuotaManager: CloudAiQuotaManager by lazy { CloudAiQuotaManager(host.appDatabase.serviceUsageDao(), host.serverConfigRepository) }
    val selfHostedVisionLlmAdapter: SelfHostedVisionLlmAdapter by lazy { SelfHostedVisionLlmAdapter(remoteAiClient, host.serverConfigRepository, cloudAiQuotaManager) }
    val geminiCloudByokAdapter: GeminiCloudByokAdapter by lazy { GeminiCloudByokAdapter(remoteAiClient, host.serverConfigRepository, cloudAiQuotaManager) }
    val openAiCompatibleByokAdapter: OpenAiCompatibleByokAdapter by lazy { OpenAiCompatibleByokAdapter(remoteAiClient, host.serverConfigRepository, cloudAiQuotaManager) }
    val aiVisionAndCloudCoordinator: AiVisionAndCloudCoordinator by lazy {
        AiVisionAndCloudCoordinator(
            localAiImageEngine, host.appSettingsPreferences, host.serverConfigRepository, host.twoTierEndpointResolver,
            cloudAiPrivacyGuard, cloudAiQuotaManager, selfHostedVisionLlmAdapter, geminiCloudByokAdapter,
            openAiCompatibleByokAdapter, host.appDatabase.mediaTagDao(), host.appDatabase.mediaMetadataCacheDao()
        )
    }
    val aiTextAssistantEngine: com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine by lazy {
        com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine(aiVisionAndCloudCoordinator)
    }

    val secretVault: SecretVault by lazy { AndroidKeystoreSecretVault(appContext) }

    val shizukuPrivilegeManagerLazy = lazy { ShizukuPrivilegeManager(appContext) }
    val shizukuPrivilegeManager: ShizukuPrivilegeManager get() = shizukuPrivilegeManagerLazy.value
    val isShizukuPrivilegeManagerInitialized: Boolean get() = shizukuPrivilegeManagerLazy.isInitialized()

    val rootPrivilegeManagerLazy = lazy { RootPrivilegeManager(context = appContext) }
    val rootPrivilegeManager: RootPrivilegeManager get() = rootPrivilegeManagerLazy.value
    val isRootPrivilegeManagerInitialized: Boolean get() = rootPrivilegeManagerLazy.isInitialized()

    val mountRegistry: MountRegistry by lazy {
        MountRegistry(
            context = appContext,
            settingsPreferences = host.appSettingsPreferences,
            shizukuManagerProvider = { shizukuPrivilegeManager },
            rootManagerProvider = { rootPrivilegeManager },
            remoteCoordinatorProvider = { host.remoteStorageCoordinator }
        )
    }
    val localFileServerController: LocalFileServerController by lazy {
        LocalFileServerController(appContext, host.appSettingsPreferences, secretVault, rootPrivilegeManager, host.foregroundServiceQuotaTracker)
    }
    val archiveManagerLazy = lazy { ArchiveManager(appContext, mountRegistry) }
    val archiveManager: ArchiveManager get() = archiveManagerLazy.value

    val formatConversionExecutor: FormatConversionExecutor by lazy {
        FormatConversionExecutor(
            appContext,
            mountRegistry,
            archiveManager,
            host.exportDestinationManager,
            host.imageFormatTranscoder,
            host.mediaJobRouter,
            host.editConversionNotificationController,
            ebookToM4bGeneratorProvider = { ebookToM4bGenerator },
            localAiImageEngineProvider = { localAiImageEngine },
            soundFontPathProvider = { host.appSettingsPreferences.settingsState.value.midiSoundFontPath }
        )
    }
    val cryptomatorVaultManagerLazy = lazy {
        CryptomatorVaultManager(
            settingsPreferences = host.appSettingsPreferences,
            mountRegistry = mountRegistry,
            syncProviderRegistry = host.syncStorageProviderRegistry,
            privacyLockManager = host.privacyLockManager,
            onSafRootsChanged = { SuiteDocumentsProvider.notifyRootsChanged(appContext) }
        ).also { mgr ->
            mgr.onVaultLocked = { mountId ->
                if (host.isRemoteStorageCoordinatorInitialized) {
                    host.remoteStorageCoordinator.mirroredThumbDbStore.hashListStore.clearCryptomatorHashes(mountId)
                }
            }
        }
    }
    val cryptomatorVaultManager: CryptomatorVaultManager get() = cryptomatorVaultManagerLazy.value
    val isCryptomatorVaultManagerInitialized: Boolean get() = cryptomatorVaultManagerLazy.isInitialized()

    val externalAutomationManager: ExternalAutomationManager by lazy { ExternalAutomationManager(secretVault = secretVault) }
    val suiteShortcutManager: SuiteShortcutManager by lazy { SuiteShortcutManager(appContext) }
    val apkMetadataAnalyzer: ApkMetadataAnalyzer by lazy { ApkMetadataAnalyzer(appContext, mountRegistry) }

    val apkArchiveIconFetcherLazy = lazy { com.danielsapps.suite1337.core.explorer.apk.ApkArchiveIconFetcher(appContext) }
    val apkArchiveIconFetcher: com.danielsapps.suite1337.core.explorer.apk.ApkArchiveIconFetcher get() = apkArchiveIconFetcherLazy.value
    val isApkArchiveIconFetcherInitialized: Boolean get() = apkArchiveIconFetcherLazy.isInitialized()

    val apkPackageInstallerCoordinatorLazy = lazy {
        com.danielsapps.suite1337.core.explorer.apk.ApkPackageInstallerCoordinator(
            context = appContext,
            mountRegistry = mountRegistry,
            unifiedTransferRegistryProvider = { if (host.isUnifiedTransferRegistryInitialized) host.unifiedTransferRegistry else null },
            notificationControllerProvider = { host.transferNotificationController },
            shizukuProvider = { if (isShizukuPrivilegeManagerInitialized) shizukuPrivilegeManager else null },
            isShizukuInitialized = { isShizukuPrivilegeManagerInitialized },
            rootProvider = { if (isRootPrivilegeManagerInitialized) rootPrivilegeManager else null },
            isRootInitialized = { isRootPrivilegeManagerInitialized }
        )
    }
    val apkPackageInstallerCoordinator: com.danielsapps.suite1337.core.explorer.apk.ApkPackageInstallerCoordinator
        get() = apkPackageInstallerCoordinatorLazy.value
    val isApkPackageInstallerCoordinatorInitialized: Boolean get() = apkPackageInstallerCoordinatorLazy.isInitialized()

    val explorerTransferQueueManager: ExplorerTransferQueueManager by lazy {
        ExplorerTransferQueueManager(
            mountRegistry = mountRegistry,
            context = appContext,
            onLocalPathsMutated = { paths ->
                if (paths.isNotEmpty()) {
                    runCatching { MediaScannerConnection.scanFile(appContext, paths.toTypedArray(), null, null) }
                    host.mediaStoreRepository.refresh()
                }
            },
            scheduler = multiLaneJobScheduler,
            notificationController = host.transferNotificationController,
            unifiedTransferRegistry = host.unifiedTransferRegistry,
            fileTransferManagerProvider = { host.fileTransferManager },
            remoteStorageCoordinatorProvider = { host.remoteStorageCoordinator }
        )
    }

    val blockedAppPrivatePaths: Set<String> by lazy {
        buildSet {
            add(appContext.filesDir.absolutePath)
            add(appContext.cacheDir.absolutePath)
            runCatching { appContext.noBackupFilesDir.absolutePath }.getOrNull()?.let(::add)
            runCatching { appContext.getDatabasePath("suite1337.db").parentFile?.absolutePath }.getOrNull()?.let(::add)
        }
    }

    val folderSyncEngineLazy = lazy {
        FolderSyncEngine(
            folderSyncDao = host.appDatabase.folderSyncDao(),
            providerRegistry = host.syncStorageProviderRegistry,
            localEndpointFactory = { profile ->
                val registeredMount = mountRegistry.getMount(profile.localMountId)
                val fs: ExplorerFileSystem = mountRegistry.getFileSystem(profile.localMountId)
                    ?: LocalDirectFileSystem(
                        mountId = profile.localMountId.ifBlank { "direct" },
                        displayName = File(profile.localPath).name.ifBlank { "Local Folder" },
                        rootDir = File(profile.localPath)
                    )
                val deleteHandler = LocalSyncDeleteHandler { targetFs: ExplorerFileSystem, node: ExplorerNode, useRecycleBin: Boolean ->
                    if (useRecycleBin) {
                        val retentionDays = host.appSettingsPreferences.settingsState.value.recycleBinRetentionDays
                        val trashResult = host.recycleBinManager.moveExplorerNodesToTrash(
                            nodes = listOf(node),
                            resolveFs = { targetFs },
                            retentionDays = retentionDays
                        )
                        LocalDeleteOutcome(
                            deleted = trashResult.trashedCount > 0 && trashResult.failures.isEmpty(),
                            movedToRecycleBin = trashResult.trashedCount > 0,
                            detail = trashResult.failures.firstOrNull()?.second
                        )
                    } else {
                        val ok = targetFs.delete(node.path, recursive = false)
                        LocalDeleteOutcome(ok, movedToRecycleBin = false, detail = if (ok) "Deleted locally" else "Delete failed")
                    }
                }
                ExplorerFileSystemLocalSyncEndpoint(
                    fileSystem = fs,
                    rootPath = profile.localPath,
                    isReadOnly = registeredMount?.isReadOnly == true,
                    deleteHandler = deleteHandler,
                    onLocalPathMutated = { mutatedPath ->
                        runCatching { MediaScannerConnection.scanFile(appContext, arrayOf(mutatedPath), null, null) }
                        host.mediaStoreRepository.refresh()
                    }
                )
            },
            endpointResolver = host.twoTierEndpointResolver,
            networkMonitor = host.networkChangeMonitor,
            transferPolicy = host.serviceTransferPolicy,
            quotaMonitor = host.serviceQuotaMonitor,
            privacyGuard = cloudAiPrivacyGuard,
            localSpaceProbe = host.localDiskSpaceProbe,
            activityHistoryRepository = host.activityHistoryRepository,
            tempScratchRoot = appContext.cacheDir,
            appPrivatePathsToBlock = blockedAppPrivatePaths,
            appContext = appContext,
            unifiedTransferRegistry = host.unifiedTransferRegistry,
            mirroredThumbDbStoreProvider = { host.remoteStorageCoordinator.mirroredThumbDbStore },
            configuredThumbnailsRootProvider = { host.appSettingsPreferences.settingsState.value.thumbnailsRootFolderPath },
            hashThresholdProvider = { host.appSettingsPreferences.settingsState.value.thumbHashFullReadThreshold },
        ).also { engine ->
            maintenanceScope.launch { engine.activeProgressFlow.collect { prog -> syncActiveCount.value = if (prog != null) 1 else 0 } }
            val observer = com.danielsapps.suite1337.core.remote.sync.LocalFolderObserver(
                scope = maintenanceScope,
                onProfileChanged = { profileId ->
                    maintenanceScope.launch {
                        val entity = host.appDatabase.folderSyncDao().getProfileById(profileId) ?: return@launch
                        val profile = entity.toDomain()
                        if (profile.isEnabled) {
                            com.danielsapps.suite1337.core.remote.sync.FolderSyncWorkScheduler.enqueueImmediateSync(
                                context = appContext,
                                profile = profile,
                                globalAllowMobileData = host.appSettingsPreferences.settingsState.value.allowMobileDataTransfers
                            )
                        }
                    }
                }
            )
            maintenanceScope.launch {
                host.appDatabase.folderSyncDao().observeProfiles().collect { entities ->
                    observer.updateWatchedProfiles(entities.map { it.toDomain() })
                }
            }
        }
    }
    val folderSyncEngine: FolderSyncEngine get() = folderSyncEngineLazy.value

    val jobQueueRepositoryLazy = lazy {
        JobQueueRepository(
            context = appContext,
            activityHistoryRepository = host.activityHistoryRepository,
            batchJobDaoProvider = { host.appDatabase.batchJobDao() }
        ).also { repo ->
            maintenanceScope.launch {
                repo.jobSummariesFlow.collect { jobs ->
                    val running = jobs.count { it.status == BatchJobStatus.RUNNING }
                    val queued = jobs.count { it.status == BatchJobStatus.QUEUED || it.status == BatchJobStatus.PAUSED }
                    localJobsRunningAndQueued.value = running to queued
                }
            }
        }
    }
    val jobQueueRepository: JobQueueRepository get() = jobQueueRepositoryLazy.value

    val libraryAutoTagCoordinator: LibraryAutoTagCoordinator by lazy {
        LibraryAutoTagCoordinator(appContext, host.mediaStoreRepository, host.appDatabase.mediaTagDao(), host.appSettingsPreferences, host.privacyLockManager, cloudAiPrivacyGuard, jobQueueRepository)
    }
    val workflowPresetRepository: WorkflowPresetRepository by lazy { WorkflowPresetRepository(appContext) }
    val workflowExecutionEngine: WorkflowExecutionEngine by lazy {
        WorkflowExecutionEngine(
            driver = AndroidWorkflowStepDriver(
                appContext, localAiImageEngine, iopaintApiClient, snapOtterApiClient, aiImageEnhancerEngine,
                host.exportDestinationManager, host.remoteTransferQueue, host.appDatabase.folderSyncDao(),
                host.appSettingsPreferences, remoteAiClient, comfyUiApiClient, sdWebUiForgeApiClient
            ),
            scheduler = multiLaneJobScheduler
        )
    }
    val photoLookRepository: com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRepository by lazy {
        com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRepository(
            storageFile = File(appContext.filesDir, "photo_looks_v1.json")
        )
    }
    val photoStackSidecarStore: com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackSidecarStore by lazy {
        com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackSidecarStore(appContext)
    }
    val photoStackExportManager: com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackExportManager by lazy {
        com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackExportManager(
            context = appContext,
            exportDestinationManager = host.exportDestinationManager,
            sidecarStore = photoStackSidecarStore,
            editConversionRegistry = host.unifiedEditConversionRegistry,
            transcoder = host.imageFormatTranscoder,
            mountRegistryProvider = { mountRegistry },
            remoteStorageCoordinatorProvider = { host.remoteStorageCoordinator },
            mirroredThumbDbStoreProvider = { host.remoteStorageCoordinator.mirroredThumbDbStore },
            localAiImageEngineProvider = { localAiImageEngine },
            localAiModelRepositoryProvider = { localAiModelRepository },
            onMediaSaved = { host.mediaStoreRepository.refresh() }
        )
    }
    val photoStackBatchApplier: com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackBatchApplier by lazy {
        com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackBatchApplier(
            exportManager = photoStackExportManager,
            editConversionRegistry = host.unifiedEditConversionRegistry
        )
    }
    val suiteBackupManager: SuiteBackupManager by lazy {
        SuiteBackupManager(
            AndroidSuiteBackupDataSource(
                host.appSettingsPreferences, host.appDatabase.folderSyncDao(), host.presetRepository,
                localAiModelRepository, workflowPresetRepository, host.serverConfigRepository,
                host.appDatabase.podcastDao(), host.lutRepository, externalAutomationManager, host.appDatabase.folderRulesDao(),
                host.appDatabase.internetRadioDao(),
                onRadioRestoredCallback = {
                    runCatching { host.radioAlarmCoordinator.rescheduleAllEnabled() }
                    runCatching { host.radioScheduleCoordinator.rescheduleAllEnabled() }
                },
                audiobookDao = host.appDatabase.audiobookDao(),
                includedNetworkGalleryFolderDao = host.appDatabase.includedNetworkGalleryFolderDao(),
                readAlongDao = host.appDatabase.readAlongDao(),
                pdfSignatureStampVault = com.danielsapps.suite1337.core.pdf.security.PdfSignatureStampVault(secretVault),
                photoLookRepository = photoLookRepository
            )
        )
    }

    val readAlongPersistenceStore: com.danielsapps.suite1337.data.local.ReadAlongPersistenceStore by lazy {
        com.danielsapps.suite1337.data.local.RoomReadAlongPersistenceStore(host.appDatabase.readAlongDao())
    }

    val pdfOcrPageCacheStore: com.danielsapps.suite1337.data.local.PdfOcrPageCacheStore by lazy {
        com.danielsapps.suite1337.data.local.RoomPdfOcrPageCacheStore(host.appDatabase.pdfOcrPageCacheDao())
    }

    val scannedPdfPreOcrAndSyncManager: com.danielsapps.suite1337.core.audiobook.readalong.pdf.ScannedPdfPreOcrAndSyncManager by lazy {
        com.danielsapps.suite1337.core.audiobook.readalong.pdf.ScannedPdfPreOcrAndSyncManager(
            editConversionRegistry = host.unifiedEditConversionRegistry,
            cacheStore = pdfOcrPageCacheStore
        )
    }

    val documentTranslationCoordinator: com.danielsapps.suite1337.core.pdf.toolkit.DocumentTranslationCoordinator by lazy {
        com.danielsapps.suite1337.core.pdf.toolkit.DocumentTranslationCoordinator(
            aiCoordinator = aiVisionAndCloudCoordinator,
            remoteAiClient = remoteAiClient,
            serverConfigRepository = host.serverConfigRepository,
            privacyGuard = cloudAiPrivacyGuard,
            quotaManager = cloudAiQuotaManager
        )
    }

    val readAlongCompanionScanner: com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongCompanionScanner by lazy {
        com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongCompanionScanner(
            mountRegistry = mountRegistry,
            persistenceStore = readAlongPersistenceStore,
            folderVisibilityRepository = host.folderVisibilityRepository,
            isHiddenAccessAllowed = {
                val s = host.appSettingsPreferences.settingsState.value
                s.showHiddenFolders || host.privacyLockManager.isAccessGranted(s)
            },
            isEligibleOnlyBooksDocs = { false },
            additionalPinnedFoldersProvider = {
                buildList {
                    val absDir = File(appContext.filesDir, "audiobookshelf_cache")
                    if (absDir.isDirectory) add(MountRegistry.PRIMARY_LOCAL_MOUNT_ID to absDir.absolutePath)
                    val opdsDir = File(appContext.filesDir, "opds_books")
                    if (opdsDir.isDirectory) add(MountRegistry.PRIMARY_LOCAL_MOUNT_ID to opdsDir.absolutePath)
                }
            },
            savedTimelinesProvider = {
                runCatching { host.appDatabase.audiobookDao().getAllTimelines() }.getOrDefault(emptyList())
            }
        )
    }

    val readAlongRangePcmExtractor: com.danielsapps.suite1337.core.audiobook.readalong.align.RangeAudioPcmExtractor by lazy {
        com.danielsapps.suite1337.core.audiobook.readalong.align.FfmpegRangeAudioPcmExtractor(appContext, mountRegistry)
    }

    val readAlongSileroVadGater: com.danielsapps.suite1337.core.audiobook.readalong.align.SileroVadSpeechGater by lazy {
        com.danielsapps.suite1337.core.audiobook.readalong.align.SileroVadSpeechGater(
            modelRepository = localAiModelRepository,
            sessionPool = onnxSessionPool
        )
    }

    val readAlongChapterAligner: com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongChapterAligner by lazy {
        com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongChapterAligner(
            cacheDir = appContext.cacheDir,
            pcmExtractor = readAlongRangePcmExtractor,
            vadGater = readAlongSileroVadGater,
            onnxTranscriber = onnxSpeechTranscriber,
            openAiAdapter = openAiCompatibleAiAdapter,
            modelRepository = localAiModelRepository,
            serverConfigRepository = host.serverConfigRepository,
            settingsPreferences = host.appSettingsPreferences,
            privacyGuard = cloudAiPrivacyGuard,
            persistenceStore = readAlongPersistenceStore
        )
    }

    val readAlongSyncControllerLazy = lazy {
        com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSyncController(
            audioSessionControllerProvider = {
                if (host.isFolderAudioSessionControllerInitialized) host.folderAudioSessionController else null
            },
            companionScanner = readAlongCompanionScanner,
            persistenceStore = readAlongPersistenceStore,
            chapterAligner = readAlongChapterAligner,
            onnxSessionPool = onnxSessionPool,
            documentLoader = { companion -> loadReadAlongDocumentAdapter(companion) }
        )
    }
    val readAlongSyncController: com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSyncController
        get() = readAlongSyncControllerLazy.value
    val isReadAlongSyncControllerInitialized: Boolean get() = readAlongSyncControllerLazy.isInitialized()

    val readAlongBookSyncManager: com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongBookSyncManager by lazy {
        com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongBookSyncManager(
            context = appContext,
            editConversionRegistry = host.unifiedEditConversionRegistry
        )
    }

    suspend fun loadReadAlongDocumentAdapter(
        companion: com.danielsapps.suite1337.core.audiobook.readalong.CompanionDescriptor
    ): com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongDocumentAdapter? {
        val ext = companion.formatExtension.lowercase().trimStart('.')
        val uriObj = runCatching {
            if (companion.uriOrPath.contains("://")) android.net.Uri.parse(companion.uriOrPath) else null
        }.getOrNull()
        val mountId = companion.mountId.takeIf { it.isNotBlank() }
        val path = companion.path.takeIf { it.isNotBlank() }
            ?: companion.uriOrPath.takeIf { it.startsWith("/") }

        suspend fun readUtf8(): String? {
            if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
                val fs = mountRegistry.getFileSystem(mountId) ?: return null
                return fs.openInputStream(path).use { it.bufferedReader(Charsets.UTF_8).readText() }
            }
            if (uriObj != null) {
                return appContext.contentResolver.openInputStream(uriObj)?.use {
                    it.bufferedReader(Charsets.UTF_8).readText()
                }
            }
            val file = File(companion.uriOrPath)
            return if (file.isFile) file.readText(Charsets.UTF_8) else null
        }

        if (ext == "smil") {
            val xml = readUtf8() ?: return null
            val entries = com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayParser.parse(xml)
            return com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayReadAlongAdapter(
                companionId = companion.companionId,
                displayTitle = companion.displayName.substringBeforeLast('.'),
                entries = entries
            )
        }
        if (com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongFormats.isTranscriptExtension(ext)) {
            val raw = readUtf8() ?: return null
            return com.danielsapps.suite1337.core.audiobook.readalong.PreTimedTranscriptReadAlongAdapter.fromRawText(
                companionId = companion.companionId,
                displayTitle = companion.displayName.substringBeforeLast('.'),
                formatExtension = ext,
                rawText = raw
            )
        }
        if (ext == "pdf") {
            val pdfBytes = when {
                !mountId.isNullOrBlank() && !path.isNullOrBlank() ->
                    mountRegistry.getFileSystem(mountId)?.openInputStream(path)?.use { it.readBytes() }
                uriObj != null -> appContext.contentResolver.openInputStream(uriObj)?.use { it.readBytes() }
                else -> File(companion.uriOrPath).takeIf { it.isFile }?.readBytes()
            } ?: return null
            val docHash = com.danielsapps.suite1337.data.local.PdfContentHasher.hashBytesFast(pdfBytes)
            val pageCount = runCatching {
                com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine.withLoadedDocument(appContext, pdfBytes) { it.numberOfPages }
            }.getOrDefault(0)
            if (pageCount <= 0) return null
            val adapter = com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfReadAlongDocumentAdapter(
                companionId = companion.companionId,
                displayTitle = companion.displayName.substringBeforeLast('.').ifBlank { companion.displayName },
                docContentHash = docHash,
                pageCount = pageCount
            )
            for (pageIdx in 0 until pageCount) {
                val digital = runCatching {
                    com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine.extractPageTextAndBoxes(appContext, pdfBytes, pageIdx)
                }.getOrDefault(emptyList())
                if (digital.isNotEmpty()) {
                    val lines = digital.mapNotNull { span ->
                        val r = span.boundsNorm.firstOrNull() ?: return@mapNotNull null
                        com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRawTextLine(
                            span.text,
                            com.danielsapps.suite1337.core.audiobook.readalong.normRectF(r.left, r.top, r.right, r.bottom)
                        )
                    }
                    adapter.setPageLines(pageIdx, lines, isScannedOcr = false)
                } else {
                    val cached = pdfOcrPageCacheStore.getLinesForPage(docHash, pageIdx)
                    if (cached.isNotEmpty()) adapter.setPageLinesFromCache(pageIdx, cached)
                }
            }
            return adapter
        }
        if (ext in com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongFormats.COMIC_EXTENSIONS) {
            return null
        }

        val lowerName = companion.displayName.lowercase().ifBlank { "book.$ext" }
        if (com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderBookLoader.isDirectRichFormat(lowerName)) {
            val book = com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderBookLoader.openDirectRichBook(
                appContext = appContext,
                mountRegistry = mountRegistry,
                mountId = mountId,
                path = path,
                uri = uriObj,
                resolvedName = companion.displayName.ifBlank { lowerName },
                lowerName = lowerName
            )
            return com.danielsapps.suite1337.core.audiobook.readalong.ReflowableBookReadAlongAdapter(
                companionId = companion.companionId,
                book = book,
                formatExtension = ext
            )
        }
        // EPUB archive
        var stagedDir: File? = null
        val (resolvedMount, resolvedPath, dir) =
            com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderBookLoader.resolveEpubArchiveTarget(
                appContext = appContext,
                mountRegistry = mountRegistry,
                mountId = mountId,
                path = path,
                uri = uriObj,
                onStagedDirCreated = { stagedDir = it }
            )
        val source = com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubReaderBookLoader.ArchiveBackedEpubSource(
            archiveManager = archiveManager,
            mountId = resolvedMount,
            archivePath = resolvedPath,
            archiveAliasName = companion.displayName.ifBlank { "book.epub" },
            stagedDir = dir ?: stagedDir
        )
        return source.use { src ->
            val pkg = com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubParserEngine.parsePackage(src)
            val smilItems = pkg.manifestById.values.filter {
                it.mediaType.equals("application/smil+xml", ignoreCase = true) ||
                    it.resolvedPath.endsWith(".smil", ignoreCase = true)
            }
            if (smilItems.isNotEmpty()) {
                val combined = smilItems.flatMap { item ->
                    val xml = src.readBytes(item.resolvedPath)?.toString(Charsets.UTF_8).orEmpty()
                    com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayParser.parse(xml)
                }
                if (combined.isNotEmpty()) {
                    return@use com.danielsapps.suite1337.core.audiobook.readalong.SmilMediaOverlayReadAlongAdapter(
                        companionId = companion.companionId,
                        displayTitle = pkg.metadata.title.ifBlank { companion.displayName },
                        entries = combined
                    )
                }
            }
            val chapters = pkg.spine.mapIndexedNotNull { idx, sp ->
                val raw = src.readBytes(sp.resolvedPath)?.toString(Charsets.UTF_8) ?: return@mapIndexedNotNull null
                val tocTitle = pkg.toc.firstOrNull { it.spineIndex == idx }?.title.orEmpty()
                com.danielsapps.suite1337.core.documents.rich.RichHtmlAstParser.parseHtmlToChapter(
                    html = raw,
                    chapterId = sp.resolvedPath,
                    defaultTitle = tocTitle.ifBlank { "Chapter ${idx + 1}" }
                )
            }
            val book = com.danielsapps.suite1337.core.documents.rich.RichDocumentBook(
                title = pkg.metadata.title.ifBlank { companion.displayName.substringBeforeLast('.') },
                author = pkg.metadata.author,
                chapters = chapters,
                formatLabel = "EPUB"
            )
            com.danielsapps.suite1337.core.audiobook.readalong.ReflowableBookReadAlongAdapter(
                companionId = companion.companionId,
                book = book,
                formatExtension = "epub"
            )
        }
    }
}
