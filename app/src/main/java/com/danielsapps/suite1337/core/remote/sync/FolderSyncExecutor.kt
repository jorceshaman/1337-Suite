package com.danielsapps.suite1337.core.remote.sync

import android.content.Context
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlin.math.abs

/**
 * Transfer half of the sync engine: `.part` resumable streaming downloads committed atomically,
 * size/SHA-1 verification, remote folder creation, pre-delete remote snapshot checks, and the
 * entry point that runs a plan through a [FolderSyncRunSession] (bounded worker fan-out, delete
 * pass, `isStopped` checkpointing).
 */
internal class FolderSyncExecutor(
    private val transferPolicy: ServiceTransferPolicy,
    private val endpointResolver: TwoTierEndpointResolver?,
    private val tempScratchRoot: File,
    private val mtimeToleranceMs: Long,
    private val clockMs: () -> Long,
    private val appContext: Context?,
    private val unifiedTransferRegistry: UnifiedTransferRegistry? = null,
    private val mirroredThumbDbStoreProvider: () -> MirroredThumbDbStore? = { null }
) {
    suspend fun execute(
        profile: SyncProfile,
        plan: FolderSyncPlan,
        provider: SyncStorageProvider,
        localEndpoint: LocalSyncEndpoint,
        localScan: LocalScanSnapshot,
        ledger: SyncLedgerWriter,
        isStopped: () -> Boolean,
        publishProgress: (FolderSyncProgress) -> Unit
    ): SyncRunOutcome = FolderSyncRunSession(
        executor = this,
        profile = profile,
        plan = plan,
        provider = provider,
        localEndpoint = localEndpoint,
        localScan = localScan,
        ledger = ledger,
        isStopped = isStopped,
        publishProgress = publishProgress,
        mtimeToleranceMs = mtimeToleranceMs,
        clockMs = clockMs,
        appContext = appContext
    ).run()

    internal data class UploadTransferResult(
        val item: SyncRemoteItem,
        val bytesUploaded: Long,
        val sha1Hex: String?,
        val twoTierHash: com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result? = null,
    )

    internal data class DownloadTransferResult(
        val localEntry: LocalSyncFileEntry,
        val bytesDownloaded: Long,
        val sha1Hex: String?,
        val twoTierHash: com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result? = null,
    )

    suspend fun performUpload(
        profile: SyncProfile,
        provider: SyncStorageProvider,
        localEndpoint: LocalSyncEndpoint,
        localEntry: LocalSyncFileEntry,
        targetRemoteParent: String,
        targetFileName: String,
        computeSha1: Boolean,
        isStopped: () -> Boolean,
        onDeltaProgress: (Long) -> Unit = {}
    ): UploadTransferResult {
        val localFile = resolveDirectThumbDbFileOrNull(localEntry)
        val thumbStore = if (localFile != null) mirroredThumbDbStoreProvider() else null
        val uploadMime = localEntry.mimeType.ifBlank { "application/octet-stream" }

        suspend fun doSingleUpload(effectiveSize: Long, useDirectFile: Boolean): UploadTransferResult {
            val sha1Hex = if (computeSha1) {
                if (useDirectFile && localFile != null) {
                    FileInputStream(localFile).use { computeStreamSha1(it) }
                } else {
                    computeLocalSha1(localEndpoint, localEntry.relativePath)
                }
            } else null
            val serviceId = provider.remoteServiceId
            val openStream: suspend () -> java.io.InputStream = {
                if (useDirectFile && localFile != null) FileInputStream(localFile)
                else localEndpoint.openInputStream(localEntry.relativePath)
            }
            val metadata = SyncUploadMetadata(
                targetParentPathOrId = targetRemoteParent,
                fileName = targetFileName,
                mimeType = uploadMime,
                totalBytes = effectiveSize,
                lastModifiedMs = if (useDirectFile && localFile != null) localFile.lastModified().coerceAtLeast(0L) else localEntry.lastModifiedMs,
                createdAtMs = localEntry.lastModifiedMs,
                sha1Hex = sha1Hex,
                overwriteExisting = true
            )
            var capturedHash: com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result? = null
            val uploadResult = if (serviceId != null) {
                transferPolicy.withTransferPermit(
                    serviceId = serviceId,
                    direction = TransferDirection.UPLOAD,
                    sizeBytes = effectiveSize,
                    sessionKey = buildTransferSessionKey(serviceId)
                ) {
                    openStream().use { raw ->
                        val tee = com.danielsapps.suite1337.core.explorer.thumbs.TwoTierTeeInputStream(raw, effectiveSize)
                        val res = provider.uploadStream(
                            metadata = metadata,
                            input = tee,
                            isCancelled = isStopped,
                            onProgress = { written, _ -> onDeltaProgress(written) }
                        )
                        capturedHash = tee.hasher.finishOrNull()
                        res
                    }
                }
            } else {
                openStream().use { raw ->
                    val tee = com.danielsapps.suite1337.core.explorer.thumbs.TwoTierTeeInputStream(raw, effectiveSize)
                    val res = provider.uploadStream(
                        metadata = metadata,
                        input = tee,
                        isCancelled = isStopped,
                        onProgress = { written, _ -> onDeltaProgress(written) }
                    )
                    capturedHash = tee.hasher.finishOrNull()
                    res
                }
            }
            return UploadTransferResult(uploadResult.item, uploadResult.bytesUploaded, sha1Hex, capturedHash)
        }

        return if (localFile != null && thumbStore != null) {
            thumbStore.withLockedDbFile(localFile) { lockedFile ->
                try {
                    val freshLen = lockedFile.length().coerceAtLeast(0L)
                    doSingleUpload(effectiveSize = freshLen, useDirectFile = true)
                } catch (_: FileNotFoundException) {
                    val retryLen = lockedFile.length().coerceAtLeast(0L)
                    doSingleUpload(effectiveSize = retryLen, useDirectFile = lockedFile.isFile)
                }
            }
        } else {
            doSingleUpload(effectiveSize = localEntry.sizeBytes.coerceAtLeast(0L), useDirectFile = false)
        }
    }

    private fun resolveDirectThumbDbFileOrNull(entry: LocalSyncFileEntry): File? {
        if (!entry.fileName.equals(MirroredThumbDbStore.DB_FILE_NAME, ignoreCase = true)) return null
        val path = entry.absoluteOrFsPath
        if (!path.startsWith("/")) return null
        val candidate = File(path)
        return candidate.takeIf { it.isFile }
    }

    suspend fun verifyUploadedRemoteCopy(
        provider: SyncStorageProvider,
        localEntry: LocalSyncFileEntry,
        localSha1: String,
        uploadedItem: SyncRemoteItem,
        bytesUploaded: Long
    ) {
        val statItem = runCatching {
            val lookupKey = if (provider.remoteServiceId == RemoteServiceId.IMMICH) {
                uploadedItem.remoteId.ifBlank { uploadedItem.path }
            } else {
                uploadedItem.path
            }
            provider.statRemote(lookupKey)
        }.getOrNull()

        val reportedSize = statItem?.sizeBytes?.takeIf { it >= 0L }
            ?: uploadedItem.sizeBytes.takeIf { it >= 0L }
            ?: bytesUploaded
        if (reportedSize != localEntry.sizeBytes) {
            throw IOException(
                "Upload verification size mismatch for ${localEntry.relativePath}: local=${localEntry.sizeBytes}, remote=$reportedSize"
            )
        }

        val remoteSha1 = statItem?.checksumSha1?.takeIf { it.isNotBlank() }
            ?: uploadedItem.checksumSha1?.takeIf { it.isNotBlank() }
        if (remoteSha1 != null && !remoteSha1.equals(localSha1, ignoreCase = true)) {
            throw IOException(
                "Upload verification SHA-1 mismatch for ${localEntry.relativePath}: local=$localSha1, remote=$remoteSha1"
            )
        }
    }

    suspend fun performDownload(
        profile: SyncProfile,
        provider: SyncStorageProvider,
        localEndpoint: LocalSyncEndpoint,
        remoteKey: String,
        relativePath: String,
        expectedSize: Long,
        expectedSha1: String?,
        remoteEtagOrRevision: String? = null,
        remoteMimeType: String,
        remoteLastModifiedMs: Long,
        isStopped: () -> Boolean,
        onDeltaProgress: (Long) -> Unit = {}
    ): DownloadTransferResult {
        val partDir = File(tempScratchRoot, "folder_sync_parts/${safeFileKey(profile.profileId)}").apply {
            mkdirs()
        }
        val pathKeyPrefix = safeFileKey(relativePath)
        val revToken = "$expectedSize|$remoteLastModifiedMs|${remoteEtagOrRevision.orEmpty()}|${expectedSha1.orEmpty()}"
        val revHash = safeFileKey(revToken).substringBefore('_')
        val partFile = File(partDir, ResumableTransferLedger.hiddenPartFileName("${pathKeyPrefix}__$revHash"))
        partDir.listFiles()?.forEach { stale ->
            if (stale.isFile &&
                stale.name != partFile.name &&
                (stale.name == "$pathKeyPrefix.part" || stale.name.startsWith("${pathKeyPrefix}__") || stale.name.startsWith(".${pathKeyPrefix}__"))
            ) {
                runCatching { stale.delete() }
            }
        }
        val transferId = "folder_sync:${profile.profileId}:$relativePath"
        unifiedTransferRegistry?.ledger?.getOrCreateTransfer(
            explicitTransferId = transferId,
            batchId = profile.profileId,
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.FOLDER_SYNC,
            protocolLabel = provider.remoteServiceId?.displayName ?: "Folder Sync",
            serverId = provider.remoteServiceId?.id,
            title = relativePath.substringAfterLast('/'),
            sourceUri = remoteKey,
            destParentUri = profile.localPath,
            destDisplayName = relativePath.substringAfterLast('/'),
            partUriOrToken = partFile.absolutePath,
            totalBytes = expectedSize.coerceAtLeast(0L),
            validatorModifiedMs = remoteLastModifiedMs,
            validatorEtag = remoteEtagOrRevision
        )
        unifiedTransferRegistry?.ledger?.markActive(transferId)
        val existingOffset = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
        val resumeOffset = when {
            expectedSize == 0L -> {
                partFile.delete()
                0L
            }
            expectedSize > 0L && existingOffset > expectedSize -> {
                partFile.delete()
                0L
            }
            else -> existingOffset
        }

        val serviceId = provider.remoteServiceId
        var capturedDownloadHash: com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result? = null
        var newlyDownloaded = 0L
        if (expectedSize <= 0L || resumeOffset < expectedSize) {
            val downloadAction: suspend () -> Long = {
                FileOutputStream(partFile, resumeOffset > 0L).use { rawOut ->
                    if (resumeOffset == 0L && expectedSize >= 0L) {
                        val tee = com.danielsapps.suite1337.core.explorer.thumbs.TwoTierTeeOutputStream(rawOut, expectedSize)
                        val count = provider.downloadStream(
                            remotePathOrId = remoteKey,
                            output = tee,
                            offsetBytes = 0L,
                            isCancelled = isStopped,
                            onProgress = { totalSoFar, _ ->
                                unifiedTransferRegistry?.updateLiveProgress(transferId, totalSoFar, expectedSize, attemptStartOffsetBytes = 0L, state = ResumableTransferState.ACTIVE)
                                onDeltaProgress(totalSoFar)
                            }
                        )
                        tee.flush()
                        capturedDownloadHash = tee.hasher.finishOrNull()
                        count
                    } else {
                        provider.downloadStream(
                            remotePathOrId = remoteKey,
                            output = rawOut,
                            offsetBytes = resumeOffset,
                            isCancelled = isStopped,
                            onProgress = { totalSoFar, _ ->
                                unifiedTransferRegistry?.updateLiveProgress(transferId, totalSoFar, expectedSize, attemptStartOffsetBytes = resumeOffset, state = ResumableTransferState.ACTIVE)
                                onDeltaProgress(totalSoFar)
                            }
                        )
                    }
                }
            }
            newlyDownloaded = if (serviceId != null) {
                transferPolicy.withTransferPermit(
                    serviceId = serviceId,
                    direction = TransferDirection.DOWNLOAD,
                    sizeBytes = expectedSize.coerceAtLeast(0L),
                    sessionKey = buildTransferSessionKey(serviceId)
                ) {
                    downloadAction()
                }
            } else {
                downloadAction()
            }
        }

        if (isStopped()) {
            unifiedTransferRegistry?.clearLiveProgress(transferId)
            unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(
                transferId, partFile.length(), expectedSize, partFile.absolutePath,
                validatorModifiedMs = remoteLastModifiedMs,
                validatorEtag = remoteEtagOrRevision,
                newState = ResumableTransferState.PAUSED_USER,
                delayReason = TransferDelayReason.PAUSED_BY_USER
            )
            throw CancellationException("Download checkpointed for $relativePath")
        }

        val finalPartSize = partFile.length()
        if (expectedSize >= 0L && finalPartSize != expectedSize) {
            partFile.delete()
            unifiedTransferRegistry?.clearLiveProgress(transferId)
            unifiedTransferRegistry?.ledger?.markFailed(transferId, "Size mismatch: expected $expectedSize, got $finalPartSize")
            throw IOException("Downloaded size mismatch for $relativePath: expected $expectedSize, got $finalPartSize")
        }

        val computedSha1 = if (!expectedSha1.isNullOrBlank()) {
            val actual = partFile.inputStream().use { computeStreamSha1(it) }
            if (!actual.equals(expectedSha1, ignoreCase = true)) {
                partFile.delete()
                unifiedTransferRegistry?.clearLiveProgress(transferId)
                unifiedTransferRegistry?.ledger?.markFailed(transferId, "SHA-1 mismatch")
                throw IOException("Downloaded SHA-1 mismatch for $relativePath: expected $expectedSha1, got $actual")
            }
            actual
        } else null

        val finalHash = capturedDownloadHash ?: runCatching {
            com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher.hashFileSync(partFile)
        }.getOrNull()
        val committed = localEndpoint.writeAtomicFromTempFile(
            relativePath = relativePath,
            tempFile = partFile,
            mimeType = remoteMimeType,
            lastModifiedMs = remoteLastModifiedMs
        )
        partFile.delete()
        unifiedTransferRegistry?.clearLiveProgress(transferId)
        unifiedTransferRegistry?.ledger?.markCompleted(transferId, finalPartSize, committed.relativePath)

        return DownloadTransferResult(committed, finalPartSize, computedSha1, finalHash)
    }

    suspend fun recordTransferHashAndPruneReplacedThumb(
        profile: SyncProfile,
        provider: SyncStorageProvider,
        localRelPath: String,
        localMtimeMs: Long,
        remoteRelPath: String,
        remoteMtimeMs: Long,
        hashResult: com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result?,
        pruneReplacedLocalThumb: Boolean = false,
        pruneReplacedRemoteThumb: Boolean = false,
        pruneDeletedLocalSource: Boolean = false,
        pruneDeletedRemoteSource: Boolean = false,
    ) {
        val store = mirroredThumbDbStoreProvider() ?: return
        val hashStore = store.hashListStore
        val localSpec = FolderSyncHashHelpers.localFolderSpec(profile, localRelPath)
        val localName = localRelPath.substringAfterLast('/')
        val remoteSpec = FolderSyncHashHelpers.remoteFolderSpec(profile, provider, remoteRelPath)
        val remoteName = remoteRelPath.substringAfterLast('/')

        if (pruneReplacedLocalThumb) {
            runCatching { store.pruneDeletedEntries(localSpec, listOf(localName)) }
        }
        if (pruneReplacedRemoteThumb) {
            runCatching { store.pruneDeletedEntries(remoteSpec, listOf(remoteName)) }
        }
        if (pruneDeletedLocalSource) {
            runCatching { store.pruneDeletedEntries(localSpec, listOf(localName)) }
        } else if (hashResult != null) {
            runCatching {
                hashStore.upsertEntry(
                    localSpec,
                    com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry(
                        fileName = localName,
                        sampleSha256 = hashResult.sampleSha256,
                        fullSha256 = hashResult.fullSha256,
                        sizeBytes = hashResult.sizeBytes,
                        modifiedMs = localMtimeMs.coerceAtLeast(0L),
                    ),
                )
            }
        }
        if (pruneDeletedRemoteSource) {
            runCatching { store.pruneDeletedEntries(remoteSpec, listOf(remoteName)) }
        } else if (hashResult != null) {
            runCatching {
                hashStore.upsertEntry(
                    remoteSpec,
                    com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry(
                        fileName = remoteName,
                        sampleSha256 = hashResult.sampleSha256,
                        fullSha256 = hashResult.fullSha256,
                        sizeBytes = hashResult.sizeBytes,
                        modifiedMs = remoteMtimeMs.coerceAtLeast(0L),
                    ),
                )
            }
        }
    }

    suspend fun ensureRemoteFolderHierarchy(
        provider: SyncStorageProvider,
        targetRemoteDir: String,
        cache: MutableSet<String>
    ) {
        val decodedDir = if ("%20" in targetRemoteDir) {
            runCatching { URLDecoder.decode(targetRemoteDir.replace("+", "%2B"), StandardCharsets.UTF_8.name()) }
                .getOrDefault(targetRemoteDir)
        } else targetRemoteDir
        val norm = ExplorerPathUtils.normalizePath(decodedDir)
        if (norm == "/" || norm in cache) return
        val segments = norm.trim('/').split('/').filter { it.isNotBlank() }
        var current = "/"
        for (segment in segments) {
            val next = ExplorerPathUtils.joinPath(current, segment)
            if (next !in cache) {
                val existing = runCatching { provider.statRemote(next) }.getOrNull()
                if (existing == null) {
                    provider.createRemoteFolder(current, segment)
                }
                cache += next
            }
            current = next
        }
    }

    suspend fun verifyRemoteSnapshotBeforeDelete(
        provider: SyncStorageProvider,
        remoteKey: String,
        item: PlannedSyncItem
    ) {
        val freshRemote = provider.statRemote(remoteKey)
            ?: throw IOException("Skipped remote delete for ${item.relativePath}: remote copy could not be verified.")
        if (item.remoteSize != null && freshRemote.sizeBytes != item.remoteSize) {
            throw IOException("Skipped remote delete for ${item.relativePath}: remote size drifted during sync.")
        }
        if (item.remoteMtime != null && item.remoteMtime > 0L &&
            freshRemote.lastModifiedMs > 0L &&
            abs(freshRemote.lastModifiedMs - item.remoteMtime) > mtimeToleranceMs
        ) {
            throw IOException("Skipped remote delete for ${item.relativePath}: remote mtime drifted during sync.")
        }
        val plannedToken = item.remoteEtagOrId?.takeIf { it.isNotBlank() }
        val freshToken = toLedgerToken(freshRemote)
        if (plannedToken != null &&
            plannedToken.startsWith("rev:") &&
            freshToken.startsWith("rev:") &&
            freshToken != plannedToken
        ) {
            throw IOException("Skipped remote delete for ${item.relativePath}: remote revision drifted during sync.")
        }
    }

    fun buildTransferSessionKey(serviceId: RemoteServiceId): String {
        val activeBaseUrl = endpointResolver?.getSnapshot(serviceId)?.activeBaseUrl.orEmpty()
        return "${serviceId.id}:$activeBaseUrl"
    }
}
