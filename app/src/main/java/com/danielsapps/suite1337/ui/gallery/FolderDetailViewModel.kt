package com.danielsapps.suite1337.ui.gallery

import android.content.Context
import android.content.IntentSender
import android.net.Uri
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
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout
import com.danielsapps.suite1337.core.gallery.FolderLaunchMode
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderRollupResult
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFilterPreferences
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GalleryPreferencesState
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.SafBucketId
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryDiscoveryScanner
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryIds
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryRepository
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.ai.vision.QuotaBlockPromptState
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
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
    /** Immediate child folder cards shown above direct files (or full-height when parent has 0 direct items). */
    val childFolders: List<GalleryFolder> = emptyList(),
    /** Drill-down trail from the Folders root to this folder (the last crumb is the current folder). */
    val breadcrumbs: List<FolderBreadcrumb> = emptyList(),
    val items: List<GalleryMediaItem> = emptyList(),
    val allFolders: List<GalleryFolder> = emptyList(),
    val favoriteUris: Set<String> = emptySet(),
    val mediaFilter: GalleryMediaFilter = GalleryMediaFilter.ALL,
    val sortOption: GallerySortOption = GallerySortOption.DATE_DESC,
    val gridColumns: Int = 3,
    val folderGridColumns: Int = GalleryGridSizing.DEFAULT_FOLDER_GRID_COLUMNS,
    val mediaGridColumns: Int = GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS,
    val thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    val folderDetailSubfolderLayout: FolderDetailSubfolderLayout = FolderDetailSubfolderLayout.TOP_GRID_TILES,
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
    val selectedItems: List<GalleryMediaItem> get() = items.filter { it.id in selectedIds }
    val launchMode: FolderLaunchMode get() = currentFolder?.launchMode ?: FolderLaunchMode.STANDARD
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
    private val lanGalleryRepository: LanGalleryRepository? = null
) : ViewModel() {

    private val isLanBucket: Boolean = bucketId.startsWith(LAN_BUCKET_PREFIX)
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

    private val fileAndAiOps = FolderDetailFileAndAiOps(
        bucketId = bucketId,
        folderName = folderName,
        repository = repository,
        fileOperations = fileOperations,
        fileTransferManager = fileTransferManager,
        recycleBinManager = recycleBinManager,
        settingsPreferences = settingsPreferences,
        appContext = appContext,
        aiCoordinator = aiCoordinator,
        isTransferringFlow = isTransferringFlow,
        statusMessageFlow = statusMessageFlow,
        pendingDeleteSenderFlow = pendingDeleteSenderFlow,
        cloudPreFlightFlow = cloudPreFlightFlow,
        quotaBlockFlow = quotaBlockFlow,
        onRefreshLanAlbum = { if (isLanBucket) lanGalleryRepository?.refreshAlbum(bucketId) }
    )

    private val folderItemsFlow = combine(mediaFilterFlow, searchQueryFlow, preferences.preferencesFlow) { f, q, p ->
        Triple(f, q, p.sortOption)
    }.flatMapLatest { (filter, query, sortOpt) ->
        when {
            isLanBucket && lanGalleryRepository != null ->
                lanGalleryRepository.observeMediaInLanAlbum(bucketId, filter, query, sortOpt)
            bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID && lanGalleryRepository != null ->
                combine(
                    repository.observeMediaInFolder(bucketId, filter, query, sortOpt),
                    lanGalleryRepository.observeVisibleLanMediaItems(filter, query),
                    preferences.preferencesFlow
                ) { localFavs, visibleLanItems, prefs ->
                    val filteredLocal = localFavs.filter { lanGalleryRepository.isRemoteMediaUriPermitted(it.uri.toString()) }
                    val matchingLanFavs = visibleLanItems.filter { it.uri.toString() in prefs.favoriteUris }
                    val merged = if (matchingLanFavs.isEmpty()) filteredLocal else (filteredLocal + matchingLanFavs).distinctBy { it.id }
                    GallerySortComparators.sortMediaItems(merged, sortOpt)
                }
            else -> repository.observeMediaInFolder(bucketId, filter, query, sortOpt)
        }
    }.onStart { if (latestItems.isNotEmpty()) emit(latestItems) }

    private val directChildSubfoldersFlow = when {
        isLanBucket && lanGalleryRepository != null ->
            lanGalleryRepository.observeChildSubfoldersInLanAlbum(bucketId)
        bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) && SafBucketId.decode(bucketId) == null ->
            flow {
                val rootDir = File(bucketId.removePrefix(MediaStoreRepository.HIDDEN_BUCKET_PREFIX))
                val children = if (rootDir.isDirectory) {
                    rootDir.listFiles()?.filter { dir ->
                        dir.isDirectory && !LanGalleryDiscoveryScanner.shouldSkipSubfolder(
                            dir.name, dir.absolutePath, showHiddenFolders = true
                        )
                    }.orEmpty().map { dir ->
                        val childBucket = "${MediaStoreRepository.HIDDEN_BUCKET_PREFIX}${dir.absolutePath}"
                        val modMs = GallerySortComparators.normalizeEpochMs(dir.lastModified())
                        GalleryFolder(
                            bucketId = childBucket,
                            displayName = dir.name,
                            relativePath = rootDir.name,
                            coverUri = Uri.EMPTY,
                            coverIsVideo = false,
                            itemCount = 0,
                            latestModifiedSec = modMs / 1_000L,
                            isHiddenFolder = true,
                            hasNomedia = true,
                            mediaTag = FolderMediaTag.MIXED,
                            latestModifiedMs = modMs
                        )
                    }
                } else emptyList()
                emit(children)
            }.flowOn(Dispatchers.IO)
        else -> flowOf(emptyList())
    }

    private val lanCurrentFolderFlow = if (isLanBucket && lanGalleryRepository != null) {
        lanGalleryRepository.observeVisibleLanFolders()
    } else flowOf(emptyList())

    private val audioSessionFlow = audioSessionController?.state ?: flowOf(FolderAudioSessionState())
    private val autoTagProgressFlow = if (appContext != null) {
        AutoTagWorkScheduler.observeFolderAutoTagProgress(appContext, bucketId)
    } else flowOf(AutoTagBatchProgress())
    private val availableAiCapabilitiesFlow = localAiModelRepository?.availableCapabilities ?: flowOf(emptySet())
    private val availableAiTargetsFlow = aiCoordinator?.observeAvailableTargets() ?: flowOf(listOf(AiExecutionTarget.ON_DEVICE))

    val uiState: StateFlow<FolderDetailUiState> = combine(
        combine(
            folderItemsFlow,
            repository.observeAllDiscoveredFolders(),
            preferences.preferencesFlow,
            repository.observeFolderRollup(),
            combine(directChildSubfoldersFlow, lanCurrentFolderFlow) { ch, lf -> ch to lf }
        ) { items, folders, prefs, rollup, (extraChildren, lanFolders) ->
            PrimarySlice(items, folders, prefs, rollup, extraChildren, lanFolders)
        },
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
        combine(pendingDeleteSenderFlow, audioSessionFlow, availableAiCapabilitiesFlow, autoTagProgressFlow) { s, a, caps, auto ->
            ExtraState(s, a, LocalAiCapability.AUTO_IMAGE_TAGGER in caps, auto)
        },
        combine(availableAiTargetsFlow, cloudPreFlightFlow, quotaBlockFlow) { targets, preFlight, quotaBlock ->
            Triple(targets, preFlight, quotaBlock)
        }
    ) { primary, controls, extras, aiUi ->
        val matchedFolder = if (isLanBucket) {
            primary.lanFolders.firstOrNull { it.bucketId == bucketId }
                ?: primary.folders.firstOrNull { it.bucketId == bucketId }
        } else {
            primary.folders.firstOrNull { it.bucketId == bucketId } ?: primary.rollup.findCard(bucketId)
        }
        val resolvedDisplayName = if (isLanBucket) {
            lanGalleryRepository?.resolveAlbumDisplayName(bucketId) ?: folderName
        } else {
            matchedFolder?.displayName ?: folderName
        }
        val resolvedChildrenRaw = if (isLanBucket) {
            primary.extraChildren
        } else {
            val rollupChildren = primary.rollup.childrenByParent[bucketId].orEmpty()
            if (rollupChildren.isNotEmpty()) {
                rollupChildren
            } else if (primary.extraChildren.isNotEmpty()) {
                primary.extraChildren
            } else {
                deriveDirectLocalChildFolders(matchedFolder, primary.folders)
            }
        }
        val resolvedChildren = GallerySortComparators.sortFolders(
            folders = resolvedChildrenRaw,
            option = primary.prefs.sortOption,
            keepPinnedFirst = true
        )
        val breadcrumbs = buildBreadcrumbs(resolvedDisplayName, primary.rollup)
        FolderDetailUiState(
            bucketId = bucketId,
            folderName = resolvedDisplayName,
            currentFolder = matchedFolder,
            childFolders = resolvedChildren,
            breadcrumbs = breadcrumbs,
            items = primary.items,
            allFolders = primary.folders,
            favoriteUris = primary.prefs.favoriteUris,
            mediaFilter = controls.filter,
            sortOption = primary.prefs.sortOption,
            gridColumns = primary.prefs.mediaGridColumns,
            folderGridColumns = primary.prefs.folderGridColumns,
            mediaGridColumns = primary.prefs.mediaGridColumns,
            thumbnailFitMode = primary.prefs.thumbnailFitMode,
            folderDetailSubfolderLayout = primary.prefs.folderDetailSubfolderLayout,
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
        audioSessionController?.let { controller ->
            vmScope.launch {
                combine(
                    folderItemsFlow,
                    repository.observeAllDiscoveredFolders(),
                    settingsPreferences?.settingsFlow ?: flowOf(AppSettings())
                ) { items, folders, settings ->
                    Triple(folders.firstOrNull { it.bucketId == bucketId }, items, settings)
                }.collect { (folder, items, settings) ->
                    if (!settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER)) {
                        controller.dismissMiniPlayer()
                        return@collect
                    }
                    controller.bindFolder(
                        bucketId = bucketId,
                        folderName = folder?.displayName ?: folderName,
                        launchMode = folder?.launchMode ?: FolderLaunchMode.STANDARD,
                        items = items,
                        folderTags = folder?.effectiveTags ?: emptySet()
                    )
                }
            }
        }
    }

    private fun buildBreadcrumbs(resolvedDisplayName: String, rollup: FolderRollupResult): List<FolderBreadcrumb> =
        buildList {
            add(FolderBreadcrumb(bucketId = null, label = UiText.StringResource(R.string.folder_breadcrumbs_root)))
            if (isLanBucket) {
                val regId = LanGalleryIds.parseRegistrationFolderId(bucketId)
                val sub = LanGalleryIds.parseSubPath(bucketId)
                if (regId != null && sub.isNotEmpty()) {
                    val baseName = lanGalleryRepository?.resolveRegistrationBaseName(bucketId) ?: folderName
                    add(FolderBreadcrumb(LanGalleryIds.albumBucketId(regId, ""), UiText.DynamicString(baseName)))
                    val segments = sub.split('/').filter { it.isNotBlank() }
                    for (i in 0 until segments.size - 1) {
                        val ancestorSub = segments.take(i + 1).joinToString("/")
                        add(FolderBreadcrumb(LanGalleryIds.albumBucketId(regId, ancestorSub), UiText.DynamicString(segments[i])))
                    }
                }
            } else {
                rollup.ancestorsOf(bucketId).forEach { id ->
                    add(FolderBreadcrumb(id, UiText.DynamicString(rollup.findCard(id)?.displayName ?: id)))
                }
            }
            add(FolderBreadcrumb(bucketId, UiText.DynamicString(resolvedDisplayName)))
        }

    fun setFolderMediaTags(tags: Set<FolderMediaTag>) {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return
        vmScope.launch {
            preferences.setManualFolderTags(bucketId, tags)
            statusMessageFlow.value = if (tags.isEmpty()) UiText.StringResource(R.string.folder_status_reset_tags)
            else UiText.StringResource(R.string.folder_status_updated_tags, joinTagLabels(tags))
        }
    }

    fun togglePinFolder() {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return
        val wasPinned = uiState.value.currentFolder?.isPinned == true
        vmScope.launch {
            preferences.togglePinnedFolder(bucketId)
            statusMessageFlow.value = UiText.StringResource(if (wasPinned) R.string.folder_status_unpinned else R.string.folder_status_pinned)
        }
    }

    fun toggleProtectFolder() {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return
        val wasProtected = uiState.value.currentFolder?.isProtected == true
        vmScope.launch {
            preferences.setProtectedFoldersBatch(listOf(bucketId), !wasProtected)
            statusMessageFlow.value = UiText.StringResource(if (wasProtected) R.string.folder_status_unprotected else R.string.folder_status_protected)
        }
    }

    fun resetCustomCover() {
        vmScope.launch {
            preferences.setCustomFolderCover(bucketId, null)
            statusMessageFlow.value = UiText.StringResource(R.string.folder_status_cover_reset)
        }
    }

    fun playAudioTrack(item: GalleryMediaItem) {
        val state = uiState.value
        audioSessionController?.playTrack(
            track = item,
            folderTracks = state.items.filter { it.isAudio }.ifEmpty { null },
            folderNameOverride = state.folderName
        )
    }

    fun playOrResumeAudioSession() { audioSessionController?.playOrResumeFolder() }
    fun toggleAudioPlayPause() { audioSessionController?.togglePlayPause() }
    fun seekAudioBy(deltaMs: Long) { audioSessionController?.seekBy(deltaMs) }
    fun skipBackAudiobook() { audioSessionController?.skipBackAudiobook() }
    fun skipForwardAudiobook() { audioSessionController?.skipForwardAudiobook() }
    fun setAudioPlaybackSpeed(speed: Float) { audioSessionController?.setPlaybackSpeed(speed) }
    fun skipNextTrack() { audioSessionController?.skipNext() }
    fun skipPreviousTrack() { audioSessionController?.skipPrevious() }
    fun toggleShuffle() { audioSessionController?.toggleShuffle() }
    fun reshuffle() { audioSessionController?.reshuffle() }
    fun cycleRepeatMode() { audioSessionController?.cycleRepeatMode() }

    fun setMediaFilter(filter: GalleryMediaFilter) { mediaFilterFlow.value = filter }
    fun setSearchQuery(query: String) { searchQueryFlow.value = query }
    fun setSortOption(option: GallerySortOption) {
        if (option != uiState.value.sortOption) {
            ViewerReturnScrollCoordinator.Default.clearScopesWithPrefix("gallery:")
        }
        vmScope.launch { preferences.setSortOption(option) }
    }
    fun setGridColumns(columns: Int) = setMediaGridColumns(columns)
    fun setMediaGridColumns(columns: Int) { vmScope.launch { preferences.setMediaGridColumns(GalleryGridSizing.clampMediaColumns(columns)) } }
    fun setFolderGridColumns(columns: Int) { vmScope.launch { preferences.setFolderGridColumns(GalleryGridSizing.clampFolderColumns(columns)) } }
    fun cycleGridColumns() = setMediaGridColumns(GalleryGridSizing.cycleMediaColumns(uiState.value.mediaGridColumns))
    fun toggleThumbnailFitMode() { vmScope.launch { preferences.toggleThumbnailFitMode() } }
    fun setThumbnailFitMode(mode: ThumbnailFitMode) { vmScope.launch { preferences.setThumbnailFitMode(mode) } }
    fun setFolderDetailSubfolderLayout(layout: FolderDetailSubfolderLayout) { vmScope.launch { preferences.setFolderDetailSubfolderLayout(layout) } }
    fun setOpenedMediaBrightnessMode(mode: com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode) { vmScope.launch { preferences.setOpenedMediaBrightnessMode(mode) } }
    fun togglePinSubfolder(childBucketId: String) { vmScope.launch { preferences.togglePinnedFolder(childBucketId) } }
    fun setShowHiddenFolders(show: Boolean) { vmScope.launch { preferences.setShowHiddenFolders(show) } }

    fun enterSelectionMode() { explicitSelectionModeFlow.value = true }
    fun toggleSelection(itemId: String) { selectedIdsFlow.update { if (itemId in it) it - itemId else it + itemId } }
    fun selectAll() { selectedIdsFlow.value = latestItems.ifEmpty { uiState.value.items }.map { it.id }.toSet() }
    fun clearSelection() { explicitSelectionModeFlow.value = false; selectedIdsFlow.value = emptySet() }

    private fun selectedItemsSnapshot(): List<GalleryMediaItem> {
        val ids = selectedIdsFlow.value
        return if (ids.isEmpty()) emptyList() else latestItems.ifEmpty { uiState.value.items }.filter { it.id in ids }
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
                if (!allFavorited) R.plurals.gallery_status_added_favorites else R.plurals.gallery_status_removed_favorites,
                items.size
            )
        }
    }

    fun copySelectedToDestination(destination: TransferDestination) {
        val items = selectedItemsSnapshot().ifEmpty { return }
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_copy, items.size, items.size)
        vmScope.launch { fileAndAiOps.copyToDestination(items, destination) }
    }

    fun moveSelectedToDestination(destination: TransferDestination) {
        val items = selectedItemsSnapshot().ifEmpty { return }
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_move, items.size, items.size)
        vmScope.launch { fileAndAiOps.moveToDestination(items, destination) }
    }

    fun copySelectedToAlbum(albumName: String) {
        val items = selectedItemsSnapshot().ifEmpty { return }
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_copy, items.size, items.size)
        vmScope.launch { fileAndAiOps.copyItemsToAlbum(items, albumName) }
    }

    fun moveSelectedToAlbum(albumName: String) {
        val items = selectedItemsSnapshot().ifEmpty { return }
        clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.gallery_status_preparing_move, items.size, items.size)
        vmScope.launch { fileAndAiOps.moveItemsToAlbum(items, albumName) }
    }

    fun deleteSelected() {
        val items = selectedItemsSnapshot().ifEmpty { return }
        clearSelection()
        vmScope.launch { fileAndAiOps.deleteItems(items) }
    }

    fun onSystemDeleteCompleted(confirmed: Boolean) {
        vmScope.launch { fileAndAiOps.onSystemDeleteCompleted(confirmed) }
    }

    fun enqueueAutoTagFolder() = fileAndAiOps.enqueueAutoTagFolder(uiState.value.isAutoTaggerInstalled)

    fun requestAutoTagWithAiTarget(target: AiExecutionTarget) {
        vmScope.launch { fileAndAiOps.requestAutoTagWithAiTarget(target, uiState.value.isAutoTaggerInstalled, uiState.value.items) }
    }

    fun confirmCloudBatchPreFlight() = fileAndAiOps.confirmCloudBatchPreFlight()
    fun dismissCloudBatchPreFlight() { cloudPreFlightFlow.value = null }
    fun dismissQuotaBlockPrompt() { quotaBlockFlow.value = null }
    fun clearStatusMessage() { statusMessageFlow.value = null }

    private fun deriveDirectLocalChildFolders(
        current: GalleryFolder?,
        allFolders: List<GalleryFolder>
    ): List<GalleryFolder> {
        val basePath = current?.relativePath?.replace('\\', '/')?.trim('/')?.takeIf { it.isNotEmpty() }
            ?: return emptyList()
        val prefix = "$basePath/"
        val seen = LinkedHashMap<String, GalleryFolder>()
        for (candidate in allFolders) {
            if (candidate.bucketId == bucketId || candidate.isLanFolder || candidate.isVirtualFavorites) continue
            val candPath = candidate.relativePath.replace('\\', '/').trim('/')
            if (!candPath.startsWith(prefix, ignoreCase = true)) continue
            val remainder = candPath.substring(prefix.length)
            if (remainder.isEmpty()) continue
            val directChildSeg = remainder.substringBefore('/')
            val isDirect = !remainder.contains('/')
            val key = directChildSeg.lowercase(Locale.US)
            if (isDirect) {
                seen[key] = candidate
            } else if (key !in seen) {
                seen[key] = candidate.copy(
                    displayName = directChildSeg,
                    relativePath = "$basePath/$directChildSeg/"
                )
            }
        }
        return seen.values.sortedBy { it.displayName.lowercase(Locale.US) }
    }

    private fun joinTagLabels(tags: Set<FolderMediaTag>): UiText {
        val parts = tags.map { UiText.StringResource(it.labelRes) }
        var acc = parts.first()
        for (i in 1 until parts.size) acc = UiText.StringResource(R.string.folder_tag_join, acc, parts[i])
        return acc
    }

    private data class PrimarySlice(
        val items: List<GalleryMediaItem>,
        val folders: List<GalleryFolder>,
        val prefs: GalleryPreferencesState,
        val rollup: FolderRollupResult,
        val extraChildren: List<GalleryFolder>,
        val lanFolders: List<GalleryFolder>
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
            lanGalleryRepository: LanGalleryRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = FolderDetailViewModel(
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
