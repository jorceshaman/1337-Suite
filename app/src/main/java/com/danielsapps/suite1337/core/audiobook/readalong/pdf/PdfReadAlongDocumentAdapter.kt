package com.danielsapps.suite1337.core.audiobook.readalong.pdf

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongChapterAligner
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongChapterDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongDocumentAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSegment
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.OcrQuadJsonCodec
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheEntity
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Optional Android 15+ (`SDK_INT >= 35`) / SDK Ext S `>= 13` `PdfRenderer.Page.getTextContents()`
 * digital text extractor returning normalized `[0f..1f]` page lines with zero OCR cost.
 */
object AndroidPdfRendererTextExtractor {

    fun isSupported(): Boolean {
        return Build.VERSION.SDK_INT >= 35 ||
            runCatching { SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 }
                .getOrDefault(false)
    }

    @SuppressLint("NewApi")
    fun extractFromFileIfSupported(file: File, pageIndex: Int): List<PdfRawTextLine> {
        if (!isSupported() || !file.isFile) return emptyList()
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (pageIndex !in 0 until renderer.pageCount) return emptyList()
                    renderer.openPage(pageIndex).use { page ->
                        val pw = page.width.coerceAtLeast(1).toFloat()
                        val ph = page.height.coerceAtLeast(1).toFloat()
                        val contents = page.textContents
                        val lines = ArrayList<PdfRawTextLine>(contents.size)
                        for (item in contents) {
                            val text = item.text.trim()
                            if (text.isEmpty()) continue
                            val boundsList = item.bounds
                            val rect = if (!boundsList.isNullOrEmpty()) {
                                var minL = Float.MAX_VALUE
                                var minT = Float.MAX_VALUE
                                var maxR = 0f
                                var maxB = 0f
                                for (b in boundsList) {
                                    minL = min(minL, b.left / pw)
                                    minT = min(minT, b.top / ph)
                                    maxR = max(maxR, b.right / pw)
                                    maxB = max(maxB, b.bottom / ph)
                                }
                                normRectF(
                                    minL.coerceIn(0f, 1f),
                                    minT.coerceIn(0f, 1f),
                                    maxR.coerceIn(0f, 1f),
                                    maxB.coerceIn(0f, 1f)
                                )
                            } else {
                                normRectF(0.05f, 0.05f, 0.95f, 0.95f)
                            }
                            lines += PdfRawTextLine(text = text, bounds = rect, confidence = 1f)
                        }
                        lines
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * [ReadAlongDocumentAdapter] supporting both fast native digital PDFs and lazily OCR-populated
 * scanned/image-only PDFs with layout hygiene (repeating header/footer stripping & X-gap
 * multi-column reading-order sorting).
 */
class PdfReadAlongDocumentAdapter(
    override val companionId: String,
    override val displayTitle: String,
    val docContentHash: String,
    val pageCount: Int,
    private val isRtlScript: Boolean = false
) : ReadAlongDocumentAdapter {

    override val formatExtension: String = "pdf"
    override val isPreTimed: Boolean = false

    private val lock = Any()
    private val rawLinesByPage = HashMap<Int, List<PdfRawTextLine>>()
    private val scannedPageFlags = HashSet<Int>()
    private val nativeCheckedPages = HashSet<Int>()
    private val cachedSegmentsByPage = HashMap<Int, List<ReadAlongSegment>>()

    private val _revisionFlow = MutableStateFlow(0)
    val revisionFlow: StateFlow<Int> = _revisionFlow.asStateFlow()

    val hasScannedPages: Boolean
        get() = synchronized(lock) { scannedPageFlags.isNotEmpty() }

    fun isPageScanned(pageIndex: Int): Boolean =
        synchronized(lock) { pageIndex in scannedPageFlags }

    fun isPageIndexed(pageIndex: Int): Boolean =
        synchronized(lock) { pageIndex in rawLinesByPage }

    fun setPageLines(
        pageIndex: Int,
        lines: List<PdfRawTextLine>,
        isScannedOcr: Boolean
    ) {
        if (pageIndex !in 0 until pageCount) return
        synchronized(lock) {
            rawLinesByPage[pageIndex] = lines
            if (isScannedOcr) {
                scannedPageFlags += pageIndex
            } else {
                nativeCheckedPages += pageIndex
                if (lines.isNotEmpty()) scannedPageFlags.remove(pageIndex)
            }
            // Invalidate page and immediate neighbors so repeating header/footer detection updates.
            for (delta in -2..2) {
                cachedSegmentsByPage.remove(pageIndex + delta)
            }
        }
        _revisionFlow.update { it + 1 }
    }

    fun setPageLinesFromCache(pageIndex: Int, entities: List<PdfOcrPageCacheEntity>) {
        val converted = entities
            .filterNot { it.isEmptySentinel }
            .mapNotNull { row ->
                val bounds = OcrQuadJsonCodec.decodeBoundsArray(row.quadBoundsJson) ?: return@mapNotNull null
                PdfRawTextLine(
                    text = row.text,
                    bounds = normRectF(bounds[0], bounds[1], bounds[2], bounds[3]),
                    confidence = row.confidence
                )
            }
        setPageLines(pageIndex, converted, isScannedOcr = true)
    }

    fun rawLinesForPage(pageIndex: Int): List<PdfRawTextLine> =
        synchronized(lock) { rawLinesByPage[pageIndex].orEmpty() }

    fun orderedLinesForPage(pageIndex: Int): List<PdfRawTextLine> = synchronized(lock) {
        val raw = rawLinesByPage[pageIndex].orEmpty()
        if (raw.isEmpty()) return emptyList()
        val neighbors = buildList {
            for (delta in -2..2) {
                if (delta == 0) continue
                rawLinesByPage[pageIndex + delta]?.let(::add)
            }
        }
        val cleaned = PdfLayoutHygieneProcessor.stripSinglePageWithNeighbors(raw, neighbors)
        PdfLayoutHygieneProcessor.sortLinesInReadingOrder(cleaned, isRtl = isRtlScript)
    }

    override val chapters: List<ReadAlongChapterDescriptor>
        get() = List(pageCount.coerceAtLeast(0)) { pageIdx ->
            val segs = segmentsForChapter(pageIdx)
            ReadAlongChapterDescriptor(
                chapterIndex = pageIdx,
                id = "pdf_page_$pageIdx",
                title = "Page ${pageIdx + 1}",
                isNarrativeBody = true,
                wordCount = segs.sumOf { it.wordCount },
                blockCount = segs.size,
                segmentCount = segs.size
            )
        }

    override fun segmentsForChapter(chapterIndex: Int): List<ReadAlongSegment> {
        if (chapterIndex !in 0 until pageCount) return emptyList()
        synchronized(lock) {
            cachedSegmentsByPage[chapterIndex]?.let { return it }
            val raw = rawLinesByPage[chapterIndex].orEmpty()
            if (raw.isEmpty()) return emptyList()
            val neighbors = buildList {
                for (delta in -2..2) {
                    if (delta == 0) continue
                    rawLinesByPage[chapterIndex + delta]?.let(::add)
                }
            }
            val cleaned = PdfLayoutHygieneProcessor.stripSinglePageWithNeighbors(raw, neighbors)
            val ordered = PdfLayoutHygieneProcessor.sortLinesInReadingOrder(cleaned, isRtl = isRtlScript)
            val segs = PdfLayoutHygieneProcessor.buildPageSegments(chapterIndex, ordered)
            cachedSegmentsByPage[chapterIndex] = segs
            return segs
        }
    }

    companion object {
        fun fromDigitalAndOcrPages(
            companionId: String,
            displayTitle: String,
            docContentHash: String,
            pages: List<List<PdfRawTextLine>>,
            scannedPageIndices: Set<Int> = emptySet(),
            isRtlScript: Boolean = false
        ): PdfReadAlongDocumentAdapter = PdfReadAlongDocumentAdapter(
            companionId = companionId,
            displayTitle = displayTitle,
            docContentHash = docContentHash,
            pageCount = pages.size,
            isRtlScript = isRtlScript
        ).apply {
            pages.forEachIndexed { idx, lines ->
                setPageLines(idx, lines, isScannedOcr = idx in scannedPageIndices)
            }
        }
    }
}

/**
 * Coordinates lazy rolling `±3`-page lookahead indexing & `PP-OCR` fallback persisted in
 * [PdfOcrPageCacheStore] so digital pages skip OCR completely and revisited scanned pages
 * highlight immediately with zero re-OCR.
 */
class PdfRollingOcrScheduler(
    private val cacheStore: PdfOcrPageCacheStore,
    private val nativeLineExtractor: suspend (pageIndex: Int) -> List<PdfRawTextLine>,
    private val pageBitmapRenderer: suspend (pageIndex: Int) -> Bitmap?,
    private val ocrRunner: suspend (bitmap: Bitmap, script: OcrScript) -> List<PdfOcrPageCacheEntity>?,
    private val onSegmentsUpdated: () -> Unit = {},
    private val directPageOcrRunner: (suspend (pageIndex: Int, script: OcrScript) -> List<PdfOcrPageCacheEntity>?)? = null
) {
    private val scheduleMutex = Mutex()
    private val activeDocJobs = ConcurrentHashMap<String, Boolean>()

    suspend fun ensureWindowIndexed(
        adapter: PdfReadAlongDocumentAdapter,
        activePage: Int,
        script: OcrScript = OcrScript.ENGLISH,
        radius: Int = DEFAULT_LOOKAHEAD_RADIUS,
        forceOcrIfScannedOnly: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val window = computeLookaheadWindow(activePage, adapter.pageCount, radius)
        if (window.isEmpty()) return@withContext
        scheduleMutex.withLock {
            activeDocJobs[adapter.docContentHash] = true
            try {
                for (pageIdx in window) {
                    if (adapter.isPageIndexed(pageIdx) && !forceOcrIfScannedOnly) continue
                    val nativeLines = runCatching { nativeLineExtractor(pageIdx) }.getOrDefault(emptyList())
                    if (nativeLines.isNotEmpty()) {
                        adapter.setPageLines(pageIdx, nativeLines, isScannedOcr = false)
                        onSegmentsUpdated()
                        continue
                    }
                    // Zero native digital text -> check Room PdfOcrPageCacheEntity first.
                    val cached = cacheStore.getLinesForPage(adapter.docContentHash, pageIdx)
                    if (cached.isNotEmpty()) {
                        adapter.setPageLinesFromCache(pageIdx, cached)
                        onSegmentsUpdated()
                        continue
                    }
                    // Cache miss -> run PP-OCR sequentially via direct hook (tests) or bitmap + OnnxSessionLeaseManager.
                    val ocrRows = try {
                        if (directPageOcrRunner != null) {
                            directPageOcrRunner.invoke(pageIdx, script)
                        } else {
                            val bmp = runCatching { pageBitmapRenderer(pageIdx) }.getOrNull() ?: continue
                            ocrRunner(bmp, script)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    if (ocrRows == null) continue
                    val stamped = ocrRows.mapIndexed { idx, row ->
                        row.copy(
                            docContentHash = adapter.docContentHash,
                            pageIndex = pageIdx,
                            lineIndex = if (row.isEmptySentinel) row.lineIndex else idx,
                            scriptId = script.modelId,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    }
                    cacheStore.replacePageLines(
                        docContentHash = adapter.docContentHash,
                        pageIndex = pageIdx,
                        lines = stamped,
                        scriptId = script.modelId
                    )
                    val reloaded = cacheStore.getLinesForPage(adapter.docContentHash, pageIdx)
                    adapter.setPageLinesFromCache(pageIdx, reloaded)
                    onSegmentsUpdated()
                }
            } finally {
                activeDocJobs.remove(adapter.docContentHash)
            }
        }
    }

    companion object {
        const val DEFAULT_LOOKAHEAD_RADIUS = 3

        /**
         * Returns an outward-prioritized rolling window around [activePage]:
         * `[active, active+1, active+2, active-1, active+3, active-2, active-3]` clamped to `[0, pageCount)`.
         */
        fun computeLookaheadWindow(
            activePage: Int,
            pageCount: Int,
            radius: Int = DEFAULT_LOOKAHEAD_RADIUS
        ): List<Int> {
            if (pageCount <= 0) return emptyList()
            val clampedActive = activePage.coerceIn(0, pageCount - 1)
            val r = radius.coerceIn(0, 6)
            val ordered = ArrayList<Int>(r * 2 + 1)
            ordered += clampedActive
            for (step in 1..r) {
                val ahead = clampedActive + step
                if (ahead in 0 until pageCount) ordered += ahead
                val prev = clampedActive - step
                if (prev in 0 until pageCount && step == 1) ordered += prev
            }
            for (step in 2..r) {
                val prev = clampedActive - step
                if (prev in 0 until pageCount) ordered += prev
            }
            return ordered.distinct()
        }

        /** Convenience wrapper running `PP-OCR` via [LocalAiImageEngine] into cache entities. */
        suspend fun runLocalPpOcrForPage(
            localAiImageEngine: LocalAiImageEngine?,
            docContentHash: String,
            pageIndex: Int,
            bitmap: Bitmap,
            script: OcrScript
        ): List<PdfOcrPageCacheEntity>? {
            val engine = localAiImageEngine ?: return null
            val res = engine.recognizeTextFromBitmap(
                bitmap = bitmap,
                recycleInput = false,
                perJobOverrideModelId = script.modelId
            ).getOrNull() ?: return null
            return res.regions.mapIndexed { idx, reg ->
                PdfOcrPageCacheEntity(
                    docContentHash = docContentHash,
                    pageIndex = pageIndex,
                    lineIndex = idx,
                    text = reg.text.trim(),
                    quadBoundsJson = OcrQuadJsonCodec.encodeRectNorm(
                        reg.leftNorm, reg.topNorm, reg.rightNorm, reg.bottomNorm
                    ),
                    confidence = reg.confidence,
                    scriptId = script.modelId
                )
            }
        }
    }
}

/**
 * Enqueues *"Pre-OCR & Sync Entire Scanned PDF"* batch jobs on `UnifiedEditConversionRegistry`
 * Tab 2 with pause/resume/cancel/retry lifecycle and Room checkpoint resumption via
 * [PdfOcrPageCacheStore].
 */
class ScannedPdfPreOcrAndSyncManager(
    private val editConversionRegistry: UnifiedEditConversionRegistry,
    private val cacheStore: PdfOcrPageCacheStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pausedFlags = ConcurrentHashMap<String, AtomicBoolean>()

    fun enqueuePreOcrAndSync(
        adapter: PdfReadAlongDocumentAdapter,
        script: OcrScript,
        nativeLineExtractor: suspend (Int) -> List<PdfRawTextLine>,
        pageBitmapRenderer: suspend (Int) -> Bitmap?,
        ocrRunner: suspend (Bitmap, OcrScript) -> List<PdfOcrPageCacheEntity>?,
        onProgressPageDone: (pageIndex: Int) -> Unit = {},
        onCompleteAlign: (suspend () -> Unit)? = null
    ): String {
        val jobId = "pdf_ocr_sync:${adapter.docContentHash.take(16)}"
        activeJobs[jobId]?.cancel()
        val pauseFlag = AtomicBoolean(false)
        pausedFlags[jobId] = pauseFlag

        val actions = object : EditConversionJobActions {
            override fun pause() {
                pauseFlag.set(true)
                activeJobs[jobId]?.cancel()
                editConversionRegistry.get(jobId)?.let { cur ->
                    editConversionRegistry.publish(
                        cur.copy(
                            state = EditConversionJobState.PAUSED,
                            delayReason = EditConversionDelayReason.USER_PAUSED
                        )
                    )
                }
            }

            override fun resume() {
                enqueuePreOcrAndSync(
                    adapter, script, nativeLineExtractor, pageBitmapRenderer,
                    ocrRunner, onProgressPageDone, onCompleteAlign
                )
            }

            override fun cancel() {
                pauseFlag.set(false)
                activeJobs[jobId]?.cancel()
                editConversionRegistry.get(jobId)?.let { cur ->
                    editConversionRegistry.publish(
                        cur.copy(state = EditConversionJobState.CANCELLED, delayReason = EditConversionDelayReason.NONE)
                    )
                }
            }

            override fun retry() {
                resume()
            }
        }

        editConversionRegistry.register(
            item = EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.PDF_OCR_AND_SYNC,
                rootLabel = adapter.displayTitle,
                state = EditConversionJobState.QUEUED,
                unitsTotal = adapter.pageCount,
                itemsTotal = adapter.pageCount
            ),
            jobActions = actions
        )

        val job = scope.launch {
            val total = adapter.pageCount.coerceAtLeast(1)
            var done = 0
            try {
                val cachedSet = cacheStore.getCachedPageIndices(adapter.docContentHash)
                for (pageIdx in 0 until adapter.pageCount) {
                    if (pauseFlag.get()) return@launch
                    val pct = ((done * 100) / total).coerceIn(0, 99)
                    editConversionRegistry.publish(
                        (editConversionRegistry.get(jobId) ?: EditConversionJobItem(
                            jobId = jobId,
                            kind = EditConversionKind.PDF_OCR_AND_SYNC,
                            rootLabel = adapter.displayTitle
                        )).copy(
                            state = EditConversionJobState.RUNNING,
                            percent = pct,
                            unitsDone = done,
                            unitsTotal = total,
                            itemsDone = done,
                            itemsTotal = total,
                            activePath = "${adapter.displayTitle} (p.${pageIdx + 1}/$total)"
                        )
                    )

                    val native = runCatching { nativeLineExtractor(pageIdx) }.getOrDefault(emptyList())
                    if (native.isNotEmpty()) {
                        adapter.setPageLines(pageIdx, native, isScannedOcr = false)
                    } else if (pageIdx in cachedSet) {
                        val rows = cacheStore.getLinesForPage(adapter.docContentHash, pageIdx)
                        adapter.setPageLinesFromCache(pageIdx, rows)
                    } else {
                        val bmp = runCatching { pageBitmapRenderer(pageIdx) }.getOrNull()
                        val rows = if (bmp != null) ocrRunner(bmp, script) else null
                        if (rows != null) {
                            cacheStore.replacePageLines(
                                docContentHash = adapter.docContentHash,
                                pageIndex = pageIdx,
                                lines = rows.mapIndexed { idx, r ->
                                    r.copy(
                                        docContentHash = adapter.docContentHash,
                                        pageIndex = pageIdx,
                                        lineIndex = idx,
                                        scriptId = script.modelId
                                    )
                                },
                                scriptId = script.modelId
                            )
                            val saved = cacheStore.getLinesForPage(adapter.docContentHash, pageIdx)
                            adapter.setPageLinesFromCache(pageIdx, saved)
                        }
                    }
                    done++
                    onProgressPageDone(pageIdx)
                }

                onCompleteAlign?.invoke()
                editConversionRegistry.publish(
                    (editConversionRegistry.get(jobId) ?: EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.PDF_OCR_AND_SYNC,
                        rootLabel = adapter.displayTitle
                    )).copy(
                        state = EditConversionJobState.COMPLETED,
                        percent = 100,
                        unitsDone = total,
                        unitsTotal = total,
                        itemsDone = total,
                        itemsTotal = total
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                editConversionRegistry.publish(
                    (editConversionRegistry.get(jobId) ?: EditConversionJobItem(
                        jobId = jobId,
                        kind = EditConversionKind.PDF_OCR_AND_SYNC,
                        rootLabel = adapter.displayTitle
                    )).copy(
                        state = EditConversionJobState.FAILED,
                        errorDetail = t.message ?: t.javaClass.simpleName
                    )
                )
            } finally {
                activeJobs.remove(jobId)
                pausedFlags.remove(jobId)
            }
        }
        activeJobs[jobId] = job
        return jobId
    }
}
