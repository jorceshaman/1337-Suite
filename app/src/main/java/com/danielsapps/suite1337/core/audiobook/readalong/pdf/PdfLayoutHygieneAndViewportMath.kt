package com.danielsapps.suite1337.core.audiobook.readalong.pdf

import android.graphics.RectF
import com.danielsapps.suite1337.core.audiobook.readalong.HighlightTarget
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSegment
import com.danielsapps.suite1337.core.audiobook.readalong.RichBlockPlainTextExtractor
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Field-based `RectF` helpers avoiding Android stub methods under pure-JVM unit tests. */
fun RectF.normWidth(): Float = (right - left).coerceAtLeast(0f)
fun RectF.normHeight(): Float = (bottom - top).coerceAtLeast(0f)
fun RectF.normCenterX(): Float = (left + right) * 0.5f
fun RectF.normCenterY(): Float = (top + bottom) * 0.5f
fun RectF.normContains(x: Float, y: Float, tol: Float = 0f): Boolean =
    x >= (left - tol) && x <= (right + tol) && y >= (top - tol) && y <= (bottom + tol)

/**
 * Single extracted PDF text line or OCR region in normalized `[0f..1f]` page coordinates.
 */
data class PdfRawTextLine(
    val text: String,
    val bounds: RectF,
    val confidence: Float = 1f,
    val subRects: List<RectF> = listOf(bounds)
)

/**
 * Pure-JVM PDF layout hygiene processor:
 * 1. Strips repeating running headers/footers and standalone page numbers in the top/bottom `~8%` zones.
 * 2. Splits multi-column same-baseline text fragments and clusters lines by X-gap so reading order
 *    traverses full-width headings, then Column 1 top-to-bottom, then Column 2 top-to-bottom.
 * 3. Merges contiguous lines inside each column into sentence-level [ReadAlongSegment] entries mapped
 *    to [HighlightTarget.PdfPageBounds] with exact per-line normalized `RectF` lists.
 */
object PdfLayoutHygieneProcessor {

    const val TOP_HEADER_LIMIT = 0.08f
    const val BOTTOM_FOOTER_START = 0.92f
    private const val MARGIN_EDGE_EPS = 0.008f
    private const val COLUMN_GUTTER_MIN_GAP = 0.03f
    private const val SPANNING_WIDTH_THRESHOLD = 0.58f
    private const val HEADER_FOOTER_SIMILARITY_THRESHOLD = 0.78f

    private val ROMAN_NUMERAL_REGEX = Regex("""^(?=[ivxlcdm]+$)m{0,4}(?:cm|cd|d?c{0,3})(?:xc|xl|l?x{0,3})(?:ix|iv|v?i{0,3})$""", RegexOption.IGNORE_CASE)
    private val PAGE_TOKEN_REGEX = Regex("""^(?:p(?:g|age)?\.?\s*)?\d{1,5}(?:\s*(?:of|/|-)\s*\d{1,5})?$""", RegexOption.IGNORE_CASE)
    private val DECORATED_PAGE_NUM_REGEX = Regex("""^[-–—\[\]()\s]*\d{1,5}[-–—\[\]()\s]*$""")

    /**
     * Strips repeating running headers/footers and standalone page numbers across a list of pages.
     */
    fun stripRunningHeadersAndFooters(
        pages: List<List<PdfRawTextLine>>,
        topMarginLimit: Float = TOP_HEADER_LIMIT,
        bottomMarginStart: Float = BOTTOM_FOOTER_START
    ): List<List<PdfRawTextLine>> {
        if (pages.isEmpty()) return emptyList()
        return pages.mapIndexed { pageIdx, lines ->
            val neighbors = HashMap<Int, List<PdfRawTextLine>>(4)
            for (delta in -2..2) {
                if (delta == 0) continue
                val nIdx = pageIdx + delta
                if (nIdx in pages.indices) neighbors[nIdx] = pages[nIdx]
            }
            stripSinglePageWithNeighbors(
                pageLines = lines,
                neighborPages = neighbors.values.toList(),
                topMarginLimit = topMarginLimit,
                bottomMarginStart = bottomMarginStart
            )
        }
    }

    fun stripSinglePageWithNeighbors(
        pageLines: List<PdfRawTextLine>,
        neighborPages: List<List<PdfRawTextLine>>,
        topMarginLimit: Float = TOP_HEADER_LIMIT,
        bottomMarginStart: Float = BOTTOM_FOOTER_START
    ): List<PdfRawTextLine> {
        if (pageLines.isEmpty()) return emptyList()
        val neighborTopNorms = ArrayList<String>()
        val neighborBottomNorms = ArrayList<String>()
        for (nLines in neighborPages) {
            for (ln in nLines) {
                if (isInTopHeaderZone(ln.bounds, topMarginLimit)) {
                    val norm = normalizeHeaderFooterSignature(ln.text)
                    if (norm.isNotEmpty()) neighborTopNorms += norm
                } else if (isInBottomFooterZone(ln.bounds, bottomMarginStart)) {
                    val norm = normalizeHeaderFooterSignature(ln.text)
                    if (norm.isNotEmpty()) neighborBottomNorms += norm
                }
            }
        }
        return pageLines.filterNot { ln ->
            val inTop = isInTopHeaderZone(ln.bounds, topMarginLimit)
            val inBottom = isInBottomFooterZone(ln.bounds, bottomMarginStart)
            if (!inTop && !inBottom) return@filterNot false
            if (isStandalonePageNumber(ln.text)) return@filterNot true
            val sig = normalizeHeaderFooterSignature(ln.text)
            if (sig.isEmpty()) return@filterNot true
            val pool = if (inTop) neighborTopNorms else neighborBottomNorms
            pool.any { other -> signatureSimilarity(sig, other) >= HEADER_FOOTER_SIMILARITY_THRESHOLD }
        }
    }

    /**
     * Sorts [lines] in true reading order:
     * - Full-width spanning headings divide vertical bands.
     * - Within each vertical band, lines are clustered into X-columns separated by vertical gutters.
     * - Columns are traversed `LTR` (left-to-right) or `RTL` (right-to-left), top-to-bottom within each column.
     */
    fun sortLinesInReadingOrder(
        lines: List<PdfRawTextLine>,
        isRtl: Boolean = false
    ): List<PdfRawTextLine> {
        val nonBlank = lines.filter { it.text.isNotBlank() }
        if (nonBlank.size <= 1) return nonBlank

        val ySorted = nonBlank.sortedWith(compareBy<PdfRawTextLine> { it.bounds.top }.thenBy { it.bounds.left })
        val isMultiCol = hasColumnGutter(ySorted)
        if (!isMultiCol) return ySorted

        // Partition around full-width spanning lines (e.g., title/section banner across 2 columns).
        val ordered = ArrayList<PdfRawTextLine>(ySorted.size)
        val band = ArrayList<PdfRawTextLine>()

        fun flushBand() {
            if (band.isEmpty()) return
            ordered.addAll(orderBandByColumnClusters(band, isRtl))
            band.clear()
        }

        val pageMinX = ySorted.minOf { it.bounds.left }
        val pageMaxX = ySorted.maxOf { it.bounds.right }
        val pageSpanW = (pageMaxX - pageMinX).coerceAtLeast(0.5f)
        val pageCenterX = (pageMinX + pageMaxX) * 0.5f

        for (line in ySorted) {
            val w = line.bounds.normWidth()
            val spansCenter = line.bounds.left < pageCenterX - 0.04f && line.bounds.right > pageCenterX + 0.04f
            val isFullWidthBanner = w >= (pageSpanW * SPANNING_WIDTH_THRESHOLD) && spansCenter
            if (isFullWidthBanner) {
                flushBand()
                ordered += line
            } else {
                band += line
            }
        }
        flushBand()
        return ordered
    }

    /**
     * Converts reading-order [PdfRawTextLine] items into sentence-level [ReadAlongSegment] entries
     * with normalized [HighlightTarget.PdfPageBounds] covering every wrapped line of each sentence.
     */
    fun buildPageSegments(
        pageIndex: Int,
        rawOrderedLines: List<PdfRawTextLine>,
        startSegmentIndex: Int = 0
    ): List<ReadAlongSegment> {
        if (rawOrderedLines.isEmpty()) return emptyList()
        val paragraphs = groupLinesIntoColumnParagraphs(rawOrderedLines)
        val segments = ArrayList<ReadAlongSegment>()
        var segIdx = startSegmentIndex

        for (paraLines in paragraphs) {
            val joined = StringBuilder()
            val charLineRects = ArrayList<RectF>()
            var lastWasHyphenBreak = false

            for (ln in paraLines) {
                val t = ln.text.trim()
                if (t.isEmpty()) continue
                if (joined.isNotEmpty() && !lastWasHyphenBreak) {
                    joined.append(' ')
                    charLineRects += ln.bounds
                }
                val isHyphenJoin = t.length > 2 && t.endsWith('-') && t[t.length - 2].isLetter()
                val appendText = if (isHyphenJoin) t.dropLast(1) else t
                for (c in appendText) {
                    joined.append(c)
                    charLineRects += ln.bounds
                }
                lastWasHyphenBreak = isHyphenJoin
            }

            val fullText = joined.toString()
            if (fullText.isBlank()) continue
            val ranges = RichBlockPlainTextExtractor.splitSentenceRanges(fullText)
            for (range in ranges) {
                val endExcl = (range.last + 1).coerceAtMost(fullText.length)
                if (range.first >= endExcl) continue
                val raw = fullText.substring(range.first, endExcl).trim()
                val norm = RichBlockPlainTextExtractor.normalizeForMatching(raw)
                val wc = RichBlockPlainTextExtractor.countWords(norm)
                if (wc <= 0) continue

                val rects = collectDistinctRects(charLineRects, range.first, endExcl)
                if (rects.isEmpty()) continue
                segments += ReadAlongSegment(
                    segmentIndex = segIdx++,
                    chapterIndex = pageIndex,
                    normalizedText = norm,
                    wordCount = wc,
                    rawText = raw,
                    target = HighlightTarget.PdfPageBounds(
                        pageIndex = pageIndex,
                        normalizedRects = rects
                    )
                )
            }
        }
        return segments
    }

    /**
     * Groups lines belonging to the same visual column into paragraphs before sentence splitting
     * so sentences wrapping across lines merge seamlessly without merging across column breaks.
     */
    private fun groupLinesIntoColumnParagraphs(lines: List<PdfRawTextLine>): List<List<PdfRawTextLine>> {
        val result = ArrayList<List<PdfRawTextLine>>()
        var current = ArrayList<PdfRawTextLine>()
        for (ln in lines) {
            if (current.isEmpty()) {
                current += ln
                continue
            }
            val prev = current.last()
            val prevH = prev.bounds.normHeight().coerceAtLeast(0.012f)
            val curH = ln.bounds.normHeight().coerceAtLeast(0.012f)
            val avgH = (prevH + curH) * 0.5f
            val verticalGap = ln.bounds.top - prev.bounds.bottom
            val movedUpToNewColumn = ln.bounds.top < prev.bounds.top - avgH * 1.2f
            val largeXJump = abs(ln.bounds.left - prev.bounds.left) > 0.25f &&
                (ln.bounds.left > prev.bounds.right + 0.02f || prev.bounds.left > ln.bounds.right + 0.02f)
            val largeVerticalGap = verticalGap > avgH * 1.65f
            if (movedUpToNewColumn || largeXJump || largeVerticalGap) {
                result += current
                current = ArrayList()
            }
            current += ln
        }
        if (current.isNotEmpty()) result += current
        return result
    }

    private fun collectDistinctRects(charRects: List<RectF>, start: Int, endExcl: Int): List<RectF> {
        val out = ArrayList<RectF>()
        var lastRef: RectF? = null
        val hi = min(endExcl, charRects.size)
        for (i in max(0, start) until hi) {
            val r = charRects[i]
            if (r !== lastRef) {
                val dup = out.lastOrNull()?.let { prev ->
                    abs(prev.left - r.left) < 0.001f &&
                        abs(prev.top - r.top) < 0.001f &&
                        abs(prev.right - r.right) < 0.001f &&
                        abs(prev.bottom - r.bottom) < 0.001f
                } ?: false
                if (!dup) out += normRectF(r.left, r.top, r.right, r.bottom)
                lastRef = r
            }
        }
        return out
    }

    private fun hasColumnGutter(lines: List<PdfRawTextLine>): Boolean {
        if (lines.size < 4) return false
        var sideBySidePairs = 0
        for (i in lines.indices) {
            val a = lines[i]
            for (j in i + 1 until lines.size) {
                val b = lines[j]
                if (b.bounds.top > a.bounds.bottom + 0.01f) break
                val yOverlap = min(a.bounds.bottom, b.bounds.bottom) - max(a.bounds.top, b.bounds.top)
                if (yOverlap <= 0f) continue
                val gap = max(b.bounds.left - a.bounds.right, a.bounds.left - b.bounds.right)
                if (gap >= COLUMN_GUTTER_MIN_GAP) {
                    sideBySidePairs++
                    if (sideBySidePairs >= 2) return true
                }
            }
        }
        return false
    }

    private fun orderBandByColumnClusters(band: List<PdfRawTextLine>, isRtl: Boolean): List<PdfRawTextLine> {
        if (band.size <= 1) return band
        // Cluster X-intervals with a vertical gutter gap >= COLUMN_GUTTER_MIN_GAP.
        val xSorted = band.sortedBy { it.bounds.left }
        val clusters = ArrayList<MutableList<PdfRawTextLine>>()
        var curCluster = ArrayList<PdfRawTextLine>()
        var curMaxRight = Float.NEGATIVE_INFINITY

        for (ln in xSorted) {
            if (curCluster.isEmpty()) {
                curCluster += ln
                curMaxRight = ln.bounds.right
            } else if (ln.bounds.left - curMaxRight >= COLUMN_GUTTER_MIN_GAP) {
                clusters += curCluster
                curCluster = ArrayList<PdfRawTextLine>().apply { add(ln) }
                curMaxRight = ln.bounds.right
            } else {
                curCluster += ln
                if (ln.bounds.right > curMaxRight) curMaxRight = ln.bounds.right
            }
        }
        if (curCluster.isNotEmpty()) clusters += curCluster

        val orderedClusters = if (isRtl) clusters.asReversed() else clusters
        val out = ArrayList<PdfRawTextLine>(band.size)
        for (col in orderedClusters) {
            col.sortWith(compareBy<PdfRawTextLine> { it.bounds.top }.thenBy { it.bounds.left })
            out.addAll(col)
        }
        return out
    }

    private fun isInTopHeaderZone(r: RectF, topLimit: Float): Boolean =
        r.bottom <= topLimit + MARGIN_EDGE_EPS || r.normCenterY() <= topLimit

    private fun isInBottomFooterZone(r: RectF, bottomStart: Float): Boolean =
        r.top >= bottomStart - MARGIN_EDGE_EPS || r.normCenterY() >= bottomStart

    fun isStandalonePageNumber(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.isEmpty() || clean.length > 18) return false
        if (PAGE_TOKEN_REGEX.matches(clean) || DECORATED_PAGE_NUM_REGEX.matches(clean)) return true
        val stripped = clean.trim('-', '–', '—', ' ', '[', ']', '(', ')')
        return stripped.length in 1..6 && ROMAN_NUMERAL_REGEX.matches(stripped)
    }

    private fun normalizeHeaderFooterSignature(raw: String): String {
        val lower = raw.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return ""
        return lower
            .replace(Regex("""\d+"""), "#")
            .replace(Regex("""[^\p{L}#\s]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun signatureSimilarity(a: String, b: String): Float {
        if (a == b) return 1f
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a.contains(b) || b.contains(a)) {
            return min(a.length, b.length).toFloat() / max(a.length, b.length).toFloat()
        }
        val ta = a.split(' ').filter { it.isNotEmpty() }.toSet()
        val tb = b.split(' ').filter { it.isNotEmpty() }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0f
        val inter = ta.intersect(tb).size.toFloat()
        val union = ta.union(tb).size.toFloat()
        return if (union > 0f) inter / union else 0f
    }
}

/**
 * Pure-JVM math synchronizing normalized `[0f..1f]` PDF highlight rectangles and touch points
 * with `PdfViewerScreen`'s pinch-zoom & pan transform (`1.0x`–`8.0x`).
 */
object PdfViewportTransformMath {

    const val MIN_ZOOM = 1f
    const val MAX_ZOOM = 8f

    /**
     * Transforms a normalized `[0f..1f]` page rectangle through [pageBox] + zoom/pan around ([pivotX], [pivotY]).
     */
    fun normRectToViewportRect(
        normRect: RectF,
        pageBox: RectF,
        zoomScale: Float,
        panX: Float,
        panY: Float,
        pivotX: Float = pageBox.normCenterX(),
        pivotY: Float = pageBox.normCenterY()
    ): RectF {
        val scale = zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val pw = pageBox.normWidth()
        val ph = pageBox.normHeight()
        val baseL = pageBox.left + normRect.left.coerceIn(0f, 1f) * pw
        val baseT = pageBox.top + normRect.top.coerceIn(0f, 1f) * ph
        val baseR = pageBox.left + normRect.right.coerceIn(0f, 1f) * pw
        val baseB = pageBox.top + normRect.bottom.coerceIn(0f, 1f) * ph
        return normRectF(
            left = pivotX + (baseL - pivotX) * scale + panX,
            top = pivotY + (baseT - pivotY) * scale + panY,
            right = pivotX + (baseR - pivotX) * scale + panX,
            bottom = pivotY + (baseB - pivotY) * scale + panY
        )
    }

    /**
     * Inverse-maps a screen-space touch coordinate back into normalized `[0f..1f]` page space.
     * Returns `null` if the mapped coordinate falls outside the page bounds.
     */
    fun viewportPointToNormPoint(
        touchX: Float,
        touchY: Float,
        pageBox: RectF,
        zoomScale: Float,
        panX: Float,
        panY: Float,
        pivotX: Float = pageBox.normCenterX(),
        pivotY: Float = pageBox.normCenterY()
    ): Pair<Float, Float>? {
        val pw = pageBox.normWidth()
        val ph = pageBox.normHeight()
        if (pw <= 0f || ph <= 0f) return null
        val scale = zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val pageX = pivotX + (touchX - panX - pivotX) / scale
        val pageY = pivotY + (touchY - panY - pivotY) / scale
        val nx = (pageX - pageBox.left) / pw
        val ny = (pageY - pageBox.top) / ph
        if (nx < 0f || nx > 1f || ny < 0f || ny > 1f) return null
        return nx to ny
    }

    /**
     * Hit-tests a normalized page tap/long-press coordinate against all segments on a page.
     */
    fun findSegmentAtNormalizedPoint(
        segments: List<ReadAlongSegment>,
        normX: Float,
        normY: Float,
        toleranceNorm: Float = 0.018f
    ): ReadAlongSegment? {
        for (seg in segments) {
            val target = seg.target as? HighlightTarget.PdfPageBounds ?: continue
            if (target.normalizedRects.any { it.normContains(normX, normY, tol = 0f) }) {
                return seg
            }
        }
        var bestSeg: ReadAlongSegment? = null
        var bestDistSq = toleranceNorm * toleranceNorm
        for (seg in segments) {
            val target = seg.target as? HighlightTarget.PdfPageBounds ?: continue
            for (r in target.normalizedRects) {
                val dx = max(0f, max(r.left - normX, normX - r.right))
                val dy = max(0f, max(r.top - normY, normY - r.bottom))
                val distSq = dx * dx + dy * dy
                if (distSq <= bestDistSq) {
                    bestDistSq = distSq
                    bestSeg = seg
                }
            }
        }
        return bestSeg
    }
}
