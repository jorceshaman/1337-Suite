package com.danielsapps.suite1337.ui.explorer.viewers

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.WrapText
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.CompareArrows
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SaveAs
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.tools.DiffAlignedRow
import com.danielsapps.suite1337.core.explorer.tools.DiffRowKind
import com.danielsapps.suite1337.core.explorer.tools.InlineDiffSpan
import com.danielsapps.suite1337.core.explorer.tools.MyersDiffResult
import com.danielsapps.suite1337.core.explorer.viewers.TextEncodingDetector
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteSwitch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
    val listState = rememberLazyListState()
    val isDark = isSystemInDarkTheme()
    val defaultTextColor = MaterialTheme.colorScheme.onSurface
    val palette = remember(isDark, defaultTextColor) {
        SyntaxPalette.forDarkTheme(isDark, defaultTextColor)
    }

    var showOverflowMenu by remember { mutableStateOf(false) }
    var showEncodingDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showJumpLineDialog by remember { mutableStateOf(false) }
    var showNewNoteDialog by remember { mutableStateOf(false) }
    var showDeleteNoteConfirm by remember { mutableStateOf(false) }
    var showCompareSheet by remember { mutableStateOf(false) }
    var showDictationSheet by remember { mutableStateOf(false) }
    var showDocAiSheet by remember { mutableStateOf(false) }
    var triggeredInitialCompare by remember(initialCompareMountId, initialComparePath) { mutableStateOf(false) }

    val openFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { pickedUri ->
        if (pickedUri != null) {
            viewModel.loadTarget(null, null, pickedUri, null)
        }
    }

    val compareFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { pickedUri ->
        if (pickedUri != null) {
            viewModel.compareWithUri(pickedUri)
        }
    }

    val saveCopyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { destUri ->
        if (destUri != null) {
            viewModel.saveCopyToUri(destUri)
        }
    }

    LaunchedEffect(initialMountId, initialPath, initialUri) {
        if (!initialMountId.isNullOrBlank() || !initialPath.isNullOrBlank() || initialUri != null) {
            viewModel.loadTarget(initialMountId, initialPath, initialUri, initialName)
        }
    }

    LaunchedEffect(state.hasDocument, state.isLoading, state.isLikelyBinary, initialCompareMountId, initialComparePath) {
        if (!triggeredInitialCompare &&
            state.hasDocument &&
            !state.isLoading &&
            !state.isLikelyBinary &&
            !initialCompareMountId.isNullOrBlank() &&
            !initialComparePath.isNullOrBlank()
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

    LaunchedEffect(state.scrollRequestVersion) {
        val target = state.scrollRequestVisualLine ?: return@LaunchedEffect
        if (target in 0 until state.totalVisualLines) {
            listState.scrollToItem(target)
        }
    }

    val matchesByVisualLine = remember(state.searchMatches) {
        state.searchMatches.groupBy { it.globalVisualLine }
    }
    val activeMatch = state.searchMatches.getOrNull(state.activeMatchIndex)

    Scaffold(
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState, modifier = Modifier.navigationBarsPadding())
        },
        topBar = {
            AppTopBar(
                title = buildString {
                    append(state.fileName.ifBlank { stringResource(R.string.doc_editor_default_title) })
                    if (state.isDirty) append(" *")
                },
                subtitle = if (state.hasDocument && !state.isLoading) {
                    stringResource(
                        R.string.doc_editor_subtitle_loaded,
                        state.charsetName,
                        stringResource(state.lineEnding.labelRes),
                        stringResource(state.language.labelRes),
                        Formatter.formatShortFileSize(context, state.fileSizeBytes)
                    )
                } else {
                    stringResource(R.string.doc_editor_subtitle_idle)
                },
                onBack = onBack,
                actions = {
                    if (state.hasDocument) {
                        if (!state.isLikelyBinary) {
                            IconButton(onClick = { showCompareSheet = true }) {
                                Icon(
                                    Icons.Rounded.CompareArrows,
                                    contentDescription = stringResource(R.string.diff_menu_compare),
                                    tint = if (state.isCompareMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(onClick = viewModel::toggleSearchBar) {
                            Icon(
                                Icons.Rounded.Search,
                                contentDescription = stringResource(R.string.doc_editor_cd_search_replace)
                            )
                        }
                        if (!state.isReadOnly) {
                            IconButton(
                                onClick = viewModel::saveFile,
                                enabled = !state.isSaving
                            ) {
                                Icon(
                                    Icons.Rounded.Save,
                                    contentDescription = stringResource(R.string.doc_editor_cd_save)
                                )
                            }
                        }
                        IconButton(onClick = viewModel::toggleWordWrap) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.WrapText,
                                contentDescription = stringResource(R.string.doc_editor_cd_word_wrap),
                                tint = if (state.wordWrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Box {
                            IconButton(onClick = { showOverflowMenu = true }) {
                                Icon(
                                    Icons.Rounded.MoreVert,
                                    contentDescription = stringResource(R.string.doc_editor_cd_more_options)
                                )
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.doc_editor_menu_open_another)) },
                                    leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        openFileLauncher.launch(arrayOf("*/*"))
                                    }
                                )
                                val defaultCopyName = stringResource(R.string.doc_editor_default_copy_filename)
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.doc_editor_menu_save_copy)) },
                                    leadingIcon = { Icon(Icons.Rounded.SaveAs, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        saveCopyLauncher.launch(state.fileName.ifBlank { defaultCopyName })
                                    }
                                )
                                if (state.canUndo) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.doc_editor_menu_undo)) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            viewModel.undo()
                                        }
                                    )
                                }
                                if (offlineVoiceDictationEngine != null || voiceMemoEncoder != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.doc_editor_menu_dictate_voice)) },
                                        leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            showDictationSheet = true
                                        }
                                    )
                                }
                                if (aiTextAssistantEngine != null) {
                                    val isEml = state.fileName.endsWith(".eml", ignoreCase = true)
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (isEml) R.string.doc_ai_menu_item_email
                                                    else R.string.doc_ai_menu_item
                                                )
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.Rounded.Code, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            showDocAiSheet = true
                                        }
                                    )
                                }
                                if (state.canRedo) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.doc_editor_menu_redo)) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = null) },
                                        onClick = {
                                            showOverflowMenu = false
                                            viewModel.redo()
                                        }
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.doc_editor_menu_jump_line)) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showJumpLineDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.doc_editor_menu_encoding, state.charsetName)) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showEncodingDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                R.string.doc_editor_menu_syntax,
                                                stringResource(state.language.labelRes)
                                            )
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        showLanguageDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                R.string.doc_editor_menu_line_ending,
                                                stringResource(state.lineEnding.labelRes)
                                            )
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.toggleLineEnding()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (state.showLineNumbers) {
                                                    R.string.doc_editor_menu_hide_line_numbers
                                                } else {
                                                    R.string.doc_editor_menu_show_line_numbers
                                                }
                                            )
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.toggleLineNumbers()
                                    }
                                )
                                val conversionLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                                val appSettings = com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot.current
                                val docSourceRef = remember(initialMountId, initialPath, initialUri, state.fileName) {
                                    com.danielsapps.suite1337.core.conversion.ConversionSourceRef(
                                        mountId = initialMountId,
                                        path = initialPath ?: initialUri?.path?.takeIf { initialUri.scheme == "file" },
                                        uriString = initialUri?.toString().orEmpty(),
                                        displayName = state.fileName.ifBlank { initialName ?: "document.txt" },
                                        mimeType = "text/plain"
                                    )
                                }
                                if (conversionLauncher != null &&
                                    (docSourceRef.path != null || docSourceRef.uriString.isNotBlank()) &&
                                    com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(docSourceRef), appSettings)
                                ) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) },
                                        text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                                        onClick = {
                                            showOverflowMenu = false
                                            conversionLauncher(listOf(docSourceRef))
                                        }
                                    )
                                }
                                if (onOpenInHexViewer != null) {
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.doc_editor_menu_open_hex)) },
                                        onClick = {
                                            showOverflowMenu = false
                                            onOpenInHexViewer(initialMountId, initialPath, initialUri)
                                        }
                                    )
                                }
                            }
                        }
                    } else {
                        IconButton(onClick = { openFileLauncher.launch(arrayOf("*/*")) }) {
                            Icon(
                                Icons.Rounded.FolderOpen,
                                contentDescription = stringResource(R.string.doc_editor_cd_open_file)
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
        ) {
            if (state.isNextcloudNotesMode) {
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
                            onClick = { viewModel.setNotesPickerOpen(true) },
                            label = { Text(stringResource(R.string.nextcloud_notes_picker_btn)) },
                            leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        AssistChip(
                            onClick = { showNewNoteDialog = true },
                            label = { Text(stringResource(R.string.nextcloud_notes_new_btn)) },
                            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        if (state.activeNoteId != null) {
                            IconButton(
                                onClick = viewModel::toggleActiveNextcloudNoteFavorite,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(
                                    imageVector = if (state.activeNoteFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                    contentDescription = stringResource(R.string.nextcloud_action_favorite_add),
                                    tint = if (state.activeNoteFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { showDeleteNoteConfirm = true },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(R.string.nextcloud_notes_delete_btn),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        if (state.pendingOfflineNotesCount > 0) {
                            AssistChip(
                                onClick = viewModel::syncPendingOfflineNotes,
                                label = {
                                    Text(
                                        pluralStringResource(
                                            R.plurals.nextcloud_notes_pending_count,
                                            state.pendingOfflineNotesCount,
                                            state.pendingOfflineNotesCount
                                        )
                                    )
                                },
                                leadingIcon = { Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
                HorizontalDivider()
            }
            if (state.isSaving || state.isSearching) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (state.isMarkdownKnowledgeMode && state.hasDocument && !state.isCompareMode) {
                MarkdownKnowledgeToolbar(
                    viewMode = state.markdownViewMode,
                    tags = state.markdownTags,
                    backlinkCount = state.markdownBacklinks.size,
                    onSelectViewMode = viewModel::setMarkdownViewMode,
                    onOpenBacklinks = { viewModel.setBacklinksSheetOpen(true) }
                )
                HorizontalDivider()
            }

            if (state.isLikelyBinary && state.hasDocument && !state.isLoading) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.doc_editor_binary_warning),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        if (onOpenInHexViewer != null) {
                            TextButton(
                                onClick = { onOpenInHexViewer(initialMountId, initialPath, initialUri) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.doc_editor_action_open_hex))
                            }
                        }
                    }
                }
            }

            // Search & Replace Bar
            if (state.isSearchVisible && state.hasDocument) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = state.searchQuery,
                                onValueChange = viewModel::updateSearchQuery,
                                label = { Text(stringResource(R.string.doc_editor_find_label)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = viewModel::runSearch,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.doc_editor_action_find))
                            }
                        }

                        if (!state.isReadOnly) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedTextField(
                                    value = state.replaceQuery,
                                    onValueChange = viewModel::updateReplaceQuery,
                                    label = { Text(stringResource(R.string.doc_editor_replace_label)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = viewModel::replaceActiveMatch,
                                    enabled = state.searchMatches.isNotEmpty(),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.doc_editor_action_replace_one))
                                }
                                OutlinedButton(
                                    onClick = viewModel::replaceAllMatches,
                                    enabled = state.searchQuery.isNotEmpty(),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.doc_editor_action_replace_all))
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = state.caseSensitive,
                                onClick = viewModel::toggleCaseSensitive,
                                label = { Text(stringResource(R.string.doc_editor_chip_case_sensitive)) }
                            )
                            FilterChip(
                                selected = state.useRegex,
                                onClick = viewModel::toggleUseRegex,
                                label = { Text(stringResource(R.string.doc_editor_chip_regex)) }
                            )
                            if (state.searchMatches.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = viewModel::prevMatch,
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.KeyboardArrowUp,
                                        contentDescription = stringResource(R.string.doc_editor_cd_prev_match),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                OutlinedButton(
                                    onClick = viewModel::nextMatch,
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = stringResource(R.string.doc_editor_cd_next_match),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = stringResource(
                                        R.string.doc_editor_match_counter,
                                        state.activeMatchIndex + 1,
                                        state.searchMatches.size
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                )
                            } else if (state.searchQuery.isNotEmpty() && !state.isSearching) {
                                Text(
                                    text = stringResource(R.string.doc_editor_no_matches),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                )
                            }
                        }
                    }
                }
                HorizontalDivider()
            }

            // Inline Chunk Editor Card (keeps Compose smooth even on 50+ MB files)
            if (state.editingChunkIndex != null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.doc_editor_editing_section,
                                    state.editingChunkStartLine
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = viewModel::finishChunkEdit,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.doc_editor_action_finish_editing))
                            }
                        }
                        CompositionLocalProvider(
                            LocalLayoutDirection provides if (state.language.isCodeMode) LayoutDirection.Ltr else LocalLayoutDirection.current
                        ) {
                            OutlinedTextField(
                                value = state.editingChunkText,
                                onValueChange = viewModel::updateEditingChunkText,
                                textStyle = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 140.dp, max = 260.dp)
                            )
                        }
                    }
                }
                HorizontalDivider()
            }

            when {
                !state.hasDocument -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Code,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = stringResource(R.string.doc_editor_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(R.string.doc_editor_empty_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { openFileLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.doc_editor_action_open_file))
                            }
                        }
                    }
                }

                state.isCompareLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                stringResource(R.string.diff_loading_compare),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                state.isCompareMode && state.diffResult != null -> {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        DiffComparePane(
                        leftLabel = state.compareLeftLabel,
                        rightLabel = state.compareRightLabel,
                        result = state.diffResult!!,
                        ignoreWhitespace = state.diffIgnoreWhitespace,
                        changesOnly = state.diffChangesOnly,
                        stackedLayout = state.diffStackedLayout,
                        activeHunkIndex = state.activeHunkIndex,
                        scrollRowIndex = state.diffScrollRowIndex,
                        scrollVersion = state.diffScrollVersion,
                        isDark = isDark,
                        onToggleIgnoreWhitespace = viewModel::setDiffIgnoreWhitespace,
                        onToggleChangesOnly = viewModel::setDiffChangesOnly,
                        onToggleStacked = viewModel::setDiffStackedLayout,
                        onPrevHunk = { viewModel.jumpDiffHunk(-1) },
                        onNextHunk = { viewModel.jumpDiffHunk(1) },
                        onExit = viewModel::exitCompareMode
                    )
                    }
                }

                state.isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                stringResource(R.string.doc_editor_loading),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                state.errorMessage != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = stringResource(R.string.doc_editor_error_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = state.errorMessage!!.asString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }

                state.isMarkdownKnowledgeMode && state.markdownViewMode == MarkdownViewMode.PREVIEW -> {
                    MarkdownLivePreviewPane(
                        markdownText = state.markdownFullText,
                        title = state.fileName,
                        onWikiLinkClick = viewModel::openWikiLink,
                        onToggleTaskLine = viewModel::toggleMarkdownTaskAtLine,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                }

                else -> {
                    val isSplitPreview = state.isMarkdownKnowledgeMode && state.markdownViewMode == MarkdownViewMode.SPLIT
                    val hScrollState = rememberScrollState()
                    val rowModifier = if (state.wordWrap) {
                        Modifier.fillMaxWidth()
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(hScrollState)
                    }

                    CompositionLocalProvider(
                        LocalLayoutDirection provides if (state.language.isCodeMode) LayoutDirection.Ltr else LocalLayoutDirection.current
                    ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 6.dp)
                        ) {
                            items(
                                count = state.totalVisualLines,
                                key = { idx -> "${state.bufferVersion}_$idx" }
                            ) { visualIdx ->
                                val linePair = viewModel.readVisualLine(visualIdx)
                                val visualLine = linePair?.first
                                val logicalNum = linePair?.second ?: (visualIdx + 1)
                                val lineText = visualLine?.text.orEmpty()
                                val lineMatches = matchesByVisualLine[visualIdx].orEmpty()
                                val matchRanges = lineMatches.map { it.startCharInLine until it.endCharInLine }
                                val activeRange = if (activeMatch != null && activeMatch.globalVisualLine == visualIdx) {
                                    activeMatch.startCharInLine until activeMatch.endCharInLine
                                } else {
                                    null
                                }
                                val annotated = remember(lineText, state.language, palette, matchRanges, activeRange) {
                                    SyntaxHighlighter.highlightLine(
                                        line = lineText,
                                        language = state.language,
                                        palette = palette,
                                        highlightMatches = matchRanges,
                                        activeMatchRange = activeRange
                                    )
                                }

                                Row(
                                    modifier = rowModifier
                                        .clickable { viewModel.startEditingChunkAtVisualLine(visualIdx) }
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    if (state.showLineNumbers) {
                                        Text(
                                            text = if (visualLine?.isContinuation == true) "·" else logicalNum.toString(),
                                            style = TextStyle(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                lineHeight = 18.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                            ),
                                            modifier = Modifier
                                                .widthIn(min = 42.dp)
                                                .padding(end = 8.dp)
                                        )
                                    }
                                    Text(
                                        text = annotated,
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp
                                        ),
                                        softWrap = state.wordWrap,
                                        modifier = if (state.wordWrap) Modifier.weight(1f) else Modifier
                                    )
                                }
                            }
                        }

                        if (!state.isReadOnly && state.editingChunkIndex == null) {
                            Surface(
                                onClick = {
                                    val firstVisible = listState.firstVisibleItemIndex
                                    viewModel.startEditingChunkAtVisualLine(firstVisible)
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Edit,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.doc_editor_edit_here),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                    }
                    if (isSplitPreview) {
                        HorizontalDivider()
                        MarkdownLivePreviewPane(
                            markdownText = state.markdownFullText,
                            title = state.fileName,
                            onWikiLinkClick = viewModel::openWikiLink,
                            onToggleTaskLine = viewModel::toggleMarkdownTaskAtLine,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        }
    }

    if (state.isBacklinksSheetOpen) {
        MarkdownBacklinksSheet(
            backlinks = state.markdownBacklinks,
            outgoingLinks = state.markdownOutgoingLinks,
            onOpenBacklink = viewModel::openBacklinkHit,
            onOpenWikiLink = viewModel::openWikiLink,
            onDismiss = { viewModel.setBacklinksSheetOpen(false) }
        )
    }

    if (showDictationSheet && (offlineVoiceDictationEngine != null || voiceMemoEncoder != null)) {
        TextEditorVoiceDictationSheet(
            documentSourceUri = initialPath ?: initialUri?.toString(),
            isHiddenOrVault = initialPath?.contains(".nomedia", ignoreCase = true) == true,
            dictationEngine = offlineVoiceDictationEngine,
            voiceMemoEncoder = voiceMemoEncoder,
            onInsertAtCursor = { text -> viewModel.insertTextAtCursor(text) },
            onDismiss = { showDictationSheet = false }
        )
    }

    if (showDocAiSheet && aiTextAssistantEngine != null) {
        val isEml = state.fileName.endsWith(".eml", ignoreCase = true)
        DocumentAiAssistantSheet(
            documentTitle = state.fileName.ifBlank { initialName ?: "document.txt" },
            excerptLoader = { viewModel.readDocumentExcerptForAi() },
            assistantEngine = aiTextAssistantEngine,
            isEmailDocument = isEml,
            sourcePathOrUri = initialPath ?: initialUri?.toString(),
            onInsertResult = { answer -> viewModel.insertTextAtCursor("\n$answer\n") },
            onDismiss = { showDocAiSheet = false }
        )
    }

    if (showEncodingDialog) {
        AlertDialog(
            onDismissRequest = { showEncodingDialog = false },
            title = { Text(stringResource(R.string.doc_editor_dialog_encoding_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextEncodingDetector.SUPPORTED_CHARSETS.forEach { cs ->
                        Surface(
                            onClick = {
                                viewModel.setCharset(cs)
                                showEncodingDialog = false
                            },
                            color = if (state.charsetName.equals(cs, ignoreCase = true)) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = cs,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showEncodingDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.doc_editor_action_close_dialog))
                }
            }
        )
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text(stringResource(R.string.doc_editor_dialog_syntax_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CodeLanguage.entries.forEach { lang ->
                        Surface(
                            onClick = {
                                viewModel.setLanguage(lang)
                                showLanguageDialog = false
                            },
                            color = if (state.language == lang) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(lang.labelRes),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showLanguageDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.doc_editor_action_close_dialog))
                }
            }
        )
    }

    if (showJumpLineDialog) {
        var lineInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showJumpLineDialog = false },
            title = { Text(stringResource(R.string.doc_editor_dialog_jump_title)) },
            text = {
                OutlinedTextField(
                    value = lineInput,
                    onValueChange = { lineInput = it.filter(Char::isDigit) },
                    label = {
                        Text(
                            stringResource(
                                R.string.doc_editor_jump_line_label,
                                state.totalVisualLines
                            )
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        lineInput.toIntOrNull()?.let(viewModel::jumpToLine)
                        showJumpLineDialog = false
                    },
                    enabled = lineInput.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.doc_editor_action_go_to_line))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showJumpLineDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.doc_editor_action_cancel))
                }
            }
        )
    }

    if (state.isNotesPickerOpen) {
        var noteSearch by remember { mutableStateOf("") }
        var selectedCategory by remember { mutableStateOf<String?>(null) }
        val categories = remember(state.notesList) {
            state.notesList.mapNotNull { it.category.trim().takeIf(String::isNotEmpty) }.distinct().sorted()
        }
        val filteredNotes = remember(state.notesList, noteSearch, selectedCategory) {
            val q = noteSearch.trim().lowercase()
            state.notesList.filter { note ->
                val catOk = selectedCategory == null || note.category.equals(selectedCategory, ignoreCase = true)
                val qOk = q.isEmpty() ||
                    note.title.lowercase().contains(q) ||
                    note.category.lowercase().contains(q) ||
                    note.content.lowercase().contains(q)
                catOk && qOk
            }
        }
        ModalBottomSheet(onDismissRequest = { viewModel.setNotesPickerOpen(false) }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.nextcloud_notes_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Button(
                        onClick = { showNewNoteDialog = true },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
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
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(filteredNotes.size) { index ->
                            val note = filteredNotes[index]
                            Card(
                                onClick = { viewModel.openNextcloudNote(note.id) },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (note.id == state.activeNoteId) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    }
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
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
                                            Icon(
                                                Icons.Rounded.Star,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    Text(
                                        text = if (note.hasPendingOfflineSave) {
                                            stringResource(R.string.nextcloud_notes_pending_badge)
                                        } else {
                                            note.category.ifBlank { stringResource(R.string.nextcloud_notes_uncategorized) }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (note.hasPendingOfflineSave) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewNoteDialog) {
        var titleDraft by remember { mutableStateOf("") }
        var categoryDraft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewNoteDialog = false },
            title = { Text(stringResource(R.string.nextcloud_notes_new_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = titleDraft,
                        onValueChange = { titleDraft = it },
                        label = { Text(stringResource(R.string.nextcloud_notes_new_title_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = categoryDraft,
                        onValueChange = { categoryDraft = it },
                        label = { Text(stringResource(R.string.nextcloud_notes_new_category_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createNewNextcloudNote(titleDraft, categoryDraft)
                        showNewNoteDialog = false
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.nextcloud_notes_create))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showNewNoteDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.doc_editor_action_cancel))
                }
            }
        )
    }

    if (showDeleteNoteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteNoteConfirm = false },
            title = { Text(stringResource(R.string.nextcloud_notes_delete_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.nextcloud_notes_delete_confirm_body,
                        state.activeNoteTitle.ifBlank { state.fileName }
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteNoteConfirm = false
                        viewModel.deleteActiveNextcloudNote()
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.nextcloud_notes_delete_btn))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteNoteConfirm = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.doc_editor_action_cancel))
                }
            }
        )
    }

    if (state.hasNoteConflict412) {
        AlertDialog(
            onDismissRequest = viewModel::dismissNoteConflictDialog,
            title = { Text(stringResource(R.string.nextcloud_notes_conflict_title)) },
            text = { Text(stringResource(R.string.nextcloud_notes_conflict_body)) },
            confirmButton = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TextButton(
                        onClick = viewModel::resolveNoteConflictReloadServer,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.nextcloud_notes_conflict_reload))
                    }
                    OutlinedButton(
                        onClick = viewModel::resolveNoteConflictSaveAsCopy,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.nextcloud_notes_conflict_copy))
                    }
                    Button(
                        onClick = viewModel::resolveNoteConflictOverwriteServer,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.nextcloud_notes_conflict_overwrite))
                    }
                }
            }
        )
    }

    if (showCompareSheet) {
        ModalBottomSheet(onDismissRequest = { showCompareSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.diff_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = {
                        showCompareSheet = false
                        compareFileLauncher.launch(arrayOf("*/*"))
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.diff_option_pick_file))
                }
                if (state.canCompareNextcloudVersions) {
                    OutlinedButton(
                        onClick = {
                            showCompareSheet = false
                            viewModel.openNextcloudVersionsForCompare()
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.diff_option_nextcloud_version))
                    }
                }
                Spacer(Modifier.heightIn(min = 8.dp))
            }
        }
    }

    if (state.isVersionsSheetOpen) {
        AlertDialog(
            onDismissRequest = viewModel::dismissNextcloudVersionsSheet,
            title = { Text(stringResource(R.string.diff_versions_title)) },
            text = {
                when {
                    state.isVersionsLoading -> {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp))
                            Text(stringResource(R.string.diff_versions_loading))
                        }
                    }
                    state.nextcloudVersions.isEmpty() -> {
                        Text(stringResource(R.string.diff_versions_empty))
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 280.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(state.nextcloudVersions.size) { idx ->
                                val ver = state.nextcloudVersions[idx]
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable { viewModel.compareWithNextcloudVersion(ver) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "v${ver.versionId}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = Formatter.formatShortFileSize(context, ver.sizeBytes),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::dismissNextcloudVersionsSheet) {
                    Text(stringResource(R.string.doc_editor_action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiffComparePane(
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
        if (visibleRows.isNotEmpty()) {
            diffListState.scrollToItem(mappedIdx)
        }
    }

    val addedBg = if (isDark) Color(0xFF173A26) else Color(0xFFDFF6E6)
    val deletedBg = if (isDark) Color(0xFF471E22) else Color(0xFFFBE1E3)
    val modifiedBg = if (isDark) Color(0xFF3E3114) else Color(0xFFFFF2CC)
    val modifiedHiBg = if (isDark) Color(0xFF705310) else Color(0xFFFFDF80)
    val neutralBg = MaterialTheme.colorScheme.surface

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (result.hasChanges) {
                            stringResource(
                                R.string.diff_stats_summary,
                                result.addedCount,
                                result.deletedCount,
                                result.modifiedCount
                            )
                        } else {
                            stringResource(R.string.diff_no_differences)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (result.hunkRowIndices.isNotEmpty()) {
                        IconButton(onClick = onPrevHunk) {
                            Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(R.string.diff_prev_change_cd))
                        }
                        Text(
                            text = stringResource(
                                R.string.diff_hunk_counter,
                                (activeHunkIndex + 1).coerceAtLeast(1),
                                result.hunkRowIndices.size
                            ),
                            style = MaterialTheme.typography.labelMedium
                        )
                        IconButton(onClick = onNextHunk) {
                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.diff_next_change_cd))
                        }
                    }
                    TextButton(onClick = onExit, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.diff_exit_compare))
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = leftLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = rightLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        HorizontalDivider()

        LazyColumn(
            state = diffListState,
            modifier = Modifier.fillMaxSize()
        ) {
            items(visibleRows.size, key = { visibleRows[it].rowIndex }) { idx ->
                val row = visibleRows[idx]
                DiffRowItem(
                    row = row,
                    stacked = stackedLayout,
                    neutralBg = neutralBg,
                    addedBg = addedBg,
                    deletedBg = deletedBg,
                    modifiedBg = modifiedBg,
                    modifiedHiBg = modifiedHiBg
                )
            }
        }
    }
}

@Composable
private fun DiffRowItem(
    row: DiffAlignedRow,
    stacked: Boolean,
    neutralBg: Color,
    addedBg: Color,
    deletedBg: Color,
    modifiedBg: Color,
    modifiedHiBg: Color
) {
    val leftBg = when (row.kind) {
        DiffRowKind.DELETED -> deletedBg
        DiffRowKind.MODIFIED -> modifiedBg
        else -> neutralBg
    }
    val rightBg = when (row.kind) {
        DiffRowKind.ADDED -> addedBg
        DiffRowKind.MODIFIED -> modifiedBg
        else -> neutralBg
    }
    val leftText = remember(row.leftText, row.leftHighlights, modifiedHiBg) {
        buildHighlightedDiffText(row.leftText, row.leftHighlights, modifiedHiBg)
    }
    val rightText = remember(row.rightText, row.rightHighlights, modifiedHiBg) {
        buildHighlightedDiffText(row.rightText, row.rightHighlights, modifiedHiBg)
    }
    if (stacked) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (row.leftLineNumber != null) {
                DiffCell(
                    lineNum = row.leftLineNumber,
                    prefix = if (row.kind == DiffRowKind.DELETED || row.kind == DiffRowKind.MODIFIED) "-" else " ",
                    text = leftText,
                    bg = leftBg,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (row.rightLineNumber != null && row.kind != DiffRowKind.UNCHANGED) {
                DiffCell(
                    lineNum = row.rightLineNumber,
                    prefix = "+",
                    text = rightText,
                    bg = rightBg,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    } else {
        Row(modifier = Modifier.fillMaxWidth()) {
            DiffCell(
                lineNum = row.leftLineNumber,
                prefix = when (row.kind) {
                    DiffRowKind.DELETED -> "-"
                    DiffRowKind.MODIFIED -> "~"
                    else -> " "
                },
                text = leftText,
                bg = leftBg,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
            DiffCell(
                lineNum = row.rightLineNumber,
                prefix = when (row.kind) {
                    DiffRowKind.ADDED -> "+"
                    DiffRowKind.MODIFIED -> "~"
                    else -> " "
                },
                text = rightText,
                bg = rightBg,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun DiffCell(
    lineNum: Int?,
    prefix: String,
    text: AnnotatedString,
    bg: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = lineNum?.toString()?.padStart(3, ' ') ?: "   ",
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = prefix,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = text,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp),
            modifier = Modifier.weight(1f)
        )
    }
}

private fun buildHighlightedDiffText(
    raw: String,
    spans: List<InlineDiffSpan>,
    highlightBg: Color
): AnnotatedString = if (spans.isEmpty()) {
    AnnotatedString(raw)
} else {
    buildAnnotatedString {
        append(raw)
        for (span in spans) {
            val s = span.start.coerceIn(0, raw.length)
            val e = span.endExclusive.coerceIn(s, raw.length)
            if (e > s) {
                addStyle(SpanStyle(background = highlightBg), s, e)
            }
        }
    }
}
