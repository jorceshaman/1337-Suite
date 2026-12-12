package com.danielsapps.suite1337.core.explorer

import java.util.UUID

/**
 * Pure-Kotlin snapshot of a single tab inside the Root Explorer-style multi-tab workspace.
 */
data class WorkspaceTabEntry(
    val tabId: String,
    val mountId: String,
    val currentPath: String,
    val autoTitle: String,
    val customTitle: String = "",
    val viewMode: ExplorerViewMode? = null,
    val history: List<Pair<String, String>> = emptyList()
) {
    val effectiveTitle: String
        get() = customTitle.trim().ifBlank { autoTitle }
}

/**
 * Immutable multi-tab workspace state supporting independent back stacks, custom labels,
 * per-tab view modes, reordering, duplication, and close-others operations.
 */
data class ExplorerWorkspaceSnapshot(
    val tabs: List<WorkspaceTabEntry>,
    val activeIndex: Int
) {
    val activeTab: WorkspaceTabEntry?
        get() = tabs.getOrNull(activeIndex) ?: tabs.firstOrNull()
}

object ExplorerMultiTabWorkspace {
    const val MAX_HISTORY_ENTRIES = 40

    fun openTab(
        state: ExplorerWorkspaceSnapshot,
        newTab: WorkspaceTabEntry
    ): ExplorerWorkspaceSnapshot {
        val updated = state.tabs + newTab
        return ExplorerWorkspaceSnapshot(
            tabs = updated,
            activeIndex = updated.lastIndex
        )
    }

    fun navigateTab(
        state: ExplorerWorkspaceSnapshot,
        tabId: String,
        targetMountId: String,
        targetPath: String,
        newAutoTitle: String,
        pushHistory: Boolean = true
    ): ExplorerWorkspaceSnapshot {
        val updated = state.tabs.map { tab ->
            if (tab.tabId != tabId) {
                tab
            } else if (tab.mountId == targetMountId && tab.currentPath == targetPath) {
                tab
            } else {
                val nextHistory = if (pushHistory) {
                    (tab.history + (tab.mountId to tab.currentPath)).takeLast(MAX_HISTORY_ENTRIES)
                } else {
                    tab.history
                }
                tab.copy(
                    mountId = targetMountId,
                    currentPath = targetPath,
                    autoTitle = newAutoTitle,
                    history = nextHistory
                )
            }
        }
        return state.copy(tabs = updated)
    }

    fun navigateTabUp(
        state: ExplorerWorkspaceSnapshot,
        tabId: String,
        parentPath: String?,
        titleResolver: (mountId: String, path: String) -> String
    ): Pair<ExplorerWorkspaceSnapshot, Boolean> {
        val tab = state.tabs.firstOrNull { it.tabId == tabId } ?: return state to false
        if (parentPath != null) {
            val next = navigateTab(
                state = state,
                tabId = tabId,
                targetMountId = tab.mountId,
                targetPath = parentPath,
                newAutoTitle = titleResolver(tab.mountId, parentPath),
                pushHistory = true
            )
            return next to true
        }
        val prev = tab.history.lastOrNull() ?: return state to false
        val updated = state.tabs.map { current ->
            if (current.tabId != tabId) {
                current
            } else {
                current.copy(
                    mountId = prev.first,
                    currentPath = prev.second,
                    autoTitle = titleResolver(prev.first, prev.second),
                    history = current.history.dropLast(1)
                )
            }
        }
        return state.copy(tabs = updated) to true
    }

    fun renameTab(
        state: ExplorerWorkspaceSnapshot,
        tabId: String,
        customTitle: String
    ): ExplorerWorkspaceSnapshot {
        val cleaned = customTitle.trim().take(32)
        val updated = state.tabs.map { tab ->
            if (tab.tabId == tabId) tab.copy(customTitle = cleaned) else tab
        }
        return state.copy(tabs = updated)
    }

    fun duplicateTab(
        state: ExplorerWorkspaceSnapshot,
        tabId: String,
        newTabId: String
    ): ExplorerWorkspaceSnapshot {
        val idx = state.tabs.indexOfFirst { it.tabId == tabId }
        if (idx < 0) return state
        val source = state.tabs[idx]
        val clone = source.copy(tabId = newTabId)
        val updated = state.tabs.toMutableList().apply { add(idx + 1, clone) }
        return ExplorerWorkspaceSnapshot(tabs = updated, activeIndex = idx + 1)
    }

    fun moveTabLeft(
        state: ExplorerWorkspaceSnapshot,
        tabId: String
    ): ExplorerWorkspaceSnapshot {
        val idx = state.tabs.indexOfFirst { it.tabId == tabId }
        if (idx <= 0) return state
        val updated = state.tabs.toMutableList()
        val item = updated.removeAt(idx)
        updated.add(idx - 1, item)
        val newActive = when (state.activeIndex) {
            idx -> idx - 1
            idx - 1 -> idx
            else -> state.activeIndex
        }
        return ExplorerWorkspaceSnapshot(tabs = updated, activeIndex = newActive)
    }

    fun moveTabRight(
        state: ExplorerWorkspaceSnapshot,
        tabId: String
    ): ExplorerWorkspaceSnapshot {
        val idx = state.tabs.indexOfFirst { it.tabId == tabId }
        if (idx < 0 || idx >= state.tabs.lastIndex) return state
        val updated = state.tabs.toMutableList()
        val item = updated.removeAt(idx)
        updated.add(idx + 1, item)
        val newActive = when (state.activeIndex) {
            idx -> idx + 1
            idx + 1 -> idx
            else -> state.activeIndex
        }
        return ExplorerWorkspaceSnapshot(tabs = updated, activeIndex = newActive)
    }

    fun closeTab(
        state: ExplorerWorkspaceSnapshot,
        tabIndex: Int
    ): ExplorerWorkspaceSnapshot {
        if (state.tabs.size <= 1 || tabIndex !in state.tabs.indices) return state
        val updated = state.tabs.toMutableList().apply { removeAt(tabIndex) }
        val newActive = when {
            state.activeIndex == tabIndex -> (tabIndex - 1).coerceIn(0, updated.lastIndex)
            state.activeIndex > tabIndex -> state.activeIndex - 1
            else -> state.activeIndex.coerceIn(0, updated.lastIndex)
        }
        return ExplorerWorkspaceSnapshot(tabs = updated, activeIndex = newActive)
    }

    fun closeOtherTabs(
        state: ExplorerWorkspaceSnapshot,
        keepTabId: String
    ): ExplorerWorkspaceSnapshot {
        val kept = state.tabs.firstOrNull { it.tabId == keepTabId } ?: return state
        return ExplorerWorkspaceSnapshot(tabs = listOf(kept), activeIndex = 0)
    }

    fun setTabViewMode(
        state: ExplorerWorkspaceSnapshot,
        tabId: String,
        viewMode: ExplorerViewMode?
    ): ExplorerWorkspaceSnapshot {
        val updated = state.tabs.map { tab ->
            if (tab.tabId == tabId) tab.copy(viewMode = viewMode) else tab
        }
        return state.copy(tabs = updated)
    }

    fun toPersistedTabs(
        tabs: List<WorkspaceTabEntry>,
        overrideMapper: ((WorkspaceTabEntry) -> PersistedExplorerTab?)? = null
    ): List<PersistedExplorerTab> = tabs.map { tab ->
        overrideMapper?.invoke(tab) ?: PersistedExplorerTab(
            tabId = tab.tabId,
            mountId = tab.mountId,
            path = tab.currentPath,
            title = tab.autoTitle,
            customTitle = tab.customTitle,
            viewMode = tab.viewMode?.name.orEmpty(),
            history = tab.history
        )
    }

    fun fromPersistedTabs(
        persisted: List<PersistedExplorerTab>,
        activeIndex: Int = 0
    ): ExplorerWorkspaceSnapshot {
        val seenIds = HashSet<String>()
        val entries = persisted.map { p ->
            val uniqueId = if (p.tabId.isNotBlank() && seenIds.add(p.tabId)) {
                p.tabId
            } else {
                UUID.randomUUID().toString().also { seenIds.add(it) }
            }
            WorkspaceTabEntry(
                tabId = uniqueId,
                mountId = p.mountId,
                currentPath = p.path,
                autoTitle = p.title,
                customTitle = p.customTitle,
                viewMode = p.viewMode.takeIf { it.isNotBlank() }?.let { raw ->
                    runCatching { ExplorerViewMode.valueOf(raw) }.getOrNull()
                },
                history = p.history
            )
        }
        val clamped = if (entries.isEmpty()) 0 else activeIndex.coerceIn(0, entries.lastIndex)
        return ExplorerWorkspaceSnapshot(tabs = entries, activeIndex = clamped)
    }
}
