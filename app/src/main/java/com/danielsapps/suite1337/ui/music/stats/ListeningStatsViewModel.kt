package com.danielsapps.suite1337.ui.music.stats

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.music.stats.ListenBrainzScrobbleManager
import com.danielsapps.suite1337.core.music.stats.ListenerPersona
import com.danielsapps.suite1337.core.music.stats.ListeningStatsCalculator
import com.danielsapps.suite1337.core.music.stats.ListeningStatsSnapshot
import com.danielsapps.suite1337.core.music.stats.StatsTimeRange
import com.danielsapps.suite1337.core.music.stats.WrappedSummaryCardRenderer
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import com.danielsapps.suite1337.data.local.PlaybackSessionLogDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ListeningStatsUiState(
    val selectedRange: StatsTimeRange = StatsTimeRange.DAYS_30,
    val snapshot: ListeningStatsSnapshot = ListeningStatsSnapshot(),
    val isRenderingShareCard: Boolean = false,
    val isListenBrainzActive: Boolean = false,
    val listenBrainzPendingCount: Int = 0,
    val listenBrainzRateLimitSec: Long = 0L,
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null
)

class ListeningStatsViewModel(
    private val context: Context,
    private val sessionLogDao: PlaybackSessionLogDao,
    private val musicLibraryDao: MusicLibraryDao,
    private val scrobbleManager: ListenBrainzScrobbleManager,
    private val configRepository: ServerConfigRepository,
    private val storage: ScopedMediaStorage,
    private val audioSessionController: FolderAudioSessionController,
    initialRange: StatsTimeRange = StatsTimeRange.DAYS_30
) : ViewModel() {

    private val appContext = context.applicationContext
    private val _rangeFlow = MutableStateFlow(initialRange)
    private val _uiState = MutableStateFlow(ListeningStatsUiState(selectedRange = initialRange))
    val uiState: StateFlow<ListeningStatsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                _rangeFlow,
                sessionLogDao.observeLogsSince(sinceMs = 0L, includeHidden = false),
                musicLibraryDao.observeAllTracks(includeHiddenNomedia = false)
            ) { range, logs, tracks ->
                ListeningStatsCalculator.calculate(
                    range = range,
                    logs = logs,
                    catalogTracks = tracks
                )
            }.collect { snap ->
                _uiState.update { it.copy(selectedRange = snap.range, snapshot = snap) }
            }
        }
        viewModelScope.launch {
            combine(
                configRepository.configsFlow,
                scrobbleManager.observePendingCount()
            ) { configs, pendingCount ->
                val cfg = configs[RemoteServiceId.LISTENBRAINZ]
                val active = cfg != null && cfg.isEnabled && cfg.hasSavedCredentials
                active to pendingCount
            }.collect { (active, pending) ->
                _uiState.update {
                    it.copy(
                        isListenBrainzActive = active,
                        listenBrainzPendingCount = pending,
                        listenBrainzRateLimitSec = scrobbleManager.remainingRateLimitSeconds()
                    )
                }
            }
        }
    }

    fun selectRange(range: StatsTimeRange) {
        _rangeFlow.value = range
    }

    fun playTrackByUri(trackUri: String) {
        viewModelScope.launch {
            val row = runCatching { musicLibraryDao.getTrackByUri(trackUri) }.getOrNull() ?: return@launch
            val item = GalleryMediaItem(
                id = "stats:${row.trackUri}",
                mediaStoreId = row.mediaStoreId,
                uri = Uri.parse(row.trackUri),
                displayName = row.title,
                mimeType = row.mimeType.ifBlank { "audio/*" },
                extension = row.format.lowercase(),
                sizeBytes = row.sizeBytes,
                width = 0,
                height = 0,
                durationMs = row.durationMs,
                dateModifiedSec = row.dateModifiedMs / 1000L,
                dateTakenMs = row.dateAddedMs,
                bucketId = row.folderBucketId.ifBlank { "music_stats" },
                bucketName = row.artist,
                relativePath = row.relativePath,
                isVideo = false,
                mediaFamily = com.danielsapps.suite1337.core.media.MediaFamily.AUDIO
            )
            audioSessionController.playTrack(
                track = item,
                explicitStartPositionMs = 0L,
                applySavedResume = false,
                folderTracks = listOf(item),
                folderNameOverride = row.album.ifBlank { row.artist }
            )
        }
    }

    fun flushScrobblesNow() {
        viewModelScope.launch {
            val flushed = scrobbleManager.flushPendingQueue()
            _uiState.update {
                it.copy(
                    statusMessage = UiText.StringResource(R.string.listenbrainz_status_flushed, flushed),
                    listenBrainzRateLimitSec = scrobbleManager.remainingRateLimitSeconds()
                )
            }
        }
    }

    fun renderWrappedCardForShare(onReady: (Uri) -> Unit) {
        val snap = _uiState.value.snapshot
        if (!snap.hasData) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRenderingShareCard = true, errorMessage = null) }
            try {
                val rangeLabel = appContext.getString(rangeTitleRes(snap.range))
                val personaLabel = appContext.getString(personaTitleRes(snap.persona))
                val uri = WrappedSummaryCardRenderer.renderAndStage(
                    context = appContext,
                    storage = storage,
                    snapshot = snap,
                    rangeLabel = rangeLabel,
                    personaLabel = personaLabel
                )
                onReady(uri)
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            } finally {
                _uiState.update { it.copy(isRenderingShareCard = false) }
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    companion object {
        fun rangeTitleRes(range: StatsTimeRange): Int = when (range) {
            StatsTimeRange.DAYS_7 -> R.string.stats_range_7d
            StatsTimeRange.DAYS_30 -> R.string.stats_range_30d
            StatsTimeRange.YEAR -> R.string.stats_range_year
            StatsTimeRange.ALL_TIME -> R.string.stats_range_all
        }

        fun personaTitleRes(persona: ListenerPersona): Int = when (persona) {
            ListenerPersona.EARLY_BIRD -> R.string.stats_persona_early_bird
            ListenerPersona.DAYTIME -> R.string.stats_persona_daytime
            ListenerPersona.EVENING -> R.string.stats_persona_evening
            ListenerPersona.NIGHT_OWL -> R.string.stats_persona_night_owl
        }

        fun factory(
            context: Context,
            sessionLogDao: PlaybackSessionLogDao,
            musicLibraryDao: MusicLibraryDao,
            scrobbleManager: ListenBrainzScrobbleManager,
            configRepository: ServerConfigRepository,
            storage: ScopedMediaStorage,
            audioSessionController: FolderAudioSessionController,
            initialRange: StatsTimeRange = StatsTimeRange.DAYS_30
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ListeningStatsViewModel(
                    context = context,
                    sessionLogDao = sessionLogDao,
                    musicLibraryDao = musicLibraryDao,
                    scrobbleManager = scrobbleManager,
                    configRepository = configRepository,
                    storage = storage,
                    audioSessionController = audioSessionController,
                    initialRange = initialRange
                ) as T
        }
    }
}
