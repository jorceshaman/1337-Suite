package com.danielsapps.suite1337.core.studio.raw

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.roundToInt

/**
 * Pure-Kotlin streaming RFC-2083 16-bit RGB PNG encoder (`bitDepth = 16`, `colorType = 2`)
 * using [Deflater] + [CRC32] with zero full-image heap buffering.
 */
object Png16BitEncoder {
    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )
    private val CHUNK_IHDR = byteArrayOf('I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte())
    private val CHUNK_IDAT = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte())
    private val CHUNK_IEND = byteArrayOf('I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte())

    private const val IDAT_BUFFER_BYTES = 64 * 1024

    /**
     * Streams a 16-bit-per-channel RGB PNG to [output].
     * For every scanline `y` in `0 until height`, [fillRowRgbFloat] must populate `rowRgb[0 until width * 3]`
     * with normalized `0f..1f` RGB values.
     */
    fun encodeStreaming(
        width: Int,
        height: Int,
        output: OutputStream,
        compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
        fillRowRgbFloat: (y: Int, rowRgb: FloatArray) -> Unit
    ) {
        require(width > 0 && height > 0) { "PNG dimensions must be positive: ${width}x$height" }
        val buffered = BufferedOutputStream(output, IDAT_BUFFER_BYTES)
        buffered.write(PNG_SIGNATURE)

        // IHDR: width(4), height(4), bitDepth(1)=16, colorType(1)=2 (RGB), compression=0, filter=0, interlace=0
        val ihdr = ByteArray(13)
        writeIntBe(ihdr, 0, width)
        writeIntBe(ihdr, 4, height)
        ihdr[8] = 16
        ihdr[9] = 2
        ihdr[10] = 0
        ihdr[11] = 0
        ihdr[12] = 0
        writeChunk(buffered, CHUNK_IHDR, ihdr, ihdr.size)

        val rowRgb = FloatArray(width * 3)
        val scanline = ByteArray(1 + width * 6)
        val deflateBuf = ByteArray(IDAT_BUFFER_BYTES)
        val deflater = Deflater(compressionLevel)
        try {
            for (y in 0 until height) {
                fillRowRgbFloat(y, rowRgb)
                scanline[0] = 0 // Filter type None
                var outPos = 1
                var srcPos = 0
                for (x in 0 until width) {
                    val r16 = (rowRgb[srcPos].coerceIn(0f, 1f) * 65535f).roundToInt().coerceIn(0, 65535)
                    val g16 = (rowRgb[srcPos + 1].coerceIn(0f, 1f) * 65535f).roundToInt().coerceIn(0, 65535)
                    val b16 = (rowRgb[srcPos + 2].coerceIn(0f, 1f) * 65535f).roundToInt().coerceIn(0, 65535)
                    scanline[outPos++] = (r16 ushr 8).toByte()
                    scanline[outPos++] = (r16 and 0xFF).toByte()
                    scanline[outPos++] = (g16 ushr 8).toByte()
                    scanline[outPos++] = (g16 and 0xFF).toByte()
                    scanline[outPos++] = (b16 ushr 8).toByte()
                    scanline[outPos++] = (b16 and 0xFF).toByte()
                    srcPos += 3
                }
                deflater.setInput(scanline)
                drainDeflater(deflater, deflateBuf, buffered, finish = false)
            }
            deflater.finish()
            drainDeflater(deflater, deflateBuf, buffered, finish = true)
        } finally {
            deflater.end()
        }

        writeChunk(buffered, CHUNK_IEND, ByteArray(0), 0)
        buffered.flush()
    }

    private fun drainDeflater(
        deflater: Deflater,
        outBuf: ByteArray,
        stream: OutputStream,
        finish: Boolean
    ) {
        while (true) {
            val produced = deflater.deflate(outBuf, 0, outBuf.size)
            if (produced > 0) {
                writeChunk(stream, CHUNK_IDAT, outBuf, produced)
            } else if (finish) {
                if (deflater.finished()) break
            } else {
                if (deflater.needsInput()) break
            }
        }
    }

    private fun writeChunk(stream: OutputStream, type: ByteArray, data: ByteArray, length: Int) {
        val lenBytes = ByteArray(4)
        writeIntBe(lenBytes, 0, length)
        stream.write(lenBytes)
        stream.write(type)
        if (length > 0) {
            stream.write(data, 0, length)
        }
        val crc = CRC32()
        crc.update(type)
        if (length > 0) {
            crc.update(data, 0, length)
        }
        val crcBytes = ByteArray(4)
        writeIntBe(crcBytes, 0, crc.value.toInt())
        stream.write(crcBytes)
    }

    private fun writeIntBe(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = (value and 0xFF).toByte()
    }
}
