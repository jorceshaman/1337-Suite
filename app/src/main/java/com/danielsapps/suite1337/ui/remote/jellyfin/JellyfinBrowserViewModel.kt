package com.danielsapps.suite1337.ui.remote.jellyfin

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinApiClient
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinCacheStats
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinLibraryView
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMediaItem
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinOfflineDownloadManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinPlaybackPlan
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinProgressSyncManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinProtocol
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinUriCodec
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.JellyfinPinnedItemEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

enum class JellyfinTab {
    HOME,
    MOVIES,
    SERIES,
    COLLECTIONS,
    LIVE_TV,
    DOWNLOADS,
    SEARCH;

    companion object {
        fun fromArg(raw: String?): JellyfinTab =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: HOME
    }
}

data class JellyfinQualityPreset(
    val height: Int,
    val bitrateMbps: Int
)

data class JellyfinUiState(
    val activeTab: JellyfinTab = JellyfinTab.HOME,
    val isConfigured: Boolean = false,
    val isLoading: Boolean = false,
    val connectionSnapshot: EndpointResolutionSnapshot = EndpointResolutionSnapshot(RemoteServiceId.JELLYFIN),
    val errorMessage: UiText? = null,
    val views: List<JellyfinLibraryView> = emptyList(),
    val continueWatching: List<JellyfinMediaItem> = emptyList(),
    val nextUp: List<JellyfinMediaItem> = emptyList(),
    val movies: List<JellyfinMediaItem> = emptyList(),
    val series: List<JellyfinMediaItem> = emptyList(),
    val collections: List<JellyfinMediaItem> = emptyList(),
    val liveTvChannels: List<JellyfinMediaItem> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<JellyfinMediaItem> = emptyList(),
    val drillCollection: JellyfinMediaItem? = null,
    val drillCollectionItems: List<JellyfinMediaItem> = emptyList(),
    val drillSeries: JellyfinMediaItem? = null,
    val drillSeasons: List<JellyfinMediaItem> = emptyList(),
    val drillSelectedSeason: JellyfinMediaItem? = null,
    val drillEpisodes: List<JellyfinMediaItem> = emptyList(),
    val pinnedItems: List<JellyfinPinnedItemEntity> = emptyList(),
    val cacheStats: JellyfinCacheStats = JellyfinCacheStats(),
    val pendingSyncCount: Int = 0,
    val activeItem: JellyfinMediaItem? = null,
    val activePlan: JellyfinPlaybackPlan? = null,
    val selectedQualityOverride: JellyfinQualityPreset? = null,
    val selectedAudioIndex: Int? = null,
    val selectedSubtitleIndex: Int? = null,
    val showQualitySheet: Boolean = false,
    val showTracksSheet: Boolean = false,
    val showCastSheet: Boolean = false
)

sealed interface JellyfinUiEvent {
    data class ShowMessage(val message: UiText) : JellyfinUiEvent
}

class JellyfinBrowserViewModel(
    context: Context,
    private val apiClient: JellyfinApiClient,
    private val offlineManager: JellyfinOfflineDownloadManager,
    private val progressSyncManager: JellyfinProgressSyncManager,
    private val streamFactory: JellyfinMedia3StreamFactory,
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val settingsPreferences: AppSettingsPreferences,
    initialTab: JellyfinTab = JellyfinTab.HOME
) : ViewModel() {

    private val appContext = context.applicationContext

    val hybridPlayer: HybridMediaPlayer = HybridMediaPlayer(
        context = appContext,
        streamReadAheadBufferSecProvider = { settingsPreferences.settingsState.value.streamReadAheadBufferSec },
        jellyfinStreamFactoryProvider = { streamFactory }
    )

    private val _uiState = MutableStateFlow(JellyfinUiState(activeTab = initialTab))
    val uiState: StateFlow<JellyfinUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<JellyfinUiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<JellyfinUiEvent> = _events.asSharedFlow()

    private var progressTickJob: Job? = null
    private var lastReportedItemId: String? = null
    private var lastReportedPlan: JellyfinPlaybackPlan? = null

    val qualityPresets: List<JellyfinQualityPreset> = listOf(
        JellyfinQualityPreset(height = 480, bitrateMbps = 2),
        JellyfinQualityPreset(height = 720, bitrateMbps = 4),
        JellyfinQualityPreset(height = 1080, bitrateMbps = 8),
        JellyfinQualityPreset(height = 1080, bitrateMbps = 20),
        JellyfinQualityPreset(height = 2160, bitrateMbps = 40)
    )

    init {
        hybridPlayer.onJellyfinPlanResolved = { plan ->
            _uiState.update { cur ->
                cur.copy(
                    activePlan = plan,
                    selectedAudioIndex = plan?.selectedAudioStreamIndex ?: cur.selectedAudioIndex,
                    selectedSubtitleIndex = plan?.selectedSubtitleStreamIndex ?: cur.selectedSubtitleIndex
                )
            }
            if (plan != null) {
                lastReportedPlan = plan
                val itemId = _uiState.value.activeItem?.id ?: plan.itemId
                lastReportedItemId = itemId
                val startPos = hybridPlayer.state.value.positionMs
                viewModelScope.launch {
                    progressSyncManager.onPlaybackStarted(
                        itemId = itemId,
                        mediaSourceId = plan.mediaSourceId,
                        playSessionId = plan.playSessionId,
                        positionMs = startPos,
                        playMethod = plan.mode.playMethod
                    )
                }
            }
        }

        viewModelScope.launch {
            configRepository.configsFlow.collect { map ->
                val cfg = map[RemoteServiceId.JELLYFIN]
                val configured = cfg != null && cfg.isEnabled && cfg.hasSavedCredentials
                _uiState.update { it.copy(isConfigured = configured) }
                if (configured && _uiState.value.continueWatching.isEmpty() && _uiState.value.views.isEmpty()) {
                    refreshAll(silent = true)
                }
            }
        }

        viewModelScope.launch {
            endpointResolver.statesFlow.collect { snaps ->
                snaps[RemoteServiceId.JELLYFIN]?.let { snap ->
                    _uiState.update { it.copy(connectionSnapshot = snap) }
                }
            }
        }

        viewModelScope.launch {
            offlineManager.observePinnedItems().collect { rows ->
                val stats = runCatching { offlineManager.getCacheStats() }.getOrDefault(JellyfinCacheStats())
                _uiState.update { it.copy(pinnedItems = rows, cacheStats = stats) }
            }
        }

        viewModelScope.launch {
            progressSyncManager.observePendingCount().collect { count ->
                _uiState.update { it.copy(pendingSyncCount = count) }
            }
        }

        viewModelScope.launch {
            val stats = runCatching { offlineManager.getCacheStats() }.getOrDefault(JellyfinCacheStats())
            _uiState.update { it.copy(cacheStats = stats) }
            if (initialTab != JellyfinTab.DOWNLOADS) {
                refreshTab(initialTab, silent = true)
            }
        }
    }

    fun selectTab(tab: JellyfinTab) {
        _uiState.update {
            it.copy(
                activeTab = tab,
                errorMessage = null,
                drillSeries = if (tab == JellyfinTab.SERIES) it.drillSeries else null,
                drillSeasons = if (tab == JellyfinTab.SERIES) it.drillSeasons else emptyList(),
                drillSelectedSeason = if (tab == JellyfinTab.SERIES) it.drillSelectedSeason else null,
                drillEpisodes = if (tab == JellyfinTab.SERIES) it.drillEpisodes else emptyList(),
                drillCollection = if (tab == JellyfinTab.COLLECTIONS) it.drillCollection else null,
                drillCollectionItems = if (tab == JellyfinTab.COLLECTIONS) it.drillCollectionItems else emptyList()
            )
        }
        refreshTab(tab, silent = true)
    }

    fun navigateBackInHierarchy(): Boolean {
        val state = _uiState.value
        if (state.activeItem != null) {
            closePlayer()
            return true
        }
        if (state.drillSelectedSeason != null) {
            _uiState.update { it.copy(drillSelectedSeason = null, drillEpisodes = emptyList()) }
            return true
        }
        if (state.drillSeries != null) {
            _uiState.update { it.copy(drillSeries = null, drillSeasons = emptyList(), drillEpisodes = emptyList()) }
            return true
        }
        if (state.drillCollection != null) {
            _uiState.update { it.copy(drillCollection = null, drillCollectionItems = emptyList()) }
            return true
        }
        return false
    }

    fun refreshAll(silent: Boolean = false) {
        refreshTab(_uiState.value.activeTab, silent = silent)
    }

    fun refreshTab(tab: JellyfinTab, silent: Boolean = false) {
        if (tab == JellyfinTab.DOWNLOADS) {
            viewModelScope.launch {
                val stats = runCatching { offlineManager.getCacheStats() }.getOrDefault(JellyfinCacheStats())
                _uiState.update { it.copy(cacheStats = stats, isLoading = false) }
            }
            return
        }
        if (!_uiState.value.isConfigured) {
            if (!silent) _uiState.update { it.copy(isLoading = false) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                when (tab) {
                    JellyfinTab.HOME -> {
                        val views = runCatching { apiClient.getViews() }.getOrDefault(emptyList())
                        val resume = runCatching { apiClient.getContinueWatching() }.getOrDefault(emptyList())
                        val nextUp = runCatching { apiClient.getNextUp() }.getOrDefault(emptyList())
                        _uiState.update {
                            it.copy(
                                views = views,
                                continueWatching = resume,
                                nextUp = nextUp,
                                isLoading = false
                            )
                        }
                    }
                    JellyfinTab.MOVIES -> {
                        val items = apiClient.getItems(includeItemTypes = "Movie", recursive = true, limit = 150)
                        _uiState.update { it.copy(movies = items, isLoading = false) }
                    }
                    JellyfinTab.SERIES -> {
                        val items = apiClient.getItems(includeItemTypes = "Series", recursive = true, limit = 150)
                        _uiState.update { it.copy(series = items, isLoading = false) }
                    }
                    JellyfinTab.COLLECTIONS -> {
                        val items = apiClient.getCollections(limit = 100)
                        _uiState.update { it.copy(collections = items, isLoading = false) }
                    }
                    JellyfinTab.LIVE_TV -> {
                        val items = apiClient.getLiveTvChannels(limit = 150)
                        _uiState.update { it.copy(liveTvChannels = items, isLoading = false) }
                    }
                    JellyfinTab.SEARCH -> {
                        val q = _uiState.value.searchQuery
                        val items = if (q.isNotBlank()) apiClient.searchItems(q) else emptyList()
                        _uiState.update { it.copy(searchResults = items, isLoading = false) }
                    }
                    JellyfinTab.DOWNLOADS -> Unit
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = UserFriendlyErrorMapper.map(err))
                }
            }
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun executeSearch() {
        refreshTab(JellyfinTab.SEARCH)
    }

    fun openView(view: JellyfinLibraryView) {
        val type = view.collectionType.lowercase()
        when (type) {
            "movies" -> selectTab(JellyfinTab.MOVIES)
            "tvshows" -> selectTab(JellyfinTab.SERIES)
            "boxsets" -> selectTab(JellyfinTab.COLLECTIONS)
            "livetv" -> selectTab(JellyfinTab.LIVE_TV)
            else -> {
                _uiState.update { it.copy(activeTab = JellyfinTab.MOVIES, isLoading = true, errorMessage = null) }
                viewModelScope.launch {
                    runCatching { apiClient.getItems(parentId = view.id, recursive = true, limit = 150) }
                        .onSuccess { items -> _uiState.update { it.copy(movies = items, isLoading = false) } }
                        .onFailure { err ->
                            _uiState.update { it.copy(isLoading = false, errorMessage = UserFriendlyErrorMapper.map(err)) }
                        }
                }
            }
        }
    }

    fun openItem(item: JellyfinMediaItem) {
        when {
            item.isSeries -> openSeries(item)
            item.isSeason -> {
                val series = _uiState.value.drillSeries ?: return
                openSeason(series, item)
            }
            item.isCollection -> openCollection(item)
            else -> playItem(item)
        }
    }

    private fun openSeries(series: JellyfinMediaItem) {
        _uiState.update {
            it.copy(
                activeTab = JellyfinTab.SERIES,
                drillSeries = series,
                drillSeasons = emptyList(),
                drillSelectedSeason = null,
                drillEpisodes = emptyList(),
                isLoading = true,
                errorMessage = null
            )
        }
        viewModelScope.launch {
            try {
                val seasons = apiClient.getSeasons(series.id)
                val firstSeason = seasons.firstOrNull()
                val episodes = if (firstSeason != null) {
                    runCatching { apiClient.getEpisodes(series.id, firstSeason.id) }.getOrDefault(emptyList())
                } else {
                    runCatching { apiClient.getEpisodes(series.id, null) }.getOrDefault(emptyList())
                }
                _uiState.update {
                    it.copy(
                        drillSeasons = seasons,
                        drillSelectedSeason = firstSeason,
                        drillEpisodes = episodes,
                        isLoading = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update { it.copy(isLoading = false, errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun openSeason(series: JellyfinMediaItem, season: JellyfinMediaItem) {
        _uiState.update { it.copy(drillSelectedSeason = season, isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            runCatching { apiClient.getEpisodes(series.id, season.id) }
                .onSuccess { eps -> _uiState.update { it.copy(drillEpisodes = eps, isLoading = false) } }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    private fun openCollection(collection: JellyfinMediaItem) {
        _uiState.update {
            it.copy(
                activeTab = JellyfinTab.COLLECTIONS,
                drillCollection = collection,
                drillCollectionItems = emptyList(),
                isLoading = true,
                errorMessage = null
            )
        }
        viewModelScope.launch {
            runCatching { apiClient.getItems(parentId = collection.id, recursive = true, limit = 150) }
                .onSuccess { items -> _uiState.update { it.copy(drillCollectionItems = items, isLoading = false) } }
                .onFailure { err ->
                    _uiState.update { it.copy(isLoading = false, errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    fun playPinned(pinned: JellyfinPinnedItemEntity) {
        val item = JellyfinMediaItem(
            id = pinned.itemId,
            name = pinned.title,
            type = pinned.itemType,
            overview = pinned.overview,
            seriesName = pinned.seriesName,
            seasonNumber = pinned.seasonNumber,
            episodeNumber = pinned.episodeNumber,
            runTimeTicks = pinned.durationTicks,
            playbackPositionTicks = pinned.resumePositionTicks,
            isPlayed = pinned.isPlayed,
            primaryImageTag = pinned.imageTag
        )
        playItem(item)
    }

    fun playItem(item: JellyfinMediaItem) {
        val override = _uiState.value.selectedQualityOverride
        val msId = item.mediaSources.firstOrNull()?.id
        val jfUri = Uri.parse(
            JellyfinUriCodec.buildVideoUri(
                itemId = item.id,
                mediaSourceId = msId,
                maxBitrateMbps = override?.bitrateMbps,
                maxResolutionHeight = override?.height
            )
        )
        val resumeMs = if (item.isLiveTvChannel || item.isPlayed) 0L else item.resumePositionMs
        _uiState.update {
            it.copy(
                activeItem = item,
                activePlan = null,
                selectedAudioIndex = null,
                selectedSubtitleIndex = null,
                errorMessage = null
            )
        }
        hybridPlayer.reloadJellyfinStream(
            uri = jfUri,
            startPositionMs = resumeMs,
            autoPlay = true,
            forceHlsTranscode = override != null || item.isLiveTvChannel,
            overrideMaxBitrateMbps = override?.bitrateMbps,
            overrideMaxResolutionHeight = override?.height,
            isLiveTv = item.isLiveTvChannel
        )
        startProgressTicker()
        viewModelScope.launch {
            runCatching { apiClient.getItemDetails(item.id) }.getOrNull()?.let { enriched ->
                _uiState.update { cur ->
                    if (cur.activeItem?.id == enriched.id) cur.copy(activeItem = enriched) else cur
                }
            }
        }
    }

    fun closePlayer() {
        val item = _uiState.value.activeItem
        val plan = lastReportedPlan ?: _uiState.value.activePlan
        val posMs = hybridPlayer.state.value.positionMs
        val durMs = hybridPlayer.state.value.durationMs.takeIf { it > 0L } ?: (item?.durationMs ?: 0L)
        progressTickJob?.cancel()
        progressTickJob = null
        hybridPlayer.releaseVideoDecoderAndStop()
        _uiState.update {
            it.copy(
                activeItem = null,
                activePlan = null,
                showQualitySheet = false,
                showTracksSheet = false,
                showCastSheet = false
            )
        }
        if (item != null && !item.isLiveTvChannel && plan != null) {
            viewModelScope.launch {
                progressSyncManager.onPlaybackStopped(
                    itemId = item.id,
                    mediaSourceId = plan.mediaSourceId,
                    playSessionId = plan.playSessionId,
                    positionMs = posMs,
                    durationMs = durMs,
                    playMethod = plan.mode.playMethod
                )
                if (plan.mode.playMethod == "Transcode") {
                    apiClient.stopActiveEncodings(plan.playSessionId)
                }
            }
        }
    }

    fun releaseForBackgroundAudioHandoff(): Pair<Uri, Long>? {
        val item = _uiState.value.activeItem ?: return null
        val posMs = hybridPlayer.state.value.positionMs
        val uri = Uri.parse(
            JellyfinUriCodec.buildVideoUri(
                itemId = item.id,
                mediaSourceId = _uiState.value.activePlan?.mediaSourceId ?: item.mediaSources.firstOrNull()?.id,
                audioStreamIndex = _uiState.value.selectedAudioIndex
            )
        )
        closePlayer()
        return uri to posMs
    }

    fun setQualitySheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showQualitySheet = visible) }
    }

    fun setTracksSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showTracksSheet = visible) }
    }

    fun setCastSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showCastSheet = visible) }
    }

    fun selectQuality(preset: JellyfinQualityPreset?) {
        _uiState.update { it.copy(selectedQualityOverride = preset, showQualitySheet = false) }
        val item = _uiState.value.activeItem ?: return
        val curPos = hybridPlayer.state.value.positionMs
        val jfUri = Uri.parse(
            JellyfinUriCodec.buildVideoUri(
                itemId = item.id,
                mediaSourceId = _uiState.value.activePlan?.mediaSourceId,
                audioStreamIndex = _uiState.value.selectedAudioIndex,
                subtitleStreamIndex = _uiState.value.selectedSubtitleIndex,
                maxBitrateMbps = preset?.bitrateMbps,
                maxResolutionHeight = preset?.height
            )
        )
        hybridPlayer.reloadJellyfinStream(
            uri = jfUri,
            startPositionMs = curPos,
            autoPlay = true,
            forceHlsTranscode = preset != null || item.isLiveTvChannel,
            overrideMaxBitrateMbps = preset?.bitrateMbps,
            overrideMaxResolutionHeight = preset?.height,
            overrideAudioStreamIndex = _uiState.value.selectedAudioIndex,
            overrideSubtitleStreamIndex = _uiState.value.selectedSubtitleIndex,
            isLiveTv = item.isLiveTvChannel
        )
    }

    fun selectAudioStream(streamIndex: Int) {
        _uiState.update { it.copy(selectedAudioIndex = streamIndex, showTracksSheet = false) }
        reloadActiveWithTracks(audioIndex = streamIndex, subtitleIndex = _uiState.value.selectedSubtitleIndex)
    }

    fun selectSubtitleStream(streamIndex: Int?) {
        _uiState.update { it.copy(selectedSubtitleIndex = streamIndex, showTracksSheet = false) }
        reloadActiveWithTracks(audioIndex = _uiState.value.selectedAudioIndex, subtitleIndex = streamIndex)
    }

    private fun reloadActiveWithTracks(audioIndex: Int?, subtitleIndex: Int?) {
        val item = _uiState.value.activeItem ?: return
        val preset = _uiState.value.selectedQualityOverride
        val curPos = hybridPlayer.state.value.positionMs
        val jfUri = Uri.parse(
            JellyfinUriCodec.buildVideoUri(
                itemId = item.id,
                mediaSourceId = _uiState.value.activePlan?.mediaSourceId,
                audioStreamIndex = audioIndex,
                subtitleStreamIndex = subtitleIndex,
                maxBitrateMbps = preset?.bitrateMbps,
                maxResolutionHeight = preset?.height
            )
        )
        hybridPlayer.reloadJellyfinStream(
            uri = jfUri,
            startPositionMs = curPos,
            autoPlay = true,
            forceHlsTranscode = preset != null || item.isLiveTvChannel,
            overrideMaxBitrateMbps = preset?.bitrateMbps,
            overrideMaxResolutionHeight = preset?.height,
            overrideAudioStreamIndex = audioIndex,
            overrideSubtitleStreamIndex = subtitleIndex,
            isLiveTv = item.isLiveTvChannel
        )
    }

    fun togglePlayPause() = hybridPlayer.togglePlayPause()

    fun seekTo(positionMs: Long) = hybridPlayer.seekTo(positionMs)

    fun seekDeltaMs(deltaMs: Long) {
        val cur = hybridPlayer.state.value.positionMs
        val dur = hybridPlayer.state.value.durationMs
        val target = (cur + deltaMs).coerceAtLeast(0L).let { if (dur > 0L) it.coerceAtMost(dur) else it }
        hybridPlayer.seekTo(target)
    }

    fun pinOffline(item: JellyfinMediaItem) {
        viewModelScope.launch {
            runCatching { offlineManager.enqueuePinOffline(item) }
                .onSuccess { queued ->
                    if (queued) {
                        _events.emit(
                            JellyfinUiEvent.ShowMessage(
                                UiText.StringResource(R.string.jellyfin_scr_pin_queued, item.name)
                            )
                        )
                    }
                }
                .onFailure { err ->
                    _events.emit(JellyfinUiEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
                }
        }
    }

    fun unpinOffline(itemId: String, title: String) {
        viewModelScope.launch {
            runCatching { offlineManager.unpinItem(itemId) }
                .onSuccess {
                    _events.emit(
                        JellyfinUiEvent.ShowMessage(
                            UiText.StringResource(R.string.jellyfin_scr_status_unpin_ok, title)
                        )
                    )
                }
                .onFailure { err ->
                    _events.emit(JellyfinUiEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
                }
        }
    }

    fun downloadToGallery(item: JellyfinMediaItem) {
        viewModelScope.launch {
            runCatching { offlineManager.enqueueDownloadToGallery(item) }
                .onSuccess { queued ->
                    if (queued) {
                        _events.emit(
                            JellyfinUiEvent.ShowMessage(
                                UiText.StringResource(R.string.jellyfin_scr_export_queued, item.name)
                            )
                        )
                    }
                }
                .onFailure { err ->
                    _events.emit(JellyfinUiEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
                }
        }
    }

    fun togglePlayed(item: JellyfinMediaItem) {
        val targetPlayed = !item.isPlayed
        viewModelScope.launch {
            progressSyncManager.setItemPlayed(item.id, targetPlayed)
            _uiState.update { cur ->
                val updatedActive = if (cur.activeItem?.id == item.id) cur.activeItem.copy(isPlayed = targetPlayed) else cur.activeItem
                cur.copy(
                    activeItem = updatedActive,
                    continueWatching = cur.continueWatching.map { if (it.id == item.id) it.copy(isPlayed = targetPlayed) else it },
                    nextUp = cur.nextUp.map { if (it.id == item.id) it.copy(isPlayed = targetPlayed) else it },
                    movies = cur.movies.map { if (it.id == item.id) it.copy(isPlayed = targetPlayed) else it },
                    drillEpisodes = cur.drillEpisodes.map { if (it.id == item.id) it.copy(isPlayed = targetPlayed) else it }
                )
            }
        }
    }

    fun flushPendingSync() {
        viewModelScope.launch {
            val flushed = runCatching { progressSyncManager.flushPendingQueue() }.getOrDefault(0)
            if (flushed > 0) {
                _events.emit(
                    JellyfinUiEvent.ShowMessage(
                        UiText.StringResource(R.string.jellyfin_scr_sync_flushed, flushed)
                    )
                )
            }
        }
    }

    fun clearOfflineCache() {
        viewModelScope.launch {
            runCatching { offlineManager.clearPinnedCache() }
                .onSuccess {
                    _events.emit(
                        JellyfinUiEvent.ShowMessage(UiText.StringResource(R.string.jellyfin_scr_cache_cleared))
                    )
                }
                .onFailure { err ->
                    _events.emit(JellyfinUiEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
                }
        }
    }

    fun buildCastSpecForActive(): DlnaCastMediaSpec? {
        val item = _uiState.value.activeItem ?: return null
        val plan = _uiState.value.activePlan
        val uriStr = JellyfinUriCodec.buildVideoUri(
            itemId = item.id,
            mediaSourceId = plan?.mediaSourceId ?: item.mediaSources.firstOrNull()?.id,
            audioStreamIndex = _uiState.value.selectedAudioIndex,
            subtitleStreamIndex = _uiState.value.selectedSubtitleIndex
        )
        val ext = item.mediaSources.firstOrNull()?.container?.lowercase()?.ifBlank { "mp4" } ?: "mp4"
        return DlnaCastMediaSpec(
            title = item.name,
            mimeType = "video/$ext",
            isVideo = true,
            sourceUri = uriStr,
            displayFileName = "${item.name.take(48).replace(Regex("[^A-Za-z0-9._-]"), "_")}.$ext",
            artistOrSubtitle = item.displaySubtitle,
            durationMs = hybridPlayer.state.value.durationMs.takeIf { it > 0L } ?: item.durationMs,
            startPositionMs = hybridPlayer.state.value.positionMs,
            sizeBytes = item.mediaSources.firstOrNull()?.sizeBytes ?: 0L
        )
    }

    private fun startProgressTicker() {
        progressTickJob?.cancel()
        progressTickJob = viewModelScope.launch {
            hybridPlayer.state
                .map { it.isPlaying }
                .distinctUntilChanged()
                .collectLatest { playing ->
                    if (playing) {
                        while (isActive) {
                            delay(10_000L)
                            val item = _uiState.value.activeItem ?: continue
                            if (item.isLiveTvChannel) continue
                            val plan = lastReportedPlan ?: _uiState.value.activePlan ?: continue
                            val pState = hybridPlayer.state.value
                            progressSyncManager.onPlaybackProgress(
                                itemId = item.id,
                                mediaSourceId = plan.mediaSourceId,
                                playSessionId = plan.playSessionId,
                                positionMs = pState.positionMs,
                                playMethod = plan.mode.playMethod,
                                isPaused = false
                            )
                        }
                    } else {
                        val item = _uiState.value.activeItem ?: return@collectLatest
                        if (item.isLiveTvChannel) return@collectLatest
                        val plan = lastReportedPlan ?: _uiState.value.activePlan ?: return@collectLatest
                        val pState = hybridPlayer.state.value
                        progressSyncManager.onPlaybackProgress(
                            itemId = item.id,
                            mediaSourceId = plan.mediaSourceId,
                            playSessionId = plan.playSessionId,
                            positionMs = pState.positionMs,
                            playMethod = plan.mode.playMethod,
                            isPaused = true
                        )
                    }
                }
        }
    }

    override fun onCleared() {
        progressTickJob?.cancel()
        val item = _uiState.value.activeItem
        val plan = lastReportedPlan
        if (item != null && !item.isLiveTvChannel && plan != null) {
            val pos = hybridPlayer.state.value.positionMs
            val dur = hybridPlayer.state.value.durationMs
            // Best-effort non-blocking cleanup on global scope avoided; HybridMediaPlayer release closes decoders.
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching {
                    progressSyncManager.onPlaybackStopped(
                        itemId = item.id,
                        mediaSourceId = plan.mediaSourceId,
                        playSessionId = plan.playSessionId,
                        positionMs = pos,
                        durationMs = dur,
                        playMethod = plan.mode.playMethod
                    )
                    if (plan.mode.playMethod == "Transcode") {
                        apiClient.stopActiveEncodings(plan.playSessionId)
                    }
                }
            }
        }
        hybridPlayer.release()
        super.onCleared()
    }

    companion object {
        fun factory(
            context: Context,
            apiClient: JellyfinApiClient,
            offlineManager: JellyfinOfflineDownloadManager,
            progressSyncManager: JellyfinProgressSyncManager,
            streamFactory: JellyfinMedia3StreamFactory,
            configRepository: ServerConfigRepository,
            endpointResolver: TwoTierEndpointResolver,
            settingsPreferences: AppSettingsPreferences,
            initialTab: JellyfinTab = JellyfinTab.HOME
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                JellyfinBrowserViewModel(
                    context = context,
                    apiClient = apiClient,
                    offlineManager = offlineManager,
                    progressSyncManager = progressSyncManager,
                    streamFactory = streamFactory,
                    configRepository = configRepository,
                    endpointResolver = endpointResolver,
                    settingsPreferences = settingsPreferences,
                    initialTab = initialTab
                ) as T
        }
    }
}
