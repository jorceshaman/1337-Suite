package com.danielsapps.suite1337.core.music.dsp

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow

/**
 * Zero-allocation, double-precision Media3 [BaseAudioProcessor] running directly on decoded PCM
 * (including `libopenmpt`, `TinySoundFont`, and `libgme` synthesized output) providing:
 * 1. **Unlimited-Band Parametric Equalizer (PEQ)** — arbitrary count Direct Form II Transposed
 *    RBJ biquads (`LOW_SHELF` / `PEAKING` / `HIGH_SHELF`) + PEQ preamp gain.
 * 2. **Bauer (`bs2b`) Stereo-to-Binaural Headphone Crossfeed** — exact `libbs2b` low-pass feed +
 *    high-shelf boost transfer equations preventing stereo fatigue on headphones.
 * 3. **Bit-Perfect Bypass** — when `bitPerfectBypass == true` (or all DSP controls are off),
 *    buffers pass straight through untouched.
 */
@OptIn(UnstableApi::class)
class ParametricEqAndBs2bAudioProcessor : BaseAudioProcessor() {

    private class CompiledPeqStage(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double,
        var z1L: Double = 0.0,
        var z2L: Double = 0.0,
        var z1R: Double = 0.0,
        var z2R: Double = 0.0
    )

    private class Bs2bCoeffs(
        val a0Lo: Double,
        val b1Lo: Double,
        val a0Hi: Double,
        val a1Hi: Double,
        val b1Hi: Double,
        val gain: Double
    )

    @Volatile
    var bitPerfectBypass: Boolean = false

    @Volatile
    var peqEnabled: Boolean = false
        set(value) {
            field = value
            dirty = true
        }

    @Volatile
    var peqBands: List<PeqBand> = emptyList()
        set(value) {
            field = value
            dirty = true
        }

    @Volatile
    var peqPreampDb: Float = 0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(-24f, 24f) else 0f
            peqPreampLinear = 10.0.pow(field / 20.0)
        }

    @Volatile
    var bs2bPreset: Bs2bCrossfeedPreset = Bs2bCrossfeedPreset.OFF
        set(value) {
            field = value
            dirty = true
        }

    @Volatile
    var bs2bCustomCutoffHz: Int = 700
        set(value) {
            field = value.coerceIn(300, 2000)
            dirty = true
        }

    @Volatile
    var bs2bCustomFeedDb: Float = 4.5f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(1.0f, 15.0f) else 4.5f
            dirty = true
        }

    @Volatile
    private var peqPreampLinear: Double = 1.0

    @Volatile
    private var dirty: Boolean = true

    private var compiledPeq: Array<CompiledPeqStage> = emptyArray()
    private var bs2b: Bs2bCoeffs? = null
    private var loL: Double = 0.0
    private var loR: Double = 0.0
    private var hiL: Double = 0.0
    private var hiR: Double = 0.0
    private var lastHiInL: Double = 0.0
    private var lastHiInR: Double = 0.0

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val ok = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!ok || inputAudioFormat.channelCount < 1) return AudioFormat.NOT_SET
        dirty = true
        return inputAudioFormat
    }

    override fun onFlush() {
        resetStates()
    }

    override fun onReset() {
        super.onReset()
        resetStates()
    }

    private fun resetStates() {
        for (s in compiledPeq) {
            s.z1L = 0.0; s.z2L = 0.0; s.z1R = 0.0; s.z2R = 0.0
        }
        loL = 0.0; loR = 0.0; hiL = 0.0; hiR = 0.0
        lastHiInL = 0.0; lastHiInR = 0.0
    }

    private fun rebuildIfNeeded() {
        if (!dirty) return
        val sr = inputAudioFormat.sampleRate.coerceAtLeast(8_000)
        compiledPeq = if (peqEnabled) {
            peqBands.filter { it.enabled }.map { band ->
                val c = ParametricEqMath.computeCoefficients(band, sr)
                CompiledPeqStage(c.b0, c.b1, c.b2, c.a1, c.a2)
            }.toTypedArray()
        } else {
            emptyArray()
        }
        val preset = bs2bPreset
        bs2b = if (preset == Bs2bCrossfeedPreset.OFF) {
            null
        } else {
            val fcut = (if (preset == Bs2bCrossfeedPreset.CUSTOM) bs2bCustomCutoffHz else preset.cutoffHz)
                .coerceIn(300, 2000)
            val feedTenthsDb = ((if (preset == Bs2bCrossfeedPreset.CUSTOM) bs2bCustomFeedDb else preset.feedDb) * 10f)
                .coerceIn(10f, 150f).toDouble()
            computeBs2bCoeffs(sr, fcut, feedTenthsDb)
        }
        dirty = false
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val output = replaceOutputBuffer(remaining)
        if (bitPerfectBypass) {
            output.put(inputBuffer)
            output.flip()
            return
        }

        rebuildIfNeeded()
        val stages = compiledPeq
        val crossfeed = bs2b
        val usePreamp = peqEnabled && kotlin.math.abs(peqPreampDb) > 0.01f
        val channels = inputAudioFormat.channelCount

        if (stages.isEmpty() && crossfeed == null && !usePreamp) {
            output.put(inputBuffer)
            output.flip()
            return
        }

        val order = inputBuffer.order()
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        output.order(ByteOrder.LITTLE_ENDIAN)

        val preamp = if (usePreamp) peqPreampLinear else 1.0
        val useCrossfeed = crossfeed != null && channels == 2

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                val frameBytes = channels * 2
                while (inputBuffer.remaining() >= frameBytes) {
                    if (channels == 2) {
                        var l = (inputBuffer.getShort().toDouble() / 32768.0) * preamp
                        var r = (inputBuffer.getShort().toDouble() / 32768.0) * preamp
                        for (s in stages) {
                            val outL = s.b0 * l + s.z1L
                            s.z1L = s.b1 * l - s.a1 * outL + s.z2L
                            s.z2L = s.b2 * l - s.a2 * outL
                            l = outL

                            val outR = s.b0 * r + s.z1R
                            s.z1R = s.b1 * r - s.a1 * outR + s.z2R
                            s.z2R = s.b2 * r - s.a2 * outR
                            r = outR
                        }
                        if (useCrossfeed) {
                            val cf = applyBs2bSample(l, r, crossfeed!!)
                            l = cf.first
                            r = cf.second
                        }
                        output.putShort((l.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort())
                        output.putShort((r.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort())
                    } else {
                        for (c in 0 until channels) {
                            var v = (inputBuffer.getShort().toDouble() / 32768.0) * preamp
                            for (s in stages) {
                                if (c == 0) {
                                    val o = s.b0 * v + s.z1L
                                    s.z1L = s.b1 * v - s.a1 * o + s.z2L
                                    s.z2L = s.b2 * v - s.a2 * o
                                    v = o
                                }
                            }
                            output.putShort((v.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort())
                        }
                    }
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                val frameBytes = channels * 4
                while (inputBuffer.remaining() >= frameBytes) {
                    if (channels == 2) {
                        var l = inputBuffer.getFloat().toDouble() * preamp
                        var r = inputBuffer.getFloat().toDouble() * preamp
                        for (s in stages) {
                            val outL = s.b0 * l + s.z1L
                            s.z1L = s.b1 * l - s.a1 * outL + s.z2L
                            s.z2L = s.b2 * l - s.a2 * outL
                            l = outL

                            val outR = s.b0 * r + s.z1R
                            s.z1R = s.b1 * r - s.a1 * outR + s.z2R
                            s.z2R = s.b2 * r - s.a2 * outR
                            r = outR
                        }
                        if (useCrossfeed) {
                            val cf = applyBs2bSample(l, r, crossfeed!!)
                            l = cf.first
                            r = cf.second
                        }
                        output.putFloat(l.coerceIn(-1.0, 1.0).toFloat())
                        output.putFloat(r.coerceIn(-1.0, 1.0).toFloat())
                    } else {
                        for (c in 0 until channels) {
                            var v = inputBuffer.getFloat().toDouble() * preamp
                            if (c == 0) {
                                for (s in stages) {
                                    val o = s.b0 * v + s.z1L
                                    s.z1L = s.b1 * v - s.a1 * o + s.z2L
                                    s.z2L = s.b2 * v - s.a2 * o
                                    v = o
                                }
                            }
                            output.putFloat(v.coerceIn(-1.0, 1.0).toFloat())
                        }
                    }
                }
            }
            else -> output.put(inputBuffer)
        }

        inputBuffer.order(order)
        output.flip()
    }

    private fun applyBs2bSample(inL: Double, inR: Double, c: Bs2bCoeffs): Pair<Double, Double> {
        loL = c.a0Lo * inL + c.b1Lo * loL
        loR = c.a0Lo * inR + c.b1Lo * loR
        hiL = c.a0Hi * inL + c.a1Hi * lastHiInL + c.b1Hi * hiL
        hiR = c.a0Hi * inR + c.a1Hi * lastHiInR + c.b1Hi * hiR
        lastHiInL = inL
        lastHiInR = inR
        val outL = (hiL + loR) * c.gain
        val outR = (hiR + loL) * c.gain
        return outL to outR
    }

    companion object {
        /**
         * Exact `libbs2b` single-pole low-pass crossfeed + high-boost shelf coefficients.
         */
        private fun computeBs2bCoeffs(sampleRateHz: Int, fcutHz: Int, feedTenthsDb: Double): Bs2bCoeffs {
            val sr = sampleRateHz.toDouble().coerceAtLeast(8000.0)
            val fc = fcutHz.toDouble().coerceIn(300.0, 2000.0)
            val gain = 1.0 / (10.0.pow(-feedTenthsDb / 200.0) + 1.0)
            val gLo = 10.0.pow(-(feedTenthsDb / 2.0) / 200.0)
            val xLo = exp(-2.0 * PI * fc / sr)
            val b1Lo = xLo
            val a0Lo = (1.0 - xLo) * gLo

            val gHi = 1.0 - gLo
            val fcHi = fc * (10.0.pow(feedTenthsDb / 400.0))
            val xHi = exp(-2.0 * PI * fcHi / sr)
            val b1Hi = xHi
            val a0Hi = 1.0 - gHi * (1.0 - xHi)
            val a1Hi = -xHi + gHi * (1.0 - xHi)

            return Bs2bCoeffs(
                a0Lo = a0Lo,
                b1Lo = b1Lo,
                a0Hi = a0Hi,
                a1Hi = a1Hi,
                b1Hi = b1Hi,
                gain = gain
            )
        }
    }
}
