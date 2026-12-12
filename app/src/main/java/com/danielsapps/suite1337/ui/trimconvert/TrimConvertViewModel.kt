package com.danielsapps.suite1337.ui.trimconvert

import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioTargetPlan
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.TargetSizeCalculator
import com.danielsapps.suite1337.core.media.TimeRangeMs
import com.danielsapps.suite1337.core.media.TrimWindowMath
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.VideoTargetPlan
import com.danielsapps.suite1337.core.share.ShareMediaKind
import com.danielsapps.suite1337.core.share.SharePlatformPreset
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.ui.components.parseDurationInputMs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

enum class EditorToolMode(
    @param:StringRes @get:StringRes val titleRes: Int,
    val title: String
) {
    TRIM(R.string.trim_convert_mode_trim, "Trim"),
    SPLIT(R.string.trim_convert_mode_split, "Split"),
    CONVERT(R.string.trim_convert_mode_convert, "Convert & Compress"),
    EXTRACT_AUDIO(R.string.trim_convert_mode_extract_audio, "Extract Audio")
}

enum class SplitStrategy(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    AT_PLAYHEAD(R.string.trim_convert_split_at_marker, "Split at Marker (2 Parts)"),
    EQUAL_PARTS(R.string.trim_convert_split_equal, "Equal Segments")
}

data class TrimConvertUiState(
    val mode: EditorToolMode = EditorToolMode.TRIM,
    val isLoadingFile: Boolean = false,
    val metadata: MediaMetadataInfo? = null,
    val additionalBatchUris: List<Uri> = emptyList(),
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val playheadMs: Long = 0L,
    val seekRequestMs: Long? = null,
    val splitStrategy: SplitStrategy = SplitStrategy.AT_PLAYHEAD,
    val splitMarkerMs: Long = 0L,
    val equalSplitParts: Int = 2,
    // Platform preset + Max Length + Target File Size
    val selectedPlatformPreset: SharePlatformPreset = SharePlatformPreset.NONE_CUSTOM,
    val useSafeWhatsAppLimit: Boolean = false,
    val maxLengthMs: Long? = null,
    val customMaxLengthInput: String = "",
    val useTargetSizeMode: Boolean = false,
    val targetSizeUnitKb: Boolean = false,
    val targetSizeMbInput: String = "",
    val lockResolution: Boolean = false,
    val strictSizeCap: Boolean = false,
    val speedFactor: Float = 1.0f,
    // Manual codec/container controls
    val videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
    val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
    val containerFormat: ContainerFormat = ContainerFormat.MP4,
    val targetHeightPx: Int? = null,
    val progress: MediaProgress? = null,
    val errorMessage: UiText? = null
) {
    val durationMs: Long get() = metadata?.durationMs ?: 0L
    val trimmedDurationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)

    val parsedTargetSizeBytes: Long?
        get() {
            if (!useTargetSizeMode) return null
            val num = targetSizeMbInput.trim().toDoubleOrNull()?.takeIf { it > 0.0 } ?: return null
            val bytes = if (targetSizeUnitKb) (num * 1024.0).toLong() else (num * 1024.0 * 1024.0).toLong()
            return bytes.takeIf { it >= 16 * 1024L }
        }

    val videoTargetPlan: VideoTargetPlan?
        get() {
            val meta = metadata ?: return null
            if (!meta.hasVideo || mode == EditorToolMode.EXTRACT_AUDIO) return null
            val targetBytes = parsedTargetSizeBytes ?: return null
            val sourceShortSide = meta.videoStream?.let { minOf(it.width, it.height) }?.takeIf { it > 0 }
            return TargetSizeCalculator.calculateVideoPlan(
                sourceFileSizeBytes = meta.fileSizeBytes,
                sourceDurationMs = meta.durationMs,
                selectedStartMs = startMs,
                selectedEndMs = endMs.takeIf { it in 1 until meta.durationMs },
                speedFactor = speedFactor,
                sourceShortSidePx = sourceShortSide,
                targetMaxBytes = targetBytes,
                videoCodec = if (videoCodec == VideoCodecOption.MATCH_SOURCE) VideoCodecOption.H264 else videoCodec,
                muteAudio = audioCodec == AudioCodecOption.MUTE,
                lockResolution = lockResolution,
                requestedMaxShortSidePx = targetHeightPx,
                hasVisualOrContainerChanges = containerFormat != ContainerFormat.MP4
            )
        }

    val audioTargetPlan: AudioTargetPlan?
        get() {
            val meta = metadata ?: return null
            if (mode != EditorToolMode.EXTRACT_AUDIO && meta.hasVideo) return null
            val targetBytes = parsedTargetSizeBytes ?: return null
            return TargetSizeCalculator.calculateAudioPlan(
                sourceFileSizeBytes = meta.fileSizeBytes,
                sourceDurationMs = meta.durationMs,
                selectedStartMs = startMs,
                selectedEndMs = endMs.takeIf { it in 1 until meta.durationMs },
                targetMaxBytes = targetBytes,
                hasAudioFiltersOrFormatChange = true
            )
        }

    val willRemuxLosslessly: Boolean
        get() {
            if (metadata == null) return false
            if (abs(speedFactor - 1.0f) > 0.01f) return false
            if (parsedTargetSizeBytes != null) {
                return videoTargetPlan?.alreadyFits == true
            }
            return when (mode) {
                EditorToolMode.TRIM ->
                    videoCodec == VideoCodecOption.MATCH_SOURCE &&
                        (audioCodec == AudioCodecOption.MATCH_SOURCE || audioCodec == AudioCodecOption.MUTE) &&
                        containerFormat == ContainerFormat.MP4 &&
                        targetHeightPx == null
                EditorToolMode.SPLIT -> true
                EditorToolMode.CONVERT ->
                    videoCodec == VideoCodecOption.MATCH_SOURCE &&
                        (audioCodec == AudioCodecOption.MATCH_SOURCE || audioCodec == AudioCodecOption.MUTE) &&
                        containerFormat == ContainerFormat.MP4 &&
                        targetHeightPx == null
                EditorToolMode.EXTRACT_AUDIO ->
                    audioCodec == AudioCodecOption.MATCH_SOURCE &&
                        metadata.audioStream?.codecMime == "audio/mp4a-latm"
            }
        }

    fun computeSplitSegments(): List<TimeRangeMs> {
        val total = durationMs
        if (total <= 200L) return emptyList()
        return when (splitStrategy) {
            SplitStrategy.AT_PLAYHEAD -> {
                val cut = splitMarkerMs.coerceIn(100L, (total - 100L).coerceAtLeast(100L))
                listOf(
                    TimeRangeMs(0L, cut),
                    TimeRangeMs(cut, total)
                )
            }
            SplitStrategy.EQUAL_PARTS -> {
                val parts = equalSplitParts.coerceIn(2, 10)
                val step = total / parts
                (0 until parts).map { idx ->
                    val segStart = idx * step
                    val segEnd = if (idx == parts - 1) total else (idx + 1) * step
                    TimeRangeMs(segStart, segEnd)
                }
            }
        }
    }
}

class TrimConvertViewModel(
    initialMode: EditorToolMode,
    private val mediaEngine: MediaEngine,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val defaultStrictCap: Boolean = false,
    private val defaultVideoCodec: VideoCodecOption = VideoCodecOption.H264,
    private val defaultAudioCodec: AudioCodecOption = AudioCodecOption.AAC,
    private val onEnqueueBackgroundJob: ((MediaJob) -> Unit)? = null,
    private val onEnqueueBatchJobs: ((batchTitle: String, items: List<Pair<String, MediaJob>>) -> Unit)? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        TrimConvertUiState(
            mode = initialMode,
            strictSizeCap = defaultStrictCap,
            videoCodec = if (initialMode == EditorToolMode.CONVERT) defaultVideoCodec else VideoCodecOption.MATCH_SOURCE,
            audioCodec = when (initialMode) {
                EditorToolMode.CONVERT,
                EditorToolMode.EXTRACT_AUDIO -> defaultAudioCodec
                else -> AudioCodecOption.MATCH_SOURCE
            }
        )
    )
    val uiState: StateFlow<TrimConvertUiState> = _uiState.asStateFlow()

    private var activeExportJob: Job? = null

    fun setMode(mode: EditorToolMode) {
        _uiState.update { state ->
            val adjustedVideoCodec = when {
                mode == EditorToolMode.TRIM && !state.useTargetSizeMode -> VideoCodecOption.MATCH_SOURCE
                mode == EditorToolMode.CONVERT && state.videoCodec == VideoCodecOption.MATCH_SOURCE -> defaultVideoCodec
                else -> state.videoCodec
            }
            val adjustedAudioCodec = when {
                (mode == EditorToolMode.CONVERT || mode == EditorToolMode.EXTRACT_AUDIO) &&
                    state.audioCodec == AudioCodecOption.MATCH_SOURCE -> defaultAudioCodec
                else -> state.audioCodec
            }
            state.copy(mode = mode, videoCodec = adjustedVideoCodec, audioCodec = adjustedAudioCodec)
        }
    }

    fun loadMedia(uri: Uri, extraBatchUris: List<Uri> = emptyList()) {
        storage.tryTakePersistableReadPermission(uri)
        extraBatchUris.forEach { storage.tryTakePersistableReadPermission(it) }
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingFile = true,
                    errorMessage = null,
                    progress = null,
                    additionalBatchUris = extraBatchUris.filter { u -> u != uri }
                )
            }
            runCatching { inspector.inspect(uri) }
                .onSuccess { info ->
                    val dur = info.durationMs.coerceAtLeast(0L)
                    _uiState.update { s ->
                        val clamped = TrimWindowMath.clampWindow(0L, dur, dur, s.maxLengthMs)
                        s.copy(
                            isLoadingFile = false,
                            metadata = info,
                            startMs = clamped.startMs,
                            endMs = clamped.endMs,
                            playheadMs = clamped.startMs,
                            splitMarkerMs = dur / 2L,
                            seekRequestMs = clamped.startMs
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingFile = false,
                            errorMessage = UserFriendlyErrorMapper.map(err)
                        )
                    }
                }
        }
    }

    fun onPlayheadChanged(posMs: Long) {
        _uiState.update { it.copy(playheadMs = posMs) }
    }

    fun applyPlatformPreset(preset: SharePlatformPreset) {
        _uiState.update { s ->
            val kind = if (s.mode == EditorToolMode.EXTRACT_AUDIO) ShareMediaKind.AUDIO else ShareMediaKind.VIDEO
            val maxBytes = preset.maxBytesFor(kind, s.useSafeWhatsAppLimit)
            val maxMbStr = maxBytes?.let { b ->
                val mb = b / (1024.0 * 1024.0)
                if (mb % 1.0 == 0.0) mb.toInt().toString() else String.format(Locale.US, "%.1f", mb)
            }.orEmpty()
            val clamped = TrimWindowMath.clampWindow(s.startMs, s.endMs, s.durationMs, preset.maxDurationMs)
            s.copy(
                selectedPlatformPreset = preset,
                maxLengthMs = preset.maxDurationMs,
                customMaxLengthInput = preset.maxDurationMs?.let { "${it / 1000L}" }.orEmpty(),
                useTargetSizeMode = maxBytes != null,
                targetSizeUnitKb = false,
                targetSizeMbInput = maxMbStr,
                videoCodec = if (preset.id == SharePlatformPreset.NONE_CUSTOM.id) s.videoCodec else preset.videoCodec,
                audioCodec = if (preset.id == SharePlatformPreset.NONE_CUSTOM.id) s.audioCodec else preset.audioCodec,
                containerFormat = if (preset.id == SharePlatformPreset.NONE_CUSTOM.id) s.containerFormat else preset.containerFormat,
                targetHeightPx = preset.maxVideoHeightPx ?: s.targetHeightPx,
                startMs = clamped.startMs,
                endMs = clamped.endMs,
                speedFactor = 1.0f
            )
        }
    }

    fun toggleSafeWhatsAppLimit(useSafe: Boolean) {
        _uiState.update { s ->
            val preset = s.selectedPlatformPreset
            val kind = if (s.mode == EditorToolMode.EXTRACT_AUDIO) ShareMediaKind.AUDIO else ShareMediaKind.VIDEO
            val maxBytes = preset.maxBytesFor(kind, useSafe)
            val maxMbStr = maxBytes?.let { (it / (1024L * 1024L)).toString() } ?: s.targetSizeMbInput
            s.copy(useSafeWhatsAppLimit = useSafe, targetSizeMbInput = maxMbStr)
        }
    }

    fun setMaxLengthMs(limitMs: Long?) {
        _uiState.update { s ->
            val clamped = TrimWindowMath.clampWindow(s.startMs, s.endMs, s.durationMs, limitMs)
            s.copy(
                maxLengthMs = limitMs,
                customMaxLengthInput = limitMs?.let { "${it / 1000L}" }.orEmpty(),
                startMs = clamped.startMs,
                endMs = clamped.endMs,
                speedFactor = 1.0f
            )
        }
    }

    fun onCustomMaxLengthChange(raw: String) {
        val parsed = parseDurationInputMs(raw)
        _uiState.update { s ->
            val clamped = TrimWindowMath.clampWindow(s.startMs, s.endMs, s.durationMs, parsed)
            s.copy(
                customMaxLengthInput = raw,
                maxLengthMs = parsed,
                startMs = clamped.startMs,
                endMs = clamped.endMs
            )
        }
    }

    fun updateTrimRange(startMs: Long, endMs: Long) {
        val s = _uiState.value
        val clamped = TrimWindowMath.clampWindow(startMs, endMs, s.durationMs, s.maxLengthMs)
        _uiState.update { it.copy(startMs = clamped.startMs, endMs = clamped.endMs) }
    }

    fun slideTrimWindow(newStartMs: Long) {
        val s = _uiState.value
        val slid = TrimWindowMath.slideWindow(
            newStartMs = newStartMs,
            currentWindowDurationMs = s.trimmedDurationMs,
            totalDurationMs = s.durationMs,
            maxDurationMs = s.maxLengthMs
        )
        _uiState.update {
            it.copy(startMs = slid.startMs, endMs = slid.endMs, seekRequestMs = slid.startMs)
        }
    }

    fun pinStartToPlayheadA() {
        val s = _uiState.value
        val res = TrimWindowMath.pinStartA(s.playheadMs, s.endMs, s.durationMs, s.maxLengthMs)
        _uiState.update { it.copy(startMs = res.startMs, endMs = res.endMs) }
    }

    fun pinEndToPlayheadB() {
        val s = _uiState.value
        val res = TrimWindowMath.pinEndB(s.playheadMs, s.startMs, s.durationMs, s.maxLengthMs)
        _uiState.update { it.copy(startMs = res.startMs, endMs = res.endMs) }
    }

    fun nudgeStart(deltaMs: Long) {
        val s = _uiState.value
        val res = TrimWindowMath.clampWindow(s.startMs + deltaMs, s.endMs, s.durationMs, s.maxLengthMs)
        _uiState.update { it.copy(startMs = res.startMs, endMs = res.endMs, seekRequestMs = res.startMs) }
    }

    fun nudgeEnd(deltaMs: Long) {
        val s = _uiState.value
        val res = TrimWindowMath.clampWindow(s.startMs, s.endMs + deltaMs, s.durationMs, s.maxLengthMs)
        _uiState.update { it.copy(startMs = res.startMs, endMs = res.endMs, seekRequestMs = res.endMs) }
    }

    fun setSpeedFactor(factor: Float) {
        _uiState.update { it.copy(speedFactor = factor.coerceIn(0.25f, 4.0f)) }
    }

    fun setUseTargetSizeMode(enabled: Boolean) {
        _uiState.update { it.copy(useTargetSizeMode = enabled) }
    }

    fun setTargetSizeUnitKb(isKb: Boolean) {
        _uiState.update { it.copy(targetSizeUnitKb = isKb) }
    }

    fun setLockResolution(lock: Boolean) {
        _uiState.update { it.copy(lockResolution = lock) }
    }

    fun setStrictSizeCap(strict: Boolean) {
        _uiState.update { it.copy(strictSizeCap = strict) }
    }

    fun setSplitStrategy(strategy: SplitStrategy) {
        _uiState.update { it.copy(splitStrategy = strategy) }
    }

    fun setSplitMarkerToPlayhead() {
        val s = _uiState.value
        if (s.durationMs > 200L) {
            _uiState.update {
                it.copy(splitMarkerMs = s.playheadMs.coerceIn(100L, s.durationMs - 100L))
            }
        }
    }

    fun updateSplitMarker(ms: Long) {
        val s = _uiState.value
        if (s.durationMs > 200L) {
            val clamped = ms.coerceIn(100L, s.durationMs - 100L)
            _uiState.update { it.copy(splitMarkerMs = clamped, seekRequestMs = clamped) }
        }
    }

    fun setEqualSplitParts(parts: Int) {
        _uiState.update { it.copy(equalSplitParts = parts.coerceIn(2, 10)) }
    }

    fun setVideoCodec(codec: VideoCodecOption) {
        _uiState.update { it.copy(videoCodec = codec) }
    }

    fun setAudioCodec(codec: AudioCodecOption) {
        _uiState.update { it.copy(audioCodec = codec) }
    }

    fun setContainerFormat(container: ContainerFormat) {
        _uiState.update { it.copy(containerFormat = container) }
    }

    fun setTargetResolution(heightPx: Int?) {
        _uiState.update { it.copy(targetHeightPx = heightPx) }
    }

    fun setTargetSizeMbInput(input: String) {
        _uiState.update { it.copy(targetSizeMbInput = input) }
    }

    fun applyPresetSettings(
        videoCodec: VideoCodecOption,
        audioCodec: AudioCodecOption,
        container: ContainerFormat,
        targetHeightPx: Int?,
        targetSizeMb: Double?
    ) {
        _uiState.update {
            it.copy(
                mode = EditorToolMode.CONVERT,
                videoCodec = videoCodec,
                audioCodec = audioCodec,
                containerFormat = container,
                targetHeightPx = targetHeightPx,
                useTargetSizeMode = targetSizeMb != null,
                targetSizeUnitKb = false,
                targetSizeMbInput = targetSizeMb?.toString().orEmpty()
            )
        }
    }

    fun buildCurrentJob(explicitTargetUri: Uri? = null): MediaJob? {
        val state = _uiState.value
        val meta = state.metadata ?: return null
        val effectiveEnd = state.endMs.takeIf { it in 1 until meta.durationMs }
        val targetBytes = state.parsedTargetSizeBytes

        return when (state.mode) {
            EditorToolMode.TRIM -> MediaJob.TrimConvert(
                inputUri = meta.uri,
                startMs = state.startMs,
                endMs = effectiveEnd,
                videoCodec = if (targetBytes != null && state.videoCodec == VideoCodecOption.MATCH_SOURCE) {
                    VideoCodecOption.H264
                } else if (targetBytes != null) state.videoCodec else VideoCodecOption.MATCH_SOURCE,
                audioCodec = if (state.audioCodec == AudioCodecOption.MUTE) AudioCodecOption.MUTE
                else if (targetBytes != null) AudioCodecOption.AAC else AudioCodecOption.MATCH_SOURCE,
                container = state.containerFormat,
                targetHeightPx = state.targetHeightPx,
                targetSizeBytes = targetBytes,
                lockResolution = state.lockResolution,
                strictSizeCap = state.strictSizeCap,
                speedFactor = state.speedFactor,
                explicitOutputUri = explicitTargetUri,
                summaryTitle = storage.getString(R.string.trim_convert_job_trim, meta.fileName)
            )
            EditorToolMode.SPLIT -> MediaJob.Split(
                inputUri = meta.uri,
                segments = state.computeSplitSegments(),
                explicitOutputUri = explicitTargetUri,
                summaryTitle = storage.getString(R.string.trim_convert_job_split, meta.fileName)
            )
            EditorToolMode.CONVERT -> MediaJob.TrimConvert(
                inputUri = meta.uri,
                startMs = state.startMs,
                endMs = effectiveEnd,
                videoCodec = state.videoCodec,
                audioCodec = state.audioCodec,
                container = state.containerFormat,
                targetHeightPx = state.targetHeightPx,
                targetSizeBytes = targetBytes,
                lockResolution = state.lockResolution,
                strictSizeCap = state.strictSizeCap,
                speedFactor = state.speedFactor,
                explicitOutputUri = explicitTargetUri,
                summaryTitle = storage.getString(R.string.trim_convert_job_convert, meta.fileName)
            )
            EditorToolMode.EXTRACT_AUDIO -> MediaJob.ExtractAudio(
                inputUri = meta.uri,
                startMs = state.startMs,
                endMs = effectiveEnd,
                audioCodec = if (state.audioCodec == AudioCodecOption.MUTE) AudioCodecOption.AAC else state.audioCodec,
                targetSizeBytes = targetBytes,
                explicitOutputUri = explicitTargetUri,
                summaryTitle = storage.getString(R.string.trim_convert_job_extract, meta.fileName)
            )
        }
    }

    fun startExport(explicitTargetUri: Uri? = null) {
        val state = _uiState.value
        if (state.additionalBatchUris.isNotEmpty() && onEnqueueBatchJobs != null) {
            enqueueBatchForAllSelected()
            return
        }
        val job = buildCurrentJob(explicitTargetUri) ?: return
        activeExportJob?.cancel()
        activeExportJob = viewModelScope.launch {
            mediaEngine.execute(job).collect { progress ->
                _uiState.update { it.copy(progress = progress) }
            }
        }
    }

    fun enqueueToBatchQueue() {
        val state = _uiState.value
        if (state.additionalBatchUris.isNotEmpty() && onEnqueueBatchJobs != null) {
            enqueueBatchForAllSelected()
            return
        }
        val job = buildCurrentJob(null) ?: return
        onEnqueueBackgroundJob?.invoke(job)
    }

    private fun enqueueBatchForAllSelected() {
        val state = _uiState.value
        val primaryMeta = state.metadata ?: return
        val allUris = listOf(primaryMeta.uri) + state.additionalBatchUris
        val targetBytes = state.parsedTargetSizeBytes
        val items = allUris.map { uri ->
            val name = storage.resolveDisplayName(uri)
            val job: MediaJob = MediaJob.TrimConvert(
                inputUri = uri,
                startMs = 0L,
                endMs = state.maxLengthMs,
                videoCodec = state.videoCodec,
                audioCodec = state.audioCodec,
                container = state.containerFormat,
                targetHeightPx = state.targetHeightPx,
                targetSizeBytes = targetBytes,
                lockResolution = state.lockResolution,
                strictSizeCap = state.strictSizeCap,
                speedFactor = state.speedFactor,
                summaryTitle = storage.getString(R.string.trim_convert_job_batch, name)
            )
            name to job
        }
        onEnqueueBatchJobs?.invoke(
            storage.getQuantityString(R.plurals.trim_convert_batch_job_title, items.size, items.size),
            items
        )
    }

    fun cancelExport() {
        activeExportJob?.cancel()
        activeExportJob = null
        _uiState.update { it.copy(progress = null) }
    }

    fun dismissProgress() {
        _uiState.update { it.copy(progress = null) }
    }

    override fun onCleared() {
        activeExportJob?.cancel()
        super.onCleared()
    }

    companion object {
        fun factory(
            initialMode: EditorToolMode,
            mediaEngine: MediaEngine,
            inspector: MediaInspector,
            storage: ScopedMediaStorage,
            defaultStrictCap: Boolean = false,
            defaultVideoCodec: VideoCodecOption = VideoCodecOption.H264,
            defaultAudioCodec: AudioCodecOption = AudioCodecOption.AAC,
            onEnqueueBackgroundJob: ((MediaJob) -> Unit)? = null,
            onEnqueueBatchJobs: ((batchTitle: String, items: List<Pair<String, MediaJob>>) -> Unit)? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return TrimConvertViewModel(
                    initialMode = initialMode,
                    mediaEngine = mediaEngine,
                    inspector = inspector,
                    storage = storage,
                    defaultStrictCap = defaultStrictCap,
                    defaultVideoCodec = defaultVideoCodec,
                    defaultAudioCodec = defaultAudioCodec,
                    onEnqueueBackgroundJob = onEnqueueBackgroundJob,
                    onEnqueueBatchJobs = onEnqueueBatchJobs
                ) as T
            }
        }
    }
}
