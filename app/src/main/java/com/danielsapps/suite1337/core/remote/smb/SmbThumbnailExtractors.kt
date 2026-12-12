package com.danielsapps.suite1337.core.remote.smb

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbFormat
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

/**
 * Embedded EXIF/Camera-RAW preview extraction, seekable `MediaMetadataRetriever` video frame
 * extraction, and SMB credit-shortage detection split out of [SmbThumbnailPackManager].
 */
internal object SmbThumbnailExtractors {
    private const val MIN_EMBEDDED_JPEG_BYTES = 256
    private const val STATUS_INSUFFICIENT_RESOURCES_CODE = 0xC000009AL
    private const val STATUS_TOO_MANY_COMMANDS_CODE = 0xC00000C1L
    private val FUJIFILM_RAF_MAGIC = "FUJIFILMCCD-RAW ".toByteArray(StandardCharsets.US_ASCII)

    fun isTransientSmbCreditShortage(t: Throwable): Boolean {
        if (t is CancellationException) return false
        val seen = HashSet<Throwable>()
        var cur: Throwable? = t
        while (cur != null && seen.add(cur)) {
            if (cur is SMBApiException) {
                if (cur.status == NtStatus.STATUS_INSUFFICIENT_RESOURCES ||
                    cur.statusCode == STATUS_INSUFFICIENT_RESOURCES_CODE ||
                    cur.statusCode == STATUS_TOO_MANY_COMMANDS_CODE
                ) {
                    return true
                }
            }
            val msg = cur.message.orEmpty()
            if (msg.contains("Not enough credits", ignoreCase = true) ||
                msg.contains("sequence numbers", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    fun extractEmbeddedJpegPreview(headerBytes: ByteArray): ByteArray? {
        if (headerBytes.size < 16) return null
        val exifThumb = runCatching {
            ExifInterface(ByteArrayInputStream(headerBytes)).thumbnailBytes
        }.getOrNull()
        if (exifThumb != null && exifThumb.size >= MIN_EMBEDDED_JPEG_BYTES && isJpegSoi(exifThumb, 0)) {
            return exifThumb
        }
        if (headerBytes.size >= 92 && matchesPrefix(headerBytes, FUJIFILM_RAF_MAGIC)) {
            val offset = readBeInt(headerBytes, 84)
            val len = readBeInt(headerBytes, 88)
            if (offset > 0 && len >= MIN_EMBEDDED_JPEG_BYTES &&
                offset.toLong() + len.toLong() <= headerBytes.size.toLong()
            ) {
                val slice = headerBytes.copyOfRange(offset, offset + len)
                if (isJpegSoi(slice, 0)) return slice
            }
        }
        if (isJpegSoi(headerBytes, 0)) {
            var pos = 2
            while (pos + 4 <= headerBytes.size) {
                if ((headerBytes[pos].toInt() and 0xFF) != 0xFF) break
                while (pos < headerBytes.size && (headerBytes[pos].toInt() and 0xFF) == 0xFF) pos++
                if (pos >= headerBytes.size) break
                val marker = headerBytes[pos++].toInt() and 0xFF
                if (marker == 0xDA || marker == 0xD9) break
                if (marker == 0x01 || marker in 0xD0..0xD7) continue
                if (pos + 2 > headerBytes.size) break
                val segLen = ((headerBytes[pos].toInt() and 0xFF) shl 8) or (headerBytes[pos + 1].toInt() and 0xFF)
                if (segLen < 2 || pos + segLen > headerBytes.size) break
                if (marker == 0xE1 || marker == 0xE2) {
                    val range = findEmbeddedJpegRange(headerBytes, pos + 2, pos + segLen)
                    if (range != null) return headerBytes.copyOfRange(range.first, range.second)
                }
                pos += segLen
            }
            return null
        }
        val range = findEmbeddedJpegRange(headerBytes, 4, headerBytes.size) ?: return null
        return headerBytes.copyOfRange(range.first, range.second)
    }

    fun extractVideoThumbnailBytes(
        source: SeekableThumbSource,
        fileName: String,
        sourceSizeBytes: Long,
        sourceLastModifiedMs: Long,
        maxEdgePx: Int,
        checkActive: () -> Unit
    ): ThumbEntry? {
        if (source.sizeBytes <= 0L) return null
        val retriever = MediaMetadataRetriever()
        val dataSource = object : MediaDataSource() {
            override fun getSize(): Long = source.sizeBytes
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                checkActive()
                return source.readAt(position, buffer, offset, size)
            }
            override fun close() = source.close()
        }
        var rawBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        try {
            checkActive()
            retriever.setDataSource(dataSource)
            checkActive()
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val sampleUs = if (durationMs > 2_000L) 1_000_000L else 0L
            rawBitmap = retriever.getScaledFrameAtTime(sampleUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxEdgePx, maxEdgePx)
                ?: retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxEdgePx, maxEdgePx)
                ?: return null
            checkActive()
            val maxSide = max(rawBitmap.width, rawBitmap.height)
            val target = if (maxSide > maxEdgePx) {
                val scale = maxEdgePx.toFloat() / maxSide.toFloat()
                val dstW = (rawBitmap.width * scale).roundToInt().coerceAtLeast(1)
                val dstH = (rawBitmap.height * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(rawBitmap, dstW, dstH, true).also { scaledBitmap = it }
            } else rawBitmap
            val out = ByteArrayOutputStream()
            val webpFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val format = if (target.compress(webpFormat, 78, out)) {
                ThumbFormat.WEBP
            } else {
                out.reset()
                if (!target.compress(Bitmap.CompressFormat.JPEG, 82, out)) return null
                ThumbFormat.JPEG
            }
            return ThumbEntry(
                fileName = fileName,
                sourceSizeBytes = sourceSizeBytes,
                sourceLastModifiedMs = sourceLastModifiedMs,
                width = target.width,
                height = target.height,
                format = format,
                encodedBytes = out.toByteArray()
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return null
        } finally {
            if (scaledBitmap != null && scaledBitmap !== rawBitmap) {
                runCatching { scaledBitmap.recycle() }
            }
            runCatching { rawBitmap?.recycle() }
            runCatching { retriever.release() }
            runCatching { dataSource.close() }
        }
    }

    private fun findEmbeddedJpegRange(bytes: ByteArray, startOffset: Int, endExclusive: Int): Pair<Int, Int>? {
        val limit = endExclusive.coerceAtMost(bytes.size)
        var soi = startOffset.coerceAtLeast(0)
        while (soi + 4 < limit) {
            if (isJpegSoi(bytes, soi)) {
                val fourth = bytes[soi + 3].toInt() and 0xFF
                if (fourth in 0xC0..0xFE) {
                    var j = soi + 4
                    while (j + 1 < limit) {
                        if ((bytes[j].toInt() and 0xFF) == 0xFF && (bytes[j + 1].toInt() and 0xFF) == 0xD9) {
                            val end = j + 2
                            if (end - soi >= MIN_EMBEDDED_JPEG_BYTES) return soi to end
                            break
                        }
                        j++
                    }
                }
            }
            soi++
        }
        return null
    }

    private fun isJpegSoi(bytes: ByteArray, offset: Int): Boolean =
        offset >= 0 && offset + 3 <= bytes.size &&
            (bytes[offset].toInt() and 0xFF) == 0xFF &&
            (bytes[offset + 1].toInt() and 0xFF) == 0xD8 &&
            (bytes[offset + 2].toInt() and 0xFF) == 0xFF

    private fun matchesPrefix(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) if (bytes[i] != prefix[i]) return false
        return true
    }

    private fun readBeInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    /**
     * Bounded-memory header dimension probe usable on both Android (`BitmapFactory.Options`) and
     * pure JVM unit tests (PNG, JPEG SOF, WebP VP8/VP8L/VP8X, GIF, BMP).
     */
    object ImageHeaderBoundsProber {
        fun computeSubsampleSize(width: Int, height: Int, targetEdgePx: Int = 256): Int {
            if (width <= 0 || height <= 0 || targetEdgePx <= 0) return 1
            var sample = 1
            while (max(width / sample, height / sample) > targetEdgePx * 2) {
                sample *= 2
            }
            return sample.coerceAtLeast(1)
        }

        fun probeDimensions(headerBytes: ByteArray): Pair<Int, Int>? {
            if (headerBytes.size < 10) return null
            parsePng(headerBytes)?.let { return it }
            parseJpegSof(headerBytes)?.let { return it }
            parseWebp(headerBytes)?.let { return it }
            parseGif(headerBytes)?.let { return it }
            parseBmp(headerBytes)?.let { return it }
            return runCatching {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(headerBytes, 0, headerBytes.size, opts)
                if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
            }.getOrNull()
        }

        private fun parsePng(b: ByteArray): Pair<Int, Int>? {
            if (b.size < 24) return null
            if (b[0] != 0x89.toByte() || b[1] != 0x50.toByte() || b[2] != 0x4E.toByte() || b[3] != 0x47.toByte()) return null
            val w = readBeInt(b, 16)
            val h = readBeInt(b, 20)
            return if (w > 0 && h > 0) w to h else null
        }

        private fun parseGif(b: ByteArray): Pair<Int, Int>? {
            if (b.size < 10) return null
            if (b[0] != 'G'.code.toByte() || b[1] != 'I'.code.toByte() || b[2] != 'F'.code.toByte()) return null
            val w = readLeU16(b, 6)
            val h = readLeU16(b, 8)
            return if (w > 0 && h > 0) w to h else null
        }

        private fun parseBmp(b: ByteArray): Pair<Int, Int>? {
            if (b.size < 26 || b[0] != 'B'.code.toByte() || b[1] != 'M'.code.toByte()) return null
            val w = readLeInt(b, 18)
            val h = kotlin.math.abs(readLeInt(b, 22))
            return if (w > 0 && h > 0) w to h else null
        }

        private fun parseWebp(b: ByteArray): Pair<Int, Int>? {
            if (b.size < 30) return null
            if (b[0] != 'R'.code.toByte() || b[1] != 'I'.code.toByte() || b[2] != 'F'.code.toByte() || b[3] != 'F'.code.toByte()) return null
            if (b[8] != 'W'.code.toByte() || b[9] != 'E'.code.toByte() || b[10] != 'B'.code.toByte() || b[11] != 'P'.code.toByte()) return null
            val chunk = String(b, 12, 4, StandardCharsets.US_ASCII)
            return when (chunk) {
                "VP8X" -> {
                    val w = readLeU24(b, 24) + 1
                    val h = readLeU24(b, 27) + 1
                    if (w > 0 && h > 0) w to h else null
                }
                "VP8L" -> {
                    val bits = readLeInt(b, 21)
                    val w = (bits and 0x3FFF) + 1
                    val h = ((bits ushr 14) and 0x3FFF) + 1
                    if (w > 0 && h > 0) w to h else null
                }
                "VP8 " -> {
                    val w = readLeU16(b, 26) and 0x3FFF
                    val h = readLeU16(b, 28) and 0x3FFF
                    if (w > 0 && h > 0) w to h else null
                }
                else -> null
            }
        }

        private fun parseJpegSof(b: ByteArray): Pair<Int, Int>? {
            if (!isJpegSoi(b, 0)) return null
            var pos = 2
            while (pos + 9 <= b.size) {
                if ((b[pos].toInt() and 0xFF) != 0xFF) break
                while (pos < b.size && (b[pos].toInt() and 0xFF) == 0xFF) pos++
                if (pos >= b.size) break
                val marker = b[pos++].toInt() and 0xFF
                if (marker == 0xDA || marker == 0xD9) break
                if (marker == 0x01 || marker in 0xD0..0xD7) continue
                if (pos + 2 > b.size) break
                val segLen = readBeU16(b, pos)
                if (segLen < 2) break
                val isSof = marker in 0xC0..0xC3 || marker in 0xC5..0xC7 || marker in 0xC9..0xCB || marker in 0xCD..0xCF
                if (isSof && pos + 7 <= b.size) {
                    val h = readBeU16(b, pos + 3)
                    val w = readBeU16(b, pos + 5)
                    return if (w > 0 && h > 0) w to h else null
                }
                if (pos + segLen > b.size) break
                pos += segLen
            }
            return null
        }

        private fun readBeU16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        private fun readLeU16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        private fun readLeU24(b: ByteArray, o: Int): Int =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16)
        private fun readLeInt(b: ByteArray, o: Int): Int =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
                ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)
    }
}
