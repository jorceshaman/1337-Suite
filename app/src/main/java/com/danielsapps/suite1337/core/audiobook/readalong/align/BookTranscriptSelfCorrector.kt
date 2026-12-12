package com.danielsapps.suite1337.core.audiobook.readalong.align

import com.danielsapps.suite1337.core.ai.speech.TranscriptCue
import com.danielsapps.suite1337.core.audiobook.readalong.HighlightTarget
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSegment
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongUiState
import com.danielsapps.suite1337.data.local.ReadAlongAnchorEntity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Timed ASR token passed into [BookTranscriptSelfCorrector].
 */
data class TimedAsrToken(
    val text: String,
    val startMs: Long,
    val endMs: Long
)

/**
 * Per-word self-corrected alignment output carrying ground-truth book tokens and either
 * exact verified timestamps or syllable/character-weight interpolated gap timings.
 */
data class SelfCorrectedBookToken(
    val token: String,
    val segmentIndex: Int,
    val startMs: Long,
    val endMs: Long,
    val weight: Int,
    val isVerified: Boolean,
    val isInterpolated: Boolean
)

/**
 * Result of Myers-diff e-book self-correction for one companion chapter.
 */
data class ChapterAlignmentResult(
    val chapterIndex: Int,
    val anchors: List<ReadAlongAnchorEntity>,
    val matchConfidence: Float,
    val isApproximate: Boolean,
    val measuredWpm: Float,
    val verifiedTokenCount: Int,
    val totalBookTokenCount: Int,
    val skippedAudioIntroTokens: Int,
    val skippedBookTokens: Int,
    val correctedTokens: List<SelfCorrectedBookToken> = emptyList()
)

/**
 * Windowed Myers-diff e-book self-correction engine that:
 * 1. Locks exact normalized token runs (with NFKC + cardinal/year number-word equivalence) as
 *    verified millisecond anchors onto authoritative companion [ReadAlongSegment] ranges.
 * 2. Inside bounded substitution gaps between verified anchors (ASR misspelled proper nouns,
 *    homophones, punctuation), preserves the book's ground-truth text and interpolates timestamps
 *    proportionally by character/syllable weight.
 * 3. Isolates one-sided insertions/deletions (publisher audio intros/credits vs. e-book
 *    footnotes, tables, or unspoken front/back matter) without shifting downstream alignment.
 * 4. Enforces [minConfidenceFloor] so abridged or mismatched chapters are flagged *Approximate*.
 */
class BookTranscriptSelfCorrector(
    private val minConfidenceFloor: Float = DEFAULT_MIN_CONFIDENCE_FLOOR
) {
    private data class IndexedBookToken(
        val token: String,
        val segmentIndex: Int,
        val tokenPosInSegment: Int,
        val weight: Int
    )

    private data class IndexedAsrToken(
        val token: String,
        val startMs: Long,
        val endMs: Long,
        val weight: Int
    )

    private data class TokenMatchPair(
        val bookIdx: Int,
        val asrIdx: Int
    )

    fun alignChapter(
        bookKey: String,
        companionId: String,
        chapterIndex: Int,
        segments: List<ReadAlongSegment>,
        asrCues: List<TranscriptCue>,
        chapterAudioStartMs: Long = 0L,
        chapterAudioEndMs: Long = 0L,
        fallbackWpm: Float = ReadAlongUiState.DEFAULT_NARRATOR_WPM
    ): ChapterAlignmentResult {
        if (segments.isEmpty()) {
            return ChapterAlignmentResult(
                chapterIndex = chapterIndex,
                anchors = emptyList(),
                matchConfidence = 0f,
                isApproximate = true,
                measuredWpm = fallbackWpm,
                verifiedTokenCount = 0,
                totalBookTokenCount = 0,
                skippedAudioIntroTokens = 0,
                skippedBookTokens = 0
            )
        }
        val asrTokens = expandCuesToTimedTokens(asrCues)
        return alignChapterWithTimedTokens(
            bookKey = bookKey,
            companionId = companionId,
            chapterIndex = chapterIndex,
            segments = segments,
            asrTokens = asrTokens,
            chapterAudioStartMs = chapterAudioStartMs,
            chapterAudioEndMs = chapterAudioEndMs,
            fallbackWpm = fallbackWpm
        )
    }

    fun alignChapterWithTimedTokens(
        bookKey: String,
        companionId: String,
        chapterIndex: Int,
        segments: List<ReadAlongSegment>,
        asrTokens: List<TimedAsrToken>,
        chapterAudioStartMs: Long = 0L,
        chapterAudioEndMs: Long = 0L,
        fallbackWpm: Float = ReadAlongUiState.DEFAULT_NARRATOR_WPM
    ): ChapterAlignmentResult {
        val bookTokens = ArrayList<IndexedBookToken>()
        val segTokenRanges = IntArray(segments.size * 2)
        segments.forEachIndexed { listIdx, seg ->
            val startIdx = bookTokens.size
            val words = ReadAlongTextNormalizer.tokenizeCanonical(seg.rawText.ifBlank { seg.normalizedText })
            words.forEachIndexed { wIdx, w ->
                bookTokens += IndexedBookToken(
                    token = w,
                    segmentIndex = listIdx,
                    tokenPosInSegment = wIdx,
                    weight = ReadAlongTextNormalizer.estimateSyllableWeight(w)
                )
            }
            segTokenRanges[listIdx * 2] = startIdx
            segTokenRanges[listIdx * 2 + 1] = bookTokens.size
        }

        val expandedAsr = ArrayList<IndexedAsrToken>(asrTokens.size)
        for (raw in asrTokens) {
            val words = ReadAlongTextNormalizer.tokenizeCanonical(raw.text)
            if (words.isEmpty()) continue
            val weights = words.map { ReadAlongTextNormalizer.estimateSyllableWeight(it) }
            val totalWeight = weights.sum().coerceAtLeast(1)
            val span = (raw.endMs - raw.startMs).coerceAtLeast(words.size * 40L)
            var elapsedWeight = 0
            for (i in words.indices) {
                val s = raw.startMs + (span * elapsedWeight) / totalWeight
                elapsedWeight += weights[i]
                val e = raw.startMs + (span * elapsedWeight) / totalWeight
                expandedAsr += IndexedAsrToken(
                    token = words[i],
                    startMs = s,
                    endMs = max(s + 20L, e),
                    weight = weights[i]
                )
            }
        }

        if (bookTokens.isEmpty() || expandedAsr.isEmpty()) {
            val approx = buildApproximateFallbackAnchors(
                bookKey = bookKey,
                companionId = companionId,
                chapterIndex = chapterIndex,
                segments = segments,
                audioStartMs = chapterAudioStartMs,
                audioEndMs = if (chapterAudioEndMs > chapterAudioStartMs) chapterAudioEndMs else {
                    chapterAudioStartMs + estimateDurationMs(bookTokens.size, fallbackWpm)
                }
            )
            return ChapterAlignmentResult(
                chapterIndex = chapterIndex,
                anchors = approx,
                matchConfidence = 0f,
                isApproximate = true,
                measuredWpm = fallbackWpm,
                verifiedTokenCount = 0,
                totalBookTokenCount = bookTokens.size,
                skippedAudioIntroTokens = expandedAsr.size,
                skippedBookTokens = bookTokens.size
            )
        }

        // 1. Run windowed Myers diff (seeded with rare-token anchors when chapters are long).
        val rawMatches = computeWindowedMatches(
            bookList = bookTokens.map { it.token },
            asrList = expandedAsr.map { it.token }
        )

        // 2. Keep only reliable monotonic anchor runs (reject single short-word coincidences).
        val verifiedMatches = filterReliableAnchorRuns(rawMatches, bookTokens)

        val tokenStartMs = LongArray(bookTokens.size) { -1L }
        val tokenEndMs = LongArray(bookTokens.size) { -1L }
        val tokenVerified = BooleanArray(bookTokens.size)
        val tokenInterpolated = BooleanArray(bookTokens.size)

        for (pair in verifiedMatches) {
            val asr = expandedAsr[pair.asrIdx]
            tokenStartMs[pair.bookIdx] = asr.startMs
            tokenEndMs[pair.bookIdx] = asr.endMs
            tokenVerified[pair.bookIdx] = true
        }

        val skippedIntroTokens = verifiedMatches.firstOrNull()?.asrIdx ?: expandedAsr.size
        var skippedBookTokens = 0

        // 3. Interpolate bounded substitution gaps proportionally by syllable/character weight,
        //    while isolating one-sided insertions (audio intros/credits) & deletions (footnotes).
        for (mIdx in 0 until verifiedMatches.size - 1) {
            val left = verifiedMatches[mIdx]
            val right = verifiedMatches[mIdx + 1]
            val bGap = right.bookIdx - left.bookIdx - 1
            val aGap = right.asrIdx - left.asrIdx - 1
            if (bGap <= 0) continue

            val leftEnd = expandedAsr[left.asrIdx].endMs
            val rightStart = expandedAsr[right.asrIdx].startMs
            val ratioOk = bGap <= 3 || (aGap.toFloat() / bGap.toFloat()) in 0.35f..2.85f
            val isBoundedSubstitution = aGap > 0 &&
                bGap <= MAX_SUBSTITUTION_GAP_BOOK_TOKENS &&
                aGap <= MAX_SUBSTITUTION_GAP_ASR_TOKENS &&
                ratioOk &&
                rightStart >= leftEnd

            if (isBoundedSubstitution) {
                var totalWeight = 0
                for (b in (left.bookIdx + 1) until right.bookIdx) totalWeight += bookTokens[b].weight
                val safeTotal = totalWeight.coerceAtLeast(1)
                val gapSpan = (rightStart - leftEnd).coerceAtLeast(0L)
                var acc = 0
                for (b in (left.bookIdx + 1) until right.bookIdx) {
                    val s = leftEnd + (gapSpan * acc) / safeTotal
                    acc += bookTokens[b].weight
                    val e = leftEnd + (gapSpan * acc) / safeTotal
                    tokenStartMs[b] = s
                    tokenEndMs[b] = max(s, e)
                    tokenInterpolated[b] = true
                }
            } else {
                // One-sided deletion (e.g. unspoken footnote / table / front matter) or huge mismatch.
                // Pin quietly to boundary without shifting downstream anchors.
                skippedBookTokens += bGap
                for (b in (left.bookIdx + 1) until right.bookIdx) {
                    tokenStartMs[b] = leftEnd
                    tokenEndMs[b] = leftEnd
                    tokenInterpolated[b] = true
                }
            }
        }

        // Interpolate a small leading substitution gap (e.g., sentence-initial misspelled proper noun).
        val firstMatchPair = verifiedMatches.firstOrNull()
        val lastMatchPair = verifiedMatches.lastOrNull()
        if (firstMatchPair != null && firstMatchPair.bookIdx in 1..6 && firstMatchPair.asrIdx in 1..8 &&
            skippedIntroTokens <= 8
        ) {
            val leadStart = expandedAsr[0].startMs
            val leadEnd = expandedAsr[firstMatchPair.asrIdx].startMs
            if (leadEnd >= leadStart) {
                var totalWeight = 0
                for (b in 0 until firstMatchPair.bookIdx) totalWeight += bookTokens[b].weight
                val safeTotal = totalWeight.coerceAtLeast(1)
                val gapSpan = (leadEnd - leadStart).coerceAtLeast(0L)
                var acc = 0
                for (b in 0 until firstMatchPair.bookIdx) {
                    val s = leadStart + (gapSpan * acc) / safeTotal
                    acc += bookTokens[b].weight
                    val e = leadStart + (gapSpan * acc) / safeTotal
                    tokenStartMs[b] = s
                    tokenEndMs[b] = max(s, e)
                    tokenInterpolated[b] = true
                }
            }
        } else {
            val firstMatchBook = firstMatchPair?.bookIdx ?: bookTokens.size
            if (firstMatchBook > 0) skippedBookTokens += firstMatchBook
        }

        // Count trailing unmatched book tokens cleanly.
        val lastMatchBook = lastMatchPair?.bookIdx ?: -1
        if (lastMatchBook >= 0 && lastMatchBook < bookTokens.lastIndex) {
            skippedBookTokens += (bookTokens.lastIndex - lastMatchBook)
        }

        val confidence = if (bookTokens.isEmpty()) 0f else {
            // Reward verified matches plus bounded substitutions that sit inside tight anchor pairs.
            val coveredTokens = tokenVerified.count { it }
            (coveredTokens.toFloat() / bookTokens.size.toFloat()).coerceIn(0f, 1f)
        }
        val measuredWpm = estimateWpm(verifiedMatches, bookTokens, expandedAsr, fallbackWpm)
        val isApprox = confidence < minConfidenceFloor || verifiedMatches.size < 2

        val anchors = if (verifiedMatches.isEmpty()) {
            buildApproximateFallbackAnchors(
                bookKey = bookKey,
                companionId = companionId,
                chapterIndex = chapterIndex,
                segments = segments,
                audioStartMs = chapterAudioStartMs,
                audioEndMs = if (chapterAudioEndMs > chapterAudioStartMs) chapterAudioEndMs else {
                    chapterAudioStartMs + estimateDurationMs(bookTokens.size, measuredWpm)
                }
            )
        } else {
            projectTokensToSegmentAnchors(
                bookKey = bookKey,
                companionId = companionId,
                chapterIndex = chapterIndex,
                segments = segments,
                segTokenRanges = segTokenRanges,
                tokenStartMs = tokenStartMs,
                tokenEndMs = tokenEndMs,
                tokenVerified = tokenVerified,
                tokenInterpolated = tokenInterpolated,
                firstMatch = verifiedMatches.first(),
                lastMatch = verifiedMatches.last(),
                expandedAsr = expandedAsr,
                isApproxChapter = isApprox,
                measuredWpm = measuredWpm,
                chapterAudioStartMs = chapterAudioStartMs
            )
        }

        val correctedTokens = bookTokens.mapIndexed { idx, bt ->
            SelfCorrectedBookToken(
                token = bt.token,
                segmentIndex = bt.segmentIndex,
                startMs = tokenStartMs[idx],
                endMs = tokenEndMs[idx],
                weight = bt.weight,
                isVerified = tokenVerified[idx],
                isInterpolated = tokenInterpolated[idx]
            )
        }

        return ChapterAlignmentResult(
            chapterIndex = chapterIndex,
            anchors = anchors,
            matchConfidence = confidence,
            isApproximate = isApprox,
            measuredWpm = measuredWpm,
            verifiedTokenCount = verifiedMatches.size,
            totalBookTokenCount = bookTokens.size,
            skippedAudioIntroTokens = skippedIntroTokens,
            skippedBookTokens = skippedBookTokens,
            correctedTokens = correctedTokens
        )
    }

    /**
     * Subdivides cue-level ASR segments into word-timed tokens proportionally by syllable/character weight.
     */
    fun expandCuesToTimedTokens(cues: List<TranscriptCue>): List<TimedAsrToken> {
        val out = ArrayList<TimedAsrToken>()
        for (cue in cues.sortedBy { it.startMs }) {
            val rawWords = cue.text.split(Regex("""\s+""")).filter { it.isNotBlank() }
            if (rawWords.isEmpty()) continue
            val weights = rawWords.map { ReadAlongTextNormalizer.estimateSyllableWeight(it) }
            val totalWeight = weights.sum().coerceAtLeast(1)
            val span = (cue.endMs - cue.startMs).coerceAtLeast(rawWords.size * 40L)
            var acc = 0
            for (i in rawWords.indices) {
                val s = cue.startMs + (span * acc) / totalWeight
                acc += weights[i]
                val e = cue.startMs + (span * acc) / totalWeight
                out += TimedAsrToken(rawWords[i], s, max(s + 20L, e))
            }
        }
        return out
    }

    private fun computeWindowedMatches(
        bookList: List<String>,
        asrList: List<String>
    ): List<TokenMatchPair> {
        if (bookList.isEmpty() || asrList.isEmpty()) return emptyList()
        if (bookList.size <= MAX_DIRECT_MYERS_TOKENS && asrList.size <= MAX_DIRECT_MYERS_TOKENS) {
            return myersEqualPairs(bookList, asrList, 0, 0)
        }
        // Build monotonic seed anchors via rare 3-gram matches so large chapters decompose cleanly.
        val seeds = findRareTrigramSeeds(bookList, asrList)
        val combined = ArrayList<TokenMatchPair>()
        var bCursor = 0
        var aCursor = 0
        for (seed in seeds) {
            if (seed.bookIdx < bCursor || seed.asrIdx < aCursor) continue
            val bSliceEnd = min(seed.bookIdx, bCursor + MAX_DIRECT_MYERS_TOKENS)
            val aSliceEnd = min(seed.asrIdx, aCursor + MAX_DIRECT_MYERS_TOKENS)
            if (bSliceEnd > bCursor && aSliceEnd > aCursor) {
                combined += myersEqualPairs(
                    bookList.subList(bCursor, bSliceEnd),
                    asrList.subList(aCursor, aSliceEnd),
                    bCursor,
                    aCursor
                )
            }
            if (combined.lastOrNull()?.bookIdx != seed.bookIdx) {
                combined += seed
            }
            bCursor = seed.bookIdx + 1
            aCursor = seed.asrIdx + 1
        }
        while (bCursor < bookList.size && aCursor < asrList.size) {
            val bEnd = min(bookList.size, bCursor + MAX_DIRECT_MYERS_TOKENS)
            val aEnd = min(asrList.size, aCursor + MAX_DIRECT_MYERS_TOKENS)
            val chunk = myersEqualPairs(
                bookList.subList(bCursor, bEnd),
                asrList.subList(aCursor, aEnd),
                bCursor,
                aCursor
            )
            combined += chunk
            if (chunk.isNotEmpty()) {
                bCursor = chunk.last().bookIdx + 1
                aCursor = chunk.last().asrIdx + 1
            } else {
                bCursor += MAX_DIRECT_MYERS_TOKENS / 2
                aCursor += MAX_DIRECT_MYERS_TOKENS / 2
            }
        }
        return combined.distinctBy { it.bookIdx to it.asrIdx }.sortedBy { it.bookIdx }
    }

    private fun findRareTrigramSeeds(
        bookList: List<String>,
        asrList: List<String>
    ): List<TokenMatchPair> {
        if (bookList.size < 3 || asrList.size < 3) return emptyList()
        val bookTrigrams = HashMap<String, MutableList<Int>>()
        for (i in 0..(bookList.size - 3)) {
            val key = "${bookList[i]}\u0001${bookList[i + 1]}\u0001${bookList[i + 2]}"
            val list = bookTrigrams.getOrPut(key) { ArrayList(1) }
            if (list.size < 3) list += i
        }
        val candidates = ArrayList<TokenMatchPair>()
        for (j in 0..(asrList.size - 3)) {
            val key = "${asrList[j]}\u0001${asrList[j + 1]}\u0001${asrList[j + 2]}"
            val hits = bookTrigrams[key]
            if (hits != null && hits.size == 1) {
                val bi = hits[0]
                candidates += TokenMatchPair(bi, j)
                candidates += TokenMatchPair(bi + 1, j + 1)
                candidates += TokenMatchPair(bi + 2, j + 2)
            }
        }
        return longestIncreasingByAsr(candidates.sortedBy { it.bookIdx })
    }

    private fun longestIncreasingByAsr(sortedByBook: List<TokenMatchPair>): List<TokenMatchPair> {
        if (sortedByBook.isEmpty()) return emptyList()
        val tailsIdx = IntArray(sortedByBook.size)
        val prev = IntArray(sortedByBook.size) { -1 }
        var len = 0
        for (i in sortedByBook.indices) {
            val asrVal = sortedByBook[i].asrIdx
            var lo = 0
            var hi = len
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sortedByBook[tailsIdx[mid]].asrIdx < asrVal) lo = mid + 1 else hi = mid
            }
            if (lo > 0) prev[i] = tailsIdx[lo - 1]
            tailsIdx[lo] = i
            if (lo == len) len++
        }
        val out = ArrayList<TokenMatchPair>(len)
        var k = tailsIdx[len - 1]
        while (k >= 0) {
            out += sortedByBook[k]
            k = prev[k]
        }
        out.reverse()
        return out
    }

    /**
     * Exact Myers O((N+M)D) shortest-edit-script returning strictly matching `(bookIdx, asrIdx)` pairs.
     */
    private fun myersEqualPairs(
        a: List<String>,
        b: List<String>,
        bookOffset: Int,
        asrOffset: Int
    ): List<TokenMatchPair> {
        val n = a.size
        val m = b.size
        if (n == 0 || m == 0) return emptyList()
        val maxD = min(n + m, MAX_MYERS_EDIT_DISTANCE)
        val vOffset = maxD + 1
        val v = IntArray(2 * maxD + 3)
        val trace = ArrayList<IntArray>(min(maxD + 1, 256))

        var foundD = -1
        outer@ for (d in 0..maxD) {
            val snapshot = v.copyOf()
            trace += snapshot
            var k = -d
            while (k <= d) {
                val down = k == -d || (k != d && v[vOffset + k - 1] < v[vOffset + k + 1])
                var x = if (down) v[vOffset + k + 1] else v[vOffset + k - 1] + 1
                var y = x - k
                while (x < n && y < m && a[x] == b[y]) {
                    x++
                    y++
                }
                v[vOffset + k] = x
                if (x >= n && y >= m) {
                    foundD = d
                    break@outer
                }
                k += 2
            }
        }
        if (foundD < 0) {
            // Bounded LCS fallback if edit distance exceeded cap (e.g. heavily abridged audio).
            return longestIncreasingByAsr(findRareBigramOrTokenPairs(a, b, bookOffset, asrOffset))
        }

        val pairs = ArrayList<TokenMatchPair>(min(n, m))
        var x = n
        var y = m
        for (d in foundD downTo 0) {
            val prevV = trace[d]
            val k = x - y
            val prevK = if (d == 0) 0 else if (k == -d || (k != d && prevV[vOffset + k - 1] < prevV[vOffset + k + 1])) {
                k + 1
            } else {
                k - 1
            }
            val prevX = if (d == 0) 0 else prevV[vOffset + prevK]
            val prevY = prevX - prevK
            while (x > prevX && y > prevY) {
                x--
                y--
                pairs += TokenMatchPair(bookOffset + x, asrOffset + y)
            }
            if (d > 0) {
                x = prevX
                y = prevY
            }
        }
        pairs.reverse()
        return pairs
    }

    private fun findRareBigramOrTokenPairs(
        a: List<String>,
        b: List<String>,
        bookOffset: Int,
        asrOffset: Int
    ): List<TokenMatchPair> {
        val index = HashMap<String, Int>()
        val dup = HashSet<String>()
        for (i in 0 until a.size - 1) {
            val key = "${a[i]}\u0001${a[i + 1]}"
            if (key in dup) continue
            if (index.containsKey(key)) {
                index.remove(key)
                dup += key
            } else {
                index[key] = i
            }
        }
        val hits = ArrayList<TokenMatchPair>()
        for (j in 0 until b.size - 1) {
            val key = "${b[j]}\u0001${b[j + 1]}"
            val ai = index[key] ?: continue
            hits += TokenMatchPair(bookOffset + ai, asrOffset + j)
            hits += TokenMatchPair(bookOffset + ai + 1, asrOffset + j + 1)
        }
        return hits.distinctBy { it.bookIdx to it.asrIdx }.sortedBy { it.bookIdx }
    }

    private fun filterReliableAnchorRuns(
        rawMatches: List<TokenMatchPair>,
        bookTokens: List<IndexedBookToken>
    ): List<TokenMatchPair> {
        if (rawMatches.isEmpty()) return emptyList()
        val kept = ArrayList<TokenMatchPair>(rawMatches.size)
        var i = 0
        while (i < rawMatches.size) {
            var j = i + 1
            while (j < rawMatches.size &&
                rawMatches[j].bookIdx - rawMatches[j - 1].bookIdx <= 2 &&
                rawMatches[j].asrIdx - rawMatches[j - 1].asrIdx <= 2
            ) {
                j++
            }
            val runLen = j - i
            val singleWord = if (runLen == 1) bookTokens[rawMatches[i].bookIdx].token else ""
            val isStartEdgeMatch = runLen == 1 &&
                rawMatches[i].bookIdx == 0 && rawMatches[i].asrIdx == 0 && singleWord.length >= 4
            val isKeepable = runLen >= 2 || singleWord.length >= 6 || isStartEdgeMatch
            if (isKeepable) {
                for (k in i until j) kept += rawMatches[k]
            }
            i = j
        }
        return kept
    }

    private fun projectTokensToSegmentAnchors(
        bookKey: String,
        companionId: String,
        chapterIndex: Int,
        segments: List<ReadAlongSegment>,
        segTokenRanges: IntArray,
        tokenStartMs: LongArray,
        tokenEndMs: LongArray,
        tokenVerified: BooleanArray,
        tokenInterpolated: BooleanArray,
        firstMatch: TokenMatchPair,
        lastMatch: TokenMatchPair,
        expandedAsr: List<IndexedAsrToken>,
        isApproxChapter: Boolean,
        measuredWpm: Float,
        chapterAudioStartMs: Long
    ): List<ReadAlongAnchorEntity> {
        val msPerWord = (60_000f / measuredWpm.coerceIn(90f, 260f))
        val firstAsrStart = expandedAsr[firstMatch.asrIdx].startMs
        val lastAsrEnd = expandedAsr[lastMatch.asrIdx].endMs
        val out = ArrayList<ReadAlongAnchorEntity>(segments.size)
        var prevEndMs = chapterAudioStartMs

        segments.forEachIndexed { idx, seg ->
            val tStart = segTokenRanges[idx * 2]
            val tEnd = segTokenRanges[idx * 2 + 1]
            val tokenCount = (tEnd - tStart).coerceAtLeast(0)
            var segStart = Long.MAX_VALUE
            var segEnd = Long.MIN_VALUE
            var verifiedCnt = 0
            var interpCnt = 0
            for (t in tStart until tEnd) {
                val s = tokenStartMs[t]
                val e = tokenEndMs[t]
                if (s >= 0L) {
                    segStart = min(segStart, s)
                    segEnd = max(segEnd, max(s, e))
                }
                if (tokenVerified[t]) verifiedCnt++
                if (tokenInterpolated[t]) interpCnt++
            }
            val allInterpolated = verifiedCnt == 0
            if (segStart == Long.MAX_VALUE) {
                if (tEnd <= firstMatch.bookIdx) {
                    val estOffset = ((firstMatch.bookIdx - tStart) * msPerWord).toLong()
                    segStart = (firstAsrStart - estOffset).coerceAtLeast(chapterAudioStartMs)
                    segEnd = (firstAsrStart - ((firstMatch.bookIdx - tEnd) * msPerWord).toLong())
                        .coerceAtLeast(segStart + 50L)
                } else {
                    val estStart = (lastAsrEnd + ((tStart - lastMatch.bookIdx) * msPerWord).toLong())
                        .coerceAtLeast(prevEndMs)
                    segStart = estStart
                    segEnd = estStart + (tokenCount.coerceAtLeast(1) * msPerWord).toLong()
                }
            }
            val clampedStart = max(chapterAudioStartMs, segStart)
            val clampedEnd = max(clampedStart, segEnd)
            prevEndMs = clampedEnd

            val segConfidence = if (tokenCount == 0) 0f else {
                (verifiedCnt.toFloat() / tokenCount.toFloat()).coerceIn(0f, 1f)
            }
            val ref = seg.target as? HighlightTarget.ReflowableCharRange
            out += ReadAlongAnchorEntity(
                bookKey = bookKey,
                companionId = companionId,
                chapterIndex = chapterIndex,
                segmentIndex = seg.segmentIndex,
                blockIndex = ref?.blockIndex ?: 0,
                startChar = ref?.startChar ?: 0,
                endChar = ref?.endChar ?: 0,
                startMs = clampedStart,
                endMs = clampedEnd,
                confidence = segConfidence,
                isInterpolated = allInterpolated || interpCnt > 0,
                isApproximateChapter = isApproxChapter,
                textPreview = seg.rawText.ifBlank { seg.normalizedText }.take(160)
            )
        }
        return out
    }

    private fun buildApproximateFallbackAnchors(
        bookKey: String,
        companionId: String,
        chapterIndex: Int,
        segments: List<ReadAlongSegment>,
        audioStartMs: Long,
        audioEndMs: Long
    ): List<ReadAlongAnchorEntity> {
        val totalWords = segments.sumOf { it.wordCount.coerceAtLeast(1) }.coerceAtLeast(1)
        val spanMs = (audioEndMs - audioStartMs).coerceAtLeast(segments.size * 500L)
        var accWords = 0
        return segments.map { seg ->
            val w = seg.wordCount.coerceAtLeast(1)
            val s = audioStartMs + (spanMs * accWords) / totalWords
            accWords += w
            val e = audioStartMs + (spanMs * accWords) / totalWords
            val ref = seg.target as? HighlightTarget.ReflowableCharRange
            ReadAlongAnchorEntity(
                bookKey = bookKey,
                companionId = companionId,
                chapterIndex = chapterIndex,
                segmentIndex = seg.segmentIndex,
                blockIndex = ref?.blockIndex ?: 0,
                startChar = ref?.startChar ?: 0,
                endChar = ref?.endChar ?: 0,
                startMs = s,
                endMs = max(s + 100L, e),
                confidence = 0f,
                isInterpolated = true,
                isApproximateChapter = true,
                textPreview = seg.rawText.ifBlank { seg.normalizedText }.take(160)
            )
        }
    }

    private fun estimateWpm(
        matches: List<TokenMatchPair>,
        bookTokens: List<IndexedBookToken>,
        asrTokens: List<IndexedAsrToken>,
        fallbackWpm: Float
    ): Float {
        if (matches.size < 4) return fallbackWpm.coerceIn(90f, 260f)
        val first = matches.first()
        val last = matches.last()
        val dtMs = asrTokens[last.asrIdx].endMs - asrTokens[first.asrIdx].startMs
        val dw = last.bookIdx - first.bookIdx + 1
        if (dtMs < 5_000L || dw < 10) return fallbackWpm.coerceIn(90f, 260f)
        return ((dw.toFloat() * 60_000f) / dtMs.toFloat()).coerceIn(90f, 260f)
    }

    private fun estimateDurationMs(wordCount: Int, wpm: Float): Long =
        ((wordCount.coerceAtLeast(1) * 60_000f) / wpm.coerceIn(90f, 260f)).toLong()

    companion object {
        const val DEFAULT_MIN_CONFIDENCE_FLOOR = 0.38f
        const val MAX_DIRECT_MYERS_TOKENS = 480
        const val MAX_MYERS_EDIT_DISTANCE = 320
        const val MAX_SUBSTITUTION_GAP_BOOK_TOKENS = 24
        const val MAX_SUBSTITUTION_GAP_ASR_TOKENS = 28
    }
}
