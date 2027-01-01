package com.danielsapps.suite1337.core.camera.burst

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Gainmap
import android.os.Build
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 16-bit linear high-dynamic-range radiance buffer (`0..65535` mapped to `[0..maxRadianceScale]`,
 * preserving highlight headroom beyond SDR `1.0` for Ultra HDR ISO 21496-1 Gainmap encoding).
 */
data class LinearHdr16Buffer(
    val width: Int,
    val height: Int,
    val maxRadianceScale: Float,
    val r16: ShortArray,
    val g16: ShortArray,
    val b16: ShortArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LinearHdr16Buffer) return false
        return width == other.width &&
            height == other.height &&
            maxRadianceScale == other.maxRadianceScale &&
            r16.contentEquals(other.r16) &&
            g16.contentEquals(other.g16) &&
            b16.contentEquals(other.b16)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + maxRadianceScale.hashCode()
        result = 31 * result + r16.contentHashCode()
        result = 31 * result + g16.contentHashCode()
        result = 31 * result + b16.contentHashCode()
        return result
    }
}

/**
 * Exposure bracketing schedule builder, linear 16-bit HDR+ / Night Sight radiance fusion with
 * Wiener de-ghosting, Android 14+ ISO 21496-1 Ultra HDR `Bitmap.gainmap` generation, Virtual ND
 * temporal averaging, and Guided Multiple Exposure accumulation.
 */
object BurstHdrAndNdFuser {

    fun buildExposureSchedule(
        mode: ProComputationalMode,
        ndStrength: VirtualNdStrength,
        astroFrames: Int,
        baseIso: Int,
        baseShutterNs: Long,
        isoRange: IntRange,
        exposureRangeNs: LongRange,
        evRange: IntRange,
        evStepRatio: Float,
        isTripodStable: Boolean
    ): List<ExposureBracketStep> {
        val safeIso = baseIso.coerceIn(isoRange)
        val safeShutter = baseShutterNs.coerceIn(exposureRangeNs)
        val stepRatio = if (evStepRatio > 0.05f) evStepRatio else (1f / 3f)

        fun stepForEv(index: Int, evOffset: Float, disableNrEdge: Boolean = false, shutterCapNs: Long = exposureRangeNs.last): ExposureBracketStep {
            val ratio = 2.0.pow(evOffset.toDouble()).toFloat()
            val targetShutter = (safeShutter * ratio).toLong().coerceIn(exposureRangeNs.first, shutterCapNs)
            val actualShutterRatio = targetShutter.toFloat() / safeShutter.coerceAtLeast(1L).toFloat()
            val remainingRatio = (ratio / actualShutterRatio.coerceAtLeast(0.01f)).coerceIn(0.25f, 8f)
            val targetIso = (safeIso * remainingRatio).roundToInt().coerceIn(isoRange)
            val evIdx = (evOffset / stepRatio).roundToInt().coerceIn(evRange)
            val effectiveRatio = (targetShutter.toFloat() / safeShutter.coerceAtLeast(1L).toFloat()) *
                (targetIso.toFloat() / safeIso.coerceAtLeast(1).toFloat())
            return ExposureBracketStep(
                frameIndex = index,
                iso = targetIso,
                exposureTimeNs = targetShutter,
                evCompensationIndex = evIdx,
                relativeExposureRatio = effectiveRatio.coerceIn(0.125f, 16f),
                disableEdgeAndNr = disableNrEdge
            )
        }

        return when (mode) {
            ProComputationalMode.SINGLE,
            ProComputationalMode.ADD_ME,
            ProComputationalMode.MULTIPLE_EXPOSURE,
            ProComputationalMode.PHOTO_SCAN -> {
                listOf(stepForEv(0, 0f))
            }

            ProComputationalMode.HDR_PLUS -> {
                // Highlight-protecting under-exposures + normal anchor + shadow-lifting frame
                val evs = listOf(-2.0f, -1.0f, -1.0f, 0.0f, 0.0f, 0.0f, +1.0f)
                evs.mapIndexed { idx, ev -> stepForEv(idx, ev, shutterCapNs = min(exposureRangeNs.last, 125_000_000L)) }
            }

            ProComputationalMode.NIGHT_SIGHT -> {
                val maxShutter = if (isTripodStable) {
                    min(exposureRangeNs.last, 1_500_000_000L)
                } else {
                    min(exposureRangeNs.last, 250_000_000L)
                }
                val evs = listOf(-1.5f, -0.7f, 0.0f, 0.0f, +0.7f, +1.0f, +1.0f, +1.3f, +1.3f, +1.3f, +1.5f)
                evs.mapIndexed { idx, ev -> stepForEv(idx, ev, shutterCapNs = maxShutter) }
            }

            ProComputationalMode.DRIZZLE_48MP -> {
                // Turn off spatial sharpening & NR so micro-tremor sub-pixel aliasing feeds the 2x Drizzle grid.
                List(10) { idx ->
                    stepForEv(idx, 0f, disableNrEdge = true, shutterCapNs = min(exposureRangeNs.last, 66_000_000L))
                }
            }

            ProComputationalMode.VIRTUAL_ND -> {
                List(ndStrength.frameCount) { idx ->
                    stepForEv(idx, 0f, shutterCapNs = min(exposureRangeNs.last, 50_000_000L))
                }
            }

            ProComputationalMode.ASTRO_TRIPOD -> {
                val count = astroFrames.coerceIn(8, 24)
                val astroShutter = if (isTripodStable) {
                    min(exposureRangeNs.last, 2_000_000_000L).coerceAtLeast(safeShutter)
                } else {
                    min(exposureRangeNs.last, 250_000_000L).coerceAtLeast(safeShutter)
                }
                val astroIso = if (isTripodStable) safeIso.coerceIn(max(isoRange.first, 400), min(isoRange.last, 1600))
                else safeIso.coerceIn(max(isoRange.first, 800), min(isoRange.last, 3200))
                List(count) { idx ->
                    ExposureBracketStep(
                        frameIndex = idx,
                        iso = astroIso,
                        exposureTimeNs = astroShutter,
                        evCompensationIndex = 0,
                        relativeExposureRatio = 1f,
                        disableEdgeAndNr = true
                    )
                }
            }
        }
    }

    /**
     * Aligns and fuses a bracket of frames (HDR+ or Night Sight) into a 16-bit linear HDR radiance
     * buffer with Wiener / motion-rejection spatial weighting so moving objects never ghost.
     */
    fun fuseHdrBurstToLinear16(
        frames: List<PlanarRgbFrame>,
        referenceIndex: Int,
        initialHomographies: List<FloatArray?>? = null,
        isNightSight: Boolean = false,
        onProgress: ((Int) -> Unit)? = null
    ): LinearHdr16Buffer = fuseHdrBurstToLinear16(
        frameCount = frames.size,
        referenceIndex = referenceIndex,
        frameProvider = { frames[it] },
        initialHomographies = initialHomographies,
        isNightSight = isNightSight,
        onProgress = onProgress
    )

    /**
     * Constant-memory streaming overload: retains only `ref` (copied once) plus the single frame
     * returned by [frameProvider] at a time so callers can reuse one candidate buffer.
     */
    fun fuseHdrBurstToLinear16(
        frameCount: Int,
        referenceIndex: Int,
        frameProvider: (Int) -> PlanarRgbFrame,
        initialHomographies: List<FloatArray?>? = null,
        isNightSight: Boolean = false,
        onProgress: ((Int) -> Unit)? = null
    ): LinearHdr16Buffer {
        require(frameCount > 0) { "At least one frame required for HDR fusion." }
        val refIdx = referenceIndex.coerceIn(0, frameCount - 1)
        val ref = frameProvider(refIdx).copyOf()
        val w = ref.width
        val h = ref.height
        val n = w * h

        val refLin = toLinearFrame(ref)
        val refLuma = ref.extractLumaOrGreen()

        val sumR = FloatArray(n)
        val sumG = FloatArray(n)
        val sumB = FloatArray(n)
        val sumW = FloatArray(n)
        val refExp = ref.relativeExposure.coerceAtLeast(0.05f)
        var maxScale = 1.0f

        // Seed accumulator with reference frame weighted by highlight-safe exposure certainty
        for (i in 0 until n) {
            val certainty = exposureCertaintyWeight(refLin.r[i], refLin.g[i], refLin.b[i], ref.relativeExposure)
            val radR = refLin.r[i] / refExp
            val radG = refLin.g[i] / refExp
            val radB = refLin.b[i] / refExp
            val wBase = max(0.02f, certainty)
            sumR[i] = radR * wBase
            sumG[i] = radG * wBase
            sumB[i] = radB * wBase
            sumW[i] = wBase
            val peak = max(radR, max(radG, radB))
            if (peak > maxScale) maxScale = peak
        }
        onProgress?.invoke(15)

        val totalOthers = (frameCount - 1).coerceAtLeast(1)
        var processed = 0
        for (idx in 0 until frameCount) {
            if (idx == refIdx) continue
            val cand = frameProvider(idx)
            if (cand.width != w || cand.height != h) continue
            val candExp = cand.relativeExposure.coerceAtLeast(0.05f)
            val candToRefScale = refExp / candExp
            val candLuma = cand.extractLumaOrGreen()
            val motion = TilePyramidAligner.alignFrameToReference(
                refLuma = refLuma,
                candLuma = candLuma,
                width = w,
                height = h,
                initialHomography = initialHomographies?.getOrNull(idx),
                exposureScaleCandToRef = candToRefScale
            )
            val candLin = toLinearFrame(cand)
            val aligned = TilePyramidAligner.warpAndComputeWienerWeights(
                reference = refLin,
                candidate = candLin,
                motionField = motion,
                exposureScaleCandToRef = candToRefScale,
                sigmaNoise = if (isNightSight) 0.045f else 0.025f,
                ghostStrength = if (isNightSight) 10f else 18f
            )

            for (i in 0 until n) {
                val wiener = aligned.weights[i]
                // Undo candToRefScale back to normalized scene radiance (relative to 1.0 anchor exposure)
                val radR = aligned.r[i] / refExp
                val radG = aligned.g[i] / refExp
                val radB = aligned.b[i] / refExp
                val rawR = (radR * candExp).coerceIn(0f, 1.5f)
                val rawG = (radG * candExp).coerceIn(0f, 1.5f)
                val rawB = (radB * candExp).coerceIn(0f, 1.5f)
                val cert = exposureCertaintyWeight(rawR, rawG, rawB, candExp)

                // Under-exposed frames recover clipped highlights on reference even if reference saturated
                val refClipped = refLin.r[i] > 0.94f || refLin.g[i] > 0.94f || refLin.b[i] > 0.94f
                val effectiveWeight = if (refClipped && candExp < refExp && rawR < 0.92f && rawG < 0.92f && rawB < 0.92f) {
                    max(wiener, 0.85f) * cert * 2.2f
                } else {
                    wiener * cert
                }
                if (effectiveWeight > 1e-4f) {
                    sumR[i] += radR * effectiveWeight
                    sumG[i] += radG * effectiveWeight
                    sumB[i] += radB * effectiveWeight
                    sumW[i] += effectiveWeight
                    val peak = max(radR, max(radG, radB))
                    if (peak > maxScale) maxScale = peak
                }
            }
            processed++
            onProgress?.invoke(15 + (processed * 70) / totalOthers)
        }

        val cappedMax = maxScale.coerceIn(1.0f, 8.0f)
        val invMax = 65535f / cappedMax
        val r16 = ShortArray(n)
        val g16 = ShortArray(n)
        val b16 = ShortArray(n)
        for (i in 0 until n) {
            val invW = 1f / sumW[i].coerceAtLeast(1e-5f)
            r16[i] = ((sumR[i] * invW).coerceIn(0f, cappedMax) * invMax).roundToInt().coerceIn(0, 65535).toShort()
            g16[i] = ((sumG[i] * invW).coerceIn(0f, cappedMax) * invMax).roundToInt().coerceIn(0, 65535).toShort()
            b16[i] = ((sumB[i] * invW).coerceIn(0f, cappedMax) * invMax).roundToInt().coerceIn(0, 65535).toShort()
        }
        onProgress?.invoke(90)
        return LinearHdr16Buffer(w, h, cappedMax, r16, g16, b16)
    }

    /**
     * Renders a [LinearHdr16Buffer] to an SDR `ARGB_8888` [Bitmap] with highlight shoulder roll-off
     * and optional Night Sight shadow lift, attaching an ISO 21496-1 `Bitmap.gainmap` on Android 14+
     * whenever HDR headroom exceeds `1.08x`.
     */
    fun renderHdr16ToBitmapWithGainmap(
        hdr: LinearHdr16Buffer,
        isNightSight: Boolean = false
    ): Pair<Bitmap, Boolean> {
        val w = hdr.width
        val h = hdr.height
        val sdrBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rowArgb = IntArray(w)
        val inv65535 = hdr.maxRadianceScale / 65535f
        val shadowLift = if (isNightSight) 1.65f else 1.0f
        val hasHdrHeadroom = hdr.maxRadianceScale > 1.08f
        val gmW = max(1, w / 2)
        val gmH = max(1, h / 2)
        val maxBoost = hdr.maxRadianceScale.coerceIn(1.2f, 4.0f)
        val logMaxBoost = ln(maxBoost.toDouble()).toFloat().coerceAtLeast(0.01f)
        val gmBytes = if (hasHdrHeadroom && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ByteArray(gmW * gmH)
        } else null

        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val i = rowOff + x
                val lr = (hdr.r16[i].toInt() and 0xFFFF) * inv65535 * shadowLift
                val lg = (hdr.g16[i].toInt() and 0xFFFF) * inv65535 * shadowLift
                val lb = (hdr.b16[i].toInt() and 0xFFFF) * inv65535 * shadowLift

                // Filmic highlight shoulder preserving midtones and recovering bright sky/lamps
                val sr = toneMapShoulder(lr)
                val sg = toneMapShoulder(lg)
                val sb = toneMapShoulder(lb)

                val ri = (linearToSrgb(sr) * 255f).roundToInt().coerceIn(0, 255)
                val gi = (linearToSrgb(sg) * 255f).roundToInt().coerceIn(0, 255)
                val bi = (linearToSrgb(sb) * 255f).roundToInt().coerceIn(0, 255)
                rowArgb[x] = Color.rgb(ri, gi, bi)

                if (gmBytes != null && (x and 1) == 0 && (y and 1) == 0) {
                    val hdrLum = max(0.001f, 0.2126f * lr + 0.7152f * lg + 0.0722f * lb)
                    val sdrLum = max(0.001f, 0.2126f * sr + 0.7152f * sg + 0.0722f * sb)
                    val ratio = (hdrLum / sdrLum).coerceIn(1f, maxBoost)
                    val normLog = (ln(ratio.toDouble()).toFloat() / logMaxBoost).coerceIn(0f, 1f)
                    val gy = (y ushr 1).coerceAtMost(gmH - 1)
                    val gx = (x ushr 1).coerceAtMost(gmW - 1)
                    gmBytes[gy * gmW + gx] = (normLog * 255f).roundToInt().coerceIn(0, 255).toByte()
                }
            }
            sdrBmp.setPixels(rowArgb, 0, w, 0, y, w, 1)
        }

        var attached = false
        if (gmBytes != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                val gmBmp = Bitmap.createBitmap(gmW, gmH, Bitmap.Config.ALPHA_8)
                gmBmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(gmBytes))
                sdrBmp.gainmap = Gainmap(gmBmp).apply {
                    setRatioMin(1f, 1f, 1f)
                    setRatioMax(maxBoost, maxBoost, maxBoost)
                    setGamma(1f, 1f, 1f)
                    setEpsilonSdr(0f, 0f, 0f)
                    setEpsilonHdr(0f, 0f, 0f)
                    minDisplayRatioForHdrTransition = 1.0f
                    displayRatioForFullHdr = maxBoost
                }
                attached = true
            }
        }
        return sdrBmp to attached
    }

    /**
     * Virtual ND temporal averaging: aligns global handheld shake via median tile shift
     * (without per-pixel motion rejection) so moving water and clouds blur silkily in linear light.
     */
    fun fuseVirtualNd(
        frames: List<PlanarRgbFrame>,
        referenceIndex: Int = 0,
        onProgress: ((Int) -> Unit)? = null
    ): PlanarRgbFrame = fuseVirtualNd(
        frameCount = frames.size,
        referenceIndex = referenceIndex,
        frameProvider = { frames[it] },
        onProgress = onProgress
    )

    /**
     * Constant-memory streaming overload for Virtual ND temporal averaging.
     */
    fun fuseVirtualNd(
        frameCount: Int,
        referenceIndex: Int = 0,
        frameProvider: (Int) -> PlanarRgbFrame,
        onProgress: ((Int) -> Unit)? = null
    ): PlanarRgbFrame {
        require(frameCount > 0) { "At least one frame required for Virtual ND." }
        val refIdx = referenceIndex.coerceIn(0, frameCount - 1)
        val ref = frameProvider(refIdx).copyOf()
        val w = ref.width
        val h = ref.height
        val n = w * h
        val refLin = toLinearFrame(ref)
        val refLuma = ref.extractLumaOrGreen()

        val accR = refLin.r.copyOf()
        val accG = refLin.g.copyOf()
        val accB = refLin.b.copyOf()
        var validCount = 1

        val total = frameCount.coerceAtLeast(1)
        for (i in 0 until frameCount) {
            if (i == refIdx) continue
            val cand = frameProvider(i)
            if (cand.width != w || cand.height != h) continue
            val motion = TilePyramidAligner.alignFrameToReference(refLuma, cand.extractLumaOrGreen(), w, h)
            val (mdx, mdy) = motion.medianShift()
            val candLin = toLinearFrame(cand)
            for (y in 0 until h) {
                val rowOff = y * w
                for (x in 0 until w) {
                    val idx = rowOff + x
                    accR[idx] += TilePyramidAligner.sampleBilinear(candLin.r, w, h, x + mdx, y + mdy)
                    accG[idx] += TilePyramidAligner.sampleBilinear(candLin.g, w, h, x + mdx, y + mdy)
                    accB[idx] += TilePyramidAligner.sampleBilinear(candLin.b, w, h, x + mdx, y + mdy)
                }
            }
            validCount++
            onProgress?.invoke((validCount * 95) / total)
        }

        val inv = 1f / validCount.toFloat()
        val outR = FloatArray(n) { i -> linearToSrgb((accR[i] * inv).coerceIn(0f, 1f)) }
        val outG = FloatArray(n) { i -> linearToSrgb((accG[i] * inv).coerceIn(0f, 1f)) }
        val outB = FloatArray(n) { i -> linearToSrgb((accB[i] * inv).coerceIn(0f, 1f)) }
        return PlanarRgbFrame(w, h, outR, outG, outB, timestampNs = ref.timestampNs)
    }

    fun exposureCertaintyWeight(r: Float, g: Float, b: Float, relExp: Float): Float {
        val lum = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1.5f)
        val midPenalty = expWeight(lum - 0.48f, sigma = 0.36f)
        val highlightDrop = if (lum > 0.94f) 0.08f else 1.0f
        val shadowDrop = if (lum < 0.02f && relExp < 0.8f) 0.25f else 1.0f
        return (0.08f + 0.92f * midPenalty) * highlightDrop * shadowDrop
    }

    private fun expWeight(delta: Float, sigma: Float): Float {
        val z = delta / sigma
        return kotlin.math.exp((-0.5f * z * z).toDouble()).toFloat()
    }

    private fun toneMapShoulder(linearValue: Float): Float {
        val x = linearValue.coerceAtLeast(0f)
        return if (x <= 0.72f) x else (0.72f + (x - 0.72f) / (1f + (x - 0.72f) * 1.45f)).coerceIn(0f, 1f)
    }

    fun toLinearFrame(frame: PlanarRgbFrame): PlanarRgbFrame {
        if (frame.isLinear16Source) return frame
        val n = frame.width * frame.height
        return PlanarRgbFrame(
            width = frame.width,
            height = frame.height,
            r = FloatArray(n) { i -> srgbToLinear(frame.r[i]) },
            g = FloatArray(n) { i -> srgbToLinear(frame.g[i]) },
            b = FloatArray(n) { i -> srgbToLinear(frame.b[i]) },
            timestampNs = frame.timestampNs,
            relativeExposure = frame.relativeExposure,
            isLinear16Source = true
        )
    }

    fun srgbToLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    fun linearToSrgb(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.0031308f) c * 12.92f else (1.055 * c.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
    }

    fun planarRgbToArgbBitmap(frame: PlanarRgbFrame): Bitmap {
        val w = frame.width
        val h = frame.height
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        for (y in 0 until h) {
            val off = y * w
            for (x in 0 until w) {
                val i = off + x
                val r = (frame.r[i].coerceIn(0f, 1f) * 255f).roundToInt()
                val g = (frame.g[i].coerceIn(0f, 1f) * 255f).roundToInt()
                val b = (frame.b[i].coerceIn(0f, 1f) * 255f).roundToInt()
                row[x] = Color.rgb(r, g, b)
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1)
        }
        return bmp
    }
}

/**
 * Guided `2`-`5` shot multiple exposure accumulator with live downsampled onion-skin preview.
 */
class GuidedMultiExposureSession(
    var blendMode: MultiExposureBlendMode = MultiExposureBlendMode.AVERAGE,
    var targetShots: Int = 3
) {
    private var width: Int = 0
    private var height: Int = 0
    private var accR: FloatArray = FloatArray(0)
    private var accG: FloatArray = FloatArray(0)
    private var accB: FloatArray = FloatArray(0)
    var shotCount: Int = 0
        private set

    fun addShot(frame: PlanarRgbFrame): PlanarRgbFrame {
        val w = frame.width
        val h = frame.height
        val n = w * h
        if (shotCount == 0 || width != w || height != h) {
            width = w
            height = h
            accR = frame.r.copyOf()
            accG = frame.g.copyOf()
            accB = frame.b.copyOf()
            shotCount = 1
            return snapshotFrame()
        }
        when (blendMode) {
            MultiExposureBlendMode.AVERAGE, MultiExposureBlendMode.ADDITIVE -> {
                for (i in 0 until n) {
                    accR[i] += frame.r[i]
                    accG[i] += frame.g[i]
                    accB[i] += frame.b[i]
                }
            }
            MultiExposureBlendMode.LIGHTEN -> {
                for (i in 0 until n) {
                    accR[i] = max(accR[i], frame.r[i])
                    accG[i] = max(accG[i], frame.g[i])
                    accB[i] = max(accB[i], frame.b[i])
                }
            }
            MultiExposureBlendMode.MULTIPLY -> {
                for (i in 0 until n) {
                    accR[i] *= frame.r[i].coerceIn(0f, 1f)
                    accG[i] *= frame.g[i].coerceIn(0f, 1f)
                    accB[i] *= frame.b[i].coerceIn(0f, 1f)
                }
            }
        }
        shotCount++
        return snapshotFrame()
    }

    fun snapshotFrame(): PlanarRgbFrame {
        val n = width * height
        if (n <= 0 || shotCount <= 0) {
            return PlanarRgbFrame(1, 1, FloatArray(1), FloatArray(1), FloatArray(1))
        }
        val outR = FloatArray(n)
        val outG = FloatArray(n)
        val outB = FloatArray(n)
        if (blendMode == MultiExposureBlendMode.AVERAGE) {
            val inv = 1f / shotCount.toFloat()
            for (i in 0 until n) {
                outR[i] = (accR[i] * inv).coerceIn(0f, 1f)
                outG[i] = (accG[i] * inv).coerceIn(0f, 1f)
                outB[i] = (accB[i] * inv).coerceIn(0f, 1f)
            }
        } else {
            for (i in 0 until n) {
                outR[i] = accR[i].coerceIn(0f, 1f)
                outG[i] = accG[i].coerceIn(0f, 1f)
                outB[i] = accB[i].coerceIn(0f, 1f)
            }
        }
        return PlanarRgbFrame(width, height, outR, outG, outB)
    }

    fun buildOnionSkinPreviewBitmap(maxLongEdgePx: Int = 960): Bitmap? {
        if (shotCount <= 0 || width <= 0 || height <= 0) return null
        val snap = snapshotFrame()
        val step = max(1, max(width, height) / maxLongEdgePx.coerceAtLeast(120))
        val pw = (width / step).coerceAtLeast(1)
        val ph = (height / step).coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val row = IntArray(pw)
        for (py in 0 until ph) {
            val sy = (py * step).coerceAtMost(height - 1)
            val off = sy * width
            for (px in 0 until pw) {
                val sx = (px * step).coerceAtMost(width - 1)
                val i = off + sx
                row[px] = Color.rgb(
                    (snap.r[i] * 255f).roundToInt().coerceIn(0, 255),
                    (snap.g[i] * 255f).roundToInt().coerceIn(0, 255),
                    (snap.b[i] * 255f).roundToInt().coerceIn(0, 255)
                )
            }
            bmp.setPixels(row, 0, pw, 0, py, pw, 1)
        }
        return bmp
    }

    fun reset() {
        width = 0
        height = 0
        shotCount = 0
        accR = FloatArray(0)
        accG = FloatArray(0)
        accB = FloatArray(0)
    }
}
