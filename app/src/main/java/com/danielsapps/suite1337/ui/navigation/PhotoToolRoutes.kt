package com.danielsapps.suite1337.ui.navigation

import android.net.Uri
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.image.BatchImageScreen
import com.danielsapps.suite1337.ui.image.BatchImageTab
import com.danielsapps.suite1337.ui.image.BatchImageViewModel
import com.danielsapps.suite1337.ui.photo.BatchWatermarkBorderScreen
import com.danielsapps.suite1337.ui.photo.BatchWatermarkBorderViewModel
import com.danielsapps.suite1337.ui.photo.CollageMakerScreen
import com.danielsapps.suite1337.ui.photo.CollageMakerViewModel
import com.danielsapps.suite1337.ui.photo.ColorAndQrToolsScreen
import com.danielsapps.suite1337.ui.photo.ColorAndQrToolsViewModel
import com.danielsapps.suite1337.ui.photo.ImageStitchSplitScreen
import com.danielsapps.suite1337.ui.photo.ImageStitchSplitViewModel
import com.danielsapps.suite1337.ui.photo.LayerPhotoEditorScreen
import com.danielsapps.suite1337.ui.photo.LayerPhotoEditorViewModel
import com.danielsapps.suite1337.ui.photo.SvgAndAnimatedFrameScreen
import com.danielsapps.suite1337.ui.photo.SvgAndAnimatedFrameViewModel

/**
 * Photo-tool destinations (batch image, stitch/split, watermark, SVG frames, color/QR, layer
 * studio, collage), split out of [AppNavHost] so the main graph file stays navigable.
 * Route patterns and argument contracts are unchanged.
 */
internal fun NavGraphBuilder.photoToolRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    onSmartShare: (List<Uri>) -> Unit
) {
    composable(
        route = AppRoutes.BATCH_IMAGE,
        arguments = listOf(
            navArgument("tab") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val tabArg = entry.arguments?.getString("tab")
        val initialTab = tabArg?.let { runCatching { BatchImageTab.valueOf(it) }.getOrNull() }
        val initialUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        val vm: BatchImageViewModel = viewModel(
            factory = BatchImageViewModel.factory(
                storage = container.scopedMediaStorage,
                onEnqueueBatch = container.jobQueueRepository::enqueueBatchAsync,
                defaultImageFormat = settings.defaultImageFormat
            )
        )
        BatchImageScreen(
            viewModel = vm,
            initialUris = initialUris,
            initialTab = initialTab,
            onOpenBatchQueue = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.IMAGE_STITCH_SPLIT) {
        val initialUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        val vm: ImageStitchSplitViewModel = viewModel(
            factory = ImageStitchSplitViewModel.factory(
                router = container.mediaJobRouter,
                processor = container.photoStitchSplitProcessor,
                transcoder = container.imageFormatTranscoder,
                storage = container.scopedMediaStorage,
                onMediaSaved = { container.mediaStoreRepository.refresh() }
            )
        )
        ImageStitchSplitScreen(
            viewModel = vm,
            initialUris = initialUris,
            onSmartShare = onSmartShare,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.BATCH_WATERMARK_BORDER) {
        val initialUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        val vm: BatchWatermarkBorderViewModel = viewModel(
            factory = BatchWatermarkBorderViewModel.factory(
                router = container.mediaJobRouter,
                processor = container.watermarkBorderProcessor,
                transcoder = container.imageFormatTranscoder,
                storage = container.scopedMediaStorage,
                onEnqueueBatch = container.jobQueueRepository::enqueueBatchAsync,
                onMediaSaved = { container.mediaStoreRepository.refresh() }
            )
        )
        BatchWatermarkBorderScreen(
            viewModel = vm,
            initialUris = initialUris,
            onOpenBatchQueue = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            onSmartShare = onSmartShare,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.SVG_ANIMATED_FRAME) {
        val initialUri = remember { container.gallerySelectionHolder.consumePendingUris().firstOrNull() }
        val vm: SvgAndAnimatedFrameViewModel = viewModel(
            factory = SvgAndAnimatedFrameViewModel.factory(
                router = container.mediaJobRouter,
                processor = container.svgAndAnimatedFrameProcessor,
                transcoder = container.imageFormatTranscoder,
                storage = container.scopedMediaStorage,
                onMediaSaved = { container.mediaStoreRepository.refresh() }
            )
        )
        SvgAndAnimatedFrameScreen(
            viewModel = vm,
            initialUri = initialUri,
            onSmartShare = onSmartShare,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.COLOR_QR_TOOLS) {
        val initialUri = remember { container.gallerySelectionHolder.consumePendingUris().firstOrNull() }
        val vm: ColorAndQrToolsViewModel = viewModel(
            factory = ColorAndQrToolsViewModel.factory(
                transcoder = container.imageFormatTranscoder,
                storage = container.scopedMediaStorage,
                onMediaSaved = { container.mediaStoreRepository.refresh() }
            )
        )
        ColorAndQrToolsScreen(
            viewModel = vm,
            initialUri = initialUri,
            onInsertQrIntoLayerStudio = if (settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                { qrUri ->
                    container.gallerySelectionHolder.setPendingLayerOverlayUri(qrUri)
                    navController.navigate(AppRoutes.LAYER_PHOTO_STUDIO)
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.LAYER_PHOTO_STUDIO) {
        val initialBaseUri = remember { container.gallerySelectionHolder.consumePendingUris().firstOrNull() }
        val initialOverlayUri = remember { container.gallerySelectionHolder.consumePendingLayerOverlayUri() }
        val appCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
        val aiMaskRunner = remember { com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner(appCtx, container.localAiModelRepository, container.onnxSessionPool, container.localAiImageEngine) }
        val vm: LayerPhotoEditorViewModel = viewModel(
            factory = LayerPhotoEditorViewModel.factory(
                router = container.mediaJobRouter,
                compositor = container.layerCompositor,
                transcoder = container.imageFormatTranscoder,
                storage = container.scopedMediaStorage,
                onMediaSaved = { container.mediaStoreRepository.refresh() },
                studioDraftManager = container.studioDraftManager,
                lutRepository = container.lutRepository,
                appContext = appCtx,
                mountRegistry = container.mountRegistry,
                remoteStorageCoordinator = container.remoteStorageCoordinator,
                mirroredThumbDbStore = container.mirroredThumbDbStore,
                aiMaskRunner = aiMaskRunner
            )
        )
        LayerPhotoEditorScreen(
            viewModel = vm,
            initialBaseUri = initialBaseUri,
            initialOverlayUri = initialOverlayUri,
            onSmartShare = onSmartShare,
            onOpenAiCutout = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_BG_REMOVER)) {
                { baseUri ->
                    navController.navigate(
                        AppRoutes.localAiStudioRoute(
                            tool = LocalAiStudioTool.BACKGROUND_REMOVER,
                            uri = baseUri
                        )
                    )
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    composable(AppRoutes.COLLAGE_MAKER) {
        val initialUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        val vm: CollageMakerViewModel = viewModel(
            factory = CollageMakerViewModel.factory(
                router = container.mediaJobRouter,
                renderer = container.collageRenderer,
                transcoder = container.imageFormatTranscoder,
                storage = container.scopedMediaStorage,
                onMediaSaved = { container.mediaStoreRepository.refresh() }
            )
        )
        CollageMakerScreen(
            viewModel = vm,
            initialUris = initialUris,
            onSmartShare = onSmartShare,
            onBack = { navController.popBackStack() }
        )
    }

    composable(
        route = AppRoutes.PHOTO_EDIT_STACK,
        arguments = listOf(
            navArgument("uri") { type = NavType.StringType; nullable = true; defaultValue = null },
            navArgument("look") { type = NavType.StringType; nullable = true; defaultValue = null }
        )
    ) { entry ->
        if (!settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)) {
            androidx.compose.runtime.LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val rawUri = entry.arguments?.getString("uri")
            val parsedUri = rawUri?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
                ?: remember { container.gallerySelectionHolder.consumePendingUris().firstOrNull() }
            val rawLook = entry.arguments?.getString("look")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
            val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
            val vm: com.danielsapps.suite1337.ui.studio.photo.stack.PhotoStackEditorViewModel = viewModel(
                factory = com.danielsapps.suite1337.ui.studio.photo.stack.PhotoStackEditorViewModel.Factory(
                    appContext = appContext,
                    lookRepository = container.photoLookRepository,
                    sidecarStore = container.photoStackSidecarStore,
                    exportManager = container.photoStackExportManager,
                    studioDraftManager = container.studioDraftManager,
                    mountRegistry = container.mountRegistry,
                    remoteStorageCoordinator = container.remoteStorageCoordinator,
                    transcoder = container.imageFormatTranscoder,
                    localAiImageEngine = container.localAiImageEngine,
                    localAiModelRepository = container.localAiModelRepository
                )
            )
            com.danielsapps.suite1337.ui.studio.photo.stack.PhotoStackEditorScreen(
                viewModel = vm,
                initialUri = parsedUri,
                initialLookPayload = rawLook,
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable(
        route = AppRoutes.PORTRAIT_STUDIO,
        arguments = listOf(navArgument("uri") { type = NavType.StringType; nullable = true; defaultValue = null })
    ) { entry ->
        if (!settings.isFeatureVisible(AppFeature.PORTRAIT_RELIGHT_STUDIO)) {
            androidx.compose.runtime.LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val rawUri = entry.arguments?.getString("uri")
            val parsedUri = rawUri?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
                ?: remember { container.gallerySelectionHolder.consumePendingUris().firstOrNull() }
            val appCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
            val pipeline = remember(appCtx) {
                val maskRunner = com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner(
                    appCtx, container.localAiModelRepository, container.onnxSessionPool, container.localAiImageEngine
                )
                val faceDet = com.danielsapps.suite1337.core.studio.portrait.YuNetFaceLandmarkDetector(
                    container.localAiModelRepository, container.onnxSessionPool
                )
                com.danielsapps.suite1337.core.studio.portrait.PortraitStudioPipeline(
                    context = appCtx,
                    modelRepository = container.localAiModelRepository,
                    sessionPool = container.onnxSessionPool,
                    maskingAndDepthRunner = maskRunner,
                    faceDetector = faceDet,
                    localAiImageEngine = container.localAiImageEngine,
                    mountRegistry = container.mountRegistry,
                    remoteStorageCoordinator = container.remoteStorageCoordinator,
                    transcoder = container.imageFormatTranscoder,
                    exportDestinationManager = container.exportDestinationManager,
                    editConversionRegistry = container.unifiedEditConversionRegistry
                )
            }
            val vm: com.danielsapps.suite1337.ui.studio.portrait.PortraitStudioViewModel = viewModel(
                factory = com.danielsapps.suite1337.ui.studio.portrait.PortraitStudioViewModel.factory(
                    pipeline = pipeline,
                    leaseManager = container.onnxSessionLeaseManager,
                    onMediaSaved = { container.mediaStoreRepository.refresh() }
                )
            )
            com.danielsapps.suite1337.ui.studio.portrait.PortraitStudioScreen(
                viewModel = vm,
                initialUri = parsedUri,
                onOpenModelManager = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                    { cap -> navController.navigate(AppRoutes.onnxModelManagerRoute(cap)) { launchSingleTop = true } }
                } else null,
                onBack = { navController.popBackStack() }
            )
        }
    }

    composable(AppRoutes.BEST_TAKE_STUDIO) {
        if (!settings.isFeatureVisible(AppFeature.BEST_TAKE_SWAP)) {
            androidx.compose.runtime.LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val initialUris = remember { container.gallerySelectionHolder.consumePendingUris() }
            val appCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
            val composer = remember(appCtx) {
                val faceDet = com.danielsapps.suite1337.core.studio.portrait.YuNetFaceLandmarkDetector(
                    container.localAiModelRepository, container.onnxSessionPool
                )
                com.danielsapps.suite1337.core.studio.portrait.BestTakeComposer(
                    context = appCtx,
                    faceDetector = faceDet,
                    mountRegistry = container.mountRegistry,
                    remoteStorageCoordinator = container.remoteStorageCoordinator,
                    transcoder = container.imageFormatTranscoder,
                    exportDestinationManager = container.exportDestinationManager,
                    editConversionRegistry = container.unifiedEditConversionRegistry
                )
            }
            val vm: com.danielsapps.suite1337.ui.studio.portrait.BestTakeViewModel = viewModel(
                factory = com.danielsapps.suite1337.ui.studio.portrait.BestTakeViewModel.factory(
                    composer = composer,
                    leaseManager = container.onnxSessionLeaseManager,
                    onMediaSaved = { container.mediaStoreRepository.refresh() }
                )
            )
            com.danielsapps.suite1337.ui.studio.portrait.BestTakeScreen(
                viewModel = vm,
                initialUris = initialUris,
                onOpenModelManager = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                    { cap -> navController.navigate(AppRoutes.onnxModelManagerRoute(cap)) { launchSingleTop = true } }
                } else null,
                onBack = { navController.popBackStack() }
            )
        }
    }
}