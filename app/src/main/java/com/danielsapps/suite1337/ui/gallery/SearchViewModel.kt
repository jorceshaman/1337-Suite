package com.danielsapps.suite1337.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GallerySortOption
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

enum class SearchModeFilter {
    ALL,
    SEMANTIC_AI,
    SCREENSHOT_OCR,
    SPOKEN_VIDEO
}

data class SearchUiState(
    val query: String = "",
    val scopedBucketId: String? = null,
    val scopedFolderName: String? = null,
    val selectedTags: Set<String> = emptySet(),
    val selectedExtension: String? = null,
    val modeFilter: SearchModeFilter = SearchModeFilter.ALL,
    val semanticModelInstalled: Boolean = false,
    val suggestedTags: List<TagCountRow> = emptyList(),
    val results: List<SearchMatchResult> = emptyList(),
    val totalLibraryCount: Int = 0,
    val totalPhotoCount: Int = 0,
    val taggedPhotoCount: Int = 0,
    val isIndexingExif: Boolean = false,
    val selectedItemIds: Set<String> = emptySet(),
    val mediaGridColumns: Int = GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS,
    val thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    val sortOption: GallerySortOption = GallerySortOption.DATE_DESC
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
    private val lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null,
    private val clipTextEncoderEngine: com.danielsapps.suite1337.core.ai.local.ClipTextEncoderEngine? = null,
    private val mediaClipEmbeddingDao: com.danielsapps.suite1337.data.local.MediaClipEmbeddingDao? = null,
    private val videoTranscriptIndexDao: com.danielsapps.suite1337.data.local.VideoTranscriptIndexDao? = null
) : ViewModel() {

    private val queryFlow = MutableStateFlow(initialQuery)
    private val debouncedQueryFlow = queryFlow.debounce(150L)
    private val scopedBucketIdFlow = MutableStateFlow(initialBucketId?.takeIf { it.isNotBlank() })
    private val selectedTagsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val selectedExtensionFlow = MutableStateFlow<String?>(null)
    private val modeFilterFlow = MutableStateFlow(SearchModeFilter.ALL)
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
        combine(selectedExtensionFlow, modeFilterFlow) { ext, mode -> ext to mode }
    ) { library, debouncedQuery, bucketId, selTags, (ext, mode) ->
        SearchExecutionInput(library, debouncedQuery, bucketId, selTags, ext, mode)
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
            modeFilter = computed.modeFilter,
            semanticModelInstalled = clipTextEncoderEngine?.isSemanticTextModelInstalled() == true,
            suggestedTags = computed.suggestedTags,
            results = computed.results,
            totalLibraryCount = computed.totalLibraryCount,
            totalPhotoCount = computed.totalPhotoCount,
            taggedPhotoCount = computed.taggedPhotoCount,
            isIndexingExif = indexing,
            selectedItemIds = validSelection,
            mediaGridColumns = computed.mediaGridColumns,
            thumbnailFitMode = computed.thumbnailFitMode,
            sortOption = computed.sortOption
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

                val rawMatches = OfflineMediaSearchEngine.search(
                    items = scopedItems,
                    rawQuery = rawQuery,
                    selectedTags = input.selectedTags,
                    extensionFilter = input.selectedExtension,
                    metadataByUri = metadataByUri,
                    tagsByUri = tagsByUri,
                    includeHiddenFolders = includeHidden,
                    scopedBucketId = scopedBucketId
                )
                val itemComparator = GallerySortComparators.mediaComparator(settings.sortOption)
                val baseMatches = when (input.modeFilter) {
                    SearchModeFilter.SCREENSHOT_OCR -> rawMatches.filter {
                        it.item.bucketName.contains("screenshot", ignoreCase = true) ||
                            metadataByUri[it.item.uri.toString()]?.aiOcrText.isNullOrBlank().not()
                    }
                    SearchModeFilter.SPOKEN_VIDEO -> emptyList()
                    else -> rawMatches
                }.sortedWith { a, b -> itemComparator.compare(a.item, b.item) }

                val merged = LinkedHashMap<String, SearchMatchResult>(baseMatches.size + 32)
                baseMatches.forEach { merged[it.item.id] = it }

                // Semantic natural-language CLIP text-to-image search
                if ((input.modeFilter == SearchModeFilter.ALL || input.modeFilter == SearchModeFilter.SEMANTIC_AI) &&
                    rawQuery.trim().length >= 3 &&
                    clipTextEncoderEngine?.isSemanticTextModelInstalled() == true &&
                    mediaClipEmbeddingDao != null
                ) {
                    val queryVec = clipTextEncoderEngine.encodeTextQuery(rawQuery).getOrNull()
                    if (queryVec != null && queryVec.isNotEmpty()) {
                        val itemByUri = scopedItems.associateBy { it.uri.toString() }
                        val candidates = mediaClipEmbeddingDao.getAll()
                            .filter { it.uri in itemByUri }
                            .map { it.uri to it.embeddingFp16 }
                        val semMatches = com.danielsapps.suite1337.core.ai.local.ClipSemanticSearchMath
                            .rankByCosineSimilarity(
                                queryVector = queryVec,
                                candidates = candidates,
                                dim = queryVec.size,
                                minSimilarity = 0.21f,
                                topK = 60
                            )
                        for (sm in semMatches) {
                            val item = itemByUri[sm.uri] ?: continue
                            val badge = com.danielsapps.suite1337.core.ui.UiText.StringResource(
                                com.danielsapps.suite1337.R.string.ai_semantic_match_badge,
                                sm.percentMatch
                            )
                            val existing = merged[item.id]
                            merged[item.id] = if (existing != null) {
                                existing.copy(matchBadges = existing.matchBadges + badge)
                            } else {
                                SearchMatchResult(item = item, matchBadges = listOf(badge))
                            }
                        }
                    }
                }

                // Video spoken-word (.srt / transcript index) timestamp search
                if ((input.modeFilter == SearchModeFilter.ALL || input.modeFilter == SearchModeFilter.SPOKEN_VIDEO) &&
                    rawQuery.trim().length >= 2 &&
                    videoTranscriptIndexDao != null
                ) {
                    val itemByUri = scopedItems.associateBy { it.uri.toString() }
                    val cues = videoTranscriptIndexDao.searchSpokenCues(rawQuery.trim(), limit = 200)
                    val firstCueByUri = LinkedHashMap<String, com.danielsapps.suite1337.data.local.VideoTranscriptIndexEntity>()
                    for (cue in cues) {
                        if (cue.uri in itemByUri && cue.uri !in firstCueByUri) {
                            firstCueByUri[cue.uri] = cue
                        }
                    }
                    firstCueByUri.forEach { (uri, cue) ->
                        val item = itemByUri[uri] ?: return@forEach
                        val totalSec = (cue.startMs / 1000L).coerceAtLeast(0L)
                        val stamp = String.format(Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
                        val badge = com.danielsapps.suite1337.core.ui.UiText.StringResource(
                            com.danielsapps.suite1337.R.string.ai_spoken_match_badge,
                            stamp
                        )
                        val existing = merged[item.id]
                        merged[item.id] = if (existing != null) {
                            existing.copy(
                                matchBadges = existing.matchBadges + badge,
                                matchedSpokenTimestampMs = cue.startMs,
                                matchedSpokenSnippet = cue.text
                            )
                        } else {
                            SearchMatchResult(
                                item = item,
                                matchBadges = listOf(badge),
                                matchedSpokenTimestampMs = cue.startMs,
                                matchedSpokenSnippet = cue.text
                            )
                        }
                    }
                }
                merged.values.toList()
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
            modeFilter = input.modeFilter,
            suggestedTags = deduplicatedTags,
            results = matches,
            totalLibraryCount = scopedItems.size,
            totalPhotoCount = photoCount,
            taggedPhotoCount = library.aiTaggedCount.coerceIn(0, photoCount),
            mediaGridColumns = GalleryGridSizing.clampMediaColumns(settings.mediaGridColumns),
            thumbnailFitMode = settings.thumbnailFitMode,
            sortOption = settings.sortOption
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

    fun selectModeFilter(mode: SearchModeFilter) {
        modeFilterFlow.value = mode
    }

    fun clearAllFilters() {
        queryFlow.value = ""
        selectedTagsFlow.value = emptySet()
        selectedExtensionFlow.value = null
        modeFilterFlow.value = SearchModeFilter.ALL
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
        val selectedExtension: String?,
        val modeFilter: SearchModeFilter = SearchModeFilter.ALL
    )

    private data class ComputedSearchResults(
        val scopedBucketId: String?,
        val scopedFolderName: String?,
        val selectedTags: Set<String>,
        val selectedExtension: String?,
        val modeFilter: SearchModeFilter = SearchModeFilter.ALL,
        val suggestedTags: List<TagCountRow>,
        val results: List<SearchMatchResult>,
        val totalLibraryCount: Int,
        val totalPhotoCount: Int,
        val taggedPhotoCount: Int,
        val mediaGridColumns: Int,
        val thumbnailFitMode: ThumbnailFitMode,
        val sortOption: GallerySortOption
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
            lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null,
            clipTextEncoderEngine: com.danielsapps.suite1337.core.ai.local.ClipTextEncoderEngine? = null,
            mediaClipEmbeddingDao: com.danielsapps.suite1337.data.local.MediaClipEmbeddingDao? = null,
            videoTranscriptIndexDao: com.danielsapps.suite1337.data.local.VideoTranscriptIndexDao? = null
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
                    lanGalleryRepository = lanGalleryRepository,
                    clipTextEncoderEngine = clipTextEncoderEngine,
                    mediaClipEmbeddingDao = mediaClipEmbeddingDao,
                    videoTranscriptIndexDao = videoTranscriptIndexDao
                ) as T
            }
        }
    }
}
