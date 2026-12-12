package com.danielsapps.suite1337.core.studio.raw

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import kotlin.math.roundToInt

/**
 * High-level Kotlin facade over [LibRawNativeBridge] for true linear 14/16-bit demosaiced RAW
 * decoding (Canon `.CR2`/`.CR3`, Sony compressed `.ARW`, Nikon `.NEF`, Fujifilm X-Trans `.RAF`,
 * Olympus `.ORF`, Panasonic `.RW2`, `.PEF`, `.DNG`, etc.) with As-Shot white balance, camera color
 * matrices, and highlight recovery headroom.
 *
 * `GalleryScreen` keeps fast embedded-JPEG thumbnails via `WideFormatImageLoader`; editors and
 * AI enhancers call this decoder for full-sensor bit depth.
 */
object LibRawSensorDecoder {
    const val WB_AS_SHOT = 0
    const val WB_AUTO = 1
    const val WB_DAYLIGHT = 2
    const val WB_CUSTOM = 3

    const val HIGHLIGHT_CLIP = 0
    const val HIGHLIGHT_UNCLIP = 1
    const val HIGHLIGHT_BLEND = 2
    const val HIGHLIGHT_REBUILD_5 = 5

    // LibRaw output_color: 1 = sRGB, 2 = Adobe RGB, 4 = ProPhoto RGB
    const val COLORSPACE_SRGB = 1

    // LibRaw demosaic quality: 0 = linear, 3 = AHD (X-Trans automatically uses Markesteijn)
    const val DEMOSAIC_LINEAR = 0
    const val DEMOSAIC_AHD = 3

    val isNativeAvailable: Boolean
        get() = LibRawNativeBridge.ensureLoaded()

    fun inspectMetadata(rawFile: File): RawSensorMetadata? {
        if (!rawFile.isFile) return null
        val session = LibRawNativeBridge.openFile(rawFile.absolutePath) ?: return null
        return session.use { it.readMetadata() }
    }

    fun decodeLinear16(
        rawFile: File,
        isPreview: Boolean,
        maxDimensionPx: Int,
        wbMode: Int = WB_AS_SHOT,
        customWbMul: FloatArray? = null,
        highlightMode: Int = HIGHLIGHT_BLEND,
        outputColorSpace: Int = COLORSPACE_SRGB
    ): Pair<RawSensorMetadata, DecodedLinear16Raw>? {
        if (!rawFile.isFile) return null
        val session = LibRawNativeBridge.openFile(rawFile.absolutePath) ?: return null
        return session.use { s ->
            val meta = s.readMetadata() ?: return@use null
            val quality = if (isPreview) DEMOSAIC_LINEAR else DEMOSAIC_AHD
            val decoded = s.decodeLinear16(
                halfSize = isPreview,
                demosaicQuality = quality,
                wbMode = wbMode,
                customWbMul = customWbMul,
                highlightMode = highlightMode,
                outputColorSpace = outputColorSpace,
                maxDimensionPx = maxDimensionPx
            ) ?: return@use null
            meta to decoded
        }
    }

    /**
     * Decodes a camera RAW file into a software `ARGB_8888` [Bitmap] using true 16-bit linear
     * demosaicing, camera As-Shot WB, camera color matrix, and highlight recovery shoulder blend
     * (suited for `LayerPhotoEditorScreen`, `AiImageEnhancerEngine`, and convert/burst pipelines).
     */
    fun decodeDevelopedArgbBitmap(
        rawFile: File,
        maxDimensionPx: Int,
        isPreview: Boolean = false,
        exposureBoostEv: Float = 0f
    ): Bitmap? {
        val (_, decoded) = decodeLinear16(
            rawFile = rawFile,
            isPreview = isPreview,
            maxDimensionPx = maxDimensionPx,
            wbMode = WB_AS_SHOT,
            highlightMode = HIGHLIGHT_BLEND
        ) ?: return null
        return developLinear16ToArgbBitmap(decoded, exposureBoostEv = exposureBoostEv)
    }

    /**
     * Maps normalized linear 16-bit sensor data through subtle highlight shoulder compression and
     * IEC 61966-2-1 sRGB encoding into a software `ARGB_8888` [Bitmap].
     */
    fun developLinear16ToArgbBitmap(
        decoded: DecodedLinear16Raw,
        exposureBoostEv: Float = 0f
    ): Bitmap {
        val w = decoded.width
        val h = decoded.height
        val src = decoded.rgb16Interleaved
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rowArgb = IntArray(w)
        val inv = 1.0f / 65535.0f
        val gain = if (kotlin.math.abs(exposureBoostEv) > 0.01f) {
            Math.pow(2.0, exposureBoostEv.toDouble()).toFloat()
        } else {
            1.0f
        }
        var srcIdx = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = (src[srcIdx].toInt() and 0xFFFF) * inv * gain
                var g = (src[srcIdx + 1].toInt() and 0xFFFF) * inv * gain
                var b = (src[srcIdx + 2].toInt() and 0xFFFF) * inv * gain
                srcIdx += 3
                // Gentle highlight shoulder preserves detail near saturation without harsh clipping
                if (r > 0.85f) r = 0.85f + (r - 0.85f) / (1f + (r - 0.85f) * 1.5f)
                if (g > 0.85f) g = 0.85f + (g - 0.85f) / (1f + (g - 0.85f) * 1.5f)
                if (b > 0.85f) b = 0.85f + (b - 0.85f) / (1f + (b - 0.85f) * 1.5f)
                val ri = (RawTileMathProcessor.linearToSrgb(r) * 255f).roundToInt().coerceIn(0, 255)
                val gi = (RawTileMathProcessor.linearToSrgb(g) * 255f).roundToInt().coerceIn(0, 255)
                val bi = (RawTileMathProcessor.linearToSrgb(b) * 255f).roundToInt().coerceIn(0, 255)
                rowArgb[x] = Color.rgb(ri, gi, bi)
            }
            bmp.setPixels(rowArgb, 0, w, 0, y, w, 1)
        }
        return bmp
    }

    fun copyLinear16RowToFloat(
        decoded: DecodedLinear16Raw,
        y: Int,
        outRowRgb: FloatArray
    ) {
        val w = decoded.width
        val src = decoded.rgb16Interleaved
        var srcPos = y * w * 3
        var dstPos = 0
        val inv = 1.0f / 65535.0f
        for (x in 0 until w) {
            outRowRgb[dstPos++] = (src[srcPos++].toInt() and 0xFFFF) * inv
            outRowRgb[dstPos++] = (src[srcPos++].toInt() and 0xFFFF) * inv
            outRowRgb[dstPos++] = (src[srcPos++].toInt() and 0xFFFF) * inv
        }
    }
}
