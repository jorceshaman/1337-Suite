package com.danielsapps.suite1337.ui.navigation.routes

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.navigation.DrawerItemSpec
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.LocalNetworkAutoGateEffect
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.ai.LocalAiStudioScreen
import com.danielsapps.suite1337.ui.ai.LocalAiStudioTool
import com.danielsapps.suite1337.ui.ai.LocalAiStudioViewModel
import com.danielsapps.suite1337.ui.ai.OnnxModelManagerScreen
import com.danielsapps.suite1337.ui.ai.OnnxModelManagerViewModel
import com.danielsapps.suite1337.ui.ai.enhancer.AiEnhancerStudioScreen
import com.danielsapps.suite1337.ui.ai.enhancer.AiEnhancerStudioViewModel
import com.danielsapps.suite1337.ui.ai.iopaint.IOPaintStudioScreen
import com.danielsapps.suite1337.ui.ai.iopaint.IOPaintStudioViewModel
import com.danielsapps.suite1337.ui.ai.snapotter.SnapOtterStudioScreen
import com.danielsapps.suite1337.ui.ai.snapotter.SnapOtterStudioViewModel
import com.danielsapps.suite1337.ui.ai.speech.AiSubtitlesAndStemsScreen
import com.danielsapps.suite1337.ui.ai.speech.AiSubtitlesAndStemsViewModel
import com.danielsapps.suite1337.ui.ai.vision.VisionAndCloudAiStudioScreen
import com.danielsapps.suite1337.ui.ai.vision.VisionAndCloudAiStudioViewModel
import com.danielsapps.suite1337.ui.workflow.WorkflowBuilderScreen
import com.danielsapps.suite1337.ui.workflow.WorkflowBuilderViewModel
import com.danielsapps.suite1337.ui.navigation.*
import kotlinx.coroutines.launch

/**
 * On-device and self-hosted AI studios, model manager, subtitles/stems and the workflow builder.
 * Split out of [AppNavHost]; route patterns, arguments and deep links are unchanged.
 */
internal fun NavGraphBuilder.aiAndWorkflowRoutes(
    container: AppContainer,
    navController: NavController,
    settings: AppSettings,
    context: Context,
    resources: Resources,
    startupItem: DrawerItemSpec,
    activeConfiguredRemoteServices: Set<RemoteServiceId>,
    availableAiCapabilities: Set<LocalAiCapability>,
    requestPrivacyUnlock: (String, () -> Unit) -> Unit,
    openLocalSend: (List<Uri>) -> Unit
) {
    val configuredRemoteServices = activeConfiguredRemoteServices

    // In-App ONNX Model Manager & Custom .onnx Importer
    composable(
        route = AppRoutes.ONNX_MODEL_MANAGER,
        arguments = listOf(
            navArgument("capability") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument("importUri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val capArg = entry.arguments?.getString("capability")?.takeIf { it.isNotBlank() }?.let(Uri::decode)
        val initialCap = LocalAiCapability.fromId(capArg)
        val importUri = entry.arguments?.getString("importUri")?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
        val vm: OnnxModelManagerViewModel = viewModel(
            factory = OnnxModelManagerViewModel.factory(
                context = context,
                modelRepository = container.localAiModelRepository,
                settingsPreferences = container.appSettingsPreferences,
                initialCapabilityFilter = initialCap
            )
        )
        OnnxModelManagerScreen(
            viewModel = vm,
            initialImportUri = importUri,
            onBack = { navController.popBackStack() }
        )
    }

    // Capability-Gated On-Device ONNX AI Studio (Cutout, Magic Eraser, Upscale/Face, OCR, Auto-Tag)
    composable(
        route = AppRoutes.LOCAL_AI_STUDIO,
        arguments = listOf(
            navArgument("tool") {
                type = NavType.StringType
                nullable = true
                defaultValue = startupItem.localAiToolArg ?: LocalAiStudioTool.BACKGROUND_REMOVER.id
            },
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val toolArg = entry.arguments?.getString("tool")
        val rawUri = entry.arguments?.getString("uri")
        val initialTool = LocalAiStudioTool.fromId(toolArg)
        val initialUri = NavArgCodec.decodeOrNull(rawUri)?.let(Uri::parse)
        val vm: LocalAiStudioViewModel = viewModel(
            factory = LocalAiStudioViewModel.factory(
                context = context,
                modelRepository = container.localAiModelRepository,
                imageEngine = container.localAiImageEngine,
                settingsPreferences = container.appSettingsPreferences,
                activityHistoryRepository = container.activityHistoryRepository,
                studioDraftManager = container.studioDraftManager,
                onnxSessionPool = container.onnxSessionPool,
                initialTool = initialTool,
                initialPhotoUri = initialUri
            )
        )
        LaunchedEffect(initialTool) {
            vm.selectTool(initialTool)
        }
        LocalAiStudioScreen(
            viewModel = vm,
            onOpenModelManager = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                { cap -> navController.navigate(AppRoutes.onnxModelManagerRoute(cap)) }
            } else null,
            onInsertCutoutIntoLayerEditor = if (settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                { cutoutUri, sourcePhotoUri ->
                    container.gallerySelectionHolder.setPendingLayerOverlayUri(cutoutUri)
                    if (sourcePhotoUri != null) {
                        container.gallerySelectionHolder.setPendingUris(listOf(sourcePhotoUri))
                    }
                    navController.navigate(AppRoutes.LAYER_PHOTO_STUDIO)
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    // Self-Hosted 2-Tier IOPaint Studio
    composable(
        route = AppRoutes.IOPAINT_STUDIO,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val initialUri = NavArgCodec.decodeOrNull(rawUri)?.let(Uri::parse)
        val vm: IOPaintStudioViewModel = viewModel(
            factory = IOPaintStudioViewModel.factory(
                context = context,
                iopaintApiClient = container.iopaintApiClient,
                serverConfigRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                quotaMonitor = container.serviceQuotaMonitor,
                localAiModelRepository = container.localAiModelRepository,
                localAiImageEngine = container.localAiImageEngine,
                exportDestinationManager = container.exportDestinationManager,
                jobQueueRepository = container.jobQueueRepository,
                activityHistoryRepository = container.activityHistoryRepository,
                aiCoordinator = container.aiVisionAndCloudCoordinator,
                studioDraftManager = container.studioDraftManager,
                initialPhotoUri = initialUri,
                defaultExportFormat = when (settings.defaultImageFormat) {
                    com.danielsapps.suite1337.core.media.ImageOutputFormat.JPEG ->
                        com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat.JPEG
                    com.danielsapps.suite1337.core.media.ImageOutputFormat.WEBP,
                    com.danielsapps.suite1337.core.media.ImageOutputFormat.WEBP_LOSSLESS ->
                        com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat.WEBP
                    else ->
                        com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat.PNG
                }
            )
        )
        LaunchedEffect(initialUri) {
            container.gallerySelectionHolder.consumePendingIOPaintPrompts()?.let { (pos, neg) ->
                vm.applyExternalPrompt(pos, neg)
            }
        }
        val iopaintConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val iopaintUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(iopaintConfigs[RemoteServiceId.IOPAINT])
        LocalNetworkAutoGateEffect(requiresLan = iopaintUsesLan, key = AppRoutes.IOPAINT_STUDIO) {
            vm.refreshServerCapabilities()
        }
        IOPaintStudioScreen(
            viewModel = vm,
            onOpenServerSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onOpenOnnxModelManager = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                { cap -> navController.navigate(AppRoutes.onnxModelManagerRoute(cap)) }
            } else null,
            onOpenActivityHub = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            onInsertResultIntoLayerEditor = if (settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                { resultUri, sourcePhotoUri ->
                    container.gallerySelectionHolder.setPendingLayerOverlayUri(resultUri)
                    if (sourcePhotoUri != null) {
                        container.gallerySelectionHolder.setPendingUris(listOf(sourcePhotoUri))
                    }
                    navController.navigate(AppRoutes.LAYER_PHOTO_STUDIO)
                }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    // Self-Hosted 2-Tier Ollama/vLLM & Strictly Opt-In Cloud BYOK AI Vision Studio
    composable(
        route = AppRoutes.VISION_AI_STUDIO,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument("bucketId") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            },
            navArgument("prompt") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val initialUri = NavArgCodec.decodeOrNull(rawUri)?.let(Uri::parse)
        val bucketArg = NavArgCodec.decodeOrNull(entry.arguments?.getString("bucketId"))
        val promptArg = NavArgCodec.decodeOrNull(entry.arguments?.getString("prompt"))
        val vm: VisionAndCloudAiStudioViewModel = viewModel(
            factory = VisionAndCloudAiStudioViewModel.Factory(
                appContext = context.applicationContext,
                coordinator = container.aiVisionAndCloudCoordinator,
                settingsPreferences = container.appSettingsPreferences,
                configRepository = container.serverConfigRepository,
                endpointResolver = container.twoTierEndpointResolver,
                localAiImageEngine = container.localAiImageEngine,
                localAiModelRepository = container.localAiModelRepository,
                exportDestinationManager = container.exportDestinationManager,
                activityHistoryRepository = container.activityHistoryRepository,
                comfyUiApiClient = container.comfyUiApiClient,
                sdWebUiForgeApiClient = container.sdWebUiForgeApiClient
            )
        )
        LaunchedEffect(promptArg) {
            if (!promptArg.isNullOrBlank()) {
                vm.setDraftPrompt(promptArg)
            }
        }
        val visionConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val visionUsesLan = listOf(
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE
        ).any { LocalNetworkPermissionCoordinator.configUsesLocalLan(visionConfigs[it]) }
        LocalNetworkAutoGateEffect(requiresLan = visionUsesLan, key = AppRoutes.VISION_AI_STUDIO) {
            vm.refreshModels()
        }
        VisionAndCloudAiStudioScreen(
            viewModel = vm,
            initialImageUri = initialUri,
            initialBucketId = bucketArg,
            onBack = { navController.popBackStack() },
            onOpenAiSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onOpenActivityQuotas = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.QUOTAS_LIMITS)) { launchSingleTop = true } },
            onOpenSecurityVault = {
                requestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_cloud_override)) {}
            },
            onOpenIOPaintWithPrompt = if (settings.isFeatureVisible(AppFeature.IOPAINT_STUDIO) &&
                RemoteServiceId.IOPAINT in configuredRemoteServices
            ) {
                { pos, neg, uri ->
                    container.gallerySelectionHolder.setPendingIOPaintPrompts(pos, neg)
                    navController.navigate(AppRoutes.iopaintStudioRoute(uri))
                }
            } else null
        )
    }

    // Unified AI Image Enhancer Studio (2x–16x, 1080p–8K, Portrait, B&W Colorize, BG Removal & Custom Model Loader)
    composable(
        route = AppRoutes.AI_ENHANCER_STUDIO,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val argUri = rawUri?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)?.let(Uri::parse)
        val pendingUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        val combinedInitialUris = remember(pendingUris, argUri) {
            if (pendingUris.isNotEmpty()) pendingUris else listOfNotNull(argUri)
        }
        val vm: AiEnhancerStudioViewModel = viewModel(
            factory = AiEnhancerStudioViewModel.factory(
                context = context,
                enhancerEngine = container.aiImageEnhancerEngine,
                localAiImageEngine = container.localAiImageEngine,
                modelRepository = container.localAiModelRepository,
                jobQueueRepository = container.jobQueueRepository,
                activityHistoryRepository = container.activityHistoryRepository,
                serverConfigRepository = container.serverConfigRepository,
                settingsPreferences = container.appSettingsPreferences,
                presetRepository = container.presetRepository,
                studioDraftManager = container.studioDraftManager,
                onnxSessionPool = container.onnxSessionPool
            )
        )
        LaunchedEffect(combinedInitialUris) {
            when (com.danielsapps.suite1337.core.camera.photoscan.PhotoScanAiHandoffBus.consumePending()) {
                com.danielsapps.suite1337.core.camera.photoscan.PhotoScanAiHandoffPreset.GFPGAN_FACE_RESTORE ->
                    vm.updateEnablePortraitEnhance(true)
                com.danielsapps.suite1337.core.camera.photoscan.PhotoScanAiHandoffPreset.DDCOLOR_BW_COLORIZE ->
                    vm.updateEnableBwColorize(true)
                null -> Unit
            }
        }
        AiEnhancerStudioScreen(
            viewModel = vm,
            initialUris = combinedInitialUris,
            onOpenModelManager = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                {
                    navController.navigate(
                        AppRoutes.onnxModelManagerRoute(LocalAiCapability.SUPER_RES_UPSCALE)
                    )
                }
            } else null,
            onOpenActivityHub = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            onOpenOutputFolder = if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                { localPath, externalTreeUri ->
                    if (!localPath.isNullOrBlank()) {
                        navController.navigate(AppRoutes.explorerRoute(path = localPath))
                    } else if (externalTreeUri != null) {
                        runCatching {
                            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(externalTreeUri, "vnd.android.document/directory")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(viewIntent)
                        }
                    } else {
                        navController.navigate(AppRoutes.explorerRoute())
                    }
                }
            } else null,
            onInspectOutput = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { outUri -> navController.navigate(AppRoutes.inspectorRoute(outUri)) }
            } else null,
            onBack = { navController.popBackStack() }
        )
    }

    // Self-Hosted SnapOtter Dynamic Studio
    composable(
        route = AppRoutes.SNAPOTTER_STUDIO,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val decodedUri = rawUri?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val pendingFirst = remember { container.gallerySelectionHolder.consumePendingUris().firstOrNull()?.toString() }
        val vm: SnapOtterStudioViewModel = viewModel(
            factory = SnapOtterStudioViewModel.factory(
                application = context.applicationContext as android.app.Application,
                snapOtterApiClient = container.snapOtterApiClient,
                localAiImageEngine = container.localAiImageEngine,
                modelRepository = container.localAiModelRepository,
                endpointResolver = container.twoTierEndpointResolver,
                configRepository = container.serverConfigRepository,
                settingsPreferences = container.appSettingsPreferences,
                exportDestinationManager = container.exportDestinationManager,
                activityHistoryRepository = container.activityHistoryRepository,
                aiVisionCoordinator = container.aiVisionAndCloudCoordinator,
                studioDraftManager = container.studioDraftManager,
                initialUriString = decodedUri ?: pendingFirst
            )
        )
        val snapConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val snapUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(snapConfigs[RemoteServiceId.SNAPOTTER])
        LocalNetworkAutoGateEffect(requiresLan = snapUsesLan, key = AppRoutes.SNAPOTTER_STUDIO) {
            vm.refreshDiscovery(forceRefresh = true)
        }
        SnapOtterStudioScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() },
            onOpenServerSettings = { navController.navigate(AppRoutes.SETTINGS) },
            onOpenModelManager = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
                {
                    navController.navigate(AppRoutes.onnxModelManagerRoute(LocalAiCapability.SMART_TAP_SELECT))
                }
            } else null
        )
    }

    // Multi-Tier Workflow Preset Builder
    composable(
        route = AppRoutes.WORKFLOW_BUILDER,
        arguments = listOf(
            navArgument("uri") {
                type = NavType.StringType
                nullable = true
                defaultValue = null
            }
        )
    ) { entry ->
        val rawUri = entry.arguments?.getString("uri")
        val decodedUri = rawUri?.takeIf { it.isNotBlank() }?.let(NavArgCodec::decode)
        val pendingUris = remember { container.gallerySelectionHolder.consumePendingUris() }
        val initialUris = remember(decodedUri, pendingUris) {
            if (pendingUris.isNotEmpty()) pendingUris.map { it.toString() } else listOfNotNull(decodedUri)
        }
        val vm: WorkflowBuilderViewModel = viewModel(
            factory = WorkflowBuilderViewModel.factory(
                application = context.applicationContext as android.app.Application,
                workflowPresetRepository = container.workflowPresetRepository,
                workflowExecutionEngine = container.workflowExecutionEngine,
                snapOtterApiClient = container.snapOtterApiClient,
                localAiImageEngine = container.localAiImageEngine,
                jobQueueRepository = container.jobQueueRepository,
                activityHistoryRepository = container.activityHistoryRepository,
                folderSyncDao = container.appDatabase.folderSyncDao(),
                initialUriStrings = initialUris,
                settingsPreferences = container.appSettingsPreferences,
                serverConfigRepository = container.serverConfigRepository,
                remoteAiClient = container.remoteAiClient
            )
        )
        val workflowConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
        val workflowUsesLan = listOf(
            RemoteServiceId.IOPAINT,
            RemoteServiceId.SNAPOTTER,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE,
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.FASTER_WHISPER
        ).any { LocalNetworkPermissionCoordinator.configUsesLocalLan(workflowConfigs[it]) }
        LocalNetworkAutoGateEffect(requiresLan = workflowUsesLan, key = AppRoutes.WORKFLOW_BUILDER, onGranted = {})
        WorkflowBuilderScreen(
            viewModel = vm,
            onBack = { navController.popBackStack() },
            onOpenActivityHub = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
            onInspectOutput = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                { outUri -> navController.navigate(AppRoutes.inspectorRoute(outUri)) }
            } else null
        )
    }

    composable(
        route = AppRoutes.AI_SUBTITLES_STEMS,
        arguments = listOf(
            navArgument("uri") { type = NavType.StringType; defaultValue = "" },
            navArgument("tab") { type = NavType.StringType; defaultValue = "SUBTITLES" }
        )
    ) { entry ->
        if (!settings.isFeatureVisible(AppFeature.AI_SUBTITLES_STEMS)) {
            LaunchedEffect(Unit) { navController.popBackStack() }
        } else {
            val rawUriArg = entry.arguments?.getString("uri")
            val initialUri = NavArgCodec.decodeOrNull(rawUriArg)?.let { runCatching { Uri.parse(it) }.getOrNull() }
            val initialTab = entry.arguments?.getString("tab")
            val aiCaps by container.localAiModelRepository.availableCapabilities.collectAsStateWithLifecycle()
            val vm: AiSubtitlesAndStemsViewModel = viewModel(
                factory = AiSubtitlesAndStemsViewModel.factory(
                    context = context.applicationContext,
                    stemCoordinator = container.stemSeparationCoordinator,
                    jobQueueRepository = container.jobQueueRepository,
                    localAiModelRepository = container.localAiModelRepository
                )
            )
            val speechConfigs by container.serverConfigRepository.configsFlow.collectAsStateWithLifecycle()
            val speechUsesLan = LocalNetworkPermissionCoordinator.configUsesLocalLan(speechConfigs[RemoteServiceId.FASTER_WHISPER])
            val routeScope = androidx.compose.runtime.rememberCoroutineScope()
            LocalNetworkAutoGateEffect(requiresLan = speechUsesLan, key = AppRoutes.AI_SUBTITLES_STEMS, onGranted = {})
            AiSubtitlesAndStemsScreen(
                viewModel = vm,
                speechCoordinator = container.speechSubtitleCoordinator,
                exportDestinationManager = container.exportDestinationManager,
                settings = settings,
                availableAiCapabilities = aiCaps,
                configuredRemoteServices = activeConfiguredRemoteServices,
                initialUri = initialUri,
                initialTab = initialTab,
                aiTextAssistantEngine = container.aiTextAssistantEngine,
                onIndexCompletedCues = { srcUri, cues ->
                    routeScope.launch {
                        container.videoSpokenSearchIndexer.indexCuesForVideo(srcUri.toString(), cues)
                    }
                },
                lyricsRepository = container.lyricsRepository,
                editConversionRegistry = container.unifiedEditConversionRegistry,
                onOpenModelManager = { cap ->
                    navController.navigate(AppRoutes.onnxModelManagerRoute(cap))
                },
                onOpenActivityHub = { navController.navigate(AppRoutes.transfersQueueRoute(com.danielsapps.suite1337.ui.transfer.QueueHubTab.EDITS_CONVERSIONS)) { launchSingleTop = true } },
                onLocalSendOutputs = if (settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) openLocalSend else null,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
