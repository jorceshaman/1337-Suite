package com.danielsapps.suite1337.core.gallery

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.danielsapps.suite1337.core.explorer.ExplorerBatchTransferEngine
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.transfer.TransferOperationKind
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import com.danielsapps.suite1337.core.remote.transfer.TransferStage
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface TransferDestination {
    val displayLabel: String

    data class LocalDirectory(
        val directory: File,
        val displayName: String = directory.name.ifBlank { directory.absolutePath }
    ) : TransferDestination {
        override val displayLabel: String get() = displayName
    }

    data class SafTreeDirectory(
        val treeOrDocUri: Uri,
        val displayName: String
    ) : TransferDestination {
        override val displayLabel: String get() = displayName
    }

    data class ExplorerMountDirectory(
        val mountId: String,
        val remotePath: String,
        val displayName: String
    ) : TransferDestination {
        override val displayLabel: String get() = displayName
    }
}

class FileTransferManager internal constructor(
    private val nullableContext: Context?,
    private val fallbackOps: GalleryFileOperations?,
    private val mountRegistryProvider: (() -> MountRegistry)?,
    private val uriMigrationCoordinatorProvider: (() -> MediaUriMigrationCoordinator)?,
    private val onEvictStaleUri: ((Uri, String?) -> Unit)?,
    private val onRefreshHiddenMedia: (() -> Unit)?,
    private val notificationController: TransferProgressNotificationController?,
    private val unifiedTransferRegistry: UnifiedTransferRegistry?,
    localFileUriResolver: (File) -> Uri
) {
    constructor(
        context: Context,
        fallbackOps: GalleryFileOperations = GalleryFileOperations(context),
        mountRegistryProvider: (() -> MountRegistry)? = null,
        uriMigrationCoordinatorProvider: (() -> MediaUriMigrationCoordinator)? = null,
        onEvictStaleUri: ((Uri, String?) -> Unit)? = null,
        onRefreshHiddenMedia: (() -> Unit)? = null,
        notificationController: TransferProgressNotificationController? = null,
        unifiedTransferRegistry: UnifiedTransferRegistry? = null
    ) : this(
        nullableContext = context,
        fallbackOps = fallbackOps,
        mountRegistryProvider = mountRegistryProvider,
        uriMigrationCoordinatorProvider = uriMigrationCoordinatorProvider,
        onEvictStaleUri = onEvictStaleUri,
        onRefreshHiddenMedia = onRefreshHiddenMedia,
        notificationController = notificationController,
        unifiedTransferRegistry = unifiedTransferRegistry,
        localFileUriResolver = { Uri.fromFile(it) }
    )

    private val context: Context
        get() = nullableContext ?: throw IllegalStateException("Android context unavailable in local-only test mode.")

    private val writers = FileTransferDestinationWriters(
        context = nullableContext,
        mountRegistryProvider = mountRegistryProvider,
        notificationController = notificationController,
        localFileUriResolver = localFileUriResolver
    )
    private val pendingMoveUriMigrations = ConcurrentHashMap<String, String>()
    private val activeCancellationFlag = ConcurrentHashMap<String, AtomicBoolean>()

    suspend fun copyItemsToAlbum(
        items: List<GalleryMediaItem>,
        albumName: String,
        parentNotificationSessionId: String? = null,
        manageSystemNotification: Boolean = parentNotificationSessionId == null,
        batchIdOverride: String? = null,
        recordInTransferRegistry: Boolean = parentNotificationSessionId == null,
        onProgressBytes: ((bytesTransferred: Long, totalBytes: Long, currentFileName: String) -> Unit)? = null
    ): CopyTransferResult {
        val sanitized = delegateOps().sanitizeAlbumName(albumName)
        val defaultParent = when {
            items.isNotEmpty() && items.all { it.isVideo } -> Environment.DIRECTORY_MOVIES
            items.isNotEmpty() && items.all { it.isAudio } -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_PICTURES
        }
        return copyItemsToDestination(
            items = items,
            destination = TransferDestination.LocalDirectory(File(Environment.getExternalStorageDirectory(), "$defaultParent/$sanitized"), sanitized),
            parentNotificationSessionId = parentNotificationSessionId,
            manageSystemNotification = manageSystemNotification,
            batchIdOverride = batchIdOverride,
            recordInTransferRegistry = recordInTransferRegistry,
            onProgressBytes = onProgressBytes
        )
    }

    suspend fun moveItemsToAlbum(
        items: List<GalleryMediaItem>,
        albumName: String,
        parentNotificationSessionId: String? = null,
        manageSystemNotification: Boolean = parentNotificationSessionId == null,
        batchIdOverride: String? = null,
        recordInTransferRegistry: Boolean = parentNotificationSessionId == null,
        onProgressBytes: ((bytesTransferred: Long, totalBytes: Long, currentFileName: String) -> Unit)? = null
    ): MoveTransferResult {
        val sanitized = delegateOps().sanitizeAlbumName(albumName)
        val defaultParent = when {
            items.isNotEmpty() && items.all { it.isVideo } -> Environment.DIRECTORY_MOVIES
            items.isNotEmpty() && items.all { it.isAudio } -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_PICTURES
        }
        return moveItemsToDestination(
            items = items,
            destination = TransferDestination.LocalDirectory(File(Environment.getExternalStorageDirectory(), "$defaultParent/$sanitized"), sanitized),
            parentNotificationSessionId = parentNotificationSessionId,
            manageSystemNotification = manageSystemNotification,
            batchIdOverride = batchIdOverride,
            recordInTransferRegistry = recordInTransferRegistry,
            onProgressBytes = onProgressBytes
        )
    }

    suspend fun copyItemsToDestination(
        items: List<GalleryMediaItem>,
        destination: TransferDestination,
        parentNotificationSessionId: String? = null,
        manageSystemNotification: Boolean = parentNotificationSessionId == null,
        batchIdOverride: String? = null,
        recordInTransferRegistry: Boolean = parentNotificationSessionId == null,
        targetFileNameOverride: String? = null,
        onProgressBytes: ((bytesTransferred: Long, totalBytes: Long, currentFileName: String) -> Unit)? = null
    ): CopyTransferResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext CopyTransferResult(emptyList(), emptyList(), emptyList())
        val effectiveSessionId = parentNotificationSessionId?.takeIf { it.isNotBlank() } ?: "gallery:${UUID.randomUUID()}"
        val ownsNotification = manageSystemNotification && parentNotificationSessionId.isNullOrBlank()
        val cancelKey = "gallery_copy_${UUID.randomUUID()}"
        val cancelFlag = AtomicBoolean(false)
        activeCancellationFlag[cancelKey] = cancelFlag
        val totalBatchBytes = items.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val itemBytes = ConcurrentHashMap<Int, Long>()
        val completedCount = AtomicInteger(0)
        val copiedUris = java.util.Collections.synchronizedList(mutableListOf<Uri>())
        val succeededItems = java.util.Collections.synchronizedList(mutableListOf<GalleryMediaItem>())
        val failures = java.util.Collections.synchronizedList(mutableListOf<Pair<GalleryMediaItem, String>>())
        val touchedHiddenLocal = AtomicBoolean(false)

        val recordDir = if (destination is TransferDestination.ExplorerMountDirectory) {
            TransferRecordDirection.UPLOAD
        } else {
            TransferRecordDirection.DOWNLOAD
        }
        val ledgerRow = if (recordInTransferRegistry) {
            unifiedTransferRegistry?.ledger?.getOrCreateTransfer(
                explicitTransferId = effectiveSessionId,
                batchId = batchIdOverride ?: effectiveSessionId,
                direction = recordDir,
                mechanism = TransferMechanism.GALLERY_EXPORT,
                protocolLabel = destination.javaClass.simpleName,
                title = if (items.size == 1) items.first().displayName else "${items.size} items -> ${destination.displayLabel}",
                sourceUri = items.first().uri.toString(),
                destParentUri = destination.displayLabel,
                destDisplayName = items.first().displayName,
                totalBytes = totalBatchBytes
            )
        } else null
        ledgerRow?.let { unifiedTransferRegistry?.ledger?.markActive(it.transferId) }

        if (ownsNotification) {
            notificationController?.startSession(
                sessionId = effectiveSessionId,
                kind = TransferOperationKind.COPY,
                initialFileName = items.first().displayName,
                totalItems = items.size,
                totalBytes = totalBatchBytes,
                mechanismBadge = TransferMechanism.GALLERY_EXPORT.label,
                batchId = batchIdOverride ?: effectiveSessionId,
                sourceUri = items.first().uri.toString(),
                destTarget = destinationTargetKey(destination),
                onCancel = { cancelFlag.set(true) }
            )
            notificationController?.updateStage(effectiveSessionId, TransferStage.PREPARING, items.first().displayName)
            notificationController?.updateStage(effectiveSessionId, TransferStage.TRANSFERRING_BYTES, items.first().displayName)
        } else {
            notificationController?.registerCancelListener(effectiveSessionId, cancelKey) { cancelFlag.set(true) }
        }
        try {
            ExplorerBatchTransferEngine.runAdaptiveBatch(items = items, sizeOf = { it.sizeBytes }) { idx, item ->
                if (cancelFlag.get()) throw CancellationException("Gallery copy cancelled")
                try {
                    val onItemBytes: (Long) -> Unit = { copied ->
                        itemBytes[idx] = copied
                        val sum = itemBytes.values.sum()
                        val effTotal = maxOf(totalBatchBytes, sum)
                        ledgerRow?.let { unifiedTransferRegistry?.updateLiveProgress(it.transferId, sum, effTotal, state = ResumableTransferState.ACTIVE) }
                        if (onProgressBytes != null) {
                            onProgressBytes(sum, effTotal, item.displayName)
                        } else if (ownsNotification || !parentNotificationSessionId.isNullOrBlank()) {
                            notificationController?.updateProgress(
                                effectiveSessionId, sum, effTotal, item.displayName,
                                (completedCount.get() + 1).coerceAtMost(items.size), items.size
                            )
                        }
                    }
                    val nameOverride = if (items.size == 1) targetFileNameOverride else null
                    val created = writers.dispatchCopySingleItem(item, destination, effectiveSessionId, cancelFlag, touchedHiddenLocal, nameOverride, onItemBytes)
                    if (item.sizeBytes > 0L) itemBytes[idx] = item.sizeBytes
                    copiedUris.add(created)
                    succeededItems.add(item)
                    val done = completedCount.incrementAndGet()
                    val sum = itemBytes.values.sum()
                    val effTotal = maxOf(totalBatchBytes, sum)
                    if (onProgressBytes != null) {
                        onProgressBytes(sum, effTotal, item.displayName)
                    } else if (ownsNotification || !parentNotificationSessionId.isNullOrBlank()) {
                        notificationController?.updateProgress(
                            effectiveSessionId, sum, effTotal, item.displayName,
                            done.coerceAtMost(items.size), items.size, isFileBoundary = true
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    completedCount.incrementAndGet()
                    failures.add(item to (t.message ?: t.javaClass.simpleName))
                }
            }
            if (touchedHiddenLocal.get()) onRefreshHiddenMedia?.invoke()
            val doneBytes = itemBytes.values.sum()
            ledgerRow?.let { unifiedTransferRegistry?.clearLiveProgress(it.transferId) }
            if (cancelFlag.get()) {
                ledgerRow?.let { unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(it.transferId, doneBytes, totalBatchBytes, newState = ResumableTransferState.PAUSED_USER, delayReason = TransferDelayReason.PAUSED_BY_USER) }
                if (ownsNotification) notificationController?.cancelTransferSession(effectiveSessionId)
            } else if (failures.isNotEmpty() && succeededItems.isEmpty()) {
                ledgerRow?.let { unifiedTransferRegistry?.ledger?.markFailed(it.transferId, failures.first().second) }
                if (ownsNotification) notificationController?.failSession(effectiveSessionId, fallbackMessage = failures.first().second)
            } else {
                ledgerRow?.let { unifiedTransferRegistry?.ledger?.markCompleted(it.transferId, doneBytes) }
                if (ownsNotification) notificationController?.completeSession(effectiveSessionId, doneBytes, succeededItems.size)
            }
            CopyTransferResult(copiedUris.toList(), succeededItems.toList(), failures.toList())
        } catch (ce: CancellationException) {
            ledgerRow?.let {
                unifiedTransferRegistry?.clearLiveProgress(it.transferId)
                unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(it.transferId, itemBytes.values.sum(), totalBatchBytes, newState = ResumableTransferState.PAUSED_USER, delayReason = TransferDelayReason.PAUSED_BY_USER)
            }
            if (ownsNotification) notificationController?.cancelTransferSession(effectiveSessionId)
            throw ce
        } finally {
            if (!ownsNotification) notificationController?.unregisterCancelListener(effectiveSessionId, cancelKey)
            activeCancellationFlag.remove(cancelKey)
        }
    }

    suspend fun moveItemsToDestination(
        items: List<GalleryMediaItem>,
        destination: TransferDestination,
        parentNotificationSessionId: String? = null,
        manageSystemNotification: Boolean = parentNotificationSessionId == null,
        batchIdOverride: String? = null,
        recordInTransferRegistry: Boolean = parentNotificationSessionId == null,
        targetFileNameOverride: String? = null,
        onProgressBytes: ((bytesTransferred: Long, totalBytes: Long, currentFileName: String) -> Unit)? = null
    ): MoveTransferResult = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext MoveTransferResult(0, 0)
        val effectiveSessionId = parentNotificationSessionId?.takeIf { it.isNotBlank() } ?: "gallery:${UUID.randomUUID()}"
        val ownsNotification = manageSystemNotification && parentNotificationSessionId.isNullOrBlank()
        val cancelKey = "gallery_move_${UUID.randomUUID()}"
        val cancelFlag = AtomicBoolean(false)
        activeCancellationFlag[cancelKey] = cancelFlag
        val totalBatchBytes = items.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val itemBytes = ConcurrentHashMap<Int, Long>()
        val completedCount = AtomicInteger(0)
        val copiedPairs = java.util.Collections.synchronizedList(mutableListOf<Pair<GalleryMediaItem, Uri>>())
        val failures = java.util.Collections.synchronizedList(mutableListOf<Pair<GalleryMediaItem, String>>())
        val touchedHiddenLocal = AtomicBoolean(false)

        val recordDir = if (destination is TransferDestination.ExplorerMountDirectory) TransferRecordDirection.UPLOAD else TransferRecordDirection.DOWNLOAD
        val ledgerRow = if (recordInTransferRegistry) {
            unifiedTransferRegistry?.ledger?.getOrCreateTransfer(
                explicitTransferId = effectiveSessionId,
                batchId = batchIdOverride ?: effectiveSessionId,
                direction = recordDir,
                mechanism = TransferMechanism.GALLERY_EXPORT,
                protocolLabel = destination.javaClass.simpleName,
                title = if (items.size == 1) items.first().displayName else "Move ${items.size} items -> ${destination.displayLabel}",
                sourceUri = items.first().uri.toString(),
                destParentUri = destination.displayLabel,
                destDisplayName = items.first().displayName,
                totalBytes = totalBatchBytes,
                isMoveDeleteSource = true
            )
        } else null
        ledgerRow?.let { unifiedTransferRegistry?.ledger?.markActive(it.transferId) }

        if (ownsNotification) {
            notificationController?.startSession(
                sessionId = effectiveSessionId,
                kind = TransferOperationKind.MOVE,
                initialFileName = items.first().displayName,
                totalItems = items.size,
                totalBytes = totalBatchBytes,
                mechanismBadge = TransferMechanism.GALLERY_EXPORT.label,
                batchId = batchIdOverride ?: effectiveSessionId,
                sourceUri = items.first().uri.toString(),
                destTarget = destinationTargetKey(destination),
                onCancel = { cancelFlag.set(true) }
            )
        } else {
            notificationController?.registerCancelListener(effectiveSessionId, cancelKey) { cancelFlag.set(true) }
        }
        try {
            ExplorerBatchTransferEngine.runAdaptiveBatch(items = items, sizeOf = { it.sizeBytes }) { idx, item ->
                if (cancelFlag.get()) throw CancellationException("Gallery move cancelled")
                try {
                    val onItemBytes: (Long) -> Unit = { copied ->
                        itemBytes[idx] = copied
                        val sum = itemBytes.values.sum()
                        val effTotal = maxOf(totalBatchBytes, sum)
                        ledgerRow?.let { unifiedTransferRegistry?.updateLiveProgress(it.transferId, sum, effTotal, state = ResumableTransferState.ACTIVE) }
                        if (onProgressBytes != null) {
                            onProgressBytes(sum, effTotal, item.displayName)
                        } else if (ownsNotification || !parentNotificationSessionId.isNullOrBlank()) {
                            notificationController?.updateProgress(
                                effectiveSessionId, sum, effTotal, item.displayName,
                                (completedCount.get() + 1).coerceAtMost(items.size), items.size
                            )
                        }
                    }
                    if (destination is TransferDestination.ExplorerMountDirectory) {
                        val serverMovedPair = writers.tryServerSideTransfer(item, destination.mountId, destination.remotePath, move = true)
                        if (serverMovedPair != null) {
                            val (serverMoved, serverStats) = serverMovedPair
                            uriMigrationCoordinatorProvider?.invoke()?.migrateMovedMediaUri(item.uri.toString(), serverMoved.toString())
                            onEvictStaleUri?.invoke(item.uri, null)
                            val movedBytes = maxOf(item.sizeBytes, serverStats.logicalBytesProcessed).coerceAtLeast(0L)
                            if (movedBytes > 0L) itemBytes[idx] = movedBytes
                            copiedPairs.add(item to serverMoved)
                            val done = completedCount.incrementAndGet()
                            val sum = itemBytes.values.sum()
                            val effTotal = maxOf(totalBatchBytes, sum)
                            ledgerRow?.let { unifiedTransferRegistry?.updateLiveProgress(it.transferId, sum, effTotal, state = ResumableTransferState.ACTIVE) }
                            if (onProgressBytes != null) {
                                onProgressBytes(sum, effTotal, item.displayName)
                            } else if (ownsNotification || !parentNotificationSessionId.isNullOrBlank()) {
                                notificationController?.updateProgress(
                                    effectiveSessionId, sum, effTotal, item.displayName,
                                    done.coerceAtMost(items.size), items.size, isFileBoundary = true
                                )
                            }
                            return@runAdaptiveBatch
                        }
                    }
                    val nameOverride = if (items.size == 1) targetFileNameOverride else null
                    val createdUri = writers.dispatchCopySingleItem(item, destination, effectiveSessionId, cancelFlag, touchedHiddenLocal, nameOverride, onItemBytes)
                    if (item.sizeBytes > 0L) itemBytes[idx] = item.sizeBytes
                    copiedPairs.add(item to createdUri)
                    val done = completedCount.incrementAndGet()
                    val sum = itemBytes.values.sum()
                    val effTotal = maxOf(totalBatchBytes, sum)
                    if (onProgressBytes != null) {
                        onProgressBytes(sum, effTotal, item.displayName)
                    } else if (ownsNotification || !parentNotificationSessionId.isNullOrBlank()) {
                        notificationController?.updateProgress(
                            effectiveSessionId, sum, effTotal, item.displayName,
                            done.coerceAtMost(items.size), items.size, isFileBoundary = true
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    completedCount.incrementAndGet()
                    failures.add(item to (t.message ?: t.javaClass.simpleName))
                }
            }
            ledgerRow?.let { unifiedTransferRegistry?.clearLiveProgress(it.transferId) }
            if (copiedPairs.isEmpty()) {
                if (cancelFlag.get()) {
                    ledgerRow?.let { unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(it.transferId, itemBytes.values.sum(), totalBatchBytes, newState = ResumableTransferState.PAUSED_USER, delayReason = TransferDelayReason.PAUSED_BY_USER) }
                    if (ownsNotification) notificationController?.cancelTransferSession(effectiveSessionId)
                } else {
                    ledgerRow?.let { unifiedTransferRegistry?.ledger?.markFailed(it.transferId, failures.firstOrNull()?.second ?: "Move failed") }
                    if (ownsNotification) notificationController?.failSession(effectiveSessionId, fallbackMessage = failures.firstOrNull()?.second)
                }
                return@withContext MoveTransferResult(0, 0, failures = failures.toList())
            }
            val succeededItems = copiedPairs.map { it.first }
            val needsLocalDelete = succeededItems.filter { !writers.isRemoteSchemeUri(it.uri) }
            val destinationByOldUri = copiedPairs.associate { (src, dst) -> src.uri.toString() to dst }
            val deleteOutcome = deleteItemsDetailed(needsLocalDelete)
            val migrationCoordinator = uriMigrationCoordinatorProvider?.invoke()
            for (deletedItem in deleteOutcome.directlyDeletedItems) {
                destinationByOldUri[deletedItem.uri.toString()]?.let { newUri ->
                    migrationCoordinator?.migrateMovedMediaUri(deletedItem.uri.toString(), newUri.toString())
                }
                onEvictStaleUri?.invoke(deletedItem.uri, deletedItem.uri.takeIf { it.scheme == "file" }?.path)
            }
            if (deleteOutcome.pendingConfirmItems.isNotEmpty() && deleteOutcome.pendingDeleteIntentSender != null) {
                deleteOutcome.pendingConfirmItems.forEach { pendingItem ->
                    destinationByOldUri[pendingItem.uri.toString()]?.let { newUri ->
                        pendingMoveUriMigrations[pendingItem.uri.toString()] = newUri.toString()
                    }
                }
            }
            if (touchedHiddenLocal.get()) onRefreshHiddenMedia?.invoke()
            val doneBytes = itemBytes.values.sum()
            ledgerRow?.let { unifiedTransferRegistry?.ledger?.markCompleted(it.transferId, doneBytes) }
            if (ownsNotification) notificationController?.completeSession(effectiveSessionId, doneBytes, copiedPairs.size)
            MoveTransferResult(
                copiedCount = copiedPairs.size,
                deletedCount = deleteOutcome.directlyDeletedItems.size + (succeededItems.size - needsLocalDelete.size),
                pendingDeleteIntentSender = deleteOutcome.pendingDeleteIntentSender,
                pendingDeleteCount = deleteOutcome.pendingConfirmItems.size,
                failures = failures.toList()
            )
        } catch (ce: CancellationException) {
            ledgerRow?.let {
                unifiedTransferRegistry?.clearLiveProgress(it.transferId)
                unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(it.transferId, itemBytes.values.sum(), totalBatchBytes, newState = ResumableTransferState.PAUSED_USER, delayReason = TransferDelayReason.PAUSED_BY_USER)
            }
            if (ownsNotification) notificationController?.cancelTransferSession(effectiveSessionId)
            throw ce
        } finally {
            if (!ownsNotification) notificationController?.unregisterCancelListener(effectiveSessionId, cancelKey)
            activeCancellationFlag.remove(cancelKey)
        }
    }

    suspend fun completePendingMoveMigrations(approved: Boolean) = withContext(Dispatchers.IO) {
        if (pendingMoveUriMigrations.isEmpty()) return@withContext
        val snapshot = HashMap(pendingMoveUriMigrations)
        pendingMoveUriMigrations.clear()
        if (!approved) return@withContext
        val coordinator = uriMigrationCoordinatorProvider?.invoke()
        snapshot.forEach { (oldUri, newUri) ->
            coordinator?.migrateMovedMediaUri(oldUri, newUri)
            runCatching {
                val parsed = Uri.parse(oldUri)
                onEvictStaleUri?.invoke(parsed, parsed.takeIf { it.scheme == "file" }?.path)
            }
        }
    }

    suspend fun deleteItems(items: List<GalleryMediaItem>): DeleteItemsResult = withContext(Dispatchers.IO) {
        val detailed = deleteItemsDetailed(items)
        DeleteItemsResult(detailed.directlyDeletedItems.size, detailed.pendingDeleteIntentSender, detailed.pendingConfirmItems.size, detailed.failedFiles)
    }

    private data class DetailedDeleteResult(
        val directlyDeletedItems: List<GalleryMediaItem>,
        val pendingConfirmItems: List<GalleryMediaItem>,
        val pendingDeleteIntentSender: IntentSender?,
        val failedFiles: List<String>
    )

    private fun deleteItemsDetailed(items: List<GalleryMediaItem>): DetailedDeleteResult {
        val directlyDeleted = mutableListOf<GalleryMediaItem>()
        val needsConfirm = mutableListOf<GalleryMediaItem>()
        val failedFiles = mutableListOf<String>()
        var api29FallbackSender: IntentSender? = null
        for (item in items) {
            when {
                writers.isRemoteSchemeUri(item.uri) -> {
                    if (runCatching { writers.deleteRemoteUriDirectly(item.uri) }.getOrDefault(false)) directlyDeleted.add(item)
                    else failedFiles.add(item.displayName)
                }
                item.uri.scheme == "file" -> {
                    val deleted = item.uri.path != null && runCatching { File(item.uri.path!!).delete() }.getOrDefault(false)
                    if (deleted) directlyDeleted.add(item) else failedFiles.add(item.displayName)
                }
                isSafDocumentUri(context, item.uri) -> {
                    if (runCatching { DocumentsContract.deleteDocument(context.contentResolver, item.uri) }.getOrDefault(false)) directlyDeleted.add(item)
                    else failedFiles.add(item.displayName)
                }
                else -> try {
                    val rows = context.contentResolver.delete(item.uri, null, null)
                    if (rows > 0) directlyDeleted.add(item) else needsConfirm.add(item)
                } catch (sec: SecurityException) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) needsConfirm.add(item)
                    else if (sec is RecoverableSecurityException) {
                        api29FallbackSender = sec.userAction.actionIntent.intentSender
                        needsConfirm.add(item)
                    } else failedFiles.add(item.displayName)
                }
            }
        }
        val batchedConfirm = needsConfirm.take(500)
        val intentSender = when {
            batchedConfirm.isEmpty() -> null
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                MediaStore.createDeleteRequest(context.contentResolver, batchedConfirm.map { it.uri }).intentSender
            else -> api29FallbackSender
        }
        return DetailedDeleteResult(directlyDeleted, if (intentSender != null) batchedConfirm else emptyList(), intentSender, failedFiles)
    }

    fun resolveGrantableUri(uri: Uri, displayNameHint: String = "media"): Uri {
        if (uri.scheme == "content") return uri
        val authority = "${context.packageName}.fileprovider"
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val file = File(uri.path!!)
            runCatching { return FileProvider.getUriForFile(context, authority, file) }
            val handoffDir = File(context.cacheDir, "external_handoff").apply { mkdirs() }
            val safeName = displayNameHint.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { file.name }
            val staged = File(handoffDir, "${System.currentTimeMillis()}_$safeName")
            file.inputStream().use { input -> staged.outputStream().use { output -> input.copyTo(output, bufferSize = 64 * 1024) } }
            return FileProvider.getUriForFile(context, authority, staged)
        }
        return uri
    }

    fun delegateOps(): GalleryFileOperations =
        fallbackOps ?: GalleryFileOperations(context)

    private fun destinationTargetKey(destination: TransferDestination): String = when (destination) {
        is TransferDestination.LocalDirectory -> destination.directory.absolutePath
        is TransferDestination.SafTreeDirectory -> destination.treeOrDocUri.toString()
        is TransferDestination.ExplorerMountDirectory -> "${destination.mountId}:${destination.remotePath}"
    }

    companion object {
        private val MEDIA_STORE_WRITABLE_ROOTS = setOf(
            "dcim", "pictures", "movies", "music", "download", "documents",
            "audiobooks", "podcasts", "ringtones", "notifications", "alarms"
        )

        fun resolveNonCollidingChildFile(targetDir: File, desiredName: String): File {
            val safeName = desiredName.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[/\\\\:*?\"<>|\u0000]"), "_").trim().ifBlank { "media_file" }
            var candidate = File(targetDir, safeName)
            var counter = 1
            while (candidate.exists() && counter < 10_000) {
                candidate = File(targetDir, appendDuplicateSuffix(safeName, counter))
                counter++
            }
            val canonicalDir = targetDir.canonicalFile
            val canonicalCandidate = candidate.canonicalFile
            if (!canonicalCandidate.path.startsWith(canonicalDir.path + File.separator) && canonicalCandidate.path != canonicalDir.path) {
                throw SecurityException("Rejected path escape outside destination folder.")
            }
            return candidate
        }

        internal fun appendDuplicateSuffix(fileName: String, index: Int): String {
            val dot = fileName.lastIndexOf('.')
            return if (dot > 0 && dot < fileName.length - 1) "${fileName.substring(0, dot)} ($index)${fileName.substring(dot)}"
            else "$fileName ($index)"
        }

        fun isHiddenOrNomediaDirectory(dir: File, stopAt: File? = null): Boolean {
            val stopCanonical = stopAt?.let { runCatching { it.canonicalFile }.getOrDefault(it) }
            var current: File? = runCatching { dir.canonicalFile }.getOrDefault(dir)
            var depth = 0
            while (current != null && depth < 32) {
                if (current.name.startsWith(".") && current.name.length > 1) return true
                if (File(current, ".nomedia").exists()) return true
                if (stopCanonical != null && current.path == stopCanonical.path) break
                val parent = current.parentFile ?: break
                if (parent.path == current.path) break
                current = parent
                depth++
            }
            return false
        }

        fun computeRelativePathFromStorageRoot(targetDir: File, storageRoot: File): String? {
            val rootPath = runCatching { storageRoot.canonicalPath }.getOrDefault(storageRoot.absolutePath)
            val dirPath = runCatching { targetDir.canonicalPath }.getOrDefault(targetDir.absolutePath)
            if (dirPath == rootPath) return ""
            val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
            if (!dirPath.startsWith(prefix)) return null
            return dirPath.removePrefix(prefix).replace(File.separatorChar, '/').trim('/')
        }

        fun canWriteViaMediaStoreRelativePath(targetDir: File, storageRoot: File): Boolean {
            if (isHiddenOrNomediaDirectory(targetDir, stopAt = storageRoot)) return false
            val rel = computeRelativePathFromStorageRoot(targetDir, storageRoot) ?: return false
            if (rel.isEmpty()) return false
            return rel.substringBefore('/').lowercase(Locale.US) in MEDIA_STORE_WRITABLE_ROOTS
        }

        fun requiresStoragePermissionGrant(
            targetDir: File,
            isExternalStorageManager: Boolean,
            hasMatchingSafGrant: Boolean,
            storageRoot: File = Environment.getExternalStorageDirectory()
        ): Boolean = if (isExternalStorageManager || hasMatchingSafGrant) false else !canWriteViaMediaStoreRelativePath(targetDir, storageRoot)
    }
}
