package com.danielsapps.suite1337.core.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class EofPolyglotReport(
    val containerFormat: String,
    val containerEofOffset: Long,
    val totalFileSizeBytes: Long,
    val trailingByteCount: Long,
    val detectedSignature: String?,
    val isBenignMotionPhoto: Boolean,
    val isSuspiciousPolyglot: Boolean
)

data class ElaHeatmapResult(
    val heatmapBitmap: Bitmap,
    val meanError: Float,
    val peakError: Float,
    val highVarianceBlockPercent: Float
)

/**
 * Pure-JVM structural EOF boundary scanner detecting hidden trailing polyglot payloads
 * appended past JPEG EOI (`FF D9`), PNG `IEND`, GIF trailer (`0x3B`), or PDF `%%EOF`.
 */
object EofPolyglotScanner {

    fun detectEofPolyglot(file: File): EofPolyglotReport {
        if (!file.isFile || file.length() <= 0L) {
            return EofPolyglotReport("UNKNOWN", -1L, 0L, 0L, null, false, false)
        }
        if (file.length() > 40L * 1024L * 1024L) {
            return EofPolyglotReport(file.extension.uppercase(), file.length(), file.length(), 0L, null, false, false)
        }
        return detectEofPolyglot(file.readBytes(), file.extension)
    }

    fun detectEofPolyglot(bytes: ByteArray, extensionHint: String = ""): EofPolyglotReport {
        val total = bytes.size.toLong()
        val (format, eofOffset) = when {
            isJpeg(bytes) -> "JPEG" to findJpegEoiOffset(bytes)
            isPng(bytes) -> "PNG" to findPngIendOffset(bytes)
            isGif(bytes) -> "GIF" to findGifTrailerOffset(bytes)
            isPdf(bytes) -> "PDF" to findPdfEofOffset(bytes)
            else -> extensionHint.uppercase().ifBlank { "UNKNOWN" } to -1L
        }
        if (eofOffset < 0L || eofOffset >= total) {
            return EofPolyglotReport(format, eofOffset, total, 0L, null, false, false)
        }
        val trailingCount = total - eofOffset
        if (trailingCount <= 0L) {
            return EofPolyglotReport(format, eofOffset, total, 0L, null, false, false)
        }
        val sig = classifyTrailingSignature(bytes, eofOffset.toInt())
        val benignMotion = format == "JPEG" && sig == "MP4 / Motion Photo"
        val suspicious = !benignMotion && (sig != null || trailingCount > 32L)
        return EofPolyglotReport(
            containerFormat = format,
            containerEofOffset = eofOffset,
            totalFileSizeBytes = total,
            trailingByteCount = trailingCount,
            detectedSignature = sig ?: if (trailingCount > 32L) "Unknown Trailing Data" else null,
            isBenignMotionPhoto = benignMotion,
            isSuspiciousPolyglot = suspicious
        )
    }

    private fun isJpeg(b: ByteArray) = b.size >= 4 && (b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xFF) == 0xD8
    private fun isPng(b: ByteArray) = b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 0x50.toByte() && b[2] == 0x4E.toByte() && b[3] == 0x47.toByte()
    private fun isGif(b: ByteArray) = b.size >= 6 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte()
    private fun isPdf(b: ByteArray) = b.size >= 5 && b[0] == '%'.code.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'D'.code.toByte() && b[3] == 'F'.code.toByte()

    private fun findJpegEoiOffset(b: ByteArray): Long {
        var i = 2
        var inEntropyScan = false
        while (i + 1 < b.size) {
            if (!inEntropyScan) {
                if ((b[i].toInt() and 0xFF) != 0xFF) {
                    i++
                    continue
                }
                while (i + 1 < b.size && (b[i + 1].toInt() and 0xFF) == 0xFF) i++
                if (i + 1 >= b.size) break
                val marker = b[i + 1].toInt() and 0xFF
                i += 2
                if (marker == 0xD9) return i.toLong()
                if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) continue
                if (i + 1 >= b.size) break
                val segLen = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
                if (segLen < 2 || i + segLen > b.size) break
                i += segLen
                if (marker == 0xDA) inEntropyScan = true
            } else {
                if ((b[i].toInt() and 0xFF) == 0xFF) {
                    val next = b[i + 1].toInt() and 0xFF
                    when {
                        next == 0x00 || next in 0xD0..0xD7 || next == 0xFF -> {
                            i += if (next == 0xFF) 1 else 2
                        }
                        next == 0xD9 -> return (i + 2).toLong()
                        else -> i += 2
                    }
                } else {
                    i++
                }
            }
        }
        return -1L
    }

    private fun findPngIendOffset(b: ByteArray): Long {
        var i = 8
        while (i + 12 <= b.size) {
            val len = ((b[i].toInt() and 0xFF) shl 24) or
                ((b[i + 1].toInt() and 0xFF) shl 16) or
                ((b[i + 2].toInt() and 0xFF) shl 8) or
                (b[i + 3].toInt() and 0xFF)
            val isIend = b[i + 4] == 'I'.code.toByte() &&
                b[i + 5] == 'E'.code.toByte() &&
                b[i + 6] == 'N'.code.toByte() &&
                b[i + 7] == 'D'.code.toByte()
            val nextPos = i.toLong() + 12L + len.coerceAtLeast(0).toLong()
            if (isIend) return nextPos.coerceAtMost(b.size.toLong())
            if (len < 0 || nextPos > b.size) return -1L
            i = nextPos.toInt()
        }
        return -1L
    }

    private fun findGifTrailerOffset(b: ByteArray): Long {
        if (b.size < 14) return -1L
        val packed = b[10].toInt() and 0xFF
        var i = 13
        if ((packed and 0x80) != 0) i += 3 * (1 shl ((packed and 0x07) + 1))
        while (i < b.size) {
            when (b[i].toInt() and 0xFF) {
                0x3B -> return (i + 1).toLong()
                0x21 -> {
                    i += 2
                    while (i < b.size) {
                        val sz = b[i].toInt() and 0xFF
                        i++
                        if (sz == 0) break
                        i += sz
                    }
                }
                0x2C -> {
                    if (i + 10 > b.size) return -1L
                    val localPacked = b[i + 9].toInt() and 0xFF
                    i += 10
                    if ((localPacked and 0x80) != 0) i += 3 * (1 shl ((localPacked and 0x07) + 1))
                    if (i >= b.size) return -1L
                    i++ // LZW min code size
                    while (i < b.size) {
                        val sz = b[i].toInt() and 0xFF
                        i++
                        if (sz == 0) break
                        i += sz
                    }
                }
                else -> return -1L
            }
        }
        return -1L
    }

    private fun findPdfEofOffset(b: ByteArray): Long {
        val marker = "%%EOF".toByteArray(Charsets.US_ASCII)
        for (i in (b.size - marker.size) downTo 0) {
            var match = true
            for (k in marker.indices) {
                if (b[i + k] != marker[k]) { match = false; break }
            }
            if (match) {
                var end = i + marker.size
                while (end < b.size && (b[end] == '\r'.code.toByte() || b[end] == '\n'.code.toByte())) end++
                return end.toLong()
            }
        }
        return -1L
    }

    private fun classifyTrailingSignature(b: ByteArray, offset: Int): String? {
        val rem = b.size - offset
        if (rem < 2) return null
        fun at(i: Int) = b[offset + i].toInt() and 0xFF
        return when {
            rem >= 4 && at(0) == 0x50 && at(1) == 0x4B && (at(2) == 0x03 || at(2) == 0x05 || at(2) == 0x07) -> "ZIP / APK / DOCX Archive"
            rem >= 6 && at(0) == 0x52 && at(1) == 0x61 && at(2) == 0x72 && at(3) == 0x21 -> "RAR4 / RAR5 Archive"
            rem >= 6 && at(0) == 0x37 && at(1) == 0x7A && at(2) == 0xBC && at(3) == 0xAF -> "7-Zip Archive"
            rem >= 8 && at(4) == 0x66 && at(5) == 0x74 && at(6) == 0x79 && at(7) == 0x70 -> "MP4 / Motion Photo"
            rem >= 4 && at(0) == 0x7F && at(1) == 0x45 && at(2) == 0x4C && at(3) == 0x46 -> "ELF Executable"
            rem >= 2 && at(0) == 0x4D && at(1) == 0x5A -> "PE / MZ Executable"
            rem >= 4 && at(0) == 0x25 && at(1) == 0x50 && at(2) == 0x44 && at(3) == 0x46 -> "Embedded PDF"
            rem >= 2 && at(0) == 0x1F && at(1) == 0x8B -> "GZIP Archive"
            rem >= 4 && at(0) == 0x28 && at(1) == 0xB5 && at(2) == 0x2F && at(3) == 0xFD -> "ZSTD Archive"
            else -> null
        }
    }
}

/**
 * Generates JPEG Error Level Analysis (ELA) heatmaps highlighting potential spliced or re-saved edits.
 */
object JpegElaAnalyzer {
    fun analyzeBitmap(
        jpegBytes: ByteArray,
        recompressQuality: Int = 90,
        amplification: Float = 15f,
        maxEdgePx: Int = 1024
    ): ElaHeatmapResult? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxEdgePx) sample *= 2
        val orig = BitmapFactory.decodeByteArray(
            jpegBytes, 0, jpegBytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        ) ?: return null
        val baos = ByteArrayOutputStream()
        orig.compress(Bitmap.CompressFormat.JPEG, recompressQuality.coerceIn(70, 98), baos)
        val reBytes = baos.toByteArray()
        val recomp = BitmapFactory.decodeByteArray(reBytes, 0, reBytes.size)
        if (recomp == null) {
            orig.recycle()
            return null
        }
        try {
            val w = min(orig.width, recomp.width)
            val h = min(orig.height, recomp.height)
            val heatmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val rowA = IntArray(w)
            val rowB = IntArray(w)
            val rowOut = IntArray(w)
            var sumErr = 0.0
            var peakErr = 0f
            var highVarPixels = 0L

            for (y in 0 until h) {
                orig.getPixels(rowA, 0, w, 0, y, w, 1)
                recomp.getPixels(rowB, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val dr = abs(Color.red(rowA[x]) - Color.red(rowB[x]))
                    val dg = abs(Color.green(rowA[x]) - Color.green(rowB[x]))
                    val db = abs(Color.blue(rowA[x]) - Color.blue(rowB[x]))
                    val err = (dr + dg + db) / 3f
                    sumErr += err
                    if (err > peakErr) peakErr = err
                    if (err > 12f) highVarPixels++
                    val norm = ((err * amplification) / 255f).coerceIn(0f, 1f)
                    rowOut[x] = thermalColor(norm)
                }
                heatmap.setPixels(rowOut, 0, w, 0, y, w, 1)
            }
            val totalPx = (w.toLong() * h.toLong()).coerceAtLeast(1L)
            return ElaHeatmapResult(
                heatmapBitmap = heatmap,
                meanError = (sumErr / totalPx).toFloat(),
                peakError = peakErr,
                highVarianceBlockPercent = (highVarPixels * 100f) / totalPx
            )
        } finally {
            orig.recycle()
            recomp.recycle()
        }
    }

    private fun thermalColor(t: Float): Int = when {
        t < 0.33f -> Color.rgb(0, 0, (t / 0.33f * 255f).toInt())
        t < 0.66f -> Color.rgb(((t - 0.33f) / 0.33f * 255f).toInt(), 0, 255)
        else -> Color.rgb(255, ((t - 0.66f) / 0.34f * 255f).toInt(), ((1f - t) / 0.34f * 255f).toInt())
    }
}
