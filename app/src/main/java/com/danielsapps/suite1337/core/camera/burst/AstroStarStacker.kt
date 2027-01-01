package com.danielsapps.suite1337.core.camera.burst

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class StarCentroid(
    val x: Float,
    val y: Float,
    val flux: Float
)

/**
 * 2D rigid similarity transform (pure rotation + translation for Earth's sidereal motion)
 * mapping reference coordinates `(rx, ry)` into candidate frame coordinates `(cx, cy)`:
 * `cx = cos(theta) * rx - sin(theta) * ry + tx`
 * `cy = sin(theta) * rx + cos(theta) * ry + ty`
 */
data class Rigid2dTransform(
    val thetaRad: Double,
    val tx: Double,
    val ty: Double,
    val inlierCount: Int = 0,
    val rmsErrorPx: Double = 0.0
) {
    private val c = cos(thetaRad)
    private val s = sin(thetaRad)

    fun mapRefToCand(rx: Float, ry: Float): Pair<Float, Float> {
        val cx = c * rx - s * ry + tx
        val cy = s * rx + c * ry + ty
        return cx.toFloat() to cy.toFloat()
    }

    val thetaDeg: Double get() = Math.toDegrees(thetaRad)

    companion object {
        val IDENTITY = Rigid2dTransform(0.0, 0.0, 0.0, 0, 0.0)
    }
}

/**
 * Pure-JVM Astrophotography tripod stacker:
 * - Suppresses isolated single-pixel dark-current hot pixels without erasing real star PSFs
 * - Detects sub-pixel intensity-weighted star centroids above background median + MAD noise
 * - Recovers Earth's sidereal rotation + translation via pair-distance RANSAC + 2D Kabsch refit
 * - Stacks `8`-`24` aligned long exposures with asymmetric trimmed-mean / median rejection to
 *   eliminate airplane and satellite streaks
 */
object AstroStarStacker {

    /**
     * Suppresses isolated single-pixel dark-current hot pixels in-place across R, G, and B planes
     * while preserving genuine multi-pixel (`2x2+`) star PSFs.
     */
    fun suppressHotPixels(
        frame: PlanarRgbFrame,
        thresholdDelta: Float = 0.14f,
        neighborRatio: Float = 2.1f
    ) {
        suppressHotPixelsInPlane(frame.r, frame.width, frame.height, thresholdDelta, neighborRatio)
        suppressHotPixelsInPlane(frame.g, frame.width, frame.height, thresholdDelta, neighborRatio)
        suppressHotPixelsInPlane(frame.b, frame.width, frame.height, thresholdDelta, neighborRatio)
    }

    private fun suppressHotPixelsInPlane(
        plane: FloatArray,
        w: Int,
        h: Int,
        thresholdDelta: Float,
        neighborRatio: Float
    ) {
        if (w < 3 || h < 3) return
        val copy = plane.copyOf()
        val neighbors = FloatArray(8)
        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val idx = rowOff + x
                val center = copy[idx]
                if (center < thresholdDelta) continue
                neighbors[0] = copy[idx - w - 1]
                neighbors[1] = copy[idx - w]
                neighbors[2] = copy[idx - w + 1]
                neighbors[3] = copy[idx - 1]
                neighbors[4] = copy[idx + 1]
                neighbors[5] = copy[idx + w - 1]
                neighbors[6] = copy[idx + w]
                neighbors[7] = copy[idx + w + 1]
                neighbors.sort()
                val median = 0.5f * (neighbors[3] + neighbors[4])
                val secondHighest = neighbors[6]
                val maxNeighbor = neighbors[7]
                // Real stars illuminate >= 2 neighbors; hot pixels spike far above even the brightest neighbor.
                val isolatedSpike = (center - median > thresholdDelta) &&
                    (center > max(secondHighest * neighborRatio, maxNeighbor * 1.45f) + 0.04f)
                if (isolatedSpike) {
                    plane[idx] = median
                }
            }
        }
    }

    /**
     * Detects up to [maxStars] isolated point-source stars using sky median + MAD noise threshold
     * and computes background-subtracted `5x5` intensity-weighted sub-pixel centroids.
     */
    fun detectStarCentroids(
        luma: FloatArray,
        width: Int,
        height: Int,
        maxStars: Int = 64
    ): List<StarCentroid> {
        if (width < 12 || height < 12 || luma.size < width * height) return emptyList()
        val (bgMedian, sigma) = estimateSkyBackgroundAndMad(luma, width, height)
        val peakThreshold = bgMedian + max(0.06f, sigma * 4.0f)

        val candidates = ArrayList<StarCentroid>(maxStars * 2)
        val border = 3
        for (y in border until height - border) {
            val rowOff = y * width
            for (x in border until width - border) {
                val idx = rowOff + x
                val c = luma[idx]
                if (c < peakThreshold) continue
                // Enforce strict 3x3 local maximum (allowing ties on right/bottom to pick once)
                var isPeak = true
                for (ky in -1..1) {
                    val kr = (y + ky) * width
                    for (kx in -1..1) {
                        if (kx == 0 && ky == 0) continue
                        val nb = luma[kr + x + kx]
                        if (nb > c || (nb == c && (ky < 0 || (ky == 0 && kx < 0)))) {
                            isPeak = false
                            break
                        }
                    }
                    if (!isPeak) break
                }
                if (!isPeak) continue

                // Reject flat elongated streaks: compare peak neighborhood support to isotropic star PSF
                val horizSupport = (luma[idx - 2] + luma[idx + 2] - 2f * bgMedian).coerceAtLeast(0f)
                val vertSupport = (luma[idx - 2 * width] + luma[idx + 2 * width] - 2f * bgMedian).coerceAtLeast(0f)
                val diag1Support = (luma[idx - 2 * width - 2] + luma[idx + 2 * width + 2] - 2f * bgMedian).coerceAtLeast(0f)
                val diag2Support = (luma[idx - 2 * width + 2] + luma[idx + 2 * width - 2] - 2f * bgMedian).coerceAtLeast(0f)
                val maxWing = max(max(horizSupport, vertSupport), max(diag1Support, diag2Support))
                val minWing = min(min(horizSupport, vertSupport), min(diag1Support, diag2Support))
                if (maxWing > (c - bgMedian) * 0.90f && maxWing > minWing * 4.5f + 0.08f) continue

                // 5x5 background-subtracted intensity-weighted centroid
                var sumW = 0.0
                var sumX = 0.0
                var sumY = 0.0
                for (ky in -2..2) {
                    val py = y + ky
                    val kr = py * width
                    for (kx in -2..2) {
                        val px = x + kx
                        val excess = (luma[kr + px] - bgMedian).toDouble()
                        if (excess > sigma * 1.2) {
                            sumW += excess
                            sumX += excess * px
                            sumY += excess * py
                        }
                    }
                }
                if (sumW > 0.0) {
                    candidates.add(StarCentroid((sumX / sumW).toFloat(), (sumY / sumW).toFloat(), sumW.toFloat()))
                }
            }
        }

        if (candidates.isEmpty()) return emptyList()
        // Greedy non-maximum suppression within 6 px keeping brightest stars
        candidates.sortByDescending { it.flux }
        val kept = ArrayList<StarCentroid>(min(maxStars, candidates.size))
        for (star in candidates) {
            if (kept.size >= maxStars) break
            var tooClose = false
            for (prev in kept) {
                val dx = star.x - prev.x
                val dy = star.y - prev.y
                if (dx * dx + dy * dy < 36f) {
                    tooClose = true
                    break
                }
            }
            if (!tooClose) kept.add(star)
        }
        return kept
    }

    /**
     * Matches two star catalogs via rotation/translation-invariant pairwise distance indexing +
     * consensus inlier scoring + closed-form 2D Kabsch least-squares refinement.
     */
    fun estimateStarRigidTransform(
        refStars: List<StarCentroid>,
        candStars: List<StarCentroid>,
        width: Int,
        height: Int,
        inlierTolerancePx: Double = 2.2
    ): Rigid2dTransform {
        if (refStars.size < 2 || candStars.size < 2) return Rigid2dTransform.IDENTITY
        val refSubset = refStars.sortedByDescending { it.flux }.take(24)
        val candSubset = candStars.sortedByDescending { it.flux }.take(28)

        val minDist = max(10.0, min(width, height) * 0.06)
        val refPairs = buildSortedPairs(refSubset, minDist)
        val candPairs = buildSortedPairs(candSubset, minDist)
        if (refPairs.isEmpty() || candPairs.isEmpty()) return Rigid2dTransform.IDENTITY

        val tolSq = inlierTolerancePx * inlierTolerancePx
        var bestInliers = 0
        var bestRms = Double.MAX_VALUE
        var bestPairs: List<Pair<StarCentroid, StarCentroid>> = emptyList()
        var bestHypothesis = Rigid2dTransform.IDENTITY

        // Limit pair scan symmetrically for predictable mobile runtime
        val maxRefPairs = min(refPairs.size, 140)
        val refStep = max(1, refPairs.size / maxRefPairs)
        var jStart = 0
        var rpIdx = 0
        while (rpIdx < refPairs.size) {
            val rp = refPairs[rpIdx]
            rpIdx += refStep
            val distTol = max(1.8, rp.dist * 0.025)
            while (jStart < candPairs.size && candPairs[jStart].dist < rp.dist - distTol) {
                jStart++
            }
            var j = jStart
            var tested = 0
            while (j < candPairs.size && candPairs[j].dist <= rp.dist + distTol && tested < 30) {
                val cp = candPairs[j]
                j++
                tested++
                // Evaluate both endpoint orientations (a->c, b->d) and (a->d, b->c)
                for (flip in 0..1) {
                    val p0 = rp.a
                    val p1 = rp.b
                    val q0 = if (flip == 0) cp.a else cp.b
                    val q1 = if (flip == 0) cp.b else cp.a
                    val hyp = transformFromTwoPairs(p0, p1, q0, q1)
                    // Reject unrealistic huge rotations between consecutive burst frames (> 35 deg)
                    if (abs(hyp.thetaDeg) > 35.0) continue

                    val (inliers, rms) = collectInliers(refStars, candStars, hyp, tolSq)
                    if (inliers.size > bestInliers || (inliers.size == bestInliers && rms < bestRms)) {
                        bestInliers = inliers.size
                        bestRms = rms
                        bestPairs = inliers
                        bestHypothesis = hyp.copy(inlierCount = inliers.size, rmsErrorPx = rms)
                    }
                }
            }
        }

        if (bestPairs.size < 3) return bestHypothesis
        val refined = refineKabsch2d(bestPairs)
        val (refinedInliers, refinedRms) = collectInliers(refStars, candStars, refined, tolSq)
        return if (refinedInliers.size >= bestInliers) {
            refined.copy(inlierCount = refinedInliers.size, rmsErrorPx = refinedRms)
        } else {
            bestHypothesis
        }
    }

    /**
     * Constant-memory streaming stacker reading from [BurstStreamingSpillStore]:
     * - Pass 1 keeps only `ref` + 1 reusable candidate buffer to recover 2D rigid star transforms.
     * - Pass 2 reads only the needed bounded horizontal strip (`with 1-row hot-pixel halo`) per
     *   frame across output strips of `64` rows, avoiding loading `8`-`24` full frames into RAM.
     */
    fun stackStarAlignedFromSpillStore(
        store: BurstStreamingSpillStore,
        frameCount: Int,
        referenceIndex: Int = 0,
        suppressHotPixelsEnabled: Boolean = true,
        checkPauseOrCancel: (() -> Unit)? = null,
        onProgress: ((Int) -> Unit)? = null
    ): Pair<PlanarRgbFrame, List<Rigid2dTransform>> {
        require(frameCount > 0) { "At least one frame required for astro stacking." }
        val refIdx = referenceIndex.coerceIn(0, frameCount - 1)
        checkPauseOrCancel?.invoke()
        val ref = store.readFrameInto(refIdx).copyOf()
        val w = ref.width
        val h = ref.height
        val n = w * h
        if (suppressHotPixelsEnabled) suppressHotPixels(ref)
        val refStars = detectStarCentroids(ref.extractLumaOrGreen(), w, h)

        val transforms = ArrayList<Rigid2dTransform>(frameCount)
        var reusableCand: PlanarRgbFrame? = null
        for (i in 0 until frameCount) {
            checkPauseOrCancel?.invoke()
            if (i == refIdx) {
                transforms.add(Rigid2dTransform.IDENTITY)
            } else {
                val cand = store.readFrameInto(i, reusableCand).also { reusableCand = it }
                if (suppressHotPixelsEnabled) suppressHotPixels(cand)
                val candStars = detectStarCentroids(cand.extractLumaOrGreen(), w, h)
                transforms.add(estimateStarRigidTransform(refStars, candStars, w, h))
            }
            onProgress?.invoke(((i + 1) * 35) / frameCount)
        }
        reusableCand = null

        val outR = FloatArray(n)
        val outG = FloatArray(n)
        val outB = FloatArray(n)
        val stripRows = 16
        var y0 = 0
        while (y0 < h) {
            checkPauseOrCancel?.invoke()
            val yEnd = min(h, y0 + stripRows)
            val sH = yEnd - y0
            val stripCount = sH * w
            val samplesR = FloatArray(frameCount * stripCount)
            val samplesG = FloatArray(frameCount * stripCount)
            val samplesB = FloatArray(frameCount * stripCount)
            val validCounts = IntArray(stripCount)

            for (fi in 0 until frameCount) {
                val xf = transforms[fi]
                val (_, cy0) = xf.mapRefToCand(0f, y0.toFloat())
                val (_, cy1) = xf.mapRefToCand((w - 1).toFloat(), y0.toFloat())
                val (_, cy2) = xf.mapRefToCand(0f, (yEnd - 1).toFloat())
                val (_, cy3) = xf.mapRefToCand((w - 1).toFloat(), (yEnd - 1).toFloat())
                val rawMinY = floorMin(cy0, cy1, cy2, cy3) - 2
                val rawMaxY = ceilMax(cy0, cy1, cy2, cy3) + 2
                val readStart = rawMinY.coerceIn(0, h - 1)
                val readEnd = rawMaxY.coerceIn(readStart, h - 1)
                val readRows = readEnd - readStart + 1
                val srcStrip = store.readHorizontalStrip(fi, readStart, readRows)
                if (suppressHotPixelsEnabled && readRows >= 3) suppressHotPixels(srcStrip)
                for (ly in 0 until sH) {
                    val absY = y0 + ly
                    val baseDst = ly * w
                    for (x in 0 until w) {
                        val (cx, cy) = xf.mapRefToCand(x.toFloat(), absY.toFloat())
                        if (cx in 0f..(w - 1).toFloat() && cy in readStart.toFloat()..readEnd.toFloat()) {
                            val localY = cy - readStart
                            val pIdx = baseDst + x
                            val vc = validCounts[pIdx]
                            samplesR[pIdx * frameCount + vc] = TilePyramidAligner.sampleBilinear(srcStrip.r, w, readRows, cx, localY)
                            samplesG[pIdx * frameCount + vc] = TilePyramidAligner.sampleBilinear(srcStrip.g, w, readRows, cx, localY)
                            samplesB[pIdx * frameCount + vc] = TilePyramidAligner.sampleBilinear(srcStrip.b, w, readRows, cx, localY)
                            validCounts[pIdx] = vc + 1
                        }
                    }
                }
            }

            val rowBufR = FloatArray(frameCount)
            val rowBufG = FloatArray(frameCount)
            val rowBufB = FloatArray(frameCount)
            for (ly in 0 until sH) {
                val absY = y0 + ly
                val outOff = absY * w
                val locOff = ly * w
                for (x in 0 until w) {
                    val pIdx = locOff + x
                    val vc = validCounts[pIdx]
                    val dstIdx = outOff + x
                    if (vc == 0) {
                        outR[dstIdx] = ref.r[dstIdx]; outG[dstIdx] = ref.g[dstIdx]; outB[dstIdx] = ref.b[dstIdx]
                    } else {
                        val base = pIdx * frameCount
                        System.arraycopy(samplesR, base, rowBufR, 0, vc)
                        System.arraycopy(samplesG, base, rowBufG, 0, vc)
                        System.arraycopy(samplesB, base, rowBufB, 0, vc)
                        outR[dstIdx] = asymmetricTrimmedMean(rowBufR, vc)
                        outG[dstIdx] = asymmetricTrimmedMean(rowBufG, vc)
                        outB[dstIdx] = asymmetricTrimmedMean(rowBufB, vc)
                    }
                }
            }
            y0 = yEnd
            onProgress?.invoke(35 + (yEnd * 65) / h)
        }
        return PlanarRgbFrame(w, h, outR, outG, outB, timestampNs = ref.timestampNs) to transforms
    }

    private fun floorMin(a: Float, b: Float, c: Float, d: Float): Int =
        kotlin.math.floor(min(min(a, b), min(c, d))).toInt()

    private fun ceilMax(a: Float, b: Float, c: Float, d: Float): Int =
        kotlin.math.ceil(max(max(a, b), max(c, d))).toInt()

    /**
     * Aligns and stacks `8`-`24` long exposures with dark-current hot-pixel suppression and
     * asymmetric trimmed-mean / median stacking to reject airplane and satellite streaks.
     */
    fun stackStarAlignedFrames(
        frames: List<PlanarRgbFrame>,
        referenceIndex: Int = 0,
        suppressHotPixelsEnabled: Boolean = true,
        onProgress: ((Int) -> Unit)? = null
    ): Pair<PlanarRgbFrame, List<Rigid2dTransform>> {
        require(frames.isNotEmpty()) { "At least one frame required for astro stacking." }
        val refIdx = referenceIndex.coerceIn(0, frames.lastIndex)
        val ref = frames[refIdx].copyOf()
        val w = ref.width
        val h = ref.height
        val n = w * h

        if (suppressHotPixelsEnabled) suppressHotPixels(ref)
        val refStars = detectStarCentroids(ref.extractLumaOrGreen(), w, h)

        val cleanedFrames = ArrayList<PlanarRgbFrame>(frames.size)
        val transforms = ArrayList<Rigid2dTransform>(frames.size)
        for (i in frames.indices) {
            if (i == refIdx) {
                cleanedFrames.add(ref)
                transforms.add(Rigid2dTransform.IDENTITY)
            } else {
                val cand = frames[i].copyOf()
                if (suppressHotPixelsEnabled) suppressHotPixels(cand)
                val candStars = detectStarCentroids(cand.extractLumaOrGreen(), w, h)
                val xform = estimateStarRigidTransform(refStars, candStars, w, h)
                cleanedFrames.add(cand)
                transforms.add(xform)
            }
            onProgress?.invoke(((i + 1) * 35) / frames.size)
        }

        val count = cleanedFrames.size
        val outR = FloatArray(n)
        val outG = FloatArray(n)
        val outB = FloatArray(n)
        val scratchR = FloatArray(count)
        val scratchG = FloatArray(count)
        val scratchB = FloatArray(count)

        val stripRows = 32
        var y0 = 0
        while (y0 < h) {
            val yEnd = min(h, y0 + stripRows)
            for (y in y0 until yEnd) {
                val rowOff = y * w
                for (x in 0 until w) {
                    var valid = 0
                    for (fi in 0 until count) {
                        val xf = transforms[fi]
                        val (cx, cy) = xf.mapRefToCand(x.toFloat(), y.toFloat())
                        if (cx in 0f..(w - 1).toFloat() && cy in 0f..(h - 1).toFloat()) {
                            val cf = cleanedFrames[fi]
                            scratchR[valid] = TilePyramidAligner.sampleBilinear(cf.r, w, h, cx, cy)
                            scratchG[valid] = TilePyramidAligner.sampleBilinear(cf.g, w, h, cx, cy)
                            scratchB[valid] = TilePyramidAligner.sampleBilinear(cf.b, w, h, cx, cy)
                            valid++
                        }
                    }
                    val idx = rowOff + x
                    if (valid == 0) {
                        outR[idx] = ref.r[idx]
                        outG[idx] = ref.g[idx]
                        outB[idx] = ref.b[idx]
                    } else {
                        outR[idx] = asymmetricTrimmedMean(scratchR, valid)
                        outG[idx] = asymmetricTrimmedMean(scratchG, valid)
                        outB[idx] = asymmetricTrimmedMean(scratchB, valid)
                    }
                }
            }
            y0 = yEnd
            onProgress?.invoke(35 + (yEnd * 65) / h)
        }

        return PlanarRgbFrame(w, h, outR, outG, outB, timestampNs = ref.timestampNs) to transforms
    }

    /**
     * Trims the lowest `15%` and highest `30%` of samples (or pure median for `<= 4` samples)
     * so bright airplane/satellite streaks disappear without raising sky noise floor.
     */
    internal fun asymmetricTrimmedMean(buf: FloatArray, count: Int): Float {
        if (count <= 0) return 0f
        if (count == 1) return buf[0]
        buf.sort(0, count)
        if (count <= 4) {
            val mid = count ushr 1
            return if ((count and 1) == 1) buf[mid] else 0.5f * (buf[mid - 1] + buf[mid])
        }
        val trimLow = (count * 0.15f).toInt()
        val trimHigh = max(1, (count * 0.30f).toInt())
        val lo = trimLow.coerceIn(0, count - 1)
        val hi = (count - trimHigh).coerceIn(lo + 1, count)
        var sum = 0f
        for (i in lo until hi) sum += buf[i]
        return sum / (hi - lo).toFloat()
    }

    private fun estimateSkyBackgroundAndMad(luma: FloatArray, w: Int, h: Int): Pair<Float, Float> {
        val total = w * h
        val step = max(1, total / 4096)
        val samples = FloatArray((total + step - 1) / step)
        var sc = 0
        var i = 0
        while (i < total && sc < samples.size) {
            samples[sc++] = luma[i]
            i += step
        }
        samples.sort(0, sc)
        val median = samples[sc / 2]
        val absDev = FloatArray(sc) { k -> abs(samples[k] - median) }
        absDev.sort()
        val mad = absDev[sc / 2]
        // 1.4826 converts MAD to Gaussian sigma
        return median to (mad * 1.4826f).coerceAtLeast(0.008f)
    }

    private data class StarPair(val a: StarCentroid, val b: StarCentroid, val dist: Double)

    private fun buildSortedPairs(stars: List<StarCentroid>, minDist: Double): List<StarPair> {
        val pairs = ArrayList<StarPair>(stars.size * (stars.size - 1) / 2)
        for (i in stars.indices) {
            val a = stars[i]
            for (j in i + 1 until stars.size) {
                val b = stars[j]
                val d = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
                if (d >= minDist) pairs.add(StarPair(a, b, d))
            }
        }
        pairs.sortBy { it.dist }
        return pairs
    }

    private fun transformFromTwoPairs(
        p0: StarCentroid,
        p1: StarCentroid,
        q0: StarCentroid,
        q1: StarCentroid
    ): Rigid2dTransform {
        val angP = atan2((p1.y - p0.y).toDouble(), (p1.x - p0.x).toDouble())
        val angQ = atan2((q1.y - q0.y).toDouble(), (q1.x - q0.x).toDouble())
        var theta = angQ - angP
        while (theta > Math.PI) theta -= 2.0 * Math.PI
        while (theta < -Math.PI) theta += 2.0 * Math.PI
        val c = cos(theta)
        val s = sin(theta)
        val mxP = 0.5 * (p0.x + p1.x)
        val myP = 0.5 * (p0.y + p1.y)
        val mxQ = 0.5 * (q0.x + q1.x)
        val myQ = 0.5 * (q0.y + q1.y)
        val tx = mxQ - (c * mxP - s * myP)
        val ty = myQ - (s * mxP + c * myP)
        return Rigid2dTransform(theta, tx, ty)
    }

    private fun collectInliers(
        refStars: List<StarCentroid>,
        candStars: List<StarCentroid>,
        transform: Rigid2dTransform,
        tolSq: Double
    ): Pair<List<Pair<StarCentroid, StarCentroid>>, Double> {
        val inliers = ArrayList<Pair<StarCentroid, StarCentroid>>()
        var errSqSum = 0.0
        for (p in refStars) {
            val (px, py) = transform.mapRefToCand(p.x, p.y)
            var bestQ: StarCentroid? = null
            var bestD2 = tolSq
            for (q in candStars) {
                val dx = q.x - px
                val dy = q.y - py
                val d2 = (dx * dx + dy * dy).toDouble()
                if (d2 <= bestD2) {
                    bestD2 = d2
                    bestQ = q
                }
            }
            if (bestQ != null) {
                inliers.add(p to bestQ)
                errSqSum += bestD2
            }
        }
        val rms = if (inliers.isNotEmpty()) kotlin.math.sqrt(errSqSum / inliers.size) else Double.MAX_VALUE
        return inliers to rms
    }

    private fun refineKabsch2d(pairs: List<Pair<StarCentroid, StarCentroid>>): Rigid2dTransform {
        var meanPx = 0.0
        var meanPy = 0.0
        var meanQx = 0.0
        var meanQy = 0.0
        val inv = 1.0 / pairs.size
        for ((p, q) in pairs) {
            meanPx += p.x * inv
            meanPy += p.y * inv
            meanQx += q.x * inv
            meanQy += q.y * inv
        }
        var num = 0.0
        var den = 0.0
        for ((p, q) in pairs) {
            val px = p.x - meanPx
            val py = p.y - meanPy
            val qx = q.x - meanQx
            val qy = q.y - meanQy
            num += px * qy - py * qx
            den += px * qx + py * qy
        }
        val theta = atan2(num, den)
        val c = cos(theta)
        val s = sin(theta)
        val tx = meanQx - (c * meanPx - s * meanPy)
        val ty = meanQy - (s * meanPx + c * meanPy)
        return Rigid2dTransform(theta, tx, ty)
    }
}
