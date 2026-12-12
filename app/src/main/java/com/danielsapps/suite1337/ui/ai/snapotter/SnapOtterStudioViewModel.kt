package com.danielsapps.suite1337.ui.ai.snapotter

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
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
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiTierLimits
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterApiClient
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterJobStatus
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterJsonCodec
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterPipelineCategory
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterPipelineSpec
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterServerCapabilities
import com.danielsapps.suite1337.core.drafts.StudioDraftDomain
import com.danielsapps.suite1337.core.drafts.StudioDraftEnvelope
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.drafts.StudioDraftMaskAdapters
import com.danielsapps.suite1337.core.drafts.StudioDraftSummary
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class SnapOtterStudioUiState(
    val endpointSnapshot: EndpointResolutionSnapshot = EndpointResolutionSnapshot(RemoteServiceId.SNAPOTTER),
    val hasSavedCredentials: Boolean = false,
    val capabilities: SnapOtterServerCapabilities? = null,
    val pipelines: List<SnapOtterPipelineSpec> = SnapOtterJsonCodec.builtInDefaultPipelines(),
    val selectedCategory: SnapOtterPipelineCategory? = null,
    val selectedPipeline: SnapOtterPipelineSpec? = SnapOtterJsonCodec.builtInDefaultPipelines().firstOrNull(),
    val paramValues: Map<String, String> = defaultParamMap(SnapOtterJsonCodec.builtInDefaultPipelines().firstOrNull()),
    val sourceUri: Uri? = null,
    val sourceDisplayName: String = "",
    val sourceBitmap: Bitmap? = null,
    val resultBitmap: Bitmap? = null,
    val resultPipelineName: String = "",
    val resultTierUsed: String = "",
    val resultDurationMs: Long? = null,
    val maskHistory: UnifiedMaskHistoryState = UnifiedMaskHistoryState(),
    val activeTool: MaskTool = MaskTool.BRUSH,
    val brushRadiusNormalized: Float = 0.045f,
    val featherPx: Int = 6,
    val dilationPx: Int = 0,
    val smartSelectPositiveMode: Boolean = true,
    val isSmartSelectAvailable: Boolean = false,
    val isSmartSelecting: Boolean = false,
    val useZoomSyncedCompare: Boolean = false,
    val isDiscovering: Boolean = false,
    val discoveryError: UiText? = null,
    val isProcessing: Boolean = false,
    val activeJobStatus: SnapOtterJobStatus? = null,
    val promptRefineTarget: AiExecutionTarget? = null,
    val isRefiningPrompt: Boolean = false,
    val exportFormat: LocalAiExportFormat = LocalAiExportFormat.PNG,
    val preserveExif: Boolean = true,
    val isExporting: Boolean = false,
    val exportedUri: Uri? = null,
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null,
    val pendingDraftSummary: StudioDraftSummary? = null,
) {
    val visiblePipelines: List<SnapOtterPipelineSpec>
        get() = if (selectedCategory == null) {
            pipelines
        } else {
            pipelines.filter { it.category == selectedCategory }
        }
}

private fun defaultParamMap(pipeline: SnapOtterPipelineSpec?): Map<String, String> {
    if (pipeline == null) return emptyMap()
    return pipeline.parameters.associate { it.key to it.defaultValue }
}

class SnapOtterStudioViewModel(
    application: Application,
    private val snapOtterApiClient: SnapOtterApiClient,
    private val localAiImageEngine: LocalAiImageEngine,
    private val modelRepository: LocalAiModelRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val configRepository: ServerConfigRepository,
    private val settingsPreferences: AppSettingsPreferences,
    private val exportDestinationManager: ExportDestinationManager,
    private val activityHistoryRepository: ActivityHistoryRepository,
    private val aiVisionCoordinator: AiVisionAndCloudCoordinator,
    private val studioDraftManager: StudioDraftManager,
    initialUriString: String? = null,
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(SnapOtterStudioUiState())
    val uiState: StateFlow<SnapOtterStudioUiState> = _uiState.asStateFlow()

    private var activeCancellationToken: RemoteAiCancellationToken? = null
    private var draftSessionId: String = UUID.randomUUID().toString()

    init {
        observeEndpointAndConfig()
        observeSettingsAndCapabilities()
        observeDraftSummary()
        initialUriString?.takeIf { it.isNotBlank() }?.let { raw ->
            loadSourceImage(Uri.parse(raw))
        }
    }

    private fun observeEndpointAndConfig() {
        viewModelScope.launch {
            endpointResolver.statesFlow
                .map { it[RemoteServiceId.SNAPOTTER] ?: EndpointResolutionSnapshot(RemoteServiceId.SNAPOTTER) }
                .distinctUntilChanged()
                .collectLatest { snap ->
                    val wasReachable = _uiState.value.endpointSnapshot.state.isReachable
                    _uiState.update { it.copy(endpointSnapshot = snap) }
                    val cfg = configRepository.configsFlow.value[RemoteServiceId.SNAPOTTER]
                    val settings = settingsPreferences.settingsState.value
                    if (!wasReachable &&
                        snap.state.isReachable &&
                        _uiState.value.capabilities == null &&
                        cfg?.isActivelyConfigured(settings) == true
                    ) {
                        refreshDiscovery(forceRefresh = false)
                    }
                }
        }
        viewModelScope.launch {
            combine(
                configRepository.configsFlow,
                settingsPreferences.settingsFlow
            ) { configs, settings ->
                configs[RemoteServiceId.SNAPOTTER]?.isActivelyConfigured(settings) == true
            }
                .distinctUntilChanged()
                .collectLatest { active ->
                    _uiState.update { it.copy(hasSavedCredentials = active) }
                    if (active && _uiState.value.capabilities == null) {
                        refreshDiscovery(forceRefresh = false)
                    }
                }
        }
    }

    private fun observeSettingsAndCapabilities() {
        viewModelScope.launch {
            val resolvedSam = runCatching {
                modelRepository.resolveModelForCapability(LocalAiCapability.SMART_TAP_SELECT)
            }.getOrNull()
            val settings = settingsPreferences.settingsFlow.first()
            val defaultFmt = LocalAiExportFormat.entries.firstOrNull {
                it.name.equals(settings.defaultImageFormat.name, ignoreCase = true)
            } ?: LocalAiExportFormat.PNG
            _uiState.update {
                it.copy(
                    isSmartSelectAvailable = resolvedSam != null,
                    exportFormat = defaultFmt,
                )
            }
        }
        viewModelScope.launch {
            modelRepository.allModels.collectLatest {
                val resolvedSam = runCatching {
                    modelRepository.resolveModelForCapability(LocalAiCapability.SMART_TAP_SELECT)
                }.getOrNull()
                _uiState.update { it.copy(isSmartSelectAvailable = resolvedSam != null) }
            }
        }
        viewModelScope.launch {
            aiVisionCoordinator.observeAvailableTargets().collectLatest { targets ->
                val refineTarget = targets.firstOrNull { it != AiExecutionTarget.ON_DEVICE }
                _uiState.update { it.copy(promptRefineTarget = refineTarget) }
            }
        }
    }

    private fun observeDraftSummary() {
        viewModelScope.launch {
            studioDraftManager.observeDraftSummary(StudioDraftDomain.SNAPOTTER_STUDIO)
                .collectLatest { summary ->
                    _uiState.update { it.copy(pendingDraftSummary = summary) }
                }
        }
    }

    fun refreshDiscovery(forceRefresh: Boolean = true) {
        val cfg = configRepository.configsFlow.value[RemoteServiceId.SNAPOTTER]
        val settings = settingsPreferences.settingsState.value
        if (cfg == null || !cfg.isActivelyConfigured(settings)) {
            _uiState.update {
                it.copy(
                    isDiscovering = false,
                    hasSavedCredentials = false,
                    discoveryError = if (forceRefresh) {
                        UiText.StringResource(R.string.snapotter_err_not_configured)
                    } else null
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isDiscovering = true, discoveryError = null) }
            if (forceRefresh) {
                runCatching { endpointResolver.resolve(RemoteServiceId.SNAPOTTER) }
            }
            val result = snapOtterApiClient.fetchCapabilities(forceRefresh = forceRefresh)
            result.fold(
                onSuccess = { caps ->
                    val pipelines = caps.pipelines.ifEmpty { SnapOtterJsonCodec.builtInDefaultPipelines() }
                    _uiState.update { cur ->
                        val matchingSelected = cur.selectedPipeline?.let { prev ->
                            pipelines.firstOrNull { it.id == prev.id }
                        } ?: pipelines.firstOrNull()
                        val mergedParams = if (matchingSelected != null) {
                            val defaults = defaultParamMap(matchingSelected)
                            if (cur.selectedPipeline?.id == matchingSelected.id) {
                                defaults + cur.paramValues.filterKeys { k ->
                                    matchingSelected.parameters.any { it.key == k }
                                }
                            } else {
                                defaults
                            }
                        } else {
                            emptyMap()
                        }
                        cur.copy(
                            capabilities = caps,
                            pipelines = pipelines,
                            selectedPipeline = matchingSelected,
                            paramValues = mergedParams,
                            isDiscovering = false,
                            discoveryError = null,
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isDiscovering = false,
                            discoveryError = UserFriendlyErrorMapper.map(err),
                        )
                    }
                },
            )
        }
    }

    fun selectCategory(category: SnapOtterPipelineCategory?) {
        _uiState.update { cur ->
            val filtered = if (category == null) cur.pipelines else cur.pipelines.filter { it.category == category }
            val nextSelected = if (cur.selectedPipeline != null && cur.selectedPipeline in filtered) {
                cur.selectedPipeline
            } else {
                filtered.firstOrNull() ?: cur.selectedPipeline
            }
            val nextParams = if (nextSelected?.id != cur.selectedPipeline?.id) {
                defaultParamMap(nextSelected)
            } else {
                cur.paramValues
            }
            cur.copy(
                selectedCategory = category,
                selectedPipeline = nextSelected,
                paramValues = nextParams,
            )
        }
        scheduleCheckpoint()
    }

    fun selectPipeline(pipeline: SnapOtterPipelineSpec) {
        _uiState.update { cur ->
            val defaults = defaultParamMap(pipeline)
            val keptCommon = defaults.mapValues { (k, def) ->
                cur.paramValues[k]?.takeIf { cur.selectedPipeline?.id == pipeline.id } ?: def
            }
            cur.copy(
                selectedPipeline = pipeline,
                paramValues = keptCommon,
                errorMessage = null,
            )
        }
        scheduleCheckpoint()
    }

    fun updateParamValue(key: String, value: String) {
        _uiState.update { cur ->
            cur.copy(paramValues = cur.paramValues + (key to value))
        }
        scheduleCheckpoint()
    }

    fun loadSourceImage(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null, exportedUri = null) }
            val displayName = resolveDisplayName(uri)
            val loaded = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 4096)
            if (loaded == null) {
                _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.snapotter_msg_decode_failed)) }
                return@launch
            }
            draftSessionId = UUID.randomUUID().toString()
            _uiState.update { cur ->
                val oldSource = cur.sourceBitmap
                val oldResult = cur.resultBitmap
                cur.copy(
                    sourceUri = uri,
                    sourceDisplayName = displayName,
                    sourceBitmap = loaded,
                    resultBitmap = null,
                    maskHistory = UnifiedMaskHistoryState(),
                    useZoomSyncedCompare = false,
                    statusMessage = UiText.StringResource(
                        R.string.snapotter_msg_loaded_photo,
                        displayName,
                        loaded.width,
                        loaded.height
                    ),
                ).also {
                    if (oldSource != null && oldSource !== loaded && !oldSource.isRecycled) {
                        oldSource.recycle()
                    }
                    if (oldResult != null && oldResult !== loaded && !oldResult.isRecycled) {
                        oldResult.recycle()
                    }
                }
            }
            scheduleCheckpoint()
        }
    }

    fun selectMaskTool(tool: MaskTool) {
        _uiState.update { it.copy(activeTool = tool) }
    }

    fun setBrushRadius(radiusNormalized: Float) {
        _uiState.update { it.copy(brushRadiusNormalized = radiusNormalized.coerceIn(0.01f, 0.25f)) }
    }

    fun setFeatherPx(feather: Int) {
        _uiState.update { it.copy(featherPx = feather.coerceIn(0, 48)) }
        scheduleCheckpoint()
    }

    fun setDilationPx(dilation: Int) {
        _uiState.update { it.copy(dilationPx = dilation.coerceIn(-24, 32)) }
        scheduleCheckpoint()
    }

    fun setSmartSelectPolarity(positive: Boolean) {
        _uiState.update { it.copy(smartSelectPositiveMode = positive) }
    }

    fun commitMaskOperation(op: MaskOperation) {
        _uiState.update { cur ->
            cur.copy(maskHistory = cur.maskHistory.push(op))
        }
        scheduleCheckpoint()
    }

    fun undoMask() {
        _uiState.update { it.copy(maskHistory = it.maskHistory.undo()) }
        scheduleCheckpoint()
    }

    fun redoMask() {
        _uiState.update { it.copy(maskHistory = it.maskHistory.redo()) }
        scheduleCheckpoint()
    }

    fun invertMask() {
        _uiState.update { it.copy(maskHistory = it.maskHistory.push(MaskOperation.Invert)) }
        scheduleCheckpoint()
    }

    fun clearMask() {
        _uiState.update { it.copy(maskHistory = it.maskHistory.push(MaskOperation.Clear)) }
        scheduleCheckpoint()
    }

    fun smartSelectTap(nx: Float, ny: Float, isPositive: Boolean) {
        val uri = _uiState.value.sourceUri ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSmartSelecting = true, errorMessage = null) }
            val result = localAiImageEngine.tapSelectMask(
                photoUri = uri,
                positivePoints = if (isPositive) listOf(nx to ny) else emptyList(),
                negativePoints = if (!isPositive) listOf(nx to ny) else emptyList(),
            )
            result.fold(
                onSuccess = { tapResult ->
                    val combineMode = if (isPositive) RasterCombineMode.UNION else RasterCombineMode.SUBTRACT
                    val op = MaskOperation.RasterMask(
                        width = tapResult.maskWidth,
                        height = tapResult.maskHeight,
                        alpha = tapResult.alphaMask,
                        combineMode = combineMode,
                        sourceLabel = "MobileSAM",
                    )
                    _uiState.update { cur ->
                        cur.copy(
                            isSmartSelecting = false,
                            maskHistory = cur.maskHistory.push(op),
                            statusMessage = UiText.StringResource(
                                R.string.snapotter_msg_sam_applied,
                                tapResult.inferenceMs
                            ),
                        )
                    }
                    scheduleCheckpoint()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isSmartSelecting = false,
                            errorMessage = UserFriendlyErrorMapper.map(err),
                        )
                    }
                },
            )
        }
    }

    fun smartSelectBox(rect: NormalizedMaskRect) {
        val uri = _uiState.value.sourceUri ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isSmartSelecting = true, errorMessage = null) }
            val result = localAiImageEngine.tapSelectMask(
                photoUri = uri,
                positivePoints = emptyList(),
                boxPromptNormalized = rect.normalized(),
            )
            result.fold(
                onSuccess = { tapResult ->
                    val op = MaskOperation.RasterMask(
                        width = tapResult.maskWidth,
                        height = tapResult.maskHeight,
                        alpha = tapResult.alphaMask,
                        combineMode = RasterCombineMode.UNION,
                        sourceLabel = "MobileSAM Box",
                    )
                    _uiState.update { cur ->
                        cur.copy(
                            isSmartSelecting = false,
                            maskHistory = cur.maskHistory.push(op),
                            statusMessage = UiText.StringResource(
                                R.string.snapotter_msg_sam_box_applied,
                                tapResult.inferenceMs
                            ),
                        )
                    }
                    scheduleCheckpoint()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isSmartSelecting = false,
                            errorMessage = UserFriendlyErrorMapper.map(err),
                        )
                    }
                },
            )
        }
    }

    fun refinePromptParameter(paramKey: String) {
        val state = _uiState.value
        val target = state.promptRefineTarget ?: return
        val pipeline = state.selectedPipeline ?: return
        val draftPrompt = state.paramValues[paramKey].orEmpty()
        viewModelScope.launch {
            _uiState.update { it.copy(isRefiningPrompt = true, errorMessage = null) }
            runCatching {
                aiVisionCoordinator.refineDiffusionPrompt(
                    target = target,
                    draftPrompt = draftPrompt.ifBlank { "clean photographic edit" },
                    toolContext = "SnapOtter pipeline: ${pipeline.name} (${pipeline.category.displayName})",
                )
            }.fold(
                onSuccess = { refined ->
                    _uiState.update { cur ->
                        val nextParams = cur.paramValues.toMutableMap()
                        nextParams[paramKey] = refined.positivePrompt
                        val negKey = pipeline.parameters.firstOrNull {
                            it.key.contains("negative", ignoreCase = true)
                        }?.key
                        if (negKey != null && refined.negativePrompt.isNotBlank()) {
                            nextParams[negKey] = refined.negativePrompt
                        }
                        cur.copy(
                            isRefiningPrompt = false,
                            paramValues = nextParams,
                            statusMessage = UiText.StringResource(
                                R.string.snapotter_msg_prompt_refined,
                                refined.modelUsed
                            ),
                        )
                    }
                    scheduleCheckpoint()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isRefiningPrompt = false,
                            errorMessage = UserFriendlyErrorMapper.map(err),
                        )
                    }
                },
            )
        }
    }

    fun toggleZoomCompare(enabled: Boolean) {
        _uiState.update { it.copy(useZoomSyncedCompare = enabled) }
    }

    fun setExportFormat(format: LocalAiExportFormat) {
        _uiState.update { it.copy(exportFormat = format) }
        scheduleCheckpoint()
    }

    fun setPreserveExif(preserve: Boolean) {
        _uiState.update { it.copy(preserveExif = preserve) }
        scheduleCheckpoint()
    }

    fun executeSelectedPipeline() {
        val state = _uiState.value
        val source = state.sourceBitmap ?: run {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.snapotter_msg_pick_image)) }
            return
        }
        val pipeline = state.selectedPipeline ?: run {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.snapotter_msg_select_pipeline)) }
            return
        }
        if (pipeline.requiresMask && !state.maskHistory.hasOperations) {
            _uiState.update {
                it.copy(
                    errorMessage = UiText.StringResource(
                        R.string.snapotter_msg_mask_required,
                        pipeline.nameUiText
                    )
                )
            }
            return
        }

        activeCancellationToken?.cancel()
        val cancelToken = RemoteAiCancellationToken()
        activeCancellationToken = cancelToken

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isProcessing = true,
                    activeJobStatus = null,
                    errorMessage = null,
                    exportedUri = null,
                    statusMessage = UiText.StringResource(
                        R.string.snapotter_msg_submitting,
                        pipeline.nameUiText
                    ),
                )
            }
            try {
                val protectedIds = settingsPreferences.settingsFlow.first().protectedBucketIds
                val executionResult = snapOtterApiClient.executePipelineAdaptive(
                    pipeline = pipeline,
                    paramValues = state.paramValues,
                    sourcePathOrUri = state.sourceUri?.toString(),
                    protectedBucketIds = protectedIds,
                    allowTier2Failover = true,
                    cancellationToken = cancelToken,
                    onProgress = { status ->
                        _uiState.update { cur -> cur.copy(activeJobStatus = status) }
                    },
                    encodeInputsForMaxEdge = { maxEdgePx ->
                        withContext(Dispatchers.Default) {
                            val (targetW, targetH) = RemoteAiTierLimits.computeClampedDimensions(
                                srcWidth = source.width,
                                srcHeight = source.height,
                                maxEdgePx = maxEdgePx,
                            )
                            val scaledBitmap = if (targetW == source.width && targetH == source.height) {
                                source
                            } else {
                                Bitmap.createScaledBitmap(source, targetW, targetH, true)
                            }
                            val imagePng = try {
                                IOPaintExifAndBitmapCodec.encodeBitmapToPngBytes(scaledBitmap)
                            } finally {
                                if (scaledBitmap !== source && !scaledBitmap.isRecycled) {
                                    scaledBitmap.recycle()
                                }
                            }
                            val maskPng = if (pipeline.supportsMask && state.maskHistory.hasOperations) {
                                val alpha = UnifiedMaskRasterizer.rasterize(
                                    history = state.maskHistory,
                                    targetWidth = targetW,
                                    targetHeight = targetH,
                                    dilationPx = state.dilationPx,
                                    featherPx = state.featherPx,
                                )
                                IOPaintExifAndBitmapCodec.encodeAlphaMaskToPngBytes(alpha, targetW, targetH)
                            } else {
                                null
                            }
                            imagePng to maskPng
                        }
                    },
                )

                val decodedResult = withContext(Dispatchers.Default) {
                    IOPaintExifAndBitmapCodec.decodeImageBytesToBitmap(executionResult.outputBytes)
                } ?: throw IllegalStateException("SnapOtter returned image bytes that could not be decoded.")

                if (activeCancellationToken !== cancelToken) {
                    if (!decodedResult.isRecycled) decodedResult.recycle()
                    return@launch
                }

                val previousResult = _uiState.value.resultBitmap
                val previousSource = _uiState.value.sourceBitmap
                _uiState.update { cur ->
                    val upscaledOrResized = decodedResult.width != source.width || decodedResult.height != source.height
                    cur.copy(
                        isProcessing = false,
                        activeJobStatus = null,
                        resultBitmap = decodedResult,
                        resultPipelineName = executionResult.pipelineName,
                        resultTierUsed = executionResult.tierUsedLabel,
                        resultDurationMs = executionResult.durationMs,
                        useZoomSyncedCompare = upscaledOrResized || cur.useZoomSyncedCompare,
                        statusMessage = UiText.StringResource(
                            R.string.snapotter_msg_complete,
                            executionResult.pipelineName,
                            decodedResult.width,
                            decodedResult.height,
                            executionResult.tierUsedLabel
                        ),
                    )
                }
                if (previousResult != null && previousResult !== previousSource && previousResult !== decodedResult && !previousResult.isRecycled) {
                    previousResult.recycle()
                }
                scheduleCheckpoint()
            } catch (_: CancellationException) {
                if (activeCancellationToken === cancelToken) {
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            activeJobStatus = null,
                            statusMessage = UiText.StringResource(R.string.snapotter_msg_cancelled),
                        )
                    }
                }
            } catch (t: Throwable) {
                if (activeCancellationToken === cancelToken) {
                    _uiState.update {
                        it.copy(
                            isProcessing = false,
                            activeJobStatus = null,
                            errorMessage = UserFriendlyErrorMapper.map(t),
                        )
                    }
                }
            } finally {
                if (activeCancellationToken === cancelToken) {
                    activeCancellationToken = null
                }
            }
        }
    }

    fun cancelExecution() {
        activeCancellationToken?.cancel()
    }

    fun applyResultAsNewSource() {
        val state = _uiState.value
        val resultBmp = state.resultBitmap ?: return
        val oldSource = state.sourceBitmap
        _uiState.update { cur ->
            cur.copy(
                sourceBitmap = resultBmp,
                resultBitmap = null,
                maskHistory = UnifiedMaskHistoryState(),
                useZoomSyncedCompare = false,
                statusMessage = UiText.StringResource(
                    R.string.snapotter_msg_applied_source,
                    cur.resultPipelineName.ifBlank {
                        getApplication<Application>().getString(R.string.snapotter_default_result_label)
                    }
                ),
            )
        }
        if (oldSource != null && oldSource !== resultBmp && !oldSource.isRecycled) {
            oldSource.recycle()
        }
        scheduleCheckpoint()
    }

    fun clearResultPreview() {
        val current = _uiState.value
        val oldResult = current.resultBitmap
        val currentSource = current.sourceBitmap
        _uiState.update { cur ->
            cur.copy(
                resultBitmap = null,
                useZoomSyncedCompare = false,
            )
        }
        if (oldResult != null && oldResult !== currentSource && !oldResult.isRecycled) {
            oldResult.recycle()
        }
    }

    fun exportResult() {
        val state = _uiState.value
        val targetBitmap = state.resultBitmap ?: return
        val pipelineName = state.resultPipelineName.ifBlank {
            state.selectedPipeline?.name ?: "SnapOtter"
        }
        val toolSlug = "SnapOtter_${state.selectedPipeline?.id ?: "run"}"
        val startedMs = System.currentTimeMillis()
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, errorMessage = null) }
            runCatching {
                val exported = IOPaintExifAndBitmapCodec.exportIOPaintBitmapNonDestructively(
                    context = getApplication(),
                    exportDestinationManager = exportDestinationManager,
                    bitmap = targetBitmap,
                    sourceUri = state.sourceUri,
                    originalName = state.sourceDisplayName.ifBlank { "snapotter_edit" },
                    format = state.exportFormat,
                    toolLabel = toolSlug,
                    preserveExif = state.preserveExif,
                )
                val app = getApplication<Application>()
                activityHistoryRepository.recordCompleted(
                    category = ActivityCategory.LOCAL_AI,
                    title = app.getString(R.string.snapotter_history_title, pipelineName),
                    subtitle = app.getString(
                        R.string.snapotter_history_sub,
                        targetBitmap.width,
                        targetBitmap.height,
                        state.exportFormat.label
                    ),
                    status = app.getString(R.string.snapotter_status_succeeded),
                    serviceId = RemoteServiceId.SNAPOTTER.id,
                    engineOrTierLabel = state.resultTierUsed.ifBlank { app.getString(R.string.brand_snapotter) },
                    outputUriStrings = listOf(exported.toString()),
                    rerunType = ActivityRerunType.SNAPOTTER_STUDIO,
                    rerunPayload = state.sourceUri?.toString().orEmpty(),
                    durationMs = state.resultDurationMs ?: (System.currentTimeMillis() - startedMs).coerceAtLeast(1L),
                )
                studioDraftManager.clearDraft(StudioDraftDomain.SNAPOTTER_STUDIO)
                exported
            }.fold(
                onSuccess = { exportedUri ->
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            exportedUri = exportedUri,
                            statusMessage = UiText.StringResource(
                                R.string.snapotter_msg_exported,
                                state.exportFormat.label
                            ),
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            errorMessage = UserFriendlyErrorMapper.map(err),
                        )
                    }
                },
            )
        }
    }

    fun resumeSavedDraft() {
        viewModelScope.launch {
            val loaded = studioDraftManager.loadDraft(StudioDraftDomain.SNAPOTTER_STUDIO) ?: return@launch
            val env = loaded.envelope
            val uri = Uri.parse(env.sourceUri)
            val bitmap = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 4096)
            if (bitmap == null) {
                _uiState.update {
                    it.copy(errorMessage = UiText.StringResource(R.string.snapotter_msg_draft_missing))
                }
                return@launch
            }
            val restoredMask = StudioDraftMaskAdapters.toUnifiedMaskHistoryState(
                snapshot = env.maskSnapshot,
                sidecars = loaded.rasterSidecars,
            )
            val params = env.parameters
            val savedPipelineId = params[DRAFT_KEY_PIPELINE_ID]
            val restoredParamValues = params
                .filterKeys { it.startsWith(DRAFT_PARAM_PREFIX) }
                .mapKeys { (k, _) -> k.removePrefix(DRAFT_PARAM_PREFIX) }
            val restoredFormat = params[DRAFT_KEY_EXPORT_FORMAT]
                ?.let { name -> LocalAiExportFormat.entries.firstOrNull { it.name == name } }
            val restoredPreserveExif = params[DRAFT_KEY_PRESERVE_EXIF]?.toBooleanStrictOrNull()
            val restoredFeather = params[DRAFT_KEY_FEATHER_PX]?.toIntOrNull()
            val restoredDilation = params[DRAFT_KEY_DILATION_PX]?.toIntOrNull()

            draftSessionId = env.draftId
            _uiState.update { cur ->
                val oldSource = cur.sourceBitmap
                val matchedPipeline = savedPipelineId?.let { id ->
                    cur.pipelines.firstOrNull { it.id == id }
                } ?: cur.selectedPipeline
                cur.copy(
                    sourceUri = uri,
                    sourceDisplayName = env.sourceDisplayName.ifBlank { resolveDisplayName(uri) },
                    sourceBitmap = bitmap,
                    resultBitmap = null,
                    selectedPipeline = matchedPipeline,
                    paramValues = defaultParamMap(matchedPipeline) + restoredParamValues,
                    maskHistory = restoredMask,
                    exportFormat = restoredFormat ?: cur.exportFormat,
                    preserveExif = restoredPreserveExif ?: cur.preserveExif,
                    featherPx = restoredFeather ?: cur.featherPx,
                    dilationPx = restoredDilation ?: cur.dilationPx,
                    statusMessage = UiText.StringResource(R.string.snapotter_msg_draft_resumed),
                ).also {
                    if (oldSource != null && oldSource !== bitmap && !oldSource.isRecycled) {
                        oldSource.recycle()
                    }
                }
            }
        }
    }

    fun discardSavedDraft() {
        viewModelScope.launch {
            studioDraftManager.clearDraft(StudioDraftDomain.SNAPOTTER_STUDIO)
        }
    }

    private fun scheduleCheckpoint() {
        val state = _uiState.value
        val uri = state.sourceUri ?: return
        val src = state.sourceBitmap ?: return
        val hasParamsEdited = state.paramValues.values.any { it.isNotBlank() }
        if (!state.maskHistory.hasOperations && !hasParamsEdited) return

        val (maskSnapshot, sidecars) = StudioDraftMaskAdapters.toDraftMaskSnapshot(
            history = state.maskHistory,
            sourceWidth = src.width,
            sourceHeight = src.height,
        )
        val paramMap = buildMap<String, String> {
            state.selectedPipeline?.let { put(DRAFT_KEY_PIPELINE_ID, it.id) }
            put(DRAFT_KEY_EXPORT_FORMAT, state.exportFormat.name)
            put(DRAFT_KEY_PRESERVE_EXIF, state.preserveExif.toString())
            put(DRAFT_KEY_FEATHER_PX, state.featherPx.toString())
            put(DRAFT_KEY_DILATION_PX, state.dilationPx.toString())
            state.paramValues.forEach { (k, v) -> put("$DRAFT_PARAM_PREFIX$k", v) }
        }
        val envelope = StudioDraftEnvelope(
            domain = StudioDraftDomain.SNAPOTTER_STUDIO,
            draftId = draftSessionId,
            sourceUri = uri.toString(),
            sourceDisplayName = state.sourceDisplayName,
            pipelineOrModeLabel = state.selectedPipeline?.name ?: "SnapOtter",
            updatedAtEpochMs = System.currentTimeMillis(),
            parameters = paramMap,
            maskSnapshot = maskSnapshot,
            undoDepth = state.maskHistory.operations.size,
            redoDepth = state.maskHistory.undoneOperations.size,
        )
        studioDraftManager.scheduleAutoCheckpoint(
            scope = viewModelScope,
            envelope = envelope,
            rasterSidecars = sidecars,
        )
    }

    private suspend fun resolveDisplayName(uri: Uri): String = withContext(Dispatchers.IO) {
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "snapotter_image.png"
    }

    override fun onCleared() {
        activeCancellationToken?.cancel()
        val state = _uiState.value
        val src = state.sourceBitmap
        val res = state.resultBitmap
        _uiState.update {
            it.copy(
                sourceBitmap = null,
                resultBitmap = null,
                maskHistory = UnifiedMaskHistoryState()
            )
        }
        if (src != null && !src.isRecycled) src.recycle()
        if (res != null && res !== src && !res.isRecycled) res.recycle()
        super.onCleared()
    }

    companion object {
        private const val DRAFT_KEY_PIPELINE_ID = "pipeline_id"
        private const val DRAFT_KEY_EXPORT_FORMAT = "export_format"
        private const val DRAFT_KEY_PRESERVE_EXIF = "preserve_exif"
        private const val DRAFT_KEY_FEATHER_PX = "feather_px"
        private const val DRAFT_KEY_DILATION_PX = "dilation_px"
        private const val DRAFT_PARAM_PREFIX = "param."

        fun factory(
            application: Application,
            snapOtterApiClient: SnapOtterApiClient,
            localAiImageEngine: LocalAiImageEngine,
            modelRepository: LocalAiModelRepository,
            endpointResolver: TwoTierEndpointResolver,
            configRepository: ServerConfigRepository,
            settingsPreferences: AppSettingsPreferences,
            exportDestinationManager: ExportDestinationManager,
            activityHistoryRepository: ActivityHistoryRepository,
            aiVisionCoordinator: AiVisionAndCloudCoordinator,
            studioDraftManager: StudioDraftManager,
            initialUriString: String? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SnapOtterStudioViewModel(
                    application = application,
                    snapOtterApiClient = snapOtterApiClient,
                    localAiImageEngine = localAiImageEngine,
                    modelRepository = modelRepository,
                    endpointResolver = endpointResolver,
                    configRepository = configRepository,
                    settingsPreferences = settingsPreferences,
                    exportDestinationManager = exportDestinationManager,
                    activityHistoryRepository = activityHistoryRepository,
                    aiVisionCoordinator = aiVisionCoordinator,
                    studioDraftManager = studioDraftManager,
                    initialUriString = initialUriString,
                ) as T
            }
        }
    }
}
