package com.danielsapps.suite1337.core.transfer

import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.HistoryRetentionPolicy
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryEntity
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.ResumableTransferEntity
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlin.math.abs

enum class UnifiedHistorySource {
    ACTIVITY_HISTORY,
    RESUMABLE_TRANSFER,
    EDIT_CONVERSION,
    FOLDER_SYNC
}

enum class UnifiedHistoryCategory {
    ALL,
    TRANSFERS,
    SYNC,
    EDITS_ARCHIVES,
    AI_PASSES,
    CONVERSIONS_SYSTEM
}

enum class UnifiedHistoryStatus {
    COMPLETED,
    FAILED,
    CANCELLED;

    companion object {
        fun fromRaw(raw: String?): UnifiedHistoryStatus {
            val upper = raw?.trim()?.uppercase().orEmpty()
            return when {
                "CANCEL" in upper -> CANCELLED
                "FAIL" in upper || "ERROR" in upper -> FAILED
                else -> COMPLETED
            }
        }
    }
}

data class UnifiedHistoryRecord(
    val compositeId: String,
    val rawId: String,
    val source: UnifiedHistorySource,
    val category: UnifiedHistoryCategory,
    val status: UnifiedHistoryStatus,
    val title: String,
    val subtitle: String,
    val mechanismLabel: String,
    val serviceId: String? = null,
    val engineOrTierLabel: String? = null,
    val primaryOutputUri: String? = null,
    val destParentUri: String? = null,
    val destDisplayName: String? = null,
    val bytesProcessed: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null,
    val completedAtMs: Long = 0L,
    val activityEntity: ActivityHistoryEntity? = null,
    val transferEntity: ResumableTransferEntity? = null,
    val isPrivateOrHidden: Boolean = false
)

data class UnifiedHistoryFilterState(
    val category: UnifiedHistoryCategory = UnifiedHistoryCategory.ALL,
    val mechanismLabel: String? = null,
    val searchQuery: String = ""
)

/**
 * Unified Tab 3 (*History*) coordinator merging legacy Room `activity_history`, finalized
 * `resumable_transfers` (`COMPLETED`/`FAILED`), terminal [UnifiedEditConversionRegistry] jobs,
 * and historical `folder_sync_profiles` snapshots into one reverse-chronological log.
 *
 * All delete/purge operations are strictly **log-only** and never delete user files.
 */
class TransferConversionHistoryManager(
    private val activityHistoryRepository: ActivityHistoryRepository,
    private val resumableTransferLedger: ResumableTransferLedger,
    private val editConversionRegistry: UnifiedEditConversionRegistry?,
    private val folderSyncDao: FolderSyncDao?,
    private val settingsPreferences: AppSettingsPreferences,
    private val hiddenLanRootsProvider: () -> Set<String> = { emptySet() },
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val suppressedSyncKeys = MutableStateFlow<Set<String>>(emptySet())

    fun observeHistory(
        filterFlow: Flow<UnifiedHistoryFilterState>,
        nowMsProvider: () -> Long = clockMs
    ): Flow<List<UnifiedHistoryRecord>> = combine(
        observeUnfilteredRecords(nowMsProvider),
        filterFlow
    ) { records, filter ->
        applyFilter(records, filter)
    }

    fun observeUnfilteredRecords(
        nowMsProvider: () -> Long = clockMs
    ): Flow<List<UnifiedHistoryRecord>> {
        val editFlow = editConversionRegistry?.items ?: flowOf(emptyList())
        val syncFlow = folderSyncDao?.observeProfiles() ?: flowOf(emptyList())
        return combine(
            settingsPreferences.settingsFlow,
            activityHistoryRepository.observeHistory(limit = MAX_HISTORY_LIMIT),
            resumableTransferLedger.observeAll(),
            editFlow,
            syncFlow,
            suppressedSyncKeys
        ) { values ->
            @Suppress("UNCHECKED_CAST")
            val settings = values[0] as AppSettings
            @Suppress("UNCHECKED_CAST")
            val activityRows = values[1] as List<ActivityHistoryEntity>
            @Suppress("UNCHECKED_CAST")
            val transferRows = values[2] as List<ResumableTransferEntity>
            @Suppress("UNCHECKED_CAST")
            val editRows = values[3] as List<EditConversionJobItem>
            @Suppress("UNCHECKED_CAST")
            val syncRows = values[4] as List<SyncProfileEntity>
            @Suppress("UNCHECKED_CAST")
            val suppressed = values[5] as Set<String>
            mergeAndFilter(
                settings = settings,
                activityEntries = activityRows,
                transfers = transferRows,
                editJobs = editRows,
                syncProfiles = syncRows,
                filter = UnifiedHistoryFilterState(),
                nowMs = nowMsProvider(),
                protectedBucketIds = settings.protectedBucketIds,
                hiddenLanRoots = hiddenLanRootsProvider(),
                suppressedSyncCompositeIds = suppressed
            )
        }
    }

    suspend fun setSaveHistoryEnabled(enabled: Boolean) {
        settingsPreferences.setSaveTransferConversionHistory(enabled)
        if (!enabled) {
            purgeAllFinalizedLogsOnly()
        }
    }

    suspend fun setRetentionPolicy(policy: HistoryRetentionPolicy) {
        settingsPreferences.setTransferHistoryRetentionDays(policy.days)
        val maxAgeMs = policy.maxAgeMs
        if (maxAgeMs != null && maxAgeMs > 0L) {
            pruneOlderThanLogOnly(clockMs() - maxAgeMs)
        }
    }

    suspend fun setExcludePrivateHidden(exclude: Boolean) {
        settingsPreferences.setExcludePrivateHiddenFromHistory(exclude)
    }

    /** Strictly log-only deletion for a single history record; never touches user files. */
    suspend fun deleteRecordLogOnly(record: UnifiedHistoryRecord): Boolean = when (record.source) {
        UnifiedHistorySource.ACTIVITY_HISTORY -> {
            activityHistoryRepository.deleteEntry(record.rawId)
            true
        }
        UnifiedHistorySource.RESUMABLE_TRANSFER -> {
            resumableTransferLedger.deleteFinalizedRecordLogOnly(record.rawId)
        }
        UnifiedHistorySource.EDIT_CONVERSION -> {
            val item = editConversionRegistry?.get(record.rawId)
            if (item != null && item.state.isTerminal) {
                editConversionRegistry.remove(record.rawId)
                true
            } else {
                false
            }
        }
        UnifiedHistorySource.FOLDER_SYNC -> {
            suppressedSyncKeys.update { it + record.compositeId }
            true
        }
    }

    /** Strictly log-only batch deletion; never touches user files or incomplete transfers. */
    suspend fun deleteRecordsLogOnly(records: Collection<UnifiedHistoryRecord>): Int {
        if (records.isEmpty()) return 0
        var count = 0
        val txIds = ArrayList<String>()
        val syncKeys = ArrayList<String>()
        for (record in records.distinctBy { it.compositeId }) {
            when (record.source) {
                UnifiedHistorySource.ACTIVITY_HISTORY -> {
                    activityHistoryRepository.deleteEntry(record.rawId)
                    count++
                }
                UnifiedHistorySource.RESUMABLE_TRANSFER -> txIds.add(record.rawId)
                UnifiedHistorySource.EDIT_CONVERSION -> {
                    val item = editConversionRegistry?.get(record.rawId)
                    if (item != null && item.state.isTerminal) {
                        editConversionRegistry.remove(record.rawId)
                        count++
                    }
                }
                UnifiedHistorySource.FOLDER_SYNC -> syncKeys.add(record.compositeId)
            }
        }
        if (txIds.isNotEmpty()) {
            count += resumableTransferLedger.deleteFinalizedRecordsLogOnly(txIds)
        }
        if (syncKeys.isNotEmpty()) {
            suppressedSyncKeys.update { it + syncKeys }
            count += syncKeys.size
        }
        return count
    }

    /**
     * Purges all finalized history logs across `activity_history`, finalized `resumable_transfers`
     * (`COMPLETED`/`FAILED`), terminal edit/conversion jobs, and synthetic sync history snapshots.
     * Leaves incomplete transfers and all disk/remote files completely untouched.
     */
    suspend fun purgeAllFinalizedLogsOnly(): Int {
        var removed = activityHistoryRepository.observeHistory(limit = MAX_HISTORY_LIMIT).first().size
        activityHistoryRepository.clearHistory()
        removed += resumableTransferLedger.clearCompleted()
        val terminalEdits = editConversionRegistry?.items?.value?.filter { it.state.isTerminal }.orEmpty()
        if (terminalEdits.isNotEmpty()) {
            editConversionRegistry?.clearFinished()
            removed += terminalEdits.size
        }
        val syncRows = folderSyncDao?.getAllProfiles().orEmpty().filter { it.lastSyncAtMs > 0L }
        if (syncRows.isNotEmpty()) {
            val keys = syncRows.map { syncCompositeId(it) }
            suppressedSyncKeys.update { it + keys }
            removed += keys.size
        }
        return removed
    }

    private suspend fun pruneOlderThanLogOnly(cutoffMs: Long): Int {
        var removed = 0
        val activityRows = activityHistoryRepository.observeHistory(limit = MAX_HISTORY_LIMIT).first()
            .filter { it.completedAtMs < cutoffMs }
        activityRows.forEach {
            activityHistoryRepository.deleteEntry(it.id)
            removed++
        }
        val oldTxIds = resumableTransferLedger.observeAll().first()
            .filter {
                (it.stateEnum == ResumableTransferState.COMPLETED || it.stateEnum == ResumableTransferState.FAILED) &&
                    it.updatedAtMs < cutoffMs
            }
            .map { it.transferId }
        if (oldTxIds.isNotEmpty()) {
            removed += resumableTransferLedger.deleteFinalizedRecordsLogOnly(oldTxIds)
        }
        return removed
    }

    companion object {
        const val MAX_HISTORY_LIMIT = 500
        private const val DEDUP_WINDOW_MS = 10_000L

        fun syncCompositeId(profile: SyncProfileEntity): String =
            "sync_${profile.profileId}_${profile.lastSyncAtMs}"

        fun isPrivateOrHiddenPathOrMeta(
            paths: Collection<String?>,
            protectedBucketIds: Set<String> = emptySet(),
            hiddenLanRoots: Set<String> = emptySet(),
            title: String = "",
            subtitle: String = ""
        ): Boolean {
            val allText = (paths.filterNotNull() + listOf(title, subtitle)).filter { it.isNotBlank() }
            if (allText.any { raw ->
                    val lower = raw.lowercase()
                    lower.contains(".nomedia") ||
                        lower.startsWith("hidden:") ||
                        lower.contains("hidden:/") ||
                        lower.contains("cryptomator_") ||
                        lower.contains("cryptomator://") ||
                        lower.endsWith(".c9r") ||
                        lower.contains(".c9r/") ||
                        lower.contains("vault.cryptomator")
                }
            ) {
                return true
            }
            for (raw in paths) {
                if (raw.isNullOrBlank()) continue
                if (raw in protectedBucketIds) return true
                if (hiddenLanRoots.any { root ->
                        root.isNotBlank() && raw.startsWith(root, ignoreCase = true)
                    }
                ) {
                    return true
                }
                val normalized = raw.replace('\\', '/')
                if (normalized.split('/').any { seg ->
                        seg.length > 1 && seg.startsWith('.') && seg != ".." && !seg.endsWith(".1337part")
                    }
                ) {
                    return true
                }
            }
            return false
        }

        fun applyFilter(
            records: List<UnifiedHistoryRecord>,
            filter: UnifiedHistoryFilterState
        ): List<UnifiedHistoryRecord> {
            val q = filter.searchQuery.trim().lowercase()
            val mech = filter.mechanismLabel?.trim()?.takeIf { it.isNotEmpty() }
            return records.filter { rec ->
                if (filter.category != UnifiedHistoryCategory.ALL && rec.category != filter.category) return@filter false
                if (mech != null && !rec.mechanismLabel.equals(mech, ignoreCase = true)) return@filter false
                if (q.isNotEmpty()) {
                    val haystack = listOfNotNull(
                        rec.title,
                        rec.subtitle,
                        rec.mechanismLabel,
                        rec.engineOrTierLabel,
                        rec.errorMessage,
                        rec.destDisplayName
                    ).joinToString(" ").lowercase()
                    if (q !in haystack) return@filter false
                }
                true
            }
        }

        fun mergeAndFilter(
            settings: AppSettings,
            activityEntries: List<ActivityHistoryEntity>,
            transfers: List<ResumableTransferEntity>,
            editJobs: List<EditConversionJobItem>,
            syncProfiles: List<SyncProfileEntity>,
            filter: UnifiedHistoryFilterState = UnifiedHistoryFilterState(),
            nowMs: Long = System.currentTimeMillis(),
            protectedBucketIds: Set<String> = settings.protectedBucketIds,
            hiddenLanRoots: Set<String> = emptySet(),
            suppressedSyncCompositeIds: Set<String> = emptySet()
        ): List<UnifiedHistoryRecord> {
            if (!settings.saveTransferConversionHistory) return emptyList()
            val maxAgeMs = settings.historyRetentionPolicy.maxAgeMs
            val cutoffMs = if (maxAgeMs != null && maxAgeMs > 0L) nowMs - maxAgeMs else 0L
            val results = ArrayList<UnifiedHistoryRecord>(
                activityEntries.size + transfers.size + editJobs.size + syncProfiles.size
            )
            val seenActivityIds = HashSet<String>()

            for (act in activityEntries) {
                if (cutoffMs > 0L && act.completedAtMs < cutoffMs) continue
                seenActivityIds.add(act.id)
                val cat = when (act.categoryEnum) {
                    ActivityCategory.REMOTE_TRANSFER -> UnifiedHistoryCategory.TRANSFERS
                    ActivityCategory.SYNC -> UnifiedHistoryCategory.SYNC
                    ActivityCategory.MEDIA_EDIT, ActivityCategory.ARCHIVE -> UnifiedHistoryCategory.EDITS_ARCHIVES
                    ActivityCategory.LOCAL_AI -> UnifiedHistoryCategory.AI_PASSES
                }
                val isPrivate = isPrivateOrHiddenPathOrMeta(
                    paths = act.outputUriStrings + listOfNotNull(act.primaryOutputUri),
                    protectedBucketIds = protectedBucketIds,
                    hiddenLanRoots = hiddenLanRoots,
                    title = act.title,
                    subtitle = act.subtitle
                )
                results.add(
                    UnifiedHistoryRecord(
                        compositeId = "act_${act.id}",
                        rawId = act.id,
                        source = UnifiedHistorySource.ACTIVITY_HISTORY,
                        category = cat,
                        status = UnifiedHistoryStatus.fromRaw(act.status),
                        title = act.title,
                        subtitle = act.subtitle,
                        mechanismLabel = act.engineOrTierLabel?.takeIf { it.isNotBlank() } ?: act.categoryEnum.label,
                        serviceId = act.serviceId,
                        engineOrTierLabel = act.engineOrTierLabel,
                        primaryOutputUri = act.primaryOutputUri,
                        bytesProcessed = act.bytesProcessed,
                        durationMs = act.durationMs,
                        errorMessage = act.resolvedErrorMessage(),
                        completedAtMs = act.completedAtMs,
                        activityEntity = act,
                        isPrivateOrHidden = isPrivate
                    )
                )
            }

            for (tx in transfers) {
                if (tx.stateEnum != ResumableTransferState.COMPLETED && tx.stateEnum != ResumableTransferState.FAILED) continue
                if (cutoffMs > 0L && tx.updatedAtMs < cutoffMs) continue
                val isDup = tx.transferId in seenActivityIds ||
                    "tx_${tx.transferId}" in seenActivityIds ||
                    activityEntries.any { act ->
                        act.categoryEnum == ActivityCategory.REMOTE_TRANSFER &&
                            act.title.equals(tx.title, ignoreCase = true) &&
                            abs(act.completedAtMs - tx.updatedAtMs) <= DEDUP_WINDOW_MS
                    }
                if (isDup) continue
                val isPrivate = isPrivateOrHiddenPathOrMeta(
                    paths = listOf(tx.sourceUri, tx.destParentUri, tx.destDisplayName, tx.partUriOrToken),
                    protectedBucketIds = protectedBucketIds,
                    hiddenLanRoots = hiddenLanRoots,
                    title = tx.title,
                    subtitle = tx.destParentUri
                )
                val status = if (tx.stateEnum == ResumableTransferState.COMPLETED) {
                    UnifiedHistoryStatus.COMPLETED
                } else {
                    UnifiedHistoryStatus.FAILED
                }
                val resolvedOutput = tx.destParentUri.takeIf { it.isNotBlank() }?.let { parent ->
                    if (parent.endsWith('/')) "$parent${tx.destDisplayName}" else "$parent/${tx.destDisplayName}"
                }
                results.add(
                    UnifiedHistoryRecord(
                        compositeId = "tx_${tx.transferId}",
                        rawId = tx.transferId,
                        source = UnifiedHistorySource.RESUMABLE_TRANSFER,
                        category = if (tx.mechanism == "FOLDER_SYNC") UnifiedHistoryCategory.SYNC else UnifiedHistoryCategory.TRANSFERS,
                        status = status,
                        title = tx.title,
                        subtitle = "${tx.directionEnum.label} • ${tx.protocolLabel.ifBlank { tx.mechanismEnum.label }}",
                        mechanismLabel = tx.mechanismEnum.label,
                        serviceId = tx.serverId,
                        engineOrTierLabel = tx.routeTierLabel ?: tx.protocolLabel.takeIf { it.isNotBlank() },
                        primaryOutputUri = resolvedOutput,
                        destParentUri = tx.destParentUri,
                        destDisplayName = tx.destDisplayName,
                        bytesProcessed = tx.confirmedBytes.coerceAtLeast(tx.totalBytes),
                        errorMessage = tx.lastError,
                        completedAtMs = tx.updatedAtMs,
                        transferEntity = tx,
                        isPrivateOrHidden = isPrivate
                    )
                )
            }

            for (job in editJobs) {
                if (!job.state.isTerminal) continue
                val ts = job.updatedAtMs.takeIf { it > 0L } ?: job.createdAtMs
                if (cutoffMs > 0L && ts < cutoffMs) continue
                if (job.jobId in seenActivityIds) continue
                val cat = when (job.kind) {
                    EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    EditConversionKind.DOCUMENT_TOOLKIT_EXPORT,
                    EditConversionKind.FIND_IN_FILES -> UnifiedHistoryCategory.EDITS_ARCHIVES
                    EditConversionKind.PDF_OCR_AND_SYNC,
                    EditConversionKind.NEURAL_AUDIOBOOK_M4B,
                    EditConversionKind.AUDIOBOOK_READ_ALONG_SYNC -> UnifiedHistoryCategory.AI_PASSES
                    EditConversionKind.RECURSIVE_THUMBNAILS,
                    EditConversionKind.THUMB_DB_PRUNE_COMPACT,
                    EditConversionKind.LIVE_STREAM_DVR,
                    EditConversionKind.APP_BACKUP_RESTORE,
                    EditConversionKind.SYSTEM_MAID,
                    EditConversionKind.TELEPHONY_BACKUP_RESTORE,
                    EditConversionKind.WATCH_FOLDER_AUTOMATION -> UnifiedHistoryCategory.CONVERSIONS_SYSTEM
                }
                val isPrivate = isPrivateOrHiddenPathOrMeta(
                    paths = listOf(job.activePath, job.locationKeyId, job.rootLabel),
                    protectedBucketIds = protectedBucketIds,
                    hiddenLanRoots = hiddenLanRoots,
                    title = job.rootLabel,
                    subtitle = job.activePath
                )
                val status = when (job.state) {
                    EditConversionJobState.COMPLETED -> UnifiedHistoryStatus.COMPLETED
                    EditConversionJobState.CANCELLED -> UnifiedHistoryStatus.CANCELLED
                    else -> UnifiedHistoryStatus.FAILED
                }
                results.add(
                    UnifiedHistoryRecord(
                        compositeId = "edit_${job.jobId}",
                        rawId = job.jobId,
                        source = UnifiedHistorySource.EDIT_CONVERSION,
                        category = cat,
                        status = status,
                        title = job.rootLabel.ifBlank { job.kind.name },
                        subtitle = job.activePath.ifBlank { job.kind.name },
                        mechanismLabel = job.kind.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() },
                        engineOrTierLabel = job.locationProtocolBadge.takeIf { it.isNotBlank() },
                        errorMessage = job.errorDetail,
                        completedAtMs = ts,
                        isPrivateOrHidden = isPrivate
                    )
                )
            }

            for (profile in syncProfiles) {
                if (profile.lastSyncAtMs <= 0L) continue
                if (cutoffMs > 0L && profile.lastSyncAtMs < cutoffMs) continue
                val composite = syncCompositeId(profile)
                if (composite in suppressedSyncCompositeIds) continue
                val hasActivityMatch = activityEntries.any { act ->
                    act.categoryEnum == ActivityCategory.SYNC &&
                        (act.title.contains(profile.name, ignoreCase = true) ||
                            abs(act.completedAtMs - profile.lastSyncAtMs) <= DEDUP_WINDOW_MS)
                }
                if (hasActivityMatch) continue
                val isPrivate = isPrivateOrHiddenPathOrMeta(
                    paths = listOf(profile.localPath, profile.remotePath),
                    protectedBucketIds = protectedBucketIds,
                    hiddenLanRoots = hiddenLanRoots,
                    title = profile.name,
                    subtitle = profile.lastSyncSummary
                )
                results.add(
                    UnifiedHistoryRecord(
                        compositeId = composite,
                        rawId = profile.profileId,
                        source = UnifiedHistorySource.FOLDER_SYNC,
                        category = UnifiedHistoryCategory.SYNC,
                        status = UnifiedHistoryStatus.fromRaw(profile.lastSyncStatus),
                        title = profile.name,
                        subtitle = profile.lastSyncSummary.ifBlank { "${profile.localPath} ↔ ${profile.remotePath}" },
                        mechanismLabel = "Folder Sync",
                        serviceId = profile.remoteServiceId,
                        engineOrTierLabel = profile.remoteProviderId,
                        primaryOutputUri = profile.localPath.takeIf { it.isNotBlank() },
                        completedAtMs = profile.lastSyncAtMs,
                        isPrivateOrHidden = isPrivate
                    )
                )
            }

            val privacyFiltered = if (settings.excludePrivateHiddenFromHistory) {
                results.filterNot { it.isPrivateOrHidden }
            } else {
                results
            }
            val sorted = privacyFiltered.sortedWith(
                compareByDescending<UnifiedHistoryRecord> { it.completedAtMs }
                    .thenBy { it.compositeId }
            )
            return applyFilter(sorted, filter)
        }
    }
}
