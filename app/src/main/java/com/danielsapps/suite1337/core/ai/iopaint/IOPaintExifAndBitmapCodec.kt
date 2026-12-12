package com.danielsapps.suite1337.core.ai.iopaint

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.ExtendedExifMetadataCodec
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Bitmap encoding/decoding, outpainting border padding, EXIF metadata preservation/scrubbing,
 * and non-destructive export helpers for Self-Hosted IOPaint Studio and batch jobs.
 */
object IOPaintExifAndBitmapCodec {

    fun encodeBitmapToPngBytes(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream(maxOf(16 * 1024, bitmap.width * bitmap.height / 2))
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
            throw IOException("Failed to encode PNG bytes for IOPaint request.")
        }
        return out.toByteArray()
    }

    fun encodeAlphaMaskToPngBytes(alpha: FloatArray, width: Int, height: Int): ByteArray {
        require(width > 0 && height > 0 && alpha.size == width * height) {
            "Mask dimensions ($width×$height) do not match buffer size (${alpha.size})."
        }
        val pixels = IntArray(width * height)
        for (i in pixels.indices) {
            val v = (alpha[i].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            pixels[i] = Color.rgb(v, v, v)
        }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            bmp.setPixels(pixels, 0, width, 0, 0, width, height)
            encodeBitmapToPngBytes(bmp)
        } finally {
            bmp.recycle()
        }
    }

    fun decodeImageBytesToBitmap(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    fun decodeMaskPngBytesToAlpha(bytes: ByteArray): Triple<Int, Int, FloatArray>? {
        val bmp = decodeImageBytesToBitmap(bytes) ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val alpha = FloatArray(w * h) { idx ->
                val p = pixels[idx]
                val a = Color.alpha(p) / 255f
                val lum = (Color.red(p) * 0.299f + Color.green(p) * 0.587f + Color.blue(p) * 0.114f) / 255f
                if (a < 0.99f && lum > 0.01f) maxOf(lum, a) else if (a < 0.99f) a else lum
            }
            Triple(w, h, alpha)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Builds a pre-expanded image + mask pair for models that lack native IOPaint `use_extender`
     * parameters. The expanded border repeats clamped edge pixels and sets a `seamOverlapPx`
     * band inside the original border so diffusion blends smoothly without hard seams.
     */
    fun buildPreExpandedOutpaintPair(
        source: Bitmap,
        padding: OutpaintPadding,
        seamOverlapPx: Int = 8
    ): Pair<Bitmap, FloatArray> {
        val l = padding.leftPx.coerceAtLeast(0)
        val t = padding.topPx.coerceAtLeast(0)
        val r = padding.rightPx.coerceAtLeast(0)
        val b = padding.bottomPx.coerceAtLeast(0)
        val outW = source.width + l + r
        val outH = source.height + t + b

        val expanded = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(expanded)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        // Fill base with stretched edge context so border regions start with matching hues
        canvas.drawBitmap(source, null, Rect(0, 0, outW, outH), paint)
        canvas.drawBitmap(source, l.toFloat(), t.toFloat(), null)

        val innerL = (l + seamOverlapPx).coerceIn(0, outW)
        val innerT = (t + seamOverlapPx).coerceIn(0, outH)
        val innerR = (l + source.width - seamOverlapPx).coerceIn(innerL, outW)
        val innerB = (t + source.height - seamOverlapPx).coerceIn(innerT, outH)

        val mask = FloatArray(outW * outH)
        for (y in 0 until outH) {
            val rowOff = y * outW
            val inKeepY = y in innerT until innerB
            for (x in 0 until outW) {
                val keep = inKeepY && (x in innerL until innerR)
                mask[rowOff + x] = if (keep) 0f else 1f
            }
        }
        return expanded to mask
    }

    /**
     * Applies user EXIF preference to a temporary export file prior to committing via
     * [ExportDestinationManager]. Always resets `TAG_ORIENTATION` to `ORIENTATION_NORMAL`
     * because decoded bitmaps are already upright in memory.
     */
    suspend fun applyExifPolicy(
        context: Context,
        sourceUri: Uri?,
        targetFile: File,
        outputWidth: Int,
        outputHeight: Int,
        preserveExif: Boolean,
        preserveGps: Boolean = false,
        format: LocalAiExportFormat = inferLocalFormat(targetFile)
    ): Long? = withContext(Dispatchers.IO) {
        val enhancerFormat = when (format) {
            LocalAiExportFormat.PNG -> EnhancerOutputFormat.PNG
            LocalAiExportFormat.JPEG -> EnhancerOutputFormat.JPEG
            LocalAiExportFormat.WEBP -> EnhancerOutputFormat.WEBP
        }
        ExtendedExifMetadataCodec.applyExtendedMetadata(
            context = context,
            sourceUri = sourceUri,
            targetFile = targetFile,
            format = enhancerFormat,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            preserveExif = preserveExif,
            preserveGps = preserveGps
        )
    }

    private fun inferLocalFormat(targetFile: File): LocalAiExportFormat {
        return when (targetFile.extension.lowercase(Locale.US)) {
            "png" -> LocalAiExportFormat.PNG
            "webp" -> LocalAiExportFormat.WEBP
            else -> LocalAiExportFormat.JPEG
        }
    }

    suspend fun exportIOPaintBitmapNonDestructively(
        context: Context,
        exportDestinationManager: ExportDestinationManager,
        bitmap: Bitmap,
        sourceUri: Uri?,
        originalName: String,
        format: LocalAiExportFormat,
        toolLabel: String,
        preserveExif: Boolean
    ): Uri = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "media_scratch/iopaint_exports").apply { mkdirs() }
        val tempFile = File(tempDir, "iopaint_${System.currentTimeMillis()}.${format.extension}")
        try {
            tempFile.outputStream().use { out ->
                val compressFormat = when (format) {
                    LocalAiExportFormat.PNG -> Bitmap.CompressFormat.PNG
                    LocalAiExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    LocalAiExportFormat.WEBP -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Bitmap.CompressFormat.WEBP_LOSSLESS
                        } else {
                            @Suppress("DEPRECATION")
                            Bitmap.CompressFormat.WEBP
                        }
                    }
                }
                val quality = if (format == LocalAiExportFormat.JPEG) 94 else 100
                if (!bitmap.compress(compressFormat, quality, out)) {
                    throw IOException("Failed to encode IOPaint export image.")
                }
            }

            val dateTakenMs = applyExifPolicy(
                context = context,
                sourceUri = sourceUri,
                targetFile = tempFile,
                outputWidth = bitmap.width,
                outputHeight = bitmap.height,
                preserveExif = preserveExif,
                preserveGps = false,
                format = format
            )

            exportDestinationManager.exportFile(
                sourceFile = tempFile,
                extension = format.extension,
                mimeType = format.mimeType,
                filenameContext = ExportFilenameContext(
                    originalName = originalName,
                    resolution = "${bitmap.width}x${bitmap.height}",
                    tool = toolLabel
                ),
                dateTakenMs = dateTakenMs
            )
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private fun parseExifDateMs(raw: String?): Long? {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val fmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getDefault()
            }
            fmt.parse(clean)?.time
        }.getOrNull()
    }

    private val PRESERVABLE_EXIF_TAGS = listOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_COLOR_SPACE
    )
}
