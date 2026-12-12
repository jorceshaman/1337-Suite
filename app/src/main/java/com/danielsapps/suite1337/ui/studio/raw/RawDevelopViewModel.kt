package com.danielsapps.suite1337.ui.studio.raw

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.raw.RawDevelopEngine
import com.danielsapps.suite1337.core.studio.raw.RawDevelopParams
import com.danielsapps.suite1337.core.studio.raw.RawExportFormat
import com.danielsapps.suite1337.core.studio.raw.RawSourceMetadata
import com.danielsapps.suite1337.core.studio.raw.RawToneCurvePreset
import com.danielsapps.suite1337.core.studio.raw.RawWhiteBalanceMode
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.ORIGINAL_SWATCH_KEY
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class RawDevelopTab(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    LIGHT_WB(R.string.raw_tab_light_wb),
    TONE_CURVE(R.string.raw_tab_curve),
    COLOR_LUT(R.string.raw_tab_color_lut),
    EXPORT(R.string.raw_tab_export)
}

data class RawDevelopUiState(
    val sourceMeta: RawSourceMetadata? = null,
    val isLoadingSource: Boolean = false,
    val params: RawDevelopParams = RawDevelopParams(),
    val activeTab: RawDevelopTab = RawDevelopTab.LIGHT_WB,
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
)

class RawDevelopViewModel(
    private val rawEngine: RawDevelopEngine,
    private val lutRepository: LutRepository,
    private val router: MediaJobRouter,
    private val storage: ScopedMediaStorage,
    private val onEnqueueBackgroundJob: (MediaJob) -> Unit,
    private val onMediaSaved: () -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(RawDevelopUiState())
    val uiState: StateFlow<RawDevelopUiState> = _uiState.asStateFlow()

    private var previewJob: Job? = null
    private var swatchJob: Job? = null
    private var exportJob: Job? = null
    private var ownSwatches: Boolean = false

    fun loadSource(uri: Uri) {
        previewJob?.cancel()
        swatchJob?.cancel()
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingSource = true,
                    errorMessage = null,
                    statusMessage = null,
                    lastExportUri = null,
                    isComparingOriginal = false
                )
            }
            runCatching {
                rawEngine.loadPreviewSource(uri)
            }.onSuccess { meta ->
                val defaultParams = RawDevelopParams()
                val orig = runCatching {
                    rawEngine.renderPreviewBitmap(defaultParams, bypassAdjustments = true)
                }.getOrNull()
                val prevOrig = _uiState.value.originalBitmap
                val prevDev = _uiState.value.previewBitmap
                _uiState.update {
                    it.copy(
                        sourceMeta = meta,
                        isLoadingSource = false,
                        params = defaultParams,
                        originalBitmap = orig,
                        previewBitmap = null
                    )
                }
                if (prevOrig != null && prevOrig !== orig && !prevOrig.isRecycled) prevOrig.recycle()
                if (prevDev != null && prevDev !== orig && !prevDev.isRecycled) prevDev.recycle()
                schedulePreviewRender(immediate = true)
                loadLutsAndSwatches(orig)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingSource = false,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun setActiveTab(tab: RawDevelopTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setComparingOriginal(comparing: Boolean) {
        _uiState.update { it.copy(isComparingOriginal = comparing) }
    }

    fun toggleHistogram() {
        _uiState.update { it.copy(showHistogram = !it.showHistogram) }
    }

    fun toggleClippingZebra() {
        _uiState.update { it.copy(showClippingZebra = !it.showClippingZebra) }
    }

    fun updateParams(transform: (RawDevelopParams) -> RawDevelopParams) {
        _uiState.update { it.copy(params = transform(it.params).sanitized(), lastExportUri = null) }
        schedulePreviewRender(immediate = false)
    }

    fun setWhiteBalanceMode(mode: RawWhiteBalanceMode) {
        updateParams { cur ->
            val temp = if (mode == RawWhiteBalanceMode.CUSTOM) cur.tempKelvin else mode.defaultTempKelvin
            val tint = if (mode == RawWhiteBalanceMode.CUSTOM) cur.tint else 0f
            cur.copy(wbMode = mode, tempKelvin = temp, tint = tint)
        }
    }

    fun setToneCurvePreset(preset: RawToneCurvePreset) {
        updateParams { it.copy(toneCurveAnchors = preset.anchors) }
    }

    fun setToneCurveAnchor(index: Int, value: Float) {
        if (index !in 0..4) return
        updateParams { cur ->
            val next = cur.toneCurveAnchors.toMutableList()
            while (next.size < 5) next.add(RawDevelopParams.DEFAULT_CURVE_ANCHORS[next.size])
            next[index] = value.coerceIn(0f, 1f)
            cur.copy(toneCurveAnchors = next)
        }
    }

    fun resetAll() {
        _uiState.update {
            it.copy(
                params = RawDevelopParams(preserveExif = it.params.preserveExif),
                lastExportUri = null,
                errorMessage = null
            )
        }
        schedulePreviewRender(immediate = true)
    }

    fun setExportFormat(format: RawExportFormat) {
        _uiState.update { it.copy(exportFormat = format) }
    }

    fun setExportQuality(quality: Int) {
        _uiState.update { it.copy(exportQuality = quality.coerceIn(40, 100)) }
    }

    fun setPreserveExif(preserve: Boolean) {
        _uiState.update { it.copy(params = it.params.copy(preserveExif = preserve)) }
    }

    fun loadLutsAndSwatches(thumbOverride: Bitmap? = _uiState.value.originalBitmap) {
        swatchJob?.cancel()
        swatchJob = viewModelScope.launch {
            val luts = runCatching { lutRepository.ensureStarterLutsAndList() }.getOrDefault(emptyList())
            val thumb = thumbOverride?.takeIf { !it.isRecycled }
            val owns = thumb != null
            val swatches = LinkedHashMap<String, Bitmap>(luts.size + 1)
            runCatching {
                swatches[ORIGINAL_SWATCH_KEY] = lutRepository.renderSwatchPreview(thumb, null, swatchSizePx = 80)
                luts.forEach { entry ->
                    swatches[entry.filePath] = lutRepository.renderSwatchPreview(thumb, entry.filePath, swatchSizePx = 80)
                }
            }
            val oldSwatches = _uiState.value.lutSwatches
            val oldOwned = ownSwatches
            ownSwatches = owns
            _uiState.update { it.copy(availableLuts = luts, lutSwatches = swatches) }
            if (oldOwned) {
                oldSwatches.values.forEach { bmp ->
                    if (!bmp.isRecycled && bmp !== thumb) bmp.recycle()
                }
            }
        }
    }

    fun importLut(uri: Uri) {
        viewModelScope.launch {
            lutRepository.importLut(uri).onSuccess { entry ->
                updateParams { it.copy(lutFilePath = entry.filePath) }
                loadLutsAndSwatches()
                _uiState.update {
                    it.copy(
                        statusMessage = UiText.StringResource(R.string.lut_import_success, entry.displayName),
                        errorMessage = null
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun deleteLut(entry: LutEntryInfo) {
        viewModelScope.launch {
            if (lutRepository.deleteLut(entry.filePath)) {
                if (_uiState.value.params.lutFilePath == entry.filePath) {
                    updateParams { it.copy(lutFilePath = null) }
                }
                loadLutsAndSwatches()
            }
        }
    }

    fun developAndSave() {
        val state = _uiState.value
        val meta = state.sourceMeta ?: return
        if (state.isExporting) return
        val job = buildDevelopJob(meta, state)
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    exportPercent = 0,
                    statusMessage = UiText.StringResource(R.string.raw_status_decoding),
                    errorMessage = null,
                    lastExportUri = null
                )
            }
            router.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Queued -> _uiState.update {
                        it.copy(isExporting = true, exportPercent = 5)
                    }
                    is MediaProgress.Running -> _uiState.update {
                        it.copy(
                            isExporting = true,
                            exportPercent = progress.percent.coerceIn(0, 100),
                            statusMessage = progress.statusMessage?.let { m -> UiText.DynamicString(m) }
                                ?: it.statusMessage
                        )
                    }
                    is MediaProgress.Success -> {
                        onMediaSaved()
                        val savedName = storage.resolveDisplayName(progress.outputUri)
                        _uiState.update {
                            it.copy(
                                isExporting = false,
                                exportPercent = 100,
                                lastExportUri = progress.outputUri,
                                statusMessage = UiText.StringResource(R.string.raw_export_done, savedName)
                            )
                        }
                    }
                    is MediaProgress.Error -> _uiState.update {
                        it.copy(
                            isExporting = false,
                            errorMessage = UserFriendlyErrorMapper.map(progress.throwable),
                            statusMessage = null
                        )
                    }
                }
            }
        }
    }

    fun queueInActivityHub(onQueued: () -> Unit) {
        val state = _uiState.value
        val meta = state.sourceMeta ?: return
        val job = buildDevelopJob(meta, state)
        onEnqueueBackgroundJob(job)
        _uiState.update {
            it.copy(
                statusMessage = UiText.StringResource(R.string.raw_queued_snack),
                errorMessage = null
            )
        }
        onQueued()
    }

    fun renderHandoffForEditor(onReady: (Uri) -> Unit) {
        val state = _uiState.value
        val meta = state.sourceMeta ?: return
        if (state.isExporting) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    exportPercent = 30,
                    statusMessage = UiText.StringResource(R.string.raw_status_handoff),
                    errorMessage = null
                )
            }
            val result = runCatching {
                rawEngine.renderHandoffUri(meta.uri, state.params, maxDimensionPx = 2560)
            }
            _uiState.update { it.copy(isExporting = false, exportPercent = 100, statusMessage = null) }
            result.onSuccess(onReady).onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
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
            val rendered = runCatching {
                rawEngine.renderPreviewBitmap(params, bypassAdjustments = false)
            }.getOrNull() ?: return@launch
            val oldPreview = _uiState.value.previewBitmap
            val orig = _uiState.value.originalBitmap
            _uiState.update { it.copy(previewBitmap = rendered) }
            if (oldPreview != null && oldPreview !== rendered && oldPreview !== orig && !oldPreview.isRecycled) {
                oldPreview.recycle()
            }
        }
    }

    override fun onCleared() {
        previewJob?.cancel()
        swatchJob?.cancel()
        exportJob?.cancel()
        val prev = _uiState.value.previewBitmap
        val orig = _uiState.value.originalBitmap
        val swatches = _uiState.value.lutSwatches
        val shouldRecycleSwatches = ownSwatches
        ownSwatches = false
        _uiState.update {
            it.copy(previewBitmap = null, originalBitmap = null, lutSwatches = emptyMap())
        }
        if (prev != null && !prev.isRecycled) prev.recycle()
        if (orig != null && orig !== prev && !orig.isRecycled) orig.recycle()
        if (shouldRecycleSwatches) {
            swatches.values.forEach { bmp ->
                if (!bmp.isRecycled && bmp !== orig && bmp !== prev) bmp.recycle()
            }
        }
        super.onCleared()
    }

    companion object {
        fun factory(
            rawEngine: RawDevelopEngine,
            lutRepository: LutRepository,
            router: MediaJobRouter,
            storage: ScopedMediaStorage,
            onEnqueueBackgroundJob: (MediaJob) -> Unit,
            onMediaSaved: () -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return RawDevelopViewModel(
                    rawEngine = rawEngine,
                    lutRepository = lutRepository,
                    router = router,
                    storage = storage,
                    onEnqueueBackgroundJob = onEnqueueBackgroundJob,
                    onMediaSaved = onMediaSaved
                ) as T
            }
        }
    }
}
