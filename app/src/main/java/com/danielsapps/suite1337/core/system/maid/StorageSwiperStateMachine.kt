package com.danielsapps.suite1337.core.system.maid

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode

enum class SwiperDecision {
    KEEP,
    STAGE_DELETE,
    SKIP
}

data class SwiperItem(
    val id: String,
    val mountId: String,
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val extension: String,
    val mimeType: String,
    val isImage: Boolean,
    val isVideo: Boolean,
    val isAudio: Boolean,
    val isRemote: Boolean,
    val rawNode: ExplorerNode? = null
)

data class SwiperHistoryEntry(
    val itemId: String,
    val previousIndex: Int,
    val decision: SwiperDecision
)

data class SwiperSessionState(
    val items: List<SwiperItem> = emptyList(),
    val currentIndex: Int = 0,
    val keptIds: Set<String> = emptySet(),
    val stagedDeleteIds: Set<String> = emptySet(),
    val skippedIds: Set<String> = emptySet(),
    val history: List<SwiperHistoryEntry> = emptyList()
) {
    val currentItem: SwiperItem?
        get() = items.getOrNull(currentIndex)

    val isComplete: Boolean
        get() = items.isNotEmpty() && currentIndex >= items.size

    val remainingCount: Int
        get() = (items.size - currentIndex).coerceAtLeast(0)

    val reviewedCount: Int
        get() = keptIds.size + stagedDeleteIds.size + skippedIds.size

    val canUndo: Boolean
        get() = history.isNotEmpty()

    val stagedDeleteItems: List<SwiperItem>
        get() = items.filter { it.id in stagedDeleteIds }

    val stagedDeleteBytes: Long
        get() = stagedDeleteItems.sumOf { it.sizeBytes.coerceAtLeast(0L) }
}

object StorageSwiperStateMachine {

    fun reset(items: List<SwiperItem>): SwiperSessionState =
        SwiperSessionState(items = items)

    fun keepCurrent(state: SwiperSessionState): SwiperSessionState =
        decideCurrent(state, SwiperDecision.KEEP)

    fun stageDeleteCurrent(state: SwiperSessionState): SwiperSessionState =
        decideCurrent(state, SwiperDecision.STAGE_DELETE)

    fun skipCurrent(state: SwiperSessionState): SwiperSessionState =
        decideCurrent(state, SwiperDecision.SKIP)

    fun decideCurrent(state: SwiperSessionState, decision: SwiperDecision): SwiperSessionState {
        val current = state.currentItem ?: return state
        val kept = state.keptIds - current.id
        val staged = state.stagedDeleteIds - current.id
        val skipped = state.skippedIds - current.id
        val nextIndex = (state.currentIndex + 1).coerceAtMost(state.items.size)
        val entry = SwiperHistoryEntry(
            itemId = current.id,
            previousIndex = state.currentIndex,
            decision = decision
        )
        return when (decision) {
            SwiperDecision.KEEP -> state.copy(
                currentIndex = nextIndex,
                keptIds = kept + current.id,
                stagedDeleteIds = staged,
                skippedIds = skipped,
                history = state.history + entry
            )
            SwiperDecision.STAGE_DELETE -> state.copy(
                currentIndex = nextIndex,
                keptIds = kept,
                stagedDeleteIds = staged + current.id,
                skippedIds = skipped,
                history = state.history + entry
            )
            SwiperDecision.SKIP -> state.copy(
                currentIndex = nextIndex,
                keptIds = kept,
                stagedDeleteIds = staged,
                skippedIds = skipped + current.id,
                history = state.history + entry
            )
        }
    }

    fun undoLast(state: SwiperSessionState): SwiperSessionState {
        val last = state.history.lastOrNull() ?: return state
        return state.copy(
            currentIndex = last.previousIndex.coerceIn(0, state.items.size),
            keptIds = state.keptIds - last.itemId,
            stagedDeleteIds = state.stagedDeleteIds - last.itemId,
            skippedIds = state.skippedIds - last.itemId,
            history = state.history.dropLast(1)
        )
    }

    fun unstageItem(state: SwiperSessionState, itemId: String): SwiperSessionState =
        state.copy(
            stagedDeleteIds = state.stagedDeleteIds - itemId,
            keptIds = state.keptIds + itemId
        )

    fun stageItem(state: SwiperSessionState, itemId: String): SwiperSessionState =
        if (state.items.any { it.id == itemId }) {
            state.copy(
                keptIds = state.keptIds - itemId,
                skippedIds = state.skippedIds - itemId,
                stagedDeleteIds = state.stagedDeleteIds + itemId
            )
        } else {
            state
        }

    fun removeDeleted(state: SwiperSessionState, deletedIds: Set<String>): SwiperSessionState {
        if (deletedIds.isEmpty()) return state
        val remaining = state.items.filterNot { it.id in deletedIds }
        val newIndex = state.currentIndex.coerceAtMost(remaining.size)
        return state.copy(
            items = remaining,
            currentIndex = newIndex,
            keptIds = state.keptIds - deletedIds,
            stagedDeleteIds = state.stagedDeleteIds - deletedIds,
            skippedIds = state.skippedIds - deletedIds,
            history = state.history.filterNot { it.itemId in deletedIds }
        )
    }
}
