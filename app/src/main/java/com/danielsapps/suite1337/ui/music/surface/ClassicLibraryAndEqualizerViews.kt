package com.danielsapps.suite1337.ui.music.surface

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import com.danielsapps.suite1337.core.music.library.MusicAlbumSummary
import com.danielsapps.suite1337.core.music.library.MusicCatalogAggregates
import com.danielsapps.suite1337.core.music.library.MusicCatalogAggregator
import com.danielsapps.suite1337.core.music.library.MusicFolderBucketSummary
import com.danielsapps.suite1337.core.player.AudioEffectsState
import com.danielsapps.suite1337.core.player.AudioLevelingMode
import com.danielsapps.suite1337.core.player.GraphicEqPreset
import com.danielsapps.suite1337.core.player.PlaybackAudioEffectsController
import com.danielsapps.suite1337.core.player.ReplayGainMode
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import kotlinx.coroutines.launch
import java.util.Locale

enum class ClassicLibraryTab(val labelRes: Int) {
    ARTISTS(R.string.music_tab_artists),
    ALBUMS(R.string.music_tab_albums),
    SONGS(R.string.music_tab_songs),
    GENRES(R.string.music_tab_genres),
    YEARS(R.string.music_tab_years)
}

@Composable
fun ClassicMusicLibraryView(
    aggregates: MusicCatalogAggregates,
    allTracks: List<MusicTrackEntity>,
    searchQuery: String,
    localImageLoader: ImageLoader,
    remoteImageLoader: ImageLoader,
    onSearchQueryChange: (String) -> Unit,
    onOpenAlbumCard: (MusicAlbumSummary) -> Unit,
    onPlayTracks: (queueId: String, queueName: String, tracks: List<MusicTrackEntity>, startIdx: Int, shuffle: Boolean) -> Unit,
    onPlayNext: (List<MusicTrackEntity>) -> Unit,
    onAddToQueue: (List<MusicTrackEntity>) -> Unit,
    onToggleFavorite: (MusicTrackEntity) -> Unit,
    onSetRating: (MusicTrackEntity, Int) -> Unit,
    onHideArtist: (String) -> Unit,
    onHideAlbum: (MusicAlbumSummary) -> Unit,
    onEditTags: (List<MusicTrackEntity>) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var activeTab by remember { mutableStateOf(ClassicLibraryTab.ARTISTS) }
    val q = remember(searchQuery) { searchQuery.trim().lowercase(Locale.ROOT) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var activeFastScrollLabel by remember { mutableStateOf<String?>(null) }

    val filteredArtists = remember(aggregates.artists, q) {
        if (q.isEmpty()) aggregates.artists
        else aggregates.artists.filter { it.artist.lowercase(Locale.ROOT).contains(q) }
    }
    val filteredAlbums = remember(aggregates.albums, q) {
        if (q.isEmpty()) aggregates.albums
        else aggregates.albums.filter {
            it.album.lowercase(Locale.ROOT).contains(q) || it.artist.lowercase(Locale.ROOT).contains(q)
        }
    }
    val filteredSongs = remember(allTracks, q) {
        if (q.isEmpty()) allTracks
        else allTracks.filter {
            it.title.lowercase(Locale.ROOT).contains(q) ||
                it.artist.lowercase(Locale.ROOT).contains(q) ||
                it.album.lowercase(Locale.ROOT).contains(q)
        }
    }
    val filteredGenres = remember(aggregates.genres, q) {
        if (q.isEmpty()) aggregates.genres
        else aggregates.genres.filter { it.genre.lowercase(Locale.ROOT).contains(q) }
    }
    val filteredYears = remember(aggregates.years, q) {
        if (q.isEmpty()) aggregates.years
        else aggregates.years.filter { it.year.toString().contains(q) }
    }

    val indexKeys: List<String> = remember(activeTab, filteredArtists, filteredAlbums, filteredSongs, filteredGenres, filteredYears) {
        when (activeTab) {
            ClassicLibraryTab.ARTISTS -> filteredArtists.map { indexChar(it.artist) }
            ClassicLibraryTab.ALBUMS -> filteredAlbums.map { indexChar(it.album) }
            ClassicLibraryTab.SONGS -> filteredSongs.map { indexChar(it.title) }
            ClassicLibraryTab.GENRES -> filteredGenres.map { indexChar(it.genre) }
            ClassicLibraryTab.YEARS -> filteredYears.map { if (it.year > 0) it.year.toString() else "?" }
        }
    }
    val distinctMarkers = remember(indexKeys) { indexKeys.distinct() }

    Column(modifier = modifier.fillMaxSize()) {
        com.danielsapps.suite1337.ui.components.StableSearchTextField(
            initialQuery = searchQuery,
            onQueryChanged = onSearchQueryChange,
            placeholderText = stringResource(R.string.music_search_placeholder),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )

        ScrollableTabRow(selectedTabIndex = activeTab.ordinal, edgePadding = 8.dp) {
            ClassicLibraryTab.entries.forEach { tab ->
                Tab(
                    selected = activeTab == tab,
                    onClick = {
                        activeTab = tab
                        scope.launch { listState.scrollToItem(0) }
                    },
                    text = { Text(stringResource(tab.labelRes)) }
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val songsLabel = stringResource(R.string.music_tab_songs)
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 34.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                when (activeTab) {
                    ClassicLibraryTab.ARTISTS -> {
                        items(filteredArtists, key = { it.artist }) { artist ->
                            var menuOpen by remember { mutableStateOf(false) }
                            val allArtistTracks = remember(artist) { artist.albums.flatMap { it.tracks } }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPlayTracks("artist:${artist.artist}", artist.artist, allArtistTracks, 0, false)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = artist.artist,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.music_artist_row_sub,
                                                pluralStringResource(R.plurals.music_albums_count, artist.albumCount, artist.albumCount),
                                                pluralStringResource(R.plurals.music_tracks_count, artist.trackCount, artist.trackCount)
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Box {
                                        IconButton(onClick = { menuOpen = true }) {
                                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.gallery_action_more_options))
                                        }
                                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_tags_edit_artist)) },
                                                onClick = { menuOpen = false; onEditTags(allArtistTracks) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_action_shuffle)) },
                                                onClick = {
                                                    menuOpen = false
                                                    onPlayTracks("artist:${artist.artist}", artist.artist, allArtistTracks, 0, true)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_action_play_next)) },
                                                onClick = { menuOpen = false; onPlayNext(allArtistTracks) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_action_add_to_queue)) },
                                                onClick = { menuOpen = false; onAddToQueue(allArtistTracks) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_hide_artist)) },
                                                onClick = { menuOpen = false; onHideArtist(artist.artist) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ClassicLibraryTab.ALBUMS -> {
                        items(filteredAlbums, key = { it.albumKey }) { album ->
                            var menuOpen by remember { mutableStateOf(false) }
                            val loader = if (album.sourceType == MusicTrackEntity.SOURCE_LOCAL) localImageLoader else remoteImageLoader
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenAlbumCard(album) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 64.dp)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    val artUri = album.artworkUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
                                    if (artUri != null) {
                                        AsyncImage(
                                            model = WideFormatImageLoader.coilModelFor(artUri),
                                            imageLoader = loader,
                                            contentDescription = album.album,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Album,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(40.dp)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = album.album,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = album.artist,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Box {
                                        IconButton(onClick = { menuOpen = true }) {
                                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.gallery_action_more_options))
                                        }
                                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_tags_edit_album)) },
                                                onClick = { menuOpen = false; onEditTags(album.tracks) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_action_play)) },
                                                onClick = {
                                                    menuOpen = false
                                                    onPlayTracks("album:${album.albumKey}", album.album, album.tracks, 0, false)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_action_shuffle)) },
                                                onClick = {
                                                    menuOpen = false
                                                    onPlayTracks("album:${album.albumKey}", album.album, album.tracks, 0, true)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_hide_album)) },
                                                onClick = { menuOpen = false; onHideAlbum(album) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ClassicLibraryTab.SONGS -> {
                        itemsIndexed(filteredSongs, key = { idx, t -> "${t.trackUri}:$idx" }) { idx, track ->
                            var menuOpen by remember { mutableStateOf(false) }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPlayTracks("songs:all", songsLabel, filteredSongs, idx, false)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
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
                                    }
                                    IconButton(onClick = { onToggleFavorite(track) }) {
                                        Icon(
                                            imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                            contentDescription = stringResource(R.string.gallery_action_favorite),
                                            tint = if (track.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Box {
                                        IconButton(onClick = { menuOpen = true }) {
                                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.gallery_action_more_options))
                                        }
                                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_tags_edit_track)) },
                                                onClick = { menuOpen = false; onEditTags(listOf(track)) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_action_play_next)) },
                                                onClick = { menuOpen = false; onPlayNext(listOf(track)) }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.music_action_add_to_queue)) },
                                                onClick = { menuOpen = false; onAddToQueue(listOf(track)) }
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
                                                    onClick = { menuOpen = false; onSetRating(track, stars) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ClassicLibraryTab.GENRES -> {
                        items(filteredGenres, key = { it.genre }) { genre ->
                            val tracks = remember(genre) { genre.albums.flatMap { it.tracks } }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPlayTracks("genre:${genre.genre}", genre.genre, tracks, 0, false)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = genre.genre,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.music_artist_row_sub,
                                                pluralStringResource(R.plurals.music_albums_count, genre.albumCount, genre.albumCount),
                                                pluralStringResource(R.plurals.music_tracks_count, genre.trackCount, genre.trackCount)
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { onPlayTracks("genre:${genre.genre}", genre.genre, tracks, 0, true) }) {
                                        Icon(Icons.Rounded.Shuffle, contentDescription = stringResource(R.string.music_action_shuffle))
                                    }
                                }
                            }
                        }
                    }

                    ClassicLibraryTab.YEARS -> {
                        items(filteredYears, key = { it.year }) { yr ->
                            val label = if (yr.year > 0) yr.year.toString() else stringResource(R.string.music_unknown_year)
                            val tracks = remember(yr) { yr.albums.flatMap { it.tracks } }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onPlayTracks("year:${yr.year}", label, tracks, 0, false)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = pluralStringResource(R.plurals.music_tracks_count, yr.trackCount, yr.trackCount),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { onPlayTracks("year:${yr.year}", label, tracks, 0, true) }) {
                                        Icon(Icons.Rounded.Shuffle, contentDescription = stringResource(R.string.music_action_shuffle))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // A–Z / Year fast-scroll rail
            if (distinctMarkers.size >= 4) {
                val fastScrollCd = stringResource(R.string.music_fast_scroll_cd)
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(28.dp)
                        .semantics { contentDescription = fastScrollCd }
                        .pointerInput(distinctMarkers, indexKeys) {
                            detectVerticalDragGestures(
                                onDragEnd = { activeFastScrollLabel = null },
                                onDragCancel = { activeFastScrollLabel = null }
                            ) { change, _ ->
                                val h = size.height.coerceAtLeast(1)
                                val frac = (change.position.y / h).coerceIn(0f, 1f)
                                val markerIdx = (frac * (distinctMarkers.size - 1)).toInt()
                                val marker = distinctMarkers[markerIdx]
                                activeFastScrollLabel = marker
                                val targetItem = indexKeys.indexOfFirst { it == marker }
                                if (targetItem >= 0) {
                                    scope.launch { listState.scrollToItem(targetItem) }
                                }
                                change.consume()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxHeight().padding(vertical = 12.dp)
                    ) {
                        val shown = if (distinctMarkers.size > 18) {
                            distinctMarkers.filterIndexed { i, _ -> i % 2 == 0 || i == distinctMarkers.lastIndex }
                        } else {
                            distinctMarkers
                        }
                        shown.forEach { ch ->
                            Text(
                                text = ch.take(2),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            activeFastScrollLabel?.let { label ->
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(16.dp),
                    tonalElevation = 6.dp,
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun MusicFoldersView(
    folders: List<MusicFolderBucketSummary>,
    onPlayFolder: (MusicFolderBucketSummary, shuffle: Boolean) -> Unit,
    onPlayNext: (List<MusicTrackEntity>) -> Unit,
    onAddToQueue: (List<MusicTrackEntity>) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(folders, key = { it.bucketId }) { folder ->
            var menuOpen by remember { mutableStateOf(false) }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPlayFolder(folder, false) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = folder.bucketName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(
                                R.string.music_folder_row_sub,
                                pluralStringResource(R.plurals.music_tracks_count, folder.trackCount, folder.trackCount),
                                MusicCatalogAggregator.formatDurationMs(folder.totalDurationMs)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (folder.relativePath.isNotBlank()) {
                            Text(
                                text = folder.relativePath,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    IconButton(onClick = { onPlayFolder(folder, false) }) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.music_action_play))
                    }
                    IconButton(onClick = { onPlayFolder(folder, true) }) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = stringResource(R.string.music_action_shuffle))
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.gallery_action_more_options))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.music_action_play_next)) },
                                onClick = { menuOpen = false; onPlayNext(folder.tracks) }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.music_action_add_to_queue)) },
                                onClick = { menuOpen = false; onAddToQueue(folder.tracks) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicEqualizerView(
    effectsState: AudioEffectsState,
    fftSpectrumTap: LazyFftSpectrumTap?,
    onSetEqEnabled: (Boolean) -> Unit,
    onApplyPreset: (GraphicEqPreset) -> Unit,
    onSetBandGain: (Int, Float) -> Unit,
    onSetPreampDb: (Float) -> Unit,
    onSetReplayGainMode: (ReplayGainMode) -> Unit,
    onSetLevelingMode: (AudioLevelingMode) -> Unit,
    onSetVoiceFocusMode: (VoiceFocusMode) -> Unit,
    onSetVisualizerEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    // Lazily attach zero-permission TeeAudioProcessor FFT tap ONLY while EQ tab is visible and resumed.
    DisposableEffect(fftSpectrumTap, effectsState.visualizerEnabled, lifecycleOwner) {
        val syncTap: () -> Unit = {
            val isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            fftSpectrumTap?.setEnabled(effectsState.visualizerEnabled && isResumed)
        }
        syncTap()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) {
                fftSpectrumTap?.setEnabled(false)
            } else if (event == Lifecycle.Event.ON_RESUME) {
                syncTap()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            fftSpectrumTap?.setEnabled(false)
        }
    }

    val spectrum by (fftSpectrumTap?.spectrum ?: remember {
        kotlinx.coroutines.flow.MutableStateFlow(FloatArray(LazyFftSpectrumTap.BAR_COUNT))
    }).collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.music_eq_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.music_eq_enable_label),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.music_eq_enable_sub),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SuiteSwitch(checked = effectsState.eqEnabled, onCheckedChange = onSetEqEnabled)
            }
        }

        // Lazy zero-permission FFT spectrum visualizer card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.music_eq_visualizer_label),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.music_eq_visualizer_sub),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    SuiteSwitch(
                        checked = effectsState.visualizerEnabled,
                        onCheckedChange = onSetVisualizerEnabled
                    )
                }
                if (effectsState.visualizerEnabled) {
                    val barColor = MaterialTheme.colorScheme.primary
                    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp)
                    ) {
                        val bars = spectrum.size.coerceAtLeast(1)
                        val gap = 6f
                        val barW = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(2f)
                        for (i in 0 until bars) {
                            val x = i * (barW + gap)
                            drawRoundRect(
                                color = trackColor,
                                topLeft = Offset(x, 0f),
                                size = Size(barW, size.height),
                                cornerRadius = CornerRadius(6f, 6f)
                            )
                            val frac = spectrum[i].coerceIn(0.03f, 1f)
                            val h = size.height * frac
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(x, size.height - h),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(6f, 6f)
                            )
                        }
                    }
                }
            }
        }

        // EQ Presets
        Text(
            text = stringResource(R.string.music_eq_presets_label),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GraphicEqPreset.entries.filter { it != GraphicEqPreset.CUSTOM }.forEach { preset ->
                FilterChip(
                    selected = effectsState.eqPreset == preset && effectsState.eqEnabled,
                    onClick = { onApplyPreset(preset) },
                    label = { Text(stringResource(preset.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        // Preamp slider
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.music_eq_preamp_label, effectsState.preampDb),
                style = MaterialTheme.typography.labelLarge
            )
            SuiteSlider(
                value = effectsState.preampDb,
                onValueChange = onSetPreampDb,
                valueRange = PlaybackAudioEffectsController.MIN_BAND_DB..PlaybackAudioEffectsController.MAX_BAND_DB
            )
        }

        // 10-band EQ sliders
        PlaybackAudioEffectsController.EQ_BAND_LABELS.forEachIndexed { idx, bandLabel ->
            val gain = effectsState.eqBandGainsDb.getOrElse(idx) { 0f }
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.music_eq_band_gain_label, bandLabel, gain),
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = gain,
                    onValueChange = { onSetBandGain(idx, it) },
                    valueRange = PlaybackAudioEffectsController.MIN_BAND_DB..PlaybackAudioEffectsController.MAX_BAND_DB
                )
            }
        }

        HorizontalDivider()

        // ReplayGain Mode
        Text(
            text = stringResource(R.string.music_eq_replaygain_label),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ReplayGainMode.entries.forEach { mode ->
                FilterChip(
                    selected = effectsState.replayGainMode == mode,
                    onClick = { onSetReplayGainMode(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        // Dialogue Leveling & Voice Clarity
        Text(
            text = stringResource(R.string.music_eq_leveling_section),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AudioLevelingMode.entries.forEach { mode ->
                FilterChip(
                    selected = effectsState.levelingMode == mode,
                    onClick = { onSetLevelingMode(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VoiceFocusMode.entries.forEach { mode ->
                FilterChip(
                    selected = effectsState.voiceFocusMode == mode,
                    onClick = { onSetVoiceFocusMode(mode) },
                    label = { Text(stringResource(mode.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

private fun indexChar(value: String): String {
    val ch = value.trim().firstOrNull()?.uppercaseChar() ?: return "#"
    return if (ch in 'A'..'Z') ch.toString() else "#"
}
