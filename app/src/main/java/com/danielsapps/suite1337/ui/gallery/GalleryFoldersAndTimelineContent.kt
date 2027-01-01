package com.danielsapps.suite1337.ui.gallery

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryFastScrollFormatter
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GallerySortScrollResetTracker
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.roundToInt

@Composable
internal fun FoldersGridContent(
    folders: List<GalleryFolder>,
    folderGridColumns: Int,
    thumbnailFitMode: ThumbnailFitMode,
    onPinchColumns: (Int) -> Unit,
    groupByMediaType: Boolean,
    selectedFolderIds: Set<String>,
    folderSelectionMode: Boolean,
    showHiddenEnabled: Boolean,
    hiddenLockedByPrivacy: Boolean,
    onUnlockHidden: () -> Unit,
    onOpenFolder: (bucketId: String, folderName: String) -> Unit,
    onLongPressFolder: (GalleryFolder) -> Unit,
    onOpenManageFolders: () -> Unit,
    sectionPartition: com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartition? = null,
    collapsedSections: Set<com.danielsapps.suite1337.core.gallery.lan.GallerySection> = emptySet(),
    onSelectSectionFilter: (com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter) -> Unit = {},
    onToggleSectionCollapsed: (com.danielsapps.suite1337.core.gallery.lan.GallerySection) -> Unit = {},
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    onLanFolderContextAction: (GalleryFolder) -> Unit = onLongPressFolder,
    bottomContentPadding: Dp = 0.dp,
    sortOption: GallerySortOption = GallerySortOption.DATE_DESC
) {
    if (folders.isEmpty() && !hiddenLockedByPrivacy) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.FolderOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(56.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.gallery_empty_folders_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.gallery_empty_folders_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            TextButton(onClick = onOpenManageFolders) {
                Text(stringResource(R.string.gallery_manage_folders_button))
            }
        }
        return
    }

    val groupedSections = remember(folders, groupByMediaType) {
        if (!groupByMediaType) {
            emptyList()
        } else {
            val pinned = folders.filter { it.isVirtualFavorites || it.isPinned }
            val unpinned = folders.filterNot { it.isVirtualFavorites || it.isPinned }
            buildList {
                if (pinned.isNotEmpty()) {
                    add(R.string.gallery_section_favorites_pinned to pinned)
                }
                FolderMediaTag.entries.forEach { tag ->
                    val matching = unpinned.filter { it.mediaTag == tag }
                    if (matching.isNotEmpty()) {
                        add(tag.labelRes to matching)
                    }
                }
            }
        }
    }

    val clampedCols = GalleryGridSizing.clampFolderColumns(folderGridColumns)
    val density = LocalDensity.current
    val spacingDp = if (clampedCols >= 4) 6.dp else 12.dp
    val compactMode = clampedCols >= 4
    val foldersScopeKey = "gallery:folders"
    val foldersGridState = rememberViewerReturnLazyGridState(foldersScopeKey, folders.size)
    val sortResetTracker = remember(foldersScopeKey) { GallerySortScrollResetTracker(sortOption) }
    LaunchedEffect(sortOption) {
        if (sortResetTracker.onSortOptionObserved(sortOption)) {
            ViewerReturnScrollCoordinator.Default.clearScope(foldersScopeKey)
            foldersGridState.scrollToItem(0, 0)
        }
    }
    LaunchedEffect(folders.firstOrNull()?.bucketId, folders.lastOrNull()?.bucketId, folders.size) {
        if (sortResetTracker.onListOrderChanged()) {
            foldersGridState.scrollToItem(0, 0)
        }
    }
    val openFolderWithScrollSave: (GalleryFolder) -> Unit = { folder ->
        if (!folderSelectionMode) foldersGridState.recordGalleryViewerOpen(foldersScopeKey, folder.bucketId)
        onOpenFolder(folder.bucketId, folder.displayName)
    }

    val activePartition = sectionPartition ?: com.danielsapps.suite1337.core.gallery.lan.GallerySectionPartitioner.partition(
        localFolders = folders,
        visibleLanFolders = emptyList(),
        effectiveHiddenUnlocked = showHiddenEnabled && !hiddenLockedByPrivacy,
        activeFilter = com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter.ALL
    )
    val renderedFolderSlots = remember(
        activePartition,
        collapsedSections,
        groupByMediaType,
        groupedSections,
        folders,
        hiddenLockedByPrivacy,
        showHiddenEnabled
    ) {
        buildList<GalleryFolder?> {
            if (hiddenLockedByPrivacy || showHiddenEnabled) add(null)
            when {
                activePartition.effectiveFilter != com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter.ALL ->
                    addAll(activePartition.filteredFolders)
                activePartition.visibleSections.size >= 2 -> {
                    activePartition.visibleSections.forEach { section ->
                        val sectionFolders = activePartition.foldersFor(section)
                        add(sectionFolders.firstOrNull())
                        if (section !in collapsedSections) addAll(sectionFolders)
                    }
                }
                groupByMediaType -> {
                    groupedSections.forEach { (_, sectionFolders) ->
                        add(sectionFolders.firstOrNull())
                        addAll(sectionFolders)
                    }
                }
                else -> addAll(activePartition.mainFolders.ifEmpty { folders })
            }
        }
    }
    val totalFolderSlots = renderedFolderSlots.size.coerceAtLeast(1)
    var isDraggingThumb by remember { mutableStateOf(false) }
    var showThumbOverlay by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableIntStateOf(1) }
    val unknownPillLabel = stringResource(R.string.common_unknown)
    val isScrolling by remember { derivedStateOf { foldersGridState.isScrollInProgress } }
    LaunchedEffect(isScrolling, isDraggingThumb) {
        if (isScrolling && !isDraggingThumb) sortResetTracker.onUserScrollStarted()
        if (isScrolling || isDraggingThumb) {
            showThumbOverlay = true
        } else {
            delay(1_400L)
            showThumbOverlay = false
        }
    }
    LaunchedEffect(isDraggingThumb, totalFolderSlots) {
        if (!isDraggingThumb) return@LaunchedEffect
        snapshotFlow { dragFraction }
            .distinctUntilChanged()
            .collect { frac ->
                val visCount = foldersGridState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
                val targetIndex = GalleryFastScrollFormatter.targetScrollIndexForDrag(frac, visCount, totalFolderSlots)
                foldersGridState.scrollToItem(targetIndex, 0)
            }
    }
    val scrollFraction by remember(totalFolderSlots) {
        derivedStateOf {
            val visCount = foldersGridState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            GalleryFastScrollFormatter.scrollFractionForViewport(foldersGridState.firstVisibleItemIndex, visCount, totalFolderSlots)
        }
    }
    val activeFraction = if (isDraggingThumb) dragFraction else scrollFraction
    val anchorFolder by remember(renderedFolderSlots, totalFolderSlots, activeFraction, isDraggingThumb) {
        derivedStateOf {
            val slot = if (isDraggingThumb) {
                GalleryFastScrollFormatter.anchorSlotForDrag(activeFraction, totalFolderSlots)
            } else {
                foldersGridState.firstVisibleItemIndex.coerceIn(0, totalFolderSlots - 1)
            }
            renderedFolderSlots.getOrNull(slot)
                ?: renderedFolderSlots.drop(slot).firstOrNull { it != null }
                ?: renderedFolderSlots.firstOrNull { it != null }
        }
    }
    val folderPillLabel = remember(anchorFolder, sortOption, unknownPillLabel) {
        anchorFolder?.let { GalleryFastScrollFormatter.formatFolderPillLabel(it, sortOption, unknownPillLabel) }.orEmpty()
    }
    val insets = GalleryScaffoldInsetPolicy.compute(
        scaffoldTopDp = 0f,
        scaffoldBottomDp = bottomContentPadding.value
    )

    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        if (activePartition.showSectionSelectorBar) {
            GallerySectionSelectorBar(
                partition = activePartition,
                onSelectFilter = onSelectSectionFilter
            )
        }
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val spacingPx = with(density) { spacingDp.roundToPx() }
            val paddingPx = with(density) { 24.dp.roundToPx() }
            val containerWidthPx = with(density) { maxWidth.roundToPx() } - paddingPx
            val targetThumbnailPx = remember(containerWidthPx, clampedCols, spacingPx, thumbnailFitMode) {
                GalleryGridSizing.computeTargetThumbnailPx(containerWidthPx, clampedCols, spacingPx, thumbnailFitMode)
            }
            LazyVerticalGrid(
                state = foldersGridState,
                columns = GridCells.Fixed(clampedCols),
                modifier = Modifier
                    .fillMaxSize()
                    .pinchToZoomGridColumns(
                        clampedCols,
                        GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS,
                        GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS,
                        onPinchColumns
                    ),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = insets.gridTopContentPaddingDp.dp,
                    bottom = insets.gridBottomContentPaddingDp.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(spacingDp),
                verticalArrangement = Arrangement.spacedBy(spacingDp)
            ) {
                if (hiddenLockedByPrivacy) {
                    item(key = "banner_hidden_locked", span = { GridItemSpan(maxLineSpan) }) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            onClick = onUnlockHidden,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.gallery_hidden_locked_banner),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                } else if (showHiddenEnabled) {
                    item(key = "banner_hidden_unlocked", span = { GridItemSpan(maxLineSpan) }) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Visibility,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.gallery_hidden_unlocked_banner),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                }

                if (activePartition.effectiveFilter != com.danielsapps.suite1337.core.gallery.lan.GallerySectionFilter.ALL) {
                    items(activePartition.filteredFolders, key = { "flt_${it.bucketId}" }) { folder ->
                        FolderCard(
                            folder = folder,
                            isSelected = folder.bucketId in selectedFolderIds,
                            selectionMode = folderSelectionMode,
                            thumbnailFitMode = thumbnailFitMode,
                            targetThumbnailPx = targetThumbnailPx,
                            compactMode = compactMode,
                            onClick = { openFolderWithScrollSave(folder) },
                            onLongClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                            onSecondaryClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                            explorerThumbnailImageLoader = explorerThumbnailImageLoader
                        )
                    }
                } else if (activePartition.visibleSections.size >= 2) {
                    activePartition.visibleSections.forEach { section ->
                        val sectionFolders = activePartition.foldersFor(section)
                        val isCollapsed = section in collapsedSections
                        item(
                            key = "gsec_${section.name}",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            GalleryCollapsibleSectionHeader(
                                section = section,
                                count = sectionFolders.size,
                                isCollapsed = isCollapsed,
                                onToggleCollapse = { onToggleSectionCollapsed(section) }
                            )
                        }
                        if (!isCollapsed) {
                            items(sectionFolders, key = { "card:${section.name}:${it.bucketId}" }) { folder ->
                                FolderCard(
                                    folder = folder,
                                    isSelected = folder.bucketId in selectedFolderIds,
                                    selectionMode = folderSelectionMode,
                                    thumbnailFitMode = thumbnailFitMode,
                                    targetThumbnailPx = targetThumbnailPx,
                                    compactMode = compactMode,
                                    onClick = { openFolderWithScrollSave(folder) },
                                    onLongClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                                    onSecondaryClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                                    explorerThumbnailImageLoader = explorerThumbnailImageLoader
                                )
                            }
                        }
                    }
                } else if (groupByMediaType) {
                    groupedSections.forEach { (sectionLabelRes, sectionFolders) ->
                        item(
                            key = "sec_$sectionLabelRes",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.gallery_section_header_count,
                                    stringResource(sectionLabelRes),
                                    sectionFolders.size
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                            )
                        }
                        items(sectionFolders, key = { it.bucketId }) { folder ->
                            FolderCard(
                                folder = folder,
                                isSelected = folder.bucketId in selectedFolderIds,
                                selectionMode = folderSelectionMode,
                                thumbnailFitMode = thumbnailFitMode,
                                targetThumbnailPx = targetThumbnailPx,
                                compactMode = compactMode,
                                onClick = { openFolderWithScrollSave(folder) },
                                onLongClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                                onSecondaryClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                                explorerThumbnailImageLoader = explorerThumbnailImageLoader
                            )
                        }
                    }
                } else {
                    items(activePartition.mainFolders.ifEmpty { folders }, key = { it.bucketId }) { folder ->
                        FolderCard(
                            folder = folder,
                            isSelected = folder.bucketId in selectedFolderIds,
                            selectionMode = folderSelectionMode,
                            thumbnailFitMode = thumbnailFitMode,
                            targetThumbnailPx = targetThumbnailPx,
                            compactMode = compactMode,
                            onClick = { openFolderWithScrollSave(folder) },
                            onLongClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                            onSecondaryClick = { if (folder.isLanFolder) onLanFolderContextAction(folder) else onLongPressFolder(folder) },
                            explorerThumbnailImageLoader = explorerThumbnailImageLoader
                        )
                    }
                }
            }
            if (renderedFolderSlots.size >= 12) {
                val thumbHeightPx = with(density) { 48.dp.roundToPx() }
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(44.dp)
                        .padding(vertical = 12.dp)
                        .onSizeChanged { trackHeightPx = it.height.coerceAtLeast(1) }
                        .pointerInput(totalFolderSlots, trackHeightPx) {
                            detectVerticalDragGestures(
                                onDragStart = { offset ->
                                    sortResetTracker.onUserScrollStarted()
                                    isDraggingThumb = true
                                    val usable = (trackHeightPx - thumbHeightPx).coerceAtLeast(1)
                                    dragFraction = ((offset.y - thumbHeightPx / 2f) / usable).coerceIn(0f, 1f)
                                },
                                onDragEnd = { isDraggingThumb = false },
                                onDragCancel = { isDraggingThumb = false },
                                onVerticalDrag = { change, _ ->
                                    change.consume()
                                    val usable = (trackHeightPx - thumbHeightPx).coerceAtLeast(1)
                                    dragFraction = ((change.position.y - thumbHeightPx / 2f) / usable).coerceIn(0f, 1f)
                                }
                            )
                        }
                ) {
                    val usableHeight = (trackHeightPx - thumbHeightPx).coerceAtLeast(0)
                    val thumbOffsetY = (activeFraction * usableHeight).roundToInt()
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showThumbOverlay || isDraggingThumb,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset { IntOffset(x = 0, y = thumbOffsetY) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(end = 4.dp)
                        ) {
                            if (isDraggingThumb && folderPillLabel.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.inverseSurface,
                                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                                    shape = RoundedCornerShape(18.dp),
                                    shadowElevation = 6.dp,
                                    modifier = Modifier.heightIn(min = 34.dp)
                                ) {
                                    Text(
                                        text = folderPillLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                            Surface(
                                color = if (isDraggingThumb) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f),
                                contentColor = if (isDraggingThumb) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSecondaryContainer,
                                shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp, topEnd = 6.dp, bottomEnd = 6.dp),
                                shadowElevation = 4.dp
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(26.dp)
                                        .heightIn(min = 48.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.UnfoldMore,
                                        contentDescription = stringResource(R.string.gallery_fast_scroll_desc),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AllMediaTimelineContent(
    items: List<GalleryMediaItem>,
    activeFilter: GalleryMediaFilter,
    gridColumns: Int,
    thumbnailFitMode: ThumbnailFitMode,
    sortOption: GallerySortOption,
    favoriteUris: Set<String>,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    onSelectFilter: (GalleryMediaFilter) -> Unit,
    onCycleColumns: () -> Unit,
    onPinchColumns: (Int) -> Unit,
    onItemClick: (GalleryMediaItem) -> Unit,
    onItemLongClick: (GalleryMediaItem) -> Unit,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    bottomContentPadding: Dp = 0.dp
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GalleryMediaFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = activeFilter == filter,
                        onClick = { onSelectFilter(filter) },
                        label = { Text(stringResource(filter.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        MediaThumbnailGrid(
            items = items,
            gridColumns = gridColumns,
            selectedIds = selectedIds,
            selectionMode = selectionMode,
            groupedByDay = GallerySortComparators.isDateSort(sortOption),
            sortOption = sortOption,
            favoriteUris = favoriteUris,
            thumbnailFitMode = thumbnailFitMode,
            emptyMessage = stringResource(R.string.gallery_empty_media_files),
            onPinchColumns = onPinchColumns,
            onItemClick = onItemClick,
            onItemLongClick = onItemLongClick,
            modifier = Modifier.weight(1f),
            scrollScopeKey = "gallery:all_media",
            explorerThumbnailImageLoader = explorerThumbnailImageLoader,
            bottomContentPadding = bottomContentPadding
        )
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun FolderFilterBarAndCardPreviewLargeFont() {
    val sampleFolder = GalleryFolder(
        bucketId = "b1",
        displayName = "Keygen Chiptune Archive",
        relativePath = "Music/Trackers/",
        coverUri = Uri.EMPTY,
        coverIsVideo = false,
        itemCount = 42,
        latestModifiedSec = 1_760_000_000L,
        mediaTag = FolderMediaTag.KEYGEN_TRACKERS,
        isManualTag = true,
        mediaTags = setOf(FolderMediaTag.KEYGEN_TRACKERS, FolderMediaTag.MUSIC),
        isPinned = true,
        isProtected = true
    )
    _1337VideoEditorTheme {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FolderMediaTypeFilterBar(
                selectedTag = FolderMediaTag.KEYGEN_TRACKERS,
                groupByMediaType = true,
                onSelectTag = {},
                onToggleGroupByType = {}
            )
            FolderCard(
                folder = sampleFolder,
                isSelected = true,
                selectionMode = true,
                onClick = {},
                onLongClick = {}
            )
        }
    }
}
