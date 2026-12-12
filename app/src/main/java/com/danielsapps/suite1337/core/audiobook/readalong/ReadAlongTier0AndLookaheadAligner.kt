package com.danielsapps.suite1337.core.audiobook.readalong

import com.danielsapps.suite1337.core.audiobook.readalong.align.ReadAlongTextNormalizer
import com.danielsapps.suite1337.data.local.ReadAlongAnchorEntity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Estimated audio range `[startMs, endMs)` mapped to one companion narrative chapter.
 */
data class ChapterAudioWindow(
    val chapterIndex: Int,
    val startMs: Long,
    val endMs: Long,
    val isExactChapterBound: Boolean
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/**
 * Snapshot produced by the `7.0s` cold-open lookahead fuzzy matcher.
 */
data class LookaheadMatchResult(
    val chapterIndex: Int,
    val segmentIndex: Int,
    val confidence: Float,
    val widenedSearch: Boolean,
    val estimatedWpm: Float
)

/**
 * Pure-JVM cold-open `Tier 0` anchor estimator, `7.0s` lookahead fuzzy matcher (`±4%` -> `±12%`),
 * and WPM glide tracker for instant Read-Along highlighting before full chapter alignment completes.
 */
object ReadAlongTier0AndLookaheadAligner {

    const val LOOKAHEAD_WINDOW_MS = 7_000L // Strictly < 8.5s Moonshine-Base optimal window
    const val DEFAULT_INTRO_OUTRO_PAD_MS = 45_000L
    const val NARROW_SEARCH_FRACTION = 0.04f
    const val WIDE_SEARCH_FRACTION = 0.12f
    const val LOOKAHEAD_CONFIDENCE_FLOOR = 0.42f
    const val WIDEN_TRIGGER_CONFIDENCE = 0.55f

    /**
     * Strips non-narrative front/back matter chapters (`cover, toc, copyright, titlepage,
     * dedication, glossary`) and applies `~45s` intro/outro padding (capped at 10% on short audio)
     * when audio lacks embedded chapter markers.
     */
    fun computeChapterAudioWindows(
        chapters: List<ReadAlongChapterDescriptor>,
        totalAudioDurationMs: Long,
        audioChapterBounds: List<Pair<Long, Long>> = emptyList()
    ): List<ChapterAudioWindow> {
        val narrative = chapters.filter { it.isNarrativeBody && it.wordCount > 0 }
        if (narrative.isEmpty() || totalAudioDurationMs <= 0L) return emptyList()

        // Exact 1:1 chapter match when embedded M4B/multi-file chapter count aligns with book body.
        if (audioChapterBounds.size == narrative.size) {
            return narrative.mapIndexed { idx, ch ->
                val (s, e) = audioChapterBounds[idx]
                ChapterAudioWindow(
                    chapterIndex = ch.chapterIndex,
                    startMs = s.coerceIn(0L, totalAudioDurationMs),
                    endMs = e.coerceIn(s.coerceAtLeast(0L), totalAudioDurationMs),
                    isExactChapterBound = true
                )
            }
        }

        // Unchaptered or mismatched count: apply ~45s intro/outro trim capped to 10% per edge.
        val edgeTrim = min(DEFAULT_INTRO_OUTRO_PAD_MS, (totalAudioDurationMs * 0.10).toLong())
        val effectiveStart = if (audioChapterBounds.size <= 1) edgeTrim else 0L
        val effectiveEnd = if (audioChapterBounds.size <= 1) {
            (totalAudioDurationMs - edgeTrim).coerceAtLeast(effectiveStart + 1_000L)
        } else {
            totalAudioDurationMs
        }
        val effectiveSpan = (effectiveEnd - effectiveStart).coerceAtLeast(1_000L)
        val totalWords = narrative.sumOf { it.wordCount.coerceAtLeast(1) }.coerceAtLeast(1)
        var accWords = 0L

        return narrative.map { ch ->
            val w = ch.wordCount.coerceAtLeast(1).toLong()
            val s = effectiveStart + (effectiveSpan * accWords) / totalWords
            accWords += w
            val e = effectiveStart + (effectiveSpan * accWords) / totalWords
            ChapterAudioWindow(
                chapterIndex = ch.chapterIndex,
                startMs = s,
                endMs = max(s + 1_000L, e),
                isExactChapterBound = false
            )
        }
    }

    /**
     * Produces an immediate `Tier 0` highlight position inside the narrative body from global
     * audio progress (with intro/outro padding removed on unchaptered audio).
     */
    fun estimateTier0Highlight(
        adapter: ReadAlongDocumentAdapter,
        globalPositionMs: Long,
        totalAudioDurationMs: Long,
        audioChapterBounds: List<Pair<Long, Long>> = emptyList()
    ): ReadAlongActiveHighlight? {
        val windows = computeChapterAudioWindows(adapter.chapters, totalAudioDurationMs, audioChapterBounds)
        if (windows.isEmpty()) return null
        val targetWindow = windows.firstOrNull { globalPositionMs in it.startMs..it.endMs }
            ?: if (globalPositionMs < windows.first().startMs) windows.first() else windows.last()
        val segs = adapter.segmentsForChapter(targetWindow.chapterIndex)
        if (segs.isEmpty()) return null
        val localFraction = if (targetWindow.durationMs > 0L) {
            ((globalPositionMs - targetWindow.startMs).toFloat() / targetWindow.durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val totalWords = segs.sumOf { it.wordCount.coerceAtLeast(1) }.coerceAtLeast(1)
        val targetWord = (totalWords * localFraction).toInt()
        var acc = 0
        val chosen = segs.firstOrNull { seg ->
            acc += seg.wordCount.coerceAtLeast(1)
            acc >= targetWord
        } ?: segs.last()
        return ReadAlongActiveHighlight(
            chapterIndex = chosen.chapterIndex,
            segmentIndex = chosen.segmentIndex,
            target = chosen.target,
            confidence = 0.25f,
            isInterpolated = true,
            isApproximate = true
        )
    }

    /**
     * Fuzzy-matches a `7.0s` lookahead ASR transcript against narrative segments within `±4%`
     * of the predicted body/chapter offset, widening once to `±12%` if the initial window misses.
     */
    fun matchLookaheadSnippet(
        segments: List<ReadAlongSegment>,
        predictedFraction: Float,
        transcriptSnippet: String,
        currentWpm: Float = ReadAlongUiState.DEFAULT_NARRATOR_WPM,
        sliceDurationMs: Long = LOOKAHEAD_WINDOW_MS
    ): LookaheadMatchResult? {
        if (segments.isEmpty()) return null
        val queryTokens = ReadAlongTextNormalizer.tokenizeCanonical(transcriptSnippet)
        if (queryTokens.size < 3) return null

        val querySet = queryTokens.toSet()
        val queryBigrams = buildBigrams(queryTokens)
        val clampedFrac = predictedFraction.coerceIn(0f, 1f)

        val narrow = searchRange(
            segments = segments,
            queryTokens = queryTokens,
            querySet = querySet,
            queryBigrams = queryBigrams,
            centerFraction = clampedFrac,
            halfRadius = NARROW_SEARCH_FRACTION
        )
        val best = if (narrow != null && narrow.second >= WIDEN_TRIGGER_CONFIDENCE) {
            narrow to false
        } else {
            val wide = searchRange(
                segments = segments,
                queryTokens = queryTokens,
                querySet = querySet,
                queryBigrams = queryBigrams,
                centerFraction = clampedFrac,
                halfRadius = WIDE_SEARCH_FRACTION
            )
            when {
                wide != null && (narrow == null || wide.second > narrow.second) -> wide to true
                narrow != null -> narrow to false
                else -> null
            }
        } ?: return null

        val (hitSeg, score) = best.first
        if (score < LOOKAHEAD_CONFIDENCE_FLOOR) return null

        val updatedWpm = if (sliceDurationMs >= 2_500L) {
            val measured = (queryTokens.size.toFloat() * 60_000f) / sliceDurationMs.toFloat()
            ((currentWpm * 0.65f) + (measured.coerceIn(90f, 260f) * 0.35f)).coerceIn(90f, 260f)
        } else {
            currentWpm.coerceIn(90f, 260f)
        }

        return LookaheadMatchResult(
            chapterIndex = hitSeg.chapterIndex,
            segmentIndex = hitSeg.segmentIndex,
            confidence = score,
            widenedSearch = best.second,
            estimatedWpm = updatedWpm
        )
    }

    /**
     * Advances a segment index smoothly from a lookahead snap using narrator WPM scaled by
     * `playbackSpeed` without invoking ASR between snaps.
     */
    fun glideHighlightByWpm(
        segments: List<ReadAlongSegment>,
        anchorSegmentIndex: Int,
        elapsedAudioDeltaMs: Long,
        wpm: Float,
        playbackSpeed: Float
    ): ReadAlongSegment? {
        if (segments.isEmpty()) return null
        val startIdx = segments.indexOfFirst { it.segmentIndex == anchorSegmentIndex }.coerceAtLeast(0)
        if (elapsedAudioDeltaMs <= 0L) return segments[startIdx]
        val effectiveWpm = (wpm.coerceIn(90f, 260f) * playbackSpeed.coerceIn(0.5f, 3.5f))
        val expectedWords = ((elapsedAudioDeltaMs.toFloat() * effectiveWpm) / 60_000f).toInt().coerceAtLeast(0)
        var acc = 0
        for (i in startIdx until segments.size) {
            val seg = segments[i]
            acc += seg.wordCount.coerceAtLeast(1)
            if (acc > expectedWords) return seg
        }
        return segments.last()
    }

    /**
     * Finds the active segment from persisted Room anchors via binary search.
     */
    fun findAnchorAtPosition(
        anchors: List<ReadAlongAnchorEntity>,
        globalPositionMs: Long
    ): ReadAlongAnchorEntity? {
        if (anchors.isEmpty()) return null
        var lo = 0
        var hi = anchors.lastIndex
        var candidate = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val a = anchors[mid]
            if (a.startMs <= globalPositionMs) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return anchors[candidate]
    }

    /**
     * Finds the closest persisted anchor for a tap/long-press inside a block & character offset.
     */
    fun findAnchorForCharOffset(
        anchors: List<ReadAlongAnchorEntity>,
        chapterIndex: Int,
        blockIndex: Int,
        charOffset: Int
    ): ReadAlongAnchorEntity? {
        val inChapter = anchors.filter { it.chapterIndex == chapterIndex }
        if (inChapter.isEmpty()) return null
        val exact = inChapter.firstOrNull {
            it.blockIndex == blockIndex && charOffset in it.startChar..it.endChar
        }
        if (exact != null) return exact
        return inChapter
            .filter { it.blockIndex == blockIndex }
            .minByOrNull { abs(it.startChar - charOffset) }
            ?: inChapter.minByOrNull { abs(it.blockIndex - blockIndex) }
    }

    private fun searchRange(
        segments: List<ReadAlongSegment>,
        queryTokens: List<String>,
        querySet: Set<String>,
        queryBigrams: Set<String>,
        centerFraction: Float,
        halfRadius: Float
    ): Pair<ReadAlongSegment, Float>? {
        val totalWords = segments.sumOf { it.wordCount.coerceAtLeast(1) }.coerceAtLeast(1)
        val loWord = ((centerFraction - halfRadius).coerceAtLeast(0f) * totalWords).toInt()
        val hiWord = ((centerFraction + halfRadius).coerceAtMost(1f) * totalWords).toInt()

        var acc = 0
        var bestSeg: ReadAlongSegment? = null
        var bestScore = 0f

        for (i in segments.indices) {
            val seg = segments[i]
            val segStartWord = acc
            acc += seg.wordCount.coerceAtLeast(1)
            if (acc < loWord || segStartWord > hiWord) continue

            // Compare snippet against a rolling 2-segment window so multi-sentence 7s audio matches cleanly.
            val windowText = buildString {
                append(seg.rawText.ifBlank { seg.normalizedText })
                segments.getOrNull(i + 1)?.let { next ->
                    append(' ').append(next.rawText.ifBlank { next.normalizedText })
                }
            }
            val candTokens = ReadAlongTextNormalizer.tokenizeCanonical(windowText)
            if (candTokens.isEmpty()) continue
            val candSet = candTokens.toSet()
            val overlap = querySet.count { it in candSet }.toFloat() / max(1, querySet.size).toFloat()
            val bigramScore = if (queryBigrams.isNotEmpty()) {
                val candBigrams = buildBigrams(candTokens)
                queryBigrams.count { it in candBigrams }.toFloat() / queryBigrams.size.toFloat()
            } else {
                overlap
            }
            val distPenalty = abs(((segStartWord + acc) * 0.5f / totalWords) - centerFraction) * 0.4f
            val combined = ((overlap * 0.45f) + (bigramScore * 0.55f) - distPenalty).coerceIn(0f, 1f)
            if (combined > bestScore) {
                bestScore = combined
                bestSeg = seg
            }
        }
        return bestSeg?.let { it to bestScore }
    }

    private fun buildBigrams(tokens: List<String>): Set<String> {
        if (tokens.size < 2) return emptySet()
        val out = HashSet<String>(tokens.size)
        for (i in 0 until tokens.size - 1) {
            out += "${tokens[i]}\u0001${tokens[i + 1]}"
        }
        return out
    }
}
