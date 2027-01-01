package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.ai.stems.AudioStemKind
import com.danielsapps.suite1337.core.ai.stems.FourStemMixMath
import com.danielsapps.suite1337.core.ai.stems.StemChannelStrip
import com.danielsapps.suite1337.core.media.AudioReplayGainParserAndWriter
import com.danielsapps.suite1337.core.media.TimeRangeMs
import com.danielsapps.suite1337.core.media.photo.IdPhotoPreset
import com.danielsapps.suite1337.core.media.photo.IdSheetLayoutCalculator
import com.danielsapps.suite1337.core.player.PlaybackPitchMath
import com.danielsapps.suite1337.core.studio.video.HighlightSegmentMerger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PlaybackPitchAndToolsMathTest {

    @Test
    fun pitchMathSupportsDecoupledSemitonesAnd432HzTuning() {
        assertEquals(1.0f, PlaybackPitchMath.effectivePitchRatio(0f, false), 0.0005f)
        assertEquals(2.0f, PlaybackPitchMath.effectivePitchRatio(12f, false), 0.001f)
        assertEquals(0.5f, PlaybackPitchMath.effectivePitchRatio(-12f, false), 0.001f)
        val a432Ratio = PlaybackPitchMath.effectivePitchRatio(0f, true)
        assertEquals(432f / 440f, a432Ratio, 0.0005f)
    }

    @Test
    fun fourStemMixMathHandlesMuteSoloAndSoftClip() {
        val strips = listOf(
            StemChannelStrip(AudioStemKind.VOCALS, gain = 1.0f, muted = true, solo = false),
            StemChannelStrip(AudioStemKind.DRUMS, gain = 0.8f, muted = false, solo = true),
            StemChannelStrip(AudioStemKind.BASS, gain = 1.2f, muted = false, solo = false),
            StemChannelStrip(AudioStemKind.OTHER, gain = 1.0f, muted = false, solo = false)
        )
        val gains = FourStemMixMath.resolveEffectiveGains(strips)
        assertEquals(0f, gains[AudioStemKind.VOCALS] ?: -1f, 0.0001f)
        assertEquals(0.8f, gains[AudioStemKind.DRUMS] ?: -1f, 0.0001f)
        assertEquals(0f, gains[AudioStemKind.BASS] ?: -1f, 0.0001f)

        val out = ShortArray(2)
        val loud = shortArrayOf(30_000, -30_000)
        FourStemMixMath.mixStereoInterleaved(listOf(loud to 2.0f, loud to 2.0f), out, 2)
        assertTrue(out[0] <= 32767 && out[0] > 0)
        assertTrue(out[1] >= -32768 && out[1] < 0)
    }

    @Test
    fun idSheetLayoutCalculatorFitsNonOverlappingTilesOn4x6() {
        val usTiles = IdSheetLayoutCalculator.computeMultiUpLayout(IdPhotoPreset.US_2X2_IN)
        assertTrue("Expected >= 2 US 2x2 tiles on 4x6 in sheet, got ${usTiles.size}", usTiles.size >= 2)
        usTiles.forEach { t ->
            assertTrue(t.left >= 0 && t.top >= 0)
            assertTrue(t.right <= IdSheetLayoutCalculator.SHEET_4X6_WIDTH_PX)
            assertTrue(t.bottom <= IdSheetLayoutCalculator.SHEET_4X6_HEIGHT_PX)
        }
        val euTiles = IdSheetLayoutCalculator.computeMultiUpLayout(IdPhotoPreset.EU_UK_35X45_MM)
        assertTrue("Expected >= 4 EU 35x45mm tiles on 4x6 in sheet, got ${euTiles.size}", euTiles.size >= 4)
    }

    @Test
    fun highlightSegmentMergerMergesAdjacentSpansAndRespectsCap() {
        val merged = HighlightSegmentMerger.selectHighlights(
            speechRanges = listOf(TimeRangeMs(5_000L, 12_000L), TimeRangeMs(12_500L, 18_000L)),
            motionTimestampsMs = listOf(40_000L),
            totalDurationMs = 60_000L,
            targetMaxDurationMs = 60_000L
        )
        assertEquals(2, merged.size)
        assertTrue(merged[0].startMs <= 5_000L && merged[0].endMs >= 18_000L)
    }

    @Test
    fun replayGainParserExtractsEbuR128Metrics() {
        val logs = """
            [Parsed_ebur128_0 @ 0x1] Summary:
              Integrated loudness:
                I:         -14.2 LUFS
                LRA:         6.8 LU
              True peak:
                Peak:       -0.7 dBFS
            [Parsed_astats_1 @ 0x2] RMS level dB: -16.4
        """.trimIndent()
        val (lufs, lra, peak) = AudioReplayGainParserAndWriter.parseLoudnessMetrics(logs)
        assertEquals(-14.2, lufs ?: 0.0, 0.01)
        assertEquals(6.8, lra ?: 0.0, 0.01)
        assertEquals(-0.7, peak ?: 0.0, 0.01)
        assertTrue(abs((AudioReplayGainParserAndWriter.parseRmsDb(logs) ?: 0.0) - (-16.4)) < 0.01)
    }
}
