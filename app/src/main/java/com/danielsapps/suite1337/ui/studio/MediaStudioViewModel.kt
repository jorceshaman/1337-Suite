package com.danielsapps.suite1337.ui.studio

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AnimatedFormat
import com.danielsapps.suite1337.core.media.AspectFitMode
import com.danielsapps.suite1337.core.media.AspectRatioPreset
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.CompatibilityQuickFix
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.EstimatedSizeResult
import com.danielsapps.suite1337.core.media.FrameImageFormat
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.MediaStreamInspector
import com.danielsapps.suite1337.core.media.RecentMediaProvider
import com.danielsapps.suite1337.core.media.ReverseMode
import com.danielsapps.suite1337.core.media.SidecarSubtitleFinder
import com.danielsapps.suite1337.core.media.SlideshowTransition
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.TimeRangeMs
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.WatermarkPosition
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.StudioRemoteStagingHelper
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.photo.UniversalPhotoStreamResolver
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.presets.CustomFfmpegPreset
import com.danielsapps.suite1337.data.presets.PresetRepository
import com.danielsapps.suite1337.ui.components.ORIGINAL_SWATCH_KEY
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropState
import com.danielsapps.suite1337.ui.settings.labelRes
import java.io.File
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

class MediaStudioViewModel(
    private val engine: MediaEngine,
    private val streamInspector: MediaStreamInspector,
    private val storage: ScopedMediaStorage,
    private val settingsPreferences: AppSettingsPreferences,
    private val presetRepository: PresetRepository,
    private val onEnqueueBackgroundJob: (MediaJob) -> Unit,
    private val recentMediaProvider: RecentMediaProvider? = null,
    private val imageSizeProbe: (suspend (Uri, Long?, ImageOutputFormat, Int, Int?) -> EstimatedSizeResult)? = null,
    private val lutRepository: LutRepository? = null,
    private val mountRegistry: MountRegistry? = null,
    private val remoteStorageCoordinator: RemoteStorageCoordinator? = null
) : ViewModel() {

    private val _state = MutableStateFlow(
        MediaStudioUiState(strictSizeCap = settingsPreferences.settingsState.value.strictSizeCapDefault)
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
            val nextContainer = if (nextExtract && !current.container.isAudioOnly) ContainerFormat.M4A else current.container
            val nextSlideshowUris = if (initialPanel == StudioPanel.SLIDESHOW && initialBatchUris.isNotEmpty()) {
                initialBatchUris.take(50)
            } else current.slideshowPhotoUris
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
        if (targetUri != null && _state.value.inputUri != targetUri && _state.value.remoteOrigin?.originalUri != targetUri) {
            selectInputUri(targetUri, keepBatch = initialBatchUris.size > 1 && initialUri == null)
        }
    }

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

    fun consumeScrollTarget() { _state.update { it.copy(scrollTarget = null) } }
    fun setActivePanel(panel: StudioPanel) { updateAndRecompute { it.copy(activePanel = panel) } }

    fun setSaveExportToRemoteSourceFolder(enabled: Boolean) {
        _state.update { it.copy(saveExportToRemoteSourceFolder = enabled) }
    }

    fun selectInputUri(uri: Uri, keepBatch: Boolean = false) {
        if (UniversalPhotoStreamResolver.isRemoteExplorerUri(uri.toString())) {
            inspectJob?.cancel()
            imageEstimateJob?.cancel()
            val fallbackName = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "remote_media" } ?: "remote_media"
            _state.update {
                it.copy(
                    inputUri = uri,
                    displayName = fallbackName,
                    isInspecting = false,
                    isStagingRemoteSource = true,
                    remoteStageProgressPercent = 0,
                    remoteStageBytesCopied = 0L,
                    remoteStageTotalBytes = 0L,
                    remoteOrigin = null,
                    saveExportToRemoteSourceFolder = false,
                    metadata = null,
                    outputUri = null,
                    errorMessage = null,
                    statusMessage = null
                )
            }
            inspectJob = viewModelScope.launch {
                val staged = runCatching {
                    StudioRemoteStagingHelper.stageRemoteUriToIncomingShare(
                        uri = uri,
                        storage = storage,
                        mountRegistry = mountRegistry,
                        remoteStorageCoordinator = remoteStorageCoordinator,
                        onProgress = { copied, total, pct ->
                            _state.update { cur ->
                                cur.copy(
                                    remoteStageBytesCopied = copied,
                                    remoteStageTotalBytes = total,
                                    remoteStageProgressPercent = pct
                                )
                            }
                        }
                    )
                }.getOrElse { err ->
                    _state.update {
                        it.copy(
                            isStagingRemoteSource = false,
                            errorMessage = UserFriendlyErrorMapper.map(err)
                        )
                    }
                    return@launch
                }
                val (stagedFile, origin) = staged
                _state.update {
                    it.copy(
                        isStagingRemoteSource = false,
                        remoteStageProgressPercent = 100,
                        remoteOrigin = origin,
                        saveExportToRemoteSourceFolder = false
                    )
                }
                selectInputUri(Uri.fromFile(stagedFile), keepBatch = keepBatch)
            }
            return
        }
        storage.tryTakePersistableReadPermission(uri)
        val fallbackName = storage.resolveDisplayName(uri)
        inspectJob?.cancel()
        imageEstimateJob?.cancel()
        val keepOrigin = _state.value.remoteOrigin.takeIf { it != null && uri.scheme == "file" && !_state.value.isStagingRemoteSource }
        updateAndRecompute {
            it.copy(
                inputUri = uri, displayName = keepOrigin?.remoteFileName ?: fallbackName, isInspecting = true,
                isStagingRemoteSource = false, remoteOrigin = keepOrigin,
                metadata = null,
                waveformPeaks = emptyList(), isLoadingWaveform = true, keptSegments = emptyList(),
                cutUndoStack = emptyList(), selectionStartMs = 0L, selectionEndMs = 0L,
                outputUri = null, errorMessage = null, statusMessage = null,
                batchUris = if (keepBatch) it.batchUris else emptyList(),
                sidecarSubtitleUris = emptyList(), sidecarSubtitleNames = emptyList(),
                containerOriginal = true, videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.MATCH_SOURCE, videoQualityOriginal = true,
                audioBitrateOriginal = true, targetSampleRateHz = null, targetChannels = null,
                targetHeightPx = null, targetFps = null, aspectRatioPreset = AspectRatioPreset.ORIGINAL,
                cropInsetPercent = 0, speedFactor = 1.0f, reverseMode = ReverseMode.NONE,
                hdrToSdrToneMap = false, stabilizeVideo = false, subtitleAction = StudioSubtitleAction.COPY_SOFT,
                imageFormat = null, imageMaxDimensionPx = null, imageQuality = null,
                imageStripExif = false, imageDropGainmap = false,
                photoCropState = QuickPhotoCropState(), photoBrightness = 0f,
                photoContrast = 0f, photoSaturation = 0f, photoWarmth = 0f,
                rotationDegrees = 0, flipHorizontal = false, flipVertical = false,
                lutFilePath = null, lutIntensity = 1.0f
            )
        }
        loadLutsAndSwatches()

        inspectJob = viewModelScope.launch {
            val sfPath = settingsPreferences.settingsState.value.midiSoundFontPath
            val meta = runCatching { streamInspector.inspectStreams(uri, soundFontPath = sfPath) }.getOrNull()
            val sidecars = if (meta != null && meta.hasVideo) findSidecarSubtitles(uri) else emptyList()
            updateAndRecompute { cur ->
                val isAudioOnly = meta?.isAudioOnly == true
                val sourceContainer = StudioOriginalResolver.containerFromExtension(meta?.containerExtension)
                val defaultContainer = when {
                    cur.extractAudioOnly || isAudioOnly -> when {
                        cur.extractAudioOnly && !isAudioOnly -> if (cur.container.isAudioOnly) cur.container else ContainerFormat.M4A
                        sourceContainer?.isAudioOnly == true -> sourceContainer
                        cur.container.isAudioOnly -> cur.container
                        else -> ContainerFormat.M4A
                    }
                    sourceContainer != null && !sourceContainer.isAudioOnly -> sourceContainer
                    else -> ContainerFormat.MP4
                }
                val defaultAudioCodec = if (meta?.isTrackerOrMidi == true && cur.audioCodec == AudioCodecOption.MATCH_SOURCE) {
                    settingsPreferences.settingsState.value.defaultAudioCodec
                        .takeIf { it != AudioCodecOption.MATCH_SOURCE } ?: AudioCodecOption.AAC
                } else cur.audioCodec
                val defaultPanel = when {
                    cur.activePanel != StudioPanel.OVERVIEW -> cur.activePanel
                    isAudioOnly -> StudioPanel.TIMELINE
                    else -> StudioPanel.OVERVIEW
                }
                val tags = meta?.tags
                cur.copy(
                    displayName = meta?.fileName ?: cur.displayName, metadata = meta, isInspecting = false,
                    activePanel = defaultPanel, container = defaultContainer, containerOriginal = true,
                    audioCodec = defaultAudioCodec,
                    sidecarSubtitleUris = sidecars.map { Uri.fromFile(it) },
                    sidecarSubtitleNames = sidecars.map { it.name },
                    selectionStartMs = 0L, selectionEndMs = meta?.durationMs ?: 0L,
                    keptSegments = emptyList(), cutUndoStack = emptyList(),
                    tagTitle = tags?.title.orEmpty(), tagArtist = tags?.artist.orEmpty(),
                    tagAlbum = tags?.album.orEmpty(), tagYear = tags?.year.orEmpty(),
                    tagGenre = tags?.genre.orEmpty(), tagComment = tags?.comment.orEmpty(),
                    tagsModified = false
                )
            }
            if (meta?.isImage == true) {
                _state.update { it.copy(isLoadingWaveform = false) }
                scheduleImageEstimate()
                return@launch
            }
            val peaks = runCatching {
                streamInspector.extractWaveformPeaks(uri = uri, metadata = meta, barCount = 120, soundFontPath = sfPath)
            }.getOrDefault(emptyList())
            _state.update { it.copy(waveformPeaks = peaks, isLoadingWaveform = false) }
        }
    }

    private suspend fun findSidecarSubtitles(uri: Uri): List<File> = withContext(Dispatchers.IO) {
        val file = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) File(uri.path!!) else storage.resolveLocalFileOrNull(uri)
        SidecarSubtitleFinder.find(file)
    }

    // ---- Timeline & Cuts ----
    fun setMarkerA(ms: Long) {
        val dur = _state.value.durationMs.coerceAtLeast(1L)
        val clamped = ms.coerceIn(0L, dur)
        _state.update { it.copy(selectionStartMs = clamped, selectionEndMs = it.selectionEndMs.coerceAtLeast((clamped + 100L).coerceAtMost(dur))) }
    }
    fun setMarkerB(ms: Long) {
        val dur = _state.value.durationMs.coerceAtLeast(1L)
        val clamped = ms.coerceIn(0L, dur)
        _state.update { it.copy(selectionStartMs = it.selectionStartMs.coerceAtMost((clamped - 100L).coerceAtLeast(0L)), selectionEndMs = clamped) }
    }
    fun nudgeMarkerA(deltaMs: Long) = setMarkerA(_state.value.selectionStartMs + deltaMs)
    fun nudgeMarkerB(deltaMs: Long) = setMarkerB(_state.value.selectionEndMs + deltaMs)

    fun keepOnlySelection() {
        val cur = _state.value
        val dur = cur.durationMs.coerceAtLeast(1L)
        val start = cur.selectionStartMs.coerceIn(0L, dur)
        val end = cur.selectionEndMs.coerceIn(start, dur)
        if (end - start < 100L) return
        updateAndRecompute { it.copy(cutUndoStack = it.cutUndoStack + listOf(it.keptSegments), keptSegments = listOf(TimeRangeMs(start, end))) }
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
                    cutStart <= seg.startMs && cutEnd >= seg.endMs -> Unit
                    cutStart > seg.startMs && cutEnd < seg.endMs -> {
                        if (cutStart - seg.startMs >= 100L) add(TimeRangeMs(seg.startMs, cutStart))
                        if (seg.endMs - cutEnd >= 100L) add(TimeRangeMs(cutEnd, seg.endMs))
                    }
                    cutStart <= seg.startMs -> if (seg.endMs - cutEnd >= 100L) add(TimeRangeMs(cutEnd, seg.endMs))
                    else -> if (cutStart - seg.startMs >= 100L) add(TimeRangeMs(seg.startMs, cutStart))
                }
            }
        }
        if (updated.isEmpty()) {
            _state.update { it.copy(errorMessage = UiText.StringResource(R.string.studio_vm_err_empty_timeline)) }
            return
        }
        updateAndRecompute { it.copy(cutUndoStack = it.cutUndoStack + listOf(it.keptSegments), keptSegments = updated, errorMessage = null) }
    }

    fun undoLastCut() = updateAndRecompute { cur ->
        val prev = cur.cutUndoStack.lastOrNull() ?: return@updateAndRecompute cur
        cur.copy(keptSegments = prev, cutUndoStack = cur.cutUndoStack.dropLast(1))
    }

    fun resetCuts() = updateAndRecompute { cur ->
        cur.copy(keptSegments = emptyList(), cutUndoStack = emptyList(), selectionStartMs = 0L, selectionEndMs = cur.durationMs)
    }

    fun setFadeInMs(ms: Long) = updateAndRecompute { it.copy(fadeInMs = ms.coerceIn(0L, 5000L)) }
    fun setFadeOutMs(ms: Long) = updateAndRecompute { it.copy(fadeOutMs = ms.coerceIn(0L, 5000L)) }

    // ---- Stream Mode & Compatibility Quick Fixes ----
    fun setExtractAudioOnly(extract: Boolean) = updateAndRecompute { cur ->
        val next = if (extract) (if (cur.container.isAudioOnly) cur.container else ContainerFormat.M4A)
        else (if (cur.container.isAudioOnly) ContainerFormat.MP4 else cur.container)
        cur.copy(extractAudioOnly = extract, container = next)
    }

    fun setCoverImageToVideo(uri: Uri?) {
        val name = uri?.let { storage.tryTakePersistableReadPermission(it); storage.resolveDisplayName(it) }
        updateAndRecompute { cur ->
            val nextContainer = if (uri != null && cur.container.isAudioOnly) ContainerFormat.MP4
            else if (uri == null && cur.isAudioOnlySource && !cur.container.isAudioOnly) ContainerFormat.M4A else cur.container
            val nextVideo = if (uri != null && cur.videoCodec == VideoCodecOption.MATCH_SOURCE) VideoCodecOption.H264 else cur.videoCodec
            cur.copy(coverImageToVideoUri = uri, coverImageDisplayName = name, container = nextContainer, videoCodec = nextVideo)
        }
    }

    fun applyQuickFix(fix: CompatibilityQuickFix) = updateAndRecompute { cur ->
        when (fix) {
            is CompatibilityQuickFix.SwitchContainer -> cur.copy(
                container = fix.container, containerOriginal = false,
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

    // ---- Container, Codecs & Quality ----
    fun setContainer(container: ContainerFormat) = updateAndRecompute { cur ->
        cur.copy(container = container, containerOriginal = false, extractAudioOnly = if (container.isAudioOnly) true else cur.extractAudioOnly)
    }
    fun setContainerOriginal() = updateAndRecompute { cur ->
        val src = StudioOriginalResolver.containerFromExtension(cur.metadata?.containerExtension)
        cur.copy(container = src?.takeIf { !it.isAudioOnly || cur.extractAudioOnly || cur.isAudioOnlySource } ?: cur.container, containerOriginal = true)
    }
    fun setVideoCodec(codec: VideoCodecOption) = updateAndRecompute { it.copy(videoCodec = codec) }
    fun setAudioCodec(codec: AudioCodecOption) = updateAndRecompute { it.copy(audioCodec = codec) }
    fun setVideoCrf(crf: Int) = updateAndRecompute { it.copy(videoCrf = crf.coerceIn(14, 36), videoQualityOriginal = false) }
    fun setVideoQualityOriginal() = updateAndRecompute { it.copy(videoQualityOriginal = true) }
    fun setExplicitVideoBitrateMbps(raw: String) = updateAndRecompute { it.copy(explicitVideoBitrateMbpsInput = raw) }
    fun setTargetHeightPx(height: Int?) = updateAndRecompute { it.copy(targetHeightPx = height) }
    fun setTargetFps(fps: Int?) = updateAndRecompute { it.copy(targetFps = fps) }
    fun setAudioBitrateKbps(kbps: Int) = updateAndRecompute { it.copy(audioBitrateKbps = kbps, audioBitrateOriginal = false) }
    fun setAudioBitrateOriginal() = updateAndRecompute { it.copy(audioBitrateOriginal = true) }
    fun setTargetSampleRateHz(hz: Int?) = updateAndRecompute { it.copy(targetSampleRateHz = hz) }
    fun setTargetChannels(channels: Int?) = updateAndRecompute { it.copy(targetChannels = channels) }

    // ---- Basic & Advanced Photo ----
    fun setImageFormat(format: ImageOutputFormat?) { updateAndRecompute { it.copy(imageFormat = format) }; scheduleImageEstimate() }
    fun setImageMaxDimensionPx(px: Int?) { updateAndRecompute { it.copy(imageMaxDimensionPx = px) }; scheduleImageEstimate() }
    fun setImageQuality(quality: Int?) { updateAndRecompute { it.copy(imageQuality = quality) }; scheduleImageEstimate() }
    fun setImageStripExif(strip: Boolean) = updateAndRecompute { it.copy(imageStripExif = strip) }
    fun setImageDropGainmap(drop: Boolean) = updateAndRecompute { it.copy(imageDropGainmap = drop) }
    fun setPhotoCropState(cropState: QuickPhotoCropState) = updateAndRecompute { it.copy(photoCropState = cropState) }
    fun resetPhotoCropState() = updateAndRecompute { it.copy(photoCropState = QuickPhotoCropState()) }
    fun setPhotoBrightness(value: Float) = updateAndRecompute { it.copy(photoBrightness = value.coerceIn(-100f, 100f)) }
    fun setPhotoContrast(value: Float) = updateAndRecompute { it.copy(photoContrast = value.coerceIn(-100f, 100f)) }
    fun setPhotoSaturation(value: Float) = updateAndRecompute { it.copy(photoSaturation = value.coerceIn(-100f, 100f)) }
    fun setPhotoWarmth(value: Float) = updateAndRecompute { it.copy(photoWarmth = value.coerceIn(-100f, 100f)) }
    fun resetPhotoLightAndColor() = updateAndRecompute { it.copy(photoBrightness = 0f, photoContrast = 0f, photoSaturation = 0f, photoWarmth = 0f) }

    // ---- LUTs & Histogram ----
    fun toggleHistogram() { _state.update { it.copy(showHistogram = !it.showHistogram) } }
    fun toggleClippingZebra() { _state.update { it.copy(showClippingZebra = !it.showClippingZebra) } }
    fun setLut(filePath: String?) = updateAndRecompute { it.copy(lutFilePath = filePath) }
    fun setLutIntensity(intensity: Float) = updateAndRecompute { it.copy(lutIntensity = intensity.coerceIn(0f, 1f)) }

    fun loadLutsAndSwatches() {
        val repo = lutRepository ?: return
        lutSwatchJob?.cancel()
        lutSwatchJob = viewModelScope.launch {
            val luts = runCatching { repo.ensureStarterLutsAndList() }.getOrDefault(emptyList())
            val swatches = LinkedHashMap<String, Bitmap>(luts.size + 1)
            runCatching {
                swatches[ORIGINAL_SWATCH_KEY] = repo.renderSwatchPreview(null, null, swatchSizePx = 80)
                luts.forEach { entry -> swatches[entry.filePath] = repo.renderSwatchPreview(null, entry.filePath, swatchSizePx = 80) }
            }
            _state.update { it.copy(availableLuts = luts, lutSwatches = swatches) }
        }
    }

    fun importLut(uri: Uri) {
        val repo = lutRepository ?: return
        viewModelScope.launch {
            repo.importLut(uri).onSuccess { entry ->
                setLut(entry.filePath); loadLutsAndSwatches()
                _state.update { it.copy(statusMessage = UiText.StringResource(R.string.lut_import_success, entry.displayName), errorMessage = null) }
            }.onFailure { err -> _state.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) } }
        }
    }

    fun deleteLut(entry: LutEntryInfo) {
        val repo = lutRepository ?: return
        viewModelScope.launch {
            if (repo.deleteLut(entry.filePath)) {
                if (_state.value.lutFilePath == entry.filePath) setLut(null)
                loadLutsAndSwatches()
            }
        }
    }

    private fun scheduleImageEstimate() {
        val probe = imageSizeProbe ?: return
        imageEstimateJob?.cancel()
        imageEstimateJob = viewModelScope.launch {
            delay(150L)
            val cur = _state.value
            val uri = cur.inputUri ?: return@launch
            val meta = cur.metadata ?: return@launch
            if (!meta.isImage) return@launch
            val format = cur.imageFormat ?: StudioOriginalResolver.imageFormatFromExtension(meta.containerExtension) ?: ImageOutputFormat.JPEG
            val estimate = runCatching { probe(uri, meta.fileSizeBytes, format, cur.imageQuality ?: ORIGINAL_IMAGE_QUALITY, cur.imageMaxDimensionPx) }.getOrNull() ?: return@launch
            _state.update { it.copy(sizeEstimate = estimate) }
        }
    }

    // ---- Video, Audio, Subtitles, Tags, Slideshow ----
    fun setUseTargetSizeMode(enabled: Boolean) = updateAndRecompute { it.copy(useTargetSizeMode = enabled) }
    fun setTargetSizeMbInput(raw: String) = updateAndRecompute { it.copy(targetSizeMbInput = raw) }
    fun setStrictSizeCap(strict: Boolean) = updateAndRecompute { it.copy(strictSizeCap = strict) }
    fun setLockResolution(lock: Boolean) = updateAndRecompute { it.copy(lockResolution = lock) }
    fun setHdrToSdrToneMap(enabled: Boolean) = updateAndRecompute { it.copy(hdrToSdrToneMap = enabled) }
    fun setStabilizeVideo(enabled: Boolean) = updateAndRecompute { it.copy(stabilizeVideo = enabled) }
    fun setStabilizeSmoothing(valSmooth: Int) = updateAndRecompute { it.copy(stabilizeSmoothing = valSmooth.coerceIn(5, 30)) }
    fun setAspectRatioPreset(preset: AspectRatioPreset) = updateAndRecompute { it.copy(aspectRatioPreset = preset) }
    fun setAspectFitMode(mode: AspectFitMode) = updateAndRecompute { it.copy(aspectFitMode = mode) }
    fun setBlurPadRadius(radius: Int) = updateAndRecompute { it.copy(blurPadRadius = radius.coerceIn(8, 48)) }
    fun rotateClockwise90() = updateAndRecompute { it.copy(rotationDegrees = (it.rotationDegrees + 90) % 360) }
    fun setRotationDegrees(degrees: Int) = updateAndRecompute { it.copy(rotationDegrees = ((degrees % 360) + 360) % 360) }
    fun setFlipMode(horizontal: Boolean, vertical: Boolean) = updateAndRecompute { it.copy(flipHorizontal = horizontal, flipVertical = vertical) }
    fun selectSidecarSubtitle(uri: Uri) = setExternalSubtitle(uri)
    fun setFlipHorizontal(flip: Boolean) = updateAndRecompute { it.copy(flipHorizontal = flip) }
    fun setFlipVertical(flip: Boolean) = updateAndRecompute { it.copy(flipVertical = flip) }
    fun setCropInsetPercent(pct: Int) = updateAndRecompute { it.copy(cropInsetPercent = pct.coerceIn(0, 35)) }
    fun setSpeedFactor(speed: Float) = updateAndRecompute { it.copy(speedFactor = speed.coerceIn(0.25f, 4.0f)) }
    fun setSmoothMotionInterpolate(enabled: Boolean) = updateAndRecompute { it.copy(smoothMotionInterpolate = enabled) }
    fun setVoiceoverTrack(
        uri: Uri?,
        displayName: String?,
        offsetMs: Long,
        autoDuck: Boolean,
        useGtcrn: Boolean,
        normalizeLufs: Boolean
    ) = updateAndRecompute {
        it.copy(
            voiceoverAudioUri = uri,
            voiceoverDisplayName = displayName,
            voiceoverOffsetMs = offsetMs.coerceAtLeast(0L),
            voiceoverAutoDuckBackground = autoDuck,
            voiceoverUseGtcrnDenoise = useGtcrn,
            voiceoverNormalizeLufs = normalizeLufs
        )
    }
    fun clearVoiceoverTrack() = updateAndRecompute {
        it.copy(voiceoverAudioUri = null, voiceoverDisplayName = null, voiceoverOffsetMs = 0L)
    }
    fun setChromaKeyEnabled(enabled: Boolean) = updateAndRecompute { it.copy(chromaKeyEnabled = enabled) }
    fun setChromaKeyColorHex(hex: String) = updateAndRecompute { it.copy(chromaKeyHexColor = hex.trimStart('#').uppercase().take(6).ifBlank { "00FF00" }) }
    fun setChromaKeySimilarity(value: Float) = updateAndRecompute { it.copy(chromaKeySimilarity = value.coerceIn(0.02f, 0.7f)) }
    fun setChromaKeyBlend(value: Float) = updateAndRecompute { it.copy(chromaKeyBlend = value.coerceIn(0.0f, 0.5f)) }
    fun setChromaKeyDespillType(type: String) = updateAndRecompute { it.copy(chromaKeyDespillType = if (type == "blue") "blue" else "green") }
    fun setTimelapseDeflicker(enabled: Boolean) = updateAndRecompute { it.copy(timelapseDeflicker = enabled) }
    fun applyAutoTrimHighlights(segments: List<TimeRangeMs>) = updateAndRecompute { cur ->
        if (segments.isEmpty()) cur
        else cur.copy(
            cutUndoStack = cur.cutUndoStack + listOf(cur.keptSegments),
            keptSegments = segments.sortedBy { it.startMs },
            statusMessage = UiText.StringResource(R.string.studio_highlights_applied_fmt, segments.size)
        )
    }
    fun setReverseMode(mode: ReverseMode) = updateAndRecompute { it.copy(reverseMode = mode) }
    fun setWatermarkText(text: String) = updateAndRecompute { it.copy(watermarkText = text) }
    fun setWatermarkPosition(pos: WatermarkPosition) = updateAndRecompute { it.copy(watermarkPosition = pos) }
    fun setWatermarkOpacity(op: Float) = updateAndRecompute { it.copy(watermarkOpacity = op.coerceIn(0.15f, 1f)) }
    fun setWatermarkImage(uri: Uri?) {
        val name = uri?.let { storage.tryTakePersistableReadPermission(it); storage.resolveDisplayName(it) }
        updateAndRecompute { it.copy(watermarkImageUri = uri, watermarkImageName = name) }
    }
    fun setAnimatedFormat(format: AnimatedFormat) = updateAndRecompute { it.copy(animatedFormat = format) }
    fun setAnimatedFps(fps: Int) = updateAndRecompute { it.copy(animatedFps = fps.coerceIn(5, 30)) }
    fun setAnimatedWidthPx(width: Int) = updateAndRecompute { it.copy(animatedWidthPx = width.coerceIn(240, 1080)) }
    fun setFrameGrabFormat(format: FrameImageFormat) = _state.update { it.copy(frameGrabFormat = format) }
    fun setSelectedAudioTrackIndex(idx: Int) = updateAndRecompute { it.copy(selectedAudioTrackIndex = idx) }
    fun setOriginalAudioVolumePercent(pct: Int) = updateAndRecompute { it.copy(originalAudioVolumePercent = pct.coerceIn(0, 200)) }
    fun toggleMuteVideoAudio() = updateAndRecompute {
        it.copy(originalAudioVolumePercent = if (it.originalAudioVolumePercent > 0) 0 else 100)
    }
    fun setSecondaryAudioVolumePercent(pct: Int) = updateAndRecompute { it.copy(secondaryAudioVolumePercent = pct.coerceIn(0, 200)) }
    fun setSecondaryAudioOffsetMs(offsetMs: Long) = updateAndRecompute { it.copy(secondaryAudioOffsetMs = offsetMs.coerceIn(0L, 600_000L)) }
    fun setLoopSecondaryAudio(loop: Boolean) = updateAndRecompute { it.copy(loopSecondaryAudio = loop) }
    fun setSecondaryAudio(uri: Uri?) {
        val name = uri?.let { storage.tryTakePersistableReadPermission(it); storage.resolveDisplayName(it) }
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
    fun setSubtitleAction(action: StudioSubtitleAction) = updateAndRecompute { it.copy(subtitleAction = action) }
    fun setSelectedSubtitleTrackIndex(idx: Int) = updateAndRecompute { it.copy(selectedSubtitleTrackIndex = idx) }
    fun setExternalSubtitle(uri: Uri?) {
        val name = uri?.let { storage.tryTakePersistableReadPermission(it); storage.resolveDisplayName(it) }
        updateAndRecompute { cur ->
            cur.copy(
                externalSubtitleUri = uri, externalSubtitleName = name,
                subtitleAction = if (uri != null && cur.subtitleAction == StudioSubtitleAction.STRIP) StudioSubtitleAction.COPY_SOFT else cur.subtitleAction
            )
        }
    }
    fun setTagTitle(v: String) = _state.update { it.copy(tagTitle = v, tagsModified = true) }
    fun setTagArtist(v: String) = _state.update { it.copy(tagArtist = v, tagsModified = true) }
    fun setTagAlbum(v: String) = _state.update { it.copy(tagAlbum = v, tagsModified = true) }
    fun setTagYear(v: String) = _state.update { it.copy(tagYear = v, tagsModified = true) }
    fun setTagGenre(v: String) = _state.update { it.copy(tagGenre = v, tagsModified = true) }
    fun setTagComment(v: String) = _state.update { it.copy(tagComment = v, tagsModified = true) }
    fun setCoverArt(uri: Uri?) {
        val name = uri?.let { storage.tryTakePersistableReadPermission(it); storage.resolveDisplayName(it) }
        _state.update { it.copy(coverArtUri = uri, coverArtName = name) }
    }
    fun setSlideshowPhotos(uris: List<Uri>) { uris.forEach { storage.tryTakePersistableReadPermission(it) }; updateAndRecompute { it.copy(slideshowPhotoUris = uris.take(50)) } }
    fun removeSlideshowPhoto(uri: Uri) = updateAndRecompute { it.copy(slideshowPhotoUris = it.slideshowPhotoUris.filterNot { u -> u == uri }) }
    fun setSlideshowSlideDurationMs(ms: Long) = updateAndRecompute { it.copy(slideshowSlideDurationMs = ms.coerceIn(1000L, 10_000L)) }
    fun setSlideshowTransition(t: SlideshowTransition) = updateAndRecompute { it.copy(slideshowTransition = t) }
    fun setSlideshowAspect(preset: AspectRatioPreset) = updateAndRecompute { it.copy(slideshowAspectPreset = preset) }
    fun setSlideshowHeightPx(h: Int) = updateAndRecompute { it.copy(slideshowTargetHeightPx = h) }
    fun setSlideshowAudio(uri: Uri?) {
        val name = uri?.let { storage.tryTakePersistableReadPermission(it); storage.resolveDisplayName(it) }
        updateAndRecompute { it.copy(slideshowAudioUri = uri, slideshowAudioName = name) }
    }

    // ---- Export & Queue ----
    fun exportPrimaryNow() {
        val jobs = MediaStudioJobBuilder.buildPrimaryJobs(_state.value, storage, settingsPreferences) { err ->
            _state.update { it.copy(errorMessage = err) }
        } ?: return
        if (jobs.size == 1) runJobNow(jobs.first()) else runJobsSequentially(jobs)
    }

    fun queuePrimaryJob() {
        val jobs = MediaStudioJobBuilder.buildPrimaryJobs(_state.value, storage, settingsPreferences) { err ->
            _state.update { it.copy(errorMessage = err) }
        } ?: return
        jobs.forEach(onEnqueueBackgroundJob)
        _state.update {
            it.copy(
                statusMessage = if (jobs.size == 1) UiText.StringResource(R.string.studio_vm_queued_single, jobs.first().summaryTitle)
                else UiText.PluralResource(R.plurals.studio_vm_queued_batch, jobs.size, jobs.size),
                errorMessage = null
            )
        }
    }

    fun exportAnimatedNow() {
        val cur = _state.value
        val uri = cur.inputUri ?: return
        val firstSeg = cur.keptSegments.firstOrNull()
        runJobNow(
            MediaJob.AnimatedImageExport(
                inputUri = uri, startMs = firstSeg?.startMs ?: cur.selectionStartMs,
                endMs = firstSeg?.endMs ?: cur.selectionEndMs.takeIf { it > 0L },
                format = cur.animatedFormat, fps = cur.animatedFps, widthPx = cur.animatedWidthPx, loop = true,
                summaryTitle = storage.getString(R.string.studio_vm_summary_anim, storage.getString(cur.animatedFormat.labelRes), cur.displayName)
            )
        )
    }

    fun grabFrameAt(timestampMs: Long) {
        val cur = _state.value
        val uri = cur.inputUri ?: return
        runJobNow(
            MediaJob.FrameGrab(
                inputUri = uri, timestampMs = timestampMs.coerceAtLeast(0L), format = cur.frameGrabFormat, jpegQuality = 95,
                summaryTitle = storage.getString(R.string.studio_vm_summary_frame_grab, cur.frameGrabFormat.extension.uppercase())
            )
        )
    }

    fun exportSlideshowNow() {
        val job = MediaStudioJobBuilder.buildSlideshowJob(_state.value, storage) { err -> _state.update { it.copy(errorMessage = err) } } ?: return
        runJobNow(job)
    }

    fun queueSlideshowJob() {
        val job = MediaStudioJobBuilder.buildSlideshowJob(_state.value, storage) { err -> _state.update { it.copy(errorMessage = err) } } ?: return
        onEnqueueBackgroundJob(job)
        _state.update { it.copy(statusMessage = UiText.StringResource(R.string.studio_vm_queued_named, job.summaryTitle), errorMessage = null) }
    }

    fun runCustomFfmpegNow(argumentsTemplate: String, container: ContainerFormat) {
        val uri = _state.value.inputUri ?: return
        runJobNow(MediaJob.CustomFfmpegCommand(listOf(uri), argumentsTemplate, container.extension, container.mimeType, summaryTitle = storage.getString(R.string.studio_vm_summary_custom_cmd, container.extension)))
    }

    fun queueCustomFfmpeg(argumentsTemplate: String, container: ContainerFormat) {
        val uri = _state.value.inputUri ?: return
        onEnqueueBackgroundJob(MediaJob.CustomFfmpegCommand(listOf(uri), argumentsTemplate, container.extension, container.mimeType, summaryTitle = storage.getString(R.string.studio_vm_summary_custom_cmd, container.extension)))
        _state.update { it.copy(statusMessage = UiText.StringResource(R.string.studio_vm_queued_custom_cmd), errorMessage = null) }
    }

    fun saveCustomFfmpegPreset(name: String, argumentsTemplate: String, container: ContainerFormat) {
        viewModelScope.launch {
            presetRepository.saveCustomFfmpegPreset(CustomFfmpegPreset(name = name, argumentsTemplate = argumentsTemplate, outputExtension = container.extension, outputMimeType = container.mimeType, isAudioOnly = container.isAudioOnly))
        }
    }

    fun deleteCustomFfmpegPreset(presetId: String) { viewModelScope.launch { presetRepository.deleteCustomFfmpegPreset(presetId) } }

    private fun runJobsSequentially(jobs: List<MediaJob>) {
        activeExportJob?.cancel()
        activeExportJob = viewModelScope.launch {
            var lastOutput: Uri? = null
            var failures = 0
            jobs.forEachIndexed { index, job ->
                _state.update { it.copy(isExporting = true, progressPercent = 0, statusMessage = UiText.StringResource(R.string.studio_vm_batch_progress, index + 1, jobs.size, job.summaryTitle), errorMessage = null) }
                engine.execute(job).collect { progress ->
                    when (progress) {
                        is MediaProgress.Running -> _state.update { it.copy(progressPercent = progress.percent.coerceIn(0, 100), statusMessage = UiText.StringResource(R.string.studio_vm_batch_progress, index + 1, jobs.size, progress.statusMessage.orEmpty())) }
                        is MediaProgress.Success -> lastOutput = progress.outputUri
                        is MediaProgress.Error -> { failures++; _state.update { it.copy(lastFfmpegLog = progress.throwable.message) } }
                        else -> Unit
                    }
                }
            }
            _state.update {
                it.copy(
                    isExporting = false, progressPercent = 100, outputUri = lastOutput,
                    statusMessage = UiText.StringResource(R.string.studio_vm_batch_done, jobs.size - failures, jobs.size),
                    errorMessage = if (failures > 0) UiText.PluralResource(R.plurals.studio_vm_batch_failures, failures, failures) else null
                )
            }
        }
    }

    private fun runJobNow(job: MediaJob) {
        activeExportJob?.cancel()
        activeExportJob = viewModelScope.launch {
            _state.update { it.copy(isExporting = true, progressPercent = 0, statusMessage = UiText.StringResource(R.string.studio_vm_starting, job.summaryTitle), outputUri = null, errorMessage = null) }
            engine.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Queued -> _state.update { it.copy(isExporting = true, statusMessage = UiText.StringResource(R.string.studio_vm_queued_progress, job.summaryTitle)) }
                    is MediaProgress.Running -> _state.update { it.copy(isExporting = true, progressPercent = progress.percent.coerceIn(0, 100), statusMessage = UiText.DynamicString(progress.statusMessage.orEmpty())) }
                    is MediaProgress.Success -> {
                        val origin = _state.value.remoteOrigin
                        val saveBack = _state.value.saveExportToRemoteSourceFolder && origin != null
                        if (saveBack && origin != null) {
                            val uploadRes = StudioRemoteStagingHelper.uploadExportBackToRemoteFolder(
                                context = storage.appContextForExport(),
                                exportedUri = progress.outputUri,
                                origin = origin,
                                mountRegistry = mountRegistry,
                                remoteStorageCoordinator = remoteStorageCoordinator
                            )
                            _state.update {
                                it.copy(
                                    isExporting = false, progressPercent = 100, outputUri = progress.outputUri,
                                    statusMessage = uploadRes.fold(
                                        onSuccess = { name -> UiText.StringResource(R.string.studio_remote_saved_back, name) },
                                        onFailure = { err -> UiText.StringResource(R.string.studio_remote_upload_failed, err.message ?: "error") }
                                    ),
                                    lastFfmpegLog = storage.getString(R.string.studio_vm_log_completed, progress.engineUsed.displayName, progress.outputUri.toString())
                                )
                            }
                        } else {
                            _state.update {
                                it.copy(
                                    isExporting = false, progressPercent = 100, outputUri = progress.outputUri,
                                    statusMessage = if (progress.wasRemuxed) UiText.StringResource(R.string.studio_vm_exported_copy)
                                    else UiText.StringResource(R.string.studio_vm_exported_normal, progress.engineUsed.displayName),
                                    lastFfmpegLog = storage.getString(R.string.studio_vm_log_completed, progress.engineUsed.displayName, progress.outputUri.toString())
                                )
                            }
                        }
                    }
                    is MediaProgress.Error -> _state.update {
                        it.copy(
                            isExporting = false, errorMessage = UserFriendlyErrorMapper.map(progress.throwable), statusMessage = null,
                            lastFfmpegLog = progress.throwable.message ?: storage.getString(R.string.export_card_failed_title)
                        )
                    }
                }
            }
        }
    }

    private fun updateAndRecompute(transform: (MediaStudioUiState) -> MediaStudioUiState) {
        _state.update { MediaStudioJobBuilder.recomputeDerived(transform(it)) }
    }

    override fun onCleared() {
        activeExportJob?.cancel(); inspectJob?.cancel(); imageEstimateJob?.cancel(); lutSwatchJob?.cancel()
        super.onCleared()
    }

    companion object {
        const val MAX_BATCH = 100
        const val ORIGINAL_IMAGE_QUALITY = 95

        fun factory(
            engine: MediaEngine, streamInspector: MediaStreamInspector, storage: ScopedMediaStorage,
            settingsPreferences: AppSettingsPreferences, presetRepository: PresetRepository,
            onEnqueueBackgroundJob: (MediaJob) -> Unit, recentMediaProvider: RecentMediaProvider? = null,
            imageSizeProbe: (suspend (Uri, Long?, ImageOutputFormat, Int, Int?) -> EstimatedSizeResult)? = null,
            lutRepository: LutRepository? = null,
            mountRegistry: MountRegistry? = null,
            remoteStorageCoordinator: RemoteStorageCoordinator? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MediaStudioViewModel(
                engine, streamInspector, storage, settingsPreferences, presetRepository,
                onEnqueueBackgroundJob, recentMediaProvider, imageSizeProbe, lutRepository,
                mountRegistry, remoteStorageCoordinator
            ) as T
        }
    }
}
