package com.danielsapps.suite1337.core.music.dsp

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

data class VisualizerFrame(
    val bars: FloatArray = FloatArray(LazyFftSpectrumTap.VISUALIZER_BAR_COUNT),
    val peaks: FloatArray = FloatArray(LazyFftSpectrumTap.VISUALIZER_BAR_COUNT),
    val waveform: FloatArray = FloatArray(LazyFftSpectrumTap.WAVEFORM_POINT_COUNT),
    val isEnvelopeFallback: Boolean = false,
    val sequence: Long = 0L
) {
    override fun equals(other: Any?): Boolean =
        other is VisualizerFrame && other.sequence == sequence && other.isEnvelopeFallback == isEnvelopeFallback

    override fun hashCode(): Int = (sequence * 31L + if (isEnvelopeFallback) 1 else 0).toInt()
}

/**
 * Smooth 60fps harmonic envelope fallback strictly for non-ExoPlayer engines (`LibVLC` tracker
 * modules & Android MIDI) when the visualizer is visible on screen and playing.
 */
object VisualizerEnvelopeGenerator {
    fun nextFrame(positionMs: Long, seq: Long): VisualizerFrame {
        val t = positionMs / 1000.0
        val beat = (sin(t * 2.0 * PI * 2.1) * 0.5 + 0.5).toFloat()
        val bars = FloatArray(LazyFftSpectrumTap.VISUALIZER_BAR_COUNT) { i ->
            val f = i.toFloat() / (LazyFftSpectrumTap.VISUALIZER_BAR_COUNT - 1)
            val lowWeight = (1f - f * 0.65f)
            val wave = (sin(t * (2.5 + i * 0.45) + i * 0.7) * 0.5 + 0.5).toFloat()
            val harmonic = (cos(t * (1.7 + i * 0.23)) * 0.5 + 0.5).toFloat()
            ((0.18f + 0.52f * wave * lowWeight + 0.28f * beat * (1f - f * 0.4f) + 0.14f * harmonic) * 0.92f)
                .coerceIn(0.05f, 1f)
        }
        val peaks = FloatArray(LazyFftSpectrumTap.VISUALIZER_BAR_COUNT) { i ->
            (bars[i] + 0.08f).coerceAtMost(1f)
        }
        val waveform = FloatArray(LazyFftSpectrumTap.WAVEFORM_POINT_COUNT) { i ->
            val p = i.toDouble() / LazyFftSpectrumTap.WAVEFORM_POINT_COUNT
            val env = sin(p * PI).toFloat()
            val sig = sin(t * 14.0 + p * 18.0) * 0.55 + sin(t * 27.0 + p * 34.0) * 0.30
            (sig.toFloat() * env * (0.55f + 0.45f * beat)).coerceIn(-1f, 1f)
        }
        return VisualizerFrame(
            bars = bars,
            peaks = peaks,
            waveform = waveform,
            isEnvelopeFallback = true,
            sequence = seq
        )
    }
}

/**
 * Zero-permission, allocation-free PCM FFT spectrum & oscilloscope waveform tap wired into
 * ExoPlayer's `TeeAudioProcessor`.
 *
 * When [isEnabled] is `false` (whenever visualizer view is hidden, paused, stopped, backgrounded,
 * or screen-off), [handleBuffer] returns immediately with zero work.
 */
@OptIn(UnstableApi::class)
class LazyFftSpectrumTap : TeeAudioProcessor.AudioBufferSink {

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var sampleRateHz: Int = 44_100

    @Volatile
    private var channelCount: Int = 2

    @Volatile
    private var encoding: Int = C.ENCODING_PCM_16BIT

    /**
     * Guards every non-volatile field below. handleBuffer/lush run on the audio playback thread while
     * setEnabled/clearBars run on the UI thread; without this a frame computed just before a hide could be
     * published *after* the bars were cleared (the visualizer stays frozen once stopped/backgrounded), and
     * emitSequence++ raced between threads.
     */
    private val stateLock = Any()

    // Pre-allocated FFT & waveform working buffers (zero allocations in handleBuffer).
    private val ringSamples = FloatArray(FFT_SIZE)
    private var ringPos = 0
    private var samplesSinceLastEmit = 0
    private var emitSequence = 0L

    private val real = FloatArray(FFT_SIZE)
    private val imag = FloatArray(FFT_SIZE)
    private val hannWindow = FloatArray(FFT_SIZE) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (FFT_SIZE - 1))).toFloat()
    }
    private val barBinsStart16 = IntArray(BAR_COUNT)
    private val barBinsEnd16 = IntArray(BAR_COUNT)
    private val smoothedBars16 = FloatArray(BAR_COUNT)

    private val barBinsStart32 = IntArray(VISUALIZER_BAR_COUNT)
    private val barBinsEnd32 = IntArray(VISUALIZER_BAR_COUNT)
    private val smoothedBars32 = FloatArray(VISUALIZER_BAR_COUNT)
    private val peakHold32 = FloatArray(VISUALIZER_BAR_COUNT)

    // Backwards-compatible 16-bar snapshot flow
    private val _spectrum = MutableStateFlow(FloatArray(BAR_COUNT))
    val spectrum: StateFlow<FloatArray> = _spectrum.asStateFlow()

    // High-resolution 60fps 32-bar + peak-hold + 128-point waveform snapshot flow
    private val _visualizerFrame = MutableStateFlow(VisualizerFrame())
    val visualizerFrame: StateFlow<VisualizerFrame> = _visualizerFrame.asStateFlow()

    init {
        recomputeBinEdges(sampleRateHz)
    }

    fun setEnabled(active: Boolean) {
        if (enabled == active) return
        enabled = active
        if (!active) {
            clearBars()
        }
    }

    fun isEnabled(): Boolean = enabled

    fun clearBars() {
        synchronized(stateLock) {
            ringPos = 0
            samplesSinceLastEmit = 0
            for (i in 0 until BAR_COUNT) smoothedBars16[i] = 0f
            for (i in 0 until VISUALIZER_BAR_COUNT) {
                smoothedBars32[i] = 0f
                peakHold32[i] = 0f
            }
            emitSequence++
            _spectrum.value = FloatArray(BAR_COUNT)
            _visualizerFrame.value = VisualizerFrame(sequence = emitSequence)
        }
    }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        val sr = sampleRateHz.coerceAtLeast(8_000)
        if (sr != this.sampleRateHz) {
            this.sampleRateHz = sr
            recomputeBinEdges(sr)
        }
        this.channelCount = channelCount.coerceAtLeast(1)
        this.encoding = encoding
        synchronized(stateLock) {
            ringPos = 0
            samplesSinceLastEmit = 0
            if (!enabled) return
            for (i in 0 until BAR_COUNT) smoothedBars16[i] *= 0.5f
            for (i in 0 until VISUALIZER_BAR_COUNT) {
                smoothedBars32[i] *= 0.5f
                peakHold32[i] *= 0.7f
            }
        }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!enabled || !buffer.hasRemaining()) return
        synchronized(stateLock) {
            // Re-check under the lock: setEnabled(false) may have cleared the bars while we waited.
            if (!enabled) return
            handleBufferLocked(buffer)
        }
    }

    private fun handleBufferLocked(buffer: ByteBuffer) {
        val localOrder = buffer.order()
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val ch = channelCount
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_FLOAT -> 4
            else -> {
                buffer.order(localOrder)
                return
            }
        }
        val frameBytes = bytesPerSample * ch
        var pos = buffer.position()
        val limit = buffer.limit()
        var wrote = false
        while (pos + frameBytes <= limit) {
            var mono = 0f
            if (encoding == C.ENCODING_PCM_16BIT) {
                for (c in 0 until ch) {
                    mono += buffer.getShort(pos + c * 2).toFloat() / 32768f
                }
            } else {
                for (c in 0 until ch) {
                    mono += buffer.getFloat(pos + c * 4)
                }
            }
            mono /= ch
            ringSamples[ringPos] = mono
            ringPos = (ringPos + 1) and (FFT_SIZE - 1)
            samplesSinceLastEmit++
            wrote = true
            pos += frameBytes
        }
        buffer.order(localOrder)

        // ~60fps frame emission while visibly attached.
        val emitInterval = (sampleRateHz / 60).coerceAtLeast(256)
        if (wrote && samplesSinceLastEmit >= emitInterval) {
            samplesSinceLastEmit = 0
            computeSpectrum()
        }
    }

    private fun computeSpectrum() {
        var idx = ringPos
        for (i in 0 until FFT_SIZE) {
            real[i] = ringSamples[idx] * hannWindow[i]
            imag[i] = 0f
            idx = (idx + 1) and (FFT_SIZE - 1)
        }
        radix2Fft(real, imag)

        // 16-bar legacy spectrum
        val next16 = FloatArray(BAR_COUNT)
        for (b in 0 until BAR_COUNT) {
            val start = barBinsStart16[b]
            val end = barBinsEnd16[b]
            var peak = 0f
            for (k in start..end) {
                val mag = sqrt(real[k] * real[k] + imag[k] * imag[k])
                if (mag > peak) peak = mag
            }
            val normalized = (ln(1f + peak * 0.45f) / ln(16f)).coerceIn(0f, 1f)
            val smoothed = if (normalized >= smoothedBars16[b]) {
                smoothedBars16[b] * 0.30f + normalized * 0.70f
            } else {
                smoothedBars16[b] * 0.80f + normalized * 0.20f
            }
            smoothedBars16[b] = smoothed
            next16[b] = smoothed
        }
        _spectrum.value = next16

        // 32-bar + peak hold spectrum
        val next32 = FloatArray(VISUALIZER_BAR_COUNT)
        val nextPeaks32 = FloatArray(VISUALIZER_BAR_COUNT)
        for (b in 0 until VISUALIZER_BAR_COUNT) {
            val start = barBinsStart32[b]
            val end = barBinsEnd32[b]
            var peak = 0f
            for (k in start..end) {
                val mag = sqrt(real[k] * real[k] + imag[k] * imag[k])
                if (mag > peak) peak = mag
            }
            val normalized = (ln(1f + peak * 0.48f) / ln(16f)).coerceIn(0f, 1f)
            val smoothed = if (normalized >= smoothedBars32[b]) {
                smoothedBars32[b] * 0.28f + normalized * 0.72f
            } else {
                smoothedBars32[b] * 0.82f + normalized * 0.18f
            }
            smoothedBars32[b] = smoothed
            if (smoothed >= peakHold32[b]) {
                peakHold32[b] = smoothed
            } else {
                peakHold32[b] = (peakHold32[b] - 0.014f).coerceAtLeast(smoothed)
            }
            next32[b] = smoothed
            nextPeaks32[b] = peakHold32[b]
        }

        // 128-point downsampled oscilloscope waveform
        val wave = FloatArray(WAVEFORM_POINT_COUNT)
        val stride = FFT_SIZE / WAVEFORM_POINT_COUNT
        var wIdx = ringPos
        for (i in 0 until WAVEFORM_POINT_COUNT) {
            var maxAbs = 0f
            var signed = 0f
            for (s in 0 until stride) {
                val sample = ringSamples[(wIdx + s) and (FFT_SIZE - 1)]
                val a = abs(sample)
                if (a > maxAbs) {
                    maxAbs = a
                    signed = sample
                }
            }
            wave[i] = signed.coerceIn(-1f, 1f)
            wIdx = (wIdx + stride) and (FFT_SIZE - 1)
        }

        emitSequence++
        _visualizerFrame.value = VisualizerFrame(
            bars = next32,
            peaks = nextPeaks32,
            waveform = wave,
            isEnvelopeFallback = false,
            sequence = emitSequence
        )
    }

    private fun recomputeBinEdges(sr: Int) {
        fillBinEdges(sr, BAR_COUNT, barBinsStart16, barBinsEnd16)
        fillBinEdges(sr, VISUALIZER_BAR_COUNT, barBinsStart32, barBinsEnd32)
    }

    private fun fillBinEdges(sr: Int, count: Int, startArr: IntArray, endArr: IntArray) {
        val nyquistBins = FFT_SIZE / 2 - 1
        val minHz = 36f
        val maxHz = minOf(16_000f, sr * 0.48f).coerceAtLeast(minHz * 2f)
        val logMin = ln(minHz)
        val logSpan = ln(maxHz) - logMin
        for (b in 0 until count) {
            val f0 = exp(logMin + logSpan * b / count)
            val f1 = exp(logMin + logSpan * (b + 1) / count)
            val b0 = ((f0 * FFT_SIZE) / sr).toInt().coerceIn(1, nyquistBins)
            val b1 = ((f1 * FFT_SIZE) / sr).toInt().coerceIn(b0, nyquistBins)
            startArr[b] = b0
            endArr[b] = b1
        }
    }

    private fun radix2Fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = (-2.0 * PI / len).toFloat()
            val wlenRe = cos(ang.toDouble()).toFloat()
            val wlenIm = sin(ang.toDouble()).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val uIdx = i + k
                    val vIdx = uIdx + half
                    val vRe = re[vIdx] * wRe - im[vIdx] * wIm
                    val vIm = re[vIdx] * wIm + im[vIdx] * wRe
                    re[vIdx] = re[uIdx] - vRe
                    im[vIdx] = im[uIdx] - vIm
                    re[uIdx] += vRe
                    im[uIdx] += vIm
                    val nextWRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    companion object {
        const val FFT_SIZE = 512
        const val BAR_COUNT = 16
        const val VISUALIZER_BAR_COUNT = 32
        const val WAVEFORM_POINT_COUNT = 128
    }
}
