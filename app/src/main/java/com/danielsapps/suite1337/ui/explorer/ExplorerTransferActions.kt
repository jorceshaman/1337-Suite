package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerConflictAction
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Clipboard, cross-pane transfers, conflict resolution and transfer-completion status/refresh. Extracted from [ExplorerViewModel]; behavior unchanged. */
internal class ExplorerTransferActions(
    private val scope: CoroutineScope,
    private val host: ExplorerActionHost,
    private val transferQueueManager: ExplorerTransferQueueManager,
    private val tabsFlow: MutableStateFlow<List<ExplorerTabState>>,
    private val leftTabIndexFlow: MutableStateFlow<Int>,
    private val rightTabIndexFlow: MutableStateFlow<Int>,
    private val selectedNodesFlow: MutableStateFlow<Map<String, ExplorerNode>>,
    private val statusMessageFlow: MutableStateFlow<UiText?>
) {
    fun copySelectionToClipboard() {
        val items = selectedNodesFlow.value.values.toList()
        if (items.isEmpty()) return
        transferQueueManager.setClipboard(items, isCut = false)
        host.clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.explorer_vm_clip_copied_count, items.size)
    }

    fun cutSelectionToClipboard() {
        val items = selectedNodesFlow.value.values.toList()
        if (items.isEmpty()) return
        transferQueueManager.setClipboard(items, isCut = true)
        host.clearSelection()
        statusMessageFlow.value = UiText.PluralResource(R.plurals.explorer_vm_clip_cut_count, items.size)
    }

    fun copySingleToClipboard(node: ExplorerNode, isCut: Boolean) {
        transferQueueManager.setClipboard(listOf(node), isCut = isCut)
        host.clearSelection()
        statusMessageFlow.value = UiText.StringResource(
            if (isCut) R.string.explorer_vm_clip_cut_one else R.string.explorer_vm_clip_copied_one,
            node.name
        )
    }

    fun pasteClipboardIntoActiveTab() {
        val tab = host.activeTabOrNull() ?: return
        host.clearSelection()
        transferQueueManager.pasteClipboardInto(
            targetMountId = tab.mountId,
            targetDirPath = tab.currentPath
        )
    }

    fun moveSelectionTo(destination: TransferDestination) {
        val items = selectedNodesFlow.value.values.toList()
        if (items.isEmpty()) return
        transferNodesToDestination(items, destination, isMove = true)
    }

    fun copySelectionTo(destination: TransferDestination) {
        val items = selectedNodesFlow.value.values.toList()
        if (items.isEmpty()) return
        transferNodesToDestination(items, destination, isMove = false)
    }

    fun transferNodesToDestination(
        nodes: List<ExplorerNode>,
        destination: TransferDestination,
        isMove: Boolean
    ) {
        if (nodes.isEmpty()) return
        val (targetMountId, targetDirPath) = when (destination) {
            is TransferDestination.ExplorerMountDirectory -> destination.mountId to destination.remotePath
            is TransferDestination.LocalDirectory -> MountRegistry.PRIMARY_LOCAL_MOUNT_ID to destination.directory.absolutePath
            is TransferDestination.SafTreeDirectory -> destination.treeOrDocUri.toString() to "/"
        }
        host.clearSelection()
        transferQueueManager.enqueueTransfer(
            items = nodes,
            targetMountId = targetMountId,
            targetDirPath = targetDirPath,
            isMove = isMove,
            clearClipboardOnSuccess = false
        )
    }

    fun clearClipboard() {
        transferQueueManager.clearClipboard()
    }

    fun transferToOppositePane(
        sourcePane: ExplorerPane,
        move: Boolean,
        explicitNodes: List<ExplorerNode>? = null
    ) {
        val targetIdx = if (sourcePane == ExplorerPane.LEFT) rightTabIndexFlow.value else leftTabIndexFlow.value
        val targetTab = tabsFlow.value.getOrNull(targetIdx) ?: return
        val items = explicitNodes ?: selectedNodesFlow.value.values.toList()
        if (items.isEmpty()) return
        host.clearSelection()
        transferQueueManager.enqueueTransfer(
            items = items,
            targetMountId = targetTab.mountId,
            targetDirPath = targetTab.currentPath,
            isMove = move,
            clearClipboardOnSuccess = false
        )
    }

    fun resolveConflict(action: ExplorerConflictAction, applyToAll: Boolean) {
        transferQueueManager.resolveConflict(action, applyToAll)
    }

    fun cancelActiveTransfer() {
        transferQueueManager.cancelActiveTransfer()
    }

    fun observeCompletions() {
        scope.launch {
            transferQueueManager.movedItemEvents.collect { ev ->
                if (ev.isDirectory) {
                    host.invalidateDirectorySubtree(ev.sourceMountId, ev.sourcePath)
                }
                host.invalidateDirectoryCache(ev.sourceMountId, ev.sourceParentPath)
                host.invalidateDirectoryCache(ev.destMountId, ev.destParentPath)
                host.removeMovedRowOptimistically(ev.sourceMountId, ev.sourceParentPath, ev.sourcePath)
                host.migrateCachedThumbnail(ev)
                tabsFlow.value.forEach { tab ->
                    val normTab = ExplorerPathUtils.normalizePath(tab.currentPath)
                    val matchesSrc = tab.mountId == ev.sourceMountId &&
                        normTab == ExplorerPathUtils.normalizePath(ev.sourceParentPath)
                    val matchesDst = tab.mountId == ev.destMountId &&
                        normTab == ExplorerPathUtils.normalizePath(ev.destParentPath)
                    if (matchesSrc || matchesDst) {
                        host.loadTabDirectory(tab.tabId, silentRefresh = true)
                    }
                }
            }
        }
        scope.launch {
            transferQueueManager.transferEvents.collect { event ->
                val summary = event.summary
                val msg: UiText = when {
                    summary.wasCancelled && summary.succeededCount > 0 ->
                        UiText.StringResource(
                            if (summary.isMove) R.string.explorer_vm_tx_cancelled_moved else R.string.explorer_vm_tx_cancelled_copied,
                            summary.succeededCount
                        )
                    summary.wasCancelled ->
                        UiText.StringResource(R.string.explorer_vm_tx_cancelled)
                    summary.failedMessages.isEmpty() -> {
                        val base = com.danielsapps.suite1337.core.explorer.ExplorerTransferStageFormatter.formatCompletionUiText(
                            isMove = summary.isMove,
                            filesProcessed = summary.filesProcessed,
                            foldersProcessed = summary.foldersProcessed,
                            logicalBytesProcessed = summary.logicalBytesProcessed,
                            countTruncatedByBudget = summary.countTruncatedByBudget,
                            fallbackItemCount = summary.succeededCount
                        )
                        if (summary.skippedCount > 0) {
                            UiText.StringResource(R.string.explorer_vm_tx_with_skipped, base, summary.skippedCount)
                        } else {
                            base
                        }
                    }
                    else -> {
                        val base = com.danielsapps.suite1337.core.explorer.ExplorerTransferStageFormatter.formatCompletionUiText(
                            isMove = summary.isMove,
                            filesProcessed = summary.filesProcessed,
                            foldersProcessed = summary.foldersProcessed,
                            logicalBytesProcessed = summary.logicalBytesProcessed,
                            countTruncatedByBudget = summary.countTruncatedByBudget,
                            fallbackItemCount = summary.succeededCount
                        )
                        UiText.StringResource(R.string.explorer_vm_tx_with_failed, base, summary.failedMessages.size)
                    }
                }
                statusMessageFlow.value = msg

                // Invalidate LRU directory cache for every affected mount/path before refreshing tabs.
                event.affectedMountPaths.forEach { (mId, dirPath) ->
                    host.invalidateDirectorySubtree(mId, dirPath)
                }
                // Refresh all tabs currently showing any affected mount/path or its parent silently
                tabsFlow.value.forEach { tab ->
                    val needsRefresh = event.affectedMountPaths.any { (mId, dirPath) ->
                        tab.mountId == mId && (
                            ExplorerPathUtils.normalizePath(tab.currentPath) == ExplorerPathUtils.normalizePath(dirPath) ||
                                ExplorerPathUtils.isSameOrDescendantPath(dirPath, tab.currentPath) ||
                                ExplorerPathUtils.isSameOrDescendantPath(tab.currentPath, dirPath)
                            )
                    }
                    if (needsRefresh) {
                        host.loadTabDirectory(tab.tabId, silentRefresh = true)
                    }
                }
            }
        }
    }
}
