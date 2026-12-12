package com.danielsapps.suite1337.core.music.lyrics

import com.danielsapps.suite1337.core.storage.BoundedStreams
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Bounded pure-Kotlin embedded lyrics extractor supporting:
 * - **MP3 (ID3v2.3/2.4):** synced `SYLT` (millisecond pairs), `USLT`, and `TXXX:LYRICS`.
 * - **FLAC:** Vorbis Comment block `LYRICS` / `UNSYNCEDLYRICS`.
 * - **Ogg (Vorbis / Opus):** `OpusTags` / `\u0003vorbis` `LYRICS` / `UNSYNCEDLYRICS`.
 * - **MP4 / M4A:** `©lyr` atom payload.
 */
object EmbeddedLyricsExtractor {

    private const val MAX_SCAN_BYTES = 512 * 1024

    fun extractFromStream(input: InputStream, extensionHint: String = ""): LyricsDocument? {
        val bytes = BoundedStreams.readPrefix(input, MAX_SCAN_BYTES)
        if (bytes.size < 12) return null
        return extractFromBytes(bytes, extensionHint)
    }

    fun extractFromBytes(bytes: ByteArray, extensionHint: String = ""): LyricsDocument? {
        if (bytes.size < 12) return null
        val ext = extensionHint.lowercase(Locale.US)
        return when {
            matchesAscii(bytes, 0, "ID3") || ext == "mp3" -> parseId3Lyrics(bytes)
            matchesAscii(bytes, 0, "fLaC") || ext == "flac" -> parseFlacLyrics(bytes)
            matchesAscii(bytes, 0, "OggS") || ext in setOf("ogg", "opus") -> parseOggLyrics(bytes)
            matchesAscii(bytes, 4, "ftyp") || ext in setOf("m4a", "m4b", "mp4") -> parseMp4Lyrics(bytes)
            else -> null
        }
    }

    private fun parseId3Lyrics(bytes: ByteArray): LyricsDocument? {
        if (!matchesAscii(bytes, 0, "ID3") || bytes.size < 10) return null
        val major = bytes[3].toInt() and 0xFF
        val tagSize = readSyncSafeInt(bytes, 6)
        val tagEnd = (10 + tagSize).coerceAtMost(bytes.size)
        var pos = 10
        var usltText: String? = null
        var txxxLyrics: String? = null
        while (pos + 10 <= tagEnd) {
            if ((bytes[pos].toInt() and 0xFF) == 0) break
            val frameId = String(bytes, pos, 4, StandardCharsets.US_ASCII)
            val frameSize = if (major >= 4) readSyncSafeInt(bytes, pos + 4) else readInt32BE(bytes, pos + 4)
            if (frameSize <= 0 || pos + 10 + frameSize > tagEnd) break
            val bodyStart = pos + 10
            val bodyEnd = bodyStart + frameSize
            when (frameId) {
                "SYLT" -> parseSyltFrame(bytes, bodyStart, bodyEnd)?.let { return it }
                "USLT" -> if (usltText == null) {
                    usltText = parseUsltFrame(bytes, bodyStart, bodyEnd)
                }
                "TXXX" -> if (txxxLyrics == null && frameSize > 2) {
                    val enc = bytes[bodyStart].toInt() and 0xFF
                    val raw = decodeText(bytes, bodyStart + 1, frameSize - 1, enc)
                    val nul = raw.indexOf('\u0000')
                    if (nul > 0 && nul < raw.length - 1) {
                        val desc = raw.substring(0, nul).trim().uppercase(Locale.US)
                        if (desc == "LYRICS" || desc == "UNSYNCEDLYRICS" || desc == "SYNCEDLYRICS") {
                            txxxLyrics = raw.substring(nul + 1).trim()
                        }
                    }
                }
            }
            pos = bodyEnd
        }
        val text = (txxxLyrics?.takeIf { it.isNotBlank() } ?: usltText?.takeIf { it.isNotBlank() }) ?: return null
        val parsed = LrcParser.parse(text, source = LyricsSource.EMBEDDED_SYNCED)
        return if (parsed.isEmpty) null else parsed
    }

    private fun parseSyltFrame(bytes: ByteArray, start: Int, end: Int): LyricsDocument? {
        // Header: 1 byte encoding + 3 bytes lang + 1 byte timestamp format (2=ms) + 1 byte content type
        if (end - start < 7) return null
        val enc = bytes[start].toInt() and 0xFF
        val timeFormat = bytes[start + 4].toInt() and 0xFF
        if (timeFormat != 2) return null // Only millisecond-accurate SYLT supported directly.
        var pos = start + 6
        // Skip null-terminated content descriptor
        pos = skipNullTerminated(bytes, pos, end, enc)
        if (pos >= end) return null

        val lines = ArrayList<LyricLine>()
        val isTwoByte = enc == 1 || enc == 2
        while (pos < end) {
            val textStart = pos
            val nulPos = findNull(bytes, pos, end, isTwoByte)
            if (nulPos < 0) break
            val text = decodeText(bytes, textStart, nulPos - textStart, enc).trim()
            val afterNul = nulPos + if (isTwoByte) 2 else 1
            if (afterNul + 4 > end) break
            val tsMs = readInt32BE(bytes, afterNul).toLong() and 0xFFFFFFFFL
            pos = afterNul + 4
            if (text.isNotEmpty() || lines.isNotEmpty()) {
                lines += LyricLine(timestampMs = tsMs, text = text)
            }
        }
        if (lines.isEmpty()) return null
        lines.sortBy { it.timestampMs }
        return LyricsDocument(
            lines = lines,
            isSynced = true,
            source = LyricsSource.EMBEDDED_SYNCED,
            rawText = lines.joinToString("\n") { "${LrcParser.formatLrcTimestamp(it.timestampMs)}${it.text}" }
        )
    }

    private fun parseUsltFrame(bytes: ByteArray, start: Int, end: Int): String? {
        // 1 byte encoding + 3 bytes lang + null-terminated descriptor + text
        if (end - start < 5) return null
        val enc = bytes[start].toInt() and 0xFF
        val textStart = skipNullTerminated(bytes, start + 4, end, enc)
        if (textStart >= end) return null
        return decodeText(bytes, textStart, end - textStart, enc).trim().takeIf { it.isNotEmpty() }
    }

    private fun parseFlacLyrics(bytes: ByteArray): LyricsDocument? {
        if (!matchesAscii(bytes, 0, "fLaC")) return null
        var offset = 4
        while (offset + 4 <= bytes.size) {
            val hdr = bytes[offset].toInt() and 0xFF
            val isLast = (hdr and 0x80) != 0
            val type = hdr and 0x7F
            val len = ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
            val bodyStart = offset + 4
            val bodyEnd = (bodyStart + len).coerceAtMost(bytes.size)
            if (type == 4) {
                extractVorbisLyrics(bytes, bodyStart, bodyEnd)?.let { return it }
            }
            offset = bodyStart + len
            if (isLast) break
        }
        return null
    }

    private fun parseOggLyrics(bytes: ByteArray): LyricsDocument? {
        val opusTags = indexOfAscii(bytes, "OpusTags")
        if (opusTags >= 0) {
            extractVorbisLyrics(bytes, opusTags + 8, bytes.size)?.let { return it }
        }
        val vorbisComments = indexOfAscii(bytes, "\u0003vorbis")
        if (vorbisComments >= 0) {
            extractVorbisLyrics(bytes, vorbisComments + 7, bytes.size)?.let { return it }
        }
        return null
    }

    private fun extractVorbisLyrics(bytes: ByteArray, start: Int, end: Int): LyricsDocument? {
        var pos = start
        if (pos + 4 > end) return null
        val vendorLen = readInt32LE(bytes, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > end) return null
        pos += vendorLen
        val count = readInt32LE(bytes, pos).coerceIn(0, 2048)
        pos += 4
        var fallback: String? = null
        for (i in 0 until count) {
            if (pos + 4 > end) break
            val entryLen = readInt32LE(bytes, pos)
            pos += 4
            if (entryLen < 0 || pos + entryLen > end) break
            val entry = String(bytes, pos, entryLen, StandardCharsets.UTF_8)
            pos += entryLen
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val key = entry.substring(0, eq).trim().uppercase(Locale.US)
            val value = entry.substring(eq + 1).trim()
            if (key == "SYNCEDLYRICS" && value.isNotEmpty()) {
                return LrcParser.parse(value, LyricsSource.EMBEDDED_SYNCED)
            }
            if ((key == "LYRICS" || key == "UNSYNCEDLYRICS") && value.isNotEmpty() && fallback == null) {
                fallback = value
            }
        }
        return fallback?.let { LrcParser.parse(it, LyricsSource.EMBEDDED_SYNCED) }?.takeUnless { it.isEmpty }
    }

    private fun parseMp4Lyrics(bytes: ByteArray): LyricsDocument? {
        // Look for "©lyr" (0xA9, 'l', 'y', 'r') followed by a "data" sub-atom.
        val end = bytes.size - 16
        var idx = 0
        while (idx <= end) {
            if ((bytes[idx].toInt() and 0xFF) == 0xA9 &&
                bytes[idx + 1] == 'l'.code.toByte() &&
                bytes[idx + 2] == 'y'.code.toByte() &&
                bytes[idx + 3] == 'r'.code.toByte() &&
                idx >= 4
            ) {
                val atomSize = readInt32BE(bytes, idx - 4)
                val atomEnd = (idx - 4 + atomSize).coerceAtMost(bytes.size)
                var sub = idx + 4
                while (sub + 16 <= atomEnd) {
                    val subSize = readInt32BE(bytes, sub)
                    if (subSize < 16 || sub + subSize > atomEnd) break
                    if (matchesAscii(bytes, sub + 4, "data")) {
                        val txt = String(bytes, sub + 16, subSize - 16, StandardCharsets.UTF_8).trim()
                        if (txt.isNotEmpty()) {
                            return LrcParser.parse(txt, LyricsSource.EMBEDDED_SYNCED)
                        }
                    }
                    sub += subSize
                }
            }
            idx++
        }
        return null
    }

    private fun skipNullTerminated(bytes: ByteArray, start: Int, end: Int, enc: Int): Int {
        val isTwoByte = enc == 1 || enc == 2
        val idx = findNull(bytes, start, end, isTwoByte)
        return if (idx < 0) start else idx + if (isTwoByte) 2 else 1
    }

    private fun findNull(bytes: ByteArray, start: Int, end: Int, isTwoByte: Boolean): Int {
        var i = start
        if (isTwoByte) {
            while (i + 1 < end) {
                if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0) return i
                i += 2
            }
        } else {
            while (i < end) {
                if (bytes[i].toInt() == 0) return i
                i++
            }
        }
        return -1
    }

    private fun decodeText(bytes: ByteArray, start: Int, len: Int, enc: Int): String {
        val cs = when (enc) {
            1 -> StandardCharsets.UTF_16
            2 -> StandardCharsets.UTF_16BE
            3 -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return runCatching { String(bytes, start, len.coerceAtLeast(0), cs) }.getOrDefault("")
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, token: String): Boolean {
        if (offset < 0 || offset + token.length > bytes.size) return false
        for (i in token.indices) {
            if ((bytes[offset + i].toInt() and 0xFF) != token[i].code) return false
        }
        return true
    }

    private fun indexOfAscii(bytes: ByteArray, token: String): Int {
        val end = bytes.size - token.length
        for (i in 0..end) if (matchesAscii(bytes, i, token)) return i
        return -1
    }

    private fun readInt32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readInt32BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun readSyncSafeInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
}
