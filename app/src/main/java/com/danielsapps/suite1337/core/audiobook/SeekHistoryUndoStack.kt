package com.danielsapps.suite1337.core.audiobook

enum class SeekHistoryReason {
    MANUAL_SEEK,
    CHAPTER_JUMP,
    BOOKMARK_JUMP,
    SMART_REWIND,
    SKIP_BUTTON
}

data class SeekHistoryEntry(
    val id: Long,
    val timestampEpochMs: Long,
    val fromTrackIndex: Int,
    val fromPositionMs: Long,
    val fromGlobalMs: Long,
    val toTrackIndex: Int,
    val toPositionMs: Long,
    val toGlobalMs: Long,
    val reason: SeekHistoryReason,
    val label: String = ""
)

/**
 * Pure-JVM bounded multi-step seek-history undo ledger recording manual scrubs, chapter taps,
 * bookmark jumps, skip buttons, and Smart Rewind so an accidental scrub can be reverted in 1 tap.
 */
class SeekHistoryUndoStack(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val stack = ArrayDeque<SeekHistoryEntry>()
    private var nextId = 1L

    @Synchronized
    fun recordJump(
        fromTrackIndex: Int,
        fromPositionMs: Long,
        fromGlobalMs: Long,
        toTrackIndex: Int,
        toPositionMs: Long,
        toGlobalMs: Long,
        reason: SeekHistoryReason,
        label: String = "",
        timestampEpochMs: Long = System.currentTimeMillis()
    ): SeekHistoryEntry? {
        val sameTrack = fromTrackIndex == toTrackIndex
        if (sameTrack && kotlin.math.abs(toPositionMs - fromPositionMs) < MIN_RECORD_DELTA_MS) {
            return null
        }
        val entry = SeekHistoryEntry(
            id = nextId++,
            timestampEpochMs = timestampEpochMs,
            fromTrackIndex = fromTrackIndex.coerceAtLeast(0),
            fromPositionMs = fromPositionMs.coerceAtLeast(0L),
            fromGlobalMs = fromGlobalMs.coerceAtLeast(0L),
            toTrackIndex = toTrackIndex.coerceAtLeast(0),
            toPositionMs = toPositionMs.coerceAtLeast(0L),
            toGlobalMs = toGlobalMs.coerceAtLeast(0L),
            reason = reason,
            label = label
        )
        stack.addFirst(entry)
        while (stack.size > maxEntries) {
            stack.removeLast()
        }
        return entry
    }

    @Synchronized
    fun popUndo(): SeekHistoryEntry? = stack.removeFirstOrNull()

    @Synchronized
    fun snapshot(): List<SeekHistoryEntry> = stack.toList()

    @Synchronized
    fun size(): Int = stack.size

    @Synchronized
    fun canUndo(): Boolean = stack.isNotEmpty()

    @Synchronized
    fun clear() {
        stack.clear()
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 50
        const val MIN_RECORD_DELTA_MS = 1_000L
    }
}
