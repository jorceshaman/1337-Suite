package com.danielsapps.suite1337.ui.ai.vision

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintExifAndBitmapCodec
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.masking.MaskOperation
import com.danielsapps.suite1337.core.ai.masking.MaskTool
import com.danielsapps.suite1337.core.ai.masking.NormalizedMaskRect
import com.danielsapps.suite1337.core.ai.masking.RasterCombineMode
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskRasterizer
import com.danielsapps.suite1337.core.ai.privacy.AiProviderBadgeInfo
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudByokPolicySnapshot
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiPromptRefinementResult
import com.danielsapps.suite1337.core.ai.providers.AiRemoteModelOption
import com.danielsapps.suite1337.core.ai.providers.AiVisionAnalysisResult
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.providers.AiVisionTaskKind
import com.danielsapps.suite1337.core.ai.quota.CloudAiUsageLedgerSummary
import com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiApiClient
import com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiBindRequest
import com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiLiveProgress
import com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiWorkflowNodeBinder
import com.danielsapps.suite1337.core.ai.remote.comfyui.SdWebUiForgeApiClient
import com.danielsapps.suite1337.core.ai.remote.comfyui.SdWebUiGenerationParams
import com.danielsapps.suite1337.core.ai.remote.comfyui.SdWebUiModelInfo
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class VisionStudioTab(val label: String, @StringRes val labelRes: Int) {
    VISION_ANALYZE("Vision Inspect", R.string.vision_tab_inspect),
    PROMPT_REFINE("Prompt Refine", R.string.vision_tab_prompt_refine),
    CLOUD_IMAGE_EDIT("Cloud Image Studio", R.string.vision_tab_cloud_edit)
}

data class QuotaBlockPromptState(
    val serviceId: RemoteServiceId,
    val reason: String,
    val capMetric: String,
    val usedValue: Long,
    val capValue: Long
)

data class PrivacyOverridePromptState(
    val reason: String,
    val requiresUnlock: Boolean,
    val itemKey: String,
    val itemLabel: String
)

data class VisionAndCloudAiStudioUiState(
    val activeTab: VisionStudioTab = VisionStudioTab.VISION_ANALYZE,
    val availableTargets: List<AiExecutionTarget> = listOf(AiExecutionTarget.ON_DEVICE),
    val selectedTarget: AiExecutionTarget = AiExecutionTarget.ON_DEVICE,
    val activeBadge: AiProviderBadgeInfo = CloudAiPrivacyGuard.badgeFor(null, null, "On-Device ONNX"),
    val policySnapshot: CloudByokPolicySnapshot = CloudByokPolicySnapshot(),
    val isAnyCloudImageProviderReady: Boolean = false,
    val availableCloudImageTargets: List<AiExecutionTarget> = emptyList(),
    val selectedCloudImageTarget: AiExecutionTarget? = null,
    val fetchedModels: List<AiRemoteModelOption> = emptyList(),
    val selectedModelOverride: String = "",
    val selectedTaskKind: AiVisionTaskKind = AiVisionTaskKind.FULL_ENRICHMENT,
    val customVisionPrompt: String = "",
    val sourceUri: Uri? = null,
    val sourceBucketId: String? = null,
    val sourceResolvedPath: String? = null,
    val sourceDisplayName: String = "",
    val sourceBitmap: Bitmap? = null,
    val resultBitmap: Bitmap? = null,
    val analysisResult: AiVisionAnalysisResult? = null,
    // Prompt refine state
    val draftPrompt: String = "",
    val negativeHint: String = "",
    val refinementResult: AiPromptRefinementResult? = null,
    // Cloud Image Gen / Masked Edit state (reusing UnifiedMaskingCanvas)
    val cloudImagePrompt: String = "",
    val maskHistory: UnifiedMaskHistoryState = UnifiedMaskHistoryState(),
    val activeMaskTool: MaskTool = MaskTool.BRUSH,
    val brushRadiusNormalized: Float = 0.045f,
    val maskFeatherPx: Int = 6,
    val maskDilationPx: Int = 8,
    val isLocalSamInstalled: Boolean = false,
    val smartSelectPositiveMode: Boolean = true,
    val isBusy: Boolean = false,
    val progressMessage: UiText? = null,
    val errorMessage: UiText? = null,
    val statusMessage: UiText? = null,
    val exportFormat: LocalAiExportFormat = LocalAiExportFormat.PNG,
    val ledgerSummaries: Map<RemoteServiceId, CloudAiUsageLedgerSummary> = emptyMap(),
    val protectedBucketIds: Set<String> = emptySet(),
    val quotaBlockPrompt: QuotaBlockPromptState? = null,
    val privacyOverridePrompt: PrivacyOverridePromptState? = null,
    // Self-Hosted ComfyUI & SD WebUI / Forge state (reusing UnifiedMaskingCanvas)
    val selfHostedDiffusionServices: List<RemoteServiceId> = emptyList(),
    val selectedSelfHostedDiffusion: RemoteServiceId? = null,
    val comfyWorkflowTemplateJson: String = ComfyUiWorkflowNodeBinder.DEFAULT_INPAINT_API_JSON,
    val comfyTemplateName: String = "",
    val comfyBoundSummary: String = "",
    val diffusionNegativePrompt: String = "",
    val diffusionSteps: Int = 24,
    val diffusionCfgScale: Float = 7.0f,
    val diffusionDenoiseStrength: Float = 0.75f,
    val forgeModels: List<SdWebUiModelInfo> = emptyList(),
    val selectedForgeCheckpoint: String = "",
    val diffusionVramLabel: String? = null,
    val liveProgressLabel: String? = null
)

class VisionAndCloudAiStudioViewModel(
    private val appContext: Context,
    private val coordinator: AiVisionAndCloudCoordinator,
    private val settingsPreferences: AppSettingsPreferences,
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val localAiImageEngine: LocalAiImageEngine,
    private val localAiModelRepository: LocalAiModelRepository,
    private val exportDestinationManager: ExportDestinationManager,
    private val activityHistoryRepository: ActivityHistoryRepository,
    private val comfyUiApiClient: ComfyUiApiClient? = null,
    private val sdWebUiForgeApiClient: SdWebUiForgeApiClient? = null
) : ViewModel() {

    private val internalState = MutableStateFlow(VisionAndCloudAiStudioUiState())
    private var activeCancellationToken: RemoteAiCancellationToken? = null
    private var pendingRetryAction: (() -> Unit)? = null

    val uiState: StateFlow<VisionAndCloudAiStudioUiState> = combine(
        internalState,
        settingsPreferences.settingsFlow,
        configRepository.configsFlow,
        endpointResolver.statesFlow,
        coordinator.quotaManager.observeSummaries()
    ) { state, settings, configs, endpoints, summaries ->
        computeCombinedState(state, settings, configs, endpoints, summaries)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = VisionAndCloudAiStudioUiState()
    )

    init {
        viewModelScope.launch {
            localAiModelRepository.availableCapabilities.collect { caps ->
                internalState.update {
                    it.copy(isLocalSamInstalled = LocalAiCapability.SMART_TAP_SELECT in caps)
                }
            }
        }
    }

    private fun computeCombinedState(
        state: VisionAndCloudAiStudioUiState,
        settings: AppSettings,
        configs: Map<RemoteServiceId, RemoteServiceConfig>,
        endpoints: Map<RemoteServiceId, com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot>,
        summaries: Map<RemoteServiceId, CloudAiUsageLedgerSummary>
    ): VisionAndCloudAiStudioUiState {
        val policy = CloudByokPolicySnapshot(
            allowByokCloudAi = settings.allowByokCloudAi,
            hardBlockCloudAi = settings.hardBlockCloudAi
        )
        val targets = AiVisionAndCloudCoordinator.buildAvailableTargets(policy, configs)
            .filter { it != AiExecutionTarget.ON_DEVICE }
            .ifEmpty { listOf(AiExecutionTarget.ON_DEVICE) }

        val effectiveTarget = if (state.selectedTarget in targets) {
            state.selectedTarget
        } else {
            targets.firstOrNull { it == AiExecutionTarget.SELF_HOSTED_LLM } ?: targets.first()
        }

        val cloudImageTargets = if (policy.isExternalCloudPermitted) {
            listOfNotNull(
                AiExecutionTarget.GEMINI_CLOUD.takeIf { it in targets },
                AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD.takeIf { it in targets }
            )
        } else {
            emptyList()
        }

        val effectiveImageTarget = if (state.selectedCloudImageTarget in cloudImageTargets) {
            state.selectedCloudImageTarget
        } else {
            cloudImageTargets.firstOrNull()
        }

        val selfHostedDiff = buildList {
            if (comfyUiApiClient != null && configs[RemoteServiceId.COMFYUI]?.isActivelyConfigured(settings) == true) {
                add(RemoteServiceId.COMFYUI)
            }
            if (sdWebUiForgeApiClient != null && configs[RemoteServiceId.SD_WEBUI_FORGE]?.isActivelyConfigured(settings) == true) {
                add(RemoteServiceId.SD_WEBUI_FORGE)
            }
        }
        val effectiveSelfHosted = when {
            state.selectedSelfHostedDiffusion in selfHostedDiff -> state.selectedSelfHostedDiffusion
            state.selectedSelfHostedDiffusion == null && cloudImageTargets.isNotEmpty() -> null
            else -> selfHostedDiff.firstOrNull()
        }
        val hasAnyImageEngine = cloudImageTargets.isNotEmpty() || selfHostedDiff.isNotEmpty()

        val badgeServiceId = if (state.activeTab == VisionStudioTab.CLOUD_IMAGE_EDIT) {
            effectiveSelfHosted ?: effectiveImageTarget?.serviceId ?: effectiveTarget.serviceId
        } else {
            effectiveTarget.serviceId
        }
        val modelHint = state.selectedModelOverride.ifBlank {
            if (state.activeTab == VisionStudioTab.CLOUD_IMAGE_EDIT) {
                badgeServiceId?.let { configs[it]?.imageModelName }.orEmpty()
            } else {
                badgeServiceId?.let { configs[it]?.modelName }.orEmpty()
            }
        }
        val activeBadge = CloudAiPrivacyGuard.badgeFor(
            serviceId = badgeServiceId,
            tierState = badgeServiceId?.let { endpoints[it]?.state },
            modelName = modelHint
        )

        val effectiveTab = if (state.activeTab == VisionStudioTab.CLOUD_IMAGE_EDIT && !hasAnyImageEngine) {
            VisionStudioTab.VISION_ANALYZE
        } else {
            state.activeTab
        }

        return state.copy(
            activeTab = effectiveTab,
            availableTargets = targets,
            selectedTarget = effectiveTarget,
            activeBadge = activeBadge,
            policySnapshot = policy,
            isAnyCloudImageProviderReady = hasAnyImageEngine,
            availableCloudImageTargets = cloudImageTargets,
            selectedCloudImageTarget = effectiveImageTarget,
            selfHostedDiffusionServices = selfHostedDiff,
            selectedSelfHostedDiffusion = effectiveSelfHosted,
            ledgerSummaries = summaries,
            protectedBucketIds = settings.protectedBucketIds
        )
    }

    fun selectTab(tab: VisionStudioTab) = internalState.update {
        it.copy(activeTab = tab, errorMessage = null, statusMessage = null)
    }

    fun selectTarget(target: AiExecutionTarget) = internalState.update {
        it.copy(
            selectedTarget = target,
            fetchedModels = emptyList(),
            selectedModelOverride = "",
            errorMessage = null
        )
    }

    fun selectCloudImageTarget(target: AiExecutionTarget) = internalState.update {
        it.copy(selectedCloudImageTarget = target, selectedModelOverride = "", errorMessage = null)
    }

    fun selectTaskKind(kind: AiVisionTaskKind) = internalState.update { it.copy(selectedTaskKind = kind) }
    fun setCustomVisionPrompt(text: String) = internalState.update { it.copy(customVisionPrompt = text) }
    fun setSelectedModelOverride(model: String) = internalState.update { it.copy(selectedModelOverride = model) }
    fun setDraftPrompt(text: String) = internalState.update { it.copy(draftPrompt = text) }
    fun setNegativeHint(text: String) = internalState.update { it.copy(negativeHint = text) }
    fun setCloudImagePrompt(text: String) = internalState.update { it.copy(cloudImagePrompt = text) }

    fun setDiffusionNegativePrompt(text: String) = internalState.update { it.copy(diffusionNegativePrompt = text) }
    fun setDiffusionSteps(steps: Int) = internalState.update { it.copy(diffusionSteps = steps.coerceIn(1, 100)) }
    fun setDiffusionCfgScale(cfg: Float) = internalState.update { it.copy(diffusionCfgScale = cfg.coerceIn(1f, 20f)) }
    fun setDiffusionDenoiseStrength(denoise: Float) = internalState.update { it.copy(diffusionDenoiseStrength = denoise.coerceIn(0.05f, 1.0f)) }
    fun selectForgeCheckpoint(title: String) = internalState.update { it.copy(selectedForgeCheckpoint = title) }

    fun selectSelfHostedDiffusion(serviceId: RemoteServiceId?) {
        internalState.update { it.copy(selectedSelfHostedDiffusion = serviceId, liveProgressLabel = null, errorMessage = null) }
        if (serviceId != null) {
            refreshDiffusionTelemetry(serviceId)
        }
    }

    fun importComfyWorkflowJson(rawJson: String, displayName: String) {
        runCatching {
            val bound = ComfyUiWorkflowNodeBinder.bind(
                rawTemplateJson = rawJson,
                request = ComfyUiBindRequest(
                    positivePrompt = internalState.value.cloudImagePrompt.ifBlank { "preview" },
                    negativePrompt = internalState.value.diffusionNegativePrompt.ifBlank { "blurry" },
                    sourceImageName = "source.png",
                    maskImageName = "mask.png"
                )
            )
            internalState.update {
                it.copy(
                    comfyWorkflowTemplateJson = rawJson,
                    comfyTemplateName = displayName,
                    comfyBoundSummary = bound.boundSummary.joinToString(", "),
                    errorMessage = null
                )
            }
        }.onFailure { err ->
            internalState.update {
                it.copy(errorMessage = UiText.StringResource(R.string.ai_comfy_invalid_workflow))
            }
        }
    }

    fun useBuiltInComfyTemplate(templateJson: String, label: String) {
        internalState.update {
            it.copy(
                comfyWorkflowTemplateJson = templateJson,
                comfyTemplateName = label,
                comfyBoundSummary = "",
                errorMessage = null
            )
        }
    }

    private fun refreshDiffusionTelemetry(serviceId: RemoteServiceId) {
        viewModelScope.launch {
            runCatching {
                when (serviceId) {
                    RemoteServiceId.COMFYUI -> {
                        val stats = comfyUiApiClient?.fetchSystemStats() ?: return@launch
                        if (stats.vramTotalBytes != null && stats.vramFreeBytes != null) {
                            val label = appContext.getString(
                                R.string.ai_comfy_vram_summary,
                                android.text.format.Formatter.formatShortFileSize(appContext, stats.vramFreeBytes),
                                android.text.format.Formatter.formatShortFileSize(appContext, stats.vramTotalBytes)
                            )
                            internalState.update { it.copy(diffusionVramLabel = label) }
                        }
                    }
                    RemoteServiceId.SD_WEBUI_FORGE -> {
                        val mem = sdWebUiForgeApiClient?.fetchMemoryStats()
                        val models = sdWebUiForgeApiClient?.fetchModels().orEmpty()
                        val vramText = if (mem?.vramTotalBytes != null && mem.vramFreeBytes != null) {
                            appContext.getString(
                                R.string.ai_comfy_vram_summary,
                                android.text.format.Formatter.formatShortFileSize(appContext, mem.vramFreeBytes),
                                android.text.format.Formatter.formatShortFileSize(appContext, mem.vramTotalBytes)
                            )
                        } else null
                        internalState.update { cur ->
                            cur.copy(
                                diffusionVramLabel = vramText ?: cur.diffusionVramLabel,
                                forgeModels = models,
                                selectedForgeCheckpoint = cur.selectedForgeCheckpoint.ifBlank {
                                    models.firstOrNull()?.title.orEmpty()
                                }
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
    fun setExportFormat(fmt: LocalAiExportFormat) = internalState.update { it.copy(exportFormat = fmt) }

    fun loadImage(uri: Uri, bucketId: String? = null) {
        viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) { resolveMediaMetadata(uri) }
            val name = resolved.displayName
            val preview = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 1600)
            if (preview == null) {
                internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.vision_msg_decode_failed)) }
                return@launch
            }
            internalState.update { prev ->
                prev.resultBitmap?.let { if (!it.isRecycled && it !== preview) it.recycle() }
                prev.sourceBitmap?.let { if (!it.isRecycled && it !== preview) it.recycle() }
                prev.copy(
                    sourceUri = uri,
                    sourceBucketId = bucketId ?: resolved.bucketId ?: prev.sourceBucketId,
                    sourceResolvedPath = resolved.pathOrUri,
                    sourceDisplayName = name,
                    sourceBitmap = preview,
                    resultBitmap = null,
                    analysisResult = null,
                    maskHistory = UnifiedMaskHistoryState(),
                    errorMessage = null,
                    statusMessage = UiText.StringResource(
                        R.string.vision_msg_loaded_photo,
                        name,
                        preview.width,
                        preview.height
                    )
                )
            }
        }
    }

    fun refreshModels() {
        val state = uiState.value
        val target = if (state.activeTab == VisionStudioTab.CLOUD_IMAGE_EDIT) {
            state.selectedCloudImageTarget ?: state.selectedTarget
        } else {
            state.selectedTarget
        }
        if (target == AiExecutionTarget.ON_DEVICE) return

        val token = RemoteAiCancellationToken().also { activeCancellationToken = it }
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(
                        R.string.vision_prog_loading_models,
                        UiText.StringResource(target.labelRes)
                    ),
                    errorMessage = null
                )
            }
            runCatching {
                coordinator.listModels(target, token)
            }.onSuccess { models ->
                internalState.update {
                    it.copy(
                        fetchedModels = models,
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = if (models.isEmpty()) {
                            UiText.StringResource(R.string.vision_msg_no_models)
                        } else {
                            UiText.StringResource(R.string.vision_msg_loaded_models, models.size)
                        }
                    )
                }
            }.onFailure { err ->
                handleExecutionFailure(err, onRetry = { refreshModels() })
            }
        }
    }

    fun runVisionAnalysis(persistToGalleryDb: Boolean = true) {
        val state = uiState.value
        val uri = state.sourceUri
        val bmp = state.sourceBitmap
        if (bmp == null && uri == null) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.vision_msg_select_image)) }
            return
        }
        val target = state.selectedTarget
        if (target == AiExecutionTarget.ON_DEVICE) {
            internalState.update {
                it.copy(
                    errorMessage = UiText.StringResource(R.string.vision_msg_configure_llm)
                )
            }
            return
        }

        val token = RemoteAiCancellationToken().also { activeCancellationToken = it }
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(
                        R.string.vision_prog_analyzing,
                        UiText.StringResource(state.selectedTaskKind.labelRes),
                        UiText.StringResource(target.labelRes)
                    ),
                    errorMessage = null,
                    statusMessage = null
                )
            }
            try {
                val maxEdge = if (target.isExternalCloud) {
                    CloudAiPrivacyGuard.DEFAULT_CLOUD_MAX_EDGE_PX
                } else {
                    2048
                }
                val sanitized = if (uri != null) {
                    coordinator.prepareSanitizedImageFromUri(uri, preferPng = false, maxEdgePx = maxEdge)
                } else {
                    coordinator.prepareSanitizedBitmap(bmp!!, preferPng = false, maxEdgePx = maxEdge)
                } ?: throw IllegalStateException("Failed to sanitize image bytes in memory.")

                val result = coordinator.analyzeImage(
                    target = target,
                    image = sanitized,
                    taskKind = state.selectedTaskKind,
                    modelOverride = state.selectedModelOverride.ifBlank { null },
                    customUserPrompt = state.customVisionPrompt,
                    sourcePathOrUri = state.sourceResolvedPath ?: uri?.toString(),
                    bucketId = state.sourceBucketId,
                    protectedBucketIds = state.protectedBucketIds,
                    isBatchOrAutoUpload = false,
                    persistToGalleryDb = persistToGalleryDb,
                    cancellationToken = token
                )
                activityHistoryRepository.recordCompleted(
                    category = ActivityCategory.LOCAL_AI,
                    title = appContext.getString(
                        R.string.vision_history_vision_title,
                        appContext.getString(state.selectedTaskKind.labelRes),
                        state.sourceDisplayName.ifBlank { appContext.getString(R.string.vision_default_image_label) }
                    ),
                    subtitle = appContext.getString(
                        R.string.vision_history_vision_sub,
                        result.badge.titleUiText?.asString(appContext) ?: result.badge.title,
                        result.tags.size,
                        result.tokenUsage.totalTokens
                    ),
                    status = "COMPLETED",
                    serviceId = target.serviceId?.id,
                    engineOrTierLabel = appContext.getString(result.badge.tier.displayLabelRes),
                    rerunType = ActivityRerunType.VISION_LLM_STUDIO,
                    rerunPayload = uri?.toString().orEmpty()
                )
                internalState.update {
                    it.copy(
                        analysisResult = result,
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = if (persistToGalleryDb && uri != null) {
                            UiText.StringResource(
                                R.string.vision_msg_saved_index,
                                result.tags.size,
                                sanitized.removedMetadataSegments
                            )
                        } else {
                            UiText.StringResource(
                                R.string.vision_msg_completed_task,
                                UiText.StringResource(state.selectedTaskKind.labelRes)
                            )
                        }
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                handleExecutionFailure(err, onRetry = { runVisionAnalysis(persistToGalleryDb) })
            }
        }
    }

    fun runPromptRefinement() {
        val state = uiState.value
        val draft = state.draftPrompt.trim()
        if (draft.isBlank()) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.vision_msg_enter_prompt)) }
            return
        }
        val target = state.selectedTarget
        if (target == AiExecutionTarget.ON_DEVICE) {
            internalState.update {
                it.copy(errorMessage = UiText.StringResource(R.string.vision_msg_configure_refine))
            }
            return
        }
        val token = RemoteAiCancellationToken().also { activeCancellationToken = it }
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(
                        R.string.vision_prog_refining,
                        UiText.StringResource(target.labelRes)
                    ),
                    errorMessage = null
                )
            }
            try {
                val res = coordinator.refineDiffusionPrompt(
                    target = target,
                    draftPrompt = draft,
                    toolContext = "IOPaint inpainting / AI image generation",
                    negativeHint = state.negativeHint,
                    modelOverride = state.selectedModelOverride.ifBlank { null },
                    cancellationToken = token
                )
                internalState.update {
                    it.copy(
                        refinementResult = res,
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = UiText.StringResource(
                            R.string.vision_msg_refined_tokens,
                            res.tokenUsage.totalTokens
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                handleExecutionFailure(err, onRetry = { runPromptRefinement() })
            }
        }
    }

    // UnifiedMaskingCanvas actions (reused for Cloud BYOK Masked Editing)
    fun selectMaskTool(tool: MaskTool) = internalState.update { it.copy(activeMaskTool = tool) }
    fun setBrushRadius(r: Float) = internalState.update { it.copy(brushRadiusNormalized = r.coerceIn(0.01f, 0.2f)) }
    fun setFeatherPx(px: Int) = internalState.update { it.copy(maskFeatherPx = px.coerceIn(0, 32)) }
    fun setDilationPx(px: Int) = internalState.update { it.copy(maskDilationPx = px.coerceIn(0, 48)) }
    fun commitMaskOperation(op: MaskOperation) = internalState.update { it.copy(maskHistory = it.maskHistory.push(op)) }
    fun undoMask() = internalState.update { it.copy(maskHistory = it.maskHistory.undo()) }
    fun redoMask() = internalState.update { it.copy(maskHistory = it.maskHistory.redo()) }
    fun invertMask() = internalState.update { it.copy(maskHistory = it.maskHistory.invert()) }
    fun clearMask() = internalState.update { it.copy(maskHistory = it.maskHistory.clear()) }
    fun setSmartSelectPolarity(positive: Boolean) = internalState.update { it.copy(smartSelectPositiveMode = positive) }

    fun runSmartSelectTap(nx: Float, ny: Float, isPositive: Boolean) {
        val uri = internalState.value.sourceUri ?: return
        viewModelScope.launch {
            internalState.update {
                it.copy(isBusy = true, progressMessage = UiText.StringResource(R.string.vision_prog_sam_select))
            }
            val res = if (isPositive) {
                localAiImageEngine.tapSelectMask(uri, positivePoints = listOf(nx to ny))
            } else {
                localAiImageEngine.tapSelectMask(uri, positivePoints = emptyList(), negativePoints = listOf(nx to ny))
            }
            res.onSuccess { sam ->
                val op = MaskOperation.RasterMask(
                    width = sam.maskWidth,
                    height = sam.maskHeight,
                    alpha = sam.alphaMask,
                    combineMode = if (isPositive) RasterCombineMode.UNION else RasterCombineMode.SUBTRACT,
                    sourceLabel = sam.modelName
                )
                internalState.update {
                    it.copy(
                        maskHistory = it.maskHistory.push(op),
                        isBusy = false,
                        progressMessage = null
                    )
                }
            }.onFailure { err ->
                internalState.update {
                    it.copy(isBusy = false, progressMessage = null, errorMessage = UserFriendlyErrorMapper.map(err))
                }
            }
        }
    }

    fun runSmartSelectBox(rect: NormalizedMaskRect) {
        val uri = internalState.value.sourceUri ?: return
        viewModelScope.launch {
            internalState.update {
                it.copy(isBusy = true, progressMessage = UiText.StringResource(R.string.vision_prog_sam_box))
            }
            localAiImageEngine.tapSelectMask(
                photoUri = uri,
                positivePoints = emptyList(),
                negativePoints = emptyList(),
                boxPromptNormalized = rect.normalized()
            ).onSuccess { sam ->
                val op = MaskOperation.RasterMask(
                    width = sam.maskWidth,
                    height = sam.maskHeight,
                    alpha = sam.alphaMask,
                    combineMode = RasterCombineMode.UNION,
                    sourceLabel = "${sam.modelName} Box"
                )
                internalState.update {
                    it.copy(maskHistory = it.maskHistory.push(op), isBusy = false, progressMessage = null)
                }
            }.onFailure { err ->
                internalState.update {
                    it.copy(isBusy = false, progressMessage = null, errorMessage = UserFriendlyErrorMapper.map(err))
                }
            }
        }
    }

    fun runCloudImageGenerateOrEdit() {
        val state = uiState.value
        val selfHosted = state.selectedSelfHostedDiffusion
        if (selfHosted != null) {
            runSelfHostedDiffusion(selfHosted, state)
            return
        }
        val target = state.selectedCloudImageTarget
        if (target == null || !state.policySnapshot.isExternalCloudPermitted) {
            internalState.update {
                it.copy(errorMessage = UiText.StringResource(R.string.vision_msg_byok_disabled))
            }
            return
        }
        val prompt = state.cloudImagePrompt.trim()
        if (prompt.isBlank()) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.vision_msg_enter_gen_prompt)) }
            return
        }
        val token = RemoteAiCancellationToken().also { activeCancellationToken = it }
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(
                        R.string.vision_prog_sending_cloud,
                        UiText.StringResource(target.labelRes)
                    ),
                    errorMessage = null,
                    statusMessage = null
                )
            }
            try {
                val srcUri = state.sourceUri
                val srcBmp = state.sourceBitmap
                val preferPng = target == AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD
                val sanitized = when {
                    srcUri != null -> coordinator.prepareSanitizedImageFromUri(
                        uri = srcUri,
                        preferPng = preferPng,
                        maxEdgePx = CloudAiPrivacyGuard.DEFAULT_CLOUD_MAX_EDGE_PX
                    )
                    srcBmp != null -> coordinator.prepareSanitizedBitmap(
                        bitmap = srcBmp,
                        preferPng = preferPng,
                        maxEdgePx = CloudAiPrivacyGuard.DEFAULT_CLOUD_MAX_EDGE_PX
                    )
                    else -> null
                }

                val hasMask = sanitized != null && state.maskHistory.hasOperations &&
                    sanitized.width > 0 && sanitized.height > 0
                val maskAlpha = if (hasMask) {
                    withContext(Dispatchers.Default) {
                        UnifiedMaskRasterizer.rasterize(
                            history = state.maskHistory,
                            targetWidth = sanitized.width,
                            targetHeight = sanitized.height,
                            dilationPx = state.maskDilationPx,
                            featherPx = state.maskFeatherPx
                        )
                    }
                } else null

                val res = coordinator.generateOrEditCloudImage(
                    target = target,
                    prompt = prompt,
                    sourceImage = sanitized,
                    maskAlpha = maskAlpha,
                    maskWidth = sanitized?.width ?: 0,
                    maskHeight = sanitized?.height ?: 0,
                    modelOverride = state.selectedModelOverride.ifBlank { null },
                    sourcePathOrUri = state.sourceResolvedPath ?: srcUri?.toString(),
                    bucketId = state.sourceBucketId,
                    protectedBucketIds = state.protectedBucketIds,
                    cancellationToken = token
                )
                val decoded = withContext(Dispatchers.Default) {
                    IOPaintExifAndBitmapCodec.decodeImageBytesToBitmap(res.imageBytes)
                } ?: throw IllegalStateException("Cloud image endpoint returned unreadable bytes.")

                activityHistoryRepository.recordCompleted(
                    category = ActivityCategory.LOCAL_AI,
                    title = if (sanitized == null) {
                        appContext.getString(R.string.vision_history_cloud_gen, res.modelUsed)
                    } else {
                        appContext.getString(R.string.vision_history_cloud_edit, res.modelUsed)
                    },
                    subtitle = appContext.getString(
                        R.string.vision_history_cloud_sub,
                        decoded.width,
                        decoded.height,
                        res.badge.titleUiText?.asString(appContext) ?: res.badge.title
                    ),
                    status = "COMPLETED",
                    serviceId = target.serviceId?.id,
                    engineOrTierLabel = appContext.getString(res.badge.tier.displayLabelRes),
                    rerunType = ActivityRerunType.VISION_LLM_STUDIO
                )

                internalState.update { prev ->
                    prev.resultBitmap?.let { if (!it.isRecycled && it !== decoded) it.recycle() }
                    prev.copy(
                        resultBitmap = decoded,
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = res.textNote?.let { note ->
                            UiText.StringResource(R.string.vision_msg_gen_note, note, decoded.width, decoded.height)
                        } ?: UiText.StringResource(
                            R.string.vision_msg_generated_img,
                            decoded.width,
                            decoded.height,
                            res.modelUsed
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                handleExecutionFailure(err, onRetry = { runCloudImageGenerateOrEdit() })
            }
        }
    }

    fun saveResultNonDestructively() {
        val state = uiState.value
        val resultBmp = state.resultBitmap ?: return
        viewModelScope.launch {
            internalState.update {
                it.copy(isBusy = true, progressMessage = UiText.StringResource(R.string.vision_prog_saving))
            }
            runCatching {
                IOPaintExifAndBitmapCodec.exportIOPaintBitmapNonDestructively(
                    context = appContext,
                    exportDestinationManager = exportDestinationManager,
                    bitmap = resultBmp,
                    sourceUri = state.sourceUri,
                    originalName = state.sourceDisplayName.ifBlank { "ai_studio_output" },
                    format = state.exportFormat,
                    toolLabel = "cloud_byok",
                    preserveExif = false
                )
            }.onSuccess { exportedUri ->
                internalState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = UiText.StringResource(R.string.vision_msg_saved_output, exportedUri.toString())
                    )
                }
            }.onFailure { err ->
                internalState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun cancelActiveTask() {
        activeCancellationToken?.cancel()
        activeCancellationToken = null
        internalState.update { it.copy(isBusy = false, progressMessage = null) }
    }

    fun grantSessionOverrideAndRetry() {
        val prompt = internalState.value.privacyOverridePrompt ?: return
        coordinator.privacyGuard.grantSingleSessionOverride(prompt.itemKey)
        internalState.update { it.copy(privacyOverridePrompt = null) }
        pendingRetryAction?.invoke()
    }

    fun fallbackToLocalOrSelfHosted() {
        val selfHostedReady = uiState.value.availableTargets.any { it == AiExecutionTarget.SELF_HOSTED_LLM }
        internalState.update {
            it.copy(
                selectedTarget = if (selfHostedReady) AiExecutionTarget.SELF_HOSTED_LLM else AiExecutionTarget.ON_DEVICE,
                activeTab = VisionStudioTab.VISION_ANALYZE,
                quotaBlockPrompt = null,
                privacyOverridePrompt = null,
                errorMessage = null
            )
        }
    }

    fun dismissQuotaBlockPrompt() = internalState.update { it.copy(quotaBlockPrompt = null) }
    fun dismissPrivacyOverridePrompt() = internalState.update { it.copy(privacyOverridePrompt = null) }
    fun clearMessages() = internalState.update { it.copy(errorMessage = null, statusMessage = null) }

    private fun handleExecutionFailure(err: Throwable, onRetry: () -> Unit) {
        when (err) {
            is RemoteAiQuotaExceededException -> {
                pendingRetryAction = null
                internalState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        quotaBlockPrompt = QuotaBlockPromptState(
                            serviceId = err.serviceId,
                            reason = err.message ?: appContext.getString(R.string.vision_msg_quota_reached),
                            capMetric = err.capMetric,
                            usedValue = err.usedValue,
                            capValue = err.capValue
                        )
                    )
                }
            }
            is RemoteAiPrivacyBlockedException -> {
                val s = internalState.value
                val itemKey = s.sourceResolvedPath ?: s.sourceUri?.toString().orEmpty()
                if (!err.isGlobalPolicyBlocked && itemKey.isNotBlank()) {
                    pendingRetryAction = onRetry
                    internalState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            privacyOverridePrompt = PrivacyOverridePromptState(
                                reason = err.message ?: appContext.getString(R.string.vision_msg_privacy_blocked),
                                requiresUnlock = err.requiresUnlock,
                                itemKey = itemKey,
                                itemLabel = it.sourceDisplayName.ifBlank { itemKey }
                            )
                        )
                    }
                } else {
                    internalState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            errorMessage = UiText.StringResource(R.string.vision_msg_policy_blocked)
                        )
                    }
                }
            }
            else -> {
                internalState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    private data class ResolvedMediaInfo(
        val displayName: String,
        val bucketId: String?,
        val pathOrUri: String
    )

    private fun resolveMediaMetadata(uri: Uri): ResolvedMediaInfo {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = java.io.File(uri.path!!)
            return ResolvedMediaInfo(
                displayName = f.name.ifBlank { "selected_image" },
                bucketId = null,
                pathOrUri = f.absolutePath
            )
        }
        val projection = arrayOf(
            OpenableColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.DATA
        )
        val queried = runCatching {
            appContext.contentResolver.query(uri, projection, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null
                val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }
                    ?.let { c.getString(it) }
                val relPath = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH).takeIf { it >= 0 }
                    ?.let { c.getString(it) }
                val bId = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID).takeIf { it >= 0 }
                    ?.let { c.getString(it) }
                val absData = c.getColumnIndex(MediaStore.MediaColumns.DATA).takeIf { it >= 0 }
                    ?.let { c.getString(it) }
                val resolvedName = name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "selected_image"
                val candidatePath = when {
                    !absData.isNullOrBlank() -> absData
                    !relPath.isNullOrBlank() -> "/storage/emulated/0/${relPath.trim('/')}/$resolvedName"
                    else -> uri.toString()
                }
                ResolvedMediaInfo(resolvedName, bId, candidatePath)
            }
        }.getOrNull()
        return queried ?: ResolvedMediaInfo(
            displayName = uri.lastPathSegment ?: "selected_image",
            bucketId = null,
            pathOrUri = uri.toString()
        )
    }

    override fun onCleared() {
        activeCancellationToken?.cancel()
        pendingRetryAction = null
        val s = internalState.value
        internalState.update {
            it.copy(
                sourceBitmap = null,
                resultBitmap = null,
                maskHistory = com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState()
            )
        }
        s.resultBitmap?.let { if (!it.isRecycled) it.recycle() }
        s.sourceBitmap?.let { if (!it.isRecycled && it !== s.resultBitmap) it.recycle() }
        super.onCleared()
    }

    private fun runSelfHostedDiffusion(serviceId: RemoteServiceId, state: VisionAndCloudAiStudioUiState) {
        val prompt = state.cloudImagePrompt.trim()
        if (prompt.isBlank()) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.vision_msg_enter_gen_prompt)) }
            return
        }
        val token = RemoteAiCancellationToken().also { activeCancellationToken = it }
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    liveProgressLabel = appContext.getString(R.string.ai_comfy_progress_queued),
                    errorMessage = null,
                    statusMessage = null
                )
            }
            try {
                val srcBmp = state.sourceBitmap
                val srcPng = srcBmp?.let { bmp ->
                    java.io.ByteArrayOutputStream().use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                        out.toByteArray()
                    }
                }
                val maskPng = if (srcBmp != null && state.maskHistory.hasOperations) {
                    withContext(Dispatchers.Default) {
                        val alpha = UnifiedMaskRasterizer.rasterize(
                            history = state.maskHistory,
                            targetWidth = srcBmp.width,
                            targetHeight = srcBmp.height,
                            dilationPx = state.maskDilationPx,
                            featherPx = state.maskFeatherPx
                        )
                        val mBmp = Bitmap.createBitmap(srcBmp.width, srcBmp.height, Bitmap.Config.ARGB_8888)
                        val px = IntArray(alpha.size) { i ->
                            val a = (alpha[i].coerceIn(0f, 1f) * 255f).toInt()
                            android.graphics.Color.argb(255, a, a, a)
                        }
                        mBmp.setPixels(px, 0, srcBmp.width, 0, 0, srcBmp.width, srcBmp.height)
                        val bytes = java.io.ByteArrayOutputStream().use { out ->
                            mBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                            out.toByteArray()
                        }
                        if (!mBmp.isRecycled) mBmp.recycle()
                        bytes
                    }
                } else null

                val resultBytes: ByteArray = when (serviceId) {
                    RemoteServiceId.COMFYUI -> {
                        val client = comfyUiApiClient ?: error("ComfyUI client unavailable")
                        val res = client.executeWorkflow(
                            workflowTemplateJson = state.comfyWorkflowTemplateJson,
                            sourceImagePngBytes = srcPng,
                            maskImagePngBytes = maskPng,
                            requestParams = ComfyUiBindRequest(
                                positivePrompt = prompt,
                                negativePrompt = state.diffusionNegativePrompt,
                                steps = state.diffusionSteps,
                                cfgScale = state.diffusionCfgScale,
                                denoiseStrength = state.diffusionDenoiseStrength,
                                width = srcBmp?.width ?: 1024,
                                height = srcBmp?.height ?: 1024
                            ),
                            sourcePathOrUri = state.sourceResolvedPath ?: state.sourceUri?.toString(),
                            bucketId = state.sourceBucketId,
                            protectedBucketIds = state.protectedBucketIds,
                            cancellationToken = token,
                            onProgress = { prog ->
                                val label = when (prog) {
                                    ComfyUiLiveProgress.Uploading ->
                                        appContext.getString(R.string.ai_comfy_progress_uploading)
                                    is ComfyUiLiveProgress.Queued ->
                                        appContext.getString(R.string.ai_comfy_progress_queued)
                                    is ComfyUiLiveProgress.ExecutingNode ->
                                        if (prog.step != null && prog.maxSteps != null) {
                                            appContext.getString(R.string.ai_comfy_progress_node, prog.nodeTitle, prog.step, prog.maxSteps)
                                        } else {
                                            appContext.getString(R.string.ai_comfy_progress_node_simple, prog.nodeTitle)
                                        }
                                    ComfyUiLiveProgress.FetchingOutput ->
                                        appContext.getString(R.string.ai_comfy_progress_fetching)
                                }
                                internalState.update { it.copy(liveProgressLabel = label) }
                            }
                        )
                        internalState.update {
                            it.copy(comfyBoundSummary = res.boundNodes.joinToString(", "))
                        }
                        res.imageBytes
                    }
                    RemoteServiceId.SD_WEBUI_FORGE -> {
                        val client = sdWebUiForgeApiClient ?: error("SD WebUI / Forge client unavailable")
                        val params = SdWebUiGenerationParams(
                            positivePrompt = prompt,
                            negativePrompt = state.diffusionNegativePrompt,
                            steps = state.diffusionSteps,
                            cfgScale = state.diffusionCfgScale,
                            denoisingStrength = state.diffusionDenoiseStrength,
                            width = srcBmp?.width ?: 1024,
                            height = srcBmp?.height ?: 1024,
                            checkpointOverride = state.selectedForgeCheckpoint.takeIf { it.isNotBlank() }
                        )
                        val res = if (srcPng != null) {
                            client.img2img(
                                sourceImagePngBytes = srcPng,
                                maskImagePngBytes = maskPng,
                                params = params,
                                sourcePathOrUri = state.sourceResolvedPath ?: state.sourceUri?.toString(),
                                bucketId = state.sourceBucketId,
                                protectedBucketIds = state.protectedBucketIds,
                                cancellationToken = token
                            )
                        } else {
                            client.txt2img(params, token)
                        }
                        res.imageBytes
                    }
                    else -> error("Unsupported diffusion service")
                }

                val decoded = android.graphics.BitmapFactory.decodeByteArray(resultBytes, 0, resultBytes.size)
                internalState.update { cur ->
                    val old = cur.resultBitmap
                    if (old != null && old !== cur.sourceBitmap && !old.isRecycled) old.recycle()
                    cur.copy(
                        isBusy = false,
                        resultBitmap = decoded,
                        liveProgressLabel = null,
                        progressMessage = null
                    )
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                internalState.update { it.copy(isBusy = false, liveProgressLabel = null, progressMessage = null) }
                throw ce
            } catch (t: Throwable) {
                internalState.update {
                    it.copy(
                        isBusy = false,
                        liveProgressLabel = null,
                        errorMessage = UserFriendlyErrorMapper.map(t)
                    )
                }
            } finally {
                activeCancellationToken = null
            }
        }
    }

    class Factory(
        private val appContext: Context,
        private val coordinator: AiVisionAndCloudCoordinator,
        private val settingsPreferences: AppSettingsPreferences,
        private val configRepository: ServerConfigRepository,
        private val endpointResolver: TwoTierEndpointResolver,
        private val localAiImageEngine: LocalAiImageEngine,
        private val localAiModelRepository: LocalAiModelRepository,
        private val exportDestinationManager: ExportDestinationManager,
        private val activityHistoryRepository: ActivityHistoryRepository,
        private val comfyUiApiClient: ComfyUiApiClient? = null,
        private val sdWebUiForgeApiClient: SdWebUiForgeApiClient? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return VisionAndCloudAiStudioViewModel(
                appContext = appContext,
                coordinator = coordinator,
                settingsPreferences = settingsPreferences,
                configRepository = configRepository,
                endpointResolver = endpointResolver,
                localAiImageEngine = localAiImageEngine,
                localAiModelRepository = localAiModelRepository,
                exportDestinationManager = exportDestinationManager,
                activityHistoryRepository = activityHistoryRepository,
                comfyUiApiClient = comfyUiApiClient,
                sdWebUiForgeApiClient = sdWebUiForgeApiClient
            ) as T
        }
    }
}
