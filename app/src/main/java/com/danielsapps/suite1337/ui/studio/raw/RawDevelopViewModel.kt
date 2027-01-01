package com.danielsapps.suite1337.ui.studio.raw

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.raw.ColorWheelGrade
import com.danielsapps.suite1337.core.studio.raw.CurveControlPoint
import com.danielsapps.suite1337.core.studio.raw.HslChannelAdjustment
import com.danielsapps.suite1337.core.studio.raw.HslColorChannel
import com.danielsapps.suite1337.core.studio.raw.LocalMaskAdjustments
import com.danielsapps.suite1337.core.studio.raw.LocalMaskComponent
import com.danielsapps.suite1337.core.studio.raw.LocalMaskSourceKind
import com.danielsapps.suite1337.core.studio.raw.MaskBooleanOp
import com.danielsapps.suite1337.core.studio.raw.NamedLocalMask
import com.danielsapps.suite1337.core.studio.raw.PointColorShift
import com.danielsapps.suite1337.core.studio.raw.RawBatchDevelopCoordinator
import com.danielsapps.suite1337.core.studio.raw.RawDevelopEngine
import com.danielsapps.suite1337.core.studio.raw.RawDevelopParams
import com.danielsapps.suite1337.core.studio.raw.RawExportFormat
import com.danielsapps.suite1337.core.studio.raw.RawLightroomGradingEngine
import com.danielsapps.suite1337.core.studio.raw.RawSourceMetadata
import com.danielsapps.suite1337.core.studio.raw.RawToneCurvePreset
import com.danielsapps.suite1337.core.studio.raw.RawWhiteBalanceMode
import com.danielsapps.suite1337.core.studio.raw.RawXmpPresetParser
import com.danielsapps.suite1337.core.studio.raw.RgbCurveChannel
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.ui.components.ORIGINAL_SWATCH_KEY
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RawDevelopTab(@param:StringRes @get:StringRes val labelRes: Int) {
    LIGHT_WB(R.string.raw_tab_light_wb),
    CURVES_OPTICS(R.string.lr_tab_curves_optics),
    HSL_WHEELS(R.string.lr_tab_hsl_wheels),
    MASKING(R.string.lr_tab_masking),
    EXPORT(R.string.raw_tab_export)
}

data class RawDevelopUiState(
    val sourceMeta: RawSourceMetadata? = null,
    val isLoadingSource: Boolean = false,
    val params: RawDevelopParams = RawDevelopParams(),
    val activeTab: RawDevelopTab = RawDevelopTab.LIGHT_WB,
    val activeHslChannel: HslColorChannel = HslColorChannel.RED,
    val activeCurveChannel: RgbCurveChannel = RgbCurveChannel.MASTER,
    val isPointColorEyedropperActive: Boolean = false,
    val isTapSelectMaskActive: Boolean = false,
    val isRunningMaskAi: Boolean = false,
    val selectedMaskId: String? = null,
    val hasCopiedDevelopParams: Boolean = false,
    val previewBitmap: Bitmap? = null,
    val originalBitmap: Bitmap? = null,
    val isComparingOriginal: Boolean = false,
    val availableLuts: List<LutEntryInfo> = emptyList(),
    val lutSwatches: Map<String, Bitmap> = emptyMap(),
    val showHistogram: Boolean = true,
    val showClippingZebra: Boolean = false,
    val exportFormat: RawExportFormat = RawExportFormat.PNG_16BIT,
    val exportQuality: Int = 92,
    val isExporting: Boolean = false,
    val exportPercent: Int = 0,
    val statusMessage: UiText? = null,
    val lastExportUri: Uri? = null,
    val errorMessage: UiText? = null
) {
    val selectedMask: NamedLocalMask?
        get() = params.grading.localMasks.firstOrNull { it.id == selectedMaskId }
            ?: params.grading.localMasks.firstOrNull()
}

class RawDevelopViewModel(
    private val rawEngine: RawDevelopEngine,
    private val lutRepository: LutRepository,
    private val router: MediaJobRouter,
    private val storage: ScopedMediaStorage,
    private val onEnqueueBackgroundJob: (MediaJob) -> Unit,
    private val onMediaSaved: () -> Unit = {},
    private val appContext: Context? = null,
    private val aiMaskRunner: LocalAiMaskingAndDepthRunner? = null,
    private val editConversionRegistry: UnifiedEditConversionRegistry? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(RawDevelopUiState())
    val uiState: StateFlow<RawDevelopUiState> = _uiState.asStateFlow()

    private var previewJob: Job? = null
    private var swatchJob: Job? = null
    private var exportJob: Job? = null
    private var ownSwatches: Boolean = false

    init {
        viewModelScope.launch {
            RawBatchDevelopCoordinator.copiedDevelopParams.collectLatest { copied ->
                _uiState.update { it.copy(hasCopiedDevelopParams = copied != null) }
            }
        }
    }

    fun loadSource(uri: Uri) {
        previewJob?.cancel(); swatchJob?.cancel()
        viewModelScope.launch {
            _uiState.update {
                it.copy(isLoadingSource = true, errorMessage = null, statusMessage = null, lastExportUri = null, isComparingOriginal = false)
            }
            runCatching { rawEngine.loadPreviewSource(uri) }.onSuccess { meta ->
                val defaultParams = RawDevelopParams()
                val orig = runCatching { rawEngine.renderPreviewBitmap(defaultParams, bypassAdjustments = true) }.getOrNull()
                val prevOrig = _uiState.value.originalBitmap; val prevDev = _uiState.value.previewBitmap
                _uiState.update {
                    it.copy(sourceMeta = meta, isLoadingSource = false, params = defaultParams, originalBitmap = orig, previewBitmap = null, selectedMaskId = null)
                }
                if (prevOrig != null && prevOrig !== orig && !prevOrig.isRecycled) prevOrig.recycle()
                if (prevDev != null && prevDev !== orig && !prevDev.isRecycled) prevDev.recycle()
                schedulePreviewRender(immediate = true)
                loadLutsAndSwatches(orig)
            }.onFailure { err ->
                _uiState.update { it.copy(isLoadingSource = false, errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun setActiveTab(tab: RawDevelopTab) = _uiState.update { it.copy(activeTab = tab) }
    fun setActiveHslChannel(ch: HslColorChannel) = _uiState.update { it.copy(activeHslChannel = ch) }
    fun setActiveCurveChannel(ch: RgbCurveChannel) = _uiState.update { it.copy(activeCurveChannel = ch) }
    fun setComparingOriginal(comparing: Boolean) = _uiState.update { it.copy(isComparingOriginal = comparing) }
    fun toggleHistogram() = _uiState.update { it.copy(showHistogram = !it.showHistogram) }
    fun toggleClippingZebra() = _uiState.update { it.copy(showClippingZebra = !it.showClippingZebra) }
    fun togglePointColorEyedropper() = _uiState.update { it.copy(isPointColorEyedropperActive = !it.isPointColorEyedropperActive, isTapSelectMaskActive = false) }
    fun toggleTapSelectMask() = _uiState.update { it.copy(isTapSelectMaskActive = !it.isTapSelectMaskActive, isPointColorEyedropperActive = false) }
    fun selectMask(maskId: String) = _uiState.update { it.copy(selectedMaskId = maskId) }

    fun updateParams(transform: (RawDevelopParams) -> RawDevelopParams) {
        _uiState.update { it.copy(params = transform(it.params).sanitized(), lastExportUri = null) }
        schedulePreviewRender(immediate = false)
    }

    fun setWhiteBalanceMode(mode: RawWhiteBalanceMode) = updateParams { cur ->
        cur.copy(wbMode = mode, tempKelvin = if (mode == RawWhiteBalanceMode.CUSTOM) cur.tempKelvin else mode.defaultTempKelvin, tint = if (mode == RawWhiteBalanceMode.CUSTOM) cur.tint else 0f)
    }

    fun setToneCurvePreset(preset: RawToneCurvePreset) = updateParams { it.copy(toneCurveAnchors = preset.anchors) }

    fun setToneCurveAnchor(index: Int, value: Float) {
        if (index !in 0..4) return
        updateParams { cur ->
            val next = cur.toneCurveAnchors.toMutableList()
            while (next.size < 5) next.add(RawDevelopParams.DEFAULT_CURVE_ANCHORS[next.size])
            next[index] = value.coerceIn(0f, 1f)
            cur.copy(toneCurveAnchors = next)
        }
    }

    fun updateHslChannel(channel: HslColorChannel, transform: (HslChannelAdjustment) -> HslChannelAdjustment) =
        updateParams { cur ->
            val next = cur.grading.hsl.withChannel(channel, transform(cur.grading.hsl.adjustmentFor(channel)))
            cur.copy(grading = cur.grading.copy(hsl = next))
        }

    fun samplePointColorAt(normX: Float, normY: Float) {
        val rgb = rawEngine.samplePreviewRgbAt(normX, normY) ?: return
        val hsl = FloatArray(3)
        RawLightroomGradingEngine.rgbToHsl(rgb.first, rgb.second, rgb.third, hsl)
        updateParams { cur ->
            val prev = cur.grading.hsl.pointColor ?: PointColorShift()
            cur.copy(grading = cur.grading.copy(hsl = cur.grading.hsl.copy(pointColor = prev.copy(targetHueDeg = hsl[0], targetSat = hsl[1], targetLum = hsl[2], enabled = true))))
        }
        _uiState.update { it.copy(isPointColorEyedropperActive = false) }
    }

    fun updatePointColor(transform: (PointColorShift) -> PointColorShift) = updateParams { cur ->
        val prev = cur.grading.hsl.pointColor ?: PointColorShift(enabled = true)
        cur.copy(grading = cur.grading.copy(hsl = cur.grading.hsl.copy(pointColor = transform(prev))))
    }

    fun updateColorWheel(slot: String, grade: ColorWheelGrade) = updateParams { cur ->
        val w = cur.grading.colorWheels
        val next = when (slot) {
            "shadows" -> w.copy(shadows = grade)
            "midtones" -> w.copy(midtones = grade)
            else -> w.copy(highlights = grade)
        }
        cur.copy(grading = cur.grading.copy(colorWheels = next))
    }

    fun updateRgbCurvePoints(channel: RgbCurveChannel, points: List<CurveControlPoint>) = updateParams { cur ->
        cur.copy(grading = cur.grading.copy(rgbCurves = cur.grading.rgbCurves.withChannel(channel, points)))
    }

    fun addNamedMask(name: String) {
        val m = NamedLocalMask(id = UUID.randomUUID().toString().take(8), name = name)
        updateParams { cur -> cur.copy(grading = cur.grading.copy(localMasks = cur.grading.localMasks + m)) }
        _uiState.update { it.copy(selectedMaskId = m.id) }
    }

    fun deleteMask(maskId: String) {
        updateParams { cur -> cur.copy(grading = cur.grading.copy(localMasks = cur.grading.localMasks.filterNot { it.id == maskId })) }
    }

    fun updateMask(maskId: String, transform: (NamedLocalMask) -> NamedLocalMask) = updateParams { cur ->
        cur.copy(grading = cur.grading.copy(localMasks = cur.grading.localMasks.map { if (it.id == maskId) transform(it) else it }))
    }

    fun updateMaskAdjustments(maskId: String, transform: (LocalMaskAdjustments) -> LocalMaskAdjustments) =
        updateMask(maskId) { it.copy(adjustments = transform(it.adjustments)) }

    fun addMaskComponent(kind: LocalMaskSourceKind, op: MaskBooleanOp = MaskBooleanOp.ADD, defaultMaskName: String = "Mask") {
        val targetMask = _uiState.value.selectedMask ?: NamedLocalMask(name = defaultMaskName).also { created ->
            updateParams { cur -> cur.copy(grading = cur.grading.copy(localMasks = cur.grading.localMasks + created)) }
            _uiState.update { it.copy(selectedMaskId = created.id) }
        }
        when (kind) {
            LocalMaskSourceKind.AI_SUBJECT -> runAiMaskComponent(targetMask.id, kind, op, null)
            LocalMaskSourceKind.AI_SKY_BACKGROUND -> runAiMaskComponent(targetMask.id, kind, op, null)
            LocalMaskSourceKind.TAP_SELECT_OBJECT -> _uiState.update { it.copy(isTapSelectMaskActive = true, isPointColorEyedropperActive = false, statusMessage = UiText.StringResource(R.string.lr_mask_tap_hint)) }
            else -> {
                val cmp = LocalMaskComponent(kind = kind, op = op)
                updateMask(targetMask.id) { it.copy(components = it.components + cmp) }
            }
        }
    }

    fun onPreviewCanvasTap(normX: Float, normY: Float, defaultMaskName: String = "Object") {
        val st = _uiState.value
        if (st.isPointColorEyedropperActive) {
            samplePointColorAt(normX, normY)
        } else if (st.isTapSelectMaskActive) {
            val maskId = st.selectedMask?.id ?: run {
                val m = NamedLocalMask(name = defaultMaskName)
                updateParams { cur -> cur.copy(grading = cur.grading.copy(localMasks = cur.grading.localMasks + m)) }
                _uiState.update { it.copy(selectedMaskId = m.id) }
                m.id
            }
            _uiState.update { it.copy(isTapSelectMaskActive = false) }
            runAiMaskComponent(maskId, LocalMaskSourceKind.TAP_SELECT_OBJECT, MaskBooleanOp.ADD, normX to normY)
        }
    }

    private fun runAiMaskComponent(maskId: String, kind: LocalMaskSourceKind, op: MaskBooleanOp, tapPoint: Pair<Float, Float>?) {
        val runner = aiMaskRunner ?: return
        val bmp = _uiState.value.originalBitmap ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningMaskAi = true, errorMessage = null) }
            runCatching {
                when (kind) {
                    LocalMaskSourceKind.AI_SUBJECT -> runner.segmentSubjectFromBitmap(bmp)
                    LocalMaskSourceKind.AI_SKY_BACKGROUND -> runner.generateSkyOrFarBackgroundMask(bmp)
                    LocalMaskSourceKind.TAP_SELECT_OBJECT -> runner.tapSelectObjectFromBitmap(bmp, listOf(tapPoint ?: (0.5f to 0.5f)))
                    else -> null
                }
            }.onSuccess { out ->
                if (out != null) {
                    val cmp = LocalMaskComponent(
                        kind = kind, op = op,
                        tapPointX = tapPoint?.first ?: 0.5f, tapPointY = tapPoint?.second ?: 0.5f,
                        rasterWidth = out.width, rasterHeight = out.height,
                        compressedAlphaBase64 = LocalMaskComponent.encodeRasterAlpha(out.alphaMask, out.width, out.height),
                        modelLabel = out.modelName
                    )
                    updateMask(maskId) { it.copy(components = it.components + cmp) }
                    _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.lr_mask_ready_fmt, out.modelName)) }
                }
                _uiState.update { it.copy(isRunningMaskAi = false) }
            }.onFailure { err ->
                _uiState.update { it.copy(isRunningMaskAi = false, errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun importXmpPreset(uri: Uri) {
        val ctx = appContext ?: return
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(StandardCharsets.UTF_8) } }.getOrNull()
            }
            val parsed = text?.let(RawXmpPresetParser::parseXmp)
            if (parsed != null) {
                updateParams { cur -> parsed.copy(preserveExif = cur.preserveExif, grading = parsed.grading.copy(localMasks = cur.grading.localMasks)) }
                _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.lr_xmp_imported)) }
            } else {
                _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.lr_xmp_invalid)) }
            }
        }
    }

    fun copyDevelopSettings() {
        RawBatchDevelopCoordinator.copyDevelopSettings(_uiState.value.params)
        _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.lr_settings_copied)) }
    }

    fun pasteDevelopSettings() {
        val copied = RawBatchDevelopCoordinator.copiedDevelopParams.value ?: return
        updateParams { cur -> copied.copy(preserveExif = cur.preserveExif) }
        _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.lr_settings_pasted)) }
    }

    fun batchApplyToPhotos(uris: List<Uri>, onQueued: () -> Unit = {}) {
        if (uris.isEmpty()) return
        val st = _uiState.value
        val title = storage.getString(R.string.lr_batch_develop_job_title, uris.size)
        RawBatchDevelopCoordinator.launchBatchDevelop(
            uris = uris, params = st.params, exportFormat = st.exportFormat, quality = st.exportQuality,
            router = router, storage = storage, registry = editConversionRegistry, batchTitle = title,
            onCompleted = { _, _ -> onMediaSaved() }
        )
        _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.lr_batch_develop_queued, uris.size)) }
        onQueued()
    }

    fun resetAll() {
        _uiState.update { it.copy(params = RawDevelopParams(preserveExif = it.params.preserveExif), lastExportUri = null, errorMessage = null, selectedMaskId = null) }
        schedulePreviewRender(immediate = true)
    }

    fun setExportFormat(format: RawExportFormat) = _uiState.update { it.copy(exportFormat = format) }
    fun setExportQuality(quality: Int) = _uiState.update { it.copy(exportQuality = quality.coerceIn(40, 100)) }
    fun setPreserveExif(preserve: Boolean) = _uiState.update { it.copy(params = it.params.copy(preserveExif = preserve)) }

    fun loadLutsAndSwatches(thumbOverride: Bitmap? = _uiState.value.originalBitmap) {
        swatchJob?.cancel()
        swatchJob = viewModelScope.launch {
            val luts = runCatching { lutRepository.ensureStarterLutsAndList() }.getOrDefault(emptyList())
            val thumb = thumbOverride?.takeIf { !it.isRecycled }; val owns = thumb != null
            val swatches = LinkedHashMap<String, Bitmap>(luts.size + 1)
            runCatching {
                swatches[ORIGINAL_SWATCH_KEY] = lutRepository.renderSwatchPreview(thumb, null, swatchSizePx = 80)
                luts.forEach { entry -> swatches[entry.filePath] = lutRepository.renderSwatchPreview(thumb, entry.filePath, swatchSizePx = 80) }
            }
            val oldSwatches = _uiState.value.lutSwatches; val oldOwned = ownSwatches; ownSwatches = owns
            _uiState.update { it.copy(availableLuts = luts, lutSwatches = swatches) }
            if (oldOwned) oldSwatches.values.forEach { bmp -> if (!bmp.isRecycled && bmp !== thumb) bmp.recycle() }
        }
    }

    fun importLut(uri: Uri) {
        viewModelScope.launch {
            lutRepository.importLut(uri).onSuccess { entry ->
                updateParams { it.copy(lutFilePath = entry.filePath) }
                loadLutsAndSwatches()
                _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.lut_import_success, entry.displayName), errorMessage = null) }
            }.onFailure { err -> _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) } }
        }
    }

    fun deleteLut(entry: LutEntryInfo) {
        viewModelScope.launch {
            if (lutRepository.deleteLut(entry.filePath)) {
                if (_uiState.value.params.lutFilePath == entry.filePath) updateParams { it.copy(lutFilePath = null) }
                loadLutsAndSwatches()
            }
        }
    }

    fun developAndSave() {
        val state = _uiState.value; val meta = state.sourceMeta ?: return
        if (state.isExporting) return
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, exportPercent = 0, statusMessage = UiText.StringResource(R.string.raw_status_decoding), errorMessage = null, lastExportUri = null) }
            router.execute(buildDevelopJob(meta, state)).collect { progress ->
                when (progress) {
                    is MediaProgress.Queued -> _uiState.update { it.copy(isExporting = true, exportPercent = 5) }
                    is MediaProgress.Running -> _uiState.update { it.copy(isExporting = true, exportPercent = progress.percent.coerceIn(0, 100), statusMessage = progress.statusMessage?.let(UiText::DynamicString) ?: it.statusMessage) }
                    is MediaProgress.Success -> {
                        onMediaSaved()
                        _uiState.update { it.copy(isExporting = false, exportPercent = 100, lastExportUri = progress.outputUri, statusMessage = UiText.StringResource(R.string.raw_export_done, storage.resolveDisplayName(progress.outputUri))) }
                    }
                    is MediaProgress.Error -> _uiState.update { it.copy(isExporting = false, errorMessage = UserFriendlyErrorMapper.map(progress.throwable), statusMessage = null) }
                }
            }
        }
    }

    fun queueInActivityHub(onQueued: () -> Unit) {
        val state = _uiState.value; val meta = state.sourceMeta ?: return
        onEnqueueBackgroundJob(buildDevelopJob(meta, state))
        _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.raw_queued_snack), errorMessage = null) }
        onQueued()
    }

    fun renderHandoffForEditor(onReady: (Uri) -> Unit) {
        val state = _uiState.value; val meta = state.sourceMeta ?: return
        if (state.isExporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, exportPercent = 30, statusMessage = UiText.StringResource(R.string.raw_status_handoff), errorMessage = null) }
            val result = runCatching { rawEngine.renderHandoffUri(meta.uri, state.params, maxDimensionPx = 2560) }
            _uiState.update { it.copy(isExporting = false, exportPercent = 100, statusMessage = null) }
            result.onSuccess(onReady).onFailure { err -> _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) } }
        }
    }

    private fun buildDevelopJob(meta: RawSourceMetadata, state: RawDevelopUiState): MediaJob.DevelopRaw =
        MediaJob.DevelopRaw(
            inputUri = meta.uri,
            paramsJson = state.params.toJson(),
            exportFormatName = state.exportFormat.name,
            quality = state.exportQuality,
            maxDimensionPx = RawDevelopEngine.MAX_EXPORT_DIM_PX,
            summaryTitle = storage.getString(R.string.raw_job_title, meta.displayName)
        )

    private fun schedulePreviewRender(immediate: Boolean) {
        previewJob?.cancel()
        val params = _uiState.value.params
        if (_uiState.value.sourceMeta == null) return
        previewJob = viewModelScope.launch {
            if (!immediate) delay(60L)
            val rendered = runCatching { rawEngine.renderPreviewBitmap(params, bypassAdjustments = false) }.getOrNull() ?: return@launch
            val oldPreview = _uiState.value.previewBitmap; val orig = _uiState.value.originalBitmap
            _uiState.update { it.copy(previewBitmap = rendered) }
            if (oldPreview != null && oldPreview !== rendered && oldPreview !== orig && !oldPreview.isRecycled) oldPreview.recycle()
        }
    }

    override fun onCleared() {
        previewJob?.cancel(); swatchJob?.cancel(); exportJob?.cancel()
        val prev = _uiState.value.previewBitmap; val orig = _uiState.value.originalBitmap
        val swatches = _uiState.value.lutSwatches; val shouldRecycle = ownSwatches; ownSwatches = false
        _uiState.update { it.copy(previewBitmap = null, originalBitmap = null, lutSwatches = emptyMap()) }
        if (prev != null && !prev.isRecycled) prev.recycle()
        if (orig != null && orig !== prev && !orig.isRecycled) orig.recycle()
        if (shouldRecycle) swatches.values.forEach { if (!it.isRecycled && it !== orig && it !== prev) it.recycle() }
        super.onCleared()
    }

    companion object {
        fun factory(
            rawEngine: RawDevelopEngine,
            lutRepository: LutRepository,
            router: MediaJobRouter,
            storage: ScopedMediaStorage,
            onEnqueueBackgroundJob: (MediaJob) -> Unit,
            onMediaSaved: () -> Unit = {},
            appContext: Context? = null,
            aiMaskRunner: LocalAiMaskingAndDepthRunner? = null,
            editConversionRegistry: UnifiedEditConversionRegistry? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = RawDevelopViewModel(
                rawEngine, lutRepository, router, storage, onEnqueueBackgroundJob, onMediaSaved,
                appContext, aiMaskRunner, editConversionRegistry
            ) as T
        }
    }
}
