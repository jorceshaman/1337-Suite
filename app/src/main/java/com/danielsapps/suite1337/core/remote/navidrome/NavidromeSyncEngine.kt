package com.danielsapps.suite1337.core.remote.navidrome

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.NavidromeAlbumSyncStateEntity
import com.danielsapps.suite1337.data.local.NavidromeDao
import com.danielsapps.suite1337.data.local.NavidromePendingActionEntity
import com.danielsapps.suite1337.data.local.NavidromePlaylistEntity
import com.danielsapps.suite1337.data.local.NavidromeRadioStationEntity
import com.danielsapps.suite1337.data.local.PlaylistDao
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.danielsapps.suite1337.data.local.PlaylistTrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * ID3 delta sync engine mapping Navidrome / OpenSubsonic artists, albums, songs, genres,
 * playlists, and internet radio stations into Room (`MusicLibraryDao` with
 * `sourceType = navidrome:<serverId>`) while preserving `starred`, `userRating`, `playCount`,
 * `replayGain`, and unflushed offline user overrides.
 */
class NavidromeSyncEngine(
    private val apiClient: NavidromeApiClient,
    private val configRepository: ServerConfigRepository,
    private val musicLibraryDao: MusicLibraryDao,
    private val navidromeDao: NavidromeDao,
    private val offlineCacheManager: NavidromeOfflineCacheManager,
    private val interactionSyncManager: NavidromeInteractionSyncManager,
    private val playlistDao: PlaylistDao? = null,
    private val serverId: String = NavidromeProtocol.DEFAULT_SERVER_ID,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    val sourceType: String = NavidromeUriCodec.sourceTypeFor(serverId)

    suspend fun syncCatalog(forceFullResync: Boolean = false): NavidromeSyncSummary =
        withContext(Dispatchers.IO) {
            apiClient.circuitBreaker.ensurePermitted()
            val cfg = configRepository.getConfig(RemoteServiceId.NAVIDROME)
            val musicFolderId = cfg.navidromeMusicFolderId

            // Flush any pending local scrobbles/stars/ratings first so server reflects latest truth.
            runCatching { interactionSyncManager.flushPendingQueue() }

            // Probe extensions (best-effort) + fetch core ID3 indexes.
            runCatching { apiClient.getOpenSubsonicExtensions(cfg) }
            runCatching { apiClient.getGenres() }
            val artists = apiClient.getArtists(musicFolderId = musicFolderId)
            val albums = fetchAllAlbums(musicFolderId = musicFolderId, artists = artists)

            val prevStatesById = if (forceFullResync) {
                emptyMap()
            } else {
                navidromeDao.getAlbumSyncStates(serverId).associateBy { it.albumId }
            }
            val prevTracksByAlbumBucket = musicLibraryDao.getAllTracksBySource(sourceType)
                .groupBy { it.folderBucketId }

            val upsertedTracks = ArrayList<MusicTrackEntity>()
            val newSyncStates = ArrayList<NavidromeAlbumSyncStateEntity>(albums.size)
            val validTrackUris = HashSet<String>()
            var fetchedAlbums = 0
            val now = clockMs()

            for (album in albums) {
                val fingerprint = album.deltaFingerprint()
                val prevState = prevStatesById[album.id]
                val bucketId = albumBucketId(album.id)
                val cachedTracks = prevTracksByAlbumBucket[bucketId].orEmpty()
                val unchanged = prevState != null &&
                    prevState.fingerprint == fingerprint &&
                    cachedTracks.isNotEmpty() &&
                    (album.songCount <= 0 || cachedTracks.size == album.songCount)

                if (unchanged) {
                    cachedTracks.forEach { validTrackUris += it.trackUri }
                    newSyncStates += prevState
                    continue
                }

                val (_, songs) = apiClient.getAlbum(album.id)
                fetchedAlbums++
                val mapped = songs.map { song ->
                    song.toMusicTrackEntity(
                        serverId = serverId,
                        fallbackAlbum = album
                    )
                }
                mapped.forEach {
                    validTrackUris += it.trackUri
                    upsertedTracks += it
                }
                newSyncStates += NavidromeAlbumSyncStateEntity(
                    serverId = serverId,
                    albumId = album.id,
                    fingerprint = fingerprint,
                    songCount = mapped.size,
                    updatedAtMs = now
                )
            }

            // Preserve unflushed offline favorite/rating overrides against stale server values.
            val pendingMeta = navidromeDao.getPendingMetadataMutations(serverId)
            val pendingFavOverrides = LinkedHashMap<String, Boolean>()
            val pendingRatingOverrides = LinkedHashMap<String, Int>()
            for (action in pendingMeta) {
                if (action.targetType != NavidromePendingActionEntity.TARGET_SONG) continue
                val uri = NavidromeUriCodec.buildTrackUri(serverId, action.targetId)
                when (action.actionType) {
                    NavidromePendingActionEntity.ACTION_STAR -> pendingFavOverrides[uri] = true
                    NavidromePendingActionEntity.ACTION_UNSTAR -> pendingFavOverrides[uri] = false
                    NavidromePendingActionEntity.ACTION_SET_RATING -> pendingRatingOverrides[uri] = action.rating
                }
            }

            musicLibraryDao.syncRemoteNavidromeCatalog(
                sourceType = sourceType,
                upserted = upsertedTracks,
                validTrackUris = if (albums.isNotEmpty() || forceFullResync) validTrackUris else null,
                pendingFavoriteOverrides = pendingFavOverrides,
                pendingRatingOverrides = pendingRatingOverrides
            )

            val currentAlbumIds = albums.mapTo(HashSet()) { it.id }
            val removedAlbumIds = prevStatesById.keys.filter { it !in currentAlbumIds }
            if (removedAlbumIds.isNotEmpty()) {
                navidromeDao.deleteAlbumSyncStatesChunked(serverId, removedAlbumIds)
            }
            if (newSyncStates.isNotEmpty()) {
                navidromeDao.upsertAlbumSyncStatesChunked(newSyncStates)
            }

            val playlistsCount = runCatching { syncPlaylistsInternal() }.getOrDefault(0)
            val radioCount = runCatching { syncRadioStationsInternal() }.getOrDefault(0)
            runCatching { offlineCacheManager.publishQuotaToMonitor() }

            NavidromeSyncSummary(
                artistsCount = artists.size,
                albumsCount = albums.size,
                fetchedAlbumsCount = fetchedAlbums,
                tracksCount = validTrackUris.size,
                playlistsCount = playlistsCount,
                radioStationsCount = radioCount
            )
        }

    suspend fun syncPlaylists(): List<NavidromePlaylistEntity> = withContext(Dispatchers.IO) {
        syncPlaylistsInternal()
        navidromeDao.getPlaylists(serverId)
    }

    suspend fun syncRadioStations(): List<NavidromeRadioStationEntity> = withContext(Dispatchers.IO) {
        syncRadioStationsInternal()
        navidromeDao.getRadioStations(serverId)
    }

    suspend fun clearAllServerData() = withContext(Dispatchers.IO) {
        musicLibraryDao.deleteBySourceType(sourceType)
        navidromeDao.clearAlbumSyncStates(serverId)
        navidromeDao.clearPlaylistsForServer(serverId)
        navidromeDao.clearRadioStationsForServer(serverId)
        navidromeDao.clearPendingForServer(serverId)
        playlistDao?.deleteBySourceFolder("navidrome_playlist:$serverId")
        offlineCacheManager.clearPinnedCache(serverId)
    }

    private suspend fun fetchAllAlbums(
        musicFolderId: Int?,
        artists: List<NavidromeArtist>
    ): List<NavidromeAlbum> {
        val byId = LinkedHashMap<String, NavidromeAlbum>()
        var offset = 0
        val pageSize = 500
        while (offset < 25_000) {
            val page = apiClient.getAlbumList2(
                type = "alphabeticalByName",
                size = pageSize,
                offset = offset,
                musicFolderId = musicFolderId
            )
            if (page.isEmpty()) break
            page.forEach { byId[it.id] = it }
            if (page.size < pageSize) break
            offset += page.size
        }
        if (byId.isEmpty() && artists.isNotEmpty()) {
            for (artist in artists) {
                val (_, artistAlbums) = apiClient.getArtist(artist.id)
                artistAlbums.forEach { byId[it.id] = it }
            }
        }
        return byId.values.toList()
    }

    private suspend fun syncPlaylistsInternal(): Int {
        val remotePlaylists = apiClient.getPlaylists()
        val existingById = navidromeDao.getPlaylists(serverId).associateBy { it.remotePlaylistId }
        val now = clockMs()
        val entities = ArrayList<NavidromePlaylistEntity>(remotePlaylists.size)
        for (pl in remotePlaylists) {
            val prev = existingById[pl.id]
            val songIdsSerialized = if (prev != null && prev.songCount == pl.songCount && prev.songIdsSerialized.isNotBlank()) {
                prev.songIdsSerialized
            } else {
                val details = runCatching { apiClient.getPlaylist(pl.id).second }.getOrDefault(emptyList())
                NavidromeUriCodec.serializeSongIds(details.map { it.id })
            }
            entities += NavidromePlaylistEntity(
                serverId = serverId,
                remotePlaylistId = pl.id,
                name = pl.name,
                comment = pl.comment,
                owner = pl.owner,
                isPublic = pl.isPublic,
                isReadOnlySmartPlaylist = pl.isReadOnlySmartPlaylist || (prev?.isReadOnlySmartPlaylist == true),
                songCount = pl.songCount,
                durationSec = pl.durationSec,
                coverArtId = pl.coverArtId,
                songIdsSerialized = songIdsSerialized,
                updatedAtMs = now
            )
        }
        navidromeDao.clearPlaylistsForServer(serverId)
        if (entities.isNotEmpty()) {
            navidromeDao.upsertPlaylistsChunked(entities)
        }
        val mirrorDao = playlistDao
        if (mirrorDao != null) {
            val sourceTag = "navidrome_playlist:$serverId"
            runCatching { mirrorDao.deleteBySourceFolder(sourceTag) }
            entities.forEach { entity ->
                val songIds = NavidromeUriCodec.deserializeSongIds(entity.songIdsSerialized)
                val trackUris = songIds.map { NavidromeUriCodec.buildTrackUri(serverId, it) }
                val plId = "navidrome:$serverId:${entity.remotePlaylistId}"
                val roomEntity = PlaylistEntity(
                    playlistId = plId,
                    name = entity.name,
                    sourceFolderId = sourceTag,
                    orderedTrackUrisSerialized = "",
                    updatedAtMs = now
                )
                val roomTracks = trackUris.mapIndexed { idx, uri ->
                    PlaylistTrackEntity(
                        playlistId = plId,
                        orderIndex = idx,
                        shuffleIndex = idx,
                        trackUri = uri
                    )
                }
                runCatching { mirrorDao.savePlaylistWithTracks(roomEntity, roomTracks, setAsActiveQueue = false) }
            }
        }
        return entities.size
    }

    private suspend fun syncRadioStationsInternal(): Int {
        val stations = apiClient.getInternetRadioStations()
        val now = clockMs()
        navidromeDao.clearRadioStationsForServer(serverId)
        if (stations.isNotEmpty()) {
            navidromeDao.upsertRadioStationsChunked(
                stations.map { st ->
                    NavidromeRadioStationEntity(
                        serverId = serverId,
                        stationId = st.id,
                        name = st.name,
                        streamUrl = st.streamUrl,
                        homePageUrl = st.homePageUrl,
                        updatedAtMs = now
                    )
                }
            )
        }
        return stations.size
    }

    private fun albumBucketId(albumId: String): String = "navidrome:$serverId:album:$albumId"

    companion object {
        fun NavidromeSong.toMusicTrackEntity(
            serverId: String = NavidromeProtocol.DEFAULT_SERVER_ID,
            fallbackAlbum: NavidromeAlbum? = null
        ): MusicTrackEntity {
            val effectiveAlbumId = albumId ?: fallbackAlbum?.id ?: id
            val effectiveAlbumName = album.ifBlank { fallbackAlbum?.name.orEmpty() }
            val effectiveArtist = artist.ifBlank { fallbackAlbum?.artist.orEmpty() }
            val effectiveAlbumArtist = albumArtist.ifBlank { fallbackAlbum?.artist.orEmpty() }.ifBlank { effectiveArtist }
            val effectiveCoverId = coverArtId ?: fallbackAlbum?.coverArtId
            val artUri = effectiveCoverId?.takeIf { it.isNotBlank() }?.let {
                NavidromeUriCodec.buildCoverUri(serverId, it)
            }
            val fmt = suffix.trim().uppercase(Locale.US)
                .ifBlank { path.substringAfterLast('.', "").uppercase(Locale.US) }
            val mime = contentType.trim().ifBlank {
                when (fmt.lowercase(Locale.US)) {
                    "flac" -> "audio/flac"
                    "opus" -> "audio/opus"
                    "ogg" -> "audio/ogg"
                    "m4a", "mp4", "aac" -> "audio/mp4"
                    "wav" -> "audio/wav"
                    else -> "audio/mpeg"
                }
            }
            return MusicTrackEntity(
                trackUri = NavidromeUriCodec.buildTrackUri(serverId, id),
                mediaStoreId = null,
                title = title,
                artist = effectiveArtist,
                albumArtist = effectiveAlbumArtist,
                album = effectiveAlbumName,
                albumId = null,
                albumArtUri = artUri,
                trackNumber = trackNumber,
                discNumber = discNumber,
                year = if (year > 0) year else (fallbackAlbum?.year ?: 0),
                genre = genre.ifBlank { fallbackAlbum?.genre.orEmpty() },
                durationMs = durationSec.coerceAtLeast(0) * 1000L,
                bitrateKbps = bitRateKbps.coerceAtLeast(0),
                sampleRateHz = samplingRateHz.coerceAtLeast(0),
                format = fmt,
                mimeType = mime,
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                folderBucketId = "navidrome:$serverId:album:$effectiveAlbumId",
                folderBucketName = effectiveAlbumName.ifBlank { "Navidrome" },
                relativePath = path.substringBeforeLast('/', "/Navidrome"),
                isHiddenNomedia = false,
                userRating = userRating.coerceIn(0, 5),
                isFavorite = isStarred,
                playCount = playCount.coerceAtLeast(0),
                skipCount = 0,
                lastPlayedAtMs = 0L,
                dateAddedMs = createdAtMs,
                dateModifiedMs = createdAtMs,
                replayGainTrackDb = replayGainTrackDb,
                replayGainAlbumDb = replayGainAlbumDb,
                sourceType = NavidromeUriCodec.sourceTypeFor(serverId)
            )
        }
    }
}
