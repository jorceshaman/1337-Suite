package com.danielsapps.suite1337.core.studio.color

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

/**
 * Reusable zero-per-frame-allocation buffer for live RGB + Rec.709 Luma histogram binning and
 * spatial highlight/shadow clipping masks (`64x64` grid).
 */
class HistogramWorkspace {
    val rBins = IntArray(256)
    val gBins = IntArray(256)
    val bBins = IntArray(256)
    val lumaBins = IntArray(256)

    val normR = FloatArray(256)
    val normG = FloatArray(256)
    val normB = FloatArray(256)
    val normLuma = FloatArray(256)

    /** Bit `0x01` = highlight clipped, bit `0x02` = shadow clipped. */
    val clipFlags = ByteArray(LiveHistogramAnalyzer.CLIP_GRID_COLS * LiveHistogramAnalyzer.CLIP_GRID_ROWS)

    var highlightClippedCount: Int = 0
    var shadowClippedCount: Int = 0
    var sampledPixelCount: Int = 0
    var generation: Long = 0L

    internal var rowBuffer = IntArray(2048)

    val highlightClipPercent: Float
        get() = if (sampledPixelCount > 0) (highlightClippedCount * 100f) / sampledPixelCount else 0f

    val shadowClipPercent: Float
        get() = if (sampledPixelCount > 0) (shadowClippedCount * 100f) / sampledPixelCount else 0f

    fun clear() {
        rBins.fill(0)
        gBins.fill(0)
        bBins.fill(0)
        lumaBins.fill(0)
        normR.fill(0f)
        normG.fill(0f)
        normB.fill(0f)
        normLuma.fill(0f)
        clipFlags.fill(0)
        highlightClippedCount = 0
        shadowClippedCount = 0
        sampledPixelCount = 0
        generation++
    }
}

/**
 * Zero-allocation RGB + Rec.709 Luma histogram analyzer and clipping zebra mask generator.
 */
object LiveHistogramAnalyzer {
    const val CLIP_GRID_COLS = 64
    const val CLIP_GRID_ROWS = 64
    const val CLIP_FLAG_HIGHLIGHT = 0x01
    const val CLIP_FLAG_SHADOW = 0x02

    /**
     * Pure-Kotlin zero-allocation pixel array analyzer writing directly into [workspace].
     */
    fun analyzeArgbPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        workspace: HistogramWorkspace,
        sampleStep: Int = 1,
        highlightThreshold: Int = 252,
        shadowThreshold: Int = 3
    ) {
        if (width <= 0 || height <= 0 || pixels.size < width * height) {
            workspace.clear()
            return
        }
        val step = sampleStep.coerceAtLeast(1)
        val rBins = workspace.rBins
        val gBins = workspace.gBins
        val bBins = workspace.bBins
        val lumaBins = workspace.lumaBins
        val clipFlags = workspace.clipFlags

        rBins.fill(0)
        gBins.fill(0)
        bBins.fill(0)
        lumaBins.fill(0)
        clipFlags.fill(0)

        var hiCount = 0
        var shCount = 0
        var total = 0

        var y = 0
        while (y < height) {
            val rowOff = y * width
            val gy = (y * CLIP_GRID_ROWS) / height
            val gRowOff = gy * CLIP_GRID_COLS
            var x = 0
            while (x < width) {
                val px = pixels[rowOff + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                // Rec.709 integer luma: 0.2126*R + 0.7152*G + 0.0722*B
                val luma = ((54 * r + 183 * g + 19 * b + 128) ushr 8).coerceIn(0, 255)

                rBins[r]++
                gBins[g]++
                bBins[b]++
                lumaBins[luma]++
                total++

                val isHi = r >= highlightThreshold || g >= highlightThreshold || b >= highlightThreshold
                val isSh = r <= shadowThreshold && g <= shadowThreshold && b <= shadowThreshold
                if (isHi || isSh) {
                    val gx = (x * CLIP_GRID_COLS) / width
                    val gIdx = gRowOff + gx
                    var mask = clipFlags[gIdx].toInt()
                    if (isHi) {
                        hiCount++
                        mask = mask or CLIP_FLAG_HIGHLIGHT
                    }
                    if (isSh) {
                        shCount++
                        mask = mask or CLIP_FLAG_SHADOW
                    }
                    clipFlags[gIdx] = mask.toByte()
                }
                x += step
            }
            y += step
        }

        workspace.highlightClippedCount = hiCount
        workspace.shadowClippedCount = shCount
        workspace.sampledPixelCount = total
        normalizeBins(workspace)
        workspace.generation++
    }

    /**
     * Zero-per-frame-allocation row-streaming analyzer for software [Bitmap]s.
     * Returns `false` if [bitmap] is recycled or uses `HARDWARE` config (cannot read CPU pixels).
     */
    fun analyzeBitmap(
        bitmap: Bitmap?,
        workspace: HistogramWorkspace,
        maxSampleAxis: Int = 256,
        highlightThreshold: Int = 252,
        shadowThreshold: Int = 3
    ): Boolean {
        if (bitmap == null || bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) {
            return false
        }
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false

        if (workspace.rowBuffer.size < w) {
            workspace.rowBuffer = IntArray(w)
        }
        val row = workspace.rowBuffer
        val step = max(1, min(w, h) / maxSampleAxis.coerceAtLeast(32))

        val rBins = workspace.rBins
        val gBins = workspace.gBins
        val bBins = workspace.bBins
        val lumaBins = workspace.lumaBins
        val clipFlags = workspace.clipFlags

        rBins.fill(0)
        gBins.fill(0)
        bBins.fill(0)
        lumaBins.fill(0)
        clipFlags.fill(0)

        var hiCount = 0
        var shCount = 0
        var total = 0

        var y = 0
        while (y < h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            val gy = (y * CLIP_GRID_ROWS) / h
            val gRowOff = gy * CLIP_GRID_COLS
            var x = 0
            while (x < w) {
                val px = row[x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val luma = ((54 * r + 183 * g + 19 * b + 128) ushr 8).coerceIn(0, 255)

                rBins[r]++
                gBins[g]++
                bBins[b]++
                lumaBins[luma]++
                total++

                val isHi = r >= highlightThreshold || g >= highlightThreshold || b >= highlightThreshold
                val isSh = r <= shadowThreshold && g <= shadowThreshold && b <= shadowThreshold
                if (isHi || isSh) {
                    val gx = (x * CLIP_GRID_COLS) / w
                    val gIdx = gRowOff + gx
                    var mask = clipFlags[gIdx].toInt()
                    if (isHi) {
                        hiCount++
                        mask = mask or CLIP_FLAG_HIGHLIGHT
                    }
                    if (isSh) {
                        shCount++
                        mask = mask or CLIP_FLAG_SHADOW
                    }
                    clipFlags[gIdx] = mask.toByte()
                }
                x += step
            }
            y += step
        }

        workspace.highlightClippedCount = hiCount
        workspace.shadowClippedCount = shCount
        workspace.sampledPixelCount = total
        normalizeBins(workspace)
        workspace.generation++
        return true
    }

    private fun normalizeBins(workspace: HistogramWorkspace) {
        val rBins = workspace.rBins
        val gBins = workspace.gBins
        val bBins = workspace.bBins
        val lumaBins = workspace.lumaBins
        var peak = 1
        // Exclude extreme endpoints only if interior has strong peaks to keep curves readable?
        // Keep exact true peak across all 256 bins for faithful clipping visibility.
        for (i in 0 until 256) {
            if (rBins[i] > peak) peak = rBins[i]
            if (gBins[i] > peak) peak = gBins[i]
            if (bBins[i] > peak) peak = bBins[i]
            if (lumaBins[i] > peak) peak = lumaBins[i]
        }
        val invPeak = 1f / peak.toFloat()
        val normR = workspace.normR
        val normG = workspace.normG
        val normB = workspace.normB
        val normL = workspace.normLuma
        for (i in 0 until 256) {
            normR[i] = rBins[i] * invPeak
            normG[i] = gBins[i] * invPeak
            normB[i] = bBins[i] * invPeak
            normL[i] = lumaBins[i] * invPeak
        }
    }
}
