package com.danielsapps.suite1337.ui.remote.navidrome

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.music.library.toGalleryMediaItem
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAlbum
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeApiClient
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthLockoutState
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCacheStats
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeGenre
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeInteractionSyncManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeOfflineCacheManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromePlaylistMutationResult
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeProtocol
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSearchResult
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSong
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSyncEngine
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSyncEngine.Companion.toMusicTrackEntity
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.NavidromeDao
import com.danielsapps.suite1337.data.local.NavidromePendingActionEntity
import com.danielsapps.suite1337.data.local.NavidromePinnedTrackEntity
import com.danielsapps.suite1337.data.local.NavidromePlaylistEntity
import com.danielsapps.suite1337.data.local.NavidromeRadioStationEntity
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class NavidromeTab(val labelRes: Int) {
    LIBRARY(R.string.navidrome_tab_library),
    PLAYLISTS(R.string.navidrome_tab_playlists),
    RADIO(R.string.navidrome_tab_radio),
    PINNED(R.string.navidrome_tab_pinned);

    companion object {
        fun fromArg(raw: String?): NavidromeTab =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: LIBRARY
    }
}

enum class NavidromeAlbumListType(val apiType: String, val labelRes: Int) {
    NEWEST("newest", R.string.navidrome_sort_newest),
    STARRED("starred", R.string.navidrome_sort_starred),
    FREQUENT("frequent", R.string.navidrome_sort_frequent),
    ALPHABETICAL("alphabeticalByName", R.string.navidrome_sort_alpha)
}

data class NavidromeBrowserUiState(
    val activeTab: NavidromeTab = NavidromeTab.LIBRARY,
    val isConfigured: Boolean = false,
    val endpointSnapshot: EndpointResolutionSnapshot = EndpointResolutionSnapshot(RemoteServiceId.NAVIDROME),
    val lockoutState: NavidromeAuthLockoutState = NavidromeAuthLockoutState(),
    val isBusy: Boolean = false,
    val isSyncing: Boolean = false,
    val albumListType: NavidromeAlbumListType = NavidromeAlbumListType.NEWEST,
    val searchQuery: String = "",
    val selectedGenre: String? = null,
    val genres: List<NavidromeGenre> = emptyList(),
    val albums: List<NavidromeAlbum> = emptyList(),
    val searchResult: NavidromeSearchResult? = null,
    val selectedAlbum: NavidromeAlbum? = null,
    val selectedAlbumSongs: List<NavidromeSong> = emptyList(),
    val playlists: List<NavidromePlaylistEntity> = emptyList(),
    val selectedPlaylist: NavidromePlaylistEntity? = null,
    val selectedPlaylistSongs: List<NavidromeSong> = emptyList(),
    val radioStations: List<NavidromeRadioStationEntity> = emptyList(),
    val pinnedTracks: List<NavidromePinnedTrackEntity> = emptyList(),
    val cacheStats: NavidromeCacheStats = NavidromeCacheStats(),
    val pendingQueueCount: Int = 0,
    val statusMessage: UiText? = null
)

class NavidromeBrowserViewModel(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val apiClient: NavidromeApiClient,
    private val syncEngine: NavidromeSyncEngine,
    private val interactionSyncManager: NavidromeInteractionSyncManager,
    private val offlineCacheManager: NavidromeOfflineCacheManager,
    private val navidromeDao: NavidromeDao,
    private val musicLibraryDao: MusicLibraryDao,
    private val audioSessionController: FolderAudioSessionController,
    initialTab: NavidromeTab = NavidromeTab.LIBRARY,
    private val serverId: String = NavidromeProtocol.DEFAULT_SERVER_ID
) : ViewModel() {

    private val _uiState = MutableStateFlow(NavidromeBrowserUiState(activeTab = initialTab))
    val uiState: StateFlow<NavidromeBrowserUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            serverConfigRepository.configsFlow.collect { map ->
                val cfg = map[RemoteServiceId.NAVIDROME] ?: RemoteServiceConfig(RemoteServiceId.NAVIDROME)
                _uiState.update { it.copy(isConfigured = cfg.isEnabled && cfg.hasSavedCredentials) }
            }
        }
        viewModelScope.launch {
            endpointResolver.statesFlow.collect { snaps ->
                snaps[RemoteServiceId.NAVIDROME]?.let { snap ->
                    _uiState.update { it.copy(endpointSnapshot = snap) }
                }
            }
        }
        viewModelScope.launch {
            apiClient.circuitBreaker.state.collect { lockout ->
                _uiState.update { it.copy(lockoutState = lockout) }
            }
        }
        viewModelScope.launch {
            interactionSyncManager.observePendingCount().collect { count ->
                _uiState.update { it.copy(pendingQueueCount = count) }
            }
        }
        viewModelScope.launch {
            navidromeDao.observePlaylists(serverId).collect { lists ->
                _uiState.update { cur ->
                    val updatedSelected = cur.selectedPlaylist?.let { sel ->
                        lists.firstOrNull { it.remotePlaylistId == sel.remotePlaylistId }
                    }
                    cur.copy(playlists = lists, selectedPlaylist = updatedSelected)
                }
            }
        }
        viewModelScope.launch {
            navidromeDao.observeRadioStations(serverId).collect { stations ->
                _uiState.update { it.copy(radioStations = stations) }
            }
        }
        viewModelScope.launch {
            offlineCacheManager.observePinnedTracks().collect { pinned ->
                val stats = runCatching { offlineCacheManager.getCacheStats() }.getOrDefault(NavidromeCacheStats())
                _uiState.update { it.copy(pinnedTracks = pinned, cacheStats = stats) }
            }
        }
        refreshActiveTab()
    }

    fun selectTab(tab: NavidromeTab) {
        _uiState.update { it.copy(activeTab = tab, selectedAlbum = null, selectedPlaylist = null) }
        refreshActiveTab()
    }

    fun selectAlbumListType(type: NavidromeAlbumListType) {
        _uiState.update { it.copy(albumListType = type, selectedGenre = null, searchResult = null, searchQuery = "") }
        loadAlbums()
    }

    fun selectGenre(genre: String?) {
        _uiState.update { it.copy(selectedGenre = genre, searchResult = null, searchQuery = "") }
        loadAlbums()
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        if (query.isBlank()) {
            _uiState.update { it.copy(searchResult = null) }
        }
    }

    fun submitSearch() {
        val q = _uiState.value.searchQuery.trim()
        if (q.isEmpty()) {
            _uiState.update { it.copy(searchResult = null) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val cfg = serverConfigRepository.getConfig(RemoteServiceId.NAVIDROME)
                val res = apiClient.search3(query = q, musicFolderId = cfg.navidromeMusicFolderId)
                _uiState.update { it.copy(searchResult = res, selectedAlbum = null) }
            } catch (err: Throwable) {
                postError(err)
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun clearSearch() {
        _uiState.update { it.copy(searchQuery = "", searchResult = null) }
    }

    fun refreshActiveTab() {
        if (!_uiState.value.isConfigured || _uiState.value.lockoutState.isTripped) return
        when (_uiState.value.activeTab) {
            NavidromeTab.LIBRARY -> {
                loadGenres()
                loadAlbums()
            }
            NavidromeTab.PLAYLISTS -> {
                viewModelScope.launch {
                    runCatching { syncEngine.syncPlaylists() }.onFailure(::postError)
                }
            }
            NavidromeTab.RADIO -> {
                viewModelScope.launch {
                    runCatching { syncEngine.syncRadioStations() }.onFailure(::postError)
                }
            }
            NavidromeTab.PINNED -> {
                viewModelScope.launch {
                    val stats = runCatching { offlineCacheManager.getCacheStats() }
                        .getOrDefault(NavidromeCacheStats())
                    _uiState.update { it.copy(cacheStats = stats) }
                }
            }
        }
    }

    fun manualRetryAuth() {
        viewModelScope.launch {
            apiClient.circuitBreaker.resetForManualRetry()
            _uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_retrying_auth))
            }
            runCatching {
                apiClient.verifyConnectionAndCapabilities()
                offlineCacheManager.publishQuotaToMonitor()
                interactionSyncManager.flushPendingQueue()
                refreshActiveTab()
            }.onFailure(::postError)
        }
    }

    fun syncFullCatalog() {
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true) }
            try {
                val summary = syncEngine.syncCatalog()
                _uiState.update {
                    it.copy(
                        statusMessage = UiText.StringResource(
                            R.string.navidrome_status_synced,
                            summary.albumsCount,
                            summary.tracksCount
                        )
                    )
                }
                loadGenres()
                loadAlbums()
            } catch (err: Throwable) {
                postError(err)
            } finally {
                _uiState.update { it.copy(isSyncing = false) }
            }
        }
    }

    fun flushPendingSync() {
        viewModelScope.launch {
            runCatching { interactionSyncManager.flushPendingQueue() }
                .onSuccess { flushed ->
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_flushed, flushed))
                    }
                }
                .onFailure(::postError)
        }
    }

    fun openAlbum(album: NavidromeAlbum) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, selectedAlbum = album) }
            try {
                val (loadedAlbum, songs) = apiClient.getAlbum(album.id)
                _uiState.update {
                    it.copy(
                        selectedAlbum = loadedAlbum ?: album,
                        selectedAlbumSongs = songs
                    )
                }
            } catch (err: Throwable) {
                postError(err)
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun closeAlbum() {
        _uiState.update { it.copy(selectedAlbum = null, selectedAlbumSongs = emptyList()) }
    }

    fun openPlaylist(playlist: NavidromePlaylistEntity) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, selectedPlaylist = playlist) }
            try {
                val (remote, songs) = apiClient.getPlaylist(playlist.remotePlaylistId)
                _uiState.update {
                    it.copy(
                        selectedPlaylist = playlist.copy(
                            isReadOnlySmartPlaylist = playlist.isReadOnlySmartPlaylist || remote.isReadOnlySmartPlaylist
                        ),
                        selectedPlaylistSongs = songs
                    )
                }
            } catch (err: Throwable) {
                postError(err)
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun closePlaylist() {
        _uiState.update { it.copy(selectedPlaylist = null, selectedPlaylistSongs = emptyList()) }
    }

    fun playSongs(queueId: String, queueName: String, songs: List<NavidromeSong>, startIndex: Int = 0) {
        if (songs.isEmpty()) return
        val entities = songs.map { it.toMusicTrackEntity(serverId = serverId) }
        viewModelScope.launch {
            runCatching { musicLibraryDao.upsertTracksChunked(entities) }
            audioSessionController.playCustomQueue(
                playlistId = queueId,
                queueName = queueName,
                tracks = entities.map { it.toGalleryMediaItem() },
                startIndex = startIndex.coerceIn(0, entities.lastIndex),
                shuffle = false
            )
        }
    }

    fun addSongsToQueue(songs: List<NavidromeSong>, label: String) {
        if (songs.isEmpty()) return
        val entities = songs.map { it.toMusicTrackEntity(serverId = serverId) }
        viewModelScope.launch {
            runCatching { musicLibraryDao.upsertTracksChunked(entities) }
            audioSessionController.addToQueue(entities.map { it.toGalleryMediaItem() }, label)
            _uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.music_status_added_to_queue, label))
            }
        }
    }

    fun startInstantMix(seed: NavidromeSong) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val similar = runCatching { apiClient.getSimilarSongs2(seed.id, count = 40) }.getOrDefault(emptyList())
                val resolved = similar.ifEmpty { apiClient.getTopSongs(seed.artist, count = 40) }
                if (resolved.isEmpty()) {
                    _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_mix_empty)) }
                } else {
                    playSongs("navidrome_mix:${seed.id}", seed.title, resolved, 0)
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_mix_started, resolved.size))
                    }
                }
            } catch (err: Throwable) {
                postError(err)
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun toggleStarSong(song: NavidromeSong) {
        val nextStarred = !song.isStarred
        viewModelScope.launch {
            interactionSyncManager.setStarred(
                targetType = NavidromePendingActionEntity.TARGET_SONG,
                targetId = song.id,
                trackUriOrNull = NavidromeUriCodec.buildTrackUri(serverId, song.id),
                starred = nextStarred
            )
            val updatedMs = if (nextStarred) System.currentTimeMillis() else 0L
            _uiState.update { cur ->
                cur.copy(
                    selectedAlbumSongs = cur.selectedAlbumSongs.map {
                        if (it.id == song.id) it.copy(starredAtMs = updatedMs) else it
                    },
                    selectedPlaylistSongs = cur.selectedPlaylistSongs.map {
                        if (it.id == song.id) it.copy(starredAtMs = updatedMs) else it
                    }
                )
            }
        }
    }

    fun setSongRating(song: NavidromeSong, rating: Int) {
        val clamped = rating.coerceIn(0, 5)
        viewModelScope.launch {
            interactionSyncManager.setRating(
                targetId = song.id,
                trackUriOrNull = NavidromeUriCodec.buildTrackUri(serverId, song.id),
                rating = clamped
            )
            _uiState.update { cur ->
                cur.copy(
                    selectedAlbumSongs = cur.selectedAlbumSongs.map {
                        if (it.id == song.id) it.copy(userRating = clamped) else it
                    },
                    selectedPlaylistSongs = cur.selectedPlaylistSongs.map {
                        if (it.id == song.id) it.copy(userRating = clamped) else it
                    }
                )
            }
        }
    }

    fun pinSongsOffline(songs: List<NavidromeSong>) {
        if (songs.isEmpty()) return
        viewModelScope.launch {
            val entities = songs.map { it.toMusicTrackEntity(serverId = serverId) }
            runCatching {
                musicLibraryDao.upsertTracksChunked(entities)
                offlineCacheManager.enqueuePinOffline(entities)
            }.onSuccess { count ->
                _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_pin_queued, count)) }
            }.onFailure(::postError)
        }
    }

    fun downloadSongsToMusicSuite(songs: List<NavidromeSong>) {
        if (songs.isEmpty()) return
        viewModelScope.launch {
            val entities = songs.map { it.toMusicTrackEntity(serverId = serverId) }
            runCatching {
                musicLibraryDao.upsertTracksChunked(entities)
                offlineCacheManager.enqueueDownloadToMusicSuite(entities)
            }.onSuccess { count ->
                _uiState.update {
                    it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_download_queued, count))
                }
            }.onFailure(::postError)
        }
    }

    fun unpinTrack(row: NavidromePinnedTrackEntity) {
        viewModelScope.launch {
            runCatching { offlineCacheManager.unpinTrack(row.serverId, row.songId) }
                .onSuccess {
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_unpinned, row.title))
                    }
                }
                .onFailure(::postError)
        }
    }

    fun clearPinnedCache() {
        viewModelScope.launch {
            runCatching { offlineCacheManager.clearPinnedCache(serverId) }
                .onSuccess {
                    _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_cache_cleared)) }
                }
                .onFailure(::postError)
        }
    }

    fun playPinnedTrack(row: NavidromePinnedTrackEntity) {
        val item = GalleryMediaItem(
            id = row.trackUri,
            mediaStoreId = null,
            uri = Uri.parse(row.trackUri),
            displayName = row.title,
            mimeType = row.mimeType.ifBlank { "audio/*" },
            extension = row.format.lowercase(),
            sizeBytes = row.sizeBytes,
            width = 0,
            height = 0,
            durationMs = 0L,
            dateModifiedSec = row.pinnedAtMs / 1000L,
            dateTakenMs = row.pinnedAtMs,
            bucketId = "navidrome_pinned",
            bucketName = row.album.ifBlank { row.artist },
            relativePath = "/Pinned",
            isVideo = false,
            isHiddenFile = false,
            mediaFamily = MediaFamily.AUDIO
        )
        audioSessionController.playCustomQueue(
            playlistId = "navidrome_pinned",
            queueName = row.title,
            tracks = listOf(item),
            startIndex = 0,
            shuffle = false
        )
    }

    fun createPlaylist(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            interactionSyncManager.createPlaylist(clean)
                .onSuccess {
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_playlist_created, clean))
                    }
                }
                .onFailure(::postError)
        }
    }

    fun renamePlaylist(playlist: NavidromePlaylistEntity, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            when (val res = interactionSyncManager.renamePlaylist(playlist.remotePlaylistId, clean)) {
                NavidromePlaylistMutationResult.Updated ->
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_playlist_updated, clean))
                    }
                NavidromePlaylistMutationResult.ReadOnlySmartPlaylist ->
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_playlist_readonly))
                    }
                is NavidromePlaylistMutationResult.Failed -> postError(res.error)
            }
        }
    }

    fun removeTrackFromSelectedPlaylist(index: Int) {
        val pl = _uiState.value.selectedPlaylist ?: return
        viewModelScope.launch {
            when (val res = interactionSyncManager.removeSongIndexFromPlaylist(pl.remotePlaylistId, index)) {
                NavidromePlaylistMutationResult.Updated -> openPlaylist(pl)
                NavidromePlaylistMutationResult.ReadOnlySmartPlaylist ->
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_playlist_readonly))
                    }
                is NavidromePlaylistMutationResult.Failed -> postError(res.error)
            }
        }
    }

    fun deletePlaylist(playlist: NavidromePlaylistEntity) {
        viewModelScope.launch {
            when (val res = interactionSyncManager.deletePlaylist(playlist.remotePlaylistId)) {
                NavidromePlaylistMutationResult.Updated -> {
                    _uiState.update {
                        it.copy(
                            selectedPlaylist = if (it.selectedPlaylist?.remotePlaylistId == playlist.remotePlaylistId) null else it.selectedPlaylist,
                            selectedPlaylistSongs = emptyList(),
                            statusMessage = UiText.StringResource(R.string.navidrome_status_playlist_deleted, playlist.name)
                        )
                    }
                }
                NavidromePlaylistMutationResult.ReadOnlySmartPlaylist ->
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_playlist_readonly))
                    }
                is NavidromePlaylistMutationResult.Failed -> postError(res.error)
            }
        }
    }

    fun addSongToPlaylist(playlist: NavidromePlaylistEntity, songId: String) {
        viewModelScope.launch {
            when (val res = interactionSyncManager.addSongsToPlaylist(playlist.remotePlaylistId, listOf(songId))) {
                NavidromePlaylistMutationResult.Updated ->
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_playlist_updated, playlist.name))
                    }
                NavidromePlaylistMutationResult.ReadOnlySmartPlaylist ->
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_playlist_readonly))
                    }
                is NavidromePlaylistMutationResult.Failed -> postError(res.error)
            }
        }
    }

    fun playRadioStation(station: NavidromeRadioStationEntity) {
        val item = GalleryMediaItem(
            id = "radio:${station.stationId}",
            mediaStoreId = null,
            uri = Uri.parse(station.streamUrl),
            displayName = station.name,
            mimeType = "audio/mpeg",
            extension = "mp3",
            sizeBytes = 0L,
            width = 0,
            height = 0,
            durationMs = 0L,
            dateModifiedSec = 0L,
            dateTakenMs = 0L,
            bucketId = "navidrome_radio",
            bucketName = station.name,
            relativePath = "/Radio",
            isVideo = false,
            isHiddenFile = false,
            mediaFamily = MediaFamily.AUDIO
        )
        audioSessionController.playCustomQueue(
            playlistId = "navidrome_radio:${station.stationId}",
            queueName = station.name,
            tracks = listOf(item),
            startIndex = 0,
            shuffle = false
        )
        _uiState.update {
            it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_radio_playing, station.name))
        }
    }

    fun saveActiveQueueToServer() {
        val session = audioSessionController.state.value
        val songIds = session.tracks.mapNotNull { NavidromeUriCodec.parseTrackUri(it.uri.toString())?.second }
        if (songIds.isEmpty()) return
        val currentSongId = session.currentTrack?.uri?.toString()?.let { NavidromeUriCodec.parseTrackUri(it)?.second }
        viewModelScope.launch {
            runCatching {
                apiClient.savePlayQueue(
                    songIds = songIds,
                    currentSongId = currentSongId,
                    currentIndex = session.currentIndex.takeIf { it in songIds.indices },
                    positionMs = session.positionMs
                )
            }.onSuccess {
                _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_queue_saved)) }
            }.onFailure(::postError)
        }
    }

    fun restoreQueueFromServer() {
        viewModelScope.launch {
            runCatching { apiClient.getPlayQueue() }
                .onSuccess { pq ->
                    if (pq == null || pq.songs.isEmpty()) {
                        _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_queue_empty)) }
                        return@onSuccess
                    }
                    val startIdx = pq.currentIndex?.takeIf { it in pq.songs.indices }
                        ?: pq.songs.indexOfFirst { it.id == pq.currentSongId }.takeIf { it >= 0 }
                        ?: 0
                    playSongs("navidrome_server_queue", pq.songs[startIdx].album.ifBlank { "Navidrome" }, pq.songs, startIdx)
                    if (pq.positionMs > 0L) {
                        audioSessionController.seekTo(pq.positionMs)
                    }
                    _uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.navidrome_status_queue_restored, pq.songs.size))
                    }
                }
                .onFailure(::postError)
        }
    }

    fun consumeStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun loadGenres() {
        viewModelScope.launch {
            runCatching { apiClient.getGenres() }
                .onSuccess { list -> _uiState.update { it.copy(genres = list) } }
        }
    }

    private fun loadAlbums() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val cfg = serverConfigRepository.getConfig(RemoteServiceId.NAVIDROME)
                val genre = _uiState.value.selectedGenre
                val type = if (!genre.isNullOrBlank()) "byGenre" else _uiState.value.albumListType.apiType
                val list = apiClient.getAlbumList2(
                    type = type,
                    size = 100,
                    offset = 0,
                    musicFolderId = cfg.navidromeMusicFolderId,
                    genre = genre
                )
                _uiState.update { it.copy(albums = list) }
            } catch (err: Throwable) {
                postError(err)
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    private fun postError(err: Throwable) {
        _uiState.update { it.copy(statusMessage = UserFriendlyErrorMapper.map(err)) }
    }

    companion object {
        fun factory(
            serverConfigRepository: ServerConfigRepository,
            endpointResolver: TwoTierEndpointResolver,
            apiClient: NavidromeApiClient,
            syncEngine: NavidromeSyncEngine,
            interactionSyncManager: NavidromeInteractionSyncManager,
            offlineCacheManager: NavidromeOfflineCacheManager,
            navidromeDao: NavidromeDao,
            musicLibraryDao: MusicLibraryDao,
            audioSessionController: FolderAudioSessionController,
            initialTab: NavidromeTab = NavidromeTab.LIBRARY
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = NavidromeBrowserViewModel(
                serverConfigRepository = serverConfigRepository,
                endpointResolver = endpointResolver,
                apiClient = apiClient,
                syncEngine = syncEngine,
                interactionSyncManager = interactionSyncManager,
                offlineCacheManager = offlineCacheManager,
                navidromeDao = navidromeDao,
                musicLibraryDao = musicLibraryDao,
                audioSessionController = audioSessionController,
                initialTab = initialTab
            ) as T
        }
    }
}
