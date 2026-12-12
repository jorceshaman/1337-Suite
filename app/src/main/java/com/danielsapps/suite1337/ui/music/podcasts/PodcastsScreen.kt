package com.danielsapps.suite1337.ui.music.podcasts

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.podcasts.PodcastArtworkUriCodec
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.data.local.PodcastEpisodeEntity
import com.danielsapps.suite1337.data.local.PodcastShowEntity
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.transfer.TransfersQueueShortcutBanner
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PodcastsScreen(
    viewModel: PodcastsViewModel,
    remoteImageLoader: ImageLoader,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showAddRssDialog by remember { mutableStateOf(false) }
    var rssUrlDraft by remember { mutableStateOf("") }
    var showSyncSheet by remember { mutableStateOf(false) }
    var unsubTarget by remember { mutableStateOf<PodcastShowEntity?>(null) }

    val opmlImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.importOpmlFromUri(uri) }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.podcast_screen_title),
                subtitle = pluralStringResource(R.plurals.podcast_shows_count, state.shows.size, state.shows.size),
                actions = {
                    IconButton(onClick = { rssUrlDraft = ""; showAddRssDialog = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.podcast_add_rss_cd))
                    }
                    IconButton(onClick = viewModel::refreshAll) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.podcast_refresh_cd))
                    }
                    IconButton(onClick = { showSyncSheet = true }) {
                        Icon(Icons.Rounded.Sync, contentDescription = stringResource(R.string.podcast_sync_settings_cd))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            TransfersQueueShortcutBanner()
            state.statusMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(msg.asString(context), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = viewModel::clearMessages, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.common_dismiss))
                        }
                    }
                }
            }
            state.errorMessage?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(err.asString(context), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                        TextButton(onClick = viewModel::clearMessages, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.common_dismiss))
                        }
                    }
                }
            }

            if (state.isRefreshing || state.isSearchingDirectory) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            PrimaryScrollableTabRow(selectedTabIndex = state.activeTab.ordinal) {
                PodcastsTab.entries.forEach { tab ->
                    val labelRes = when (tab) {
                        PodcastsTab.SHOWS -> R.string.podcast_tab_shows
                        PodcastsTab.EPISODES -> R.string.podcast_tab_episodes
                        PodcastsTab.DOWNLOADS -> R.string.podcast_tab_downloads
                        PodcastsTab.DISCOVER -> R.string.podcast_tab_discover
                    }
                    Tab(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        text = { Text(stringResource(labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }

            when (state.activeTab) {
                PodcastsTab.SHOWS -> Column(modifier = Modifier.fillMaxSize()) {
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = { rssUrlDraft = ""; showAddRssDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Text(stringResource(R.string.podcast_add_rss_btn), modifier = Modifier.padding(start = 4.dp))
                        }
                        OutlinedButton(onClick = { opmlImportLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.FileUpload, contentDescription = null)
                            Text(stringResource(R.string.podcast_opml_import_btn), modifier = Modifier.padding(start = 4.dp))
                        }
                        if (state.shows.isNotEmpty()) {
                            OutlinedButton(onClick = viewModel::exportOpml, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.FileDownload, contentDescription = null)
                                Text(stringResource(R.string.podcast_opml_export_btn), modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                    }
                    if (state.shows.isEmpty()) PodcastEmptyHint(stringResource(R.string.podcast_empty_shows))
                    else LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.shows, key = { it.feedUrl }) { show ->
                            PodcastShowCard(show, remoteImageLoader, onClick = { viewModel.openShowDetail(show) }, onUnsubscribe = { unsubTarget = show })
                        }
                    }
                }
                PodcastsTab.EPISODES -> if (state.episodes.isEmpty()) PodcastEmptyHint(stringResource(R.string.podcast_empty_episodes))
                else LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(state.episodes, key = { it.episodeId }) { ep ->
                        PodcastEpisodeCard(ep, remoteImageLoader, { viewModel.playEpisode(ep) }, { viewModel.downloadEpisode(ep) }, { viewModel.removeEpisodeDownload(ep) }, { viewModel.markEpisodePlayed(ep, !ep.isPlayed) }, { viewModel.openEpisodeNotes(ep) })
                    }
                }
                PodcastsTab.DOWNLOADS -> if (state.downloads.isEmpty()) PodcastEmptyHint(stringResource(R.string.podcast_empty_downloads))
                else LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(state.downloads, key = { it.episodeId }) { ep ->
                        PodcastEpisodeCard(ep, remoteImageLoader, { viewModel.playEpisode(ep) }, { viewModel.downloadEpisode(ep) }, { viewModel.removeEpisodeDownload(ep) }, { viewModel.markEpisodePlayed(ep, !ep.isPlayed) }, { viewModel.openEpisodeNotes(ep) })
                    }
                }
                PodcastsTab.DISCOVER -> Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.podcast_directory_privacy_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(value = state.directoryQuery, onValueChange = viewModel::updateDirectoryQuery, label = { Text(stringResource(R.string.podcast_directory_search_label)) }, singleLine = true, modifier = Modifier.weight(1f))
                        Button(onClick = viewModel::searchDirectory, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.Search, contentDescription = null)
                            Text(stringResource(R.string.podcast_directory_search_btn), modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                    if (state.directoryResults.isEmpty()) {
                        PodcastEmptyHint(stringResource(if (state.directoryQuery.isBlank()) R.string.podcast_directory_empty else R.string.podcast_directory_no_results))
                    } else {
                        val subUrls = state.shows.map { it.feedUrl }.toSet()
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.directoryResults, key = { it.feedUrl }) { result ->
                                val isSub = result.feedUrl in subUrls
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (result.artworkUrl.isNotBlank()) {
                                            AsyncImage(model = PodcastArtworkUriCodec.wrap(result.artworkUrl), imageLoader = remoteImageLoader, contentDescription = result.title, contentScale = ContentScale.Crop, modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)))
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(result.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            Text(result.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        if (isSub) Text(stringResource(R.string.podcast_subscribed_badge), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                        else OutlinedButton(onClick = { viewModel.subscribeByUrl(result.feedUrl) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text(stringResource(R.string.podcast_subscribe_btn))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddRssDialog) {
        AlertDialog(
            onDismissRequest = { showAddRssDialog = false },
            title = { Text(stringResource(R.string.podcast_add_rss_title)) },
            text = {
                OutlinedTextField(value = rssUrlDraft, onValueChange = { rssUrlDraft = it }, label = { Text(stringResource(R.string.podcast_add_rss_label)) }, placeholder = { Text(stringResource(R.string.podcast_add_rss_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            },
            confirmButton = {
                Button(onClick = { viewModel.subscribeByUrl(rssUrlDraft); showAddRssDialog = false }) { Text(stringResource(R.string.podcast_subscribe_btn)) }
            },
            dismissButton = { TextButton(onClick = { showAddRssDialog = false }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    unsubTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { unsubTarget = null },
            title = { Text(stringResource(R.string.podcast_unsubscribe_confirm_title, target.title)) },
            text = { Text(stringResource(R.string.podcast_unsubscribe_confirm_body)) },
            confirmButton = { Button(onClick = { viewModel.unsubscribe(target); unsubTarget = null }) { Text(stringResource(R.string.podcast_unsubscribe_btn)) } },
            dismissButton = { TextButton(onClick = { unsubTarget = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    state.selectedShow?.let { show -> PodcastShowDetailSheet(show, state, viewModel, remoteImageLoader) }
    state.detailEpisode?.let { ep -> PodcastEpisodeNotesSheet(ep, state, viewModel) }
    if (showSyncSheet) PodcastSyncSheet(state, viewModel) { showSyncSheet = false }
}

@Composable
private fun PodcastShowCard(
    show: PodcastShowEntity,
    remoteImageLoader: ImageLoader,
    onClick: () -> Unit,
    onUnsubscribe: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(modifier = Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (show.artworkUrl.isNotBlank()) {
                AsyncImage(model = PodcastArtworkUriCodec.wrap(show.artworkUrl), imageLoader = remoteImageLoader, contentDescription = show.title, contentScale = ContentScale.Crop, modifier = Modifier.size(60.dp).clip(RoundedCornerShape(10.dp)))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(show.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (show.author.isNotBlank()) Text(show.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onUnsubscribe) { Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.podcast_unsubscribe_btn)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PodcastEpisodeCard(
    episode: PodcastEpisodeEntity,
    remoteImageLoader: ImageLoader,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    onDeleteDownload: () -> Unit,
    onTogglePlayed: () -> Unit,
    onOpenNotes: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (episode.artworkUrl.isNotBlank()) {
                    AsyncImage(model = PodcastArtworkUriCodec.wrap(episode.artworkUrl), imageLoader = remoteImageLoader, contentDescription = episode.title, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(episode.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val durLabel = formatPodcastDuration(episode.durationMs)
                    val sizeLabel = if (episode.downloadedBytes > 0L) ServiceQuotaMonitor.formatBytes(episode.downloadedBytes)
                    else if (episode.enclosureBytes > 0L) ServiceQuotaMonitor.formatBytes(episode.enclosureBytes) else ""
                    Text(if (sizeLabel.isNotBlank()) stringResource(R.string.podcast_episode_meta_line, durLabel, sizeLabel) else durLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (episode.isPlayed) Icon(Icons.Rounded.CheckCircle, contentDescription = stringResource(R.string.podcast_played_badge), tint = MaterialTheme.colorScheme.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onPlay, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Text(stringResource(if (episode.playedPositionMs > 0L) R.string.podcast_resume_btn else R.string.podcast_play_btn))
                }
                when (episode.downloadStatus) {
                    PodcastEpisodeEntity.STATUS_DOWNLOADING -> Text(stringResource(R.string.podcast_downloading_label), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(12.dp))
                    PodcastEpisodeEntity.STATUS_DOWNLOADED -> TextButton(onClick = onDeleteDownload, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null)
                        Text(stringResource(R.string.podcast_delete_download_btn))
                    }
                    else -> TextButton(onClick = onDownload, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Download, contentDescription = null)
                        Text(stringResource(R.string.podcast_download_btn))
                    }
                }
                TextButton(onClick = onOpenNotes, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Description, contentDescription = null)
                    Text(stringResource(R.string.podcast_show_notes_btn))
                }
                TextButton(onClick = onTogglePlayed, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(if (episode.isPlayed) R.string.podcast_mark_unplayed_btn else R.string.podcast_mark_played_btn))
                }
            }
        }
    }
}

@Composable
private fun PodcastEmptyHint(text: String) {
    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun formatPodcastDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(Locale.US, h, m, s) else "%d:%02d".format(Locale.US, m, s)
}
