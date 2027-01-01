package com.danielsapps.suite1337.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * L2-normalized FP16 CLIP vision embedding stored per photo URI so visually similar lookup,
 * perceptual near-duplicate clustering, and natural-language semantic search stay 100% offline.
 */
@Entity(
    tableName = "media_clip_embeddings",
    indices = [
        Index(value = ["modelId"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class MediaClipEmbeddingEntity(
    @PrimaryKey val uri: String,
    val modelId: String,
    val embeddingDim: Int,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB)
    val embeddingFp16: ByteArray,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaClipEmbeddingEntity) return false
        return uri == other.uri &&
            modelId == other.modelId &&
            embeddingDim == other.embeddingDim &&
            updatedAtMs == other.updatedAtMs &&
            embeddingFp16.contentEquals(other.embeddingFp16)
    }

    override fun hashCode(): Int {
        var result = uri.hashCode()
        result = 31 * result + modelId.hashCode()
        result = 31 * result + embeddingDim
        result = 31 * result + embeddingFp16.contentHashCode()
        result = 31 * result + updatedAtMs.hashCode()
        return result
    }
}

@Dao
interface MediaClipEmbeddingDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MediaClipEmbeddingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<MediaClipEmbeddingEntity>)

    @Query("SELECT * FROM media_clip_embeddings WHERE uri = :uri LIMIT 1")
    suspend fun getByUri(uri: String): MediaClipEmbeddingEntity?

    @Query("SELECT * FROM media_clip_embeddings")
    suspend fun getAll(): List<MediaClipEmbeddingEntity>

    @Query("SELECT * FROM media_clip_embeddings WHERE modelId = :modelId")
    suspend fun getAllForModel(modelId: String): List<MediaClipEmbeddingEntity>

    @Query("SELECT * FROM media_clip_embeddings WHERE uri IN (:uris)")
    suspend fun getByUrisInternal(uris: List<String>): List<MediaClipEmbeddingEntity>

    @Transaction
    suspend fun getByUrisChunked(uris: Collection<String>): List<MediaClipEmbeddingEntity> =
        RoomBatchChunker.flatMapChunks(uris) { chunk -> getByUrisInternal(chunk) }

    @Query("SELECT COUNT(*) FROM media_clip_embeddings")
    fun countAll(): Flow<Int>

    @Query("DELETE FROM media_clip_embeddings WHERE uri = :uri")
    suspend fun deleteByUri(uri: String)

    @Transaction
    suspend fun migrateUri(oldUri: String, newUri: String) {
        if (oldUri == newUri || oldUri.isBlank() || newUri.isBlank()) return
        val existing = getByUri(oldUri) ?: return
        upsert(existing.copy(uri = newUri))
        deleteByUri(oldUri)
    }
}
