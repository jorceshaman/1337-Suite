package com.danielsapps.suite1337.core.studio.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioMagicEraserTest {

    @Test
    fun `dB to linear gain maps mute, unity, and plus 6 dB accurately`() {
        assertEquals(0f, AudioMagicEraserMixer.dbToLinearGain(-60f), 1e-6f)
        assertEquals(0f, AudioMagicEraserMixer.dbToLinearGain(-80f), 1e-6f)
        assertEquals(1f, AudioMagicEraserMixer.dbToLinearGain(0f), 1e-4f)
        assertEquals(1.9953f, AudioMagicEraserMixer.dbToLinearGain(6f), 1e-3f)
    }

    @Test
    fun `mixStems sums linearly at 0 dB and soft-clipping limiter protects headroom at plus 6 dB`() {
        val sp = floatArrayOf(0.2f, -0.25f, 0.9f, -0.9f)
        val mu = floatArrayOf(0.1f, 0.10f, 0.9f, -0.9f)
        val am = floatArrayOf(0.05f, -0.05f, 0.9f, -0.9f)

        val unity = AudioMagicEraserMixer.mixStems(sp, mu, am, AudioMagicEraserGains(0f, 0f, 0f))
        assertEquals(0.35f, unity[0], 1e-4f)
        assertEquals(-0.20f, unity[1], 1e-4f)

        // All 3 stems boosted +6 dB sum above 5.0 amplitude — limiter must clamp strictly < 1.0
        val boosted = AudioMagicEraserMixer.mixStems(sp, mu, am, AudioMagicEraserGains(6f, 6f, 6f))
        for (sample in boosted) {
            assertTrue("Expected soft limiter headroom < 1.0f, got $sample", abs(sample) < 1.0f)
        }
        assertTrue(boosted[2] > 0.90f)
        assertTrue(boosted[3] < -0.90f)
        assertTrue(AudioMagicEraserMixer.softClipLimit(0.5f) == 0.5f)
    }

    @Test
    fun `presets isolate voices and remove wind hum as specified`() {
        assertEquals(AudioMagicEraserGains.MUTE_DB, AudioMagicEraserPreset.ISOLATE_VOICES.gains.musicDb, 0.01f)
        assertEquals(AudioMagicEraserGains.MUTE_DB, AudioMagicEraserPreset.ISOLATE_VOICES.gains.ambientDb, 0.01f)
        assertTrue(AudioMagicEraserPreset.ISOLATE_VOICES.gains.speechDb > 0f)

        assertEquals(AudioMagicEraserGains.MUTE_DB, AudioMagicEraserPreset.REMOVE_WIND_HUM.gains.ambientDb, 0.01f)
        assertEquals(0f, AudioMagicEraserPreset.REMOVE_WIND_HUM.gains.musicDb, 0.01f)
    }

    @Test
    fun `remux plan uses lossless video copy when video parameters are Original`() {
        val aacArgs = AudioMagicEraserRemuxPlan.buildFfmpegArgs(
            inputPath = "/tmp/in.mp4",
            mixedWavPath = "/tmp/mix.wav",
            outputPath = "/tmp/out.mp4",
            isVideoSource = true,
            videoParametersAreOriginal = true,
            outputCodec = AudioMagicEraserOutputCodec.AAC
        )
        assertTrue(aacArgs.contains("-c:v") && aacArgs[aacArgs.indexOf("-c:v") + 1] == "copy")
        assertTrue(aacArgs.contains("-c:a") && aacArgs[aacArgs.indexOf("-c:a") + 1] == "aac")
        assertTrue(aacArgs.contains("+faststart"))

        val opusArgs = AudioMagicEraserRemuxPlan.buildFfmpegArgs(
            inputPath = "/tmp/in.mkv",
            mixedWavPath = "/tmp/mix.wav",
            outputPath = "/tmp/out.mkv",
            isVideoSource = true,
            videoParametersAreOriginal = true,
            outputCodec = AudioMagicEraserOutputCodec.OPUS
        )
        assertTrue(opusArgs.contains("-c:v") && opusArgs[opusArgs.indexOf("-c:v") + 1] == "copy")
        assertTrue(opusArgs.contains("-c:a") && opusArgs[opusArgs.indexOf("-c:a") + 1] == "libopus")
        assertFalse(opusArgs.contains("+faststart"))

        val audioOnlyArgs = AudioMagicEraserRemuxPlan.buildFfmpegArgs(
            inputPath = "/tmp/in.wav",
            mixedWavPath = "/tmp/mix.wav",
            outputPath = "/tmp/out.m4a",
            isVideoSource = false,
            videoParametersAreOriginal = false,
            outputCodec = AudioMagicEraserOutputCodec.AAC
        )
        assertTrue(audioOnlyArgs.contains("-vn"))
        assertFalse(audioOnlyArgs.contains("copy"))
    }
}
