package com.danielsapps.suite1337.ui.remote.audiobookshelf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.LibraryBooks
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfBookItem
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.data.local.AudiobookshelfPinnedBookEntity
import com.danielsapps.suite1337.ui.components.AppTopBar
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AudiobookshelfBrowserScreen(
    viewModel: AudiobookshelfBrowserViewModel,
    remoteImageLoader: ImageLoader,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var showLibraryPicker by remember { mutableStateOf(false) }
    var showClearCacheConfirm by remember { mutableStateOf(false) }
    var showAddBookmarkDialog by remember { mutableStateOf(false) }
    var bookmarkLabelDraft by remember { mutableStateOf("") }

    LaunchedEffect(state.isConfigured) {
        if (state.isConfigured && state.libraries.isEmpty() && !state.isLoading) {
            viewModel.refreshAll()
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.abs_screen_title),
                subtitle = state.libraries.firstOrNull { it.id == state.selectedLibraryId }?.name
                    ?: stringResource(R.string.service_audiobookshelf_sub),
                actions = {
                    if (state.libraries.size > 1) {
                        Box {
                            IconButton(onClick = { showLibraryPicker = true }) {
                                Icon(Icons.Rounded.LibraryBooks, contentDescription = null)
                            }
                            DropdownMenu(
                                expanded = showLibraryPicker,
                                onDismissRequest = { showLibraryPicker = false }
                            ) {
                                state.libraries.forEach { lib ->
                                    DropdownMenuItem(
                                        text = { Text(lib.name) },
                                        onClick = {
                                            showLibraryPicker = false
                                            viewModel.selectLibrary(lib.id)
                                        }
                                    )
                                }
                            }
                        }
                    }
                    IconButton(onClick = viewModel::refreshAll) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.abs_refresh_cd)
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.abs_settings_cd)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!state.isConfigured && state.pinnedBooks.isEmpty()) {
                AbsNotConfiguredCard(onOpenSettings = onOpenSettings)
                return@Column
            }

            state.statusMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = msg.asString(context),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = viewModel::clearMessages,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.abs_btn_close))
                        }
                    }
                }
            }

            state.errorMessage?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = err.asString(context),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = viewModel::refreshAll,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.abs_btn_retry))
                        }
                    }
                }
            }

            if (state.pendingSyncCount > 0) {
                OutlinedButton(
                    onClick = viewModel::flushPendingSync,
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.Sync, contentDescription = null)
                    Text(
                        text = stringResource(R.string.abs_btn_flush_pending, state.pendingSyncCount),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }

            val tabs = AudiobookshelfTab.entries
            PrimaryScrollableTabRow(selectedTabIndex = state.activeTab.ordinal) {
                tabs.forEach { tab ->
                    val labelRes = when (tab) {
                        AudiobookshelfTab.IN_PROGRESS -> R.string.abs_tab_in_progress
                        AudiobookshelfTab.LIBRARY -> R.string.abs_tab_library
                        AudiobookshelfTab.SERIES -> R.string.abs_tab_series
                        AudiobookshelfTab.AUTHORS -> R.string.abs_tab_authors
                        AudiobookshelfTab.PINNED -> R.string.abs_tab_pinned
                    }
                    Tab(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        text = {
                            Text(
                                text = stringResource(labelRes),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            if (state.activeTab == AudiobookshelfTab.LIBRARY) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = viewModel::updateSearchQuery,
                        placeholder = { Text(stringResource(R.string.abs_search_hint)) },
                        singleLine = true,
                        trailingIcon = {
                            if (state.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                                    Icon(
                                        Icons.Rounded.Clear,
                                        contentDescription = stringResource(R.string.abs_search_clear_cd)
                                    )
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = viewModel::runSearch) {
                        Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.abs_search_hint))
                    }
                }
            }

            if (state.isLoading || state.isSearching) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            val pinnedIds = remember(state.pinnedBooks) { state.pinnedBooks.map { it.itemId }.toSet() }

            when (state.activeTab) {
                AudiobookshelfTab.IN_PROGRESS -> {
                    if (state.inProgressBooks.isEmpty() && !state.isLoading) {
                        AbsEmptyHint(stringResource(R.string.abs_empty_in_progress))
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(state.inProgressBooks, key = { it.id }) { book ->
                                AbsBookCard(
                                    book = book,
                                    isPinned = book.id in pinnedIds,
                                    remoteImageLoader = remoteImageLoader,
                                    onClick = { viewModel.openBookDetail(book) },
                                    onPlayClick = { viewModel.playBook(book) }
                                )
                            }
                        }
                    }
                }

                AudiobookshelfTab.LIBRARY -> {
                    val displayed = if (state.searchQuery.isNotBlank()) state.searchResults else state.libraryBooks
                    if (displayed.isEmpty() && !state.isLoading && !state.isSearching) {
                        AbsEmptyHint(
                            stringResource(
                                if (state.searchQuery.isNotBlank()) R.string.abs_empty_search else R.string.abs_empty_library
                            )
                        )
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(displayed, key = { it.id }) { book ->
                                AbsBookCard(
                                    book = book,
                                    isPinned = book.id in pinnedIds,
                                    remoteImageLoader = remoteImageLoader,
                                    onClick = { viewModel.openBookDetail(book) },
                                    onPlayClick = { viewModel.playBook(book) }
                                )
                            }
                        }
                    }
                }

                AudiobookshelfTab.SERIES -> {
                    if (state.seriesList.isEmpty() && !state.isLoading) {
                        AbsEmptyHint(stringResource(R.string.abs_empty_series))
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(state.seriesList, key = { it.id }) { series ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = series.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = pluralStringResource(
                                                R.plurals.abs_series_books_count,
                                                series.bookCount,
                                                series.bookCount
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        series.books.take(4).forEach { book ->
                                            Text(
                                                text = if (book.seriesSequence.isNotBlank()) {
                                                    stringResource(R.string.abs_series_badge, book.title, book.seriesSequence)
                                                } else book.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { viewModel.openBookDetail(book) }
                                                    .padding(vertical = 4.dp),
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

                AudiobookshelfTab.AUTHORS -> {
                    if (state.authorsList.isEmpty() && !state.isLoading) {
                        AbsEmptyHint(stringResource(R.string.abs_empty_authors))
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(state.authorsList, key = { it.id }) { author ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        AsyncImage(
                                            model = AudiobookshelfUriCodec.buildAuthorImageUri(author.id),
                                            imageLoader = remoteImageLoader,
                                            contentDescription = author.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(24.dp))
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = author.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Text(
                                                text = pluralStringResource(
                                                    R.plurals.abs_author_books_count,
                                                    author.numBooks,
                                                    author.numBooks
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                AudiobookshelfTab.PINNED -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.abs_cache_meter,
                                    ServiceQuotaMonitor.formatBytes(state.cacheStats.usedBytes),
                                    ServiceQuotaMonitor.formatBytes(state.cacheStats.capBytes)
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.pinnedBooks.isNotEmpty()) {
                                TextButton(
                                    onClick = { showClearCacheConfirm = true },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.abs_btn_clear_cache))
                                }
                            }
                        }
                        if (state.pinnedBooks.isEmpty()) {
                            AbsEmptyHint(stringResource(R.string.abs_empty_pinned))
                        } else {
                            LazyColumn(
                                contentPadding = PaddingValues(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(state.pinnedBooks, key = { it.itemId }) { entity ->
                                    AbsPinnedBookCard(
                                        entity = entity,
                                        remoteImageLoader = remoteImageLoader,
                                        onOpen = { viewModel.openPinnedBookDetail(entity) },
                                        onUnpin = { viewModel.unpinBook(entity.itemId, entity.title) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    state.selectedBook?.let { book ->
        val isPinned = book.id in state.pinnedBooks.map { it.itemId }.toSet()
        val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = viewModel::dismissBookDetail,
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    AsyncImage(
                        model = AudiobookshelfUriCodec.buildItemCoverUri(book.id, width = 320),
                        imageLoader = remoteImageLoader,
                        contentDescription = book.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(96.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        if (book.authorName.isNotBlank()) {
                            Text(
                                text = book.authorName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (book.narratorName.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.abs_narrator_label, book.narratorName),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (book.seriesName.isNotBlank()) {
                            Text(
                                text = if (book.seriesSequence.isNotBlank()) {
                                    stringResource(R.string.abs_series_badge, book.seriesName, book.seriesSequence)
                                } else {
                                    stringResource(R.string.abs_series_badge_no_seq, book.seriesName)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (state.selectedBookSmartRewindSec > 0) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(
                                R.string.abs_smart_rewind_banner,
                                state.selectedBookSmartRewindSec
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { viewModel.playBook(book) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Text(stringResource(R.string.abs_btn_listen), modifier = Modifier.padding(start = 4.dp))
                    }
                    OutlinedButton(
                        onClick = {
                            if (isPinned) viewModel.unpinBook(book.id, book.title)
                            else viewModel.pinBookOffline(book)
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            if (isPinned) Icons.Rounded.OfflinePin else Icons.Rounded.DownloadForOffline,
                            contentDescription = null
                        )
                        Text(
                            text = stringResource(
                                if (isPinned) R.string.abs_btn_unpin_offline else R.string.abs_btn_pin_offline
                            ),
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.syncBookNow(book) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null)
                        Text(stringResource(R.string.abs_btn_sync_now), modifier = Modifier.padding(start = 4.dp))
                    }
                    val finished = book.progress?.isFinished == true
                    TextButton(
                        onClick = { viewModel.markBookFinished(book, !finished) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                if (finished) R.string.abs_btn_mark_unfinished else R.string.abs_btn_mark_finished
                            )
                        )
                    }
                }

                Text(
                    text = stringResource(
                        R.string.abs_speed_label,
                        String.format(Locale.US, "%.2f", state.selectedBookSpeed).trimEnd('0').trimEnd('.')
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0.8f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f).forEach { speed ->
                        FilterChip(
                            selected = kotlin.math.abs(state.selectedBookSpeed - speed) < 0.04f,
                            onClick = { viewModel.setBookSpeed(book, speed) },
                            label = {
                                Text(
                                    String.format(Locale.US, "%sx", speed.toString().trimEnd('0').trimEnd('.'))
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.abs_sleep_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = false,
                        onClick = { viewModel.setSleepTimerMinutes(null) },
                        label = { Text(stringResource(R.string.abs_sleep_off)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    listOf(15, 30, 60).forEach { min ->
                        FilterChip(
                            selected = false,
                            onClick = { viewModel.setSleepTimerMinutes(min) },
                            label = { Text(stringResource(R.string.abs_sleep_chip, min)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.abs_bookmarks_count,
                            state.selectedBookBookmarks.size,
                            state.selectedBookBookmarks.size
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(
                        onClick = {
                            bookmarkLabelDraft = ""
                            showAddBookmarkDialog = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = null)
                        Text(stringResource(R.string.abs_bookmarks_add_btn), modifier = Modifier.padding(start = 4.dp))
                    }
                }
                if (state.selectedBookBookmarks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.abs_bookmarks_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.selectedBookBookmarks.forEach { bm ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.playBook(book, explicitGlobalPositionMs = bm.positionMs) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(bm.label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    formatAbsDuration(bm.positionMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { viewModel.deleteBookmark(book, bm) }) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(R.string.abs_bookmarks_delete_cd)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider()

                Text(
                    text = pluralStringResource(
                        R.plurals.abs_chapters_count,
                        book.chapters.size,
                        book.chapters.size
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (book.chapters.isEmpty()) {
                    Text(
                        text = stringResource(R.string.abs_chapters_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    book.chapters.forEach { ch ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.jumpToChapter(book, ch) }
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = ch.title,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = formatAbsDuration(ch.startMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddBookmarkDialog) {
        val targetBook = state.selectedBook
        if (targetBook != null) {
            AlertDialog(
                onDismissRequest = { showAddBookmarkDialog = false },
                title = { Text(stringResource(R.string.abs_bookmarks_dialog_title)) },
                text = {
                    OutlinedTextField(
                        value = bookmarkLabelDraft,
                        onValueChange = { bookmarkLabelDraft = it },
                        label = { Text(stringResource(R.string.abs_bookmarks_dialog_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.addBookmark(targetBook, bookmarkLabelDraft)
                            showAddBookmarkDialog = false
                        }
                    ) {
                        Text(stringResource(R.string.abs_btn_save))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showAddBookmarkDialog = false }) {
                        Text(stringResource(R.string.abs_btn_close))
                    }
                }
            )
        }
    }

    if (showClearCacheConfirm) {
        AlertDialog(
            onDismissRequest = { showClearCacheConfirm = false },
            title = { Text(stringResource(R.string.abs_dlg_clear_cache_title)) },
            text = { Text(stringResource(R.string.abs_dlg_clear_cache_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showClearCacheConfirm = false
                        viewModel.clearPinnedCache()
                    }
                ) {
                    Text(stringResource(R.string.abs_btn_clear_cache))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheConfirm = false }) {
                    Text(stringResource(R.string.abs_btn_close))
                }
            }
        )
    }
}

@Composable
private fun AbsBookCard(
    book: AudiobookshelfBookItem,
    isPinned: Boolean,
    remoteImageLoader: ImageLoader,
    onClick: () -> Unit,
    onPlayClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = AudiobookshelfUriCodec.buildItemCoverUri(book.id, width = 200),
                imageLoader = remoteImageLoader,
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(64.dp)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(8.dp))
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = book.authorName.ifBlank { stringResource(R.string.abs_author_unknown) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (book.narratorName.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.abs_narrator_label, book.narratorName),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (book.seriesName.isNotBlank()) {
                    Text(
                        text = if (book.seriesSequence.isNotBlank()) {
                            stringResource(R.string.abs_series_badge, book.seriesName, book.seriesSequence)
                        } else {
                            stringResource(R.string.abs_series_badge_no_seq, book.seriesName)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val frac = book.progressFraction
                if (frac > 0f) {
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = if (book.progress?.isFinished == true) {
                            stringResource(R.string.abs_progress_finished)
                        } else {
                            stringResource(R.string.abs_progress_pct, (frac * 100).toInt())
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isPinned || book.numAudioFiles > 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isPinned) {
                            Text(
                                text = stringResource(R.string.abs_badge_pinned),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (book.numAudioFiles > 1) {
                            Text(
                                text = stringResource(R.string.abs_badge_multi_file, book.numAudioFiles),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onPlayClick) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.abs_btn_listen))
            }
        }
    }
}

@Composable
private fun AbsPinnedBookCard(
    entity: AudiobookshelfPinnedBookEntity,
    remoteImageLoader: ImageLoader,
    onOpen: () -> Unit,
    onUnpin: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = AudiobookshelfUriCodec.buildItemCoverUri(entity.itemId, width = 200),
                imageLoader = remoteImageLoader,
                contentDescription = entity.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(8.dp))
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = entity.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${entity.authorName.ifBlank { stringResource(R.string.abs_author_unknown) }} • ${ServiceQuotaMonitor.formatBytes(entity.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onUnpin) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(R.string.abs_btn_unpin_offline)
                )
            }
        }
    }
}

@Composable
private fun AbsNotConfiguredCard(onOpenSettings: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                Icons.Rounded.MenuBook,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp)
            )
            Text(
                text = stringResource(R.string.abs_not_configured_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.abs_not_configured_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.abs_btn_configure))
            }
        }
    }
}

@Composable
private fun AbsEmptyHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatAbsDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(Locale.US, h, m, s)
    else "%d:%02d".format(Locale.US, m, s)
}
