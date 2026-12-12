package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Shared Compose helper remembering a [LazyGridState] seeded on frame 1 from
 * [ViewerReturnScrollCoordinator.Default], tracking live scroll without wiping state on transient
 * empty emissions, and restoring exact `(index, offsetPx)` or off-screen swipe jumps on return.
 */
@Composable
internal fun rememberViewerReturnLazyGridState(
    scopeKey: String,
    totalItemCount: Int,
    currentItemIds: List<String> = emptyList(),
    leadingHeaderSlots: Int = 0,
    visibleKeyExtractor: (Any?) -> String? = { it as? String }
): LazyGridState {
    val initialScroll = remember(scopeKey) {
        ViewerReturnScrollCoordinator.Default.peekInitialScroll(scopeKey)
    }
    val gridState = remember(scopeKey) {
        LazyGridState(initialScroll.first, initialScroll.second)
    }
    if (currentItemIds.isNotEmpty()) {
        LaunchedEffect(scopeKey, currentItemIds.size) {
            val maxSlot = (leadingHeaderSlots + currentItemIds.size - 1).coerceAtLeast(0)
            val resolved = ViewerReturnScrollCoordinator.Default.resolveAndConsumeViewerReturn(
                scopeKey = scopeKey,
                currentItemIds = currentItemIds,
                maxGridSlotIndex = maxSlot,
                itemIndexToGridSlot = { it + leadingHeaderSlots }
            )
            if (resolved != null && resolved.hasPendingViewerReturn &&
                (resolved.jumpedToOffScreenItem ||
                    gridState.firstVisibleItemIndex != resolved.index ||
                    gridState.firstVisibleItemScrollOffset != resolved.offsetPx)
            ) {
                gridState.scrollToItem(resolved.index, resolved.offsetPx)
            }
        }
    }
    LaunchedEffect(gridState, scopeKey, totalItemCount) {
        if (totalItemCount <= 0) return@LaunchedEffect
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (idx, off) ->
                val vis = gridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleKeyExtractor(it.key) }
                ViewerReturnScrollCoordinator.Default.recordLiveScroll(scopeKey, idx, off, vis, totalItemCount)
            }
    }
    DisposableEffect(gridState, scopeKey) {
        onDispose {
            if (totalItemCount > 0) {
                val vis = gridState.layoutInfo.visibleItemsInfo.mapNotNull { visibleKeyExtractor(it.key) }
                ViewerReturnScrollCoordinator.Default.recordLiveScroll(
                    scopeKey,
                    gridState.firstVisibleItemIndex,
                    gridState.firstVisibleItemScrollOffset,
                    vis,
                    totalItemCount
                )
            }
        }
    }
    return gridState
}

internal fun LazyGridState.recordGalleryViewerOpen(
    scopeKey: String,
    openedItemId: String,
    aliasFolderBucketId: String? = null,
    visibleKeyExtractor: (Any?) -> String? = { it as? String }
) {
    val vis = layoutInfo.visibleItemsInfo.mapNotNull { visibleKeyExtractor(it.key) }
    ViewerReturnScrollCoordinator.Default.recordViewerOpen(
        scopeKey,
        firstVisibleItemIndex,
        firstVisibleItemScrollOffset,
        vis,
        openedItemId
    )
    if (!aliasFolderBucketId.isNullOrBlank()) {
        ViewerReturnScrollCoordinator.Default.setActiveScopeAlias(
            "gallery:folder:$aliasFolderBucketId",
            scopeKey
        )
    }
}
