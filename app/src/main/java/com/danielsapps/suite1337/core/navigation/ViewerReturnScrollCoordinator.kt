package com.danielsapps.suite1337.core.navigation

import java.util.concurrent.ConcurrentHashMap

data class GridScrollSnapshot(
    val index: Int,
    val offsetPx: Int,
    val visibleItemIds: List<String>,
    val openedItemId: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class ResolvedReturnScroll(
    val index: Int,
    val offsetPx: Int,
    val jumpedToOffScreenItem: Boolean,
    val hasPendingViewerReturn: Boolean
)

/**
 * Pure-JVM thread-safe scroll-position coordinator restoring exact `(index, offsetPx)` across
 * Gallery grids (`FolderDetailScreen`, Favorites, `AllMediaTimelineContent`, `FoldersGridContent`,
 * `SearchScreen`, `PlacesScreen`, and `ImmichBrowserScreen`) after closing `MediaViewerScreen` or
 * child folder routes.
 *
 * Guards against transient `emptyList()` emissions on `ON_START`/`ON_RESUME` by refusing to
 * overwrite non-zero saved positions when `totalItemCount <= 0`.
 */
class ViewerReturnScrollCoordinator {

    private val snapshots = ConcurrentHashMap<String, GridScrollSnapshot>()
    private val lastViewedItemByScope = ConcurrentHashMap<String, String>()
    private val lastViewedUriByScope = ConcurrentHashMap<String, String>()
    private val removedItemsByScope = ConcurrentHashMap<String, MutableSet<String>>()
    private val deletedFormerIndexHintByScope = ConcurrentHashMap<String, Int>()
    private val scopeAliases = ConcurrentHashMap<String, String>()

    private fun resolveScopeKey(scopeKey: String): String =
        scopeAliases[scopeKey] ?: scopeKey

    fun hasActiveAlias(aliasKey: String): Boolean =
        scopeAliases.containsKey(aliasKey)

    fun setActiveScopeAlias(aliasKey: String, realScopeKey: String) {
        if (aliasKey.isBlank() || realScopeKey.isBlank()) return
        scopeAliases[aliasKey] = realScopeKey
    }

    fun clearScopeAlias(aliasKey: String) {
        if (aliasKey.isBlank()) return
        scopeAliases.remove(aliasKey)
    }

    fun recordViewerOpen(
        scopeKey: String,
        index: Int,
        offsetPx: Int,
        visibleItemIds: Collection<String>,
        openedItemId: String
    ) {
        if (scopeKey.isBlank()) return
        val capped = if (visibleItemIds.size <= MAX_VISIBLE_IDS) {
            visibleItemIds.toList()
        } else {
            visibleItemIds.take(MAX_VISIBLE_IDS)
        }
        snapshots[scopeKey] = GridScrollSnapshot(
            index = index.coerceAtLeast(0),
            offsetPx = offsetPx.coerceAtLeast(0),
            visibleItemIds = capped,
            openedItemId = openedItemId
        )
        lastViewedItemByScope[scopeKey] = openedItemId
        lastViewedUriByScope.remove(scopeKey)
        removedItemsByScope.remove(scopeKey)
        deletedFormerIndexHintByScope.remove(scopeKey)
    }

    fun recordLiveScroll(
        scopeKey: String,
        index: Int,
        offsetPx: Int,
        visibleItemIds: Collection<String>,
        totalItemCount: Int
    ) {
        if (scopeKey.isBlank()) return
        val existing = snapshots[scopeKey]
        // Transient-empty guard: never wipe a saved scroll position when a background refresh
        // or lifecycle resubscribe momentarily reports 0 items.
        if (totalItemCount <= 0) {
            if (existing != null && (existing.index > 0 || existing.offsetPx > 0 || existing.openedItemId != null)) {
                return
            }
            return
        }
        val capped = if (visibleItemIds.size <= MAX_VISIBLE_IDS) {
            visibleItemIds.toList()
        } else {
            visibleItemIds.take(MAX_VISIBLE_IDS)
        }
        snapshots[scopeKey] = GridScrollSnapshot(
            index = index.coerceAtLeast(0),
            offsetPx = offsetPx.coerceAtLeast(0),
            visibleItemIds = capped,
            openedItemId = existing?.openedItemId
        )
    }

    fun onViewerItemSettled(scopeKey: String, itemId: String, itemUri: String? = null) {
        if (scopeKey.isBlank() || itemId.isBlank()) return
        val target = resolveScopeKey(scopeKey)
        lastViewedItemByScope[target] = itemId
        if (!itemUri.isNullOrBlank()) {
            lastViewedUriByScope[target] = itemUri
        }
    }

    fun onViewerClosing(scopeKey: String, finalItemId: String?, finalItemUri: String? = null) {
        if (scopeKey.isBlank()) return
        val target = resolveScopeKey(scopeKey)
        if (!finalItemId.isNullOrBlank()) {
            lastViewedItemByScope[target] = finalItemId
        }
        if (!finalItemUri.isNullOrBlank()) {
            lastViewedUriByScope[target] = finalItemUri
        }
        scopeAliases.remove(scopeKey)
    }

    fun recordItemRemovedInViewer(
        scopeKey: String,
        itemId: String,
        formerIndexInList: Int = -1
    ) {
        if (scopeKey.isBlank() || itemId.isBlank()) return
        val target = resolveScopeKey(scopeKey)
        removedItemsByScope.computeIfAbsent(target) {
            java.util.Collections.synchronizedSet(LinkedHashSet())
        }.add(itemId)
        if (formerIndexInList >= 0) {
            deletedFormerIndexHintByScope[target] = formerIndexInList
        }
    }

    fun peekInitialScroll(scopeKey: String): Pair<Int, Int> {
        val snap = snapshots[scopeKey] ?: return 0 to 0
        return snap.index.coerceAtLeast(0) to snap.offsetPx.coerceAtLeast(0)
    }

    fun hasPendingViewerReturn(scopeKey: String): Boolean =
        snapshots[scopeKey]?.openedItemId != null

    fun resolveAndConsumeViewerReturn(
        scopeKey: String,
        currentItemIds: List<String>,
        maxGridSlotIndex: Int = (currentItemIds.size - 1).coerceAtLeast(0),
        itemIndexToGridSlot: (Int) -> Int = { it },
        currentItemUris: List<String> = emptyList()
    ): ResolvedReturnScroll? {
        if (currentItemIds.isEmpty()) return null
        val saved = snapshots[scopeKey] ?: return null
        val safeMax = maxGridSlotIndex.coerceAtLeast(0)

        val opened = saved.openedItemId
        val lastViewed = lastViewedItemByScope.remove(scopeKey) ?: opened
        val lastViewedUri = lastViewedUriByScope.remove(scopeKey)
        val removed = removedItemsByScope.remove(scopeKey).orEmpty()
        val formerIdxHint = deletedFormerIndexHintByScope.remove(scopeKey)

        // Consume openedItemId once real items are present.
        snapshots[scopeKey] = saved.copy(openedItemId = null)

        if (opened == null && lastViewed == null) {
            return ResolvedReturnScroll(
                index = saved.index.coerceIn(0, safeMax),
                offsetPx = saved.offsetPx.coerceAtLeast(0),
                jumpedToOffScreenItem = false,
                hasPendingViewerReturn = false
            )
        }

        val targetId = lastViewed ?: opened
        if (targetId != null && targetId !in removed) {
            val idxInItems = currentItemIds.indexOf(targetId).let { found ->
                if (found >= 0 || lastViewedUri.isNullOrBlank() || currentItemUris.isEmpty()) found
                else currentItemUris.indexOf(lastViewedUri)
            }
            if (idxInItems >= 0) {
                // Rule 1: Same or still-visible item -> restore exact (index, offsetPx).
                if (targetId == opened || targetId in saved.visibleItemIds) {
                    val exactIdx = saved.index.coerceIn(0, safeMax)
                    val exactOff = if (exactIdx == saved.index) saved.offsetPx.coerceAtLeast(0) else 0
                    snapshots[scopeKey] = saved.copy(
                        index = exactIdx,
                        offsetPx = exactOff,
                        openedItemId = null
                    )
                    return ResolvedReturnScroll(
                        index = exactIdx,
                        offsetPx = exactOff,
                        jumpedToOffScreenItem = false,
                        hasPendingViewerReturn = true
                    )
                }
                // Rule 2: Swiped off-screen -> jump to target slot accounting for headers.
                val targetSlot = itemIndexToGridSlot(idxInItems).coerceIn(0, safeMax)
                snapshots[scopeKey] = GridScrollSnapshot(
                    index = targetSlot,
                    offsetPx = 0,
                    visibleItemIds = listOf(targetId),
                    openedItemId = null
                )
                return ResolvedReturnScroll(
                    index = targetSlot,
                    offsetPx = 0,
                    jumpedToOffScreenItem = true,
                    hasPendingViewerReturn = true
                )
            }
        }

        // Rule 3: Viewed item deleted/moved -> clamp to surviving neighbor row.
        val resolved = if (targetId == opened || (targetId != null && targetId in saved.visibleItemIds)) {
            val clamped = saved.index.coerceIn(0, safeMax)
            val offset = if (clamped == saved.index) saved.offsetPx.coerceAtLeast(0) else 0
            ResolvedReturnScroll(
                index = clamped,
                offsetPx = offset,
                jumpedToOffScreenItem = false,
                hasPendingViewerReturn = true
            )
        } else if (formerIdxHint != null && formerIdxHint >= 0) {
            val neighborIdx = formerIdxHint.coerceIn(0, currentItemIds.lastIndex)
            val neighborSlot = itemIndexToGridSlot(neighborIdx).coerceIn(0, safeMax)
            ResolvedReturnScroll(
                index = neighborSlot,
                offsetPx = 0,
                jumpedToOffScreenItem = true,
                hasPendingViewerReturn = true
            )
        } else {
            ResolvedReturnScroll(
                index = saved.index.coerceIn(0, safeMax),
                offsetPx = 0,
                jumpedToOffScreenItem = false,
                hasPendingViewerReturn = true
            )
        }
        snapshots[scopeKey] = saved.copy(
            index = resolved.index,
            offsetPx = resolved.offsetPx,
            openedItemId = null
        )
        return resolved
    }

    fun clearScope(scopeKey: String) {
        snapshots.remove(scopeKey)
        lastViewedItemByScope.remove(scopeKey)
        lastViewedUriByScope.remove(scopeKey)
        removedItemsByScope.remove(scopeKey)
        deletedFormerIndexHintByScope.remove(scopeKey)
    }

    fun clearScopesWithPrefix(prefix: String) {
        if (prefix.isBlank()) return
        snapshots.keys.filter { it.startsWith(prefix) }.forEach { snapshots.remove(it) }
        lastViewedItemByScope.keys.filter { it.startsWith(prefix) }.forEach { lastViewedItemByScope.remove(it) }
        lastViewedUriByScope.keys.filter { it.startsWith(prefix) }.forEach { lastViewedUriByScope.remove(it) }
        removedItemsByScope.keys.filter { it.startsWith(prefix) }.forEach { removedItemsByScope.remove(it) }
        deletedFormerIndexHintByScope.keys.filter { it.startsWith(prefix) }.forEach { deletedFormerIndexHintByScope.remove(it) }
        scopeAliases.entries.removeIf { (k, v) -> k.startsWith(prefix) || v.startsWith(prefix) }
    }

    fun clearAll() {
        snapshots.clear()
        lastViewedItemByScope.clear()
        lastViewedUriByScope.clear()
        removedItemsByScope.clear()
        deletedFormerIndexHintByScope.clear()
        scopeAliases.clear()
    }

    companion object {
        const val MAX_VISIBLE_IDS = 48
        val Default: ViewerReturnScrollCoordinator = ViewerReturnScrollCoordinator()
    }
}
