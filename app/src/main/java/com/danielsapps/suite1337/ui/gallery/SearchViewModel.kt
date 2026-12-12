package com.danielsapps.suite1337.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.OfflineMediaSearchEngine
import com.danielsapps.suite1337.core.gallery.SearchMatchResult
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.local.TagCountRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.Locale

data class SearchUiState(
    val query: String = "",
    val scopedBucketId: String? = null,
    val scopedFolderName: String? = null,
    val selectedTags: Set<String> = emptySet(),
    val selectedExtension: String? = null,
    val suggestedTags: List<TagCountRow> = emptyList(),
    val results: List<SearchMatchResult> = emptyList(),
    val totalLibraryCount: Int = 0,
    val totalPhotoCount: Int = 0,
    val taggedPhotoCount: Int = 0,
    val isIndexingExif: Boolean = false,
    val selectedItemIds: Set<String> = emptySet(),
    val mediaGridColumns: Int = GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS,
    val thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP
) {
    val untaggedPhotoCount: Int
        get() = (totalPhotoCount - taggedPhotoCount).coerceAtLeast(0)

    val isQueryActive: Boolean
        get() = query.isNotBlank() || selectedTags.isNotEmpty() || selectedExtension != null

    val isSelectionMode: Boolean
        get() = selectedItemIds.isNotEmpty()
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class SearchViewModel(
    private val repository: MediaStoreRepository,
    private val searchEngine: OfflineMediaSearchEngine,
    private val mediaTagDao: MediaTagDao,
    private val metadataCacheDao: MediaMetadataCacheDao,
    private val settingsPreferences: AppSettingsPreferences? = null,
    initialQuery: String = "",
    initialBucketId: String? = null,
    private val lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null
) : ViewModel() {

    private val queryFlow = MutableStateFlow(initialQuery)
    private val debouncedQueryFlow = queryFlow.debounce(150L)
    private val scopedBucketIdFlow = MutableStateFlow(initialBucketId?.takeIf { it.isNotBlank() })
    private val selectedTagsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val selectedExtensionFlow = MutableStateFlow<String?>(null)
    private val isIndexingFlow = MutableStateFlow(false)
    private val selectedItemIdsFlow = MutableStateFlow<Set<String>>(emptySet())

    private val allItemsFlow = combine(
        repository.observeAllMedia()
            .catch { err ->
                if (err is CancellationException) throw err
                emit(emptyList())
            },
        lanGalleryRepository?.observeVisibleLanMediaItems() ?: flowOf(emptyList())
    ) { localItems, lanItems ->
        if (lanItems.isEmpty()) localItems else localItems + lanItems
    }
    private val topTagsFlow = mediaTagDao.observeTopTags(limit = 40)
        .catch { err ->
            if (err is CancellationException) throw err
            emit(emptyList())
        }
    private val aiTaggedCountFlow = mediaTagDao.observeAiTaggedItemCount()
        .catch { err ->
            if (err is CancellationException) throw err
            emit(0)
        }
    private val settingsFlow = settingsPreferences?.settingsFlow ?: flowOf(AppSettings())

    private val libraryBundleFlow = combine(
        allItemsFlow,
        topTagsFlow,
        aiTaggedCountFlow,
        settingsFlow
    ) { items, topTags, aiTaggedCount, settings ->
        LibraryBundle(items, topTags, aiTaggedCount, settings)
    }

    private val searchResultsFlow = combine(
        libraryBundleFlow,
        debouncedQueryFlow,
        scopedBucketIdFlow,
        selectedTagsFlow,
        selectedExtensionFlow
    ) { library, debouncedQuery, bucketId, selTags, ext ->
        SearchExecutionInput(library, debouncedQuery, bucketId, selTags, ext)
    }.flatMapLatest { input ->
        flow {
            val computed = executeSearchOnIo(input)
            emit(computed)
        }.flowOn(Dispatchers.IO)
    }

    val uiState: StateFlow<SearchUiState> = combine(
        searchResultsFlow,
        queryFlow,
        isIndexingFlow,
        selectedItemIdsFlow
    ) { computed, liveQuery, indexing, selIds ->
        val matchedIds = computed.results.mapTo(HashSet(computed.results.size)) { it.item.id }
        val validSelection = selIds.filterTo(HashSet()) { it in matchedIds }
        SearchUiState(
            query = liveQuery,
            scopedBucketId = computed.scopedBucketId,
            scopedFolderName = computed.scopedFolderName,
            selectedTags = computed.selectedTags,
            selectedExtension = computed.selectedExtension,
            suggestedTags = computed.suggestedTags,
            results = computed.results,
            totalLibraryCount = computed.totalLibraryCount,
            totalPhotoCount = computed.totalPhotoCount,
            taggedPhotoCount = computed.taggedPhotoCount,
            isIndexingExif = indexing,
            selectedItemIds = validSelection,
            mediaGridColumns = computed.mediaGridColumns,
            thumbnailFitMode = computed.thumbnailFitMode
        )
    }
        .catch { err ->
            if (err is CancellationException) throw err
            emit(SearchUiState(query = queryFlow.value))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = SearchUiState(
                query = initialQuery,
                scopedBucketId = initialBucketId?.takeIf { it.isNotBlank() }
            )
        )

    private suspend fun executeSearchOnIo(input: SearchExecutionInput): ComputedSearchResults {
        val rawQuery = input.debouncedQuery
        val library = input.library
        val settings = library.settings
        val includeHidden = settings.showHiddenFolders && settings.isHiddenFoldersFeatureEnabled
        val uniqueItems = library.items
            .filter { item ->
                val hiddenOk = includeHidden ||
                    (!item.isHiddenFile && !item.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX))
                val lanOk = lanGalleryRepository?.let { repo ->
                    repo.isLanBucketPermitted(item.bucketId) && repo.isRemoteMediaUriPermitted(item.uri.toString())
                } ?: true
                hiddenOk && lanOk
            }
            .distinctBy { it.id }
        val scopedBucketId = input.scopedBucketId
        val scopedFolderName = scopedBucketId?.let { targetBucket ->
            uniqueItems.firstOrNull { it.bucketId == targetBucket }?.bucketName
                ?: targetBucket.substringAfterLast('/').ifBlank { targetBucket }
        }
        val scopedItems = if (scopedBucketId != null) {
            uniqueItems.filter { it.bucketId == scopedBucketId }
        } else {
            uniqueItems
        }
        val isActive = rawQuery.isNotBlank() ||
            input.selectedTags.isNotEmpty() ||
            input.selectedExtension != null
        val matches = if (!isActive) {
            emptyList()
        } else {
            try {
                val tokens = rawQuery.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                val uriPool = LinkedHashSet<String>()
                tokens.forEach { token ->
                    val clean = token.trimStart('.')
                    if (clean.length >= 2) {
                        uriPool.addAll(mediaTagDao.searchUrisByTag(clean, limit = 5_000))
                        uriPool.addAll(metadataCacheDao.searchUrisByText(clean, limit = 5_000))
                    }
                }
                input.selectedTags.forEach { tag ->
                    uriPool.addAll(mediaTagDao.searchUrisByTag(tag, limit = 5_000))
                }
                val visibleUriSet = scopedItems.mapTo(HashSet(scopedItems.size)) { it.uri.toString() }
                val candidateUris = if (uriPool.isNotEmpty()) {
                    uriPool.filter { it in visibleUriSet }
                } else if (scopedItems.size <= 1_500) {
                    visibleUriSet.toList()
                } else {
                    emptyList()
                }
                val metadataByUri = if (candidateUris.isNotEmpty()) {
                    metadataCacheDao.getByUrisChunked(candidateUris).associateBy { it.uri }
                } else emptyMap()
                val tagsByUri = if (candidateUris.isNotEmpty()) {
                    mediaTagDao.getTagsForUrisChunked(candidateUris).groupBy { it.uri }
                } else emptyMap()

                OfflineMediaSearchEngine.search(
                    items = scopedItems,
                    rawQuery = rawQuery,
                    selectedTags = input.selectedTags,
                    extensionFilter = input.selectedExtension,
                    metadataByUri = metadataByUri,
                    tagsByUri = tagsByUri,
                    includeHiddenFolders = includeHidden,
                    scopedBucketId = scopedBucketId
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
        }
        val deduplicatedTags = library.topTags
            .filter { it.tag.isNotBlank() }
            .distinctBy { it.tag.trim().lowercase(Locale.US) }
        val photoCount = scopedItems.count { it.isImage && !it.isVideo && !it.isAudio }
        return ComputedSearchResults(
            scopedBucketId = scopedBucketId,
            scopedFolderName = scopedFolderName,
            selectedTags = input.selectedTags,
            selectedExtension = input.selectedExtension,
            suggestedTags = deduplicatedTags,
            results = matches,
            totalLibraryCount = scopedItems.size,
            totalPhotoCount = photoCount,
            taggedPhotoCount = library.aiTaggedCount.coerceIn(0, photoCount),
            mediaGridColumns = GalleryGridSizing.clampMediaColumns(settings.mediaGridColumns),
            thumbnailFitMode = settings.thumbnailFitMode
        )
    }

    init {
        triggerBackgroundExifIndexing()
    }

    fun triggerBackgroundExifIndexing() {
        if (isIndexingFlow.value) return
        viewModelScope.launch {
            isIndexingFlow.value = true
            runCatching {
                val snapshot = repository.loadAllVisibleMediaSnapshot()
                withContext(Dispatchers.IO) {
                    var offset = 0
                    val chunkSize = 300
                    while (offset < snapshot.size) {
                        val end = minOf(offset + chunkSize, snapshot.size)
                        val slice = snapshot.subList(offset, end)
                        searchEngine.indexMissingMetadata(slice, maxItemsPerPass = chunkSize)
                        offset = end
                        yield()
                    }
                }
            }
            isIndexingFlow.value = false
        }
    }

    fun updateQuery(newQuery: String) {
        queryFlow.value = newQuery
    }

    fun clearScopedFolder() {
        scopedBucketIdFlow.value = null
    }

    fun toggleTagChip(tag: String) {
        val cur = selectedTagsFlow.value
        selectedTagsFlow.value = if (tag in cur) cur - tag else cur + tag
    }

    fun selectExtensionFilter(ext: String?) {
        selectedExtensionFlow.value = if (selectedExtensionFlow.value == ext) null else ext
    }

    fun clearAllFilters() {
        queryFlow.value = ""
        selectedTagsFlow.value = emptySet()
        selectedExtensionFlow.value = null
    }

    fun toggleSelectItem(itemId: String) {
        val cur = selectedItemIdsFlow.value
        selectedItemIdsFlow.value = if (itemId in cur) cur - itemId else cur + itemId
    }

    fun clearSelection() {
        selectedItemIdsFlow.value = emptySet()
    }

    fun setMediaGridColumns(columns: Int) {
        val prefs = settingsPreferences ?: return
        viewModelScope.launch {
            prefs.setMediaGridColumns(GalleryGridSizing.clampMediaColumns(columns))
        }
    }

    fun toggleThumbnailFitMode() {
        val prefs = settingsPreferences ?: return
        viewModelScope.launch {
            prefs.toggleThumbnailFitMode()
        }
    }

    private data class LibraryBundle(
        val items: List<GalleryMediaItem>,
        val topTags: List<TagCountRow>,
        val aiTaggedCount: Int,
        val settings: AppSettings
    )

    private data class SearchExecutionInput(
        val library: LibraryBundle,
        val debouncedQuery: String,
        val scopedBucketId: String?,
        val selectedTags: Set<String>,
        val selectedExtension: String?
    )

    private data class ComputedSearchResults(
        val scopedBucketId: String?,
        val scopedFolderName: String?,
        val selectedTags: Set<String>,
        val selectedExtension: String?,
        val suggestedTags: List<TagCountRow>,
        val results: List<SearchMatchResult>,
        val totalLibraryCount: Int,
        val totalPhotoCount: Int,
        val taggedPhotoCount: Int,
        val mediaGridColumns: Int,
        val thumbnailFitMode: ThumbnailFitMode
    )

    companion object {
        fun factory(
            repository: MediaStoreRepository,
            searchEngine: OfflineMediaSearchEngine,
            mediaTagDao: MediaTagDao,
            metadataCacheDao: MediaMetadataCacheDao,
            settingsPreferences: AppSettingsPreferences? = null,
            initialQuery: String = "",
            initialBucketId: String? = null,
            lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SearchViewModel(
                    repository = repository,
                    searchEngine = searchEngine,
                    mediaTagDao = mediaTagDao,
                    metadataCacheDao = metadataCacheDao,
                    settingsPreferences = settingsPreferences,
                    initialQuery = initialQuery,
                    initialBucketId = initialBucketId,
                    lanGalleryRepository = lanGalleryRepository
                ) as T
            }
        }
    }
}
