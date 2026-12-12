package com.danielsapps.suite1337.core.pdf.toolkit

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.pdf.PdfDocumentSession
import com.danielsapps.suite1337.core.documents.pdf.PdfPageEditSpec
import com.danielsapps.suite1337.core.documents.scanner.DocumentScannerPdfExporter
import com.danielsapps.suite1337.core.documents.scanner.ScannedPageInput
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Custom `android.print.PrintDocumentAdapter` streaming `ExplorerFileSystem` PDFs, local/staged
 * PDF files, or rendered Document Scanner pages directly to Android's native Mopria / Wi-Fi /
 * network print spooler with page-range selection, Color/B&W handling, and deterministic cleanup
 * of descriptors and scratch files inside [onFinish].
 */
class SuitePdfPrintDocumentAdapter(
    private val context: Context,
    private val jobDisplayName: String,
    private val totalPageCount: Int,
    private val pdfSourceLoader: () -> ByteArray?,
    private val pageBitmapRenderer: ((pageIndex: Int, maxEdgePx: Int) -> Bitmap?)? = null,
    private val passwordProvider: () -> CharArray? = { null },
    private val tempFilesToClean: MutableList<File> = mutableListOf()
) : PrintDocumentAdapter() {

    private val executor = Executors.newSingleThreadExecutor()
    private var printAttributes: PrintAttributes? = null

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal,
        callback: LayoutResultCallback,
        extras: Bundle?
    ) {
        if (cancellationSignal.isCanceled) {
            callback.onLayoutCancelled()
            return
        }
        printAttributes = newAttributes
        val info = PrintDocumentInfo.Builder(sanitizeJobFileName(jobDisplayName))
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(totalPageCount.coerceAtLeast(1))
            .build()
        val changed = oldAttributes == null || oldAttributes != newAttributes
        callback.onLayoutFinished(info, changed)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal,
        callback: WriteResultCallback
    ) {
        val attrs = printAttributes
        val wantsMonochrome = attrs?.colorMode == PrintAttributes.COLOR_MODE_MONOCHROME
        executor.execute {
            try {
                if (cancellationSignal.isCanceled) {
                    callback.onWriteCancelled()
                    return@execute
                }
                val selectedIndices = expandPageRanges(pages, totalPageCount)
                if (selectedIndices.isEmpty()) {
                    callback.onWriteFailed("No valid pages selected for printing.")
                    return@execute
                }

                val isAllPages = selectedIndices.size == totalPageCount &&
                    selectedIndices.indices.all { selectedIndices[it] == it }
                val rawPdfBytes = if (!wantsMonochrome) runCatching { pdfSourceLoader() }.getOrNull() else null

                if (rawPdfBytes != null && !wantsMonochrome) {
                    FileOutputStream(destination.fileDescriptor).use { out ->
                        if (isAllPages && passwordProvider()?.isNotEmpty() != true) {
                            out.write(rawPdfBytes)
                            out.flush()
                        } else {
                            val edits = selectedIndices.map { PdfPageEditSpec(sourcePageIndex = it) }
                            PdfBoxProEngine.rebuildVectorPages(
                                context = context,
                                sourceBytes = rawPdfBytes,
                                password = passwordProvider(),
                                orderedEdits = edits,
                                outputStream = out
                            )
                        }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    return@execute
                }

                // Fallback or monochrome raster print rendering (also used for Document Scanner drafts).
                val renderer = pageBitmapRenderer ?: run {
                    // Stream raw PDF directly when no bitmap renderer is available.
                    val fallbackBytes = pdfSourceLoader()
                        ?: throw IllegalStateException("PDF source unavailable for printing.")
                    FileOutputStream(destination.fileDescriptor).use { out ->
                        out.write(fallbackBytes)
                        out.flush()
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    return@execute
                }

                val pdfDoc = PdfDocument()
                try {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    if (wantsMonochrome) {
                        val cm = ColorMatrix().apply { setSaturation(0f) }
                        paint.colorFilter = ColorMatrixColorFilter(cm)
                    }
                    val mediaSize = attrs?.mediaSize ?: PrintAttributes.MediaSize.NA_LETTER
                    val pageW = (mediaSize.widthMils * 72f / 1000f).roundToInt().coerceAtLeast(72)
                    val pageH = (mediaSize.heightMils * 72f / 1000f).roundToInt().coerceAtLeast(72)

                    selectedIndices.forEachIndexed { outIdx, srcPageIdx ->
                        if (cancellationSignal.isCanceled) {
                            callback.onWriteCancelled()
                            return@execute
                        }
                        val bmp = renderer(srcPageIdx, 1800) ?: return@forEachIndexed
                        val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, outIdx + 1).create()
                        val page = pdfDoc.startPage(pageInfo)
                        try {
                            page.canvas.drawColor(Color.WHITE)
                            val scale = min(
                                pageW.toFloat() / bmp.width.coerceAtLeast(1).toFloat(),
                                pageH.toFloat() / bmp.height.coerceAtLeast(1).toFloat()
                            )
                            val dw = (bmp.width * scale).roundToInt()
                            val dh = (bmp.height * scale).roundToInt()
                            val left = (pageW - dw) / 2
                            val top = (pageH - dh) / 2
                            page.canvas.drawBitmap(bmp, null, Rect(left, top, left + dw, top + dh), paint)
                        } finally {
                            pdfDoc.finishPage(page)
                        }
                    }

                    FileOutputStream(destination.fileDescriptor).use { out ->
                        pdfDoc.writeTo(out)
                        out.flush()
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } finally {
                    pdfDoc.close()
                }
            } catch (t: Throwable) {
                callback.onWriteFailed(t.message ?: "Unable to spool document for printing.")
            } finally {
                runCatching { destination.close() }
            }
        }
    }

    override fun onFinish() {
        executor.shutdownNow()
        tempFilesToClean.forEach { file ->
            runCatching { file.delete() }
        }
        tempFilesToClean.clear()
        super.onFinish()
    }

    companion object {
        fun expandPageRanges(ranges: Array<out PageRange>, pageCount: Int): List<Int> {
            if (pageCount <= 0) return emptyList()
            if (ranges.isEmpty()) return (0 until pageCount).toList()
            val out = LinkedHashSet<Int>()
            for (r in ranges) {
                if (r == PageRange.ALL_PAGES || (r.start == PageRange.ALL_PAGES.start)) {
                    return (0 until pageCount).toList()
                }
                val start = r.start.coerceIn(0, pageCount - 1)
                val end = r.end.coerceIn(start, pageCount - 1)
                for (i in start..end) out += i
            }
            return out.toList().sorted()
        }

        private fun sanitizeJobFileName(raw: String): String {
            val base = raw.trim().ifBlank { "Document.pdf" }
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            return if (base.endsWith(".pdf", true)) base else "$base.pdf"
        }
    }
}

/**
 * Launches Android's native Mopria / Wi-Fi / network print dialog (`PrintManager`) directly from
 * `PdfViewerScreen`, `DocumentScannerScreen`, or any `ExplorerFileSystem` PDF node.
 */
object SuitePrintLauncher {

    fun printPdfSession(
        context: Context,
        jobName: String,
        session: PdfDocumentSession,
        fallbackUri: Uri? = null,
        passwordProvider: () -> CharArray? = { null }
    ): Boolean {
        val activity = findActivity(context) ?: return false
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
        val adapter = SuitePdfPrintDocumentAdapter(
            context = context.applicationContext,
            jobDisplayName = jobName,
            totalPageCount = session.pageCount.coerceAtLeast(1),
            pdfSourceLoader = {
                val local = session.documentFile
                when {
                    local != null && local.isFile -> FileInputStream(local).use { it.readBytes() }
                    fallbackUri != null -> context.contentResolver.openInputStream(fallbackUri)?.use { it.readBytes() }
                    else -> null
                }
            },
            pageBitmapRenderer = { pageIdx, maxEdgePx ->
                kotlinx.coroutines.runBlocking {
                    runCatching { session.renderPage(pageIdx, maxEdgePx = maxEdgePx, forPrint = true) }.getOrNull()
                }
            },
            passwordProvider = passwordProvider
        )
        pm.print(jobName.ifBlank { "Document" }, adapter, PrintAttributes.Builder().build())
        return true
    }

    fun printScannedPages(
        context: Context,
        jobName: String,
        pages: List<ScannedPageInput>
    ): Boolean {
        if (pages.isEmpty()) return false
        val activity = findActivity(context) ?: return false
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
        val snapshot = pages.toList()
        val adapter = SuitePdfPrintDocumentAdapter(
            context = context.applicationContext,
            jobDisplayName = jobName,
            totalPageCount = snapshot.size,
            pdfSourceLoader = { null },
            pageBitmapRenderer = { idx, maxEdgePx ->
                val p = snapshot.getOrNull(idx) ?: return@SuitePdfPrintDocumentAdapter null
                if (p.sourceBitmap.isRecycled) return@SuitePdfPrintDocumentAdapter null
                runCatching {
                    DocumentScannerPdfExporter.renderDeskewedPageBitmap(
                        source = p.sourceBitmap,
                        quad = p.quad,
                        filter = p.filter,
                        rotationDegrees = p.rotationDegrees,
                        maxEdgePx = maxEdgePx
                    )
                }.getOrNull()
            }
        )
        pm.print(jobName.ifBlank { "Scanned Document" }, adapter, PrintAttributes.Builder().build())
        return true
    }

    fun printMountPdf(
        context: Context,
        mountRegistry: MountRegistry,
        mountId: String,
        path: String,
        jobName: String
    ): Boolean {
        val activity = findActivity(context) ?: return false
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
        val staging = File(context.cacheDir, "explorer_staging/print_${System.currentTimeMillis()}.pdf")
        val fs = mountRegistry.getFileSystem(mountId) ?: return false
        val adapter = SuitePdfPrintDocumentAdapter(
            context = context.applicationContext,
            jobDisplayName = jobName,
            totalPageCount = 1,
            pdfSourceLoader = {
                staging.parentFile?.mkdirs()
                kotlinx.coroutines.runBlocking {
                    fs.openInputStream(path).use { inp ->
                        FileOutputStream(staging).use { out -> inp.copyTo(out) }
                    }
                }
                staging.readBytes()
            },
            tempFilesToClean = mutableListOf(staging)
        )
        pm.print(jobName.ifBlank { "Document" }, adapter, PrintAttributes.Builder().build())
        return true
    }

    private fun findActivity(context: Context): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
    }
}
