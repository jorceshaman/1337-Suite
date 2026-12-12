package com.danielsapps.suite1337.core.remote.jellyfin

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.data.local.JellyfinDao
import com.danielsapps.suite1337.data.local.JellyfinPendingSyncEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Syncs Jellyfin / Emby `/Sessions/Playing`, `/Progress`, `/Stopped`, and watched state updates.
 * When offline or unreachable, coalesces progress/watched actions in Room (`jellyfin_pending_sync`)
 * for deterministic FIFO flush when `NetworkChangeMonitor` detects restored connectivity.
 */
class JellyfinProgressSyncManager(
    private val apiClient: JellyfinApiClient,
    private val jellyfinDao: JellyfinDao,
    private val endpointResolver: TwoTierEndpointResolver? = null,
    private val serverId: String = JellyfinProtocol.DEFAULT_SERVER_ID,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val flushMutex = Mutex()

    fun observePendingCount() = jellyfinDao.observePendingSyncCount(serverId)

    suspend fun onPlaybackStarted(
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionMs: Long,
        playMethod: String
    ) = withContext(Dispatchers.IO) {
        if (!isServerReachable()) return@withContext
        runCatching {
            apiClient.reportPlaybackStart(
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                playSessionId = playSessionId,
                positionTicks = JellyfinProtocol.msToTicks(positionMs),
                playMethod = playMethod
            )
        }
    }

    suspend fun onPlaybackProgress(
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionMs: Long,
        playMethod: String,
        isPaused: Boolean
    ) = withContext(Dispatchers.IO) {
        val ticks = JellyfinProtocol.msToTicks(positionMs)
        runCatching {
            jellyfinDao.updatePinnedPlaybackState(serverId, itemId, ticks, played = false)
        }
        val sent = isServerReachable() && runCatching {
            apiClient.reportPlaybackProgress(
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                playSessionId = playSessionId,
                positionTicks = ticks,
                playMethod = playMethod,
                isPaused = isPaused
            )
            true
        }.getOrDefault(false)

        if (!sent) {
            queueCoalescedProgress(
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                actionType = JellyfinPendingSyncEntity.ACTION_PROGRESS,
                positionTicks = ticks,
                playMethod = playMethod,
                playSessionId = playSessionId
            )
        }
    }

    suspend fun onPlaybackStopped(
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionMs: Long,
        durationMs: Long,
        playMethod: String
    ) = withContext(Dispatchers.IO) {
        val ticks = JellyfinProtocol.msToTicks(positionMs)
        val isCompleted = durationMs > 0L && positionMs >= (durationMs * 0.9f).toLong()
        runCatching {
            jellyfinDao.updatePinnedPlaybackState(serverId, itemId, if (isCompleted) 0L else ticks, isCompleted)
        }
        val sent = isServerReachable() && runCatching {
            apiClient.reportPlaybackStopped(
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                playSessionId = playSessionId,
                positionTicks = ticks,
                playMethod = playMethod
            )
            true
        }.getOrDefault(false)

        if (!sent) {
            queueCoalescedProgress(
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                actionType = JellyfinPendingSyncEntity.ACTION_STOPPED,
                positionTicks = ticks,
                playMethod = playMethod,
                playSessionId = playSessionId
            )
        }
    }

    suspend fun setItemPlayed(itemId: String, played: Boolean) = withContext(Dispatchers.IO) {
        runCatching {
            jellyfinDao.updatePinnedPlaybackState(serverId, itemId, 0L, played)
        }
        val sent = isServerReachable() && runCatching {
            apiClient.setItemPlayed(itemId, played)
            true
        }.getOrDefault(false)
        if (!sent) {
            jellyfinDao.deleteCoalescedPendingSync(
                serverId = serverId,
                itemId = itemId,
                actionTypes = listOf(
                    JellyfinPendingSyncEntity.ACTION_MARK_PLAYED,
                    JellyfinPendingSyncEntity.ACTION_MARK_UNPLAYED
                )
            )
            jellyfinDao.insertPendingSync(
                JellyfinPendingSyncEntity(
                    serverId = serverId,
                    itemId = itemId,
                    actionType = if (played) {
                        JellyfinPendingSyncEntity.ACTION_MARK_PLAYED
                    } else {
                        JellyfinPendingSyncEntity.ACTION_MARK_UNPLAYED
                    },
                    eventTimestampMs = clockMs(),
                    createdAtMs = clockMs()
                )
            )
        }
    }

    suspend fun flushPendingQueue(): Int = flushMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!isServerReachable()) return@withContext 0
            val pending = jellyfinDao.getPendingSyncOrdered(serverId)
            if (pending.isEmpty()) return@withContext 0
            var flushed = 0
            for (row in pending) {
                try {
                    when (row.actionType) {
                        JellyfinPendingSyncEntity.ACTION_PROGRESS -> {
                            apiClient.reportPlaybackProgress(
                                itemId = row.itemId,
                                mediaSourceId = row.mediaSourceId,
                                playSessionId = row.playSessionId,
                                positionTicks = row.positionTicks,
                                playMethod = row.playMethod,
                                isPaused = true
                            )
                        }
                        JellyfinPendingSyncEntity.ACTION_STOPPED -> {
                            apiClient.reportPlaybackStopped(
                                itemId = row.itemId,
                                mediaSourceId = row.mediaSourceId,
                                playSessionId = row.playSessionId,
                                positionTicks = row.positionTicks,
                                playMethod = row.playMethod
                            )
                        }
                        JellyfinPendingSyncEntity.ACTION_MARK_PLAYED -> apiClient.setItemPlayed(row.itemId, true)
                        JellyfinPendingSyncEntity.ACTION_MARK_UNPLAYED -> apiClient.setItemPlayed(row.itemId, false)
                    }
                    jellyfinDao.deletePendingSyncById(row.id)
                    flushed++
                } catch (http: JellyfinHttpException) {
                    if (http.statusCode == 404) {
                        jellyfinDao.deletePendingSyncById(row.id)
                    } else {
                        return@withContext flushed
                    }
                } catch (_: Throwable) {
                    return@withContext flushed
                }
            }
            flushed
        }
    }

    private suspend fun queueCoalescedProgress(
        itemId: String,
        mediaSourceId: String,
        actionType: String,
        positionTicks: Long,
        playMethod: String,
        playSessionId: String
    ) {
        jellyfinDao.deleteCoalescedPendingSync(
            serverId = serverId,
            itemId = itemId,
            actionTypes = listOf(
                JellyfinPendingSyncEntity.ACTION_PROGRESS,
                JellyfinPendingSyncEntity.ACTION_STOPPED
            )
        )
        jellyfinDao.insertPendingSync(
            JellyfinPendingSyncEntity(
                serverId = serverId,
                itemId = itemId,
                mediaSourceId = mediaSourceId,
                actionType = actionType,
                positionTicks = positionTicks,
                playMethod = playMethod,
                playSessionId = playSessionId,
                eventTimestampMs = clockMs(),
                createdAtMs = clockMs()
            )
        )
    }

    private fun isServerReachable(): Boolean =
        endpointResolver == null || endpointResolver.getSnapshot(RemoteServiceId.JELLYFIN).state.isReachable
}
