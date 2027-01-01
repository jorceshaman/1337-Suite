package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.studio.audio.VoiceoverDuckingPlanner
import com.danielsapps.suite1337.core.studio.audio.VoiceoverMixSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VoiceoverDuckingMathTest {

    @Test
    fun duckingEnvelopeAttenuatesBackgroundDuringSpeech() {
        val sr = 1000
        val vo = FloatArray(1000) { i -> if (i in 200..600) 0.5f else 0.0f }
        val env = VoiceoverDuckingPlanner.computeDuckingEnvelope(
            voiceSamples = vo,
            sampleRateHz = sr,
            threshold = 0.05f,
            duckLinearGain = 0.25f,
            attackMs = 20,
            releaseMs = 150
        )
        assertEquals(vo.size, env.size)
        assertTrue("Expected full gain before speech", env[50] > 0.98f)
        assertTrue("Expected ducked gain during speech, got ${env[450]}", env[450] < 0.35f)
        assertTrue("Expected recovery after speech, got ${env[990]}", env[990] > 0.85f)
    }

    @Test
    fun mixVoiceoverWithDuckingAppliesOffsetAndClamps() {
        val bg = FloatArray(2000) { 0.8f }
        val vo = FloatArray(400) { 0.6f }
        val mixed = VoiceoverDuckingPlanner.mixVoiceoverWithDucking(
            bgSamples = bg,
            voiceSamples = vo,
            offsetSamples = 500,
            bgGain = 1.0f,
            voiceGain = 1.2f,
            duckAmountDb = -12f,
            sampleRateHz = 1000
        )
        assertEquals(2000, mixed.size)
        assertTrue("Mixed samples must remain clamped in [-1, 1]", mixed.all { it in -1f..1f })
        assertTrue("Pre-offset background should remain near 0.8", abs(mixed[100] - 0.8f) < 0.02f)
        assertTrue("Expected speech mix to differ from bare background", abs(mixed[700] - 0.8f) > 0.05f)
    }

    @Test
    fun buildVoiceoverMixFilterGraphBuildsSidechainWhenAutoDuckEnabled() {
        val (clauses, outLabel) = VoiceoverDuckingPlanner.buildVoiceoverMixFilterGraph(
            mainAudioLabel = "[0:a]",
            voiceoverInputIdx = 1,
            spec = VoiceoverMixSpec(
                offsetMs = 2500L,
                autoDuckBackground = true,
                neuralDenoisedAlready = false,
                useAfftdnFallback = true,
                normalizeVoiceoverLufs = true
            )
        )
        val joined = clauses.joinToString(";")
        assertEquals("[aout_vo]", outLabel)
        assertTrue(joined.contains("afftdn=nf=-25"))
        assertTrue(joined.contains("loudnorm=I=-16.0"))
        assertTrue(joined.contains("adelay=2500|2500"))
        assertTrue(joined.contains("sidechaincompress="))
    }

    @Test
    fun buildVoiceoverMixFilterGraphSkipsSidechainWhenDisabledAndMainAbsent() {
        val (clausesNoMain, outNoMain) = VoiceoverDuckingPlanner.buildVoiceoverMixFilterGraph(
            mainAudioLabel = null,
            voiceoverInputIdx = 1,
            spec = VoiceoverMixSpec(neuralDenoisedAlready = true, normalizeVoiceoverLufs = false)
        )
        assertEquals("[vo_proc]", outNoMain)
        assertFalse(clausesNoMain.joinToString(";").contains("afftdn"))
        assertFalse(clausesNoMain.joinToString(";").contains("sidechaincompress"))
    }
}
