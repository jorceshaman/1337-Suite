package com.danielsapps.suite1337.ui.explorer.viewers.text

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.texteditor.ExternalDiskChange
import com.danielsapps.suite1337.core.explorer.tools.DiffAlignedRow
import com.danielsapps.suite1337.core.explorer.tools.DiffRowKind
import com.danielsapps.suite1337.core.explorer.tools.InlineDiffSpan
import com.danielsapps.suite1337.core.explorer.tools.MyersDiffResult
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudFileVersion
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudNote
import com.danielsapps.suite1337.ui.components.SuiteSwitch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NextcloudNotesToolbar(
    activeNoteId: Long?,
    activeNoteFavorite: Boolean,
    pendingOfflineCount: Int,
    onOpenPicker: () -> Unit,
    onNewNote: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDeleteNote: () -> Unit,
    onSyncPending: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AssistChip(
                onClick = onOpenPicker,
                label = { Text(stringResource(R.string.nextcloud_notes_picker_btn)) },
                leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            AssistChip(
                onClick = onNewNote,
                label = { Text(stringResource(R.string.nextcloud_notes_new_btn)) },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            if (activeNoteId != null) {
                IconButton(onClick = onToggleFavorite, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(
                        imageVector = if (activeNoteFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                        contentDescription = stringResource(R.string.nextcloud_action_favorite_add),
                        tint = if (activeNoteFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDeleteNote, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.nextcloud_notes_delete_btn),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
            if (pendingOfflineCount > 0) {
                AssistChip(
                    onClick = onSyncPending,
                    label = {
                        Text(pluralStringResource(R.plurals.nextcloud_notes_pending_count, pendingOfflineCount, pendingOfflineCount))
                    },
                    leadingIcon = { Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun NextcloudNotesPickerSheet(
    notesList: List<NextcloudNote>,
    activeNoteId: Long?,
    onOpenNote: (Long) -> Unit,
    onNewNote: () -> Unit,
    onDismiss: () -> Unit
) {
    var noteSearch by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<String?>(null) }
    val categories = remember(notesList) {
        notesList.mapNotNull { it.category.trim().takeIf(String::isNotEmpty) }.distinct().sorted()
    }
    val filteredNotes = remember(notesList, noteSearch, selectedCategory) {
        val q = noteSearch.trim().lowercase()
        notesList.filter { note ->
            val catOk = selectedCategory == null || note.category.equals(selectedCategory, ignoreCase = true)
            val qOk = q.isEmpty() ||
                note.title.lowercase().contains(q) ||
                note.category.lowercase().contains(q) ||
                note.content.lowercase().contains(q)
            catOk && qOk
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.nextcloud_notes_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Button(onClick = onNewNote, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.nextcloud_notes_new_btn))
                }
            }
            OutlinedTextField(
                value = noteSearch,
                onValueChange = { noteSearch = it },
                label = { Text(stringResource(R.string.nextcloud_notes_search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (categories.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(
                        selected = selectedCategory == null,
                        onClick = { selectedCategory = null },
                        label = { Text(stringResource(R.string.nextcloud_notes_all_categories)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    categories.forEach { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(cat, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }
            if (filteredNotes.isEmpty()) {
                Text(
                    text = stringResource(R.string.nextcloud_notes_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(filteredNotes.size) { index ->
                        val note = filteredNotes[index]
                        Card(
                            onClick = { onOpenNote(note.id) },
                            colors = CardDefaults.cardColors(
                                containerColor = if (note.id == activeNoteId) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = note.title.ifBlank { stringResource(R.string.nextcloud_notes_title) },
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (note.favorite) {
                                        Icon(Icons.Rounded.Star, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                Text(
                                    text = if (note.hasPendingOfflineSave) stringResource(R.string.nextcloud_notes_pending_badge)
                                    else note.category.ifBlank { stringResource(R.string.nextcloud_notes_uncategorized) },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (note.hasPendingOfflineSave) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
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
internal fun NextcloudNewNoteDialog(onCreate: (String, String) -> Unit, onDismiss: () -> Unit) {
    var titleDraft by remember { mutableStateOf("") }
    var categoryDraft by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.nextcloud_notes_new_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = titleDraft, onValueChange = { titleDraft = it }, label = { Text(stringResource(R.string.nextcloud_notes_new_title_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = categoryDraft, onValueChange = { categoryDraft = it }, label = { Text(stringResource(R.string.nextcloud_notes_new_category_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(titleDraft, categoryDraft); onDismiss() }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.nextcloud_notes_create))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.doc_editor_action_cancel)) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NextcloudConflictDialog(
    onReload: () -> Unit,
    onSaveCopy: () -> Unit,
    onOverwrite: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.nextcloud_notes_conflict_title)) },
        text = { Text(stringResource(R.string.nextcloud_notes_conflict_body)) },
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onReload, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.nextcloud_notes_conflict_reload)) }
                OutlinedButton(onClick = onSaveCopy, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.nextcloud_notes_conflict_copy)) }
                Button(onClick = onOverwrite, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.nextcloud_notes_conflict_overwrite)) }
            }
        }
    )
}

@Composable
internal fun ExternalChangeAlertDialog(
    fileName: String,
    changeKind: ExternalDiskChange,
    onReload: () -> Unit,
    onKeepEdits: () -> Unit,
    onCompare: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onKeepEdits,
        title = { Text(stringResource(R.string.notepad_external_change_title)) },
        text = {
            Text(
                stringResource(
                    if (changeKind == ExternalDiskChange.DELETED) R.string.notepad_external_change_deleted_body
                    else R.string.notepad_external_change_body,
                    fileName
                )
            )
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (changeKind != ExternalDiskChange.DELETED) {
                    Button(onClick = onReload, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.notepad_external_reload))
                    }
                    OutlinedButton(onClick = onCompare, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.notepad_external_compare))
                    }
                }
                TextButton(onClick = onKeepEdits, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.notepad_external_keep))
                }
            }
        }
    )
}

@Composable
internal fun NextcloudVersionsCompareDialog(
    isLoading: Boolean,
    versions: List<NextcloudFileVersion>,
    onPick: (NextcloudFileVersion) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.diff_versions_title)) },
        text = {
            when {
                isLoading -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                    Text(stringResource(R.string.diff_versions_loading))
                }
                versions.isEmpty() -> Text(stringResource(R.string.diff_versions_empty))
                else -> LazyColumn(modifier = Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(versions.size) { idx ->
                        val ver = versions[idx]
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(ver) }
                        ) {
                            Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("v${ver.versionId}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(Formatter.formatShortFileSize(context, ver.sizeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.doc_editor_action_cancel)) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiffComparePane(
    leftLabel: String,
    rightLabel: String,
    result: MyersDiffResult,
    ignoreWhitespace: Boolean,
    changesOnly: Boolean,
    stackedLayout: Boolean,
    activeHunkIndex: Int,
    scrollRowIndex: Int?,
    scrollVersion: Int,
    isDark: Boolean,
    onToggleIgnoreWhitespace: (Boolean) -> Unit,
    onToggleChangesOnly: (Boolean) -> Unit,
    onToggleStacked: (Boolean) -> Unit,
    onPrevHunk: () -> Unit,
    onNextHunk: () -> Unit,
    onExit: () -> Unit
) {
    val diffListState = rememberLazyListState()
    val visibleRows = remember(result, changesOnly) {
        if (changesOnly) result.rows.filter { it.kind != DiffRowKind.UNCHANGED } else result.rows
    }
    LaunchedEffect(scrollVersion) {
        val targetRow = scrollRowIndex ?: return@LaunchedEffect
        val mappedIdx = visibleRows.indexOfFirst { it.rowIndex >= targetRow }.takeIf { it >= 0 } ?: 0
        if (visibleRows.isNotEmpty()) diffListState.scrollToItem(mappedIdx)
    }
    val addedBg = if (isDark) Color(0xFF173A26) else Color(0xFFDFF6E6)
    val deletedBg = if (isDark) Color(0xFF471E22) else Color(0xFFFBE1E3)
    val modifiedBg = if (isDark) Color(0xFF3E3114) else Color(0xFFFFF2CC)
    val modifiedHiBg = if (isDark) Color(0xFF705310) else Color(0xFFFFDF80)
    val neutralBg = MaterialTheme.colorScheme.surface

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (result.hasChanges) stringResource(R.string.diff_stats_summary, result.addedCount, result.deletedCount, result.modifiedCount)
                        else stringResource(R.string.diff_no_differences),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (result.hunkRowIndices.isNotEmpty()) {
                        IconButton(onClick = onPrevHunk) { Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(R.string.diff_prev_change_cd)) }
                        Text(stringResource(R.string.diff_hunk_counter, (activeHunkIndex + 1).coerceAtLeast(1), result.hunkRowIndices.size), style = MaterialTheme.typography.labelMedium)
                        IconButton(onClick = onNextHunk) { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.diff_next_change_cd)) }
                    }
                    TextButton(onClick = onExit, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.diff_exit_compare)) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.diff_toggle_ignore_ws), style = MaterialTheme.typography.labelSmall)
                        SuiteSwitch(checked = ignoreWhitespace, onCheckedChange = onToggleIgnoreWhitespace)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.diff_toggle_changes_only), style = MaterialTheme.typography.labelSmall)
                        SuiteSwitch(checked = changesOnly, onCheckedChange = onToggleChangesOnly)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.diff_toggle_stacked), style = MaterialTheme.typography.labelSmall)
                        SuiteSwitch(checked = stackedLayout, onCheckedChange = onToggleStacked)
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(leftLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(rightLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
        }
        HorizontalDivider()
        LazyColumn(state = diffListState, modifier = Modifier.fillMaxSize()) {
            items(visibleRows.size, key = { visibleRows[it].rowIndex }) { idx ->
                DiffRowItem(visibleRows[idx], stackedLayout, neutralBg, addedBg, deletedBg, modifiedBg, modifiedHiBg)
            }
        }
    }
}

@Composable
private fun DiffRowItem(row: DiffAlignedRow, stacked: Boolean, neutralBg: Color, addedBg: Color, deletedBg: Color, modifiedBg: Color, modifiedHiBg: Color) {
    val leftBg = when (row.kind) { DiffRowKind.DELETED -> deletedBg; DiffRowKind.MODIFIED -> modifiedBg; else -> neutralBg }
    val rightBg = when (row.kind) { DiffRowKind.ADDED -> addedBg; DiffRowKind.MODIFIED -> modifiedBg; else -> neutralBg }
    val leftText = remember(row.leftText, row.leftHighlights, modifiedHiBg) { buildDiffText(row.leftText, row.leftHighlights, modifiedHiBg) }
    val rightText = remember(row.rightText, row.rightHighlights, modifiedHiBg) { buildDiffText(row.rightText, row.rightHighlights, modifiedHiBg) }
    if (stacked) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (row.leftLineNumber != null) DiffCell(row.leftLineNumber, if (row.kind == DiffRowKind.DELETED || row.kind == DiffRowKind.MODIFIED) "-" else " ", leftText, leftBg, Modifier.fillMaxWidth())
            if (row.rightLineNumber != null && row.kind != DiffRowKind.UNCHANGED) DiffCell(row.rightLineNumber, "+", rightText, rightBg, Modifier.fillMaxWidth())
        }
    } else {
        Row(modifier = Modifier.fillMaxWidth()) {
            DiffCell(row.leftLineNumber, when (row.kind) { DiffRowKind.DELETED -> "-"; DiffRowKind.MODIFIED -> "~"; else -> " " }, leftText, leftBg, Modifier.weight(1f))
            Box(modifier = Modifier.width(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
            DiffCell(row.rightLineNumber, when (row.kind) { DiffRowKind.ADDED -> "+"; DiffRowKind.MODIFIED -> "~"; else -> " " }, rightText, rightBg, Modifier.weight(1f))
        }
    }
}

@Composable
private fun DiffCell(lineNum: Int?, prefix: String, text: AnnotatedString, bg: Color, modifier: Modifier) {
    Row(modifier = modifier.background(bg).padding(horizontal = 4.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(lineNum?.toString()?.padStart(3, ' ') ?: "   ", style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(prefix, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp), modifier = Modifier.weight(1f))
    }
}

private fun buildDiffText(raw: String, spans: List<InlineDiffSpan>, highlightBg: Color): AnnotatedString =
    if (spans.isEmpty()) AnnotatedString(raw) else buildAnnotatedString {
        append(raw)
        spans.forEach { s ->
            val st = s.start.coerceIn(0, raw.length)
            val en = s.endExclusive.coerceIn(st, raw.length)
            if (en > st) addStyle(SpanStyle(background = highlightBg), st, en)
        }
    }
