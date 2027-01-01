package com.danielsapps.suite1337.ui.studio

import android.graphics.Bitmap
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AnimatedFormat
import com.danielsapps.suite1337.core.media.AspectFitMode
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.CompatibilityReport
import com.danielsapps.suite1337.core.media.ContainerCodecCompatibilityGuard
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.EstimatedSizeResult
import com.danielsapps.suite1337.core.media.FrameImageFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.RecentMediaItem
import com.danielsapps.suite1337.core.media.ReverseMode
import com.danielsapps.suite1337.core.media.SavingsBadgeTone
import com.danielsapps.suite1337.core.media.SlideshowTransition
import com.danielsapps.suite1337.core.media.StudioCapabilities
import com.danielsapps.suite1337.core.media.StudioCompatibilityInput
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.media.StudioSection
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.TimeRangeMs
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.studio.RemoteStudioOrigin
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropState
import kotlin.math.abs

data class MediaStudioUiState(
    val activePanel: StudioPanel = StudioPanel.OVERVIEW,
    val inputUri: Uri? = null,
    val displayName: String = "",
    val metadata: MediaMetadataInfo? = null,
    val isInspecting: Boolean = false,
    val waveformPeaks: List<Float> = emptyList(),
    val isLoadingWaveform: Boolean = false,

    // Timeline & Multi-Cut Ripple Delete
    val selectionStartMs: Long = 0L,
    val selectionEndMs: Long = 0L,
    val keptSegments: List<TimeRangeMs> = emptyList(),
    val cutUndoStack: List<List<TimeRangeMs>> = emptyList(),
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,

    // Stream Mode Switches
    val extractAudioOnly: Boolean = false,
    val coverImageToVideoUri: Uri? = null,
    val coverImageDisplayName: String? = null,

    // Output Container & Codecs
    val container: ContainerFormat = ContainerFormat.MP4,
    val videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
    val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
    val videoCrf: Int = 23,
    val explicitVideoBitrateMbpsInput: String = "",
    val targetHeightPx: Int? = null,
    val targetFps: Int? = null,
    val audioBitrateKbps: Int = 192,

    // Manual vs Target Size Mode
    val useTargetSizeMode: Boolean = false,
    val targetSizeMbInput: String = "25",
    val strictSizeCap: Boolean = false,
    val lockResolution: Boolean = false,

    // Video Tools
    val hdrToSdrToneMap: Boolean = false,
    val stabilizeVideo: Boolean = false,
    val stabilizeShakiness: Int = 6,
    val stabilizeSmoothing: Int = 15,
    val aspectRatioPreset: AspectRatioPreset = AspectRatioPreset.ORIGINAL,
    val aspectFitMode: AspectFitMode = AspectFitMode.BLUR_PAD,
    val blurPadRadius: Int = 24,
    val rotationDegrees: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val cropInsetPercent: Int = 0,
    val speedFactor: Float = 1.0f,
    val smoothMotionInterpolate: Boolean = false,
    val reverseMode: ReverseMode = ReverseMode.NONE,
    val watermarkText: String = "",
    val watermarkImageUri: Uri? = null,
    val watermarkImageName: String? = null,
    val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val watermarkOpacity: Float = 0.85f,

    // GIF / Animated WebP & Frame Grabber
    val animatedFormat: AnimatedFormat = AnimatedFormat.GIF,
    val animatedFps: Int = 15,
    val animatedWidthPx: Int = 480,
    val frameGrabFormat: FrameImageFormat = FrameImageFormat.PNG,

    // Audio Tools (Track Selection, Mixer, Leveler, Cleanup, Pitch/Tempo/EQ)
    val selectedAudioTrackIndex: Int = 0,
    val originalAudioVolumePercent: Int = 100,
    val secondaryAudioUri: Uri? = null,
    val secondaryAudioName: String? = null,
    val secondaryAudioVolumePercent: Int = 100,
    val secondaryAudioOffsetMs: Long = 0L,
    val loopSecondaryAudio: Boolean = true,
    val levelingMode: AudioLevelingMode = AudioLevelingMode.OFF,
    val voiceFocusMode: VoiceFocusMode = VoiceFocusMode.OFF,
    val normalizeLufs: Boolean = false,
    val denoiseAudio: Boolean = false,
    val removeSilence: Boolean = false,
    val pitchSemitones: Float = 0f,
    val audioTempo: Float = 1.0f,
    val eqPreset: AudioEqPreset = AudioEqPreset.FLAT,

    // Timeline Voiceover Overlay
    val voiceoverAudioUri: Uri? = null,
    val voiceoverDisplayName: String? = null,
    val voiceoverOffsetMs: Long = 0L,
    val voiceoverAutoDuckBackground: Boolean = true,
    val voiceoverUseGtcrnDenoise: Boolean = true,
    val voiceoverNormalizeLufs: Boolean = true,

    // Chroma Key PiP & Timelapse Deflicker
    val chromaKeyEnabled: Boolean = false,
    val chromaKeyHexColor: String = "00FF00",
    val chromaKeySimilarity: Float = 0.22f,
    val chromaKeyBlend: Float = 0.08f,
    val chromaKeyDespillType: String = "green",
    val timelapseDeflicker: Boolean = false,
    val deflickerWindowSize: Int = 5,

    // Subtitle Track
    val subtitleAction: StudioSubtitleAction = StudioSubtitleAction.COPY_SOFT,
    val selectedSubtitleTrackIndex: Int = 0,
    val externalSubtitleUri: Uri? = null,
    val externalSubtitleName: String? = null,

    // Tags & Album Art
    val tagTitle: String = "",
    val tagArtist: String = "",
    val tagAlbum: String = "",
    val tagYear: String = "",
    val tagGenre: String = "",
    val tagComment: String = "",
    val coverArtUri: Uri? = null,
    val coverArtName: String? = null,
    val tagsModified: Boolean = false,

    // Photo Slideshow Maker (2-50 photos, xfade)
    val slideshowPhotoUris: List<Uri> = emptyList(),
    val slideshowSlideDurationMs: Long = 3_000L,
    val slideshowTransition: SlideshowTransition = SlideshowTransition.FADE,
    val slideshowTransitionDurationMs: Long = 500L,
    val slideshowAspectPreset: AspectRatioPreset = AspectRatioPreset.RATIO_16_9,
    val slideshowTargetHeightPx: Int = 1080,
    val slideshowAudioUri: Uri? = null,
    val slideshowAudioName: String? = null,

    // Live Computed Compatibility & Size Estimate
    val compatibilityReport: CompatibilityReport = ContainerCodecCompatibilityGuard.evaluate(
        StudioCompatibilityInput(
            container = ContainerFormat.MP4,
            videoCodec = VideoCodecOption.MATCH_SOURCE,
            audioCodec = AudioCodecOption.MATCH_SOURCE,
            extractAudioOnly = false,
            hasCoverImageToVideo = false,
            hdrToSdrToneMap = false,
            subtitleAction = StudioSubtitleAction.COPY_SOFT,
            hasExternalSubtitle = false
        ),
        source = null
    ),
    val sizeEstimate: EstimatedSizeResult = EstimatedSizeResult(
        originalBytes = null,
        estimatedBytes = 0L,
        deltaBytes = null,
        percentSaved = null,
        badgeTone = SavingsBadgeTone.NEUTRAL,
        keptDurationMs = 0L,
        breakdownLabel = UiText.StringResource(R.string.studio_vm_empty_breakdown)
    ),

    // Execution & Console Status
    val isExporting: Boolean = false,
    val progressPercent: Int = 0,
    val statusMessage: UiText? = null,
    val outputUri: Uri? = null,
    val errorMessage: UiText? = null,
    val lastFfmpegLog: String? = null,

    // ---- File-first single-pass form ----
    val recentItems: List<RecentMediaItem> = emptyList(),
    val batchUris: List<Uri> = emptyList(),
    val scrollTarget: StudioSection? = null,
    val sidecarSubtitleUris: List<Uri> = emptyList(),
    val sidecarSubtitleNames: List<String> = emptyList(),

    // Dropdown overrides: `null` / `true` always mean "Original (<probed spec>)"
    val containerOriginal: Boolean = true,
    val videoQualityOriginal: Boolean = true,
    val audioBitrateOriginal: Boolean = true,
    val targetSampleRateHz: Int? = null,
    val targetChannels: Int? = null,

    // Photo / RAW section (image inputs only)
    val imageFormat: ImageOutputFormat? = null,
    val imageMaxDimensionPx: Int? = null,
    val imageQuality: Int? = null,
    val imageStripExif: Boolean = false,
    val imageDropGainmap: Boolean = false,
    val photoCropState: QuickPhotoCropState = QuickPhotoCropState(),
    val photoBrightness: Float = 0f,
    val photoContrast: Float = 0f,
    val photoSaturation: Float = 0f,
    val photoWarmth: Float = 0f,

    // 3D LUT grading & live histogram
    val lutFilePath: String? = null,
    val lutIntensity: Float = 1.0f,
    val availableLuts: List<LutEntryInfo> = emptyList(),
    val lutSwatches: Map<String, Bitmap> = emptyMap(),
    val showHistogram: Boolean = false,
    val showClippingZebra: Boolean = false,

    // Remote URI staging (`smb://`, `sftp://`, `webdav://`, `cloud://`) -> `cacheDir/incoming_share/`
    val isStagingRemoteSource: Boolean = false,
    val remoteStageProgressPercent: Int = 0,
    val remoteStageBytesCopied: Long = 0L,
    val remoteStageTotalBytes: Long = 0L,
    val remoteOrigin: RemoteStudioOrigin? = null,
    val saveExportToRemoteSourceFolder: Boolean = false
) {
    val capabilities: StudioCapabilities
        get() = StudioCapabilities.from(
            meta = metadata,
            attachedSubtitleFileCount = sidecarSubtitleUris.size,
            externalSubtitleChosen = externalSubtitleUri != null
        )

    val isImageSource: Boolean get() = metadata?.isImage == true
    val isBatch: Boolean get() = batchUris.size > 1
    val hasPhotoLightColorChanges: Boolean
        get() = abs(photoBrightness) >= 0.5f ||
            abs(photoContrast) >= 0.5f ||
            abs(photoSaturation) >= 0.5f ||
            abs(photoWarmth) >= 0.5f

    /** `true` once at least one basic or advanced photo option moved off *Original*. */
    val imageHasChanges: Boolean
        get() {
            val meta = metadata ?: return false
            val sourceFormat = StudioOriginalResolver.imageFormatFromExtension(meta.containerExtension)
            val formatChanged = imageFormat != null && imageFormat != sourceFormat
            val hasLut = !lutFilePath.isNullOrBlank() && lutIntensity > 0.005f
            return formatChanged ||
                imageMaxDimensionPx != null ||
                imageQuality != null ||
                rotationDegrees % 360 != 0 ||
                flipHorizontal ||
                flipVertical ||
                !photoCropState.isIdentity ||
                hasPhotoLightColorChanges ||
                imageDropGainmap ||
                imageStripExif ||
                hasLut
        }

    /** Count of non-default options inside the collapsed `Advanced Encoding, Filters & Metadata` section. */
    val advancedModifiedCount: Int get() = countModifiedAdvancedOptions()

    fun countModifiedAdvancedOptions(): Int {
        var count = 0
        val hasLut = !lutFilePath.isNullOrBlank() && lutIntensity > 0.005f
        when {
            isImageSource -> {
                if (imageQuality != null) count++
                if (imageStripExif) count++
                if (imageDropGainmap) count++
                if (hasLut) count++
            }
            isAudioOnlySource -> {
                if (audioCodec != AudioCodecOption.MATCH_SOURCE) count++
                if (!audioBitrateOriginal) count++
                if (useTargetSizeMode) count++
                if (targetSampleRateHz != null) count++
                if (targetChannels != null) count++
                if (levelingMode != AudioLevelingMode.OFF) count++
                if (voiceFocusMode != VoiceFocusMode.OFF) count++
                if (normalizeLufs) count++
                if (denoiseAudio) count++
                if (removeSilence) count++
                if (eqPreset != AudioEqPreset.FLAT) count++
                if (secondaryAudioUri != null) count++
                if (tagsModified) count++
                if (coverArtUri != null) count++
                if (coverImageToVideoUri != null) count++
            }
            else -> {
                if (!containerOriginal) count++
                if (videoCodec != VideoCodecOption.MATCH_SOURCE) count++
                if (!videoQualityOriginal) count++
                if (explicitVideoBitrateMbpsInput.isNotBlank()) count++
                if (useTargetSizeMode) count++
                if (targetFps != null) count++
                if (hdrToSdrToneMap) count++
                if (stabilizeVideo) count++
                if (smoothMotionInterpolate) count++
                if (reverseMode != ReverseMode.NONE) count++
                if (watermarkText.isNotBlank() || watermarkImageUri != null) count++
                if (audioCodec != AudioCodecOption.MATCH_SOURCE) count++
                if (!audioBitrateOriginal) count++
                if (targetSampleRateHz != null) count++
                if (targetChannels != null) count++
                if (levelingMode != AudioLevelingMode.OFF) count++
                if (voiceFocusMode != VoiceFocusMode.OFF) count++
                if (normalizeLufs) count++
                if (denoiseAudio) count++
                if (removeSilence) count++
                if (eqPreset != AudioEqPreset.FLAT) count++
                if (abs(pitchSemitones) > 0.05f) count++
                if (abs(audioTempo - 1.0f) > 0.005f) count++
                if (secondaryAudioUri != null) count++
                if (subtitleAction != StudioSubtitleAction.COPY_SOFT || externalSubtitleUri != null) count++
                if (tagsModified) count++
                if (coverArtUri != null) count++
                if (hasLut) count++
            }
        }
        return count
    }

    val hasVideoStream: Boolean get() = metadata?.hasVideo == true
    val isAudioOnlySource: Boolean get() = metadata?.isAudioOnly == true
    val isTrackerOrMidiSource: Boolean get() = metadata?.isTrackerOrMidi == true
    val hasAnySubtitles: Boolean
        get() = (metadata?.subtitleTracks?.isNotEmpty() == true) || externalSubtitleUri != null
    val showVideoControls: Boolean
        get() = (hasVideoStream && !extractAudioOnly) || (isAudioOnlySource && coverImageToVideoUri != null)
    val durationMs: Long get() = metadata?.durationMs ?: 0L
}

internal fun MediaStudioUiState.hasAudioFiltersActive(): Boolean =
    levelingMode != AudioLevelingMode.OFF ||
        voiceFocusMode != VoiceFocusMode.OFF ||
        normalizeLufs ||
        denoiseAudio ||
        removeSilence ||
        fadeInMs > 0L ||
        fadeOutMs > 0L ||
        abs(pitchSemitones) > 0.05f ||
        abs(audioTempo - 1.0f) > 0.005f ||
        abs(speedFactor - 1.0f) > 0.001f ||
        eqPreset != AudioEqPreset.FLAT ||
        originalAudioVolumePercent != 100 ||
        secondaryAudioUri != null ||
        voiceoverAudioUri != null ||
        reverseMode != ReverseMode.NONE

internal fun MediaStudioUiState.hasComplexFfmpegFilters(): Boolean =
    hdrToSdrToneMap ||
        stabilizeVideo ||
        (aspectRatioPreset != AspectRatioPreset.ORIGINAL && aspectFitMode == AspectFitMode.BLUR_PAD) ||
        smoothMotionInterpolate ||
        timelapseDeflicker ||
        reverseMode != ReverseMode.NONE ||
        watermarkText.isNotBlank() ||
        watermarkImageUri != null ||
        subtitleAction == StudioSubtitleAction.BURN_IN ||
        externalSubtitleUri != null ||
        coverImageToVideoUri != null ||
        hasAudioFiltersActive() ||
        tagsModified ||
        coverArtUri != null ||
        (!lutFilePath.isNullOrBlank() && lutIntensity > 0.005f)

internal fun MediaStudioUiState.toCompatibilityInput(): StudioCompatibilityInput =
    StudioCompatibilityInput(
        container = container,
        videoCodec = videoCodec,
        audioCodec = audioCodec,
        extractAudioOnly = extractAudioOnly,
        hasCoverImageToVideo = coverImageToVideoUri != null,
        hdrToSdrToneMap = hdrToSdrToneMap,
        subtitleAction = subtitleAction,
        hasExternalSubtitle = externalSubtitleUri != null,
        externalSubtitleExtension = externalSubtitleName?.substringAfterLast('.', ""),
        selectedAudioTrackIndex = selectedAudioTrackIndex,
        selectedSubtitleTrackIndex = selectedSubtitleTrackIndex,
        hasComplexFfmpegFilters = hasComplexFfmpegFilters(),
        hasMultiCutRipple = keptSegments.size > 1
    )
