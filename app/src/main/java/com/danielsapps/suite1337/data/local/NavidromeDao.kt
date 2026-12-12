package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Durable offline queue for Navidrome / OpenSubsonic playback scrobbles, stars/unstars, and ratings.
 * All entity IDs are strictly `String` per the OpenSubsonic specification.
 */
@Entity(
    tableName = "navidrome_pending_actions",
    indices = [
        Index(value = ["serverId", "createdAtMs"]),
        Index(value = ["serverId", "targetType", "targetId"])
    ]
)
data class NavidromePendingActionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val serverId: String,
    val actionType: String,
    val targetType: String,
    val targetId: String,
    val rating: Int = 0,
    val eventTimestampMs: Long = 0L,
    val playedDurationMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val ACTION_SCROBBLE = "SCROBBLE"
        const val ACTION_STAR = "STAR"
        const val ACTION_UNSTAR = "UNSTAR"
        const val ACTION_SET_RATING = "SET_RATING"

        const val TARGET_SONG = "SONG"
        const val TARGET_ALBUM = "ALBUM"
        const val TARGET_ARTIST = "ARTIST"
    }
}

/**
 * Managed offline pinned audio cache entry stored inside `filesDir/navidrome_offline_cache/<serverId>/`.
 */
@Entity(
    tableName = "navidrome_pinned_tracks",
    primaryKeys = ["serverId", "songId"],
    indices = [
        Index(value = ["serverId", "lastAccessedAtMs"]),
        Index(value = ["trackUri"])
    ]
)
data class NavidromePinnedTrackEntity(
    val serverId: String,
    val songId: String,
    val trackUri: String,
    val title: String,
    val artist: String,
    val album: String,
    val localFilePath: String,
    val mimeType: String,
    val format: String,
    val sizeBytes: Long,
    val pinnedAtMs: Long = System.currentTimeMillis(),
    val lastAccessedAtMs: Long = System.currentTimeMillis()
)

/**
 * Per-album ID3 delta fingerprint so unchanged Navidrome albums skip redundant `getAlbum` calls.
 */
@Entity(
    tableName = "navidrome_album_sync_state",
    primaryKeys = ["serverId", "albumId"],
    indices = [
        Index(value = ["serverId", "updatedAtMs"])
    ]
)
data class NavidromeAlbumSyncStateEntity(
    val serverId: String,
    val albumId: String,
    val fingerprint: String,
    val songCount: Int,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Cached Navidrome / OpenSubsonic server playlist metadata (honoring read-only Smart Playlists).
 */
@Entity(
    tableName = "navidrome_playlists",
    primaryKeys = ["serverId", "remotePlaylistId"],
    indices = [
        Index(value = ["serverId", "name"])
    ]
)
data class NavidromePlaylistEntity(
    val serverId: String,
    val remotePlaylistId: String,
    val name: String,
    val comment: String = "",
    val owner: String = "",
    val isPublic: Boolean = false,
    val isReadOnlySmartPlaylist: Boolean = false,
    val songCount: Int = 0,
    val durationSec: Long = 0L,
    val coverArtId: String? = null,
    val songIdsSerialized: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Cached Internet Radio stations returned by `/rest/getInternetRadioStations`.
 */
@Entity(
    tableName = "navidrome_radio_stations",
    primaryKeys = ["serverId", "stationId"],
    indices = [
        Index(value = ["serverId", "name"])
    ]
)
data class NavidromeRadioStationEntity(
    val serverId: String,
    val stationId: String,
    val name: String,
    val streamUrl: String,
    val homePageUrl: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface NavidromeDao {

    // ---- Pending Offline Queue (Scrobbles, Stars, Ratings) ----

    @Query("SELECT COUNT(*) FROM navidrome_pending_actions WHERE serverId = :serverId")
    fun observePendingCount(serverId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM navidrome_pending_actions WHERE serverId = :serverId")
    suspend fun countPendingActions(serverId: String): Int

    @Query(
        "SELECT * FROM navidrome_pending_actions " +
            "WHERE serverId = :serverId ORDER BY createdAtMs ASC, id ASC"
    )
    suspend fun getPendingActionsOrdered(serverId: String): List<NavidromePendingActionEntity>

    @Query(
        "SELECT * FROM navidrome_pending_actions " +
            "WHERE serverId = :serverId AND actionType != 'SCROBBLE' " +
            "ORDER BY createdAtMs ASC, id ASC"
    )
    suspend fun getPendingMetadataMutations(serverId: String): List<NavidromePendingActionEntity>

    @Insert
    suspend fun insertPendingAction(entity: NavidromePendingActionEntity): Long

    @Query("DELETE FROM navidrome_pending_actions WHERE id = :id")
    suspend fun deletePendingActionById(id: Long)

    @Query(
        "DELETE FROM navidrome_pending_actions " +
            "WHERE serverId = :serverId AND targetType = :targetType AND targetId = :targetId " +
            "AND actionType IN (:actionTypes)"
    )
    suspend fun deleteCoalescedPendingActions(
        serverId: String,
        targetType: String,
        targetId: String,
        actionTypes: List<String>
    )

    @Query("DELETE FROM navidrome_pending_actions WHERE serverId = :serverId")
    suspend fun clearPendingForServer(serverId: String)

    // ---- Pinned Offline Cache ----

    @Query(
        "SELECT * FROM navidrome_pinned_tracks " +
            "WHERE serverId = :serverId ORDER BY pinnedAtMs DESC"
    )
    fun observePinnedTracks(serverId: String): Flow<List<NavidromePinnedTrackEntity>>

    @Query(
        "SELECT * FROM navidrome_pinned_tracks " +
            "WHERE serverId = :serverId AND songId = :songId LIMIT 1"
    )
    suspend fun getPinnedTrack(serverId: String, songId: String): NavidromePinnedTrackEntity?

    @Query("SELECT * FROM navidrome_pinned_tracks WHERE serverId = :serverId")
    suspend fun getAllPinnedTracks(serverId: String): List<NavidromePinnedTrackEntity>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM navidrome_pinned_tracks WHERE serverId = :serverId")
    suspend fun sumPinnedBytes(serverId: String): Long

    @Query("SELECT COUNT(*) FROM navidrome_pinned_tracks WHERE serverId = :serverId")
    suspend fun countPinnedTracks(serverId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPinnedTrack(entity: NavidromePinnedTrackEntity)

    @Query(
        "UPDATE navidrome_pinned_tracks SET lastAccessedAtMs = :nowMs " +
            "WHERE serverId = :serverId AND songId = :songId"
    )
    suspend fun touchPinnedTrack(serverId: String, songId: String, nowMs: Long)

    @Query("DELETE FROM navidrome_pinned_tracks WHERE serverId = :serverId AND songId = :songId")
    suspend fun deletePinnedTrack(serverId: String, songId: String)

    @Query("DELETE FROM navidrome_pinned_tracks WHERE serverId = :serverId")
    suspend fun clearPinnedForServer(serverId: String)

    // ---- ID3 Album Delta Fingerprints ----

    @Query("SELECT * FROM navidrome_album_sync_state WHERE serverId = :serverId")
    suspend fun getAlbumSyncStates(serverId: String): List<NavidromeAlbumSyncStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlbumSyncStatesInternal(rows: List<NavidromeAlbumSyncStateEntity>)

    suspend fun upsertAlbumSyncStatesChunked(rows: List<NavidromeAlbumSyncStateEntity>) {
        RoomBatchChunker.forEachChunk(rows) { chunk ->
            upsertAlbumSyncStatesInternal(chunk)
        }
    }

    @Query(
        "DELETE FROM navidrome_album_sync_state " +
            "WHERE serverId = :serverId AND albumId IN (:albumIds)"
    )
    suspend fun deleteAlbumSyncStatesInternal(serverId: String, albumIds: List<String>)

    suspend fun deleteAlbumSyncStatesChunked(serverId: String, albumIds: Collection<String>) {
        RoomBatchChunker.forEachChunk(albumIds) { chunk ->
            deleteAlbumSyncStatesInternal(serverId, chunk)
        }
    }

    @Query("DELETE FROM navidrome_album_sync_state WHERE serverId = :serverId")
    suspend fun clearAlbumSyncStates(serverId: String)

    // ---- Remote Playlists ----

    @Query(
        "SELECT * FROM navidrome_playlists " +
            "WHERE serverId = :serverId ORDER BY name COLLATE NOCASE ASC"
    )
    fun observePlaylists(serverId: String): Flow<List<NavidromePlaylistEntity>>

    @Query(
        "SELECT * FROM navidrome_playlists " +
            "WHERE serverId = :serverId ORDER BY name COLLATE NOCASE ASC"
    )
    suspend fun getPlaylists(serverId: String): List<NavidromePlaylistEntity>

    @Query(
        "SELECT * FROM navidrome_playlists " +
            "WHERE serverId = :serverId AND remotePlaylistId = :remotePlaylistId LIMIT 1"
    )
    suspend fun getPlaylist(serverId: String, remotePlaylistId: String): NavidromePlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(entity: NavidromePlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylistsInternal(rows: List<NavidromePlaylistEntity>)

    suspend fun upsertPlaylistsChunked(rows: List<NavidromePlaylistEntity>) {
        RoomBatchChunker.forEachChunk(rows) { chunk ->
            upsertPlaylistsInternal(chunk)
        }
    }

    @Query(
        "UPDATE navidrome_playlists SET isReadOnlySmartPlaylist = :readOnly " +
            "WHERE serverId = :serverId AND remotePlaylistId = :remotePlaylistId"
    )
    suspend fun setPlaylistReadOnly(serverId: String, remotePlaylistId: String, readOnly: Boolean)

    @Query(
        "DELETE FROM navidrome_playlists " +
            "WHERE serverId = :serverId AND remotePlaylistId = :remotePlaylistId"
    )
    suspend fun deletePlaylist(serverId: String, remotePlaylistId: String)

    @Query("DELETE FROM navidrome_playlists WHERE serverId = :serverId")
    suspend fun clearPlaylistsForServer(serverId: String)

    // ---- Internet Radio Stations ----

    @Query(
        "SELECT * FROM navidrome_radio_stations " +
            "WHERE serverId = :serverId ORDER BY name COLLATE NOCASE ASC"
    )
    fun observeRadioStations(serverId: String): Flow<List<NavidromeRadioStationEntity>>

    @Query(
        "SELECT * FROM navidrome_radio_stations " +
            "WHERE serverId = :serverId ORDER BY name COLLATE NOCASE ASC"
    )
    suspend fun getRadioStations(serverId: String): List<NavidromeRadioStationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRadioStationsInternal(rows: List<NavidromeRadioStationEntity>)

    suspend fun upsertRadioStationsChunked(rows: List<NavidromeRadioStationEntity>) {
        RoomBatchChunker.forEachChunk(rows) { chunk ->
            upsertRadioStationsInternal(chunk)
        }
    }

    @Query("DELETE FROM navidrome_radio_stations WHERE serverId = :serverId")
    suspend fun clearRadioStationsForServer(serverId: String)
}
