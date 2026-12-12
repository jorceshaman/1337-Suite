package com.danielsapps.suite1337.ui.remote.navidrome

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.library.MusicCatalogAggregator
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeAlbum
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeProtocol
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSong
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.data.local.NavidromePinnedTrackEntity
import com.danielsapps.suite1337.data.local.NavidromePlaylistEntity
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusChip
import com.danielsapps.suite1337.ui.settings.labelRes

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NavidromeBrowserScreen(
    viewModel: NavidromeBrowserViewModel,
    remoteImageLoader: ImageLoader,
    onOpenSettings: () -> Unit,
    onOpenMusicSurface: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var renameTargetPlaylist by remember { mutableStateOf<NavidromePlaylistEntity?>(null) }
    var deleteTargetPlaylist by remember { mutableStateOf<NavidromePlaylistEntity?>(null) }
    var confirmClearCache by remember { mutableStateOf(false) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.consumeStatusMessage()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.navidrome_screen_title),
                subtitle = stringResource(state.endpointSnapshot.state.labelRes),
                onBack = onBack,
                actions = {
                    if (state.isSyncing || state.isBusy) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier
                                .padding(horizontal = 12.dp)
                                .size(20.dp)
                        )
                    } else {
                        IconButton(onClick = viewModel::refreshActiveTab) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = stringResource(R.string.navidrome_refresh_cd)
                            )
                        }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.navidrome_btn_open_settings)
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
            if (!state.isConfigured) {
                NavidromeNotConfiguredCard(onOpenSettings = onOpenSettings)
                return@Column
            }

            if (state.lockoutState.isTripped) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.navidrome_auth_paused_title,
                                state.lockoutState.errorCode ?: 40
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.navidrome_auth_paused_body),
                            style = MaterialTheme.typography.bodySmall
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = viewModel::manualRetryAuth,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.navidrome_btn_update_creds_retry))
                            }
                            OutlinedButton(
                                onClick = onOpenSettings,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.navidrome_btn_open_settings))
                            }
                        }
                    }
                }
            }

            // Status / Sync / Queue / Cache Header
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val stateLabel = stringResource(state.endpointSnapshot.state.labelRes)
                    val latency = state.endpointSnapshot.activeLatencyMs
                    StatusChip(
                        label = {
                            Text(
                                if (latency != null) {
                                    stringResource(R.string.servers_state_with_latency, stateLabel, latency)
                                } else stateLabel
                            )
                        }
                    )
                    Button(
                        onClick = viewModel::syncFullCatalog,
                        enabled = !state.isSyncing && !state.lockoutState.isTripped,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.navidrome_btn_sync_library),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenMusicSurface,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.LibraryMusic, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.navidrome_btn_open_surface),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    if (state.pendingQueueCount > 0) {
                        OutlinedButton(
                            onClick = viewModel::flushPendingSync,
                            enabled = !state.lockoutState.isTripped,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.navidrome_btn_flush_pending, state.pendingQueueCount))
                        }
                    }
                    OutlinedButton(
                        onClick = viewModel::saveActiveQueueToServer,
                        enabled = !state.lockoutState.isTripped,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.navidrome_btn_save_queue))
                    }
                    OutlinedButton(
                        onClick = viewModel::restoreQueueFromServer,
                        enabled = !state.lockoutState.isTripped,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.navidrome_btn_restore_queue))
                    }
                }
            }

            PrimaryScrollableTabRow(
                selectedTabIndex = NavidromeTab.entries.indexOf(state.activeTab),
                edgePadding = 12.dp
            ) {
                NavidromeTab.entries.forEach { tab ->
                    Tab(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        text = { Text(stringResource(tab.labelRes)) }
                    )
                }
            }

            when (state.activeTab) {
                NavidromeTab.LIBRARY -> {
                    NavidromeLibraryTab(
                        state = state,
                        remoteImageLoader = remoteImageLoader,
                        onSearchQueryChange = viewModel::updateSearchQuery,
                        onSubmitSearch = viewModel::submitSearch,
                        onClearSearch = viewModel::clearSearch,
                        onSelectListType = viewModel::selectAlbumListType,
                        onSelectGenre = viewModel::selectGenre,
                        onOpenAlbum = viewModel::openAlbum,
                        onCloseAlbum = viewModel::closeAlbum,
                        onPlaySongs = viewModel::playSongs,
                        onAddToQueue = viewModel::addSongsToQueue,
                        onStartInstantMix = viewModel::startInstantMix,
                        onToggleStar = viewModel::toggleStarSong,
                        onSetRating = viewModel::setSongRating,
                        onPinOffline = viewModel::pinSongsOffline,
                        onDownloadSuite = viewModel::downloadSongsToMusicSuite,
                        onAddSongToPlaylist = viewModel::addSongToPlaylist
                    )
                }

                NavidromeTab.PLAYLISTS -> {
                    NavidromePlaylistsTab(
                        state = state,
                        onCreatePlaylist = { showCreatePlaylistDialog = true },
                        onOpenPlaylist = viewModel::openPlaylist,
                        onClosePlaylist = viewModel::closePlaylist,
                        onRenamePlaylist = { renameTargetPlaylist = it },
                        onDeletePlaylist = { deleteTargetPlaylist = it },
                        onPlaySongs = viewModel::playSongs,
                        onRemoveTrackAt = viewModel::removeTrackFromSelectedPlaylist,
                        onPinOffline = viewModel::pinSongsOffline,
                        onDownloadSuite = viewModel::downloadSongsToMusicSuite
                    )
                }

                NavidromeTab.RADIO -> {
                    NavidromeRadioTab(
                        stations = state.radioStations,
                        onPlayStation = viewModel::playRadioStation
                    )
                }

                NavidromeTab.PINNED -> {
                    NavidromePinnedTab(
                        pinned = state.pinnedTracks,
                        usedBytes = state.cacheStats.usedBytes,
                        capBytes = state.cacheStats.capBytes,
                        onPlayLocal = viewModel::playPinnedTrack,
                        onUnpin = viewModel::unpinTrack,
                        onRequestClearCache = { confirmClearCache = true }
                    )
                }
            }
        }
    }

    if (showCreatePlaylistDialog) {
        PlaylistNameDialog(
            title = stringResource(R.string.navidrome_dlg_new_playlist_title),
            initialName = "",
            onDismiss = { showCreatePlaylistDialog = false },
            onConfirm = { name ->
                showCreatePlaylistDialog = false
                viewModel.createPlaylist(name)
            }
        )
    }

    renameTargetPlaylist?.let { target ->
        PlaylistNameDialog(
            title = stringResource(R.string.navidrome_dlg_rename_playlist_title),
            initialName = target.name,
            onDismiss = { renameTargetPlaylist = null },
            onConfirm = { name ->
                renameTargetPlaylist = null
                viewModel.renamePlaylist(target, name)
            }
        )
    }

    deleteTargetPlaylist?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTargetPlaylist = null },
            title = { Text(stringResource(R.string.navidrome_dlg_delete_playlist_title)) },
            text = { Text(stringResource(R.string.navidrome_dlg_delete_playlist_body, target.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteTargetPlaylist = null
                        viewModel.deletePlaylist(target)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.navidrome_btn_delete_playlist))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteTargetPlaylist = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (confirmClearCache) {
        AlertDialog(
            onDismissRequest = { confirmClearCache = false },
            title = { Text(stringResource(R.string.navidrome_dlg_clear_cache_title)) },
            text = { Text(stringResource(R.string.navidrome_dlg_clear_cache_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearCache = false
                        viewModel.clearPinnedCache()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.navidrome_btn_clear_cache))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClearCache = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun NavidromeNotConfiguredCard(onOpenSettings: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.navidrome_not_configured_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.navidrome_not_configured_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.navidrome_btn_open_settings))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NavidromeLibraryTab(
    state: NavidromeBrowserUiState,
    remoteImageLoader: ImageLoader,
    onSearchQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onClearSearch: () -> Unit,
    onSelectListType: (NavidromeAlbumListType) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onOpenAlbum: (NavidromeAlbum) -> Unit,
    onCloseAlbum: () -> Unit,
    onPlaySongs: (String, String, List<NavidromeSong>, Int) -> Unit,
    onAddToQueue: (List<NavidromeSong>, String) -> Unit,
    onStartInstantMix: (NavidromeSong) -> Unit,
    onToggleStar: (NavidromeSong) -> Unit,
    onSetRating: (NavidromeSong, Int) -> Unit,
    onPinOffline: (List<NavidromeSong>) -> Unit,
    onDownloadSuite: (List<NavidromeSong>) -> Unit,
    onAddSongToPlaylist: (NavidromePlaylistEntity, String) -> Unit
) {
    val pinnedIds = remember(state.pinnedTracks) { state.pinnedTracks.mapTo(HashSet()) { it.songId } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text(stringResource(R.string.navidrome_search_hint)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = onClearSearch) {
                            Icon(
                                imageVector = Icons.Rounded.Clear,
                                contentDescription = stringResource(R.string.navidrome_search_clear_cd)
                            )
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
                modifier = Modifier.fillMaxWidth()
            )
        }

        val activeAlbum = state.selectedAlbum
        if (activeAlbum != null) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            NavidromeAlbumArtThumb(
                                coverArtId = activeAlbum.coverArtId,
                                remoteImageLoader = remoteImageLoader
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activeAlbum.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stringResource(
                                        R.string.navidrome_album_meta,
                                        activeAlbum.artist,
                                        state.selectedAlbumSongs.size.takeIf { it > 0 } ?: activeAlbum.songCount
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = onCloseAlbum) {
                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.navidrome_btn_close))
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = { onPlaySongs("nd_album:${activeAlbum.id}", activeAlbum.name, state.selectedAlbumSongs, 0) },
                                enabled = state.selectedAlbumSongs.isNotEmpty(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                Text(stringResource(R.string.navidrome_btn_play_all))
                            }
                            OutlinedButton(
                                onClick = { onPinOffline(state.selectedAlbumSongs) },
                                enabled = state.selectedAlbumSongs.isNotEmpty(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.OfflinePin, contentDescription = null)
                                Text(
                                    text = stringResource(R.string.navidrome_btn_pin_offline),
                                    modifier = Modifier.padding(start = 4.dp)
                                )
                            }
                            OutlinedButton(
                                onClick = { onDownloadSuite(state.selectedAlbumSongs) },
                                enabled = state.selectedAlbumSongs.isNotEmpty(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null)
                                Text(
                                    text = stringResource(R.string.navidrome_btn_download_suite),
                                    modifier = Modifier.padding(start = 4.dp)
                                )
                            }
                            if (state.selectedAlbumSongs.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = { onStartInstantMix(state.selectedAlbumSongs.first()) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null)
                                    Text(
                                        text = stringResource(R.string.navidrome_btn_instant_mix),
                                        modifier = Modifier.padding(start = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            itemsIndexed(state.selectedAlbumSongs, key = { _, s -> "alb_s_${s.id}" }) { idx, song ->
                NavidromeSongRow(
                    song = song,
                    isPinned = song.id in pinnedIds,
                    playlists = state.playlists,
                    onPlay = { onPlaySongs("nd_album:${activeAlbum.id}", activeAlbum.name, state.selectedAlbumSongs, idx) },
                    onAddToQueue = { onAddToQueue(listOf(song), song.title) },
                    onInstantMix = { onStartInstantMix(song) },
                    onToggleStar = { onToggleStar(song) },
                    onSetRating = { onSetRating(song, it) },
                    onPinOffline = { onPinOffline(listOf(song)) },
                    onDownloadSuite = { onDownloadSuite(listOf(song)) },
                    onAddToPlaylist = { pl -> onAddSongToPlaylist(pl, song.id) }
                )
            }
            return@LazyColumn
        }

        val search = state.searchResult
        if (search != null) {
            if (search.artists.isEmpty() && search.albums.isEmpty() && search.songs.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.navidrome_empty_search),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (search.albums.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.navidrome_section_albums),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                items(search.albums, key = { "sr_alb_${it.id}" }) { album ->
                    NavidromeAlbumRow(album = album, remoteImageLoader = remoteImageLoader, onClick = { onOpenAlbum(album) })
                }
            }
            if (search.songs.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.navidrome_section_songs),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                itemsIndexed(search.songs, key = { _, s -> "sr_s_${s.id}" }) { idx, song ->
                    NavidromeSongRow(
                        song = song,
                        isPinned = song.id in pinnedIds,
                        playlists = state.playlists,
                        onPlay = { onPlaySongs("nd_search", state.searchQuery, search.songs, idx) },
                        onAddToQueue = { onAddToQueue(listOf(song), song.title) },
                        onInstantMix = { onStartInstantMix(song) },
                        onToggleStar = { onToggleStar(song) },
                        onSetRating = { onSetRating(song, it) },
                        onPinOffline = { onPinOffline(listOf(song)) },
                        onDownloadSuite = { onDownloadSuite(listOf(song)) },
                        onAddToPlaylist = { pl -> onAddSongToPlaylist(pl, song.id) }
                    )
                }
            }
            return@LazyColumn
        }

        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                NavidromeAlbumListType.entries.forEach { mode ->
                    FilterChip(
                        selected = state.selectedGenre == null && state.albumListType == mode,
                        onClick = { onSelectListType(mode) },
                        label = { Text(stringResource(mode.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        if (state.genres.isNotEmpty()) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = state.selectedGenre == null,
                        onClick = { onSelectGenre(null) },
                        label = { Text(stringResource(R.string.navidrome_all_genres)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    state.genres.take(12).forEach { g ->
                        FilterChip(
                            selected = state.selectedGenre == g.name,
                            onClick = { onSelectGenre(g.name) },
                            label = { Text(g.name) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }
        }

        if (state.albums.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.navidrome_empty_library),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        } else {
            items(state.albums, key = { "alb_${it.id}" }) { album ->
                NavidromeAlbumRow(
                    album = album,
                    remoteImageLoader = remoteImageLoader,
                    onClick = { onOpenAlbum(album) }
                )
            }
        }
    }
}

@Composable
private fun NavidromeAlbumArtThumb(
    coverArtId: String?,
    remoteImageLoader: ImageLoader,
    modifier: Modifier = Modifier.size(56.dp)
) {
    if (!coverArtId.isNullOrBlank()) {
        val coverUri = remember(coverArtId) {
            Uri.parse(NavidromeUriCodec.buildCoverUri(NavidromeProtocol.DEFAULT_SERVER_ID, coverArtId))
        }
        AsyncImage(
            model = coverUri,
            imageLoader = remoteImageLoader,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(RoundedCornerShape(8.dp))
        )
    } else {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = modifier
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Album,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

@Composable
private fun NavidromeAlbumRow(
    album: NavidromeAlbum,
    remoteImageLoader: ImageLoader,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            NavidromeAlbumArtThumb(coverArtId = album.coverArtId, remoteImageLoader = remoteImageLoader)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = album.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.navidrome_album_meta, album.artist, album.songCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun NavidromeSongRow(
    song: NavidromeSong,
    isPinned: Boolean,
    playlists: List<NavidromePlaylistEntity>,
    onPlay: () -> Unit,
    onAddToQueue: () -> Unit,
    onInstantMix: () -> Unit,
    onToggleStar: () -> Unit,
    onSetRating: (Int) -> Unit,
    onPinOffline: () -> Unit,
    onDownloadSuite: () -> Unit,
    onAddToPlaylist: (NavidromePlaylistEntity) -> Unit,
    onRemoveFromPlaylist: (() -> Unit)? = null
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .heightIn(min = 52.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val meta = stringResource(
                R.string.navidrome_track_meta,
                song.artist.ifBlank { song.album },
                MusicCatalogAggregator.formatDurationMs(song.durationSec.coerceAtLeast(0) * 1000L)
            )
            Text(
                text = if (isPinned) "$meta • ${stringResource(R.string.navidrome_badge_pinned)}" else meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onToggleStar) {
            Icon(
                imageVector = if (song.isStarred) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = stringResource(R.string.navidrome_star_cd),
                tint = if (song.isStarred) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.gallery_action_more_options)
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.navidrome_btn_add_queue)) },
                    onClick = { menuOpen = false; onAddToQueue() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.navidrome_btn_instant_mix)) },
                    onClick = { menuOpen = false; onInstantMix() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.navidrome_btn_pin_offline)) },
                    onClick = { menuOpen = false; onPinOffline() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.navidrome_btn_download_suite)) },
                    onClick = { menuOpen = false; onDownloadSuite() }
                )
                (1..5).forEach { stars ->
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(
                                imageVector = if (song.userRating >= stars) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                contentDescription = null
                            )
                        },
                        text = { Text(stringResource(R.string.navidrome_rate_cd, stars)) },
                        onClick = { menuOpen = false; onSetRating(stars) }
                    )
                }
                playlists.filter { !it.isReadOnlySmartPlaylist }.take(6).forEach { pl ->
                    DropdownMenuItem(
                        text = { Text("+ ${pl.name}") },
                        onClick = { menuOpen = false; onAddToPlaylist(pl) }
                    )
                }
                if (onRemoveFromPlaylist != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.navidrome_remove_from_playlist_cd)) },
                        onClick = { menuOpen = false; onRemoveFromPlaylist() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NavidromePlaylistsTab(
    state: NavidromeBrowserUiState,
    onCreatePlaylist: () -> Unit,
    onOpenPlaylist: (NavidromePlaylistEntity) -> Unit,
    onClosePlaylist: () -> Unit,
    onRenamePlaylist: (NavidromePlaylistEntity) -> Unit,
    onDeletePlaylist: (NavidromePlaylistEntity) -> Unit,
    onPlaySongs: (String, String, List<NavidromeSong>, Int) -> Unit,
    onRemoveTrackAt: (Int) -> Unit,
    onPinOffline: (List<NavidromeSong>) -> Unit,
    onDownloadSuite: (List<NavidromeSong>) -> Unit
) {
    val active = state.selectedPlaylist
    val pinnedIds = remember(state.pinnedTracks) { state.pinnedTracks.mapTo(HashSet()) { it.songId } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (active == null) {
            item {
                Button(
                    onClick = onCreatePlaylist,
                    enabled = !state.lockoutState.isTripped,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.PlaylistAdd, contentDescription = null)
                    Text(
                        text = stringResource(R.string.navidrome_btn_create_playlist),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
            if (state.playlists.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.navidrome_empty_playlists),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(state.playlists, key = { it.remotePlaylistId }) { pl ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenPlaylist(pl) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pl.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = stringResource(
                                        R.string.navidrome_playlist_meta,
                                        pl.songCount,
                                        MusicCatalogAggregator.formatDurationMs(pl.durationSec * 1000L)
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (pl.isReadOnlySmartPlaylist) {
                                    Text(
                                        text = stringResource(R.string.navidrome_badge_readonly_smart),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            }
                            if (!pl.isReadOnlySmartPlaylist) {
                                Row {
                                    IconButton(onClick = { onRenamePlaylist(pl) }) {
                                        Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.navidrome_btn_rename_playlist))
                                    }
                                    IconButton(onClick = { onDeletePlaylist(pl) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.navidrome_btn_delete_playlist))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = active.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                if (active.isReadOnlySmartPlaylist) {
                                    Text(
                                        text = stringResource(R.string.navidrome_badge_readonly_smart),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            }
                            IconButton(onClick = onClosePlaylist) {
                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.navidrome_btn_close))
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Button(
                                onClick = {
                                    onPlaySongs(
                                        "nd_pl:${active.remotePlaylistId}",
                                        active.name,
                                        state.selectedPlaylistSongs,
                                        0
                                    )
                                },
                                enabled = state.selectedPlaylistSongs.isNotEmpty(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.navidrome_btn_play_all))
                            }
                            OutlinedButton(
                                onClick = { onPinOffline(state.selectedPlaylistSongs) },
                                enabled = state.selectedPlaylistSongs.isNotEmpty(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.navidrome_btn_pin_offline))
                            }
                            OutlinedButton(
                                onClick = { onDownloadSuite(state.selectedPlaylistSongs) },
                                enabled = state.selectedPlaylistSongs.isNotEmpty(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.navidrome_btn_download_suite))
                            }
                        }
                    }
                }
            }
            itemsIndexed(state.selectedPlaylistSongs, key = { idx, s -> "pl_s_${idx}_${s.id}" }) { idx, song ->
                NavidromeSongRow(
                    song = song,
                    isPinned = song.id in pinnedIds,
                    playlists = emptyList(),
                    onPlay = {
                        onPlaySongs("nd_pl:${active.remotePlaylistId}", active.name, state.selectedPlaylistSongs, idx)
                    },
                    onAddToQueue = {},
                    onInstantMix = {},
                    onToggleStar = {},
                    onSetRating = {},
                    onPinOffline = { onPinOffline(listOf(song)) },
                    onDownloadSuite = { onDownloadSuite(listOf(song)) },
                    onAddToPlaylist = {},
                    onRemoveFromPlaylist = if (!active.isReadOnlySmartPlaylist) {
                        { onRemoveTrackAt(idx) }
                    } else null
                )
            }
        }
    }
}

@Composable
private fun NavidromeRadioTab(
    stations: List<com.danielsapps.suite1337.data.local.NavidromeRadioStationEntity>,
    onPlayStation: (com.danielsapps.suite1337.data.local.NavidromeRadioStationEntity) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (stations.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.navidrome_empty_radio),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(stations, key = { it.stationId }) { station ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPlayStation(station) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Radio,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = station.name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = station.streamUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    }
                }
            }
        }
    }
}

@Composable
private fun NavidromePinnedTab(
    pinned: List<NavidromePinnedTrackEntity>,
    usedBytes: Long,
    capBytes: Long,
    onPlayLocal: (NavidromePinnedTrackEntity) -> Unit,
    onUnpin: (NavidromePinnedTrackEntity) -> Unit,
    onRequestClearCache: () -> Unit
) {
    val ratio = if (capBytes <= 0L) 0f else (usedBytes.toFloat() / capBytes.toFloat()).coerceIn(0f, 1f)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(
                            R.string.navidrome_cache_meter,
                            ServiceQuotaMonitor.formatBytes(usedBytes),
                            ServiceQuotaMonitor.formatBytes(capBytes)
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                    if (pinned.isNotEmpty()) {
                        OutlinedButton(
                            onClick = onRequestClearCache,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                            Text(
                                text = stringResource(R.string.navidrome_btn_clear_cache),
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            }
        }
        if (pinned.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.navidrome_empty_pinned),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(pinned, key = { "${it.serverId}:${it.songId}" }) { row ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPlayLocal(row) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.OfflinePin, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = row.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(
                                    R.string.navidrome_track_meta,
                                    row.artist.ifBlank { row.album },
                                    ServiceQuotaMonitor.formatBytes(row.sizeBytes)
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { onUnpin(row) }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = stringResource(R.string.navidrome_btn_unpin_offline)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistNameDialog(
    title: String,
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var draft by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text(stringResource(R.string.navidrome_dlg_playlist_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(draft) },
                enabled = draft.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.navidrome_btn_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
