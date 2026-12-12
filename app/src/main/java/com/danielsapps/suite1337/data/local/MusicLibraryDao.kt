package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

/**
 * Indexed music catalog row supporting 50,000+ local & remote tracks with composite indices,
 * non-destructive visibility filtering, ReplayGain metadata, and play/skip/rating ledger fields.
 */
@Entity(
    tableName = "music_tracks",
    indices = [
        Index(value = ["sourceType", "folderBucketId", "isHiddenNomedia"]),
        Index(value = ["artist", "album", "discNumber", "trackNumber"]),
        Index(value = ["albumArtist", "album", "discNumber", "trackNumber"]),
        Index(value = ["genre", "artist", "album"]),
        Index(value = ["year", "artist", "album"]),
        Index(value = ["playCount", "lastPlayedAtMs"]),
        Index(value = ["lastPlayedAtMs"]),
        Index(value = ["dateAddedMs"]),
        Index(value = ["isFavorite", "userRating"]),
        Index(value = ["format", "bitrateKbps"])
    ]
)
data class MusicTrackEntity(
    @PrimaryKey val trackUri: String,
    val mediaStoreId: Long? = null,
    val title: String,
    val artist: String,
    val albumArtist: String,
    val album: String,
    val albumId: Long? = null,
    val albumArtUri: String? = null,
    val trackNumber: Int = 0,
    val discNumber: Int = 0,
    val year: Int = 0,
    val genre: String = "",
    val durationMs: Long = 0L,
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val format: String = "",
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val folderBucketId: String = "",
    val folderBucketName: String = "",
    val relativePath: String = "",
    val isHiddenNomedia: Boolean = false,
    val userRating: Int = 0,
    val isFavorite: Boolean = false,
    val playCount: Int = 0,
    val skipCount: Int = 0,
    val lastPlayedAtMs: Long = 0L,
    val dateAddedMs: Long = 0L,
    val dateModifiedMs: Long = 0L,
    val replayGainTrackDb: Float? = null,
    val replayGainAlbumDb: Float? = null,
    val sourceType: String = SOURCE_LOCAL
) {
    companion object {
        const val SOURCE_LOCAL = "LOCAL"
    }
}

/**
 * User-created live rule-based Smart Playlist definition stored as JSON.
 */
@Entity(
    tableName = "smart_playlists",
    indices = [
        Index(value = ["updatedAtMs"])
    ]
)
data class SmartPlaylistEntity(
    @PrimaryKey val playlistId: String,
    val name: String,
    val specJson: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Lightweight projection preserving user play ledger & probed audio metadata during catalog rescans.
 */
data class MusicTrackLedgerSnapshot(
    val trackUri: String,
    val userRating: Int,
    val isFavorite: Boolean,
    val playCount: Int,
    val skipCount: Int,
    val lastPlayedAtMs: Long,
    val replayGainTrackDb: Float?,
    val replayGainAlbumDb: Float?,
    val sampleRateHz: Int,
    val bitrateKbps: Int,
    val dateModifiedMs: Long
)

@Dao
interface MusicLibraryDao {

    @Query(
        "SELECT * FROM music_tracks " +
            "WHERE (:includeHiddenNomedia = 1 OR isHiddenNomedia = 0) " +
            "ORDER BY artist COLLATE NOCASE ASC, album COLLATE NOCASE ASC, " +
            "discNumber ASC, trackNumber ASC, title COLLATE NOCASE ASC"
    )
    fun observeAllTracks(includeHiddenNomedia: Boolean): Flow<List<MusicTrackEntity>>

    @Query("SELECT trackUri FROM music_tracks WHERE sourceType = :sourceType")
    suspend fun getAllTrackUrisBySource(sourceType: String): List<String>

    @Query("SELECT COUNT(*) FROM music_tracks")
    suspend fun countAllTracks(): Int

    @Query("SELECT COUNT(*) FROM music_tracks WHERE sourceType = :sourceType")
    suspend fun countTracksBySource(sourceType: String): Int

    @Query("SELECT COUNT(DISTINCT albumArtist) FROM music_tracks WHERE sourceType = :sourceType")
    suspend fun countDistinctArtistsBySource(sourceType: String): Int

    @Query("SELECT COUNT(DISTINCT (albumArtist || '|' || album)) FROM music_tracks WHERE sourceType = :sourceType")
    suspend fun countDistinctAlbumsBySource(sourceType: String): Int

    @Query("DELETE FROM music_tracks WHERE sourceType = :sourceType")
    suspend fun deleteBySourceType(sourceType: String)

    @Query("SELECT * FROM music_tracks WHERE sourceType = :sourceType")
    suspend fun getAllTracksBySource(sourceType: String): List<MusicTrackEntity>

    @Query("SELECT * FROM music_tracks WHERE trackUri IN (:uris)")
    suspend fun getTracksByUrisInternal(uris: List<String>): List<MusicTrackEntity>

    suspend fun getTracksByUrisChunked(uris: Collection<String>): List<MusicTrackEntity> {
        if (uris.isEmpty()) return emptyList()
        return RoomBatchChunker.flatMapChunks(uris) { chunk ->
            getTracksByUrisInternal(chunk)
        }
    }

    /**
     * Syncs Navidrome / OpenSubsonic catalog rows while preserving server `starred`, `userRating`,
     * `playCount`, and `replayGain` plus any local pending offline mutation overrides.
     */
    @Transaction
    suspend fun syncRemoteNavidromeCatalog(
        sourceType: String,
        upserted: List<MusicTrackEntity>,
        validTrackUris: Set<String>?,
        pendingFavoriteOverrides: Map<String, Boolean> = emptyMap(),
        pendingRatingOverrides: Map<String, Int> = emptyMap()
    ) {
        if (upserted.isNotEmpty()) {
            val existingByUri = getLedgerSnapshotsChunked(upserted.map { it.trackUri })
            val merged = upserted.map { incoming ->
                val prev = existingByUri[incoming.trackUri]
                val favorite = pendingFavoriteOverrides[incoming.trackUri] ?: incoming.isFavorite
                val rating = pendingRatingOverrides[incoming.trackUri] ?: incoming.userRating
                if (prev == null) {
                    incoming.copy(isFavorite = favorite, userRating = rating)
                } else {
                    incoming.copy(
                        isFavorite = favorite,
                        userRating = rating,
                        playCount = maxOf(incoming.playCount, prev.playCount),
                        skipCount = prev.skipCount,
                        lastPlayedAtMs = maxOf(incoming.lastPlayedAtMs, prev.lastPlayedAtMs),
                        replayGainTrackDb = incoming.replayGainTrackDb ?: prev.replayGainTrackDb,
                        replayGainAlbumDb = incoming.replayGainAlbumDb ?: prev.replayGainAlbumDb,
                        sampleRateHz = if (incoming.sampleRateHz > 0) incoming.sampleRateHz else prev.sampleRateHz,
                        bitrateKbps = if (incoming.bitrateKbps > 0) incoming.bitrateKbps else prev.bitrateKbps
                    )
                }
            }
            upsertTracksChunked(merged)
        }

        if (validTrackUris != null) {
            val existingUris = getAllTrackUrisBySource(sourceType)
            val stale = existingUris.filter { it !in validTrackUris }
            if (stale.isNotEmpty()) {
                deleteByUrisChunked(stale)
            }
        }
    }

    @Query(
        "SELECT trackUri, userRating, isFavorite, playCount, skipCount, lastPlayedAtMs, " +
            "replayGainTrackDb, replayGainAlbumDb, sampleRateHz, bitrateKbps, dateModifiedMs " +
            "FROM music_tracks WHERE trackUri IN (:uris)"
    )
    suspend fun getLedgerSnapshotsByUrisInternal(uris: List<String>): List<MusicTrackLedgerSnapshot>

    suspend fun getLedgerSnapshotsChunked(
        uris: Collection<String>
    ): Map<String, MusicTrackLedgerSnapshot> {
        if (uris.isEmpty()) return emptyMap()
        val rows = RoomBatchChunker.flatMapChunks(uris) { chunk ->
            getLedgerSnapshotsByUrisInternal(chunk)
        }
        return rows.associateBy { it.trackUri }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTracksInternal(tracks: List<MusicTrackEntity>)

    suspend fun upsertTracksChunked(tracks: List<MusicTrackEntity>) {
        RoomBatchChunker.forEachChunk(tracks) { chunk ->
            upsertTracksInternal(chunk)
        }
    }

    @Query("DELETE FROM music_tracks WHERE trackUri IN (:uris)")
    suspend fun deleteByUrisInternal(uris: List<String>)

    suspend fun deleteByUrisChunked(uris: Collection<String>) {
        RoomBatchChunker.forEachChunk(uris) { chunk ->
            deleteByUrisInternal(chunk)
        }
    }

    @Transaction
    suspend fun syncScannedCatalogPreservingLedger(
        sourceType: String,
        scanned: List<MusicTrackEntity>,
        pruneMissingForSource: Boolean = true
    ) {
        val existingByUri = if (scanned.isEmpty()) {
            emptyMap()
        } else {
            getLedgerSnapshotsChunked(scanned.map { it.trackUri })
        }

        val merged = scanned.map { incoming ->
            val prev = existingByUri[incoming.trackUri]
            if (prev == null) {
                incoming
            } else {
                val unchangedFile = prev.dateModifiedMs > 0L && prev.dateModifiedMs == incoming.dateModifiedMs
                incoming.copy(
                    userRating = prev.userRating,
                    isFavorite = prev.isFavorite || incoming.isFavorite,
                    playCount = prev.playCount,
                    skipCount = prev.skipCount,
                    lastPlayedAtMs = prev.lastPlayedAtMs,
                    replayGainTrackDb = if (unchangedFile) prev.replayGainTrackDb ?: incoming.replayGainTrackDb else incoming.replayGainTrackDb,
                    replayGainAlbumDb = if (unchangedFile) prev.replayGainAlbumDb ?: incoming.replayGainAlbumDb else incoming.replayGainAlbumDb,
                    sampleRateHz = if (unchangedFile && prev.sampleRateHz > 0) prev.sampleRateHz else incoming.sampleRateHz,
                    bitrateKbps = if (incoming.bitrateKbps > 0) incoming.bitrateKbps else if (unchangedFile) prev.bitrateKbps else 0
                )
            }
        }

        if (merged.isNotEmpty()) {
            upsertTracksChunked(merged)
        }

        if (pruneMissingForSource) {
            val existingUris = getAllTrackUrisBySource(sourceType)
            if (existingUris.isNotEmpty()) {
                val scannedSet = scanned.mapTo(HashSet(scanned.size * 2)) { it.trackUri }
                val stale = existingUris.filter { it !in scannedSet }
                if (stale.isNotEmpty()) {
                    deleteByUrisChunked(stale)
                }
            }
        }
    }

    @Query(
        "UPDATE music_tracks SET playCount = playCount + 1, lastPlayedAtMs = :playedAtMs " +
            "WHERE trackUri = :trackUri"
    )
    suspend fun incrementPlayCount(trackUri: String, playedAtMs: Long)

    @Query("UPDATE music_tracks SET skipCount = skipCount + 1 WHERE trackUri = :trackUri")
    suspend fun incrementSkipCount(trackUri: String)

    @Query("UPDATE music_tracks SET userRating = :rating WHERE trackUri = :trackUri")
    suspend fun setUserRating(trackUri: String, rating: Int)

    @Query("UPDATE music_tracks SET userRating = :rating WHERE trackUri IN (:uris)")
    suspend fun setUserRatingForUrisInternal(uris: List<String>, rating: Int)

    suspend fun setUserRatingForUrisChunked(uris: Collection<String>, rating: Int) {
        val clamped = rating.coerceIn(0, 5)
        RoomBatchChunker.forEachChunk(uris) { chunk ->
            setUserRatingForUrisInternal(chunk, clamped)
        }
    }

    @Query("UPDATE music_tracks SET isFavorite = :isFavorite WHERE trackUri = :trackUri")
    suspend fun setFavorite(trackUri: String, isFavorite: Boolean)

    @Query("UPDATE music_tracks SET isFavorite = :isFavorite WHERE trackUri IN (:uris)")
    suspend fun setFavoriteForUrisInternal(uris: List<String>, isFavorite: Boolean)

    suspend fun setFavoriteForUrisChunked(uris: Collection<String>, isFavorite: Boolean) {
        RoomBatchChunker.forEachChunk(uris) { chunk ->
            setFavoriteForUrisInternal(chunk, isFavorite)
        }
    }

    @Query(
        "UPDATE music_tracks SET " +
            "bitrateKbps = CASE WHEN :bitrateKbps > 0 THEN :bitrateKbps ELSE bitrateKbps END, " +
            "sampleRateHz = CASE WHEN :sampleRateHz > 0 THEN :sampleRateHz ELSE sampleRateHz END, " +
            "replayGainTrackDb = COALESCE(:replayGainTrackDb, replayGainTrackDb), " +
            "replayGainAlbumDb = COALESCE(:replayGainAlbumDb, replayGainAlbumDb) " +
            "WHERE trackUri = :trackUri"
    )
    suspend fun updateAudioProbeFields(
        trackUri: String,
        bitrateKbps: Int,
        sampleRateHz: Int,
        replayGainTrackDb: Float?,
        replayGainAlbumDb: Float?
    )

    @Query(
        "SELECT * FROM music_tracks " +
            "WHERE sourceType = :sourceType AND isHiddenNomedia = 0 " +
            "AND (sampleRateHz = 0 OR replayGainTrackDb IS NULL) " +
            "LIMIT :limit"
    )
    suspend fun getTracksNeedingHeaderProbe(
        sourceType: String = MusicTrackEntity.SOURCE_LOCAL,
        limit: Int = 250
    ): List<MusicTrackEntity>

    @RawQuery(observedEntities = [MusicTrackEntity::class])
    fun observeTracksByRawQuery(query: SupportSQLiteQuery): Flow<List<MusicTrackEntity>>

    @RawQuery(observedEntities = [MusicTrackEntity::class])
    suspend fun queryTracksByRawQuery(query: SupportSQLiteQuery): List<MusicTrackEntity>

    // ---- Custom Smart Playlists ----

    @Query("SELECT * FROM smart_playlists ORDER BY updatedAtMs DESC")
    fun observeCustomSmartPlaylists(): Flow<List<SmartPlaylistEntity>>

    @Query("SELECT * FROM smart_playlists ORDER BY updatedAtMs DESC")
    suspend fun getCustomSmartPlaylists(): List<SmartPlaylistEntity>

    @Query("SELECT * FROM smart_playlists WHERE playlistId = :playlistId LIMIT 1")
    suspend fun getSmartPlaylistById(playlistId: String): SmartPlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSmartPlaylist(entity: SmartPlaylistEntity)

    @Query("DELETE FROM smart_playlists WHERE playlistId = :playlistId")
    suspend fun deleteSmartPlaylist(playlistId: String)

    @Query("SELECT * FROM music_tracks WHERE trackUri = :trackUri LIMIT 1")
    suspend fun getTrackByUri(trackUri: String): MusicTrackEntity?

    @Query(
        "UPDATE music_tracks SET " +
            "title = COALESCE(:title, title), " +
            "artist = COALESCE(:artist, artist), " +
            "albumArtist = COALESCE(:albumArtist, albumArtist), " +
            "album = COALESCE(:album, album), " +
            "genre = COALESCE(:genre, genre), " +
            "year = COALESCE(:year, year), " +
            "trackNumber = COALESCE(:trackNumber, trackNumber), " +
            "discNumber = COALESCE(:discNumber, discNumber), " +
            "userRating = COALESCE(:userRating, userRating), " +
            "albumArtUri = COALESCE(:albumArtUri, albumArtUri) " +
            "WHERE trackUri = :trackUri"
    )
    suspend fun updateTrackTags(
        trackUri: String,
        title: String? = null,
        artist: String? = null,
        albumArtist: String? = null,
        album: String? = null,
        genre: String? = null,
        year: Int? = null,
        trackNumber: Int? = null,
        discNumber: Int? = null,
        userRating: Int? = null,
        albumArtUri: String? = null
    )
}
