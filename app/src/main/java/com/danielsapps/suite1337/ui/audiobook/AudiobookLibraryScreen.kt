package com.danielsapps.suite1337.ui.audiobook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.audiobook.AudiobookShelfStatus
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip

@Composable
fun AudiobookLibraryScreen(
    viewModel: AudiobookLibraryViewModel,
    onOpenNowPlaying: () -> Unit,
    onBrowseFolders: () -> Unit,
    onOpenDrawer: (() -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.audiobook_library_title),
                onBack = onBack
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val tabs = AudiobookLibraryFilter.entries
            val selectedTabIdx = tabs.indexOf(state.filter).coerceIn(0, tabs.lastIndex)
            PrimaryTabRow(selectedTabIndex = selectedTabIdx) {
                tabs.forEach { tab ->
                    val label = when (tab) {
                        AudiobookLibraryFilter.ALL -> "${stringResource(R.string.audiobook_shelf_all)} (${state.allBooks.size})"
                        AudiobookLibraryFilter.NEW -> "${stringResource(R.string.audiobook_shelf_new)} (${state.newCount})"
                        AudiobookLibraryFilter.STARTED -> "${stringResource(R.string.audiobook_shelf_started)} (${state.startedCount})"
                        AudiobookLibraryFilter.FINISHED -> "${stringResource(R.string.audiobook_shelf_finished)} (${state.finishedCount})"
                    }
                    Tab(
                        selected = state.filter == tab,
                        onClick = { viewModel.selectFilter(tab) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        text = {
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            if (state.allBooks.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MenuBook,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(modifier = Modifier.size(12.dp))
                    Text(
                        text = stringResource(R.string.audiobook_empty_library),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.size(16.dp))
                    Button(
                        onClick = onBrowseFolders,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.audiobook_open_folder_btn))
                    }
                }
            } else if (state.visibleBooks.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.audiobook_empty_shelf),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(state.visibleBooks, key = { it.entity.bookKey }) { entry ->
                        AudiobookLibraryCard(
                            entry = entry,
                            onPlay = {
                                viewModel.playOrResume(entry)
                                onOpenNowPlaying()
                            },
                            onMarkFinished = { viewModel.markFinished(entry) },
                            onResetNew = { viewModel.resetToNew(entry) },
                            onOpenNotes = { viewModel.openCharacterNotes(entry) },
                            onRemove = { viewModel.removeBook(entry) }
                        )
                    }
                }
            }
        }
    }

    state.selectedBookForNotes?.let { bookEntry ->
        CharacterGlossarySheet(
            bookTitle = bookEntry.entity.displayTitle,
            notes = state.selectedBookNotes,
            currentPositionMs = bookEntry.entity.globalPositionMs,
            onSaveNote = viewModel::saveCharacterNote,
            onDeleteNote = viewModel::deleteCharacterNote,
            onJumpToTimestamp = { ts ->
                viewModel.jumpToNoteTimestamp(bookEntry, ts)
                viewModel.closeCharacterNotes()
                onOpenNowPlaying()
            },
            onDismiss = viewModel::closeCharacterNotes
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudiobookLibraryCard(
    entry: AudiobookLibraryEntry,
    onPlay: () -> Unit,
    onMarkFinished: () -> Unit,
    onResetNew: () -> Unit,
    onOpenNotes: () -> Unit,
    onRemove: () -> Unit
) {
    val pct = (entry.progressFraction * 100f).toInt().coerceIn(0, 100)
    val statusBadge = when (entry.shelfStatus) {
        AudiobookShelfStatus.NEW -> stringResource(R.string.audiobook_shelf_new)
        AudiobookShelfStatus.STARTED -> stringResource(R.string.audiobook_shelf_started)
        AudiobookShelfStatus.FINISHED -> stringResource(R.string.audiobook_shelf_finished)
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.entity.displayTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.audiobook_tracks_count,
                            entry.timeline.tracks.size,
                            entry.timeline.tracks.size
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusBadgeChip(text = statusBadge)
            }

            if (entry.timeline.totalDurationMs > 0L) {
                LinearProgressIndicator(
                    progress = { entry.progressFraction },
                    modifier = Modifier.fillMaxWidth()
                )
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(
                                R.string.audiobook_book_progress_label,
                                formatAudiobookClock(entry.entity.globalPositionMs),
                                formatAudiobookClock(entry.timeline.totalDurationMs),
                                pct
                            ),
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            text = stringResource(
                                R.string.audiobook_remaining_label,
                                formatAudiobookClock(entry.remainingMs)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(onClick = onPlay, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(
                        stringResource(
                            if (entry.shelfStatus == AudiobookShelfStatus.STARTED) R.string.audiobook_action_resume
                            else R.string.audiobook_action_play
                        )
                    )
                }
                if (entry.shelfStatus != AudiobookShelfStatus.FINISHED) {
                    OutlinedButton(onClick = onMarkFinished, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.audiobook_action_mark_finished))
                    }
                } else {
                    OutlinedButton(onClick = onResetNew, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Replay, contentDescription = null)
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.audiobook_action_reset_new))
                    }
                }
                TextButton(onClick = onOpenNotes, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.MenuBook, contentDescription = null)
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    val noteLabel = if (entry.noteCount > 0) {
                        "${stringResource(R.string.audiobook_action_characters)} (${entry.noteCount})"
                    } else {
                        stringResource(R.string.audiobook_action_characters)
                    }
                    Text(noteLabel)
                }
                IconButton(onClick = onRemove, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.audiobook_action_remove_book)
                    )
                }
            }
        }
    }
}
