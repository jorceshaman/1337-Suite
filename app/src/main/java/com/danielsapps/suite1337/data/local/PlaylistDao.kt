package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Persistent named playlists and active playback queue stored in Room.
 *
 * When shuffle is enabled, [shuffledTrackUrisSerialized] holds the exact physically shuffled
 * sequence (with the currently playing track placed at index `0`) and [currentTrackIndex] tracks
 * progress through that exact list across app closes, backgrounding, and device reboots until
 * the user explicitly taps Re-Shuffle, disables Shuffle (restoring [orderedTrackUrisSerialized]),
 * or switches to a different folder/playlist.
 */
@Entity(
    tableName = "playlists",
    indices = [
        Index(value = ["sourceFolderId"]),
        Index(value = ["isActiveQueue"]),
        Index(value = ["isActiveQueue", "updatedAtMs"])
    ]
)
data class PlaylistEntity(
    @PrimaryKey val playlistId: String,
    val name: String,
    val sourceFolderId: String? = null,
    val orderedTrackUrisSerialized: String = "",
    val shuffledTrackUrisSerialized: String = "",
    val isShuffled: Boolean = false,
    val currentTrackIndex: Int = 0,
    val currentPositionMs: Long = 0L,
    val repeatMode: String = REPEAT_ALL,
    val isActiveQueue: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val REPEAT_OFF = "OFF"
        const val REPEAT_ALL = "ALL"
        const val REPEAT_ONE = "ONE"

        fun folderPlaylistId(bucketId: String): String = "folder:$bucketId"
    }
}

@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "orderIndex"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["playlistId"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["playlistId", "shuffleIndex"])
    ]
)
data class PlaylistTrackEntity(
    val playlistId: String,
    val orderIndex: Int,
    val shuffleIndex: Int = orderIndex,
    val trackUri: String
)

data class PlaylistWithTracks(
    @Embedded val playlist: PlaylistEntity,
    @Relation(
        parentColumn = "playlistId",
        entityColumn = "playlistId"
    )
    val tracks: List<PlaylistTrackEntity>
)

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists WHERE playlistId = :playlistId LIMIT 1")
    fun observeById(playlistId: String): Flow<PlaylistEntity?>

    @Transaction
    @Query("SELECT * FROM playlists WHERE playlistId = :playlistId LIMIT 1")
    fun observeWithTracksById(playlistId: String): Flow<PlaylistWithTracks?>

    @Query("SELECT * FROM playlists WHERE playlistId = :playlistId LIMIT 1")
    suspend fun getById(playlistId: String): PlaylistEntity?

    @Transaction
    @Query("SELECT * FROM playlists WHERE playlistId = :playlistId LIMIT 1")
    suspend fun getWithTracksById(playlistId: String): PlaylistWithTracks?

    @Query("SELECT * FROM playlists WHERE sourceFolderId = :sourceFolderId LIMIT 1")
    suspend fun getBySourceFolder(sourceFolderId: String): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE isActiveQueue = 1 ORDER BY updatedAtMs DESC LIMIT 1")
    fun observeActiveQueue(): Flow<PlaylistEntity?>

    @Transaction
    @Query("SELECT * FROM playlists WHERE isActiveQueue = 1 ORDER BY updatedAtMs DESC LIMIT 1")
    fun observeActiveQueueWithTracks(): Flow<PlaylistWithTracks?>

    @Query("SELECT * FROM playlists WHERE isActiveQueue = 1 ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun getActiveQueue(): PlaylistEntity?

    @Transaction
    @Query("SELECT * FROM playlists WHERE isActiveQueue = 1 ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun getActiveQueueWithTracks(): PlaylistWithTracks?

    @Query("SELECT * FROM playlists ORDER BY isActiveQueue DESC, updatedAtMs DESC")
    fun observeAll(): Flow<List<PlaylistEntity>>

    @Transaction
    @Query("SELECT * FROM playlists ORDER BY isActiveQueue DESC, updatedAtMs DESC")
    fun observeAllWithTracks(): Flow<List<PlaylistWithTracks>>

    @Query("SELECT * FROM playlists ORDER BY isActiveQueue DESC, updatedAtMs DESC")
    suspend fun getAll(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY orderIndex ASC")
    suspend fun getTracksOrdered(playlistId: String): List<PlaylistTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PlaylistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTracks(tracks: List<PlaylistTrackEntity>)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deleteTracksForPlaylist(playlistId: String)

    @Query("UPDATE playlists SET isActiveQueue = 0 WHERE isActiveQueue = 1 AND playlistId != :activePlaylistId")
    suspend fun clearOtherActiveQueues(activePlaylistId: String)

    @Query(
        "UPDATE playlists SET currentTrackIndex = :trackIndex, currentPositionMs = :positionMs, " +
            "repeatMode = COALESCE(:repeatMode, repeatMode), " +
            "isActiveQueue = CASE WHEN :setAsActiveQueue THEN 1 ELSE isActiveQueue END, " +
            "updatedAtMs = :updatedAtMs WHERE playlistId = :playlistId"
    )
    suspend fun updateCursorOnly(
        playlistId: String,
        trackIndex: Int,
        positionMs: Long,
        repeatMode: String?,
        setAsActiveQueue: Boolean,
        updatedAtMs: Long
    )

    @Transaction
    suspend fun savePlaylistWithTracks(
        entity: PlaylistEntity,
        tracks: List<PlaylistTrackEntity>,
        setAsActiveQueue: Boolean
    ) {
        if (setAsActiveQueue) {
            clearOtherActiveQueues(entity.playlistId)
        }
        upsert(entity)
        deleteTracksForPlaylist(entity.playlistId)
        RoomBatchChunker.forEachChunk(tracks) { chunk ->
            insertTracks(chunk)
        }
    }

    @Transaction
    suspend fun updateCursorTransactional(
        playlistId: String,
        trackIndex: Int,
        positionMs: Long,
        repeatMode: String?,
        setAsActiveQueue: Boolean,
        updatedAtMs: Long
    ) {
        if (setAsActiveQueue) {
            clearOtherActiveQueues(playlistId)
        }
        updateCursorOnly(
            playlistId = playlistId,
            trackIndex = trackIndex,
            positionMs = positionMs,
            repeatMode = repeatMode,
            setAsActiveQueue = setAsActiveQueue,
            updatedAtMs = updatedAtMs
        )
    }

    @Query("DELETE FROM playlists WHERE playlistId = :playlistId")
    suspend fun deleteById(playlistId: String)

    @Query("DELETE FROM playlists WHERE sourceFolderId = :sourceFolderId")
    suspend fun deleteBySourceFolder(sourceFolderId: String)
}
