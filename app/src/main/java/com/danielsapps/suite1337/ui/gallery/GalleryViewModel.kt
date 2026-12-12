package com.danielsapps.suite1337.ui.gallery

import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.FolderCategoryType
import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderRollup
import com.danielsapps.suite1337.core.gallery.FolderRulesSnapshot
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRepository
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRuleMode
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.gallery.RollupKind
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFilterPreferences
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GalleryPreferencesState
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GalleryUiState(
    val preferences: GalleryPreferencesState = GalleryPreferencesState(),
    val visibleFolders: List<GalleryFolder> = emptyList(),
    val allDiscoveredFolders: List<GalleryFolder> = emptyList(),
    val allMediaItems: List<GalleryMediaItem> = emptyList(),
    val mediaFilter: GalleryMediaFilter = GalleryMediaFilter.ALL,
    val searchQuery: String = "",
    val selectedIds: Set<String> = emptySet(),
    val selectedFolderBucketIds: Set<String> = emptySet(),
    val explicitSelectionMode: Boolean = false,
    val lastExcludedUndoBucketIds: Set<String> = emptySet(),
    val isTransferring: Boolean = false,
    val statusMessage: UiText? = null,
    val pendingDeleteIntentSender: IntentSender? = null,
    val folderRulesSnapshot: FolderRulesSnapshot = FolderRulesSnapshot(),
    val eligibleFoldersOnly: Boolean = false,
    val sectionPartition: com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartition =
        com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartition(
            mainFolders = emptyList(),
            hiddenFolders = emptyList(),
            lanFolders = emptyList(),
            visibleSections = listOf(com.danielsapps.suite1337.core.gallery.lan.GallerySection.MAIN),
            effectiveFilter = com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter.ALL
        ),
    val collapsedSections: Set<com.danielsapps.suite1337.core.gallery.lan.GallerySection> = emptySet(),
    val lanGalleryVisibilityPolicy: com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy =
        com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.PER_FOLDER_SETTING,
    val showUnlockedLanFolders: Boolean = true
) {
    val selectionMode: Boolean get() = explicitSelectionMode || selectedIds.isNotEmpty()
    val folderSelectionMode: Boolean get() = selectedFolderBucketIds.isNotEmpty()
    val selectedItems: List<GalleryMediaItem>
        get() = allMediaItems.filter { it.id in selectedIds }
    val selectedFolders: List<GalleryFolder>
        get() = visibleFolders.filter { it.bucketId in selectedFolderBucketIds }
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class GalleryViewModel(
    private val repository: MediaStoreRepository,
    private val preferences: GalleryFilterPreferences,
    private val fileOperations: GalleryFileOperations,
    private val fileTransferManager: FileTransferManager? = null,
    private val recycleBinManager: RecycleBinManager? = null,
    private val settingsPreferences: AppSettingsPreferences? = null,
    private val folderVisibilityRepository: FolderVisibilityRepository? = null,
    private val coroutineScopeOverride: CoroutineScope? = null,
    private val lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null,
    private val privacyLockManager: com.danielsapps.suite1337.core.settings.PrivacyLockManager? = null
) : ViewModel() {

    private val vmScope: CoroutineScope = coroutineScopeOverride ?: viewModelScope

    @Volatile private var latestVisibleFolders: List<GalleryFolder> = emptyList()
    @Volatile private var latestAllMediaItems: List<GalleryMediaItem> = emptyList()
    @Volatile private var latestPreferences: GalleryPreferencesState = GalleryPreferencesState()

    private val searchQueryFlow = MutableStateFlow("")
    private val mediaFilterFlow = MutableStateFlow(GalleryMediaFilter.ALL)
    private val selectedIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    private val explicitSelectionModeFlow = MutableStateFlow(false)
    private val selectedFoldersFlow = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: Set<String> get() = selectedIdsFlow.value
    val selectedFolderBucketIds: Set<String> get() = selectedFoldersFlow.value
    private val lastExcludedUndoFlow = MutableStateFlow<Set<String>>(emptySet())
    private val isTransferringFlow = MutableStateFlow(false)
    private val statusMessageFlow = MutableStateFlow<UiText?>(null)
    private val pendingDeleteSenderFlow = MutableStateFlow<IntentSender?>(null)
    private val activeSectionFilterFlow = MutableStateFlow(com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter.ALL)
    private val collapsedSectionsFlow = MutableStateFlow<Set<com.danielsapps.suite1337.core.gallery.lan.GallerySection>>(emptySet())

    private val debouncedSearchQueryFlow = searchQueryFlow.debounce { q ->
        if (q.isEmpty()) 0L else 180L
    }

    private val visibleFoldersFlow = debouncedSearchQueryFlow.flatMapLatest { query ->
        repository.observeFolders(searchQuery = query)
    }

    private val allDiscoveredFoldersFlow = repository.observeAllDiscoveredFolders()

    private val visibleLanFoldersFlow = combine(
        debouncedSearchQueryFlow,
        preferences.preferencesFlow
    ) { query, prefs -> query to prefs.sortOption }
        .flatMapLatest { (query, sortOpt) ->
            lanGalleryRepository?.observeVisibleLanFolders(searchQuery = query, sortOption = sortOpt)
                ?: kotlinx.coroutines.flow.flowOf(emptyList())
        }

    private val allMediaFlow = combine(
        mediaFilterFlow,
        debouncedSearchQueryFlow
    ) { filter, query -> filter to query }
        .flatMapLatest { (filter, query) ->
            combine(
                repository.observeAllMedia(filter = filter, searchQuery = query),
                lanGalleryRepository?.observeVisibleLanMediaItems(filter = filter, searchQuery = query)
                    ?: kotlinx.coroutines.flow.flowOf(emptyList())
            ) { localItems, lanItems ->
                if (lanItems.isEmpty()) localItems else localItems + lanItems
            }
        }
        .onStart { emit(latestAllMediaItems) }

    val uiState: StateFlow<GalleryUiState> = combine(
        combine(
            preferences.preferencesFlow,
            visibleFoldersFlow,
            allDiscoveredFoldersFlow,
            allMediaFlow,
            visibleLanFoldersFlow
        ) { prefs, folders, allFolders, media, lanFolders ->
            Quint(prefs, folders, allFolders, media, lanFolders)
        },
        combine(
            mediaFilterFlow,
            searchQueryFlow,
            selectedIdsFlow,
            selectedFoldersFlow,
            lastExcludedUndoFlow
        ) { filter, query, selected, selectedFolders, undoBuckets ->
            SelectionSlice(filter, query, selected, selectedFolders, undoBuckets)
        },
        combine(
            isTransferringFlow,
            statusMessageFlow,
            pendingDeleteSenderFlow,
            explicitSelectionModeFlow,
            combine(activeSectionFilterFlow, collapsedSectionsFlow) { f, c -> f to c }
        ) { transferring, msg, sender, explicitSel, sectionUi ->
            TransferSlice(transferring, msg, sender, explicitSel, sectionUi.first, sectionUi.second)
        },
        folderVisibilityRepository?.rulesSnapshotFlow ?: kotlinx.coroutines.flow.flowOf(FolderRulesSnapshot()),
        combine(
            settingsPreferences?.settingsFlow ?: kotlinx.coroutines.flow.flowOf(AppSettings()),
            privacyLockManager?.isUnlocked ?: kotlinx.coroutines.flow.flowOf(true)
        ) { s, unlocked -> s to unlocked }
    ) { data, sel, transfer, rulesSnapshot, (appSettings, privacyUnlocked) ->
        val eligibleOnly = FolderVisibilityScope.GALLERY in appSettings.eligibleFoldersOnlyScopes
        val scopedFolders = FolderVisibilityRepository.applyCategoryAndVisibilityToFolders(
            folders = data.second,
            snapshot = rulesSnapshot,
            scope = FolderVisibilityScope.GALLERY,
            eligibleFoldersOnly = eligibleOnly
        )
        val sortedScopedFolders = if (data.first.sortOption == GallerySortOption.FOLDER_TYPE) {
            scopedFolders.sortedWith(FolderVisibilityRepository.folderTypeComparator())
        } else {
            scopedFolders
        }
        val effectiveHiddenUnlocked = com.danielsapps.suite1337.core.gallery.lan.LanGalleryVisibilityEvaluator
            .isEffectiveHiddenUnlocked(
                showHiddenFolders = appSettings.showHiddenFolders,
                isHiddenFoldersFeatureEnabled = appSettings.isHiddenFoldersFeatureEnabled,
                requirePrivacyAuth = appSettings.requirePrivacyAuth,
                isPrivacyUnlocked = privacyUnlocked
            )
        val partition = com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartitioner.partition(
            localFolders = sortedScopedFolders,
            visibleLanFolders = data.fifth,
            effectiveHiddenUnlocked = effectiveHiddenUnlocked,
            activeFilter = transfer.activeSectionFilter
        )
        val combinedVisibleFolders = partition.mainFolders + partition.hiddenFolders + partition.lanFolders
        GalleryUiState(
            preferences = data.first,
            visibleFolders = combinedVisibleFolders,
            allDiscoveredFolders = FolderVisibilityRepository.applyCategoryAndVisibilityToFolders(
                folders = data.third,
                snapshot = rulesSnapshot,
                scope = FolderVisibilityScope.GLOBAL_APP,
                eligibleFoldersOnly = false
            ),
            allMediaItems = data.fourth,
            mediaFilter = sel.filter,
            searchQuery = sel.query,
            selectedIds = sel.selectedIds,
            selectedFolderBucketIds = sel.selectedFolders,
            explicitSelectionMode = transfer.explicitSelectionMode,
            lastExcludedUndoBucketIds = sel.undoBuckets,
            isTransferring = transfer.transferring,
            statusMessage = transfer.msg,
            pendingDeleteIntentSender = transfer.sender,
            folderRulesSnapshot = rulesSnapshot,
            eligibleFoldersOnly = eligibleOnly,
            sectionPartition = partition,
            collapsedSections = transfer.collapsedSections,
            lanGalleryVisibilityPolicy = appSettings.lanGalleryVisibilityPolicy,
            showUnlockedLanFolders = appSettings.showUnlockedLanFolders
        )
    }.onEach { state ->
        latestVisibleFolders = state.visibleFolders
        latestAllMediaItems = state.allMediaItems
        latestPreferences = state.preferences
    }.stateIn(
        scope = vmScope,
        started = SharingStarted.Lazily,
        initialValue = GalleryUiState()
    )

    init {
        if (lanGalleryRepository != null) {
            vmScope.launch {
                lanGalleryRepository.refreshAllVisible()
            }
        }
    }

    fun refresh() {
        repository.refresh()
        if (lanGalleryRepository != null) {
            vmScope.launch { lanGalleryRepository.refreshAllVisible() }
        }
    }

    fun setSectionFilter(filter: com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter) {
        activeSectionFilterFlow.value = filter
    }

    fun toggleSectionCollapsed(section: com.danielsapps.suite1337.core.gallery.lan.GallerySection) {
        collapsedSectionsFlow.update { current ->
            if (section in current) current - section else current + section
        }
    }

    fun setLanGalleryVisibilityPolicy(policy: com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy) {
        vmScope.launch { preferences.setLanGalleryVisibilityPolicy(policy) }
    }

    fun setShowUnlockedLanFolders(show: Boolean) {
        vmScope.launch { preferences.setShowUnlockedLanFolders(show) }
    }

    fun setLanFolderTieToHidden(folderId: String, tieToHidden: Boolean) {
        val repo = lanGalleryRepository ?: return
        vmScope.launch { repo.setTieToHiddenToggle(folderId, tieToHidden) }
    }

    fun refreshLanFolder(folderId: String, displayName: String) {
        val repo = lanGalleryRepository ?: return
        statusMessageFlow.value = UiText.StringResource(R.string.lan_gallery_snackbar_refreshing, displayName)
        vmScope.launch { repo.refreshFolder(folderId) }
    }

    fun removeLanFolder(folderId: String, displayName: String) {
        val repo = lanGalleryRepository ?: return
        vmScope.launch {
            repo.removeFolder(folderId)
            statusMessageFlow.value = UiText.StringResource(R.string.lan_gallery_snackbar_removed, displayName)
        }
    }

    fun generateLanFolderThumbnails(bucketId: String) {
        lanGalleryRepository?.enqueuePreGenerateThumbnailsForAlbum(bucketId)
    }

    fun toggleViewMode() {
        clearSelection()
        clearFolderSelection()
        vmScope.launch {
            preferences.toggleViewMode()
        }
    }

    fun setShowHiddenFolders(show: Boolean) {
        vmScope.launch {
            preferences.setShowHiddenFolders(show)
        }
    }

    /** SAF tree fallback for `.nomedia` discovery when All-files access is unavailable. */
    fun addNomediaSafTree(treeUri: Uri) {
        vmScope.launch {
            preferences.addNomediaSafTree(treeUri.toString())
            repository.refresh()
        }
    }

    fun setCollapseSystemAudioFolders(collapse: Boolean) {
        vmScope.launch { preferences.setCollapseSystemAudioFolders(collapse) }
    }

    fun setCollapseNestedFolderTrees(collapse: Boolean) {
        vmScope.launch { preferences.setCollapseNestedFolderTrees(collapse) }
    }

    /** Long-press **Group Under Parent Card** for the currently selected folder cards. */
    fun groupSelectedFoldersUnderParent(name: String) {
        val folders = selectedFoldersSnapshot()
        val leafIds = expandToLeafBucketIds(folders.map { it.bucketId })
            .filterNot { FolderRollup.isRollupId(it) || it == MediaStoreRepository.FAVORITES_BUCKET_ID }
        if (leafIds.isEmpty() || name.isBlank()) return
        clearFolderSelection()
        vmScope.launch {
            preferences.groupFoldersUnderParent(name, leafIds)
            statusMessageFlow.value = UiText.StringResource(
                R.string.gallery_status_grouped_folders,
                UiText.PluralResource(R.plurals.gallery_folders_count, leafIds.size),
                name.trim()
            )
        }
    }

    fun ungroupSelectedFolders() {
        val groups = selectedFoldersSnapshot().filter { it.rollupKind == RollupKind.USER_GROUP }
        if (groups.isEmpty()) return
        clearFolderSelection()
        vmScope.launch {
            groups.forEach { preferences.ungroupFolders(it.displayName) }
            statusMessageFlow.value = UiText.PluralResource(
                R.plurals.gallery_status_unpacked_groups,
                groups.size
            )
        }
    }

    /**
     * Rollup parent cards stand in for their children: operations (pin, protect, tag, hide, delete)
     * always act on the real leaf buckets, never on virtual `__ROLLUP_*` ids.
     */
    private fun expandToLeafBucketIds(bucketIds: Collection<String>): List<String> {
        val byId = latestVisibleFolders.ifEmpty { uiState.value.visibleFolders }.associateBy { it.bucketId }
        val resolvedFolders = bucketIds.mapNotNull { id -> byId[id] }
        val unmatchedIds = bucketIds.filter { it !in byId && it.isNotBlank() && !FolderRollup.isRollupId(it) }
        return (FolderRollup.expandLeafBucketIds(resolvedFolders) + unmatchedIds).distinct()
    }

    private fun selectedFoldersSnapshot(): List<GalleryFolder> {
        val ids = selectedFoldersFlow.value
        if (ids.isEmpty()) return emptyList()
        val folders = latestVisibleFolders.ifEmpty { uiState.value.visibleFolders }
        return folders.filter { it.bucketId in ids }
    }

    private fun selectedItemsSnapshot(): List<GalleryMediaItem> {
        val ids = selectedIdsFlow.value
        if (ids.isEmpty()) return emptyList()
        val items = latestAllMediaItems.ifEmpty { uiState.value.allMediaItems }
        return items.filter { it.id in ids }
    }

    fun setFolderMediaTypeFilter(tag: FolderMediaTag?) {
        vmScope.launch {
            preferences.setFolderMediaTypeFilter(tag)
        }
    }

    fun setGalleryEligibleFoldersOnly(enabled: Boolean) {
        vmScope.launch {
            settingsPreferences?.setScopeEligibleFoldersOnly(FolderVisibilityScope.GALLERY, enabled)
        }
    }

    fun applyFolderCategoryAndVisibilityRules(
        folderKeys: List<String>,
        categoryOverride: FolderCategoryType?,
        visibilityChanges: Map<FolderVisibilityScope, FolderVisibilityRuleMode?>
    ) {
        val repo = folderVisibilityRepository ?: return
        val cleanKeys = expandToLeafBucketIds(folderKeys)
        if (cleanKeys.isEmpty()) return
        clearFolderSelection()
        vmScope.launch {
            repo.setBatchFolderCategoryOverride(cleanKeys, categoryOverride)
            visibilityChanges.forEach { (scope, mode) ->
                repo.setBatchFolderVisibilityRule(cleanKeys, scope, mode)
            }
        }
    }

    fun toggleGroupFoldersByMediaType() {
        val next = !latestPreferences.groupFoldersByMediaType
        vmScope.launch {
            preferences.setGroupFoldersByMediaType(next)
        }
    }

    fun setManualFolderTag(bucketId: String, tag: FolderMediaTag?) {
        setManualFolderTags(listOf(bucketId), if (tag == null) emptySet() else setOf(tag))
    }

    fun setManualFolderTags(bucketIds: Collection<String>, tags: Set<FolderMediaTag>) {
        if (bucketIds.isEmpty()) return
        val leafIds = expandToLeafBucketIds(bucketIds)
        clearFolderSelection()
        vmScope.launch {
            preferences.setManualFolderTagsBatch(leafIds, tags)
            statusMessageFlow.value = if (tags.isEmpty()) {
                UiText.PluralResource(R.plurals.gallery_status_reset_folder_tags, bucketIds.size)
            } else {
                UiText.PluralResource(
                    R.plurals.gallery_status_assigned_folder_tags,
                    bucketIds.size,
                    bucketIds.size,
                    joinTagLabels(tags)
                )
            }
        }
    }

    fun setFilterMode(mode: FolderFilterMode) {
        vmScope.launch {
            preferences.setFilterMode(mode)
        }
    }

    fun setFolderVisible(bucketId: String, visible: Boolean) {
        vmScope.launch {
            preferences.setFolderVisibilityInCurrentMode(bucketId, visible)
        }
    }

    fun resetFolderFilters() {
        vmScope.launch {
            preferences.resetFolderFilters()
        }
    }

    fun setGridColumns(columns: Int) {
        setMediaGridColumns(columns)
    }

    fun setMediaGridColumns(columns: Int) {
        vmScope.launch {
            preferences.setMediaGridColumns(
                com.danielsapps.suite1337.core.gallery.GalleryGridSizing.clampMediaColumns(columns)
            )
        }
    }

    fun setFolderGridColumns(columns: Int) {
        vmScope.launch {
            preferences.setFolderGridColumns(
                com.danielsapps.suite1337.core.gallery.GalleryGridSizing.clampFolderColumns(columns)
            )
        }
    }

    fun cycleGridColumns() {
        cycleMediaGridColumns()
    }

    fun cycleMediaGridColumns() {
        val next = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.cycleMediaColumns(
            uiState.value.preferences.mediaGridColumns
        )
        setMediaGridColumns(next)
    }

    fun cycleFolderGridColumns() {
        val next = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.cycleFolderColumns(
            uiState.value.preferences.folderGridColumns
        )
        setFolderGridColumns(next)
    }

    fun setViewMode(mode: com.danielsapps.suite1337.core.gallery.GalleryViewMode) {
        vmScope.launch { preferences.setViewMode(mode) }
    }

    fun setThumbnailFitMode(mode: com.danielsapps.suite1337.core.gallery.ThumbnailFitMode) {
        vmScope.launch { preferences.setThumbnailFitMode(mode) }
    }

    fun toggleThumbnailFitMode() {
        vmScope.launch {
            preferences.toggleThumbnailFitMode()
        }
    }

    fun setSortOption(option: GallerySortOption) {
        vmScope.launch {
            preferences.setSortOption(option)
        }
    }

    fun setMediaFilter(filter: GalleryMediaFilter) {
        mediaFilterFlow.value = filter
    }

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    // ---- Media Item Multi-Select ----

    fun toggleSelection(itemId: String) {
        selectedIdsFlow.update { current ->
            if (itemId in current) current - itemId else current + itemId
        }
    }

    fun selectAllVisible() {
        selectedIdsFlow.value = uiState.value.allMediaItems.map { it.id }.toSet()
    }

    fun enterSelectionMode() {
        explicitSelectionModeFlow.value = true
    }

    fun clearSelection() {
        explicitSelectionModeFlow.value = false
        selectedIdsFlow.value = emptySet()
    }

    fun toggleFavoriteSelectedMedia() {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        val existingFavs = latestPreferences.favoriteUris
        val allFavorited = items.all { it.uri.toString() in existingFavs }
        clearSelection()
        vmScope.launch {
            preferences.setFavoriteUris(items.map { it.uri.toString() }, !allFavorited)
            statusMessageFlow.value = UiText.PluralResource(
                if (!allFavorited) {
                    R.plurals.gallery_status_added_favorites
                } else {
                    R.plurals.gallery_status_removed_favorites
                },
                items.size
            )
        }
    }

    // ---- Folder Multi-Select ----

    fun toggleFolderSelection(bucketId: String) {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return
        selectedFoldersFlow.update { current ->
            if (bucketId in current) current - bucketId else current + bucketId
        }
    }

    fun selectAllVisibleFolders() {
        selectedFoldersFlow.value = latestVisibleFolders.ifEmpty { uiState.value.visibleFolders }
            .filterNot { it.isVirtualFavorites }
            .map { it.bucketId }
            .toSet()
    }

    fun clearFolderSelection() {
        selectedFoldersFlow.value = emptySet()
    }

    fun togglePinSelectedFolders() {
        val folders = selectedFoldersSnapshot()
        if (folders.isEmpty()) return
        val targetPinned = !folders.all { it.isPinned }
        val leafIds = expandToLeafBucketIds(folders.map { it.bucketId })
        clearFolderSelection()
        vmScope.launch {
            preferences.setPinnedFolders(leafIds, targetPinned)
            statusMessageFlow.value = UiText.PluralResource(
                if (targetPinned) {
                    R.plurals.gallery_status_pinned_folders
                } else {
                    R.plurals.gallery_status_unpinned_folders
                },
                folders.size
            )
        }
    }

    fun hideExcludeSelectedFolders() {
        val folders = selectedFoldersSnapshot()
        val bucketIds = expandToLeafBucketIds(folders.map { it.bucketId }).toSet()
        if (bucketIds.isEmpty()) return
        clearFolderSelection()
        lastExcludedUndoFlow.value = bucketIds
        vmScope.launch {
            preferences.excludeFoldersBatch(bucketIds)
            statusMessageFlow.value = UiText.PluralResource(
                R.plurals.gallery_status_hidden_folders,
                bucketIds.size
            )
        }
    }

    fun undoLastExcludeFolders() {
        val bucketIds = lastExcludedUndoFlow.value
        if (bucketIds.isEmpty()) return
        vmScope.launch {
            preferences.restoreExcludedFolders(bucketIds)
            lastExcludedUndoFlow.value = emptySet()
            statusMessageFlow.value = UiText.PluralResource(
                R.plurals.gallery_status_restored_folders,
                bucketIds.size
            )
        }
    }

    fun clearUndoExcludeState() {
        lastExcludedUndoFlow.value = emptySet()
    }

    fun toggleProtectSelectedFolders() {
        val folders = selectedFoldersSnapshot()
        if (folders.isEmpty()) return
        val targetProtected = !folders.all { it.isProtected }
        val leafIds = expandToLeafBucketIds(folders.map { it.bucketId })
        clearFolderSelection()
        vmScope.launch {
            preferences.setProtectedFoldersBatch(leafIds, targetProtected)
            statusMessageFlow.value = UiText.PluralResource(
                if (targetProtected) {
                    R.plurals.gallery_status_protected_folders
                } else {
                    R.plurals.gallery_status_unprotected_folders
                },
                folders.size
            )
        }
    }

    fun collectMediaInSelectedFolders(onReady: (photos: List<Uri>, videos: List<Uri>) -> Unit) {
        val folders = selectedFoldersSnapshot()
        if (folders.isEmpty()) return
        val leafIds = expandToLeafBucketIds(folders.map { it.bucketId })
        clearFolderSelection()
        vmScope.launch {
            isTransferringFlow.value = true
            val collected = mutableListOf<GalleryMediaItem>()
            leafIds.forEach { leafId ->
                val items = runCatching {
                    repository.observeMediaInFolder(leafId).first()
                }.getOrDefault(emptyList())
                collected.addAll(items)
            }
            isTransferringFlow.value = false
            val photos = collected.filter { it.isImage }.map { it.uri }
            val videos = collected.filter { it.isVideo }.map { it.uri }
            if (photos.isEmpty() && videos.isEmpty()) {
                statusMessageFlow.value = UiText.StringResource(R.string.gallery_status_no_convertible)
            } else {
                onReady(photos, videos)
            }
        }
    }

    fun deleteSelectedFolders() {
        val folders = selectedFoldersSnapshot()
        if (folders.isEmpty()) return
        val leafIds = expandToLeafBucketIds(folders.map { it.bucketId })
        clearFolderSelection()
        vmScope.launch {
            isTransferringFlow.value = true
            val itemsToDelete = mutableListOf<GalleryMediaItem>()
            leafIds.forEach { leafId ->
                val items = runCatching {
                    repository.observeMediaInFolder(leafId).first()
                }.getOrDefault(emptyList())
                itemsToDelete.addAll(items)
            }
            if (itemsToDelete.isEmpty()) {
                isTransferringFlow.value = false
                statusMessageFlow.value = UiText.StringResource(R.string.gallery_status_no_removable)
                return@launch
            }
            performDeleteItems(itemsToDelete)
        }
    }

    // ---- Media File Operations (Copy / Move / Delete) ----

    fun copySelectedToDestination(destination: com.danielsapps.suite1337.core.gallery.TransferDestination) {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_copy, items.size, items.size)
        val manager = fileTransferManager
        if (manager == null) {
            copyItemsToAlbumImmediate(items, destination.displayLabel)
            return
        }
        vmScope.launch {
            isTransferringFlow.value = true
            val result = manager.copyItemsToDestination(items, destination)
            isTransferringFlow.value = false
            repository.refresh()
            val baseMsg = UiText.PluralResource(
                R.plurals.gallery_status_copied_to_album,
                result.succeededItems.size,
                result.succeededItems.size,
                destination.displayLabel
            )
            statusMessageFlow.value = if (result.failures.isEmpty()) {
                baseMsg
            } else {
                UiText.StringResource(R.string.folder_status_copy_partial, baseMsg, result.failures.size)
            }
        }
    }

    fun moveSelectedToDestination(destination: com.danielsapps.suite1337.core.gallery.TransferDestination) {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_move, items.size, items.size)
        val manager = fileTransferManager
        if (manager == null) {
            moveItemsToAlbumImmediate(items, destination.displayLabel)
            return
        }
        vmScope.launch {
            isTransferringFlow.value = true
            val result = manager.moveItemsToDestination(items, destination)
            isTransferringFlow.value = false
            repository.refresh()
            if (result.pendingDeleteIntentSender != null) {
                pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
                statusMessageFlow.value = UiText.PluralResource(
                    R.plurals.gallery_status_confirm_move_to_album,
                    result.copiedCount,
                    result.copiedCount,
                    destination.displayLabel
                )
            } else {
                val baseMsg = UiText.PluralResource(
                    R.plurals.gallery_status_moved_to_album,
                    result.copiedCount,
                    result.copiedCount,
                    destination.displayLabel
                )
                statusMessageFlow.value = if (result.failures.isEmpty()) {
                    baseMsg
                } else {
                    UiText.StringResource(R.string.folder_status_copy_partial, baseMsg, result.failures.size)
                }
            }
        }
    }

    fun copySelectedToAlbum(albumName: String) {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_copy, items.size, items.size)
        copyItemsToAlbumImmediate(items, albumName)
    }

    private fun copyItemsToAlbumImmediate(items: List<GalleryMediaItem>, albumName: String) {
        vmScope.launch {
            isTransferringFlow.value = true
            val result = fileTransferManager?.copyItemsToAlbum(items, albumName)
                ?: fileOperations.copyItemsToAlbum(items, albumName)
            isTransferringFlow.value = false
            repository.refresh()
            val baseMsg = UiText.PluralResource(
                R.plurals.gallery_status_copied_to_album,
                result.succeededItems.size,
                result.succeededItems.size,
                albumName
            )
            statusMessageFlow.value = if (result.failures.isEmpty()) {
                baseMsg
            } else {
                UiText.StringResource(R.string.folder_status_copy_partial, baseMsg, result.failures.size)
            }
        }
    }

    fun moveSelectedToAlbum(albumName: String) {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_move, items.size, items.size)
        moveItemsToAlbumImmediate(items, albumName)
    }

    private fun moveItemsToAlbumImmediate(items: List<GalleryMediaItem>, albumName: String) {
        vmScope.launch {
            isTransferringFlow.value = true
            val result = fileTransferManager?.moveItemsToAlbum(items, albumName)
                ?: fileOperations.moveItemsToAlbum(items, albumName)
            isTransferringFlow.value = false
            repository.refresh()
            if (result.pendingDeleteIntentSender != null) {
                pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
                statusMessageFlow.value = UiText.PluralResource(
                    R.plurals.gallery_status_confirm_move_to_album,
                    result.copiedCount,
                    result.copiedCount,
                    albumName
                )
            } else {
                val baseMsg = UiText.PluralResource(
                    R.plurals.gallery_status_moved_to_album,
                    result.copiedCount,
                    result.copiedCount,
                    albumName
                )
                statusMessageFlow.value = if (result.failures.isEmpty()) {
                    baseMsg
                } else {
                    UiText.StringResource(R.string.folder_status_copy_partial, baseMsg, result.failures.size)
                }
            }
        }
    }

    fun deleteSelected() {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        vmScope.launch {
            isTransferringFlow.value = true
            performDeleteItems(items)
        }
    }

    private var pendingTrashRollbackIds: List<String> = emptyList()

    private suspend fun performDeleteItems(items: List<GalleryMediaItem>) {
        val settings = settingsPreferences?.settingsState?.value
        if (recycleBinManager != null && settings != null && settings.isRecycleBinActive) {
            val result = recycleBinManager.moveToTrash(items, settings.recycleBinRetentionDays)
            isTransferringFlow.value = false
            repository.refresh()
            if (result.pendingDeleteIntentSender != null) {
                pendingTrashRollbackIds = result.pendingRollbackEntryIds
                pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
                statusMessageFlow.value = UiText.PluralResource(
                    R.plurals.gallery_status_backed_up_to_bin,
                    result.backedUpCount
                )
            } else {
                pendingTrashRollbackIds = emptyList()
                statusMessageFlow.value = UiText.PluralResource(
                    R.plurals.gallery_status_moved_to_bin,
                    result.backedUpCount
                )
            }
        } else {
            pendingTrashRollbackIds = emptyList()
            val result = fileTransferManager?.deleteItems(items) ?: fileOperations.deleteItems(items)
            isTransferringFlow.value = false
            repository.refresh()
            if (result.pendingDeleteIntentSender != null) {
                pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
            } else {
                statusMessageFlow.value = if (result.failedHiddenFiles.isNotEmpty()) {
                    UiText.PluralResource(
                        R.plurals.gallery_status_deleted_with_failures,
                        result.deletedDirectlyCount,
                        result.deletedDirectlyCount,
                        result.failedHiddenFiles.size
                    )
                } else {
                    UiText.PluralResource(
                        R.plurals.gallery_status_deleted_items,
                        result.deletedDirectlyCount
                    )
                }
            }
        }
    }

    fun onSystemDeleteCompleted(confirmed: Boolean) {
        val rollbackIds = pendingTrashRollbackIds
        pendingTrashRollbackIds = emptyList()
        pendingDeleteSenderFlow.value = null
        vmScope.launch {
            fileTransferManager?.completePendingMoveMigrations(confirmed)
            if (!confirmed && rollbackIds.isNotEmpty() && recycleBinManager != null) {
                recycleBinManager.rollbackPendingTrash(rollbackIds)
            }
            repository.refresh()
        }
        statusMessageFlow.value = UiText.StringResource(
            if (confirmed) R.string.folder_status_originals_removed else R.string.folder_status_deletion_cancelled
        )
    }

    fun clearStatusMessage() {
        statusMessageFlow.value = null
    }

    private fun joinTagLabels(tags: Set<FolderMediaTag>): UiText {
        val parts = tags.map { UiText.StringResource(it.labelRes) }
        var acc = parts.first()
        for (i in 1 until parts.size) {
            acc = UiText.StringResource(R.string.folder_tag_join, acc, parts[i])
        }
        return acc
    }

    private data class Quint<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)
    private data class SelectionSlice(
        val filter: GalleryMediaFilter,
        val query: String,
        val selectedIds: Set<String>,
        val selectedFolders: Set<String>,
        val undoBuckets: Set<String>
    )

    private data class TransferSlice(
        val transferring: Boolean,
        val msg: UiText?,
        val sender: IntentSender?,
        val explicitSelectionMode: Boolean,
        val activeSectionFilter: com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter,
        val collapsedSections: Set<com.danielsapps.suite1337.core.gallery.lan.GallerySection>
    )

    companion object {
        fun factory(
            repository: MediaStoreRepository,
            preferences: GalleryFilterPreferences,
            fileOperations: GalleryFileOperations,
            fileTransferManager: FileTransferManager? = null,
            recycleBinManager: RecycleBinManager? = null,
            settingsPreferences: AppSettingsPreferences? = null,
            folderVisibilityRepository: FolderVisibilityRepository? = null,
            lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null,
            privacyLockManager: com.danielsapps.suite1337.core.settings.PrivacyLockManager? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return GalleryViewModel(
                    repository = repository,
                    preferences = preferences,
                    fileOperations = fileOperations,
                    fileTransferManager = fileTransferManager,
                    recycleBinManager = recycleBinManager,
                    settingsPreferences = settingsPreferences,
                    folderVisibilityRepository = folderVisibilityRepository,
                    lanGalleryRepository = lanGalleryRepository,
                    privacyLockManager = privacyLockManager
                ) as T
            }
        }
    }
}
