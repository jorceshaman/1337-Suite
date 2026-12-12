package com.danielsapps.suite1337.core.media.dsp

import com.danielsapps.suite1337.core.music.library.AudioTagHeaderProbe
import com.danielsapps.suite1337.core.player.GraphicEqPreset
import com.danielsapps.suite1337.core.player.ReplayGainMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class ReplayGainAndEqPresetsTest {

    @Test
    fun `ReplayGainCalculator handles OFF, TRACK, ALBUM, SMART, and peak-clip guard`() {
        assertEquals(
            0f,
            ReplayGainCalculator.resolveEffectiveGainDb(
                mode = ReplayGainMode.OFF,
                isAlbumContext = true,
                trackGainDb = -4.0f,
                albumGainDb = -2.0f
            ),
            0.001f
        )

        assertEquals(
            -4.0f,
            ReplayGainCalculator.resolveEffectiveGainDb(
                mode = ReplayGainMode.TRACK,
                isAlbumContext = true,
                trackGainDb = -4.0f,
                albumGainDb = -2.0f,
                preventClipping = false
            ),
            0.001f
        )

        assertEquals(
            -2.0f,
            ReplayGainCalculator.resolveEffectiveGainDb(
                mode = ReplayGainMode.ALBUM,
                isAlbumContext = false,
                trackGainDb = -4.0f,
                albumGainDb = -2.0f,
                preventClipping = false
            ),
            0.001f
        )

        // SMART mode switches cleanly between album and track context.
        assertEquals(
            -2.0f,
            ReplayGainCalculator.resolveEffectiveGainDb(
                mode = ReplayGainMode.SMART,
                isAlbumContext = true,
                trackGainDb = -4.0f,
                albumGainDb = -2.0f,
                preventClipping = false
            ),
            0.001f
        )
        assertEquals(
            -4.0f,
            ReplayGainCalculator.resolveEffectiveGainDb(
                mode = ReplayGainMode.SMART,
                isAlbumContext = false,
                trackGainDb = -4.0f,
                albumGainDb = -2.0f,
                preventClipping = false
            ),
            0.001f
        )

        // Peak-clip guard caps boost so peak * 10^((rg + preamp)/20) <= 1.0 (0 dBFS).
        // peak = 0.5 -> max headroom = +6.02 dB; with preamp = +2.0 dB, max allowed RG = +4.02 dB.
        val guarded = ReplayGainCalculator.resolveEffectiveGainDb(
            mode = ReplayGainMode.TRACK,
            isAlbumContext = false,
            trackGainDb = 8.0f,
            albumGainDb = null,
            trackPeak = 0.5f,
            preampDb = 2.0f,
            preventClipping = true
        )
        assertEquals(4.02f, guarded, 0.05f)
        assertEquals(1.0f, ReplayGainCalculator.dbToLinear(0f), 0.001f)
        assertEquals(2.0f, ReplayGainCalculator.dbToLinear(6.0206f), 0.01f)
    }

    @Test
    fun `ChannelBalanceAndGainAudioProcessor computes L-R gains and soft-knee limiter safely`() {
        assertEquals(1f to 0f, ChannelBalanceAndGainAudioProcessor.computeChannelGains(-100f))
        assertEquals(1f to 0.5f, ChannelBalanceAndGainAudioProcessor.computeChannelGains(-50f))
        assertEquals(1f to 1f, ChannelBalanceAndGainAudioProcessor.computeChannelGains(0f))
        assertEquals(0.5f to 1f, ChannelBalanceAndGainAudioProcessor.computeChannelGains(50f))
        assertEquals(0f to 1f, ChannelBalanceAndGainAudioProcessor.computeChannelGains(100f))

        // Linear below kneeStart
        assertEquals(0.5f, ChannelBalanceAndGainAudioProcessor.applySoftKneeLimiter(0.5f), 0.0001f)
        assertEquals(-0.8f, ChannelBalanceAndGainAudioProcessor.applySoftKneeLimiter(-0.8f), 0.0001f)

        // Smooth asymptotic ceiling above kneeStart without hard clipping
        val loudPos = ChannelBalanceAndGainAudioProcessor.applySoftKneeLimiter(3.0f)
        val loudNeg = ChannelBalanceAndGainAudioProcessor.applySoftKneeLimiter(-3.0f)
        assertTrue(loudPos > 0.85f && loudPos <= ChannelBalanceAndGainAudioProcessor.DEFAULT_CEILING)
        assertTrue(loudNeg < -0.85f && loudNeg >= -ChannelBalanceAndGainAudioProcessor.DEFAULT_CEILING)
    }

    @Test
    fun `EqPresetSerializer round-trips user presets and per-output profiles cleanly`() {
        val presets = listOf(
            EqUserPreset(
                id = "u1",
                name = "Studio \"Reference\"",
                bandGainsDb = listOf(-15f, -3.5f, 0f, 1.5f, 2f, 0f, -1f, 3f, 6.5f, 15f),
                preampDb = -4.5f,
                bassBoostPercent = 35,
                trebleEnhancePercent = 20,
                virtualizerPercent = 50,
                roomReverbPreset = RoomReverbPreset.PLATE,
                channelBalancePercent = -12.5f,
                monoDownmix = true
            )
        )
        val rawPresets = EqPresetSerializer.serializeUserPresets(presets)
        val parsedPresets = EqPresetSerializer.deserializeUserPresets(rawPresets)
        assertEquals(1, parsedPresets.size)
        val p = parsedPresets.first()
        assertEquals("u1", p.id)
        assertEquals("Studio \"Reference\"", p.name)
        assertEquals(-15f, p.bandGainsDb[0], 0.01f)
        assertEquals(15f, p.bandGainsDb[9], 0.01f)
        assertEquals(-4.5f, p.preampDb, 0.01f)
        assertEquals(35, p.bassBoostPercent)
        assertEquals(20, p.trebleEnhancePercent)
        assertEquals(50, p.virtualizerPercent)
        assertEquals(RoomReverbPreset.PLATE, p.roomReverbPreset)
        assertEquals(-12.5f, p.channelBalancePercent, 0.1f)
        assertTrue(p.monoDownmix)

        val btKey = AudioOutputRouteKey(AudioOutputProfileType.BLUETOOTH, "Sony WH-1000XM5!")
            .storageKey(usePerDeviceBluetooth = true)
        assertEquals("BLUETOOTH:Sony WH-1000XM5", btKey)
        val profileMap = mapOf(
            btKey to DspOutputProfileSnapshot(
                eqEnabled = true,
                presetName = GraphicEqPreset.ROCK.name,
                bandGainsDb = GraphicEqPreset.ROCK.bandGainsDb,
                preampDb = -2.0f,
                bassBoostPercent = 40
            )
        )
        val parsedProfiles = EqPresetSerializer.deserializeOutputProfiles(
            EqPresetSerializer.serializeOutputProfiles(profileMap)
        )
        assertNotNull(parsedProfiles[btKey])
        assertEquals(true, parsedProfiles[btKey]!!.eqEnabled)
        assertEquals(GraphicEqPreset.ROCK.name, parsedProfiles[btKey]!!.presetName)
        assertEquals(40, parsedProfiles[btKey]!!.bassBoostPercent)
    }

    @Test
    fun `AutoEqCurveParser imports GraphicEQ lines and parametric filters onto 10 bands`() {
        val graphicEqText = """
            Preamp: -5.4 dB
            GraphicEQ: 20 -2.0; 31 3.0; 62 2.0; 125 0.0; 250 -1.5; 500 -2.0; 1000 0.0; 2000 2.5; 4000 4.0; 8000 3.0; 16000 1.0
        """.trimIndent()
        val parsedGraphic = AutoEqCurveParser.parse(graphicEqText)
        assertNotNull(parsedGraphic)
        assertEquals(10, parsedGraphic!!.bandGainsDb.size)
        assertEquals(-5.4f, parsedGraphic.preampDb, 0.01f)
        assertEquals(3.0f, parsedGraphic.bandGainsDb[0], 0.05f)
        assertEquals(4.0f, parsedGraphic.bandGainsDb[7], 0.05f)

        val parametricText = """
            Filter 1: ON PK Fc 31 Hz Gain 4.0 dB Q 1.0
            Filter 2: ON PK Fc 1000 Hz Gain -2.0 dB Q 1.4
            Filter 3: ON PK Fc 16000 Hz Gain 2.0 dB Q 0.7
        """.trimIndent()
        val parsedParam = AutoEqCurveParser.parse(parametricText)
        assertNotNull(parsedParam)
        assertEquals(3, parsedParam!!.sourcePointCount)
        assertEquals(-4.0f, parsedParam.preampDb, 0.05f) // derived anti-clip preamp
        assertEquals(4.0f, parsedParam.bandGainsDb[0], 0.05f)
        assertEquals(2.0f, parsedParam.bandGainsDb[9], 0.05f)
    }

    @Test
    fun `AudioTagHeaderProbe extracts ReplayGain peaks alongside gains from FLAC`() {
        val flac = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(StandardCharsets.US_ASCII))
            val vc = buildList {
                add("REPLAYGAIN_TRACK_GAIN=-6.10 dB")
                add("REPLAYGAIN_ALBUM_GAIN=-4.80 dB")
                add("REPLAYGAIN_TRACK_PEAK=0.942100")
                add("REPLAYGAIN_ALBUM_PEAK=0.988500")
            }
            val vendor = "suite".toByteArray(StandardCharsets.UTF_8)
            val body = ByteArrayOutputStream().apply {
                write(intLE(vendor.size))
                write(vendor)
                write(intLE(vc.size))
                vc.forEach { entry ->
                    val b = entry.toByteArray(StandardCharsets.UTF_8)
                    write(intLE(b.size))
                    write(b)
                }
            }.toByteArray()
            write(byteArrayOf(0x84.toByte(), ((body.size shr 16) and 0xFF).toByte(), ((body.size shr 8) and 0xFF).toByte(), (body.size and 0xFF).toByte()))
            write(body)
        }.toByteArray()

        val probe = AudioTagHeaderProbe.probeBytes(flac, "flac")
        assertEquals(-6.10f, probe.replayGainTrackDb!!, 0.01f)
        assertEquals(-4.80f, probe.replayGainAlbumDb!!, 0.01f)
        assertEquals(0.9421f, probe.replayGainTrackPeak!!, 0.001f)
        assertEquals(0.9885f, probe.replayGainAlbumPeak!!, 0.001f)
    }

    @Test
    fun `GraphicEqPreset includes at least 16 distinct genre presets`() {
        val genres = GraphicEqPreset.entries.filter { it.isGenrePreset }
        assertTrue("Expected >= 16 genre presets, found ${genres.size}", genres.size >= 16)
    }

    private fun intLE(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
}
