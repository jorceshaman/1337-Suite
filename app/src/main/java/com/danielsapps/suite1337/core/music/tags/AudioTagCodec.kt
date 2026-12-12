package com.danielsapps.suite1337.core.music.tags

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale

data class AudioTagData(
    val title: String = "",
    val artist: String = "",
    val albumArtist: String = "",
    val album: String = "",
    val genre: String = "",
    val year: String = "",
    val trackNumber: String = "",
    val discNumber: String = "",
    val lyrics: String = "",
    val ratingStars: Int = 0,
    val coverBytes: ByteArray? = null,
    val coverMimeType: String = "image/jpeg"
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioTagData) return false
        return title == other.title && artist == other.artist && albumArtist == other.albumArtist &&
            album == other.album && genre == other.genre && year == other.year &&
            trackNumber == other.trackNumber && discNumber == other.discNumber &&
            lyrics == other.lyrics && ratingStars == other.ratingStars &&
            coverMimeType == other.coverMimeType && coverBytes.contentEquals(other.coverBytes)
    }

    override fun hashCode(): Int {
        var result = title.hashCode()
        result = 31 * result + artist.hashCode()
        result = 31 * result + album.hashCode()
        result = 31 * result + ratingStars
        result = 31 * result + (coverBytes?.contentHashCode() ?: 0)
        return result
    }
}

data class BatchAudioTagPatch(
    val artist: String? = null,
    val albumArtist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val year: String? = null,
    val discNumber: String? = null,
    val ratingStars: Int? = null,
    val coverBytes: ByteArray? = null,
    val coverMimeType: String = "image/jpeg"
)

/**
 * Pure-Kotlin lossless metadata reader/writer for:
 * - **MP3 (ID3v2.3 / ID3v2.4):** Reads & writes `TIT2`, `TPE1`, `TPE2`, `TALB`, `TCON`,
 *   `TDRC`/`TYER`, `TRCK`, `TPOS`, `USLT`, `POPM` (`1–5★`), and `APIC` (front cover),
 *   preserving `SYLT`, `TXXX` (ReplayGain), and raw MPEG audio frames untouched.
 * - **FLAC:** Reads & writes `VORBIS_COMMENT` (Block 4) and `PICTURE` (Block 6), preserving
 *   `STREAMINFO` (Block 0), `REPLAYGAIN_*`, vendor string, and raw FLAC audio frames untouched.
 */
object AudioTagCodec {

    private val REPLACED_ID3_FRAMES = setOf(
        "TIT2", "TPE1", "TPE2", "TALB", "TCON", "TDRC", "TYER", "TRCK", "TPOS", "USLT", "POPM"
    )
    private val REPLACED_VORBIS_KEYS = setOf(
        "TITLE", "ARTIST", "ALBUMARTIST", "ALBUM", "GENRE", "DATE", "YEAR",
        "TRACKNUMBER", "DISCNUMBER", "LYRICS", "UNSYNCEDLYRICS", "RATING"
    )

    fun readTags(bytes: ByteArray, extensionHint: String = ""): AudioTagData {
        val ext = extensionHint.lowercase(Locale.US)
        return when {
            matchesAscii(bytes, 0, "ID3") || ext == "mp3" -> readId3v2(bytes)
            matchesAscii(bytes, 0, "fLaC") || ext == "flac" -> readFlac(bytes)
            else -> AudioTagData()
        }
    }

    fun writeTagsToBytes(
        originalBytes: ByteArray,
        extensionHint: String,
        tags: AudioTagData
    ): ByteArray {
        val ext = extensionHint.lowercase(Locale.US)
        return when {
            matchesAscii(originalBytes, 0, "ID3") || ext == "mp3" -> writeId3v2(originalBytes, tags)
            matchesAscii(originalBytes, 0, "fLaC") || ext == "flac" -> writeFlac(originalBytes, tags)
            else -> originalBytes
        }
    }

    fun writeTagsToFile(sourceFile: File, targetTempFile: File, extensionHint: String, tags: AudioTagData): Boolean {
        val ext = extensionHint.lowercase(Locale.US).ifBlank { sourceFile.extension.lowercase(Locale.US) }
        return when (ext) {
            "mp3" -> rewriteMp3Streaming(sourceFile, targetTempFile, tags)
            "flac" -> rewriteFlacStreaming(sourceFile, targetTempFile, tags)
            else -> false
        }
    }

    // ---- MP3 / ID3v2.4 ----

    fun readId3v2(bytes: ByteArray): AudioTagData {
        if (!matchesAscii(bytes, 0, "ID3") || bytes.size < 10) return AudioTagData()
        val major = bytes[3].toInt() and 0xFF
        val tagSize = readSyncSafeInt(bytes, 6)
        val tagEnd = (10 + tagSize).coerceAtMost(bytes.size)
        var pos = 10

        var title = ""
        var artist = ""
        var albumArtist = ""
        var album = ""
        var genre = ""
        var year = ""
        var track = ""
        var disc = ""
        var lyrics = ""
        var rating = 0
        var coverBytes: ByteArray? = null
        var coverMime = "image/jpeg"

        while (pos + 10 <= tagEnd) {
            if ((bytes[pos].toInt() and 0xFF) == 0) break
            val frameId = String(bytes, pos, 4, StandardCharsets.US_ASCII)
            val frameSize = if (major >= 4) readSyncSafeInt(bytes, pos + 4) else readInt32BE(bytes, pos + 4)
            if (frameSize <= 0 || pos + 10 + frameSize > tagEnd) break
            val bodyStart = pos + 10
            val bodyEnd = bodyStart + frameSize
            when (frameId) {
                "TIT2" -> title = readId3TextFrame(bytes, bodyStart, frameSize)
                "TPE1" -> artist = readId3TextFrame(bytes, bodyStart, frameSize)
                "TPE2" -> albumArtist = readId3TextFrame(bytes, bodyStart, frameSize)
                "TALB" -> album = readId3TextFrame(bytes, bodyStart, frameSize)
                "TCON" -> genre = readId3TextFrame(bytes, bodyStart, frameSize)
                "TDRC" -> year = readId3TextFrame(bytes, bodyStart, frameSize)
                "TYER" -> if (year.isBlank()) year = readId3TextFrame(bytes, bodyStart, frameSize)
                "TRCK" -> track = readId3TextFrame(bytes, bodyStart, frameSize)
                "TPOS" -> disc = readId3TextFrame(bytes, bodyStart, frameSize)
                "USLT" -> if (frameSize > 4) {
                    val enc = bytes[bodyStart].toInt() and 0xFF
                    val txtStart = skipNullTerminated(bytes, bodyStart + 4, bodyEnd, enc)
                    lyrics = decodeText(bytes, txtStart, bodyEnd - txtStart, enc).trim()
                }
                "POPM" -> {
                    val emailEnd = findNull(bytes, bodyStart, bodyEnd, false)
                    if (emailEnd >= 0 && emailEnd + 1 < bodyEnd) {
                        val rawRating = bytes[emailEnd + 1].toInt() and 0xFF
                        rating = popmByteToStars(rawRating)
                    }
                }
                "APIC" -> if (coverBytes == null && frameSize > 4) {
                    val enc = bytes[bodyStart].toInt() and 0xFF
                    val mimeEnd = findNull(bytes, bodyStart + 1, bodyEnd, false)
                    if (mimeEnd > bodyStart) {
                        val mime = String(bytes, bodyStart + 1, mimeEnd - (bodyStart + 1), StandardCharsets.ISO_8859_1)
                            .ifBlank { "image/jpeg" }
                        val picTypeIdx = mimeEnd + 1
                        if (picTypeIdx < bodyEnd) {
                            val imgStart = skipNullTerminated(bytes, picTypeIdx + 1, bodyEnd, enc)
                            if (imgStart in (picTypeIdx + 1)..bodyEnd && imgStart < bodyEnd) {
                                coverMime = mime
                                coverBytes = bytes.copyOfRange(imgStart, bodyEnd)
                            }
                        }
                    }
                }
            }
            pos = bodyEnd
        }

        return AudioTagData(
            title = title,
            artist = artist,
            albumArtist = albumArtist,
            album = album,
            genre = genre,
            year = year,
            trackNumber = track,
            discNumber = disc,
            lyrics = lyrics,
            ratingStars = rating,
            coverBytes = coverBytes,
            coverMimeType = coverMime
        )
    }

    fun writeId3v2(originalBytes: ByteArray, tags: AudioTagData): ByteArray {
        val preservedFrames = ByteArrayOutputStream()
        var audioOffset = 0
        if (matchesAscii(originalBytes, 0, "ID3") && originalBytes.size >= 10) {
            val major = originalBytes[3].toInt() and 0xFF
            val tagSize = readSyncSafeInt(originalBytes, 6)
            val tagEnd = (10 + tagSize).coerceAtMost(originalBytes.size)
            audioOffset = tagEnd
            collectPreservedId3Frames(originalBytes, tagEnd, major, tags.coverBytes != null, preservedFrames)
        }
        val header = buildId3v24Header(preservedFrames.toByteArray(), tags)
        return ByteArrayOutputStream(header.size + (originalBytes.size - audioOffset)).apply {
            write(header)
            write(originalBytes, audioOffset, originalBytes.size - audioOffset)
        }.toByteArray()
    }

    private fun rewriteMp3Streaming(sourceFile: File, targetTempFile: File, tags: AudioTagData): Boolean =
        runCatching {
            val preservedFrames = ByteArrayOutputStream()
            var audioOffset = 0L
            RandomAccessFile(sourceFile, "r").use { raf ->
                if (raf.length() >= 10) {
                    val hdr = ByteArray(10)
                    raf.readFully(hdr)
                    if (matchesAscii(hdr, 0, "ID3")) {
                        val major = hdr[3].toInt() and 0xFF
                        val tagSize = readSyncSafeInt(hdr, 6)
                        audioOffset = (10L + tagSize).coerceAtMost(raf.length())
                        if (tagSize in 1..20_000_000) {
                            val tagBytes = ByteArray(10 + tagSize)
                            System.arraycopy(hdr, 0, tagBytes, 0, 10)
                            raf.readFully(tagBytes, 10, tagSize)
                            collectPreservedId3Frames(tagBytes, tagBytes.size, major, tags.coverBytes != null, preservedFrames)
                        }
                    }
                }
                val newTag = buildId3v24Header(preservedFrames.toByteArray(), tags)
                targetTempFile.parentFile?.mkdirs()
                targetTempFile.outputStream().buffered().use { out ->
                    out.write(newTag)
                    raf.seek(audioOffset)
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = raf.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            true
        }.getOrDefault(false)

    private fun collectPreservedId3Frames(
        tagBytes: ByteArray,
        tagEnd: Int,
        major: Int,
        replaceCover: Boolean,
        out: ByteArrayOutputStream
    ) {
        var pos = 10
        while (pos + 10 <= tagEnd) {
            if ((tagBytes[pos].toInt() and 0xFF) == 0) break
            val frameId = String(tagBytes, pos, 4, StandardCharsets.US_ASCII)
            val frameSize = if (major >= 4) readSyncSafeInt(tagBytes, pos + 4) else readInt32BE(tagBytes, pos + 4)
            if (frameSize <= 0 || pos + 10 + frameSize > tagEnd) break
            val shouldDrop = frameId in REPLACED_ID3_FRAMES || (replaceCover && frameId == "APIC")
            if (!shouldDrop) {
                val payload = tagBytes.copyOfRange(pos + 10, pos + 10 + frameSize)
                writeId3v24Frame(out, frameId, payload)
            }
            pos += 10 + frameSize
        }
    }

    private fun buildId3v24Header(preservedFrames: ByteArray, tags: AudioTagData): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(preservedFrames)
        if (tags.title.isNotBlank()) writeId3TextFrame(body, "TIT2", tags.title)
        if (tags.artist.isNotBlank()) writeId3TextFrame(body, "TPE1", tags.artist)
        if (tags.albumArtist.isNotBlank()) writeId3TextFrame(body, "TPE2", tags.albumArtist)
        if (tags.album.isNotBlank()) writeId3TextFrame(body, "TALB", tags.album)
        if (tags.genre.isNotBlank()) writeId3TextFrame(body, "TCON", tags.genre)
        if (tags.year.isNotBlank()) writeId3TextFrame(body, "TDRC", tags.year)
        if (tags.trackNumber.isNotBlank()) writeId3TextFrame(body, "TRCK", tags.trackNumber)
        if (tags.discNumber.isNotBlank()) writeId3TextFrame(body, "TPOS", tags.discNumber)
        if (tags.lyrics.isNotBlank()) {
            val payload = ByteArrayOutputStream().apply {
                write(3) // UTF-8
                write("eng".toByteArray(StandardCharsets.US_ASCII))
                write(0) // Empty descriptor terminator
                write(tags.lyrics.toByteArray(StandardCharsets.UTF_8))
            }.toByteArray()
            writeId3v24Frame(body, "USLT", payload)
        }
        if (tags.ratingStars in 1..5) {
            val payload = ByteArrayOutputStream().apply {
                write("suite1337@local".toByteArray(StandardCharsets.ISO_8859_1))
                write(0)
                write(starsToPopmByte(tags.ratingStars))
                write(byteArrayOf(0, 0, 0, 0)) // Play counter bytes
            }.toByteArray()
            writeId3v24Frame(body, "POPM", payload)
        }
        if (tags.coverBytes != null && tags.coverBytes.isNotEmpty()) {
            val mime = tags.coverMimeType.ifBlank { "image/jpeg" }
            val payload = ByteArrayOutputStream().apply {
                write(3) // UTF-8
                write(mime.toByteArray(StandardCharsets.ISO_8859_1))
                write(0)
                write(0x03) // Front Cover
                write(0) // Empty description terminator
                write(tags.coverBytes)
            }.toByteArray()
            writeId3v24Frame(body, "APIC", payload)
        }
        val bodyBytes = body.toByteArray()
        return ByteArrayOutputStream(10 + bodyBytes.size).apply {
            write("ID3".toByteArray(StandardCharsets.US_ASCII))
            write(4) // ID3v2.4
            write(0) // revision
            write(0) // flags
            write(toSyncSafeInt(bodyBytes.size))
            write(bodyBytes)
        }.toByteArray()
    }

    private fun writeId3TextFrame(out: ByteArrayOutputStream, frameId: String, text: String) {
        val textBytes = text.toByteArray(StandardCharsets.UTF_8)
        val payload = ByteArray(1 + textBytes.size)
        payload[0] = 3 // UTF-8
        System.arraycopy(textBytes, 0, payload, 1, textBytes.size)
        writeId3v24Frame(out, frameId, payload)
    }

    private fun writeId3v24Frame(out: ByteArrayOutputStream, frameId: String, payload: ByteArray) {
        out.write(frameId.take(4).padEnd(4, ' ').toByteArray(StandardCharsets.US_ASCII))
        out.write(toSyncSafeInt(payload.size))
        out.write(0)
        out.write(0)
        out.write(payload)
    }

    private fun readId3TextFrame(bytes: ByteArray, start: Int, len: Int): String {
        if (len <= 1) return ""
        val enc = bytes[start].toInt() and 0xFF
        return decodeText(bytes, start + 1, len - 1, enc).trimEnd('\u0000').trim()
    }

    // ---- FLAC (VORBIS_COMMENT Block 4 + PICTURE Block 6) ----

    fun readFlac(bytes: ByteArray): AudioTagData {
        if (!matchesAscii(bytes, 0, "fLaC")) return AudioTagData()
        var offset = 4
        var title = ""
        var artist = ""
        var albumArtist = ""
        var album = ""
        var genre = ""
        var year = ""
        var track = ""
        var disc = ""
        var lyrics = ""
        var rating = 0
        var coverBytes: ByteArray? = null
        var coverMime = "image/jpeg"

        while (offset + 4 <= bytes.size) {
            val hdr = bytes[offset].toInt() and 0xFF
            val isLast = (hdr and 0x80) != 0
            val type = hdr and 0x7F
            val len = ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
            val bodyStart = offset + 4
            val bodyEnd = bodyStart + len
            if (bodyEnd > bytes.size) break
            when (type) {
                4 -> {
                    val (_, entries) = parseVorbisCommentBlock(bytes, bodyStart, bodyEnd)
                    for ((k, v) in entries) {
                        when (k.uppercase(Locale.US)) {
                            "TITLE" -> title = v
                            "ARTIST" -> artist = v
                            "ALBUMARTIST" -> albumArtist = v
                            "ALBUM" -> album = v
                            "GENRE" -> genre = v
                            "DATE", "YEAR" -> if (year.isBlank()) year = v
                            "TRACKNUMBER" -> track = v
                            "DISCNUMBER" -> disc = v
                            "LYRICS", "UNSYNCEDLYRICS" -> if (lyrics.isBlank()) lyrics = v
                            "RATING" -> rating = vorbisRatingToStars(v)
                        }
                    }
                }
                6 -> if (coverBytes == null) {
                    parseFlacPictureBlock(bytes, bodyStart, bodyEnd)?.let { (mime, data) ->
                        coverMime = mime
                        coverBytes = data
                    }
                }
            }
            offset = bodyEnd
            if (isLast) break
        }

        return AudioTagData(
            title = title,
            artist = artist,
            albumArtist = albumArtist,
            album = album,
            genre = genre,
            year = year,
            trackNumber = track,
            discNumber = disc,
            lyrics = lyrics,
            ratingStars = rating,
            coverBytes = coverBytes,
            coverMimeType = coverMime
        )
    }

    fun writeFlac(originalBytes: ByteArray, tags: AudioTagData): ByteArray {
        if (!matchesAscii(originalBytes, 0, "fLaC")) return originalBytes
        var offset = 4
        var vendor = "1337Suite"
        val preservedBlocks = ArrayList<Pair<Int, ByteArray>>()
        val preservedComments = ArrayList<Pair<String, String>>()

        while (offset + 4 <= originalBytes.size) {
            val hdr = originalBytes[offset].toInt() and 0xFF
            val isLast = (hdr and 0x80) != 0
            val type = hdr and 0x7F
            val len = ((originalBytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((originalBytes[offset + 2].toInt() and 0xFF) shl 8) or
                (originalBytes[offset + 3].toInt() and 0xFF)
            val bodyStart = offset + 4
            val bodyEnd = bodyStart + len
            if (bodyEnd > originalBytes.size) break
            when (type) {
                4 -> {
                    val (v, entries) = parseVorbisCommentBlock(originalBytes, bodyStart, bodyEnd)
                    if (v.isNotBlank()) vendor = v
                    entries.filterNot { it.first.uppercase(Locale.US) in REPLACED_VORBIS_KEYS }
                        .forEach { preservedComments += it }
                }
                6 -> if (tags.coverBytes == null) {
                    preservedBlocks += type to originalBytes.copyOfRange(bodyStart, bodyEnd)
                }
                1 -> Unit // Drop padding blocks; clean rewrite
                else -> preservedBlocks += type to originalBytes.copyOfRange(bodyStart, bodyEnd)
            }
            offset = bodyEnd
            if (isLast) break
        }

        val allBlocks = buildFlacMetadataBlocks(preservedBlocks, vendor, preservedComments, tags)
        return ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(StandardCharsets.US_ASCII))
            write(allBlocks)
            write(originalBytes, offset, originalBytes.size - offset)
        }.toByteArray()
    }

    private fun rewriteFlacStreaming(sourceFile: File, targetTempFile: File, tags: AudioTagData): Boolean =
        runCatching {
            RandomAccessFile(sourceFile, "r").use { raf ->
                val magic = ByteArray(4)
                raf.readFully(magic)
                if (!matchesAscii(magic, 0, "fLaC")) return false
                var vendor = "1337Suite"
                val preservedBlocks = ArrayList<Pair<Int, ByteArray>>()
                val preservedComments = ArrayList<Pair<String, String>>()
                val hdr = ByteArray(4)
                while (raf.filePointer + 4 <= raf.length()) {
                    raf.readFully(hdr)
                    val isLast = (hdr[0].toInt() and 0x80) != 0
                    val type = hdr[0].toInt() and 0x7F
                    val len = ((hdr[1].toInt() and 0xFF) shl 16) or
                        ((hdr[2].toInt() and 0xFF) shl 8) or
                        (hdr[3].toInt() and 0xFF)
                    if (len < 0 || raf.filePointer + len > raf.length()) return false
                    if (type == 1) {
                        raf.seek(raf.filePointer + len)
                    } else {
                        val body = ByteArray(len)
                        raf.readFully(body)
                        when (type) {
                            4 -> {
                                val (v, entries) = parseVorbisCommentBlock(body, 0, body.size)
                                if (v.isNotBlank()) vendor = v
                                entries.filterNot { it.first.uppercase(Locale.US) in REPLACED_VORBIS_KEYS }
                                    .forEach { preservedComments += it }
                            }
                            6 -> if (tags.coverBytes == null) preservedBlocks += type to body
                            else -> preservedBlocks += type to body
                        }
                    }
                    if (isLast) break
                }
                val audioOffset = raf.filePointer
                val metaBytes = buildFlacMetadataBlocks(preservedBlocks, vendor, preservedComments, tags)
                targetTempFile.parentFile?.mkdirs()
                targetTempFile.outputStream().buffered().use { out ->
                    out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))
                    out.write(metaBytes)
                    raf.seek(audioOffset)
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = raf.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            true
        }.getOrDefault(false)

    private fun buildFlacMetadataBlocks(
        preservedBlocks: List<Pair<Int, ByteArray>>,
        vendor: String,
        preservedComments: List<Pair<String, String>>,
        tags: AudioTagData
    ): ByteArray {
        val blocks = ArrayList<Pair<Int, ByteArray>>()
        blocks.addAll(preservedBlocks)

        val comments = ArrayList<Pair<String, String>>()
        comments.addAll(preservedComments)
        if (tags.title.isNotBlank()) comments += "TITLE" to tags.title
        if (tags.artist.isNotBlank()) comments += "ARTIST" to tags.artist
        if (tags.albumArtist.isNotBlank()) comments += "ALBUMARTIST" to tags.albumArtist
        if (tags.album.isNotBlank()) comments += "ALBUM" to tags.album
        if (tags.genre.isNotBlank()) comments += "GENRE" to tags.genre
        if (tags.year.isNotBlank()) comments += "DATE" to tags.year
        if (tags.trackNumber.isNotBlank()) comments += "TRACKNUMBER" to tags.trackNumber
        if (tags.discNumber.isNotBlank()) comments += "DISCNUMBER" to tags.discNumber
        if (tags.lyrics.isNotBlank()) comments += "LYRICS" to tags.lyrics
        if (tags.ratingStars in 1..5) comments += "RATING" to (tags.ratingStars * 20).toString()

        blocks += 4 to buildVorbisCommentBlock(vendor, comments)

        if (tags.coverBytes != null && tags.coverBytes.isNotEmpty()) {
            blocks += 6 to buildFlacPictureBlock(tags.coverBytes, tags.coverMimeType.ifBlank { "image/jpeg" })
        }

        val out = ByteArrayOutputStream()
        blocks.forEachIndexed { idx, (type, body) ->
            val isLast = idx == blocks.lastIndex
            out.write((if (isLast) 0x80 else 0) or (type and 0x7F))
            out.write((body.size shr 16) and 0xFF)
            out.write((body.size shr 8) and 0xFF)
            out.write(body.size and 0xFF)
            out.write(body)
        }
        return out.toByteArray()
    }

    private fun parseVorbisCommentBlock(
        bytes: ByteArray,
        start: Int,
        end: Int
    ): Pair<String, List<Pair<String, String>>> {
        var pos = start
        if (pos + 4 > end) return "" to emptyList()
        val vendorLen = readInt32LE(bytes, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > end) return "" to emptyList()
        val vendor = String(bytes, pos, vendorLen, StandardCharsets.UTF_8)
        pos += vendorLen
        val count = readInt32LE(bytes, pos).coerceIn(0, 4096)
        pos += 4
        val list = ArrayList<Pair<String, String>>(count)
        for (i in 0 until count) {
            if (pos + 4 > end) break
            val entryLen = readInt32LE(bytes, pos)
            pos += 4
            if (entryLen < 0 || pos + entryLen > end) break
            val entry = String(bytes, pos, entryLen, StandardCharsets.UTF_8)
            pos += entryLen
            val eq = entry.indexOf('=')
            if (eq > 0) list += entry.substring(0, eq) to entry.substring(eq + 1)
        }
        return vendor to list
    }

    private fun buildVorbisCommentBlock(vendor: String, entries: List<Pair<String, String>>): ByteArray {
        val out = ByteArrayOutputStream()
        val vb = vendor.toByteArray(StandardCharsets.UTF_8)
        writeInt32LE(out, vb.size)
        out.write(vb)
        writeInt32LE(out, entries.size)
        for ((k, v) in entries) {
            val eb = "$k=$v".toByteArray(StandardCharsets.UTF_8)
            writeInt32LE(out, eb.size)
            out.write(eb)
        }
        return out.toByteArray()
    }

    private fun parseFlacPictureBlock(bytes: ByteArray, start: Int, end: Int): Pair<String, ByteArray>? {
        var pos = start
        if (pos + 8 > end) return null
        pos += 4 // picture type
        val mimeLen = readInt32BE(bytes, pos)
        pos += 4
        if (mimeLen < 0 || pos + mimeLen + 4 > end) return null
        val mime = String(bytes, pos, mimeLen, StandardCharsets.ISO_8859_1).ifBlank { "image/jpeg" }
        pos += mimeLen
        val descLen = readInt32BE(bytes, pos)
        pos += 4
        if (descLen < 0 || pos + descLen + 20 > end) return null
        pos += descLen
        pos += 16 // width, height, depth, colors
        val dataLen = readInt32BE(bytes, pos)
        pos += 4
        if (dataLen <= 0 || pos + dataLen > end) return null
        return mime to bytes.copyOfRange(pos, pos + dataLen)
    }

    private fun buildFlacPictureBlock(coverBytes: ByteArray, mimeType: String): ByteArray {
        val out = ByteArrayOutputStream()
        writeInt32BE(out, 3) // Front Cover
        val mimeBytes = mimeType.toByteArray(StandardCharsets.ISO_8859_1)
        writeInt32BE(out, mimeBytes.size)
        out.write(mimeBytes)
        writeInt32BE(out, 0) // desc len
        writeInt32BE(out, 0) // width
        writeInt32BE(out, 0) // height
        writeInt32BE(out, 0) // depth
        writeInt32BE(out, 0) // colors
        writeInt32BE(out, coverBytes.size)
        out.write(coverBytes)
        return out.toByteArray()
    }

    fun starsToPopmByte(stars: Int): Int = when (stars.coerceIn(0, 5)) {
        1 -> 1
        2 -> 64
        3 -> 128
        4 -> 196
        5 -> 255
        else -> 0
    }

    fun popmByteToStars(popm: Int): Int = when {
        popm <= 0 -> 0
        popm <= 31 -> 1
        popm <= 95 -> 2
        popm <= 159 -> 3
        popm <= 223 -> 4
        else -> 5
    }

    private fun vorbisRatingToStars(raw: String): Int {
        val v = raw.trim().toFloatOrNull() ?: return 0
        return when {
            v <= 0f -> 0
            v <= 5f -> v.toInt().coerceIn(1, 5)
            else -> ((v / 20f).toInt()).coerceIn(1, 5)
        }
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

    private fun readInt32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun writeInt32LE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }

    private fun readInt32BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun writeInt32BE(out: ByteArrayOutputStream, value: Int) {
        out.write((value shr 24) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun readSyncSafeInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    private fun toSyncSafeInt(value: Int): ByteArray = byteArrayOf(
        ((value shr 21) and 0x7F).toByte(),
        ((value shr 14) and 0x7F).toByte(),
        ((value shr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte()
    )
}
