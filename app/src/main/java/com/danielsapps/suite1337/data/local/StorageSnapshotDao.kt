package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "storage_free_snapshots",
    indices = [
        Index(value = ["volumeKey", "dayEpoch"], unique = true),
        Index(value = ["recordedAtMs"])
    ]
)
data class StorageFreeSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val volumeKey: String,
    val dayEpoch: Long,
    val totalBytes: Long,
    val freeBytes: Long,
    val recordedAtMs: Long
)

@Dao
interface StorageSnapshotDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnapshot(snapshot: StorageFreeSnapshotEntity)

    @Query(
        "SELECT * FROM storage_free_snapshots " +
            "WHERE volumeKey = :volumeKey " +
            "ORDER BY dayEpoch DESC LIMIT :limit"
    )
    suspend fun getRecentSnapshots(
        volumeKey: String,
        limit: Int = 90
    ): List<StorageFreeSnapshotEntity>

    @Query(
        "SELECT * FROM storage_free_snapshots " +
            "WHERE volumeKey = :volumeKey " +
            "ORDER BY dayEpoch DESC LIMIT :limit"
    )
    fun observeRecentSnapshots(
        volumeKey: String,
        limit: Int = 90
    ): Flow<List<StorageFreeSnapshotEntity>>

    @Query("DELETE FROM storage_free_snapshots WHERE dayEpoch < :minDayEpoch")
    suspend fun pruneOlderThan(minDayEpoch: Long): Int
}
