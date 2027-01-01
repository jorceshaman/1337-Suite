package com.danielsapps.suite1337.ui.explorer.viewers.text

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.texteditor.CaretMoveDirection
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLexerAndFoldingEngine
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSearchHit
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadSearchMode
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadTabRecord
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadWorkspaceState
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.explorer.viewers.SyntaxHighlighter
import com.danielsapps.suite1337.ui.explorer.viewers.SyntaxPalette
import com.danielsapps.suite1337.ui.explorer.viewers.TextCodeEditorUiState
import com.danielsapps.suite1337.ui.explorer.viewers.TextCodeEditorViewModel
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun NotepadTabStrip(
    workspace: NotepadWorkspaceState,
    onSelectTab: (String) -> Unit,
    onNewScratchpad: () -> Unit,
    onCloseTab: (String) -> Unit,
    onTogglePin: (String) -> Unit,
    onCloseOthers: (String) -> Unit,
    onCloseRight: (String) -> Unit,
    onCloseUnmodified: () -> Unit,
    onMoveToSplit: (String) -> Unit,
    onCloneToSplit: (String) -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(workspace.tabs, key = { it.tabId }) { tab ->
                    TabChipItem(
                        tab = tab,
                        isActive = tab.tabId == workspace.activeTabId,
                        onSelect = { onSelectTab(tab.tabId) },
                        onClose = { onCloseTab(tab.tabId) },
                        onTogglePin = { onTogglePin(tab.tabId) },
                        onCloseOthers = { onCloseOthers(tab.tabId) },
                        onCloseRight = { onCloseRight(tab.tabId) },
                        onCloseUnmodified = onCloseUnmodified,
                        onMoveToSplit = { onMoveToSplit(tab.tabId) },
                        onCloneToSplit = { onCloneToSplit(tab.tabId) }
                    )
                }
            }
            IconButton(onClick = onNewScratchpad, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.notepad_new_tab))
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun TabChipItem(
    tab: NotepadTabRecord,
    isActive: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onTogglePin: () -> Unit,
    onCloseOthers: () -> Unit,
    onCloseRight: () -> Unit,
    onCloseUnmodified: () -> Unit,
    onMoveToSplit: () -> Unit,
    onCloneToSplit: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Surface(
            color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .heightIn(min = 40.dp)
                .pointerInput(Unit) { detectTapGestures(onTap = { onSelect() }, onLongPress = { menuOpen = true }) }
        ) {
            Row(modifier = Modifier.padding(start = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (tab.isPinned) {
                    Icon(Icons.Rounded.PushPin, contentDescription = null, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Text(
                    text = if (tab.isDirty) "${tab.title} *" else tab.title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 150.dp)
                )
                if (!tab.isPinned) {
                    IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.notepad_tab_close), modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text(stringResource(if (tab.isPinned) R.string.notepad_tab_unpin else R.string.notepad_tab_pin)) }, onClick = { menuOpen = false; onTogglePin() })
            DropdownMenuItem(text = { Text(stringResource(R.string.notepad_tab_move_split)) }, onClick = { menuOpen = false; onMoveToSplit() })
            DropdownMenuItem(text = { Text(stringResource(R.string.notepad_tab_clone_split)) }, onClick = { menuOpen = false; onCloneToSplit() })
            HorizontalDivider()
            DropdownMenuItem(text = { Text(stringResource(R.string.notepad_tab_close_others)) }, onClick = { menuOpen = false; onCloseOthers() })
            DropdownMenuItem(text = { Text(stringResource(R.string.notepad_tab_close_right)) }, onClick = { menuOpen = false; onCloseRight() })
            DropdownMenuItem(text = { Text(stringResource(R.string.notepad_tab_close_unmodified)) }, onClick = { menuOpen = false; onCloseUnmodified() })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NotepadSearchReplaceBar(
    state: TextCodeEditorUiState,
    viewModel: TextCodeEditorViewModel,
    palette: SyntaxPalette
) {
    val context = LocalContext.current
    var markSlot by remember { mutableIntStateOf(1) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = viewModel::updateSearchQuery,
                    label = { Text(stringResource(R.string.doc_editor_find_label)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = { viewModel.runSearch(allOpenTabs = false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.doc_editor_action_find))
                }
            }
            if (!state.isReadOnly) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = state.replaceQuery,
                        onValueChange = viewModel::updateReplaceQuery,
                        label = { Text(stringResource(R.string.doc_editor_replace_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = viewModel::replaceActiveMatch, enabled = state.searchHits.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.doc_editor_action_replace_one))
                    }
                    OutlinedButton(onClick = viewModel::replaceAllMatches, enabled = state.searchQuery.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.doc_editor_action_replace_all))
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    NotepadSearchMode.NORMAL to R.string.notepad_search_mode_normal,
                    NotepadSearchMode.EXTENDED to R.string.notepad_search_mode_extended,
                    NotepadSearchMode.REGEX to R.string.notepad_search_mode_regex
                ).forEach { (mode, labelRes) ->
                    FilterChip(selected = state.searchMode == mode, onClick = { viewModel.setSearchMode(mode) }, label = { Text(stringResource(labelRes)) })
                }
                FilterChip(selected = state.caseSensitive, onClick = viewModel::toggleCaseSensitive, label = { Text(stringResource(R.string.doc_editor_chip_case_sensitive)) })
                FilterChip(selected = state.wholeWord, onClick = viewModel::toggleWholeWord, label = { Text(stringResource(R.string.notepad_search_whole_word)) })
                FilterChip(selected = state.wrapAround, onClick = viewModel::toggleWrapAround, label = { Text(stringResource(R.string.notepad_search_wrap)) })
                if (state.searchMode == NotepadSearchMode.REGEX) {
                    FilterChip(selected = state.dotMatchesNewline, onClick = viewModel::toggleDotMatchesNewline, label = { Text(stringResource(R.string.notepad_search_dot_nl)) })
                }
                FilterChip(selected = state.inSelectionOnly, onClick = viewModel::toggleInSelectionOnly, label = { Text(stringResource(R.string.notepad_search_in_selection)) })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = viewModel::countMatches, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_search_count)) }
                OutlinedButton(onClick = { viewModel.runSearch(allOpenTabs = true) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_search_all_tabs)) }
                OutlinedButton(onClick = { viewModel.markAllStyleSlot(markSlot) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.notepad_mark_all) + " #$markSlot")
                }
                (1..5).forEach { slot ->
                    Surface(
                        onClick = { markSlot = slot },
                        color = palette.colorForStyleMarkSlot(slot).copy(alpha = if (markSlot == slot) 0.9f else 0.4f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.heightIn(min = 36.dp).widthIn(min = 36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                            Text("$slot", style = MaterialTheme.typography.labelSmall, fontWeight = if (markSlot == slot) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
                if (state.styleMarks.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            val text = viewModel.extractAllMarkedText()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("marked", text))
                            viewModel.showStatusRes(R.string.notepad_copied_to_clipboard)
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.notepad_mark_copy_all)) }
                    TextButton(onClick = viewModel::clearAllStyleMarks, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.notepad_mark_clear_all))
                    }
                }
                if (state.searchHits.isNotEmpty()) {
                    IconButton(onClick = viewModel::prevMatch) { Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(R.string.doc_editor_cd_prev_match)) }
                    IconButton(onClick = viewModel::nextMatch) { Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.doc_editor_cd_next_match)) }
                    Text("${state.activeMatchIndex + 1} / ${state.searchHits.size}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.CenterVertically))
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
internal fun SearchResultsPanel(
    hits: List<NotepadSearchHit>,
    activeIndex: Int,
    onJump: (Int) -> Unit,
    onClear: () -> Unit,
    onPreviewBatchReplace: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth().heightIn(max = 180.dp)) {
        Column {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.notepad_search_results_title, hits.size), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (hits.any { !it.path.isNullOrBlank() }) {
                    TextButton(onClick = onPreviewBatchReplace, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.notepad_fif_preview_replace_btn))
                    }
                }
                TextButton(onClick = onClear, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_search_results_clear)) }
            }
            HorizontalDivider()
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                items(hits.size) { idx ->
                    val hit = hits[idx]
                    val bg = if (idx == activeIndex) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else Color.Transparent
                    Row(
                        modifier = Modifier.fillMaxWidth().background(bg).clickable { onJump(idx) }.padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("${hit.fileLabel}:${hit.lineIndex + 1}:${hit.column + 1}", style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.primary)
                        Text(hit.lineSnippet, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
internal fun CoderExtraKeysBar(
    state: TextCodeEditorUiState,
    onToggleMultiCaret: () -> Unit,
    onToggleColumnBlock: () -> Unit,
    onOpenColumnEditor: () -> Unit,
    onOpenMacros: () -> Unit,
    onInsertTab: () -> Unit,
    onInsertSnippet: (String) -> Unit,
    onToggleComment: () -> Unit,
    onJumpBrace: () -> Unit,
    onAddCaretBelow: () -> Unit,
    onNextOccurrence: () -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            item { FilterChip(selected = state.multiCaretMode || state.carets.size > 1, onClick = onToggleMultiCaret, label = { Text(stringResource(R.string.notepad_bar_multi_caret)) }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { FilterChip(selected = state.columnBlockMode, onClick = onToggleColumnBlock, label = { Text(stringResource(R.string.notepad_bar_column_block)) }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = onOpenColumnEditor, label = { Text(stringResource(R.string.notepad_bar_column_editor)) }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = onOpenMacros, label = { Text(if (state.isRecordingMacro) "● REC (${state.recordedMacroStepCount})" else stringResource(R.string.notepad_bar_macro)) }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = onInsertTab, label = { Text("Tab") }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = { onInsertSnippet("{}") }, label = { Text("{}") }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = { onInsertSnippet("[]") }, label = { Text("[]") }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = { onInsertSnippet("()") }, label = { Text("()") }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = onToggleComment, label = { Text(stringResource(R.string.notepad_bar_comment)) }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = onJumpBrace, label = { Text(stringResource(R.string.notepad_bar_jump_brace)) }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = onAddCaretBelow, label = { Text(stringResource(R.string.notepad_bar_add_caret_down)) }, modifier = Modifier.heightIn(min = 48.dp)) }
            item { AssistChip(onClick = onNextOccurrence, label = { Text(stringResource(R.string.notepad_bar_next_occurrence)) }, modifier = Modifier.heightIn(min = 48.dp)) }
        }
    }
}

@Composable
internal fun NotepadStatusBar(
    state: TextCodeEditorUiState,
    viewModel: TextCodeEditorViewModel,
    onOpenEncodingSheet: () -> Unit,
    onOpenLanguagePicker: () -> Unit
) {
    val context = LocalContext.current
    val caret = state.primaryCaret
    val lnCol = remember(caret.head, state.bufferVersion) {
        viewModel.activeBuffer?.offsetToLineCol(caret.head)
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().clickable { onOpenEncodingSheet() }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(
                    R.string.notepad_status_bar_fmt,
                    (lnCol?.line ?: 0) + 1,
                    (lnCol?.col ?: 0) + 1,
                    state.selectionLength,
                    state.lineCount,
                    Formatter.formatShortFileSize(context, state.fileSizeBytes),
                    stringResource(state.lineEnding.labelRes),
                    state.charsetName,
                    state.language.displayName
                ),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            StatusBadgeChip(text = state.language.displayName, maxLines = 1, modifier = Modifier.clickable { onOpenLanguagePicker() })
        }
    }
}

@Composable
internal fun NotepadSplitViewportHost(
    state: TextCodeEditorUiState,
    viewModel: TextCodeEditorViewModel,
    palette: SyntaxPalette,
    isDark: Boolean,
    onOpenColumnEditor: () -> Unit,
    onSaveShortcut: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ws = state.workspace
    val primaryListState = rememberLazyListState()
    val secondaryListState = rememberLazyListState()
    val primaryHScroll = rememberScrollState()
    val secondaryHScroll = rememberScrollState()

    LaunchedEffect(state.scrollRequestVersion) {
        val targetLine = state.scrollRequestLine ?: return@LaunchedEffect
        val visIdx = if (state.visibleLineMap.isNotEmpty()) {
            state.visibleLineMap.indexOfFirst { it >= targetLine }.takeIf { it >= 0 } ?: 0
        } else targetLine
        primaryListState.scrollToItem(visIdx.coerceAtLeast(0))
    }

    LaunchedEffect(ws.splitSyncVertical, ws.isSplitActive) {
        if (!ws.splitSyncVertical || !ws.isSplitActive) return@LaunchedEffect
        snapshotFlow { primaryListState.firstVisibleItemIndex to primaryListState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (idx, off) ->
                if (!secondaryListState.isScrollInProgress) {
                    runCatching { secondaryListState.scrollToItem(idx, off) }
                }
            }
    }
    LaunchedEffect(ws.splitSyncHorizontal, ws.isSplitActive) {
        if (!ws.splitSyncHorizontal || !ws.isSplitActive) return@LaunchedEffect
        snapshotFlow { primaryHScroll.value }.distinctUntilChanged().collect { v ->
            if (!secondaryHScroll.isScrollInProgress) runCatching { secondaryHScroll.scrollTo(v) }
        }
    }

    val keyHandlerModifier = Modifier.onPreviewKeyEvent { ev ->
        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when {
            ev.isCtrlPressed && ev.key == Key.D -> { viewModel.selectNextOccurrence(); true }
            ev.isCtrlPressed && ev.key == Key.Slash -> { viewModel.toggleLineComment(); true }
            ev.isCtrlPressed && ev.key == Key.F -> { viewModel.toggleSearchBar(); true }
            ev.isCtrlPressed && ev.key == Key.S -> { onSaveShortcut(); true }
            ev.isCtrlPressed && ev.key == Key.Z -> { viewModel.undo(); true }
            ev.isCtrlPressed && ev.key == Key.Y -> { viewModel.redo(); true }
            ev.isAltPressed && ev.key == Key.C -> { onOpenColumnEditor(); true }
            ev.isAltPressed && ev.isShiftPressed && ev.key == Key.DirectionDown -> { viewModel.addCaretBelow(); true }
            ev.isAltPressed && ev.isShiftPressed && ev.key == Key.DirectionUp -> { viewModel.addCaretAbove(); true }
            ev.key == Key.DirectionLeft && state.multiCaretMode -> { viewModel.moveCarets(CaretMoveDirection.LEFT, ev.isShiftPressed); true }
            ev.key == Key.DirectionRight && state.multiCaretMode -> { viewModel.moveCarets(CaretMoveDirection.RIGHT, ev.isShiftPressed); true }
            else -> false
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(modifier = modifier.then(keyHandlerModifier)) {
            if (ws.isSplitActive) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = ws.splitSyncVertical, onClick = { viewModel.updateSplitOptions(!ws.splitSyncVertical, ws.splitSyncHorizontal, ws.splitDiffHighlight) }, label = { Text(stringResource(R.string.notepad_split_sync_v)) })
                        FilterChip(selected = ws.splitDiffHighlight, onClick = { viewModel.updateSplitOptions(ws.splitSyncVertical, ws.splitSyncHorizontal, !ws.splitDiffHighlight) }, label = { Text(stringResource(R.string.notepad_split_diff)) })
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = viewModel::closeSplitPane, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_split_close)) }
                    }
                }
                HorizontalDivider()
            }
            if (ws.isSplitActive && ws.splitDiffHighlight && state.splitDiffResult != null) {
                DiffComparePane(
                    leftLabel = ws.activeTab?.title.orEmpty(),
                    rightLabel = ws.secondaryTab?.title.orEmpty(),
                    result = state.splitDiffResult,
                    ignoreWhitespace = false,
                    changesOnly = false,
                    stackedLayout = false,
                    activeHunkIndex = 0,
                    scrollRowIndex = null,
                    scrollVersion = 0,
                    isDark = isDark,
                    onToggleIgnoreWhitespace = {},
                    onToggleChangesOnly = {},
                    onToggleStacked = {},
                    onPrevHunk = {},
                    onNextHunk = {},
                    onExit = { viewModel.updateSplitOptions(ws.splitSyncVertical, ws.splitSyncHorizontal, false) }
                )
            } else if (ws.isSplitActive) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val sideBySide = maxWidth >= 600.dp
                    if (sideBySide) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            EditorViewportPane(state, viewModel, palette, primaryListState, primaryHScroll, Modifier.weight(1f).fillMaxHeight())
                            Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                            SecondaryReadOnlyPane(viewModel, palette, secondaryListState, secondaryHScroll, state.wordWrap, Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(modifier = Modifier.fillMaxSize()) {
                            EditorViewportPane(state, viewModel, palette, primaryListState, primaryHScroll, Modifier.weight(1f).fillMaxWidth())
                            HorizontalDivider()
                            SecondaryReadOnlyPane(viewModel, palette, secondaryListState, secondaryHScroll, state.wordWrap, Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                }
            } else {
                EditorViewportPane(state, viewModel, palette, primaryListState, primaryHScroll, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun EditorViewportPane(
    state: TextCodeEditorUiState,
    viewModel: TextCodeEditorViewModel,
    palette: SyntaxPalette,
    listState: androidx.compose.foundation.lazy.LazyListState,
    hScroll: androidx.compose.foundation.ScrollState,
    modifier: Modifier
) {
    val visibleCount = if (state.visibleLineMap.isNotEmpty()) state.visibleLineMap.size else state.lineCount
    val foldStarts = remember(state.foldRegions) { state.foldRegions.mapTo(HashSet()) { it.startLine } }
    val hitsByLine = remember(state.searchHits) { state.searchHits.groupBy { it.lineIndex } }
    val activeHit = state.searchHits.getOrNull(state.activeMatchIndex)
    val rowModifier = if (state.wordWrap) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().horizontalScroll(hScroll)

    Column(modifier = modifier) {
        if (state.language.isDelimitedTable && state.csvHeaders.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                LazyRow(contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(stringResource(R.string.notepad_csv_header_prefix), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold) }
                    items(state.csvHeaders.size) { idx ->
                        Text(
                            text = "${idx + 1}:${state.csvHeaders[idx]}",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.rainbowCsvColors[idx % palette.rainbowCsvColors.size],
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            HorizontalDivider()
        }
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(vertical = 4.dp)) {
                items(count = visibleCount, key = { v -> "${state.bufferVersion}_${if (state.visibleLineMap.isNotEmpty()) state.visibleLineMap[v] else v}" }) { vIdx ->
                    val logicalLine = if (state.visibleLineMap.isNotEmpty()) state.visibleLineMap[vIdx] else vIdx
                    val rawLine = viewModel.readLineText(logicalLine)
                    val lineStart = viewModel.getLineStartOffset(logicalLine)
                    val displayLine = if (state.showAllCharacters) {
                        val vw = NotepadLexerAndFoldingEngine.formatVisibleWhitespace(rawLine, state.lineEnding, logicalLine < state.lineCount - 1)
                        if (vw.eolBadge != null) "${vw.text} [${vw.eolBadge}]" else vw.text
                    } else rawLine
                    val lineHits = hitsByLine[logicalLine].orEmpty().map {
                        (it.startOffset - lineStart).coerceAtLeast(0) until (it.endOffset - lineStart).coerceAtLeast(0)
                    }
                    val activeRange = activeHit?.takeIf { it.lineIndex == logicalLine }?.let {
                        (it.startOffset - lineStart).coerceAtLeast(0) until (it.endOffset - lineStart).coerceAtLeast(0)
                    }
                    val braceRanges = state.activePairMatch?.let { pm ->
                        buildList {
                            if (pm.openOffset in lineStart..(lineStart + rawLine.length)) add((pm.openOffset - lineStart) until (pm.openOffset - lineStart + pm.openLength))
                            if (pm.closeOffset in lineStart..(lineStart + rawLine.length)) add((pm.closeOffset - lineStart) until (pm.closeOffset - lineStart + pm.closeLength))
                        }
                    }.orEmpty()
                    val annotated = remember(displayLine, state.language, palette, lineHits, activeRange, state.styleMarks, braceRanges) {
                        SyntaxHighlighter.highlightNotepadLine(displayLine, state.language, palette, lineStart, lineHits, activeRange, state.styleMarks, braceRanges)
                    }
                    val isBookmarked = logicalLine in state.bookmarks
                    val isFoldable = logicalLine in foldStarts
                    val isFolded = logicalLine in state.foldedStartLines

                    Row(
                        modifier = rowModifier
                            .background(if (isBookmarked) palette.braceMatchBackground.copy(alpha = 0.2f) else Color.Transparent)
                            .clickable { viewModel.startEditingLine(logicalLine) }
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        if (state.showLineNumbers) {
                            Text(
                                text = if (isBookmarked) "●" else " ",
                                style = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.primary),
                                modifier = Modifier.width(14.dp).clickable { viewModel.toggleBookmark(logicalLine) }
                            )
                            Text(
                                text = (logicalLine + 1).toString(),
                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)),
                                modifier = Modifier.widthIn(min = 38.dp).clickable { viewModel.toggleBookmark(logicalLine) }.padding(end = 4.dp)
                            )
                            Text(
                                text = if (isFoldable) (if (isFolded) "+" else "-") else " ",
                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary),
                                modifier = Modifier.width(14.dp).clickable(enabled = isFoldable) { viewModel.toggleFoldAtLine(logicalLine) }
                            )
                        }
                        Text(
                            text = annotated,
                            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp),
                            softWrap = state.wordWrap,
                            modifier = if (state.wordWrap) Modifier.weight(1f) else Modifier
                        )
                    }
                }
            }
            if (state.showMinimap) {
                DocumentMinimap(
                    lineCount = state.lineCount,
                    bookmarks = state.bookmarks,
                    firstVisibleLine = listState.firstVisibleItemIndex,
                    onJumpToLine = { viewModel.jumpToLine(it + 1) },
                    modifier = Modifier.width(36.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow)
                )
            }
        }
    }
}

@Composable
private fun SecondaryReadOnlyPane(
    viewModel: TextCodeEditorViewModel,
    palette: SyntaxPalette,
    listState: androidx.compose.foundation.lazy.LazyListState,
    hScroll: androidx.compose.foundation.ScrollState,
    wordWrap: Boolean,
    modifier: Modifier
) {
    val count = viewModel.getSecondaryLineCount()
    val rowMod = if (wordWrap) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().horizontalScroll(hScroll)
    LazyColumn(state = listState, modifier = modifier, contentPadding = PaddingValues(vertical = 4.dp)) {
        items(count = count) { line ->
            val txt = viewModel.getSecondaryLineText(line)
            Row(modifier = rowMod.padding(horizontal = 6.dp, vertical = 1.dp)) {
                Text("${line + 1}", style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant), modifier = Modifier.widthIn(min = 34.dp).padding(end = 6.dp))
                Text(txt, style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, color = palette.defaultText), softWrap = wordWrap)
            }
        }
    }
}

@Composable
private fun DocumentMinimap(
    lineCount: Int,
    bookmarks: Set<Int>,
    firstVisibleLine: Int,
    onJumpToLine: (Int) -> Unit,
    modifier: Modifier
) {
    val barColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
    val viewportColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    val markColor = MaterialTheme.colorScheme.primary
    Canvas(
        modifier = modifier.pointerInput(lineCount) {
            detectTapGestures { offset ->
                if (size.height > 0 && lineCount > 0) {
                    val target = ((offset.y / size.height) * lineCount).toInt().coerceIn(0, lineCount - 1)
                    onJumpToLine(target)
                }
            }
        }
    ) {
        if (lineCount <= 0) return@Canvas
        val step = (size.height / lineCount.toFloat()).coerceAtLeast(1f)
        val viewportY = (firstVisibleLine.toFloat() / lineCount) * size.height
        val viewportH = (40f / lineCount * size.height).coerceIn(14f, size.height)
        drawRect(color = viewportColor, topLeft = Offset(0f, viewportY), size = Size(size.width, viewportH))
        var y = 0f
        while (y < size.height) {
            drawLine(barColor, Offset(4f, y), Offset(size.width - 4f, y), strokeWidth = 1.5f)
            y += (step * 4f).coerceAtLeast(4f)
        }
        bookmarks.forEach { line ->
            val by = (line.toFloat() / lineCount) * size.height
            drawRect(color = markColor, topLeft = Offset(0f, by), size = Size(size.width, 3f))
        }
    }
}
