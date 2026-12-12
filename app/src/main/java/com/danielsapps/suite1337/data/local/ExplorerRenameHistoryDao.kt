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

@Entity(
    tableName = "explorer_rename_batches",
    indices = [
        Index(value = ["createdAtMs"]),
        Index(value = ["mountId", "parentPath"])
    ]
)
data class ExplorerRenameBatchEntity(
    @PrimaryKey val batchId: String,
    val mountId: String,
    val parentPath: String,
    val summaryLabel: String,
    val itemCount: Int,
    val isUndone: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "explorer_rename_items",
    indices = [
        Index(value = ["batchId", "orderIndex"])
    ]
)
data class ExplorerRenameItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val batchId: String,
    val orderIndex: Int,
    val oldPath: String,
    val oldName: String,
    val newPath: String,
    val newName: String
)

@Dao
interface ExplorerRenameHistoryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBatch(batch: ExplorerRenameBatchEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItems(items: List<ExplorerRenameItemEntity>)

    @Transaction
    suspend fun insertBatchWithItems(
        batch: ExplorerRenameBatchEntity,
        items: List<ExplorerRenameItemEntity>
    ) {
        insertBatch(batch)
        if (items.isNotEmpty()) {
            insertItems(items)
        }
    }

    @Query("SELECT * FROM explorer_rename_batches ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecentBatches(limit: Int = 30): Flow<List<ExplorerRenameBatchEntity>>

    @Query(
        "SELECT * FROM explorer_rename_batches " +
            "WHERE isUndone = 0 AND mountId = :mountId AND parentPath = :parentPath " +
            "ORDER BY createdAtMs DESC LIMIT 1"
    )
    suspend fun getLatestUndoableBatchForFolder(
        mountId: String,
        parentPath: String
    ): ExplorerRenameBatchEntity?

    @Query("SELECT * FROM explorer_rename_batches WHERE isUndone = 0 ORDER BY createdAtMs DESC LIMIT 1")
    suspend fun getLatestUndoableBatch(): ExplorerRenameBatchEntity?

    @Query("SELECT * FROM explorer_rename_batches WHERE batchId = :batchId LIMIT 1")
    suspend fun getBatchById(batchId: String): ExplorerRenameBatchEntity?

    @Query("SELECT * FROM explorer_rename_items WHERE batchId = :batchId ORDER BY orderIndex ASC")
    suspend fun getItemsForBatch(batchId: String): List<ExplorerRenameItemEntity>

    @Query("UPDATE explorer_rename_batches SET isUndone = 1 WHERE batchId = :batchId")
    suspend fun markBatchUndone(batchId: String)

    @Query(
        "DELETE FROM explorer_rename_items WHERE batchId IN (" +
            "SELECT batchId FROM explorer_rename_batches ORDER BY createdAtMs DESC LIMIT -1 OFFSET :keepCount" +
            ")"
    )
    suspend fun pruneOldBatchItems(keepCount: Int = 100)

    @Query(
        "DELETE FROM explorer_rename_batches WHERE batchId IN (" +
            "SELECT batchId FROM explorer_rename_batches ORDER BY createdAtMs DESC LIMIT -1 OFFSET :keepCount" +
            ")"
    )
    suspend fun pruneOldBatchesOnly(keepCount: Int = 100)

    @Transaction
    suspend fun pruneOldBatches(keepCount: Int = 100) {
        pruneOldBatchItems(keepCount)
        pruneOldBatchesOnly(keepCount)
    }
}
