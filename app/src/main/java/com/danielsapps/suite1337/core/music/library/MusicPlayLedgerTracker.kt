package com.danielsapps.suite1337.core.music.library

/**
 * Deterministic play/skip ledger tracker for music playback:
 * - Fires **play** once per track listen session when accumulated playback time reaches
 *   `>= 50%` of duration OR `>= 4 minutes` (240,000 ms), whichever is smaller.
 * - Fires **skip** once per track listen session on a manual skip when neither play was already
 *   recorded nor listen time/position reached `15,000 ms`.
 */
class MusicPlayLedgerTracker {

    private var activeTrackUri: String? = null
    private var activeDurationMs: Long = 0L
    private var accumulatedPlayedMs: Long = 0L
    private var lastReportedPositionMs: Long = 0L
    private var playRecorded: Boolean = false
    private var skipRecorded: Boolean = false

    fun onTrackStarted(
        trackUri: String,
        durationMs: Long,
        initialPositionMs: Long = 0L
    ) {
        activeTrackUri = trackUri
        activeDurationMs = durationMs.coerceAtLeast(0L)
        accumulatedPlayedMs = 0L
        lastReportedPositionMs = initialPositionMs.coerceAtLeast(0L)
        playRecorded = false
        skipRecorded = false
    }

    /**
     * Updates accumulated foreground/active playback progress. Returns `true` exactly once when
     * the track crosses the play-count threshold (`min(duration / 2, 4 min)`).
     */
    fun onPlaybackTick(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean
    ): Boolean {
        val uri = activeTrackUri ?: return false
        if (uri.isEmpty()) return false
        if (durationMs > 0L) {
            activeDurationMs = durationMs
        }
        val clampedPos = positionMs.coerceAtLeast(0L)
        if (isPlaying) {
            val delta = clampedPos - lastReportedPositionMs
            // Count only forward continuous playback deltas (ignore large seeks or backward scrubs).
            if (delta in 1L..MAX_CONTINUOUS_TICK_DELTA_MS) {
                accumulatedPlayedMs += delta
            }
        }
        lastReportedPositionMs = clampedPos

        if (!playRecorded && shouldRecordPlay(activeDurationMs, accumulatedPlayedMs)) {
            playRecorded = true
            return true
        }
        return false
    }

    /**
     * Handles natural end-of-track completion. Returns `true` if the play count has not yet been
     * incremented and the listener heard at least half the track (or at least 4 minutes).
     */
    fun onTrackCompletedNaturally(durationMs: Long = activeDurationMs): Boolean {
        if (activeTrackUri.isNullOrEmpty() || playRecorded) return false
        val effectiveDuration = if (durationMs > 0L) durationMs else activeDurationMs
        if (effectiveDuration > 0L && accumulatedPlayedMs >= effectiveDuration / 2L) {
            playRecorded = true
            return true
        }
        if (accumulatedPlayedMs >= FOUR_MINUTES_MS) {
            playRecorded = true
            return true
        }
        return false
    }

    /**
     * Handles an explicit user skip (Next / Previous changing track). Returns `true` once if the
     * listener spent `< 15s` on the track and a play has not already been recorded.
     */
    fun onManualSkip(currentPositionMs: Long = lastReportedPositionMs): Boolean {
        if (activeTrackUri.isNullOrEmpty() || playRecorded || skipRecorded) return false
        val heardMs = maxOf(accumulatedPlayedMs, currentPositionMs.coerceAtLeast(0L))
        if (heardMs < SKIP_THRESHOLD_MS) {
            skipRecorded = true
            return true
        }
        return false
    }

    fun currentTrackUri(): String? = activeTrackUri

    fun currentAccumulatedPlayedMs(): Long = accumulatedPlayedMs

    fun reset() {
        activeTrackUri = null
        activeDurationMs = 0L
        accumulatedPlayedMs = 0L
        lastReportedPositionMs = 0L
        playRecorded = false
        skipRecorded = false
    }

    companion object {
        const val FOUR_MINUTES_MS = 240_000L
        const val SKIP_THRESHOLD_MS = 15_000L
        const val MAX_CONTINUOUS_TICK_DELTA_MS = 5_000L

        fun playThresholdMs(durationMs: Long): Long {
            return if (durationMs > 0L) {
                minOf(durationMs / 2L, FOUR_MINUTES_MS).coerceAtLeast(1_000L)
            } else {
                FOUR_MINUTES_MS
            }
        }

        fun shouldRecordPlay(durationMs: Long, accumulatedPlayedMs: Long): Boolean {
            return accumulatedPlayedMs >= playThresholdMs(durationMs)
        }
    }
}

sealed interface MusicLedgerEvent {
    data class NowPlayingStarted(
        val trackUri: String,
        val timestampMs: Long,
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val durationMs: Long = 0L,
        val extension: String = "",
        val isAudiobookOrPodcast: Boolean = false,
        val isHidden: Boolean = false
    ) : MusicLedgerEvent

    data class Played(
        val trackUri: String,
        val timestampMs: Long,
        val listenedMs: Long = 0L,
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val genre: String = "",
        val durationMs: Long = 0L,
        val extension: String = "",
        val isAudiobookOrPodcast: Boolean = false,
        val isHidden: Boolean = false
    ) : MusicLedgerEvent

    data class Skipped(
        val trackUri: String,
        val timestampMs: Long = System.currentTimeMillis(),
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val genre: String = "",
        val durationMs: Long = 0L,
        val extension: String = "",
        val isAudiobookOrPodcast: Boolean = false,
        val isHidden: Boolean = false
    ) : MusicLedgerEvent
}
