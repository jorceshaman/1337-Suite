package com.danielsapps.suite1337.core.studio.raw

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JNI wrapper over 16 KB page-aligned native **LibRaw 0.21.4** (`libsuite1337_raw.so`).
 * All native `libraw_data_t` handles are wrapped in [LibRawSensorSession] and released
 * deterministically in `close()` / `finally`.
 */
object LibRawNativeBridge {
    private val loadAttempted = AtomicBoolean(false)

    @Volatile
    var isAvailable: Boolean = false
        private set

    fun ensureLoaded(): Boolean {
        if (loadAttempted.compareAndSet(false, true)) {
            isAvailable = runCatching {
                System.loadLibrary("suite1337_raw")
                true
            }.getOrDefault(false)
        }
        return isAvailable
    }

    fun openFile(path: String): LibRawSensorSession? {
        if (!ensureLoaded()) return null
        val handle = runCatching { nativeOpenFile(path) }.getOrDefault(0L)
        return if (handle != 0L) LibRawSensorSession(handle) else null
    }

    @JvmStatic
    private external fun nativeOpenFile(path: String): Long

    @JvmStatic
    private external fun nativeClose(handle: Long)

    @JvmStatic
    private external fun nativeReadMetadata(
        handle: Long,
        outInts: IntArray,
        outFloats: FloatArray,
        outStrings: Array<String?>
    ): Boolean

    @JvmStatic
    private external fun nativeDecodeLinear16(
        handle: Long,
        halfSize: Boolean,
        demosaicQuality: Int,
        wbMode: Int,
        customWbMul: FloatArray?,
        highlightMode: Int,
        outputColorSpace: Int,
        maxDimensionPx: Int,
        outDims: IntArray
    ): ShortArray?

    class LibRawSensorSession internal constructor(
        private var handle: Long
    ) : Closeable {
        private val closed = AtomicBoolean(false)

        fun readMetadata(): RawSensorMetadata? {
            if (closed.get() || handle == 0L) return null
            val ints = IntArray(10)
            val floats = FloatArray(24)
            val strings = arrayOfNulls<String>(2)
            val ok = nativeReadMetadata(handle, ints, floats, strings)
            if (!ok) return null
            val rawW = ints[0].coerceAtLeast(0)
            val rawH = ints[1].coerceAtLeast(0)
            val width = ints[2].coerceAtLeast(rawW)
            val height = ints[3].coerceAtLeast(rawH)
            val flip = ints[4]
            val swap = flip == 5 || flip == 6 || flip == 7 || flip == 8
            val orientedW = if (swap) height else width
            val orientedH = if (swap) width else height
            val colorMatrix = FloatArray(12) { i -> floats[8 + i] }
            return RawSensorMetadata(
                rawWidth = rawW,
                rawHeight = rawH,
                width = width,
                height = height,
                orientedWidth = orientedW,
                orientedHeight = orientedH,
                flip = flip,
                colors = ints[5],
                filters = ints[6],
                isXTrans = ints[6] == 9,
                blackLevel = ints[7],
                whiteLevel = ints[8],
                sensorBitDepth = ints[9].coerceIn(10, 16),
                asShotWbMultipliers = FloatArray(4) { i -> floats[i] },
                daylightWbMultipliers = FloatArray(4) { i -> floats[4 + i] },
                cameraColorMatrix3x4 = colorMatrix,
                isoSpeed = floats[20],
                shutterSeconds = floats[21],
                aperture = floats[22],
                focalLengthMm = floats[23],
                cameraMake = strings[0].orEmpty(),
                cameraModel = strings[1].orEmpty()
            )
        }

        fun decodeLinear16(
            halfSize: Boolean,
            demosaicQuality: Int,
            wbMode: Int,
            customWbMul: FloatArray?,
            highlightMode: Int,
            outputColorSpace: Int,
            maxDimensionPx: Int
        ): DecodedLinear16Raw? {
            if (closed.get() || handle == 0L) return null
            val outDims = IntArray(2)
            val rgb16 = nativeDecodeLinear16(
                handle = handle,
                halfSize = halfSize,
                demosaicQuality = demosaicQuality,
                wbMode = wbMode,
                customWbMul = customWbMul,
                highlightMode = highlightMode,
                outputColorSpace = outputColorSpace,
                maxDimensionPx = maxDimensionPx.coerceIn(64, 8192),
                outDims = outDims
            ) ?: return null
            val outW = outDims[0]
            val outH = outDims[1]
            if (outW <= 0 || outH <= 0 || rgb16.size < outW * outH * 3) return null
            return DecodedLinear16Raw(width = outW, height = outH, rgb16Interleaved = rgb16)
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                val h = handle
                handle = 0L
                if (h != 0L) {
                    nativeClose(h)
                }
            }
        }
    }
}

data class RawSensorMetadata(
    val rawWidth: Int,
    val rawHeight: Int,
    val width: Int,
    val height: Int,
    val orientedWidth: Int,
    val orientedHeight: Int,
    val flip: Int,
    val colors: Int,
    val filters: Int,
    val isXTrans: Boolean,
    val blackLevel: Int,
    val whiteLevel: Int,
    val sensorBitDepth: Int,
    val asShotWbMultipliers: FloatArray,
    val daylightWbMultipliers: FloatArray,
    val cameraColorMatrix3x4: FloatArray,
    val isoSpeed: Float,
    val shutterSeconds: Float,
    val aperture: Float,
    val focalLengthMm: Float,
    val cameraMake: String,
    val cameraModel: String
) {
    fun formatBadgeSummary(): String? {
        val parts = mutableListOf<String>()
        val model = listOf(cameraMake, cameraModel).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (model.isNotEmpty()) parts += model
        parts += "${sensorBitDepth}-bit${if (isXTrans) " X-Trans" else ""} RAW"
        if (isoSpeed > 0f) parts += "ISO ${isoSpeed.toInt()}"
        if (focalLengthMm > 0f) parts += "${focalLengthMm.toInt()}mm"
        if (aperture > 0f) parts += "f/${String.format(java.util.Locale.US, "%.1f", aperture)}"
        return parts.joinToString(" • ").takeIf { it.isNotBlank() }
    }
}

class DecodedLinear16Raw(
    val width: Int,
    val height: Int,
    /** Unsigned 16-bit interleaved RGB samples stored in signed Kotlin `Short` (`s.toInt() and 0xFFFF`). */
    val rgb16Interleaved: ShortArray
) {
    fun toNormalizedLinearFloatRgb(): FloatArray {
        val total = width * height * 3
        val out = FloatArray(total)
        val inv = 1.0f / 65535.0f
        for (i in 0 until total) {
            out[i] = (rgb16Interleaved[i].toInt() and 0xFFFF) * inv
        }
        return out
    }
}
