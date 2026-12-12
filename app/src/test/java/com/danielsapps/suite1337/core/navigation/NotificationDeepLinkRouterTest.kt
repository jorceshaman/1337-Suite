package com.danielsapps.suite1337.core.navigation

import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueDirectionFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueMechanismFilter
import com.danielsapps.suite1337.core.remote.transfer.TransfersQueueStatusFilter
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferItem
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import com.danielsapps.suite1337.ui.transfer.QueueDeepLinkFocusResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests covering notification deep-link target round-trips, non-colliding PendingIntent
 * request codes, single-consumption `eventNonce` idempotency, and Tab 1 / Tab 2 filter auto-widening
 * + exact scroll index resolution.
 */
class NotificationDeepLinkRouterTest {

    @Test
    fun `concurrent notifications produce distinct non-colliding request codes and parse back identically`() {
        val thumb = NotificationDeepLinkTarget.EditsConversionsTab2("job_thumb_42")
        val edit = NotificationDeepLinkTarget.EditsConversionsTab2("job_edit_7")
        val transfer = NotificationDeepLinkTarget.TransfersTab1("tx_smb_9")
        val syncSummary = NotificationDeepLinkTarget.FolderSyncScreenTarget("pair_3")
        val audiobook = NotificationDeepLinkTarget.ActiveAudioPlayer(AudioSurfaceKind.AUDIO_OR_AUDIOBOOK, requiresPrivacyUnlock = true)
        val radio = NotificationDeepLinkTarget.ActiveAudioPlayer(AudioSurfaceKind.LIVE_RADIO)
        val video = NotificationDeepLinkTarget.ActiveAudioPlayer(AudioSurfaceKind.VIDEO)
        val alarm = NotificationDeepLinkTarget.RingingRadioAlarm("alarm_1")

        val codes = listOf(thumb, edit, transfer, syncSummary, audiobook, radio, video, alarm)
            .map { NotificationDeepLinkRouter.computeRequestCode(it) }
        assertEquals("Expected unique requestCode per target", codes.size, codes.toSet().size)
        assertNotEquals(
            NotificationDeepLinkRouter.computeRequestCode(thumb),
            NotificationDeepLinkRouter.computeRequestCode(edit)
        )

        assertEquals(
            thumb,
            NotificationDeepLinkRouter.parseTarget(thumb.kindKey, thumb.itemIdKey)
        )
        assertEquals(
            edit,
            NotificationDeepLinkRouter.parseTarget(edit.kindKey, edit.itemIdKey)
        )
        assertEquals(
            transfer,
            NotificationDeepLinkRouter.parseTarget(transfer.kindKey, transfer.itemIdKey)
        )
        assertEquals(
            syncSummary,
            NotificationDeepLinkRouter.parseTarget(syncSummary.kindKey, syncSummary.itemIdKey)
        )
        assertEquals(
            audiobook,
            NotificationDeepLinkRouter.parseTarget(
                kind = audiobook.kindKey,
                itemId = audiobook.itemIdKey,
                audioSurface = AudioSurfaceKind.AUDIO_OR_AUDIOBOOK.name,
                requiresPrivacyUnlock = true
            )
        )
        assertEquals(
            radio,
            NotificationDeepLinkRouter.parseTarget(
                kind = radio.kindKey,
                itemId = radio.itemIdKey,
                audioSurface = AudioSurfaceKind.LIVE_RADIO.name
            )
        )
        assertEquals(
            video,
            NotificationDeepLinkRouter.parseTarget(
                kind = video.kindKey,
                itemId = video.itemIdKey,
                audioSurface = AudioSurfaceKind.VIDEO.name
            )
        )
        assertEquals(
            alarm,
            NotificationDeepLinkRouter.parseTarget(alarm.kindKey, alarm.itemIdKey)
        )
    }

    @Test
    fun `coordinator enforces single-consumption eventNonce across cold start and warm replay`() {
        val coord = NotificationDeepLinkCoordinator()
        val ev1 = NotificationDeepLinkEvent(
            eventNonce = "nonce_thumb_42_1",
            target = NotificationDeepLinkTarget.EditsConversionsTab2("job_thumb_42")
        )
        assertTrue(coord.ingestEvent(ev1))
        assertFalse(coord.ingestEvent(ev1)) // duplicate before consumption ignored
        assertEquals(ev1, coord.pendingEvent.value)

        coord.markConsumed(ev1.eventNonce)
        assertTrue(coord.isConsumed(ev1.eventNonce))
        assertNull(coord.pendingEvent.value)
        assertFalse(coord.ingestEvent(ev1)) // replay after consumption ignored

        val ev2 = NotificationDeepLinkEvent(
            eventNonce = "nonce_thumb_42_2",
            target = NotificationDeepLinkTarget.EditsConversionsTab2("job_thumb_42")
        )
        assertTrue(coord.ingestEvent(ev2))
        assertEquals(ev2, coord.pendingEvent.value)
    }

    @Test
    fun `tab 1 deep-link focus widens hiding filters and calculates exact scroll index`() {
        val items = listOf(
            fakeTransfer("tx_active_1", TransferRecordDirection.UPLOAD, TransferMechanism.FOLDER_SYNC, ResumableTransferState.ACTIVE),
            fakeTransfer("tx_smb_9", TransferRecordDirection.DOWNLOAD, TransferMechanism.FILE_BROWSER, ResumableTransferState.COMPLETED)
        )
        val plan = QueueDeepLinkFocusResolver.resolveTransferFocus(
            allItems = items,
            focusTransferId = "tx_smb_9",
            currentStatus = TransfersQueueStatusFilter.ACTIVE,
            currentDirection = TransfersQueueDirectionFilter.UPLOADS,
            currentMechanism = TransfersQueueMechanismFilter.FOLDER_SYNC,
            headerItemCount = 2
        )
        assertEquals(TransfersQueueStatusFilter.COMPLETED, plan.statusFilter)
        assertEquals(TransfersQueueDirectionFilter.ALL, plan.directionFilter)
        assertEquals(TransfersQueueMechanismFilter.ALL, plan.mechanismFilter)
        assertEquals(2, plan.targetListIndex)
    }

    @Test
    fun `tab 2 deep-link focus keeps terminal target visible and resolves scroll index with clear-finished header`() {
        val jobs = listOf(
            EditConversionJobItem(
                jobId = "job_thumb_42",
                kind = EditConversionKind.RECURSIVE_THUMBNAILS,
                rootLabel = "Photos",
                state = EditConversionJobState.RUNNING,
                createdAtMs = 100L
            ),
            EditConversionJobItem(
                jobId = "job_edit_7",
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = "Export MP4",
                state = EditConversionJobState.COMPLETED,
                createdAtMs = 50L
            )
        )
        val visible = QueueDeepLinkFocusResolver.filterAndSortEditJobs(
            allItems = jobs,
            includeTerminal = false,
            alwaysIncludeJobId = "job_edit_7"
        )
        assertEquals(listOf("job_thumb_42", "job_edit_7"), visible.map { it.jobId })
        // Since job_edit_7 is terminal, the "Clear finished" header occupies index 0.
        assertEquals(1, QueueDeepLinkFocusResolver.resolveEditJobScrollIndex(visible, "job_thumb_42"))
        assertEquals(2, QueueDeepLinkFocusResolver.resolveEditJobScrollIndex(visible, "job_edit_7"))
    }

    private fun fakeTransfer(
        id: String,
        direction: TransferRecordDirection,
        mechanism: TransferMechanism,
        state: ResumableTransferState
    ): UnifiedTransferItem = UnifiedTransferItem(
        transferId = id,
        batchId = "batch_1",
        direction = direction,
        mechanism = mechanism,
        protocolLabel = "SMB",
        serverId = "kestrel04",
        title = id,
        sourceUri = "smb://KESTREL04/share/$id.bin",
        destParentUri = "/storage/emulated/0/Download",
        destDisplayName = "$id.bin",
        partUriOrToken = null,
        confirmedBytes = if (state == ResumableTransferState.COMPLETED) 1024L else 256L,
        totalBytes = 1024L,
        state = state,
        delayReason = null,
        queuePosition = 0,
        activeSlotsUsed = 1,
        activeSlotsMax = 3,
        slotPoolLabel = "SMB",
        requiredBytes = 0L,
        availableBytes = 1_000_000L,
        nextRetryAtMs = 0L,
        attemptCount = 1,
        lastError = null,
        routeTierLabel = "Tier 1",
        allowMeteredOverride = false,
        speedBytesPerSec = 0L,
        etaSeconds = null,
        isPartialSavedOnDisk = false,
        updatedAtMs = 1_760_000_000_000L
    )
}
