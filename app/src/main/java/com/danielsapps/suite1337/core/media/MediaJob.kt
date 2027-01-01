package com.danielsapps.suite1337.core.media

import android.net.Uri
import kotlin.math.abs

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
        // Timeline voiceover overlay & advanced video filters
        val voiceoverAudioUri: Uri? = null,
        val voiceoverOffsetMs: Long = 0L,
        val voiceoverAutoDuckBackground: Boolean = true,
        val voiceoverUseGtcrnDenoise: Boolean = true,
        val voiceoverNormalizeLufs: Boolean = true,
        val chromaKeyEnabled: Boolean = false,
        val chromaKeyHexColor: String = "00FF00",
        val chromaKeySimilarity: Float = 0.22f,
        val chromaKeyBlend: Float = 0.08f,
        val chromaKeyDespillType: String = "green",
        val timelapseDeflicker: Boolean = false,
        val deflickerWindowSize: Int = 5,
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
                timelapseDeflicker ||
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
                voiceoverAudioUri != null ||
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
        val crop: NormalizedCrop? = null,
        val straightenDegrees: Float = 0f,
        val brightness: Float = 0f,
        val contrast: Float = 0f,
        val saturation: Float = 0f,
        val warmth: Float = 0f,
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
        fun serialize(job: MediaJob): String = MediaJobJsonSerializer.serialize(job)
        fun deserialize(json: String): MediaJob = MediaJobJsonDeserializer.deserialize(json)
    }
}
