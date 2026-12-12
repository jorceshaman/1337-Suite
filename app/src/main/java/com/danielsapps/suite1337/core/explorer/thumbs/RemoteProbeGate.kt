package com.danielsapps.suite1337.core.explorer.thumbs

import kotlinx.coroutines.delay

/**
 * Gate in front of every remote (SMB/SFTP/WebDAV) probe issued by the startup thumbnail salvage:
 * waits until [startDelayMs] have elapsed since cold start and then keeps suspending while any user
 * transfer is active, so the migrator never competes with transfers for SMB credits / sockets.
 */
internal class RemoteProbeGate(
    private val startDelayMs: Long = LegacyAppCacheThumbnailMigrator.REMOTE_PROBE_START_DELAY_MS,
    private val elapsedSinceColdStartMs: () -> Long,
    private val hasActiveTransfers: () -> Boolean,
    private val delayMs: suspend (Long) -> Unit = { delay(it) },
    private val recheckMs: Long = LegacyAppCacheThumbnailMigrator.ACTIVE_TRANSFER_RECHECK_MS
) {
    suspend fun await() {
        val remainingDelay = startDelayMs - elapsedSinceColdStartMs()
        if (remainingDelay > 0L) delayMs(remainingDelay)
        while (runCatching { hasActiveTransfers() }.getOrDefault(false)) {
            delayMs(recheckMs)
        }
    }
}
