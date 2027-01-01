package com.danielsapps.suite1337.ui.gallery

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.FolderLaunchMode
import com.danielsapps.suite1337.core.gallery.FolderRollup
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.resolveAllTagsLabel
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StableSearchTextField

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderDetailScreen(
    viewModel: FolderDetailViewModel,
    settings: AppSettings = AppSettings(),
    onOpenViewer: (bucketId: String, initialItemId: String) -> Unit,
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
    onOpenNowPlaying: (() -> Unit)? = null,
    onOpenAutoTaggerModels: (() -> Unit)? = null,
    onOpenInExplorer: ((String) -> Unit)? = null,
    onOpenDocumentsSearch: (() -> Unit)? = null,
    onOpenQuotaSettings: (() -> Unit)? = null,
    onOpenFolder: (bucketId: String, folderName: String) -> Unit = { _, _ -> },
    onOpenFoldersRoot: (() -> Unit)? = null,
    privacyUnlocked: Boolean = true,
    onRequestPrivacyUnlock: ((reason: String, onGranted: () -> Unit) -> Unit)? = null,
    onOpenGallerySettings: (() -> Unit)? = null,
    mountRegistry: MountRegistry? = null,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showSearch by remember { mutableStateOf(false) }
    var menuState by remember { mutableStateOf(GalleryQuickSettingsMenuState()) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameInput by remember { mutableStateOf("") }
    var showFolderTagSheet by remember { mutableStateOf(false) }
    var activeAlbumAction by remember { mutableStateOf<AlbumTransferAction?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showAiTargetChooser by remember { mutableStateOf(false) }
    var contextSubfolder by remember { mutableStateOf<com.danielsapps.suite1337.core.gallery.GalleryFolder?>(null) }

    val isVirtualParent = FolderRollup.isRollupId(state.bucketId)
    val isVirtualFavorites = state.bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID || isVirtualParent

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

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    Scaffold(
        topBar = {
            if (state.selectionMode) {
                TopAppBar(
                    title = {
                        Text(pluralStringResource(R.plurals.gallery_selected_count, state.selectedIds.size, state.selectedIds.size))
                    },
                    navigationIcon = {
                        IconButton(onClick = viewModel::clearSelection) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.gallery_action_clear_selection))
                        }
                    },
                    actions = {
                        IconButton(onClick = viewModel::selectAll) {
                            Icon(Icons.Default.SelectAll, contentDescription = stringResource(R.string.gallery_action_select_all))
                        }
                    }
                )
            } else {
                val countPart = if (isVirtualParent || (state.items.isEmpty() && state.childFolders.isNotEmpty())) {
                    pluralStringResource(R.plurals.gallery_folders_count, state.childFolders.size, state.childFolders.size)
                } else {
                    pluralStringResource(R.plurals.gallery_items_count, state.items.size, state.items.size)
                }
                val subfolderPart = if (!isVirtualParent && state.items.isNotEmpty() && state.childFolders.isNotEmpty()) {
                    pluralStringResource(R.plurals.gallery_subfolders_count, state.childFolders.size, state.childFolders.size)
                } else null
                val subtitle = listOfNotNull(countPart, subfolderPart, state.currentFolder?.resolveAllTagsLabel()).joinToString(" · ")
                AppTopBar(
                    title = state.folderName,
                    subtitle = subtitle,
                    onBack = onBack,
                    actions = {
                        IconButton(
                            onClick = {
                                if (showSearch) {
                                    showSearch = false
                                    viewModel.setSearchQuery("")
                                } else {
                                    showSearch = true
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = if (showSearch) Icons.Default.Close else Icons.Default.Search,
                                contentDescription = stringResource(R.string.folder_detail_search_desc)
                            )
                        }
                        GalleryQuickSettingsMenuBox(
                            menuState = menuState,
                            onToggleDropdown = { menuState = menuState.onTopBarSettingsButtonClicked() },
                            onDismissDropdown = { menuState = menuState.onDismissQuickDropdown() },
                            onOpenMoreSettings = { menuState = menuState.onOpenMoreSettingsClicked() },
                            sortOption = state.sortOption,
                            onSelectSortOption = viewModel::setSortOption,
                            thumbnailFitMode = state.thumbnailFitMode,
                            onSetThumbnailFitMode = viewModel::setThumbnailFitMode,
                            gridColumns = if (isVirtualParent) state.folderGridColumns else state.mediaGridColumns,
                            minGridColumns = if (isVirtualParent) GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS else GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS,
                            maxGridColumns = if (isVirtualParent) GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS else GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS,
                            onChangeGridColumns = { cols ->
                                if (isVirtualParent) viewModel.setFolderGridColumns(cols)
                                else viewModel.setMediaGridColumns(cols)
                            },
                            showHiddenFolders = settings.showHiddenFolders,
                            onSetShowHiddenFolders = if (settings.isHiddenFoldersFeatureEnabled) {
                                { targetShow ->
                                    if (targetShow && settings.requirePrivacyAuth && !privacyUnlocked && onRequestPrivacyUnlock != null) {
                                        onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                                            viewModel.setShowHiddenFolders(true)
                                        }
                                    } else {
                                        viewModel.setShowHiddenFolders(targetShow)
                                    }
                                }
                            } else null,
                            showQuickMediaFilter = !isVirtualParent,
                            activeMediaFilter = state.mediaFilter,
                            onSelectMediaFilter = viewModel::setMediaFilter
                        )
                    }
                )
            }
        },
        bottomBar = {
            if (state.selectionMode) {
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
                    onToggleFavorite = viewModel::toggleFavoriteSelected,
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
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        val layoutDir = LocalLayoutDirection.current
        val outerTop = innerPadding.calculateTopPadding()
        val outerBottom = innerPadding.calculateBottomPadding()
        val outerStart = innerPadding.calculateStartPadding(layoutDir)
        val outerEnd = innerPadding.calculateEndPadding(layoutDir)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = outerTop, start = outerStart, end = outerEnd)
        ) {
            if (showSearch && !state.selectionMode) {
                StableSearchTextField(
                    initialQuery = state.searchQuery,
                    onQueryChanged = viewModel::setSearchQuery,
                    placeholderText = stringResource(R.string.folder_detail_search_placeholder, state.folderName),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
            if (state.isTransferring) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.autoTagProgress.isRunning) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(
                                R.string.folder_detail_auto_tag_progress,
                                state.autoTagProgress.processed,
                                state.autoTagProgress.total.coerceAtLeast(1)
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        if (state.autoTagProgress.total > 0) {
                            LinearProgressIndicator(
                                progress = { (state.autoTagProgress.processed.toFloat() / state.autoTagProgress.total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        if (state.autoTagProgress.detail.isNotBlank()) {
                            Text(
                                text = state.autoTagProgress.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            val showAudioPanels = settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER)
            if (showAudioPanels && state.launchMode == FolderLaunchMode.AUDIOBOOK_RESUME && state.audioSession.tracks.isNotEmpty()) {
                AudiobookResumePanel(
                    session = state.audioSession,
                    onResumeOrToggle = {
                        if (state.audioSession.isPlaying) viewModel.toggleAudioPlayPause()
                        else viewModel.playOrResumeAudioSession()
                    },
                    onSkipBack15 = viewModel::skipBackAudiobook,
                    onForward30 = viewModel::skipForwardAudiobook,
                    onSelectSpeed = viewModel::setAudioPlaybackSpeed,
                    onExpandNowPlaying = onOpenNowPlaying
                )
            } else if (showAudioPanels && state.launchMode == FolderLaunchMode.MUSIC_PLAYLIST && state.audioSession.tracks.isNotEmpty()) {
                MusicPlaylistPanel(
                    session = state.audioSession,
                    onPlayPause = viewModel::toggleAudioPlayPause,
                    onPrevious = viewModel::skipPreviousTrack,
                    onNext = viewModel::skipNextTrack,
                    onToggleShuffle = viewModel::toggleShuffle,
                    onReshuffle = viewModel::reshuffle,
                    onCycleRepeat = viewModel::cycleRepeatMode,
                    onExpandNowPlaying = onOpenNowPlaying
                )
            }

            FolderBreadcrumbBar(
                crumbs = state.breadcrumbs,
                onOpenRoot = { (onOpenFoldersRoot ?: onBack).invoke() },
                onOpenFolder = onOpenFolder
            )

            val useTopGridTiles = state.folderDetailSubfolderLayout ==
                com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout.TOP_GRID_TILES
            if (isVirtualParent || (!useTopGridTiles && state.items.isEmpty() && state.childFolders.isNotEmpty())) {
                ChildFolderCardsGrid(
                    children = state.childFolders,
                    folderGridColumns = state.folderGridColumns,
                    thumbnailFitMode = state.thumbnailFitMode,
                    sortOption = state.sortOption,
                    onPinchColumns = viewModel::setFolderGridColumns,
                    onOpenFolder = onOpenFolder,
                    onLongPressFolder = { contextSubfolder = it },
                    scrollScopeKey = "gallery:folder:${state.bucketId}",
                    explorerThumbnailImageLoader = explorerThumbnailImageLoader,
                    bottomContentPadding = outerBottom,
                    modifier = Modifier.weight(1f)
                )
            } else {
                if (!useTopGridTiles) {
                    ChildFolderCardsStrip(
                        children = state.childFolders,
                        thumbnailFitMode = state.thumbnailFitMode,
                        onOpenFolder = onOpenFolder,
                        onLongPressFolder = { contextSubfolder = it },
                        explorerThumbnailImageLoader = explorerThumbnailImageLoader
                    )
                }

                if (state.items.isNotEmpty() || state.mediaFilter != GalleryMediaFilter.ALL) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GalleryMediaFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = state.mediaFilter == filter,
                                onClick = { viewModel.setMediaFilter(filter) },
                                label = { Text(stringResource(filter.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }

                MediaThumbnailGrid(
                    items = state.items,
                    gridColumns = state.mediaGridColumns,
                    selectedIds = state.selectedIds,
                    selectionMode = state.selectionMode,
                    groupedByDay = false,
                    sortOption = state.sortOption,
                    favoriteUris = state.favoriteUris,
                    thumbnailFitMode = state.thumbnailFitMode,
                    emptyMessage = stringResource(R.string.folder_detail_empty),
                    onPinchColumns = viewModel::setMediaGridColumns,
                    onItemClick = { item ->
                        if (state.selectionMode) {
                            viewModel.toggleSelection(item.id)
                        } else if (showAudioPanels && item.isAudio && state.launchMode != FolderLaunchMode.STANDARD) {
                            viewModel.playAudioTrack(item)
                        } else {
                            if (!state.bucketId.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX)) {
                                com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.publishSession(
                                    sessionKey = state.bucketId,
                                    sourceScopeKey = "gallery:folder:${state.bucketId}",
                                    items = state.items,
                                    tappedItemUri = item.uri.toString(),
                                    tappedItemId = item.id,
                                    sortOption = state.sortOption,
                                    mediaFilter = state.mediaFilter,
                                    searchQuery = state.searchQuery
                                )
                            }
                            onOpenViewer(state.bucketId, item.id)
                        }
                    },
                    onItemLongClick = { item -> viewModel.toggleSelection(item.id) },
                    modifier = Modifier.weight(1f),
                    scrollScopeKey = "gallery:folder:${state.bucketId}",
                    explorerThumbnailImageLoader = explorerThumbnailImageLoader,
                    bottomContentPadding = outerBottom,
                    leadingSubfolders = if (useTopGridTiles) state.childFolders else emptyList(),
                    onSubfolderClick = { folder -> onOpenFolder(folder.bucketId, folder.displayName) },
                    onSubfolderLongClick = { folder -> contextSubfolder = folder }
                )
            }
        }
    }

    FolderDetailDialogsAndSheets(
        state = state,
        viewModel = viewModel,
        settings = settings,
        resources = resources,
        isVirtualFavorites = isVirtualFavorites,
        privacyUnlocked = privacyUnlocked,
        onRequestPrivacyUnlock = onRequestPrivacyUnlock,
        menuState = menuState,
        onUpdateMenuState = { menuState = it },
        showCreateFolderDialog = showCreateFolderDialog,
        newFolderNameInput = newFolderNameInput,
        onNewFolderNameInputChange = { newFolderNameInput = it },
        onOpenCreateFolderDialog = { showCreateFolderDialog = true },
        onDismissCreateFolderDialog = { showCreateFolderDialog = false },
        showFolderTagSheet = showFolderTagSheet,
        onOpenFolderTagSheet = { showFolderTagSheet = true },
        onDismissFolderTagSheet = { showFolderTagSheet = false },
        activeAlbumAction = activeAlbumAction,
        onDismissAlbumAction = { activeAlbumAction = null },
        showDeleteConfirm = showDeleteConfirm,
        onDismissDeleteConfirm = { showDeleteConfirm = false },
        showAiTargetChooser = showAiTargetChooser,
        onDismissAiTargetChooser = { showAiTargetChooser = false },
        onOpenAutoTaggerModels = onOpenAutoTaggerModels,
        onOpenInExplorer = onOpenInExplorer,
        onOpenDocumentsSearch = onOpenDocumentsSearch,
        onOpenQuotaSettings = onOpenQuotaSettings,
        onOpenGallerySettings = onOpenGallerySettings,
        mountRegistry = mountRegistry,
        contextSubfolder = contextSubfolder,
        onDismissContextSubfolder = { contextSubfolder = null },
        onOpenSubfolder = onOpenFolder
    )
}
