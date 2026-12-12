package com.danielsapps.suite1337.ui.music.smartplaylist

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.library.MusicCatalogRepository
import com.danielsapps.suite1337.core.music.library.MusicVisibilityScope
import com.danielsapps.suite1337.core.music.library.toGalleryMediaItem
import com.danielsapps.suite1337.core.music.smartplaylist.BuiltInSmartPlaylists
import com.danielsapps.suite1337.core.music.smartplaylist.M3u8PlaylistExporter
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistJsonCodec
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistSpec
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistSqlBuilder
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.SmartPlaylistEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class SmartPlaylistSummary(
    val spec: SmartPlaylistSpec,
    val trackCount: Int,
    val totalDurationMs: Long
)

data class SmartPlaylistsUiState(
    val builtInSummaries: List<SmartPlaylistSummary> = BuiltInSmartPlaylists.all.map {
        SmartPlaylistSummary(it, 0, 0L)
    },
    val customSummaries: List<SmartPlaylistSummary> = emptyList(),
    val selectedSpec: SmartPlaylistSpec = BuiltInSmartPlaylists.all.first(),
    val selectedTracks: List<MusicTrackEntity> = emptyList(),
    val editingSpec: SmartPlaylistSpec? = null,
    val editorPreviewCount: Int = 0,
    val statusMessage: UiText? = null,
    val isScanning: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class SmartPlaylistViewModel(
    private val appContext: Context,
    private val musicLibraryDao: MusicLibraryDao,
    private val musicCatalogRepository: MusicCatalogRepository,
    private val audioSessionController: FolderAudioSessionController,
    private val exportDestinationManager: ExportDestinationManager,
    initialPlaylistId: String? = null
) : ViewModel() {

    private val _selectedPlaylistId = MutableStateFlow(
        initialPlaylistId?.takeIf { it.isNotBlank() } ?: BuiltInSmartPlaylists.ID_MOST_PLAYED
    )
    private val _editingSpec = MutableStateFlow<SmartPlaylistSpec?>(null)
    private val _editorPreviewCount = MutableStateFlow(0)
    private val _statusMessage = MutableStateFlow<UiText?>(null)

    private val customSpecsFlow: StateFlow<List<SmartPlaylistSpec>> =
        musicLibraryDao.observeCustomSmartPlaylists()
            .map { entities ->
                entities.mapNotNull { entity ->
                    SmartPlaylistJsonCodec.decode(entity.specJson, entity.playlistId, entity.name)
                }
            }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val allSpecsFlow = customSpecsFlow.map { custom ->
        BuiltInSmartPlaylists.all + custom
    }

    private val selectedSpecFlow = combine(
        allSpecsFlow,
        _selectedPlaylistId
    ) { allSpecs, selectedId ->
        allSpecs.firstOrNull { it.id == selectedId } ?: BuiltInSmartPlaylists.all.first()
    }

    private val selectedTracksFlow = combine(
        selectedSpecFlow,
        musicCatalogRepository.visibilityScopeFlow
    ) { spec, scope ->
        spec to scope
    }.flatMapLatest { (spec, scope) ->
        val built = SmartPlaylistSqlBuilder.build(spec, scope)
        musicLibraryDao.observeTracksByRawQuery(built.toRoomQuery())
            .map { rows -> SmartPlaylistSqlBuilder.applyPostFiltersAndCaps(rows, built) }
            .flowOn(Dispatchers.Default)
    }

    private val summariesFlow = combine(
        allSpecsFlow,
        musicCatalogRepository.visibilityScopeFlow,
        musicCatalogRepository.visibleTracksFlow
    ) { allSpecs, scope, _ ->
        val nowMs = System.currentTimeMillis()
        withContext(Dispatchers.IO) {
            allSpecs.map { spec ->
                val built = SmartPlaylistSqlBuilder.build(spec, scope, nowMs)
                val rows = runCatching {
                    SmartPlaylistSqlBuilder.applyPostFiltersAndCaps(
                        musicLibraryDao.queryTracksByRawQuery(built.toRoomQuery()),
                        built
                    )
                }.getOrDefault(emptyList())
                SmartPlaylistSummary(
                    spec = spec,
                    trackCount = rows.size,
                    totalDurationMs = rows.sumOf { it.durationMs.coerceAtLeast(0L) }
                )
            }
        }
    }

    val uiState: StateFlow<SmartPlaylistsUiState> = combine(
        summariesFlow,
        selectedSpecFlow,
        selectedTracksFlow,
        _editingSpec,
        _editorPreviewCount,
        _statusMessage,
        musicCatalogRepository.isScanning
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val summaries = values[0] as List<SmartPlaylistSummary>
        val selectedSpec = values[1] as SmartPlaylistSpec
        @Suppress("UNCHECKED_CAST")
        val selectedTracks = values[2] as List<MusicTrackEntity>
        val editing = values[3] as SmartPlaylistSpec?
        val previewCount = values[4] as Int
        val status = values[5] as UiText?
        val scanning = values[6] as Boolean
        SmartPlaylistsUiState(
            builtInSummaries = summaries.filter { it.spec.isBuiltIn },
            customSummaries = summaries.filter { !it.spec.isBuiltIn },
            selectedSpec = selectedSpec,
            selectedTracks = selectedTracks,
            editingSpec = editing,
            editorPreviewCount = previewCount,
            statusMessage = status,
            isScanning = scanning
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SmartPlaylistsUiState())

    fun selectPlaylist(playlistId: String) {
        _selectedPlaylistId.value = playlistId
    }

    fun openNewEditor() {
        val draft = SmartPlaylistSpec(
            id = "smart:${UUID.randomUUID()}",
            name = appContext.getString(R.string.sp_editor_default_name),
            isBuiltIn = false
        )
        _editingSpec.value = draft
        refreshEditorPreview(draft)
    }

    fun openEditOrDuplicateEditor(spec: SmartPlaylistSpec) {
        val draft = if (spec.isBuiltIn) {
            spec.copy(
                id = "smart:${UUID.randomUUID()}",
                name = spec.builtInTitleRes?.let { appContext.getString(it) }.orEmpty().ifBlank { spec.name },
                builtInTitleRes = null,
                builtInDescRes = null,
                isBuiltIn = false
            )
        } else {
            spec
        }
        _editingSpec.value = draft
        refreshEditorPreview(draft)
    }

    fun dismissEditor() {
        _editingSpec.value = null
    }

    fun refreshEditorPreview(draft: SmartPlaylistSpec) {
        viewModelScope.launch(Dispatchers.IO) {
            val scope = currentScopeSnapshot()
            val built = SmartPlaylistSqlBuilder.build(draft, scope)
            val rows = runCatching {
                SmartPlaylistSqlBuilder.applyPostFiltersAndCaps(
                    musicLibraryDao.queryTracksByRawQuery(built.toRoomQuery()),
                    built
                )
            }.getOrDefault(emptyList())
            _editorPreviewCount.value = rows.size
        }
    }

    fun saveSmartPlaylist(spec: SmartPlaylistSpec) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanName = spec.name.trim().ifBlank { appContext.getString(R.string.sp_editor_default_name) }
            val normalized = spec.copy(
                id = spec.id.takeIf { it.isNotBlank() && !spec.isBuiltIn } ?: "smart:${UUID.randomUUID()}",
                name = cleanName,
                isBuiltIn = false,
                builtInTitleRes = null,
                builtInDescRes = null
            )
            val now = System.currentTimeMillis()
            val existing = musicLibraryDao.getSmartPlaylistById(normalized.id)
            musicLibraryDao.upsertSmartPlaylist(
                SmartPlaylistEntity(
                    playlistId = normalized.id,
                    name = cleanName,
                    specJson = SmartPlaylistJsonCodec.encode(normalized),
                    createdAtMs = existing?.createdAtMs ?: now,
                    updatedAtMs = now
                )
            )
            _selectedPlaylistId.value = normalized.id
            _editingSpec.value = null
            _statusMessage.value = UiText.StringResource(R.string.smart_playlist_saved_ok, cleanName)
        }
    }

    fun deleteSmartPlaylist(spec: SmartPlaylistSpec) {
        if (spec.isBuiltIn) return
        viewModelScope.launch(Dispatchers.IO) {
            musicLibraryDao.deleteSmartPlaylist(spec.id)
            if (_selectedPlaylistId.value == spec.id) {
                _selectedPlaylistId.value = BuiltInSmartPlaylists.ID_MOST_PLAYED
            }
            _editingSpec.value = null
            _statusMessage.value = UiText.StringResource(R.string.smart_playlist_deleted_ok, spec.name)
        }
    }

    fun playSelected(shuffle: Boolean, startIndex: Int = 0) {
        val state = uiState.value
        val tracks = state.selectedTracks
        if (tracks.isEmpty()) return
        val name = resolveSpecDisplayName(state.selectedSpec)
        audioSessionController.playCustomQueue(
            playlistId = state.selectedSpec.id,
            queueName = name,
            tracks = tracks.map { it.toGalleryMediaItem() },
            startIndex = startIndex,
            shuffle = shuffle
        )
    }

    fun playSummary(summary: SmartPlaylistSummary, shuffle: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val scope = currentScopeSnapshot()
            val built = SmartPlaylistSqlBuilder.build(summary.spec, scope)
            val rows = runCatching {
                SmartPlaylistSqlBuilder.applyPostFiltersAndCaps(
                    musicLibraryDao.queryTracksByRawQuery(built.toRoomQuery()),
                    built
                )
            }.getOrDefault(emptyList())
            if (rows.isEmpty()) return@launch
            val name = resolveSpecDisplayName(summary.spec)
            withContext(Dispatchers.Main) {
                audioSessionController.playCustomQueue(
                    playlistId = summary.spec.id,
                    queueName = name,
                    tracks = rows.map { it.toGalleryMediaItem() },
                    startIndex = 0,
                    shuffle = shuffle
                )
            }
        }
    }

    fun playNext(track: MusicTrackEntity) {
        audioSessionController.playNext(listOf(track.toGalleryMediaItem()), track.album)
        _statusMessage.value = UiText.StringResource(R.string.music_status_queued_next, track.title)
    }

    fun addToQueue(track: MusicTrackEntity) {
        audioSessionController.addToQueue(listOf(track.toGalleryMediaItem()), track.album)
        _statusMessage.value = UiText.StringResource(R.string.music_status_added_to_queue, track.title)
    }

    fun setTrackRating(track: MusicTrackEntity, rating: Int) {
        viewModelScope.launch {
            musicCatalogRepository.setTrackRating(track.trackUri, rating)
        }
    }

    fun toggleTrackFavorite(track: MusicTrackEntity) {
        viewModelScope.launch {
            musicCatalogRepository.setTrackFavorite(track.trackUri, !track.isFavorite)
        }
    }

    fun exportSelectedM3u8(explicitTargetUri: Uri? = null) {
        val state = uiState.value
        if (state.selectedTracks.isEmpty()) return
        val name = resolveSpecDisplayName(state.selectedSpec)
        viewModelScope.launch {
            runCatching {
                M3u8PlaylistExporter.exportToDestination(
                    context = appContext,
                    exportDestinationManager = exportDestinationManager,
                    playlistName = name,
                    tracks = state.selectedTracks,
                    explicitTargetUri = explicitTargetUri
                )
            }.onSuccess {
                _statusMessage.value = UiText.StringResource(
                    R.string.smart_playlist_export_ok,
                    "$name.m3u8",
                    UiText.PluralResource(R.plurals.music_tracks_count, state.selectedTracks.size)
                )
            }.onFailure { err ->
                _statusMessage.value = UserFriendlyErrorMapper.map(err)
            }
        }
    }

    fun rescanLibrary() {
        viewModelScope.launch {
            val count = musicCatalogRepository.refreshLocalCatalog()
            _statusMessage.value = UiText.StringResource(
                R.string.music_status_indexed,
                UiText.PluralResource(R.plurals.music_tracks_count, count)
            )
        }
    }

    fun consumeStatusMessage() {
        _statusMessage.value = null
    }

    private fun resolveSpecDisplayName(spec: SmartPlaylistSpec): String =
        spec.builtInTitleRes?.let { appContext.getString(it) }?.takeIf { it.isNotBlank() }
            ?: spec.name.ifBlank { appContext.getString(R.string.sp_editor_default_name) }

    private var cachedScope = MusicVisibilityScope()

    init {
        viewModelScope.launch {
            musicCatalogRepository.visibilityScopeFlow.collect { cachedScope = it }
        }
    }

    private fun currentScopeSnapshot(): MusicVisibilityScope = cachedScope

    companion object {
        fun factory(
            context: Context,
            musicLibraryDao: MusicLibraryDao,
            musicCatalogRepository: MusicCatalogRepository,
            audioSessionController: FolderAudioSessionController,
            exportDestinationManager: ExportDestinationManager,
            initialPlaylistId: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SmartPlaylistViewModel(
                    appContext = context.applicationContext,
                    musicLibraryDao = musicLibraryDao,
                    musicCatalogRepository = musicCatalogRepository,
                    audioSessionController = audioSessionController,
                    exportDestinationManager = exportDestinationManager,
                    initialPlaylistId = initialPlaylistId
                ) as T
            }
        }
    }
}
