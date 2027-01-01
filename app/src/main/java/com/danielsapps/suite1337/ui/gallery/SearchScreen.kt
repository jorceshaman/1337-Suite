package com.danielsapps.suite1337.ui.gallery

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.SearchMatchResult
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.TagCountRow
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StableSearchTextField
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlin.collections.forEach

private val QUICK_EXTENSION_FILTERS = listOf("JPG", "PNG", "DNG", "JXL", "AVIF", "MP4", "MKV", "GIF")

@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    isAutoTaggerInstalled: Boolean = true,
    idleScreenshotOcrEnabled: Boolean = false,
    onToggleIdleScreenshotOcr: ((Boolean) -> Unit)? = null,
    onIndexScreenshotsNow: (() -> Unit)? = null,
    onOpenSemanticModelManager: (() -> Unit)? = null,
    onOpenAutoTaggerModels: (() -> Unit)? = null,
    onOpenAutoTagLibrary: (() -> Unit)? = null,
    onOpenViewer: (bucketId: String, itemId: String) -> Unit,
    onComparePhotos: ((List<Uri>) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    SearchScreenContent(
        state = state,
        isAutoTaggerInstalled = isAutoTaggerInstalled,
        idleScreenshotOcrEnabled = idleScreenshotOcrEnabled,
        onToggleIdleScreenshotOcr = onToggleIdleScreenshotOcr,
        onIndexScreenshotsNow = onIndexScreenshotsNow,
        onOpenSemanticModelManager = onOpenSemanticModelManager,
        onOpenAutoTaggerModels = onOpenAutoTaggerModels,
        onOpenAutoTagLibrary = onOpenAutoTagLibrary,
        onQueryChange = viewModel::updateQuery,
        onToggleTagChip = viewModel::toggleTagChip,
        onSelectExtension = viewModel::selectExtensionFilter,
        onSelectModeFilter = viewModel::selectModeFilter,
        onClearFilters = viewModel::clearAllFilters,
        onClearScopedFolder = viewModel::clearScopedFolder,
        onPinchColumns = viewModel::setMediaGridColumns,
        onToggleThumbnailFit = viewModel::toggleThumbnailFitMode,
        onItemClick = { item ->
            if (state.isSelectionMode) {
                viewModel.toggleSelectItem(item.id)
            } else {
                val tsMs = state.results.firstOrNull { it.item.id == item.id }?.matchedSpokenTimestampMs
                if (tsMs != null && tsMs > 0L) {
                    com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge
                        .postPendingSeekTimestampMs(item.uri.toString(), tsMs)
                }
                val visibleItems = state.results.distinctBy { it.item.id }.map { it.item }
                val searchScopeKey = "gallery:search:${state.scopedBucketId.orEmpty().ifBlank { "all" }}"
                val session = com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.createCustomCollectionSession(
                    sourceScopeKey = searchScopeKey,
                    items = visibleItems,
                    tappedItemUri = item.uri.toString(),
                    tappedItemId = item.id,
                    sortOption = state.sortOption,
                    searchQuery = state.query
                )
                onOpenViewer(session.sessionKey, item.id)
            }
        },
        onItemLongClick = { item ->
            viewModel.toggleSelectItem(item.id)
        },
        onClearSelection = viewModel::clearSelection,
        onCompareSelected = onComparePhotos?.let { compare ->
            {
                val photos = state.results
                    .map { it.item }
                    .filter { it.id in state.selectedItemIds && !it.isVideo && !it.isAudio }
                    .map { it.uri }
                if (photos.size in 2..4) {
                    viewModel.clearSelection()
                    compare(photos)
                }
            }
        },
        onBack = onBack
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun SearchScreenContent(
    state: SearchUiState,
    isAutoTaggerInstalled: Boolean = true,
    idleScreenshotOcrEnabled: Boolean = false,
    onToggleIdleScreenshotOcr: ((Boolean) -> Unit)? = null,
    onIndexScreenshotsNow: (() -> Unit)? = null,
    onOpenSemanticModelManager: (() -> Unit)? = null,
    onOpenAutoTaggerModels: (() -> Unit)? = null,
    onOpenAutoTagLibrary: (() -> Unit)? = null,
    onQueryChange: (String) -> Unit,
    onToggleTagChip: (String) -> Unit,
    onSelectExtension: (String?) -> Unit,
    onSelectModeFilter: (SearchModeFilter) -> Unit = {},
    onClearFilters: () -> Unit,
    onItemClick: (GalleryMediaItem) -> Unit,
    onItemLongClick: (GalleryMediaItem) -> Unit,
    onClearSelection: () -> Unit,
    onCompareSelected: (() -> Unit)? = null,
    onClearScopedFolder: (() -> Unit)? = null,
    onPinchColumns: ((Int) -> Unit)? = null,
    onToggleThumbnailFit: (() -> Unit)? = null,
    onBack: () -> Unit
) {
    val selectedPhotosCount = remember(state.results, state.selectedItemIds) {
        state.results.count { it.item.id in state.selectedItemIds && !it.item.isVideo && !it.item.isAudio }
    }
    val dedupedResults = remember(state.results) {
        state.results.distinctBy { it.item.id }
    }
    val dedupedTags = remember(state.suggestedTags) {
        state.suggestedTags.distinctBy { it.tag.lowercase() }
    }
    val focusRequester = remember { FocusRequester() }
    var clearSearchSignal by remember { mutableIntStateOf(0) }
    val clampedCols = GalleryGridSizing.clampMediaColumns(state.mediaGridColumns)
    val density = LocalDensity.current
    val searchScopeKey = "gallery:search:${state.scopedBucketId.orEmpty().ifBlank { "all" }}"
    val leadingSearchHeaders = remember(state.scopedBucketId, state.isIndexingExif, state.untaggedPhotoCount, dedupedTags.size, isAutoTaggerInstalled, onOpenAutoTagLibrary, onOpenAutoTaggerModels) {
        var c = 2
        if (!state.scopedBucketId.isNullOrBlank() || state.isIndexingExif) c++
        if (onOpenAutoTagLibrary != null && state.untaggedPhotoCount > 0) c++
        if (dedupedTags.isNotEmpty() || (!isAutoTaggerInstalled && onOpenAutoTaggerModels != null && onOpenAutoTagLibrary == null)) c++
        c
    }
    val resultIds = remember(dedupedResults) { dedupedResults.map { it.item.id } }
    val searchKeyExtractor: (Any?) -> String? = remember {
        { key -> (key as? String)?.takeIf { it.startsWith("res_") }?.removePrefix("res_") }
    }
    val searchGridState = rememberViewerReturnLazyGridState(
        scopeKey = searchScopeKey,
        totalItemCount = dedupedResults.size,
        currentItemIds = resultIds,
        leadingHeaderSlots = leadingSearchHeaders,
        visibleKeyExtractor = searchKeyExtractor
    )
    val sortResetTracker = remember(searchScopeKey) {
        com.danielsapps.suite1337.core.gallery.GallerySortScrollResetTracker(state.sortOption)
    }
    LaunchedEffect(state.sortOption) {
        if (sortResetTracker.onSortOptionObserved(state.sortOption)) {
            ViewerReturnScrollCoordinator.Default.clearScope(searchScopeKey)
            searchGridState.scrollToItem(0, 0)
        }
    }
    LaunchedEffect(dedupedResults.firstOrNull()?.item?.id, dedupedResults.lastOrNull()?.item?.id, dedupedResults.size) {
        if (sortResetTracker.onListOrderChanged()) {
            searchGridState.scrollToItem(0, 0)
        }
    }
    LaunchedEffect(searchGridState.isScrollInProgress) {
        if (searchGridState.isScrollInProgress) sortResetTracker.onUserScrollStarted()
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = if (state.isSelectionMode) {
                    pluralStringResource(
                        R.plurals.gallery_selected_count,
                        state.selectedItemIds.size,
                        state.selectedItemIds.size
                    )
                } else {
                    stringResource(R.string.drawer_item_gallery_search)
                },
                onBack = onBack,
                navigationIconOverride = if (state.isSelectionMode) {
                    {
                        IconButton(onClick = onClearSelection) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = stringResource(R.string.gallery_action_clear_selection)
                            )
                        }
                    }
                } else {
                    null
                },
                actions = {
                    if (state.isSelectionMode && selectedPhotosCount in 2..4 && onCompareSelected != null) {
                        Button(
                            onClick = onCompareSelected,
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Compare,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                stringResource(R.string.gallery_action_compare),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    } else {
                        if (onToggleThumbnailFit != null) {
                            ThumbnailFitToggleIconButton(
                                fitMode = state.thumbnailFitMode,
                                onToggle = onToggleThumbnailFit
                            )
                        }
                        if (state.isQueryActive) {
                            TextButton(
                                onClick = {
                                    clearSearchSignal++
                                    onClearFilters()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.common_clear))
                            }
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding()
        ) {
            // Single permanently mounted search node outside LazyVerticalGrid so typing is never interrupted.
            StableSearchTextField(
                initialQuery = state.query,
                onQueryChanged = onQueryChange,
                placeholderText = stringResource(R.string.search_input_hint),
                clearSignal = clearSearchSignal,
                autoFocusIfEmpty = state.scopedBucketId.isNullOrBlank(),
                focusRequester = focusRequester,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    SearchModeFilter.ALL to R.string.search_mode_all,
                    SearchModeFilter.SEMANTIC_AI to R.string.search_mode_semantic_ai,
                    SearchModeFilter.SCREENSHOT_OCR to R.string.search_mode_screenshots_ocr,
                    SearchModeFilter.SPOKEN_VIDEO to R.string.search_mode_spoken_video
                ).forEach { (mode, labelRes) ->
                    FilterChip(
                        selected = state.modeFilter == mode,
                        onClick = { onSelectModeFilter(mode) },
                        label = { Text(stringResource(labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val spacingPx = with(density) { 8.dp.roundToPx() }
                val paddingPx = with(density) { 24.dp.roundToPx() }
                val containerWidthPx = with(density) { maxWidth.roundToPx() } - paddingPx
                val targetThumbnailPx = remember(containerWidthPx, clampedCols, spacingPx, state.thumbnailFitMode) {
                    GalleryGridSizing.computeTargetThumbnailPx(
                        containerWidthPx = containerWidthPx,
                        columns = clampedCols,
                        spacingPx = spacingPx,
                        fitMode = state.thumbnailFitMode
                    )
                }
                LazyVerticalGrid(
                    state = searchGridState,
                    columns = GridCells.Fixed(clampedCols),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = 4.dp,
                        bottom = 24.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .pinchToZoomGridColumns(
                            currentColumns = clampedCols,
                            minColumns = GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS,
                            maxColumns = GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS,
                            onColumnsChanged = { next -> onPinchColumns?.invoke(next) }
                        )
                ) {
                    if (state.modeFilter == SearchModeFilter.SCREENSHOT_OCR && (onToggleIdleScreenshotOcr != null || onIndexScreenshotsNow != null)) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "screenshot_ocr_header") {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (onToggleIdleScreenshotOcr != null) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = stringResource(R.string.search_screenshot_ocr_idle_toggle),
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                                            )
                                            com.danielsapps.suite1337.ui.components.SuiteSwitch(
                                                checked = idleScreenshotOcrEnabled,
                                                onCheckedChange = onToggleIdleScreenshotOcr
                                            )
                                        }
                                    }
                                    if (onIndexScreenshotsNow != null) {
                                        OutlinedButton(
                                            onClick = onIndexScreenshotsNow,
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Text(stringResource(R.string.search_screenshot_ocr_index_now))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.modeFilter == SearchModeFilter.SEMANTIC_AI && !state.semanticModelInstalled) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "semantic_missing_model_header") {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.search_semantic_model_missing_body),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (onOpenSemanticModelManager != null) {
                                            OutlinedButton(
                                                onClick = onOpenSemanticModelManager,
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Text(stringResource(R.string.search_semantic_download_btn))
                                            }
                                        }
                                        if (onOpenAutoTagLibrary != null) {
                                            OutlinedButton(
                                                onClick = onOpenAutoTagLibrary,
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Text(stringResource(R.string.search_semantic_autotag_btn))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!state.scopedBucketId.isNullOrBlank() || state.isIndexingExif) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "search_meta_header") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!state.scopedBucketId.isNullOrBlank()) {
                                    FilterChip(
                                        selected = true,
                                        onClick = { onClearScopedFolder?.invoke() },
                                        label = {
                                            Text(
                                                stringResource(
                                                    R.string.search_scoped_folder_chip,
                                                    state.scopedFolderName ?: state.scopedBucketId
                                                )
                                            )
                                        },
                                        trailingIcon = {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = stringResource(R.string.common_clear),
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }

                                if (state.isIndexingExif) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        Text(
                                            text = stringResource(R.string.search_indexing_exif),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

            // Extension quick-filter chips
            item(span = { GridItemSpan(maxLineSpan) }, key = "extension_chips") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.search_section_formats),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        QUICK_EXTENSION_FILTERS.forEach { ext ->
                            val selected = state.selectedExtension.equals(ext, ignoreCase = true)
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectExtension(ext) },
                                label = { Text(ext) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }

            // Untagged photos Auto-Tag action banner
            if (onOpenAutoTagLibrary != null && state.untaggedPhotoCount > 0) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "auto_tag_untagged_banner") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.ai_autotag_search_banner_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = pluralStringResource(
                                    R.plurals.ai_autotag_untagged_count,
                                    state.untaggedPhotoCount,
                                    state.untaggedPhotoCount
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(
                                    onClick = onOpenAutoTagLibrary,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                                    Text(stringResource(R.string.ai_autotag_title))
                                }
                            }
                        }
                    }
                }
            }

            // Suggested Room AI / User Tag filter chips (when tags exist)
            if (dedupedTags.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "ai_tag_chips") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.search_section_tags),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            dedupedTags.forEach { row ->
                                val selected = state.selectedTags.any { it.equals(row.tag, ignoreCase = true) }
                                FilterChip(
                                    selected = selected,
                                    onClick = { onToggleTagChip(row.tag) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.AutoAwesome,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    label = {
                                        Text(stringResource(R.string.search_tag_count, row.tag, row.itemCount))
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                }
            } else if (!isAutoTaggerInstalled && onOpenAutoTaggerModels != null && onOpenAutoTagLibrary == null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "ai_tagger_gate") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.search_tagger_gate_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.search_tagger_gate_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = onOpenAutoTaggerModels,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.search_download_import_model))
                            }
                        }
                    }
                }
            }

            // Status / Empty state header
            item(span = { GridItemSpan(maxLineSpan) }, key = "results_header") {
                if (!state.isQueryActive) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.search_library_items_count,
                                    state.totalLibraryCount,
                                    state.totalLibraryCount
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.search_offline_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (dedupedResults.isEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.search_no_results_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.search_no_results_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Text(
                        text = stringResource(
                            R.string.search_results_compare_hint,
                            pluralStringResource(R.plurals.search_results_count, dedupedResults.size, dedupedResults.size)
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Result Grid Cells
            items(
                items = dedupedResults,
                key = { "res_${it.item.id}" }
            ) { match ->
                val item = match.item
                val isSelected = item.id in state.selectedItemIds
                SearchResultCard(
                    match = match,
                    isSelected = isSelected,
                    thumbnailFitMode = state.thumbnailFitMode,
                    targetThumbnailPx = targetThumbnailPx,
                    compactMode = clampedCols >= 5,
                    onClick = {
                        if (!state.isSelectionMode) {
                            searchGridState.recordGalleryViewerOpen(searchScopeKey, item.id, visibleKeyExtractor = searchKeyExtractor)
                        }
                        onItemClick(item)
                    },
                    onLongClick = { onItemLongClick(item) }
                )
            }
            }
        }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchResultCard(
    match: SearchMatchResult,
    isSelected: Boolean,
    thumbnailFitMode: ThumbnailFitMode,
    targetThumbnailPx: Int,
    compactMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    val item = match.item
    val request = remember(item.uri, item.dateModifiedSec, targetThumbnailPx) {
        ImageRequest.Builder(context)
            .data(item.coilModel)
            .size(targetThumbnailPx, targetThumbnailPx)
            .build()
    }
    val imageContainerColor = if (thumbnailFitMode == ThumbnailFitMode.NO_CROP) {
        MaterialTheme.colorScheme.surfaceContainerHighest
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val imageScale = if (thumbnailFitMode == ThumbnailFitMode.NO_CROP) {
        ContentScale.Fit
    } else {
        ContentScale.Crop
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isSelected) {
                    Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                } else Modifier
            )
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .background(imageContainerColor)
            ) {
                AsyncImage(
                    model = request,
                    contentDescription = item.displayName,
                    contentScale = imageScale,
                    modifier = Modifier.fillMaxSize()
                )
                if (item.isVideo) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.72f),
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = formatShortDuration(item.durationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White
                            )
                        }
                    }
                }
                if (isSelected) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        shape = CircleShape,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = stringResource(R.string.gallery_action_selected_desc),
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (!compactMode) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val badge = match.matchBadges.firstOrNull()?.asString() ?: item.bucketName
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun SearchScreenPreview() {
    _1337VideoEditorTheme {
        val sampleItem = GalleryMediaItem(
            id = "1",
            mediaStoreId = 1L,
            uri = Uri.parse("content://media/external/images/media/1"),
            displayName = "PXL_20261015_sunset.dng",
            mimeType = "image/x-adobe-dng",
            extension = "dng",
            bucketId = "cam",
            bucketName = "Camera",
            relativePath = "DCIM/Camera",
            sizeBytes = 18_500_000L,
            dateModifiedSec = 1_760_553_045L,
            dateTakenMs = 1_760_553_045_000L,
            width = 4032,
            height = 3024,
            durationMs = 0L,
            isVideo = false
        )
        SearchScreenContent(
            state = SearchUiState(
                query = "sunset 2026",
                suggestedTags = listOf(
                    TagCountRow("sunset", 12),
                    TagCountRow("dog", 8),
                    TagCountRow("mountain", 5)
                ),
                results = listOf(
                    SearchMatchResult(
                        item = sampleItem,
                        matchBadges = listOf(
                            UiText.StringResource(R.string.search_badge_ai_tag, "sunset"),
                            UiText.DynamicString("October 2026")
                        )
                    )
                ),
                totalLibraryCount = 248
            ),
            onQueryChange = {},
            onToggleTagChip = {},
            onSelectExtension = {},
            onClearFilters = {},
            onItemClick = {},
            onItemLongClick = {},
            onClearSelection = {},
            onCompareSelected = {},
            onBack = {}
        )
    }
}
