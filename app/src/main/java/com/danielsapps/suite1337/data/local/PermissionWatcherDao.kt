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
    tableName = "package_permission_snapshots",
    indices = [
        Index(value = ["profileUserId"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class PackagePermissionSnapshotEntity(
    @PrimaryKey val profileKey: String,
    val packageName: String,
    val profileUserId: Int,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val isSystemApp: Boolean,
    val requestedPermsCsv: String,
    val grantedPermsCsv: String,
    val specialGrantedCsv: String,
    val updatedAtMs: Long
)

@Entity(
    tableName = "permission_watcher_events",
    indices = [
        Index(value = ["occurredAtMs"]),
        Index(value = ["packageName"]),
        Index(value = ["eventType"])
    ]
)
data class PermissionWatcherEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val profileKey: String,
    val packageName: String,
    val appLabel: String,
    val eventType: String,
    val oldVersionName: String?,
    val newVersionName: String?,
    val oldVersionCode: Long?,
    val newVersionCode: Long?,
    val addedPermsCsv: String,
    val removedPermsCsv: String,
    val grantedPermsCsv: String,
    val revokedPermsCsv: String,
    val addedDangerousCount: Int,
    val occurredAtMs: Long
)

@Dao
interface PermissionWatcherDao {
    @Query("SELECT * FROM package_permission_snapshots")
    suspend fun getAllSnapshots(): List<PackagePermissionSnapshotEntity>

    @Query("SELECT * FROM package_permission_snapshots WHERE profileKey = :profileKey LIMIT 1")
    suspend fun getSnapshot(profileKey: String): PackagePermissionSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnapshot(snapshot: PackagePermissionSnapshotEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnapshots(snapshots: List<PackagePermissionSnapshotEntity>)

    @Query("DELETE FROM package_permission_snapshots WHERE profileKey = :profileKey")
    suspend fun deleteSnapshot(profileKey: String)

    @Query("DELETE FROM package_permission_snapshots WHERE profileKey IN (:profileKeys)")
    suspend fun deleteSnapshotsByKeys(profileKeys: List<String>)

    @Query("SELECT * FROM permission_watcher_events ORDER BY occurredAtMs DESC, id DESC LIMIT :limit")
    fun observeEvents(limit: Int = 500): Flow<List<PermissionWatcherEventEntity>>

    @Query("SELECT * FROM permission_watcher_events ORDER BY occurredAtMs DESC, id DESC LIMIT :limit")
    suspend fun getRecentEvents(limit: Int = 500): List<PermissionWatcherEventEntity>

    @Insert
    suspend fun insertEvent(event: PermissionWatcherEventEntity): Long

    @Insert
    suspend fun insertEvents(events: List<PermissionWatcherEventEntity>)

    @Query("DELETE FROM permission_watcher_events")
    suspend fun clearEvents()

    @Query("DELETE FROM permission_watcher_events WHERE occurredAtMs < :beforeMs")
    suspend fun pruneEventsBefore(beforeMs: Long): Int

    suspend fun deleteSnapshotsChunked(profileKeys: List<String>, chunkSize: Int = 400) {
        if (profileKeys.isEmpty()) return
        profileKeys.chunked(chunkSize.coerceIn(1, 800)).forEach { chunk ->
            deleteSnapshotsByKeys(chunk)
        }
    }
}
