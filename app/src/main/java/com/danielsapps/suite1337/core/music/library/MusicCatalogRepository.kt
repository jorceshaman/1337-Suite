package com.danielsapps.suite1337.core.music.library

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeInteractionSyncManager
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeSyncEngine
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class DiscoveredMusicScopeCatalog(
    val folders: List<MusicFolderBucketSummary> = emptyList(),
    val artists: List<String> = emptyList(),
    val albumKeys: List<String> = emptyList()
)

/**
 * Offline-first indexed music catalog repository backed by Room (`MusicLibraryDao`).
 *
 * - Indexes `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` + exotic tracker/MIDI & unlocked `.nomedia`
 *   audio items from [MediaStoreRepository] in one pass while preserving user play/skip/rating ledger.
 * - Supports bounded low-priority header probing (`AudioTagHeaderProbe`) for sample rate & ReplayGain.
 * - Filters strictly via [MusicVisibilityScope] so disabled remote servers, locked `.nomedia` folders,
 *   restricted folders, and hidden artists/albums never appear in any view without touching disk files.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MusicCatalogRepository(
    private val context: Context,
    private val musicLibraryDao: MusicLibraryDao,
    private val mediaStoreRepository: MediaStoreRepository,
    private val settingsPreferences: AppSettingsPreferences,
    private val privacyLockManager: PrivacyLockManager,
    private val configuredRemoteServicesFlow: Flow<Set<RemoteServiceId>>,
    private val syncStorageProviderRegistryProvider: (() -> SyncStorageProviderRegistry)? = null,
    private val navidromeSyncEngineProvider: (() -> NavidromeSyncEngine)? = null,
    private val navidromeInteractionSyncManagerProvider: (() -> NavidromeInteractionSyncManager)? = null
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var headerProbeJob: Job? = null

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    val visibilityScopeFlow: Flow<MusicVisibilityScope> = combine(
        settingsPreferences.settingsFlow,
        privacyLockManager.isUnlocked,
        configuredRemoteServicesFlow
    ) { settings, unlocked, configuredRemotes ->
        val includeHidden = settings.showHiddenFolders &&
            settings.isHiddenFoldersFeatureEnabled &&
            (!settings.requirePrivacyAuth || unlocked)
        MusicVisibilityScope(
            allowedFolderBuckets = settings.musicAllowedFolderBuckets,
            hiddenArtists = settings.musicHiddenArtists,
            hiddenAlbums = settings.musicHiddenAlbums,
            sourceFilter = settings.musicSourceFilter,
            includeHiddenNomedia = includeHidden,
            activeConfiguredRemoteServiceIds = configuredRemotes.mapTo(HashSet()) { it.id }
        )
    }.distinctUntilChanged()

    private val rawTracksFlow: Flow<List<MusicTrackEntity>> =
        visibilityScopeFlow
            .map { it.includeHiddenNomedia }
            .distinctUntilChanged()
            .flatMapLatest { includeHidden ->
                musicLibraryDao.observeAllTracks(includeHiddenNomedia = includeHidden)
            }

    val visibleTracksFlow: Flow<List<MusicTrackEntity>> = combine(
        rawTracksFlow,
        visibilityScopeFlow
    ) { tracks, scope ->
        tracks.filter { scope.matches(it) }
    }.flowOn(Dispatchers.Default)

    val discoveredScopeCatalogFlow: Flow<DiscoveredMusicScopeCatalog> = combine(
        rawTracksFlow,
        visibilityScopeFlow
    ) { tracks, scope ->
        val allowedSources = scope.effectiveAllowedSources()
        val sourceEligible = tracks.filter {
            val lower = it.sourceType.lowercase(Locale.US)
            it.sourceType in allowedSources ||
                lower in allowedSources ||
                (NavidromeUriCodec.isNavidromeSourceType(lower) &&
                    allowedSources.any { s -> s.equals("navidrome", true) })
        }
        val folders = sourceEligible.groupBy { it.folderBucketId.ifBlank { it.relativePath } }
            .entries
            .map { (bucketId, list) ->
                val rep = list.first()
                MusicFolderBucketSummary(
                    bucketId = bucketId,
                    bucketName = rep.folderBucketName.ifBlank { bucketId },
                    relativePath = rep.relativePath,
                    sourceType = rep.sourceType,
                    trackCount = list.size,
                    totalDurationMs = list.sumOf { it.durationMs.coerceAtLeast(0L) },
                    isIncludedInScope = scope.allowedFolderBuckets.isEmpty() || bucketId in scope.allowedFolderBuckets,
                    tracks = emptyList()
                )
            }
            .sortedBy { it.bucketName.lowercase(Locale.ROOT) }
        val artists = sourceEligible.map { it.albumArtist.ifBlank { it.artist } }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedBy { it.lowercase(Locale.ROOT) }
        val albumKeys = sourceEligible.map {
            MusicVisibilityScope.albumKey(it.albumArtist.ifBlank { it.artist }, it.album)
        }.distinct().sortedBy { it.lowercase(Locale.ROOT) }
        DiscoveredMusicScopeCatalog(
            folders = folders,
            artists = artists,
            albumKeys = albumKeys
        )
    }.flowOn(Dispatchers.Default)

    suspend fun refreshLocalCatalog(): Int = withContext(Dispatchers.IO) {
        _isScanning.value = true
        try {
            val unknownArtist = context.getString(R.string.music_unknown_artist)
            val unknownAlbum = context.getString(R.string.music_unknown_album)
            val settings = settingsPreferences.awaitLoadedSettings()
            val favorites = settings.favoriteUris
            val genreByAudioId = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                loadLegacyGenreMap()
            } else {
                emptyMap()
            }

            val scannedByUri = LinkedHashMap<String, MusicTrackEntity>()
            scanMediaStoreAudio(
                unknownArtist = unknownArtist,
                unknownAlbum = unknownAlbum,
                favorites = favorites,
                legacyGenreMap = genreByAudioId,
                outByUri = scannedByUri
            )

            // Merge tracker/MIDI & unlocked .nomedia audio files discovered by MediaStoreRepository.
            val galleryAudio = runCatching { mediaStoreRepository.loadAllVisibleMediaSnapshot() }
                .getOrDefault(emptyList())
                .filter { it.isAudio }
            for (item in galleryAudio) {
                val uriStr = item.uri.toString()
                if (uriStr in scannedByUri) continue
                val cleanTitle = item.displayName.substringBeforeLast('.')
                    .ifBlank { item.displayName }
                scannedByUri[uriStr] = MusicTrackEntity(
                    trackUri = uriStr,
                    mediaStoreId = item.mediaStoreId,
                    title = cleanTitle,
                    artist = item.bucketName.ifBlank { unknownArtist },
                    albumArtist = item.bucketName.ifBlank { unknownArtist },
                    album = item.bucketName.ifBlank { unknownAlbum },
                    durationMs = item.durationMs.coerceAtLeast(0L),
                    format = item.extension.uppercase(Locale.US),
                    mimeType = item.mimeType,
                    sizeBytes = item.sizeBytes,
                    folderBucketId = item.bucketId,
                    folderBucketName = item.bucketName,
                    relativePath = item.relativePath,
                    isHiddenNomedia = item.isHiddenFile,
                    isFavorite = uriStr in favorites,
                    dateAddedMs = item.effectiveDateTakenMs,
                    dateModifiedMs = item.dateModifiedSec * 1000L,
                    sourceType = MusicTrackEntity.SOURCE_LOCAL
                )
            }

            val scannedList = scannedByUri.values.toList()
            musicLibraryDao.syncScannedCatalogPreservingLedger(
                sourceType = MusicTrackEntity.SOURCE_LOCAL,
                scanned = scannedList,
                pruneMissingForSource = true
            )

            scheduleHeaderProbing()
            scannedList.size
        } finally {
            _isScanning.value = false
        }
    }

    suspend fun syncConfiguredRemoteAudio(serviceId: RemoteServiceId): Int = withContext(Dispatchers.IO) {
        if (serviceId == RemoteServiceId.NAVIDROME) {
            val engine = navidromeSyncEngineProvider?.invoke() ?: return@withContext 0
            _isScanning.value = true
            return@withContext try {
                engine.syncCatalog().tracksCount
            } finally {
                _isScanning.value = false
            }
        }
        val registry = syncStorageProviderRegistryProvider?.invoke() ?: return@withContext 0
        val provider = registry.getByService(serviceId) ?: return@withContext 0
        val providerType = explorerProviderFor(serviceId) ?: return@withContext 0
        val mountId = "${serviceId.id}_primary"
        val unknownArtist = context.getString(R.string.music_unknown_artist)
        val unknownAlbum = context.getString(R.string.music_unknown_album)

        _isScanning.value = true
        try {
            val collected = ArrayList<MusicTrackEntity>()
            val queue = ArrayDeque<String>()
            queue.add("/")
            var visitedDirs = 0
            while (queue.isNotEmpty() && visitedDirs < 64 && collected.size < 2_500) {
                val dir = queue.removeFirst()
                visitedDirs++
                val page = runCatching {
                    provider.listChangesOrChildren(
                        SyncListingRequest(parentPathOrId = dir, pageSize = 200, includeHidden = false)
                    )
                }.getOrNull() ?: continue
                for (item in page.items) {
                    if (item.isFolder) {
                        if (visitedDirs + queue.size < 64) {
                            queue.add(item.path)
                        }
                        continue
                    }
                    val ext = item.name.substringAfterLast('.', "").lowercase(Locale.US)
                    val fam = MediaFormatRegistry.fromExtension(ext)?.family
                        ?: MediaFormatRegistry.fromMimeType(item.mimeType)?.family
                    if (fam != MediaFamily.AUDIO && fam != MediaFamily.TRACKER && fam != MediaFamily.MIDI) {
                        continue
                    }
                    val uriStr = RemoteStreamUri.build(providerType, mountId, item.path)
                    val parentFolder = item.path.trimEnd('/').substringBeforeLast('/').ifBlank { "/" }
                    val folderName = parentFolder.substringAfterLast('/').ifBlank { serviceId.displayName }
                    val stem = item.name.substringBeforeLast('.').ifBlank { item.name }
                    collected += MusicTrackEntity(
                        trackUri = uriStr,
                        title = stem,
                        artist = folderName.ifBlank { unknownArtist },
                        albumArtist = folderName.ifBlank { unknownArtist },
                        album = folderName.ifBlank { unknownAlbum },
                        format = ext.uppercase(Locale.US),
                        mimeType = item.mimeType,
                        sizeBytes = item.sizeBytes,
                        folderBucketId = "${serviceId.id}:$parentFolder",
                        folderBucketName = folderName,
                        relativePath = parentFolder,
                        isHiddenNomedia = false,
                        isFavorite = item.isFavorite,
                        dateAddedMs = item.createdAtMs,
                        dateModifiedMs = item.lastModifiedMs,
                        sourceType = serviceId.id
                    )
                }
            }
            musicLibraryDao.syncScannedCatalogPreservingLedger(
                sourceType = serviceId.id,
                scanned = collected,
                pruneMissingForSource = collected.isNotEmpty()
            )
            collected.size
        } finally {
            _isScanning.value = false
        }
    }

    suspend fun setTrackRating(trackUri: String, rating: Int) = withContext(Dispatchers.IO) {
        val clamped = rating.coerceIn(0, 5)
        val parsedNd = NavidromeUriCodec.parseTrackUri(trackUri)
        if (parsedNd != null) {
            val mgr = navidromeInteractionSyncManagerProvider?.invoke()
            if (mgr != null) {
                mgr.setRating(targetId = parsedNd.second, trackUriOrNull = trackUri, rating = clamped)
                return@withContext
            }
        }
        musicLibraryDao.setUserRating(trackUri, clamped)
    }

    suspend fun setAlbumRating(tracks: List<MusicTrackEntity>, rating: Int) = withContext(Dispatchers.IO) {
        val clamped = rating.coerceIn(0, 5)
        musicLibraryDao.setUserRatingForUrisChunked(tracks.map { it.trackUri }, clamped)
        val mgr = navidromeInteractionSyncManagerProvider?.invoke()
        if (mgr != null) {
            tracks.forEach { tr ->
                NavidromeUriCodec.parseTrackUri(tr.trackUri)?.let { (_, songId) ->
                    runCatching { mgr.setRating(songId, tr.trackUri, clamped) }
                }
            }
        }
    }

    suspend fun setTrackFavorite(trackUri: String, isFavorite: Boolean) = withContext(Dispatchers.IO) {
        val parsedNd = NavidromeUriCodec.parseTrackUri(trackUri)
        if (parsedNd != null) {
            val mgr = navidromeInteractionSyncManagerProvider?.invoke()
            if (mgr != null) {
                mgr.setStarred(
                    targetType = com.danielsapps.suite1337.data.local.NavidromePendingActionEntity.TARGET_SONG,
                    targetId = parsedNd.second,
                    trackUriOrNull = trackUri,
                    starred = isFavorite
                )
            } else {
                musicLibraryDao.setFavorite(trackUri, isFavorite)
            }
        } else {
            musicLibraryDao.setFavorite(trackUri, isFavorite)
        }
        val currentlyFav = trackUri in settingsPreferences.settingsState.value.favoriteUris
        if (currentlyFav != isFavorite) {
            runCatching { settingsPreferences.toggleFavoriteUri(trackUri) }
        }
    }

    suspend fun recordPlay(trackUri: String, timestampMs: Long = System.currentTimeMillis()) =
        withContext(Dispatchers.IO) {
            musicLibraryDao.incrementPlayCount(trackUri, timestampMs)
        }

    suspend fun recordManualSkip(trackUri: String) = withContext(Dispatchers.IO) {
        musicLibraryDao.incrementSkipCount(trackUri)
    }

    suspend fun getReplayGainDb(trackUri: String, useAlbumGain: Boolean): Float? =
        withContext(Dispatchers.IO) {
            val row = musicLibraryDao.getLedgerSnapshotsChunked(listOf(trackUri))[trackUri]
            if (useAlbumGain) row?.replayGainAlbumDb ?: row?.replayGainTrackDb else row?.replayGainTrackDb
        }

    private fun scheduleHeaderProbing() {
        headerProbeJob?.cancel()
        headerProbeJob = repoScope.launch {
            val pending = runCatching {
                musicLibraryDao.getTracksNeedingHeaderProbe(
                    sourceType = MusicTrackEntity.SOURCE_LOCAL,
                    limit = 200
                )
            }.getOrDefault(emptyList())
            for (track in pending) {
                runCatching {
                    val uri = Uri.parse(track.trackUri)
                    val probe = context.contentResolver.openInputStream(uri)?.use { stream ->
                        AudioTagHeaderProbe.probeStream(stream, track.format)
                    }
                    if (probe != null && (probe.sampleRateHz > 0 || probe.bitrateKbps > 0 ||
                            probe.replayGainTrackDb != null || probe.replayGainAlbumDb != null)
                    ) {
                        musicLibraryDao.updateAudioProbeFields(
                            trackUri = track.trackUri,
                            bitrateKbps = probe.bitrateKbps,
                            sampleRateHz = probe.sampleRateHz,
                            replayGainTrackDb = probe.replayGainTrackDb,
                            replayGainAlbumDb = probe.replayGainAlbumDb
                        )
                    }
                }
            }
        }
    }

    private fun scanMediaStoreAudio(
        unknownArtist: String,
        unknownAlbum: String,
        favorites: Set<String>,
        legacyGenreMap: Map<Long, String>,
        outByUri: LinkedHashMap<String, MusicTrackEntity>
    ) {
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.DISPLAY_NAME)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM_ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.TRACK)
            add(MediaStore.Audio.Media.YEAR)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.Audio.Media.GENRE)
                add(MediaStore.Audio.Media.BITRATE)
            }
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.MIME_TYPE)
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.BUCKET_ID)
            add(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
            add(MediaStore.Audio.Media.RELATIVE_PATH)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.DATE_MODIFIED)
            add(MediaStore.Audio.Media.DATA)
        }.toTypedArray()

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Audio.Media.ARTIST} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumArtistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST)
                val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                val trackCol = cursor.getColumnIndex(MediaStore.Audio.Media.TRACK)
                val yearCol = cursor.getColumnIndex(MediaStore.Audio.Media.YEAR)
                val genreCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.GENRE)
                } else -1
                val bitrateCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.BITRATE)
                } else -1
                val durCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val bucketIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_ID)
                val bucketNameCol = cursor.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                val relPathCol = cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                val addedCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val modCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)

                val albumArtBase = Uri.parse("content://media/external/audio/albumart")
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val sizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    if (sizeBytes <= 0L) continue
                    val rawPath = if (dataCol >= 0) cursor.getString(dataCol).orEmpty() else ""
                    if (rawPath.isNotBlank() && !File(rawPath).exists()) continue
                    val displayName = cursor.getString(nameCol).orEmpty()
                    val relPath = if (relPathCol >= 0) cursor.getString(relPathCol).orEmpty() else ""
                    val rawTitle = if (titleCol >= 0) cursor.getString(titleCol).orEmpty() else ""
                    val title = rawTitle.takeIf { it.isNotBlank() && it != "<unknown>" }
                        ?: displayName.substringBeforeLast('.').ifBlank { displayName }
                    val rawArtist = if (artistCol >= 0) cursor.getString(artistCol).orEmpty() else ""
                    val artist = rawArtist.takeIf { it.isNotBlank() && it != "<unknown>" } ?: unknownArtist
                    val rawAlbumArtist = if (albumArtistCol >= 0) cursor.getString(albumArtistCol).orEmpty() else ""
                    val albumArtist = rawAlbumArtist.takeIf { it.isNotBlank() && it != "<unknown>" } ?: artist
                    val rawAlbum = if (albumCol >= 0) cursor.getString(albumCol).orEmpty() else ""
                    val album = rawAlbum.takeIf { it.isNotBlank() && it != "<unknown>" } ?: unknownAlbum
                    val albumId = if (albumIdCol >= 0 && !cursor.isNull(albumIdCol)) cursor.getLong(albumIdCol) else null
                    val artUri = albumId?.takeIf { it > 0L }?.let { ContentUris.withAppendedId(albumArtBase, it).toString() }
                    val rawTrackNum = if (trackCol >= 0) cursor.getInt(trackCol) else 0
                    val discNumber = if (rawTrackNum >= 1000) rawTrackNum / 1000 else 1
                    val trackNumber = if (rawTrackNum >= 1000) rawTrackNum % 1000 else rawTrackNum.coerceAtLeast(0)
                    val year = if (yearCol >= 0) cursor.getInt(yearCol).coerceAtLeast(0) else 0
                    val genre = (if (genreCol >= 0) cursor.getString(genreCol).orEmpty() else legacyGenreMap[id].orEmpty()).trim()
                    val durMs = if (durCol >= 0) cursor.getLong(durCol).coerceAtLeast(0L) else 0L
                    val bitrateBps = if (bitrateCol >= 0) cursor.getInt(bitrateCol).coerceAtLeast(0) else 0
                    val bitrateKbps = when {
                        bitrateBps > 0 -> bitrateBps / 1000
                        durMs > 0L -> ((sizeBytes * 8L) / durMs).toInt().coerceAtLeast(0)
                        else -> 0
                    }
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else "audio/*"
                    val ext = displayName.substringAfterLast('.', "")
                        .ifBlank { MediaFormatRegistry.fromMimeType(mime)?.extension.orEmpty() }
                        .uppercase(Locale.US)
                    val bucketId = if (bucketIdCol >= 0) cursor.getString(bucketIdCol).orEmpty() else ""
                    val bucketName = if (bucketNameCol >= 0) cursor.getString(bucketNameCol).orEmpty() else ""
                    val dateAddedMs = (if (addedCol >= 0) cursor.getLong(addedCol) else 0L) * 1000L
                    val dateModMs = (if (modCol >= 0) cursor.getLong(modCol) else 0L) * 1000L
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString()

                    outByUri[contentUri] = MusicTrackEntity(
                        trackUri = contentUri,
                        mediaStoreId = id,
                        title = title,
                        artist = artist,
                        albumArtist = albumArtist,
                        album = album,
                        albumId = albumId,
                        albumArtUri = artUri,
                        trackNumber = trackNumber,
                        discNumber = discNumber,
                        year = year,
                        genre = genre,
                        durationMs = durMs,
                        bitrateKbps = bitrateKbps,
                        sampleRateHz = 0,
                        format = ext,
                        mimeType = mime,
                        sizeBytes = sizeBytes,
                        folderBucketId = bucketId.ifBlank { relPath },
                        folderBucketName = bucketName.ifBlank {
                            relPath.trimEnd('/').substringAfterLast('/').ifBlank { album }
                        },
                        relativePath = relPath,
                        isHiddenNomedia = false,
                        isFavorite = contentUri in favorites,
                        dateAddedMs = dateAddedMs,
                        dateModifiedMs = dateModMs,
                        sourceType = MusicTrackEntity.SOURCE_LOCAL
                    )
                }
            }
        }
    }

    private fun loadLegacyGenreMap(): Map<Long, String> {
        val result = HashMap<Long, String>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME),
                null,
                null,
                null
            )?.use { genresCursor ->
                val gidCol = genresCursor.getColumnIndexOrThrow(MediaStore.Audio.Genres._ID)
                val gNameCol = genresCursor.getColumnIndexOrThrow(MediaStore.Audio.Genres.NAME)
                while (genresCursor.moveToNext()) {
                    val gid = genresCursor.getLong(gidCol)
                    val gName = genresCursor.getString(gNameCol).orEmpty().trim()
                    if (gName.isEmpty()) continue
                    val membersUri = MediaStore.Audio.Genres.Members.getContentUri("external", gid)
                    context.contentResolver.query(
                        membersUri,
                        arrayOf(MediaStore.Audio.Genres.Members.AUDIO_ID),
                        null,
                        null,
                        null
                    )?.use { mc ->
                        val aidCol = mc.getColumnIndexOrThrow(MediaStore.Audio.Genres.Members.AUDIO_ID)
                        while (mc.moveToNext()) {
                            result.putIfAbsent(mc.getLong(aidCol), gName)
                        }
                    }
                }
            }
        }
        return result
    }

    private fun explorerProviderFor(serviceId: RemoteServiceId): ExplorerProviderType? = when (serviceId) {
        RemoteServiceId.SMB -> ExplorerProviderType.SMB
        RemoteServiceId.SFTP -> ExplorerProviderType.SFTP
        RemoteServiceId.FTPS -> ExplorerProviderType.FTPS
        RemoteServiceId.WEBDAV -> ExplorerProviderType.WEBDAV
        RemoteServiceId.NEXTCLOUD -> ExplorerProviderType.NEXTCLOUD
        RemoteServiceId.GOOGLE_DRIVE -> ExplorerProviderType.GOOGLE_DRIVE
        RemoteServiceId.DROPBOX -> ExplorerProviderType.DROPBOX
        RemoteServiceId.ONEDRIVE -> ExplorerProviderType.ONEDRIVE
        RemoteServiceId.BOX -> ExplorerProviderType.BOX
        RemoteServiceId.S3 -> ExplorerProviderType.S3
        else -> null
    }
}
