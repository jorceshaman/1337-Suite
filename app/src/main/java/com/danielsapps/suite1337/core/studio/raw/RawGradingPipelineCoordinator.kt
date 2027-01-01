package com.danielsapps.suite1337.core.studio.raw

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.studio.color.Lut3dTable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Coordinates tiled per-pixel RAW develop math plus spatial Lightroom passes (Dehaze, Clarity,
 * Texture, CA/Lens Distortion/Vignette, and composable Boolean Local Adjustment Masks) so
 * [RawDevelopEngine] stays compact and strictly below 800 lines.
 */
object RawGradingPipelineCoordinator {

    /**
     * Runs the complete develop pipeline on [rgbFloat] (`width * height * 3` contiguous floats)
     * in-place:
     * 1) Linear exposure / WB / highlight recovery / basic tones / tone curve / HSL / Color Wheels / RGB Curves / 3D LUT
     * 2) Dark-channel Dehaze + midtone Clarity + fine Texture
     * 3) Optics (Brown-Conrady distortion, radial CA, vignette)
     * 4) Composable Boolean Local Adjustment Masks
     */
    fun applyFullFloatPipeline(
        rgbFloat: FloatArray,
        width: Int,
        height: Int,
        params: RawDevelopParams,
        toneLut: FloatArray,
        lutTable: Lut3dTable?,
        isLinearSensorInput: Boolean = false,
        tileRows: Int = 128
    ) {
        val safe = params.sanitized()
        val curveLuts = if (safe.grading.rgbCurves.isIdentity) {
            null
        } else {
            RawLightroomGradingEngine.RgbCurvesLutSet.fromParams(safe.grading.rgbCurves)
        }
        val wbMul = FloatArray(3)
        val tmpLut = FloatArray(3)

        val rowCount = height.coerceAtLeast(0)
        val tileBuf = FloatArray(width * min(tileRows, maxOf(1, rowCount)) * 3)
        var y = 0
        while (y < rowCount) {
            val rows = min(tileRows, rowCount - y)
            val pixels = width * rows
            val floats = pixels * 3
            val off = y * width * 3
            System.arraycopy(rgbFloat, off, tileBuf, 0, floats)
            if (isLinearSensorInput || !safe.isIdentity) {
                RawTileMathProcessor.processFloatRgbTile(
                    rgbTile = tileBuf,
                    pixelCount = pixels,
                    params = safe,
                    toneLut = toneLut,
                    lut3d = lutTable,
                    wbMul = wbMul,
                    tmpLutRgb = tmpLut,
                    isLinearSensorInput = isLinearSensorInput,
                    grading = safe.grading,
                    rgbCurveLuts = curveLuts
                )
                System.arraycopy(tileBuf, 0, rgbFloat, off, floats)
            }
            y += rows
        }

        val optics = safe.grading.optics
        if (optics.hasSpatialPresence) {
            RawDehazeAndOpticsEngine.applyDehazeFloatRgb(rgbFloat, width, height, optics.dehaze)
            RawDehazeAndOpticsEngine.applyClarityAndTextureFloatRgb(rgbFloat, width, height, optics.clarity, optics.texture)
        }
        if (optics.hasOptics) {
            RawDehazeAndOpticsEngine.applyOpticsFloatRgb(rgbFloat, width, height, optics)
        }
        if (safe.grading.localMasks.isNotEmpty()) {
            RawLocalMaskEngine.applyLocalMasksFloatRgb(rgbFloat, width, height, safe.grading.localMasks)
        }
    }

    /** Converts an `ARGB_8888` or `RGBA_F16` [Bitmap] into a contiguous float32 RGB array. */
    fun bitmapToFloatRgb(bitmap: Bitmap, isF16: Boolean): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val out = FloatArray(w * h * 3)
        if (isF16 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val rowBytes = bitmap.rowBytes
            val direct = ByteBuffer.allocateDirect(rowBytes * h).order(ByteOrder.nativeOrder())
            bitmap.copyPixelsToBuffer(direct)
            direct.rewind()
            val shorts = direct.asShortBuffer()
            val stride = rowBytes / 2
            var dst = 0
            for (y in 0 until h) {
                var src = y * stride
                for (x in 0 until w) {
                    out[dst++] = RawTileMathProcessor.halfBitsToFloat(shorts.get(src))
                    out[dst++] = RawTileMathProcessor.halfBitsToFloat(shorts.get(src + 1))
                    out[dst++] = RawTileMathProcessor.halfBitsToFloat(shorts.get(src + 2))
                    src += 4
                }
            }
            return out
        }
        val argbBitmap = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else (bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap)
        try {
            val row = IntArray(w)
            var dst = 0
            for (y in 0 until h) {
                argbBitmap.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val px = row[x]
                    out[dst++] = ((px ushr 16) and 0xFF) / 255f
                    out[dst++] = ((px ushr 8) and 0xFF) / 255f
                    out[dst++] = (px and 0xFF) / 255f
                }
            }
        } finally {
            if (argbBitmap !== bitmap && !argbBitmap.isRecycled) argbBitmap.recycle()
        }
        return out
    }

    /** Full-frame export helper used when Dehaze, Optics, or Local Masks require spatial context. */
    suspend fun exportFullFrameWithGrading(
        width: Int,
        height: Int,
        format: RawExportFormat,
        quality: Int,
        scratch: File,
        params: RawDevelopParams,
        toneLut: FloatArray,
        lutTable: Lut3dTable?,
        transcoder: ImageFormatTranscoder,
        isLinearSensorInput: Boolean,
        fillRow: (y: Int, rowRgb: FloatArray) -> Unit,
        ultraHdrSource: DecodedLinear16Raw? = null
    ) {
        val fullRgb = FloatArray(width * height * 3)
        val rowBuf = FloatArray(width * 3)
        for (y in 0 until height) {
            fillRow(y, rowBuf)
            System.arraycopy(rowBuf, 0, fullRgb, y * width * 3, width * 3)
        }
        applyFullFloatPipeline(
            rgbFloat = fullRgb, width = width, height = height, params = params,
            toneLut = toneLut, lutTable = lutTable, isLinearSensorInput = isLinearSensorInput,
            tileRows = RawDevelopEngine.TILE_ROWS
        )
        if (format == RawExportFormat.PNG_16BIT) {
            scratch.outputStream().use { out ->
                Png16BitEncoder.encodeStreaming(width, height, out, Deflater.BEST_SPEED) { y, rowRgb ->
                    System.arraycopy(fullRgb, y * width * 3, rowRgb, 0, width * 3)
                }
            }
            return
        }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val rowArgb = IntArray(width)
            var src = 0
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val ri = (fullRgb[src].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                    val gi = (fullRgb[src + 1].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                    val bi = (fullRgb[src + 2].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                    rowArgb[x] = Color.rgb(ri, gi, bi)
                    src += 3
                }
                bmp.setPixels(rowArgb, 0, width, 0, y, width, 1)
            }
            if (format == RawExportFormat.ULTRA_HDR_JPEG &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                ultraHdrSource != null
            ) {
                val hdrBmp = UltraHdrGainmapSynthesizer.synthesizeUltraHdrBitmap(
                    decoded = ultraHdrSource,
                    sdrBitmap = bmp,
                    exposureBoostEv = params.exposureEv
                )
                try {
                    scratch.outputStream().use { out ->
                        hdrBmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(10, 100), out)
                    }
                } finally {
                    if (hdrBmp !== bmp && !hdrBmp.isRecycled) hdrBmp.recycle()
                }
            } else {
                val imageFmt = when (format) {
                    RawExportFormat.WEBP_LOSSLESS -> ImageOutputFormat.WEBP_LOSSLESS
                    RawExportFormat.WEBP_LOSSY -> ImageOutputFormat.WEBP
                    RawExportFormat.JPEG, RawExportFormat.ULTRA_HDR_JPEG -> ImageOutputFormat.JPEG
                    RawExportFormat.PNG_16BIT -> ImageOutputFormat.PNG
                }
                transcoder.encodeBitmapToFile(bmp, imageFmt, quality.coerceIn(10, 100), scratch)
            }
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }
}
