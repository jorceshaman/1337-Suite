package com.danielsapps.suite1337.core.music.podcasts

import android.content.Context
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.remote.transfer.FileChannelPartSink
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.data.local.PodcastDao
import com.danielsapps.suite1337.data.local.PodcastEpisodeEntity
import com.danielsapps.suite1337.data.local.PodcastPendingSyncActionEntity
import com.danielsapps.suite1337.data.local.PodcastShowEntity
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale

/**
 * Pure-Kotlin helper deciding which downloaded played episodes are eligible for automatic pruning.
 */
object PodcastPrunePolicy {
    fun shouldPrune(
        episode: PodcastEpisodeEntity,
        pruneAfterHours: Int,
        nowMs: Long
    ): Boolean {
        if (episode.downloadStatus != PodcastEpisodeEntity.STATUS_DOWNLOADED) return false
        if (!episode.isPlayed || episode.localFilePath.isBlank()) return false
        return when {
            pruneAfterHours == 0 -> false // Keep forever
            pruneAfterHours < 0 -> true // Immediately after playing
            else -> {
                val referenceMs = episode.completedAtMs.takeIf { it > 0L } ?: episode.lastPlayedAtMs
                referenceMs > 0L && (nowMs - referenceMs) >= pruneAfterHours * 3_600_000L
            }
        }
    }
}

class PodcastRepository(
    context: Context,
    private val podcastDao: PodcastDao,
    private val feedClient: PodcastFeedClient,
    private val progressStore: PlaybackProgressStore,
    private val settingsPreferences: AppSettingsPreferences,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val unifiedTransferRegistry: UnifiedTransferRegistry? = null
) {
    private val appContext = context.applicationContext

    val episodesDir: File
        get() = File(appContext.filesDir, "podcasts").apply { mkdirs() }

    fun observeShows() = podcastDao.observeSubscribedShows()
    fun observeRecentEpisodes(limit: Int = 200) = podcastDao.observeRecentEpisodes(limit)
    fun observeEpisodesForShow(feedUrl: String) = podcastDao.observeEpisodesForShow(feedUrl)
    fun observeDownloadedEpisodes() = podcastDao.observeDownloadedEpisodes()
    fun observePendingSyncCount() = podcastDao.observePendingSyncActionCount()

    suspend fun getShow(feedUrl: String): PodcastShowEntity? = podcastDao.getShow(feedUrl)

    suspend fun subscribeByUrl(feedUrl: String, enqueueSyncAction: Boolean = true): PodcastShowEntity =
        withContext(Dispatchers.IO) {
            val cleanUrl = feedUrl.trim()
            val result = feedClient.fetchFeed(cleanUrl)
            val updated = result as? PodcastFeedFetchResult.Updated
                ?: throw PodcastFeedParseException("Could not load podcast feed.")
            val show = saveParsedFeed(updated.feed, updated.etag, updated.lastModified, isNewSub = true)
            if (enqueueSyncAction) {
                podcastDao.insertPendingSyncAction(
                    PodcastPendingSyncActionEntity(
                        actionKind = PodcastPendingSyncActionEntity.KIND_SUBSCRIBE,
                        feedUrl = show.feedUrl,
                        timestampEpochSec = clockMs() / 1000L,
                        createdAtMs = clockMs()
                    )
                )
            }
            show
        }

    suspend fun unsubscribe(feedUrl: String, enqueueSyncAction: Boolean = true) = withContext(Dispatchers.IO) {
        val episodes = podcastDao.getEpisodesForShow(feedUrl)
        episodes.forEach { ep ->
            if (ep.localFilePath.isNotBlank()) runCatching { File(ep.localFilePath).delete() }
        }
        podcastDao.deleteEpisodesForShow(feedUrl)
        podcastDao.deleteShow(feedUrl)
        if (enqueueSyncAction) {
            podcastDao.insertPendingSyncAction(
                PodcastPendingSyncActionEntity(
                    actionKind = PodcastPendingSyncActionEntity.KIND_UNSUBSCRIBE,
                    feedUrl = feedUrl,
                    timestampEpochSec = clockMs() / 1000L,
                    createdAtMs = clockMs()
                )
            )
        }
    }

    suspend fun refreshShow(feedUrl: String): Boolean = withContext(Dispatchers.IO) {
        val show = podcastDao.getShow(feedUrl) ?: return@withContext false
        when (val result = feedClient.fetchFeed(feedUrl, show.etag, show.lastModifiedHeader)) {
            PodcastFeedFetchResult.NotModified -> {
                podcastDao.updateShowRefreshHeaders(feedUrl, show.etag, show.lastModifiedHeader, clockMs())
                false
            }
            is PodcastFeedFetchResult.Updated -> {
                saveParsedFeed(result.feed, result.etag, result.lastModified, isNewSub = false)
                true
            }
        }
    }

    suspend fun refreshAllShows(isStopped: () -> Boolean = { false }): Int = withContext(Dispatchers.IO) {
        val shows = podcastDao.getSubscribedShows()
        var refreshed = 0
        for (show in shows) {
            if (isStopped()) break
            runCatching {
                refreshShow(show.feedUrl)
                refreshed++
            }
        }
        refreshed
    }

    suspend fun importOpml(inputStream: InputStream): Int = withContext(Dispatchers.IO) {
        val subs = inputStream.use { OpmlCodec.parseOpml(InputStreamReader(it, Charsets.UTF_8)) }
        val existing = podcastDao.getSubscribedShows().map { it.feedUrl }.toSet()
        var imported = 0
        for (sub in subs) {
            if (sub.feedUrl in existing) continue
            val ok = runCatching { subscribeByUrl(sub.feedUrl, enqueueSyncAction = true) }.isSuccess
            if (ok) imported++
        }
        imported
    }

    suspend fun exportOpmlXml(): String = withContext(Dispatchers.IO) {
        OpmlCodec.exportOpml(podcastDao.getSubscribedShows())
    }

    suspend fun updateShowPlaybackPrefs(feedUrl: String, speed: Float, skipSilence: Boolean) {
        podcastDao.updateShowPlaybackPrefs(
            feedUrl = feedUrl,
            speed = speed.coerceIn(PlaybackProgressStore.MIN_SPEED, PlaybackProgressStore.MAX_SPEED),
            skipSilence = skipSilence
        )
    }

    suspend fun updateShowDownloadPrefs(feedUrl: String, autoDownload: Boolean, keepCount: Int) {
        podcastDao.updateShowDownloadPrefs(
            feedUrl = feedUrl,
            autoDownload = autoDownload,
            keepCount = keepCount.coerceIn(1, 50)
        )
    }

    suspend fun downloadEpisode(episode: PodcastEpisodeEntity): File = withContext(Dispatchers.IO) {
        val ext = episode.enclosureUrl.substringBefore('?').substringAfterLast('.', "mp3")
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
            .ifBlank { "mp3" }
            .take(5)
        val finalName = "${episode.episodeId}.$ext"
        val target = File(episodesDir, finalName)
        val part = File(episodesDir, ResumableTransferLedger.hiddenPartFileName(finalName))
        val transferId = "podcast:${episode.episodeId}"
        val ledgerEntity = unifiedTransferRegistry?.ledger?.getOrCreateTransfer(
            explicitTransferId = transferId,
            batchId = episode.feedUrl,
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.AUDIOBOOKS_PODCASTS,
            protocolLabel = "Podcasts",
            title = episode.title,
            sourceUri = episode.enclosureUrl,
            destParentUri = episodesDir.absolutePath,
            destDisplayName = finalName,
            partUriOrToken = part.absolutePath,
            totalBytes = episode.enclosureBytes.coerceAtLeast(0L)
        )
        val offset = if (part.exists()) {
            ResumableTransferLedger.computeSafeResumeOffset(
                ledgerEntity?.confirmedBytes ?: part.length(),
                part.length()
            )
        } else 0L
        unifiedTransferRegistry?.ledger?.markActive(transferId)
        podcastDao.updateEpisodeDownloadState(episode.episodeId, "", offset, PodcastEpisodeEntity.STATUS_DOWNLOADING)
        var written = offset
        var expectedTotal = episode.enclosureBytes.coerceAtLeast(0L)
        var latestEtag = ledgerEntity?.validatorEtag
        val sink = FileChannelPartSink(part, episodesDir)
        try {
            feedClient.downloadEnclosure(
                enclosureUrl = episode.enclosureUrl,
                offsetBytes = offset,
                etagOrLastModified = ledgerEntity?.validatorEtag
            ) { stream, totalHintBytes, isResumed, respEtag ->
                latestEtag = respEtag ?: latestEtag
                if (totalHintBytes > 0L) expectedTotal = totalHintBytes
                written = if (isResumed) offset else 0L
                if (!isResumed && sink.currentLength > 0L) sink.truncate(0L)
                sink.seek(written)
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buf)
                    if (read < 0) break
                    if (read > 0) {
                        sink.write(buf, 0, read)
                        written += read
                        unifiedTransferRegistry?.updateLiveProgress(transferId, written, expectedTotal, attemptStartOffsetBytes = offset, state = ResumableTransferState.ACTIVE)
                        unifiedTransferRegistry?.ledger?.recordContiguousProgress(transferId, written, expectedTotal, part.absolutePath, validatorEtag = latestEtag)
                    }
                }
            }
            val finalPath = sink.commitAtomic(finalName)
            val finalFile = File(finalPath)
            val size = finalFile.length()
            unifiedTransferRegistry?.clearLiveProgress(transferId)
            unifiedTransferRegistry?.ledger?.markCompleted(transferId, size, finalPath)
            podcastDao.updateEpisodeDownloadState(
                episodeId = episode.episodeId,
                localFilePath = finalPath,
                downloadedBytes = size,
                status = PodcastEpisodeEntity.STATUS_DOWNLOADED
            )
            podcastDao.insertPendingSyncAction(
                PodcastPendingSyncActionEntity(
                    actionKind = PodcastPendingSyncActionEntity.KIND_DOWNLOAD,
                    feedUrl = episode.feedUrl,
                    episodeUrl = episode.enclosureUrl,
                    timestampEpochSec = clockMs() / 1000L,
                    createdAtMs = clockMs()
                )
            )
            finalFile
        } catch (ce: CancellationException) {
            sink.sync()
            sink.close()
            unifiedTransferRegistry?.clearLiveProgress(transferId)
            unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(
                transferId, written, expectedTotal, part.absolutePath,
                validatorEtag = latestEtag,
                newState = ResumableTransferState.PAUSED_USER,
                delayReason = TransferDelayReason.PAUSED_BY_USER
            )
            podcastDao.updateEpisodeDownloadState(episode.episodeId, "", written, PodcastEpisodeEntity.STATUS_FAILED)
            throw ce
        } catch (t: Throwable) {
            sink.sync()
            sink.close()
            unifiedTransferRegistry?.clearLiveProgress(transferId)
            val isAuth = UnifiedTransferRegistry.isAuthRejectionError(t)
            unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(
                transferId, written, expectedTotal, part.absolutePath,
                validatorEtag = latestEtag,
                newState = ResumableTransferState.DELAYED,
                delayReason = if (isAuth) TransferDelayReason.AUTH_OR_LOCKOUT_GUARD else TransferDelayReason.CONNECTION_LOST_RETRYING,
                lastError = t.message
            )
            podcastDao.updateEpisodeDownloadState(
                episodeId = episode.episodeId,
                localFilePath = "",
                downloadedBytes = written,
                status = PodcastEpisodeEntity.STATUS_FAILED
            )
            throw t
        }
    }

    suspend fun removeEpisodeDownload(episode: PodcastEpisodeEntity) = withContext(Dispatchers.IO) {
        if (episode.localFilePath.isNotBlank()) runCatching { File(episode.localFilePath).delete() }
        podcastDao.updateEpisodeDownloadState(
            episodeId = episode.episodeId,
            localFilePath = "",
            downloadedBytes = 0L,
            status = PodcastEpisodeEntity.STATUS_NONE
        )
        podcastDao.insertPendingSyncAction(
            PodcastPendingSyncActionEntity(
                actionKind = PodcastPendingSyncActionEntity.KIND_DELETE,
                feedUrl = episode.feedUrl,
                episodeUrl = episode.enclosureUrl,
                timestampEpochSec = clockMs() / 1000L,
                createdAtMs = clockMs()
            )
        )
    }

    suspend fun clearAllDownloadedEpisodes() = withContext(Dispatchers.IO) {
        podcastDao.getDownloadedEpisodes().forEach { ep ->
            runCatching { removeEpisodeDownload(ep) }
        }
        episodesDir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
    }

    suspend fun markEpisodePlayed(episode: PodcastEpisodeEntity, played: Boolean) = withContext(Dispatchers.IO) {
        val now = clockMs()
        val posMs = if (played) episode.durationMs.takeIf { it > 0L } ?: episode.playedPositionMs else 0L
        podcastDao.updateEpisodeProgress(
            episodeId = episode.episodeId,
            positionMs = posMs,
            isPlayed = played,
            lastPlayedAtMs = now,
            completedAtMs = if (played) now else 0L
        )
        podcastDao.insertPendingSyncAction(
            PodcastPendingSyncActionEntity(
                actionKind = if (played) PodcastPendingSyncActionEntity.KIND_PLAY else PodcastPendingSyncActionEntity.KIND_NEW,
                feedUrl = episode.feedUrl,
                episodeUrl = episode.enclosureUrl,
                positionSec = (posMs / 1000L).toInt(),
                totalSec = (episode.durationMs / 1000L).toInt(),
                timestampEpochSec = now / 1000L,
                createdAtMs = now
            )
        )
        if (played) {
            prunePlayedDownloads()
        }
    }

    suspend fun recordEpisodeProgress(episode: PodcastEpisodeEntity, positionMs: Long, durationMs: Long) =
        withContext(Dispatchers.IO) {
            val now = clockMs()
            val effDur = durationMs.takeIf { it > 0L } ?: episode.durationMs
            val isPlayed = effDur > 0L && positionMs >= (effDur * 0.92f).toLong()
            podcastDao.updateEpisodeProgress(
                episodeId = episode.episodeId,
                positionMs = positionMs.coerceAtLeast(0L),
                isPlayed = isPlayed || episode.isPlayed,
                lastPlayedAtMs = now,
                completedAtMs = if (isPlayed) (episode.completedAtMs.takeIf { it > 0L } ?: now) else episode.completedAtMs
            )
            val show = podcastDao.getShow(episode.feedUrl)
            progressStore.saveProgress(
                mediaUri = episode.localFilePath.takeIf { it.isNotBlank() && File(it).isFile }
                    ?.let { "file://$it" } ?: episode.enclosureUrl,
                bucketId = "podcast:${episode.feedUrl}",
                title = episode.title,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = effDur,
                playbackSpeed = show?.playbackSpeed ?: 1.0f,
                isAudiobookMode = true,
                markPausedNow = true,
                nowEpochMs = now
            )
            podcastDao.insertPendingSyncAction(
                PodcastPendingSyncActionEntity(
                    actionKind = PodcastPendingSyncActionEntity.KIND_PLAY,
                    feedUrl = episode.feedUrl,
                    episodeUrl = episode.enclosureUrl,
                    positionSec = (positionMs / 1000L).toInt().coerceAtLeast(0),
                    totalSec = (effDur / 1000L).toInt().coerceAtLeast(0),
                    timestampEpochSec = now / 1000L,
                    createdAtMs = now
                )
            )
        }

    suspend fun loadEpisodeChapters(episode: PodcastEpisodeEntity): List<PodcastChapter> =
        withContext(Dispatchers.IO) {
            val cached = PodcastIdSupport.deserializeChapters(episode.inlineChaptersJson)
            if (cached.isNotEmpty()) return@withContext cached
            if (episode.chaptersUrl.isBlank()) return@withContext emptyList()
            val fetched = runCatching {
                feedClient.fetchChaptersJson(episode.chaptersUrl, episode.durationMs)
            }.getOrDefault(emptyList())
            if (fetched.isNotEmpty()) {
                podcastDao.updateEpisodeChaptersJson(
                    episode.episodeId,
                    PodcastIdSupport.serializeChapters(fetched)
                )
            }
            fetched
        }

    suspend fun loadEpisodeTranscript(episode: PodcastEpisodeEntity): List<PodcastTranscriptCue> =
        withContext(Dispatchers.IO) {
            val refs = PodcastIdSupport.deserializeTranscripts(episode.transcriptsJson)
            val preferred = refs.firstOrNull { "json" in it.type.lowercase() }
                ?: refs.firstOrNull { "vtt" in it.type.lowercase() }
                ?: refs.firstOrNull { "srt" in it.type.lowercase() }
                ?: refs.firstOrNull()
                ?: return@withContext emptyList()
            runCatching { feedClient.fetchTranscript(preferred) }.getOrDefault(emptyList())
        }

    suspend fun autoDownloadNewEpisodes(isStopped: () -> Boolean = { false }): Int = withContext(Dispatchers.IO) {
        val shows = podcastDao.getSubscribedShows().filter { it.autoDownloadNew }
        var count = 0
        for (show in shows) {
            if (isStopped()) break
            val candidates = podcastDao.getEpisodesForShow(show.feedUrl)
                .filter { !it.isPlayed && it.downloadStatus == PodcastEpisodeEntity.STATUS_NONE }
                .take(show.keepEpisodeCount.coerceIn(1, 50))
            for (ep in candidates) {
                if (isStopped()) break
                if (runCatching { downloadEpisode(ep) }.isSuccess) count++
            }
        }
        count
    }

    suspend fun prunePlayedDownloads(): Int = withContext(Dispatchers.IO) {
        val pruneHours = settingsPreferences.awaitLoadedSettings().podcastPrunePlayedAfterHours
        val now = clockMs()
        val downloaded = podcastDao.getDownloadedEpisodes()
        var pruned = 0
        for (ep in downloaded) {
            if (PodcastPrunePolicy.shouldPrune(ep, pruneHours, now)) {
                runCatching { File(ep.localFilePath).delete() }
                podcastDao.updateEpisodeDownloadState(ep.episodeId, "", 0L, PodcastEpisodeEntity.STATUS_NONE)
                pruned++
            }
        }
        pruned
    }

    private suspend fun saveParsedFeed(
        parsed: ParsedPodcastFeed,
        etag: String,
        lastModified: String,
        isNewSub: Boolean
    ): PodcastShowEntity {
        val existingShow = podcastDao.getShow(parsed.feedUrl)
        val now = clockMs()
        val show = PodcastShowEntity(
            feedUrl = parsed.feedUrl,
            title = parsed.title,
            author = parsed.author,
            description = parsed.description,
            artworkUrl = parsed.artworkUrl,
            websiteUrl = parsed.websiteUrl,
            podcastGuid = parsed.podcastGuid,
            etag = etag,
            lastModifiedHeader = lastModified,
            playbackSpeed = existingShow?.playbackSpeed ?: 1.0f,
            skipSilence = existingShow?.skipSilence ?: false,
            autoDownloadNew = existingShow?.autoDownloadNew ?: false,
            keepEpisodeCount = existingShow?.keepEpisodeCount ?: 5,
            isSubscribed = true,
            subscribedAtMs = if (isNewSub) now else existingShow?.subscribedAtMs ?: now,
            lastRefreshedAtMs = now
        )
        podcastDao.upsertShow(show)

        val limited = parsed.episodes.take(MAX_EPISODES_PER_FEED)
        val existingMap = podcastDao.getEpisodesByIdsChunked(limited.map { it.episodeId })
        val merged = limited.map { ep ->
            val prev = existingMap[ep.episodeId]
            PodcastEpisodeEntity(
                episodeId = ep.episodeId,
                feedUrl = ep.feedUrl,
                guid = ep.guid,
                title = ep.title,
                author = ep.author,
                pubDateMs = ep.pubDateMs,
                durationMs = ep.durationMs,
                enclosureUrl = ep.enclosureUrl,
                enclosureMimeType = ep.enclosureMimeType,
                enclosureBytes = ep.enclosureBytes,
                artworkUrl = ep.artworkUrl,
                showNotesText = ep.showNotesText,
                seasonNumber = ep.seasonNumber,
                episodeNumber = ep.episodeNumber,
                chaptersUrl = ep.chaptersUrl,
                chaptersType = ep.chaptersType,
                inlineChaptersJson = if (ep.inlineChapters.isNotEmpty()) {
                    PodcastIdSupport.serializeChapters(ep.inlineChapters)
                } else prev?.inlineChaptersJson ?: "[]",
                transcriptsJson = PodcastIdSupport.serializeTranscripts(ep.transcripts),
                playedPositionMs = prev?.playedPositionMs ?: 0L,
                isPlayed = prev?.isPlayed ?: false,
                lastPlayedAtMs = prev?.lastPlayedAtMs ?: 0L,
                completedAtMs = prev?.completedAtMs ?: 0L,
                localFilePath = prev?.localFilePath.orEmpty(),
                downloadedBytes = prev?.downloadedBytes ?: 0L,
                downloadStatus = prev?.downloadStatus ?: PodcastEpisodeEntity.STATUS_NONE
            )
        }
        if (merged.isNotEmpty()) {
            podcastDao.upsertEpisodesChunked(merged)
        }
        return show
    }

    companion object {
        const val MAX_EPISODES_PER_FEED = 200
    }
}
