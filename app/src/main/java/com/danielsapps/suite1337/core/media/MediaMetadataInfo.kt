package com.danielsapps.suite1337.core.media

import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import java.util.Locale

data class VideoStreamInfo(
    val codecMime: String,
    val codecLabel: String,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val frameRate: Float?,
    val bitrateBps: Long?,
    val profile: Int?,
    val isHdr: Boolean,
    val bitDepth: Int = if (isHdr) 10 else 8,
    val colorTransferName: String? = null,
    val pixelFormat: String? = null,
    val isAttachedPic: Boolean = false,
    val codecNameRaw: String? = null,
    val profileName: String? = null
) {
    val displayWidth: Int
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) height else width

    val displayHeight: Int
        get() = if (rotationDegrees == 90 || rotationDegrees == 270) width else height

    val resolutionLabel: String
        get() = "${displayWidth}x${displayHeight}"

    val isTenBitOrHdr: Boolean
        get() = isHdr || bitDepth >= 10
}

data class AudioStreamInfo(
    val codecMime: String,
    val codecLabel: String,
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitrateBps: Long?,
    val trackIndex: Int = 0,
    val language: String? = null,
    val codecNameRaw: String? = null,
    val title: String? = null,
    val channelLayout: String? = null
) {
    val channelsLabel: String
        get() = when (channelCount) {
            1 -> "Mono (1 ch)"
            2 -> "Stereo (2 ch)"
            6 -> "5.1 Surround (6 ch)"
            8 -> "7.1 Surround (8 ch)"
            else -> "$channelCount ch"
        }

    fun channelsUiText(): UiText = when (channelCount) {
        1 -> UiText.StringResource(R.string.media_channels_mono)
        2 -> UiText.StringResource(R.string.media_channels_stereo)
        6 -> UiText.StringResource(R.string.media_channels_surround_51)
        8 -> UiText.StringResource(R.string.media_channels_surround_71)
        else -> UiText.StringResource(R.string.media_channels_count, channelCount)
    }
}

data class ExifMetadataInfo(
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val lensModel: String? = null,
    val dateTimeOriginal: String? = null,
    val exposureTime: String? = null,
    val fNumber: String? = null,
    val iso: String? = null,
    val focalLength: String? = null,
    val gpsLatitude: Double? = null,
    val gpsLongitude: Double? = null,
    val software: String? = null,
    val orientation: Int = 0,
    val hasDeviceSerialOrOwner: Boolean = false
) {
    val hasGps: Boolean
        get() = gpsLatitude != null && gpsLongitude != null

    val hasSensitiveMetadata: Boolean
        get() = hasGps ||
            !cameraMake.isNullOrBlank() ||
            !cameraModel.isNullOrBlank() ||
            !dateTimeOriginal.isNullOrBlank() ||
            !software.isNullOrBlank() ||
            hasDeviceSerialOrOwner

    val cameraSummary: String?
        get() = listOfNotNull(
            cameraMake?.takeIf { it.isNotBlank() },
            cameraModel?.takeIf { it.isNotBlank() }
        ).distinct().joinToString(" ").takeIf { it.isNotBlank() }

    val exposureSummary: String?
        get() = listOfNotNull(
            fNumber?.takeIf { it.isNotBlank() }?.let { "f/$it" },
            exposureTime?.takeIf { it.isNotBlank() }?.let { "${it}s" },
            iso?.takeIf { it.isNotBlank() }?.let { "ISO $it" },
            focalLength?.takeIf { it.isNotBlank() }?.let { "${it}mm" }
        ).joinToString(" • ").takeIf { it.isNotBlank() }
}

data class ImageStreamInfo(
    val formatLabel: String,
    val width: Int,
    val height: Int,
    val colorSpaceName: String?,
    val hasUltraHdrGainmap: Boolean,
    val isAnimated: Boolean = false,
    val exif: ExifMetadataInfo? = null
) {
    val resolutionLabel: String
        get() = "${width}x${height}"

    val megapixelsLabel: String
        get() = String.format(Locale.US, "%.1f MP", (width.toLong() * height.toLong()) / 1_000_000.0)
}

data class EmbeddedMediaTags(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val year: String = "",
    val genre: String = "",
    val trackNumber: String = "",
    val comment: String = "",
    val hasEmbeddedCoverArt: Boolean = false
)

data class SubtitleTrackInfo(
    val trackIndex: Int,
    val mimeType: String,
    val language: String?,
    val codecNameRaw: String? = null,
    val title: String? = null,
    val isBitmapSubtitle: Boolean = false
) {
    val displayLabel: String
        get() {
            val lang = language?.takeIf { it.isNotBlank() }?.uppercase(Locale.US) ?: "UND"
            val fmt = (codecNameRaw ?: mimeType.substringAfter('/')).uppercase(Locale.US)
            val suffix = title?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
            return "#${trackIndex + 1} $lang ($fmt)$suffix"
        }
}

data class MediaMetadataInfo(
    val uri: Uri,
    val fileName: String,
    val fileSizeBytes: Long?,
    val containerMimeType: String?,
    val containerExtension: String,
    val durationMs: Long,
    val overallBitrateBps: Long?,
    val videoStream: VideoStreamInfo?,
    val audioStream: AudioStreamInfo?,
    val audioStreams: List<AudioStreamInfo> = listOfNotNull(audioStream),
    val subtitleTracks: List<SubtitleTrackInfo> = emptyList(),
    val tags: EmbeddedMediaTags = EmbeddedMediaTags(),
    val imageStream: ImageStreamInfo? = null,
    val isTrackerOrMidi: Boolean = MediaFormatRegistry.isTrackerExtension(containerExtension) ||
        MediaFormatRegistry.isMidiExtension(containerExtension),
    val hasEmbeddedCoverArt: Boolean = tags.hasEmbeddedCoverArt,
    val inspectionBackend: String = "MediaExtractor"
) {
    val hasVideo: Boolean get() = videoStream != null && !videoStream.isAttachedPic
    val hasAudio: Boolean get() = audioStream != null || audioStreams.isNotEmpty() || isTrackerOrMidi
    val isAudioOnly: Boolean get() = !hasVideo && !isImage && hasAudio
    val isImage: Boolean get() = imageStream != null

    val formattedDuration: String
        get() = formatDurationMs(durationMs)

    val formattedFileSize: String
        get() = fileSizeBytes?.let { formatBytes(it) } ?: "Unknown size"

    fun formattedFileSizeUiText(): UiText =
        fileSizeBytes?.let { UiText.DynamicString(formatBytes(it)) }
            ?: UiText.StringResource(R.string.media_size_unknown)

    fun toTechnicalReport(): String = buildString {
        appendLine("=== Media Inspection Report ===")
        appendLine("Inspector: $inspectionBackend")
        appendLine("File: $fileName")
        appendLine("Size: $formattedFileSize")
        appendLine("Container: ${containerMimeType ?: "Unknown"} (.${containerExtension})")
        if (!isImage) {
            appendLine("Duration: $formattedDuration (${durationMs} ms)")
            overallBitrateBps?.let { appendLine("Overall Bitrate: ${formatBitrate(it)}") }
        }
        if (isTrackerOrMidi) {
            appendLine("Synthesis Source: Tracker / MIDI (renders via LibVLC --sout WAV)")
        }
        imageStream?.let { img ->
            appendLine()
            appendLine("--- Image Details ---")
            appendLine("Format: ${img.formatLabel}")
            appendLine("Dimensions: ${img.resolutionLabel} (${img.megapixelsLabel})")
            img.colorSpaceName?.let { appendLine("Color Space: $it") }
            appendLine("Ultra HDR Gainmap: ${if (img.hasUltraHdrGainmap) "Present" else "None"}")
            if (img.isAnimated) appendLine("Animated: Yes")
            img.exif?.let { ex ->
                appendLine()
                appendLine("--- EXIF Metadata ---")
                ex.cameraSummary?.let { appendLine("Camera: $it") }
                ex.lensModel?.takeIf { it.isNotBlank() }?.let { appendLine("Lens: $it") }
                ex.exposureSummary?.let { appendLine("Exposure: $it") }
                ex.dateTimeOriginal?.takeIf { it.isNotBlank() }?.let { appendLine("Captured: $it") }
                if (ex.hasGps) {
                    appendLine(
                        "GPS Location: ${String.format(Locale.US, "%.5f, %.5f", ex.gpsLatitude, ex.gpsLongitude)}"
                    )
                } else {
                    appendLine("GPS Location: None")
                }
            }
        }
        videoStream?.takeIf { !it.isAttachedPic }?.let { v ->
            appendLine()
            appendLine("--- Video Stream ---")
            appendLine("Codec: ${v.codecLabel} (${v.codecMime}${v.codecNameRaw?.let { " / $it" }.orEmpty()})")
            appendLine("Resolution: ${v.resolutionLabel} (raw ${v.width}x${v.height}, rot ${v.rotationDegrees}°)")
            v.frameRate?.let { appendLine("Frame Rate: ${String.format(Locale.US, "%.2f", it)} fps") }
            v.bitrateBps?.let { appendLine("Video Bitrate: ${formatBitrate(it)}") }
            appendLine("Color / Bit Depth: ${v.bitDepth}-bit ${if (v.isHdr) "HDR (${v.colorTransferName ?: "PQ/HLG"})" else "SDR"}")
        }
        val allAudio = audioStreams.ifEmpty { listOfNotNull(audioStream) }
        if (allAudio.isNotEmpty()) {
            appendLine()
            appendLine("--- Audio Streams (${allAudio.size}) ---")
            allAudio.forEachIndexed { idx, a ->
                val lang = a.language?.takeIf { it.isNotBlank() } ?: "und"
                appendLine("Track #${idx + 1} ($lang): ${a.codecLabel} (${a.codecMime}), ${a.sampleRateHz} Hz, ${a.channelsLabel}")
                a.bitrateBps?.let { appendLine("  Bitrate: ${formatBitrate(it)}") }
            }
        }
        if (subtitleTracks.isNotEmpty()) {
            appendLine()
            appendLine("--- Subtitle Streams (${subtitleTracks.size}) ---")
            subtitleTracks.forEach { s ->
                appendLine("Track #${s.trackIndex + 1}: ${s.codecNameRaw ?: s.mimeType} (${s.language ?: "und"})${if (s.isBitmapSubtitle) " [Bitmap]" else ""}")
            }
        }
        if (hasEmbeddedCoverArt) {
            appendLine()
            appendLine("Embedded Cover Art: Present")
        }
    }

    companion object {
        fun formatDurationMs(ms: Long): String {
            val safeMs = ms.coerceAtLeast(0L)
            val totalSeconds = safeMs / 1000
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            val millis = (safeMs % 1000) / 10
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d.%02d", hours, minutes, seconds, millis)
            } else {
                String.format(Locale.US, "%02d:%02d.%02d", minutes, seconds, millis)
            }
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
            val mb = kb / 1024.0
            if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb)
            val gb = mb / 1024.0
            return String.format(Locale.US, "%.2f GB", gb)
        }

        fun formatBitrate(bps: Long): String {
            return when {
                bps >= 1_000_000L -> String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0)
                bps >= 1_000L -> String.format(Locale.US, "%d kbps", bps / 1_000L)
                else -> "$bps bps"
            }
        }
    }
}
