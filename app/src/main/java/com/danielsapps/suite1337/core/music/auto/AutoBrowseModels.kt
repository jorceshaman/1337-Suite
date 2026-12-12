package com.danielsapps.suite1337.core.music.auto

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants

/** Canonical Android Auto MediaLibraryService node IDs and URI prefixes. */
object AutoBrowseIds {
    const val NODE_ROOT = "auto:root"

    // 5 Driver-Optimized Root Tabs
    const val TAB_FOR_YOU = "auto:tab:for_you"
    const val TAB_MUSIC = "auto:tab:music"
    const val TAB_VIDEOS_AUDIO = "auto:tab:videos_audio"
    const val TAB_AUDIOBOOKS_PODCASTS = "auto:tab:audiobooks_podcasts"
    const val TAB_LIVE_RADIO = "auto:tab:live_radio"

    // Tab 1: For You
    const val NODE_RESUME_ACTIVE = "auto:foryou:resume"
    const val NODE_FOR_YOU_VIDEOS = "auto:foryou:videos"
    const val NODE_FOR_YOU_BOOKS_PODCASTS = "auto:foryou:books_podcasts"
    const val NODE_FOR_YOU_RECENT_RADIO = "auto:foryou:recent_radio"
    const val NODE_FOR_YOU_RECENT_MUSIC = "auto:foryou:recent_music"

    // Tab 2: Music
    const val NODE_SMART_PLAYLISTS = "node:smart_playlists"
    const val NODE_PLAYLISTS = "node:playlists"
    const val NODE_MUSIC_FOLDERS = "auto:music:folders"
    const val NODE_ALBUMS = "node:albums"
    const val NODE_ARTISTS = "node:artists"
    const val NODE_FAVORITES = "node:favorites"
    const val NODE_TRACKERS_MIDI = "auto:music:trackers_midi"
    const val NODE_NAVIDROME = "auto:music:navidrome"
    const val NODE_NAVIDROME_ALBUMS = "auto:music:navidrome:albums"
    const val NODE_NAVIDROME_ARTISTS = "auto:music:navidrome:artists"
    const val NODE_NAVIDROME_FAVORITES = "auto:music:navidrome:favorites"

    // Tab 3: Videos (Audio)
    const val NODE_VIDEOS_CONTINUE = "auto:videos:continue"
    const val NODE_VIDEO_FOLDERS = "auto:videos:folders"
    const val NODE_VIDEOS_RECENT = "auto:videos:recent"
    const val NODE_VIDEOS_FAVORITES = "auto:videos:favorites"
    const val NODE_VIDEOS_REMOTE = "auto:videos:remote"
    const val NODE_VIDEOS_JELLYFIN = "auto:videos:jellyfin"
    const val NODE_VIDEOS_SMB_FOLDERS = "auto:videos:smb_folders"

    // Tab 4: Audiobooks & Podcasts
    const val NODE_BOOKS_STARTED = "auto:books:started"
    const val NODE_BOOKS_NEW = "auto:books:new"
    const val NODE_BOOKS_ALL = "auto:books:all"
    const val NODE_PODCASTS = "auto:books:podcasts"
    const val NODE_PODCASTS_RECENT = "auto:books:podcasts:recent"
    const val NODE_AUDIOBOOKSHELF = "auto:books:audiobookshelf"

    // Tab 5: Live Radio
    const val NODE_RADIO_FAV_FOLDERS = "auto:radio:fav_folders"
    const val NODE_RADIO_RECENT = "auto:radio:recent"
    const val NODE_RADIO_TOP_COUNTRY = "auto:radio:top_country"
    const val NODE_INTERNET_RADIO = "node:internet_radio"

    // Prefixes for playable items & dynamic child folders
    const val PREFIX_SMART = "smart:"
    const val PREFIX_PLAYLIST = "pl:"
    const val PREFIX_MUSIC_FOLDER = "mfolder:"
    const val PREFIX_ALBUM = "alb:"
    const val PREFIX_ARTIST = "art:"
    const val PREFIX_NAVIDROME_ALBUM = "nd:alb:"
    const val PREFIX_NAVIDROME_ARTIST = "nd:art:"
    const val PREFIX_TRACK = "trk:"
    const val PREFIX_VIDEO = "vid:"
    const val PREFIX_VIDEO_FOLDER = "vidfolder:"
    const val PREFIX_JELLYFIN_VIDEO = "jf:"
    const val PREFIX_SMB_FOLDER = "smb:folder:"
    const val PREFIX_SMB_VIDEO = "smb:vid:"
    const val PREFIX_BOOK = "book:"
    const val PREFIX_ABS_BOOK = "abs:"
    const val PREFIX_PODCAST_SHOW = "podshow:"
    const val PREFIX_PODCAST_EP = "pod:"
    const val PREFIX_RADIO = "radio:"
    const val PREFIX_RADIO_FOLDER = "radiofolder:"
}

enum class AutoContentStyle(val mediaConstantsValue: Int) {
    LIST_ITEM(1),
    GRID_ITEM(2),
    CATEGORY_LIST_ITEM(3),
    CATEGORY_GRID_ITEM(4)
}

enum class AutoCompletionStatus(val mediaConstantsValue: Int) {
    NOT_PLAYED(0),
    PARTIALLY_PLAYED(1),
    FULLY_PLAYED(2)
}

data class AutoBrowseStrings(
    val appNameShort: String = "1337 Suite",
    val tabForYou: String = "For You",
    val tabMusic: String = "Music",
    val tabVideosAudio: String = "Videos (Audio)",
    val tabAudiobooksPodcasts: String = "Audiobooks & Podcasts",
    val tabLiveRadio: String = "Live Radio",
    val nodeResumeActive: String = "Resume Active Queue",
    val nodeContinueVideos: String = "Continue Listening (Videos)",
    val nodeInProgressBooksPodcasts: String = "In-Progress Audiobooks & Podcasts",
    val nodeRecentRadio: String = "Recent Radio Stations",
    val nodeRecentMusic: String = "Recently Played Music",
    val nodeSmartPlaylists: String = "Smart Playlists",
    val nodePlaylists: String = "Playlists",
    val nodeMusicFolders: String = "Music Folders",
    val nodeAlbums: String = "Albums",
    val nodeArtists: String = "Artists",
    val nodeFavorites: String = "Favorites",
    val nodeTrackersMidiChiptunes: String = "Trackers, MIDI & Chiptunes",
    val nodeNavidrome: String = "Navidrome Library",
    val nodeNavidromeAlbums: String = "Navidrome Albums",
    val nodeNavidromeArtists: String = "Navidrome Artists",
    val nodeNavidromeFavorites: String = "Navidrome Favorites",
    val nodeVideoFolders: String = "Video Folders",
    val nodeRecentVideos: String = "Recent Videos",
    val nodeFavoriteVideos: String = "Favorite Videos",
    val nodeRemoteVideos: String = "Remote Video Audio",
    val nodeJellyfinVideos: String = "Jellyfin (Continue Watching & Recent)",
    val nodeSmbVideoFolders: String = "SMB Video Folders",
    val subtitleAudioOnly: String = "Audio Only",
    val nodeBooksStarted: String = "Started / In Progress",
    val nodeBooksNew: String = "New Audiobooks",
    val nodeBooksAll: String = "All Audiobooks",
    val nodePodcasts: String = "Podcasts",
    val nodePodcastsRecent: String = "Recent & Downloaded Episodes",
    val nodeAudiobookshelf: String = "Audiobookshelf",
    val nodeRadioFavoritesFolders: String = "Favorite Stations & Folders",
    val nodeRadioRecentlyTuned: String = "Recently Tuned",
    val nodeRadioTopCountry: String = "Top & Local Country Stations",
    val radioFolderLabel: (String) -> String = { "Folder: $it" },
    val unknownArtist: String = "Unknown Artist",
    val unknownAlbum: String = "Unknown Album",
    val unknownGenre: String = "Unknown Genre"
)

data class AutoBrowseNodeSpec(
    val mediaId: String,
    val title: String,
    val subtitle: String? = null,
    val albumTitle: String? = null,
    val artworkSourceUri: String? = null,
    val artworkKind: String = "album",
    val artworkBucketId: String? = null,
    val playableUri: String? = null,
    val isBrowsable: Boolean,
    val isPlayable: Boolean,
    val mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    val browsableStyle: AutoContentStyle? = null,
    val playableStyle: AutoContentStyle? = null,
    val completionStatus: AutoCompletionStatus? = null,
    val completionPercentage: Double? = null,
    val isAudioOnlyVideo: Boolean = false,
    val resumePositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val extensionHint: String = "",
    val bucketId: String? = null
)

object AutoCompletionMath {
    fun compute(
        positionMs: Long,
        durationMs: Long,
        isFinished: Boolean = false
    ): Pair<AutoCompletionStatus, Double> {
        if (isFinished || (durationMs > 0L && positionMs > 0L && positionMs >= durationMs - 2_000L)) {
            return AutoCompletionStatus.FULLY_PLAYED to 1.0
        }
        if (positionMs > 0L && durationMs > 0L) {
            return AutoCompletionStatus.PARTIALLY_PLAYED to (positionMs.toDouble() / durationMs.toDouble()).coerceIn(0.01, 0.99)
        }
        if (positionMs > 0L) {
            return AutoCompletionStatus.PARTIALLY_PLAYED to 0.5
        }
        return AutoCompletionStatus.NOT_PLAYED to 0.0
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
fun AutoBrowseNodeSpec.toMedia3Item(
    artworkUriConverter: (sourceUri: String?, kind: String, bucketId: String?) -> Uri? = { _, _, _ -> null }
): MediaItem {
    val extras = Bundle().apply {
        browsableStyle?.let {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, it.mediaConstantsValue)
        }
        playableStyle?.let {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, it.mediaConstantsValue)
        }
        completionStatus?.let {
            putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, it.mediaConstantsValue)
        }
        completionPercentage?.let {
            putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, it.coerceIn(0.0, 1.0))
        }
        if (isAudioOnlyVideo) {
            putBoolean(EXTRA_AUDIO_ONLY_VIDEO, true)
        }
        if (resumePositionMs > 0L) {
            putLong(EXTRA_RESUME_POSITION_MS, resumePositionMs)
        }
    }
    val metaBuilder = MediaMetadata.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setAlbumTitle(albumTitle)
        .setArtist(subtitle)
        .setIsBrowsable(isBrowsable)
        .setIsPlayable(isPlayable)
        .setMediaType(mediaType)
        .setArtworkUri(artworkUriConverter(artworkSourceUri, artworkKind, artworkBucketId))
        .setExtras(extras)
    val builder = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(metaBuilder.build())
    playableUri?.takeIf { it.isNotBlank() }?.let { raw ->
        runCatching { Uri.parse(raw) }.getOrNull()?.let { builder.setUri(it) }
    }
    return builder.build()
}

const val EXTRA_AUDIO_ONLY_VIDEO = "com.danielsapps.suite1337.extra.AUTO_AUDIO_ONLY_VIDEO"
const val EXTRA_RESUME_POSITION_MS = "com.danielsapps.suite1337.extra.AUTO_RESUME_POSITION_MS"
