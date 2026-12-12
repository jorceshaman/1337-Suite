package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.core.explorer.ExplorerMovedItemEvent
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode

/**
 * Narrow view of [ExplorerViewModel] that the extracted action delegates use for tab, selection
 * and navigation operations they do not own.
 */
internal interface ExplorerActionHost {
    fun activeTabOrNull(): ExplorerTabState?
    fun peerTabOrNull(referenceTabId: String? = null): ExplorerTabState?
    fun resolveWritableDestination(preferredTab: ExplorerTabState?, fallbackNode: ExplorerNode?): Pair<String, String>
    fun clearSelection()
    fun loadTabDirectory(tabId: String, silentRefresh: Boolean = false)
    fun persistTabs()
    fun buildFallbackRootTab(): ExplorerTabState
    fun tabTitleFor(mountId: String, path: String): String
    fun navigateUp(tabId: String): Boolean
    fun navigateTo(tabId: String, mountId: String, path: String, pushHistory: Boolean = true)
    fun openNewTab(mountId: String? = null, path: String? = null)
    fun refreshMatchingTabs(mountId: String)
    fun refreshAllOpenTabs()
    fun refreshTab(tabId: String, forceNetwork: Boolean = true)
    fun invalidateDirectoryCache(mountId: String, path: String? = null)
    fun invalidateDirectorySubtree(mountId: String, rootPath: String) = invalidateDirectoryCache(mountId, rootPath)
    fun removeMovedRowOptimistically(sourceMountId: String, sourceParentPath: String, sourcePath: String) {}
    fun migrateCachedThumbnail(event: ExplorerMovedItemEvent) {}
}
