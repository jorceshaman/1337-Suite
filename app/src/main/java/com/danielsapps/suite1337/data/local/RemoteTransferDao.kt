package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

enum class RemoteTransferDirection(val label: String) {
    UPLOAD("Upload"),
    DOWNLOAD("Download"),
    SYNC("Sync");

    companion object {
        fun fromName(raw: String?): RemoteTransferDirection =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: UPLOAD
    }
}

enum class RemoteTransferStatus(val label: String) {
    QUEUED("Queued"),
    RUNNING("Running"),
    PAUSED("Paused"),
    WAITING_FOR_WIFI("Waiting for Wi-Fi"),
    WAITING_FOR_SERVER("Waiting for Server"),
    DEFERRED_FOR_TIER_1("Deferred for Tier 1 LAN"),
    SUCCEEDED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled");

    val isActiveOrPending: Boolean
        get() = this == QUEUED ||
            this == RUNNING ||
            this == PAUSED ||
            this == WAITING_FOR_WIFI ||
            this == WAITING_FOR_SERVER ||
            this == DEFERRED_FOR_TIER_1

    val isWaitingWakeup: Boolean
        get() = this == WAITING_FOR_SERVER || this == DEFERRED_FOR_TIER_1

    companion object {
        fun fromName(raw: String?): RemoteTransferStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: QUEUED
    }
}

@Entity(
    tableName = "remote_transfer_tasks",
    indices = [
        Index(value = ["status"]),
        Index(value = ["serviceId"]),
        Index(value = ["createdAtMs"]),
        Index(value = ["updatedAtMs"]),
        Index(value = ["status", "updatedAtMs"]),
        Index(value = ["status", "priority", "totalBytes", "createdAtMs"]),
        Index(value = ["serviceId", "sha1Hex"])
    ]
)
data class RemoteTransferEntity(
    @PrimaryKey val id: String,
    val workRequestId: String? = null,
    val serviceId: String,
    val direction: String,
    val title: String,
    val localUriOrPath: String,
    val remotePath: String,
    val mimeType: String,
    val totalBytes: Long = 0L,
    val bytesTransferred: Long = 0L,
    val status: String = RemoteTransferStatus.QUEUED.name,
    val statusDetail: String? = null,
    val activeTierLabel: String? = null,
    val allowCellularOverride: Boolean = false,
    val isAutoUpload: Boolean = false,
    val resumableSessionUri: String? = null,
    val resumableSessionCreatedAtMs: Long = 0L,
    val sha1Hex: String? = null,
    val attemptCount: Int = 0,
    val outputUriString: String? = null,
    val errorMessage: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val priority: Int = 100
) {
    val directionEnum: RemoteTransferDirection
        get() = RemoteTransferDirection.fromName(direction)

    val statusEnum: RemoteTransferStatus
        get() = RemoteTransferStatus.fromName(status)

    val progressPercent: Int
        get() = if (totalBytes <= 0L) 0 else ((bytesTransferred * 100L) / totalBytes).toInt().coerceIn(0, 100)
}

@Dao
interface RemoteTransferDao {
    @Query("SELECT * FROM remote_transfer_tasks ORDER BY updatedAtMs DESC LIMIT :limit")
    fun observeAll(limit: Int = 500): Flow<List<RemoteTransferEntity>>

    @Query(
        "SELECT * FROM remote_transfer_tasks " +
            "WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED', 'WAITING_FOR_WIFI', 'WAITING_FOR_SERVER', 'DEFERRED_FOR_TIER_1') " +
            "ORDER BY priority DESC, totalBytes ASC, createdAtMs ASC"
    )
    fun observeActiveQueue(): Flow<List<RemoteTransferEntity>>

    @Query("SELECT * FROM remote_transfer_tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): RemoteTransferEntity?

    @Query(
        "SELECT * FROM remote_transfer_tasks " +
            "WHERE status IN ('QUEUED', 'WAITING_FOR_WIFI', 'WAITING_FOR_SERVER', 'DEFERRED_FOR_TIER_1') " +
            "ORDER BY priority DESC, totalBytes ASC, createdAtMs ASC"
    )
    suspend fun getPendingOrWaiting(): List<RemoteTransferEntity>

    @Query(
        "SELECT * FROM remote_transfer_tasks " +
            "WHERE serviceId = :serviceId AND status IN ('QUEUED', 'WAITING_FOR_WIFI', 'WAITING_FOR_SERVER', 'DEFERRED_FOR_TIER_1') " +
            "ORDER BY priority DESC, totalBytes ASC, createdAtMs ASC LIMIT :limit"
    )
    suspend fun getPendingForService(serviceId: String, limit: Int = 250): List<RemoteTransferEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RemoteTransferEntity)

    @Query(
        "UPDATE remote_transfer_tasks SET priority = :priority, updatedAtMs = :updatedAtMs WHERE id = :id"
    )
    suspend fun updatePriority(id: String, priority: Int, updatedAtMs: Long)

    @Query(
        "UPDATE remote_transfer_tasks " +
            "SET bytesTransferred = :bytesTransferred, " +
            "resumableSessionUri = :resumableSessionUri, " +
            "resumableSessionCreatedAtMs = :sessionCreatedAtMs, " +
            "updatedAtMs = :updatedAtMs " +
            "WHERE id = :id"
    )
    suspend fun updateCheckpoint(
        id: String,
        bytesTransferred: Long,
        resumableSessionUri: String?,
        sessionCreatedAtMs: Long,
        updatedAtMs: Long
    )

    @Query("DELETE FROM remote_transfer_tasks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM remote_transfer_tasks WHERE status IN ('SUCCEEDED', 'FAILED', 'CANCELLED')")
    suspend fun clearTerminalTasks()

    @Query("DELETE FROM remote_transfer_tasks WHERE status IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND updatedAtMs < :cutoffMs")
    suspend fun pruneTerminalBefore(cutoffMs: Long): Int

    @Query(
        "SELECT id FROM remote_transfer_tasks WHERE status IN ('SUCCEEDED', 'FAILED', 'CANCELLED') " +
            "ORDER BY updatedAtMs DESC LIMIT -1 OFFSET :keepTerminalCount"
    )
    suspend fun getOverflowTerminalIds(keepTerminalCount: Int): List<String>

    @Query("DELETE FROM remote_transfer_tasks WHERE id IN (:ids)")
    suspend fun deleteByIdsInternal(ids: List<String>)

    @Transaction
    suspend fun deleteByIdsChunked(ids: Collection<String>) {
        RoomBatchChunker.forEachChunk(ids) { chunk ->
            deleteByIdsInternal(chunk)
        }
    }
}

class InMemoryRemoteTransferDao : RemoteTransferDao {
    private val map = MutableStateFlow<Map<String, RemoteTransferEntity>>(emptyMap())

    override fun observeAll(limit: Int): Flow<List<RemoteTransferEntity>> =
        map.map { it.values.sortedByDescending { row -> row.updatedAtMs }.take(limit) }

    override fun observeActiveQueue(): Flow<List<RemoteTransferEntity>> =
        map.map { entries ->
            entries.values
                .filter { it.statusEnum.isActiveOrPending }
                .sortedWith(compareByDescending<RemoteTransferEntity> { it.priority }.thenBy { it.totalBytes }.thenBy { it.createdAtMs })
        }

    override suspend fun getById(id: String): RemoteTransferEntity? = map.value[id]

    override suspend fun getPendingOrWaiting(): List<RemoteTransferEntity> =
        map.value.values
            .filter {
                it.statusEnum in setOf(
                    RemoteTransferStatus.QUEUED,
                    RemoteTransferStatus.WAITING_FOR_WIFI,
                    RemoteTransferStatus.WAITING_FOR_SERVER,
                    RemoteTransferStatus.DEFERRED_FOR_TIER_1
                )
            }
            .sortedWith(compareByDescending<RemoteTransferEntity> { it.priority }.thenBy { it.totalBytes }.thenBy { it.createdAtMs })

    override suspend fun getPendingForService(serviceId: String, limit: Int): List<RemoteTransferEntity> =
        getPendingOrWaiting().filter { it.serviceId == serviceId }.take(limit)

    override suspend fun upsert(entity: RemoteTransferEntity) {
        map.update { it + (entity.id to entity) }
    }

    override suspend fun updatePriority(id: String, priority: Int, updatedAtMs: Long) {
        map.update { current ->
            val existing = current[id] ?: return@update current
            current + (id to existing.copy(priority = priority, updatedAtMs = updatedAtMs))
        }
    }

    override suspend fun updateCheckpoint(
        id: String,
        bytesTransferred: Long,
        resumableSessionUri: String?,
        sessionCreatedAtMs: Long,
        updatedAtMs: Long
    ) {
        map.update { current ->
            val existing = current[id] ?: return@update current
            current + (
                id to existing.copy(
                    bytesTransferred = bytesTransferred,
                    resumableSessionUri = resumableSessionUri,
                    resumableSessionCreatedAtMs = sessionCreatedAtMs,
                    updatedAtMs = updatedAtMs
                )
                )
        }
    }

    override suspend fun deleteById(id: String) {
        map.update { it - id }
    }

    override suspend fun clearTerminalTasks() {
        map.update { current ->
            current.filterValues { it.statusEnum.isActiveOrPending }
        }
    }

    override suspend fun pruneTerminalBefore(cutoffMs: Long): Int {
        var removed = 0
        map.update { current ->
            val kept = current.filterValues { row ->
                val drop = !row.statusEnum.isActiveOrPending && row.updatedAtMs < cutoffMs
                if (drop) removed++
                !drop
            }
            kept
        }
        return removed
    }

    override suspend fun getOverflowTerminalIds(keepTerminalCount: Int): List<String> =
        map.value.values
            .filter { !it.statusEnum.isActiveOrPending }
            .sortedByDescending { it.updatedAtMs }
            .drop(keepTerminalCount.coerceAtLeast(0))
            .map { it.id }

    override suspend fun deleteByIdsInternal(ids: List<String>) {
        map.update { it - ids.toSet() }
    }
}
