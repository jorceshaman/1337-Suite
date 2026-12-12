package com.danielsapps.suite1337.core.remote.sync

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.transfer.LocalDiskSpaceProbe
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.SyncStateLedgerEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * MetaCtrl-style 7-mode folder synchronization engine pairing any local directory
 * ([LocalSyncEndpoint]) with any [SyncStorageProvider] (`SMB`, `SFTP`, `FTPS`, `WebDAV`,
 * `Immich`, `Google Drive`, `Dropbox`, `OneDrive`, `Box`, `S3`, or another `LocalStorageSyncProvider`).
 */
class FolderSyncEngine(
    private val folderSyncDao: FolderSyncDao,
    private val providerRegistry: SyncStorageProviderRegistry,
    private val localEndpointFactory: (SyncProfile) -> LocalSyncEndpoint,
    private val endpointResolver: TwoTierEndpointResolver? = null,
    private val networkMonitor: NetworkChangeMonitor? = null,
    private val transferPolicy: ServiceTransferPolicy = ServiceTransferPolicy(),
    private val quotaMonitor: ServiceQuotaMonitor? = null,
    private val privacyGuard: CloudAiPrivacyGuard = CloudAiPrivacyGuard(),
    private val localSpaceProbe: LocalDiskSpaceProbe? = null,
    private val activityHistoryRepository: ActivityHistoryRepository? = null,
    private val tempScratchRoot: File = File(System.getProperty("java.io.tmpdir") ?: "."),
    private val appPrivatePathsToBlock: Set<String> = emptySet(),
    private val mtimeToleranceMs: Long = DEFAULT_MTIME_TOLERANCE_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val maxRemoteDirs: Int = MAX_REMOTE_DIRS,
    private val appContext: Context? = null,
    private val unifiedTransferRegistry: UnifiedTransferRegistry? = null,
    private val mirroredThumbDbStoreProvider: () -> MirroredThumbDbStore? = { null },
    private val configuredThumbnailsRootProvider: () -> String? = { null },
    private val hashThresholdProvider: () -> com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold = {
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE
    },
) {
    private val syncPrivacyGuard = SyncPrivacyVaultGuard(privacyGuard)
    private val profileRunMutexes = ConcurrentHashMap<String, Mutex>()

    private val _activeProgressFlow = MutableStateFlow<FolderSyncProgress?>(null)
    val activeProgressFlow: StateFlow<FolderSyncProgress?> = _activeProgressFlow.asStateFlow()

    private val _activeProgressByProfileFlow = MutableStateFlow<Map<String, FolderSyncProgress>>(emptyMap())
    val activeProgressByProfileFlow: StateFlow<Map<String, FolderSyncProgress>> = _activeProgressByProfileFlow.asStateFlow()

    private fun publishProgress(progress: FolderSyncProgress) {
        _activeProgressFlow.value = progress
        _activeProgressByProfileFlow.update { it + (progress.profileId to progress) }
    }

    private val planner = FolderSyncPlanner(
        folderSyncDao = folderSyncDao,
        providerRegistry = providerRegistry,
        localEndpointFactory = localEndpointFactory,
        endpointResolver = endpointResolver,
        networkMonitor = networkMonitor,
        quotaMonitor = quotaMonitor,
        localSpaceProbe = localSpaceProbe,
        syncPrivacyGuard = syncPrivacyGuard,
        mtimeToleranceMs = mtimeToleranceMs,
        clockMs = clockMs,
        maxRemoteDirs = maxRemoteDirs,
        appContext = appContext,
        configuredThumbnailsRootProvider = configuredThumbnailsRootProvider,
        mirroredThumbDbStoreProvider = mirroredThumbDbStoreProvider,
        hashThresholdProvider = hashThresholdProvider,
    )
    private val multiRootCoordinator = FolderSyncMultiRootCoordinator(localEndpointFactory)
    private val executor = FolderSyncExecutor(
        transferPolicy = transferPolicy,
        endpointResolver = endpointResolver,
        tempScratchRoot = tempScratchRoot,
        mtimeToleranceMs = mtimeToleranceMs,
        clockMs = clockMs,
        appContext = appContext,
        unifiedTransferRegistry = unifiedTransferRegistry,
        mirroredThumbDbStoreProvider = mirroredThumbDbStoreProvider
    )

    private fun resolveProvider(profile: SyncProfile): SyncStorageProvider? =
        providerRegistry.resolveProviderFor(profile)

    suspend fun previewDryRun(
        profile: SyncProfile,
        vaultContext: PrivacyVaultContext = PrivacyVaultContext(appPrivateBlockedPaths = appPrivatePathsToBlock),
        isInteractiveManualRun: Boolean = true,
        conflictResolutions: Map<String, SameNameConflictChoice> = emptyMap(),
    ): FolderSyncPlan = withContext(Dispatchers.IO) {
        val effectiveVault = vaultContext.copy(
            appPrivateBlockedPaths = vaultContext.appPrivateBlockedPaths + appPrivatePathsToBlock
        )
        val roots = profile.effectiveSourceRoots
        if (roots.size >= 2 && profile.multiFolderLayoutMode == MultiFolderLayoutMode.MERGE_INTO_DESTINATION_ROOT) {
            return@withContext planner.computeSyncPlan(
                profile = profile,
                vaultContext = effectiveVault,
                forceCellularOverride = true,
                localEndpointOverride = multiRootCoordinator.buildMergedEndpoint(profile),
                excludedPrefixesOverride = emptySet(),
                isInteractiveManualRun = isInteractiveManualRun,
                conflictResolutions = conflictResolutions,
            )
        }
        if (roots.size >= 2) {
            val slices = multiRootCoordinator.expandSubfolderSlices(profile)
            val slicePlans = slices.map { slice ->
                slice to planner.computeSyncPlan(
                    profile = slice.rootProfile,
                    vaultContext = effectiveVault,
                    forceCellularOverride = true,
                    excludedPrefixesOverride = slice.excludedPrefixes,
                    ledgerPrefix = slice.ledgerPrefix,
                    isInteractiveManualRun = isInteractiveManualRun,
                    conflictResolutions = conflictResolutions,
                )
            }
            return@withContext multiRootCoordinator.aggregatePlans(profile, slicePlans)
        }
        planner.computeSyncPlan(
            profile = profile,
            vaultContext = effectiveVault,
            forceCellularOverride = true,
            isInteractiveManualRun = isInteractiveManualRun,
            conflictResolutions = conflictResolutions,
        )
    }

    suspend fun executeProfileSync(
        profileId: String,
        vaultContext: PrivacyVaultContext = PrivacyVaultContext(appPrivateBlockedPaths = appPrivatePathsToBlock),
        forceCellularOverride: Boolean = false,
        approveCircuitBreakerOnce: Boolean = false,
        isStopped: () -> Boolean = { false },
        isInteractiveManualRun: Boolean = false,
        conflictResolutions: Map<String, SameNameConflictChoice> = emptyMap(),
    ): FolderSyncExecutionSummary {
        val entity = folderSyncDao.getProfileById(profileId)
            ?: return FolderSyncExecutionSummary(
                profileId = profileId,
                profileName = "Unknown Profile",
                status = FolderSyncRunStatus.FAILED,
                errors = listOf(appContext?.getString(R.string.sync_engine_profile_not_found) ?: "Sync profile not found."),
                summaryMessage = appContext?.getString(R.string.sync_engine_profile_not_found) ?: "Sync profile not found."
            )
        return executeSync(
            profile = entity.toDomain(),
            vaultContext = vaultContext,
            forceCellularOverride = forceCellularOverride,
            approveCircuitBreakerOnce = approveCircuitBreakerOnce,
            isStopped = isStopped,
            isInteractiveManualRun = isInteractiveManualRun,
            conflictResolutions = conflictResolutions,
        )
    }

    suspend fun executeSync(
        profile: SyncProfile,
        vaultContext: PrivacyVaultContext = PrivacyVaultContext(appPrivateBlockedPaths = appPrivatePathsToBlock),
        forceCellularOverride: Boolean = false,
        approveCircuitBreakerOnce: Boolean = false,
        isStopped: () -> Boolean = { false },
        isInteractiveManualRun: Boolean = false,
        conflictResolutions: Map<String, SameNameConflictChoice> = emptyMap(),
    ): FolderSyncExecutionSummary = withContext(Dispatchers.IO) {
        val runMutex = profileRunMutexes.computeIfAbsent(profile.profileId) { Mutex() }
        if (!runMutex.tryLock()) {
            return@withContext FolderSyncExecutionSummary(
                profileId = profile.profileId,
                profileName = profile.name,
                status = FolderSyncRunStatus.CHECKPOINTED,
                wasCheckpointed = true,
                summaryMessage = appContext?.getString(R.string.sync_engine_already_in_progress, profile.name)
                    ?: "Skipped: sync already in progress for ${profile.name}"
            )
        }
        val startedAt = clockMs()
        val effectiveVault = vaultContext.copy(
            appPrivateBlockedPaths = vaultContext.appPrivateBlockedPaths + appPrivatePathsToBlock
        )

        var flushPendingLedger: (suspend () -> Unit)? = null

        try {
            val roots = profile.effectiveSourceRoots
            if (roots.size >= 2 && profile.multiFolderLayoutMode == MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE) {
                val effectiveMultiResolutions = conflictResolutions.ifEmpty {
                    FolderSyncConflictResolutionStore.consumeResolutions(profile.profileId)
                }
                return@withContext executeMultiRootSubfolders(
                    profile = profile,
                    startedAt = startedAt,
                    effectiveVault = effectiveVault,
                    forceCellularOverride = forceCellularOverride,
                    approveCircuitBreakerOnce = approveCircuitBreakerOnce,
                    isStopped = isStopped,
                    isInteractiveManualRun = isInteractiveManualRun,
                    conflictResolutions = effectiveMultiResolutions,
                )
            }
            val isMergedMultiRoot = roots.size >= 2 &&
                profile.multiFolderLayoutMode == MultiFolderLayoutMode.MERGE_INTO_DESTINATION_ROOT
            val localEndpoint = if (isMergedMultiRoot) {
                multiRootCoordinator.buildMergedEndpoint(profile)
            } else {
                localEndpointFactory(profile)
            }
            val singleExcluded = if (isMergedMultiRoot) emptySet() else {
                SyncFolderSelectionAlgebra.excludedRelativePrefixesForRoot(
                    rootPath = roots.firstOrNull() ?: profile.localPath,
                    excludedSubfolders = profile.excludedSubfolders
                )
            }
            val effectiveResolutions = conflictResolutions.ifEmpty {
                FolderSyncConflictResolutionStore.consumeResolutions(profile.profileId)
            }
            val plan = planner.computeSyncPlan(
                profile = profile,
                vaultContext = effectiveVault,
                forceCellularOverride = forceCellularOverride,
                localEndpointOverride = localEndpoint,
                excludedPrefixesOverride = singleExcluded,
                isInteractiveManualRun = isInteractiveManualRun,
                conflictResolutions = effectiveResolutions,
            )

            if (plan.preFlightBlockReason != null) {
                val blockedStatus = plan.preFlightStatus ?: FolderSyncRunStatus.FAILED
                return@withContext persistAndFinishSummary(
                    profile = profile,
                    startedAt = startedAt,
                    status = blockedStatus,
                    protectedSkipped = plan.protectedSkippedCount,
                    errors = listOf(plan.preFlightBlockReason),
                    summaryMessage = plan.preFlightBlockReason
                )
            }

            if (plan.circuitBreakerAlert != null && !approveCircuitBreakerOnce) {
                return@withContext persistAndFinishSummary(
                    profile = profile,
                    startedAt = startedAt,
                    status = FolderSyncRunStatus.CIRCUIT_BREAKER_TRIPPED,
                    protectedSkipped = plan.protectedSkippedCount,
                    circuitBreakerAlert = plan.circuitBreakerAlert,
                    errors = listOf(plan.circuitBreakerAlert.message),
                    summaryMessage = plan.circuitBreakerAlert.message
                )
            }

            val provider = resolveProvider(profile)
                ?: return@withContext persistAndFinishSummary(
                    profile = profile,
                    startedAt = startedAt,
                    status = FolderSyncRunStatus.FAILED,
                    errors = listOf(
                        appContext?.getString(R.string.sync_engine_provider_unavailable, profile.remoteProviderId)
                            ?: "Remote provider '${profile.remoteProviderId}' is unavailable."
                    ),
                    summaryMessage = appContext?.getString(R.string.sync_engine_provider_unavailable, profile.remoteProviderId)
                        ?: "Remote provider unavailable"
                )

            // Seed baseline entries for files already identical on both sides & prune orphaned ledger rows
            if (plan.ledgerSeedItems.isNotEmpty()) {
                val now = clockMs()
                folderSyncDao.upsertLedgerEntriesChunked(
                    plan.ledgerSeedItems.map { item ->
                        SyncStateLedgerEntity(
                            profileId = profile.profileId,
                            relativePath = item.relativePath,
                            localMtime = item.localMtime ?: 0L,
                            localSize = item.localSize ?: 0L,
                            remoteIdOrEtag = item.remoteEtagOrId.orEmpty(),
                            remoteMtime = item.remoteMtime ?: 0L,
                            remoteSize = item.remoteSize ?: 0L,
                            contentHash = item.contentSha256 ?: item.remoteSha1,
                            syncedAtMs = now
                        )
                    }
                )
            }
            if (plan.staleLedgerPathsToPrune.isNotEmpty()) {
                folderSyncDao.deleteLedgerPathsChunked(profile.profileId, plan.staleLedgerPathsToPrune)
            }

            if (!plan.hasAnyWork) {
                val ctx = appContext
                val summaryMsg = if (ctx != null) {
                    val parts = mutableListOf<String>()
                    parts += ctx.resources.getQuantityString(R.plurals.sync_engine_unchanged_count, plan.unchangedCount, plan.unchangedCount)
                    if (plan.flaggedConflictCount > 0) {
                        parts += ctx.resources.getQuantityString(
                            R.plurals.sync_engine_conflicts_flagged_count,
                            plan.flaggedConflictCount,
                            plan.flaggedConflictCount
                        )
                    }
                    if (plan.protectedSkippedCount > 0) {
                        parts += ctx.resources.getQuantityString(
                            R.plurals.sync_engine_protected_skipped_count,
                            plan.protectedSkippedCount,
                            plan.protectedSkippedCount
                        )
                    }
                    ctx.getString(R.string.sync_engine_up_to_date_detail, parts.joinToString(", "))
                } else {
                    buildString {
                        append("Up to date (${plan.unchangedCount} unchanged")
                        if (plan.flaggedConflictCount > 0) {
                            append(", ${plan.flaggedConflictCount} conflicts flagged")
                        }
                        if (plan.protectedSkippedCount > 0) {
                            append(", ${plan.protectedSkippedCount} protected skipped")
                        }
                        append(')')
                    }
                }
                val finalStatus = if (plan.flaggedConflictCount > 0) {
                    FolderSyncRunStatus.CONFLICTS_FLAGGED
                } else {
                    FolderSyncRunStatus.SUCCEEDED
                }
                return@withContext persistAndFinishSummary(
                    profile = profile,
                    startedAt = startedAt,
                    status = finalStatus,
                    conflictsFlagged = plan.flaggedConflictCount,
                    protectedSkipped = plan.protectedSkippedCount,
                    warnings = plan.warnings,
                    summaryMessage = summaryMsg,
                    duplicateHashIgnoredCount = plan.duplicateHashIgnoredCount,
                )
            }

            val localScan = plan.cachedLocalScan ?: localEndpoint.scanFiles(singleExcluded)
            val ledgerWriter = SyncLedgerWriter(folderSyncDao, profile.profileId)
            flushPendingLedger = { ledgerWriter.flush(force = true) }

            val outcome = executor.execute(
                profile = profile,
                plan = plan,
                provider = provider,
                localEndpoint = localEndpoint,
                localScan = localScan,
                ledger = ledgerWriter,
                isStopped = isStopped,
                publishProgress = ::publishProgress
            )

            if (outcome.checkpointed) {
                val fallbackSuffix = if (outcome.workerStoppedBetweenDeletes) " (worker stopped)" else ""
                return@withContext persistAndFinishSummary(
                    profile = profile,
                    startedAt = startedAt,
                    status = FolderSyncRunStatus.CHECKPOINTED,
                    uploaded = outcome.uploaded,
                    downloaded = outcome.downloaded,
                    deletedLocal = outcome.deletedLocal,
                    movedToRecycleBin = outcome.recycledLocal,
                    deletedRemote = outcome.deletedRemote,
                    conflictsResolved = outcome.conflictsResolved,
                    conflictsFlagged = plan.flaggedConflictCount,
                    protectedSkipped = plan.protectedSkippedCount,
                    bytesUploaded = outcome.bytesUploaded,
                    bytesDownloaded = outcome.bytesDownloaded,
                    wasCheckpointed = true,
                    errors = outcome.errors,
                    warnings = outcome.warnings,
                    summaryMessage = appContext?.getString(
                        R.string.sync_engine_checkpointed_progress,
                        outcome.completedItems,
                        outcome.totalItems
                    ) ?: "Checkpointed at ${outcome.completedItems}/${outcome.totalItems} items$fallbackSuffix"
                )
            }

            val totalDeleted = outcome.deletedLocal + outcome.deletedRemote
            val finalStatus = when {
                outcome.errors.isNotEmpty() &&
                    (outcome.uploaded + outcome.downloaded + totalDeleted + outcome.conflictsResolved) == 0 ->
                    FolderSyncRunStatus.FAILED
                outcome.errors.isNotEmpty() -> FolderSyncRunStatus.PARTIAL
                plan.flaggedConflictCount > 0 -> FolderSyncRunStatus.CONFLICTS_FLAGGED
                else -> FolderSyncRunStatus.SUCCEEDED
            }
            val summaryMessage = buildSummaryMessage(
                uploaded = outcome.uploaded,
                downloaded = outcome.downloaded,
                deletedLocal = outcome.deletedLocal,
                recycledLocal = outcome.recycledLocal,
                deletedRemote = outcome.deletedRemote,
                conflictsResolved = outcome.conflictsResolved,
                conflictsFlagged = plan.flaggedConflictCount,
                protectedSkipped = plan.protectedSkippedCount,
                errorCount = outcome.errors.size
            )
            persistAndFinishSummary(
                profile = profile,
                startedAt = startedAt,
                status = finalStatus,
                uploaded = outcome.uploaded,
                downloaded = outcome.downloaded,
                deletedLocal = outcome.deletedLocal,
                movedToRecycleBin = outcome.recycledLocal,
                deletedRemote = outcome.deletedRemote,
                conflictsResolved = outcome.conflictsResolved,
                conflictsFlagged = plan.flaggedConflictCount,
                protectedSkipped = plan.protectedSkippedCount,
                bytesUploaded = outcome.bytesUploaded,
                bytesDownloaded = outcome.bytesDownloaded,
                errors = outcome.errors,
                warnings = outcome.warnings,
                summaryMessage = summaryMessage,
                duplicateHashIgnoredCount = plan.duplicateHashIgnoredCount,
            )
        } catch (ce: CancellationException) {
            runCatching { flushPendingLedger?.invoke() }
            persistAndFinishSummary(
                profile = profile,
                startedAt = startedAt,
                status = FolderSyncRunStatus.CHECKPOINTED,
                wasCheckpointed = true,
                summaryMessage = appContext?.getString(R.string.sync_engine_checkpointed_stopped)
                    ?: "Checkpointed (worker stopped)"
            )
        } catch (t: Throwable) {
            runCatching { flushPendingLedger?.invoke() }
            val msg = t.message ?: t.javaClass.simpleName
            persistAndFinishSummary(
                profile = profile,
                startedAt = startedAt,
                status = FolderSyncRunStatus.FAILED,
                errors = listOf(msg),
                summaryMessage = msg
            )
        } finally {
            _activeProgressFlow.update { current ->
                if (current?.profileId == profile.profileId) null else current
            }
            _activeProgressByProfileFlow.update { it - profile.profileId }
            runMutex.unlock()
        }
    }

    private suspend fun executeMultiRootSubfolders(
        profile: SyncProfile,
        startedAt: Long,
        effectiveVault: PrivacyVaultContext,
        forceCellularOverride: Boolean,
        approveCircuitBreakerOnce: Boolean,
        isStopped: () -> Boolean,
        isInteractiveManualRun: Boolean = false,
        conflictResolutions: Map<String, SameNameConflictChoice> = emptyMap(),
    ): FolderSyncExecutionSummary {
        val provider = resolveProvider(profile)
            ?: return persistAndFinishSummary(
                profile = profile,
                startedAt = startedAt,
                status = FolderSyncRunStatus.FAILED,
                errors = listOf("Remote provider '${profile.remoteProviderId}' is unavailable."),
                summaryMessage = "Remote provider unavailable"
            )
        val slices = multiRootCoordinator.expandSubfolderSlices(profile)
        var totalUp = 0
        var totalDown = 0
        var totalDelLocal = 0
        var totalRecycled = 0
        var totalDelRemote = 0
        var totalResolved = 0
        var totalFlagged = 0
        var totalProtected = 0
        var totalDupHashIgnored = 0
        var totalBytesUp = 0L
        var totalBytesDown = 0L
        var anyCheckpointed = false
        val allErrors = mutableListOf<String>()
        val allWarnings = mutableListOf<String>()
        var alertOut: CircuitBreakerAlert? = null
        var blockedStatus: FolderSyncRunStatus? = null

        for (slice in slices) {
            if (isStopped()) {
                anyCheckpointed = true
                break
            }
            val rootEndpoint = localEndpointFactory(slice.rootProfile)
            val slicePrefix = slice.displayPrefix
            val sliceResolutions = if (slicePrefix.isEmpty()) {
                conflictResolutions
            } else {
                conflictResolutions.entries
                    .filter { it.key.startsWith(slicePrefix) }
                    .associate { it.key.removePrefix(slicePrefix) to it.value }
            }
            val plan = planner.computeSyncPlan(
                profile = slice.rootProfile,
                vaultContext = effectiveVault,
                forceCellularOverride = forceCellularOverride,
                localEndpointOverride = rootEndpoint,
                excludedPrefixesOverride = slice.excludedPrefixes,
                ledgerPrefix = slice.ledgerPrefix,
                isInteractiveManualRun = isInteractiveManualRun,
                conflictResolutions = sliceResolutions,
            )
            allWarnings += plan.warnings
            totalProtected += plan.protectedSkippedCount
            totalFlagged += plan.flaggedConflictCount
            totalDupHashIgnored += plan.duplicateHashIgnoredCount
            if (plan.preFlightBlockReason != null) {
                allErrors += "${slice.displayPrefix}${plan.preFlightBlockReason}"
                if (blockedStatus == null) blockedStatus = plan.preFlightStatus ?: FolderSyncRunStatus.FAILED
                continue
            }
            if (plan.circuitBreakerAlert != null && !approveCircuitBreakerOnce) {
                alertOut = plan.circuitBreakerAlert
                allErrors += "${slice.displayPrefix}${plan.circuitBreakerAlert.message}"
                continue
            }
            if (plan.ledgerSeedItems.isNotEmpty()) {
                val now = clockMs()
                folderSyncDao.upsertLedgerEntriesChunked(
                    plan.ledgerSeedItems.map { item ->
                        SyncStateLedgerEntity(
                            profileId = profile.profileId,
                            relativePath = "${slice.ledgerPrefix}${item.relativePath}",
                            localMtime = item.localMtime ?: 0L,
                            localSize = item.localSize ?: 0L,
                            remoteIdOrEtag = item.remoteEtagOrId.orEmpty(),
                            remoteMtime = item.remoteMtime ?: 0L,
                            remoteSize = item.remoteSize ?: 0L,
                            contentHash = item.contentSha256 ?: item.remoteSha1,
                            syncedAtMs = now
                        )
                    }
                )
            }
            if (plan.staleLedgerPathsToPrune.isNotEmpty()) {
                folderSyncDao.deleteLedgerPathsChunked(
                    profile.profileId,
                    plan.staleLedgerPathsToPrune.map { "${slice.ledgerPrefix}$it" }
                )
            }
            if (!plan.hasAnyWork) continue
            val localScan = plan.cachedLocalScan ?: rootEndpoint.scanFiles(slice.excludedPrefixes)
            val ledgerWriter = SyncLedgerWriter(
                folderSyncDao = folderSyncDao,
                profileId = profile.profileId,
                ledgerPrefix = slice.ledgerPrefix
            )
            val outcome = executor.execute(
                profile = slice.rootProfile,
                plan = plan,
                provider = provider,
                localEndpoint = rootEndpoint,
                localScan = localScan,
                ledger = ledgerWriter,
                isStopped = isStopped,
                publishProgress = { prog -> publishProgress(prog.copy(profileId = profile.profileId, profileName = profile.name)) }
            )
            totalUp += outcome.uploaded
            totalDown += outcome.downloaded
            totalDelLocal += outcome.deletedLocal
            totalRecycled += outcome.recycledLocal
            totalDelRemote += outcome.deletedRemote
            totalResolved += outcome.conflictsResolved
            totalBytesUp += outcome.bytesUploaded
            totalBytesDown += outcome.bytesDownloaded
            allErrors += outcome.errors.map { "${slice.displayPrefix}$it" }
            allWarnings += outcome.warnings
            if (outcome.checkpointed) anyCheckpointed = true
        }

        val finalStatus = when {
            alertOut != null -> FolderSyncRunStatus.CIRCUIT_BREAKER_TRIPPED
            anyCheckpointed -> FolderSyncRunStatus.CHECKPOINTED
            allErrors.isNotEmpty() && (totalUp + totalDown + totalDelLocal + totalDelRemote + totalResolved) == 0 ->
                blockedStatus ?: FolderSyncRunStatus.FAILED
            allErrors.isNotEmpty() -> FolderSyncRunStatus.PARTIAL
            totalFlagged > 0 -> FolderSyncRunStatus.CONFLICTS_FLAGGED
            else -> FolderSyncRunStatus.SUCCEEDED
        }
        val msg = buildSummaryMessage(
            uploaded = totalUp,
            downloaded = totalDown,
            deletedLocal = totalDelLocal,
            recycledLocal = totalRecycled,
            deletedRemote = totalDelRemote,
            conflictsResolved = totalResolved,
            conflictsFlagged = totalFlagged,
            protectedSkipped = totalProtected,
            errorCount = allErrors.size
        )
        return persistAndFinishSummary(
            profile = profile,
            startedAt = startedAt,
            status = finalStatus,
            uploaded = totalUp,
            downloaded = totalDown,
            deletedLocal = totalDelLocal,
            movedToRecycleBin = totalRecycled,
            deletedRemote = totalDelRemote,
            conflictsResolved = totalResolved,
            conflictsFlagged = totalFlagged,
            protectedSkipped = totalProtected,
            bytesUploaded = totalBytesUp,
            bytesDownloaded = totalBytesDown,
            wasCheckpointed = anyCheckpointed,
            circuitBreakerAlert = alertOut,
            errors = allErrors,
            warnings = allWarnings,
            summaryMessage = msg,
            duplicateHashIgnoredCount = totalDupHashIgnored,
        )
    }

    private suspend fun persistAndFinishSummary(
        profile: SyncProfile,
        startedAt: Long,
        status: FolderSyncRunStatus,
        uploaded: Int = 0,
        downloaded: Int = 0,
        deletedLocal: Int = 0,
        movedToRecycleBin: Int = 0,
        deletedRemote: Int = 0,
        conflictsResolved: Int = 0,
        conflictsFlagged: Int = 0,
        protectedSkipped: Int = 0,
        bytesUploaded: Long = 0L,
        bytesDownloaded: Long = 0L,
        wasCheckpointed: Boolean = false,
        circuitBreakerAlert: CircuitBreakerAlert? = null,
        errors: List<String> = emptyList(),
        warnings: List<String> = emptyList(),
        summaryMessage: String,
        duplicateHashIgnoredCount: Int = 0,
    ): FolderSyncExecutionSummary {
        val finishedAt = clockMs()
        val totalDeleted = deletedLocal + deletedRemote
        val totalConflicts = conflictsResolved + conflictsFlagged
        withContext(NonCancellable) {
            val serviceId = resolveProvider(profile)?.remoteServiceId ?: profile.remoteServiceId
            if (serviceId != null && (bytesUploaded > 0L || bytesDownloaded > 0L)) {
                runCatching {
                    quotaMonitor?.recordTransferCompleted(
                        serviceId = serviceId,
                        uploadedBytes = bytesUploaded,
                        downloadedBytes = bytesDownloaded,
                        timestampMs = finishedAt
                    )
                }
            }
            folderSyncDao.updateRunOutcome(
                profileId = profile.profileId,
                lastSyncAtMs = finishedAt,
                status = status.name,
                summary = summaryMessage,
                uploaded = uploaded,
                downloaded = downloaded,
                deleted = totalDeleted,
                conflicts = totalConflicts,
                updatedAtMs = finishedAt
            )

            if (!wasCheckpointed &&
                status != FolderSyncRunStatus.DEFERRED_TIER1 &&
                status != FolderSyncRunStatus.WAITING_WIFI
            ) {
                runCatching {
                    val modeName = appContext?.let { it.getString(modeLabelRes(profile.syncMode)) } ?: profile.syncMode.label
                    activityHistoryRepository?.recordCompleted(
                        id = "fsync:${profile.profileId}:$finishedAt",
                        category = ActivityCategory.SYNC,
                        title = appContext?.getString(R.string.sync_engine_history_title, profile.name)
                            ?: "Folder Sync: ${profile.name}",
                        subtitle = appContext?.getString(
                            R.string.sync_engine_history_subtitle,
                            modeName,
                            profile.localPath,
                            profile.normalizedRemotePath
                        ) ?: "${profile.syncMode.label} • ${profile.localPath} ↔ ${profile.normalizedRemotePath}",
                        status = status.label,
                        serviceId = profile.remoteServiceId?.id ?: profile.remoteProviderId,
                        engineOrTierLabel = profile.syncMode.shortBadge,
                        outputUriStrings = listOf(profile.localPath),
                        rerunType = ActivityRerunType.FOLDER_SYNC,
                        rerunPayload = profile.profileId,
                        bytesProcessed = bytesUploaded + bytesDownloaded,
                        durationMs = (finishedAt - startedAt).coerceAtLeast(0L),
                        errorMessage = errors.firstOrNull(),
                        completedAtMs = finishedAt
                    )
                }
            }
        }

        return FolderSyncExecutionSummary(
            profileId = profile.profileId,
            profileName = profile.name,
            status = status,
            uploadedCount = uploaded,
            downloadedCount = downloaded,
            deletedLocalCount = deletedLocal,
            movedToRecycleBinCount = movedToRecycleBin,
            deletedRemoteCount = deletedRemote,
            conflictsResolvedCount = conflictsResolved,
            conflictsFlaggedCount = conflictsFlagged,
            protectedSkippedCount = protectedSkipped,
            bytesUploaded = bytesUploaded,
            bytesDownloaded = bytesDownloaded,
            durationMs = (finishedAt - startedAt).coerceAtLeast(0L),
            wasCheckpointed = wasCheckpointed,
            circuitBreakerAlert = circuitBreakerAlert,
            errors = errors,
            warnings = warnings,
            summaryMessage = summaryMessage,
            duplicateHashIgnoredCount = duplicateHashIgnoredCount,
        )
    }

    private fun buildSummaryMessage(
        uploaded: Int,
        downloaded: Int,
        deletedLocal: Int,
        recycledLocal: Int,
        deletedRemote: Int,
        conflictsResolved: Int,
        conflictsFlagged: Int,
        protectedSkipped: Int,
        errorCount: Int
    ): String {
        val parts = mutableListOf<String>()
        if (uploaded > 0) parts += "↑ $uploaded uploaded"
        if (downloaded > 0) parts += "↓ $downloaded downloaded"
        if (deletedLocal > 0) {
            val suffix = if (recycledLocal > 0) " ($recycledLocal recycled)" else ""
            parts += "$deletedLocal local deleted$suffix"
        }
        if (deletedRemote > 0) parts += "$deletedRemote remote deleted"
        if (conflictsResolved > 0) parts += "$conflictsResolved conflicts resolved"
        if (conflictsFlagged > 0) parts += "$conflictsFlagged conflicts flagged"
        if (protectedSkipped > 0) parts += "$protectedSkipped protected skipped"
        if (errorCount > 0) parts += "$errorCount failed"
        return if (parts.isEmpty()) {
            appContext?.getString(R.string.sync_engine_up_to_date) ?: "Up to date"
        } else {
            parts.joinToString(" • ")
        }
    }

    companion object {
        const val DEFAULT_MTIME_TOLERANCE_MS = 2_000L
        private const val MAX_REMOTE_DIRS = 4_096
    }
}
