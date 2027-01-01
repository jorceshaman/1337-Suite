package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GallerySortScrollResetTracker
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator

/**
 * Breadcrumb trail (`Folders › Pictures › Vacation`) for drill-down inside collapsed parent folders.
 * Wraps via [FlowRow] so it stays readable at 200% font scale.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FolderBreadcrumbBar(
    crumbs: List<FolderBreadcrumb>,
    onOpenRoot: () -> Unit,
    onOpenFolder: (bucketId: String, label: String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (crumbs.size < 2) return
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        crumbs.forEachIndexed { index, crumb ->
            val isLast = index == crumbs.lastIndex
            val crumbLabel = crumb.label.asString()
            if (index > 0) {
                Text(
                    text = "›",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (isLast) {
                Text(
                    text = crumbLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp)
                )
            } else {
                TextButton(
                    onClick = {
                        val id = crumb.bucketId
                        if (id == null) onOpenRoot() else onOpenFolder(id, crumbLabel)
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = crumbLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** Immediate child folder cards shown at the top of a parent folder, above its direct files. */
@Composable
internal fun ChildFolderCardsStrip(
    children: List<GalleryFolder>,
    onOpenFolder: (bucketId: String, label: String) -> Unit,
    modifier: Modifier = Modifier,
    thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    onLongPressFolder: (GalleryFolder) -> Unit = {}
) {
    if (children.isEmpty()) return
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(children, key = { it.bucketId }) { folder ->
            FolderCard(
                folder = folder,
                thumbnailFitMode = thumbnailFitMode,
                targetThumbnailPx = 384,
                onClick = { onOpenFolder(folder.bucketId, folder.displayName) },
                onLongClick = { onLongPressFolder(folder) },
                onSecondaryClick = { onLongPressFolder(folder) },
                modifier = Modifier.width(168.dp),
                explorerThumbnailImageLoader = explorerThumbnailImageLoader
            )
        }
    }
}

/** Full-height child grid used when the parent owns no direct files itself (System Tones, groups, LAN root). */
@Composable
internal fun ChildFolderCardsGrid(
    children: List<GalleryFolder>,
    onOpenFolder: (bucketId: String, label: String) -> Unit,
    modifier: Modifier = Modifier,
    folderGridColumns: Int = GalleryGridSizing.DEFAULT_FOLDER_GRID_COLUMNS,
    thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    onPinchColumns: ((Int) -> Unit)? = null,
    explorerThumbnailImageLoader: coil3.ImageLoader? = null,
    bottomContentPadding: Dp = 0.dp,
    onLongPressFolder: (GalleryFolder) -> Unit = {},
    scrollScopeKey: String? = null,
    sortOption: GallerySortOption = GallerySortOption.DATE_DESC
) {
    val clampedCols = GalleryGridSizing.clampFolderColumns(folderGridColumns)
    val density = LocalDensity.current
    val spacingDp = if (clampedCols >= 4) 6.dp else 12.dp
    val gridState = if (scrollScopeKey != null) {
        rememberViewerReturnLazyGridState(scrollScopeKey, children.size)
    } else {
        androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    }
    val sortResetTracker = remember(scrollScopeKey) { GallerySortScrollResetTracker(sortOption) }
    LaunchedEffect(sortOption) {
        if (sortResetTracker.onSortOptionObserved(sortOption)) {
            if (scrollScopeKey != null) ViewerReturnScrollCoordinator.Default.clearScope(scrollScopeKey)
            gridState.scrollToItem(0, 0)
        }
    }
    LaunchedEffect(children.firstOrNull()?.bucketId, children.lastOrNull()?.bucketId, children.size) {
        if (sortResetTracker.onListOrderChanged()) {
            gridState.scrollToItem(0, 0)
        }
    }
    LaunchedEffect(gridState.isScrollInProgress) {
        if (gridState.isScrollInProgress) sortResetTracker.onUserScrollStarted()
    }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
    ) {
        val spacingPx = with(density) { spacingDp.roundToPx() }
        val paddingPx = with(density) { 24.dp.roundToPx() }
        val containerWidthPx = with(density) { maxWidth.roundToPx() } - paddingPx
        val targetThumbnailPx = remember(containerWidthPx, clampedCols, spacingPx, thumbnailFitMode) {
            GalleryGridSizing.computeTargetThumbnailPx(
                containerWidthPx = containerWidthPx,
                columns = clampedCols,
                spacingPx = spacingPx,
                fitMode = thumbnailFitMode
            )
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(clampedCols),
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onPinchColumns != null) {
                        Modifier.pinchToZoomGridColumns(
                            currentColumns = clampedCols,
                            minColumns = GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS,
                            maxColumns = GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS,
                            onColumnsChanged = onPinchColumns
                        )
                    } else Modifier
                ),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = bottomContentPadding + 12.dp),
            horizontalArrangement = Arrangement.spacedBy(spacingDp),
            verticalArrangement = Arrangement.spacedBy(spacingDp)
        ) {
            items(children, key = { it.bucketId }) { folder ->
                FolderCard(
                    folder = folder,
                    thumbnailFitMode = thumbnailFitMode,
                    targetThumbnailPx = targetThumbnailPx,
                    compactMode = clampedCols >= 4,
                    onClick = { onOpenFolder(folder.bucketId, folder.displayName) },
                    onLongClick = { onLongPressFolder(folder) },
                    onSecondaryClick = { onLongPressFolder(folder) },
                    explorerThumbnailImageLoader = explorerThumbnailImageLoader
                )
            }
        }
    }
}
