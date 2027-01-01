package com.danielsapps.suite1337.ui.explorer.viewers

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.WrapText
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SaveAs
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.texteditor.ExternalDiskChange
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.explorer.viewers.text.BatchReplacePreviewDialog
import com.danielsapps.suite1337.ui.explorer.viewers.text.CoderExtraKeysBar
import com.danielsapps.suite1337.ui.explorer.viewers.text.ColumnEditorSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.DevToolsSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.DiffComparePane
import com.danielsapps.suite1337.ui.explorer.viewers.text.EncodingAndFormatSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.ExternalChangeAlertDialog
import com.danielsapps.suite1337.ui.explorer.viewers.text.FindInFilesSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.LanguagePickerSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.MacroRecorderSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.NextcloudConflictDialog
import com.danielsapps.suite1337.ui.explorer.viewers.text.NextcloudNewNoteDialog
import com.danielsapps.suite1337.ui.explorer.viewers.text.NextcloudNotesPickerSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.NextcloudNotesToolbar
import com.danielsapps.suite1337.ui.explorer.viewers.text.NextcloudVersionsCompareDialog
import com.danielsapps.suite1337.ui.explorer.viewers.text.NotepadSearchReplaceBar
import com.danielsapps.suite1337.ui.explorer.viewers.text.NotepadSplitViewportHost
import com.danielsapps.suite1337.ui.explorer.viewers.text.NotepadStatusBar
import com.danielsapps.suite1337.ui.explorer.viewers.text.NotepadTabStrip
import com.danielsapps.suite1337.ui.explorer.viewers.text.OutlineAndFoldingSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.SearchResultsPanel
import com.danielsapps.suite1337.ui.explorer.viewers.text.TransformsAndBookmarksSheet
import com.danielsapps.suite1337.ui.explorer.viewers.text.addCaretBelow
import com.danielsapps.suite1337.ui.explorer.viewers.text.applyColumnEditorSpec
import com.danielsapps.suite1337.ui.explorer.viewers.text.backspaceAtCarets
import com.danielsapps.suite1337.ui.explorer.viewers.text.clearSearchResults
import com.danielsapps.suite1337.ui.explorer.viewers.text.cloneTabToSplit
import com.danielsapps.suite1337.ui.explorer.viewers.text.closeOtherTabs
import com.danielsapps.suite1337.ui.explorer.viewers.text.closeTabsToRight
import com.danielsapps.suite1337.ui.explorer.viewers.text.closeUnmodifiedTabs
import com.danielsapps.suite1337.ui.explorer.viewers.text.confirmBatchReplaceInFiles
import com.danielsapps.suite1337.ui.explorer.viewers.text.convertEncoding
import com.danielsapps.suite1337.ui.explorer.viewers.text.convertLineEnding
import com.danielsapps.suite1337.ui.explorer.viewers.text.copyBookmarkedLines
import com.danielsapps.suite1337.ui.explorer.viewers.text.cutBookmarkedLines
import com.danielsapps.suite1337.ui.explorer.viewers.text.deleteForwardAtCarets
import com.danielsapps.suite1337.ui.explorer.viewers.text.dismissBatchReplacePreview
import com.danielsapps.suite1337.ui.explorer.viewers.text.exitCompareMode
import com.danielsapps.suite1337.ui.explorer.viewers.text.foldAll
import com.danielsapps.suite1337.ui.explorer.viewers.text.foldLevel
import com.danielsapps.suite1337.ui.explorer.viewers.text.jumpDiffHunk
import com.danielsapps.suite1337.ui.explorer.viewers.text.jumpToMatchingBrace
import com.danielsapps.suite1337.ui.explorer.viewers.text.jumpToSearchHit
import com.danielsapps.suite1337.ui.explorer.viewers.text.moveTabToSplit
import com.danielsapps.suite1337.ui.explorer.viewers.text.previewBatchReplaceInFiles
import com.danielsapps.suite1337.ui.explorer.viewers.text.refreshOutline
import com.danielsapps.suite1337.ui.explorer.viewers.text.reinterpretEncoding
import com.danielsapps.suite1337.ui.explorer.viewers.text.runFindInFiles
import com.danielsapps.suite1337.ui.explorer.viewers.text.selectNextOccurrence
import com.danielsapps.suite1337.ui.explorer.viewers.text.setAutoTrimWhitespaceOnSave
import com.danielsapps.suite1337.ui.explorer.viewers.text.setDiffChangesOnly
import com.danielsapps.suite1337.ui.explorer.viewers.text.setDiffIgnoreWhitespace
import com.danielsapps.suite1337.ui.explorer.viewers.text.setDiffStackedLayout
import com.danielsapps.suite1337.ui.explorer.viewers.text.setLanguage
import com.danielsapps.suite1337.ui.explorer.viewers.text.setTabWidth
import com.danielsapps.suite1337.ui.explorer.viewers.text.toggleColumnBlockMode
import com.danielsapps.suite1337.ui.explorer.viewers.text.toggleLineComment
import com.danielsapps.suite1337.ui.explorer.viewers.text.toggleMultiCaretMode
import com.danielsapps.suite1337.ui.explorer.viewers.text.togglePinTab
import com.danielsapps.suite1337.ui.explorer.viewers.text.toggleSearchBar
import com.danielsapps.suite1337.ui.explorer.viewers.text.unfoldAll
import com.danielsapps.suite1337.ui.explorer.viewers.text.updateReplaceQuery
import com.danielsapps.suite1337.ui.explorer.viewers.text.updateSearchQuery

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextCodeEditorScreen(
    viewModel: TextCodeEditorViewModel,
    initialMountId: String? = null,
    initialPath: String? = null,
    initialUri: Uri? = null,
    initialName: String? = null,
    initialCompareMountId: String? = null,
    initialComparePath: String? = null,
    voiceMemoEncoder: com.danielsapps.suite1337.core.studio.audio.VoiceMemoEncoder? = null,
    offlineVoiceDictationEngine: com.danielsapps.suite1337.core.studio.audio.OfflineVoiceDictationEngine? = null,
    aiTextAssistantEngine: com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine? = null,
    onOpenInHexViewer: ((mountId: String?, path: String?, uri: Uri?) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val isDark = isSystemInDarkTheme()
    val defaultTextColor = MaterialTheme.colorScheme.onSurface
    val palette = remember(isDark, defaultTextColor) { SyntaxPalette.forDarkTheme(isDark, defaultTextColor) }

    var showOverflowMenu by remember { mutableStateOf(false) }
    var showEncodingSheet by remember { mutableStateOf(false) }
    var showLanguageSheet by remember { mutableStateOf(false) }
    var showJumpLineDialog by remember { mutableStateOf(false) }
    var showNewNoteDialog by remember { mutableStateOf(false) }
    var showDeleteNoteConfirm by remember { mutableStateOf(false) }
    var showCompareSheet by remember { mutableStateOf(false) }
    var showDictationSheet by remember { mutableStateOf(false) }
    var showDocAiSheet by remember { mutableStateOf(false) }
    var showColumnEditorSheet by remember { mutableStateOf(false) }
    var showMacroSheet by remember { mutableStateOf(false) }
    var showDevToolsSheet by remember { mutableStateOf(false) }
    var showTransformsSheet by remember { mutableStateOf(false) }
    var showOutlineSheet by remember { mutableStateOf(false) }
    var showFindInFilesSheet by remember { mutableStateOf(false) }
    var multiCaretDraft by remember { mutableStateOf("") }
    var triggeredInitialCompare by remember(initialCompareMountId, initialComparePath) { mutableStateOf(false) }

    val openFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.loadTarget(null, null, uri, null)
    }
    val compareFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.compareWithUri(uri)
    }
    val saveCopyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) viewModel.saveCopyToUri(uri)
    }

    LaunchedEffect(initialMountId, initialPath, initialUri) {
        if (!initialMountId.isNullOrBlank() || !initialPath.isNullOrBlank() || initialUri != null) {
            viewModel.loadTarget(initialMountId, initialPath, initialUri, initialName)
        }
    }
    LaunchedEffect(state.hasDocument, state.isLoading, state.isLikelyBinary, initialCompareMountId, initialComparePath) {
        if (!triggeredInitialCompare && state.hasDocument && !state.isLoading && !state.isLikelyBinary &&
            !initialCompareMountId.isNullOrBlank() && !initialComparePath.isNullOrBlank()
        ) {
            triggeredInitialCompare = true
            viewModel.compareWithExplorerPath(initialCompareMountId, initialComparePath)
        }
    }
    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
        topBar = {
            AppTopBar(
                title = buildString {
                    append(state.fileName.ifBlank { stringResource(R.string.doc_editor_default_title) })
                    if (state.isDirty) append(" *")
                },
                subtitle = when {
                    state.isLogcatMode -> stringResource(R.string.logcat_viewer_subtitle)
                    state.hasDocument && !state.isLoading -> stringResource(
                        R.string.doc_editor_subtitle_loaded, state.charsetName,
                        stringResource(state.lineEnding.labelRes), state.language.displayName,
                        Formatter.formatShortFileSize(context, state.fileSizeBytes)
                    )
                    else -> stringResource(R.string.doc_editor_subtitle_idle)
                },
                onBack = onBack,
                actions = {
                    if (!state.isLogcatMode && state.hasDocument) {
                        if (!state.isLikelyBinary) {
                            IconButton(onClick = { showCompareSheet = true }) {
                                Icon(Icons.Rounded.CompareArrows, contentDescription = stringResource(R.string.diff_menu_compare), tint = if (state.isCompareMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        IconButton(onClick = viewModel::toggleSearchBar) { Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.doc_editor_cd_search_replace)) }
                        if (!state.isReadOnly) {
                            IconButton(onClick = viewModel::saveFile, enabled = !state.isSaving) { Icon(Icons.Rounded.Save, contentDescription = stringResource(R.string.doc_editor_cd_save)) }
                        }
                        IconButton(onClick = viewModel::toggleWordWrap) {
                            Icon(Icons.AutoMirrored.Rounded.WrapText, contentDescription = stringResource(R.string.doc_editor_cd_word_wrap), tint = if (state.wordWrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Box {
                            IconButton(onClick = { showOverflowMenu = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.doc_editor_cd_more_options)) }
                            DropdownMenu(expanded = showOverflowMenu, onDismissRequest = { showOverflowMenu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_menu_new_scratchpad)) }, onClick = { showOverflowMenu = false; viewModel.createScratchpadTab() })
                                DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_open_another)) }, leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) }, onClick = { showOverflowMenu = false; openFileLauncher.launch(arrayOf("*/*")) })
                                val defCopy = stringResource(R.string.doc_editor_default_copy_filename)
                                DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_save_copy)) }, leadingIcon = { Icon(Icons.Rounded.SaveAs, contentDescription = null) }, onClick = { showOverflowMenu = false; saveCopyLauncher.launch(state.fileName.ifBlank { defCopy }) })
                                if (state.canUndo) DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_undo)) }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null) }, onClick = { showOverflowMenu = false; viewModel.undo() })
                                if (state.canRedo) DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_redo)) }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = null) }, onClick = { showOverflowMenu = false; viewModel.redo() })
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_menu_transforms)) }, onClick = { showOverflowMenu = false; showTransformsSheet = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_menu_dev_tools)) }, onClick = { showOverflowMenu = false; showDevToolsSheet = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_menu_column_editor)) }, onClick = { showOverflowMenu = false; showColumnEditorSheet = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_menu_macros)) }, onClick = { showOverflowMenu = false; showMacroSheet = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_menu_find_in_files)) }, onClick = { showOverflowMenu = false; showFindInFilesSheet = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_menu_outline)) }, onClick = { showOverflowMenu = false; viewModel.refreshOutline(); showOutlineSheet = true })
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_jump_line)) }, onClick = { showOverflowMenu = false; showJumpLineDialog = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_encoding, state.charsetName)) }, onClick = { showOverflowMenu = false; showEncodingSheet = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_syntax, state.language.displayName)) }, onClick = { showOverflowMenu = false; showLanguageSheet = true })
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_show_all_chars)) }, onClick = { showOverflowMenu = false; viewModel.toggleShowAllCharacters() })
                                DropdownMenuItem(text = { Text(stringResource(R.string.notepad_minimap_toggle)) }, onClick = { showOverflowMenu = false; viewModel.toggleMinimap() })
                                DropdownMenuItem(text = { Text(stringResource(if (state.showLineNumbers) R.string.doc_editor_menu_hide_line_numbers else R.string.doc_editor_menu_show_line_numbers)) }, onClick = { showOverflowMenu = false; viewModel.toggleLineNumbers() })
                                if (offlineVoiceDictationEngine != null || voiceMemoEncoder != null) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_dictate_voice)) }, leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) }, onClick = { showOverflowMenu = false; showDictationSheet = true })
                                }
                                if (aiTextAssistantEngine != null) {
                                    val isEml = state.fileName.endsWith(".eml", ignoreCase = true)
                                    DropdownMenuItem(text = { Text(stringResource(if (isEml) R.string.doc_ai_menu_item_email else R.string.doc_ai_menu_item)) }, leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null) }, onClick = { showOverflowMenu = false; showDocAiSheet = true })
                                }
                                val convLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                                val appSettings = com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot.current
                                val docRef = remember(initialMountId, initialPath, initialUri, state.fileName) {
                                    com.danielsapps.suite1337.core.conversion.ConversionSourceRef(initialMountId, initialPath ?: initialUri?.path?.takeIf { initialUri.scheme == "file" }, initialUri?.toString().orEmpty(), state.fileName.ifBlank { initialName ?: "document.txt" }, "text/plain")
                                }
                                if (convLauncher != null && (docRef.path != null || docRef.uriString.isNotBlank()) && com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(docRef), appSettings)) {
                                    DropdownMenuItem(leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) }, text = { Text(stringResource(R.string.conversion_action_convert_format)) }, onClick = { showOverflowMenu = false; convLauncher(listOf(docRef)) })
                                }
                                if (onOpenInHexViewer != null) {
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text(stringResource(R.string.doc_editor_menu_open_hex)) }, onClick = { showOverflowMenu = false; onOpenInHexViewer(initialMountId, initialPath, initialUri) })
                                }
                            }
                        }
                    } else if (!state.isLogcatMode) {
                        IconButton(onClick = { viewModel.enterLogcatMode() }) { Icon(Icons.Rounded.Code, contentDescription = stringResource(R.string.logcat_viewer_title)) }
                        IconButton(onClick = { openFileLauncher.launch(arrayOf("*/*")) }) { Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(R.string.doc_editor_cd_open_file)) }
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            if (!state.isLogcatMode && !state.isNextcloudNotesMode && state.workspace.tabs.isNotEmpty()) {
                NotepadTabStrip(
                    workspace = state.workspace,
                    onSelectTab = viewModel::selectTab,
                    onNewScratchpad = viewModel::createScratchpadTab,
                    onCloseTab = viewModel::closeTab,
                    onTogglePin = viewModel::togglePinTab,
                    onCloseOthers = viewModel::closeOtherTabs,
                    onCloseRight = viewModel::closeTabsToRight,
                    onCloseUnmodified = viewModel::closeUnmodifiedTabs,
                    onMoveToSplit = viewModel::moveTabToSplit,
                    onCloneToSplit = viewModel::cloneTabToSplit
                )
            }
            if (state.isNextcloudNotesMode) {
                NextcloudNotesToolbar(state.activeNoteId, state.activeNoteFavorite, state.pendingOfflineNotesCount, { viewModel.setNotesPickerOpen(true) }, { showNewNoteDialog = true }, viewModel::toggleActiveNextcloudNoteFavorite, { showDeleteNoteConfirm = true }, viewModel::syncPendingOfflineNotes)
            }
            if (state.isSaving || state.isSearching || state.isFindInFilesBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (state.isLargeFileReadOnly && state.hasDocument && !state.isLoading) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.notepad_large_file_banner, Formatter.formatShortFileSize(context, state.fileSizeBytes)), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = viewModel::enableChunkedLargeFileEditing, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_enable_chunked_edit)) }
                    }
                }
            }
            if (state.isMarkdownKnowledgeMode && state.hasDocument && !state.isCompareMode) {
                MarkdownKnowledgeToolbar(state.markdownViewMode, state.markdownTags, state.markdownBacklinks.size, viewModel::setMarkdownViewMode, { viewModel.setBacklinksSheetOpen(true) })
                HorizontalDivider()
            }
            if (state.isLikelyBinary && state.hasDocument && !state.isLoading) {
                Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.doc_editor_binary_warning), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.weight(1f))
                        if (onOpenInHexViewer != null) TextButton(onClick = { onOpenInHexViewer(initialMountId, initialPath, initialUri) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.doc_editor_action_open_hex)) }
                    }
                }
            }
            if (state.isSearchVisible && state.hasDocument) NotepadSearchReplaceBar(state, viewModel, palette)
            if (state.editingLineIndex != null) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.doc_editor_editing_section, state.editingLineIndex!! + 1), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                            TextButton(onClick = viewModel::flushPendingLineEdit, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(stringResource(R.string.doc_editor_action_finish_editing))
                            }
                        }
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(value = state.editingLineText, onValueChange = viewModel::updateEditingLineText, textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp), modifier = Modifier.fillMaxWidth().heightIn(min = 84.dp, max = 180.dp))
                        }
                    }
                }
                HorizontalDivider()
            }
            if ((state.multiCaretMode || state.carets.size > 1) && state.hasDocument && !state.isReadOnly) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = multiCaretDraft, onValueChange = { multiCaretDraft = it }, label = { Text(stringResource(R.string.notepad_caret_input_hint)) }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { viewModel.insertTextAtCursor(multiCaretDraft); multiCaretDraft = "" }, enabled = multiCaretDraft.isNotEmpty(), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_caret_apply_insert)) }
                    OutlinedButton(onClick = viewModel::backspaceAtCarets, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_caret_backspace)) }
                    OutlinedButton(onClick = viewModel::deleteForwardAtCarets, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_caret_delete_fwd)) }
                }
            }

            when {
                state.isLogcatMode -> LiveLogcatViewerPane(viewModel.liveLogcatEngine, state.logcatPackageFilter, { viewModel.showStatusMessage(it) }, Modifier.weight(1f).fillMaxWidth())
                !state.hasDocument -> Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Rounded.Code, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
                        Text(stringResource(R.string.doc_editor_empty_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.doc_editor_empty_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = viewModel::createScratchpadTab, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.notepad_new_tab)) }
                            OutlinedButton(onClick = { openFileLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.doc_editor_action_open_file)) }
                        }
                    }
                }
                state.isCompareLoading -> Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                state.isCompareMode && state.diffResult != null -> CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        DiffComparePane(state.compareLeftLabel, state.compareRightLabel, state.diffResult!!, state.diffIgnoreWhitespace, state.diffChangesOnly, state.diffStackedLayout, state.activeHunkIndex, state.diffScrollRowIndex, state.diffScrollVersion, isDark, viewModel::setDiffIgnoreWhitespace, viewModel::setDiffChangesOnly, viewModel::setDiffStackedLayout, { viewModel.jumpDiffHunk(-1) }, { viewModel.jumpDiffHunk(1) }, viewModel::exitCompareMode)
                    }
                }
                state.isLoading -> Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                state.errorMessage != null -> Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.doc_editor_error_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                            Text(state.errorMessage!!.asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
                state.isMarkdownKnowledgeMode && state.markdownViewMode == MarkdownViewMode.PREVIEW ->
                    MarkdownLivePreviewPane(state.markdownFullText, state.fileName, viewModel::openWikiLink, viewModel::toggleMarkdownTaskAtLine, Modifier.weight(1f).fillMaxWidth())
                else -> {
                    NotepadSplitViewportHost(state, viewModel, palette, isDark, { showColumnEditorSheet = true }, viewModel::saveFile, Modifier.weight(1f).fillMaxWidth())
                    if (state.isMarkdownKnowledgeMode && state.markdownViewMode == MarkdownViewMode.SPLIT) {
                        HorizontalDivider()
                        MarkdownLivePreviewPane(state.markdownFullText, state.fileName, viewModel::openWikiLink, viewModel::toggleMarkdownTaskAtLine, Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }

            if (state.isSearchResultsPanelOpen && state.searchHits.isNotEmpty()) {
                HorizontalDivider()
                SearchResultsPanel(state.searchHits, state.activeMatchIndex, viewModel::jumpToSearchHit, viewModel::clearSearchResults, viewModel::previewBatchReplaceInFiles)
            }
            if (!state.isLogcatMode && state.hasDocument) {
                HorizontalDivider()
                CoderExtraKeysBar(
                    state = state,
                    onToggleMultiCaret = viewModel::toggleMultiCaretMode,
                    onToggleColumnBlock = viewModel::toggleColumnBlockMode,
                    onOpenColumnEditor = { showColumnEditorSheet = true },
                    onOpenMacros = { showMacroSheet = true },
                    onInsertTab = { viewModel.insertTextAtCursor(" ".repeat(state.tabWidth)) },
                    onInsertSnippet = viewModel::insertTextAtCursor,
                    onToggleComment = viewModel::toggleLineComment,
                    onJumpBrace = viewModel::jumpToMatchingBrace,
                    onAddCaretBelow = viewModel::addCaretBelow,
                    onNextOccurrence = viewModel::selectNextOccurrence
                )
                NotepadStatusBar(state, viewModel, { showEncodingSheet = true }, { showLanguageSheet = true })
            }
        }
    }

    if (state.isBacklinksSheetOpen) MarkdownBacklinksSheet(state.markdownBacklinks, state.markdownOutgoingLinks, viewModel::openBacklinkHit, viewModel::openWikiLink) { viewModel.setBacklinksSheetOpen(false) }
    if (showDictationSheet && (offlineVoiceDictationEngine != null || voiceMemoEncoder != null)) TextEditorVoiceDictationSheet(initialPath ?: initialUri?.toString(), initialPath?.contains(".nomedia", ignoreCase = true) == true, offlineVoiceDictationEngine, voiceMemoEncoder, { viewModel.insertTextAtCursor(it) }) { showDictationSheet = false }
    if (showDocAiSheet && aiTextAssistantEngine != null) DocumentAiAssistantSheet(state.fileName.ifBlank { initialName ?: "document.txt" }, { viewModel.readDocumentExcerptForAi() }, aiTextAssistantEngine, state.fileName.endsWith(".eml", ignoreCase = true), initialPath ?: initialUri?.toString(), { viewModel.insertTextAtCursor("\n$it\n") }) { showDocAiSheet = false }
    if (showColumnEditorSheet) ColumnEditorSheet(viewModel::applyColumnEditorSpec) { showColumnEditorSheet = false }
    if (showEncodingSheet) EncodingAndFormatSheet(state, viewModel::reinterpretEncoding, viewModel::convertEncoding, viewModel::convertLineEnding, viewModel::setTabWidth, viewModel::setAutoTrimWhitespaceOnSave) { showEncodingSheet = false }
    if (showLanguageSheet) LanguagePickerSheet(state.language, viewModel::setLanguage) { showLanguageSheet = false }
    if (showMacroSheet) MacroRecorderSheet(state, viewModel) { showMacroSheet = false }
    if (showDevToolsSheet) DevToolsSheet(state, viewModel) { showDevToolsSheet = false }
    if (showTransformsSheet) TransformsAndBookmarksSheet(state, viewModel, {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("bookmarks", viewModel.copyBookmarkedLines()))
        viewModel.showStatusRes(R.string.notepad_copied_to_clipboard)
    }, {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("bookmarks", viewModel.cutBookmarkedLines()))
        viewModel.showStatusRes(R.string.notepad_copied_to_clipboard)
    }) { showTransformsSheet = false }
    if (showOutlineSheet) OutlineAndFoldingSheet(state.outlineItems, viewModel::jumpToLine, viewModel::foldAll, viewModel::unfoldAll, viewModel::foldLevel) { showOutlineSheet = false }
    if (showFindInFilesSheet) FindInFilesSheet(state.displayPath.substringBeforeLast('/', ""), state.searchQuery, state.replaceQuery, viewModel::updateSearchQuery, viewModel::updateReplaceQuery, viewModel::runFindInFiles) { showFindInFilesSheet = false }
    if (state.findInFilesPendingPreviews.isNotEmpty()) BatchReplacePreviewDialog(state.findInFilesPendingPreviews, viewModel::confirmBatchReplaceInFiles, viewModel::dismissBatchReplacePreview)
    if (state.externalChangeTabId != null && state.externalChangeKind != ExternalDiskChange.UNCHANGED) ExternalChangeAlertDialog(state.fileName, state.externalChangeKind, viewModel::resolveExternalChangeReload, viewModel::resolveExternalChangeKeepEdits, viewModel::resolveExternalChangeCompare)
    if (state.isNotesPickerOpen) NextcloudNotesPickerSheet(state.notesList, state.activeNoteId, viewModel::openNextcloudNote, { showNewNoteDialog = true }) { viewModel.setNotesPickerOpen(false) }
    if (showNewNoteDialog) NextcloudNewNoteDialog(viewModel::createNewNextcloudNote) { showNewNoteDialog = false }
    if (showDeleteNoteConfirm) AlertDialog(onDismissRequest = { showDeleteNoteConfirm = false }, title = { Text(stringResource(R.string.nextcloud_notes_delete_confirm_title)) }, text = { Text(stringResource(R.string.nextcloud_notes_delete_confirm_body, state.activeNoteTitle.ifBlank { state.fileName })) }, confirmButton = { Button(onClick = { showDeleteNoteConfirm = false; viewModel.deleteActiveNextcloudNote() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.nextcloud_notes_delete_btn)) } }, dismissButton = { TextButton(onClick = { showDeleteNoteConfirm = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.doc_editor_action_cancel)) } })
    if (state.hasNoteConflict412) NextcloudConflictDialog(viewModel::resolveNoteConflictReloadServer, viewModel::resolveNoteConflictSaveAsCopy, viewModel::resolveNoteConflictOverwriteServer, viewModel::dismissNoteConflictDialog)
    if (state.isVersionsSheetOpen) NextcloudVersionsCompareDialog(state.isVersionsLoading, state.nextcloudVersions, viewModel::compareWithNextcloudVersion, viewModel::dismissNextcloudVersionsSheet)
    if (showJumpLineDialog) {
        var lineInput by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { showJumpLineDialog = false }, title = { Text(stringResource(R.string.doc_editor_dialog_jump_title)) }, text = { OutlinedTextField(value = lineInput, onValueChange = { lineInput = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.doc_editor_jump_line_label, state.lineCount)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth()) }, confirmButton = { Button(onClick = { lineInput.toIntOrNull()?.let(viewModel::jumpToLine); showJumpLineDialog = false }, enabled = lineInput.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.doc_editor_action_go_to_line)) } }, dismissButton = { TextButton(onClick = { showJumpLineDialog = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.doc_editor_action_cancel)) } })
    }
    if (showCompareSheet) ModalBottomSheet(onDismissRequest = { showCompareSheet = false }) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.diff_sheet_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Button(onClick = { showCompareSheet = false; compareFileLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.diff_option_pick_file)) }
            if (state.canCompareNextcloudVersions) OutlinedButton(onClick = { showCompareSheet = false; viewModel.openNextcloudVersionsForCompare() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.diff_option_nextcloud_version)) }
        }
    }
}
