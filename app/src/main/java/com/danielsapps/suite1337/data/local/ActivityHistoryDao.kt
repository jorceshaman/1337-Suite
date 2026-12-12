package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID

enum class ActivityCategory(val label: String) {
    MEDIA_EDIT("Media Edit"),
    ARCHIVE("Archive"),
    LOCAL_AI("AI Pass"),
    REMOTE_TRANSFER("Transfer"),
    SYNC("Sync");

    companion object {
        fun fromName(raw: String?): ActivityCategory =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: MEDIA_EDIT
    }
}

enum class ActivityRerunType {
    MEDIA_BATCH,
    ARCHIVE_JOB,
    IOPAINT_BATCH,
    AI_ENHANCER_BATCH,
    REMOTE_TRANSFER,
    FOLDER_SYNC,
    AUTO_TAG_FOLDER,
    LIBRARY_AUTO_TAG_BATCH,
    LOCAL_AI_STUDIO,
    IOPAINT_STUDIO,
    SNAPOTTER_STUDIO,
    AI_ENHANCER_STUDIO,
    VISION_LLM_STUDIO,
    WORKFLOW_BATCH,
    WORKFLOW_BUILDER,
    ONNX_MODEL_DOWNLOAD,
    AI_STEM_SUBTITLE_BATCH,
    FORMAT_CONVERSION_BATCH,
    NONE;

    companion object {
        fun fromName(raw: String?): ActivityRerunType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NONE
    }
}

@Entity(
    tableName = "activity_history",
    indices = [
        Index(value = ["completedAtMs"]),
        Index(value = ["category"]),
        Index(value = ["category", "completedAtMs"]),
        Index(value = ["serviceId", "completedAtMs"])
    ]
)
data class ActivityHistoryEntity(
    @PrimaryKey val id: String,
    val category: String,
    val title: String,
    val subtitle: String,
    val status: String,
    val serviceId: String? = null,
    val engineOrTierLabel: String? = null,
    val primaryOutputUri: String? = null,
    val allOutputUrisSerialized: String = "",
    val rerunType: String = ActivityRerunType.NONE.name,
    val rerunPayload: String = "",
    val bytesProcessed: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null,
    val completedAtMs: Long = System.currentTimeMillis()
) {
    val categoryEnum: ActivityCategory
        get() = ActivityCategory.fromName(category)

    val rerunTypeEnum: ActivityRerunType
        get() = ActivityRerunType.fromName(rerunType)

    val outputUriStrings: List<String>
        get() = ExternalPayloadSpillStore.readPayload(allOutputUrisSerialized)
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOfNotNull(primaryOutputUri?.takeIf { it.isNotBlank() }) }

    fun resolvedRerunPayload(): String = ExternalPayloadSpillStore.readPayload(rerunPayload)

    fun resolvedErrorMessage(): String? =
        errorMessage?.let { ExternalPayloadSpillStore.readPayload(it).ifBlank { null } }
}

@Dao
interface ActivityHistoryDao {
    @Query("SELECT * FROM activity_history ORDER BY completedAtMs DESC LIMIT :limit")
    fun observeAll(limit: Int = 250): Flow<List<ActivityHistoryEntity>>

    @Query("SELECT * FROM activity_history WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ActivityHistoryEntity?

    @Query("SELECT id FROM activity_history")
    suspend fun getExistingIds(): List<String>

    @Query("SELECT * FROM activity_history WHERE completedAtMs < :cutoffMs")
    suspend fun getOlderThan(cutoffMs: Long): List<ActivityHistoryEntity>

    @Query("SELECT * FROM activity_history ORDER BY completedAtMs DESC LIMIT -1 OFFSET :keepCount")
    suspend fun getOverflowRows(keepCount: Int): List<ActivityHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ActivityHistoryEntity)

    @Query("DELETE FROM activity_history WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM activity_history WHERE id IN (:ids)")
    suspend fun deleteByIdsInternal(ids: List<String>)

    @Transaction
    suspend fun deleteByIdsChunked(ids: Collection<String>) {
        RoomBatchChunker.forEachChunk(ids) { chunk ->
            deleteByIdsInternal(chunk)
        }
    }

    @Query("DELETE FROM activity_history")
    suspend fun clearAll()
}

class InMemoryActivityHistoryDao : ActivityHistoryDao {
    private val map = MutableStateFlow<Map<String, ActivityHistoryEntity>>(emptyMap())

    override fun observeAll(limit: Int): Flow<List<ActivityHistoryEntity>> =
        map.map { entries ->
            entries.values.sortedByDescending { it.completedAtMs }.take(limit)
        }

    override suspend fun getById(id: String): ActivityHistoryEntity? = map.value[id]

    override suspend fun getExistingIds(): List<String> = map.value.keys.toList()

    override suspend fun getOlderThan(cutoffMs: Long): List<ActivityHistoryEntity> =
        map.value.values.filter { it.completedAtMs < cutoffMs }

    override suspend fun getOverflowRows(keepCount: Int): List<ActivityHistoryEntity> =
        map.value.values.sortedByDescending { it.completedAtMs }.drop(keepCount.coerceAtLeast(0))

    override suspend fun upsert(entity: ActivityHistoryEntity) {
        map.update { it + (entity.id to entity) }
    }

    override suspend fun deleteById(id: String) {
        map.update { it - id }
    }

    override suspend fun deleteByIdsInternal(ids: List<String>) {
        map.update { it - ids.toSet() }
    }

    override suspend fun clearAll() {
        map.value = emptyMap()
    }
}

class ActivityHistoryRepository(
    private val dao: ActivityHistoryDao,
    private val spillDir: File? = null,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    fun observeHistory(limit: Int = 250): Flow<List<ActivityHistoryEntity>> = dao.observeAll(limit)

    suspend fun getById(id: String): ActivityHistoryEntity? = dao.getById(id)

    suspend fun getExistingIds(): Set<String> = dao.getExistingIds().toHashSet()

    suspend fun recordCompleted(
        id: String = UUID.randomUUID().toString(),
        category: ActivityCategory,
        title: String,
        subtitle: String,
        status: String,
        serviceId: String? = null,
        engineOrTierLabel: String? = null,
        outputUriStrings: List<String> = emptyList(),
        rerunType: ActivityRerunType = ActivityRerunType.NONE,
        rerunPayload: String = "",
        bytesProcessed: Long = 0L,
        durationMs: Long = 0L,
        errorMessage: String? = null,
        completedAtMs: Long = clockMs()
    ) {
        val cleanOutputs = outputUriStrings.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val joinedOutputs = cleanOutputs.joinToString("\n")
        val sanitizedErr = SensitiveErrorSanitizer.sanitizeMessage(errorMessage)
        val storedOutputs = if (spillDir != null) {
            ExternalPayloadSpillStore.writeOrInline(spillDir, "out_$id", joinedOutputs)
        } else joinedOutputs
        val storedRerun = if (spillDir != null && !ExternalPayloadSpillStore.isSpilled(rerunPayload)) {
            ExternalPayloadSpillStore.writeOrInline(spillDir, "rerun_$id", rerunPayload)
        } else rerunPayload
        val storedError = if (sanitizedErr != null && spillDir != null) {
            ExternalPayloadSpillStore.writeOrInline(spillDir, "err_$id", sanitizedErr)
        } else sanitizedErr

        dao.upsert(
            ActivityHistoryEntity(
                id = id,
                category = category.name,
                title = title,
                subtitle = subtitle,
                status = status,
                serviceId = serviceId,
                engineOrTierLabel = engineOrTierLabel,
                primaryOutputUri = cleanOutputs.firstOrNull(),
                allOutputUrisSerialized = storedOutputs,
                rerunType = rerunType.name,
                rerunPayload = storedRerun,
                bytesProcessed = bytesProcessed.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                errorMessage = storedError,
                completedAtMs = completedAtMs
            )
        )
    }

    suspend fun deleteEntry(id: String) {
        dao.getById(id)?.let { deleteSpilledPayloads(it) }
        dao.deleteById(id)
    }

    suspend fun clearHistory() {
        spillDir?.listFiles()?.forEach { runCatching { it.delete() } }
        dao.clearAll()
    }

    suspend fun pruneRetention(maxEntries: Int = 1_000, maxAgeMs: Long = 90L * 86_400_000L): Int {
        val cutoff = clockMs() - maxAgeMs
        val old = dao.getOlderThan(cutoff)
        val overflow = dao.getOverflowRows(maxEntries)
        val toRemove = (old + overflow).distinctBy { it.id }
        if (toRemove.isEmpty()) return 0
        toRemove.forEach(::deleteSpilledPayloads)
        dao.deleteByIdsChunked(toRemove.map { it.id })
        return toRemove.size
    }

    private fun deleteSpilledPayloads(entity: ActivityHistoryEntity) {
        ExternalPayloadSpillStore.deleteIfSpilled(entity.allOutputUrisSerialized)
        ExternalPayloadSpillStore.deleteIfSpilled(entity.rerunPayload)
        ExternalPayloadSpillStore.deleteIfSpilled(entity.errorMessage)
    }
}
