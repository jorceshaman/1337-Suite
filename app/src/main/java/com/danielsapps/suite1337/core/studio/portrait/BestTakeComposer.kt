package com.danielsapps.suite1337.core.studio.portrait

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM math behind Group Photo "Best Take" burst expression swapping:
 * - 5-point similarity/affine alignment matrix estimation
 * - Cross-frame face clustering
 * - Local skin CIE Lab mean/std illumination transfer
 * - Raised-cosine elliptical feather masks & 3-level Laplacian multi-band blending
 * - Expression quality scoring (eye-openness & smile contrast)
 * - Burst neighbor photo auto-suggestion
 */
object BestTakeMath {

    data class Affine2x3(
        val a: Float, val b: Float, val tx: Float,
        val c: Float, val d: Float, val ty: Float
    ) {
        fun transform(x: Float, y: Float): Pair<Float, Float> =
            (a * x + b * y + tx) to (c * x + d * y + ty)

        fun invert(): Affine2x3? {
            val det = a * d - b * c
            if (abs(det) < 1e-6f) return null
            val inv = 1f / det
            val ia = d * inv
            val ib = -b * inv
            val ic = -c * inv
            val id = a * inv
            val itx = -(ia * tx + ib * ty)
            val ity = -(ic * tx + id * ty)
            return Affine2x3(ia, ib, itx, ic, id, ity)
        }
    }

    data class FaceCandidateRef(
        val frameIndex: Int,
        val face: DetectedFace5,
        val qualityScore: Float = 0f
    )

    data class PersonCluster(
        val personId: Int,
        val baseFace: DetectedFace5,
        val candidates: List<FaceCandidateRef>,
        val bestFrameIndex: Int
    )

    /**
     * Estimates a 2D affine alignment mapping `src` 5-point landmarks onto `dst` landmarks.
     * Uses exact Umeyama similarity transform first, then safely blends a regularized 6-DOF
     * least-squares affine fit when head pose remains non-degenerate.
     */
    fun estimate5PointAffineMatrix(src: FaceLandmarks5, dst: FaceLandmarks5): Affine2x3 {
        val sp = src.asPoints()
        val dp = dst.asPoints()
        val n = sp.size.toDouble()
        var smx = 0.0; var smy = 0.0; var dmx = 0.0; var dmy = 0.0
        for (i in sp.indices) {
            smx += sp[i].first; smy += sp[i].second
            dmx += dp[i].first; dmy += dp[i].second
        }
        smx /= n; smy /= n; dmx /= n; dmy /= n

        var varS = 0.0; var cCos = 0.0; var cSin = 0.0
        for (i in sp.indices) {
            val sx = sp[i].first - smx; val sy = sp[i].second - smy
            val dx = dp[i].first - dmx; val dy = dp[i].second - dmy
            varS += sx * sx + sy * sy
            cCos += sx * dx + sy * dy
            cSin += sx * dy - sy * dx
        }
        if (varS < 1e-6) return Affine2x3(1f, 0f, (dmx - smx).toFloat(), 0f, 1f, (dmy - smy).toFloat())
        val sa = cCos / varS
        val sb = cSin / varS
        val sim = Affine2x3(
            a = sa.toFloat(),
            b = (-sb).toFloat(),
            tx = (dmx - (sa * smx - sb * smy)).toFloat(),
            c = sb.toFloat(),
            d = sa.toFloat(),
            ty = (dmy - (sb * smx + sa * smy)).toFloat()
        )

        // Regularized 3x3 normal equations for mild non-rigid yaw/pitch refinement
        val ata = Array(3) { DoubleArray(3) }
        val atbx = DoubleArray(3)
        val atby = DoubleArray(3)
        val reg = 1e-3 * varS
        for (i in sp.indices) {
            val sx = sp[i].first - smx
            val sy = sp[i].second - smy
            val dx = dp[i].first - dmx
            val dy = dp[i].second - dmy
            val v = doubleArrayOf(sx, sy, 1.0)
            for (r in 0..2) {
                for (c in 0..2) ata[r][c] += v[r] * v[c]
                atbx[r] += v[r] * dx
                atby[r] += v[r] * dy
            }
        }
        ata[0][0] += reg; ata[1][1] += reg; ata[2][2] += 1e-3
        val solX = solve3x3(ata, atbx) ?: return sim
        val solY = solve3x3(ata, atby) ?: return sim
        val det = solX[0] * solY[1] - solX[1] * solY[0]
        val simScaleSq = sa * sa + sb * sb
        if (det <= 0.0 || abs(det - simScaleSq) > simScaleSq * 0.45) {
            return sim
        }
        val mix = 0.35f
        val a = sim.a * (1f - mix) + solX[0].toFloat() * mix
        val b = sim.b * (1f - mix) + solX[1].toFloat() * mix
        val c = sim.c * (1f - mix) + solY[0].toFloat() * mix
        val d = sim.d * (1f - mix) + solY[1].toFloat() * mix
        val tx = (dmx - (a * smx + b * smy)).toFloat()
        val ty = (dmy - (c * smx + d * smy)).toFloat()
        return Affine2x3(a, b, tx, c, d, ty)
    }

    /**
     * Clusters faces detected across `framesFaces` against the base frame's faces using
     * combined bounding-box IoU and normalized eye-midpoint spatial proximity.
     */
    fun clusterFacesAcrossFrames(
        framesFaces: List<List<DetectedFace5>>,
        baseFrameIndex: Int,
        imageWidth: Int,
        imageHeight: Int
    ): List<PersonCluster> {
        val baseFaces = framesFaces.getOrNull(baseFrameIndex).orEmpty()
        if (baseFaces.isEmpty()) return emptyList()
        val diag = hypot(imageWidth.toFloat(), imageHeight.toFloat()).coerceAtLeast(1f)
        val sortedAnchors = baseFaces.sortedBy { it.centerX }

        return sortedAnchors.mapIndexed { personIdx, anchor ->
            val candidates = ArrayList<FaceCandidateRef>(framesFaces.size)
            framesFaces.forEachIndexed { frameIdx, facesInFrame ->
                if (frameIdx == baseFrameIndex) {
                    candidates += FaceCandidateRef(frameIdx, anchor)
                } else {
                    val bestMatch = facesInFrame
                        .map { f ->
                            val distNorm = hypot(
                                f.landmarks.eyeMidX - anchor.landmarks.eyeMidX,
                                f.landmarks.eyeMidY - anchor.landmarks.eyeMidY
                            ) / diag
                            val iou = YuNetOutputDecoder.computeIoU(f, anchor)
                            val score = iou * 1.4f + (1f - (distNorm / 0.28f)).coerceAtLeast(0f)
                            Triple(f, distNorm, score)
                        }
                        .filter { (f, distNorm, _) ->
                            YuNetOutputDecoder.computeIoU(f, anchor) > 0.10f || distNorm < 0.20f
                        }
                        .maxByOrNull { it.third }
                    if (bestMatch != null) {
                        candidates += FaceCandidateRef(frameIdx, bestMatch.first)
                    }
                }
            }
            PersonCluster(
                personId = personIdx,
                baseFace = anchor,
                candidates = candidates,
                bestFrameIndex = baseFrameIndex
            )
        }
    }

    /**
     * Transfers CIE `Lab` mean and standard deviation from [basePixels] skin region onto
     * [donorPixels] strictly across `faceMask > 0.35f` so swapped faces match ambient lighting.
     */
    fun matchLocalSkinIlluminationLab(
        donorPixels: IntArray,
        basePixels: IntArray,
        faceMask: FloatArray,
        width: Int,
        height: Int
    ): IntArray {
        val count = width * height
        if (count <= 0 || donorPixels.size < count || basePixels.size < count || faceMask.size < count) {
            return donorPixels.copyOf()
        }
        val dMean = DoubleArray(3); val bMean = DoubleArray(3)
        val dM2 = DoubleArray(3); val bM2 = DoubleArray(3)
        var wSum = 0.0
        val tmpLab = FloatArray(3)

        for (i in 0 until count) {
            val m = faceMask[i]
            if (m <= 0.35f) continue
            val wt = m.toDouble()
            val dc = donorPixels[i]; val bc = basePixels[i]
            FrequencySeparationRetouchMath.rgbToLab((dc ushr 16) and 0xFF, (dc ushr 8) and 0xFF, dc and 0xFF, tmpLab)
            val dL = tmpLab[0].toDouble(); val dA = tmpLab[1].toDouble(); val dB = tmpLab[2].toDouble()
            FrequencySeparationRetouchMath.rgbToLab((bc ushr 16) and 0xFF, (bc ushr 8) and 0xFF, bc and 0xFF, tmpLab)
            val bL = tmpLab[0].toDouble(); val bA = tmpLab[1].toDouble(); val bB = tmpLab[2].toDouble()
            wSum += wt
            dMean[0] += wt * dL; dMean[1] += wt * dA; dMean[2] += wt * dB
            bMean[0] += wt * bL; bMean[1] += wt * bA; bMean[2] += wt * bB
        }
        if (wSum < 4.0) return donorPixels.copyOf()
        for (c in 0..2) { dMean[c] /= wSum; bMean[c] /= wSum }

        for (i in 0 until count) {
            val m = faceMask[i]
            if (m <= 0.35f) continue
            val wt = m.toDouble()
            val dc = donorPixels[i]; val bc = basePixels[i]
            FrequencySeparationRetouchMath.rgbToLab((dc ushr 16) and 0xFF, (dc ushr 8) and 0xFF, dc and 0xFF, tmpLab)
            for (c in 0..2) { val dv = tmpLab[c] - dMean[c]; dM2[c] += wt * dv * dv }
            FrequencySeparationRetouchMath.rgbToLab((bc ushr 16) and 0xFF, (bc ushr 8) and 0xFF, bc and 0xFF, tmpLab)
            for (c in 0..2) { val bv = tmpLab[c] - bMean[c]; bM2[c] += wt * bv * bv }
        }
        val gain = DoubleArray(3) { c ->
            val dStd = sqrt(dM2[c] / wSum).coerceAtLeast(1e-3)
            val bStd = sqrt(bM2[c] / wSum).coerceAtLeast(1e-3)
            (bStd / dStd).coerceIn(0.55, 1.80)
        }

        val out = donorPixels.copyOf()
        for (i in 0 until count) {
            if (faceMask[i] <= 0.001f) continue
            val dc = donorPixels[i]
            FrequencySeparationRetouchMath.rgbToLab((dc ushr 16) and 0xFF, (dc ushr 8) and 0xFF, dc and 0xFF, tmpLab)
            val l = ((tmpLab[0] - dMean[0]) * gain[0] + bMean[0]).toFloat().coerceIn(0f, 100f)
            val a = ((tmpLab[1] - dMean[1]) * gain[1] + bMean[1]).toFloat().coerceIn(-110f, 110f)
            val b = ((tmpLab[2] - dMean[2]) * gain[2] + bMean[2]).toFloat().coerceIn(-110f, 110f)
            out[i] = (dc and 0xFF000000.toInt()) or (FrequencySeparationRetouchMath.labToRgb(l, a, b) and 0x00FFFFFF)
        }
        return out
    }

    /**
     * Builds a smooth raised-cosine elliptical feather mask aligned to [face] roll and bounding box.
     * Strictly `0f` outside the ellipse bounds and `1f` over interior eyes/nose/mouth.
     */
    fun buildFaceFeatherMask(face: DetectedFace5, width: Int, height: Int): FloatArray {
        val mask = FloatArray(width * height)
        val lm = face.landmarks
        val cx = (lm.eyeMidX + lm.mouthMidX) * 0.5f
        val cy = (lm.eyeMidY * 0.48f + lm.mouthMidY * 0.52f)
        val rx = max(face.width * 0.44f, lm.eyeDistance * 0.90f)
        val ry = max(face.height * 0.50f, lm.eyeDistance * 1.18f)
        val cosR = cos(-lm.rollRadians)
        val sinR = sin(-lm.rollRadians)
        val x0 = (cx - rx).toInt().coerceAtLeast(0); val x1 = (cx + rx).toInt().coerceAtMost(width - 1)
        val y0 = (cy - ry).toInt().coerceAtLeast(0); val y1 = (cy + ry).toInt().coerceAtMost(height - 1)
        for (y in y0..y1) {
            val dy = y - cy; val row = y * width
            for (x in x0..x1) {
                val dx = x - cx
                val lx = (dx * cosR - dy * sinR) / rx
                val ly = (dx * sinR + dy * cosR) / ry
                val d = hypot(lx, ly)
                if (d >= 1f) continue
                mask[row + x] = when {
                    d <= 0.52f -> 1f
                    else -> {
                        val t = ((1f - d) / 0.48f).coerceIn(0f, 1f)
                        (0.5f - 0.5f * cos(Math.PI * t)).toFloat()
                    }
                }
            }
        }
        return mask
    }

    /**
     * 3-level Laplacian pyramid multi-band blend with strict outer-bound preservation:
     * any pixel where `faceMask[i] <= 0f` stays bit-for-bit identical to [basePixels].
     */
    fun blendFaceMultiBandFeathered(
        basePixels: IntArray,
        alignedDonorPixels: IntArray,
        faceMask: FloatArray,
        width: Int,
        height: Int
    ): IntArray {
        val count = width * height
        if (count <= 0 || basePixels.size < count || alignedDonorPixels.size < count || faceMask.size < count) {
            return basePixels.copyOf()
        }
        val bLow1 = boxBlurRgb(basePixels, width, height, 2)
        val dLow1 = boxBlurRgb(alignedDonorPixels, width, height, 2)
        val bLow2 = boxBlurRgb(bLow1, width, height, 5)
        val dLow2 = boxBlurRgb(dLow1, width, height, 5)
        val mBroad = boxBlurFloat(faceMask, width, height, 5)
        val mMid = boxBlurFloat(faceMask, width, height, 2)

        val out = basePixels.copyOf()
        for (i in 0 until count) {
            val hardM = faceMask[i].coerceIn(0f, 1f)
            if (hardM <= 0f) continue
            val mL = mBroad[i].coerceIn(0f, 1f)
            val mM = mMid[i].coerceIn(0f, 1f)
            val baseC = basePixels[i]
            val a = baseC and 0xFF000000.toInt()
            val nr = blendBandChannel(baseC, alignedDonorPixels[i], bLow1[i], dLow1[i], bLow2[i], dLow2[i], 16, mL, mM, hardM)
            val ng = blendBandChannel(baseC, alignedDonorPixels[i], bLow1[i], dLow1[i], bLow2[i], dLow2[i], 8, mL, mM, hardM)
            val nb = blendBandChannel(baseC, alignedDonorPixels[i], bLow1[i], dLow1[i], bLow2[i], dLow2[i], 0, mL, mM, hardM)
            out[i] = a or (nr shl 16) or (ng shl 8) or nb
        }
        return out
    }

    /** Estimates expression quality (eye-open contrast + smile brightness/symmetry) for `"Best"` badge. */
    fun scoreExpressionQuality(pixels: IntArray, width: Int, height: Int, face: DetectedFace5): Float {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return face.confidence
        val lm = face.landmarks
        val eyeR = max(2, (lm.eyeDistance * 0.12f).roundToInt())
        val eyeScore = (patchContrast(pixels, width, height, lm.rightEyeX.roundToInt(), lm.rightEyeY.roundToInt(), eyeR) +
            patchContrast(pixels, width, height, lm.leftEyeX.roundToInt(), lm.leftEyeY.roundToInt(), eyeR)) * 0.5f
        val mouthLuma = patchMeanLuma(pixels, width, height, lm.mouthMidX.roundToInt(), lm.mouthMidY.roundToInt(), eyeR)
        val eyeSym = 1f - (abs(lm.rollRadians) / 0.8f).coerceIn(0f, 0.5f)
        return (eyeScore * 0.55f + (mouthLuma / 255f) * 0.25f + face.confidence * 0.20f) * eyeSym
    }

    /**
     * Suggests `2..8` similar burst photos around [currentItem] from [allItems], normalizing
     * 10-digit epoch seconds to ms and keeping [currentItem] first.
     */
    fun suggestBurstNeighbors(
        currentItem: GalleryMediaItem,
        allItems: List<GalleryMediaItem>,
        maxCount: Int = 8,
        maxWindowMs: Long = 30_000L
    ): List<GalleryMediaItem> {
        val cap = maxCount.coerceIn(2, 8)
        val targetMs = normalizeEpochMs(currentItem)
        val images = allItems.filter { it.isImage && it.id != currentItem.id }
        val inWindow = images
            .map { it to abs(normalizeEpochMs(it) - targetMs) }
            .filter { it.second <= maxWindowMs }
            .sortedBy { it.second }
            .map { it.first }
        val picked = if (inWindow.isNotEmpty()) {
            inWindow.take(cap - 1)
        } else {
            images.sortedBy { abs(normalizeEpochMs(it) - targetMs) }.take(cap - 1)
        }
        return listOf(currentItem) + picked
    }

    private fun normalizeEpochMs(item: GalleryMediaItem): Long {
        val raw = when {
            item.dateTakenMs > 0L -> item.dateTakenMs
            item.dateModifiedMs > 0L -> item.dateModifiedMs
            item.dateModifiedSec > 0L -> item.dateModifiedSec
            else -> 0L
        }
        return if (raw in 1L..9_999_999_999L) raw * 1000L else raw
    }

    private fun blendBandChannel(
        base: Int, donor: Int, bL1: Int, dL1: Int, bL2: Int, dL2: Int,
        shift: Int, mLow: Float, mMid: Float, mHigh: Float
    ): Int {
        val bv = (base ushr shift) and 0xFF; val dv = (donor ushr shift) and 0xFF
        val bl1 = (bL1 ushr shift) and 0xFF; val dl1 = (dL1 ushr shift) and 0xFF
        val bl2 = (bL2 ushr shift) and 0xFF; val dl2 = (dL2 ushr shift) and 0xFF
        val low = bl2 + (dl2 - bl2) * mLow
        val mid = (bl1 - bl2) + ((dl1 - dl2) - (bl1 - bl2)) * mMid
        val high = (bv - bl1) + ((dv - dl1) - (bv - bl1)) * mHigh
        return (low + mid + high).roundToInt().coerceIn(0, 255)
    }

    private fun boxBlurRgb(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val tmp = IntArray(w * h); val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sr = 0; var sg = 0; var sb = 0; var c = 0
                val x0 = max(0, x - radius); val x1 = min(w - 1, x + radius)
                for (xx in x0..x1) { val p = src[row + xx]; sr += (p ushr 16) and 0xFF; sg += (p ushr 8) and 0xFF; sb += p and 0xFF; c++ }
                tmp[row + x] = 0xFF000000.toInt() or ((sr / c) shl 16) or ((sg / c) shl 8) or (sb / c)
            }
        }
        for (y in 0 until h) {
            val y0 = max(0, y - radius); val y1 = min(h - 1, y + radius)
            for (x in 0 until w) {
                var sr = 0; var sg = 0; var sb = 0; var c = 0
                for (yy in y0..y1) { val p = tmp[yy * w + x]; sr += (p ushr 16) and 0xFF; sg += (p ushr 8) and 0xFF; sb += p and 0xFF; c++ }
                out[y * w + x] = 0xFF000000.toInt() or ((sr / c) shl 16) or ((sg / c) shl 8) or (sb / c)
            }
        }
        return out
    }

    private fun boxBlurFloat(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val tmp = FloatArray(w * h); val out = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var s = 0f; var c = 0
                for (xx in max(0, x - radius)..min(w - 1, x + radius)) { s += src[row + xx]; c++ }
                tmp[row + x] = s / c
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var s = 0f; var c = 0
                for (yy in max(0, y - radius)..min(h - 1, y + radius)) { s += tmp[yy * w + x]; c++ }
                out[y * w + x] = s / c
            }
        }
        return out
    }

    private fun patchContrast(px: IntArray, w: Int, h: Int, cx: Int, cy: Int, r: Int): Float {
        var mean = 0.0; var cnt = 0
        for (y in max(0, cy - r)..min(h - 1, cy + r)) for (x in max(0, cx - r)..min(w - 1, cx + r)) {
            val c = px[y * w + x]
            mean += (0.299 * ((c ushr 16) and 0xFF) + 0.587 * ((c ushr 8) and 0xFF) + 0.114 * (c and 0xFF))
            cnt++
        }
        if (cnt == 0) return 0f
        mean /= cnt
        var v = 0.0
        for (y in max(0, cy - r)..min(h - 1, cy + r)) for (x in max(0, cx - r)..min(w - 1, cx + r)) {
            val c = px[y * w + x]
            val l = 0.299 * ((c ushr 16) and 0xFF) + 0.587 * ((c ushr 8) and 0xFF) + 0.114 * (c and 0xFF)
            v += (l - mean) * (l - mean)
        }
        return (sqrt(v / cnt) / 80.0).toFloat().coerceIn(0f, 1f)
    }

    private fun patchMeanLuma(px: IntArray, w: Int, h: Int, cx: Int, cy: Int, r: Int): Float {
        var sum = 0.0; var cnt = 0
        for (y in max(0, cy - r)..min(h - 1, cy + r)) for (x in max(0, cx - r)..min(w - 1, cx + r)) {
            val c = px[y * w + x]
            sum += 0.299 * ((c ushr 16) and 0xFF) + 0.587 * ((c ushr 8) and 0xFF) + 0.114 * (c and 0xFF)
            cnt++
        }
        return if (cnt == 0) 0f else (sum / cnt).toFloat()
    }

    private fun solve3x3(m: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val a = Array(3) { r -> doubleArrayOf(m[r][0], m[r][1], m[r][2], b[r]) }
        for (col in 0..2) {
            var pivot = col
            for (r in col + 1..2) if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            if (abs(a[pivot][col]) < 1e-10) return null
            val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
            val div = a[col][col]
            for (k in col..3) a[col][k] /= div
            for (r in 0..2) if (r != col) {
                val f = a[r][col]
                for (k in col..3) a[r][k] -= f * a[col][k]
            }
        }
        return doubleArrayOf(a[0][3], a[1][3], a[2][3])
    }
}

data class BestTakeFrameData(
    val uri: Uri,
    val displayName: String,
    val bitmap: Bitmap,
    val pixels: IntArray,
    val width: Int,
    val height: Int,
    val faces: List<DetectedFace5>
)

data class BestTakeSession(
    val frames: List<BestTakeFrameData>,
    val baseFrameIndex: Int,
    val clusters: List<BestTakeMath.PersonCluster>,
    val faceModelId: String,
    val usedYuNetOnnx: Boolean
)

/**
 * Loads `2..8` similar burst photos via [UniversalPhotoStreamResolver], detects/clusters faces
 * offline via [YuNetFaceLandmarkDetector], aligns & blends swapped expressions, and exports
 * non-destructively via [ExportDestinationManager] + [UnifiedEditConversionRegistry].
 */
class BestTakeComposer(
    private val context: Context,
    private val faceDetector: YuNetFaceLandmarkDetector,
    private val mountRegistry: MountRegistry?,
    private val remoteStorageCoordinator: RemoteStorageCoordinator?,
    private val transcoder: ImageFormatTranscoder?,
    private val exportDestinationManager: ExportDestinationManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry?
) {
    suspend fun analyzeFrames(
        uris: List<Uri>,
        baseFrameIndex: Int = 0,
        maxSidePx: Int = 1280
    ): BestTakeSession = withContext(Dispatchers.Default) {
        val limited = uris.distinct().take(8)
        require(limited.size >= 2) { "Best Take requires 2 to 8 photos." }

        val frames = ArrayList<BestTakeFrameData>(limited.size)
        var usedYuNet = false
        var modelId = "android_face_detector"
        for (uri in limited) {
            val source = UniversalPhotoStreamResolver.resolveSource(
                uriString = uri.toString(),
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = remoteStorageCoordinator
            )
            val decoded = UniversalPhotoStreamResolver.decodePhoto(
                context = context, source = source, maxSidePx = maxSidePx,
                fullRes = false, mountRegistry = mountRegistry, transcoder = transcoder
            ) ?: continue
            val bmp = decoded.bitmap ?: continue
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val det = faceDetector.detectFaces(bmp, scoreThreshold = 0.55f, maxFaces = 12)
            if (det.usedYuNetOnnx) usedYuNet = true
            modelId = det.modelId
            frames += BestTakeFrameData(uri, source.displayName, bmp, px, bmp.width, bmp.height, det.faces)
        }
        require(frames.size >= 2) { "Unable to decode at least 2 group photos." }
        val safeBase = baseFrameIndex.coerceIn(0, frames.lastIndex)
        val base = frames[safeBase]
        val rawClusters = BestTakeMath.clusterFacesAcrossFrames(
            framesFaces = frames.map { it.faces },
            baseFrameIndex = safeBase,
            imageWidth = base.width,
            imageHeight = base.height
        )
        val scoredClusters = rawClusters.map { cluster ->
            val scored = cluster.candidates.map { ref ->
                val f = frames[ref.frameIndex]
                ref.copy(qualityScore = BestTakeMath.scoreExpressionQuality(f.pixels, f.width, f.height, ref.face))
            }
            val bestIdx = scored.maxByOrNull { it.qualityScore }?.frameIndex ?: safeBase
            cluster.copy(candidates = scored, bestFrameIndex = bestIdx)
        }
        BestTakeSession(frames, safeBase, scoredClusters, modelId, usedYuNet)
    }

    fun composeSwap(
        session: BestTakeSession,
        selectedDonorFrameByPerson: Map<Int, Int>
    ): Bitmap {
        val base = session.frames[session.baseFrameIndex]
        var composed = base.pixels.copyOf()
        val w = base.width; val h = base.height

        for (cluster in session.clusters) {
            val donorFrameIdx = selectedDonorFrameByPerson[cluster.personId] ?: continue
            if (donorFrameIdx == session.baseFrameIndex) continue
            val cand = cluster.candidates.firstOrNull { it.frameIndex == donorFrameIdx } ?: continue
            val donorFrame = session.frames.getOrNull(donorFrameIdx) ?: continue

            val affine = BestTakeMath.estimate5PointAffineMatrix(cand.face.landmarks, cluster.baseFace.landmarks)
            val inv = affine.invert() ?: continue
            val mask = BestTakeMath.buildFaceFeatherMask(cluster.baseFace, w, h)
            val warpedDonor = composed.copyOf()
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    if (mask[row + x] <= 0f) continue
                    val (sx, sy) = inv.transform(x.toFloat(), y.toFloat())
                    warpedDonor[row + x] = FrequencySeparationRetouchMath.bilinearSample(
                        donorFrame.pixels, donorFrame.width, donorFrame.height, sx, sy
                    )
                }
            }
            val colorMatched = BestTakeMath.matchLocalSkinIlluminationLab(warpedDonor, composed, mask, w, h)
            composed = BestTakeMath.blendFaceMultiBandFeathered(composed, colorMatched, mask, w, h)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(composed, 0, w, 0, 0, w, h)
        }
    }

    suspend fun exportComposite(
        composed: Bitmap,
        baseDisplayName: String
    ): Uri = withContext(Dispatchers.IO) {
        val jobId = "best_take_${UUID.randomUUID().toString().take(8)}"
        val title = "Best Take: $baseDisplayName"
        editConversionRegistry?.register(
            EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, state = EditConversionJobState.RUNNING, percent = 30),
            object : EditConversionJobActions {
                override fun pause() {}
                override fun resume() {}
                override fun cancel() {}
                override fun retry() {}
            }
        )
        val tmp = File.createTempFile("best_take_", ".jpg", context.cacheDir)
        try {
            FileOutputStream(tmp).use { out -> composed.compress(Bitmap.CompressFormat.JPEG, 95, out) }
            val stem = baseDisplayName.substringBeforeLast('.').ifBlank { "group" }
            val saved = exportDestinationManager.exportFile(
                sourceFile = tmp, extension = "jpg", mimeType = "image/jpeg",
                filenameContext = ExportFilenameContext(originalName = baseDisplayName, tool = "best_take"),
                useDirectDisplayName = "${stem}_best_take.jpg"
            )
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, activePath = saved.toString(), state = EditConversionJobState.COMPLETED, percent = 100)
            )
            saved
        } catch (t: Throwable) {
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, state = EditConversionJobState.FAILED, errorDetail = t.message)
            )
            throw t
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun cropCandidateThumbnail(frame: BestTakeFrameData, face: DetectedFace5, sizePx: Int = 112): Bitmap {
        val pad = max(face.width, face.height) * 0.25f
        val left = (face.x - pad).toInt().coerceIn(0, frame.width - 1)
        val top = (face.y - pad).toInt().coerceIn(0, frame.height - 1)
        val side = (max(face.width, face.height) + pad * 2f).toInt()
            .coerceIn(16, min(frame.width - left, frame.height - top).coerceAtLeast(1))
        val crop = Bitmap.createBitmap(frame.bitmap, left, top, side, side)
        return try {
            Bitmap.createScaledBitmap(crop, sizePx, sizePx, true)
        } finally {
            if (crop !== frame.bitmap && !crop.isRecycled) crop.recycle()
        }
    }
}
