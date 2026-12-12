package com.danielsapps.suite1337.core.documents.scanner

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin 2D coordinate used by document corner detection and perspective homography deskew.
 */
data class Point2D(
    val x: Float,
    val y: Float
)

/**
 * Ordered document quadrilateral: [topLeft], [topRight], [bottomRight], [bottomLeft].
 * Coordinates are either normalized `[0f..1f]` or absolute pixel coordinates depending on caller.
 */
data class DocumentQuad(
    val topLeft: Point2D,
    val topRight: Point2D,
    val bottomRight: Point2D,
    val bottomLeft: Point2D
) {
    fun asList(): List<Point2D> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun toPixelQuad(width: Int, height: Int): DocumentQuad {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        return DocumentQuad(
            topLeft = Point2D(topLeft.x.coerceIn(0f, 1f) * (w - 1f), topLeft.y.coerceIn(0f, 1f) * (h - 1f)),
            topRight = Point2D(topRight.x.coerceIn(0f, 1f) * (w - 1f), topRight.y.coerceIn(0f, 1f) * (h - 1f)),
            bottomRight = Point2D(bottomRight.x.coerceIn(0f, 1f) * (w - 1f), bottomRight.y.coerceIn(0f, 1f) * (h - 1f)),
            bottomLeft = Point2D(bottomLeft.x.coerceIn(0f, 1f) * (w - 1f), bottomLeft.y.coerceIn(0f, 1f) * (h - 1f))
        )
    }

    fun area(): Double {
        val pts = asList()
        var sum = 0.0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            sum += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return abs(sum) * 0.5
    }

    fun isConvex(): Boolean {
        val pts = asList()
        var sign = 0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val cross = (b.x - a.x).toDouble() * (c.y - b.y).toDouble() -
                (b.y - a.y).toDouble() * (c.x - b.x).toDouble()
            if (abs(cross) > 1e-6) {
                val cur = if (cross > 0) 1 else -1
                if (sign == 0) sign = cur else if (sign != cur) return false
            }
        }
        return sign != 0
    }

    fun rotated90ClockwiseNormalized(): DocumentQuad = DocumentQuad(
        topLeft = Point2D(1f - bottomLeft.y, bottomLeft.x),
        topRight = Point2D(1f - topLeft.y, topLeft.x),
        bottomRight = Point2D(1f - topRight.y, topRight.x),
        bottomLeft = Point2D(1f - bottomRight.y, bottomRight.x)
    )

    companion object {
        fun fullPage(): DocumentQuad = DocumentQuad(
            topLeft = Point2D(0f, 0f),
            topRight = Point2D(1f, 0f),
            bottomRight = Point2D(1f, 1f),
            bottomLeft = Point2D(0f, 1f)
        )

        fun defaultInset(margin: Float = 0.07f): DocumentQuad {
            val m = margin.coerceIn(0f, 0.3f)
            return DocumentQuad(
                topLeft = Point2D(m, m),
                topRight = Point2D(1f - m, m),
                bottomRight = Point2D(1f - m, 1f - m),
                bottomLeft = Point2D(m, 1f - m)
            )
        }
    }
}

/**
 * Pure-Kotlin projective homography solver & bilinear perspective warp for document deskewing.
 *
 * Uses exact 8×8 Gaussian elimination with partial pivoting to solve the `3×3` matrix `H`
 * (`h[8] = 1.0`) mapping destination rectangle coordinates `(u, v)` into source image coordinates
 * `(x, y)` so backward warping produces hole-free, razor-sharp rectified pages.
 */
object DocumentHomographyMath {

    /**
     * Orders any 4 points clockwise as `[topLeft, topRight, bottomRight, bottomLeft]`.
     */
    fun orderCornersClockwise(points: List<Point2D>): DocumentQuad {
        require(points.size == 4) { "Expected exactly 4 corners, got ${points.size}." }
        val tl = points.minBy { it.x + it.y }
        val br = points.maxBy { it.x + it.y }
        val remaining = points.toMutableList().apply {
            val tlIdx = indexOfFirst { it === tl }.takeIf { it >= 0 } ?: 0
            removeAt(tlIdx)
            val brIdx = indexOfFirst { it === br }.takeIf { it >= 0 } ?: 0
            removeAt(brIdx)
        }
        val a = remaining[0]
        val b = remaining[1]
        // topRight minimizes (y - x), bottomLeft maximizes (y - x)
        val tr: Point2D
        val bl: Point2D
        if ((a.y - a.x) <= (b.y - b.x)) {
            tr = a
            bl = b
        } else {
            tr = b
            bl = a
        }
        return DocumentQuad(topLeft = tl, topRight = tr, bottomRight = br, bottomLeft = bl)
    }

    /**
     * Estimates rectified output dimensions preserving the physical edge lengths of [normalizedQuad].
     */
    fun estimateOutputDimensions(
        normalizedQuad: DocumentQuad,
        srcWidth: Int,
        srcHeight: Int,
        maxEdgePx: Int = 2200
    ): Pair<Int, Int> {
        val px = normalizedQuad.toPixelQuad(srcWidth, srcHeight)
        val topW = hypot((px.topRight.x - px.topLeft.x).toDouble(), (px.topRight.y - px.topLeft.y).toDouble())
        val botW = hypot((px.bottomRight.x - px.bottomLeft.x).toDouble(), (px.bottomRight.y - px.bottomLeft.y).toDouble())
        val leftH = hypot((px.bottomLeft.x - px.topLeft.x).toDouble(), (px.bottomLeft.y - px.topLeft.y).toDouble())
        val rightH = hypot((px.bottomRight.x - px.topRight.x).toDouble(), (px.bottomRight.y - px.topRight.y).toDouble())
        var outW = max(topW, botW).roundToInt().coerceAtLeast(16)
        var outH = max(leftH, rightH).roundToInt().coerceAtLeast(16)
        val largest = max(outW, outH)
        if (largest > maxEdgePx) {
            val scale = maxEdgePx.toDouble() / largest.toDouble()
            outW = (outW * scale).roundToInt().coerceAtLeast(16)
            outH = (outH * scale).roundToInt().coerceAtLeast(16)
        }
        return outW to outH
    }

    /**
     * Computes a row-major `3×3` homography matrix `H` (`DoubleArray(9)`, `h[8] = 1.0`) mapping
     * destination corners `(0,0), (dstWidth-1, 0), (dstWidth-1, dstHeight-1), (0, dstHeight-1)`
     * to [srcQuadPixels].
     */
    fun computeHomographyDstToSrc(
        srcQuadPixels: DocumentQuad,
        dstWidth: Int,
        dstHeight: Int
    ): DoubleArray {
        val w = (dstWidth - 1).coerceAtLeast(1).toDouble()
        val h = (dstHeight - 1).coerceAtLeast(1).toDouble()
        val dstPts = arrayOf(
            0.0 to 0.0,
            w to 0.0,
            w to h,
            0.0 to h
        )
        val srcPts = srcQuadPixels.asList().map { it.x.toDouble() to it.y.toDouble() }
        return solveHomography(dstPts, srcPts)
    }

    /**
     * Applies row-major `3×3` homography [h] to a single point `(x, y)`.
     */
    fun projectPoint(h: DoubleArray, x: Double, y: Double): Pair<Double, Double> {
        val denom = h[6] * x + h[7] * y + h[8]
        val safeDenom = if (abs(denom) < 1e-12) 1e-12 else denom
        val px = (h[0] * x + h[1] * y + h[2]) / safeDenom
        val py = (h[3] * x + h[4] * y + h[5]) / safeDenom
        return px to py
    }

    /**
     * Backward-warps [srcPixels] into a rectified `[dstWidth × dstHeight]` ARGB pixel array using
     * bilinear interpolation.
     */
    fun warpPerspectiveArgb(
        srcPixels: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
        homography: DoubleArray
    ): IntArray {
        val out = IntArray(dstWidth * dstHeight)
        if (srcWidth <= 0 || srcHeight <= 0 || srcPixels.size < srcWidth * srcHeight) {
            return out
        }
        val h0 = homography[0]; val h1 = homography[1]; val h2 = homography[2]
        val h3 = homography[3]; val h4 = homography[4]; val h5 = homography[5]
        val h6 = homography[6]; val h7 = homography[7]; val h8 = homography[8]
        val maxSrcX = srcWidth - 1
        val maxSrcY = srcHeight - 1

        for (v in 0 until dstHeight) {
            val rowOffset = v * dstWidth
            val h1v2 = h1 * v + h2
            val h4v5 = h4 * v + h5
            val h7v8 = h7 * v + h8
            for (u in 0 until dstWidth) {
                val denom = h6 * u + h7v8
                val invD = if (abs(denom) < 1e-12) 0.0 else 1.0 / denom
                val sx = (h0 * u + h1v2) * invD
                val sy = (h3 * u + h4v5) * invD

                val clampedX = sx.coerceIn(0.0, maxSrcX.toDouble())
                val clampedY = sy.coerceIn(0.0, maxSrcY.toDouble())
                val x0 = clampedX.toInt()
                val y0 = clampedY.toInt()
                val x1 = min(x0 + 1, maxSrcX)
                val y1 = min(y0 + 1, maxSrcY)
                val fx = clampedX - x0
                val fy = clampedY - y0

                val p00 = srcPixels[y0 * srcWidth + x0]
                val p10 = srcPixels[y0 * srcWidth + x1]
                val p01 = srcPixels[y1 * srcWidth + x0]
                val p11 = srcPixels[y1 * srcWidth + x1]

                val w00 = (1.0 - fx) * (1.0 - fy)
                val w10 = fx * (1.0 - fy)
                val w01 = (1.0 - fx) * fy
                val w11 = fx * fy

                val r = (((p00 ushr 16) and 0xFF) * w00 +
                    ((p10 ushr 16) and 0xFF) * w10 +
                    ((p01 ushr 16) and 0xFF) * w01 +
                    ((p11 ushr 16) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
                val g = (((p00 ushr 8) and 0xFF) * w00 +
                    ((p10 ushr 8) and 0xFF) * w10 +
                    ((p01 ushr 8) and 0xFF) * w01 +
                    ((p11 ushr 8) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
                val b = ((p00 and 0xFF) * w00 +
                    (p10 and 0xFF) * w10 +
                    (p01 and 0xFF) * w01 +
                    (p11 and 0xFF) * w11).roundToInt().coerceIn(0, 255)

                out[rowOffset + u] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    /**
     * Solves `H * [fromPts[i], 1]^T ~ [toPts[i], 1]^T` for 4 point correspondences via Gaussian
     * elimination with partial pivoting. Returns identity matrix if the quad is degenerate.
     */
    internal fun solveHomography(
        fromPts: Array<Pair<Double, Double>>,
        toPts: List<Pair<Double, Double>>
    ): DoubleArray {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val (u, v) = fromPts[i]
            val (x, y) = toPts[i]
            val r0 = i * 2
            a[r0][0] = u; a[r0][1] = v; a[r0][2] = 1.0
            a[r0][6] = -x * u; a[r0][7] = -x * v; a[r0][8] = x

            val r1 = r0 + 1
            a[r1][3] = u; a[r1][4] = v; a[r1][5] = 1.0
            a[r1][6] = -y * u; a[r1][7] = -y * v; a[r1][8] = y
        }

        for (col in 0 until 8) {
            var pivot = col
            var bestVal = abs(a[col][col])
            for (row in col + 1 until 8) {
                val cand = abs(a[row][col])
                if (cand > bestVal) {
                    bestVal = cand
                    pivot = row
                }
            }
            if (bestVal < 1e-12) {
                return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            }
            if (pivot != col) {
                val tmp = a[col]
                a[col] = a[pivot]
                a[pivot] = tmp
            }
            val diag = a[col][col]
            for (j in col..8) a[col][j] /= diag
            for (row in 0 until 8) {
                if (row == col) continue
                val factor = a[row][col]
                if (factor == 0.0) continue
                for (j in col..8) {
                    a[row][j] -= factor * a[col][j]
                }
            }
        }

        return doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0
        )
    }
}
