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
 * 100% offline listening event log backing Listening Stats & Wrapped across *7d / 30d / Year / All Time*.
 */
@Entity(
    tableName = "playback_session_logs",
    indices = [
        Index(value = ["playedAtMs"]),
        Index(value = ["eventType", "playedAtMs"]),
        Index(value = ["trackUri"]),
        Index(value = ["localDayEpoch"])
    ]
)
data class PlaybackSessionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val trackUri: String,
    val title: String,
    val artist: String,
    val albumArtist: String = "",
    val album: String = "",
    val genre: String = "",
    val albumArtUri: String? = null,
    val sourceType: String = SOURCE_LOCAL,
    val durationMs: Long = 0L,
    val listenedMs: Long = 0L,
    val eventType: String = EVENT_PLAYED,
    val isFirstDiscovery: Boolean = false,
    val isHiddenNomedia: Boolean = false,
    val playedAtMs: Long = System.currentTimeMillis(),
    val localDayEpoch: Long = 0L,
    val localHourOfDay: Int = 0
) {
    companion object {
        const val EVENT_PLAYED = "PLAYED"
        const val EVENT_SKIPPED = "SKIPPED"
        const val SOURCE_LOCAL = "LOCAL"
        const val SOURCE_TRACKER = "TRACKER"
        const val SOURCE_NAVIDROME = "NAVIDROME"
        const val SOURCE_REMOTE = "REMOTE"
    }
}

/**
 * Offline Room queue for opt-in ListenBrainz / Maloja scrobble submissions.
 * Never stores file paths, server URLs, or credentials.
 */
@Entity(
    tableName = "listenbrainz_pending_scrobbles",
    indices = [
        Index(value = ["listenedAtSec"])
    ]
)
data class ListenBrainzPendingScrobbleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val listenedAtSec: Long,
    val trackTitle: String,
    val artistName: String,
    val releaseName: String = "",
    val durationMs: Long = 0L,
    val trackNumber: Int = 0,
    val originSource: String = "LOCAL",
    val attemptCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Dao
interface PlaybackSessionLogDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(entity: PlaybackSessionLogEntity): Long

    @Query("SELECT COUNT(*) FROM playback_session_logs WHERE trackUri = :trackUri AND eventType = 'PLAYED'")
    suspend fun countPlaysForTrack(trackUri: String): Int

    @Query(
        "SELECT * FROM playback_session_logs " +
            "WHERE playedAtMs >= :sinceMs AND (:includeHidden = 1 OR isHiddenNomedia = 0) " +
            "ORDER BY playedAtMs DESC"
    )
    fun observeLogsSince(sinceMs: Long, includeHidden: Boolean = false): Flow<List<PlaybackSessionLogEntity>>

    @Query(
        "SELECT * FROM playback_session_logs " +
            "WHERE playedAtMs >= :sinceMs AND (:includeHidden = 1 OR isHiddenNomedia = 0) " +
            "ORDER BY playedAtMs DESC"
    )
    suspend fun getLogsInRange(sinceMs: Long, includeHidden: Boolean = false): List<PlaybackSessionLogEntity>

    @Query("DELETE FROM playback_session_logs WHERE playedAtMs < :olderThanMs")
    suspend fun deleteLogsOlderThan(olderThanMs: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingScrobble(entity: ListenBrainzPendingScrobbleEntity): Long

    @Query("SELECT * FROM listenbrainz_pending_scrobbles ORDER BY listenedAtSec ASC, id ASC LIMIT :limit")
    suspend fun getPendingScrobblesOrdered(limit: Int = 100): List<ListenBrainzPendingScrobbleEntity>

    @Query("SELECT COUNT(*) FROM listenbrainz_pending_scrobbles")
    fun observePendingScrobbleCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM listenbrainz_pending_scrobbles")
    suspend fun getPendingScrobbleCount(): Int

    @Query("UPDATE listenbrainz_pending_scrobbles SET attemptCount = attemptCount + 1 WHERE id IN (:ids)")
    suspend fun incrementScrobbleAttemptsInternal(ids: List<Long>)

    suspend fun incrementScrobbleAttemptsChunked(ids: Collection<Long>) {
        RoomBatchChunker.forEachChunk(ids) { chunk ->
            incrementScrobbleAttemptsInternal(chunk)
        }
    }

    @Query("DELETE FROM listenbrainz_pending_scrobbles WHERE id IN (:ids)")
    suspend fun deletePendingScrobblesByIdsInternal(ids: List<Long>)

    suspend fun deletePendingScrobblesByIdsChunked(ids: Collection<Long>) {
        RoomBatchChunker.forEachChunk(ids) { chunk ->
            deletePendingScrobblesByIdsInternal(chunk)
        }
    }

    @Query("DELETE FROM listenbrainz_pending_scrobbles")
    suspend fun clearPendingScrobbles()
}
