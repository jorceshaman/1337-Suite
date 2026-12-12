package com.danielsapps.suite1337.core.music.library

import com.danielsapps.suite1337.core.storage.BoundedStreams
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

data class AudioHeaderProbeResult(
    val sampleRateHz: Int = 0,
    val bitrateKbps: Int = 0,
    val replayGainTrackDb: Float? = null,
    val replayGainAlbumDb: Float? = null,
    val replayGainTrackPeak: Float? = null,
    val replayGainAlbumPeak: Float? = null
)

/**
 * Bounded zero-dependency header probe extracting sample rate, nominal bitrate, and ReplayGain
 * tags (`REPLAYGAIN_TRACK_GAIN` / `REPLAYGAIN_ALBUM_GAIN`) from the first `64 KiB` of audio files:
 * - **FLAC:** `STREAMINFO` block (sample rate) + Vorbis Comment block (ReplayGain).
 * - **WAV/RIFF:** `fmt ` chunk (sample rate & byte rate -> kbps).
 * - **Ogg (Opus / Vorbis):** `OpusHead` (48 kHz) or `\u0001vorbis` (sample rate & nominal bitrate).
 * - **MP3:** ID3v2.3/2.4 `TXXX` ReplayGain frames + first MPEG frame header (sample rate & kbps).
 */
object AudioTagHeaderProbe {

    const val MAX_PROBE_BYTES = 64 * 1024

    fun probeStream(input: InputStream, extensionHint: String = ""): AudioHeaderProbeResult {
        val buffer = BoundedStreams.readPrefix(input, MAX_PROBE_BYTES)
        if (buffer.size < 12) return AudioHeaderProbeResult()
        return probeBytes(buffer, extensionHint)
    }

    fun probeBytes(bytes: ByteArray, extensionHint: String = ""): AudioHeaderProbeResult {
        if (bytes.size < 12) return AudioHeaderProbeResult()
        val ext = extensionHint.lowercase(Locale.US)
        return when {
            matchesAscii(bytes, 0, "fLaC") || ext == "flac" -> parseFlac(bytes)
            matchesAscii(bytes, 0, "RIFF") && matchesAscii(bytes, 8, "WAVE") -> parseWav(bytes)
            matchesAscii(bytes, 0, "OggS") -> parseOgg(bytes)
            matchesAscii(bytes, 4, "ftyp") || ext in setOf("m4a", "m4b", "mp4", "alac") -> parseMp4(bytes)
            matchesAscii(bytes, 0, "ID3") || ext == "mp3" -> parseMp3(bytes)
            else -> AudioHeaderProbeResult()
        }
    }

    private fun parseFlac(bytes: ByteArray): AudioHeaderProbeResult {
        if (!matchesAscii(bytes, 0, "fLaC")) return AudioHeaderProbeResult()
        var offset = 4
        var sampleRate = 0
        var trackRg: Float? = null
        var albumRg: Float? = null
        var trackPeak: Float? = null
        var albumPeak: Float? = null
        while (offset + 4 <= bytes.size) {
            val header = bytes[offset].toInt() and 0xFF
            val isLast = (header and 0x80) != 0
            val blockType = header and 0x7F
            val length = ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
            val bodyStart = offset + 4
            val bodyEnd = bodyStart + length
            if (bodyEnd > bytes.size) {
                if (blockType == 4) {
                    val partial = parseVorbisComments(bytes, bodyStart, bytes.size)
                    trackRg = trackRg ?: partial.trackGainDb
                    albumRg = albumRg ?: partial.albumGainDb
                    trackPeak = trackPeak ?: partial.trackPeak
                    albumPeak = albumPeak ?: partial.albumPeak
                }
                break
            }
            when (blockType) {
                0 -> { // STREAMINFO: sample rate is 20 bits starting at byte 10 of block body.
                    if (length >= 18) {
                        val b10 = bytes[bodyStart + 10].toInt() and 0xFF
                        val b11 = bytes[bodyStart + 11].toInt() and 0xFF
                        val b12 = bytes[bodyStart + 12].toInt() and 0xFF
                        sampleRate = (b10 shl 12) or (b11 shl 4) or (b12 shr 4)
                    }
                }
                4 -> { // VORBIS_COMMENT
                    val parsed = parseVorbisComments(bytes, bodyStart, bodyEnd)
                    trackRg = trackRg ?: parsed.trackGainDb
                    albumRg = albumRg ?: parsed.albumGainDb
                    trackPeak = trackPeak ?: parsed.trackPeak
                    albumPeak = albumPeak ?: parsed.albumPeak
                }
            }
            offset = bodyEnd
            if (isLast) break
        }
        return AudioHeaderProbeResult(
            sampleRateHz = sampleRate,
            replayGainTrackDb = trackRg,
            replayGainAlbumDb = albumRg,
            replayGainTrackPeak = trackPeak,
            replayGainAlbumPeak = albumPeak
        )
    }

    private data class ParsedReplayGain(
        val trackGainDb: Float? = null,
        val albumGainDb: Float? = null,
        val trackPeak: Float? = null,
        val albumPeak: Float? = null
    )

    private fun parseVorbisComments(
        bytes: ByteArray,
        start: Int,
        end: Int
    ): ParsedReplayGain {
        var pos = start
        if (pos + 4 > end) return ParsedReplayGain()
        val vendorLen = readInt32LE(bytes, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > end) return ParsedReplayGain()
        pos += vendorLen
        val count = readInt32LE(bytes, pos).coerceIn(0, 1024)
        pos += 4
        var trackRg: Float? = null
        var albumRg: Float? = null
        var trackPeak: Float? = null
        var albumPeak: Float? = null
        for (i in 0 until count) {
            if (pos + 4 > end) break
            val entryLen = readInt32LE(bytes, pos)
            pos += 4
            if (entryLen < 0 || pos + entryLen > end) break
            val entry = String(bytes, pos, entryLen, StandardCharsets.UTF_8)
            pos += entryLen
            val eqIdx = entry.indexOf('=')
            if (eqIdx <= 0) continue
            val key = entry.substring(0, eqIdx).trim().uppercase(Locale.US)
            val value = entry.substring(eqIdx + 1).trim()
            when (key) {
                "REPLAYGAIN_TRACK_GAIN" -> trackRg = trackRg ?: parseGainDb(value)
                "REPLAYGAIN_ALBUM_GAIN" -> albumRg = albumRg ?: parseGainDb(value)
                "REPLAYGAIN_TRACK_PEAK" -> trackPeak = trackPeak ?: parsePeak(value)
                "REPLAYGAIN_ALBUM_PEAK" -> albumPeak = albumPeak ?: parsePeak(value)
            }
        }
        return ParsedReplayGain(trackRg, albumRg, trackPeak, albumPeak)
    }

    private fun parseWav(bytes: ByteArray): AudioHeaderProbeResult {
        var offset = 12
        var sampleRate = 0
        var bitrateKbps = 0
        while (offset + 8 <= bytes.size) {
            val chunkSize = readInt32LE(bytes, offset + 4)
            if (chunkSize < 0) break
            if (matchesAscii(bytes, offset, "fmt ") && offset + 8 + 16 <= bytes.size) {
                sampleRate = readInt32LE(bytes, offset + 12).coerceAtLeast(0)
                val byteRate = readInt32LE(bytes, offset + 16).coerceAtLeast(0)
                bitrateKbps = if (byteRate > 0) (byteRate * 8L / 1000L).toInt() else 0
                break
            }
            val next = offset + 8 + chunkSize + (chunkSize and 1)
            if (next <= offset) break
            offset = next
        }
        return AudioHeaderProbeResult(sampleRateHz = sampleRate, bitrateKbps = bitrateKbps)
    }

    private fun parseOgg(bytes: ByteArray): AudioHeaderProbeResult {
        var sampleRate = 0
        var kbps = 0
        val opusIdx = indexOfAscii(bytes, "OpusHead")
        if (opusIdx >= 0) {
            sampleRate = 48_000
        } else {
            val vorbisIdx = indexOfAscii(bytes, "\u0001vorbis")
            if (vorbisIdx >= 0 && vorbisIdx + 24 <= bytes.size) {
                sampleRate = readInt32LE(bytes, vorbisIdx + 12).coerceAtLeast(0)
                val nominalBitrateBps = readInt32LE(bytes, vorbisIdx + 20)
                kbps = if (nominalBitrateBps > 0) nominalBitrateBps / 1000 else 0
            }
        }
        val opusTagsIdx = indexOfAscii(bytes, "OpusTags")
        val rg = if (opusTagsIdx >= 0) {
            parseVorbisComments(bytes, opusTagsIdx + 8, bytes.size)
        } else {
            val vcHeaderIdx = indexOfAscii(bytes, "\u0003vorbis")
            if (vcHeaderIdx >= 0) {
                parseVorbisComments(bytes, vcHeaderIdx + 7, bytes.size)
            } else {
                ParsedReplayGain()
            }
        }
        return AudioHeaderProbeResult(
            sampleRateHz = sampleRate,
            bitrateKbps = kbps,
            replayGainTrackDb = rg.trackGainDb,
            replayGainAlbumDb = rg.albumGainDb,
            replayGainTrackPeak = rg.trackPeak,
            replayGainAlbumPeak = rg.albumPeak
        )
    }

    private fun parseMp4(bytes: ByteArray): AudioHeaderProbeResult {
        var trackRg: Float? = null
        var albumRg: Float? = null
        var trackPeak: Float? = null
        var albumPeak: Float? = null
        // Scan bounded MP4 header bytes for iTunes freeform "----" ReplayGain atoms.
        var idx = 0
        while (idx + 8 <= bytes.size) {
            val size = readInt32BE(bytes, idx)
            val type = String(bytes, idx + 4, 4, StandardCharsets.US_ASCII)
            if (type == "----" && size >= 16) {
                val atomEnd = (idx + size).coerceAtMost(bytes.size)
                var sub = idx + 8
                var name = ""
                var dataValue = ""
                while (sub + 8 <= atomEnd) {
                    val subSize = readInt32BE(bytes, sub)
                    if (subSize < 8 || sub + subSize > atomEnd) break
                    val subType = String(bytes, sub + 4, 4, StandardCharsets.US_ASCII)
                    if (subType == "name" && subSize > 12) {
                        name = String(bytes, sub + 12, subSize - 12, StandardCharsets.UTF_8)
                            .trim().uppercase(Locale.US)
                    } else if (subType == "data" && subSize > 16) {
                        dataValue = String(bytes, sub + 16, subSize - 16, StandardCharsets.UTF_8).trim()
                    }
                    sub += subSize
                }
                when (name) {
                    "REPLAYGAIN_TRACK_GAIN" -> trackRg = trackRg ?: parseGainDb(dataValue)
                    "REPLAYGAIN_ALBUM_GAIN" -> albumRg = albumRg ?: parseGainDb(dataValue)
                    "REPLAYGAIN_TRACK_PEAK" -> trackPeak = trackPeak ?: parsePeak(dataValue)
                    "REPLAYGAIN_ALBUM_PEAK" -> albumPeak = albumPeak ?: parsePeak(dataValue)
                }
                idx = atomEnd
            } else {
                idx++
            }
        }
        return AudioHeaderProbeResult(
            replayGainTrackDb = trackRg,
            replayGainAlbumDb = albumRg,
            replayGainTrackPeak = trackPeak,
            replayGainAlbumPeak = albumPeak
        )
    }

    private fun parseMp3(bytes: ByteArray): AudioHeaderProbeResult {
        var offset = 0
        var trackRg: Float? = null
        var albumRg: Float? = null
        var trackPeak: Float? = null
        var albumPeak: Float? = null
        if (matchesAscii(bytes, 0, "ID3") && bytes.size >= 10) {
            val majorVersion = bytes[3].toInt() and 0xFF
            val tagSize = readSyncSafeInt(bytes, 6)
            val tagEnd = (10 + tagSize).coerceAtMost(bytes.size)
            var pos = 10
            while (pos + 10 <= tagEnd) {
                val id0 = bytes[pos].toInt() and 0xFF
                if (id0 == 0) break
                val frameId = String(bytes, pos, 4, StandardCharsets.US_ASCII)
                val frameSize = if (majorVersion >= 4) {
                    readSyncSafeInt(bytes, pos + 4)
                } else {
                    readInt32BE(bytes, pos + 4)
                }
                if (frameSize <= 0 || pos + 10 + frameSize > tagEnd) break
                if (frameId == "TXXX" && frameSize > 2) {
                    val encoding = bytes[pos + 10].toInt() and 0xFF
                    val rawText = decodeId3Text(bytes, pos + 11, frameSize - 1, encoding)
                    val nul = rawText.indexOf('\u0000')
                    if (nul > 0 && nul < rawText.length - 1) {
                        val key = rawText.substring(0, nul).trim().uppercase(Locale.US)
                        val valStr = rawText.substring(nul + 1).trim()
                        when (key) {
                            "REPLAYGAIN_TRACK_GAIN" -> trackRg = trackRg ?: parseGainDb(valStr)
                            "REPLAYGAIN_ALBUM_GAIN" -> albumRg = albumRg ?: parseGainDb(valStr)
                            "REPLAYGAIN_TRACK_PEAK" -> trackPeak = trackPeak ?: parsePeak(valStr)
                            "REPLAYGAIN_ALBUM_PEAK" -> albumPeak = albumPeak ?: parsePeak(valStr)
                        }
                    }
                }
                pos += 10 + frameSize
            }
            offset = (10 + tagSize).coerceAtMost(bytes.size)
        }

        var sampleRate = 0
        var bitrateKbps = 0
        val searchLimit = (bytes.size - 4).coerceAtMost(offset + 16_384)
        var i = offset
        while (i <= searchLimit) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = bytes[i + 1].toInt() and 0xFF
            if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) {
                val b2 = bytes[i + 2].toInt() and 0xFF
                val versionBits = (b1 shr 3) and 0x03
                val layerBits = (b1 shr 1) and 0x03
                val bitrateIdx = (b2 shr 4) and 0x0F
                val srIdx = (b2 shr 2) and 0x03
                if (versionBits == 3 && layerBits == 1 && bitrateIdx in 1..14 && srIdx in 0..2) {
                    bitrateKbps = MPEG1_LAYER3_BITRATES[bitrateIdx]
                    sampleRate = MPEG1_SAMPLE_RATES[srIdx]
                    break
                }
            }
            i++
        }

        return AudioHeaderProbeResult(
            sampleRateHz = sampleRate,
            bitrateKbps = bitrateKbps,
            replayGainTrackDb = trackRg,
            replayGainAlbumDb = albumRg,
            replayGainTrackPeak = trackPeak,
            replayGainAlbumPeak = albumPeak
        )
    }

    internal fun parseGainDb(raw: String): Float? {
        val cleaned = raw.trim().lowercase(Locale.US).removeSuffix("db").trim()
        return cleaned.toFloatOrNull()?.takeIf { it.isFinite() && it in -60f..60f }
    }

    internal fun parsePeak(raw: String): Float? {
        val cleaned = raw.trim()
        return cleaned.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f && it <= 16f }
    }

    private fun decodeId3Text(bytes: ByteArray, start: Int, len: Int, encoding: Int): String {
        val charset = when (encoding) {
            1 -> StandardCharsets.UTF_16
            2 -> StandardCharsets.UTF_16BE
            3 -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return runCatching { String(bytes, start, len, charset) }.getOrDefault("")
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
        for (i in 0..end) {
            if (matchesAscii(bytes, i, token)) return i
        }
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

    private val MPEG1_LAYER3_BITRATES = intArrayOf(
        0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0
    )
    private val MPEG1_SAMPLE_RATES = intArrayOf(44_100, 48_000, 32_000)
}
