package com.danielsapps.suite1337.ui.studio

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.core.media.AnimatedFormat
import com.danielsapps.suite1337.core.media.AspectFitMode
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.CompatibilityQuickFix
import com.danielsapps.suite1337.core.media.CompatibilityReport
import com.danielsapps.suite1337.core.media.ContainerCodecCompatibilityGuard
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.EmbeddedMediaTags
import com.danielsapps.suite1337.core.media.EstimatedSizeResult
import com.danielsapps.suite1337.core.media.FrameImageFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.RecentMediaItem
import com.danielsapps.suite1337.core.media.RecentMediaProvider
import com.danielsapps.suite1337.core.media.SidecarSubtitleFinder
import com.danielsapps.suite1337.core.media.StudioCapabilities
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.media.StudioSection
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.MediaSizeEstimateRequest
import com.danielsapps.suite1337.core.media.MediaSizeEstimator
import com.danielsapps.suite1337.core.media.MediaStreamInspector
import com.danielsapps.suite1337.core.media.NormalizedCrop
import com.danielsapps.suite1337.core.media.ReverseMode
import com.danielsapps.suite1337.core.media.SavingsBadgeTone
import com.danielsapps.suite1337.core.media.SlideshowTransition
import com.danielsapps.suite1337.core.media.StudioCompatibilityInput
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.TimeRangeMs
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.ui.components.ORIGINAL_SWATCH_KEY
import com.danielsapps.suite1337.data.presets.CustomFfmpegPreset
import com.danielsapps.suite1337.data.presets.PresetRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
    /** Newest MediaStore items shown with the picker while no file is loaded. */
    val recentItems: List<RecentMediaItem> = emptyList(),
    /** Homogeneous batch (same media family) sharing one form; the first entry is [inputUri]. */
    val batchUris: List<Uri> = emptyList(),
    /** Section to scroll to once the file is probed (drawer tool shortcuts). */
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

    // 3D LUT grading & live histogram
    val lutFilePath: String? = null,
    val lutIntensity: Float = 1.0f,
    val availableLuts: List<LutEntryInfo> = emptyList(),
    val lutSwatches: Map<String, Bitmap> = emptyMap(),
    val showHistogram: Boolean = false,
    val showClippingZebra: Boolean = false
) {
    val capabilities: StudioCapabilities
        get() = StudioCapabilities.from(
            meta = metadata,
            attachedSubtitleFileCount = sidecarSubtitleUris.size,
            externalSubtitleChosen = externalSubtitleUri != null
        )

    val isImageSource: Boolean
        get() = metadata?.isImage == true

    val isBatch: Boolean
        get() = batchUris.size > 1

    /** `true` once at least one photo option moved off *Original*. */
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
                imageDropGainmap ||
                imageStripExif ||
                hasLut
        }

    val hasVideoStream: Boolean
        get() = metadata?.hasVideo == true

    val isAudioOnlySource: Boolean
        get() = metadata?.isAudioOnly == true

    val isTrackerOrMidiSource: Boolean
        get() = metadata?.isTrackerOrMidi == true

    val hasAnySubtitles: Boolean
        get() = (metadata?.subtitleTracks?.isNotEmpty() == true) || externalSubtitleUri != null

    val showVideoControls: Boolean
        get() = (hasVideoStream && !extractAudioOnly) || (isAudioOnlySource && coverImageToVideoUri != null)

    val durationMs: Long
        get() = metadata?.durationMs ?: 0L
}

class MediaStudioViewModel(
    private val engine: MediaEngine,
    private val streamInspector: MediaStreamInspector,
    private val storage: ScopedMediaStorage,
    private val settingsPreferences: AppSettingsPreferences,
    private val presetRepository: PresetRepository,
    private val onEnqueueBackgroundJob: (MediaJob) -> Unit,
    private val recentMediaProvider: RecentMediaProvider? = null,
    private val imageSizeProbe: (suspend (Uri, Long?, ImageOutputFormat, Int, Int?) -> EstimatedSizeResult)? = null,
    private val lutRepository: LutRepository? = null
) : ViewModel() {

    private val _state = MutableStateFlow(
        MediaStudioUiState(
            strictSizeCap = settingsPreferences.settingsState.value.strictSizeCapDefault
        )
    )
    val state: StateFlow<MediaStudioUiState> = _state.asStateFlow()

    val customFfmpegPresets: StateFlow<List<CustomFfmpegPreset>> =
        presetRepository.customFfmpegPresetsFlow.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = PresetRepository.defaultFfmpegStarterPresets
        )

    private var activeExportJob: Job? = null
    private var inspectJob: Job? = null
    private var imageEstimateJob: Job? = null
    private var lutSwatchJob: Job? = null

    init {
        refreshRecentItems()
    }

    /** Reloads the bounded "recent items" strip shown while no file is loaded. */
    fun refreshRecentItems() {
        val provider = recentMediaProvider ?: return
        viewModelScope.launch {
            val items = runCatching { provider.load() }.getOrDefault(emptyList())
            _state.update { it.copy(recentItems = items) }
        }
    }

    fun initializeDeepLink(
        initialPanel: StudioPanel,
        initialUri: Uri?,
        initialBatchUris: List<Uri>,
        initialLevelingMode: AudioLevelingMode?,
        initialVoiceFocusMode: VoiceFocusMode?,
        initialExtractAudio: Boolean
    ) {
        updateAndRecompute { current ->
            val nextLeveling = when {
                initialLevelingMode != null -> initialLevelingMode
                initialPanel == StudioPanel.AUDIO_LEVELER && current.levelingMode == AudioLevelingMode.OFF ->
                    AudioLevelingMode.GENTLE
                else -> current.levelingMode
            }
            val nextVoice = initialVoiceFocusMode ?: current.voiceFocusMode
            val nextExtract = initialExtractAudio || current.extractAudioOnly
            val nextContainer = if (nextExtract && !current.container.isAudioOnly) {
                ContainerFormat.M4A
            } else {
                current.container
            }
            val nextSlideshowUris = if (initialPanel == StudioPanel.SLIDESHOW && initialBatchUris.isNotEmpty()) {
                initialBatchUris.take(50)
            } else {
                current.slideshowPhotoUris
            }
            current.copy(
                activePanel = initialPanel,
                scrollTarget = initialPanel.section ?: current.scrollTarget,
                levelingMode = nextLeveling,
                voiceFocusMode = nextVoice,
                extractAudioOnly = nextExtract,
                container = nextContainer,
                slideshowPhotoUris = nextSlideshowUris
            )
        }

        val targetUri = initialUri ?: if (initialPanel != StudioPanel.SLIDESHOW) initialBatchUris.firstOrNull() else null
        if (initialPanel != StudioPanel.SLIDESHOW && initialBatchUris.size > 1 && initialUri == null) {
            _state.update { it.copy(batchUris = initialBatchUris.take(MAX_BATCH)) }
        }
        if (targetUri != null && _state.value.inputUri != targetUri) {
            selectInputUri(targetUri, keepBatch = initialBatchUris.size > 1 && initialUri == null)
        }
    }

    /** Clears the loaded file so the picker + recent items are shown again. */
    fun clearInput() {
        inspectJob?.cancel()
        imageEstimateJob?.cancel()
        _state.update {
            MediaStudioUiState(
                activePanel = StudioPanel.OVERVIEW,
                strictSizeCap = settingsPreferences.settingsState.value.strictSizeCapDefault,
                recentItems = it.recentItems
            )
        }
    }

    fun consumeScrollTarget() {
        _state.update { it.copy(scrollTarget = null) }
    }

    fun setActivePanel(panel: StudioPanel) {
        updateAndRecompute { it.copy(activePanel = panel) }
    }

    fun selectInputUri(uri: Uri, keepBatch: Boolean = false) {
        storage.tryTakePersistableReadPermission(uri)
        val fallbackName = storage.resolveDisplayName(uri)
        inspectJob?.cancel()
        imageEstimateJob?.cancel()
        updateAndRecompute {
            it.copy(
                inputUri = uri,
                displayName = fallbackName,
                isInspecting = true,
                metadata = null,
                waveformPeaks = emptyList(),
                isLoadingWaveform = true,
                keptSegments = emptyList(),
                cutUndoStack = emptyList(),
                selectionStartMs = 0L,
                selectionEndMs = 0L,
                outputUri = null,
                errorMessage = null,
                statusMessage = null,
                batchUris = if (keepBatch) it.batchUris else emptyList(),
                sidecarSubtitleUris = emptyList(),
                sidecarSubtitleNames = emptyList(),
                containerOriginal = true,
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.MATCH_SOURCE,
                videoQualityOriginal = true,
                audioBitrateOriginal = true,
                targetSampleRateHz = null,
                targetChannels = null,
                targetHeightPx = null,
                targetFps = null,
                aspectRatioPreset = AspectRatioPreset.ORIGINAL,
                cropInsetPercent = 0,
                speedFactor = 1.0f,
                reverseMode = ReverseMode.NONE,
                hdrToSdrToneMap = false,
                stabilizeVideo = false,
                subtitleAction = StudioSubtitleAction.COPY_SOFT,
                imageFormat = null,
                imageMaxDimensionPx = null,
                imageQuality = null,
                imageStripExif = false,
                imageDropGainmap = false,
                rotationDegrees = 0,
                flipHorizontal = false,
                flipVertical = false,
                lutFilePath = null,
                lutIntensity = 1.0f
            )
        }
        loadLutsAndSwatches()

        inspectJob = viewModelScope.launch {
            val sfPath = settingsPreferences.settingsState.value.midiSoundFontPath
            val meta = runCatching {
                streamInspector.inspectStreams(uri, soundFontPath = sfPath)
            }.getOrNull()
            val sidecars = if (meta != null && meta.hasVideo) findSidecarSubtitles(uri) else emptyList()

            updateAndRecompute { cur ->
                val isAudioOnly = meta?.isAudioOnly == true
                val sourceContainer = StudioOriginalResolver.containerFromExtension(meta?.containerExtension)
                val defaultContainer = when {
                    cur.extractAudioOnly || isAudioOnly -> {
                        when {
                            cur.extractAudioOnly && !isAudioOnly ->
                                if (cur.container.isAudioOnly) cur.container else ContainerFormat.M4A
                            sourceContainer?.isAudioOnly == true -> sourceContainer
                            cur.container.isAudioOnly -> cur.container
                            else -> ContainerFormat.M4A
                        }
                    }
                    sourceContainer != null && !sourceContainer.isAudioOnly -> sourceContainer
                    else -> ContainerFormat.MP4
                }
                val defaultAudioCodec = if (meta?.isTrackerOrMidi == true && cur.audioCodec == AudioCodecOption.MATCH_SOURCE) {
                    settingsPreferences.settingsState.value.defaultAudioCodec
                        .takeIf { it != AudioCodecOption.MATCH_SOURCE }
                        ?: AudioCodecOption.AAC
                } else {
                    cur.audioCodec
                }
                val defaultPanel = when {
                    cur.activePanel != StudioPanel.OVERVIEW -> cur.activePanel
                    isAudioOnly -> StudioPanel.TIMELINE
                    else -> StudioPanel.OVERVIEW
                }
                val tags = meta?.tags
                cur.copy(
                    displayName = meta?.fileName ?: cur.displayName,
                    metadata = meta,
                    isInspecting = false,
                    activePanel = defaultPanel,
                    container = defaultContainer,
                    containerOriginal = true,
                    audioCodec = defaultAudioCodec,
                    sidecarSubtitleUris = sidecars.map { Uri.fromFile(it) },
                    sidecarSubtitleNames = sidecars.map { it.name },
                    selectionStartMs = 0L,
                    selectionEndMs = meta?.durationMs ?: 0L,
                    keptSegments = emptyList(),
                    cutUndoStack = emptyList(),
                    tagTitle = tags?.title.orEmpty(),
                    tagArtist = tags?.artist.orEmpty(),
                    tagAlbum = tags?.album.orEmpty(),
                    tagYear = tags?.year.orEmpty(),
                    tagGenre = tags?.genre.orEmpty(),
                    tagComment = tags?.comment.orEmpty(),
                    tagsModified = false
                )
            }

            if (meta?.isImage == true) {
                _state.update { it.copy(isLoadingWaveform = false) }
                scheduleImageEstimate()
                return@launch
            }

            // Load cached RMS waveform envelope asynchronously
            val peaks = runCatching {
                streamInspector.extractWaveformPeaks(
                    uri = uri,
                    metadata = meta,
                    barCount = 120,
                    soundFontPath = sfPath
                )
            }.getOrDefault(emptyList())
            _state.update { it.copy(waveformPeaks = peaks, isLoadingWaveform = false) }
        }
    }

    /** `.srt` / `.vtt` / `.ass` files that sit next to a local source (direct paths or All-files access). */
    private suspend fun findSidecarSubtitles(uri: Uri): List<File> = withContext(Dispatchers.IO) {
        val file = when {
            uri.scheme == "file" && !uri.path.isNullOrBlank() -> File(uri.path!!)
            else -> storage.resolveLocalFileOrNull(uri)
        }
        SidecarSubtitleFinder.find(file)
    }

    // ---- Timeline & Multi-Cut Ripple Delete ----

    fun setMarkerA(ms: Long) {
        val dur = _state.value.durationMs.coerceAtLeast(1L)
        val clamped = ms.coerceIn(0L, dur)
        _state.update { cur ->
            val end = cur.selectionEndMs.coerceAtLeast((clamped + 100L).coerceAtMost(dur))
            cur.copy(selectionStartMs = clamped, selectionEndMs = end)
        }
    }

    fun setMarkerB(ms: Long) {
        val dur = _state.value.durationMs.coerceAtLeast(1L)
        val clamped = ms.coerceIn(0L, dur)
        _state.update { cur ->
            val start = cur.selectionStartMs.coerceAtMost((clamped - 100L).coerceAtLeast(0L))
            cur.copy(selectionStartMs = start, selectionEndMs = clamped)
        }
    }

    fun nudgeMarkerA(deltaMs: Long) = setMarkerA(_state.value.selectionStartMs + deltaMs)
    fun nudgeMarkerB(deltaMs: Long) = setMarkerB(_state.value.selectionEndMs + deltaMs)

    fun keepOnlySelection() {
        val cur = _state.value
        val dur = cur.durationMs.coerceAtLeast(1L)
        val start = cur.selectionStartMs.coerceIn(0L, dur)
        val end = cur.selectionEndMs.coerceIn(start, dur)
        if (end - start < 100L) return
        updateAndRecompute {
            it.copy(
                cutUndoStack = it.cutUndoStack + listOf(it.keptSegments),
                keptSegments = listOf(TimeRangeMs(start, end))
            )
        }
    }

    fun rippleDeleteSelection() {
        val cur = _state.value
        val dur = cur.durationMs.coerceAtLeast(1L)
        val cutStart = cur.selectionStartMs.coerceIn(0L, dur)
        val cutEnd = cur.selectionEndMs.coerceIn(cutStart, dur)
        if (cutEnd - cutStart < 100L) return

        val base = if (cur.keptSegments.isEmpty()) listOf(TimeRangeMs(0L, dur)) else cur.keptSegments
        val updated = buildList {
            base.forEach { seg ->
                when {
                    cutEnd <= seg.startMs || cutStart >= seg.endMs -> add(seg)
                    cutStart <= seg.startMs && cutEnd >= seg.endMs -> {
                        // Entire segment removed
                    }
                    cutStart > seg.startMs && cutEnd < seg.endMs -> {
                        if (cutStart - seg.startMs >= 100L) add(TimeRangeMs(seg.startMs, cutStart))
                        if (seg.endMs - cutEnd >= 100L) add(TimeRangeMs(cutEnd, seg.endMs))
                    }
                    cutStart <= seg.startMs -> {
                        if (seg.endMs - cutEnd >= 100L) add(TimeRangeMs(cutEnd, seg.endMs))
                    }
                    else -> {
                        if (cutStart - seg.startMs >= 100L) add(TimeRangeMs(seg.startMs, cutStart))
                    }
                }
            }
        }
        if (updated.isEmpty()) {
            _state.update { it.copy(errorMessage = UiText.StringResource(R.string.studio_vm_err_empty_timeline)) }
            return
        }
        updateAndRecompute {
            it.copy(
                cutUndoStack = it.cutUndoStack + listOf(it.keptSegments),
                keptSegments = updated,
                errorMessage = null
            )
        }
    }

    fun undoLastCut() {
        updateAndRecompute { cur ->
            val prev = cur.cutUndoStack.lastOrNull() ?: return@updateAndRecompute cur
            cur.copy(
                keptSegments = prev,
                cutUndoStack = cur.cutUndoStack.dropLast(1)
            )
        }
    }

    fun resetCuts() {
        updateAndRecompute { cur ->
            cur.copy(
                keptSegments = emptyList(),
                cutUndoStack = emptyList(),
                selectionStartMs = 0L,
                selectionEndMs = cur.durationMs
            )
        }
    }

    fun setFadeInMs(ms: Long) = updateAndRecompute { it.copy(fadeInMs = ms.coerceIn(0L, 5000L)) }
    fun setFadeOutMs(ms: Long) = updateAndRecompute { it.copy(fadeOutMs = ms.coerceIn(0L, 5000L)) }

    // ---- Stream Mode Switches & Compatibility Quick Fixes ----

    fun setExtractAudioOnly(extract: Boolean) {
        updateAndRecompute { cur ->
            val nextContainer = if (extract) {
                if (cur.container.isAudioOnly) cur.container else ContainerFormat.M4A
            } else {
                if (cur.container.isAudioOnly) ContainerFormat.MP4 else cur.container
            }
            cur.copy(
                extractAudioOnly = extract,
                container = nextContainer
            )
        }
    }

    fun setCoverImageToVideo(uri: Uri?) {
        val name = uri?.let {
            storage.tryTakePersistableReadPermission(it)
            storage.resolveDisplayName(it)
        }
        updateAndRecompute { cur ->
            val nextContainer = if (uri != null && cur.container.isAudioOnly) {
                ContainerFormat.MP4
            } else if (uri == null && cur.isAudioOnlySource && !cur.container.isAudioOnly) {
                ContainerFormat.M4A
            } else {
                cur.container
            }
            val nextVideoCodec = if (uri != null && cur.videoCodec == VideoCodecOption.MATCH_SOURCE) {
                VideoCodecOption.H264
            } else {
                cur.videoCodec
            }
            cur.copy(
                coverImageToVideoUri = uri,
                coverImageDisplayName = name,
                container = nextContainer,
                videoCodec = nextVideoCodec
            )
        }
    }

    fun applyQuickFix(fix: CompatibilityQuickFix) {
        updateAndRecompute { cur ->
            when (fix) {
                is CompatibilityQuickFix.SwitchContainer -> cur.copy(
                    container = fix.container,
                    containerOriginal = false,
                    extractAudioOnly = if (fix.container.isAudioOnly) true else cur.extractAudioOnly
                )
                is CompatibilityQuickFix.SwitchVideoCodec -> cur.copy(videoCodec = fix.codec)
                is CompatibilityQuickFix.SwitchAudioCodec -> cur.copy(audioCodec = fix.codec)
                CompatibilityQuickFix.BurnInSubtitles -> cur.copy(subtitleAction = StudioSubtitleAction.BURN_IN)
                CompatibilityQuickFix.StripSubtitles -> cur.copy(subtitleAction = StudioSubtitleAction.STRIP)
                CompatibilityQuickFix.EnableHdrToSdrToneMap -> cur.copy(hdrToSdrToneMap = true)
                CompatibilityQuickFix.MuteAudio -> cur.copy(audioCodec = AudioCodecOption.MUTE)
            }
        }
    }

    // ---- Container, Codecs, Quality & Target Size ----

    fun setContainer(container: ContainerFormat) = updateAndRecompute { cur ->
        cur.copy(
            container = container,
            containerOriginal = false,
            extractAudioOnly = if (container.isAudioOnly) true else cur.extractAudioOnly
        )
    }

    /** Back to `Original (<source container>)`. */
    fun setContainerOriginal() = updateAndRecompute { cur ->
        val source = StudioOriginalResolver.containerFromExtension(cur.metadata?.containerExtension)
        cur.copy(
            container = source?.takeIf { !it.isAudioOnly || cur.extractAudioOnly || cur.isAudioOnlySource }
                ?: cur.container,
            containerOriginal = true
        )
    }

    fun setVideoCodec(codec: VideoCodecOption) = updateAndRecompute { it.copy(videoCodec = codec) }
    fun setAudioCodec(codec: AudioCodecOption) = updateAndRecompute { it.copy(audioCodec = codec) }
    fun setVideoCrf(crf: Int) = updateAndRecompute {
        it.copy(videoCrf = crf.coerceIn(14, 36), videoQualityOriginal = false)
    }
    fun setVideoQualityOriginal() = updateAndRecompute { it.copy(videoQualityOriginal = true) }
    fun setExplicitVideoBitrateMbps(raw: String) = updateAndRecompute { it.copy(explicitVideoBitrateMbpsInput = raw) }
    fun setTargetHeightPx(height: Int?) = updateAndRecompute { it.copy(targetHeightPx = height) }
    fun setTargetFps(fps: Int?) = updateAndRecompute { it.copy(targetFps = fps) }
    fun setAudioBitrateKbps(kbps: Int) = updateAndRecompute {
        it.copy(audioBitrateKbps = kbps, audioBitrateOriginal = false)
    }
    fun setAudioBitrateOriginal() = updateAndRecompute { it.copy(audioBitrateOriginal = true) }
    fun setTargetSampleRateHz(hz: Int?) = updateAndRecompute { it.copy(targetSampleRateHz = hz) }
    fun setTargetChannels(channels: Int?) = updateAndRecompute { it.copy(targetChannels = channels) }

    // ---- Photo / RAW (image inputs) ----

    fun setImageFormat(format: ImageOutputFormat?) {
        updateAndRecompute { it.copy(imageFormat = format) }
        scheduleImageEstimate()
    }

    fun setImageMaxDimensionPx(px: Int?) {
        updateAndRecompute { it.copy(imageMaxDimensionPx = px) }
        scheduleImageEstimate()
    }

    fun setImageQuality(quality: Int?) {
        updateAndRecompute { it.copy(imageQuality = quality) }
        scheduleImageEstimate()
    }

    fun setImageStripExif(strip: Boolean) = updateAndRecompute { it.copy(imageStripExif = strip) }
    fun setImageDropGainmap(drop: Boolean) = updateAndRecompute { it.copy(imageDropGainmap = drop) }

    // ---- 3D LUT Grading & Live Histogram ----

    fun toggleHistogram() {
        _state.update { it.copy(showHistogram = !it.showHistogram) }
    }

    fun toggleClippingZebra() {
        _state.update { it.copy(showClippingZebra = !it.showClippingZebra) }
    }

    fun setLut(filePath: String?) = updateAndRecompute { it.copy(lutFilePath = filePath) }

    fun setLutIntensity(intensity: Float) = updateAndRecompute {
        it.copy(lutIntensity = intensity.coerceIn(0f, 1f))
    }

    fun loadLutsAndSwatches() {
        val repo = lutRepository ?: return
        lutSwatchJob?.cancel()
        lutSwatchJob = viewModelScope.launch {
            val luts = runCatching { repo.ensureStarterLutsAndList() }.getOrDefault(emptyList())
            val swatches = LinkedHashMap<String, Bitmap>(luts.size + 1)
            runCatching {
                swatches[ORIGINAL_SWATCH_KEY] = repo.renderSwatchPreview(null, null, swatchSizePx = 80)
                luts.forEach { entry ->
                    swatches[entry.filePath] = repo.renderSwatchPreview(null, entry.filePath, swatchSizePx = 80)
                }
            }
            _state.update { it.copy(availableLuts = luts, lutSwatches = swatches) }
        }
    }

    fun importLut(uri: Uri) {
        val repo = lutRepository ?: return
        viewModelScope.launch {
            repo.importLut(uri).onSuccess { entry ->
                setLut(entry.filePath)
                loadLutsAndSwatches()
                _state.update {
                    it.copy(
                        statusMessage = UiText.StringResource(R.string.lut_import_success, entry.displayName),
                        errorMessage = null
                    )
                }
            }.onFailure { err ->
                _state.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun deleteLut(entry: LutEntryInfo) {
        val repo = lutRepository ?: return
        viewModelScope.launch {
            if (repo.deleteLut(entry.filePath)) {
                if (_state.value.lutFilePath == entry.filePath) {
                    setLut(null)
                }
                loadLutsAndSwatches()
            }
        }
    }

    /** Debounced live size probe for photo exports (`MediaSizeEstimator.probePhotoOutputSize`). */
    private fun scheduleImageEstimate() {
        val probe = imageSizeProbe ?: return
        imageEstimateJob?.cancel()
        imageEstimateJob = viewModelScope.launch {
            delay(150L)
            val cur = _state.value
            val uri = cur.inputUri ?: return@launch
            val meta = cur.metadata ?: return@launch
            if (!meta.isImage) return@launch
            val format = cur.imageFormat
                ?: StudioOriginalResolver.imageFormatFromExtension(meta.containerExtension)
                ?: ImageOutputFormat.JPEG
            val estimate = runCatching {
                probe(uri, meta.fileSizeBytes, format, cur.imageQuality ?: ORIGINAL_IMAGE_QUALITY, cur.imageMaxDimensionPx)
            }.getOrNull() ?: return@launch
            _state.update { it.copy(sizeEstimate = estimate) }
        }
    }

    fun setUseTargetSizeMode(enabled: Boolean) = updateAndRecompute { it.copy(useTargetSizeMode = enabled) }
    fun setTargetSizeMbInput(raw: String) = updateAndRecompute { it.copy(targetSizeMbInput = raw) }
    fun setStrictSizeCap(strict: Boolean) = updateAndRecompute { it.copy(strictSizeCap = strict) }
    fun setLockResolution(lock: Boolean) = updateAndRecompute { it.copy(lockResolution = lock) }

    // ---- Video Tools ----

    fun setHdrToSdrToneMap(enabled: Boolean) = updateAndRecompute { it.copy(hdrToSdrToneMap = enabled) }
    fun setStabilizeVideo(enabled: Boolean) = updateAndRecompute { it.copy(stabilizeVideo = enabled) }
    fun setStabilizeSmoothing(valSmooth: Int) = updateAndRecompute { it.copy(stabilizeSmoothing = valSmooth.coerceIn(5, 30)) }
    fun setAspectRatioPreset(preset: AspectRatioPreset) = updateAndRecompute { it.copy(aspectRatioPreset = preset) }
    fun setAspectFitMode(mode: AspectFitMode) = updateAndRecompute { it.copy(aspectFitMode = mode) }
    fun setBlurPadRadius(radius: Int) = updateAndRecompute { it.copy(blurPadRadius = radius.coerceIn(8, 48)) }
    fun rotateClockwise90() = updateAndRecompute { it.copy(rotationDegrees = (it.rotationDegrees + 90) % 360) }
    fun setRotationDegrees(degrees: Int) = updateAndRecompute {
        it.copy(rotationDegrees = ((degrees % 360) + 360) % 360)
    }
    fun setFlipMode(horizontal: Boolean, vertical: Boolean) = updateAndRecompute {
        it.copy(flipHorizontal = horizontal, flipVertical = vertical)
    }

    /** Picks one of the sidecar `.srt` / `.vtt` / `.ass` files found next to the source. */
    fun selectSidecarSubtitle(uri: Uri) = setExternalSubtitle(uri)
    fun setFlipHorizontal(flip: Boolean) = updateAndRecompute { it.copy(flipHorizontal = flip) }
    fun setFlipVertical(flip: Boolean) = updateAndRecompute { it.copy(flipVertical = flip) }
    fun setCropInsetPercent(pct: Int) = updateAndRecompute { it.copy(cropInsetPercent = pct.coerceIn(0, 35)) }
    fun setSpeedFactor(speed: Float) = updateAndRecompute { it.copy(speedFactor = speed.coerceIn(0.25f, 4.0f)) }
    fun setSmoothMotionInterpolate(enabled: Boolean) = updateAndRecompute { it.copy(smoothMotionInterpolate = enabled) }
    fun setReverseMode(mode: ReverseMode) = updateAndRecompute { it.copy(reverseMode = mode) }
    fun setWatermarkText(text: String) = updateAndRecompute { it.copy(watermarkText = text) }
    fun setWatermarkPosition(pos: WatermarkPosition) = updateAndRecompute { it.copy(watermarkPosition = pos) }
    fun setWatermarkOpacity(op: Float) = updateAndRecompute { it.copy(watermarkOpacity = op.coerceIn(0.15f, 1f)) }

    fun setWatermarkImage(uri: Uri?) {
        val name = uri?.let {
            storage.tryTakePersistableReadPermission(it)
            storage.resolveDisplayName(it)
        }
        updateAndRecompute { it.copy(watermarkImageUri = uri, watermarkImageName = name) }
    }

    // ---- GIF / WebP & Frame Grab ----

    fun setAnimatedFormat(format: AnimatedFormat) = updateAndRecompute { it.copy(animatedFormat = format) }
    fun setAnimatedFps(fps: Int) = updateAndRecompute { it.copy(animatedFps = fps.coerceIn(5, 30)) }
    fun setAnimatedWidthPx(width: Int) = updateAndRecompute { it.copy(animatedWidthPx = width.coerceIn(240, 1080)) }
    fun setFrameGrabFormat(format: FrameImageFormat) = _state.update { it.copy(frameGrabFormat = format) }

    // ---- Audio Tools ----

    fun setSelectedAudioTrackIndex(idx: Int) = updateAndRecompute { it.copy(selectedAudioTrackIndex = idx) }
    fun setOriginalAudioVolumePercent(pct: Int) = updateAndRecompute { it.copy(originalAudioVolumePercent = pct.coerceIn(0, 200)) }
    fun setSecondaryAudioVolumePercent(pct: Int) = updateAndRecompute { it.copy(secondaryAudioVolumePercent = pct.coerceIn(0, 200)) }
    fun setSecondaryAudioOffsetMs(offsetMs: Long) = updateAndRecompute { it.copy(secondaryAudioOffsetMs = offsetMs.coerceIn(0L, 600_000L)) }
    fun setLoopSecondaryAudio(loop: Boolean) = updateAndRecompute { it.copy(loopSecondaryAudio = loop) }

    fun setSecondaryAudio(uri: Uri?) {
        val name = uri?.let {
            storage.tryTakePersistableReadPermission(it)
            storage.resolveDisplayName(it)
        }
        updateAndRecompute { it.copy(secondaryAudioUri = uri, secondaryAudioName = name) }
    }

    fun setLevelingMode(mode: AudioLevelingMode) = updateAndRecompute { it.copy(levelingMode = mode) }
    fun setVoiceFocusMode(mode: VoiceFocusMode) = updateAndRecompute { it.copy(voiceFocusMode = mode) }
    fun setNormalizeLufs(enabled: Boolean) = updateAndRecompute { it.copy(normalizeLufs = enabled) }
    fun setDenoiseAudio(enabled: Boolean) = updateAndRecompute { it.copy(denoiseAudio = enabled) }
    fun setRemoveSilence(enabled: Boolean) = updateAndRecompute { it.copy(removeSilence = enabled) }
    fun setPitchSemitones(st: Float) = updateAndRecompute { it.copy(pitchSemitones = st.coerceIn(-12f, 12f)) }
    fun setAudioTempo(tempo: Float) = updateAndRecompute { it.copy(audioTempo = tempo.coerceIn(0.5f, 2.0f)) }
    fun setEqPreset(preset: AudioEqPreset) = updateAndRecompute { it.copy(eqPreset = preset) }

    // ---- Subtitles ----

    fun setSubtitleAction(action: StudioSubtitleAction) = updateAndRecompute { it.copy(subtitleAction = action) }
    fun setSelectedSubtitleTrackIndex(idx: Int) = updateAndRecompute { it.copy(selectedSubtitleTrackIndex = idx) }

    fun setExternalSubtitle(uri: Uri?) {
        val name = uri?.let {
            storage.tryTakePersistableReadPermission(it)
            storage.resolveDisplayName(it)
        }
        updateAndRecompute { cur ->
            cur.copy(
                externalSubtitleUri = uri,
                externalSubtitleName = name,
                subtitleAction = if (uri != null && cur.subtitleAction == StudioSubtitleAction.STRIP) {
                    StudioSubtitleAction.COPY_SOFT
                } else {
                    cur.subtitleAction
                }
            )
        }
    }

    // ---- Tags & Cover Art ----

    fun setTagTitle(v: String) = _state.update { it.copy(tagTitle = v, tagsModified = true) }
    fun setTagArtist(v: String) = _state.update { it.copy(tagArtist = v, tagsModified = true) }
    fun setTagAlbum(v: String) = _state.update { it.copy(tagAlbum = v, tagsModified = true) }
    fun setTagYear(v: String) = _state.update { it.copy(tagYear = v, tagsModified = true) }
    fun setTagGenre(v: String) = _state.update { it.copy(tagGenre = v, tagsModified = true) }
    fun setTagComment(v: String) = _state.update { it.copy(tagComment = v, tagsModified = true) }

    fun setCoverArt(uri: Uri?) {
        val name = uri?.let {
            storage.tryTakePersistableReadPermission(it)
            storage.resolveDisplayName(it)
        }
        _state.update { it.copy(coverArtUri = uri, coverArtName = name) }
    }

    // ---- Photo Slideshow Maker (2-50 photos, xfade) ----

    fun setSlideshowPhotos(uris: List<Uri>) {
        uris.forEach { storage.tryTakePersistableReadPermission(it) }
        updateAndRecompute { it.copy(slideshowPhotoUris = uris.take(50)) }
    }

    fun removeSlideshowPhoto(uri: Uri) {
        updateAndRecompute { it.copy(slideshowPhotoUris = it.slideshowPhotoUris.filterNot { u -> u == uri }) }
    }

    fun setSlideshowSlideDurationMs(ms: Long) = updateAndRecompute { it.copy(slideshowSlideDurationMs = ms.coerceIn(1000L, 10_000L)) }
    fun setSlideshowTransition(t: SlideshowTransition) = updateAndRecompute { it.copy(slideshowTransition = t) }
    fun setSlideshowAspect(preset: AspectRatioPreset) = updateAndRecompute { it.copy(slideshowAspectPreset = preset) }
    fun setSlideshowHeightPx(h: Int) = updateAndRecompute { it.copy(slideshowTargetHeightPx = h) }

    fun setSlideshowAudio(uri: Uri?) {
        val name = uri?.let {
            storage.tryTakePersistableReadPermission(it)
            storage.resolveDisplayName(it)
        }
        updateAndRecompute { it.copy(slideshowAudioUri = uri, slideshowAudioName = name) }
    }

    // ---- Export & Queue Actions ----

    fun exportPrimaryNow() {
        val jobs = buildPrimaryJobs() ?: return
        if (jobs.size == 1) runJobNow(jobs.first()) else runJobsSequentially(jobs)
    }

    fun queuePrimaryJob() {
        val jobs = buildPrimaryJobs() ?: return
        jobs.forEach(onEnqueueBackgroundJob)
        _state.update {
            it.copy(
                statusMessage = if (jobs.size == 1) {
                    UiText.StringResource(R.string.studio_vm_queued_single, jobs.first().summaryTitle)
                } else {
                    UiText.PluralResource(R.plurals.studio_vm_queued_batch, jobs.size, jobs.size)
                },
                errorMessage = null
            )
        }
    }

    /**
     * One job per loaded file (a homogeneous batch shares the same form), each exported in a single
     * pass through [MediaJobRouter]: photos → `StripExif` / `CompressImage`, audio/video → `StudioExport`.
     */
    private fun buildPrimaryJobs(): List<MediaJob>? {
        val cur = _state.value
        val primary = cur.inputUri ?: return null
        val uris = if (cur.isBatch) cur.batchUris else listOf(primary)
        if (cur.isImageSource) {
            return uris.map { buildPhotoJob(it, cur) ?: return null }
        }
        if (cur.compatibilityReport.isExportBlocked) {
            _state.update { it.copy(errorMessage = UiText.StringResource(R.string.studio_vm_err_fix_conflict)) }
            return null
        }
        return uris.map { uri ->
            buildStudioJob(uri, cur, batchItem = cur.isBatch) ?: return null
        }
    }

    private fun buildPhotoJob(uri: Uri, cur: MediaStudioUiState): MediaJob? {
        val meta = cur.metadata
        if (!cur.imageHasChanges) {
            _state.update { it.copy(errorMessage = UiText.StringResource(R.string.studio_vm_err_nothing_changed)) }
            return null
        }
        val sourceFormat = StudioOriginalResolver.imageFormatFromExtension(meta?.containerExtension)
        val formatChanged = cur.imageFormat != null && cur.imageFormat != sourceFormat
        val hasLut = !cur.lutFilePath.isNullOrBlank() && cur.lutIntensity > 0.005f
        val onlyStripExif = cur.imageStripExif && !formatChanged &&
            cur.imageMaxDimensionPx == null && cur.imageQuality == null &&
            cur.rotationDegrees % 360 == 0 && !cur.flipHorizontal && !cur.flipVertical &&
            !cur.imageDropGainmap && !hasLut
        val base = if (cur.isBatch) {
            storage.resolveDisplayName(uri)
        } else {
            cur.displayName.ifBlank { storage.getString(R.string.studio_vm_fallback_photo) }
        }
        if (onlyStripExif) {
            return MediaJob.StripExif(
                inputUri = uri,
                summaryTitle = storage.getString(R.string.studio_vm_summary_strip_exif, base)
            )
        }
        val format = cur.imageFormat ?: sourceFormat ?: ImageOutputFormat.JPEG
        return MediaJob.CompressImage(
            inputUri = uri,
            outputFormat = format,
            maxDimensionPx = cur.imageMaxDimensionPx,
            quality = cur.imageQuality ?: ORIGINAL_IMAGE_QUALITY,
            stripExif = cur.imageStripExif,
            rotationDegrees = cur.rotationDegrees,
            flipHorizontal = cur.flipHorizontal,
            flipVertical = cur.flipVertical,
            dropGainmap = cur.imageDropGainmap,
            lutFilePath = cur.lutFilePath,
            lutIntensity = cur.lutIntensity,
            summaryTitle = storage.getString(
                R.string.studio_vm_summary_photo_export,
                storage.getString(format.labelRes),
                base
            )
        )
    }

    private fun runJobsSequentially(jobs: List<MediaJob>) {
        activeExportJob?.cancel()
        activeExportJob = viewModelScope.launch {
            var lastOutput: Uri? = null
            var failures = 0
            jobs.forEachIndexed { index, job ->
                _state.update {
                    it.copy(
                        isExporting = true,
                        progressPercent = 0,
                        statusMessage = UiText.StringResource(
                            R.string.studio_vm_batch_progress,
                            index + 1,
                            jobs.size,
                            job.summaryTitle
                        ),
                        errorMessage = null
                    )
                }
                engine.execute(job).collect { progress ->
                    when (progress) {
                        is MediaProgress.Running -> _state.update {
                            it.copy(
                                progressPercent = progress.percent.coerceIn(0, 100),
                                statusMessage = UiText.StringResource(
                                    R.string.studio_vm_batch_progress,
                                    index + 1,
                                    jobs.size,
                                    progress.statusMessage.orEmpty()
                                )
                            )
                        }
                        is MediaProgress.Success -> lastOutput = progress.outputUri
                        is MediaProgress.Error -> {
                            failures++
                            _state.update { it.copy(lastFfmpegLog = progress.throwable.message) }
                        }
                        else -> Unit
                    }
                }
            }
            _state.update {
                it.copy(
                    isExporting = false,
                    progressPercent = 100,
                    outputUri = lastOutput,
                    statusMessage = UiText.StringResource(
                        R.string.studio_vm_batch_done,
                        jobs.size - failures,
                        jobs.size
                    ),
                    errorMessage = if (failures > 0) {
                        UiText.PluralResource(R.plurals.studio_vm_batch_failures, failures, failures)
                    } else null
                )
            }
        }
    }

    fun exportAnimatedNow() {
        val cur = _state.value
        val uri = cur.inputUri ?: return
        val firstSeg = cur.keptSegments.firstOrNull()
        val job = MediaJob.AnimatedImageExport(
            inputUri = uri,
            startMs = firstSeg?.startMs ?: cur.selectionStartMs,
            endMs = firstSeg?.endMs ?: cur.selectionEndMs.takeIf { it > 0L },
            format = cur.animatedFormat,
            fps = cur.animatedFps,
            widthPx = cur.animatedWidthPx,
            loop = true,
            summaryTitle = storage.getString(
                R.string.studio_vm_summary_anim,
                storage.getString(cur.animatedFormat.labelRes),
                cur.displayName
            )
        )
        runJobNow(job)
    }

    fun grabFrameAt(timestampMs: Long) {
        val cur = _state.value
        val uri = cur.inputUri ?: return
        val job = MediaJob.FrameGrab(
            inputUri = uri,
            timestampMs = timestampMs.coerceAtLeast(0L),
            format = cur.frameGrabFormat,
            jpegQuality = 95,
            summaryTitle = storage.getString(
                R.string.studio_vm_summary_frame_grab,
                cur.frameGrabFormat.extension.uppercase()
            )
        )
        runJobNow(job)
    }

    fun exportSlideshowNow() {
        val job = buildSlideshowJob() ?: return
        runJobNow(job)
    }

    fun queueSlideshowJob() {
        val job = buildSlideshowJob() ?: return
        onEnqueueBackgroundJob(job)
        _state.update {
            it.copy(
                statusMessage = UiText.StringResource(R.string.studio_vm_queued_named, job.summaryTitle),
                errorMessage = null
            )
        }
    }

    fun runCustomFfmpegNow(argumentsTemplate: String, container: ContainerFormat) {
        val uri = _state.value.inputUri ?: return
        val job = MediaJob.CustomFfmpegCommand(
            inputUris = listOf(uri),
            argumentsTemplate = argumentsTemplate,
            outputExtension = container.extension,
            outputMimeType = container.mimeType,
            summaryTitle = storage.getString(R.string.studio_vm_summary_custom_cmd, container.extension)
        )
        runJobNow(job)
    }

    fun queueCustomFfmpeg(argumentsTemplate: String, container: ContainerFormat) {
        val uri = _state.value.inputUri ?: return
        val job = MediaJob.CustomFfmpegCommand(
            inputUris = listOf(uri),
            argumentsTemplate = argumentsTemplate,
            outputExtension = container.extension,
            outputMimeType = container.mimeType,
            summaryTitle = storage.getString(R.string.studio_vm_summary_custom_cmd, container.extension)
        )
        onEnqueueBackgroundJob(job)
        _state.update {
            it.copy(
                statusMessage = UiText.StringResource(R.string.studio_vm_queued_custom_cmd),
                errorMessage = null
            )
        }
    }

    fun saveCustomFfmpegPreset(name: String, argumentsTemplate: String, container: ContainerFormat) {
        viewModelScope.launch {
            presetRepository.saveCustomFfmpegPreset(
                CustomFfmpegPreset(
                    name = name,
                    argumentsTemplate = argumentsTemplate,
                    outputExtension = container.extension,
                    outputMimeType = container.mimeType,
                    isAudioOnly = container.isAudioOnly
                )
            )
        }
    }

    fun deleteCustomFfmpegPreset(presetId: String) {
        viewModelScope.launch {
            presetRepository.deleteCustomFfmpegPreset(presetId)
        }
    }

    private fun buildSlideshowJob(): MediaJob.PhotoSlideshow? {
        val cur = _state.value
        if (cur.slideshowPhotoUris.size < 2) {
            _state.update { it.copy(errorMessage = UiText.StringResource(R.string.studio_vm_err_slideshow_count)) }
            return null
        }
        return MediaJob.PhotoSlideshow(
            imageUris = cur.slideshowPhotoUris,
            slideDurationMs = cur.slideshowSlideDurationMs,
            aspectRatioPreset = cur.slideshowAspectPreset,
            targetHeightPx = cur.slideshowTargetHeightPx,
            audioTrackUri = cur.slideshowAudioUri,
            loopAudio = true,
            transition = cur.slideshowTransition,
            transitionDurationMs = cur.slideshowTransitionDurationMs,
            summaryTitle = storage.getString(
                R.string.studio_vm_summary_slideshow,
                cur.slideshowPhotoUris.size,
                storage.getString(cur.slideshowTransition.labelRes)
            )
        )
    }

    private fun buildStudioJob(uri: Uri, cur: MediaStudioUiState, batchItem: Boolean): MediaJob.StudioExport? {
        val explicitBps = cur.explicitVideoBitrateMbpsInput.toDoubleOrNull()
            ?.takeIf { it > 0.1 }
            ?.let { (it * 1_000_000.0).toInt() }

        val targetBytes = if (cur.useTargetSizeMode) {
            cur.targetSizeMbInput.toDoubleOrNull()
                ?.takeIf { it > 0.1 }
                ?.let { (it * 1024.0 * 1024.0).toLong() }
        } else {
            null
        }

        val crop = if (cur.cropInsetPercent > 0) {
            val inset = cur.cropInsetPercent / 100f
            NormalizedCrop(
                leftFraction = inset,
                topFraction = inset,
                rightFraction = 1f - inset,
                bottomFraction = 1f - inset
            )
        } else {
            null
        }

        val tags = if (cur.tagsModified) {
            EmbeddedMediaTags(
                title = cur.tagTitle.trim(),
                artist = cur.tagArtist.trim(),
                album = cur.tagAlbum.trim(),
                year = cur.tagYear.trim(),
                genre = cur.tagGenre.trim(),
                comment = cur.tagComment.trim()
            )
        } else {
            null
        }

        return MediaJob.StudioExport(
            inputUri = uri,
            keptSegments = if (batchItem) emptyList() else cur.keptSegments,
            extractAudioOnly = cur.extractAudioOnly,
            coverImageToVideoUri = cur.coverImageToVideoUri,
            container = cur.container,
            videoCodec = cur.videoCodec,
            audioCodec = cur.audioCodec,
            videoCrf = cur.videoCrf,
            explicitVideoQuality = !cur.videoQualityOriginal,
            videoBitrateBps = explicitBps,
            targetFps = cur.targetFps,
            targetHeightPx = cur.targetHeightPx,
            targetAudioBitrateKbps = effectiveAudioBitrateKbps(cur),
            explicitAudioBitrate = !cur.audioBitrateOriginal,
            targetAudioSampleRateHz = cur.targetSampleRateHz,
            targetAudioChannels = cur.targetChannels,
            targetSizeBytes = targetBytes,
            lockResolution = cur.lockResolution,
            strictSizeCap = cur.strictSizeCap,
            hdrToSdrToneMap = cur.hdrToSdrToneMap,
            stabilizeVideo = cur.stabilizeVideo,
            stabilizeShakiness = cur.stabilizeShakiness,
            stabilizeSmoothing = cur.stabilizeSmoothing,
            crop = crop,
            rotationDegrees = cur.rotationDegrees,
            flipHorizontal = cur.flipHorizontal,
            flipVertical = cur.flipVertical,
            aspectRatioPreset = cur.aspectRatioPreset,
            aspectFitMode = cur.aspectFitMode,
            blurPadRadius = cur.blurPadRadius,
            speedFactor = cur.speedFactor,
            smoothMotionInterpolate = cur.smoothMotionInterpolate,
            reverseMode = cur.reverseMode,
            watermarkText = cur.watermarkText.trim(),
            watermarkImageUri = cur.watermarkImageUri,
            watermarkPosition = cur.watermarkPosition,
            watermarkOpacity = cur.watermarkOpacity,
            selectedAudioTrackIndex = cur.selectedAudioTrackIndex,
            originalAudioVolumePercent = cur.originalAudioVolumePercent,
            secondaryAudioUri = cur.secondaryAudioUri,
            secondaryAudioVolumePercent = cur.secondaryAudioVolumePercent,
            secondaryAudioOffsetMs = cur.secondaryAudioOffsetMs,
            loopSecondaryAudio = cur.loopSecondaryAudio,
            levelingModeName = cur.levelingMode.name,
            voiceFocusModeName = cur.voiceFocusMode.name,
            normalizeLufs = cur.normalizeLufs,
            denoiseAudio = cur.denoiseAudio,
            removeSilence = cur.removeSilence,
            fadeInSec = cur.fadeInMs / 1000.0,
            fadeOutSec = cur.fadeOutMs / 1000.0,
            pitchSemitones = cur.pitchSemitones,
            audioTempo = cur.audioTempo,
            eqPreset = cur.eqPreset,
            soundFontPath = settingsPreferences.settingsState.value.midiSoundFontPath,
            subtitleAction = cur.subtitleAction,
            selectedSubtitleTrackIndex = cur.selectedSubtitleTrackIndex,
            externalSubtitleUri = cur.externalSubtitleUri,
            editedTags = tags,
            coverArtImageUri = cur.coverArtUri,
            lutFilePath = cur.lutFilePath,
            lutIntensity = cur.lutIntensity,
            summaryTitle = buildSummaryTitle(cur, if (batchItem) storage.resolveDisplayName(uri) else null)
        )
    }

    /** `Original` bitrate re-uses the probed source bitrate (rounded) whenever a re-encode is forced anyway. */
    private fun effectiveAudioBitrateKbps(cur: MediaStudioUiState): Int {
        if (!cur.audioBitrateOriginal) return cur.audioBitrateKbps
        val sourceKbps = (cur.metadata?.audioStreams?.getOrNull(cur.selectedAudioTrackIndex) ?: cur.metadata?.audioStream)
            ?.bitrateBps?.takeIf { it > 0L }?.let { ((it + 500L) / 1000L).toInt() }
        return sourceKbps?.coerceIn(32, 512) ?: cur.audioBitrateKbps
    }

    private fun buildSummaryTitle(cur: MediaStudioUiState, nameOverride: String? = null): String {
        val base = nameOverride ?: cur.displayName.ifBlank { storage.getString(R.string.studio_vm_fallback_media) }
        return when {
            cur.extractAudioOnly -> storage.getString(
                R.string.studio_vm_summary_extract_audio,
                cur.container.extension,
                base
            )
            cur.levelingMode != AudioLevelingMode.OFF -> "${storage.getString(cur.levelingMode.labelRes)} · $base"
            cur.stabilizeVideo -> storage.getString(R.string.studio_vm_summary_stabilize, base)
            cur.reverseMode != ReverseMode.NONE -> "${storage.getString(cur.reverseMode.labelRes)} · $base"
            else -> storage.getString(R.string.studio_vm_summary_default, cur.container.extension, base)
        }
    }

    private fun runJobNow(job: MediaJob) {
        activeExportJob?.cancel()
        activeExportJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isExporting = true,
                    progressPercent = 0,
                    statusMessage = UiText.StringResource(R.string.studio_vm_starting, job.summaryTitle),
                    outputUri = null,
                    errorMessage = null
                )
            }
            engine.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Queued -> {
                        _state.update {
                            it.copy(
                                isExporting = true,
                                statusMessage = UiText.StringResource(R.string.studio_vm_queued_progress, job.summaryTitle)
                            )
                        }
                    }
                    is MediaProgress.Running -> {
                        _state.update {
                            it.copy(
                                isExporting = true,
                                progressPercent = progress.percent.coerceIn(0, 100),
                                statusMessage = UiText.DynamicString(progress.statusMessage.orEmpty())
                            )
                        }
                    }
                    is MediaProgress.Success -> {
                        _state.update {
                            it.copy(
                                isExporting = false,
                                progressPercent = 100,
                                outputUri = progress.outputUri,
                                statusMessage = if (progress.wasRemuxed) {
                                    UiText.StringResource(R.string.studio_vm_exported_copy)
                                } else {
                                    UiText.StringResource(
                                        R.string.studio_vm_exported_normal,
                                        progress.engineUsed.displayName
                                    )
                                },
                                lastFfmpegLog = storage.getString(
                                    R.string.studio_vm_log_completed,
                                    progress.engineUsed.displayName,
                                    progress.outputUri.toString()
                                )
                            )
                        }
                    }
                    is MediaProgress.Error -> {
                        val friendlyErr = UserFriendlyErrorMapper.map(progress.throwable)
                        _state.update {
                            it.copy(
                                isExporting = false,
                                errorMessage = friendlyErr,
                                statusMessage = null,
                                lastFfmpegLog = progress.throwable.message
                                    ?: storage.getString(R.string.export_card_failed_title)
                            )
                        }
                    }
                }
            }
        }
    }

    private fun updateAndRecompute(transform: (MediaStudioUiState) -> MediaStudioUiState) {
        _state.update { current ->
            val updated = transform(current)
            recomputeDerived(updated)
        }
    }

    private fun recomputeDerived(s: MediaStudioUiState): MediaStudioUiState {
        // Photos have no container/codec conflicts and use the debounced image probe for size.
        if (s.metadata?.isImage == true && s.activePanel != StudioPanel.SLIDESHOW) return s
        val hasVisualFilters = s.targetHeightPx != null ||
            s.targetFps != null ||
            s.hdrToSdrToneMap ||
            s.stabilizeVideo ||
            s.cropInsetPercent > 0 ||
            (s.rotationDegrees % 360 != 0) ||
            s.flipHorizontal ||
            s.flipVertical ||
            s.aspectRatioPreset != AspectRatioPreset.ORIGINAL ||
            abs(s.speedFactor - 1.0f) > 0.001f ||
            s.smoothMotionInterpolate ||
            s.reverseMode != ReverseMode.NONE ||
            s.watermarkText.isNotBlank() ||
            s.watermarkImageUri != null ||
            s.subtitleAction == StudioSubtitleAction.BURN_IN ||
            s.coverImageToVideoUri != null ||
            (!s.lutFilePath.isNullOrBlank() && s.lutIntensity > 0.005f)

        val hasAudioFilters = s.hasAudioFiltersActive()
        val hasComplexFfmpeg = s.hasComplexFfmpegFilters()

        val compat = ContainerCodecCompatibilityGuard.evaluate(
            input = s.toCompatibilityInput(),
            source = s.metadata
        )

        val estimate = if (s.activePanel == StudioPanel.SLIDESHOW && s.slideshowPhotoUris.isNotEmpty()) {
            MediaSizeEstimator.estimateSlideshowBytes(
                imageCount = s.slideshowPhotoUris.size,
                slideDurationMs = s.slideshowSlideDurationMs,
                targetHeightPx = s.slideshowTargetHeightPx,
                hasAudio = s.slideshowAudioUri != null
            )
        } else if (s.metadata != null) {
            val explicitBps = s.explicitVideoBitrateMbpsInput.toDoubleOrNull()
                ?.takeIf { it > 0.1 }
                ?.let { (it * 1_000_000.0).toInt() }
            val targetBytes = if (s.useTargetSizeMode) {
                s.targetSizeMbInput.toDoubleOrNull()
                    ?.takeIf { it > 0.1 }
                    ?.let { (it * 1024.0 * 1024.0).toLong() }
            } else {
                null
            }
            MediaSizeEstimator.estimate(
                MediaSizeEstimateRequest(
                    source = s.metadata,
                    keptSegments = s.keptSegments,
                    extractAudioOnly = s.extractAudioOnly,
                    hasCoverImageToVideo = s.coverImageToVideoUri != null,
                    container = if (s.activePanel == StudioPanel.GIF_FRAME) {
                        if (s.animatedFormat == AnimatedFormat.GIF) ContainerFormat.GIF else ContainerFormat.WEBP
                    } else {
                        s.container
                    },
                    videoCodec = s.videoCodec,
                    audioCodec = s.audioCodec,
                    videoCrf = s.videoCrf,
                    explicitVideoBitrateBps = explicitBps,
                    targetHeightPx = s.targetHeightPx,
                    targetFps = s.targetFps,
                    audioBitrateKbps = s.audioBitrateKbps,
                    speedFactor = s.speedFactor,
                    audioTempo = s.audioTempo,
                    reverseMode = s.reverseMode,
                    targetSizeBytes = targetBytes,
                    lockResolution = s.lockResolution,
                    hasVisualFilters = hasVisualFilters,
                    hasAudioFilters = hasAudioFilters,
                    animatedFps = s.animatedFps,
                    animatedWidthPx = s.animatedWidthPx
                )
            )
        } else {
            s.sizeEstimate
        }

        return s.copy(
            compatibilityReport = compat,
            sizeEstimate = estimate
        )
    }

    override fun onCleared() {
        activeExportJob?.cancel()
        inspectJob?.cancel()
        imageEstimateJob?.cancel()
        lutSwatchJob?.cancel()
        super.onCleared()
    }

    companion object {
        const val MAX_BATCH = 100
        const val ORIGINAL_IMAGE_QUALITY = 95

        fun factory(
            engine: MediaEngine,
            streamInspector: MediaStreamInspector,
            storage: ScopedMediaStorage,
            settingsPreferences: AppSettingsPreferences,
            presetRepository: PresetRepository,
            onEnqueueBackgroundJob: (MediaJob) -> Unit,
            recentMediaProvider: RecentMediaProvider? = null,
            imageSizeProbe: (suspend (Uri, Long?, ImageOutputFormat, Int, Int?) -> EstimatedSizeResult)? = null,
            lutRepository: LutRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MediaStudioViewModel(
                    engine = engine,
                    streamInspector = streamInspector,
                    storage = storage,
                    settingsPreferences = settingsPreferences,
                    presetRepository = presetRepository,
                    onEnqueueBackgroundJob = onEnqueueBackgroundJob,
                    recentMediaProvider = recentMediaProvider,
                    imageSizeProbe = imageSizeProbe,
                    lutRepository = lutRepository
                ) as T
            }
        }
    }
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
        reverseMode != ReverseMode.NONE

internal fun MediaStudioUiState.hasComplexFfmpegFilters(): Boolean =
    hdrToSdrToneMap ||
        stabilizeVideo ||
        (aspectRatioPreset != AspectRatioPreset.ORIGINAL && aspectFitMode == AspectFitMode.BLUR_PAD) ||
        smoothMotionInterpolate ||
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

/** Compatibility-guard input for the current form state (also used for inline dropdown flags). */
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