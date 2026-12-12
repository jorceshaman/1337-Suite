package com.danielsapps.suite1337.ui.remote.audiobookshelf

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.remote.audiobookshelf.AbsCacheStats
import com.danielsapps.suite1337.core.remote.audiobookshelf.AbsManualSyncOutcome
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfApiClient
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfAuthorSummary
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfBookItem
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfChapter
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfJsonCodec
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfLibrary
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfMediaProgress
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfOfflineCacheManager
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfProgressReconciler
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfSeriesSummary
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfSessionSyncManager
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.AudiobookshelfPinnedBookEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AudiobookshelfTab {
    IN_PROGRESS,
    LIBRARY,
    SERIES,
    AUTHORS,
    PINNED;

    companion object {
        fun fromArg(raw: String?): AudiobookshelfTab =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: IN_PROGRESS
    }
}

data class AudiobookshelfBrowserUiState(
    val activeTab: AudiobookshelfTab = AudiobookshelfTab.IN_PROGRESS,
    val isConfigured: Boolean = false,
    val isLoading: Boolean = false,
    val connectionSnapshot: EndpointResolutionSnapshot = EndpointResolutionSnapshot(RemoteServiceId.AUDIOBOOKSHELF),
    val libraries: List<AudiobookshelfLibrary> = emptyList(),
    val selectedLibraryId: String = "",
    val inProgressBooks: List<AudiobookshelfBookItem> = emptyList(),
    val libraryBooks: List<AudiobookshelfBookItem> = emptyList(),
    val seriesList: List<AudiobookshelfSeriesSummary> = emptyList(),
    val authorsList: List<AudiobookshelfAuthorSummary> = emptyList(),
    val pinnedBooks: List<AudiobookshelfPinnedBookEntity> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<AudiobookshelfBookItem> = emptyList(),
    val isSearching: Boolean = false,
    val selectedBook: AudiobookshelfBookItem? = null,
    val selectedBookSpeed: Float = 1.0f,
    val selectedBookBookmarks: List<AudiobookBookmarkEntity> = emptyList(),
    val selectedBookSmartRewindSec: Int = 0,
    val pendingSyncCount: Int = 0,
    val cacheStats: AbsCacheStats = AbsCacheStats(),
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null
)

class AudiobookshelfBrowserViewModel(
    private val apiClient: AudiobookshelfApiClient,
    private val syncManager: AudiobookshelfSessionSyncManager,
    private val offlineCacheManager: AudiobookshelfOfflineCacheManager,
    private val progressStore: PlaybackProgressStore,
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val audioSessionController: FolderAudioSessionController,
    initialTab: AudiobookshelfTab = AudiobookshelfTab.IN_PROGRESS
) : ViewModel() {

    private val _uiState = MutableStateFlow(AudiobookshelfBrowserUiState(activeTab = initialTab))
    val uiState: StateFlow<AudiobookshelfBrowserUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            configRepository.configsFlow.collect { map ->
                val cfg = map[RemoteServiceId.AUDIOBOOKSHELF]
                val configured = cfg != null && cfg.isEnabled && cfg.hasSavedCredentials
                val prevConfigured = _uiState.value.isConfigured
                _uiState.update { it.copy(isConfigured = configured) }
                if (configured && !prevConfigured) {
                    refreshAll()
                }
            }
        }
        viewModelScope.launch {
            endpointResolver.statesFlow.collect { snaps ->
                snaps[RemoteServiceId.AUDIOBOOKSHELF]?.let { snap ->
                    _uiState.update { it.copy(connectionSnapshot = snap) }
                }
            }
        }
        viewModelScope.launch {
            offlineCacheManager.observePinnedBooks().collect { list ->
                val stats = runCatching { offlineCacheManager.getCacheStats() }.getOrDefault(AbsCacheStats())
                _uiState.update { it.copy(pinnedBooks = list, cacheStats = stats) }
            }
        }
        viewModelScope.launch {
            syncManager.observePendingCount().collect { count ->
                _uiState.update { it.copy(pendingSyncCount = count) }
            }
        }
    }

    fun selectTab(tab: AudiobookshelfTab) {
        _uiState.update { it.copy(activeTab = tab) }
        val libId = _uiState.value.selectedLibraryId
        if (!_uiState.value.isConfigured) return
        when (tab) {
            AudiobookshelfTab.IN_PROGRESS -> if (_uiState.value.inProgressBooks.isEmpty()) refreshAll()
            AudiobookshelfTab.LIBRARY -> if (_uiState.value.libraryBooks.isEmpty() && libId.isNotBlank()) loadLibraryData(libId)
            AudiobookshelfTab.SERIES -> if (_uiState.value.seriesList.isEmpty() && libId.isNotBlank()) loadSeries(libId)
            AudiobookshelfTab.AUTHORS -> if (_uiState.value.authorsList.isEmpty() && libId.isNotBlank()) loadAuthors(libId)
            AudiobookshelfTab.PINNED -> Unit
        }
    }

    fun selectLibrary(libraryId: String) {
        _uiState.update { it.copy(selectedLibraryId = libraryId, searchQuery = "", searchResults = emptyList()) }
        loadLibraryData(libraryId)
        viewModelScope.launch {
            runCatching {
                configRepository.updateConfig(RemoteServiceId.AUDIOBOOKSHELF) {
                    it.copy(absDefaultLibraryId = libraryId)
                }
            }
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        if (query.isBlank()) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearching = false) }
        }
    }

    fun runSearch() {
        val q = _uiState.value.searchQuery.trim()
        val libId = _uiState.value.selectedLibraryId
        if (q.isEmpty() || libId.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true, errorMessage = null) }
            try {
                val results = apiClient.searchLibrary(libId, q)
                _uiState.update { it.copy(searchResults = results) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            } finally {
                _uiState.update { it.copy(isSearching = false) }
            }
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val libraries = apiClient.fetchLibraries()
                val bookLibraries = libraries.filter { it.mediaType.equals("book", ignoreCase = true) }
                    .ifEmpty { libraries }
                val cfg = configRepository.getConfig(RemoteServiceId.AUDIOBOOKSHELF)
                val activeLibId = _uiState.value.selectedLibraryId.takeIf { id ->
                    bookLibraries.any { it.id == id }
                } ?: cfg.absDefaultLibraryId.takeIf { id ->
                    bookLibraries.any { it.id == id }
                } ?: bookLibraries.firstOrNull()?.id.orEmpty()

                val inProgress = runCatching { apiClient.fetchItemsInProgress() }.getOrDefault(emptyList())
                _uiState.update {
                    it.copy(
                        libraries = bookLibraries,
                        selectedLibraryId = activeLibId,
                        inProgressBooks = inProgress
                    )
                }
                if (activeLibId.isNotBlank()) {
                    loadLibraryData(activeLibId)
                }
                runCatching { offlineCacheManager.publishQuotaToMonitor() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private fun loadLibraryData(libraryId: String) {
        viewModelScope.launch {
            try {
                val items = apiClient.fetchLibraryItems(libraryId)
                _uiState.update { it.copy(libraryBooks = items) }
                if (_uiState.value.activeTab == AudiobookshelfTab.SERIES) loadSeries(libraryId)
                if (_uiState.value.activeTab == AudiobookshelfTab.AUTHORS) loadAuthors(libraryId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            }
        }
    }

    private fun loadSeries(libraryId: String) {
        viewModelScope.launch {
            runCatching { apiClient.fetchSeries(libraryId) }
                .onSuccess { list -> _uiState.update { it.copy(seriesList = list) } }
                .onFailure { t -> _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) } }
        }
    }

    private fun loadAuthors(libraryId: String) {
        viewModelScope.launch {
            runCatching { apiClient.fetchAuthors(libraryId) }
                .onSuccess { list -> _uiState.update { it.copy(authorsList = list) } }
                .onFailure { t -> _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) } }
        }
    }

    fun openBookDetail(book: AudiobookshelfBookItem) {
        _uiState.update {
            it.copy(
                selectedBook = book,
                selectedBookBookmarks = emptyList(),
                selectedBookSmartRewindSec = 0
            )
        }
        viewModelScope.launch {
            val detail = runCatching { apiClient.fetchBookDetail(book.id) }.getOrDefault(book)
            runCatching { syncManager.reconcileBookWithRemote(detail) }
            val progressKey = syncManager.canonicalProgressKey(detail.id)
            val saved = progressStore.getProgress(progressKey)
            val rewind = progressStore.resolveResumePosition(progressKey)
            val bookmarks = progressStore.getBookmarks(progressKey)
            _uiState.update { cur ->
                if (cur.selectedBook?.id == detail.id) {
                    cur.copy(
                        selectedBook = detail.copy(
                            progress = saved?.let { p ->
                                AudiobookshelfMediaProgress(
                                    libraryItemId = detail.id,
                                    currentTimeMs = p.positionMs,
                                    durationMs = p.durationMs,
                                    progressFraction = if (p.durationMs > 0L) {
                                        (p.positionMs.toFloat() / p.durationMs.toFloat()).coerceIn(0f, 1f)
                                    } else 0f,
                                    isFinished = p.durationMs > 0L && p.positionMs >= (p.durationMs * 0.99f).toLong(),
                                    lastUpdateMs = p.updatedAtMs
                                )
                            } ?: detail.progress
                        ),
                        selectedBookSpeed = saved?.playbackSpeed ?: 1.0f,
                        selectedBookBookmarks = bookmarks,
                        selectedBookSmartRewindSec = if (rewind.appliedSmartRewind) {
                            (rewind.rewindAmountMs / 1000L).toInt().coerceAtLeast(1)
                        } else 0
                    )
                } else cur
            }
        }
    }

    fun openPinnedBookDetail(entity: AudiobookshelfPinnedBookEntity) {
        val tracks = AudiobookshelfJsonCodec.deserializeTracks(entity.tracksJson, entity.itemId)
        val chapters = AudiobookshelfJsonCodec.deserializeChapters(entity.chaptersJson)
        val book = AudiobookshelfBookItem(
            id = entity.itemId,
            libraryId = entity.libraryId,
            title = entity.title,
            subtitle = entity.subtitle,
            authorName = entity.authorName,
            narratorName = entity.narratorName,
            seriesName = entity.seriesName,
            seriesSequence = entity.seriesSequence,
            description = entity.description,
            durationMs = entity.durationMs,
            sizeBytes = entity.sizeBytes,
            numAudioFiles = tracks.size.coerceAtLeast(1),
            progress = AudiobookshelfMediaProgress(
                libraryItemId = entity.itemId,
                currentTimeMs = entity.resumePositionMs,
                durationMs = entity.durationMs,
                progressFraction = if (entity.durationMs > 0L) {
                    (entity.resumePositionMs.toFloat() / entity.durationMs.toFloat()).coerceIn(0f, 1f)
                } else 0f,
                isFinished = entity.isFinished,
                lastUpdateMs = entity.updatedAtMs
            ),
            chapters = chapters,
            tracks = tracks
        )
        openBookDetail(book)
    }

    fun dismissBookDetail() {
        _uiState.update { it.copy(selectedBook = null, selectedBookSmartRewindSec = 0) }
    }

    fun playBook(book: AudiobookshelfBookItem, explicitGlobalPositionMs: Long? = null) {
        viewModelScope.launch {
            val detail = if (book.tracks.isEmpty()) {
                runCatching { apiClient.fetchBookDetail(book.id) }.getOrDefault(book)
            } else book
            val progressKey = syncManager.canonicalProgressKey(detail.id)
            val saved = progressStore.getProgress(progressKey)
            val basePositionMs = explicitGlobalPositionMs ?: run {
                val rewind = progressStore.resolveResumePosition(progressKey)
                rewind.resumePositionMs.takeIf { it > 0L } ?: detail.progress?.currentTimeMs ?: 0L
            }
            val speed = saved?.playbackSpeed ?: _uiState.value.selectedBookSpeed

            val tracks = detail.tracks.ifEmpty {
                listOf(
                    com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfAudioTrack(
                        index = 0,
                        fileIno = "",
                        title = detail.title,
                        startOffsetMs = 0L,
                        durationMs = detail.effectiveDurationMs
                    )
                )
            }
            val resolved = AudiobookshelfProgressReconciler.resolveTrackAndOffsetMs(tracks, basePositionMs)
            val targetTrack = tracks.firstOrNull { it.index == resolved.trackIndex } ?: tracks.first()
            val queueItems = tracks.map { t ->
                val uriStr = AudiobookshelfUriCodec.buildAudioUri(
                    itemId = detail.id,
                    trackIndex = t.index,
                    fileIno = t.fileIno
                )
                GalleryMediaItem(
                    id = "abs:${detail.id}:${t.index}",
                    mediaStoreId = null,
                    uri = Uri.parse(uriStr),
                    displayName = if (tracks.size == 1) detail.title else "${detail.title} · ${t.title}",
                    mimeType = t.mimeType,
                    extension = t.ext,
                    sizeBytes = t.sizeBytes,
                    width = 0,
                    height = 0,
                    durationMs = t.durationMs,
                    dateModifiedSec = 0L,
                    dateTakenMs = 0L,
                    bucketId = "abs:${detail.id}",
                    bucketName = detail.authorName.ifBlank { detail.title },
                    relativePath = "",
                    isVideo = false,
                    mediaFamily = com.danielsapps.suite1337.core.media.MediaFamily.AUDIO
                )
            }
            val playItem = queueItems.firstOrNull { it.id == "abs:${detail.id}:${targetTrack.index}" }
                ?: queueItems.first()
            val session = runCatching { syncManager.startSession(detail.id) }.getOrNull()
            val chaptersToShow = session?.chapters?.ifEmpty { detail.chapters } ?: detail.chapters

            audioSessionController.playTrack(
                track = playItem,
                explicitStartPositionMs = resolved.offsetWithinTrackMs,
                applySavedResume = false,
                folderTracks = queueItems,
                folderNameOverride = detail.title
            )
            audioSessionController.setPlaybackSpeed(speed)
            audioSessionController.overrideCurrentChapters(
                chaptersToShow.mapIndexed { idx, ch ->
                    com.danielsapps.suite1337.core.player.MediaChapter(
                        index = idx + 1,
                        title = ch.title,
                        startMs = (ch.startMs - targetTrack.startOffsetMs).coerceAtLeast(0L),
                        endMs = (ch.endMs - targetTrack.startOffsetMs).coerceAtLeast(0L)
                    )
                }
            )
        }
    }

    fun jumpToChapter(book: AudiobookshelfBookItem, chapter: AudiobookshelfChapter) {
        playBook(book, explicitGlobalPositionMs = chapter.startMs)
    }

    fun setBookSpeed(book: AudiobookshelfBookItem, speed: Float) {
        val clamped = speed.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED)
        _uiState.update { it.copy(selectedBookSpeed = clamped) }
        audioSessionController.setPlaybackSpeed(clamped)
        viewModelScope.launch {
            val key = syncManager.canonicalProgressKey(book.id)
            val existing = progressStore.getProgress(key)
            progressStore.saveProgress(
                mediaUri = key,
                bucketId = "abs:abs_primary",
                title = book.title,
                positionMs = existing?.positionMs ?: book.progress?.currentTimeMs ?: 0L,
                durationMs = existing?.durationMs ?: book.effectiveDurationMs,
                playbackSpeed = clamped,
                isAudiobookMode = true,
                markPausedNow = false
            )
        }
    }

    fun setSleepTimerMinutes(minutes: Int?) {
        audioSessionController.setSleepTimerMinutes(minutes)
    }

    fun addBookmark(book: AudiobookshelfBookItem, label: String) {
        viewModelScope.launch {
            val curState = audioSessionController.state.value
            val posMs = if (curState.bucketId == "abs:${book.id}") curState.positionMs else {
                progressStore.getProgress(syncManager.canonicalProgressKey(book.id))?.positionMs
                    ?: book.progress?.currentTimeMs
                    ?: 0L
            }
            syncManager.addBookmark(book.id, posMs, label)
            val updated = progressStore.getBookmarks(syncManager.canonicalProgressKey(book.id))
            _uiState.update {
                it.copy(
                    selectedBookBookmarks = updated,
                    statusMessage = UiText.StringResource(R.string.abs_status_bookmark_saved)
                )
            }
        }
    }

    fun deleteBookmark(book: AudiobookshelfBookItem, bookmark: AudiobookBookmarkEntity) {
        viewModelScope.launch {
            syncManager.deleteBookmark(book.id, bookmark.id, bookmark.positionMs)
            val updated = progressStore.getBookmarks(syncManager.canonicalProgressKey(book.id))
            _uiState.update {
                it.copy(
                    selectedBookBookmarks = updated,
                    statusMessage = UiText.StringResource(R.string.abs_status_bookmark_deleted)
                )
            }
        }
    }

    fun syncBookNow(book: AudiobookshelfBookItem) {
        viewModelScope.launch {
            val outcome = syncManager.reconcileBookWithRemote(book)
            val msgRes = when (outcome) {
                AbsManualSyncOutcome.REMOTE_NEWER_APPLIED -> R.string.abs_status_sync_remote_newer
                AbsManualSyncOutcome.LOCAL_NEWER_PUSHED -> R.string.abs_status_sync_local_pushed
                AbsManualSyncOutcome.IN_SYNC -> R.string.abs_status_sync_up_to_date
                AbsManualSyncOutcome.QUEUED_OFFLINE -> R.string.error_audiobookshelf_unreachable
            }
            _uiState.update { it.copy(statusMessage = UiText.StringResource(msgRes)) }
            openBookDetail(book)
        }
    }

    fun markBookFinished(book: AudiobookshelfBookItem, finished: Boolean) {
        viewModelScope.launch {
            val dur = book.effectiveDurationMs
            syncManager.recordProgressUpdate(
                itemId = book.id,
                title = book.title,
                positionMs = if (finished) dur else 0L,
                durationMs = dur,
                playbackSpeed = _uiState.value.selectedBookSpeed,
                isFinished = finished,
                markPausedNow = true
            )
            refreshAll()
        }
    }

    fun pinBookOffline(book: AudiobookshelfBookItem) {
        viewModelScope.launch {
            try {
                val enqueued = offlineCacheManager.enqueuePinAudiobook(book)
                val msg = if (enqueued) {
                    UiText.StringResource(R.string.abs_status_pin_queued, book.title)
                } else {
                    UiText.StringResource(R.string.abs_status_pin_already, book.title)
                }
                _uiState.update { it.copy(statusMessage = msg) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(t)) }
            }
        }
    }

    fun unpinBook(itemId: String, title: String) {
        viewModelScope.launch {
            offlineCacheManager.unpinBook(itemId)
            _uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.abs_status_unpinned, title))
            }
        }
    }

    fun clearPinnedCache() {
        viewModelScope.launch {
            offlineCacheManager.clearPinnedCache()
            _uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.abs_status_cache_cleared))
            }
        }
    }

    fun flushPendingSync() {
        viewModelScope.launch {
            val count = syncManager.flushPendingQueue()
            _uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.abs_status_sync_flushed, count))
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    companion object {
        fun factory(
            apiClient: AudiobookshelfApiClient,
            syncManager: AudiobookshelfSessionSyncManager,
            offlineCacheManager: AudiobookshelfOfflineCacheManager,
            progressStore: PlaybackProgressStore,
            configRepository: ServerConfigRepository,
            endpointResolver: TwoTierEndpointResolver,
            audioSessionController: FolderAudioSessionController,
            initialTab: AudiobookshelfTab = AudiobookshelfTab.IN_PROGRESS
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AudiobookshelfBrowserViewModel(
                    apiClient = apiClient,
                    syncManager = syncManager,
                    offlineCacheManager = offlineCacheManager,
                    progressStore = progressStore,
                    configRepository = configRepository,
                    endpointResolver = endpointResolver,
                    audioSessionController = audioSessionController,
                    initialTab = initialTab
                ) as T
        }
    }
}
