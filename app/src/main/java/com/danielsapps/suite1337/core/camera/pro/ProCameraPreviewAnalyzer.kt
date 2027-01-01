package com.danielsapps.suite1337.core.camera.pro

import android.media.Image
import com.danielsapps.suite1337.core.camera.burst.AddMeAlignmentTelemetry
import com.danielsapps.suite1337.core.camera.burst.AddMeCompositor
import com.danielsapps.suite1337.core.camera.burst.BurstCapturePipeline
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Reusable zero-allocation focus peaking edge grid (`64x48`).
 * Each byte holds edge intensity (`0..127`); `>= threshold` highlights in the selected peaking color.
 */
class FocusPeakingWorkspace {
    val edgeGrid = ByteArray(GRID_COLS * GRID_ROWS)
    @Volatile
    var generation: Long = 0L

    companion object {
        const val GRID_COLS = 64
        const val GRID_ROWS = 48
        const val EDGE_THRESHOLD = 36
    }
}

/**
 * Zero-per-frame-allocation analyzer consuming `YUV_420_888` preview frames (~12 Hz throttle)
 * to drive:
 * - Live RGB + Rec.709 Luma [HistogramWorkspace] (`95%+` highlight / `< 3%` shadow clipping flags)
 * - Focus Peaking Sobel gradient edge grid ([FocusPeakingWorkspace])
 * - Offline open-palm YCbCr skin-cluster & edge-spread detector for hands-free `3s` self-timer
 */
class ProCameraPreviewAnalyzer(
    val histogramWorkspace: HistogramWorkspace,
    val peakingWorkspace: FocusPeakingWorkspace,
    private val onAddMeTelemetry: ((AddMeAlignmentTelemetry) -> Unit)? = null,
    private val onPhotoScanLuma: ((FloatArray, Int, Int, Long) -> Unit)? = null
) {
    private var argbScratch = IntArray(ANALYSIS_W * ANALYSIS_H)
    private var lumaScratch = IntArray(ANALYSIS_W * ANALYSIS_H)
    private var photoScanLumaScratch = FloatArray(PHOTOSCAN_W * PHOTOSCAN_H)
    private var addMeLiveLuma = FloatArray(BurstCapturePipeline.ALIGN_REF_W * BurstCapturePipeline.ALIGN_REF_H)
    @Volatile
    private var addMeRefLuma: FloatArray? = null
    @Volatile
    private var addMeRefMask: FloatArray? = null
    @Volatile
    private var photoScanActive: Boolean = false
    @Volatile
    private var photoScanRotationDeg: Int = 90
    private var lastAnalyzedMs = 0L
    private var lastAddMeAlignMs = 0L
    private var lastPhotoScanEmitMs = 0L
    private val palmStateMachine = PalmGestureStateMachine(requiredConsecutiveFrames = 5, cooldownMs = 4_500L)

    fun setPhotoScanActive(active: Boolean, rotationDeg: Int) {
        photoScanActive = active
        photoScanRotationDeg = ((rotationDeg % 360) + 360) % 360
    }

    fun setAddMeReference(refLuma: FloatArray, refMask: FloatArray) {
        val expected = BurstCapturePipeline.ALIGN_REF_W * BurstCapturePipeline.ALIGN_REF_H
        if (refLuma.size == expected && refMask.size == expected) {
            addMeRefLuma = refLuma
            addMeRefMask = refMask
        }
    }

    fun clearAddMeReference() {
        addMeRefLuma = null
        addMeRefMask = null
    }

    fun resetPalmDetector() {
        palmStateMachine.reset()
    }

    /**
     * Analyzes [image] in-place without allocating per-frame arrays. Caller closes [image].
     * Returns `true` when the Palm Gesture Timer triggers a hands-free `3s` countdown.
     */
    fun analyzeFrame(
        image: Image,
        nowMs: Long,
        computeHistogram: Boolean,
        computePeaking: Boolean,
        detectPalm: Boolean
    ): Boolean {
        val refLuma = addMeRefLuma
        val refMask = addMeRefMask
        val trackAddMe = refLuma != null && refMask != null && onAddMeTelemetry != null
        val trackPhotoScan = photoScanActive && onPhotoScanLuma != null
        if (!computeHistogram && !computePeaking && !detectPalm && !trackAddMe && !trackPhotoScan) return false
        if (nowMs - lastAnalyzedMs < FRAME_INTERVAL_MS) return false
        lastAnalyzedMs = nowMs

        val planes = image.planes
        if (planes.size < 3) return false
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0) return false

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val yBuf: ByteBuffer = yPlane.buffer
        val uBuf: ByteBuffer = uPlane.buffer
        val vBuf: ByteBuffer = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride

        val needed = ANALYSIS_W * ANALYSIS_H
        if (argbScratch.size < needed) argbScratch = IntArray(needed)
        if (lumaScratch.size < needed) lumaScratch = IntArray(needed)

        var skinPixels = 0
        var upperSkinPixels = 0
        var skinMinX = ANALYSIS_W
        var skinMaxX = 0
        var skinMinY = ANALYSIS_H
        var skinMaxY = 0
        var outIdx = 0

        for (ay in 0 until ANALYSIS_H) {
            val sy = (ay * h) / ANALYSIS_H
            val yRowOff = sy * yRowStride
            val uvRow = sy ushr 1
            val uRowOff = uvRow * uRowStride
            val vRowOff = uvRow * vRowStride

            for (ax in 0 until ANALYSIS_W) {
                val sx = (ax * w) / ANALYSIS_W
                val yIdx = yRowOff + sx * yPixStride
                val uvCol = sx ushr 1
                val uIdx = uRowOff + uvCol * uPixStride
                val vIdx = vRowOff + uvCol * vPixStride

                val yVal = if (yIdx in 0 until yBuf.limit()) (yBuf.get(yIdx).toInt() and 0xFF) else 0
                val uVal = if (uIdx in 0 until uBuf.limit()) (uBuf.get(uIdx).toInt() and 0xFF) else 128
                val vVal = if (vIdx in 0 until vBuf.limit()) (vBuf.get(vIdx).toInt() and 0xFF) else 128

                lumaScratch[outIdx] = yVal

                if (computeHistogram) {
                    val yf = yVal - 16
                    val uf = uVal - 128
                    val vf = vVal - 128
                    val yScaled = if (yf > 0) 298 * yf else 0
                    val r = ((yScaled + 409 * vf + 128) shr 8).coerceIn(0, 255)
                    val g = ((yScaled - 100 * uf - 208 * vf + 128) shr 8).coerceIn(0, 255)
                    val b = ((yScaled + 516 * uf + 128) shr 8).coerceIn(0, 255)
                    argbScratch[outIdx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }

                if (detectPalm && yVal > 45 && uVal in 77..127 && vVal in 133..173) {
                    skinPixels++
                    if (ax < skinMinX) skinMinX = ax
                    if (ax > skinMaxX) skinMaxX = ax
                    if (ay < skinMinY) skinMinY = ay
                    if (ay > skinMaxY) skinMaxY = ay
                    if (ay < ANALYSIS_H * 2 / 3) upperSkinPixels++
                }
                outIdx++
            }
        }

        if (trackPhotoScan && nowMs - lastPhotoScanEmitMs >= 80L) {
            lastPhotoScanEmitMs = nowMs
            val rot = photoScanRotationDeg
            val inv255 = 1f / 255f
            for (gy in 0 until PHOTOSCAN_H) {
                val gv = gy.toFloat() / (PHOTOSCAN_H - 1)
                val dRow = gy * PHOTOSCAN_W
                for (gx in 0 until PHOTOSCAN_W) {
                    val gu = gx.toFloat() / (PHOTOSCAN_W - 1)
                    val (su, sv) = when (rot) {
                        90 -> gv to (1f - gu)
                        180 -> (1f - gu) to (1f - gv)
                        270 -> (1f - gv) to gu
                        else -> gu to gv
                    }
                    val sx = (su * (w - 1)).toInt().coerceIn(0, w - 1)
                    val sy = (sv * (h - 1)).toInt().coerceIn(0, h - 1)
                    val idx = sy * yRowStride + sx * yPixStride
                    val yv = if (idx in 0 until yBuf.limit()) (yBuf.get(idx).toInt() and 0xFF) else 0
                    photoScanLumaScratch[dRow + gx] = yv * inv255
                }
            }
            onPhotoScanLuma.invoke(photoScanLumaScratch, PHOTOSCAN_W, PHOTOSCAN_H, nowMs)
        }

        if (trackAddMe && nowMs - lastAddMeAlignMs >= 120L) {
            lastAddMeAlignMs = nowMs
            val rw = BurstCapturePipeline.ALIGN_REF_W
            val rh = BurstCapturePipeline.ALIGN_REF_H
            val inv255 = 1f / 255f
            for (ry in 0 until rh) {
                val sy = (ry * h) / rh
                val yRowOff = sy * yRowStride
                val dRow = ry * rw
                for (rx in 0 until rw) {
                    val sx = (rx * w) / rw
                    val idx = yRowOff + sx * yPixStride
                    val yv = if (idx in 0 until yBuf.limit()) (yBuf.get(idx).toInt() and 0xFF) else 0
                    addMeLiveLuma[dRow + rx] = yv * inv255
                }
            }
            val telemetry = AddMeCompositor.computeLiveAlignmentTelemetry(refLuma, refMask, addMeLiveLuma, rw, rh)
            onAddMeTelemetry.invoke(telemetry)
        }

        if (computeHistogram) {
            // 95%+ highlight (242/255) and < 3% shadow (8/255) zebra clipping thresholds
            LiveHistogramAnalyzer.analyzeArgbPixels(
                pixels = argbScratch,
                width = ANALYSIS_W,
                height = ANALYSIS_H,
                workspace = histogramWorkspace,
                sampleStep = 1,
                highlightThreshold = 242,
                shadowThreshold = 8
            )
        }

        if (computePeaking || detectPalm) {
            computeSobelEdgeGrid()
        }

        return if (detectPalm) {
            val palmDetected = evaluatePalmCandidate(
                skinPixels = skinPixels,
                upperSkinPixels = upperSkinPixels,
                minX = skinMinX,
                maxX = skinMaxX,
                minY = skinMinY,
                maxY = skinMaxY
            )
            palmStateMachine.onFrame(palmDetected, nowMs)
        } else {
            false
        }
    }

    private fun computeSobelEdgeGrid() {
        val grid = peakingWorkspace.edgeGrid
        val cols = FocusPeakingWorkspace.GRID_COLS
        val rows = FocusPeakingWorkspace.GRID_ROWS
        for (gy in 0 until rows) {
            val y = ((gy * (ANALYSIS_H - 2)) / rows) + 1
            val rPrev = (y - 1) * ANALYSIS_W
            val rCurr = y * ANALYSIS_W
            val rNext = (y + 1) * ANALYSIS_W
            val gOff = gy * cols
            for (gx in 0 until cols) {
                val x = ((gx * (ANALYSIS_W - 2)) / cols) + 1
                val tl = lumaScratch[rPrev + x - 1]
                val tc = lumaScratch[rPrev + x]
                val tr = lumaScratch[rPrev + x + 1]
                val ml = lumaScratch[rCurr + x - 1]
                val mr = lumaScratch[rCurr + x + 1]
                val bl = lumaScratch[rNext + x - 1]
                val bc = lumaScratch[rNext + x]
                val br = lumaScratch[rNext + x + 1]

                val gxGrad = abs((tr + 2 * mr + br) - (tl + 2 * ml + bl))
                val gyGrad = abs((bl + 2 * bc + br) - (tl + 2 * tc + tr))
                val mag = ((gxGrad + gyGrad) shr 3).coerceIn(0, 127)
                grid[gOff + gx] = mag.toByte()
            }
        }
        peakingWorkspace.generation++
    }

    private fun evaluatePalmCandidate(
        skinPixels: Int,
        upperSkinPixels: Int,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int
    ): Boolean {
        val total = ANALYSIS_W * ANALYSIS_H
        val skinFraction = skinPixels.toFloat() / total.toFloat()
        if (skinFraction !in 0.08f..0.42f) return false
        val bboxW = (maxX - minX + 1).coerceAtLeast(1)
        val bboxH = (maxY - minY + 1).coerceAtLeast(1)
        val aspect = bboxW.toFloat() / bboxH.toFloat()
        if (aspect !in 0.45f..1.65f) return false
        val bboxArea = (bboxW * bboxH).toFloat()
        val fillRatio = skinPixels.toFloat() / bboxArea
        if (fillRatio !in 0.30f..0.82f) return false
        if (upperSkinPixels < skinPixels * 0.35f) return false

        // Open palms exhibit distinct inter-finger edge activity inside their bounding box.
        val edgeGrid = peakingWorkspace.edgeGrid
        val cMin = (minX * FocusPeakingWorkspace.GRID_COLS) / ANALYSIS_W
        val cMax = (maxX * FocusPeakingWorkspace.GRID_COLS) / ANALYSIS_W
        val rMin = (minY * FocusPeakingWorkspace.GRID_ROWS) / ANALYSIS_H
        val rMax = (maxY * FocusPeakingWorkspace.GRID_ROWS) / ANALYSIS_H
        var strongEdges = 0
        var cells = 0
        for (r in rMin..rMax.coerceAtMost(FocusPeakingWorkspace.GRID_ROWS - 1)) {
            val rowOff = r * FocusPeakingWorkspace.GRID_COLS
            for (c in cMin..cMax.coerceAtMost(FocusPeakingWorkspace.GRID_COLS - 1)) {
                if ((edgeGrid[rowOff + c].toInt() and 0x7F) >= 24) strongEdges++
                cells++
            }
        }
        return cells > 0 && (strongEdges.toFloat() / cells.toFloat()) in 0.08f..0.75f
    }

    companion object {
        private const val ANALYSIS_W = 128
        private const val ANALYSIS_H = 96
        private const val PHOTOSCAN_W = 64
        private const val PHOTOSCAN_H = 48
        private const val FRAME_INTERVAL_MS = 85L // ~12 Hz
    }
}
