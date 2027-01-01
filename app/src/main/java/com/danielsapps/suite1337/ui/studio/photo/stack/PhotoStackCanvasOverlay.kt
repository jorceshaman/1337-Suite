package com.danielsapps.suite1337.ui.studio.photo.stack

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.core.studio.photo.stack.LensBlurShape
import com.danielsapps.suite1337.core.studio.photo.stack.NormPoint
import com.danielsapps.suite1337.core.studio.photo.stack.PerspectiveMode
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoToolPayload
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Interactive LRT-pinned editor canvas supporting Snapseed's **Vertical Swipe Tool Gesture**
 * (vertical drag selects active parameter with translucent HUD; horizontal drag scrubs value),
 * per-step Brush Mask painting with red overlay preview, U-Point pins + pinch radius,
 * Healing brush strokes, 4-Way Perspective corner handles, and Double Exposure transforms.
 */
@Composable
fun PhotoStackCanvasOverlay(
    state: PhotoStackEditorUiState,
    onSelectParamIndex: (Int) -> Unit,
    onUpdateDraftPayload: ((PhotoToolPayload) -> PhotoToolPayload) -> Unit,
    onTapUPoint: (Float, Float) -> Unit,
    onMoveUPoint: (Float, Float) -> Unit,
    onScaleUPointRadius: (Float) -> Unit,
    onAddHealStroke: (List<NormPoint>) -> Unit,
    onSampleWb: (Float, Float) -> Unit,
    onPaintMaskStroke: (List<NormPoint>) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeBmp = when {
        state.showOriginalCompare -> state.originalPreviewBitmap
        state.showControlPointMaskPreview && state.maskPreviewBitmap != null -> state.maskPreviewBitmap
        else -> state.previewBitmap
    }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var showParamHud by remember { mutableStateOf(false) }
    var activeSwipeDir by remember { mutableStateOf(0) } // 0 unset, 1 horizontal, 2 vertical
    var vertAccumPx by remember { mutableFloatStateOf(0f) }
    var activeStrokePoints by remember { mutableStateOf<List<NormPoint>>(emptyList()) }
    var activeCornerIdx by remember { mutableStateOf(-1) }

    val params = remember(state.draftPayload, state.selectedControlPointId) {
        state.draftPayload?.let { PhotoToolUiRegistry.paramsFor(it, state.selectedControlPointId) }.orEmpty()
    }
    val currentParam = params.getOrNull(state.activeParamIndex.coerceIn(0, (params.size - 1).coerceAtLeast(0)))
    val currentParamVal = if (currentParam != null && state.draftPayload != null) {
        currentParam.getter(state.draftPayload)
    } else 0f

    val imgRect = remember(boxSize, activeBmp?.width, activeBmp?.height) {
        computeFitRect(boxSize, activeBmp?.width ?: 1, activeBmp?.height ?: 1)
    }

    fun toNorm(pos: Offset): NormPoint = NormPoint(
        x = ((pos.x - imgRect.left) / imgRect.width.coerceAtLeast(1f)).coerceIn(0f, 1f),
        y = ((pos.y - imgRect.top) / imgRect.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
    )

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { boxSize = it }
                .pointerInput(state.mode, state.draftPayload?.toolKind, state.isWbEyedropperActive) {
                    detectTapGestures { offset ->
                        val np = toNorm(offset)
                        when {
                            state.mode == PhotoEditorMode.EDITING_TOOL && state.isWbEyedropperActive ->
                                onSampleWb(np.x, np.y)
                            state.mode == PhotoEditorMode.EDITING_TOOL && state.draftPayload is PhotoToolPayload.SelectiveUPoint ->
                                onTapUPoint(np.x, np.y)
                        }
                    }
                }
                .pointerInput(state.mode, state.draftPayload?.toolKind, state.selectedControlPointId) {
                    if (state.mode == PhotoEditorMode.EDITING_TOOL &&
                        (state.draftPayload is PhotoToolPayload.SelectiveUPoint || state.draftPayload is PhotoToolPayload.DoubleExposure)
                    ) {
                        detectTransformGestures { _, pan, zoom, rotation ->
                            val p = state.draftPayload
                            if (p is PhotoToolPayload.SelectiveUPoint) {
                                if (abs(zoom - 1f) > 0.01f) onScaleUPointRadius(zoom)
                                if (pan != Offset.Zero) {
                                    onMoveUPoint(pan.x / imgRect.width.coerceAtLeast(1f), pan.y / imgRect.height.coerceAtLeast(1f))
                                }
                            } else if (p is PhotoToolPayload.DoubleExposure) {
                                onUpdateDraftPayload { cur ->
                                    if (cur !is PhotoToolPayload.DoubleExposure) cur else cur.copy(
                                        offsetX = (cur.offsetX + pan.x / imgRect.width.coerceAtLeast(1f)).coerceIn(-0.8f, 0.8f),
                                        offsetY = (cur.offsetY + pan.y / imgRect.height.coerceAtLeast(1f)).coerceIn(-0.8f, 0.8f),
                                        scale = (cur.scale * zoom).coerceIn(0.25f, 3f),
                                        rotationDeg = ((cur.rotationDeg + rotation + 180f) % 360f) - 180f
                                    )
                                }
                            }
                        }
                    }
                }
                .pointerInput(state.mode, state.draftPayload?.toolKind, state.activeParamIndex, params.size, state.brushSession?.strength) {
                    if (state.mode == PhotoEditorMode.ROOT) return@pointerInput
                    detectDragGestures(
                        onDragStart = { start ->
                            activeSwipeDir = 0
                            vertAccumPx = 0f
                            activeCornerIdx = -1
                            when {
                                state.mode == PhotoEditorMode.STACK_BRUSH_MASK ->
                                    activeStrokePoints = listOf(toNorm(start))
                                state.draftPayload is PhotoToolPayload.Healing ->
                                    activeStrokePoints = listOf(toNorm(start))
                                state.draftPayload is PhotoToolPayload.Perspective && state.draftPayload.mode == PerspectiveMode.FREE -> {
                                    val np = toNorm(start)
                                    val corners = perspectiveCornerNorms(state.draftPayload)
                                    activeCornerIdx = corners.indices.minByOrNull { hypot(corners[it].x - np.x, corners[it].y - np.y) } ?: -1
                                    if (activeCornerIdx >= 0 && hypot(corners[activeCornerIdx].x - np.x, corners[activeCornerIdx].y - np.y) > 0.14f) {
                                        activeCornerIdx = -1
                                    }
                                }
                            }
                        },
                        onDragEnd = {
                            if (state.mode == PhotoEditorMode.STACK_BRUSH_MASK && activeStrokePoints.isNotEmpty()) {
                                onPaintMaskStroke(activeStrokePoints)
                            } else if (state.draftPayload is PhotoToolPayload.Healing && activeStrokePoints.isNotEmpty()) {
                                onAddHealStroke(activeStrokePoints)
                            }
                            activeStrokePoints = emptyList()
                            showParamHud = false
                            activeSwipeDir = 0
                            activeCornerIdx = -1
                        },
                        onDragCancel = {
                            activeStrokePoints = emptyList()
                            showParamHud = false
                            activeSwipeDir = 0
                            activeCornerIdx = -1
                        },
                        onDrag = { change, drag ->
                            change.consume()
                            val p = state.draftPayload
                            when {
                                state.mode == PhotoEditorMode.STACK_BRUSH_MASK -> {
                                    val np = toNorm(change.position)
                                    activeStrokePoints = activeStrokePoints + np
                                }
                                p is PhotoToolPayload.Healing -> {
                                    val np = toNorm(change.position)
                                    activeStrokePoints = activeStrokePoints + np
                                }
                                p is PhotoToolPayload.Perspective && p.mode == PerspectiveMode.FREE && activeCornerIdx >= 0 -> {
                                    val dx = drag.x / imgRect.width.coerceAtLeast(1f)
                                    val dy = drag.y / imgRect.height.coerceAtLeast(1f)
                                    onUpdateDraftPayload { cur ->
                                        if (cur !is PhotoToolPayload.Perspective) cur else when (activeCornerIdx) {
                                            0 -> cur.copy(freeTopLeftX = (cur.freeTopLeftX + dx).coerceIn(-0.35f, 0.35f), freeTopLeftY = (cur.freeTopLeftY + dy).coerceIn(-0.35f, 0.35f))
                                            1 -> cur.copy(freeTopRightX = (cur.freeTopRightX + dx).coerceIn(-0.35f, 0.35f), freeTopRightY = (cur.freeTopRightY + dy).coerceIn(-0.35f, 0.35f))
                                            2 -> cur.copy(freeBottomRightX = (cur.freeBottomRightX + dx).coerceIn(-0.35f, 0.35f), freeBottomRightY = (cur.freeBottomRightY + dy).coerceIn(-0.35f, 0.35f))
                                            else -> cur.copy(freeBottomLeftX = (cur.freeBottomLeftX + dx).coerceIn(-0.35f, 0.35f), freeBottomLeftY = (cur.freeBottomLeftY + dy).coerceIn(-0.35f, 0.35f))
                                        }
                                    }
                                }
                                p is PhotoToolPayload.Vignette || p is PhotoToolPayload.LensBlur || p is PhotoToolPayload.MotionBlur -> {
                                    if (activeSwipeDir == 0) {
                                        activeSwipeDir = if (abs(drag.y) > abs(drag.x)) 2 else 1
                                    }
                                    if (activeSwipeDir == 2 && params.size > 1) {
                                        showParamHud = true
                                        vertAccumPx += drag.y
                                        if (abs(vertAccumPx) > 72f) {
                                            val deltaIdx = if (vertAccumPx > 0f) 1 else -1
                                            onSelectParamIndex((state.activeParamIndex + deltaIdx).coerceIn(0, params.lastIndex))
                                            vertAccumPx = 0f
                                        }
                                    } else if (activeSwipeDir == 1 && currentParam != null) {
                                        val span = (currentParam.max - currentParam.min)
                                        val delta = (drag.x / imgRect.width.coerceAtLeast(180f)) * span * 0.9f
                                        onUpdateDraftPayload { cur ->
                                            currentParam.setter(cur, (currentParam.getter(cur) + delta).coerceIn(currentParam.min, currentParam.max))
                                        }
                                    }
                                }
                                p != null && p !is PhotoToolPayload.SelectiveUPoint && p !is PhotoToolPayload.DoubleExposure -> {
                                    if (activeSwipeDir == 0) {
                                        activeSwipeDir = if (abs(drag.y) > abs(drag.x)) 2 else 1
                                    }
                                    if (activeSwipeDir == 2 && params.size > 1) {
                                        showParamHud = true
                                        vertAccumPx += drag.y
                                        if (abs(vertAccumPx) > 72f) {
                                            val deltaIdx = if (vertAccumPx > 0f) 1 else -1
                                            onSelectParamIndex((state.activeParamIndex + deltaIdx).coerceIn(0, params.lastIndex))
                                            vertAccumPx = 0f
                                        }
                                    } else if (activeSwipeDir == 1 && currentParam != null) {
                                        val span = currentParam.max - currentParam.min
                                        val delta = (drag.x / imgRect.width.coerceAtLeast(180f)) * span * 0.9f
                                        onUpdateDraftPayload { cur ->
                                            currentParam.setter(cur, (currentParam.getter(cur) + delta).coerceIn(currentParam.min, currentParam.max))
                                        }
                                    }
                                }
                            }
                        }
                    )
                }
        ) {
            if (activeBmp != null && !activeBmp.isRecycled) {
                Image(
                    bitmap = activeBmp.asImageBitmap(),
                    contentDescription = state.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Overlays (Brush red mask, U-Point pins, Perspective handles, Lens Blur ellipse, Heal stroke)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = imgRect
                if (state.mode == PhotoEditorMode.STACK_BRUSH_MASK) {
                    val session = state.brushSession
                    if (session != null && session.showRedOverlay) {
                        val step = maxOf(1, session.width / 48)
                        val cellW = r.width / session.width
                        val cellH = r.height / session.height
                        var y = 0
                        while (y < session.height) {
                            var x = 0
                            while (x < session.width) {
                                val rawA = (session.alphaBytes[y * session.width + x].toInt() and 0xFF) / 255f
                                val effA = if (session.inverted) 1f - rawA else rawA
                                if (effA > 0.05f) {
                                    drawRect(
                                        color = Color(0xFFFF2D55).copy(alpha = (effA * 0.55f).coerceIn(0f, 0.65f)),
                                        topLeft = Offset(r.left + x * cellW, r.top + y * cellH),
                                        size = Size(cellW * step + 1f, cellH * step + 1f)
                                    )
                                }
                                x += step
                            }
                            y += step
                        }
                    }
                    activeStrokePoints.forEach { np ->
                        drawCircle(Color(0xAAFFFFFF), radius = 14f, center = Offset(r.left + np.x * r.width, r.top + np.y * r.height), style = Stroke(2.5f))
                    }
                }

                when (val p = state.draftPayload) {
                    is PhotoToolPayload.SelectiveUPoint -> {
                        p.points.forEach { pt ->
                            val cx = r.left + pt.normX * r.width
                            val cy = r.top + pt.normY * r.height
                            val sel = pt.id == state.selectedControlPointId
                            val radPx = pt.radiusNorm * hypot(r.width, r.height) * 0.5f
                            if (sel) {
                                drawCircle(Color.White.copy(alpha = 0.55f), radius = radPx, center = Offset(cx, cy), style = Stroke(2.5f))
                            }
                            drawCircle(if (sel) Color(0xFF29B6F6) else Color.White, radius = 18f, center = Offset(cx, cy))
                            drawCircle(Color.Black, radius = 18f, center = Offset(cx, cy), style = Stroke(2f))
                        }
                    }
                    is PhotoToolPayload.Healing -> {
                        val rPx = state.healBrushRadiusNorm * hypot(r.width, r.height) * 0.5f
                        activeStrokePoints.forEach { np ->
                            drawCircle(Color(0x99FF5252), radius = rPx, center = Offset(r.left + np.x * r.width, r.top + np.y * r.height))
                        }
                    }
                    is PhotoToolPayload.Perspective -> {
                        // Rule of thirds alignment grid
                        for (k in 1..2) {
                            val gx = r.left + r.width * (k / 3f)
                            val gy = r.top + r.height * (k / 3f)
                            drawLine(Color.White.copy(alpha = 0.45f), Offset(gx, r.top), Offset(gx, r.top + r.height), 1.5f)
                            drawLine(Color.White.copy(alpha = 0.45f), Offset(r.left, gy), Offset(r.left + r.width, gy), 1.5f)
                        }
                        if (p.mode == PerspectiveMode.FREE) {
                            perspectiveCornerNorms(p).forEach { c ->
                                val pt = Offset(r.left + c.x * r.width, r.top + c.y * r.height)
                                drawCircle(Color(0xFF29B6F6), radius = 20f, center = pt)
                                drawCircle(Color.White, radius = 20f, center = pt, style = Stroke(3f))
                            }
                        }
                    }
                    is PhotoToolPayload.LensBlur -> {
                        val cx = r.left + p.centerX * r.width
                        val cy = r.top + p.centerY * r.height
                        val rad = p.radius * minOf(r.width, r.height)
                        if (p.shape == LensBlurShape.ELLIPTICAL) {
                            drawCircle(Color.White.copy(alpha = 0.7f), rad, Offset(cx, cy), style = Stroke(2.5f))
                        } else {
                            drawLine(Color.White.copy(alpha = 0.7f), Offset(r.left, cy - rad), Offset(r.left + r.width, cy - rad), 2.5f)
                            drawLine(Color.White.copy(alpha = 0.7f), Offset(r.left, cy + rad), Offset(r.left + r.width, cy + rad), 2.5f)
                        }
                    }
                    else -> Unit
                }
            }

            // Top thin horizontal scrub value bar during tool edit
            if (state.mode == PhotoEditorMode.EDITING_TOOL && currentParam != null) {
                val frac = ((currentParamVal - currentParam.min) / (currentParam.max - currentParam.min).coerceAtLeast(1f)).coerceIn(0f, 1f)
                Column(
                    modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(currentParam.labelRes), color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text(String.format(Locale.US, "%+.0f", currentParamVal), color = Color(0xFF80D8FF), style = MaterialTheme.typography.labelLarge)
                    }
                    Box(modifier = Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.25f))) {
                        Box(modifier = Modifier.fillMaxWidth(frac).height(3.dp).background(Color(0xFF29B6F6)))
                    }
                }
            }

            // Snapseed Vertical-Swipe Floating Parameter Menu HUD
            if (showParamHud && params.isNotEmpty()) {
                Surface(
                    color = Color.Black.copy(alpha = 0.82f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.align(Alignment.Center).padding(24.dp)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        params.forEachIndexed { idx, spec ->
                            val sel = idx == state.activeParamIndex
                            Text(
                                text = stringResource(spec.labelRes),
                                color = if (sel) Color(0xFF29B6F6) else Color.White.copy(alpha = 0.72f),
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                style = if (sel) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float)

private fun computeFitRect(box: IntSize, imgW: Int, imgH: Int): FitRect {
    if (box.width <= 0 || box.height <= 0 || imgW <= 0 || imgH <= 0) return FitRect(0f, 0f, 1f, 1f)
    val ir = imgW.toFloat() / imgH.toFloat()
    val br = box.width.toFloat() / box.height.toFloat()
    return if (ir > br) {
        val w = box.width.toFloat()
        val h = w / ir
        FitRect(0f, (box.height - h) * 0.5f, w, h)
    } else {
        val h = box.height.toFloat()
        val w = h * ir
        FitRect((box.width - w) * 0.5f, 0f, w, h)
    }
}

private fun perspectiveCornerNorms(p: PhotoToolPayload.Perspective): List<NormPoint> = listOf(
    NormPoint((0f + p.freeTopLeftX).coerceIn(0f, 1f), (0f + p.freeTopLeftY).coerceIn(0f, 1f)),
    NormPoint((1f + p.freeTopRightX).coerceIn(0f, 1f), (0f + p.freeTopRightY).coerceIn(0f, 1f)),
    NormPoint((1f + p.freeBottomRightX).coerceIn(0f, 1f), (1f + p.freeBottomRightY).coerceIn(0f, 1f)),
    NormPoint((0f + p.freeBottomLeftX).coerceIn(0f, 1f), (1f + p.freeBottomLeftY).coerceIn(0f, 1f))
)
