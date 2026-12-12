package com.danielsapps.suite1337.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

@Entity(
    tableName = "folder_sync_profiles",
    indices = [
        Index(value = ["isEnabled"]),
        Index(value = ["remoteProviderId"]),
        Index(value = ["isEnabled", "scheduleIntervalMinutes", "createdAtMs"])
    ]
)
data class SyncProfileEntity(
    @PrimaryKey val profileId: String,
    val name: String,
    val isEnabled: Boolean = true,
    val localMountId: String,
    val localPath: String,
    val remoteProviderId: String,
    val remoteServiceId: String? = null,
    val remotePath: String,
    val syncMode: String,
    val conflictPolicy: String,
    val includeGlobsRaw: String = "",
    val excludeGlobsRaw: String = "",
    val includeRegex: String = "",
    val excludeRegex: String = "",
    val minSizeBytes: Long = 0L,
    val maxSizeBytes: Long = 0L,
    val hiddenDotfileRule: String = "EXCLUDE_DOTFILES",
    val nomediaRule: String = "EXCLUDE_NOMEDIA_FOLDERS",
    val authorizeProtectedVaultFolders: Boolean = false,
    val useRecycleBinForLocalDeletes: Boolean = true,
    val circuitBreakerEnabled: Boolean = true,
    val circuitBreakerMaxDeletePercent: Int = 25,
    val circuitBreakerMaxDeleteCount: Int = 50,
    val scheduleIntervalMinutes: Int = 0,
    val allowMobileData: Boolean = false,
    val tier1LanOnly: Boolean = false,
    val requiresCharging: Boolean = false,
    val requiresBatteryNotLow: Boolean = true,
    val lastSyncAtMs: Long = 0L,
    val lastSyncStatus: String = "IDLE",
    val lastSyncSummary: String = "",
    val lastUploadedCount: Int = 0,
    val lastDownloadedCount: Int = 0,
    val lastDeletedCount: Int = 0,
    val lastConflictCount: Int = 0,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    @ColumnInfo(defaultValue = "[]")
    val sourceFolderUrisJson: String = "[]",
    @ColumnInfo(defaultValue = "[]")
    val excludedSubfoldersJson: String = "[]",
    @ColumnInfo(defaultValue = "SUBFOLDER_PER_SOURCE")
    val multiFolderLayoutMode: String = "SUBFOLDER_PER_SOURCE",
    @ColumnInfo(defaultValue = "1")
    val useHashVerification: Boolean = true,
    @ColumnInfo(defaultValue = "1")
    val ignoreDuplicateHashFiles: Boolean = true,
    @ColumnInfo(defaultValue = "ASK_ON_MANUAL_RENAME_BACKGROUND")
    val sameNameDifferentHashPolicy: String = "ASK_ON_MANUAL_RENAME_BACKGROUND",
)

@Entity(
    tableName = "sync_state_ledger",
    primaryKeys = ["profileId", "relativePath"],
    foreignKeys = [
        ForeignKey(
            entity = SyncProfileEntity::class,
            parentColumns = ["profileId"],
            childColumns = ["profileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["profileId", "contentHash"])
    ]
)
data class SyncStateLedgerEntity(
    val profileId: String,
    val relativePath: String,
    val localMtime: Long,
    val localSize: Long,
    val remoteIdOrEtag: String,
    val remoteMtime: Long,
    val remoteSize: Long,
    val contentHash: String? = null,
    val syncedAtMs: Long = 0L
)

data class ProfileLedgerCountRow(
    val profileId: String,
    val entryCount: Int
)

@Dao
interface FolderSyncDao {
    @Query("SELECT * FROM folder_sync_profiles ORDER BY createdAtMs ASC, name ASC")
    fun observeProfiles(): Flow<List<SyncProfileEntity>>

    @Query("SELECT * FROM folder_sync_profiles ORDER BY createdAtMs ASC, name ASC")
    suspend fun getAllProfiles(): List<SyncProfileEntity>

    @Query("SELECT * FROM folder_sync_profiles WHERE isEnabled = 1 AND scheduleIntervalMinutes >= 15 ORDER BY createdAtMs ASC")
    suspend fun getEnabledScheduledProfiles(): List<SyncProfileEntity>

    @Query("SELECT * FROM folder_sync_profiles WHERE profileId = :profileId LIMIT 1")
    suspend fun getProfileById(profileId: String): SyncProfileEntity?

    /**
     * Real UPSERT (INSERT or UPDATE in place). `INSERT OR REPLACE` would delete the parent row first
     * and cascade-delete every `sync_state_ledger` row of the profile on each edit.
     */
    @Upsert
    suspend fun upsertProfile(entity: SyncProfileEntity)

    @Query(
        "UPDATE folder_sync_profiles " +
            "SET lastSyncAtMs = :lastSyncAtMs, " +
            "lastSyncStatus = :status, " +
            "lastSyncSummary = :summary, " +
            "lastUploadedCount = :uploaded, " +
            "lastDownloadedCount = :downloaded, " +
            "lastDeletedCount = :deleted, " +
            "lastConflictCount = :conflicts, " +
            "updatedAtMs = :updatedAtMs " +
            "WHERE profileId = :profileId"
    )
    suspend fun updateRunOutcome(
        profileId: String,
        lastSyncAtMs: Long,
        status: String,
        summary: String,
        uploaded: Int,
        downloaded: Int,
        deleted: Int,
        conflicts: Int,
        updatedAtMs: Long
    )

    @Query("DELETE FROM folder_sync_profiles WHERE profileId = :profileId")
    suspend fun deleteProfileById(profileId: String)

    @Query("SELECT * FROM sync_state_ledger WHERE profileId = :profileId ORDER BY relativePath ASC")
    suspend fun getLedgerForProfile(profileId: String): List<SyncStateLedgerEntity>

    @Query("SELECT COUNT(*) FROM sync_state_ledger WHERE profileId = :profileId")
    suspend fun countLedgerForProfile(profileId: String): Int

    @Query("SELECT profileId, COUNT(*) AS entryCount FROM sync_state_ledger GROUP BY profileId")
    fun observeLedgerCounts(): Flow<List<ProfileLedgerCountRow>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLedgerEntry(entry: SyncStateLedgerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLedgerEntries(entries: List<SyncStateLedgerEntity>)

    @Transaction
    suspend fun upsertLedgerEntriesChunked(entries: List<SyncStateLedgerEntity>) {
        RoomBatchChunker.forEachChunk(entries) { chunk ->
            upsertLedgerEntries(chunk)
        }
    }

    @Query("DELETE FROM sync_state_ledger WHERE profileId = :profileId AND relativePath = :relativePath")
    suspend fun deleteLedgerEntry(profileId: String, relativePath: String)

    @Query("DELETE FROM sync_state_ledger WHERE profileId = :profileId AND relativePath IN (:relativePaths)")
    suspend fun deleteLedgerPathsInternal(profileId: String, relativePaths: List<String>)

    @Transaction
    suspend fun deleteLedgerPathsChunked(profileId: String, relativePaths: Collection<String>) {
        RoomBatchChunker.forEachChunk(relativePaths) { chunk ->
            deleteLedgerPathsInternal(profileId, chunk)
        }
    }

    @Transaction
    suspend fun replaceProfilesTransactional(profiles: List<SyncProfileEntity>, merge: Boolean) {
        if (!merge) {
            val incomingIds = profiles.mapTo(HashSet(profiles.size)) { it.profileId }
            getAllProfiles()
                .filter { it.profileId !in incomingIds }
                .forEach { deleteProfileById(it.profileId) }
        }
        profiles.forEach { incoming ->
            val existing = getProfileById(incoming.profileId)
            if (existing != null && syncIdentityChanged(existing, incoming)) {
                // Ledger rows describe a specific local<->remote pairing; drop them when it changes.
                clearLedgerForProfile(incoming.profileId)
            }
            upsertProfile(incoming)
        }
    }

    @Query("DELETE FROM sync_state_ledger WHERE profileId = :profileId")
    suspend fun clearLedgerForProfile(profileId: String)
}

/** True when the local/remote pairing differs so existing ledger rows are no longer meaningful. */
internal fun syncIdentityChanged(existing: SyncProfileEntity, incoming: SyncProfileEntity): Boolean =
    existing.localMountId != incoming.localMountId ||
        existing.localPath != incoming.localPath ||
        existing.remoteProviderId != incoming.remoteProviderId ||
        existing.remoteServiceId != incoming.remoteServiceId ||
        existing.remotePath != incoming.remotePath ||
        existing.syncMode != incoming.syncMode

class InMemoryFolderSyncDao : FolderSyncDao {
    private val profiles = MutableStateFlow<Map<String, SyncProfileEntity>>(emptyMap())
    private val ledger = MutableStateFlow<Map<Pair<String, String>, SyncStateLedgerEntity>>(emptyMap())

    override fun observeProfiles(): Flow<List<SyncProfileEntity>> =
        profiles.map { map ->
            map.values.sortedWith(compareBy<SyncProfileEntity>({ it.createdAtMs }, { it.name }))
        }

    override suspend fun getAllProfiles(): List<SyncProfileEntity> =
        profiles.value.values.sortedWith(compareBy<SyncProfileEntity>({ it.createdAtMs }, { it.name }))

    override suspend fun getEnabledScheduledProfiles(): List<SyncProfileEntity> =
        profiles.value.values
            .filter { it.isEnabled && it.scheduleIntervalMinutes >= 15 }
            .sortedBy { it.createdAtMs }

    override suspend fun getProfileById(profileId: String): SyncProfileEntity? =
        profiles.value[profileId]

    override suspend fun upsertProfile(entity: SyncProfileEntity) {
        profiles.update { it + (entity.profileId to entity) }
    }

    override suspend fun updateRunOutcome(
        profileId: String,
        lastSyncAtMs: Long,
        status: String,
        summary: String,
        uploaded: Int,
        downloaded: Int,
        deleted: Int,
        conflicts: Int,
        updatedAtMs: Long
    ) {
        profiles.update { current ->
            val existing = current[profileId] ?: return@update current
            current + (
                profileId to existing.copy(
                    lastSyncAtMs = lastSyncAtMs,
                    lastSyncStatus = status,
                    lastSyncSummary = summary,
                    lastUploadedCount = uploaded,
                    lastDownloadedCount = downloaded,
                    lastDeletedCount = deleted,
                    lastConflictCount = conflicts,
                    updatedAtMs = updatedAtMs
                )
                )
        }
    }

    override suspend fun deleteProfileById(profileId: String) {
        profiles.update { it - profileId }
        clearLedgerForProfile(profileId)
    }

    override suspend fun getLedgerForProfile(profileId: String): List<SyncStateLedgerEntity> =
        ledger.value.values
            .filter { it.profileId == profileId }
            .sortedBy { it.relativePath }

    override suspend fun countLedgerForProfile(profileId: String): Int =
        ledger.value.values.count { it.profileId == profileId }

    override fun observeLedgerCounts(): Flow<List<ProfileLedgerCountRow>> =
        ledger.map { map ->
            map.values
                .groupingBy { it.profileId }
                .eachCount()
                .map { (id, count) -> ProfileLedgerCountRow(profileId = id, entryCount = count) }
        }

    override suspend fun upsertLedgerEntry(entry: SyncStateLedgerEntity) {
        ledger.update { it + ((entry.profileId to entry.relativePath) to entry) }
    }

    override suspend fun upsertLedgerEntries(entries: List<SyncStateLedgerEntity>) {
        if (entries.isEmpty()) return
        ledger.update { current ->
            val next = current.toMutableMap()
            entries.forEach { entry ->
                next[entry.profileId to entry.relativePath] = entry
            }
            next
        }
    }

    override suspend fun deleteLedgerEntry(profileId: String, relativePath: String) {
        ledger.update { it - (profileId to relativePath) }
    }

    override suspend fun deleteLedgerPathsInternal(profileId: String, relativePaths: List<String>) {
        if (relativePaths.isEmpty()) return
        val pathSet = relativePaths.toSet()
        ledger.update { current ->
            current.filterKeys { (pid, rel) -> !(pid == profileId && rel in pathSet) }
        }
    }

    override suspend fun clearLedgerForProfile(profileId: String) {
        ledger.update { current ->
            current.filterKeys { it.first != profileId }
        }
    }
}
