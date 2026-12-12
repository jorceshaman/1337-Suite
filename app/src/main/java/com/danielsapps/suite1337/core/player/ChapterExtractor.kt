package com.danielsapps.suite1337.core.player

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFprobeKit
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.MatroskaAndId3ChapterParser
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamResolverRegistry
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class MediaChapter(
    val index: Int,
    val title: String,
    val startMs: Long,
    val endMs: Long
)

/**
 * 100% offline chapter marker extractor for M4B/M4A/MP4 (`chpl` Nero chapters + QuickTime
 * `chap` tracks via FFprobe) and Ogg/Opus (`CHAPTER001` / `CHAPTER001NAME` Vorbis comments).
 */
object ChapterExtractor {

    suspend fun extractChapters(
        context: Context,
        uri: Uri,
        extensionHint: String? = null,
        totalDurationMs: Long = 0L
    ): List<MediaChapter> = withContext(Dispatchers.IO) {
        val ext = (extensionHint ?: uri.lastPathSegment?.substringAfterLast('.', ""))
            ?.lowercase(Locale.US)
            .orEmpty()

        // 0. Remote NAS / WebDAV / SFTP / FTPS streams: probe bounded 512 KiB header only so playback starts immediately
        val defaultTitle: (Int) -> String = { idx ->
            context.getString(R.string.player_chapter_default_title, idx)
        }
        val parsedRemote = RemoteStreamUri.parse(uri.toString())
        if (parsedRemote != null) {
            return@withContext extractRemoteHeaderChapters(context, parsedRemote, ext, totalDurationMs, defaultTitle)
        }

        // 1. Fast zero-copy/local binary parse for M4B/M4A/MP4 or Ogg/Opus
        val directFile = resolveReadableLocalFile(uri)
        if (directFile != null) {
            val parsed = when (ext) {
                "m4b", "m4a", "mp4", "m4v" -> parseMp4ChplChapters(directFile, totalDurationMs, defaultTitle)
                "opus", "ogg", "oga" -> parseOggCommentChapters(directFile, totalDurationMs, defaultTitle)
                "mka", "mkv", "webm" -> MatroskaAndId3ChapterParser.parseMatroskaFile(directFile, totalDurationMs, defaultTitle)
                "mp3" -> MatroskaAndId3ChapterParser.parseMp3Id3ChaptersFile(directFile, totalDurationMs, defaultTitle)
                else -> emptyList()
            }
            if (parsed.isNotEmpty()) return@withContext parsed

            // 2. FFprobe fallback (handles QuickTime `chap` text tracks, MKV/MKA chapters, etc.)
            val probed = extractViaFfprobe(directFile.absolutePath, totalDurationMs, defaultTitle)
            if (probed.isNotEmpty()) return@withContext probed
        }

        // 3. Content URI fallback: stream header bytes to a tiny scratch file or probe via temp copy
        val tempCopy = runCatching {
            val scratch = File.createTempFile("chap_probe_", ".${ext.ifBlank { "bin" }}", context.cacheDir)
            context.contentResolver.openInputStream(uri)?.use { input ->
                scratch.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    var copied = 0L
                    // For M4B/Opus headers or FFprobe chapter tables, cap copy safely for huge books
                    val maxBytes = 64L * 1024L * 1024L
                    while (copied < maxBytes) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        copied += read
                    }
                }
            }
            scratch
        }.getOrNull() ?: return@withContext emptyList()

        try {
            val parsed = when (ext) {
                "m4b", "m4a", "mp4", "m4v" -> parseMp4ChplChapters(tempCopy, totalDurationMs, defaultTitle)
                "opus", "ogg", "oga" -> parseOggCommentChapters(tempCopy, totalDurationMs, defaultTitle)
                "mka", "mkv", "webm" -> MatroskaAndId3ChapterParser.parseMatroskaFile(tempCopy, totalDurationMs, defaultTitle)
                "mp3" -> MatroskaAndId3ChapterParser.parseMp3Id3ChaptersFile(tempCopy, totalDurationMs, defaultTitle)
                else -> emptyList()
            }
            if (parsed.isNotEmpty()) return@withContext parsed
            extractViaFfprobe(tempCopy.absolutePath, totalDurationMs, defaultTitle)
        } finally {
            runCatching { tempCopy.delete() }
        }
    }

    private fun extractRemoteHeaderChapters(
        context: Context,
        parsed: com.danielsapps.suite1337.core.remote.streaming.ParsedRemoteStreamUri,
        ext: String,
        totalDurationMs: Long,
        defaultTitle: (Int) -> String
    ): List<MediaChapter> {
        val tempFile = runCatching {
            val scratch = File.createTempFile("chap_remote_", ".${ext.ifBlank { "bin" }}", context.cacheDir)
            val input = RemoteStreamResolverRegistry.openDirectInputStream(parsed.rawUri, offsetBytes = 0L)
                ?: return@runCatching null
            input.use { stream ->
                scratch.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    var copied = 0L
                    val maxBytes = 512L * 1024L
                    while (copied < maxBytes) {
                        val read = stream.read(buf, 0, minOf(buf.size.toLong(), maxBytes - copied).toInt())
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        copied += read
                    }
                }
            }
            scratch
        }.getOrNull() ?: return emptyList()

        return try {
            when (ext) {
                "m4b", "m4a", "mp4", "m4v" -> parseMp4ChplChapters(tempFile, totalDurationMs, defaultTitle)
                "opus", "ogg", "oga" -> parseOggCommentChapters(tempFile, totalDurationMs, defaultTitle)
                "mka", "mkv", "webm" -> MatroskaAndId3ChapterParser.parseMatroskaFile(tempFile, totalDurationMs, defaultTitle)
                "mp3" -> MatroskaAndId3ChapterParser.parseMp3Id3ChaptersFile(tempFile, totalDurationMs, defaultTitle)
                else -> emptyList()
            }
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private fun resolveReadableLocalFile(uri: Uri): File? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists() && f.canRead()) return f
        }
        return null
    }

    /**
     * Parses Nero `moov -> udta -> chpl` atoms from M4B / M4A / MP4 files.
     */
    internal fun parseMp4ChplChapters(
        file: File,
        totalDurationMs: Long,
        defaultTitle: (Int) -> String = { "#$it" }
    ): List<MediaChapter> {
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val moovRange = findAtom(raf, 0L, len, "moov") ?: return@use emptyList()
                val udtaRange = findAtom(raf, moovRange.first, moovRange.second, "udta") ?: return@use emptyList()
                val chplRange = findAtom(raf, udtaRange.first, udtaRange.second, "chpl") ?: return@use emptyList()
                val payloadSize = (chplRange.second - chplRange.first).toInt()
                if (payloadSize < 9 || payloadSize > 2 * 1024 * 1024) return@use emptyList()
                val bytes = ByteArray(payloadSize)
                raf.seek(chplRange.first)
                raf.readFully(bytes)
                parseChplPayload(bytes, totalDurationMs, defaultTitle)
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseChplPayload(
        bytes: ByteArray,
        totalDurationMs: Long,
        defaultTitle: (Int) -> String = { "#$it" }
    ): List<MediaChapter> = runCatching {
        if (bytes.size < 9) return@runCatching emptyList()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get().toInt() and 0xFF
        buf.position(4) // skip 3 flag bytes
        if (version == 1) {
            if (buf.remaining() < 5) return@runCatching emptyList()
            buf.int // reserved 4 bytes in v1
        }
        if (buf.remaining() < 1) return@runCatching emptyList()
        val count = buf.get().toInt() and 0xFF
        val raw = mutableListOf<Pair<Long, String>>()
        for (i in 0 until count) {
            if (buf.remaining() < 9) break
            // Nero timestamps are in 100-nanosecond ticks (10_000 ticks = 1 ms)
            val startTicks = buf.long
            val startMs = if (startTicks < 0L) 0L else (startTicks / 10_000L)
            val titleLen = buf.get().toInt() and 0xFF
            if (buf.remaining() < titleLen) break
            val titleBytes = ByteArray(titleLen)
            buf.get(titleBytes)
            val title = String(titleBytes, StandardCharsets.UTF_8)
                .trim()
                .ifBlank { defaultTitle(i + 1) }
            raw.add(startMs to title)
        }
        finalizeChapters(raw, totalDurationMs)
    }.getOrDefault(emptyList())

    private fun findAtom(
        raf: RandomAccessFile,
        startOffset: Long,
        endOffset: Long,
        targetType: String
    ): Pair<Long, Long>? {
        var pos = startOffset
        val header = ByteArray(8)
        while (pos + 8 <= endOffset) {
            raf.seek(pos)
            if (raf.read(header) != 8) break
            val size32 = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
            val type = String(header, 4, 4, StandardCharsets.ISO_8859_1)
            var headerSize = 8L
            val boxSize = when (size32) {
                0L -> endOffset - pos
                1L -> {
                    if (pos + 16 > endOffset) break
                    val extSize = raf.readLong()
                    headerSize = 16L
                    extSize
                }
                else -> size32
            }
            if (boxSize < headerSize) break
            val boxEnd = (pos + boxSize).coerceAtMost(endOffset)
            if (type == targetType) {
                return (pos + headerSize) to boxEnd
            }
            pos = boxEnd
        }
        return null
    }

    /**
     * Parses Vorbis/Opus `CHAPTER001=HH:MM:SS.mmm` and `CHAPTER001NAME=...` comment tags from Ogg streams.
     */
    internal fun parseOggCommentChapters(
        file: File,
        totalDurationMs: Long,
        defaultTitle: (Int) -> String = { "#$it" }
    ): List<MediaChapter> {
        return runCatching {
            val maxRead = file.length().coerceAtMost(256L * 1024L).toInt()
            val bytes = ByteArray(maxRead)
            file.inputStream().use { it.read(bytes) }
            val text = String(bytes, StandardCharsets.UTF_8)
            parseVorbisChapterComments(text, totalDurationMs, defaultTitle)
        }.getOrDefault(emptyList())
    }

    internal fun parseVorbisChapterComments(
        rawComments: String,
        totalDurationMs: Long,
        defaultTitle: (Int) -> String = { "#$it" }
    ): List<MediaChapter> {
        val timeRegex = Regex("""CHAPTER(\d{2,4})=(\d{1,2}):(\d{2}):(\d{2})(?:\.(\d{1,3}))?""", RegexOption.IGNORE_CASE)
        val nameRegex = Regex("""CHAPTER(\d{2,4})NAME=([^\u0000\r\n]+)""", RegexOption.IGNORE_CASE)

        val names = buildMap<String, String> {
            nameRegex.findAll(rawComments).forEach { m ->
                put(m.groupValues[1], m.groupValues[2].trim())
            }
        }

        val raw = timeRegex.findAll(rawComments).mapNotNull { m ->
            val key = m.groupValues[1]
            val h = m.groupValues[2].toLongOrNull() ?: return@mapNotNull null
            val min = m.groupValues[3].toLongOrNull() ?: return@mapNotNull null
            val sec = m.groupValues[4].toLongOrNull() ?: return@mapNotNull null
            val fracStr = m.groupValues[5].padEnd(3, '0').take(3)
            val ms = fracStr.toLongOrNull() ?: 0L
            val startMs = ((h * 3600L + min * 60L + sec) * 1000L) + ms
            val title = names[key]?.ifBlank { null } ?: defaultTitle(key.toIntOrNull() ?: 1)
            startMs to title
        }.toList()

        return finalizeChapters(raw, totalDurationMs)
    }

    private fun extractViaFfprobe(
        filePath: String,
        totalDurationMs: Long,
        defaultTitle: (Int) -> String
    ): List<MediaChapter> {
        return runCatching {
            val session = FFprobeKit.getMediaInformation(filePath)
            val info = session.mediaInformation ?: return@runCatching emptyList()
            val chapters = info.chapters ?: return@runCatching emptyList()
            val raw = chapters.mapIndexedNotNull { idx, ch ->
                val startSec = ch.startTime?.toDoubleOrNull() ?: return@mapIndexedNotNull null
                val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
                val title = ch.tags?.optString("title")?.takeIf { it.isNotBlank() }
                    ?: defaultTitle(idx + 1)
                startMs to title
            }
            finalizeChapters(raw, totalDurationMs)
        }.getOrDefault(emptyList())
    }

    private fun finalizeChapters(
        raw: List<Pair<Long, String>>,
        totalDurationMs: Long
    ): List<MediaChapter> {
        if (raw.isEmpty()) return emptyList()
        val sorted = raw.sortedBy { it.first }
        return sorted.mapIndexed { idx, (startMs, title) ->
            val nextStart = sorted.getOrNull(idx + 1)?.first
            val endMs = when {
                nextStart != null && nextStart > startMs -> nextStart
                totalDurationMs > startMs -> totalDurationMs
                else -> startMs
            }
            MediaChapter(
                index = idx,
                title = title,
                startMs = startMs,
                endMs = endMs
            )
        }
    }
}
