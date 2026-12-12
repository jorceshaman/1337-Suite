package com.danielsapps.suite1337.ui.gallery

import android.app.Activity
import android.net.Uri
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewComfy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.gallery.FolderLaunchMode
import com.danielsapps.suite1337.core.gallery.FolderRollup
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.resolveAllTagsLabel
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.danielsapps.suite1337.ui.ai.components.AiExecutionTargetSelectorRow
import com.danielsapps.suite1337.ui.ai.components.CloudBatchPreFlightDialog
import com.danielsapps.suite1337.ui.ai.components.CloudQuotaBlockedDialog
import java.util.Locale
import kotlin.math.abs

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
    mountRegistry: com.danielsapps.suite1337.core.explorer.fs.MountRegistry? = null,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showSearch by remember { mutableStateOf(false) }
    var menuState by remember { mutableStateOf(GalleryQuickSettingsMenuState()) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameInput by remember { mutableStateOf("") }
    var showFolderTagSheet by remember { mutableStateOf(false) }
    var activeAlbumAction by remember { mutableStateOf<AlbumTransferAction?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showAiTargetChooser by remember { mutableStateOf(false) }

    val isVirtualParent = FolderRollup.isRollupId(state.bucketId)
    val isVirtualFavorites = state.bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID || isVirtualParent

    val markTransientSystemLaunch = com.danielsapps.suite1337.LocalMarkTransientSystemLaunch.current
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
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.gallery_action_clear_selection)
                            )
                        }
                    },
                    actions = {
                        IconButton(onClick = viewModel::selectAll) {
                            Icon(
                                Icons.Default.SelectAll,
                                contentDescription = stringResource(R.string.gallery_action_select_all)
                            )
                        }
                    }
                )
            } else {
                val countPart = if (isVirtualParent) {
                    pluralStringResource(R.plurals.gallery_folders_count, state.childFolders.size, state.childFolders.size)
                } else {
                    pluralStringResource(R.plurals.gallery_items_count, state.items.size, state.items.size)
                }
                val subfolderPart = if (!isVirtualParent && state.childFolders.isNotEmpty()) {
                    pluralStringResource(R.plurals.gallery_subfolders_count, state.childFolders.size, state.childFolders.size)
                } else {
                    null
                }
                val tagsPart = state.currentFolder?.resolveAllTagsLabel()
                val subtitle = listOfNotNull(countPart, subfolderPart, tagsPart).joinToString(" · ")
                com.danielsapps.suite1337.ui.components.AppTopBar(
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
                            minGridColumns = if (isVirtualParent) {
                                com.danielsapps.suite1337.core.gallery.GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS
                            } else {
                                com.danielsapps.suite1337.core.gallery.GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS
                            },
                            maxGridColumns = if (isVirtualParent) {
                                com.danielsapps.suite1337.core.gallery.GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS
                            } else {
                                com.danielsapps.suite1337.core.gallery.GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS
                            },
                            onChangeGridColumns = { cols ->
                                if (isVirtualParent) viewModel.setFolderGridColumns(cols)
                                else viewModel.setMediaGridColumns(cols)
                            },
                            showHiddenFolders = settings.showHiddenFolders,
                            onSetShowHiddenFolders = if (settings.isHiddenFoldersFeatureEnabled) {
                                { targetShow ->
                                    if (targetShow && settings.requirePrivacyAuth && !privacyUnlocked && onRequestPrivacyUnlock != null) {
                                        onRequestPrivacyUnlock(
                                            resources.getString(R.string.nav_privacy_unlock_hidden_folders)
                                        ) {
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
                            if (videos.size > 1 && onBatchConvertVideos != null) {
                                onBatchConvertVideos(videos)
                            } else {
                                onConvertVideo(videos.first())
                            }
                        }
                    },
                    onBatchCompress = {
                        val photos = state.selectedItems.filter { it.isImage }.map { it.uri }
                        val videos = state.selectedItems.filter { it.isVideo }.map { it.uri }
                        viewModel.clearSelection()
                        if (photos.isNotEmpty() && settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                            onBatchCompressPhotos(photos)
                        } else if (videos.isNotEmpty() && settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS)) {
                            if (videos.size > 1 && onBatchConvertVideos != null) {
                                onBatchConvertVideos(videos)
                            } else {
                                onConvertVideo(videos.first())
                            }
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (showSearch && !state.selectionMode) {
                com.danielsapps.suite1337.ui.components.StableSearchTextField(
                    initialQuery = state.searchQuery,
                    onQueryChanged = viewModel::setSearchQuery,
                    placeholderText = stringResource(R.string.folder_detail_search_placeholder, state.folderName),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
            if (state.isTransferring) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (state.autoTagProgress.isRunning) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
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
                                progress = {
                                    (state.autoTagProgress.processed.toFloat() / state.autoTagProgress.total)
                                        .coerceIn(0f, 1f)
                                },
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

            // Automatic Audiobook Resume Mode or Persistent Music Playlist panel controlled by folder media tags
            val showAudioPanels = settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER)
            if (showAudioPanels && state.launchMode == FolderLaunchMode.AUDIOBOOK_RESUME && state.audioSession.tracks.isNotEmpty()) {
                AudiobookResumePanel(
                    session = state.audioSession,
                    onResumeOrToggle = {
                        if (state.audioSession.isPlaying) {
                            viewModel.toggleAudioPlayPause()
                        } else {
                            viewModel.playOrResumeAudioSession()
                        }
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

            if (isVirtualParent) {
                ChildFolderCardsGrid(
                    children = state.childFolders,
                    folderGridColumns = state.folderGridColumns,
                    thumbnailFitMode = state.thumbnailFitMode,
                    onPinchColumns = viewModel::setFolderGridColumns,
                    onOpenFolder = onOpenFolder,
                    modifier = Modifier.weight(1f)
                )
            } else {
                ChildFolderCardsStrip(
                    children = state.childFolders,
                    thumbnailFitMode = state.thumbnailFitMode,
                    onOpenFolder = onOpenFolder
                )

                // Media Filter Chips (All, Photos, Videos, GIF/Animated, RAW/DNG, Motion Photos, Audio)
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
                            onOpenViewer(state.bucketId, item.id)
                        }
                    },
                    onItemLongClick = { item -> viewModel.toggleSelection(item.id) },
                    modifier = Modifier.weight(1f),
                    scrollScopeKey = "gallery:folder:${state.bucketId}",
                    explorerThumbnailImageLoader = explorerThumbnailImageLoader
                )
            }
        }
    }

    if (menuState.isMoreSettingsSheetOpen) {
        val resolvedDirPath = remember(state.bucketId, state.currentFolder, state.items) {
            when {
                state.bucketId.startsWith(MediaStoreRepository.DISK_BUCKET_PREFIX) ->
                    state.bucketId.removePrefix(MediaStoreRepository.DISK_BUCKET_PREFIX)
                state.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) &&
                    com.danielsapps.suite1337.core.gallery.SafBucketId.decode(state.bucketId) == null ->
                    state.bucketId.removePrefix(MediaStoreRepository.HIDDEN_BUCKET_PREFIX)
                state.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) -> null
                else -> {
                    state.items.firstOrNull {
                        it.uri.scheme == "file" && !it.uri.path.isNullOrBlank()
                    }?.uri?.path?.let { java.io.File(it).parent }
                        ?: state.currentFolder?.relativePath
                            ?.takeIf { it.isNotBlank() }
                            ?.let {
                                java.io.File(
                                    Environment.getExternalStorageDirectory(),
                                    it.trim('/')
                                ).absolutePath
                            }
                }
            }
        }
        GalleryOptionsSheet(
            isFolderDetail = true,
            sortOption = state.sortOption,
            onSelectSortOption = viewModel::setSortOption,
            thumbnailFitMode = state.thumbnailFitMode,
            onSetThumbnailFitMode = viewModel::setThumbnailFitMode,
            gridColumns = state.mediaGridColumns,
            minGridColumns = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS,
            maxGridColumns = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS,
            onChangeGridColumns = viewModel::setMediaGridColumns,
            activeMediaFilter = state.mediaFilter,
            onSelectMediaFilter = viewModel::setMediaFilter,
            showHiddenFolders = settings.showHiddenFolders,
            onSetShowHiddenFolders = if (settings.isHiddenFoldersFeatureEnabled) {
                { targetShow ->
                    if (targetShow && settings.requirePrivacyAuth && !privacyUnlocked && onRequestPrivacyUnlock != null) {
                        onRequestPrivacyUnlock(
                            resources.getString(R.string.nav_privacy_unlock_hidden_folders)
                        ) {
                            viewModel.setShowHiddenFolders(true)
                        }
                    } else {
                        viewModel.setShowHiddenFolders(targetShow)
                    }
                }
            } else null,
            onEnterSelectionMode = viewModel::enterSelectionMode,
            onCreateNewFolder = if (!isVirtualFavorites && !resolvedDirPath.isNullOrBlank()) {
                {
                    newFolderNameInput = ""
                    showCreateFolderDialog = true
                }
            } else null,
            onFindDocumentsAndReceipts = onOpenDocumentsSearch,
            onRevealInFileExplorer = if (onOpenInExplorer != null &&
                settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
                !resolvedDirPath.isNullOrBlank()
            ) {
                { onOpenInExplorer(resolvedDirPath) }
            } else null,
            onAutoTagLibrary = if (!isVirtualFavorites &&
                settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) &&
                (state.isAutoTaggerInstalled || settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER))
            ) {
                {
                    if (state.isAutoTaggerInstalled) {
                        viewModel.enqueueAutoTagFolder()
                    } else {
                        onOpenAutoTaggerModels?.invoke()
                    }
                }
            } else null,
            onSetFolderTags = if (!isVirtualFavorites) {
                { showFolderTagSheet = true }
            } else null,
            isFolderPinned = state.currentFolder?.isPinned == true,
            onTogglePinFolder = if (!isVirtualFavorites) viewModel::togglePinFolder else null,
            isFolderProtected = state.currentFolder?.isProtected == true,
            onToggleProtectFolder = if (!isVirtualFavorites) viewModel::toggleProtectFolder else null,
            hasCustomFolderCover = state.currentFolder?.hasCustomCover == true,
            onResetFolderCover = if (!isVirtualFavorites) viewModel::resetCustomCover else null,
            onOpenAllGallerySettings = onOpenGallerySettings,
            onDismiss = { menuState = menuState.onDismissMoreSettingsSheet() }
        )
    }

    if (showCreateFolderDialog) {
        val parentDir = remember(state.bucketId, state.currentFolder, state.items) {
            when {
                state.bucketId.startsWith(MediaStoreRepository.DISK_BUCKET_PREFIX) ->
                    java.io.File(state.bucketId.removePrefix(MediaStoreRepository.DISK_BUCKET_PREFIX))
                state.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) &&
                    com.danielsapps.suite1337.core.gallery.SafBucketId.decode(state.bucketId) == null ->
                    java.io.File(state.bucketId.removePrefix(MediaStoreRepository.HIDDEN_BUCKET_PREFIX))
                else -> state.currentFolder?.relativePath
                    ?.takeIf { it.isNotBlank() }
                    ?.let { java.io.File(Environment.getExternalStorageDirectory(), it.trim('/')) }
                    ?: Environment.getExternalStorageDirectory()
            }
        }
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text(stringResource(R.string.gallery_create_folder_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.gallery_create_folder_location, parentDir.absolutePath),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newFolderNameInput,
                        onValueChange = { newFolderNameInput = it },
                        label = { Text(stringResource(R.string.folder_picker_new_folder_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newFolderNameInput.isNotBlank() &&
                        !newFolderNameInput.contains('/') &&
                        !newFolderNameInput.contains('\\'),
                    onClick = {
                        val name = newFolderNameInput.trim()
                        showCreateFolderDialog = false
                        val target = java.io.File(parentDir, name)
                        if (runCatching { target.exists() || target.mkdirs() }.getOrDefault(false)) {
                            onOpenInExplorer?.invoke(target.absolutePath)
                        }
                    }
                ) { Text(stringResource(R.string.folder_picker_create_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showFolderTagSheet && !isVirtualFavorites) {
        FolderTagSheet(
            title = stringResource(R.string.folder_tag_sheet_title),
            subtitle = stringResource(R.string.folder_subtitle_named, state.folderName),
            initialTags = state.currentFolder?.effectiveTags ?: emptySet(),
            isManualInitially = state.currentFolder?.isManualTag == true,
            onApplyTags = viewModel::setFolderMediaTags,
            onResetToAuto = { viewModel.setFolderMediaTags(emptySet()) },
            onDismiss = { showFolderTagSheet = false }
        )
    }

    activeAlbumAction?.let { action ->
        UniversalStorageFolderPickerSheet(
            action = action,
            itemCount = state.selectedItems.size,
            mountRegistry = mountRegistry,
            initialShowHidden = settings.showHiddenFolders,
            onSelectDestination = { destination ->
                activeAlbumAction = null
                when (action) {
                    AlbumTransferAction.COPY -> viewModel.copySelectedToDestination(destination)
                    AlbumTransferAction.MOVE -> viewModel.moveSelectedToDestination(destination)
                }
            },
            onDismiss = { activeAlbumAction = null }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = {
                Text(
                    pluralStringResource(
                        if (settings.isRecycleBinActive) {
                            R.plurals.gallery_delete_items_recycle_title
                        } else {
                            R.plurals.gallery_delete_items_permanent_title
                        },
                        state.selectedIds.size,
                        state.selectedIds.size
                    )
                )
            },
            text = {
                Text(
                    if (settings.isRecycleBinActive) {
                        stringResource(
                            R.string.folder_detail_delete_recycle_body,
                            state.folderName,
                            pluralStringResource(
                                R.plurals.common_days_count,
                                settings.recycleBinRetentionDays,
                                settings.recycleBinRetentionDays
                            )
                        )
                    } else {
                        stringResource(R.string.folder_detail_delete_permanent_body, state.folderName)
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.deleteSelected()
                    }
                ) {
                    Text(
                        stringResource(
                            if (settings.isRecycleBinActive) {
                                R.string.common_move_to_recycle_bin
                            } else {
                                R.string.gallery_delete_permanently
                            }
                        ),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showAiTargetChooser) {
        var selected by remember(state.availableAiBatchTargets) {
            mutableStateOf(
                state.availableAiBatchTargets.firstOrNull { it == AiExecutionTarget.SELF_HOSTED_LLM }
                    ?: state.availableAiBatchTargets.firstOrNull()
                    ?: AiExecutionTarget.ON_DEVICE
            )
        }
        AlertDialog(
            onDismissRequest = { showAiTargetChooser = false },
            title = { Text(stringResource(R.string.folder_detail_vision_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.folder_detail_vision_dialog_body, state.folderName),
                        style = MaterialTheme.typography.bodySmall
                    )
                    AiExecutionTargetSelectorRow(
                        availableTargets = state.availableAiBatchTargets,
                        selectedTarget = selected,
                        onSelectTarget = { selected = it }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAiTargetChooser = false
                        viewModel.requestAutoTagWithAiTarget(selected)
                    }
                ) {
                    Text(stringResource(R.string.folder_detail_vision_start))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAiTargetChooser = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    state.pendingCloudBatchPreFlight?.let { preFlight ->
        CloudBatchPreFlightDialog(
            serviceId = preFlight.target.serviceId!!,
            plannedItemsCount = preFlight.plannedCount,
            skippedProtectedCount = preFlight.skippedProtectedCount,
            ledgerSummary = preFlight.ledgerSummary,
            onConfirm = viewModel::confirmCloudBatchPreFlight,
            onDismiss = viewModel::dismissCloudBatchPreFlight
        )
    }

    state.quotaBlockPrompt?.let { q ->
        CloudQuotaBlockedDialog(
            serviceId = q.serviceId,
            reason = q.reason,
            capMetric = q.capMetric,
            usedValue = q.usedValue,
            capValue = q.capValue,
            onUseLocalOrSelfHosted = {
                viewModel.dismissQuotaBlockPrompt()
                val selfHosted = state.availableAiBatchTargets.firstOrNull { it == AiExecutionTarget.SELF_HOSTED_LLM }
                    ?: AiExecutionTarget.ON_DEVICE
                viewModel.requestAutoTagWithAiTarget(selfHosted)
            },
            onOpenQuotaSettings = {
                viewModel.dismissQuotaBlockPrompt()
                onOpenQuotaSettings?.invoke()
            },
            onDismiss = viewModel::dismissQuotaBlockPrompt
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudiobookResumePanel(
    session: FolderAudioSessionState,
    onResumeOrToggle: () -> Unit,
    onSkipBack15: () -> Unit,
    onForward30: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onExpandNowPlaying: (() -> Unit)?
) {
    val activePos = session.positionMs.takeIf { it > 0L } ?: session.savedResumePositionMs
    val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Headphones,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session.currentChapter?.let { ch ->
                            stringResource(R.string.folder_detail_audiobook_header_chapter, ch.title)
                        } ?: stringResource(R.string.folder_launch_audiobook),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = session.currentTrack?.displayName
                            ?: session.savedResumeTrackTitle
                            ?: stringResource(R.string.folder_detail_audiobook_ready),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(
                            R.string.folder_detail_audio_progress_engine,
                            formatAudioDuration(activePos),
                            formatAudioDuration(session.durationMs),
                            stringResource(session.activeEngine.labelRes)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                    )
                }
                if (onExpandNowPlaying != null) {
                    IconButton(onClick = onExpandNowPlaying) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = stringResource(R.string.player_open_chapters_desc)
                        )
                    }
                }
            }

            session.smartRewindNotice?.let { notice ->
                Text(
                    text = notice.asString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilledTonalButton(
                    onClick = onResumeOrToggle,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = if (session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = null
                    )
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(
                        stringResource(
                            if (session.isPlaying) R.string.player_action_pause else R.string.player_action_resume
                        )
                    )
                }
                OutlinedButton(
                    onClick = onSkipBack15,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.player_skip_back_15s))
                }
                OutlinedButton(
                    onClick = onForward30,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Forward30, contentDescription = null)
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.player_skip_forward_30s))
                }
                speeds.forEach { spd ->
                    FilterChip(
                        selected = abs(session.playbackSpeed - spd) < 0.05f,
                        onClick = { onSelectSpeed(spd) },
                        label = { Text(stringResource(R.string.player_speed_chip, spd)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MusicPlaylistPanel(
    session: FolderAudioSessionState,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onReshuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onExpandNowPlaying: (() -> Unit)?
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.folder_detail_playlist_header,
                            session.currentIndex + 1,
                            session.tracks.size,
                            stringResource(session.activeEngine.labelRes)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = session.currentTrack?.displayName
                            ?: stringResource(R.string.folder_detail_playlist_tap_prompt),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatAudioDuration(session.positionMs),
                        style = MaterialTheme.typography.labelSmall
                    )
                    if (onExpandNowPlaying != null) {
                        IconButton(onClick = onExpandNowPlaying) {
                            Icon(
                                Icons.Default.Tune,
                                contentDescription = stringResource(R.string.player_open_effects_desc)
                            )
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(onClick = onPrevious) {
                    Icon(
                        Icons.Default.SkipPrevious,
                        contentDescription = stringResource(R.string.player_action_previous)
                    )
                }
                FilledTonalButton(
                    onClick = onPlayPause,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = if (session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = null
                    )
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(
                        stringResource(
                            if (session.isPlaying) R.string.player_action_pause else R.string.player_action_play
                        )
                    )
                }
                IconButton(onClick = onNext) {
                    Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.player_action_next))
                }
                FilterChip(
                    selected = session.shuffleEnabled,
                    onClick = onToggleShuffle,
                    label = { Text(stringResource(R.string.player_shuffle_off)) },
                    leadingIcon = { Icon(Icons.Default.Shuffle, contentDescription = null) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                if (session.shuffleEnabled) {
                    FilterChip(
                        selected = false,
                        onClick = onReshuffle,
                        label = { Text(stringResource(R.string.player_reshuffle)) },
                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                FilterChip(
                    selected = session.repeatMode != PlaylistEntity.REPEAT_OFF,
                    onClick = onCycleRepeat,
                    label = {
                        Text(
                            stringResource(
                                when (session.repeatMode) {
                                    PlaylistEntity.REPEAT_ONE -> R.string.player_repeat_one
                                    PlaylistEntity.REPEAT_ALL -> R.string.player_repeat_all
                                    else -> R.string.player_repeat_off
                                }
                            )
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (session.repeatMode == PlaylistEntity.REPEAT_ONE) {
                                Icons.Default.RepeatOne
                            } else {
                                Icons.Default.Repeat
                            },
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

private fun formatAudioDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}
