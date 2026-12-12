package com.danielsapps.suite1337.ui.power

import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class TracksSyncTab(
    @param:StringRes @get:StringRes val labelRes: Int,
    val label: String
) {
    STRIP_TRACKS(R.string.tracks_sync_tab_strip, "Strip Tracks (Lossless)"),
    AUDIO_SYNC(R.string.tracks_sync_tab_sync, "Audio Sync Shifter")
}

data class TracksAudioSyncUiState(
    val activeTab: TracksSyncTab = TracksSyncTab.STRIP_TRACKS,
    val metadata: MediaMetadataInfo? = null,
    val keepVideo: Boolean = true,
    val selectedAudioIndices: Set<Int> = emptySet(),
    val selectedSubtitleIndices: Set<Int> = emptySet(),
    val audioOffsetMs: Long = 0L,
    val progress: MediaProgress? = null,
    val errorMessage: UiText? = null
)

class TracksAudioSyncViewModel(
    private val mediaEngine: MediaEngine,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val onEnqueueBackgroundJob: (MediaJob) -> Unit
) : ViewModel() {

    private val _uiState = MutableStateFlow(TracksAudioSyncUiState())
    val uiState: StateFlow<TracksAudioSyncUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null

    fun setTab(tab: TracksSyncTab) {
        _uiState.update { it.copy(activeTab = tab, errorMessage = null) }
    }

    fun loadMedia(uri: Uri) {
        storage.tryTakePersistableReadPermission(uri)
        viewModelScope.launch {
            runCatching { inspector.inspect(uri) }
                .onSuccess { meta ->
                    val audioIndices = meta.audioStreams.indices.toSet()
                        .ifEmpty { if (meta.hasAudio) setOf(0) else emptySet() }
                    val subIndices = meta.subtitleTracks.indices.toSet()
                    _uiState.update {
                        it.copy(
                            metadata = meta,
                            keepVideo = meta.hasVideo,
                            selectedAudioIndices = audioIndices,
                            selectedSubtitleIndices = subIndices,
                            audioOffsetMs = 0L,
                            progress = null,
                            errorMessage = null
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    fun setKeepVideo(keep: Boolean) {
        _uiState.update { it.copy(keepVideo = keep) }
    }

    fun toggleAudioTrack(idx: Int) {
        _uiState.update { s ->
            val next = s.selectedAudioIndices.toMutableSet()
            if (!next.add(idx)) next.remove(idx)
            s.copy(selectedAudioIndices = next)
        }
    }

    fun toggleSubtitleTrack(idx: Int) {
        _uiState.update { s ->
            val next = s.selectedSubtitleIndices.toMutableSet()
            if (!next.add(idx)) next.remove(idx)
            s.copy(selectedSubtitleIndices = next)
        }
    }

    fun setAudioOffsetMs(offsetMs: Long) {
        _uiState.update { it.copy(audioOffsetMs = offsetMs.coerceIn(-3_000L, 3_000L)) }
    }

    private fun buildJob(): MediaJob? {
        val s = _uiState.value
        val meta = s.metadata ?: return null
        return when (s.activeTab) {
            TracksSyncTab.STRIP_TRACKS -> {
                if (!s.keepVideo && s.selectedAudioIndices.isEmpty()) {
                    _uiState.update {
                        it.copy(errorMessage = UiText.StringResource(R.string.tracks_sync_err_need_track))
                    }
                    return null
                }
                MediaJob.StripTracks(
                    inputUri = meta.uri,
                    keepVideo = s.keepVideo,
                    keepAudioTrackIndices = s.selectedAudioIndices.sorted(),
                    keepSubtitleTrackIndices = s.selectedSubtitleIndices.sorted(),
                    summaryTitle = storage.getString(R.string.tracks_sync_job_strip, meta.fileName)
                )
            }
            TracksSyncTab.AUDIO_SYNC -> MediaJob.ShiftAudioSync(
                inputUri = meta.uri,
                audioOffsetMs = s.audioOffsetMs,
                summaryTitle = storage.getString(
                    R.string.tracks_sync_job_sync,
                    if (s.audioOffsetMs >= 0) "+${s.audioOffsetMs}" else "${s.audioOffsetMs}",
                    meta.fileName
                )
            )
        }
    }

    fun exportNow() {
        val job = buildJob() ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            mediaEngine.execute(job).collect { p ->
                _uiState.update { it.copy(progress = p) }
            }
        }
    }

    fun enqueueJob() {
        val job = buildJob() ?: return
        onEnqueueBackgroundJob(job)
    }

    fun cancelExport() {
        activeJob?.cancel()
        activeJob = null
        _uiState.update { it.copy(progress = null) }
    }

    fun dismissProgress() {
        _uiState.update { it.copy(progress = null) }
    }

    companion object {
        fun factory(
            mediaEngine: MediaEngine,
            inspector: MediaInspector,
            storage: ScopedMediaStorage,
            onEnqueueBackgroundJob: (MediaJob) -> Unit
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return TracksAudioSyncViewModel(mediaEngine, inspector, storage, onEnqueueBackgroundJob) as T
            }
        }
    }
}
