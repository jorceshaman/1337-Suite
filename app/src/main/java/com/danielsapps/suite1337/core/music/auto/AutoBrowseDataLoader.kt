package com.danielsapps.suite1337.core.music.auto

import android.content.Context
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.music.smartplaylist.BuiltInSmartPlaylists
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistJsonCodec
import com.danielsapps.suite1337.core.music.smartplaylist.SmartPlaylistSqlBuilder
import com.danielsapps.suite1337.core.music.library.MusicVisibilityScope
import com.danielsapps.suite1337.core.radio.RadioSearchFilter
import com.danielsapps.suite1337.core.radio.RadioTopListKind
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfProtocol
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinUriCodec
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.AudiobookshelfPinnedBookEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Loads [AutoBrowseCatalogSnapshot] on `Dispatchers.IO` with fast offline-first responsiveness:
 * local MediaStore/Room queries complete in `< 1.5s`, and every optional remote lookup
 * (*Jellyfin*, *SMB*, *Audiobookshelf*, *RadioBrowser*) is strictly bounded to `1.5s` with
 * immediate cached Room / snapshot fallback.
 */
object AutoBrowseDataLoader {

    const val LOCAL_SCAN_TIMEOUT_MS = 1_100L
    const val REMOTE_LOOKUP_TIMEOUT_MS = 1_500L

    suspend fun loadSnapshot(
        context: Context,
        container: AppContainer,
        settings: AppSettings,
        isPrivacyUnlocked: Boolean,
        unlockedVaultIds: Set<String>
    ): AutoBrowseCatalogSnapshot = withContext(Dispatchers.IO) {
        val includeHiddenInQueries = CarDashboardPrivacyGuard.isHiddenPermittedInCar(settings, isPrivacyUnlocked)
        val configuredRemotes = container.configuredRemoteServicesFlow.value
        val activeQueue = runCatching { container.playlistStore.getActiveQueue() }.getOrNull()

        val tracks = if (AutoBrowseTreeEngine.isMusicTabVisible(settings) || AutoBrowseTreeEngine.isBooksPodcastsTabVisible(settings)) {
            runCatching {
                container.appDatabase.musicLibraryDao()
                    .observeAllTracks(includeHiddenNomedia = includeHiddenInQueries)
                    .first()
            }.getOrDefault(emptyList())
        } else emptyList()

        val scope = MusicVisibilityScope(
            allowedFolderBuckets = settings.musicAllowedFolderBuckets,
            hiddenArtists = settings.musicHiddenArtists,
            hiddenAlbums = settings.musicHiddenAlbums,
            sourceFilter = settings.musicSourceFilter,
            includeHiddenNomedia = includeHiddenInQueries,
            activeConfiguredRemoteServiceIds = configuredRemotes.mapTo(HashSet()) { it.id }
        )

        val smartPlaylists = if (settings.isFeatureVisible(AppFeature.SMART_PLAYLISTS)) {
            val custom = runCatching { container.appDatabase.musicLibraryDao().getCustomSmartPlaylists() }.getOrDefault(emptyList())
            val specs = BuiltInSmartPlaylists.all + custom.mapNotNull {
                runCatching { SmartPlaylistJsonCodec.decode(it.specJson, it.playlistId, it.name) }.getOrNull()
            }
            specs.map { spec ->
                val built = SmartPlaylistSqlBuilder.build(spec, scope)
                val rows = runCatching {
                    container.appDatabase.musicLibraryDao().queryTracksByRawQuery(built.toRoomQuery())
                }.getOrDefault(emptyList())
                AutoPlaylistSummary(
                    playlistId = spec.id,
                    name = spec.builtInTitleRes?.let { context.getString(it) } ?: spec.name,
                    trackUris = SmartPlaylistSqlBuilder.applyPostFiltersAndCaps(rows, built).map { it.trackUri },
                    isSmartPlaylist = true
                )
            }
        } else emptyList()

        val userPlaylists = runCatching { container.playlistStore.observeAllPlaylists().first() }
            .getOrDefault(emptyList())
            .map { AutoPlaylistSummary(it.playlistId, it.name, it.orderedTrackUris, isSmartPlaylist = false) }

        val progressEntries = runCatching {
            container.appDatabase.playbackProgressDao().observeAll().first()
        }.getOrDefault(emptyList())

        val localVideos = if (AutoBrowseTreeEngine.isVideosTabVisible(settings)) {
            val liveItems = withTimeoutOrNull(LOCAL_SCAN_TIMEOUT_MS) {
                runCatching { container.mediaStoreRepository.observeAllMedia().first() }.getOrNull()
            }.orEmpty()
            liveItems.filter { it.isVideo || MediaFormatRegistry.fromExtension(it.extension)?.family == com.danielsapps.suite1337.core.media.MediaFamily.VIDEO }
                .map { it.toAutoVideoEntry(settings.favoriteUris) }
        } else emptyList()

        val jellyfinVideos = if (AutoBrowseTreeEngine.isVideosTabVisible(settings) &&
            settings.isFeatureVisible(AppFeature.JELLYFIN_VIDEO_TV) &&
            RemoteServiceId.JELLYFIN in configuredRemotes
        ) {
            loadJellyfinVideosWithFallback(container)
        } else emptyList()

        val smbFolders = if (AutoBrowseTreeEngine.isVideosTabVisible(settings) &&
            settings.isFeatureVisible(AppFeature.IMMICH_SMB_MEDIA)
        ) {
            loadSmbVideoFoldersWithFallback(container)
        } else emptyList()

        val timelines = if (AutoBrowseTreeEngine.isBooksPodcastsTabVisible(settings)) {
            runCatching { container.appDatabase.audiobookDao().getAllTimelines() }.getOrDefault(emptyList())
        } else emptyList()

        val podcastShows = if (settings.isFeatureVisible(AppFeature.PODCASTS)) {
            runCatching { container.appDatabase.podcastDao().getSubscribedShows() }.getOrDefault(emptyList())
        } else emptyList()

        val podcastEpisodes = if (settings.isFeatureVisible(AppFeature.PODCASTS)) {
            runCatching { container.appDatabase.podcastDao().observeRecentEpisodes(120).first() }.getOrDefault(emptyList())
        } else emptyList()

        val absBooks = if (settings.isFeatureVisible(AppFeature.AUDIOBOOKSHELF) &&
            RemoteServiceId.AUDIOBOOKSHELF in configuredRemotes
        ) {
            val absDao = container.appDatabase.audiobookshelfDao()
            val pinnedDefault = runCatching { absDao.getAllPinnedBooks(AudiobookshelfProtocol.DEFAULT_SERVER_ID) }
                .getOrDefault(emptyList())
            val pinnedService = runCatching { absDao.getAllPinnedBooks(RemoteServiceId.AUDIOBOOKSHELF.id) }
                .getOrDefault(emptyList())
            val remoteInProgress = withTimeoutOrNull(REMOTE_LOOKUP_TIMEOUT_MS) {
                runCatching { container.audiobookshelfApiClient.fetchItemsInProgress() }.getOrNull()
            }.orEmpty().map { item ->
                AudiobookshelfPinnedBookEntity(
                    serverId = AudiobookshelfProtocol.DEFAULT_SERVER_ID,
                    itemId = item.id,
                    libraryId = item.libraryId,
                    title = item.title,
                    subtitle = item.subtitle,
                    authorName = item.authorName,
                    narratorName = item.narratorName,
                    seriesName = item.seriesName,
                    seriesSequence = item.seriesSequence,
                    description = item.description,
                    durationMs = item.effectiveDurationMs,
                    sizeBytes = item.sizeBytes,
                    localDirPath = "",
                    resumePositionMs = item.progress?.currentTimeMs ?: 0L,
                    isFinished = item.progress?.isFinished ?: false,
                    updatedAtMs = item.progress?.lastUpdateMs ?: item.addedAtMs
                )
            }
            (pinnedDefault + pinnedService + remoteInProgress).distinctBy { it.itemId }
        } else emptyList()

        val savedRadio = if (AutoBrowseTreeEngine.isLiveRadioTabVisible(settings)) {
            runCatching { container.appDatabase.internetRadioDao().getAllStations() }.getOrDefault(emptyList())
        } else emptyList()

        val topCountryRadio = if (AutoBrowseTreeEngine.isLiveRadioTabVisible(settings)) {
            loadTopRadioWithFallback(container, savedRadio)
        } else emptyList()

        val privateDirs = buildSet {
            add(context.filesDir.absolutePath)
            add(context.cacheDir.absolutePath)
            context.noBackupFilesDir?.absolutePath?.let(::add)
        }

        AutoBrowseCatalogSnapshot(
            activeQueue = activeQueue,
            musicTracks = tracks,
            smartPlaylists = smartPlaylists,
            userPlaylists = userPlaylists,
            localVideos = localVideos,
            progressEntries = progressEntries,
            jellyfinVideos = jellyfinVideos,
            smbVideoFolders = smbFolders,
            audiobookTimelines = timelines,
            podcastShows = podcastShows,
            podcastEpisodes = podcastEpisodes,
            absBooks = absBooks,
            radioStations = savedRadio,
            radioTopCountryStations = topCountryRadio,
            configuredRemoteServices = configuredRemotes,
            privateDirPaths = privateDirs
        )
    }

    private suspend fun loadJellyfinVideosWithFallback(container: AppContainer): List<AutoVideoEntry> {
        val remote = withTimeoutOrNull(REMOTE_LOOKUP_TIMEOUT_MS) {
            runCatching {
                val cw = container.jellyfinApiClient.getContinueWatching(limit = 20)
                val recent = container.jellyfinApiClient.getItems(
                    includeItemTypes = "Movie,Episode,Video",
                    recursive = true,
                    sortBy = "DateCreated",
                    sortOrder = "Descending",
                    limit = 20
                )
                (cw + recent).distinctBy { it.id }.map { item ->
                    AutoVideoEntry(
                        uri = JellyfinUriCodec.buildVideoUri(itemId = item.id),
                        title = item.name,
                        bucketId = "jellyfin:default",
                        bucketName = item.seriesName.ifBlank { "Jellyfin" },
                        extension = "mp4",
                        durationMs = item.runTimeTicks / 10_000L,
                        isLanItem = true,
                        artworkUri = JellyfinUriCodec.buildItemImageUri(item.id, tag = item.primaryImageTag),
                        savedPositionMs = item.playbackPositionTicks / 10_000L,
                        updatedAtMs = if (item.playbackPositionTicks > 0L) System.currentTimeMillis() else 0L
                    )
                }
            }.getOrNull()
        }
        if (!remote.isNullOrEmpty()) return remote

        return runCatching {
            container.appDatabase.jellyfinDao().getAllPinnedItems("default").map { p ->
                AutoVideoEntry(
                    uri = JellyfinUriCodec.buildVideoUri(itemId = p.itemId, mediaSourceId = p.mediaSourceId),
                    title = p.title,
                    bucketId = "jellyfin:${p.serverId}",
                    bucketName = p.seriesName.ifBlank { "Jellyfin" },
                    extension = p.container.ifBlank { "mp4" },
                    durationMs = p.durationTicks / 10_000L,
                    isLanItem = true,
                    artworkUri = JellyfinUriCodec.buildItemImageUri(p.itemId, tag = p.imageTag),
                    savedPositionMs = p.resumePositionTicks / 10_000L,
                    updatedAtMs = p.lastAccessedAtMs
                )
            }
        }.getOrDefault(emptyList())
    }

    private suspend fun loadSmbVideoFoldersWithFallback(container: AppContainer): List<AutoSmbVideoFolder> {
        val regs = runCatching {
            container.appDatabase.includedNetworkGalleryFolderDao().getAll()
                .filter { it.protocolLabel.equals("SMB", ignoreCase = true) }
        }.getOrDefault(emptyList())
        if (regs.isEmpty()) return emptyList()

        return regs.map { reg ->
            val cachedVideos = withTimeoutOrNull(REMOTE_LOOKUP_TIMEOUT_MS) {
                runCatching {
                    val fs = container.mountRegistry.getFileSystem(reg.mountId) ?: return@runCatching emptyList()
                    val listing = fs.listDirectory(reg.remotePath, includeHidden = false)
                    listing.filter { node ->
                        !node.isDirectory && MediaFormatRegistry.fromExtension(node.name.substringAfterLast('.', ""))?.family == com.danielsapps.suite1337.core.media.MediaFamily.VIDEO
                    }.take(40).map { node ->
                        val uriStr = RemoteStreamUri.build(node.providerType, reg.mountId, node.path)
                        AutoVideoEntry(
                            uri = uriStr,
                            title = node.name,
                            bucketId = "lan:${reg.folderId}",
                            bucketName = reg.customDisplayName,
                            relativePath = node.path,
                            extension = node.name.substringAfterLast('.', "mp4").lowercase(Locale.US),
                            dateModifiedSec = node.lastModifiedMs / 1000L,
                            isLanItem = true,
                            isLanTiedToHidden = reg.tieToHiddenToggle
                        )
                    }
                }.getOrDefault(emptyList())
            }.orEmpty()
            AutoSmbVideoFolder(
                folderId = reg.folderId,
                mountId = reg.mountId,
                remotePath = reg.remotePath,
                displayName = reg.customDisplayName,
                serverDisplayName = reg.serverDisplayName.ifBlank { reg.protocolLabel },
                tieToHiddenToggle = reg.tieToHiddenToggle,
                videos = cachedVideos
            )
        }
    }

    private suspend fun loadTopRadioWithFallback(
        container: AppContainer,
        savedRadio: List<RadioStationEntity>
    ): List<RadioStationEntity> {
        val fetched = withTimeoutOrNull(REMOTE_LOOKUP_TIMEOUT_MS) {
            runCatching {
                val country = Locale.getDefault().country.takeIf { it.length == 2 }.orEmpty()
                val list = if (country.isNotEmpty()) {
                    container.radioBrowserClient.searchStations(
                        RadioSearchFilter(countryCode = country, order = "votes", reverse = true),
                        limit = 25
                    )
                } else {
                    container.radioBrowserClient.fetchTopStations(RadioTopListKind.TOP_VOTE, limit = 25)
                }
                list.map { it.toEntity(isFavorite = false) }
            }.getOrNull()
        }
        return fetched?.takeIf { it.isNotEmpty() } ?: savedRadio.take(25)
    }

    private fun GalleryMediaItem.toAutoVideoEntry(favoriteUris: Set<String>) = AutoVideoEntry(
        uri = uri.toString(),
        title = displayName,
        bucketId = bucketId,
        bucketName = bucketName,
        relativePath = relativePath,
        extension = extension,
        durationMs = durationMs,
        dateModifiedSec = dateModifiedSec,
        isHiddenNomedia = isHiddenFile,
        isHiddenFile = isHiddenFile,
        isFavorite = uri.toString() in favoriteUris
    )
}
