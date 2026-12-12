package com.danielsapps.suite1337.ui.explorer

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import com.danielsapps.suite1337.core.explorer.ExplorerSortConfig
import com.danielsapps.suite1337.core.explorer.ExplorerSortEngine
import com.danielsapps.suite1337.core.explorer.ExplorerSortField
import com.danielsapps.suite1337.core.explorer.ExplorerStateCodec
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.smb.PrecomputedViewportLookup
import com.danielsapps.suite1337.core.settings.AppSettings
import kotlinx.coroutines.launch

internal object ExplorerViewModelLifecycleOps {
    data class InitOutcome(
        val hasAllFilesAccess: Boolean,
        val viewMode: ExplorerViewMode,
        val sortConfig: ExplorerSortConfig,
        val showHidden: Boolean,
        val bookmarks: List<ExplorerBookmark>,
        val tabs: List<ExplorerTabState>,
        val leftIdx: Int,
        val rightIdx: Int
    )

    suspend fun initialize(
        loaded: AppSettings,
        mountRegistry: MountRegistry,
        remoteStorageCoordinator: RemoteStorageCoordinator?,
        privacyUnlocked: Boolean,
        initialMountId: String?,
        initialPath: String?,
        buildDefaultBookmarks: () -> List<ExplorerBookmark>,
        tabTitleFor: (String, String) -> String,
        buildFallbackRootTab: () -> ExplorerTabState,
        newTabId: () -> String
    ): InitOutcome {
        mountRegistry.refreshMounts(loaded.explorerSafMountsRaw)
        val allFiles = LocalDirectFileSystem.hasAllFilesAccess()
        val viewMode = runCatching { ExplorerViewMode.valueOf(loaded.explorerViewMode) }
            .getOrDefault(ExplorerViewMode.DETAILED_LIST)
        val sortConfig = ExplorerSortConfig(
            field = runCatching { ExplorerSortField.valueOf(loaded.explorerSortField) }
                .getOrDefault(ExplorerSortField.NATURAL_NUMERIC),
            ascending = loaded.explorerSortAscending,
            foldersFirst = loaded.explorerFoldersFirst
        )
        val unlocked = !loaded.requirePrivacyAuth || privacyUnlocked
        val showHidden = loaded.explorerShowHiddenFiles && unlocked
        val bookmarks = ExplorerStateCodec.parseBookmarks(loaded.explorerBookmarksRaw)
            .ifEmpty { buildDefaultBookmarks() }
        val finalTabs = ExplorerWorkspaceTabHelper.applyInitialRouteTarget(
            ExplorerWorkspaceTabHelper.restoreTabs(
                loaded, mountRegistry, remoteStorageCoordinator, tabTitleFor, buildFallbackRootTab
            ),
            initialMountId, initialPath, mountRegistry, tabTitleFor, newTabId
        )
        val clamped = loaded.explorerActiveTabIndex.coerceIn(0, (finalTabs.size - 1).coerceAtLeast(0))
        val focusMount = initialMountId?.takeIf { it.isNotBlank() }
        val targetIdx = when {
            !initialPath.isNullOrBlank() -> finalTabs.indexOfLast {
                (focusMount == null || it.mountId == focusMount) &&
                    ExplorerPathUtils.normalizePath(it.currentPath) == ExplorerPathUtils.normalizePath(initialPath)
            }.coerceAtLeast(0)
            focusMount != null && mountRegistry.getMount(focusMount) != null ->
                finalTabs.indexOfLast { it.mountId == focusMount }.coerceAtLeast(0)
            else -> clamped
        }
        val rightIdx = if (finalTabs.size > 1) (targetIdx + 1) % finalTabs.size else 0
        return InitOutcome(allFiles, viewMode, sortConfig, showHidden, bookmarks, finalTabs, targetIdx, rightIdx)
    }

    fun sortTabContents(
        snapshot: Map<String, ExplorerTabContentState>,
        config: ExplorerSortConfig
    ): Map<String, ExplorerTabContentState> = snapshot.mapValues { (_, c) ->
        val mutable = if (c.rawNodes is MutableList) c.rawNodes else ArrayList(c.rawNodes)
        val sorted = ExplorerSortEngine.sortInPlace(mutable, config)
        val searchSorted = c.rawSearchResults?.let {
            val sm = if (it is MutableList) it else ArrayList(it)
            ExplorerSortEngine.sortInPlace(sm, config)
        }
        c.copy(rawNodes = sorted, nodes = sorted, rawSearchResults = searchSorted, searchResults = searchSorted, viewportLookup = PrecomputedViewportLookup(sorted))
    }

    fun registerTrimCallback(
        appContext: Context,
        lruCache: ExplorerDirectoryLruCache
    ): ComponentCallbacks2 = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = lruCache.clear()
        override fun onTrimMemory(level: Int) = lruCache.onTrimMemory(level)
    }.also { cb -> runCatching { appContext.registerComponentCallbacks(cb) } }

    fun canNavigateUp(
        tab: ExplorerTabState,
        mountRegistry: MountRegistry
    ): Boolean {
        val fs = mountRegistry.getFileSystem(tab.mountId)
        return (fs != null && ExplorerPathUtils.parentPath(tab.currentPath, fs.rootPath) != null) ||
            tab.history.isNotEmpty()
    }

    fun removeMovedRowFromOpenTabs(
        tabs: List<ExplorerTabState>,
        sourceMountId: String,
        sourceParentPath: String,
        sourcePath: String,
        updateTabContent: (String, (ExplorerTabContentState) -> ExplorerTabContentState) -> Unit
    ) {
        val normParent = ExplorerPathUtils.normalizePath(sourceParentPath)
        val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
        tabs.forEach { tab ->
            if (tab.mountId == sourceMountId && ExplorerPathUtils.normalizePath(tab.currentPath) == normParent) {
                updateTabContent(tab.tabId) { cur ->
                    val f = cur.nodes.filterNot { ExplorerPathUtils.normalizePath(it.path) == normSrc }
                    val fr = cur.rawNodes.filterNot { ExplorerPathUtils.normalizePath(it.path) == normSrc }
                    if (f.size == cur.nodes.size && fr.size == cur.rawNodes.size) cur
                    else cur.copy(nodes = f, rawNodes = fr, viewportLookup = PrecomputedViewportLookup(f))
                }
            }
        }
    }

    fun migrateCachedThumbnail(
        remoteStorageCoordinator: RemoteStorageCoordinator?,
        mountRegistry: MountRegistry,
        event: com.danielsapps.suite1337.core.explorer.ExplorerMovedItemEvent
    ) {
        val store = remoteStorageCoordinator?.mirroredThumbDbStore ?: return
        val sm = mountRegistry.getMount(event.sourceMountId) ?: return
        val dm = mountRegistry.getMount(event.destMountId) ?: return
        val sSpec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
            mountId = event.sourceMountId,
            providerType = sm.providerType,
            folderPath = event.sourceParentPath,
            serverLabelOrHost = remoteStorageCoordinator.serverLabelForMountId(event.sourceMountId)
        )
        val dSpec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
            mountId = event.destMountId,
            providerType = dm.providerType,
            folderPath = event.destParentPath,
            serverLabelOrHost = remoteStorageCoordinator.serverLabelForMountId(event.destMountId)
        )
        if (!event.isDirectory) {
            store.migrateEntryIfCached(sSpec, dSpec, event.sourceName, event.destNode.name, event.destNode.sizeBytes, event.destNode.lastModifiedMs)
        }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching {
                store.migrateThumbnailOnMoveOrRename(
                    srcSpec = sSpec,
                    dstSpec = dSpec,
                    srcName = event.sourceName,
                    dstName = event.destNode.name,
                    newSizeBytes = event.destNode.sizeBytes,
                    newModifiedMs = event.destNode.lastModifiedMs,
                    isDirectory = event.isDirectory
                )
            }
        }
    }
}
