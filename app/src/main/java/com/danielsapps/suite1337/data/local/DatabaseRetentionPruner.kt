package com.danielsapps.suite1337.data.local

import com.danielsapps.suite1337.data.queue.JobQueueRepository
import java.io.File

/**
 * Automated retention pruner ensuring unbounded log/history/usage tables and external
 * `@file:` spill payloads stay bounded even across years of heavy 60,000+ item runs.
 */
class DatabaseRetentionPruner(
    private val activityHistoryRepository: ActivityHistoryRepository,
    private val serviceUsageDao: ServiceUsageDao,
    private val remoteTransferDao: RemoteTransferDao,
    private val jobQueueRepository: JobQueueRepository? = null,
    private val appFilesDir: File? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val activeSpillPathsProvider: (suspend () -> Set<String>)? = null
) {
    data class PruneSummary(
        val activityRemoved: Int = 0,
        val transfersRemoved: Int = 0,
        val batchJobsRemoved: Int = 0
    )

    suspend fun pruneAll(): PruneSummary {
        val now = clockMs()
        val activityRemoved = runCatching {
            activityHistoryRepository.pruneRetention(
                maxEntries = MAX_ACTIVITY_HISTORY_ENTRIES,
                maxAgeMs = ACTIVITY_HISTORY_MAX_AGE_MS
            )
        }.getOrDefault(0)

        runCatching {
            serviceUsageDao.pruneUsageBefore(now - SERVICE_USAGE_MAX_AGE_MS)
        }
        runCatching {
            serviceUsageDao.pruneFgsSessionsBefore(now - FGS_SESSIONS_MAX_AGE_MS)
        }

        val transfersRemoved = runCatching {
            val agedOut = remoteTransferDao.pruneTerminalBefore(now - TERMINAL_TASKS_MAX_AGE_MS)
            val overflowIds = remoteTransferDao.getOverflowTerminalIds(MAX_TERMINAL_TRANSFERS)
            if (overflowIds.isNotEmpty()) {
                remoteTransferDao.deleteByIdsChunked(overflowIds)
            }
            agedOut + overflowIds.size
        }.getOrDefault(0)

        val batchJobsRemoved = runCatching {
            jobQueueRepository?.pruneTerminalRetention(
                maxTerminalJobs = MAX_TERMINAL_BATCH_JOBS,
                maxAgeMs = TERMINAL_TASKS_MAX_AGE_MS
            ) ?: 0
        }.getOrDefault(0)

        runCatching { pruneOrphanedBatchSpecFiles(now) }

        return PruneSummary(
            activityRemoved = activityRemoved,
            transfersRemoved = transfersRemoved,
            batchJobsRemoved = batchJobsRemoved
        )
    }

    private suspend fun pruneOrphanedBatchSpecFiles(nowMs: Long) {
        val filesRoot = appFilesDir ?: return
        val maxAge = TERMINAL_TASKS_MAX_AGE_MS
        val protectedPaths = runCatching {
            activeSpillPathsProvider?.invoke()
                ?: jobQueueRepository?.getActiveReferencedSpillPaths().orEmpty()
        }.getOrDefault(emptySet())
        listOf("batch_specs", "iopaint_batch_masks").forEach { dirName ->
            val dir = File(filesRoot, dirName)
            if (!dir.exists() || !dir.isDirectory) return@forEach
            dir.listFiles()?.forEach { child ->
                if (!child.isFile) return@forEach
                val canonical = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
                if (child.absolutePath in protectedPaths || canonical in protectedPaths) {
                    return@forEach
                }
                if ((nowMs - child.lastModified()) > maxAge) {
                    runCatching { child.delete() }
                }
            }
        }
    }

    companion object {
        const val MAX_ACTIVITY_HISTORY_ENTRIES = 1_000
        const val ACTIVITY_HISTORY_MAX_AGE_MS = 90L * 86_400_000L
        const val SERVICE_USAGE_MAX_AGE_MS = 45L * 86_400_000L
        const val FGS_SESSIONS_MAX_AGE_MS = 48L * 3_600_000L
        const val TERMINAL_TASKS_MAX_AGE_MS = 30L * 86_400_000L
        const val MAX_TERMINAL_TRANSFERS = 500
        const val MAX_TERMINAL_BATCH_JOBS = 250
    }
}
