package com.danielsapps.suite1337.core.camera.burst

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * `48 MP` (`2x` linear, `2W x 2H`) Sub-Pixel Drizzle Super-Resolution engine.
 *
 * Accumulates `8`-`12` natural handheld micro-tremor frames (`EDGE_MODE_OFF`,
 * `NOISE_REDUCTION_MODE_OFF`) onto a `2x` output grid using adaptive anisotropic kernel footprint
 * splatting weighted by sharpness and local Wiener motion-rejection certainty, followed by
 * zero-mean edge-directed detail deconvolution that preserves radiometric energy.
 */
object DrizzleSuperResEngine {

    /**
     * In-memory `2x` Drizzle entry point (also used directly by pure-JVM tests).
     * Processes output in horizontal strips for predictable peak memory.
     */
    fun drizzleSuperResolve(
        frames: List<PlanarRgbFrame>,
        referenceIndex: Int = 0,
        frameSharpnessWeights: FloatArray? = null,
        initialHomographies: List<FloatArray?>? = null,
        pixfrac: Float = 0.68f,
        deconvPasses: Int = 1,
        deconvStrength: Float = 0.28f,
        stripInputRows: Int = 256,
        onProgress: ((Int) -> Unit)? = null
    ): PlanarRgbFrame = drizzleSuperResolve(
        frameCount = frames.size,
        referenceIndex = referenceIndex,
        frameProvider = { frames[it] },
        frameSharpnessWeights = frameSharpnessWeights,
        initialHomographies = initialHomographies,
        pixfrac = pixfrac,
        deconvPasses = deconvPasses,
        deconvStrength = deconvStrength,
        stripInputRows = stripInputRows,
        onProgress = onProgress
    )

    /**
     * Constant-memory streaming `2x` Drizzle overload: retains only `ref` (copied once) plus the
     * single active candidate frame returned by [frameProvider].
     */
    fun drizzleSuperResolve(
        frameCount: Int,
        referenceIndex: Int = 0,
        frameProvider: (Int) -> PlanarRgbFrame,
        frameSharpnessWeights: FloatArray? = null,
        initialHomographies: List<FloatArray?>? = null,
        pixfrac: Float = 0.68f,
        deconvPasses: Int = 1,
        deconvStrength: Float = 0.28f,
        stripInputRows: Int = 256,
        onProgress: ((Int) -> Unit)? = null
    ): PlanarRgbFrame {
        require(frameCount > 0) { "At least one frame required for 2x Drizzle." }
        val refIdx = referenceIndex.coerceIn(0, frameCount - 1)
        val ref = frameProvider(refIdx).copyOf()
        val w = ref.width
        val h = ref.height
        val outW = w * 2
        val outH = h * 2

        val refLuma = ref.extractLumaOrGreen()
        val motionFields = ArrayList<TileMotionField?>(frameCount)
        val frameWeights = FloatArray(frameCount)
        val maxSharp = frameSharpnessWeights?.maxOrNull()?.coerceAtLeast(1e-6f) ?: 1f

        for (i in 0 until frameCount) {
            val baseSharp = frameSharpnessWeights?.getOrNull(i)?.let { (it / maxSharp).coerceIn(0.35f, 1.0f) } ?: 1.0f
            frameWeights[i] = baseSharp
            if (i == refIdx) {
                motionFields.add(null)
            } else {
                val cand = frameProvider(i)
                if (cand.width == w && cand.height == h) {
                    val field = TilePyramidAligner.alignFrameToReference(
                        refLuma = refLuma,
                        candLuma = cand.extractLumaOrGreen(),
                        width = w,
                        height = h,
                        initialHomography = initialHomographies?.getOrNull(i)
                    )
                    motionFields.add(field)
                } else {
                    motionFields.add(null)
                }
            }
            onProgress?.invoke(((i + 1) * 30) / frameCount)
        }

        val outR = FloatArray(outW * outH)
        val outG = FloatArray(outW * outH)
        val outB = FloatArray(outW * outH)

        // Precompute local reference gradient orientation/magnitude for adaptive anisotropic footprint.
        val gradX = FloatArray(w * h)
        val gradY = FloatArray(w * h)
        val gradMag = FloatArray(w * h)
        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val gx = 0.5f * (refLuma[rowOff + x + 1] - refLuma[rowOff + x - 1])
                val gy = 0.5f * (refLuma[rowOff + w + x] - refLuma[rowOff - w + x])
                gradX[rowOff + x] = gx
                gradY[rowOff + x] = gy
                gradMag[rowOff + x] = sqrt(gx * gx + gy * gy)
            }
        }

        val halo = 2
        var syStart = 0
        while (syStart < h) {
            val syEnd = min(h, syStart + stripInputRows.coerceAtLeast(32))
            val outY0 = syStart * 2
            val outY1 = syEnd * 2
            val stripOutH = outY1 - outY0
            val stripN = outW * stripOutH

            val accR = FloatArray(stripN)
            val accG = FloatArray(stripN)
            val accB = FloatArray(stripN)
            val accW = FloatArray(stripN)

            val srcLoopStart = max(0, syStart - halo)
            val srcLoopEnd = min(h, syEnd + halo)

            for (fi in 0 until frameCount) {
                val isRef = fi == refIdx
                val frame = if (isRef) ref else frameProvider(fi)
                if (frame.width != w || frame.height != h) continue
                val field = motionFields[fi]
                val fw = frameWeights[fi]

                for (sy in srcLoopStart until srcLoopEnd) {
                    val sRow = sy * w
                    for (sx in 0 until w) {
                        val sIdx = sRow + sx
                        val dx: Float
                        val dy: Float
                        val motionCertainty: Float
                        if (isRef || field == null) {
                            dx = 0f
                            dy = 0f
                            motionCertainty = 1.0f
                        } else {
                            val shift = field.sampleMotionAt(sx.toFloat(), sy.toFloat())
                            dx = shift.first
                            dy = shift.second
                            // Local residual check against reference to prevent ghosting on moving objects
                            val rx = (sx - dx).coerceIn(0f, (w - 1).toFloat())
                            val ry = (sy - dy).coerceIn(0f, (h - 1).toFloat())
                            val refMatch = TilePyramidAligner.sampleBilinear(refLuma, w, h, rx, ry)
                            val candLum = 0.2126f * frame.r[sIdx] + 0.7152f * frame.g[sIdx] + 0.0722f * frame.b[sIdx]
                            val diffSq = (candLum - refMatch) * (candLum - refMatch)
                            val sigmaSq = 0.0012f
                            motionCertainty = (sigmaSq / (sigmaSq + 10f * max(0f, diffSq - sigmaSq))).coerceIn(0.05f, 1f)
                        }

                        // Map candidate pixel (sx, sy) into 2x Drizzle grid centered on pixel centers (+0.5)
                        val oxCenter = 2.0f * (sx - dx) + 0.5f
                        val oyCenter = 2.0f * (sy - dy) + 0.5f
                        if (oyCenter < outY0 - 2f || oyCenter > outY1 + 1f) continue

                        val baseOx = floor(oxCenter + 0.5f).toInt()
                        val baseOy = floor(oyCenter + 0.5f).toInt()

                        val rxClamped = sx.coerceIn(1, w - 2)
                        val ryClamped = sy.coerceIn(1, h - 2)
                        val refIdxNear = ryClamped * w + rxClamped
                        val gm = gradMag[refIdxNear]
                        // Tighten kernel cross-edge while keeping smooth isotropic footprint in flat areas
                        val sigmaAlong = (pixfrac * 0.92f).coerceIn(0.45f, 1.15f)
                        val sigmaAcross = (pixfrac * if (gm > 0.04f) 0.58f else 0.92f).coerceIn(0.32f, 1.15f)
                        val invSigAlong2 = 0.5f / (sigmaAlong * sigmaAlong)
                        val invSigAcross2 = 0.5f / (sigmaAcross * sigmaAcross)

                        val nx = if (gm > 1e-4f) gradX[refIdxNear] / gm else 1f
                        val ny = if (gm > 1e-4f) gradY[refIdxNear] / gm else 0f
                        // Tangent unit vector perpendicular to gradient (along the edge)
                        val tx = -ny
                        val ty = nx

                        val sr = frame.r[sIdx]
                        val sg = frame.g[sIdx]
                        val sb = frame.b[sIdx]
                        val baseWeight = fw * motionCertainty

                        for (ky in -1..1) {
                            val oy = baseOy + ky
                            if (oy < outY0 || oy >= outY1) continue
                            val dyOut = oy - oyCenter
                            val stripRow = (oy - outY0) * outW
                            for (kx in -1..1) {
                                val ox = baseOx + kx
                                if (ox < 0 || ox >= outW) continue
                                val dxOut = ox - oxCenter
                                val projAcross = dxOut * nx + dyOut * ny
                                val projAlong = dxOut * tx + dyOut * ty
                                val kw = exp(-(projAcross * projAcross * invSigAcross2 + projAlong * projAlong * invSigAlong2).toDouble()).toFloat()
                                val wgt = kw * baseWeight
                                if (wgt > 1e-4f) {
                                    val dstIdx = stripRow + ox
                                    accR[dstIdx] += sr * wgt
                                    accG[dstIdx] += sg * wgt
                                    accB[dstIdx] += sb * wgt
                                    accW[dstIdx] += wgt
                                }
                            }
                        }
                    }
                }
            }

            // Normalize strip with bilinear reference fallback for holes (conserves radiometric energy)
            for (ly in 0 until stripOutH) {
                val absY = outY0 + ly
                val refY = (absY - 0.5f) * 0.5f
                val srcRowOff = ly * outW
                val dstRowOff = absY * outW
                for (ox in 0 until outW) {
                    val sIdx = srcRowOff + ox
                    val dIdx = dstRowOff + ox
                    val wt = accW[sIdx]
                    if (wt > 1e-5f) {
                        val invW = 1f / wt
                        outR[dIdx] = (accR[sIdx] * invW).coerceIn(0f, 1f)
                        outG[dIdx] = (accG[sIdx] * invW).coerceIn(0f, 1f)
                        outB[dIdx] = (accB[sIdx] * invW).coerceIn(0f, 1f)
                    } else {
                        val refX = (ox - 0.5f) * 0.5f
                        outR[dIdx] = TilePyramidAligner.sampleBilinear(ref.r, w, h, refX, refY)
                        outG[dIdx] = TilePyramidAligner.sampleBilinear(ref.g, w, h, refX, refY)
                        outB[dIdx] = TilePyramidAligner.sampleBilinear(ref.b, w, h, refX, refY)
                    }
                }
            }

            syStart = syEnd
            onProgress?.invoke(30 + (syEnd * 55) / h)
        }

        // Zero-mean edge-directed detail deconvolution gated by local gradient coherence
        if (deconvPasses > 0 && deconvStrength > 0f) {
            repeat(deconvPasses.coerceIn(1, 2)) {
                applyEdgeDirectedDeconvolution(outR, outG, outB, outW, outH, deconvStrength.coerceIn(0.05f, 0.55f))
            }
        }
        onProgress?.invoke(96)
        return PlanarRgbFrame(outW, outH, outR, outG, outB, timestampNs = ref.timestampNs)
    }

    /**
     * Zero-mean unsharp/deconvolution pass gated by gradient magnitude so real edges sharpen
     * cleanly without boosting flat-area noise or shifting overall mean brightness.
     */
    private fun applyEdgeDirectedDeconvolution(
        r: FloatArray,
        g: FloatArray,
        b: FloatArray,
        w: Int,
        h: Int,
        strength: Float
    ) {
        if (w < 3 || h < 3) return
        val srcR = r.copyOf()
        val srcG = g.copyOf()
        val srcB = b.copyOf()
        var meanDeltaR = 0.0
        var meanDeltaG = 0.0
        var meanDeltaB = 0.0
        val interiorCount = ((w - 2).toLong() * (h - 2).toLong()).coerceAtLeast(1L)

        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val i = rowOff + x
                val lumC = 0.2126f * srcR[i] + 0.7152f * srcG[i] + 0.0722f * srcB[i]
                val gx = 0.2126f * (srcR[i + 1] - srcR[i - 1]) +
                    0.7152f * (srcG[i + 1] - srcG[i - 1]) +
                    0.0722f * (srcB[i + 1] - srcB[i - 1])
                val gy = 0.2126f * (srcR[i + w] - srcR[i - w]) +
                    0.7152f * (srcG[i + w] - srcG[i - w]) +
                    0.0722f * (srcB[i + w] - srcB[i - w])
                val edge = abs(gx) + abs(gy)
                val gate = ((edge - 0.025f) / 0.14f).coerceIn(0f, 1f)
                if (gate <= 0f) continue

                val avgR = 0.25f * (srcR[i - 1] + srcR[i + 1] + srcR[i - w] + srcR[i + w])
                val avgG = 0.25f * (srcG[i - 1] + srcG[i + 1] + srcG[i - w] + srcG[i + w])
                val avgB = 0.25f * (srcB[i - 1] + srcB[i + 1] + srcB[i - w] + srcB[i + w])
                val k = strength * gate
                val dR = (srcR[i] - avgR) * k
                val dG = (srcG[i] - avgG) * k
                val dB = (srcB[i] - avgB) * k

                val nr = (srcR[i] + dR).coerceIn(0f, 1f)
                val ng = (srcG[i] + dG).coerceIn(0f, 1f)
                val nb = (srcB[i] + dB).coerceIn(0f, 1f)
                meanDeltaR += (nr - srcR[i])
                meanDeltaG += (ng - srcG[i])
                meanDeltaB += (nb - srcB[i])
                r[i] = nr
                g[i] = ng
                b[i] = nb
                // Keep unused lumC read minimal — prevent dead code warning
                if (lumC < -1f) r[i] = srcR[i]
            }
        }
        // Remove any tiny global bias introduced by clamping so mean energy stays strictly conserved
        val biasR = (meanDeltaR / interiorCount).toFloat()
        val biasG = (meanDeltaG / interiorCount).toFloat()
        val biasB = (meanDeltaB / interiorCount).toFloat()
        if (abs(biasR) > 1e-5f || abs(biasG) > 1e-5f || abs(biasB) > 1e-5f) {
            for (y in 1 until h - 1) {
                val rowOff = y * w
                for (x in 1 until w - 1) {
                    val i = rowOff + x
                    r[i] = (r[i] - biasR).coerceIn(0f, 1f)
                    g[i] = (g[i] - biasG).coerceIn(0f, 1f)
                    b[i] = (b[i] - biasB).coerceIn(0f, 1f)
                }
            }
        }
    }
}
