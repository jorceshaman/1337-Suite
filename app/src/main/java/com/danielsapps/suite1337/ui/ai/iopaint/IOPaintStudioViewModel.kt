package com.danielsapps.suite1337.ui.ai.iopaint

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintApiClient
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintBatchItemSpec
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintBatchJobSpec
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintBatchOperation
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintExifAndBitmapCodec
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintHdStrategy
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintInpaintParams
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintModelInfo
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintPluginKind
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintPowerPaintTask
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintServerCapabilities
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintStudioMode
import com.danielsapps.suite1337.core.ai.iopaint.OutpaintPadding
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.masking.MaskOperation
import com.danielsapps.suite1337.core.ai.masking.MaskTool
import com.danielsapps.suite1337.core.ai.masking.NormalizedMaskRect
import com.danielsapps.suite1337.core.ai.masking.NormalizedPoint
import com.danielsapps.suite1337.core.ai.masking.RasterCombineMode
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskRasterizer
import com.danielsapps.suite1337.core.ai.privacy.AiProviderBadgeInfo
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.drafts.StudioDraftDomain
import com.danielsapps.suite1337.core.drafts.StudioDraftEnvelope
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.drafts.StudioDraftMaskAdapters
import com.danielsapps.suite1337.core.drafts.StudioDraftSummary
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class IOPaintSmartSelectBackend(val label: String, @StringRes val labelRes: Int) {
    LOCAL_MOBILESAM("Offline MobileSAM", R.string.iopaint_smart_local),
    SERVER_INTERACTIVE_SEG("Server InteractiveSeg", R.string.iopaint_smart_server)
}

data class IOPaintQueuedPhotoItem(
    val uri: Uri,
    val displayName: String
)

data class IOPaintStudioUiState(
    val serviceConfig: RemoteServiceConfig = RemoteServiceConfig(serviceId = RemoteServiceId.IOPAINT),
    val endpointSnapshot: EndpointResolutionSnapshot? = null,
    val quotaSnapshot: ServiceQuotaSnapshot? = null,
    val serverCapabilities: IOPaintServerCapabilities = IOPaintServerCapabilities(),
    val isRefreshingCapabilities: Boolean = false,
    val capabilitiesError: UiText? = null,
    val activeMode: IOPaintStudioMode = IOPaintStudioMode.OBJECT_REMOVAL,
    val sourceUri: Uri? = null,
    val sourceDisplayName: String = "photo",
    val sourcePreviewBitmap: Bitmap? = null,
    val resultPreviewBitmap: Bitmap? = null,
    val maskHistory: UnifiedMaskHistoryState = UnifiedMaskHistoryState(),
    val activeMaskTool: MaskTool = MaskTool.BRUSH,
    val brushRadiusNormalized: Float = 0.045f,
    val maskFeatherPx: Int = 6,
    val maskDilationPx: Int = 8,
    val smartSelectBackend: IOPaintSmartSelectBackend = IOPaintSmartSelectBackend.LOCAL_MOBILESAM,
    val isLocalSamInstalled: Boolean = false,
    val smartSelectPositiveMode: Boolean = true,
    // Prompt & Diffusion controls
    val prompt: String = "",
    val negativePrompt: String = "",
    val seedInput: String = "-1",
    val lastUsedSeed: Long? = null,
    val steps: Int = 28,
    val guidanceScale: Float = 7.5f,
    val sdStrength: Float = 0.85f,
    val selectedSampler: String = "DPM++ 2M Karras",
    val hdStrategy: IOPaintHdStrategy = IOPaintHdStrategy.CROP,
    val hdResizeLimit: Int = 1280,
    val hdCropMargin: Int = 128,
    val hdCropTriggerSize: Int = 800,
    val powerPaintTask: IOPaintPowerPaintTask = IOPaintPowerPaintTask.TEXT_GUIDED,
    // Outpaint controls
    val outpaintTopPx: Int = 0,
    val outpaintBottomPx: Int = 0,
    val outpaintLeftPx: Int = 128,
    val outpaintRightPx: Int = 128,
    // Plugin controls
    val selectedRemoveBgModel: String? = null,
    val selectedRealEsrganModel: String? = null,
    val realEsrganScale: Float = 2.0f,
    // Batch Queue composer
    val batchItems: List<IOPaintQueuedPhotoItem> = emptyList(),
    val batchOperation: IOPaintBatchOperation = IOPaintBatchOperation.OBJECT_REMOVAL,
    val batchExportFormat: LocalAiExportFormat = LocalAiExportFormat.PNG,
    // Export & EXIF
    val preserveExifMetadata: Boolean = true,
    val lastExportedUri: Uri? = null,
    // Runtime status
    val isBusy: Boolean = false,
    val isSwitchingModel: Boolean = false,
    val isRefiningPrompt: Boolean = false,
    val canRefinePromptWithLlm: Boolean = false,
    val activePrivacyBadge: AiProviderBadgeInfo = CloudAiPrivacyGuard.badgeFor(RemoteServiceId.IOPAINT, null),
    val progressMessage: UiText? = null,
    val lastInferenceSummary: UiText? = null,
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null,
    val pendingDraftSummary: StudioDraftSummary? = null
) {
    val isServerConfigured: Boolean
        get() = serviceConfig.isEnabled && serviceConfig.hasSavedCredentials

    val isServerReachable: Boolean
        get() = endpointSnapshot?.state?.isReachable == true

    val activeModel: IOPaintModelInfo?
        get() = serverCapabilities.activeModel

    val isSmartSelectReadyForSelectedBackend: Boolean
        get() = when (smartSelectBackend) {
            IOPaintSmartSelectBackend.LOCAL_MOBILESAM -> isLocalSamInstalled
            IOPaintSmartSelectBackend.SERVER_INTERACTIVE_SEG ->
                isServerConfigured && serverCapabilities.hasInteractiveSeg
        }

    val outpaintPadding: OutpaintPadding
        get() = OutpaintPadding(
            topPx = outpaintTopPx,
            bottomPx = outpaintBottomPx,
            leftPx = outpaintLeftPx,
            rightPx = outpaintRightPx
        )
}

class IOPaintStudioViewModel(
    private val appContext: Context,
    private val iopaintApiClient: IOPaintApiClient,
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val localAiModelRepository: LocalAiModelRepository,
    private val localAiImageEngine: LocalAiImageEngine,
    private val exportDestinationManager: ExportDestinationManager,
    private val jobQueueRepository: JobQueueRepository,
    private val activityHistoryRepository: ActivityHistoryRepository? = null,
    private val aiCoordinator: AiVisionAndCloudCoordinator? = null,
    private val studioDraftManager: StudioDraftManager? = null,
    initialPhotoUri: Uri? = null,
    defaultExportFormat: LocalAiExportFormat = LocalAiExportFormat.PNG
) : ViewModel() {

    private val internalState = MutableStateFlow(
        IOPaintStudioUiState(batchExportFormat = defaultExportFormat)
    )
    private var activeCancellationToken: RemoteAiCancellationToken? = null
    private var activeOperationJob: Job? = null
    private val smartSelectPositivePts = mutableListOf<Pair<Float, Float>>()
    private val smartSelectNegativePts = mutableListOf<Pair<Float, Float>>()
    private var suppressNextDraftCheckpoint = false

    val uiState: StateFlow<IOPaintStudioUiState> = combine(
        internalState,
        serverConfigRepository.configsFlow,
        endpointResolver.statesFlow,
        quotaMonitor.quotas,
        localAiModelRepository.availableCapabilities,
        aiCoordinator?.observeAvailableTargets() ?: flowOf<List<AiExecutionTarget>>(emptyList()),
        studioDraftManager?.observeDraftSummary(StudioDraftDomain.IOPAINT_STUDIO) ?: flowOf(null)
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        val base = arr[0] as IOPaintStudioUiState
        @Suppress("UNCHECKED_CAST")
        val configs = arr[1] as Map<RemoteServiceId, RemoteServiceConfig>
        @Suppress("UNCHECKED_CAST")
        val snapshots = arr[2] as Map<RemoteServiceId, EndpointResolutionSnapshot>
        @Suppress("UNCHECKED_CAST")
        val quotas = arr[3] as List<ServiceQuotaSnapshot>
        @Suppress("UNCHECKED_CAST")
        val localCaps = arr[4] as Set<LocalAiCapability>
        @Suppress("UNCHECKED_CAST")
        val llmTargets = arr[5] as List<AiExecutionTarget>
        val pendingDraft = arr[6] as StudioDraftSummary?

        val ioConfig = configs[RemoteServiceId.IOPAINT] ?: RemoteServiceConfig(serviceId = RemoteServiceId.IOPAINT)
        val ioSnapshot = snapshots[RemoteServiceId.IOPAINT]
        val ioQuota = quotas.firstOrNull { it.serviceId == RemoteServiceId.IOPAINT }
        val hasLocalSam = LocalAiCapability.SMART_TAP_SELECT in localCaps
        val hasLlm = llmTargets.any { it != AiExecutionTarget.ON_DEVICE }
        base.copy(
            serviceConfig = ioConfig,
            endpointSnapshot = ioSnapshot,
            quotaSnapshot = ioQuota,
            isLocalSamInstalled = hasLocalSam,
            canRefinePromptWithLlm = hasLlm,
            pendingDraftSummary = pendingDraft,
            activePrivacyBadge = CloudAiPrivacyGuard.badgeFor(
                serviceId = RemoteServiceId.IOPAINT,
                tierState = ioSnapshot?.state,
                modelName = base.activeModel?.name.orEmpty()
            )
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = IOPaintStudioUiState()
    )

    init {
        if (initialPhotoUri != null) {
            setSourcePhoto(initialPhotoUri)
        }
        refreshServerCapabilities()
    }

    fun clearTransientMessages() {
        internalState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    fun cancelActiveOperation() {
        activeCancellationToken?.cancel()
        activeCancellationToken = null
        activeOperationJob?.cancel()
        activeOperationJob = null
        internalState.update {
            it.copy(
                isBusy = false,
                isSwitchingModel = false,
                isRefiningPrompt = false,
                progressMessage = null,
                statusMessage = UiText.StringResource(R.string.iopaint_msg_cancelled)
            )
        }
    }

    fun selectMode(mode: IOPaintStudioMode) {
        internalState.update { it.copy(activeMode = mode, errorMessage = null) }
    }

    fun setSourcePhoto(uri: Uri) {
        if (studioDraftManager != null) {
            observeDraftAutoCheckpointIfNeeded()
        }
        smartSelectPositivePts.clear()
        smartSelectNegativePts.clear()
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(R.string.iopaint_prog_loading_preview),
                    errorMessage = null
                )
            }
            val bmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 2048)
            val name = withContext(Dispatchers.IO) { resolveDisplayName(uri) }
            if (bmp == null) {
                internalState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        errorMessage = UiText.StringResource(R.string.iopaint_msg_decode_failed)
                    )
                }
            } else {
                internalState.update {
                    it.copy(
                        sourceUri = uri,
                        sourceDisplayName = name,
                        sourcePreviewBitmap = bmp,
                        resultPreviewBitmap = null,
                        maskHistory = UnifiedMaskHistoryState(),
                        lastExportedUri = null,
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = UiText.StringResource(
                            R.string.iopaint_msg_loaded_photo,
                            name,
                            bmp.width,
                            bmp.height
                        )
                    )
                }
            }
        }
    }

    fun useResultAsNewSource() {
        val resBmp = internalState.value.resultPreviewBitmap ?: return
        val copy = resBmp.config?.let { resBmp.copy(it, true) } ?: resBmp.copy(Bitmap.Config.ARGB_8888, true)
        smartSelectPositivePts.clear()
        smartSelectNegativePts.clear()
        internalState.update {
            it.copy(
                sourcePreviewBitmap = copy,
                resultPreviewBitmap = null,
                maskHistory = UnifiedMaskHistoryState(),
                statusMessage = UiText.StringResource(R.string.iopaint_msg_chained_result)
            )
        }
    }

    // -------------------------------------------------------------------------
    // Server Capabilities & Dynamic Model Switching
    // -------------------------------------------------------------------------

    fun retryEndpointNow() {
        viewModelScope.launch {
            endpointResolver.resolve(RemoteServiceId.IOPAINT)
            refreshServerCapabilities()
        }
    }

    fun recheckLocalTier1() {
        viewModelScope.launch {
            endpointResolver.recheckLocalTier1(RemoteServiceId.IOPAINT)
            refreshServerCapabilities()
        }
    }

    fun refreshServerCapabilities() {
        viewModelScope.launch {
            val cfg = serverConfigRepository.getConfig(RemoteServiceId.IOPAINT)
            if (!cfg.isEnabled || !cfg.hasSavedCredentials) {
                internalState.update {
                    it.copy(
                        isRefreshingCapabilities = false,
                        capabilitiesError = null
                    )
                }
                return@launch
            }
            internalState.update {
                it.copy(isRefreshingCapabilities = true, capabilitiesError = null)
            }
            runCatching {
                iopaintApiClient.fetchServerCapabilities()
            }.onSuccess { caps ->
                internalState.update { s ->
                    val defaultSampler = caps.samplers.firstOrNull {
                        it.equals(s.selectedSampler, ignoreCase = true)
                    } ?: caps.samplers.firstOrNull() ?: s.selectedSampler

                    val defaultRemoveBg = s.selectedRemoveBgModel
                        ?.takeIf { it in caps.removeBgModels }
                        ?: caps.removeBgModel
                        ?: caps.removeBgModels.firstOrNull()

                    val defaultEsrgan = s.selectedRealEsrganModel
                        ?.takeIf { it in caps.realesrganModels }
                        ?: caps.realesrganModel
                        ?: caps.realesrganModels.firstOrNull()

                    val preferredSmartBackend = when {
                        caps.hasInteractiveSeg && !s.isLocalSamInstalled ->
                            IOPaintSmartSelectBackend.SERVER_INTERACTIVE_SEG
                        else -> s.smartSelectBackend
                    }

                    s.copy(
                        serverCapabilities = caps,
                        selectedSampler = defaultSampler,
                        selectedRemoveBgModel = defaultRemoveBg,
                        selectedRealEsrganModel = defaultEsrgan,
                        smartSelectBackend = preferredSmartBackend,
                        isRefreshingCapabilities = false,
                        capabilitiesError = null
                    )
                }
            }.onFailure { err ->
                internalState.update {
                    it.copy(
                        isRefreshingCapabilities = false,
                        capabilitiesError = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun switchServerModel(modelName: String) {
        activeCancellationToken?.cancel()
        activeOperationJob?.cancel()
        val token = RemoteAiCancellationToken().also { activeCancellationToken = it }
        activeOperationJob = viewModelScope.launch {
            internalState.update {
                it.copy(
                    isSwitchingModel = true,
                    errorMessage = null,
                    statusMessage = UiText.StringResource(R.string.iopaint_msg_switching_model, modelName)
                )
            }
            try {
                iopaintApiClient.switchModel(modelName = modelName, cancellationToken = token)
                if (activeCancellationToken !== token) return@launch
                refreshServerCapabilities()
                internalState.update {
                    it.copy(
                        isSwitchingModel = false,
                        statusMessage = UiText.StringResource(R.string.iopaint_msg_switched_model, modelName)
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (activeCancellationToken === token) {
                    internalState.update {
                        it.copy(
                            isSwitchingModel = false,
                            errorMessage = UserFriendlyErrorMapper.map(err)
                        )
                    }
                }
            } finally {
                if (activeCancellationToken === token) {
                    activeCancellationToken = null
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // UnifiedMaskingCanvas Controls
    // -------------------------------------------------------------------------

    fun selectMaskTool(tool: MaskTool) {
        internalState.update { it.copy(activeMaskTool = tool) }
    }

    fun setBrushRadiusNormalized(radius: Float) {
        internalState.update { it.copy(brushRadiusNormalized = radius.coerceIn(0.01f, 0.14f)) }
    }

    fun setMaskFeatherPx(px: Int) {
        internalState.update { it.copy(maskFeatherPx = px.coerceIn(0, 32)) }
    }

    fun setMaskDilationPx(px: Int) {
        internalState.update { it.copy(maskDilationPx = px.coerceIn(0, 48)) }
    }

    fun setSmartSelectBackend(backend: IOPaintSmartSelectBackend) {
        smartSelectPositivePts.clear()
        smartSelectNegativePts.clear()
        internalState.update { it.copy(smartSelectBackend = backend) }
    }

    fun setSmartSelectPositiveMode(positive: Boolean) {
        internalState.update { it.copy(smartSelectPositiveMode = positive) }
    }

    fun commitMaskOperation(operation: MaskOperation) {
        internalState.update { s -> s.copy(maskHistory = s.maskHistory.push(operation)) }
    }

    fun undoMask() {
        internalState.update { s -> s.copy(maskHistory = s.maskHistory.undo()) }
    }

    fun redoMask() {
        internalState.update { s -> s.copy(maskHistory = s.maskHistory.redo()) }
    }

    fun invertMask() {
        internalState.update { s -> s.copy(maskHistory = s.maskHistory.invert()) }
    }

    fun clearMask() {
        smartSelectPositivePts.clear()
        smartSelectNegativePts.clear()
        internalState.update { s -> s.copy(maskHistory = s.maskHistory.clear()) }
    }

    fun runSmartSelectTap(normalizedX: Float, normalizedY: Float, isPositive: Boolean) {
        val state = internalState.value
        val srcBmp = state.sourcePreviewBitmap ?: return
        val point = normalizedX.coerceIn(0f, 1f) to normalizedY.coerceIn(0f, 1f)

        viewModelScope.launch {
            when (state.smartSelectBackend) {
                IOPaintSmartSelectBackend.LOCAL_MOBILESAM -> {
                    val uri = state.sourceUri ?: return@launch
                    internalState.update {
                        it.copy(
                            isBusy = true,
                            progressMessage = UiText.StringResource(
                                if (isPositive) R.string.iopaint_prog_sam_select else R.string.iopaint_prog_sam_refine
                            ),
                            errorMessage = null
                        )
                    }
                    val res = if (isPositive) {
                        smartSelectPositivePts.add(point)
                        localAiImageEngine.tapSelectMask(
                            photoUri = uri,
                            positivePoints = listOf(point)
                        )
                    } else {
                        smartSelectNegativePts.add(point)
                        if (smartSelectPositivePts.isNotEmpty()) {
                            localAiImageEngine.tapSelectMask(
                                photoUri = uri,
                                positivePoints = smartSelectPositivePts.toList(),
                                negativePoints = smartSelectNegativePts.toList()
                            )
                        } else {
                            localAiImageEngine.tapSelectMask(
                                photoUri = uri,
                                positivePoints = listOf(point)
                            )
                        }
                    }
                    res.onSuccess { sam ->
                        val combineMode = when {
                            isPositive -> RasterCombineMode.UNION
                            smartSelectPositivePts.isNotEmpty() -> RasterCombineMode.REPLACE
                            else -> RasterCombineMode.SUBTRACT
                        }
                        val op = MaskOperation.RasterMask(
                            width = sam.maskWidth,
                            height = sam.maskHeight,
                            alpha = sam.alphaMask,
                            combineMode = combineMode,
                            sourceLabel = sam.modelName
                        )
                        internalState.update {
                            it.copy(
                                maskHistory = it.maskHistory.push(op),
                                isBusy = false,
                                progressMessage = null,
                                lastInferenceSummary = UiText.StringResource(
                                    R.string.iopaint_summary_tap_ms,
                                    sam.modelName,
                                    sam.inferenceMs
                                )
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

                IOPaintSmartSelectBackend.SERVER_INTERACTIVE_SEG -> {
                    val pluginName = state.serverCapabilities.pluginFor(IOPaintPluginKind.INTERACTIVE_SEG)?.name
                        ?: IOPaintPluginKind.INTERACTIVE_SEG.defaultApiName
                    activeCancellationToken?.cancel()
                    activeOperationJob?.cancel()
                    val token = RemoteAiCancellationToken().also { activeCancellationToken = it }
                    internalState.update {
                        it.copy(
                            isBusy = true,
                            progressMessage = UiText.StringResource(R.string.iopaint_prog_server_seg),
                            errorMessage = null
                        )
                    }
                    if (isPositive) {
                        smartSelectPositivePts.add(point)
                    } else {
                        smartSelectNegativePts.add(point)
                    }
                    val clicks = buildList {
                        smartSelectPositivePts.forEach { (x, y) ->
                            add(NormalizedPoint(x, y) to true)
                        }
                        smartSelectNegativePts.forEach { (x, y) ->
                            add(NormalizedPoint(x, y) to false)
                        }
                    }.ifEmpty {
                        listOf(NormalizedPoint(point.first, point.second) to isPositive)
                    }

                    try {
                        val (w, h, alpha) = iopaintApiClient.runInteractiveSegMask(
                            pluginName = pluginName,
                            sourceBitmap = srcBmp,
                            clicksNormalized = clicks,
                            sourcePathOrUri = state.sourceUri?.toString(),
                            cancellationToken = token
                        )
                        if (activeCancellationToken !== token) return@launch
                        val op = MaskOperation.RasterMask(
                            width = w,
                            height = h,
                            alpha = alpha,
                            combineMode = if (isPositive && smartSelectNegativePts.isEmpty()) {
                                RasterCombineMode.UNION
                            } else {
                                RasterCombineMode.REPLACE
                            },
                            sourceLabel = pluginName
                        )
                        internalState.update {
                            it.copy(
                                maskHistory = it.maskHistory.push(op),
                                isBusy = false,
                                progressMessage = null,
                                lastInferenceSummary = UiText.StringResource(
                                    R.string.iopaint_summary_seg_clicks,
                                    pluginName,
                                    clicks.size
                                )
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        if (activeCancellationToken === token) {
                            internalState.update {
                                it.copy(
                                    isBusy = false,
                                    progressMessage = null,
                                    errorMessage = UserFriendlyErrorMapper.map(err)
                                )
                            }
                        }
                    } finally {
                        if (activeCancellationToken === token) {
                            activeCancellationToken = null
                        }
                    }
                }
            }
        }
    }

    fun runSmartSelectBox(boxRect: NormalizedMaskRect) {
        val state = internalState.value
        val uri = state.sourceUri ?: return
        if (!state.isLocalSamInstalled) {
            commitMaskOperation(MaskOperation.Box(boxRect.normalized(), isEraser = false))
            return
        }
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(R.string.iopaint_prog_sam_box),
                    errorMessage = null
                )
            }
            localAiImageEngine.tapSelectMask(
                photoUri = uri,
                positivePoints = emptyList(),
                negativePoints = emptyList(),
                boxPromptNormalized = boxRect.normalized()
            ).onSuccess { sam ->
                val op = MaskOperation.RasterMask(
                    width = sam.maskWidth,
                    height = sam.maskHeight,
                    alpha = sam.alphaMask,
                    combineMode = RasterCombineMode.UNION,
                    sourceLabel = "${sam.modelName} Box"
                )
                internalState.update {
                    it.copy(
                        maskHistory = it.maskHistory.push(op),
                        isBusy = false,
                        progressMessage = null,
                        lastInferenceSummary = UiText.StringResource(
                            R.string.iopaint_summary_box_ms,
                            sam.modelName,
                            sam.inferenceMs
                        )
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

    // -------------------------------------------------------------------------
    // Prompt, Inpaint & Outpaint Parameter Setters
    // -------------------------------------------------------------------------

    fun setPrompt(value: String) = internalState.update { it.copy(prompt = value) }
    fun setNegativePrompt(value: String) = internalState.update { it.copy(negativePrompt = value) }

    fun applyExternalPrompt(positive: String, negative: String) {
        internalState.update {
            it.copy(
                prompt = positive,
                negativePrompt = if (negative.isNotBlank()) negative else it.negativePrompt,
                activeMode = IOPaintStudioMode.GUIDED_INPAINT
            )
        }
    }

    fun refinePromptWithLlm() {
        val coord = aiCoordinator ?: return
        val draft = internalState.value.prompt.trim()
        if (draft.isBlank()) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.iopaint_msg_enter_prompt_refine)) }
            return
        }
        viewModelScope.launch {
            val targets = coord.getAvailableTargets().filter { it != AiExecutionTarget.ON_DEVICE }
            val chosen = targets.firstOrNull { it == AiExecutionTarget.SELF_HOSTED_LLM } ?: targets.firstOrNull()
            if (chosen == null) {
                internalState.update {
                    it.copy(errorMessage = UiText.StringResource(R.string.iopaint_msg_configure_llm))
                }
                return@launch
            }
            internalState.update {
                it.copy(
                    isRefiningPrompt = true,
                    progressMessage = UiText.StringResource(
                        R.string.iopaint_prog_refine_llm,
                        UiText.StringResource(chosen.labelRes)
                    ),
                    errorMessage = null
                )
            }
            runCatching {
                coord.refineDiffusionPrompt(
                    target = chosen,
                    draftPrompt = draft,
                    toolContext = "IOPaint ${internalState.value.activeMode.name}",
                    negativeHint = internalState.value.negativePrompt
                )
            }.onSuccess { refined ->
                internalState.update {
                    it.copy(
                        prompt = refined.positivePrompt,
                        negativePrompt = refined.negativePrompt.ifBlank { it.negativePrompt },
                        isRefiningPrompt = false,
                        progressMessage = null,
                        statusMessage = UiText.StringResource(
                            R.string.iopaint_msg_refined_llm,
                            refined.badge.titleUiText ?: UiText.DynamicString(refined.badge.title)
                        )
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                internalState.update {
                    it.copy(
                        isRefiningPrompt = false,
                        progressMessage = null,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }
    fun setSeedInput(value: String) = internalState.update { it.copy(seedInput = value) }
    fun useLastSeed() {
        val last = internalState.value.lastUsedSeed ?: return
        internalState.update { it.copy(seedInput = last.toString()) }
    }
    fun setSteps(steps: Int) = internalState.update { it.copy(steps = steps.coerceIn(4, 80)) }
    fun setGuidanceScale(cfg: Float) = internalState.update { it.copy(guidanceScale = cfg.coerceIn(1f, 20f)) }
    fun setSdStrength(strength: Float) = internalState.update { it.copy(sdStrength = strength.coerceIn(0.1f, 1.0f)) }
    fun setSelectedSampler(sampler: String) = internalState.update { it.copy(selectedSampler = sampler) }
    fun setHdStrategy(strategy: IOPaintHdStrategy) = internalState.update { it.copy(hdStrategy = strategy) }
    fun setHdResizeLimit(limit: Int) = internalState.update { it.copy(hdResizeLimit = limit.coerceIn(512, 4096)) }
    fun setHdCropMargin(margin: Int) = internalState.update { it.copy(hdCropMargin = margin.coerceIn(32, 512)) }
    fun setPowerPaintTask(task: IOPaintPowerPaintTask) = internalState.update { it.copy(powerPaintTask = task) }
    fun setOutpaintPadding(top: Int? = null, bottom: Int? = null, left: Int? = null, right: Int? = null) {
        internalState.update { s ->
            s.copy(
                outpaintTopPx = (top ?: s.outpaintTopPx).coerceIn(0, 1024),
                outpaintBottomPx = (bottom ?: s.outpaintBottomPx).coerceIn(0, 1024),
                outpaintLeftPx = (left ?: s.outpaintLeftPx).coerceIn(0, 1024),
                outpaintRightPx = (right ?: s.outpaintRightPx).coerceIn(0, 1024)
            )
        }
    }
    fun applyUniformOutpaintPadding(px: Int) = setOutpaintPadding(px, px, px, px)
    fun setSelectedRemoveBgModel(name: String) = internalState.update { it.copy(selectedRemoveBgModel = name) }
    fun setSelectedRealEsrganModel(name: String) = internalState.update { it.copy(selectedRealEsrganModel = name) }
    fun setRealEsrganScale(scale: Float) = internalState.update { it.copy(realEsrganScale = scale.coerceIn(2f, 4f)) }
    fun setPreserveExifMetadata(preserve: Boolean) = internalState.update { it.copy(preserveExifMetadata = preserve) }

    // -------------------------------------------------------------------------
    // Execute Inpaint / Object Removal / Outpaint / Server Plugins
    // -------------------------------------------------------------------------

    fun runObjectRemoval() {
        val state = internalState.value
        if (!state.maskHistory.hasOperations) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.iopaint_msg_mask_required_erase)) }
            return
        }
        val effectiveParams = buildParamsFromState(state).copy(
            prompt = if (state.activeModel?.supportsPromptGuidance == true && state.prompt.isBlank()) {
                ""
            } else {
                state.prompt
            },
            powerPaintTask = IOPaintPowerPaintTask.OBJECT_REMOVE
        )
        executeInpaintInternal(
            label = UiText.StringResource(
                R.string.iopaint_prog_erasing,
                state.activeModel?.name ?: UiText.StringResource(R.string.iopaint_default_server_model)
            ),
            params = effectiveParams,
            outpaintPadding = null
        )
    }

    fun runGuidedInpaint() {
        val state = internalState.value
        if (!state.maskHistory.hasOperations) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.iopaint_msg_mask_required_inpaint)) }
            return
        }
        executeInpaintInternal(
            label = UiText.StringResource(
                R.string.iopaint_prog_inpainting,
                state.activeModel?.name ?: UiText.StringResource(R.string.iopaint_default_server_model)
            ),
            params = buildParamsFromState(state),
            outpaintPadding = null
        )
    }

    fun runOutpaint() {
        val state = internalState.value
        val padding = state.outpaintPadding
        if (!padding.hasAnyExpansion) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.iopaint_msg_outpaint_border_required)) }
            return
        }
        val params = buildParamsFromState(state).copy(
            powerPaintTask = IOPaintPowerPaintTask.OUTPAINT
        )
        executeInpaintInternal(
            label = UiText.StringResource(
                R.string.iopaint_prog_outpainting,
                state.activeModel?.name ?: UiText.StringResource(R.string.iopaint_default_server_model)
            ),
            params = params,
            outpaintPadding = padding
        )
    }

    private fun executeInpaintInternal(
        label: UiText,
        params: IOPaintInpaintParams,
        outpaintPadding: OutpaintPadding?
    ) {
        val state = internalState.value
        val sourceUri = state.sourceUri
        val fallbackBmp = state.sourcePreviewBitmap ?: return
        activeCancellationToken?.cancel()
        activeOperationJob?.cancel()
        val token = RemoteAiCancellationToken().also { activeCancellationToken = it }

        activeOperationJob = viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = label,
                    errorMessage = null
                )
            }
            val fullResSrc = sourceUri?.let { localAiImageEngine.loadBitmapFromUri(it, maxEdgePx = 4096) }
            val inputBmp = fullResSrc ?: fallbackBmp
            try {
                val activeSupportsExtender = state.activeModel?.supportsOutpainting ?: false
                val response = iopaintApiClient.inpaintBitmap(
                    sourceBitmap = inputBmp,
                    maskHistory = state.maskHistory,
                    dilationPx = state.maskDilationPx,
                    featherPx = state.maskFeatherPx,
                    params = params,
                    outpaintPadding = outpaintPadding,
                    activeModelSupportsExtender = activeSupportsExtender,
                    sourcePathOrUri = sourceUri?.toString(),
                    cancellationToken = token
                )
                val decoded = withContext(Dispatchers.Default) {
                    IOPaintExifAndBitmapCodec.decodeImageBytesToBitmap(response.imageBytes)
                } ?: throw IllegalStateException("IOPaint returned unreadable image bytes.")
                if (activeCancellationToken !== token) {
                    if (!decoded.isRecycled) decoded.recycle()
                    return@launch
                }

                val seedSuffix = response.usedSeed?.let {
                    appContext.getString(R.string.iopaint_summary_seed_suffix, it)
                }.orEmpty()
                internalState.update {
                    it.copy(
                        resultPreviewBitmap = decoded,
                        lastUsedSeed = response.usedSeed ?: it.lastUsedSeed,
                        isBusy = false,
                        progressMessage = null,
                        lastInferenceSummary = UiText.StringResource(
                            R.string.iopaint_summary_pass,
                            response.resolvedTier.label,
                            decoded.width,
                            decoded.height,
                            response.elapsedMs,
                            seedSuffix
                        ),
                        statusMessage = UiText.StringResource(R.string.iopaint_msg_pass_finished)
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (activeCancellationToken === token) {
                    internalState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            errorMessage = UserFriendlyErrorMapper.map(err)
                        )
                    }
                }
            } finally {
                if (activeCancellationToken === token) {
                    activeCancellationToken = null
                }
                if (fullResSrc != null && fullResSrc !== fallbackBmp && !fullResSrc.isRecycled) {
                    fullResSrc.recycle()
                }
            }
        }
    }

    fun runServerPlugin(pluginKind: IOPaintPluginKind) {
        val state = internalState.value
        val sourceUri = state.sourceUri
        val fallbackBmp = state.sourcePreviewBitmap ?: return
        val serverPlugin = state.serverCapabilities.pluginFor(pluginKind)
        val pluginName = serverPlugin?.name ?: pluginKind.defaultApiName
        val (modelOverride, scaleOverride) = when (pluginKind) {
            IOPaintPluginKind.REMOVE_BG -> state.selectedRemoveBgModel to 1.0f
            IOPaintPluginKind.REALESRGAN -> state.selectedRealEsrganModel to state.realEsrganScale
            else -> null to 1.0f
        }
        activeCancellationToken?.cancel()
        activeOperationJob?.cancel()
        val token = RemoteAiCancellationToken().also { activeCancellationToken = it }

        activeOperationJob = viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(R.string.iopaint_prog_plugin, pluginName),
                    errorMessage = null
                )
            }
            val fullResSrc = sourceUri?.let { localAiImageEngine.loadBitmapFromUri(it, maxEdgePx = 4096) }
            val inputBmp = fullResSrc ?: fallbackBmp
            try {
                val response = iopaintApiClient.runPluginGenImage(
                    pluginName = pluginName,
                    sourceBitmap = inputBmp,
                    scale = scaleOverride,
                    modelName = modelOverride,
                    sourcePathOrUri = sourceUri?.toString(),
                    cancellationToken = token
                )
                val decoded = withContext(Dispatchers.Default) {
                    IOPaintExifAndBitmapCodec.decodeImageBytesToBitmap(response.imageBytes)
                } ?: throw IllegalStateException("IOPaint plugin $pluginName returned unreadable image bytes.")
                if (activeCancellationToken !== token) {
                    if (!decoded.isRecycled) decoded.recycle()
                    return@launch
                }

                internalState.update {
                    it.copy(
                        resultPreviewBitmap = decoded,
                        isBusy = false,
                        progressMessage = null,
                        lastInferenceSummary = UiText.StringResource(
                            R.string.iopaint_summary_plugin,
                            pluginName,
                            response.resolvedTier.label,
                            decoded.width,
                            decoded.height,
                            response.elapsedMs
                        ),
                        statusMessage = UiText.StringResource(R.string.iopaint_msg_plugin_done, pluginName)
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (activeCancellationToken === token) {
                    internalState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            errorMessage = UserFriendlyErrorMapper.map(err)
                        )
                    }
                }
            } finally {
                if (activeCancellationToken === token) {
                    activeCancellationToken = null
                }
                if (fullResSrc != null && fullResSrc !== fallbackBmp && !fullResSrc.isRecycled) {
                    fullResSrc.recycle()
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Export & Layer Editor Handoff
    // -------------------------------------------------------------------------

    fun prepareResultLayerForEditor(onReady: (Uri) -> Unit) {
        val resultBmp = internalState.value.resultPreviewBitmap ?: return
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(R.string.iopaint_prog_prep_layer),
                    errorMessage = null
                )
            }
            runCatching {
                val file = localAiImageEngine.saveBitmapToTempCutoutFile(
                    bitmap = resultBmp,
                    prefix = "iopaint_cutout"
                )
                Uri.fromFile(file)
            }.onSuccess { layerUri ->
                internalState.update { it.copy(isBusy = false, progressMessage = null) }
                onReady(layerUri)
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

    fun exportResult(format: LocalAiExportFormat) {
        val state = internalState.value
        val resultBmp = state.resultPreviewBitmap ?: return
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(R.string.iopaint_prog_saving_fmt, format.label),
                    errorMessage = null
                )
            }
            runCatching {
                IOPaintExifAndBitmapCodec.exportIOPaintBitmapNonDestructively(
                    context = appContext,
                    exportDestinationManager = exportDestinationManager,
                    bitmap = resultBmp,
                    sourceUri = state.sourceUri,
                    originalName = state.sourceDisplayName,
                    format = format,
                    toolLabel = "iopaint_${state.activeMode.name.lowercase()}",
                    preserveExif = state.preserveExifMetadata
                )
            }.onSuccess { exportedUri ->
                val exifTag = UiText.StringResource(
                    if (state.preserveExifMetadata) R.string.iopaint_exif_preserved else R.string.iopaint_exif_stripped
                )
                val exifTagStr = exifTag.asString(appContext)
                internalState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        lastExportedUri = exportedUri,
                        statusMessage = UiText.StringResource(
                            R.string.iopaint_msg_saved_fmt,
                            format.extension.uppercase(),
                            exifTag
                        )
                    )
                }
                runCatching {
                    activityHistoryRepository?.recordCompleted(
                        category = ActivityCategory.LOCAL_AI,
                        title = appContext.getString(
                            R.string.iopaint_history_title,
                            state.activeMode.label,
                            state.sourceDisplayName
                        ),
                        subtitle = appContext.getString(
                            R.string.iopaint_history_sub,
                            format.label,
                            exifTagStr
                        ),
                        status = appContext.getString(R.string.local_ai_status_completed),
                        serviceId = RemoteServiceId.IOPAINT.id,
                        engineOrTierLabel = state.activeModel?.name
                            ?: appContext.getString(R.string.iopaint_engine_default),
                        outputUriStrings = listOf(exportedUri.toString()),
                        rerunType = ActivityRerunType.IOPAINT_STUDIO,
                        rerunPayload = state.sourceUri?.toString().orEmpty()
                    )
                }
                studioDraftManager?.clearDraft(StudioDraftDomain.IOPAINT_STUDIO)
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

    // -------------------------------------------------------------------------
    // Batch Queue Composer -> WorkManager + ActivityHubScreen
    // -------------------------------------------------------------------------

    fun addBatchPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val existingSet = internalState.value.batchItems.map { it.uri }.toSet()
            val added = withContext(Dispatchers.IO) {
                uris.filterNot { it in existingSet }.map { uri ->
                    IOPaintQueuedPhotoItem(uri = uri, displayName = resolveDisplayName(uri))
                }
            }
            if (added.isNotEmpty()) {
                internalState.update { s -> s.copy(batchItems = s.batchItems + added) }
            }
        }
    }

    fun removeBatchPhoto(uri: Uri) {
        internalState.update { s -> s.copy(batchItems = s.batchItems.filterNot { it.uri == uri }) }
    }

    fun clearBatchPhotos() {
        internalState.update { s -> s.copy(batchItems = emptyList()) }
    }

    fun setBatchOperation(op: IOPaintBatchOperation) {
        internalState.update { it.copy(batchOperation = op) }
    }

    fun setBatchExportFormat(format: LocalAiExportFormat) {
        internalState.update { it.copy(batchExportFormat = format) }
    }

    fun enqueueBatchJob(onQueued: () -> Unit = {}) {
        val state = internalState.value
        val items = state.batchItems.ifEmpty {
            listOfNotNull(state.sourceUri?.let { IOPaintQueuedPhotoItem(it, state.sourceDisplayName) })
        }
        if (items.isEmpty()) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.iopaint_msg_batch_select_photo)) }
            return
        }
        if (state.batchOperation == IOPaintBatchOperation.OBJECT_REMOVAL && !state.maskHistory.hasOperations) {
            internalState.update {
                it.copy(errorMessage = UiText.StringResource(R.string.iopaint_msg_batch_mask_required))
            }
            return
        }

        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(R.string.iopaint_prog_enqueue_batch),
                    errorMessage = null
                )
            }
            var createdMaskFile: File? = null
            try {
                var templateMaskPath: String? = null
                if (state.batchOperation == IOPaintBatchOperation.OBJECT_REMOVAL) {
                    val refW = state.sourcePreviewBitmap?.width ?: 1024
                    val refH = state.sourcePreviewBitmap?.height ?: 1024
                    templateMaskPath = withContext(Dispatchers.IO) {
                        val alpha = UnifiedMaskRasterizer.rasterize(
                            history = state.maskHistory,
                            targetWidth = refW,
                            targetHeight = refH,
                            dilationPx = state.maskDilationPx,
                            featherPx = state.maskFeatherPx
                        )
                        val pngBytes = IOPaintExifAndBitmapCodec.encodeAlphaMaskToPngBytes(alpha, refW, refH)
                        val maskDir = File(appContext.filesDir, "iopaint_batch_masks").apply { mkdirs() }
                        val maskFile = File(maskDir, "mask_${UUID.randomUUID()}.png")
                        createdMaskFile = maskFile
                        maskFile.writeBytes(pngBytes)
                        maskFile.absolutePath
                    }
                }

                val pluginName = when (state.batchOperation) {
                    IOPaintBatchOperation.OBJECT_REMOVAL -> null
                    IOPaintBatchOperation.UPSCALE_REALESRGAN ->
                        state.serverCapabilities.pluginFor(IOPaintPluginKind.REALESRGAN)?.name
                            ?: IOPaintPluginKind.REALESRGAN.defaultApiName
                    IOPaintBatchOperation.REMOVE_BG ->
                        state.serverCapabilities.pluginFor(IOPaintPluginKind.REMOVE_BG)?.name
                            ?: IOPaintPluginKind.REMOVE_BG.defaultApiName
                    IOPaintBatchOperation.FACE_RESTORE ->
                        state.serverCapabilities.pluginFor(IOPaintPluginKind.GFPGAN)?.name
                            ?: state.serverCapabilities.pluginFor(IOPaintPluginKind.RESTOREFORMER)?.name
                            ?: IOPaintPluginKind.GFPGAN.defaultApiName
                }

                val spec = IOPaintBatchJobSpec(
                    items = items.map { IOPaintBatchItemSpec(it.uri.toString(), it.displayName) },
                    operation = state.batchOperation,
                    modelName = state.activeModel?.name,
                    pluginName = pluginName,
                    upscaleFactor = state.realEsrganScale,
                    templateMaskFilePath = templateMaskPath,
                    hdStrategy = state.hdStrategy,
                    hdResizeLimit = state.hdResizeLimit,
                    hdCropMargin = state.hdCropMargin,
                    hdCropTriggerSize = state.hdCropTriggerSize,
                    exportFormatName = state.batchExportFormat.name,
                    preserveExifMetadata = state.preserveExifMetadata
                )
                jobQueueRepository.enqueueIOPaintBatch(spec)
                createdMaskFile = null
                internalState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        statusMessage = UiText.StringResource(R.string.iopaint_msg_batch_queued, items.size)
                    )
                }
                onQueued()
            } catch (ce: CancellationException) {
                runCatching { createdMaskFile?.delete() }
                throw ce
            } catch (err: Throwable) {
                runCatching { createdMaskFile?.delete() }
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

    private fun buildParamsFromState(state: IOPaintStudioUiState): IOPaintInpaintParams {
        val parsedSeed = state.seedInput.trim().toLongOrNull() ?: -1L
        return IOPaintInpaintParams(
            prompt = state.prompt.trim(),
            negativePrompt = state.negativePrompt.trim(),
            seed = parsedSeed,
            steps = state.steps,
            guidanceScale = state.guidanceScale,
            sdStrength = state.sdStrength,
            sampler = state.selectedSampler,
            hdStrategy = state.hdStrategy,
            hdResizeLimit = state.hdResizeLimit,
            hdCropMargin = state.hdCropMargin,
            hdCropTriggerSize = state.hdCropTriggerSize,
            powerPaintTask = state.powerPaintTask
        )
    }

    private fun resolveDisplayName(uri: Uri): String {
        val queried = runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return (queried ?: uri.lastPathSegment?.substringAfterLast('/') ?: "photo")
            .substringBeforeLast('.')
            .ifBlank { "photo" }
    }

    private var draftObserverStarted = false

    private fun observeDraftAutoCheckpointIfNeeded() {
        val mgr = studioDraftManager ?: return
        if (draftObserverStarted) return
        draftObserverStarted = true
        viewModelScope.launch {
            internalState.collect { st ->
                if (suppressNextDraftCheckpoint) {
                    suppressNextDraftCheckpoint = false
                    return@collect
                }
                val uri = st.sourceUri ?: return@collect
                val bmp = st.sourcePreviewBitmap ?: return@collect
                val hasWork = st.maskHistory.hasOperations ||
                    st.prompt.isNotBlank() ||
                    st.negativePrompt.isNotBlank() ||
                    st.outpaintLeftPx != 128 ||
                    st.outpaintRightPx != 128 ||
                    st.outpaintTopPx != 0 ||
                    st.outpaintBottomPx != 0
                if (!hasWork) return@collect

                val (maskSnap, sidecars) = StudioDraftMaskAdapters.toDraftMaskSnapshot(
                    history = st.maskHistory,
                    sourceWidth = bmp.width,
                    sourceHeight = bmp.height
                )
                mgr.scheduleAutoCheckpoint(
                    scope = viewModelScope,
                    envelope = StudioDraftEnvelope(
                        domain = StudioDraftDomain.IOPAINT_STUDIO,
                        draftId = "iopaint",
                        sourceUri = uri.toString(),
                        sourceDisplayName = st.sourceDisplayName,
                        pipelineOrModeLabel = st.activeMode.label,
                        updatedAtEpochMs = System.currentTimeMillis(),
                        parameters = mapOf(
                            "activeMode" to st.activeMode.name,
                            "prompt" to st.prompt,
                            "negativePrompt" to st.negativePrompt,
                            "seedInput" to st.seedInput,
                            "steps" to st.steps.toString(),
                            "guidanceScale" to st.guidanceScale.toString(),
                            "sdStrength" to st.sdStrength.toString(),
                            "selectedSampler" to st.selectedSampler,
                            "maskFeatherPx" to st.maskFeatherPx.toString(),
                            "maskDilationPx" to st.maskDilationPx.toString(),
                            "outpaintTopPx" to st.outpaintTopPx.toString(),
                            "outpaintBottomPx" to st.outpaintBottomPx.toString(),
                            "outpaintLeftPx" to st.outpaintLeftPx.toString(),
                            "outpaintRightPx" to st.outpaintRightPx.toString()
                        ),
                        maskSnapshot = maskSnap,
                        undoDepth = st.maskHistory.operations.size,
                        redoDepth = st.maskHistory.undoneOperations.size
                    ),
                    rasterSidecars = sidecars
                )
            }
        }
    }

    fun resumeSavedDraft() {
        val mgr = studioDraftManager ?: return
        observeDraftAutoCheckpointIfNeeded()
        viewModelScope.launch {
            val loaded = mgr.loadDraft(StudioDraftDomain.IOPAINT_STUDIO) ?: return@launch
            val env = loaded.envelope
            val uri = runCatching { Uri.parse(env.sourceUri) }.getOrNull() ?: return@launch
            val bmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 2048)
            if (bmp == null) {
                internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.iopaint_msg_draft_missing)) }
                return@launch
            }
            val maskHistory = StudioDraftMaskAdapters.toUnifiedMaskHistoryState(
                snapshot = env.maskSnapshot,
                sidecars = loaded.rasterSidecars
            )
            val p = env.parameters
            val restoredMode = p["activeMode"]?.let { name ->
                IOPaintStudioMode.entries.firstOrNull { it.name == name }
            }
            suppressNextDraftCheckpoint = true
            internalState.update { cur ->
                cur.copy(
                    sourceUri = uri,
                    sourceDisplayName = env.sourceDisplayName.ifBlank { resolveDisplayName(uri) },
                    sourcePreviewBitmap = bmp,
                    resultPreviewBitmap = null,
                    activeMode = restoredMode ?: cur.activeMode,
                    prompt = p["prompt"] ?: cur.prompt,
                    negativePrompt = p["negativePrompt"] ?: cur.negativePrompt,
                    seedInput = p["seedInput"] ?: cur.seedInput,
                    steps = p["steps"]?.toIntOrNull() ?: cur.steps,
                    guidanceScale = p["guidanceScale"]?.toFloatOrNull() ?: cur.guidanceScale,
                    sdStrength = p["sdStrength"]?.toFloatOrNull() ?: cur.sdStrength,
                    selectedSampler = p["selectedSampler"] ?: cur.selectedSampler,
                    maskFeatherPx = p["maskFeatherPx"]?.toIntOrNull() ?: cur.maskFeatherPx,
                    maskDilationPx = p["maskDilationPx"]?.toIntOrNull() ?: cur.maskDilationPx,
                    outpaintTopPx = p["outpaintTopPx"]?.toIntOrNull() ?: cur.outpaintTopPx,
                    outpaintBottomPx = p["outpaintBottomPx"]?.toIntOrNull() ?: cur.outpaintBottomPx,
                    outpaintLeftPx = p["outpaintLeftPx"]?.toIntOrNull() ?: cur.outpaintLeftPx,
                    outpaintRightPx = p["outpaintRightPx"]?.toIntOrNull() ?: cur.outpaintRightPx,
                    maskHistory = maskHistory,
                    statusMessage = UiText.StringResource(R.string.iopaint_msg_draft_resumed)
                )
            }
        }
    }

    fun discardSavedDraft() {
        viewModelScope.launch {
            studioDraftManager?.clearDraft(StudioDraftDomain.IOPAINT_STUDIO)
        }
    }

    override fun onCleared() {
        activeCancellationToken?.cancel()
        smartSelectPositivePts.clear()
        smartSelectNegativePts.clear()
        internalState.update {
            it.copy(
                sourcePreviewBitmap = null,
                resultPreviewBitmap = null,
                maskHistory = UnifiedMaskHistoryState()
            )
        }
        super.onCleared()
    }

    companion object {
        fun factory(
            context: Context,
            iopaintApiClient: IOPaintApiClient,
            serverConfigRepository: ServerConfigRepository,
            endpointResolver: TwoTierEndpointResolver,
            quotaMonitor: ServiceQuotaMonitor,
            localAiModelRepository: LocalAiModelRepository,
            localAiImageEngine: LocalAiImageEngine,
            exportDestinationManager: ExportDestinationManager,
            jobQueueRepository: JobQueueRepository,
            activityHistoryRepository: ActivityHistoryRepository? = null,
            aiCoordinator: AiVisionAndCloudCoordinator? = null,
            studioDraftManager: StudioDraftManager? = null,
            initialPhotoUri: Uri? = null,
            defaultExportFormat: LocalAiExportFormat = LocalAiExportFormat.PNG
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return IOPaintStudioViewModel(
                    appContext = context.applicationContext,
                    iopaintApiClient = iopaintApiClient,
                    serverConfigRepository = serverConfigRepository,
                    endpointResolver = endpointResolver,
                    quotaMonitor = quotaMonitor,
                    localAiModelRepository = localAiModelRepository,
                    localAiImageEngine = localAiImageEngine,
                    exportDestinationManager = exportDestinationManager,
                    jobQueueRepository = jobQueueRepository,
                    activityHistoryRepository = activityHistoryRepository,
                    aiCoordinator = aiCoordinator,
                    studioDraftManager = studioDraftManager,
                    initialPhotoUri = initialPhotoUri,
                    defaultExportFormat = defaultExportFormat
                ) as T
            }
        }
    }
}
