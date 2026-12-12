package com.danielsapps.suite1337.core.music.auto

import androidx.media3.common.MediaMetadata
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.player.PlaylistRecord
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfProtocol
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.AudiobookshelfPinnedBookEntity
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import com.danielsapps.suite1337.data.local.PodcastEpisodeEntity
import com.danielsapps.suite1337.data.local.PodcastShowEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import java.util.Locale

data class AutoVideoEntry(
    val uri: String,
    val title: String,
    val bucketId: String,
    val bucketName: String,
    val relativePath: String = "",
    val extension: String = "mp4",
    val durationMs: Long = 0L,
    val dateModifiedSec: Long = 0L,
    val isHiddenNomedia: Boolean = false,
    val isHiddenFile: Boolean = false,
    val isFavorite: Boolean = false,
    val isLanItem: Boolean = false,
    val isLanTiedToHidden: Boolean = false,
    val artworkUri: String? = null,
    val savedPositionMs: Long = 0L,
    val updatedAtMs: Long = 0L
)

data class AutoSmbVideoFolder(
    val folderId: String,
    val mountId: String,
    val remotePath: String,
    val displayName: String,
    val serverDisplayName: String,
    val tieToHiddenToggle: Boolean = false,
    val videos: List<AutoVideoEntry> = emptyList()
)

data class AutoPlaylistSummary(
    val playlistId: String,
    val name: String,
    val trackUris: List<String>,
    val isSmartPlaylist: Boolean = false
)

data class AutoBrowseCatalogSnapshot(
    val activeQueue: PlaylistRecord? = null,
    val musicTracks: List<MusicTrackEntity> = emptyList(),
    val smartPlaylists: List<AutoPlaylistSummary> = emptyList(),
    val userPlaylists: List<AutoPlaylistSummary> = emptyList(),
    val localVideos: List<AutoVideoEntry> = emptyList(),
    val progressEntries: List<PlaybackProgressEntity> = emptyList(),
    val jellyfinVideos: List<AutoVideoEntry> = emptyList(),
    val smbVideoFolders: List<AutoSmbVideoFolder> = emptyList(),
    val audiobookTimelines: List<AudiobookBookTimelineEntity> = emptyList(),
    val podcastShows: List<PodcastShowEntity> = emptyList(),
    val podcastEpisodes: List<PodcastEpisodeEntity> = emptyList(),
    val absBooks: List<AudiobookshelfPinnedBookEntity> = emptyList(),
    val radioStations: List<RadioStationEntity> = emptyList(),
    val radioTopCountryStations: List<RadioStationEntity> = emptyList(),
    val configuredRemoteServices: Set<RemoteServiceId> = emptySet(),
    val privateDirPaths: Set<String> = emptySet()
)

/**
 * Pure-Kotlin 5-tab driver-optimized Android Auto browse tree builder.
 * Every tab, folder, and playable item is filtered through [CarDashboardPrivacyGuard] and
 * pruned dynamically against [AppSettings.hiddenFeatureIds] and [AppSettings.showVideosInAndroidAuto].
 */
object AutoBrowseTreeEngine {

    private val TRACKER_MIDI_CHIPTUNE_EXTS: Set<String> = buildSet {
        addAll(MediaFormatRegistry.TRACKER_EXTENSIONS)
        addAll(MediaFormatRegistry.MIDI_EXTENSIONS)
        addAll(setOf("spc", "nsf", "nsfe", "vgm", "vgz", "gbs", "hes", "ay", "kss", "sap", "gym", "sf2", "kar"))
    }

    fun isTrackerMidiOrChiptune(extensionOrFormat: String?): Boolean {
        val clean = extensionOrFormat?.trim()?.trimStart('.')?.lowercase(Locale.US).orEmpty()
        return clean.isNotEmpty() && clean in TRACKER_MIDI_CHIPTUNE_EXTS
    }

    fun buildRootNode(strings: AutoBrowseStrings = AutoBrowseStrings()): AutoBrowseNodeSpec =
        AutoBrowseNodeSpec(
            mediaId = AutoBrowseIds.NODE_ROOT,
            title = strings.appNameShort,
            isBrowsable = true,
            isPlayable = false,
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            browsableStyle = AutoContentStyle.CATEGORY_LIST_ITEM,
            playableStyle = AutoContentStyle.LIST_ITEM
        )

    fun isAnyCarFeatureVisible(settings: AppSettings): Boolean =
        settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY) ||
            settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) ||
            settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER) ||
            settings.isFeatureVisible(AppFeature.PODCASTS) ||
            settings.isFeatureVisible(AppFeature.INTERNET_RADIO) ||
            settings.isFeatureVisible(AppFeature.AUDIOBOOKSHELF)

    fun isVideosTabVisible(settings: AppSettings): Boolean =
        settings.showVideosInAndroidAuto && (
            settings.isFeatureVisible(AppFeature.UNIVERSAL_PLAYER) ||
                settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) ||
                settings.isFeatureVisible(AppFeature.JELLYFIN_VIDEO_TV)
            )

    fun isMusicTabVisible(settings: AppSettings): Boolean =
        settings.isFeatureVisible(AppFeature.MUSIC_SURFACE_LIBRARY) ||
            settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER) ||
            settings.isFeatureVisible(AppFeature.NAVIDROME_MUSIC)

    fun isBooksPodcastsTabVisible(settings: AppSettings): Boolean =
        settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER) ||
            settings.isFeatureVisible(AppFeature.PODCASTS) ||
            settings.isFeatureVisible(AppFeature.AUDIOBOOKSHELF) ||
            settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO)

    fun isLiveRadioTabVisible(settings: AppSettings): Boolean =
        settings.isFeatureVisible(AppFeature.INTERNET_RADIO)

    fun getChildren(
        parentId: String,
        snapshot: AutoBrowseCatalogSnapshot,
        settings: AppSettings,
        isPrivacyUnlocked: Boolean,
        unlockedVaultIds: Set<String> = emptySet(),
        strings: AutoBrowseStrings = AutoBrowseStrings(),
        checkDiskNomedia: Boolean = false
    ): List<AutoBrowseNodeSpec> {
        val guard = { uri: String?, bucketId: String?, relPath: String?, hiddenNomedia: Boolean, hiddenFile: Boolean, isLan: Boolean, lanTied: Boolean ->
            CarDashboardPrivacyGuard.isItemPermitted(
                uriOrPath = uri,
                bucketId = bucketId,
                relativePath = relPath,
                isHiddenNomedia = hiddenNomedia,
                isHiddenFile = hiddenFile,
                isLanTiedToHidden = lanTied,
                isLanItem = isLan,
                settings = settings,
                isPrivacyUnlocked = isPrivacyUnlocked,
                unlockedVaultIds = unlockedVaultIds,
                privateDirPaths = snapshot.privateDirPaths,
                checkDiskNomedia = checkDiskNomedia
            )
        }

        val publicTracks = snapshot.musicTracks.filter { t ->
            val isRemote = !t.sourceType.equals(MusicTrackEntity.SOURCE_LOCAL, ignoreCase = true)
            guard(t.trackUri, t.folderBucketId, t.relativePath, t.isHiddenNomedia, false, isRemote, false)
        }
        val progressByUri = snapshot.progressEntries.associateBy { it.mediaUri }
        val publicLocalVideos = snapshot.localVideos.filter { v ->
            guard(v.uri, v.bucketId, v.relativePath, v.isHiddenNomedia, v.isHiddenFile, v.isLanItem, v.isLanTiedToHidden)
        }.map { v ->
            val p = progressByUri[v.uri]
            if (p != null) {
                v.copy(
                    savedPositionMs = maxOf(v.savedPositionMs, p.positionMs),
                    durationMs = if (v.durationMs > 0L) v.durationMs else p.durationMs,
                    updatedAtMs = maxOf(v.updatedAtMs, p.updatedAtMs)
                )
            } else v
        }
        val jellyfinVisible = settings.isFeatureVisible(AppFeature.JELLYFIN_VIDEO_TV) &&
            RemoteServiceId.JELLYFIN in snapshot.configuredRemoteServices
        val publicJellyfinVideos = if (jellyfinVisible) {
            snapshot.jellyfinVideos.filter { v ->
                guard(v.uri, v.bucketId, v.relativePath, v.isHiddenNomedia, v.isHiddenFile, true, false)
            }
        } else emptyList()
        val smbVisible = settings.isFeatureVisible(AppFeature.IMMICH_SMB_MEDIA)
        val publicSmbFolders = if (smbVisible) {
            snapshot.smbVideoFolders.filter { f ->
                CarDashboardPrivacyGuard.isLanFolderPermitted(f.tieToHiddenToggle, settings, isPrivacyUnlocked) &&
                    CarDashboardPrivacyGuard.isSafeUriOrPath(f.remotePath)
            }.map { folder ->
                folder.copy(
                    videos = folder.videos.filter { v ->
                        guard(v.uri, v.bucketId, v.relativePath, v.isHiddenNomedia, v.isHiddenFile, true, folder.tieToHiddenToggle)
                    }
                )
            }
        } else emptyList()
        val publicBooks = snapshot.audiobookTimelines.filter { b ->
            guard(b.coverUri ?: b.bucketId, b.bucketId, "", false, false, b.bucketId.startsWith("abs:"), false)
        }
        val publicAbsBooks = if (settings.isFeatureVisible(AppFeature.AUDIOBOOKSHELF) &&
            RemoteServiceId.AUDIOBOOKSHELF in snapshot.configuredRemoteServices
        ) {
            snapshot.absBooks.filter { b ->
                CarDashboardPrivacyGuard.isLanFolderPermitted(false, settings, isPrivacyUnlocked) &&
                    CarDashboardPrivacyGuard.isBucketAllowed("abs:${b.serverId}", settings)
            }
        } else emptyList()
        val publicShows = if (settings.isFeatureVisible(AppFeature.PODCASTS)) snapshot.podcastShows else emptyList()
        val publicEpisodes = if (settings.isFeatureVisible(AppFeature.PODCASTS)) snapshot.podcastEpisodes else emptyList()
        val publicRadio = if (isLiveRadioTabVisible(settings)) snapshot.radioStations else emptyList()
        val publicTopRadio = if (isLiveRadioTabVisible(settings)) snapshot.radioTopCountryStations else emptyList()

        return when {
            parentId == AutoBrowseIds.NODE_ROOT -> buildList {
                add(folder(AutoBrowseIds.TAB_FOR_YOU, strings.tabForYou, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, AutoContentStyle.LIST_ITEM, AutoContentStyle.LIST_ITEM))
                if (isMusicTabVisible(settings)) {
                    add(folder(AutoBrowseIds.TAB_MUSIC, strings.tabMusic, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, AutoContentStyle.CATEGORY_LIST_ITEM, AutoContentStyle.LIST_ITEM))
                }
                if (isVideosTabVisible(settings)) {
                    add(folder(AutoBrowseIds.TAB_VIDEOS_AUDIO, strings.tabVideosAudio, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS, AutoContentStyle.CATEGORY_LIST_ITEM, AutoContentStyle.LIST_ITEM))
                }
                if (isBooksPodcastsTabVisible(settings)) {
                    add(folder(AutoBrowseIds.TAB_AUDIOBOOKS_PODCASTS, strings.tabAudiobooksPodcasts, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, AutoContentStyle.CATEGORY_LIST_ITEM, AutoContentStyle.LIST_ITEM))
                }
                if (isLiveRadioTabVisible(settings)) {
                    add(folder(AutoBrowseIds.TAB_LIVE_RADIO, strings.tabLiveRadio, MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS, AutoContentStyle.CATEGORY_LIST_ITEM, AutoContentStyle.LIST_ITEM))
                }
            }

            // Tab 1: For You
            parentId == AutoBrowseIds.TAB_FOR_YOU -> buildList {
                val active = snapshot.activeQueue
                val activeUri = active?.currentTrackUri
                if (active != null && activeUri != null && guard(activeUri, active.sourceFolderId, "", false, false, false, false)) {
                    val isVideo = active.playlistId.startsWith("video_bg:") || active.playlistId.startsWith(AutoBrowseIds.PREFIX_VIDEO)
                    val isRadio = active.playlistId.startsWith(AutoBrowseIds.PREFIX_RADIO)
                    if ((!isVideo || isVideosTabVisible(settings)) && (!isRadio || isLiveRadioTabVisible(settings))) {
                        val (comp, pct) = AutoCompletionMath.compute(active.currentPositionMs, 0L)
                        add(
                            AutoBrowseNodeSpec(
                                mediaId = AutoBrowseIds.NODE_RESUME_ACTIVE,
                                title = strings.nodeResumeActive,
                                subtitle = active.name.ifBlank { strings.appNameShort },
                                isBrowsable = false,
                                isPlayable = true,
                                mediaType = if (isRadio) MediaMetadata.MEDIA_TYPE_RADIO_STATION else MediaMetadata.MEDIA_TYPE_MUSIC,
                                completionStatus = comp,
                                completionPercentage = pct,
                                isAudioOnlyVideo = isVideo,
                                resumePositionMs = active.currentPositionMs
                            )
                        )
                    }
                }
                if (isVideosTabVisible(settings)) {
                    add(folder(AutoBrowseIds.NODE_FOR_YOU_VIDEOS, strings.nodeContinueVideos, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS, playableStyle = AutoContentStyle.LIST_ITEM))
                }
                if (isBooksPodcastsTabVisible(settings)) {
                    add(folder(AutoBrowseIds.NODE_FOR_YOU_BOOKS_PODCASTS, strings.nodeInProgressBooksPodcasts, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS, playableStyle = AutoContentStyle.LIST_ITEM))
                }
                if (isLiveRadioTabVisible(settings)) {
                    add(folder(AutoBrowseIds.NODE_FOR_YOU_RECENT_RADIO, strings.nodeRecentRadio, MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS, playableStyle = AutoContentStyle.LIST_ITEM))
                }
                if (isMusicTabVisible(settings)) {
                    add(folder(AutoBrowseIds.NODE_FOR_YOU_RECENT_MUSIC, strings.nodeRecentMusic, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, playableStyle = AutoContentStyle.LIST_ITEM))
                }
            }

            parentId == AutoBrowseIds.NODE_FOR_YOU_VIDEOS || parentId == AutoBrowseIds.NODE_VIDEOS_CONTINUE -> {
                if (!isVideosTabVisible(settings)) return emptyList()
                buildContinueListeningVideos(publicLocalVideos + publicJellyfinVideos, strings)
            }

            parentId == AutoBrowseIds.NODE_FOR_YOU_BOOKS_PODCASTS -> {
                buildInProgressBooksAndPodcasts(publicBooks, publicAbsBooks, publicEpisodes, strings)
            }

            parentId == AutoBrowseIds.NODE_FOR_YOU_RECENT_RADIO || parentId == AutoBrowseIds.NODE_RADIO_RECENT -> {
                publicRadio.filter { it.lastPlayedAtMs > 0L }.sortedByDescending { it.lastPlayedAtMs }.take(25)
                    .map { it.toAutoNode(settings.radioHideStationLogos) }
            }

            parentId == AutoBrowseIds.NODE_FOR_YOU_RECENT_MUSIC -> {
                publicTracks.filter { it.lastPlayedAtMs > 0L }.sortedByDescending { it.lastPlayedAtMs }.take(30)
                    .map { it.toAutoNode(strings) }
            }

            // Tab 2: Music
            parentId == AutoBrowseIds.TAB_MUSIC -> buildList {
                if (!isMusicTabVisible(settings)) return@buildList
                if (settings.isFeatureVisible(AppFeature.SMART_PLAYLISTS)) {
                    add(folder(AutoBrowseIds.NODE_SMART_PLAYLISTS, strings.nodeSmartPlaylists, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS))
                }
                add(folder(AutoBrowseIds.NODE_PLAYLISTS, strings.nodePlaylists, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS))
                add(folder(AutoBrowseIds.NODE_MUSIC_FOLDERS, strings.nodeMusicFolders, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED))
                add(folder(AutoBrowseIds.NODE_ALBUMS, strings.nodeAlbums, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, browsableStyle = AutoContentStyle.GRID_ITEM))
                add(folder(AutoBrowseIds.NODE_ARTISTS, strings.nodeArtists, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS))
                add(folder(AutoBrowseIds.NODE_FAVORITES, strings.nodeFavorites, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED))
                if (settings.isFeatureVisible(AppFeature.TRACKER_MIDI_AUDIOBOOK_PLAYER)) {
                    add(folder(AutoBrowseIds.NODE_TRACKERS_MIDI, strings.nodeTrackersMidiChiptunes, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED))
                }
                if (settings.isFeatureVisible(AppFeature.NAVIDROME_MUSIC) && RemoteServiceId.NAVIDROME in snapshot.configuredRemoteServices) {
                    add(folder(AutoBrowseIds.NODE_NAVIDROME, strings.nodeNavidrome, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED))
                }
            }

            parentId == AutoBrowseIds.NODE_SMART_PLAYLISTS && settings.isFeatureVisible(AppFeature.SMART_PLAYLISTS) -> {
                snapshot.smartPlaylists.map { pl ->
                    folder("${AutoBrowseIds.PREFIX_SMART}${pl.playlistId}", pl.name, MediaMetadata.MEDIA_TYPE_PLAYLIST)
                }
            }

            parentId.startsWith(AutoBrowseIds.PREFIX_SMART) -> {
                val id = parentId.removePrefix(AutoBrowseIds.PREFIX_SMART)
                val pl = snapshot.smartPlaylists.firstOrNull { it.playlistId == id } ?: return emptyList()
                val byUri = publicTracks.associateBy { it.trackUri }
                pl.trackUris.mapNotNull { byUri[it]?.toAutoNode(strings) }
            }

            parentId == AutoBrowseIds.NODE_PLAYLISTS -> {
                snapshot.userPlaylists.map { pl ->
                    folder("${AutoBrowseIds.PREFIX_PLAYLIST}${pl.playlistId}", pl.name, MediaMetadata.MEDIA_TYPE_PLAYLIST)
                }
            }

            parentId.startsWith(AutoBrowseIds.PREFIX_PLAYLIST) -> {
                val id = parentId.removePrefix(AutoBrowseIds.PREFIX_PLAYLIST)
                val pl = snapshot.userPlaylists.firstOrNull { it.playlistId == id } ?: return emptyList()
                val byUri = publicTracks.associateBy { it.trackUri }
                pl.trackUris.mapNotNull { byUri[it]?.toAutoNode(strings) }
            }

            parentId == AutoBrowseIds.NODE_MUSIC_FOLDERS -> {
                publicTracks.groupBy { it.folderBucketId.ifBlank { it.folderBucketName } }
                    .entries.sortedBy { it.value.first().folderBucketName.lowercase(Locale.ROOT) }
                    .map { (bucketKey, items) ->
                        folder(
                            "${AutoBrowseIds.PREFIX_MUSIC_FOLDER}$bucketKey",
                            items.first().folderBucketName.ifBlank { bucketKey },
                            MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                            subtitle = "${items.size}"
                        )
                    }
            }

            parentId.startsWith(AutoBrowseIds.PREFIX_MUSIC_FOLDER) -> {
                val key = parentId.removePrefix(AutoBrowseIds.PREFIX_MUSIC_FOLDER)
                publicTracks.filter { it.folderBucketId.ifBlank { it.folderBucketName } == key }
                    .map { it.toAutoNode(strings) }
            }

            parentId == AutoBrowseIds.NODE_ALBUMS -> buildAlbumNodes(publicTracks, AutoBrowseIds.PREFIX_ALBUM, strings)
            parentId.startsWith(AutoBrowseIds.PREFIX_ALBUM) ->
                buildAlbumTracks(publicTracks, parentId.removePrefix(AutoBrowseIds.PREFIX_ALBUM), strings)

            parentId == AutoBrowseIds.NODE_ARTISTS -> buildArtistNodes(publicTracks, AutoBrowseIds.PREFIX_ARTIST, strings)
            parentId.startsWith(AutoBrowseIds.PREFIX_ARTIST) ->
                buildArtistTracks(publicTracks, parentId.removePrefix(AutoBrowseIds.PREFIX_ARTIST), strings)

            parentId == AutoBrowseIds.NODE_FAVORITES -> {
                publicTracks.filter { it.isFavorite || it.trackUri in settings.favoriteUris }
                    .map { it.toAutoNode(strings) }
            }

            parentId == AutoBrowseIds.NODE_TRACKERS_MIDI -> {
                publicTracks.filter { isTrackerMidiOrChiptune(it.format) || isTrackerMidiOrChiptune(it.trackUri.substringAfterLast('.', "")) }
                    .map { it.toAutoNode(strings) }
            }

            parentId == AutoBrowseIds.NODE_NAVIDROME -> {
                if (!settings.isFeatureVisible(AppFeature.NAVIDROME_MUSIC) || RemoteServiceId.NAVIDROME !in snapshot.configuredRemoteServices) {
                    return emptyList()
                }
                listOf(
                    folder(AutoBrowseIds.NODE_NAVIDROME_ALBUMS, strings.nodeNavidromeAlbums, MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS, browsableStyle = AutoContentStyle.GRID_ITEM),
                    folder(AutoBrowseIds.NODE_NAVIDROME_ARTISTS, strings.nodeNavidromeArtists, MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
                    folder(AutoBrowseIds.NODE_NAVIDROME_FAVORITES, strings.nodeNavidromeFavorites, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                )
            }

            parentId == AutoBrowseIds.NODE_NAVIDROME_ALBUMS ->
                buildAlbumNodes(publicTracks.filter { it.sourceType.contains("navidrome", true) }, AutoBrowseIds.PREFIX_NAVIDROME_ALBUM, strings)
            parentId.startsWith(AutoBrowseIds.PREFIX_NAVIDROME_ALBUM) ->
                buildAlbumTracks(publicTracks.filter { it.sourceType.contains("navidrome", true) }, parentId.removePrefix(AutoBrowseIds.PREFIX_NAVIDROME_ALBUM), strings)
            parentId == AutoBrowseIds.NODE_NAVIDROME_ARTISTS ->
                buildArtistNodes(publicTracks.filter { it.sourceType.contains("navidrome", true) }, AutoBrowseIds.PREFIX_NAVIDROME_ARTIST, strings)
            parentId.startsWith(AutoBrowseIds.PREFIX_NAVIDROME_ARTIST) ->
                buildArtistTracks(publicTracks.filter { it.sourceType.contains("navidrome", true) }, parentId.removePrefix(AutoBrowseIds.PREFIX_NAVIDROME_ARTIST), strings)
            parentId == AutoBrowseIds.NODE_NAVIDROME_FAVORITES ->
                publicTracks.filter { it.sourceType.contains("navidrome", true) && (it.isFavorite || it.trackUri in settings.favoriteUris) }
                    .map { it.toAutoNode(strings) }

            // Tab 3: Videos (Audio)
            parentId == AutoBrowseIds.TAB_VIDEOS_AUDIO -> buildList {
                if (!isVideosTabVisible(settings)) return@buildList
                add(folder(AutoBrowseIds.NODE_VIDEOS_CONTINUE, strings.nodeContinueVideos, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS))
                add(folder(AutoBrowseIds.NODE_VIDEO_FOLDERS, strings.nodeVideoFolders, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS))
                add(folder(AutoBrowseIds.NODE_VIDEOS_RECENT, strings.nodeRecentVideos, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS))
                add(folder(AutoBrowseIds.NODE_VIDEOS_FAVORITES, strings.nodeFavoriteVideos, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS))
                if (jellyfinVisible || publicSmbFolders.isNotEmpty()) {
                    add(folder(AutoBrowseIds.NODE_VIDEOS_REMOTE, strings.nodeRemoteVideos, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS))
                }
            }

            parentId == AutoBrowseIds.NODE_VIDEO_FOLDERS -> {
                if (!isVideosTabVisible(settings)) return emptyList()
                publicLocalVideos.groupBy { it.bucketId }
                    .entries.sortedBy { it.value.first().bucketName.lowercase(Locale.ROOT) }
                    .map { (bucketId, items) ->
                        folder(
                            "${AutoBrowseIds.PREFIX_VIDEO_FOLDER}$bucketId",
                            items.first().bucketName.ifBlank { bucketId },
                            MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS,
                            subtitle = strings.subtitleAudioOnly,
                            artUri = items.firstOrNull()?.uri
                        )
                    }
            }

            parentId.startsWith(AutoBrowseIds.PREFIX_VIDEO_FOLDER) -> {
                if (!isVideosTabVisible(settings)) return emptyList()
                val bucketId = parentId.removePrefix(AutoBrowseIds.PREFIX_VIDEO_FOLDER)
                publicLocalVideos.filter { it.bucketId == bucketId }
                    .sortedBy { it.title.lowercase(Locale.ROOT) }
                    .map { it.toAutoNode(strings, isJellyfin = false, isSmb = false) }
            }

            parentId == AutoBrowseIds.NODE_VIDEOS_RECENT -> {
                if (!isVideosTabVisible(settings)) return emptyList()
                publicLocalVideos.sortedByDescending { it.dateModifiedSec }.take(50)
                    .map { it.toAutoNode(strings, isJellyfin = false, isSmb = false) }
            }

            parentId == AutoBrowseIds.NODE_VIDEOS_FAVORITES -> {
                if (!isVideosTabVisible(settings)) return emptyList()
                publicLocalVideos.filter { it.isFavorite || it.uri in settings.favoriteUris }
                    .map { it.toAutoNode(strings, isJellyfin = false, isSmb = false) }
            }

            parentId == AutoBrowseIds.NODE_VIDEOS_REMOTE -> buildList {
                if (!isVideosTabVisible(settings)) return@buildList
                if (jellyfinVisible) {
                    add(folder(AutoBrowseIds.NODE_VIDEOS_JELLYFIN, strings.nodeJellyfinVideos, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS))
                }
                if (publicSmbFolders.isNotEmpty()) {
                    add(folder(AutoBrowseIds.NODE_VIDEOS_SMB_FOLDERS, strings.nodeSmbVideoFolders, MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS))
                }
            }

            parentId == AutoBrowseIds.NODE_VIDEOS_JELLYFIN -> {
                if (!isVideosTabVisible(settings) || !jellyfinVisible) return emptyList()
                publicJellyfinVideos.map { it.toAutoNode(strings, isJellyfin = true, isSmb = false) }
            }

            parentId == AutoBrowseIds.NODE_VIDEOS_SMB_FOLDERS -> {
                if (!isVideosTabVisible(settings)) return emptyList()
                publicSmbFolders.map { sf ->
                    folder(
                        "${AutoBrowseIds.PREFIX_SMB_FOLDER}${sf.folderId}",
                        sf.displayName,
                        MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS,
                        subtitle = "${sf.serverDisplayName} · ${strings.subtitleAudioOnly}"
                    )
                }
            }

            parentId.startsWith(AutoBrowseIds.PREFIX_SMB_FOLDER) -> {
                if (!isVideosTabVisible(settings)) return emptyList()
                val fid = parentId.removePrefix(AutoBrowseIds.PREFIX_SMB_FOLDER)
                publicSmbFolders.firstOrNull { it.folderId == fid }?.videos
                    ?.map { it.toAutoNode(strings, isJellyfin = false, isSmb = true) }
                    .orEmpty()
            }

            // Tab 4: Audiobooks & Podcasts
            parentId == AutoBrowseIds.TAB_AUDIOBOOKS_PODCASTS -> buildList {
                if (!isBooksPodcastsTabVisible(settings)) return@buildList
                add(folder(AutoBrowseIds.NODE_BOOKS_STARTED, strings.nodeBooksStarted, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS))
                add(folder(AutoBrowseIds.NODE_BOOKS_NEW, strings.nodeBooksNew, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS))
                add(folder(AutoBrowseIds.NODE_BOOKS_ALL, strings.nodeBooksAll, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS))
                if (settings.isFeatureVisible(AppFeature.PODCASTS)) {
                    add(folder(AutoBrowseIds.NODE_PODCASTS, strings.nodePodcasts, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS))
                }
                if (settings.isFeatureVisible(AppFeature.AUDIOBOOKSHELF) && RemoteServiceId.AUDIOBOOKSHELF in snapshot.configuredRemoteServices) {
                    add(folder(AutoBrowseIds.NODE_AUDIOBOOKSHELF, strings.nodeAudiobookshelf, MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS))
                }
            }

            parentId == AutoBrowseIds.NODE_BOOKS_STARTED ->
                publicBooks.filter { it.statusOverride != "FINISHED" && it.globalPositionMs > 0L }
                    .sortedByDescending { it.updatedAtMs }
                    .map { it.toAutoNode() } +
                    publicAbsBooks.filter { !it.isFinished && it.resumePositionMs > 0L }
                        .map { it.toAutoNode() }

            parentId == AutoBrowseIds.NODE_BOOKS_NEW ->
                publicBooks.filter { it.globalPositionMs <= 0L && it.statusOverride != "FINISHED" }
                    .map { it.toAutoNode() } +
                    publicAbsBooks.filter { !it.isFinished && it.resumePositionMs <= 0L }
                        .map { it.toAutoNode() }

            parentId == AutoBrowseIds.NODE_BOOKS_ALL -> {
                val timelines = publicBooks.map { it.toAutoNode() }
                val singleFiles = publicTracks.filter {
                    val ext = it.format.lowercase(Locale.US)
                    ext == "m4b" || ext == "mka" || it.durationMs > PlaybackProgressStore.AUDIOBOOK_DURATION_THRESHOLD_MS
                }.map { it.toAutoNode(strings, mediaTypeOverride = MediaMetadata.MEDIA_TYPE_AUDIO_BOOK) }
                timelines + singleFiles
            }

            parentId == AutoBrowseIds.NODE_PODCASTS -> buildList {
                if (!settings.isFeatureVisible(AppFeature.PODCASTS)) return@buildList
                add(folder(AutoBrowseIds.NODE_PODCASTS_RECENT, strings.nodePodcastsRecent, MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS))
                publicShows.forEach { show ->
                    add(
                        folder(
                            "${AutoBrowseIds.PREFIX_PODCAST_SHOW}${show.feedUrl}",
                            show.title,
                            MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE,
                            subtitle = show.author,
                            artUri = show.artworkUrl.takeIf { it.isNotBlank() }
                        )
                    )
                }
            }

            parentId == AutoBrowseIds.NODE_PODCASTS_RECENT ->
                publicEpisodes.sortedByDescending { maxOf(it.lastPlayedAtMs, it.pubDateMs) }.take(50)
                    .map { it.toAutoNode() }

            parentId.startsWith(AutoBrowseIds.PREFIX_PODCAST_SHOW) -> {
                val feedUrl = parentId.removePrefix(AutoBrowseIds.PREFIX_PODCAST_SHOW)
                publicEpisodes.filter { it.feedUrl == feedUrl }.sortedByDescending { it.pubDateMs }
                    .map { it.toAutoNode() }
            }

            parentId == AutoBrowseIds.NODE_AUDIOBOOKSHELF -> publicAbsBooks.map { it.toAutoNode() }

            // Tab 5: Live Radio
            parentId == AutoBrowseIds.TAB_LIVE_RADIO -> buildList {
                if (!isLiveRadioTabVisible(settings)) return@buildList
                add(folder(AutoBrowseIds.NODE_RADIO_FAV_FOLDERS, strings.nodeRadioFavoritesFolders, MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS))
                add(folder(AutoBrowseIds.NODE_RADIO_RECENT, strings.nodeRadioRecentlyTuned, MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS))
                add(folder(AutoBrowseIds.NODE_RADIO_TOP_COUNTRY, strings.nodeRadioTopCountry, MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS))
            }

            parentId == AutoBrowseIds.NODE_RADIO_FAV_FOLDERS -> buildList {
                val folders = publicRadio.map { it.folderName.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
                folders.forEach { fn ->
                    add(folder("${AutoBrowseIds.PREFIX_RADIO_FOLDER}$fn", strings.radioFolderLabel(fn), MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS))
                }
                publicRadio.filter { it.isFavorite }.forEach { st -> add(st.toAutoNode(settings.radioHideStationLogos)) }
            }

            parentId.startsWith(AutoBrowseIds.PREFIX_RADIO_FOLDER) -> {
                val fn = parentId.removePrefix(AutoBrowseIds.PREFIX_RADIO_FOLDER)
                publicRadio.filter { it.folderName.trim().equals(fn, ignoreCase = true) }
                    .map { it.toAutoNode(settings.radioHideStationLogos) }
            }

            parentId == AutoBrowseIds.NODE_RADIO_TOP_COUNTRY || parentId == AutoBrowseIds.NODE_INTERNET_RADIO -> {
                (publicTopRadio.ifEmpty { publicRadio }).map { it.toAutoNode(settings.radioHideStationLogos) }
            }

            else -> emptyList()
        }
    }

    private fun buildContinueListeningVideos(
        videos: List<AutoVideoEntry>,
        strings: AutoBrowseStrings
    ): List<AutoBrowseNodeSpec> = videos
        .filter { it.savedPositionMs > 0L }
        .sortedByDescending { it.updatedAtMs }
        .take(40)
        .map { it.toAutoNode(strings, isJellyfin = it.uri.startsWith("jellyfin-video://", true), isSmb = it.isLanItem) }

    private fun buildInProgressBooksAndPodcasts(
        books: List<AudiobookBookTimelineEntity>,
        absBooks: List<AudiobookshelfPinnedBookEntity>,
        episodes: List<PodcastEpisodeEntity>,
        strings: AutoBrowseStrings
    ): List<AutoBrowseNodeSpec> {
        val out = ArrayList<AutoBrowseNodeSpec>()
        books.filter { it.globalPositionMs > 0L && it.statusOverride != "FINISHED" }
            .sortedByDescending { it.updatedAtMs }.take(20).forEach { out += it.toAutoNode() }
        absBooks.filter { it.resumePositionMs > 0L && !it.isFinished }
            .sortedByDescending { it.lastAccessedAtMs }.take(10).forEach { out += it.toAutoNode() }
        episodes.filter { it.playedPositionMs > 0L && !it.isPlayed }
            .sortedByDescending { it.lastPlayedAtMs }.take(20).forEach { out += it.toAutoNode() }
        return out
    }

    private fun buildAlbumNodes(
        tracks: List<MusicTrackEntity>,
        prefix: String,
        strings: AutoBrowseStrings
    ): List<AutoBrowseNodeSpec> = tracks.groupBy {
        "${it.albumArtist.ifBlank { it.artist }.ifBlank { strings.unknownArtist }}\u001F${it.album.ifBlank { strings.unknownAlbum }}"
    }.entries.sortedBy { it.value.first().album.lowercase(Locale.ROOT) }.map { (key, list) ->
        val first = list.first()
        folder(
            "$prefix$key",
            first.album.ifBlank { strings.unknownAlbum },
            MediaMetadata.MEDIA_TYPE_ALBUM,
            subtitle = first.albumArtist.ifBlank { first.artist }.ifBlank { strings.unknownArtist },
            artUri = first.albumArtUri ?: first.trackUri,
            browsableStyle = AutoContentStyle.GRID_ITEM,
            playableStyle = AutoContentStyle.LIST_ITEM
        )
    }

    private fun buildAlbumTracks(
        tracks: List<MusicTrackEntity>,
        key: String,
        strings: AutoBrowseStrings
    ): List<AutoBrowseNodeSpec> = tracks.filter {
        "${it.albumArtist.ifBlank { it.artist }.ifBlank { strings.unknownArtist }}\u001F${it.album.ifBlank { strings.unknownAlbum }}" == key
    }.sortedWith(compareBy({ it.discNumber }, { it.trackNumber }, { it.title.lowercase(Locale.ROOT) }))
        .map { it.toAutoNode(strings) }

    private fun buildArtistNodes(
        tracks: List<MusicTrackEntity>,
        prefix: String,
        strings: AutoBrowseStrings
    ): List<AutoBrowseNodeSpec> = tracks.groupBy { it.albumArtist.ifBlank { it.artist }.ifBlank { strings.unknownArtist } }
        .entries.sortedBy { it.key.lowercase(Locale.ROOT) }
        .map { (name, list) ->
            folder("$prefix$name", name, MediaMetadata.MEDIA_TYPE_ARTIST, artUri = list.firstNotNullOfOrNull { it.albumArtUri })
        }

    private fun buildArtistTracks(
        tracks: List<MusicTrackEntity>,
        name: String,
        strings: AutoBrowseStrings
    ): List<AutoBrowseNodeSpec> = tracks.filter {
        it.albumArtist.ifBlank { it.artist }.ifBlank { strings.unknownArtist } == name
    }.map { it.toAutoNode(strings) }

    private fun folder(
        id: String,
        title: String,
        mediaType: Int,
        browsableStyle: AutoContentStyle = AutoContentStyle.LIST_ITEM,
        playableStyle: AutoContentStyle = AutoContentStyle.LIST_ITEM,
        subtitle: String? = null,
        artUri: String? = null
    ) = AutoBrowseNodeSpec(
        mediaId = id,
        title = title,
        subtitle = subtitle,
        artworkSourceUri = artUri,
        isBrowsable = true,
        isPlayable = false,
        mediaType = mediaType,
        browsableStyle = browsableStyle,
        playableStyle = playableStyle
    )

    private fun MusicTrackEntity.toAutoNode(
        strings: AutoBrowseStrings,
        mediaTypeOverride: Int? = null
    ) = AutoBrowseNodeSpec(
        mediaId = "${AutoBrowseIds.PREFIX_TRACK}$trackUri",
        title = title.ifBlank { trackUri.substringAfterLast('/') },
        subtitle = artist.ifBlank { strings.unknownArtist },
        albumTitle = album.ifBlank { strings.unknownAlbum },
        artworkSourceUri = albumArtUri?.takeIf { it.isNotBlank() } ?: trackUri,
        artworkKind = "album",
        artworkBucketId = folderBucketId,
        playableUri = trackUri,
        isBrowsable = false,
        isPlayable = true,
        mediaType = mediaTypeOverride ?: MediaMetadata.MEDIA_TYPE_MUSIC,
        durationMs = durationMs,
        extensionHint = format,
        bucketId = folderBucketId
    )

    private fun AutoVideoEntry.toAutoNode(
        strings: AutoBrowseStrings,
        isJellyfin: Boolean,
        isSmb: Boolean
    ): AutoBrowseNodeSpec {
        val (status, pct) = AutoCompletionMath.compute(savedPositionMs, durationMs)
        val prefix = when {
            isJellyfin -> AutoBrowseIds.PREFIX_JELLYFIN_VIDEO
            isSmb -> AutoBrowseIds.PREFIX_SMB_VIDEO
            else -> AutoBrowseIds.PREFIX_VIDEO
        }
        return AutoBrowseNodeSpec(
            mediaId = "$prefix$uri",
            title = title.substringBeforeLast('.').ifBlank { title },
            subtitle = "${bucketName.ifBlank { strings.tabVideosAudio }} · ${strings.subtitleAudioOnly}",
            artworkSourceUri = artworkUri?.takeIf { it.isNotBlank() } ?: uri,
            artworkKind = "video",
            artworkBucketId = bucketId,
            playableUri = uri,
            isBrowsable = false,
            isPlayable = true,
            mediaType = MediaMetadata.MEDIA_TYPE_VIDEO,
            completionStatus = status,
            completionPercentage = pct,
            isAudioOnlyVideo = true,
            resumePositionMs = savedPositionMs,
            durationMs = durationMs,
            extensionHint = extension,
            bucketId = bucketId
        )
    }

    private fun AudiobookBookTimelineEntity.toAutoNode(): AutoBrowseNodeSpec {
        val (status, pct) = AutoCompletionMath.compute(
            positionMs = globalPositionMs,
            durationMs = totalDurationMs,
            isFinished = statusOverride == "FINISHED"
        )
        return AutoBrowseNodeSpec(
            mediaId = "${AutoBrowseIds.PREFIX_BOOK}$bookKey",
            title = displayTitle,
            subtitle = authorOrFolder.takeIf { it.isNotBlank() },
            artworkSourceUri = coverUri,
            artworkKind = "book",
            artworkBucketId = bucketId,
            isBrowsable = false,
            isPlayable = true,
            mediaType = MediaMetadata.MEDIA_TYPE_AUDIO_BOOK,
            completionStatus = status,
            completionPercentage = pct,
            resumePositionMs = globalPositionMs,
            durationMs = totalDurationMs,
            bucketId = bucketId
        )
    }

    private fun AudiobookshelfPinnedBookEntity.toAutoNode(): AutoBrowseNodeSpec {
        val (status, pct) = AutoCompletionMath.compute(resumePositionMs, durationMs, isFinished)
        return AutoBrowseNodeSpec(
            mediaId = "${AutoBrowseIds.PREFIX_ABS_BOOK}$serverId::$itemId",
            title = title,
            subtitle = authorName.takeIf { it.isNotBlank() },
            artworkSourceUri = AudiobookshelfUriCodec.buildItemCoverUri(
                itemId = itemId,
                serverId = serverId.ifBlank { AudiobookshelfProtocol.DEFAULT_SERVER_ID },
                width = AutoArtworkUriCodecAndValidator.MAX_ART_SIZE_PX
            ),
            artworkKind = "book",
            isBrowsable = false,
            isPlayable = true,
            mediaType = MediaMetadata.MEDIA_TYPE_AUDIO_BOOK,
            completionStatus = status,
            completionPercentage = pct,
            resumePositionMs = resumePositionMs,
            durationMs = durationMs,
            bucketId = "abs:$serverId"
        )
    }

    private fun PodcastEpisodeEntity.toAutoNode(): AutoBrowseNodeSpec {
        val (status, pct) = AutoCompletionMath.compute(playedPositionMs, durationMs, isPlayed)
        return AutoBrowseNodeSpec(
            mediaId = "${AutoBrowseIds.PREFIX_PODCAST_EP}$episodeId",
            title = title,
            subtitle = author.takeIf { it.isNotBlank() },
            artworkSourceUri = artworkUrl.takeIf { it.isNotBlank() },
            artworkKind = "podcast",
            playableUri = localFilePath.takeIf { it.isNotBlank() }?.let { "file://$it" } ?: enclosureUrl,
            isBrowsable = false,
            isPlayable = true,
            mediaType = MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE,
            completionStatus = status,
            completionPercentage = pct,
            resumePositionMs = playedPositionMs,
            durationMs = durationMs
        )
    }

    private fun RadioStationEntity.toAutoNode(hideLogos: Boolean) = AutoBrowseNodeSpec(
        mediaId = "${AutoBrowseIds.PREFIX_RADIO}$stationId",
        title = name,
        subtitle = listOfNotNull(country.takeIf { it.isNotBlank() }, codec.takeIf { it.isNotBlank() }).joinToString(" • ").takeIf { it.isNotBlank() },
        artworkSourceUri = if (hideLogos) null else faviconUrl.takeIf { it.isNotBlank() },
        artworkKind = "radio",
        playableUri = effectiveStreamUrl,
        isBrowsable = false,
        isPlayable = true,
        mediaType = MediaMetadata.MEDIA_TYPE_RADIO_STATION
    )
}
