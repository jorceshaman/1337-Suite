package com.danielsapps.suite1337.core.ai.local

import com.danielsapps.suite1337.core.remote.transfer.TransferActionCallbacks
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates the 2-slot FIFO queue for ONNX AI model downloads and mirrors `.part` byte offsets,
 * slot pool capacity (`2/2 AI Model slots`), and pause/cancel cleanup into [UnifiedTransferRegistry].
 */
class OnnxModelDownloadManager(
    private val modelsRootDir: File,
    private val unifiedTransferRegistry: UnifiedTransferRegistry,
    private val maxConcurrentSlots: Int = MAX_CONCURRENT_SLOTS
) {
    private val mutex = Mutex()
    private val activeModelIds = LinkedHashSet<String>()
    private val fifoQueue = ArrayDeque<String>()

    init {
        unifiedTransferRegistry.registerMechanismHandlers(
            TransferMechanism.AI_MODEL,
            TransferActionCallbacks(
                onPause = { id -> pauseModel(id) },
                onCancelAndDelete = { id -> cancelAndDeleteModel(id) }
            )
        )
        unifiedTransferRegistry.ledger.registerPartialCleanupHandler(TransferMechanism.AI_MODEL) { entity ->
            val modelId = entity.transferId.removePrefix(ID_PREFIX)
            OnnxModelPackDownloader.deleteStagedParts(modelsRootDir, modelId)
        }
    }

    suspend fun enqueueOrStart(
        modelId: String,
        title: String,
        downloadUrl: String,
        totalBytes: Long,
        partFilePath: String?
    ): Int = mutex.withLock {
        val transferId = "$ID_PREFIX$modelId"
        unifiedTransferRegistry.ledger.getOrCreateTransfer(
            explicitTransferId = transferId,
            batchId = "ai_models",
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.AI_MODEL,
            protocolLabel = "ONNX",
            title = title,
            sourceUri = downloadUrl,
            destParentUri = modelsRootDir.absolutePath,
            destDisplayName = modelId,
            partUriOrToken = partFilePath,
            totalBytes = totalBytes
        )
        if (modelId in activeModelIds) {
            recomputeQueuePositionsLocked()
            return@withLock 0
        }
        fifoQueue.remove(modelId)
        if (activeModelIds.size < maxConcurrentSlots) {
            activeModelIds.add(modelId)
            unifiedTransferRegistry.ledger.markActive(
                transferId = transferId,
                activeSlotsUsed = activeModelIds.size,
                activeSlotsMax = maxConcurrentSlots,
                slotPoolLabel = SLOT_POOL_LABEL
            )
            recomputeQueuePositionsLocked()
            0
        } else {
            fifoQueue.addLast(modelId)
            recomputeQueuePositionsLocked()
            fifoQueue.indexOf(modelId) + 1
        }
    }

    suspend fun reportProgress(
        modelId: String,
        partPath: String,
        confirmedBytes: Long,
        totalBytes: Long,
        etag: String?
    ) {
        val transferId = "$ID_PREFIX$modelId"
        unifiedTransferRegistry.updateLiveProgress(
            transferId = transferId,
            currentBytes = confirmedBytes,
            totalBytes = totalBytes,
            state = ResumableTransferState.ACTIVE,
            activeSlotsUsed = activeModelIds.size,
            activeSlotsMax = maxConcurrentSlots,
            slotPoolLabel = SLOT_POOL_LABEL
        )
        unifiedTransferRegistry.ledger.recordContiguousProgress(
            transferId = transferId,
            confirmedBytes = confirmedBytes,
            totalBytes = totalBytes,
            partUriOrToken = partPath,
            validatorEtag = etag
        )
    }

    suspend fun activeOrQueuedModelIds(): Set<String> = mutex.withLock {
        (activeModelIds + fifoQueue).toSet()
    }

    suspend fun markCompleted(modelId: String, totalBytes: Long) = mutex.withLock {
        val transferId = "$ID_PREFIX$modelId"
        activeModelIds.remove(modelId)
        fifoQueue.remove(modelId)
        unifiedTransferRegistry.clearLiveProgress(transferId)
        unifiedTransferRegistry.ledger.markCompleted(transferId, totalBytes)
        promoteWaitingLocked()
        recomputeQueuePositionsLocked()
    }

    suspend fun markInterrupted(
        modelId: String,
        confirmedBytes: Long,
        totalBytes: Long,
        partPath: String?,
        userPaused: Boolean,
        errorMessage: String? = null
    ) = mutex.withLock {
        val transferId = "$ID_PREFIX$modelId"
        activeModelIds.remove(modelId)
        fifoQueue.remove(modelId)
        unifiedTransferRegistry.clearLiveProgress(transferId)
        unifiedTransferRegistry.ledger.flushCheckpointOnStopOrDisconnect(
            transferId = transferId,
            confirmedBytes = confirmedBytes,
            totalBytes = totalBytes,
            partUriOrToken = partPath,
            newState = if (userPaused) ResumableTransferState.PAUSED_USER else ResumableTransferState.DELAYED,
            delayReason = if (userPaused) TransferDelayReason.PAUSED_BY_USER else TransferDelayReason.CONNECTION_LOST_RETRYING,
            lastError = errorMessage
        )
        promoteWaitingLocked()
        recomputeQueuePositionsLocked()
    }

    private suspend fun pauseModel(transferId: String) = mutex.withLock {
        val modelId = transferId.removePrefix(ID_PREFIX)
        activeModelIds.remove(modelId)
        fifoQueue.remove(modelId)
        promoteWaitingLocked()
        recomputeQueuePositionsLocked()
    }

    private suspend fun cancelAndDeleteModel(transferId: String) = mutex.withLock {
        val modelId = transferId.removePrefix(ID_PREFIX)
        activeModelIds.remove(modelId)
        fifoQueue.remove(modelId)
        OnnxModelPackDownloader.deleteStagedParts(modelsRootDir, modelId)
        promoteWaitingLocked()
        recomputeQueuePositionsLocked()
    }

    private suspend fun promoteWaitingLocked() {
        while (activeModelIds.size < maxConcurrentSlots && fifoQueue.isNotEmpty()) {
            val nextId = fifoQueue.removeFirst()
            activeModelIds.add(nextId)
            unifiedTransferRegistry.ledger.markActive(
                transferId = "$ID_PREFIX$nextId",
                activeSlotsUsed = activeModelIds.size,
                activeSlotsMax = maxConcurrentSlots,
                slotPoolLabel = SLOT_POOL_LABEL
            )
        }
    }

    private suspend fun recomputeQueuePositionsLocked() {
        val used = activeModelIds.size
        fifoQueue.forEachIndexed { idx, waitingId ->
            unifiedTransferRegistry.ledger.updateDelay(
                transferId = "$ID_PREFIX$waitingId",
                state = ResumableTransferState.QUEUED,
                delayReason = TransferDelayReason.QUEUED_BEHIND_ACTIVE_SLOTS,
                queuePosition = idx + 1,
                activeSlotsUsed = used,
                activeSlotsMax = maxConcurrentSlots,
                slotPoolLabel = SLOT_POOL_LABEL
            )
        }
    }

    companion object {
        const val ID_PREFIX = "ai_model:"
        const val MAX_CONCURRENT_SLOTS = 2
        const val SLOT_POOL_LABEL = "AI Model slots"
    }
}
