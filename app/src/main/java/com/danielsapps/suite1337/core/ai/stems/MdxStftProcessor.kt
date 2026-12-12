package com.danielsapps.suite1337.core.ai.stems

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-Kotlin stereo STFT & inverse STFT helper converting `[2, numSamples]` planar audio
 * into `[1, 4, dimF, dimT]` real/imag channels expected by `UVR MDX-Net` ONNX models.
 */
object MdxStftProcessor {
    const val DEFAULT_N_FFT = 6144
    const val DEFAULT_HOP = 1024

    fun computePlanarSpectrogram(
        left: FloatArray,
        right: FloatArray,
        nFft: Int = 2048,
        hop: Int = 512,
        dimF: Int = nFft / 2
    ): Pair<FloatArray, Int> {
        val numSamples = min(left.size, right.size)
        val dimT = ((numSamples + hop - 1) / hop).coerceAtLeast(1)
        val window = FloatArray(nFft) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / nFft))).toFloat() }
        val spec = FloatArray(4 * dimF * dimT)
        val re = DoubleArray(nFft)
        val im = DoubleArray(nFft)

        for (t in 0 until dimT) {
            val base = t * hop - nFft / 2
            for (ch in 0..1) {
                val src = if (ch == 0) left else right
                for (i in 0 until nFft) {
                    val idx = base + i
                    re[i] = if (idx in src.indices) (src[idx] * window[i]).toDouble() else 0.0
                    im[i] = 0.0
                }
                fftRadix2(re, im, inverse = false)
                val rePlane = (ch * 2) * dimF * dimT
                val imPlane = (ch * 2 + 1) * dimF * dimT
                val limit = min(dimF, nFft / 2)
                for (f in 0 until limit) {
                    spec[rePlane + f * dimT + t] = re[f].toFloat()
                    spec[imPlane + f * dimT + t] = im[f].toFloat()
                }
            }
        }
        return spec to dimT
    }

    fun invertPlanarSpectrogram(
        spec: FloatArray,
        dimF: Int,
        dimT: Int,
        outputLength: Int,
        nFft: Int = 2048,
        hop: Int = 512
    ): Pair<FloatArray, FloatArray> {
        val window = FloatArray(nFft) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / nFft))).toFloat() }
        val left = FloatArray(outputLength)
        val right = FloatArray(outputLength)
        val norm = FloatArray(outputLength)
        val re = DoubleArray(nFft)
        val im = DoubleArray(nFft)

        for (t in 0 until dimT) {
            val base = t * hop - nFft / 2
            for (ch in 0..1) {
                re.fill(0.0)
                im.fill(0.0)
                val rePlane = (ch * 2) * dimF * dimT
                val imPlane = (ch * 2 + 1) * dimF * dimT
                val limit = min(dimF, nFft / 2)
                for (f in 0 until limit) {
                    val r = spec[rePlane + f * dimT + t].toDouble()
                    val ii = spec[imPlane + f * dimT + t].toDouble()
                    re[f] = r
                    im[f] = ii
                    if (f > 0 && f < nFft / 2) {
                        re[nFft - f] = r
                        im[nFft - f] = -ii
                    }
                }
                fftRadix2(re, im, inverse = true)
                val dst = if (ch == 0) left else right
                for (i in 0 until nFft) {
                    val idx = base + i
                    if (idx in dst.indices) {
                        val w = window[i]
                        dst[idx] += re[i].toFloat() * w
                        if (ch == 0) norm[idx] += w * w
                    }
                }
            }
        }
        for (i in 0 until outputLength) {
            val div = norm[i].coerceAtLeast(1e-5f)
            left[i] = (left[i] / div).coerceIn(-1f, 1f)
            right[i] = (right[i] / div).coerceIn(-1f, 1f)
        }
        return left to right
    }

    private fun fftRadix2(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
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
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        val sign = if (inverse) 2.0 else -2.0
        var len = 2
        while (len <= n) {
            val ang = sign * PI / len
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1.0 / n
            for (i in 0 until n) {
                re[i] *= invN
                im[i] *= invN
            }
        }
    }
}
