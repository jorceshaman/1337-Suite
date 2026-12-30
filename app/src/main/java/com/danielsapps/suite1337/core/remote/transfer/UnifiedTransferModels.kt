package com.danielsapps.suite1337.core.remote.transfer

import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import kotlin.math.roundToLong

enum class TransfersQueueStatusFilter {
    ALL_INCOMPLETE,
    ACTIVE,
    PARTIAL_DELAYED,
    QUEUED,
    COMPLETED
}

enum class TransfersQueueDirectionFilter {
    ALL,
    DOWNLOADS,
    UPLOADS
}

enum class TransfersQueueMechanismFilter(val mechanism: TransferMechanism?) {
    ALL(null),
    FILE_BROWSER(TransferMechanism.FILE_BROWSER),
    GALLERY_EXPORT(TransferMechanism.GALLERY_EXPORT),
    AI_MODEL(TransferMechanism.AI_MODEL),
    MUSIC(TransferMechanism.MUSIC),
    AUDIOBOOKS_PODCASTS(TransferMechanism.AUDIOBOOKS_PODCASTS),
    MEDIA_SERVER(TransferMechanism.MEDIA_SERVER),
    BOOKS_DOCS(TransferMechanism.BOOKS_DOCS),
    FOLDER_SYNC(TransferMechanism.FOLDER_SYNC),
    LAN_SHARE(TransferMechanism.LAN_SHARE)
}

data class TransferActionCallbacks(
    val onPause: (suspend (transferId: String) -> Unit)? = null,
    val onResume: (suspend (transferId: String) -> Unit)? = null,
    val onAllowMetered: (suspend (transferId: String) -> Unit)? = null,
    val onCancelAndDelete: (suspend (transferId: String) -> Unit)? = null
)

enum class TransferStage {
    PREPARING,
    CONNECTING_SHARE,
    CHECKING_SERVER_FAST_PATH,
    SCANNING_SUBFOLDERS,
    MOVING_ON_SERVER,
    SERVER_SIDE_COPYING,
    TRANSFERRING_BYTES,
    FINALIZING_REFRESH,
    COMPLETED,
    FAILED
}

data class LiveProgressOverlay(
    val currentBytes: Long,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val routeTierLabel: String? = null,
    val attemptStartOffsetBytes: Long = 0L,
    val state: ResumableTransferState? = null,
    val delayReason: TransferDelayReason? = null,
    val queuePosition: Int = 0,
    val activeSlotsUsed: Int = 0,
    val activeSlotsMax: Int = 0,
    val slotPoolLabel: String? = null,
    val stage: TransferStage = TransferStage.TRANSFERRING_BYTES,
    val stageDetailText: String = ""
)

data class UnifiedTransferItem(
    val transferId: String,
    val batchId: String,
    val direction: TransferRecordDirection,
    val mechanism: TransferMechanism,
    val protocolLabel: String,
    val serverId: String?,
    val title: String,
    val sourceUri: String,
    val destParentUri: String,
    val destDisplayName: String,
    val partUriOrToken: String?,
    val confirmedBytes: Long,
    val totalBytes: Long,
    val state: ResumableTransferState,
    val delayReason: TransferDelayReason?,
    val queuePosition: Int,
    val activeSlotsUsed: Int,
    val activeSlotsMax: Int,
    val slotPoolLabel: String?,
    val requiredBytes: Long,
    val availableBytes: Long,
    val nextRetryAtMs: Long,
    val attemptCount: Int,
    val lastError: String?,
    val routeTierLabel: String?,
    val allowMeteredOverride: Boolean,
    val speedBytesPerSec: Long,
    val etaSeconds: Long?,
    val isPartialSavedOnDisk: Boolean,
    val updatedAtMs: Long,
    val stage: TransferStage = TransferStage.TRANSFERRING_BYTES,
    val stageDetailText: String = ""
) {
    val progressFraction: Float
        get() = when {
            totalBytes > 0L -> (confirmedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            state == ResumableTransferState.COMPLETED -> 1f
            else -> 0f
        }

    val progressPercentTenths: Double
        get() = when {
            totalBytes > 0L -> ((confirmedBytes.toDouble() * 100.0) / totalBytes.toDouble()).coerceIn(0.0, 100.0)
            state == ResumableTransferState.COMPLETED -> 100.0
            else -> 0.0
        }

    val mechanismBadgeText: String
        get() = if (protocolLabel.isNotBlank()) "${mechanism.label} • $protocolLabel" else mechanism.label
}

data class TransfersShortcutSummary(
    val activeCount: Int = 0,
    val partialDelayedCount: Int = 0,
    val queuedCount: Int = 0,
    val aggregateDownloadBps: Long = 0L,
    val aggregateUploadBps: Long = 0L
) {
    val incompleteCount: Int
        get() = activeCount + partialDelayedCount + queuedCount

    val hasIncomplete: Boolean
        get() = incompleteCount > 0
}

data class TransfersQueueDashboardState(
    val items: List<UnifiedTransferItem> = emptyList(),
    val summary: TransfersShortcutSummary = TransfersShortcutSummary(),
    val totalTransferredBytes: Long = 0L,
    val totalExpectedBytes: Long = 0L,
    val overallProgressFraction: Float = 0f,
    val overallPercentTenths: Double = 0.0
)

object TransferRetryBackoff {
    private val BASE_DELAYS_MS = longArrayOf(1_500L, 4_000L, 10_000L)

    fun delayMsForAttempt(attemptNumber: Int, jitterRatio: Double = 0.0): Long {
        val idx = (attemptNumber - 1).coerceIn(0, BASE_DELAYS_MS.lastIndex)
        val base = BASE_DELAYS_MS[idx]
        val clampedJitter = jitterRatio.coerceIn(-0.2, 0.2)
        return (base * (1.0 + clampedJitter)).roundToLong().coerceAtLeast(500L)
    }

    const val TIER_2_PROXY_UPLOAD_CAP_BYTES: Long = 95L * 1024L * 1024L
}
