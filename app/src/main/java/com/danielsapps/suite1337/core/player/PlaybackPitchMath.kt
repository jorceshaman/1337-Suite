package com.danielsapps.suite1337.core.player

import kotlin.math.pow

/**
 * Pure-JVM pitch math for decoupled `±12 st` semitone shifting and `432 Hz` (`-0.31766654 st`)
 * concert tuning inside `HybridMediaPlayer` via Media3 `PlaybackParameters(speed, pitch)`.
 */
object PlaybackPitchMath {
    const val A432_SEMITONE_OFFSET: Float = -0.31766654f // 12 * log2(432 / 440)
    const val MIN_SEMITONES: Float = -12f
    const val MAX_SEMITONES: Float = 12f

    fun effectiveSemitones(semitones: Float, tune432Hz: Boolean): Float {
        val base = semitones.coerceIn(MIN_SEMITONES, MAX_SEMITONES)
        return (base + if (tune432Hz) A432_SEMITONE_OFFSET else 0f).coerceIn(-12.5f, 12.5f)
    }

    fun semitonesToPitchRatio(semitones: Float): Float =
        2.0.pow(semitones.toDouble() / 12.0).toFloat().coerceIn(0.45f, 2.1f)

    fun effectivePitchRatio(semitones: Float, tune432Hz: Boolean): Float =
        semitonesToPitchRatio(effectiveSemitones(semitones, tune432Hz))
}
