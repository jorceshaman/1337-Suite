package com.danielsapps.suite1337.core.explorer.viewers

import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class HexRow(
    val offset: Long,
    val bytes: ByteArray,
    val ascii: String
)

data class HexByteInterpretation(
    val offset: Long,
    val hexByte: String,
    val binaryBits: String,
    val int8: Int,
    val uint8: Int,
    val int16Le: Int?,
    val uint16Le: Int?,
    val int16Be: Int?,
    val int32Le: Int?,
    val int32Be: Int?,
    val int64Le: Long?,
    val float32Le: Float?,
    val asciiChar: String
)

data class MagicSignatureInfo(
    val formatLabel: String,
    val detail: String
)

/**
 * Random-access paged binary reader over [ExplorerRandomAccess] using a 256 KiB LRU cache
 * (64 × 4 KiB pages) so multi-gigabyte media or disk images open instantaneously.
 */
class HexPagedReader(
    private val raf: ExplorerRandomAccess
) : Closeable {

    val fileLength: Long = raf.length.coerceAtLeast(0L)

    private val lock = Any()
    private val pageCache = object : LinkedHashMap<Long, ByteArray>(MAX_CACHED_PAGES + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > MAX_CACHED_PAGES
    }

    fun readSlice(offset: Long, length: Int): ByteArray {
        if (offset < 0L || offset >= fileLength || length <= 0) return ByteArray(0)
        val clampedLen = minOf(length.toLong(), fileLength - offset).toInt()
        val out = ByteArray(clampedLen)
        var outPos = 0
        var cursor = offset

        synchronized(lock) {
            while (outPos < clampedLen) {
                val pageIndex = cursor / PAGE_SIZE
                val pageOffset = (cursor % PAGE_SIZE).toInt()
                val pageData = loadPageLocked(pageIndex)
                if (pageOffset >= pageData.size) break
                val copyLen = minOf(clampedLen - outPos, pageData.size - pageOffset)
                System.arraycopy(pageData, pageOffset, out, outPos, copyLen)
                outPos += copyLen
                cursor += copyLen
            }
        }
        return if (outPos == clampedLen) out else out.copyOf(outPos)
    }

    fun readRow(rowOffset: Long, bytesPerRow: Int = BYTES_PER_ROW): HexRow {
        val bytes = readSlice(rowOffset, bytesPerRow)
        val ascii = buildString(bytes.size) {
            for (b in bytes) {
                val unsigned = b.toInt() and 0xFF
                append(if (unsigned in 0x20..0x7E) unsigned.toChar() else '.')
            }
        }
        return HexRow(offset = rowOffset, bytes = bytes, ascii = ascii)
    }

    fun decodeValueAt(offset: Long): HexByteInterpretation? {
        val slice = readSlice(offset, 8)
        if (slice.isEmpty()) return null
        val b0 = slice[0].toInt()
        val u0 = b0 and 0xFF

        val int16Le = if (slice.size >= 2) {
            ByteBuffer.wrap(slice, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        } else null
        val int16Be = if (slice.size >= 2) {
            ByteBuffer.wrap(slice, 0, 2).order(ByteOrder.BIG_ENDIAN).short.toInt()
        } else null
        val int32Le = if (slice.size >= 4) {
            ByteBuffer.wrap(slice, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        } else null
        val int32Be = if (slice.size >= 4) {
            ByteBuffer.wrap(slice, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        } else null
        val int64Le = if (slice.size >= 8) {
            ByteBuffer.wrap(slice, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        } else null
        val float32Le = if (slice.size >= 4) {
            ByteBuffer.wrap(slice, 0, 4).order(ByteOrder.LITTLE_ENDIAN).float
        } else null

        val ascii = when {
            u0 in 0x20..0x7E -> "'${u0.toChar()}'"
            u0 == 0x0A -> "\\n (LF)"
            u0 == 0x0D -> "\\r (CR)"
            u0 == 0x09 -> "\\t (TAB)"
            u0 == 0x00 -> "NUL"
            else -> "0x${u0.toString(16).uppercase(Locale.US).padStart(2, '0')}"
        }

        return HexByteInterpretation(
            offset = offset,
            hexByte = u0.toString(16).uppercase(Locale.US).padStart(2, '0'),
            binaryBits = Integer.toBinaryString(u0).padStart(8, '0'),
            int8 = b0,
            uint8 = u0,
            int16Le = int16Le,
            uint16Le = int16Le?.let { it and 0xFFFF },
            int16Be = int16Be,
            int32Le = int32Le,
            int32Be = int32Be,
            int64Le = int64Le,
            float32Le = float32Le,
            asciiChar = ascii
        )
    }

    fun inspectMagicHeader(): MagicSignatureInfo? {
        val header = readSlice(0L, 64)
        return detectMagicSignature(header)
    }

    /**
     * Streams across [raf] in overlapping 64 KiB windows so multi-GB files can be searched
     * for arbitrary byte or ASCII sequences without exhausting memory or polluting the LRU cache.
     */
    suspend fun searchSequence(
        pattern: ByteArray,
        startOffset: Long = 0L,
        forward: Boolean = true,
        onProgress: (bytesScanned: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long? = withContext(Dispatchers.IO) {
        if (pattern.isEmpty() || fileLength < pattern.size) return@withContext null
        val overlap = (pattern.size - 1).coerceAtLeast(0)
        val chunkBuf = ByteArray(SEARCH_WINDOW_BYTES)

        if (forward) {
            var pos = startOffset.coerceIn(0L, fileLength)
            while (pos < fileLength) {
                coroutineContext.ensureActive()
                val toRead = minOf(SEARCH_WINDOW_BYTES.toLong(), fileLength - pos).toInt()
                val read = synchronized(lock) {
                    raf.seek(pos)
                    readFullyLocked(chunkBuf, toRead)
                }
                if (read <= 0) break
                val matchIdx = indexOfPattern(chunkBuf, read, pattern)
                if (matchIdx >= 0) {
                    return@withContext pos + matchIdx
                }
                onProgress(pos + read, fileLength)
                if (pos + read >= fileLength) break
                pos = (pos + read - overlap).coerceAtLeast(pos + 1)
            }
        } else {
            var endPos = (startOffset + pattern.size - 1).coerceIn(0L, fileLength)
            while (endPos > 0L) {
                coroutineContext.ensureActive()
                val windowStart = (endPos - SEARCH_WINDOW_BYTES).coerceAtLeast(0L)
                val toRead = (endPos - windowStart).toInt()
                val read = synchronized(lock) {
                    raf.seek(windowStart)
                    readFullyLocked(chunkBuf, toRead)
                }
                if (read <= 0) break
                val matchIdx = lastIndexOfPattern(chunkBuf, read, pattern)
                if (matchIdx >= 0) {
                    val found = windowStart + matchIdx
                    if (found <= startOffset) return@withContext found
                }
                onProgress(fileLength - windowStart, fileLength)
                if (windowStart == 0L) break
                endPos = (windowStart + overlap).coerceAtMost(endPos - 1)
            }
        }
        null
    }

    private fun loadPageLocked(pageIndex: Long): ByteArray {
        pageCache[pageIndex]?.let { return it }
        val offset = pageIndex * PAGE_SIZE
        val remaining = (fileLength - offset).coerceAtLeast(0L)
        val targetLen = minOf(PAGE_SIZE.toLong(), remaining).toInt()
        if (targetLen <= 0) return ByteArray(0)
        val buffer = ByteArray(targetLen)
        raf.seek(offset)
        val actuallyRead = readFullyLocked(buffer, targetLen)
        val page = if (actuallyRead == targetLen) buffer else buffer.copyOf(actuallyRead)
        pageCache[pageIndex] = page
        return page
    }

    private fun readFullyLocked(buffer: ByteArray, count: Int): Int {
        var total = 0
        while (total < count) {
            val r = raf.read(buffer, total, count - total)
            if (r <= 0) break
            total += r
        }
        return total
    }

    override fun close() {
        synchronized(lock) {
            pageCache.clear()
            runCatching { raf.close() }
        }
    }

    companion object {
        const val BYTES_PER_ROW = 16
        private const val PAGE_SIZE = 4096
        private const val MAX_CACHED_PAGES = 64
        private const val SEARCH_WINDOW_BYTES = 64 * 1024

        fun parseOffsetInput(raw: String, maxLength: Long): Long? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val parsed = when {
                trimmed.startsWith("0x", ignoreCase = true) ->
                    trimmed.substring(2).toLongOrNull(16)
                trimmed.startsWith("$") ->
                    trimmed.substring(1).toLongOrNull(16)
                trimmed.any { it in 'a'..'f' || it in 'A'..'F' } ->
                    trimmed.toLongOrNull(16)
                else -> trimmed.toLongOrNull(10)
            } ?: return null
            if (parsed < 0L) return null
            return if (maxLength > 0L) parsed.coerceAtMost(maxLength - 1) else 0L
        }

        fun parseHexPattern(raw: String): ByteArray? {
            val cleaned = raw.trim()
                .replace("0x", "", ignoreCase = true)
                .replace(Regex("[\\s,:-]+"), "")
            if (cleaned.isEmpty() || cleaned.length % 2 != 0) return null
            val out = ByteArray(cleaned.length / 2)
            for (i in out.indices) {
                val byteVal = cleaned.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
                out[i] = byteVal.toByte()
            }
            return out
        }

        fun formatOffsetHex(offset: Long, totalLength: Long): String {
            val width = if (totalLength > 0xFFFFFFFFL) 12 else 8
            return offset.toString(16).uppercase(Locale.US).padStart(width, '0')
        }

        fun detectMagicSignature(header: ByteArray): MagicSignatureInfo? {
            if (header.size < 3) return null
            fun startsWith(vararg bytes: Int): Boolean {
                if (header.size < bytes.size) return false
                return bytes.indices.all { (header[it].toInt() and 0xFF) == bytes[it] }
            }
            fun asciiAt(offset: Int, value: String): Boolean {
                if (header.size < offset + value.length) return false
                return value.indices.all { header[offset + it].toInt().toChar() == value[it] }
            }

            return when {
                asciiAt(0, "SQLite format 3\u0000") ->
                    MagicSignatureInfo("SQLite 3 DB", "Relational database header")
                startsWith(0x7F, 0x45, 0x4C, 0x46) ->
                    MagicSignatureInfo("ELF Binary", if ((header.getOrNull(4)?.toInt() ?: 0) == 2) "64-bit executable / .so" else "32-bit executable / .so")
                startsWith(0x50, 0x4B, 0x03, 0x04) || startsWith(0x50, 0x4B, 0x05, 0x06) ->
                    MagicSignatureInfo("ZIP / APK / JAR", "PKZip container")
                startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) ->
                    MagicSignatureInfo("7-Zip Archive", "7z magic header")
                startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00) ->
                    MagicSignatureInfo("RAR5 Archive", "RAR v5+ container")
                startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) ->
                    MagicSignatureInfo("RAR4 Archive", "RAR v1.5–v4 container")
                startsWith(0x1F, 0x8B) ->
                    MagicSignatureInfo("GZIP Stream", "RFC 1952 compressed stream")
                startsWith(0x42, 0x5A, 0x68) ->
                    MagicSignatureInfo("BZIP2 Stream", "BZip2 compressed stream")
                startsWith(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) ->
                    MagicSignatureInfo("XZ Stream", "LZMA2 container")
                startsWith(0x28, 0xB5, 0x2F, 0xFD) ->
                    MagicSignatureInfo("Zstandard", "Zstd frame")
                startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) ->
                    MagicSignatureInfo("PNG Image", "Portable Network Graphics")
                startsWith(0xFF, 0xD8, 0xFF) ->
                    MagicSignatureInfo("JPEG Image", "JFIF / EXIF stream")
                asciiAt(0, "RIFF") && asciiAt(8, "WEBP") ->
                    MagicSignatureInfo("WebP Image", "RIFF WebP container")
                asciiAt(0, "RIFF") && asciiAt(8, "WAVE") ->
                    MagicSignatureInfo("WAV Audio", "RIFF WAVE PCM")
                asciiAt(0, "GIF87a") || asciiAt(0, "GIF89a") ->
                    MagicSignatureInfo("GIF Image", "Graphics Interchange Format")
                asciiAt(4, "ftyp") ->
                    MagicSignatureInfo("MP4 / MOV / HEIC", "ISO Base Media Box")
                startsWith(0x1A, 0x45, 0xDF, 0xA3) ->
                    MagicSignatureInfo("MKV / WebM", "EBML Matroska container")
                asciiAt(0, "fLaC") ->
                    MagicSignatureInfo("FLAC Audio", "Free Lossless Audio Codec")
                asciiAt(0, "OggS") ->
                    MagicSignatureInfo("OGG Container", "Ogg Vorbis / Opus")
                asciiAt(0, "%PDF-") ->
                    MagicSignatureInfo("PDF Document", "Portable Document Format")
                asciiAt(0, "dex\n") ->
                    MagicSignatureInfo("Android DEX", "Dalvik Executable")
                asciiAt(0, "ID3") ->
                    MagicSignatureInfo("MP3 Audio", "ID3v2 tagged MPEG audio")
                else -> null
            }
        }

        private fun indexOfPattern(haystack: ByteArray, length: Int, needle: ByteArray): Int {
            val limit = length - needle.size
            for (i in 0..limit) {
                var matched = true
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) return i
            }
            return -1
        }

        private fun lastIndexOfPattern(haystack: ByteArray, length: Int, needle: ByteArray): Int {
            val limit = length - needle.size
            for (i in limit downTo 0) {
                var matched = true
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) return i
            }
            return -1
        }
    }
}
