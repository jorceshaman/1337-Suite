package com.danielsapps.suite1337.core.media.dsp

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Zero-idle-RAM, allocation-free Media3 [BaseAudioProcessor] providing:
 * - L/R channel balance (`-100%` full left .. `0%` center .. `+100%` full right)
 * - Mono downmix (`(L + R) * 0.5`)
 * - Software linear preamp/ReplayGain & smooth pause/resume fade gain multiplier
 * - Smooth soft-knee anti-clipping limiter (`tanh` knee above `0.85` asymptotically capped at `0.995`)
 * - Optional `-58 dBFS`-gated PCM Soft-AGC fallback (`softAgcEnabled`) when hardware `DynamicsProcessing`
 *   is unavailable on an OEM HAL
 * - Lazy circular PCM audio delay line (`audioDelayMs` in `0..2000`; buffer freed immediately at `0 ms`)
 */
@OptIn(UnstableApi::class)
class ChannelBalanceAndGainAudioProcessor : BaseAudioProcessor() {

    @Volatile
    var channelBalancePercent: Float = 0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(-100f, 100f) else 0f
        }

    @Volatile
    var monoDownmix: Boolean = false

    @Volatile
    var linearGain: Float = 1.0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(0f, 8f) else 1f
        }

    @Volatile
    var fadeMultiplier: Float = 1.0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(0f, 1f) else 1f
        }

    @Volatile
    var softLimiterEnabled: Boolean = true

    @Volatile
    var softAgcEnabled: Boolean = false
        set(value) {
            field = value
            if (!value) softAgcEnvelope = 1.0f
        }

    @Volatile
    var softAgcStrength: Float = 0.7f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(0f, 1f) else 0.7f
        }

    @Volatile
    var softAgcVoiceLift: Boolean = true

    @Volatile
    var audioDelayMs: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, MAX_AUDIO_DELAY_MS)
            if (field != clamped) {
                field = clamped
                if (clamped == 0) {
                    delayShortBuf = null
                    delayFloatBuf = null
                    delayCursor = 0
                }
            }
        }

    private var softAgcEnvelope: Float = 1.0f
    private var delayShortBuf: ShortArray? = null
    private var delayFloatBuf: FloatArray? = null
    private var delayCursor: Int = 0

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val supportedEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supportedEncoding || inputAudioFormat.channelCount < 1) {
            return AudioFormat.NOT_SET
        }
        delayShortBuf = null
        delayFloatBuf = null
        delayCursor = 0
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val balance = channelBalancePercent
        val mono = monoDownmix
        val effectiveGain = linearGain * fadeMultiplier
        val agcOn = softAgcEnabled
        val delayMs = audioDelayMs
        val limiter = softLimiterEnabled || agcOn
        val isNeutral = balance == 0f &&
            !mono &&
            !agcOn &&
            delayMs == 0 &&
            abs(effectiveGain - 1f) < 1e-4f &&
            !limiter

        val output = replaceOutputBuffer(remaining)
        if (isNeutral) {
            output.put(inputBuffer)
            output.flip()
            return
        }

        val order = inputBuffer.order()
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        output.order(ByteOrder.LITTLE_ENDIAN)

        val (leftGain, rightGain) = computeChannelGains(balance)
        val channels = inputAudioFormat.channelCount
        val agcGain = if (agcOn) updateSoftAgcGain(inputBuffer, channels, inputAudioFormat.encoding) else 1.0f
        val totalGain = effectiveGain * agcGain

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(
                input = inputBuffer,
                output = output,
                channels = channels,
                leftGain = leftGain * totalGain,
                rightGain = rightGain * totalGain,
                mono = mono,
                limiter = limiter,
                delayMs = delayMs
            )
            C.ENCODING_PCM_FLOAT -> processPcmFloat(
                input = inputBuffer,
                output = output,
                channels = channels,
                leftGain = leftGain * totalGain,
                rightGain = rightGain * totalGain,
                mono = mono,
                limiter = limiter,
                delayMs = delayMs
            )
            else -> output.put(inputBuffer)
        }

        inputBuffer.order(order)
        output.flip()
    }

    private fun updateSoftAgcGain(input: ByteBuffer, channels: Int, encoding: Int): Float {
        val start = input.position()
        val end = input.limit()
        var sumSq = 0.0
        var count = 0
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                var pos = start
                while (pos + 1 < end) {
                    val s = input.getShort(pos).toDouble() / 32768.0
                    sumSq += s * s
                    count++
                    pos += 2
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                var pos = start
                while (pos + 3 < end) {
                    val s = input.getFloat(pos).toDouble()
                    if (s.isFinite()) {
                        sumSq += s * s
                        count++
                    }
                    pos += 4
                }
            }
        }
        val rms = if (count > 0) sqrt(sumSq / count).toFloat() else 0f
        val targetGain = if (rms <= NOISE_GATE_LINEAR) {
            // Inside -58 dBFS gate: gently return toward unity so quiet pauses never pump hiss.
            1.0f
        } else {
            val maxBoost = 1.0f + 1.8f * softAgcStrength + (if (softAgcVoiceLift) 0.35f else 0f)
            val raw = TARGET_RMS_LINEAR / rms
            raw.coerceIn(MIN_AGC_ATTENUATION, maxBoost)
        }
        val coeff = if (targetGain < softAgcEnvelope) 0.25f else 0.06f
        softAgcEnvelope = (softAgcEnvelope + (targetGain - softAgcEnvelope) * coeff)
            .coerceIn(MIN_AGC_ATTENUATION, 3.5f)
        return softAgcEnvelope
    }

    private fun ensureShortDelayBuf(channels: Int, delayMs: Int): ShortArray? {
        if (delayMs <= 0) {
            delayShortBuf = null
            delayCursor = 0
            return null
        }
        val targetLen = (((inputAudioFormat.sampleRate.toLong() * channels * delayMs) / 1000L)
            .toInt()).coerceAtLeast(channels)
        val existing = delayShortBuf
        if (existing != null && existing.size == targetLen) return existing
        delayCursor = 0
        return ShortArray(targetLen).also { delayShortBuf = it }
    }

    private fun ensureFloatDelayBuf(channels: Int, delayMs: Int): FloatArray? {
        if (delayMs <= 0) {
            delayFloatBuf = null
            delayCursor = 0
            return null
        }
        val targetLen = (((inputAudioFormat.sampleRate.toLong() * channels * delayMs) / 1000L)
            .toInt()).coerceAtLeast(channels)
        val existing = delayFloatBuf
        if (existing != null && existing.size == targetLen) return existing
        delayCursor = 0
        return FloatArray(targetLen).also { delayFloatBuf = it }
    }

    private fun processPcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        leftGain: Float,
        rightGain: Float,
        mono: Boolean,
        limiter: Boolean,
        delayMs: Int
    ) {
        val dBuf = ensureShortDelayBuf(channels, delayMs)
        val frameBytes = channels * 2
        while (input.remaining() >= frameBytes) {
            if (channels == 2) {
                val lIn = input.getShort().toFloat() / 32768f
                val rIn = input.getShort().toFloat() / 32768f
                val lBase = if (mono) (lIn + rIn) * 0.5f else lIn
                val rBase = if (mono) (lIn + rIn) * 0.5f else rIn
                var lS = (shapeSample(lBase * leftGain, limiter) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                var rS = (shapeSample(rBase * rightGain, limiter) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                if (dBuf != null) {
                    val idx0 = delayCursor
                    val outL = dBuf[idx0]
                    dBuf[idx0] = lS
                    val idx1 = (idx0 + 1) % dBuf.size
                    val outR = dBuf[idx1]
                    dBuf[idx1] = rS
                    delayCursor = (idx1 + 1) % dBuf.size
                    lS = outL
                    rS = outR
                }
                output.putShort(lS)
                output.putShort(rS)
            } else {
                var avg = 0f
                if (mono && channels > 1) {
                    val basePos = input.position()
                    for (c in 0 until channels) avg += input.getShort(basePos + c * 2).toFloat() / 32768f
                    avg /= channels
                    input.position(basePos + frameBytes)
                    val out = shapeSample(avg * ((leftGain + rightGain) * 0.5f), limiter)
                    val s = (out * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    for (c in 0 until channels) {
                        var outS = s
                        if (dBuf != null) {
                            outS = dBuf[delayCursor]
                            dBuf[delayCursor] = s
                            delayCursor = (delayCursor + 1) % dBuf.size
                        }
                        output.putShort(outS)
                    }
                } else {
                    val gain = (leftGain + rightGain) * 0.5f
                    for (c in 0 until channels) {
                        val s = input.getShort().toFloat() / 32768f
                        val g = if (c == 0) leftGain else if (c == 1) rightGain else gain
                        var outS = (shapeSample(s * g, limiter) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                        if (dBuf != null) {
                            val delayed = dBuf[delayCursor]
                            dBuf[delayCursor] = outS
                            delayCursor = (delayCursor + 1) % dBuf.size
                            outS = delayed
                        }
                        output.putShort(outS)
                    }
                }
            }
        }
    }

    private fun processPcmFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        leftGain: Float,
        rightGain: Float,
        mono: Boolean,
        limiter: Boolean,
        delayMs: Int
    ) {
        val dBuf = ensureFloatDelayBuf(channels, delayMs)
        val frameBytes = channels * 4
        while (input.remaining() >= frameBytes) {
            if (channels == 2) {
                val lIn = input.getFloat()
                val rIn = input.getFloat()
                val lBase = if (mono) (lIn + rIn) * 0.5f else lIn
                val rBase = if (mono) (lIn + rIn) * 0.5f else rIn
                var lOut = shapeSample(lBase * leftGain, limiter)
                var rOut = shapeSample(rBase * rightGain, limiter)
                if (dBuf != null) {
                    val idx0 = delayCursor
                    val outL = dBuf[idx0]
                    dBuf[idx0] = lOut
                    val idx1 = (idx0 + 1) % dBuf.size
                    val outR = dBuf[idx1]
                    dBuf[idx1] = rOut
                    delayCursor = (idx1 + 1) % dBuf.size
                    lOut = outL
                    rOut = outR
                }
                output.putFloat(lOut)
                output.putFloat(rOut)
            } else {
                val avgGain = (leftGain + rightGain) * 0.5f
                if (mono && channels > 1) {
                    val basePos = input.position()
                    var sum = 0f
                    for (c in 0 until channels) sum += input.getFloat(basePos + c * 4)
                    input.position(basePos + frameBytes)
                    val out = shapeSample((sum / channels) * avgGain, limiter)
                    for (c in 0 until channels) {
                        var outF = out
                        if (dBuf != null) {
                            outF = dBuf[delayCursor]
                            dBuf[delayCursor] = out
                            delayCursor = (delayCursor + 1) % dBuf.size
                        }
                        output.putFloat(outF)
                    }
                } else {
                    for (c in 0 until channels) {
                        val g = if (c == 0) leftGain else if (c == 1) rightGain else avgGain
                        var outF = shapeSample(input.getFloat() * g, limiter)
                        if (dBuf != null) {
                            val delayed = dBuf[delayCursor]
                            dBuf[delayCursor] = outF
                            delayCursor = (delayCursor + 1) % dBuf.size
                            outF = delayed
                        }
                        output.putFloat(outF)
                    }
                }
            }
        }
    }

    private fun shapeSample(sample: Float, limiter: Boolean): Float =
        if (limiter) applySoftKneeLimiter(sample) else sample.coerceIn(-1f, 1f)

    override fun onFlush() {
        super.onFlush()
        softAgcEnvelope = 1.0f
        delayShortBuf?.fill(0)
        delayFloatBuf?.fill(0f)
        delayCursor = 0
    }

    override fun onReset() {
        super.onReset()
        fadeMultiplier = 1.0f
        softAgcEnvelope = 1.0f
        delayShortBuf = null
        delayFloatBuf = null
        delayCursor = 0
    }

    companion object {
        const val DEFAULT_KNEE_START = 0.85f
        const val DEFAULT_CEILING = 0.995f
        const val MAX_AUDIO_DELAY_MS = 2000
        private const val NOISE_GATE_LINEAR = 0.001259f // -58 dBFS
        private const val TARGET_RMS_LINEAR = 0.18f     // ~-15 dBFS
        private const val MIN_AGC_ATTENUATION = 0.35f

        /** `-100f` -> `(1f, 0f)`, `0f` -> `(1f, 1f)`, `+100f` -> `(0f, 1f)`. */
        fun computeChannelGains(balancePercent: Float): Pair<Float, Float> {
            val b = if (balancePercent.isFinite()) balancePercent.coerceIn(-100f, 100f) else 0f
            val left = if (b > 0f) (1f - b / 100f) else 1f
            val right = if (b < 0f) (1f + b / 100f) else 1f
            return left to right
        }

        /** Soft-knee limiter preserving linearity up to [kneeStart] and capping below [ceiling] via tanh. */
        fun applySoftKneeLimiter(
            sample: Float,
            kneeStart: Float = DEFAULT_KNEE_START,
            ceiling: Float = DEFAULT_CEILING
        ): Float {
            if (!sample.isFinite()) return 0f
            val absX = abs(sample)
            if (absX <= kneeStart) return sample
            val headroom = (ceiling - kneeStart).coerceAtLeast(1e-4f)
            val compressed = kneeStart + headroom * tanh(((absX - kneeStart) / headroom).toDouble()).toFloat()
            return if (sample >= 0f) compressed else -compressed
        }
    }
}
