package com.danielsapps.suite1337.ui.remote.jellyfin

import android.graphics.Rect
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.danielsapps.suite1337.LocalPipHostController
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.HybridPlayerSurface
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinLibraryView
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMediaItem
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinPlaybackPlan
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinProtocol
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinStreamMode
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinTrickplayCalculator
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinTrickplaySpec
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinUriCodec
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.data.local.JellyfinPinnedItemEntity
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.remote.dlna.DlnaCastSheet

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun JellyfinBrowserScreen(
    viewModel: JellyfinBrowserViewModel,
    remoteImageLoader: ImageLoader,
    dlnaCastController: DlnaCastSessionController?,
    showCastButton: Boolean,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    onPlayAsBackgroundAudio: ((title: String, subtitle: String, uri: Uri, positionMs: Long, artworkUri: String?) -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsState()
    val playerState by viewModel.hybridPlayer.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val pipHost = LocalPipHostController.current
    val inPipMode = pipHost?.isInPipMode?.collectAsStateWithLifecycle()?.value == true

    LaunchedEffect(viewModel) {
        viewModel.events.collect { ev ->
            when (ev) {
                is JellyfinUiEvent.ShowMessage ->
                    snackbarHostState.showSnackbar(ev.message.asString(context))
            }
        }
    }

    // Intercept back inside Series/Season/Collection drill-downs and active video overlay
    BackHandler(
        enabled = state.activeItem != null || state.drillSeries != null || state.drillCollection != null
    ) {
        viewModel.navigateBackInHierarchy()
    }

    // Wire PiP callbacks while an active Jellyfin video is playing
    var playerBoundsRect by remember { mutableStateOf<Rect?>(null) }
    DisposableEffect(pipHost, state.activeItem != null) {
        if (state.activeItem != null && pipHost != null) {
            pipHost.attachTransportCallbacks(
                togglePlayPause = viewModel::togglePlayPause,
                seekDeltaMs = viewModel::seekDeltaMs
            )
        }
        onDispose {
            pipHost?.attachTransportCallbacks(null, null)
            pipHost?.updatePlaybackState(isPlaying = false, isVideoScreenVisible = false, rectHint = null)
        }
    }
    LaunchedEffect(state.activeItem != null, playerState.isPlaying, playerState.videoWidth, playerState.videoHeight, playerBoundsRect) {
        pipHost?.updatePlaybackState(
            isPlaying = state.activeItem != null && playerState.isPlaying,
            width = playerState.videoWidth,
            height = playerState.videoHeight,
            isVideoScreenVisible = state.activeItem != null,
            rectHint = playerBoundsRect
        )
    }

    val activeItem = state.activeItem
    if (activeItem != null) {
        JellyfinPlayerOverlay(
            item = activeItem,
            plan = state.activePlan,
            player = viewModel.hybridPlayer,
            playerPositionMs = playerState.positionMs,
            playerDurationMs = playerState.durationMs.takeIf { it > 0L } ?: activeItem.durationMs,
            isPlaying = playerState.isPlaying,
            isBuffering = playerState.isBuffering,
            playerError = playerState.errorMessage,
            isPinned = state.pinnedItems.any { it.itemId == activeItem.id },
            remoteImageLoader = remoteImageLoader,
            inPipMode = inPipMode,
            showCastButton = showCastButton && dlnaCastController != null,
            onBoundsChanged = { rect -> playerBoundsRect = rect },
            onClose = viewModel::closePlayer,
            onTogglePlayPause = viewModel::togglePlayPause,
            onSeekTo = viewModel::seekTo,
            onSeekDelta = viewModel::seekDeltaMs,
            onEnterPip = { pipHost?.requestEnterPip(playerState.videoWidth, playerState.videoHeight) },
            onPlayAsBackgroundAudio = onPlayAsBackgroundAudio?.let { handoff ->
                {
                    val released = viewModel.releaseForBackgroundAudioHandoff()
                    if (released != null) {
                        val art = JellyfinUriCodec.buildItemImageUri(
                            itemId = activeItem.posterItemId,
                            imageType = "Primary",
                            maxWidth = 360,
                            tag = activeItem.posterImageTag
                        )
                        handoff(activeItem.name, activeItem.displaySubtitle, released.first, released.second, art)
                    }
                }
            },
            onOpenCast = { viewModel.setCastSheetVisible(true) },
            onOpenQuality = { viewModel.setQualitySheetVisible(true) },
            onOpenTracks = { viewModel.setTracksSheetVisible(true) },
            onPinOffline = { viewModel.pinOffline(activeItem) },
            onUnpinOffline = { viewModel.unpinOffline(activeItem.id, activeItem.name) },
            onDownloadGallery = { viewModel.downloadToGallery(activeItem) },
            onTogglePlayed = { viewModel.togglePlayed(activeItem) }
        )

        if (state.showQualitySheet) {
            JellyfinQualitySheet(
                presets = viewModel.qualityPresets,
                selected = state.selectedQualityOverride,
                onSelect = viewModel::selectQuality,
                onDismiss = { viewModel.setQualitySheetVisible(false) }
            )
        }
        if (state.showTracksSheet) {
            JellyfinTracksSheet(
                plan = state.activePlan,
                fallbackItem = activeItem,
                selectedAudioIndex = state.selectedAudioIndex,
                selectedSubtitleIndex = state.selectedSubtitleIndex,
                onSelectAudio = viewModel::selectAudioStream,
                onSelectSubtitle = viewModel::selectSubtitleStream,
                onDismiss = { viewModel.setTracksSheetVisible(false) }
            )
        }
        if (state.showCastSheet && dlnaCastController != null) {
            DlnaCastSheet(
                controller = dlnaCastController,
                mediaSpecProvider = viewModel::buildCastSpecForActive,
                onDismiss = { viewModel.setCastSheetVisible(false) },
                onCastStartedPauseLocal = {
                    if (viewModel.hybridPlayer.state.value.isPlaying) {
                        viewModel.hybridPlayer.togglePlayPause()
                    }
                }
            )
        }
        return
    }

    val tierSubtitle = when (state.connectionSnapshot.state) {
        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ->
            state.connectionSnapshot.statusMessage ?: stringResource(R.string.jellyfin_scr_subtitle_offline)
        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED ->
            state.connectionSnapshot.statusMessage ?: stringResource(R.string.jellyfin_scr_subtitle_offline)
        else -> stringResource(R.string.jellyfin_scr_subtitle_offline)
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.jellyfin_scr_title),
                subtitle = tierSubtitle,
                onBack = {
                    if (!viewModel.navigateBackInHierarchy()) onBack()
                },
                actions = {
                    if (state.pendingSyncCount > 0) {
                        IconButton(onClick = viewModel::flushPendingSync) {
                            Icon(
                                Icons.Rounded.Sync,
                                contentDescription = stringResource(R.string.jellyfin_scr_sync_cd)
                            )
                        }
                    }
                    IconButton(onClick = { viewModel.refreshAll(silent = false) }) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.jellyfin_scr_refresh_cd)
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.jellyfin_scr_settings_cd)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (state.pendingSyncCount > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.flushPendingSync() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.jellyfin_scr_pending_sync_banner, state.pendingSyncCount),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            if (!state.isConfigured && state.activeTab != JellyfinTab.DOWNLOADS) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Rounded.LiveTv,
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.jellyfin_scr_setup_title),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.jellyfin_scr_setup_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onOpenSettings,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.jellyfin_scr_btn_configure))
                    }
                    if (state.pinnedItems.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { viewModel.selectTab(JellyfinTab.DOWNLOADS) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(text = stringResource(R.string.jellyfin_scr_tab_downloads))
                        }
                    }
                }
                return@Column
            }

            // Tab Strip (Flow/scrollable FilterChips — zero bottom nav bar, 200% font-safe)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val tabs = listOf(
                    JellyfinTab.HOME to R.string.jellyfin_scr_tab_home,
                    JellyfinTab.MOVIES to R.string.jellyfin_scr_tab_movies,
                    JellyfinTab.SERIES to R.string.jellyfin_scr_tab_series,
                    JellyfinTab.COLLECTIONS to R.string.jellyfin_scr_tab_collections,
                    JellyfinTab.LIVE_TV to R.string.jellyfin_scr_tab_live_tv,
                    JellyfinTab.DOWNLOADS to R.string.jellyfin_scr_tab_downloads,
                    JellyfinTab.SEARCH to R.string.jellyfin_scr_tab_search
                )
                tabs.forEach { (tab, labelRes) ->
                    FilterChip(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        label = { Text(text = stringResource(labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            if (state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            state.errorMessage?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = err.asString(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            when (state.activeTab) {
                JellyfinTab.HOME -> JellyfinHomeTab(
                    views = state.views,
                    continueWatching = state.continueWatching,
                    nextUp = state.nextUp,
                    pinnedIds = state.pinnedItems.map { it.itemId }.toSet(),
                    remoteImageLoader = remoteImageLoader,
                    onOpenView = viewModel::openView,
                    onOpenItem = viewModel::openItem
                )
                JellyfinTab.MOVIES -> JellyfinPosterGrid(
                    items = state.movies,
                    emptyTextRes = R.string.jellyfin_scr_empty_movies,
                    pinnedIds = state.pinnedItems.map { it.itemId }.toSet(),
                    remoteImageLoader = remoteImageLoader,
                    onOpenItem = viewModel::openItem
                )
                JellyfinTab.SERIES -> {
                    val drillSeries = state.drillSeries
                    if (drillSeries != null) {
                        JellyfinSeriesDetailPane(
                            series = drillSeries,
                            seasons = state.drillSeasons,
                            selectedSeason = state.drillSelectedSeason,
                            episodes = state.drillEpisodes,
                            pinnedIds = state.pinnedItems.map { it.itemId }.toSet(),
                            remoteImageLoader = remoteImageLoader,
                            onBackToSeries = { viewModel.navigateBackInHierarchy() },
                            onSelectSeason = { viewModel.openSeason(drillSeries, it) },
                            onPlayEpisode = viewModel::playItem
                        )
                    } else {
                        JellyfinPosterGrid(
                            items = state.series,
                            emptyTextRes = R.string.jellyfin_scr_empty_series,
                            pinnedIds = state.pinnedItems.map { it.itemId }.toSet(),
                            remoteImageLoader = remoteImageLoader,
                            onOpenItem = viewModel::openItem
                        )
                    }
                }
                JellyfinTab.COLLECTIONS -> {
                    val drillCol = state.drillCollection
                    if (drillCol != null) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { viewModel.navigateBackInHierarchy() }) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = stringResource(R.string.jellyfin_scr_back_cd)
                                    )
                                }
                                Text(
                                    text = drillCol.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            JellyfinPosterGrid(
                                items = state.drillCollectionItems,
                                emptyTextRes = R.string.jellyfin_scr_empty_collections,
                                pinnedIds = state.pinnedItems.map { it.itemId }.toSet(),
                                remoteImageLoader = remoteImageLoader,
                                onOpenItem = viewModel::openItem
                            )
                        }
                    } else {
                        JellyfinPosterGrid(
                            items = state.collections,
                            emptyTextRes = R.string.jellyfin_scr_empty_collections,
                            pinnedIds = state.pinnedItems.map { it.itemId }.toSet(),
                            remoteImageLoader = remoteImageLoader,
                            onOpenItem = viewModel::openItem
                        )
                    }
                }
                JellyfinTab.LIVE_TV -> JellyfinLiveTvList(
                    channels = state.liveTvChannels,
                    remoteImageLoader = remoteImageLoader,
                    onPlayChannel = viewModel::playItem
                )
                JellyfinTab.DOWNLOADS -> JellyfinDownloadsTab(
                    pinned = state.pinnedItems,
                    usedBytes = state.cacheStats.usedBytes,
                    capBytes = state.cacheStats.capBytes,
                    remoteImageLoader = remoteImageLoader,
                    onPlayPinned = viewModel::playPinned,
                    onUnpin = { viewModel.unpinOffline(it.itemId, it.title) },
                    onClearAll = viewModel::clearOfflineCache
                )
                JellyfinTab.SEARCH -> JellyfinSearchTab(
                    query = state.searchQuery,
                    results = state.searchResults,
                    pinnedIds = state.pinnedItems.map { it.itemId }.toSet(),
                    remoteImageLoader = remoteImageLoader,
                    onQueryChange = viewModel::updateSearchQuery,
                    onExecuteSearch = viewModel::executeSearch,
                    onOpenItem = viewModel::openItem
                )
            }
        }
    }
}

@Composable
private fun JellyfinHomeTab(
    views: List<JellyfinLibraryView>,
    continueWatching: List<JellyfinMediaItem>,
    nextUp: List<JellyfinMediaItem>,
    pinnedIds: Set<String>,
    remoteImageLoader: ImageLoader,
    onOpenView: (JellyfinLibraryView) -> Unit,
    onOpenItem: (JellyfinMediaItem) -> Unit
) {
    if (views.isEmpty() && continueWatching.isEmpty() && nextUp.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.jellyfin_scr_empty_home),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        if (continueWatching.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.jellyfin_scr_section_continue),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(continueWatching, key = { it.id }) { item ->
                        JellyfinPosterCard(
                            item = item,
                            isPinned = item.id in pinnedIds,
                            remoteImageLoader = remoteImageLoader,
                            modifier = Modifier.width(142.dp),
                            onClick = { onOpenItem(item) }
                        )
                    }
                }
            }
        }
        if (nextUp.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.jellyfin_scr_section_next_up),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(nextUp, key = { it.id }) { item ->
                        JellyfinPosterCard(
                            item = item,
                            isPinned = item.id in pinnedIds,
                            remoteImageLoader = remoteImageLoader,
                            modifier = Modifier.width(142.dp),
                            onClick = { onOpenItem(item) }
                        )
                    }
                }
            }
        }
        if (views.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.jellyfin_scr_section_views),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(views, key = { it.id }) { view ->
                        Surface(
                            tonalElevation = 2.dp,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .width(168.dp)
                                .heightIn(min = 64.dp)
                                .clickable { onOpenView(view) }
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    text = view.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = view.collectionType.ifBlank { view.name },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JellyfinPosterGrid(
    items: List<JellyfinMediaItem>,
    emptyTextRes: Int,
    pinnedIds: Set<String>,
    remoteImageLoader: ImageLoader,
    onOpenItem: (JellyfinMediaItem) -> Unit
) {
    if (items.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(emptyTextRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 132.dp),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(items, key = { it.id }) { item ->
            JellyfinPosterCard(
                item = item,
                isPinned = item.id in pinnedIds,
                remoteImageLoader = remoteImageLoader,
                onClick = { onOpenItem(item) }
            )
        }
    }
}

@Composable
private fun JellyfinPosterCard(
    item: JellyfinMediaItem,
    isPinned: Boolean,
    remoteImageLoader: ImageLoader,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val posterUri = remember(item.posterItemId, item.posterImageTag) {
        JellyfinUriCodec.buildItemImageUri(
            itemId = item.posterItemId,
            imageType = "Primary",
            maxWidth = 360,
            tag = item.posterImageTag
        )
    }
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.67f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            AsyncImage(
                model = posterUri,
                imageLoader = remoteImageLoader,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (isPinned) {
                Icon(
                    imageVector = Icons.Rounded.OfflinePin,
                    contentDescription = stringResource(R.string.jellyfin_scr_badge_offline_pin),
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .padding(3.dp)
                        .size(16.dp)
                )
            }
            if (item.isPlayed) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.jellyfin_scr_badge_played),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .size(20.dp)
                )
            }
            if (item.progressFraction > 0.01f && !item.isPlayed) {
                LinearProgressIndicator(
                    progress = { item.progressFraction },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(4.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = item.displaySubtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun JellyfinSeriesDetailPane(
    series: JellyfinMediaItem,
    seasons: List<JellyfinMediaItem>,
    selectedSeason: JellyfinMediaItem?,
    episodes: List<JellyfinMediaItem>,
    pinnedIds: Set<String>,
    remoteImageLoader: ImageLoader,
    onBackToSeries: () -> Unit,
    onSelectSeason: (JellyfinMediaItem) -> Unit,
    onPlayEpisode: (JellyfinMediaItem) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackToSeries) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.jellyfin_scr_back_cd)
                )
            }
            Text(
                text = series.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        if (seasons.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                seasons.forEach { season ->
                    val label = season.seasonNumber?.let {
                        stringResource(R.string.jellyfin_scr_season_label, it)
                    } ?: season.name
                    FilterChip(
                        selected = selectedSeason?.id == season.id,
                        onClick = { onSelectSeason(season) },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(episodes, key = { it.id }) { ep ->
                val thumbUri = remember(ep.id, ep.primaryImageTag) {
                    JellyfinUriCodec.buildItemImageUri(
                        itemId = ep.id,
                        imageType = "Primary",
                        maxWidth = 320,
                        tag = ep.primaryImageTag
                    )
                }
                Surface(
                    tonalElevation = 1.dp,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPlayEpisode(ep) }
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AsyncImage(
                            model = thumbUri,
                            imageLoader = remoteImageLoader,
                            contentDescription = ep.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(104.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val title = if (ep.seasonNumber != null && ep.episodeNumber != null) {
                                stringResource(R.string.jellyfin_scr_episode_label, ep.seasonNumber, ep.episodeNumber, ep.name)
                            } else ep.name
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (ep.overview.isNotBlank()) {
                                Text(
                                    text = ep.overview,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (ep.id in pinnedIds) {
                            Icon(Icons.Rounded.OfflinePin, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JellyfinLiveTvList(
    channels: List<JellyfinMediaItem>,
    remoteImageLoader: ImageLoader,
    onPlayChannel: (JellyfinMediaItem) -> Unit
) {
    if (channels.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.jellyfin_scr_empty_live_tv),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(channels, key = { it.id }) { ch ->
            val logoUri = remember(ch.id, ch.primaryImageTag) {
                JellyfinUriCodec.buildItemImageUri(ch.id, "Primary", 192, ch.primaryImageTag)
            }
            Surface(
                tonalElevation = 1.dp,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable { onPlayChannel(ch) }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AsyncImage(
                        model = logoUri,
                        imageLoader = remoteImageLoader,
                        contentDescription = ch.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (!ch.channelNumber.isNullOrBlank()) {
                                Text(
                                    text = stringResource(R.string.jellyfin_scr_channel_label, ch.channelNumber),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Text(
                                text = stringResource(R.string.jellyfin_scr_badge_live),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = ch.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!ch.currentProgramTitle.isNullOrBlank()) {
                            Text(
                                text = ch.currentProgramTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                }
            }
        }
    }
}

@Composable
private fun JellyfinDownloadsTab(
    pinned: List<JellyfinPinnedItemEntity>,
    usedBytes: Long,
    capBytes: Long,
    remoteImageLoader: ImageLoader,
    onPlayPinned: (JellyfinPinnedItemEntity) -> Unit,
    onUnpin: (JellyfinPinnedItemEntity) -> Unit,
    onClearAll: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            shape = MaterialTheme.shapes.medium
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(
                        R.string.jellyfin_scr_cache_usage,
                        ServiceQuotaMonitor.formatBytes(usedBytes),
                        ServiceQuotaMonitor.formatBytes(capBytes)
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                LinearProgressIndicator(
                    progress = { if (capBytes > 0L) (usedBytes.toFloat() / capBytes.toFloat()).coerceIn(0f, 1f) else 0f },
                    modifier = Modifier.fillMaxWidth()
                )
                if (pinned.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onClearAll,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(text = stringResource(R.string.jellyfin_scr_btn_clear_cache))
                    }
                }
            }
        }
        if (pinned.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.jellyfin_scr_empty_downloads),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(pinned, key = { it.itemId }) { row ->
                    val artUri = remember(row.itemId, row.imageTag) {
                        JellyfinUriCodec.buildItemImageUri(row.itemId, "Primary", 192, row.imageTag)
                    }
                    Surface(
                        tonalElevation = 1.dp,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPlayPinned(row) }
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            AsyncImage(
                                model = artUri,
                                imageLoader = remoteImageLoader,
                                contentDescription = row.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = row.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = ServiceQuotaMonitor.formatBytes(row.sizeBytes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onUnpin(row) }) {
                                Icon(
                                    Icons.Rounded.Delete,
                                    contentDescription = stringResource(R.string.jellyfin_scr_action_unpin)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JellyfinSearchTab(
    query: String,
    results: List<JellyfinMediaItem>,
    pinnedIds: Set<String>,
    remoteImageLoader: ImageLoader,
    onQueryChange: (String) -> Unit,
    onExecuteSearch: () -> Unit,
    onOpenItem: (JellyfinMediaItem) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                label = { Text(stringResource(R.string.jellyfin_scr_search_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onExecuteSearch() }),
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = onExecuteSearch,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(text = stringResource(R.string.jellyfin_scr_search_btn))
            }
        }
        JellyfinPosterGrid(
            items = results,
            emptyTextRes = R.string.jellyfin_scr_empty_search,
            pinnedIds = pinnedIds,
            remoteImageLoader = remoteImageLoader,
            onOpenItem = onOpenItem
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JellyfinPlayerOverlay(
    item: JellyfinMediaItem,
    plan: JellyfinPlaybackPlan?,
    player: com.danielsapps.suite1337.core.player.HybridMediaPlayer,
    playerPositionMs: Long,
    playerDurationMs: Long,
    isPlaying: Boolean,
    isBuffering: Boolean,
    playerError: String?,
    isPinned: Boolean,
    remoteImageLoader: ImageLoader,
    inPipMode: Boolean,
    showCastButton: Boolean,
    onBoundsChanged: (Rect) -> Unit,
    onClose: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekDelta: (Long) -> Unit,
    onEnterPip: () -> Unit,
    onPlayAsBackgroundAudio: (() -> Unit)?,
    onOpenCast: () -> Unit,
    onOpenQuality: () -> Unit,
    onOpenTracks: () -> Unit,
    onPinOffline: () -> Unit,
    onUnpinOffline: () -> Unit,
    onDownloadGallery: () -> Unit,
    onTogglePlayed: () -> Unit
) {
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubMs by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onGloballyPositioned { coords ->
                val b = coords.boundsInWindow()
                onBoundsChanged(Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
            }
    ) {
        HybridPlayerSurface(
            player = player,
            modifier = Modifier.fillMaxSize(),
            showEngineBadge = false
        )

        if (isBuffering) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        if (!inPipMode) {
            // Top Bar
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.jellyfin_scr_action_close_player),
                        tint = Color.White
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val modeLabel = when (plan?.mode) {
                        JellyfinStreamMode.DIRECT_PLAY -> stringResource(R.string.jellyfin_scr_badge_direct_play)
                        JellyfinStreamMode.HLS_TRANSCODE -> stringResource(
                            R.string.jellyfin_scr_badge_hls_transcode,
                            plan.maxResolutionHeight,
                            (plan.maxBitrateBps / 1_000_000L).toInt().coerceAtLeast(1)
                        )
                        null -> if (isPinned) stringResource(R.string.jellyfin_scr_badge_offline_pin) else item.displaySubtitle
                    }
                    Text(
                        text = modeLabel,
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (showCastButton) {
                    IconButton(onClick = onOpenCast) {
                        Icon(
                            Icons.Rounded.Cast,
                            contentDescription = stringResource(R.string.viewer_cast_dlna_cd),
                            tint = Color.White
                        )
                    }
                }
                IconButton(onClick = onEnterPip) {
                    Icon(
                        Icons.Rounded.PictureInPictureAlt,
                        contentDescription = stringResource(R.string.pip_action_play),
                        tint = Color.White
                    )
                }
            }

            // Bottom controls + Trickplay scrub preview
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (playerError != null) {
                    Text(
                        text = playerError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                // Trickplay scrub sprite sheet preview (strictly loaded via remoteImageLoader)
                if (isScrubbing && item.trickplaySpec != null) {
                    JellyfinTrickplayPreview(
                        itemId = item.id,
                        mediaSourceId = plan?.mediaSourceId,
                        spec = item.trickplaySpec,
                        positionMs = scrubMs.toLong(),
                        remoteImageLoader = remoteImageLoader,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }

                if (!item.isLiveTvChannel && playerDurationMs > 0L) {
                    val shownMs = if (isScrubbing) scrubMs else playerPositionMs.toFloat().coerceIn(0f, playerDurationMs.toFloat())
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        SuiteSlider(
                            value = shownMs,
                            onValueChange = {
                                isScrubbing = true
                                scrubMs = it
                            },
                            valueRange = 0f..playerDurationMs.toFloat().coerceAtLeast(1f),
                            onValueChangeFinished = {
                                isScrubbing = false
                                onSeekTo(scrubMs.toLong())
                            }
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(formatTime(shownMs.toLong()), color = Color.White, style = MaterialTheme.typography.labelSmall)
                            Text(formatTime(playerDurationMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!item.isLiveTvChannel) {
                        IconButton(onClick = { onSeekDelta(-10_000L) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.Replay10, contentDescription = stringResource(R.string.pip_action_rewind_10s_cd), tint = Color.White)
                        }
                    }
                    IconButton(onClick = onTogglePlayPause, modifier = Modifier.size(56.dp)) {
                        Icon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(if (isPlaying) R.string.pip_action_pause else R.string.pip_action_play),
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                    if (!item.isLiveTvChannel) {
                        IconButton(onClick = { onSeekDelta(10_000L) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.Forward10, contentDescription = stringResource(R.string.pip_action_forward_10s_cd), tint = Color.White)
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (onPlayAsBackgroundAudio != null) {
                        OutlinedButton(
                            onClick = onPlayAsBackgroundAudio,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Headphones, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.viewer_play_background_audio_btn), color = Color.White)
                        }
                    }
                    OutlinedButton(onClick = onOpenQuality, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.HighQuality, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.jellyfin_scr_action_quality), color = Color.White)
                    }
                    OutlinedButton(onClick = onOpenTracks, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Subtitles, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.jellyfin_scr_action_tracks), color = Color.White)
                    }
                    if (!item.isLiveTvChannel) {
                        OutlinedButton(
                            onClick = if (isPinned) onUnpinOffline else onPinOffline,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                if (isPinned) Icons.Rounded.OfflinePin else Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = Color.White
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (isPinned) R.string.jellyfin_scr_action_unpin
                                    else R.string.jellyfin_scr_action_pin_offline
                                ),
                                color = Color.White
                            )
                        }
                        OutlinedButton(onClick = onDownloadGallery, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.jellyfin_scr_action_save_gallery), color = Color.White)
                        }
                        OutlinedButton(onClick = onTogglePlayed, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (item.isPlayed) R.string.jellyfin_scr_action_mark_unplayed
                                    else R.string.jellyfin_scr_action_mark_played
                                ),
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JellyfinTrickplayPreview(
    itemId: String,
    mediaSourceId: String?,
    spec: JellyfinTrickplaySpec,
    positionMs: Long,
    remoteImageLoader: ImageLoader,
    modifier: Modifier = Modifier
) {
    val crop = remember(spec, positionMs) { JellyfinTrickplayCalculator.resolveTile(spec, positionMs) } ?: return
    val sheetUri = remember(itemId, spec.width, crop.sheetIndex, mediaSourceId) {
        JellyfinUriCodec.buildTrickplaySheetUri(itemId, spec.width, crop.sheetIndex, mediaSourceId)
    }
    val context = LocalContext.current
    var sheetBitmap by remember(sheetUri) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(sheetUri) {
        val req = ImageRequest.Builder(context).data(sheetUri).build()
        val result = runCatching { remoteImageLoader.execute(req) }.getOrNull()
        sheetBitmap = (result as? SuccessResult)?.image?.toBitmap()?.asImageBitmap()
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color.Black.copy(alpha = 0.85f),
        modifier = modifier
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(6.dp)) {
            val bmp = sheetBitmap
            if (bmp != null) {
                Canvas(
                    modifier = Modifier
                        .width(160.dp)
                        .height(90.dp)
                        .clip(RoundedCornerShape(6.dp))
                ) {
                    val safeSrcW = crop.tileWidth.coerceAtMost((bmp.width - crop.srcX).coerceAtLeast(1))
                    val safeSrcH = crop.tileHeight.coerceAtMost((bmp.height - crop.srcY).coerceAtLeast(1))
                    drawImage(
                        image = bmp,
                        srcOffset = IntOffset(crop.srcX.coerceIn(0, bmp.width - 1), crop.srcY.coerceIn(0, bmp.height - 1)),
                        srcSize = IntSize(safeSrcW, safeSrcH),
                        dstSize = IntSize(size.width.toInt(), size.height.toInt())
                    )
                }
            }
            Text(
                text = stringResource(R.string.jellyfin_scr_trickplay_time, formatTime(positionMs)),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JellyfinQualitySheet(
    presets: List<JellyfinQualityPreset>,
    selected: JellyfinQualityPreset?,
    onSelect: (JellyfinQualityPreset?) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSuiteModalBottomSheetState()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.jellyfin_scr_quality_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            TextButton(
                onClick = { onSelect(null) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.jellyfin_scr_quality_auto_direct),
                    fontWeight = if (selected == null) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.weight(1f)
                )
                if (selected == null) Icon(Icons.Rounded.CheckCircle, contentDescription = null)
            }
            presets.forEach { preset ->
                val isSel = selected == preset
                TextButton(
                    onClick = { onSelect(preset) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.jellyfin_scr_quality_transcode_option, preset.height, preset.bitrateMbps),
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    if (isSel) Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JellyfinTracksSheet(
    plan: JellyfinPlaybackPlan?,
    fallbackItem: JellyfinMediaItem,
    selectedAudioIndex: Int?,
    selectedSubtitleIndex: Int?,
    onSelectAudio: (Int) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onDismiss: () -> Unit
) {
    val audioStreams = plan?.audioStreams ?: fallbackItem.mediaSources.firstOrNull()?.audioStreams.orEmpty()
    val subStreams = plan?.subtitleStreams ?: fallbackItem.mediaSources.firstOrNull()?.subtitleStreams.orEmpty()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSuiteModalBottomSheetState()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.jellyfin_scr_tracks_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (audioStreams.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.jellyfin_scr_audio_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                audioStreams.forEach { stream ->
                    val label = stream.displayTitle.ifBlank {
                        listOfNotNull(stream.language.ifBlank { null }, stream.codec.ifBlank { null }).joinToString(" • ")
                    }.ifBlank { JellyfinProtocol.CLIENT_NAME }
                    val isSel = selectedAudioIndex == stream.index || (selectedAudioIndex == null && stream.isDefault)
                    TextButton(
                        onClick = { onSelectAudio(stream.index) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text(label, modifier = Modifier.weight(1f), fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                        if (isSel) Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                    }
                }
            }
            HorizontalDivider()
            Text(
                text = stringResource(R.string.jellyfin_scr_subs_heading),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            TextButton(
                onClick = { onSelectSubtitle(null) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.jellyfin_scr_subs_off),
                    modifier = Modifier.weight(1f),
                    fontWeight = if (selectedSubtitleIndex == null) FontWeight.Bold else FontWeight.Normal
                )
                if (selectedSubtitleIndex == null) Icon(Icons.Rounded.CheckCircle, contentDescription = null)
            }
            subStreams.forEach { stream ->
                val baseLabel = stream.displayTitle.ifBlank {
                    stream.language.ifBlank { stream.codec.uppercase() }
                }
                val label = if (stream.isExternal) {
                    stringResource(R.string.jellyfin_scr_sub_external_tag, baseLabel, stream.subtitleExtension.uppercase())
                } else baseLabel
                val isSel = selectedSubtitleIndex == stream.index
                TextButton(
                    onClick = { onSelectSubtitle(stream.index) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(label, modifier = Modifier.weight(1f), fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal)
                    if (isSel) Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun formatTime(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
