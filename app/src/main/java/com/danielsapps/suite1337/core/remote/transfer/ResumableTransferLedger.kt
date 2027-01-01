package com.danielsapps.suite1337.core.remote.transfer

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.danielsapps.suite1337.data.local.ResumableTransferDao
import com.danielsapps.suite1337.data.local.ResumableTransferEntity
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.Flow

interface ResumableLocalPartSink : Closeable {
    val partUriOrPath: String
    val currentLength: Long
    fun seek(offsetBytes: Long)
    fun write(buffer: ByteArray, offset: Int, length: Int)
    fun truncate(sizeBytes: Long)
    fun sync()
    fun delete(): Boolean

    /**
     * Writes the whole slice at exactly [fileOffset] regardless of the current stream position
     * (positional `FileChannel.write(ByteBuffer, position)` / `pwrite`), looping short writes.
     */
    fun writeAt(fileOffset: Long, buffer: ByteArray, offset: Int, length: Int) {
        seek(fileOffset)
        write(buffer, offset, length)
    }

    /**
     * Forces the part file to disk, verifies `length == expectedSizeBytes` (when `> 0`) and, for
     * ZIP-based names, the archive Central Directory; a failed check deletes the part file and
     * throws [TransferIntegrityException]. Only then is the part renamed to [finalFileName].
     */
    fun commitAtomic(finalFileName: String, expectedSizeBytes: Long = 0L): String
}

class FileChannelPartSink(
    val partFile: File,
    private val targetDir: File = partFile.parentFile ?: File(".")
) : ResumableLocalPartSink {
    private val closed = AtomicBoolean(false)
    private var raf: RandomAccessFile? = null
    private var channel: FileChannel? = null

    init {
        partFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        val opened = RandomAccessFile(partFile, "rw")
        raf = opened
        channel = opened.channel
    }

    override val partUriOrPath: String
        get() = partFile.absolutePath

    override val currentLength: Long
        get() = if (!closed.get() && channel != null) {
            runCatching { channel!!.size() }.getOrDefault(partFile.length())
        } else {
            if (partFile.exists()) partFile.length() else 0L
        }

    override fun seek(offsetBytes: Long) {
        val ch = requireOpenChannel()
        require(offsetBytes >= 0L) { "Negative seek offset: $offsetBytes" }
        ch.position(offsetBytes)
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val ch = requireOpenChannel()
        val byteBuf = ByteBuffer.wrap(buffer, offset, length)
        while (byteBuf.hasRemaining()) {
            ch.write(byteBuf)
        }
    }

    override fun truncate(sizeBytes: Long) {
        val ch = requireOpenChannel()
        val safe = sizeBytes.coerceAtLeast(0L)
        ch.truncate(safe)
        if (ch.position() > safe) ch.position(safe)
    }

    override fun writeAt(fileOffset: Long, buffer: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        require(fileOffset >= 0L) { "Negative write offset: $fileOffset" }
        val ch = requireOpenChannel()
        val byteBuf = ByteBuffer.wrap(buffer, offset, length)
        var pos = fileOffset
        while (byteBuf.hasRemaining()) {
            pos += ch.write(byteBuf, pos)
        }
    }

    override fun sync() {
        val ch = channel
        if (!closed.get() && ch != null) {
            runCatching { ch.force(false) }
        }
    }

    override fun delete(): Boolean {
        close()
        return if (partFile.exists()) partFile.delete() else false
    }

    override fun commitAtomic(finalFileName: String, expectedSizeBytes: Long): String {
        val finalFile = File(targetDir, finalFileName)
        finalFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        // Force data + metadata to disk BEFORE verification/rename, then release the RAF/FileChannel
        // handle (required on Windows NTFS and avoids a stale fd).
        val ch = channel
        if (!closed.get() && ch != null) {
            ch.force(true)
        }
        close()
        TransferIntegrity.verifyOrDelete(partFile, finalFileName, expectedSizeBytes)
        try {
            Files.move(
                partFile.toPath(),
                finalFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                partFile.toPath(),
                finalFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: UnsupportedOperationException) {
            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                throw IOException("Failed to rename partial file ${partFile.name} to $finalFileName")
            }
        }
        return finalFile.absolutePath
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { channel?.close() }
        runCatching { raf?.close() }
        channel = null
        raf = null
    }

    private fun requireOpenChannel(): FileChannel {
        if (closed.get()) throw IOException("FileChannelPartSink is closed")
        return channel ?: throw IOException("FileChannelPartSink channel unavailable")
    }
}

class SafPfdPartSink(
    private val contentResolver: ContentResolver,
    private val partUri: Uri,
    private val pfd: ParcelFileDescriptor,
    private val deletePartAction: () -> Boolean,
    private val renamePartAction: (String) -> String
) : ResumableLocalPartSink {
    private val closed = AtomicBoolean(false)

    override val partUriOrPath: String
        get() = partUri.toString()

    override val currentLength: Long
        get() = try {
            if (!closed.get()) {
                Os.fstat(pfd.fileDescriptor).st_size.coerceAtLeast(0L)
            } else {
                0L
            }
        } catch (_: Throwable) {
            pfd.statSize.coerceAtLeast(0L)
        }

    override fun seek(offsetBytes: Long) {
        ensureOpen()
        require(offsetBytes >= 0L) { "Negative seek offset: $offsetBytes" }
        try {
            Os.lseek(pfd.fileDescriptor, offsetBytes, OsConstants.SEEK_SET)
        } catch (e: ErrnoException) {
            throw IOException("SAF lseek failed at $offsetBytes", e)
        }
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        ensureOpen()
        var pos = offset
        var remaining = length
        try {
            while (remaining > 0) {
                val written = Os.write(pfd.fileDescriptor, buffer, pos, remaining)
                if (written <= 0) throw IOException("SAF write returned $written")
                pos += written
                remaining -= written
            }
        } catch (e: ErrnoException) {
            throw IOException("SAF write failed", e)
        }
    }

    override fun truncate(sizeBytes: Long) {
        ensureOpen()
        val safe = sizeBytes.coerceAtLeast(0L)
        try {
            Os.ftruncate(pfd.fileDescriptor, safe)
            Os.lseek(pfd.fileDescriptor, safe, OsConstants.SEEK_SET)
        } catch (e: ErrnoException) {
            throw IOException("SAF truncate failed", e)
        }
    }

    override fun writeAt(fileOffset: Long, buffer: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        ensureOpen()
        var pos = offset
        var remaining = length
        var filePos = fileOffset
        try {
            while (remaining > 0) {
                val written = Os.pwrite(pfd.fileDescriptor, buffer, pos, remaining, filePos)
                if (written <= 0) throw IOException("SAF pwrite returned $written")
                pos += written
                remaining -= written
                filePos += written
            }
        } catch (e: ErrnoException) {
            throw IOException("SAF pwrite failed", e)
        }
    }

    override fun sync() {
        if (!closed.get()) {
            runCatching { pfd.fileDescriptor.sync() }
        }
    }

    override fun delete(): Boolean {
        close()
        return runCatching { deletePartAction() }.getOrDefault(false)
    }

    override fun commitAtomic(finalFileName: String, expectedSizeBytes: Long): String {
        runCatching { pfd.fileDescriptor.sync() }
        val actual = currentLength
        close()
        if (expectedSizeBytes > 0L && actual != expectedSizeBytes) {
            runCatching { deletePartAction() }
            throw TransferIntegrityException(
                "Size mismatch for $finalFileName: wrote $actual of $expectedSizeBytes bytes",
                TransferIntegrityException.Kind.SIZE_MISMATCH
            )
        }
        return renamePartAction(finalFileName)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { pfd.close() }
    }

    private fun ensureOpen() {
        if (closed.get()) throw IOException("SafPfdPartSink is closed")
    }

    companion object {
        fun open(
            contentResolver: ContentResolver,
            partUri: Uri,
            deletePartAction: () -> Boolean,
            renamePartAction: (String) -> String
        ): SafPfdPartSink {
            val pfd = contentResolver.openFileDescriptor(partUri, "rw")
                ?: throw IOException("Could not open rw ParcelFileDescriptor for $partUri")
            return SafPfdPartSink(contentResolver, partUri, pfd, deletePartAction, renamePartAction)
        }
    }
}

class ResumableTransferLedger(
    private val dao: ResumableTransferDao,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lastFlushedBytes = ConcurrentHashMap<String, Long>()
    private val mechanismCleanupHandlers = ConcurrentHashMap<TransferMechanism, suspend (ResumableTransferEntity) -> Boolean>()
    private val customCleanupHandlers = ConcurrentHashMap<String, suspend (ResumableTransferEntity) -> Boolean>()

    fun observeAll(limit: Int = 1000): Flow<List<ResumableTransferEntity>> = dao.observeAll(limit)

    fun observeIncompleteCount(): Flow<Int> = dao.observeIncompleteCount()

    suspend fun getById(transferId: String): ResumableTransferEntity? = dao.getById(transferId)

    suspend fun getIncomplete(): List<ResumableTransferEntity> = dao.getIncomplete()

    suspend fun getAllSnapshot(limit: Int = 1000): List<ResumableTransferEntity> = dao.getAllSnapshot(limit)

    fun registerPartialCleanupHandler(
        mechanism: TransferMechanism,
        handler: suspend (ResumableTransferEntity) -> Boolean
    ) {
        mechanismCleanupHandlers[mechanism] = handler
    }

    fun registerCustomCleanupHandler(
        key: String,
        handler: suspend (ResumableTransferEntity) -> Boolean
    ) {
        customCleanupHandlers[key] = handler
    }

    suspend fun getOrCreateTransfer(
        explicitTransferId: String? = null,
        batchId: String = "",
        direction: TransferRecordDirection,
        mechanism: TransferMechanism,
        protocolLabel: String,
        serverId: String? = null,
        title: String,
        sourceUri: String,
        destParentUri: String,
        destDisplayName: String,
        partUriOrToken: String? = null,
        totalBytes: Long = 0L,
        validatorModifiedMs: Long = 0L,
        validatorEtag: String? = null,
        isMoveDeleteSource: Boolean = false,
        allowMeteredOverride: Boolean = false,
        routeTierLabel: String? = null
    ): ResumableTransferEntity {
        val existingById = explicitTransferId?.takeIf { it.isNotBlank() }?.let { dao.getById(it) }
        val existing = existingById ?: dao.findResumableMatch(
            sourceUri = sourceUri,
            destParentUri = destParentUri,
            destDisplayName = destDisplayName,
            direction = direction.name
        )
        val now = clockMs()
        if (existing != null && existing.stateEnum != ResumableTransferState.COMPLETED) {
            val updated = existing.copy(
                batchId = batchId.ifBlank { existing.batchId },
                protocolLabel = protocolLabel.ifBlank { existing.protocolLabel },
                serverId = serverId ?: existing.serverId,
                title = title.ifBlank { existing.title },
                partUriOrToken = partUriOrToken ?: existing.partUriOrToken,
                totalBytes = if (totalBytes > 0L) totalBytes else existing.totalBytes,
                validatorModifiedMs = if (existing.validatorModifiedMs > 0L) existing.validatorModifiedMs else validatorModifiedMs,
                validatorEtag = existing.validatorEtag ?: validatorEtag,
                isMoveDeleteSource = isMoveDeleteSource || existing.isMoveDeleteSource,
                allowMeteredOverride = allowMeteredOverride || existing.allowMeteredOverride,
                routeTierLabel = routeTierLabel ?: existing.routeTierLabel,
                updatedAtMs = now
            )
            dao.upsert(updated)
            dao.deleteStaleTargetDuplicates(destParentUri, destDisplayName, direction.name, updated.transferId)
            lastFlushedBytes[updated.transferId] = updated.confirmedBytes
            return updated
        }

        val id = explicitTransferId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val created = ResumableTransferEntity(
            transferId = id,
            batchId = batchId,
            direction = direction.name,
            mechanism = mechanism.name,
            protocolLabel = protocolLabel,
            serverId = serverId,
            title = title,
            sourceUri = sourceUri,
            destParentUri = destParentUri,
            destDisplayName = destDisplayName,
            partUriOrToken = partUriOrToken,
            confirmedBytes = 0L,
            totalBytes = totalBytes.coerceAtLeast(0L),
            validatorModifiedMs = validatorModifiedMs,
            validatorEtag = validatorEtag,
            isMoveDeleteSource = isMoveDeleteSource,
            allowMeteredOverride = allowMeteredOverride,
            state = ResumableTransferState.QUEUED.name,
            delayReason = null,
            updatedAtMs = now,
            routeTierLabel = routeTierLabel
        )
        dao.upsert(created)
        dao.deleteStaleTargetDuplicates(destParentUri, destDisplayName, direction.name, id)
        lastFlushedBytes[id] = 0L
        return created
    }

    suspend fun upsertRaw(entity: ResumableTransferEntity) {
        dao.upsert(entity)
        lastFlushedBytes[entity.transferId] = entity.confirmedBytes
    }

    suspend fun recordContiguousProgress(
        transferId: String,
        confirmedBytes: Long,
        totalBytes: Long,
        partUriOrToken: String? = null,
        validatorModifiedMs: Long = 0L,
        validatorEtag: String? = null,
        force: Boolean = false
    ) {
        val safeConfirmed = confirmedBytes.coerceAtLeast(0L)
        val safeTotal = totalBytes.coerceAtLeast(0L)
        val previous = lastFlushedBytes[transferId] ?: -1L
        val isBoundary = force ||
            safeConfirmed == 0L ||
            previous < 0L ||
            (safeConfirmed - previous) >= CHECKPOINT_INTERVAL_BYTES ||
            (safeTotal > 0L && safeConfirmed >= safeTotal)
        if (!isBoundary) return

        val existing = dao.getById(transferId) ?: return
        dao.updateCheckpoint(
            transferId = transferId,
            confirmedBytes = safeConfirmed,
            totalBytes = if (safeTotal > 0L) safeTotal else existing.totalBytes,
            partUriOrToken = partUriOrToken ?: existing.partUriOrToken,
            validatorModifiedMs = if (validatorModifiedMs > 0L) validatorModifiedMs else existing.validatorModifiedMs,
            validatorEtag = validatorEtag ?: existing.validatorEtag,
            updatedAtMs = clockMs()
        )
        lastFlushedBytes[transferId] = safeConfirmed
    }

    suspend fun flushCheckpointOnStopOrDisconnect(
        transferId: String,
        confirmedBytes: Long,
        totalBytes: Long,
        partUriOrToken: String? = null,
        validatorModifiedMs: Long = 0L,
        validatorEtag: String? = null,
        newState: ResumableTransferState,
        delayReason: TransferDelayReason?,
        lastError: String? = null,
        attemptCount: Int = 0,
        nextRetryAtMs: Long = 0L,
        routeTierLabel: String? = null
    ) {
        val existing = dao.getById(transferId) ?: return
        val now = clockMs()
        val safeConfirmed = confirmedBytes.coerceAtLeast(0L)
        val safeTotal = if (totalBytes > 0L) totalBytes else existing.totalBytes
        dao.upsert(
            existing.copy(
                confirmedBytes = safeConfirmed,
                totalBytes = safeTotal,
                partUriOrToken = partUriOrToken ?: existing.partUriOrToken,
                validatorModifiedMs = if (validatorModifiedMs > 0L) validatorModifiedMs else existing.validatorModifiedMs,
                validatorEtag = validatorEtag ?: existing.validatorEtag,
                state = newState.name,
                delayReason = delayReason?.name,
                lastError = lastError,
                attemptCount = attemptCount,
                nextRetryAtMs = nextRetryAtMs,
                routeTierLabel = routeTierLabel ?: existing.routeTierLabel,
                updatedAtMs = now
            )
        )
        lastFlushedBytes[transferId] = safeConfirmed
    }

    suspend fun markActive(
        transferId: String,
        routeTierLabel: String? = null,
        activeSlotsUsed: Int = 0,
        activeSlotsMax: Int = 0,
        slotPoolLabel: String? = null
    ) {
        val existing = dao.getById(transferId) ?: return
        dao.updateStateAndDelay(
            transferId = transferId,
            state = ResumableTransferState.ACTIVE.name,
            delayReason = null,
            queuePosition = 0,
            nextRetryAtMs = 0L,
            lastError = null,
            attemptCount = existing.attemptCount,
            activeSlotsUsed = activeSlotsUsed,
            activeSlotsMax = activeSlotsMax,
            slotPoolLabel = slotPoolLabel ?: existing.slotPoolLabel,
            requiredBytes = 0L,
            availableBytes = 0L,
            routeTierLabel = routeTierLabel ?: existing.routeTierLabel,
            updatedAtMs = clockMs()
        )
    }

    suspend fun updateDelay(
        transferId: String,
        state: ResumableTransferState,
        delayReason: TransferDelayReason?,
        queuePosition: Int = 0,
        nextRetryAtMs: Long = 0L,
        lastError: String? = null,
        attemptCount: Int = 0,
        activeSlotsUsed: Int = 0,
        activeSlotsMax: Int = 0,
        slotPoolLabel: String? = null,
        requiredBytes: Long = 0L,
        availableBytes: Long = 0L,
        routeTierLabel: String? = null
    ) {
        dao.updateStateAndDelay(
            transferId = transferId,
            state = state.name,
            delayReason = delayReason?.name,
            queuePosition = queuePosition,
            nextRetryAtMs = nextRetryAtMs,
            lastError = lastError,
            attemptCount = attemptCount,
            activeSlotsUsed = activeSlotsUsed,
            activeSlotsMax = activeSlotsMax,
            slotPoolLabel = slotPoolLabel,
            requiredBytes = requiredBytes,
            availableBytes = availableBytes,
            routeTierLabel = routeTierLabel,
            updatedAtMs = clockMs()
        )
    }

    suspend fun setAllowMeteredOverride(transferId: String, allow: Boolean) {
        val existing = dao.getById(transferId) ?: return
        dao.upsert(existing.copy(allowMeteredOverride = allow, updatedAtMs = clockMs()))
    }

    suspend fun markCompleted(
        transferId: String,
        finalBytes: Long,
        destToken: String? = null,
        completionSummaryLabel: String? = null
    ) {
        val existing = dao.getById(transferId) ?: return
        val resolvedBytes = maxOf(finalBytes, existing.totalBytes, existing.confirmedBytes)
        dao.upsert(
            existing.copy(
                confirmedBytes = resolvedBytes,
                totalBytes = resolvedBytes,
                partUriOrToken = destToken,
                slotPoolLabel = completionSummaryLabel ?: existing.slotPoolLabel,
                state = ResumableTransferState.COMPLETED.name,
                delayReason = null,
                queuePosition = 0,
                nextRetryAtMs = 0L,
                lastError = null,
                updatedAtMs = clockMs()
            )
        )
        lastFlushedBytes.remove(transferId)
    }

    suspend fun markFailed(
        transferId: String,
        lastError: String,
        delayReason: TransferDelayReason? = null
    ) {
        val existing = dao.getById(transferId) ?: return
        dao.upsert(
            existing.copy(
                state = if (delayReason == TransferDelayReason.AUTH_OR_LOCKOUT_GUARD) {
                    ResumableTransferState.DELAYED.name
                } else {
                    ResumableTransferState.FAILED.name
                },
                delayReason = delayReason?.name,
                lastError = lastError,
                nextRetryAtMs = 0L,
                updatedAtMs = clockMs()
            )
        )
    }

    suspend fun reconcileStartupCrashRecovery(nowMs: Long = clockMs()): Int {
        val incomplete = dao.getIncomplete()
        var reconciled = 0
        for (item in incomplete) {
            var adjustedBytes = item.confirmedBytes
            if (item.directionEnum == TransferRecordDirection.DOWNLOAD) {
                val localPath = item.partUriOrToken?.takeIf { looksLikeLocalFilePath(it) }
                if (localPath != null) {
                    val f = File(localPath)
                    adjustedBytes = if (f.exists()) {
                        computeSafeResumeOffset(item.confirmedBytes, f.length())
                    } else {
                        0L
                    }
                }
            }
            if (item.stateEnum == ResumableTransferState.ACTIVE || adjustedBytes != item.confirmedBytes) {
                val newState = if (item.stateEnum == ResumableTransferState.ACTIVE) {
                    ResumableTransferState.DELAYED
                } else {
                    item.stateEnum
                }
                val newReason = if (item.stateEnum == ResumableTransferState.ACTIVE) {
                    TransferDelayReason.CONNECTION_LOST_RETRYING
                } else {
                    item.delayReasonEnum
                }
                dao.upsert(
                    item.copy(
                        confirmedBytes = adjustedBytes,
                        state = newState.name,
                        delayReason = newReason?.name,
                        nextRetryAtMs = if (newReason == TransferDelayReason.CONNECTION_LOST_RETRYING) nowMs else item.nextRetryAtMs,
                        updatedAtMs = nowMs
                    )
                )
                lastFlushedBytes[item.transferId] = adjustedBytes
                reconciled++
            }
        }
        return reconciled
    }

    /**
     * Cold-boot self-heal: a transfer that previously FAILED because endpoint resolution ran before
     * `ServerConfigRepository` finished its first DataStore read (`SMB server is not configured`,
     * `Server unreachable`, `[stage=resolveEndpoint ...]`) is reset to a retryable `DELAYED` row
     * (`SERVER_UNREACHABLE`, retry now) so it auto-resumes instead of staying stuck in FAILED.
     */
    suspend fun retryColdBootUnreachableFailures(nowMs: Long = clockMs()): Int {
        var reset = 0
        for (item in dao.getAllSnapshot(1000)) {
            if (item.stateEnum != ResumableTransferState.FAILED) continue
            if (!isColdBootUnreachableError(item.lastError)) continue
            dao.upsert(
                item.copy(
                    state = ResumableTransferState.DELAYED.name,
                    delayReason = TransferDelayReason.SERVER_UNREACHABLE.name,
                    lastError = null,
                    nextRetryAtMs = nowMs,
                    updatedAtMs = nowMs
                )
            )
            lastFlushedBytes[item.transferId] = item.confirmedBytes
            reset++
        }
        return reset
    }

    suspend fun cancelAndDeletePartial(transferId: String): Boolean {
        val existing = dao.getById(transferId) ?: return false
        var deletedAny = false
        val partToken = existing.partUriOrToken
        if (!partToken.isNullOrBlank() && looksLikeLocalFilePath(partToken)) {
            val file = File(partToken)
            if (file.exists()) {
                deletedAny = runCatching { file.delete() }.getOrDefault(false) || deletedAny
            }
        }
        mechanismCleanupHandlers[existing.mechanismEnum]?.let { handler ->
            deletedAny = runCatching { handler(existing) }.getOrDefault(false) || deletedAny
        }
        customCleanupHandlers.values.forEach { handler ->
            deletedAny = runCatching { handler(existing) }.getOrDefault(false) || deletedAny
        }
        lastFlushedBytes.remove(transferId)
        dao.deleteById(transferId)
        return deletedAny
    }

    suspend fun clearCompleted(): Int = dao.clearCompleted()

    /** Deletes a finalized (`COMPLETED`/`FAILED`) history row from Room without touching files. */
    suspend fun deleteFinalizedRecordLogOnly(transferId: String): Boolean {
        val st = dao.getById(transferId)?.stateEnum ?: return false
        if (st != ResumableTransferState.COMPLETED && st != ResumableTransferState.FAILED) return false
        lastFlushedBytes.remove(transferId); dao.deleteById(transferId); return true
    }

    suspend fun deleteFinalizedRecordsLogOnly(transferIds: Collection<String>): Int {
        val ids = transferIds.distinct().filter { id ->
            val st = dao.getById(id)?.stateEnum
            (st == ResumableTransferState.COMPLETED || st == ResumableTransferState.FAILED).also { if (it) lastFlushedBytes.remove(id) }
        }
        return if (ids.isEmpty()) 0 else dao.deleteByIdsChunked(ids)
    }

    suspend fun cleanAbandonedPartials(
        maxAgeMs: Long = ABANDONED_PARTIAL_MAX_AGE_MS,
        nowMs: Long = clockMs()
    ): Int {
        val cutoff = nowMs - maxAgeMs.coerceAtLeast(0L)
        val abandoned = dao.getAbandonedBefore(cutoff)
        var cleaned = 0
        for (entity in abandoned) {
            cancelAndDeletePartial(entity.transferId)
            cleaned++
        }
        return cleaned
    }

    companion object {
        const val CHECKPOINT_INTERVAL_BYTES: Long = 4L * 1024L * 1024L
        const val ABANDONED_PARTIAL_MAX_AGE_MS: Long = 7L * 24L * 60L * 60L * 1000L
        const val PART_SUFFIX: String = ".1337part"

        fun hiddenPartFileName(targetName: String): String {
            val clean = targetName.trim()
            return if (clean.startsWith(".") && clean.endsWith(PART_SUFFIX, ignoreCase = true)) {
                clean
            } else {
                ".$clean$PART_SUFFIX"
            }
        }

        fun isStagingPartFileName(name: String): Boolean {
            val lower = name.trim().lowercase()
            return lower.endsWith(PART_SUFFIX) || lower.endsWith(".part")
        }

        private val COLD_BOOT_UNREACHABLE_MARKERS = listOf(
            "server unreachable",
            "unreachable on wi-fi",
            "endpoint unreachable",
            "server is not configured",
            "no server address configured",
            "disabled or missing an endpoint",
            "[stage=resolveendpoint",
            "[stage=connectshare"
        )

        fun isColdBootUnreachableError(lastError: String?): Boolean {
            val lower = lastError?.lowercase().orEmpty()
            return lower.isNotEmpty() && COLD_BOOT_UNREACHABLE_MARKERS.any { it in lower }
        }

        fun computeSafeResumeOffset(confirmedBytes: Long, actualPartLength: Long): Long =
            confirmedBytes.coerceAtLeast(0L).coerceAtMost(actualPartLength.coerceAtLeast(0L))

        fun validatorsMatch(
            expectedModifiedMs: Long,
            expectedEtag: String?,
            actualModifiedMs: Long,
            actualEtag: String?
        ): Boolean {
            val expTag = expectedEtag?.trim().orEmpty()
            val actTag = actualEtag?.trim().orEmpty()
            if (expTag.isNotEmpty() && actTag.isNotEmpty()) {
                return expTag == actTag
            }
            if (expectedModifiedMs > 0L && actualModifiedMs > 0L) {
                return expectedModifiedMs == actualModifiedMs
            }
            return true
        }

        fun looksLikeLocalFilePath(pathOrUri: String): Boolean {
            if (pathOrUri.startsWith("content://", ignoreCase = true)) return false
            if (pathOrUri.startsWith("smb://", ignoreCase = true)) return false
            if (pathOrUri.startsWith("sftp://", ignoreCase = true)) return false
            if (pathOrUri.startsWith("ftps://", ignoreCase = true)) return false
            if (pathOrUri.startsWith("http://", ignoreCase = true)) return false
            if (pathOrUri.startsWith("https://", ignoreCase = true)) return false
            if (pathOrUri.startsWith("webdav://", ignoreCase = true)) return false
            if (pathOrUri.startsWith("cloud://", ignoreCase = true)) return false
            if (pathOrUri.startsWith("/")) return true
            return pathOrUri.length >= 3 && pathOrUri[1] == ':' && (pathOrUri[2] == '\\' || pathOrUri[2] == '/')
        }
    }
}
