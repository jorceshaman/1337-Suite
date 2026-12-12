package com.danielsapps.suite1337.core.media.dsp

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.tanh

/**
 * Zero-idle-RAM, allocation-free Media3 [BaseAudioProcessor] providing:
 * - L/R channel balance (`-100%` full left .. `0%` center .. `+100%` full right)
 * - Mono downmix (`(L + R) * 0.5`)
 * - Software linear preamp/ReplayGain & smooth pause/resume fade gain multiplier
 * - Smooth soft-knee anti-clipping limiter (`tanh` knee above `0.85` asymptotically capped at `0.995`)
 *
 * When all controls are neutral (`balance == 0`, `!mono`, `gain == 1`, `!softLimiter`), buffers pass
 * straight through via fast `ByteBuffer.put` copy.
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

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val supportedEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supportedEncoding || inputAudioFormat.channelCount < 1) {
            return AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val balance = channelBalancePercent
        val mono = monoDownmix
        val effectiveGain = linearGain * fadeMultiplier
        val limiter = softLimiterEnabled
        val isNeutral = balance == 0f && !mono && abs(effectiveGain - 1f) < 1e-4f && !limiter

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

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(
                input = inputBuffer,
                output = output,
                channels = channels,
                leftGain = leftGain * effectiveGain,
                rightGain = rightGain * effectiveGain,
                mono = mono,
                limiter = limiter
            )
            C.ENCODING_PCM_FLOAT -> processPcmFloat(
                input = inputBuffer,
                output = output,
                channels = channels,
                leftGain = leftGain * effectiveGain,
                rightGain = rightGain * effectiveGain,
                mono = mono,
                limiter = limiter
            )
            else -> output.put(inputBuffer)
        }

        inputBuffer.order(order)
        output.flip()
    }

    private fun processPcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        channels: Int,
        leftGain: Float,
        rightGain: Float,
        mono: Boolean,
        limiter: Boolean
    ) {
        val frameBytes = channels * 2
        while (input.remaining() >= frameBytes) {
            if (channels == 2) {
                val lIn = input.getShort().toFloat() / 32768f
                val rIn = input.getShort().toFloat() / 32768f
                val lBase = if (mono) (lIn + rIn) * 0.5f else lIn
                val rBase = if (mono) (lIn + rIn) * 0.5f else rIn
                val lOut = shapeSample(lBase * leftGain, limiter)
                val rOut = shapeSample(rBase * rightGain, limiter)
                output.putShort((lOut * 32767f).toInt().coerceIn(-32768, 32767).toShort())
                output.putShort((rOut * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            } else {
                var avg = 0f
                if (mono && channels > 1) {
                    val basePos = input.position()
                    for (c in 0 until channels) {
                        avg += input.getShort(basePos + c * 2).toFloat() / 32768f
                    }
                    avg /= channels
                    input.position(basePos + frameBytes)
                    val out = shapeSample(avg * ((leftGain + rightGain) * 0.5f), limiter)
                    val s = (out * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    for (c in 0 until channels) output.putShort(s)
                } else {
                    val gain = (leftGain + rightGain) * 0.5f
                    for (c in 0 until channels) {
                        val s = input.getShort().toFloat() / 32768f
                        val g = if (c == 0) leftGain else if (c == 1) rightGain else gain
                        val out = shapeSample(s * g, limiter)
                        output.putShort((out * 32767f).toInt().coerceIn(-32768, 32767).toShort())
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
        limiter: Boolean
    ) {
        val frameBytes = channels * 4
        while (input.remaining() >= frameBytes) {
            if (channels == 2) {
                val lIn = input.getFloat()
                val rIn = input.getFloat()
                val lBase = if (mono) (lIn + rIn) * 0.5f else lIn
                val rBase = if (mono) (lIn + rIn) * 0.5f else rIn
                output.putFloat(shapeSample(lBase * leftGain, limiter))
                output.putFloat(shapeSample(rBase * rightGain, limiter))
            } else {
                val avgGain = (leftGain + rightGain) * 0.5f
                if (mono && channels > 1) {
                    val basePos = input.position()
                    var sum = 0f
                    for (c in 0 until channels) sum += input.getFloat(basePos + c * 4)
                    input.position(basePos + frameBytes)
                    val out = shapeSample((sum / channels) * avgGain, limiter)
                    for (c in 0 until channels) output.putFloat(out)
                } else {
                    for (c in 0 until channels) {
                        val g = if (c == 0) leftGain else if (c == 1) rightGain else avgGain
                        output.putFloat(shapeSample(input.getFloat() * g, limiter))
                    }
                }
            }
        }
    }

    private fun shapeSample(sample: Float, limiter: Boolean): Float =
        if (limiter) applySoftKneeLimiter(sample) else sample.coerceIn(-1f, 1f)

    override fun onReset() {
        super.onReset()
        fadeMultiplier = 1.0f
    }

    companion object {
        const val DEFAULT_KNEE_START = 0.85f
        const val DEFAULT_CEILING = 0.995f

        /**
         * `-100f` -> `(1f, 0f)`, `0f` -> `(1f, 1f)`, `+100f` -> `(0f, 1f)`.
         */
        fun computeChannelGains(balancePercent: Float): Pair<Float, Float> {
            val b = if (balancePercent.isFinite()) balancePercent.coerceIn(-100f, 100f) else 0f
            val left = if (b > 0f) (1f - b / 100f) else 1f
            val right = if (b < 0f) (1f + b / 100f) else 1f
            return left to right
        }

        /**
         * Soft-knee limiter preserving linearity up to [kneeStart] and smoothly compressing
         * higher peaks asymptotically below [ceiling] via hyperbolic tangent.
         */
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
