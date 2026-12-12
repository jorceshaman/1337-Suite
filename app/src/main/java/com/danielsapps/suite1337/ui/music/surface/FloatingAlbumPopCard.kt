package com.danielsapps.suite1337.ui.music.surface

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueuePlayNext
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.music.library.MusicAlbumSummary
import com.danielsapps.suite1337.core.music.library.MusicCatalogAggregator
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import kotlin.math.roundToInt

/**
 * Stage 3 Floating Album Pop-Card displayed inline over the 2D wall without altering camera position.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FloatingAlbumPopCard(
    album: MusicAlbumSummary,
    localImageLoader: ImageLoader,
    remoteImageLoader: ImageLoader,
    onDismiss: () -> Unit,
    onPlayAlbum: (startIndex: Int) -> Unit,
    onShuffleAlbum: () -> Unit,
    onPlayNext: (List<MusicTrackEntity>) -> Unit,
    onAddToQueue: (List<MusicTrackEntity>) -> Unit,
    onSetAlbumRating: (Int) -> Unit,
    onSetTrackRating: (MusicTrackEntity, Int) -> Unit,
    onToggleTrackFavorite: (MusicTrackEntity) -> Unit,
    onHideAlbum: () -> Unit,
    onHideArtist: () -> Unit,
    onEditAlbumTags: () -> Unit = {},
    onEditTrackTags: (MusicTrackEntity) -> Unit = {},
    onPinOffline: ((List<MusicTrackEntity>) -> Unit)? = null,
    onDownloadToMusicSuite: ((List<MusicTrackEntity>) -> Unit)? = null,
    onStartInstantMix: ((MusicTrackEntity) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var overflowOpen by remember { mutableStateOf(false) }
    val isNavidromeAlbum = NavidromeUriCodec.isNavidromeSourceType(album.sourceType)
    val activeLoader = if (album.sourceType == MusicTrackEntity.SOURCE_LOCAL) {
        localImageLoader
    } else {
        remoteImageLoader
    }
    val albumRatingRounded = album.averageRating.roundToInt().coerceIn(0, 5)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.48f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            shape = RoundedCornerShape(20.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 640.dp)
                .clickable(enabled = false) {}
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header: Artwork, Metadata, Star Rating & Close/Overflow
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, top = 16.dp, end = 8.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    val artUri = album.artworkUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
                    if (artUri != null) {
                        AsyncImage(
                            model = WideFormatImageLoader.coilModelFor(artUri),
                            imageLoader = activeLoader,
                            contentDescription = album.album,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(92.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.size(92.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Album,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = album.album,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = album.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metaLine = if (album.year > 0) {
                            stringResource(R.string.music_album_meta_year_genre, album.year, album.genre)
                        } else {
                            album.genre
                        }
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(
                                R.string.music_artist_row_sub,
                                pluralStringResource(R.plurals.music_tracks_count, album.trackCount, album.trackCount),
                                MusicCatalogAggregator.formatDurationMs(album.totalDurationMs)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        // Interactive 1-5★ album rating row
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                            (1..5).forEach { star ->
                                IconButton(
                                    onClick = { onSetAlbumRating(if (albumRatingRounded == star) 0 else star) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (albumRatingRounded >= star) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                        contentDescription = stringResource(R.string.music_rate_stars_cd, star),
                                        tint = if (albumRatingRounded >= star) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }

                    Column {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.music_action_close_card)
                            )
                        }
                        Box {
                            IconButton(onClick = { overflowOpen = true }) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.gallery_action_more_options)
                                )
                            }
                            DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                                if (!isNavidromeAlbum) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.music_tags_edit_album)) },
                                        onClick = { overflowOpen = false; onEditAlbumTags() }
                                    )
                                }
                                if (isNavidromeAlbum && onPinOffline != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.music_pin_offline_btn)) },
                                        onClick = { overflowOpen = false; onPinOffline(album.tracks) }
                                    )
                                }
                                if (isNavidromeAlbum && onDownloadToMusicSuite != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.music_download_to_music_btn)) },
                                        onClick = { overflowOpen = false; onDownloadToMusicSuite(album.tracks) }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.music_hide_album)) },
                                    onClick = { overflowOpen = false; onHideAlbum() }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.music_hide_artist)) },
                                    onClick = { overflowOpen = false; onHideArtist() }
                                )
                            }
                        }
                    }
                }

                // Action Bar: Play / Shuffle / Play Next / Add to Queue
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onPlayAlbum(0) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_action_play),
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    FilledTonalButton(
                        onClick = onShuffleAlbum,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_action_shuffle),
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = { onPlayNext(album.tracks) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.QueuePlayNext, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_action_play_next),
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = { onAddToQueue(album.tracks) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.PlaylistAdd, contentDescription = null)
                        Text(
                            text = stringResource(R.string.music_action_add_to_queue),
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    if (isNavidromeAlbum && onPinOffline != null) {
                        OutlinedButton(
                            onClick = { onPinOffline(album.tracks) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.OfflinePin, contentDescription = null)
                            Text(
                                text = stringResource(R.string.music_pin_offline_btn),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                    if (isNavidromeAlbum && onDownloadToMusicSuite != null) {
                        OutlinedButton(
                            onClick = { onDownloadToMusicSuite(album.tracks) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null)
                            Text(
                                text = stringResource(R.string.music_download_to_music_btn),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                    if (isNavidromeAlbum && onStartInstantMix != null && album.tracks.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { onStartInstantMix(album.tracks.first()) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null)
                            Text(
                                text = stringResource(R.string.music_instant_mix_btn),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

                // Album Tracklist
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                ) {
                    itemsIndexed(album.tracks, key = { _, t -> t.trackUri }) { idx, track ->
                        var rowMenuOpen by remember { mutableStateOf(false) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPlayAlbum(idx) }
                                .heightIn(min = 52.dp)
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val trackNumText = when {
                                track.discNumber > 1 && track.trackNumber > 0 ->
                                    stringResource(R.string.music_track_num_disc, track.discNumber, track.trackNumber)
                                track.trackNumber > 0 ->
                                    stringResource(R.string.music_track_num_single, track.trackNumber)
                                else -> "–"
                            }
                            Text(
                                text = trackNumText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val techMeta = buildList {
                                    if (track.format.isNotBlank()) add(track.format)
                                    if (track.bitrateKbps > 0) add("${track.bitrateKbps} kbps")
                                    val sr = MusicCatalogAggregator.formatSampleRate(track.sampleRateHz)
                                    if (sr.isNotBlank()) add(sr)
                                    add(MusicCatalogAggregator.formatDurationMs(track.durationMs))
                                    if (track.playCount > 0) {
                                        add(
                                            if (track.skipCount > 0) {
                                                stringResource(R.string.music_track_plays_skips, track.playCount, track.skipCount)
                                            } else {
                                                stringResource(R.string.music_track_plays_only, track.playCount)
                                            }
                                        )
                                    }
                                }
                                Text(
                                    text = techMeta.joinToString(" • "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { onToggleTrackFavorite(track) }) {
                                Icon(
                                    imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = stringResource(R.string.gallery_action_favorite),
                                    tint = if (track.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Box {
                                IconButton(onClick = { rowMenuOpen = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreVert,
                                        contentDescription = stringResource(R.string.gallery_action_more_options)
                                    )
                                }
                                DropdownMenu(expanded = rowMenuOpen, onDismissRequest = { rowMenuOpen = false }) {
                                    if (!isNavidromeAlbum) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.music_tags_edit_track)) },
                                            onClick = { rowMenuOpen = false; onEditTrackTags(track) }
                                        )
                                    }
                                    if (isNavidromeAlbum && onPinOffline != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.music_pin_offline_btn)) },
                                            onClick = { rowMenuOpen = false; onPinOffline(listOf(track)) }
                                        )
                                    }
                                    if (isNavidromeAlbum && onDownloadToMusicSuite != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.music_download_to_music_btn)) },
                                            onClick = { rowMenuOpen = false; onDownloadToMusicSuite(listOf(track)) }
                                        )
                                    }
                                    if (isNavidromeAlbum && onStartInstantMix != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.music_instant_mix_btn)) },
                                            onClick = { rowMenuOpen = false; onStartInstantMix(track) }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.music_action_play_next)) },
                                        onClick = { rowMenuOpen = false; onPlayNext(listOf(track)) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.music_action_add_to_queue)) },
                                        onClick = { rowMenuOpen = false; onAddToQueue(listOf(track)) }
                                    )
                                    (1..5).forEach { stars ->
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.music_rate_stars_cd, stars)) },
                                            onClick = { rowMenuOpen = false; onSetTrackRating(track, stars) }
                                        )
                                    }
                                    if (track.userRating > 0) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.music_clear_rating)) },
                                            onClick = { rowMenuOpen = false; onSetTrackRating(track, 0) }
                                        )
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
