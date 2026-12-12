package com.danielsapps.suite1337.ui.books

import android.net.Uri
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.tts.NeuralM4bExportOptions
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StableSearchTextField
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState
import com.danielsapps.suite1337.ui.gallery.FolderCategoryAndVisibilitySheet
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BooksDocsShelfScreen(
    viewModel: BooksDocsShelfViewModel,
    remoteImageLoader: ImageLoader,
    onOpenEpub: (Uri, String) -> Unit,
    onOpenPdf: (Uri, String) -> Unit,
    onOpenComic: (Uri, String) -> Unit,
    onOpenTextDoc: (Uri, String) -> Unit,
    onOpenOpdsBrowser: () -> Unit,
    onOpenPaperlessBrowser: () -> Unit,
    onRequestPrivacyUnlock: (String, () -> Unit) -> Unit,
    onRefreshTtsAvailability: (suspend () -> Boolean)? = null,
    onEnqueueNeuralM4b: ((ShelfEntry, NeuralM4bExportOptions) -> Unit)? = null,
    onOpenTtsModelManager: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var showOptionsSheet by remember { mutableStateOf(false) }
    var editingFolderRule by remember { mutableStateOf<ShelfFolderSummary?>(null) }
    var m4bTargetEntry by remember { mutableStateOf<ShelfEntry?>(null) }
    var isTtsModelAvailable by remember { mutableStateOf(true) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.books_shelf_title),
                subtitle = stringResource(R.string.books_shelf_subtitle),
                actions = {
                    IconButton(onClick = { showOptionsSheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = stringResource(R.string.books_shelf_options_title)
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
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StableSearchTextField(
                initialQuery = state.searchQuery,
                onQueryChanged = viewModel::setSearchQuery,
                placeholderText = stringResource(R.string.books_shelf_search_hint),
                modifier = Modifier.fillMaxWidth()
            )

            if (state.isLoading || state.isOpeningRemote) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            state.errorMessage?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = err.asString(context),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = viewModel::clearError) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                }
            }

            if (state.visibleEntries.isEmpty() && !state.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            text = stringResource(R.string.books_shelf_empty),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = viewModel::refresh,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null)
                            Text(
                                text = stringResource(R.string.common_retry_now),
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            } else if (state.groupByFolders) {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.folderSummaries, key = { it.folderKey }) { folder ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { editingFolderRule = folder },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = folder.folderName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = pluralStringResource(R.plurals.gallery_items_count, folder.itemCount, folder.itemCount),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                StatusBadgeChip(text = stringResource(folder.categoryType.labelRes))
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.visibleEntries, key = { it.id }) { entry ->
                        ShelfEntryCard(
                            entry = entry,
                            remoteImageLoader = remoteImageLoader,
                            onClick = {
                                viewModel.stageAndOpenEntry(entry) { uri, ext, title ->
                                    val cleanExt = ext.lowercase(java.util.Locale.US)
                                    when {
                                        cleanExt in setOf("docx", "odt") -> onOpenEpub(uri, title)
                                        BooksDocsShelfViewModel.classifyFormat(ext) == BooksDocsFormatFilter.EBOOKS -> onOpenEpub(uri, title)
                                        BooksDocsShelfViewModel.classifyFormat(ext) == BooksDocsFormatFilter.PDFS -> onOpenPdf(uri, title)
                                        BooksDocsShelfViewModel.classifyFormat(ext) == BooksDocsFormatFilter.COMICS -> onOpenComic(uri, title)
                                        else -> onOpenTextDoc(uri, title)
                                    }
                                }
                            },
                            onGenerateM4b = if (onEnqueueNeuralM4b != null && entry.formatFilter != BooksDocsFormatFilter.COMICS) {
                                {
                                    scope.launch {
                                        isTtsModelAvailable = onRefreshTtsAvailability?.invoke() ?: true
                                        m4bTargetEntry = entry
                                    }
                                }
                            } else null
                        )
                    }
                }
            }
        }
    }

    if (showOptionsSheet) {
        val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showOptionsSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = stringResource(R.string.books_shelf_options_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                Text(stringResource(R.string.books_shelf_section_format), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BooksDocsFormatFilter.entries.forEach { fmt ->
                        FilterChip(
                            selected = state.formatFilter == fmt,
                            onClick = { viewModel.setFormatFilter(fmt) },
                            label = { Text(stringResource(fmt.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                Text(stringResource(R.string.books_shelf_section_source), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BooksDocsSourceFilter.entries.forEach { src ->
                        FilterChip(
                            selected = state.sourceFilter == src,
                            onClick = { viewModel.setSourceFilter(src) },
                            label = { Text(stringResource(src.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                Text(stringResource(R.string.gallery_options_sort_by), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BooksDocsSortMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.sortMode == mode,
                            onClick = { viewModel.setSortMode(mode) },
                            label = { Text(stringResource(mode.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                HorizontalDivider()

                ShelfOptionSwitchRow(
                    label = stringResource(R.string.books_shelf_group_by_folders),
                    checked = state.groupByFolders,
                    onCheckedChange = viewModel::setGroupByFolders
                )
                ShelfOptionSwitchRow(
                    label = stringResource(R.string.gallery_options_eligible_only),
                    checked = state.eligibleFoldersOnly,
                    onCheckedChange = viewModel::setEligibleFoldersOnly
                )
                ShelfOptionSwitchRow(
                    label = stringResource(R.string.gallery_options_show_hidden),
                    checked = state.showHiddenFolders,
                    onCheckedChange = { target ->
                        if (target) {
                            onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                                viewModel.setShowHiddenFolders(true)
                            }
                        } else {
                            viewModel.setShowHiddenFolders(false)
                        }
                    }
                )

                val firstLocalFolder = state.folderSummaries.firstOrNull { !it.folderKey.startsWith("remote:") }
                if (firstLocalFolder != null) {
                    OutlinedButton(
                        onClick = {
                            showOptionsSheet = false
                            editingFolderRule = firstLocalFolder
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Category, contentDescription = null)
                        Text(
                            text = stringResource(R.string.folder_rules_action_label),
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showOptionsSheet = false; viewModel.refresh() }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.books_shelf_refresh_action))
                    }
                    if (state.opdsConfigured) {
                        OutlinedButton(onClick = { showOptionsSheet = false; onOpenOpdsBrowser() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.books_shelf_open_opds))
                        }
                    }
                    if (state.paperlessConfigured) {
                        OutlinedButton(onClick = { showOptionsSheet = false; onOpenPaperlessBrowser() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.books_shelf_open_paperless))
                        }
                    }
                }
            }
        }
    }

    editingFolderRule?.let { folder ->
        FolderCategoryAndVisibilitySheet(
            targetTitle = folder.folderName,
            folderKeys = listOf(folder.folderKey),
            rulesSnapshot = state.rulesSnapshot,
            highlightScope = FolderVisibilityScope.BOOKS_DOCS,
            onApply = { categoryOverride, visibilityChanges ->
                viewModel.applyFolderRules(
                    folderKeys = listOf(folder.folderKey),
                    categoryOverride = categoryOverride,
                    visibilityChanges = visibilityChanges
                )
            },
            onDismiss = { editingFolderRule = null }
        )
    }

    m4bTargetEntry?.let { entry ->
        GenerateNeuralM4bSheet(
            initialTitle = entry.title,
            isTtsModelAvailable = isTtsModelAvailable,
            onOpenTtsModelManager = onOpenTtsModelManager,
            onDismiss = { m4bTargetEntry = null },
            onConfirm = { options ->
                onEnqueueNeuralM4b?.invoke(entry, options)
                scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.reader_m4b_queued_toast)) }
            }
        )
    }
}

@Composable
private fun ShelfEntryCard(
    entry: ShelfEntry,
    remoteImageLoader: ImageLoader,
    onClick: () -> Unit,
    onGenerateM4b: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val badgeText = when {
        entry.isFinished -> stringResource(R.string.books_shelf_progress_finished)
        entry.progressDuration > 0L && entry.progressPosition > 0L ->
            stringResource(R.string.books_shelf_progress_percent, (entry.progressFraction * 100f).toInt())
        else -> stringResource(R.string.books_shelf_progress_new)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (entry.remoteCoverModel != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context).data(entry.remoteCoverModel).build(),
                    imageLoader = remoteImageLoader,
                    contentDescription = entry.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 44.dp, height = 60.dp)
                        .clip(RoundedCornerShape(6.dp))
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(width = 44.dp, height = 60.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = when (entry.formatFilter) {
                                BooksDocsFormatFilter.PDFS -> Icons.Rounded.PictureAsPdf
                                BooksDocsFormatFilter.OFFICE_TEXT -> Icons.Rounded.Description
                                else -> Icons.AutoMirrored.Rounded.MenuBook
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${entry.subtitle} • ${entry.extension.uppercase(Locale.US)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusBadgeChip(text = badgeText)
                    StatusBadgeChip(text = stringResource(entry.source.labelRes))
                }
            }
            if (onGenerateM4b != null) {
                IconButton(
                    onClick = onGenerateM4b,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Headphones,
                        contentDescription = stringResource(R.string.books_shelf_generate_m4b_cd),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfOptionSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
