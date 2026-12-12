package com.danielsapps.suite1337.ui.ai.components

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.masking.MaskCanvasViewportMath
import com.danielsapps.suite1337.core.ai.masking.MaskOperation
import com.danielsapps.suite1337.core.ai.masking.MaskTool
import com.danielsapps.suite1337.core.ai.masking.NormalizedMaskRect
import com.danielsapps.suite1337.core.ai.masking.NormalizedPoint
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskRasterizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shared interactive masking & comparison stage reused across Local ONNX AI, Self-Hosted
 * IOPaint Studio, and upcoming Remote Cloud BYOK studios.
 *
 * - Supports **Brush**, **Eraser**, **Lasso**, **Rectangle/Box** (optionally snapped via MobileSAM),
 *   and **1-Tap Smart Selection** (`+ Include` / `- Exclude`).
 * - Supports true **2-finger pinch/pan zoom** without leaving accidental brush dots.
 * - Includes multi-step **Undo/Redo/Invert/Clear**, **Brush Size / Feather / Mask Dilation**
 *   sliders, and an interactive **Split-Curtain + Hold-to-Compare A/B** overlay.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UnifiedMaskingCanvas(
    sourceBitmap: Bitmap,
    resultBitmap: Bitmap?,
    maskHistory: UnifiedMaskHistoryState,
    activeTool: MaskTool,
    onSelectTool: (MaskTool) -> Unit,
    brushRadiusNormalized: Float,
    onBrushRadiusChange: (Float) -> Unit,
    featherPx: Int,
    onFeatherPxChange: (Int) -> Unit,
    dilationPx: Int,
    onDilationPxChange: (Int) -> Unit,
    onCommitMaskOperation: (MaskOperation) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onInvertMask: () -> Unit,
    onClearMask: () -> Unit,
    isSmartSelectAvailable: Boolean,
    smartSelectLabel: String = "MobileSAM Tap",
    smartSelectPositivePointMode: Boolean = true,
    onToggleSmartSelectPointPolarity: ((Boolean) -> Unit)? = null,
    onSmartSelectTap: ((nx: Float, ny: Float, isPositive: Boolean) -> Unit)? = null,
    onSmartSelectBox: ((NormalizedMaskRect) -> Unit)? = null,
    onRequestSmartSelectSetup: (() -> Unit)? = null,
    maskEditingEnabled: Boolean = true,
    isBusy: Boolean = false,
    engineBadgeText: String? = null,
    liveProgressLabel: String? = null,
    vramTelemetryLabel: String? = null,
    modifier: Modifier = Modifier
) {
    val activeBitmapForAspect = resultBitmap ?: sourceBitmap
    val aspect = (activeBitmapForAspect.width.toFloat() / activeBitmapForAspect.height.coerceAtLeast(1).toFloat())
        .coerceIn(0.6f, 1.85f)

    var zoomScale by remember(sourceBitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(sourceBitmap) { mutableStateOf(Offset.Zero) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }

    var splitCurtainEnabled by remember(resultBitmap == null) { mutableStateOf(false) }
    var splitFraction by remember(resultBitmap == null) { mutableFloatStateOf(0.5f) }
    var isHoldingBefore by remember { mutableStateOf(false) }
    var snapBoxWithSam by remember { mutableStateOf(false) }

    // Async preview overlay rasterized off the UI thread whenever mask history or refinement sliders change
    var maskPreviewImage by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(maskHistory, dilationPx, featherPx, sourceBitmap.width, sourceBitmap.height, maskEditingEnabled) {
        if (!maskEditingEnabled || !maskHistory.hasOperations) {
            maskPreviewImage = null
            return@LaunchedEffect
        }
        val rendered = withContext(Dispatchers.Default) {
            buildPreviewMaskOverlay(
                history = maskHistory,
                srcWidth = sourceBitmap.width,
                srcHeight = sourceBitmap.height,
                dilationPx = dilationPx,
                featherPx = featherPx
            )
        }
        maskPreviewImage = rendered
    }

    val draftPoints = remember { mutableStateListOf<NormalizedPoint>() }
    var draftBoxStart by remember { mutableStateOf<NormalizedPoint?>(null) }
    var draftBoxEnd by remember { mutableStateOf<NormalizedPoint?>(null) }
    var draftStrokeVisible by remember { mutableStateOf(false) }

    val latestTool by rememberUpdatedState(activeTool)
    val latestBrushRadius by rememberUpdatedState(brushRadiusNormalized)
    val latestMaskEditingEnabled by rememberUpdatedState(maskEditingEnabled)
    val latestIsBusy by rememberUpdatedState(isBusy)
    val latestSplitCurtainEnabled by rememberUpdatedState(splitCurtainEnabled && resultBitmap != null)
    val latestIsSmartAvailable by rememberUpdatedState(isSmartSelectAvailable)
    val latestSmartPositive by rememberUpdatedState(smartSelectPositivePointMode)
    val latestSnapBox by rememberUpdatedState(snapBoxWithSam && isSmartSelectAvailable && onSmartSelectBox != null)
    val latestOnCommit by rememberUpdatedState(onCommitMaskOperation)
    val latestOnSmartTap by rememberUpdatedState(onSmartSelectTap)
    val latestOnSmartBox by rememberUpdatedState(onSmartSelectBox)

    val density = LocalDensity.current
    val touchSlopPx = remember(density) { with(density) { 4.dp.toPx() } }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Preview & Interactive Canvas Stage
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect)
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                .clipToBounds()
                .onSizeChanged { stageSize = it }
                .pointerInput(sourceBitmap, resultBitmap) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val downPos = firstDown.position
                        var multiTouchActive = false
                        var exceededSlop = false
                        var gestureZoom = zoomScale
                        var gesturePan = panOffset

                        fun toNorm(screenOffset: Offset): NormalizedPoint {
                            return MaskCanvasViewportMath.screenToNormalized(
                                screenX = screenOffset.x,
                                screenY = screenOffset.y,
                                containerWidth = size.width.toFloat(),
                                containerHeight = size.height.toFloat(),
                                imageWidth = sourceBitmap.width,
                                imageHeight = sourceBitmap.height,
                                zoomScale = gestureZoom,
                                panX = gesturePan.x,
                                panY = gesturePan.y
                            )
                        }

                        if (!latestSplitCurtainEnabled && latestMaskEditingEnabled && !latestIsBusy) {
                            when (latestTool) {
                                MaskTool.BRUSH,
                                MaskTool.ERASER,
                                MaskTool.LASSO -> {
                                    draftPoints.clear()
                                    draftPoints.add(toNorm(downPos))
                                    draftStrokeVisible = false
                                }
                                MaskTool.RECTANGLE -> {
                                    val pt = toNorm(downPos)
                                    draftBoxStart = pt
                                    draftBoxEnd = pt
                                    draftStrokeVisible = false
                                }
                                MaskTool.SMART_SELECT -> Unit
                            }
                        }

                        var lastSinglePos = downPos

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressedChanges = event.changes.filter { it.pressed }
                            val pressedCount = pressedChanges.size

                        if (pressedCount >= 2) {
                            multiTouchActive = true
                            draftPoints.clear()
                            draftBoxStart = null
                            draftBoxEnd = null
                            draftStrokeVisible = false

                            val zoomDelta = event.calculateZoom()
                            val panDelta = event.calculatePan()
                            val nextZoom = (gestureZoom * zoomDelta).coerceIn(1f, 6f)
                            val fitted = MaskCanvasViewportMath.computeFittedBounds(
                                containerWidth = size.width.toFloat(),
                                containerHeight = size.height.toFloat(),
                                imageWidth = sourceBitmap.width,
                                imageHeight = sourceBitmap.height
                            )
                            val (clampedX, clampedY) = MaskCanvasViewportMath.clampPan(
                                panX = gesturePan.x + panDelta.x,
                                panY = gesturePan.y + panDelta.y,
                                containerWidth = size.width.toFloat(),
                                containerHeight = size.height.toFloat(),
                                fittedBounds = fitted,
                                zoomScale = nextZoom
                            )
                            gestureZoom = nextZoom
                            gesturePan = if (nextZoom <= 1.01f) Offset.Zero else Offset(clampedX, clampedY)
                            zoomScale = gestureZoom
                            panOffset = gesturePan
                            event.changes.forEach { it.consume() }
                        } else if (pressedCount == 1) {
                            val change = pressedChanges.first()
                            lastSinglePos = change.position
                            if (!multiTouchActive) {
                                val dist = hypot(
                                    (change.position.x - downPos.x).toDouble(),
                                    (change.position.y - downPos.y).toDouble()
                                ).toFloat()
                                if (dist > touchSlopPx) {
                                    exceededSlop = true
                                    draftStrokeVisible = true
                                }

                                if (latestSplitCurtainEnabled) {
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    splitFraction = (change.position.x / w).coerceIn(0.02f, 0.98f)
                                    change.consume()
                                } else if (latestMaskEditingEnabled && !latestIsBusy) {
                                    when (latestTool) {
                                        MaskTool.BRUSH,
                                        MaskTool.ERASER,
                                        MaskTool.LASSO -> {
                                            if (exceededSlop) {
                                                draftPoints.add(toNorm(change.position))
                                                change.consume()
                                            }
                                        }
                                        MaskTool.RECTANGLE -> {
                                            if (exceededSlop) {
                                                draftBoxEnd = toNorm(change.position)
                                                change.consume()
                                            }
                                        }
                                        MaskTool.SMART_SELECT -> Unit
                                    }
                                }
                            }
                        } else {
                            // All fingers lifted
                            break
                        }
                        }

                        if (!multiTouchActive &&
                            !latestSplitCurtainEnabled &&
                            latestMaskEditingEnabled &&
                            !latestIsBusy
                        ) {
                            when (latestTool) {
                                MaskTool.BRUSH,
                                MaskTool.ERASER -> {
                                    val pts = draftPoints.toList()
                                    if (pts.isNotEmpty()) {
                                        latestOnCommit(
                                            MaskOperation.Stroke(
                                                points = pts,
                                                radiusNormalized = latestBrushRadius,
                                                isEraser = latestTool == MaskTool.ERASER
                                            )
                                        )
                                    }
                                }
                                MaskTool.LASSO -> {
                                    val pts = draftPoints.toList()
                                    if (pts.size >= 3) {
                                        latestOnCommit(MaskOperation.Lasso(polygon = pts))
                                    }
                                }
                                MaskTool.RECTANGLE -> {
                                    val start = draftBoxStart
                                    val end = draftBoxEnd
                                    if (start != null && end != null) {
                                        val rect = NormalizedMaskRect(
                                            left = start.x,
                                            top = start.y,
                                            right = end.x,
                                            bottom = end.y
                                        ).normalized()
                                        if (rect.width >= 0.015f && rect.height >= 0.015f) {
                                            if (latestSnapBox) {
                                                latestOnSmartBox?.invoke(rect)
                                            } else {
                                                latestOnCommit(MaskOperation.Box(rect = rect))
                                            }
                                        }
                                    }
                                }
                                MaskTool.SMART_SELECT -> {
                                    if (!exceededSlop && latestIsSmartAvailable) {
                                        val pt = toNorm(lastSinglePos)
                                        latestOnSmartTap?.invoke(pt.x, pt.y, latestSmartPositive)
                                    }
                                }
                            }
                        }

                        draftPoints.clear()
                        draftBoxStart = null
                        draftBoxEnd = null
                        draftStrokeVisible = false
                    }
                }
        ) {
            // Checkerboard backdrop for transparent cutouts / outpaint previews
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cell = 14.dp.toPx()
                val cols = (size.width / cell).toInt() + 1
                val rows = (size.height / cell).toInt() + 1
                for (r in 0 until rows) {
                    for (c in 0 until cols) {
                        val color = if ((r + c) % 2 == 0) Color(0xFFE2E8F0) else Color(0xFFCBD5E1)
                        drawRect(
                            color = color,
                            topLeft = Offset(c * cell, r * cell),
                            size = Size(cell, cell)
                        )
                    }
                }
            }

            val zoomModifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoomScale
                    scaleY = zoomScale
                    translationX = panOffset.x
                    translationY = panOffset.y
                }

            // Image Layer (Before / After / Interactive Split Curtain)
            if (resultBitmap != null && splitCurtainEnabled && !isHoldingBefore) {
                val splitX = stageSize.width * splitFraction
                val srcImg = remember(sourceBitmap) { sourceBitmap.asImageBitmap() }
                val resImg = remember(resultBitmap) { resultBitmap.asImageBitmap() }
                Canvas(modifier = zoomModifier) {
                    val fitted = MaskCanvasViewportMath.computeFittedBounds(
                        containerWidth = size.width,
                        containerHeight = size.height,
                        imageWidth = sourceBitmap.width,
                        imageHeight = sourceBitmap.height
                    )
                    val cx = size.width * 0.5f
                    val invZoom = 1f / zoomScale.coerceAtLeast(1f)
                    val splitLocalX = cx + ((splitX - cx - panOffset.x) * invZoom)

                    clipRect(left = 0f, top = 0f, right = splitLocalX.coerceIn(0f, size.width), bottom = size.height) {
                        drawImage(
                            image = srcImg,
                            dstOffset = IntOffset(fitted.left.roundToInt(), fitted.top.roundToInt()),
                            dstSize = IntSize(fitted.width.roundToInt().coerceAtLeast(1), fitted.height.roundToInt().coerceAtLeast(1))
                        )
                    }
                    clipRect(left = splitLocalX.coerceIn(0f, size.width), top = 0f, right = size.width, bottom = size.height) {
                        drawImage(
                            image = resImg,
                            dstOffset = IntOffset(fitted.left.roundToInt(), fitted.top.roundToInt()),
                            dstSize = IntSize(fitted.width.roundToInt().coerceAtLeast(1), fitted.height.roundToInt().coerceAtLeast(1))
                        )
                    }
                }

                // Split curtain vertical divider & handle
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val x = (size.width * splitFraction).coerceIn(2f, size.width - 2f)
                    drawLine(
                        color = Color.White,
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 2.5.dp.toPx()
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 14.dp.toPx(),
                        center = Offset(x, size.height * 0.5f)
                    )
                    drawCircle(
                        color = Color(0xFF0F172A),
                        radius = 11.dp.toPx(),
                        center = Offset(x, size.height * 0.5f),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }

                // BEFORE / AFTER badges
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.mask_before_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.mask_after_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            } else {
                val displayedBitmap = if (isHoldingBefore || resultBitmap == null) sourceBitmap else resultBitmap
                Image(
                    bitmap = displayedBitmap.asImageBitmap(),
                    contentDescription = stringResource(
                        if (isHoldingBefore) R.string.mask_before_image_cd else R.string.mask_canvas_preview_cd
                    ),
                    contentScale = ContentScale.Fit,
                    modifier = zoomModifier
                )
            }

            // Mask Preview Overlay + Live Uncommitted Gesture Draft
            if (maskEditingEnabled && !isHoldingBefore && !(splitCurtainEnabled && resultBitmap != null)) {
                maskPreviewImage?.let { maskImg ->
                    Image(
                        bitmap = maskImg,
                        contentDescription = stringResource(R.string.mask_overlay_cd),
                        contentScale = ContentScale.Fit,
                        modifier = zoomModifier
                    )
                }

                if (draftStrokeVisible) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val fitted = MaskCanvasViewportMath.computeFittedBounds(
                            containerWidth = size.width,
                            containerHeight = size.height,
                            imageWidth = sourceBitmap.width,
                            imageHeight = sourceBitmap.height
                        )
                        val minImageSide = minOf(fitted.width, fitted.height) * zoomScale

                        when (activeTool) {
                            MaskTool.BRUSH,
                            MaskTool.ERASER -> {
                                if (draftPoints.isNotEmpty()) {
                                    val strokeColor = if (activeTool == MaskTool.ERASER) {
                                        Color(0x9922C55E)
                                    } else {
                                        Color(0x99F43F5E)
                                    }
                                    val widthPx = (brushRadiusNormalized * 2f * minImageSide).coerceAtLeast(6f)
                                    if (draftPoints.size == 1) {
                                        val (sx, sy) = MaskCanvasViewportMath.normalizedToScreen(
                                            draftPoints.first(),
                                            size.width,
                                            size.height,
                                            sourceBitmap.width,
                                            sourceBitmap.height,
                                            zoomScale,
                                            panOffset.x,
                                            panOffset.y
                                        )
                                        drawCircle(color = strokeColor, radius = widthPx * 0.5f, center = Offset(sx, sy))
                                    } else {
                                        val path = Path().apply {
                                            val (sx0, sy0) = MaskCanvasViewportMath.normalizedToScreen(
                                                draftPoints.first(),
                                                size.width,
                                                size.height,
                                                sourceBitmap.width,
                                                sourceBitmap.height,
                                                zoomScale,
                                                panOffset.x,
                                                panOffset.y
                                            )
                                            moveTo(sx0, sy0)
                                            draftPoints.drop(1).forEach { pt ->
                                                val (sx, sy) = MaskCanvasViewportMath.normalizedToScreen(
                                                    pt,
                                                    size.width,
                                                    size.height,
                                                    sourceBitmap.width,
                                                    sourceBitmap.height,
                                                    zoomScale,
                                                    panOffset.x,
                                                    panOffset.y
                                                )
                                                lineTo(sx, sy)
                                            }
                                        }
                                        drawPath(
                                            path = path,
                                            color = strokeColor,
                                            style = Stroke(width = widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                                        )
                                    }
                                }
                            }
                            MaskTool.LASSO -> {
                                if (draftPoints.size >= 2) {
                                    val path = Path().apply {
                                        val (sx0, sy0) = MaskCanvasViewportMath.normalizedToScreen(
                                            draftPoints.first(),
                                            size.width,
                                            size.height,
                                            sourceBitmap.width,
                                            sourceBitmap.height,
                                            zoomScale,
                                            panOffset.x,
                                            panOffset.y
                                        )
                                        moveTo(sx0, sy0)
                                        draftPoints.drop(1).forEach { pt ->
                                            val (sx, sy) = MaskCanvasViewportMath.normalizedToScreen(
                                                pt,
                                                size.width,
                                                size.height,
                                                sourceBitmap.width,
                                                sourceBitmap.height,
                                                zoomScale,
                                                panOffset.x,
                                                panOffset.y
                                            )
                                            lineTo(sx, sy)
                                        }
                                    }
                                    drawPath(
                                        path = path,
                                        color = Color(0xFFF43F5E),
                                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                                    )
                                }
                            }
                            MaskTool.RECTANGLE -> {
                                val start = draftBoxStart
                                val end = draftBoxEnd
                                if (start != null && end != null) {
                                    val rect = NormalizedMaskRect(start.x, start.y, end.x, end.y).normalized()
                                    val (lx, ty) = MaskCanvasViewportMath.normalizedToScreen(
                                        NormalizedPoint(rect.left, rect.top),
                                        size.width,
                                        size.height,
                                        sourceBitmap.width,
                                        sourceBitmap.height,
                                        zoomScale,
                                        panOffset.x,
                                        panOffset.y
                                    )
                                    val (rx, by) = MaskCanvasViewportMath.normalizedToScreen(
                                        NormalizedPoint(rect.right, rect.bottom),
                                        size.width,
                                        size.height,
                                        sourceBitmap.width,
                                        sourceBitmap.height,
                                        zoomScale,
                                        panOffset.x,
                                        panOffset.y
                                    )
                                    drawRect(
                                        color = Color(0x44F43F5E),
                                        topLeft = Offset(lx, ty),
                                        size = Size((rx - lx).coerceAtLeast(1f), (by - ty).coerceAtLeast(1f))
                                    )
                                    drawRect(
                                        color = Color(0xFFF43F5E),
                                        topLeft = Offset(lx, ty),
                                        size = Size((rx - lx).coerceAtLeast(1f), (by - ty).coerceAtLeast(1f)),
                                        style = Stroke(width = 2.5.dp.toPx())
                                    )
                                }
                            }
                            MaskTool.SMART_SELECT -> Unit
                        }
                    }
                }
            }

            // Zoom / Engine / Hold-Before HUD Chips
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (zoomScale > 1.02f) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.68f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = String.format(Locale.US, "%.1fx", zoomScale),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                if (isHoldingBefore && resultBitmap != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.mask_hud_showing_before),
                            color = MaterialTheme.colorScheme.onPrimary,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                } else if (!liveProgressLabel.isNullOrBlank() || !engineBadgeText.isNullOrBlank() || !vramTelemetryLabel.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (!engineBadgeText.isNullOrBlank() || !vramTelemetryLabel.isNullOrBlank()) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.66f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = listOfNotNull(engineBadgeText, vramTelemetryLabel)
                                        .filter { it.isNotBlank() }
                                        .joinToString(" · "),
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        if (!liveProgressLabel.isNullOrBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = liveProgressLabel,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // A/B Comparison + Zoom Controls Row
        if (resultBitmap != null || zoomScale > 1.02f) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (resultBitmap != null) {
                    FilterChip(
                        selected = splitCurtainEnabled,
                        onClick = { splitCurtainEnabled = !splitCurtainEnabled },
                        label = {
                            Text(
                                stringResource(
                                    if (splitCurtainEnabled) {
                                        R.string.mask_btn_split_active
                                    } else {
                                        R.string.mask_btn_split_curtain
                                    }
                                )
                            )
                        },
                        leadingIcon = { Icon(Icons.Default.Compare, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isHoldingBefore) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .pointerInput(resultBitmap) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    isHoldingBefore = true
                                    try {
                                        waitForUpOrCancellation()
                                    } finally {
                                        isHoldingBefore = false
                                    }
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(
                                text = stringResource(
                                    if (isHoldingBefore) {
                                        R.string.mask_btn_holding_before
                                    } else {
                                        R.string.mask_btn_hold_before
                                    }
                                ),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }

                if (zoomScale > 1.02f) {
                    OutlinedButton(
                        onClick = {
                            zoomScale = 1f
                            panOffset = Offset.Zero
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(stringResource(R.string.mask_btn_reset_zoom))
                    }
                }
            }
        }

        // Masking Tools & Refinement Controls
        if (maskEditingEnabled) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.mask_tools_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = activeTool == MaskTool.BRUSH,
                            onClick = { onSelectTool(MaskTool.BRUSH) },
                            label = { Text(stringResource(MaskTool.BRUSH.labelRes)) },
                            leadingIcon = { Icon(Icons.Default.Brush, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = activeTool == MaskTool.ERASER,
                            onClick = { onSelectTool(MaskTool.ERASER) },
                            label = { Text(stringResource(MaskTool.ERASER.labelRes)) },
                            leadingIcon = { Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = activeTool == MaskTool.LASSO,
                            onClick = { onSelectTool(MaskTool.LASSO) },
                            label = { Text(stringResource(MaskTool.LASSO.labelRes)) },
                            leadingIcon = { Icon(Icons.Default.Gesture, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = activeTool == MaskTool.RECTANGLE,
                            onClick = { onSelectTool(MaskTool.RECTANGLE) },
                            label = { Text(stringResource(MaskTool.RECTANGLE.labelRes)) },
                            leadingIcon = { Icon(Icons.Default.CropFree, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        if (isSmartSelectAvailable) {
                            FilterChip(
                                selected = activeTool == MaskTool.SMART_SELECT,
                                onClick = { onSelectTool(MaskTool.SMART_SELECT) },
                                label = { Text(smartSelectLabel) },
                                leadingIcon = { Icon(Icons.Default.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        } else if (onRequestSmartSelectSetup != null) {
                            AssistChip(
                                onClick = onRequestSmartSelectSetup,
                                label = { Text(stringResource(R.string.mask_smart_select_required, smartSelectLabel)) },
                                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(15.dp)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    if (activeTool == MaskTool.RECTANGLE && isSmartSelectAvailable && onSmartSelectBox != null) {
                        FilterChip(
                            selected = snapBoxWithSam,
                            onClick = { snapBoxWithSam = !snapBoxWithSam },
                            label = { Text(stringResource(R.string.mask_snap_box_sam)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }

                    if (activeTool == MaskTool.SMART_SELECT && isSmartSelectAvailable) {
                        if (onToggleSmartSelectPointPolarity != null) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilterChip(
                                    selected = smartSelectPositivePointMode,
                                    onClick = { onToggleSmartSelectPointPolarity(true) },
                                    label = { Text(stringResource(R.string.mask_polarity_include)) },
                                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = !smartSelectPositivePointMode,
                                    onClick = { onToggleSmartSelectPointPolarity(false) },
                                    label = { Text(stringResource(R.string.mask_polarity_exclude)) },
                                    leadingIcon = { Icon(Icons.Default.Remove, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.mask_smart_select_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (activeTool == MaskTool.BRUSH || activeTool == MaskTool.ERASER) {
                        Column {
                            Text(
                                text = stringResource(R.string.mask_brush_size, (brushRadiusNormalized * 100f).roundToInt()),
                                style = MaterialTheme.typography.labelMedium
                            )
                            SuiteSlider(
                                value = brushRadiusNormalized,
                                onValueChange = onBrushRadiusChange,
                                valueRange = 0.015f..0.14f
                            )
                        }
                    }

                    Column {
                        Text(
                            text = stringResource(R.string.mask_feather, featherPx),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = featherPx.toFloat(),
                            onValueChange = { onFeatherPxChange(it.roundToInt()) },
                            valueRange = 0f..24f
                        )
                    }

                    Column {
                        val sign = if (dilationPx > 0) "+" else ""
                        Text(
                            text = stringResource(R.string.mask_dilation, sign, dilationPx),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = dilationPx.toFloat(),
                            onValueChange = { onDilationPxChange(it.roundToInt()) },
                            valueRange = -16f..24f
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = onUndo,
                            enabled = maskHistory.canUndo && !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(stringResource(R.string.mask_btn_undo))
                        }
                        OutlinedButton(
                            onClick = onRedo,
                            enabled = maskHistory.canRedo && !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(stringResource(R.string.mask_btn_redo))
                        }
                        OutlinedButton(
                            onClick = onInvertMask,
                            enabled = !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.InvertColors, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(stringResource(R.string.mask_btn_invert))
                        }
                        OutlinedButton(
                            onClick = onClearMask,
                            enabled = maskHistory.hasOperations && !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(stringResource(R.string.mask_btn_clear))
                        }
                    }
                }
            }
        }
    }
}

private fun buildPreviewMaskOverlay(
    history: UnifiedMaskHistoryState,
    srcWidth: Int,
    srcHeight: Int,
    dilationPx: Int,
    featherPx: Int
): ImageBitmap? {
    if (!history.hasOperations) return null
    val maxPreviewEdge = 384
    val safeSrcW = srcWidth.coerceAtLeast(1)
    val safeSrcH = srcHeight.coerceAtLeast(1)
    val scale = minOf(1f, maxPreviewEdge.toFloat() / max(safeSrcW, safeSrcH).toFloat())
    val maskW = (safeSrcW * scale).roundToInt().coerceIn(32, maxPreviewEdge)
    val maskH = (safeSrcH * scale).roundToInt().coerceIn(32, maxPreviewEdge)
    val alpha = UnifiedMaskRasterizer.rasterize(
        history = history,
        targetWidth = maskW,
        targetHeight = maskH,
        dilationPx = dilationPx,
        featherPx = featherPx
    )
    if (!UnifiedMaskRasterizer.hasNonEmptyMask(alpha, threshold = 0.03f)) return null
    val pixels = IntArray(maskW * maskH)
    for (i in pixels.indices) {
        val a = alpha[i].coerceIn(0f, 1f)
        pixels[i] = if (a > 0.03f) {
            val outA = (a * 145f).roundToInt().coerceIn(0, 175)
            AndroidColor.argb(outA, 244, 63, 94)
        } else {
            AndroidColor.TRANSPARENT
        }
    }
    return Bitmap.createBitmap(maskW, maskH, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, maskW, 0, 0, maskW, maskH)
    }.asImageBitmap()
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun UnifiedMaskingCanvasLargeFontPreview() {
    val sampleBmp = remember {
        Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(64, 96, 140))
        }
    }
    MaterialTheme {
        Column(modifier = Modifier.padding(12.dp)) {
            UnifiedMaskingCanvas(
                sourceBitmap = sampleBmp,
                resultBitmap = sampleBmp,
                maskHistory = UnifiedMaskHistoryState(
                    operations = listOf(
                        MaskOperation.Box(NormalizedMaskRect(0.2f, 0.2f, 0.7f, 0.7f))
                    )
                ),
                activeTool = MaskTool.BRUSH,
                onSelectTool = {},
                brushRadiusNormalized = 0.05f,
                onBrushRadiusChange = {},
                featherPx = 4,
                onFeatherPxChange = {},
                dilationPx = 2,
                onDilationPxChange = {},
                onCommitMaskOperation = {},
                onUndo = {},
                onRedo = {},
                onInvertMask = {},
                onClearMask = {},
                isSmartSelectAvailable = true
            )
        }
    }
}
