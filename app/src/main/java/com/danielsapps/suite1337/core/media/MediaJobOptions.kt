package com.danielsapps.suite1337.core.media

import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.danielsapps.suite1337.R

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
