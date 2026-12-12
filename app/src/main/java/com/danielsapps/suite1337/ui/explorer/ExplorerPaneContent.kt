package com.danielsapps.suite1337.ui.explorer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerSortField
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.VirtualServerAccountEntry
import com.danielsapps.suite1337.core.explorer.apk.ApkArchiveIconFetcher
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRowDisplayPrecomputer
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbReadyRegistry
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressState
import com.danielsapps.suite1337.core.remote.smb.ExplorerViewportSnapshot
import com.danielsapps.suite1337.core.remote.smb.PARENT_FOLDER_ROW_KEY
import com.danielsapps.suite1337.core.remote.smb.PrecomputedViewportLookup
import com.danielsapps.suite1337.core.settings.ExplorerBackScrollBehavior
import com.danielsapps.suite1337.ui.components.StableSearchTextField
import com.danielsapps.suite1337.ui.gallery.pinchToZoomGridColumns
import java.io.File
import java.text.NumberFormat
import kotlin.math.abs
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)
@Composable
fun ExplorerPaneContent(
    pane: ExplorerPane,
    isDualPane: Boolean,
    isFocused: Boolean,
    tab: ExplorerTabState,
    allTabs: List<ExplorerTabState>,
    content: ExplorerTabContentState,
    mount: ExplorerMount?,
    viewMode: ExplorerViewMode,
    selectedKeys: Set<String>,
    selectionCount: Int,
    imageLoader: ImageLoader,
    onFocusPane: () -> Unit,
    onSelectPaneTab: (Int) -> Unit,
    onNavigateUp: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onNodeClick: (ExplorerNode) -> Unit,
    onNodeLongClick: (ExplorerNode) -> Unit,
    onNodeSecondaryClick: (ExplorerNode) -> Unit = onNodeLongClick,
    onMountSafClick: () -> Unit,
    onRetryClick: () -> Unit = {},
    onPullToRefresh: () -> Unit = onRetryClick,
    onAllowLocalNetworkClick: () -> Unit = onRetryClick,
    onEditServerClick: (() -> Unit)? = null,
    onCopyTechnicalDetails: (String) -> Unit = {},
    onEnableAllFilesAccessClick: () -> Unit,
    onCopyToOppositePane: () -> Unit,
    onMoveToOppositePane: () -> Unit,
    onCreateFolderClick: () -> Unit,
    onExtractArchive: (() -> Unit)? = null,
    onCloseArchive: () -> Unit = {},
    hasShizukuMount: Boolean = false,
    hasRootMount: Boolean = false,
    onOpenViaShizuku: () -> Unit = {},
    onOpenViaRoot: () -> Unit = {},
    apkIconFetcher: ApkArchiveIconFetcher? = null,
    apkStagingDir: File? = null,
    modifier: Modifier = Modifier,
    mediaGridColumns: Int = GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS,
    thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    onPinchGridColumns: (Int) -> Unit = {},
    initialScrollPosition: Pair<Int, Int> = 0 to 0,
    onScrollPositionChanged: (Int, Int) -> Unit = { _, _ -> },
    onFolderScrollChanged: ((folderKey: String, idx: Int, off: Int, anchorNodeKey: String?) -> Unit)? = null,
    onRecordViewportSnapshot: ((folderKey: String, idx: Int, off: Int, anchorNodeKey: String?, visibleEntryNames: List<String>, hasParentFolderRow: Boolean) -> Unit)? = null,
    isTransitionConsumed: ((Long) -> Boolean)? = null,
    onConsumeTransition: ((Long) -> Unit)? = null,
    onConsumeViewerReturn: ((entries: List<ExplorerNode>, hasParentRow: Boolean) -> Pair<Int, Int>?)? = null,
    scrollCommand: PendingFolderScrollCommand? = null,
    backScrollBehavior: ExplorerBackScrollBehavior = ExplorerBackScrollBehavior.RETURN_TO_PREVIOUS_SPOT,
    sortField: ExplorerSortField = ExplorerSortField.NATURAL_NUMERIC,
    thumbReadyRegistry: ExplorerThumbReadyRegistry? = null,
    remoteThumbMode: ExplorerRemoteThumbMode = ExplorerRemoteThumbMode.SHARED_PACK,
    onVisibleRangeChanged: (IntRange) -> Unit = {},
    onVisibleViewportChanged: (ExplorerViewportSnapshot) -> Unit = { onVisibleRangeChanged(it.visibleRange) },
    onEnterManualSmbShare: (String) -> Unit = {},
    onOpenVirtualServer: (VirtualServerAccountEntry) -> Unit = {},
    onEditVirtualServer: (VirtualServerAccountEntry) -> Unit = {},
    onTestVirtualServer: (VirtualServerAccountEntry) -> Unit = {},
    onRemoveVirtualServer: (VirtualServerAccountEntry) -> Unit = {},
    onAddVirtualServer: () -> Unit = {},
    serverLabelOrHost: String = "",
    showThumbnails: Boolean = true,
    thumbnailProgress: ExplorerThumbnailProgressState = ExplorerThumbnailProgressState.IDLE,
    onStopThumbnailProgress: () -> Unit = {}
) {
    val isVirtualRoot = VirtualProtocolRoots.isVirtualMountId(tab.mountId)
    val isSearchResultView = tab.isSearchOpen && tab.searchQuery.isNotBlank()
    val canonicalFolderKey = remember(tab.mountId, tab.currentPath) {
        "${tab.mountId}::${ExplorerPathUtils.normalizePath(tab.currentPath)}"
    }
    val displayedNodes = if (tab.searchQuery.isBlank()) content.nodes else (content.searchResults ?: content.nodes)
    val showParentRow = remember(isVirtualRoot, isSearchResultView, tab.currentPath, mount?.rootPath, tab.history.size) {
        RootExplorerRowFormatters.shouldShowParentFolderRow(
            isVirtualRoot, isSearchResultView, tab.currentPath, mount?.rootPath, tab.history.size
        )
    }
    val headerCount = if (showParentRow) 1 else 0
    val numberFmt = remember { NumberFormat.getIntegerInstance() }
    val paneBg = rootExplorerChromeBackground()
    val containerBorder = when {
        isDualPane && isFocused -> BorderStroke(1.5.dp, RootExplorerSkyBlue.copy(alpha = 0.8f))
        isDualPane -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        else -> null
    }
    val effectiveLookup = remember(content.viewportLookup, content.nodes) {
        content.viewportLookup ?: PrecomputedViewportLookup(content.nodes)
    }
    val hasActiveUnconsumedCommand = scrollCommand != null &&
        scrollCommand.canonicalFolderKey == canonicalFolderKey &&
        (isTransitionConsumed?.invoke(scrollCommand.transitionId) != true)
    val resolvedScrollTarget = remember(scrollCommand?.transitionId, hasActiveUnconsumedCommand, canonicalFolderKey, displayedNodes.size, headerCount, backScrollBehavior) {
        if (!hasActiveUnconsumedCommand || scrollCommand == null) {
            initialScrollPosition
        } else if (scrollCommand.navKind == ExplorerScrollNavKind.FORWARD_RESET_TO_TOP ||
            (scrollCommand.navKind != ExplorerScrollNavKind.VIEWER_RETURN &&
                backScrollBehavior == ExplorerBackScrollBehavior.SCROLL_TO_TOP)
        ) {
            0 to 0
        } else {
            scrollCommand.savedScroll?.let {
                ExplorerTabScrollMemory.resolveSavedPosition(it, displayedNodes, showParentRow)
            } ?: initialScrollPosition
        }
    }
    val scrollKey = "${tab.tabId}::$canonicalFolderKey"

    Surface(
        modifier = modifier.fillMaxSize().then(if (isDualPane) Modifier.padding(2.dp) else Modifier),
        shape = if (isDualPane) RoundedCornerShape(10.dp) else RoundedCornerShape(0.dp),
        border = containerBorder,
        color = paneBg
    ) {
        Column(modifier = Modifier.fillMaxSize().background(paneBg)) {
            if (isDualPane) {
                DualPaneSwitcherBar(
                    pane, isFocused, tab, allTabs, selectionCount,
                    onFocusPane, onSelectPaneTab, onCopyToOppositePane, onMoveToOppositePane
                )
            }
            if (mount?.providerType == ExplorerProviderType.ARCHIVE) {
                ArchiveBannerRow(
                    mount.displayName, isFocused, selectionCount, onFocusPane, onExtractArchive, onCloseArchive
                )
            }
            if (tab.isSearchOpen) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StableSearchTextField(
                        initialQuery = tab.searchQuery,
                        onQueryChanged = onSearchQueryChange,
                        onFocusGained = onFocusPane,
                        placeholderText = stringResource(R.string.explorer_pane_search_hint, tab.effectiveTitle),
                        trailingContent = {
                            IconButton(onClick = onCloseSearch, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.explorer_pane_search_close_cd))
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (content.isSearching) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (content.isLoading || content.isProgressiveLoadingMore || content.isSortingLargeFolder) {
                val countForLabel = when {
                    content.isSortingLargeFolder -> maxOf(content.scanningFoundCount, content.progressiveLoadedCount, displayedNodes.size)
                    content.scanningFoundCount > 0 -> content.scanningFoundCount
                    else -> content.progressiveLoadedCount
                }
                Column(modifier = Modifier.fillMaxWidth()) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    val statusText = when {
                        content.isSortingLargeFolder && countForLabel > 0 ->
                            stringResource(R.string.explorer_sorting_large_folder_status, numberFmt.format(countForLabel))
                        countForLabel > 0 ->
                            pluralStringResource(R.plurals.explorer_scanning_items_found_status, countForLabel, numberFmt.format(countForLabel))
                        else ->
                            stringResource(R.string.explorer_scanning_folder_initial)
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                    )
                }
            } else if (showThumbnails && thumbnailProgress.isVisible) {
                // Shares the "Scanning folder..." status slot: live thumbnail seeding / generation progress.
                ExplorerThumbnailProgressStrip(state = thumbnailProgress, onStop = onStopThumbnailProgress)
            }

            when {
                isVirtualRoot -> ExplorerVirtualServerListPane(
                    tab.mountId, content.virtualServerEntries,
                    onOpenVirtualServer, onEditVirtualServer, onTestVirtualServer, onRemoveVirtualServer, onAddVirtualServer
                )
                content.isSmbIpcRestricted -> SmbRestrictedShareCard(onEnterShareName = onEnterManualSmbShare)
                content.isRestrictedScopedDir -> RestrictedScopedStorageBanner(
                    tab.effectiveTitle, hasShizukuMount, hasRootMount,
                    onOpenViaShizuku, onOpenViaRoot, onMountSafClick, onEnableAllFilesAccessClick
                )
                content.errorMessage != null -> ExplorerErrorCard(
                    tab, mount, content, onFocusPane, onRetryClick, onAllowLocalNetworkClick,
                    onEditServerClick, onCopyTechnicalDetails, onMountSafClick
                )
                displayedNodes.isEmpty() && !showParentRow && !content.isLoading && !content.isSearching -> {
                    PullToRefreshBox(
                        isRefreshing = tab.isRefreshing || content.isRefreshing,
                        onRefresh = onPullToRefresh,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        EmptyFolderView(
                            isSearchResultView, onFocusPane, onCreateFolderClick,
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)
                        )
                    }
                }
                viewMode == ExplorerViewMode.GRID -> {
                    val clampedCols = GalleryGridSizing.clampMediaColumns(mediaGridColumns)
                    val effectiveCols = if (isDualPane) (clampedCols / 2).coerceAtLeast(1) else clampedCols
                    val density = LocalDensity.current
                    PullToRefreshBox(
                        isRefreshing = tab.isRefreshing || content.isRefreshing,
                        onRefresh = onPullToRefresh,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        key(scrollKey) {
                            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                                val spacingPx = with(density) { 8.dp.roundToPx() }
                                val padPx = with(density) { 20.dp.roundToPx() }
                                val containerWidthPx = with(density) { maxWidth.roundToPx() } - padPx
                                val targetThumbnailPx = remember(containerWidthPx, effectiveCols, spacingPx, thumbnailFitMode) {
                                    GalleryGridSizing.computeTargetThumbnailPx(containerWidthPx, effectiveCols, spacingPx, thumbnailFitMode)
                                }
                                val gridState = remember(scrollKey) {
                                    LazyGridState(resolvedScrollTarget.first, resolvedScrollTarget.second)
                                }
                                val isFastFlinging = rememberIsFastFlingingGrid(gridState)
                                LaunchedEffect(scrollKey, displayedNodes.size, scrollCommand?.transitionId, hasActiveUnconsumedCommand) {
                                    if (displayedNodes.isNotEmpty()) {
                                        if (hasActiveUnconsumedCommand && scrollCommand != null) {
                                            if (gridState.firstVisibleItemIndex != resolvedScrollTarget.first ||
                                                gridState.firstVisibleItemScrollOffset != resolvedScrollTarget.second
                                            ) {
                                                gridState.scrollToItem(resolvedScrollTarget.first, resolvedScrollTarget.second)
                                            }
                                            onConsumeTransition?.invoke(scrollCommand.transitionId)
                                        } else {
                                            val returnTarget = onConsumeViewerReturn?.invoke(displayedNodes, showParentRow)
                                            if (returnTarget != null &&
                                                (gridState.firstVisibleItemIndex != returnTarget.first ||
                                                    gridState.firstVisibleItemScrollOffset != returnTarget.second)
                                            ) {
                                                gridState.scrollToItem(returnTarget.first, returnTarget.second)
                                            }
                                        }
                                    }
                                }
                                LaunchedEffect(gridState, canonicalFolderKey) {
                                    snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
                                        .distinctUntilChanged()
                                        .collect { (idx, off) ->
                                            onScrollPositionChanged(idx, off)
                                            val anchor = displayedNodes.getOrNull((idx - headerCount).coerceAtLeast(0))?.name
                                            val visNames = extractVisibleEntryNames(
                                                gridState.layoutInfo.visibleItemsInfo.map { it.index },
                                                displayedNodes,
                                                headerCount
                                            )
                                            onFolderScrollChanged?.invoke(canonicalFolderKey, idx, off, anchor)
                                            onRecordViewportSnapshot?.invoke(canonicalFolderKey, idx, off, anchor, visNames, showParentRow)
                                        }
                                }
                                DisposableEffect(gridState, tab.tabId, canonicalFolderKey) {
                                    onDispose {
                                        if (displayedNodes.isNotEmpty()) {
                                            val idx = gridState.firstVisibleItemIndex
                                            val off = gridState.firstVisibleItemScrollOffset
                                            val anchor = displayedNodes.getOrNull((idx - headerCount).coerceAtLeast(0))?.name
                                            val visNames = extractVisibleEntryNames(
                                                gridState.layoutInfo.visibleItemsInfo.map { it.index },
                                                displayedNodes,
                                                headerCount
                                            )
                                            onRecordViewportSnapshot?.invoke(canonicalFolderKey, idx, off, anchor, visNames, showParentRow)
                                        }
                                    }
                                }
                                LaunchedEffect(gridState, tab.tabId, effectiveLookup, displayedNodes, headerCount) {
                                    snapshotFlow {
                                        val vis = gridState.layoutInfo.visibleItemsInfo
                                        effectiveLookup.resolve(vis.map { it.key to it.index }, displayedNodes, 0L, headerCount)
                                    }
                                        .distinctUntilChanged()
                                        .debounce(VISIBLE_RANGE_DEBOUNCE_MS)
                                        .collect { onVisibleViewportChanged(it) }
                                }
                                LazyVerticalGrid(
                                    state = gridState,
                                    columns = GridCells.Fixed(effectiveCols),
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pinchToZoomGridColumns(clampedCols, GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS, GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS, onPinchGridColumns),
                                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 96.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (showParentRow) {
                                        item(key = PARENT_FOLDER_ROW_KEY, contentType = "parent_row", span = { GridItemSpan(maxLineSpan) }) {
                                            RootExplorerParentFolderRow(onClick = { onFocusPane(); onNavigateUp() })
                                        }
                                    }
                                    items(
                                        items = displayedNodes,
                                        key = if (isSearchResultView) { it -> "${it.mountId}::${it.path}" } else { it -> it.name },
                                        contentType = { it.baseIconType }
                                    ) { node ->
                                        val isSelected = if (selectedKeys.isEmpty()) false else ExplorerUiState.selectionKey(node) in selectedKeys
                                        val sizeText = if (node.isDirectory) {
                                            node.childCountHint?.let { pluralStringResource(R.plurals.explorer_items_count, it, it) }
                                                ?: stringResource(R.string.explorer_folder_fallback)
                                        } else remember(node.sizeBytes) { ExplorerRowDisplayPrecomputer.formatCompactSize(node.sizeBytes) }
                                        ExplorerMediaGridTile(
                                            node = node,
                                            isSelected = isSelected,
                                            selectionActive = selectedKeys.isNotEmpty(),
                                            formattedSize = sizeText,
                                            imageLoader = imageLoader,
                                            apkIconFetcher = apkIconFetcher,
                                            apkStagingDir = apkStagingDir,
                                            thumbnailsReady = content.thumbnailsReady && showThumbnails,
                                            isThumbCached = false,
                                            thumbnailFitMode = thumbnailFitMode,
                                            targetThumbnailPx = targetThumbnailPx,
                                            compactMode = effectiveCols >= 5,
                                            onClick = { onFocusPane(); onNodeClick(node) },
                                            onLongClick = { onFocusPane(); onNodeLongClick(node) },
                                            onSecondaryClick = { onFocusPane(); onNodeSecondaryClick(node) },
                                            serverLabelOrHost = serverLabelOrHost,
                                            shareOrVolumeLabel = if (mount?.providerType == ExplorerProviderType.SAF_TREE) mount.displayName else "",
                                            showThumbnails = showThumbnails,
                                            isDirectoryPaginating = content.isProgressiveLoadingMore,
                                            isFastFlinging = isFastFlinging,
                                            thumbReadyRegistry = thumbReadyRegistry
                                        )
                                    }
                                }
                                ExplorerFastScrollerOverlay(
                                    entries = displayedNodes,
                                    sortField = sortField,
                                    leadingHeaderCount = headerCount,
                                    firstVisibleIndex = gridState.firstVisibleItemIndex,
                                    isScrolling = gridState.isScrollInProgress,
                                    onScrubToLazyIndex = { idx -> gridState.scrollToItem(idx, 0) }
                                )
                            }
                        }
                    }
                }
                else -> {
                    val searchPrefix = if (isSearchResultView) tab.currentPath else null
                    PullToRefreshBox(
                        isRefreshing = tab.isRefreshing || content.isRefreshing,
                        onRefresh = onPullToRefresh,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        key(scrollKey) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                val listState = remember(scrollKey) {
                                    LazyListState(resolvedScrollTarget.first, resolvedScrollTarget.second)
                                }
                                val isFastFlinging = rememberIsFastFlingingList(listState)
                                LaunchedEffect(scrollKey, displayedNodes.size, scrollCommand?.transitionId, hasActiveUnconsumedCommand) {
                                    if (displayedNodes.isNotEmpty()) {
                                        if (hasActiveUnconsumedCommand && scrollCommand != null) {
                                            if (listState.firstVisibleItemIndex != resolvedScrollTarget.first ||
                                                listState.firstVisibleItemScrollOffset != resolvedScrollTarget.second
                                            ) {
                                                listState.scrollToItem(resolvedScrollTarget.first, resolvedScrollTarget.second)
                                            }
                                            onConsumeTransition?.invoke(scrollCommand.transitionId)
                                        } else {
                                            val returnTarget = onConsumeViewerReturn?.invoke(displayedNodes, showParentRow)
                                            if (returnTarget != null &&
                                                (listState.firstVisibleItemIndex != returnTarget.first ||
                                                    listState.firstVisibleItemScrollOffset != returnTarget.second)
                                            ) {
                                                listState.scrollToItem(returnTarget.first, returnTarget.second)
                                            }
                                        }
                                    }
                                }
                                LaunchedEffect(listState, canonicalFolderKey) {
                                    snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                                        .distinctUntilChanged()
                                        .collect { (idx, off) ->
                                            onScrollPositionChanged(idx, off)
                                            val anchor = displayedNodes.getOrNull((idx - headerCount).coerceAtLeast(0))?.name
                                            val visNames = extractVisibleEntryNames(
                                                listState.layoutInfo.visibleItemsInfo.map { it.index },
                                                displayedNodes,
                                                headerCount
                                            )
                                            onFolderScrollChanged?.invoke(canonicalFolderKey, idx, off, anchor)
                                            onRecordViewportSnapshot?.invoke(canonicalFolderKey, idx, off, anchor, visNames, showParentRow)
                                        }
                                }
                                DisposableEffect(listState, tab.tabId, canonicalFolderKey) {
                                    onDispose {
                                        if (displayedNodes.isNotEmpty()) {
                                            val idx = listState.firstVisibleItemIndex
                                            val off = listState.firstVisibleItemScrollOffset
                                            val anchor = displayedNodes.getOrNull((idx - headerCount).coerceAtLeast(0))?.name
                                            val visNames = extractVisibleEntryNames(
                                                listState.layoutInfo.visibleItemsInfo.map { it.index },
                                                displayedNodes,
                                                headerCount
                                            )
                                            onRecordViewportSnapshot?.invoke(canonicalFolderKey, idx, off, anchor, visNames, showParentRow)
                                        }
                                    }
                                }
                                LaunchedEffect(listState, tab.tabId, effectiveLookup, displayedNodes, headerCount) {
                                    snapshotFlow {
                                        val vis = listState.layoutInfo.visibleItemsInfo
                                        effectiveLookup.resolve(vis.map { it.key to it.index }, displayedNodes, 0L, headerCount)
                                    }
                                        .distinctUntilChanged()
                                        .debounce(VISIBLE_RANGE_DEBOUNCE_MS)
                                        .collect { onVisibleViewportChanged(it) }
                                }
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(top = 2.dp, bottom = 96.dp)
                                ) {
                                    if (showParentRow) {
                                        item(key = PARENT_FOLDER_ROW_KEY, contentType = "parent_row") {
                                            RootExplorerParentFolderRow(onClick = { onFocusPane(); onNavigateUp() })
                                        }
                                    }
                                    if (displayedNodes.isEmpty() && !content.isLoading && !content.isSearching) {
                                        item(key = "__empty_folder_note__", contentType = "empty_note") {
                                            EmptyFolderView(
                                                isSearchResultView, onFocusPane, onCreateFolderClick,
                                                Modifier.fillMaxWidth().padding(vertical = 48.dp)
                                            )
                                        }
                                    } else {
                                        items(
                                            items = displayedNodes,
                                            key = if (isSearchResultView) { it -> "${it.mountId}::${it.path}" } else { it -> it.name },
                                            contentType = { it.baseIconType }
                                        ) { node ->
                                            val isSelected = if (selectedKeys.isEmpty()) false else ExplorerUiState.selectionKey(node) in selectedKeys
                                            RootExplorerRowItem(
                                                node = node,
                                                isSelected = isSelected,
                                                selectionActive = selectedKeys.isNotEmpty(),
                                                isDetailedMode = viewMode == ExplorerViewMode.DETAILED_LIST,
                                                searchBasePath = searchPrefix,
                                                imageLoader = imageLoader,
                                                apkIconFetcher = apkIconFetcher,
                                                apkStagingDir = apkStagingDir,
                                                allowRemoteThumbnails = content.thumbnailsReady && showThumbnails,
                                                isThumbCached = false,
                                                onClick = { onFocusPane(); onNodeClick(node) },
                                                onLongClick = { onFocusPane(); onNodeLongClick(node) },
                                                onSecondaryClick = { onFocusPane(); onNodeSecondaryClick(node) },
                                                serverLabelOrHost = serverLabelOrHost,
                                                shareOrVolumeLabel = if (mount?.providerType == ExplorerProviderType.SAF_TREE) mount.displayName else "",
                                                showThumbnails = showThumbnails,
                                                isDirectoryPaginating = content.isProgressiveLoadingMore,
                                                isFastFlinging = isFastFlinging,
                                                thumbReadyRegistry = thumbReadyRegistry
                                            )
                                        }
                                    }
                                }
                                ExplorerFastScrollerOverlay(
                                    entries = displayedNodes,
                                    sortField = sortField,
                                    leadingHeaderCount = headerCount,
                                    firstVisibleIndex = listState.firstVisibleItemIndex,
                                    isScrolling = listState.isScrollInProgress,
                                    onScrubToLazyIndex = { idx -> listState.scrollToItem(idx, 0) }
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
private fun rememberIsFastFlingingList(state: LazyListState): Boolean {
    var fast by remember(state) { mutableStateOf(false) }
    val density = LocalDensity.current
    LaunchedEffect(state) {
        var lastIdx = state.firstVisibleItemIndex
        var lastOff = state.firstVisibleItemScrollOffset
        var lastNs = System.nanoTime()
        snapshotFlow { Triple(state.isScrollInProgress, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) }
            .collect { (scrolling, idx, off) ->
                if (!scrolling) {
                    fast = false
                    lastIdx = idx; lastOff = off; lastNs = System.nanoTime()
                } else {
                    val nowNs = System.nanoTime()
                    val dtSec = ((nowNs - lastNs) / 1_000_000_000.0).coerceAtLeast(0.016)
                    val estPxPerItem = with(density) { 64.dp.toPx() }
                    val deltaPx = abs((idx - lastIdx) * estPxPerItem + (off - lastOff))
                    val pxPerSec = deltaPx / dtSec
                    fast = pxPerSec > FAST_FLING_PX_PER_SEC
                    lastIdx = idx; lastOff = off; lastNs = nowNs
                    if (fast) {
                        delay(VISIBLE_RANGE_DEBOUNCE_MS)
                        if (!state.isScrollInProgress) fast = false
                    }
                }
            }
    }
    return fast
}

@Composable
private fun rememberIsFastFlingingGrid(state: LazyGridState): Boolean {
    var fast by remember(state) { mutableStateOf(false) }
    val density = LocalDensity.current
    val firstIdx by remember(state) { derivedStateOf { state.firstVisibleItemIndex } }
    LaunchedEffect(state, firstIdx == Int.MIN_VALUE) {
        var lastIdx = state.firstVisibleItemIndex
        var lastOff = state.firstVisibleItemScrollOffset
        var lastNs = System.nanoTime()
        snapshotFlow { Triple(state.isScrollInProgress, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) }
            .collect { (scrolling, idx, off) ->
                if (!scrolling) {
                    fast = false
                    lastIdx = idx; lastOff = off; lastNs = System.nanoTime()
                } else {
                    val nowNs = System.nanoTime()
                    val dtSec = ((nowNs - lastNs) / 1_000_000_000.0).coerceAtLeast(0.016)
                    val estPxPerItem = with(density) { 120.dp.toPx() }
                    val deltaPx = abs((idx - lastIdx) * estPxPerItem + (off - lastOff))
                    val pxPerSec = deltaPx / dtSec
                    fast = pxPerSec > FAST_FLING_PX_PER_SEC
                    lastIdx = idx; lastOff = off; lastNs = nowNs
                    if (fast) {
                        delay(VISIBLE_RANGE_DEBOUNCE_MS)
                        if (!state.isScrollInProgress) fast = false
                    }
                }
            }
    }
    return fast
}

private fun extractVisibleEntryNames(
    visibleIndices: List<Int>,
    displayedNodes: List<ExplorerNode>,
    headerCount: Int
): List<String> {
    if (visibleIndices.isEmpty() || displayedNodes.isEmpty()) return emptyList()
    val cap = minOf(visibleIndices.size, ExplorerTabScrollMemory.MAX_VISIBLE_ENTRY_NAMES)
    val result = ArrayList<String>(cap)
    for (i in visibleIndices.indices) {
        if (result.size >= ExplorerTabScrollMemory.MAX_VISIBLE_ENTRY_NAMES) break
        val entryIdx = visibleIndices[i] - headerCount
        if (entryIdx in displayedNodes.indices) {
            result.add(displayedNodes[entryIdx].name)
        }
    }
    return result
}

private const val VISIBLE_RANGE_DEBOUNCE_MS = 90L
private const val FAST_FLING_PX_PER_SEC = 3_500.0
