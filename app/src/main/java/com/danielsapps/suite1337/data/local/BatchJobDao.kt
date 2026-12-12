package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

@Entity(
    tableName = "batch_jobs",
    indices = [
        Index(value = ["status", "priority", "createdAtMs"]),
        Index(value = ["lane", "status", "priority", "createdAtMs"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class BatchJobEntity(
    @PrimaryKey val id: String,
    val workRequestId: String? = null,
    val jobKind: String,
    val lane: String,
    val priority: Int = 100,
    val title: String,
    val serializedJobPayload: String = "",
    val status: String,
    val progressPercent: Int = 0,
    val statusDetail: String? = null,
    val engineName: String? = null,
    val wasRemuxed: Boolean = false,
    val primaryOutputUri: String? = null,
    val outputUrisPayload: String = "",
    val errorMessage: String? = null,
    val technicalDetails: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "batch_job_items",
    primaryKeys = ["batchId", "itemOrder"],
    foreignKeys = [
        ForeignKey(
            entity = BatchJobEntity::class,
            parentColumns = ["id"],
            childColumns = ["batchId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["batchId", "status"]),
        Index(value = ["batchId", "itemId"], unique = true)
    ]
)
data class BatchJobItemEntity(
    val batchId: String,
    val itemId: String,
    val itemOrder: Int,
    val displayName: String,
    val serializedItemJob: String = "",
    val status: String = "QUEUED",
    val progressPercent: Int = 0,
    val outputUri: String? = null,
    val allOutputsSerialized: String = "",
    val wasRemuxed: Boolean = false,
    val warningMessage: String? = null,
    val errorReason: String? = null,
    val technicalDetails: String? = null,
    val engineName: String? = null
)

data class BatchJobWithItems(
    @Embedded val job: BatchJobEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "batchId"
    )
    val items: List<BatchJobItemEntity>
)

@Dao
interface BatchJobDao {
    @Transaction
    @Query("SELECT * FROM batch_jobs ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecentWithItems(limit: Int = 120): Flow<List<BatchJobWithItems>>

    @Query("SELECT * FROM batch_jobs ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecentJobs(limit: Int = 120): Flow<List<BatchJobEntity>>

    @Transaction
    @Query("SELECT * FROM batch_jobs WHERE id = :batchId LIMIT 1")
    suspend fun getWithItems(batchId: String): BatchJobWithItems?

    @Query("SELECT * FROM batch_jobs WHERE id = :batchId LIMIT 1")
    suspend fun getJob(batchId: String): BatchJobEntity?

    @Query("SELECT * FROM batch_jobs WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED') ORDER BY priority DESC, createdAtMs ASC")
    suspend fun getActiveJobs(): List<BatchJobEntity>

    @Query("SELECT * FROM batch_jobs WHERE status IN ('SUCCEEDED', 'PARTIAL_SUCCESS', 'FAILED', 'CANCELLED') ORDER BY updatedAtMs DESC")
    suspend fun getTerminalJobs(): List<BatchJobEntity>

    @Query("SELECT COUNT(*) FROM batch_jobs")
    suspend fun countJobs(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(job: BatchJobEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItems(items: List<BatchJobItemEntity>)

    @Transaction
    suspend fun insertBatchWithItems(job: BatchJobEntity, items: List<BatchJobItemEntity>) {
        upsertJob(job)
        RoomBatchChunker.forEachChunk(items) { chunk ->
            upsertItems(chunk)
        }
    }

    @Transaction
    suspend fun replaceBatchWithItems(job: BatchJobEntity, items: List<BatchJobItemEntity>) {
        upsertJob(job)
        deleteItemsForBatch(job.id)
        RoomBatchChunker.forEachChunk(items) { chunk ->
            upsertItems(chunk)
        }
    }

    @Query(
        "UPDATE batch_jobs SET status = :status, progressPercent = :progressPercent, " +
            "statusDetail = :statusDetail, engineName = COALESCE(:engineName, engineName), " +
            "wasRemuxed = :wasRemuxed, primaryOutputUri = COALESCE(:primaryOutputUri, primaryOutputUri), " +
            "outputUrisPayload = :outputUrisPayload, errorMessage = :errorMessage, " +
            "technicalDetails = :technicalDetails, updatedAtMs = :updatedAtMs WHERE id = :batchId"
    )
    suspend fun updateJobSnapshot(
        batchId: String,
        status: String,
        progressPercent: Int,
        statusDetail: String?,
        engineName: String?,
        wasRemuxed: Boolean,
        primaryOutputUri: String?,
        outputUrisPayload: String,
        errorMessage: String?,
        technicalDetails: String?,
        updatedAtMs: Long
    )

    @Query(
        "UPDATE batch_jobs SET priority = :priority, updatedAtMs = :updatedAtMs WHERE id = :batchId"
    )
    suspend fun updateJobPriority(batchId: String, priority: Int, updatedAtMs: Long)

    @Query(
        "UPDATE batch_job_items SET status = :status, progressPercent = :progressPercent, " +
            "outputUri = :outputUri, allOutputsSerialized = :allOutputsSerialized, " +
            "wasRemuxed = :wasRemuxed, warningMessage = :warningMessage, " +
            "errorReason = :errorReason, technicalDetails = :technicalDetails, " +
            "engineName = COALESCE(:engineName, engineName) " +
            "WHERE batchId = :batchId AND itemId = :itemId"
    )
    suspend fun updateItemState(
        batchId: String,
        itemId: String,
        status: String,
        progressPercent: Int,
        outputUri: String? = null,
        allOutputsSerialized: String = "",
        wasRemuxed: Boolean = false,
        warningMessage: String? = null,
        errorReason: String? = null,
        technicalDetails: String? = null,
        engineName: String? = null
    )

    @Query("DELETE FROM batch_job_items WHERE batchId = :batchId")
    suspend fun deleteItemsForBatch(batchId: String)

    @Query("DELETE FROM batch_jobs WHERE id = :batchId")
    suspend fun deleteJobById(batchId: String)

    @Query("DELETE FROM batch_jobs WHERE id IN (:batchIds)")
    suspend fun deleteJobsByIdsInternal(batchIds: List<String>)

    @Transaction
    suspend fun deleteJobsByIdsChunked(batchIds: Collection<String>) {
        RoomBatchChunker.forEachChunk(batchIds) { chunk ->
            deleteJobsByIdsInternal(chunk)
        }
    }

    @Query("DELETE FROM batch_jobs WHERE status IN ('SUCCEEDED', 'PARTIAL_SUCCESS', 'FAILED', 'CANCELLED')")
    suspend fun deleteTerminalJobs()

    @Query("DELETE FROM batch_jobs WHERE status = 'QUEUED'")
    suspend fun deleteQueuedJobs()
}

class InMemoryBatchJobDao : BatchJobDao {
    private val jobs = MutableStateFlow<Map<String, BatchJobEntity>>(emptyMap())
    private val items = MutableStateFlow<Map<String, List<BatchJobItemEntity>>>(emptyMap())

    override fun observeRecentWithItems(limit: Int): Flow<List<BatchJobWithItems>> =
        combine(jobs, items) { jMap, iMap ->
            jMap.values
                .sortedByDescending { it.createdAtMs }
                .take(limit)
                .map { job ->
                    BatchJobWithItems(
                        job = job,
                        items = iMap[job.id].orEmpty().sortedBy { it.itemOrder }
                    )
                }
        }

    override fun observeRecentJobs(limit: Int): Flow<List<BatchJobEntity>> =
        jobs.map { jMap ->
            jMap.values
                .sortedByDescending { it.createdAtMs }
                .take(limit)
        }

    override suspend fun getWithItems(batchId: String): BatchJobWithItems? {
        val job = jobs.value[batchId] ?: return null
        return BatchJobWithItems(job, items.value[batchId].orEmpty().sortedBy { it.itemOrder })
    }

    override suspend fun getJob(batchId: String): BatchJobEntity? = jobs.value[batchId]

    override suspend fun getActiveJobs(): List<BatchJobEntity> =
        jobs.value.values
            .filter { it.status in setOf("QUEUED", "RUNNING", "PAUSED") }
            .sortedWith(compareByDescending<BatchJobEntity> { it.priority }.thenBy { it.createdAtMs })

    override suspend fun getTerminalJobs(): List<BatchJobEntity> =
        jobs.value.values
            .filter { it.status !in setOf("QUEUED", "RUNNING", "PAUSED") }
            .sortedByDescending { it.updatedAtMs }

    override suspend fun countJobs(): Int = jobs.value.size

    override suspend fun upsertJob(job: BatchJobEntity) {
        jobs.update { it + (job.id to job) }
    }

    override suspend fun upsertItems(items: List<BatchJobItemEntity>) {
        if (items.isEmpty()) return
        this.items.update { current ->
            val next = current.toMutableMap()
            items.groupBy { it.batchId }.forEach { (batchId, batchItems) ->
                val existing = next[batchId].orEmpty().associateBy { it.itemOrder }.toMutableMap()
                batchItems.forEach { existing[it.itemOrder] = it }
                next[batchId] = existing.values.sortedBy { it.itemOrder }
            }
            next
        }
    }

    override suspend fun updateJobSnapshot(
        batchId: String,
        status: String,
        progressPercent: Int,
        statusDetail: String?,
        engineName: String?,
        wasRemuxed: Boolean,
        primaryOutputUri: String?,
        outputUrisPayload: String,
        errorMessage: String?,
        technicalDetails: String?,
        updatedAtMs: Long
    ) {
        jobs.update { current ->
            val existing = current[batchId] ?: return@update current
            current + (
                batchId to existing.copy(
                    status = status,
                    progressPercent = progressPercent,
                    statusDetail = statusDetail,
                    engineName = engineName ?: existing.engineName,
                    wasRemuxed = wasRemuxed,
                    primaryOutputUri = primaryOutputUri ?: existing.primaryOutputUri,
                    outputUrisPayload = outputUrisPayload,
                    errorMessage = errorMessage,
                    technicalDetails = technicalDetails,
                    updatedAtMs = updatedAtMs
                )
            )
        }
    }

    override suspend fun updateJobPriority(batchId: String, priority: Int, updatedAtMs: Long) {
        jobs.update { current ->
            val existing = current[batchId] ?: return@update current
            current + (batchId to existing.copy(priority = priority, updatedAtMs = updatedAtMs))
        }
    }

    override suspend fun updateItemState(
        batchId: String,
        itemId: String,
        status: String,
        progressPercent: Int,
        outputUri: String?,
        allOutputsSerialized: String,
        wasRemuxed: Boolean,
        warningMessage: String?,
        errorReason: String?,
        technicalDetails: String?,
        engineName: String?
    ) {
        items.update { current ->
            val list = current[batchId] ?: return@update current
            val updated = list.map { row ->
                if (row.itemId == itemId) {
                    row.copy(
                        status = status,
                        progressPercent = progressPercent,
                        outputUri = outputUri,
                        allOutputsSerialized = allOutputsSerialized,
                        wasRemuxed = wasRemuxed,
                        warningMessage = warningMessage,
                        errorReason = errorReason,
                        technicalDetails = technicalDetails,
                        engineName = engineName ?: row.engineName
                    )
                } else {
                    row
                }
            }
            current + (batchId to updated)
        }
    }

    override suspend fun deleteItemsForBatch(batchId: String) {
        items.update { it - batchId }
    }

    override suspend fun deleteJobById(batchId: String) {
        jobs.update { it - batchId }
        items.update { it - batchId }
    }

    override suspend fun deleteJobsByIdsInternal(batchIds: List<String>) {
        val set = batchIds.toSet()
        jobs.update { it - set }
        items.update { it - set }
    }

    override suspend fun deleteTerminalJobs() {
        val activeIds = jobs.value.filterValues { it.status in setOf("QUEUED", "RUNNING", "PAUSED") }.keys
        jobs.update { it.filterKeys { k -> k in activeIds } }
        items.update { it.filterKeys { k -> k in activeIds } }
    }

    override suspend fun deleteQueuedJobs() {
        val keepIds = jobs.value.filterValues { it.status != "QUEUED" }.keys
        jobs.update { it.filterKeys { k -> k in keepIds } }
        items.update { it.filterKeys { k -> k in keepIds } }
    }
}
