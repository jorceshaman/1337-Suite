package com.danielsapps.suite1337.core.music.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ParametricEqAndAutoEqBiquadTest {

    @Test
    fun `peaking low shelf and high shelf RBJ biquad responses match target gains`() {
        val sr = 48_000

        // +6 dB Peaking at 1 kHz (Q = 1.414): center = +6 dB, far edges near 0 dB
        val peak = PeqBand(id = "pk", filterType = PeqFilterType.PEAKING, frequencyHz = 1000f, gainDb = 6f, q = 1.414f)
        val peakCoeffs = ParametricEqMath.computeCoefficients(peak, sr)
        assertEquals(6.0, peakCoeffs.magnitudeDbAt(1000.0, sr), 0.15)
        assertEquals(0.0, peakCoeffs.magnitudeDbAt(40.0, sr), 0.25)
        assertEquals(0.0, peakCoeffs.magnitudeDbAt(16_000.0, sr), 0.25)

        // +5 dB Low-Shelf at 120 Hz: DC/sub-bass near +5 dB, treble near 0 dB
        val ls = PeqBand(id = "ls", filterType = PeqFilterType.LOW_SHELF, frequencyHz = 120f, gainDb = 5f, q = 0.707f)
        val lsCoeffs = ParametricEqMath.computeCoefficients(ls, sr)
        assertEquals(5.0, lsCoeffs.magnitudeDbAt(25.0, sr), 0.2)
        assertEquals(0.0, lsCoeffs.magnitudeDbAt(10_000.0, sr), 0.15)

        // -4 dB High-Shelf at 6 kHz: bass near 0 dB, upper treble near -4 dB
        val hs = PeqBand(id = "hs", filterType = PeqFilterType.HIGH_SHELF, frequencyHz = 6000f, gainDb = -4f, q = 0.707f)
        val hsCoeffs = ParametricEqMath.computeCoefficients(hs, sr)
        assertEquals(0.0, hsCoeffs.magnitudeDbAt(100.0, sr), 0.15)
        assertEquals(-4.0, hsCoeffs.magnitudeDbAt(18_000.0, sr), 0.25)

        // Disabled band returns exact unity response
        val off = peak.copy(enabled = false)
        assertEquals(0.0, ParametricEqMath.computeCoefficients(off, sr).magnitudeDbAt(1000.0, sr), 1e-6)
    }

    @Test
    fun `parametric AutoEQ parser preserves more than 10 filters exact Hz gain Q and shelf types`() {
        val rawAutoEq = """
            Preamp: -6.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 4.8 dB Q 0.70
            Filter 2: ON PK Fc 214 Hz Gain -2.3 dB Q 1.15
            Filter 3: ON PK Fc 482 Hz Gain 1.1 dB Q 2.40
            Filter 4: ON PK Fc 910 Hz Gain -1.5 dB Q 3.10
            Filter 5: ON PK Fc 1750 Hz Gain 2.9 dB Q 1.85
            Filter 6: ON PK Fc 2840 Hz Gain -3.4 dB Q 4.20
            Filter 7: ON PK Fc 3910 Hz Gain 1.8 dB Q 2.75
            Filter 8: ON PK Fc 5120 Hz Gain -4.1 dB Q 5.00
            Filter 9: ON PK Fc 6340 Hz Gain 3.2 dB Q 3.60
            Filter 10: ON PK Fc 8200 Hz Gain -2.0 dB Q 4.10
            Filter 11: ON PK Fc 10800 Hz Gain 1.5 dB Q 2.90
            Filter 12: ON HSC Fc 12500 Hz Gain -1.8 dB Q 0.71
            Filter 13: OFF PK Fc 15000 Hz Gain 3.0 dB Q 2.00
        """.trimIndent()

        val parsed = ParametricEqMath.parseParametricAutoEq(rawAutoEq)
        assertNotNull(parsed)
        parsed!!
        assertTrue(parsed.wasExactParametric)
        assertEquals(13, parsed.bands.size) // zero 10-band rounding!
        assertEquals(-6.2f, parsed.preampDb, 0.01f)
        assertEquals(PeqFilterType.LOW_SHELF, parsed.bands[0].filterType)
        assertEquals(105f, parsed.bands[0].frequencyHz, 0.01f)
        assertEquals(4.8f, parsed.bands[0].gainDb, 0.01f)
        assertEquals(0.70f, parsed.bands[0].q, 0.01f)
        assertEquals(2840f, parsed.bands[5].frequencyHz, 0.01f)
        assertEquals(4.20f, parsed.bands[5].q, 0.01f)
        assertEquals(PeqFilterType.HIGH_SHELF, parsed.bands[11].filterType)
        assertEquals(false, parsed.bands[12].enabled)

        // Serializer round-trip preserves all 13 bands cleanly
        val json = ParametricEqMath.serializeBands(parsed.bands)
        val restored = ParametricEqMath.deserializeBands(json)
        assertEquals(13, restored.size)
        assertEquals(parsed.bands[11].filterType, restored[11].filterType)
        assertEquals(parsed.bands[11].frequencyHz, restored[11].frequencyHz, 0.1f)
    }

    @Test
    fun `bs2b crossfeed feeds hard-panned left signal into right channel`() {
        val processor = ParametricEqAndBs2bAudioProcessor().apply {
            bs2bPreset = Bs2bCrossfeedPreset.DEFAULT_700HZ_4_5DB
        }
        val fmt = androidx.media3.common.audio.AudioProcessor.AudioFormat(
            48_000,
            2,
            androidx.media3.common.C.ENCODING_PCM_16BIT
        )
        processor.configure(fmt)
        processor.flush()

        val frames = 512
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            // 300 Hz hard-panned LEFT sine wave, RIGHT silence
            val l = (sin(2.0 * PI * 300.0 * i / 48_000.0) * 20_000.0).toInt().toShort()
            input.putShort(l)
            input.putShort(0)
        }
        input.flip()
        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        var maxRightBleed = 0
        while (output.remaining() >= 4) {
            output.getShort()
            val r = abs(output.getShort().toInt())
            if (r > maxRightBleed) maxRightBleed = r
        }
        assertTrue("Expected bs2b low-frequency crossfeed bleed into right channel, got $maxRightBleed", maxRightBleed > 1500)
    }
}
