package com.danielsapps.suite1337.ui.explorer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.settings.ExplorerBackScrollBehavior
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class SavedFolderScroll(
    val index: Int,
    val offsetPx: Int,
    val lastEnteredChildUri: String? = null,
    val anchorNodeUri: String? = null,
    val visibleEntryNames: List<String> = emptyList(),
    val openedEntryName: String? = null,
    val hasParentFolderRow: Boolean = false
)

enum class ExplorerScrollNavKind {
    FORWARD_RESET_TO_TOP,
    BACK_OR_UP,
    VIEWER_RETURN
}

data class PendingFolderScrollCommand(
    val transitionId: Long,
    val canonicalFolderKey: String,
    val navKind: ExplorerScrollNavKind,
    val savedScroll: SavedFolderScroll?
)

/**
 * Pure-JVM per-tab, per-folder scroll-position memory.
 *
 * - Entering a child / new folder always emits [ExplorerScrollNavKind.FORWARD_RESET_TO_TOP] -> `(0, 0)`.
 * - Returning via `Back`, `..` (`Parent folder`), or an ancestor path jump restores the exact
 *   saved `(index, offsetPx)` (falling back to [SavedFolderScroll.lastEnteredChildUri] when items
 *   shifted) if [ExplorerBackScrollBehavior.RETURN_TO_PREVIOUS_SPOT] is active, or `(0, 0)` when
 *   [ExplorerBackScrollBehavior.SCROLL_TO_TOP] is configured.
 */
class ExplorerTabScrollMemory {

    private val savedByTab = ConcurrentHashMap<String, MutableMap<String, SavedFolderScroll>>()
    private val liveScrollByTabFolder = ConcurrentHashMap<String, Pair<String, SavedFolderScroll>>()
    private val lastCommandByTab = ConcurrentHashMap<String, PendingFolderScrollCommand>()
    private val consumedTransitionsByTab = ConcurrentHashMap<String, Long>()
    private val transitionIdGen = AtomicLong(1L)

    fun canonicalFolderKey(mountId: String, folderPath: String): String =
        "$mountId::${ExplorerPathUtils.normalizePath(folderPath)}"

    fun canonicalNodeKey(mountId: String, nodePath: String): String =
        "$mountId::${ExplorerPathUtils.normalizePath(nodePath)}"

    fun recordFolderScrollInit(tabId: String, canonicalFolderKey: String) {
        val init = SavedFolderScroll(index = 0, offsetPx = 0)
        savedByTab.computeIfAbsent(tabId) { LinkedHashMap() }[canonicalFolderKey] = init
        liveScrollByTabFolder[tabId] = canonicalFolderKey to init
        lastCommandByTab.remove(tabId)
        consumedTransitionsByTab.remove(tabId)
    }

    /** Records the active scroll viewport strictly scoped to [canonicalFolderKey]. */
    fun recordLiveScroll(
        tabId: String,
        canonicalFolderKey: String,
        firstVisibleIndex: Int,
        scrollOffsetPx: Int,
        anchorNodeUri: String? = null
    ) {
        val safeIdx = firstVisibleIndex.coerceAtLeast(0)
        val safeOff = scrollOffsetPx.coerceAtLeast(0)
        val existing = savedByTab[tabId]?.get(canonicalFolderKey)
        val saved = SavedFolderScroll(
            index = safeIdx,
            offsetPx = safeOff,
            lastEnteredChildUri = existing?.lastEnteredChildUri,
            anchorNodeUri = anchorNodeUri ?: existing?.anchorNodeUri,
            visibleEntryNames = existing?.visibleEntryNames.orEmpty(),
            openedEntryName = existing?.openedEntryName,
            hasParentFolderRow = existing?.hasParentFolderRow ?: false
        )
        liveScrollByTabFolder[tabId] = canonicalFolderKey to saved
        savedByTab.computeIfAbsent(tabId) { LinkedHashMap() }[canonicalFolderKey] = saved
    }

    /** Records viewport position plus up to 48 visible entry names while preserving pending viewer-return state. */
    fun recordLiveViewport(
        tabId: String,
        canonicalFolderKey: String,
        firstVisibleIndex: Int,
        scrollOffsetPx: Int,
        anchorNodeUri: String? = null,
        visibleEntryNames: List<String> = emptyList(),
        hasParentFolderRow: Boolean = false
    ) {
        val safeIdx = firstVisibleIndex.coerceAtLeast(0)
        val safeOff = scrollOffsetPx.coerceAtLeast(0)
        val existing = savedByTab[tabId]?.get(canonicalFolderKey)
        val cappedVisible = if (visibleEntryNames.size <= MAX_VISIBLE_ENTRY_NAMES) {
            visibleEntryNames
        } else {
            visibleEntryNames.take(MAX_VISIBLE_ENTRY_NAMES)
        }
        val saved = SavedFolderScroll(
            index = safeIdx,
            offsetPx = safeOff,
            lastEnteredChildUri = existing?.lastEnteredChildUri,
            anchorNodeUri = anchorNodeUri ?: existing?.anchorNodeUri,
            visibleEntryNames = if (cappedVisible.isNotEmpty()) cappedVisible else existing?.visibleEntryNames.orEmpty(),
            openedEntryName = existing?.openedEntryName,
            hasParentFolderRow = hasParentFolderRow
        )
        liveScrollByTabFolder[tabId] = canonicalFolderKey to saved
        savedByTab.computeIfAbsent(tabId) { LinkedHashMap() }[canonicalFolderKey] = saved
    }

    /**
     * Arms viewer-return restoration right before launching `MediaViewerScreen` or any built-in
     * file viewer (PDF/EPUB/Comic/Text/Hex/SQLite/APK/Audio), and marks the tab's latest folder
     * transition consumed so a prior `FORWARD_RESET_TO_TOP` never re-fires on remount.
     */
    fun recordViewerOpen(
        tabId: String,
        canonicalFolderKey: String,
        openedEntryName: String,
        firstVisibleIndex: Int? = null,
        scrollOffsetPx: Int? = null,
        visibleEntryNames: List<String>? = null,
        hasParentFolderRow: Boolean? = null
    ) {
        val existing = liveScrollByTabFolder[tabId]?.takeIf { it.first == canonicalFolderKey }?.second
            ?: savedByTab[tabId]?.get(canonicalFolderKey)
            ?: SavedFolderScroll(index = 0, offsetPx = 0)
        val cappedVisible = visibleEntryNames?.let {
            if (it.size <= MAX_VISIBLE_ENTRY_NAMES) it else it.take(MAX_VISIBLE_ENTRY_NAMES)
        } ?: existing.visibleEntryNames
        val updated = existing.copy(
            index = (firstVisibleIndex ?: existing.index).coerceAtLeast(0),
            offsetPx = (scrollOffsetPx ?: existing.offsetPx).coerceAtLeast(0),
            visibleEntryNames = cappedVisible,
            openedEntryName = openedEntryName,
            hasParentFolderRow = hasParentFolderRow ?: existing.hasParentFolderRow
        )
        liveScrollByTabFolder[tabId] = canonicalFolderKey to updated
        savedByTab.computeIfAbsent(tabId) { LinkedHashMap() }[canonicalFolderKey] = updated
        lastCommandByTab[tabId]?.let { cmd ->
            if (cmd.canonicalFolderKey == canonicalFolderKey) {
                consumedTransitionsByTab[tabId] = cmd.transitionId
            }
        }
    }

    fun isTransitionConsumed(tabId: String, transitionId: Long): Boolean {
        val consumed = consumedTransitionsByTab[tabId] ?: return false
        return transitionId <= consumed
    }

    fun markTransitionConsumed(tabId: String, transitionId: Long) {
        consumedTransitionsByTab.compute(tabId) { _, prev ->
            if (prev == null || transitionId > prev) transitionId else prev
        }
    }

    fun hasPendingViewerReturn(tabId: String, canonicalFolderKey: String): Boolean =
        savedByTab[tabId]?.get(canonicalFolderKey)?.openedEntryName != null

    /**
     * Resolves return-to-exact-spot after closing `MediaViewerScreen` or any single-file viewer,
     * independent of [ExplorerBackScrollBehavior.SCROLL_TO_TOP].
     */
    fun resolveAndConsumeViewerReturn(
        tabId: String,
        canonicalFolderKey: String,
        entries: List<ExplorerNode>,
        hasParentFolderRow: Boolean,
        lastViewedEntryName: String?,
        deletedEntryFormerIndex: Int? = null
    ): Pair<Int, Int>? {
        val saved = savedByTab[tabId]?.get(canonicalFolderKey) ?: return null
        val opened = saved.openedEntryName
        if (opened == null && lastViewedEntryName == null) return null

        // Clear armed viewer-return flag once entries are available to resolve against.
        val clearedBase = saved.copy(openedEntryName = null)
        val headerCount = if (hasParentFolderRow) 1 else 0
        val totalItems = entries.size + headerCount
        if (totalItems <= 0) {
            savedByTab.computeIfAbsent(tabId) { LinkedHashMap() }[canonicalFolderKey] = clearedBase.copy(index = 0, offsetPx = 0)
            return 0 to 0
        }
        val maxLazyIndex = (totalItems - 1).coerceAtLeast(0)
        val effectiveViewed = lastViewedEntryName ?: opened
        val idxInEntries = if (effectiveViewed != null) {
            entries.indexOfFirst { it.name == effectiveViewed }
        } else -1

        val resolved = when {
            // Rule 1: Same item (or single-file viewer), or swiped item still visible -> exact (index, offsetPx).
            idxInEntries >= 0 && (effectiveViewed == opened || effectiveViewed in saved.visibleEntryNames) -> {
                val clamped = saved.index.coerceIn(0, maxLazyIndex)
                val off = if (clamped == saved.index) saved.offsetPx.coerceAtLeast(0) else 0
                clamped to off
            }
            // Rule 2: Swiped off-screen to another sibling -> jump to targetIndex + headerCount.
            idxInEntries >= 0 -> {
                (idxInEntries + headerCount).coerceIn(0, maxLazyIndex) to 0
            }
            // Rule 3: Viewed item was deleted/moved inside viewer -> clamp to surviving neighbor row.
            effectiveViewed == opened || (effectiveViewed != null && effectiveViewed in saved.visibleEntryNames) -> {
                val clamped = saved.index.coerceIn(0, maxLazyIndex)
                val off = if (clamped == saved.index) saved.offsetPx.coerceAtLeast(0) else 0
                clamped to off
            }
            deletedEntryFormerIndex != null && deletedEntryFormerIndex >= 0 && entries.isNotEmpty() -> {
                val neighborEntry = deletedEntryFormerIndex.coerceIn(0, entries.lastIndex)
                (neighborEntry + headerCount).coerceIn(0, maxLazyIndex) to 0
            }
            else -> {
                saved.index.coerceIn(0, maxLazyIndex) to 0
            }
        }
        val updated = clearedBase.copy(index = resolved.first, offsetPx = resolved.second, hasParentFolderRow = hasParentFolderRow)
        savedByTab.computeIfAbsent(tabId) { LinkedHashMap() }[canonicalFolderKey] = updated
        liveScrollByTabFolder[tabId] = canonicalFolderKey to updated
        return resolved
    }

    /** Explicitly saves a snapshot for [fromFolderKey] before navigating forward into a child. */
    fun saveSnapshotBeforeForwardNavigation(
        tabId: String,
        fromMountId: String,
        fromFolderPath: String,
        enteredChildMountId: String?,
        enteredChildPath: String?
    ): PendingFolderScrollCommand {
        val fromKey = canonicalFolderKey(fromMountId, fromFolderPath)
        val live = liveScrollByTabFolder[tabId]?.takeIf { it.first == fromKey }?.second
            ?: savedByTab[tabId]?.get(fromKey)
            ?: SavedFolderScroll(index = 0, offsetPx = 0)
        val childKey = if (enteredChildMountId != null && enteredChildPath != null) {
            canonicalNodeKey(enteredChildMountId, enteredChildPath)
        } else live.lastEnteredChildUri
        savedByTab.computeIfAbsent(tabId) { LinkedHashMap() }[fromKey] = live.copy(
            lastEnteredChildUri = childKey
        )
        val targetKey = childKey ?: fromKey
        val cmd = PendingFolderScrollCommand(
            transitionId = transitionIdGen.incrementAndGet(),
            canonicalFolderKey = targetKey,
            navKind = ExplorerScrollNavKind.FORWARD_RESET_TO_TOP,
            savedScroll = null
        )
        lastCommandByTab[tabId] = cmd
        return cmd
    }

    /** Prepares scroll restoration for Back / `..` / ancestor jump back to [targetFolderPath]. */
    fun prepareBackOrUpNavigation(
        tabId: String,
        targetMountId: String,
        targetFolderPath: String,
        leavingMountId: String? = null,
        leavingFolderPath: String? = null
    ): PendingFolderScrollCommand {
        val targetKey = canonicalFolderKey(targetMountId, targetFolderPath)
        val existingSaved = savedByTab[tabId]?.get(targetKey)
        val leavingKey = if (leavingMountId != null && leavingFolderPath != null) {
            canonicalFolderKey(leavingMountId, leavingFolderPath)
        } else existingSaved?.lastEnteredChildUri
        val updatedSaved = existingSaved?.copy(lastEnteredChildUri = existingSaved.lastEnteredChildUri ?: leavingKey)
            ?: leavingKey?.let { SavedFolderScroll(index = 0, offsetPx = 0, lastEnteredChildUri = it) }
        val cmd = PendingFolderScrollCommand(
            transitionId = transitionIdGen.incrementAndGet(),
            canonicalFolderKey = targetKey,
            navKind = ExplorerScrollNavKind.BACK_OR_UP,
            savedScroll = updatedSaved
        )
        lastCommandByTab[tabId] = cmd
        return cmd
    }

    /**
     * Resolves whether navigating from `(fromMount, fromPath)` to `(toMount, toPath)` is an
     * ancestor jump (Back/Up) or forward/sibling navigation, saving state appropriately.
     */
    fun onNavigate(
        tabId: String,
        fromMountId: String,
        fromPath: String,
        toMountId: String,
        toPath: String
    ): PendingFolderScrollCommand {
        val isSameMount = fromMountId == toMountId
        val normFrom = ExplorerPathUtils.normalizePath(fromPath)
        val normTo = ExplorerPathUtils.normalizePath(toPath)
        val isAncestorJump = isSameMount && normFrom != normTo &&
            ExplorerPathUtils.isSameOrDescendantPath(normTo, normFrom)
        return if (isAncestorJump) {
            prepareBackOrUpNavigation(
                tabId = tabId,
                targetMountId = toMountId,
                targetFolderPath = normTo,
                leavingMountId = fromMountId,
                leavingFolderPath = normFrom
            )
        } else {
            saveSnapshotBeforeForwardNavigation(
                tabId = tabId,
                fromMountId = fromMountId,
                fromFolderPath = normFrom,
                enteredChildMountId = toMountId,
                enteredChildPath = normTo
            )
        }
    }

    fun pendingCommandFor(tabId: String): PendingFolderScrollCommand? = lastCommandByTab[tabId]

    fun savedScrollFor(tabId: String, canonicalFolderKey: String): SavedFolderScroll? =
        savedByTab[tabId]?.get(canonicalFolderKey)

    fun clearTab(tabId: String) {
        savedByTab.remove(tabId)
        liveScrollByTabFolder.remove(tabId)
        lastCommandByTab.remove(tabId)
        consumedTransitionsByTab.remove(tabId)
    }

    fun clearAll() {
        savedByTab.clear()
        liveScrollByTabFolder.clear()
        lastCommandByTab.clear()
        consumedTransitionsByTab.clear()
    }

    /** Convenience helper resolving the exact `(lazyIndex, offsetPx)` for a loaded folder list. */
    fun resolveTargetScroll(
        command: PendingFolderScrollCommand?,
        entries: List<ExplorerNode>,
        hasParentRow: Boolean,
        behavior: ExplorerBackScrollBehavior
    ): Pair<Int, Int> {
        if (command == null) return 0 to 0
        if (command.navKind == ExplorerScrollNavKind.FORWARD_RESET_TO_TOP) return 0 to 0
        if (command.navKind != ExplorerScrollNavKind.VIEWER_RETURN &&
            behavior == ExplorerBackScrollBehavior.SCROLL_TO_TOP
        ) return 0 to 0
        val saved = command.savedScroll ?: return 0 to 0
        return resolveSavedPosition(saved, entries, hasParentRow)
    }

    companion object {
        const val MAX_VISIBLE_ENTRY_NAMES = 48
        private const val CHILD_ANCHOR_DRIFT_TOLERANCE = 20

        fun resolveSavedPosition(
            saved: SavedFolderScroll,
            entries: List<ExplorerNode>,
            hasParentRow: Boolean
        ): Pair<Int, Int> {
            val headerCount = if (hasParentRow) 1 else 0
            val totalItems = entries.size + headerCount
            if (totalItems <= 0) return 0 to 0
            val maxLazyIndex = (totalItems - 1).coerceAtLeast(0)

            val savedDataIdx = saved.index - headerCount
            val childIdx = saved.lastEnteredChildUri?.let { targetKey ->
                val targetName = targetKey.substringAfterLast('/')
                entries.indexOfFirst { node ->
                    if (node.name == targetKey || (targetName.isNotEmpty() && node.name == targetName)) {
                        if (node.name == targetKey) return@indexOfFirst true
                        val norm = "${node.mountId}::${ExplorerPathUtils.normalizePath(node.path)}"
                        norm == targetKey || node.uriString == targetKey
                    } else {
                        false
                    }
                }.takeIf { it >= 0 }
            }
            val anchorMatches = if (saved.anchorNodeUri != null && savedDataIdx in entries.indices) {
                val atIdx = entries[savedDataIdx]
                if (atIdx.name == saved.anchorNodeUri) {
                    true
                } else {
                    val normAtIdx = "${atIdx.mountId}::${ExplorerPathUtils.normalizePath(atIdx.path)}"
                    normAtIdx == saved.anchorNodeUri || atIdx.uriString == saved.anchorNodeUri
                }
            } else {
                false
            }

            if (anchorMatches || (saved.anchorNodeUri == null && saved.index in 0..maxLazyIndex && (childIdx == null || abs(savedDataIdx - childIdx) <= CHILD_ANCHOR_DRIFT_TOLERANCE))) {
                return saved.index.coerceIn(0, maxLazyIndex) to saved.offsetPx.coerceAtLeast(0)
            }
            if (childIdx != null) {
                return (childIdx + headerCount).coerceIn(0, maxLazyIndex) to 0
            }
            return saved.index.coerceIn(0, maxLazyIndex) to saved.offsetPx.coerceAtLeast(0)
        }
    }
}
