package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

@Entity(
    tableName = "included_network_gallery_folders",
    indices = [
        Index(value = ["rootUri"], unique = true),
        Index(value = ["serverId"])
    ]
)
data class IncludedNetworkGalleryFolderEntity(
    @androidx.room.PrimaryKey
    val folderId: String,
    val rootUri: String,
    val mountId: String,
    val remotePath: String,
    val serverId: String,
    val protocolLabel: String,
    val serverDisplayName: String,
    val customDisplayName: String,
    val includeSubfolders: Boolean,
    val tieToHiddenToggle: Boolean,
    val addedAtMs: Long,
    val lastSyncedAtMs: Long,
    val cachedItemCount: Int,
    val cachedSubfolderCount: Int,
    val cachedCoverRelativePath: String,
    val cachedCoverIsVideo: Boolean,
    val cachedCoverSizeBytes: Long,
    val cachedCoverModifiedMs: Long,
    val cachedAlbumsJson: String
)

@Dao
interface IncludedNetworkGalleryFolderDao {
    @Query("SELECT * FROM included_network_gallery_folders ORDER BY customDisplayName COLLATE NOCASE ASC, addedAtMs ASC")
    fun observeAll(): Flow<List<IncludedNetworkGalleryFolderEntity>>

    @Query("SELECT * FROM included_network_gallery_folders ORDER BY customDisplayName COLLATE NOCASE ASC, addedAtMs ASC")
    suspend fun getAll(): List<IncludedNetworkGalleryFolderEntity>

    @Query("SELECT * FROM included_network_gallery_folders WHERE folderId = :folderId LIMIT 1")
    suspend fun getById(folderId: String): IncludedNetworkGalleryFolderEntity?

    @Query("SELECT * FROM included_network_gallery_folders WHERE rootUri = :rootUri LIMIT 1")
    suspend fun getByRootUri(rootUri: String): IncludedNetworkGalleryFolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: IncludedNetworkGalleryFolderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<IncludedNetworkGalleryFolderEntity>)

    @Query("DELETE FROM included_network_gallery_folders WHERE folderId = :folderId")
    suspend fun deleteById(folderId: String)

    @Query("DELETE FROM included_network_gallery_folders WHERE rootUri = :rootUri")
    suspend fun deleteByRootUri(rootUri: String)

    @Query("DELETE FROM included_network_gallery_folders")
    suspend fun deleteAll()

    @Transaction
    suspend fun restoreFromBackup(
        entities: List<IncludedNetworkGalleryFolderEntity>,
        merge: Boolean
    ) {
        if (!merge) {
            deleteAll()
        }
        if (entities.isEmpty()) return
        // Stay comfortably under SQLite's 900 bind-parameter limit (19 columns * 40 rows = 760 params).
        entities.chunked(40).forEach { chunk ->
            upsertAll(chunk)
        }
    }
}

class InMemoryIncludedNetworkGalleryFolderDao : IncludedNetworkGalleryFolderDao {
    private val state = MutableStateFlow<Map<String, IncludedNetworkGalleryFolderEntity>>(emptyMap())

    private fun sorted(map: Map<String, IncludedNetworkGalleryFolderEntity>): List<IncludedNetworkGalleryFolderEntity> =
        map.values.sortedWith(
            compareBy<IncludedNetworkGalleryFolderEntity> { it.customDisplayName.lowercase() }
                .thenBy { it.addedAtMs }
        )

    override fun observeAll(): Flow<List<IncludedNetworkGalleryFolderEntity>> =
        state.map(::sorted)

    override suspend fun getAll(): List<IncludedNetworkGalleryFolderEntity> =
        sorted(state.value)

    override suspend fun getById(folderId: String): IncludedNetworkGalleryFolderEntity? =
        state.value[folderId]

    override suspend fun getByRootUri(rootUri: String): IncludedNetworkGalleryFolderEntity? =
        state.value.values.firstOrNull { it.rootUri == rootUri }

    override suspend fun upsert(entity: IncludedNetworkGalleryFolderEntity) {
        state.update { current ->
            val next = LinkedHashMap<String, IncludedNetworkGalleryFolderEntity>(current.size + 1)
            for ((k, v) in current) {
                if (v.rootUri != entity.rootUri || k == entity.folderId) {
                    next[k] = v
                }
            }
            next[entity.folderId] = entity
            next
        }
    }

    override suspend fun upsertAll(entities: List<IncludedNetworkGalleryFolderEntity>) {
        entities.forEach { upsert(it) }
    }

    override suspend fun deleteById(folderId: String) {
        state.update { current -> current - folderId }
    }

    override suspend fun deleteByRootUri(rootUri: String) {
        state.update { current ->
            current.filterValues { it.rootUri != rootUri }
        }
    }

    override suspend fun deleteAll() {
        state.value = emptyMap()
    }
}
