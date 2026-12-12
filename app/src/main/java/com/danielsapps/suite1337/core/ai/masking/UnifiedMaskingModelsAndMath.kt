package com.danielsapps.suite1337.core.ai.masking

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class NormalizedPoint(
    val x: Float,
    val y: Float
)

data class NormalizedMaskRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    fun normalized(): NormalizedMaskRect {
        val l = min(left, right).coerceIn(0f, 1f)
        val r = max(left, right).coerceIn(0f, 1f)
        val t = min(top, bottom).coerceIn(0f, 1f)
        val b = max(top, bottom).coerceIn(0f, 1f)
        return NormalizedMaskRect(left = l, top = t, right = r, bottom = b)
    }
}

enum class MaskTool(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    BRUSH("Brush", R.string.mask_tool_brush),
    ERASER("Eraser", R.string.mask_tool_eraser),
    LASSO("Lasso", R.string.mask_tool_lasso),
    RECTANGLE("Box", R.string.mask_tool_box),
    SMART_SELECT("Smart Tap", R.string.mask_tool_smart_tap)
}

enum class RasterCombineMode {
    REPLACE,
    UNION,
    SUBTRACT
}

sealed interface MaskOperation {
    data class Stroke(
        val points: List<NormalizedPoint>,
        val radiusNormalized: Float,
        val isEraser: Boolean
    ) : MaskOperation

    data class Lasso(
        val polygon: List<NormalizedPoint>,
        val isEraser: Boolean = false
    ) : MaskOperation

    data class Box(
        val rect: NormalizedMaskRect,
        val isEraser: Boolean = false
    ) : MaskOperation

    class RasterMask private constructor(
        val width: Int,
        val height: Int,
        private val quantizedAlpha: ByteArray,
        val combineMode: RasterCombineMode = RasterCombineMode.UNION,
        val sourceLabel: String = "MobileSAM"
    ) : MaskOperation {
        constructor(
            width: Int,
            height: Int,
            alpha: FloatArray,
            combineMode: RasterCombineMode = RasterCombineMode.UNION,
            sourceLabel: String = "MobileSAM"
        ) : this(
            width = width,
            height = height,
            quantizedAlpha = ByteArray(alpha.size) { idx ->
                (alpha[idx].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255).toByte()
            },
            combineMode = combineMode,
            sourceLabel = sourceLabel
        )

        val alphaSize: Int
            get() = quantizedAlpha.size

        val alpha: FloatArray
            get() = FloatArray(quantizedAlpha.size) { idx ->
                (quantizedAlpha[idx].toInt() and 0xFF) / 255f
            }

        fun alphaAt(index: Int): Float = (quantizedAlpha[index].toInt() and 0xFF) / 255f

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is RasterMask) return false
            return width == other.width &&
                height == other.height &&
                combineMode == other.combineMode &&
                sourceLabel == other.sourceLabel &&
                quantizedAlpha.contentEquals(other.quantizedAlpha)
        }

        override fun hashCode(): Int {
            var result = width
            result = 31 * result + height
            result = 31 * result + quantizedAlpha.contentHashCode()
            result = 31 * result + combineMode.hashCode()
            result = 31 * result + sourceLabel.hashCode()
            return result
        }
    }

    data object Invert : MaskOperation
    data object Clear : MaskOperation
}

data class UnifiedMaskHistoryState(
    val operations: List<MaskOperation> = emptyList(),
    val undoneOperations: List<MaskOperation> = emptyList()
) {
    val canUndo: Boolean
        get() = operations.isNotEmpty()

    val canRedo: Boolean
        get() = undoneOperations.isNotEmpty()

    val hasOperations: Boolean
        get() = operations.isNotEmpty() && operations.last() !is MaskOperation.Clear

    fun push(op: MaskOperation, maxHistory: Int = 40): UnifiedMaskHistoryState {
        val next = (operations + op).let { list ->
            val cap = maxHistory.coerceAtLeast(1)
            if (list.size > cap) list.takeLast(cap) else list
        }
        return UnifiedMaskHistoryState(
            operations = next,
            undoneOperations = emptyList()
        )
    }

    fun undo(maxHistory: Int = 40): UnifiedMaskHistoryState {
        if (operations.isEmpty()) return this
        val nextRedo = (undoneOperations + operations.last()).takeLast(maxHistory.coerceAtLeast(1))
        return UnifiedMaskHistoryState(
            operations = operations.dropLast(1),
            undoneOperations = nextRedo
        )
    }

    fun redo(): UnifiedMaskHistoryState {
        if (undoneOperations.isEmpty()) return this
        return UnifiedMaskHistoryState(
            operations = operations + undoneOperations.last(),
            undoneOperations = undoneOperations.dropLast(1)
        )
    }

    fun invert(): UnifiedMaskHistoryState = push(MaskOperation.Invert)

    fun clear(): UnifiedMaskHistoryState =
        if (operations.isEmpty() || operations.last() is MaskOperation.Clear) {
            this
        } else {
            push(MaskOperation.Clear)
        }
}

/**
 * Pure-Kotlin coordinate transforms between screen pointer coordinates inside a zoomed/panned
 * `ContentScale.Fit` stage and normalized `[0, 1]` image coordinates.
 */
object MaskCanvasViewportMath {

    data class FittedImageBounds(
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float
    )

    fun computeFittedBounds(
        containerWidth: Float,
        containerHeight: Float,
        imageWidth: Int,
        imageHeight: Int
    ): FittedImageBounds {
        if (containerWidth <= 0f || containerHeight <= 0f || imageWidth <= 0 || imageHeight <= 0) {
            return FittedImageBounds(0f, 0f, containerWidth.coerceAtLeast(1f), containerHeight.coerceAtLeast(1f))
        }
        val scale = min(containerWidth / imageWidth.toFloat(), containerHeight / imageHeight.toFloat())
        val drawnW = imageWidth * scale
        val drawnH = imageHeight * scale
        val left = (containerWidth - drawnW) * 0.5f
        val top = (containerHeight - drawnH) * 0.5f
        return FittedImageBounds(left = left, top = top, width = drawnW, height = drawnH)
    }

    fun screenToNormalized(
        screenX: Float,
        screenY: Float,
        containerWidth: Float,
        containerHeight: Float,
        imageWidth: Int,
        imageHeight: Int,
        zoomScale: Float,
        panX: Float,
        panY: Float
    ): NormalizedPoint {
        val safeZoom = zoomScale.coerceAtLeast(0.1f)
        val cx = containerWidth * 0.5f
        val cy = containerHeight * 0.5f
        // Invert Compose graphicsLayer center-origin transform: screen = center + (local - center) * zoom + pan
        val localX = cx + ((screenX - cx - panX) / safeZoom)
        val localY = cy + ((screenY - cy - panY) / safeZoom)
        val fitted = computeFittedBounds(containerWidth, containerHeight, imageWidth, imageHeight)
        val nx = ((localX - fitted.left) / fitted.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val ny = ((localY - fitted.top) / fitted.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return NormalizedPoint(nx, ny)
    }

    fun normalizedToScreen(
        point: NormalizedPoint,
        containerWidth: Float,
        containerHeight: Float,
        imageWidth: Int,
        imageHeight: Int,
        zoomScale: Float,
        panX: Float,
        panY: Float
    ): Pair<Float, Float> {
        val fitted = computeFittedBounds(containerWidth, containerHeight, imageWidth, imageHeight)
        val localX = fitted.left + point.x.coerceIn(0f, 1f) * fitted.width
        val localY = fitted.top + point.y.coerceIn(0f, 1f) * fitted.height
        val cx = containerWidth * 0.5f
        val cy = containerHeight * 0.5f
        val sx = cx + (localX - cx) * zoomScale + panX
        val sy = cy + (localY - cy) * zoomScale + panY
        return sx to sy
    }

    fun clampPan(
        panX: Float,
        panY: Float,
        containerWidth: Float,
        containerHeight: Float,
        fittedBounds: FittedImageBounds,
        zoomScale: Float
    ): Pair<Float, Float> {
        if (zoomScale <= 1.01f) return 0f to 0f
        val scaledW = fittedBounds.width * zoomScale
        val scaledH = fittedBounds.height * zoomScale
        val maxPanX = max(0f, (scaledW - containerWidth) * 0.5f + fittedBounds.width * 0.15f)
        val maxPanY = max(0f, (scaledH - containerHeight) * 0.5f + fittedBounds.height * 0.15f)
        return panX.coerceIn(-maxPanX, maxPanX) to panY.coerceIn(-maxPanY, maxPanY)
    }
}

/**
 * Pure-JVM rasterizer converting [UnifiedMaskHistoryState] (Brush, Eraser, Lasso, Box,
 * MobileSAM/InteractiveSeg RasterMask, Invert, Clear) plus Dilation & Feather sliders into a
 * normalized `[0, 1]` mask buffer at arbitrary target dimensions.
 */
object UnifiedMaskRasterizer {

    fun rasterize(
        history: UnifiedMaskHistoryState,
        targetWidth: Int,
        targetHeight: Int,
        dilationPx: Int = 0,
        featherPx: Int = 0
    ): FloatArray {
        val w = targetWidth.coerceAtLeast(1)
        val h = targetHeight.coerceAtLeast(1)
        val out = FloatArray(w * h)
        val minDim = min(w, h).toFloat()

        for (op in history.operations) {
            when (op) {
                is MaskOperation.Clear -> {
                    out.fill(0f)
                }
                is MaskOperation.Invert -> {
                    for (i in out.indices) {
                        out[i] = (1f - out[i]).coerceIn(0f, 1f)
                    }
                }
                is MaskOperation.Stroke -> {
                    rasterizeStroke(out, w, h, minDim, op)
                }
                is MaskOperation.Box -> {
                    rasterizeBox(out, w, h, op)
                }
                is MaskOperation.Lasso -> {
                    rasterizePolygon(out, w, h, op)
                }
                is MaskOperation.RasterMask -> {
                    mergeRasterMask(out, w, h, op)
                }
            }
        }

        val hasAnyActive = hasNonEmptyMask(out, threshold = 0.001f)
        if (hasAnyActive && (dilationPx != 0 || featherPx > 0)) {
            return LocalAiMathAndTiling.refineAlphaMask(
                alpha = out,
                width = w,
                height = h,
                expandShrinkPx = dilationPx,
                featherPx = featherPx
            )
        }
        return out
    }

    fun hasNonEmptyMask(mask: FloatArray, threshold: Float = 0.05f): Boolean {
        for (v in mask) {
            if (v >= threshold) return true
        }
        return false
    }

    private fun rasterizeStroke(
        out: FloatArray,
        w: Int,
        h: Int,
        minDim: Float,
        op: MaskOperation.Stroke
    ) {
        if (op.points.isEmpty()) return
        val radiusPx = (op.radiusNormalized * minDim).coerceAtLeast(2f)
        val fillVal = if (op.isEraser) 0f else 1f
        val pts = op.points
        for (i in pts.indices) {
            val pt = pts[i]
            val cx = pt.x.coerceIn(0f, 1f) * w
            val cy = pt.y.coerceIn(0f, 1f) * h
            paintDisc(out, w, h, cx, cy, radiusPx, fillVal)
            if (i > 0) {
                val prev = pts[i - 1]
                val x0 = prev.x.coerceIn(0f, 1f) * w
                val y0 = prev.y.coerceIn(0f, 1f) * h
                val dist = hypot((cx - x0).toDouble(), (cy - y0).toDouble()).toFloat()
                val steps = (dist / max(1f, radiusPx * 0.35f)).roundToInt().coerceIn(1, 96)
                for (s in 1 until steps) {
                    val t = s.toFloat() / steps.toFloat()
                    paintDisc(out, w, h, x0 + (cx - x0) * t, y0 + (cy - y0) * t, radiusPx, fillVal)
                }
            }
        }
    }

    private fun paintDisc(
        mask: FloatArray,
        w: Int,
        h: Int,
        cx: Float,
        cy: Float,
        r: Float,
        value: Float
    ) {
        val rSq = r * r
        val x0 = (cx - r).toInt().coerceIn(0, w - 1)
        val x1 = (cx + r).toInt().coerceIn(0, w - 1)
        val y0 = (cy - r).toInt().coerceIn(0, h - 1)
        val y1 = (cy + r).toInt().coerceIn(0, h - 1)
        for (y in y0..y1) {
            val dy = y - cy
            val dySq = dy * dy
            val rowOff = y * w
            for (x in x0..x1) {
                val dx = x - cx
                if (dx * dx + dySq <= rSq) {
                    mask[rowOff + x] = value
                }
            }
        }
    }

    private fun rasterizeBox(
        out: FloatArray,
        w: Int,
        h: Int,
        op: MaskOperation.Box
    ) {
        val norm = op.rect.normalized()
        if (norm.width <= 0f || norm.height <= 0f) return
        val x0 = (norm.left * w).toInt().coerceIn(0, w - 1)
        val x1 = (norm.right * w).roundToInt().coerceIn(x0, w - 1)
        val y0 = (norm.top * h).toInt().coerceIn(0, h - 1)
        val y1 = (norm.bottom * h).roundToInt().coerceIn(y0, h - 1)
        val fillVal = if (op.isEraser) 0f else 1f
        for (y in y0..y1) {
            val rowOff = y * w
            for (x in x0..x1) {
                out[rowOff + x] = fillVal
            }
        }
    }

    private fun rasterizePolygon(
        out: FloatArray,
        w: Int,
        h: Int,
        op: MaskOperation.Lasso
    ) {
        val pts = op.polygon
        if (pts.size < 3) return
        val n = pts.size
        val px = FloatArray(n) { pts[it].x.coerceIn(0f, 1f) * w }
        val py = FloatArray(n) { pts[it].y.coerceIn(0f, 1f) * h }

        val minY = py.minOrNull()?.toInt()?.coerceIn(0, h - 1) ?: return
        val maxY = py.maxOrNull()?.roundToInt()?.coerceIn(minY, h - 1) ?: return
        val fillVal = if (op.isEraser) 0f else 1f
        val intersections = ArrayList<Float>(16)

        for (y in minY..maxY) {
            val scanY = y + 0.5f
            intersections.clear()
            var j = n - 1
            for (i in 0 until n) {
                val yi = py[i]
                val yj = py[j]
                if ((yi <= scanY && yj > scanY) || (yj <= scanY && yi > scanY)) {
                    val x = px[i] + (scanY - yi) / (yj - yi) * (px[j] - px[i])
                    intersections.add(x)
                }
                j = i
            }
            if (intersections.size >= 2) {
                intersections.sort()
                val rowOff = y * w
                var idx = 0
                while (idx + 1 < intersections.size) {
                    val xStart = intersections[idx].toInt().coerceIn(0, w - 1)
                    val xEnd = intersections[idx + 1].toInt().coerceIn(0, w - 1)
                    for (x in xStart..xEnd) {
                        out[rowOff + x] = fillVal
                    }
                    idx += 2
                }
            }
        }
    }

    private fun mergeRasterMask(
        out: FloatArray,
        w: Int,
        h: Int,
        op: MaskOperation.RasterMask
    ) {
        if (op.width <= 0 || op.height <= 0 || op.alphaSize < op.width * op.height) return
        val scaleX = op.width.toFloat() / w.toFloat()
        val scaleY = op.height.toFloat() / h.toFloat()
        for (y in 0 until h) {
            val sy = (y * scaleY).coerceIn(0f, (op.height - 1).toFloat())
            val y0 = sy.toInt()
            val y1 = min(op.height - 1, y0 + 1)
            val fy = sy - y0
            val rowOff = y * w
            for (x in 0 until w) {
                val sx = (x * scaleX).coerceIn(0f, (op.width - 1).toFloat())
                val x0 = sx.toInt()
                val x1 = min(op.width - 1, x0 + 1)
                val fx = sx - x0

                val a00 = op.alphaAt(y0 * op.width + x0)
                val a10 = op.alphaAt(y0 * op.width + x1)
                val a01 = op.alphaAt(y1 * op.width + x0)
                val a11 = op.alphaAt(y1 * op.width + x1)
                val top = a00 + (a10 - a00) * fx
                val bot = a01 + (a11 - a01) * fx
                val sample = (top + (bot - top) * fy).coerceIn(0f, 1f)
                val binary = if (sample >= 0.45f) sample else 0f

                val idx = rowOff + x
                out[idx] = when (op.combineMode) {
                    RasterCombineMode.REPLACE -> binary
                    RasterCombineMode.UNION -> max(out[idx], binary)
                    RasterCombineMode.SUBTRACT -> (out[idx] * (1f - binary)).coerceIn(0f, 1f)
                }
            }
        }
    }
}
