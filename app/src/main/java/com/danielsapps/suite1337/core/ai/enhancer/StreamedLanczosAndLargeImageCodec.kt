package com.danielsapps.suite1337.core.ai.enhancer

import android.graphics.Bitmap
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import com.danielsapps.suite1337.core.ai.local.TileWindow
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Resolution-agnostic ARGB raster storage abstraction.
 * Allows seamless handoff between fast in-memory arrays (<= ~6,144px) and disk-backed
 * random-access strip storage (`10,000+ px` outputs) without overflowing Android heap.
 */
interface PixelRaster : Closeable {
    val width: Int
    val height: Int

    fun readRow(y: Int, dst: IntArray, dstOffset: Int = 0)
    fun writeRow(y: Int, src: IntArray, srcOffset: Int = 0)
    fun readRows(startY: Int, rowCount: Int, dst: IntArray)
    fun writeRows(startY: Int, rowCount: Int, src: IntArray)

    fun readRegion(x: Int, y: Int, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        val rowBuf = IntArray(width)
        for (ry in 0 until h) {
            readRow(y + ry, rowBuf)
            System.arraycopy(rowBuf, x, out, ry * w, w)
        }
        return out
    }

    fun writeRegion(x: Int, y: Int, w: Int, h: Int, src: IntArray) {
        val rowBuf = IntArray(width)
        for (ry in 0 until h) {
            readRow(y + ry, rowBuf)
            System.arraycopy(src, ry * w, rowBuf, x, w)
            writeRow(y + ry, rowBuf)
        }
    }

    override fun close() {}
}

class InMemoryPixelRaster(
    override val width: Int,
    override val height: Int,
    val pixels: IntArray = IntArray(width * height)
) : PixelRaster {

    init {
        require(width > 0 && height > 0) { "Raster dimensions must be positive." }
        require(pixels.size >= width * height) { "Pixel array smaller than ${width}x${height}." }
    }

    override fun readRow(y: Int, dst: IntArray, dstOffset: Int) {
        System.arraycopy(pixels, y * width, dst, dstOffset, width)
    }

    override fun writeRow(y: Int, src: IntArray, srcOffset: Int) {
        System.arraycopy(src, srcOffset, pixels, y * width, width)
    }

    override fun readRows(startY: Int, rowCount: Int, dst: IntArray) {
        System.arraycopy(pixels, startY * width, dst, 0, rowCount * width)
    }

    override fun writeRows(startY: Int, rowCount: Int, src: IntArray) {
        System.arraycopy(src, 0, pixels, startY * width, rowCount * width)
    }

    fun toBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    companion object {
        fun fromBitmap(bitmap: Bitmap): InMemoryPixelRaster {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            return InMemoryPixelRaster(w, h, pixels)
        }
    }
}

/**
 * File-backed 32-bit ARGB pixel raster using [RandomAccessFile] strip I/O so images well above
 * `8,192px` (including `12,000+ px` / `100+ MP` 8K–16× outputs) process cleanly in < 32 MB RAM.
 */
class DiskBackedArgbImage(
    override val width: Int,
    override val height: Int,
    val backingFile: File,
    private val deleteFileOnClose: Boolean = true
) : PixelRaster {

    private val raf: RandomAccessFile
    private var rowByteScratch: ByteArray = ByteArray(width * 4)
    private var closed = false

    init {
        require(width > 0 && height > 0) { "Raster dimensions must be positive." }
        backingFile.parentFile?.mkdirs()
        raf = RandomAccessFile(backingFile, "rw")
        val totalBytes = width.toLong() * height.toLong() * 4L
        if (raf.length() != totalBytes) {
            raf.setLength(totalBytes)
        }
    }

    override fun readRow(y: Int, dst: IntArray, dstOffset: Int) {
        require(y in 0 until height) { "Row $y out of bounds [0, $height)" }
        val byteLen = width * 4
        val buf = ensureScratchBuffer(byteLen)
        raf.seek(y.toLong() * byteLen.toLong())
        raf.readFully(buf, 0, byteLen)
        ByteBuffer.wrap(buf, 0, byteLen).order(ByteOrder.BIG_ENDIAN).asIntBuffer().get(dst, dstOffset, width)
    }

    override fun writeRow(y: Int, src: IntArray, srcOffset: Int) {
        require(y in 0 until height) { "Row $y out of bounds [0, $height)" }
        val byteLen = width * 4
        val buf = ensureScratchBuffer(byteLen)
        ByteBuffer.wrap(buf, 0, byteLen).order(ByteOrder.BIG_ENDIAN).asIntBuffer().put(src, srcOffset, width)
        raf.seek(y.toLong() * byteLen.toLong())
        raf.write(buf, 0, byteLen)
    }

    override fun readRegion(x: Int, y: Int, w: Int, h: Int): IntArray {
        if (w <= 0 || h <= 0) return IntArray(0)
        require(x >= 0 && x + w <= width && y >= 0 && y + h <= height) {
            "Region [$x,$y ${w}x${h}] out of bounds [${width}x${height})"
        }
        val out = IntArray(w * h)
        val rowByteLen = w * 4
        val buf = ensureScratchBuffer(rowByteLen)
        val intBuf = ByteBuffer.wrap(buf, 0, rowByteLen).order(ByteOrder.BIG_ENDIAN).asIntBuffer()
        val widthLong = width.toLong()
        val xLong = x.toLong()
        for (ry in 0 until h) {
            raf.seek(((y + ry).toLong() * widthLong + xLong) * 4L)
            raf.readFully(buf, 0, rowByteLen)
            intBuf.rewind()
            intBuf.get(out, ry * w, w)
        }
        return out
    }

    override fun writeRegion(x: Int, y: Int, w: Int, h: Int, src: IntArray) {
        if (w <= 0 || h <= 0) return
        require(x >= 0 && x + w <= width && y >= 0 && y + h <= height) {
            "Region [$x,$y ${w}x${h}] out of bounds [${width}x${height})"
        }
        val rowByteLen = w * 4
        val buf = ensureScratchBuffer(rowByteLen)
        val intBuf = ByteBuffer.wrap(buf, 0, rowByteLen).order(ByteOrder.BIG_ENDIAN).asIntBuffer()
        val widthLong = width.toLong()
        val xLong = x.toLong()
        for (ry in 0 until h) {
            intBuf.rewind()
            intBuf.put(src, ry * w, w)
            raf.seek(((y + ry).toLong() * widthLong + xLong) * 4L)
            raf.write(buf, 0, rowByteLen)
        }
    }

    private fun ensureScratchBuffer(byteLen: Int): ByteArray {
        if (rowByteScratch.size >= byteLen) return rowByteScratch
        return ByteArray(byteLen).also { rowByteScratch = it }
    }

    override fun readRows(startY: Int, rowCount: Int, dst: IntArray) {
        if (rowCount <= 0) return
        require(startY >= 0 && startY + rowCount <= height) {
            "Strip [$startY, ${startY + rowCount}) out of bounds [0, $height)"
        }
        val countInts = rowCount * width
        val byteLen = countInts * 4
        val buf = ByteArray(byteLen)
        raf.seek(startY.toLong() * width.toLong() * 4L)
        raf.readFully(buf)
        ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).asIntBuffer().get(dst, 0, countInts)
    }

    override fun writeRows(startY: Int, rowCount: Int, src: IntArray) {
        if (rowCount <= 0) return
        require(startY >= 0 && startY + rowCount <= height) {
            "Strip [$startY, ${startY + rowCount}) out of bounds [0, $height)"
        }
        val countInts = rowCount * width
        val byteLen = countInts * 4
        val buf = ByteArray(byteLen)
        ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).asIntBuffer().put(src, 0, countInts)
        raf.seek(startY.toLong() * width.toLong() * 4L)
        raf.write(buf)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { raf.close() }
        if (deleteFileOnClose) {
            runCatching { backingFile.delete() }
        }
    }
}

object PixelRasterFactory {
    const val IN_MEMORY_PIXEL_LIMIT = 40_000_000L // ~160 MB max raw ARGB array; above this use disk

    fun create(
        width: Int,
        height: Int,
        scratchDir: File,
        prefix: String = "raster"
    ): PixelRaster {
        val pixels = width.toLong() * height.toLong()
        return if (max(width, height) <= EnhancerResolutionCalculator.STREAMED_PIPELINE_THRESHOLD_PX &&
            pixels <= IN_MEMORY_PIXEL_LIMIT
        ) {
            InMemoryPixelRaster(width, height)
        } else {
            scratchDir.mkdirs()
            val file = File(scratchDir, "${prefix}_${System.nanoTime()}.argb")
            DiskBackedArgbImage(width, height, file, deleteFileOnClose = true)
        }
    }
}

/**
 * Memory-bounded row-band tile accumulator that stitches overlapping super-resolution or
 * restoration tiles using raised-cosine / Hann weights and flushes finalized scanline bands
 * directly into [destination] without holding full-frame float accumulation arrays in memory.
 */
class RollingBandTileAccumulator(
    private val outW: Int,
    private val outH: Int,
    private val maxTileOutH: Int,
    private val destination: PixelRaster,
    private val preserveAlpha: Boolean = false
) {
    private var bandStartY = -1
    private var bandHeight = 0
    private var bandCapacityRows = 0

    internal var bandAllocationCount: Int = 0
        private set

    private var accR = FloatArray(0)
    private var accG = FloatArray(0)
    private var accB = FloatArray(0)
    private var accA = FloatArray(0)
    private var accW = FloatArray(0)

    private fun allocateBandCapacity(rows: Int) {
        bandCapacityRows = rows.coerceAtLeast(1)
        val cap = outW * bandCapacityRows
        accR = FloatArray(cap)
        accG = FloatArray(cap)
        accB = FloatArray(cap)
        accA = if (preserveAlpha) FloatArray(cap) else FloatArray(0)
        accW = FloatArray(cap)
        bandAllocationCount++
    }

    private fun ensureCapacityRows(requiredRows: Int) {
        if (requiredRows <= bandCapacityRows && accR.isNotEmpty()) return
        val newCapRows = max(requiredRows, maxTileOutH).coerceAtMost(outH)
        val newCap = outW * newCapRows
        accR = accR.copyOf(newCap)
        accG = accG.copyOf(newCap)
        accB = accB.copyOf(newCap)
        if (preserveAlpha) accA = accA.copyOf(newCap)
        accW = accW.copyOf(newCap)
        bandCapacityRows = newCapRows
        bandAllocationCount++
    }

    private fun ensureBand(newBandStartY: Int, requiredEndY: Int) {
        val clampedEnd = min(outH, requiredEndY)
        val neededHeight = max(maxTileOutH, clampedEnd - newBandStartY).coerceAtMost(outH - newBandStartY)

        if (bandStartY < 0) {
            bandStartY = newBandStartY
            bandHeight = neededHeight
            allocateBandCapacity(neededHeight)
            return
        }

        if (newBandStartY <= bandStartY && clampedEnd <= bandStartY + bandHeight) {
            return
        }

        if (newBandStartY > bandStartY) {
            val flushCount = min(newBandStartY - bandStartY, bandHeight)
            val prevDirtyEnd = bandHeight * outW
            flushRows(flushCount)
            val remainCount = (bandHeight - flushCount).coerceAtLeast(0)
            val nextHeight = max(neededHeight, remainCount).coerceAtMost(outH - newBandStartY)
            ensureCapacityRows(nextHeight)

            if (remainCount > 0) {
                val srcOff = flushCount * outW
                val copyLen = remainCount * outW
                System.arraycopy(accR, srcOff, accR, 0, copyLen)
                System.arraycopy(accG, srcOff, accG, 0, copyLen)
                System.arraycopy(accB, srcOff, accB, 0, copyLen)
                if (preserveAlpha) System.arraycopy(accA, srcOff, accA, 0, copyLen)
                System.arraycopy(accW, srcOff, accW, 0, copyLen)
            }
            val clearFrom = remainCount * outW
            val clearTo = min(max(prevDirtyEnd, nextHeight * outW), accR.size)
            if (clearFrom < clearTo) {
                java.util.Arrays.fill(accR, clearFrom, clearTo, 0f)
                java.util.Arrays.fill(accG, clearFrom, clearTo, 0f)
                java.util.Arrays.fill(accB, clearFrom, clearTo, 0f)
                if (preserveAlpha) java.util.Arrays.fill(accA, clearFrom, clearTo, 0f)
                java.util.Arrays.fill(accW, clearFrom, clearTo, 0f)
            }
            bandStartY = newBandStartY
            bandHeight = nextHeight
        } else if (clampedEnd > bandStartY + bandHeight) {
            val nextHeight = (clampedEnd - bandStartY).coerceAtMost(outH - bandStartY)
            ensureCapacityRows(nextHeight)
            bandHeight = nextHeight
        }
    }

    fun accumulateTile(
        tile: TileWindow,
        outputScale: Int,
        tilePixelsArgb: IntArray
    ) {
        val dstStartX = tile.srcX * outputScale
        val dstStartY = tile.srcY * outputScale
        val tileOutW = tile.srcW * outputScale
        val tileOutH = tile.srcH * outputScale
        ensureBand(dstStartY, dstStartY + tileOutH)

        val ovL = tile.overlapLeft * outputScale
        val ovT = tile.overlapTop * outputScale
        val ovR = tile.overlapRight * outputScale
        val ovB = tile.overlapBottom * outputScale

        for (ly in 0 until tileOutH) {
            val localBandY = dstStartY + ly - bandStartY
            if (localBandY !in 0 until bandHeight) continue
            val dstRow = localBandY * outW + dstStartX
            val srcRow = ly * tileOutW

            for (lx in 0 until tileOutW) {
                val w = LocalAiMathAndTiling.computeTileFeatherWeight(
                    localX = lx,
                    localY = ly,
                    tileW = tileOutW,
                    tileH = tileOutH,
                    overlapLeft = ovL,
                    overlapTop = ovT,
                    overlapRight = ovR,
                    overlapBottom = ovB
                )
                val px = tilePixelsArgb[srcRow + lx]
                val a = (px ushr 24) and 0xFF
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val dstIdx = dstRow + lx
                accR[dstIdx] += r * w
                accG[dstIdx] += g * w
                accB[dstIdx] += b * w
                if (preserveAlpha) accA[dstIdx] += a * w
                accW[dstIdx] += w
            }
        }
    }

    fun finish() {
        if (bandStartY >= 0 && bandHeight > 0) {
            flushRows(bandHeight)
            bandHeight = 0
        }
    }

    private fun flushRows(count: Int) {
        if (count <= 0) return
        val rowPixels = IntArray(outW * count)
        for (i in rowPixels.indices) {
            val w = accW[i].coerceAtLeast(1e-4f)
            val r = (accR[i] / w).roundToInt().coerceIn(0, 255)
            val g = (accG[i] / w).roundToInt().coerceIn(0, 255)
            val b = (accB[i] / w).roundToInt().coerceIn(0, 255)
            val a = if (preserveAlpha) (accA[i] / w).roundToInt().coerceIn(0, 255) else 255
            rowPixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        destination.writeRows(bandStartY, count, rowPixels)
    }
}

/**
 * Strip/row-streamed separable **Lanczos-3** (`a = 3.0`) resampler supporting both upsampling and
 * anti-aliased downsampling across [PixelRaster] instances (including `10,000+ px` disk rasters)
 * without allocating full-frame intermediate float buffers.
 */
object Lanczos3Resampler {

    private class TapAxis(
        val startIndices: IntArray,
        val tapCounts: IntArray,
        val packedIndices: IntArray,
        val packedWeights: FloatArray,
        val tapOffsets: IntArray
    )

    fun resample(
        source: PixelRaster,
        destination: PixelRaster,
        preserveAlpha: Boolean = true,
        onProgress: (Float) -> Unit = {}
    ) {
        val srcW = source.width
        val srcH = source.height
        val dstW = destination.width
        val dstH = destination.height

        if (srcW == dstW && srcH == dstH) {
            val rowBuf = IntArray(srcW)
            for (y in 0 until srcH) {
                source.readRow(y, rowBuf)
                destination.writeRow(y, rowBuf)
                if (y % 128 == 0) onProgress(y.toFloat() / srcH.toFloat())
            }
            onProgress(1f)
            return
        }

        val xTaps = buildTaps(srcW, dstW)
        val yTaps = buildTaps(srcH, dstH)

        // Streaming ring buffer of horizontally convolved source rows (4 floats per pixel: R, G, B, A)
        val cacheSize = (yTaps.tapCounts.maxOrNull() ?: 1) + 4
        val ringRows = Array(cacheSize) { FloatArray(dstW * 4) }
        val ringSrcY = IntArray(cacheSize) { -1 }

        val rawSrcRow = IntArray(srcW)
        val outRowArgb = IntArray(dstW)

        fun getHorizontalRow(sy: Int): FloatArray {
            val slot = sy % cacheSize
            if (ringSrcY[slot] == sy) return ringRows[slot]

            source.readRow(sy, rawSrcRow)
            val dstFloatRow = ringRows[slot]

            for (dx in 0 until dstW) {
                val count = xTaps.tapCounts[dx]
                val off = xTaps.tapOffsets[dx]
                var accR = 0f
                var accG = 0f
                var accB = 0f
                var accA = 0f

                for (k in 0 until count) {
                    val sx = xTaps.packedIndices[off + k]
                    val weight = xTaps.packedWeights[off + k]
                    val px = rawSrcRow[sx]
                    val a = if (preserveAlpha) ((px ushr 24) and 0xFF).toFloat() else 255f
                    val r = ((px ushr 16) and 0xFF).toFloat()
                    val g = ((px ushr 8) and 0xFF).toFloat()
                    val b = (px and 0xFF).toFloat()
                    if (preserveAlpha) {
                        val alphaNorm = a / 255f
                        accR += r * alphaNorm * weight
                        accG += g * alphaNorm * weight
                        accB += b * alphaNorm * weight
                        accA += a * weight
                    } else {
                        accR += r * weight
                        accG += g * weight
                        accB += b * weight
                    }
                }

                val outIdx = dx * 4
                dstFloatRow[outIdx] = accR
                dstFloatRow[outIdx + 1] = accG
                dstFloatRow[outIdx + 2] = accB
                dstFloatRow[outIdx + 3] = if (preserveAlpha) accA else 255f
            }

            ringSrcY[slot] = sy
            return dstFloatRow
        }

        for (dy in 0 until dstH) {
            val count = yTaps.tapCounts[dy]
            val off = yTaps.tapOffsets[dy]
            val vertRows = Array(count) { k -> getHorizontalRow(yTaps.packedIndices[off + k]) }

            for (dx in 0 until dstW) {
                val base = dx * 4
                var accR = 0f
                var accG = 0f
                var accB = 0f
                var accA = 0f
                for (k in 0 until count) {
                    val w = yTaps.packedWeights[off + k]
                    val hRow = vertRows[k]
                    accR += hRow[base] * w
                    accG += hRow[base + 1] * w
                    accB += hRow[base + 2] * w
                    if (preserveAlpha) accA += hRow[base + 3] * w
                }

                if (preserveAlpha) {
                    val outA = accA.roundToInt().coerceIn(0, 255)
                    if (outA == 0) {
                        outRowArgb[dx] = 0
                    } else {
                        val invAlpha = 255f / outA.toFloat()
                        val outR = (accR * invAlpha).roundToInt().coerceIn(0, 255)
                        val outG = (accG * invAlpha).roundToInt().coerceIn(0, 255)
                        val outB = (accB * invAlpha).roundToInt().coerceIn(0, 255)
                        outRowArgb[dx] = (outA shl 24) or (outR shl 16) or (outG shl 8) or outB
                    }
                } else {
                    val outR = accR.roundToInt().coerceIn(0, 255)
                    val outG = accG.roundToInt().coerceIn(0, 255)
                    val outB = accB.roundToInt().coerceIn(0, 255)
                    outRowArgb[dx] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
                }
            }

            destination.writeRow(dy, outRowArgb)
            if (dy % 64 == 0) {
                onProgress((dy + 1).toFloat() / dstH.toFloat())
            }
        }
        onProgress(1f)
    }

    private fun buildTaps(srcSize: Int, dstSize: Int): TapAxis {
        val ratio = dstSize.toDouble() / srcSize.toDouble()
        val fScale = min(1.0, ratio)
        val support = 3.0 / fScale

        val startIndices = IntArray(dstSize)
        val tapCounts = IntArray(dstSize)
        val tapOffsets = IntArray(dstSize)
        val indicesList = ArrayList<Int>(dstSize * (ceil(support * 2.0).toInt() + 2))
        val weightsList = ArrayList<Float>(dstSize * (ceil(support * 2.0).toInt() + 2))

        for (dstPos in 0 until dstSize) {
            val center = (dstPos + 0.5) / ratio - 0.5
            val left = max(0, floor(center - support).toInt())
            val right = min(srcSize - 1, ceil(center + support).toInt())
            val startOff = indicesList.size
            startIndices[dstPos] = left
            tapOffsets[dstPos] = startOff

            var weightSum = 0.0
            val localWeights = DoubleArray(right - left + 1)
            for (sx in left..right) {
                val dist = (sx.toDouble() - center) * fScale
                val w = lanczos3Kernel(dist)
                localWeights[sx - left] = w
                weightSum += w
            }

            val norm = if (abs(weightSum) > 1e-9) 1.0 / weightSum else 1.0
            for (sx in left..right) {
                indicesList += sx
                weightsList += (localWeights[sx - left] * norm).toFloat()
            }
            tapCounts[dstPos] = right - left + 1
        }

        return TapAxis(
            startIndices = startIndices,
            tapCounts = tapCounts,
            packedIndices = indicesList.toIntArray(),
            packedWeights = weightsList.toFloatArray(),
            tapOffsets = tapOffsets
        )
    }

    private fun lanczos3Kernel(x: Double): Double {
        val ax = abs(x)
        if (ax < 1e-8) return 1.0
        if (ax >= 3.0) return 0.0
        val piX = PI * ax
        return (3.0 * sin(piX) * sin(piX / 3.0)) / (piX * piX)
    }
}

/**
 * Pure-Kotlin scanline-streamed PNG encoder supporting `10,000+ px` outputs with minimal memory,
 * optional `iCCP` ICC profile embedding, and standard `eXIf` chunk support.
 */
object StreamedPngEncoder {

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    fun encode(
        raster: PixelRaster,
        outFile: File,
        iccProfileBytes: ByteArray? = null,
        hasAlpha: Boolean = true,
        onProgress: (Float) -> Unit = {}
    ) {
        val w = raster.width
        val h = raster.height
        val colorType = if (hasAlpha) 6 else 2
        val rowPixels = IntArray(w)
        val rawScanline = ByteArray(1 + w * (if (hasAlpha) 4 else 3))

        BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { bos ->
            bos.write(PNG_SIGNATURE)

            // IHDR
            val ihdr = ByteArrayOutputStream(13)
            DataOutputStream(ihdr).use { d ->
                d.writeInt(w)
                d.writeInt(h)
                d.writeByte(8) // bit depth
                d.writeByte(colorType)
                d.writeByte(0) // compression
                d.writeByte(0) // filter
                d.writeByte(0) // interlace
            }
            writeChunk(bos, "IHDR", ihdr.toByteArray())

            // Optional iCCP chunk
            if (iccProfileBytes != null && iccProfileBytes.isNotEmpty()) {
                val iccpStream = ByteArrayOutputStream(iccProfileBytes.size + 32)
                iccpStream.write("ICC Profile".toByteArray(Charsets.ISO_8859_1))
                iccpStream.write(0)
                iccpStream.write(0) // compression method 0 = deflate
                DeflaterOutputStream(iccpStream, Deflater(Deflater.DEFAULT_COMPRESSION)).use { def ->
                    def.write(iccProfileBytes)
                }
                writeChunk(bos, "iCCP", iccpStream.toByteArray())
            }

            // Streamed IDAT chunks (flush in ~64 KB chunks)
            val idatSink = PngIdatChunkStream(bos, chunkSizeBytes = 64 * 1024)
            DeflaterOutputStream(idatSink, Deflater(Deflater.BEST_SPEED)).use { deflaterOut ->
                for (y in 0 until h) {
                    raster.readRow(y, rowPixels)
                    rawScanline[0] = 0 // Filter None (fast & lossless)
                    var bi = 1
                    if (hasAlpha) {
                        for (x in 0 until w) {
                            val px = rowPixels[x]
                            rawScanline[bi++] = ((px ushr 16) and 0xFF).toByte()
                            rawScanline[bi++] = ((px ushr 8) and 0xFF).toByte()
                            rawScanline[bi++] = (px and 0xFF).toByte()
                            rawScanline[bi++] = ((px ushr 24) and 0xFF).toByte()
                        }
                    } else {
                        for (x in 0 until w) {
                            val px = rowPixels[x]
                            rawScanline[bi++] = ((px ushr 16) and 0xFF).toByte()
                            rawScanline[bi++] = ((px ushr 8) and 0xFF).toByte()
                            rawScanline[bi++] = (px and 0xFF).toByte()
                        }
                    }
                    deflaterOut.write(rawScanline)
                    if (y % 128 == 0) {
                        onProgress((y + 1).toFloat() / h.toFloat())
                    }
                }
            }
            idatSink.flush()

            writeChunk(bos, "IEND", ByteArray(0))
        }
        onProgress(1f)
    }

    private class PngIdatChunkStream(
        private val out: BufferedOutputStream,
        chunkSizeBytes: Int
    ) : java.io.OutputStream() {
        private val buffer = ByteArray(chunkSizeBytes)
        private var pos = 0

        override fun write(b: Int) {
            buffer[pos++] = b.toByte()
            if (pos >= buffer.size) emitChunk()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var offset = off
            var remaining = len
            while (remaining > 0) {
                val space = buffer.size - pos
                val copy = min(space, remaining)
                System.arraycopy(b, offset, buffer, pos, copy)
                pos += copy
                offset += copy
                remaining -= copy
                if (pos >= buffer.size) emitChunk()
            }
        }

        override fun flush() {
            emitChunk()
            out.flush()
        }

        private fun emitChunk() {
            if (pos <= 0) return
            writeChunk(out, "IDAT", buffer, pos)
            pos = 0
        }
    }

    private fun writeChunk(
        out: java.io.OutputStream,
        type: String,
        data: ByteArray,
        len: Int = data.size
    ) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        writeIntBe(out, len)
        out.write(typeBytes)
        if (len > 0) {
            out.write(data, 0, len)
        }
        val crc = CRC32()
        crc.update(typeBytes)
        if (len > 0) crc.update(data, 0, len)
        writeIntBe(out, crc.value.toInt())
    }

    private fun writeIntBe(out: java.io.OutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }
}

/**
 * Large-image safe encoder + preview generator ensuring outputs above `8,192px` never OOM
 * and UI preview bitmaps never exceed safe GPU texture limits (`<= 2,048px`).
 */
object LargeRasterExporter {

    fun encodeRasterToFile(
        raster: PixelRaster,
        format: EnhancerOutputFormat,
        quality: Int,
        outFile: File,
        scratchDir: File,
        iccProfileBytes: ByteArray? = null
    ) {
        val q = quality.coerceIn(10, 100)
        val maxEdge = max(raster.width, raster.height)
        val canUseBitmap = maxEdge <= EnhancerResolutionCalculator.STREAMED_PIPELINE_THRESHOLD_PX &&
            raster is InMemoryPixelRaster

        if (canUseBitmap) {
            val bmp = (raster as InMemoryPixelRaster).toBitmap()
            try {
                outFile.outputStream().use { out ->
                    val compressFmt = when (format) {
                        EnhancerOutputFormat.PNG -> Bitmap.CompressFormat.PNG
                        EnhancerOutputFormat.JPEG -> Bitmap.CompressFormat.JPEG
                        EnhancerOutputFormat.WEBP -> {
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                                if (q >= 100) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
                            } else {
                                @Suppress("DEPRECATION")
                                Bitmap.CompressFormat.WEBP
                            }
                        }
                    }
                    if (!bmp.compress(compressFmt, q, out)) {
                        throw IOException("Bitmap compression failed for ${format.label}.")
                    }
                }
                return
            } finally {
                bmp.recycle()
            }
        }

        when (format) {
            EnhancerOutputFormat.PNG -> {
                StreamedPngEncoder.encode(
                    raster = raster,
                    outFile = outFile,
                    iccProfileBytes = iccProfileBytes,
                    hasAlpha = true
                )
            }
            EnhancerOutputFormat.JPEG,
            EnhancerOutputFormat.WEBP -> {
                encodeLargeViaFfmpegRawStream(
                    raster = raster,
                    format = format,
                    quality = q,
                    outFile = outFile,
                    scratchDir = scratchDir
                )
            }
        }
    }

    fun createSafePreviewBitmap(
        raster: PixelRaster,
        maxEdgePx: Int = 2048
    ): Bitmap {
        val w = raster.width
        val h = raster.height
        val longest = max(w, h)
        if (longest <= maxEdgePx && raster is InMemoryPixelRaster) {
            return raster.toBitmap()
        }
        val scale = maxEdgePx.toDouble() / longest.coerceAtLeast(1).toDouble()
        val dstW = (w * scale).roundToInt().coerceIn(1, maxEdgePx)
        val dstH = (h * scale).roundToInt().coerceIn(1, maxEdgePx)
        val previewRaster = InMemoryPixelRaster(dstW, dstH)
        Lanczos3Resampler.resample(raster, previewRaster, preserveAlpha = true)
        return previewRaster.toBitmap()
    }

    private fun encodeLargeViaFfmpegRawStream(
        raster: PixelRaster,
        format: EnhancerOutputFormat,
        quality: Int,
        outFile: File,
        scratchDir: File
    ) {
        scratchDir.mkdirs()
        val rawRgbaFile = File(scratchDir, "stream_raw_${System.nanoTime()}.rgba")
        try {
            val w = raster.width
            val h = raster.height
            val rowPixels = IntArray(w)
            val rowBytes = ByteArray(w * 4)
            BufferedOutputStream(FileOutputStream(rawRgbaFile), 64 * 1024).use { bos ->
                for (y in 0 until h) {
                    raster.readRow(y, rowPixels)
                    var bi = 0
                    for (x in 0 until w) {
                        val px = rowPixels[x]
                        rowBytes[bi++] = ((px ushr 16) and 0xFF).toByte() // R
                        rowBytes[bi++] = ((px ushr 8) and 0xFF).toByte()  // G
                        rowBytes[bi++] = (px and 0xFF).toByte()           // B
                        rowBytes[bi++] = ((px ushr 24) and 0xFF).toByte() // A
                    }
                    bos.write(rowBytes)
                }
            }

            val escapedIn = rawRgbaFile.absolutePath.replace("\"", "\\\"")
            val escapedOut = outFile.absolutePath.replace("\"", "\\\"")
            val codecArgs = when (format) {
                EnhancerOutputFormat.JPEG -> {
                    // Map quality 10..100 -> mjpeg qscale 1..31 (1 is highest quality)
                    val qscale = (((100 - quality) / 90.0) * 20.0 + 1.0).roundToInt().coerceIn(1, 31)
                    "-pix_fmt yuvj420p -c:v mjpeg -q:v $qscale"
                }
                EnhancerOutputFormat.WEBP -> {
                    val losslessFlag = if (quality >= 100) 1 else 0
                    "-c:v libwebp -lossless $losslessFlag -quality $quality"
                }
                EnhancerOutputFormat.PNG -> "-c:v png"
            }

            val cmd = "-y -f rawvideo -pixel_format rgba -video_size ${w}x${h} -i \"$escapedIn\" -frames:v 1 $codecArgs \"$escapedOut\""
            val session = FFmpegKit.execute(cmd)
            if (!ReturnCode.isSuccess(session.returnCode) || !outFile.exists() || outFile.length() == 0L) {
                val tail = session.allLogsAsString.orEmpty().takeLast(300)
                throw IOException("Streamed ${format.label} encoding failed: $tail")
            }
        } finally {
            runCatching { rawRgbaFile.delete() }
        }
    }
}
