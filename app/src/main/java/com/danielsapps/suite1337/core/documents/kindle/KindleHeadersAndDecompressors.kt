package com.danielsapps.suite1337.core.documents.kindle

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Thrown when a Kindle / Mobipocket file carries non-zero PalmDOC `encryptionType` DRM.
 * Mapped cleanly via `UserFriendlyErrorMapper` to `R.string.error_kindle_drm_protected`.
 */
class KindleDrmProtectedException(
    val encryptionType: Int,
    message: String = "This Kindle book is DRM-protected (encryption type $encryptionType) and cannot be opened."
) : IOException(message)

data class PdbHeader(
    val name: String,
    val type: String,
    val creator: String,
    val recordCount: Int,
    val recordOffsets: LongArray
) {
    fun recordRange(index: Int, totalFileLength: Long): LongRange? {
        if (index !in 0 until recordCount) return null
        val start = recordOffsets[index]
        val end = if (index + 1 < recordCount) recordOffsets[index + 1] else totalFileLength
        if (start < 0L || end < start || end > totalFileLength) return null
        return start until end
    }
}

data class PalmDocHeader(
    val compression: Int,
    val textLength: Long,
    val recordCount: Int,
    val recordSize: Int,
    val encryptionType: Int
) {
    companion object {
        const val COMPRESSION_NONE = 1
        const val COMPRESSION_PALMDOC_LZ77 = 2
        const val COMPRESSION_HUFF_CDIC = 17480 // 0x4448 "DH"
    }
}

data class ExthMetadata(
    val author: String = "",
    val description: String = "",
    val publishDate: String = "",
    val updatedTitle: String = "",
    val language: String = "",
    val coverOffset: Int? = null,
    val kf8BoundaryRecord: Int? = null
)

data class MobiHeader(
    val headerLength: Int,
    val mobiType: Int,
    val textEncodingCode: Int,
    val fileVersion: Int,
    val fullName: String,
    val firstContentRecord: Int,
    val lastContentRecord: Int,
    val firstImageIndex: Int,
    val huffRecordIndex: Int,
    val huffRecordCount: Int,
    val exthFlags: Int,
    val extraRecordDataFlags: Int,
    val fdstRecordIndex: Int,
    val fdstFlowCount: Int,
    val skelIndex: Int,
    val fragIndex: Int,
    val ncxIndex: Int,
    val exth: ExthMetadata
) {
    val charset: Charset
        get() = when (textEncodingCode) {
            65001 -> StandardCharsets.UTF_8
            1252 -> runCatching { Charset.forName("windows-1252") }.getOrDefault(StandardCharsets.ISO_8859_1)
            else -> StandardCharsets.UTF_8
        }

    val isKf8: Boolean get() = fileVersion >= 8
}

/**
 * Pure-Kotlin bounds-checked parser for 78-byte PalmDB headers, PalmDOC headers, MOBI headers,
 * EXTH metadata blocks, and trailing record extra-data trimming.
 */
object KindleBinaryHeaderParser {

    const val PDB_HEADER_SIZE = 78
    private const val MAX_RECORD_COUNT = 200_000
    private const val MAX_EXTH_RECORDS = 1_024
    private const val MAX_SINGLE_RECORD_BYTES = 16 * 1024 * 1024

    fun readU16BE(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > bytes.size) {
            throw IOException("Unexpected EOF reading uint16 at offset $offset.")
        }
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }

    fun readU32BE(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) {
            throw IOException("Unexpected EOF reading uint32 at offset $offset.")
        }
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    fun parsePdbHeader(header78: ByteArray, readRecordTable: (count: Int) -> ByteArray, totalFileLength: Long): PdbHeader {
        if (header78.size < PDB_HEADER_SIZE) {
            throw IOException("File is too small to be a valid Kindle/PDB document.")
        }
        val nameEnd = (0 until 32).firstOrNull { header78[it] == 0.toByte() } ?: 32
        val name = String(header78, 0, nameEnd, StandardCharsets.ISO_8859_1).trim()
        val type = String(header78, 60, 4, StandardCharsets.US_ASCII)
        val creator = String(header78, 64, 4, StandardCharsets.US_ASCII)
        val magic = type + creator
        if (magic != "BOOKMOBI" && magic != "TEXtREAd") {
            throw IOException("Unsupported PalmDB magic header: $magic")
        }
        val numRecords = readU16BE(header78, 76)
        if (numRecords <= 0 || numRecords > MAX_RECORD_COUNT) {
            throw IOException("Invalid PDB record count: $numRecords")
        }
        val tableBytes = readRecordTable(numRecords)
        if (tableBytes.size < numRecords * 8) {
            throw IOException("Truncated PDB record offset table.")
        }
        val offsets = LongArray(numRecords)
        var prev = -1L
        for (i in 0 until numRecords) {
            val off = readU32BE(tableBytes, i * 8)
            if (off < PDB_HEADER_SIZE || off > totalFileLength || (prev >= 0L && off < prev)) {
                throw IOException("Corrupt PDB record offset table at entry $i ($off).")
            }
            offsets[i] = off
            prev = off
        }
        return PdbHeader(name = name, type = type, creator = creator, recordCount = numRecords, recordOffsets = offsets)
    }

    fun parsePalmDocHeader(record0: ByteArray): PalmDocHeader {
        if (record0.size < 16) {
            throw IOException("Truncated PalmDOC record 0 header.")
        }
        val compression = readU16BE(record0, 0)
        val textLength = readU32BE(record0, 4)
        val recordCount = readU16BE(record0, 8)
        val recordSize = readU16BE(record0, 10)
        val encryptionType = readU16BE(record0, 12)
        if (encryptionType != 0) {
            throw KindleDrmProtectedException(encryptionType)
        }
        return PalmDocHeader(
            compression = compression,
            textLength = textLength,
            recordCount = recordCount,
            recordSize = if (recordSize in 512..65536) recordSize else 4096,
            encryptionType = encryptionType
        )
    }

    fun parseMobiHeader(record0: ByteArray, fallbackName: String): MobiHeader {
        if (record0.size < 24 || String(record0, 16, 4, StandardCharsets.US_ASCII) != "MOBI") {
            // Plain PalmDOC (TEXtREAd) without extended MOBI header
            return MobiHeader(
                headerLength = 0,
                mobiType = 0,
                textEncodingCode = 1252,
                fileVersion = 0,
                fullName = fallbackName,
                firstContentRecord = 1,
                lastContentRecord = 0,
                firstImageIndex = -1,
                huffRecordIndex = -1,
                huffRecordCount = 0,
                exthFlags = 0,
                extraRecordDataFlags = 0,
                fdstRecordIndex = -1,
                fdstFlowCount = 0,
                skelIndex = -1,
                fragIndex = -1,
                ncxIndex = -1,
                exth = ExthMetadata()
            )
        }
        val headerLen = readU32BE(record0, 20).toInt().coerceAtLeast(16)
        val mobiType = if (record0.size >= 28) readU32BE(record0, 24).toInt() else 2
        val textEncoding = if (record0.size >= 32) readU32BE(record0, 28).toInt() else 1252
        val fileVersion = if (record0.size >= 40) readU32BE(record0, 36).toInt() else 6
        val fullNameOffset = if (record0.size >= 88) readU32BE(record0, 84).toInt() else 0
        val fullNameLength = if (record0.size >= 92) readU32BE(record0, 88).toInt() else 0
        val firstImageIdx = if (record0.size >= 112) readU32BE(record0, 108).toInt() else -1
        val huffIdx = if (record0.size >= 116) readU32BE(record0, 112).toInt() else -1
        val huffCount = if (record0.size >= 120) readU32BE(record0, 116).toInt() else 0
        val exthFlags = if (record0.size >= 132) readU32BE(record0, 128).toInt() else 0

        val firstContent = if (headerLen >= 180 && record0.size >= 196) readU16BE(record0, 192) else 1
        val lastContent = if (headerLen >= 180 && record0.size >= 196) readU16BE(record0, 194) else 0

        val fdstRaw = if (headerLen >= 180 && record0.size >= 200) readU32BE(record0, 192).toInt() else -1
        val fdstFlowCount = if (headerLen >= 180 && record0.size >= 204) readU32BE(record0, 196).toInt() else 0

        val extraFlags = if (headerLen >= 228 && record0.size >= 244) readU16BE(record0, 242) else 0
        val ncxIdx = if (headerLen >= 232 && record0.size >= 248) readU32BE(record0, 244).toInt() else -1
        val fragIdx = if (fileVersion >= 8 && record0.size >= 252) readU32BE(record0, 248).toInt() else -1
        val skelIdx = if (fileVersion >= 8 && record0.size >= 256) readU32BE(record0, 252).toInt() else -1

        val charset = if (textEncoding == 65001) StandardCharsets.UTF_8 else StandardCharsets.ISO_8859_1
        val fullName = if (fullNameOffset in 0 until record0.size &&
            fullNameLength > 0 &&
            fullNameOffset + fullNameLength <= record0.size
        ) {
            String(record0, fullNameOffset, fullNameLength, charset).trim().ifBlank { fallbackName }
        } else fallbackName

        val exthOffset = 16 + headerLen
        val exth = if ((exthFlags and 0x40) != 0 && exthOffset + 12 <= record0.size) {
            parseExthBlock(record0, exthOffset, charset)
        } else ExthMetadata()

        return MobiHeader(
            headerLength = headerLen,
            mobiType = mobiType,
            textEncodingCode = textEncoding,
            fileVersion = fileVersion,
            fullName = exth.updatedTitle.ifBlank { fullName },
            firstContentRecord = if (fileVersion >= 8) 1 else firstContent.coerceAtLeast(1),
            lastContentRecord = lastContent,
            firstImageIndex = if (firstImageIdx in 0..MAX_RECORD_COUNT) firstImageIdx else -1,
            huffRecordIndex = if (huffIdx in 0..MAX_RECORD_COUNT) huffIdx else -1,
            huffRecordCount = huffCount.coerceIn(0, 128),
            exthFlags = exthFlags,
            extraRecordDataFlags = extraFlags,
            fdstRecordIndex = if (fileVersion >= 8 && fdstRaw in 0..MAX_RECORD_COUNT) fdstRaw else -1,
            fdstFlowCount = if (fileVersion >= 8 && fdstFlowCount in 0..4096) fdstFlowCount else 0,
            skelIndex = if (skelIdx in 0..MAX_RECORD_COUNT) skelIdx else -1,
            fragIndex = if (fragIdx in 0..MAX_RECORD_COUNT) fragIdx else -1,
            ncxIndex = if (ncxIdx in 0..MAX_RECORD_COUNT) ncxIdx else -1,
            exth = exth
        )
    }

    private fun parseExthBlock(record0: ByteArray, offset: Int, charset: Charset): ExthMetadata {
        if (offset + 12 > record0.size) return ExthMetadata()
        if (String(record0, offset, 4, StandardCharsets.US_ASCII) != "EXTH") return ExthMetadata()
        val count = readU32BE(record0, offset + 8).toInt().coerceIn(0, MAX_EXTH_RECORDS)
        var cursor = offset + 12
        var author = ""
        var description = ""
        var pubDate = ""
        var updatedTitle = ""
        var language = ""
        var coverOffset: Int? = null
        var kf8Boundary: Int? = null

        for (i in 0 until count) {
            if (cursor + 8 > record0.size) break
            val recType = readU32BE(record0, cursor).toInt()
            val recLen = readU32BE(record0, cursor + 4).toInt()
            if (recLen < 8 || cursor + recLen > record0.size) break
            val dataStart = cursor + 8
            val dataLen = recLen - 8
            when (recType) {
                100 -> author = String(record0, dataStart, dataLen, charset).trim()
                103 -> description = String(record0, dataStart, dataLen, charset).trim()
                106 -> pubDate = String(record0, dataStart, dataLen, charset).trim()
                121 -> if (dataLen == 4) {
                    val v = readU32BE(record0, dataStart)
                    if (v != 0xFFFFFFFFL && v in 1L..MAX_RECORD_COUNT.toLong()) kf8Boundary = v.toInt()
                }
                201 -> if (dataLen == 4) {
                    val v = readU32BE(record0, dataStart)
                    if (v != 0xFFFFFFFFL && v in 0L..MAX_RECORD_COUNT.toLong()) coverOffset = v.toInt()
                }
                503 -> updatedTitle = String(record0, dataStart, dataLen, charset).trim()
                524 -> language = String(record0, dataStart, dataLen, charset).trim()
            }
            cursor += recLen
        }
        return ExthMetadata(
            author = author,
            description = description,
            publishDate = pubDate,
            updatedTitle = updatedTitle,
            language = language,
            coverOffset = coverOffset,
            kf8BoundaryRecord = kf8Boundary
        )
    }

    /**
     * Strips trailing MOBI record extra-data bytes (multibyte UTF-8 overlap + bit-flagged entries)
     * in reverse bit order, strictly clamped so malformed flags never underflow.
     */
    fun trimRecordExtraBytes(rawRecord: ByteArray, extraRecordDataFlags: Int): ByteArray {
        if (rawRecord.isEmpty() || extraRecordDataFlags == 0) return rawRecord
        var end = rawRecord.size

        fun readTrailingVarLen(): Int {
            var num = 0
            var shift = 0
            var idx = end - 1
            while (idx >= 0 && shift < 28) {
                val b = rawRecord[idx].toInt() and 0xFF
                num = num or ((b and 0x7F) shl shift)
                shift += 7
                idx--
                if ((b and 0x80) != 0) break
            }
            return num
        }

        // Bits 1..15 indicate trailing variable-length entries popped in reverse order.
        var flags = extraRecordDataFlags shr 1
        while (flags != 0 && end > 0) {
            if ((flags and 1) != 0) {
                val entryLen = readTrailingVarLen()
                if (entryLen <= 0 || entryLen > end) return rawRecord.copyOf(0)
                end -= entryLen
            }
            flags = flags shr 1
        }
        // Bit 0 indicates trailing multibyte character overlap byte count masked with 0x03.
        if ((extraRecordDataFlags and 1) != 0 && end > 0) {
            val overlap = (rawRecord[end - 1].toInt() and 0x03) + 1
            end = (end - overlap).coerceAtLeast(0)
        }
        if (end > MAX_SINGLE_RECORD_BYTES) {
            throw IOException("Record exceeds safe size cap.")
        }
        return if (end == rawRecord.size) rawRecord else rawRecord.copyOf(end)
    }
}

/**
 * Stateful cross-record UTF-8 (or Windows-1252) decoder that carries 1–3 incomplete trailing
 * UTF-8 continuation bytes across 4,096-byte PalmDOC record boundaries without `U+FFFD` corruption.
 */
class StreamingUtf8RecordDecoder(private val charset: Charset) {
    private var carry = ByteArray(0)

    fun appendRecordBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (charset != StandardCharsets.UTF_8) {
            return String(bytes, charset)
        }
        val combined = if (carry.isEmpty()) {
            bytes
        } else {
            ByteArray(carry.size + bytes.size).also {
                System.arraycopy(carry, 0, it, 0, carry.size)
                System.arraycopy(bytes, 0, it, carry.size, bytes.size)
            }
        }
        val splitPoint = findCompleteUtf8Boundary(combined)
        carry = if (splitPoint < combined.size) {
            combined.copyOfRange(splitPoint, combined.size)
        } else {
            ByteArray(0)
        }
        return if (splitPoint > 0) String(combined, 0, splitPoint, StandardCharsets.UTF_8) else ""
    }

    fun flush(): String {
        if (carry.isEmpty()) return ""
        val tail = String(carry, charset)
        carry = ByteArray(0)
        return tail
    }

    private fun findCompleteUtf8Boundary(data: ByteArray): Int {
        val len = data.size
        if (len == 0) return 0
        // Scan backwards up to 3 bytes for a UTF-8 leading byte whose full sequence runs past `len`.
        val checkStart = (len - 3).coerceAtLeast(0)
        for (i in len - 1 downTo checkStart) {
            val b = data[i].toInt() and 0xFF
            if ((b and 0x80) == 0) return len // ASCII byte ends a complete codepoint
            if ((b and 0xC0) == 0xC0) {
                val expectedLen = when {
                    (b and 0xE0) == 0xC0 -> 2
                    (b and 0xF0) == 0xE0 -> 3
                    (b and 0xF8) == 0xF0 -> 4
                    else -> 1
                }
                val available = len - i
                return if (available < expectedLen) i else len
            }
        }
        return len
    }
}

/**
 * Pure-Kotlin bounds-checked PalmDOC LZ77 decompressor.
 */
object PalmDocLz77Decompressor {
    private const val MAX_OUTPUT_BYTES = 65_536

    fun decompress(input: ByteArray, maxOutputBytes: Int = MAX_OUTPUT_BYTES): ByteArray {
        val cap = maxOutputBytes.coerceIn(1, MAX_OUTPUT_BYTES)
        val out = ByteArrayOutputStream(minOf(input.size * 2, cap))
        var i = 0
        while (i < input.size) {
            val b = input[i++].toInt() and 0xFF
            when {
                b == 0 -> appendByte(out, 0, cap)
                b in 0x01..0x08 -> {
                    val count = b
                    if (i + count > input.size) {
                        throw IOException("Truncated PalmDOC literal run at byte $i.")
                    }
                    repeat(count) {
                        appendByte(out, input[i++].toInt() and 0xFF, cap)
                    }
                }
                b in 0x09..0x7F -> appendByte(out, b, cap)
                b in 0x80..0xBF -> {
                    if (i >= input.size) {
                        throw IOException("Truncated PalmDOC LZ77 back-reference at byte $i.")
                    }
                    val next = input[i++].toInt() and 0xFF
                    val combined = (b shl 8) or next
                    val distance = (combined shr 3) and 0x07FF
                    val length = (combined and 0x07) + 3
                    if (distance <= 0 || distance > out.size()) {
                        throw IOException("Invalid PalmDOC LZ77 back-reference distance=$distance (outSize=${out.size()}).")
                    }
                    val snapshot = out.toByteArray()
                    var srcPos = snapshot.size - distance
                    repeat(length) {
                        if (out.size() >= cap) {
                            throw IOException("PalmDOC record exceeded safe decompressed size ($cap bytes).")
                        }
                        val emitted = if (srcPos < snapshot.size) {
                            snapshot[srcPos]
                        } else {
                            // Overlapping copy: read from freshly written tail byte
                            out.toByteArray()[srcPos]
                        }
                        out.write(emitted.toInt() and 0xFF)
                        srcPos++
                    }
                }
                else -> {
                    // 0xC0..0xFF -> space followed by (b xor 0x80)
                    appendByte(out, 0x20, cap)
                    appendByte(out, b xor 0x80, cap)
                }
            }
        }
        return out.toByteArray()
    }

    private fun appendByte(out: ByteArrayOutputStream, byteVal: Int, cap: Int) {
        if (out.size() >= cap) {
            throw IOException("PalmDOC record exceeded safe decompressed size ($cap bytes).")
        }
        out.write(byteVal)
    }
}

/**
 * Pure-Kotlin bounds-checked Mobipocket `HUFF`/`CDIC` decompressor enforcing
 * [MAX_HUFF_RECURSION_DEPTH] and per-record output caps so corrupt archives fail safely
 * with [IOException] rather than overflowing the stack or heap.
 */
class HuffCdicDecompressor(
    huffRecord: ByteArray,
    cdicRecords: List<ByteArray>
) {
    private val dict1 = LongArray(256)
    private val dict2Min = LongArray(33)
    private val dict2Max = LongArray(33)
    private val dictSlices = ArrayList<ByteArray>()
    private val dictSliceDecoded = ArrayList<Boolean>()

    init {
        if (huffRecord.size < 24 || String(huffRecord, 0, 4, StandardCharsets.US_ASCII) != "HUFF") {
            throw IOException("Invalid HUFF record header.")
        }
        val off1 = KindleBinaryHeaderParser.readU32BE(huffRecord, 16).toInt()
        val off2 = KindleBinaryHeaderParser.readU32BE(huffRecord, 20).toInt()
        if (off1 < 0 || off1 + 256 * 4 > huffRecord.size) {
            throw IOException("HUFF dict1 table out of bounds.")
        }
        if (off2 < 0 || off2 + 64 * 4 > huffRecord.size) {
            throw IOException("HUFF dict2 table out of bounds.")
        }
        for (i in 0 until 256) {
            dict1[i] = KindleBinaryHeaderParser.readU32BE(huffRecord, off1 + i * 4)
        }
        for (i in 1..32) {
            val base = off2 + (i - 1) * 8
            val minCode = KindleBinaryHeaderParser.readU32BE(huffRecord, base)
            val maxCode = KindleBinaryHeaderParser.readU32BE(huffRecord, base + 4)
            dict2Min[i] = minCode
            dict2Max[i] = maxCode
        }

        for (cdic in cdicRecords) {
            if (cdic.size < 16 || String(cdic, 0, 4, StandardCharsets.US_ASCII) != "CDIC") {
                throw IOException("Invalid CDIC record header.")
            }
            val numPhrases = KindleBinaryHeaderParser.readU32BE(cdic, 8).toInt()
            val codeLen = KindleBinaryHeaderParser.readU32BE(cdic, 12).toInt()
            if (numPhrases < 0 || codeLen < 0 || codeLen > 32) {
                throw IOException("Corrupt CDIC header values.")
            }
            val countHere = minOf(numPhrases - dictSlices.size, (1 shl codeLen).coerceAtLeast(1))
            val offsetsBase = 16
            if (countHere < 0 || offsetsBase + countHere * 2 > cdic.size) {
                throw IOException("CDIC phrase offset table out of bounds.")
            }
            for (i in 0 until countHere) {
                val relOff = KindleBinaryHeaderParser.readU16BE(cdic, offsetsBase + i * 2)
                val phraseStart = 16 + relOff
                if (phraseStart + 2 > cdic.size) {
                    throw IOException("CDIC phrase offset out of bounds ($phraseStart).")
                }
                val rawMeta = KindleBinaryHeaderParser.readU16BE(cdic, phraseStart)
                val isUncompressed = (rawMeta and 0x8000) != 0
                val phraseLen = rawMeta and 0x7FFF
                val dataStart = phraseStart + 2
                if (dataStart + phraseLen > cdic.size) {
                    throw IOException("CDIC phrase payload truncated (start=$dataStart, len=$phraseLen, size=${cdic.size}).")
                }
                dictSlices += cdic.copyOfRange(dataStart, dataStart + phraseLen)
                dictSliceDecoded += isUncompressed
            }
        }
    }

    fun decompress(record: ByteArray, maxOutputBytes: Int = MAX_OUTPUT_BYTES): ByteArray {
        val cap = maxOutputBytes.coerceIn(1, MAX_OUTPUT_BYTES)
        val out = ByteArrayOutputStream()
        decodeBitStream(record, out, depth = 0, cap = cap)
        return out.toByteArray()
    }

    private fun decodeBitStream(data: ByteArray, out: ByteArrayOutputStream, depth: Int, cap: Int) {
        if (depth > MAX_HUFF_RECURSION_DEPTH) {
            throw IOException("HUFF/CDIC recursion exceeded maximum safe depth ($MAX_HUFF_RECURSION_DEPTH).")
        }
        val totalBits = data.size.toLong() * 8L
        var bitPos = 0L
        while (bitPos < totalBits) {
            val remaining = totalBits - bitPos
            if (remaining <= 0L) break
            // Peek up to 32 bits big-endian (zero-padded on the right at EOF).
            val x = peekBits(data, bitPos, 32)
            val topByte = ((x ushr 24) and 0xFFL).toInt()
            var v = dict1[topByte]
            var codeLen = (v and 0x1FL).toInt()
            val term = (v and 0x80L) != 0L
            var maxCode = (v ushr 8) and 0xFFFFFFFFL

            if (codeLen == 0 || codeLen > 32) {
                throw IOException("HUFF dict1 emitted invalid code length $codeLen.")
            }

            if (!term) {
                // Search dict2 for the matching bit length up to 32 bits.
                while (codeLen < 32) {
                    val shifted = (x ushr (32 - codeLen))
                    if (shifted >= dict2Min[codeLen]) break
                    codeLen++
                }
                if (codeLen > 32) {
                    throw IOException("HUFF code length exceeded 32 bits.")
                }
                maxCode = dict2Max[codeLen]
            }

            if (bitPos + codeLen > totalBits) break
            val codeWord = x ushr (32 - codeLen)
            val sliceIndexLong = maxCode - codeWord
            if (sliceIndexLong < 0L || sliceIndexLong >= dictSlices.size.toLong()) {
                throw IOException("HUFF/CDIC dictionary index out of bounds ($sliceIndexLong/${dictSlices.size}).")
            }
            val sliceIdx = sliceIndexLong.toInt()
            val slice = dictSlices[sliceIdx]
            if (dictSliceDecoded[sliceIdx]) {
                if (out.size() + slice.size > cap) {
                    throw IOException("HUFF/CDIC record exceeded safe output cap ($cap bytes).")
                }
                out.write(slice)
            } else {
                decodeBitStream(slice, out, depth + 1, cap)
            }
            bitPos += codeLen
        }
    }

    private fun peekBits(data: ByteArray, bitPos: Long, count: Int): Long {
        var result = 0L
        for (i in 0 until count) {
            val pos = bitPos + i
            val byteIdx = (pos / 8L).toInt()
            val bit = if (byteIdx in data.indices) {
                val shift = 7 - (pos % 8L).toInt()
                ((data[byteIdx].toInt() and 0xFF) shr shift) and 1
            } else {
                0
            }
            result = (result shl 1) or bit.toLong()
        }
        return result
    }

    companion object {
        const val MAX_HUFF_RECURSION_DEPTH = 32
        private const val MAX_OUTPUT_BYTES = 65_536
    }
}
