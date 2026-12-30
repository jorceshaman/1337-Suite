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
import androidx.compose.material.icons.filled.Favorite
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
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
    bottomContentPadding: Dp = 0.dp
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

    if (items.isEmpty()) {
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

    val grouped = remember(items, groupedByDay) {
        if (groupedByDay) items.groupBy { formatMediaDayHeader(context, it) } else emptyMap()
    }
    val itemIds = remember(items) { items.map { it.id } }
    val itemIdxToSlot = remember(items, groupedByDay, grouped) {
        if (!groupedByDay) {
            null
        } else {
            val map = IntArray(items.size)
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
    val wrapItemClick: (GalleryMediaItem) -> Unit = { item ->
        if (scrollScopeKey != null && !selectionMode) {
            val idx = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
            val off = if (isNoCrop) staggeredGridState.firstVisibleItemScrollOffset else gridState.firstVisibleItemScrollOffset
            val visIds = if (isNoCrop) {
                staggeredGridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    (info.key as? String)?.takeUnless { it.startsWith("hdr_") }
                }
            } else {
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    (info.key as? String)?.takeUnless { it.startsWith("hdr_") }
                }
            }
            ViewerReturnScrollCoordinator.Default.recordViewerOpen(scrollScopeKey, idx, off, visIds, item.id)
        }
        onItemClick(item)
    }
    val indexToItem = remember(items, groupedByDay, grouped) {
        if (!groupedByDay) {
            items
        } else {
            buildList(items.size + grouped.size) {
                grouped.forEach { (_, dayItems) ->
                    add(dayItems.first())
                    addAll(dayItems)
                }
            }
        }
    }

    LaunchedEffect(scrollScopeKey, items.size, isNoCrop) {
        if (scrollScopeKey == null || items.isEmpty()) return@LaunchedEffect
        val maxSlot = (indexToItem.size - 1).coerceAtLeast(0)
        val resolved = ViewerReturnScrollCoordinator.Default.resolveAndConsumeViewerReturn(
            scopeKey = scrollScopeKey,
            currentItemIds = itemIds,
            maxGridSlotIndex = maxSlot,
            itemIndexToGridSlot = { itemIdx -> itemIdxToSlot?.getOrNull(itemIdx) ?: itemIdx }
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
    LaunchedEffect(scrollScopeKey, gridState, staggeredGridState, isNoCrop, items.size) {
        if (scrollScopeKey == null || items.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            if (isNoCrop) staggeredGridState.firstVisibleItemIndex to staggeredGridState.firstVisibleItemScrollOffset
            else gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
        }.distinctUntilChanged().collect { (idx, off) ->
            val visIds = if (isNoCrop) {
                staggeredGridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    (info.key as? String)?.takeUnless { it.startsWith("hdr_") }
                }
            } else {
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    (info.key as? String)?.takeUnless { it.startsWith("hdr_") }
                }
            }
            ViewerReturnScrollCoordinator.Default.recordLiveScroll(scrollScopeKey, idx, off, visIds, items.size)
        }
    }
    DisposableEffect(scrollScopeKey, isNoCrop) {
        onDispose {
            if (scrollScopeKey != null && items.isNotEmpty()) {
                val idx = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
                val off = if (isNoCrop) staggeredGridState.firstVisibleItemScrollOffset else gridState.firstVisibleItemScrollOffset
                val visIds = if (isNoCrop) {
                    staggeredGridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                        (info.key as? String)?.takeUnless { it.startsWith("hdr_") }
                    }
                } else {
                    gridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                        (info.key as? String)?.takeUnless { it.startsWith("hdr_") }
                    }
                }
                ViewerReturnScrollCoordinator.Default.recordLiveScroll(scrollScopeKey, idx, off, visIds, items.size)
            }
        }
    }

    var isDraggingThumb by remember { mutableStateOf(false) }
    var showThumbOverlay by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var trackHeightPx by remember { mutableIntStateOf(1) }

    val totalEntries = indexToItem.size.coerceAtLeast(1)
    val isScrolling by remember(isNoCrop) {
        derivedStateOf {
            if (isNoCrop) staggeredGridState.isScrollInProgress else gridState.isScrollInProgress
        }
    }

    LaunchedEffect(isScrolling, isDraggingThumb) {
        if (isScrolling || isDraggingThumb) {
            showThumbOverlay = true
        } else {
            delay(1_400L)
            showThumbOverlay = false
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
            val maxFirst = (totalEntries - visibleCount).coerceAtLeast(1)
            (first.toFloat() / maxFirst.toFloat()).coerceIn(0f, 1f)
        }
    }

    val activeFraction = if (isDraggingThumb) dragFraction else scrollFraction
    val currentAnchorItem by remember(indexToItem, activeFraction, isNoCrop) {
        derivedStateOf {
            val firstVisible = if (isNoCrop) staggeredGridState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
            val idx = if (isDraggingThumb) {
                (activeFraction * (indexToItem.lastIndex)).roundToInt()
                    .coerceIn(0, indexToItem.lastIndex)
            } else {
                firstVisible.coerceIn(0, indexToItem.lastIndex)
            }
            indexToItem.getOrNull(idx)
        }
    }
    val fastScrollPillLabel = remember(currentAnchorItem, sortOption) {
        currentAnchorItem?.let { formatFastScrollPillLabel(context, it, sortOption) }.orEmpty()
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
                if (groupedByDay) {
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
                    staggeredItems(items, key = { it.id }) { item ->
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
                if (groupedByDay) {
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
                    items(items, key = { it.id }) { item ->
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

        // Edge Fast-Scroll Track + Draggable Thumb + Floating Month & Year / Starting Letter Pill
        if (items.size >= 12) {
            val thumbHeightPx = with(density) { 48.dp.roundToPx() }

            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(44.dp)
                    .padding(vertical = 12.dp)
                    .onSizeChanged { trackHeightPx = it.height.coerceAtLeast(1) }
                    .pointerInput(totalEntries, trackHeightPx, isNoCrop) {
                        detectVerticalDragGestures(
                            onDragStart = { offset ->
                                isDraggingThumb = true
                                val usable = (trackHeightPx - thumbHeightPx).coerceAtLeast(1)
                                val frac = ((offset.y - thumbHeightPx / 2f) / usable).coerceIn(0f, 1f)
                                dragFraction = frac
                                val targetIndex = (frac * (totalEntries - 1)).roundToInt()
                                    .coerceIn(0, totalEntries - 1)
                                scope.launch {
                                    if (isNoCrop) staggeredGridState.scrollToItem(targetIndex)
                                    else gridState.scrollToItem(targetIndex)
                                }
                            },
                            onDragEnd = { isDraggingThumb = false },
                            onDragCancel = { isDraggingThumb = false },
                            onVerticalDrag = { change, _ ->
                                change.consume()
                                val usable = (trackHeightPx - thumbHeightPx).coerceAtLeast(1)
                                val frac = ((change.position.y - thumbHeightPx / 2f) / usable).coerceIn(0f, 1f)
                                dragFraction = frac
                                val targetIndex = (frac * (totalEntries - 1)).roundToInt()
                                    .coerceIn(0, totalEntries - 1)
                                scope.launch {
                                    if (isNoCrop) staggeredGridState.scrollToItem(targetIndex)
                                    else gridState.scrollToItem(targetIndex)
                                }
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

@Composable
private fun MediaTileWithFavoriteOverlay(
    item: GalleryMediaItem,
    isSelected: Boolean,
    isFavorite: Boolean,
    selectionMode: Boolean,
    thumbnailFitMode: ThumbnailFitMode,
    targetThumbnailPx: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null
) {
    Box {
        GalleryMediaTile(
            item = item,
            isSelected = isSelected,
            selectionMode = selectionMode,
            thumbnailFitMode = thumbnailFitMode,
            targetThumbnailPx = targetThumbnailPx,
            onClick = onClick,
            onLongClick = onLongClick,
            explorerThumbnailImageLoader = explorerThumbnailImageLoader
        )
        if (isFavorite) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                    .padding(3.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Favorite,
                    contentDescription = stringResource(R.string.gallery_action_favorite),
                    tint = Color(0xFFFF5252),
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

internal fun formatFastScrollPillLabel(
    context: Context,
    item: GalleryMediaItem,
    sortOption: GallerySortOption
): String {
    return when (sortOption) {
        GallerySortOption.NAME_ASC, GallerySortOption.NAME_DESC -> {
            val ch = item.displayName.trim().firstOrNull()?.uppercaseChar()
            if (ch != null && ch.isLetterOrDigit()) ch.toString() else "#"
        }
        else -> {
            val epochMs = item.effectiveDateTakenMs
            if (epochMs <= 0L) {
                context.getString(R.string.common_unknown)
            } else {
                SimpleDateFormat("MMM yyyy", Locale.getDefault()).format(Date(epochMs))
            }
        }
    }
}

private fun formatMediaDayHeader(context: Context, item: GalleryMediaItem): String {
    val epochMs = item.effectiveDateTakenMs
    if (epochMs <= 0L) return context.getString(R.string.gallery_date_unknown)

    val todayCal = Calendar.getInstance()
    val itemCal = Calendar.getInstance().apply { timeInMillis = epochMs }

    val sameYear = todayCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR)
    val dayDiff = todayCal.get(Calendar.DAY_OF_YEAR) - itemCal.get(Calendar.DAY_OF_YEAR)

    return when {
        sameYear && dayDiff == 0 -> context.getString(R.string.gallery_date_today)
        sameYear && dayDiff == 1 -> context.getString(R.string.gallery_date_yesterday)
        sameYear -> SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(epochMs))
        else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(epochMs))
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun MediaThumbnailGridPreview() {
    val nowSec = System.currentTimeMillis() / 1000L
    val sampleItems = listOf(
        GalleryMediaItem(
            id = "v1",
            mediaStoreId = 1L,
            uri = Uri.EMPTY,
            displayName = "vacation_4k.mp4",
            mimeType = "video/mp4",
            extension = "mp4",
            sizeBytes = 64_200_000L,
            width = 3840,
            height = 2160,
            durationMs = 95_000L,
            dateModifiedSec = nowSec,
            dateTakenMs = nowSec * 1000L,
            bucketId = "b1",
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            isVideo = true,
            isHiddenFile = false,
            mediaFamily = MediaFamily.VIDEO
        ),
        GalleryMediaItem(
            id = "p1",
            mediaStoreId = 2L,
            uri = Uri.EMPTY,
            displayName = "raw_shot.dng",
            mimeType = "image/x-adobe-dng",
            extension = "dng",
            sizeBytes = 24_000_000L,
            width = 4000,
            height = 3000,
            durationMs = 0L,
            dateModifiedSec = nowSec,
            dateTakenMs = nowSec * 1000L,
            bucketId = "b1",
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            isVideo = false,
            isHiddenFile = false,
            mediaFamily = MediaFamily.IMAGE
        ),
        GalleryMediaItem(
            id = "a1",
            mediaStoreId = 3L,
            uri = Uri.EMPTY,
            displayName = "keygen.xm",
            mimeType = "audio/x-xm",
            extension = "xm",
            sizeBytes = 240_000L,
            width = 0,
            height = 0,
            durationMs = 180_000L,
            dateModifiedSec = nowSec,
            dateTakenMs = nowSec * 1000L,
            bucketId = "b2",
            bucketName = "Trackers",
            relativePath = "Music/Trackers/",
            isVideo = false,
            isHiddenFile = false,
            mediaFamily = MediaFamily.TRACKER
        )
    )
    _1337VideoEditorTheme {
        MediaThumbnailGrid(
            items = sampleItems,
            gridColumns = 3,
            selectedIds = setOf("v1"),
            selectionMode = true,
            groupedByDay = true,
            onPinchColumns = {},
            onItemClick = {},
            onItemLongClick = {}
        )
    }
}
