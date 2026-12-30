package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagLiveProgress
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy
import com.danielsapps.suite1337.core.explorer.archive.ArchiveFormatDetector
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichCoilCacheHygiene
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.activity.ActivityHubViewModel
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.ai.tagging.AutoTagSheetRequest
import com.danielsapps.suite1337.ui.gallery.FolderDetailScreen
import com.danielsapps.suite1337.ui.gallery.FolderDetailViewModel
import com.danielsapps.suite1337.ui.gallery.GalleryScreen
import com.danielsapps.suite1337.ui.gallery.GalleryViewModel
import com.danielsapps.suite1337.ui.gallery.PlacesScreen
import com.danielsapps.suite1337.ui.gallery.PlacesViewModel
import com.danielsapps.suite1337.ui.gallery.QuickCompareScreen
import com.danielsapps.suite1337.ui.gallery.SearchScreen
import com.danielsapps.suite1337.ui.gallery.SearchViewModel
import com.danielsapps.suite1337.ui.image.BatchImageTab
import com.danielsapps.suite1337.ui.licenses.OpenSourceLicensesScreen
import com.danielsapps.suite1337.ui.queue.JobQueueScreen
import com.danielsapps.suite1337.ui.settings.SettingsScreen
import com.danielsapps.suite1337.ui.settings.SettingsViewModel
import com.danielsapps.suite1337.ui.setup.SetupWizardScreen
import com.danielsapps.suite1337.ui.studio.StudioPanel
import com.danielsapps.suite1337.ui.viewer.MediaViewerScreen
import com.danielsapps.suite1337.ui.viewer.MediaViewerViewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.danielsapps.suite1337.ui.navigation.*

/**
 * Full-screen media viewer, activity hub, settings, and open-source licenses destinations.
 * Split out of [galleryAndHomeRoutes]; route patterns, arguments and deep links are unchanged.
 */
internal fun NavGraphBuilder.viewerAndSettingsRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    resources: Resources,
    navScope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    privacyUnlocked: Boolean,
    activeConfiguredRemoteServices: Set<RemoteServiceId>,
    requestPrivacyUnlock: (String, () -> Unit) -> Unit,
    launchWithSelection: (List<Uri>, String) -> Unit,
    openRepair: (Uri?) -> Unit,
    openSmartShare: (List<Uri>) -> Unit,
    openLocalSend: (List<Uri>) -> Unit,
    archiveItemsToPaperless: (List<GalleryMediaItem>) -> Unit,
    openDocumentScannerWith: (List<Uri>) -> Unit,
    revealMediaItemInExplorer: (GalleryMediaItem) -> Unit,
    openClassifiedUri: (Uri, String?) -> Unit,
    activeAutoTagSheetRequestState: MutableState<AutoTagSheetRequest?>
) {
    val configuredRemoteServices = activeConfiguredRemoteServices
    var activeAutoTagSheetRequest by activeAutoTagSheetRequestState

    // Folder-Isolated Full-Screen Media Viewer (Photo Zoom + Multi-Page TIFF + Motion Photos + Hybrid Video)
    composable(
        route = AppRoutes.MEDIA_VIEWER,
        arguments = listOf(
            navArgument("bucketId") { type = NavType.StringType },
            navArgument("itemId") { type = NavType.StringType }
        )
    ) { entry ->
        val bucketId = NavArgCodec.decode(entry.arguments?.getString("bucketId").orEmpty())
        val initialItemId = NavArgCodec.decode(entry.arguments?.getString("itemId").orEmpty())
        val context = LocalContext.current
        val vm: MediaViewerViewModel = viewModel(
            factory = MediaViewerViewModel.factory(
                context = context,
                bucketId = bucketId,
                repository = container.mediaStoreRepository,
                fileOperations = container.galleryFileOperations,
                inspector = container.mediaInspector,
                recycleBinManager = container.recycleBinManager,
                settingsPreferences = container.appSettingsPreferences,
                motionPhotoExtractor = container.motionPhotoExtractor,
                fileTransferManager = container.fileTransferManager,
                mediaTagDao = container.appDatabase.mediaTagDao(),
                metadataCacheDao = container.appDatabase.mediaMetadataCacheDao(),
                batchRenameDateFixer = container.batchRenameDateFixer,
                scopedStorage = container.scopedMediaStorage,
                imageFormatTranscoder = container.imageFormatTranscoder,
                localAiImageEngine = container.localAiImageEngine,
                localAiModelRepository = container.localAiModelRepository,
                jellyfinStreamFactoryProvider = { container.jellyfinMedia3StreamFactory },
                mountRegistryProvider = { container.mountRegistry },
                playbackProgressStore = container.playbackProgressStore,
                folderAudioSessionController = container.folderAudioSessionController,
                exportDestinationManager = container.exportDestinationManager,
                remoteStorageCoordinatorProvider = { container.remoteStorageCoordinator },
                memoryCacheEvictor = { key ->
                    runCatching { container.wideFormatImageLoader.memoryCache?.remove(key) }
                    runCatching { container.remoteImageLoader.memoryCache?.remove(key) }
                }
            )
        )
        MediaViewerScreen(
            viewModel = vm,
            initialItemId = initialItemId,
            settings = settings,
            onEditPhotoConvert = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.PHOTO
                    )
                )
            },
            onEditPhotoFrame = { uri ->
                launchWithSelection(
                    listOf(uri),
                    AppRoutes.batchImageRoute(BatchImageTab.FRAME_ASPECT)
                )
            },
            onEditPhotoStripExif = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.PHOTO
                    )
                )
            },
            onOpenLayerStudio = { uri ->
                launchWithSelection(listOf(uri), AppRoutes.LAYER_PHOTO_STUDIO)
            },
            onOpenRawLutStudio = { uri ->
                navController.navigate(AppRoutes.rawLutStudioRoute(uri))
            },
            onOpenColorPicker = { uri ->
                launchWithSelection(listOf(uri), AppRoutes.COLOR_QR_TOOLS)
            },
            onArchiveToPaperless = if (DocumentHandoffPolicy.isPaperlessAvailable(activeConfiguredRemoteServices)) {
                { item -> archiveItemsToPaperless(listOf(item)) }
            } else null,
            onScanAsDocument = if (settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                { uri -> openDocumentScannerWith(listOf(uri)) }
            } else null,
            onOpenLocalAiStudio = { uri ->
                val firstVisibleTool = listOf(
                    AppFeature.LOCAL_AI_BG_REMOVER to LocalAiStudioTool.BACKGROUND_REMOVER,
                    AppFeature.LOCAL_AI_MAGIC_ERASER to LocalAiStudioTool.MAGIC_ERASER,
                    AppFeature.LOCAL_AI_UPSCALER_FACE to LocalAiStudioTool.UPSCALER_AND_FACE,
                    AppFeature.LOCAL_AI_OCR to LocalAiStudioTool.OFFLINE_OCR,
                    AppFeature.LOCAL_AI_AUTO_TAGGING to LocalAiStudioTool.AUTO_TAGGER
                ).firstOrNull { (feature, _) -> settings.isFeatureVisible(feature) }?.second
                    ?: LocalAiStudioTool.BACKGROUND_REMOVER
                navController.navigate(
                    AppRoutes.localAiStudioRoute(
                        firstVisibleTool,
                        uri
                    )
                )
            },
            onOpenInAiEnhancer = { uri ->
                launchWithSelection(listOf(uri), AppRoutes.aiEnhancerStudioRoute())
            },
            onOpenAutoTaggerModels = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) &&
                settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
            ) {
                {
                    navController.navigate(
                        AppRoutes.onnxModelManagerRoute(LocalAiCapability.AUTO_IMAGE_TAGGER)
                    )
                }
            } else null,
            onEditVideoTrim = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.TIMELINE
                    )
                )
            },
            onEditVideoConvert = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.VIDEO
                    )
                )
            },
            onEditVideoTransform = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.CROP_BLUR
                    )
                )
            },
            onEditVideoPower = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.VIDEO
                    )
                )
            },
            onEditVideoFrameGrab = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.GIF_FRAME
                    )
                )
            },
            onOpenFullInspector = { uri ->
                navController.navigate(AppRoutes.inspectorRoute(uri))
            },
            onOpenVisionAiStudio = if (settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO) &&
                listOf(
                    RemoteServiceId.SELF_HOSTED_LLM,
                    RemoteServiceId.OPENAI_COMPATIBLE,
                    RemoteServiceId.GEMINI_CLOUD,
                    RemoteServiceId.COMFYUI,
                    RemoteServiceId.SD_WEBUI_FORGE
                ).any { it in configuredRemoteServices }
            ) {
                { uri, bucket ->
                    navController.navigate(AppRoutes.visionAiStudioRoute(uri = uri, bucketId = bucket))
                }
            } else null,
            onSmartShare = openSmartShare,
            onLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null,
            onRevealInExplorer = revealMediaItemInExplorer,
            onTryRepairUri = openRepair,
            onPlayAsBackgroundAudio = { item, posMs, speed ->
                container.folderAudioSessionController.handoffVideoAsBackgroundAudio(
                    item = item,
                    resumePositionMs = posMs,
                    playbackSpeed = speed
                )
                navController.popBackStack()
            },
            dlnaCastController = container.dlnaCastSessionController,
            mountRegistry = container.mountRegistry,
            onBuildDlnaCastSpec = { item, posMs ->
                com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec(
                    title = item.displayName,
                    mimeType = item.mimeType.ifBlank { if (item.isVideo) "video/mp4" else "audio/mpeg" },
                    isVideo = item.isVideo,
                    sourceUri = item.uri.toString(),
                    displayFileName = item.displayName,
                    artistOrSubtitle = item.bucketName,
                    durationMs = item.durationMs,
                    startPositionMs = posMs,
                    sizeBytes = item.sizeBytes
                )
            },
            onBack = { navController.popBackStack() }
        )
    }

    // Standalone URI Full-Screen Media Viewer (opened via Share Sheet, Activity Hub, or Power Viewers)
    composable(
        route = AppRoutes.MEDIA_VIEWER_STANDALONE,
        arguments = listOf(
            navArgument("uri") { type = NavType.StringType; nullable = true; defaultValue = null },
            navArgument("mime") { type = NavType.StringType; nullable = true; defaultValue = null }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val targetUri = rawUri?.let(Uri::parse)
        val mimeArg = entry.arguments?.getString("mime")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val vm: MediaViewerViewModel = viewModel(
            factory = MediaViewerViewModel.factory(
                context = context,
                bucketId = MediaViewerViewModel.STANDALONE_URI_SCOPE,
                repository = container.mediaStoreRepository,
                fileOperations = container.galleryFileOperations,
                inspector = container.mediaInspector,
                recycleBinManager = container.recycleBinManager,
                settingsPreferences = container.appSettingsPreferences,
                motionPhotoExtractor = container.motionPhotoExtractor,
                fileTransferManager = container.fileTransferManager,
                mediaTagDao = container.appDatabase.mediaTagDao(),
                metadataCacheDao = container.appDatabase.mediaMetadataCacheDao(),
                batchRenameDateFixer = container.batchRenameDateFixer,
                scopedStorage = container.scopedMediaStorage,
                imageFormatTranscoder = container.imageFormatTranscoder,
                localAiImageEngine = container.localAiImageEngine,
                localAiModelRepository = container.localAiModelRepository,
                standaloneUri = targetUri,
                standaloneMimeType = mimeArg,
                jellyfinStreamFactoryProvider = { container.jellyfinMedia3StreamFactory },
                mountRegistryProvider = { container.mountRegistry },
                playbackProgressStore = container.playbackProgressStore,
                folderAudioSessionController = container.folderAudioSessionController,
                exportDestinationManager = container.exportDestinationManager,
                remoteStorageCoordinatorProvider = { container.remoteStorageCoordinator }
            )
        )
        MediaViewerScreen(
            viewModel = vm,
            initialItemId = MediaViewerViewModel.STANDALONE_URI_SCOPE,
            settings = settings,
            onEditPhotoConvert = { uri ->
                navController.navigate(AppRoutes.mediaStudioRoute(uri = uri, panel = StudioPanel.PHOTO))
            },
            onEditPhotoFrame = { uri ->
                launchWithSelection(listOf(uri), AppRoutes.batchImageRoute(BatchImageTab.FRAME_ASPECT))
            },
            onEditPhotoStripExif = { uri ->
                navController.navigate(AppRoutes.mediaStudioRoute(uri = uri, panel = StudioPanel.PHOTO))
            },
            onOpenLayerStudio = { uri -> launchWithSelection(listOf(uri), AppRoutes.LAYER_PHOTO_STUDIO) },
            onOpenRawLutStudio = { uri -> navController.navigate(AppRoutes.rawLutStudioRoute(uri)) },
            onOpenColorPicker = { uri -> launchWithSelection(listOf(uri), AppRoutes.COLOR_QR_TOOLS) },
            onArchiveToPaperless = if (DocumentHandoffPolicy.isPaperlessAvailable(activeConfiguredRemoteServices)) {
                { item -> archiveItemsToPaperless(listOf(item)) }
            } else null,
            onScanAsDocument = if (settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                { uri -> openDocumentScannerWith(listOf(uri)) }
            } else null,
            onOpenLocalAiStudio = { uri ->
                val firstVisibleTool = listOf(
                    AppFeature.LOCAL_AI_BG_REMOVER to LocalAiStudioTool.BACKGROUND_REMOVER,
                    AppFeature.LOCAL_AI_MAGIC_ERASER to LocalAiStudioTool.MAGIC_ERASER,
                    AppFeature.LOCAL_AI_UPSCALER_FACE to LocalAiStudioTool.UPSCALER_AND_FACE,
                    AppFeature.LOCAL_AI_OCR to LocalAiStudioTool.OFFLINE_OCR,
                    AppFeature.LOCAL_AI_AUTO_TAGGING to LocalAiStudioTool.AUTO_TAGGER
                ).firstOrNull { (feature, _) -> settings.isFeatureVisible(feature) }?.second
                    ?: LocalAiStudioTool.BACKGROUND_REMOVER
                navController.navigate(AppRoutes.localAiStudioRoute(firstVisibleTool, uri))
            },
            onOpenInAiEnhancer = { uri -> launchWithSelection(listOf(uri), AppRoutes.aiEnhancerStudioRoute()) },
            onOpenAutoTaggerModels = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) &&
                settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
            ) {
                { navController.navigate(AppRoutes.onnxModelManagerRoute(LocalAiCapability.AUTO_IMAGE_TAGGER)) }
            } else null,
            onEditVideoTrim = { uri -> navController.navigate(AppRoutes.mediaStudioRoute(uri = uri, panel = StudioPanel.TIMELINE)) },
            onEditVideoConvert = { uri -> navController.navigate(AppRoutes.mediaStudioRoute(uri = uri, panel = StudioPanel.VIDEO)) },
            onEditVideoTransform = { uri -> navController.navigate(AppRoutes.mediaStudioRoute(uri = uri, panel = StudioPanel.CROP_BLUR)) },
            onEditVideoPower = { uri -> navController.navigate(AppRoutes.mediaStudioRoute(uri = uri, panel = StudioPanel.VIDEO)) },
            onEditVideoFrameGrab = { uri -> navController.navigate(AppRoutes.mediaStudioRoute(uri = uri, panel = StudioPanel.GIF_FRAME)) },
            onOpenFullInspector = { uri -> navController.navigate(AppRoutes.inspectorRoute(uri)) },
            onOpenVisionAiStudio = if (settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO) &&
                listOf(
                    RemoteServiceId.SELF_HOSTED_LLM,
                    RemoteServiceId.OPENAI_COMPATIBLE,
                    RemoteServiceId.GEMINI_CLOUD,
                    RemoteServiceId.COMFYUI,
                    RemoteServiceId.SD_WEBUI_FORGE
                ).any { it in configuredRemoteServices }
            ) {
                { uri, bucket -> navController.navigate(AppRoutes.visionAiStudioRoute(uri = uri, bucketId = bucket)) }
            } else null,
            onSmartShare = openSmartShare,
            onLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null,
            onRevealInExplorer = revealMediaItemInExplorer,
            onTryRepairUri = openRepair,
            onPlayAsBackgroundAudio = { item, posMs, speed ->
                container.folderAudioSessionController.handoffVideoAsBackgroundAudio(
                    item = item,
                    resumePositionMs = posMs,
                    playbackSpeed = speed
                )
                navController.popBackStack()
            },
            dlnaCastController = container.dlnaCastSessionController,
            mountRegistry = container.mountRegistry,
            onBuildDlnaCastSpec = { item, posMs ->
                com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec(
                    title = item.displayName,
                    mimeType = item.mimeType.ifBlank { if (item.isVideo) "video/mp4" else "audio/mpeg" },
                    isVideo = item.isVideo,
                    sourceUri = item.uri.toString(),
                    displayFileName = item.displayName,
                    artistOrSubtitle = item.bucketName,
                    durationMs = item.durationMs,
                    startPositionMs = posMs,
                    sizeBytes = item.sizeBytes
                )
            },
            onBack = { navController.popBackStack() }
        )
    }

    // Activity & Quotas (3-Tab Hub: Active & Queued, History & Re-Run, Service Limits)
    composable(AppRoutes.BATCH_QUEUE) {
        val vm: ActivityHubViewModel = viewModel(
            factory = ActivityHubViewModel.factory(
                context = context,
                jobQueueRepository = container.jobQueueRepository,
                remoteTransferQueue = container.remoteTransferQueue,
                explorerTransferQueueManager = container.explorerTransferQueueManager,
                activityHistoryRepository = container.activityHistoryRepository,
                serviceQuotaMonitor = container.serviceQuotaMonitor,
                networkChangeMonitor = container.networkChangeMonitor,
                settingsPreferences = container.appSettingsPreferences,
                folderSyncDao = container.appDatabase.folderSyncDao(),
                serverConfigRepository = container.serverConfigRepository,
                multiLaneJobScheduler = container.multiLaneJobScheduler,
                transferNotificationController = container.transferNotificationController
            )
        )
        JobQueueScreen(
            viewModel = vm,
            onInspectOutput = { outUri ->
                val file = if (outUri.scheme == "file") outUri.path?.let(::File) else null
                when {
                    (file != null && file.isDirectory) ||
                        (file != null && ArchiveFormatDetector.isBrowsableArchiveName(file.name)) -> {
                        if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                            val path = if (file.isDirectory) file.absolutePath else (file.parentFile?.absolutePath ?: file.absolutePath)
                            navController.navigate(AppRoutes.explorerRoute(path = path))
                        } else {
                            navScope.launch {
                                snackbarHostState.showSnackbar(
                                    resources.getString(
                                        R.string.nav_snackbar_feature_disabled_named,
                                        resources.getString(R.string.home_tool_file_explorer_title)
                                    )
                                )
                            }
                        }
                    }
                    settings.isFeatureVisible(AppFeature.INSPECTOR) ->
                        navController.navigate(AppRoutes.inspectorRoute(outUri))
                    else ->
                        navScope.launch {
                            snackbarHostState.showSnackbar(
                                resources.getString(
                                    R.string.nav_snackbar_feature_disabled_named,
                                    resources.getString(R.string.drawer_item_inspector)
                                )
                            )
                        }
                }
            },
            onOpenExport = { outUri ->
                openClassifiedUri(outUri, null)
            },
            onLaunchLocalAi = { toolId, uri ->
                navController.navigate(
                    AppRoutes.localAiStudioRoute(
                        tool = LocalAiStudioTool.fromId(toolId),
                        uri = uri
                    )
                )
            },
            onLaunchIOPaintStudio = { uri ->
                navController.navigate(AppRoutes.iopaintStudioRoute(uri))
            },
            onLaunchAiEnhancerStudio = { uri ->
                navController.navigate(AppRoutes.aiEnhancerStudioRoute(uri))
            },
            onLaunchVisionAiStudio = { uri ->
                navController.navigate(AppRoutes.visionAiStudioRoute(uri = uri))
            },
            onLaunchSnapOtterStudio = { uri ->
                navController.navigate(AppRoutes.snapOtterStudioRoute(uri))
            },
            onLaunchWorkflowBuilder = { uri ->
                navController.navigate(AppRoutes.workflowBuilderRoute(uri))
            },
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onBack = { navController.popBackStack() }
        )
    }

    // Consolidated Settings Screen (Hub-and-Spoke with optional category deep-link)
    composable(
        route = AppRoutes.SETTINGS_PATTERN,
        arguments = listOf(
            navArgument("category") {
                type = NavType.StringType
                defaultValue = ""
            }
        )
    ) { entry ->
        val initialCategory = com.danielsapps.suite1337.ui.settings.SettingsCategory.fromStored(
            entry.arguments?.getString("category")
        )
        val vm: SettingsViewModel = viewModel(
            factory = SettingsViewModel.factory(
                settingsPrefs = container.appSettingsPreferences,
                mediaStoreRepository = container.mediaStoreRepository,
                exportDestinationManager = container.exportDestinationManager,
                storageCacheAnalyzer = container.storageCacheAnalyzer,
                localAiModelRepository = container.localAiModelRepository,
                appContext = context,
                shizukuPrivilegeManager = container.shizukuPrivilegeManager,
                rootPrivilegeManager = container.rootPrivilegeManager,
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                networkChangeMonitor = container.networkChangeMonitor,
                serviceQuotaMonitor = container.serviceQuotaMonitor,
                remoteTransferQueue = container.remoteTransferQueue,
                onClearImmichCaches = {
                    ImmichCoilCacheHygiene.evictAllImmichEntries(container.remoteImageLoader)
                    ImmichMedia3StreamFactory.clearRegisteredStreams()
                    container.immichWorkingCacheManager.clearAll()
                },
                onRefreshImmichQuota = {
                    container.immichApiClient.fetchAndPublishQuota()
                },
                onClearRemoteServiceCaches = { serviceId ->
                    container.remoteStorageCoordinator.evictCachesForService(serviceId)
                },
                onRefreshRemoteServiceQuota = { serviceId ->
                    when (serviceId) {
                        RemoteServiceId.IOPAINT -> container.iopaintApiClient.fetchServerCapabilities()
                        RemoteServiceId.SNAPOTTER -> container.snapOtterApiClient.fetchCapabilities(forceRefresh = true)
                        RemoteServiceId.PAPERLESS_NGX -> container.paperlessNgxApiClient.refreshQuota()
                        else -> container.remoteStorageCoordinator.refreshQuotaForService(serviceId)
                    }
                },
                oauth2PkceCoordinator = container.oauth2PkceCoordinator,
                cloudAiPrivacyGuard = container.cloudAiPrivacyGuard,
                suiteBackupManager = container.suiteBackupManager,
                navidromeApiClient = container.navidromeApiClient,
                navidromeSyncEngine = container.navidromeSyncEngine,
                navidromeOfflineCacheManager = container.navidromeOfflineCacheManager,
                onClearNavidromeCaches = container::clearNavidromeCaches,
                nextcloudOcsClient = container.remoteStorageCoordinator.nextcloudOcsClient,
                onClearNextcloudCaches = container::clearNextcloudCaches,
                jellyfinApiClient = container.jellyfinApiClient,
                jellyfinOfflineDownloadManager = container.jellyfinOfflineDownloadManager,
                onClearJellyfinCaches = container::clearJellyfinCaches,
                audiobookshelfApiClient = container.audiobookshelfApiClient,
                audiobookshelfOfflineCacheManager = container.audiobookshelfOfflineCacheManager,
                onClearAudiobookshelfCaches = container::clearAudiobookshelfCaches,
                listenBrainzScrobbleManager = container.listenBrainzScrobbleManager,
                externalAutomationManager = container.externalAutomationManager
            )
        )
        val autoTagLiveProgress by container.libraryAutoTagCoordinator.liveProgressFlow
            .collectAsStateWithLifecycle(initialValue = LibraryAutoTagLiveProgress())
        var showSettingsAddServer by remember { mutableStateOf(false) }
        var showSettingsThumbsDbManager by remember { mutableStateOf(false) }
        if (showSettingsThumbsDbManager) {
            com.danielsapps.suite1337.ui.explorer.ThumbnailDatabasesOverviewSheet(
                mirroredThumbDbStore = container.mirroredThumbDbStore,
                thumbnailsRootPath = settings.thumbnailsRootFolderPath,
                showThumbnails = settings.explorerShowThumbnails,
                onSetShowThumbnails = { enabled ->
                    navScope.launch { container.appSettingsPreferences.setExplorerShowThumbnails(enabled) }
                },
                onBrowseRootInExplorer = { rootPath ->
                    showSettingsThumbsDbManager = false
                    navController.navigate(
                        AppRoutes.explorerRoute(
                            mountId = com.danielsapps.suite1337.core.explorer.fs.MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                            path = rootPath
                        )
                    )
                },
                onRootMigrated = { newPath ->
                    navScope.launch { container.appSettingsPreferences.setThumbnailsRootFolderPath(newPath) }
                },
                onDismiss = { showSettingsThumbsDbManager = false },
                generateHashesWithThumbnails = settings.generateHashesWithThumbnails,
                thumbHashScopeMode = settings.thumbHashScopeMode,
                thumbHashFullReadThreshold = settings.thumbHashFullReadThreshold,
                onSetGenerateHashesWithThumbnails = { enabled ->
                    navScope.launch { container.appSettingsPreferences.setGenerateHashesWithThumbnails(enabled) }
                },
                onSetThumbHashScopeMode = { mode ->
                    navScope.launch { container.appSettingsPreferences.setThumbHashScopeMode(mode) }
                },
                onSetThumbHashFullReadThreshold = { threshold ->
                    navScope.launch { container.appSettingsPreferences.setThumbHashFullReadThreshold(threshold) }
                },
            )
        }
        val settingsGuidedController = remember {
            com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerController(
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                jellyfinApiClient = container.jellyfinApiClient,
                audiobookshelfApiClient = container.audiobookshelfApiClient
            )
        }
        if (showSettingsAddServer) {
            com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerDialog(
                controller = settingsGuidedController,
                settings = settings,
                onDismiss = { showSettingsAddServer = false },
                onSaved = { showSettingsAddServer = false },
                onOpenOAuthCloudSettings = { navController.navigate(AppRoutes.CLOUD_ACCOUNTS) }
            )
        }
        SettingsScreen(
            viewModel = vm,
            initialCategory = initialCategory,
            onOpenLicenses = { navController.navigate(AppRoutes.OPEN_SOURCE_LICENSES) },
            onRerunSetupWizard = { navController.navigate(AppRoutes.SETUP_WIZARD) },
            onOpenOnnxModelManager = { cap ->
                navController.navigate(AppRoutes.onnxModelManagerRoute(cap))
            },
            autoTagProgress = autoTagLiveProgress,
            onOpenAutoTagLibrary = { activeAutoTagSheetRequest = AutoTagSheetRequest() },
            onPauseAutoTagLibrary = { navScope.launch { container.libraryAutoTagCoordinator.pauseActive() } },
            onResumeAutoTagLibrary = { navScope.launch { container.libraryAutoTagCoordinator.resumeActive() } },
            onCancelAutoTagLibrary = { navScope.launch { container.libraryAutoTagCoordinator.cancelActive() } },
            onOpenLanFileServer = { navController.navigate(AppRoutes.DEVICE_HOST_SERVER) },
            onOpenCloudAccounts = { navController.navigate(AppRoutes.CLOUD_ACCOUNTS) },
            onOpenFolderSync = { navController.navigate(AppRoutes.FOLDER_SYNC) },
            onOpenGuidedAddServer = { showSettingsAddServer = true },
            onOpenThumbnailDatabases = { showSettingsThumbsDbManager = true },
            activeRemoteServices = activeConfiguredRemoteServices,
            onOpenMusicSurface = if (settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY)) {
                { navController.navigate(AppRoutes.musicSurfaceRoute()) }
            } else null,
            onOpenNextcloudNotes = if (settings.isFeatureVisible(AppFeature.NEXTCLOUD_NOTES) &&
                RemoteServiceId.NEXTCLOUD in activeConfiguredRemoteServices
            ) {
                {
                    navController.navigate(
                        AppRoutes.textCodeEditorRoute(
                            mountId = com.danielsapps.suite1337.core.remote.nextcloud.NextcloudUrlUtils.NOTES_MOUNT_ID,
                            path = "",
                            uri = null,
                            name = null
                        )
                    )
                }
            } else null,
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.OPEN_SOURCE_LICENSES) {
        OpenSourceLicensesScreen(
            onBack = { navController.popBackStack() }
        )
    }
}
