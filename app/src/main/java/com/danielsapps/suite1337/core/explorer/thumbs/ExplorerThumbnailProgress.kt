package com.danielsapps.suite1337.core.explorer.thumbs

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ExplorerThumbnailProgressPhase {
    IDLE,

    /** Importing pre-made `Thumbs.db` / `@eaDir` / legacy packs. */
    SEEDING_PREMADE,

    /** Decoding missing photo / RAW / video thumbnails. */
    GENERATING,

    /** Yielding while an SMB file transfer moves bytes. */
    PAUSED_FOR_TRANSFER,

    /** Recursive sweep paused by the user from Queue Tab 2 / the notification. */
    PAUSED_BY_USER,

    /** Recursive sweep parked until Wi-Fi / network returns. */
    WAITING_FOR_NETWORK
}

/**
 * Lightweight per-tab thumbnail sweep snapshot. [isCompleteFlash] marks the brief `"Thumbnails ready"`
 * state (phase [ExplorerThumbnailProgressPhase.IDLE]) shown for `1.2 s` after a pass reaches 100%.
 */
data class ExplorerThumbnailProgressState(
    val phase: ExplorerThumbnailProgressPhase = ExplorerThumbnailProgressPhase.IDLE,
    val completedCount: Int = 0,
    val totalEligibleCount: Int = 0,
    val percent: Int = 0,
    val isCompleteFlash: Boolean = false,
    /** Non-null while this snapshot mirrors a recursive subfolder sweep covering the tab's current folder. */
    val recursiveJobId: String? = null,
    val recursiveFolderIndex: Int = 0,
    val recursiveFolderTotal: Int = 0
) {
    val isRecursive: Boolean get() = recursiveJobId != null

    val isActive: Boolean get() = phase != ExplorerThumbnailProgressPhase.IDLE
    val isVisible: Boolean get() = isActive || isCompleteFlash

    companion object {
        val IDLE = ExplorerThumbnailProgressState()

        fun percentOf(completed: Int, total: Int): Int =
            if (total <= 0) 0 else ((completed.toLong() * 100L) / total.toLong()).toInt().coerceIn(0, 100)
    }
}

/** Producer-side callbacks used by the SMB scheduler and the local folder sweeper. */
interface ExplorerThumbnailProgressSink {
    /** Importing pre-made thumbnails; [alreadyCachedCount] eligible items were already in `thumbs.1337db`. */
    fun onSeeding(alreadyCachedCount: Int)

    /** Cache lookup + seeding finished; [alreadyCachedCount] eligible items need no generation. */
    fun onPlanned(alreadyCachedCount: Int)

    /** [count] more eligible items were generated, failed, or skipped (all count as processed). */
    fun onItemsProcessed(count: Int = 1)

    /** A worker started / stopped yielding to an SMB transfer (ref-counted across workers). */
    fun onTransferPause(paused: Boolean)

    /** The whole sweep finished normally. */
    fun onSweepComplete()

    fun isStopRequested(): Boolean
}

/**
 * Per-folder state machine behind [ExplorerThumbnailProgressSink]. Updates are throttled to
 * [throttleMs] (default `150 ms`) so 20,000-file sweeps add negligible UI overhead; phase changes are
 * always emitted immediately. Counts are monotonic. A folder that is fully cached
 * (`missing == 0`) never emits any non-idle state, and the seeding phase only becomes visible after
 * [throttleMs] so warm folders show zero chrome.
 */
class ExplorerThumbnailProgressTracker(
    private val totalEligible: Int,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val throttleMs: Long = PROGRESS_THROTTLE_MS,
    private val emit: (ExplorerThumbnailProgressState) -> Unit
) : ExplorerThumbnailProgressSink {
    private val openedAtMs = clockMs()
    private var completed = 0
    private var seeding = false
    private var generating = false
    private var pauseCount = 0
    private var chromeShown = false
    private var closed = false
    private var lastEmitMs = Long.MIN_VALUE

    @Volatile
    private var stopRequested = false

    @Synchronized
    override fun onSeeding(alreadyCachedCount: Int) {
        if (closed || totalEligible <= 0 || generating) return
        seeding = true
        completed = maxOf(completed, alreadyCachedCount.coerceIn(0, totalEligible))
        // Warm folders finish seeding well within the throttle window -> never show chrome for them.
        if (!chromeShown && clockMs() - openedAtMs < throttleMs) return
        emitNow()
    }

    @Synchronized
    override fun onPlanned(alreadyCachedCount: Int) {
        if (closed || totalEligible <= 0) return
        completed = maxOf(completed, alreadyCachedCount.coerceIn(0, totalEligible))
        if (completed >= totalEligible) {
            finishInternal()
            return
        }
        seeding = false
        generating = true
        emitNow()
    }

    @Synchronized
    override fun onItemsProcessed(count: Int) {
        if (closed || totalEligible <= 0 || count <= 0) return
        completed = (completed + count).coerceAtMost(totalEligible)
        if (generating && completed >= totalEligible) {
            finishInternal()
            return
        }
        if (generating && clockMs() - lastEmitMs >= throttleMs) emitNow()
    }

    @Synchronized
    override fun onTransferPause(paused: Boolean) {
        if (closed) return
        pauseCount = if (paused) pauseCount + 1 else (pauseCount - 1).coerceAtLeast(0)
        if (generating) emitNow()
    }

    @Synchronized
    override fun onSweepComplete() {
        if (closed || totalEligible <= 0) return
        completed = totalEligible
        finishInternal()
    }

    override fun isStopRequested(): Boolean = stopRequested

    /** User tapped `Stop`: ends tracking immediately and tells sweeps to wind down. */
    @Synchronized
    fun stop() {
        stopRequested = true
        reset()
    }

    /** Folder / tab change or thumbnails turned OFF: back to IDLE immediately (no completion flash). */
    @Synchronized
    fun reset() {
        if (closed) return
        closed = true
        if (chromeShown) emit(ExplorerThumbnailProgressState.IDLE)
    }

    private fun finishInternal() {
        closed = true
        if (!chromeShown) return
        emit(
            ExplorerThumbnailProgressState(
                phase = ExplorerThumbnailProgressPhase.IDLE,
                completedCount = totalEligible,
                totalEligibleCount = totalEligible,
                percent = 100,
                isCompleteFlash = true
            )
        )
    }

    private fun emitNow() {
        val phase = when {
            generating && pauseCount > 0 -> ExplorerThumbnailProgressPhase.PAUSED_FOR_TRANSFER
            generating -> ExplorerThumbnailProgressPhase.GENERATING
            seeding -> ExplorerThumbnailProgressPhase.SEEDING_PREMADE
            else -> return
        }
        chromeShown = true
        lastEmitMs = clockMs()
        emit(
            ExplorerThumbnailProgressState(
                phase = phase,
                completedCount = completed,
                totalEligibleCount = totalEligible,
                percent = ExplorerThumbnailProgressState.percentOf(completed, totalEligible)
            )
        )
    }

    companion object {
        const val PROGRESS_THROTTLE_MS = 150L
    }
}

/**
 * Per-tab registry of live [ExplorerThumbnailProgressTracker]s exposed as a `StateFlow<Map<tabId, state>>`.
 * Only the newest tracker of a tab can publish; [reset] (folder/tab change) clears immediately and a
 * completed pass lingers as `"Thumbnails ready"` for [completionHoldMs] (`1.2 s`) before returning to idle.
 */
class ExplorerThumbnailProgressHub(
    private val scope: CoroutineScope,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val throttleMs: Long = ExplorerThumbnailProgressTracker.PROGRESS_THROTTLE_MS,
    private val completionHoldMs: Long = COMPLETION_HOLD_MS
) {
    private val _states = MutableStateFlow<Map<String, ExplorerThumbnailProgressState>>(emptyMap())
    val states: StateFlow<Map<String, ExplorerThumbnailProgressState>> = _states.asStateFlow()

    private class Session(val tracker: ExplorerThumbnailProgressTracker, val onStop: () -> Unit)

    private val sessions = ConcurrentHashMap<String, Session>()

    /** Starts tracking a folder sweep for [tabId], superseding (and silently resetting) any previous one. */
    fun openSession(
        tabId: String,
        totalEligible: Int,
        onStop: () -> Unit = {}
    ): ExplorerThumbnailProgressSink {
        reset(tabId)
        lateinit var created: Session
        val tracker = ExplorerThumbnailProgressTracker(totalEligible, clockMs, throttleMs) { state ->
            publish(tabId, created, state)
        }
        created = Session(tracker, onStop)
        sessions[tabId] = created
        return tracker
    }

    fun reset(tabId: String) {
        sessions.remove(tabId)?.tracker?.reset()
        _states.update { it - tabId }
    }

    fun resetAll() {
        sessions.keys.toList().forEach(::reset)
    }

    /** `Stop` button: ends the tab's progress and cancels the remaining off-screen generation. */
    fun requestStop(tabId: String) {
        val session = sessions.remove(tabId)
        _states.update { it - tabId }
        session?.tracker?.stop()
        session?.let { runCatching { it.onStop() } }
    }

    private fun publish(tabId: String, session: Session, state: ExplorerThumbnailProgressState) {
        if (sessions[tabId] !== session) return
        _states.update { if (state.isVisible) it + (tabId to state) else it - tabId }
        if (state.isCompleteFlash) {
            scope.launch {
                delay(completionHoldMs)
                if (sessions[tabId] === session) {
                    sessions.remove(tabId, session)
                    _states.update { current ->
                        if (current[tabId]?.isCompleteFlash == true) current - tabId else current
                    }
                }
            }
        }
    }

    companion object {
        const val COMPLETION_HOLD_MS = 1_200L
    }
}
