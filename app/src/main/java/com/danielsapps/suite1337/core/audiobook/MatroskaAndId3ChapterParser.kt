package com.danielsapps.suite1337.core.audiobook

import com.danielsapps.suite1337.core.player.MediaChapter
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM zero-dependency chapter parser for:
 * - Matroska `.mka` / `.mkv` / `.webm` EBML `Chapters` -> `EditionEntry` -> `ChapterAtom`
 *   (`ChapterTimeStart`, `ChapterTimeEnd`, `ChapterDisplay` -> `ChapString`), including `SeekHead` lookup.
 * - MP3 ID3v2.3 / ID3v2.4 `CHAP` frames with embedded `TIT2` chapter titles.
 */
object MatroskaAndId3ChapterParser {

    private const val ID_SEGMENT = 0x18538067L
    private const val ID_SEEK_HEAD = 0x114D9B74L
    private const val ID_SEEK = 0x4DBBL
    private const val ID_SEEK_ID = 0x53ABL
    private const val ID_SEEK_POS = 0x53ACL
    private const val ID_CHAPTERS = 0x1043A770L
    private const val ID_EDITION_ENTRY = 0x45B9L
    private const val ID_CHAPTER_ATOM = 0xB6L
    private const val ID_CHAPTER_TIME_START = 0x91L
    private const val ID_CHAPTER_TIME_END = 0x92L
    private const val ID_CHAPTER_DISPLAY = 0x80L
    private const val ID_CHAP_STRING = 0x85L

    private const val MAX_CHAPTERS_PAYLOAD_BYTES = 4 * 1024 * 1024

    fun parseMatroskaFile(
        file: File,
        totalDurationMs: Long = 0L,
        defaultTitle: (Int) -> String = { "Chapter $it" }
    ): List<MediaChapter> = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val fileLen = raf.length()
            var pos = 0L
            while (pos < fileLen) {
                val idInfo = readVint(raf, pos, fileLen, keepMarker = true) ?: break
                val sizeInfo = readVint(raf, idInfo.nextOffset, fileLen, keepMarker = false) ?: break
                val dataStart = sizeInfo.nextOffset
                val dataEnd = if (sizeInfo.isUnknown) fileLen else (dataStart + sizeInfo.value).coerceAtMost(fileLen)
                if (idInfo.value == ID_SEGMENT) {
                    val chaptersRange = findChaptersElementInSegment(raf, dataStart, dataEnd)
                        ?: return@use emptyList()
                    val payloadLen = (chaptersRange.second - chaptersRange.first).toInt()
                    if (payloadLen <= 0 || payloadLen > MAX_CHAPTERS_PAYLOAD_BYTES) return@use emptyList()
                    val bytes = ByteArray(payloadLen)
                    raf.seek(chaptersRange.first)
                    raf.readFully(bytes)
                    return@use parseMatroskaChaptersBytes(bytes, totalDurationMs, defaultTitle)
                }
                if (dataEnd <= pos) break
                pos = dataEnd
            }
            emptyList()
        }
    }.getOrDefault(emptyList())

    /**
     * Parses raw EBML bytes representing either a full Matroska stream (starting at EBML/Segment)
     * or the body inside a `Chapters` (`0x1043A770`) element.
     */
    fun parseMatroskaChaptersBytes(
        bytes: ByteArray,
        totalDurationMs: Long = 0L,
        defaultTitle: (Int) -> String = { "Chapter $it" }
    ): List<MediaChapter> = runCatching {
        if (bytes.isEmpty()) return@runCatching emptyList()
        val rawAtoms = mutableListOf<Triple<Long, Long?, String>>()
        collectChapterAtoms(bytes, 0, bytes.size, rawAtoms, depth = 0)
        if (rawAtoms.isEmpty()) return@runCatching emptyList()
        val sorted = rawAtoms.sortedBy { it.first }
        sorted.mapIndexed { idx, (startMs, explicitEndMs, rawTitle) ->
            val nextStart = sorted.getOrNull(idx + 1)?.first
            val endMs = when {
                explicitEndMs != null && explicitEndMs > startMs -> explicitEndMs
                nextStart != null && nextStart > startMs -> nextStart
                totalDurationMs > startMs -> totalDurationMs
                else -> startMs
            }
            MediaChapter(
                index = idx,
                title = rawTitle.trim().ifBlank { defaultTitle(idx + 1) },
                startMs = startMs,
                endMs = endMs
            )
        }
    }.getOrDefault(emptyList())

    private fun findChaptersElementInSegment(
        raf: RandomAccessFile,
        segmentStart: Long,
        segmentEnd: Long
    ): Pair<Long, Long>? {
        var pos = segmentStart
        var seekChaptersOffset: Long? = null
        var scannedTop = 0
        while (pos < segmentEnd && scannedTop < 128) {
            val idInfo = readVint(raf, pos, segmentEnd, keepMarker = true) ?: break
            val sizeInfo = readVint(raf, idInfo.nextOffset, segmentEnd, keepMarker = false) ?: break
            val dataStart = sizeInfo.nextOffset
            val dataEnd = if (sizeInfo.isUnknown) segmentEnd else (dataStart + sizeInfo.value).coerceAtMost(segmentEnd)
            when (idInfo.value) {
                ID_CHAPTERS -> return dataStart to dataEnd
                ID_SEEK_HEAD -> {
                    val len = (dataEnd - dataStart).toInt()
                    if (len in 1..65_536) {
                        val shBytes = ByteArray(len)
                        raf.seek(dataStart)
                        raf.readFully(shBytes)
                        seekChaptersOffset = findChaptersOffsetInSeekHead(shBytes)
                    }
                }
            }
            if (seekChaptersOffset != null) {
                val targetPos = segmentStart + seekChaptersOffset
                if (targetPos in segmentStart until segmentEnd) {
                    val idAt = readVint(raf, targetPos, segmentEnd, keepMarker = true)
                    val szAt = idAt?.let { readVint(raf, it.nextOffset, segmentEnd, keepMarker = false) }
                    if (idAt != null && idAt.value == ID_CHAPTERS && szAt != null) {
                        val cStart = szAt.nextOffset
                        val cEnd = if (szAt.isUnknown) segmentEnd else (cStart + szAt.value).coerceAtMost(segmentEnd)
                        return cStart to cEnd
                    }
                }
                seekChaptersOffset = null
            }
            // Do not read through huge Cluster payloads sequentially when SeekHead wasn't present
            if (idInfo.value == 0x1F43B675L && scannedTop > 1) break
            if (dataEnd <= pos) break
            pos = dataEnd
            scannedTop++
        }
        return null
    }

    private fun findChaptersOffsetInSeekHead(bytes: ByteArray): Long? {
        var pos = 0
        while (pos < bytes.size) {
            val id = readVintBytes(bytes, pos, bytes.size, keepMarker = true) ?: break
            val sz = readVintBytes(bytes, id.nextOffset, bytes.size, keepMarker = false) ?: break
            val end = if (sz.isUnknown) bytes.size else (sz.nextOffset + sz.value.toInt()).coerceAtMost(bytes.size)
            if (id.value == ID_SEEK) {
                var sp = sz.nextOffset
                var targetId: Long? = null
                var targetPos: Long? = null
                while (sp < end) {
                    val sid = readVintBytes(bytes, sp, end, keepMarker = true) ?: break
                    val ssz = readVintBytes(bytes, sid.nextOffset, end, keepMarker = false) ?: break
                    val sEnd = (ssz.nextOffset + ssz.value.toInt()).coerceAtMost(end)
                    when (sid.value) {
                        ID_SEEK_ID -> targetId = readUnsignedInt(bytes, ssz.nextOffset, sEnd - ssz.nextOffset)
                        ID_SEEK_POS -> targetPos = readUnsignedInt(bytes, ssz.nextOffset, sEnd - ssz.nextOffset)
                    }
                    if (sEnd <= sp) break
                    sp = sEnd
                }
                if (targetId == ID_CHAPTERS && targetPos != null) return targetPos
            }
            if (end <= pos) break
            pos = end
        }
        return null
    }

    private fun collectChapterAtoms(
        bytes: ByteArray,
        start: Int,
        end: Int,
        out: MutableList<Triple<Long, Long?, String>>,
        depth: Int
    ) {
        if (depth > 16 || start < 0 || end > bytes.size || start >= end) return
        var pos = start
        var steps = 0
        while (pos < end && steps < 4_096 && out.size < 2_048) {
            steps++
            val id = readVintBytes(bytes, pos, end, keepMarker = true) ?: break
            val sz = readVintBytes(bytes, id.nextOffset, end, keepMarker = false) ?: break
            val dataStart = sz.nextOffset
            if (!sz.isUnknown && (sz.value < 0L || sz.value > (end - dataStart).toLong())) break
            val dataEnd = if (sz.isUnknown) end else (dataStart + sz.value.toInt()).coerceAtMost(end)
            when (id.value) {
                ID_SEGMENT, ID_CHAPTERS, ID_EDITION_ENTRY -> collectChapterAtoms(bytes, dataStart, dataEnd, out, depth + 1)
                ID_CHAPTER_ATOM -> parseSingleChapterAtom(bytes, dataStart, dataEnd)?.let(out::add)
            }
            if (dataEnd <= pos) break
            pos = dataEnd
        }
    }

    private fun parseSingleChapterAtom(
        bytes: ByteArray,
        start: Int,
        end: Int
    ): Triple<Long, Long?, String>? {
        var pos = start
        var startMs: Long? = null
        var endMs: Long? = null
        var title = ""
        while (pos < end) {
            val id = readVintBytes(bytes, pos, end, keepMarker = true) ?: break
            val sz = readVintBytes(bytes, id.nextOffset, end, keepMarker = false) ?: break
            val dataStart = sz.nextOffset
            if (!sz.isUnknown && (sz.value < 0L || sz.value > (end - dataStart).toLong())) break
            val dataEnd = if (sz.isUnknown) end else (dataStart + sz.value.toInt()).coerceAtMost(end)
            when (id.value) {
                ID_CHAPTER_TIME_START -> {
                    val ns = readUnsignedInt(bytes, dataStart, dataEnd - dataStart)
                    startMs = (ns / 1_000_000L).coerceAtLeast(0L)
                }
                ID_CHAPTER_TIME_END -> {
                    val ns = readUnsignedInt(bytes, dataStart, dataEnd - dataStart)
                    endMs = (ns / 1_000_000L).coerceAtLeast(0L)
                }
                ID_CHAPTER_DISPLAY -> {
                    if (title.isBlank()) {
                        title = parseChapterDisplayTitle(bytes, dataStart, dataEnd)
                    }
                }
            }
            if (dataEnd <= pos) break
            pos = dataEnd
        }
        return startMs?.let { Triple(it, endMs, title) }
    }

    private fun parseChapterDisplayTitle(bytes: ByteArray, start: Int, end: Int): String {
        var pos = start
        while (pos < end) {
            val id = readVintBytes(bytes, pos, end, keepMarker = true) ?: break
            val sz = readVintBytes(bytes, id.nextOffset, end, keepMarker = false) ?: break
            val dataStart = sz.nextOffset
            val dataEnd = if (sz.isUnknown) end else (dataStart + sz.value.toInt()).coerceAtMost(end)
            if (id.value == ID_CHAP_STRING && dataEnd > dataStart) {
                return String(bytes, dataStart, dataEnd - dataStart, StandardCharsets.UTF_8).trim()
            }
            if (dataEnd <= pos) break
            pos = dataEnd
        }
        return ""
    }

    private data class VintResult(val value: Long, val nextOffset: Long, val isUnknown: Boolean)
    private data class VintBytesResult(val value: Long, val nextOffset: Int, val isUnknown: Boolean)

    private fun readVint(raf: RandomAccessFile, offset: Long, limit: Long, keepMarker: Boolean): VintResult? {
        if (offset >= limit) return null
        raf.seek(offset)
        val first = raf.read()
        if (first < 0 || first == 0) return null
        var mask = 0x80
        var len = 1
        while (len <= 8 && (first and mask) == 0) {
            mask = mask shr 1
            len++
        }
        if (len > 8 || offset + len > limit) return null
        var value = if (keepMarker) first.toLong() else (first and (mask - 1)).toLong()
        var allOnes = !keepMarker && (first and (mask - 1)) == (mask - 1)
        for (i in 1 until len) {
            val b = raf.read()
            if (b < 0) return null
            value = (value shl 8) or b.toLong()
            if (b != 0xFF) allOnes = false
        }
        return VintResult(value, offset + len, allOnes && !keepMarker)
    }

    private fun readVintBytes(bytes: ByteArray, offset: Int, limit: Int, keepMarker: Boolean): VintBytesResult? {
        if (offset >= limit) return null
        val first = bytes[offset].toInt() and 0xFF
        if (first == 0) return null
        var mask = 0x80
        var len = 1
        while (len <= 8 && (first and mask) == 0) {
            mask = mask shr 1
            len++
        }
        if (len > 8 || offset + len > limit) return null
        var value = if (keepMarker) first.toLong() else (first and (mask - 1)).toLong()
        var allOnes = !keepMarker && (first and (mask - 1)) == (mask - 1)
        for (i in 1 until len) {
            val b = bytes[offset + i].toInt() and 0xFF
            value = (value shl 8) or b.toLong()
            if (b != 0xFF) allOnes = false
        }
        return VintBytesResult(value, offset + len, allOnes && !keepMarker)
    }

    private fun readUnsignedInt(bytes: ByteArray, offset: Int, length: Int): Long {
        var out = 0L
        val safeLen = length.coerceIn(0, 8)
        for (i in 0 until safeLen) {
            out = (out shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        }
        return out
    }

    // ---- MP3 ID3v2.3 / ID3v2.4 CHAP Frame Parser ----

    fun parseMp3Id3ChaptersFile(
        file: File,
        totalDurationMs: Long = 0L,
        defaultTitle: (Int) -> String = { "Chapter $it" }
    ): List<MediaChapter> = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 10L) return@use emptyList()
            val header = ByteArray(10)
            raf.readFully(header)
            if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
                return@use emptyList()
            }
            val tagSize = decodeSynchsafe(header, 6)
            val totalRead = (10 + tagSize).coerceAtMost(MAX_CHAPTERS_PAYLOAD_BYTES).coerceAtMost(raf.length().toInt())
            if (totalRead <= 10) return@use emptyList()
            val tagBytes = ByteArray(totalRead)
            raf.seek(0L)
            raf.readFully(tagBytes)
            parseMp3Id3ChaptersBytes(tagBytes, totalDurationMs, defaultTitle)
        }
    }.getOrDefault(emptyList())

    fun parseMp3Id3ChaptersBytes(
        bytes: ByteArray,
        totalDurationMs: Long = 0L,
        defaultTitle: (Int) -> String = { "Chapter $it" }
    ): List<MediaChapter> {
        if (bytes.size < 10) return emptyList()
        if (bytes[0] != 'I'.code.toByte() || bytes[1] != 'D'.code.toByte() || bytes[2] != '3'.code.toByte()) {
            return emptyList()
        }
        val majorVersion = bytes[3].toInt() and 0xFF
        if (majorVersion != 3 && majorVersion != 4) return emptyList()
        val flags = bytes[5].toInt() and 0xFF
        val tagSize = decodeSynchsafe(bytes, 6)
        val tagEnd = (10 + tagSize).coerceAtMost(bytes.size)
        var pos = 10
        if ((flags and 0x40) != 0 && pos + 4 <= tagEnd) {
            val extSize = if (majorVersion == 4) decodeSynchsafe(bytes, pos) else readUint32Be(bytes, pos).toInt()
            pos += if (majorVersion == 4) extSize.coerceAtLeast(4) else (extSize + 4).coerceAtLeast(4)
        }

        val raw = mutableListOf<Triple<Long, Long, String>>()
        while (pos + 10 <= tagEnd) {
            val frameId = String(bytes, pos, 4, StandardCharsets.ISO_8859_1)
            if (frameId[0] == '\u0000') break
            val frameSize = if (majorVersion == 4) decodeSynchsafe(bytes, pos + 4) else readUint32Be(bytes, pos + 4).toInt()
            if (frameSize <= 0 || pos + 10 + frameSize > tagEnd) break
            val bodyStart = pos + 10
            val bodyEnd = bodyStart + frameSize
            if (frameId == "CHAP") {
                parseId3ChapFrame(bytes, bodyStart, bodyEnd, majorVersion)?.let(raw::add)
            }
            pos = bodyEnd
        }

        if (raw.isEmpty()) return emptyList()
        val sorted = raw.sortedBy { it.first }
        return sorted.mapIndexed { idx, (startMs, explicitEndMs, rawTitle) ->
            val nextStart = sorted.getOrNull(idx + 1)?.first
            val endMs = when {
                explicitEndMs > startMs -> explicitEndMs
                nextStart != null && nextStart > startMs -> nextStart
                totalDurationMs > startMs -> totalDurationMs
                else -> startMs
            }
            MediaChapter(
                index = idx,
                title = rawTitle.trim().ifBlank { defaultTitle(idx + 1) },
                startMs = startMs,
                endMs = endMs
            )
        }
    }

    private fun parseId3ChapFrame(
        bytes: ByteArray,
        start: Int,
        end: Int,
        majorVersion: Int
    ): Triple<Long, Long, String>? {
        var pos = start
        while (pos < end && bytes[pos] != 0.toByte()) pos++
        pos++ // skip null terminator
        if (pos + 16 > end) return null
        val startMs = readUint32Be(bytes, pos)
        val endMs = readUint32Be(bytes, pos + 4)
        pos += 16 // skip start/end time + start/end byte offsets

        var title = ""
        while (pos + 10 <= end) {
            val subId = String(bytes, pos, 4, StandardCharsets.ISO_8859_1)
            if (subId[0] == '\u0000') break
            val subSize = if (majorVersion == 4) decodeSynchsafe(bytes, pos + 4) else readUint32Be(bytes, pos + 4).toInt()
            if (subSize <= 0 || pos + 10 + subSize > end) break
            if (subId == "TIT2") {
                title = decodeId3Text(bytes, pos + 10, subSize)
            }
            pos += 10 + subSize
        }
        return Triple(startMs, endMs, title)
    }

    private fun decodeId3Text(bytes: ByteArray, offset: Int, length: Int): String {
        if (length <= 1) return ""
        val encoding = bytes[offset].toInt() and 0xFF
        val dataStart = offset + 1
        val dataLen = length - 1
        val charset: Charset = when (encoding) {
            1 -> StandardCharsets.UTF_16
            2 -> StandardCharsets.UTF_16BE
            3 -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return String(bytes, dataStart, dataLen, charset).trimEnd('\u0000').trim()
    }

    private fun decodeSynchsafe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    private fun readUint32Be(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
}
