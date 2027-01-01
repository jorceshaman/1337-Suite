package com.danielsapps.suite1337.core.studio.raw

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Synthesizes ISO 21496-1 Ultra HDR `android.graphics.Gainmap` headroom directly from
 * `LibRawSensorDecoder.HIGHLIGHT_UNCLIP` 16-bit linear sensor data.
 */
object UltraHdrGainmapSynthesizer {
    private const val LOG2_INV = 1.4426950408889634

    /**
     * Pure-JVM gainmap plane generator. Returns `ALPHA_8` byte plane `[width * height]` encoding
     * `log2(L_hdr / L_sdr) / maxHeadroomStops` into `[0..255]` plus the effective `ratioMax`.
     */
    fun computeLog2GainmapPlane(
        linearRgb16: ShortArray,
        width: Int,
        height: Int,
        exposureBoostEv: Float = 0f,
        maxHeadroomStops: Float = 2.5f
    ): Pair<ByteArray, Float> {
        val count = width * height
        if (count <= 0 || linearRgb16.size < count * 3) {
            return ByteArray(0) to 1.0f
        }
        val safeStops = maxHeadroomStops.coerceIn(0.5f, 4.0f)
        val ratioMax = 2.0.pow(safeStops.toDouble()).toFloat()
        val gain = 2.0.pow(exposureBoostEv.toDouble()).toFloat()
        val inv = 1.0f / 65535.0f
        val eps = 1.0f / 64.0f
        val out = ByteArray(count)
        var srcIdx = 0
        for (i in 0 until count) {
            val r = (linearRgb16[srcIdx].toInt() and 0xFFFF) * inv * gain
            val g = (linearRgb16[srcIdx + 1].toInt() and 0xFFFF) * inv * gain
            val b = (linearRgb16[srcIdx + 2].toInt() and 0xFFFF) * inv * gain
            srcIdx += 3
            val lHdr = max(0f, 0.2126f * r + 0.7152f * g + 0.0722f * b)
            val lSdr = if (lHdr > 0.85f) 0.85f + (lHdr - 0.85f) / (1f + (lHdr - 0.85f) * 1.5f) else lHdr
            val ratio = ((lHdr + eps) / (lSdr + eps)).coerceIn(1.0f, ratioMax)
            val norm = ((ln(ratio.toDouble()) * LOG2_INV) / safeStops.toDouble()).toFloat().coerceIn(0f, 1f)
            out[i] = (norm * 255f).roundToInt().coerceIn(0, 255).toByte()
        }
        return out to ratioMax
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun synthesizeUltraHdrBitmap(
        decoded: DecodedLinear16Raw,
        sdrBitmap: Bitmap,
        exposureBoostEv: Float = 0f,
        maxHeadroomStops: Float = 2.5f
    ): Bitmap {
        val (plane, ratioMax) = computeLog2GainmapPlane(
            linearRgb16 = decoded.rgb16Interleaved,
            width = decoded.width,
            height = decoded.height,
            exposureBoostEv = exposureBoostEv,
            maxHeadroomStops = maxHeadroomStops
        )
        if (plane.isEmpty()) return sdrBitmap
        val gmBmp = Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ALPHA_8)
        gmBmp.copyPixelsFromBuffer(ByteBuffer.wrap(plane))
        val gainmap = Gainmap(gmBmp).apply {
            setRatioMin(1.0f, 1.0f, 1.0f)
            setRatioMax(ratioMax, ratioMax, ratioMax)
            setGamma(1.0f, 1.0f, 1.0f)
            setEpsilonSdr(1f / 64f, 1f / 64f, 1f / 64f)
            setEpsilonHdr(1f / 64f, 1f / 64f, 1f / 64f)
            displayRatioForFullHdr = ratioMax
            minDisplayRatioForHdrTransition = 1.0f
        }
        val out = if (sdrBitmap.isMutable) sdrBitmap else sdrBitmap.copy(Bitmap.Config.ARGB_8888, true)
        out.gainmap = gainmap
        return out
    }
}
