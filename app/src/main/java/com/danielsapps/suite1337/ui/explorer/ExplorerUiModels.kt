package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.core.gallery.BatchRenameSpec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerBookmark
import com.danielsapps.suite1337.core.explorer.ExplorerClipboard
import com.danielsapps.suite1337.core.explorer.ExplorerConflictPrompt
import com.danielsapps.suite1337.core.explorer.ExplorerSortConfig
import com.danielsapps.suite1337.core.explorer.ExplorerTransferErrorStripState
import com.danielsapps.suite1337.core.explorer.ExplorerTransferProgress
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.explorer.FileChecksums
import com.danielsapps.suite1337.core.explorer.HashComparisonResult
import com.danielsapps.suite1337.core.explorer.VirtualServerAccountEntry
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSourceRef
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.viewers.ApkMetadataReport
import com.danielsapps.suite1337.core.gallery.ExplorerBatchRenamePreviewRow
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.PrecomputedViewportLookup
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.ui.UiText
import java.util.Collections

internal data class CachedDirectoryEntries(
    val rawNodes: List<ExplorerNode>,
    val hasNomediaSentinel: Boolean,
    val isRootWritable: Boolean?,
    val cachedAtMs: Long,
    val sortedForConfig: ExplorerSortConfig? = null
)

/**
 * Thread-safe item-weighted stale-while-revalidate LRU cache (`maxFolders = 32`,
 * `maxTotalCachedEntries = 30_000`). Skips background retention for mega-folders (`> 20_000`
 * entries) and clears completely on `TRIM_MEMORY_UI_HIDDEN` / `TRIM_MEMORY_BACKGROUND`.
 */
internal class ExplorerDirectoryLruCache(
    private val maxFolders: Int = ExplorerViewModel.MAX_DIRECTORY_LRU_ENTRIES,
    private val maxTotalCachedEntries: Int = MAX_TOTAL_CACHED_ENTRIES,
    private val megaFolderSkipThreshold: Int = MEGA_FOLDER_SKIP_THRESHOLD
) {
    constructor(maxEntries: Int) : this(
        maxFolders = maxEntries,
        maxTotalCachedEntries = MAX_TOTAL_CACHED_ENTRIES,
        megaFolderSkipThreshold = MEGA_FOLDER_SKIP_THRESHOLD
    )

    private data class Key(
        val mountId: String,
        val normalizedPath: String,
        val includeHidden: Boolean
    )

    private val map = LinkedHashMap<Key, CachedDirectoryEntries>(maxFolders, 0.75f, true)
    private var totalItems: Int = 0

    fun get(mountId: String, normPath: String, includeHidden: Boolean): CachedDirectoryEntries? =
        synchronized(map) {
            map[Key(mountId, ExplorerPathUtils.normalizePath(normPath), includeHidden)]
        }

    fun put(
        mountId: String,
        normPath: String,
        includeHidden: Boolean,
        entry: CachedDirectoryEntries
    ) {
        val key = Key(mountId, ExplorerPathUtils.normalizePath(normPath), includeHidden)
        val newSize = entry.rawNodes.size
        synchronized(map) {
            val prev = map.remove(key)
            if (prev != null) totalItems = (totalItems - prev.rawNodes.size).coerceAtLeast(0)
            if (newSize > megaFolderSkipThreshold) return
            map[key] = entry
            totalItems += newSize
            evictOverBudgetLocked()
        }
    }

    private fun evictOverBudgetLocked() {
        val iter = map.entries.iterator()
        while (iter.hasNext() && (map.size > maxFolders || totalItems > maxTotalCachedEntries)) {
            val eldest = iter.next()
            totalItems = (totalItems - eldest.value.rawNodes.size).coerceAtLeast(0)
            iter.remove()
        }
    }

    fun onTrimMemory(level: Int) {
        if (level >= TRIM_MEMORY_UI_HIDDEN_LEVEL) {
            clear()
        }
    }

    fun invalidate(mountId: String, path: String? = null) {
        val normTarget = path?.let { ExplorerPathUtils.normalizePath(it) }
        synchronized(map) {
            val iter = map.entries.iterator()
            while (iter.hasNext()) {
                val (key, value) = iter.next()
                if (key.mountId == mountId && (normTarget == null || key.normalizedPath == normTarget)) {
                    totalItems = (totalItems - value.rawNodes.size).coerceAtLeast(0)
                    iter.remove()
                }
            }
        }
    }

    /** Evicts [rootPath] and any cached descendant folders on [mountId] (used after folder moves). */
    fun invalidateSubtree(mountId: String, rootPath: String) {
        val normRoot = ExplorerPathUtils.normalizePath(rootPath)
        synchronized(map) {
            val iter = map.entries.iterator()
            while (iter.hasNext()) {
                val (key, value) = iter.next()
                if (key.mountId == mountId && ExplorerPathUtils.isSameOrDescendantPath(normRoot, key.normalizedPath)) {
                    totalItems = (totalItems - value.rawNodes.size).coerceAtLeast(0)
                    iter.remove()
                }
            }
        }
    }

    fun clear() = synchronized(map) {
        map.clear()
        totalItems = 0
    }

    fun size(): Int = synchronized(map) { map.size }

    fun totalCachedEntries(): Int = synchronized(map) { totalItems }

    companion object {
        const val MAX_TOTAL_CACHED_ENTRIES = 30_000
        const val MEGA_FOLDER_SKIP_THRESHOLD = 20_000
        const val TRIM_MEMORY_UI_HIDDEN_LEVEL = 20
    }
}

enum class ExplorerPane {
    LEFT,
    RIGHT
}

data class ExplorerTabState(
    val tabId: String,
    val mountId: String,
    val currentPath: String,
    val title: String,
    val history: List<Pair<String, String>> = emptyList(),
    val searchQuery: String = "",
    val isSearchOpen: Boolean = false,
    val customTitle: String = "",
    val viewModeOverride: ExplorerViewMode? = null,
    val isRefreshing: Boolean = false
) {
    val effectiveTitle: String
        get() = customTitle.trim().ifBlank { title }
}

data class ExplorerTabContentState(
    val rawNodes: List<ExplorerNode> = emptyList(),
    val nodes: List<ExplorerNode> = emptyList(),
    val rawSearchResults: List<ExplorerNode>? = null,
    val searchResults: List<ExplorerNode>? = null,
    val isSearching: Boolean = false,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isProgressiveLoadingMore: Boolean = false,
    val progressiveLoadedCount: Int = 0,
    val scanningFoundCount: Int = 0,
    val isSortingLargeFolder: Boolean = false,
    val viewportLookup: PrecomputedViewportLookup? = null,
    val isRestrictedScopedDir: Boolean = false,
    val hasNomediaSentinel: Boolean = false,
    val errorMessage: UiText? = null,
    val errorTechnicalDetails: String? = null,
    val virtualServerEntries: List<VirtualServerAccountEntry> = emptyList(),
    val isSmbIpcRestricted: Boolean = false,
    val thumbnailsReady: Boolean = true,
    val thumbnailEpoch: Long = 0L,
    val thumbReadyGeneration: Long = 0L,
    val completedThumbPaths: Set<String> = emptySet()
) {
    val isDirectoryPaginating: Boolean
        get() = isProgressiveLoadingMore
}

data class ExplorerPropertiesState(
    val node: ExplorerNode,
    val isComputingChecksums: Boolean = false,
    val checksumProgress: Float = 0f,
    val checksums: FileChecksums? = null,
    val checksumError: UiText? = null,
    val cachedSampleSha256: String? = null,
    val cachedFullSha256: String? = null,
    val isUpgradingFullSha256: Boolean = false,
    val comparisonInput: String = "",
    val comparisonResult: HashComparisonResult? = null,
    val folderFileCount: Int? = null,
    val folderSubdirCount: Int? = null,
    val folderTotalBytes: Long? = null,
    val isComputingFolderStats: Boolean = false
)

data class ExplorerBatchRenameSheetState(
    val mountId: String,
    val folderPath: String,
    val folderName: String,
    val nodes: List<ExplorerNode>,
    val spec: BatchRenameSpec = BatchRenameSpec(pattern = "{original}"),
    val previews: List<ExplorerBatchRenamePreviewRow> = emptyList(),
    val isApplying: Boolean = false
)

data class ExplorerArchiveCreateDialogState(
    val sources: List<ArchiveSourceRef>,
    val targetMountId: String,
    val targetParentPath: String,
    val destinationSummary: String
)

data class ExplorerArchiveExtractDialogState(
    val archiveMountId: String,
    val archivePath: String,
    val archiveName: String,
    val targetMountId: String,
    val targetParentPath: String,
    val destinationSummary: String,
    val selectedEntryPaths: List<String>? = null
)

data class ExplorerArchivePasswordPromptState(
    val tabId: String,
    val archiveMountId: String,
    val hostMountId: String,
    val hostArchivePath: String,
    val hostArchiveName: String,
    val passwordKey: String,
    val wrongPassword: Boolean
)

data class ExplorerApkInspectorState(
    val node: ExplorerNode,
    val isLoading: Boolean = true,
    val report: ApkMetadataReport? = null,
    val errorMessage: UiText? = null
)

data class ExplorerUiState(
    val mounts: List<ExplorerMount> = emptyList(),
    val quotas: Map<String, ExplorerStorageQuota> = emptyMap(),
    val tabs: List<ExplorerTabState> = emptyList(),
    val tabContents: Map<String, ExplorerTabContentState> = emptyMap(),
    val leftTabIndex: Int = 0,
    val rightTabIndex: Int = 1,
    val focusedPane: ExplorerPane = ExplorerPane.LEFT,
    val dualPaneOverride: Boolean? = null,
    val bookmarks: List<ExplorerBookmark> = emptyList(),
    val hasHomeTabsConfigured: Boolean = false,
    val selectedNodes: Map<String, ExplorerNode> = emptyMap(),
    val viewMode: ExplorerViewMode = ExplorerViewMode.COMPACT_LIST,
    val sortConfig: ExplorerSortConfig = ExplorerSortConfig(),
    val showHiddenFiles: Boolean = false,
    val effectiveShowHidden: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val clipboard: ExplorerClipboard? = null,
    val activeTransfer: ExplorerTransferProgress? = null,
    val lastTransferError: ExplorerTransferErrorStripState? = null,
    val pendingConflict: ExplorerConflictPrompt? = null,
    val propertiesState: ExplorerPropertiesState? = null,
    val batchRenameState: ExplorerBatchRenameSheetState? = null,
    val archiveCreateState: ExplorerArchiveCreateDialogState? = null,
    val archiveExtractState: ExplorerArchiveExtractDialogState? = null,
    val archivePasswordPrompt: ExplorerArchivePasswordPromptState? = null,
    val apkInspectorState: ExplorerApkInspectorState? = null,
    val posixDialogState: ExplorerPosixDialogState? = null,
    val smbThumbPackByFolderKey: Map<String, Boolean> = emptyMap(),
    val remoteThumbMode: ExplorerRemoteThumbMode = ExplorerRemoteThumbMode.SHARED_PACK,
    val tabScrollPositions: Map<String, Pair<Int, Int>> = emptyMap(),
    val tabScrollCommands: Map<String, PendingFolderScrollCommand> = emptyMap(),
    val isRootCurrentPathWritable: Boolean = false,
    val statusMessage: UiText? = null
) {
    val activeTabIndex: Int
        get() = if (focusedPane == ExplorerPane.LEFT) leftTabIndex else rightTabIndex

    val activeTab: ExplorerTabState?
        get() = tabs.getOrNull(activeTabIndex) ?: tabs.firstOrNull()

    val isSelectionMode: Boolean
        get() = selectedNodes.isNotEmpty()

    companion object {
        fun selectionKey(node: ExplorerNode): String = "${node.mountId}::${node.path}"
    }
}
