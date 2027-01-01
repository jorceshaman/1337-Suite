package com.danielsapps.suite1337.ui.gallery

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderRollup
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.explorer.IncludeNetworkFolderDraft
import com.danielsapps.suite1337.ui.explorer.IncludeNetworkFolderSubmission

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel,
    settings: AppSettings = AppSettings(),
    privacyUnlocked: Boolean = true,
    onRequestPrivacyUnlock: ((reason: String, onGranted: () -> Unit) -> Unit)? = null,
    onOpenFolder: (bucketId: String, folderName: String) -> Unit,
    onOpenAllMediaViewer: (initialItemId: String) -> Unit,
    onOpenSearch: (() -> Unit)? = null,
    onOpenDocumentsSearch: (() -> Unit)? = null,
    onOpenInExplorer: ((String?) -> Unit)? = null,
    onOpenPlaces: (() -> Unit)? = null,
    onComparePhotos: ((List<Uri>) -> Unit)? = null,
    onBatchConvertPhotos: (List<Uri>) -> Unit,
    onBatchCompressPhotos: (List<Uri>) -> Unit,
    onBatchStripExif: (List<Uri>) -> Unit,
    onConvertVideo: (Uri) -> Unit,
    onBatchConvertVideos: ((List<Uri>) -> Unit)? = null,
    onMergeVideos: (List<Uri>) -> Unit,
    onCreateSlideshow: (List<Uri>) -> Unit,
    onCreateCollage: ((List<Uri>) -> Unit)? = null,
    onStitchPhotos: ((List<Uri>) -> Unit)? = null,
    onWatermarkPhotos: ((List<Uri>) -> Unit)? = null,
    onAiEnhancePhotos: ((List<Uri>) -> Unit)? = null,
    onSmartShare: ((List<Uri>) -> Unit)? = null,
    onLocalSend: ((List<Uri>) -> Unit)? = null,
    onArchiveToPaperless: ((List<GalleryMediaItem>) -> Unit)? = null,
    onScanAsDocument: ((List<GalleryMediaItem>) -> Unit)? = null,
    onBatchRename: ((List<Uri>) -> Unit)? = null,
    onOpenRecycleBin: (() -> Unit)? = null,
    onOpenHealthScanner: (() -> Unit)? = null,
    onOpenAutoTagLibrary: ((targetBucketIds: List<String>, label: String) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onOpenGallerySettings: (() -> Unit)? = null,
    mountRegistry: com.danielsapps.suite1337.core.explorer.fs.MountRegistry? = null,
    onOpenLicenses: () -> Unit,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    onRevealLanFolderInExplorer: ((mountId: String, remotePath: String) -> Unit)? = null,
    onUpdateLanFolderInclusion: (suspend (IncludeNetworkFolderDraft, IncludeNetworkFolderSubmission) -> Unit)? = null,
    onLoadLanFolderDraft: (suspend (folderId: String) -> IncludeNetworkFolderDraft?)? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val resources = LocalResources.current

    var menuState by remember { mutableStateOf(GalleryQuickSettingsMenuState()) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameInput by remember { mutableStateOf("") }
    var showManageFoldersSheet by remember { mutableStateOf(false) }
    var activeAlbumAction by remember { mutableStateOf<AlbumTransferAction?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showDeleteFoldersConfirm by remember { mutableStateOf(false) }
    var showFolderTagSheet by remember { mutableStateOf(false) }
    var showFolderRulesSheet by remember { mutableStateOf(false) }
    var folderRulesTargets by remember { mutableStateOf<List<GalleryFolder>>(emptyList()) }
    var showGroupNameDialog by remember { mutableStateOf(false) }
    var groupNameInput by remember { mutableStateOf("") }
    var lanContextFolder by remember { mutableStateOf<GalleryFolder?>(null) }
    var lanEditDraft by remember { mutableStateOf<IncludeNetworkFolderDraft?>(null) }
    val uiScope = rememberCoroutineScope()

    val markTransientSystemLaunch = LocalMarkTransientSystemLaunch.current
    val deleteSenderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onSystemDeleteCompleted(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(state.pendingDeleteIntentSender) {
        val sender = state.pendingDeleteIntentSender ?: return@LaunchedEffect
        markTransientSystemLaunch()
        deleteSenderLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    LaunchedEffect(state.statusMessage, state.lastExcludedUndoBucketIds) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        val hasUndo = state.lastExcludedUndoBucketIds.isNotEmpty()
        val result = snackbarHostState.showSnackbar(
            message = msg.asString(context),
            actionLabel = if (hasUndo) resources.getString(R.string.gallery_action_undo) else null,
            duration = if (hasUndo) SnackbarDuration.Long else SnackbarDuration.Short
        )
        viewModel.clearStatusMessage()
        if (result == SnackbarResult.ActionPerformed && hasUndo) {
            viewModel.undoLastExcludeFolders()
        } else if (hasUndo) {
            viewModel.clearUndoExcludeState()
        }
    }

    fun guardPrivacyAction(reason: String, action: () -> Unit) {
        if (settings.requirePrivacyAuth && !privacyUnlocked && onRequestPrivacyUnlock != null) {
            onRequestPrivacyUnlock(reason, action)
        } else {
            action()
        }
    }

    Scaffold(
        topBar = {
            when {
                state.folderSelectionMode -> {
                    TopAppBar(
                        title = {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.gallery_selected_folders_count,
                                    state.selectedFolderBucketIds.size,
                                    state.selectedFolderBucketIds.size
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = viewModel::clearFolderSelection) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.gallery_action_clear_folder_selection))
                            }
                        },
                        actions = {
                            IconButton(onClick = viewModel::selectAllVisibleFolders) {
                                Icon(Icons.Default.SelectAll, contentDescription = stringResource(R.string.gallery_action_select_all_folders))
                            }
                        }
                    )
                }

                state.selectionMode -> {
                    TopAppBar(
                        title = {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.gallery_selected_count,
                                    state.selectedIds.size,
                                    state.selectedIds.size
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = viewModel::clearSelection) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.gallery_action_clear_selection))
                            }
                        },
                        actions = {
                            IconButton(onClick = viewModel::selectAllVisible) {
                                Icon(Icons.Default.SelectAll, contentDescription = stringResource(R.string.gallery_action_select_all))
                            }
                        }
                    )
                }

                else -> {
                    AppTopBar(
                        title = stringResource(
                            if (state.preferences.galleryViewMode == GalleryViewMode.FOLDERS) R.string.view_mode_folders
                            else R.string.view_mode_all_media
                        ),
                        actions = {
                            if (onOpenSearch != null && settings.isFeatureVisible(AppFeature.GALLERY_SEARCH)) {
                                IconButton(
                                    onClick = onOpenSearch,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Search,
                                        contentDescription = stringResource(R.string.drawer_item_gallery_search)
                                    )
                                }
                            }
                            val isFoldersViewForMenu = state.preferences.galleryViewMode == GalleryViewMode.FOLDERS
                            GalleryQuickSettingsMenuBox(
                                menuState = menuState,
                                onToggleDropdown = { menuState = menuState.onTopBarSettingsButtonClicked() },
                                onDismissDropdown = { menuState = menuState.onDismissQuickDropdown() },
                                onOpenMoreSettings = { menuState = menuState.onOpenMoreSettingsClicked() },
                                sortOption = state.preferences.sortOption,
                                onSelectSortOption = viewModel::setSortOption,
                                thumbnailFitMode = state.preferences.thumbnailFitMode,
                                onSetThumbnailFitMode = viewModel::setThumbnailFitMode,
                                gridColumns = if (isFoldersViewForMenu) state.preferences.folderGridColumns else state.preferences.mediaGridColumns,
                                minGridColumns = if (isFoldersViewForMenu) GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS else GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS,
                                maxGridColumns = if (isFoldersViewForMenu) GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS else GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS,
                                onChangeGridColumns = { cols ->
                                    if (isFoldersViewForMenu) viewModel.setFolderGridColumns(cols)
                                    else viewModel.setMediaGridColumns(cols)
                                },
                                showHiddenFolders = state.preferences.showHiddenFolders,
                                onSetShowHiddenFolders = if (settings.isHiddenFoldersFeatureEnabled) {
                                    { targetShow ->
                                        if (targetShow) {
                                            guardPrivacyAction(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                                                viewModel.setShowHiddenFolders(true)
                                            }
                                        } else {
                                            viewModel.setShowHiddenFolders(false)
                                        }
                                    }
                                } else null,
                                showUnlockedLanFolders = state.showUnlockedLanFolders,
                                lanGalleryVisibilityPolicy = state.lanGalleryVisibilityPolicy,
                                onSetShowUnlockedLanFolders = viewModel::setShowUnlockedLanFolders,
                                showQuickMediaFilter = !isFoldersViewForMenu,
                                activeMediaFilter = state.mediaFilter,
                                onSelectMediaFilter = viewModel::setMediaFilter,
                                collapseNestedFolderTrees = state.preferences.collapseNestedFolderTrees,
                                onSetCollapseNestedFolderTrees = if (isFoldersViewForMenu) viewModel::setCollapseNestedFolderTrees else null,
                                subfolderGroupingMaxDepth = state.preferences.subfolderGroupingMaxDepth,
                                onSetSubfolderGroupingMaxDepth = if (isFoldersViewForMenu) viewModel::setSubfolderGroupingMaxDepth else null
                            )
                        }
                    )
                }
            }
        },
        bottomBar = {
            when {
                state.folderSelectionMode -> {
                    FolderMultiSelectBar(
                        selectedFolders = state.selectedFolders,
                        settings = settings,
                        onSetMediaTags = { showFolderTagSheet = true },
                        onBatchConvertCompress = {
                            viewModel.collectMediaInSelectedFolders { photos, videos ->
                                if (photos.isNotEmpty() && settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                                    onBatchConvertPhotos(photos)
                                } else if (videos.isNotEmpty() && settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS)) {
                                    if (videos.size > 1 && onBatchConvertVideos != null) onBatchConvertVideos(videos)
                                    else onConvertVideo(videos.first())
                                }
                            }
                        },
                        onTogglePin = viewModel::togglePinSelectedFolders,
                        onHideExclude = viewModel::hideExcludeSelectedFolders,
                        onToggleProtect = viewModel::toggleProtectSelectedFolders,
                        onDeleteFolders = { showDeleteFoldersConfirm = true },
                        onAutoTagFolders = onOpenAutoTagLibrary?.let { open ->
                            {
                                val expandedIds = FolderRollup.expandLeafBucketIds(state.selectedFolders)
                                val label = state.selectedFolders.joinToString(", ") { it.displayName }
                                viewModel.clearFolderSelection()
                                if (expandedIds.isNotEmpty()) open(expandedIds, label)
                            }
                        },
                        onGroupUnderParent = { groupNameInput = ""; showGroupNameDialog = true },
                        onEditCategoryAndVisibility = {
                            folderRulesTargets = state.selectedFolders
                            showFolderRulesSheet = true
                        },
                        onUngroup = viewModel::ungroupSelectedFolders
                    )
                }

                state.selectionMode -> {
                    GalleryMultiSelectBar(
                        selectedItems = state.selectedItems,
                        settings = settings,
                        onComparePhotos = onComparePhotos?.let { compare ->
                            {
                                val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                                viewModel.clearSelection()
                                if (photos.size in 2..4) compare(photos)
                            }
                        },
                        onToggleFavorite = viewModel::toggleFavoriteSelectedMedia,
                        onSmartShare = onSmartShare?.let { share ->
                            {
                                val uris = state.selectedItems.map { it.uri }
                                viewModel.clearSelection()
                                if (uris.isNotEmpty()) share(uris)
                            }
                        },
                        onLocalSend = onLocalSend?.let { send ->
                            {
                                val uris = state.selectedItems.map { it.uri }
                                viewModel.clearSelection()
                                if (uris.isNotEmpty()) send(uris)
                            }
                        },
                        onArchiveToPaperless = onArchiveToPaperless?.let { archive ->
                            {
                                val picked = state.selectedItems
                                viewModel.clearSelection()
                                if (picked.isNotEmpty()) archive(picked)
                            }
                        },
                        onScanAsDocument = onScanAsDocument?.let { scan ->
                            {
                                val picked = state.selectedItems
                                viewModel.clearSelection()
                                if (picked.isNotEmpty()) scan(picked)
                            }
                        },
                        onBatchRename = onBatchRename?.let { rename ->
                            {
                                val uris = state.selectedItems.map { it.uri }
                                viewModel.clearSelection()
                                if (uris.isNotEmpty()) rename(uris)
                            }
                        },
                        onMoveTo = { activeAlbumAction = AlbumTransferAction.MOVE },
                        onCopyTo = { activeAlbumAction = AlbumTransferAction.COPY },
                        onBatchConvert = {
                            val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                            val videos = state.selectedItems.filter { it.isVideo }.map { it.uri }
                            viewModel.clearSelection()
                            if (photos.isNotEmpty() && settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                                onBatchConvertPhotos(photos)
                            } else if (videos.isNotEmpty() && settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS)) {
                                if (videos.size > 1 && onBatchConvertVideos != null) onBatchConvertVideos(videos)
                                else onConvertVideo(videos.first())
                            }
                        },
                        onBatchCompress = {
                            val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                            val videos = state.selectedItems.filter { it.isVideo }.map { it.uri }
                            viewModel.clearSelection()
                            if (photos.isNotEmpty() && settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                                onBatchCompressPhotos(photos)
                            } else if (videos.isNotEmpty() && settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS)) {
                                if (videos.size > 1 && onBatchConvertVideos != null) onBatchConvertVideos(videos)
                                else onConvertVideo(videos.first())
                            }
                        },
                        onStripExif = {
                            val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                            viewModel.clearSelection()
                            if (photos.isNotEmpty() && settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                                onBatchStripExif(photos)
                            }
                        },
                        onMergeVideos = {
                            val clips = state.selectedItems.filter { it.isVideo || it.isAudio }.map { it.uri }
                            viewModel.clearSelection()
                            if (clips.size >= 2) onMergeVideos(clips)
                        },
                        onCreateSlideshow = {
                            val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                            viewModel.clearSelection()
                            if (photos.isNotEmpty()) onCreateSlideshow(photos)
                        },
                        onCreateCollage = onCreateCollage?.let { collage ->
                            {
                                val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                                viewModel.clearSelection()
                                if (photos.size in 2..10) collage(photos)
                            }
                        },
                        onStitchPhotos = onStitchPhotos?.let { stitch ->
                            {
                                val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                                viewModel.clearSelection()
                                if (photos.size >= 2) stitch(photos)
                            }
                        },
                        onWatermarkPhotos = onWatermarkPhotos?.let { wm ->
                            {
                                val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                                viewModel.clearSelection()
                                if (photos.isNotEmpty()) wm(photos)
                            }
                        },
                        onAiEnhancePhotos = onAiEnhancePhotos?.let { enhance ->
                            {
                                val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                                viewModel.clearSelection()
                                if (photos.isNotEmpty()) enhance(photos)
                            }
                        },
                        onDelete = { showDeleteConfirm = true }
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        val layoutDir = LocalLayoutDirection.current
        val outerTop = innerPadding.calculateTopPadding()
        val outerBottom = innerPadding.calculateBottomPadding()
        val outerStart = innerPadding.calculateStartPadding(layoutDir)
        val outerEnd = innerPadding.calculateEndPadding(layoutDir)
        GalleryPermissionGate(
            onPermissionsGrantedOrUpdated = viewModel::refresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = outerTop, start = outerStart, end = outerEnd)
        ) {
            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = viewModel::refresh,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (state.isTransferring) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    when (state.preferences.galleryViewMode) {
                        GalleryViewMode.FOLDERS -> {
                            FolderMediaTypeFilterBar(
                                selectedTag = state.preferences.folderMediaTypeFilter,
                                groupByMediaType = state.preferences.groupFoldersByMediaType,
                                onSelectTag = viewModel::setFolderMediaTypeFilter,
                                onToggleGroupByType = viewModel::toggleGroupFoldersByMediaType,
                                showHiddenFolders = state.preferences.showHiddenFolders,
                                onToggleShowHidden = {
                                    val targetShow = !state.preferences.showHiddenFolders
                                    if (targetShow) {
                                        guardPrivacyAction(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                                            viewModel.setShowHiddenFolders(true)
                                        }
                                    } else {
                                        viewModel.setShowHiddenFolders(false)
                                    }
                                },
                                collapseSystemAudio = state.preferences.collapseSystemAudioFolders,
                                onToggleCollapseSystemAudio = {
                                    viewModel.setCollapseSystemAudioFolders(!state.preferences.collapseSystemAudioFolders)
                                },
                                collapseNestedTrees = state.preferences.collapseNestedFolderTrees,
                                onToggleCollapseNestedTrees = {
                                    viewModel.setCollapseNestedFolderTrees(!state.preferences.collapseNestedFolderTrees)
                                }
                            )

                            HiddenFoldersAccessBanner(
                                hiddenFoldersEnabled = settings.isHiddenFoldersFeatureEnabled,
                                onAccessMayHaveChanged = viewModel::refresh,
                                onSafTreePicked = viewModel::addNomediaSafTree,
                                onWillLaunchExternalSystemUi = markTransientSystemLaunch
                            )

                            FoldersGridContent(
                                folders = state.visibleFolders,
                                folderGridColumns = state.preferences.folderGridColumns,
                                thumbnailFitMode = state.preferences.thumbnailFitMode,
                                sortOption = state.preferences.sortOption,
                                onPinchColumns = viewModel::setFolderGridColumns,
                                groupByMediaType = state.preferences.groupFoldersByMediaType,
                                selectedFolderIds = state.selectedFolderBucketIds,
                                folderSelectionMode = state.folderSelectionMode,
                                showHiddenEnabled = state.preferences.showHiddenFolders,
                                hiddenLockedByPrivacy = state.preferences.showHiddenFolders &&
                                    settings.requirePrivacyAuth && !privacyUnlocked,
                                onUnlockHidden = {
                                    guardPrivacyAction(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                                        viewModel.refresh()
                                    }
                                },
                                onOpenFolder = { bucketId, folderName ->
                                    val tappedLan = state.visibleFolders.firstOrNull { it.bucketId == bucketId }?.lanMeta
                                    if (state.folderSelectionMode) {
                                        viewModel.toggleFolderSelection(bucketId)
                                    } else if (tappedLan != null && tappedLan.hasSyncError &&
                                        state.visibleFolders.firstOrNull { it.bucketId == bucketId }?.itemCount == 0
                                    ) {
                                        viewModel.refreshLanFolder(tappedLan.registrationFolderId, folderName)
                                    } else if (bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX)) {
                                        guardPrivacyAction(resources.getString(R.string.nav_privacy_unlock_open_folder, folderName)) {
                                            onOpenFolder(bucketId, folderName)
                                        }
                                    } else {
                                        onOpenFolder(bucketId, folderName)
                                    }
                                },
                                onLongPressFolder = { folder -> viewModel.toggleFolderSelection(folder.bucketId) },
                                onOpenManageFolders = { showManageFoldersSheet = true },
                                sectionPartition = state.sectionPartition,
                                collapsedSections = state.collapsedSections,
                                onSelectSectionFilter = viewModel::setSectionFilter,
                                onToggleSectionCollapsed = viewModel::toggleSectionCollapsed,
                                explorerThumbnailImageLoader = explorerThumbnailImageLoader,
                                onLanFolderContextAction = { folder -> lanContextFolder = folder },
                                bottomContentPadding = outerBottom
                            )
                        }

                        GalleryViewMode.ALL_MEDIA -> {
                            AllMediaTimelineContent(
                                items = state.allMediaItems,
                                activeFilter = state.mediaFilter,
                                gridColumns = state.preferences.mediaGridColumns,
                                thumbnailFitMode = state.preferences.thumbnailFitMode,
                                sortOption = state.preferences.sortOption,
                                favoriteUris = state.preferences.favoriteUris,
                                selectedIds = state.selectedIds,
                                selectionMode = state.selectionMode,
                                onSelectFilter = viewModel::setMediaFilter,
                                onCycleColumns = viewModel::cycleMediaGridColumns,
                                onPinchColumns = viewModel::setMediaGridColumns,
                                onItemClick = { item ->
                                    if (state.selectionMode) {
                                        viewModel.toggleSelection(item.id)
                                    } else {
                                        com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.publishSession(
                                            sessionKey = com.danielsapps.suite1337.ui.viewer.MediaViewerViewModel.ALL_MEDIA_SCOPE,
                                            sourceScopeKey = "gallery:all_media",
                                            items = state.allMediaItems,
                                            tappedItemUri = item.uri.toString(),
                                            tappedItemId = item.id,
                                            sortOption = state.preferences.sortOption,
                                            mediaFilter = state.mediaFilter,
                                            searchQuery = state.searchQuery
                                        )
                                        onOpenAllMediaViewer(item.id)
                                    }
                                },
                                onItemLongClick = { item -> viewModel.toggleSelection(item.id) },
                                explorerThumbnailImageLoader = explorerThumbnailImageLoader,
                                bottomContentPadding = outerBottom
                            )
                        }
                    }
                }
            }
        }
    }

    GalleryScreenDialogsAndSheets(
        state = state,
        viewModel = viewModel,
        settings = settings,
        resources = resources,
        privacyUnlocked = privacyUnlocked,
        menuState = menuState,
        onUpdateMenuState = { menuState = it },
        showGroupNameDialog = showGroupNameDialog,
        groupNameInput = groupNameInput,
        onGroupNameInputChange = { groupNameInput = it },
        onDismissGroupNameDialog = { showGroupNameDialog = false },
        showCreateFolderDialog = showCreateFolderDialog,
        newFolderNameInput = newFolderNameInput,
        onNewFolderNameInputChange = { newFolderNameInput = it },
        onOpenCreateFolderDialog = { showCreateFolderDialog = true },
        onDismissCreateFolderDialog = { showCreateFolderDialog = false },
        showManageFoldersSheet = showManageFoldersSheet,
        onOpenManageFolders = { showManageFoldersSheet = true },
        onDismissManageFolders = { showManageFoldersSheet = false },
        showFolderTagSheet = showFolderTagSheet,
        onDismissFolderTagSheet = { showFolderTagSheet = false },
        showFolderRulesSheet = showFolderRulesSheet,
        folderRulesTargets = folderRulesTargets,
        onOpenFolderRules = { targets -> folderRulesTargets = targets; showFolderRulesSheet = true },
        onDismissFolderRules = { showFolderRulesSheet = false },
        activeAlbumAction = activeAlbumAction,
        onDismissAlbumAction = { activeAlbumAction = null },
        showDeleteConfirm = showDeleteConfirm,
        onDismissDeleteConfirm = { showDeleteConfirm = false },
        showDeleteFoldersConfirm = showDeleteFoldersConfirm,
        onDismissDeleteFoldersConfirm = { showDeleteFoldersConfirm = false },
        lanContextFolder = lanContextFolder,
        onUpdateLanContextFolder = { lanContextFolder = it },
        lanEditDraft = lanEditDraft,
        onUpdateLanEditDraft = { lanEditDraft = it },
        uiScope = uiScope,
        mountRegistry = mountRegistry,
        guardPrivacyAction = ::guardPrivacyAction,
        onOpenFolder = onOpenFolder,
        onOpenSearch = onOpenSearch,
        onOpenDocumentsSearch = onOpenDocumentsSearch,
        onOpenInExplorer = onOpenInExplorer,
        onOpenPlaces = onOpenPlaces,
        onOpenRecycleBin = onOpenRecycleBin,
        onOpenHealthScanner = onOpenHealthScanner,
        onOpenAutoTagLibrary = onOpenAutoTagLibrary,
        onOpenSettings = onOpenSettings,
        onOpenGallerySettings = onOpenGallerySettings,
        onOpenLicenses = onOpenLicenses,
        onRevealLanFolderInExplorer = onRevealLanFolderInExplorer,
        onUpdateLanFolderInclusion = onUpdateLanFolderInclusion,
        onLoadLanFolderDraft = onLoadLanFolderDraft
    )
}
