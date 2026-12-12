package com.danielsapps.suite1337.ui.remote.immich

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.PhotoAlbum
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import coil3.ImageLoader
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.remote.immich.ImmichAsset
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.explorer.titleRes
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.ui.transfer.TransfersQueueShortcutBanner

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImmichBrowserScreen(
    viewModel: ImmichBrowserViewModel,
    imageLoader: ImageLoader,
    streamFactory: ImmichMedia3StreamFactory,
    settings: AppSettings = AppSettings(),
    onOpenSettings: () -> Unit,
    onOpenActivityHub: () -> Unit,
    onOpenExportsInExplorer: (() -> Unit)?,
    onOpenInMediaPlayer: ((Uri) -> Unit)?,
    onOpenInEditor: (Uri, ImmichAsset, ImmichEditorTarget) -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showCreateAlbumDialog by remember { mutableStateOf(false) }
    var showAlbumPickerForAdd by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }
    var showAutoUploadDialog by remember { mutableStateOf(false) }

    val uploadPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) viewModel.uploadLocalUris(uris) }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is ImmichBrowserEvent.OpenEditor -> onOpenInEditor(event.uri, event.asset, event.target)
                is ImmichBrowserEvent.ShowMessage -> snackbarHostState.showSnackbar(event.message.asString(context))
            }
        }
    }

    BackHandler(enabled = state.isSelectionMode || state.openedAlbum != null) {
        when {
            state.isSelectionMode -> viewModel.clearSelection()
            state.openedAlbum != null -> viewModel.closeAlbum()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            val openedAlbum = state.openedAlbum
            AppTopBar(
                title = when {
                    state.isSelectionMode -> pluralStringResource(R.plurals.immich_scr_selected_count, state.selectedAssetIds.size, state.selectedAssetIds.size)
                    openedAlbum != null -> openedAlbum.albumName
                    else -> stringResource(R.string.immich_scr_title)
                },
                subtitle = when {
                    openedAlbum != null -> pluralStringResource(R.plurals.immich_scr_items_count, openedAlbum.assetCount, openedAlbum.assetCount)
                    state.canConnect -> stringResource(state.endpointSnapshot.state.labelRes)
                    else -> stringResource(R.string.immich_scr_subtitle_offline)
                },
                onBack = when {
                    state.isSelectionMode -> viewModel::clearSelection
                    openedAlbum != null -> viewModel::closeAlbum
                    else -> onBack
                },
                actions = {
                    if (state.isSelectionMode) {
                        IconButton(onClick = viewModel::selectAllVisible) {
                            Icon(Icons.Rounded.SelectAll, contentDescription = stringResource(R.string.explorer_scr_select_all_cd))
                        }
                        IconButton(onClick = viewModel::clearSelection) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.explorer_scr_clear_selection_cd))
                        }
                    } else {
                        if (state.canConnect) {
                            IconButton(onClick = { uploadPickerLauncher.launch(arrayOf("image/*", "video/*")) }, enabled = !state.isCheckingUploads) {
                                Icon(Icons.Rounded.CloudUpload, contentDescription = stringResource(R.string.immich_scr_upload_cd))
                            }
                            IconButton(onClick = viewModel::refreshAll, enabled = !state.isRefreshing) {
                                Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.immich_scr_refresh_cd))
                            }
                        }
                        if (onOpenExportsInExplorer != null && settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                            IconButton(onClick = onOpenExportsInExplorer) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(R.string.immich_scr_open_downloads_cd))
                            }
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.immich_scr_server_settings_cd))
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding).imePadding()) {
            ImmichConnectionStatusStrip(
                state = state,
                onRetryNow = viewModel::retryConnectionNow,
                onRecheckLocalIp = viewModel::recheckLocalTier1Now,
                onOpenActivityHub = onOpenActivityHub,
                onOpenAutoUploadSettings = { showAutoUploadDialog = true }
            )
            TransfersQueueShortcutBanner()

            if (state.isCheckingUploads || state.stagingEditorAssetId != null) {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(state.stagingMessage?.asString() ?: stringResource(R.string.immich_scr_checking_uploads), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    if (state.stagingProgressPercent in 1..99) LinearProgressIndicator(progress = { state.stagingProgressPercent / 100f }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            if (!state.canConnect) {
                ImmichSetupCard(state.isEnabled, state.isConfigured, onOpenSettings)
                return@Column
            }

            if (state.openedAlbum == null) {
                PrimaryScrollableTabRow(selectedTabIndex = state.selectedTab.ordinal, edgePadding = 12.dp) {
                    ImmichBrowserTab.entries.forEach { tab ->
                        Tab(
                            selected = state.selectedTab == tab,
                            onClick = { viewModel.selectTab(tab) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            text = { Text(stringResource(tab.titleRes), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge) }
                        )
                    }
                }
            }

            state.errorMessage?.let { err ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    FlowRow(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        Text(err.asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f, fill = false))
                        TextButton(onClick = viewModel::retryConnectionNow, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.immich_scr_btn_retry)) }
                    }
                }
            }

            if (state.isSelectionMode) {
                ImmichSelectionActionBar(
                    selectedCount = state.selectedAssetIds.size,
                    onDownload = viewModel::downloadSelectedAssets,
                    onAddToAlbum = { viewModel.loadAlbums(); showAlbumPickerForAdd = true },
                    onFavorite = { viewModel.setSelectedFavorites(true) },
                    onDelete = { showDeleteConfirmDialog = true },
                    onClear = viewModel::clearSelection
                )
            }

            val activeImmichScrollScope = remember(state.openedAlbum?.id, state.selectedTab) {
                val openedAlbumId = state.openedAlbum?.id
                if (openedAlbumId != null) "immich:album:$openedAlbumId"
                else when (state.selectedTab) {
                    ImmichBrowserTab.TIMELINE -> "immich:timeline"
                    ImmichBrowserTab.ALBUMS -> "immich:albums"
                    ImmichBrowserTab.FAVORITES -> "immich:favorites"
                    ImmichBrowserTab.SEARCH -> "immich:search"
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val openedAlbum = state.openedAlbum
                if (openedAlbum != null) {
                    ImmichAssetGrid(
                        assets = state.openedAlbumAssets,
                        selectedIds = state.selectedAssetIds,
                        isSelectionMode = state.isSelectionMode,
                        isLoading = state.isLoading,
                        emptyText = stringResource(R.string.immich_scr_empty_album),
                        imageLoader = imageLoader,
                        onAssetClick = { asset -> if (state.isSelectionMode) viewModel.toggleSelection(asset.id) else viewModel.openAssetPreview(asset) },
                        onAssetLongClick = { asset -> viewModel.toggleSelection(asset.id) },
                        scrollScopeKey = activeImmichScrollScope,
                        fitMode = settings.thumbnailFitMode
                    )
                } else {
                    when (state.selectedTab) {
                        ImmichBrowserTab.TIMELINE -> ImmichTimelineTab(
                            state, imageLoader, viewModel::toggleBucketExpanded,
                            { asset -> if (state.isSelectionMode) viewModel.toggleSelection(asset.id) else viewModel.openAssetPreview(asset) },
                            { asset -> viewModel.toggleSelection(asset.id) },
                            scrollScopeKey = activeImmichScrollScope,
                            fitMode = settings.thumbnailFitMode
                        )
                        ImmichBrowserTab.ALBUMS -> ImmichAlbumsTab(state.albums, state.isLoading, imageLoader, { showCreateAlbumDialog = true }, viewModel::openAlbum)
                        ImmichBrowserTab.FAVORITES -> ImmichAssetGrid(
                            state.favorites, state.selectedAssetIds, state.isSelectionMode, state.isLoading,
                            stringResource(R.string.immich_scr_empty_favorites), imageLoader,
                            { asset -> if (state.isSelectionMode) viewModel.toggleSelection(asset.id) else viewModel.openAssetPreview(asset) },
                            { asset -> viewModel.toggleSelection(asset.id) },
                            scrollScopeKey = activeImmichScrollScope,
                            fitMode = settings.thumbnailFitMode
                        )
                        ImmichBrowserTab.SEARCH -> ImmichSearchTab(
                            state, imageLoader, viewModel::updateSearchFilter, viewModel::executeSearch, viewModel::clearSearchFilters,
                            { asset -> if (state.isSelectionMode) viewModel.toggleSelection(asset.id) else viewModel.openAssetPreview(asset) },
                            { asset -> viewModel.toggleSelection(asset.id) },
                            fitMode = settings.thumbnailFitMode
                        )
                    }
                }
            }
        }
    }

    state.inspectedAsset?.let { asset ->
        val closingScopeKey = remember(state.openedAlbum?.id, state.selectedTab) {
            val openedAlbumId = state.openedAlbum?.id
            if (openedAlbumId != null) "immich:album:$openedAlbumId"
            else when (state.selectedTab) {
                ImmichBrowserTab.TIMELINE -> "immich:timeline"
                ImmichBrowserTab.ALBUMS -> "immich:albums"
                ImmichBrowserTab.FAVORITES -> "immich:favorites"
                ImmichBrowserTab.SEARCH -> "immich:search"
            }
        }
        ImmichAssetDetailDialog(
            asset = asset,
            settings = settings,
            streamConfig = state.inspectedStreamConfig,
            isLoadingStream = state.isLoadingVideoStream,
            isStagingEditor = state.stagingEditorAssetId == asset.id,
            stagingProgressPercent = state.stagingProgressPercent,
            imageLoader = imageLoader,
            streamFactory = streamFactory,
            onToggleFavorite = { viewModel.toggleFavorite(asset) },
            onDownloadOriginal = { viewModel.downloadSingleAsset(asset) },
            onOpenInUniversalPlayer = if (onOpenInMediaPlayer != null && settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER)) {
                { uri ->
                    ViewerReturnScrollCoordinator.Default.onViewerClosing(closingScopeKey, asset.id)
                    viewModel.closeAssetPreview()
                    onOpenInMediaPlayer(uri)
                }
            } else null,
            onEditTarget = { target ->
                ViewerReturnScrollCoordinator.Default.onViewerClosing(closingScopeKey, asset.id)
                viewModel.prepareAssetForEditor(asset, target)
            },
            onDismiss = {
                ViewerReturnScrollCoordinator.Default.onViewerClosing(closingScopeKey, asset.id)
                viewModel.closeAssetPreview()
            }
        )
    }

    if (showCreateAlbumDialog) {
        ImmichCreateAlbumDialog({ name, desc -> showCreateAlbumDialog = false; viewModel.createAlbum(name, desc) }) { showCreateAlbumDialog = false }
    }
    if (showAlbumPickerForAdd) {
        ImmichAlbumPickerDialog(
            state.albums,
            { album -> showAlbumPickerForAdd = false; viewModel.addSelectedToAlbum(album.id) },
            { showAlbumPickerForAdd = false; showCreateAlbumDialog = true },
            { showAlbumPickerForAdd = false }
        )
    }
    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            title = { Text(pluralStringResource(R.plurals.immich_scr_delete_title, state.selectedAssetIds.size, state.selectedAssetIds.size)) },
            text = { Text(stringResource(R.string.immich_scr_delete_body)) },
            confirmButton = {
                Button(onClick = { showDeleteConfirmDialog = false; viewModel.deleteSelectedAssets(permanent = false) }) {
                    Text(stringResource(R.string.immich_scr_btn_move_trash))
                }
            },
            dismissButton = { TextButton(onClick = { showDeleteConfirmDialog = false }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }
    if (showAutoUploadDialog) {
        ImmichAutoUploadDialog(
            state.autoUploadExportsToImmich, state.autoUploadAlbumName,
            { enabled, albumName -> showAutoUploadDialog = false; viewModel.setAutoUploadFinishedExportsToImmich(enabled, albumName) },
            { showAutoUploadDialog = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImmichConnectionStatusStrip(
    state: ImmichBrowserUiState,
    onRetryNow: () -> Unit,
    onRecheckLocalIp: () -> Unit,
    onOpenActivityHub: () -> Unit,
    onOpenAutoUploadSettings: () -> Unit
) {
    val tier = state.endpointSnapshot.state
    val (tierContainer, tierContent, tierIcon) = when (tier) {
        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> Triple(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, Icons.Rounded.Lan)
        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> Triple(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer, Icons.Rounded.CloudDone)
        TwoTierConnectionState.CONNECTING -> Triple(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface, Icons.Rounded.Sync)
        TwoTierConnectionState.UNREACHABLE -> Triple(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, Icons.Rounded.CloudOff)
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = tierContainer,
                    shape = RoundedCornerShape(16.dp),
                    onClick = { if (tier == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && state.hasTier1Configured) onRecheckLocalIp() else onRetryNow() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(tierIcon, contentDescription = null, tint = tierContent, modifier = Modifier.size(16.dp))
                        val stateLabel = stringResource(tier.labelRes)
                        val latencyMs = state.endpointSnapshot.activeLatencyMs
                        Text(
                            text = if (latencyMs != null) stringResource(R.string.immich_scr_conn_latency, stateLabel, latencyMs) else stateLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = tierContent
                        )
                    }
                }
                if (tier == TwoTierConnectionState.UNREACHABLE) {
                    OutlinedButton(onClick = onRetryNow, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text("  " + stringResource(R.string.common_retry_now), style = MaterialTheme.typography.labelMedium)
                    }
                } else if (tier == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && state.hasTier1Configured) {
                    OutlinedButton(onClick = onRecheckLocalIp, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                        Icon(Icons.Rounded.Lan, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text("  " + stringResource(R.string.immich_scr_btn_recheck_wifi), style = MaterialTheme.typography.labelMedium)
                    }
                }
                state.quotaSnapshot?.let { q ->
                    val total = q.totalBytes
                    val used = q.usedBytes
                    val avail = q.effectiveAvailableBytes
                    val quotaLabel = when {
                        total != null && total > 0L && used != null ->
                            stringResource(R.string.immich_scr_quota_ratio, ServiceQuotaMonitor.formatBytes(used), ServiceQuotaMonitor.formatBytes(total))
                        avail != null -> stringResource(R.string.immich_scr_quota_free, ServiceQuotaMonitor.formatBytes(avail))
                        else -> null
                    }
                    if (quotaLabel != null) AssistChip(onClick = onOpenActivityHub, label = { Text(quotaLabel) }, modifier = Modifier.heightIn(min = 48.dp))
                }
                FilterChip(
                    selected = state.autoUploadExportsToImmich,
                    onClick = onOpenAutoUploadSettings,
                    label = { Text(stringResource(if (state.autoUploadExportsToImmich) R.string.immich_scr_auto_upload_on else R.string.immich_scr_auto_upload_off)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                if (state.activeImmichTransferCount > 0) {
                    AssistChip(
                        onClick = onOpenActivityHub,
                        leadingIcon = { Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(pluralStringResource(R.plurals.immich_scr_active_transfers, state.activeImmichTransferCount, state.activeImmichTransferCount)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImmichSetupCard(isEnabled: Boolean, isConfigured: Boolean, onOpenSettings: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().padding(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(if (!isConfigured) R.string.immich_scr_setup_title else R.string.immich_scr_setup_disabled_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(if (!isEnabled || !isConfigured) R.string.immich_scr_setup_body else R.string.immich_scr_setup_disabled_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  " + stringResource(R.string.immich_scr_btn_configure))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImmichSelectionActionBar(
    selectedCount: Int,
    onDownload: () -> Unit,
    onAddToAlbum: () -> Unit,
    onFavorite: () -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        FlowRow(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Text(pluralStringResource(R.plurals.immich_scr_selected_count, selectedCount, selectedCount), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(end = 4.dp))
            OutlinedButton(onClick = onDownload, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("  " + stringResource(R.string.immich_scr_btn_download))
            }
            OutlinedButton(onClick = onAddToAlbum, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.PhotoAlbum, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("  " + stringResource(R.string.immich_scr_btn_add_album))
            }
            OutlinedButton(onClick = onFavorite, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("  " + stringResource(R.string.immich_scr_btn_favorite))
            }
            OutlinedButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("  " + stringResource(R.string.immich_scr_btn_delete))
            }
            TextButton(onClick = onClear, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.common_clear)) }
        }
    }
}
