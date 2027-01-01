package com.danielsapps.suite1337.ui.studio.photo.stack

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.drafts.StudioDraftDomain
import com.danielsapps.suite1337.core.drafts.StudioDraftEnvelope
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import com.danielsapps.suite1337.core.studio.photo.stack.HealStroke
import com.danielsapps.suite1337.core.studio.photo.stack.NormPoint
import com.danielsapps.suite1337.core.studio.photo.stack.PerspectiveAndExpandEngine
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoColorAndUPointEngine
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoEditStack
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoEditStackBitmapRenderer
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoEditStackCodec
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoEditStackReplayEngine
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoEditStep
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRecipe
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRecipeCodec
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRepository
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackExportManager
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackExportRequest
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackExportResult
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackSaveMode
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoStackSidecarStore
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoToolKind
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoToolPayload
import com.danielsapps.suite1337.core.studio.photo.stack.PixelFrame
import com.danielsapps.suite1337.core.studio.photo.stack.SelectiveControlPoint
import com.danielsapps.suite1337.core.studio.photo.stack.StackBrushStrength
import com.danielsapps.suite1337.core.studio.photo.stack.StepBrushMask
import com.danielsapps.suite1337.core.ui.UiText
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhotoStackEditorViewModel(
    private val appContext: Context,
    private val lookRepository: PhotoLookRepository,
    private val sidecarStore: PhotoStackSidecarStore,
    private val exportManager: PhotoStackExportManager,
    private val studioDraftManager: StudioDraftManager,
    private val mountRegistry: MountRegistry?,
    private val remoteStorageCoordinator: RemoteStorageCoordinator?,
    private val transcoder: ImageFormatTranscoder?,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val localAiModelRepository: LocalAiModelRepository?
) : ViewModel() {

    private val _state = MutableStateFlow(PhotoStackEditorUiState())
    val state: StateFlow<PhotoStackEditorUiState> = _state.asStateFlow()

    private val undoStack = ArrayDeque<PhotoEditStack>()
    private val redoStack = ArrayDeque<PhotoEditStack>()
    private val prefixCache = PhotoEditStackReplayEngine.PrefixCache()
    private val overlayCache = LinkedHashMap<String, PixelFrame>()
    private var basePreviewBitmap: Bitmap? = null
    private var basePreviewFrame: PixelFrame? = null
    private var renderJob: Job? = null
    private var initializedUri: String? = null

    init {
        viewModelScope.launch {
            lookRepository.ensureLoaded()
            lookRepository.allLooks.collect { looks ->
                _state.update { it.copy(allLooks = looks) }
            }
        }
    }

    fun initialize(uriString: String, incomingLookPayload: String? = null) {
        if (uriString.isBlank() || uriString == initializedUri) return
        initializedUri = uriString
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, sourceUriString = uriString, errorText = null) }
            val resolved = UniversalPhotoStreamResolver.resolveSource(
                uriString = uriString,
                contentUri = runCatching { Uri.parse(uriString) }.getOrNull(),
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = remoteStorageCoordinator
            )
            val decoded = UniversalPhotoStreamResolver.decodePhoto(
                context = appContext,
                source = resolved,
                maxSidePx = 1024,
                fullRes = false,
                mountRegistry = mountRegistry,
                transcoder = transcoder
            )?.bitmap
            if (decoded == null) {
                _state.update {
                    it.copy(isLoading = false, errorText = UiText.StringResource(R.string.pstack_error_decode_source))
                }
                return@launch
            }
            val sw = UniversalPhotoStreamResolver.ensureSoftwareArgb8888(decoded)
            if (sw !== decoded) decoded.recycle()
            basePreviewBitmap?.recycle()
            basePreviewBitmap = sw
            basePreviewFrame = PhotoEditStackBitmapRenderer.bitmapToFrame(sw)
            prefixCache.clear()

            val aiAvailable = withContext(Dispatchers.IO) {
                localAiModelRepository?.resolveModelForCapability(LocalAiCapability.OBJECT_ERASE_INPAINT) != null
            }
            val sidecar = sidecarStore.loadSidecar(uriString, resolved.displayName, mountRegistry, remoteStorageCoordinator)
            val draft = studioDraftManager.loadDraft(StudioDraftDomain.PHOTO_EDIT_STACK)
                ?.takeIf { it.envelope.sourceUri == uriString }
                ?.envelope?.photoStackJson
                ?.let(PhotoEditStackCodec::decodeStackJson)
            val incomingLook = incomingLookPayload?.takeIf { it.isNotBlank() }?.let { raw ->
                PhotoLookRecipeCodec.decodeFromQrPayload(raw) ?: PhotoLookRecipeCodec.decodeLookJson(raw)
            }
            val startingStack = sidecar?.stack ?: PhotoEditStack()
            _state.update {
                it.copy(
                    isLoading = false,
                    displayName = resolved.displayName,
                    isRemoteSource = resolved.remoteLocation != null,
                    originalPreviewBitmap = sw,
                    previewBitmap = sw,
                    stack = startingStack,
                    isOnnxInpaintAvailable = aiAvailable,
                    pendingDraftRestore = draft?.takeIf { d -> d.steps.isNotEmpty() && d != startingStack },
                    pendingIncomingLook = incomingLook
                )
            }
            scheduleRender()
        }
    }

    fun restorePendingDraft() {
        val draft = _state.value.pendingDraftRestore ?: return
        commitStack(draft)
        _state.update { it.copy(pendingDraftRestore = null, statusText = UiText.StringResource(R.string.pstack_status_draft_restored)) }
    }

    fun dismissPendingDraft() {
        _state.update { it.copy(pendingDraftRestore = null) }
        viewModelScope.launch { studioDraftManager.clearDraft(StudioDraftDomain.PHOTO_EDIT_STACK) }
    }

    fun applyPendingIncomingLook() {
        val look = _state.value.pendingIncomingLook ?: return
        applyLookRecipe(look)
        _state.update { it.copy(pendingIncomingLook = null) }
    }

    fun dismissPendingIncomingLook() = _state.update { it.copy(pendingIncomingLook = null) }

    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.addLast(_state.value.stack)
        val prev = undoStack.removeLast()
        _state.update { it.copy(stack = prev, undoDepth = undoStack.size, redoDepth = redoStack.size) }
        scheduleCheckpoint(prev)
        scheduleRender()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.addLast(_state.value.stack)
        val next = redoStack.removeLast()
        _state.update { it.copy(stack = next, undoDepth = undoStack.size, redoDepth = redoStack.size) }
        scheduleCheckpoint(next)
        scheduleRender()
    }

    fun openNewTool(kind: PhotoToolKind) {
        val payload = PhotoEditStack.defaultPayloadFor(kind)
        val initialPtId = if (payload is PhotoToolPayload.SelectiveUPoint) payload.points.firstOrNull()?.id else null
        _state.update {
            it.copy(
                mode = PhotoEditorMode.EDITING_TOOL,
                editingStepId = null,
                draftPayload = payload,
                activeParamIndex = 0,
                selectedControlPointId = initialPtId,
                showControlPointMaskPreview = false,
                isWbEyedropperActive = false,
                showToolsSheet = false,
                showStackDrawer = false
            )
        }
        scheduleRender()
    }

    fun editExistingStep(stepId: String) {
        val step = _state.value.stack.steps.firstOrNull { it.stepId == stepId } ?: return
        val firstPt = (step.toolPayload as? PhotoToolPayload.SelectiveUPoint)?.points?.firstOrNull()?.id
        _state.update {
            it.copy(
                mode = PhotoEditorMode.EDITING_TOOL,
                editingStepId = step.stepId,
                draftPayload = step.toolPayload,
                activeParamIndex = 0,
                selectedControlPointId = firstPt,
                showControlPointMaskPreview = false,
                isWbEyedropperActive = false,
                showStackDrawer = false
            )
        }
        scheduleRender()
    }

    fun cancelActiveTool() {
        _state.update {
            it.copy(
                mode = PhotoEditorMode.ROOT,
                editingStepId = null,
                draftPayload = null,
                showControlPointMaskPreview = false,
                maskPreviewBitmap = null,
                isWbEyedropperActive = false,
                brushSession = null
            )
        }
        scheduleRender()
    }

    fun commitActiveTool() {
        val s = _state.value
        val draft = s.draftPayload ?: return
        val nextStack = if (s.editingStepId != null) {
            s.stack.updateStep(s.editingStepId) { it.copy(toolPayload = draft, enabled = true) }
        } else {
            s.stack.appendStep(PhotoEditStep(toolPayload = draft))
        }
        commitStack(nextStack)
        _state.update {
            it.copy(
                mode = PhotoEditorMode.ROOT,
                editingStepId = null,
                draftPayload = null,
                showControlPointMaskPreview = false,
                maskPreviewBitmap = null,
                isWbEyedropperActive = false
            )
        }
    }

    fun updateDraftPayload(transform: (PhotoToolPayload) -> PhotoToolPayload) {
        val cur = _state.value.draftPayload ?: return
        val next = transform(cur)
        _state.update { it.copy(draftPayload = next) }
        scheduleRender(debounceMs = 24L)
    }

    fun selectParamIndex(index: Int) {
        val s = _state.value
        val p = s.draftPayload ?: return
        val list = PhotoToolUiRegistry.paramsFor(p, s.selectedControlPointId)
        if (list.isEmpty()) return
        _state.update { it.copy(activeParamIndex = index.coerceIn(0, list.lastIndex)) }
    }

    fun addOrSelectControlPoint(normX: Float, normY: Float) {
        val p = _state.value.draftPayload as? PhotoToolPayload.SelectiveUPoint ?: return
        val hit = p.points.firstOrNull { hypot(it.normX - normX, it.normY - normY) < 0.06f }
        if (hit != null) {
            _state.update { it.copy(selectedControlPointId = hit.id) }
            scheduleRender(debounceMs = 16L)
            return
        }
        if (p.points.size >= PhotoToolPayload.SelectiveUPoint.MAX_CONTROL_POINTS) return
        val newPt = SelectiveControlPoint(normX = normX.coerceIn(0f, 1f), normY = normY.coerceIn(0f, 1f))
        _state.update {
            it.copy(
                draftPayload = p.copy(points = p.points + newPt),
                selectedControlPointId = newPt.id,
                activeParamIndex = 0
            )
        }
        scheduleRender(debounceMs = 16L)
    }

    fun moveSelectedControlPoint(dxNorm: Float, dyNorm: Float) {
        val id = _state.value.selectedControlPointId ?: return
        updateDraftPayload { p ->
            val s = p as? PhotoToolPayload.SelectiveUPoint ?: return@updateDraftPayload p
            s.copy(points = s.points.map {
                if (it.id == id) it.copy(normX = (it.normX + dxNorm).coerceIn(0f, 1f), normY = (it.normY + dyNorm).coerceIn(0f, 1f))
                else it
            })
        }
    }

    fun scaleSelectedControlPointRadius(zoomFactor: Float) {
        val id = _state.value.selectedControlPointId ?: return
        updateDraftPayload { p ->
            val s = p as? PhotoToolPayload.SelectiveUPoint ?: return@updateDraftPayload p
            s.copy(points = s.points.map {
                if (it.id == id) it.copy(radiusNorm = (it.radiusNorm * zoomFactor).coerceIn(0.06f, 0.85f)) else it
            })
        }
    }

    fun deleteSelectedControlPoint() {
        val id = _state.value.selectedControlPointId ?: return
        val p = _state.value.draftPayload as? PhotoToolPayload.SelectiveUPoint ?: return
        val remaining = p.points.filterNot { it.id == id }
        _state.update {
            it.copy(draftPayload = p.copy(points = remaining), selectedControlPointId = remaining.firstOrNull()?.id)
        }
        scheduleRender(debounceMs = 16L)
    }

    fun toggleControlPointMaskPreview() {
        _state.update { it.copy(showControlPointMaskPreview = !it.showControlPointMaskPreview) }
        scheduleRender(debounceMs = 16L)
    }

    fun addHealStroke(points: List<NormPoint>) {
        if (points.isEmpty()) return
        val r = _state.value.healBrushRadiusNorm
        updateDraftPayload { p ->
            val h = p as? PhotoToolPayload.Healing ?: return@updateDraftPayload p
            h.copy(strokes = h.strokes + HealStroke(points, r))
        }
    }

    fun setHealBrushRadius(radiusNorm: Float) = _state.update { it.copy(healBrushRadiusNorm = radiusNorm.coerceIn(0.01f, 0.12f)) }

    fun toggleHealAiInpaint() = updateDraftPayload { p ->
        val h = p as? PhotoToolPayload.Healing ?: return@updateDraftPayload p
        h.copy(useOnnxAiInpaint = !h.useOnnxAiInpaint)
    }

    fun undoLastHealStroke() = updateDraftPayload { p ->
        val h = p as? PhotoToolPayload.Healing ?: return@updateDraftPayload p
        if (h.strokes.isEmpty()) h else h.copy(strokes = h.strokes.dropLast(1))
    }

    fun toggleWbEyedropper() = _state.update { it.copy(isWbEyedropperActive = !it.isWbEyedropperActive) }

    fun sampleWhiteBalanceAt(normX: Float, normY: Float) {
        val frame = basePreviewFrame ?: return
        val x = (normX.coerceIn(0f, 1f) * (frame.width - 1)).roundToInt()
        val y = (normY.coerceIn(0f, 1f) * (frame.height - 1)).roundToInt()
        val px = frame.pixels[y * frame.width + x]
        val (temp, tint) = PhotoColorAndUPointEngine.computeNeutralGrayOffsets(
            (px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF
        )
        _state.update { it.copy(isWbEyedropperActive = false) }
        updateDraftPayload { p ->
            val wb = p as? PhotoToolPayload.WhiteBalance ?: return@updateDraftPayload p
            wb.copy(temperature = temp, tint = tint)
        }
    }

    fun runAutoHorizon() {
        val frame = basePreviewFrame ?: return
        viewModelScope.launch {
            val angle = withContext(Dispatchers.Default) {
                PerspectiveAndExpandEngine.estimateAutoHorizonAngleDeg(frame.pixels, frame.width, frame.height)
            }
            updateDraftPayload { p ->
                val ps = p as? PhotoToolPayload.Perspective ?: return@updateDraftPayload p
                ps.copy(rotateDeg = angle)
            }
        }
    }

    fun setDoubleExposureOverlayUri(uri: Uri) {
        updateDraftPayload { p ->
            val d = p as? PhotoToolPayload.DoubleExposure ?: return@updateDraftPayload p
            d.copy(overlayUri = uri.toString())
        }
    }

    fun toggleStepEnabled(stepId: String) = commitStack(_state.value.stack.toggleStepEnabled(stepId))
    fun deleteStep(stepId: String) = commitStack(_state.value.stack.deleteStep(stepId))
    fun moveStep(fromIndex: Int, toIndex: Int) = commitStack(_state.value.stack.moveStep(fromIndex, toIndex))
    fun setStepOpacity(stepId: String, opacity: Float) =
        commitStack(_state.value.stack.updateStep(stepId) { it.copy(opacity = opacity.coerceIn(0f, 1f)) })

    fun openStackBrush(stepId: String) {
        val step = _state.value.stack.steps.firstOrNull { it.stepId == stepId } ?: return
        val base = basePreviewFrame ?: return
        val mw = 192
        val mh = ((base.height.toFloat() / base.width.coerceAtLeast(1)) * mw).roundToInt().coerceIn(64, 256)
        val existing = step.stepBrushMask
        val alpha = if (existing != null) {
            StepBrushMask.resampleBytes(existing.decodeAlphaBytes(), existing.width, existing.height, mw, mh)
                .takeIf { it.size == mw * mh } ?: ByteArray(mw * mh) { 0xFF.toByte() }
        } else {
            ByteArray(mw * mh) { 0xFF.toByte() }
        }
        _state.update {
            it.copy(
                mode = PhotoEditorMode.STACK_BRUSH_MASK,
                showStackDrawer = false,
                brushSession = ActiveBrushSession(stepId, mw, mh, alpha, existing?.inverted ?: false)
            )
        }
    }

    fun paintMaskStroke(points: List<NormPoint>) {
        val session = _state.value.brushSession ?: return
        if (points.isEmpty()) return
        val next = session.alphaBytes.copyOf()
        val rPx = (session.brushRadiusNorm * maxOf(session.width, session.height)).coerceAtLeast(2f)
        val rSq = rPx * rPx
        val targetAlpha = session.strength.alphaByte.toByte()
        for (i in points.indices) {
            val p0 = points[i]
            val p1 = if (i + 1 < points.size) points[i + 1] else p0
            val x0 = p0.x * (session.width - 1); val y0 = p0.y * (session.height - 1)
            val x1 = p1.x * (session.width - 1); val y1 = p1.y * (session.height - 1)
            val steps = maxOf(1, (hypot(x1 - x0, y1 - y0) / (rPx * 0.3f)).roundToInt())
            for (s in 0..steps) {
                val t = s.toFloat() / steps
                val cx = x0 + (x1 - x0) * t; val cy = y0 + (y1 - y0) * t
                val lx = (cx - rPx).toInt().coerceAtLeast(0); val rx = (cx + rPx).toInt().coerceAtMost(session.width - 1)
                val ty = (cy - rPx).toInt().coerceAtLeast(0); val by = (cy + rPx).toInt().coerceAtMost(session.height - 1)
                for (y in ty..by) {
                    val dy = y - cy
                    for (x in lx..rx) {
                        val dx = x - cx
                        if (dx * dx + dy * dy <= rSq) next[y * session.width + x] = targetAlpha
                    }
                }
            }
        }
        _state.update { it.copy(brushSession = session.copy(alphaBytes = next)) }
    }

    fun updateBrushStrength(strength: StackBrushStrength) =
        _state.update { it.copy(brushSession = it.brushSession?.copy(strength = strength)) }

    fun updateBrushRadius(radiusNorm: Float) =
        _state.update { it.copy(brushSession = it.brushSession?.copy(brushRadiusNorm = radiusNorm.coerceIn(0.02f, 0.2f))) }

    fun toggleBrushOverlay() =
        _state.update { it.copy(brushSession = it.brushSession?.copy(showRedOverlay = !it.brushSession.showRedOverlay)) }

    fun invertBrushMask() =
        _state.update { it.copy(brushSession = it.brushSession?.copy(inverted = !it.brushSession.inverted)) }

    fun commitStackBrush() {
        val session = _state.value.brushSession ?: return
        val mask = StepBrushMask.encodeAlphaBytes(session.alphaBytes, session.width, session.height, session.inverted)
        commitStack(_state.value.stack.setStepBrushMask(session.stepId, mask))
        _state.update { it.copy(mode = PhotoEditorMode.ROOT, brushSession = null) }
    }

    fun applyLookRecipe(recipe: PhotoLookRecipe) {
        val clean = recipe.stack.stripImageSpecificMasks()
        commitStack(clean)
        _state.update { it.copy(statusText = UiText.StringResource(R.string.pstack_status_look_applied, recipe.name)) }
    }

    fun saveCurrentAsLook(name: String) {
        val trimmed = name.trim().ifBlank { return }
        val stack = _state.value.stack
        if (stack.steps.isEmpty()) return
        viewModelScope.launch {
            val saved = lookRepository.saveLook(PhotoLookRecipe(name = trimmed, stack = stack))
            _state.update { it.copy(statusText = UiText.StringResource(R.string.pstack_status_look_saved, saved.name)) }
        }
    }

    fun openQrCardForCurrentStack(name: String) {
        val stack = _state.value.stack.stripImageSpecificMasks()
        if (stack.steps.isEmpty()) return
        _state.update {
            it.copy(
                showStackDrawer = false,
                qrCardRecipe = PhotoLookRecipe(
                    id = UUID.randomUUID().toString().take(8),
                    name = name.ifBlank { it.displayName.substringBeforeLast('.') },
                    stack = stack
                )
            )
        }
    }

    fun openQrCardForLook(recipe: PhotoLookRecipe) = _state.update { it.copy(qrCardRecipe = recipe) }
    fun dismissQrCard() = _state.update { it.copy(qrCardRecipe = null) }
    fun setShowQrScanner(show: Boolean) = _state.update { it.copy(showQrScannerSheet = show) }
    fun setShowStackDrawer(show: Boolean) = _state.update { it.copy(showStackDrawer = show) }
    fun setShowToolsSheet(show: Boolean) = _state.update { it.copy(showToolsSheet = show) }
    fun setShowExportSheet(show: Boolean) = _state.update { it.copy(showExportSheet = show) }
    fun setShowOriginalCompare(show: Boolean) = _state.update { it.copy(showOriginalCompare = show) }
    fun clearStatus() = _state.update { it.copy(statusText = null, errorText = null) }

    fun updateExportConfig(
        saveMode: PhotoStackSaveMode? = null,
        format: ImageOutputFormat? = null,
        quality: Int? = null,
        preserveExif: Boolean? = null,
        preserveGainmap: Boolean? = null,
        saveToRemoteFolder: Boolean? = null,
        saveSidecar: Boolean? = null
    ) = _state.update {
        it.copy(
            exportSaveMode = saveMode ?: it.exportSaveMode,
            exportFormat = format ?: it.exportFormat,
            exportQuality = quality ?: it.exportQuality,
            exportPreserveExif = preserveExif ?: it.exportPreserveExif,
            exportPreserveGainmap = preserveGainmap ?: it.exportPreserveGainmap,
            exportSaveToRemoteFolder = saveToRemoteFolder ?: it.exportSaveToRemoteFolder,
            exportSaveSidecar = saveSidecar ?: it.exportSaveSidecar
        )
    }

    fun saveSidecarOnly() {
        val s = _state.value
        viewModelScope.launch {
            val ok = sidecarStore.saveSidecar(s.sourceUriString, s.displayName, s.stack, mountRegistry, remoteStorageCoordinator)
            _state.update {
                it.copy(statusText = UiText.StringResource(if (ok) R.string.pstack_status_sidecar_saved else R.string.pstack_error_sidecar_save))
            }
        }
    }

    fun exportFullResolution() {
        val s = _state.value
        if (s.isExporting || s.sourceUriString.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(isExporting = true, showExportSheet = false) }
            val res = exportManager.exportFullResolution(
                PhotoStackExportRequest(
                    sourceUriString = s.sourceUriString,
                    displayName = s.displayName,
                    stack = s.stack,
                    saveMode = s.exportSaveMode,
                    outputFormat = s.exportFormat,
                    quality = s.exportQuality,
                    preserveExif = s.exportPreserveExif,
                    preserveGainmap = s.exportPreserveGainmap,
                    saveToRemoteSourceFolder = s.exportSaveToRemoteFolder,
                    saveSidecar = s.exportSaveSidecar
                )
            )
            when (res) {
                is PhotoStackExportResult.Success -> {
                    studioDraftManager.clearDraft(StudioDraftDomain.PHOTO_EDIT_STACK)
                    _state.update {
                        it.copy(
                            isExporting = false,
                            statusText = UiText.StringResource(R.string.pstack_status_exported, res.savedName)
                        )
                    }
                }
                is PhotoStackExportResult.Failure -> _state.update {
                    it.copy(isExporting = false, errorText = UiText.DynamicString(res.message))
                }
            }
        }
    }

    private fun commitStack(next: PhotoEditStack) {
        undoStack.addLast(_state.value.stack)
        if (undoStack.size > 40) undoStack.removeFirst()
        redoStack.clear()
        _state.update { it.copy(stack = next, undoDepth = undoStack.size, redoDepth = 0) }
        scheduleCheckpoint(next)
        scheduleRender()
    }

    private fun scheduleCheckpoint(stack: PhotoEditStack) {
        val s = _state.value
        if (s.sourceUriString.isBlank()) return
        studioDraftManager.scheduleAutoCheckpoint(
            scope = viewModelScope,
            envelope = StudioDraftEnvelope(
                domain = StudioDraftDomain.PHOTO_EDIT_STACK,
                draftId = "photo_stack_active",
                sourceUri = s.sourceUriString,
                sourceDisplayName = s.displayName,
                pipelineOrModeLabel = "PhotoEditStack (${stack.steps.size})",
                updatedAtEpochMs = System.currentTimeMillis(),
                photoStackJson = PhotoEditStackCodec.encodeStackJson(stack),
                undoDepth = undoStack.size,
                redoDepth = redoStack.size
            )
        )
    }

    private fun scheduleRender(debounceMs: Long = 0L) {
        val base = basePreviewBitmap ?: return
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val s = _state.value
            val effectiveStack = if (s.mode == PhotoEditorMode.EDITING_TOOL && s.draftPayload != null) {
                if (s.editingStepId != null) {
                    s.stack.updateStep(s.editingStepId) { it.copy(toolPayload = s.draftPayload, enabled = true) }
                } else {
                    s.stack.appendStep(PhotoEditStep("draft_preview", toolPayload = s.draftPayload))
                }
            } else s.stack

            _state.update { it.copy(isRendering = true) }
            val rendered = PhotoEditStackBitmapRenderer.renderBitmap(
                context = appContext,
                baseBitmap = base,
                stack = effectiveStack,
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = remoteStorageCoordinator,
                transcoder = transcoder,
                localAiImageEngine = localAiImageEngine,
                localAiModelRepository = localAiModelRepository,
                prefixCache = prefixCache,
                overlayFrameCache = overlayCache
            )
            var maskBmp: Bitmap? = null
            if (s.showControlPointMaskPreview && s.draftPayload is PhotoToolPayload.SelectiveUPoint) {
                val targetPt = s.draftPayload.points.firstOrNull { it.id == s.selectedControlPointId }
                    ?: s.draftPayload.points.firstOrNull()
                val baseFr = basePreviewFrame
                if (targetPt != null && baseFr != null) {
                    maskBmp = withContext(Dispatchers.Default) {
                        val px = PhotoColorAndUPointEngine.renderControlPointMaskPreview(
                            baseFr.pixels, baseFr.width, baseFr.height, targetPt
                        )
                        Bitmap.createBitmap(baseFr.width, baseFr.height, Bitmap.Config.ARGB_8888).apply {
                            setPixels(px, 0, baseFr.width, 0, 0, baseFr.width, baseFr.height)
                        }
                    }
                }
            }
            _state.update { it.copy(previewBitmap = rendered, maskPreviewBitmap = maskBmp, isRendering = false) }
        }
    }

    override fun onCleared() {
        renderJob?.cancel()
        prefixCache.clear()
        overlayCache.clear()
        basePreviewBitmap?.takeIf { !it.isRecycled }?.recycle()
        basePreviewBitmap = null
        basePreviewFrame = null
        super.onCleared()
    }

    class Factory(
        private val appContext: Context,
        private val lookRepository: PhotoLookRepository,
        private val sidecarStore: PhotoStackSidecarStore,
        private val exportManager: PhotoStackExportManager,
        private val studioDraftManager: StudioDraftManager,
        private val mountRegistry: MountRegistry?,
        private val remoteStorageCoordinator: RemoteStorageCoordinator?,
        private val transcoder: ImageFormatTranscoder?,
        private val localAiImageEngine: LocalAiImageEngine?,
        private val localAiModelRepository: LocalAiModelRepository?
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = PhotoStackEditorViewModel(
            appContext, lookRepository, sidecarStore, exportManager, studioDraftManager,
            mountRegistry, remoteStorageCoordinator, transcoder, localAiImageEngine, localAiModelRepository
        ) as T
    }
}
