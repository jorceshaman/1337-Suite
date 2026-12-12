package com.danielsapps.suite1337.ui.ai.enhancer

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOutMap
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Zoom-synced interactive A/B split-slider comparison viewer for [beforeBitmap] vs [afterBitmap].
 * Supports 1×–12× pinch/pan/double-tap inspection where both layers transform identically while
 * the vertical split bar tracks accurately in viewport space, plus a transparency checkerboard backdrop.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ZoomSyncedSplitComparisonCanvas(
    beforeBitmap: Bitmap,
    afterBitmap: Bitmap,
    beforeLabel: String,
    afterLabel: String,
    modifier: Modifier = Modifier
) {
    val beforeImage = remember(beforeBitmap) { beforeBitmap.asImageBitmap() }
    val afterImage = remember(afterBitmap) { afterBitmap.asImageBitmap() }

    val aspectRatio = remember(afterBitmap, beforeBitmap) {
        val w = max(1, afterBitmap.width)
        val h = max(1, afterBitmap.height)
        (w.toFloat() / h.toFloat()).coerceIn(0.45f, 2.2f)
    }

    var scale by remember(beforeBitmap, afterBitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(beforeBitmap, afterBitmap) { mutableStateOf(Offset.Zero) }
    var splitFraction by remember(beforeBitmap, afterBitmap) { mutableFloatStateOf(0.5f) }
    var canvasSizePx by remember { mutableStateOf(IntSize.Zero) }

    val density = LocalDensity.current
    val dividerGrabRadiusPx = with(density) { 28.dp.toPx() }

    fun clampPan(rawPan: Offset, curScale: Float): Offset {
        if (curScale <= 1.01f || canvasSizePx.width <= 0 || canvasSizePx.height <= 0) {
            return Offset.Zero
        }
        val maxX = ((canvasSizePx.width * (curScale - 1f)) * 0.52f).coerceAtLeast(0f)
        val maxY = ((canvasSizePx.height * (curScale - 1f)) * 0.52f).coerceAtLeast(0f)
        return Offset(
            x = rawPan.x.coerceIn(-maxX, maxX),
            y = rawPan.y.coerceIn(-maxY, maxY)
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .heightIn(min = 240.dp, max = 440.dp)
                .clip(RoundedCornerShape(14.dp))
                .onSizeChanged { canvasSizePx = it }
                .pointerInput(beforeBitmap, afterBitmap) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.5f) {
                                scale = 1f
                                panOffset = Offset.Zero
                            } else {
                                scale = 3f
                            }
                        }
                    )
                }
                .pointerInput(beforeBitmap, afterBitmap) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        val splitXAtDown = splitFraction * size.width
                        val isDividerDragStart = abs(firstDown.position.x - splitXAtDown) <= dividerGrabRadiusPx
                        var draggingDivider = isDividerDragStart

                        while (true) {
                            val event = awaitPointerEvent()
                            val activeChanges = event.changes.filter { it.pressed }
                            if (activeChanges.isEmpty()) break

                            if (activeChanges.size >= 2) {
                                // Multi-touch pinch + pan zooms both before/after simultaneously
                                draggingDivider = false
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val oldScale = scale
                                val newScale = (oldScale * zoomChange).coerceIn(1f, 12f)
                                val center = Offset(size.width / 2f, size.height / 2f)
                                val centroid = event.calculateCentroid(useCurrent = false)
                                val zoomRatio = if (oldScale > 0f) newScale / oldScale else 1f
                                val adjustedPan = if (newScale > 1.01f) {
                                    (panOffset + panChange) * zoomRatio +
                                        (centroid - center) * (1f - zoomRatio)
                                } else {
                                    Offset.Zero
                                }
                                scale = newScale
                                panOffset = clampPan(adjustedPan, newScale)
                                activeChanges.forEach { it.consume() }
                            } else if (draggingDivider) {
                                val change = activeChanges.first()
                                if (size.width > 0) {
                                    splitFraction = (change.position.x / size.width.toFloat()).coerceIn(0.03f, 0.97f)
                                }
                                change.consume()
                            } else if (scale > 1.02f) {
                                val panChange = event.calculatePan()
                                panOffset = clampPan(panOffset + panChange, scale)
                                activeChanges.forEach { it.consume() }
                            }
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cw = size.width
                val ch = size.height
                if (cw <= 0f || ch <= 0f) return@Canvas

                // Checkerboard backdrop for transparent cutouts & RGBA upscales
                val cellPx = 16.dp.toPx()
                val cols = ceil((cw / cellPx).toDouble()).toInt().coerceAtMost(96)
                val rows = ceil((ch / cellPx).toDouble()).toInt().coerceAtMost(96)
                val lightCell = Color(0xFF2B2F36)
                val darkCell = Color(0xFF1E2127)
                drawRect(color = darkCell)
                for (ry in 0 until rows) {
                    for (rx in 0 until cols) {
                        if ((rx + ry) and 1 == 0) {
                            drawRect(
                                color = lightCell,
                                topLeft = Offset(rx * cellPx, ry * cellPx),
                                size = Size(cellPx, cellPx)
                            )
                        }
                    }
                }

                // Compute identical fitted display box for both images
                val imgAspect = afterImage.width.toFloat() / max(1, afterImage.height).toFloat()
                val canvasAspect = cw / ch
                val fitW: Float
                val fitH: Float
                if (imgAspect >= canvasAspect) {
                    fitW = cw
                    fitH = cw / imgAspect
                } else {
                    fitH = ch
                    fitW = ch * imgAspect
                }
                val dstOffset = IntOffset(
                    x = ((cw - fitW) * 0.5f).roundToInt(),
                    y = ((ch - fitH) * 0.5f).roundToInt()
                )
                val dstSize = IntSize(
                    width = fitW.roundToInt().coerceAtLeast(1),
                    height = fitH.roundToInt().coerceAtLeast(1)
                )

                val splitX = (cw * splitFraction).coerceIn(0f, cw)
                val pivot = Offset(cw * 0.5f, ch * 0.5f)

                // Left side: BEFORE
                clipRect(left = 0f, top = 0f, right = splitX, bottom = ch) {
                    withTransform({
                        translate(left = panOffset.x, top = panOffset.y)
                        scale(scaleX = scale, scaleY = scale, pivot = pivot)
                    }) {
                        drawImage(
                            image = beforeImage,
                            dstOffset = dstOffset,
                            dstSize = dstSize
                        )
                    }
                }

                // Right side: AFTER
                clipRect(left = splitX, top = 0f, right = cw, bottom = ch) {
                    withTransform({
                        translate(left = panOffset.x, top = panOffset.y)
                        scale(scaleX = scale, scaleY = scale, pivot = pivot)
                    }) {
                        drawImage(
                            image = afterImage,
                            dstOffset = dstOffset,
                            dstSize = dstSize
                        )
                    }
                }

                // Crisp divider line + circular drag handle
                drawLine(
                    color = Color.White,
                    start = Offset(splitX, 0f),
                    end = Offset(splitX, ch),
                    strokeWidth = 2.dp.toPx()
                )
                val handleRadius = 14.dp.toPx()
                val centerY = ch * 0.5f
                drawCircle(
                    color = Color(0xCC121418),
                    radius = handleRadius,
                    center = Offset(splitX, centerY)
                )
                drawCircle(
                    color = Color.White,
                    radius = handleRadius - 2.dp.toPx(),
                    center = Offset(splitX, centerY),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.8.dp.toPx())
                )
            }

            // Corner Labels + Live Zoom Pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(end = 6.dp)
                ) {
                    Text(
                        text = beforeLabel,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Text(
                        text = afterLabel,
                        color = Color(0xFF9BF6B0),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (scale > 1.05f) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp)
                ) {
                    Text(
                        text = String.format(Locale.US, "%.1f×", scale),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Precision split slider & zoom preset row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.split_cmp_ab_label),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
            SuiteSlider(
                value = splitFraction,
                onValueChange = { splitFraction = it },
                valueRange = 0.03f..0.97f,
                modifier = Modifier.weight(1f)
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            listOf(1f, 2f, 4f, 8f).forEach { presetZoom ->
                FilterChip(
                    selected = abs(scale - presetZoom) < 0.2f,
                    onClick = {
                        scale = presetZoom
                        panOffset = clampPan(panOffset, presetZoom)
                    },
                    label = { Text(stringResource(R.string.split_cmp_zoom_preset, presetZoom.toInt())) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.ZoomIn,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            OutlinedButton(
                onClick = {
                    scale = 1f
                    panOffset = Offset.Zero
                    splitFraction = 0.5f
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.ZoomOutMap, contentDescription = null)
                Text(stringResource(R.string.split_cmp_reset_view), modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}
