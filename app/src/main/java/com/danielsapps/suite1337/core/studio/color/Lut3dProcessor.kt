package com.danielsapps.suite1337.core.studio.color

import android.graphics.Bitmap
import android.os.Build
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import java.io.BufferedWriter
import java.io.File
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tiled trilinear 3D LUT interpolation processor for photos, 16-bit float RAW tiles, and
 * FFmpeg `.cube` blending (preserving Android 14+ Ultra HDR [Bitmap.getGainmap]).
 */
object Lut3dProcessor {

    /**
     * Zero-allocation trilinear 3D LUT lookup writing blended RGB (`0f..1f`) into [outRgb].
     */
    fun sampleTrilinear(
        lut: Lut3dTable,
        r: Float,
        g: Float,
        b: Float,
        intensity: Float = 1f,
        outRgb: FloatArray
    ) {
        val alpha = intensity.coerceIn(0f, 1f)
        if (alpha <= 0.0005f) {
            outRgb[0] = r
            outRgb[1] = g
            outRgb[2] = b
            return
        }

        val n = lut.size
        val maxIdx = n - 1
        val nr = ((r - lut.domainMinR) * lut.invSpanR).coerceIn(0f, 1f) * maxIdx
        val ng = ((g - lut.domainMinG) * lut.invSpanG).coerceIn(0f, 1f) * maxIdx
        val nb = ((b - lut.domainMinB) * lut.invSpanB).coerceIn(0f, 1f) * maxIdx

        val r0 = nr.toInt().coerceIn(0, maxIdx)
        val g0 = ng.toInt().coerceIn(0, maxIdx)
        val b0 = nb.toInt().coerceIn(0, maxIdx)
        val r1 = if (r0 < maxIdx) r0 + 1 else maxIdx
        val g1 = if (g0 < maxIdx) g0 + 1 else maxIdx
        val b1 = if (b0 < maxIdx) b0 + 1 else maxIdx

        val dr = nr - r0
        val dg = ng - g0
        val db = nb - b0

        val data = lut.rgbData
        val rowStride = n * 3
        val planeStride = n * rowStride

        val b0Off = b0 * planeStride
        val b1Off = b1 * planeStride
        val g0Off = g0 * rowStride
        val g1Off = g1 * rowStride
        val r0Off = r0 * 3
        val r1Off = r1 * 3

        val i000 = b0Off + g0Off + r0Off
        val i100 = b0Off + g0Off + r1Off
        val i010 = b0Off + g1Off + r0Off
        val i110 = b0Off + g1Off + r1Off
        val i001 = b1Off + g0Off + r0Off
        val i101 = b1Off + g0Off + r1Off
        val i011 = b1Off + g1Off + r0Off
        val i111 = b1Off + g1Off + r1Off

        // Red
        val r00 = data[i000] + (data[i100] - data[i000]) * dr
        val r10 = data[i010] + (data[i110] - data[i010]) * dr
        val r01 = data[i001] + (data[i101] - data[i001]) * dr
        val r11 = data[i011] + (data[i111] - data[i011]) * dr
        val rx0 = r00 + (r10 - r00) * dg
        val rx1 = r01 + (r11 - r01) * dg
        val lutR = rx0 + (rx1 - rx0) * db

        // Green
        val g00 = data[i000 + 1] + (data[i100 + 1] - data[i000 + 1]) * dr
        val g10 = data[i010 + 1] + (data[i110 + 1] - data[i010 + 1]) * dr
        val g01 = data[i001 + 1] + (data[i101 + 1] - data[i001 + 1]) * dr
        val g11 = data[i011 + 1] + (data[i111 + 1] - data[i011 + 1]) * dr
        val gx0 = g00 + (g10 - g00) * dg
        val gx1 = g01 + (g11 - g01) * dg
        val lutG = gx0 + (gx1 - gx0) * db

        // Blue
        val bb00 = data[i000 + 2] + (data[i100 + 2] - data[i000 + 2]) * dr
        val bb10 = data[i010 + 2] + (data[i110 + 2] - data[i010 + 2]) * dr
        val bb01 = data[i001 + 2] + (data[i101 + 2] - data[i001 + 2]) * dr
        val bb11 = data[i011 + 2] + (data[i111 + 2] - data[i011 + 2]) * dr
        val bx0 = bb00 + (bb10 - bb00) * dg
        val bx1 = bb01 + (bb11 - bb01) * dg
        val lutB = bx0 + (bx1 - bx0) * db

        outRgb[0] = (r + (lutR - r) * alpha).coerceIn(0f, 1f)
        outRgb[1] = (g + (lutG - g) * alpha).coerceIn(0f, 1f)
        outRgb[2] = (b + (lutB - b) * alpha).coerceIn(0f, 1f)
    }

    /**
     * Grades an interleaved float RGB tile (`[r, g, b, r, g, b, ...]`) in-place with zero
     * per-pixel heap allocations.
     */
    fun applyToFloatRgbTile(
        rgbTile: FloatArray,
        pixelCount: Int,
        lut: Lut3dTable,
        intensity: Float
    ) {
        val alpha = intensity.coerceIn(0f, 1f)
        if (alpha <= 0.0005f || pixelCount <= 0) return
        val scratch = FloatArray(3)
        var off = 0
        for (i in 0 until pixelCount) {
            sampleTrilinear(lut, rgbTile[off], rgbTile[off + 1], rgbTile[off + 2], alpha, scratch)
            rgbTile[off] = scratch[0]
            rgbTile[off + 1] = scratch[1]
            rgbTile[off + 2] = scratch[2]
            off += 3
        }
    }

    /**
     * Applies [lut] to [source] in bounded horizontal strips ([tileHeight] rows per tile) to keep
     * peak heap usage low on high-MP photos while preserving Android 14+ (API 34+) Ultra HDR
     * [Bitmap.getGainmap].
     */
    fun applyTiled(
        source: Bitmap,
        lut: Lut3dTable,
        intensity: Float,
        tileHeight: Int = 128,
        preserveGainmap: Boolean = true
    ): Bitmap {
        val alpha = intensity.coerceIn(0f, 1f)
        if (alpha <= 0.001f) return source

        val sw = ImageFormatTranscoder.ensureSoftwareArgb8888(source)
        val w = sw.width.coerceAtLeast(1)
        val h = sw.height.coerceAtLeast(1)
        val safeTileH = tileHeight.coerceIn(16, h)
        val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        val tilePixels = IntArray(w * safeTileH)
        val rgbOut = FloatArray(3)
        val inv255 = 1f / 255f

        try {
            var y = 0
            while (y < h) {
                val rows = min(safeTileH, h - y)
                val count = w * rows
                sw.getPixels(tilePixels, 0, w, 0, y, w, rows)
                for (i in 0 until count) {
                    val px = tilePixels[i]
                    val a = px and (0xFF shl 24)
                    val r = ((px ushr 16) and 0xFF) * inv255
                    val g = ((px ushr 8) and 0xFF) * inv255
                    val b = (px and 0xFF) * inv255
                    sampleTrilinear(lut, r, g, b, alpha, rgbOut)
                    val nr = (rgbOut[0] * 255f).roundToInt().coerceIn(0, 255)
                    val ng = (rgbOut[1] * 255f).roundToInt().coerceIn(0, 255)
                    val nb = (rgbOut[2] * 255f).roundToInt().coerceIn(0, 255)
                    tilePixels[i] = a or (nr shl 16) or (ng shl 8) or nb
                }
                outBmp.setPixels(tilePixels, 0, w, 0, y, w, rows)
                y += rows
            }

            if (preserveGainmap && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && source.hasGainmap()) {
                ImageFormatTranscoder.copyGainmapIfPresent(source, outBmp)
            }
            return outBmp
        } finally {
            if (sw !== source && !sw.isRecycled) sw.recycle()
        }
    }

    /**
     * Writes an identity-blended `.cube` file at [intensity] (`0f..1f`) so FFmpeg's `lut3d` filter
     * executes exact intensity-scaled `.cube` or `.3dl` grading in a single pass.
     */
    fun writeBlendedCubeFile(
        lut: Lut3dTable,
        intensity: Float,
        outFile: File
    ) {
        val alpha = intensity.coerceIn(0f, 1f)
        val n = lut.size
        val denom = (n - 1).toFloat()
        val data = lut.rgbData
        outFile.bufferedWriter(Charsets.UTF_8).use { writer: BufferedWriter ->
            writer.write("TITLE \"${lut.title.replace("\"", "")}\"\n")
            writer.write("LUT_3D_SIZE $n\n")
            if (lut.domainMinR != 0f || lut.domainMinG != 0f || lut.domainMinB != 0f) {
                writer.write(String.format(Locale.US, "DOMAIN_MIN %.6f %.6f %.6f\n", lut.domainMinR, lut.domainMinG, lut.domainMinB))
            }
            if (lut.domainMaxR != 1f || lut.domainMaxG != 1f || lut.domainMaxB != 1f) {
                writer.write(String.format(Locale.US, "DOMAIN_MAX %.6f %.6f %.6f\n", lut.domainMaxR, lut.domainMaxG, lut.domainMaxB))
            }
            var idx = 0
            for (b in 0 until n) {
                val bi = lut.domainMinB + (b / denom) * (lut.domainMaxB - lut.domainMinB)
                for (g in 0 until n) {
                    val gi = lut.domainMinG + (g / denom) * (lut.domainMaxG - lut.domainMinG)
                    for (r in 0 until n) {
                        val ri = lut.domainMinR + (r / denom) * (lut.domainMaxR - lut.domainMinR)
                        val lr = ri + (data[idx++] - ri) * alpha
                        val lg = gi + (data[idx++] - gi) * alpha
                        val lb = bi + (data[idx++] - bi) * alpha
                        writer.write(String.format(Locale.US, "%.6f %.6f %.6f\n", lr, lg, lb))
                    }
                }
            }
        }
    }
}
