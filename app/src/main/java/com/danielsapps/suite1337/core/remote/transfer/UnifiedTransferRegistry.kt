package com.danielsapps.suite1337.core.remote.transfer

import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTopologySnapshot
import com.danielsapps.suite1337.data.local.ResumableTransferEntity
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Central cross-mechanism transfer aggregator uniting File Browser, Gallery/Exports, AI Models,
 * Music, Audiobooks & Podcasts, Media Servers, Books & Docs, Folder Sync, and LAN Drop into a
 * single Room-backed ledger, live speed dashboard, delay-reason classifier, and network wake loop.
 */
class UnifiedTransferRegistry(
    val ledger: ResumableTransferLedger,
    private val networkChangeMonitor: NetworkChangeMonitor? = null,
    private val notificationController: TransferProgressNotificationController? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val ownsScope: Boolean = true,
    /** Suspends until `ServerConfigRepository` holds its first real DataStore snapshot (cold boot). */
    private val awaitServerConfigs: suspend () -> Unit = {}
) : Closeable {
    private val started = AtomicBoolean(false)
    private val liveOverlays = MutableStateFlow<Map<String, LiveProgressOverlay>>(emptyMap())
    private val mechanismHandlers = ConcurrentHashMap<TransferMechanism, TransferActionCallbacks>()
    private val itemHandlers = ConcurrentHashMap<String, TransferActionCallbacks>()

    private val _dashboardState = MutableStateFlow(TransfersQueueDashboardState())
    val dashboardState: StateFlow<TransfersQueueDashboardState> = _dashboardState.asStateFlow()

    private val _shortcutSummary = MutableStateFlow(TransfersShortcutSummary())
    val shortcutSummary: StateFlow<TransfersShortcutSummary> = _shortcutSummary.asStateFlow()

    fun start() {
        if (!started.compareAndSet(false, true)) return

        scope.launch {
            // Cold boot: wait for the saved-server snapshot so reconciliation / retries never see the
            // empty default config map (false UNREACHABLE right after launch or an APK update).
            runCatching { awaitServerConfigs() }
            runCatching { ledger.reconcileStartupCrashRecovery(clockMs()) }
            runCatching { ledger.retryColdBootUnreachableFailures(clockMs()) }
        }

        // Startup thumbnail salvage must not probe remote hosts while user transfers are active.
        com.danielsapps.suite1337.core.explorer.thumbs.LegacyAppCacheThumbnailMigrator.activeTransferProbe =
            { _shortcutSummary.value.activeCount > 0 || com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity.anyActive() }

        scope.launch {
            val activeNotifFlow = notificationController?.activeTransfersFlow
                ?: MutableStateFlow<Map<String, LiveTransferTelemetry>>(emptyMap())
            combine(
                ledger.observeAll(1000),
                liveOverlays,
                activeNotifFlow
            ) { entities, overlays, notifs ->
                buildDashboardState(entities, overlays, notifs)
            }.collect { state ->
                _dashboardState.value = state
                _shortcutSummary.value = state.summary
            }
        }

        networkChangeMonitor?.let { monitor ->
            scope.launch {
                monitor.wakeTransferQueueEvents.collect { snapshot ->
                    onNetworkTopologyChanged(snapshot)
                }
            }
        }
    }

    fun registerMechanismHandlers(
        mechanism: TransferMechanism,
        callbacks: TransferActionCallbacks
    ) {
        mechanismHandlers[mechanism] = callbacks
    }

    fun registerItemHandlers(
        transferId: String,
        callbacks: TransferActionCallbacks
    ) {
        itemHandlers[transferId] = callbacks
    }

    fun unregisterItemHandlers(transferId: String) {
        itemHandlers.remove(transferId)
    }

    fun updateLiveProgress(
        transferId: String,
        currentBytes: Long,
        totalBytes: Long = 0L,
        speedBytesPerSec: Long = 0L,
        etaSeconds: Long? = null,
        routeTierLabel: String? = null,
        attemptStartOffsetBytes: Long = 0L,
        state: ResumableTransferState? = null,
        delayReason: TransferDelayReason? = null,
        queuePosition: Int = 0,
        activeSlotsUsed: Int = 0,
        activeSlotsMax: Int = 0,
        slotPoolLabel: String? = null,
        stage: TransferStage = TransferStage.TRANSFERRING_BYTES,
        stageDetailText: String = ""
    ) {
        liveOverlays.value = liveOverlays.value + (
            transferId to LiveProgressOverlay(
                currentBytes = currentBytes.coerceAtLeast(0L),
                totalBytes = totalBytes.coerceAtLeast(0L),
                speedBytesPerSec = speedBytesPerSec.coerceAtLeast(0L),
                etaSeconds = etaSeconds,
                routeTierLabel = routeTierLabel,
                attemptStartOffsetBytes = attemptStartOffsetBytes.coerceAtLeast(0L),
                state = state,
                delayReason = delayReason,
                queuePosition = queuePosition,
                activeSlotsUsed = activeSlotsUsed,
                activeSlotsMax = activeSlotsMax,
                slotPoolLabel = slotPoolLabel,
                stage = stage,
                stageDetailText = stageDetailText
            )
            )
    }

    fun clearLiveProgress(transferId: String) {
        if (liveOverlays.value.containsKey(transferId)) {
            liveOverlays.value = liveOverlays.value - transferId
        }
    }

    suspend fun onNetworkTopologyChanged(snapshot: NetworkTopologySnapshot): Int {
        val incomplete = ledger.getIncomplete()
        var resumedCount = 0
        for (item in incomplete) {
            val reason = item.delayReasonEnum ?: continue
            if (reason == TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED &&
                LocalNetworkPermissionCoordinator.isGranted()
            ) {
                ledger.updateDelay(
                    transferId = item.transferId,
                    state = ResumableTransferState.QUEUED,
                    delayReason = null,
                    lastError = null
                )
                clearLiveProgress(item.transferId)
                resolveHandler(item)?.onResume?.let { runCatching { it(item.transferId) } }
                resumedCount++
                continue
            }
            if (reason.blocksAutoRetry) continue
            val shouldWake = when (reason) {
                TransferDelayReason.WAITING_FOR_WIFI ->
                    snapshot.isUnmetered || item.allowMeteredOverride
                TransferDelayReason.SERVER_UNREACHABLE ->
                    snapshot.hasAnyNetwork
                TransferDelayReason.TIER_2_PROXY_SIZE_CAP ->
                    snapshot.hasLanOrVpn
                TransferDelayReason.CONNECTION_LOST_RETRYING ->
                    snapshot.hasAnyNetwork && (item.nextRetryAtMs <= 0L || item.nextRetryAtMs <= clockMs())
                else -> false
            }
            if (!shouldWake) continue
            ledger.updateDelay(
                transferId = item.transferId,
                state = ResumableTransferState.QUEUED,
                delayReason = null,
                routeTierLabel = if (snapshot.hasLanOrVpn) "Tier 1 LAN" else item.routeTierLabel
            )
            clearLiveProgress(item.transferId)
            val handler = resolveHandler(item)?.onResume
            if (handler != null) {
                runCatching { handler(item.transferId) }
            }
            resumedCount++
        }
        return resumedCount
    }

    suspend fun onLocalNetworkPermissionGranted(): Int {
        val incomplete = ledger.getIncomplete()
        var resumed = 0
        for (item in incomplete) {
            if (item.delayReasonEnum != TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED) continue
            ledger.updateDelay(
                transferId = item.transferId,
                state = ResumableTransferState.QUEUED,
                delayReason = null,
                lastError = null
            )
            clearLiveProgress(item.transferId)
            resolveHandler(item)?.onResume?.let { runCatching { it(item.transferId) } }
            resumed++
        }
        return resumed
    }

    suspend fun onServerCredentialsSaved(serverId: String): Int {
        val cleanId = serverId.trim()
        if (cleanId.isEmpty()) return 0
        val incomplete = ledger.getIncomplete()
        var resumed = 0
        for (item in incomplete) {
            if (item.delayReasonEnum != TransferDelayReason.AUTH_OR_LOCKOUT_GUARD) continue
            if (!item.serverId.equals(cleanId, ignoreCase = true)) continue
            ledger.updateDelay(
                transferId = item.transferId,
                state = ResumableTransferState.QUEUED,
                delayReason = null,
                lastError = null
            )
            resolveHandler(item)?.onResume?.let { runCatching { it(item.transferId) } }
            resumed++
        }
        return resumed
    }

    suspend fun pauseTransfer(transferId: String) {
        val item = ledger.getById(transferId) ?: return
        resolveHandler(item)?.onPause?.let { runCatching { it(transferId) } }
        ledger.flushCheckpointOnStopOrDisconnect(
            transferId = transferId,
            confirmedBytes = maxOf(item.confirmedBytes, liveOverlays.value[transferId]?.currentBytes ?: 0L),
            totalBytes = item.totalBytes,
            newState = ResumableTransferState.PAUSED_USER,
            delayReason = TransferDelayReason.PAUSED_BY_USER
        )
        clearLiveProgress(transferId)
    }

    suspend fun resumeTransfer(transferId: String) {
        val item = ledger.getById(transferId) ?: return
        ledger.updateDelay(
            transferId = transferId,
            state = ResumableTransferState.QUEUED,
            delayReason = null,
            lastError = null
        )
        resolveHandler(item)?.onResume?.let { runCatching { it(transferId) } }
    }

    suspend fun allowMobileDataForTransfer(transferId: String) {
        val item = ledger.getById(transferId) ?: return
        ledger.setAllowMeteredOverride(transferId, true)
        ledger.updateDelay(
            transferId = transferId,
            state = ResumableTransferState.QUEUED,
            delayReason = null,
            lastError = null
        )
        resolveHandler(item)?.onAllowMetered?.let { runCatching { it(transferId) } }
            ?: resolveHandler(item)?.onResume?.let { runCatching { it(transferId) } }
    }

    suspend fun cancelAndDeletePartial(transferId: String): Boolean {
        val item = ledger.getById(transferId)
        if (item != null) {
            resolveHandler(item)?.onCancelAndDelete?.let { runCatching { it(transferId) } }
        }
        clearLiveProgress(transferId)
        notificationController?.cancelSessionsForBatchOrTransfer(transferId = transferId, batchId = item?.batchId)
        unregisterItemHandlers(transferId)
        return ledger.cancelAndDeletePartial(transferId)
    }

    suspend fun resumeAll(): Int {
        var count = 0
        for (item in ledger.getIncomplete()) {
            if (item.delayReasonEnum == TransferDelayReason.AUTH_OR_LOCKOUT_GUARD) continue
            if (item.delayReasonEnum == TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED &&
                !LocalNetworkPermissionCoordinator.isGranted()
            ) continue
            if (item.stateEnum == ResumableTransferState.ACTIVE) continue
            resumeTransfer(item.transferId)
            count++
        }
        return count
    }

    suspend fun pauseAll(): Int {
        var count = 0
        for (item in ledger.getIncomplete()) {
            if (item.stateEnum == ResumableTransferState.PAUSED_USER) continue
            pauseTransfer(item.transferId)
            count++
        }
        return count
    }

    suspend fun allowMobileDataForQueued(): Int {
        var count = 0
        for (item in ledger.getIncomplete()) {
            if (item.delayReasonEnum == TransferDelayReason.WAITING_FOR_WIFI) {
                allowMobileDataForTransfer(item.transferId)
                count++
            }
        }
        return count
    }

    suspend fun clearCompleted(): Int = ledger.clearCompleted()

    suspend fun cleanAbandonedPartials(): Int = ledger.cleanAbandonedPartials(nowMs = clockMs())

    private fun resolveHandler(item: ResumableTransferEntity): TransferActionCallbacks? =
        itemHandlers[item.transferId] ?: mechanismHandlers[item.mechanismEnum]

    private fun buildDashboardState(
        entities: List<ResumableTransferEntity>,
        overlays: Map<String, LiveProgressOverlay>,
        notifs: Map<String, LiveTransferTelemetry>
    ): TransfersQueueDashboardState {
        var activeCount = 0
        var partialDelayedCount = 0
        var queuedCount = 0
        var aggDownloadBps = 0L
        var aggUploadBps = 0L
        var totalTransferred = 0L
        var totalExpected = 0L

        val items = entities.map { e ->
            val ov = overlays[e.transferId]
            val nf = notifs[e.transferId]
                ?: e.batchId.takeIf { it.isNotBlank() }?.let { notifs["explorer:$it"] ?: notifs[it] }
            val state = ov?.state ?: e.stateEnum
            val confirmed = maxOf(e.confirmedBytes, ov?.currentBytes ?: 0L, nf?.bytesTransferred ?: 0L)
            val total = maxOf(e.totalBytes, ov?.totalBytes ?: 0L, nf?.totalBytes ?: 0L)
            val speed = ov?.speedBytesPerSec?.takeIf { it > 0L } ?: nf?.speedBytesPerSec ?: 0L
            val eta = ov?.etaSeconds ?: nf?.etaSeconds
            val delayReason = if (state == ResumableTransferState.ACTIVE) null else (ov?.delayReason ?: e.delayReasonEnum)
            val direction = e.directionEnum

            if (state.isIncomplete) {
                totalTransferred += confirmed
                if (total > 0L) totalExpected += maxOf(total, confirmed)
            }
            when (state) {
                ResumableTransferState.ACTIVE -> {
                    activeCount++
                    if (direction == TransferRecordDirection.DOWNLOAD) aggDownloadBps += speed
                    else aggUploadBps += speed
                }
                ResumableTransferState.DELAYED, ResumableTransferState.PAUSED_USER -> partialDelayedCount++
                ResumableTransferState.QUEUED -> queuedCount++
                ResumableTransferState.COMPLETED, ResumableTransferState.FAILED -> Unit
            }

            UnifiedTransferItem(
                transferId = e.transferId,
                batchId = e.batchId,
                direction = direction,
                mechanism = e.mechanismEnum,
                protocolLabel = e.protocolLabel,
                serverId = e.serverId,
                title = e.title,
                sourceUri = e.sourceUri,
                destParentUri = e.destParentUri,
                destDisplayName = e.destDisplayName,
                partUriOrToken = e.partUriOrToken,
                confirmedBytes = confirmed,
                totalBytes = total,
                state = state,
                delayReason = delayReason,
                queuePosition = ov?.queuePosition?.takeIf { it > 0 } ?: e.queuePosition,
                activeSlotsUsed = ov?.activeSlotsUsed?.takeIf { it > 0 } ?: e.activeSlotsUsed,
                activeSlotsMax = ov?.activeSlotsMax?.takeIf { it > 0 } ?: e.activeSlotsMax,
                slotPoolLabel = ov?.slotPoolLabel ?: e.slotPoolLabel,
                requiredBytes = e.requiredBytes,
                availableBytes = e.availableBytes,
                nextRetryAtMs = e.nextRetryAtMs,
                attemptCount = e.attemptCount,
                lastError = e.lastError,
                routeTierLabel = ov?.routeTierLabel ?: e.routeTierLabel,
                allowMeteredOverride = e.allowMeteredOverride,
                speedBytesPerSec = speed,
                etaSeconds = eta,
                isPartialSavedOnDisk = state.isPartialOrDelayed && confirmed > 0L && !e.partUriOrToken.isNullOrBlank(),
                updatedAtMs = e.updatedAtMs,
                stage = ov?.stage ?: nf?.stage ?: when (state) {
                    ResumableTransferState.COMPLETED -> TransferStage.COMPLETED
                    ResumableTransferState.FAILED -> TransferStage.FAILED
                    ResumableTransferState.QUEUED -> TransferStage.PREPARING
                    else -> TransferStage.TRANSFERRING_BYTES
                },
                stageDetailText = ov?.stageDetailText?.takeIf { it.isNotBlank() } ?: nf?.stageDetailText.orEmpty()
            )
        }

        val overallFraction = if (totalExpected <= 0L) 0f else (totalTransferred.toDouble() / totalExpected.toDouble()).toFloat().coerceIn(0f, 1f)
        val overallPercent = if (totalExpected <= 0L) 0.0 else ((totalTransferred.toDouble() * 100.0) / totalExpected.toDouble()).coerceIn(0.0, 100.0)
        return TransfersQueueDashboardState(
            items = items,
            summary = TransfersShortcutSummary(
                activeCount = activeCount,
                partialDelayedCount = partialDelayedCount,
                queuedCount = queuedCount,
                aggregateDownloadBps = aggDownloadBps,
                aggregateUploadBps = aggUploadBps
            ),
            totalTransferredBytes = totalTransferred,
            totalExpectedBytes = totalExpected,
            overallProgressFraction = overallFraction,
            overallPercentTenths = overallPercent
        )
    }

    override fun close() {
        if (ownsScope) {
            scope.cancel()
        }
    }

    fun hasActiveTransferForServer(serverId: String): Boolean {
        val clean = serverId.trim()
        if (clean.isEmpty()) return false
        val matchSmbAlias = clean.equals("smb_primary", ignoreCase = true) || clean.equals("smb", ignoreCase = true)
        return _dashboardState.value.items.any { item ->
            item.state == ResumableTransferState.ACTIVE && (
                item.serverId.equals(clean, ignoreCase = true) ||
                    (matchSmbAlias && (item.serverId.equals("smb", ignoreCase = true) || item.serverId.equals("smb_primary", ignoreCase = true)))
                )
        }
    }

    companion object {
        fun classifyDelayReason(
            direction: TransferRecordDirection,
            totalBytes: Long,
            allowMobileData: Boolean,
            allowMeteredOverride: Boolean,
            topology: NetworkTopologySnapshot,
            userPaused: Boolean = false,
            localNetworkPermissionMissing: Boolean = false,
            authOrLockoutError: Boolean = false,
            requiredBytes: Long = 0L,
            availableLocalBytes: Long = Long.MAX_VALUE,
            remoteQuotaExceeded: Boolean = false,
            rateLimited: Boolean = false,
            osBackgroundLimit: Boolean = false,
            serverUnreachable: Boolean = false,
            activeSlotsUsed: Int = 0,
            activeSlotsMax: Int = 0,
            queuePosition: Int = 0,
            transientSocketDrop: Boolean = false
        ): TransferDelayReason? {
            if (userPaused) return TransferDelayReason.PAUSED_BY_USER
            if (localNetworkPermissionMissing) return TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED
            if (authOrLockoutError) return TransferDelayReason.AUTH_OR_LOCKOUT_GUARD
            if (remoteQuotaExceeded) return TransferDelayReason.REMOTE_QUOTA_EXCEEDED
            if (requiredBytes > 0L && availableLocalBytes in 0 until requiredBytes) {
                return TransferDelayReason.LOW_LOCAL_STORAGE
            }
            if (rateLimited) return TransferDelayReason.SERVER_RATE_LIMITED
            if (osBackgroundLimit) return TransferDelayReason.OS_BACKGROUND_LIMIT
            if (!topology.hasAnyNetwork || serverUnreachable) return TransferDelayReason.SERVER_UNREACHABLE
            if (direction == TransferRecordDirection.UPLOAD &&
                !topology.hasLanOrVpn &&
                totalBytes > TransferRetryBackoff.TIER_2_PROXY_UPLOAD_CAP_BYTES
            ) {
                return TransferDelayReason.TIER_2_PROXY_SIZE_CAP
            }
            if (!allowMobileData && !allowMeteredOverride && !topology.isUnmetered) {
                return TransferDelayReason.WAITING_FOR_WIFI
            }
            if (transientSocketDrop) return TransferDelayReason.CONNECTION_LOST_RETRYING
            if (activeSlotsMax > 0 && activeSlotsUsed >= activeSlotsMax && queuePosition > 0) {
                return TransferDelayReason.QUEUED_BEHIND_ACTIVE_SLOTS
            }
            return null
        }

        fun isLocalNetworkPermissionError(error: Throwable?): Boolean =
            LocalNetworkPermissionCoordinator.isLocalNetworkPermissionError(error)

        fun isAuthRejectionError(error: Throwable?): Boolean {
            if (error == null) return false
            if (error is RemoteAuthRejectedException) return true
            val msg = error.message.orEmpty().lowercase()
            return msg.contains("401") ||
                msg.contains("403") ||
                msg.contains("error 40") ||
                msg.contains("error 44") ||
                msg.contains("logon failure") ||
                msg.contains("access denied") ||
                msg.contains("wrong username") ||
                msg.contains("auth") && msg.contains("reject")
        }
    }
}
