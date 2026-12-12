package com.danielsapps.suite1337.core.documents.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin PDF page-range parser (e.g. `"1-3, 5, 8-10"` -> zero-based ordered page indices).
 */
object PdfPageRangeParser {
    fun parseOneBasedRanges(raw: String, pageCount: Int): List<Int> {
        if (pageCount <= 0) return emptyList()
        val clean = raw.trim()
        if (clean.isEmpty()) return emptyList()
        val result = ArrayList<Int>()
        for (token in clean.split(',')) {
            val part = token.trim()
            if (part.isEmpty()) continue
            val dash = part.indexOf('-')
            if (dash > 0) {
                val start = part.substring(0, dash).trim().toIntOrNull() ?: return emptyList()
                val end = part.substring(dash + 1).trim().toIntOrNull() ?: return emptyList()
                if (start < 1 || end < 1 || start > pageCount || end > pageCount) return emptyList()
                val step = if (start <= end) 1 else -1
                var p = start
                while (true) {
                    result.add(p - 1)
                    if (p == end) break
                    p += step
                }
            } else {
                val single = part.toIntOrNull() ?: return emptyList()
                if (single < 1 || single > pageCount) return emptyList()
                result.add(single - 1)
            }
        }
        return result
    }
}

/**
 * Non-destructive PDF Page Toolkit backed solely by platform [PdfRenderer] and [PdfDocument]
 * exporting every generated file through [ExportDestinationManager].
 */
object PdfPageToolkitEngine {

    private const val MAX_RENDER_EDGE_PX = 2000

    suspend fun imagesToPdf(
        context: Context,
        imageUris: List<Uri>,
        pageSizePreset: PdfPageSizePreset,
        embedOcrTextLayer: Boolean,
        localAiImageEngine: LocalAiImageEngine?,
        exportDestinationManager: ExportDestinationManager,
        outputBaseName: String
    ): Uri = withContext(Dispatchers.Default) {
        if (imageUris.isEmpty()) throw IOException("No images selected.")
        val stagingDir = File(context.cacheDir, "explorer_staging/pdf_toolkit").apply { mkdirs() }
        val safeBase = sanitizeBaseName(outputBaseName.ifBlank { "images_bundle" })
        val stagedFile = File(stagingDir, "${safeBase}_${System.currentTimeMillis()}.pdf")

        val pdf = PdfDocument()
        var ocrMissing = false
        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val ocrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(1, 0, 0, 0)
            }
            imageUris.forEachIndexed { idx, uri ->
                val bmp = decodeOrientedBitmap(context, uri, MAX_RENDER_EDGE_PX)
                    ?: throw IOException("Could not decode image ${idx + 1}.")
                try {
                    val (pageW, pageH) = resolvePagePoints(bmp.width, bmp.height, pageSizePreset)
                    val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, idx + 1).create()
                    val page = pdf.startPage(pageInfo)
                    try {
                        page.canvas.drawColor(Color.WHITE)
                        val destRect = fitRect(bmp.width, bmp.height, pageW, pageH)
                        page.canvas.drawBitmap(bmp, null, destRect, paint)
                        if (embedOcrTextLayer && localAiImageEngine != null && !ocrMissing) {
                            val ocr = localAiImageEngine.recognizeTextFromBitmap(bmp, recycleInput = false)
                            ocr.onSuccess { res ->
                                res.regions.forEach { reg ->
                                    val txt = reg.text.trim()
                                    if (txt.isNotEmpty()) {
                                        val left = destRect.left + reg.leftNorm.coerceIn(0f, 1f) * destRect.width()
                                        val top = destRect.top + reg.topNorm.coerceIn(0f, 1f) * destRect.height()
                                        val bottom = destRect.top + reg.bottomNorm.coerceIn(0f, 1f) * destRect.height()
                                        val h = (bottom - top).coerceAtLeast(6f)
                                        ocrPaint.textSize = (h * 0.85f).coerceIn(5f, 44f)
                                        page.canvas.drawText(txt, left, bottom - h * 0.12f, ocrPaint)
                                    }
                                }
                            }.onFailure {
                                ocrMissing = true
                            }
                        }
                    } finally {
                        pdf.finishPage(page)
                    }
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
            withContext(Dispatchers.IO) {
                FileOutputStream(stagedFile).use { out ->
                    pdf.writeTo(out)
                    out.flush()
                }
            }
        } finally {
            pdf.close()
        }

        try {
            exportDestinationManager.exportFile(
                sourceFile = stagedFile,
                extension = "pdf",
                mimeType = "application/pdf",
                filenameContext = ExportFilenameContext(originalName = safeBase, tool = "pdf"),
                useDirectDisplayName = "$safeBase.pdf"
            )
        } finally {
            runCatching { stagedFile.delete() }
        }
    }

    suspend fun pdfToImages(
        context: Context,
        session: PdfDocumentSession,
        pageIndices: List<Int>,
        dpi: Int,
        format: ImageOutputFormat,
        exportDestinationManager: ExportDestinationManager,
        baseName: String
    ): List<Uri> = withContext(Dispatchers.Default) {
        if (pageIndices.isEmpty()) throw IOException("No pages selected to export.")
        val stagingDir = File(context.cacheDir, "explorer_staging/pdf_toolkit").apply { mkdirs() }
        val safeBase = sanitizeBaseName(baseName.substringBeforeLast('.').ifBlank { "page" })
        val isPng = format == ImageOutputFormat.PNG
        val ext = if (isPng) "png" else "jpg"
        val mime = if (isPng) "image/png" else "image/jpeg"
        val compressFormat = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val quality = if (isPng) 100 else 92
        val targetEdge = ((dpi.coerceIn(72, 300) / 72f) * 842f).roundToInt().coerceIn(842, 2600)

        val exported = mutableListOf<Uri>()
        for (pageIdx in pageIndices) {
            val bmp = session.renderPage(pageIdx, maxEdgePx = targetEdge, forPrint = true)
            val tmpFile = File(stagingDir, "${safeBase}_p${pageIdx + 1}_${System.currentTimeMillis()}.$ext")
            try {
                withContext(Dispatchers.IO) {
                    FileOutputStream(tmpFile).use { out ->
                        bmp.compress(compressFormat, quality, out)
                        out.flush()
                    }
                }
                val uri = exportDestinationManager.exportFile(
                    sourceFile = tmpFile,
                    extension = ext,
                    mimeType = mime,
                    filenameContext = ExportFilenameContext(
                        originalName = "${safeBase}_p${pageIdx + 1}",
                        tool = "pdf2img"
                    ),
                    useDirectDisplayName = "${safeBase}_p${pageIdx + 1}.$ext"
                )
                exported.add(uri)
            } finally {
                runCatching { tmpFile.delete() }
            }
        }
        exported
    }

    suspend fun rebuildEditedPages(
        context: Context,
        session: PdfDocumentSession,
        orderedEdits: List<PdfPageEditSpec>,
        exportDestinationManager: ExportDestinationManager,
        outputBaseName: String
    ): Uri = withContext(Dispatchers.Default) {
        if (orderedEdits.isEmpty()) throw IOException("Keep at least one page.")
        val stagingDir = File(context.cacheDir, "explorer_staging/pdf_toolkit").apply { mkdirs() }
        val safeBase = sanitizeBaseName(outputBaseName.substringBeforeLast('.').ifBlank { "edited" })
        val stagedFile = File(stagingDir, "${safeBase}_${System.currentTimeMillis()}.pdf")

        // Prefer lossless vector page preservation via PDFBox-Android (no bitmap rasterization)
        val sourceFile = session.documentFile
        val preservedLosslessly = if (sourceFile != null && sourceFile.isFile) {
            runCatching {
                val rawBytes = withContext(Dispatchers.IO) { sourceFile.readBytes() }
                withContext(Dispatchers.IO) {
                    FileOutputStream(stagedFile).use { out ->
                        PdfBoxProEngine.rebuildVectorPages(
                            context = context,
                            sourceBytes = rawBytes,
                            password = null,
                            orderedEdits = orderedEdits,
                            outputStream = out
                        )
                    }
                }
                true
            }.getOrDefault(false)
        } else {
            false
        }

        if (!preservedLosslessly) {
            val pdf = PdfDocument()
            try {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                orderedEdits.forEachIndexed { outIdx, edit ->
                    val rawBmp = session.renderPage(edit.sourcePageIndex, maxEdgePx = MAX_RENDER_EDGE_PX, forPrint = true)
                    val sizePt = session.getPageSize(edit.sourcePageIndex)
                    val rot = ((edit.extraRotationDegrees % 360) + 360) % 360
                    val swapped = rot == 90 || rot == 270
                    val pageW = if (swapped) sizePt.heightPt else sizePt.widthPt
                    val pageH = if (swapped) sizePt.widthPt else sizePt.heightPt

                    val pageInfo = PdfDocument.PageInfo.Builder(pageW.coerceAtLeast(72), pageH.coerceAtLeast(72), outIdx + 1).create()
                    val page = pdf.startPage(pageInfo)
                    try {
                        val c = page.canvas
                        c.drawColor(Color.WHITE)
                        c.save()
                        when (rot) {
                            90 -> {
                                c.translate(pageW.toFloat(), 0f)
                                c.rotate(90f)
                                c.drawBitmap(rawBmp, null, Rect(0, 0, sizePt.widthPt, sizePt.heightPt), paint)
                            }
                            180 -> {
                                c.translate(pageW.toFloat(), pageH.toFloat())
                                c.rotate(180f)
                                c.drawBitmap(rawBmp, null, Rect(0, 0, sizePt.widthPt, sizePt.heightPt), paint)
                            }
                            270 -> {
                                c.translate(0f, pageH.toFloat())
                                c.rotate(270f)
                                c.drawBitmap(rawBmp, null, Rect(0, 0, sizePt.widthPt, sizePt.heightPt), paint)
                            }
                            else -> c.drawBitmap(rawBmp, null, Rect(0, 0, pageW, pageH), paint)
                        }
                        c.restore()
                    } finally {
                        pdf.finishPage(page)
                    }
                }
                withContext(Dispatchers.IO) {
                    FileOutputStream(stagedFile).use { out ->
                        pdf.writeTo(out)
                        out.flush()
                    }
                }
            } finally {
                pdf.close()
            }
        }

        try {
            exportDestinationManager.exportFile(
                sourceFile = stagedFile,
                extension = "pdf",
                mimeType = "application/pdf",
                filenameContext = ExportFilenameContext(originalName = safeBase, tool = "pdf_edit"),
                useDirectDisplayName = "$safeBase.pdf"
            )
        } finally {
            runCatching { stagedFile.delete() }
        }
    }

    suspend fun splitOrExtractPages(
        context: Context,
        session: PdfDocumentSession,
        pageIndices: List<Int>,
        exportDestinationManager: ExportDestinationManager,
        outputBaseName: String
    ): Uri = rebuildEditedPages(
        context = context,
        session = session,
        orderedEdits = pageIndices.map { PdfPageEditSpec(sourcePageIndex = it) },
        exportDestinationManager = exportDestinationManager,
        outputBaseName = outputBaseName
    )

    suspend fun mergePdfs(
        context: Context,
        sourceFilesOrUris: List<Pair<File?, Uri?>>,
        exportDestinationManager: ExportDestinationManager,
        outputBaseName: String
    ): Uri = withContext(Dispatchers.Default) {
        if (sourceFilesOrUris.size < 2) throw IOException("Select at least two PDFs to merge.")
        val stagingDir = File(context.cacheDir, "explorer_staging/pdf_toolkit").apply { mkdirs() }
        val safeBase = sanitizeBaseName(outputBaseName.substringBeforeLast('.').ifBlank { "merged" })
        val stagedOut = File(stagingDir, "${safeBase}_${System.currentTimeMillis()}.pdf")

        try {
            val byteSources = mutableListOf<Pair<ByteArray, CharArray?>>()
            for ((idx, source) in sourceFilesOrUris.withIndex()) {
                val bytes = when {
                    source.first != null && source.first!!.isFile -> withContext(Dispatchers.IO) {
                        source.first!!.readBytes()
                    }
                    source.second != null -> withContext(Dispatchers.IO) {
                        val input = context.contentResolver.openInputStream(source.second!!)
                            ?: throw IOException("Unable to read PDF #${idx + 1}.")
                        input.use { it.readBytes() }
                    }
                    else -> continue
                }
                byteSources += bytes to null
            }
            if (byteSources.size < 2) throw IOException("Select at least two readable PDFs to merge.")
            withContext(Dispatchers.IO) {
                FileOutputStream(stagedOut).use { out ->
                    PdfBoxProEngine.mergeVectorPdfs(
                        context = context,
                        sources = byteSources,
                        outputStream = out
                    )
                }
            }
            exportDestinationManager.exportFile(
                sourceFile = stagedOut,
                extension = "pdf",
                mimeType = "application/pdf",
                filenameContext = ExportFilenameContext(originalName = safeBase, tool = "pdf_merge"),
                useDirectDisplayName = "$safeBase.pdf"
            )
        } finally {
            runCatching { stagedOut.delete() }
        }
    }

    private fun resolvePagePoints(
        imgW: Int,
        imgH: Int,
        preset: PdfPageSizePreset
    ): Pair<Int, Int> = when (preset) {
        PdfPageSizePreset.FIT_IMAGE -> {
            val scale = 842f / max(imgW, imgH).coerceAtLeast(1)
            (imgW * scale).roundToInt().coerceAtLeast(72) to (imgH * scale).roundToInt().coerceAtLeast(72)
        }
        PdfPageSizePreset.A4 -> if (imgW > imgH) 842 to 595 else 595 to 842
        PdfPageSizePreset.US_LETTER -> if (imgW > imgH) 792 to 612 else 612 to 792
    }

    private fun fitRect(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Rect {
        val margin = 12
        val availW = (dstW - margin * 2).coerceAtLeast(1)
        val availH = (dstH - margin * 2).coerceAtLeast(1)
        val scale = min(availW.toFloat() / srcW.coerceAtLeast(1), availH.toFloat() / srcH.coerceAtLeast(1))
        val drawW = (srcW * scale).roundToInt()
        val drawH = (srcH * scale).roundToInt()
        val left = (dstW - drawW) / 2
        val top = (dstH - drawH) / 2
        return Rect(left, top, left + drawW, top + drawH)
    }

    internal fun decodeOrientedBitmap(context: Context, uri: Uri, maxEdgePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdgePx * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null

        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val longest = max(decoded.width, decoded.height)
        val scale = if (longest > maxEdgePx) maxEdgePx.toFloat() / longest.toFloat() else 1f
        if (degrees == 0f && scale == 1f) return decoded

        val matrix = Matrix().apply {
            if (scale != 1f) postScale(scale, scale)
            if (degrees != 0f) postRotate(degrees)
        }
        val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (transformed !== decoded) decoded.recycle()
        return transformed
    }

    private fun sanitizeBaseName(raw: String): String =
        raw.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").take(72).ifBlank { "document" }
}
