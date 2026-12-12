package com.danielsapps.suite1337.core.ai.speech

import com.danielsapps.suite1337.core.music.lyrics.LyricsSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class SpeechSubtitlesAndLrcTest {

    private val sampleCues = listOf(
        TranscriptCue(id = "c1", startMs = 1_250L, endMs = 4_500L, text = "Hello world"),
        TranscriptCue(id = "c2", startMs = 3_723_450L, endMs = 3_726_900L, text = "Second line here")
    )

    @Test
    fun `SRT formatting and round-trip parsing preserve timestamps and text`() {
        val srt = SubtitleAndLrcFormatter.formatSrt(sampleCues)
        assertTrue(srt.contains("00:00:01,250 --> 00:00:04,500"))
        assertTrue(srt.contains("01:02:03,450 --> 01:02:06,900"))

        val parsed = SubtitleAndLrcFormatter.parseSrt(srt)
        assertEquals(2, parsed.size)
        assertEquals(1_250L, parsed[0].startMs)
        assertEquals(4_500L, parsed[0].endMs)
        assertEquals("Hello world", parsed[0].text)
        assertEquals(3_723_450L, parsed[1].startMs)
        assertEquals(3_726_900L, parsed[1].endMs)
        assertEquals("Second line here", parsed[1].text)
    }

    @Test
    fun `VTT formatting includes WEBVTT header and dot millisecond separators`() {
        val vtt = SubtitleAndLrcFormatter.formatVtt(sampleCues)
        assertTrue(vtt.startsWith("WEBVTT\n"))
        assertTrue(vtt.contains("00:00:01.250 --> 00:00:04.500"))
        assertTrue(vtt.contains("01:02:03.450 --> 01:02:06.900"))
    }

    @Test
    fun `LRC formatting and LyricsDocument conversion produce synced AI_GENERATED lines`() {
        val lrcCues = listOf(
            TranscriptCue(id = "l1", startMs = 123_450L, endMs = 126_000L, text = "Chorus line")
        )
        val lrc = SubtitleAndLrcFormatter.formatLrc(lrcCues, title = "Song", artist = "Artist")
        assertTrue(lrc.contains("[ti:Song]"))
        assertTrue(lrc.contains("[ar:Artist]"))
        assertTrue(lrc.contains("[02:03.45]Chorus line"))

        val doc = SubtitleAndLrcFormatter.toLyricsDocument(lrcCues)
        assertTrue(doc.isSynced)
        assertEquals(LyricsSource.AI_GENERATED, doc.source)
        assertEquals(1, doc.lines.size)
        assertEquals(123_450L, doc.lines[0].timestampMs)
    }

    @Test
    fun `shiftCues clamps negative timestamps to zero and updateCue edits text`() {
        val shifted = SubtitleAndLrcFormatter.shiftCues(sampleCues, deltaMs = -2_000L)
        assertEquals(0L, shifted[0].startMs)
        assertTrue(shifted[0].endMs >= shifted[0].startMs)
        assertEquals(3_721_450L, shifted[1].startMs)

        val edited = SubtitleAndLrcFormatter.updateCue(shifted, "c1", "Updated text")
        assertEquals("Updated text", edited.first { it.id == "c1" }.text)
    }

    @Test
    fun `SilenceActivityDetector skips long quiet gaps while keeping spoken windows`() {
        val sr = SpeechAudioPreprocessor.SAMPLE_RATE_HZ
        val samples = FloatArray(sr * 5) // 5 seconds: speech [1s..2s], silence [2s..4s], speech [4s..4.8s]
        for (i in sr until (sr * 2)) {
            samples[i] = (0.4 * sin(2.0 * Math.PI * 440.0 * i / sr)).toFloat()
        }
        for (i in (sr * 4) until (sr * 48 / 10)) {
            samples[i] = (0.4 * sin(2.0 * Math.PI * 520.0 * i / sr)).toFloat()
        }

        val windows = SilenceActivityDetector.detectSpeechWindows(
            samples = samples,
            sampleRateHz = sr,
            skipSilentPauses = true
        )
        assertEquals("Expected 2 active speech windows separated by 2s silence", 2, windows.size)
        assertTrue(windows[0].startMs in 700L..1_100L)
        assertTrue(windows[1].startMs in 3_700L..4_100L)
    }

    @Test
    fun `OpenAiCompatibleAiAdapter parses verbose_json segment timestamps relative to window`() {
        val raw = """
            {
              "language": "en",
              "segments": [
                {"start": 0.5, "end": 2.25, "text": " First segment "},
                {"start": 2.5, "end": 4.0, "text": "Second segment"}
              ]
            }
        """.trimIndent()
        val parsed = OpenAiCompatibleAiAdapter.parseVerboseJsonResponse(
            rawJson = raw,
            windowStartMs = 10_000L,
            windowEndMs = 20_000L
        )
        assertEquals("en", parsed.detectedLanguage)
        assertEquals(2, parsed.cues.size)
        assertEquals(10_500L, parsed.cues[0].startMs)
        assertEquals(12_250L, parsed.cues[0].endMs)
        assertEquals("First segment", parsed.cues[0].text)
        assertEquals(12_500L, parsed.cues[1].startMs)
        assertEquals(14_000L, parsed.cues[1].endMs)
    }
}
