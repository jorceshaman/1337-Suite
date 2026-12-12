package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Room-backed persistence for manual multi-tag folder overrides.
 * Stored alongside AppSettingsPreferences so folder classifications survive across restarts
 * and can be queried synchronously or reactively by Gallery, Search, and Audio Resume engines.
 */
@Entity(tableName = "folder_tag_overrides")
data class FolderTagOverrideEntity(
    @PrimaryKey val bucketId: String,
    val tagsCsv: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface FolderTagDao {
    @Query("SELECT * FROM folder_tag_overrides")
    fun observeAll(): Flow<List<FolderTagOverrideEntity>>

    @Query("SELECT * FROM folder_tag_overrides")
    suspend fun getAll(): List<FolderTagOverrideEntity>

    @Query("SELECT * FROM folder_tag_overrides WHERE bucketId = :bucketId LIMIT 1")
    suspend fun getForBucket(bucketId: String): FolderTagOverrideEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FolderTagOverrideEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<FolderTagOverrideEntity>)

    @Query("DELETE FROM folder_tag_overrides WHERE bucketId = :bucketId")
    suspend fun deleteForBucket(bucketId: String)

    @Query("DELETE FROM folder_tag_overrides WHERE bucketId IN (:bucketIds)")
    suspend fun deleteForBucketsInternal(bucketIds: List<String>)

    @Transaction
    suspend fun updateBatchOverrides(
        upserts: List<FolderTagOverrideEntity>,
        deletes: List<String>
    ) {
        RoomBatchChunker.forEachChunk(deletes) { chunk ->
            deleteForBucketsInternal(chunk)
        }
        RoomBatchChunker.forEachChunk(upserts) { chunk ->
            upsertAll(chunk)
        }
    }

    @Query("DELETE FROM folder_tag_overrides")
    suspend fun clearAll()
}
