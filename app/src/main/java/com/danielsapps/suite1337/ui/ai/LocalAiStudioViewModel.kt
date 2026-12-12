package com.danielsapps.suite1337.ui.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.ai.local.AutoTagResult
import com.danielsapps.suite1337.core.ai.local.CutoutAlphaResult
import com.danielsapps.suite1337.core.ai.local.CutoutBackdrop
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.local.OcrRecognitionResult
import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.masking.MaskOperation
import com.danielsapps.suite1337.core.ai.masking.MaskTool
import com.danielsapps.suite1337.core.ai.masking.NormalizedMaskRect
import com.danielsapps.suite1337.core.ai.masking.NormalizedPoint
import com.danielsapps.suite1337.core.ai.masking.RasterCombineMode
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskRasterizer
import com.danielsapps.suite1337.core.drafts.StudioDraftDomain
import com.danielsapps.suite1337.core.drafts.StudioDraftEnvelope
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.drafts.StudioDraftMaskAdapters
import com.danielsapps.suite1337.core.drafts.StudioDraftSummary
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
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
import kotlin.math.roundToInt

enum class LocalAiStudioTool(
    val id: String,
    val title: String,
    val shortTitle: String,
    @StringRes val titleRes: Int,
    @StringRes val shortTitleRes: Int,
    val primaryCapability: LocalAiCapability
) {
    BACKGROUND_REMOVER(
        id = "bg_remover",
        title = "Background Remover",
        shortTitle = "Cutout",
        titleRes = R.string.local_ai_tool_bg_remover,
        shortTitleRes = R.string.local_ai_tool_short_cutout,
        primaryCapability = LocalAiCapability.BACKGROUND_REMOVAL
    ),
    MAGIC_ERASER(
        id = "magic_eraser",
        title = "Magic Eraser",
        shortTitle = "Eraser",
        titleRes = R.string.local_ai_tool_magic_eraser,
        shortTitleRes = R.string.local_ai_tool_short_eraser,
        primaryCapability = LocalAiCapability.OBJECT_ERASE_INPAINT
    ),
    UPSCALER_AND_FACE(
        id = "upscaler_face",
        title = "Upscale & Face",
        shortTitle = "Upscale",
        titleRes = R.string.local_ai_tool_upscaler_face,
        shortTitleRes = R.string.local_ai_tool_short_upscale,
        primaryCapability = LocalAiCapability.SUPER_RES_UPSCALE
    ),
    OFFLINE_OCR(
        id = "offline_ocr",
        title = "Offline OCR",
        shortTitle = "OCR",
        titleRes = R.string.local_ai_tool_ocr,
        shortTitleRes = R.string.local_ai_tool_short_ocr,
        primaryCapability = LocalAiCapability.LOCAL_OCR
    ),
    AUTO_TAGGER(
        id = "auto_tagger",
        title = "Auto-Tagger",
        shortTitle = "Auto-Tag",
        titleRes = R.string.local_ai_tool_auto_tagger,
        shortTitleRes = R.string.local_ai_tool_short_autotag,
        primaryCapability = LocalAiCapability.AUTO_IMAGE_TAGGER
    );

    companion object {
        fun fromId(id: String?): LocalAiStudioTool =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: BACKGROUND_REMOVER
    }
}

enum class UpscaleSubMode(
    val label: String,
    @StringRes val labelRes: Int,
    val capability: LocalAiCapability
) {
    UPSCALE_2X("Upscale 2x", R.string.local_ai_upscale_2x, LocalAiCapability.SUPER_RES_UPSCALE),
    UPSCALE_4X("Upscale 4x", R.string.local_ai_upscale_4x, LocalAiCapability.SUPER_RES_UPSCALE),
    FACE_RESTORE("Face Restore", R.string.local_ai_upscale_face, LocalAiCapability.FACE_RESTORATION)
}

enum class BackdropMode(val label: String, @StringRes val labelRes: Int) {
    TRANSPARENT("Transparent", R.string.local_ai_backdrop_transparent),
    SOLID("Solid", R.string.local_ai_backdrop_solid),
    GRADIENT("Gradient", R.string.local_ai_backdrop_gradient),
    BLURRED("Blur BG", R.string.local_ai_backdrop_blur_bg),
    GALLERY_PHOTO("Photo BG", R.string.local_ai_backdrop_photo_bg)
}

data class EraseStroke(
    val points: List<Pair<Float, Float>>, // normalized [0..1]
    val radiusNormalized: Float,
    val isEraser: Boolean
)

data class LocalAiStudioUiState(
    val activeTool: LocalAiStudioTool = LocalAiStudioTool.BACKGROUND_REMOVER,
    val upscaleSubMode: UpscaleSubMode = UpscaleSubMode.UPSCALE_2X,
    val sourceUri: Uri? = null,
    val sourceDisplayName: String = "photo",
    val sourcePreviewBitmap: Bitmap? = null,
    val resultPreviewBitmap: Bitmap? = null,
    val showBeforeComparison: Boolean = false,
    val isBusy: Boolean = false,
    val progressPercent: Int = 0,
    val progressMessage: UiText? = null,
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null,
    val lastExportedUri: Uri? = null,
    val lastInferenceSummary: UiText? = null,

    // Per-job model overrides (capability -> modelId)
    val perJobModelOverrides: Map<LocalAiCapability, String> = emptyMap(),

    // Background Remover state
    val cutoutMaskReady: Boolean = false,
    val featherPx: Int = 2,
    val expandShrinkPx: Int = 0,
    val backdropMode: BackdropMode = BackdropMode.TRANSPARENT,
    val backdropSolidArgb: Int = Color.WHITE,
    val backdropGradientIndex: Int = 0,
    val backdropBlurRadius: Int = 18,
    val backdropPhotoUri: Uri? = null,

    // Magic Eraser state (backed by shared UnifiedMaskingCanvas history)
    val activeMaskTool: MaskTool = MaskTool.BRUSH,
    val brushRadiusNormalized: Float = 0.045f,
    val maskFeatherPx: Int = 4,
    val maskDilationPx: Int = 4,
    val smartSelectPositiveMode: Boolean = true,
    val maskHistory: UnifiedMaskHistoryState = UnifiedMaskHistoryState(),
    val brushEraseMode: Boolean = false,
    val tapSelectMode: Boolean = false,
    val eraseStrokes: List<EraseStroke> = emptyList(),
    val undoneStrokes: List<EraseStroke> = emptyList(),
    val hasSamTapMask: Boolean = false,
    val samOverlayBitmap: Bitmap? = null,

    // Upscaler & Face Restore state
    val faceRestoreStrength: Float = 0.85f,

    // OCR state
    val ocrResult: OcrRecognitionResult? = null,

    // Auto-Tag state
    val autoTagResult: AutoTagResult? = null,

    // Reactive capability gating
    val availableCapabilities: Set<LocalAiCapability> = emptySet(),
    val installedModels: List<LocalAiModelState> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val pendingDraftSummary: StudioDraftSummary? = null
) {
    val activeCapability: LocalAiCapability
        get() = if (activeTool == LocalAiStudioTool.UPSCALER_AND_FACE) {
            upscaleSubMode.capability
        } else {
            activeTool.primaryCapability
        }

    val isCurrentCapabilityReady: Boolean
        get() = activeCapability in availableCapabilities

    val isTapSelectAvailable: Boolean
        get() = LocalAiCapability.SMART_TAP_SELECT in availableCapabilities
}

class LocalAiStudioViewModel(
    private val appContext: Context,
    private val modelRepository: LocalAiModelRepository,
    private val imageEngine: LocalAiImageEngine,
    private val settingsPreferences: AppSettingsPreferences,
    private val activityHistoryRepository: ActivityHistoryRepository? = null,
    private val studioDraftManager: StudioDraftManager? = null,
    private val onnxSessionPool: OnnxSessionPool? = null,
    initialTool: LocalAiStudioTool = LocalAiStudioTool.BACKGROUND_REMOVER,
    initialPhotoUri: Uri? = null
) : ViewModel() {

    private val screenLease: OnnxSessionLeaseManager.OnnxLease? =
        onnxSessionPool?.acquireScreenLease("LocalAiStudioViewModel")

    private val internalState = MutableStateFlow(
        LocalAiStudioUiState(activeTool = initialTool)
    )

    // Retained bitmaps/masks kept off UI equality diffing
    private var cutoutAlphaResult: CutoutAlphaResult? = null
    private var galleryBackdropBitmap: Bitmap? = null
    private var samMaskAlpha: FloatArray? = null
    private var samMaskW: Int = 0
    private var samMaskH: Int = 0
    private val samPositivePoints = mutableListOf<Pair<Float, Float>>()
    private val samNegativePoints = mutableListOf<Pair<Float, Float>>()
    private var recompositeJob: Job? = null
    private var suppressNextDraftCheckpoint = false

    val uiState: StateFlow<LocalAiStudioUiState> = combine(
        internalState,
        modelRepository.availableCapabilities,
        modelRepository.installedModels,
        settingsPreferences.settingsState,
        studioDraftManager?.observeDraftSummary(StudioDraftDomain.LOCAL_AI_STUDIO) ?: flowOf(null)
    ) { state, caps, installed, settings, draftSummary ->
        state.copy(
            availableCapabilities = caps,
            installedModels = installed,
            settings = settings,
            pendingDraftSummary = draftSummary
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), internalState.value)

    init {
        viewModelScope.launch {
            modelRepository.refreshInstalledModels()
        }
        if (studioDraftManager != null) {
            viewModelScope.launch {
                internalState.collect { st ->
                    if (suppressNextDraftCheckpoint) {
                        suppressNextDraftCheckpoint = false
                        return@collect
                    }
                    val uri = st.sourceUri ?: return@collect
                    val srcBmp = st.sourcePreviewBitmap ?: return@collect
                    val hasWork = st.maskHistory.hasOperations ||
                        st.featherPx != 2 ||
                        st.expandShrinkPx != 0 ||
                        st.backdropMode != BackdropMode.TRANSPARENT ||
                        st.resultPreviewBitmap != null
                    if (!hasWork) return@collect

                    val (maskSnap, sidecars) = StudioDraftMaskAdapters.toDraftMaskSnapshot(
                        history = st.maskHistory,
                        sourceWidth = srcBmp.width,
                        sourceHeight = srcBmp.height
                    )
                    studioDraftManager.scheduleAutoCheckpoint(
                        scope = viewModelScope,
                        envelope = StudioDraftEnvelope(
                            domain = StudioDraftDomain.LOCAL_AI_STUDIO,
                            draftId = "local_ai",
                            sourceUri = uri.toString(),
                            sourceDisplayName = st.sourceDisplayName,
                            pipelineOrModeLabel = st.activeTool.title,
                            updatedAtEpochMs = System.currentTimeMillis(),
                            parameters = mapOf(
                                "activeTool" to st.activeTool.name,
                                "upscaleSubMode" to st.upscaleSubMode.name,
                                "featherPx" to st.featherPx.toString(),
                                "expandShrinkPx" to st.expandShrinkPx.toString(),
                                "backdropMode" to st.backdropMode.name,
                                "maskFeatherPx" to st.maskFeatherPx.toString(),
                                "maskDilationPx" to st.maskDilationPx.toString()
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
        if (initialPhotoUri != null) {
            setSourcePhoto(initialPhotoUri)
        }
    }

    fun resolveActiveModel(capability: LocalAiCapability): LocalAiModelState? {
        val overrideId = internalState.value.perJobModelOverrides[capability]
        return modelRepository.resolveModelStateForCapability(capability, overrideId)
    }

    fun installedModelsFor(capability: LocalAiCapability): List<LocalAiModelState> {
        return modelRepository.installedModelsForCapability(capability)
    }

    fun setPerJobModelOverride(capability: LocalAiCapability, modelId: String?) {
        internalState.update { s ->
            val updated = s.perJobModelOverrides.toMutableMap()
            if (modelId.isNullOrBlank()) updated.remove(capability) else updated[capability] = modelId
            s.copy(perJobModelOverrides = updated)
        }
    }

    fun selectTool(tool: LocalAiStudioTool) {
        internalState.update {
            it.copy(
                activeTool = tool,
                showBeforeComparison = false,
                errorMessage = null
            )
        }
    }

    fun selectUpscaleSubMode(mode: UpscaleSubMode) {
        internalState.update {
            it.copy(
                upscaleSubMode = mode,
                errorMessage = null
            )
        }
    }

    fun setSourcePhoto(uri: Uri) {
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressPercent = 0,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_loading_photo),
                    errorMessage = null,
                    statusMessage = null
                )
            }
            val displayName = resolveDisplayName(uri)
            val preview = imageEngine.loadBitmapFromUri(uri, maxEdgePx = 1440)
            if (preview == null) {
                internalState.update {
                    it.copy(
                        isBusy = false,
                        errorMessage = UiText.StringResource(R.string.local_ai_msg_decode_failed)
                    )
                }
                return@launch
            }

            cutoutAlphaResult = null
            samMaskAlpha = null
            samMaskW = 0
            samMaskH = 0
            samPositivePoints.clear()
            samNegativePoints.clear()

            internalState.update {
                it.copy(
                    sourceUri = uri,
                    sourceDisplayName = displayName,
                    sourcePreviewBitmap = preview,
                    resultPreviewBitmap = null,
                    cutoutMaskReady = false,
                    maskHistory = UnifiedMaskHistoryState(),
                    eraseStrokes = emptyList(),
                    undoneStrokes = emptyList(),
                    hasSamTapMask = false,
                    samOverlayBitmap = null,
                    ocrResult = null,
                    autoTagResult = null,
                    lastExportedUri = null,
                    lastInferenceSummary = null,
                    isBusy = false,
                    progressMessage = null
                )
            }
        }
    }

    fun toggleBeforeComparison(showBefore: Boolean) {
        internalState.update { it.copy(showBeforeComparison = showBefore) }
    }

    fun clearTransientMessages() {
        internalState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    // -------------------------------------------------------------------------
    // Background Remover & Subject Cutout
    // -------------------------------------------------------------------------

    fun runBackgroundRemoval() {
        val uri = internalState.value.sourceUri ?: return
        val sourceBmp = internalState.value.sourcePreviewBitmap ?: return
        val overrideId = internalState.value.perJobModelOverrides[LocalAiCapability.BACKGROUND_REMOVAL]

        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressPercent = 25,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_gen_mask),
                    errorMessage = null
                )
            }
            val res = imageEngine.generateSubjectAlphaMask(
                photoUri = uri,
                perJobOverrideModelId = overrideId
            )
            res.onSuccess { alphaResult ->
                cutoutAlphaResult = alphaResult
                val rendered = renderCutoutBitmap(sourceBmp, alphaResult, internalState.value)
                internalState.update {
                    it.copy(
                        cutoutMaskReady = true,
                        resultPreviewBitmap = rendered,
                        showBeforeComparison = false,
                        isBusy = false,
                        progressPercent = 100,
                        progressMessage = null,
                        lastInferenceSummary = UiText.StringResource(
                            R.string.local_ai_summary_cutout,
                            alphaResult.modelName,
                            alphaResult.inferenceMs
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

    fun setFeatherPx(feather: Int) {
        internalState.update { it.copy(featherPx = feather.coerceIn(0, 24)) }
        triggerCutoutRecomposite()
    }

    fun setExpandShrinkPx(expand: Int) {
        internalState.update { it.copy(expandShrinkPx = expand.coerceIn(-16, 16)) }
        triggerCutoutRecomposite()
    }

    fun setBackdropMode(mode: BackdropMode) {
        internalState.update { it.copy(backdropMode = mode) }
        triggerCutoutRecomposite()
    }

    fun setBackdropSolidColor(argb: Int) {
        internalState.update { it.copy(backdropMode = BackdropMode.SOLID, backdropSolidArgb = argb) }
        triggerCutoutRecomposite()
    }

    fun setBackdropGradientIndex(index: Int) {
        internalState.update { it.copy(backdropMode = BackdropMode.GRADIENT, backdropGradientIndex = index) }
        triggerCutoutRecomposite()
    }

    fun setBackdropBlurRadius(radius: Int) {
        internalState.update { it.copy(backdropMode = BackdropMode.BLURRED, backdropBlurRadius = radius.coerceIn(4, 36)) }
        triggerCutoutRecomposite()
    }

    fun setBackdropGalleryPhoto(uri: Uri) {
        viewModelScope.launch {
            val bmp = imageEngine.loadBitmapFromUri(uri, maxEdgePx = 1440)
            if (bmp != null) {
                galleryBackdropBitmap = bmp
                internalState.update { it.copy(backdropMode = BackdropMode.GALLERY_PHOTO, backdropPhotoUri = uri) }
                triggerCutoutRecomposite()
            }
        }
    }

    private fun triggerCutoutRecomposite() {
        val alpha = cutoutAlphaResult ?: return
        val sourceBmp = internalState.value.sourcePreviewBitmap ?: return
        recompositeJob?.cancel()
        recompositeJob = viewModelScope.launch {
            val snapshot = internalState.value
            val rendered = withContext(Dispatchers.Default) {
                renderCutoutBitmap(sourceBmp, alpha, snapshot)
            }
            internalState.update { it.copy(resultPreviewBitmap = rendered) }
        }
    }

    private fun renderCutoutBitmap(
        sourceBmp: Bitmap,
        alpha: CutoutAlphaResult,
        state: LocalAiStudioUiState
    ): Bitmap {
        val backdrop = when (state.backdropMode) {
            BackdropMode.TRANSPARENT -> CutoutBackdrop.Transparent
            BackdropMode.SOLID -> CutoutBackdrop.SolidColor(state.backdropSolidArgb)
            BackdropMode.GRADIENT -> {
                val preset = GRADIENT_PRESETS.getOrElse(state.backdropGradientIndex) { GRADIENT_PRESETS.first() }
                CutoutBackdrop.Gradient(preset.first, preset.second)
            }
            BackdropMode.BLURRED -> CutoutBackdrop.BlurredOriginal(state.backdropBlurRadius)
            BackdropMode.GALLERY_PHOTO -> {
                val u = state.backdropPhotoUri
                if (u != null) CutoutBackdrop.GalleryPhoto(u) else CutoutBackdrop.Transparent
            }
        }
        return imageEngine.renderCutoutComposite(
            sourceBitmap = sourceBmp,
            rawAlpha = alpha.rawAlpha,
            maskWidth = alpha.maskWidth,
            maskHeight = alpha.maskHeight,
            expandShrinkPx = state.expandShrinkPx,
            featherPx = state.featherPx,
            backdrop = backdrop,
            galleryBackdropBitmap = galleryBackdropBitmap
        )
    }

    /**
     * Generates a transparent cutout PNG and invokes [onReady] with its file URI so it can be
     * inserted directly as a layer inside `LayerPhotoEditorScreen`.
     */
    fun prepareCutoutLayerForEditor(onReady: (Uri) -> Unit) {
        val alpha = cutoutAlphaResult ?: return
        val sourceUri = internalState.value.sourceUri
        val fallbackPreview = internalState.value.sourcePreviewBitmap ?: return
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_prep_cutout)
                )
            }
            runCatching {
                val fullRes = sourceUri?.let { imageEngine.loadBitmapFromUri(it, maxEdgePx = 4096) }
                val sourceForComposite = fullRes ?: fallbackPreview
                try {
                    val transparentCutout = withContext(Dispatchers.Default) {
                        imageEngine.renderCutoutComposite(
                            sourceBitmap = sourceForComposite,
                            rawAlpha = alpha.rawAlpha,
                            maskWidth = alpha.maskWidth,
                            maskHeight = alpha.maskHeight,
                            expandShrinkPx = internalState.value.expandShrinkPx,
                            featherPx = internalState.value.featherPx,
                            backdrop = CutoutBackdrop.Transparent
                        )
                    }
                    try {
                        val file = imageEngine.saveBitmapToTempCutoutFile(transparentCutout, "subject_cutout")
                        Uri.fromFile(file)
                    } finally {
                        transparentCutout.recycle()
                    }
                } finally {
                    if (fullRes != null && fullRes !== fallbackPreview) {
                        fullRes.recycle()
                    }
                }
            }.onSuccess { cutoutUri ->
                internalState.update { it.copy(isBusy = false, progressMessage = null) }
                onReady(cutoutUri)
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
    // Magic Eraser (UnifiedMaskingCanvas + MobileSAM Tap/Box + 512x512 Crop Inpaint)
    // -------------------------------------------------------------------------

    fun selectMaskTool(tool: MaskTool) {
        internalState.update {
            it.copy(
                activeMaskTool = tool,
                brushEraseMode = tool == MaskTool.ERASER,
                tapSelectMode = tool == MaskTool.SMART_SELECT
            )
        }
    }

    fun setBrushRadiusNormalized(radius: Float) {
        internalState.update { it.copy(brushRadiusNormalized = radius.coerceIn(0.015f, 0.14f)) }
    }

    fun setMaskFeatherPx(feather: Int) {
        internalState.update { it.copy(maskFeatherPx = feather.coerceIn(0, 24)) }
    }

    fun setMaskDilationPx(dilation: Int) {
        internalState.update { it.copy(maskDilationPx = dilation.coerceIn(-16, 24)) }
    }

    fun setSmartSelectPositiveMode(isPositive: Boolean) {
        internalState.update { it.copy(smartSelectPositiveMode = isPositive) }
    }

    fun commitMaskOperation(operation: MaskOperation) {
        internalState.update { it.copy(maskHistory = it.maskHistory.push(operation)) }
    }

    fun setBrushEraseMode(isEraser: Boolean) {
        selectMaskTool(if (isEraser) MaskTool.ERASER else MaskTool.BRUSH)
    }

    fun setTapSelectMode(enabled: Boolean) {
        selectMaskTool(if (enabled) MaskTool.SMART_SELECT else MaskTool.BRUSH)
    }

    fun addEraseStroke(stroke: EraseStroke) {
        if (stroke.points.isEmpty()) return
        commitMaskOperation(
            MaskOperation.Stroke(
                points = stroke.points.map { (x, y) -> NormalizedPoint(x, y) },
                radiusNormalized = stroke.radiusNormalized,
                isEraser = stroke.isEraser
            )
        )
    }

    fun undoEraseStroke() {
        internalState.update { s ->
            s.copy(maskHistory = s.maskHistory.undo())
        }
    }

    fun redoEraseStroke() {
        internalState.update { s ->
            s.copy(maskHistory = s.maskHistory.redo())
        }
    }

    fun invertEraseMask() {
        internalState.update { s ->
            s.copy(maskHistory = s.maskHistory.invert())
        }
    }

    fun clearEraseMask() {
        samMaskAlpha = null
        samMaskW = 0
        samMaskH = 0
        samPositivePoints.clear()
        samNegativePoints.clear()
        internalState.update {
            it.copy(
                maskHistory = it.maskHistory.clear(),
                eraseStrokes = emptyList(),
                undoneStrokes = emptyList(),
                hasSamTapMask = false,
                samOverlayBitmap = null
            )
        }
    }

    fun runTapSelectAt(
        normalizedX: Float,
        normalizedY: Float,
        isPositive: Boolean = true
    ) {
        val uri = internalState.value.sourceUri ?: return
        val overrideId = internalState.value.perJobModelOverrides[LocalAiCapability.SMART_TAP_SELECT]
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressPercent = 40,
                    progressMessage = if (isPositive) {
                        UiText.StringResource(R.string.local_ai_prog_sam_pos)
                    } else {
                        UiText.StringResource(R.string.local_ai_prog_sam_neg)
                    },
                    errorMessage = null
                )
            }
            val point = normalizedX.coerceIn(0f, 1f) to normalizedY.coerceIn(0f, 1f)
            val res = if (isPositive) {
                samPositivePoints.add(point)
                imageEngine.tapSelectMask(
                    photoUri = uri,
                    positivePoints = listOf(point),
                    perJobOverrideModelId = overrideId
                )
            } else {
                samNegativePoints.add(point)
                if (samPositivePoints.isNotEmpty()) {
                    imageEngine.tapSelectMask(
                        photoUri = uri,
                        positivePoints = samPositivePoints.toList(),
                        negativePoints = samNegativePoints.toList(),
                        perJobOverrideModelId = overrideId
                    )
                } else {
                    imageEngine.tapSelectMask(
                        photoUri = uri,
                        positivePoints = listOf(point),
                        perJobOverrideModelId = overrideId
                    )
                }
            }
            res.onSuccess { samRes ->
                val combineMode = when {
                    isPositive -> RasterCombineMode.UNION
                    samPositivePoints.isNotEmpty() -> RasterCombineMode.REPLACE
                    else -> RasterCombineMode.SUBTRACT
                }
                val op = MaskOperation.RasterMask(
                    width = samRes.maskWidth,
                    height = samRes.maskHeight,
                    alpha = samRes.alphaMask,
                    combineMode = combineMode,
                    sourceLabel = samRes.modelName
                )
                internalState.update {
                    it.copy(
                        maskHistory = it.maskHistory.push(op),
                        hasSamTapMask = true,
                        isBusy = false,
                        progressMessage = null,
                        lastInferenceSummary = UiText.StringResource(
                            R.string.local_ai_summary_sam_tap,
                            samRes.modelName,
                            samRes.inferenceMs,
                            UiText.StringResource(
                                if (samRes.encoderCached) R.string.local_ai_sam_cached else R.string.local_ai_sam_encoded
                            )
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

    fun runBoxSelect(boxRect: NormalizedMaskRect) {
        val uri = internalState.value.sourceUri ?: return
        val overrideId = internalState.value.perJobModelOverrides[LocalAiCapability.SMART_TAP_SELECT]
        val normalized = boxRect.normalized()
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressPercent = 40,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_box_selecting),
                    errorMessage = null
                )
            }
            imageEngine.tapSelectMask(
                photoUri = uri,
                positivePoints = emptyList(),
                negativePoints = emptyList(),
                boxPromptNormalized = normalized,
                perJobOverrideModelId = overrideId
            ).onSuccess { samRes ->
                val op = MaskOperation.RasterMask(
                    width = samRes.maskWidth,
                    height = samRes.maskHeight,
                    alpha = samRes.alphaMask,
                    combineMode = RasterCombineMode.UNION,
                    sourceLabel = samRes.modelName
                )
                internalState.update {
                    it.copy(
                        maskHistory = it.maskHistory.push(op),
                        hasSamTapMask = true,
                        isBusy = false,
                        progressMessage = null,
                        lastInferenceSummary = UiText.StringResource(
                            R.string.local_ai_summary_sam_box,
                            samRes.modelName,
                            samRes.inferenceMs,
                            UiText.StringResource(
                                if (samRes.encoderCached) R.string.local_ai_sam_cached else R.string.local_ai_sam_encoded
                            )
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

    fun runMagicEraser() {
        val snapshot = internalState.value
        val uri = snapshot.sourceUri ?: return
        if (!snapshot.maskHistory.hasOperations) {
            internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.local_ai_msg_draw_mask_first)) }
            return
        }
        val overrideId = snapshot.perJobModelOverrides[LocalAiCapability.OBJECT_ERASE_INPAINT]

        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressPercent = 5,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_loading_full),
                    errorMessage = null
                )
            }
            // Load full-resolution photo (capped at 4096px edge for memory safety) so 12MP–50MP photos stay sharp without OOM
            val fullRes = imageEngine.loadBitmapFromUri(uri, maxEdgePx = 4096)
            if (fullRes == null) {
                internalState.update { it.copy(isBusy = false, errorMessage = UiText.StringResource(R.string.local_ai_msg_decode_full_failed)) }
                return@launch
            }

            try {
                val maskW = 512
                val maskH = ((fullRes.height.toFloat() / fullRes.width.toFloat()) * maskW)
                    .roundToInt()
                    .coerceIn(128, 1024)
                val combinedMask = withContext(Dispatchers.Default) {
                    UnifiedMaskRasterizer.rasterize(
                        history = snapshot.maskHistory,
                        targetWidth = maskW,
                        targetHeight = maskH,
                        dilationPx = snapshot.maskDilationPx,
                        featherPx = snapshot.maskFeatherPx
                    )
                }
                if (!UnifiedMaskRasterizer.hasNonEmptyMask(combinedMask)) {
                    internalState.update {
                        it.copy(
                            isBusy = false,
                            progressMessage = null,
                            errorMessage = UiText.StringResource(R.string.local_ai_msg_mask_empty)
                        )
                    }
                    return@launch
                }

                val result = imageEngine.eraseMaskedRegion(
                    sourceBitmap = fullRes,
                    maskAlpha = combinedMask,
                    maskWidth = maskW,
                    maskHeight = maskH,
                    perJobOverrideModelId = overrideId,
                    onProgress = { pct, msg ->
                        internalState.update { it.copy(progressPercent = pct, progressMessage = UiText.DynamicString(msg)) }
                    }
                )
                result.onSuccess { inpaint ->
                    internalState.update {
                        it.copy(
                            resultPreviewBitmap = inpaint.outputBitmap,
                            showBeforeComparison = false,
                            isBusy = false,
                            progressPercent = 100,
                            progressMessage = null,
                            lastInferenceSummary = UiText.StringResource(
                                R.string.local_ai_summary_inpaint,
                                inpaint.modelName,
                                inpaint.cropRegion.width,
                                inpaint.cropRegion.height,
                                inpaint.inferenceMs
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
            } finally {
                fullRes.recycle()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Super-Res Upscaler (2x/4x) & Face Restoration
    // -------------------------------------------------------------------------

    fun setFaceRestoreStrength(strength: Float) {
        internalState.update { it.copy(faceRestoreStrength = strength.coerceIn(0.2f, 1.0f)) }
    }

    fun runUpscaleOrFaceRestore() {
        val uri = internalState.value.sourceUri ?: return
        val mode = internalState.value.upscaleSubMode
        val overrideId = internalState.value.perJobModelOverrides[mode.capability]

        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressPercent = 5,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_prep_tiles),
                    errorMessage = null
                )
            }
            val (origW, origH) = imageEngine.readOrientedImageBounds(uri)
            val originalMaxEdge = maxOf(origW, origH).takeIf { it > 1 }
            val src = imageEngine.loadBitmapFromUri(uri, maxEdgePx = 2048)
            if (src == null) {
                internalState.update { it.copy(isBusy = false, errorMessage = UiText.StringResource(R.string.local_ai_msg_decode_generic_failed)) }
                return@launch
            }
            try {
                val res = when (mode) {
                    UpscaleSubMode.UPSCALE_2X -> imageEngine.upscaleImageTiled(
                        sourceBitmap = src,
                        targetScale = 2,
                        perJobOverrideModelId = overrideId,
                        originalMaxEdgePx = originalMaxEdge,
                        onProgress = { pct, msg ->
                            internalState.update { it.copy(progressPercent = pct, progressMessage = UiText.DynamicString(msg)) }
                        }
                    )
                    UpscaleSubMode.UPSCALE_4X -> imageEngine.upscaleImageTiled(
                        sourceBitmap = src,
                        targetScale = 4,
                        perJobOverrideModelId = overrideId,
                        originalMaxEdgePx = originalMaxEdge,
                        onProgress = { pct, msg ->
                            internalState.update { it.copy(progressPercent = pct, progressMessage = UiText.DynamicString(msg)) }
                        }
                    )
                    UpscaleSubMode.FACE_RESTORE -> imageEngine.restoreFacesTiled(
                        sourceBitmap = src,
                        blendStrength = internalState.value.faceRestoreStrength,
                        perJobOverrideModelId = overrideId,
                        onProgress = { pct, msg ->
                            internalState.update { it.copy(progressPercent = pct, progressMessage = UiText.DynamicString(msg)) }
                        }
                    )
                }
                res.onSuccess { up ->
                    internalState.update {
                        it.copy(
                            resultPreviewBitmap = up.outputBitmap,
                            showBeforeComparison = false,
                            isBusy = false,
                            progressPercent = 100,
                            progressMessage = null,
                            lastInferenceSummary = UiText.StringResource(
                                R.string.local_ai_summary_tiled,
                                up.modelName,
                                up.tilesProcessed,
                                up.outputBitmap.width,
                                up.outputBitmap.height,
                                up.inferenceMs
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
            } finally {
                src.recycle()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Offline OCR & Auto-Tagger
    // -------------------------------------------------------------------------

    fun runOfflineOcr() {
        val uri = internalState.value.sourceUri ?: return
        val overrideId = internalState.value.perJobModelOverrides[LocalAiCapability.LOCAL_OCR]
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressPercent = 30,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_detecting_ocr),
                    errorMessage = null
                )
            }
            imageEngine.recognizeText(uri, perJobOverrideModelId = overrideId)
                .onSuccess { ocr ->
                    internalState.update {
                        it.copy(
                            ocrResult = ocr,
                            isBusy = false,
                            progressMessage = null,
                            lastInferenceSummary = UiText.StringResource(
                                R.string.local_ai_ocr_summary_row,
                                ocr.regions.size,
                                ocr.inferenceMs
                            )
                        )
                    }
                    runCatching {
                        activityHistoryRepository?.recordCompleted(
                            category = ActivityCategory.LOCAL_AI,
                            title = appContext.getString(R.string.local_ai_history_ocr_title, internalState.value.sourceDisplayName),
                            subtitle = appContext.getString(R.string.local_ai_history_ocr_sub, ocr.regions.size, ocr.inferenceMs),
                            status = appContext.getString(R.string.local_ai_status_completed),
                            engineOrTierLabel = ocr.modelName,
                            outputUriStrings = listOf(uri.toString()),
                            rerunType = ActivityRerunType.LOCAL_AI_STUDIO,
                            rerunPayload = "${LocalAiStudioTool.OFFLINE_OCR.id}\u001F$uri",
                            durationMs = ocr.inferenceMs
                        )
                    }
                }
                .onFailure { err ->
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

    fun runAutoTagPhoto() {
        val uri = internalState.value.sourceUri ?: return
        val overrideId = internalState.value.perJobModelOverrides[LocalAiCapability.AUTO_IMAGE_TAGGER]
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressPercent = 35,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_computing_tags),
                    errorMessage = null
                )
            }
            imageEngine.autoTagPhoto(uri, perJobOverrideModelId = overrideId, persistToRoom = true)
                .onSuccess { tagged ->
                    internalState.update {
                        it.copy(
                            autoTagResult = tagged,
                            isBusy = false,
                            progressMessage = null,
                            statusMessage = UiText.StringResource(R.string.local_ai_msg_saved_tags_db, tagged.tags.size),
                            lastInferenceSummary = UiText.StringResource(
                                R.string.local_ai_tag_summary_row,
                                tagged.tags.size,
                                tagged.inferenceMs
                            )
                        )
                    }
                    runCatching {
                        activityHistoryRepository?.recordCompleted(
                            category = ActivityCategory.LOCAL_AI,
                            title = appContext.getString(R.string.local_ai_history_autotag_title, internalState.value.sourceDisplayName),
                            subtitle = appContext.getString(R.string.local_ai_history_autotag_sub, tagged.tags.size, tagged.inferenceMs),
                            status = appContext.getString(R.string.local_ai_status_completed),
                            engineOrTierLabel = tagged.modelName,
                            outputUriStrings = listOf(uri.toString()),
                            rerunType = ActivityRerunType.LOCAL_AI_STUDIO,
                            rerunPayload = "${LocalAiStudioTool.AUTO_TAGGER.id}\u001F$uri",
                            durationMs = tagged.inferenceMs
                        )
                    }
                }
                .onFailure { err ->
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
    // Export
    // -------------------------------------------------------------------------

    fun exportResult(format: LocalAiExportFormat) {
        val snapshot = internalState.value
        val previewBmp = snapshot.resultPreviewBitmap ?: return
        val name = snapshot.sourceDisplayName
        val toolTag = snapshot.activeTool.id
        val alpha = cutoutAlphaResult
        val sourceUri = snapshot.sourceUri
        viewModelScope.launch {
            internalState.update {
                it.copy(
                    isBusy = true,
                    progressMessage = UiText.StringResource(R.string.local_ai_prog_exporting, format.label),
                    errorMessage = null
                )
            }
            runCatching {
                if (snapshot.activeTool == LocalAiStudioTool.BACKGROUND_REMOVER &&
                    alpha != null &&
                    sourceUri != null
                ) {
                    val fullSrc = imageEngine.loadBitmapFromUri(sourceUri, maxEdgePx = 4096)
                    val fullBackdrop = if (snapshot.backdropMode == BackdropMode.GALLERY_PHOTO) {
                        snapshot.backdropPhotoUri?.let { imageEngine.loadBitmapFromUri(it, maxEdgePx = 4096) }
                    } else null
                    val exportBmp = if (fullSrc != null) {
                        withContext(Dispatchers.Default) {
                            val backdrop = when (snapshot.backdropMode) {
                                BackdropMode.TRANSPARENT -> CutoutBackdrop.Transparent
                                BackdropMode.SOLID -> CutoutBackdrop.SolidColor(snapshot.backdropSolidArgb)
                                BackdropMode.GRADIENT -> {
                                    val preset = GRADIENT_PRESETS.getOrElse(snapshot.backdropGradientIndex) { GRADIENT_PRESETS.first() }
                                    CutoutBackdrop.Gradient(preset.first, preset.second)
                                }
                                BackdropMode.BLURRED -> CutoutBackdrop.BlurredOriginal(snapshot.backdropBlurRadius)
                                BackdropMode.GALLERY_PHOTO -> {
                                    val u = snapshot.backdropPhotoUri
                                    if (u != null) CutoutBackdrop.GalleryPhoto(u) else CutoutBackdrop.Transparent
                                }
                            }
                            imageEngine.renderCutoutComposite(
                                sourceBitmap = fullSrc,
                                rawAlpha = alpha.rawAlpha,
                                maskWidth = alpha.maskWidth,
                                maskHeight = alpha.maskHeight,
                                expandShrinkPx = snapshot.expandShrinkPx,
                                featherPx = snapshot.featherPx,
                                backdrop = backdrop,
                                galleryBackdropBitmap = fullBackdrop ?: galleryBackdropBitmap
                            )
                        }
                    } else {
                        previewBmp
                    }
                    try {
                        imageEngine.exportBitmapNonDestructively(
                            bitmap = exportBmp,
                            originalName = name,
                            format = format,
                            toolLabel = toolTag,
                            sourceUri = sourceUri,
                            preserveExif = true
                        )
                    } finally {
                        if (exportBmp !== previewBmp) exportBmp.recycle()
                        fullSrc?.recycle()
                        fullBackdrop?.recycle()
                    }
                } else {
                    imageEngine.exportBitmapNonDestructively(
                        bitmap = previewBmp,
                        originalName = name,
                        format = format,
                        toolLabel = toolTag,
                        sourceUri = sourceUri,
                        preserveExif = true
                    )
                }
            }.onSuccess { exportedUri ->
                internalState.update {
                    it.copy(
                        isBusy = false,
                        progressMessage = null,
                        lastExportedUri = exportedUri,
                        statusMessage = UiText.StringResource(
                            R.string.local_ai_msg_saved_export_ext,
                            format.extension.uppercase()
                        )
                    )
                }
                runCatching {
                    activityHistoryRepository?.recordCompleted(
                        category = ActivityCategory.LOCAL_AI,
                        title = appContext.getString(
                            R.string.local_ai_history_export_title,
                            appContext.getString(snapshot.activeTool.titleRes),
                            name
                        ),
                        subtitle = appContext.getString(R.string.local_ai_history_export_sub, format.label),
                        status = appContext.getString(R.string.local_ai_status_completed),
                        engineOrTierLabel = resolveActiveModel(snapshot.activeCapability)?.spec?.name
                            ?: appContext.getString(R.string.local_ai_default_engine),
                        outputUriStrings = listOf(exportedUri.toString()),
                        rerunType = ActivityRerunType.LOCAL_AI_STUDIO,
                        rerunPayload = "${snapshot.activeTool.id}\u001F${sourceUri?.toString().orEmpty()}"
                    )
                }
                studioDraftManager?.clearDraft(StudioDraftDomain.LOCAL_AI_STUDIO)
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

    fun resumeSavedDraft() {
        val mgr = studioDraftManager ?: return
        viewModelScope.launch {
            val loaded = mgr.loadDraft(StudioDraftDomain.LOCAL_AI_STUDIO) ?: return@launch
            val env = loaded.envelope
            val uri = runCatching { Uri.parse(env.sourceUri) }.getOrNull() ?: return@launch
            val preview = imageEngine.loadBitmapFromUri(uri, maxEdgePx = 1440)
            if (preview == null) {
                internalState.update { it.copy(errorMessage = UiText.StringResource(R.string.local_ai_msg_draft_missing)) }
                return@launch
            }
            val restoredMask = StudioDraftMaskAdapters.toUnifiedMaskHistoryState(
                snapshot = env.maskSnapshot,
                sidecars = loaded.rasterSidecars
            )
            val p = env.parameters
            suppressNextDraftCheckpoint = true
            internalState.update { cur ->
                cur.copy(
                    sourceUri = uri,
                    sourceDisplayName = env.sourceDisplayName.ifBlank { resolveDisplayName(uri) },
                    sourcePreviewBitmap = preview,
                    resultPreviewBitmap = null,
                    activeTool = p["activeTool"]?.let { name ->
                        LocalAiStudioTool.entries.firstOrNull { it.name == name }
                    } ?: cur.activeTool,
                    upscaleSubMode = p["upscaleSubMode"]?.let { name ->
                        UpscaleSubMode.entries.firstOrNull { it.name == name }
                    } ?: cur.upscaleSubMode,
                    featherPx = p["featherPx"]?.toIntOrNull() ?: cur.featherPx,
                    expandShrinkPx = p["expandShrinkPx"]?.toIntOrNull() ?: cur.expandShrinkPx,
                    backdropMode = p["backdropMode"]?.let { name ->
                        BackdropMode.entries.firstOrNull { it.name == name }
                    } ?: cur.backdropMode,
                    maskFeatherPx = p["maskFeatherPx"]?.toIntOrNull() ?: cur.maskFeatherPx,
                    maskDilationPx = p["maskDilationPx"]?.toIntOrNull() ?: cur.maskDilationPx,
                    maskHistory = restoredMask,
                    statusMessage = UiText.StringResource(R.string.local_ai_msg_resumed_draft)
                )
            }
        }
    }

    fun discardSavedDraft() {
        viewModelScope.launch {
            studioDraftManager?.clearDraft(StudioDraftDomain.LOCAL_AI_STUDIO)
        }
    }

    override fun onCleared() {
        recompositeJob?.cancel()
        cutoutAlphaResult = null
        galleryBackdropBitmap = null
        samMaskAlpha = null
        samPositivePoints.clear()
        samNegativePoints.clear()
        internalState.update {
            it.copy(
                sourcePreviewBitmap = null,
                resultPreviewBitmap = null,
                samOverlayBitmap = null,
                maskHistory = UnifiedMaskHistoryState()
            )
        }
        screenLease?.close()
        super.onCleared()
    }

    companion object {
        val SOLID_COLOR_SWATCHES: List<Int> = listOf(
            Color.WHITE,
            Color.BLACK,
            Color.rgb(244, 245, 247),
            Color.rgb(30, 64, 175),
            Color.rgb(16, 185, 129),
            Color.rgb(239, 68, 68),
            Color.rgb(245, 158, 11),
            Color.rgb(124, 58, 237)
        )

        val GRADIENT_PRESETS: List<Pair<Int, Int>> = listOf(
            Color.rgb(59, 130, 246) to Color.rgb(147, 51, 234),
            Color.rgb(249, 115, 22) to Color.rgb(236, 72, 153),
            Color.rgb(16, 185, 129) to Color.rgb(6, 182, 212),
            Color.rgb(15, 23, 42) to Color.rgb(51, 65, 85)
        )

        fun factory(
            context: Context,
            modelRepository: LocalAiModelRepository,
            imageEngine: LocalAiImageEngine,
            settingsPreferences: AppSettingsPreferences,
            activityHistoryRepository: ActivityHistoryRepository? = null,
            studioDraftManager: StudioDraftManager? = null,
            onnxSessionPool: OnnxSessionPool? = null,
            initialTool: LocalAiStudioTool = LocalAiStudioTool.BACKGROUND_REMOVER,
            initialPhotoUri: Uri? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LocalAiStudioViewModel(
                    appContext = context.applicationContext,
                    modelRepository = modelRepository,
                    imageEngine = imageEngine,
                    settingsPreferences = settingsPreferences,
                    activityHistoryRepository = activityHistoryRepository,
                    studioDraftManager = studioDraftManager,
                    onnxSessionPool = onnxSessionPool,
                    initialTool = initialTool,
                    initialPhotoUri = initialPhotoUri
                ) as T
            }
        }
    }
}
