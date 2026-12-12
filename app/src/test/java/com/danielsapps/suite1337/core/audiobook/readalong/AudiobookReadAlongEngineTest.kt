package com.danielsapps.suite1337.core.audiobook.readalong

import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.ai.speech.SubtitleAndLrcFormatter
import com.danielsapps.suite1337.core.ai.speech.TranscriptCue
import com.danielsapps.suite1337.core.audiobook.readalong.align.BookTranscriptSelfCorrector
import com.danielsapps.suite1337.core.audiobook.readalong.align.ReadAlongTextNormalizer
import com.danielsapps.suite1337.core.audiobook.readalong.align.SileroVadSpeechGater
import com.danielsapps.suite1337.core.audiobook.readalong.align.TimedAsrToken
import com.danielsapps.suite1337.core.audiobook.readalong.align.VocabularyPromptBuilder
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.InMemoryReadAlongPersistenceStore
import com.danielsapps.suite1337.data.local.ReadAlongAnchorEntity
import com.danielsapps.suite1337.data.local.ReadAlongChapterCheckpointEntity
import com.danielsapps.suite1337.testing.FakeOnnxRuntimeBackend
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class AudiobookReadAlongEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // ---- (a) Sequential OnnxSessionLeaseManager local-inference gating ----

    @Test
    fun `onnx session lease manager serializes concurrent read-along ocr and tts inferences`() = runBlocking {
        val dir = tempFolder.newFolder("onnx_seq")
        val primary = File(dir, "enc.onnx").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val secondary = File(dir, "dec.onnx").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val backend = FakeOnnxRuntimeBackend()
        val manager = OnnxSessionLeaseManager(runtimeBackend = backend, defaultIdleTtlMs = 5_000L)
        manager.resetInferenceTelemetryForTest()

        val jobs = listOf(
            async {
                manager.withSequentialInference("read_along_align") {
                    manager.withDualHandleSessions(primary, secondary) { _, _, _, _, _ ->
                        delay(35L)
                        "align_ok"
                    }
                }
            },
            async {
                manager.withSequentialInference("pp_ocr") {
                    manager.withHandleSession(primary) { _, _, _ ->
                        delay(35L)
                        "ocr_ok"
                    }
                }
            },
            async {
                manager.withSequentialInference("neural_tts") {
                    manager.withHandleSession(secondary) { _, _, _ ->
                        delay(35L)
                        "tts_ok"
                    }
                }
            }
        )

        val results = jobs.awaitAll()
        assertEquals(listOf("align_ok", "ocr_ok", "tts_ok"), results)
        assertEquals(1, manager.maxConcurrentInferencesObserved)
        assertEquals(
            setOf("read_along_align", "pp_ocr", "neural_tts"),
            manager.completedInferenceConsumersSnapshot().toSet()
        )
        manager.evictAllNow("test_cleanup")
    }

    // ---- (b) Vocabulary initial_prompt extraction & VAD offset mapping ----

    @Test
    fun `vocabulary prompt builder prioritizes character notes headings and proper nouns under 200 tokens`() {
        val notes = listOf(
            AudiobookCharacterNoteEntity(bookKey = "b1", characterName = "Kaladin Stormblessed"),
            AudiobookCharacterNoteEntity(bookKey = "b1", characterName = "Shallan Davar")
        )
        val fillerNames = (1..120).joinToString(" ") { idx -> "However Arcanum$idx stood beside Dalinar Kholin." }
        val segs = listOf(
            makeSegment(0, 0, "The wind whispered across Shattered Plains as Jasnah Kholin arrived. $fillerNames")
        )

        val prompt = VocabularyPromptBuilder.buildInitialPrompt(
            chapterTitle = "Honor Chasm",
            segments = segs,
            characterNotes = notes
        )

        assertTrue(prompt.contains("Kaladin Stormblessed"))
        assertTrue(prompt.contains("Shallan Davar"))
        assertTrue(prompt.contains("Honor Chasm"))
        assertTrue(prompt.contains("Shattered Plains"))
        assertFalse(prompt.split(", ").any { it.equals("The", ignoreCase = true) })
        assertFalse(prompt.split(", ").any { it.equals("However", ignoreCase = true) })
        assertTrue(
            "Expected prompt tokens <= 200 but got ${VocabularyPromptBuilder.estimatePromptTokenCount(prompt)}",
            VocabularyPromptBuilder.estimatePromptTokenCount(prompt) <= VocabularyPromptBuilder.MAX_PROMPT_TOKENS
        )
    }

    @Test
    fun `silero vad gater and offset mapper preserve exact original millisecond offsets across silence`() {
        val sr = 16_000
        val totalSamples = sr * 10 // 10 seconds
        val samples = FloatArray(totalSamples)
        // Speech region 1: [1.0s..3.0s], silence/music gap: [3.0s..6.0s], Speech region 2: [6.0s..8.5s]
        for (i in (sr * 1) until (sr * 3)) samples[i] = 0.5f
        for (i in (sr * 6) until (sr * 8 + sr / 2)) samples[i] = 0.5f

        val gater = SileroVadSpeechGater()
        val result = gater.gateSamplesWithScorer(
            samples = samples,
            sampleRateHz = sr,
            frameSamples = 512,
            threshold = 0.5f,
            minSilenceGapMs = 450,
            padMs = 0,
            baseAudioOffsetMs = 12_000L
        ) { frame -> if (frame.any { abs(it) > 0.1f }) 0.95f else 0.05f }

        assertEquals(2, result.mapper.regions.size)
        val r1 = result.mapper.regions[0]
        val r2 = result.mapper.regions[1]
        assertTrue("Region 1 should start near 1000ms (was ${r1.originalStartMs})", abs(r1.originalStartMs - 1_000L) < 80L)
        assertTrue("Region 2 should start near 6000ms (was ${r2.originalStartMs})", abs(r2.originalStartMs - 6_000L) < 80L)

        // Compacted time right after region 1 maps cleanly to region 2's original offset + base offset.
        val compactProbeMs = r1.compactEndMs + 500L
        val mappedOriginal = result.mapper.compactMsToOriginalMs(compactProbeMs)
        assertTrue(
            "Expected mapped offset near ${12_000L + 6_500L}ms but got ${mappedOriginal}ms",
            abs(mappedOriginal - (12_000L + 6_500L)) < 120L
        )
        assertTrue(result.mapper.skippedSilenceDurationMs > 3_500L)
    }

    // ---- (c) Myers-diff self-correction + number-word equivalence + proportional interpolation ----

    @Test
    fun `text normalizer matches years cardinals and ordinals bidirectionally`() {
        assertEquals(
            ReadAlongTextNormalizer.tokenizeCanonical("In 1984 on the 1st day"),
            ReadAlongTextNormalizer.tokenizeCanonical("In nineteen eighty-four on the first day")
        )
        assertEquals(
            ReadAlongTextNormalizer.tokenizeCanonical("2001"),
            ReadAlongTextNormalizer.tokenizeCanonical("two thousand and one")
        )
        assertEquals(
            ReadAlongTextNormalizer.tokenizeCanonical("42"),
            ReadAlongTextNormalizer.tokenizeCanonical("forty-two")
        )
    }

    @Test
    fun `myers diff replaces misspelled asr proper nouns with book text and interpolates gaps proportionally`() {
        val segs = listOf(
            makeSegment(0, 0, "Young Kaladin Stormblessed watched the stormfront roll over 1984 Kharbranth.")
        )
        // ASR misspells "Kaladin Stormblessed" -> "Kalladin Stormblest", "Kharbranth" -> "Carbranth",
        // and transcribes "1984" as "nineteen eighty-four".
        val asrTokens = listOf(
            TimedAsrToken("Young", 1_000L, 1_300L),
            TimedAsrToken("Kalladin", 1_300L, 1_800L),
            TimedAsrToken("Stormblest", 1_800L, 2_500L),
            TimedAsrToken("watched", 2_500L, 2_900L),
            TimedAsrToken("the", 2_900L, 3_050L),
            TimedAsrToken("stormfront", 3_050L, 3_600L),
            TimedAsrToken("roll", 3_600L, 3_850L),
            TimedAsrToken("over", 3_850L, 4_100L),
            TimedAsrToken("nineteen", 4_100L, 4_500L),
            TimedAsrToken("eighty", 4_500L, 4_800L),
            TimedAsrToken("four", 4_800L, 5_100L),
            TimedAsrToken("Carbranth", 5_100L, 5_700L)
        )

        val corrector = BookTranscriptSelfCorrector()
        val result = corrector.alignChapterWithTimedTokens(
            bookKey = "storm_1",
            companionId = "storm.epub",
            chapterIndex = 0,
            segments = segs,
            asrTokens = asrTokens
        )

        assertFalse(result.isApproximate)
        assertTrue(result.matchConfidence >= 0.65f)
        val anchor = result.anchors.single()
        // Ground-truth book text preserved verbatim.
        assertEquals(segs.single().rawText, anchor.textPreview)
        assertTrue(anchor.startMs == 1_000L)
        assertTrue(anchor.isInterpolated)

        val kaladinTok = result.correctedTokens.first { it.token == "kaladin" }
        val stormblessedTok = result.correctedTokens.first { it.token == "stormblessed" }
        assertTrue(kaladinTok.isInterpolated && stormblessedTok.isInterpolated)
        assertEquals(1_300L, kaladinTok.startMs)
        assertEquals(2_500L, stormblessedTok.endMs)
        // Longer word "stormblessed" receives strictly more interpolated duration than "kaladin".
        assertTrue(
            "Expected stormblessed duration > kaladin duration",
            (stormblessedTok.endMs - stormblessedTok.startMs) > (kaladinTok.endMs - kaladinTok.startMs)
        )
    }

    // ---- (d) One-sided intro/footnote isolation without drift + low-confidence abridged fallback ----

    @Test
    fun `one sided audio intro and unspoken ebook footnote do not shift downstream alignment`() {
        val segs = listOf(
            makeSegment(0, 0, "The iron gate creaked open beneath the pale winter moon."),
            makeSegment(1, 0, "Footnote seven refers to the archival ledger compiled during the third republic."),
            makeSegment(2, 0, "Footsteps echoed softly across the wet cobblestones of the courtyard.")
        )
        // Audio has a publisher intro before seg 0 and completely skips footnote seg 1.
        val asrCues = listOf(
            TranscriptCue(id = "intro", startMs = 0L, endMs = 4_000L, text = "This is an unabridged studio recording read aloud for listeners."),
            TranscriptCue(id = "s0", startMs = 5_000L, endMs = 8_500L, text = "The iron gate creaked open beneath the pale winter moon."),
            TranscriptCue(id = "s2", startMs = 9_000L, endMs = 12_500L, text = "Footsteps echoed softly across the wet cobblestones of the courtyard.")
        )

        val result = BookTranscriptSelfCorrector().alignChapter(
            bookKey = "book_drift",
            companionId = "book.epub",
            chapterIndex = 0,
            segments = segs,
            asrCues = asrCues
        )

        assertTrue("Expected publisher intro tokens skipped", result.skippedAudioIntroTokens >= 8)
        assertTrue("Expected footnote tokens skipped", result.skippedBookTokens >= 8)

        val a0 = result.anchors[0]
        val a1 = result.anchors[1]
        val a2 = result.anchors[2]
        assertTrue("seg 0 should start near 5000ms (got ${a0.startMs})", abs(a0.startMs - 5_000L) < 250L)
        assertEquals(0f, a1.confidence, 0.001f)
        assertTrue("seg 2 should remain anchored near 9000ms (got ${a2.startMs})", abs(a2.startMs - 9_000L) < 350L)
        assertFalse(result.isApproximate)
    }

    @Test
    fun `low confidence mismatched or abridged chapter is marked approximate`() {
        val segs = listOf(
            makeSegment(0, 0, "Astronomers calibrated the equatorial telescope beneath the Atacama desert sky."),
            makeSegment(1, 0, "Interferometry linked forty distant dishes across the high plateau.")
        )
        val unrelatedAsr = listOf(
            TranscriptCue(id = "m1", startMs = 0L, endMs = 5_000L, text = "Bake sourdough bread gently until the golden crust crackles warmly.")
        )
        val result = BookTranscriptSelfCorrector().alignChapter(
            bookKey = "mismatch",
            companionId = "book.epub",
            chapterIndex = 0,
            segments = segs,
            asrCues = unrelatedAsr,
            chapterAudioStartMs = 0L,
            chapterAudioEndMs = 10_000L
        )
        assertTrue(result.isApproximate)
        assertTrue(result.anchors.all { it.isApproximateChapter })
        assertTrue(result.matchConfidence < BookTranscriptSelfCorrector.DEFAULT_MIN_CONFIDENCE_FLOOR)
    }

    // ---- (e) Book-corrected .srt / .smil serialization & chapter-checkpoint resumption ----

    @Test
    fun `book corrected srt and smil export omit unspoken footnotes and round trip cleanly`() {
        val anchors = listOf(
            ReadAlongAnchorEntity("bk", "comp", 0, 0, startMs = 5_000L, endMs = 8_500L, confidence = 1f, textPreview = "First verified sentence."),
            ReadAlongAnchorEntity("bk", "comp", 0, 1, startMs = 8_500L, endMs = 8_500L, confidence = 0f, isInterpolated = true, textPreview = "Unspoken footnote."),
            ReadAlongAnchorEntity("bk", "comp", 0, 2, startMs = 9_000L, endMs = 12_500L, confidence = 0.9f, textPreview = "Second verified sentence.")
        )

        val srt = ReadAlongSidecarExporter.exportTranscriptString(anchors, ReadAlongTranscriptFormat.SRT)
        val parsedSrt = SubtitleAndLrcFormatter.parseSrt(srt)
        assertEquals(2, parsedSrt.size)
        assertEquals("First verified sentence.", parsedSrt[0].text)
        assertEquals("Second verified sentence.", parsedSrt[1].text)
        assertFalse(srt.contains("Unspoken footnote"))

        val smil = ReadAlongSidecarExporter.exportSmilString(
            bookTitle = "Dune & Stars",
            audioFileNameOrHref = "book.m4b",
            textFileNameOrHref = "ch1.xhtml",
            anchors = anchors
        )
        val parsedSmil = SmilMediaOverlayParser.parse(smil)
        assertEquals(2, parsedSmil.size)
        assertEquals(5_000L, parsedSmil[0].clipBeginMs)
        assertEquals(12_500L, parsedSmil[1].clipEndMs)
        assertEquals("Second verified sentence.", parsedSmil[1].inlineText)
    }

    @Test
    fun `chapter checkpoint resumption skips completed narrative chapters and non narrative matter`() = runBlocking {
        val chapters = listOf(
            ReadAlongChapterDescriptor(0, "cover", "Cover", isNarrativeBody = false, wordCount = 5, blockCount = 1, segmentCount = 1),
            ReadAlongChapterDescriptor(1, "ch1", "Chapter 1", isNarrativeBody = true, wordCount = 400, blockCount = 10, segmentCount = 15),
            ReadAlongChapterDescriptor(2, "ch2", "Chapter 2", isNarrativeBody = true, wordCount = 450, blockCount = 12, segmentCount = 18),
            ReadAlongChapterDescriptor(3, "ch3", "Chapter 3", isNarrativeBody = true, wordCount = 380, blockCount = 9, segmentCount = 14)
        )
        val store = InMemoryReadAlongPersistenceStore()
        store.replaceChapterAnchors(
            bookKey = "bk1",
            companionId = "c1",
            chapterIndex = 1,
            anchors = listOf(ReadAlongAnchorEntity("bk1", "c1", 1, 0, startMs = 0L, endMs = 3_000L, confidence = 1f, textPreview = "Hello")),
            checkpoint = ReadAlongChapterCheckpointEntity("bk1", "c1", 1, anchorCount = 1, matchConfidence = 0.92f)
        )

        val done = store.getCheckpointsForBook("bk1", "c1").map { it.chapterIndex }.toSet()
        val remaining = ChapterCheckpointResumptionPlanner.remainingNarrativeChapters(chapters, done)
        assertEquals(listOf(2, 3), remaining.map { it.chapterIndex })

        val forceAll = ChapterCheckpointResumptionPlanner.remainingNarrativeChapters(chapters, done, forceRealign = true)
        assertEquals(listOf(1, 2, 3), forceAll.map { it.chapterIndex })
        assertNotNull(store.getChapterCheckpoint("bk1", "c1", 1))
    }

    @Test
    fun `companion stem matcher strips track numbers narrator tags and bitrate suffixes`() {
        val score = CompanionStemMatcher.stemSimilarity(
            "01 - The Way of Kings (Read by Michael Kramer) [128kbps].m4b",
            "The Way of Kings.epub"
        )
        assertTrue("Expected high stem similarity but got $score", score >= 0.95f)
    }

    private fun makeSegment(segIdx: Int, chapterIdx: Int, rawText: String): ReadAlongSegment {
        val norm = RichBlockPlainTextExtractor.normalizeForMatching(rawText)
        return ReadAlongSegment(
            segmentIndex = segIdx,
            chapterIndex = chapterIdx,
            normalizedText = norm,
            wordCount = RichBlockPlainTextExtractor.countWords(norm),
            rawText = rawText,
            target = HighlightTarget.ReflowableCharRange(chapterIdx, segIdx, 0, rawText.length)
        )
    }
}
