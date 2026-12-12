package com.danielsapps.suite1337.ui.components

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import kotlinx.coroutines.delay
import java.util.Locale

private val HIST_RED = Color(0xFFFF5252)
private val HIST_GREEN = Color(0xFF69F0AE)
private val HIST_BLUE = Color(0xFF448AFF)
private val HIST_LUMA = Color(0xFFFFFFFF)
private val CLIP_HI_COLOR = Color(0x88FF3D00)
private val CLIP_SH_COLOR = Color(0x8800B0FF)

/**
 * Zero-per-frame-allocation live RGB + Rec.709 Luma Histogram overlay card.
 * All [Path] objects are allocated once inside `remember` and rewound on every draw pass.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveHistogramOverlayCard(
    workspace: HistogramWorkspace,
    generation: Long,
    showClippingZebra: Boolean,
    onToggleClippingZebra: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rPath = remember { Path() }
    val gPath = remember { Path() }
    val bPath = remember { Path() }
    val lPath = remember { Path() }
    val lFillPath = remember { Path() }

    val hiText = remember(generation) { String.format(Locale.US, "%.1f", workspace.highlightClipPercent) }
    val shText = remember(generation) { String.format(Locale.US, "%.1f", workspace.shadowClipPercent) }

    Surface(
        color = Color.Black.copy(alpha = 0.78f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.hist_card_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.hist_legend_r),
                        style = MaterialTheme.typography.labelSmall,
                        color = HIST_RED,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.hist_legend_g),
                        style = MaterialTheme.typography.labelSmall,
                        color = HIST_GREEN,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.hist_legend_b),
                        style = MaterialTheme.typography.labelSmall,
                        color = HIST_BLUE,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.hist_legend_l),
                        style = MaterialTheme.typography.labelSmall,
                        color = HIST_LUMA,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp)
            ) {
                // Read generation so Compose invalidates strictly when workspace mutates in-place.
                val gen = generation
                val w = size.width
                val h = size.height
                if (w <= 1f || h <= 1f) return@Canvas

                // Subtle 4-zone tonal guide lines
                val gridColor = Color.White.copy(alpha = 0.14f)
                drawLine(gridColor, Offset(w * 0.25f, 0f), Offset(w * 0.25f, h), strokeWidth = 1f)
                drawLine(gridColor, Offset(w * 0.50f, 0f), Offset(w * 0.50f, h), strokeWidth = 1f)
                drawLine(gridColor, Offset(w * 0.75f, 0f), Offset(w * 0.75f, h), strokeWidth = 1f)
                drawLine(gridColor, Offset(0f, h * 0.50f), Offset(w, h * 0.50f), strokeWidth = 1f)

                if (gen < 0L || workspace.sampledPixelCount == 0) return@Canvas

                traceHistogramPath(workspace.normLuma, w, h, lPath, lFillPath)
                drawPath(path = lFillPath, color = HIST_LUMA.copy(alpha = 0.16f), style = Fill)
                drawPath(path = lPath, color = HIST_LUMA.copy(alpha = 0.85f), style = Stroke(width = 1.6f))

                traceHistogramPath(workspace.normR, w, h, rPath, null)
                drawPath(path = rPath, color = HIST_RED.copy(alpha = 0.90f), style = Stroke(width = 1.8f))

                traceHistogramPath(workspace.normG, w, h, gPath, null)
                drawPath(path = gPath, color = HIST_GREEN.copy(alpha = 0.90f), style = Stroke(width = 1.8f))

                traceHistogramPath(workspace.normB, w, h, bPath, null)
                drawPath(path = bPath, color = HIST_BLUE.copy(alpha = 0.90f), style = Stroke(width = 1.8f))
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = stringResource(R.string.hist_clip_stats, hiText, shText),
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        workspace.highlightClipPercent > 1.0f -> Color(0xFFFFAB91)
                        workspace.shadowClipPercent > 1.0f -> Color(0xFF81D4FA)
                        else -> Color.White.copy(alpha = 0.82f)
                    },
                    modifier = Modifier
                        .align(Alignment.CenterVertically)
                        .padding(end = 8.dp)
                )
                FilterChip(
                    selected = showClippingZebra,
                    onClick = onToggleClippingZebra,
                    label = {
                        Text(
                            text = stringResource(R.string.hist_clipping_toggle),
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color.Black.copy(alpha = 0.55f),
                        labelColor = Color.White,
                        selectedLabelColor = Color.Black,
                        selectedContainerColor = Color(0xFFFFD54F)
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = showClippingZebra,
                        borderColor = Color.White.copy(alpha = 0.80f),
                        selectedBorderColor = Color(0xFFFFD54F)
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

/**
 * Zero-per-frame-allocation spatial highlight (coral-red) and shadow (cyan-blue) clipping overlay
 * drawn from [HistogramWorkspace.clipFlags].
 */
@Composable
fun ClippingZebraCanvasOverlay(
    workspace: HistogramWorkspace,
    generation: Long,
    modifier: Modifier = Modifier
) {
    val cellOffset = remember { floatArrayOf(0f, 0f) }
    Canvas(modifier = modifier) {
        if (generation < 0L || workspace.sampledPixelCount == 0) return@Canvas
        val cols = LiveHistogramAnalyzer.CLIP_GRID_COLS
        val rows = LiveHistogramAnalyzer.CLIP_GRID_ROWS
        val cellW = size.width / cols.toFloat()
        val cellH = size.height / rows.toFloat()
        val flags = workspace.clipFlags
        val cellSize = Size(cellW + 0.5f, cellH + 0.5f)

        var gy = 0
        while (gy < rows) {
            val rowOff = gy * cols
            cellOffset[1] = gy * cellH
            var gx = 0
            while (gx < cols) {
                val f = flags[rowOff + gx].toInt()
                if (f != 0) {
                    cellOffset[0] = gx * cellW
                    if ((f and LiveHistogramAnalyzer.CLIP_FLAG_HIGHLIGHT) != 0) {
                        drawRect(
                            color = CLIP_HI_COLOR,
                            topLeft = Offset(cellOffset[0], cellOffset[1]),
                            size = cellSize
                        )
                    } else if ((f and LiveHistogramAnalyzer.CLIP_FLAG_SHADOW) != 0) {
                        drawRect(
                            color = CLIP_SH_COLOR,
                            topLeft = Offset(cellOffset[0], cellOffset[1]),
                            size = cellSize
                        )
                    }
                }
                gx++
            }
            gy++
        }
    }
}

private fun traceHistogramPath(
    bins: FloatArray,
    width: Float,
    height: Float,
    strokePath: Path,
    fillPath: Path?
) {
    strokePath.rewind()
    fillPath?.rewind()
    val stepX = width / 255f
    val maxH = height - 2f
    val y0 = height - (bins[0].coerceIn(0f, 1f) * maxH)
    strokePath.moveTo(0f, y0)
    fillPath?.moveTo(0f, height)
    fillPath?.lineTo(0f, y0)
    var i = 1
    while (i < 256) {
        val x = i * stepX
        val y = height - (bins[i].coerceIn(0f, 1f) * maxH)
        strokePath.lineTo(x, y)
        fillPath?.lineTo(x, y)
        i++
    }
    fillPath?.lineTo(width, height)
    fillPath?.close()
}

/**
 * Samples frames from a live video view container (`PlayerView` or `VLCVideoLayout`) into a
 * single reusable `256x144` software [Bitmap] when [enabled] is `true`, feeding [workspace] with
 * zero per-frame allocations.
 */
@Composable
fun VideoHistogramSamplerEffect(
    enabled: Boolean,
    isPlaying: Boolean,
    positionKey: Long,
    surfaceContainer: View?,
    workspace: HistogramWorkspace,
    onFrameAnalyzed: (Long) -> Unit
) {
    val reusableBitmap = remember(enabled) {
        if (enabled) Bitmap.createBitmap(256, 144, Bitmap.Config.ARGB_8888) else null
    }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    DisposableEffect(reusableBitmap) {
        onDispose {
            runCatching {
                if (reusableBitmap != null && !reusableBitmap.isRecycled) {
                    reusableBitmap.recycle()
                }
            }
        }
    }

    LaunchedEffect(enabled, isPlaying, positionKey, surfaceContainer, reusableBitmap) {
        if (!enabled || surfaceContainer == null || reusableBitmap == null || reusableBitmap.isRecycled) {
            return@LaunchedEffect
        }
        fun sampleOnce() {
            if (reusableBitmap.isRecycled) return
            val textureView = findFirstViewOfType(surfaceContainer, TextureView::class.java)
            if (textureView != null && textureView.isAvailable) {
                runCatching {
                    textureView.getBitmap(reusableBitmap)
                    if (LiveHistogramAnalyzer.analyzeBitmap(reusableBitmap, workspace)) {
                        onFrameAnalyzed(workspace.generation)
                    }
                }
                return
            }
            val surfaceView = findFirstViewOfType(surfaceContainer, SurfaceView::class.java)
            if (surfaceView != null && surfaceView.holder?.surface?.isValid == true) {
                runCatching {
                    PixelCopy.request(
                        surfaceView,
                        reusableBitmap,
                        { copyResult ->
                            if (copyResult == PixelCopy.SUCCESS && !reusableBitmap.isRecycled) {
                                if (LiveHistogramAnalyzer.analyzeBitmap(reusableBitmap, workspace)) {
                                    onFrameAnalyzed(workspace.generation)
                                }
                            }
                        },
                        mainHandler
                    )
                }
            }
        }

        if (isPlaying) {
            while (true) {
                sampleOnce()
                delay(140L)
            }
        } else {
            delay(80L)
            sampleOnce()
        }
    }
}

private fun <T : View> findFirstViewOfType(root: View?, clazz: Class<T>): T? {
    if (root == null) return null
    if (clazz.isInstance(root)) return clazz.cast(root)
    if (root is ViewGroup) {
        for (i in 0 until root.childCount) {
            val found = findFirstViewOfType(root.getChildAt(i), clazz)
            if (found != null) return found
        }
    }
    return null
}
