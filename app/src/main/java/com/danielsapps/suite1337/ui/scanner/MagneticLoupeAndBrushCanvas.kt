package com.danielsapps.suite1337.ui.scanner

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import com.danielsapps.suite1337.core.pdf.scanner.cleanup.ScannerEraseStroke
import com.danielsapps.suite1337.ui.components.SuiteSlider
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class ScannerCanvasEditMode {
    CORNERS,
    ERASE_BRUSH,
    PREVIEW
}

/**
 * Interactive document canvas combining:
 * - **Magnetic Loupe Corner Handles** (`2.5×` circular magnified crosshair preview floating above
 *   the dragged corner so the user's finger never hides the paper edge)
 * - **Erase Stain / Crease Brush** overlay with live stroke preview
 * - **Live Processed Preview** showing deskew + cleanup + handwriting/finger removal.
 */
@Composable
fun MagneticLoupeAndBrushCanvas(
    pageId: String,
    sourceBitmap: Bitmap,
    displayBitmap: Bitmap,
    quad: DocumentQuad,
    editMode: ScannerCanvasEditMode,
    eraseStrokes: List<ScannerEraseStroke>,
    brushRadiusNorm: Float,
    onCornerChanged: (cornerIndex: Int, normX: Float, normY: Float) -> Unit,
    onAddEraseStroke: (ScannerEraseStroke) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeBmp = if (editMode == ScannerCanvasEditMode.PREVIEW && !displayBitmap.isRecycled) displayBitmap else sourceBitmap
    val primaryColor = MaterialTheme.colorScheme.primary
    val eraseColor = Color(0xAAFF5252)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 240.dp, max = 420.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (!activeBmp.isRecycled) {
            val aspect = (activeBmp.width.toFloat() / activeBmp.height.coerceAtLeast(1)).coerceIn(0.45f, 2.2f)
            val srcImageBitmap = remember(activeBmp) { activeBmp.asImageBitmap() }
            Box(modifier = Modifier.aspectRatio(aspect).clipToBounds()) {
                Image(
                    bitmap = srcImageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )

                when (editMode) {
                    ScannerCanvasEditMode.CORNERS -> {
                        var activeCorner by remember(pageId) { mutableIntStateOf(-1) }
                        var loupePointNorm by remember(pageId) { mutableStateOf<Point2D?>(null) }

                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(pageId, quad) {
                                    detectDragGestures(
                                        onDragStart = { offset ->
                                            val nx = offset.x / size.width.coerceAtLeast(1)
                                            val ny = offset.y / size.height.coerceAtLeast(1)
                                            val corners = quad.asList()
                                            var bestIdx = -1
                                            var bestDist = 0.16f
                                            corners.forEachIndexed { idx, pt ->
                                                val d = hypot(pt.x - nx, pt.y - ny)
                                                if (d < bestDist) { bestDist = d; bestIdx = idx }
                                            }
                                            activeCorner = bestIdx
                                            if (bestIdx in 0..3) loupePointNorm = corners[bestIdx]
                                        },
                                        onDragEnd = { activeCorner = -1; loupePointNorm = null },
                                        onDragCancel = { activeCorner = -1; loupePointNorm = null },
                                        onDrag = { change, _ ->
                                            if (activeCorner in 0..3) {
                                                change.consume()
                                                val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                loupePointNorm = Point2D(nx, ny)
                                                onCornerChanged(activeCorner, nx, ny)
                                            }
                                        }
                                    )
                                }
                        ) {
                            val pts = quad.asList().map { Offset(it.x * size.width, it.y * size.height) }
                            val path = Path().apply {
                                moveTo(pts[0].x, pts[0].y)
                                lineTo(pts[1].x, pts[1].y)
                                lineTo(pts[2].x, pts[2].y)
                                lineTo(pts[3].x, pts[3].y)
                                close()
                            }
                            drawPath(path, color = primaryColor.copy(alpha = 0.14f))
                            drawPath(path, color = primaryColor, style = Stroke(width = 3.dp.toPx()))
                            pts.forEachIndexed { idx, pt ->
                                val rOuter = if (idx == activeCorner) 15.dp.toPx() else 12.dp.toPx()
                                drawCircle(Color.White, radius = rOuter, center = pt)
                                drawCircle(primaryColor, radius = rOuter - 3.dp.toPx(), center = pt)
                            }

                            // 2.5x Magnetic Loupe floating above the active dragged corner handle
                            val lp = loupePointNorm
                            if (activeCorner in 0..3 && lp != null) {
                                val loupeR = 46.dp.toPx()
                                val cornerX = lp.x * size.width
                                val cornerY = lp.y * size.height
                                val loupeCenterY = if (cornerY > loupeR * 2.5f) {
                                    cornerY - loupeR * 1.9f
                                } else {
                                    (cornerY + loupeR * 1.9f).coerceAtMost(size.height - loupeR)
                                }
                                val loupeCenterX = cornerX.coerceIn(loupeR, (size.width - loupeR).coerceAtLeast(loupeR))
                                val center = Offset(loupeCenterX, loupeCenterY)
                                val zoom = 2.5f
                                val srcHalfW = ((activeBmp.width / zoom) * (loupeR / size.width.coerceAtLeast(1f))).roundToInt().coerceAtLeast(12)
                                val srcHalfH = ((activeBmp.height / zoom) * (loupeR / size.height.coerceAtLeast(1f))).roundToInt().coerceAtLeast(12)
                                val sx = (lp.x * activeBmp.width).roundToInt()
                                val sy = (lp.y * activeBmp.height).roundToInt()
                                val sLeft = (sx - srcHalfW).coerceIn(0, (activeBmp.width - 2).coerceAtLeast(0))
                                val sTop = (sy - srcHalfH).coerceIn(0, (activeBmp.height - 2).coerceAtLeast(0))
                                val sW = (srcHalfW * 2).coerceAtMost(activeBmp.width - sLeft).coerceAtLeast(1)
                                val sH = (srcHalfH * 2).coerceAtMost(activeBmp.height - sTop).coerceAtLeast(1)

                                val clipCircle = Path().apply {
                                    addOval(
                                        androidx.compose.ui.geometry.Rect(
                                            center.x - loupeR, center.y - loupeR,
                                            center.x + loupeR, center.y + loupeR
                                        )
                                    )
                                }
                                clipPath(clipCircle) {
                                    drawImage(
                                        image = srcImageBitmap,
                                        srcOffset = IntOffset(sLeft, sTop),
                                        srcSize = IntSize(sW, sH),
                                        dstOffset = IntOffset((center.x - loupeR).roundToInt(), (center.y - loupeR).roundToInt()),
                                        dstSize = IntSize((loupeR * 2f).roundToInt(), (loupeR * 2f).roundToInt())
                                    )
                                }
                                drawCircle(Color.White, radius = loupeR, center = center, style = Stroke(width = 3.dp.toPx()))
                                drawCircle(primaryColor, radius = loupeR, center = center, style = Stroke(width = 1.5.dp.toPx()))
                                val cross = 10.dp.toPx()
                                drawLine(primaryColor, Offset(center.x - cross, center.y), Offset(center.x + cross, center.y), 2.dp.toPx())
                                drawLine(primaryColor, Offset(center.x, center.y - cross), Offset(center.x, center.y + cross), 2.dp.toPx())
                            }
                        }
                    }

                    ScannerCanvasEditMode.ERASE_BRUSH -> {
                        val livePoints = remember(pageId) { mutableStateListOf<Point2D>() }
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(pageId, brushRadiusNorm) {
                                    detectDragGestures(
                                        onDragStart = { off ->
                                            livePoints.clear()
                                            livePoints += Point2D(
                                                (off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                                                (off.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            )
                                        },
                                        onDragEnd = {
                                            if (livePoints.isNotEmpty()) {
                                                onAddEraseStroke(ScannerEraseStroke(livePoints.toList(), brushRadiusNorm))
                                            }
                                            livePoints.clear()
                                        },
                                        onDragCancel = { livePoints.clear() },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            livePoints += Point2D(
                                                (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                                                (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            )
                                        }
                                    )
                                }
                        ) {
                            val minSide = minOf(size.width, size.height)
                            fun drawStrokePath(pts: List<Point2D>, radiusNorm: Float) {
                                if (pts.isEmpty()) return
                                val sw = (radiusNorm * minSide * 2f).coerceAtLeast(8f)
                                if (pts.size == 1) {
                                    drawCircle(eraseColor, radius = sw * 0.5f, center = Offset(pts[0].x * size.width, pts[0].y * size.height))
                                } else {
                                    val p = Path().apply {
                                        moveTo(pts[0].x * size.width, pts[0].y * size.height)
                                        for (i in 1 until pts.size) lineTo(pts[i].x * size.width, pts[i].y * size.height)
                                    }
                                    drawPath(p, color = eraseColor, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                                }
                            }
                            eraseStrokes.forEach { drawStrokePath(it.pointsNorm, it.radiusNorm) }
                            drawStrokePath(livePoints, brushRadiusNorm)
                        }
                    }

                    ScannerCanvasEditMode.PREVIEW -> Unit
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScannerCleanupAndBrushControls(
    editMode: ScannerCanvasEditMode,
    brushRadiusNorm: Float,
    hasBrushStrokes: Boolean,
    autoRemoveFingers: Boolean,
    eraseHandwriting: Boolean,
    onBrushRadiusChange: (Float) -> Unit,
    onUndoBrush: () -> Unit,
    onClearBrush: () -> Unit,
    onToggleAutoRemoveFingers: () -> Unit,
    onToggleEraseHandwriting: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (editMode == ScannerCanvasEditMode.ERASE_BRUSH) {
            Text(stringResource(R.string.doc_scan_brush_size_label), style = MaterialTheme.typography.labelMedium)
            SuiteSlider(
                value = brushRadiusNorm,
                onValueChange = onBrushRadiusChange,
                valueRange = 0.012f..0.075f
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    enabled = hasBrushStrokes,
                    onClick = onUndoBrush,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.doc_scan_brush_undo_btn)) }
                OutlinedButton(
                    enabled = hasBrushStrokes,
                    onClick = onClearBrush,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.doc_scan_brush_clear_btn)) }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = autoRemoveFingers,
                onClick = onToggleAutoRemoveFingers,
                label = {
                    Text(
                        stringResource(
                            if (autoRemoveFingers) R.string.doc_scan_auto_remove_fingers_on
                            else R.string.doc_scan_auto_remove_fingers_btn
                        )
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = eraseHandwriting,
                onClick = onToggleEraseHandwriting,
                label = {
                    Text(
                        stringResource(
                            if (eraseHandwriting) R.string.doc_scan_erase_handwriting_on
                            else R.string.doc_scan_erase_handwriting_btn
                        )
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}
