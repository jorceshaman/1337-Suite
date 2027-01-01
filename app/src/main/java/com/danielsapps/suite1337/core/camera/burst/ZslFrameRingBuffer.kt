package com.danielsapps.suite1337.core.camera.burst

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import com.danielsapps.suite1337.core.studio.raw.LibRawSensorDecoder
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Constant-memory Zero-Shutter-Lag (`ZSL`) preview/burst ring buffer holding at most [maxSlots]
 * reusable compact YUV_420_888 plane byte arrays. Calling [clear] immediately releases all arrays.
 */
class ZslFrameRingBuffer(private val maxSlots: Int = 2) {
    class Slot {
        var width: Int = 0
        var height: Int = 0
        var timestampNs: Long = 0L
        var iso: Int = 100
        var exposureTimeNs: Long = 8_000_000L
        var yBytes: ByteArray = ByteArray(0)
        var uBytes: ByteArray = ByteArray(0)
        var vBytes: ByteArray = ByteArray(0)
        var valid: Boolean = false
    }

    private val lock = Any()
    private val slots = Array(maxSlots.coerceIn(1, 3)) { Slot() }
    private var writeCursor = 0

    fun writeYuvFrame(image: Image, iso: Int, exposureTimeNs: Long) {
        val planes = image.planes
        if (planes.size < 3) return
        val w = image.width
        val h = image.height
        val uvW = (w + 1) ushr 1
        val uvH = (h + 1) ushr 1
        val yLen = w * h
        val uvLen = uvW * uvH
        synchronized(lock) {
            val slot = slots[writeCursor]
            if (slot.yBytes.size != yLen) slot.yBytes = ByteArray(yLen)
            if (slot.uBytes.size != uvLen) slot.uBytes = ByteArray(uvLen)
            if (slot.vBytes.size != uvLen) slot.vBytes = ByteArray(uvLen)
            copyTightPlane(planes[0].buffer, planes[0].rowStride, planes[0].pixelStride, w, h, slot.yBytes)
            copyTightPlane(planes[1].buffer, planes[1].rowStride, planes[1].pixelStride, uvW, uvH, slot.uBytes)
            copyTightPlane(planes[2].buffer, planes[2].rowStride, planes[2].pixelStride, uvW, uvH, slot.vBytes)
            slot.width = w
            slot.height = h
            slot.timestampNs = image.timestamp
            slot.iso = iso
            slot.exposureTimeNs = exposureTimeNs
            slot.valid = true
            writeCursor = (writeCursor + 1) % slots.size
        }
    }

    fun clear() {
        synchronized(lock) {
            for (slot in slots) {
                slot.valid = false
                slot.width = 0
                slot.height = 0
                slot.yBytes = ByteArray(0)
                slot.uBytes = ByteArray(0)
                slot.vBytes = ByteArray(0)
            }
            writeCursor = 0
        }
    }
}

data class BurstSpilledFrameMeta(
    val index: Int,
    val file: File,
    val width: Int,
    val height: Int,
    val timestampNs: Long,
    val relativeExposure: Float,
    val sharpnessScore: Float,
    val highlightClipFraction: Float,
    val isLinear16: Boolean
)

/**
 * Constant-memory streaming burst frame spiller. Each incoming `Camera2` [Image] (`YUV_420_888`
 * or `RAW_SENSOR` decoded via `DngCreator` -> `LibRawSensorDecoder.decodeLinear16`) is packed
 * sequentially into a compact binary file (`frame_00.1337bf` .. `frame_23.1337bf`) using one
 * reusable scratch buffer while computing Laplacian sharpness and highlight clipping on the fly.
 *
 * Callers close [Image] immediately in `finally` before requesting the next frame, guaranteeing
 * multiple uncompressed frames never sit in JVM heap simultaneously. [close] / [abort] deletes the
 * entire session directory deterministically.
 */
class BurstStreamingSpillStore(
    cacheRoot: File,
    sessionId: String
) : Closeable {

    val sessionDir: File = File(cacheRoot, "procam_burst_$sessionId")
    private val closed = AtomicBoolean(false)
    private val frameMetas = ArrayList<BurstSpilledFrameMeta>(16)

    // Single reusable row/plane scratch buffers kept across the sequential capture loop.
    private var yScratch = ByteArray(0)
    private var uScratch = ByteArray(0)
    private var vScratch = ByteArray(0)
    private var rowLumaPrev = FloatArray(0)
    private var rowLumaCurr = FloatArray(0)
    private var rowLumaNext = FloatArray(0)

    init {
        sessionDir.mkdirs()
    }

    val frameCount: Int
        @Synchronized get() = frameMetas.size

    @Synchronized
    fun snapshotMetas(): List<BurstSpilledFrameMeta> = frameMetas.toList()

    /**
     * Spills a `YUV_420_888` [Image] into a compact 8-bit tight planar record on disk while
     * computing Laplacian variance sharpness and highlight clipping in one streaming pass.
     */
    @Synchronized
    fun spillYuvImage(
        image: Image,
        relativeExposure: Float,
        maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE
    ): BurstSpilledFrameMeta {
        check(!closed.get()) { "BurstStreamingSpillStore already closed." }
        val planes = image.planes
        if (planes.size < 3) throw IOException("Expected 3 YUV_420_888 planes.")

        val srcW = image.width
        val srcH = image.height
        val step = computeSubsampleStep(srcW, srcH, maxLongEdgePx)
        val outW = (srcW / step).coerceAtLeast(16)
        val outH = (srcH / step).coerceAtLeast(16)
        val uvW = (outW + 1) ushr 1
        val uvH = (outH + 1) ushr 1
        val yLen = outW * outH
        val uvLen = uvW * uvH

        if (yScratch.size < yLen) yScratch = ByteArray(yLen)
        if (uScratch.size < uvLen) uScratch = ByteArray(uvLen)
        if (vScratch.size < uvLen) vScratch = ByteArray(uvLen)

        copySubsampledPlane(planes[0].buffer, planes[0].rowStride, planes[0].pixelStride, srcW, srcH, outW, outH, step, yScratch)
        copySubsampledPlane(planes[1].buffer, planes[1].rowStride, planes[1].pixelStride, (srcW + 1) ushr 1, (srcH + 1) ushr 1, uvW, uvH, step, uScratch)
        copySubsampledPlane(planes[2].buffer, planes[2].rowStride, planes[2].pixelStride, (srcW + 1) ushr 1, (srcH + 1) ushr 1, uvW, uvH, step, vScratch)

        val (sharpness, clipped) = computeSharpnessAndClipFromY8(yScratch, outW, outH)
        val idx = frameMetas.size
        val outFile = File(sessionDir, String.format(Locale.US, "frame_%02d.1337bf", idx))

        DataOutputStream(BufferedOutputStream(FileOutputStream(outFile), IO_BUF_BYTES)).use { out ->
            out.writeInt(MAGIC_YUV8)
            out.writeInt(outW)
            out.writeInt(outH)
            out.writeLong(image.timestamp)
            out.writeFloat(relativeExposure)
            out.write(yScratch, 0, yLen)
            out.write(uScratch, 0, uvLen)
            out.write(vScratch, 0, uvLen)
        }

        val meta = BurstSpilledFrameMeta(
            index = idx,
            file = outFile,
            width = outW,
            height = outH,
            timestampNs = image.timestamp,
            relativeExposure = relativeExposure,
            sharpnessScore = sharpness,
            highlightClipFraction = clipped,
            isLinear16 = false
        )
        frameMetas.add(meta)
        return meta
    }

    /**
     * Spills a `RAW_SENSOR` frame through `DngCreator` -> `LibRawSensorDecoder.decodeLinear16`
     * into a compact linear 16-bit RGB record (`frame_XX.1337bf`), deleting the temporary DNG
     * immediately in `finally`.
     */
    @Synchronized
    fun spillRawImage(
        image: Image,
        characteristics: CameraCharacteristics,
        captureResult: TotalCaptureResult,
        relativeExposure: Float,
        maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE
    ): BurstSpilledFrameMeta? {
        if (image.format != ImageFormat.RAW_SENSOR) return null
        check(!closed.get()) { "BurstStreamingSpillStore already closed." }
        val idx = frameMetas.size
        val tempDng = File(sessionDir, String.format(Locale.US, "tmp_%02d.dng", idx))
        try {
            DngCreator(characteristics, captureResult).use { dng ->
                BufferedOutputStream(FileOutputStream(tempDng), IO_BUF_BYTES).use { out ->
                    dng.writeImage(out, image)
                }
            }
            val (_, decoded) = LibRawSensorDecoder.decodeLinear16(
                rawFile = tempDng,
                isPreview = false,
                maxDimensionPx = maxLongEdgePx,
                wbMode = LibRawSensorDecoder.WB_AS_SHOT,
                highlightMode = LibRawSensorDecoder.HIGHLIGHT_UNCLIP
            ) ?: return null

            val w = decoded.width
            val h = decoded.height
            val src = decoded.rgb16Interleaved
            val outFile = File(sessionDir, String.format(Locale.US, "frame_%02d.1337bf", idx))

            var clipped = 0L
            val total = w.toLong() * h.toLong()
            val rowOut = ByteArray(w * 6)
            DataOutputStream(BufferedOutputStream(FileOutputStream(outFile), IO_BUF_BYTES)).use { out ->
                out.writeInt(MAGIC_RGB16)
                out.writeInt(w)
                out.writeInt(h)
                out.writeLong(image.timestamp)
                out.writeFloat(relativeExposure)
                var sIdx = 0
                for (y in 0 until h) {
                    var bIdx = 0
                    for (x in 0 until w) {
                        val r = src[sIdx++].toInt() and 0xFFFF
                        val g = src[sIdx++].toInt() and 0xFFFF
                        val b = src[sIdx++].toInt() and 0xFFFF
                        if (r >= 64200 || g >= 64200 || b >= 64200) clipped++
                        rowOut[bIdx++] = (r and 0xFF).toByte()
                        rowOut[bIdx++] = ((r ushr 8) and 0xFF).toByte()
                        rowOut[bIdx++] = (g and 0xFF).toByte()
                        rowOut[bIdx++] = ((g ushr 8) and 0xFF).toByte()
                        rowOut[bIdx++] = (b and 0xFF).toByte()
                        rowOut[bIdx++] = ((b ushr 8) and 0xFF).toByte()
                    }
                    out.write(rowOut)
                }
            }
            val sharpness = computeSharpnessFromLinear16(src, w, h)
            val meta = BurstSpilledFrameMeta(
                index = idx,
                file = outFile,
                width = w,
                height = h,
                timestampNs = image.timestamp,
                relativeExposure = relativeExposure,
                sharpnessScore = sharpness,
                highlightClipFraction = (clipped.toFloat() / total.coerceAtLeast(1L).toFloat()),
                isLinear16 = true
            )
            frameMetas.add(meta)
            return meta
        } finally {
            tempDng.delete()
        }
    }

    /**
     * Loads a spilled frame into [reusableRgb] (allocating only if null or dimensions differ).
     */
    fun readFrameInto(index: Int, reusableRgb: PlanarRgbFrame? = null): PlanarRgbFrame {
        val meta = synchronized(this) { frameMetas.getOrNull(index) }
            ?: throw IOException("Burst frame $index missing.")
        return readHorizontalStrip(meta, startRow = 0, rowCount = meta.height, reusableRgb = reusableRgb)
    }

    /**
     * Reads only rows `[startRow, startRow + rowCount)` from frame [index] so `48 MP` Drizzle
     * and `24`-frame Astro median stacking stay bounded in memory.
     */
    fun readHorizontalStrip(
        index: Int,
        startRow: Int,
        rowCount: Int,
        reusableRgb: PlanarRgbFrame? = null
    ): PlanarRgbFrame {
        val meta = synchronized(this) { frameMetas.getOrNull(index) }
            ?: throw IOException("Burst frame $index missing.")
        return readHorizontalStrip(meta, startRow, rowCount, reusableRgb)
    }

    private fun readHorizontalStrip(
        meta: BurstSpilledFrameMeta,
        startRow: Int,
        rowCount: Int,
        reusableRgb: PlanarRgbFrame?
    ): PlanarRgbFrame {
        DataInputStream(BufferedInputStream(FileInputStream(meta.file), IO_BUF_BYTES)).use { inp ->
            val magic = inp.readInt()
            val w = inp.readInt()
            val h = inp.readInt()
            val ts = inp.readLong()
            val relExp = inp.readFloat()
            val safeStart = startRow.coerceIn(0, h - 1)
            val safeRows = rowCount.coerceIn(1, h - safeStart)
            val pxCount = w * safeRows

            val dst = if (reusableRgb != null && reusableRgb.width == w && reusableRgb.height == safeRows) {
                reusableRgb
            } else {
                PlanarRgbFrame(w, safeRows, FloatArray(pxCount), FloatArray(pxCount), FloatArray(pxCount), ts, relExp, magic == MAGIC_RGB16)
            }

            if (magic == MAGIC_RGB16) {
                skipFully(inp, safeStart.toLong() * w * 6L)
                val rowBytes = ByteArray(w * 6)
                val inv = 1.0f / 65535.0f
                for (ry in 0 until safeRows) {
                    inp.readFully(rowBytes)
                    val dstOff = ry * w
                    var bIdx = 0
                    for (x in 0 until w) {
                        val r = ((rowBytes[bIdx].toInt() and 0xFF) or ((rowBytes[bIdx + 1].toInt() and 0xFF) shl 8)) * inv
                        val g = ((rowBytes[bIdx + 2].toInt() and 0xFF) or ((rowBytes[bIdx + 3].toInt() and 0xFF) shl 8)) * inv
                        val b = ((rowBytes[bIdx + 4].toInt() and 0xFF) or ((rowBytes[bIdx + 5].toInt() and 0xFF) shl 8)) * inv
                        bIdx += 6
                        dst.r[dstOff + x] = r
                        dst.g[dstOff + x] = g
                        dst.b[dstOff + x] = b
                    }
                }
                return dst.copy(timestampNs = ts, relativeExposure = relExp, isLinear16Source = true)
            } else {
                val uvW = (w + 1) ushr 1
                val uvH = (h + 1) ushr 1
                val yStrip = ByteArray(w * safeRows)
                skipFully(inp, safeStart.toLong() * w)
                inp.readFully(yStrip)
                val remainingY = (h - (safeStart + safeRows)).toLong() * w
                skipFully(inp, remainingY)

                val uvStart = safeStart ushr 1
                val uvRows = (((safeStart + safeRows) + 1) ushr 1) - uvStart
                val uvStripLen = uvW * uvRows.coerceAtLeast(1)
                val uStrip = ByteArray(uvStripLen)
                val vStrip = ByteArray(uvStripLen)
                skipFully(inp, uvStart.toLong() * uvW)
                inp.readFully(uStrip)
                val remainingU = (uvH - (uvStart + uvRows)).toLong() * uvW
                skipFully(inp, remainingU)
                skipFully(inp, uvStart.toLong() * uvW)
                inp.readFully(vStrip)

                val inv255 = 1f / 255f
                for (ry in 0 until safeRows) {
                    val absY = safeStart + ry
                    val uvRow = ((absY ushr 1) - uvStart).coerceIn(0, uvRows - 1)
                    val uvOff = uvRow * uvW
                    val dstOff = ry * w
                    for (x in 0 until w) {
                        val yv = yStrip[dstOff + x].toInt() and 0xFF
                        val uvCol = (x ushr 1).coerceIn(0, uvW - 1)
                        val uv = (uStrip[uvOff + uvCol].toInt() and 0xFF) - 128
                        val vv = (vStrip[uvOff + uvCol].toInt() and 0xFF) - 128
                        val yS = if (yv > 16) 298 * (yv - 16) else 0
                        val ri = ((yS + 409 * vv + 128) shr 8).coerceIn(0, 255)
                        val gi = ((yS - 100 * uv - 208 * vv + 128) shr 8).coerceIn(0, 255)
                        val bi = ((yS + 516 * uv + 128) shr 8).coerceIn(0, 255)
                        dst.r[dstOff + x] = ri * inv255
                        dst.g[dstOff + x] = gi * inv255
                        dst.b[dstOff + x] = bi * inv255
                    }
                }
                return dst.copy(timestampNs = ts, relativeExposure = relExp, isLinear16Source = false)
            }
        }
    }

    fun abort() {
        close()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(this) {
            frameMetas.clear()
            yScratch = ByteArray(0)
            uScratch = ByteArray(0)
            vScratch = ByteArray(0)
            rowLumaPrev = FloatArray(0)
            rowLumaCurr = FloatArray(0)
            rowLumaNext = FloatArray(0)
        }
        runCatching { sessionDir.deleteRecursively() }
    }

    private fun computeSharpnessAndClipFromY8(yBytes: ByteArray, w: Int, h: Int): Pair<Float, Float> {
        var clipped = 0L
        val total = w.toLong() * h.toLong()
        var sum = 0.0
        var sumSq = 0.0
        var count = 0L
        for (i in 0 until w * h) {
            if ((yBytes[i].toInt() and 0xFF) >= 248) clipped++
        }
        val step = maxOf(1, min(w, h) / 240)
        var y = 1
        while (y < h - 1) {
            val row = y * w
            var x = 1
            while (x < w - 1) {
                val c = yBytes[row + x].toInt() and 0xFF
                if (c < 248) {
                    val lap = -4 * c +
                        (yBytes[row + x - 1].toInt() and 0xFF) +
                        (yBytes[row + x + 1].toInt() and 0xFF) +
                        (yBytes[row - w + x].toInt() and 0xFF) +
                        (yBytes[row + w + x].toInt() and 0xFF)
                    val lf = lap / 255.0
                    sum += lf
                    sumSq += lf * lf
                    count++
                }
                x += step
            }
            y += step
        }
        val variance = if (count > 0L) {
            val mean = sum / count
            ((sumSq / count) - mean * mean).coerceAtLeast(0.0).toFloat()
        } else 0f
        return variance to (clipped.toFloat() / total.coerceAtLeast(1L).toFloat())
    }

    private fun computeSharpnessFromLinear16(rgb16: ShortArray, w: Int, h: Int): Float {
        var sum = 0.0
        var sumSq = 0.0
        var count = 0L
        val step = maxOf(1, min(w, h) / 240)
        val inv = 1.0 / 65535.0
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val gC = (rgb16[(y * w + x) * 3 + 1].toInt() and 0xFFFF) * inv
                if (gC < 0.96) {
                    val gL = (rgb16[(y * w + x - 1) * 3 + 1].toInt() and 0xFFFF) * inv
                    val gR = (rgb16[(y * w + x + 1) * 3 + 1].toInt() and 0xFFFF) * inv
                    val gU = (rgb16[((y - 1) * w + x) * 3 + 1].toInt() and 0xFFFF) * inv
                    val gD = (rgb16[((y + 1) * w + x) * 3 + 1].toInt() and 0xFFFF) * inv
                    val lap = -4.0 * gC + gL + gR + gU + gD
                    sum += lap
                    sumSq += lap * lap
                    count++
                }
                x += step
            }
            y += step
        }
        if (count <= 0L) return 0f
        val mean = sum / count
        return ((sumSq / count) - mean * mean).coerceAtLeast(0.0).toFloat()
    }

    companion object {
        private const val MAGIC_YUV8 = 0x31333759 // "137Y"
        private const val MAGIC_RGB16 = 0x31333752 // "137R"
        private const val IO_BUF_BYTES = 64 * 1024
        const val DEFAULT_MAX_LONG_EDGE = 4032

        private fun computeSubsampleStep(srcW: Int, srcH: Int, maxLongEdgePx: Int): Int {
            val longest = maxOf(srcW, srcH)
            return if (longest <= maxLongEdgePx || maxLongEdgePx <= 0) 1 else (longest + maxLongEdgePx - 1) / maxLongEdgePx
        }

        private fun skipFully(inp: DataInputStream, bytes: Long) {
            var remaining = bytes
            while (remaining > 0L) {
                val skipped = inp.skip(remaining)
                if (skipped <= 0L) {
                    if (inp.read() < 0) return
                    remaining--
                } else {
                    remaining -= skipped
                }
            }
        }
    }
}

private fun copyTightPlane(
    buf: ByteBuffer,
    rowStride: Int,
    pixelStride: Int,
    width: Int,
    height: Int,
    out: ByteArray
) {
    val limit = buf.limit()
    var dst = 0
    for (y in 0 until height) {
        val rowOff = y * rowStride
        if (pixelStride == 1 && rowOff + width <= limit) {
            buf.position(rowOff)
            buf.get(out, dst, width)
            dst += width
        } else {
            for (x in 0 until width) {
                val idx = rowOff + x * pixelStride
                out[dst++] = if (idx in 0 until limit) buf.get(idx) else 0
            }
        }
    }
}

private fun copySubsampledPlane(
    buf: ByteBuffer,
    rowStride: Int,
    pixelStride: Int,
    srcW: Int,
    srcH: Int,
    outW: Int,
    outH: Int,
    step: Int,
    out: ByteArray
) {
    val limit = buf.limit()
    var dst = 0
    for (oy in 0 until outH) {
        val sy = (oy * step).coerceAtMost(srcH - 1)
        val rowOff = sy * rowStride
        if (step == 1 && pixelStride == 1 && rowOff + outW <= limit) {
            buf.position(rowOff)
            buf.get(out, dst, outW)
            dst += outW
        } else {
            for (ox in 0 until outW) {
                val sx = (ox * step).coerceAtMost(srcW - 1)
                val idx = rowOff + sx * pixelStride
                out[dst++] = if (idx in 0 until limit) buf.get(idx) else 0
            }
        }
    }
}
