package com.danielsapps.suite1337.core.documents.scanner

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin 4-corner document quadrilateral detector:
 * downsamples input ARGB pixels -> grayscale -> 3×3 Gaussian blur -> Sobel gradient magnitude ->
 * percentile edge threshold -> largest bright/high-contrast boundary -> extremal 4-corner hull.
 *
 * Falls back cleanly to a `0.07f..0.93f` inset quad when no strong convex document border exists.
 */
object DocumentQuadDetector {

    private const val TARGET_WORK_EDGE = 160
    private const val MIN_AREA_FRACTION = 0.14
    private const val MAX_AREA_FRACTION = 0.985

    fun detectDocumentQuad(argb: IntArray, width: Int, height: Int): DocumentQuad {
        if (width < 16 || height < 16 || argb.size < width * height) {
            return DocumentQuad.defaultInset()
        }

        val scale = min(1.0, TARGET_WORK_EDGE.toDouble() / max(width, height).toDouble())
        val dw = (width * scale).toInt().coerceAtLeast(16)
        val dh = (height * scale).toInt().coerceAtLeast(16)
        val gray = FloatArray(dw * dh)

        // Downsampled luminance (BT.601)
        for (y in 0 until dh) {
            val sy = ((y.toDouble() / (dh - 1)) * (height - 1)).toInt().coerceIn(0, height - 1)
            val srcRow = sy * width
            val dstRow = y * dw
            for (x in 0 until dw) {
                val sx = ((x.toDouble() / (dw - 1)) * (width - 1)).toInt().coerceIn(0, width - 1)
                val px = argb[srcRow + sx]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                gray[dstRow + x] = 0.299f * r + 0.587f * g + 0.114f * b
            }
        }

        // 3×3 Gaussian smoothing to suppress text noise while preserving outer paper edges
        val blur = FloatArray(dw * dh)
        for (y in 1 until dh - 1) {
            for (x in 1 until dw - 1) {
                val idx = y * dw + x
                blur[idx] = (
                    gray[idx - dw - 1] + 2f * gray[idx - dw] + gray[idx - dw + 1] +
                        2f * gray[idx - 1] + 4f * gray[idx] + 2f * gray[idx + 1] +
                        gray[idx + dw - 1] + 2f * gray[idx + dw] + gray[idx + dw + 1]
                    ) / 16f
            }
        }

        // Sobel gradient magnitude
        val mag = FloatArray(dw * dh)
        val hist = IntArray(256)
        var nonZero = 0
        for (y in 1 until dh - 1) {
            for (x in 1 until dw - 1) {
                val idx = y * dw + x
                val gx = -blur[idx - dw - 1] + blur[idx - dw + 1] -
                    2f * blur[idx - 1] + 2f * blur[idx + 1] -
                    blur[idx + dw - 1] + blur[idx + dw + 1]
                val gy = -blur[idx - dw - 1] - 2f * blur[idx - dw] - blur[idx - dw + 1] +
                    blur[idx + dw - 1] + 2f * blur[idx + dw] + blur[idx + dw + 1]
                val g = sqrt(gx * gx + gy * gy)
                mag[idx] = g
                val bin = (g * 0.5f).toInt().coerceIn(0, 255)
                hist[bin]++
                nonZero++
            }
        }
        if (nonZero == 0) return DocumentQuad.defaultInset()

        // Percentile threshold (top 12% edges)
        val targetCount = (nonZero * 0.88).toInt()
        var acc = 0
        var threshBin = 32
        for (b in 0..255) {
            acc += hist[b]
            if (acc >= targetCount) {
                threshBin = b
                break
            }
        }
        val edgeThreshold = max(32f, threshBin * 2f)

        // Attempt 1: Bright paper region flood/mask (handles high-contrast desk vs white sheet cleanly)
        detectByBrightMaskQuad(blur, dw, dh)?.let { return it }

        // Attempt 2: Extremal edge points along diagonal projections
        val strongEdges = ArrayList<Point2D>()
        for (y in 2 until dh - 2) {
            val row = y * dw
            for (x in 2 until dw - 2) {
                if (mag[row + x] >= edgeThreshold) {
                    strongEdges.add(Point2D(x.toFloat(), y.toFloat()))
                }
            }
        }
        if (strongEdges.size < 20) return DocumentQuad.defaultInset()

        val rawHullQuad = approximateQuadFromPoints(strongEdges, dw, dh)
        return rawHullQuad ?: DocumentQuad.defaultInset()
    }

    private fun detectByBrightMaskQuad(gray: FloatArray, w: Int, h: Int): DocumentQuad? {
        // Compute Otsu threshold to separate foreground light page from darker background
        val hist = IntArray(256)
        val total = w * h
        for (v in gray) hist[v.toInt().coerceIn(0, 255)]++
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * hist[i].toDouble()

        var sumB = 0.0
        var wB = 0.0
        var maxVar = 0.0
        var threshold = 140
        for (i in 0..255) {
            wB += hist[i]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += i * hist[i].toDouble()
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) {
                maxVar = between
                threshold = i
            }
        }
        // Only trust bright mask if there is meaningful bimodal contrast
        if (maxVar < 400.0 * total.toDouble() * total.toDouble() * 0.01) return null

        val mask = BooleanArray(total) { gray[it] >= threshold }
        val visited = BooleanArray(total)
        var bestComponent: List<Point2D>? = null
        val queue = IntArray(total)

        for (start in 0 until total) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            val borderPts = ArrayList<Point2D>()
            var size = 0

            while (head < tail) {
                val idx = queue[head++]
                val x = idx % w
                val y = idx / w
                size++
                val isBorder = x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                    !mask[idx - 1] || !mask[idx + 1] || !mask[idx - w] || !mask[idx + w]
                if (isBorder) borderPts.add(Point2D(x.toFloat(), y.toFloat()))

                if (x > 0 && mask[idx - 1] && !visited[idx - 1]) {
                    visited[idx - 1] = true; queue[tail++] = idx - 1
                }
                if (x < w - 1 && mask[idx + 1] && !visited[idx + 1]) {
                    visited[idx + 1] = true; queue[tail++] = idx + 1
                }
                if (y > 0 && mask[idx - w] && !visited[idx - w]) {
                    visited[idx - w] = true; queue[tail++] = idx - w
                }
                if (y < h - 1 && mask[idx + w] && !visited[idx + w]) {
                    visited[idx + w] = true; queue[tail++] = idx + w
                }
            }

            val frac = size.toDouble() / total.toDouble()
            if (frac in MIN_AREA_FRACTION..MAX_AREA_FRACTION && borderPts.size >= 16) {
                if (bestComponent == null || size > bestComponent.size) {
                    // Track largest component by border density/size
                    bestComponent = borderPts
                }
            }
        }
        val pts = bestComponent ?: return null
        return approximateQuadFromPoints(pts, w, h)
    }

    private fun approximateQuadFromPoints(points: List<Point2D>, w: Int, h: Int): DocumentQuad? {
        if (points.size < 4) return null
        // Pick extremal corners by (x+y) and (y-x), which robustly recover rotated/trapezoidal pages
        val tl = points.minBy { it.x + it.y }
        val br = points.maxBy { it.x + it.y }
        val tr = points.minBy { it.y - it.x }
        val bl = points.maxBy { it.y - it.x }

        val ordered = DocumentHomographyMath.orderCornersClockwise(listOf(tl, tr, br, bl))
        if (!ordered.isConvex()) return null

        val norm = DocumentQuad(
            topLeft = Point2D((ordered.topLeft.x / (w - 1f)).coerceIn(0f, 1f), (ordered.topLeft.y / (h - 1f)).coerceIn(0f, 1f)),
            topRight = Point2D((ordered.topRight.x / (w - 1f)).coerceIn(0f, 1f), (ordered.topRight.y / (h - 1f)).coerceIn(0f, 1f)),
            bottomRight = Point2D((ordered.bottomRight.x / (w - 1f)).coerceIn(0f, 1f), (ordered.bottomRight.y / (h - 1f)).coerceIn(0f, 1f)),
            bottomLeft = Point2D((ordered.bottomLeft.x / (w - 1f)).coerceIn(0f, 1f), (ordered.bottomLeft.y / (h - 1f)).coerceIn(0f, 1f))
        )

        val area = norm.area()
        if (area < MIN_AREA_FRACTION || area > MAX_AREA_FRACTION) return null

        // Reject degenerate collapsed edges
        val minEdge = min(
            min(dist(norm.topLeft, norm.topRight), dist(norm.topRight, norm.bottomRight)),
            min(dist(norm.bottomRight, norm.bottomLeft), dist(norm.bottomLeft, norm.topLeft))
        )
        if (minEdge < 0.15 || abs(area) <= 1e-4) return null
        return norm
    }

    private fun dist(a: Point2D, b: Point2D): Double =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())
}
