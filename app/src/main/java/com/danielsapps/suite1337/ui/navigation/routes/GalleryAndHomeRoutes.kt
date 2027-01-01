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
 * Gallery, folder browsing, media viewers, home hub, settings, batch queue and first-run setup destinations.
 * Split out of [AppNavHost]; route patterns, arguments and deep links are unchanged.
 */
internal fun NavGraphBuilder.galleryAndHomeRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    resources: Resources,
    navScope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    privacyUnlocked: Boolean,
    activeConfiguredRemoteServices: Set<RemoteServiceId>,
    availableAiCapabilities: Set<LocalAiCapability>,
    requestPrivacyUnlock: (String, () -> Unit) -> Unit,
    launchWithSelection: (List<Uri>, String) -> Unit,
    openRepair: (Uri?) -> Unit,
    openSmartShare: (List<Uri>) -> Unit,
    openLocalSend: (List<Uri>) -> Unit,
    openRecycleBinGuarded: () -> Unit,
    archiveItemsToPaperless: (List<GalleryMediaItem>) -> Unit,
    openDocumentScannerWith: (List<Uri>) -> Unit,
    revealMediaItemInExplorer: (GalleryMediaItem) -> Unit,
    openClassifiedUri: (Uri, String?) -> Unit,
    activeAutoTagSheetRequestState: MutableState<AutoTagSheetRequest?>,
    showNowPlayingSheetState: MutableState<Boolean>
) {
    val configuredRemoteServices = activeConfiguredRemoteServices
    var activeAutoTagSheetRequest by activeAutoTagSheetRequestState
    var showNowPlayingSheet by showNowPlayingSheetState

    // Skippable First-Run Setup Wizard (also re-runnable from Settings)
    composable(AppRoutes.SETUP_WIZARD) {
        var showSetupAddServer by remember { mutableStateOf(false) }
        val setupSettings by container.appSettingsPreferences.settingsState.collectAsStateWithLifecycle()
        val guidedController = remember {
            com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerController(
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                jellyfinApiClient = container.jellyfinApiClient,
                audiobookshelfApiClient = container.audiobookshelfApiClient
            )
        }
        if (showSetupAddServer) {
            com.danielsapps.suite1337.ui.remote.onboarding.GuidedAddServerDialog(
                controller = guidedController,
                settings = setupSettings,
                onDismiss = { showSetupAddServer = false },
                onSaved = { showSetupAddServer = false }
            )
        }
        SetupWizardScreen(
            settingsPreferences = container.appSettingsPreferences,
            exportDestinationManager = container.exportDestinationManager,
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onOpenAddServer = { showSetupAddServer = true },
            onCompleted = {
                val latestSettings = container.appSettingsPreferences.settingsState.value
                val latestPrivacyUnlocked =
                    !latestSettings.requirePrivacyAuth || container.privacyLockManager.isUnlocked.value
                val target = DrawerDestinationRegistry.resolveEffectiveStartItem(
                    settings = latestSettings,
                    isPrivacyUnlocked = latestPrivacyUnlocked
                )
                navController.navigate(target.route) {
                    popUpTo(AppRoutes.SETUP_WIZARD) { inclusive = true }
                    launchSingleTop = true
                }
                navController.currentBackStackEntry?.savedStateHandle?.set(
                    KEY_OPENED_FROM_DRAWER,
                    true
                )
            }
        )
    }

    // Tab 1: Folder-First Offline Gallery (Default Landing Tab)
    composable(AppRoutes.GALLERY) {
        val vm: GalleryViewModel = viewModel(
            factory = GalleryViewModel.factory(
                repository = container.mediaStoreRepository,
                preferences = container.galleryFilterPreferences,
                fileOperations = container.galleryFileOperations,
                fileTransferManager = container.fileTransferManager,
                recycleBinManager = container.recycleBinManager,
                settingsPreferences = container.appSettingsPreferences,
                folderVisibilityRepository = container.folderVisibilityRepository,
                lanGalleryRepository = container.lanGalleryRepository,
                privacyLockManager = container.privacyLockManager
            )
        )
        GalleryScreen(
            viewModel = vm,
            settings = settings,
            privacyUnlocked = privacyUnlocked,
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onOpenFolder = { bucketId, folderName ->
                if (bucketId.startsWith("hidden:") && !privacyUnlocked) {
                    requestPrivacyUnlock(
                        resources.getString(R.string.nav_privacy_unlock_open_folder, folderName)
                    ) {
                        navController.navigate(
                            AppRoutes.folderDetailRoute(
                                bucketId,
                                folderName
                            )
                        )
                    }
                } else {
                    navController.navigate(
                        AppRoutes.folderDetailRoute(
                            bucketId,
                            folderName
                        )
                    )
                }
            },
            onOpenAllMediaViewer = { itemId ->
                navController.navigate(
                    AppRoutes.mediaViewerRoute(
                        MediaViewerViewModel.ALL_MEDIA_SCOPE,
                        itemId
                    )
                )
            },
            onOpenSearch = { navController.navigate(AppRoutes.searchRoute()) },
            onOpenDocumentsSearch = { navController.navigate(AppRoutes.searchRoute(query = "document")) },
            onOpenInExplorer = { dirPath ->
                if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                    navController.navigate(
                        AppRoutes.explorerRoute(
                            path = dirPath ?: android.os.Environment.getExternalStorageDirectory().absolutePath
                        )
                    )
                }
            },
            onOpenPlaces = { navController.navigate(AppRoutes.PLACES) },
            onComparePhotos = { uris ->
                if (settings.isFeatureVisible(AppFeature.PHOTO_QUICK_COMPARE)) {
                    launchWithSelection(uris, AppRoutes.QUICK_COMPARE)
                }
            },
            onBatchConvertPhotos = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.batchImageRoute(BatchImageTab.CONVERT_COMPRESS)
                )
            },
            onBatchCompressPhotos = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.batchImageRoute(BatchImageTab.CONVERT_COMPRESS)
                )
            },
            onBatchStripExif = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.batchImageRoute(BatchImageTab.STRIP_EXIF)
                )
            },
            onConvertVideo = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.VIDEO
                    )
                )
            },
            onBatchConvertVideos = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.mediaStudioRoute(panel = StudioPanel.VIDEO)
                )
            },
            onMergeVideos = { uris ->
                launchWithSelection(uris, AppRoutes.MERGE)
            },
            onCreateSlideshow = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.mediaStudioRoute(panel = StudioPanel.SLIDESHOW)
                )
            },
            onCreateCollage = { uris ->
                launchWithSelection(uris, AppRoutes.COLLAGE_MAKER)
            },
            onStitchPhotos = { uris ->
                launchWithSelection(uris, AppRoutes.IMAGE_STITCH_SPLIT)
            },
            onWatermarkPhotos = { uris ->
                launchWithSelection(uris, AppRoutes.BATCH_WATERMARK_BORDER)
            },
            onAiEnhancePhotos = { uris ->
                launchWithSelection(uris, AppRoutes.aiEnhancerStudioRoute())
            },
            onSmartShare = openSmartShare,
            onLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null,
            onArchiveToPaperless = if (DocumentHandoffPolicy.isPaperlessAvailable(activeConfiguredRemoteServices)) archiveItemsToPaperless else null,
            onScanAsDocument = if (settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                { items -> openDocumentScannerWith(DocumentHandoffPolicy.scannableItems(items, settings).map { it.uri }) }
            } else null,
            onBatchRename = { uris ->
                launchWithSelection(uris, AppRoutes.BATCH_RENAME)
            },
            onOpenRecycleBin = openRecycleBinGuarded,
            onOpenHealthScanner = { navController.navigate(AppRoutes.HEALTH_SCANNER) },
            onOpenAutoTagLibrary = { bucketIds, label ->
                activeAutoTagSheetRequest = AutoTagSheetRequest(
                    targetBucketIds = bucketIds,
                    displayLabel = label
                )
            },
            onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onOpenGallerySettings = {
                navController.navigate(
                    AppRoutes.settingsRoute(
                        com.danielsapps.suite1337.ui.settings.SettingsCategory.GALLERY_VIEWER_PRIVACY.name
                    )
                )
            },
            mountRegistry = container.mountRegistry,
            onOpenLicenses = { navController.navigate(AppRoutes.OPEN_SOURCE_LICENSES) },
            explorerThumbnailImageLoader = container.explorerThumbnailImageLoader,
            onRevealLanFolderInExplorer = { mountId, remotePath ->
                if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                    navController.navigate(AppRoutes.explorerRoute(mountId = mountId, path = remotePath))
                }
            },
            onLoadLanFolderDraft = { folderId ->
                val reg = container.lanGalleryRepository.findRegistrationById(folderId)
                reg?.let {
                    com.danielsapps.suite1337.ui.explorer.IncludeNetworkFolderDraft(
                        existingFolderId = it.folderId,
                        mountId = it.mountId,
                        remotePath = it.remotePath,
                        serverId = it.serverId,
                        protocolLabel = it.protocolLabel,
                        serverDisplayName = it.serverDisplayName,
                        initialDisplayName = it.customDisplayName,
                        includeSubfolders = it.includeSubfolders,
                        tieToHiddenToggle = it.tieToHiddenToggle
                    )
                }
            },
            onUpdateLanFolderInclusion = { draft, submission ->
                container.lanGalleryRepository.includeOrUpdateFolder(
                    mountId = draft.mountId,
                    remotePath = draft.remotePath,
                    serverId = draft.serverId,
                    protocolLabel = draft.protocolLabel,
                    serverDisplayName = draft.serverDisplayName,
                    customDisplayName = submission.displayName,
                    includeSubfolders = submission.includeSubfolders,
                    tieToHiddenToggle = submission.tieToHiddenToggle,
                    preGenerateThumbnails = submission.preGenerateThumbnails,
                    existingFolderId = draft.existingFolderId
                )
            }
        )
    }

    // Instant 100% Offline Multi-Field & AI Tag Search
    composable(
        route = AppRoutes.SEARCH,
        arguments = listOf(
            navArgument("query") { type = NavType.StringType; defaultValue = "" },
            navArgument("bucketId") { type = NavType.StringType; defaultValue = "" }
        )
    ) { entry ->
        val initialQuery = NavArgCodec.decode(entry.arguments?.getString("query"))
        val initialBucketId = NavArgCodec.decodeOrNull(entry.arguments?.getString("bucketId"))
        LaunchedEffect(Unit) {
            container.localAiModelRepository.refreshInstalledModels()
        }
        val vm: SearchViewModel = viewModel(
            key = "search_bucket_${initialBucketId.orEmpty()}",
            factory = SearchViewModel.factory(
                repository = container.mediaStoreRepository,
                searchEngine = container.offlineMediaSearchEngine,
                mediaTagDao = container.appDatabase.mediaTagDao(),
                metadataCacheDao = container.appDatabase.mediaMetadataCacheDao(),
                settingsPreferences = container.appSettingsPreferences,
                initialQuery = initialQuery,
                initialBucketId = initialBucketId,
                lanGalleryRepository = container.lanGalleryRepository,
                clipTextEncoderEngine = container.clipTextEncoderEngine,
                mediaClipEmbeddingDao = container.appDatabase.mediaClipEmbeddingDao(),
                videoTranscriptIndexDao = container.appDatabase.videoTranscriptIndexDao()
            )
        )
        SearchScreen(
            viewModel = vm,
            isAutoTaggerInstalled = LocalAiCapability.AUTO_IMAGE_TAGGER in availableAiCapabilities,
            idleScreenshotOcrEnabled = settings.idleScreenshotOcrIndexingEnabled,
            onToggleIdleScreenshotOcr = { enabled ->
                navScope.launch { container.appSettingsPreferences.setIdleScreenshotOcrIndexingEnabled(enabled) }
            },
            onIndexScreenshotsNow = {
                com.danielsapps.suite1337.core.ai.local.ScreenshotOcrWorkScheduler.enqueueImmediatePass(context)
            },
            onOpenSemanticModelManager = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                {
                    navController.navigate(
                        AppRoutes.onnxModelManagerRoute(LocalAiCapability.SEMANTIC_TEXT_SEARCH)
                    )
                }
            } else null,
            onOpenAutoTaggerModels = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) &&
                settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
            ) {
                {
                    navController.navigate(
                        AppRoutes.onnxModelManagerRoute(LocalAiCapability.AUTO_IMAGE_TAGGER)
                    )
                }
            } else null,
            onOpenAutoTagLibrary = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) ||
                settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO)
            ) {
                { activeAutoTagSheetRequest = AutoTagSheetRequest() }
            } else null,
            onOpenViewer = { bucketId, itemId ->
                navController.navigate(AppRoutes.mediaViewerRoute(bucketId, itemId))
            },
            onComparePhotos = if (settings.isFeatureVisible(AppFeature.PHOTO_QUICK_COMPARE)) {
                { uris -> launchWithSelection(uris, AppRoutes.QUICK_COMPARE) }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    // Offline GPS Places Clusters
    composable(AppRoutes.PLACES) {
        val placesCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
        val vm: PlacesViewModel = viewModel(
            factory = PlacesViewModel.factory(
                repository = container.mediaStoreRepository,
                clusterer = container.offlinePlacesClusterer,
                appContext = placesCtx,
                geotagger = container.nonDestructivePhotoGeotagger,
                settingsPreferences = container.appSettingsPreferences
            )
        )
        PlacesScreen(
            viewModel = vm,
            onOpenViewer = { bucketId, itemId ->
                navController.navigate(AppRoutes.mediaViewerRoute(bucketId, itemId))
            },
            onComparePhotos = if (settings.isFeatureVisible(AppFeature.PHOTO_QUICK_COMPARE)) {
                { uris -> launchWithSelection(uris, AppRoutes.QUICK_COMPARE) }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    // Side-by-Side Synchronized Pan-and-Zoom Quick Compare (2-4 Photos)
    composable(AppRoutes.QUICK_COMPARE) {
        val initialUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        QuickCompareScreen(
            initialUris = initialUris,
            repository = container.mediaStoreRepository,
            fileTransferManager = container.fileTransferManager,
            recycleBinManager = container.recycleBinManager,
            settings = settings,
            onBack = { navController.popBackStack() }
        )
    }

    // Scoped Folder Detail Grid
    composable(
        route = AppRoutes.FOLDER_DETAIL,
        arguments = listOf(
            navArgument("bucketId") { type = NavType.StringType },
            navArgument("folderName") { type = NavType.StringType }
        )
    ) { entry ->
        val bucketId = NavArgCodec.decode(entry.arguments?.getString("bucketId").orEmpty())
        val folderName = NavArgCodec.decode(entry.arguments?.getString("folderName").orEmpty())
        val vm: FolderDetailViewModel = viewModel(
            factory = FolderDetailViewModel.factory(
                bucketId = bucketId,
                folderName = folderName,
                repository = container.mediaStoreRepository,
                preferences = container.galleryFilterPreferences,
                fileOperations = container.galleryFileOperations,
                fileTransferManager = container.fileTransferManager,
                audioSessionController = container.folderAudioSessionController,
                recycleBinManager = container.recycleBinManager,
                settingsPreferences = container.appSettingsPreferences,
                appContext = context,
                localAiModelRepository = container.localAiModelRepository,
                aiCoordinator = container.aiVisionAndCloudCoordinator,
                lanGalleryRepository = container.lanGalleryRepository
            )
        )
        FolderDetailScreen(
            viewModel = vm,
            settings = settings,
            onOpenViewer = { activeBucket, itemId ->
                if (activeBucket.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX)) {
                    val detailState = vm.uiState.value
                    val session = container.lanGalleryRepository.createViewerSessionForLanAlbum(
                        bucketId = activeBucket,
                        tappedItemId = itemId,
                        sortedMediaItems = detailState.items,
                        sortOption = detailState.sortOption,
                        filter = detailState.mediaFilter,
                        searchQuery = detailState.searchQuery
                    )
                    if (session != null) {
                        navController.navigate(AppRoutes.mediaViewerRoute(session.first, session.second))
                    } else {
                        val audioItem = detailState.items.firstOrNull { it.id == itemId && it.isAudio }
                        if (audioItem != null && settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)) {
                            navController.navigate(AppRoutes.mediaPlayerRoute(audioItem.uri))
                        }
                    }
                } else {
                    navController.navigate(AppRoutes.mediaViewerRoute(activeBucket, itemId))
                }
            },
            onComparePhotos = { uris ->
                launchWithSelection(uris, AppRoutes.QUICK_COMPARE)
            },
            onBatchConvertPhotos = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.batchImageRoute(BatchImageTab.CONVERT_COMPRESS)
                )
            },
            onBatchCompressPhotos = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.batchImageRoute(BatchImageTab.CONVERT_COMPRESS)
                )
            },
            onBatchStripExif = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.batchImageRoute(BatchImageTab.STRIP_EXIF)
                )
            },
            onConvertVideo = { uri ->
                navController.navigate(
                    AppRoutes.mediaStudioRoute(
                        uri = uri,
                        panel = StudioPanel.VIDEO
                    )
                )
            },
            onBatchConvertVideos = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.mediaStudioRoute(panel = StudioPanel.VIDEO)
                )
            },
            onMergeVideos = { uris ->
                launchWithSelection(uris, AppRoutes.MERGE)
            },
            onCreateSlideshow = { uris ->
                launchWithSelection(
                    uris,
                    AppRoutes.mediaStudioRoute(panel = StudioPanel.SLIDESHOW)
                )
            },
            onCreateCollage = { uris ->
                launchWithSelection(uris, AppRoutes.COLLAGE_MAKER)
            },
            onStitchPhotos = { uris ->
                launchWithSelection(uris, AppRoutes.IMAGE_STITCH_SPLIT)
            },
            onWatermarkPhotos = { uris ->
                launchWithSelection(uris, AppRoutes.BATCH_WATERMARK_BORDER)
            },
            onAiEnhancePhotos = { uris ->
                launchWithSelection(uris, AppRoutes.aiEnhancerStudioRoute())
            },
            onSmartShare = openSmartShare,
            onLocalSend = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null,
            onArchiveToPaperless = if (DocumentHandoffPolicy.isPaperlessAvailable(activeConfiguredRemoteServices)) archiveItemsToPaperless else null,
            onScanAsDocument = if (settings.isFeatureVisible(AppFeature.PDF_DOCUMENT_SCANNER)) {
                { items -> openDocumentScannerWith(DocumentHandoffPolicy.scannableItems(items, settings).map { it.uri }) }
            } else null,
            onBatchRename = { uris ->
                launchWithSelection(uris, AppRoutes.BATCH_RENAME)
            },
            onOpenNowPlaying = { showNowPlayingSheet = true },
            onOpenAutoTaggerModels = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) &&
                settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
            ) {
                {
                    navController.navigate(
                        AppRoutes.onnxModelManagerRoute(LocalAiCapability.AUTO_IMAGE_TAGGER)
                    )
                }
            } else null,
            onOpenInExplorer = { dirPath ->
                if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                    val lanTarget = if (bucketId.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX)) {
                        container.lanGalleryRepository.resolveAlbumMountAndPath(bucketId)
                    } else null
                    if (lanTarget != null) {
                        navController.navigate(AppRoutes.explorerRoute(mountId = lanTarget.first, path = lanTarget.second))
                    } else {
                        navController.navigate(AppRoutes.explorerRoute(path = dirPath))
                    }
                }
            },
            onOpenDocumentsSearch = { navController.navigate(AppRoutes.searchRoute(query = "document")) },
            onOpenQuotaSettings = {
                navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.QUOTAS_LIMITS)) {
                    launchSingleTop = true
                }
            },
            onOpenFolder = { childBucketId, childName ->
                if (childBucketId.startsWith("hidden:") && !privacyUnlocked) {
                    requestPrivacyUnlock(
                        resources.getString(R.string.nav_privacy_unlock_open_item, childName)
                    ) {
                        navController.navigate(AppRoutes.folderDetailRoute(childBucketId, childName))
                    }
                } else {
                    navController.navigate(AppRoutes.folderDetailRoute(childBucketId, childName))
                }
            },
            onOpenFoldersRoot = {
                if (!navController.popBackStack(AppRoutes.GALLERY, inclusive = false)) {
                    navController.popBackStack()
                }
            },
            privacyUnlocked = privacyUnlocked,
            onRequestPrivacyUnlock = requestPrivacyUnlock,
            onOpenGallerySettings = {
                navController.navigate(
                    AppRoutes.settingsRoute(
                        com.danielsapps.suite1337.ui.settings.SettingsCategory.GALLERY_VIEWER_PRIVACY.name
                    )
                )
            },
            mountRegistry = container.mountRegistry,
            explorerThumbnailImageLoader = container.explorerThumbnailImageLoader,
            onBack = { navController.popBackStack() }
        )
    }

    viewerAndSettingsRoutes(
        container = container,
        navController = navController,
        settings = settings,
        context = context,
        resources = resources,
        navScope = navScope,
        snackbarHostState = snackbarHostState,
        privacyUnlocked = privacyUnlocked,
        activeConfiguredRemoteServices = activeConfiguredRemoteServices,
        requestPrivacyUnlock = requestPrivacyUnlock,
        launchWithSelection = launchWithSelection,
        openRepair = openRepair,
        openSmartShare = openSmartShare,
        openLocalSend = openLocalSend,
        archiveItemsToPaperless = archiveItemsToPaperless,
        openDocumentScannerWith = openDocumentScannerWith,
        revealMediaItemInExplorer = revealMediaItemInExplorer,
        openClassifiedUri = openClassifiedUri,
        activeAutoTagSheetRequestState = activeAutoTagSheetRequestState
    )
}
