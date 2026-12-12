package com.danielsapps.suite1337.ui.transfer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDirectionFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueMechanismFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueStatusFilter
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferItem
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.data.local.ResumableTransferState

val DEEP_LINK_FOCUS_ACCENT = Color(0xFF29B6F6)

data class ResolvedTransferFocusPlan(
    val statusFilter: TransfersQueueStatusFilter,
    val directionFilter: TransfersQueueDirectionFilter,
    val mechanismFilter: TransfersQueueMechanismFilter,
    val targetListIndex: Int?
)

/**
 * Pure-JVM resolver calculating which filters to auto-widen and which `LazyColumn` index to scroll
 * to when a notification tap focuses a specific transfer (`Tab 1`) or edit/conversion job (`Tab 2`).
 */
object QueueDeepLinkFocusResolver {

    fun resolveTransferFocus(
        allItems: List<UnifiedTransferItem>,
        focusTransferId: String,
        currentStatus: TransfersQueueStatusFilter,
        currentDirection: TransfersQueueDirectionFilter,
        currentMechanism: TransfersQueueMechanismFilter,
        headerItemCount: Int = 2
    ): ResolvedTransferFocusPlan {
        val target = allItems.firstOrNull { it.transferId == focusTransferId }
            ?: return ResolvedTransferFocusPlan(currentStatus, currentDirection, currentMechanism, null)

        val desiredStatus = when {
            target.state == ResumableTransferState.COMPLETED || target.state == ResumableTransferState.FAILED ->
                TransfersQueueStatusFilter.COMPLETED
            currentStatus == TransfersQueueStatusFilter.COMPLETED ->
                TransfersQueueStatusFilter.ALL_INCOMPLETE
            currentStatus == TransfersQueueStatusFilter.ACTIVE && target.state != ResumableTransferState.ACTIVE ->
                TransfersQueueStatusFilter.ALL_INCOMPLETE
            currentStatus == TransfersQueueStatusFilter.PARTIAL_DELAYED && !target.state.isPartialOrDelayed ->
                TransfersQueueStatusFilter.ALL_INCOMPLETE
            currentStatus == TransfersQueueStatusFilter.QUEUED && target.state != ResumableTransferState.QUEUED ->
                TransfersQueueStatusFilter.ALL_INCOMPLETE
            else -> currentStatus
        }

        val desiredDirection = when {
            currentDirection == TransfersQueueDirectionFilter.DOWNLOADS &&
                target.direction != com.danielsapps.suite1337.data.local.TransferRecordDirection.DOWNLOAD ->
                TransfersQueueDirectionFilter.ALL
            currentDirection == TransfersQueueDirectionFilter.UPLOADS &&
                target.direction != com.danielsapps.suite1337.data.local.TransferRecordDirection.UPLOAD ->
                TransfersQueueDirectionFilter.ALL
            else -> currentDirection
        }

        val desiredMechanism = if (currentMechanism.mechanism != null && target.mechanism != currentMechanism.mechanism) {
            TransfersQueueMechanismFilter.ALL
        } else {
            currentMechanism
        }

        val filtered = filterTransfers(allItems, desiredStatus, desiredDirection, desiredMechanism)
        val itemIdx = filtered.indexOfFirst { it.transferId == focusTransferId }
        val scrollIdx = if (itemIdx >= 0) headerItemCount + itemIdx else null
        return ResolvedTransferFocusPlan(
            statusFilter = desiredStatus,
            directionFilter = desiredDirection,
            mechanismFilter = desiredMechanism,
            targetListIndex = scrollIdx
        )
    }

    fun filterTransfers(
        allItems: List<UnifiedTransferItem>,
        status: TransfersQueueStatusFilter,
        direction: TransfersQueueDirectionFilter,
        mechanism: TransfersQueueMechanismFilter
    ): List<UnifiedTransferItem> = allItems.filter { item ->
        val matchesStatus = when (status) {
            TransfersQueueStatusFilter.ALL_INCOMPLETE -> item.state.isIncomplete
            TransfersQueueStatusFilter.ACTIVE -> item.state == ResumableTransferState.ACTIVE
            TransfersQueueStatusFilter.PARTIAL_DELAYED -> item.state.isPartialOrDelayed
            TransfersQueueStatusFilter.QUEUED -> item.state == ResumableTransferState.QUEUED
            TransfersQueueStatusFilter.COMPLETED ->
                item.state == ResumableTransferState.COMPLETED || item.state == ResumableTransferState.FAILED
        }
        val matchesDir = when (direction) {
            TransfersQueueDirectionFilter.ALL -> true
            TransfersQueueDirectionFilter.DOWNLOADS ->
                item.direction == com.danielsapps.suite1337.data.local.TransferRecordDirection.DOWNLOAD
            TransfersQueueDirectionFilter.UPLOADS ->
                item.direction == com.danielsapps.suite1337.data.local.TransferRecordDirection.UPLOAD
        }
        val matchesMech = mechanism.mechanism == null || item.mechanism == mechanism.mechanism
        matchesStatus && matchesDir && matchesMech
    }

    fun filterAndSortEditJobs(
        allItems: List<EditConversionJobItem>,
        includeTerminal: Boolean,
        alwaysIncludeJobId: String? = null
    ): List<EditConversionJobItem> {
        val filtered = if (includeTerminal) {
            allItems
        } else {
            allItems.filter { it.state.isIncomplete || (alwaysIncludeJobId != null && it.jobId == alwaysIncludeJobId) }
        }
        return filtered.sortedWith(
            compareBy<EditConversionJobItem>(
                { item ->
                    when (item.state) {
                        EditConversionJobState.RUNNING, EditConversionJobState.DELAYED -> 0
                        EditConversionJobState.QUEUED -> 1
                        EditConversionJobState.PAUSED -> 2
                        EditConversionJobState.FAILED,
                        EditConversionJobState.CANCELLED,
                        EditConversionJobState.COMPLETED -> 3
                    }
                },
                { item -> if (item.state == EditConversionJobState.QUEUED) item.queuePosition.takeIf { it > 0 } ?: Int.MAX_VALUE else 0 },
                { item -> item.createdAtMs }
            )
        )
    }

    fun resolveEditJobScrollIndex(
        sortedVisibleJobs: List<EditConversionJobItem>,
        focusJobId: String
    ): Int? {
        val idx = sortedVisibleJobs.indexOfFirst { it.jobId == focusJobId }
        if (idx < 0) return null
        val hasClearFinishedHeader = sortedVisibleJobs.any { it.state.isTerminal }
        return idx + (if (hasClearFinishedHeader) 1 else 0)
    }
}

/**
 * Finite `~2.2s` sky-blue (`#29B6F6`) pulsing focus border (zero infinite transitions; `1 Hz` safe)
 * shown on the exact queue card or sync profile targeted by a notification tap.
 */
fun Modifier.deepLinkFocusPulseBorder(
    isHighlighted: Boolean,
    highlightNonce: String?,
    shape: Shape = RoundedCornerShape(12.dp)
): Modifier = composed {
    if (!isHighlighted || highlightNonce.isNullOrBlank()) return@composed this
    val alphaAnim = remember(highlightNonce) { Animatable(0f) }
    LaunchedEffect(highlightNonce) {
        alphaAnim.snapTo(0f)
        alphaAnim.animateTo(1f, animationSpec = tween(durationMillis = 350))
        alphaAnim.animateTo(0.35f, animationSpec = tween(durationMillis = 400))
        alphaAnim.animateTo(1f, animationSpec = tween(durationMillis = 400))
        alphaAnim.animateTo(0.35f, animationSpec = tween(durationMillis = 400))
        alphaAnim.animateTo(0f, animationSpec = tween(durationMillis = 650))
    }
    val a = alphaAnim.value
    if (a <= 0.01f) this
    else this
        .background(DEEP_LINK_FOCUS_ACCENT.copy(alpha = 0.12f * a), shape = shape)
        .border(width = 2.5.dp, color = DEEP_LINK_FOCUS_ACCENT.copy(alpha = a), shape = shape)
}
