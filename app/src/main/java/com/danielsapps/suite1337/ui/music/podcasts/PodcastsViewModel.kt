package com.danielsapps.suite1337.ui.music.podcasts

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.music.podcasts.GpodderJsonCodec
import com.danielsapps.suite1337.core.music.podcasts.GpodderSyncEngine
import com.danielsapps.suite1337.core.music.podcasts.PodcastChapter
import com.danielsapps.suite1337.core.music.podcasts.PodcastDirectoryResult
import com.danielsapps.suite1337.core.music.podcasts.PodcastFeedClient
import com.danielsapps.suite1337.core.music.podcasts.PodcastRepository
import com.danielsapps.suite1337.core.music.podcasts.PodcastTranscriptCue
import com.danielsapps.suite1337.core.music.podcasts.PodcastWorkScheduler
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.MediaChapter
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.PodcastEpisodeEntity
import com.danielsapps.suite1337.data.local.PodcastShowEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class PodcastsTab {
    SHOWS,
    EPISODES,
    DOWNLOADS,
    DISCOVER;

    companion object {
        fun fromArg(raw: String?): PodcastsTab =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SHOWS
    }
}

data class PodcastsUiState(
    val activeTab: PodcastsTab = PodcastsTab.SHOWS,
    val shows: List<PodcastShowEntity> = emptyList(),
    val episodes: List<PodcastEpisodeEntity> = emptyList(),
    val downloads: List<PodcastEpisodeEntity> = emptyList(),
    val selectedShow: PodcastShowEntity? = null,
    val selectedShowEpisodes: List<PodcastEpisodeEntity> = emptyList(),
    val detailEpisode: PodcastEpisodeEntity? = null,
    val detailChapters: List<PodcastChapter> = emptyList(),
    val detailTranscript: List<PodcastTranscriptCue> = emptyList(),
    val isLoadingTranscript: Boolean = false,
    val directoryQuery: String = "",
    val directoryResults: List<PodcastDirectoryResult> = emptyList(),
    val isSearchingDirectory: Boolean = false,
    val isRefreshing: Boolean = false,
    val pendingSyncCount: Int = 0,
    val settings: AppSettings = AppSettings(),
    val gpodderConfig: RemoteServiceConfig = RemoteServiceConfig(RemoteServiceId.GPODDER),
    val nextcloudConfig: RemoteServiceConfig = RemoteServiceConfig(RemoteServiceId.NEXTCLOUD),
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null
)

class PodcastsViewModel(
    private val context: Context,
    private val repository: PodcastRepository,
    private val feedClient: PodcastFeedClient,
    private val gpodderSyncEngine: GpodderSyncEngine,
    private val configRepository: ServerConfigRepository,
    private val settingsPreferences: AppSettingsPreferences,
    private val exportDestinationManager: ExportDestinationManager,
    private val audioSessionController: FolderAudioSessionController,
    initialTab: PodcastsTab = PodcastsTab.SHOWS
) : ViewModel() {

    private val appContext = context.applicationContext
    private val _uiState = MutableStateFlow(PodcastsUiState(activeTab = initialTab))
    val uiState: StateFlow<PodcastsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.observeShows().collect { list ->
                _uiState.update { cur ->
                    val refreshedSelected = cur.selectedShow?.let { sel ->
                        list.firstOrNull { it.feedUrl == sel.feedUrl }
                    }
                    cur.copy(shows = list, selectedShow = refreshedSelected)
                }
            }
        }
        viewModelScope.launch {
            repository.observeRecentEpisodes().collect { list ->
                _uiState.update { it.copy(episodes = list) }
            }
        }
        viewModelScope.launch {
            repository.observeDownloadedEpisodes().collect { list ->
                _uiState.update { it.copy(downloads = list) }
            }
        }
        viewModelScope.launch {
            repository.observePendingSyncCount().collect { cnt ->
                _uiState.update { it.copy(pendingSyncCount = cnt) }
            }
        }
        viewModelScope.launch {
            settingsPreferences.settingsFlow.collect { s ->
                _uiState.update { it.copy(settings = s) }
            }
        }
        viewModelScope.launch {
            configRepository.configsFlow.collect { map ->
                _uiState.update {
                    it.copy(
                        gpodderConfig = map[RemoteServiceId.GPODDER] ?: RemoteServiceConfig(RemoteServiceId.GPODDER),
                        nextcloudConfig = map[RemoteServiceId.NEXTCLOUD] ?: RemoteServiceConfig(RemoteServiceId.NEXTCLOUD)
                    )
                }
            }
        }
    }

    fun selectTab(tab: PodcastsTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun subscribeByUrl(rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            try {
                val show = repository.subscribeByUrl(url)
                resyncWorkSchedule()
                _uiState.update {
                    it.copy(statusMessage = UiText.StringResource(R.string.podcast_status_subscribed, show.title))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun unsubscribe(show: PodcastShowEntity) {
        viewModelScope.launch {
            repository.unsubscribe(show.feedUrl)
            resyncWorkSchedule()
            _uiState.update {
                it.copy(
                    selectedShow = if (it.selectedShow?.feedUrl == show.feedUrl) null else it.selectedShow,
                    statusMessage = UiText.StringResource(R.string.podcast_status_unsubscribed, show.title)
                )
            }
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            try {
                val refreshed = repository.refreshAllShows()
                repository.prunePlayedDownloads()
                _uiState.update {
                    it.copy(statusMessage = UiText.StringResource(R.string.podcast_status_refreshed, refreshed))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun importOpmlFromUri(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            try {
                val count = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    repository.importOpml(stream)
                } ?: throw IllegalStateException("Could not open selected OPML file.")
                resyncWorkSchedule()
                _uiState.update {
                    it.copy(statusMessage = UiText.StringResource(R.string.podcast_status_opml_imported, count))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(errorMessage = UserFriendlyErrorMapper.map(t))
                }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun exportOpml() {
        viewModelScope.launch {
            try {
                val xml = repository.exportOpmlXml()
                val showsCount = _uiState.value.shows.size
                val fileName = "podcasts_subscriptions.opml"
                val tmp = File.createTempFile("podcasts_opml_", ".opml", appContext.cacheDir)
                try {
                    tmp.writeText(xml, Charsets.UTF_8)
                    exportDestinationManager.exportFile(
                        sourceFile = tmp,
                        extension = "opml",
                        mimeType = "text/x-opml",
                        filenameContext = ExportFilenameContext(
                            originalName = "podcasts_subscriptions",
                            tool = "opml"
                        ),
                        useDirectDisplayName = fileName,
                        notifyCompletionHooks = false
                    )
                } finally {
                    tmp.delete()
                }
                _uiState.update {
                    it.copy(
                        statusMessage = UiText.StringResource(
                            R.string.podcast_status_opml_exported,
                            showsCount,
                            fileName
                        )
                    )
                }
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            }
        }
    }

    fun updateDirectoryQuery(q: String) {
        _uiState.update { it.copy(directoryQuery = q) }
    }

    fun searchDirectory() {
        val q = _uiState.value.directoryQuery.trim()
        if (q.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSearchingDirectory = true, errorMessage = null) }
            try {
                val results = feedClient.searchDirectory(q)
                _uiState.update { it.copy(directoryResults = results) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            } finally {
                _uiState.update { it.copy(isSearchingDirectory = false) }
            }
        }
    }

    fun openShowDetail(show: PodcastShowEntity) {
        _uiState.update { it.copy(selectedShow = show, selectedShowEpisodes = emptyList()) }
        viewModelScope.launch {
            repository.observeEpisodesForShow(show.feedUrl).collect { eps ->
                if (_uiState.value.selectedShow?.feedUrl == show.feedUrl) {
                    _uiState.update { it.copy(selectedShowEpisodes = eps) }
                }
            }
        }
    }

    fun dismissShowDetail() {
        _uiState.update { it.copy(selectedShow = null, selectedShowEpisodes = emptyList()) }
    }

    fun updateShowPlaybackPrefs(show: PodcastShowEntity, speed: Float, skipSilence: Boolean) {
        viewModelScope.launch {
            repository.updateShowPlaybackPrefs(show.feedUrl, speed, skipSilence)
            val cur = audioSessionController.state.value
            if (cur.bucketId == "podcast:${show.feedUrl}") {
                audioSessionController.setPlaybackSpeed(speed)
                audioSessionController.setSkipSilenceEnabled(skipSilence)
            }
        }
    }

    fun updateShowAutoDownload(show: PodcastShowEntity, autoDownload: Boolean) {
        viewModelScope.launch {
            repository.updateShowDownloadPrefs(show.feedUrl, autoDownload, show.keepEpisodeCount)
            resyncWorkSchedule()
        }
    }

    fun playEpisode(episode: PodcastEpisodeEntity, explicitPositionMs: Long? = null) {
        viewModelScope.launch {
            val show = repository.getShow(episode.feedUrl)
            val localFile = episode.localFilePath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
            val uri = if (localFile != null) Uri.fromFile(localFile) else Uri.parse(episode.enclosureUrl)
            val ext = episode.enclosureUrl.substringBefore('?').substringAfterLast('.', "mp3").lowercase()
            val item = GalleryMediaItem(
                id = "pod:${episode.episodeId}",
                mediaStoreId = null,
                uri = uri,
                displayName = episode.title,
                mimeType = episode.enclosureMimeType,
                extension = ext,
                sizeBytes = localFile?.length() ?: episode.enclosureBytes,
                width = 0,
                height = 0,
                durationMs = episode.durationMs,
                dateModifiedSec = episode.pubDateMs / 1000L,
                dateTakenMs = episode.pubDateMs,
                bucketId = "podcast:${episode.feedUrl}",
                bucketName = show?.title.orEmpty(),
                relativePath = "",
                isVideo = false,
                mediaFamily = com.danielsapps.suite1337.core.media.MediaFamily.AUDIO
            )
            val startPos = explicitPositionMs ?: episode.playedPositionMs.coerceAtLeast(0L)
            val chapters = runCatching { repository.loadEpisodeChapters(episode) }.getOrDefault(emptyList())
            audioSessionController.playTrack(
                track = item,
                explicitStartPositionMs = startPos,
                applySavedResume = false,
                folderTracks = listOf(item),
                folderNameOverride = show?.title ?: episode.title
            )
            audioSessionController.setPlaybackSpeed(show?.playbackSpeed ?: 1.0f)
            audioSessionController.setSkipSilenceEnabled(show?.skipSilence ?: false)
            if (chapters.isNotEmpty()) {
                audioSessionController.overrideCurrentChapters(
                    chapters.mapIndexed { idx, ch ->
                        MediaChapter(idx + 1, ch.title, ch.startMs, ch.endMs)
                    }
                )
            }
        }
    }

    fun openEpisodeNotes(episode: PodcastEpisodeEntity) {
        _uiState.update {
            it.copy(detailEpisode = episode, detailChapters = emptyList(), detailTranscript = emptyList())
        }
        viewModelScope.launch {
            val ch = runCatching { repository.loadEpisodeChapters(episode) }.getOrDefault(emptyList())
            if (_uiState.value.detailEpisode?.episodeId == episode.episodeId) {
                _uiState.update { it.copy(detailChapters = ch) }
            }
        }
    }

    fun loadTranscript(episode: PodcastEpisodeEntity) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingTranscript = true) }
            try {
                val cues = repository.loadEpisodeTranscript(episode)
                if (_uiState.value.detailEpisode?.episodeId == episode.episodeId) {
                    _uiState.update { it.copy(detailTranscript = cues) }
                }
            } finally {
                _uiState.update { it.copy(isLoadingTranscript = false) }
            }
        }
    }

    fun dismissEpisodeNotes() {
        _uiState.update { it.copy(detailEpisode = null, detailChapters = emptyList(), detailTranscript = emptyList()) }
    }

    fun downloadEpisode(episode: PodcastEpisodeEntity) {
        viewModelScope.launch {
            try {
                repository.downloadEpisode(episode)
                _uiState.update {
                    it.copy(statusMessage = UiText.StringResource(R.string.podcast_status_downloaded, episode.title))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            }
        }
    }

    fun removeEpisodeDownload(episode: PodcastEpisodeEntity) {
        viewModelScope.launch {
            repository.removeEpisodeDownload(episode)
            _uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.podcast_status_download_removed, episode.title))
            }
        }
    }

    fun markEpisodePlayed(episode: PodcastEpisodeEntity, played: Boolean) {
        viewModelScope.launch {
            repository.markEpisodePlayed(episode, played)
        }
    }

    fun setAutoDownloadOnWifi(enabled: Boolean) = viewModelScope.launch {
        settingsPreferences.setPodcastAutoDownloadOnWifi(enabled)
        resyncWorkSchedule()
    }

    fun setAutoDownloadRequiresCharging(enabled: Boolean) = viewModelScope.launch {
        settingsPreferences.setPodcastAutoDownloadRequiresCharging(enabled)
        resyncWorkSchedule()
    }

    fun setPrunePlayedAfterHours(hours: Int) = viewModelScope.launch {
        settingsPreferences.setPodcastPrunePlayedAfterHours(hours)
        if (hours != 0) repository.prunePlayedDownloads()
    }

    fun setRefreshIntervalHours(hours: Int) = viewModelScope.launch {
        settingsPreferences.setPodcastRefreshIntervalHours(hours)
        resyncWorkSchedule()
    }

    fun saveGpodderConfig(config: RemoteServiceConfig) = viewModelScope.launch {
        configRepository.saveConfig(config)
        _uiState.update {
            it.copy(statusMessage = UiText.StringResource(R.string.podcast_status_gpodder_saved))
        }
    }

    fun clearGpodderConfig() = viewModelScope.launch {
        configRepository.clearCredentials(RemoteServiceId.GPODDER)
        _uiState.update {
            it.copy(statusMessage = UiText.StringResource(R.string.podcast_status_gpodder_disconnected))
        }
    }

    fun prefillFromNextcloud(): RemoteServiceConfig? {
        val nc = _uiState.value.nextcloudConfig
        if (!nc.hasSavedCredentials) return null
        return _uiState.value.gpodderConfig.copy(
            isEnabled = true,
            podcastSyncProvider = GpodderJsonCodec.PROVIDER_NEXTCLOUD,
            tier1LocalUrl = nc.tier1LocalUrl,
            tier2HostedUrl = nc.tier2HostedUrl,
            username = nc.username,
            password = nc.effectiveNextcloudSecret,
            pinnedHostFingerprint = nc.pinnedHostFingerprint
        ).also {
            _uiState.update { s ->
                s.copy(statusMessage = UiText.StringResource(R.string.podcast_status_nextcloud_prefilled))
            }
        }
    }

    fun syncGpodderNow() = viewModelScope.launch {
        _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
        try {
            val report = gpodderSyncEngine.syncNow()
            _uiState.update {
                it.copy(
                    statusMessage = UiText.StringResource(
                        R.string.podcast_status_gpodder_synced,
                        report.addedSubscriptions,
                        report.removedSubscriptions,
                        report.updatedEpisodes
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
        } finally {
            _uiState.update { it.copy(isRefreshing = false) }
        }
    }

    private suspend fun resyncWorkSchedule() {
        val s = settingsPreferences.awaitLoadedSettings()
        val hasSubs = _uiState.value.shows.isNotEmpty()
        PodcastWorkScheduler.syncPeriodicSchedule(
            context = appContext,
            enabled = hasSubs && s.podcastRefreshIntervalHours > 0,
            intervalHours = s.podcastRefreshIntervalHours,
            allowMobileData = s.allowMobileDataTransfers && !s.podcastAutoDownloadOnWifi,
            requiresCharging = s.podcastAutoDownloadRequiresCharging
        )
    }

    fun clearMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    companion object {
        fun factory(
            context: Context,
            repository: PodcastRepository,
            feedClient: PodcastFeedClient,
            gpodderSyncEngine: GpodderSyncEngine,
            configRepository: ServerConfigRepository,
            settingsPreferences: AppSettingsPreferences,
            exportDestinationManager: ExportDestinationManager,
            audioSessionController: FolderAudioSessionController,
            initialTab: PodcastsTab = PodcastsTab.SHOWS
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PodcastsViewModel(
                    context = context,
                    repository = repository,
                    feedClient = feedClient,
                    gpodderSyncEngine = gpodderSyncEngine,
                    configRepository = configRepository,
                    settingsPreferences = settingsPreferences,
                    exportDestinationManager = exportDestinationManager,
                    audioSessionController = audioSessionController,
                    initialTab = initialTab
                ) as T
        }
    }
}
