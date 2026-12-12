package com.danielsapps.suite1337.ui.music.smartplaylist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.danielsapps.suite1337.core.music.library.MusicCatalogAggregator
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistSpec
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.ui.components.AppTopBar

@Composable
fun SmartPlaylistsScreen(
    viewModel: SmartPlaylistViewModel,
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.consumeStatusMessage()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.smart_playlists_title),
                subtitle = stringResource(R.string.smart_playlists_subtitle),
                onBack = onBack,
                actions = {
                    IconButton(onClick = viewModel::rescanLibrary) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.music_rescan_library)
                        )
                    }
                    IconButton(onClick = viewModel::openNewEditor) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.smart_playlist_new_btn)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        SmartPlaylistsContent(
            uiState = uiState,
            onSelectPlaylist = viewModel::selectPlaylist,
            onNewPlaylist = viewModel::openNewEditor,
            onEditOrDuplicate = viewModel::openEditOrDuplicateEditor,
            onPlaySelected = { shuffle, startIndex -> viewModel.playSelected(shuffle, startIndex) },
            onPlaySummary = viewModel::playSummary,
            onExportM3u8 = { viewModel.exportSelectedM3u8() },
            onPlayNext = viewModel::playNext,
            onAddToQueue = viewModel::addToQueue,
            onToggleFavorite = viewModel::toggleTrackFavorite,
            onSetRating = viewModel::setTrackRating,
            onRescan = viewModel::rescanLibrary,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        )
    }

    uiState.editingSpec?.let { editing ->
        SmartPlaylistEditorSheet(
            initialSpec = editing,
            isExistingCustom = uiState.customSummaries.any { it.spec.id == editing.id },
            previewCount = uiState.editorPreviewCount,
            onPreviewChanged = viewModel::refreshEditorPreview,
            onSave = viewModel::saveSmartPlaylist,
            onDelete = if (uiState.customSummaries.any { it.spec.id == editing.id }) {
                { viewModel.deleteSmartPlaylist(editing) }
            } else null,
            onDismiss = viewModel::dismissEditor
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmartPlaylistsContent(
    uiState: SmartPlaylistsUiState,
    onSelectPlaylist: (String) -> Unit,
    onNewPlaylist: () -> Unit,
    onEditOrDuplicate: (SmartPlaylistSpec) -> Unit,
    onPlaySelected: (shuffle: Boolean, startIndex: Int) -> Unit,
    onPlaySummary: (SmartPlaylistSummary, shuffle: Boolean) -> Unit,
    onExportM3u8: () -> Unit,
    onPlayNext: (MusicTrackEntity) -> Unit,
    onAddToQueue: (MusicTrackEntity) -> Unit,
    onToggleFavorite: (MusicTrackEntity) -> Unit,
    onSetRating: (MusicTrackEntity, Int) -> Unit,
    onRescan: () -> Unit,
    modifier: Modifier = Modifier
) {
    val selected = uiState.selectedSpec
    val selectedTitle = selected.builtInTitleRes?.let { stringResource(it) } ?: selected.name
    val selectedDesc = selected.builtInDescRes?.let { stringResource(it) }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.smart_playlist_built_in_section),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp)
                )
                FilledTonalButton(
                    onClick = onNewPlaylist,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text(
                        text = stringResource(R.string.smart_playlist_new_btn),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(uiState.builtInSummaries, key = { it.spec.id }) { summary ->
                    SmartPlaylistCard(
                        summary = summary,
                        isSelected = summary.spec.id == selected.id,
                        onClick = { onSelectPlaylist(summary.spec.id) },
                        onPlayShuffled = { onPlaySummary(summary, true) }
                    )
                }
            }
        }

        item {
            Text(
                text = stringResource(R.string.smart_playlist_custom_section),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (uiState.customSummaries.isEmpty()) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.smart_playlist_no_custom),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(uiState.customSummaries, key = { it.spec.id }) { summary ->
                        SmartPlaylistCard(
                            summary = summary,
                            isSelected = summary.spec.id == selected.id,
                            onClick = { onSelectPlaylist(summary.spec.id) },
                            onPlayShuffled = { onPlaySummary(summary, true) }
                        )
                    }
                }
            }
        }

        item { HorizontalDivider() }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selectedTitle,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!selectedDesc.isNullOrBlank()) {
                                Text(
                                    text = selectedDesc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = stringResource(
                                    R.string.music_artist_row_sub,
                                    pluralStringResource(R.plurals.music_tracks_count, uiState.selectedTracks.size, uiState.selectedTracks.size),
                                    MusicCatalogAggregator.formatDurationMs(
                                        uiState.selectedTracks.sumOf { it.durationMs.coerceAtLeast(0L) }
                                    )
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onPlaySelected(false, 0) },
                            enabled = uiState.selectedTracks.isNotEmpty(),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Text(
                                text = stringResource(R.string.music_action_play),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                        FilledTonalButton(
                            onClick = { onPlaySelected(true, 0) },
                            enabled = uiState.selectedTracks.isNotEmpty(),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null)
                            Text(
                                text = stringResource(R.string.music_action_play_shuffled),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                        OutlinedButton(
                            onClick = { onEditOrDuplicate(selected) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Edit, contentDescription = null)
                            Text(
                                text = stringResource(
                                    if (selected.isBuiltIn) {
                                        R.string.smart_playlist_duplicate_btn
                                    } else {
                                        R.string.smart_playlist_edit_btn
                                    }
                                ),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                        OutlinedButton(
                            onClick = onExportM3u8,
                            enabled = uiState.selectedTracks.isNotEmpty(),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.FileDownload, contentDescription = null)
                            Text(
                                text = stringResource(R.string.smart_playlist_export_m3u8),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        if (uiState.selectedTracks.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.smart_playlist_empty_tracks),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onRescan,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_rescan_library),
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        } else {
            itemsIndexed(uiState.selectedTracks, key = { idx, t -> "${selected.id}:${t.trackUri}:$idx" }) { index, track ->
                SmartPlaylistTrackRow(
                    track = track,
                    onClick = { onPlaySelected(false, index) },
                    onToggleFavorite = { onToggleFavorite(track) },
                    onSetRating = { r -> onSetRating(track, r) },
                    onPlayNext = { onPlayNext(track) },
                    onAddToQueue = { onAddToQueue(track) }
                )
            }
        }
    }
}

@Composable
private fun SmartPlaylistCard(
    summary: SmartPlaylistSummary,
    isSelected: Boolean,
    onClick: () -> Unit,
    onPlayShuffled: () -> Unit
) {
    val title = summary.spec.builtInTitleRes?.let { stringResource(it) } ?: summary.spec.name
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .widthIn(min = 160.dp, max = 230.dp)
            .heightIn(min = 96.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = pluralStringResource(R.plurals.music_tracks_count, summary.trackCount, summary.trackCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                IconButton(
                    onClick = onPlayShuffled,
                    enabled = summary.trackCount > 0
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = stringResource(R.string.music_action_play_shuffled)
                    )
                }
            }
        }
    }
}

@Composable
private fun SmartPlaylistTrackRow(
    track: MusicTrackEntity,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSetRating: (Int) -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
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
                .heightIn(min = 56.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${track.artist} • ${track.album}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val metaParts = buildList {
                    if (track.format.isNotBlank()) add(track.format)
                    if (track.bitrateKbps > 0) add("${track.bitrateKbps} kbps")
                    add(MusicCatalogAggregator.formatDurationMs(track.durationMs))
                    if (track.playCount > 0) add("${track.playCount}×")
                }
                Text(
                    text = metaParts.joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = stringResource(R.string.gallery_action_favorite),
                    tint = if (track.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.gallery_action_more_options)
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.music_action_play_next)) },
                        onClick = { menuOpen = false; onPlayNext() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.music_action_add_to_queue)) },
                        onClick = { menuOpen = false; onAddToQueue() }
                    )
                    (1..5).forEach { stars ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.music_rate_stars_cd, stars)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (track.userRating >= stars) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                    contentDescription = null
                                )
                            },
                            onClick = { menuOpen = false; onSetRating(stars) }
                        )
                    }
                    if (track.userRating > 0) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.music_clear_rating)) },
                            onClick = { menuOpen = false; onSetRating(0) }
                        )
                    }
                }
            }
        }
    }
}
