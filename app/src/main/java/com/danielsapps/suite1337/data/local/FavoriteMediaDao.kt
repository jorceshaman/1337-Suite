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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * Normalized Room table for favorited media URIs, preventing `gallery_filter_preferences`
 * DataStore bloat when users favorite thousands of photos/videos.
 */
@Entity(
    tableName = "favorite_media",
    indices = [Index(value = ["addedAtMs"])]
)
data class FavoriteMediaEntity(
    @PrimaryKey val uri: String,
    val addedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface FavoriteMediaDao {
    @Query("SELECT uri FROM favorite_media ORDER BY addedAtMs DESC")
    fun observeAllUris(): Flow<List<String>>

    @Query("SELECT uri FROM favorite_media ORDER BY addedAtMs DESC")
    suspend fun getAllUris(): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM favorite_media WHERE uri = :uri)")
    suspend fun isFavorite(uri: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<FavoriteMediaEntity>)

    @Query("DELETE FROM favorite_media WHERE uri = :uri")
    suspend fun deleteByUri(uri: String)

    @Query("DELETE FROM favorite_media WHERE uri IN (:uris)")
    suspend fun deleteByUrisInternal(uris: List<String>)

    @Query("DELETE FROM favorite_media")
    suspend fun clearAll()

    @Transaction
    suspend fun insertAllChunked(items: List<FavoriteMediaEntity>) {
        RoomBatchChunker.forEachChunk(items) { chunk ->
            insertAll(chunk)
        }
    }

    @Transaction
    suspend fun deleteByUrisChunked(uris: Collection<String>) {
        RoomBatchChunker.forEachChunk(uris) { chunk ->
            deleteByUrisInternal(chunk)
        }
    }

    @Query("SELECT * FROM favorite_media WHERE uri = :uri LIMIT 1")
    suspend fun getByUri(uri: String): FavoriteMediaEntity?

    @Transaction
    suspend fun migrateUri(oldUri: String, newUri: String) {
        if (oldUri == newUri || oldUri.isBlank() || newUri.isBlank()) return
        val existing = getByUri(oldUri) ?: return
        insertAll(listOf(FavoriteMediaEntity(uri = newUri, addedAtMs = existing.addedAtMs)))
        deleteByUri(oldUri)
    }

    @Transaction
    suspend fun replaceAllChunked(items: List<FavoriteMediaEntity>) {
        clearAll()
        insertAllChunked(items)
    }
}

class InMemoryFavoriteMediaDao : FavoriteMediaDao {
    private val map = MutableStateFlow<Map<String, FavoriteMediaEntity>>(emptyMap())

    override fun observeAllUris(): Flow<List<String>> =
        map.map { entries ->
            entries.values.sortedByDescending { it.addedAtMs }.map { it.uri }
        }

    override suspend fun getAllUris(): List<String> =
        map.value.values.sortedByDescending { it.addedAtMs }.map { it.uri }

    override suspend fun isFavorite(uri: String): Boolean = map.value.containsKey(uri)

    override suspend fun getByUri(uri: String): FavoriteMediaEntity? =
        map.value[uri]

    override suspend fun insertAll(items: List<FavoriteMediaEntity>) {
        if (items.isEmpty()) return
        map.update { current ->
            val next = current.toMutableMap()
            items.forEach { next[it.uri] = it }
            next
        }
    }

    override suspend fun deleteByUri(uri: String) {
        map.update { it - uri }
    }

    override suspend fun deleteByUrisInternal(uris: List<String>) {
        if (uris.isEmpty()) return
        map.update { it - uris.toSet() }
    }

    override suspend fun clearAll() {
        map.value = emptyMap()
    }
}
