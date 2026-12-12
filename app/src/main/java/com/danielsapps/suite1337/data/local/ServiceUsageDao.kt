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
import java.util.concurrent.atomic.AtomicLong

data class ServiceUsageAggregateRow(
    val serviceId: String,
    val totalUploadedBytes: Long,
    val totalDownloadedBytes: Long,
    val totalRequests: Int,
    val totalPromptTokens: Long,
    val totalOutputTokens: Long,
    val totalTokens: Long,
    val totalImageCalls: Int
)

enum class FgsQuotaType(val label: String) {
    DATA_SYNC("dataSync (LAN / Sync)"),
    MEDIA_PROCESSING("mediaProcessing (FFmpeg / AI)");

    companion object {
        fun fromName(raw: String?): FgsQuotaType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DATA_SYNC
    }
}

@Entity(
    tableName = "service_usage_entries",
    indices = [
        Index(value = ["serviceId", "timestampMs"]),
        Index(value = ["timestampMs"])
    ]
)
data class ServiceUsageEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val serviceId: String,
    val uploadedBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val requestCount: Int = 0,
    val tokenCount: Long = 0L,
    val promptTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val imageCallCount: Int = 0,
    val modelName: String = "",
    val operationType: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "service_quota_cache")
data class ServiceQuotaCacheEntity(
    @PrimaryKey val serviceId: String,
    val usedBytes: Long? = null,
    val totalBytes: Long? = null,
    val availableBytes: Long? = null,
    val note: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "fgs_runtime_sessions",
    indices = [
        Index(value = ["fgsType", "startedAtMs"]),
        Index(value = ["endedAtMs", "startedAtMs"])
    ]
)
data class FgsRuntimeSessionEntity(
    @PrimaryKey val sessionId: String,
    val fgsType: String,
    val sourceTag: String,
    val startedAtMs: Long,
    val endedAtMs: Long? = null
)

@Dao
interface ServiceUsageDao {
    @Query("SELECT * FROM service_usage_entries WHERE timestampMs >= :sinceMs ORDER BY timestampMs DESC")
    fun observeUsageEntriesSince(sinceMs: Long): Flow<List<ServiceUsageEntryEntity>>

    @Query(
        "SELECT serviceId, " +
            "COALESCE(SUM(uploadedBytes), 0) AS totalUploadedBytes, " +
            "COALESCE(SUM(downloadedBytes), 0) AS totalDownloadedBytes, " +
            "COALESCE(SUM(requestCount), 0) AS totalRequests, " +
            "COALESCE(SUM(promptTokens), 0) AS totalPromptTokens, " +
            "COALESCE(SUM(outputTokens), 0) AS totalOutputTokens, " +
            "COALESCE(SUM(CASE WHEN tokenCount > (promptTokens + outputTokens) THEN tokenCount ELSE (promptTokens + outputTokens) END), 0) AS totalTokens, " +
            "COALESCE(SUM(imageCallCount), 0) AS totalImageCalls " +
            "FROM service_usage_entries WHERE timestampMs >= :sinceMs GROUP BY serviceId"
    )
    fun observeUsageAggregatesSince(sinceMs: Long): Flow<List<ServiceUsageAggregateRow>>

    @Query("SELECT * FROM service_usage_entries WHERE timestampMs >= :sinceMs")
    suspend fun getUsageEntriesSince(sinceMs: Long): List<ServiceUsageEntryEntity>

    @Query("SELECT * FROM service_usage_entries WHERE serviceId = :serviceId AND timestampMs >= :sinceMs ORDER BY timestampMs DESC")
    suspend fun getUsageEntriesForServiceSince(serviceId: String, sinceMs: Long): List<ServiceUsageEntryEntity>

    @Query("DELETE FROM service_usage_entries WHERE serviceId = :serviceId")
    suspend fun deleteUsageForService(serviceId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUsageEntry(entry: ServiceUsageEntryEntity): Long

    @Query("DELETE FROM service_usage_entries WHERE timestampMs < :cutoffMs")
    suspend fun pruneUsageBefore(cutoffMs: Long)

    @Query("SELECT * FROM service_quota_cache")
    fun observeAllQuotaCaches(): Flow<List<ServiceQuotaCacheEntity>>

    @Query("SELECT * FROM service_quota_cache WHERE serviceId = :serviceId LIMIT 1")
    suspend fun getQuotaCache(serviceId: String): ServiceQuotaCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQuotaCache(cache: ServiceQuotaCacheEntity)

    @Query("DELETE FROM service_quota_cache WHERE serviceId = :serviceId")
    suspend fun deleteQuotaCache(serviceId: String)

    @Query("SELECT * FROM fgs_runtime_sessions WHERE endedAtMs IS NULL OR endedAtMs >= :sinceMs ORDER BY startedAtMs ASC")
    fun observeFgsSessionsSince(sinceMs: Long): Flow<List<FgsRuntimeSessionEntity>>

    @Query("SELECT * FROM fgs_runtime_sessions WHERE endedAtMs IS NULL OR endedAtMs >= :sinceMs ORDER BY startedAtMs ASC")
    suspend fun getFgsSessionsSince(sinceMs: Long): List<FgsRuntimeSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFgsSession(session: FgsRuntimeSessionEntity)

    @Query("UPDATE fgs_runtime_sessions SET endedAtMs = :endedAtMs WHERE sessionId = :sessionId")
    suspend fun finishFgsSession(sessionId: String, endedAtMs: Long)

    @Query(
        "UPDATE fgs_runtime_sessions " +
            "SET endedAtMs = CASE " +
            "WHEN :nowMs < startedAtMs THEN startedAtMs " +
            "WHEN :nowMs < (startedAtMs + :maxGraceMs) THEN :nowMs " +
            "ELSE (startedAtMs + :maxGraceMs) END " +
            "WHERE endedAtMs IS NULL AND startedAtMs < :processStartMs"
    )
    suspend fun closeDanglingFgsSessions(
        processStartMs: Long,
        maxGraceMs: Long,
        nowMs: Long
    )

    @Query("DELETE FROM fgs_runtime_sessions WHERE endedAtMs IS NOT NULL AND endedAtMs < :cutoffMs")
    suspend fun pruneFgsSessionsBefore(cutoffMs: Long)
}

class InMemoryServiceUsageDao : ServiceUsageDao {
    private val nextUsageId = AtomicLong(1L)
    private val usageEntries = MutableStateFlow<List<ServiceUsageEntryEntity>>(emptyList())
    private val quotaCaches = MutableStateFlow<Map<String, ServiceQuotaCacheEntity>>(emptyMap())
    private val fgsSessions = MutableStateFlow<Map<String, FgsRuntimeSessionEntity>>(emptyMap())

    override fun observeUsageEntriesSince(sinceMs: Long): Flow<List<ServiceUsageEntryEntity>> =
        usageEntries.map { list -> list.filter { it.timestampMs >= sinceMs } }

    override fun observeUsageAggregatesSince(sinceMs: Long): Flow<List<ServiceUsageAggregateRow>> =
        usageEntries.map { list ->
            list.asSequence()
                .filter { it.timestampMs >= sinceMs }
                .groupBy { it.serviceId }
                .map { (serviceId, rows) ->
                    ServiceUsageAggregateRow(
                        serviceId = serviceId,
                        totalUploadedBytes = rows.sumOf { it.uploadedBytes },
                        totalDownloadedBytes = rows.sumOf { it.downloadedBytes },
                        totalRequests = rows.sumOf { it.requestCount },
                        totalPromptTokens = rows.sumOf { it.promptTokens },
                        totalOutputTokens = rows.sumOf { it.outputTokens },
                        totalTokens = rows.sumOf { maxOf(it.tokenCount, it.promptTokens + it.outputTokens) },
                        totalImageCalls = rows.sumOf { it.imageCallCount }
                    )
                }
        }

    override suspend fun getUsageEntriesSince(sinceMs: Long): List<ServiceUsageEntryEntity> =
        usageEntries.value.filter { it.timestampMs >= sinceMs }

    override suspend fun getUsageEntriesForServiceSince(serviceId: String, sinceMs: Long): List<ServiceUsageEntryEntity> =
        usageEntries.value.filter { it.serviceId == serviceId && it.timestampMs >= sinceMs }
            .sortedByDescending { it.timestampMs }

    override suspend fun deleteUsageForService(serviceId: String) {
        usageEntries.update { list -> list.filterNot { it.serviceId == serviceId } }
    }

    override suspend fun insertUsageEntry(entry: ServiceUsageEntryEntity): Long {
        val assigned = if (entry.id == 0L) nextUsageId.getAndIncrement() else entry.id
        usageEntries.update { it + entry.copy(id = assigned) }
        return assigned
    }

    override suspend fun pruneUsageBefore(cutoffMs: Long) {
        usageEntries.update { list -> list.filterNot { it.timestampMs < cutoffMs } }
    }

    override fun observeAllQuotaCaches(): Flow<List<ServiceQuotaCacheEntity>> =
        quotaCaches.map { it.values.toList() }

    override suspend fun getQuotaCache(serviceId: String): ServiceQuotaCacheEntity? =
        quotaCaches.value[serviceId]

    override suspend fun upsertQuotaCache(cache: ServiceQuotaCacheEntity) {
        quotaCaches.update { it + (cache.serviceId to cache) }
    }

    override suspend fun deleteQuotaCache(serviceId: String) {
        quotaCaches.update { it - serviceId }
    }

    override fun observeFgsSessionsSince(sinceMs: Long): Flow<List<FgsRuntimeSessionEntity>> =
        fgsSessions.map { map ->
            map.values
                .filter { it.endedAtMs == null || it.endedAtMs >= sinceMs }
                .sortedBy { it.startedAtMs }
        }

    override suspend fun getFgsSessionsSince(sinceMs: Long): List<FgsRuntimeSessionEntity> =
        fgsSessions.value.values
            .filter { it.endedAtMs == null || it.endedAtMs >= sinceMs }
            .sortedBy { it.startedAtMs }

    override suspend fun upsertFgsSession(session: FgsRuntimeSessionEntity) {
        fgsSessions.update { it + (session.sessionId to session) }
    }

    override suspend fun finishFgsSession(sessionId: String, endedAtMs: Long) {
        fgsSessions.update { map ->
            val existing = map[sessionId] ?: return@update map
            map + (sessionId to existing.copy(endedAtMs = endedAtMs))
        }
    }

    override suspend fun closeDanglingFgsSessions(
        processStartMs: Long,
        maxGraceMs: Long,
        nowMs: Long
    ) {
        fgsSessions.update { map ->
            map.mapValues { (_, session) ->
                if (session.endedAtMs == null && session.startedAtMs < processStartMs) {
                    val capped = minOf(nowMs, session.startedAtMs + maxGraceMs)
                        .coerceAtLeast(session.startedAtMs)
                    session.copy(endedAtMs = capped)
                } else {
                    session
                }
            }
        }
    }

    override suspend fun pruneFgsSessionsBefore(cutoffMs: Long) {
        fgsSessions.update { map ->
            map.filterValues { it.endedAtMs == null || it.endedAtMs >= cutoffMs }
        }
    }
}
