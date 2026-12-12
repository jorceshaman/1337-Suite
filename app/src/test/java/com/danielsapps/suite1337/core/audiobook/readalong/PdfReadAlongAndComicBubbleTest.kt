package com.danielsapps.suite1337.core.audiobook.readalong

import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicBubbleClusterer
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicBubbleLookaheadScheduler
import com.danielsapps.suite1337.core.audiobook.readalong.comic.ComicBubbleReadAlongAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfLayoutHygieneProcessor
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRawTextLine
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfReadAlongDocumentAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRollingOcrScheduler
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfViewportTransformMath
import com.danielsapps.suite1337.data.local.InMemoryPdfOcrPageCacheStore
import com.danielsapps.suite1337.data.local.OcrQuadJsonCodec
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PdfReadAlongAndComicBubbleTest {

    // ---- (a) Running header/footer stripping, 2-column sorting & zoomed viewport transform ----

    @Test
    fun `running headers footers and page numbers within 8 percent margins are stripped across pages`() {
        val pages = listOf(
            listOf(
                PdfRawTextLine("Annual Engineering Report", normRectF(0.10f, 0.02f, 0.85f, 0.055f)),
                PdfRawTextLine("First body sentence on page one.", normRectF(0.10f, 0.14f, 0.88f, 0.18f)),
                PdfRawTextLine("Confidential Draft - Page 1 of 3", normRectF(0.15f, 0.94f, 0.82f, 0.97f)),
                PdfRawTextLine("1", normRectF(0.48f, 0.96f, 0.52f, 0.985f))
            ),
            listOf(
                PdfRawTextLine("Annual Engineering Report", normRectF(0.10f, 0.02f, 0.85f, 0.055f)),
                PdfRawTextLine("Second body sentence on page two.", normRectF(0.10f, 0.14f, 0.88f, 0.18f)),
                PdfRawTextLine("Confidential Draft - Page 2 of 3", normRectF(0.15f, 0.94f, 0.82f, 0.97f)),
                PdfRawTextLine("2", normRectF(0.48f, 0.96f, 0.52f, 0.985f))
            ),
            listOf(
                PdfRawTextLine("Annual Engineering Report", normRectF(0.10f, 0.02f, 0.85f, 0.055f)),
                PdfRawTextLine("Third body sentence on page three.", normRectF(0.10f, 0.14f, 0.88f, 0.18f)),
                PdfRawTextLine("Confidential Draft - Page 3 of 3", normRectF(0.15f, 0.94f, 0.82f, 0.97f)),
                PdfRawTextLine("III", normRectF(0.47f, 0.96f, 0.53f, 0.985f))
            )
        )

        val cleaned = PdfLayoutHygieneProcessor.stripRunningHeadersAndFooters(pages)
        assertEquals(3, cleaned.size)
        cleaned.forEachIndexed { idx, lines ->
            assertEquals("Page $idx should only retain body line, got $lines", 1, lines.size)
            assertTrue(lines.single().text.contains("body sentence"))
        }
    }

    @Test
    fun `two column x gap clustering sorts heading then column 1 top to bottom then column 2`() {
        val raw = listOf(
            PdfRawTextLine("Executive Overview Banner", normRectF(0.08f, 0.10f, 0.92f, 0.15f)),
            PdfRawTextLine("Col1 line A.", normRectF(0.08f, 0.22f, 0.44f, 0.26f)),
            PdfRawTextLine("Col2 line X.", normRectF(0.56f, 0.22f, 0.92f, 0.26f)),
            PdfRawTextLine("Col1 line B.", normRectF(0.08f, 0.28f, 0.44f, 0.32f)),
            PdfRawTextLine("Col2 line Y.", normRectF(0.56f, 0.28f, 0.92f, 0.32f)),
            PdfRawTextLine("Col1 line C.", normRectF(0.08f, 0.34f, 0.44f, 0.38f)),
            PdfRawTextLine("Col2 line Z.", normRectF(0.56f, 0.34f, 0.92f, 0.38f))
        )

        val ordered = PdfLayoutHygieneProcessor.sortLinesInReadingOrder(raw, isRtl = false)
        assertEquals(
            listOf(
                "Executive Overview Banner",
                "Col1 line A.",
                "Col1 line B.",
                "Col1 line C.",
                "Col2 line X.",
                "Col2 line Y.",
                "Col2 line Z."
            ),
            ordered.map { it.text }
        )

        val segments = PdfLayoutHygieneProcessor.buildPageSegments(pageIndex = 0, rawOrderedLines = ordered)
        val firstColSeg = segments.first { it.rawText.contains("Col1 line A.") }
        val target = firstColSeg.target as HighlightTarget.PdfPageBounds
        assertEquals(0, target.pageIndex)
        assertTrue(target.normalizedRects.isNotEmpty())
        assertTrue(target.leftNorm in 0f..0.5f)
    }

    @Test
    fun `zoomed viewport rect transform and inverse tap hit testing stay exact at 1x to 8x`() {
        val pageBox = normRectF(100f, 200f, 900f, 1400f)
        val lineRect = normRectF(0.10f, 0.25f, 0.60f, 0.30f)

        val zooms = listOf(1f, 2.5f, 5f, 8f)
        for (zoom in zooms) {
            val panX = if (zoom > 1f) -140f else 0f
            val panY = if (zoom > 1f) 85f else 0f
            val screenRect = PdfViewportTransformMath.normRectToViewportRect(
                normRect = lineRect,
                pageBox = pageBox,
                zoomScale = zoom,
                panX = panX,
                panY = panY
            )
            val centerX = (screenRect.left + screenRect.right) * 0.5f
            val centerY = (screenRect.top + screenRect.bottom) * 0.5f
            val inverse = PdfViewportTransformMath.viewportPointToNormPoint(
                touchX = centerX,
                touchY = centerY,
                pageBox = pageBox,
                zoomScale = zoom,
                panX = panX,
                panY = panY
            )
            assertNotNull("Inverse point should exist at zoom=$zoom", inverse)
            assertTrue(abs(inverse!!.first - 0.35f) < 0.002f)
            assertTrue(abs(inverse.second - 0.275f) < 0.002f)
        }

        val segs = listOf(
            ReadAlongSegment(0, 0, "hello world", 2, HighlightTarget.PdfPageBounds(0, listOf(lineRect)), "Hello world")
        )
        val hit = PdfViewportTransformMath.findSegmentAtNormalizedPoint(segs, 0.30f, 0.27f)
        assertNotNull(hit)
        assertEquals(0, hit!!.segmentIndex)
    }

    // ---- (b) Rolling ±3 page PdfOcrPageCache scheduling & LTR vs Manga RTL bubbles ----

    @Test
    fun `rolling plus minus 3 page ocr scheduler skips digital pages and never re ocrs cached pages`() = runBlocking {
        val window = PdfRollingOcrScheduler.computeLookaheadWindow(activePage = 4, pageCount = 10, radius = 3)
        assertEquals(listOf(4, 5, 3, 6, 7, 2, 1), window)

        val cache = InMemoryPdfOcrPageCacheStore()
        val ocrCalledPages = mutableListOf<Int>()
        val digitalPages = setOf(4, 6) // pages 4 and 6 have native digital text -> zero OCR

        val scheduler = PdfRollingOcrScheduler(
            cacheStore = cache,
            nativeLineExtractor = { idx ->
                if (idx in digitalPages) {
                    listOf(PdfRawTextLine("Digital text $idx", normRectF(0.1f, 0.2f, 0.8f, 0.25f)))
                } else emptyList()
            },
            pageBitmapRenderer = { null },
            ocrRunner = { _, _ -> throw AssertionError("directPageOcrRunner should be used in pure-JVM test") },
            directPageOcrRunner = { pageIdx, _ ->
                ocrCalledPages += pageIdx
                listOf(
                    PdfOcrPageCacheEntity(
                        docContentHash = "hash1",
                        pageIndex = pageIdx,
                        lineIndex = 0,
                        text = "Scanned line page $pageIdx",
                        quadBoundsJson = OcrQuadJsonCodec.encodeRectNorm(0.1f, 0.3f, 0.7f, 0.35f)
                    )
                )
            }
        )
        // Pre-seed page 5 in Room/in-memory cache to verify cache hit avoids OCR.
        cache.replacePageLines(
            docContentHash = "hash1",
            pageIndex = 5,
            lines = listOf(
                PdfOcrPageCacheEntity(
                    docContentHash = "hash1",
                    pageIndex = 5,
                    lineIndex = 0,
                    text = "Cached OCR page five",
                    quadBoundsJson = OcrQuadJsonCodec.encodeRectNorm(0.1f, 0.2f, 0.8f, 0.25f)
                )
            )
        )

        val adapter = PdfReadAlongDocumentAdapter("pdf1", "ScanBook", "hash1", pageCount = 10)
        scheduler.ensureWindowIndexed(adapter, activePage = 4, script = OcrScript.ENGLISH, radius = 3)
        // Window is [4, 5, 3, 6, 7, 2, 1]; digital {4, 6} and cached {5} are skipped.
        assertEquals(listOf(3, 7, 2, 1), ocrCalledPages)
        assertTrue(adapter.segmentsForChapter(4).single().rawText.contains("Digital text 4"))
        assertTrue(adapter.segmentsForChapter(5).single().rawText.contains("Cached OCR page five"))
        assertTrue(adapter.segmentsForChapter(3).single().rawText.contains("Scanned line page 3"))
        assertTrue(adapter.isPageScanned(5))
        assertTrue(adapter.isPageScanned(3))
        assertFalse(adapter.isPageScanned(4))

        // Revisiting window on a brand-new adapter instance loads instantly from cache with zero re-OCR.
        ocrCalledPages.clear()
        val adapter2 = PdfReadAlongDocumentAdapter("pdf1", "ScanBook", "hash1", pageCount = 10)
        scheduler.ensureWindowIndexed(adapter2, activePage = 4, script = OcrScript.ENGLISH, radius = 3)
        assertTrue("Expected zero re-OCR calls on cache hit, got $ocrCalledPages", ocrCalledPages.isEmpty())
        assertEquals("Cached OCR page five", adapter2.segmentsForChapter(5).single().rawText)
        assertEquals("Scanned line page 3", adapter2.segmentsForChapter(3).single().rawText)
    }

    @Test
    fun `comic bubble clusterer sorts western ltr vs manga rtl and applies strict confidence gate`() {
        val lines = listOf(
            // Top-left bubble (2 stacked lines)
            PdfOcrPageCacheEntity("comic1", 0, 0, "HOLD", OcrQuadJsonCodec.encodeRectNorm(0.08f, 0.10f, 0.26f, 0.14f), 0.92f),
            PdfOcrPageCacheEntity("comic1", 0, 1, "ON!", OcrQuadJsonCodec.encodeRectNorm(0.09f, 0.15f, 0.25f, 0.19f), 0.90f),
            // Top-right bubble
            PdfOcrPageCacheEntity("comic1", 0, 2, "WATCH OUT!", OcrQuadJsonCodec.encodeRectNorm(0.68f, 0.11f, 0.92f, 0.18f), 0.88f),
            // Bottom row right bubble
            PdfOcrPageCacheEntity("comic1", 0, 3, "NOW!", OcrQuadJsonCodec.encodeRectNorm(0.70f, 0.62f, 0.88f, 0.68f), 0.95f),
            // Bottom row left bubble
            PdfOcrPageCacheEntity("comic1", 0, 4, "DUCK!", OcrQuadJsonCodec.encodeRectNorm(0.10f, 0.61f, 0.28f, 0.68f), 0.91f)
        )

        val ltrBubbles = ComicBubbleClusterer.clusterLinesIntoBubbles(0, lines, isMangaRtl = false)
        assertEquals(listOf("HOLD ON!", "WATCH OUT!", "DUCK!", "NOW!"), ltrBubbles.map { it.text })

        val rtlBubbles = ComicBubbleClusterer.clusterLinesIntoBubbles(0, lines, isMangaRtl = true)
        assertEquals(listOf("WATCH OUT!", "HOLD ON!", "NOW!", "DUCK!"), rtlBubbles.map { it.text })

        // Confidence gate rejects approximate / low-confidence matches and noisy OCR.
        val goodHl = ReadAlongActiveHighlight(0, 0, ltrBubbles[0].quad, confidence = 0.80f, isInterpolated = false, isApproximate = false)
        val approxHl = goodHl.copy(isApproximate = true)
        val lowConfHl = goodHl.copy(confidence = 0.40f)
        val noisyBubble = ltrBubbles[0].copy(ocrConfidence = 0.30f)

        assertTrue(ComicBubbleClusterer.passesStrictConfidenceGate(goodHl, ltrBubbles[0]))
        assertFalse(ComicBubbleClusterer.passesStrictConfidenceGate(approxHl, ltrBubbles[0]))
        assertFalse(ComicBubbleClusterer.passesStrictConfidenceGate(lowConfHl, ltrBubbles[0]))
        assertFalse(ComicBubbleClusterer.passesStrictConfidenceGate(goodHl, noisyBubble))

        // Verify cached lookahead adapter populates from PdfOcrPageCacheStore without invoking OCR.
        runBlocking {
            val cache = InMemoryPdfOcrPageCacheStore()
            cache.replacePageLines("comic1", 0, lines)
            val adapter = ComicBubbleReadAlongAdapter("c1", "Manga", "comic1", pageCount = 4, isMangaRtl = true)
            val scheduler = ComicBubbleLookaheadScheduler(
                cacheStore = cache,
                pageBitmapProvider = { null },
                ocrRunner = { _, _ -> throw AssertionError("Should not call OCR for cached page 0") }
            )
            scheduler.ensureLookaheadIndexed(adapter, currentPageIndex = 0, script = OcrScript.ENGLISH, lookaheadPages = 3)
            assertEquals(listOf("WATCH OUT!", "HOLD ON!", "NOW!", "DUCK!"), adapter.bubblesForPage(0).map { it.text })
        }
    }
}
