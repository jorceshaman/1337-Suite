package com.danielsapps.suite1337.ui.photo

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Interests
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ResumeStudioDraftBanner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.drafts.DraftLayerProjectSnapshot
import com.danielsapps.suite1337.core.drafts.DraftLayerSnapshot
import com.danielsapps.suite1337.core.drafts.StudioDraftDomain
import com.danielsapps.suite1337.core.drafts.StudioDraftEnvelope
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.drafts.StudioDraftSummary
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.MediaSizeEstimator
import com.danielsapps.suite1337.core.media.EstimatedSizeResult
import com.danielsapps.suite1337.core.media.photo.BrushStroke
import com.danielsapps.suite1337.core.media.photo.BrushToolType
import com.danielsapps.suite1337.core.media.photo.ColorAdjustments
import com.danielsapps.suite1337.core.media.photo.LayerCompositor
import com.danielsapps.suite1337.core.media.photo.LayerStudioProject
import com.danielsapps.suite1337.core.media.photo.NormalizedPoint
import com.danielsapps.suite1337.core.media.photo.PhotoFilterPreset
import com.danielsapps.suite1337.core.media.photo.StudioBlendMode
import com.danielsapps.suite1337.core.media.photo.StudioFontStyle
import com.danielsapps.suite1337.core.media.photo.StudioLayer
import com.danielsapps.suite1337.core.media.photo.StudioShapeType
import com.danielsapps.suite1337.core.media.photo.StudioTextAlign
import com.danielsapps.suite1337.core.media.photo.UndoRedoStack
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.components.LutGradingStripCard
import com.danielsapps.suite1337.ui.components.ORIGINAL_SWATCH_KEY
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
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
import kotlin.math.abs

enum class LayerStudioToolTab(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    LAYERS(R.string.layer_studio_tab_layers, "Layers"),
    ADJUST(R.string.layer_studio_tab_adjust, "Adjust & Filters"),
    BRUSH(R.string.layer_studio_tab_brush, "Brush / Privacy"),
    TEXT_SHAPE(R.string.layer_studio_tab_text_shape, "Text & Shapes"),
    EXPORT(R.string.layer_studio_tab_export, "Export")
}

data class LayerPhotoEditorUiState(
    val project: LayerStudioProject? = null,
    val selectedLayerId: String? = null,
    val activeTab: LayerStudioToolTab = LayerStudioToolTab.LAYERS,
    val compositePreview: Bitmap? = null,
    val sourceWidthPx: Int = 0,
    val sourceHeightPx: Int = 0,
    val sourceBytes: Long? = null,
    val snapVerticalCenter: Boolean = false,
    val snapHorizontalCenter: Boolean = false,
    // Brush settings
    val activeBrushTool: BrushToolType = BrushToolType.FREEHAND_PEN,
    val brushColorArgb: Int = 0xFFFF3B30.toInt(),
    val brushWidthFraction: Float = 0.025f,
    val brushSoftness: Float = 0.25f,
    // Undo/Redo
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    // Export & Size Estimate
    val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val quality: Int = 95,
    val maxOutputDimensionPx: Int = 4096,
    val preserveGainmap: Boolean = true,
    val liveSizeEstimate: EstimatedSizeResult? = null,
    val isExporting: Boolean = false,
    val exportPercent: Int = 0,
    val exportStatus: UiText? = null,
    val lastExportUri: Uri? = null,
    val errorMessage: UiText? = null,
    val pendingDraftSummary: StudioDraftSummary? = null,
    // 3D LUT grading & live histogram
    val availableLuts: List<LutEntryInfo> = emptyList(),
    val lutSwatches: Map<String, Bitmap> = emptyMap(),
    val showHistogram: Boolean = false,
    val showClippingZebra: Boolean = false
) {
    val selectedLayer: StudioLayer?
        get() = project?.layers?.firstOrNull { it.id == selectedLayerId }
}

class LayerPhotoEditorViewModel(
    private val router: MediaJobRouter,
    private val compositor: LayerCompositor,
    private val transcoder: ImageFormatTranscoder,
    private val storage: ScopedMediaStorage,
    private val onMediaSaved: () -> Unit = {},
    private val studioDraftManager: StudioDraftManager? = null,
    private val lutRepository: LutRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(LayerPhotoEditorUiState())
    val uiState: StateFlow<LayerPhotoEditorUiState> = _uiState.asStateFlow()

    private val history = UndoRedoStack<LayerStudioProject>(maxHistory = 40)
    private var preGestureSnapshot: LayerStudioProject? = null
    private var previewBaseBitmap: Bitmap? = null
    private val previewOverlayBitmaps = mutableMapOf<String, Bitmap>()
    private var pendingOverlayUris: MutableList<Uri> = mutableListOf()
    private var renderJob: Job? = null
    private var estimateJob: Job? = null
    private var exportJob: Job? = null
    private var lutSwatchJob: Job? = null
    private var ownLutSwatches: Boolean = false

    init {
        if (studioDraftManager != null) {
            viewModelScope.launch {
                studioDraftManager.observeDraftSummary(StudioDraftDomain.LAYER_PHOTO_STUDIO)
                    .collectLatest { summary ->
                        _uiState.update { it.copy(pendingDraftSummary = summary) }
                    }
            }
        }
    }

    fun setActiveTab(tab: LayerStudioToolTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun queueOverlayIfPending(overlayUri: Uri) {
        if (_uiState.value.project != null) {
            addImageOverlay(
                overlayUri,
                defaultName = storage.getString(R.string.layer_studio_default_qr_overlay)
            )
        } else {
            pendingOverlayUris.add(overlayUri)
        }
    }

    fun loadBasePhoto(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null, lastExportUri = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = transcoder.decodeBitmap(uri, maxDimensionPx = 1080)
                    val bytes = storage.resolveFileSizeBytes(uri)
                    bmp to bytes
                }
            }
            result.onSuccess { (bmp, bytes) ->
                previewBaseBitmap = bmp
                previewOverlayBitmaps.clear()
                val baseLayer = StudioLayer.BasePhoto(
                    photoUri = uri.toString(),
                    name = storage.resolveDisplayName(uri)
                )
                val initialProject = LayerStudioProject(
                    basePhotoUri = uri.toString(),
                    layers = listOf(baseLayer)
                )
                history.clear()
                preGestureSnapshot = null
                _uiState.update {
                    it.copy(
                        project = initialProject,
                        selectedLayerId = baseLayer.id,
                        sourceWidthPx = bmp.width,
                        sourceHeightPx = bmp.height,
                        sourceBytes = bytes,
                        canUndo = history.canUndo,
                        canRedo = history.canRedo,
                        errorMessage = null
                    )
                }
                val queued = pendingOverlayUris.toList()
                pendingOverlayUris.clear()
                queued.forEach {
                    addImageOverlay(
                        it,
                        defaultName = storage.getString(R.string.layer_studio_default_qr_overlay)
                    )
                }
                schedulePreviewRender()
                loadLutsAndSwatches()
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    private fun commitProject(updated: LayerStudioProject, pushHistory: Boolean = true) {
        val previous = _uiState.value.project
        if (pushHistory && previous != null) {
            history.recordBeforeMutation(preGestureSnapshot ?: previous)
            preGestureSnapshot = null
        } else if (!pushHistory && preGestureSnapshot == null && previous != null) {
            preGestureSnapshot = previous
        }
        _uiState.update {
            it.copy(
                project = updated,
                canUndo = history.canUndo,
                canRedo = history.canRedo,
                lastExportUri = null
            )
        }
        schedulePreviewRender()
    }

    fun undo() {
        val current = _uiState.value.project ?: return
        val prev = history.undo(current) ?: return
        preGestureSnapshot = null
        _uiState.update { state ->
            val selectedStillExists = prev.layers.any { it.id == state.selectedLayerId }
            state.copy(
                project = prev,
                selectedLayerId = if (selectedStillExists) state.selectedLayerId else prev.layers.lastOrNull()?.id,
                canUndo = history.canUndo,
                canRedo = history.canRedo
            )
        }
        schedulePreviewRender()
    }

    fun redo() {
        val current = _uiState.value.project ?: return
        val next = history.redo(current) ?: return
        preGestureSnapshot = null
        _uiState.update { state ->
            val selectedStillExists = next.layers.any { it.id == state.selectedLayerId }
            state.copy(
                project = next,
                selectedLayerId = if (selectedStillExists) state.selectedLayerId else next.layers.lastOrNull()?.id,
                canUndo = history.canUndo,
                canRedo = history.canRedo
            )
        }
        schedulePreviewRender()
    }

    fun selectLayer(id: String) {
        _uiState.update { it.copy(selectedLayerId = id) }
    }

    fun addImageOverlay(uri: Uri, defaultName: String? = null, isSubjectCutout: Boolean = false) {
        val project = _uiState.value.project ?: return
        val fallbackName = defaultName ?: storage.getString(
            if (isSubjectCutout) R.string.layer_studio_default_cutout else R.string.layer_studio_default_photo_layer
        )
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = transcoder.decodeBitmap(uri, maxDimensionPx = 900)
                    val name = storage.resolveDisplayName(uri).ifBlank { fallbackName }
                    name to bmp
                }
            }
            loaded.onSuccess { (name, bmp) ->
                previewOverlayBitmaps[uri.toString()] = bmp
                val newLayer = StudioLayer.ImageOverlay(
                    name = if (isSubjectCutout) storage.getString(R.string.layer_studio_cutout_named, name) else name,
                    imageUri = uri.toString(),
                    isSubjectCutout = isSubjectCutout
                )
                val updated = project.copy(layers = project.layers + newLayer)
                commitProject(updated)
                _uiState.update { it.copy(selectedLayerId = newLayer.id) }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun addBrushLayer() {
        val project = _uiState.value.project ?: return
        val count = project.layers.count { it is StudioLayer.BrushDraw } + 1
        val layer = StudioLayer.BrushDraw(
            name = storage.getString(R.string.layer_studio_brush_layer_named, count)
        )
        commitProject(project.copy(layers = project.layers + layer))
        _uiState.update { it.copy(selectedLayerId = layer.id, activeTab = LayerStudioToolTab.BRUSH) }
    }

    fun addTextLayer() {
        val project = _uiState.value.project ?: return
        val count = project.layers.count { it is StudioLayer.TextOverlay } + 1
        val layer = StudioLayer.TextOverlay(
            name = storage.getString(R.string.layer_studio_text_layer_named, count),
            text = storage.getString(R.string.layer_studio_text_default)
        )
        commitProject(project.copy(layers = project.layers + layer))
        _uiState.update { it.copy(selectedLayerId = layer.id, activeTab = LayerStudioToolTab.TEXT_SHAPE) }
    }

    fun addShapeLayer(shapeType: StudioShapeType = StudioShapeType.STAR) {
        val project = _uiState.value.project ?: return
        val layer = StudioLayer.ShapeSticker(
            name = storage.getString(shapeType.labelRes),
            shapeType = shapeType
        )
        commitProject(project.copy(layers = project.layers + layer))
        _uiState.update { it.copy(selectedLayerId = layer.id, activeTab = LayerStudioToolTab.TEXT_SHAPE) }
    }

    fun updateLayer(layerId: String, pushHistory: Boolean = true, transform: (StudioLayer) -> StudioLayer) {
        val project = _uiState.value.project ?: return
        val updated = project.copy(
            layers = project.layers.map { if (it.id == layerId) transform(it) else it }
        )
        commitProject(updated, pushHistory = pushHistory)
    }

    fun toggleVisibility(layerId: String) {
        updateLayer(layerId) { it.withCommon(visible = !it.visible) }
    }

    fun toggleLock(layerId: String) {
        updateLayer(layerId) { it.withCommon(locked = !it.locked) }
    }

    fun duplicateLayer(layerId: String) {
        val project = _uiState.value.project ?: return
        val idx = project.layers.indexOfFirst { it.id == layerId }
        if (idx < 0) return
        val copy = project.layers[idx].duplicateWithNewId()
        val list = project.layers.toMutableList().apply { add(idx + 1, copy) }
        commitProject(project.copy(layers = list))
        _uiState.update { it.copy(selectedLayerId = copy.id) }
    }

    fun deleteLayer(layerId: String) {
        val project = _uiState.value.project ?: return
        val target = project.layers.firstOrNull { it.id == layerId } ?: return
        if (target is StudioLayer.BasePhoto) return
        val remaining = project.layers.filterNot { it.id == layerId }
        commitProject(project.copy(layers = remaining))
        _uiState.update { state ->
            state.copy(
                selectedLayerId = if (state.selectedLayerId == layerId) remaining.lastOrNull()?.id else state.selectedLayerId
            )
        }
    }

    fun moveLayerOrder(layerId: String, delta: Int) {
        val project = _uiState.value.project ?: return
        val idx = project.layers.indexOfFirst { it.id == layerId }
        val target = idx + delta
        if (idx <= 0 || target <= 0 || target !in project.layers.indices) return // keep BasePhoto at index 0
        val list = project.layers.toMutableList()
        val item = list.removeAt(idx)
        list.add(target, item)
        commitProject(project.copy(layers = list))
    }

    fun updateBaseAdjustments(transform: (ColorAdjustments) -> ColorAdjustments) {
        val base = _uiState.value.project?.baseLayer ?: return
        updateLayer(base.id, pushHistory = false) { layer ->
            if (layer is StudioLayer.BasePhoto) layer.copy(adjustments = transform(layer.adjustments)) else layer
        }
    }

    fun commitCurrentSnapshotToHistory() {
        val before = preGestureSnapshot ?: return
        history.recordBeforeMutation(before)
        preGestureSnapshot = null
        _uiState.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    fun toggleHistogram() {
        _uiState.update { it.copy(showHistogram = !it.showHistogram) }
    }

    fun toggleClippingZebra() {
        _uiState.update { it.copy(showClippingZebra = !it.showClippingZebra) }
    }

    fun loadLutsAndSwatches() {
        val repo = lutRepository ?: return
        lutSwatchJob?.cancel()
        lutSwatchJob = viewModelScope.launch {
            val luts = runCatching { repo.ensureStarterLutsAndList() }.getOrDefault(emptyList())
            val thumb = previewBaseBitmap?.takeIf { !it.isRecycled }
            val owns = thumb != null
            val swatches = LinkedHashMap<String, Bitmap>(luts.size + 1)
            runCatching {
                swatches[ORIGINAL_SWATCH_KEY] = repo.renderSwatchPreview(thumb, null, swatchSizePx = 80)
                luts.forEach { entry ->
                    swatches[entry.filePath] = repo.renderSwatchPreview(thumb, entry.filePath, swatchSizePx = 80)
                }
            }
            val oldSwatches = _uiState.value.lutSwatches
            val oldOwned = ownLutSwatches
            ownLutSwatches = owns
            _uiState.update { it.copy(availableLuts = luts, lutSwatches = swatches) }
            if (oldOwned) {
                oldSwatches.values.forEach { bmp ->
                    if (!bmp.isRecycled && bmp !== thumb) bmp.recycle()
                }
            }
        }
    }

    fun importLut(uri: Uri) {
        val repo = lutRepository ?: return
        viewModelScope.launch {
            repo.importLut(uri).onSuccess { entry ->
                setLut(entry.filePath)
                loadLutsAndSwatches()
                _uiState.update {
                    it.copy(exportStatus = UiText.StringResource(R.string.lut_import_success, entry.displayName))
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun deleteLut(entry: LutEntryInfo) {
        val repo = lutRepository ?: return
        viewModelScope.launch {
            if (repo.deleteLut(entry.filePath)) {
                val curPath = _uiState.value.project?.baseLayer?.adjustments?.lutFilePath
                if (curPath == entry.filePath) {
                    setLut(null)
                }
                loadLutsAndSwatches()
            }
        }
    }

    fun setLut(filePath: String?) {
        val base = _uiState.value.project?.baseLayer ?: return
        updateLayer(base.id, pushHistory = true) { layer ->
            if (layer is StudioLayer.BasePhoto) {
                layer.copy(adjustments = layer.adjustments.copy(lutFilePath = filePath))
            } else layer
        }
    }

    fun setLutIntensity(intensity: Float) {
        val base = _uiState.value.project?.baseLayer ?: return
        val clamped = intensity.coerceIn(0f, 1f)
        updateLayer(base.id, pushHistory = false) { layer ->
            if (layer is StudioLayer.BasePhoto) {
                layer.copy(adjustments = layer.adjustments.copy(lutIntensity = clamped))
            } else layer
        }
    }

    fun resetAdjustments() {
        val base = _uiState.value.project?.baseLayer ?: return
        updateLayer(base.id, pushHistory = true) { layer ->
            if (layer is StudioLayer.BasePhoto) layer.copy(adjustments = ColorAdjustments()) else layer
        }
    }

    fun setBrushTool(tool: BrushToolType) {
        _uiState.update { it.copy(activeBrushTool = tool) }
    }

    fun setBrushColor(argb: Int) {
        _uiState.update { it.copy(brushColorArgb = argb) }
    }

    fun setBrushWidth(fraction: Float) {
        _uiState.update { it.copy(brushWidthFraction = fraction.coerceIn(0.005f, 0.12f)) }
    }

    fun setBrushSoftness(softness: Float) {
        _uiState.update { it.copy(brushSoftness = softness.coerceIn(0f, 1f)) }
    }

    fun appendBrushStroke(points: List<NormalizedPoint>) {
        if (points.size < 2) return
        val state = _uiState.value
        val project = state.project ?: return
        val selected = state.selectedLayer
        val targetLayer = if (selected is StudioLayer.BrushDraw && !selected.locked) {
            selected
        } else {
            val created = StudioLayer.BrushDraw(
                name = storage.getString(
                    R.string.layer_studio_brush_layer_named,
                    project.layers.count { it is StudioLayer.BrushDraw } + 1
                )
            )
            val updated = project.copy(layers = project.layers + created)
            commitProject(updated, pushHistory = false)
            _uiState.update { it.copy(selectedLayerId = created.id) }
            created
        }
        val stroke = BrushStroke(
            tool = state.activeBrushTool,
            colorArgb = state.brushColorArgb,
            widthFraction = state.brushWidthFraction,
            softness = state.brushSoftness,
            points = points
        )
        updateLayer(targetLayer.id, pushHistory = true) { layer ->
            if (layer is StudioLayer.BrushDraw) layer.copy(strokes = layer.strokes + stroke) else layer
        }
    }

    fun applyTransformToSelectedLayer(
        deltaNormX: Float,
        deltaNormY: Float,
        zoomFactor: Float,
        rotationDeltaDeg: Float
    ) {
        val state = _uiState.value
        val layer = state.selectedLayer ?: return
        if (layer.locked) return
        val snapThreshold = 0.025f

        fun snapCoord(value: Float): Pair<Float, Boolean> {
            val clamped = value.coerceIn(0.02f, 0.98f)
            return if (abs(clamped - 0.5f) <= snapThreshold) 0.5f to true else clamped to false
        }

        var snappedV = false
        var snappedH = false
        updateLayer(layer.id, pushHistory = false) { current ->
            when (current) {
                is StudioLayer.ImageOverlay -> {
                    val (nx, sv) = snapCoord(current.centerX + deltaNormX)
                    val (ny, sh) = snapCoord(current.centerY + deltaNormY)
                    snappedV = sv
                    snappedH = sh
                    current.copy(
                        centerX = nx,
                        centerY = ny,
                        scale = (current.scale * zoomFactor).coerceIn(0.08f, 4f),
                        rotationDeg = (current.rotationDeg + rotationDeltaDeg) % 360f
                    )
                }
                is StudioLayer.TextOverlay -> {
                    val (nx, sv) = snapCoord(current.centerX + deltaNormX)
                    val (ny, sh) = snapCoord(current.centerY + deltaNormY)
                    snappedV = sv
                    snappedH = sh
                    current.copy(
                        centerX = nx,
                        centerY = ny,
                        scale = (current.scale * zoomFactor).coerceIn(0.25f, 4f),
                        rotationDeg = (current.rotationDeg + rotationDeltaDeg) % 360f
                    )
                }
                is StudioLayer.ShapeSticker -> {
                    val (nx, sv) = snapCoord(current.centerX + deltaNormX)
                    val (ny, sh) = snapCoord(current.centerY + deltaNormY)
                    snappedV = sv
                    snappedH = sh
                    current.copy(
                        centerX = nx,
                        centerY = ny,
                        scale = (current.scale * zoomFactor).coerceIn(0.15f, 4f),
                        rotationDeg = (current.rotationDeg + rotationDeltaDeg) % 360f
                    )
                }
                else -> current
            }
        }
        _uiState.update { it.copy(snapVerticalCenter = snappedV, snapHorizontalCenter = snappedH) }
    }

    fun clearSnapGuides() {
        _uiState.update { it.copy(snapVerticalCenter = false, snapHorizontalCenter = false) }
        commitCurrentSnapshotToHistory()
    }

    fun setOutputFormat(format: ImageOutputFormat) {
        _uiState.update { it.copy(outputFormat = format) }
        scheduleSizeEstimate()
    }

    fun setQuality(quality: Int) {
        _uiState.update { it.copy(quality = quality.coerceIn(10, 100)) }
        scheduleSizeEstimate()
    }

    fun setMaxOutputDimension(dim: Int) {
        _uiState.update { it.copy(maxOutputDimensionPx = dim.coerceIn(720, 4096)) }
        scheduleSizeEstimate()
    }

    fun setPreserveGainmap(preserve: Boolean) {
        _uiState.update { it.copy(preserveGainmap = preserve) }
    }

    private fun schedulePreviewRender() {
        renderJob?.cancel()
        val project = _uiState.value.project ?: return
        val base = previewBaseBitmap ?: return
        renderJob = viewModelScope.launch {
            val rendered = withContext(Dispatchers.Default) {
                runCatching {
                    compositor.renderComposite(
                        project = project,
                        baseBitmapOverride = base,
                        overlayBitmaps = previewOverlayBitmaps.toMap(),
                        maxOutputDimensionPx = 960,
                        preserveGainmap = false
                    )
                }.getOrNull()
            }
            if (rendered != null) {
                _uiState.update { it.copy(compositePreview = rendered) }
                pruneUnusedOverlayBitmaps(project)
                scheduleSizeEstimate()
                checkpointLayerDraftIfMeaningful(project)
            }
        }
    }

    private fun checkpointLayerDraftIfMeaningful(project: LayerStudioProject) {
        val mgr = studioDraftManager ?: return
        if (!history.canUndo && project.layers.size <= 1) return
        val st = _uiState.value
        val layerSummaries = project.layers.map { layer ->
            DraftLayerSnapshot(
                id = layer.id,
                name = layer.name,
                kind = layer::class.java.simpleName,
                visible = layer.visible,
                locked = layer.locked,
                opacity = layer.opacity,
                blendMode = layer.blendMode.name
            )
        }
        mgr.scheduleAutoCheckpoint(
            scope = viewModelScope,
            envelope = StudioDraftEnvelope(
                domain = StudioDraftDomain.LAYER_PHOTO_STUDIO,
                draftId = "layer_photo",
                sourceUri = project.basePhotoUri,
                sourceDisplayName = project.baseLayer?.name
                    ?: storage.getString(R.string.layer_studio_draft_fallback_name),
                pipelineOrModeLabel = storage.getQuantityString(
                    R.plurals.layer_studio_draft_layers_summary,
                    project.layers.size,
                    project.layers.size
                ),
                updatedAtEpochMs = System.currentTimeMillis(),
                parameters = mapOf(
                    "outputFormat" to st.outputFormat.name,
                    "quality" to st.quality.toString(),
                    "maxOutputDimensionPx" to st.maxOutputDimensionPx.toString(),
                    "preserveGainmap" to st.preserveGainmap.toString()
                ),
                layerProjectSnapshot = DraftLayerProjectSnapshot(
                    canvasWidth = st.sourceWidthPx,
                    canvasHeight = st.sourceHeightPx,
                    activeLayerId = st.selectedLayerId,
                    layers = layerSummaries,
                    rawProjectJson = project.toJson()
                )
            )
        )
    }

    fun resumeSavedDraft() {
        val mgr = studioDraftManager ?: return
        viewModelScope.launch {
            val loaded = mgr.loadDraft(StudioDraftDomain.LAYER_PHOTO_STUDIO) ?: return@launch
            val env = loaded.envelope
            val rawProjectJson = env.layerProjectSnapshot?.rawProjectJson ?: return@launch
            val restoredProject = runCatching { LayerStudioProject.fromJson(rawProjectJson) }.getOrNull() ?: return@launch
            val baseUri = runCatching { Uri.parse(restoredProject.basePhotoUri) }.getOrNull() ?: return@launch
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    val baseBmp = transcoder.decodeBitmap(baseUri, maxDimensionPx = 1080)
                    val bytes = storage.resolveFileSizeBytes(baseUri)
                    val overlays = HashMap<String, Bitmap>()
                    restoredProject.layers.filterIsInstance<StudioLayer.ImageOverlay>().forEach { ov ->
                        runCatching {
                            val ovBmp = transcoder.decodeBitmap(Uri.parse(ov.imageUri), maxDimensionPx = 1080)
                            overlays[ov.id] = ovBmp
                        }
                    }
                    Triple(baseBmp, bytes, overlays)
                }.getOrNull()
            }
            if (decoded == null) {
                _uiState.update {
                    it.copy(errorMessage = UiText.StringResource(R.string.layer_studio_err_draft_missing))
                }
                return@launch
            }
            previewBaseBitmap = decoded.first
            previewOverlayBitmaps.clear()
            previewOverlayBitmaps.putAll(decoded.third)
            history.clear()
            preGestureSnapshot = null
            val p = env.parameters
            _uiState.update { cur ->
                cur.copy(
                    project = restoredProject,
                    selectedLayerId = env.layerProjectSnapshot.activeLayerId ?: restoredProject.layers.lastOrNull()?.id,
                    sourceWidthPx = decoded.first.width,
                    sourceHeightPx = decoded.first.height,
                    sourceBytes = decoded.second,
                    outputFormat = p["outputFormat"]?.let { n ->
                        ImageOutputFormat.entries.firstOrNull { it.name == n }
                    } ?: cur.outputFormat,
                    quality = p["quality"]?.toIntOrNull() ?: cur.quality,
                    maxOutputDimensionPx = p["maxOutputDimensionPx"]?.toIntOrNull() ?: cur.maxOutputDimensionPx,
                    preserveGainmap = p["preserveGainmap"]?.toBooleanStrictOrNull() ?: cur.preserveGainmap,
                    canUndo = history.canUndo,
                    canRedo = history.canRedo,
                    errorMessage = null
                )
            }
            schedulePreviewRender()
            loadLutsAndSwatches()
        }
    }

    fun discardSavedDraft() {
        viewModelScope.launch {
            studioDraftManager?.clearDraft(StudioDraftDomain.LAYER_PHOTO_STUDIO)
        }
    }

    private fun scheduleSizeEstimate() {
        estimateJob?.cancel()
        val state = _uiState.value
        val preview = state.compositePreview ?: return
        estimateJob = viewModelScope.launch {
            delay(180L)
            val estimate = withContext(Dispatchers.IO) {
                runCatching {
                    val scale = state.maxOutputDimensionPx.toFloat() / maxOf(preview.width, preview.height).coerceAtLeast(1).toFloat()
                    val targetW = if (scale < 1f) (preview.width * scale).toInt() else maxOf(preview.width, state.sourceWidthPx)
                    val targetH = if (scale < 1f) (preview.height * scale).toInt() else maxOf(preview.height, state.sourceHeightPx)
                    MediaSizeEstimator.probeBitmapOutputSize(
                        bitmap = preview,
                        targetWidth = targetW,
                        targetHeight = targetH,
                        originalBytes = state.sourceBytes,
                        outputFormat = state.outputFormat,
                        quality = state.quality
                    )
                }.getOrNull()
            }
            _uiState.update { it.copy(liveSizeEstimate = estimate) }
        }
    }

    fun exportToGallery() {
        val state = _uiState.value
        val project = state.project ?: return
        if (state.isExporting) return
        val job = MediaJob.LayerPhotoComposite(
            basePhotoUri = Uri.parse(project.basePhotoUri),
            projectJson = project.toJson(),
            maxOutputDimensionPx = state.maxOutputDimensionPx,
            outputFormat = state.outputFormat,
            quality = state.quality,
            preserveGainmap = state.preserveGainmap
        )
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    exportPercent = 0,
                    exportStatus = UiText.StringResource(R.string.layer_studio_status_compositing),
                    errorMessage = null
                )
            }
            router.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Running -> _uiState.update {
                        it.copy(
                            exportPercent = progress.percent,
                            exportStatus = progress.statusMessage?.let { m -> UiText.DynamicString(m) }
                                ?: UiText.StringResource(R.string.photo_status_processing)
                        )
                    }
                    is MediaProgress.Success -> {
                        onMediaSaved()
                        viewModelScope.launch {
                            studioDraftManager?.clearDraft(StudioDraftDomain.LAYER_PHOTO_STUDIO)
                        }
                        _uiState.update {
                            it.copy(
                                isExporting = false,
                                exportPercent = 100,
                                exportStatus = UiText.StringResource(R.string.layer_studio_saved_done),
                                lastExportUri = progress.outputUri
                            )
                        }
                    }
                    is MediaProgress.Error -> _uiState.update {
                        it.copy(
                            isExporting = false,
                            errorMessage = UserFriendlyErrorMapper.map(progress.throwable)
                        )
                    }
                    else -> Unit
                }
            }
        }
    }

    fun renderSmartShareTemp(onReady: (Uri) -> Unit) {
        val state = _uiState.value
        val project = state.project ?: return
        if (state.isExporting) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExporting = true,
                    exportPercent = 25,
                    exportStatus = UiText.StringResource(R.string.layer_studio_status_share_prep)
                )
            }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val base = transcoder.decodeBitmap(Uri.parse(project.basePhotoUri), state.maxOutputDimensionPx)
                    try {
                        val rendered = compositor.renderComposite(
                            project = project,
                            baseBitmapOverride = base,
                            maxOutputDimensionPx = state.maxOutputDimensionPx,
                            preserveGainmap = state.preserveGainmap
                        )
                        try {
                            if (state.preserveGainmap) {
                                ImageFormatTranscoder.copyGainmapIfPresent(base, rendered)
                            }
                            val scratch = storage.createSmartShareFile("layer_studio", state.outputFormat.extension)
                            transcoder.encodeBitmapToFile(rendered, state.outputFormat, state.quality, scratch)
                            storage.fileProviderUriFor(scratch)
                        } finally {
                            rendered.recycle()
                        }
                    } finally {
                        base.recycle()
                    }
                }
            }
            _uiState.update { it.copy(isExporting = false, exportPercent = 100, exportStatus = null) }
            res.onSuccess(onReady)
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    private fun pruneUnusedOverlayBitmaps(activeProject: LayerStudioProject) {
        if (previewOverlayBitmaps.isEmpty()) return
        val activeOverlayIds = activeProject.layers
            .filterIsInstance<StudioLayer.ImageOverlay>()
            .mapTo(HashSet()) { it.id }
        val iter = previewOverlayBitmaps.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.key !in activeOverlayIds) {
                val bmp = entry.value
                iter.remove()
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    override fun onCleared() {
        renderJob?.cancel()
        estimateJob?.cancel()
        exportJob?.cancel()
        lutSwatchJob?.cancel()
        pendingOverlayUris.clear()
        val base = previewBaseBitmap
        previewBaseBitmap = null
        val composite = _uiState.value.compositePreview
        val oldSwatches = _uiState.value.lutSwatches
        val shouldRecycleSwatches = ownLutSwatches
        ownLutSwatches = false
        _uiState.update { it.copy(compositePreview = null, project = null, lutSwatches = emptyMap()) }
        if (shouldRecycleSwatches) {
            oldSwatches.values.forEach { bmp ->
                if (!bmp.isRecycled && bmp !== base && bmp !== composite) bmp.recycle()
            }
        }
        previewOverlayBitmaps.values.forEach { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        previewOverlayBitmaps.clear()
        if (composite != null && !composite.isRecycled) composite.recycle()
        if (base != null && base !== composite && !base.isRecycled) base.recycle()
        super.onCleared()
    }

    companion object {
        fun factory(
            router: MediaJobRouter,
            compositor: LayerCompositor,
            transcoder: ImageFormatTranscoder,
            storage: ScopedMediaStorage,
            onMediaSaved: () -> Unit = {},
            studioDraftManager: StudioDraftManager? = null,
            lutRepository: LutRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LayerPhotoEditorViewModel(
                    router = router,
                    compositor = compositor,
                    transcoder = transcoder,
                    storage = storage,
                    onMediaSaved = onMediaSaved,
                    studioDraftManager = studioDraftManager,
                    lutRepository = lutRepository
                ) as T
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LayerPhotoEditorScreen(
    viewModel: LayerPhotoEditorViewModel,
    initialBaseUri: Uri? = null,
    initialOverlayUri: Uri? = null,
    onSmartShare: ((List<Uri>) -> Unit)? = null,
    onOpenAiCutout: ((Uri?) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(initialBaseUri, initialOverlayUri) {
        if (initialOverlayUri != null) {
            viewModel.queueOverlayIfPending(initialOverlayUri)
        }
        if (initialBaseUri != null && state.project == null) {
            viewModel.loadBasePhoto(initialBaseUri)
        }
    }

    val basePhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) viewModel.loadBasePhoto(uri) }

    val baseDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.loadBasePhoto(uri) }

    val overlayPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) viewModel.addImageOverlay(uri) }

    val cutoutDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.addImageOverlay(uri, isSubjectCutout = true) }

    val lutDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.importLut(uri) }

    LayerPhotoEditorContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onPickBasePhoto = {
            basePhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onPickBaseFile = { baseDocPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
        onPickOverlayPhoto = {
            overlayPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        onPickCutoutLayer = { cutoutDocPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
        onOpenAiCutout = onOpenAiCutout?.let { openAi ->
            { openAi(state.project?.basePhotoUri?.let(Uri::parse)) }
        },
        onSelectTab = viewModel::setActiveTab,
        onUndo = viewModel::undo,
        onRedo = viewModel::redo,
        onSelectLayer = viewModel::selectLayer,
        onToggleVisibility = viewModel::toggleVisibility,
        onToggleLock = viewModel::toggleLock,
        onDuplicateLayer = viewModel::duplicateLayer,
        onDeleteLayer = viewModel::deleteLayer,
        onMoveLayer = viewModel::moveLayerOrder,
        onUpdateLayer = viewModel::updateLayer,
        onAddBrushLayer = viewModel::addBrushLayer,
        onAddTextLayer = viewModel::addTextLayer,
        onAddShapeLayer = viewModel::addShapeLayer,
        onUpdateAdjustments = viewModel::updateBaseAdjustments,
        onCommitHistory = viewModel::commitCurrentSnapshotToHistory,
        onResetAdjustments = viewModel::resetAdjustments,
        onSelectBrushTool = viewModel::setBrushTool,
        onSelectBrushColor = viewModel::setBrushColor,
        onChangeBrushWidth = viewModel::setBrushWidth,
        onChangeBrushSoftness = viewModel::setBrushSoftness,
        onAppendStroke = viewModel::appendBrushStroke,
        onTransformSelected = viewModel::applyTransformToSelectedLayer,
        onTransformEnd = viewModel::clearSnapGuides,
        onSelectFormat = viewModel::setOutputFormat,
        onChangeQuality = viewModel::setQuality,
        onChangeMaxDim = viewModel::setMaxOutputDimension,
        onToggleGainmap = viewModel::setPreserveGainmap,
        onExportGallery = viewModel::exportToGallery,
        onSmartShareClick = if (onSmartShare != null) {
            { viewModel.renderSmartShareTemp { uri -> onSmartShare(listOf(uri)) } }
        } else null,
        onResumeDraft = viewModel::resumeSavedDraft,
        onDiscardDraft = viewModel::discardSavedDraft,
        onToggleHistogram = viewModel::toggleHistogram,
        onToggleClippingZebra = viewModel::toggleClippingZebra,
        onImportLutClick = { lutDocPicker.launch(arrayOf("*/*")) },
        onSelectLut = viewModel::setLut,
        onLutIntensityChange = viewModel::setLutIntensity,
        onDeleteLut = viewModel::deleteLut,
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LayerPhotoEditorContent(
    state: LayerPhotoEditorUiState,
    snackbarHostState: SnackbarHostState,
    onPickBasePhoto: () -> Unit,
    onPickBaseFile: () -> Unit,
    onPickOverlayPhoto: () -> Unit,
    onPickCutoutLayer: () -> Unit,
    onOpenAiCutout: (() -> Unit)? = null,
    onSelectTab: (LayerStudioToolTab) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSelectLayer: (String) -> Unit,
    onToggleVisibility: (String) -> Unit,
    onToggleLock: (String) -> Unit,
    onDuplicateLayer: (String) -> Unit,
    onDeleteLayer: (String) -> Unit,
    onMoveLayer: (String, Int) -> Unit,
    onUpdateLayer: (String, Boolean, (StudioLayer) -> StudioLayer) -> Unit,
    onAddBrushLayer: () -> Unit,
    onAddTextLayer: () -> Unit,
    onAddShapeLayer: (StudioShapeType) -> Unit,
    onUpdateAdjustments: ((ColorAdjustments) -> ColorAdjustments) -> Unit,
    onCommitHistory: () -> Unit,
    onResetAdjustments: () -> Unit,
    onSelectBrushTool: (BrushToolType) -> Unit,
    onSelectBrushColor: (Int) -> Unit,
    onChangeBrushWidth: (Float) -> Unit,
    onChangeBrushSoftness: (Float) -> Unit,
    onAppendStroke: (List<NormalizedPoint>) -> Unit,
    onTransformSelected: (Float, Float, Float, Float) -> Unit,
    onTransformEnd: () -> Unit,
    onSelectFormat: (ImageOutputFormat) -> Unit,
    onChangeQuality: (Int) -> Unit,
    onChangeMaxDim: (Int) -> Unit,
    onToggleGainmap: (Boolean) -> Unit,
    onExportGallery: () -> Unit,
    onSmartShareClick: (() -> Unit)?,
    onResumeDraft: () -> Unit = {},
    onDiscardDraft: () -> Unit = {},
    onToggleHistogram: () -> Unit = {},
    onToggleClippingZebra: () -> Unit = {},
    onImportLutClick: () -> Unit = {},
    onSelectLut: (String?) -> Unit = {},
    onLutIntensityChange: (Float) -> Unit = {},
    onDeleteLut: (LutEntryInfo) -> Unit = {},
    onBack: () -> Unit
) {
    val paletteColors = listOf(
        0xFFFFFFFF.toInt(),
        0xFF000000.toInt(),
        0xFFFF3B30.toInt(),
        0xFFFF9500.toInt(),
        0xFFFFD60A.toInt(),
        0xFF30D158.toInt(),
        0xFF0A84FF.toInt(),
        0xFFBF5AF2.toInt()
    )

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.layer_studio_title),
                onBack = onBack,
                actions = {
                    if (state.project != null) {
                        IconButton(onClick = onToggleHistogram) {
                            Icon(
                                Icons.Default.BarChart,
                                contentDescription = stringResource(R.string.hist_toggle_cd),
                                tint = if (state.showHistogram) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    IconButton(onClick = onUndo, enabled = state.canUndo) {
                        Icon(
                            Icons.AutoMirrored.Filled.Undo,
                            contentDescription = stringResource(R.string.layer_studio_undo_cd)
                        )
                    }
                    IconButton(onClick = onRedo, enabled = state.canRedo) {
                        Icon(
                            Icons.AutoMirrored.Filled.Redo,
                            contentDescription = stringResource(R.string.layer_studio_redo_cd)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ResumeStudioDraftBanner(
                draftSummary = state.pendingDraftSummary,
                onResume = onResumeDraft,
                onDiscard = onDiscardDraft,
                isBusy = state.isExporting
            )

            if (state.project == null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.layer_studio_intro_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.layer_studio_intro_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(onClick = onPickBasePhoto, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.PhotoLibrary, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.layer_studio_open_base))
                            }
                            OutlinedButton(onClick = onPickBaseFile, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.layer_studio_open_raw_file))
                            }
                        }
                    }
                }
            } else {
                // Live Size Estimate badge + Base Photo swap
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        state.liveSizeEstimate?.let { est ->
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.layer_studio_est_badge,
                                        MediaMetadataInfo.formatBytes(est.estimatedBytes),
                                        stringResource(state.outputFormat.labelRes)
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        } ?: SpacerPlaceholder()
                    }
                    TextButton(onClick = onPickBasePhoto) {
                        Text(stringResource(R.string.layer_studio_change_base))
                    }
                }

                // Interactive Canvas (Brush drawing in BRUSH tab, Two-finger pinch/rotate/drag otherwise)
                val preview = state.compositePreview
                if (preview != null) {
                    val aspect = (preview.width.toFloat() / preview.height.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.2f)
                    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
                    var activeStrokePoints by remember { mutableStateOf<List<NormalizedPoint>>(emptyList()) }
                    val isBrushMode = state.activeTab == LayerStudioToolTab.BRUSH
                    val histogramWorkspace = remember { HistogramWorkspace() }
                    var histogramGen by remember { mutableLongStateOf(0L) }

                    LaunchedEffect(preview, state.showHistogram) {
                        if (state.showHistogram && !preview.isRecycled) {
                            withContext(Dispatchers.Default) {
                                LiveHistogramAnalyzer.analyzeBitmap(preview, histogramWorkspace)
                            }
                            histogramGen = histogramWorkspace.generation
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspect)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF141414))
                            .onSizeChanged { canvasSize = it }
                            .pointerInput(isBrushMode, state.selectedLayerId) {
                                if (isBrushMode) {
                                    detectDragGestures(
                                        onDragStart = { offset ->
                                            if (canvasSize.width > 0 && canvasSize.height > 0) {
                                                activeStrokePoints = listOf(
                                                    NormalizedPoint(
                                                        (offset.x / canvasSize.width).coerceIn(
                                                            0f,
                                                            1f
                                                        ),
                                                        (offset.y / canvasSize.height).coerceIn(
                                                            0f,
                                                            1f
                                                        )
                                                    )
                                                )
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            if (canvasSize.width > 0 && canvasSize.height > 0) {
                                                val p = NormalizedPoint(
                                                    (change.position.x / canvasSize.width).coerceIn(
                                                        0f,
                                                        1f
                                                    ),
                                                    (change.position.y / canvasSize.height).coerceIn(
                                                        0f,
                                                        1f
                                                    )
                                                )
                                                activeStrokePoints = activeStrokePoints + p
                                            }
                                        },
                                        onDragEnd = {
                                            onAppendStroke(activeStrokePoints)
                                            activeStrokePoints = emptyList()
                                        },
                                        onDragCancel = { activeStrokePoints = emptyList() }
                                    )
                                } else {
                                    detectTransformGestures { _, pan, zoom, rotation ->
                                        if (canvasSize.width > 0 && canvasSize.height > 0) {
                                            onTransformSelected(
                                                pan.x / canvasSize.width.toFloat(),
                                                pan.y / canvasSize.height.toFloat(),
                                                zoom,
                                                rotation
                                            )
                                        }
                                    }
                                    onTransformEnd()
                                }
                            }
                    ) {
                        Image(
                            bitmap = preview.asImageBitmap(),
                            contentDescription = stringResource(R.string.layer_studio_canvas_cd),
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )

                        if (state.showHistogram && state.showClippingZebra) {
                            ClippingZebraCanvasOverlay(
                                workspace = histogramWorkspace,
                                generation = histogramGen,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        // Center snap guides & live active brush stroke overlay
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))
                            if (state.snapVerticalCenter) {
                                drawLine(
                                    color = Color(0xFF00E5FF),
                                    start = Offset(size.width / 2f, 0f),
                                    end = Offset(size.width / 2f, size.height),
                                    strokeWidth = 3f,
                                    pathEffect = dash
                                )
                            }
                            if (state.snapHorizontalCenter) {
                                drawLine(
                                    color = Color(0xFF00E5FF),
                                    start = Offset(0f, size.height / 2f),
                                    end = Offset(size.width, size.height / 2f),
                                    strokeWidth = 3f,
                                    pathEffect = dash
                                )
                            }
                            if (activeStrokePoints.size >= 2) {
                                val strokeColor = when (state.activeBrushTool) {
                                    BrushToolType.FREEHAND_PEN -> Color(state.brushColorArgb)
                                    BrushToolType.SOFT_ERASER -> Color.White.copy(alpha = 0.6f)
                                    BrushToolType.MOSAIC_PRIVACY -> Color(0xFF00E5FF).copy(alpha = 0.6f)
                                    BrushToolType.BLUR_PRIVACY -> Color(0xFFFFD60A).copy(alpha = 0.6f)
                                }
                                val strokePx = (minOf(size.width, size.height) * state.brushWidthFraction).coerceAtLeast(4f)
                                for (i in 1 until activeStrokePoints.size) {
                                    val a = activeStrokePoints[i - 1]
                                    val b = activeStrokePoints[i]
                                    drawLine(
                                        color = strokeColor,
                                        start = Offset(a.x * size.width, a.y * size.height),
                                        end = Offset(b.x * size.width, b.y * size.height),
                                        strokeWidth = strokePx
                                    )
                                }
                            }
                        }

                        if (state.showHistogram) {
                            LiveHistogramOverlayCard(
                                workspace = histogramWorkspace,
                                generation = histogramGen,
                                showClippingZebra = state.showClippingZebra,
                                onToggleClippingZebra = onToggleClippingZebra,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(8.dp)
                                    .fillMaxWidth(0.76f)
                            )
                        }
                    }

                    Text(
                        text = if (isBrushMode) {
                            stringResource(
                                R.string.layer_studio_brush_hint,
                                stringResource(state.activeBrushTool.labelRes)
                            )
                        } else {
                            stringResource(R.string.layer_studio_transform_hint)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Studio Tool Tabs
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LayerStudioToolTab.entries.forEach { tab ->
                        FilterChip(
                            selected = state.activeTab == tab,
                            onClick = { onSelectTab(tab) },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (tab) {
                                        LayerStudioToolTab.LAYERS -> Icons.Default.Layers
                                        LayerStudioToolTab.ADJUST -> Icons.Default.Tune
                                        LayerStudioToolTab.BRUSH -> Icons.Default.Brush
                                        LayerStudioToolTab.TEXT_SHAPE -> Icons.Default.TextFields
                                        LayerStudioToolTab.EXPORT -> Icons.Default.SaveAlt
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            label = { Text(stringResource(tab.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                // Tab Panel Content
                when (state.activeTab) {
                    LayerStudioToolTab.LAYERS -> {
                        // Quick Add Layer buttons
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(onClick = onPickOverlayPhoto, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.layer_studio_add_photo))
                            }
                            OutlinedButton(onClick = onPickCutoutLayer, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.Interests, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.layer_studio_add_cutout))
                            }
                            if (onOpenAiCutout != null) {
                                OutlinedButton(onClick = onOpenAiCutout, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.layer_studio_add_ai_cutout))
                                }
                            }
                            OutlinedButton(onClick = onAddBrushLayer, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.Brush, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.layer_studio_add_brush))
                            }
                            OutlinedButton(onClick = onAddTextLayer, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.TextFields, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.layer_studio_add_text))
                            }
                            OutlinedButton(
                                onClick = { onAddShapeLayer(StudioShapeType.STAR) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.layer_studio_add_shape))
                            }
                        }

                        // Layer Stack (top-most first)
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.layer_studio_stack_heading, state.project.layers.size),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                val reversed = state.project.layers.reversed()
                                reversed.forEachIndexed { displayIdx, layer ->
                                    if (displayIdx > 0) HorizontalDivider()
                                    val isSelected = layer.id == state.selectedLayerId
                                    val originalIdx = state.project.layers.indexOfFirst { it.id == layer.id }
                                    Surface(
                                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .clickable { onSelectLayer(layer.id) }
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            IconButton(onClick = { onToggleVisibility(layer.id) }) {
                                                Icon(
                                                    imageVector = if (layer.visible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                                    contentDescription = stringResource(R.string.layer_studio_vis_cd)
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = layer.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val pctText = stringResource(
                                                    R.string.layer_studio_adj_pct,
                                                    (layer.opacity * 100).toInt()
                                                )
                                                val lockedText = if (layer.locked) {
                                                    stringResource(R.string.layer_studio_locked_suffix)
                                                } else ""
                                                Text(
                                                    text = "${stringResource(layer.blendMode.labelRes)} • $pctText$lockedText",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            IconButton(onClick = { onToggleLock(layer.id) }) {
                                                Icon(
                                                    imageVector = if (layer.locked) Icons.Default.Lock else Icons.Default.LockOpen,
                                                    contentDescription = stringResource(R.string.layer_studio_lock_cd)
                                                )
                                            }
                                            if (layer !is StudioLayer.BasePhoto) {
                                                IconButton(
                                                    onClick = { onMoveLayer(layer.id, +1) },
                                                    enabled = originalIdx < state.project.layers.lastIndex
                                                ) {
                                                    Icon(
                                                        Icons.Default.ArrowUpward,
                                                        contentDescription = stringResource(R.string.layer_studio_up_cd)
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { onMoveLayer(layer.id, -1) },
                                                    enabled = originalIdx > 1
                                                ) {
                                                    Icon(
                                                        Icons.Default.ArrowDownward,
                                                        contentDescription = stringResource(R.string.layer_studio_down_cd)
                                                    )
                                                }
                                            }
                                            IconButton(onClick = { onDuplicateLayer(layer.id) }) {
                                                Icon(
                                                    Icons.Default.ContentCopy,
                                                    contentDescription = stringResource(R.string.layer_studio_dup_cd)
                                                )
                                            }
                                            if (layer !is StudioLayer.BasePhoto) {
                                                IconButton(onClick = { onDeleteLayer(layer.id) }) {
                                                    Icon(
                                                        Icons.Default.Delete,
                                                        contentDescription = stringResource(R.string.layer_studio_del_cd)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Selected Layer Opacity & Blend Modes
                        state.selectedLayer?.let { sel ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.layer_studio_selected_hdr, sel.name),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        stringResource(R.string.layer_studio_layer_opacity, (sel.opacity * 100).toInt()),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    SuiteSlider(
                                        value = sel.opacity,
                                        onValueChange = { v ->
                                            onUpdateLayer(sel.id, false) { it.withCommon(opacity = v) }
                                        },
                                        onValueChangeFinished = onCommitHistory,
                                        valueRange = 0f..1f
                                    )
                                    Text(
                                        stringResource(R.string.layer_studio_blend_heading),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        StudioBlendMode.entries.forEach { mode ->
                                            FilterChip(
                                                selected = sel.blendMode == mode,
                                                onClick = {
                                                    onUpdateLayer(sel.id, true) { it.withCommon(blendMode = mode) }
                                                },
                                                label = { Text(stringResource(mode.labelRes)) },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    LayerStudioToolTab.ADJUST -> {
                        val adj = state.project.baseLayer?.adjustments ?: ColorAdjustments()
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.layer_studio_filters_heading),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 8.dp)
                                    )
                                    TextButton(onClick = onResetAdjustments) {
                                        Text(stringResource(R.string.layer_studio_reset_all))
                                    }
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    PhotoFilterPreset.entries.forEach { preset ->
                                        FilterChip(
                                            selected = adj.filterPreset == preset,
                                            onClick = {
                                                onUpdateAdjustments { it.copy(filterPreset = preset) }
                                                onCommitHistory()
                                            },
                                            label = { Text(stringResource(preset.labelRes)) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_brightness), adj.brightness, -1f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(brightness = v) }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_contrast), adj.contrast, -1f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(contrast = v) }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_saturation), adj.saturation, -1f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(saturation = v) }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_exposure), adj.exposure, -1f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(exposure = v) }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_warmth), adj.warmth, -1f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(warmth = v) }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_highlights), adj.highlights, -1f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(highlights = v) }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_shadows), adj.shadows, -1f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(shadows = v) }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_sharpness), adj.sharpness, 0f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(sharpness = v) }
                                }
                                AdjustmentSlider(stringResource(R.string.layer_studio_adj_vignette), adj.vignette, 0f..1f, onCommitHistory) { v ->
                                    onUpdateAdjustments { it.copy(vignette = v) }
                                }
                            }
                        }

                        LutGradingStripCard(
                            luts = state.availableLuts,
                            swatches = state.lutSwatches,
                            selectedLutPath = adj.lutFilePath,
                            intensity = adj.lutIntensity,
                            onImportLutClick = onImportLutClick,
                            onSelectLut = onSelectLut,
                            onIntensityChange = onLutIntensityChange,
                            onDeleteLut = onDeleteLut
                        )
                    }

                    LayerStudioToolTab.BRUSH -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    stringResource(R.string.layer_studio_brush_heading),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    BrushToolType.entries.forEach { tool ->
                                        FilterChip(
                                            selected = state.activeBrushTool == tool,
                                            onClick = { onSelectBrushTool(tool) },
                                            label = { Text(stringResource(tool.labelRes)) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }
                                Text(
                                    stringResource(
                                        R.string.layer_studio_brush_size,
                                        (state.brushWidthFraction * 1000).toInt()
                                    ),
                                    style = MaterialTheme.typography.labelLarge
                                )
                                SuiteSlider(
                                    value = state.brushWidthFraction,
                                    onValueChange = onChangeBrushWidth,
                                    valueRange = 0.005f..0.10f
                                )
                                Text(
                                    stringResource(
                                        R.string.layer_studio_brush_softness,
                                        (state.brushSoftness * 100).toInt()
                                    ),
                                    style = MaterialTheme.typography.labelLarge
                                )
                                SuiteSlider(
                                    value = state.brushSoftness,
                                    onValueChange = onChangeBrushSoftness,
                                    valueRange = 0f..1f
                                )
                                if (state.activeBrushTool == BrushToolType.FREEHAND_PEN) {
                                    Text(
                                        stringResource(R.string.layer_studio_ink_color),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        paletteColors.forEach { argb ->
                                            ColorDot(
                                                argb = argb,
                                                selected = state.brushColorArgb == argb,
                                                onClick = { onSelectBrushColor(argb) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    LayerStudioToolTab.TEXT_SHAPE -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Button(onClick = onAddTextLayer, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Default.TextFields, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.layer_studio_add_text_layer))
                                    }
                                    StudioShapeType.entries.forEach { shape ->
                                        OutlinedButton(
                                            onClick = { onAddShapeLayer(shape) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Text(
                                                stringResource(
                                                    R.string.layer_studio_add_shape_chip,
                                                    stringResource(shape.labelRes)
                                                )
                                            )
                                        }
                                    }
                                }

                                when (val sel = state.selectedLayer) {
                                    is StudioLayer.TextOverlay -> {
                                        HorizontalDivider()
                                        OutlinedTextField(
                                            value = sel.text,
                                            onValueChange = { txt ->
                                                onUpdateLayer(sel.id, false) { l ->
                                                    if (l is StudioLayer.TextOverlay) l.copy(text = txt) else l
                                                }
                                            },
                                            label = { Text(stringResource(R.string.layer_studio_text_content)) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Text(
                                            stringResource(R.string.layer_studio_font_style),
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            StudioFontStyle.entries.forEach { fs ->
                                                FilterChip(
                                                    selected = sel.fontStyle == fs,
                                                    onClick = {
                                                        onUpdateLayer(sel.id, true) { l ->
                                                            if (l is StudioLayer.TextOverlay) l.copy(fontStyle = fs) else l
                                                        }
                                                    },
                                                    label = { Text(stringResource(fs.labelRes)) },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            stringResource(R.string.layer_studio_alignment),
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            StudioTextAlign.entries.forEach { align ->
                                                FilterChip(
                                                    selected = sel.textAlign == align,
                                                    onClick = {
                                                        onUpdateLayer(sel.id, true) { l ->
                                                            if (l is StudioLayer.TextOverlay) l.copy(textAlign = align) else l
                                                        }
                                                    },
                                                    label = { Text(stringResource(align.labelRes)) },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            stringResource(R.string.layer_studio_text_color),
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            paletteColors.forEach { argb ->
                                                ColorDot(argb, sel.colorArgb == argb) {
                                                    onUpdateLayer(sel.id, true) { l ->
                                                        if (l is StudioLayer.TextOverlay) l.copy(colorArgb = argb) else l
                                                    }
                                                }
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = stringResource(R.string.layer_studio_drop_shadow),
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(end = 8.dp)
                                            )
                                            SuiteSwitch(
                                                checked = sel.hasShadow,
                                                onCheckedChange = { sh ->
                                                    onUpdateLayer(sel.id, true) { l ->
                                                        if (l is StudioLayer.TextOverlay) l.copy(hasShadow = sh) else l
                                                    }
                                                }
                                            )
                                        }
                                    }
                                    is StudioLayer.ShapeSticker -> {
                                        HorizontalDivider()
                                        Text(
                                            stringResource(R.string.layer_studio_shape_fill),
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            paletteColors.forEach { argb ->
                                                ColorDot(argb, sel.fillColorArgb == argb) {
                                                    onUpdateLayer(sel.id, true) { l ->
                                                        if (l is StudioLayer.ShapeSticker) l.copy(fillColorArgb = argb) else l
                                                    }
                                                }
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = stringResource(R.string.layer_studio_shape_filled),
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(end = 8.dp)
                                            )
                                            SuiteSwitch(
                                                checked = sel.filled,
                                                onCheckedChange = { f ->
                                                    onUpdateLayer(sel.id, true) { l ->
                                                        if (l is StudioLayer.ShapeSticker) l.copy(filled = f) else l
                                                    }
                                                }
                                            )
                                        }
                                    }
                                    else -> {
                                        Text(
                                            text = stringResource(R.string.layer_studio_text_shape_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    LayerStudioToolTab.EXPORT -> {
                        PhotoOutputFormatCard(
                            selectedFormat = state.outputFormat,
                            quality = state.quality,
                            onSelectFormat = onSelectFormat,
                            onChangeQuality = onChangeQuality
                        )

                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    stringResource(R.string.layer_studio_max_res),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(
                                        1920 to R.string.layer_studio_dim_1920,
                                        2560 to R.string.layer_studio_dim_2560,
                                        4096 to R.string.layer_studio_dim_4096
                                    ).forEach { (dim, labelRes) ->
                                        FilterChip(
                                            selected = state.maxOutputDimensionPx == dim,
                                            onClick = { onChangeMaxDim(dim) },
                                            label = { Text(stringResource(labelRes)) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            stringResource(R.string.layer_studio_gainmap_title),
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Text(
                                            stringResource(R.string.layer_studio_gainmap_sub),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    SuiteSwitch(checked = state.preserveGainmap, onCheckedChange = onToggleGainmap)
                                }
                            }
                        }

                        if (state.isExporting) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                LinearProgressIndicator(
                                    progress = { state.exportPercent / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    stringResource(
                                        R.string.photo_progress_pct,
                                        state.exportStatus?.asString().orEmpty(),
                                        state.exportPercent
                                    ),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }

                        state.lastExportUri?.let {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null)
                                    Text(stringResource(R.string.layer_studio_saved_done))
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onExportGallery,
                                enabled = !state.isExporting,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.SaveAlt, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    stringResource(
                                        R.string.layer_studio_save_full_res,
                                        stringResource(state.outputFormat.labelRes)
                                    )
                                )
                            }
                            if (onSmartShareClick != null) {
                                OutlinedButton(
                                    onClick = onSmartShareClick,
                                    enabled = !state.isExporting,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.svg_anim_smart_share))
                                }
                            }
                        }
                    }
                }
            }

            state.errorMessage?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err.asString(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SpacerPlaceholder() {
    Box(modifier = Modifier.size(1.dp))
}

@Composable
private fun ColorDot(
    argb: Int,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(Color(argb))
                .border(
                    width = if (selected) 3.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    shape = CircleShape
                )
        )
    }
}

@Composable
private fun AdjustmentSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onFinished: () -> Unit,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            )
            Text(stringResource(R.string.layer_studio_adj_pct, (value * 100).toInt()), style = MaterialTheme.typography.labelSmall)
        }
        SuiteSlider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onFinished,
            valueRange = range
        )
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun LayerPhotoEditorPreview() {
    _1337VideoEditorTheme {
        LayerPhotoEditorContent(
            state = LayerPhotoEditorUiState(),
            snackbarHostState = remember { SnackbarHostState() },
            onPickBasePhoto = {},
            onPickBaseFile = {},
            onPickOverlayPhoto = {},
            onPickCutoutLayer = {},
            onSelectTab = {},
            onUndo = {},
            onRedo = {},
            onSelectLayer = {},
            onToggleVisibility = {},
            onToggleLock = {},
            onDuplicateLayer = {},
            onDeleteLayer = {},
            onMoveLayer = { _, _ -> },
            onUpdateLayer = { _, _, _ -> },
            onAddBrushLayer = {},
            onAddTextLayer = {},
            onAddShapeLayer = {},
            onUpdateAdjustments = {},
            onCommitHistory = {},
            onResetAdjustments = {},
            onSelectBrushTool = {},
            onSelectBrushColor = {},
            onChangeBrushWidth = {},
            onChangeBrushSoftness = {},
            onAppendStroke = {},
            onTransformSelected = { _, _, _, _ -> },
            onTransformEnd = {},
            onSelectFormat = {},
            onChangeQuality = {},
            onChangeMaxDim = {},
            onToggleGainmap = {},
            onExportGallery = {},
            onSmartShareClick = null,
            onBack = {}
        )
    }
}
