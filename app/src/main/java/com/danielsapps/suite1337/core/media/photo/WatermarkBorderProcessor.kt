package com.danielsapps.suite1337.core.media.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.PhotoBorderStyle
import com.danielsapps.suite1337.core.media.PhotoWatermarkMode
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.ui.settings.labelRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Applies customizable Text, PNG Logo, or automatic EXIF Date / Camera Model watermarks
 * as well as Polaroid, Gallery White Mat, or Color-Matched Matting borders to photos.
 */
class WatermarkBorderProcessor(
    private val context: Context,
    private val transcoder: ImageFormatTranscoder,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage
) {

    suspend fun readExifStampText(uri: Uri): String = withContext(Dispatchers.IO) {
        val parts = mutableListOf<String>()
        runCatching {
            storage.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val rawDate = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)
                val formattedDate = rawDate?.take(10)?.replace(':', '-')
                if (!formattedDate.isNullOrBlank()) {
                    parts += formattedDate
                }
                val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
                val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
                val camera = when {
                    model.isNotBlank() && make.isNotBlank() && model.startsWith(make, ignoreCase = true) -> model
                    model.isNotBlank() && make.isNotBlank() -> "$make $model"
                    model.isNotBlank() -> model
                    make.isNotBlank() -> make
                    else -> ""
                }
                if (camera.isNotBlank()) {
                    parts += camera
                }
            }
        }
        if (parts.isEmpty()) {
            SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        } else {
            parts.joinToString("  •  ")
        }
    }

    suspend fun executeWatermarkBorder(
        job: MediaJob.WatermarkBorderImage,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        emitProgress(
            MediaProgress.Running(
                percent = 12,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = storage.getString(R.string.photo_proc_decoding_photo)
            )
        )
        val meta = runCatching { inspector.inspect(job.inputUri) }.getOrNull()
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: "photo"
        val exifText = if (job.watermarkMode == PhotoWatermarkMode.EXIF_AUTO ||
            (job.borderStyle == PhotoBorderStyle.POLAROID && job.polaroidCaption.isBlank())
        ) {
            readExifStampText(job.inputUri)
        } else {
            ""
        }

        val source = transcoder.decodeBitmap(job.inputUri, maxDimensionPx = ImageFormatTranscoder.MAX_SAFE_DIMENSION_PX)
        val logo = if (job.watermarkMode == PhotoWatermarkMode.LOGO_PNG && job.watermarkLogoUri != null) {
            runCatching { transcoder.decodeBitmap(job.watermarkLogoUri, maxDimensionPx = 1024) }.getOrNull()
        } else {
            null
        }

        var composed: Bitmap? = null
        val scratch = storage.createScratchFile("wm_border", job.outputFormat.extension)
        try {
            emitProgress(
                MediaProgress.Running(
                    percent = 50,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = storage.getString(R.string.photo_proc_wm_rendering)
                )
            )
            composed = renderWatermarkAndBorder(
                source = source,
                watermarkMode = job.watermarkMode,
                watermarkText = job.watermarkText,
                logoBitmap = logo,
                exifStampText = exifText,
                watermarkPosition = job.watermarkPosition,
                watermarkOpacity = job.watermarkOpacity,
                watermarkScaleFraction = job.watermarkScaleFraction,
                watermarkColorArgb = job.watermarkColorArgb,
                borderStyle = job.borderStyle,
                borderWidthPercent = job.borderWidthPercent,
                borderColorArgb = job.borderColorArgb,
                polaroidCaption = job.polaroidCaption
            )

            // Preserve API 34+ Gainmap when canvas dimensions match source (no border added)
            if (job.borderStyle == PhotoBorderStyle.NONE) {
                ImageFormatTranscoder.copyGainmapIfPresent(source, composed)
            }

            emitProgress(
                MediaProgress.Running(
                    percent = 80,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = storage.getString(
                        R.string.photo_proc_encoding_format,
                        storage.getString(job.outputFormat.labelRes)
                    )
                )
            )
            transcoder.encodeBitmapToFile(composed, job.outputFormat, job.quality, scratch)
            if (job.stripExif) {
                ImageFormatTranscoder.scrubSensitiveExifTags(scratch)
            }

            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${baseName}_framed",
                extension = job.outputFormat.extension,
                mimeType = job.outputFormat.mimeType,
                resolutionLabel = "${composed.width}x${composed.height}",
                codecLabel = job.outputFormat.extension,
                toolLabel = if (job.borderStyle != PhotoBorderStyle.NONE) "border" else "watermark"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.NATIVE_IMAGE
                )
            )
        } finally {
            if (!source.isRecycled) source.recycle()
            if (logo != null && !logo.isRecycled) logo.recycle()
            if (composed != null && composed !== source && !composed.isRecycled) composed.recycle()
            scratch.delete()
        }
    }

    /**
     * Pure rendering method shared by both live Compose preview and full-resolution export.
     */
    fun renderWatermarkAndBorder(
        source: Bitmap,
        watermarkMode: PhotoWatermarkMode,
        watermarkText: String,
        logoBitmap: Bitmap?,
        exifStampText: String,
        watermarkPosition: WatermarkPosition,
        watermarkOpacity: Float,
        watermarkScaleFraction: Float,
        watermarkColorArgb: Int,
        borderStyle: PhotoBorderStyle,
        borderWidthPercent: Int,
        borderColorArgb: Int,
        polaroidCaption: String
    ): Bitmap {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val shortSide = min(srcW, srcH)
        val pct = borderWidthPercent.coerceIn(2, 25) / 100f

        val padSide: Int
        val padTop: Int
        val padBottom: Int
        val resolvedBorderColor: Int

        when (borderStyle) {
            PhotoBorderStyle.NONE -> {
                padSide = 0
                padTop = 0
                padBottom = 0
                resolvedBorderColor = Color.TRANSPARENT
            }
            PhotoBorderStyle.POLAROID -> {
                val basePad = (shortSide * max(pct, 0.055f)).roundToInt().coerceAtLeast(16)
                padSide = basePad
                padTop = basePad
                padBottom = (basePad * 3.4f).roundToInt()
                resolvedBorderColor = if (borderColorArgb == 0) 0xFFFAF8F5.toInt() else borderColorArgb
            }
            PhotoBorderStyle.GALLERY_MAT -> {
                val basePad = (shortSide * pct).roundToInt().coerceAtLeast(12)
                padSide = basePad
                padTop = basePad
                padBottom = basePad
                resolvedBorderColor = if (borderColorArgb == 0) 0xFFFFFFFF.toInt() else borderColorArgb
            }
            PhotoBorderStyle.COLOR_MATCHED -> {
                val basePad = (shortSide * pct).roundToInt().coerceAtLeast(12)
                padSide = basePad
                padTop = basePad
                padBottom = basePad
                val palette = ColorPaletteAndQrEngine.extractDominantPalette(source, 4)
                val dominant = palette.firstOrNull()?.argb ?: 0xFF202226.toInt()
                // Soften saturation slightly for an elevated gallery mat look
                resolvedBorderColor = softenForMat(dominant)
            }
        }

        val rawOutW = srcW + padSide * 2
        val rawOutH = srcH + padTop + padBottom
        val scale = if (max(rawOutW, rawOutH) > ImageFormatTranscoder.MAX_SAFE_DIMENSION_PX) {
            ImageFormatTranscoder.MAX_SAFE_DIMENSION_PX.toFloat() / max(rawOutW, rawOutH).toFloat()
        } else {
            1f
        }
        val outW = (rawOutW * scale).roundToInt().coerceAtLeast(16)
        val outH = (rawOutH * scale).roundToInt().coerceAtLeast(16)
        val imgLeft = (padSide * scale).roundToInt()
        val imgTop = (padTop * scale).roundToInt()
        val imgW = (srcW * scale).roundToInt().coerceAtLeast(8)
        val imgH = (srcH * scale).roundToInt().coerceAtLeast(8)
        val imageRect = Rect(imgLeft, imgTop, imgLeft + imgW, imgTop + imgH)

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        if (borderStyle != PhotoBorderStyle.NONE) {
            canvas.drawColor(resolvedBorderColor)
        }

        // Draw photo inside the framed rect
        canvas.drawBitmap(source, null, imageRect, bitmapPaint)

        // Subtle inner keyline for Gallery Mat & Polaroid
        if (borderStyle == PhotoBorderStyle.GALLERY_MAT || borderStyle == PhotoBorderStyle.POLAROID) {
            val keylinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = max(1f, min(outW, outH) * 0.0018f)
                color = if (isLightColor(resolvedBorderColor)) 0x24000000 else 0x33FFFFFF
            }
            canvas.drawRect(imageRect, keylinePaint)
        }

        // Polaroid chin caption
        if (borderStyle == PhotoBorderStyle.POLAROID) {
            val caption = polaroidCaption.trim().ifBlank {
                if (watermarkMode == PhotoWatermarkMode.EXIF_AUTO) exifStampText else ""
            }
            if (caption.isNotBlank()) {
                val chinTop = imageRect.bottom
                val chinHeight = (outH - chinTop).coerceAtLeast(1)
                val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isLightColor(resolvedBorderColor)) 0xFF2B2B2B.toInt() else 0xFFF2F2F2.toInt()
                    textSize = (chinHeight * 0.28f).coerceIn(14f, 96f)
                    typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
                    textAlign = Paint.Align.CENTER
                }
                val fm = captionPaint.fontMetrics
                val baseline = chinTop + chinHeight * 0.52f - (fm.ascent + fm.descent) / 2f
                canvas.drawText(caption, outW / 2f, baseline, captionPaint)
            }
        }

        // Apply Watermark over the image rect
        val alphaInt = (watermarkOpacity.coerceIn(0.05f, 1f) * 255f).roundToInt()
        when (watermarkMode) {
            PhotoWatermarkMode.NONE -> Unit
            PhotoWatermarkMode.TEXT, PhotoWatermarkMode.EXIF_AUTO -> {
                val resolvedText = if (watermarkMode == PhotoWatermarkMode.EXIF_AUTO) {
                    exifStampText
                } else {
                    watermarkText.trim()
                }
                if (resolvedText.isNotBlank()) {
                    drawTextWatermark(
                        canvas = canvas,
                        bounds = imageRect,
                        text = resolvedText,
                        position = watermarkPosition,
                        scaleFraction = watermarkScaleFraction,
                        colorArgb = watermarkColorArgb,
                        alphaInt = alphaInt
                    )
                }
            }
            PhotoWatermarkMode.LOGO_PNG -> {
                if (logoBitmap != null && !logoBitmap.isRecycled) {
                    drawLogoWatermark(
                        canvas = canvas,
                        bounds = imageRect,
                        logo = logoBitmap,
                        position = watermarkPosition,
                        scaleFraction = watermarkScaleFraction,
                        alphaInt = alphaInt
                    )
                }
            }
        }

        return output
    }

    private fun drawTextWatermark(
        canvas: Canvas,
        bounds: Rect,
        text: String,
        position: WatermarkPosition,
        scaleFraction: Float,
        colorArgb: Int,
        alphaInt: Int
    ) {
        val margin = (min(bounds.width(), bounds.height()) * 0.04f).coerceAtLeast(12f)
        val baseSize = (min(bounds.width(), bounds.height()) * (0.032f + scaleFraction.coerceIn(0.05f, 0.5f) * 0.14f))
            .coerceIn(14f, 160f)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (colorArgb and 0x00FFFFFF) or (alphaInt shl 24)
            textSize = baseSize
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(baseSize * 0.14f, 0f, baseSize * 0.06f, Color.argb((alphaInt * 0.7f).roundToInt(), 0, 0, 0))
        }

        // Ensure text fits horizontally inside image bounds
        val maxTextW = (bounds.width() - margin * 2f).coerceAtLeast(32f)
        val measured = paint.measureText(text)
        if (measured > maxTextW && measured > 0f) {
            paint.textSize = paint.textSize * (maxTextW / measured)
        }

        val fm = paint.fontMetrics
        val x: Float
        val y: Float
        when (position) {
            WatermarkPosition.TOP_LEFT -> {
                paint.textAlign = Paint.Align.LEFT
                x = bounds.left + margin
                y = bounds.top + margin - fm.ascent
            }
            WatermarkPosition.TOP_RIGHT -> {
                paint.textAlign = Paint.Align.RIGHT
                x = bounds.right - margin
                y = bounds.top + margin - fm.ascent
            }
            WatermarkPosition.BOTTOM_LEFT -> {
                paint.textAlign = Paint.Align.LEFT
                x = bounds.left + margin
                y = bounds.bottom - margin - fm.descent
            }
            WatermarkPosition.BOTTOM_RIGHT -> {
                paint.textAlign = Paint.Align.RIGHT
                x = bounds.right - margin
                y = bounds.bottom - margin - fm.descent
            }
            WatermarkPosition.CENTER -> {
                paint.textAlign = Paint.Align.CENTER
                x = bounds.exactCenterX()
                y = bounds.exactCenterY() - (fm.ascent + fm.descent) / 2f
            }
        }
        canvas.drawText(text, x, y, paint)
    }

    private fun drawLogoWatermark(
        canvas: Canvas,
        bounds: Rect,
        logo: Bitmap,
        position: WatermarkPosition,
        scaleFraction: Float,
        alphaInt: Int
    ) {
        val margin = (min(bounds.width(), bounds.height()) * 0.04f).roundToInt().coerceAtLeast(10)
        val targetMax = (min(bounds.width(), bounds.height()) * scaleFraction.coerceIn(0.08f, 0.6f))
            .roundToInt()
            .coerceAtLeast(24)
        val logoScale = min(targetMax.toFloat() / logo.width.coerceAtLeast(1), targetMax.toFloat() / logo.height.coerceAtLeast(1))
        val drawW = (logo.width * logoScale).roundToInt().coerceAtLeast(12)
        val drawH = (logo.height * logoScale).roundToInt().coerceAtLeast(12)

        val left: Int
        val top: Int
        when (position) {
            WatermarkPosition.TOP_LEFT -> {
                left = bounds.left + margin
                top = bounds.top + margin
            }
            WatermarkPosition.TOP_RIGHT -> {
                left = bounds.right - margin - drawW
                top = bounds.top + margin
            }
            WatermarkPosition.BOTTOM_LEFT -> {
                left = bounds.left + margin
                top = bounds.bottom - margin - drawH
            }
            WatermarkPosition.BOTTOM_RIGHT -> {
                left = bounds.right - margin - drawW
                top = bounds.bottom - margin - drawH
            }
            WatermarkPosition.CENTER -> {
                left = bounds.centerX() - drawW / 2
                top = bounds.centerY() - drawH / 2
            }
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = alphaInt
        }
        canvas.drawBitmap(logo, null, Rect(left, top, left + drawW, top + drawH), paint)
    }

    private fun softenForMat(argb: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(argb, hsv)
        hsv[1] = (hsv[1] * 0.42f).coerceIn(0.06f, 0.45f)
        hsv[2] = hsv[2].coerceIn(0.16f, 0.92f)
        return Color.HSVToColor(0xFF, hsv)
    }

    private fun isLightColor(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val luma = 0.299 * r + 0.587 * g + 0.114 * b
        return luma >= 140.0
    }
}
