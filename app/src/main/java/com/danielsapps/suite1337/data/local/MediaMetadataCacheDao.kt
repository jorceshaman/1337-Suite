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
import java.io.File

/**
 * Offline cache of EXIF camera make/model, capture timestamp, GPS coordinates,
 * and resolved Geocoder city/region labels so SearchScreen and PlacesScreen stay instant
 * without re-parsing EXIF headers on every keystroke.
 */
@Entity(
    tableName = "media_metadata_cache",
    indices = [
        Index(value = ["dateTakenMs"]),
        Index(value = ["placeLabel"]),
        Index(value = ["lastModifiedSec"]),
        Index(value = ["latitude", "longitude"])
    ]
)
data class MediaMetadataCacheEntity(
    @PrimaryKey val uri: String,
    val dateTakenMs: Long? = null,
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val placeLabel: String? = null,
    val codecSummary: String? = null,
    val aiCaption: String? = null,
    val aiOcrText: String? = null,
    val lastModifiedSec: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun resolvedAiCaption(): String? = aiCaption?.let { ExternalPayloadSpillStore.readPayload(it).ifBlank { null } }
    fun resolvedAiOcrText(): String? = aiOcrText?.let { ExternalPayloadSpillStore.readPayload(it).ifBlank { null } }
}

data class UriModifiedTuple(
    val uri: String,
    val lastModifiedSec: Long,
    val placeLabel: String?
)

data class GeotaggedMediaTuple(
    val uri: String,
    val latitude: Double,
    val longitude: Double,
    val placeLabel: String?
)

@Dao
interface MediaMetadataCacheDao {
    @Query("SELECT * FROM media_metadata_cache")
    fun observeAll(): Flow<List<MediaMetadataCacheEntity>>

    @Query("SELECT * FROM media_metadata_cache")
    suspend fun getAll(): List<MediaMetadataCacheEntity>

    @Query("SELECT * FROM media_metadata_cache WHERE uri = :uri LIMIT 1")
    fun observeByUri(uri: String): Flow<MediaMetadataCacheEntity?>

    @Query("SELECT * FROM media_metadata_cache WHERE uri = :uri LIMIT 1")
    suspend fun getByUri(uri: String): MediaMetadataCacheEntity?

    @Query("SELECT * FROM media_metadata_cache WHERE uri IN (:uris)")
    suspend fun getByUrisInternal(uris: List<String>): List<MediaMetadataCacheEntity>

    @Transaction
    suspend fun getByUrisChunked(uris: Collection<String>): List<MediaMetadataCacheEntity> =
        RoomBatchChunker.flatMapChunks(uris) { chunk -> getByUrisInternal(chunk) }

    @Query("SELECT uri, lastModifiedSec, placeLabel FROM media_metadata_cache WHERE uri IN (:uris)")
    suspend fun getModifiedTuplesForUrisInternal(uris: List<String>): List<UriModifiedTuple>

    @Transaction
    suspend fun getModifiedTuplesForUris(uris: Collection<String>): List<UriModifiedTuple> =
        RoomBatchChunker.flatMapChunks(uris) { chunk -> getModifiedTuplesForUrisInternal(chunk) }

    @Query(
        "SELECT uri, latitude, longitude, placeLabel FROM media_metadata_cache " +
            "WHERE latitude IS NOT NULL AND longitude IS NOT NULL"
    )
    suspend fun getGeotaggedTuples(): List<GeotaggedMediaTuple>

    @Query("SELECT * FROM media_metadata_cache WHERE latitude IS NOT NULL AND longitude IS NOT NULL")
    suspend fun getGeotagged(): List<MediaMetadataCacheEntity>

    @Query(
        "SELECT uri FROM media_metadata_cache " +
            "WHERE LOWER(COALESCE(cameraMake, '') || ' ' || COALESCE(cameraModel, '') || ' ' || " +
            "COALESCE(placeLabel, '') || ' ' || COALESCE(aiCaption, '') || ' ' || COALESCE(aiOcrText, '')) " +
            "LIKE '%' || LOWER(:query) || '%' LIMIT :limit"
    )
    suspend fun searchUrisByText(query: String, limit: Int = 5_000): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MediaMetadataCacheEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<MediaMetadataCacheEntity>)

    @Transaction
    suspend fun upsertAllChunked(entities: List<MediaMetadataCacheEntity>) {
        RoomBatchChunker.forEachChunk(entities) { chunk -> upsertAll(chunk) }
    }

    @Query("UPDATE media_metadata_cache SET placeLabel = :placeLabel, updatedAtMs = :updatedAtMs WHERE uri IN (:uris) AND (placeLabel IS NULL OR placeLabel = '')")
    suspend fun updatePlaceLabelInternal(uris: List<String>, placeLabel: String, updatedAtMs: Long)

    @Transaction
    suspend fun updatePlaceLabelChunked(
        uris: Collection<String>,
        placeLabel: String,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        RoomBatchChunker.forEachChunk(uris) { chunk ->
            updatePlaceLabelInternal(chunk, placeLabel, updatedAtMs)
        }
    }

    @Query("DELETE FROM media_metadata_cache WHERE uri = :uri")
    suspend fun deleteByUri(uri: String)

    @Transaction
    suspend fun migrateUri(oldUri: String, newUri: String) {
        if (oldUri == newUri || oldUri.isBlank() || newUri.isBlank()) return
        val existing = getByUri(oldUri) ?: return
        upsert(existing.copy(uri = newUri))
        deleteByUri(oldUri)
    }

    suspend fun mergeAiEnrichment(
        uri: String,
        aiCaption: String?,
        aiOcrText: String?,
        updatedAtMs: Long = System.currentTimeMillis(),
        spillDir: File? = null
    ) {
        val cleanCaption = aiCaption?.trim()?.takeIf { it.isNotEmpty() }
        val cleanOcr = aiOcrText?.trim()?.takeIf { it.isNotEmpty() }
        val uriHash = ExternalPayloadSpillStore.sha256Hex(uri)
        val preWrittenCaption = if (cleanCaption != null && spillDir != null) {
            ExternalPayloadSpillStore.writeOrInline(spillDir, "cap_$uriHash", cleanCaption)
        } else {
            cleanCaption
        }
        val preWrittenOcr = if (cleanOcr != null && spillDir != null) {
            ExternalPayloadSpillStore.writeOrInline(spillDir, "ocr_$uriHash", cleanOcr)
        } else {
            cleanOcr
        }
        val stalePaths = commitMergedAiEnrichmentTransaction(
            uri = uri,
            newCaption = preWrittenCaption,
            newOcr = preWrittenOcr,
            updatedAtMs = updatedAtMs
        )
        stalePaths.forEach { ExternalPayloadSpillStore.deleteIfSpilled(it) }
    }

    @Transaction
    suspend fun commitMergedAiEnrichmentTransaction(
        uri: String,
        newCaption: String?,
        newOcr: String?,
        updatedAtMs: Long
    ): List<String> {
        val existing = getByUri(uri)
        val stale = mutableListOf<String>()
        val oldCap = existing?.aiCaption
        val oldOcr = existing?.aiOcrText
        if (newCaption != null && oldCap != null && oldCap != newCaption) {
            stale += oldCap
        }
        if (newOcr != null && oldOcr != null && oldOcr != newOcr) {
            stale += oldOcr
        }
        val merged = (existing ?: MediaMetadataCacheEntity(uri = uri)).copy(
            aiCaption = newCaption ?: oldCap,
            aiOcrText = newOcr ?: oldOcr,
            updatedAtMs = updatedAtMs
        )
        upsert(merged)
        return stale
    }
}
