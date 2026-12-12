package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Offline AI or user-curated semantic tag attached to a media item URI.
 * Shared across on-device ONNX auto-tagging, MediaInfoSheet, and SearchScreen.
 */
@Entity(
    tableName = "media_tags",
    primaryKeys = ["uri", "tag"],
    indices = [
        Index(value = ["tag"]),
        Index(value = ["source", "uri"]),
        Index(value = ["createdAtMs"])
    ]
)
data class MediaTagEntity(
    val uri: String,
    val tag: String,
    val confidence: Float = 1.0f,
    val source: String = SOURCE_USER,
    val createdAtMs: Long = System.currentTimeMillis(),
    val modelId: String? = null
) {
    companion object {
        const val SOURCE_AI = "AI"
        const val SOURCE_USER = "USER"
    }
}

data class TagCountRow(
    val tag: String,
    val itemCount: Int
)

@Dao
interface MediaTagDao {
    @Query("SELECT * FROM media_tags WHERE uri = :uri ORDER BY confidence DESC, tag ASC")
    fun observeTagsForUri(uri: String): Flow<List<MediaTagEntity>>

    @Query("SELECT * FROM media_tags WHERE uri = :uri ORDER BY confidence DESC, tag ASC")
    suspend fun getTagsForUri(uri: String): List<MediaTagEntity>

    @Query("SELECT * FROM media_tags ORDER BY createdAtMs DESC")
    fun observeAllTags(): Flow<List<MediaTagEntity>>

    @Query("SELECT * FROM media_tags")
    suspend fun getAllTags(): List<MediaTagEntity>

    @Query(
        "SELECT tag, COUNT(DISTINCT uri) AS itemCount FROM media_tags " +
            "GROUP BY tag ORDER BY itemCount DESC, tag ASC LIMIT :limit"
    )
    fun observeTopTags(limit: Int = 30): Flow<List<TagCountRow>>

    @Query("SELECT DISTINCT uri FROM media_tags WHERE LOWER(tag) LIKE '%' || LOWER(:query) || '%' LIMIT :limit")
    suspend fun searchUrisByTag(query: String, limit: Int = 5_000): List<String>

    @Query("SELECT DISTINCT uri FROM media_tags WHERE source = 'AI'")
    suspend fun getDistinctAiTaggedUris(): List<String>

    @Query("SELECT DISTINCT uri FROM media_tags WHERE source = 'AI' AND uri IN (:uris)")
    suspend fun getAiTaggedUrisInSubsetInternal(uris: List<String>): List<String>

    @Transaction
    suspend fun getAiTaggedUrisInSubset(uris: Collection<String>): List<String> =
        RoomBatchChunker.flatMapChunks(uris) { chunk -> getAiTaggedUrisInSubsetInternal(chunk) }

    @Query("SELECT * FROM media_tags WHERE uri IN (:uris) ORDER BY confidence DESC, tag ASC")
    suspend fun getTagsForUrisInternal(uris: List<String>): List<MediaTagEntity>

    @Transaction
    suspend fun getTagsForUrisChunked(uris: Collection<String>): List<MediaTagEntity> =
        RoomBatchChunker.flatMapChunks(uris) { chunk -> getTagsForUrisInternal(chunk) }

    @Query("SELECT COUNT(DISTINCT uri) FROM media_tags WHERE source = 'AI'")
    fun observeAiTaggedItemCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTag(tag: MediaTagEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTags(tags: List<MediaTagEntity>)

    @Transaction
    suspend fun upsertTagsChunked(tags: List<MediaTagEntity>) {
        RoomBatchChunker.forEachChunk(tags) { chunk -> upsertTags(chunk) }
    }

    @Query("DELETE FROM media_tags WHERE uri = :uri AND source = 'AI'")
    suspend fun deleteAiTagsForUri(uri: String)

    @Query("DELETE FROM media_tags WHERE source = 'AI' AND uri IN (:uris)")
    suspend fun deleteAiTagsForUrisInternal(uris: List<String>)

    @Transaction
    suspend fun replaceAiTagsForUri(uri: String, tags: List<MediaTagEntity>) {
        deleteAiTagsForUri(uri)
        if (tags.isNotEmpty()) {
            upsertTags(tags)
        }
    }

    @Transaction
    suspend fun replaceAiTagsForBatch(processedUris: Collection<String>, tags: List<MediaTagEntity>) {
        if (processedUris.isNotEmpty()) {
            RoomBatchChunker.forEachChunk(processedUris) { chunk ->
                deleteAiTagsForUrisInternal(chunk)
            }
        }
        if (tags.isNotEmpty()) {
            upsertTagsChunked(tags)
        }
    }

    @Query("DELETE FROM media_tags WHERE uri = :uri AND tag = :tag")
    suspend fun deleteTag(uri: String, tag: String)

    @Query("DELETE FROM media_tags WHERE uri = :uri")
    suspend fun deleteTagsForUri(uri: String)

    @Transaction
    suspend fun migrateUri(oldUri: String, newUri: String) {
        if (oldUri == newUri || oldUri.isBlank() || newUri.isBlank()) return
        val existing = getTagsForUri(oldUri)
        if (existing.isEmpty()) return
        upsertTags(existing.map { it.copy(uri = newUri) })
        deleteTagsForUri(oldUri)
    }
}
