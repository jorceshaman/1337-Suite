package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.media.MediaSizeEstimator
import com.danielsapps.suite1337.core.media.RecentMediaProvider
import com.danielsapps.suite1337.core.navigation.DrawerItemSpec
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.ai.speech.CaptionReviewContextMode
import com.danielsapps.suite1337.ui.inspector.InspectorScreen
import com.danielsapps.suite1337.ui.inspector.InspectorViewModel
import com.danielsapps.suite1337.ui.merge.MergeScreen
import com.danielsapps.suite1337.ui.merge.MergeViewModel
import com.danielsapps.suite1337.ui.presets.PresetsBottomSheet
import com.danielsapps.suite1337.ui.queue.QueueBadgeIconButton
import com.danielsapps.suite1337.ui.repair.MediaRepairScreen
import com.danielsapps.suite1337.ui.repair.MediaRepairViewModel
import com.danielsapps.suite1337.ui.studio.MediaStudioScreen
import com.danielsapps.suite1337.ui.studio.MediaStudioViewModel
import com.danielsapps.suite1337.ui.studio.StudioPanel
import com.danielsapps.suite1337.ui.camera.pro.ProCameraScreen
import com.danielsapps.suite1337.ui.camera.pro.ProCameraViewModel
import com.danielsapps.suite1337.ui.studio.raw.RawDevelopScreen
import com.danielsapps.suite1337.ui.studio.raw.RawDevelopViewModel
import com.danielsapps.suite1337.ui.trimconvert.EditorToolMode
import com.danielsapps.suite1337.ui.trimconvert.TrimConvertScreen
import com.danielsapps.suite1337.ui.trimconvert.TrimConvertViewModel
import kotlinx.coroutines.launch
import com.danielsapps.suite1337.ui.navigation.*

/**
 * Video/audio editing destinations: Media Studio, trim/convert, merge, RAW/LUT, inspector and repair.
 * Split out of [AppNavHost]; route patterns, arguments and deep links are unchanged.
 */
internal fun NavGraphBuilder.mediaStudioRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    startupItem: DrawerItemSpec,
    launchWithSelection: (List<Uri>, String) -> Unit,
    openRepair: (Uri?) -> Unit,
    activeCaptionSheetRequestState: MutableState<CaptionReviewSheetRequest?>
) {
    var activeCaptionSheetRequest by activeCaptionSheetRequestState

    // Universal Media Repair
    composable(
        route = AppRoutes.MEDIA_REPAIR,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val parsedUri = NavArgCodec.decodeOrNull(rawUri)?.let(Uri::parse)
        val vm: MediaRepairViewModel = viewModel(
            factory = MediaRepairViewModel.factory(
                mediaEngine = container.mediaEngine,
                storage = container.scopedMediaStorage,
                onEnqueueBackgroundJob = container.jobQueueRepository::enqueueJobAsync
            )
        )
        MediaRepairScreen(
            viewModel = vm,
            initialUri = parsedUri,
            onInspectOutput = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { outUri -> navController.navigate(AppRoutes.inspectorRoute(outUri)) }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.INSPECTOR,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val parsedUri = NavArgCodec.decodeOrNull(rawUri)?.let(Uri::parse)
        val vm: InspectorViewModel = viewModel(
            factory = InspectorViewModel.factory(
                inspector = container.mediaInspector,
                mediaEngine = container.mediaEngine,
                storage = container.scopedMediaStorage
            )
        )
        InspectorScreen(
            viewModel = vm,
            initialUri = parsedUri,
            onPlayMedia = if (settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)) {
                { uri -> navController.navigate(AppRoutes.mediaPlayerRoute(uri)) }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.TRIM_CONVERT,
        arguments = listOf(
            navArgument("mode") {
                type = NavType.StringType
                defaultValue = startupItem.trimModeArg ?: EditorToolMode.SPLIT.name
            }
        )
    ) { entry ->
        val modeArg = entry.arguments?.getString("mode") ?: EditorToolMode.TRIM.name
        val initialMode = runCatching { EditorToolMode.valueOf(modeArg) }
            .getOrDefault(EditorToolMode.TRIM)
        val initialUris = remember { container.gallerySelectionHolder.consumePendingUris() }

        val vm: TrimConvertViewModel = viewModel(
            factory = TrimConvertViewModel.factory(
                initialMode = initialMode,
                mediaEngine = container.mediaEngine,
                inspector = container.mediaInspector,
                storage = container.scopedMediaStorage,
                defaultStrictCap = settings.strictSizeCapDefault,
                defaultVideoCodec = settings.defaultVideoCodec,
                defaultAudioCodec = settings.defaultAudioCodec,
                onEnqueueBackgroundJob = container.jobQueueRepository::enqueueJobAsync,
                onEnqueueBatchJobs = container.jobQueueRepository::enqueueBatchAsync
            )
        )
        val editorState by vm.uiState.collectAsStateWithLifecycle()
        val presets by container.presetRepository.presetsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
        val scope = rememberCoroutineScope()
        var showPresets by remember { mutableStateOf(false) }

        TrimConvertScreen(
            viewModel = vm,
            ffmpegAvailable = container.ffmpegEngine.isAvailable,
            hasBatchQueueSupport = true,
            initialUri = initialUris.firstOrNull(),
            initialBatchUris = initialUris,
            onOpenPresetsSheet = { showPresets = true },
            onTryRepairUri = if (settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)) openRepair else null,
            onInspectOutput = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { outUri -> navController.navigate(AppRoutes.inspectorRoute(outUri)) }
            } else null,
            onBack = { navController.popBackStack() }
        )

        if (showPresets) {
            PresetsBottomSheet(
                presets = presets,
                ffmpegAvailable = container.ffmpegEngine.isAvailable,
                currentVideoCodec = editorState.videoCodec,
                currentAudioCodec = editorState.audioCodec,
                currentContainer = editorState.containerFormat,
                currentTargetHeightPx = editorState.targetHeightPx,
                currentTargetSizeMbInput = editorState.targetSizeMbInput,
                onSelectPreset = { preset ->
                    vm.applyPresetSettings(
                        videoCodec = preset.videoCodec,
                        audioCodec = preset.audioCodec,
                        container = preset.containerFormat,
                        targetHeightPx = preset.targetHeightPx,
                        targetSizeMb = preset.targetSizeMb
                    )
                    showPresets = false
                },
                onSaveCustomPreset = { custom ->
                    scope.launch {
                        container.presetRepository.saveCustomPreset(custom)
                    }
                },
                onDeleteCustomPreset = { id ->
                    scope.launch {
                        container.presetRepository.deleteCustomPreset(id)
                    }
                },
                onDismiss = { showPresets = false }
            )
        }
    }

    composable(
        route = AppRoutes.RAW_LUT_STUDIO,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val initialUri = rawUri?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
        val appCtx = context.applicationContext
        val aiMaskRunner = remember {
            com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner(
                context = appCtx,
                modelRepository = container.localAiModelRepository,
                sessionPool = container.onnxSessionPool,
                localAiImageEngine = container.localAiImageEngine
            )
        }
        val vm: RawDevelopViewModel = viewModel(
            factory = RawDevelopViewModel.factory(
                rawEngine = container.rawDevelopEngine,
                lutRepository = container.lutRepository,
                router = container.mediaJobRouter,
                storage = container.scopedMediaStorage,
                onEnqueueBackgroundJob = container.jobQueueRepository::enqueueJobAsync,
                onMediaSaved = { container.mediaStoreRepository.refresh() },
                appContext = appCtx,
                aiMaskRunner = aiMaskRunner,
                editConversionRegistry = container.unifiedEditConversionRegistry
            )
        )
        RawDevelopScreen(
            viewModel = vm,
            initialUri = initialUri,
            queueBadgeSlot = {
                QueueBadgeIconButton(
                    jobQueueRepository = container.jobQueueRepository,
                    onClick = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } }
                )
            },
            onOpenQueue = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            onOpenLayerEditor = if (settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                { handoffUri ->
                    launchWithSelection(listOf(handoffUri), AppRoutes.LAYER_PHOTO_STUDIO)
                }
            } else null,
            onOpenMaskingCanvas = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MAGIC_ERASER)) {
                { handoffUri ->
                    navController.navigate(
                        AppRoutes.localAiStudioRoute(
                            tool = LocalAiStudioTool.MAGIC_ERASER,
                            uri = handoffUri
                        )
                    )
                }
            } else null,
            onInspectOutput = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { outUri -> navController.navigate(AppRoutes.inspectorRoute(outUri)) }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.PRO_RAW_CAMERA) {
        val vm: ProCameraViewModel = viewModel(
            factory = ProCameraViewModel.factory(
                appContext = context.applicationContext,
                settingsPreferences = container.appSettingsPreferences,
                exportDestinationManager = container.exportDestinationManager,
                lutRepository = container.lutRepository,
                mediaStoreRepository = container.mediaStoreRepository,
                folderSyncDao = container.appDatabase.folderSyncDao(),
                privacyLockManager = container.privacyLockManager,
                mediaEngine = container.mediaEngine,
                editConversionRegistry = container.unifiedEditConversionRegistry,
                onnxSessionLeaseManager = container.onnxSessionLeaseManager,
                localAiImageEngine = container.localAiImageEngine,
                localAiModelRepository = container.localAiModelRepository,
                imageFormatTranscoder = container.imageFormatTranscoder
            )
        )
        ProCameraScreen(
            viewModel = vm,
            onOpenRawDevelop = if (settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)) {
                { uri -> navController.navigate(AppRoutes.rawLutStudioRoute(uri)) { launchSingleTop = true } }
            } else null,
            onOpenMediaViewer = { uri, mime ->
                navController.navigate(AppRoutes.mediaViewerStandaloneRoute(uri, mime)) { launchSingleTop = true }
            },
            onBack = { navController.popBackStack() },
            onOpenAiEnhancer = if (settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)) {
                { uri -> navController.navigate(AppRoutes.aiEnhancerStudioRoute(uri)) { launchSingleTop = true } }
            } else null,
            onOpenQueue = {
                navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) {
                    launchSingleTop = true
                }
            }
        )
    }

    composable(AppRoutes.PHOTO_SCAN) {
        if (!settings.isFeatureVisible(AppFeature.PHOTO_SCAN)) {
            androidx.compose.runtime.LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val vm: ProCameraViewModel = viewModel(
                factory = ProCameraViewModel.factory(
                    appContext = context.applicationContext,
                    settingsPreferences = container.appSettingsPreferences,
                    exportDestinationManager = container.exportDestinationManager,
                    lutRepository = container.lutRepository,
                    mediaStoreRepository = container.mediaStoreRepository,
                    folderSyncDao = container.appDatabase.folderSyncDao(),
                    privacyLockManager = container.privacyLockManager,
                    mediaEngine = container.mediaEngine,
                    editConversionRegistry = container.unifiedEditConversionRegistry,
                    onnxSessionLeaseManager = container.onnxSessionLeaseManager,
                    localAiImageEngine = container.localAiImageEngine,
                    localAiModelRepository = container.localAiModelRepository,
                    imageFormatTranscoder = container.imageFormatTranscoder
                )
            )
            ProCameraScreen(
                viewModel = vm,
                onOpenRawDevelop = if (settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)) {
                    { uri -> navController.navigate(AppRoutes.rawLutStudioRoute(uri)) { launchSingleTop = true } }
                } else null,
                onOpenMediaViewer = { uri, mime ->
                    navController.navigate(AppRoutes.mediaViewerStandaloneRoute(uri, mime)) { launchSingleTop = true }
                },
                onBack = { navController.popBackStack() },
                onOpenAiEnhancer = if (settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)) {
                    { uri -> navController.navigate(AppRoutes.aiEnhancerStudioRoute(uri)) { launchSingleTop = true } }
                } else null,
                onOpenQueue = {
                    navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) {
                        launchSingleTop = true
                    }
                },
                initialPhotoScanMode = true
            )
        }
    }

    composable(AppRoutes.MERGE) {
        val initialUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        val vm: MergeViewModel = viewModel(
            factory = MergeViewModel.factory(
                mediaEngine = container.mediaEngine,
                inspector = container.mediaInspector,
                storage = container.scopedMediaStorage,
                onEnqueueBackgroundJob = container.jobQueueRepository::enqueueJobAsync,
                streamInspector = container.mediaStreamInspector
            )
        )
        MergeScreen(
            viewModel = vm,
            hasBatchQueueSupport = true,
            initialUris = initialUris,
            onInspectOutput = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { outUri -> navController.navigate(AppRoutes.inspectorRoute(outUri)) }
            } else null,
            onOpenQueue = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            queueBadgeSlot = {
                QueueBadgeIconButton(
                    jobQueueRepository = container.jobQueueRepository,
                    onClick = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } }
                )
            },
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.MEDIA_STUDIO,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument("panel") {
                type = NavType.StringType
                defaultValue = startupItem.studioPanelArg ?: StudioPanel.OVERVIEW.name
            },
            navArgument("leveling") {
                type = NavType.StringType
                nullable = true
                defaultValue = startupItem.studioLevelingArg
            },
            navArgument("voiceFocus") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument("extractAudio") {
                type = NavType.BoolType
                defaultValue = false
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val parsedUri = rawUri?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
        val initialPanel = StudioPanel.fromNameOrDefault(entry.arguments?.getString("panel"))
        val leveling = entry.arguments?.getString("leveling")
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { AudioLevelingMode.valueOf(it) }.getOrNull() }
        val voiceFocus = entry.arguments?.getString("voiceFocus")
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { VoiceFocusMode.valueOf(it) }.getOrNull() }
        val extractAudio = entry.arguments?.getBoolean("extractAudio") ?: false
        val initialBatchUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        val appContext = LocalContext.current.applicationContext
        val recentMediaProvider = remember(appContext) { RecentMediaProvider(appContext) }
        val vm: MediaStudioViewModel = viewModel(
            factory = MediaStudioViewModel.factory(
                engine = container.mediaEngine,
                streamInspector = container.mediaStreamInspector,
                storage = container.scopedMediaStorage,
                settingsPreferences = container.appSettingsPreferences,
                presetRepository = container.presetRepository,
                onEnqueueBackgroundJob = container.jobQueueRepository::enqueueJobAsync,
                recentMediaProvider = recentMediaProvider,
                imageSizeProbe = { uri, bytes, format, quality, maxDim ->
                    MediaSizeEstimator.probePhotoOutputSize(
                        context = appContext,
                        uri = uri,
                        originalBytes = bytes,
                        outputFormat = format,
                        quality = quality,
                        maxDimensionPx = maxDim
                    )
                },
                lutRepository = container.lutRepository,
                mountRegistry = container.mountRegistry,
                remoteStorageCoordinator = container.remoteStorageCoordinator
            )
        )
        val mergeVm: MergeViewModel = viewModel(
            factory = MergeViewModel.factory(
                mediaEngine = container.mediaEngine,
                inspector = container.mediaInspector,
                storage = container.scopedMediaStorage,
                onEnqueueBackgroundJob = container.jobQueueRepository::enqueueJobAsync,
                streamInspector = container.mediaStreamInspector
            )
        )
        MediaStudioScreen(
            viewModel = vm,
            settings = settings,
            jobQueueRepository = container.jobQueueRepository,
            initialPanel = initialPanel,
            initialUri = parsedUri,
            initialBatchUris = initialBatchUris,
            initialLevelingMode = leveling,
            initialVoiceFocusMode = voiceFocus,
            initialExtractAudio = extractAudio,
            onOpenQueue = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            onInspectOutput = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { outUri ->
                    navController.navigate(
                        AppRoutes.inspectorRoute(
                            outUri
                        )
                    )
                }
            } else null,
            onOpenLayerEditor = if (settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                { photoUri ->
                    launchWithSelection(listOf(photoUri), AppRoutes.LAYER_PHOTO_STUDIO)
                }
            } else null,
            onOpenMaskingCanvas = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MAGIC_ERASER)) {
                { photoUri ->
                    navController.navigate(
                        AppRoutes.localAiStudioRoute(
                            tool = LocalAiStudioTool.MAGIC_ERASER,
                            uri = photoUri
                        )
                    )
                }
            } else null,
            onOpenRawLutStudio = if (settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)) {
                { photoUri ->
                    navController.navigate(AppRoutes.rawLutStudioRoute(photoUri))
                }
            } else null,
            onOpenPhotoEditStack = if (settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)) {
                { photoUri ->
                    navController.navigate(AppRoutes.photoEditStackRoute(photoUri))
                }
            } else null,
            mergeViewModel = mergeVm,
            onOpenMultiClipMerger = { navController.navigate(AppRoutes.MERGE) },
            onAutoGenerateSubtitles = if (settings.isFeatureVisible(AppFeature.AI_SUBTITLES_STEMS)) {
                { videoUri, fileName ->
                    activeCaptionSheetRequest = CaptionReviewSheetRequest(
                        sourceUri = videoUri,
                        displayName = fileName,
                        mode = CaptionReviewContextMode.SUBTITLES_VIDEO,
                        onAttachSubtitle = { srtUri, _ -> vm.setExternalSubtitle(srtUri) }
                    )
                }
            } else null,
            onOpenStemsDialogueRemix = if (settings.isFeatureVisible(AppFeature.AI_SUBTITLES_STEMS)) {
                { videoUri ->
                    navController.navigate(AppRoutes.aiSubtitlesStemsRoute(uri = videoUri, tab = "STEMS"))
                }
            } else null,
            audioMagicEraserEngine = remember(appContext) {
                com.danielsapps.suite1337.core.studio.audio.AudioMagicEraserEngine(
                    context = appContext,
                    modelRepository = container.localAiModelRepository,
                    sessionPool = container.onnxSessionPool,
                    exportDestinationManager = container.exportDestinationManager,
                    editConversionRegistry = container.unifiedEditConversionRegistry
                )
            },
            videoAdvancedToolsEngine = container.videoAdvancedToolsEngine,
            mediaChapterEditorService = container.mediaChapterEditorService,
            voiceMemoEncoder = container.voiceMemoEncoder,
            offlineVoiceDictationEngine = container.offlineVoiceDictationEngine,
            onOpenAiModelManager = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                { cap -> navController.navigate(AppRoutes.onnxModelManagerRoute(cap)) { launchSingleTop = true } }
            } else null,
            mountRegistry = container.mountRegistry,
            remoteStorageCoordinator = container.remoteStorageCoordinator,
            onBack = { navController.popBackStack() }
        )
    }
}
