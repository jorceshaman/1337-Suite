package com.danielsapps.suite1337.core.documents.pdf

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.AndroidPdfRendererTextExtractor
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRawTextLine
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import io.legere.pdfiumandroid.PdfDocument as PdfiumDocument
import io.legere.pdfiumandroid.PdfPage as PdfiumPage
import io.legere.pdfiumandroid.PdfiumCore
import io.legere.pdfiumandroid.api.Bookmark as PdfiumBookmark
import io.legere.pdfiumandroid.api.PdfPasswordException as PdfiumPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.LinkedHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Thin closeable page abstraction enabling pure-JVM unit tests of [PdfSessionCore]
 * without Android's native `PdfRenderer.Page`.
 */
internal interface CloseablePdfPage : Closeable {
    val width: Int
    val height: Int
}

/**
 * Thin closeable document abstraction enabling pure-JVM unit tests of [PdfSessionCore].
 */
internal interface CloseablePdfDocument<P : CloseablePdfPage> : Closeable {
    val pageCount: Int
    fun openPage(index: Int): P
}

/**
 * Pure-Kotlin lifecycle core encapsulating:
 * - Single-open-page serialization via [renderMutex]
 * - Bounded 5-page access-ordered LRU bitmap cache with eldest disposal
 * - `TRIM_MEMORY_UI_HIDDEN` (20) eviction keeping only `retainBitmap`
 * - Closing-gate + session-epoch protection so deferred `close()` never races an in-flight render,
 *   never caches a late result after close, and never clobbers a subsequent `openDocument`.
 */
internal class PdfSessionCore<P : CloseablePdfPage, B : Any>(
    private val maxCachedPages: Int = PdfDocumentSession.MAX_CACHED_PAGES,
    private val isValid: (B) -> Boolean = { true },
    private val disposeBitmap: (B) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val closeScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)
) : Closeable {

    private val renderMutex = Mutex()
    private val epochLock = Any()

    @Volatile
    private var sessionEpoch: Long = 0L

    @Volatile
    private var closingOrClosed: Boolean = true

    private var document: CloseablePdfDocument<P>? = null
    private var onDocumentClosed: (() -> Unit)? = null

    private val pageCache = object : LinkedHashMap<String, B>(maxCachedPages + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, B>?): Boolean {
            if (size > maxCachedPages) {
                eldest?.value?.let { disposeBitmap(it) }
                return true
            }
            return false
        }
    }

    val isOpen: Boolean
        get() = !closingOrClosed && document != null

    val pageCount: Int
        get() = if (closingOrClosed) 0 else (document?.pageCount ?: 0)

    suspend fun openDocument(
        loader: suspend () -> Pair<CloseablePdfDocument<P>, () -> Unit>
    ) = renderMutex.withLock {
        withContext(ioDispatcher) {
            closeLocked()
            val newEpoch = synchronized(epochLock) {
                sessionEpoch += 1L
                sessionEpoch
            }
            val (doc, cleanup) = try {
                loader()
            } catch (t: Throwable) {
                throw t
            }
            if (synchronized(epochLock) { sessionEpoch != newEpoch }) {
                runCatching { doc.close() }
                runCatching { cleanup() }
                throw CancellationException("PDF session superseded during open.")
            }
            document = doc
            onDocumentClosed = cleanup
            closingOrClosed = false
        }
    }

    suspend fun <R> withOpenPage(
        pageIndex: Int,
        block: (page: P, pageCount: Int) -> R
    ): R = renderMutex.withLock {
        withContext(ioDispatcher) {
            val doc = activeDocumentOrThrow()
            if (pageIndex !in 0 until doc.pageCount) {
                throw IndexOutOfBoundsException("Page $pageIndex out of range 0..${doc.pageCount - 1}")
            }
            doc.openPage(pageIndex).use { page ->
                block(page, doc.pageCount)
            }
        }
    }

    suspend fun <R> withOpenPageOrNull(
        pageIndex: Int,
        block: (page: P, pageCount: Int) -> R
    ): R? = renderMutex.withLock {
        withContext(ioDispatcher) {
            if (closingOrClosed) return@withContext null
            val doc = document ?: return@withContext null
            if (pageIndex !in 0 until doc.pageCount) return@withContext null
            doc.openPage(pageIndex).use { page ->
                block(page, doc.pageCount)
            }
        }
    }

    suspend fun <R> withActiveDocumentOrDefault(
        defaultValue: R,
        block: (doc: CloseablePdfDocument<P>) -> R
    ): R = renderMutex.withLock {
        withContext(ioDispatcher) {
            if (closingOrClosed) return@withContext defaultValue
            val doc = document ?: return@withContext defaultValue
            block(doc)
        }
    }

    suspend fun renderCached(
        pageIndex: Int,
        cacheKey: String,
        renderBlock: (page: P) -> B
    ): B = renderMutex.withLock {
        withContext(ioDispatcher) {
            val doc = activeDocumentOrThrow()
            if (pageIndex !in 0 until doc.pageCount) {
                throw IndexOutOfBoundsException("Page $pageIndex out of range 0..${doc.pageCount - 1}")
            }
            synchronized(pageCache) { pageCache[cacheKey] }?.let { cached ->
                if (isValid(cached)) return@withContext cached
            }
            val startEpoch = sessionEpoch
            val rendered = doc.openPage(pageIndex).use { page ->
                renderBlock(page)
            }
            if (closingOrClosed || sessionEpoch != startEpoch) {
                disposeBitmap(rendered)
                throw IOException("PDF session is closed.")
            }
            synchronized(pageCache) { pageCache[cacheKey] = rendered }
            rendered
        }
    }

    fun onTrimMemory(level: Int, retainBitmap: B? = null) {
        if (level >= TRIM_MEMORY_UI_HIDDEN_LEVEL) {
            val toDispose = ArrayList<B>()
            // Called on the main thread while renderCached mutates this access-ordered map on IO.
            synchronized(pageCache) {
                val iterator = pageCache.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.value !== retainBitmap) {
                        toDispose.add(entry.value)
                        iterator.remove()
                    }
                }
            }
            toDispose.forEach(disposeBitmap)
        }
    }

    fun clearBitmapCache() {
        val copy = synchronized(pageCache) {
            pageCache.values.toList().also { pageCache.clear() }
        }
        copy.forEach(disposeBitmap)
    }

    fun cachedKeysSnapshot(): Set<String> = synchronized(pageCache) { LinkedHashSet(pageCache.keys) }

    override fun close() {
        val targetEpoch = synchronized(epochLock) {
            closingOrClosed = true
            sessionEpoch += 1L
            sessionEpoch
        }
        if (renderMutex.tryLock()) {
            try {
                closeLocked(expectedEpoch = targetEpoch)
            } finally {
                renderMutex.unlock()
            }
        } else {
            closeScope.launch {
                renderMutex.withLock {
                    // Skip stale deferred close if a new openDocument already incremented sessionEpoch.
                    closeLocked(expectedEpoch = targetEpoch)
                }
            }
        }
    }

    private fun activeDocumentOrThrow(): CloseablePdfDocument<P> {
        if (closingOrClosed) throw IOException("PDF session is closed.")
        return document ?: throw IOException("PDF session is closed.")
    }

    private fun closeLocked(expectedEpoch: Long? = null) {
        if (expectedEpoch != null && synchronized(epochLock) { sessionEpoch != expectedEpoch }) {
            return
        }
        closingOrClosed = true
        clearBitmapCache()
        runCatching { document?.close() }
        document = null
        val cleanup = onDocumentClosed
        onDocumentClosed = null
        runCatching { cleanup?.invoke() }
    }

    companion object {
        const val TRIM_MEMORY_UI_HIDDEN_LEVEL = 20
    }
}

/**
 * Provider-agnostic, memory-bounded [PdfRenderer] session over any [MountRegistry]
 * (`ExplorerFileSystem`), `content://` URI, or local [File].
 *
 * - Stages remote / SAF / archive PDFs into `cacheDir/explorer_staging/pdf_<hash>/` and wipes
 *   staged files deterministically on failed [open] or in [close].
 * - Delegates all [PdfRenderer] serialization, LRU caching, trimming, and deferred close safety
 *   to [PdfSessionCore].
 * - Exposes Android 15+ (`SDK_INT >= 35`) password unlock, native text search, content selection,
 *   text extraction, and internal goto links cleanly guarded by version checks.
 */
class PdfDocumentSession(
    private val context: Context,
    private val mountRegistry: MountRegistry
) : Closeable {

    private val pdfiumCore: PdfiumCore by lazy { PdfiumCore() }

    private val core = PdfSessionCore<PlatformPdfPage, Bitmap>(
        maxCachedPages = MAX_CACHED_PAGES,
        isValid = { bmp -> !bmp.isRecycled },
        disposeBitmap = { bmp -> if (!bmp.isRecycled) bmp.recycle() }
    )

    var pageCount: Int = 0
        private set

    var displayName: String = "Document.pdf"
        private set

    var documentFile: File? = null
        private set

    var outline: List<PdfOutlineNode> = emptyList()
        private set

    val isOpen: Boolean
        get() = core.isOpen

    val isNativeTextApiAvailable: Boolean
        get() = true

    suspend fun open(
        mountId: String?,
        path: String?,
        uri: Uri?,
        fileName: String?,
        password: String? = null
    ) {
        val resolvedName = fileName?.takeIf { it.isNotBlank() }
            ?: path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: uri?.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Document.pdf"
        displayName = resolvedName
        documentFile = null
        pageCount = 0
        outline = emptyList()

        core.openDocument {
            var stagedDir: File? = null
            var stagedFile: File? = null
            var descriptor: ParcelFileDescriptor? = null
            try {
                val (localTarget, createdDir, createdFile) = resolveOrStageFile(mountId, path, uri, resolvedName)
                stagedDir = createdDir
                stagedFile = createdFile

                val pfd = ParcelFileDescriptor.open(localTarget, ParcelFileDescriptor.MODE_READ_ONLY)
                descriptor = pfd
                val createdDoc = try {
                    if (!password.isNullOrEmpty()) {
                        pdfiumCore.newDocument(pfd, password)
                    } else {
                        pdfiumCore.newDocument(pfd)
                    }
                } catch (pwdEx: PdfiumPasswordException) {
                    throw PdfPasswordRequiredException(
                        wrongPassword = !password.isNullOrEmpty(),
                        message = pwdEx.message ?: "PDF password required"
                    )
                } catch (sec: SecurityException) {
                    throw PdfPasswordRequiredException(
                        wrongPassword = !password.isNullOrEmpty(),
                        message = sec.message ?: "PDF password required"
                    )
                }

                val parsedOutline = runCatching {
                    createdDoc.getTableOfContents().map { convertBookmark(it, depth = 0) }
                }.getOrDefault(emptyList()).ifEmpty {
                    PdfOutlineParser.parseFromFile(localTarget)
                }
                documentFile = localTarget
                pageCount = createdDoc.getPageCount()
                outline = parsedOutline

                val capturedDir = stagedDir
                val capturedFile = stagedFile
                val wrapper = PlatformPdfDocument(createdDoc, pfd)
                wrapper to {
                    documentFile = null
                    pageCount = 0
                    outline = emptyList()
                    runCatching { capturedFile?.delete() }
                    runCatching { capturedDir?.deleteRecursively() }
                }
            } catch (t: Throwable) {
                runCatching { descriptor?.close() }
                runCatching { stagedFile?.delete() }
                runCatching { stagedDir?.deleteRecursively() }
                throw t
            }
        }
    }

    private fun convertBookmark(bm: PdfiumBookmark, depth: Int): PdfOutlineNode = PdfOutlineNode(
        title = bm.title.orEmpty().ifBlank { "Section" },
        pageIndex = bm.pageIdx.toInt().coerceAtLeast(0),
        depth = depth,
        children = if (depth < 12) bm.children.map { convertBookmark(it, depth + 1) } else emptyList()
    )

    suspend fun getPageSize(pageIndex: Int): PdfPageSize =
        core.withActiveDocumentOrDefault(PdfPageSize(595, 842)) { doc ->
            if (pageIndex !in 0 until doc.pageCount) {
                PdfPageSize(595, 842)
            } else {
                doc.openPage(pageIndex).use { page ->
                    PdfPageSize(page.width.coerceAtLeast(1), page.height.coerceAtLeast(1))
                }
            }
        }

    suspend fun renderPage(
        pageIndex: Int,
        maxEdgePx: Int = 1440,
        forPrint: Boolean = false
    ): Bitmap {
        val key = "${pageIndex}_${maxEdgePx}_$forPrint"
        return core.renderCached(pageIndex, key) { page ->
            val pw = page.width.coerceAtLeast(1)
            val ph = page.height.coerceAtLeast(1)
            val scale = min(2.5f, maxEdgePx.toFloat() / max(pw, ph).toFloat()).coerceAtLeast(0.2f)
            val bw = (pw * scale).roundToInt().coerceAtLeast(16)
            val bh = (ph * scale).roundToInt().coerceAtLeast(16)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            page.rawPage.renderPageBitmap(
                bitmap = bmp,
                startX = 0,
                startY = 0,
                drawSizeX = bw,
                drawSizeY = bh,
                renderAnnot = true,
                textMask = false
            )
            bmp
        }
    }

    /**
     * Renders a crisp viewport tile covering normalized page region `[normLeft..normRight, normTop..normBottom]`
     * into a bitmap sized up to [targetWidthPx] × [targetHeightPx] using Pdfium full-page offset rendering.
     */
    suspend fun renderPageTile(
        pageIndex: Int,
        normLeft: Float,
        normTop: Float,
        normRight: Float,
        normBottom: Float,
        targetWidthPx: Int,
        targetHeightPx: Int
    ): Bitmap = core.withOpenPage(pageIndex) { page, _ ->
        val pw = page.width.coerceAtLeast(1).toFloat()
        val ph = page.height.coerceAtLeast(1).toFloat()
        val l = normLeft.coerceIn(0f, 0.99f)
        val t = normTop.coerceIn(0f, 0.99f)
        val ri = normRight.coerceIn(l + 0.01f, 1f)
        val bo = normBottom.coerceIn(t + 0.01f, 1f)

        val subW = (ri - l) * pw
        val subH = (bo - t) * ph
        val safeW = targetWidthPx.coerceIn(64, 2048)
        val safeH = targetHeightPx.coerceIn(64, 2048)
        val scaleX = safeW / subW
        val scaleY = safeH / subH
        val scale = min(scaleX, scaleY).coerceIn(0.5f, 8f)

        val outW = (subW * scale).roundToInt().coerceIn(64, 2048)
        val outH = (subH * scale).roundToInt().coerceIn(64, 2048)
        val fullW = (pw * scale).roundToInt().coerceAtLeast(outW)
        val fullH = (ph * scale).roundToInt().coerceAtLeast(outH)
        val startX = -(l * fullW).roundToInt()
        val startY = -(t * fullH).roundToInt()

        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        page.rawPage.renderPageBitmap(
            bitmap = bmp,
            startX = startX,
            startY = startY,
            drawSizeX = fullW,
            drawSizeY = fullH,
            renderAnnot = true,
            textMask = false
        )
        bmp
    }

    suspend fun searchTextAllPages(query: String): List<PdfSearchMatch> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        return core.withActiveDocumentOrDefault(emptyList()) { doc ->
            val matches = mutableListOf<PdfSearchMatch>()
            for (idx in 0 until doc.pageCount) {
                doc.openPage(idx).use { page ->
                    val rawPage = page.rawPage
                    rawPage.openTextPage().use { textPage ->
                        textPage.findStart(clean, emptySet(), 0)?.use { finder ->
                            while (finder.findNext() && matches.size < 500) {
                                val start = finder.getSchResultIndex()
                                val count = finder.getSchCount()
                                if (count <= 0) continue
                                val rectsCount = textPage.textPageCountRects(start, count)
                                val normRects = ArrayList<PdfNormRect>(rectsCount.coerceAtLeast(0))
                                for (rIdx in 0 until rectsCount) {
                                    val pdfRect = textPage.textPageGetRect(rIdx) ?: continue
                                    val devRect = rawPage.mapRectToDevice(0, 0, 10_000, 10_000, 0, pdfRect)
                                    normRects += PdfNormRect(
                                        left = (min(devRect.left, devRect.right) / 10_000f).coerceIn(0f, 1f),
                                        top = (min(devRect.top, devRect.bottom) / 10_000f).coerceIn(0f, 1f),
                                        right = (max(devRect.left, devRect.right) / 10_000f).coerceIn(0f, 1f),
                                        bottom = (max(devRect.top, devRect.bottom) / 10_000f).coerceIn(0f, 1f)
                                    )
                                }
                                if (normRects.isNotEmpty()) {
                                    matches.add(PdfSearchMatch(pageIndex = idx, boundsNorm = normRects))
                                }
                            }
                        }
                    }
                }
            }
            matches
        }
    }

    suspend fun getPageTextContents(pageIndex: Int): List<PdfPageTextSpan> =
        core.withOpenPageOrNull(pageIndex) { page, _ ->
            val rawPage = page.rawPage
            rawPage.openTextPage().use { textPage ->
                val totalChars = textPage.textPageCountChars()
                if (totalChars <= 0) return@withOpenPageOrNull emptyList()
                val text = textPage.textPageGetText(0, totalChars).orEmpty()
                if (text.isBlank()) return@withOpenPageOrNull emptyList()
                val rectsCount = textPage.textPageCountRects(0, totalChars).coerceAtMost(200)
                val bounds = (0 until rectsCount).mapNotNull { rIdx ->
                    val pdfRect = textPage.textPageGetRect(rIdx) ?: return@mapNotNull null
                    val dev = rawPage.mapRectToDevice(0, 0, 10_000, 10_000, 0, pdfRect)
                    PdfNormRect(
                        left = (min(dev.left, dev.right) / 10_000f).coerceIn(0f, 1f),
                        top = (min(dev.top, dev.bottom) / 10_000f).coerceIn(0f, 1f),
                        right = (max(dev.left, dev.right) / 10_000f).coerceIn(0f, 1f),
                        bottom = (max(dev.top, dev.bottom) / 10_000f).coerceIn(0f, 1f)
                    )
                }
                listOf(PdfPageTextSpan(text = text, boundsNorm = bounds))
            }
        } ?: emptyList()

    suspend fun selectTextBetweenNormPoints(
        pageIndex: Int,
        startNormX: Float,
        startNormY: Float,
        endNormX: Float,
        endNormY: Float
    ): Pair<String, List<PdfNormRect>>? = core.withOpenPageOrNull(pageIndex) { page, _ ->
        val rawPage = page.rawPage
        rawPage.openTextPage().use { textPage ->
            val p1 = rawPage.mapDeviceCoordsToPage(
                0, 0, 10_000, 10_000, 0,
                (startNormX.coerceIn(0f, 1f) * 10_000f).roundToInt(),
                (startNormY.coerceIn(0f, 1f) * 10_000f).roundToInt()
            )
            val p2 = rawPage.mapDeviceCoordsToPage(
                0, 0, 10_000, 10_000, 0,
                (endNormX.coerceIn(0f, 1f) * 10_000f).roundToInt(),
                (endNormY.coerceIn(0f, 1f) * 10_000f).roundToInt()
            )
            val i1 = textPage.textPageGetCharIndexAtPos(p1.x.toDouble(), p1.y.toDouble(), 18.0, 18.0)
            val i2 = textPage.textPageGetCharIndexAtPos(p2.x.toDouble(), p2.y.toDouble(), 18.0, 18.0)
            if (i1 < 0 || i2 < 0) return@withOpenPageOrNull null
            val start = min(i1, i2)
            val count = (max(i1, i2) - start + 1).coerceAtLeast(1)
            val text = textPage.textPageGetText(start, count).orEmpty().trim()
            if (text.isEmpty()) return@withOpenPageOrNull null
            val rectsCount = textPage.textPageCountRects(start, count).coerceAtMost(200)
            val rects = (0 until rectsCount).mapNotNull { rIdx ->
                val pdfRect = textPage.textPageGetRect(rIdx) ?: return@mapNotNull null
                val dev = rawPage.mapRectToDevice(0, 0, 10_000, 10_000, 0, pdfRect)
                PdfNormRect(
                    left = (min(dev.left, dev.right) / 10_000f).coerceIn(0f, 1f),
                    top = (min(dev.top, dev.bottom) / 10_000f).coerceIn(0f, 1f),
                    right = (max(dev.left, dev.right) / 10_000f).coerceIn(0f, 1f),
                    bottom = (max(dev.top, dev.bottom) / 10_000f).coerceIn(0f, 1f)
                )
            }
            text to rects
        }
    }

    /**
     * Fast native digital PDF text-line extraction producing ordered [PdfRawTextLine] items in
     * normalized `[0f..1f]` page coordinates with zero OCR cost. Uses verified `PdfiumAndroid`
     * text-page APIs first and falls back to Android 15+ / SDK Ext S `>= 13`
     * `PdfRenderer.Page.getTextContents()` on unencrypted local files when Pdfium returns empty.
     */
    suspend fun extractNativeDigitalPageLines(pageIndex: Int): List<PdfRawTextLine> {
        val pdfiumLines = core.withOpenPageOrNull(pageIndex) { page, _ ->
            val rawPage = page.rawPage
            rawPage.openTextPage().use { textPage ->
                val totalChars = textPage.textPageCountChars()
                if (totalChars <= 0) return@withOpenPageOrNull emptyList<PdfRawTextLine>()
                val fullText = textPage.textPageGetText(0, totalChars).orEmpty()
                if (fullText.isBlank()) return@withOpenPageOrNull emptyList<PdfRawTextLine>()
                val rectsCount = textPage.textPageCountRects(0, totalChars).coerceAtMost(1_500)
                if (rectsCount <= 0) {
                    val lines = fullText.split(Regex("""\r?\n""")).filter { it.isNotBlank() }
                    val step = 1f / lines.size.coerceAtLeast(1).toFloat()
                    return@withOpenPageOrNull lines.mapIndexed { idx, ln ->
                        PdfRawTextLine(
                            text = ln.trim(),
                            bounds = normRectF(0.05f, (idx * step).coerceIn(0f, 1f), 0.95f, ((idx + 1) * step).coerceIn(0f, 1f))
                        )
                    }
                }
                val extracted = ArrayList<PdfRawTextLine>(rectsCount)
                for (rIdx in 0 until rectsCount) {
                    val pdfRect = textPage.textPageGetRect(rIdx) ?: continue
                    val dev = rawPage.mapRectToDevice(0, 0, 10_000, 10_000, 0, pdfRect)
                    val l = (min(dev.left, dev.right) / 10_000f).coerceIn(0f, 1f)
                    val t = (min(dev.top, dev.bottom) / 10_000f).coerceIn(0f, 1f)
                    val r = (max(dev.left, dev.right) / 10_000f).coerceIn(l, 1f)
                    val b = (max(dev.top, dev.bottom) / 10_000f).coerceIn(t, 1f)
                    val rectH = (pdfRect.top - pdfRect.bottom).let { kotlin.math.abs(it) }.toDouble().coerceAtLeast(6.0)
                    val midY = ((pdfRect.top + pdfRect.bottom) * 0.5f).toDouble()
                    val xLeft = min(pdfRect.left, pdfRect.right).toDouble()
                    val xRight = max(pdfRect.left, pdfRect.right).toDouble()
                    val tolX = (rectH * 0.75).coerceAtLeast(6.0)
                    val tolY = (rectH * 0.6).coerceAtLeast(6.0)
                    val iStart = textPage.textPageGetCharIndexAtPos(xLeft + 1.0, midY, tolX, tolY)
                    val iEnd = textPage.textPageGetCharIndexAtPos(xRight - 1.0, midY, tolX, tolY)
                    if (iStart < 0 && iEnd < 0) continue
                    val lo = (if (iStart >= 0 && iEnd >= 0) min(iStart, iEnd) else max(iStart, iEnd)).coerceIn(0, totalChars - 1)
                    val hi = (if (iStart >= 0 && iEnd >= 0) max(iStart, iEnd) else lo).coerceIn(lo, totalChars - 1)
                    val slice = textPage.textPageGetText(lo, (hi - lo + 1).coerceAtLeast(1)).orEmpty()
                        .replace('\r', ' ').replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
                    if (slice.isEmpty()) continue
                    extracted += PdfRawTextLine(
                        text = slice,
                        bounds = normRectF(l, t, r, b),
                        confidence = 1f
                    )
                }
                extracted
            }
        } ?: emptyList()

        if (pdfiumLines.isNotEmpty()) return pdfiumLines
        val localFile = documentFile ?: return emptyList()
        return AndroidPdfRendererTextExtractor.extractFromFileIfSupported(localFile, pageIndex)
    }

    suspend fun getPageGotoLinks(pageIndex: Int): List<PdfGotoLink> =
        core.withOpenPageOrNull(pageIndex) { page, totalPages ->
            val rawPage = page.rawPage
            runCatching { rawPage.getPageLinks() }.getOrDefault(emptyList()).mapNotNull { link ->
                val destIdx = link.destPageIdx ?: return@mapNotNull null
                val dev = rawPage.mapRectToDevice(0, 0, 10_000, 10_000, 0, link.bounds)
                val norm = PdfNormRect(
                    left = (min(dev.left, dev.right) / 10_000f).coerceIn(0f, 1f),
                    top = (min(dev.top, dev.bottom) / 10_000f).coerceIn(0f, 1f),
                    right = (max(dev.left, dev.right) / 10_000f).coerceIn(0f, 1f),
                    bottom = (max(dev.top, dev.bottom) / 10_000f).coerceIn(0f, 1f)
                )
                PdfGotoLink(
                    boundsNorm = listOf(norm),
                    targetPageIndex = destIdx.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
                )
            }
        } ?: emptyList()

    fun onTrimMemory(level: Int, retainBitmap: Bitmap? = null) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            core.onTrimMemory(level, retainBitmap)
        }
    }

    fun clearBitmapCache() {
        core.clearBitmapCache()
    }

    /**
     * Closes the renderer without racing an in-flight render: `PdfRenderer.close()` under a running
     * `Page.render`, or recycling a bitmap that `renderPage` is about to return, crashes natively.
     * If a render currently holds the render mutex the close is deferred until it finishes (new calls
     * fail fast immediately with "PDF session is closed", and stale deferred closes cannot affect a
     * newer re-opened session).
     */
    override fun close() {
        core.close()
    }

    private suspend fun resolveOrStageFile(
        mountId: String?,
        path: String?,
        uri: Uri?,
        name: String
    ): Triple<File, File?, File?> {
        if (!mountId.isNullOrBlank() && !path.isNullOrBlank()) {
            val fs = mountRegistry.getFileSystem(mountId)
                ?: throw IOException("Storage mount unavailable: $mountId")
            if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                val direct = File(ExplorerPathUtils.normalizePath(path))
                if (direct.isFile && direct.canRead()) {
                    return Triple(direct, null, null)
                }
            }
            val dir = createStagingDir(mountId + path)
            val safeName = sanitizeName(name)
            val target = File(dir, safeName)
            try {
                fs.openInputStream(path).use { input ->
                    copyStreamCooperatively(input, target)
                }
                return Triple(target, dir, target)
            } catch (t: Throwable) {
                runCatching { target.delete() }
                runCatching { dir.deleteRecursively() }
                throw t
            }
        }

        if (uri != null) {
            if (uri.scheme.equals("file", ignoreCase = true) && !uri.path.isNullOrBlank()) {
                val direct = File(uri.path!!)
                if (direct.isFile && direct.canRead()) {
                    return Triple(direct, null, null)
                }
            }
            val dir = createStagingDir(uri.toString())
            val safeName = sanitizeName(name)
            val target = File(dir, safeName)
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to open PDF stream for $uri")
                input.use { stream ->
                    copyStreamCooperatively(stream, target)
                }
                return Triple(target, dir, target)
            } catch (t: Throwable) {
                runCatching { target.delete() }
                runCatching { dir.deleteRecursively() }
                throw t
            }
        }

        throw IOException("No PDF source provided.")
    }

    private suspend fun copyStreamCooperatively(input: java.io.InputStream, target: File) {
        val buffer = ByteArray(64 * 1024)
        FileOutputStream(target).use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            out.flush()
        }
    }

    private fun createStagingDir(key: String): File {
        val hash = key.hashCode().toUInt().toString(16)
        return File(File(context.cacheDir, "explorer_staging"), "pdf_$hash").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    private fun sanitizeName(raw: String): String {
        val clean = raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "document.pdf" }
        return if (clean.endsWith(".pdf", true)) clean else "$clean.pdf"
    }

    private fun RectF.toNormRect(pw: Float, ph: Float): PdfNormRect = PdfNormRect(
        left = (left / pw).coerceIn(0f, 1f),
        top = (top / ph).coerceIn(0f, 1f),
        right = (right / pw).coerceIn(0f, 1f),
        bottom = (bottom / ph).coerceIn(0f, 1f)
    )

    private class PlatformPdfPage(val rawPage: PdfiumPage) : CloseablePdfPage {
        override val width: Int get() = rawPage.getPageWidthPoint().coerceAtLeast(1)
        override val height: Int get() = rawPage.getPageHeightPoint().coerceAtLeast(1)
        override fun close() = rawPage.close()
    }

    private class PlatformPdfDocument(
        private val doc: PdfiumDocument,
        private val descriptor: ParcelFileDescriptor
    ) : CloseablePdfDocument<PlatformPdfPage> {
        override val pageCount: Int get() = doc.getPageCount()
        override fun openPage(index: Int): PlatformPdfPage = PlatformPdfPage(
            doc.openPage(index) ?: throw IOException("Unable to open PDF page $index")
        )
        override fun close() {
            runCatching { doc.close() }
            runCatching { descriptor.close() }
        }
    }

    companion object {
        const val MAX_CACHED_PAGES = 5
    }
}
