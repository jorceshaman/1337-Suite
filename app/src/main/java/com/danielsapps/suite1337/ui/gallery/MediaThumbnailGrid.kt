package com.danielsapps.suite1337.ui.gallery

import android.content.Context
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderDetailGridIndexMapper
import com.danielsapps.suite1337.core.gallery.GalleryFastScrollFormatter
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GallerySortScrollResetTracker
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Non-blocking two-finger pinch-to-zoom modifier that updates grid columns cleanly without
 * stealing single-finger scrolling, taps, or long-presses from the underlying grid.
 */
fun Modifier.pinchToZoomGridColumns(
    currentColumns: Int,
    minColumns: Int,
    maxColumns: Int,
    onColumnsChanged: (Int) -> Unit
): Modifier = composed {
    val latestColumns by rememberUpdatedState(currentColumns)
    val latestOnColumnsChanged by rememberUpdatedState(onColumnsChanged)
    pointerInput(minColumns, maxColumns) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var zoomAccum = 1f
            var activeColumns = latestColumns.coerceIn(minColumns, maxColumns)
            do {
                val event = awaitPointerEvent()
                val pressedCount = event.changes.count { it.pressed }
                if (pressedCount >= 2) {
                    val zoomDelta = event.calculateZoom()
                    if (zoomDelta != 1f) {
                        val step = GalleryGridSizing.stepColumnsFromPinch(
                            currentColumns = activeColumns,
                            accumulatedZoom = zoomAccum,
                            zoomDelta = zoomDelta,
                            minColumns = minColumns,
                            maxColumns = maxColumns
                        )
                        zoomAccum = step.nextAccumulator
                        if (step.columns != activeColumns) {
                            activeColumns = step.columns
                            latestOnColumnsChanged(step.columns)
                        }
                        event.changes.forEach { it.consume() }
                    }
                } else {
                    zoomAccum = 1f
                    activeColumns = latestColumns.coerceIn(minColumns, maxColumns)
                }
            } while (event.changes.any { it.pressed })
        }
    }
}

@Composable
fun ThumbnailFitToggleIconButton(
    fitMode: ThumbnailFitMode,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isNoCrop = fitMode == ThumbnailFitMode.NO_CROP
    IconButton(
        onClick = onToggle,
        modifier = modifier
    ) {
        Icon(
            imageVector = if (isNoCrop) Icons.Default.CropSquare else Icons.Default.FitScreen,
            contentDescription = stringResource(
                if (isNoCrop) {
                    R.string.thumbnail_fit_toggle_to_squared_cd
                } else {
                    R.string.thumbnail_fit_toggle_to_no_crop_cd
                }
            )
        )
    }
}

/**
 * Media thumbnail grid shared by All Media Timeline and Folder Detail screens.
 *
 * Features:
 * - Two-finger pinch-to-zoom (`1`–`8` columns, persisted via [onPinchColumns]) that does not
 *   block single-finger scrolling or taps.
 * - Supports both **Squared (Crop)** (`LazyVerticalGrid`) and **No Crop (Full Aspect)**
 *   (`LazyVerticalStaggeredGrid`) with dynamic Coil pixel sizing.
 * - Draggable edge **Fast-Scroll Thumb** displaying a floating **Month & Year** or **Starting Letter** pill.
 * - Optional favorite heart badge overlay for items in [favoriteUris].
 */
@Composable
fun MediaThumbnailGrid(
    items: List<GalleryMediaItem>,
    gridColumns: Int,
    selectedIds: Set<String>,
    selectionMode: Boolean,
    groupedByDay: Boolean = false,
    sortOption: GallerySortOption = GallerySortOption.DATE_DESC,
    favoriteUris: Set<String> = emptySet(),
    thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    emptyMessage: String? = null,
    onPinchColumns: (Int) -> Unit,
    onItemClick: (GalleryMediaItem) -> Unit,
    onItemLongClick: (GalleryMediaItem) -> Unit,
    modifier: Modifier = Modifier,
    scrollScopeKey: String? = null,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    bottomContentPadding: Dp = 0.dp,
    leadingSubfolders: List<GalleryFolder> = emptyList(),
    onSubfolderClick: ((GalleryFolder) -> Unit)? = null,
    onSubfolderLongClick: ((GalleryFolder) -> Unit)? = null
) {
    val initialScroll = remember(scrollScopeKey) {
        if (scrollScopeKey != null) ViewerReturnScrollCoordinator.Default.peekInitialScroll(scrollScopeKey)
        else 0 to 0
    }
    val gridState = if (scrollScopeKey != null) {
        remember(scrollScopeKey) { LazyGridState(initialScroll.first, initialScroll.second) }
    } else {
        rememberLazyGridState()
    }
    val staggeredGridState = if (scrollScopeKey != null) {
        remember(scrollScopeKey) { LazyStaggeredGridState(initialScroll.first, initialScroll.second) }
    } else {
        rememberLazyStaggeredGridState()
    }

    val uniqueSubfolders = remember(leadingSubfolders) { leadingSubfolders.distinctBy { it.bucketId } }
    val uniqueItems = remember(items) { items.distinctBy { it.id } }

    if (uniqueItems.isEmpty() && uniqueSubfolders.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = emptyMessage ?: stringResource(R.string.gallery_empty_media_files),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val context = LocalContext.current
    val density = LocalDensity.current
    val clampedColumns = GalleryGridSizing.clampMediaColumns(gridColumns)
    val scope = rememberCoroutineScope()
    val isNoCrop = thumbnailFitMode == ThumbnailFitMode.NO_CROP
    val leadingCount = uniqueSubfolders.size
    val effectiveGroupedByDay = groupedByDay && GallerySortComparators.isDateSort(sortOption)
    val unknownPillLabel = stringResource(R.string.common_unknown)

    val grouped = remember(uniqueItems, effectiveGroupedByDay, sortOption) {
        if (effectiveGroupedByDay) uniqueItems.groupBy { formatMediaDayHeader(context, it, sortOption) }
        else emptyMap()
    }
    val itemIds = remember(uniqueItems) { uniqueItems.map { it.id } }
    val itemUris = remember(uniqueItems) { uniqueItems.map { it.uri.toString() } }
    val itemIdxToSlot = remember(uniqueItems, effectiveGroupedByDay, grouped) {
        if (!effectiveGroupedByDay) {
            null
        } else {
            val map = IntArray(uniqueItems.size)
            var slot = 0
            var itemPos = 0
            grouped.forEach { (_, dayItems) ->
                slot++
                for (j in dayItems.indices) {
                    if (itemPos < map.size) map[itemPos++] = slot
                    slot++
                }
            }
            map
        }
    }
    val visibleMediaKeyFilter: (Any?) -> String? = { raw ->
        (raw as? String)?.takeUnless {
            it.startsWith("hdr_") || FolderDetailGridIndexMapper.isSubfolderGridKey(it)
        }
    }
    val wrapSubfolderClick: (GalleryFolder) -> Unit = { folder ->
        if (scrollScopeKey != null) {
            val idx = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
            val off = if (isNoCrop) staggeredGridState.firstVisibleItemScrollOffset else gridState.firstVisibleItemScrollOffset
            val visIds = if (isNoCrop) {
                staggeredGridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleMediaKeyFilter(it.key) }
            } else {
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleMediaKeyFilter(it.key) }
            }
            ViewerReturnScrollCoordinator.Default.recordLiveScroll(
                scrollScopeKey, idx, off, visIds, FolderDetailGridIndexMapper.totalGridSlotCount(uniqueItems.size, leadingCount)
            )
        }
        onSubfolderClick?.invoke(folder)
    }
    val wrapItemClick: (GalleryMediaItem) -> Unit = { item ->
        if (scrollScopeKey != null && !selectionMode) {
            val idx = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
            val off = if (isNoCrop) staggeredGridState.firstVisibleItemScrollOffset else gridState.firstVisibleItemScrollOffset
            val visIds = if (isNoCrop) {
                staggeredGridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleMediaKeyFilter(it.key) }
            } else {
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleMediaKeyFilter(it.key) }
            }
            ViewerReturnScrollCoordinator.Default.recordViewerOpen(scrollScopeKey, idx, off, visIds, item.id)
        }
        onItemClick(item)
    }
    val indexToItem = remember(uniqueItems, effectiveGroupedByDay, grouped) {
        if (!effectiveGroupedByDay) {
            uniqueItems
        } else {
            buildList(uniqueItems.size + grouped.size) {
                grouped.forEach { (_, dayItems) ->
                    add(dayItems.first())
                    addAll(dayItems)
                }
            }
        }
    }

    val sortResetTracker = remember(scrollScopeKey) { GallerySortScrollResetTracker(sortOption) }
    LaunchedEffect(sortOption) {
        if (sortResetTracker.onSortOptionObserved(sortOption)) {
            if (scrollScopeKey != null) {
                ViewerReturnScrollCoordinator.Default.clearScope(scrollScopeKey)
            }
            gridState.scrollToItem(0, 0)
            staggeredGridState.scrollToItem(0, 0)
        }
    }
    LaunchedEffect(
        uniqueItems.firstOrNull()?.id,
        uniqueItems.lastOrNull()?.id,
        uniqueSubfolders.firstOrNull()?.bucketId,
        uniqueItems.size,
        leadingCount
    ) {
        if (sortResetTracker.onListOrderChanged()) {
            gridState.scrollToItem(0, 0)
            staggeredGridState.scrollToItem(0, 0)
        }
    }

    LaunchedEffect(
        scrollScopeKey,
        uniqueItems.size,
        uniqueItems.firstOrNull()?.id,
        uniqueItems.lastOrNull()?.id,
        leadingCount,
        isNoCrop
    ) {
        if (scrollScopeKey == null || (uniqueItems.isEmpty() && leadingCount == 0)) return@LaunchedEffect
        val maxSlot = (FolderDetailGridIndexMapper.totalGridSlotCount(indexToItem.size, leadingCount) - 1).coerceAtLeast(0)
        val resolved = ViewerReturnScrollCoordinator.Default.resolveAndConsumeViewerReturn(
            scopeKey = scrollScopeKey,
            currentItemIds = itemIds,
            maxGridSlotIndex = maxSlot,
            itemIndexToGridSlot = { itemIdx ->
                FolderDetailGridIndexMapper.mediaIndexToGridIndex(
                    mediaIndex = itemIdxToSlot?.getOrNull(itemIdx) ?: itemIdx,
                    leadingSubfolderCount = leadingCount
                )
            },
            currentItemUris = itemUris
        )
        if (resolved != null && resolved.hasPendingViewerReturn) {
            val curIdx = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
            val curOff = if (isNoCrop) staggeredGridState.firstVisibleItemScrollOffset else gridState.firstVisibleItemScrollOffset
            if (resolved.jumpedToOffScreenItem || curIdx != resolved.index || curOff != resolved.offsetPx) {
                if (isNoCrop) staggeredGridState.scrollToItem(resolved.index, resolved.offsetPx)
                else gridState.scrollToItem(resolved.index, resolved.offsetPx)
            }
        }
    }
    LaunchedEffect(scrollScopeKey, gridState, staggeredGridState, isNoCrop, uniqueItems.size, leadingCount) {
        val totalSlots = FolderDetailGridIndexMapper.totalGridSlotCount(uniqueItems.size, leadingCount)
        if (scrollScopeKey == null || totalSlots <= 0) return@LaunchedEffect
        snapshotFlow {
            if (isNoCrop) staggeredGridState.firstVisibleItemIndex to staggeredGridState.firstVisibleItemScrollOffset
            else gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
        }.distinctUntilChanged().collect { (idx, off) ->
            val visIds = if (isNoCrop) {
                staggeredGridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleMediaKeyFilter(it.key) }
            } else {
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleMediaKeyFilter(it.key) }
            }
            ViewerReturnScrollCoordinator.Default.recordLiveScroll(scrollScopeKey, idx, off, visIds, totalSlots)
        }
    }
    DisposableEffect(scrollScopeKey, isNoCrop, leadingCount) {
        onDispose {
            val totalSlots = FolderDetailGridIndexMapper.totalGridSlotCount(uniqueItems.size, leadingCount)
            if (scrollScopeKey != null && totalSlots > 0) {
                val idx = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
                val off = if (isNoCrop) staggeredGridState.firstVisibleItemScrollOffset else gridState.firstVisibleItemScrollOffset
                val visIds = if (isNoCrop) {
                    staggeredGridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleMediaKeyFilter(it.key) }
                } else {
                    gridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleMediaKeyFilter(it.key) }
                }
                ViewerReturnScrollCoordinator.Default.recordLiveScroll(scrollScopeKey, idx, off, visIds, totalSlots)
            }
        }
    }

    var isDraggingThumb by remember { mutableStateOf(false) }
    var showThumbOverlay by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableIntStateOf(1) }

    val totalEntries = FolderDetailGridIndexMapper.totalGridSlotCount(indexToItem.size, leadingCount).coerceAtLeast(1)
    val isScrolling by remember(isNoCrop) {
        derivedStateOf {
            if (isNoCrop) staggeredGridState.isScrollInProgress else gridState.isScrollInProgress
        }
    }

    LaunchedEffect(isScrolling, isDraggingThumb) {
        if (isScrolling && !isDraggingThumb) {
            sortResetTracker.onUserScrollStarted()
        }
        if (isScrolling || isDraggingThumb) {
            showThumbOverlay = true
        } else {
            delay(1_400L)
            showThumbOverlay = false
        }
    }

    LaunchedEffect(isDraggingThumb, isNoCrop, totalEntries) {
        if (!isDraggingThumb) return@LaunchedEffect
        snapshotFlow { dragFraction }
            .distinctUntilChanged()
            .collect { frac ->
                val visibleCount = (if (isNoCrop) {
                    staggeredGridState.layoutInfo.visibleItemsInfo.size
                } else {
                    gridState.layoutInfo.visibleItemsInfo.size
                }).coerceAtLeast(1)
                val targetIndex = GalleryFastScrollFormatter.targetScrollIndexForDrag(
                    fraction = frac,
                    visibleItemCount = visibleCount,
                    totalSlots = totalEntries
                )
                if (isNoCrop) staggeredGridState.scrollToItem(targetIndex, 0)
                else gridState.scrollToItem(targetIndex, 0)
            }
    }

    val scrollFraction by remember(totalEntries, isNoCrop) {
        derivedStateOf {
            val first = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
            val visibleCount = (if (isNoCrop) {
                staggeredGridState.layoutInfo.visibleItemsInfo.size
            } else {
                gridState.layoutInfo.visibleItemsInfo.size
            }).coerceAtLeast(1)
            GalleryFastScrollFormatter.scrollFractionForViewport(first, visibleCount, totalEntries)
        }
    }

    val activeFraction = if (isDraggingThumb) dragFraction else scrollFraction
    val currentAnchorSlot by remember(totalEntries, activeFraction, isNoCrop, isDraggingThumb) {
        derivedStateOf {
            if (isDraggingThumb) {
                GalleryFastScrollFormatter.anchorSlotForDrag(activeFraction, totalEntries)
            } else {
                val firstVisible = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
                firstVisible.coerceIn(0, totalEntries - 1)
            }
        }
    }
    val fastScrollPillLabel = remember(currentAnchorSlot, uniqueSubfolders, indexToItem, leadingCount, sortOption, unknownPillLabel) {
        if (currentAnchorSlot < leadingCount) {
            uniqueSubfolders.getOrNull(currentAnchorSlot)?.let { folder ->
                GalleryFastScrollFormatter.formatFolderPillLabel(folder, sortOption, unknownPillLabel)
            }.orEmpty()
        } else {
            val mediaSlot = (currentAnchorSlot - leadingCount).coerceIn(0, (indexToItem.size - 1).coerceAtLeast(0))
            indexToItem.getOrNull(mediaSlot)?.let { item ->
                GalleryFastScrollFormatter.formatMediaPillLabel(item, sortOption, unknownPillLabel)
            }.orEmpty()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
    ) {
        val horizontalPadPx = with(density) { 18.dp.roundToPx() }
        val spacingPx = with(density) { 3.dp.roundToPx() }
        val containerWidthPx = with(density) { maxWidth.roundToPx() } - horizontalPadPx
        val targetThumbnailPx = remember(containerWidthPx, clampedColumns, spacingPx, thumbnailFitMode) {
            GalleryGridSizing.computeTargetThumbnailPx(
                containerWidthPx = containerWidthPx,
                columns = clampedColumns,
                spacingPx = spacingPx,
                fitMode = thumbnailFitMode
            )
        }

        val pinchModifier = Modifier.pinchToZoomGridColumns(
            currentColumns = clampedColumns,
            minColumns = GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS,
            maxColumns = GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS,
            onColumnsChanged = onPinchColumns
        )

        if (isNoCrop) {
            LazyVerticalStaggeredGrid(
                state = staggeredGridState,
                columns = StaggeredGridCells.Fixed(clampedColumns),
                modifier = Modifier
                    .fillMaxSize()
                    .then(pinchModifier),
                contentPadding = PaddingValues(start = 6.dp, top = 8.dp, end = 12.dp, bottom = bottomContentPadding + 12.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalItemSpacing = 3.dp
            ) {
                if (uniqueSubfolders.isNotEmpty()) {
                    staggeredItems(
                        items = uniqueSubfolders,
                        key = { FolderDetailGridIndexMapper.subfolderGridKey(it.bucketId) }
                    ) { folder ->
                        FolderDetailSubfolderGridTile(
                            folder = folder,
                            thumbnailFitMode = thumbnailFitMode,
                            targetThumbnailPx = targetThumbnailPx,
                            onClick = { wrapSubfolderClick(folder) },
                            onLongClick = { onSubfolderLongClick?.invoke(folder) },
                            explorerThumbnailImageLoader = explorerThumbnailImageLoader
                        )
                    }
                }
                if (effectiveGroupedByDay) {
                    grouped.forEach { (dateLabel, dayItems) ->
                        item(
                            key = "hdr_$dateLabel",
                            span = StaggeredGridItemSpan.FullLine
                        ) {
                            Text(
                                text = dateLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            )
                        }
                        staggeredItems(dayItems, key = { it.id }) { item ->
                            MediaTileWithFavoriteOverlay(
                                item = item,
                                isSelected = item.id in selectedIds,
                                isFavorite = item.uri.toString() in favoriteUris,
                                selectionMode = selectionMode,
                                thumbnailFitMode = thumbnailFitMode,
                                targetThumbnailPx = targetThumbnailPx,
                                onClick = { wrapItemClick(item) },
                                onLongClick = { onItemLongClick(item) },
                                explorerThumbnailImageLoader = explorerThumbnailImageLoader
                            )
                        }
                    }
                } else {
                    staggeredItems(uniqueItems, key = { it.id }) { item ->
                        MediaTileWithFavoriteOverlay(
                            item = item,
                            isSelected = item.id in selectedIds,
                            isFavorite = item.uri.toString() in favoriteUris,
                            selectionMode = selectionMode,
                            thumbnailFitMode = thumbnailFitMode,
                            targetThumbnailPx = targetThumbnailPx,
                            onClick = { wrapItemClick(item) },
                            onLongClick = { onItemLongClick(item) },
                            explorerThumbnailImageLoader = explorerThumbnailImageLoader
                        )
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(clampedColumns),
                modifier = Modifier
                    .fillMaxSize()
                    .then(pinchModifier),
                contentPadding = PaddingValues(start = 6.dp, top = 8.dp, end = 12.dp, bottom = bottomContentPadding + 12.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                if (uniqueSubfolders.isNotEmpty()) {
                    items(
                        items = uniqueSubfolders,
                        key = { FolderDetailGridIndexMapper.subfolderGridKey(it.bucketId) }
                    ) { folder ->
                        FolderDetailSubfolderGridTile(
                            folder = folder,
                            thumbnailFitMode = thumbnailFitMode,
                            targetThumbnailPx = targetThumbnailPx,
                            onClick = { wrapSubfolderClick(folder) },
                            onLongClick = { onSubfolderLongClick?.invoke(folder) },
                            explorerThumbnailImageLoader = explorerThumbnailImageLoader
                        )
                    }
                }
                if (effectiveGroupedByDay) {
                    grouped.forEach { (dateLabel, dayItems) ->
                        item(
                            key = "hdr_$dateLabel",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            Text(
                                text = dateLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            )
                        }
                        items(dayItems, key = { it.id }) { item ->
                            MediaTileWithFavoriteOverlay(
                                item = item,
                                isSelected = item.id in selectedIds,
                                isFavorite = item.uri.toString() in favoriteUris,
                                selectionMode = selectionMode,
                                thumbnailFitMode = thumbnailFitMode,
                                targetThumbnailPx = targetThumbnailPx,
                                onClick = { wrapItemClick(item) },
                                onLongClick = { onItemLongClick(item) },
                                explorerThumbnailImageLoader = explorerThumbnailImageLoader
                            )
                        }
                    }
                } else {
                    items(uniqueItems, key = { it.id }) { item ->
                        MediaTileWithFavoriteOverlay(
                            item = item,
                            isSelected = item.id in selectedIds,
                            isFavorite = item.uri.toString() in favoriteUris,
                            selectionMode = selectionMode,
                            thumbnailFitMode = thumbnailFitMode,
                            targetThumbnailPx = targetThumbnailPx,
                            onClick = { wrapItemClick(item) },
                            onLongClick = { onItemLongClick(item) },
                            explorerThumbnailImageLoader = explorerThumbnailImageLoader
                        )
                    }
                }
            }
        }

        // Edge Fast-Scroll Track + Draggable Thumb + Sort-Aware Floating Pill
        if (totalEntries >= 12) {
            val thumbHeightPx = with(density) { 48.dp.roundToPx() }

            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(44.dp)
                    .padding(vertical = 12.dp)
                    .onSizeChanged { trackHeightPx = it.height.coerceAtLeast(1) }
                    .pointerInput(totalEntries, trackHeightPx) {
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

                AnimatedVisibility(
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
                        if (isDraggingThumb && fastScrollPillLabel.isNotBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.inverseSurface,
                                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                                shape = RoundedCornerShape(18.dp),
                                shadowElevation = 6.dp,
                                modifier = Modifier.heightIn(min = 34.dp)
                            ) {
                                Text(
                                    text = fastScrollPillLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }

                        Surface(
                            color = if (isDraggingThumb) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f)
                            },
                            contentColor = if (isDraggingThumb) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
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
