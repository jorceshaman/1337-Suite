package com.danielsapps.suite1337.core.camera.burst

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class LumaPyramidLevel(
    val width: Int,
    val height: Int,
    val data: FloatArray
)

/**
 * Dense tile displacement field (`cand(x + dx, y + dy) ≈ ref(x, y)`).
 */
data class TileMotionField(
    val imageWidth: Int,
    val imageHeight: Int,
    val gridCols: Int,
    val gridRows: Int,
    val tileSize: Int,
    val dx: FloatArray,
    val dy: FloatArray,
    val tileResiduals: FloatArray
) {
    /**
     * Bilinearly interpolates motion offset `(dx, dy)` at full-resolution pixel `(x, y)`
     * across surrounding tile centers.
     */
    fun sampleMotionAt(x: Float, y: Float): Pair<Float, Float> {
        val half = tileSize * 0.5f
        val gx = ((x - half) / tileSize.toFloat()).coerceIn(0f, (gridCols - 1).coerceAtLeast(0).toFloat())
        val gy = ((y - half) / tileSize.toFloat()).coerceIn(0f, (gridRows - 1).coerceAtLeast(0).toFloat())
        val c0 = floor(gx).toInt().coerceIn(0, gridCols - 1)
        val r0 = floor(gy).toInt().coerceIn(0, gridRows - 1)
        val c1 = (c0 + 1).coerceAtMost(gridCols - 1)
        val r1 = (r0 + 1).coerceAtMost(gridRows - 1)
        val fx = gx - c0
        val fy = gy - r0

        val i00 = r0 * gridCols + c0
        val i10 = r0 * gridCols + c1
        val i01 = r1 * gridCols + c0
        val i11 = r1 * gridCols + c1

        val topX = dx[i00] + (dx[i10] - dx[i00]) * fx
        val botX = dx[i01] + (dx[i11] - dx[i01]) * fx
        val topY = dy[i00] + (dy[i10] - dy[i00]) * fx
        val botY = dy[i01] + (dy[i11] - dy[i01]) * fx
        return (topX + (botX - topX) * fy) to (topY + (botY - topY) * fy)
    }

    fun medianShift(): Pair<Float, Float> {
        if (dx.isEmpty()) return 0f to 0f
        val sx = dx.copyOf().also { it.sort() }
        val sy = dy.copyOf().also { it.sort() }
        return sx[sx.size / 2] to sy[sy.size / 2]
    }
}

data class WienerAlignedCandidate(
    val r: FloatArray,
    val g: FloatArray,
    val b: FloatArray,
    val weights: FloatArray
)

/**
 * Integrates `TYPE_GYROSCOPE` angular rates between reference and candidate timestamps into a
 * `3x3` pinhole rotation homography `H = K * R * K^-1` to seed coarse tile matching.
 */
object GyroIntegratedHomography {

    fun buildRotationHomography(
        samples: List<GyroSample>,
        refTimestampNs: Long,
        candTimestampNs: Long,
        focalLengthMm: Float,
        sensorWidthMm: Float,
        imageWidth: Int,
        imageHeight: Int
    ): FloatArray {
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        if (samples.size < 2 || sensorWidthMm <= 0f || focalLengthMm <= 0f || imageWidth <= 0 || imageHeight <= 0) {
            return identity
        }
        val sign = if (candTimestampNs >= refTimestampNs) 1.0 else -1.0
        val sorted = samples.sortedBy { it.timestampNs }
        var rx = 0.0
        var ry = 0.0
        var rz = 0.0
        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            val curr = sorted[i]
            val dt = ((curr.timestampNs - prev.timestampNs).coerceIn(0L, 100_000_000L)) * 1e-9
            rx += 0.5 * (prev.omegaXRadSec + curr.omegaXRadSec) * dt * sign
            ry += 0.5 * (prev.omegaYRadSec + curr.omegaYRadSec) * dt * sign
            rz += 0.5 * (prev.omegaZRadSec + curr.omegaZRadSec) * dt * sign
        }
        val theta = sqrt(rx * rx + ry * ry + rz * rz)
        if (theta < 1e-6 || theta > 0.35) return identity

        // Rodrigues rotation matrix R
        val kx = rx / theta
        val ky = ry / theta
        val kz = rz / theta
        val c = cos(theta)
        val s = sin(theta)
        val v = 1.0 - c
        val r00 = kx * kx * v + c
        val r01 = kx * ky * v - kz * s
        val r02 = kx * kz * v + ky * s
        val r10 = ky * kx * v + kz * s
        val r11 = ky * ky * v + c
        val r12 = ky * kz * v - kx * s
        val r20 = kz * kx * v - ky * s
        val r21 = kz * ky * v + kx * s
        val r22 = kz * kz * v + c

        val fPx = focalLengthMm.toDouble() * imageWidth.toDouble() / sensorWidthMm.toDouble()
        val cx = imageWidth * 0.5
        val cy = imageHeight * 0.5

        // H = K * R * K^-1
        val invF = 1.0 / fPx
        val a00 = r00 + (cx * r20) * invF
        val a01 = r01 + (cx * r21) * invF
        val a02 = fPx * r02 + cx * r22 - cx * a00 - cy * a01
        val a10 = r10 + (cy * r20) * invF
        val a11 = r11 + (cy * r21) * invF
        val a12 = fPx * r12 + cy * r22 - cx * a10 - cy * a11
        val a20 = r20 * invF
        val a21 = r21 * invF
        val a22 = r22 - cx * a20 - cy * a21
        val norm = if (abs(a22) > 1e-6) a22 else 1.0
        return floatArrayOf(
            (a00 / norm).toFloat(), (a01 / norm).toFloat(), (a02 / norm).toFloat(),
            (a10 / norm).toFloat(), (a11 / norm).toFloat(), (a12 / norm).toFloat(),
            (a20 / norm).toFloat(), (a21 / norm).toFloat(), 1f
        )
    }

    fun projectOffset(h: FloatArray, x: Float, y: Float): Pair<Float, Float> {
        val denom = h[6] * x + h[7] * y + h[8]
        if (abs(denom) < 1e-6f) return 0f to 0f
        val px = (h[0] * x + h[1] * y + h[2]) / denom
        val py = (h[3] * x + h[4] * y + h[5]) / denom
        return (px - x).coerceIn(-32f, 32f) to (py - y).coerceIn(-32f, 32f)
    }
}

/**
 * Pure-JVM computational burst alignment engine providing:
 * - Laplacian sharpness scoring & highlight-safe reference frame selection
 * - Multi-level coarse-to-fine pyramid block matching (`16x16` -> `8x8` tiles)
 * - Sub-pixel parabolic SSD refinement
 * - Spatial Wiener / motion-rejection weight estimation to prevent ghosting
 */
object TilePyramidAligner {

    /**
     * Discrete 4-neighbor Laplacian variance (`-4*c + l + r + u + d`) over non-saturated
     * interior pixels (`< 0.96`).
     */
    fun computeLaplacianSharpness(luma: FloatArray, width: Int, height: Int): Float {
        if (width < 3 || height < 3 || luma.size < width * height) return 0f
        var sum = 0.0
        var sumSq = 0.0
        var count = 0L
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val c = luma[row + x]
                if (c < 0.96f) {
                    val lap = -4f * c + luma[row + x - 1] + luma[row + x + 1] +
                        luma[row - width + x] + luma[row + width + x]
                    sum += lap.toDouble()
                    sumSq += (lap * lap).toDouble()
                    count++
                }
            }
        }
        if (count == 0L) return 0f
        val mean = sum / count
        return ((sumSq / count) - mean * mean).coerceAtLeast(0.0).toFloat()
    }

    /**
     * Picks the sharpest reference anchor frame while penalizing heavily highlight-clipped frames.
     */
    fun selectSharpestReferenceIndex(
        sharpnessScores: FloatArray,
        clippedFractions: FloatArray? = null
    ): Int {
        if (sharpnessScores.isEmpty()) return 0
        var bestIdx = 0
        var bestMetric = -1f
        for (i in sharpnessScores.indices) {
            val clip = clippedFractions?.getOrNull(i)?.coerceIn(0f, 1f) ?: 0f
            val clipPenalty = if (clip > 0.20f) 1f - ((clip - 0.20f) * 1.15f).coerceAtMost(0.88f) else 1f
            val metric = sharpnessScores[i].coerceAtLeast(0f) * clipPenalty
            if (metric > bestMetric) {
                bestMetric = metric
                bestIdx = i
            }
        }
        return bestIdx
    }

    fun buildLumaPyramid(luma: FloatArray, width: Int, height: Int): List<LumaPyramidLevel> {
        val levels = ArrayList<LumaPyramidLevel>(4)
        levels.add(LumaPyramidLevel(width, height, luma))
        var curW = width
        var curH = height
        var curData = luma
        val maxLevels = if (min(width, height) >= 256) 4 else 3
        while (levels.size < maxLevels && min(curW, curH) >= 32) {
            val nextW = (curW / 2).coerceAtLeast(8)
            val nextH = (curH / 2).coerceAtLeast(8)
            val next = FloatArray(nextW * nextH)
            for (y in 0 until nextH) {
                val sy = (y * 2).coerceAtMost(curH - 1)
                val sy1 = (sy + 1).coerceAtMost(curH - 1)
                val row0 = sy * curW
                val row1 = sy1 * curW
                val outRow = y * nextW
                for (x in 0 until nextW) {
                    val sx = (x * 2).coerceAtMost(curW - 1)
                    val sx1 = (sx + 1).coerceAtMost(curW - 1)
                    next[outRow + x] = 0.25f * (
                        curData[row0 + sx] + curData[row0 + sx1] +
                            curData[row1 + sx] + curData[row1 + sx1]
                        )
                }
            }
            levels.add(LumaPyramidLevel(nextW, nextH, next))
            curW = nextW
            curH = nextH
            curData = next
        }
        return levels
    }

    /**
     * Coarse-to-fine block matching (`16x16` coarse pyramid tiles -> `8x8` fine tiles) with
     * sub-pixel parabolic SSD refinement and optional gyro rotation homography pre-warping.
     */
    fun alignFrameToReference(
        refLuma: FloatArray,
        candLuma: FloatArray,
        width: Int,
        height: Int,
        initialHomography: FloatArray? = null,
        fineTileSize: Int = 8,
        exposureScaleCandToRef: Float = 1f
    ): TileMotionField {
        val scaledCand = if (abs(exposureScaleCandToRef - 1f) > 0.02f) {
            FloatArray(candLuma.size) { i -> (candLuma[i] * exposureScaleCandToRef).coerceIn(0f, 1.5f) }
        } else candLuma

        val refPyr = buildLumaPyramid(refLuma, width, height)
        val candPyr = buildLumaPyramid(scaledCand, width, height)

        var prevDx: FloatArray? = null
        var prevDy: FloatArray? = null
        var prevCols = 0
        var prevRows = 0
        var prevTileSize = 16
        var lastResiduals = FloatArray(0)

        for (lvlIdx in refPyr.lastIndex downTo 0) {
            val rLvl = refPyr[lvlIdx]
            val cLvl = candPyr[lvlIdx]
            val isFinest = lvlIdx == 0
            val tileSize = if (isFinest) fineTileSize else min(16, max(8, min(rLvl.width, rLvl.height) / 4))
            val searchRadius = if (lvlIdx == refPyr.lastIndex) 4 else if (isFinest) 2 else 3

            val cols = max(1, (rLvl.width + tileSize - 1) / tileSize)
            val rows = max(1, (rLvl.height + tileSize - 1) / tileSize)
            val curDx = FloatArray(cols * rows)
            val curDy = FloatArray(cols * rows)
            val curRes = FloatArray(cols * rows)

            val scaleToFull = width.toFloat() / rLvl.width.toFloat()
            val medPrevDx = if (prevDx != null && prevDx.isNotEmpty()) {
                prevDx.copyOf().also { it.sort() }[prevDx.size / 2]
            } else 0f
            val medPrevDy = if (prevDy != null && prevDy.isNotEmpty()) {
                prevDy.copyOf().also { it.sort() }[prevDy.size / 2]
            } else 0f

            for (tr in 0 until rows) {
                val y0 = tr * tileSize
                val th = min(tileSize, rLvl.height - y0)
                val cy = y0 + th * 0.5f
                for (tc in 0 until cols) {
                    val x0 = tc * tileSize
                    val tw = min(tileSize, rLvl.width - x0)
                    val cx = x0 + tw * 0.5f

                    val seedX: Float
                    val seedY: Float
                    if (prevDx != null && prevDy != null && prevCols > 0 && prevRows > 0) {
                        val pLvl = refPyr[lvlIdx + 1]
                        val scaleX = rLvl.width.toFloat() / pLvl.width.toFloat()
                        val scaleY = rLvl.height.toFloat() / pLvl.height.toFloat()
                        val gx = (cx / scaleX - prevTileSize * 0.5f) / prevTileSize.toFloat()
                        val gy = (cy / scaleY - prevTileSize * 0.5f) / prevTileSize.toFloat()
                        val pc0 = floor(gx).toInt().coerceIn(0, prevCols - 1)
                        val pr0 = floor(gy).toInt().coerceIn(0, prevRows - 1)
                        val pc1 = (pc0 + 1).coerceIn(0, prevCols - 1)
                        val pr1 = (pr0 + 1).coerceIn(0, prevRows - 1)
                        val candidateIndices = intArrayOf(
                            pr0 * prevCols + pc0,
                            pr0 * prevCols + pc1,
                            pr1 * prevCols + pc0,
                            pr1 * prevCols + pc1
                        )
                        var bestSeedX = medPrevDx * scaleX
                        var bestSeedY = medPrevDy * scaleY
                        var bestSeedCost = computeTileSsd(rLvl, cLvl, x0, y0, tw, th, bestSeedX.roundToInt(), bestSeedY.roundToInt())
                        for (pIdx in candidateIndices) {
                            val candSx = prevDx[pIdx] * scaleX
                            val candSy = prevDy[pIdx] * scaleY
                            val cCost = computeTileSsd(rLvl, cLvl, x0, y0, tw, th, candSx.roundToInt(), candSy.roundToInt())
                            if (cCost < bestSeedCost) {
                                bestSeedCost = cCost
                                bestSeedX = candSx
                                bestSeedY = candSy
                            }
                        }
                        seedX = bestSeedX
                        seedY = bestSeedY
                    } else if (initialHomography != null) {
                        val (hx, hy) = GyroIntegratedHomography.projectOffset(
                            initialHomography,
                            cx * scaleToFull,
                            cy * scaleToFull
                        )
                        seedX = hx / scaleToFull
                        seedY = hy / scaleToFull
                    } else {
                        seedX = 0f
                        seedY = 0f
                    }

                    val baseDx = seedX.roundToInt()
                    val baseDy = seedY.roundToInt()
                    val diam = searchRadius * 2 + 1
                    val costGrid = FloatArray(diam * diam)

                    var bestIx = baseDx
                    var bestIy = baseIySafe(baseDy)
                    var bestCost = Float.MAX_VALUE
                    var bestGx = searchRadius
                    var bestGy = searchRadius

                    for (oy in -searchRadius..searchRadius) {
                        val dyTry = baseDy + oy
                        for (ox in -searchRadius..searchRadius) {
                            val dxTry = baseDx + ox
                            val cost = computeTileSsd(rLvl, cLvl, x0, y0, tw, th, dxTry, dyTry)
                            costGrid[(oy + searchRadius) * diam + (ox + searchRadius)] = cost
                            if (cost < bestCost) {
                                bestCost = cost
                                bestIx = dxTry
                                bestIy = dyTry
                                bestGx = ox + searchRadius
                                bestGy = oy + searchRadius
                            }
                        }
                    }

                    var subDx = bestIx.toFloat()
                    var subDy = bestIy.toFloat()
                    if (isFinest && bestGx in 1 until diam - 1) {
                        val cL = costGrid[bestGy * diam + bestGx - 1]
                        val cC = costGrid[bestGy * diam + bestGx]
                        val cR = costGrid[bestGy * diam + bestGx + 1]
                        subDx += parabolicOffset(cL, cC, cR)
                    }
                    if (isFinest && bestGy in 1 until diam - 1) {
                        val cU = costGrid[(bestGy - 1) * diam + bestGx]
                        val cC = costGrid[bestGy * diam + bestGx]
                        val cD = costGrid[(bestGy + 1) * diam + bestGx]
                        subDy += parabolicOffset(cU, cC, cD)
                    }

                    val idx = tr * cols + tc
                    curDx[idx] = subDx
                    curDy[idx] = subDy
                    curRes[idx] = bestCost / (tw * th).coerceAtLeast(1)
                }
            }

            if (isFinest) {
                // Fine-level sub-pixel polish around continuous bilinear candidate when initial match is within 1px
                val refinedDx = curDx.copyOf()
                val refinedDy = curDy.copyOf()
                val refinedRes = curRes.copyOf()
                for (tr in 0 until rows) {
                    val y0 = tr * tileSize
                    val th = min(tileSize, rLvl.height - y0)
                    for (tc in 0 until cols) {
                        val x0 = tc * tileSize
                        val tw = min(tileSize, rLvl.width - x0)
                        val idx = tr * cols + tc
                        val base = refinedDx[idx] to refinedDy[idx]
                        val (fx, fy, mse) = refineSubPixelBilinear(rLvl, cLvl, x0, y0, tw, th, base.first, base.second)
                        refinedDx[idx] = fx
                        refinedDy[idx] = fy
                        refinedRes[idx] = mse
                    }
                }
                return TileMotionField(
                    imageWidth = width,
                    imageHeight = height,
                    gridCols = cols,
                    gridRows = rows,
                    tileSize = tileSize,
                    dx = refinedDx,
                    dy = refinedDy,
                    tileResiduals = refinedRes
                )
            }

            prevDx = curDx
            prevDy = curDy
            prevCols = cols
            prevRows = rows
            prevTileSize = tileSize
            lastResiduals = curRes
        }

        return TileMotionField(width, height, prevCols.coerceAtLeast(1), prevRows.coerceAtLeast(1), prevTileSize, prevDx ?: FloatArray(1), prevDy ?: FloatArray(1), lastResiduals)
    }

    /**
     * Bilinearly warps [candidate] into [reference] coordinates using [motionField] and computes
     * per-pixel Wiener / motion-rejection weights so moving subjects get `w -> 0` (no ghosting)
     * while static noisy regions get `w -> 1` (temporal denoising).
     */
    fun warpAndComputeWienerWeights(
        reference: PlanarRgbFrame,
        candidate: PlanarRgbFrame,
        motionField: TileMotionField,
        exposureScaleCandToRef: Float = 1f,
        sigmaNoise: Float = 0.025f,
        ghostStrength: Float = 14f,
        patchRadius: Int = 2
    ): WienerAlignedCandidate {
        val w = reference.width
        val h = reference.height
        val n = w * h
        val warR = FloatArray(n)
        val warG = FloatArray(n)
        val warB = FloatArray(n)
        val diffSq = FloatArray(n)
        val (globalDx, globalDy) = motionField.medianShift()
        val maxDrift = 3.0f + 0.004f * max(w, h)
        val maxDriftSq = maxDrift * maxDrift
        val coherence = FloatArray(n)

        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val (dx, dy) = motionField.sampleMotionAt(x.toFloat(), y.toFloat())
                val sx = (x + dx).coerceIn(0f, (w - 1).toFloat())
                val sy = (y + dy).coerceIn(0f, (h - 1).toFloat())
                val r = sampleBilinear(candidate.r, w, h, sx, sy) * exposureScaleCandToRef
                val g = sampleBilinear(candidate.g, w, h, sx, sy) * exposureScaleCandToRef
                val b = sampleBilinear(candidate.b, w, h, sx, sy) * exposureScaleCandToRef
                val idx = rowOff + x
                warR[idx] = r
                warG[idx] = g
                warB[idx] = b
                val dr = r - reference.r[idx]
                val dg = g - reference.g[idx]
                val db = b - reference.b[idx]
                var dSq = (dr * dr + dg * dg + db * db) * (1f / 3f)
                val driftSq = (dx - globalDx) * (dx - globalDx) + (dy - globalDy) * (dy - globalDy)
                if (driftSq > maxDriftSq) {
                    val gsx = (x + globalDx).coerceIn(0f, (w - 1).toFloat())
                    val gsy = (y + globalDy).coerceIn(0f, (h - 1).toFloat())
                    val gdr = sampleBilinear(candidate.r, w, h, gsx, gsy) * exposureScaleCandToRef - reference.r[idx]
                    val gdg = sampleBilinear(candidate.g, w, h, gsx, gsy) * exposureScaleCandToRef - reference.g[idx]
                    val gdb = sampleBilinear(candidate.b, w, h, gsx, gsy) * exposureScaleCandToRef - reference.b[idx]
                    dSq = max(dSq, (gdr * gdr + gdg * gdg + gdb * gdb) * (1f / 3f))
                }
                val ratio = driftSq / maxDriftSq
                coherence[idx] = if (driftSq <= maxDriftSq * 0.25f) 1f else 1f / (1f + ratio * ratio)
                diffSq[idx] = dSq
            }
        }

        val sigmaSq = (sigmaNoise * sigmaNoise).coerceAtLeast(1e-6f)
        val gradTolSq = FloatArray(n)
        for (y in 0 until h) {
            val rowOff = y * w
            val yU = (y - 1).coerceAtLeast(0) * w
            val yD = (y + 1).coerceAtMost(h - 1) * w
            for (x in 0 until w) {
                val xL = (x - 1).coerceAtLeast(0)
                val xR = (x + 1).coerceAtMost(w - 1)
                val c = reference.g[rowOff + x]
                val l = reference.g[rowOff + xL]
                val r = reference.g[rowOff + xR]
                val u = reference.g[yU + x]
                val d = reference.g[yD + x]
                val gX = 0.5f * abs(r - l)
                val gY = 0.5f * abs(d - u)
                val curv = abs(4f * c - l - r - u - d)
                // Account for sub-pixel alignment jitter (1st derivative) and bilinear peak attenuation (2nd derivative)
                val tol = 0.65f * (gX + gY) + 0.35f * curv
                gradTolSq[rowOff + x] = tol * tol
            }
        }
        val weights = FloatArray(n)
        val rad = patchRadius.coerceIn(1, 3)
        // Separable box-mean of local residual energy and edge tolerance for crisp motion-mask cohesion
        val tmpH = FloatArray(n)
        val tmpG = FloatArray(n)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                var sum = 0f
                var sumG = 0f
                var cnt = 0
                for (kx in -rad..rad) {
                    val xx = x + kx
                    if (xx in 0 until w) {
                        sum += diffSq[rowOff + xx]
                        sumG += gradTolSq[rowOff + xx]
                        cnt++
                    }
                }
                val inv = 1f / cnt.coerceAtLeast(1)
                tmpH[rowOff + x] = sum * inv
                tmpG[rowOff + x] = sumG * inv
            }
        }
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                var sum = 0f
                var sumG = 0f
                var cnt = 0
                for (ky in -rad..rad) {
                    val yy = y + ky
                    if (yy in 0 until h) {
                        sum += tmpH[yy * w + x]
                        sumG += tmpG[yy * w + x]
                        cnt++
                    }
                }
                val inv = 1f / cnt.coerceAtLeast(1)
                val localErrSq = sum * inv
                val localSigmaSq = sigmaSq + sumG * inv
                val excess = (localErrSq - localSigmaSq).coerceAtLeast(0f)
                weights[rowOff + x] = ((localSigmaSq / (localSigmaSq + ghostStrength * excess)) * coherence[rowOff + x]).coerceIn(0f, 1f)
            }
        }
        return WienerAlignedCandidate(warR, warG, warB, weights)
    }

    internal fun sampleBilinear(plane: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, (w - 1).toFloat())
        val cy = y.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(cx).toInt().coerceIn(0, w - 1)
        val y0 = floor(cy).toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)
        val fx = cx - x0
        val fy = cy - y0
        val top = plane[y0 * w + x0] + (plane[y0 * w + x1] - plane[y0 * w + x0]) * fx
        val bot = plane[y1 * w + x0] + (plane[y1 * w + x1] - plane[y1 * w + x0]) * fx
        return top + (bot - top) * fy
    }

    private fun computeTileSsd(
        ref: LumaPyramidLevel,
        cand: LumaPyramidLevel,
        x0: Int,
        y0: Int,
        tw: Int,
        th: Int,
        dx: Int,
        dy: Int
    ): Float {
        var sum = 0f
        var cnt = 0
        for (ty in 0 until th) {
            val ry = y0 + ty
            val cy = (ry + dy).coerceIn(0, cand.height - 1)
            val rRow = ry * ref.width
            val cRow = cy * cand.width
            for (tx in 0 until tw) {
                val rx = x0 + tx
                val cx = (rx + dx).coerceIn(0, cand.width - 1)
                val d = cand.data[cRow + cx] - ref.data[rRow + rx]
                sum += d * d
                cnt++
            }
        }
        return if (cnt > 0) sum else Float.MAX_VALUE
    }

    /**
     * Sub-pixel parabolic refinement around integer minimum `(cL, cC, cR)`.
     * Returns offset in `[-0.75f, +0.75f]`.
     */
    internal fun parabolicOffset(cLeft: Float, cCenter: Float, cRight: Float): Float {
        val denom = 2f * (cLeft - 2f * cCenter + cRight)
        if (denom <= 1e-7f) return 0f
        return ((cLeft - cRight) / denom).coerceIn(-0.75f, 0.75f)
    }

    private fun refineSubPixelBilinear(
        ref: LumaPyramidLevel,
        cand: LumaPyramidLevel,
        x0: Int,
        y0: Int,
        tw: Int,
        th: Int,
        initDx: Float,
        initDy: Float
    ): Triple<Float, Float, Float> {
        var bestDx = initDx
        var bestDy = initDy
        var bestSsd = tileBilinearSsd(ref, cand, x0, y0, tw, th, initDx, initDy)
        val step = 0.25f
        val dL = tileBilinearSsd(ref, cand, x0, y0, tw, th, bestDx - step, bestDy)
        val dR = tileBilinearSsd(ref, cand, x0, y0, tw, th, bestDx + step, bestDy)
        val offX = parabolicOffset(dL, bestSsd, dR) * step
        bestDx += offX
        val cAfterX = tileBilinearSsd(ref, cand, x0, y0, tw, th, bestDx, bestDy)
        if (cAfterX < bestSsd) {
            bestSsd = cAfterX
        } else {
            bestDx = initDx
        }
        val dU = tileBilinearSsd(ref, cand, x0, y0, tw, th, bestDx, bestDy - step)
        val dD = tileBilinearSsd(ref, cand, x0, y0, tw, th, bestDx, bestDy + step)
        val offY = parabolicOffset(dU, bestSsd, dD) * step
        bestDy += offY
        val cAfterY = tileBilinearSsd(ref, cand, x0, y0, tw, th, bestDx, bestDy)
        if (cAfterY < bestSsd) {
            bestSsd = cAfterY
        } else {
            bestDy = initDy
        }
        return Triple(bestDx, bestDy, bestSsd / (tw * th).coerceAtLeast(1))
    }

    private fun tileBilinearSsd(
        ref: LumaPyramidLevel,
        cand: LumaPyramidLevel,
        x0: Int,
        y0: Int,
        tw: Int,
        th: Int,
        dx: Float,
        dy: Float
    ): Float {
        var sum = 0f
        for (ty in 0 until th) {
            val ry = y0 + ty
            val rRow = ry * ref.width
            val sy = ry + dy
            for (tx in 0 until tw) {
                val rx = x0 + tx
                val sx = rx + dx
                val d = sampleBilinear(cand.data, cand.width, cand.height, sx, sy) - ref.data[rRow + rx]
                sum += d * d
            }
        }
        return sum
    }

    private fun baseIySafe(value: Int): Int = value
}
