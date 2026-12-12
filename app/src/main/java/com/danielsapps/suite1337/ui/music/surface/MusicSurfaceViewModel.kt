package com.danielsapps.suite1337.ui.music.surface

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.media.dsp.AudioOutputProfileType
import com.danielsapps.suite1337.core.media.dsp.EqUserPreset
import com.danielsapps.suite1337.core.media.dsp.RoomReverbPreset
import com.danielsapps.suite1337.core.music.library.DiscoveredMusicScopeCatalog
import com.danielsapps.suite1337.core.music.library.MusicAlbumSummary
import com.danielsapps.suite1337.core.music.library.MusicCatalogAggregates
import com.danielsapps.suite1337.core.music.library.MusicCatalogAggregator
import com.danielsapps.suite1337.core.music.library.MusicCatalogRepository
import com.danielsapps.suite1337.core.music.library.MusicFolderBucketSummary
import com.danielsapps.suite1337.core.music.library.MusicVisibilityScope
import com.danielsapps.suite1337.core.music.library.toGalleryMediaItem
import com.danielsapps.suite1337.core.music.surface.SurfaceGroupingMode
import com.danielsapps.suite1337.core.music.surface.SurfaceSpatialLayout
import com.danielsapps.suite1337.core.music.surface.SurfaceSpatialLayoutEngine
import com.danielsapps.suite1337.core.player.AudioEffectsState
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.GraphicEqPreset
import com.danielsapps.suite1337.core.player.PlaybackAudioEffectsController
import com.danielsapps.suite1337.core.player.ReplayGainMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeApiClient
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAuthLockoutState
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeOfflineCacheManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeProtocol
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSyncEngine.Companion.toMusicTrackEntity
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import kotlinx.coroutines.flow.MutableStateFlow as Msf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class MusicSurfaceMode(val labelRes: Int) {
    SURFACE_2D(R.string.music_mode_surface),
    CLASSIC(R.string.music_mode_classic),
    FOLDERS(R.string.music_mode_folders),
    SMART_PLAYLISTS(R.string.music_mode_smart_playlists),
    EQUALIZER(R.string.music_mode_equalizer);

    companion object {
        fun fromArg(raw: String?): MusicSurfaceMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SURFACE_2D
    }
}

data class MusicSurfaceUiState(
    val mode: MusicSurfaceMode = MusicSurfaceMode.SURFACE_2D,
    val groupingMode: SurfaceGroupingMode = SurfaceGroupingMode.ARTISTS,
    val tracks: List<MusicTrackEntity> = emptyList(),
    val aggregates: MusicCatalogAggregates = MusicCatalogAggregates(),
    val layout: SurfaceSpatialLayout = SurfaceSpatialLayoutEngine.buildLayout(emptyList(), SurfaceGroupingMode.ARTISTS),
    val selectedAlbumKey: String? = null,
    val searchQuery: String = "",
    val isScanning: Boolean = false,
    val showScopeSheet: Boolean = false,
    val discoveredScope: DiscoveredMusicScopeCatalog = DiscoveredMusicScopeCatalog(),
    val statusMessage: UiText? = null
) {
    val selectedAlbum: MusicAlbumSummary?
        get() = selectedAlbumKey?.let { key -> aggregates.albums.firstOrNull { it.albumKey == key } }
}

class MusicSurfaceViewModel(
    private val appContext: Context,
    private val musicCatalogRepository: MusicCatalogRepository,
    private val audioSessionController: FolderAudioSessionController,
    private val audioEffectsController: PlaybackAudioEffectsController,
    private val settingsPreferences: AppSettingsPreferences,
    initialMode: MusicSurfaceMode = MusicSurfaceMode.SURFACE_2D,
    private val navidromeOfflineCacheManager: NavidromeOfflineCacheManager? = null,
    private val navidromeApiClient: NavidromeApiClient? = null
) : ViewModel() {

    val navidromeLockoutState: StateFlow<NavidromeAuthLockoutState> =
        navidromeApiClient?.circuitBreaker?.state ?: Msf(NavidromeAuthLockoutState())

    private val _mode = MutableStateFlow(initialMode)
    private val _selectedAlbumKey = MutableStateFlow<String?>(null)
    private val _searchQuery = MutableStateFlow("")
    private val _showScopeSheet = MutableStateFlow(false)
    private val _statusMessage = MutableStateFlow<UiText?>(null)

    val settings: StateFlow<AppSettings> = settingsPreferences.settingsState
    val effectsState: StateFlow<AudioEffectsState> = audioEffectsController.state

    private val unknownArtistLabel = appContext.getString(R.string.music_unknown_artist)
    private val unknownAlbumLabel = appContext.getString(R.string.music_unknown_album)
    private val unknownGenreLabel = appContext.getString(R.string.music_unknown_genre)

    private val catalogFlow = combine(
        musicCatalogRepository.visibleTracksFlow,
        settingsPreferences.settingsFlow
    ) { tracks, curSettings ->
        val aggregates = MusicCatalogAggregator.aggregate(
            tracks = tracks,
            allowedFolderBuckets = curSettings.musicAllowedFolderBuckets,
            unknownArtistLabel = unknownArtistLabel,
            unknownAlbumLabel = unknownAlbumLabel,
            unknownGenreLabel = unknownGenreLabel
        )
        val groupMode = if (curSettings.musicSurfaceGroupByGenre) {
            SurfaceGroupingMode.GENRES
        } else {
            SurfaceGroupingMode.ARTISTS
        }
        val layout = SurfaceSpatialLayoutEngine.buildLayout(
            albums = aggregates.albums,
            groupingMode = groupMode,
            unknownArtistLabel = unknownArtistLabel,
            unknownGenreLabel = unknownGenreLabel
        )
        Triple(tracks, aggregates, layout)
    }.flowOn(Dispatchers.Default)

    val uiState: StateFlow<MusicSurfaceUiState> = combine(
        _mode,
        catalogFlow,
        _selectedAlbumKey,
        _searchQuery,
        musicCatalogRepository.isScanning,
        _showScopeSheet,
        musicCatalogRepository.discoveredScopeCatalogFlow,
        _statusMessage
    ) { values ->
        val mode = values[0] as MusicSurfaceMode
        @Suppress("UNCHECKED_CAST")
        val (tracks, aggregates, layout) = values[1] as Triple<List<MusicTrackEntity>, MusicCatalogAggregates, SurfaceSpatialLayout>
        val selectedKey = values[2] as String?
        val query = values[3] as String
        val scanning = values[4] as Boolean
        val scopeSheet = values[5] as Boolean
        val discovered = values[6] as DiscoveredMusicScopeCatalog
        val status = values[7] as UiText?
        MusicSurfaceUiState(
            mode = mode,
            groupingMode = layout.groupingMode,
            tracks = tracks,
            aggregates = aggregates,
            layout = layout,
            selectedAlbumKey = selectedKey,
            searchQuery = query,
            isScanning = scanning,
            showScopeSheet = scopeSheet,
            discoveredScope = discovered,
            statusMessage = status
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MusicSurfaceUiState(mode = initialMode))

    init {
        // Trigger initial local catalog index lazily only when the user opens Music Surface.
        viewModelScope.launch {
            if (uiState.value.tracks.isEmpty()) {
                musicCatalogRepository.refreshLocalCatalog()
            }
        }
    }

    fun selectMode(mode: MusicSurfaceMode) {
        _mode.value = mode
        if (mode != MusicSurfaceMode.SURFACE_2D) {
            _selectedAlbumKey.value = null
        }
    }

    fun setGroupingMode(mode: SurfaceGroupingMode) {
        viewModelScope.launch {
            settingsPreferences.setMusicSurfaceGroupByGenre(mode == SurfaceGroupingMode.GENRES)
        }
    }

    fun openAlbumCard(album: MusicAlbumSummary) {
        _selectedAlbumKey.value = album.albumKey
    }

    fun closeAlbumCard() {
        _selectedAlbumKey.value = null
    }

    fun setSearchQuery(q: String) {
        _searchQuery.value = q
    }

    fun openScopeSheet() {
        _showScopeSheet.value = true
    }

    fun closeScopeSheet() {
        _showScopeSheet.value = false
    }

    fun rescanLocalLibrary() {
        viewModelScope.launch {
            val count = musicCatalogRepository.refreshLocalCatalog()
            _statusMessage.value = UiText.StringResource(
                R.string.music_status_indexed,
                UiText.PluralResource(R.plurals.music_tracks_count, count)
            )
        }
    }

    fun syncRemoteService(serviceId: RemoteServiceId) {
        viewModelScope.launch {
            runCatching { musicCatalogRepository.syncConfiguredRemoteAudio(serviceId) }
                .onSuccess { count ->
                    _statusMessage.value = UiText.StringResource(
                        R.string.music_status_remote_synced,
                        UiText.PluralResource(R.plurals.music_tracks_count, count),
                        serviceId.displayName
                    )
                }
                .onFailure { err ->
                    _statusMessage.value = UserFriendlyErrorMapper.map(err)
                }
        }
    }

    fun pinNavidromeTracksOffline(tracks: List<MusicTrackEntity>) {
        val mgr = navidromeOfflineCacheManager ?: return
        viewModelScope.launch {
            runCatching { mgr.enqueuePinOffline(tracks) }
                .onSuccess { count ->
                    _statusMessage.value = UiText.StringResource(R.string.music_navidrome_pin_queued, count)
                }
                .onFailure { err -> _statusMessage.value = UserFriendlyErrorMapper.map(err) }
        }
    }

    fun downloadNavidromeTracksToSuite(tracks: List<MusicTrackEntity>) {
        val mgr = navidromeOfflineCacheManager ?: return
        viewModelScope.launch {
            runCatching { mgr.enqueueDownloadToMusicSuite(tracks) }
                .onSuccess { count ->
                    _statusMessage.value = UiText.StringResource(R.string.music_navidrome_download_queued, count)
                }
                .onFailure { err -> _statusMessage.value = UserFriendlyErrorMapper.map(err) }
        }
    }

    fun startNavidromeInstantMix(seedTrack: MusicTrackEntity) {
        val client = navidromeApiClient ?: return
        val (srvId, songId) = NavidromeUriCodec.parseTrackUri(seedTrack.trackUri) ?: return
        viewModelScope.launch {
            runCatching {
                val similar = runCatching { client.getSimilarSongs2(songId, count = 40) }.getOrDefault(emptyList())
                similar.ifEmpty {
                    client.getTopSongs(seedTrack.artist, count = 40)
                }
            }.onSuccess { songs ->
                if (songs.isEmpty()) {
                    _statusMessage.value = UiText.StringResource(R.string.music_navidrome_mix_empty)
                } else {
                    val mapped = songs.map { it.toMusicTrackEntity(serverId = srvId) }
                    playTracks(
                        queueId = "navidrome_mix:$songId",
                        queueName = seedTrack.title,
                        tracks = mapped,
                        startIndex = 0,
                        shuffle = false
                    )
                    _statusMessage.value = UiText.StringResource(R.string.music_navidrome_mix_started, mapped.size)
                }
            }.onFailure { err ->
                _statusMessage.value = UserFriendlyErrorMapper.map(err)
            }
        }
    }

    fun retryNavidromeAuth() {
        val client = navidromeApiClient ?: return
        viewModelScope.launch {
            client.circuitBreaker.resetForManualRetry()
            runCatching {
                client.verifyConnectionAndCapabilities()
                musicCatalogRepository.syncConfiguredRemoteAudio(RemoteServiceId.NAVIDROME)
            }.onFailure { err ->
                _statusMessage.value = UserFriendlyErrorMapper.map(err)
            }
        }
    }

    fun playTracks(
        queueId: String,
        queueName: String,
        tracks: List<MusicTrackEntity>,
        startIndex: Int = 0,
        shuffle: Boolean = false
    ) {
        if (tracks.isEmpty()) return
        audioSessionController.playCustomQueue(
            playlistId = queueId,
            queueName = queueName,
            tracks = tracks.map { it.toGalleryMediaItem() },
            startIndex = startIndex,
            shuffle = shuffle
        )
    }

    fun playFolder(folder: MusicFolderBucketSummary, shuffle: Boolean) {
        playTracks(
            queueId = "music_folder:${folder.bucketId}",
            queueName = folder.bucketName,
            tracks = folder.tracks,
            startIndex = 0,
            shuffle = shuffle
        )
    }

    fun playNext(tracks: List<MusicTrackEntity>) {
        if (tracks.isEmpty()) return
        val label = if (tracks.size == 1) tracks.first().title else tracks.first().album
        audioSessionController.playNext(tracks.map { it.toGalleryMediaItem() }, label)
        _statusMessage.value = UiText.StringResource(R.string.music_status_queued_next, label)
    }

    fun addToQueue(tracks: List<MusicTrackEntity>) {
        if (tracks.isEmpty()) return
        val label = if (tracks.size == 1) tracks.first().title else tracks.first().album
        audioSessionController.addToQueue(tracks.map { it.toGalleryMediaItem() }, label)
        _statusMessage.value = UiText.StringResource(R.string.music_status_added_to_queue, label)
    }

    fun setAlbumRating(album: MusicAlbumSummary, rating: Int) {
        viewModelScope.launch { musicCatalogRepository.setAlbumRating(album.tracks, rating) }
    }

    fun setTrackRating(track: MusicTrackEntity, rating: Int) {
        viewModelScope.launch { musicCatalogRepository.setTrackRating(track.trackUri, rating) }
    }

    fun toggleTrackFavorite(track: MusicTrackEntity) {
        viewModelScope.launch { musicCatalogRepository.setTrackFavorite(track.trackUri, !track.isFavorite) }
    }

    fun hideArtist(artist: String) {
        viewModelScope.launch {
            settingsPreferences.setMusicArtistHidden(artist, true)
            _selectedAlbumKey.value = null
            _statusMessage.value = UiText.StringResource(R.string.music_status_artist_hidden, artist)
        }
    }

    fun unhideArtist(artist: String) {
        viewModelScope.launch { settingsPreferences.setMusicArtistHidden(artist, false) }
    }

    fun hideAlbum(album: MusicAlbumSummary) {
        viewModelScope.launch {
            val key = MusicVisibilityScope.albumKey(album.artist, album.album)
            settingsPreferences.setMusicAlbumHidden(key, true)
            _selectedAlbumKey.value = null
            _statusMessage.value = UiText.StringResource(R.string.music_status_album_hidden, album.album)
        }
    }

    fun unhideAlbum(albumKey: String) {
        viewModelScope.launch { settingsPreferences.setMusicAlbumHidden(albumKey, false) }
    }

    fun toggleAllowedFolderBucket(bucketId: String) {
        viewModelScope.launch { settingsPreferences.toggleMusicAllowedFolderBucket(bucketId) }
    }

    fun setSourceFilter(sourceFilter: String) {
        viewModelScope.launch { settingsPreferences.setMusicSourceFilter(sourceFilter) }
    }

    fun setMusicEligibleFoldersOnly(enabled: Boolean) {
        viewModelScope.launch {
            settingsPreferences.setScopeEligibleFoldersOnly(FolderVisibilityScope.MUSIC, enabled)
        }
    }

    fun resetScopeFilters() {
        viewModelScope.launch {
            settingsPreferences.resetMusicCatalogScope()
            _statusMessage.value = UiText.StringResource(R.string.music_status_scope_reset)
        }
    }

    // ---- Equalizer & Audio Effects ----

    fun setEqEnabled(enabled: Boolean) = audioEffectsController.setEqEnabled(enabled)
    fun applyEqPreset(preset: GraphicEqPreset) = audioEffectsController.applyEqPreset(preset)
    fun resetEqFlat() = audioEffectsController.resetEqFlat()
    fun setEqBandGain(bandIndex: Int, gainDb: Float) = audioEffectsController.setEqBandGain(bandIndex, gainDb)
    fun setPreampDb(gainDb: Float) = audioEffectsController.setPreampDb(gainDb)
    fun setSoftLimiterEnabled(enabled: Boolean) = audioEffectsController.setSoftLimiterEnabled(enabled)
    fun setBassBoostPercent(percent: Int) = audioEffectsController.setBassBoostPercent(percent)
    fun setTrebleEnhancePercent(percent: Int) = audioEffectsController.setTrebleEnhancePercent(percent)
    fun setVirtualizerPercent(percent: Int) = audioEffectsController.setVirtualizerPercent(percent)
    fun setRoomReverbPreset(preset: RoomReverbPreset) = audioEffectsController.setRoomReverbPreset(preset)
    fun setChannelBalancePercent(percent: Float) = audioEffectsController.setChannelBalancePercent(percent)
    fun setMonoDownmix(enabled: Boolean) = audioEffectsController.setMonoDownmix(enabled)
    fun saveUserPreset(name: String) {
        audioEffectsController.saveCurrentAsUserPreset(name)
    }
    fun applyUserPreset(preset: EqUserPreset) = audioEffectsController.applyUserPreset(preset)
    fun deleteUserPreset(presetId: String) = audioEffectsController.deleteUserPreset(presetId)
    fun setPeqEnabled(enabled: Boolean) = audioEffectsController.setPeqEnabled(enabled)
    fun setPeqPreampDb(gainDb: Float) = audioEffectsController.setPeqPreampDb(gainDb)
    fun addPeqBand(
        type: com.danielsapps.suite1337.core.music.dsp.PeqFilterType,
        frequencyHz: Float,
        gainDb: Float,
        q: Float
    ) = audioEffectsController.addPeqBand(type, frequencyHz, gainDb, q)
    fun updatePeqBand(band: com.danielsapps.suite1337.core.music.dsp.PeqBand) = audioEffectsController.updatePeqBand(band)
    fun removePeqBand(bandId: String) = audioEffectsController.removePeqBand(bandId)
    fun clearPeqBands() = audioEffectsController.clearPeqBands()
    fun setBs2bPreset(preset: com.danielsapps.suite1337.core.music.dsp.Bs2bCrossfeedPreset) =
        audioEffectsController.setBs2bPreset(preset)
    fun setBs2bCustomParams(cutoffHz: Int, feedDb: Float) =
        audioEffectsController.setBs2bCustomParams(cutoffHz, feedDb)
    fun setBitPerfectUsbDacEnabled(enabled: Boolean) =
        audioEffectsController.setBitPerfectUsbDacEnabled(enabled)
    fun importAutoEqCurve(rawText: String) {
        val result = audioEffectsController.importAutoEqCurve(rawText)
        _statusMessage.value = if (result != null) {
            UiText.StringResource(R.string.music_eq_autoeq_imported_ok, result.sourcePointCount)
        } else {
            UiText.StringResource(R.string.music_eq_autoeq_import_failed)
        }
    }
    fun setReplayGainMode(mode: ReplayGainMode) = audioEffectsController.setReplayGainMode(mode)
    fun setReplayGainPreventClipping(enabled: Boolean) = audioEffectsController.setReplayGainPreventClipping(enabled)
    fun setCrossfadeDurationSec(seconds: Int) = audioEffectsController.setCrossfadeDurationSec(seconds)
    fun setSmoothPauseResumeFade(enabled: Boolean) = audioEffectsController.setSmoothPauseResumeFade(enabled)
    fun setAutoOutputProfilesEnabled(enabled: Boolean) = audioEffectsController.setAutoOutputProfilesEnabled(enabled)
    fun setPerBluetoothDeviceProfiles(enabled: Boolean) = audioEffectsController.setPerBluetoothDeviceProfiles(enabled)
    fun selectOutputProfileForEditing(type: AudioOutputProfileType) =
        audioEffectsController.selectOutputProfileForEditing(type)
    fun setLevelingMode(mode: AudioLevelingMode) = audioEffectsController.setLevelingMode(mode)
    fun setVoiceFocusMode(mode: VoiceFocusMode) = audioEffectsController.setVoiceFocusMode(mode)
    fun setVisualizerEnabled(enabled: Boolean) = audioEffectsController.setVisualizerEnabled(enabled)
    fun postStatusMessage(msg: String) {
        _statusMessage.value = UiText.DynamicString(msg)
    }

    fun consumeStatusMessage() {
        _statusMessage.value = null
    }

    companion object {
        fun factory(
            context: Context,
            musicCatalogRepository: MusicCatalogRepository,
            audioSessionController: FolderAudioSessionController,
            audioEffectsController: PlaybackAudioEffectsController,
            settingsPreferences: AppSettingsPreferences,
            initialMode: MusicSurfaceMode = MusicSurfaceMode.SURFACE_2D,
            navidromeOfflineCacheManager: NavidromeOfflineCacheManager? = null,
            navidromeApiClient: NavidromeApiClient? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return MusicSurfaceViewModel(
                    appContext = context.applicationContext,
                    musicCatalogRepository = musicCatalogRepository,
                    audioSessionController = audioSessionController,
                    audioEffectsController = audioEffectsController,
                    settingsPreferences = settingsPreferences,
                    initialMode = initialMode,
                    navidromeOfflineCacheManager = navidromeOfflineCacheManager,
                    navidromeApiClient = navidromeApiClient
                ) as T
            }
        }
    }
}
