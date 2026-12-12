package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

enum class TransferRecordDirection(val label: String) {
    DOWNLOAD("Download"),
    UPLOAD("Upload");

    companion object {
        fun fromName(raw: String?): TransferRecordDirection =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DOWNLOAD
    }
}

enum class TransferMechanism(val label: String) {
    FILE_BROWSER("File Browser"),
    GALLERY_EXPORT("Gallery / Exports"),
    AI_MODEL("AI Models"),
    MUSIC("Music"),
    AUDIOBOOKS_PODCASTS("Audiobooks & Podcasts"),
    MEDIA_SERVER("Media Servers"),
    BOOKS_DOCS("Books & Docs"),
    FOLDER_SYNC("Folder Sync"),
    LAN_SHARE("LAN Drop");

    companion object {
        fun fromName(raw: String?): TransferMechanism =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: FILE_BROWSER
    }
}

enum class ResumableTransferState(val label: String) {
    ACTIVE("Active"),
    QUEUED("Queued"),
    DELAYED("Delayed"),
    PAUSED_USER("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed");

    val isIncomplete: Boolean
        get() = this == ACTIVE || this == QUEUED || this == DELAYED || this == PAUSED_USER

    val isPartialOrDelayed: Boolean
        get() = this == DELAYED || this == PAUSED_USER

    companion object {
        fun fromName(raw: String?): ResumableTransferState =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: QUEUED
    }
}

enum class TransferDelayReason(val label: String) {
    WAITING_FOR_WIFI("Waiting for Wi-Fi"),
    SERVER_UNREACHABLE("Server unreachable"),
    CONNECTION_LOST_RETRYING("Connection lost — retrying"),
    QUEUED_BEHIND_ACTIVE_SLOTS("Queued behind active slots"),
    TIER_2_PROXY_SIZE_CAP("Deferred for Home LAN (proxy size cap)"),
    PAUSED_BY_USER("Paused by user"),
    LOCAL_NETWORK_PERMISSION_REQUIRED("Local network permission required"),
    AUTH_OR_LOCKOUT_GUARD("Authentication required"),
    LOW_LOCAL_STORAGE("Low local storage"),
    REMOTE_QUOTA_EXCEEDED("Remote quota exceeded"),
    SERVER_RATE_LIMITED("Server rate limited"),
    OS_BACKGROUND_LIMIT("Deferred by OS background limit");

    val autoResumesOnNetwork: Boolean
        get() = this == WAITING_FOR_WIFI ||
            this == SERVER_UNREACHABLE ||
            this == TIER_2_PROXY_SIZE_CAP

    val blocksAutoRetry: Boolean
        get() = this == PAUSED_BY_USER ||
            this == AUTH_OR_LOCKOUT_GUARD ||
            this == LOCAL_NETWORK_PERMISSION_REQUIRED

    companion object {
        fun fromName(raw: String?): TransferDelayReason? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
        }
    }
}

@Entity(
    tableName = "resumable_transfers",
    indices = [
        Index(value = ["state", "updatedAtMs"]),
        Index(value = ["mechanism", "state"]),
        Index(value = ["serverId", "state"]),
        Index(value = ["batchId"]),
        Index(value = ["updatedAtMs"]),
        Index(value = ["sourceUri", "destParentUri", "destDisplayName"])
    ]
)
data class ResumableTransferEntity(
    @PrimaryKey val transferId: String,
    val batchId: String = "",
    val direction: String,
    val mechanism: String,
    val protocolLabel: String = "",
    val serverId: String? = null,
    val title: String,
    val sourceUri: String,
    val destParentUri: String,
    val destDisplayName: String,
    val partUriOrToken: String? = null,
    val confirmedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val validatorModifiedMs: Long = 0L,
    val validatorEtag: String? = null,
    val isMoveDeleteSource: Boolean = false,
    val allowMeteredOverride: Boolean = false,
    val state: String = ResumableTransferState.QUEUED.name,
    val delayReason: String? = null,
    val queuePosition: Int = 0,
    val nextRetryAtMs: Long = 0L,
    val lastError: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val attemptCount: Int = 0,
    val activeSlotsUsed: Int = 0,
    val activeSlotsMax: Int = 0,
    val slotPoolLabel: String? = null,
    val requiredBytes: Long = 0L,
    val availableBytes: Long = 0L,
    val routeTierLabel: String? = null
) {
    val directionEnum: TransferRecordDirection
        get() = TransferRecordDirection.fromName(direction)

    val mechanismEnum: TransferMechanism
        get() = TransferMechanism.fromName(mechanism)

    val stateEnum: ResumableTransferState
        get() = ResumableTransferState.fromName(state)

    val delayReasonEnum: TransferDelayReason?
        get() = TransferDelayReason.fromName(delayReason)

    val progressFraction: Float
        get() = if (totalBytes <= 0L) 0f else (confirmedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)

    val progressPercentTenths: Double
        get() = if (totalBytes <= 0L) 0.0 else ((confirmedBytes.toDouble() * 100.0) / totalBytes.toDouble()).coerceIn(0.0, 100.0)
}

@Dao
interface ResumableTransferDao {
    @Query("SELECT * FROM resumable_transfers ORDER BY updatedAtMs DESC LIMIT :limit")
    fun observeAll(limit: Int = 1000): Flow<List<ResumableTransferEntity>>

    @Query(
        "SELECT COUNT(*) FROM resumable_transfers " +
            "WHERE state IN ('ACTIVE', 'QUEUED', 'DELAYED', 'PAUSED_USER')"
    )
    fun observeIncompleteCount(): Flow<Int>

    @Query("SELECT * FROM resumable_transfers ORDER BY updatedAtMs DESC LIMIT :limit")
    suspend fun getAllSnapshot(limit: Int = 1000): List<ResumableTransferEntity>

    @Query(
        "SELECT * FROM resumable_transfers " +
            "WHERE state IN ('ACTIVE', 'QUEUED', 'DELAYED', 'PAUSED_USER') " +
            "ORDER BY queuePosition ASC, updatedAtMs DESC"
    )
    suspend fun getIncomplete(): List<ResumableTransferEntity>

    @Query("SELECT * FROM resumable_transfers WHERE transferId = :transferId LIMIT 1")
    suspend fun getById(transferId: String): ResumableTransferEntity?

    @Query(
        "SELECT * FROM resumable_transfers " +
            "WHERE sourceUri = :sourceUri AND destParentUri = :destParentUri " +
            "AND destDisplayName = :destDisplayName AND direction = :direction " +
            "AND state IN ('ACTIVE', 'QUEUED', 'DELAYED', 'PAUSED_USER', 'FAILED') " +
            "ORDER BY updatedAtMs DESC LIMIT 1"
    )
    suspend fun findResumableMatch(
        sourceUri: String,
        destParentUri: String,
        destDisplayName: String,
        direction: String
    ): ResumableTransferEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ResumableTransferEntity)

    @Query(
        "UPDATE resumable_transfers SET confirmedBytes = :confirmedBytes, totalBytes = :totalBytes, " +
            "partUriOrToken = :partUriOrToken, validatorModifiedMs = :validatorModifiedMs, " +
            "validatorEtag = :validatorEtag, updatedAtMs = :updatedAtMs " +
            "WHERE transferId = :transferId"
    )
    suspend fun updateCheckpoint(
        transferId: String,
        confirmedBytes: Long,
        totalBytes: Long,
        partUriOrToken: String?,
        validatorModifiedMs: Long,
        validatorEtag: String?,
        updatedAtMs: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE resumable_transfers SET state = :state, delayReason = :delayReason, " +
            "queuePosition = :queuePosition, nextRetryAtMs = :nextRetryAtMs, " +
            "lastError = :lastError, attemptCount = :attemptCount, " +
            "activeSlotsUsed = :activeSlotsUsed, activeSlotsMax = :activeSlotsMax, " +
            "slotPoolLabel = :slotPoolLabel, requiredBytes = :requiredBytes, " +
            "availableBytes = :availableBytes, routeTierLabel = :routeTierLabel, " +
            "updatedAtMs = :updatedAtMs WHERE transferId = :transferId"
    )
    suspend fun updateStateAndDelay(
        transferId: String,
        state: String,
        delayReason: String?,
        queuePosition: Int = 0,
        nextRetryAtMs: Long = 0L,
        lastError: String? = null,
        attemptCount: Int = 0,
        activeSlotsUsed: Int = 0,
        activeSlotsMax: Int = 0,
        slotPoolLabel: String? = null,
        requiredBytes: Long = 0L,
        availableBytes: Long = 0L,
        routeTierLabel: String? = null,
        updatedAtMs: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM resumable_transfers WHERE transferId = :transferId")
    suspend fun deleteById(transferId: String)

    @Query(
        "DELETE FROM resumable_transfers " +
            "WHERE destParentUri = :destParentUri AND destDisplayName = :destDisplayName " +
            "AND direction = :direction AND state IN ('FAILED', 'DELAYED') " +
            "AND transferId != :keepTransferId"
    )
    suspend fun deleteStaleTargetDuplicates(
        destParentUri: String,
        destDisplayName: String,
        direction: String,
        keepTransferId: String
    ): Int

    @Query("DELETE FROM resumable_transfers WHERE state IN ('COMPLETED', 'FAILED')")
    suspend fun clearCompleted(): Int

    @Query(
        "SELECT * FROM resumable_transfers " +
            "WHERE state IN ('DELAYED', 'PAUSED_USER', 'FAILED') " +
            "AND updatedAtMs < :cutoffMs"
    )
    suspend fun getAbandonedBefore(cutoffMs: Long): List<ResumableTransferEntity>

    @Query("DELETE FROM resumable_transfers WHERE transferId IN (:ids)")
    suspend fun deleteByIdsRaw(ids: List<String>): Int

    suspend fun deleteByIdsChunked(ids: List<String>): Int {
        if (ids.isEmpty()) return 0
        var deleted = 0
        for (chunk in ids.distinct().chunked(800)) {
            deleted += deleteByIdsRaw(chunk)
        }
        return deleted
    }
}

class InMemoryResumableTransferDao : ResumableTransferDao {
    private val state = MutableStateFlow<Map<String, ResumableTransferEntity>>(emptyMap())

    override fun observeAll(limit: Int): Flow<List<ResumableTransferEntity>> =
        state.map { map ->
            map.values.sortedByDescending { it.updatedAtMs }.take(limit)
        }

    override fun observeIncompleteCount(): Flow<Int> =
        state.map { map -> map.values.count { it.stateEnum.isIncomplete } }

    override suspend fun getAllSnapshot(limit: Int): List<ResumableTransferEntity> =
        state.value.values.sortedByDescending { it.updatedAtMs }.take(limit)

    override suspend fun getIncomplete(): List<ResumableTransferEntity> =
        state.value.values
            .filter { it.stateEnum.isIncomplete }
            .sortedWith(compareBy<ResumableTransferEntity> { it.queuePosition }.thenByDescending { it.updatedAtMs })

    override suspend fun getById(transferId: String): ResumableTransferEntity? =
        state.value[transferId]

    override suspend fun findResumableMatch(
        sourceUri: String,
        destParentUri: String,
        destDisplayName: String,
        direction: String
    ): ResumableTransferEntity? =
        state.value.values
            .filter {
                it.sourceUri == sourceUri &&
                    it.destParentUri == destParentUri &&
                    it.destDisplayName == destDisplayName &&
                    it.direction == direction &&
                    it.stateEnum != ResumableTransferState.COMPLETED
            }
            .maxByOrNull { it.updatedAtMs }

    override suspend fun upsert(entity: ResumableTransferEntity) {
        state.update { it + (entity.transferId to entity) }
    }

    override suspend fun updateCheckpoint(
        transferId: String,
        confirmedBytes: Long,
        totalBytes: Long,
        partUriOrToken: String?,
        validatorModifiedMs: Long,
        validatorEtag: String?,
        updatedAtMs: Long
    ) {
        state.update { map ->
            val current = map[transferId] ?: return@update map
            map + (transferId to current.copy(
                confirmedBytes = confirmedBytes,
                totalBytes = totalBytes,
                partUriOrToken = partUriOrToken,
                validatorModifiedMs = validatorModifiedMs,
                validatorEtag = validatorEtag,
                updatedAtMs = updatedAtMs
            ))
        }
    }

    override suspend fun updateStateAndDelay(
        transferId: String,
        state: String,
        delayReason: String?,
        queuePosition: Int,
        nextRetryAtMs: Long,
        lastError: String?,
        attemptCount: Int,
        activeSlotsUsed: Int,
        activeSlotsMax: Int,
        slotPoolLabel: String?,
        requiredBytes: Long,
        availableBytes: Long,
        routeTierLabel: String?,
        updatedAtMs: Long
    ) {
        this.state.update { map ->
            val current = map[transferId] ?: return@update map
            map + (transferId to current.copy(
                state = state,
                delayReason = delayReason,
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
                updatedAtMs = updatedAtMs
            ))
        }
    }

    override suspend fun deleteById(transferId: String) {
        state.update { it - transferId }
    }

    override suspend fun deleteStaleTargetDuplicates(
        destParentUri: String,
        destDisplayName: String,
        direction: String,
        keepTransferId: String
    ): Int {
        var removed = 0
        state.update { map ->
            val keep = map.filterValues {
                !(it.destParentUri == destParentUri &&
                    it.destDisplayName == destDisplayName &&
                    it.direction == direction &&
                    (it.stateEnum == ResumableTransferState.FAILED || it.stateEnum == ResumableTransferState.DELAYED) &&
                    it.transferId != keepTransferId)
            }
            removed = map.size - keep.size
            keep
        }
        return removed
    }

    override suspend fun clearCompleted(): Int {
        var removed = 0
        state.update { map ->
            val keep = map.filterValues {
                it.stateEnum != ResumableTransferState.COMPLETED &&
                    it.stateEnum != ResumableTransferState.FAILED
            }
            removed = map.size - keep.size
            keep
        }
        return removed
    }

    override suspend fun getAbandonedBefore(cutoffMs: Long): List<ResumableTransferEntity> =
        state.value.values.filter {
            (it.stateEnum == ResumableTransferState.DELAYED ||
                it.stateEnum == ResumableTransferState.PAUSED_USER ||
                it.stateEnum == ResumableTransferState.FAILED) &&
                it.updatedAtMs < cutoffMs
        }

    override suspend fun deleteByIdsRaw(ids: List<String>): Int {
        var removed = 0
        val idSet = ids.toSet()
        state.update { map ->
            val keep = map.filterKeys { it !in idSet }
            removed = map.size - keep.size
            keep
        }
        return removed
    }
}
