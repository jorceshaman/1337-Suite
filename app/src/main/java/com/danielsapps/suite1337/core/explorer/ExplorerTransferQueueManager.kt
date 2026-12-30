package com.danielsapps.suite1337.core.explorer

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStreamTransfer
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.remote.transfer.TransferActionCallbacks
import com.danielsapps.suite1337.core.remote.transfer.TransferOperationKind
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import com.danielsapps.suite1337.core.remote.transfer.TransferStage
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.MultiLaneJobScheduler
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ExplorerClipboard(
    val items: List<ExplorerNode>,
    val isCut: Boolean,
    val createdAtMs: Long = System.currentTimeMillis()
)

enum class ExplorerConflictAction {
    OVERWRITE,
    KEEP_BOTH,
    SKIP,
    CANCEL_ALL
}

data class ExplorerConflictDecision(
    val action: ExplorerConflictAction,
    val applyToAll: Boolean
)

data class ExplorerConflictPrompt(
    val sourceNode: ExplorerNode,
    val existingTarget: ExplorerNode,
    val remainingCount: Int
)

data class ExplorerTransferProgress(
    val transferId: String,
    val isMove: Boolean,
    val currentItemName: String,
    val completedItems: Int,
    val totalItems: Int,
    val currentBytesCopied: Long,
    val currentBytesTotal: Long,
    val targetMountId: String,
    val targetDirPath: String,
    val batchBytesCopied: Long = currentBytesCopied,
    val batchBytesTotal: Long = currentBytesTotal,
    val progressPermille: Int = 0,
    val progressPercent: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val formattedSpeed: String = "",
    val etaSeconds: Long? = null,
    val formattedEta: String = "",
    val stage: TransferStage = TransferStage.TRANSFERRING_BYTES,
    val stageDetailText: String = "",
    val isIndeterminate: Boolean = false
) {
    val itemFraction: Float
        get() = if (totalItems <= 0) 0f else completedItems.toFloat() / totalItems.toFloat()
}

data class ExplorerTransferSummary(
    val succeededCount: Int,
    val skippedCount: Int,
    val failedMessages: List<String>,
    val isMove: Boolean,
    val wasCancelled: Boolean = false,
    val filesProcessed: Int = succeededCount,
    val foldersProcessed: Int = 0,
    val logicalBytesProcessed: Long = 0L,
    val countTruncatedByBudget: Boolean = false
)

data class ExplorerTransferCompletionEvent(
    val affectedMountPaths: Set<Pair<String, String>>,
    val summary: ExplorerTransferSummary
)

/**
 * Non-blocking multi-item clipboard and adaptive copy/move queue for [ExplorerFileSystem] mounts
 * with interactive conflict prompts (*Overwrite*, *Keep Both*, *Skip*, *Apply to All*),
 * server-side fast-paths, `4`/`2` adaptive multi-file batch concurrency, and live `500 ms`
 * throttled speed/ETA notifications via [TransferProgressNotificationController].
 */
class ExplorerTransferQueueManager(
    private val mountRegistry: MountRegistry,
    private val context: Context? = null,
    private val onLocalPathsMutated: (List<String>) -> Unit = {},
    private val onTransferCompleted: (affectedMountPaths: Set<Pair<String, String>>, summary: ExplorerTransferSummary) -> Unit = { _, _ -> },
    private val scheduler: MultiLaneJobScheduler? = null,
    private val notificationController: TransferProgressNotificationController? = null,
    private val unifiedTransferRegistry: UnifiedTransferRegistry? = null,
    private val fileTransferManagerProvider: (() -> FileTransferManager?)? = null,
    private val localFileUriResolver: (File) -> Uri = { Uri.fromFile(it) },
    private val remoteStorageCoordinatorProvider: (() -> RemoteStorageCoordinator?)? = null
) {
    private data class QueuedExplorerTransfer(
        val transferId: String,
        val items: List<ExplorerNode>,
        val targetMountId: String,
        val targetDirPath: String,
        val isMove: Boolean,
        val clearClipboardOnSuccess: Boolean,
        val priority: JobPriority,
        val restoreClipboardOnPreStartCancel: ExplorerClipboard? = null
    )

    private data class ResolvedTransferPlan(
        val sourceNode: ExplorerNode,
        val sourceFs: ExplorerFileSystem,
        val targetName: String,
        val overwrite: Boolean,
        val estimatedBytes: Long,
        val canAttemptSameShareFastMove: Boolean = false
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _clipboard = MutableStateFlow<ExplorerClipboard?>(null)
    val clipboard: StateFlow<ExplorerClipboard?> = _clipboard.asStateFlow()

    private val _activeTransfer = MutableStateFlow<ExplorerTransferProgress?>(null)
    val activeTransfer: StateFlow<ExplorerTransferProgress?> = _activeTransfer.asStateFlow()

    private val _pendingTransfersCount = MutableStateFlow(0)
    val pendingTransfersCount: StateFlow<Int> = _pendingTransfersCount.asStateFlow()

    private val _pendingConflict = MutableStateFlow<ExplorerConflictPrompt?>(null)
    val pendingConflict: StateFlow<ExplorerConflictPrompt?> = _pendingConflict.asStateFlow()

    private val _transferEvents = MutableSharedFlow<ExplorerTransferCompletionEvent>(extraBufferCapacity = 8)
    val transferEvents: SharedFlow<ExplorerTransferCompletionEvent> = _transferEvents.asSharedFlow()

    private val _movedItemEvents = MutableSharedFlow<ExplorerMovedItemEvent>(extraBufferCapacity = 64)
    val movedItemEvents: SharedFlow<ExplorerMovedItemEvent> = _movedItemEvents.asSharedFlow()

    private val _stageEvents = MutableSharedFlow<ExplorerTransferStageEvent>(extraBufferCapacity = 64)
    val stageEvents: SharedFlow<ExplorerTransferStageEvent> = _stageEvents.asSharedFlow()

    private val _lastTransferError = MutableStateFlow<ExplorerTransferErrorStripState?>(null)
    val lastTransferError: StateFlow<ExplorerTransferErrorStripState?> = _lastTransferError.asStateFlow()

    fun dismissLastTransferError() {
        _lastTransferError.value = null
    }

    private val queueLock = Any()
    private val pendingBatches = ArrayDeque<QueuedExplorerTransfer>()
    private val abortedBatchIds = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var activeTransferId: String? = null
    private var consumerJob: Job? = null
    private var currentBatchJob: Job? = null
    private var conflictDeferred: CompletableDeferred<ExplorerConflictDecision>? = null

    init {
        unifiedTransferRegistry?.registerMechanismHandlers(
            TransferMechanism.FILE_BROWSER,
            TransferActionCallbacks(
                onPause = { cancelActiveTransfer() },
                onCancelAndDelete = { cancelAndCleanActiveTransfer() }
            )
        )
    }

    fun setClipboard(items: List<ExplorerNode>, isCut: Boolean) {
        _clipboard.value = if (items.isEmpty()) null else ExplorerClipboard(items = items, isCut = isCut)
    }

    fun clearClipboard() {
        _clipboard.value = null
    }

    fun resolveConflict(action: ExplorerConflictAction, applyToAll: Boolean) {
        val deferred = conflictDeferred
        conflictDeferred = null
        _pendingConflict.value = null
        deferred?.complete(ExplorerConflictDecision(action = action, applyToAll = applyToAll))
    }

    fun cancelActiveTransfer() {
        conflictDeferred?.complete(
            ExplorerConflictDecision(action = ExplorerConflictAction.CANCEL_ALL, applyToAll = true)
        )
        conflictDeferred = null
        _pendingConflict.value = null
        synchronized(queueLock) {
            pendingBatches.clear()
            _pendingTransfersCount.value = 0
            currentBatchJob?.cancel()
            consumerJob?.cancel()
        }
    }

    fun cancelAndCleanActiveTransfer() {
        activeTransferId?.let { abortedBatchIds.add(it) }
        cancelActiveTransfer()
    }

    fun pasteClipboardInto(
        targetMountId: String,
        targetDirPath: String
    ) {
        val clip = _clipboard.value ?: return
        // Clear clipboard immediately on paste start so items cannot be accidentally double-pasted.
        _clipboard.value = null
        enqueueTransfer(
            items = clip.items,
            targetMountId = targetMountId,
            targetDirPath = targetDirPath,
            isMove = clip.isCut,
            clearClipboardOnSuccess = false,
            restoreClipboardOnPreStartCancel = clip
        )
    }

    fun enqueueTransfer(
        items: List<ExplorerNode>,
        targetMountId: String,
        targetDirPath: String,
        isMove: Boolean,
        clearClipboardOnSuccess: Boolean = false,
        priority: JobPriority = JobPriority.NORMAL,
        restoreClipboardOnPreStartCancel: ExplorerClipboard? = null
    ) {
        if (items.isEmpty()) return
        val transferId = UUID.randomUUID().toString()
        _lastTransferError.value = null
        val prepareText = formatPreparingText(isMove, items.size)
        _activeTransfer.value = ExplorerTransferProgress(
            transferId = transferId,
            isMove = isMove,
            currentItemName = items.first().name,
            completedItems = 0,
            totalItems = items.size,
            currentBytesCopied = 0L,
            currentBytesTotal = 0L,
            targetMountId = targetMountId,
            targetDirPath = targetDirPath,
            stage = TransferStage.PREPARING,
            stageDetailText = prepareText,
            isIndeterminate = true
        )
        _stageEvents.tryEmit(ExplorerTransferStageEvent(transferId, TransferStage.PREPARING, prepareText))

        val queued = QueuedExplorerTransfer(
            transferId = transferId,
            items = items,
            targetMountId = targetMountId,
            targetDirPath = targetDirPath,
            isMove = isMove,
            clearClipboardOnSuccess = clearClipboardOnSuccess,
            priority = priority,
            restoreClipboardOnPreStartCancel = restoreClipboardOnPreStartCancel
        )
        synchronized(queueLock) {
            pendingBatches.addLast(queued)
            _pendingTransfersCount.value = pendingBatches.size
            if (consumerJob?.isActive != true) {
                consumerJob = scope.launch { drainQueuedBatches() }
            }
        }
    }

    private fun formatPreparingText(isMove: Boolean, count: Int): String =
        ExplorerTransferStageFormatter.preparing(context, isMove, count)

    private fun formatStageConnectingText(serverLabel: String): String =
        ExplorerTransferStageFormatter.connecting(context, serverLabel)

    private fun formatStageScanningText(itemsFound: Long, bytesFound: Long): String =
        ExplorerTransferStageFormatter.scanning(context, itemsFound, bytesFound)

    private fun formatStageMovingOnServerText(idx1: Int, total: Int, name: String): String =
        ExplorerTransferStageFormatter.movingOnServer(context, idx1, total, name)

    private fun formatStageServerCopyText(isMove: Boolean, idx1: Int, total: Int, name: String): String =
        ExplorerTransferStageFormatter.serverCopy(context, isMove, idx1, total, name)

    private fun formatStageTransferringText(
        isMove: Boolean, isFallbackStreamingMove: Boolean, idx1: Int, total: Int, name: String, pct: Int, speed: String
    ): String = ExplorerTransferStageFormatter.transferring(context, isMove, isFallbackStreamingMove, idx1, total, name, pct, speed)

    private suspend fun isSameShareFastMoveCandidate(
        sourceNode: ExplorerNode, sourceFs: ExplorerFileSystem, targetFs: ExplorerFileSystem, targetDirPath: String
    ): Boolean = ExplorerTransferStageFormatter.isSameShareFastMoveCandidate(
        sourceNode, sourceFs, targetFs, targetDirPath, remoteStorageCoordinatorProvider
    )

    private suspend fun drainQueuedBatches() {
        while (true) {
            val next = synchronized(queueLock) {
                if (pendingBatches.isEmpty()) {
                    _pendingTransfersCount.value = 0
                    consumerJob = null
                    return
                }
                val head = pendingBatches.removeFirst()
                _pendingTransfersCount.value = pendingBatches.size
                head
            }
            val batchJob = scope.launch {
                val label = if (context != null) {
                    val resId = if (next.isMove) R.plurals.explorer_transfer_move_count else R.plurals.explorer_transfer_copy_count
                    context.resources.getQuantityString(resId, next.items.size, next.items.size)
                } else {
                    "${if (next.isMove) "Move" else "Copy"} ${next.items.size} item(s)"
                }
                val block: suspend () -> Unit = { executeSingleTransferBatch(next) }
                if (scheduler != null && isLocalOrArchiveTransfer(next.items, next.targetMountId)) {
                    scheduler.withDiskIoPermit(priority = next.priority, label = label, block = block)
                } else {
                    block()
                }
            }
            synchronized(queueLock) { currentBatchJob = batchJob }
            batchJob.invokeOnCompletion {
                synchronized(queueLock) {
                    if (currentBatchJob === batchJob) currentBatchJob = null
                }
            }
            batchJob.join()
        }
    }

    private fun isLocalOrArchiveTransfer(items: List<ExplorerNode>, targetMountId: String): Boolean {
        if (mountRegistry.getFileSystem(targetMountId)?.providerType?.isLocal != true) return false
        return items.all { node -> mountRegistry.getFileSystem(node.mountId)?.providerType?.isLocal == true }
    }

    private suspend fun executeSingleTransferBatch(request: QueuedExplorerTransfer) {
        val items = request.items
        val targetMountId = request.targetMountId
        val targetDirPath = request.targetDirPath
        val isMove = request.isMove
        val transferId = request.transferId
        val notifSessionId = "explorer:$transferId"
        activeTransferId = transferId

        val targetFs = mountRegistry.getFileSystem(targetMountId) ?: run {
            activeTransferId = null
            return
        }
        val affectedDirs = java.util.Collections.synchronizedSet(LinkedHashSet<Pair<String, String>>()).apply {
            add(targetMountId to targetDirPath)
        }
        val mutatedLocalPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val failures = java.util.Collections.synchronizedList(mutableListOf<String>())
        val technicalDetailsList = java.util.Collections.synchronizedList(mutableListOf<String>())
        val succeededCount = AtomicInteger(0)
        val skippedCount = AtomicInteger(0)
        var cancelled = false
        var executionStarted = false
        var batchConflictAction: ExplorerConflictAction? = null
        val plans = mutableListOf<ResolvedTransferPlan>()
        val reservedTargetNames = HashSet<String>()
        val totalBatchBytesAtomic = AtomicLong(0L)
        val completedItemsAtomic = AtomicInteger(0)
        val itemBytesMap = ConcurrentHashMap<Int, Long>()
        val planFilesMap = ConcurrentHashMap<Int, Int>()
        val planFoldersMap = ConcurrentHashMap<Int, Int>()
        val anyTruncatedByBudget = java.util.concurrent.atomic.AtomicBoolean(false)

        val coord = remoteStorageCoordinatorProvider?.invoke()
        val smbPauseCloseable = if (isMove && coord != null) {
            val involvedMounts = buildSet {
                add(targetMountId)
                items.forEach { add(it.mountId) }
            }
            val srcPathsByMount = items.groupBy({ it.mountId }, { it.path })
            coord.beginMoveThumbnailPause(involvedMounts, srcPathsByMount)
        } else null

        fun emitStage(
            stage: TransferStage,
            detailText: String,
            currentItemName: String = items.firstOrNull()?.name.orEmpty(),
            doneCount: Int = completedItemsAtomic.get(),
            totalCount: Int = plans.size.takeIf { it > 0 } ?: items.size,
            itemCopied: Long = 0L,
            itemTotal: Long = 0L,
            batchCopied: Long = itemBytesMap.values.sum(),
            batchTotal: Long = totalBatchBytesAtomic.get(),
            permille: Int = 0,
            percent: Int = 0,
            speedBytesPerSec: Long = 0L,
            formattedSpeed: String = "",
            etaSeconds: Long? = null,
            formattedEta: String = "",
            indeterminate: Boolean = stage == TransferStage.PREPARING ||
                stage == TransferStage.CONNECTING_SHARE ||
                stage == TransferStage.CHECKING_SERVER_FAST_PATH ||
                stage == TransferStage.SCANNING_SUBFOLDERS ||
                stage == TransferStage.MOVING_ON_SERVER ||
                stage == TransferStage.FINALIZING_REFRESH
        ) {
            _stageEvents.tryEmit(ExplorerTransferStageEvent(transferId, stage, detailText))
            notificationController?.updateStage(notifSessionId, stage, detailText)
            _activeTransfer.value = ExplorerTransferProgress(
                transferId = transferId,
                isMove = isMove,
                currentItemName = currentItemName,
                completedItems = doneCount,
                totalItems = totalCount,
                currentBytesCopied = itemCopied,
                currentBytesTotal = itemTotal,
                targetMountId = targetMountId,
                targetDirPath = targetDirPath,
                batchBytesCopied = batchCopied,
                batchBytesTotal = maxOf(batchTotal, batchCopied),
                progressPermille = permille,
                progressPercent = percent,
                speedBytesPerSec = speedBytesPerSec,
                formattedSpeed = formattedSpeed,
                etaSeconds = etaSeconds,
                formattedEta = formattedEta,
                stage = stage,
                stageDetailText = detailText,
                isIndeterminate = indeterminate
            )
        }

        try {
            val serverLabel = coord?.serverLabelForMountId(targetMountId)
                ?.takeIf { it.isNotBlank() }
                ?: targetFs.displayName.ifBlank { context?.getString(R.string.transfer_stage_server_fallback_generic) ?: "server" }
            emitStage(TransferStage.CONNECTING_SHARE, formatStageConnectingText(serverLabel))

            // Phase 1: Conflict checks first. Same-share/same-volume moves SKIP recursive byte-summing!
            for ((index, sourceNode) in items.withIndex()) {
                val sourceFs = mountRegistry.getFileSystem(sourceNode.mountId)
                if (sourceFs == null) {
                    failures += context?.getString(R.string.explorer_transfer_source_unmounted, sourceNode.name)
                        ?: "${sourceNode.name}: source storage is no longer mounted."
                    continue
                }
                val candidateDestPath = ExplorerPathUtils.joinPath(targetDirPath, sourceNode.name)
                val sameLocation = sourceFs.mountId == targetMountId &&
                    ExplorerPathUtils.normalizePath(candidateDestPath) == ExplorerPathUtils.normalizePath(sourceNode.path)
                if (sameLocation && isMove) {
                    skippedCount.incrementAndGet()
                    continue
                }
                var targetName = sourceNode.name
                var overwrite = false
                if (sameLocation && !isMove) {
                    targetName = resolveUniqueSiblingName(targetFs, targetDirPath, sourceNode.name, sourceNode.isDirectory, preferCopyLabel = true, reservedNames = reservedTargetNames)
                } else {
                    val existing = runCatching { targetFs.stat(candidateDestPath) }.getOrNull()
                    if (existing != null || targetName in reservedTargetNames) {
                        val promptExisting = existing ?: sourceNode
                        val chosenAction = batchConflictAction ?: run {
                            val deferred = CompletableDeferred<ExplorerConflictDecision>()
                            conflictDeferred = deferred
                            _pendingConflict.value = ExplorerConflictPrompt(
                                sourceNode = sourceNode,
                                existingTarget = promptExisting,
                                remainingCount = (items.size - index - 1).coerceAtLeast(0)
                            )
                            val decision = deferred.await()
                            if (decision.applyToAll) batchConflictAction = decision.action
                            decision.action
                        }
                        when (chosenAction) {
                            ExplorerConflictAction.SKIP -> {
                                skippedCount.incrementAndGet()
                                continue
                            }
                            ExplorerConflictAction.CANCEL_ALL -> {
                                cancelled = true
                                break
                            }
                            ExplorerConflictAction.KEEP_BOTH -> {
                                targetName = resolveUniqueSiblingName(targetFs, targetDirPath, sourceNode.name, sourceNode.isDirectory, preferCopyLabel = false, reservedNames = reservedTargetNames)
                            }
                            ExplorerConflictAction.OVERWRITE -> overwrite = true
                        }
                    }
                }
                reservedTargetNames.add(targetName)
                val sameShareFastMove = isMove && isSameShareFastMoveCandidate(sourceNode, sourceFs, targetFs, targetDirPath)
                val estimatedBytes = when {
                    sameShareFastMove && sourceNode.isDirectory -> 0L
                    sameShareFastMove -> sourceNode.sizeBytes.coerceAtLeast(0L)
                    sourceNode.isDirectory -> {
                        emitStage(
                            TransferStage.SCANNING_SUBFOLDERS,
                            formatStageScanningText(0L, totalBatchBytesAtomic.get()),
                            currentItemName = sourceNode.name
                        )
                        runCatching {
                            ExplorerRecursiveByteScanner.scanWithThrottledProgress(sourceFs, sourceNode) { foundItems, foundBytes ->
                                emitStage(
                                    TransferStage.SCANNING_SUBFOLDERS,
                                    formatStageScanningText(foundItems, totalBatchBytesAtomic.get() + foundBytes),
                                    currentItemName = sourceNode.name
                                )
                            }
                        }.getOrDefault(sourceNode.sizeBytes.coerceAtLeast(0L))
                    }
                    else -> sourceNode.sizeBytes.coerceAtLeast(0L)
                }
                totalBatchBytesAtomic.addAndGet(estimatedBytes)
                plans += ResolvedTransferPlan(
                    sourceNode = sourceNode,
                    sourceFs = sourceFs,
                    targetName = targetName,
                    overwrite = overwrite,
                    estimatedBytes = estimatedBytes,
                    canAttemptSameShareFastMove = sameShareFastMove
                )
            }

            if (cancelled || plans.isEmpty()) return

            executionStarted = true
            val totalBatchBytes = totalBatchBytesAtomic.get()
            notificationController?.startSession(
                sessionId = notifSessionId,
                kind = if (isMove) TransferOperationKind.MOVE else TransferOperationKind.COPY,
                initialFileName = plans.first().sourceNode.name,
                totalItems = plans.size,
                totalBytes = totalBatchBytes,
                batchId = transferId,
                sourceUri = plans.first().sourceNode.uriString,
                destTarget = "$targetMountId:$targetDirPath",
                onCancel = { cancelAndCleanActiveTransfer() }
            )

            val currentPlanStageRef = java.util.concurrent.atomic.AtomicReference(
                if (plans.first().canAttemptSameShareFastMove) TransferStage.MOVING_ON_SERVER else TransferStage.TRANSFERRING_BYTES
            )
            val currentPlanFallbackStreamingRef = java.util.concurrent.atomic.AtomicBoolean(false)

            fun emitProgress(
                itemName: String,
                currentItemCopied: Long,
                currentItemTotal: Long,
                isFileBoundary: Boolean,
                stageOverride: TransferStage? = null,
                detailOverride: String? = null
            ) {
                val sumBytes = itemBytesMap.values.sum()
                val doneCount = completedItemsAtomic.get()
                val stage = stageOverride ?: currentPlanStageRef.get()
                val snap = notificationController?.updateProgress(
                    sessionId = notifSessionId,
                    bytesTransferred = sumBytes,
                    totalBytes = maxOf(totalBatchBytes, sumBytes),
                    currentFileName = itemName,
                    currentItemIndex = (doneCount + 1).coerceAtMost(plans.size),
                    totalItems = plans.size,
                    isFileBoundary = isFileBoundary
                )
                if (snap != null || isFileBoundary || stageOverride != null || notificationController == null) {
                    val permille = snap?.progressPermille ?: if (totalBatchBytes > 0L) {
                        ((sumBytes.toDouble() / totalBatchBytes.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
                    } else 0
                    val percent = snap?.progressPercent ?: (permille / 10)
                    val speedText = snap?.formattedSpeed.orEmpty()
                    val detail = detailOverride ?: when (stage) {
                        TransferStage.MOVING_ON_SERVER -> formatStageMovingOnServerText((doneCount + 1).coerceAtMost(plans.size), plans.size, itemName)
                        TransferStage.SERVER_SIDE_COPYING -> formatStageServerCopyText(isMove, (doneCount + 1).coerceAtMost(plans.size), plans.size, itemName)
                        else -> formatStageTransferringText(
                            isMove = isMove,
                            isFallbackStreamingMove = currentPlanFallbackStreamingRef.get(),
                            idx1 = (doneCount + 1).coerceAtMost(plans.size),
                            total = plans.size,
                            name = itemName,
                            pct = percent,
                            speed = speedText
                        )
                    }
                    emitStage(
                        stage = stage,
                        detailText = detail,
                        currentItemName = itemName,
                        doneCount = doneCount,
                        totalCount = plans.size,
                        itemCopied = currentItemCopied,
                        itemTotal = currentItemTotal,
                        batchCopied = sumBytes,
                        batchTotal = maxOf(totalBatchBytes, sumBytes),
                        permille = permille,
                        percent = percent,
                        speedBytesPerSec = snap?.speedBytesPerSec ?: 0L,
                        formattedSpeed = speedText,
                        etaSeconds = snap?.etaSeconds,
                        formattedEta = snap?.formattedEta.orEmpty(),
                        indeterminate = stage == TransferStage.MOVING_ON_SERVER || (totalBatchBytes <= 0L && stage != TransferStage.COMPLETED)
                    )
                }
            }

            if (plans.first().canAttemptSameShareFastMove) {
                emitProgress(
                    plans.first().sourceNode.name, 0L, plans.first().estimatedBytes,
                    isFileBoundary = true,
                    stageOverride = TransferStage.MOVING_ON_SERVER,
                    detailOverride = formatStageMovingOnServerText(1, plans.size, plans.first().sourceNode.name)
                )
            } else {
                emitProgress(plans.first().sourceNode.name, 0L, plans.first().estimatedBytes, isFileBoundary = true)
            }

            // Phase 2: Adaptive batch execution (server fast-path first; 4 small / 2 large workers).
            val targetProvider = targetFs.providerType
            ExplorerBatchTransferEngine.runAdaptiveBatch(
                items = plans,
                sizeOf = { it.estimatedBytes }
            ) { planIndex, plan ->
                val src = plan.sourceNode
                val itemDir = if (targetProvider.isLocal && !plan.sourceFs.providerType.isLocal) {
                    TransferRecordDirection.DOWNLOAD
                } else {
                    TransferRecordDirection.UPLOAD
                }
                val protocolLabel = if (itemDir == TransferRecordDirection.DOWNLOAD) {
                    plan.sourceFs.providerType.name
                } else {
                    targetProvider.name
                }
                val trackedEntity = unifiedTransferRegistry?.ledger?.getOrCreateTransfer(
                    explicitTransferId = "$transferId:$planIndex",
                    batchId = transferId,
                    direction = itemDir,
                    mechanism = TransferMechanism.FILE_BROWSER,
                    protocolLabel = protocolLabel,
                    serverId = if (itemDir == TransferRecordDirection.DOWNLOAD) plan.sourceFs.mountId else targetMountId,
                    title = plan.targetName,
                    sourceUri = src.uriString,
                    destParentUri = "$targetMountId:$targetDirPath",
                    destDisplayName = plan.targetName,
                    totalBytes = plan.estimatedBytes,
                    isMoveDeleteSource = isMove
                )
                val reg = unifiedTransferRegistry
                trackedEntity?.let { reg?.ledger?.markActive(it.transferId) }
                runCatching {
                    val serverResult = if (isMove) {
                        val stageForPlan = if (plan.canAttemptSameShareFastMove) TransferStage.MOVING_ON_SERVER else TransferStage.SERVER_SIDE_COPYING
                        currentPlanStageRef.set(stageForPlan)
                        currentPlanFallbackStreamingRef.set(false)
                        val fastDetail = if (plan.canAttemptSameShareFastMove) {
                            formatStageMovingOnServerText((planIndex + 1).coerceAtMost(plans.size), plans.size, src.name)
                        } else {
                            formatStageServerCopyText(true, (planIndex + 1).coerceAtMost(plans.size), plans.size, src.name)
                        }
                        emitProgress(src.name, 0L, plan.estimatedBytes, isFileBoundary = true, stageOverride = stageForPlan, detailOverride = fastDetail)
                        trackedEntity?.let { e ->
                            reg?.updateLiveProgress(e.transferId, 0L, plan.estimatedBytes, state = ResumableTransferState.ACTIVE, stage = stageForPlan, stageDetailText = fastDetail)
                        }
                        targetFs.moveOnServerWithStats(
                            plan.sourceFs, src.path, targetDirPath, plan.targetName, plan.overwrite,
                            sourceIsDirectory = src.isDirectory,
                            sourceSizeBytesHint = plan.estimatedBytes
                        ) { filesDone, foldersDone, bytesDone, currentName ->
                            if (filesDone > 0) planFilesMap[planIndex] = filesDone
                            if (foldersDone > 0) planFoldersMap[planIndex] = foldersDone
                            if (bytesDone > 0L) itemBytesMap[planIndex] = bytesDone
                            val itemTotal = maxOf(plan.estimatedBytes, bytesDone)
                            val detail = if (plan.canAttemptSameShareFastMove) {
                                formatStageMovingOnServerText((planIndex + 1).coerceAtMost(plans.size), plans.size, currentName.ifBlank { src.name })
                            } else {
                                formatStageServerCopyText(true, (planIndex + 1).coerceAtMost(plans.size), plans.size, currentName.ifBlank { src.name })
                            }
                            trackedEntity?.let { e ->
                                reg?.updateLiveProgress(e.transferId, bytesDone, itemTotal, state = ResumableTransferState.ACTIVE, stage = stageForPlan, stageDetailText = detail)
                            }
                            emitProgress(currentName.ifBlank { src.name }, bytesDone, itemTotal, isFileBoundary = false, stageOverride = stageForPlan, detailOverride = detail)
                        }
                    } else {
                        currentPlanStageRef.set(TransferStage.SERVER_SIDE_COPYING)
                        currentPlanFallbackStreamingRef.set(false)
                        targetFs.copyOnServerWithStats(
                            plan.sourceFs, src.path, targetDirPath, plan.targetName, plan.overwrite,
                            sourceIsDirectory = src.isDirectory,
                            sourceSizeBytesHint = plan.estimatedBytes
                        ) { filesDone, foldersDone, bytesDone, currentName ->
                            if (filesDone > 0) planFilesMap[planIndex] = filesDone
                            if (foldersDone > 0) planFoldersMap[planIndex] = foldersDone
                            itemBytesMap[planIndex] = bytesDone.coerceAtLeast(0L)
                            val itemTotal = maxOf(plan.estimatedBytes, bytesDone)
                            val detail = formatStageServerCopyText(false, (planIndex + 1).coerceAtMost(plans.size), plans.size, currentName.ifBlank { src.name })
                            trackedEntity?.let { e ->
                                reg?.updateLiveProgress(e.transferId, bytesDone, itemTotal, state = ResumableTransferState.ACTIVE, stage = TransferStage.SERVER_SIDE_COPYING, stageDetailText = detail)
                            }
                            emitProgress(currentName.ifBlank { src.name }, bytesDone, itemTotal, isFileBoundary = false, stageOverride = TransferStage.SERVER_SIDE_COPYING, detailOverride = detail)
                        }
                    }
                    val serverFastPath = if (serverResult.supported) serverResult.node else null
                    if (serverFastPath == null) {
                        currentPlanStageRef.set(TransferStage.TRANSFERRING_BYTES)
                        currentPlanFallbackStreamingRef.set(isMove)
                        emitProgress(src.name, 0L, plan.estimatedBytes, isFileBoundary = true, stageOverride = TransferStage.TRANSFERRING_BYTES)
                    }
                    val delegatedLocalNode = if (serverFastPath == null &&
                        !src.isDirectory &&
                        !plan.overwrite &&
                        plan.sourceFs is LocalDirectFileSystem &&
                        targetFs is LocalDirectFileSystem
                    ) {
                        val ftm = fileTransferManagerProvider?.invoke()
                        if (ftm != null) {
                            val localSrcFile = plan.sourceFs.resolvePhysicalFile(src.path)
                            val localDstDir = targetFs.resolvePhysicalFile(targetDirPath)
                            val mediaItem = GalleryMediaItem(
                                id = src.uriString,
                                mediaStoreId = null,
                                uri = localFileUriResolver(localSrcFile),
                                displayName = src.name,
                                mimeType = src.mimeType.ifBlank { "application/octet-stream" },
                                extension = src.extension,
                                sizeBytes = plan.estimatedBytes,
                                width = 0,
                                height = 0,
                                durationMs = 0L,
                                dateModifiedSec = src.lastModifiedMs / 1000L,
                                dateTakenMs = src.lastModifiedMs,
                                bucketId = plan.sourceFs.mountId,
                                bucketName = plan.sourceFs.displayName,
                                relativePath = targetDirPath,
                                isVideo = src.mimeType.startsWith("video/"),
                                isHiddenFile = src.isHidden
                            )
                            val copyResult = ftm.copyItemsToDestination(
                                items = listOf(mediaItem),
                                destination = TransferDestination.LocalDirectory(localDstDir),
                                parentNotificationSessionId = notifSessionId,
                                manageSystemNotification = false,
                                batchIdOverride = transferId,
                                recordInTransferRegistry = false,
                                targetFileNameOverride = plan.targetName,
                                onProgressBytes = { copied, total, _ ->
                                    itemBytesMap[planIndex] = copied.coerceAtLeast(0L)
                                    trackedEntity?.let { e ->
                                        reg?.updateLiveProgress(e.transferId, copied, total, state = ResumableTransferState.ACTIVE)
                                    }
                                    emitProgress(src.name, copied, total, isFileBoundary = false)
                                }
                            )
                            if (copyResult.copiedUris.isEmpty()) {
                                if (transferId in abortedBatchIds) throw CancellationException("Explorer delegated copy cancelled")
                                val msg = copyResult.failures.firstOrNull()?.second ?: "Delegated copy failed"
                                throw java.io.IOException(msg)
                            }
                            if (isMove) runCatching { plan.sourceFs.delete(src.path, recursive = false) }
                            val destVirtual = ExplorerPathUtils.joinPath(targetDirPath, plan.targetName)
                            targetFs.stat(destVirtual)
                        } else null
                    } else null
                    val resumableNode = if (serverFastPath == null && delegatedLocalNode == null && trackedEntity != null && reg != null) {
                        ExplorerResumableTransferBridge.tryResumableSingleFileTransfer(
                            sourceFs = plan.sourceFs,
                            sourceNode = src,
                            targetFs = targetFs,
                            targetDirPath = targetDirPath,
                            targetName = plan.targetName,
                            isMove = isMove,
                            overwrite = plan.overwrite,
                            registry = reg,
                            trackedEntity = trackedEntity,
                            isCancelled = { currentBatchJob?.isCancelled == true },
                            notificationController = notificationController,
                            notificationSessionId = notifSessionId,
                            onProgress = { copied, total ->
                                itemBytesMap[planIndex] = copied.coerceAtLeast(0L)
                                emitProgress(src.name, copied, total, isFileBoundary = false)
                            }
                        )
                    } else null
                    val created = serverFastPath ?: delegatedLocalNode ?: resumableNode ?: targetFs.copyMoveStream(
                        sourceFs = plan.sourceFs,
                        sourcePath = src.path,
                        targetParentPath = targetDirPath,
                        targetName = plan.targetName,
                        move = isMove,
                        overwrite = plan.overwrite,
                        onProgress = { copied, total ->
                            itemBytesMap[planIndex] = copied.coerceAtLeast(0L)
                            trackedEntity?.let { e ->
                                reg?.updateLiveProgress(e.transferId, copied, total, state = ResumableTransferState.ACTIVE)
                            }
                            emitProgress(src.name, copied, total, isFileBoundary = false)
                        }
                    )
                    val effectiveItemBytes: Long
                    val itemCompletionLabel: String?
                    if (serverFastPath != null) {
                        val st = serverResult.stats
                        val effFiles = if (st.hasWork) st.filesProcessed else if (created.isDirectory) 0 else 1
                        val effFolders = if (st.hasWork) st.foldersProcessed else if (created.isDirectory) 1 else 0
                        effectiveItemBytes = maxOf(
                            st.logicalBytesProcessed,
                            plan.estimatedBytes,
                            if (!created.isDirectory) created.sizeBytes else 0L
                        ).coerceAtLeast(0L)
                        if (effectiveItemBytes > plan.estimatedBytes) {
                            totalBatchBytesAtomic.addAndGet(effectiveItemBytes - plan.estimatedBytes)
                        }
                        planFilesMap[planIndex] = effFiles
                        planFoldersMap[planIndex] = effFolders
                        itemBytesMap[planIndex] = effectiveItemBytes
                        if (st.countTruncatedByBudget) anyTruncatedByBudget.set(true)
                        itemCompletionLabel = if (effFolders > 0 || st.countTruncatedByBudget || effectiveItemBytes == 0L) {
                            ExplorerTransferStageFormatter.formatCompletionSummary(
                                context = context, isMove = isMove,
                                filesProcessed = effFiles, foldersProcessed = effFolders,
                                logicalBytesProcessed = effectiveItemBytes,
                                countTruncatedByBudget = st.countTruncatedByBudget,
                                fallbackItemCount = 1
                            )
                        } else null
                    } else {
                        val effFiles = if (src.isDirectory) maxOf(planFilesMap[planIndex] ?: 0, 0) else 1
                        val effFolders = if (src.isDirectory) 1 else 0
                        effectiveItemBytes = maxOf(itemBytesMap[planIndex] ?: 0L, plan.estimatedBytes, created.sizeBytes).coerceAtLeast(0L)
                        planFilesMap[planIndex] = effFiles
                        planFoldersMap[planIndex] = effFolders
                        itemBytesMap[planIndex] = effectiveItemBytes
                        itemCompletionLabel = if (src.isDirectory && effectiveItemBytes == 0L) {
                            ExplorerTransferStageFormatter.formatCompletionSummary(context, isMove, effFiles, effFolders, 0L, false, 1)
                        } else null
                    }
                    trackedEntity?.let { e ->
                        reg?.clearLiveProgress(e.transferId)
                        reg?.ledger?.markCompleted(e.transferId, effectiveItemBytes, created.uriString, completionSummaryLabel = itemCompletionLabel)
                    }
                    succeededCount.incrementAndGet()
                    completedItemsAtomic.incrementAndGet()
                    if (targetFs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                        mutatedLocalPaths += created.path
                    }
                    if (isMove) {
                        val srcParent = ExplorerPathUtils.parentPath(src.path, plan.sourceFs.rootPath) ?: plan.sourceFs.rootPath
                        affectedDirs += src.mountId to srcParent
                        _movedItemEvents.tryEmit(
                            ExplorerMovedItemEvent(
                                sourceMountId = src.mountId,
                                sourcePath = src.path,
                                sourceParentPath = srcParent,
                                sourceName = src.name,
                                isDirectory = src.isDirectory,
                                destMountId = targetMountId,
                                destParentPath = targetDirPath,
                                destNode = created
                            )
                        )
                        if (plan.sourceFs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
                            mutatedLocalPaths += src.path
                        }
                    }
                    emitProgress(src.name, plan.estimatedBytes, plan.estimatedBytes, isFileBoundary = true)
                }.onFailure { err ->
                    if (err is CancellationException) {
                        val wasAborted = transferId in abortedBatchIds
                        trackedEntity?.let { e ->
                            unifiedTransferRegistry.clearLiveProgress(e.transferId)
                            if (wasAborted) {
                                unifiedTransferRegistry.ledger.cancelAndDeletePartial(e.transferId)
                            } else {
                                unifiedTransferRegistry.ledger.flushCheckpointOnStopOrDisconnect(
                                    e.transferId, itemBytesMap[planIndex] ?: 0L, plan.estimatedBytes,
                                    newState = ResumableTransferState.PAUSED_USER,
                                    delayReason = TransferDelayReason.PAUSED_BY_USER
                                )
                            }
                        }
                        if (wasAborted && targetFs is LocalDirectFileSystem) {
                            runCatching {
                                val localDir = targetFs.resolvePhysicalFile(targetDirPath)
                                val partFile = File(
                                    localDir,
                                    com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger.hiddenPartFileName(plan.targetName)
                                )
                                if (partFile.exists()) partFile.delete()
                            }
                        }
                        throw err
                    }
                    completedItemsAtomic.incrementAndGet()
                    trackedEntity?.let { e ->
                        unifiedTransferRegistry.clearLiveProgress(e.transferId)
                        val delayReason = when {
                            UnifiedTransferRegistry.isLocalNetworkPermissionError(err) ->
                                TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED
                            UnifiedTransferRegistry.isAuthRejectionError(err) ->
                                TransferDelayReason.AUTH_OR_LOCKOUT_GUARD
                            else -> null
                        }
                        unifiedTransferRegistry.ledger.markFailed(
                            e.transferId,
                            com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity.describeForLedger(err, "copy"),
                            delayReason = delayReason
                        )
                    }
                    val mappedRaw = context?.let { UserFriendlyErrorMapper.map(err).asString(it) }
                        ?: (err.message ?: err.javaClass.simpleName)
                    val mapped = com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity
                        .appendStageTagIfAbsent(mappedRaw, err, "copy")
                    failures += "${src.name}: $mapped"
                    technicalDetailsList += UserFriendlyErrorMapper.formatRedactedTechnicalDetails(
                        throwable = err,
                        defaultStage = if (isMove) "moveOnServer" else "copy"
                    )
                }
            }
        } catch (_: CancellationException) {
            cancelled = true
        } finally {
            runCatching { smbPauseCloseable?.close() }
            if (activeTransferId == transferId) activeTransferId = null
            abortedBatchIds.remove(transferId)
            conflictDeferred = null
            _pendingConflict.value = null

            val succeeded = succeededCount.get()
            val skipped = skippedCount.get()
            val failureList = failures.toList()
            val totalDoneBytes = itemBytesMap.values.sum()
            val totalFilesProcessed = planFilesMap.values.sum()
            val totalFoldersProcessed = planFoldersMap.values.sum()
            val truncatedByBudget = anyTruncatedByBudget.get()

            val finalizingText = context?.getString(R.string.transfer_stage_finalizing_refresh) ?: "Updating folder view…"
            if (!cancelled && (succeeded > 0 || failureList.isNotEmpty())) {
                _stageEvents.tryEmit(ExplorerTransferStageEvent(transferId, TransferStage.FINALIZING_REFRESH, finalizingText))
                notificationController?.updateStage(notifSessionId, TransferStage.FINALIZING_REFRESH, finalizingText)
            }

            if (cancelled && !executionStarted && request.restoreClipboardOnPreStartCancel != null) {
                _clipboard.value = request.restoreClipboardOnPreStartCancel
            } else if (request.clearClipboardOnSuccess && succeeded > 0 && !cancelled) {
                _clipboard.value = null
            }
            if (mutatedLocalPaths.isNotEmpty()) runCatching { onLocalPathsMutated(mutatedLocalPaths.toList()) }
            runCatching { mountRegistry.refreshQuotas() }
            val summary = ExplorerTransferSummary(
                succeededCount = succeeded,
                skippedCount = skipped,
                failedMessages = failureList,
                isMove = isMove,
                wasCancelled = cancelled,
                filesProcessed = totalFilesProcessed,
                foldersProcessed = totalFoldersProcessed,
                logicalBytesProcessed = totalDoneBytes,
                countTruncatedByBudget = truncatedByBudget
            )
            _transferEvents.tryEmit(ExplorerTransferCompletionEvent(affectedDirs.toSet(), summary))
            onTransferCompleted(affectedDirs.toSet(), summary)

            if (cancelled) {
                notificationController?.cancelTransferSession(notifSessionId)
            } else if (failureList.isNotEmpty() && succeeded == 0) {
                val firstErr = failureList.first()
                _stageEvents.tryEmit(ExplorerTransferStageEvent(transferId, TransferStage.FAILED, firstErr))
                _lastTransferError.value = ExplorerTransferErrorStripState(
                    titleText = com.danielsapps.suite1337.core.ui.UiText.StringResource(
                        R.string.transfer_stage_failed_title,
                        firstErr
                    ),
                    technicalDetails = technicalDetailsList.joinToString("\n---\n").ifBlank { firstErr }
                )
                notificationController?.failSession(notifSessionId, fallbackMessage = firstErr)
            } else {
                val completedText = ExplorerTransferStageFormatter.formatCompletionSummary(
                    context = context,
                    isMove = isMove,
                    filesProcessed = totalFilesProcessed,
                    foldersProcessed = totalFoldersProcessed,
                    logicalBytesProcessed = totalDoneBytes,
                    countTruncatedByBudget = truncatedByBudget,
                    fallbackItemCount = succeeded
                )
                _stageEvents.tryEmit(ExplorerTransferStageEvent(transferId, TransferStage.COMPLETED, completedText))
                notificationController?.completeSession(
                    sessionId = notifSessionId,
                    finalBytes = totalDoneBytes,
                    succeededCount = succeeded,
                    filesProcessed = totalFilesProcessed,
                    foldersProcessed = totalFoldersProcessed,
                    countTruncatedByBudget = truncatedByBudget,
                    summaryBodyOverride = completedText
                )
            }
            _activeTransfer.value = null
        }
    }

    suspend fun awaitIdleForTest() {
        while (true) {
            val (consumer, batch) = synchronized(queueLock) { consumerJob to currentBatchJob }
            val pending = when {
                batch != null && !batch.isCompleted -> batch
                consumer != null && !consumer.isCompleted -> consumer
                else -> null
            } ?: break
            pending.join()
        }
    }

    companion object {
        suspend fun resolveUniqueSiblingName(
            fs: ExplorerFileSystem,
            parentPath: String,
            originalName: String,
            isDirectory: Boolean,
            preferCopyLabel: Boolean = false,
            reservedNames: Set<String> = emptySet()
        ): String {
            val (stem, ext) = ExplorerPathUtils.splitStemAndExtension(originalName, isDirectory)
            var index = if (preferCopyLabel) 0 else 1
            while (true) {
                val suffix = when {
                    preferCopyLabel && index == 0 -> " (Copy)"
                    preferCopyLabel -> " (Copy ${index + 1})"
                    else -> " ($index)"
                }
                val candidate = if (ext.isBlank()) {
                    "$stem$suffix"
                } else {
                    "$stem$suffix.$ext"
                }
                val path = ExplorerPathUtils.joinPath(parentPath, candidate)
                if (candidate !in reservedNames && runCatching { fs.stat(path) }.getOrNull() == null) {
                    return candidate
                }
                index++
            }
        }
    }
}
