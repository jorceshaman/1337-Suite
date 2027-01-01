package com.danielsapps.suite1337.core.camera.photoscan

import com.danielsapps.suite1337.core.camera.burst.TilePyramidAligner
import com.danielsapps.suite1337.core.documents.scanner.DocumentHomographyMath
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-JVM PhotoScan computational engine:
 * 1. Planar homography rectification + coarse-to-fine RANSAC homography refinement + local
 *    sub-pixel tile alignment reusing [DocumentHomographyMath] and [TilePyramidAligner].
 * 2. Spatially feathered minimum-glare specular fusion with CIE Lab lower-median luminance excess
 *    penalty, chroma washout penalty, edge-proximity attenuation, glare-rim erosion, and 2-band
 *    spatial pyramid blending for zero hard seams.
 * 3. Polaroid inner-vs-outer white border detection, upright 90° orientation check, and
 *    non-destructive vintage faded-color / yellowed-paper restoration.
 */
object PhotoScanGlareFusionEngine {

    private const val LAB_LUT_SIZE = 1025
    private val cbrtLut = FloatArray(LAB_LUT_SIZE) { i ->
        val t = i.toFloat() / (LAB_LUT_SIZE - 1).toFloat()
        if (t > 0.008856f) cbrt(t.toDouble()).toFloat() else (7.787f * t + 16f / 116f)
    }

    fun fuseMultiAngleFrames(
        baseFrame: PhotoScanRgbImage,
        baseQuadNorm: DocumentQuad,
        quadrantFrames: List<PhotoScanRgbImage>,
        hintOffsetsNorm: List<Pair<Float, Float>> = emptyList(),
        config: PhotoScanFusionConfig = PhotoScanFusionConfig(),
        onProgress: (Int) -> Unit = {}
    ): PhotoScanFusionResult {
        val allFrames = listOf(baseFrame) + quadrantFrames
        return fuseStreaming(
            frameCount = allFrames.size,
            baseQuadNorm = baseQuadNorm,
            loadFrame = { idx -> allFrames[idx] },
            hintOffsetsNorm = hintOffsetsNorm,
            config = config,
            onProgress = onProgress
        )
    }

    fun fuseStreaming(
        frameCount: Int,
        baseQuadNorm: DocumentQuad,
        loadFrame: (Int) -> PhotoScanRgbImage,
        hintOffsetsNorm: List<Pair<Float, Float>> = emptyList(),
        config: PhotoScanFusionConfig = PhotoScanFusionConfig(),
        onProgress: (Int) -> Unit = {}
    ): PhotoScanFusionResult {
        require(frameCount >= 1) { "At least one base frame is required." }
        onProgress(5)

        val baseFrame = loadFrame(0)
        val isFullPageQuad = baseQuadNorm.topLeft.x <= 0.002f && baseQuadNorm.topLeft.y <= 0.002f &&
            baseQuadNorm.topRight.x >= 0.998f && baseQuadNorm.topRight.y <= 0.002f &&
            baseQuadNorm.bottomRight.x >= 0.998f && baseQuadNorm.bottomRight.y >= 0.998f &&
            baseQuadNorm.bottomLeft.x <= 0.002f && baseQuadNorm.bottomLeft.y >= 0.998f
        val (outW, outH) = if (isFullPageQuad && max(baseFrame.width, baseFrame.height) <= config.maxOutputEdgePx.coerceIn(64, 3200)) {
            baseFrame.width to baseFrame.height
        } else {
            DocumentHomographyMath.estimateOutputDimensions(
                normalizedQuad = baseQuadNorm,
                srcWidth = baseFrame.width,
                srcHeight = baseFrame.height,
                maxEdgePx = config.maxOutputEdgePx.coerceIn(64, 3200)
            )
        }
        val basePxQuad = baseQuadNorm.toPixelQuad(baseFrame.width, baseFrame.height)
        val h0 = DocumentHomographyMath.computeHomographyDstToSrc(basePxQuad, outW, outH)

        // Rectify Frame 0 onto the canonical upright plane
        val warpedList = ArrayList<IntArray>(frameCount)
        val baseWarped = warpWithEdgeConfidence(
            src = baseFrame.argb,
            srcW = baseFrame.width,
            srcH = baseFrame.height,
            dstW = outW,
            dstH = outH,
            homography = h0,
            edgeMarginFraction = config.edgeMarginFraction
        )
        warpedList.add(baseWarped)
        onProgress(if (frameCount == 1) 80 else 18)

        if (frameCount > 1) {
            val baseWorkScale = min(1f, 224f / max(outW, outH).toFloat())
            val workW = (outW * baseWorkScale).roundToInt().coerceAtLeast(24)
            val workH = (outH * baseWorkScale).roundToInt().coerceAtLeast(24)
            val refWorkLuma = downsampleLuma(baseWarped, outW, outH, workW, workH)
            val baseRefLumaFull = if (config.enableSubPixelTileRefinement) extractLuma01(baseWarped) else null

            for (k in 1 until frameCount) {
                val rawK = loadFrame(k)
                val hint = hintOffsetsNorm.getOrNull(k - 1) ?: (0f to 0f)
                val refinedH = registerFrameHomographyToCanonical(
                    refWorkLuma = refWorkLuma,
                    workW = workW,
                    workH = workH,
                    outW = outW,
                    outH = outH,
                    h0 = h0,
                    rawFrame = rawK,
                    hintOffsetNorm = hint
                )
                var warpedK = warpWithEdgeConfidence(
                    src = rawK.argb,
                    srcW = rawK.width,
                    srcH = rawK.height,
                    dstW = outW,
                    dstH = outH,
                    homography = refinedH,
                    edgeMarginFraction = config.edgeMarginFraction
                )
                if (config.enableSubPixelTileRefinement && baseRefLumaFull != null && min(outW, outH) >= 32) {
                    warpedK = refineLocalTileSubPixel(baseRefLumaFull, warpedK, outW, outH)
                }
                warpedList.add(warpedK)
                onProgress(18 + (k * 42) / (frameCount - 1).coerceAtLeast(1))
            }
        }

        val (fusedArgb, glareFrac) = if (warpedList.size == 1) {
            val cleaned = IntArray(outW * outH) { i -> (0xFF shl 24) or (warpedList[0][i] and 0x00FFFFFF) }
            cleaned to 0f
        } else {
            blendWithFeatheredGlareRejection(warpedList, outW, outH, config)
        }
        onProgress(90)

        val innerBounds = detectPolaroidInnerCropBounds(fusedArgb, outW, outH)
        val suggestedRot = suggestUprightRotationDegrees(fusedArgb, outW, outH, innerBounds)
        onProgress(100)

        return PhotoScanFusionResult(
            fusedImage = PhotoScanRgbImage(outW, outH, fusedArgb),
            innerCropBounds = innerBounds,
            suggestedRotationDegrees = suggestedRot,
            framesFusedCount = warpedList.size,
            usedMultiAngleFusion = warpedList.size > 1,
            glarePixelsSuppressedFraction = glareFrac
        )
    }

    private fun registerFrameHomographyToCanonical(
        refWorkLuma: FloatArray,
        workW: Int,
        workH: Int,
        outW: Int,
        outH: Int,
        h0: DoubleArray,
        rawFrame: PhotoScanRgbImage,
        hintOffsetNorm: Pair<Float, Float>
    ): DoubleArray {
        val rawWorkLuma = extractLuma01(rawFrame.argb)
        // Coarse translation around hint offset on canonical plane projected back into rawFrame
        val baseHintDxPx = hintOffsetNorm.first * rawFrame.width
        val baseHintDyPx = hintOffsetNorm.second * rawFrame.height
        val initH = translateHomographyOutput(h0, baseHintDxPx.toDouble(), baseHintDyPx.toDouble())
        val (coarseDx, coarseDy) = findCoarseGlareTrimmedShift(
            refWorkLuma = refWorkLuma,
            workW = workW,
            workH = workH,
            outW = outW,
            outH = outH,
            initH = initH,
            rawLuma = rawWorkLuma,
            rawW = rawFrame.width,
            rawH = rawFrame.height
        )
        val hCoarse = translateHomographyOutput(initH, coarseDx, coarseDy)
        val coarseWarpedWork = warpLumaNearest(rawWorkLuma, rawFrame.width, rawFrame.height, workW, workH, outW, outH, hCoarse)

        // Refine homography via TilePyramidAligner + glare-filtered 4-point RANSAC
        if (min(workW, workH) < 32) return hCoarse
        val tileSize = if (min(workW, workH) >= 96) 16 else 8
        val field = TilePyramidAligner.alignFrameToReference(
            refLuma = refWorkLuma,
            candLuma = coarseWarpedWork,
            width = workW,
            height = workH,
            fineTileSize = tileSize
        )
        val srcPts = ArrayList<Pair<Double, Double>>()
        val dstPts = ArrayList<Pair<Double, Double>>()
        val sxScale = (outW - 1).toDouble() / (workW - 1).coerceAtLeast(1).toDouble()
        val syScale = (outH - 1).toDouble() / (workH - 1).coerceAtLeast(1).toDouble()

        for (r in 0 until field.gridRows) {
            for (c in 0 until field.gridCols) {
                val idx = r * field.gridCols + c
                val wx = min(workW - 1f, (c + 0.5f) * tileSize)
                val wy = min(workH - 1f, (r + 0.5f) * tileSize)
                val dx = field.dx[idx]
                val dy = field.dy[idx]
                if (abs(dx) > tileSize * 1.2f || abs(dy) > tileSize * 1.2f) continue
                val refL = refWorkLuma[wy.toInt().coerceIn(0, workH - 1) * workW + wx.toInt().coerceIn(0, workW - 1)]
                val candX = (wx + dx).toInt().coerceIn(0, workW - 1)
                val candY = (wy + dy).toInt().coerceIn(0, workH - 1)
                val candL = coarseWarpedWork[candY * workW + candX]
                if (refL > 0.90f || candL > 0.90f || field.tileResiduals[idx] > 0.015f) continue
                val canonX = wx * sxScale
                val canonY = wy * syScale
                val shiftedX = (wx + dx) * sxScale
                val shiftedY = (wy + dy) * syScale
                val rawPt = DocumentHomographyMath.projectPoint(hCoarse, shiftedX, shiftedY)
                if (rawPt.first in 0.0..(rawFrame.width - 1.0) && rawPt.second in 0.0..(rawFrame.height - 1.0)) {
                    srcPts.add(canonX to canonY)
                    dstPts.add(rawPt)
                }
            }
        }
        if (srcPts.size < 6) return hCoarse

        // Deterministic spread-out RANSAC sampling
        var bestH = hCoarse
        var bestInliers = 0
        val sampleCount = srcPts.size
        val n = min(24, sampleCount)
        for (iter in 0 until n) {
            val i0 = (iter * 7) % sampleCount
            val i1 = (iter * 7 + sampleCount / 4) % sampleCount
            val i2 = (iter * 7 + sampleCount / 2) % sampleCount
            val i3 = (iter * 7 + (3 * sampleCount) / 4) % sampleCount
            if (i0 == i1 || i0 == i2 || i0 == i3 || i1 == i2 || i1 == i3 || i2 == i3) continue
            val candH = DocumentHomographyMath.solveHomography(
                fromPts = arrayOf(srcPts[i0], srcPts[i1], srcPts[i2], srcPts[i3]),
                toPts = listOf(dstPts[i0], dstPts[i1], dstPts[i2], dstPts[i3])
            )
            var inliers = 0
            for (j in 0 until sampleCount) {
                val p = DocumentHomographyMath.projectPoint(candH, srcPts[j].first, srcPts[j].second)
                val err = abs(p.first - dstPts[j].first) + abs(p.second - dstPts[j].second)
                if (err <= 3.5) inliers++
            }
            if (inliers > bestInliers) {
                bestInliers = inliers
                bestH = candH
            }
        }
        if (bestInliers < max(4, sampleCount / 2)) return hCoarse

        val coarseErr = trimmedWarpedError(refWorkLuma, workW, workH, outW, outH, rawWorkLuma, rawFrame.width, rawFrame.height, hCoarse)
        val bestErr = trimmedWarpedError(refWorkLuma, workW, workH, outW, outH, rawWorkLuma, rawFrame.width, rawFrame.height, bestH)
        return if (bestErr < coarseErr * 0.99f) bestH else hCoarse
    }

    private fun findCoarseGlareTrimmedShift(
        refWorkLuma: FloatArray,
        workW: Int,
        workH: Int,
        outW: Int,
        outH: Int,
        initH: DoubleArray,
        rawLuma: FloatArray,
        rawW: Int,
        rawH: Int
    ): Pair<Double, Double> {
        val maxShift = (min(rawW, rawH) * 0.25f).roundToInt().coerceAtLeast(4)
        val coarseStep = max(2, maxShift / 7)
        var bestDx = 0.0
        var bestDy = 0.0
        var bestErr = trimmedWarpedError(refWorkLuma, workW, workH, outW, outH, rawLuma, rawW, rawH, initH)
        var oy = -maxShift
        while (oy <= maxShift) {
            var ox = -maxShift
            while (ox <= maxShift) {
                val candH = translateHomographyOutput(initH, ox.toDouble(), oy.toDouble())
                val err = trimmedWarpedError(refWorkLuma, workW, workH, outW, outH, rawLuma, rawW, rawH, candH)
                if (err < bestErr) {
                    bestErr = err
                    bestDx = ox.toDouble()
                    bestDy = oy.toDouble()
                }
                ox += coarseStep
            }
            oy += coarseStep
        }
        // Fine 1-px polish around coarse minimum
        val baseDx = bestDx.roundToInt()
        val baseDy = bestDy.roundToInt()
        for (oy in -coarseStep..coarseStep) {
            for (ox in -coarseStep..coarseStep) {
                val candH = translateHomographyOutput(initH, (baseDx + ox).toDouble(), (baseDy + oy).toDouble())
                val err = trimmedWarpedError(refWorkLuma, workW, workH, outW, outH, rawLuma, rawW, rawH, candH)
                if (err < bestErr) {
                    bestErr = err
                    bestDx = (baseDx + ox).toDouble()
                    bestDy = (baseDy + oy).toDouble()
                }
            }
        }
        return bestDx to bestDy
    }

    private fun refineLocalTileSubPixel(
        refLumaFull: FloatArray,
        warpedCand: IntArray,
        w: Int,
        h: Int
    ): IntArray {
        val candLuma = extractLuma01(warpedCand)
        val tileSize = if (min(w, h) >= 256) 24 else 16
        val field = TilePyramidAligner.alignFrameToReference(
            refLuma = refLumaFull,
            candLuma = candLuma,
            width = w,
            height = h,
            fineTileSize = tileSize
        )
        // Sample across every tile (stride 2) to reject boundary tiles touching glare blobs,
        // then constrain residual motion against the median of strictly clean tiles only.
        val tileCount = field.gridRows * field.gridCols
        val cleanFlags = BooleanArray(tileCount)
        val cleanDx = ArrayList<Float>(tileCount)
        val cleanDy = ArrayList<Float>(tileCount)
        for (r in 0 until field.gridRows) {
            val y0 = r * tileSize
            val y1 = min(h, y0 + tileSize)
            for (c in 0 until field.gridCols) {
                val x0 = c * tileSize
                val x1 = min(w, x0 + tileSize)
                val idx = r * field.gridCols + c
                var glareHits = 0
                var ty = y0
                while (ty < y1 && glareHits == 0) {
                    val rowOff = ty * w
                    var tx = x0
                    while (tx < x1) {
                        val rL = refLumaFull[rowOff + tx]
                        val cL = candLuma[rowOff + tx]
                        if (max(rL, cL) > 0.82f && abs(rL - cL) > 0.10f) {
                            glareHits++
                            break
                        }
                        tx += 2
                    }
                    ty += 2
                }
                val isClean = glareHits == 0 && field.tileResiduals[idx] <= 0.012f
                cleanFlags[idx] = isClean
                if (isClean) {
                    cleanDx.add(field.dx[idx])
                    cleanDy.add(field.dy[idx])
                }
            }
        }
        val medDx: Float
        val medDy: Float
        if (cleanDx.size >= 4) {
            cleanDx.sort()
            cleanDy.sort()
            medDx = cleanDx[cleanDx.size / 2]
            medDy = cleanDy[cleanDy.size / 2]
        } else {
            medDx = 0f
            medDy = 0f
        }
        for (idx in 0 until tileCount) {
            if (!cleanFlags[idx] || hypot(field.dx[idx] - medDx, field.dy[idx] - medDy) > 2.0f) {
                field.dx[idx] = medDx
                field.dy[idx] = medDy
            } else {
                field.dx[idx] = field.dx[idx].coerceIn(medDx - 2.0f, medDx + 2.0f).coerceIn(-3.5f, 3.5f)
                field.dy[idx] = field.dy[idx].coerceIn(medDy - 2.0f, medDy + 2.0f).coerceIn(-3.5f, 3.5f)
            }
        }
        if (abs(medDx) < 0.08f && abs(medDy) < 0.08f && field.dx.maxOf { abs(it) } < 0.25f && field.dy.maxOf { abs(it) } < 0.25f) {
            return warpedCand
        }

        val out = IntArray(w * h)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val (dx, dy) = field.sampleMotionAt(x.toFloat(), y.toFloat())
                val sx = (x + dx).coerceIn(0f, (w - 1).toFloat())
                val sy = (y + dy).coerceIn(0f, (h - 1).toFloat())
                out[rowOff + x] = sampleArgbBilinearWithAlpha(warpedCand, w, h, sx, sy)
            }
        }
        return out
    }

    /**
     * Spatially feathered glare-rejection fusion using 2-band low/high frequency pyramid blending
     * over aligned frames carrying edge-proximity confidence `[0..255]` in the alpha byte.
     */
    private fun blendWithFeatheredGlareRejection(
        frames: List<IntArray>,
        w: Int,
        h: Int,
        config: PhotoScanFusionConfig
    ): Pair<IntArray, Float> {
        val m = frames.size
        val n = w * h
        val minDim = min(w, h)
        val rErode = max(1, minDim / 180)
        val rLo = max(3, minDim / 48)
        val rHi = max(1, minDim / 120)

        // 1. Evaluate raw glare-free weights from Lab lower-median luminance & chroma washout
        val rawWeights = Array(m) { FloatArray(n) }
        val lBuf = FloatArray(m)
        val cBuf = FloatArray(m)
        val aBuf = FloatArray(m)
        val covIdx = IntArray(m)
        var glarePixels = 0L

        for (i in 0 until n) {
            var cov = 0
            for (k in 0 until m) {
                val px = frames[k][i]
                val alpha = (px ushr 24) and 0xFF
                if (alpha > 12) {
                    val r = ((px ushr 16) and 0xFF) * (1f / 255f)
                    val g = ((px ushr 8) and 0xFF) * (1f / 255f)
                    val b = (px and 0xFF) * (1f / 255f)
                    val (lv, cv) = srgbToLabLC(r, g, b)
                    lBuf[cov] = lv
                    cBuf[cov] = cv
                    aBuf[cov] = alpha * (1f / 255f)
                    covIdx[cov] = k
                    cov++
                }
            }
            if (cov == 0) {
                rawWeights[0][i] = 1f
                continue
            }
            if (cov == 1) {
                rawWeights[covIdx[0]][i] = 1f
                continue
            }

            // Compute lower-median L and upper-median C across covering frames
            val sortedL = lBuf.copyOf(cov).also { it.sort() }
            val sortedC = cBuf.copyOf(cov).also { it.sort() }
            val lLowMed = sortedL[((cov - 1) * 0.35f).toInt().coerceIn(0, cov - 1)]
            val cRef = sortedC[((cov - 1) * 0.65f).toInt().coerceIn(0, cov - 1)]

            var maxRaw = 0f
            var anyGlare = false
            for (j in 0 until cov) {
                val k = covIdx[j]
                val lk = lBuf[j]
                val ck = cBuf[j]
                val excessL = max(0f, lk - lLowMed)
                if (excessL > 0.10f) anyGlare = true
                // Keep genuinely white borders untouched when lower-median agrees they are white
                val clipPen = if (lLowMed < 0.85f && lk > 0.90f) (lk - 0.88f) * 8f else 0f
                val washPen = if (excessL > 0.03f && ck < cRef) (cRef - ck) * 6f else 0f
                val shadowPen = max(0f, lLowMed - lk - 0.08f) * 5f
                val totalPen = excessL * config.glareExcessStrength + clipPen + washPen + shadowPen
                val wRaw = (exp(-(totalPen * totalPen).toDouble()).toFloat() * aBuf[j]).coerceAtLeast(0f)
                rawWeights[k][i] = wRaw
                if (wRaw > maxRaw) maxRaw = wRaw
            }
            if (anyGlare) glarePixels++
            if (maxRaw < 1e-6f) {
                for (j in 0 until cov) {
                    rawWeights[covIdx[j]][i] = aBuf[j]
                }
            }
        }

        // 2. Erode glare-rejected regions, build feathered weights clamped strictly to zero inside
        // glare blobs so bright specular pixels never bleed into neighbors' low-frequency band.
        val rawValid = Array(m) { k ->
            FloatArray(n) { i ->
                val alpha = ((frames[k][i] ushr 24) and 0xFF) * (1f / 255f)
                if (alpha > 0.05f && rawWeights[k][i] >= alpha * 0.25f) 1f else 0f
            }
        }
        val scratch = FloatArray(n)
        val scratch2 = FloatArray(n)
        val wLo = Array(m) { k ->
            val eroded = erodeWeightMask(rawValid[k], w, h, rErode, scratch)
            val blurred = boxBlur2Pass(rawWeights[k], w, h, rLo, scratch2)
            for (i in 0 until n) blurred[i] *= eroded[i]
            blurred
        }
        val wHi = Array(m) { k ->
            val eroded = erodeWeightMask(rawValid[k], w, h, rErode, scratch)
            val blurred = boxBlur2Pass(rawWeights[k], w, h, rHi, scratch2)
            for (i in 0 until n) blurred[i] *= eroded[i]
            blurred
        }
        // Normalize weights across frames at every pixel (fallback to rawWeights if all eroded)
        for (i in 0 until n) {
            var sumLo = 0f
            var sumHi = 0f
            for (k in 0 until m) {
                sumLo += wLo[k][i]
                sumHi += wHi[k][i]
            }
            if (sumLo <= 1e-6f || sumHi <= 1e-6f) {
                var sumRaw = 0f
                for (k in 0 until m) sumRaw += rawWeights[k][i]
                val invRaw = if (sumRaw > 1e-6f) 1f / sumRaw else 0f
                for (k in 0 until m) {
                    val fb = if (invRaw > 0f) rawWeights[k][i] * invRaw else 1f / m.toFloat()
                    if (sumLo <= 1e-6f) wLo[k][i] = fb
                    if (sumHi <= 1e-6f) wHi[k][i] = fb
                }
            } else {
                val invLo = 1f / sumLo
                val invHi = 1f / sumHi
                for (k in 0 until m) {
                    wLo[k][i] *= invLo
                    wHi[k][i] *= invHi
                }
            }
        }

        // 3. Reconstruct 2-band pyramid using normalized convolution over glare-free masks
        val accR = FloatArray(n)
        val accG = FloatArray(n)
        val accB = FloatArray(n)
        val chan = FloatArray(n)
        val weightedChan = FloatArray(n)

        for (k in 0 until m) {
            val fk = frames[k]
            val vk = rawValid[k]
            val wkLo = wLo[k]
            val wkHi = wHi[k]
            val den = boxBlur2Pass(vk, w, h, rLo, scratch2)
            for (c in 0..2) {
                val shift = when (c) { 0 -> 16; 1 -> 8; else -> 0 }
                val acc = when (c) { 0 -> accR; 1 -> accG; else -> accB }
                for (i in 0 until n) {
                    val pxVal = ((fk[i] ushr shift) and 0xFF).toFloat()
                    chan[i] = pxVal
                    weightedChan[i] = pxVal * vk[i]
                }
                val num = boxBlur2Pass(weightedChan, w, h, rLo, scratch2)
                for (i in 0 until n) {
                    val low = if (den[i] > 0.02f) (num[i] / den[i]).coerceIn(0f, 255f) else chan[i]
                    val hi = chan[i] - low
                    acc[i] += wkLo[i] * low + wkHi[i] * hi
                }
            }
        }

        val out = IntArray(n)
        for (i in 0 until n) {
            val r = accR[i].roundToInt().coerceIn(0, 255)
            val g = accG[i].roundToInt().coerceIn(0, 255)
            val b = accB[i].roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out to (glarePixels.toFloat() / n.coerceAtLeast(1).toFloat())
    }

    fun detectPolaroidInnerCropBounds(argb: IntArray, width: Int, height: Int): PhotoScanInnerCropBounds? =
        PhotoScanPrintPostProcessor.detectPolaroidInnerCropBounds(argb, width, height)

    fun suggestUprightRotationDegrees(
        argb: IntArray,
        width: Int,
        height: Int,
        innerBounds: PhotoScanInnerCropBounds?
    ): Int = PhotoScanPrintPostProcessor.suggestUprightRotationDegrees(argb, width, height, innerBounds)

    fun restoreVintagePrintColors(argb: IntArray, width: Int, height: Int): IntArray =
        PhotoScanPrintPostProcessor.restoreVintagePrintColors(argb, width, height)

    fun cropArgbRect(image: PhotoScanRgbImage, bounds: PhotoScanInnerCropBounds): PhotoScanRgbImage =
        PhotoScanPrintPostProcessor.cropArgbRect(image, bounds)

    fun cropArgbWithQuad(image: PhotoScanRgbImage, quadNorm: DocumentQuad, maxEdgePx: Int = 1600): PhotoScanRgbImage =
        PhotoScanPrintPostProcessor.cropArgbWithQuad(image, quadNorm, maxEdgePx)

    fun rotateArgbClockwise(image: PhotoScanRgbImage, degrees: Int): PhotoScanRgbImage =
        PhotoScanPrintPostProcessor.rotateArgbClockwise(image, degrees)

    private fun srgbToLabLC(r: Float, g: Float, b: Float): Pair<Float, Float> {
        val rl = if (r <= 0.04045f) r / 12.92f else ((r + 0.055f) / 1.055f).pow(2.4f)
        val gl = if (g <= 0.04045f) g / 12.92f else ((g + 0.055f) / 1.055f).pow(2.4f)
        val bl = if (b <= 0.04045f) b / 12.92f else ((b + 0.055f) / 1.055f).pow(2.4f)
        val x = (0.4124f * rl + 0.3576f * gl + 0.1805f * bl) / 0.95047f
        val y = 0.2126f * rl + 0.7152f * gl + 0.0722f * bl
        val z = (0.0193f * rl + 0.1192f * gl + 0.9505f * bl) / 1.08883f
        val fx = cbrtLut[(x * (LAB_LUT_SIZE - 1)).toInt().coerceIn(0, LAB_LUT_SIZE - 1)]
        val fy = cbrtLut[(y * (LAB_LUT_SIZE - 1)).toInt().coerceIn(0, LAB_LUT_SIZE - 1)]
        val fz = cbrtLut[(z * (LAB_LUT_SIZE - 1)).toInt().coerceIn(0, LAB_LUT_SIZE - 1)]
        val lStar = ((116f * fy - 16f) / 100f).coerceIn(0f, 1f)
        val aStar = 500f * (fx - fy) / 128f
        val bStar = 200f * (fy - fz) / 128f
        val chroma = sqrt(aStar * aStar + bStar * bStar).coerceIn(0f, 1.5f)
        return lStar to chroma
    }

    private fun warpWithEdgeConfidence(
        src: IntArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int,
        homography: DoubleArray, edgeMarginFraction: Float
    ): IntArray {
        val out = IntArray(dstW * dstH)
        val h0 = homography[0]; val h1 = homography[1]; val h2 = homography[2]
        val h3 = homography[3]; val h4 = homography[4]; val h5 = homography[5]
        val h6 = homography[6]; val h7 = homography[7]; val h8 = homography[8]
        val marginPx = max(2f, min(srcW, srcH) * edgeMarginFraction.coerceIn(0.01f, 0.20f))
        val maxX = (srcW - 1).toDouble()
        val maxY = (srcH - 1).toDouble()
        for (v in 0 until dstH) {
            val rowOff = v * dstW
            val h1v2 = h1 * v + h2; val h4v5 = h4 * v + h5; val h7v8 = h7 * v + h8
            for (u in 0 until dstW) {
                val denom = h6 * u + h7v8
                if (abs(denom) < 1e-12) continue
                val sx = (h0 * u + h1v2) / denom
                val sy = (h3 * u + h4v5) / denom
                if (sx < 0.0 || sx > maxX || sy < 0.0 || sy > maxY) continue
                val dEdge = min(min(sx, maxX - sx), min(sy, maxY - sy)).toFloat()
                val t = (dEdge / marginPx).coerceIn(0f, 1f)
                val edgeConf = ((t * t * (3f - 2f * t)) * 254f + 1f).roundToInt().coerceIn(1, 255)
                val rgb = sampleRgbBilinear(src, srcW, srcH, sx, sy)
                out[rowOff + u] = (edgeConf shl 24) or rgb
            }
        }
        return out
    }

    private fun translateHomographyOutput(h: DoubleArray, dx: Double, dy: Double): DoubleArray = doubleArrayOf(
        h[0] + dx * h[6], h[1] + dx * h[7], h[2] + dx * h[8],
        h[3] + dy * h[6], h[4] + dy * h[7], h[5] + dy * h[8],
        h[6], h[7], h[8]
    )

    private fun trimmedWarpedError(
        refWorkLuma: FloatArray, workW: Int, workH: Int, outW: Int, outH: Int,
        rawLuma: FloatArray, rawW: Int, rawH: Int, h: DoubleArray
    ): Float {
        var sum = 0f; var cnt = 0
        val sxScale = (outW - 1).toDouble() / (workW - 1).coerceAtLeast(1).toDouble()
        val syScale = (outH - 1).toDouble() / (workH - 1).coerceAtLeast(1).toDouble()
        for (wy in 2 until workH - 2 step 3) {
            val rowOff = wy * workW
            val v = wy * syScale
            for (wx in 2 until workW - 2 step 3) {
                val rl = refWorkLuma[rowOff + wx]
                if (rl > 0.90f) continue
                val (px, py) = DocumentHomographyMath.projectPoint(h, wx * sxScale, v)
                val ix = px.roundToInt(); val iy = py.roundToInt()
                if (ix in 0 until rawW && iy in 0 until rawH) {
                    val cl = rawLuma[iy * rawW + ix]
                    if (cl <= 0.92f) {
                        val d = abs(cl - rl)
                        sum += if (d > 0.22f) 0.22f else d
                        cnt++
                    }
                }
            }
        }
        return if (cnt >= 20) sum / cnt.toFloat() else Float.MAX_VALUE
    }

    private fun warpLumaNearest(
        rawLuma: FloatArray, rawW: Int, rawH: Int, workW: Int, workH: Int, outW: Int, outH: Int, h: DoubleArray
    ): FloatArray {
        val out = FloatArray(workW * workH)
        val sxScale = (outW - 1).toDouble() / (workW - 1).coerceAtLeast(1).toDouble()
        val syScale = (outH - 1).toDouble() / (workH - 1).coerceAtLeast(1).toDouble()
        for (wy in 0 until workH) {
            val row = wy * workW; val v = wy * syScale
            for (wx in 0 until workW) {
                val (px, py) = DocumentHomographyMath.projectPoint(h, wx * sxScale, v)
                val ix = px.roundToInt(); val iy = py.roundToInt()
                out[row + wx] = if (ix in 0 until rawW && iy in 0 until rawH) rawLuma[iy * rawW + ix] else 0f
            }
        }
        return out
    }

    private fun sampleRgbBilinear(src: IntArray, w: Int, h: Int, x: Double, y: Double): Int {
        val x0 = x.toInt().coerceIn(0, w - 1); val y0 = y.toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val fx = x - x0; val fy = y - y0
        val w00 = (1.0 - fx) * (1.0 - fy); val w10 = fx * (1.0 - fy)
        val w01 = (1.0 - fx) * fy; val w11 = fx * fy
        val p00 = src[y0 * w + x0]; val p10 = src[y0 * w + x1]
        val p01 = src[y1 * w + x0]; val p11 = src[y1 * w + x1]
        val r = (((p00 ushr 16) and 0xFF) * w00 + ((p10 ushr 16) and 0xFF) * w10 + ((p01 ushr 16) and 0xFF) * w01 + ((p11 ushr 16) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        val g = (((p00 ushr 8) and 0xFF) * w00 + ((p10 ushr 8) and 0xFF) * w10 + ((p01 ushr 8) and 0xFF) * w01 + ((p11 ushr 8) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        val b = ((p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 + (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }

    private fun sampleArgbBilinearWithAlpha(src: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val x0 = floor(x).toInt().coerceIn(0, w - 1); val y0 = floor(y).toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val fx = x - x0; val fy = y - y0
        val w00 = (1f - fx) * (1f - fy); val w10 = fx * (1f - fy); val w01 = (1f - fx) * fy; val w11 = fx * fy
        val p00 = src[y0 * w + x0]; val p10 = src[y0 * w + x1]; val p01 = src[y1 * w + x0]; val p11 = src[y1 * w + x1]
        val a = (((p00 ushr 24) and 0xFF) * w00 + ((p10 ushr 24) and 0xFF) * w10 + ((p01 ushr 24) and 0xFF) * w01 + ((p11 ushr 24) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        val r = (((p00 ushr 16) and 0xFF) * w00 + ((p10 ushr 16) and 0xFF) * w10 + ((p01 ushr 16) and 0xFF) * w01 + ((p11 ushr 16) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        val g = (((p00 ushr 8) and 0xFF) * w00 + ((p10 ushr 8) and 0xFF) * w10 + ((p01 ushr 8) and 0xFF) * w01 + ((p11 ushr 8) and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        val b = ((p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 + (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun extractLuma01(argb: IntArray): FloatArray = FloatArray(argb.size) { i ->
        val px = argb[i]
        (((px ushr 16) and 0xFF) * 0.2126f + ((px ushr 8) and 0xFF) * 0.7152f + (px and 0xFF) * 0.0722f) * (1f / 255f)
    }

    private fun downsampleLuma(argb: IntArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int): FloatArray =
        FloatArray(dstW * dstH) { idx ->
            val x = idx % dstW; val y = idx / dstW
            val sx = ((x.toFloat() / (dstW - 1).coerceAtLeast(1)) * (srcW - 1)).roundToInt().coerceIn(0, srcW - 1)
            val sy = ((y.toFloat() / (dstH - 1).coerceAtLeast(1)) * (srcH - 1)).roundToInt().coerceIn(0, srcH - 1)
            val px = argb[sy * srcW + sx]
            (((px ushr 16) and 0xFF) * 0.2126f + ((px ushr 8) and 0xFF) * 0.7152f + (px and 0xFF) * 0.0722f) * (1f / 255f)
        }

    private fun erodeWeightMask(src: FloatArray, w: Int, h: Int, radius: Int, tmp: FloatArray): FloatArray {
        val out = FloatArray(src.size)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var m = src[row + x]
                for (dx in -radius..radius) {
                    val xx = (x + dx).coerceIn(0, w - 1)
                    val v = src[row + xx]; if (v < m) m = v
                }
                tmp[row + x] = m
            }
        }
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var m = tmp[row + x]
                for (dy in -radius..radius) {
                    val yy = (y + dy).coerceIn(0, h - 1)
                    val v = tmp[yy * w + x]; if (v < m) m = v
                }
                out[row + x] = m
            }
        }
        return out
    }

    private fun boxBlur2Pass(src: FloatArray, w: Int, h: Int, radius: Int, tmp: FloatArray): FloatArray {
        val out = FloatArray(src.size)
        boxBlurOnce(src, out, tmp, w, h, radius)
        boxBlurOnce(out, out, tmp, w, h, radius)
        return out
    }

    private fun boxBlurOnce(src: FloatArray, dst: FloatArray, tmp: FloatArray, w: Int, h: Int, radius: Int) {
        val r = radius.coerceIn(1, min(w, h) / 2)
        val inv = 1f / (2 * r + 1).toFloat()
        for (y in 0 until h) {
            val row = y * w
            var sum = src[row] * (r + 1)
            for (dx in 1..r) sum += src[row + dx.coerceAtMost(w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = sum * inv
                val addX = (x + r + 1).coerceAtMost(w - 1)
                val subX = (x - r).coerceAtLeast(0)
                sum += src[row + addX] - src[row + subX]
            }
        }
        for (x in 0 until w) {
            var sum = tmp[x] * (r + 1)
            for (dy in 1..r) sum += tmp[dy.coerceAtMost(h - 1) * w + x]
            for (y in 0 until h) {
                dst[y * w + x] = sum * inv
                val addY = (y + r + 1).coerceAtMost(h - 1)
                val subY = (y - r).coerceAtLeast(0)
                sum += tmp[addY * w + x] - tmp[subY * w + x]
            }
        }
    }
}
