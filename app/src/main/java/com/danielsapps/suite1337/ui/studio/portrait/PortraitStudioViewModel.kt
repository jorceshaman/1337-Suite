package com.danielsapps.suite1337.ui.studio.portrait

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.studio.portrait.BlemishTapPoint
import com.danielsapps.suite1337.core.studio.portrait.BokehApertureShape
import com.danielsapps.suite1337.core.studio.portrait.FreezeMaskStroke
import com.danielsapps.suite1337.core.studio.portrait.LiquifyWarpStroke
import com.danielsapps.suite1337.core.studio.portrait.ParallaxMotionPreset
import com.danielsapps.suite1337.core.studio.portrait.PortraitAnalysisBundle
import com.danielsapps.suite1337.core.studio.portrait.PortraitEditState
import com.danielsapps.suite1337.core.studio.portrait.PortraitRetouchParams
import com.danielsapps.suite1337.core.studio.portrait.PortraitStudioPipeline
import com.danielsapps.suite1337.core.studio.portrait.RedEyeFixMode
import com.danielsapps.suite1337.core.studio.portrait.RelightPreset
import com.danielsapps.suite1337.core.studio.portrait.VirtualLightSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class PortraitStudioTab { RELIGHT, BOKEH, RETOUCH }
enum class RetouchTouchTool { NONE, BLEMISH, LIQUIFY, FREEZE }

data class PortraitStudioUiState(
    val sourceUri: Uri? = null,
    val displayName: String = "",
    val activeTab: PortraitStudioTab = PortraitStudioTab.RELIGHT,
    val editState: PortraitEditState = PortraitEditState(),
    val selectedLightId: Int? = null,
    val retouchTouchTool: RetouchTouchTool = RetouchTouchTool.NONE,
    val showBefore: Boolean = false,
    val isAnalyzing: Boolean = false,
    val isRendering: Boolean = false,
    val isExporting: Boolean = false,
    val isPreparingGfpgan: Boolean = false,
    val parallaxProgressPct: Int = 0,
    val faceCount: Int = 0,
    val hasDepthV2: Boolean = false,
    val hasModnetMatte: Boolean = false,
    val hasYuNet: Boolean = false,
    val hasGfpgan: Boolean = false,
    val gfpganCacheReady: Boolean = false,
    val sourceBitmap: Bitmap? = null,
    val previewBitmap: Bitmap? = null,
    val exportedUri: Uri? = null,
    val exportedParallaxUri: Uri? = null,
    val statusMessage: String? = null,
    @param:StringRes @get:StringRes val errorRes: Int? = null,
    val errorMessage: String? = null
)

class PortraitStudioViewModel(
    private val pipeline: PortraitStudioPipeline,
    private val leaseManager: OnnxSessionLeaseManager,
    private val onMediaSaved: () -> Unit = {}
) : ViewModel() {

    private val screenLease = leaseManager.acquireScreenLease("portrait_studio")

    private val _uiState = MutableStateFlow(PortraitStudioUiState())
    val uiState: StateFlow<PortraitStudioUiState> = _uiState.asStateFlow()

    private var bundle: PortraitAnalysisBundle? = null
    private var basePixels: IntArray? = null
    private var gfpganPixels: IntArray? = null
    private var renderJob: Job? = null
    private var nextLightId = 10

    fun loadPhoto(uri: Uri) {
        if (_uiState.value.sourceUri == uri && bundle != null) return
        _uiState.update {
            it.copy(
                sourceUri = uri, isAnalyzing = true, errorRes = null, errorMessage = null, statusMessage = null,
                exportedUri = null, exportedParallaxUri = null, gfpganCacheReady = false
            )
        }
        gfpganPixels = null
        viewModelScope.launch {
            runCatching { pipeline.loadAndAnalyze(uri, maxSidePx = 1080) }
                .onSuccess { analyzed ->
                    bundle = analyzed
                    val px = IntArray(analyzed.width * analyzed.height)
                    analyzed.sourceBitmap.getPixels(px, 0, analyzed.width, 0, 0, analyzed.width, analyzed.height)
                    basePixels = px
                    val initialState = PortraitEditState()
                    _uiState.update {
                        it.copy(
                            displayName = analyzed.displayName,
                            isAnalyzing = false,
                            editState = initialState,
                            selectedLightId = null,
                            faceCount = analyzed.faces.size,
                            hasDepthV2 = analyzed.hasDepthV2,
                            hasModnetMatte = analyzed.hasModnetMatte,
                            hasYuNet = analyzed.hasYuNet,
                            hasGfpgan = analyzed.hasGfpgan,
                            sourceBitmap = analyzed.sourceBitmap,
                            previewBitmap = analyzed.sourceBitmap
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isAnalyzing = false, errorRes = R.string.portrait_err_decode_failed, errorMessage = err.message) }
                }
        }
    }

    fun selectTab(tab: PortraitStudioTab) = _uiState.update { it.copy(activeTab = tab) }
    fun toggleBeforeAfter() = _uiState.update { it.copy(showBefore = !it.showBefore) }
    fun selectLight(id: Int) = _uiState.update { it.copy(selectedLightId = id) }
    fun setRetouchTouchTool(tool: RetouchTouchTool) = _uiState.update { it.copy(retouchTouchTool = tool) }

    fun applyRelightPreset(preset: RelightPreset) {
        val lights = RelightPreset.defaultLightsFor(preset)
        _uiState.update { st ->
            st.copy(
                editState = st.editState.copy(
                    relightPreset = preset,
                    lights = lights,
                    ambientFill = RelightPreset.ambientFillFor(preset),
                    backgroundDim = RelightPreset.backgroundDimFor(preset)
                ),
                selectedLightId = lights.firstOrNull()?.id
            )
        }
        scheduleRender()
    }

    fun addVirtualLight() {
        val current = _uiState.value.editState.lights
        if (current.size >= 4) return
        val newId = nextLightId++
        val added = VirtualLightSource(
            id = newId, x = 0.50f, y = 0.25f, z = 0.72f,
            colorArgb = 0xFFFFF4E6.toInt(), intensity = 1.0f, falloff = 1.1f
        )
        _uiState.update { st ->
            st.copy(
                editState = st.editState.copy(
                    relightPreset = if (st.editState.relightPreset == RelightPreset.NONE) RelightPreset.STUDIO else st.editState.relightPreset,
                    lights = st.editState.lights + added,
                    ambientFill = if (st.editState.lights.isEmpty()) 0.55f else st.editState.ambientFill
                ),
                selectedLightId = newId
            )
        }
        scheduleRender()
    }

    fun removeSelectedLight() {
        val sel = _uiState.value.selectedLightId ?: return
        _uiState.update { st ->
            val rem = st.editState.lights.filterNot { it.id == sel }
            st.copy(
                editState = st.editState.copy(lights = rem, ambientFill = if (rem.isEmpty()) 1.0f else st.editState.ambientFill),
                selectedLightId = rem.firstOrNull()?.id
            )
        }
        scheduleRender()
    }

    fun dragLightPosition(lightId: Int, xNorm: Float, yNorm: Float) {
        updateLight(lightId) { it.copy(x = xNorm.coerceIn(0f, 1f), y = yNorm.coerceIn(0f, 1f)) }
    }

    fun updateSelectedLightDepth(z: Float) {
        _uiState.value.selectedLightId?.let { id -> updateLight(id) { it.copy(z = z.coerceIn(0.15f, 1.8f)) } }
    }

    fun updateSelectedLightIntensity(intensity: Float) {
        _uiState.value.selectedLightId?.let { id -> updateLight(id) { it.copy(intensity = intensity.coerceIn(0f, 3.0f)) } }
    }

    fun updateSelectedLightFalloff(falloff: Float) {
        _uiState.value.selectedLightId?.let { id -> updateLight(id) { it.copy(falloff = falloff.coerceIn(0f, 4.0f)) } }
    }

    fun updateSelectedLightColor(argb: Int) {
        _uiState.value.selectedLightId?.let { id -> updateLight(id) { it.copy(colorArgb = argb) } }
    }

    fun updateAmbientFill(v: Float) = mutateEdit { it.copy(ambientFill = v.coerceIn(0.05f, 1.5f)) }
    fun updateBackgroundDim(v: Float) = mutateEdit { it.copy(backgroundDim = v.coerceIn(0f, 0.95f)) }

    private fun updateLight(id: Int, transform: (VirtualLightSource) -> VirtualLightSource) {
        mutateEdit { es -> es.copy(lights = es.lights.map { if (it.id == id) transform(it) else it }) }
    }

    // ---- Optical Bokeh & 2.5D Parallax ----
    fun setBokehEnabled(enabled: Boolean) = mutateEdit { it.copy(bokeh = it.bokeh.copy(enabled = enabled)) }
    fun setBokehFStop(fStop: Float) = mutateEdit { it.copy(bokeh = it.bokeh.copy(fStop = fStop.coerceIn(1.4f, 16f))) }
    fun setBokehHighlightBloom(bloom: Float) = mutateEdit { it.copy(bokeh = it.bokeh.copy(highlightBloom = bloom.coerceIn(0f, 1f))) }
    fun setBokehShape(shape: BokehApertureShape) = mutateEdit { it.copy(bokeh = it.bokeh.copy(apertureShape = shape)) }
    fun setBokehHairProtection(protect: Float) = mutateEdit { it.copy(bokeh = it.bokeh.copy(hairProtection = protect.coerceIn(0f, 1f))) }

    fun tapFocusPoint(xNorm: Float, yNorm: Float) {
        val b = bundle ?: return
        val nx = xNorm.coerceIn(0f, 1f); val ny = yNorm.coerceIn(0f, 1f)
        val px = (nx * (b.width - 1)).roundToInt().coerceIn(0, b.width - 1)
        val py = (ny * (b.height - 1)).roundToInt().coerceIn(0, b.height - 1)
        val focusDepth = b.depthMap[py * b.width + px].coerceIn(0f, 1f)
        mutateEdit { it.copy(bokeh = it.bokeh.copy(enabled = true, focusX = nx, focusY = ny, focusDepth = focusDepth)) }
    }

    fun setParallaxMotion(motion: ParallaxMotionPreset) =
        _uiState.update { it.copy(editState = it.editState.copy(parallax = it.editState.parallax.copy(motionPreset = motion))) }

    fun setParallaxDuration(sec: Float) =
        _uiState.update { it.copy(editState = it.editState.copy(parallax = it.editState.parallax.copy(durationSec = sec.coerceIn(1.5f, 6.0f)))) }

    // ---- Retouch ----
    fun updateRetouch(transform: (PortraitRetouchParams) -> PortraitRetouchParams) =
        mutateEdit { it.copy(retouch = transform(it.retouch)) }

    fun addBlemishTap(xNorm: Float, yNorm: Float) =
        updateRetouch { it.copy(blemishTaps = it.blemishTaps + BlemishTapPoint(xNorm.coerceIn(0f, 1f), yNorm.coerceIn(0f, 1f))) }

    fun clearBlemishTaps() = updateRetouch { it.copy(blemishTaps = emptyList()) }

    fun addLiquifyStroke(sx: Float, sy: Float, ex: Float, ey: Float) =
        updateRetouch {
            it.copy(liquifyStrokes = it.liquifyStrokes + LiquifyWarpStroke(sx.coerceIn(0f, 1f), sy.coerceIn(0f, 1f), ex.coerceIn(0f, 1f), ey.coerceIn(0f, 1f)))
        }

    fun addFreezeStroke(xNorm: Float, yNorm: Float) =
        updateRetouch { it.copy(freezeMaskStrokes = it.freezeMaskStrokes + FreezeMaskStroke(xNorm.coerceIn(0f, 1f), yNorm.coerceIn(0f, 1f))) }

    fun clearWarpAndFreeze() = updateRetouch { it.copy(liquifyStrokes = emptyList(), freezeMaskStrokes = emptyList()) }

    fun setRedEyeMode(mode: RedEyeFixMode) = updateRetouch { it.copy(redEyeMode = mode) }

    fun prepareGfpganCache() {
        val b = bundle ?: return
        if (_uiState.value.isPreparingGfpgan) return
        _uiState.update { it.copy(isPreparingGfpgan = true, errorRes = null, errorMessage = null) }
        viewModelScope.launch {
            runCatching { pipeline.generateGfpganCache(b.sourceBitmap) }
                .onSuccess { restored ->
                    if (restored != null) {
                        gfpganPixels = restored
                        _uiState.update {
                            it.copy(
                                isPreparingGfpgan = false,
                                gfpganCacheReady = true,
                                editState = it.editState.copy(retouch = it.editState.retouch.copy(gfpganBlend = 0.65f))
                            )
                        }
                        scheduleRender()
                    } else {
                        _uiState.update { it.copy(isPreparingGfpgan = false, errorRes = R.string.portrait_retouch_gfpgan_missing, errorMessage = null) }
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isPreparingGfpgan = false, errorRes = null, errorMessage = err.message) }
                }
        }
    }

    fun resetAll() {
        _uiState.update { it.copy(editState = PortraitEditState(), selectedLightId = null, showBefore = false, errorRes = null, errorMessage = null) }
        scheduleRender()
    }

    fun exportPhoto() {
        val bmp = _uiState.value.previewBitmap ?: return
        val name = _uiState.value.displayName.ifBlank { "portrait.jpg" }
        if (_uiState.value.isExporting) return
        _uiState.update { it.copy(isExporting = true, errorRes = null, errorMessage = null, exportedUri = null) }
        viewModelScope.launch {
            runCatching { pipeline.exportPortraitPhoto(bmp, name) }
                .onSuccess { uri ->
                    onMediaSaved()
                    _uiState.update { it.copy(isExporting = false, exportedUri = uri, statusMessage = uri.lastPathSegment) }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isExporting = false, errorRes = null, errorMessage = err.message) }
                }
        }
    }

    fun exportParallaxClip() {
        val b = bundle ?: return
        val bmp = _uiState.value.previewBitmap ?: b.sourceBitmap
        if (_uiState.value.isExporting) return
        _uiState.update { it.copy(isExporting = true, parallaxProgressPct = 0, errorRes = null, errorMessage = null, exportedParallaxUri = null) }
        viewModelScope.launch {
            runCatching {
                pipeline.parallaxExporter.exportParallaxMp4(
                    sourceBitmap = bmp,
                    depthMap = b.depthMap,
                    subjectMask = b.subjectMask,
                    originalDisplayName = b.displayName,
                    config = _uiState.value.editState.parallax,
                    onProgress = { pct -> _uiState.update { it.copy(parallaxProgressPct = pct) } }
                )
            }.onSuccess { uri ->
                onMediaSaved()
                _uiState.update { it.copy(isExporting = false, parallaxProgressPct = 100, exportedParallaxUri = uri, statusMessage = uri.lastPathSegment) }
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false, errorMessage = err.message) }
            }
        }
    }

    private fun mutateEdit(block: (PortraitEditState) -> PortraitEditState) {
        _uiState.update { it.copy(editState = block(it.editState)) }
        scheduleRender()
    }

    private fun scheduleRender() {
        val b = bundle ?: return
        val base = basePixels ?: return
        val stateSnapshot = _uiState.value.editState
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            delay(45L)
            _uiState.update { it.copy(isRendering = true) }
            val renderedBmp = withContext(Dispatchers.Default) {
                val outPx = pipeline.renderFrame(base, b, stateSnapshot, gfpganPixels)
                Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).apply {
                    setPixels(outPx, 0, b.width, 0, 0, b.width, b.height)
                }
            }
            _uiState.update { it.copy(isRendering = false, previewBitmap = renderedBmp) }
        }
    }

    override fun onCleared() {
        renderJob?.cancel()
        screenLease.close()
        super.onCleared()
    }

    companion object {
        fun factory(
            pipeline: PortraitStudioPipeline,
            leaseManager: OnnxSessionLeaseManager,
            onMediaSaved: () -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PortraitStudioViewModel(pipeline, leaseManager, onMediaSaved) as T
        }
    }
}
