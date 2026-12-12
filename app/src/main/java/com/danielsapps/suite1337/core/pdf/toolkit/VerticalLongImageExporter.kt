package com.danielsapps.suite1337.core.pdf.toolkit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

enum class LongImageFormat(
    val extension: String,
    val mimeType: String,
    val maxHeightPx: Int,
    val label: String
) {
    JPG("jpg", "image/jpeg", 32_760, "JPEG"),
    PNG("png", "image/png", 32_760, "PNG"),
    WEBP("webp", "image/webp", 16_383, "WebP")
}

enum class LongImageWidthCap(val widthPx: Int, val label: String) {
    W_1080(1080, "1080 px"),
    W_1440(1440, "1440 px"),
    W_2160(2160, "2160 px")
}

data class LongImagePagePlacement(
    val pageIndex: Int,
    val drawTopPx: Int,
    val drawHeightPx: Int
)

data class LongImageLayoutPlan(
    val outputWidthPx: Int,
    val outputHeightPx: Int,
    val dividerHeightPx: Int,
    val placements: List<LongImagePagePlacement>,
    val wasDownscaledForMemory: Boolean
)

/**
 * Pure-JVM OOM-safe vertical stitching dimension planner clamping total canvas width,
 * format max height (`16,383` WebP / `32,760` JPEG & PNG), and total pixel budget (`24M` px).
 */
object LongImageDimensionPlanner {

    const val MAX_TOTAL_PIXELS = 24_000_000L
    const val DEFAULT_DIVIDER_PX = 2

    fun planLayout(
        pageSizesPt: List<Pair<Int, Int>>,
        requestedWidthCapPx: Int,
        format: LongImageFormat,
        includeDividerHairline: Boolean,
        maxTotalPixels: Long = MAX_TOTAL_PIXELS
    ): LongImageLayoutPlan {
        if (pageSizesPt.isEmpty()) {
            return LongImageLayoutPlan(0, 0, 0, emptyList(), false)
        }
        val baseWidth = requestedWidthCapPx.coerceIn(360, 2160)
        val divider = if (includeDividerHairline && pageSizesPt.size > 1) DEFAULT_DIVIDER_PX else 0
        val totalDividers = divider * (pageSizesPt.size - 1)

        val rawHeights = pageSizesPt.map { (w, h) ->
            val safeW = w.coerceAtLeast(1).toDouble()
            val safeH = h.coerceAtLeast(1).toDouble()
            ((safeH / safeW) * baseWidth).roundToInt().coerceAtLeast(16)
        }
        val rawTotalH = rawHeights.sum().toLong() + totalDividers.toLong()
        val rawPixels = baseWidth.toLong() * rawTotalH

        var scale = 1.0
        if (rawTotalH > format.maxHeightPx) {
            scale = min(scale, (format.maxHeightPx - totalDividers).coerceAtLeast(64).toDouble() / rawHeights.sum().coerceAtLeast(1).toDouble())
        }
        if (rawPixels > maxTotalPixels) {
            scale = min(scale, kotlin.math.sqrt(maxTotalPixels.toDouble() / rawPixels.toDouble()))
        }

        val finalWidth = (baseWidth * scale).roundToInt().coerceIn(240, baseWidth)
        val finalHeights = rawHeights.map { h -> (h * scale).roundToInt().coerceAtLeast(8) }
        val maxContentH = (format.maxHeightPx - totalDividers).coerceAtLeast(64)
        var totalContentH = finalHeights.sum()
        val adjustedHeights = if (totalContentH > maxContentH) {
            val factor = maxContentH.toDouble() / totalContentH.coerceAtLeast(1).toDouble()
            finalHeights.map { (it * factor).roundToInt().coerceAtLeast(4) }
        } else {
            finalHeights
        }
        totalContentH = adjustedHeights.sum()

        val placements = ArrayList<LongImagePagePlacement>(adjustedHeights.size)
        var y = 0
        adjustedHeights.forEachIndexed { idx, h ->
            placements += LongImagePagePlacement(pageIndex = idx, drawTopPx = y, drawHeightPx = h)
            y += h
            if (idx < adjustedHeights.lastIndex) y += divider
        }

        return LongImageLayoutPlan(
            outputWidthPx = finalWidth,
            outputHeightPx = y.coerceIn(1, format.maxHeightPx),
            dividerHeightPx = divider,
            placements = placements,
            wasDownscaledForMemory = scale < 0.999
        )
    }
}

/**
 * Stitches selected PDF pages or multi-page scans vertically into a single crisp continuous
 * scroll image (`.jpg`, `.png`, or `.webp`) one rendered page at a time so huge documents never
 * hold multiple full-resolution bitmaps concurrently.
 */
object VerticalLongImageExporter {

    suspend fun exportToLongImage(
        context: Context,
        pageSizes: List<Pair<Int, Int>>,
        widthCap: LongImageWidthCap,
        format: LongImageFormat,
        includeDividerHairline: Boolean,
        outputBaseName: String,
        exportDestinationManager: ExportDestinationManager,
        renderPageBitmap: suspend (pageIndex: Int, targetWidthPx: Int) -> Bitmap,
        onPageProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Uri = withContext(Dispatchers.Default) {
        if (pageSizes.isEmpty()) throw IOException("No pages selected for Long Image export.")
        val plan = LongImageDimensionPlanner.planLayout(
            pageSizesPt = pageSizes,
            requestedWidthCapPx = widthCap.widthPx,
            format = format,
            includeDividerHairline = includeDividerHairline
        )
        val outBmp = Bitmap.createBitmap(
            plan.outputWidthPx,
            plan.outputHeightPx,
            Bitmap.Config.ARGB_8888
        )
        val stagingDir = File(context.cacheDir, "explorer_staging/long_image").apply { mkdirs() }
        val safeBase = outputBaseName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "long_image" }
        val stagedFile = File(stagingDir, "${safeBase}_${System.currentTimeMillis()}.${format.extension}")

        try {
            val canvas = Canvas(outBmp)
            canvas.drawColor(Color.WHITE)
            val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val dividerPaint = Paint().apply { color = Color.rgb(210, 214, 220) }

            plan.placements.forEachIndexed { idx, slot ->
                onPageProgress(idx, plan.placements.size)
                val pageBmp = renderPageBitmap(slot.pageIndex, plan.outputWidthPx)
                try {
                    val dst = Rect(0, slot.drawTopPx, plan.outputWidthPx, slot.drawTopPx + slot.drawHeightPx)
                    canvas.drawBitmap(pageBmp, null, dst, bmpPaint)
                    if (plan.dividerHeightPx > 0 && idx < plan.placements.lastIndex) {
                        canvas.drawRect(
                            0f,
                            (slot.drawTopPx + slot.drawHeightPx).toFloat(),
                            plan.outputWidthPx.toFloat(),
                            (slot.drawTopPx + slot.drawHeightPx + plan.dividerHeightPx).toFloat(),
                            dividerPaint
                        )
                    }
                } finally {
                    if (!pageBmp.isRecycled) pageBmp.recycle()
                }
                onPageProgress(idx + 1, plan.placements.size)
            }

            withContext(Dispatchers.IO) {
                FileOutputStream(stagedFile).use { out ->
                    val compressFmt = when (format) {
                        LongImageFormat.JPG -> Bitmap.CompressFormat.JPEG
                        LongImageFormat.PNG -> Bitmap.CompressFormat.PNG
                        LongImageFormat.WEBP -> if (Build.VERSION.SDK_INT >= 30) {
                            Bitmap.CompressFormat.WEBP_LOSSY
                        } else {
                            @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                        }
                    }
                    outBmp.compress(compressFmt, if (format == LongImageFormat.PNG) 100 else 90, out)
                    out.flush()
                }
            }
        } finally {
            if (!outBmp.isRecycled) outBmp.recycle()
        }

        try {
            exportDestinationManager.exportFile(
                sourceFile = stagedFile,
                extension = format.extension,
                mimeType = format.mimeType,
                filenameContext = ExportFilenameContext(originalName = safeBase, tool = "long_image"),
                useDirectDisplayName = "$safeBase.${format.extension}"
            )
        } finally {
            runCatching { stagedFile.delete() }
        }
    }

    /** Renders a local/staged PDF file directly to a stitched long-image file via `PdfRenderer`. */
    fun renderPdfFileToLongImage(
        pdfFile: File,
        format: LongImageFormat,
        widthCapPx: Int,
        includeDivider: Boolean,
        outputFile: File,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ) {
        val pfd = android.os.ParcelFileDescriptor.open(pdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        pfd.use { descriptor ->
            android.graphics.pdf.PdfRenderer(descriptor).use { renderer ->
                val count = renderer.pageCount
                if (count <= 0) throw IOException("PDF contains no pages.")
                val sizes = List(count) { idx ->
                    renderer.openPage(idx).use { p -> p.width.coerceAtLeast(1) to p.height.coerceAtLeast(1) }
                }
                val plan = LongImageDimensionPlanner.planLayout(
                    pageSizesPt = sizes,
                    requestedWidthCapPx = widthCapPx,
                    format = format,
                    includeDividerHairline = includeDivider
                )
                val outBmp = Bitmap.createBitmap(plan.outputWidthPx, plan.outputHeightPx, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(outBmp)
                    canvas.drawColor(Color.WHITE)
                    val dividerPaint = Paint().apply { color = Color.rgb(210, 214, 220) }
                    plan.placements.forEachIndexed { idx, slot ->
                        onProgress(idx, plan.placements.size)
                        val pageBmp = Bitmap.createBitmap(plan.outputWidthPx, slot.drawHeightPx, Bitmap.Config.ARGB_8888)
                        pageBmp.eraseColor(Color.WHITE)
                        try {
                            renderer.openPage(slot.pageIndex).use { page ->
                                page.render(pageBmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                            canvas.drawBitmap(pageBmp, 0f, slot.drawTopPx.toFloat(), null)
                            if (plan.dividerHeightPx > 0 && idx < plan.placements.lastIndex) {
                                canvas.drawRect(
                                    0f,
                                    (slot.drawTopPx + slot.drawHeightPx).toFloat(),
                                    plan.outputWidthPx.toFloat(),
                                    (slot.drawTopPx + slot.drawHeightPx + plan.dividerHeightPx).toFloat(),
                                    dividerPaint
                                )
                            }
                        } finally {
                            if (!pageBmp.isRecycled) pageBmp.recycle()
                        }
                        onProgress(idx + 1, plan.placements.size)
                    }
                    outputFile.outputStream().buffered().use { out ->
                        val compressFmt = when (format) {
                            LongImageFormat.JPG -> Bitmap.CompressFormat.JPEG
                            LongImageFormat.PNG -> Bitmap.CompressFormat.PNG
                            LongImageFormat.WEBP -> if (Build.VERSION.SDK_INT >= 30) {
                                Bitmap.CompressFormat.WEBP_LOSSY
                            } else {
                                @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                            }
                        }
                        outBmp.compress(compressFmt, if (format == LongImageFormat.PNG) 100 else 90, out)
                        out.flush()
                    }
                } finally {
                    if (!outBmp.isRecycled) outBmp.recycle()
                }
            }
        }
    }
}
