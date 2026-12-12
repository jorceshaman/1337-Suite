package com.danielsapps.suite1337.core.media

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.DeviceCodecCapabilityChecker
import com.danielsapps.suite1337.core.player.EncoderCapabilitySnapshot
import com.danielsapps.suite1337.core.ui.UiText
import java.io.File
import java.util.Locale

/**
 * Which sections of the single-pass Media Studio form are applicable to the probed input.
 * Nothing renders until a file is loaded ([isLoaded]) and probed.
 */
data class StudioCapabilities(
    val isLoaded: Boolean = false,
    val hasVideo: Boolean = false,
    val hasAudio: Boolean = false,
    val hasEmbeddedSubtitles: Boolean = false,
    val hasAttachedSubtitleFiles: Boolean = false,
    val isImage: Boolean = false,
    val isHdrOrTenBit: Boolean = false,
    val hasGainmap: Boolean = false,
    val hasGps: Boolean = false,
    val isTrackerOrMidi: Boolean = false
) {
    /** Video section: Container, Video Codec, Resolution, Frame Rate, Quality, Aspect/Crop, Rotation, Speed... */
    val showVideoSection: Boolean get() = isLoaded && hasVideo && !isImage

    /** Audio section (hidden on silent videos): needs an audio, tracker or MIDI stream. */
    val showAudioSection: Boolean get() = isLoaded && hasAudio && !isImage

    /** *Output Mode* (Video + Audio vs Audio Only) only makes sense when both streams exist. */
    val showOutputMode: Boolean get() = showVideoSection && showAudioSection

    val showSubtitleSection: Boolean
        get() = isLoaded && !isImage && (hasEmbeddedSubtitles || hasAttachedSubtitleFiles)

    val showPhotoSection: Boolean get() = isLoaded && isImage

    /** *HDR → SDR Tone Map* only for 10-bit / HDR sources. */
    val showHdrToneMap: Boolean get() = showVideoSection && isHdrOrTenBit

    val showGainmapOption: Boolean get() = showPhotoSection && hasGainmap

    val showTrimTimeline: Boolean get() = isLoaded && !isImage && (hasVideo || hasAudio)

    /**
     * Resolves a deep-link scroll target to a section that actually exists for this input (drawer
     * tool shortcuts pick a file, load the unified form, then scroll here). `null` = nothing to scroll to.
     */
    fun resolveSection(target: StudioSection): StudioSection? = when (target) {
        StudioSection.TIMELINE -> if (showTrimTimeline) target else photoFallback()
        StudioSection.VIDEO, StudioSection.CROP_PAD -> if (showVideoSection) target else photoFallback()
        StudioSection.AUDIO -> target.takeIf { showAudioSection }
        StudioSection.SUBTITLES -> target.takeIf { showSubtitleSection }
        StudioSection.PHOTO -> target.takeIf { showPhotoSection }
        StudioSection.TAGS -> target.takeIf { isLoaded && hasAudio && !isImage }
        StudioSection.EXTRAS -> target.takeIf { isLoaded && hasVideo && !isImage }
    }

    private fun photoFallback(): StudioSection? = StudioSection.PHOTO.takeIf { showPhotoSection }

    companion object {
        fun from(
            meta: MediaMetadataInfo?,
            attachedSubtitleFileCount: Int = 0,
            externalSubtitleChosen: Boolean = false
        ): StudioCapabilities {
            if (meta == null) return StudioCapabilities()
            val image = meta.imageStream
            return StudioCapabilities(
                isLoaded = true,
                hasVideo = meta.hasVideo,
                hasAudio = meta.hasAudio,
                hasEmbeddedSubtitles = meta.subtitleTracks.isNotEmpty(),
                hasAttachedSubtitleFiles = attachedSubtitleFileCount > 0 || externalSubtitleChosen,
                isImage = meta.isImage,
                isHdrOrTenBit = meta.videoStream?.isTenBitOrHdr == true,
                hasGainmap = image?.hasUltraHdrGainmap == true,
                hasGps = image?.exif?.hasGps == true,
                isTrackerOrMidi = meta.isTrackerOrMidi
            )
        }
    }
}

/**
 * Labels for the default `Original (<probed source spec>)` dropdown entry of every selector.
 */
object StudioOriginalLabels {
    fun container(meta: MediaMetadataInfo?): UiText {
        val ext = meta?.containerExtension?.uppercase(Locale.US)?.ifBlank { null }
            ?.let { UiText.DynamicString(it) }
            ?: UiText.StringResource(R.string.studio_orig_source_fallback)
        return UiText.StringResource(R.string.studio_orig_value, ext)
    }

    fun videoCodec(meta: MediaMetadataInfo?): UiText {
        val v = meta?.videoStream ?: return UiText.StringResource(R.string.studio_orig_copy_generic)
        return UiText.StringResource(R.string.studio_orig_video_copy, v.codecLabel)
    }

    fun resolution(meta: MediaMetadataInfo?): UiText {
        val v = meta?.videoStream ?: return UiText.StringResource(R.string.studio_orig_plain)
        return UiText.StringResource(R.string.studio_orig_resolution, v.displayWidth, v.displayHeight)
    }

    fun frameRate(meta: MediaMetadataInfo?): UiText {
        val fps = meta?.videoStream?.frameRate ?: return UiText.StringResource(R.string.studio_orig_plain)
        return UiText.StringResource(R.string.studio_orig_fps, formatFps(fps))
    }

    fun audioCodec(meta: MediaMetadataInfo?, trackIndex: Int = 0): UiText {
        val a = meta?.audioStreams?.getOrNull(trackIndex) ?: meta?.audioStream
            ?: return UiText.StringResource(R.string.studio_orig_copy_generic)
        val kbps = a.bitrateBps?.takeIf { it > 0L }?.let { (it + 500L) / 1000L }
        return if (kbps != null) {
            UiText.StringResource(R.string.studio_orig_audio_copy_bps, a.codecLabel, kbps)
        } else {
            UiText.StringResource(R.string.studio_orig_audio_copy, a.codecLabel)
        }
    }

    fun audioBitrate(meta: MediaMetadataInfo?, trackIndex: Int = 0): UiText {
        val kbps = (meta?.audioStreams?.getOrNull(trackIndex) ?: meta?.audioStream)
            ?.bitrateBps?.takeIf { it > 0L }?.let { (it + 500L) / 1000L }
        return if (kbps != null) {
            UiText.StringResource(R.string.studio_orig_kbps, kbps)
        } else {
            UiText.StringResource(R.string.studio_orig_plain)
        }
    }

    fun sampleRate(meta: MediaMetadataInfo?, trackIndex: Int = 0): UiText {
        val hz = (meta?.audioStreams?.getOrNull(trackIndex) ?: meta?.audioStream)?.sampleRateHz
            ?: return UiText.StringResource(R.string.studio_orig_plain)
        return UiText.StringResource(R.string.studio_orig_khz, formatKhz(hz))
    }

    fun channels(meta: MediaMetadataInfo?, trackIndex: Int = 0): UiText {
        val a = meta?.audioStreams?.getOrNull(trackIndex) ?: meta?.audioStream
            ?: return UiText.StringResource(R.string.studio_orig_plain)
        return UiText.StringResource(R.string.studio_orig_value, a.channelsUiText())
    }

    fun subtitles(meta: MediaMetadataInfo?): UiText = if (meta?.subtitleTracks?.isNotEmpty() == true) {
        UiText.StringResource(R.string.studio_orig_subs_keep)
    } else {
        UiText.StringResource(R.string.studio_orig_subs_none)
    }

    fun rotation(meta: MediaMetadataInfo?): UiText =
        UiText.StringResource(R.string.studio_orig_rotation, meta?.videoStream?.rotationDegrees ?: 0)

    fun imageFormat(meta: MediaMetadataInfo?): UiText {
        val label = (meta?.imageStream?.formatLabel
            ?: meta?.containerExtension?.uppercase(Locale.US)?.ifBlank { null })
            ?.let { UiText.DynamicString(it) }
            ?: UiText.StringResource(R.string.studio_orig_source_fallback)
        return UiText.StringResource(R.string.studio_orig_value, label)
    }

    fun imageDimensions(meta: MediaMetadataInfo?): UiText {
        val i = meta?.imageStream ?: return UiText.StringResource(R.string.studio_orig_plain)
        return UiText.StringResource(R.string.studio_orig_resolution, i.width, i.height)
    }

    fun imageQuality(): UiText = UiText.StringResource(R.string.studio_orig_best_quality)

    fun exif(meta: MediaMetadataInfo?): UiText = if (meta?.imageStream?.exif?.hasGps == true) {
        UiText.StringResource(R.string.studio_orig_exif_gps)
    } else {
        UiText.StringResource(R.string.studio_orig_exif_keep)
    }

    fun gainmap(): UiText = UiText.StringResource(R.string.studio_orig_gainmap)

    fun formatFps(fps: Float): String =
        if (kotlin.math.abs(fps - fps.toInt()) < 0.01f) fps.toInt().toString()
        else String.format(Locale.US, "%.2f", fps).trimEnd('0').trimEnd('.')

    private fun formatKhz(hz: Int): String {
        val khz = hz / 1000.0
        return if (hz % 1000 == 0) (hz / 1000).toString() else String.format(Locale.US, "%.1f", khz)
    }
}

/**
 * Single source of truth for `-c:v copy` / `-c:a copy` routing. While the video or audio dropdowns
 * stay on **Original** and no filter forces a re-encode, the stream is copied untouched.
 */
data class StreamCopyInputs(
    val hasVideoInOutput: Boolean,
    val hasAudioInOutput: Boolean,
    val hasMultiCut: Boolean = false,
    val hasCoverImageToVideo: Boolean = false,
    val videoCodecIsOriginal: Boolean = true,
    val hasVisualFilters: Boolean = false,
    val hasExplicitVideoBitrate: Boolean = false,
    val hasVideoQualityOverride: Boolean = false,
    val hasTargetHeight: Boolean = false,
    val audioCodecIsOriginal: Boolean = true,
    val hasAudioFilters: Boolean = false,
    val isTrackerOrMidi: Boolean = false,
    val hasSampleRateOverride: Boolean = false,
    val hasChannelOverride: Boolean = false,
    val hasAudioBitrateOverride: Boolean = false
)

data class StreamCopyPlan(
    val videoCopy: Boolean,
    val audioCopy: Boolean,
    val videoNeedsReencode: Boolean,
    val audioNeedsReencode: Boolean,
    val isPureRemux: Boolean
)

object StudioStreamCopyPolicy {
    fun plan(input: StreamCopyInputs): StreamCopyPlan {
        val videoNeedsReencode = input.hasVideoInOutput && (
            input.hasCoverImageToVideo ||
                input.hasMultiCut ||
                !input.videoCodecIsOriginal ||
                input.hasVisualFilters ||
                input.hasExplicitVideoBitrate ||
                input.hasVideoQualityOverride ||
                input.hasTargetHeight
            )
        val audioNeedsReencode = input.hasAudioInOutput && (
            input.isTrackerOrMidi ||
                input.hasMultiCut ||
                !input.audioCodecIsOriginal ||
                input.hasAudioFilters ||
                input.hasSampleRateOverride ||
                input.hasChannelOverride ||
                input.hasAudioBitrateOverride
            )
        return StreamCopyPlan(
            videoCopy = input.hasVideoInOutput && !videoNeedsReencode,
            audioCopy = input.hasAudioInOutput && !audioNeedsReencode,
            videoNeedsReencode = videoNeedsReencode,
            audioNeedsReencode = audioNeedsReencode,
            isPureRemux = !videoNeedsReencode && !audioNeedsReencode && !input.hasMultiCut
        )
    }
}

/** Inline dropdown flag produced via [ContainerCodecCompatibilityGuard] for each candidate option. */
data class StudioOptionFlag(val compatible: Boolean, val reason: UiText? = null)

object StudioOptionCompatibility {
    fun container(
        base: StudioCompatibilityInput,
        source: MediaMetadataInfo?,
        candidate: ContainerFormat,
        capabilities: EncoderCapabilitySnapshot = DeviceCodecCapabilityChecker.encoderCapabilities
    ): StudioOptionFlag = flag(base.copy(container = candidate), source, capabilities)

    fun videoCodec(
        base: StudioCompatibilityInput,
        source: MediaMetadataInfo?,
        candidate: VideoCodecOption,
        capabilities: EncoderCapabilitySnapshot = DeviceCodecCapabilityChecker.encoderCapabilities
    ): StudioOptionFlag = flag(base.copy(videoCodec = candidate), source, capabilities)

    fun audioCodec(
        base: StudioCompatibilityInput,
        source: MediaMetadataInfo?,
        candidate: AudioCodecOption,
        capabilities: EncoderCapabilitySnapshot = DeviceCodecCapabilityChecker.encoderCapabilities
    ): StudioOptionFlag = flag(base.copy(audioCodec = candidate), source, capabilities)

    private fun flag(
        input: StudioCompatibilityInput,
        source: MediaMetadataInfo?,
        capabilities: EncoderCapabilitySnapshot
    ): StudioOptionFlag {
        val report = ContainerCodecCompatibilityGuard.evaluate(input, source, capabilities)
        val blocking = report.blockingIssues.firstOrNull()
        return if (blocking == null) StudioOptionFlag(true) else StudioOptionFlag(false, blocking.title)
    }
}

/** Finds `.srt` / `.vtt` / `.ass` / `.ssa` sidecars sitting next to a local video file. */
object SidecarSubtitleFinder {
    private val EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")

    fun find(mediaFile: File?): List<File> {
        if (mediaFile == null) return emptyList()
        val dir = mediaFile.parentFile ?: return emptyList()
        val base = mediaFile.nameWithoutExtension
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return emptyList()
        return children
            .filter { it.isFile && it.extension.lowercase(Locale.US) in EXTENSIONS }
            .filter { it.nameWithoutExtension.equals(base, ignoreCase = true) ||
                it.nameWithoutExtension.startsWith("$base.", ignoreCase = true) }
            .sortedBy { it.name.lowercase(Locale.US) }
    }
}

/** Scroll targets inside the unified Studio form (drawer tool shortcuts load the file then scroll here). */
enum class StudioSection { TIMELINE, VIDEO, CROP_PAD, AUDIO, SUBTITLES, PHOTO, TAGS, EXTRAS }

/** Maps probed file extensions to the real output container / still-image encoder for `Original (�)`. */
object StudioOriginalResolver {
    fun containerFromExtension(ext: String?): ContainerFormat? = when (ext?.lowercase(Locale.US)) {
        "mp4" -> ContainerFormat.MP4
        "m4v" -> ContainerFormat.M4V
        "mkv" -> ContainerFormat.MKV
        "webm" -> ContainerFormat.WEBM
        "mov" -> ContainerFormat.MOV
        "avi" -> ContainerFormat.AVI
        "wmv" -> ContainerFormat.WMV
        "flv" -> ContainerFormat.FLV
        "ts", "mts", "m2ts" -> ContainerFormat.TS
        "m4a" -> ContainerFormat.M4A
        "opus" -> ContainerFormat.OPUS
        "ogg", "oga" -> ContainerFormat.OPUS_OGG
        "flac" -> ContainerFormat.FLAC
        "mp3" -> ContainerFormat.MP3
        "wav" -> ContainerFormat.WAV
        "ac3" -> ContainerFormat.AC3
        else -> null
    }

    fun imageFormatFromExtension(ext: String?): ImageOutputFormat? = when (ext?.lowercase(Locale.US)) {
        "jpg", "jpeg", "jpe", "jfif" -> ImageOutputFormat.JPEG
        "png" -> ImageOutputFormat.PNG
        "webp" -> ImageOutputFormat.WEBP
        "heic", "heif" -> ImageOutputFormat.HEIC
        "avif" -> ImageOutputFormat.AVIF
        "jxl" -> ImageOutputFormat.JXL
        "tif", "tiff" -> ImageOutputFormat.TIFF
        "bmp" -> ImageOutputFormat.BMP
        else -> null
    }
}
