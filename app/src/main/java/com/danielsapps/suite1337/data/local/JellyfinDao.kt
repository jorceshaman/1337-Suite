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

/**
 * Durable offline queue for Jellyfin/Emby playback progress ticks, stopped events, and watched
 * state toggles flushed FIFO by `NetworkChangeMonitor` once connectivity returns.
 */
@Entity(
    tableName = "jellyfin_pending_sync",
    indices = [
        Index(value = ["serverId", "createdAtMs"]),
        Index(value = ["serverId", "itemId", "actionType"])
    ]
)
data class JellyfinPendingSyncEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val serverId: String,
    val itemId: String,
    val mediaSourceId: String = "",
    val actionType: String,
    val positionTicks: Long = 0L,
    val playMethod: String = "DirectPlay",
    val playSessionId: String = "",
    val eventTimestampMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val ACTION_PROGRESS = "PROGRESS"
        const val ACTION_STOPPED = "STOPPED"
        const val ACTION_MARK_PLAYED = "MARK_PLAYED"
        const val ACTION_MARK_UNPLAYED = "MARK_UNPLAYED"
    }
}

/**
 * Offline-pinned Jellyfin/Emby video & external subtitle entry stored inside
 * `filesDir/jellyfin_offline_cache/<serverId>/`.
 */
@Entity(
    tableName = "jellyfin_pinned_items",
    primaryKeys = ["serverId", "itemId"],
    indices = [
        Index(value = ["serverId", "lastAccessedAtMs"])
    ]
)
data class JellyfinPinnedItemEntity(
    val serverId: String,
    val itemId: String,
    val mediaSourceId: String = "",
    val title: String,
    val seriesName: String = "",
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val itemType: String = "Movie",
    val overview: String = "",
    val localFilePath: String,
    val subtitlePathsSerialized: String = "",
    val mimeType: String = "video/mp4",
    val container: String = "mp4",
    val sizeBytes: Long = 0L,
    val durationTicks: Long = 0L,
    val resumePositionTicks: Long = 0L,
    val isPlayed: Boolean = false,
    val imageTag: String? = null,
    val pinnedAtMs: Long = System.currentTimeMillis(),
    val lastAccessedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface JellyfinDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingSync(entity: JellyfinPendingSyncEntity): Long

    @Query("SELECT * FROM jellyfin_pending_sync WHERE serverId = :serverId ORDER BY createdAtMs ASC, id ASC")
    suspend fun getPendingSyncOrdered(serverId: String): List<JellyfinPendingSyncEntity>

    @Query("SELECT COUNT(*) FROM jellyfin_pending_sync WHERE serverId = :serverId")
    fun observePendingSyncCount(serverId: String): Flow<Int>

    @Query("DELETE FROM jellyfin_pending_sync WHERE id = :id")
    suspend fun deletePendingSyncById(id: Long)

    @Query(
        "DELETE FROM jellyfin_pending_sync WHERE serverId = :serverId AND itemId = :itemId " +
            "AND actionType IN (:actionTypes)"
    )
    suspend fun deleteCoalescedPendingSync(
        serverId: String,
        itemId: String,
        actionTypes: List<String>
    )

    @Query("DELETE FROM jellyfin_pending_sync WHERE serverId = :serverId")
    suspend fun clearPendingSyncForServer(serverId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPinnedItem(entity: JellyfinPinnedItemEntity)

    @Query("SELECT * FROM jellyfin_pinned_items WHERE serverId = :serverId AND itemId = :itemId LIMIT 1")
    suspend fun getPinnedItem(serverId: String, itemId: String): JellyfinPinnedItemEntity?

    @Query("SELECT * FROM jellyfin_pinned_items WHERE serverId = :serverId ORDER BY pinnedAtMs DESC")
    fun observePinnedItems(serverId: String): Flow<List<JellyfinPinnedItemEntity>>

    @Query("SELECT * FROM jellyfin_pinned_items WHERE serverId = :serverId ORDER BY lastAccessedAtMs ASC")
    suspend fun getAllPinnedItems(serverId: String): List<JellyfinPinnedItemEntity>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM jellyfin_pinned_items WHERE serverId = :serverId")
    suspend fun sumPinnedBytes(serverId: String): Long

    @Query("SELECT COUNT(*) FROM jellyfin_pinned_items WHERE serverId = :serverId")
    suspend fun countPinnedItems(serverId: String): Int

    @Query(
        "UPDATE jellyfin_pinned_items SET lastAccessedAtMs = :nowMs " +
            "WHERE serverId = :serverId AND itemId = :itemId"
    )
    suspend fun touchPinnedItem(serverId: String, itemId: String, nowMs: Long)

    @Query(
        "UPDATE jellyfin_pinned_items SET resumePositionTicks = :positionTicks, isPlayed = :played " +
            "WHERE serverId = :serverId AND itemId = :itemId"
    )
    suspend fun updatePinnedPlaybackState(
        serverId: String,
        itemId: String,
        positionTicks: Long,
        played: Boolean
    )

    @Query("DELETE FROM jellyfin_pinned_items WHERE serverId = :serverId AND itemId = :itemId")
    suspend fun deletePinnedItem(serverId: String, itemId: String)

    @Query("DELETE FROM jellyfin_pinned_items WHERE serverId = :serverId")
    suspend fun clearPinnedForServer(serverId: String)
}

/**
 * Pure-JVM in-memory [JellyfinDao] implementation for unit testing progress coalescing, FIFO flush,
 * and offline cache accounting without Robolectric.
 */
class InMemoryJellyfinDao : JellyfinDao {
    private val pendingFlow = MutableStateFlow<List<JellyfinPendingSyncEntity>>(emptyList())
    private val pinnedFlow = MutableStateFlow<Map<Pair<String, String>, JellyfinPinnedItemEntity>>(emptyMap())
    private var nextId = 1L

    override suspend fun insertPendingSync(entity: JellyfinPendingSyncEntity): Long {
        val assigned = if (entity.id == 0L) nextId++ else entity.id
        pendingFlow.value = pendingFlow.value + entity.copy(id = assigned)
        return assigned
    }

    override suspend fun getPendingSyncOrdered(serverId: String): List<JellyfinPendingSyncEntity> =
        pendingFlow.value
            .filter { it.serverId == serverId }
            .sortedWith(compareBy({ it.createdAtMs }, { it.id }))

    override fun observePendingSyncCount(serverId: String): Flow<Int> =
        pendingFlow.map { list -> list.count { it.serverId == serverId } }

    override suspend fun deletePendingSyncById(id: Long) {
        pendingFlow.value = pendingFlow.value.filterNot { it.id == id }
    }

    override suspend fun deleteCoalescedPendingSync(
        serverId: String,
        itemId: String,
        actionTypes: List<String>
    ) {
        val set = actionTypes.toSet()
        pendingFlow.value = pendingFlow.value.filterNot {
            it.serverId == serverId && it.itemId == itemId && it.actionType in set
        }
    }

    override suspend fun clearPendingSyncForServer(serverId: String) {
        pendingFlow.value = pendingFlow.value.filterNot { it.serverId == serverId }
    }

    override suspend fun upsertPinnedItem(entity: JellyfinPinnedItemEntity) {
        pinnedFlow.value = pinnedFlow.value + ((entity.serverId to entity.itemId) to entity)
    }

    override suspend fun getPinnedItem(serverId: String, itemId: String): JellyfinPinnedItemEntity? =
        pinnedFlow.value[serverId to itemId]

    override fun observePinnedItems(serverId: String): Flow<List<JellyfinPinnedItemEntity>> =
        pinnedFlow.map { map ->
            map.values.filter { it.serverId == serverId }.sortedByDescending { it.pinnedAtMs }
        }

    override suspend fun getAllPinnedItems(serverId: String): List<JellyfinPinnedItemEntity> =
        pinnedFlow.value.values.filter { it.serverId == serverId }.sortedBy { it.lastAccessedAtMs }

    override suspend fun sumPinnedBytes(serverId: String): Long =
        pinnedFlow.value.values.filter { it.serverId == serverId }.sumOf { it.sizeBytes }

    override suspend fun countPinnedItems(serverId: String): Int =
        pinnedFlow.value.values.count { it.serverId == serverId }

    override suspend fun touchPinnedItem(serverId: String, itemId: String, nowMs: Long) {
        val existing = pinnedFlow.value[serverId to itemId] ?: return
        pinnedFlow.value = pinnedFlow.value + ((serverId to itemId) to existing.copy(lastAccessedAtMs = nowMs))
    }

    override suspend fun updatePinnedPlaybackState(
        serverId: String,
        itemId: String,
        positionTicks: Long,
        played: Boolean
    ) {
        val existing = pinnedFlow.value[serverId to itemId] ?: return
        pinnedFlow.value = pinnedFlow.value + (
            (serverId to itemId) to existing.copy(resumePositionTicks = positionTicks, isPlayed = played)
            )
    }

    override suspend fun deletePinnedItem(serverId: String, itemId: String) {
        pinnedFlow.value = pinnedFlow.value - (serverId to itemId)
    }

    override suspend fun clearPinnedForServer(serverId: String) {
        pinnedFlow.value = pinnedFlow.value.filterKeys { it.first != serverId }
    }
}
