package com.danielsapps.suite1337.core.remote.navidrome

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.ui.SubsonicApiException
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import com.danielsapps.suite1337.data.local.NavidromeDao
import com.danielsapps.suite1337.data.local.NavidromePendingActionEntity
import com.danielsapps.suite1337.data.local.NavidromePlaylistEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface NavidromePlaylistMutationResult {
    data object Updated : NavidromePlaylistMutationResult
    data object ReadOnlySmartPlaylist : NavidromePlaylistMutationResult
    data class Failed(val error: Throwable) : NavidromePlaylistMutationResult
}

/**
 * Offline-first queue & 2-way sync manager for Navidrome scrobbles, stars/unstars, 1–5★ ratings,
 * and `formPost` playlist mutations.
 *
 * - Coalesces redundant `STAR`/`UNSTAR` and `SET_RATING` actions per target while preserving every
 *   distinct timestamped `SCROBBLE` entry.
 * - Immediately halts flushing on Subsonic Error `40`/`44` (circuit breaker tripped) without
 *   deleting queued rows or retrying, so IP bans never occur.
 */
class NavidromeInteractionSyncManager(
    private val apiClient: NavidromeApiClient,
    private val navidromeDao: NavidromeDao,
    private val musicLibraryDao: MusicLibraryDao,
    private val endpointResolver: TwoTierEndpointResolver? = null,
    private val serverId: String = NavidromeProtocol.DEFAULT_SERVER_ID,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val flushMutex = Mutex()

    fun observePendingCount() = navidromeDao.observePendingCount(serverId)

    suspend fun onNowPlayingStarted(trackUri: String) = withContext(Dispatchers.IO) {
        val (srvId, songId) = NavidromeUriCodec.parseTrackUri(trackUri) ?: return@withContext
        if (srvId != serverId) return@withContext
        if (apiClient.circuitBreaker.isTripped) return@withContext
        if (endpointResolver != null && !endpointResolver.getSnapshot(RemoteServiceId.NAVIDROME).state.isReachable) {
            return@withContext
        }
        runCatching {
            apiClient.scrobble(songId = songId, submission = false)
        }
    }

    suspend fun onTrackThresholdPlayed(
        trackUri: String,
        timestampMs: Long = clockMs(),
        playedDurationMs: Long = 0L
    ): Boolean = withContext(Dispatchers.IO) {
        val (srvId, songId) = NavidromeUriCodec.parseTrackUri(trackUri) ?: return@withContext false
        if (srvId != serverId) return@withContext false
        navidromeDao.insertPendingAction(
            NavidromePendingActionEntity(
                serverId = serverId,
                actionType = NavidromePendingActionEntity.ACTION_SCROBBLE,
                targetType = NavidromePendingActionEntity.TARGET_SONG,
                targetId = songId,
                eventTimestampMs = timestampMs,
                playedDurationMs = playedDurationMs.coerceAtLeast(0L),
                createdAtMs = clockMs()
            )
        )
        if (!apiClient.circuitBreaker.isTripped) {
            flushPendingQueue()
        }
        true
    }

    suspend fun setStarred(
        targetType: String,
        targetId: String,
        trackUriOrNull: String?,
        starred: Boolean
    ) = withContext(Dispatchers.IO) {
        if (trackUriOrNull != null && targetType == NavidromePendingActionEntity.TARGET_SONG) {
            musicLibraryDao.setFavorite(trackUriOrNull, starred)
        }
        navidromeDao.deleteCoalescedPendingActions(
            serverId = serverId,
            targetType = targetType,
            targetId = targetId,
            actionTypes = listOf(
                NavidromePendingActionEntity.ACTION_STAR,
                NavidromePendingActionEntity.ACTION_UNSTAR
            )
        )
        navidromeDao.insertPendingAction(
            NavidromePendingActionEntity(
                serverId = serverId,
                actionType = if (starred) {
                    NavidromePendingActionEntity.ACTION_STAR
                } else {
                    NavidromePendingActionEntity.ACTION_UNSTAR
                },
                targetType = targetType,
                targetId = targetId,
                eventTimestampMs = clockMs(),
                createdAtMs = clockMs()
            )
        )
        if (!apiClient.circuitBreaker.isTripped) {
            flushPendingQueue()
        }
    }

    suspend fun setRating(
        targetId: String,
        trackUriOrNull: String?,
        rating: Int
    ) = withContext(Dispatchers.IO) {
        val clamped = rating.coerceIn(0, 5)
        if (trackUriOrNull != null) {
            musicLibraryDao.setUserRating(trackUriOrNull, clamped)
        }
        navidromeDao.deleteCoalescedPendingActions(
            serverId = serverId,
            targetType = NavidromePendingActionEntity.TARGET_SONG,
            targetId = targetId,
            actionTypes = listOf(NavidromePendingActionEntity.ACTION_SET_RATING)
        )
        navidromeDao.insertPendingAction(
            NavidromePendingActionEntity(
                serverId = serverId,
                actionType = NavidromePendingActionEntity.ACTION_SET_RATING,
                targetType = NavidromePendingActionEntity.TARGET_SONG,
                targetId = targetId,
                rating = clamped,
                eventTimestampMs = clockMs(),
                createdAtMs = clockMs()
            )
        )
        if (!apiClient.circuitBreaker.isTripped) {
            flushPendingQueue()
        }
    }

    suspend fun flushPendingQueue(): Int = flushMutex.withLock {
        withContext(Dispatchers.IO) {
            if (apiClient.circuitBreaker.isTripped) return@withContext 0
            val pending = navidromeDao.getPendingActionsOrdered(serverId)
            if (pending.isEmpty()) return@withContext 0
            var flushed = 0
            for (action in pending) {
                try {
                    when (action.actionType) {
                        NavidromePendingActionEntity.ACTION_SCROBBLE -> {
                            apiClient.scrobble(
                                songId = action.targetId,
                                submission = true,
                                timeEpochMs = action.eventTimestampMs.takeIf { it > 0L }
                            )
                            if (apiClient.currentCapabilities().playbackReport) {
                                runCatching {
                                    apiClient.reportPlaybackOpenSubsonic(
                                        songId = action.targetId,
                                        positionMs = action.playedDurationMs,
                                        state = "played"
                                    )
                                }
                            }
                        }
                        NavidromePendingActionEntity.ACTION_STAR -> dispatchStar(action, star = true)
                        NavidromePendingActionEntity.ACTION_UNSTAR -> dispatchStar(action, star = false)
                        NavidromePendingActionEntity.ACTION_SET_RATING -> {
                            apiClient.setRating(action.targetId, action.rating)
                        }
                    }
                    navidromeDao.deletePendingActionById(action.id)
                    flushed++
                } catch (authPaused: NavidromeAuthPausedException) {
                    // Hard lockout: preserve remaining rows and halt immediately.
                    return@withContext flushed
                } catch (subsonic: SubsonicApiException) {
                    if (subsonic.errorCode == 40 || subsonic.errorCode == 44) {
                        // Circuit breaker already tripped inside apiClient; stop immediately.
                        return@withContext flushed
                    }
                    if (subsonic.errorCode == 70) {
                        // Item deleted server-side; drop stale row so queue doesn't stall forever.
                        navidromeDao.deletePendingActionById(action.id)
                    } else {
                        return@withContext flushed
                    }
                } catch (_: Throwable) {
                    // Offline or transient failure: stop FIFO flush and wait for next connectivity wakeup.
                    return@withContext flushed
                }
            }
            flushed
        }
    }

    suspend fun createPlaylist(name: String, songIds: List<String> = emptyList()): Result<NavidromePlaylist?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val created = apiClient.createPlaylist(name.trim(), songIds)
                if (created != null) {
                    navidromeDao.upsertPlaylist(
                        NavidromePlaylistEntity(
                            serverId = serverId,
                            remotePlaylistId = created.id,
                            name = created.name,
                            comment = created.comment,
                            owner = created.owner,
                            isPublic = created.isPublic,
                            isReadOnlySmartPlaylist = created.isReadOnlySmartPlaylist,
                            songCount = created.songCount,
                            durationSec = created.durationSec,
                            coverArtId = created.coverArtId,
                            songIdsSerialized = NavidromeUriCodec.serializeSongIds(songIds),
                            updatedAtMs = clockMs()
                        )
                    )
                }
                created
            }
        }

    suspend fun renamePlaylist(playlistId: String, newName: String): NavidromePlaylistMutationResult =
        mutatePlaylist(playlistId) {
            apiClient.updatePlaylist(playlistId = playlistId, name = newName.trim())
            val existing = navidromeDao.getPlaylist(serverId, playlistId)
            if (existing != null) {
                navidromeDao.upsertPlaylist(existing.copy(name = newName.trim(), updatedAtMs = clockMs()))
            }
        }

    suspend fun addSongsToPlaylist(playlistId: String, songIds: List<String>): NavidromePlaylistMutationResult =
        mutatePlaylist(playlistId) {
            apiClient.updatePlaylist(playlistId = playlistId, songIdsToAdd = songIds)
            refreshSinglePlaylistCache(playlistId)
        }

    suspend fun removeSongIndexFromPlaylist(playlistId: String, index: Int): NavidromePlaylistMutationResult =
        mutatePlaylist(playlistId) {
            apiClient.updatePlaylist(playlistId = playlistId, songIndexesToRemove = listOf(index))
            refreshSinglePlaylistCache(playlistId)
        }

    suspend fun deletePlaylist(playlistId: String): NavidromePlaylistMutationResult =
        mutatePlaylist(playlistId) {
            apiClient.deletePlaylist(playlistId)
            navidromeDao.deletePlaylist(serverId, playlistId)
        }

    private suspend fun mutatePlaylist(
        playlistId: String,
        action: suspend () -> Unit
    ): NavidromePlaylistMutationResult = withContext(Dispatchers.IO) {
        try {
            action()
            NavidromePlaylistMutationResult.Updated
        } catch (err: SubsonicApiException) {
            if (err.errorCode == 50) {
                navidromeDao.setPlaylistReadOnly(serverId, playlistId, true)
                NavidromePlaylistMutationResult.ReadOnlySmartPlaylist
            } else {
                NavidromePlaylistMutationResult.Failed(err)
            }
        } catch (t: Throwable) {
            NavidromePlaylistMutationResult.Failed(t)
        }
    }

    private suspend fun refreshSinglePlaylistCache(playlistId: String) {
        val (pl, songs) = apiClient.getPlaylist(playlistId)
        navidromeDao.upsertPlaylist(
            NavidromePlaylistEntity(
                serverId = serverId,
                remotePlaylistId = pl.id,
                name = pl.name,
                comment = pl.comment,
                owner = pl.owner,
                isPublic = pl.isPublic,
                isReadOnlySmartPlaylist = pl.isReadOnlySmartPlaylist,
                songCount = songs.size.takeIf { it > 0 } ?: pl.songCount,
                durationSec = pl.durationSec,
                coverArtId = pl.coverArtId,
                songIdsSerialized = NavidromeUriCodec.serializeSongIds(songs.map { it.id }),
                updatedAtMs = clockMs()
            )
        )
    }

    private suspend fun dispatchStar(action: NavidromePendingActionEntity, star: Boolean) {
        val songs = if (action.targetType == NavidromePendingActionEntity.TARGET_SONG) listOf(action.targetId) else emptyList()
        val albums = if (action.targetType == NavidromePendingActionEntity.TARGET_ALBUM) listOf(action.targetId) else emptyList()
        val artists = if (action.targetType == NavidromePendingActionEntity.TARGET_ARTIST) listOf(action.targetId) else emptyList()
        if (star) {
            apiClient.star(songIds = songs, albumIds = albums, artistIds = artists)
        } else {
            apiClient.unstar(songIds = songs, albumIds = albums, artistIds = artists)
        }
    }
}
