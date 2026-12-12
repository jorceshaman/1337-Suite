package com.danielsapps.suite1337.ui.merge

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerCodecCompatibilityGuard
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.EstimatedSizeResult
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.MediaSizeEstimator
import com.danielsapps.suite1337.core.media.MediaStreamInspector
import com.danielsapps.suite1337.core.media.SavingsBadgeTone
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.merge.LosslessConcatReport
import com.danielsapps.suite1337.core.studio.merge.MergeAspectNormalization
import com.danielsapps.suite1337.core.studio.merge.MergeClipSpec
import com.danielsapps.suite1337.core.studio.merge.MergeTransitionType
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class MergeClipItem(
    val id: String = UUID.randomUUID().toString(),
    val metadata: MediaMetadataInfo,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long? = null,
    val gainDb: Float = 0f
) {
    fun toSpec(): MergeClipSpec = MergeClipSpec(
        id = id,
        uri = metadata.uri,
        trimStartMs = trimStartMs,
        trimEndMs = trimEndMs,
        gainDb = gainDb
    )

    val effectiveDurationMs: Long
        get() {
            val (s, e) = toSpec().effectiveRangeMs(metadata.durationMs)
            return (e - s).coerceAtLeast(100L)
        }
}

data class MergeUiState(
    val clips: List<MergeClipItem> = emptyList(),
    val isInspecting: Boolean = false,
    val container: ContainerFormat = ContainerFormat.MP4,
    val videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
    val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
    val targetHeightPx: Int? = null,
    val targetFps: Int? = null,
    val transitionType: MergeTransitionType = MergeTransitionType.CUT,
    val transitionDurationSec: Float = 1.0f,
    val aspectNormalization: MergeAspectNormalization = MergeAspectNormalization.LETTERBOX,
    val normalizeLoudness: Boolean = false,
    val videoCrf: Int = 21,
    val audioBitrateKbps: Int = 192,
    val progress: MediaProgress? = null,
    val errorMessage: UiText? = null
) {
    val hasAnyVideo: Boolean get() = clips.any { it.metadata.hasVideo }

    val hasGainOrLoudnorm: Boolean
        get() = normalizeLoudness || clips.any { it.toSpec().hasGainChange }

    val concatReport: LosslessConcatReport
        get() = ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
            sources = clips.map { it.metadata },
            hasTransition = transitionType.usesXfade && hasAnyVideo,
            hasGainOrLoudnorm = hasGainOrLoudnorm,
            videoCodec = videoCodec,
            audioCodec = audioCodec,
            targetHeightPx = targetHeightPx,
            targetFps = targetFps
        )

    val canLosslesslyTransmux: Boolean
        get() = concatReport.canLosslessConcat

    val sizeEstimate: EstimatedSizeResult
        get() = if (clips.isEmpty()) {
            EstimatedSizeResult(
                originalBytes = null,
                estimatedBytes = 0L,
                deltaBytes = null,
                percentSaved = null,
                badgeTone = SavingsBadgeTone.NEUTRAL,
                keptDurationMs = 0L,
                breakdownLabel = UiText.StringResource(R.string.studio_vm_empty_breakdown)
            )
        } else {
            MediaSizeEstimator.estimateMerge(
                sources = clips.map { it.metadata },
                clipSpecs = clips.map { it.toSpec() },
                isLosslessConcat = canLosslesslyTransmux,
                videoCodec = videoCodec,
                audioCodec = audioCodec,
                targetHeightPx = targetHeightPx,
                targetFps = targetFps,
                transitionType = if (hasAnyVideo) transitionType else if (transitionType.usesXfade) MergeTransitionType.CROSSFADE else MergeTransitionType.CUT,
                transitionDurationSec = transitionDurationSec,
                videoCrf = videoCrf,
                audioBitrateKbps = audioBitrateKbps
            )
        }

    val totalDurationMs: Long
        get() = sizeEstimate.keptDurationMs
}

class MergeViewModel(
    private val mediaEngine: MediaEngine,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val onEnqueueBackgroundJob: ((MediaJob) -> Unit)? = null,
    private val streamInspector: MediaStreamInspector? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(MergeUiState())
    val uiState: StateFlow<MergeUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null

    fun addClips(uris: List<Uri>) {
        if (uris.isEmpty()) return
        uris.forEach { storage.tryTakePersistableReadPermission(it) }
        viewModelScope.launch {
            _uiState.update { it.copy(isInspecting = true, errorMessage = null) }
            val inspected = mutableListOf<MergeClipItem>()
            var lastError: UiText? = null
            for (uri in uris) {
                runCatching {
                    streamInspector?.inspectStreams(uri) ?: inspector.inspect(uri)
                }.onSuccess { info ->
                    inspected += MergeClipItem(
                        metadata = info,
                        trimStartMs = 0L,
                        trimEndMs = info.durationMs.takeIf { it > 0L }
                    )
                }.onFailure { err ->
                    lastError = UserFriendlyErrorMapper.map(err)
                }
            }
            _uiState.update { state ->
                val merged = state.clips + inspected
                val allAudio = merged.isNotEmpty() && merged.none { it.metadata.hasVideo }
                val effectiveContainer = if (allAudio && !state.container.isAudioOnly) {
                    ContainerFormat.M4A
                } else if (!allAudio && state.container.isAudioOnly) {
                    ContainerFormat.MP4
                } else {
                    state.container
                }
                state.copy(
                    isInspecting = false,
                    clips = merged,
                    container = effectiveContainer,
                    errorMessage = lastError
                )
            }
        }
    }

    fun moveClip(fromIndex: Int, toIndex: Int) {
        _uiState.update { state ->
            if (fromIndex !in state.clips.indices || toIndex !in state.clips.indices || fromIndex == toIndex) {
                return@update state
            }
            val mutable = state.clips.toMutableList()
            val item = mutable.removeAt(fromIndex)
            mutable.add(toIndex, item)
            state.copy(clips = mutable)
        }
    }

    fun moveClipUp(index: Int) = moveClip(index, index - 1)

    fun moveClipDown(index: Int) = moveClip(index, index + 1)

    fun removeClip(index: Int) {
        _uiState.update { state ->
            if (index !in state.clips.indices) return@update state
            state.copy(clips = state.clips.filterIndexed { i, _ -> i != index })
        }
    }

    fun updateClipTrim(clipId: String, startMs: Long, endMs: Long) {
        _uiState.update { state ->
            state.copy(
                clips = state.clips.map { clip ->
                    if (clip.id != clipId) {
                        clip
                    } else {
                        val maxMs = clip.metadata.durationMs.coerceAtLeast(100L)
                        val safeStart = startMs.coerceIn(0L, (maxMs - 100L).coerceAtLeast(0L))
                        val safeEnd = endMs.coerceIn((safeStart + 100L).coerceAtMost(maxMs), maxMs)
                        clip.copy(trimStartMs = safeStart, trimEndMs = safeEnd)
                    }
                }
            )
        }
    }

    fun resetClipTrim(clipId: String) {
        _uiState.update { state ->
            state.copy(
                clips = state.clips.map { clip ->
                    if (clip.id == clipId) {
                        clip.copy(trimStartMs = 0L, trimEndMs = clip.metadata.durationMs.takeIf { it > 0L })
                    } else clip
                }
            )
        }
    }

    fun updateClipGainDb(clipId: String, gainDb: Float) {
        _uiState.update { state ->
            state.copy(
                clips = state.clips.map { clip ->
                    if (clip.id == clipId) clip.copy(gainDb = gainDb.coerceIn(-12f, 12f)) else clip
                }
            )
        }
    }

    fun clearClips() {
        _uiState.update { it.copy(clips = emptyList(), progress = null, errorMessage = null) }
    }

    fun setVideoCodec(codec: VideoCodecOption) {
        _uiState.update { it.copy(videoCodec = codec) }
    }

    fun setAudioCodec(codec: AudioCodecOption) {
        _uiState.update { it.copy(audioCodec = codec) }
    }

    fun setTargetResolution(heightPx: Int?) {
        _uiState.update { it.copy(targetHeightPx = heightPx) }
    }

    fun setTargetFps(fps: Int?) {
        _uiState.update { it.copy(targetFps = fps) }
    }

    fun setTransitionType(transition: MergeTransitionType) {
        _uiState.update { it.copy(transitionType = transition) }
    }

    fun setTransitionDurationSec(seconds: Float) {
        _uiState.update { it.copy(transitionDurationSec = seconds.coerceIn(0.3f, 3.0f)) }
    }

    fun setAspectNormalization(mode: MergeAspectNormalization) {
        _uiState.update { it.copy(aspectNormalization = mode) }
    }

    fun setNormalizeLoudness(enabled: Boolean) {
        _uiState.update { it.copy(normalizeLoudness = enabled) }
    }

    fun resetOptionsForLosslessCopy() {
        _uiState.update { state ->
            state.copy(
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.MATCH_SOURCE,
                targetHeightPx = null,
                targetFps = null,
                transitionType = MergeTransitionType.CUT,
                normalizeLoudness = false,
                clips = state.clips.map { it.copy(gainDb = 0f) }
            )
        }
    }

    private fun buildMergeJob(explicitOutputUri: Uri? = null): MediaJob.Merge? {
        val state = _uiState.value
        if (state.clips.size < 2) return null
        val specs = state.clips.map { it.toSpec() }
        return MediaJob.Merge(
            inputUris = specs.map { it.uri },
            clipSpecs = specs,
            container = state.container,
            videoCodec = state.videoCodec,
            audioCodec = state.audioCodec,
            targetHeightPx = state.targetHeightPx,
            targetFps = state.targetFps,
            transitionType = state.transitionType,
            transitionDurationSec = state.transitionDurationSec,
            aspectNormalization = state.aspectNormalization,
            normalizeLoudness = state.normalizeLoudness,
            videoCrf = state.videoCrf,
            audioBitrateKbps = state.audioBitrateKbps,
            explicitOutputUri = explicitOutputUri,
            summaryTitle = storage.getQuantityString(R.plurals.merge_job_title, state.clips.size, state.clips.size)
        )
    }

    fun startMerge(explicitOutputUri: Uri? = null) {
        val job = buildMergeJob(explicitOutputUri) ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            mediaEngine.execute(job).collect { progress ->
                _uiState.update { it.copy(progress = progress) }
            }
        }
    }

    fun enqueueToBatchQueue() {
        val job = buildMergeJob(null) ?: return
        onEnqueueBackgroundJob?.invoke(job)
    }

    fun cancelMerge() {
        activeJob?.cancel()
        activeJob = null
        _uiState.update { it.copy(progress = null) }
    }

    fun dismissProgress() {
        _uiState.update { it.copy(progress = null) }
    }

    override fun onCleared() {
        activeJob?.cancel()
        super.onCleared()
    }

    companion object {
        fun factory(
            mediaEngine: MediaEngine,
            inspector: MediaInspector,
            storage: ScopedMediaStorage,
            onEnqueueBackgroundJob: ((MediaJob) -> Unit)? = null,
            streamInspector: MediaStreamInspector? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MergeViewModel(
                    mediaEngine = mediaEngine,
                    inspector = inspector,
                    storage = storage,
                    onEnqueueBackgroundJob = onEnqueueBackgroundJob,
                    streamInspector = streamInspector
                ) as T
            }
        }
    }
}
