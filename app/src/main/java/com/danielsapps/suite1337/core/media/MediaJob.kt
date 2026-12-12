package com.danielsapps.suite1337.core.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.danielsapps.suite1337.R
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

@OptIn(UnstableApi::class)
enum class VideoCodecOption(
    val label: String,
    val media3Mime: String?,
    val ffmpegEncoder: String = "copy",
    val sizeMultiplier: Double = 1.0
) {
    MATCH_SOURCE("Match Source (Copy)", null, "copy", 1.00),
    H264("H.264 / AVC", MimeTypes.VIDEO_H264, "libx264", 1.00),
    HEVC("H.265 / HEVC", MimeTypes.VIDEO_H265, "libx265", 0.68),
    AV1("AV1", MimeTypes.VIDEO_AV1, "libsvtav1", 0.58),
    VP9("VP9", MimeTypes.VIDEO_VP9, "libvpx-vp9", 0.72),
    VP8("VP8", MimeTypes.VIDEO_VP8, "libvpx", 1.05),
    APV("APV (Android 16+)", "video/apv", "copy", 1.25),
    PRORES("ProRes (MOV/MKV)", null, "prores_ks", 3.50)
}

enum class AudioCodecOption(
    val label: String,
    val media3Mime: String?,
    val ffmpegEncoder: String = "copy",
    val isLossless: Boolean = false
) {
    MATCH_SOURCE("Match Source (Copy)", null, "copy", false),
    AAC("AAC", MimeTypes.AUDIO_AAC, "aac", false),
    OPUS("Opus", MimeTypes.AUDIO_OPUS, "libopus", false),
    VORBIS("Vorbis", MimeTypes.AUDIO_VORBIS, "libvorbis", false),
    FLAC("FLAC (Lossless)", MimeTypes.AUDIO_FLAC, "flac", true),
    ALAC("ALAC (Lossless)", MimeTypes.AUDIO_ALAC, "alac", true),
    MP3("MP3", MimeTypes.AUDIO_MPEG, "libmp3lame", false),
    PCM_16("PCM 16-bit (WAV)", MimeTypes.AUDIO_RAW, "pcm_s16le", true),
    PCM_24("PCM 24-bit (WAV)", MimeTypes.AUDIO_RAW, "pcm_s24le", true),
    AC3("Dolby AC-3", MimeTypes.AUDIO_AC3, "ac3", false),
    EAC3("Dolby E-AC-3", MimeTypes.AUDIO_E_AC3, "eac3", false),
    MUTE("Mute / Remove Audio", null, "none", false)
}

enum class ContainerFormat(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    val extension: String,
    val mimeType: String,
    val requiresFfmpeg: Boolean = false,
    val isAudioOnly: Boolean = false
) {
    MP4("MP4", R.string.studio_container_mp4, "mp4", "video/mp4", false, false),
    M4V("M4V", R.string.studio_container_m4v, "m4v", "video/mp4", false, false),
    MKV("Matroska (MKV)", R.string.studio_container_mkv, "mkv", "video/x-matroska", true, false),
    WEBM("WebM", R.string.studio_container_webm, "webm", "video/webm", false, false),
    MOV("QuickTime (MOV)", R.string.studio_container_mov, "mov", "video/quicktime", true, false),
    M4A("M4A Audio", R.string.studio_container_m4a, "m4a", "audio/mp4", false, true),
    OPUS("Opus (.opus)", R.string.studio_container_opus, "opus", "audio/opus", false, true),
    OPUS_OGG("OGG Audio", R.string.studio_container_ogg, "ogg", "audio/ogg", false, true),
    FLAC("FLAC Lossless", R.string.studio_container_flac, "flac", "audio/flac", true, true),
    MP3("MP3 Audio", R.string.studio_container_mp3, "mp3", "audio/mpeg", true, true),
    WAV("WAV (PCM)", R.string.studio_container_wav, "wav", "audio/wav", false, true),
    AC3("Dolby AC-3", R.string.studio_container_ac3, "ac3", "audio/ac3", true, true),
    AVI("Legacy AVI", R.string.studio_container_avi, "avi", "video/x-msvideo", true, false),
    WMV("Legacy WMV", R.string.studio_container_wmv, "wmv", "video/x-ms-wmv", true, false),
    FLV("Legacy FLV", R.string.studio_container_flv, "flv", "video/x-flv", true, false),
    TS("MPEG-TS (.ts)", R.string.studio_container_ts, "ts", "video/mp2t", true, false),
    GIF("Animated GIF", R.string.studio_container_gif, "gif", "image/gif", true, false),
    WEBP("Animated WebP", R.string.studio_container_webp, "webp", "image/webp", true, false);

    val isAnimatedImage: Boolean get() = this == GIF || this == WEBP

    companion object {
        val VIDEO_CONTAINERS: List<ContainerFormat> = listOf(MP4, M4V, MKV, WEBM, MOV)
        val AUDIO_ONLY_CONTAINERS: List<ContainerFormat> = listOf(M4A, OPUS, OPUS_OGG, FLAC, MP3, WAV, AC3)
    }
}

enum class ImageOutputFormat(
    val label: String,
    val extension: String,
    val mimeType: String,
    val supportsQuality: Boolean = true
) {
    JPEG("JPEG", "jpg", "image/jpeg", true),
    PNG("PNG (Lossless)", "png", "image/png", false),
    WEBP("WebP (Lossy)", "webp", "image/webp", true),
    WEBP_LOSSLESS("WebP (Lossless)", "webp", "image/webp", false),
    AVIF("AVIF", "avif", "image/avif", true),
    HEIC("HEIC", "heic", "image/heic", true),
    JXL("JPEG XL (.jxl)", "jxl", "image/jxl", true),
    TIFF("TIFF", "tiff", "image/tiff", false),
    BMP("BMP", "bmp", "image/bmp", false);

    val isLossless: Boolean get() = !supportsQuality
}

enum class StitchOrientation(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    VERTICAL("Vertical Strip", R.string.studio_stitch_vertical),
    HORIZONTAL("Horizontal Panorama", R.string.studio_stitch_horizontal)
}

enum class PhotoWatermarkMode(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    NONE("No Watermark", R.string.studio_wm_none),
    TEXT("Custom Text", R.string.studio_wm_text),
    LOGO_PNG("PNG Logo", R.string.studio_wm_logo),
    EXIF_AUTO("EXIF Date & Camera", R.string.studio_wm_exif)
}

enum class PhotoBorderStyle(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    NONE("No Border", R.string.studio_border_none),
    POLAROID("Polaroid Frame", R.string.studio_border_polaroid),
    GALLERY_MAT("Gallery White Mat", R.string.studio_border_gallery),
    COLOR_MATCHED("Color-Matched Mat", R.string.studio_border_color_matched)
}

enum class AspectRatioPreset(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    val ratioWidthToHeight: Float?
) {
    ORIGINAL("Original", R.string.studio_aspect_original, null),
    RATIO_16_9("16:9 Widescreen", R.string.studio_aspect_16_9, 16f / 9f),
    RATIO_9_16("9:16 Vertical", R.string.studio_aspect_9_16, 9f / 16f),
    RATIO_1_1("1:1 Square", R.string.studio_aspect_1_1, 1f),
    RATIO_4_5("4:5 Portrait", R.string.studio_aspect_4_5, 4f / 5f)
}

enum class AspectFitMode(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    LETTERBOX_PAD("Pad / Letterbox", R.string.studio_aspect_fit_letterbox),
    BLUR_PAD("Blurred Padding", R.string.studio_aspect_fit_blur),
    CENTER_CROP("Fill / Center Crop", R.string.studio_aspect_fit_crop)
}

data class NormalizedCrop(
    val leftFraction: Float = 0f,
    val topFraction: Float = 0f,
    val rightFraction: Float = 1f,
    val bottomFraction: Float = 1f
) {
    val isIdentity: Boolean
        get() = leftFraction <= 0.001f &&
            topFraction <= 0.001f &&
            rightFraction >= 0.999f &&
            bottomFraction >= 0.999f
}

data class TimeRangeMs(
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

enum class FrameImageFormat(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    val extension: String
) {
    PNG("PNG (Lossless)", R.string.studio_frame_fmt_png, "png"),
    JPEG("JPEG (High Quality)", R.string.studio_frame_fmt_jpg, "jpg")
}

enum class AnimatedFormat(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    val extension: String,
    val mimeType: String
) {
    GIF("Animated GIF", R.string.studio_anim_fmt_gif, "gif", "image/gif"),
    WEBP("Animated WebP", R.string.studio_anim_fmt_webp, "webp", "image/webp")
}

enum class SubtitleMode(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    MUX("Embed Soft Subtitles (Mux)", R.string.studio_subtitle_mode_mux),
    EXTRACT("Extract Subtitle Track (.srt)", R.string.studio_subtitle_mode_extract),
    BURN_IN("Burn-In Subtitles (Hardcode)", R.string.studio_subtitle_mode_burn)
}

enum class StudioSubtitleAction(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    COPY_SOFT("Copy Soft Track", R.string.studio_subtitle_action_copy),
    BURN_IN("Burn In", R.string.studio_subtitle_action_burn),
    STRIP("Strip Subtitles", R.string.studio_subtitle_action_strip)
}

enum class ReverseMode(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    NONE("Normal", R.string.studio_reverse_none),
    REVERSE("Reverse", R.string.studio_reverse_reverse),
    BOOMERANG("Boomerang (Fwd + Rev)", R.string.studio_reverse_boomerang)
}

enum class AudioEqPreset(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    val ffmpegFilter: String?
) {
    FLAT("Flat (Off)", R.string.studio_eq_flat, null),
    BASS_BOOST("Bass Boost", R.string.studio_eq_bass_boost, "equalizer=f=80:width_type=o:width=2:g=5,equalizer=f=180:width_type=o:width=2:g=2"),
    VOCAL_CLARITY("Vocal Clarity", R.string.studio_eq_vocal_clarity, "highpass=f=100,equalizer=f=2800:width_type=o:width=1.5:g=4,equalizer=f=5000:width_type=o:width=1.5:g=2"),
    TREBLE_BOOST("Crisp Treble", R.string.studio_eq_treble_boost, "equalizer=f=6000:width_type=o:width=2:g=3.5,equalizer=f=11000:width_type=o:width=2:g=4"),
    PODCAST_WARM("Podcast Warm", R.string.studio_eq_podcast_warm, "highpass=f=80,equalizer=f=200:width_type=o:width=1.5:g=2.5,equalizer=f=3200:width_type=o:width=1.5:g=3"),
    LOUDNESS("V-Shape Loudness", R.string.studio_eq_loudness, "equalizer=f=70:width_type=o:width=2:g=4,equalizer=f=1000:width_type=o:width=2:g=-2,equalizer=f=9000:width_type=o:width=2:g=4")
}

enum class WatermarkPosition(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    TOP_LEFT("Top Left", R.string.studio_pos_top_left),
    TOP_RIGHT("Top Right", R.string.studio_pos_top_right),
    BOTTOM_LEFT("Bottom Left", R.string.studio_pos_bottom_left),
    BOTTOM_RIGHT("Bottom Right", R.string.studio_pos_bottom_right),
    CENTER("Center", R.string.studio_pos_center)
}

enum class SlideshowTransition(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    val xfadeName: String
) {
    FADE("Crossfade", R.string.studio_transition_fade, "fade"),
    DISSOLVE("Dissolve", R.string.studio_transition_dissolve, "dissolve"),
    WIPE_LEFT("Wipe Left", R.string.studio_transition_wipe_left, "wipeleft"),
    SLIDE_LEFT("Slide Left", R.string.studio_transition_slide_left, "slideleft"),
    CIRCLE_OPEN("Circle Open", R.string.studio_transition_circle_open, "circleopen"),
    NONE("Hard Cut", R.string.studio_transition_none, "none")
}

enum class RepairMediaMode(
    val label: String,
    val subtitle: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int
) {
    AUTO_DETECT(
        "Auto-Detect & Repair",
        "Inspects magic bytes & streams and picks the safest repair pipeline",
        R.string.repair_mode_auto_label,
        R.string.repair_mode_auto_sub
    ),
    VIDEO_QUICK_REMUX(
        "Video: Quick Container & Index Rebuild",
        "Losslessly repairs broken timestamps, seek index, and missing faststart",
        R.string.repair_mode_quick_remux_label,
        R.string.repair_mode_quick_remux_sub
    ),
    VIDEO_DEEP_SALVAGE(
        "Video: Deep Corrupt-Stream Salvage",
        "Ignores damaged packets/frames and re-encodes playable video & audio",
        R.string.repair_mode_video_deep_label,
        R.string.repair_mode_video_deep_sub
    ),
    VIDEO_UNFINALIZED_MP4(
        "Video: Unfinalized / Missing-moov Recovery",
        "Reconstructs crashed camera MP4/MOV using a healthy reference clip",
        R.string.repair_mode_unfinalized_mp4_label,
        R.string.repair_mode_unfinalized_mp4_sub
    ),
    IMAGE_REPAIR(
        "Photo: Header, EXIF & Scanline Rescue",
        "Detects true format via magic bytes, strips corrupt EXIF/ICC & salvages pixels",
        R.string.repair_mode_image_label,
        R.string.repair_mode_image_sub
    ),
    AUDIO_MP3_XING(
        "Audio: Rebuild MP3 VBR Seek Header",
        "Losslessly fixes wrong duration & broken scrubbing on VBR MP3s",
        R.string.repair_mode_mp3_xing_label,
        R.string.repair_mode_mp3_xing_sub
    ),
    AUDIO_UNFINALIZED_WAV(
        "Audio: Fix Unfinalized WAV / Recorder File",
        "Ignores missing WAV length header and recovers raw PCM audio",
        R.string.repair_mode_wav_label,
        R.string.repair_mode_wav_sub
    ),
    AUDIO_DEEP_SALVAGE(
        "Audio: Deep Corrupt-Stream Salvage",
        "Skips damaged audio frames and re-encodes to clean M4A / AAC",
        R.string.repair_mode_audio_deep_label,
        R.string.repair_mode_audio_deep_sub
    )
}

sealed interface MediaJob {
    val summaryTitle: String
    val explicitOutputUri: Uri?

    /**
     * Unified stream-aware Media Studio export job covering single/multi-cut ripple deletes,
     * video transcode/transforms/HDR-to-SDR/stabilization/overlays/reverse/speed,
     * audio leveling/cleanup/pitch-tempo/EQ/mixer/tags/cover art, audio-only extraction,
     * audio-to-video cover art export, and subtitle copy/burn-in/strip.
     */
    data class StudioExport(
        val inputUri: Uri,
        // Timeline & multi-cut ripple-delete segments (kept ranges in source ms; empty = full file)
        val keptSegments: List<TimeRangeMs> = emptyList(),
        // Mode switches
        val extractAudioOnly: Boolean = false,
        val coverImageToVideoUri: Uri? = null,
        // Output container & codecs
        val container: ContainerFormat = ContainerFormat.MP4,
        val videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
        val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
        val videoCrf: Int = 23,
        /** `true` when the Quality dropdown moved off *Original* (forces a re-encode at [videoCrf]). */
        val explicitVideoQuality: Boolean = false,
        val videoBitrateBps: Int? = null,
        val targetFps: Int? = null,
        val targetHeightPx: Int? = null,
        val targetAudioBitrateKbps: Int = 192,
        val targetAudioSampleRateHz: Int? = null,
        /** `null` = Original channel layout. */
        val targetAudioChannels: Int? = null,
        /** `true` when the Audio Bitrate dropdown moved off *Original*. */
        val explicitAudioBitrate: Boolean = false,
        // Target size mode
        val targetSizeBytes: Long? = null,
        val lockResolution: Boolean = false,
        val strictSizeCap: Boolean = false,
        // Video filters & transforms
        val hdrToSdrToneMap: Boolean = false,
        val stabilizeVideo: Boolean = false,
        val stabilizeShakiness: Int = 6,
        val stabilizeSmoothing: Int = 15,
        val stabilizeZoomPercent: Int = 4,
        val crop: NormalizedCrop? = null,
        val rotationDegrees: Int = 0,
        val flipHorizontal: Boolean = false,
        val flipVertical: Boolean = false,
        val aspectRatioPreset: AspectRatioPreset = AspectRatioPreset.ORIGINAL,
        val aspectFitMode: AspectFitMode = AspectFitMode.BLUR_PAD,
        val blurPadRadius: Int = 24,
        val speedFactor: Float = 1.0f,
        val smoothMotionInterpolate: Boolean = false,
        val reverseMode: ReverseMode = ReverseMode.NONE,
        // Watermark / Text / PiP overlays
        val watermarkText: String = "",
        val watermarkImageUri: Uri? = null,
        val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
        val watermarkOpacity: Float = 0.85f,
        val watermarkScaleFraction: Float = 0.22f,
        // Audio track selection, mixer & music replacer
        val selectedAudioTrackIndex: Int = 0,
        val originalAudioVolumePercent: Int = 100,
        val secondaryAudioUri: Uri? = null,
        val secondaryAudioVolumePercent: Int = 100,
        val secondaryAudioOffsetMs: Long = 0L,
        val loopSecondaryAudio: Boolean = true,
        val secondaryAudioFadeInSec: Double = 0.0,
        val secondaryAudioFadeOutSec: Double = 0.0,
        // Audio processing: leveling, cleanup, fades, pitch/tempo, EQ
        val levelingModeName: String = "OFF", // OFF, GENTLE, NIGHT_MODE
        val voiceFocusModeName: String = "OFF", // OFF, SUBTLE, CLEAR
        val normalizeLufs: Boolean = false,
        val targetLufs: Double = -16.0,
        val denoiseAudio: Boolean = false,
        val removeSilence: Boolean = false,
        val silenceThresholdDb: Int = -45,
        val minSilenceDurationSec: Double = 0.5,
        val fadeInSec: Double = 0.0,
        val fadeOutSec: Double = 0.0,
        val pitchSemitones: Float = 0f, // -12..+12
        val audioTempo: Float = 1.0f, // 0.5..2.0
        val eqPreset: AudioEqPreset = AudioEqPreset.FLAT,
        val soundFontPath: String? = null,
        // Subtitles
        val subtitleAction: StudioSubtitleAction = StudioSubtitleAction.COPY_SOFT,
        val selectedSubtitleTrackIndex: Int = 0,
        val externalSubtitleUri: Uri? = null,
        // Metadata & Cover Art
        val editedTags: EmbeddedMediaTags? = null,
        val coverArtImageUri: Uri? = null,
        val lutFilePath: String? = null,
        val lutIntensity: Float = 1.0f,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Media Studio Export"
    ) : MediaJob {
        val isAudioOnlyOutput: Boolean
            get() = extractAudioOnly || container.isAudioOnly

        val hasVisualFilters: Boolean
            get() = targetHeightPx != null ||
                targetFps != null ||
                hdrToSdrToneMap ||
                stabilizeVideo ||
                (crop != null && !crop.isIdentity) ||
                (rotationDegrees % 360 != 0) ||
                flipHorizontal ||
                flipVertical ||
                aspectRatioPreset != AspectRatioPreset.ORIGINAL ||
                abs(speedFactor - 1.0f) > 0.001f ||
                smoothMotionInterpolate ||
                reverseMode != ReverseMode.NONE ||
                watermarkText.isNotBlank() ||
                watermarkImageUri != null ||
                subtitleAction == StudioSubtitleAction.BURN_IN ||
                coverImageToVideoUri != null ||
                (!lutFilePath.isNullOrBlank() && lutIntensity > 0.005f)

        val hasAudioFilters: Boolean
            get() = levelingModeName != "OFF" ||
                voiceFocusModeName != "OFF" ||
                normalizeLufs ||
                denoiseAudio ||
                removeSilence ||
                fadeInSec > 0.01 ||
                fadeOutSec > 0.01 ||
                abs(pitchSemitones) > 0.05f ||
                abs(audioTempo - 1.0f) > 0.005f ||
                abs(speedFactor - 1.0f) > 0.001f ||
                eqPreset != AudioEqPreset.FLAT ||
                originalAudioVolumePercent != 100 ||
                secondaryAudioUri != null ||
                reverseMode != ReverseMode.NONE
    }

    /**
     * Power-user FFmpeg console job. Placeholders `{input}`, `{input1}`, ..., and `{output}`
     * are substituted safely with resolved local/SAF paths and committed via ExportDestinationManager.
     */
    data class CustomFfmpegCommand(
        val inputUris: List<Uri>,
        val argumentsTemplate: String,
        val outputExtension: String = "mp4",
        val outputMimeType: String = "video/mp4",
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Custom FFmpeg Command"
    ) : MediaJob

    data class TrimConvert(
        val inputUri: Uri,
        val startMs: Long = 0L,
        val endMs: Long? = null,
        val videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
        val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
        val container: ContainerFormat = ContainerFormat.MP4,
        val targetHeightPx: Int? = null,
        val targetSizeBytes: Long? = null,
        val lockResolution: Boolean = false,
        val strictSizeCap: Boolean = false,
        val targetAudioBitrateKbps: Int? = null,
        val crop: NormalizedCrop? = null,
        val rotationDegrees: Int = 0,
        val flipHorizontal: Boolean = false,
        val flipVertical: Boolean = false,
        val aspectRatioPreset: AspectRatioPreset = AspectRatioPreset.ORIGINAL,
        val aspectFitMode: AspectFitMode = AspectFitMode.LETTERBOX_PAD,
        val speedFactor: Float = 1.0f,
        val replacementAudioUri: Uri? = null,
        val loopReplacementAudio: Boolean = true,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Trim & Convert"
    ) : MediaJob {
        val hasVisualTransforms: Boolean
            get() = targetHeightPx != null ||
                targetSizeBytes != null ||
                (crop != null && !crop.isIdentity) ||
                (rotationDegrees % 360 != 0) ||
                flipHorizontal ||
                flipVertical ||
                aspectRatioPreset != AspectRatioPreset.ORIGINAL ||
                abs(speedFactor - 1.0f) > 0.001f
    }

    data class Split(
        val inputUri: Uri,
        val segments: List<TimeRangeMs>,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Split (${segments.size} parts)"
    ) : MediaJob

    data class Merge(
        val inputUris: List<Uri>,
        val clipSpecs: List<com.danielsapps.suite1337.core.studio.merge.MergeClipSpec> = emptyList(),
        val container: ContainerFormat = ContainerFormat.MP4,
        val videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
        val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
        val targetHeightPx: Int? = null,
        val targetFps: Int? = null,
        val transitionType: com.danielsapps.suite1337.core.studio.merge.MergeTransitionType =
            com.danielsapps.suite1337.core.studio.merge.MergeTransitionType.CUT,
        val transitionDurationSec: Float = 1.0f,
        val aspectNormalization: com.danielsapps.suite1337.core.studio.merge.MergeAspectNormalization =
            com.danielsapps.suite1337.core.studio.merge.MergeAspectNormalization.LETTERBOX,
        val normalizeLoudness: Boolean = false,
        val videoCrf: Int = 21,
        val audioBitrateKbps: Int = 192,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Merge (${inputUris.size} clips)"
    ) : MediaJob

    data class ExtractAudio(
        val inputUri: Uri,
        val startMs: Long = 0L,
        val endMs: Long? = null,
        val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
        val bitrateKbps: Int = 192,
        val targetSizeBytes: Long? = null,
        val targetSampleRateHz: Int? = null,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Extract Audio"
    ) : MediaJob

    data class FrameGrab(
        val inputUri: Uri,
        val timestampMs: Long,
        val format: FrameImageFormat = FrameImageFormat.PNG,
        val jpegQuality: Int = 95,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Grab Frame (${format.extension.uppercase()})"
    ) : MediaJob

    data class AnimatedImageExport(
        val inputUri: Uri,
        val startMs: Long = 0L,
        val endMs: Long? = null,
        val format: AnimatedFormat = AnimatedFormat.GIF,
        val fps: Int = 15,
        val widthPx: Int = 480,
        val loop: Boolean = true,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Video to ${format.extension.uppercase()}"
    ) : MediaJob

    data class ExportGif(
        val inputUri: Uri,
        val startMs: Long = 0L,
        val endMs: Long? = null,
        val fps: Int = 15,
        val widthPx: Int = 480,
        val loop: Boolean = true,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Export Animated GIF"
    ) : MediaJob

    data class AudioEnhance(
        val inputUri: Uri,
        val startMs: Long = 0L,
        val endMs: Long? = null,
        val outputCodec: AudioCodecOption = AudioCodecOption.AAC,
        val bitrateKbps: Int = 192,
        val targetSizeBytes: Long? = null,
        val targetSampleRateHz: Int? = null,
        val normalizeLufs: Boolean = false,
        val targetLufs: Double = -16.0,
        val removeSilence: Boolean = false,
        val silenceThresholdDb: Int = -45,
        val minSilenceDurationSec: Double = 0.5,
        val fadeInSec: Double = 0.0,
        val fadeOutSec: Double = 0.0,
        val levelingModeName: String = "OFF",
        val voiceFocusModeName: String = "OFF",
        val soundFontPath: String? = null,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Audio Enhancement"
    ) : MediaJob

    data class NormalizeAudio(
        val inputUri: Uri,
        val outputCodec: AudioCodecOption = AudioCodecOption.AAC,
        val bitrateKbps: Int = 192,
        val targetLufs: Double = -16.0,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Normalize Audio (${targetLufs} LUFS)"
    ) : MediaJob

    data class RemoveSilence(
        val inputUri: Uri,
        val outputCodec: AudioCodecOption = AudioCodecOption.AAC,
        val bitrateKbps: Int = 192,
        val silenceThresholdDb: Int = -45,
        val minSilenceDurationSec: Double = 0.5,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Remove Silence"
    ) : MediaJob

    data class StabilizeVideo(
        val inputUri: Uri,
        val shakiness: Int = 6,
        val smoothing: Int = 15,
        val zoomPercent: Int = 4,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Stabilize Video (vidstab)"
    ) : MediaJob

    data class ReverseMedia(
        val inputUri: Uri,
        val reverseVideo: Boolean = true,
        val reverseAudio: Boolean = true,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Reverse Media"
    ) : MediaJob

    data class SubtitleOperation(
        val inputUri: Uri,
        val subtitleUri: Uri? = null,
        val mode: SubtitleMode = SubtitleMode.BURN_IN,
        val subtitleTrackIndex: Int = 0,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = mode.label
    ) : MediaJob

    data class BurnSubtitles(
        val inputUri: Uri,
        val subtitleUri: Uri,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Burn Subtitles (libass)"
    ) : MediaJob

    data class EditMetadataTags(
        val inputUri: Uri,
        val tags: EmbeddedMediaTags,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Edit Metadata Tags"
    ) : MediaJob

    // ---- Offline Photo & Slideshow Jobs ----

    data class ConvertImage(
        val inputUri: Uri,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        val quality: Int = 92,
        val stripExif: Boolean = false,
        val lutFilePath: String? = null,
        val lutIntensity: Float = 1.0f,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Convert Image (${outputFormat.label})"
    ) : MediaJob

    data class CompressImage(
        val inputUri: Uri,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        val maxDimensionPx: Int? = 2048,
        val targetSizeBytes: Long? = null,
        val quality: Int = 82,
        val stripExif: Boolean = false,
        /** Photo section: rotation / flips / Ultra HDR gainmap removal applied in the same single pass. */
        val rotationDegrees: Int = 0,
        val flipHorizontal: Boolean = false,
        val flipVertical: Boolean = false,
        val dropGainmap: Boolean = false,
        val lutFilePath: String? = null,
        val lutIntensity: Float = 1.0f,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Compress Image (${outputFormat.label})"
    ) : MediaJob

    data class DevelopRaw(
        val inputUri: Uri,
        val paramsJson: String,
        val exportFormatName: String = "PNG_16BIT",
        val quality: Int = 95,
        val maxDimensionPx: Int? = null,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Develop RAW"
    ) : MediaJob

    data class FrameImage(
        val inputUri: Uri,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        val quality: Int = 92,
        val crop: NormalizedCrop? = null,
        val rotationDegrees: Int = 0,
        val aspectRatioPreset: AspectRatioPreset = AspectRatioPreset.RATIO_1_1,
        val blurBackgroundRadius: Int = 25,
        val stripExif: Boolean = false,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Frame Image (${aspectRatioPreset.label})"
    ) : MediaJob

    data class StripExif(
        val inputUri: Uri,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Strip Privacy EXIF/GPS"
    ) : MediaJob

    data class PhotoSlideshow(
        val imageUris: List<Uri>,
        val slideDurationMs: Long = 3_000L,
        val aspectRatioPreset: AspectRatioPreset = AspectRatioPreset.RATIO_16_9,
        val targetHeightPx: Int = 1080,
        val audioTrackUri: Uri? = null,
        val loopAudio: Boolean = true,
        val transition: SlideshowTransition = SlideshowTransition.NONE,
        val transitionDurationMs: Long = 500L,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Photo Slideshow (${imageUris.size} photos)"
    ) : MediaJob

    data class StitchImages(
        val inputUris: List<Uri>,
        val orientation: StitchOrientation = StitchOrientation.VERTICAL,
        val gapPx: Int = 0,
        val backgroundColorArgb: Int = 0xFFFFFFFF.toInt(),
        val normalizeDimensionPx: Int = 2048,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        val quality: Int = 92,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Stitch ${inputUris.size} Photos (${orientation.label})"
    ) : MediaJob

    data class SplitImageGrid(
        val inputUri: Uri,
        val rows: Int = 3,
        val columns: Int = 3,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        val quality: Int = 92,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Split Grid (${rows}×${columns})"
    ) : MediaJob

    data class WatermarkBorderImage(
        val inputUri: Uri,
        val watermarkMode: PhotoWatermarkMode = PhotoWatermarkMode.TEXT,
        val watermarkText: String = "",
        val watermarkLogoUri: Uri? = null,
        val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
        val watermarkOpacity: Float = 0.85f,
        val watermarkScaleFraction: Float = 0.20f,
        val watermarkColorArgb: Int = 0xFFFFFFFF.toInt(),
        val borderStyle: PhotoBorderStyle = PhotoBorderStyle.NONE,
        val borderWidthPercent: Int = 8,
        val borderColorArgb: Int = 0xFFFFFFFF.toInt(),
        val polaroidCaption: String = "",
        val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        val quality: Int = 92,
        val stripExif: Boolean = false,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Watermark & Border"
    ) : MediaJob

    data class RasterizeSvg(
        val inputUri: Uri,
        val targetWidthPx: Int = 2048,
        val targetHeightPx: Int = 2048,
        val backgroundColorArgb: Int = 0x00000000,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.PNG,
        val quality: Int = 95,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Rasterize SVG (${targetWidthPx}×${targetHeightPx})"
    ) : MediaJob

    data class ExtractAnimatedFrames(
        val inputUri: Uri,
        val frameIndices: List<Int> = emptyList(),
        val maxFrames: Int = 60,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.PNG,
        val quality: Int = 95,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Extract Animated Frames"
    ) : MediaJob

    data class LayerPhotoComposite(
        val basePhotoUri: Uri,
        val projectJson: String,
        val maxOutputDimensionPx: Int = 4096,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        val quality: Int = 95,
        val preserveGainmap: Boolean = true,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Layer Photo Studio Export"
    ) : MediaJob

    data class CollageExport(
        val collageJson: String,
        val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
        val quality: Int = 95,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Collage Export"
    ) : MediaJob

    // ---- Universal Repair, Track Stripper & Audio Sync ----

    data class RepairMedia(
        val inputUri: Uri,
        val mode: RepairMediaMode = RepairMediaMode.AUTO_DETECT,
        val referenceVideoUri: Uri? = null,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = mode.label
    ) : MediaJob

    data class StripTracks(
        val inputUri: Uri,
        val keepVideo: Boolean = true,
        val keepAudioTrackIndices: List<Int> = emptyList(),
        val keepSubtitleTrackIndices: List<Int> = emptyList(),
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Strip Tracks (Lossless)"
    ) : MediaJob

    data class ShiftAudioSync(
        val inputUri: Uri,
        val audioOffsetMs: Long,
        override val explicitOutputUri: Uri? = null,
        override val summaryTitle: String = "Shift Audio Sync (${if (audioOffsetMs >= 0) "+${audioOffsetMs}" else "$audioOffsetMs"} ms)"
    ) : MediaJob

    companion object {
        fun serialize(job: MediaJob): String {
            val root = JSONObject()
            root.put("summaryTitle", job.summaryTitle)
            job.explicitOutputUri?.let { root.put("explicitOutputUri", it.toString()) }
            when (job) {
                is StudioExport -> {
                    root.put("type", "StudioExport")
                    root.put("inputUri", job.inputUri.toString())
                    val segArr = JSONArray()
                    job.keptSegments.forEach { seg ->
                        segArr.put(JSONObject().put("s", seg.startMs).put("e", seg.endMs))
                    }
                    root.put("keptSegments", segArr)
                    root.put("extractAudioOnly", job.extractAudioOnly)
                    job.coverImageToVideoUri?.let { root.put("coverImageToVideoUri", it.toString()) }
                    root.put("container", job.container.name)
                    root.put("videoCodec", job.videoCodec.name)
                    root.put("audioCodec", job.audioCodec.name)
                    root.put("videoCrf", job.videoCrf)
                    job.videoBitrateBps?.let { root.put("videoBitrateBps", it) }
                    job.targetFps?.let { root.put("targetFps", it) }
                    job.targetHeightPx?.let { root.put("targetHeightPx", it) }
                    root.put("targetAudioBitrateKbps", job.targetAudioBitrateKbps)
                    job.targetAudioSampleRateHz?.let { root.put("targetAudioSampleRateHz", it) }
                    job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                    root.put("lockResolution", job.lockResolution)
                    root.put("strictSizeCap", job.strictSizeCap)
                    root.put("hdrToSdrToneMap", job.hdrToSdrToneMap)
                    root.put("stabilizeVideo", job.stabilizeVideo)
                    root.put("stabilizeShakiness", job.stabilizeShakiness)
                    root.put("stabilizeSmoothing", job.stabilizeSmoothing)
                    root.put("stabilizeZoomPercent", job.stabilizeZoomPercent)
                    job.crop?.let { root.put("crop", encodeCrop(it)) }
                    root.put("rotationDegrees", job.rotationDegrees)
                    root.put("flipHorizontal", job.flipHorizontal)
                    root.put("flipVertical", job.flipVertical)
                    root.put("aspectRatioPreset", job.aspectRatioPreset.name)
                    root.put("aspectFitMode", job.aspectFitMode.name)
                    root.put("blurPadRadius", job.blurPadRadius)
                    root.put("speedFactor", job.speedFactor.toDouble())
                    root.put("smoothMotionInterpolate", job.smoothMotionInterpolate)
                    root.put("reverseMode", job.reverseMode.name)
                    root.put("watermarkText", job.watermarkText)
                    job.watermarkImageUri?.let { root.put("watermarkImageUri", it.toString()) }
                    root.put("watermarkPosition", job.watermarkPosition.name)
                    root.put("watermarkOpacity", job.watermarkOpacity.toDouble())
                    root.put("watermarkScaleFraction", job.watermarkScaleFraction.toDouble())
                    root.put("selectedAudioTrackIndex", job.selectedAudioTrackIndex)
                    root.put("originalAudioVolumePercent", job.originalAudioVolumePercent)
                    job.secondaryAudioUri?.let { root.put("secondaryAudioUri", it.toString()) }
                    root.put("secondaryAudioVolumePercent", job.secondaryAudioVolumePercent)
                    root.put("secondaryAudioOffsetMs", job.secondaryAudioOffsetMs)
                    root.put("loopSecondaryAudio", job.loopSecondaryAudio)
                    root.put("secondaryAudioFadeInSec", job.secondaryAudioFadeInSec)
                    root.put("secondaryAudioFadeOutSec", job.secondaryAudioFadeOutSec)
                    root.put("levelingModeName", job.levelingModeName)
                    root.put("voiceFocusModeName", job.voiceFocusModeName)
                    root.put("normalizeLufs", job.normalizeLufs)
                    root.put("targetLufs", job.targetLufs)
                    root.put("denoiseAudio", job.denoiseAudio)
                    root.put("removeSilence", job.removeSilence)
                    root.put("silenceThresholdDb", job.silenceThresholdDb)
                    root.put("minSilenceDurationSec", job.minSilenceDurationSec)
                    root.put("fadeInSec", job.fadeInSec)
                    root.put("fadeOutSec", job.fadeOutSec)
                    root.put("pitchSemitones", job.pitchSemitones.toDouble())
                    root.put("audioTempo", job.audioTempo.toDouble())
                    root.put("eqPreset", job.eqPreset.name)
                    job.soundFontPath?.let { root.put("soundFontPath", it) }
                    root.put("subtitleAction", job.subtitleAction.name)
                    root.put("selectedSubtitleTrackIndex", job.selectedSubtitleTrackIndex)
                    job.externalSubtitleUri?.let { root.put("externalSubtitleUri", it.toString()) }
                    job.editedTags?.let { t ->
                        root.put("editedTags", encodeTags(t))
                    }
                    job.coverArtImageUri?.let { root.put("coverArtImageUri", it.toString()) }
                    job.lutFilePath?.let { root.put("lutFilePath", it) }
                    root.put("lutIntensity", job.lutIntensity.toDouble())
                }
                is CustomFfmpegCommand -> {
                    root.put("type", "CustomFfmpegCommand")
                    val arr = JSONArray()
                    job.inputUris.forEach { arr.put(it.toString()) }
                    root.put("inputUris", arr)
                    root.put("argumentsTemplate", job.argumentsTemplate)
                    root.put("outputExtension", job.outputExtension)
                    root.put("outputMimeType", job.outputMimeType)
                }
                is TrimConvert -> {
                    root.put("type", "TrimConvert")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("startMs", job.startMs)
                    job.endMs?.let { root.put("endMs", it) }
                    root.put("videoCodec", job.videoCodec.name)
                    root.put("audioCodec", job.audioCodec.name)
                    root.put("container", job.container.name)
                    job.targetHeightPx?.let { root.put("targetHeightPx", it) }
                    job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                    root.put("lockResolution", job.lockResolution)
                    root.put("strictSizeCap", job.strictSizeCap)
                    job.targetAudioBitrateKbps?.let { root.put("targetAudioBitrateKbps", it) }
                    job.crop?.let { c ->
                        root.put("crop", encodeCrop(c))
                    }
                    root.put("rotationDegrees", job.rotationDegrees)
                    root.put("flipHorizontal", job.flipHorizontal)
                    root.put("flipVertical", job.flipVertical)
                    root.put("aspectRatioPreset", job.aspectRatioPreset.name)
                    root.put("aspectFitMode", job.aspectFitMode.name)
                    root.put("speedFactor", job.speedFactor.toDouble())
                    job.replacementAudioUri?.let { root.put("replacementAudioUri", it.toString()) }
                    root.put("loopReplacementAudio", job.loopReplacementAudio)
                }
                is Split -> {
                    root.put("type", "Split")
                    root.put("inputUri", job.inputUri.toString())
                    val arr = JSONArray()
                    job.segments.forEach { seg ->
                        arr.put(JSONObject().put("s", seg.startMs).put("e", seg.endMs))
                    }
                    root.put("segments", arr)
                }
                is Merge -> {
                    root.put("type", "Merge")
                    val arr = JSONArray()
                    job.inputUris.forEach { arr.put(it.toString()) }
                    root.put("inputUris", arr)
                    if (job.clipSpecs.isNotEmpty()) {
                        val specArr = JSONArray()
                        job.clipSpecs.forEach { specArr.put(it.toJson()) }
                        root.put("clipSpecs", specArr)
                    }
                    root.put("container", job.container.name)
                    root.put("videoCodec", job.videoCodec.name)
                    root.put("audioCodec", job.audioCodec.name)
                    job.targetHeightPx?.let { root.put("targetHeightPx", it) }
                    job.targetFps?.let { root.put("targetFps", it) }
                    root.put("transitionType", job.transitionType.name)
                    root.put("transitionDurationSec", job.transitionDurationSec.toDouble())
                    root.put("aspectNormalization", job.aspectNormalization.name)
                    root.put("normalizeLoudness", job.normalizeLoudness)
                    root.put("videoCrf", job.videoCrf)
                    root.put("audioBitrateKbps", job.audioBitrateKbps)
                }
                is ExtractAudio -> {
                    root.put("type", "ExtractAudio")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("startMs", job.startMs)
                    job.endMs?.let { root.put("endMs", it) }
                    root.put("audioCodec", job.audioCodec.name)
                    root.put("bitrateKbps", job.bitrateKbps)
                    job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                    job.targetSampleRateHz?.let { root.put("targetSampleRateHz", it) }
                }
                is FrameGrab -> {
                    root.put("type", "FrameGrab")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("timestampMs", job.timestampMs)
                    root.put("format", job.format.name)
                    root.put("jpegQuality", job.jpegQuality)
                }
                is AnimatedImageExport -> {
                    root.put("type", "AnimatedImageExport")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("startMs", job.startMs)
                    job.endMs?.let { root.put("endMs", it) }
                    root.put("format", job.format.name)
                    root.put("fps", job.fps)
                    root.put("widthPx", job.widthPx)
                    root.put("loop", job.loop)
                }
                is ExportGif -> {
                    root.put("type", "ExportGif")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("startMs", job.startMs)
                    job.endMs?.let { root.put("endMs", it) }
                    root.put("fps", job.fps)
                    root.put("widthPx", job.widthPx)
                    root.put("loop", job.loop)
                }
                is AudioEnhance -> {
                    root.put("type", "AudioEnhance")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("startMs", job.startMs)
                    job.endMs?.let { root.put("endMs", it) }
                    root.put("outputCodec", job.outputCodec.name)
                    root.put("bitrateKbps", job.bitrateKbps)
                    job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                    job.targetSampleRateHz?.let { root.put("targetSampleRateHz", it) }
                    root.put("normalizeLufs", job.normalizeLufs)
                    root.put("targetLufs", job.targetLufs)
                    root.put("removeSilence", job.removeSilence)
                    root.put("silenceThresholdDb", job.silenceThresholdDb)
                    root.put("minSilenceDurationSec", job.minSilenceDurationSec)
                    root.put("fadeInSec", job.fadeInSec)
                    root.put("fadeOutSec", job.fadeOutSec)
                    root.put("levelingModeName", job.levelingModeName)
                    root.put("voiceFocusModeName", job.voiceFocusModeName)
                    job.soundFontPath?.let { root.put("soundFontPath", it) }
                }
                is NormalizeAudio -> {
                    root.put("type", "NormalizeAudio")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("outputCodec", job.outputCodec.name)
                    root.put("bitrateKbps", job.bitrateKbps)
                    root.put("targetLufs", job.targetLufs)
                }
                is RemoveSilence -> {
                    root.put("type", "RemoveSilence")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("outputCodec", job.outputCodec.name)
                    root.put("bitrateKbps", job.bitrateKbps)
                    root.put("silenceThresholdDb", job.silenceThresholdDb)
                    root.put("minSilenceDurationSec", job.minSilenceDurationSec)
                }
                is StabilizeVideo -> {
                    root.put("type", "StabilizeVideo")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("shakiness", job.shakiness)
                    root.put("smoothing", job.smoothing)
                    root.put("zoomPercent", job.zoomPercent)
                }
                is ReverseMedia -> {
                    root.put("type", "ReverseMedia")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("reverseVideo", job.reverseVideo)
                    root.put("reverseAudio", job.reverseAudio)
                }
                is SubtitleOperation -> {
                    root.put("type", "SubtitleOperation")
                    root.put("inputUri", job.inputUri.toString())
                    job.subtitleUri?.let { root.put("subtitleUri", it.toString()) }
                    root.put("mode", job.mode.name)
                    root.put("subtitleTrackIndex", job.subtitleTrackIndex)
                }
                is BurnSubtitles -> {
                    root.put("type", "BurnSubtitles")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("subtitleUri", job.subtitleUri.toString())
                }
                is EditMetadataTags -> {
                    root.put("type", "EditMetadataTags")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("tags", encodeTags(job.tags))
                }
                is ConvertImage -> {
                    root.put("type", "ConvertImage")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                    root.put("stripExif", job.stripExif)
                    job.lutFilePath?.let { root.put("lutFilePath", it) }
                    root.put("lutIntensity", job.lutIntensity.toDouble())
                }
                is CompressImage -> {
                    root.put("type", "CompressImage")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("outputFormat", job.outputFormat.name)
                    job.maxDimensionPx?.let { root.put("maxDimensionPx", it) }
                    job.targetSizeBytes?.let { root.put("targetSizeBytes", it) }
                    root.put("quality", job.quality)
                    root.put("stripExif", job.stripExif)
                    root.put("rotationDegrees", job.rotationDegrees)
                    root.put("flipHorizontal", job.flipHorizontal)
                    root.put("flipVertical", job.flipVertical)
                    root.put("dropGainmap", job.dropGainmap)
                    job.lutFilePath?.let { root.put("lutFilePath", it) }
                    root.put("lutIntensity", job.lutIntensity.toDouble())
                }
                is DevelopRaw -> {
                    root.put("type", "DevelopRaw")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("paramsJson", job.paramsJson)
                    root.put("exportFormatName", job.exportFormatName)
                    root.put("quality", job.quality)
                    job.maxDimensionPx?.let { root.put("maxDimensionPx", it) }
                }
                is FrameImage -> {
                    root.put("type", "FrameImage")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                    job.crop?.let { root.put("crop", encodeCrop(it)) }
                    root.put("rotationDegrees", job.rotationDegrees)
                    root.put("aspectRatioPreset", job.aspectRatioPreset.name)
                    root.put("blurBackgroundRadius", job.blurBackgroundRadius)
                    root.put("stripExif", job.stripExif)
                }
                is StripExif -> {
                    root.put("type", "StripExif")
                    root.put("inputUri", job.inputUri.toString())
                }
                is PhotoSlideshow -> {
                    root.put("type", "PhotoSlideshow")
                    val arr = JSONArray()
                    job.imageUris.forEach { arr.put(it.toString()) }
                    root.put("imageUris", arr)
                    root.put("slideDurationMs", job.slideDurationMs)
                    root.put("aspectRatioPreset", job.aspectRatioPreset.name)
                    root.put("targetHeightPx", job.targetHeightPx)
                    job.audioTrackUri?.let { root.put("audioTrackUri", it.toString()) }
                    root.put("loopAudio", job.loopAudio)
                    root.put("transition", job.transition.name)
                    root.put("transitionDurationMs", job.transitionDurationMs)
                }
                is RepairMedia -> {
                    root.put("type", "RepairMedia")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("mode", job.mode.name)
                    job.referenceVideoUri?.let { root.put("referenceVideoUri", it.toString()) }
                }
                is StripTracks -> {
                    root.put("type", "StripTracks")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("keepVideo", job.keepVideo)
                    root.put("keepAudioTrackIndices", JSONArray(job.keepAudioTrackIndices))
                    root.put("keepSubtitleTrackIndices", JSONArray(job.keepSubtitleTrackIndices))
                }
                is ShiftAudioSync -> {
                    root.put("type", "ShiftAudioSync")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("audioOffsetMs", job.audioOffsetMs)
                }
                is StitchImages -> {
                    root.put("type", "StitchImages")
                    val arr = JSONArray()
                    job.inputUris.forEach { arr.put(it.toString()) }
                    root.put("inputUris", arr)
                    root.put("orientation", job.orientation.name)
                    root.put("gapPx", job.gapPx)
                    root.put("backgroundColorArgb", job.backgroundColorArgb)
                    root.put("normalizeDimensionPx", job.normalizeDimensionPx)
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                }
                is SplitImageGrid -> {
                    root.put("type", "SplitImageGrid")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("rows", job.rows)
                    root.put("columns", job.columns)
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                }
                is WatermarkBorderImage -> {
                    root.put("type", "WatermarkBorderImage")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("watermarkMode", job.watermarkMode.name)
                    root.put("watermarkText", job.watermarkText)
                    job.watermarkLogoUri?.let { root.put("watermarkLogoUri", it.toString()) }
                    root.put("watermarkPosition", job.watermarkPosition.name)
                    root.put("watermarkOpacity", job.watermarkOpacity.toDouble())
                    root.put("watermarkScaleFraction", job.watermarkScaleFraction.toDouble())
                    root.put("watermarkColorArgb", job.watermarkColorArgb)
                    root.put("borderStyle", job.borderStyle.name)
                    root.put("borderWidthPercent", job.borderWidthPercent)
                    root.put("borderColorArgb", job.borderColorArgb)
                    root.put("polaroidCaption", job.polaroidCaption)
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                    root.put("stripExif", job.stripExif)
                }
                is RasterizeSvg -> {
                    root.put("type", "RasterizeSvg")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("targetWidthPx", job.targetWidthPx)
                    root.put("targetHeightPx", job.targetHeightPx)
                    root.put("backgroundColorArgb", job.backgroundColorArgb)
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                }
                is ExtractAnimatedFrames -> {
                    root.put("type", "ExtractAnimatedFrames")
                    root.put("inputUri", job.inputUri.toString())
                    root.put("frameIndices", JSONArray(job.frameIndices))
                    root.put("maxFrames", job.maxFrames)
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                }
                is LayerPhotoComposite -> {
                    root.put("type", "LayerPhotoComposite")
                    root.put("basePhotoUri", job.basePhotoUri.toString())
                    root.put("projectJson", job.projectJson)
                    root.put("maxOutputDimensionPx", job.maxOutputDimensionPx)
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                    root.put("preserveGainmap", job.preserveGainmap)
                }
                is CollageExport -> {
                    root.put("type", "CollageExport")
                    root.put("collageJson", job.collageJson)
                    root.put("outputFormat", job.outputFormat.name)
                    root.put("quality", job.quality)
                }
            }
            return root.toString()
        }

        fun deserialize(json: String): MediaJob {
            val root = JSONObject(json)
            val title = root.optString("summaryTitle", "Media Job")
            val explicitOut = root.optString("explicitOutputUri", "")
                .takeIf { it.isNotBlank() }
                ?.let(Uri::parse)

            return when (val type = root.getString("type")) {
                "StudioExport" -> {
                    val segs = buildList {
                        val arr = root.optJSONArray("keptSegments")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                add(TimeRangeMs(o.getLong("s"), o.getLong("e")))
                            }
                        }
                    }
                    StudioExport(
                        inputUri = Uri.parse(root.getString("inputUri")),
                        keptSegments = segs,
                        extractAudioOnly = root.optBoolean("extractAudioOnly", false),
                        coverImageToVideoUri = root.optString("coverImageToVideoUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                        container = enumOrDefault(root.optString("container"), ContainerFormat.MP4),
                        videoCodec = enumOrDefault(root.optString("videoCodec"), VideoCodecOption.MATCH_SOURCE),
                        audioCodec = enumOrDefault(root.optString("audioCodec"), AudioCodecOption.MATCH_SOURCE),
                        videoCrf = root.optInt("videoCrf", 23),
                        videoBitrateBps = if (root.has("videoBitrateBps")) root.getInt("videoBitrateBps") else null,
                        targetFps = if (root.has("targetFps")) root.getInt("targetFps") else null,
                        targetHeightPx = if (root.has("targetHeightPx")) root.getInt("targetHeightPx") else null,
                        targetAudioBitrateKbps = root.optInt("targetAudioBitrateKbps", 192),
                        targetAudioSampleRateHz = if (root.has("targetAudioSampleRateHz")) root.getInt("targetAudioSampleRateHz") else null,
                        targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                        lockResolution = root.optBoolean("lockResolution", false),
                        strictSizeCap = root.optBoolean("strictSizeCap", false),
                        hdrToSdrToneMap = root.optBoolean("hdrToSdrToneMap", false),
                        stabilizeVideo = root.optBoolean("stabilizeVideo", false),
                        stabilizeShakiness = root.optInt("stabilizeShakiness", 6),
                        stabilizeSmoothing = root.optInt("stabilizeSmoothing", 15),
                        stabilizeZoomPercent = root.optInt("stabilizeZoomPercent", 4),
                        crop = root.optJSONObject("crop")?.let(::decodeCrop),
                        rotationDegrees = root.optInt("rotationDegrees", 0),
                        flipHorizontal = root.optBoolean("flipHorizontal", false),
                        flipVertical = root.optBoolean("flipVertical", false),
                        aspectRatioPreset = enumOrDefault(root.optString("aspectRatioPreset"), AspectRatioPreset.ORIGINAL),
                        aspectFitMode = enumOrDefault(root.optString("aspectFitMode"), AspectFitMode.BLUR_PAD),
                        blurPadRadius = root.optInt("blurPadRadius", 24),
                        speedFactor = root.optDouble("speedFactor", 1.0).toFloat(),
                        smoothMotionInterpolate = root.optBoolean("smoothMotionInterpolate", false),
                        reverseMode = enumOrDefault(root.optString("reverseMode"), ReverseMode.NONE),
                        watermarkText = root.optString("watermarkText", ""),
                        watermarkImageUri = root.optString("watermarkImageUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                        watermarkPosition = enumOrDefault(root.optString("watermarkPosition"), WatermarkPosition.BOTTOM_RIGHT),
                        watermarkOpacity = root.optDouble("watermarkOpacity", 0.85).toFloat(),
                        watermarkScaleFraction = root.optDouble("watermarkScaleFraction", 0.22).toFloat(),
                        selectedAudioTrackIndex = root.optInt("selectedAudioTrackIndex", 0),
                        originalAudioVolumePercent = root.optInt("originalAudioVolumePercent", 100),
                        secondaryAudioUri = root.optString("secondaryAudioUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                        secondaryAudioVolumePercent = root.optInt("secondaryAudioVolumePercent", 100),
                        secondaryAudioOffsetMs = root.optLong("secondaryAudioOffsetMs", 0L),
                        loopSecondaryAudio = root.optBoolean("loopSecondaryAudio", true),
                        secondaryAudioFadeInSec = root.optDouble("secondaryAudioFadeInSec", 0.0),
                        secondaryAudioFadeOutSec = root.optDouble("secondaryAudioFadeOutSec", 0.0),
                        levelingModeName = root.optString("levelingModeName", "OFF"),
                        voiceFocusModeName = root.optString("voiceFocusModeName", "OFF"),
                        normalizeLufs = root.optBoolean("normalizeLufs", false),
                        targetLufs = root.optDouble("targetLufs", -16.0),
                        denoiseAudio = root.optBoolean("denoiseAudio", false),
                        removeSilence = root.optBoolean("removeSilence", false),
                        silenceThresholdDb = root.optInt("silenceThresholdDb", -45),
                        minSilenceDurationSec = root.optDouble("minSilenceDurationSec", 0.5),
                        fadeInSec = root.optDouble("fadeInSec", 0.0),
                        fadeOutSec = root.optDouble("fadeOutSec", 0.0),
                        pitchSemitones = root.optDouble("pitchSemitones", 0.0).toFloat(),
                        audioTempo = root.optDouble("audioTempo", 1.0).toFloat(),
                        eqPreset = enumOrDefault(root.optString("eqPreset"), AudioEqPreset.FLAT),
                        soundFontPath = root.optString("soundFontPath", "").takeIf { it.isNotBlank() },
                        subtitleAction = enumOrDefault(root.optString("subtitleAction"), StudioSubtitleAction.COPY_SOFT),
                        selectedSubtitleTrackIndex = root.optInt("selectedSubtitleTrackIndex", 0),
                        externalSubtitleUri = root.optString("externalSubtitleUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                        editedTags = root.optJSONObject("editedTags")?.let(::decodeTags),
                        coverArtImageUri = root.optString("coverArtImageUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                        lutFilePath = root.optString("lutFilePath", "").takeIf { it.isNotBlank() },
                        lutIntensity = root.optDouble("lutIntensity", 1.0).toFloat(),
                        explicitOutputUri = explicitOut,
                        summaryTitle = title
                    )
                }
                "CustomFfmpegCommand" -> {
                    val arr = root.optJSONArray("inputUris")
                    val uris = buildList {
                        if (arr != null) for (i in 0 until arr.length()) add(Uri.parse(arr.getString(i)))
                    }
                    CustomFfmpegCommand(
                        inputUris = uris,
                        argumentsTemplate = root.getString("argumentsTemplate"),
                        outputExtension = root.optString("outputExtension", "mp4"),
                        outputMimeType = root.optString("outputMimeType", "video/mp4"),
                        explicitOutputUri = explicitOut,
                        summaryTitle = title
                    )
                }
                "TrimConvert" -> TrimConvert(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    startMs = root.optLong("startMs", 0L),
                    endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                    videoCodec = enumOrDefault(root.optString("videoCodec"), VideoCodecOption.MATCH_SOURCE),
                    audioCodec = enumOrDefault(root.optString("audioCodec"), AudioCodecOption.MATCH_SOURCE),
                    container = enumOrDefault(root.optString("container"), ContainerFormat.MP4),
                    targetHeightPx = if (root.has("targetHeightPx")) root.getInt("targetHeightPx") else null,
                    targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                    lockResolution = root.optBoolean("lockResolution", false),
                    strictSizeCap = root.optBoolean("strictSizeCap", false),
                    targetAudioBitrateKbps = if (root.has("targetAudioBitrateKbps")) root.getInt("targetAudioBitrateKbps") else null,
                    crop = root.optJSONObject("crop")?.let(::decodeCrop),
                    rotationDegrees = root.optInt("rotationDegrees", 0),
                    flipHorizontal = root.optBoolean("flipHorizontal", false),
                    flipVertical = root.optBoolean("flipVertical", false),
                    aspectRatioPreset = enumOrDefault(root.optString("aspectRatioPreset"), AspectRatioPreset.ORIGINAL),
                    aspectFitMode = enumOrDefault(root.optString("aspectFitMode"), AspectFitMode.LETTERBOX_PAD),
                    speedFactor = root.optDouble("speedFactor", 1.0).toFloat(),
                    replacementAudioUri = root.optString("replacementAudioUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    loopReplacementAudio = root.optBoolean("loopReplacementAudio", true),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "Split" -> {
                    val arr = root.getJSONArray("segments")
                    val segs = buildList {
                        for (i in 0 until arr.length()) {
                            val obj = arr.getJSONObject(i)
                            add(TimeRangeMs(obj.getLong("s"), obj.getLong("e")))
                        }
                    }
                    Split(
                        inputUri = Uri.parse(root.getString("inputUri")),
                        segments = segs,
                        explicitOutputUri = explicitOut,
                        summaryTitle = title
                    )
                }
                "Merge" -> {
                    val arr = root.getJSONArray("inputUris")
                    val uris = buildList {
                        for (i in 0 until arr.length()) {
                            add(Uri.parse(arr.getString(i)))
                        }
                    }
                    val specArr = root.optJSONArray("clipSpecs")
                    val specs = buildList {
                        if (specArr != null) {
                            for (i in 0 until specArr.length()) {
                                add(com.danielsapps.suite1337.core.studio.merge.MergeClipSpec.fromJson(specArr.getJSONObject(i)))
                            }
                        }
                    }
                    Merge(
                        inputUris = uris,
                        clipSpecs = specs,
                        container = enumOrDefault(root.optString("container"), ContainerFormat.MP4),
                        videoCodec = enumOrDefault(root.optString("videoCodec"), VideoCodecOption.MATCH_SOURCE),
                        audioCodec = enumOrDefault(root.optString("audioCodec"), AudioCodecOption.MATCH_SOURCE),
                        targetHeightPx = if (root.has("targetHeightPx")) root.getInt("targetHeightPx") else null,
                        targetFps = if (root.has("targetFps")) root.getInt("targetFps") else null,
                        transitionType = enumOrDefault(
                            root.optString("transitionType"),
                            com.danielsapps.suite1337.core.studio.merge.MergeTransitionType.CUT
                        ),
                        transitionDurationSec = root.optDouble("transitionDurationSec", 1.0).toFloat(),
                        aspectNormalization = enumOrDefault(
                            root.optString("aspectNormalization"),
                            com.danielsapps.suite1337.core.studio.merge.MergeAspectNormalization.LETTERBOX
                        ),
                        normalizeLoudness = root.optBoolean("normalizeLoudness", false),
                        videoCrf = root.optInt("videoCrf", 21),
                        audioBitrateKbps = root.optInt("audioBitrateKbps", 192),
                        explicitOutputUri = explicitOut,
                        summaryTitle = title
                    )
                }
                "ExtractAudio" -> ExtractAudio(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    startMs = root.optLong("startMs", 0L),
                    endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                    audioCodec = enumOrDefault(root.optString("audioCodec"), AudioCodecOption.MATCH_SOURCE),
                    bitrateKbps = root.optInt("bitrateKbps", 192),
                    targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                    targetSampleRateHz = if (root.has("targetSampleRateHz")) root.getInt("targetSampleRateHz") else null,
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "FrameGrab" -> FrameGrab(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    timestampMs = root.getLong("timestampMs"),
                    format = enumOrDefault(root.optString("format"), FrameImageFormat.PNG),
                    jpegQuality = root.optInt("jpegQuality", 95),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "AnimatedImageExport" -> AnimatedImageExport(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    startMs = root.optLong("startMs", 0L),
                    endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                    format = enumOrDefault(root.optString("format"), AnimatedFormat.GIF),
                    fps = root.optInt("fps", 15),
                    widthPx = root.optInt("widthPx", 480),
                    loop = root.optBoolean("loop", true),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "ExportGif" -> ExportGif(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    startMs = root.optLong("startMs", 0L),
                    endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                    fps = root.optInt("fps", 15),
                    widthPx = root.optInt("widthPx", 480),
                    loop = root.optBoolean("loop", true),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "AudioEnhance" -> AudioEnhance(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    startMs = root.optLong("startMs", 0L),
                    endMs = if (root.has("endMs")) root.getLong("endMs") else null,
                    outputCodec = enumOrDefault(root.optString("outputCodec"), AudioCodecOption.AAC),
                    bitrateKbps = root.optInt("bitrateKbps", 192),
                    targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                    targetSampleRateHz = if (root.has("targetSampleRateHz")) root.getInt("targetSampleRateHz") else null,
                    normalizeLufs = root.optBoolean("normalizeLufs", false),
                    targetLufs = root.optDouble("targetLufs", -16.0),
                    removeSilence = root.optBoolean("removeSilence", false),
                    silenceThresholdDb = root.optInt("silenceThresholdDb", -45),
                    minSilenceDurationSec = root.optDouble("minSilenceDurationSec", 0.5),
                    fadeInSec = root.optDouble("fadeInSec", 0.0),
                    fadeOutSec = root.optDouble("fadeOutSec", 0.0),
                    levelingModeName = root.optString("levelingModeName", "OFF"),
                    voiceFocusModeName = root.optString("voiceFocusModeName", "OFF"),
                    soundFontPath = root.optString("soundFontPath", "").takeIf { it.isNotBlank() },
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "NormalizeAudio" -> NormalizeAudio(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    outputCodec = enumOrDefault(root.optString("outputCodec"), AudioCodecOption.AAC),
                    bitrateKbps = root.optInt("bitrateKbps", 192),
                    targetLufs = root.optDouble("targetLufs", -16.0),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "RemoveSilence" -> RemoveSilence(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    outputCodec = enumOrDefault(root.optString("outputCodec"), AudioCodecOption.AAC),
                    bitrateKbps = root.optInt("bitrateKbps", 192),
                    silenceThresholdDb = root.optInt("silenceThresholdDb", -45),
                    minSilenceDurationSec = root.optDouble("minSilenceDurationSec", 0.5),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "StabilizeVideo" -> StabilizeVideo(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    shakiness = root.optInt("shakiness", 6),
                    smoothing = root.optInt("smoothing", 15),
                    zoomPercent = root.optInt("zoomPercent", 4),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "ReverseMedia" -> ReverseMedia(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    reverseVideo = root.optBoolean("reverseVideo", true),
                    reverseAudio = root.optBoolean("reverseAudio", true),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "SubtitleOperation" -> SubtitleOperation(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    subtitleUri = root.optString("subtitleUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    mode = enumOrDefault(root.optString("mode"), SubtitleMode.BURN_IN),
                    subtitleTrackIndex = root.optInt("subtitleTrackIndex", 0),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "BurnSubtitles" -> BurnSubtitles(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    subtitleUri = Uri.parse(root.getString("subtitleUri")),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "EditMetadataTags" -> EditMetadataTags(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    tags = decodeTags(root.getJSONObject("tags")),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "ConvertImage" -> ConvertImage(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                    quality = root.optInt("quality", 92),
                    stripExif = root.optBoolean("stripExif", false),
                    lutFilePath = root.optString("lutFilePath", "").takeIf { it.isNotBlank() },
                    lutIntensity = root.optDouble("lutIntensity", 1.0).toFloat(),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "CompressImage" -> CompressImage(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                    maxDimensionPx = if (root.has("maxDimensionPx")) root.getInt("maxDimensionPx") else null,
                    targetSizeBytes = if (root.has("targetSizeBytes")) root.getLong("targetSizeBytes") else null,
                    quality = root.optInt("quality", 82),
                    stripExif = root.optBoolean("stripExif", false),
                    rotationDegrees = root.optInt("rotationDegrees", 0),
                    flipHorizontal = root.optBoolean("flipHorizontal", false),
                    flipVertical = root.optBoolean("flipVertical", false),
                    dropGainmap = root.optBoolean("dropGainmap", false),
                    lutFilePath = root.optString("lutFilePath", "").takeIf { it.isNotBlank() },
                    lutIntensity = root.optDouble("lutIntensity", 1.0).toFloat(),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "DevelopRaw" -> DevelopRaw(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    paramsJson = root.getString("paramsJson"),
                    exportFormatName = root.optString("exportFormatName", "PNG_16BIT"),
                    quality = root.optInt("quality", 95),
                    maxDimensionPx = if (root.has("maxDimensionPx")) root.getInt("maxDimensionPx") else null,
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "FrameImage" -> FrameImage(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                    quality = root.optInt("quality", 92),
                    crop = root.optJSONObject("crop")?.let(::decodeCrop),
                    rotationDegrees = root.optInt("rotationDegrees", 0),
                    aspectRatioPreset = enumOrDefault(root.optString("aspectRatioPreset"), AspectRatioPreset.RATIO_1_1),
                    blurBackgroundRadius = root.optInt("blurBackgroundRadius", 25),
                    stripExif = root.optBoolean("stripExif", false),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "StripExif" -> StripExif(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "PhotoSlideshow" -> {
                    val arr = root.getJSONArray("imageUris")
                    val uris = buildList {
                        for (i in 0 until arr.length()) {
                            add(Uri.parse(arr.getString(i)))
                        }
                    }
                    PhotoSlideshow(
                        imageUris = uris,
                        slideDurationMs = root.optLong("slideDurationMs", 3_000L),
                        aspectRatioPreset = enumOrDefault(root.optString("aspectRatioPreset"), AspectRatioPreset.RATIO_16_9),
                        targetHeightPx = root.optInt("targetHeightPx", 1080),
                        audioTrackUri = root.optString("audioTrackUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                        loopAudio = root.optBoolean("loopAudio", true),
                        transition = enumOrDefault(root.optString("transition"), SlideshowTransition.FADE),
                        transitionDurationMs = root.optLong("transitionDurationMs", 500L),
                        explicitOutputUri = explicitOut,
                        summaryTitle = title
                    )
                }
                "RepairMedia" -> RepairMedia(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    mode = enumOrDefault(root.optString("mode"), RepairMediaMode.AUTO_DETECT),
                    referenceVideoUri = root.optString("referenceVideoUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "StripTracks" -> {
                    val aArr = root.optJSONArray("keepAudioTrackIndices")
                    val audioIds = buildList {
                        if (aArr != null) for (i in 0 until aArr.length()) add(aArr.getInt(i))
                    }
                    val sArr = root.optJSONArray("keepSubtitleTrackIndices")
                    val subIds = buildList {
                        if (sArr != null) for (i in 0 until sArr.length()) add(sArr.getInt(i))
                    }
                    StripTracks(
                        inputUri = Uri.parse(root.getString("inputUri")),
                        keepVideo = root.optBoolean("keepVideo", true),
                        keepAudioTrackIndices = audioIds,
                        keepSubtitleTrackIndices = subIds,
                        explicitOutputUri = explicitOut,
                        summaryTitle = title
                    )
                }
                "ShiftAudioSync" -> ShiftAudioSync(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    audioOffsetMs = root.optLong("audioOffsetMs", 0L),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "StitchImages" -> {
                    val arr = root.getJSONArray("inputUris")
                    val uris = buildList {
                        for (i in 0 until arr.length()) add(Uri.parse(arr.getString(i)))
                    }
                    StitchImages(
                        inputUris = uris,
                        orientation = enumOrDefault(root.optString("orientation"), StitchOrientation.VERTICAL),
                        gapPx = root.optInt("gapPx", 0),
                        backgroundColorArgb = root.optInt("backgroundColorArgb", 0xFFFFFFFF.toInt()),
                        normalizeDimensionPx = root.optInt("normalizeDimensionPx", 2048),
                        outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                        quality = root.optInt("quality", 92),
                        explicitOutputUri = explicitOut,
                        summaryTitle = title
                    )
                }
                "SplitImageGrid" -> SplitImageGrid(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    rows = root.optInt("rows", 3),
                    columns = root.optInt("columns", 3),
                    outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                    quality = root.optInt("quality", 92),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "WatermarkBorderImage" -> WatermarkBorderImage(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    watermarkMode = enumOrDefault(root.optString("watermarkMode"), PhotoWatermarkMode.TEXT),
                    watermarkText = root.optString("watermarkText", ""),
                    watermarkLogoUri = root.optString("watermarkLogoUri", "").takeIf { it.isNotBlank() }?.let(Uri::parse),
                    watermarkPosition = enumOrDefault(root.optString("watermarkPosition"), WatermarkPosition.BOTTOM_RIGHT),
                    watermarkOpacity = root.optDouble("watermarkOpacity", 0.85).toFloat(),
                    watermarkScaleFraction = root.optDouble("watermarkScaleFraction", 0.20).toFloat(),
                    watermarkColorArgb = root.optInt("watermarkColorArgb", 0xFFFFFFFF.toInt()),
                    borderStyle = enumOrDefault(root.optString("borderStyle"), PhotoBorderStyle.NONE),
                    borderWidthPercent = root.optInt("borderWidthPercent", 8),
                    borderColorArgb = root.optInt("borderColorArgb", 0xFFFFFFFF.toInt()),
                    polaroidCaption = root.optString("polaroidCaption", ""),
                    outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                    quality = root.optInt("quality", 92),
                    stripExif = root.optBoolean("stripExif", false),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "RasterizeSvg" -> RasterizeSvg(
                    inputUri = Uri.parse(root.getString("inputUri")),
                    targetWidthPx = root.optInt("targetWidthPx", 2048),
                    targetHeightPx = root.optInt("targetHeightPx", 2048),
                    backgroundColorArgb = root.optInt("backgroundColorArgb", 0x00000000),
                    outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.PNG),
                    quality = root.optInt("quality", 95),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "ExtractAnimatedFrames" -> {
                    val arr = root.optJSONArray("frameIndices")
                    val indices = buildList {
                        if (arr != null) for (i in 0 until arr.length()) add(arr.getInt(i))
                    }
                    ExtractAnimatedFrames(
                        inputUri = Uri.parse(root.getString("inputUri")),
                        frameIndices = indices,
                        maxFrames = root.optInt("maxFrames", 60),
                        outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.PNG),
                        quality = root.optInt("quality", 95),
                        explicitOutputUri = explicitOut,
                        summaryTitle = title
                    )
                }
                "LayerPhotoComposite" -> LayerPhotoComposite(
                    basePhotoUri = Uri.parse(root.getString("basePhotoUri")),
                    projectJson = root.getString("projectJson"),
                    maxOutputDimensionPx = root.optInt("maxOutputDimensionPx", 4096),
                    outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                    quality = root.optInt("quality", 95),
                    preserveGainmap = root.optBoolean("preserveGainmap", true),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                "CollageExport" -> CollageExport(
                    collageJson = root.getString("collageJson"),
                    outputFormat = enumOrDefault(root.optString("outputFormat"), ImageOutputFormat.JPEG),
                    quality = root.optInt("quality", 95),
                    explicitOutputUri = explicitOut,
                    summaryTitle = title
                )
                else -> throw IllegalArgumentException("Unknown MediaJob type: $type")
            }
        }

        private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T {
            if (raw.isNullOrBlank()) return default
            return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
        }

        private fun encodeCrop(c: NormalizedCrop): JSONObject = JSONObject().apply {
            put("l", c.leftFraction.toDouble())
            put("t", c.topFraction.toDouble())
            put("r", c.rightFraction.toDouble())
            put("b", c.bottomFraction.toDouble())
        }

        private fun decodeCrop(obj: JSONObject): NormalizedCrop = NormalizedCrop(
            leftFraction = obj.optDouble("l", 0.0).toFloat(),
            topFraction = obj.optDouble("t", 0.0).toFloat(),
            rightFraction = obj.optDouble("r", 1.0).toFloat(),
            bottomFraction = obj.optDouble("b", 1.0).toFloat()
        )

        private fun encodeTags(t: EmbeddedMediaTags): JSONObject = JSONObject().apply {
            put("title", t.title)
            put("artist", t.artist)
            put("album", t.album)
            put("year", t.year)
            put("genre", t.genre)
            put("trackNumber", t.trackNumber)
            put("comment", t.comment)
            put("hasEmbeddedCoverArt", t.hasEmbeddedCoverArt)
        }

        private fun decodeTags(t: JSONObject): EmbeddedMediaTags = EmbeddedMediaTags(
            title = t.optString("title"),
            artist = t.optString("artist"),
            album = t.optString("album"),
            year = t.optString("year"),
            genre = t.optString("genre"),
            trackNumber = t.optString("trackNumber"),
            comment = t.optString("comment"),
            hasEmbeddedCoverArt = t.optBoolean("hasEmbeddedCoverArt", false)
        )
    }
}
