package com.danielsapps.suite1337.ui.gallery

import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.FolderCategoryType
import com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout
import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderRollup
import com.danielsapps.suite1337.core.gallery.FolderRulesSnapshot
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRepository
import com.danielsapps.suite1337.core.gallery.FolderVisibilityRuleMode
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFilterPreferences
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GalleryPreferencesState
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GallerySubfolderGroupingEngine
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.RollupKind
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.gallery.lan.GallerySection
import com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter
import com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartition
import com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartitioner
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryVisibilityEvaluator
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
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
    val isRefreshing: Boolean = false,
    val statusMessage: UiText? = null,
    val pendingDeleteIntentSender: IntentSender? = null,
    val folderRulesSnapshot: FolderRulesSnapshot = FolderRulesSnapshot(),
    val eligibleFoldersOnly: Boolean = false,
    val sectionPartition: GallerySectionPartition = GallerySectionPartition(
        mainFolders = emptyList(),
        hiddenFolders = emptyList(),
        lanFolders = emptyList(),
        visibleSections = listOf(GallerySection.MAIN),
        effectiveFilter = GallerySectionFilter.ALL
    ),
    val collapsedSections: Set<GallerySection> = emptySet(),
    val lanGalleryVisibilityPolicy: LanGalleryVisibilityPolicy = LanGalleryVisibilityPolicy.PER_FOLDER_SETTING,
    val showUnlockedLanFolders: Boolean = true
) {
    val selectionMode: Boolean get() = explicitSelectionMode || selectedIds.isNotEmpty()
    val folderSelectionMode: Boolean get() = selectedFolderBucketIds.isNotEmpty()
    val selectedItems: List<GalleryMediaItem> get() = allMediaItems.filter { it.id in selectedIds }
    val selectedFolders: List<GalleryFolder> get() = visibleFolders.filter { it.bucketId in selectedFolderBucketIds }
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
    private val lanGalleryRepository: LanGalleryRepository? = null,
    private val privacyLockManager: PrivacyLockManager? = null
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
    private val isRefreshingFlow = MutableStateFlow(false)
    private val statusMessageFlow = MutableStateFlow<UiText?>(null)
    private val pendingDeleteSenderFlow = MutableStateFlow<IntentSender?>(null)
    private val activeSectionFilterFlow = MutableStateFlow(GallerySectionFilter.ALL)
    private val collapsedSectionsFlow = MutableStateFlow<Set<GallerySection>>(emptySet())

    private val fileOps = GalleryViewModelFileOps(
        repository = repository,
        fileOperations = fileOperations,
        fileTransferManager = fileTransferManager,
        recycleBinManager = recycleBinManager,
        settingsPreferences = settingsPreferences,
        isTransferringFlow = isTransferringFlow,
        statusMessageFlow = statusMessageFlow,
        pendingDeleteSenderFlow = pendingDeleteSenderFlow
    )

    private val debouncedSearchQueryFlow = searchQueryFlow.debounce { q -> if (q.isEmpty()) 0L else 180L }
    private val visibleFoldersFlow = debouncedSearchQueryFlow.flatMapLatest { repository.observeFolders(searchQuery = it) }
    private val allDiscoveredFoldersFlow = repository.observeAllDiscoveredFolders()
    private val visibleLanFoldersFlow = combine(debouncedSearchQueryFlow, preferences.preferencesFlow) { q, p -> q to p.sortOption }
        .flatMapLatest { (query, sortOpt) ->
            lanGalleryRepository?.observeVisibleLanFolders(searchQuery = query, sortOption = sortOpt) ?: flowOf(emptyList())
        }

    private val sortOptionFlow = combine(preferences.preferencesFlow) { (p) -> p.sortOption }
    private val allMediaFlow = combine(mediaFilterFlow, debouncedSearchQueryFlow, sortOptionFlow) { f, q, s -> Triple(f, q, s) }
        .flatMapLatest { (filter, query, sortOpt) ->
            combine(
                repository.observeAllMedia(filter = filter, searchQuery = query, sortOption = sortOpt),
                lanGalleryRepository?.observeVisibleLanMediaItems(filter = filter, searchQuery = query) ?: flowOf(emptyList())
            ) { localItems, lanItems ->
                val merged = if (lanItems.isEmpty()) localItems else (localItems + lanItems).distinctBy { it.id }
                GallerySortComparators.sortMediaItems(merged, sortOpt)
            }
        }
        .onStart { emit(latestAllMediaItems) }

    val uiState: StateFlow<GalleryUiState> = combine(
        combine(preferences.preferencesFlow, visibleFoldersFlow, allDiscoveredFoldersFlow, allMediaFlow, visibleLanFoldersFlow) { p, f, af, m, l ->
            Quint(p, f, af, m, l)
        },
        combine(mediaFilterFlow, searchQueryFlow, selectedIdsFlow, selectedFoldersFlow, lastExcludedUndoFlow) { f, q, s, sf, u ->
            SelectionSlice(f, q, s, sf, u)
        },
        combine(
            isTransferringFlow,
            statusMessageFlow,
            pendingDeleteSenderFlow,
            explicitSelectionModeFlow,
            combine(activeSectionFilterFlow, collapsedSectionsFlow, isRefreshingFlow) { f, c, r -> Triple(f, c, r) }
        ) { transferring, msg, sender, explicitSel, sectionUi ->
            TransferSlice(transferring, msg, sender, explicitSel, sectionUi.first, sectionUi.second, sectionUi.third)
        },
        folderVisibilityRepository?.rulesSnapshotFlow ?: flowOf(FolderRulesSnapshot()),
        combine(
            settingsPreferences?.settingsFlow ?: flowOf(AppSettings()),
            privacyLockManager?.isUnlocked ?: flowOf(true)
        ) { s, unlocked -> s to unlocked }
    ) { data, sel, transfer, rulesSnapshot, (appSettings, privacyUnlocked) ->
        val eligibleOnly = FolderVisibilityScope.GALLERY in appSettings.eligibleFoldersOnlyScopes
        // Strictly apply eligibleFoldersOnly / FolderRollup to LOCAL folders only; never collapse or hide LAN subfolders.
        val scopedLocalFolders = FolderVisibilityRepository.applyCategoryAndVisibilityToFolders(
            folders = data.second.filterNot { it.isLanFolder },
            snapshot = rulesSnapshot,
            scope = FolderVisibilityScope.GALLERY,
            eligibleFoldersOnly = eligibleOnly
        )
        val sortedScopedLocal = GallerySortComparators.sortFolders(
            folders = scopedLocalFolders,
            option = data.first.sortOption,
            keepPinnedFirst = true
        )

        val filterTag = data.first.folderMediaTypeFilter
        val filteredLan = if (filterTag != null) {
            data.fifth.filter { it.mediaTag == filterTag }
        } else data.fifth
        val visibleLanRaw = if (data.first.collapseNestedFolderTrees && sel.query.isBlank()) {
            GallerySubfolderGroupingEngine.group(
                folders = filteredLan,
                collapseNestedSubfolders = true,
                maxDepth = data.first.subfolderGroupingMaxDepth
            ).topLevel
        } else filteredLan
        val visibleLan = GallerySortComparators.sortFolders(
            folders = visibleLanRaw,
            option = data.first.sortOption,
            keepPinnedFirst = true
        )

        val effectiveHiddenUnlocked = LanGalleryVisibilityEvaluator.isEffectiveHiddenUnlocked(
            showHiddenFolders = appSettings.showHiddenFolders,
            isHiddenFoldersFeatureEnabled = appSettings.isHiddenFoldersFeatureEnabled,
            requirePrivacyAuth = appSettings.requirePrivacyAuth,
            isPrivacyUnlocked = privacyUnlocked
        )
        val rawPartition = GallerySectionPartitioner.partition(
            localFolders = sortedScopedLocal,
            visibleLanFolders = visibleLan,
            effectiveHiddenUnlocked = effectiveHiddenUnlocked,
            activeFilter = transfer.activeSectionFilter
        )
        val partition = rawPartition.copy(
            mainFolders = GallerySortComparators.sortFolders(rawPartition.mainFolders, data.first.sortOption, keepPinnedFirst = true),
            hiddenFolders = GallerySortComparators.sortFolders(rawPartition.hiddenFolders, data.first.sortOption, keepPinnedFirst = true),
            lanFolders = GallerySortComparators.sortFolders(rawPartition.lanFolders, data.first.sortOption, keepPinnedFirst = true)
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
            isRefreshing = transfer.isRefreshing,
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
    }.stateIn(scope = vmScope, started = SharingStarted.Lazily, initialValue = GalleryUiState())

    init {
        if (lanGalleryRepository != null) {
            vmScope.launch { lanGalleryRepository.refreshAllVisible() }
        }
    }

    fun refresh() {
        vmScope.launch {
            isRefreshingFlow.value = true
            try {
                repository.refresh()
                lanGalleryRepository?.refreshAllVisible()
            } finally {
                isRefreshingFlow.value = false
            }
        }
    }

    fun setSectionFilter(filter: GallerySectionFilter) { activeSectionFilterFlow.value = filter }

    fun toggleSectionCollapsed(section: GallerySection) {
        collapsedSectionsFlow.update { current -> if (section in current) current - section else current + section }
    }

    fun setLanGalleryVisibilityPolicy(policy: LanGalleryVisibilityPolicy) {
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
        vmScope.launch { preferences.toggleViewMode() }
    }

    fun setShowHiddenFolders(show: Boolean) { vmScope.launch { preferences.setShowHiddenFolders(show) } }

    fun addNomediaSafTree(treeUri: Uri) {
        vmScope.launch {
            preferences.addNomediaSafTree(treeUri.toString())
            repository.refresh()
        }
    }

    fun setCollapseSystemAudioFolders(collapse: Boolean) { vmScope.launch { preferences.setCollapseSystemAudioFolders(collapse) } }
    fun setCollapseNestedFolderTrees(collapse: Boolean) { vmScope.launch { preferences.setCollapseNestedFolderTrees(collapse) } }
    fun setSubfolderGroupingMaxDepth(depth: Int) { vmScope.launch { preferences.setSubfolderGroupingMaxDepth(depth) } }
    fun setFolderDetailSubfolderLayout(layout: FolderDetailSubfolderLayout) { vmScope.launch { preferences.setFolderDetailSubfolderLayout(layout) } }
    fun setOpenedMediaBrightnessMode(mode: com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode) { vmScope.launch { preferences.setOpenedMediaBrightnessMode(mode) } }

    fun groupSelectedFoldersUnderParent(name: String) {
        val leafIds = expandToLeafBucketIds(selectedFoldersSnapshot().map { it.bucketId })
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
            statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_unpacked_groups, groups.size)
        }
    }

    private fun expandToLeafBucketIds(bucketIds: Collection<String>): List<String> {
        val byId = latestVisibleFolders.ifEmpty { uiState.value.visibleFolders }.associateBy { it.bucketId }
        val resolvedFolders = bucketIds.mapNotNull { id -> byId[id] }
        val unmatchedIds = bucketIds.filter { it !in byId && it.isNotBlank() && !FolderRollup.isRollupId(it) }
        return (FolderRollup.expandLeafBucketIds(resolvedFolders) + unmatchedIds).distinct()
    }

    private fun selectedFoldersSnapshot(): List<GalleryFolder> {
        val ids = selectedFoldersFlow.value
        return if (ids.isEmpty()) emptyList() else latestVisibleFolders.ifEmpty { uiState.value.visibleFolders }.filter { it.bucketId in ids }
    }

    private fun selectedItemsSnapshot(): List<GalleryMediaItem> {
        val ids = selectedIdsFlow.value
        return if (ids.isEmpty()) emptyList() else latestAllMediaItems.ifEmpty { uiState.value.allMediaItems }.filter { it.id in ids }
    }

    fun setFolderMediaTypeFilter(tag: FolderMediaTag?) { vmScope.launch { preferences.setFolderMediaTypeFilter(tag) } }

    fun setGalleryEligibleFoldersOnly(enabled: Boolean) {
        vmScope.launch { settingsPreferences?.setScopeEligibleFoldersOnly(FolderVisibilityScope.GALLERY, enabled) }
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
            visibilityChanges.forEach { (scope, mode) -> repo.setBatchFolderVisibilityRule(cleanKeys, scope, mode) }
        }
    }

    fun toggleGroupFoldersByMediaType() {
        val next = !latestPreferences.groupFoldersByMediaType
        vmScope.launch { preferences.setGroupFoldersByMediaType(next) }
    }

    fun setManualFolderTag(bucketId: String, tag: FolderMediaTag?) =
        setManualFolderTags(listOf(bucketId), if (tag == null) emptySet() else setOf(tag))

    fun setManualFolderTags(bucketIds: Collection<String>, tags: Set<FolderMediaTag>) {
        if (bucketIds.isEmpty()) return
        val leafIds = expandToLeafBucketIds(bucketIds)
        clearFolderSelection()
        vmScope.launch {
            preferences.setManualFolderTagsBatch(leafIds, tags)
            statusMessageFlow.value = if (tags.isEmpty()) {
                UiText.PluralResource(R.plurals.gallery_status_reset_folder_tags, bucketIds.size)
            } else {
                UiText.PluralResource(R.plurals.gallery_status_assigned_folder_tags, bucketIds.size, bucketIds.size, joinTagLabels(tags))
            }
        }
    }

    fun setFilterMode(mode: FolderFilterMode) { vmScope.launch { preferences.setFilterMode(mode) } }
    fun setFolderVisible(bucketId: String, visible: Boolean) { vmScope.launch { preferences.setFolderVisibilityInCurrentMode(bucketId, visible) } }
    fun resetFolderFilters() { vmScope.launch { preferences.resetFolderFilters() } }
    fun setGridColumns(columns: Int) = setMediaGridColumns(columns)
    fun setMediaGridColumns(columns: Int) { vmScope.launch { preferences.setMediaGridColumns(GalleryGridSizing.clampMediaColumns(columns)) } }
    fun setFolderGridColumns(columns: Int) { vmScope.launch { preferences.setFolderGridColumns(GalleryGridSizing.clampFolderColumns(columns)) } }
    fun cycleGridColumns() = cycleMediaGridColumns()
    fun cycleMediaGridColumns() = setMediaGridColumns(GalleryGridSizing.cycleMediaColumns(uiState.value.preferences.mediaGridColumns))
    fun cycleFolderGridColumns() = setFolderGridColumns(GalleryGridSizing.cycleFolderColumns(uiState.value.preferences.folderGridColumns))
    fun setViewMode(mode: GalleryViewMode) { vmScope.launch { preferences.setViewMode(mode) } }
    fun setThumbnailFitMode(mode: ThumbnailFitMode) { vmScope.launch { preferences.setThumbnailFitMode(mode) } }
    fun toggleThumbnailFitMode() { vmScope.launch { preferences.toggleThumbnailFitMode() } }
    fun setSortOption(option: GallerySortOption) {
        if (option != latestPreferences.sortOption) {
            ViewerReturnScrollCoordinator.Default.clearScopesWithPrefix("gallery:")
        }
        vmScope.launch { preferences.setSortOption(option) }
    }
    fun setMediaFilter(filter: GalleryMediaFilter) { mediaFilterFlow.value = filter }
    fun setSearchQuery(query: String) { searchQueryFlow.value = query }

    fun toggleSelection(itemId: String) { selectedIdsFlow.update { if (itemId in it) it - itemId else it + itemId } }
    fun selectAllVisible() { selectedIdsFlow.value = uiState.value.allMediaItems.map { it.id }.toSet() }
    fun enterSelectionMode() { explicitSelectionModeFlow.value = true }
    fun clearSelection() { explicitSelectionModeFlow.value = false; selectedIdsFlow.value = emptySet() }

    fun toggleFavoriteSelectedMedia() {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        val existingFavs = latestPreferences.favoriteUris
        val allFavorited = items.all { it.uri.toString() in existingFavs }
        clearSelection()
        vmScope.launch {
            preferences.setFavoriteUris(items.map { it.uri.toString() }, !allFavorited)
            statusMessageFlow.value = UiText.PluralResource(
                if (!allFavorited) R.plurals.gallery_status_added_favorites else R.plurals.gallery_status_removed_favorites,
                items.size
            )
        }
    }

    fun toggleFolderSelection(bucketId: String) {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return
        selectedFoldersFlow.update { if (bucketId in it) it - bucketId else it + bucketId }
    }

    fun selectAllVisibleFolders() {
        selectedFoldersFlow.value = latestVisibleFolders.ifEmpty { uiState.value.visibleFolders }
            .filterNot { it.isVirtualFavorites }.map { it.bucketId }.toSet()
    }

    fun clearFolderSelection() { selectedFoldersFlow.value = emptySet() }

    fun togglePinSelectedFolders() {
        val folders = selectedFoldersSnapshot()
        if (folders.isEmpty()) return
        val targetPinned = !folders.all { it.isPinned }
        val leafIds = expandToLeafBucketIds(folders.map { it.bucketId })
        clearFolderSelection()
        vmScope.launch {
            preferences.setPinnedFolders(leafIds, targetPinned)
            statusMessageFlow.value = UiText.PluralResource(
                if (targetPinned) R.plurals.gallery_status_pinned_folders else R.plurals.gallery_status_unpinned_folders,
                folders.size
            )
        }
    }

    fun hideExcludeSelectedFolders() {
        val bucketIds = expandToLeafBucketIds(selectedFoldersSnapshot().map { it.bucketId }).toSet()
        if (bucketIds.isEmpty()) return
        clearFolderSelection()
        lastExcludedUndoFlow.value = bucketIds
        vmScope.launch {
            preferences.excludeFoldersBatch(bucketIds)
            statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_hidden_folders, bucketIds.size)
        }
    }

    fun undoLastExcludeFolders() {
        val bucketIds = lastExcludedUndoFlow.value
        if (bucketIds.isEmpty()) return
        vmScope.launch {
            preferences.restoreExcludedFolders(bucketIds)
            lastExcludedUndoFlow.value = emptySet()
            statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_restored_folders, bucketIds.size)
        }
    }

    fun clearUndoExcludeState() { lastExcludedUndoFlow.value = emptySet() }

    fun toggleProtectSelectedFolders() {
        val folders = selectedFoldersSnapshot()
        if (folders.isEmpty()) return
        val targetProtected = !folders.all { it.isProtected }
        val leafIds = expandToLeafBucketIds(folders.map { it.bucketId })
        clearFolderSelection()
        vmScope.launch {
            preferences.setProtectedFoldersBatch(leafIds, targetProtected)
            statusMessageFlow.value = UiText.PluralResource(
                if (targetProtected) R.plurals.gallery_status_protected_folders else R.plurals.gallery_status_unprotected_folders,
                folders.size
            )
        }
    }

    fun collectMediaInSelectedFolders(onReady: (photos: List<Uri>, videos: List<Uri>) -> Unit) {
        val leafIds = expandToLeafBucketIds(selectedFoldersSnapshot().map { it.bucketId })
        if (leafIds.isEmpty()) return
        clearFolderSelection()
        vmScope.launch { fileOps.collectMediaInFolders(leafIds, onReady) }
    }

    fun deleteSelectedFolders() {
        val leafIds = expandToLeafBucketIds(selectedFoldersSnapshot().map { it.bucketId })
        if (leafIds.isEmpty()) return
        clearFolderSelection()
        vmScope.launch { fileOps.deleteFolders(leafIds) }
    }

    fun copySelectedToDestination(destination: TransferDestination) {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_copy, items.size, items.size)
        vmScope.launch { fileOps.copyToDestination(items, destination) }
    }

    fun moveSelectedToDestination(destination: TransferDestination) {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_move, items.size, items.size)
        vmScope.launch { fileOps.moveToDestination(items, destination) }
    }

    fun copySelectedToAlbum(albumName: String) {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_copy, items.size, items.size)
        vmScope.launch { fileOps.copyItemsToAlbum(items, albumName) }
    }

    fun moveSelectedToAlbum(albumName: String) {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_move, items.size, items.size)
        vmScope.launch { fileOps.moveItemsToAlbum(items, albumName) }
    }

    fun deleteSelected() {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        vmScope.launch {
            isTransferringFlow.value = true
            fileOps.performDeleteItems(items)
        }
    }

    fun onSystemDeleteCompleted(confirmed: Boolean) {
        vmScope.launch { fileOps.onSystemDeleteCompleted(confirmed) }
    }

    fun clearStatusMessage() { statusMessageFlow.value = null }

    private fun joinTagLabels(tags: Set<FolderMediaTag>): UiText {
        val parts = tags.map { UiText.StringResource(it.labelRes) }
        var acc = parts.first()
        for (i in 1 until parts.size) acc = UiText.StringResource(R.string.folder_tag_join, acc, parts[i])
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
        val activeSectionFilter: GallerySectionFilter,
        val collapsedSections: Set<GallerySection>,
        val isRefreshing: Boolean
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
            lanGalleryRepository: LanGalleryRepository? = null,
            privacyLockManager: PrivacyLockManager? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = GalleryViewModel(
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
