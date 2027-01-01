package com.danielsapps.suite1337.core.media.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class IdPhotoPreset(
    val id: String,
    val widthPx300Dpi: Int,
    val heightPx300Dpi: Int,
    val label: String
) {
    US_2X2_IN("us_2x2", 600, 600, "US 2×2 in"),
    EU_UK_35X45_MM("eu_uk_35x45", 413, 531, "EU / UK 35×45 mm"),
    VISA_33X48_MM("visa_33x48", 390, 567, "33×48 mm")
}

data class IdTileRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

/**
 * Pure-JVM `4×6 in` (`1200×1800 px @ 300 DPI`) multi-up layout calculator for passport / ID sheets.
 */
object IdSheetLayoutCalculator {
    const val SHEET_4X6_WIDTH_PX = 1200
    const val SHEET_4X6_HEIGHT_PX = 1800

    fun computeMultiUpLayout(
        preset: IdPhotoPreset,
        sheetWidthPx: Int = SHEET_4X6_WIDTH_PX,
        sheetHeightPx: Int = SHEET_4X6_HEIGHT_PX,
        gapPx: Int = 20,
        marginPx: Int = 36
    ): List<IdTileRect> {
        val availW = (sheetWidthPx - marginPx * 2).coerceAtLeast(preset.widthPx300Dpi)
        val availH = (sheetHeightPx - marginPx * 2).coerceAtLeast(preset.heightPx300Dpi)
        val cols = max(1, floor((availW + gapPx).toDouble() / (preset.widthPx300Dpi + gapPx)).toInt())
        val rows = max(1, floor((availH + gapPx).toDouble() / (preset.heightPx300Dpi + gapPx)).toInt())

        val gridW = cols * preset.widthPx300Dpi + (cols - 1) * gapPx
        val gridH = rows * preset.heightPx300Dpi + (rows - 1) * gapPx
        val startX = (sheetWidthPx - gridW) / 2
        val startY = (sheetHeightPx - gridH) / 2

        val tiles = ArrayList<IdTileRect>(cols * rows)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val l = startX + c * (preset.widthPx300Dpi + gapPx)
                val t = startY + r * (preset.heightPx300Dpi + gapPx)
                tiles += IdTileRect(l, t, l + preset.widthPx300Dpi, t + preset.heightPx300Dpi)
            }
        }
        return tiles
    }
}

data class StickerExportResult(
    val stickerUri: Uri,
    val trayIconUri: Uri?,
    val stickerBytes: Int
)

data class IdPhotoExportResult(
    val singleUri: Uri,
    val sheetUri: Uri,
    val copiesOnSheet: Int
)

/**
 * Generates WhatsApp/Telegram `512×512` (`< 100 KB`) WebP stickers (+ optional `96×96` tray icon)
 * and print-ready Passport / ID `4×6 in` multi-up sheets using `modnet-portrait-matting` /
 * `birefnet-lite` / `u2netp` alpha cutouts.
 */
class StickerAndIdPhotoEngine(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val exportDestinationManager: ExportDestinationManager
) {
    suspend fun createWebpSticker512(
        sourceUri: Uri,
        addWhiteBorder: Boolean = true,
        includeTrayIcon: Boolean = true,
        preferredModelId: String? = "birefnet-lite"
    ): StickerExportResult = withContext(Dispatchers.IO) {
        val cutout = loadCutoutOrOriginalBitmap(sourceUri, preferredModelId)
        val canvasBmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val scratchSticker = File(context.cacheDir, "sticker_${System.nanoTime()}.webp")
        val scratchTray = File(context.cacheDir, "sticker_tray_${System.nanoTime()}.webp")
        try {
            val padding = if (addWhiteBorder) 22 else 8
            val maxEdge = 512 - padding * 2
            val scale = min(maxEdge.toFloat() / cutout.width.coerceAtLeast(1), maxEdge.toFloat() / cutout.height.coerceAtLeast(1))
            val drawW = (cutout.width * scale).roundToInt().coerceAtLeast(1)
            val drawH = (cutout.height * scale).roundToInt().coerceAtLeast(1)
            val left = (512 - drawW) / 2
            val top = (512 - drawH) / 2
            val scaled = Bitmap.createScaledBitmap(cutout, drawW, drawH, true)
            val canvas = Canvas(canvasBmp)
            if (addWhiteBorder) {
                val borderBmp = scaled.extractAlpha()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                for (dx in -8..8 step 4) {
                    for (dy in -8..8 step 4) {
                        if (dx * dx + dy * dy <= 64) {
                            canvas.drawBitmap(borderBmp, (left + dx).toFloat(), (top + dy).toFloat(), paint)
                        }
                    }
                }
                borderBmp.recycle()
            }
            canvas.drawBitmap(scaled, left.toFloat(), top.toFloat(), null)
            scaled.recycle()

            val webpBytes = encodeWebpUnderLimit(canvasBmp, maxBytes = 100 * 1024)
            FileOutputStream(scratchSticker).use { it.write(webpBytes) }
            val stickerUri = exportDestinationManager.exportFile(
                sourceFile = scratchSticker,
                extension = "webp",
                mimeType = "image/webp",
                filenameContext = ExportFilenameContext(originalName = "sticker_512.webp", tool = "sticker")
            )

            val trayUri = if (includeTrayIcon) {
                val tray = Bitmap.createScaledBitmap(canvasBmp, 96, 96, true)
                try {
                    val trayBytes = encodeWebpUnderLimit(tray, maxBytes = 50 * 1024)
                    FileOutputStream(scratchTray).use { it.write(trayBytes) }
                    exportDestinationManager.exportFile(
                        sourceFile = scratchTray,
                        extension = "webp",
                        mimeType = "image/webp",
                        filenameContext = ExportFilenameContext(originalName = "sticker_tray_96.webp", tool = "sticker_tray")
                    )
                } finally {
                    tray.recycle()
                }
            } else null

            StickerExportResult(stickerUri, trayUri, webpBytes.size)
        } finally {
            if (!cutout.isRecycled) cutout.recycle()
            if (!canvasBmp.isRecycled) canvasBmp.recycle()
            runCatching { scratchSticker.delete() }
            runCatching { scratchTray.delete() }
        }
    }

    suspend fun createPassportIdPhotosAndSheet(
        sourceUri: Uri,
        preset: IdPhotoPreset,
        backgroundColorArgb: Int = Color.WHITE,
        preferredModelId: String? = "modnet-portrait-matting"
    ): IdPhotoExportResult = withContext(Dispatchers.IO) {
        val cutout = loadCutoutOrOriginalBitmap(sourceUri, preferredModelId)
        val singleBmp = Bitmap.createBitmap(preset.widthPx300Dpi, preset.heightPx300Dpi, Bitmap.Config.ARGB_8888)
        val sheetBmp = Bitmap.createBitmap(
            IdSheetLayoutCalculator.SHEET_4X6_WIDTH_PX,
            IdSheetLayoutCalculator.SHEET_4X6_HEIGHT_PX,
            Bitmap.Config.ARGB_8888
        )
        val singleFile = File(context.cacheDir, "id_single_${System.nanoTime()}.jpg")
        val sheetFile = File(context.cacheDir, "id_sheet_${System.nanoTime()}.jpg")
        try {
            val sCanvas = Canvas(singleBmp)
            sCanvas.drawColor(backgroundColorArgb)
            val srcRatio = cutout.width.toFloat() / cutout.height.coerceAtLeast(1)
            val dstRatio = preset.widthPx300Dpi.toFloat() / preset.heightPx300Dpi.toFloat()
            val cropRect = if (srcRatio > dstRatio) {
                val cw = (cutout.height * dstRatio).roundToInt()
                val x0 = (cutout.width - cw) / 2
                Rect(x0, 0, x0 + cw, cutout.height)
            } else {
                val ch = (cutout.width / dstRatio).roundToInt()
                val y0 = ((cutout.height - ch) * 0.25f).roundToInt().coerceAtLeast(0)
                Rect(0, y0, cutout.width, (y0 + ch).coerceAtMost(cutout.height))
            }
            sCanvas.drawBitmap(cutout, cropRect, Rect(0, 0, preset.widthPx300Dpi, preset.heightPx300Dpi), Paint(Paint.FILTER_BITMAP_FLAG))

            val tiles = IdSheetLayoutCalculator.computeMultiUpLayout(preset)
            val shCanvas = Canvas(sheetBmp)
            shCanvas.drawColor(Color.WHITE)
            val cutPaint = Paint().apply {
                color = Color.argb(110, 120, 120, 120)
                style = Paint.Style.STROKE
                strokeWidth = 2f
                pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
            }
            for (tile in tiles) {
                shCanvas.drawBitmap(singleBmp, tile.left.toFloat(), tile.top.toFloat(), null)
                shCanvas.drawRect(tile.left.toFloat(), tile.top.toFloat(), tile.right.toFloat(), tile.bottom.toFloat(), cutPaint)
            }

            FileOutputStream(singleFile).use { singleBmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            FileOutputStream(sheetFile).use { sheetBmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }

            val singleUri = exportDestinationManager.exportFile(
                sourceFile = singleFile,
                extension = "jpg",
                mimeType = "image/jpeg",
                filenameContext = ExportFilenameContext(originalName = "id_${preset.id}.jpg", tool = "id_photo")
            )
            val sheetUri = exportDestinationManager.exportFile(
                sourceFile = sheetFile,
                extension = "jpg",
                mimeType = "image/jpeg",
                filenameContext = ExportFilenameContext(originalName = "id_sheet_4x6_${preset.id}.jpg", tool = "id_sheet")
            )
            IdPhotoExportResult(singleUri, sheetUri, tiles.size)
        } finally {
            if (!cutout.isRecycled) cutout.recycle()
            if (!singleBmp.isRecycled) singleBmp.recycle()
            if (!sheetBmp.isRecycled) sheetBmp.recycle()
            runCatching { singleFile.delete() }
            runCatching { sheetFile.delete() }
        }
    }

    private suspend fun loadCutoutOrOriginalBitmap(sourceUri: Uri, preferredModelId: String?): Bitmap {
        val original = storage.openInputStream(sourceUri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
            ?: throw IOException("Unable to decode image.")
        val engine = localAiImageEngine ?: return original
        val maskRes = engine.generateSubjectAlphaMask(sourceUri, perJobOverrideModelId = preferredModelId)
        val alphaResult = maskRes.getOrNull() ?: return original
        val mw = alphaResult.maskWidth
        val mh = alphaResult.maskHeight
        val rawAlpha = alphaResult.rawAlpha
        val mask = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888)
        val maskPx = IntArray(mw * mh) { i ->
            val a = (rawAlpha[i].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            Color.argb(a, a, a, a)
        }
        mask.setPixels(maskPx, 0, mw, 0, 0, mw, mh)
        return try {
            val scaledMask = if (mask.width != original.width || mask.height != original.height) {
                Bitmap.createScaledBitmap(mask, original.width, original.height, true)
            } else mask
            val out = Bitmap.createBitmap(original.width, original.height, Bitmap.Config.ARGB_8888)
            val rowSrc = IntArray(original.width)
            val rowMask = IntArray(original.width)
            for (y in 0 until original.height) {
                original.getPixels(rowSrc, 0, original.width, 0, y, original.width, 1)
                scaledMask.getPixels(rowMask, 0, original.width, 0, y, original.width, 1)
                for (x in 0 until original.width) {
                    val alpha = Color.alpha(rowMask[x]).takeIf { it < 255 } ?: Color.red(rowMask[x])
                    rowSrc[x] = (alpha shl 24) or (rowSrc[x] and 0x00FFFFFF)
                }
                out.setPixels(rowSrc, 0, original.width, 0, y, original.width, 1)
            }
            if (scaledMask !== mask) scaledMask.recycle()
            original.recycle()
            out
        } catch (_: Throwable) {
            original
        } finally {
            if (!mask.isRecycled) mask.recycle()
        }
    }

    private fun encodeWebpUnderLimit(bitmap: Bitmap, maxBytes: Int): ByteArray {
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        }
        var best = ByteArray(0)
        var quality = 92
        while (quality >= 15) {
            val baos = ByteArrayOutputStream()
            bitmap.compress(format, quality, baos)
            val bytes = baos.toByteArray()
            best = bytes
            if (bytes.size <= maxBytes) return bytes
            quality -= 8
        }
        return best
    }
}
