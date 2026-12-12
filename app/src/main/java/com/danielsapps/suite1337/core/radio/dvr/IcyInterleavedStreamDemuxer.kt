package com.danielsapps.suite1337.core.radio.dvr

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.music.tags.AudioTagCodec
import com.danielsapps.suite1337.core.music.tags.AudioTagData
import com.danielsapps.suite1337.core.radio.ParsedIcyTrack
import com.danielsapps.suite1337.core.radio.RadioIcyMetadataParser
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class DvrDemuxResult(
    val totalAudioBytes: Long,
    val totalNetworkBytes: Long,
    val trackSplitCount: Int,
    val lastTrack: ParsedIcyTrack?
)

/**
 * Pure-JVM lossless ICY-interleaved HTTP audio stream demuxer (`icy-metaint`).
 * - Passes raw audio frames straight to segment output streams (`-c copy` lossless dump).
 * - Strips out-of-band `icy-metaint` metadata blocks so output files never contain glitches.
 * - Emits deduplicated `StreamTitle` track changes and supports safe auto-splitting with a
 *   minimum byte threshold (`minSegmentBytesForSplit`) so empty header fragments are never emitted.
 */
class IcyInterleavedStreamDemuxer(
    private val icyMetaInt: Int?,
    private val autoSplitOnIcyChange: Boolean,
    private val minSegmentBytesForSplit: Long = DEFAULT_MIN_SPLIT_BYTES,
    private val maxDurationMs: Long = 0L,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    interface SegmentSink {
        fun openNextSegment(track: ParsedIcyTrack?, segmentIndex: Int): OutputStream
        fun closeCurrentSegment(track: ParsedIcyTrack?, bytesWritten: Long, segmentIndex: Int)
    }

    fun demux(
        input: InputStream,
        sink: SegmentSink,
        isCancelled: () -> Boolean = { false },
        onTrackChanged: (ParsedIcyTrack) -> Unit = {},
        onBytesRead: (networkBytesDelta: Long) -> Unit = {},
        onProgress: (totalAudioBytes: Long, splitCount: Int, currentTrack: ParsedIcyTrack?) -> Unit = { _, _, _ -> }
    ): DvrDemuxResult {
        val metaInterval = icyMetaInt?.takeIf { it > 0 }
        val startMs = clockMs()
        val deadlineMs = if (maxDurationMs > 0L) startMs + maxDurationMs else Long.MAX_VALUE

        val buf = ByteArray(16 * 1024)
        var bytesUntilMeta = metaInterval ?: Int.MAX_VALUE
        var segmentIndex = 0
        var splitCount = 0
        var currentTrack: ParsedIcyTrack? = null
        var currentSegBytes = 0L
        var totalAudioBytes = 0L
        var totalNetworkBytes = 0L
        var pendingSplitTrack: ParsedIcyTrack? = null

        var activeOut: OutputStream = sink.openNextSegment(null, segmentIndex)
        var lastProgressEmitMs = startMs

        try {
            while (!isCancelled() && clockMs() < deadlineMs) {
                val maxRead = if (metaInterval != null) {
                    minOf(buf.size, bytesUntilMeta.coerceAtLeast(1))
                } else {
                    buf.size
                }
                val read = input.read(buf, 0, maxRead)
                if (read <= 0) break
                totalNetworkBytes += read
                onBytesRead(read.toLong())

                // If a title change arrived while the current segment was tiny, wait until threshold.
                val waitingTrack = pendingSplitTrack
                if (autoSplitOnIcyChange && waitingTrack != null && currentSegBytes >= minSegmentBytesForSplit) {
                    activeOut.flush()
                    sink.closeCurrentSegment(currentTrack, currentSegBytes, segmentIndex)
                    segmentIndex += 1
                    splitCount += 1
                    currentTrack = waitingTrack
                    pendingSplitTrack = null
                    currentSegBytes = 0L
                    activeOut = sink.openNextSegment(currentTrack, segmentIndex)
                }

                activeOut.write(buf, 0, read)
                currentSegBytes += read
                totalAudioBytes += read

                if (metaInterval != null) {
                    bytesUntilMeta -= read
                    if (bytesUntilMeta <= 0) {
                        val lenByte = input.read()
                        if (lenByte < 0) break
                        totalNetworkBytes += 1
                        onBytesRead(1L)
                        val metaLen = (lenByte and 0xFF) * 16
                        if (metaLen > 0) {
                            val metaBytes = readFullyUpTo(input, metaLen)
                            totalNetworkBytes += metaBytes.size
                            onBytesRead(metaBytes.size.toLong())
                            val parsed = RadioIcyMetadataParser.parseRawIcyBlock(metaBytes)
                            if (parsed != null &&
                                !parsed.rawStreamTitle.equals(currentTrack?.rawStreamTitle, ignoreCase = true)
                            ) {
                                onTrackChanged(parsed)
                                if (autoSplitOnIcyChange) {
                                    if (currentSegBytes >= minSegmentBytesForSplit) {
                                        activeOut.flush()
                                        sink.closeCurrentSegment(currentTrack, currentSegBytes, segmentIndex)
                                        segmentIndex += 1
                                        splitCount += 1
                                        currentTrack = parsed
                                        pendingSplitTrack = null
                                        currentSegBytes = 0L
                                        activeOut = sink.openNextSegment(currentTrack, segmentIndex)
                                    } else {
                                        // Hold until segment has at least `minSegmentBytesForSplit` audio bytes.
                                        pendingSplitTrack = parsed
                                        currentTrack = parsed
                                    }
                                } else {
                                    currentTrack = parsed
                                }
                            }
                        }
                        bytesUntilMeta = metaInterval
                    }
                }

                val now = clockMs()
                if (now - lastProgressEmitMs >= 500L) {
                    lastProgressEmitMs = now
                    onProgress(totalAudioBytes, splitCount, currentTrack)
                }
            }
        } finally {
            runCatching { activeOut.flush() }
            sink.closeCurrentSegment(currentTrack, currentSegBytes, segmentIndex)
            onProgress(totalAudioBytes, splitCount, currentTrack)
        }

        return DvrDemuxResult(
            totalAudioBytes = totalAudioBytes,
            totalNetworkBytes = totalNetworkBytes,
            trackSplitCount = splitCount,
            lastTrack = currentTrack
        )
    }

    private fun readFullyUpTo(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(out, offset, count - offset)
            if (read <= 0) return if (offset == 0) ByteArray(0) else out.copyOf(offset)
            offset += read
        }
        return out
    }

    companion object {
        const val DEFAULT_MIN_SPLIT_BYTES = 4_096L
    }
}

/**
 * Pure-JVM sanitized filename builder for DVR lossless segments and track-split files.
 */
object DvrSegmentNamer {

    private val SUPPORTED_CONTAINERS = setOf("mp3", "aac", "ogg", "opus", "flac", "m4a", "mkv", "ts")

    fun normalizeContainerExt(rawExt: String?): String {
        val clean = rawExt?.trim()?.trimStart('.')?.lowercase(Locale.US).orEmpty()
        return if (clean in SUPPORTED_CONTAINERS) clean else "mp3"
    }

    fun mimeTypeForContainer(ext: String): String = when (normalizeContainerExt(ext)) {
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "m4a" -> "audio/mp4"
        "ogg" -> "audio/ogg"
        "opus" -> "audio/opus"
        "flac" -> "audio/flac"
        "mkv" -> "video/x-matroska"
        "ts" -> "video/mp2t"
        else -> "audio/mpeg"
    }

    fun buildSegmentFileName(
        stationName: String,
        track: ParsedIcyTrack?,
        segmentIndex: Int,
        containerExt: String,
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        val ext = normalizeContainerExt(containerExt)
        val stem = if (track != null && (track.title.isNotBlank() || track.artist.isNotBlank())) {
            val base = RadioIcyMetadataParser.sanitizeTrackFileStem(
                artist = track.artist,
                title = track.title.ifBlank { track.rawStreamTitle },
                fallbackName = stationName
            )
            if (segmentIndex > 0) "${base} (${segmentIndex + 1})" else base
        } else {
            val stationStem = RadioIcyMetadataParser.sanitizeFolderSegment(stationName, "Radio")
            val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
                timeZone = TimeZone.getDefault()
            }
            val part = String.format(Locale.US, "%02d", (segmentIndex + 1).coerceAtLeast(1))
            "${stationStem}_${fmt.format(Date(timestampMs))}_part$part"
        }
        return "$stem.$ext"
    }

    fun buildExportRelativeFolder(stationName: String): String {
        val safeStation = RadioIcyMetadataParser.sanitizeFolderSegment(stationName, "Radio")
        return "Music/1337 Suite/Radio Recordings/$safeStation"
    }
}

/**
 * Losslessly writes ID3v2.4 (`.mp3`) or Vorbis Comments (`.flac`) via [AudioTagCodec] and
 * falls back to `FFmpegKit -c copy -metadata ...` for `.aac`/`.m4a`/`.ogg`/`.opus`/`.mkv`/`.ts`
 * without breaking pure-JVM unit tests when native FFmpeg is unavailable.
 */
object DvrSegmentAudioTagger {

    fun tagSegmentLosslessly(
        sourceFile: File,
        containerExt: String,
        stationName: String,
        track: ParsedIcyTrack?
    ): File {
        if (!sourceFile.exists() || sourceFile.length() == 0L || track == null) return sourceFile
        val ext = DvrSegmentNamer.normalizeContainerExt(containerExt)
        val tags = AudioTagData(
            title = track.title.ifBlank { track.rawStreamTitle },
            artist = track.artist,
            album = stationName.trim()
        )
        val tempFile = File(sourceFile.parentFile ?: return sourceFile, "${sourceFile.nameWithoutExtension}.tagged.$ext")
        return try {
            val taggedDirect = if (ext == "mp3" || ext == "flac") {
                runCatching { AudioTagCodec.writeTagsToFile(sourceFile, tempFile, ext, tags) }.getOrDefault(false)
            } else {
                false
            }
            if (taggedDirect && tempFile.exists() && tempFile.length() > 0L) {
                if (tempFile.renameTo(sourceFile)) sourceFile else tempFile
            } else if (ext in setOf("aac", "m4a", "ogg", "opus", "mkv", "ts")) {
                val cmd = buildString {
                    append("-y -i ").append(quoteArg(sourceFile.absolutePath))
                    append(" -c copy")
                    if (tags.title.isNotBlank()) append(" -metadata ").append(quoteArg("title=${tags.title}"))
                    if (tags.artist.isNotBlank()) append(" -metadata ").append(quoteArg("artist=${tags.artist}"))
                    if (tags.album.isNotBlank()) append(" -metadata ").append(quoteArg("album=${tags.album}"))
                    append(' ').append(quoteArg(tempFile.absolutePath))
                }
                val rc = runCatching { FFmpegKit.execute(cmd).returnCode }.getOrNull()
                if (rc != null && ReturnCode.isSuccess(rc) && tempFile.exists() && tempFile.length() > 0L) {
                    if (tempFile.renameTo(sourceFile)) sourceFile else tempFile
                } else {
                    runCatching { tempFile.delete() }
                    sourceFile
                }
            } else {
                runCatching { tempFile.delete() }
                sourceFile
            }
        } catch (_: Throwable) {
            runCatching { tempFile.delete() }
            sourceFile
        }
    }

    private fun quoteArg(raw: String): String =
        "'" + raw.replace("'", "'\\''") + "'"
}
