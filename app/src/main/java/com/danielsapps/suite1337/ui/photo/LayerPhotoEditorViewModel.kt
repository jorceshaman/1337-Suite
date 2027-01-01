package com.danielsapps.suite1337.ui.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner
import com.danielsapps.suite1337.core.drafts.DraftLayerProjectSnapshot
import com.danielsapps.suite1337.core.drafts.DraftLayerSnapshot
import com.danielsapps.suite1337.core.drafts.StudioDraftDomain
import com.danielsapps.suite1337.core.drafts.StudioDraftEnvelope
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.drafts.StudioDraftSummary
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.photo.BrushStroke
import com.danielsapps.suite1337.core.media.photo.BrushToolType
import com.danielsapps.suite1337.core.media.photo.ColorAdjustments
import com.danielsapps.suite1337.core.media.photo.LayerAlphaMaskData
import com.danielsapps.suite1337.core.media.photo.LayerCompositor
import com.danielsapps.suite1337.core.media.photo.LayerShadowEffect
import com.danielsapps.suite1337.core.media.photo.LayerStudioProject
import com.danielsapps.suite1337.core.media.photo.NormalizedPoint
import com.danielsapps.suite1337.core.media.photo.StudioLayer
import com.danielsapps.suite1337.core.media.photo.StudioShapeType
import com.danielsapps.suite1337.core.media.photo.UndoRedoStack
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.layers.LayerHarmonizationAndShadowEngine
import com.danielsapps.suite1337.core.studio.layers.LayerProjectArchivePayload
import com.danielsapps.suite1337.core.studio.layers.LayerProjectConversionAdapter
import com.danielsapps.suite1337.core.studio.layers.LayerProjectZipCodec
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.ORIGINAL_SWATCH_KEY
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LayerStudioToolTab(@param:StringRes @get:StringRes val labelRes: Int) {
    LAYERS(R.string.layer_studio_tab_layers),
    MASK(R.string.layer_tab_mask),
    ADJUST(R.string.layer_studio_tab_adjust),
    BRUSH(R.string.layer_studio_tab_brush),
    TEXT_SHAPE(R.string.layer_studio_tab_text_shape),
    EXPORT(R.string.layer_studio_tab_export)
}

enum class LayerExportKind(@param:StringRes @get:StringRes val labelRes: Int, val ext: String, val mime: String) {
    PNG_TRANSPARENT(R.string.layer_export_png, "png", "image/png"),
    WEBP_LOSSLESS(R.string.layer_export_webp, "webp", "image/webp"),
    JPEG(R.string.layer_export_jpg, "jpg", "image/jpeg"),
    PDF(R.string.layer_export_pdf, "pdf", "application/pdf"),
    PSD(R.string.layer_export_psd, "psd", "image/vnd.adobe.photoshop")
}

data class LayerPhotoEditorUiState(
    val project: LayerStudioProject? = null,
    val selectedLayerId: String? = null,
    val activeTab: LayerStudioToolTab = LayerStudioToolTab.LAYERS,
    val compositePreview: Bitmap? = null,
    val sourceWidthPx: Int = 0,
    val sourceHeightPx: Int = 0,
    val snapVerticalGuideX: Float? = null,
    val snapHorizontalGuideY: Float? = null,
    val activeBrushTool: BrushToolType = BrushToolType.FREEHAND_PEN,
    val brushColorArgb: Int = 0xFFFF3B30.toInt(),
    val brushWidthFraction: Float = 0.025f,
    val brushSoftness: Float = 0.25f,
    val maskBrushReveal: Boolean = true,
    val maskBrushRadiusNorm: Float = 0.06f,
    val isRefiningMaskAi: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val exportKind: LayerExportKind = LayerExportKind.PNG_TRANSPARENT,
    val quality: Int = 95,
    val maxOutputDimensionPx: Int = 4096,
    val preserveGainmap: Boolean = true,
    val isExporting: Boolean = false,
    val exportPercent: Int = 0,
    val exportStatus: UiText? = null,
    val lastExportUri: Uri? = null,
    val errorMessage: UiText? = null,
    val pendingDraftSummary: StudioDraftSummary? = null,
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
    private val lutRepository: LutRepository? = null,
    private val appContext: Context? = null,
    private val mountRegistry: MountRegistry? = null,
    private val remoteStorageCoordinator: RemoteStorageCoordinator? = null,
    private val mirroredThumbDbStore: MirroredThumbDbStore? = null,
    private val aiMaskRunner: LocalAiMaskingAndDepthRunner? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(LayerPhotoEditorUiState())
    val uiState: StateFlow<LayerPhotoEditorUiState> = _uiState.asStateFlow()

    private val history = UndoRedoStack<LayerStudioProject>(40)
    private var preGestureSnapshot: LayerStudioProject? = null
    private var previewBaseBitmap: Bitmap? = null
    private val previewOverlayBitmaps = LinkedHashMap<String, Bitmap>()
    private val embeddedMasks = LinkedHashMap<String, ByteArray>()
    private val embeddedFonts = LinkedHashMap<String, File>()
    private var pendingOverlayUris = mutableListOf<Uri>()
    private var renderJob: Job? = null
    private var lutSwatchJob: Job? = null
    private var ownLutSwatches = false

    init {
        studioDraftManager?.let { mgr ->
            viewModelScope.launch {
                mgr.observeDraftSummary(StudioDraftDomain.LAYER_PHOTO_STUDIO).collectLatest { summary ->
                    _uiState.update { it.copy(pendingDraftSummary = summary) }
                }
            }
        }
    }

    fun setActiveTab(tab: LayerStudioToolTab) = _uiState.update { it.copy(activeTab = tab) }
    fun toggleHistogram() = _uiState.update { it.copy(showHistogram = !it.showHistogram) }
    fun toggleClippingZebra() = _uiState.update { it.copy(showClippingZebra = !it.showClippingZebra) }
    fun selectLayer(id: String) = _uiState.update { it.copy(selectedLayerId = id) }
    fun setExportKind(kind: LayerExportKind) = _uiState.update { it.copy(exportKind = kind) }
    fun setQuality(q: Int) = _uiState.update { it.copy(quality = q.coerceIn(10, 100)) }
    fun setMaxOutputDimension(dim: Int) = _uiState.update { it.copy(maxOutputDimensionPx = dim.coerceIn(720, 4096)) }
    fun setPreserveGainmap(v: Boolean) = _uiState.update { it.copy(preserveGainmap = v) }
    fun setBrushTool(t: BrushToolType) = _uiState.update { it.copy(activeBrushTool = t) }
    fun setBrushColor(c: Int) = _uiState.update { it.copy(brushColorArgb = c) }
    fun setBrushWidth(w: Float) = _uiState.update { it.copy(brushWidthFraction = w.coerceIn(0.005f, 0.12f)) }
    fun setBrushSoftness(s: Float) = _uiState.update { it.copy(brushSoftness = s.coerceIn(0f, 1f)) }
    fun setMaskBrushReveal(r: Boolean) = _uiState.update { it.copy(maskBrushReveal = r) }
    fun setMaskBrushRadius(r: Float) = _uiState.update { it.copy(maskBrushRadiusNorm = r.coerceIn(0.02f, 0.2f)) }

    fun queueOverlayIfPending(overlayUri: Uri) {
        if (_uiState.value.project != null) {
            addImageOverlay(overlayUri, isSubjectCutout = true)
        } else {
            pendingOverlayUris.add(overlayUri)
        }
    }

    fun startTransparentCanvasWithOverlay(overlayUri: Uri) {
        viewModelScope.launch {
            val bmp = decodeViaUniversalResolver(overlayUri, 1280)
            if (bmp == null) {
                _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.layer_studio_err_draft_missing)) }
                return@launch
            }
            previewBaseBitmap = null
            previewOverlayBitmaps.clear()
            val layer = StudioLayer.ImageOverlay(
                name = storage.getString(R.string.layer_studio_default_cutout),
                imageUri = overlayUri.toString(),
                scale = 0.85f,
                isSubjectCutout = true
            )
            previewOverlayBitmaps[layer.id] = bmp
            val proj = LayerStudioProject.transparentCanvas(maxOf(1080, bmp.width), maxOf(1080, bmp.height))
                .copy(layers = listOf(layer))
            history.clear()
            _uiState.update {
                it.copy(project = proj, selectedLayerId = layer.id, sourceWidthPx = proj.canvasWidth, sourceHeightPx = proj.canvasHeight, errorMessage = null)
            }
            schedulePreviewRender()
            loadLutsAndSwatches()
        }
    }

    fun loadBasePhoto(uri: Uri) {
        val name = storage.resolveDisplayName(uri)
        if (LayerProjectZipCodec.isLayerProjectFileName(name)) {
            open1337LayersProject(uri)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(errorMessage = null, lastExportUri = null) }
            val bmp = decodeViaUniversalResolver(uri, 1280)
            if (bmp == null) {
                _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.layer_studio_err_draft_missing)) }
                return@launch
            }
            previewBaseBitmap = bmp
            previewOverlayBitmaps.clear()
            embeddedMasks.clear()
            val baseLayer = StudioLayer.BasePhoto(photoUri = uri.toString(), name = name)
            val proj = LayerStudioProject(basePhotoUri = uri.toString(), layers = listOf(baseLayer), canvasWidth = bmp.width, canvasHeight = bmp.height)
            history.clear(); preGestureSnapshot = null
            _uiState.update {
                it.copy(project = proj, selectedLayerId = baseLayer.id, sourceWidthPx = bmp.width, sourceHeightPx = bmp.height, canUndo = false, canRedo = false)
            }
            val queued = pendingOverlayUris.toList(); pendingOverlayUris.clear()
            queued.forEach { addImageOverlay(it, isSubjectCutout = true) }
            schedulePreviewRender()
            loadLutsAndSwatches()
        }
    }

    fun open1337LayersProject(uri: Uri) {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = readBytesViaResolver(uri) ?: return@runCatching null
                    LayerProjectZipCodec.readArchive(bytes.inputStream())
                }.getOrNull()
            }
            if (loaded == null) {
                _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.layer_err_open_project)) }
                return@launch
            }
            previewOverlayBitmaps.clear(); embeddedMasks.clear(); embeddedFonts.clear()
            loaded.masks.forEach { (k, v) -> embeddedMasks[k] = v }
            val fontDir = File(appContext?.cacheDir ?: File(System.getProperty("java.io.tmpdir", ".")), "layer_fonts").apply { mkdirs() }
            loaded.fonts.forEach { (k, bytes) ->
                val f = File(fontDir, k.substringAfterLast('/'))
                runCatching { f.writeBytes(bytes); embeddedFonts[k] = f }
            }
            loaded.assets.forEach { (k, bytes) ->
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { previewOverlayBitmaps[k] = it }
            }
            val baseLayer = loaded.project.baseLayer
            previewBaseBitmap = baseLayer?.embeddedAssetPath?.let { previewOverlayBitmaps[it] }
                ?: if (loaded.project.basePhotoUri.isNotBlank()) decodeViaUniversalResolver(Uri.parse(loaded.project.basePhotoUri), 1280) else null
            val w = previewBaseBitmap?.width ?: loaded.project.canvasWidth.takeIf { it > 0 } ?: 1080
            val h = previewBaseBitmap?.height ?: loaded.project.canvasHeight.takeIf { it > 0 } ?: 1080
            history.clear()
            _uiState.update {
                it.copy(
                    project = loaded.project.copy(projectFileUri = uri.toString()),
                    selectedLayerId = loaded.project.layers.lastOrNull()?.id,
                    sourceWidthPx = w, sourceHeightPx = h,
                    exportStatus = UiText.StringResource(R.string.layer_status_project_opened), errorMessage = null
                )
            }
            schedulePreviewRender()
            loadLutsAndSwatches()
        }
    }

    fun saveProjectAs1337Layers() {
        val state = _uiState.value
        val project = state.project ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, exportPercent = 20, exportStatus = UiText.StringResource(R.string.layer_status_saving_project)) }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val assets = LinkedHashMap<String, ByteArray>()
                    val masks = LinkedHashMap<String, ByteArray>(embeddedMasks)
                    val fonts = LinkedHashMap<String, ByteArray>()
                    val rewrittenLayers = project.layers.map { layer ->
                        when (layer) {
                            is StudioLayer.BasePhoto -> {
                                val bmp = previewBaseBitmap
                                if (bmp != null && !bmp.isRecycled) {
                                    val key = "base_${layer.id}.png"
                                    assets[key] = encodePngBytes(bmp)
                                    layer.copy(embeddedAssetPath = key)
                                } else layer
                            }
                            is StudioLayer.ImageOverlay -> {
                                val bmp = previewOverlayBitmaps[layer.id] ?: previewOverlayBitmaps[layer.imageUri] ?: previewOverlayBitmaps[layer.embeddedAssetPath.orEmpty()]
                                if (bmp != null && !bmp.isRecycled) {
                                    val key = "ov_${layer.id}.png"
                                    assets[key] = encodePngBytes(bmp)
                                    layer.copy(embeddedAssetPath = key)
                                } else layer
                            }
                            is StudioLayer.TextOverlay -> {
                                val fp = layer.customFontPath
                                if (!fp.isNullOrBlank()) {
                                    val f = embeddedFonts[fp] ?: File(fp)
                                    if (f.isFile) {
                                        val key = "font_${f.name}"
                                        fonts[key] = f.readBytes()
                                        layer.copy(customFontPath = key)
                                    } else layer
                                } else layer
                            }
                            else -> layer
                        }
                    }
                    val updatedProject = project.copy(layers = rewrittenLayers, canvasWidth = state.sourceWidthPx, canvasHeight = state.sourceHeightPx)
                    val previewBmp = state.compositePreview ?: compositor.renderComposite(updatedProject, previewBaseBitmap, previewOverlayBitmaps, embeddedMasks, embeddedFonts, 512, false)
                    val previewWebp = LayerProjectConversionAdapter.encodePreviewWebp(previewBmp, 512, 82)
                    val scratch = storage.createScratchFile("proj", LayerProjectZipCodec.EXTENSION)
                    try {
                        FileOutputStream(scratch).use { out ->
                            LayerProjectZipCodec.writeArchive(LayerProjectArchivePayload(updatedProject, previewWebp, assets, masks, fonts), out)
                        }
                        val baseName = project.baseLayer?.name?.substringBeforeLast('.')?.ifBlank { "project" } ?: "layer_project"
                        val savedUri = storage.commitScratchFile(
                            scratchFile = scratch, explicitTargetUri = null, suggestedBaseName = baseName,
                            extension = LayerProjectZipCodec.EXTENSION, mimeType = LayerProjectZipCodec.MIME_TYPE,
                            resolutionLabel = "${state.sourceWidthPx}x${state.sourceHeightPx}", codecLabel = "1337layers", toolLabel = "layer_studio"
                        )
                        storage.resolveLocalFileOrNull(savedUri)?.let { localFile ->
                            LayerProjectConversionAdapter.upsertLocalProjectThumbnail(mirroredThumbDbStore, localFile, previewWebp)
                        }
                        savedUri
                    } finally {
                        scratch.delete()
                    }
                }
            }
            res.onSuccess { uri ->
                onMediaSaved()
                _uiState.update { it.copy(isExporting = false, exportPercent = 100, lastExportUri = uri, exportStatus = UiText.StringResource(R.string.layer_status_project_saved)) }
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false, errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun exportProjectNow() {
        val state = _uiState.value; val project = state.project ?: return
        if (state.isExporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, exportPercent = 15, exportStatus = UiText.StringResource(R.string.layer_studio_status_compositing), errorMessage = null) }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val scratch = storage.createScratchFile("layer_exp", state.exportKind.ext)
                    try {
                        LayerProjectConversionAdapter.exportProjectToFile(
                            context = appContext ?: error("Context unavailable"), project = project, compositor = compositor,
                            transcoder = transcoder, baseBitmap = previewBaseBitmap, overlayBitmaps = previewOverlayBitmaps,
                            embeddedMasks = embeddedMasks, embeddedFonts = embeddedFonts,
                            outputFormatExt = state.exportKind.ext, quality = state.quality, outputFile = scratch,
                            maxDimPx = state.maxOutputDimensionPx
                        )
                        val baseName = project.baseLayer?.name?.substringBeforeLast('.')?.ifBlank { "studio_edit" } ?: "studio_edit"
                        storage.commitScratchFile(
                            scratchFile = scratch, explicitTargetUri = null, suggestedBaseName = baseName,
                            extension = state.exportKind.ext, mimeType = state.exportKind.mime,
                            resolutionLabel = "${state.sourceWidthPx}x${state.sourceHeightPx}", codecLabel = state.exportKind.ext, toolLabel = "layer_studio"
                        )
                    } finally {
                        scratch.delete()
                    }
                }
            }
            res.onSuccess { uri ->
                onMediaSaved()
                studioDraftManager?.clearDraft(StudioDraftDomain.LAYER_PHOTO_STUDIO)
                _uiState.update { it.copy(isExporting = false, exportPercent = 100, lastExportUri = uri, exportStatus = UiText.StringResource(R.string.layer_studio_saved_done)) }
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false, errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun renderSmartShareTemp(onReady: (Uri) -> Unit) {
        val state = _uiState.value; val project = state.project ?: return
        viewModelScope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val scratch = storage.createSmartShareFile("layer_share", state.exportKind.ext)
                    LayerProjectConversionAdapter.exportProjectToFile(
                        appContext ?: error("Context unavailable"), project, compositor, transcoder,
                        previewBaseBitmap, previewOverlayBitmaps, embeddedMasks, embeddedFonts,
                        state.exportKind.ext, state.quality, scratch, minOf(state.maxOutputDimensionPx, 2560)
                    )
                    storage.fileProviderUriFor(scratch)
                }.getOrNull()
            }
            if (uri != null) onReady(uri)
        }
    }

    fun addImageOverlay(uri: Uri, defaultName: String? = null, isSubjectCutout: Boolean = false) {
        val project = _uiState.value.project ?: run { startTransparentCanvasWithOverlay(uri); return }
        viewModelScope.launch {
            val bmp = decodeViaUniversalResolver(uri, 1024) ?: return@launch
            val name = storage.resolveDisplayName(uri).ifBlank { defaultName ?: storage.getString(R.string.layer_studio_default_photo_layer) }
            val layer = StudioLayer.ImageOverlay(name = if (isSubjectCutout) storage.getString(R.string.layer_studio_cutout_named, name) else name, imageUri = uri.toString(), isSubjectCutout = isSubjectCutout)
            previewOverlayBitmaps[layer.id] = bmp
            commitProject(project.copy(layers = project.layers + layer))
            _uiState.update { it.copy(selectedLayerId = layer.id) }
        }
    }

    fun addAdjustmentLayer() {
        val project = _uiState.value.project ?: return
        val layer = StudioLayer.AdjustmentLayer(name = storage.getString(R.string.layer_default_adjustment, project.layers.count { it is StudioLayer.AdjustmentLayer } + 1))
        commitProject(project.copy(layers = project.layers + layer))
        _uiState.update { it.copy(selectedLayerId = layer.id, activeTab = LayerStudioToolTab.ADJUST) }
    }

    fun addLayerGroup() {
        val project = _uiState.value.project ?: return
        val group = StudioLayer.LayerGroup(name = storage.getString(R.string.layer_default_group, project.layers.count { it is StudioLayer.LayerGroup } + 1))
        commitProject(project.copy(layers = project.layers + group))
        _uiState.update { it.copy(selectedLayerId = group.id) }
    }

    fun addBrushLayer() {
        val project = _uiState.value.project ?: return
        val layer = StudioLayer.BrushDraw(name = storage.getString(R.string.layer_studio_brush_layer_named, project.layers.count { it is StudioLayer.BrushDraw } + 1))
        commitProject(project.copy(layers = project.layers + layer))
        _uiState.update { it.copy(selectedLayerId = layer.id, activeTab = LayerStudioToolTab.BRUSH) }
    }

    fun addTextLayer() {
        val project = _uiState.value.project ?: return
        val layer = StudioLayer.TextOverlay(name = storage.getString(R.string.layer_studio_text_layer_named, project.layers.count { it is StudioLayer.TextOverlay } + 1), text = storage.getString(R.string.layer_studio_text_default))
        commitProject(project.copy(layers = project.layers + layer))
        _uiState.update { it.copy(selectedLayerId = layer.id, activeTab = LayerStudioToolTab.TEXT_SHAPE) }
    }

    fun addShapeLayer(shapeType: StudioShapeType = StudioShapeType.STAR) {
        val project = _uiState.value.project ?: return
        val layer = StudioLayer.ShapeSticker(name = storage.getString(shapeType.labelRes), shapeType = shapeType)
        commitProject(project.copy(layers = project.layers + layer))
        _uiState.update { it.copy(selectedLayerId = layer.id, activeTab = LayerStudioToolTab.TEXT_SHAPE) }
    }

    fun updateLayer(layerId: String, pushHistory: Boolean = true, transform: (StudioLayer) -> StudioLayer) {
        val project = _uiState.value.project ?: return
        commitProject(project.copy(layers = project.layers.map { if (it.id == layerId) transform(it) else it }), pushHistory)
    }

    fun toggleVisibility(id: String) = updateLayer(id) { it.withCommon(visible = !it.visible) }
    fun toggleLock(id: String) = updateLayer(id) { it.withCommon(locked = !it.locked) }
    fun toggleClipToBelow(id: String) = updateLayer(id) { it.withCommon(clipToBelow = !it.clipToBelow) }
    fun duplicateLayer(id: String) {
        val p = _uiState.value.project ?: return
        val idx = p.layers.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        val copy = p.layers[idx].duplicateWithNewId()
        previewOverlayBitmaps[id]?.let { previewOverlayBitmaps[copy.id] = it }
        commitProject(p.copy(layers = p.layers.toMutableList().apply { add(idx + 1, copy) }))
        _uiState.update { it.copy(selectedLayerId = copy.id) }
    }
    fun deleteLayer(id: String) {
        val p = _uiState.value.project ?: return
        val target = p.layers.firstOrNull { it.id == id } ?: return
        if (target is StudioLayer.BasePhoto && p.layers.size == 1) return
        val rem = p.layers.filterNot { it.id == id }
        commitProject(p.copy(layers = rem))
        _uiState.update { it.copy(selectedLayerId = rem.lastOrNull()?.id) }
    }
    fun moveLayerOrder(id: String, delta: Int) {
        val p = _uiState.value.project ?: return
        val idx = p.layers.indexOfFirst { it.id == id }; val tgt = idx + delta
        if (idx < 0 || tgt !in p.layers.indices) return
        val list = p.layers.toMutableList(); val item = list.removeAt(idx); list.add(tgt, item)
        commitProject(p.copy(layers = list))
    }

    fun mergeLayerDown(layerId: String) {
        val st = _uiState.value; val p = st.project ?: return
        val idx = p.layers.indexOfFirst { it.id == layerId }
        if (idx <= 0) return
        val upper = p.layers[idx]; val lower = p.layers[idx - 1]
        if (upper is StudioLayer.LayerGroup || lower is StudioLayer.LayerGroup) return
        viewModelScope.launch {
            val w = st.sourceWidthPx.coerceAtLeast(1); val h = st.sourceHeightPx.coerceAtLeast(1)
            val mergedBmp = compositor.renderComposite(
                p.copy(layers = listOf(lower, upper)), previewBaseBitmap, previewOverlayBitmaps, embeddedMasks, embeddedFonts, maxOf(w, h), false
            )
            val mergedLayer = StudioLayer.ImageOverlay(name = "${lower.name} + ${upper.name}", imageUri = "", scale = 1f)
            previewOverlayBitmaps[mergedLayer.id] = mergedBmp
            val next = p.layers.toMutableList().apply { removeAt(idx); this[idx - 1] = mergedLayer }
            commitProject(p.copy(layers = next))
            _uiState.update { it.copy(selectedLayerId = mergedLayer.id) }
        }
    }

    fun harmonizeSelectedCutout(layerId: String) = updateLayer(layerId) { l ->
        if (l is StudioLayer.ImageOverlay) l.copy(harmonizeStrength = if (l.harmonizeStrength > 0.1f) 0f else 0.72f) else l
    }

    fun updateShadowEffect(layerId: String, fn: (LayerShadowEffect) -> LayerShadowEffect) = updateLayer(layerId, false) { l ->
        if (l is StudioLayer.ImageOverlay) l.copy(shadowEffect = fn(l.shadowEffect)) else l
    }

    fun importCustomFontForSelected(uri: Uri) {
        val ctx = appContext ?: return
        val sel = _uiState.value.selectedLayer as? StudioLayer.TextOverlay ?: return
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(ctx.filesDir, "layer_fonts").apply { mkdirs() }
                    val name = storage.resolveDisplayName(uri).ifBlank { "custom.ttf" }
                    val out = File(dir, name)
                    ctx.contentResolver.openInputStream(uri)?.use { inp -> out.outputStream().use { inp.copyTo(it) } }
                    out.takeIf { it.isFile && it.length() > 0L }
                }.getOrNull()
            } ?: return@launch
            embeddedFonts[file.absolutePath] = file
            updateLayer(sel.id) { l -> if (l is StudioLayer.TextOverlay) l.copy(customFontPath = file.absolutePath, customFontName = file.nameWithoutExtension) else l }
        }
    }

    fun updateMaskFeatherExpand(layerId: String, featherPx: Int? = null, expandPx: Int? = null, inverted: Boolean? = null) {
        updateLayer(layerId, false) { l ->
            val cur = l.layerMask ?: LayerAlphaMaskData(128, 128, LayerHarmonizationAndShadowEngine.encodeMaskBytes(ByteArray(128 * 128) { 0xFF.toByte() }))
            l.withCommon(layerMask = cur.copy(featherPx = featherPx ?: cur.featherPx, expandContractPx = expandPx ?: cur.expandContractPx, inverted = inverted ?: cur.inverted))
        }
    }

    fun paintLayerMaskStroke(points: List<NormalizedPoint>) {
        val sel = _uiState.value.selectedLayer ?: return
        if (points.isEmpty()) return
        val mw = 192; val mh = 192
        val existing = sel.layerMask?.let { LayerHarmonizationAndShadowEngine.decodeMaskBytes(it.compressedAlphaBase64, it.width, it.height) }
        val buf = if (existing != null && existing.size == mw * mh) existing.copyOf() else ByteArray(mw * mh) { 0xFF.toByte() }
        val rPx = (_uiState.value.maskBrushRadiusNorm * mw).coerceAtLeast(2f); val rSq = rPx * rPx
        val target = if (_uiState.value.maskBrushReveal) 0xFF.toByte() else 0x00.toByte()
        for (i in points.indices) {
            val p0 = points[i]; val p1 = if (i + 1 < points.size) points[i + 1] else p0
            val x0 = p0.x * (mw - 1); val y0 = p0.y * (mh - 1); val x1 = p1.x * (mw - 1); val y1 = p1.y * (mh - 1)
            val steps = maxOf(1, (hypot(x1 - x0, y1 - y0) / (rPx * 0.35f)).roundToInt())
            for (s in 0..steps) {
                val t = s.toFloat() / steps; val cx = x0 + (x1 - x0) * t; val cy = y0 + (y1 - y0) * t
                for (y in (cy - rPx).toInt().coerceAtLeast(0)..(cy + rPx).toInt().coerceAtMost(mh - 1)) {
                    for (x in (cx - rPx).toInt().coerceAtLeast(0)..(cx + rPx).toInt().coerceAtMost(mw - 1)) {
                        if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= rSq) buf[y * mw + x] = target
                    }
                }
            }
        }
        val m = sel.layerMask ?: LayerAlphaMaskData(mw, mh)
        updateLayer(sel.id, false) { it.withCommon(layerMask = m.copy(width = mw, height = mh, compressedAlphaBase64 = LayerHarmonizationAndShadowEngine.encodeMaskBytes(buf))) }
    }

    fun refineLayerMaskWithModnet(layerId: String) {
        val runner = aiMaskRunner ?: return
        val sel = _uiState.value.project?.layers?.firstOrNull { it.id == layerId } ?: return
        val srcBmp = previewOverlayBitmaps[sel.id] ?: previewBaseBitmap ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefiningMaskAi = true) }
            runCatching {
                val base = sel.layerMask?.let {
                    LayerHarmonizationAndShadowEngine.decodeMaskBytes(it.compressedAlphaBase64, it.width, it.height)?.let { bytes ->
                        Triple(FloatArray(bytes.size) { i -> (bytes[i].toInt() and 0xFF) / 255f }, it.width, it.height)
                    }
                } ?: runner.segmentSubjectFromBitmap(srcBmp, preferPortraitMatting = true).let { Triple(it.alphaMask, it.width, it.height) }
                val refined = runner.refineAlphaWithModnetHairMatting(srcBmp, base.first, base.second, base.third, sel.layerMask?.featherPx ?: 2, sel.layerMask?.expandContractPx ?: 0)
                val outBytes = ByteArray(refined.size) { i -> (refined[i].coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255).toByte() }
                updateLayer(layerId) {
                    it.withCommon(layerMask = LayerAlphaMaskData(base.second, base.third, LayerHarmonizationAndShadowEngine.encodeMaskBytes(outBytes), featherPx = sel.layerMask?.featherPx ?: 2, expandContractPx = sel.layerMask?.expandContractPx ?: 0))
                }
            }.onFailure { err -> _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) } }
            _uiState.update { it.copy(isRefiningMaskAi = false) }
        }
    }

    fun applyTransformToSelectedLayer(dx: Float, dy: Float, zoom: Float, rotDeg: Float) {
        val layer = _uiState.value.selectedLayer ?: return
        if (layer.locked) return
        val guides = floatArrayOf(0.05f, 0.333f, 0.5f, 0.667f, 0.95f)
        var snapX: Float? = null; var snapY: Float? = null
        fun snap(v: Float, isX: Boolean): Float {
            val c = v.coerceIn(0.02f, 0.98f)
            val hit = guides.firstOrNull { abs(it - c) <= 0.02f }
            if (hit != null) { if (isX) snapX = hit else snapY = hit; return hit }
            return c
        }
        updateLayer(layer.id, false) { cur ->
            when (cur) {
                is StudioLayer.ImageOverlay -> cur.copy(centerX = snap(cur.centerX + dx, true), centerY = snap(cur.centerY + dy, false), scale = (cur.scale * zoom).coerceIn(0.08f, 4f), rotationDeg = (cur.rotationDeg + rotDeg) % 360f)
                is StudioLayer.TextOverlay -> cur.copy(centerX = snap(cur.centerX + dx, true), centerY = snap(cur.centerY + dy, false), scale = (cur.scale * zoom).coerceIn(0.25f, 4f), rotationDeg = (cur.rotationDeg + rotDeg) % 360f)
                is StudioLayer.ShapeSticker -> cur.copy(centerX = snap(cur.centerX + dx, true), centerY = snap(cur.centerY + dy, false), scale = (cur.scale * zoom).coerceIn(0.15f, 4f), rotationDeg = (cur.rotationDeg + rotDeg) % 360f)
                else -> cur
            }
        }
        _uiState.update { it.copy(snapVerticalGuideX = snapX, snapHorizontalGuideY = snapY) }
    }

    fun clearSnapGuides() { _uiState.update { it.copy(snapVerticalGuideX = null, snapHorizontalGuideY = null) }; commitCurrentSnapshotToHistory() }

    fun updateAdjustmentsOnActiveOrBase(transform: (ColorAdjustments) -> ColorAdjustments) {
        val sel = _uiState.value.selectedLayer
        if (sel is StudioLayer.AdjustmentLayer) {
            updateLayer(sel.id, false) { if (it is StudioLayer.AdjustmentLayer) it.copy(adjustments = transform(it.adjustments)) else it }
        } else {
            val base = _uiState.value.project?.baseLayer ?: return
            updateLayer(base.id, false) { if (it is StudioLayer.BasePhoto) it.copy(adjustments = transform(it.adjustments)) else it }
        }
    }

    fun resetAdjustments() = updateAdjustmentsOnActiveOrBase { ColorAdjustments() }
    fun setLut(path: String?) = updateAdjustmentsOnActiveOrBase { it.copy(lutFilePath = path) }
    fun setLutIntensity(i: Float) = updateAdjustmentsOnActiveOrBase { it.copy(lutIntensity = i.coerceIn(0f, 1f)) }

    fun loadLutsAndSwatches() {
        val repo = lutRepository ?: return
        lutSwatchJob?.cancel()
        lutSwatchJob = viewModelScope.launch {
            val luts = runCatching { repo.ensureStarterLutsAndList() }.getOrDefault(emptyList())
            val thumb = previewBaseBitmap?.takeIf { !it.isRecycled }; ownLutSwatches = thumb != null
            val sw = LinkedHashMap<String, Bitmap>(luts.size + 1)
            runCatching {
                sw[ORIGINAL_SWATCH_KEY] = repo.renderSwatchPreview(thumb, null, 80)
                luts.forEach { sw[it.filePath] = repo.renderSwatchPreview(thumb, it.filePath, 80) }
            }
            _uiState.update { it.copy(availableLuts = luts, lutSwatches = sw) }
        }
    }

    fun importLut(uri: Uri) {
        val repo = lutRepository ?: return
        viewModelScope.launch {
            repo.importLut(uri).onSuccess { setLut(it.filePath); loadLutsAndSwatches() }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) } }
        }
    }

    fun deleteLut(e: LutEntryInfo) {
        val repo = lutRepository ?: return
        viewModelScope.launch { if (repo.deleteLut(e.filePath)) loadLutsAndSwatches() }
    }

    fun appendBrushStroke(points: List<NormalizedPoint>) {
        if (points.size < 2) return
        val st = _uiState.value; val proj = st.project ?: return
        val target = (st.selectedLayer as? StudioLayer.BrushDraw)?.takeIf { !it.locked } ?: StudioLayer.BrushDraw(name = storage.getString(R.string.layer_studio_brush_layer_named, proj.layers.count { it is StudioLayer.BrushDraw } + 1)).also {
            commitProject(proj.copy(layers = proj.layers + it), false); _uiState.update { s -> s.copy(selectedLayerId = it.id) }
        }
        val stroke = BrushStroke(st.activeBrushTool, st.brushColorArgb, st.brushWidthFraction, st.brushSoftness, points)
        updateLayer(target.id, true) { if (it is StudioLayer.BrushDraw) it.copy(strokes = it.strokes + stroke) else it }
    }

    fun undo() {
        val cur = _uiState.value.project ?: return
        val prev = history.undo(cur) ?: return
        preGestureSnapshot = null
        _uiState.update { it.copy(project = prev, selectedLayerId = prev.layers.lastOrNull()?.id, canUndo = history.canUndo, canRedo = history.canRedo) }
        schedulePreviewRender()
    }

    fun redo() {
        val cur = _uiState.value.project ?: return
        val next = history.redo(cur) ?: return
        preGestureSnapshot = null
        _uiState.update { it.copy(project = next, selectedLayerId = next.layers.lastOrNull()?.id, canUndo = history.canUndo, canRedo = history.canRedo) }
        schedulePreviewRender()
    }

    fun commitCurrentSnapshotToHistory() {
        val b = preGestureSnapshot ?: return
        history.recordBeforeMutation(b); preGestureSnapshot = null
        _uiState.update { it.copy(canUndo = history.canUndo, canRedo = history.canRedo) }
    }

    fun resumeSavedDraft() {
        val mgr = studioDraftManager ?: return
        viewModelScope.launch {
            val loaded = mgr.loadDraft(StudioDraftDomain.LAYER_PHOTO_STUDIO) ?: return@launch
            val raw = loaded.envelope.layerProjectSnapshot?.rawProjectJson ?: return@launch
            val proj = runCatching { LayerStudioProject.fromJson(raw) }.getOrNull() ?: return@launch
            previewBaseBitmap = if (proj.basePhotoUri.isNotBlank()) decodeViaUniversalResolver(Uri.parse(proj.basePhotoUri), 1080) else null
            _uiState.update { it.copy(project = proj, selectedLayerId = proj.layers.lastOrNull()?.id) }
            schedulePreviewRender()
        }
    }

    fun discardSavedDraft() { viewModelScope.launch { studioDraftManager?.clearDraft(StudioDraftDomain.LAYER_PHOTO_STUDIO) } }

    private fun commitProject(updated: LayerStudioProject, pushHistory: Boolean = true) {
        val prev = _uiState.value.project
        if (pushHistory && prev != null) { history.recordBeforeMutation(preGestureSnapshot ?: prev); preGestureSnapshot = null }
        else if (!pushHistory && preGestureSnapshot == null && prev != null) preGestureSnapshot = prev
        _uiState.update { it.copy(project = updated, canUndo = history.canUndo, canRedo = history.canRedo, lastExportUri = null) }
        schedulePreviewRender()
    }

    private fun schedulePreviewRender() {
        renderJob?.cancel()
        val proj = _uiState.value.project ?: return
        renderJob = viewModelScope.launch {
            val bmp = withContext(Dispatchers.Default) {
                runCatching { compositor.renderComposite(proj, previewBaseBitmap, previewOverlayBitmaps.toMap(), embeddedMasks, embeddedFonts, 960, false) }.getOrNull()
            } ?: return@launch
            _uiState.update { it.copy(compositePreview = bmp) }
            studioDraftManager?.scheduleAutoCheckpoint(viewModelScope, StudioDraftEnvelope(
                domain = StudioDraftDomain.LAYER_PHOTO_STUDIO, draftId = "layer_photo",
                sourceUri = proj.basePhotoUri, sourceDisplayName = proj.baseLayer?.name ?: "Layer Project",
                updatedAtEpochMs = System.currentTimeMillis(),
                layerProjectSnapshot = DraftLayerProjectSnapshot(
                    canvasWidth = _uiState.value.sourceWidthPx, canvasHeight = _uiState.value.sourceHeightPx,
                    activeLayerId = _uiState.value.selectedLayerId,
                    layers = proj.layers.map { DraftLayerSnapshot(it.id, it.name, it::class.java.simpleName, it.visible, it.locked, it.opacity, it.blendMode.name) },
                    rawProjectJson = proj.toJson()
                )
            ))
        }
    }

    private suspend fun decodeViaUniversalResolver(uri: Uri, maxPx: Int): Bitmap? {
        val ctx = appContext
        if (ctx != null && UniversalPhotoStreamResolver.isRemoteExplorerUri(uri.toString())) {
            val src = UniversalPhotoStreamResolver.resolveSource(
                uriString = uri.toString(),
                contentUri = uri,
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = remoteStorageCoordinator
            )
            return UniversalPhotoStreamResolver.decodePhoto(ctx, src, maxPx, false, mountRegistry, transcoder)?.bitmap
        }
        return withContext(Dispatchers.IO) { runCatching { transcoder.decodeBitmap(uri, maxPx) }.getOrNull() }
    }

    private suspend fun readBytesViaResolver(uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
        val uriStr = uri.toString()
        if (UniversalPhotoStreamResolver.isRemoteExplorerUri(uriStr)) {
            val loc = UniversalPhotoStreamResolver.resolveRemoteLocation(uriStr, mountRegistry, remoteStorageCoordinator) ?: return@withContext null
            return@withContext runCatching { loc.fileSystem.openInputStream(loc.normalizedPath).use { it.readBytes() } }.getOrNull()
        }
        appContext?.contentResolver?.openInputStream(uri)?.use { it.readBytes() }
            ?: storage.resolveLocalFileOrNull(uri)?.readBytes()
    }

    private fun encodePngBytes(bmp: Bitmap): ByteArray = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    override fun onCleared() {
        renderJob?.cancel(); lutSwatchJob?.cancel()
        previewOverlayBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }; previewOverlayBitmaps.clear()
        previewBaseBitmap?.takeIf { !it.isRecycled }?.recycle(); previewBaseBitmap = null
        if (ownLutSwatches) _uiState.value.lutSwatches.values.forEach { if (!it.isRecycled) it.recycle() }
        super.onCleared()
    }

    companion object {
        fun factory(
            router: MediaJobRouter, compositor: LayerCompositor, transcoder: ImageFormatTranscoder,
            storage: ScopedMediaStorage, onMediaSaved: () -> Unit = {}, studioDraftManager: StudioDraftManager? = null,
            lutRepository: LutRepository? = null, appContext: Context? = null, mountRegistry: MountRegistry? = null,
            remoteStorageCoordinator: RemoteStorageCoordinator? = null, mirroredThumbDbStore: MirroredThumbDbStore? = null,
            aiMaskRunner: LocalAiMaskingAndDepthRunner? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LayerPhotoEditorViewModel(
                router, compositor, transcoder, storage, onMediaSaved, studioDraftManager, lutRepository,
                appContext, mountRegistry, remoteStorageCoordinator, mirroredThumbDbStore, aiMaskRunner
            ) as T
        }
    }
}
