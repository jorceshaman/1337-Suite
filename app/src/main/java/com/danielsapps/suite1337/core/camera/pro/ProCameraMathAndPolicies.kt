package com.danielsapps.suite1337.core.camera.pro

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RggbGainQuad(
    val red: Float,
    val greenEven: Float,
    val greenOdd: Float,
    val blue: Float
)

data class ResolvedCaptureFormat(
    val effectiveFormat: ProCaptureFormat,
    val degradedFromRaw: Boolean,
    val degradedFromHeic: Boolean
)

data class ResolvedResolutionDecision(
    val tier: ProResolutionTier,
    val targetSize: SizeSpec?,
    val useMaxResolutionPixelMode: Boolean
)

data class VideoAudioPolicyDecision(
    val shouldRequestPermission: Boolean,
    val recordAudioTrack: Boolean,
    val showMutedFallbackBadge: Boolean
)

/**
 * Pure-JVM math, photographic shutter/WB conversions, hardware fallback rules, stereo dBFS meter
 * calculations, and Palm Gesture countdown debouncer for Pro RAW Camera.
 */
object ProCameraMathAndPolicies {

    const val MIN_KELVIN = 2000
    const val MAX_KELVIN = 10000
    const val MIN_TINT = -50f
    const val MAX_TINT = 50f
    const val MIN_SHUTTER_NS = 83_333L // ~1/12000s
    const val MAX_SHUTTER_NS = 30_000_000_000L // 30s
    const val MIN_DBFS = -60f
    const val MAX_DBFS = 0f

    private const val REFERENCE_KELVIN = 5500
    private val STANDARD_FRACTION_DENOMS = intArrayOf(
        12000, 8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000,
        800, 640, 500, 400, 320, 250, 200, 160, 125, 100, 80, 60, 50, 40,
        30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3, 2
    )

    val STANDARD_SHUTTER_LADDER_NS: List<Long> = listOf(
        83_333L, 125_000L, 156_250L, 200_000L, 250_000L, 312_500L, 400_000L, 500_000L,
        625_000L, 800_000L, 1_000_000L, 1_250_000L, 1_562_500L, 2_000_000L, 2_500_000L,
        3_125_000L, 4_000_000L, 5_000_000L, 6_250_000L, 8_000_000L, 10_000_000L,
        12_500_000L, 16_666_667L, 20_000_000L, 25_000_000L, 33_333_333L, 40_000_000L,
        50_000_000L, 66_666_667L, 76_923_077L, 100_000_000L, 125_000_000L, 166_666_667L,
        200_000_000L, 250_000_000L, 333_333_333L, 500_000_000L, 625_000_000L,
        800_000_000L, 1_000_000_000L, 1_300_000_000L, 1_600_000_000L, 2_000_000_000L,
        2_500_000_000L, 3_200_000_000L, 4_000_000_000L, 5_000_000_000L, 6_000_000_000L,
        8_000_000_000L, 10_000_000_000L, 13_000_000_000L, 15_000_000_000L,
        20_000_000_000L, 25_000_000_000L, 30_000_000_000L
    )

    /**
     * Converts color temperature (`2000K..10000K`) and green/magenta tint (`-50..+50`) into
     * Camera2 `RggbChannelVector` gains relative to daylight `5500K`:
     * - Low Kelvin (tungsten target) boosts Blue relative to Red (cooling warm light).
     * - High Kelvin (shade target) boosts Red relative to Blue (warming cool light).
     * - Negative tint boosts Green (green shift); positive tint reduces Green (magenta shift).
     */
    fun kelvinTintToRggbGains(kelvin: Int, tint: Float): RggbGainQuad {
        val k = kelvin.coerceIn(MIN_KELVIN, MAX_KELVIN)
        val t = tint.coerceIn(MIN_TINT, MAX_TINT)

        val (illumR, illumG, illumB) = blackbodyRgb(k)
        val (refR, refG, refB) = blackbodyRgb(REFERENCE_KELVIN)

        // Gain proportional to ref/illum so shooting under tungsten (3200K) suppresses red and lifts blue.
        val rawR = (refR / illumR).coerceAtLeast(0.05f)
        val rawG = (refG / illumG).coerceAtLeast(0.05f)
        val rawB = (refB / illumB).coerceAtLeast(0.05f)

        val normR = rawR / rawG
        val normB = rawB / rawG

        // Tint -50 => stronger green (~1.38x); Tint +50 => lower green (~0.72x).
        val greenTintFactor = 2.0f.pow(-t / 105f)
        val r = normR.coerceIn(0.5f, 4.0f)
        val g = greenTintFactor.coerceIn(0.5f, 4.0f)
        val b = normB.coerceIn(0.5f, 4.0f)
        return RggbGainQuad(red = r, greenEven = g, greenOdd = g, blue = b)
    }

    private fun blackbodyRgb(kelvin: Int): Triple<Float, Float, Float> {
        val temp = kelvin / 100.0
        val r = if (temp <= 66.0) {
            255.0
        } else {
            (329.698727446 * (temp - 60.0).pow(-0.1332047592)).coerceIn(0.0, 255.0)
        }
        val g = if (temp <= 66.0) {
            (99.4708025861 * ln(temp) - 161.1195681661).coerceIn(0.0, 255.0)
        } else {
            (288.1221695283 * (temp - 60.0).pow(-0.0755148492)).coerceIn(0.0, 255.0)
        }
        val b = when {
            temp >= 66.0 -> 255.0
            temp <= 19.0 -> 0.0
            else -> (138.5177312231 * ln(temp - 10.0) - 305.0447927307).coerceIn(0.0, 255.0)
        }
        return Triple((r / 255.0).toFloat(), (g / 255.0).toFloat(), (b / 255.0).toFloat())
    }

    fun clampedShutterStops(rangeNs: LongRange): List<Long> {
        val minNs = rangeNs.first.coerceAtLeast(1L)
        val maxNs = rangeNs.last.coerceAtLeast(minNs)
        val filtered = STANDARD_SHUTTER_LADDER_NS.filter { it in minNs..maxNs }
        if (filtered.isNotEmpty()) return filtered
        return listOf(minNs, ((minNs + maxNs) / 2L), maxNs).distinct()
    }

    fun formatShutterSpeed(exposureTimeNs: Long): String {
        val ns = exposureTimeNs.coerceAtLeast(1L)
        val seconds = ns.toDouble() / 1_000_000_000.0
        if (seconds >= 0.995) {
            val roundedInt = seconds.roundToInt()
            return if (abs(seconds - roundedInt) < 0.08) {
                "${roundedInt}s"
            } else {
                String.format(Locale.US, "%.1fs", seconds)
            }
        }
        val rawDenom = 1.0 / seconds
        val snapped = STANDARD_FRACTION_DENOMS.minByOrNull { abs(it - rawDenom) / it.toDouble() }
        if (snapped != null && (abs(snapped - rawDenom) / snapped.toDouble()) <= 0.08) {
            return "1/${snapped}s"
        }
        return if (seconds >= 0.3) {
            String.format(Locale.US, "%.1fs", seconds)
        } else {
            "1/${rawDenom.roundToInt().coerceAtLeast(1)}s"
        }
    }

    fun compute35mmEquivalentMm(focalLengthMm: Float, sensorPhysicalWidthMm: Float): Float {
        if (focalLengthMm <= 0f || sensorPhysicalWidthMm <= 0f) return 24f
        // Full-frame 35mm sensor width = 36 mm
        return (focalLengthMm * (36f / sensorPhysicalWidthMm)).coerceIn(8f, 600f)
    }

    fun computeZoomBadge(equiv35mm: Float, primaryEquiv35mm: Float, isFrontFacing: Boolean): String {
        if (isFrontFacing) return "F"
        val base = if (primaryEquiv35mm > 1f) primaryEquiv35mm else 24f
        val ratio = (equiv35mm / base).coerceIn(0.3f, 20f)
        return when {
            abs(ratio - 0.5f) < 0.08f -> "0.5x"
            abs(ratio - 0.6f) < 0.08f -> "0.6x"
            abs(ratio - 1.0f) < 0.12f -> "1x"
            abs(ratio - ratio.roundToInt()) < 0.15f -> "${ratio.roundToInt()}x"
            else -> String.format(Locale.US, "%.1fx", ratio)
        }
    }

    fun resolveEffectiveCaptureFormat(
        requested: ProCaptureFormat,
        lens: ProLensInfo
    ): ResolvedCaptureFormat {
        var effective = requested
        var degradedRaw = false
        var degradedHeic = false
        if (effective.includesRaw && !lens.supportsRawSensor) {
            degradedRaw = true
            effective = if (lens.supportsHeic && requested == ProCaptureFormat.HEIC) {
                ProCaptureFormat.HEIC
            } else {
                ProCaptureFormat.JPEG
            }
        }
        if (effective == ProCaptureFormat.HEIC && !lens.supportsHeic) {
            degradedHeic = true
            effective = ProCaptureFormat.JPEG
        }
        return ResolvedCaptureFormat(
            effectiveFormat = effective,
            degradedFromRaw = degradedRaw,
            degradedFromHeic = degradedHeic
        )
    }

    fun resolveEffectiveResolutionTier(
        requested: ProResolutionTier,
        lens: ProLensInfo,
        effectiveFormat: ProCaptureFormat
    ): ResolvedResolutionDecision {
        val stdPool = if (effectiveFormat == ProCaptureFormat.RAW_DNG) lens.rawSizes else lens.standardJpegSizes
        val stdTarget = stdPool.maxByOrNull { it.pixelCount } ?: lens.standardJpegSizes.maxByOrNull { it.pixelCount }

        if (requested == ProResolutionTier.BINNED_STANDARD || !lens.supportsMaxResolutionSensor) {
            return ResolvedResolutionDecision(
                tier = ProResolutionTier.BINNED_STANDARD,
                targetSize = stdTarget,
                useMaxResolutionPixelMode = false
            )
        }

        val maxPool = if (effectiveFormat == ProCaptureFormat.RAW_DNG && lens.maxResolutionRawSizes.isNotEmpty()) {
            lens.maxResolutionRawSizes
        } else {
            lens.maxResolutionSizes.ifEmpty { lens.maxResolutionRawSizes }
        }
        val largestMax = maxPool.maxByOrNull { it.pixelCount }
            ?: return ResolvedResolutionDecision(
                tier = ProResolutionTier.BINNED_STANDARD,
                targetSize = stdTarget,
                useMaxResolutionPixelMode = false
            )

        return if (requested == ProResolutionTier.MAX_RES_200MP && largestMax.megapixels >= 100.0) {
            ResolvedResolutionDecision(ProResolutionTier.MAX_RES_200MP, largestMax, true)
        } else if (requested == ProResolutionTier.MAX_RES_50MP) {
            val best50 = maxPool.filter { it.megapixels in 32.0..95.0 }.maxByOrNull { it.pixelCount } ?: largestMax
            val tier = if (best50.megapixels >= 100.0) ProResolutionTier.MAX_RES_200MP else ProResolutionTier.MAX_RES_50MP
            ResolvedResolutionDecision(tier, best50, true)
        } else {
            // Device max-res sensor is e.g. 50 MP while 200 MP was requested -> use best available unbinned size
            ResolvedResolutionDecision(
                tier = if (largestMax.megapixels >= 100.0) ProResolutionTier.MAX_RES_200MP else ProResolutionTier.MAX_RES_50MP,
                targetSize = largestMax,
                useMaxResolutionPixelMode = true
            )
        }
    }

    fun resolveVideoAudioPolicy(
        mode: ProCameraMode,
        audioEnabledByUser: Boolean,
        hasRecordAudioPermission: Boolean,
        permissionDeclined: Boolean
    ): VideoAudioPolicyDecision {
        if (mode != ProCameraMode.VIDEO) {
            return VideoAudioPolicyDecision(
                shouldRequestPermission = false,
                recordAudioTrack = false,
                showMutedFallbackBadge = false
            )
        }
        if (!audioEnabledByUser) {
            return VideoAudioPolicyDecision(
                shouldRequestPermission = false,
                recordAudioTrack = false,
                showMutedFallbackBadge = false
            )
        }
        if (hasRecordAudioPermission) {
            return VideoAudioPolicyDecision(
                shouldRequestPermission = false,
                recordAudioTrack = true,
                showMutedFallbackBadge = false
            )
        }
        return VideoAudioPolicyDecision(
            shouldRequestPermission = !permissionDeclined,
            recordAudioTrack = false,
            showMutedFallbackBadge = permissionDeclined
        )
    }

    fun computeStereoDbfs(pcmSamples: ShortArray, sampleCount: Int, channels: Int): Pair<Float, Float> {
        val count = sampleCount.coerceIn(0, pcmSamples.size)
        if (count == 0) return MIN_DBFS to MIN_DBFS
        if (channels < 2) {
            var sumSq = 0.0
            for (i in 0 until count) {
                val norm = pcmSamples[i] / 32768.0
                sumSq += norm * norm
            }
            val db = rmsToDbfs(sqrt(sumSq / count))
            return db to db
        }
        var sumSqL = 0.0
        var sumSqR = 0.0
        var frames = 0
        var i = 0
        while (i + 1 < count) {
            val l = pcmSamples[i] / 32768.0
            val r = pcmSamples[i + 1] / 32768.0
            sumSqL += l * l
            sumSqR += r * r
            frames++
            i += channels
        }
        if (frames == 0) return MIN_DBFS to MIN_DBFS
        return rmsToDbfs(sqrt(sumSqL / frames)) to rmsToDbfs(sqrt(sumSqR / frames))
    }

    fun amplitudeToDbfs(maxAmplitude: Int): Float {
        if (maxAmplitude <= 0) return MIN_DBFS
        return rmsToDbfs((maxAmplitude.toDouble() / 32767.0).coerceIn(1e-6, 1.0))
    }

    private fun rmsToDbfs(rms: Double): Float {
        if (rms <= 1e-6) return MIN_DBFS
        return (20.0 * log10(rms)).toFloat().coerceIn(MIN_DBFS, MAX_DBFS)
    }

    fun buildFlatLogTonemapCurve(): FloatArray {
        // 17-point log-like shoulder/toe curve lifting shadows and compressing highlights.
        val points = 17
        val curve = FloatArray(points * 2)
        for (i in 0 until points) {
            val x = i.toFloat() / (points - 1).toFloat()
            val y = ((ln(1.0 + 9.0 * x.toDouble()) / ln(10.0)) * 0.88 + 0.06).toFloat().coerceIn(0f, 1f)
            curve[i * 2] = x
            curve[i * 2 + 1] = y
        }
        curve[0] = 0f
        curve[1] = 0.04f
        curve[curve.size - 2] = 1f
        curve[curve.size - 1] = 0.96f
        return curve
    }
}

/**
 * Stateful debouncer for Palm Gesture Timer triggering a hands-free 3-second countdown
 * only after sustained open-palm detection with cooldown between captures.
 */
class PalmGestureStateMachine(
    private val requiredConsecutiveFrames: Int = 5,
    private val cooldownMs: Long = 4_500L
) {
    private var consecutiveHits = 0
    private var lastTriggerMs = -cooldownMs

    fun onFrame(palmDetected: Boolean, nowMs: Long): Boolean {
        if (nowMs - lastTriggerMs < cooldownMs) {
            consecutiveHits = 0
            return false
        }
        if (!palmDetected) {
            consecutiveHits = (consecutiveHits - 1).coerceAtLeast(0)
            return false
        }
        consecutiveHits++
        if (consecutiveHits >= requiredConsecutiveFrames) {
            consecutiveHits = 0
            lastTriggerMs = nowMs
            return true
        }
        return false
    }

    fun reset() {
        consecutiveHits = 0
    }
}
