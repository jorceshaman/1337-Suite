package com.danielsapps.suite1337.core.music.service

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.di.AppContainer
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.music.auto.AutoArtworkContentProvider
import com.danielsapps.suite1337.core.music.auto.AutoBrowseCatalogSnapshot
import com.danielsapps.suite1337.core.music.auto.AutoBrowseDataLoader
import com.danielsapps.suite1337.core.music.auto.AutoBrowseIds
import com.danielsapps.suite1337.core.music.auto.AutoBrowseStrings
import com.danielsapps.suite1337.core.music.auto.AutoBrowseTreeEngine
import com.danielsapps.suite1337.core.music.auto.AutoVideoEntry
import com.danielsapps.suite1337.core.music.auto.toMedia3Item
import com.danielsapps.suite1337.core.music.library.toGalleryMediaItem
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.playVideoAudioQueue
import com.danielsapps.suite1337.core.radio.RadioSearchFilter
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfProtocol
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runtime Android bridge coordinating [AutoBrowseDataLoader], [AutoBrowseTreeEngine], and
 * [AutoVoiceSearchAndResumptionEngine] for `BackgroundAudioPlaybackService`.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object AutoLibraryRuntimeBridge {

    fun loadStrings(context: Context): AutoBrowseStrings = AutoBrowseStrings(
        appNameShort = context.getString(R.string.app_name_short),
        tabForYou = context.getString(R.string.auto_tab_for_you),
        tabMusic = context.getString(R.string.auto_tab_music),
        tabVideosAudio = context.getString(R.string.auto_tab_videos_audio),
        tabAudiobooksPodcasts = context.getString(R.string.auto_tab_audiobooks_podcasts),
        tabLiveRadio = context.getString(R.string.auto_tab_live_radio),
        nodeResumeActive = context.getString(R.string.auto_node_resume_active),
        nodeContinueVideos = context.getString(R.string.auto_node_continue_videos),
        nodeInProgressBooksPodcasts = context.getString(R.string.auto_node_in_progress_books_podcasts),
        nodeRecentRadio = context.getString(R.string.auto_node_recent_radio),
        nodeRecentMusic = context.getString(R.string.auto_node_recent_music),
        nodeSmartPlaylists = context.getString(R.string.music_browse_smart_playlists),
        nodePlaylists = context.getString(R.string.music_browse_playlists),
        nodeMusicFolders = context.getString(R.string.auto_node_music_folders),
        nodeAlbums = context.getString(R.string.music_browse_albums),
        nodeArtists = context.getString(R.string.music_browse_artists),
        nodeFavorites = context.getString(R.string.music_browse_favorites),
        nodeTrackersMidiChiptunes = context.getString(R.string.auto_node_trackers_midi_chiptunes),
        nodeNavidrome = context.getString(R.string.auto_node_navidrome),
        nodeNavidromeAlbums = context.getString(R.string.auto_node_navidrome_albums),
        nodeNavidromeArtists = context.getString(R.string.auto_node_navidrome_artists),
        nodeNavidromeFavorites = context.getString(R.string.auto_node_navidrome_favorites),
        nodeVideoFolders = context.getString(R.string.auto_node_video_folders),
        nodeRecentVideos = context.getString(R.string.auto_node_recent_videos),
        nodeFavoriteVideos = context.getString(R.string.auto_node_favorite_videos),
        nodeRemoteVideos = context.getString(R.string.auto_node_remote_videos),
        nodeJellyfinVideos = context.getString(R.string.auto_node_jellyfin_videos),
        nodeSmbVideoFolders = context.getString(R.string.auto_node_smb_video_folders),
        subtitleAudioOnly = context.getString(R.string.auto_subtitle_audio_only),
        nodeBooksStarted = context.getString(R.string.auto_node_books_started),
        nodeBooksNew = context.getString(R.string.auto_node_books_new),
        nodeBooksAll = context.getString(R.string.auto_node_books_all),
        nodePodcasts = context.getString(R.string.auto_node_podcasts),
        nodePodcastsRecent = context.getString(R.string.auto_node_podcasts_recent),
        nodeAudiobookshelf = context.getString(R.string.auto_node_audiobookshelf),
        nodeRadioFavoritesFolders = context.getString(R.string.auto_node_radio_favorites_folders),
        nodeRadioRecentlyTuned = context.getString(R.string.auto_node_radio_recently_tuned),
        nodeRadioTopCountry = context.getString(R.string.auto_node_radio_top_country),
        radioFolderLabel = { folder -> context.getString(R.string.auto_node_radio_folder_prefix, folder) },
        unknownArtist = context.getString(R.string.music_unknown_artist),
        unknownAlbum = context.getString(R.string.music_unknown_album),
        unknownGenre = context.getString(R.string.music_unknown_genre)
    )

    suspend fun loadSnapshot(
        context: Context,
        container: AppContainer,
        settings: AppSettings
    ): Triple<AutoBrowseCatalogSnapshot, Boolean, Set<String>> {
        val unlocked = container.privacyLockManager.isAccessGranted(settings)
        val vaults = if (container.isCryptomatorVaultManagerInitialized) {
            container.cryptomatorVaultManager.unlockedVaultIds.value
        } else emptySet()
        val snap = AutoBrowseDataLoader.loadSnapshot(context, container, settings, unlocked, vaults)
        return Triple(snap, unlocked, vaults)
    }

    fun convertArtUri(
        context: Context,
        connectedPackages: () -> Set<String>,
        source: String?,
        kind: String,
        bucketId: String?
    ): Uri? {
        val uri = AutoArtworkContentProvider.buildArtworkUri(context, kind, source, bucketId) ?: return null
        val pkgs = connectedPackages()
        if (pkgs.isNotEmpty()) {
            AutoArtworkContentProvider.grantReadPermissionToControllers(context, uri, pkgs)
        }
        return uri
    }

    suspend fun resolveAndDispatchVoiceQuery(
        context: Context,
        container: AppContainer,
        sessionController: FolderAudioSessionController,
        query: AutoVoiceSearchQuery,
        connectedPackages: () -> Set<String>
    ): AutoVoiceSearchResult {
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val (baseSnap, unlocked, vaults) = loadSnapshot(context, container, settings)
        val extraRadio = if (query.rawQuery.isNotBlank() && AutoBrowseTreeEngine.isLiveRadioTabVisible(settings)) {
            withTimeoutOrNull(1_500L) {
                runCatching {
                    container.radioBrowserClient.searchStations(RadioSearchFilter(query = query.rawQuery), limit = 10)
                        .map { it.toEntity(isFavorite = false) }
                }.getOrNull()
            }.orEmpty()
        } else emptyList()
        val snap = if (extraRadio.isEmpty()) baseSnap else {
            baseSnap.copy(radioTopCountryStations = (baseSnap.radioTopCountryStations + extraRadio).distinctBy { it.stationId })
        }
        val strings = loadStrings(context)
        val result = AutoVoiceSearchAndResumptionEngine.matchVoiceQuery(
            query = query,
            catalog = snap,
            settings = settings,
            isPrivacyUnlocked = unlocked,
            unlockedVaultIds = vaults,
            strings = strings,
            checkDiskNomedia = true
        )
        return result
    }

    suspend fun dispatchPlaybackMatch(
        context: Context,
        container: AppContainer,
        sessionController: FolderAudioSessionController,
        match: AutoVoicePlaybackMatch
    ): List<MediaItem> = withContext(Dispatchers.Main.immediate) {
        when (match) {
            is AutoVoicePlaybackMatch.ResumeActiveQueue -> {
                val resolved = resolveColdResumption(context, container, sessionController)
                resolved?.first.orEmpty()
            }
            is AutoVoicePlaybackMatch.PlayMusicTracks -> {
                val items = match.tracks.map { it.toGalleryMediaItem() }
                sessionController.playCustomQueue("auto:search:music", match.queueName, items, match.startIndex, false)
                items.map { it.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_MUSIC, false) }
            }
            is AutoVoicePlaybackMatch.PlayRadioStation -> {
                sessionController.playRadioStation(match.station)
                listOf(match.station.toSimpleRadioItem())
            }
            is AutoVoicePlaybackMatch.PlayVideoAudio -> {
                val items = match.videos.map { it.toGalleryMediaItem() }
                sessionController.playVideoAudioQueue("auto:search:video", match.queueName, items, match.startIndex, match.resumePositionMs)
                items.map { it.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_VIDEO, true) }
            }
            is AutoVoicePlaybackMatch.PlayBookTimeline -> {
                val timeline = withContext(Dispatchers.IO) {
                    runCatching { container.appDatabase.audiobookDao().getTimeline(match.bookKey) }.getOrNull()
                }
                if (timeline != null) {
                    val uris = parseSimpleJsonStringArray(timeline.trackUrisJson)
                    val tracks = uris.map { u -> syntheticMediaItem(u, timeline.displayTitle, timeline.bucketId, isVideo = false) }
                    if (tracks.isNotEmpty()) {
                        val (trackIdx, trackOffsetMs) = com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
                            .fromEntity(timeline)
                            .globalToTrackOffset(match.resumePositionMs.coerceAtLeast(0L))
                        val safeIdx = trackIdx.coerceIn(0, tracks.lastIndex)
                        sessionController.playTrack(
                            track = tracks[safeIdx],
                            explicitStartPositionMs = trackOffsetMs.coerceAtLeast(0L),
                            applySavedResume = false,
                            folderTracks = tracks,
                            folderNameOverride = timeline.displayTitle
                        )
                        return@withContext tracks.map { it.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK, false) }
                    }
                }
                emptyList()
            }
            is AutoVoicePlaybackMatch.PlayPodcastEpisode -> {
                val item = syntheticMediaItem(match.uri, match.title, "podcast:auto", isVideo = false)
                sessionController.playTrack(item, explicitStartPositionMs = match.resumePositionMs, applySavedResume = false)
                listOf(item.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE, false))
            }
            AutoVoicePlaybackMatch.NoMatch -> emptyList()
        }
    }

    suspend fun resolvePlayableSelection(
        context: Context,
        container: AppContainer,
        sessionController: FolderAudioSessionController,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): Triple<List<MediaItem>, Int, Long> = withContext(Dispatchers.IO) {
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val (snap, unlocked, vaults) = loadSnapshot(context, container, settings)
        val strings = loadStrings(context)
        val first = mediaItems.firstOrNull() ?: return@withContext Triple(emptyList(), 0, 0L)

        // Check voice search metadata (`requestMetadata.searchQuery` / extras) when mediaId is blank
        val reqExtras = first.requestMetadata.extras
        val reqQuery = first.requestMetadata.searchQuery?.trim().orEmpty()
        if (first.mediaId.isBlank() && first.localConfiguration == null && (reqQuery.isNotEmpty() || reqExtras != null)) {
            val voiceQuery = AutoVoiceSearchQuery(
                rawQuery = reqQuery,
                mediaFocus = reqExtras?.getString(MediaStore.EXTRA_MEDIA_FOCUS),
                artist = reqExtras?.getString(MediaStore.EXTRA_MEDIA_ARTIST),
                album = reqExtras?.getString(MediaStore.EXTRA_MEDIA_ALBUM),
                title = reqExtras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
                genre = reqExtras?.getString(MediaStore.EXTRA_MEDIA_GENRE),
                playlist = reqExtras?.getString(MediaStore.EXTRA_MEDIA_PLAYLIST)
            )
            val res = resolveAndDispatchVoiceQuery(context, container, sessionController, voiceQuery) { emptySet() }
            val played = dispatchPlaybackMatch(context, container, sessionController, res.primaryMatch)
            return@withContext Triple(played, 0, 0L)
        }

        val id = first.mediaId
        when {
            id == AutoBrowseIds.NODE_RESUME_ACTIVE -> {
                val resumed = resolveColdResumption(context, container, sessionController)
                    ?: return@withContext Triple(emptyList(), 0, 0L)
                return@withContext resumed
            }
            id.startsWith(AutoBrowseIds.PREFIX_RADIO) -> {
                val sid = id.removePrefix(AutoBrowseIds.PREFIX_RADIO)
                val station = (snap.radioStations + snap.radioTopCountryStations).firstOrNull { it.stationId == sid }
                    ?: runCatching { container.appDatabase.internetRadioDao().getStationById(sid) }.getOrNull()
                    ?: return@withContext Triple(emptyList(), 0, 0L)
                withContext(Dispatchers.Main.immediate) { sessionController.playRadioStation(station) }
                return@withContext Triple(listOf(station.toSimpleRadioItem()), 0, 0L)
            }
            id.startsWith(AutoBrowseIds.PREFIX_VIDEO) || id.startsWith(AutoBrowseIds.PREFIX_JELLYFIN_VIDEO) || id.startsWith(AutoBrowseIds.PREFIX_SMB_VIDEO) -> {
                val prefix = when {
                    id.startsWith(AutoBrowseIds.PREFIX_JELLYFIN_VIDEO) -> AutoBrowseIds.PREFIX_JELLYFIN_VIDEO
                    id.startsWith(AutoBrowseIds.PREFIX_SMB_VIDEO) -> AutoBrowseIds.PREFIX_SMB_VIDEO
                    else -> AutoBrowseIds.PREFIX_VIDEO
                }
                val uriStr = id.removePrefix(prefix)
                val allVids = snap.localVideos + snap.jellyfinVideos + snap.smbVideoFolders.flatMap { it.videos }
                val target = allVids.firstOrNull { it.uri == uriStr }
                val folderQueue = if (target != null && prefix != AutoBrowseIds.PREFIX_JELLYFIN_VIDEO) {
                    allVids.filter { it.bucketId == target.bucketId }.sortedBy { it.title.lowercase() }
                } else listOfNotNull(target)
                val finalList = folderQueue.ifEmpty {
                    listOf(AutoVideoEntry(uriStr, first.mediaMetadata.title?.toString() ?: uriStr.substringAfterLast('/'), "auto:video", strings.tabVideosAudio))
                }
                val idx = finalList.indexOfFirst { it.uri == uriStr }.coerceAtLeast(0)
                val galleryItems = finalList.map { it.toGalleryMediaItem() }
                val explicitPos = startPositionMs.takeIf { it > 0L }
                withContext(Dispatchers.Main.immediate) {
                    sessionController.playVideoAudioQueue("auto:video:${galleryItems[idx].bucketId}", galleryItems[idx].bucketName, galleryItems, idx, explicitPos)
                }
                return@withContext Triple(galleryItems.map { it.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_VIDEO, true) }, idx, explicitPos ?: 0L)
            }
            id.startsWith(AutoBrowseIds.PREFIX_BOOK) -> {
                val bookKey = id.removePrefix(AutoBrowseIds.PREFIX_BOOK)
                val tl = snap.audiobookTimelines.firstOrNull { it.bookKey == bookKey } ?: return@withContext Triple(emptyList(), 0, 0L)
                val uris = parseSimpleJsonStringArray(tl.trackUrisJson)
                val tracks = uris.map { syntheticMediaItem(it, tl.displayTitle, tl.bucketId, isVideo = false) }
                if (tracks.isEmpty()) return@withContext Triple(emptyList(), 0, 0L)
                val (mappedIdx, trackStartMs) = com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
                    .fromEntity(tl)
                    .globalToTrackOffset(tl.globalPositionMs.coerceAtLeast(0L))
                val idx = mappedIdx.coerceIn(0, tracks.lastIndex)
                val safeStartMs = trackStartMs.coerceAtLeast(0L)
                withContext(Dispatchers.Main.immediate) {
                    sessionController.playTrack(tracks[idx], explicitStartPositionMs = safeStartMs, applySavedResume = false, folderTracks = tracks, folderNameOverride = tl.displayTitle)
                }
                return@withContext Triple(tracks.map { it.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK, false) }, idx, safeStartMs)
            }
            id.startsWith(AutoBrowseIds.PREFIX_PODCAST_EP) -> {
                val epId = id.removePrefix(AutoBrowseIds.PREFIX_PODCAST_EP)
                val ep = snap.podcastEpisodes.firstOrNull { it.episodeId == epId } ?: return@withContext Triple(emptyList(), 0, 0L)
                val uri = ep.localFilePath.takeIf { it.isNotBlank() }?.let { "file://$it" } ?: ep.enclosureUrl
                val item = syntheticMediaItem(uri, ep.title, "podcast:${ep.feedUrl}", isVideo = false)
                withContext(Dispatchers.Main.immediate) {
                    sessionController.playTrack(item, explicitStartPositionMs = ep.playedPositionMs.coerceAtLeast(0L), applySavedResume = false)
                }
                return@withContext Triple(listOf(item.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE, false)), 0, ep.playedPositionMs.coerceAtLeast(0L))
            }
            id.startsWith(AutoBrowseIds.PREFIX_ABS_BOOK) -> {
                val raw = id.removePrefix(AutoBrowseIds.PREFIX_ABS_BOOK)
                val sep = raw.indexOf("::")
                val serverId = if (sep > 0) raw.substring(0, sep) else AudiobookshelfProtocol.DEFAULT_SERVER_ID
                val itemId = if (sep >= 0) raw.substring(sep + 2) else raw
                if (itemId.isBlank()) return@withContext Triple(emptyList(), 0, 0L)
                val book = snap.absBooks.firstOrNull {
                    it.itemId == itemId && (it.serverId == serverId || serverId == AudiobookshelfProtocol.DEFAULT_SERVER_ID)
                }
                val audioUri = AudiobookshelfUriCodec.buildAudioUri(itemId = itemId, trackIndex = 0, serverId = serverId)
                val item = syntheticMediaItem(audioUri, book?.title ?: itemId, "abs:$serverId", isVideo = false, durationMs = book?.durationMs ?: 0L)
                val resumePos = (startPositionMs.takeIf { it > 0L } ?: book?.resumePositionMs ?: 0L).coerceAtLeast(0L)
                withContext(Dispatchers.Main.immediate) {
                    sessionController.playTrack(item, explicitStartPositionMs = resumePos, applySavedResume = false)
                }
                return@withContext Triple(listOf(item.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK, false)), 0, resumePos)
            }
            id.startsWith(AutoBrowseIds.PREFIX_VIDEO_FOLDER) ||
                id.startsWith(AutoBrowseIds.PREFIX_SMB_FOLDER) ||
                id.startsWith(AutoBrowseIds.PREFIX_ALBUM) ||
                id.startsWith(AutoBrowseIds.PREFIX_ARTIST) ||
                id.startsWith(AutoBrowseIds.PREFIX_NAVIDROME_ALBUM) ||
                id.startsWith(AutoBrowseIds.PREFIX_NAVIDROME_ARTIST) ||
                id.startsWith(AutoBrowseIds.PREFIX_PLAYLIST) ||
                id.startsWith(AutoBrowseIds.PREFIX_SMART) ||
                id.startsWith(AutoBrowseIds.PREFIX_MUSIC_FOLDER) ||
                id.startsWith(AutoBrowseIds.PREFIX_PODCAST_SHOW) ||
                id.startsWith(AutoBrowseIds.PREFIX_RADIO_FOLDER) -> {
                val children = AutoBrowseTreeEngine.getChildren(id, snap, settings, unlocked, vaults, strings)
                    .filter { it.isPlayable }
                if (children.isEmpty()) return@withContext Triple(emptyList(), 0, 0L)
                return@withContext resolvePlayableSelection(
                    context,
                    container,
                    sessionController,
                    children.map { it.toMedia3Item() },
                    0,
                    0L
                )
            }
            else -> {
                val byUri = snap.musicTracks.associateBy { it.trackUri }
                val resolved = mediaItems.mapNotNull { item ->
                    val clean = item.mediaId.removePrefix(AutoBrowseIds.PREFIX_TRACK)
                    byUri[clean]
                }
                if (resolved.isNotEmpty()) {
                    val safeIdx = startIndex.coerceIn(0, resolved.lastIndex)
                    val gItems = resolved.map { it.toGalleryMediaItem() }
                    withContext(Dispatchers.Main.immediate) {
                        sessionController.playCustomQueue("auto:browse", resolved[safeIdx].album.ifBlank { strings.appNameShort }, gItems, safeIdx, false)
                    }
                    return@withContext Triple(gItems.map { it.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_MUSIC, false) }, safeIdx, startPositionMs.coerceAtLeast(0L))
                }
                return@withContext Triple(emptyList(), 0, 0L)
            }
        }
    }

    suspend fun resolveColdResumption(
        context: Context,
        container: AppContainer,
        sessionController: FolderAudioSessionController
    ): Triple<List<MediaItem>, Int, Long>? = withContext(Dispatchers.IO) {
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val unlocked = container.privacyLockManager.isAccessGranted(settings)
        val vaults = if (container.isCryptomatorVaultManagerInitialized) container.cryptomatorVaultManager.unlockedVaultIds.value else emptySet()
        val active = runCatching { container.playlistStore.getActiveQueue() }.getOrNull()
        val progress = runCatching { container.appDatabase.playbackProgressDao().observeAll().first() }.getOrDefault(emptyList())
        val candidate = AutoVoiceSearchAndResumptionEngine.resolveColdResumption(active, progress, settings, unlocked, vaults)
            ?: return@withContext null
        if (candidate.isRadio) {
            val sid = candidate.targetMediaIds.first().removePrefix(AutoBrowseIds.PREFIX_RADIO)
            val st = runCatching { container.appDatabase.internetRadioDao().getStationById(sid) }.getOrNull() ?: return@withContext null
            withContext(Dispatchers.Main.immediate) { sessionController.playRadioStation(st) }
            return@withContext Triple(listOf(st.toSimpleRadioItem()), 0, 0L)
        }
        val items = candidate.targetMediaIds.map { uri ->
            val name = uri.substringAfterLast('/').ifBlank { uri }
            syntheticMediaItem(uri, name, candidate.playlistRecord?.sourceFolderId ?: "auto:resume", isVideo = candidate.isVideo)
        }
        val safeIdx = candidate.startIndex.coerceIn(0, items.lastIndex)
        if (candidate.isVideo) {
            withContext(Dispatchers.Main.immediate) {
                sessionController.playVideoAudioQueue("auto:resume:video", candidate.playlistRecord?.name ?: context.getString(R.string.auto_tab_videos_audio), items, safeIdx, candidate.resumePositionMs)
            }
            return@withContext Triple(items.map { it.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_VIDEO, true) }, safeIdx, candidate.resumePositionMs)
        }
        val dbTracks = runCatching { container.appDatabase.musicLibraryDao().getTracksByUrisChunked(candidate.targetMediaIds).associateBy { it.trackUri } }.getOrDefault(emptyMap())
        val musicItems = candidate.targetMediaIds.map { u -> dbTracks[u]?.toGalleryMediaItem() ?: syntheticMediaItem(u, u.substringAfterLast('/'), "auto:resume", false) }
        withContext(Dispatchers.Main.immediate) {
            sessionController.playTrack(musicItems[safeIdx], explicitStartPositionMs = candidate.resumePositionMs, applySavedResume = false, folderTracks = musicItems, folderNameOverride = candidate.playlistRecord?.name)
        }
        Triple(musicItems.map { it.toSimpleMediaItem(MediaMetadata.MEDIA_TYPE_MUSIC, false) }, safeIdx, candidate.resumePositionMs)
    }

    private fun AutoVideoEntry.toGalleryMediaItem(): GalleryMediaItem = syntheticMediaItem(
        uriStr = uri,
        displayName = title,
        bucketId = bucketId,
        isVideo = true,
        bucketName = bucketName,
        extensionHint = extension,
        durationMs = durationMs
    )

    private fun syntheticMediaItem(
        uriStr: String,
        displayName: String,
        bucketId: String,
        isVideo: Boolean,
        bucketName: String = "",
        extensionHint: String = "",
        durationMs: Long = 0L
    ): GalleryMediaItem {
        val ext = extensionHint.ifBlank { displayName.substringAfterLast('.', uriStr.substringAfterLast('.', "")) }.lowercase()
        val spec = MediaFormatRegistry.fromExtension(ext)
        return GalleryMediaItem(
            id = uriStr,
            mediaStoreId = null,
            uri = Uri.parse(uriStr),
            displayName = displayName,
            mimeType = spec?.canonicalMime ?: if (isVideo) "video/*" else "audio/*",
            extension = ext.ifBlank { if (isVideo) "mp4" else "mp3" },
            sizeBytes = 0L,
            width = 0,
            height = 0,
            durationMs = durationMs,
            dateModifiedSec = System.currentTimeMillis() / 1000L,
            dateTakenMs = System.currentTimeMillis(),
            bucketId = bucketId,
            bucketName = bucketName,
            relativePath = "",
            isVideo = isVideo,
            mediaFamily = if (isVideo) MediaFamily.VIDEO else spec?.family ?: MediaFamily.AUDIO
        )
    }

    private fun GalleryMediaItem.toSimpleMediaItem(mediaType: Int, isAudioOnlyVideo: Boolean): MediaItem =
        MediaItem.Builder()
            .setMediaId("${if (isAudioOnlyVideo) AutoBrowseIds.PREFIX_VIDEO else AutoBrowseIds.PREFIX_TRACK}$uri")
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(displayName.substringBeforeLast('.').ifBlank { displayName })
                    .setMediaType(mediaType)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build()
            ).build()

    private fun RadioStationEntity.toSimpleRadioItem(): MediaItem =
        MediaItem.Builder()
            .setMediaId("${AutoBrowseIds.PREFIX_RADIO}$stationId")
            .setUri(Uri.parse(effectiveStreamUrl))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(name)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build()
            ).build()

    private fun parseSimpleJsonStringArray(raw: String): List<String> {
        val trimmed = raw.trim().removePrefix("[").removeSuffix("]")
        if (trimmed.isBlank()) return emptyList()
        return trimmed.split(",").map { it.trim().removeSurrounding("\"").replace("\\\"", "\"") }.filter { it.isNotBlank() }
    }
}
