package com.danielsapps.suite1337.core.media

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.SessionState
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Cancellable coroutine wrapper around `FFmpegKit.executeWithArgumentsAsync`.
 * Cancels the active native session ID and waits briefly for `SessionState.COMPLETED`
 * so native FFmpeg closes output files and `FFmpegKitConfig` SAF descriptors before
 * callers clean up scratch/partial files.
 */
object FfmpegCancelableRunner {

    suspend fun executeArguments(args: Array<String>): FFmpegSession =
        suspendCancellableCoroutine { continuation ->
            val session = FFmpegKit.executeWithArgumentsAsync(args) { completed ->
                if (continuation.isActive) {
                    continuation.resume(completed)
                }
            }
            continuation.invokeOnCancellation {
                runCatching { FFmpegKit.cancel(session.sessionId) }
                awaitSessionSettlementBounded(session)
            }
        }

    fun awaitSessionSettlementBounded(
        session: FFmpegSession,
        maxWaitMs: Long = DEFAULT_SETTLEMENT_WAIT_MS
    ) {
        val deadlineNs = System.nanoTime() + (maxWaitMs.coerceAtLeast(0L) * 1_000_000L)
        while (session.state != SessionState.COMPLETED && System.nanoTime() < deadlineNs) {
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
    }

    private const val DEFAULT_SETTLEMENT_WAIT_MS = 300L
    private const val POLL_INTERVAL_MS = 10L
}
