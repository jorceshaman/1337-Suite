package com.danielsapps.suite1337.core.audiobook.readalong.comic

import android.graphics.Bitmap
import android.graphics.RectF
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.audiobook.readalong.HighlightTarget
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongActiveHighlight
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongChapterDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongDocumentAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSegment
import com.danielsapps.suite1337.core.audiobook.readalong.RichBlockPlainTextExtractor
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normCenterX
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normCenterY
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normContains
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normHeight
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.normWidth
import com.danielsapps.suite1337.data.local.OcrQuadJsonCodec
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheEntity
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Clustered comic/manga dialogue balloon derived from adjacent OCR text lines.
 */
data class ComicSpeechBubble(
    val pageIndex: Int,
    val bubbleIndex: Int,
    val text: String,
    val ocrConfidence: Float,
    val quad: HighlightTarget.ComicBubbleQuad,
    val bounds: RectF
)

/**
 * Pure-JVM speech-balloon clustering, Western (`LTR`) vs. Manga (`RTL`) panel sorting, and
 * strict confidence gating so ambient SFX / music never triggers false bubble highlights.
 */
object ComicBubbleClusterer {

    const val STRICT_MATCH_CONFIDENCE_FLOOR = 0.62f
    const val STRICT_OCR_CONFIDENCE_FLOOR = 0.45f
    private const val BALLOON_PAD_NORM = 0.012f
    private const val MAX_BALLOON_WIDTH = 0.48f
    private const val MAX_BALLOON_HEIGHT = 0.45f
    private const val PANEL_HORIZONTAL_GUTTER = 0.03f
    private const val PANEL_VERTICAL_GUTTER = 0.03f

    /**
     * Groups adjacent OCR lines on a single comic page into speech-balloon regions and sorts them
     * in Western (`LTR`) or Manga (`RTL`) reading order.
     */
    fun clusterLinesIntoBubbles(
        pageIndex: Int,
        lines: List<PdfOcrPageCacheEntity>,
        isMangaRtl: Boolean = false
    ): List<ComicSpeechBubble> {
        data class ParsedLine(
            val text: String,
            val conf: Float,
            val rect: RectF
        )
        val parsed = lines
            .filterNot { it.isEmptySentinel }
            .mapNotNull { row ->
                val clean = row.text.trim()
                if (clean.isEmpty()) return@mapNotNull null
                val env = OcrQuadJsonCodec.decodeBoundsArray(row.quadBoundsJson) ?: return@mapNotNull null
                val rect = normRectF(env[0], env[1], env[2], env[3])
                if (rect.normWidth() <= 0.002f || rect.normHeight() <= 0.002f) return@mapNotNull null
                ParsedLine(clean, row.confidence.coerceIn(0f, 1f), rect)
            }
            .sortedWith(compareBy<ParsedLine> { it.rect.top }.thenBy { if (isMangaRtl) -it.rect.right else it.rect.left })

        if (parsed.isEmpty()) return emptyList()

        // Union-find clustering of lines that belong to the same speech balloon.
        val n = parsed.size
        val parent = IntArray(n) { it }
        fun find(x: Int): Int {
            var cur = x
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }

        for (i in 0 until n) {
            val a = parsed[i].rect
            val ah = a.normHeight().coerceAtLeast(0.01f)
            for (j in i + 1 until n) {
                val b = parsed[j].rect
                val bh = b.normHeight().coerceAtLeast(0.01f)
                val heightRatio = max(ah, bh) / min(ah, bh)
                if (heightRatio > 2.2f) continue

                val avgH = (ah + bh) * 0.5f
                val vGap = max(0f, max(a.top - b.bottom, b.top - a.bottom))
                val hGap = max(0f, max(a.left - b.right, b.left - a.right))
                val xOverlap = min(a.right, b.right) - max(a.left, b.left)
                val minW = min(a.normWidth(), b.normWidth()).coerceAtLeast(0.01f)
                val hasStrongXOverlap = xOverlap >= minW * 0.25f || abs(a.normCenterX() - b.normCenterX()) <= max(a.normWidth(), b.normWidth()) * 0.55f

                val stackedInBalloon = vGap <= avgH * 1.15f && hasStrongXOverlap && hGap <= avgH * 1.2f
                val sameRowFragment = vGap <= 0f && abs(a.normCenterY() - b.normCenterY()) <= avgH * 0.6f && hGap <= avgH * 1.35f
                if (!stackedInBalloon && !sameRowFragment) continue

                val mergedW = max(a.right, b.right) - min(a.left, b.left)
                val mergedH = max(a.bottom, b.bottom) - min(a.top, b.top)
                if (mergedW <= MAX_BALLOON_WIDTH && mergedH <= MAX_BALLOON_HEIGHT) {
                    union(i, j)
                }
            }
        }

        val groups = LinkedHashMap<Int, MutableList<ParsedLine>>()
        for (i in 0 until n) {
            groups.getOrPut(find(i)) { ArrayList() }.add(parsed[i])
        }

        val rawBubbles = groups.values.map { members ->
            val sortedMembers = members.sortedWith(
                compareBy<ParsedLine> { Math.round(it.rect.normCenterY() * 40f) }
                    .thenBy { if (isMangaRtl) -it.rect.right else it.rect.left }
            )
            val l = (members.minOf { it.rect.left } - BALLOON_PAD_NORM).coerceIn(0f, 1f)
            val t = (members.minOf { it.rect.top } - BALLOON_PAD_NORM).coerceIn(0f, 1f)
            val r = (members.maxOf { it.rect.right } + BALLOON_PAD_NORM).coerceIn(l, 1f)
            val b = (members.maxOf { it.rect.bottom } + BALLOON_PAD_NORM).coerceIn(t, 1f)
            val joinedText = sortedMembers.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ").trim()
            val avgConf = members.map { it.conf }.average().toFloat().coerceIn(0f, 1f)
            val quadPts = floatArrayOf(l, t, r, t, r, b, l, b)
            ComicSpeechBubble(
                pageIndex = pageIndex,
                bubbleIndex = 0,
                text = joinedText,
                ocrConfidence = avgConf,
                quad = HighlightTarget.ComicBubbleQuad(pageIndex = pageIndex, pointsNorm = quadPts),
                bounds = normRectF(l, t, r, b)
            )
        }

        return sortBubblesInPanelOrder(rawBubbles, isMangaRtl = isMangaRtl)
            .mapIndexed { idx, bubble -> bubble.copy(bubbleIndex = idx) }
    }

    /**
     * Recursive XY-cut reading-order sorter:
     * 1. Splits horizontally along clear panel gutters top-to-bottom.
     * 2. Splits vertically along clear gutters ordered **Left-to-Right** (Western `LTR`) or
     *    **Right-to-Left** (Manga `RTL`).
     * 3. Falls back to band-snapped top-to-bottom + `LTR`/`RTL` ordering when balloons overlap.
     */
    fun sortBubblesInPanelOrder(
        bubbles: List<ComicSpeechBubble>,
        isMangaRtl: Boolean
    ): List<ComicSpeechBubble> {
        if (bubbles.size <= 1) return bubbles
        return xyCutSort(bubbles, isMangaRtl, depth = 0)
    }

    private fun xyCutSort(
        items: List<ComicSpeechBubble>,
        isMangaRtl: Boolean,
        depth: Int
    ): List<ComicSpeechBubble> {
        if (items.size <= 1 || depth > 8) {
            return items.sortedWith(
                compareBy<ComicSpeechBubble> { it.bounds.top }
                    .thenBy { if (isMangaRtl) -it.bounds.right else it.bounds.left }
            )
        }

        // 1. Try horizontal gutter cuts (separating top panel rows from lower rows).
        val hSlices = splitByAxisGutter(
            items = items,
            startOf = { it.bounds.top },
            endOf = { it.bounds.bottom },
            minGutter = PANEL_HORIZONTAL_GUTTER
        )
        if (hSlices.size > 1) {
            return hSlices.flatMap { slice -> xyCutSort(slice, isMangaRtl, depth + 1) }
        }

        // 2. Try vertical gutter cuts (separating side-by-side panels/columns).
        val vSlices = splitByAxisGutter(
            items = items,
            startOf = { it.bounds.left },
            endOf = { it.bounds.right },
            minGutter = PANEL_VERTICAL_GUTTER
        )
        if (vSlices.size > 1) {
            val orderedSlices = if (isMangaRtl) vSlices.asReversed() else vSlices
            return orderedSlices.flatMap { slice -> xyCutSort(slice, isMangaRtl, depth + 1) }
        }

        // 3. Fallback: row-band snap (~12% height) then LTR/RTL ordering.
        return items.sortedWith(
            compareBy<ComicSpeechBubble> { Math.round(it.bounds.normCenterY() * 8f) }
                .thenBy { if (isMangaRtl) -it.bounds.normCenterX() else it.bounds.normCenterX() }
                .thenBy { it.bounds.top }
        )
    }

    private fun splitByAxisGutter(
        items: List<ComicSpeechBubble>,
        startOf: (ComicSpeechBubble) -> Float,
        endOf: (ComicSpeechBubble) -> Float,
        minGutter: Float
    ): List<List<ComicSpeechBubble>> {
        val sorted = items.sortedBy(startOf)
        val slices = ArrayList<MutableList<ComicSpeechBubble>>()
        var cur = ArrayList<ComicSpeechBubble>()
        var curMaxEnd = Float.NEGATIVE_INFINITY
        for (item in sorted) {
            val s = startOf(item)
            val e = endOf(item)
            if (cur.isEmpty()) {
                cur += item
                curMaxEnd = e
            } else if (s - curMaxEnd >= minGutter) {
                slices += cur
                cur = ArrayList<ComicSpeechBubble>().apply { add(item) }
                curMaxEnd = e
            } else {
                cur += item
                if (e > curMaxEnd) curMaxEnd = e
            }
        }
        if (cur.isNotEmpty()) slices += cur
        return slices
    }

    /**
     * Strict confidence gate suppressing spurious bubble highlights during SFX, music beds,
     * approximate chapters, or noisy OCR detections.
     */
    fun passesStrictConfidenceGate(
        highlight: ReadAlongActiveHighlight?,
        bubble: ComicSpeechBubble?
    ): Boolean {
        if (highlight == null || bubble == null) return false
        if (highlight.isApproximate) return false
        if (highlight.confidence < STRICT_MATCH_CONFIDENCE_FLOOR) return false
        if (bubble.ocrConfidence < STRICT_OCR_CONFIDENCE_FLOOR) return false
        return true
    }

    fun findBubbleAtNormalizedPoint(
        bubbles: List<ComicSpeechBubble>,
        normX: Float,
        normY: Float,
        toleranceNorm: Float = 0.02f
    ): ComicSpeechBubble? = bubbles.firstOrNull { it.bounds.normContains(normX, normY, tol = toleranceNorm) }
}

/**
 * [ReadAlongDocumentAdapter] presenting clustered speech-balloon dialogue per comic/manga page.
 */
class ComicBubbleReadAlongAdapter(
    override val companionId: String,
    override val displayTitle: String,
    val docContentHash: String,
    val pageCount: Int,
    override val formatExtension: String = "cbz",
    private var isMangaRtl: Boolean = false
) : ReadAlongDocumentAdapter {

    override val isPreTimed: Boolean = false

    private val lock = Any()
    private val cachedEntitiesByPage = HashMap<Int, List<PdfOcrPageCacheEntity>>()
    private val bubblesByPage = HashMap<Int, List<ComicSpeechBubble>>()
    private val segmentsByPage = HashMap<Int, List<ReadAlongSegment>>()

    private val _revisionFlow = MutableStateFlow(0)
    val revisionFlow: StateFlow<Int> = _revisionFlow.asStateFlow()

    fun setMangaRtl(rtl: Boolean) {
        synchronized(lock) {
            if (isMangaRtl == rtl) return
            isMangaRtl = rtl
            val pages = cachedEntitiesByPage.keys.toList()
            pages.forEach { pIdx -> rebuildPageLocked(pIdx, cachedEntitiesByPage[pIdx].orEmpty()) }
        }
        _revisionFlow.update { it + 1 }
    }

    fun isPageIndexed(pageIndex: Int): Boolean =
        synchronized(lock) { pageIndex in cachedEntitiesByPage }

    fun setPageOcrEntities(pageIndex: Int, entities: List<PdfOcrPageCacheEntity>) {
        if (pageIndex !in 0 until pageCount) return
        synchronized(lock) {
            cachedEntitiesByPage[pageIndex] = entities
            rebuildPageLocked(pageIndex, entities)
        }
        _revisionFlow.update { it + 1 }
    }

    fun bubblesForPage(pageIndex: Int): List<ComicSpeechBubble> =
        synchronized(lock) { bubblesByPage[pageIndex].orEmpty() }

    private fun rebuildPageLocked(pageIndex: Int, entities: List<PdfOcrPageCacheEntity>) {
        val bubbles = ComicBubbleClusterer.clusterLinesIntoBubbles(pageIndex, entities, isMangaRtl)
        bubblesByPage[pageIndex] = bubbles
        segmentsByPage[pageIndex] = bubbles.mapIndexedNotNull { idx, bubble ->
            val norm = RichBlockPlainTextExtractor.normalizeForMatching(bubble.text)
            val wc = RichBlockPlainTextExtractor.countWords(norm)
            if (wc <= 0) return@mapIndexedNotNull null
            ReadAlongSegment(
                segmentIndex = idx,
                chapterIndex = pageIndex,
                normalizedText = norm,
                wordCount = wc,
                rawText = bubble.text,
                target = bubble.quad
            )
        }
    }

    override val chapters: List<ReadAlongChapterDescriptor>
        get() = List(pageCount.coerceAtLeast(0)) { pageIdx ->
            val segs = segmentsForChapter(pageIdx)
            ReadAlongChapterDescriptor(
                chapterIndex = pageIdx,
                id = "comic_page_$pageIdx",
                title = "Page ${pageIdx + 1}",
                isNarrativeBody = true,
                wordCount = segs.sumOf { it.wordCount },
                blockCount = segs.size,
                segmentCount = segs.size
            )
        }

    override fun segmentsForChapter(chapterIndex: Int): List<ReadAlongSegment> =
        synchronized(lock) { segmentsByPage[chapterIndex].orEmpty() }
}

/**
 * Bounded `3`-page lookahead (`[currentPage .. currentPage + 3]`) lazy `PP-OCR` runner for
 * opt-in comic/manga Audio Drama bubble follow-along, caching polygons in [PdfOcrPageCacheStore].
 */
class ComicBubbleLookaheadScheduler(
    private val cacheStore: PdfOcrPageCacheStore,
    private val pageBitmapProvider: suspend (pageIndex: Int) -> Bitmap?,
    private val ocrRunner: suspend (bitmap: Bitmap, script: OcrScript) -> List<PdfOcrPageCacheEntity>?,
    private val onBubblesUpdated: () -> Unit = {}
) {
    private val mutex = Mutex()

    suspend fun ensureLookaheadIndexed(
        adapter: ComicBubbleReadAlongAdapter,
        currentPageIndex: Int,
        script: OcrScript,
        lookaheadPages: Int = DEFAULT_LOOKAHEAD_PAGES
    ) = withContext(Dispatchers.IO) {
        if (adapter.pageCount <= 0) return@withContext
        val start = currentPageIndex.coerceIn(0, adapter.pageCount - 1)
        val end = (start + lookaheadPages.coerceIn(1, 3)).coerceAtMost(adapter.pageCount - 1)
        mutex.withLock {
            for (pageIdx in start..end) {
                if (adapter.isPageIndexed(pageIdx)) continue
                val cached = cacheStore.getLinesForPage(adapter.docContentHash, pageIdx)
                if (cached.isNotEmpty()) {
                    adapter.setPageOcrEntities(pageIdx, cached)
                    onBubblesUpdated()
                    continue
                }
                val bmp = runCatching { pageBitmapProvider(pageIdx) }.getOrNull() ?: continue
                val rows = try {
                    ocrRunner(bmp, script)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                } ?: continue
                cacheStore.replacePageLines(
                    docContentHash = adapter.docContentHash,
                    pageIndex = pageIdx,
                    lines = rows.mapIndexed { idx, r ->
                        r.copy(
                            docContentHash = adapter.docContentHash,
                            pageIndex = pageIdx,
                            lineIndex = idx,
                            scriptId = script.modelId,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    },
                    scriptId = script.modelId
                )
                adapter.setPageOcrEntities(pageIdx, cacheStore.getLinesForPage(adapter.docContentHash, pageIdx))
                onBubblesUpdated()
            }
        }
    }

    companion object {
        const val DEFAULT_LOOKAHEAD_PAGES = 3
    }
}
