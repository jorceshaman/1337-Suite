package com.danielsapps.suite1337.core.camera.burst

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class BackgroundFeature(
    val x: Float,
    val y: Float,
    val response: Float,
    val descriptor: FloatArray // illumination-normalized 9x9 patch (81 floats)
)

/**
 * Result of matching background features between Frame A and Frame B.
 * [homographyAToB] maps a point in Frame A `(xA, yA)` into Frame B `(xB, yB)` for inverse warping.
 */
data class HomographyResult(
    val homographyAToB: DoubleArray,
    val inlierCount: Int,
    val matchCount: Int,
    val reprojectionErrorPx: Double,
    val usedSimilarityFallback: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HomographyResult) return false
        return inlierCount == other.inlierCount &&
            matchCount == other.matchCount &&
            reprojectionErrorPx == other.reprojectionErrorPx &&
            usedSimilarityFallback == other.usedSimilarityFallback &&
            homographyAToB.contentEquals(other.homographyAToB)
    }

    override fun hashCode(): Int {
        var result = homographyAToB.contentHashCode()
        result = 31 * result + inlierCount
        result = 31 * result + matchCount
        result = 31 * result + reprojectionErrorPx.hashCode()
        result = 31 * result + usedSimilarityFallback.hashCode()
        return result
    }
}

data class AddMeCompositeResult(
    val composite: PlanarRgbFrame,
    val addedMask: FloatArray,
    val homographyAToB: DoubleArray,
    val inlierCount: Int,
    val reprojectionErrorPx: Double,
    val shadowPixelCount: Int
)

/**
 * Pure-JVM Guided Dual-Exposure `"Add Me"` Group Photo Compositor:
 * - Background corner extraction & illumination-normalized patch descriptors (masked out of subjects)
 * - Mutual nearest-neighbor matching + RANSAC 8-DOF normalized DLT Homography (with 4-DOF similarity fallback)
 * - Live viewfinder alignment ring telemetry (`dxNorm`, `dyNorm`, `rotationDeg`, `isAligned`)
 * - Non-mutating warp of Frame B onto Frame A, ground-plane contact-shadow preservation, and
 *   multi-band Laplacian + iterative Jacobi Poisson seam feathering
 */
object AddMeCompositor {

    val IDENTITY_H = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    fun extractBackgroundFeatures(
        luma: FloatArray,
        width: Int,
        height: Int,
        subjectAlphaMask: FloatArray,
        maxFeatures: Int = 96
    ): List<BackgroundFeature> {
        val margin = 5
        if (width < 20 || height < 20) return emptyList()

        val gridCols = min(12, max(4, width / 18))
        val gridRows = min(10, max(4, height / 18))
        val cellW = (width - 2 * margin).toFloat() / gridCols
        val cellH = (height - 2 * margin).toFloat() / gridRows
        val bestPerCell = ArrayList<BackgroundFeature>(gridCols * gridRows)

        for (gr in 0 until gridRows) {
            val yStart = (margin + gr * cellH).toInt().coerceAtLeast(margin)
            val yEnd = (margin + (gr + 1) * cellH).toInt().coerceAtMost(height - margin)
            for (gc in 0 until gridCols) {
                val xStart = (margin + gc * cellW).toInt().coerceAtLeast(margin)
                val xEnd = (margin + (gc + 1) * cellW).toInt().coerceAtMost(width - margin)
                var bestResp = 0.002f
                var bestX = -1
                var bestY = -1
                for (y in yStart until yEnd) {
                    val rowOff = y * width
                    for (x in xStart until xEnd) {
                        val maskVal = if (rowOff + x < subjectAlphaMask.size) subjectAlphaMask[rowOff + x] else 0f
                        if (maskVal >= 0.25f) continue
                        val resp = shiTomasiResponse(luma, width, x, y)
                        if (resp > bestResp) {
                            bestResp = resp
                            bestX = x
                            bestY = y
                        }
                    }
                }
                if (bestX >= 0 && bestY >= 0) {
                    val desc = extractNormalizedPatch9x9(luma, width, bestX, bestY)
                    if (desc != null) {
                        bestPerCell.add(BackgroundFeature(bestX.toFloat(), bestY.toFloat(), bestResp, desc))
                    }
                }
            }
        }
        return bestPerCell.sortedByDescending { it.response }.take(maxFeatures)
    }

    fun estimateBackgroundHomography(
        featuresA: List<BackgroundFeature>,
        featuresB: List<BackgroundFeature>,
        width: Int,
        height: Int
    ): HomographyResult {
        if (featuresA.size < 2 || featuresB.size < 2) {
            return HomographyResult(IDENTITY_H.copyOf(), 0, 0, 0.0, usedSimilarityFallback = true)
        }

        val matches = mutualRatioMatches(featuresA, featuresB, maxRatio = 0.85f)
        if (matches.size < 2) {
            return HomographyResult(IDENTITY_H.copyOf(), 0, matches.size, 0.0, usedSimilarityFallback = true)
        }

        val tolSq = max(2.25, (min(width, height) * 0.012).let { it * it })
        if (matches.size < 6) {
            val sim = solveBestSimilarityRansac(matches, tolSq)
            return sim
        }

        // Deterministic RANSAC over 4-match tuples distributed across matches
        val mCount = matches.size
        var bestInliers = ArrayList<Pair<BackgroundFeature, BackgroundFeature>>()
        var bestH = IDENTITY_H.copyOf()
        var bestErr = Double.MAX_VALUE
        val iterations = min(90, max(24, mCount * 3))
        var seed = 0x51F72A91L

        fun nextIdx(bound: Int): Int {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return ((seed ushr 33) % bound.toLong()).toInt().coerceIn(0, bound - 1)
        }

        for (iter in 0 until iterations) {
            val picks = HashSet<Int>(4)
            var tries = 0
            while (picks.size < 4 && tries < 24) {
                picks.add(nextIdx(mCount))
                tries++
            }
            if (picks.size < 4) break
            val subset = picks.map { idx -> matches[idx] }
            val h = solveNormalizedDltHomography(subset) ?: continue
            val (inliers, rms) = evaluateHomographyInliers(matches, h, tolSq)
            if (inliers.size > bestInliers.size || (inliers.size == bestInliers.size && rms < bestErr)) {
                bestInliers = inliers
                bestH = h
                bestErr = rms
            }
        }

        if (bestInliers.size >= 4) {
            val refit = solveNormalizedDltHomography(bestInliers)
            if (refit != null) {
                val (ri, rms) = evaluateHomographyInliers(matches, refit, tolSq)
                if (ri.size >= bestInliers.size - 1) {
                    return HomographyResult(refit, ri.size, mCount, rms, usedSimilarityFallback = false)
                }
            }
            return HomographyResult(bestH, bestInliers.size, mCount, bestErr, usedSimilarityFallback = false)
        }
        return solveBestSimilarityRansac(matches, tolSq)
    }

    /**
     * Fast live viewfinder alignment telemetry comparing downsampled `160x120` preview frame
     * against Frame A's masked background.
     */
    fun computeLiveAlignmentTelemetry(
        refLumaSmall: FloatArray,
        refMaskSmall: FloatArray,
        liveLumaSmall: FloatArray,
        smallW: Int,
        smallH: Int
    ): AddMeAlignmentTelemetry {
        if (smallW < 24 || smallH < 24 || liveLumaSmall.size < smallW * smallH) {
            return AddMeAlignmentTelemetry()
        }
        val maxShiftX = max(8, smallW / 10)
        val maxShiftY = max(6, smallH / 10)
        var bestDx = 0
        var bestDy = 0
        var bestSad = Float.MAX_VALUE
        var worstSad = 0f

        var dy = -maxShiftY
        while (dy <= maxShiftY) {
            var dx = -maxShiftX
            while (dx <= maxShiftX) {
                var sad = 0f
                var cnt = 0
                var y = maxShiftY
                while (y < smallH - maxShiftY) {
                    val row = y * smallW
                    val ly = y + dy
                    val lRow = ly * smallW
                    var x = maxShiftX
                    while (x < smallW - maxShiftX) {
                        if (refMaskSmall[row + x] < 0.25f) {
                            sad += abs(liveLumaSmall[lRow + x + dx] - refLumaSmall[row + x])
                            cnt++
                        }
                        x += 4
                    }
                    y += 4
                }
                if (cnt > 8) {
                    val meanSad = sad / cnt
                    if (meanSad < bestSad) {
                        bestSad = meanSad
                        bestDx = dx
                        bestDy = dy
                    }
                    if (meanSad > worstSad) worstSad = meanSad
                }
                dx += 2
            }
            dy += 2
        }

        // Refine at +/-1 px around coarse best
        var refDx = bestDx
        var refDy = bestDy
        for (oy in -1..1) {
            for (ox in -1..1) {
                val tx = bestDx + ox
                val ty = bestDy + oy
                var sad = 0f
                var cnt = 0
                var y = maxShiftY
                while (y < smallH - maxShiftY) {
                    val row = y * smallW
                    val ly = (y + ty).coerceIn(0, smallH - 1)
                    val lRow = ly * smallW
                    var x = maxShiftX
                    while (x < smallW - maxShiftX) {
                        if (refMaskSmall[row + x] < 0.25f) {
                            val lx = (x + tx).coerceIn(0, smallW - 1)
                            sad += abs(liveLumaSmall[lRow + lx] - refLumaSmall[row + x])
                            cnt++
                        }
                        x += 3
                    }
                    y += 3
                }
                if (cnt > 8 && sad / cnt < bestSad) {
                    bestSad = sad / cnt
                    refDx = tx
                    refDy = ty
                }
            }
        }

        val dxNorm = (refDx.toFloat() / smallW.toFloat()).coerceIn(-1f, 1f)
        val dyNorm = (refDy.toFloat() / smallH.toFloat()).coerceIn(-1f, 1f)
        val score = (1f - (bestSad / max(0.08f, worstSad)).coerceIn(0f, 1f)).coerceIn(0f, 1f)
        val dist = hypot(dxNorm.toDouble(), dyNorm.toDouble()).toFloat()
        val aligned = dist < 0.032f && score > 0.55f
        return AddMeAlignmentTelemetry(
            dxNorm = dxNorm,
            dyNorm = dyNorm,
            rotationDeg = 0f,
            scaleRatio = 1f,
            alignmentScore = score,
            isAligned = aligned
        )
    }

    /**
     * Composites the newly added subject (and their ground contact shadow) from Frame B onto
     * Frame A **without mutating** [frameA], [maskA], [frameB], or [maskB].
     *
     * If [homographyBToA] is provided (`(xB, yB) -> (xA, yA)`), it is inverted for inverse warping;
     * otherwise background features are matched automatically.
     */
    fun compositeAddMe(
        frameA: PlanarRgbFrame,
        maskA: FloatArray,
        frameB: PlanarRgbFrame,
        maskB: FloatArray,
        homographyBToA: DoubleArray? = null,
        featherRadiusPx: Int = 10
    ): AddMeCompositeResult {
        val w = frameA.width
        val h = frameA.height
        val n = w * h
        require(frameB.width == w && frameB.height == h) { "Frame A and Frame B dimensions must match." }
        require(maskA.size == n && maskB.size == n) { "Subject masks must match frame dimensions." }

        val hAToB: DoubleArray
        val inlierCount: Int
        val reprojErr: Double
        if (homographyBToA != null && homographyBToA.size == 9) {
            hAToB = invertHomography3x3(homographyBToA) ?: IDENTITY_H.copyOf()
            inlierCount = -1
            reprojErr = 0.0
        } else {
            val lumaA = frameA.extractLumaOrGreen()
            val lumaB = frameB.extractLumaOrGreen()
            val featsA = extractBackgroundFeatures(lumaA, w, h, maskA)
            val featsB = extractBackgroundFeatures(lumaB, w, h, maskB)
            val res = estimateBackgroundHomography(featsA, featsB, w, h)
            hAToB = res.homographyAToB
            inlierCount = res.inlierCount
            reprojErr = res.reprojectionErrorPx
        }

        // Inverse-warp Frame B and maskB onto Frame A's pixel grid
        val warR = FloatArray(n)
        val warG = FloatArray(n)
        val warB = FloatArray(n)
        val warMaskB = FloatArray(n)
        val inBoundsB = BooleanArray(n)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val (bx, by) = projectPoint(hAToB, x.toDouble(), y.toDouble())
                val idx = rowOff + x
                if (bx in 0.0..(w - 1).toDouble() && by in 0.0..(h - 1).toDouble()) {
                    val bxf = bx.toFloat()
                    val byf = by.toFloat()
                    warR[idx] = TilePyramidAligner.sampleBilinear(frameB.r, w, h, bxf, byf)
                    warG[idx] = TilePyramidAligner.sampleBilinear(frameB.g, w, h, bxf, byf)
                    warB[idx] = TilePyramidAligner.sampleBilinear(frameB.b, w, h, bxf, byf)
                    warMaskB[idx] = TilePyramidAligner.sampleBilinear(maskB, w, h, bxf, byf).coerceIn(0f, 1f)
                    inBoundsB[idx] = true
                }
            }
        }

        // Exposure/WB gain matching across mutually unmasked background pixels
        val (gainR, gainG, gainB) = estimateBackgroundGain(frameA, maskA, warR, warG, warB, warMaskB, inBoundsB)
        for (i in 0 until n) {
            if (inBoundsB[i]) {
                warR[i] = (warR[i] * gainR).coerceIn(0f, 1f)
                warG[i] = (warG[i] * gainG).coerceIn(0f, 1f)
                warB[i] = (warB[i] * gainB).coerceIn(0f, 1f)
            }
        }

        // Protect original group members in Frame A by dilating maskA before subtracting from warpedMaskB
        val protectedA = dilateMask(maskA, w, h, radius = 3)
        val rawAddedAlpha = FloatArray(n) { i ->
            if (!inBoundsB[i]) 0f else (warMaskB[i] * (1f - protectedA[i])).coerceIn(0f, 1f)
        }

        // Preserve neutral ground-plane contact shadows around the bottom of the added subject
        val (shadowMask, shadowCount) = computeContactShadowMask(frameA, maskA, warR, warG, warB, rawAddedAlpha, inBoundsB, w, h)
        val combinedAlpha = FloatArray(n) { i -> max(rawAddedAlpha[i], shadowMask[i]).coerceIn(0f, 1f) }
        val featheredAlpha = boxBlurFloat(combinedAlpha, w, h, radius = featherRadiusPx.coerceIn(2, 20))

        // 2-level multi-band Laplacian blend for crisp interior + seamless low-frequency lighting
        val outR = multiBandBlendChannel(frameA.r, warR, featheredAlpha, w, h)
        val outG = multiBandBlendChannel(frameA.g, warG, featheredAlpha, w, h)
        val outB = multiBandBlendChannel(frameA.b, warB, featheredAlpha, w, h)

        // Local Jacobi Poisson gradient relaxation inside the seam band (0.03 < alpha < 0.97)
        poissonRelaxSeamBand(outR, frameA.r, warR, featheredAlpha, w, h, iterations = 6)
        poissonRelaxSeamBand(outG, frameA.g, warG, featheredAlpha, w, h, iterations = 6)
        poissonRelaxSeamBand(outB, frameA.b, warB, featheredAlpha, w, h, iterations = 6)

        return AddMeCompositeResult(
            composite = PlanarRgbFrame(w, h, outR, outG, outB, timestampNs = frameA.timestampNs),
            addedMask = featheredAlpha,
            homographyAToB = hAToB,
            inlierCount = inlierCount,
            reprojectionErrorPx = reprojErr,
            shadowPixelCount = shadowCount
        )
    }

    fun projectPoint(h: DoubleArray, x: Double, y: Double): Pair<Double, Double> {
        val denom = h[6] * x + h[7] * y + h[8]
        if (abs(denom) < 1e-10) return x to y
        return (h[0] * x + h[1] * y + h[2]) / denom to (h[3] * x + h[4] * y + h[5]) / denom
    }

    fun invertHomography3x3(m: DoubleArray): DoubleArray? {
        if (m.size != 9) return null
        val c00 = m[4] * m[8] - m[5] * m[7]
        val c01 = -(m[3] * m[8] - m[5] * m[6])
        val c02 = m[3] * m[7] - m[4] * m[6]
        val det = m[0] * c00 + m[1] * c01 + m[2] * c02
        if (abs(det) < 1e-12) return null
        val inv = 1.0 / det
        val res = doubleArrayOf(
            c00 * inv, -(m[1] * m[8] - m[2] * m[7]) * inv, (m[1] * m[5] - m[2] * m[4]) * inv,
            c01 * inv, (m[0] * m[8] - m[2] * m[6]) * inv, -(m[0] * m[5] - m[2] * m[3]) * inv,
            c02 * inv, -(m[0] * m[7] - m[1] * m[6]) * inv, (m[0] * m[4] - m[1] * m[3]) * inv
        )
        val norm = if (abs(res[8]) > 1e-8) res[8] else 1.0
        return DoubleArray(9) { i -> res[i] / norm }
    }

    private fun estimateBackgroundGain(
        frameA: PlanarRgbFrame,
        maskA: FloatArray,
        warR: FloatArray,
        warG: FloatArray,
        warB: FloatArray,
        warMaskB: FloatArray,
        inBoundsB: BooleanArray
    ): Triple<Float, Float, Float> {
        var sAR = 0.0; var sAG = 0.0; var sAB = 0.0
        var sBR = 0.0; var sBG = 0.0; var sBB = 0.0
        var cnt = 0
        for (i in maskA.indices) {
            if (inBoundsB[i] && maskA[i] < 0.15f && warMaskB[i] < 0.15f) {
                sAR += frameA.r[i]; sAG += frameA.g[i]; sAB += frameA.b[i]
                sBR += warR[i]; sBG += warG[i]; sBB += warB[i]
                cnt++
            }
        }
        if (cnt < 32) return Triple(1f, 1f, 1f)
        val gR = (sAR / max(1e-3, sBR)).toFloat().coerceIn(0.70f, 1.40f)
        val gG = (sAG / max(1e-3, sBG)).toFloat().coerceIn(0.70f, 1.40f)
        val gB = (sAB / max(1e-3, sBB)).toFloat().coerceIn(0.70f, 1.40f)
        return Triple(gR, gG, gB)
    }

    private fun computeContactShadowMask(
        frameA: PlanarRgbFrame,
        maskA: FloatArray,
        warR: FloatArray,
        warG: FloatArray,
        warB: FloatArray,
        addedAlpha: FloatArray,
        inBoundsB: BooleanArray,
        w: Int,
        h: Int
    ): Pair<FloatArray, Int> {
        val out = FloatArray(w * h)
        var minX = w; var maxX = -1; var minY = h; var maxY = -1
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                if (addedAlpha[rowOff + x] > 0.35f) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX <= minX || maxY <= minY) return out to 0
        val subH = maxY - minY
        val subW = maxX - minX
        val zoneTop = (maxY - (subH * 0.22f).toInt()).coerceAtLeast(0)
        val zoneBottom = (maxY + (subH * 0.22f).toInt() + 4).coerceAtMost(h - 1)
        val zoneLeft = (minX - (subW * 0.25f).toInt() - 4).coerceAtLeast(0)
        val zoneRight = (maxX + (subW * 0.25f).toInt() + 4).coerceAtMost(w - 1)

        var shadowPixels = 0
        for (y in zoneTop..zoneBottom) {
            val rowOff = y * w
            for (x in zoneLeft..zoneRight) {
                val i = rowOff + x
                if (!inBoundsB[i] || maskA[i] >= 0.15f || addedAlpha[i] >= 0.50f) continue
                val lumA = max(0.02f, 0.2126f * frameA.r[i] + 0.7152f * frameA.g[i] + 0.0722f * frameA.b[i])
                val lumB = 0.2126f * warR[i] + 0.7152f * warG[i] + 0.0722f * warB[i]
                val ratio = lumB / lumA
                if (ratio in 0.32f..0.93f) {
                    val chromaShift = abs((warR[i] - warG[i]) - (frameA.r[i] - frameA.g[i])) +
                        abs((warB[i] - warG[i]) - (frameA.b[i] - frameA.g[i]))
                    if (chromaShift < 0.14f) {
                        val strength = ((0.93f - ratio) / 0.45f).coerceIn(0f, 0.78f)
                        out[i] = strength
                        if (strength > 0.12f) shadowPixels++
                    }
                }
            }
        }
        return out to shadowPixels
    }

    private fun multiBandBlendChannel(a: FloatArray, b: FloatArray, alpha: FloatArray, w: Int, h: Int): FloatArray {
        val lowA = boxBlurFloat(a, w, h, radius = 3)
        val lowB = boxBlurFloat(b, w, h, radius = 3)
        val lowAlpha = boxBlurFloat(alpha, w, h, radius = 4)
        val n = w * h
        return FloatArray(n) { i ->
            val lA = lowAlpha[i]
            val hA = alpha[i]
            val lowBlend = lowA[i] * (1f - lA) + lowB[i] * lA
            val highBlend = (a[i] - lowA[i]) * (1f - hA) + (b[i] - lowB[i]) * hA
            (lowBlend + highBlend).coerceIn(0f, 1f)
        }
    }

    private fun poissonRelaxSeamBand(
        out: FloatArray,
        srcA: FloatArray,
        srcB: FloatArray,
        alpha: FloatArray,
        w: Int,
        h: Int,
        iterations: Int
    ) {
        if (w < 3 || h < 3) return
        val next = out.copyOf()
        repeat(iterations.coerceIn(1, 10)) {
            for (y in 1 until h - 1) {
                val rowOff = y * w
                for (x in 1 until w - 1) {
                    val i = rowOff + x
                    val a = alpha[i]
                    if (a <= 0.03f || a >= 0.97f) continue
                    val guide = if (a >= 0.5f) srcB else srcA
                    val lapGuide = 4f * guide[i] - guide[i - 1] - guide[i + 1] - guide[i - w] - guide[i + w]
                    val solved = 0.25f * (out[i - 1] + out[i + 1] + out[i - w] + out[i + w] + lapGuide)
                    next[i] = (0.5f * out[i] + 0.5f * solved).coerceIn(0f, 1f)
                }
            }
            System.arraycopy(next, 0, out, 0, out.size)
        }
    }

    private fun shiTomasiResponse(luma: FloatArray, w: Int, x: Int, y: Int): Float {
        var ixx = 0f; var iyy = 0f; var ixy = 0f
        for (ky in -1..1) {
            val row = (y + ky) * w
            for (kx in -1..1) {
                val idx = row + x + kx
                val gx = luma[idx + 1] - luma[idx - 1]
                val gy = luma[idx + w] - luma[idx - w]
                ixx += gx * gx
                iyy += gy * gy
                ixy += gx * gy
            }
        }
        val trace = ixx + iyy
        val det = ixx * iyy - ixy * ixy
        val disc = sqrt(max(0f, trace * trace * 0.25f - det))
        return 0.5f * trace - disc
    }

    private fun extractNormalizedPatch9x9(luma: FloatArray, w: Int, cx: Int, cy: Int): FloatArray? {
        val patch = FloatArray(81)
        var mean = 0f
        var k = 0
        for (ky in -4..4) {
            val row = (cy + ky) * w
            for (kx in -4..4) {
                val v = luma[row + cx + kx]
                patch[k++] = v
                mean += v
            }
        }
        mean /= 81f
        var varSum = 0f
        for (i in patch.indices) {
            val d = patch[i] - mean
            patch[i] = d
            varSum += d * d
        }
        val std = sqrt(varSum / 81f)
        if (std < 0.015f) return null
        val inv = 1f / (std * 9f)
        for (i in patch.indices) patch[i] *= inv
        return patch
    }

    private fun mutualRatioMatches(
        aList: List<BackgroundFeature>,
        bList: List<BackgroundFeature>,
        maxRatio: Float
    ): List<Pair<BackgroundFeature, BackgroundFeature>> {
        fun bestAndSecond(src: BackgroundFeature, dst: List<BackgroundFeature>): Triple<Int, Float, Float> {
            var bestIdx = -1; var bestD = Float.MAX_VALUE; var secondD = Float.MAX_VALUE
            for (j in dst.indices) {
                val d2 = descriptorDistSq(src.descriptor, dst[j].descriptor)
                if (d2 < bestD) {
                    secondD = bestD; bestD = d2; bestIdx = j
                } else if (d2 < secondD) {
                    secondD = d2
                }
            }
            return Triple(bestIdx, bestD, secondD)
        }
        val out = ArrayList<Pair<BackgroundFeature, BackgroundFeature>>()
        for (i in aList.indices) {
            val (j, d1, d2) = bestAndSecond(aList[i], bList)
            if (j < 0 || d1 > maxRatio * maxRatio * d2) continue
            val (backI, _, _) = bestAndSecond(bList[j], aList)
            if (backI == i) out.add(aList[i] to bList[j])
        }
        return out
    }

    private fun descriptorDistSq(a: FloatArray, b: FloatArray): Float {
        var s = 0f; for (i in a.indices) { val d = a[i] - b[i]; s += d * d }; return s
    }

    private fun solveBestSimilarityRansac(matches: List<Pair<BackgroundFeature, BackgroundFeature>>, tolSq: Double): HomographyResult {
        var bestH = IDENTITY_H.copyOf(); var bestInliers = 0; var bestRms = Double.MAX_VALUE
        for (i in matches.indices) for (j in i + 1 until matches.size) {
            val (p0, q0) = matches[i]; val (p1, q1) = matches[j]
            val dp = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble())
            val dq = hypot((q1.x - q0.x).toDouble(), (q1.y - q0.y).toDouble())
            if (dp < 8.0 || dq < 8.0) continue
            val scale = (dq / dp).coerceIn(0.8, 1.25)
            val theta = atan2((q1.y - q0.y).toDouble(), (q1.x - q0.x).toDouble()) - atan2((p1.y - p0.y).toDouble(), (p1.x - p0.x).toDouble())
            val a = scale * cos(theta); val b = scale * sin(theta)
            val h = doubleArrayOf(a, -b, q0.x - (a * p0.x - b * p0.y), b, a, q0.y - (b * p0.x + a * p0.y), 0.0, 0.0, 1.0)
            val (inl, rms) = evaluateHomographyInliers(matches, h, tolSq)
            if (inl.size > bestInliers || (inl.size == bestInliers && rms < bestRms)) { bestInliers = inl.size; bestH = h; bestRms = rms }
        }
        return HomographyResult(bestH, bestInliers, matches.size, if (bestRms < 1e9) bestRms else 0.0, usedSimilarityFallback = true)
    }

    private fun evaluateHomographyInliers(
        matches: List<Pair<BackgroundFeature, BackgroundFeature>>,
        h: DoubleArray,
        tolSq: Double
    ): Pair<ArrayList<Pair<BackgroundFeature, BackgroundFeature>>, Double> {
        val inliers = ArrayList<Pair<BackgroundFeature, BackgroundFeature>>(); var errSq = 0.0
        for (m in matches) {
            val (px, py) = projectPoint(h, m.first.x.toDouble(), m.first.y.toDouble())
            val d2 = (px - m.second.x) * (px - m.second.x) + (py - m.second.y) * (py - m.second.y)
            if (d2 <= tolSq) { inliers.add(m); errSq += d2 }
        }
        return inliers to (if (inliers.isNotEmpty()) sqrt(errSq / inliers.size) else Double.MAX_VALUE)
    }

    /** Normalized DLT solving the 8-DOF planar homography (`h[8] = 1`) via `(A^T A) x = A^T b`. */
    private fun solveNormalizedDltHomography(pairs: List<Pair<BackgroundFeature, BackgroundFeature>>): DoubleArray? {
        if (pairs.size < 4) return null
        fun normT(pts: List<Pair<Double, Double>>): Triple<Double, Double, Double> {
            val mx = pts.sumOf { it.first } / pts.size; val my = pts.sumOf { it.second } / pts.size
            val avgDist = pts.sumOf { hypot(it.first - mx, it.second - my) } / pts.size
            return Triple(mx, my, if (avgDist > 1e-6) sqrt(2.0) / avgDist else 1.0)
        }
        val (ax, ay, sa) = normT(pairs.map { it.first.x.toDouble() to it.first.y.toDouble() })
        val (bx, by, sb) = normT(pairs.map { it.second.x.toDouble() to it.second.y.toDouble() })
        val ata = Array(8) { DoubleArray(8) }; val atb = DoubleArray(8)
        fun accumRow(row: DoubleArray, rhs: Double) {
            for (r in 0..7) { atb[r] += row[r] * rhs; for (c in 0..7) ata[r][c] += row[r] * row[c] }
        }
        for ((pa, pb) in pairs) {
            val x = (pa.x - ax) * sa; val y = (pa.y - ay) * sa; val u = (pb.x - bx) * sb; val v = (pb.y - by) * sb
            accumRow(doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y), u)
            accumRow(doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y), v)
        }
        val sol = solveLinear8x8(ata, atb) ?: return null
        val hNorm = doubleArrayOf(sol[0], sol[1], sol[2], sol[3], sol[4], sol[5], sol[6], sol[7], 1.0)
        val raw = mul3x3(mul3x3(doubleArrayOf(1.0 / sb, 0.0, bx, 0.0, 1.0 / sb, by, 0.0, 0.0, 1.0), hNorm), doubleArrayOf(sa, 0.0, -sa * ax, 0.0, sa, -sa * ay, 0.0, 0.0, 1.0))
        return if (abs(raw[8]) > 1e-8) DoubleArray(9) { i -> raw[i] / raw[8] } else null
    }

    private fun mul3x3(a: DoubleArray, b: DoubleArray): DoubleArray {
        val c = DoubleArray(9)
        for (r in 0..2) {
            for (k in 0..2) {
                var sum = 0.0
                for (m in 0..2) sum += a[r * 3 + m] * b[m * 3 + k]
                c[r * 3 + k] = sum
            }
        }
        return c
    }

    private fun solveLinear8x8(aIn: Array<DoubleArray>, bIn: DoubleArray): DoubleArray? {
        val n = 8
        val a = Array(n) { r -> aIn[r].copyOf() }
        val b = bIn.copyOf()
        for (p in 0 until n) {
            var maxRow = p
            var maxVal = abs(a[p][p])
            for (r in p + 1 until n) {
                val v = abs(a[r][p])
                if (v > maxVal) { maxVal = v; maxRow = r }
            }
            if (maxVal < 1e-10) return null
            if (maxRow != p) {
                val tmp = a[p]; a[p] = a[maxRow]; a[maxRow] = tmp
                val tb = b[p]; b[p] = b[maxRow]; b[maxRow] = tb
            }
            val piv = a[p][p]
            for (r in p + 1 until n) {
                val factor = a[r][p] / piv
                b[r] -= factor * b[p]
                for (c in p until n) a[r][c] -= factor * a[p][c]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var sum = b[r]
            for (c in r + 1 until n) sum -= a[r][c] * x[c]
            x[r] = sum / a[r][r]
        }
        return x
    }

    private fun dilateMask(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val tmp = FloatArray(w * h); val out = FloatArray(w * h)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                var m = 0f
                for (kx in -radius..radius) { val v = src[rowOff + (x + kx).coerceIn(0, w - 1)]; if (v > m) m = v }
                tmp[rowOff + x] = m
            }
        }
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                var m = 0f
                for (ky in -radius..radius) { val v = tmp[(y + ky).coerceIn(0, h - 1) * w + x]; if (v > m) m = v }
                out[rowOff + x] = m
            }
        }
        return out
    }

    private fun boxBlurFloat(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val r = radius.coerceIn(1, max(1, min(w, h) / 4))
        val tmp = FloatArray(w * h); val out = FloatArray(w * h); val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val rowOff = y * w; var sum = 0f
            for (kx in -r..r) sum += src[rowOff + kx.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[rowOff + x] = sum * inv
                sum += src[rowOff + (x + r + 1).coerceIn(0, w - 1)] - src[rowOff + (x - r).coerceIn(0, w - 1)]
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            for (ky in -r..r) sum += tmp[ky.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum * inv
                sum += tmp[(y + r + 1).coerceIn(0, h - 1) * w + x] - tmp[(y - r).coerceIn(0, h - 1) * w + x]
            }
        }
        return out
    }
}
