package com.danielsapps.suite1337.core.remote.transfer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.FgsQuotaType
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Pure-JVM sink mirror for `(tag = null, notificationId)` notification calls. */
interface TransferNotificationSink {
    fun notifyProgress(tag: String?, notificationId: Int, sessionId: String, snapshot: LiveTransferTelemetry, notification: Notification?)
    fun notifySummary(tag: String?, notificationId: Int, sessionId: String, title: String, body: String, isError: Boolean, notification: Notification?)
    fun cancel(tag: String?, notificationId: Int)
}

data class ActiveForegroundPayload(
    val notificationId: Int,
    val notification: Notification,
    val hasActiveSession: Boolean
)

enum class TransferOperationKind { COPY, MOVE, UPLOAD, DOWNLOAD }

data class LiveTransferTelemetry(
    val sessionId: String, val kind: TransferOperationKind, val currentFileName: String,
    val currentItemIndex: Int, val totalItems: Int, val bytesTransferred: Long, val totalBytes: Long,
    val progressPermille: Int, val progressPercent: Int, val speedBytesPerSec: Long,
    val formattedSpeed: String, val etaSeconds: Long?, val formattedEta: String,
    val updatedAtElapsedMs: Long, val isIndeterminate: Boolean,
    val attemptStartOffsetBytes: Long = 0L, val mechanismBadge: String = "", val delayReasonLabel: String? = null,
    val stage: TransferStage = TransferStage.TRANSFERRING_BYTES, val stageDetailText: String = ""
)

/**
 * Pure-JVM exponentially smoothed (`EMA`) transfer speed, percentage, permille (`0..1000`),
 * ETA estimator, and `500 ms` emission throttle shared by system notifications and UI banners.
 */
class TransferTelemetryTracker(
    val sessionId: String, val kind: TransferOperationKind, initialFileName: String,
    var totalItems: Int, var totalBytes: Long, private val context: Context? = null,
    private val elapsedClockMs: () -> Long = defaultElapsedClockMs,
    private val throttleIntervalMs: Long = DEFAULT_THROTTLE_MS,
    private val emaAlpha: Double = DEFAULT_EMA_ALPHA,
    initialAttemptStartOffsetBytes: Long = 0L, val mechanismBadge: String = ""
) {
    private val lock = Any()
    private var currentFileName: String = initialFileName
    private var currentItemIndex: Int = 1
    private var attemptStartOffsetBytes: Long = initialAttemptStartOffsetBytes.coerceAtLeast(0L)
    private var bytesTransferred: Long = this.attemptStartOffsetBytes
    private var lastSampleElapsedMs: Long = elapsedClockMs()
    private var lastSampleBytes: Long = this.attemptStartOffsetBytes
    private var emaBytesPerSec: Double = 0.0
    private var lastEmittedAtMs: Long = 0L
    private var hasEmitted: Boolean = false
    private var lastSnapshot: LiveTransferTelemetry? = null
    private var delayReasonLabel: String? = null
    private var currentStage: TransferStage = TransferStage.PREPARING
    private var currentStageDetailText: String = ""
    fun latestSnapshot(): LiveTransferTelemetry? = synchronized(lock) { lastSnapshot }
    fun setDelayReasonLabel(label: String?) = synchronized(lock) { delayReasonLabel = label }
    fun setStage(stage: TransferStage, detailText: String = "") = synchronized(lock) { currentStage = stage; currentStageDetailText = detailText }

    fun resetAttemptStartOffset(newOffsetBytes: Long) = synchronized(lock) {
        val safe = newOffsetBytes.coerceAtLeast(0L)
        attemptStartOffsetBytes = safe; bytesTransferred = safe; lastSampleBytes = safe
        lastSampleElapsedMs = elapsedClockMs(); emaBytesPerSec = 0.0
    }

    fun onUpdate(
        bytesTransferred: Long, totalBytes: Long = this.totalBytes,
        currentFileName: String = this.currentFileName, currentItemIndex: Int = this.currentItemIndex,
        totalItems: Int = this.totalItems, isFileBoundary: Boolean = false, forceFlush: Boolean = false
    ): LiveTransferTelemetry? = synchronized(lock) {
        val nowMs = elapsedClockMs()
        val safeTotalBytes = totalBytes.coerceAtLeast(0L)
        val safeBytes = if (safeTotalBytes > 0L) bytesTransferred.coerceIn(0L, safeTotalBytes) else bytesTransferred.coerceAtLeast(0L)
        val safeTotalItems = totalItems.coerceAtLeast(1)
        val safeItemIndex = currentItemIndex.coerceIn(1, safeTotalItems)

        val dtMs = nowMs - lastSampleElapsedMs
        val deltaBytes = safeBytes - lastSampleBytes
        if (dtMs > 0L && deltaBytes >= 0L) {
            if (deltaBytes > 0L) {
                val instantRate = (deltaBytes.toDouble() * 1000.0) / dtMs.toDouble()
                emaBytesPerSec = if (emaBytesPerSec <= 0.0) instantRate else (emaAlpha * instantRate) + ((1.0 - emaAlpha) * emaBytesPerSec)
                lastSampleElapsedMs = nowMs; lastSampleBytes = safeBytes
            }
        } else if (safeBytes < lastSampleBytes) {
            attemptStartOffsetBytes = safeBytes; lastSampleElapsedMs = nowMs; lastSampleBytes = safeBytes; emaBytesPerSec = 0.0
        }

        this.bytesTransferred = safeBytes; this.totalBytes = safeTotalBytes
        this.currentFileName = currentFileName; this.currentItemIndex = safeItemIndex; this.totalItems = safeTotalItems

        val isComplete = safeTotalBytes > 0L && safeBytes >= safeTotalBytes
        val shouldEmit = !hasEmitted || forceFlush || isFileBoundary || isComplete || (nowMs - lastEmittedAtMs >= throttleIntervalMs)
        if (!shouldEmit) return@synchronized null

        val (permille, percent, isIndeterminate) = when {
            safeTotalBytes > 0L -> Triple(
                ((safeBytes.toDouble() / safeTotalBytes.toDouble()) * 1000.0).toInt().coerceIn(0, 1000),
                ((safeBytes.toDouble() / safeTotalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 100),
                false
            )
            safeTotalItems > 1 -> {
                val done = (safeItemIndex - 1).coerceAtLeast(0)
                Triple(
                    ((done.toDouble() / safeTotalItems.toDouble()) * 1000.0).toInt().coerceIn(0, 1000),
                    ((done.toDouble() / safeTotalItems.toDouble()) * 100.0).toInt().coerceIn(0, 100),
                    false
                )
            }
            else -> Triple(0, 0, true)
        }
        val speedBps = emaBytesPerSec.coerceAtLeast(0.0).roundToLong()
        val etaSeconds: Long? = when {
            safeTotalBytes > 0L && safeBytes >= safeTotalBytes -> 0L
            safeTotalBytes > safeBytes && emaBytesPerSec >= 1.0 -> ceil((safeTotalBytes - safeBytes).toDouble() / emaBytesPerSec).toLong().coerceAtLeast(1L)
            else -> null
        }
        val snapshot = LiveTransferTelemetry(
            sessionId, kind, currentFileName, safeItemIndex, safeTotalItems, safeBytes, safeTotalBytes,
            permille, percent, speedBps, formatSpeed(speedBps, context), etaSeconds, formatEta(etaSeconds, context),
            nowMs, isIndeterminate, attemptStartOffsetBytes, mechanismBadge, delayReasonLabel,
            currentStage, currentStageDetailText
        )
        hasEmitted = true; lastEmittedAtMs = nowMs; lastSnapshot = snapshot
        snapshot
    }

    companion object {
        const val DEFAULT_THROTTLE_MS = 500L
        const val DEFAULT_EMA_ALPHA = 0.35
        val defaultElapsedClockMs: () -> Long = {
            val rt = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
            if (rt > 0L) rt else (System.nanoTime() / 1_000_000L)
        }

        fun formatSpeed(bytesPerSec: Long, context: Context? = null): String {
            val safe = bytesPerSec.coerceAtLeast(0L)
            return when {
                safe >= 1024L * 1024L -> {
                    val value = String.format(Locale.US, "%.1f", safe.toDouble() / (1024.0 * 1024.0))
                    context?.getString(R.string.xfer_notif_speed_mb, value) ?: "$value MB/s"
                }
                safe >= 1024L -> {
                    val value = String.format(Locale.US, "%.0f", safe.toDouble() / 1024.0)
                    context?.getString(R.string.xfer_notif_speed_kb, value) ?: "$value KB/s"
                }
                else -> context?.getString(R.string.xfer_notif_speed_b, safe) ?: "$safe B/s"
            }
        }

        fun formatEta(etaSeconds: Long?, context: Context? = null): String {
            if (etaSeconds == null || etaSeconds <= 0L) return ""
            return when {
                etaSeconds < 60L -> context?.getString(R.string.xfer_notif_eta_seconds, etaSeconds) ?: "~${etaSeconds}s left"
                etaSeconds < 3_600L -> {
                    val mins = etaSeconds / 60L; val secs = etaSeconds % 60L
                    context?.getString(R.string.xfer_notif_eta_minutes, mins, secs) ?: "~${mins}m ${secs}s left"
                }
                else -> {
                    val hrs = etaSeconds / 3_600L; val mins = (etaSeconds % 3_600L) / 60L
                    context?.getString(R.string.xfer_notif_eta_hours, hrs, mins) ?: "~${hrs}h ${mins}m left"
                }
            }
        }
    }
}

/**
 * Shared notification + live-telemetry coordinator for **all** streaming and multi-file transfers:
 * `ExplorerTransferQueueManager` Copy/Cut->Paste, `FileTransferManager` Gallery Move/Copy, and
 * `RemoteTransferQueue` uploads/downloads.
 */
class TransferProgressNotificationController(
    private val context: Context? = null,
    private val fgsQuotaTracker: ForegroundServiceQuotaTracker? = null,
    private val elapsedClockMs: () -> Long = TransferTelemetryTracker.defaultElapsedClockMs,
    private val throttleIntervalMs: Long = TransferTelemetryTracker.DEFAULT_THROTTLE_MS,
    private val fgsPromotionDelayMs: Long = DEFAULT_FGS_PROMOTION_DELAY_MS,
    private val notificationSink: TransferNotificationSink? = null
) {
    private class ActiveTransferSession(
        @Volatile var sessionId: String,
        val notificationId: Int,
        val tracker: TransferTelemetryTracker,
        @Volatile var onCancel: () -> Unit,
        val normBatchId: String?,
        val normSource: String?,
        val normDest: String?,
        val tempCleanups: ConcurrentHashMap<String, () -> Unit> = ConcurrentHashMap(),
        val cancelListeners: ConcurrentHashMap<String, () -> Unit> = ConcurrentHashMap(),
        val fgsPromoted: AtomicBoolean = AtomicBoolean(false),
        val workManagerForegroundOwned: AtomicBoolean = AtomicBoolean(false),
        val timeoutTriggered: AtomicBoolean = AtomicBoolean(false),
        val closed: AtomicBoolean = AtomicBoolean(false),
        @Volatile var promotionJob: Job? = null
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionLock = Any()
    private val notifIdGen = AtomicInteger(BASE_NOTIFICATION_ID)
    private val sessions = ConcurrentHashMap<String, ActiveTransferSession>()
    private val sessionAliases = ConcurrentHashMap<String, String>()
    private val reservedNotificationIds = ConcurrentHashMap<String, Int>()
    private val wmOwnedSessionIds = ConcurrentHashMap.newKeySet<String>()
    private val promptedPermissionOnce = AtomicBoolean(false)

    private val _activeTransfersFlow = MutableStateFlow<Map<String, LiveTransferTelemetry>>(emptyMap())
    val activeTransfersFlow: StateFlow<Map<String, LiveTransferTelemetry>> = _activeTransfersFlow.asStateFlow()

    private val _permissionPromptEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val permissionPromptEvents: SharedFlow<Unit> = _permissionPromptEvents.asSharedFlow()

    @Volatile private var fgsServiceRunning = false
    @Volatile private var currentForegroundNotifId: Int? = null

    fun markWorkManagerForegroundOwned(sessionId: String) {
        val canonical = resolveCanonicalId(sessionId)
        wmOwnedSessionIds.add(canonical)
        sessions[canonical]?.workManagerForegroundOwned?.set(true)
    }

    fun isWorkManagerForegroundOwned(sessionId: String): Boolean {
        val canonical = resolveCanonicalId(sessionId)
        return wmOwnedSessionIds.contains(canonical) || sessions[canonical]?.workManagerForegroundOwned?.get() == true
    }

    fun updateStage(sessionId: String, stage: TransferStage, stageDetailText: String = "") {
        val canonical = resolveCanonicalId(sessionId); val session = sessions[canonical] ?: return
        session.tracker.setStage(stage, stageDetailText); val prev = session.tracker.latestSnapshot() ?: return
        val indet = prev.isIndeterminate || stage in setOf(TransferStage.PREPARING, TransferStage.CONNECTING_SHARE, TransferStage.CHECKING_SERVER_FAST_PATH, TransferStage.SCANNING_SUBFOLDERS, TransferStage.FINALIZING_REFRESH)
        _activeTransfersFlow.update { it + (canonical to prev.copy(stage = stage, stageDetailText = stageDetailText, isIndeterminate = indet)) }
    }

    fun prepareForegroundSession(
        sessionId: String,
        kind: TransferOperationKind = TransferOperationKind.DOWNLOAD,
        initialFileName: String = "",
        totalItems: Int = 1,
        totalBytes: Long = 0L,
        batchId: String? = null,
        sourceUri: String? = null,
        destTarget: String? = null,
        markWorkManagerOwned: Boolean = false
    ): Int {
        if (markWorkManagerOwned) markWorkManagerForegroundOwned(sessionId)
        val canonical = resolveCanonicalId(sessionId)
        val existing = sessions[canonical]
        if (existing != null && !existing.closed.get()) {
            if (markWorkManagerOwned) existing.workManagerForegroundOwned.set(true)
            return existing.notificationId
        }
        startSession(
            sessionId = sessionId,
            kind = kind,
            initialFileName = initialFileName,
            totalItems = totalItems,
            totalBytes = totalBytes,
            batchId = batchId,
            sourceUri = sourceUri,
            destTarget = destTarget,
            allowStandaloneFgsPromotion = !markWorkManagerOwned
        )
        return sessions[resolveCanonicalId(sessionId)]?.notificationId
            ?: reservedNotificationIds.computeIfAbsent(canonical) { notifIdGen.incrementAndGet() }
    }

    fun createForegroundInfoForSession(
        ctx: Context,
        sessionId: String,
        kind: TransferOperationKind = TransferOperationKind.DOWNLOAD,
        initialFileName: String = "",
        totalBytes: Long = 0L
    ): ForegroundInfo {
        val notificationId = prepareForegroundSession(sessionId, kind, initialFileName, totalBytes = totalBytes, markWorkManagerOwned = true)
        val snap = sessions[resolveCanonicalId(sessionId)]?.tracker?.latestSnapshot()
        val notif = if (snap != null) buildProgressNotification(ctx, snap) else buildFallbackNotification(ctx)
        return ForegroundInfo(notificationId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    fun startSession(
        sessionId: String, kind: TransferOperationKind, initialFileName: String,
        totalItems: Int, totalBytes: Long, attemptStartOffsetBytes: Long = 0L,
        mechanismBadge: String = "", batchId: String? = null, sourceUri: String? = null,
        destTarget: String? = null, allowStandaloneFgsPromotion: Boolean = true,
        onCancel: () -> Unit = {}
    ): LiveTransferTelemetry {
        val ctx = context
        if (ctx != null) { ensureChannel(ctx); maybeRequestNotificationPermissionOnce(ctx) }
        val normBatch = normalizeKey(batchId); val normSrc = normalizeKey(sourceUri); val normDst = normalizeKey(destTarget)
        val safeStartOffset = attemptStartOffsetBytes.coerceAtLeast(0L)
        val safeItems = totalItems.coerceAtLeast(1); val safeBytes = totalBytes.coerceAtLeast(0L)

        var duplicateToCancel: Int? = null
        val session: ActiveTransferSession = synchronized(sessionLock) {
            val canonicalId = resolveCanonicalId(sessionId)
            val direct = sessions[canonicalId]?.takeIf { !it.closed.get() }
            val placeholder = direct ?: findZeroPercentDuplicateLocked(normBatch, normSrc, normDst)
            val adopted = placeholder?.takeIf { !it.closed.get() }
            val wmOwned = wmOwnedSessionIds.contains(sessionId) || wmOwnedSessionIds.contains(canonicalId) ||
                adopted?.workManagerForegroundOwned?.get() == true || !allowStandaloneFgsPromotion

            val tracker = TransferTelemetryTracker(
                sessionId, kind, initialFileName, safeItems, safeBytes, ctx,
                elapsedClockMs, throttleIntervalMs, initialAttemptStartOffsetBytes = safeStartOffset,
                mechanismBadge = mechanismBadge
            )
            val notifId = if (adopted != null) {
                val reserved = reservedNotificationIds.remove(sessionId)
                if (reserved != null && reserved != adopted.notificationId) duplicateToCancel = reserved
                reservedNotificationIds.remove(adopted.sessionId)
                adopted.notificationId
            } else {
                reservedNotificationIds.remove(sessionId) ?: notifIdGen.incrementAndGet()
            }
            val mergedCancel: () -> Unit = if (adopted != null) {
                val prevCancel = adopted.onCancel
                { runCatching { prevCancel() }; runCatching { onCancel() } }
            } else onCancel
            val created = ActiveTransferSession(
                sessionId = sessionId,
                notificationId = notifId,
                tracker = tracker,
                onCancel = mergedCancel,
                normBatchId = normBatch ?: adopted?.normBatchId,
                normSource = normSrc ?: adopted?.normSource,
                normDest = normDst ?: adopted?.normDest
            )
            if (adopted != null) {
                adopted.promotionJob?.cancel()
                created.tempCleanups.putAll(adopted.tempCleanups)
                created.cancelListeners.putAll(adopted.cancelListeners)
                created.fgsPromoted.set(adopted.fgsPromoted.get())
                created.workManagerForegroundOwned.set(wmOwned)
                created.timeoutTriggered.set(adopted.timeoutTriggered.get())
                if (adopted.sessionId != sessionId) {
                    sessionAliases[adopted.sessionId] = sessionId
                    sessions.remove(adopted.sessionId)
                    _activeTransfersFlow.update { it - adopted.sessionId }
                }
            } else if (wmOwned) {
                created.workManagerForegroundOwned.set(true)
            }
            if (wmOwned) wmOwnedSessionIds.add(sessionId)
            sessions[sessionId] = created
            created
        }

        duplicateToCancel?.let { cancelActiveNotification(it) }
        val initialSnap = session.tracker.onUpdate(safeStartOffset, safeBytes, initialFileName, 1, safeItems, forceFlush = true)!!
        _activeTransfersFlow.update { it + (sessionId to initialSnap) }
        postProgressNotification(session, initialSnap)

        if (ctx != null && allowStandaloneFgsPromotion && !session.workManagerForegroundOwned.get()) {
            if (safeItems > 1) {
                promoteToForegroundIfAllowed(session)
            } else if (fgsPromotionDelayMs >= 0L) {
                session.promotionJob = scope.launch {
                    delay(fgsPromotionDelayMs)
                    if (!session.closed.get() && sessions[sessionId] === session && !session.workManagerForegroundOwned.get()) {
                        promoteToForegroundIfAllowed(session)
                    }
                }
            }
        }
        return initialSnap
    }

    fun updateProgress(
        sessionId: String,
        bytesTransferred: Long,
        totalBytes: Long? = null,
        currentFileName: String? = null,
        currentItemIndex: Int? = null,
        totalItems: Int? = null,
        isFileBoundary: Boolean = false,
        forceFlush: Boolean = false
    ): LiveTransferTelemetry? {
        val canonical = resolveCanonicalId(sessionId)
        val session = sessions[canonical] ?: return null
        if (session.closed.get()) return null
        val prev = session.tracker.latestSnapshot()
        val emitted = session.tracker.onUpdate(
            bytesTransferred, totalBytes ?: prev?.totalBytes ?: 0L,
            currentFileName ?: prev?.currentFileName.orEmpty(),
            currentItemIndex ?: prev?.currentItemIndex ?: 1,
            totalItems ?: prev?.totalItems ?: 1, isFileBoundary, forceFlush
        ) ?: return null
        _activeTransfersFlow.update { it + (canonical to emitted) }
        postProgressNotification(session, emitted)
        return emitted
    }

    fun updateDelayState(sessionId: String, delayReasonLabel: String?) {
        val canonical = resolveCanonicalId(sessionId)
        val session = sessions[canonical] ?: return
        if (session.closed.get()) return
        session.tracker.setDelayReasonLabel(delayReasonLabel)
        val updated = session.tracker.latestSnapshot()?.copy(delayReasonLabel = delayReasonLabel) ?: return
        _activeTransfersFlow.update { it + (canonical to updated) }
        postProgressNotification(session, updated)
    }

    fun resetAttemptStartOffset(sessionId: String, newOffsetBytes: Long) { sessions[resolveCanonicalId(sessionId)]?.tracker?.resetAttemptStartOffset(newOffsetBytes) }
    fun registerTempCleanup(sessionId: String, key: String, cleanup: () -> Unit) { sessions[resolveCanonicalId(sessionId)]?.tempCleanups?.put(key, cleanup) }
    fun unregisterTempCleanup(sessionId: String, key: String) { sessions[resolveCanonicalId(sessionId)]?.tempCleanups?.remove(key) }
    fun registerCancelListener(sessionId: String, key: String, listener: () -> Unit) { sessions[resolveCanonicalId(sessionId)]?.cancelListeners?.put(key, listener) }
    fun unregisterCancelListener(sessionId: String, key: String) { sessions[resolveCanonicalId(sessionId)]?.cancelListeners?.remove(key) }
    fun isForegroundTimeoutTriggered(sessionId: String): Boolean = sessions[resolveCanonicalId(sessionId)]?.timeoutTriggered?.get() == true

    fun cancelSessionsForBatchOrTransfer(transferId: String, batchId: String? = null) {
        val candidates = buildSet {
            add(transferId)
            if (!batchId.isNullOrBlank()) {
                add(batchId)
                add("explorer:$batchId")
            }
        }
        val matchingIds = sessions.values.filter { s ->
            s.sessionId in candidates || (s.normBatchId != null && s.normBatchId == normalizeKey(batchId))
        }.map { it.sessionId }.distinct()
        matchingIds.forEach { cancelTransferSession(it) }
        if (matchingIds.isEmpty()) candidates.forEach { cancelTransferSession(it) }
    }

    fun cancelTransferSession(sessionId: String, postCancelSummary: Boolean = false) {
        val canonical = resolveCanonicalId(sessionId)
        val session = sessions.remove(canonical) ?: run {
            reservedNotificationIds.remove(canonical)?.let(::cancelActiveNotification)
            wmOwnedSessionIds.remove(canonical)
            clearAliasesFor(canonical)
            return
        }
        if (!session.closed.compareAndSet(false, true)) return
        session.promotionJob?.cancel()
        wmOwnedSessionIds.remove(canonical)
        clearAliasesFor(canonical)
        _activeTransfersFlow.update { it - canonical }
        runCatching { session.onCancel() }
        val listeners = session.cancelListeners.values.toList()
        session.cancelListeners.clear()
        listeners.forEach { runCatching { it() } }
        runTempCleanups(session)
        val showSummary = postCancelSummary && !session.workManagerForegroundOwned.get()
        handleSessionFinishedNotification(
            session = session,
            postSummary = showSummary,
            title = context?.getString(R.string.xfer_notif_cancelled_title) ?: "Transfer cancelled",
            body = context?.getString(R.string.xfer_notif_cancelled_summary)
                ?: "Stopped cleanly and removed temporary partial files",
            isError = false
        )
    }

    fun completeSession(
        sessionId: String,
        finalBytes: Long,
        succeededCount: Int,
        postSummary: Boolean = true,
        filesProcessed: Int = succeededCount,
        foldersProcessed: Int = 0,
        countTruncatedByBudget: Boolean = false,
        summaryBodyOverride: String? = null
    ) {
        val canonical = resolveCanonicalId(sessionId)
        val session = sessions[canonical] ?: return
        if (!session.closed.compareAndSet(false, true)) return
        session.promotionJob?.cancel()
        val prev = session.tracker.latestSnapshot()
        session.tracker.onUpdate(
            bytesTransferred = finalBytes.coerceAtLeast(prev?.bytesTransferred ?: 0L),
            totalBytes = maxOf(finalBytes, prev?.totalBytes ?: 0L),
            forceFlush = true
        )
        sessions.remove(canonical, session)
        wmOwnedSessionIds.remove(canonical)
        clearAliasesFor(canonical)
        session.tempCleanups.clear()
        session.cancelListeners.clear()
        _activeTransfersFlow.update { it - canonical }
        val ctx = context
        val title = when (session.tracker.kind) {
            TransferOperationKind.COPY -> ctx?.getString(R.string.xfer_notif_done_copy_title) ?: "Copy complete"
            TransferOperationKind.MOVE -> ctx?.getString(R.string.xfer_notif_done_move_title) ?: "Move complete"
            TransferOperationKind.UPLOAD -> ctx?.getString(R.string.xfer_notif_done_upload_title) ?: "Upload complete"
            TransferOperationKind.DOWNLOAD -> ctx?.getString(R.string.xfer_notif_done_download_title) ?: "Download complete"
        }
        val body = summaryBodyOverride?.takeIf { it.isNotBlank() }
            ?: com.danielsapps.suite1337.core.explorer.ExplorerTransferStageFormatter.formatNotificationDoneBody(
                ctx, session.tracker.kind, succeededCount, finalBytes, filesProcessed, foldersProcessed, countTruncatedByBudget
            )
        handleSessionFinishedNotification(
            session = session,
            postSummary = postSummary && !session.workManagerForegroundOwned.get(),
            title = title,
            body = body,
            isError = false
        )
    }

    fun failSession(sessionId: String, error: Throwable? = null, fallbackMessage: String? = null) {
        val canonical = resolveCanonicalId(sessionId)
        val session = sessions.remove(canonical) ?: return
        if (!session.closed.compareAndSet(false, true)) return
        session.promotionJob?.cancel()
        wmOwnedSessionIds.remove(canonical)
        clearAliasesFor(canonical)
        _activeTransfersFlow.update { it - canonical }
        runTempCleanups(session)
        session.cancelListeners.clear()
        val ctx = context
        val rawDetail = when {
            error != null && ctx != null -> UserFriendlyErrorMapper.map(error).asString(ctx)
            !fallbackMessage.isNullOrBlank() -> fallbackMessage
            error != null -> error.message ?: error.javaClass.simpleName
            else -> ctx?.getString(R.string.xfer_notif_failed_title) ?: "Transfer failed"
        }
        val detail = TransferIntegrity.appendStageTagIfAbsent(rawDetail, error, "transfer")
        handleSessionFinishedNotification(
            session = session,
            postSummary = true,
            title = ctx?.getString(R.string.xfer_notif_failed_title) ?: "Transfer failed",
            body = detail,
            isError = true
        )
    }

    fun onForegroundTimeout() {
        fgsServiceRunning = false
        currentForegroundNotifId = null
        val msg = context?.getString(R.string.xfer_notif_fgs_timeout_checkpointed)
            ?: "Background transfer time limit reached — progress saved"
        val title = context?.getString(R.string.xfer_notif_failed_title) ?: "Transfer paused"
        sessions.values.forEach { session ->
            session.timeoutTriggered.set(true)
            session.promotionJob?.cancel()
            postSummaryNotification(session.notificationId, session.sessionId, title, msg, isError = false)
        }
    }

    fun resolveActiveForegroundPayload(ctx: Context): ActiveForegroundPayload {
        ensureChannel(ctx)
        val activeSession = sessions.values.filter { !it.closed.get() && !it.workManagerForegroundOwned.get() }
            .maxByOrNull { it.tracker.latestSnapshot()?.updatedAtElapsedMs ?: 0L }
            ?: sessions.values.firstOrNull { !it.closed.get() }
        val snap = activeSession?.tracker?.latestSnapshot()
        return if (activeSession != null && snap != null) {
            currentForegroundNotifId = activeSession.notificationId
            ActiveForegroundPayload(activeSession.notificationId, buildProgressNotification(ctx, snap), hasActiveSession = true)
        } else {
            ActiveForegroundPayload(FGS_NOTIFICATION_ID, buildFallbackNotification(ctx), hasActiveSession = false)
        }
    }

    fun buildActiveForegroundNotificationOrFallback(ctx: Context): Notification =
        resolveActiveForegroundPayload(ctx).notification

    private fun buildFallbackNotification(ctx: Context): Notification =
        NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qs_sync_now)
            .setContentTitle(ctx.getString(R.string.xfer_notif_channel_name))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .build()

    fun buildProgressNotification(ctx: Context, snap: LiveTransferTelemetry): Notification {
        val titleRes = when (snap.kind) {
            TransferOperationKind.COPY -> R.string.xfer_notif_title_copy
            TransferOperationKind.MOVE -> R.string.xfer_notif_title_move
            TransferOperationKind.UPLOAD -> R.string.xfer_notif_title_upload
            TransferOperationKind.DOWNLOAD -> R.string.xfer_notif_title_download
        }
        val title = ctx.getString(titleRes, snap.progressPercent)
        val itemLine = if (snap.totalItems > 1) {
            ctx.getString(R.string.xfer_notif_item_batch, snap.currentItemIndex, snap.totalItems, snap.currentFileName)
        } else {
            ctx.getString(R.string.xfer_notif_item_single, snap.currentFileName)
        }
        val bytesLine = if (snap.totalBytes > 0L) {
            ctx.getString(R.string.xfer_notif_bytes_pair, ServiceQuotaMonitor.formatBytes(snap.bytesTransferred), ServiceQuotaMonitor.formatBytes(snap.totalBytes))
        } else ServiceQuotaMonitor.formatBytes(snap.bytesTransferred)
        val metaParts = buildList {
            if (snap.mechanismBadge.isNotBlank()) add(snap.mechanismBadge)
            if (!snap.delayReasonLabel.isNullOrBlank()) add(snap.delayReasonLabel)
            if (snap.speedBytesPerSec > 0L) add(snap.formattedSpeed)
            if (snap.formattedEta.isNotEmpty()) add(snap.formattedEta)
        }
        val contentText = buildString {
            append(itemLine)
            if (metaParts.isNotEmpty()) { append(" • "); append(metaParts.joinToString(" • ")) }
        }
        val expandedText = buildString {
            append(itemLine); append('\n'); append(bytesLine)
            if (metaParts.isNotEmpty()) { append(" • "); append(metaParts.joinToString(" • ")) }
        }
        val openIntent = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkRouter.buildPendingIntent(
            context = ctx,
            target = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget
                .TransfersTab1(focusTransferId = snap.sessionId)
        )
        val cancelIntent = Intent(ctx, FileTransferCancelReceiver::class.java).apply {
            action = ACTION_CANCEL_FILE_TRANSFER
            putExtra(EXTRA_SESSION_ID, snap.sessionId)
        }
        val cancelPi = PendingIntent.getBroadcast(ctx, snap.sessionId.hashCode() xor 0x5A5A, cancelIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_qs_sync_now)
            .setContentTitle(title)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setSubText("${snap.progressPercent}%")
            .setProgress(1000, snap.progressPermille, snap.isIndeterminate)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, ctx.getString(R.string.common_cancel), cancelPi)
            .build()
    }

    private fun handleSessionFinishedNotification(
        session: ActiveTransferSession,
        postSummary: Boolean,
        title: String,
        body: String,
        isError: Boolean
    ) {
        val hasRemaining = sessions.values.any { !it.closed.get() && !it.workManagerForegroundOwned.get() }
        val wasBound = currentForegroundNotifId == session.notificationId
        if (!hasRemaining && fgsServiceRunning) {
            fgsServiceRunning = false
            currentForegroundNotifId = null
            context?.let { runCatching { FileTransferForegroundService.stop(it, detachNotification = postSummary) } }
        } else if (hasRemaining && wasBound && fgsServiceRunning) {
            context?.let { runCatching { FileTransferForegroundService.startOrUpdate(it) } }
        }
        if (postSummary) {
            postSummaryNotification(session.notificationId, session.sessionId, title, body, isError)
        } else {
            cancelActiveNotification(session.notificationId)
        }
    }

    private fun runTempCleanups(session: ActiveTransferSession) {
        val cleanups = session.tempCleanups.values.toList()
        session.tempCleanups.clear()
        cleanups.forEach { cleanup -> runCatching { cleanup() } }
    }

    private fun promoteToForegroundIfAllowed(session: ActiveTransferSession) {
        val ctx = context ?: return
        if (session.workManagerForegroundOwned.get() || !session.fgsPromoted.compareAndSet(false, true)) return
        val canStart = runCatching {
            val tracker = fgsQuotaTracker
            tracker == null || kotlinx.coroutines.runBlocking(Dispatchers.IO) { tracker.canStartForeground(FgsQuotaType.DATA_SYNC) }
        }.getOrDefault(false)
        if (!canStart) return
        val started = runCatching { FileTransferForegroundService.startOrUpdate(ctx); true }.getOrDefault(false)
        if (started) {
            fgsServiceRunning = true
            if (currentForegroundNotifId == null) currentForegroundNotifId = session.notificationId
        }
    }

    private fun postProgressNotification(session: ActiveTransferSession, snap: LiveTransferTelemetry) {
        val ctx = context
        val notif = if (ctx != null && canPostNotifications(ctx)) buildProgressNotification(ctx, snap) else null
        notificationSink?.notifyProgress(null, session.notificationId, session.sessionId, snap, notif)
        if (ctx != null && notif != null) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching { nm.notify(null, session.notificationId, notif) }
        }
    }

    private fun cancelActiveNotification(notificationId: Int) {
        notificationSink?.cancel(null, notificationId)
        val ctx = context ?: return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.cancel(null, notificationId) }
    }

    private fun postSummaryNotification(
        notificationId: Int,
        sessionId: String,
        title: String,
        body: String,
        isError: Boolean,
        deepLinkTarget: com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget =
            com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget.TransfersTab1(focusTransferId = sessionId)
    ) {
        val ctx = context
        val notif = if (ctx != null && canPostNotifications(ctx)) {
            ensureChannel(ctx)
            val openPi = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkRouter.buildPendingIntent(ctx, deepLinkTarget)
            NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_qs_sync_now).setContentTitle(title).setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setCategory(if (isError) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(openPi).setAutoCancel(true).setOngoing(false).setOnlyAlertOnce(true).setSilent(true).build()
        } else null
        notificationSink?.notifySummary(null, notificationId, sessionId, title, body, isError, notif)
        if (ctx != null && notif != null) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching { nm.notify(null, notificationId, notif) }
        }
    }

    private fun resolveCanonicalId(sessionId: String): String {
        var cur = sessionId
        repeat(4) { val next = sessionAliases[cur] ?: return cur; if (next == cur) return cur; cur = next }
        return cur
    }

    private fun clearAliasesFor(canonical: String) { sessionAliases.entries.removeIf { it.value == canonical || it.key == canonical } }

    private fun findZeroPercentDuplicateLocked(normBatch: String?, normSrc: String?, normDst: String?): ActiveTransferSession? =
        sessions.values.firstOrNull { existing ->
            if (existing.closed.get()) return@firstOrNull false
            val snap = existing.tracker.latestSnapshot()
            val isZeroPlaceholder = snap == null || snap.progressPercent == 0 || snap.bytesTransferred <= snap.attemptStartOffsetBytes
            if (!isZeroPlaceholder) return@firstOrNull false
            (normBatch != null && existing.normBatchId == normBatch) ||
                (normSrc != null && normDst != null && existing.normSource == normSrc && existing.normDest == normDst)
        }

    private fun normalizeKey(raw: String?): String? = raw?.trim()?.replace('\\', '/')?.trimEnd('/')?.takeIf { it.isNotEmpty() }

    private fun maybeRequestNotificationPermissionOnce(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !canPostNotifications(ctx) &&
            promptedPermissionOnce.compareAndSet(false, true)
        ) _permissionPromptEvents.tryEmit(Unit)
    }

    companion object {
        const val CHANNEL_ID = "file_transfers"
        const val ACTION_CANCEL_FILE_TRANSFER = "com.danielsapps.suite1337.action.CANCEL_FILE_TRANSFER"
        const val EXTRA_SESSION_ID = "extra_transfer_session_id"
        const val FGS_NOTIFICATION_ID = 0x1337F
        const val DEFAULT_FGS_PROMOTION_DELAY_MS = 1_500L
        private const val BASE_NOTIFICATION_ID = 0x13400

        fun canPostNotifications(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else true

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.xfer_notif_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.xfer_notif_channel_desc)
                setSound(null, null); enableVibration(false); setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }
}
