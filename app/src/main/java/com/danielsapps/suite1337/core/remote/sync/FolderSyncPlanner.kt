package com.danielsapps.suite1337.core.remote.sync

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.RemoteCapacityCheckResult
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.transfer.LocalDiskSpaceProbe
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.SyncStateLedgerEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.Locale
import kotlin.math.abs

/**
 * Pure planning half of the sync engine: scans both sides, diffs them against the ledger,
 * applies the 7-mode decision rules, conflict policies, tombstones, 2s mtime drift tolerance,
 * privacy/quota/network pre-flight checks and the mass-delete circuit breaker.
 */
internal class FolderSyncPlanner(
    private val folderSyncDao: FolderSyncDao,
    private val providerRegistry: SyncStorageProviderRegistry,
    private val localEndpointFactory: (SyncProfile) -> LocalSyncEndpoint,
    private val endpointResolver: TwoTierEndpointResolver?,
    private val networkMonitor: NetworkChangeMonitor?,
    private val quotaMonitor: ServiceQuotaMonitor?,
    private val localSpaceProbe: LocalDiskSpaceProbe?,
    private val syncPrivacyGuard: SyncPrivacyVaultGuard,
    private val mtimeToleranceMs: Long,
    private val clockMs: () -> Long,
    maxRemoteDirs: Int,
    private val appContext: Context?,
    private val configuredThumbnailsRootProvider: () -> String? = { null },
    private val mirroredThumbDbStoreProvider: () -> com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore? = { null },
    private val hashThresholdProvider: () -> com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold = {
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE
    },
) {
    private val remoteScanner = FolderSyncRemoteScanner(maxRemoteDirs)

    private fun resolveProvider(profile: SyncProfile): SyncStorageProvider? =
        providerRegistry.resolveProviderFor(profile)

    suspend fun computeSyncPlan(
        profile: SyncProfile,
        vaultContext: PrivacyVaultContext,
        forceCellularOverride: Boolean,
        localEndpointOverride: LocalSyncEndpoint? = null,
        excludedPrefixesOverride: Set<String>? = null,
        ledgerPrefix: String = "",
        isInteractiveManualRun: Boolean = false,
        conflictResolutions: Map<String, SameNameConflictChoice> = emptyMap(),
    ): FolderSyncPlan {
        val now = clockMs()
        val provider = resolveProvider(profile)
            ?: return blockedPlan(
                profile = profile,
                now = now,
                reason = "Remote provider '${profile.remoteProviderId}' is not registered.",
                status = FolderSyncRunStatus.FAILED
            )

        val rootPrivacyError = syncPrivacyGuard.evaluateProfileRoot(profile, vaultContext)
        if (rootPrivacyError != null) {
            return blockedPlan(
                profile = profile,
                now = now,
                reason = rootPrivacyError,
                status = FolderSyncRunStatus.FAILED
            )
        }

        val localEndpoint = localEndpointOverride ?: localEndpointFactory(profile)
        val localRootStatus = localEndpoint.checkRootAccessible()
        if (localRootStatus is LocalRootStatus.UnmountedOrMissing) {
            return blockedPlan(
                profile = profile,
                now = now,
                reason = localRootStatus.reason,
                status = FolderSyncRunStatus.FAILED
            )
        }
        if (localEndpoint.isReadOnly && (profile.syncMode.canDownload || profile.syncMode.canDeleteLocal)) {
            val modeName = appContext?.let { it.getString(modeLabelRes(profile.syncMode)) } ?: profile.syncMode.label
            return blockedPlan(
                profile = profile,
                now = now,
                reason = appContext?.getString(
                    R.string.sync_engine_local_readonly,
                    localEndpoint.rootDisplayPath,
                    modeName
                ) ?: "Local mount '${localEndpoint.rootDisplayPath}' is read-only for ${profile.syncMode.label}.",
                status = FolderSyncRunStatus.FAILED
            )
        }

        // Check network / Local Wi-Fi Only / 2-Tier endpoint availability
        val serviceId = provider.remoteServiceId
        var connectionState: TwoTierConnectionState? = null
        var activeTierLabel: String? = provider.displayName

        if (!forceCellularOverride && !profile.allowMobileData && networkMonitor != null) {
            val topology = networkMonitor.topologyFlow.value
            if (!topology.hasAnyNetwork || !topology.isUnmetered) {
                return blockedPlan(
                    profile = profile,
                    now = now,
                    reason = appContext?.getString(R.string.sync_engine_waiting_wifi)
                        ?: "Waiting for Wi-Fi (Mobile Data is turned off for this sync pair).",
                    status = FolderSyncRunStatus.WAITING_WIFI
                )
            }
        }

        if (serviceId != null && endpointResolver != null) {
            var snap = endpointResolver.getSnapshot(serviceId)
            if (profile.tier1LanOnly) {
                if (!serviceId.supportsTwoTier) {
                    return blockedPlan(
                        profile = profile,
                        now = now,
                        reason = appContext?.getString(R.string.sync_engine_no_local_wifi_support, serviceId.displayName)
                            ?: "${serviceId.displayName} does not support Local Wi-Fi Address Only mode.",
                        status = FolderSyncRunStatus.DEFERRED_TIER1
                    )
                }
                if (snap.state == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED) {
                    snap = endpointResolver.recheckLocalTier1(serviceId)
                } else if (snap.state != TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
                    snap = endpointResolver.resolve(serviceId)
                }
                if (snap.state != TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
                    val detail = snap.statusMessage
                        ?: appContext?.getString(R.string.sync_engine_local_wifi_unreachable)
                        ?: "Local Wi-Fi Address unreachable"
                    return blockedPlan(
                        profile = profile,
                        now = now,
                        reason = appContext?.getString(R.string.sync_engine_waiting_local_wifi, detail)
                            ?: "Waiting for Local Wi-Fi Address ($detail).",
                        status = FolderSyncRunStatus.DEFERRED_TIER1
                    )
                }
            } else {
                if (!snap.state.isReachable) {
                    snap = endpointResolver.resolve(serviceId)
                }
                if (!snap.state.isReachable) {
                    val detail = snap.statusMessage
                        ?: appContext?.getString(R.string.sync_engine_offline)
                        ?: "Offline"
                    return blockedPlan(
                        profile = profile,
                        now = now,
                        reason = appContext?.getString(R.string.sync_engine_remote_unreachable, serviceId.displayName, detail)
                            ?: "${serviceId.displayName} unreachable ($detail).",
                        status = FolderSyncRunStatus.FAILED
                    )
                }
            }
            connectionState = snap.state
            activeTierLabel = snap.state.label
        }

        val excludedPrefixes = excludedPrefixesOverride ?: SyncFolderSelectionAlgebra.excludedRelativePrefixesForRoot(
            rootPath = profile.localPath,
            excludedSubfolders = profile.excludedSubfolders
        )

        // Scan local & remote file trees concurrently, pruning excluded subfolders BEFORE descending.
        val (localScan, remoteResult) = coroutineScope {
            val localDeferred = async { localEndpoint.scanFiles(excludedPrefixes) }
            val remoteDeferred = async {
                runCatching { remoteScanner.scanRemoteTree(provider, profile, excludedPrefixes) }
            }
            localDeferred.await() to remoteDeferred.await()
        }
        val remoteScan = remoteResult.getOrElse { t ->
            return blockedPlan(
                profile = profile,
                now = now,
                reason = "Remote scan failed: ${t.message ?: t.javaClass.simpleName}",
                status = FolderSyncRunStatus.FAILED,
                connectionState = connectionState,
                tierLabel = activeTierLabel
            )
        }

        if (!remoteScan.rootExists && (profile.syncMode.canDownload || profile.syncMode == FolderSyncMode.TWO_WAY)) {
            val ledgerCount = folderSyncDao.countLedgerForProfile(profile.profileId)
            if (profile.syncMode == FolderSyncMode.DOWNLOAD_ONLY ||
                profile.syncMode == FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE ||
                (profile.syncMode == FolderSyncMode.DOWNLOAD_MIRROR && ledgerCount == 0 && localScan.files.isEmpty())
            ) {
                return blockedPlan(
                    profile = profile,
                    now = now,
                    reason = "Remote folder '${profile.normalizedRemotePath}' does not exist.",
                    status = FolderSyncRunStatus.FAILED,
                    connectionState = connectionState,
                    tierLabel = activeTierLabel
                )
            }
        }

        val isThumbnailsRoot = SyncPathFilterEngine.isThumbnailsFolderTree(
            rootPath = profile.localPath,
            configuredThumbRoot = configuredThumbnailsRootProvider()
        )
        val filterEngine = SyncPathFilterEngine(profile, isThumbnailsTree = isThumbnailsRoot)
        val filteredLocal = LinkedHashMap<String, LocalSyncFileEntry>()
        val filteredRemote = LinkedHashMap<String, RemoteSyncFileEntry>()
        val filteredOrProtectedPaths = HashSet<String>()
        var filteredOutCount = 0
        var protectedSkippedCount = 0

        for (entry in localScan.files) {
            val filterDecision = filterEngine.evaluate(
                relativePath = entry.relativePath,
                sizeBytes = entry.sizeBytes,
                isHiddenDotfile = entry.isHidden,
                insideNomediaFolder = entry.insideNomediaFolder,
                connectionState = connectionState,
                targetServiceId = serviceId
            )
            when (filterDecision) {
                SyncItemEligibility.Allowed -> {
                    val privacyReason = syncPrivacyGuard.evaluateItemTransfer(
                        profile = profile,
                        serviceId = serviceId,
                        connectionState = connectionState,
                        localFsPath = entry.absoluteOrFsPath,
                        relativePath = entry.relativePath,
                        isHiddenDotfile = entry.isHidden,
                        insideNomediaFolder = entry.insideNomediaFolder,
                        vault = vaultContext,
                        isThumbnailsSourceRoot = isThumbnailsRoot
                    )
                    if (privacyReason != null) {
                        protectedSkippedCount++
                        filteredOrProtectedPaths += entry.relativePath
                    } else {
                        filteredLocal[entry.relativePath] = entry
                    }
                }
                is SyncItemEligibility.FilteredOut -> {
                    filteredOutCount++
                    filteredOrProtectedPaths += entry.relativePath
                }
                is SyncItemEligibility.ProtectedBlocked -> {
                    protectedSkippedCount++
                    filteredOrProtectedPaths += entry.relativePath
                }
            }
        }

        for (entry in remoteScan.files) {
            val relParent = entry.relativePath.substringBeforeLast('/', "")
            val localDirHasNomedia = "" in localScan.nomediaRelativeDirs ||
                (relParent.isNotEmpty() && isRelativeDirUnderNomedia(relParent, localScan.nomediaRelativeDirs))
            val effectiveInsideNomedia = entry.insideNomediaFolder || localDirHasNomedia
            val filterDecision = filterEngine.evaluate(
                relativePath = entry.relativePath,
                sizeBytes = entry.sizeBytes,
                isHiddenDotfile = entry.isHidden,
                insideNomediaFolder = effectiveInsideNomedia,
                connectionState = connectionState,
                targetServiceId = serviceId
            )
            when (filterDecision) {
                SyncItemEligibility.Allowed -> {
                    val normBase = ExplorerPathUtils.normalizePath(profile.localPath).trimEnd('/')
                    val syntheticLocalPath = "$normBase/${entry.relativePath}"
                    val privacyReason = syncPrivacyGuard.evaluateItemTransfer(
                        profile = profile,
                        serviceId = serviceId,
                        connectionState = connectionState,
                        localFsPath = syntheticLocalPath,
                        relativePath = entry.relativePath,
                        isHiddenDotfile = entry.isHidden,
                        insideNomediaFolder = effectiveInsideNomedia,
                        vault = vaultContext,
                        isThumbnailsSourceRoot = isThumbnailsRoot
                    )
                    if (privacyReason != null) {
                        protectedSkippedCount++
                        filteredOrProtectedPaths += entry.relativePath
                    } else {
                        filteredRemote[entry.relativePath] = entry
                    }
                }
                is SyncItemEligibility.FilteredOut -> {
                    filteredOutCount++
                    filteredOrProtectedPaths += entry.relativePath
                }
                is SyncItemEligibility.ProtectedBlocked -> {
                    protectedSkippedCount++
                    filteredOrProtectedPaths += entry.relativePath
                }
            }
        }

        // Scope ledger slice to this root's prefix (in SUBFOLDER_PER_SOURCE multi-root jobs) and mask out
        // excluded subfolder prefixes so Mirror & Two-Way sweeps NEVER delete files inside unchecked subfolders.
        val rawLedgerRows = folderSyncDao.getLedgerForProfile(profile.profileId)
        val ledgerByPath = rawLedgerRows.mapNotNull { row ->
            val unprefixedRel = if (ledgerPrefix.isEmpty()) {
                row.relativePath
            } else {
                if (!row.relativePath.startsWith(ledgerPrefix)) return@mapNotNull null
                row.relativePath.removePrefix(ledgerPrefix)
            }
            if (SyncFolderSelectionAlgebra.isRelativePathExcluded(unprefixedRel, excludedPrefixes)) {
                return@mapNotNull null
            }
            unprefixedRel to row.copy(relativePath = unprefixedRel)
        }.toMap()
        val allPaths = sortedSetOf<String>().apply {
            addAll(filteredLocal.keys)
            addAll(filteredRemote.keys)
            if (profile.syncMode == FolderSyncMode.TWO_WAY) {
                ledgerByPath.keys.filter { it !in filteredOrProtectedPaths }.forEach(::add)
            }
        }

        val willUpload = mutableListOf<PlannedSyncItem>()
        val willDownload = mutableListOf<PlannedSyncItem>()
        val willDelete = mutableListOf<PlannedSyncItem>()
        val conflicts = mutableListOf<PlannedSyncConflict>()
        val keepBothActions = mutableListOf<PlannedSyncItem>()
        val ledgerSeedItems = mutableListOf<PlannedSyncItem>()
        val hashConflictsRequiringPrompt = mutableListOf<SyncHashConflictCandidate>()
        var duplicateHashIgnoredCount = 0
        var unchangedCount = 0

        val occupiedPaths = LinkedHashSet<String>(filteredLocal.size + filteredRemote.size).apply {
            addAll(filteredLocal.keys)
            addAll(filteredRemote.keys)
        }
        val hashEvaluator = if (profile.useHashVerification) {
            FolderSyncHashEvaluator(
                profile = profile,
                localEndpoint = localEndpoint,
                provider = provider,
                hashStore = mirroredThumbDbStoreProvider()?.hashListStore,
                threshold = hashThresholdProvider(),
                connectionState = connectionState,
                ledgerByPath = ledgerByPath,
                mtimeToleranceMs = mtimeToleranceMs,
            )
        } else null

        for (relPath in allPaths) {
            if (relPath in filteredOrProtectedPaths) continue
            val local = filteredLocal[relPath]
            val remote = filteredRemote[relPath]
            val ledger = ledgerByPath[relPath]

            if (hashEvaluator != null && local != null && remote != null) {
                val handled = handleSameNameWithHashes(
                    profile = profile,
                    local = local,
                    remote = remote,
                    ledger = ledger,
                    evaluator = hashEvaluator,
                    mtimeToleranceMs = mtimeToleranceMs,
                    isInteractiveManualRun = isInteractiveManualRun,
                    conflictResolutions = conflictResolutions,
                    occupiedPaths = occupiedPaths,
                    filteredLocal = filteredLocal,
                    filteredRemote = filteredRemote,
                    willUpload = willUpload,
                    willDownload = willDownload,
                    keepBothActions = keepBothActions,
                    ledgerSeedItems = ledgerSeedItems,
                    conflicts = conflicts,
                    promptCandidates = hashConflictsRequiringPrompt,
                )
                if (handled == SameNameHashOutcome.UNCHANGED) {
                    unchangedCount++
                    continue
                }
                if (handled == SameNameHashOutcome.ACTION_SCHEDULED) {
                    continue
                }
            }

            when (profile.syncMode) {
                FolderSyncMode.TWO_WAY -> {
                    when {
                        local != null && remote == null && ledger == null -> {
                            willUpload += uploadItem(local, remoteTargetKey = null, reason = "New local file")
                        }
                        local == null && remote != null && ledger == null -> {
                            willDownload += downloadItem(remote, reason = "New remote file")
                        }
                        local != null && remote == null && ledger != null -> {
                            val localChanged = isLocalChanged(local, ledger)
                            if (localChanged) {
                                resolveTwoWayDeleteConflict(
                                    profile = profile,
                                    kind = SyncConflictKind.LOCAL_EDIT_REMOTE_DELETE,
                                    local = local,
                                    remote = null,
                                    ledger = ledger,
                                    willUpload = willUpload,
                                    willDelete = willDelete,
                                    conflicts = conflicts
                                )
                            } else {
                                willDelete += deleteLocalItem(
                                    entry = local,
                                    useRecycleBin = profile.useRecycleBinForLocalDeletes,
                                    remoteTargetKey = null,
                                    remoteSize = ledger.remoteSize,
                                    remoteSha1 = ledger.contentHash,
                                    reason = "Deleted on remote since last sync"
                                )
                            }
                        }
                        local == null && remote != null && ledger != null -> {
                            val remoteChanged = isRemoteChanged(remote, ledger)
                            if (remoteChanged) {
                                resolveTwoWayDeleteConflict(
                                    profile = profile,
                                    kind = SyncConflictKind.LOCAL_DELETE_REMOTE_EDIT,
                                    local = null,
                                    remote = remote,
                                    ledger = ledger,
                                    willDownload = willDownload,
                                    willDelete = willDelete,
                                    conflicts = conflicts
                                )
                            } else {
                                willDelete += deleteRemoteItem(
                                    remote = remote,
                                    reason = "Deleted locally since last sync"
                                )
                            }
                        }
                        local == null && remote == null && ledger != null -> {
                            // Both deleted outside sync -> prune stale ledger silently
                            willDelete += PlannedSyncItem(
                                relativePath = relPath,
                                parentFolder = parentFolderOf(relPath),
                                fileName = relPath.substringAfterLast('/'),
                                action = SyncActionType.SEED_LEDGER_ONLY
                            )
                            unchangedCount++
                        }
                        local != null && remote != null -> {
                            if (ledger != null) {
                                val localChanged = isLocalChanged(local, ledger)
                                val remoteChanged = isRemoteChanged(remote, ledger)
                                when {
                                    !localChanged && !remoteChanged -> unchangedCount++
                                    localChanged && !remoteChanged -> {
                                        willUpload += uploadItem(
                                            local = local,
                                            remoteTargetKey = remote.remoteTargetKey,
                                            reason = "Edited locally"
                                        )
                                    }
                                    !localChanged && remoteChanged -> {
                                        willDownload += downloadItem(
                                            remote = remote,
                                            localSize = local.sizeBytes,
                                            localMtime = local.lastModifiedMs,
                                            reason = "Edited remotely"
                                        )
                                    }
                                    else -> {
                                        if (areFilesLikelyEqual(localEndpoint, local, remote)) {
                                            ledgerSeedItems += seedItem(local, remote)
                                            unchangedCount++
                                        } else {
                                            resolveBothSidesConflict(
                                                profile = profile,
                                                nowMs = now,
                                                kind = SyncConflictKind.EDIT_EDIT,
                                                local = local,
                                                remote = remote,
                                                willUpload = willUpload,
                                                willDownload = willDownload,
                                                keepBothActions = keepBothActions,
                                                conflicts = conflicts
                                            )
                                        }
                                    }
                                }
                            } else {
                                // First baseline sync where both sides already have the file
                                if (areFilesLikelyEqual(localEndpoint, local, remote)) {
                                    ledgerSeedItems += seedItem(local, remote)
                                    unchangedCount++
                                } else {
                                    resolveBothSidesConflict(
                                        profile = profile,
                                        nowMs = now,
                                        kind = SyncConflictKind.PRE_EXISTING_DIVERGENT,
                                        local = local,
                                        remote = remote,
                                        willUpload = willUpload,
                                        willDownload = willDownload,
                                        keepBothActions = keepBothActions,
                                        conflicts = conflicts
                                    )
                                }
                            }
                        }
                    }
                }

                FolderSyncMode.UPLOAD_ONLY -> {
                    when {
                        local != null && remote == null -> {
                            willUpload += uploadItem(local, remoteTargetKey = null, reason = "New local file")
                        }
                        local != null && remote != null -> {
                            if (ledger != null) {
                                val localChanged = isLocalChanged(local, ledger)
                                val remoteChanged = isRemoteChanged(remote, ledger)
                                when {
                                    !localChanged -> unchangedCount++
                                    !remoteChanged -> willUpload += uploadItem(local, remote.remoteTargetKey, "Local file updated")
                                    areFilesLikelyEqual(localEndpoint, local, remote) -> {
                                        ledgerSeedItems += seedItem(local, remote)
                                        unchangedCount++
                                    }
                                    else -> resolveUploadOnlyConflict(
                                        profile = profile,
                                        nowMs = now,
                                        local = local,
                                        remote = remote,
                                        willUpload = willUpload,
                                        keepBothActions = keepBothActions,
                                        conflicts = conflicts
                                    )
                                }
                            } else {
                                if (areFilesLikelyEqual(localEndpoint, local, remote)) {
                                    ledgerSeedItems += seedItem(local, remote)
                                    unchangedCount++
                                } else {
                                    resolveUploadOnlyConflict(
                                        profile = profile,
                                        nowMs = now,
                                        local = local,
                                        remote = remote,
                                        willUpload = willUpload,
                                        keepBothActions = keepBothActions,
                                        conflicts = conflicts
                                    )
                                }
                            }
                        }
                    }
                }

                FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL -> {
                    when {
                        local != null && remote == null -> {
                            willUpload += PlannedSyncItem(
                                relativePath = local.relativePath,
                                parentFolder = parentFolderOf(local.relativePath),
                                fileName = local.fileName,
                                action = SyncActionType.UPLOAD_AND_DELETE_LOCAL,
                                bytesToTransfer = local.sizeBytes,
                                localSize = local.sizeBytes,
                                localMtime = local.lastModifiedMs,
                                deleteSide = SyncDeleteSide.LOCAL,
                                willUseRecycleBin = profile.useRecycleBinForLocalDeletes,
                                reason = "Upload & delete local after verification"
                            )
                        }
                        local != null && remote != null -> {
                            if (areFilesLikelyEqual(localEndpoint, local, remote)) {
                                willDelete += deleteLocalItem(
                                    entry = local,
                                    useRecycleBin = profile.useRecycleBinForLocalDeletes,
                                    remoteTargetKey = remote.remoteTargetKey,
                                    remoteSize = remote.sizeBytes,
                                    remoteSha1 = remote.sha1Hex,
                                    reason = "Verified match on remote • Safe to delete local"
                                )
                            } else {
                                resolveUploadThenDeleteConflict(
                                    profile = profile,
                                    nowMs = now,
                                    local = local,
                                    remote = remote,
                                    willUpload = willUpload,
                                    willDelete = willDelete,
                                    keepBothActions = keepBothActions,
                                    conflicts = conflicts
                                )
                            }
                        }
                    }
                }

                FolderSyncMode.UPLOAD_MIRROR -> {
                    when {
                        local != null && remote == null -> {
                            willUpload += uploadItem(local, remoteTargetKey = null, reason = "Upload to mirror")
                        }
                        local != null && remote != null -> {
                            val equal = (ledger != null && !isLocalChanged(local, ledger) && !isRemoteChanged(remote, ledger)) ||
                                areFilesLikelyEqual(localEndpoint, local, remote)
                            if (equal) {
                                if (ledger == null) ledgerSeedItems += seedItem(local, remote)
                                unchangedCount++
                            } else {
                                willUpload += uploadItem(local, remote.remoteTargetKey, "Overwrite remote to match local mirror")
                            }
                        }
                        local == null && remote != null -> {
                            willDelete += deleteRemoteItem(remote, "Extra remote file removed by Upload Mirror")
                        }
                    }
                }

                FolderSyncMode.DOWNLOAD_ONLY -> {
                    when {
                        local == null && remote != null -> {
                            willDownload += downloadItem(remote, reason = "New remote file")
                        }
                        local != null && remote != null -> {
                            if (ledger != null) {
                                val localChanged = isLocalChanged(local, ledger)
                                val remoteChanged = isRemoteChanged(remote, ledger)
                                when {
                                    !remoteChanged -> unchangedCount++
                                    !localChanged -> willDownload += downloadItem(
                                        remote = remote,
                                        localSize = local.sizeBytes,
                                        localMtime = local.lastModifiedMs,
                                        reason = "Remote file updated"
                                    )
                                    areFilesLikelyEqual(localEndpoint, local, remote) -> {
                                        ledgerSeedItems += seedItem(local, remote)
                                        unchangedCount++
                                    }
                                    else -> resolveDownloadOnlyConflict(
                                        profile = profile,
                                        nowMs = now,
                                        local = local,
                                        remote = remote,
                                        willDownload = willDownload,
                                        keepBothActions = keepBothActions,
                                        conflicts = conflicts
                                    )
                                }
                            } else {
                                if (areFilesLikelyEqual(localEndpoint, local, remote)) {
                                    ledgerSeedItems += seedItem(local, remote)
                                    unchangedCount++
                                } else {
                                    resolveDownloadOnlyConflict(
                                        profile = profile,
                                        nowMs = now,
                                        local = local,
                                        remote = remote,
                                        willDownload = willDownload,
                                        keepBothActions = keepBothActions,
                                        conflicts = conflicts
                                    )
                                }
                            }
                        }
                    }
                }

                FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE -> {
                    when {
                        local == null && remote != null -> {
                            willDownload += PlannedSyncItem(
                                relativePath = remote.relativePath,
                                parentFolder = parentFolderOf(remote.relativePath),
                                fileName = remote.fileName,
                                action = SyncActionType.DOWNLOAD_AND_DELETE_REMOTE,
                                bytesToTransfer = remote.sizeBytes,
                                remoteSize = remote.sizeBytes,
                                remoteMtime = remote.lastModifiedMs,
                                remoteTargetKey = remote.remoteTargetKey,
                                remoteEtagOrId = remote.toRevisionToken(),
                                remoteSha1 = remote.sha1Hex,
                                deleteSide = SyncDeleteSide.REMOTE,
                                reason = "Download & delete remote after local commit"
                            )
                        }
                        local != null && remote != null -> {
                            if (areFilesLikelyEqual(localEndpoint, local, remote)) {
                                willDelete += deleteRemoteItem(
                                    remote = remote,
                                    reason = "Verified match locally • Safe to delete remote"
                                )
                            } else {
                                resolveDownloadThenDeleteConflict(
                                    profile = profile,
                                    nowMs = now,
                                    local = local,
                                    remote = remote,
                                    willDownload = willDownload,
                                    willDelete = willDelete,
                                    keepBothActions = keepBothActions,
                                    conflicts = conflicts
                                )
                            }
                        }
                    }
                }

                FolderSyncMode.DOWNLOAD_MIRROR -> {
                    when {
                        local == null && remote != null -> {
                            willDownload += downloadItem(remote, reason = "Download to mirror")
                        }
                        local != null && remote != null -> {
                            val equal = (ledger != null && !isLocalChanged(local, ledger) && !isRemoteChanged(remote, ledger)) ||
                                areFilesLikelyEqual(localEndpoint, local, remote)
                            if (equal) {
                                if (ledger == null) ledgerSeedItems += seedItem(local, remote)
                                unchangedCount++
                            } else {
                                willDownload += downloadItem(
                                    remote = remote,
                                    localSize = local.sizeBytes,
                                    localMtime = local.lastModifiedMs,
                                    reason = "Overwrite local to match remote mirror"
                                )
                            }
                        }
                        local != null && remote == null -> {
                            willDelete += deleteLocalItem(
                                entry = local,
                                useRecycleBin = profile.useRecycleBinForLocalDeletes,
                                remoteTargetKey = null,
                                remoteSize = null,
                                remoteSha1 = null,
                                reason = "Extra local file removed by Download Mirror"
                            )
                        }
                    }
                }
            }
        }

        // Cross-path duplicate-hash ignore (exempts 0-byte files like .nomedia sentinels).
        val protectedRemoteDuplicatePaths = HashSet<String>()
        val protectedLocalDuplicatePaths = HashSet<String>()
        val remoteBySize = if (hashEvaluator != null && profile.ignoreDuplicateHashFiles) {
            filteredRemote.values.filter { it.sizeBytes > 0L }.groupBy { it.sizeBytes }
        } else emptyMap()
        val localBySize = if (hashEvaluator != null && profile.ignoreDuplicateHashFiles) {
            filteredLocal.values.filter { it.sizeBytes > 0L }.groupBy { it.sizeBytes }
        } else emptyMap()
        if (hashEvaluator != null && profile.ignoreDuplicateHashFiles) {
            if (willUpload.isNotEmpty() && remoteBySize.isNotEmpty()) {
                val keptUploads = ArrayList<PlannedSyncItem>(willUpload.size)
                for (item in willUpload) {
                    val localEntry = filteredLocal[item.relativePath]
                    val alreadyAtSamePath = filteredRemote[item.relativePath] != null
                    if (!alreadyAtSamePath && localEntry != null && localEntry.sizeBytes > 0L) {
                        val matched = hashEvaluator.findDuplicateOnRemote(localEntry, remoteBySize)
                        if (matched != null) {
                            duplicateHashIgnoredCount++
                            protectedRemoteDuplicatePaths += matched.relativePath
                            continue
                        }
                    }
                    keptUploads += item
                }
                willUpload.clear()
                willUpload.addAll(keptUploads)
            }
            if (willDownload.isNotEmpty() && localBySize.isNotEmpty()) {
                val keptDownloads = ArrayList<PlannedSyncItem>(willDownload.size)
                for (item in willDownload) {
                    val remoteEntry = filteredRemote[item.relativePath]
                    val alreadyAtSamePath = filteredLocal[item.relativePath] != null
                    if (!alreadyAtSamePath && remoteEntry != null && remoteEntry.sizeBytes > 0L) {
                        val matched = hashEvaluator.findDuplicateOnLocal(remoteEntry, localBySize)
                        if (matched != null) {
                            duplicateHashIgnoredCount++
                            protectedLocalDuplicatePaths += matched.relativePath
                            continue
                        }
                    }
                    keptDownloads += item
                }
                willDownload.clear()
                willDownload.addAll(keptDownloads)
            }
            // Protect any extra Mirror-delete candidate whose verified full SHA-256 matches a source file
            // (e.g., renamed duplicate or RENAME_KEEP_BOTH "(2)" sibling on subsequent mirror runs).
            for (item in willDelete) {
                if (!item.action.isDelete) continue
                if (item.deleteSide == SyncDeleteSide.REMOTE && item.relativePath !in protectedRemoteDuplicatePaths) {
                    val remoteExtra = filteredRemote[item.relativePath]
                    if (remoteExtra != null && remoteExtra.sizeBytes > 0L && localBySize.containsKey(remoteExtra.sizeBytes)) {
                        if (hashEvaluator.findDuplicateOnLocal(remoteExtra, localBySize) != null) {
                            protectedRemoteDuplicatePaths += item.relativePath
                        }
                    }
                } else if (item.deleteSide == SyncDeleteSide.LOCAL && item.relativePath !in protectedLocalDuplicatePaths) {
                    val localExtra = filteredLocal[item.relativePath]
                    if (localExtra != null && localExtra.sizeBytes > 0L && remoteBySize.containsKey(localExtra.sizeBytes)) {
                        if (hashEvaluator.findDuplicateOnRemote(localExtra, remoteBySize) != null) {
                            protectedLocalDuplicatePaths += item.relativePath
                        }
                    }
                }
            }
        }

        // Remove internal ledger-prune placeholder items and protect matched cross-path duplicates from Mirror deletes.
        val realDeletes = willDelete.filter { item ->
            if (!item.action.isDelete) return@filter false
            if (item.deleteSide == SyncDeleteSide.REMOTE && item.relativePath in protectedRemoteDuplicatePaths) return@filter false
            if (item.deleteSide == SyncDeleteSide.LOCAL && item.relativePath in protectedLocalDuplicatePaths) return@filter false
            true
        }
        val staleLedgerPrunePaths = willDelete.filter { it.action == SyncActionType.SEED_LEDGER_ONLY }
            .map { it.relativePath }

        // In UPLOAD_THEN_DELETE_LOCAL / DOWNLOAD_THEN_DELETE_REMOTE, offloading deletes one side *by design*
        // after transferring to the opposite side; MassDeleteCircuitBreaker protects mirror/two-way/pure deletions.
        val circuitBreakerCandidateDeletes = if (profile.syncMode.isOffloadMode) {
            emptyList()
        } else {
            realDeletes
        }
        val circuitBreakerAlert = MassDeleteCircuitBreaker.evaluate(
            profile = profile,
            plannedDeletes = circuitBreakerCandidateDeletes,
            eligibleLocalCount = filteredLocal.size,
            eligibleRemoteCount = filteredRemote.size,
            ledgerEntryCount = ledgerByPath.size
        )

        // Pre-validate StatFs free space for downloads & remote quota for uploads
        val totalDownloadBytes = willDownload.sumOf { it.bytesToTransfer } +
            keepBothActions.filter { profile.syncMode == FolderSyncMode.TWO_WAY || profile.syncMode == FolderSyncMode.DOWNLOAD_ONLY || profile.syncMode == FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE }
                .sumOf { it.remoteSize ?: 0L }
        val totalUploadBytes = willUpload.sumOf { it.bytesToTransfer } +
            keepBothActions.filter { profile.syncMode == FolderSyncMode.TWO_WAY || profile.syncMode == FolderSyncMode.UPLOAD_ONLY || profile.syncMode == FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL }
                .sumOf { it.localSize ?: 0L }

        val maxUploadItemBytes = maxOf(
            willUpload.maxOfOrNull { it.bytesToTransfer } ?: 0L,
            keepBothActions
                .filter {
                    profile.syncMode == FolderSyncMode.TWO_WAY ||
                        profile.syncMode == FolderSyncMode.UPLOAD_ONLY ||
                        profile.syncMode == FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL
                }
                .maxOfOrNull { it.localSize ?: 0L } ?: 0L
        )

        var preFlightBlockReason: String? = null
        var preFlightStatus: FolderSyncRunStatus? = null

        if (totalDownloadBytes > 0L && localSpaceProbe != null) {
            val localFree = localSpaceProbe.availableBytes(profile.localPath)
            val needed = totalDownloadBytes + RemoteTransferQueue.LOCAL_DISK_HEADROOM_BYTES
            if (localFree != null && localFree < needed) {
                preFlightBlockReason = appContext?.getString(
                    R.string.sync_engine_low_local_space,
                    ServiceQuotaMonitor.formatBytes(localFree),
                    ServiceQuotaMonitor.formatBytes(needed)
                ) ?: "Insufficient local disk space (${ServiceQuotaMonitor.formatBytes(localFree)} free, need ${ServiceQuotaMonitor.formatBytes(needed)})."
                preFlightStatus = FolderSyncRunStatus.FAILED
            }
        }

        if (preFlightBlockReason == null && serviceId != null && quotaMonitor != null) {
            if (totalUploadBytes > 0L) {
                when (val check = quotaMonitor.validateRemoteCapacity(serviceId, totalUploadBytes, isUpload = true, nowMs = now, maxItemBytes = maxUploadItemBytes)) {
                    is RemoteCapacityCheckResult.Rejected -> {
                        preFlightBlockReason = check.reason
                        preFlightStatus = FolderSyncRunStatus.FAILED
                    }
                    is RemoteCapacityCheckResult.DeferUntilTier1 -> {
                        preFlightBlockReason = check.reason
                        preFlightStatus = FolderSyncRunStatus.DEFERRED_TIER1
                    }
                    RemoteCapacityCheckResult.Allowed -> Unit
                }
            }
            if (preFlightBlockReason == null && totalDownloadBytes > 0L) {
                when (val check = quotaMonitor.validateRemoteCapacity(serviceId, totalDownloadBytes, isUpload = false, nowMs = now)) {
                    is RemoteCapacityCheckResult.Rejected -> {
                        preFlightBlockReason = check.reason
                        preFlightStatus = FolderSyncRunStatus.FAILED
                    }
                    is RemoteCapacityCheckResult.DeferUntilTier1 -> {
                        preFlightBlockReason = check.reason
                        preFlightStatus = FolderSyncRunStatus.DEFERRED_TIER1
                    }
                    RemoteCapacityCheckResult.Allowed -> Unit
                }
            }
        }

        val allPlannedForTree = buildList {
            addAll(willUpload)
            addAll(willDownload)
            addAll(realDeletes)
            addAll(keepBothActions)
        }
        val treeFolders = buildDiffTree(allPlannedForTree, conflicts)

        return FolderSyncPlan(
            profile = profile,
            generatedAtMs = now,
            activeTierLabel = activeTierLabel,
            connectionState = connectionState,
            willUpload = willUpload,
            willDownload = willDownload,
            willDelete = realDeletes,
            conflicts = conflicts,
            keepBothActions = keepBothActions,
            ledgerSeedItems = ledgerSeedItems,
            staleLedgerPathsToPrune = staleLedgerPrunePaths,
            treeFolders = treeFolders,
            scannedLocalCount = filteredLocal.size,
            scannedRemoteCount = filteredRemote.size,
            unchangedCount = unchangedCount,
            filteredOutCount = filteredOutCount,
            protectedSkippedCount = protectedSkippedCount,
            totalUploadBytes = totalUploadBytes,
            totalDownloadBytes = totalDownloadBytes,
            circuitBreakerAlert = circuitBreakerAlert,
            preFlightBlockReason = preFlightBlockReason,
            preFlightStatus = preFlightStatus,
            cachedLocalScan = localScan,
            existingRemoteDirs = remoteScan.existingDirectories,
            warnings = localScan.skippedWarnings,
            duplicateHashIgnoredCount = duplicateHashIgnoredCount,
            hashConflictsRequiringPrompt = hashConflictsRequiringPrompt,
        )
    }

    private fun isLocalChanged(local: LocalSyncFileEntry, ledger: SyncStateLedgerEntity): Boolean =
        isSyncLocalChanged(local, ledger, mtimeToleranceMs)

    private fun isRemoteChanged(remote: RemoteSyncFileEntry, ledger: SyncStateLedgerEntity): Boolean =
        isSyncRemoteChanged(remote, ledger, mtimeToleranceMs)

    private suspend fun areFilesLikelyEqual(
        localEndpoint: LocalSyncEndpoint,
        local: LocalSyncFileEntry,
        remote: RemoteSyncFileEntry
    ): Boolean {
        if (local.sizeBytes != remote.sizeBytes) return false
        if (remote.sha1Hex != null) {
            val localSha1 = runCatching { computeLocalSha1(localEndpoint, local.relativePath) }.getOrNull()
                ?: return false
            return localSha1.equals(remote.sha1Hex, ignoreCase = true)
        }
        if (local.lastModifiedMs > 0L && remote.lastModifiedMs > 0L) {
            return abs(local.lastModifiedMs - remote.lastModifiedMs) <= mtimeToleranceMs
        }
        return false
    }

    private fun blockedPlan(
        profile: SyncProfile,
        now: Long,
        reason: String,
        status: FolderSyncRunStatus,
        connectionState: TwoTierConnectionState? = null,
        tierLabel: String? = null
    ): FolderSyncPlan = FolderSyncPlan(
        profile = profile,
        generatedAtMs = now,
        activeTierLabel = tierLabel,
        connectionState = connectionState,
        willUpload = emptyList(),
        willDownload = emptyList(),
        willDelete = emptyList(),
        conflicts = emptyList(),
        preFlightBlockReason = reason,
        preFlightStatus = status
    )

    private fun buildDiffTree(
        items: List<PlannedSyncItem>,
        conflicts: List<PlannedSyncConflict>
    ): List<SyncDiffTreeFolder> {
        val itemsByFolder = items.groupBy { it.parentFolder }
        val conflictsByFolder = conflicts.groupBy { parentFolderOf(it.relativePath) }
        val folderPaths = (itemsByFolder.keys + conflictsByFolder.keys)
            .distinct()
            .sortedWith(compareBy<String>({ it != "/" }, { it.lowercase(Locale.US) }))

        return folderPaths.map { folder ->
            val folderItems = itemsByFolder[folder].orEmpty()
            val folderConflicts = conflictsByFolder[folder].orEmpty()
            SyncDiffTreeFolder(
                folderPath = folder,
                depth = if (folder == "/") 0 else folder.trim('/').split('/').size,
                uploadCount = folderItems.count { it.action.isUpload },
                downloadCount = folderItems.count { it.action.isDownload },
                deleteCount = folderItems.count { it.action.isDelete },
                conflictCount = folderConflicts.size,
                items = folderItems.sortedBy { it.fileName.lowercase(Locale.US) },
                conflicts = folderConflicts.sortedBy { it.relativePath.lowercase(Locale.US) }
            )
        }
    }
}
