package com.danielsapps.suite1337.core.ai.stems

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

/**
 * Pure-Kotlin chunked overlapping window planner and unity-gain raised-cosine crossfade math
 * keeping peak RAM constant regardless of audio track duration.
 */
object StemOverlapWindowMath {
    const val DEFAULT_SAMPLE_RATE = 44_100
    const val DEFAULT_CHUNK_SAMPLES = 44_100 * 6 // ~6 s window for constant low heap
    const val DEFAULT_OVERLAP_FRACTION = 0.25f

    fun planChunks(
        totalSamples: Int,
        chunkSamples: Int = DEFAULT_CHUNK_SAMPLES,
        overlapFraction: Float = DEFAULT_OVERLAP_FRACTION
    ): List<StemChunkWindow> {
        if (totalSamples <= 0) return emptyList()
        val safeChunk = chunkSamples.coerceAtLeast(1024)
        val safeOverlap = ((safeChunk * overlapFraction.coerceIn(0.05f, 0.45f)).toInt())
            .coerceIn(128, safeChunk / 2)
        val hop = (safeChunk - safeOverlap).coerceAtLeast(1)

        if (totalSamples <= safeChunk) {
            return listOf(
                StemChunkWindow(
                    chunkIndex = 0,
                    startSample = 0,
                    validSamples = totalSamples,
                    paddedSamples = safeChunk,
                    fadeInSamples = 0,
                    fadeOutSamples = 0
                )
            )
        }

        val windows = ArrayList<StemChunkWindow>()
        var start = 0
        var index = 0
        while (start < totalSamples) {
            val valid = min(safeChunk, totalSamples - start)
            val isFirst = start == 0
            val isLast = (start + valid) >= totalSamples
            windows += StemChunkWindow(
                chunkIndex = index,
                startSample = start,
                validSamples = valid,
                paddedSamples = safeChunk,
                fadeInSamples = if (isFirst) 0 else min(safeOverlap, valid),
                fadeOutSamples = if (isLast) 0 else min(safeOverlap, valid)
            )
            if (isLast) break
            start += hop
            index++
        }
        return windows
    }

    /**
     * Computes raised-cosine (`0.5 * (1 - cos(pi * t))`) fade weights so overlapping adjacent
     * windows sum exactly to `1.0f` across every interior sample.
     */
    fun buildWindowWeights(window: StemChunkWindow): FloatArray {
        val weights = FloatArray(window.validSamples) { 1f }
        val fin = window.fadeInSamples.coerceIn(0, window.validSamples)
        for (i in 0 until fin) {
            val t = i.toDouble() / fin.toDouble()
            weights[i] = (0.5 * (1.0 - cos(PI * t))).toFloat()
        }
        val fout = window.fadeOutSamples.coerceIn(0, window.validSamples)
        val outStart = window.validSamples - fout
        for (i in 0 until fout) {
            val t = i.toDouble() / fout.toDouble()
            weights[outStart + i] *= (0.5 * (1.0 + cos(PI * t))).toFloat()
        }
        return weights
    }

    /**
     * Reference overlap-add helper used to verify unity-gain reconstruction across chunk borders
     * in JVM unit tests.
     */
    fun overlapAddConstantRam(
        totalSamples: Int,
        windows: List<StemChunkWindow>,
        chunkTransform: (StemChunkWindow) -> FloatArray
    ): FloatArray {
        val out = FloatArray(totalSamples.coerceAtLeast(0))
        val norm = FloatArray(totalSamples.coerceAtLeast(0))
        for (w in windows) {
            val processed = chunkTransform(w)
            val weights = buildWindowWeights(w)
            val count = min(w.validSamples, min(processed.size, totalSamples - w.startSample))
            for (i in 0 until count) {
                val dst = w.startSample + i
                out[dst] += processed[i] * weights[i]
                norm[dst] += weights[i]
            }
        }
        for (i in out.indices) {
            if (norm[i] > 1e-6f) out[i] /= norm[i]
        }
        return out
    }
}
