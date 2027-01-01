package com.danielsapps.suite1337.core.camera.burst

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import kotlin.math.sqrt

enum class ProComputationalMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    val defaultFrameCount: Int
) {
    SINGLE(R.string.pro_camera_comp_single, 1),
    HDR_PLUS(R.string.pro_camera_comp_hdr_plus, 7),
    NIGHT_SIGHT(R.string.pro_camera_comp_night_sight, 11),
    DRIZZLE_48MP(R.string.pro_camera_comp_drizzle_48mp, 10),
    VIRTUAL_ND(R.string.pro_camera_comp_virtual_nd, 8),
    MULTIPLE_EXPOSURE(R.string.pro_camera_comp_multi_exp, 3),
    ASTRO_TRIPOD(R.string.pro_camera_comp_astro, 12),
    ADD_ME(R.string.pro_camera_comp_add_me, 1),
    PHOTO_SCAN(R.string.pro_camera_comp_photo_scan, 1)
}

enum class VirtualNdStrength(
    @param:StringRes @get:StringRes val labelRes: Int,
    val stops: Int,
    val frameCount: Int
) {
    ND4(R.string.pro_camera_nd_4, stops = 2, frameCount = 4),
    ND8(R.string.pro_camera_nd_8, stops = 3, frameCount = 8),
    ND16(R.string.pro_camera_nd_16, stops = 4, frameCount = 12),
    ND32(R.string.pro_camera_nd_32, stops = 5, frameCount = 15)
}

enum class MultiExposureBlendMode(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    AVERAGE(R.string.pro_camera_blend_average),
    ADDITIVE(R.string.pro_camera_blend_additive),
    LIGHTEN(R.string.pro_camera_blend_lighten),
    MULTIPLY(R.string.pro_camera_blend_multiply)
}

data class ExposureBracketStep(
    val frameIndex: Int,
    val iso: Int,
    val exposureTimeNs: Long,
    val evCompensationIndex: Int,
    val relativeExposureRatio: Float,
    val disableEdgeAndNr: Boolean
)

/**
 * Pure-JVM planar float RGB frame buffer (`[0..1]` nominal sRGB or linear radiance when
 * [isLinear16Source] is true). Used across tile alignment, HDR+ fusion, Drizzle, Astro stacking,
 * and Add Me compositing.
 */
data class PlanarRgbFrame(
    val width: Int,
    val height: Int,
    val r: FloatArray,
    val g: FloatArray,
    val b: FloatArray,
    val timestampNs: Long = 0L,
    val relativeExposure: Float = 1f,
    val isLinear16Source: Boolean = false
) {
    val pixelCount: Int get() = width * height

    fun extractLumaOrGreen(): FloatArray {
        val n = width * height
        val out = FloatArray(n)
        for (i in 0 until n) {
            out[i] = 0.2126f * r[i] + 0.7152f * g[i] + 0.0722f * b[i]
        }
        return out
    }

    fun copyOf(): PlanarRgbFrame = PlanarRgbFrame(
        width = width,
        height = height,
        r = r.copyOf(),
        g = g.copyOf(),
        b = b.copyOf(),
        timestampNs = timestampNs,
        relativeExposure = relativeExposure,
        isLinear16Source = isLinear16Source
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PlanarRgbFrame) return false
        return width == other.width &&
            height == other.height &&
            timestampNs == other.timestampNs &&
            relativeExposure == other.relativeExposure &&
            isLinear16Source == other.isLinear16Source &&
            r.contentEquals(other.r) &&
            g.contentEquals(other.g) &&
            b.contentEquals(other.b)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + timestampNs.hashCode()
        result = 31 * result + relativeExposure.hashCode()
        result = 31 * result + isLinear16Source.hashCode()
        result = 31 * result + r.contentHashCode()
        result = 31 * result + g.contentHashCode()
        result = 31 * result + b.contentHashCode()
        return result
    }
}

data class GyroSample(
    val timestampNs: Long,
    val omegaXRadSec: Float,
    val omegaYRadSec: Float,
    val omegaZRadSec: Float
)

/**
 * Fixed-capacity, allocation-free ring buffer of `TYPE_GYROSCOPE` samples (rad/s) for
 * inter-frame homography pre-warping in `TilePyramidAligner`.
 */
class GyroSampleRingBuffer(private val capacity: Int = 256) {
    private val lock = Any()
    private val timestamps = LongArray(capacity.coerceAtLeast(16))
    private val wx = FloatArray(timestamps.size)
    private val wy = FloatArray(timestamps.size)
    private val wz = FloatArray(timestamps.size)
    private var head = 0
    private var count = 0

    fun record(timestampNs: Long, omegaX: Float, omegaY: Float, omegaZ: Float) {
        synchronized(lock) {
            timestamps[head] = timestampNs
            wx[head] = omegaX
            wy[head] = omegaY
            wz[head] = omegaZ
            head = (head + 1) % timestamps.size
            if (count < timestamps.size) count++
        }
    }

    fun samplesBetween(startNs: Long, endNs: Long): List<GyroSample> {
        val lo = minOf(startNs, endNs)
        val hi = maxOf(startNs, endNs)
        synchronized(lock) {
            if (count == 0) return emptyList()
            val out = ArrayList<GyroSample>(minOf(count, 64))
            val cap = timestamps.size
            val startIdx = (head - count + cap) % cap
            for (i in 0 until count) {
                val idx = (startIdx + i) % cap
                val ts = timestamps[idx]
                if (ts in lo..hi) {
                    out.add(GyroSample(ts, wx[idx], wy[idx], wz[idx]))
                }
            }
            return out
        }
    }

    fun clear() {
        synchronized(lock) {
            head = 0
            count = 0
        }
    }
}

/**
 * Rolling RMS angular-velocity window detecting stationary tripod placement for
 * Astrophotography long-exposure stacking.
 */
class TripodGyroWindow(
    private val windowNs: Long = 1_200_000_000L,
    private val steadyThresholdRadSec: Float = 0.022f,
    private val capacity: Int = 128
) {
    private val lock = Any()
    private val timestamps = LongArray(capacity.coerceAtLeast(16))
    private val magSq = FloatArray(timestamps.size)
    private var head = 0
    private var count = 0

    @Volatile
    var lastRmsRadSec: Float = 0f
        private set

    @Volatile
    var isTripodStable: Boolean = false
        private set

    fun push(timestampNs: Long, omegaX: Float, omegaY: Float, omegaZ: Float): Boolean {
        val m2 = omegaX * omegaX + omegaY * omegaY + omegaZ * omegaZ
        synchronized(lock) {
            timestamps[head] = timestampNs
            magSq[head] = m2
            head = (head + 1) % timestamps.size
            if (count < timestamps.size) count++

            val cutoff = timestampNs - windowNs
            var sumSq = 0.0
            var valid = 0
            val cap = timestamps.size
            val startIdx = (head - count + cap) % cap
            for (i in 0 until count) {
                val idx = (startIdx + i) % cap
                if (timestamps[idx] >= cutoff) {
                    sumSq += magSq[idx].toDouble()
                    valid++
                }
            }
            if (valid < 6) {
                lastRmsRadSec = if (valid > 0) sqrt(sumSq / valid).toFloat() else 0f
                isTripodStable = false
            } else {
                val rms = sqrt(sumSq / valid).toFloat()
                lastRmsRadSec = rms
                isTripodStable = rms <= steadyThresholdRadSec
            }
            return isTripodStable
        }
    }

    fun reset() {
        synchronized(lock) {
            head = 0
            count = 0
            lastRmsRadSec = 0f
            isTripodStable = false
        }
    }
}

enum class AddMeSessionStage {
    IDLE,
    READY_FOR_FRAME_A,
    EXTRACTING_SUBJECT_A,
    READY_FOR_FRAME_B,
    COMPOSITING_FINAL
}

data class AddMeAlignmentTelemetry(
    val dxNorm: Float = 0f,
    val dyNorm: Float = 0f,
    val rotationDeg: Float = 0f,
    val scaleRatio: Float = 1f,
    val alignmentScore: Float = 0f,
    val isAligned: Boolean = false
)
