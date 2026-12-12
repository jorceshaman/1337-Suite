package com.danielsapps.suite1337.core.remote.sync

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichSyncStorageProvider
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.data.local.SyncStateLedgerEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** Aggregate counters and errors produced by one [FolderSyncRunSession]. */
internal data class SyncRunOutcome(
    val uploaded: Int,
    val downloaded: Int,
    val deletedLocal: Int,
    val recycledLocal: Int,
    val deletedRemote: Int,
    val conflictsResolved: Int,
    val bytesUploaded: Long,
    val bytesDownloaded: Long,
    val errors: List<String>,
    val warnings: List<String> = emptyList(),
    val completedItems: Int,
    val totalItems: Int,
    val checkpointed: Boolean,
    val workerStoppedBetweenDeletes: Boolean = false
)

/**
 * State for a single execution pass: shared counters, remote-directory cache, in-flight byte
 * tracking and the per-action state machine that turns [PlannedSyncItem]s into transfers.
 */
internal class FolderSyncRunSession(
    private val executor: FolderSyncExecutor,
    private val profile: SyncProfile,
    private val plan: FolderSyncPlan,
    private val provider: SyncStorageProvider,
    private val localEndpoint: LocalSyncEndpoint,
    localScan: LocalScanSnapshot,
    private val ledger: SyncLedgerWriter,
    private val isStopped: () -> Boolean,
    private val publishProgress: (FolderSyncProgress) -> Unit,
    private val mtimeToleranceMs: Long,
    private val clockMs: () -> Long,
    private val appContext: Context?
) {
    private val localByPath = localScan.files.associateBy { it.relativePath }
    private val remoteRoot = profile.normalizedRemotePath
    private val isImmich = provider.remoteServiceId == RemoteServiceId.IMMICH ||
        provider.providerId == ImmichSyncStorageProvider.PROVIDER_ID

    private val transferItems = buildList {
        addAll(plan.keepBothActions)
        addAll(plan.willUpload)
        addAll(plan.willDownload)
    }
    private val deleteItems = plan.willDelete
    private val totalItems = transferItems.size + deleteItems.size
    private val totalTransferBytes = plan.totalUploadBytes + plan.totalDownloadBytes

    private val completedItemsAtomic = AtomicInteger(0)
    private val bytesUploadedAtomic = AtomicLong(0L)
    private val bytesDownloadedAtomic = AtomicLong(0L)
    private val uploadedCountAtomic = AtomicInteger(0)
    private val downloadedCountAtomic = AtomicInteger(0)
    private val deletedLocalCountAtomic = AtomicInteger(0)
    private val recycledLocalCountAtomic = AtomicInteger(0)
    private val deletedRemoteCountAtomic = AtomicInteger(0)
    private val conflictsResolvedCountAtomic = AtomicInteger(0)
    private val errors = Collections.synchronizedList(mutableListOf<String>())
    private val warnings = Collections.synchronizedList(localScan.skippedWarnings.toMutableList())
    private val inFlightBytes = ConcurrentHashMap<String, Long>()
    private val checkpointedAtomic = AtomicBoolean(false)

    private val remoteDirMutex = Mutex()
    private val ensuredRemoteDirs = HashSet<String>().apply {
        addAll(plan.existingRemoteDirs)
        if (remoteRoot != "/") {
            // Seed ancestors of existing remote files too so 500-subfolder trees avoid redundant mkdir/stat RPCs.
            plan.existingRemoteDirs.forEach { dir ->
                var cur = ExplorerPathUtils.normalizePath(dir)
                while (cur != "/") {
                    add(cur)
                    cur = ExplorerPathUtils.parentPath(cur, "/") ?: "/"
                }
            }
        }
    }

    private suspend fun ensureRemoteFolderCached(targetParentRemotePath: String) {
        if (isImmich) return
        val norm = ExplorerPathUtils.normalizePath(targetParentRemotePath)
        if (norm == "/") return
        remoteDirMutex.withLock {
            if (norm !in ensuredRemoteDirs) {
                executor.ensureRemoteFolderHierarchy(provider, norm, ensuredRemoteDirs)
            }
        }
    }

    private fun emitAggregateProgress(currentRelPath: String, currentLabel: String) {
        val activeDelta = inFlightBytes.values.sum()
        publishProgress(
            FolderSyncProgress(
                profileId = profile.profileId,
                profileName = profile.name,
                completedItems = completedItemsAtomic.get(),
                totalItems = totalItems,
                bytesTransferred = bytesUploadedAtomic.get() + bytesDownloadedAtomic.get() + activeDelta,
                totalBytes = totalTransferBytes,
                currentRelativePath = currentRelPath,
                currentActionLabel = currentLabel
            )
        )
    }

    private fun snapshot(checkpointed: Boolean, workerStoppedBetweenDeletes: Boolean = false) = SyncRunOutcome(
        uploaded = uploadedCountAtomic.get(),
        downloaded = downloadedCountAtomic.get(),
        deletedLocal = deletedLocalCountAtomic.get(),
        recycledLocal = recycledLocalCountAtomic.get(),
        deletedRemote = deletedRemoteCountAtomic.get(),
        conflictsResolved = conflictsResolvedCountAtomic.get(),
        bytesUploaded = bytesUploadedAtomic.get(),
        bytesDownloaded = bytesDownloadedAtomic.get(),
        errors = errors.toList(),
        warnings = warnings.toList(),
        completedItems = completedItemsAtomic.get(),
        totalItems = totalItems,
        checkpointed = checkpointed,
        workerStoppedBetweenDeletes = workerStoppedBetweenDeletes
    )

    suspend fun run(): SyncRunOutcome {
        // Pre-create unique remote parent directories for upload items sequentially before parallel fan-out.
        if (!isImmich) {
            val uniqueParents = LinkedHashSet<String>()
            for (item in transferItems) {
                if (item.action == SyncActionType.UPLOAD ||
                    item.action == SyncActionType.UPLOAD_AND_DELETE_LOCAL ||
                    item.action == SyncActionType.KEEP_BOTH_CONFLICT
                ) {
                    uniqueParents += buildRemoteParentPath(remoteRoot, item.relativePath)
                }
            }
            for (parent in uniqueParents) {
                if (isStopped()) break
                ensureRemoteFolderCached(parent)
            }
        }

        if (transferItems.isNotEmpty()) {
            val workerSlots = ServiceTransferPolicy.maxConcurrentWorkersFor(
                serviceId = provider.remoteServiceId,
                isUpload = plan.willUpload.size >= plan.willDownload.size
            ).coerceAtLeast(1)
            val workerSem = Semaphore(workerSlots)

            coroutineScope {
                transferItems.map { item ->
                    async {
                        workerSem.withPermit {
                            currentCoroutineContext().ensureActive()
                            if (checkpointedAtomic.get() || isStopped()) {
                                checkpointedAtomic.set(true)
                                return@withPermit
                            }
                            emitAggregateProgress(item.relativePath, item.action.label)
                            try {
                                executeItemAction(item)
                            } catch (_: CancellationException) {
                                checkpointedAtomic.set(true)
                                return@withPermit
                            } catch (t: Throwable) {
                                inFlightBytes.remove(item.relativePath)
                                if (isNonFatalUnreadableError(t)) {
                                    warnings.add("Skipped unreadable item ${item.relativePath}: ${t.message ?: t.javaClass.simpleName}")
                                } else {
                                    errors.add("${item.relativePath}: ${t.message ?: t.javaClass.simpleName}")
                                }
                            }
                            completedItemsAtomic.incrementAndGet()
                            emitAggregateProgress(item.relativePath, item.action.label)
                            ledger.flush(force = false)
                        }
                    }
                }.awaitAll()
            }
        }

        ledger.flush(force = true)

        if (checkpointedAtomic.get() || isStopped()) {
            return snapshot(checkpointed = true)
        }

        for (item in deleteItems) {
            currentCoroutineContext().ensureActive()
            if (isStopped()) {
                ledger.flush(force = true)
                return snapshot(checkpointed = true, workerStoppedBetweenDeletes = true)
            }

            emitAggregateProgress(item.relativePath, item.action.label)
            try {
                executeItemAction(item)
            } catch (_: CancellationException) {
                ledger.flush(force = true)
                return snapshot(checkpointed = true)
            } catch (t: Throwable) {
                errors.add("${item.relativePath}: ${t.message ?: t.javaClass.simpleName}")
            }
            completedItemsAtomic.incrementAndGet()
            emitAggregateProgress(item.relativePath, item.action.label)
            ledger.flush(force = false)
        }

        ledger.flush(force = true)
        return snapshot(checkpointed = false)
    }

    private suspend fun executeItemAction(item: PlannedSyncItem) {
        when (item.action) {
            SyncActionType.UPLOAD -> {
                val localEntry = localByPath[item.relativePath]
                    ?: throw FileNotFoundException("Local file vanished: ${item.relativePath}")
                val parentRemote = buildRemoteParentPath(remoteRoot, item.relativePath)
                ensureRemoteFolderCached(parentRemote)
                val upRes = executor.performUpload(
                    profile = profile,
                    provider = provider,
                    localEndpoint = localEndpoint,
                    localEntry = localEntry,
                    targetRemoteParent = parentRemote,
                    targetFileName = localEntry.fileName,
                    computeSha1 = isImmich || provider.remoteServiceId == RemoteServiceId.GOOGLE_DRIVE,
                    isStopped = isStopped,
                    onDeltaProgress = { written ->
                        inFlightBytes[item.relativePath] = written
                        emitAggregateProgress(
                            item.relativePath,
                            appContext?.getString(R.string.sync_engine_uploading_file, item.fileName)
                                ?: "Uploading ${item.fileName}"
                        )
                    }
                )
                val uploadedItem = upRes.item
                val sentBytes = upRes.bytesUploaded
                val sha1Hex = upRes.sha1Hex
                inFlightBytes.remove(item.relativePath)
                bytesUploadedAtomic.addAndGet(sentBytes)
                uploadedCountAtomic.incrementAndGet()
                if (item.reason.contains("conflict", ignoreCase = true) || item.replacesExistingDestination) {
                    conflictsResolvedCountAtomic.incrementAndGet()
                }
                executor.recordTransferHashAndPruneReplacedThumb(
                    profile = profile,
                    provider = provider,
                    localRelPath = item.relativePath,
                    localMtimeMs = localEntry.lastModifiedMs,
                    remoteRelPath = item.relativePath,
                    remoteMtimeMs = uploadedItem.lastModifiedMs,
                    hashResult = upRes.twoTierHash,
                    pruneReplacedRemoteThumb = item.replacesExistingDestination,
                )
                ledger.enqueueUpsert(
                    SyncStateLedgerEntity(
                        profileId = profile.profileId,
                        relativePath = item.relativePath,
                        localMtime = localEntry.lastModifiedMs,
                        localSize = localEntry.sizeBytes,
                        remoteIdOrEtag = toLedgerToken(uploadedItem),
                        remoteMtime = uploadedItem.lastModifiedMs,
                        remoteSize = uploadedItem.sizeBytes.takeIf { it >= 0L } ?: localEntry.sizeBytes,
                        contentHash = upRes.twoTierHash?.fullSha256 ?: uploadedItem.checksumSha1 ?: sha1Hex,
                        syncedAtMs = clockMs()
                    )
                )
            }

            SyncActionType.UPLOAD_AND_DELETE_LOCAL -> {
                val localEntry = localByPath[item.relativePath]
                    ?: throw FileNotFoundException("Local file vanished: ${item.relativePath}")
                val parentRemote = buildRemoteParentPath(remoteRoot, item.relativePath)
                ensureRemoteFolderCached(parentRemote)
                val upRes = executor.performUpload(
                    profile = profile,
                    provider = provider,
                    localEndpoint = localEndpoint,
                    localEntry = localEntry,
                    targetRemoteParent = parentRemote,
                    targetFileName = localEntry.fileName,
                    computeSha1 = true,
                    isStopped = isStopped,
                    onDeltaProgress = { written ->
                        inFlightBytes[item.relativePath] = written
                        emitAggregateProgress(
                            item.relativePath,
                            appContext?.getString(R.string.sync_engine_uploading_file, item.fileName)
                                ?: "Uploading ${item.fileName}"
                        )
                    }
                )
                val uploadedItem = upRes.item
                val sentBytes = upRes.bytesUploaded
                val localSha1 = upRes.sha1Hex
                inFlightBytes.remove(item.relativePath)
                executor.verifyUploadedRemoteCopy(
                    provider = provider,
                    localEntry = localEntry,
                    localSha1 = localSha1!!,
                    uploadedItem = uploadedItem,
                    bytesUploaded = sentBytes
                )
                bytesUploadedAtomic.addAndGet(sentBytes)
                uploadedCountAtomic.incrementAndGet()
                val freshLocal = runCatching { localEndpoint.statFile(item.relativePath) }.getOrNull() ?: localEntry
                if (freshLocal.sizeBytes != localEntry.sizeBytes ||
                    (localEntry.lastModifiedMs > 0L && freshLocal.lastModifiedMs > 0L &&
                        abs(freshLocal.lastModifiedMs - localEntry.lastModifiedMs) > mtimeToleranceMs)
                ) {
                    throw IOException("Uploaded ${item.relativePath}, but local file changed mid-sync; local copy kept safe.")
                }
                val deleteOutcome = localEndpoint.deleteLocalFile(
                    entry = freshLocal,
                    routeToRecycleBin = profile.useRecycleBinForLocalDeletes
                )
                if (!deleteOutcome.deleted) {
                    throw IOException("Uploaded ${item.relativePath}, but failed to delete local file: ${deleteOutcome.detail.orEmpty()}")
                }
                executor.recordTransferHashAndPruneReplacedThumb(
                    profile = profile,
                    provider = provider,
                    localRelPath = item.relativePath,
                    localMtimeMs = localEntry.lastModifiedMs,
                    remoteRelPath = item.relativePath,
                    remoteMtimeMs = uploadedItem.lastModifiedMs,
                    hashResult = upRes.twoTierHash,
                    pruneReplacedRemoteThumb = item.replacesExistingDestination,
                    pruneDeletedLocalSource = true,
                )
                deletedLocalCountAtomic.incrementAndGet()
                if (deleteOutcome.movedToRecycleBin) recycledLocalCountAtomic.incrementAndGet()
                ledger.enqueueDelete(item.relativePath)
            }

            SyncActionType.DOWNLOAD -> {
                val remoteKey = item.remoteTargetKey ?: buildRemoteFilePath(remoteRoot, item.relativePath)
                val dlRes = executor.performDownload(
                    profile = profile,
                    provider = provider,
                    localEndpoint = localEndpoint,
                    remoteKey = remoteKey,
                    relativePath = item.relativePath,
                    expectedSize = item.remoteSize ?: -1L,
                    expectedSha1 = item.remoteSha1,
                    remoteEtagOrRevision = item.remoteEtagOrId,
                    remoteMimeType = ExplorerPathUtils.guessMimeType(item.fileName, isDirectory = false),
                    remoteLastModifiedMs = item.remoteMtime ?: 0L,
                    isStopped = isStopped,
                    onDeltaProgress = { read ->
                        inFlightBytes[item.relativePath] = read
                        emitAggregateProgress(
                            item.relativePath,
                            appContext?.getString(R.string.sync_engine_downloading_file, item.fileName)
                                ?: "Downloading ${item.fileName}"
                        )
                    }
                )
                val committedLocal = dlRes.localEntry
                val gotBytes = dlRes.bytesDownloaded
                val sha1Hex = dlRes.sha1Hex
                inFlightBytes.remove(item.relativePath)
                bytesDownloadedAtomic.addAndGet(gotBytes)
                downloadedCountAtomic.incrementAndGet()
                if (item.reason.contains("conflict", ignoreCase = true) || item.replacesExistingDestination) {
                    conflictsResolvedCountAtomic.incrementAndGet()
                }
                executor.recordTransferHashAndPruneReplacedThumb(
                    profile = profile,
                    provider = provider,
                    localRelPath = item.relativePath,
                    localMtimeMs = committedLocal.lastModifiedMs,
                    remoteRelPath = item.relativePath,
                    remoteMtimeMs = item.remoteMtime ?: committedLocal.lastModifiedMs,
                    hashResult = dlRes.twoTierHash,
                    pruneReplacedLocalThumb = item.replacesExistingDestination,
                )
                ledger.enqueueUpsert(
                    SyncStateLedgerEntity(
                        profileId = profile.profileId,
                        relativePath = item.relativePath,
                        localMtime = committedLocal.lastModifiedMs,
                        localSize = committedLocal.sizeBytes,
                        remoteIdOrEtag = item.remoteEtagOrId.orEmpty(),
                        remoteMtime = item.remoteMtime ?: committedLocal.lastModifiedMs,
                        remoteSize = item.remoteSize ?: committedLocal.sizeBytes,
                        contentHash = dlRes.twoTierHash?.fullSha256 ?: item.remoteSha1 ?: sha1Hex,
                        syncedAtMs = clockMs()
                    )
                )
            }

            SyncActionType.DOWNLOAD_AND_DELETE_REMOTE -> {
                val remoteKey = item.remoteTargetKey ?: buildRemoteFilePath(remoteRoot, item.relativePath)
                val dlRes = executor.performDownload(
                    profile = profile,
                    provider = provider,
                    localEndpoint = localEndpoint,
                    remoteKey = remoteKey,
                    relativePath = item.relativePath,
                    expectedSize = item.remoteSize ?: -1L,
                    expectedSha1 = item.remoteSha1,
                    remoteEtagOrRevision = item.remoteEtagOrId,
                    remoteMimeType = ExplorerPathUtils.guessMimeType(item.fileName, isDirectory = false),
                    remoteLastModifiedMs = item.remoteMtime ?: 0L,
                    isStopped = isStopped,
                    onDeltaProgress = { read ->
                        inFlightBytes[item.relativePath] = read
                        emitAggregateProgress(
                            item.relativePath,
                            appContext?.getString(R.string.sync_engine_downloading_file, item.fileName)
                                ?: "Downloading ${item.fileName}"
                        )
                    }
                )
                val committedLocal = dlRes.localEntry
                val gotBytes = dlRes.bytesDownloaded
                inFlightBytes.remove(item.relativePath)
                val expectedRemoteSize = item.remoteSize ?: -1L
                if (expectedRemoteSize >= 0L && committedLocal.sizeBytes != expectedRemoteSize) {
                    throw IOException(
                        "Download verification mismatch for ${item.relativePath}: expected $expectedRemoteSize, got ${committedLocal.sizeBytes}"
                    )
                }
                bytesDownloadedAtomic.addAndGet(gotBytes)
                downloadedCountAtomic.incrementAndGet()
                executor.verifyRemoteSnapshotBeforeDelete(provider, remoteKey, item)
                val remoteDeleted = provider.deleteRemote(remoteKey, permanent = false)
                if (!remoteDeleted) {
                    throw IOException("Downloaded ${item.relativePath}, but failed to delete remote copy.")
                }
                executor.recordTransferHashAndPruneReplacedThumb(
                    profile = profile,
                    provider = provider,
                    localRelPath = item.relativePath,
                    localMtimeMs = committedLocal.lastModifiedMs,
                    remoteRelPath = item.relativePath,
                    remoteMtimeMs = item.remoteMtime ?: 0L,
                    hashResult = dlRes.twoTierHash,
                    pruneReplacedLocalThumb = item.replacesExistingDestination,
                    pruneDeletedRemoteSource = true,
                )
                deletedRemoteCountAtomic.incrementAndGet()
                ledger.enqueueDelete(item.relativePath)
            }

            SyncActionType.DELETE_LOCAL -> {
                val plannedEntry = localByPath[item.relativePath]
                val freshLocal = runCatching { localEndpoint.statFile(item.relativePath) }.getOrNull() ?: plannedEntry
                if (freshLocal != null) {
                    if (item.localSize != null && freshLocal.sizeBytes != item.localSize) {
                        throw IOException("Skipped local delete for ${item.relativePath}: file size changed during sync.")
                    }
                    if (item.localMtime != null && item.localMtime > 0L &&
                        freshLocal.lastModifiedMs > 0L &&
                        abs(freshLocal.lastModifiedMs - item.localMtime) > mtimeToleranceMs
                    ) {
                        throw IOException("Skipped local delete for ${item.relativePath}: file modified during sync.")
                    }
                    if (profile.syncMode == FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL) {
                        val localSha1 = computeLocalSha1(localEndpoint, freshLocal.relativePath)
                        val remoteStat = item.remoteTargetKey?.let {
                            runCatching { provider.statRemote(it) }.getOrNull()
                        } ?: throw IOException(
                            "Offload verification failed for ${item.relativePath}; remote copy unavailable."
                        )
                        val remoteSha = remoteStat.checksumSha1?.takeIf { it.isNotBlank() } ?: item.remoteSha1
                        val mtimeVerified = remoteStat.lastModifiedMs > 0L &&
                            freshLocal.lastModifiedMs > 0L &&
                            abs(remoteStat.lastModifiedMs - freshLocal.lastModifiedMs) <= mtimeToleranceMs
                        if (remoteStat.sizeBytes != freshLocal.sizeBytes ||
                            (remoteSha != null && !remoteSha.equals(localSha1, ignoreCase = true)) ||
                            (remoteSha == null && !mtimeVerified)
                        ) {
                            throw IOException(
                                "Offload verification failed for ${item.relativePath}; local copy kept safe."
                            )
                        }
                    }
                    val outcome = localEndpoint.deleteLocalFile(
                        entry = freshLocal,
                        routeToRecycleBin = profile.useRecycleBinForLocalDeletes
                    )
                    if (!outcome.deleted) {
                        throw IOException("Failed to delete local ${item.relativePath}: ${outcome.detail.orEmpty()}")
                    }
                    deletedLocalCountAtomic.incrementAndGet()
                    if (outcome.movedToRecycleBin) recycledLocalCountAtomic.incrementAndGet()
                }
                ledger.enqueueDelete(item.relativePath)
            }

            SyncActionType.DELETE_REMOTE -> {
                val remoteKey = item.remoteTargetKey ?: buildRemoteFilePath(remoteRoot, item.relativePath)
                executor.verifyRemoteSnapshotBeforeDelete(provider, remoteKey, item)
                val deleted = provider.deleteRemote(remoteKey, permanent = false)
                if (!deleted) {
                    throw IOException("Failed to delete remote ${item.relativePath}")
                }
                deletedRemoteCountAtomic.incrementAndGet()
                ledger.enqueueDelete(item.relativePath)
            }

            SyncActionType.KEEP_BOTH_CONFLICT -> {
                val localEntry = localByPath[item.relativePath]
                    ?: throw FileNotFoundException("Conflict local file missing: ${item.relativePath}")
                val suffixedRel = item.keepBothSuffixedPath ?: ensureUniqueKeepBothPath(
                    baseSuffixed = generateKeepBothPath(item.relativePath, clockMs()),
                    localExisting = localByPath.keys
                )
                val remoteKey = item.remoteTargetKey ?: buildRemoteFilePath(remoteRoot, item.relativePath)

                when (profile.syncMode) {
                    FolderSyncMode.TWO_WAY -> {
                        if (item.keepBothWinnerSide == SyncDeleteSide.LOCAL) {
                            // Local is newer -> keep local at canonical path; preserve remote at suffixedPath
                            val dlRes = executor.performDownload(
                                profile = profile,
                                provider = provider,
                                localEndpoint = localEndpoint,
                                remoteKey = remoteKey,
                                relativePath = suffixedRel,
                                expectedSize = item.remoteSize ?: -1L,
                                expectedSha1 = item.remoteSha1,
                                remoteEtagOrRevision = item.remoteEtagOrId,
                                remoteMimeType = localEntry.mimeType,
                                remoteLastModifiedMs = item.remoteMtime ?: 0L,
                                isStopped = isStopped
                            )
                            val downloadedConflict = dlRes.localEntry
                            bytesDownloadedAtomic.addAndGet(dlRes.bytesDownloaded)
                            downloadedCountAtomic.incrementAndGet()

                            val sufParent = buildRemoteParentPath(remoteRoot, suffixedRel)
                            ensureRemoteFolderCached(sufParent)
                            val sufUpRes = executor.performUpload(
                                profile = profile,
                                provider = provider,
                                localEndpoint = localEndpoint,
                                localEntry = downloadedConflict,
                                targetRemoteParent = sufParent,
                                targetFileName = downloadedConflict.fileName,
                                computeSha1 = isImmich,
                                isStopped = isStopped
                            )
                            val remoteConflictItem = sufUpRes.item
                            bytesUploadedAtomic.addAndGet(sufUpRes.bytesUploaded)
                            uploadedCountAtomic.incrementAndGet()

                            val canonParent = buildRemoteParentPath(remoteRoot, item.relativePath)
                            ensureRemoteFolderCached(canonParent)
                            val winUpRes = executor.performUpload(
                                profile = profile,
                                provider = provider,
                                localEndpoint = localEndpoint,
                                localEntry = localEntry,
                                targetRemoteParent = canonParent,
                                targetFileName = localEntry.fileName,
                                computeSha1 = isImmich,
                                isStopped = isStopped
                            )
                            val remoteWinnerItem = winUpRes.item
                            bytesUploadedAtomic.addAndGet(winUpRes.bytesUploaded)
                            uploadedCountAtomic.incrementAndGet()

                            executor.recordTransferHashAndPruneReplacedThumb(
                                profile, provider, suffixedRel, downloadedConflict.lastModifiedMs,
                                suffixedRel, remoteConflictItem.lastModifiedMs, sufUpRes.twoTierHash ?: dlRes.twoTierHash
                            )
                            executor.recordTransferHashAndPruneReplacedThumb(
                                profile, provider, item.relativePath, localEntry.lastModifiedMs,
                                item.relativePath, remoteWinnerItem.lastModifiedMs, winUpRes.twoTierHash,
                                pruneReplacedRemoteThumb = true
                            )
                            val now = clockMs()
                            ledger.enqueueUpsert(
                                SyncStateLedgerEntity(
                                    profileId = profile.profileId,
                                    relativePath = suffixedRel,
                                    localMtime = downloadedConflict.lastModifiedMs,
                                    localSize = downloadedConflict.sizeBytes,
                                    remoteIdOrEtag = toLedgerToken(remoteConflictItem),
                                    remoteMtime = remoteConflictItem.lastModifiedMs,
                                    remoteSize = downloadedConflict.sizeBytes,
                                    contentHash = sufUpRes.twoTierHash?.fullSha256 ?: dlRes.sha1Hex ?: sufUpRes.sha1Hex,
                                    syncedAtMs = now
                                )
                            )
                            ledger.enqueueUpsert(
                                SyncStateLedgerEntity(
                                    profileId = profile.profileId,
                                    relativePath = item.relativePath,
                                    localMtime = localEntry.lastModifiedMs,
                                    localSize = localEntry.sizeBytes,
                                    remoteIdOrEtag = toLedgerToken(remoteWinnerItem),
                                    remoteMtime = remoteWinnerItem.lastModifiedMs,
                                    remoteSize = localEntry.sizeBytes,
                                    contentHash = winUpRes.twoTierHash?.fullSha256 ?: winUpRes.sha1Hex,
                                    syncedAtMs = now
                                )
                            )
                        } else {
                            // Remote is newer (or ties) -> move local to suffixedPath, upload it, download remote winner
                            val movedLocal = localEndpoint.renameLocalFile(item.relativePath, suffixedRel)
                            val sufParent = buildRemoteParentPath(remoteRoot, suffixedRel)
                            ensureRemoteFolderCached(sufParent)
                            val sufUpRes = executor.performUpload(
                                profile = profile,
                                provider = provider,
                                localEndpoint = localEndpoint,
                                localEntry = movedLocal,
                                targetRemoteParent = sufParent,
                                targetFileName = movedLocal.fileName,
                                computeSha1 = isImmich,
                                isStopped = isStopped
                            )
                            val remoteConflictItem = sufUpRes.item
                            bytesUploadedAtomic.addAndGet(sufUpRes.bytesUploaded)
                            uploadedCountAtomic.incrementAndGet()

                            val dlRes = executor.performDownload(
                                profile = profile,
                                provider = provider,
                                localEndpoint = localEndpoint,
                                remoteKey = remoteKey,
                                relativePath = item.relativePath,
                                expectedSize = item.remoteSize ?: -1L,
                                expectedSha1 = item.remoteSha1,
                                remoteEtagOrRevision = item.remoteEtagOrId,
                                remoteMimeType = localEntry.mimeType,
                                remoteLastModifiedMs = item.remoteMtime ?: 0L,
                                isStopped = isStopped
                            )
                            val downloadedWinner = dlRes.localEntry
                            bytesDownloadedAtomic.addAndGet(dlRes.bytesDownloaded)
                            downloadedCountAtomic.incrementAndGet()

                            executor.recordTransferHashAndPruneReplacedThumb(
                                profile, provider, suffixedRel, movedLocal.lastModifiedMs,
                                suffixedRel, remoteConflictItem.lastModifiedMs, sufUpRes.twoTierHash
                            )
                            executor.recordTransferHashAndPruneReplacedThumb(
                                profile, provider, item.relativePath, downloadedWinner.lastModifiedMs,
                                item.relativePath, item.remoteMtime ?: downloadedWinner.lastModifiedMs, dlRes.twoTierHash,
                                pruneReplacedLocalThumb = true
                            )
                            val now = clockMs()
                            ledger.enqueueUpsert(
                                SyncStateLedgerEntity(
                                    profileId = profile.profileId,
                                    relativePath = suffixedRel,
                                    localMtime = movedLocal.lastModifiedMs,
                                    localSize = movedLocal.sizeBytes,
                                    remoteIdOrEtag = toLedgerToken(remoteConflictItem),
                                    remoteMtime = remoteConflictItem.lastModifiedMs,
                                    remoteSize = movedLocal.sizeBytes,
                                    contentHash = sufUpRes.twoTierHash?.fullSha256 ?: sufUpRes.sha1Hex,
                                    syncedAtMs = now
                                )
                            )
                            ledger.enqueueUpsert(
                                SyncStateLedgerEntity(
                                    profileId = profile.profileId,
                                    relativePath = item.relativePath,
                                    localMtime = downloadedWinner.lastModifiedMs,
                                    localSize = downloadedWinner.sizeBytes,
                                    remoteIdOrEtag = item.remoteEtagOrId.orEmpty(),
                                    remoteMtime = item.remoteMtime ?: downloadedWinner.lastModifiedMs,
                                    remoteSize = item.remoteSize ?: downloadedWinner.sizeBytes,
                                    contentHash = dlRes.twoTierHash?.fullSha256 ?: item.remoteSha1 ?: dlRes.sha1Hex,
                                    syncedAtMs = now
                                )
                            )
                        }
                        conflictsResolvedCountAtomic.incrementAndGet()
                    }

                    FolderSyncMode.UPLOAD_ONLY,
                    FolderSyncMode.UPLOAD_MIRROR,
                    FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL -> {
                        val sufParent = buildRemoteParentPath(remoteRoot, suffixedRel)
                        ensureRemoteFolderCached(sufParent)
                        val upRes = executor.performUpload(
                            profile = profile,
                            provider = provider,
                            localEndpoint = localEndpoint,
                            localEntry = localEntry,
                            targetRemoteParent = sufParent,
                            targetFileName = suffixedRel.substringAfterLast('/'),
                            computeSha1 = profile.syncMode == FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL || isImmich,
                            isStopped = isStopped
                        )
                        val uploadedItem = upRes.item
                        val sentBytes = upRes.bytesUploaded
                        val localSha1 = upRes.sha1Hex
                        executor.recordTransferHashAndPruneReplacedThumb(
                            profile = profile,
                            provider = provider,
                            localRelPath = item.relativePath,
                            localMtimeMs = localEntry.lastModifiedMs,
                            remoteRelPath = suffixedRel,
                            remoteMtimeMs = uploadedItem.lastModifiedMs,
                            hashResult = upRes.twoTierHash,
                            pruneDeletedLocalSource = profile.syncMode == FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL,
                        )
                        if (profile.syncMode == FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL) {
                            executor.verifyUploadedRemoteCopy(
                                provider = provider,
                                localEntry = localEntry,
                                localSha1 = localSha1!!,
                                uploadedItem = uploadedItem,
                                bytesUploaded = sentBytes
                            )
                            val delOutcome = localEndpoint.deleteLocalFile(
                                entry = localEntry,
                                routeToRecycleBin = profile.useRecycleBinForLocalDeletes
                            )
                            if (!delOutcome.deleted) {
                                throw IOException("Uploaded conflict copy $suffixedRel, failed to delete local ${item.relativePath}")
                            }
                            deletedLocalCountAtomic.incrementAndGet()
                            if (delOutcome.movedToRecycleBin) recycledLocalCountAtomic.incrementAndGet()
                        } else {
                            val now = clockMs()
                            ledger.enqueueUpsert(
                                SyncStateLedgerEntity(
                                    profileId = profile.profileId,
                                    relativePath = item.relativePath,
                                    localMtime = localEntry.lastModifiedMs,
                                    localSize = localEntry.sizeBytes,
                                    remoteIdOrEtag = item.remoteEtagOrId.orEmpty(),
                                    remoteMtime = item.remoteMtime ?: 0L,
                                    remoteSize = item.remoteSize ?: 0L,
                                    contentHash = upRes.twoTierHash?.fullSha256 ?: item.remoteSha1 ?: localSha1,
                                    syncedAtMs = now
                                )
                            )
                            ledger.enqueueUpsert(
                                SyncStateLedgerEntity(
                                    profileId = profile.profileId,
                                    relativePath = suffixedRel,
                                    localMtime = localEntry.lastModifiedMs,
                                    localSize = localEntry.sizeBytes,
                                    remoteIdOrEtag = toLedgerToken(uploadedItem),
                                    remoteMtime = uploadedItem.lastModifiedMs,
                                    remoteSize = uploadedItem.sizeBytes.takeIf { it > 0L } ?: localEntry.sizeBytes,
                                    contentHash = upRes.twoTierHash?.fullSha256 ?: localSha1,
                                    syncedAtMs = now
                                )
                            )
                        }
                        bytesUploadedAtomic.addAndGet(sentBytes)
                        uploadedCountAtomic.incrementAndGet()
                        conflictsResolvedCountAtomic.incrementAndGet()
                    }

                    FolderSyncMode.DOWNLOAD_ONLY,
                    FolderSyncMode.DOWNLOAD_MIRROR,
                    FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE -> {
                        val dlRes = executor.performDownload(
                            profile = profile,
                            provider = provider,
                            localEndpoint = localEndpoint,
                            remoteKey = remoteKey,
                            relativePath = suffixedRel,
                            expectedSize = item.remoteSize ?: -1L,
                            expectedSha1 = item.remoteSha1,
                            remoteEtagOrRevision = item.remoteEtagOrId,
                            remoteMimeType = localEntry.mimeType,
                            remoteLastModifiedMs = item.remoteMtime ?: 0L,
                            isStopped = isStopped
                        )
                        val downloadedItem = dlRes.localEntry
                        val gotBytes = dlRes.bytesDownloaded
                        val sha1Hex = dlRes.sha1Hex
                        executor.recordTransferHashAndPruneReplacedThumb(
                            profile = profile,
                            provider = provider,
                            localRelPath = suffixedRel,
                            localMtimeMs = downloadedItem.lastModifiedMs,
                            remoteRelPath = item.relativePath,
                            remoteMtimeMs = item.remoteMtime ?: downloadedItem.lastModifiedMs,
                            hashResult = dlRes.twoTierHash,
                            pruneDeletedRemoteSource = profile.syncMode == FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE,
                        )
                        if (profile.syncMode == FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE) {
                            val expectedSize = item.remoteSize ?: -1L
                            if (expectedSize >= 0L && downloadedItem.sizeBytes != expectedSize) {
                                throw IOException("Conflict download verification failed for $suffixedRel")
                            }
                            executor.verifyRemoteSnapshotBeforeDelete(provider, remoteKey, item)
                            val deletedRemote = provider.deleteRemote(remoteKey, permanent = false)
                            if (!deletedRemote) {
                                throw IOException("Saved $suffixedRel, failed to delete remote ${item.relativePath}")
                            }
                            deletedRemoteCountAtomic.incrementAndGet()
                        } else {
                            val now = clockMs()
                            ledger.enqueueUpsert(
                                SyncStateLedgerEntity(
                                    profileId = profile.profileId,
                                    relativePath = item.relativePath,
                                    localMtime = localEntry.lastModifiedMs,
                                    localSize = localEntry.sizeBytes,
                                    remoteIdOrEtag = item.remoteEtagOrId.orEmpty(),
                                    remoteMtime = item.remoteMtime ?: 0L,
                                    remoteSize = item.remoteSize ?: 0L,
                                    contentHash = dlRes.twoTierHash?.fullSha256 ?: item.remoteSha1 ?: sha1Hex,
                                    syncedAtMs = now
                                )
                            )
                            ledger.enqueueUpsert(
                                SyncStateLedgerEntity(
                                    profileId = profile.profileId,
                                    relativePath = suffixedRel,
                                    localMtime = downloadedItem.lastModifiedMs,
                                    localSize = downloadedItem.sizeBytes,
                                    remoteIdOrEtag = item.remoteEtagOrId.orEmpty(),
                                    remoteMtime = item.remoteMtime ?: downloadedItem.lastModifiedMs,
                                    remoteSize = item.remoteSize ?: downloadedItem.sizeBytes,
                                    contentHash = dlRes.twoTierHash?.fullSha256 ?: sha1Hex,
                                    syncedAtMs = now
                                )
                            )
                        }
                        bytesDownloadedAtomic.addAndGet(gotBytes)
                        downloadedCountAtomic.incrementAndGet()
                        conflictsResolvedCountAtomic.incrementAndGet()
                    }
                }
            }

            SyncActionType.CONFLICT_SKIPPED,
            SyncActionType.SEED_LEDGER_ONLY -> Unit
        }
    }
}
