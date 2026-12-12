package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "podcast_shows",
    indices = [
        Index(value = ["isSubscribed", "title"])
    ]
)
data class PodcastShowEntity(
    @PrimaryKey val feedUrl: String,
    val title: String,
    val author: String = "",
    val description: String = "",
    val artworkUrl: String = "",
    val websiteUrl: String = "",
    val podcastGuid: String = "",
    val etag: String = "",
    val lastModifiedHeader: String = "",
    val playbackSpeed: Float = 1.0f,
    val skipSilence: Boolean = false,
    val autoDownloadNew: Boolean = false,
    val keepEpisodeCount: Int = 5,
    val isSubscribed: Boolean = true,
    val subscribedAtMs: Long = System.currentTimeMillis(),
    val lastRefreshedAtMs: Long = 0L
)

@Entity(
    tableName = "podcast_episodes",
    indices = [
        Index(value = ["feedUrl", "pubDateMs"]),
        Index(value = ["pubDateMs"]),
        Index(value = ["downloadStatus", "isPlayed", "completedAtMs"])
    ]
)
data class PodcastEpisodeEntity(
    @PrimaryKey val episodeId: String,
    val feedUrl: String,
    val guid: String,
    val title: String,
    val author: String = "",
    val pubDateMs: Long = 0L,
    val durationMs: Long = 0L,
    val enclosureUrl: String,
    val enclosureMimeType: String = "audio/mpeg",
    val enclosureBytes: Long = 0L,
    val artworkUrl: String = "",
    val showNotesText: String = "",
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val chaptersUrl: String = "",
    val chaptersType: String = "",
    val inlineChaptersJson: String = "[]",
    val transcriptsJson: String = "[]",
    val playedPositionMs: Long = 0L,
    val isPlayed: Boolean = false,
    val lastPlayedAtMs: Long = 0L,
    val completedAtMs: Long = 0L,
    val localFilePath: String = "",
    val downloadedBytes: Long = 0L,
    val downloadStatus: String = STATUS_NONE
) {
    companion object {
        const val STATUS_NONE = "NONE"
        const val STATUS_DOWNLOADING = "DOWNLOADING"
        const val STATUS_DOWNLOADED = "DOWNLOADED"
        const val STATUS_FAILED = "FAILED"
    }
}

@Entity(
    tableName = "podcast_pending_sync_actions",
    indices = [
        Index(value = ["createdAtMs"])
    ]
)
data class PodcastPendingSyncActionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val actionKind: String,
    val feedUrl: String,
    val episodeUrl: String = "",
    val startedSec: Int = 0,
    val positionSec: Int = 0,
    val totalSec: Int = 0,
    val timestampEpochSec: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val KIND_SUBSCRIBE = "SUBSCRIBE"
        const val KIND_UNSUBSCRIBE = "UNSUBSCRIBE"
        const val KIND_PLAY = "PLAY"
        const val KIND_DOWNLOAD = "DOWNLOAD"
        const val KIND_DELETE = "DELETE"
        const val KIND_NEW = "NEW"
    }
}

@Dao
interface PodcastDao {

    @Query("SELECT * FROM podcast_shows WHERE isSubscribed = 1 ORDER BY title COLLATE NOCASE ASC")
    fun observeSubscribedShows(): Flow<List<PodcastShowEntity>>

    @Query("SELECT * FROM podcast_shows WHERE isSubscribed = 1 ORDER BY title COLLATE NOCASE ASC")
    suspend fun getSubscribedShows(): List<PodcastShowEntity>

    @Query("SELECT * FROM podcast_shows ORDER BY title COLLATE NOCASE ASC")
    suspend fun getAllShows(): List<PodcastShowEntity>

    @Query("DELETE FROM podcast_shows")
    suspend fun deleteAllShows()

    @Query("SELECT * FROM podcast_shows WHERE feedUrl = :feedUrl LIMIT 1")
    suspend fun getShow(feedUrl: String): PodcastShowEntity?

    @Query("SELECT * FROM podcast_shows WHERE feedUrl = :feedUrl LIMIT 1")
    fun observeShow(feedUrl: String): Flow<PodcastShowEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShow(show: PodcastShowEntity)

    @Query("DELETE FROM podcast_shows WHERE feedUrl = :feedUrl")
    suspend fun deleteShow(feedUrl: String)

    @Query("UPDATE podcast_shows SET playbackSpeed = :speed, skipSilence = :skipSilence WHERE feedUrl = :feedUrl")
    suspend fun updateShowPlaybackPrefs(feedUrl: String, speed: Float, skipSilence: Boolean)

    @Query("UPDATE podcast_shows SET autoDownloadNew = :autoDownload, keepEpisodeCount = :keepCount WHERE feedUrl = :feedUrl")
    suspend fun updateShowDownloadPrefs(feedUrl: String, autoDownload: Boolean, keepCount: Int)

    @Query("UPDATE podcast_shows SET etag = :etag, lastModifiedHeader = :lastModified, lastRefreshedAtMs = :refreshedAtMs WHERE feedUrl = :feedUrl")
    suspend fun updateShowRefreshHeaders(feedUrl: String, etag: String, lastModified: String, refreshedAtMs: Long)

    @Query("SELECT * FROM podcast_episodes ORDER BY pubDateMs DESC LIMIT :limit")
    fun observeRecentEpisodes(limit: Int = 200): Flow<List<PodcastEpisodeEntity>>

    @Query("SELECT * FROM podcast_episodes WHERE feedUrl = :feedUrl ORDER BY pubDateMs DESC")
    fun observeEpisodesForShow(feedUrl: String): Flow<List<PodcastEpisodeEntity>>

    @Query("SELECT * FROM podcast_episodes WHERE feedUrl = :feedUrl ORDER BY pubDateMs DESC")
    suspend fun getEpisodesForShow(feedUrl: String): List<PodcastEpisodeEntity>

    @Query("SELECT * FROM podcast_episodes WHERE downloadStatus = 'DOWNLOADED' ORDER BY pubDateMs DESC")
    fun observeDownloadedEpisodes(): Flow<List<PodcastEpisodeEntity>>

    @Query("SELECT * FROM podcast_episodes WHERE downloadStatus = 'DOWNLOADED'")
    suspend fun getDownloadedEpisodes(): List<PodcastEpisodeEntity>

    @Query("SELECT * FROM podcast_episodes WHERE episodeId = :episodeId LIMIT 1")
    suspend fun getEpisode(episodeId: String): PodcastEpisodeEntity?

    @Query("SELECT * FROM podcast_episodes WHERE enclosureUrl = :enclosureUrl LIMIT 1")
    suspend fun getEpisodeByEnclosureUrl(enclosureUrl: String): PodcastEpisodeEntity?

    @Query("SELECT * FROM podcast_episodes WHERE episodeId IN (:ids)")
    suspend fun getEpisodesByIdsInternal(ids: List<String>): List<PodcastEpisodeEntity>

    suspend fun getEpisodesByIdsChunked(ids: Collection<String>): Map<String, PodcastEpisodeEntity> {
        if (ids.isEmpty()) return emptyMap()
        return RoomBatchChunker.flatMapChunks(ids) { chunk ->
            getEpisodesByIdsInternal(chunk)
        }.associateBy { it.episodeId }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEpisodesInternal(episodes: List<PodcastEpisodeEntity>)

    suspend fun upsertEpisodesChunked(episodes: List<PodcastEpisodeEntity>) {
        RoomBatchChunker.forEachChunk(episodes) { chunk ->
            upsertEpisodesInternal(chunk)
        }
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEpisode(episode: PodcastEpisodeEntity)

    @Query(
        "UPDATE podcast_episodes SET playedPositionMs = :positionMs, isPlayed = :isPlayed, " +
            "lastPlayedAtMs = :lastPlayedAtMs, completedAtMs = :completedAtMs WHERE episodeId = :episodeId"
    )
    suspend fun updateEpisodeProgress(
        episodeId: String,
        positionMs: Long,
        isPlayed: Boolean,
        lastPlayedAtMs: Long,
        completedAtMs: Long
    )

    @Query(
        "UPDATE podcast_episodes SET localFilePath = :localFilePath, downloadedBytes = :downloadedBytes, " +
            "downloadStatus = :status WHERE episodeId = :episodeId"
    )
    suspend fun updateEpisodeDownloadState(
        episodeId: String,
        localFilePath: String,
        downloadedBytes: Long,
        status: String
    )

    @Query("UPDATE podcast_episodes SET inlineChaptersJson = :chaptersJson WHERE episodeId = :episodeId")
    suspend fun updateEpisodeChaptersJson(episodeId: String, chaptersJson: String)

    @Query("DELETE FROM podcast_episodes WHERE feedUrl = :feedUrl")
    suspend fun deleteEpisodesForShow(feedUrl: String)

    @Query("SELECT * FROM podcast_pending_sync_actions ORDER BY createdAtMs ASC, id ASC")
    suspend fun getPendingSyncActions(): List<PodcastPendingSyncActionEntity>

    @Query("SELECT COUNT(*) FROM podcast_pending_sync_actions")
    fun observePendingSyncActionCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingSyncAction(action: PodcastPendingSyncActionEntity): Long

    @Query("DELETE FROM podcast_pending_sync_actions WHERE id IN (:ids)")
    suspend fun deletePendingSyncActionsByIdsInternal(ids: List<Long>)

    suspend fun deletePendingSyncActionsByIdsChunked(ids: Collection<Long>) {
        RoomBatchChunker.forEachChunk(ids) { chunk ->
            deletePendingSyncActionsByIdsInternal(chunk)
        }
    }

    @Query("DELETE FROM podcast_pending_sync_actions")
    suspend fun clearPendingSyncActions()
}
