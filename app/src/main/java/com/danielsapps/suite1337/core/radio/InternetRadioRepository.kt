package com.danielsapps.suite1337.core.radio

import com.danielsapps.suite1337.data.local.InternetRadioDao
import com.danielsapps.suite1337.data.local.NavidromeDao
import com.danielsapps.suite1337.data.local.NavidromeRadioStationEntity
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Unified repository merging:
 * - Saved Room `RadioStationEntity` stations (RadioBrowser, Custom URLs, Imported playlists)
 * - Synced OpenSubsonic `NavidromeRadioStationEntity` stations (when Navidrome is active)
 * - Deduplicated live `RadioSongHistoryEntity` tracking of ICY `StreamTitle` & HLS ID3 changes
 */
class InternetRadioRepository(
    private val radioDao: InternetRadioDao,
    private val radioBrowserClient: RadioBrowserClient,
    private val navidromeDao: NavidromeDao? = null,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val lastVotedByUuid = ConcurrentHashMap<String, Long>()
    fun observeUnifiedStations(
        includeSubsonicServerId: String? = null
    ): Flow<List<RadioStationEntity>> {
        val localFlow = radioDao.observeAllStations()
        val subsonicFlow = if (navidromeDao != null && !includeSubsonicServerId.isNullOrBlank()) {
            navidromeDao.observeRadioStations(includeSubsonicServerId)
        } else {
            flowOf(emptyList())
        }
        return combine(localFlow, subsonicFlow) { local, subsonic ->
            val byUrl = LinkedHashMap<String, RadioStationEntity>()
            local.forEach { byUrl[it.streamUrl.trim().lowercase()] = it }
            subsonic.forEach { s ->
                val key = s.streamUrl.trim().lowercase()
                if (key.isNotEmpty() && key !in byUrl) {
                    byUrl[key] = s.toRadioStationEntity()
                }
            }
            byUrl.values.toList()
        }
    }

    fun observeSongHistory(limit: Int = 500): Flow<List<RadioSongHistoryEntity>> =
        radioDao.observeSongHistory(limit)

    suspend fun saveStation(station: RadioStationEntity) = withContext(Dispatchers.IO) {
        radioDao.upsertStation(station)
    }

    suspend fun saveFromCatalog(
        dto: RadioBrowserStationDto,
        folderName: String = "",
        isFavorite: Boolean = true,
        eqPresetId: String? = null
    ): RadioStationEntity = withContext(Dispatchers.IO) {
        val entity = dto.toEntity(folderName = folderName, isFavorite = isFavorite, eqPresetId = eqPresetId, nowMs = clockMs())
        radioDao.upsertStation(entity)
        entity
    }

    suspend fun addCustomStation(
        name: String,
        streamUrl: String,
        folderName: String = "",
        faviconUrl: String = "",
        eqPresetId: String? = null
    ): RadioStationEntity = withContext(Dispatchers.IO) {
        val cleanUrl = streamUrl.trim()
        require(RadioPlaylistCodec.isHttpOrHttpsUrl(cleanUrl)) { "Stream URL must start with http:// or https://" }
        val entity = RadioStationEntity(
            stationId = RadioIdSupport.customStationId(cleanUrl),
            name = name.trim().ifBlank { cleanUrl },
            streamUrl = cleanUrl,
            resolvedStreamUrl = cleanUrl,
            faviconUrl = faviconUrl.trim(),
            isHls = RadioPlaylistCodec.looksLikeHlsUrl(cleanUrl),
            sourceType = RadioStationEntity.SOURCE_CUSTOM,
            folderName = folderName.trim(),
            isFavorite = true,
            eqPresetId = eqPresetId,
            addedAtMs = clockMs()
        )
        radioDao.upsertStation(entity)
        entity
    }

    suspend fun toggleFavorite(station: RadioStationEntity) = withContext(Dispatchers.IO) {
        val existing = radioDao.getStationById(station.stationId)
        if (existing != null) {
            radioDao.setStationFavorite(existing.stationId, !existing.isFavorite)
        } else {
            radioDao.upsertStation(station.copy(isFavorite = true, addedAtMs = clockMs()))
        }
    }

    suspend fun updateFolder(stationId: String, folderName: String) = withContext(Dispatchers.IO) {
        radioDao.setStationFolder(stationId, folderName.trim())
    }

    suspend fun updateEqPreset(stationId: String, eqPresetId: String?) = withContext(Dispatchers.IO) {
        radioDao.setStationEqPreset(stationId, eqPresetId?.takeIf { it.isNotBlank() })
    }

    suspend fun deleteStation(stationId: String) = withContext(Dispatchers.IO) {
        radioDao.deleteStation(stationId)
    }

    suspend fun setUserRating(station: RadioStationEntity, rating: Int): RadioStationEntity =
        withContext(Dispatchers.IO) {
            val clamped = rating.coerceIn(0, 5)
            val existing = radioDao.getStationById(station.stationId)
            if (existing != null) {
                radioDao.setStationUserRating(existing.stationId, clamped)
                existing.copy(userRating = clamped)
            } else {
                val created = station.copy(
                    userRating = clamped,
                    addedAtMs = if (station.addedAtMs > 0L) station.addedAtMs else clockMs()
                )
                radioDao.upsertStation(created)
                created
            }
        }

    fun getRemainingUpvoteCooldownMs(stationUuid: String, savedLastVotedAtMs: Long = 0L): Long {
        val clean = stationUuid.trim()
        val memLast = if (clean.isEmpty()) 0L else lastVotedByUuid[clean] ?: 0L
        return RadioUpvoteCooldownPolicy.remainingCooldownMs(maxOf(memLast, savedLastVotedAtMs), clockMs())
    }

    suspend fun upvoteStation(
        stationUuid: String,
        stationFallback: RadioStationEntity? = null
    ): RadioUpvoteResult = withContext(Dispatchers.IO) {
        val cleanUuid = stationUuid.trim()
        if (cleanUuid.isEmpty()) {
            return@withContext RadioUpvoteResult.Failed("Missing station UUID")
        }
        val existing = radioDao.getStationByUuid(cleanUuid)
            ?: stationFallback?.let { radioDao.getStationById(it.stationId) }
        val lastKnownVote = maxOf(
            lastVotedByUuid[cleanUuid] ?: 0L,
            existing?.lastVotedAtMs ?: 0L,
            stationFallback?.lastVotedAtMs ?: 0L
        )
        val now = clockMs()
        val remaining = RadioUpvoteCooldownPolicy.remainingCooldownMs(lastKnownVote, now)
        if (remaining > 0L) {
            return@withContext RadioUpvoteResult.Cooldown(remaining)
        }
        val response = runCatching { radioBrowserClient.voteForStation(cleanUuid) }
            .getOrElse { err ->
                return@withContext RadioUpvoteResult.Failed(err.message ?: "Network error")
            }
        if (!response.ok) {
            return@withContext RadioUpvoteResult.Failed(response.message.ifBlank { "Vote rejected" })
        }
        lastVotedByUuid[cleanUuid] = now
        if (existing != null) {
            radioDao.recordStationUpvote(existing.stationId, now)
        }
        RadioUpvoteResult.Success(stationUuid = cleanUuid, votedAtMs = now)
    }

    suspend fun importPlaylistContent(rawContent: String, extensionHint: String): Int =
        withContext(Dispatchers.IO) {
            val imported = RadioPlaylistCodec.importStations(rawContent, extensionHint, nowMs = clockMs())
            if (imported.isNotEmpty()) {
                radioDao.upsertStationsChunked(imported)
            }
            imported.size
        }

    suspend fun exportAllStations(formatExt: String): String = withContext(Dispatchers.IO) {
        RadioPlaylistCodec.exportStations(radioDao.getAllStations(), formatExt)
    }

    /**
     * Resolves nested `.pls`/`.m3u`/`.asx` redirects (1–2 levels) and posts `/json/url/{uuid}`
     * click count when tuning a RadioBrowser station.
     */
    suspend fun resolveForPlayback(station: RadioStationEntity): UnwrappedRadioStream =
        withContext(Dispatchers.IO) {
            if (station.stationUuid.isNotBlank()) {
                runCatching { radioBrowserClient.reportStationClick(station.stationUuid) }
            }
            val unwrapped = radioBrowserClient.unwrapPlayableStreamUrl(station.streamUrl, maxDepth = 2)
            val existing = radioDao.getStationById(station.stationId)
            if (existing != null) {
                val now = clockMs()
                radioDao.upsertStation(
                    existing.copy(
                        resolvedStreamUrl = unwrapped.playableUrl,
                        isHls = unwrapped.isHls,
                        lastPlayedAtMs = now,
                        localPlayCount = existing.localPlayCount + 1
                    )
                )
            }
            unwrapped
        }

    suspend fun logTrackChange(
        stationId: String,
        stationName: String,
        parsed: ParsedIcyTrack,
        artworkUrl: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        val latest = radioDao.getLatestSongForStation(stationId)
        if (latest != null && latest.rawStreamTitle.equals(parsed.rawStreamTitle, ignoreCase = true)) {
            return@withContext false
        }
        val now = clockMs()
        radioDao.insertSongHistory(
            RadioSongHistoryEntity(
                stationId = stationId,
                stationName = stationName,
                rawStreamTitle = parsed.rawStreamTitle,
                artist = parsed.artist,
                title = parsed.title,
                artworkUrl = artworkUrl,
                sourceKind = parsed.sourceKind,
                loggedAtMs = now
            )
        )
        if (radioDao.getStationById(stationId) != null) {
            radioDao.updateStationPlaybackMeta(stationId, parsed.rawStreamTitle, now)
        }
        runCatching { radioDao.trimSongHistory(MAX_HISTORY_ROWS) }
        true
    }

    suspend fun deleteHistoryEntry(id: Long) = withContext(Dispatchers.IO) {
        radioDao.deleteSongHistoryEntry(id)
    }

    suspend fun clearHistory() = withContext(Dispatchers.IO) {
        radioDao.clearSongHistory()
    }

    private fun NavidromeRadioStationEntity.toRadioStationEntity(): RadioStationEntity =
        RadioStationEntity(
            stationId = RadioIdSupport.subsonicStationId(serverId, stationId),
            name = name.ifBlank { streamUrl },
            streamUrl = streamUrl,
            resolvedStreamUrl = streamUrl,
            homepageUrl = homePageUrl,
            isHls = RadioPlaylistCodec.looksLikeHlsUrl(streamUrl),
            sourceType = RadioStationEntity.SOURCE_SUBSONIC,
            folderName = "OpenSubsonic",
            isFavorite = false,
            addedAtMs = updatedAtMs
        )

    companion object {
        private const val MAX_HISTORY_ROWS = 2_000
    }
}
