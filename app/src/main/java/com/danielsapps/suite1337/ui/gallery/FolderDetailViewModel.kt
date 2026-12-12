package com.danielsapps.suite1337.ui.gallery

import android.content.Context
import android.content.IntentSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.AutoTagBatchProgress
import com.danielsapps.suite1337.core.ai.local.AutoTagWorkScheduler
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.quota.CloudAiUsageLedgerSummary
import com.danielsapps.suite1337.core.ai.quota.CloudQuotaPreflightResult
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.FolderLaunchMode
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderRollupResult
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFilterPreferences
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.ai.vision.QuotaBlockPromptState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CloudBatchPreFlightState(
    val target: AiExecutionTarget,
    val plannedCount: Int,
    val skippedProtectedCount: Int,
    val ledgerSummary: CloudAiUsageLedgerSummary?
)

data class FolderBreadcrumb(
    /** `null` for the "Folders" root crumb. */
    val bucketId: String?,
    val label: UiText
)

data class FolderDetailUiState(
    val bucketId: String,
    val folderName: String,
    val currentFolder: GalleryFolder? = null,
    /** Immediate child folder cards when this folder is a collapsed parent card; shown above direct files. */
    val childFolders: List<GalleryFolder> = emptyList(),
    /** Drill-down trail from the Folders root to this folder (the last crumb is the current folder). */
    val breadcrumbs: List<FolderBreadcrumb> = emptyList(),
    val items: List<GalleryMediaItem> = emptyList(),
    val allFolders: List<GalleryFolder> = emptyList(),
    val favoriteUris: Set<String> = emptySet(),
    val mediaFilter: GalleryMediaFilter = GalleryMediaFilter.ALL,
    val sortOption: GallerySortOption = GallerySortOption.DATE_DESC,
    val gridColumns: Int = 3,
    val folderGridColumns: Int = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.DEFAULT_FOLDER_GRID_COLUMNS,
    val mediaGridColumns: Int = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS,
    val thumbnailFitMode: com.danielsapps.suite1337.core.gallery.ThumbnailFitMode = com.danielsapps.suite1337.core.gallery.ThumbnailFitMode.SQUARED_CROP,
    val searchQuery: String = "",
    val selectedIds: Set<String> = emptySet(),
    val explicitSelectionMode: Boolean = false,
    val audioSession: FolderAudioSessionState = FolderAudioSessionState(),
    val isAutoTaggerInstalled: Boolean = false,
    val autoTagProgress: AutoTagBatchProgress = AutoTagBatchProgress(),
    val availableAiBatchTargets: List<AiExecutionTarget> = listOf(AiExecutionTarget.ON_DEVICE),
    val pendingCloudBatchPreFlight: CloudBatchPreFlightState? = null,
    val quotaBlockPrompt: QuotaBlockPromptState? = null,
    val isTransferring: Boolean = false,
    val statusMessage: UiText? = null,
    val pendingDeleteIntentSender: IntentSender? = null
) {
    val selectionMode: Boolean get() = explicitSelectionMode || selectedIds.isNotEmpty()
    val selectedItems: List<GalleryMediaItem>
        get() = items.filter { it.id in selectedIds }
    val launchMode: FolderLaunchMode
        get() = currentFolder?.launchMode ?: FolderLaunchMode.STANDARD
}

@OptIn(ExperimentalCoroutinesApi::class)
class FolderDetailViewModel(
    private val bucketId: String,
    private val folderName: String,
    private val repository: MediaStoreRepository,
    private val preferences: GalleryFilterPreferences,
    private val fileOperations: GalleryFileOperations,
    private val fileTransferManager: FileTransferManager? = null,
    private val audioSessionController: FolderAudioSessionController? = null,
    private val recycleBinManager: RecycleBinManager? = null,
    private val settingsPreferences: AppSettingsPreferences? = null,
    private val appContext: Context? = null,
    private val localAiModelRepository: LocalAiModelRepository? = null,
    private val aiCoordinator: AiVisionAndCloudCoordinator? = null,
    private val coroutineScopeOverride: CoroutineScope? = null,
    private val lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null
) : ViewModel() {

    private val isLanBucket: Boolean =
        bucketId.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX)

    private val vmScope: CoroutineScope = coroutineScopeOverride ?: viewModelScope

    @Volatile private var latestItems: List<GalleryMediaItem> = emptyList()
    @Volatile private var latestFavoriteUris: Set<String> = emptySet()

    private val mediaFilterFlow = MutableStateFlow(GalleryMediaFilter.ALL)
    private val searchQueryFlow = MutableStateFlow("")
    private val selectedIdsFlow = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: Set<String> get() = selectedIdsFlow.value
    private val explicitSelectionModeFlow = MutableStateFlow(false)
    private val isTransferringFlow = MutableStateFlow(false)
    private val statusMessageFlow = MutableStateFlow<UiText?>(null)
    private val pendingDeleteSenderFlow = MutableStateFlow<IntentSender?>(null)
    private val cloudPreFlightFlow = MutableStateFlow<CloudBatchPreFlightState?>(null)
    private val quotaBlockFlow = MutableStateFlow<QuotaBlockPromptState?>(null)

    private val folderItemsFlow = combine(
        mediaFilterFlow,
        searchQueryFlow,
        preferences.preferencesFlow
    ) { filter, query, prefs -> Triple(filter, query, prefs.sortOption) }
        .flatMapLatest { (filter, query, sortOpt) ->
            when {
                isLanBucket && lanGalleryRepository != null ->
                    lanGalleryRepository.observeMediaInLanAlbum(
                        bucketId = bucketId,
                        filter = filter,
                        searchQuery = query,
                        sortOption = sortOpt
                    )
                bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID && lanGalleryRepository != null ->
                    combine(
                        repository.observeMediaInFolder(bucketId = bucketId, filter = filter, searchQuery = query),
                        lanGalleryRepository.observeVisibleLanMediaItems(filter = filter, searchQuery = query),
                        preferences.preferencesFlow
                    ) { localFavs, visibleLanItems, prefs ->
                        val filteredLocal = localFavs.filter {
                            lanGalleryRepository.isRemoteMediaUriPermitted(it.uri.toString())
                        }
                        val matchingLanFavs = visibleLanItems.filter { it.uri.toString() in prefs.favoriteUris }
                        if (matchingLanFavs.isEmpty()) filteredLocal else (filteredLocal + matchingLanFavs).distinctBy { it.id }
                    }
                else ->
                    repository.observeMediaInFolder(
                        bucketId = bucketId,
                        filter = filter,
                        searchQuery = query
                    )
            }
        }
        .onStart { if (latestItems.isNotEmpty()) emit(latestItems) }

    private val audioSessionFlow = audioSessionController?.state ?: flowOf(FolderAudioSessionState())
    private val autoTagProgressFlow = if (appContext != null) {
        AutoTagWorkScheduler.observeFolderAutoTagProgress(appContext, bucketId)
    } else {
        flowOf(AutoTagBatchProgress())
    }
    private val availableAiCapabilitiesFlow = localAiModelRepository?.availableCapabilities ?: flowOf(emptySet())
    private val availableAiTargetsFlow = aiCoordinator?.observeAvailableTargets()
        ?: flowOf(listOf(AiExecutionTarget.ON_DEVICE))

    val uiState: StateFlow<FolderDetailUiState> = combine(
        combine(
            folderItemsFlow,
            repository.observeAllDiscoveredFolders(),
            preferences.preferencesFlow,
            repository.observeFolderRollup()
        ) { items, folders, prefs, rollup -> PrimarySlice(items, folders, prefs, rollup) },
        combine(
            mediaFilterFlow,
            searchQueryFlow,
            selectedIdsFlow,
            isTransferringFlow,
            statusMessageFlow,
            explicitSelectionModeFlow
        ) { args ->
            @Suppress("UNCHECKED_CAST")
            ControlState(
                filter = args[0] as GalleryMediaFilter,
                query = args[1] as String,
                selectedIds = args[2] as Set<String>,
                isTransferring = args[3] as Boolean,
                statusMessage = args[4] as UiText?,
                explicitSelectionMode = args[5] as Boolean
            )
        },
        combine(
            pendingDeleteSenderFlow,
            audioSessionFlow,
            availableAiCapabilitiesFlow,
            autoTagProgressFlow
        ) { sender, audio, aiCaps, autoTag ->
            ExtraState(sender, audio, LocalAiCapability.AUTO_IMAGE_TAGGER in aiCaps, autoTag)
        },
        combine(
            availableAiTargetsFlow,
            cloudPreFlightFlow,
            quotaBlockFlow
        ) { targets, preFlight, quotaBlock ->
            Triple(targets, preFlight, quotaBlock)
        }
    ) { (items, folders, prefs, rollup), controls, extras, aiUi ->
        val matchedFolder = folders.firstOrNull { it.bucketId == bucketId }
            ?: rollup.findCard(bucketId)
        val ancestors = rollup.ancestorsOf(bucketId)
        val resolvedDisplayName = if (isLanBucket) {
            lanGalleryRepository?.resolveAlbumDisplayName(bucketId) ?: folderName
        } else {
            matchedFolder?.displayName ?: folderName
        }
        val breadcrumbs = buildList {
            add(FolderBreadcrumb(bucketId = null, label = UiText.StringResource(R.string.folder_breadcrumbs_root)))
            ancestors.forEach { id ->
                add(FolderBreadcrumb(id, UiText.DynamicString(rollup.findCard(id)?.displayName ?: id)))
            }
            add(FolderBreadcrumb(bucketId, UiText.DynamicString(resolvedDisplayName)))
        }
        FolderDetailUiState(
            bucketId = bucketId,
            folderName = resolvedDisplayName,
            currentFolder = matchedFolder,
            childFolders = rollup.childrenByParent[bucketId].orEmpty(),
            breadcrumbs = breadcrumbs,
            items = items,
            allFolders = folders,
            favoriteUris = prefs.favoriteUris,
            mediaFilter = controls.filter,
            sortOption = prefs.sortOption,
            gridColumns = prefs.mediaGridColumns,
            folderGridColumns = prefs.folderGridColumns,
            mediaGridColumns = prefs.mediaGridColumns,
            thumbnailFitMode = prefs.thumbnailFitMode,
            searchQuery = controls.query,
            selectedIds = controls.selectedIds,
            explicitSelectionMode = controls.explicitSelectionMode,
            audioSession = extras.audioSession,
            isAutoTaggerInstalled = extras.isAutoTaggerInstalled,
            autoTagProgress = extras.autoTagProgress,
            availableAiBatchTargets = aiUi.first,
            pendingCloudBatchPreFlight = aiUi.second,
            quotaBlockPrompt = aiUi.third,
            isTransferring = controls.isTransferring,
            statusMessage = controls.statusMessage,
            pendingDeleteIntentSender = extras.pendingDeleteIntentSender
        )
    }.onEach { state ->
        latestItems = state.items
        latestFavoriteUris = state.favoriteUris
    }.stateIn(
        scope = vmScope,
        started = SharingStarted.Lazily,
        initialValue = FolderDetailUiState(bucketId = bucketId, folderName = folderName)
    )

    init {
        // Automatically activate Audiobook Resume Mode or Persistent Music Playlist when folder tag demands it
        audioSessionController?.let { controller ->
            vmScope.launch {
                combine(
                    folderItemsFlow,
                    repository.observeAllDiscoveredFolders(),
                    settingsPreferences?.settingsFlow ?: flowOf(AppSettings())
                ) { items, folders, settings ->
                    val folder = folders.firstOrNull { it.bucketId == bucketId }
                    Triple(folder, items, settings)
                }.collect { (folder, items, settings) ->
                    if (!settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER)) {
                        controller.dismissMiniPlayer()
                        return@collect
                    }
                    val mode = folder?.launchMode ?: FolderLaunchMode.STANDARD
                    controller.bindFolder(
                        bucketId = bucketId,
                        folderName = folder?.displayName ?: folderName,
                        launchMode = mode,
                        items = items,
                        folderTags = folder?.effectiveTags ?: emptySet()
                    )
                }
            }
        }
    }

    // ---- Folder-level Tagging, Pin, Protect & Custom Cover ----

    fun setFolderMediaTags(tags: Set<FolderMediaTag>) {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return
        vmScope.launch {
            preferences.setManualFolderTags(bucketId, tags)
            statusMessageFlow.value = if (tags.isEmpty()) {
                UiText.StringResource(R.string.folder_status_reset_tags)
            } else {
                UiText.StringResource(R.string.folder_status_updated_tags, joinTagLabels(tags))
            }
        }
    }

    fun togglePinFolder() {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return
        val wasPinned = uiState.value.currentFolder?.isPinned == true
        vmScope.launch {
            preferences.togglePinnedFolder(bucketId)
            statusMessageFlow.value = UiText.StringResource(
                if (wasPinned) R.string.folder_status_unpinned else R.string.folder_status_pinned
            )
        }
    }

    fun toggleProtectFolder() {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return
        val wasProtected = uiState.value.currentFolder?.isProtected == true
        vmScope.launch {
            preferences.setProtectedFoldersBatch(listOf(bucketId), !wasProtected)
            statusMessageFlow.value = UiText.StringResource(
                if (wasProtected) R.string.folder_status_unprotected else R.string.folder_status_protected
            )
        }
    }

    fun resetCustomCover() {
        vmScope.launch {
            preferences.setCustomFolderCover(bucketId, null)
            statusMessageFlow.value = UiText.StringResource(R.string.folder_status_cover_reset)
        }
    }

    // ---- Audiobook Resume & Persistent Playlist Controls ----

    fun playAudioTrack(item: GalleryMediaItem) {
        val state = uiState.value
        val audioSiblings = state.items.filter { it.isAudio }
        audioSessionController?.playTrack(
            track = item,
            folderTracks = audioSiblings.ifEmpty { null },
            folderNameOverride = state.folderName
        )
    }

    fun playOrResumeAudioSession() {
        audioSessionController?.playOrResumeFolder()
    }

    fun toggleAudioPlayPause() {
        audioSessionController?.togglePlayPause()
    }

    fun seekAudioBy(deltaMs: Long) {
        audioSessionController?.seekBy(deltaMs)
    }

    fun skipBackAudiobook() {
        audioSessionController?.skipBackAudiobook()
    }

    fun skipForwardAudiobook() {
        audioSessionController?.skipForwardAudiobook()
    }

    fun setAudioPlaybackSpeed(speed: Float) {
        audioSessionController?.setPlaybackSpeed(speed)
    }

    fun skipNextTrack() {
        audioSessionController?.skipNext()
    }

    fun skipPreviousTrack() {
        audioSessionController?.skipPrevious()
    }

    fun toggleShuffle() {
        audioSessionController?.toggleShuffle()
    }

    fun reshuffle() {
        audioSessionController?.reshuffle()
    }

    fun cycleRepeatMode() {
        audioSessionController?.cycleRepeatMode()
    }

    // ---- Filter / Sort / Grid / Selection ----

    fun setMediaFilter(filter: GalleryMediaFilter) {
        mediaFilterFlow.value = filter
    }

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun setSortOption(option: GallerySortOption) {
        vmScope.launch { preferences.setSortOption(option) }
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
        val next = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.cycleMediaColumns(
            uiState.value.mediaGridColumns
        )
        setMediaGridColumns(next)
    }

    fun toggleThumbnailFitMode() {
        vmScope.launch {
            preferences.toggleThumbnailFitMode()
        }
    }

    fun setThumbnailFitMode(mode: com.danielsapps.suite1337.core.gallery.ThumbnailFitMode) {
        vmScope.launch {
            preferences.setThumbnailFitMode(mode)
        }
    }

    fun setShowHiddenFolders(show: Boolean) {
        vmScope.launch {
            preferences.setShowHiddenFolders(show)
        }
    }

    fun enterSelectionMode() {
        explicitSelectionModeFlow.value = true
    }

    fun toggleSelection(itemId: String) {
        selectedIdsFlow.update { current ->
            if (itemId in current) current - itemId else current + itemId
        }
    }

    private fun selectedItemsSnapshot(): List<GalleryMediaItem> {
        val ids = selectedIdsFlow.value
        if (ids.isEmpty()) return emptyList()
        return latestItems.ifEmpty { uiState.value.items }.filter { it.id in ids }
    }

    fun selectAll() {
        selectedIdsFlow.value = latestItems.ifEmpty { uiState.value.items }.map { it.id }.toSet()
    }

    fun clearSelection() {
        explicitSelectionModeFlow.value = false
        selectedIdsFlow.value = emptySet()
    }

    fun toggleFavoriteSelected() {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        val existingFavs = latestFavoriteUris.ifEmpty { uiState.value.favoriteUris }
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
            if (isLanBucket && lanGalleryRepository != null) lanGalleryRepository.refreshAlbum(bucketId)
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
            if (isLanBucket && lanGalleryRepository != null) lanGalleryRepository.refreshAlbum(bucketId)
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
            if (isLanBucket && lanGalleryRepository != null) lanGalleryRepository.refreshAlbum(bucketId)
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
            if (isLanBucket && lanGalleryRepository != null) lanGalleryRepository.refreshAlbum(bucketId)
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

    private var pendingTrashRollbackIds: List<String> = emptyList()

    fun deleteSelected() {
        val items = selectedItemsSnapshot()
        if (items.isEmpty()) return
        clearSelection()
        vmScope.launch {
            isTransferringFlow.value = true
            val settings = settingsPreferences?.settingsState?.value
            if (recycleBinManager != null && settings != null && settings.isRecycleBinActive) {
                val result = recycleBinManager.moveToTrash(items, settings.recycleBinRetentionDays)
                isTransferringFlow.value = false
                repository.refresh()
                if (isLanBucket && lanGalleryRepository != null) lanGalleryRepository.refreshAlbum(bucketId)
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
                if (isLanBucket && lanGalleryRepository != null) lanGalleryRepository.refreshAlbum(bucketId)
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
            if (isLanBucket && lanGalleryRepository != null) lanGalleryRepository.refreshAlbum(bucketId)
        }
        statusMessageFlow.value = UiText.StringResource(
            if (confirmed) R.string.folder_status_originals_removed else R.string.folder_status_deletion_cancelled
        )
    }

    fun enqueueAutoTagFolder() {
        val ctx = appContext ?: return
        if (!uiState.value.isAutoTaggerInstalled) {
            statusMessageFlow.value = UiText.StringResource(R.string.folder_status_tagger_model_required)
            return
        }
        AutoTagWorkScheduler.enqueueFolderAutoTag(
            context = ctx,
            bucketId = bucketId,
            bucketName = folderName
        )
        statusMessageFlow.value = UiText.StringResource(R.string.folder_status_auto_tag_started, folderName)
    }

    fun requestAutoTagWithAiTarget(target: AiExecutionTarget) {
        val ctx = appContext ?: return
        if (target == AiExecutionTarget.ON_DEVICE) {
            enqueueAutoTagFolder()
            return
        }
        val coord = aiCoordinator ?: return
        if (!target.isExternalCloud) {
            AutoTagWorkScheduler.enqueueFolderAutoTag(
                context = ctx,
                bucketId = bucketId,
                bucketName = folderName,
                executionTargetId = target.id
            )
            statusMessageFlow.value = UiText.StringResource(R.string.folder_status_vision_running, target.label)
            return
        }

        vmScope.launch {
            val photos = uiState.value.items.filter { !it.isVideo && !it.isAudio }
            val protectedIds = settingsPreferences?.settingsFlow?.first()?.protectedBucketIds.orEmpty()
            val skipped = photos.count { item ->
                coord.privacyGuard.isProtectedMediaLocation(
                    localPathOrUri = item.uri.toString(),
                    bucketId = item.bucketId,
                    protectedBucketIds = protectedIds
                )
            }
            val eligibleCount = (photos.size - skipped).coerceAtLeast(0)
            if (eligibleCount == 0) {
                statusMessageFlow.value = UiText.StringResource(
                    R.string.folder_status_vision_blocked_nomedia,
                    folderName
                )
                return@launch
            }
            when (
                val check = coord.preflightTarget(
                    target = target,
                    plannedRequests = eligibleCount,
                    strictBatchCheck = true
                )
            ) {
                is CloudQuotaPreflightResult.Blocked -> {
                    quotaBlockFlow.value = QuotaBlockPromptState(
                        serviceId = check.serviceId,
                        reason = check.reason,
                        capMetric = check.metric.label,
                        usedValue = check.used,
                        capValue = check.cap
                    )
                }
                is CloudQuotaPreflightResult.Allowed -> {
                    cloudPreFlightFlow.value = CloudBatchPreFlightState(
                        target = target,
                        plannedCount = eligibleCount,
                        skippedProtectedCount = skipped,
                        ledgerSummary = check.summary
                    )
                }
                null -> Unit
            }
        }
    }

    fun confirmCloudBatchPreFlight() {
        val ctx = appContext ?: return
        val pending = cloudPreFlightFlow.value ?: return
        cloudPreFlightFlow.value = null
        AutoTagWorkScheduler.enqueueFolderAutoTag(
            context = ctx,
            bucketId = bucketId,
            bucketName = folderName,
            executionTargetId = pending.target.id
        )
        statusMessageFlow.value = UiText.PluralResource(
            R.plurals.folder_status_cloud_queued,
            pending.plannedCount,
            pending.plannedCount,
            pending.target.label
        )
    }

    fun dismissCloudBatchPreFlight() {
        cloudPreFlightFlow.value = null
    }

    fun dismissQuotaBlockPrompt() {
        quotaBlockFlow.value = null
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

    private fun refreshAfterMutation() {
        repository.refresh()
        if (isLanBucket && lanGalleryRepository != null) {
            vmScope.launch { lanGalleryRepository.refreshAlbum(bucketId) }
        }
    }

    private data class PrimarySlice(
        val items: List<GalleryMediaItem>,
        val folders: List<GalleryFolder>,
        val prefs: com.danielsapps.suite1337.core.gallery.GalleryPreferencesState,
        val rollup: FolderRollupResult
    )

    private data class ControlState(
        val filter: GalleryMediaFilter,
        val query: String,
        val selectedIds: Set<String>,
        val isTransferring: Boolean,
        val statusMessage: UiText?,
        val explicitSelectionMode: Boolean
    )

    private data class ExtraState(
        val pendingDeleteIntentSender: IntentSender?,
        val audioSession: FolderAudioSessionState,
        val isAutoTaggerInstalled: Boolean,
        val autoTagProgress: AutoTagBatchProgress
    )

    companion object {
        fun factory(
            bucketId: String,
            folderName: String,
            repository: MediaStoreRepository,
            preferences: GalleryFilterPreferences,
            fileOperations: GalleryFileOperations,
            fileTransferManager: FileTransferManager? = null,
            audioSessionController: FolderAudioSessionController? = null,
            recycleBinManager: RecycleBinManager? = null,
            settingsPreferences: AppSettingsPreferences? = null,
            appContext: Context? = null,
            localAiModelRepository: LocalAiModelRepository? = null,
            aiCoordinator: AiVisionAndCloudCoordinator? = null,
            lanGalleryRepository: com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return FolderDetailViewModel(
                    bucketId = bucketId,
                    folderName = folderName,
                    repository = repository,
                    preferences = preferences,
                    fileOperations = fileOperations,
                    fileTransferManager = fileTransferManager,
                    audioSessionController = audioSessionController,
                    recycleBinManager = recycleBinManager,
                    settingsPreferences = settingsPreferences,
                    appContext = appContext?.applicationContext,
                    localAiModelRepository = localAiModelRepository,
                    aiCoordinator = aiCoordinator,
                    lanGalleryRepository = lanGalleryRepository
                ) as T
            }
        }
    }
}
