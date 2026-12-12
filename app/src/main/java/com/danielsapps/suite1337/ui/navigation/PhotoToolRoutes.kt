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
            onOpenBatchQueue = { navController.navigate(AppRoutes.BATCH_QUEUE) },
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
            onOpenBatchQueue = { navController.navigate(AppRoutes.BATCH_QUEUE) },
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
        val vm: LayerPhotoEditorViewModel = viewModel(
            factory = LayerPhotoEditorViewModel.factory(
                router = container.mediaJobRouter,
                compositor = container.layerCompositor,
                transcoder = container.imageFormatTranscoder,
                storage = container.scopedMediaStorage,
                onMediaSaved = { container.mediaStoreRepository.refresh() },
                studioDraftManager = container.studioDraftManager,
                lutRepository = container.lutRepository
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
}
