package com.danielsapps.suite1337.core.music.service

import com.danielsapps.suite1337.core.music.auto.AutoBrowseCatalogSnapshot
import com.danielsapps.suite1337.core.music.auto.AutoBrowseIds
import com.danielsapps.suite1337.core.music.auto.AutoBrowseNodeSpec
import com.danielsapps.suite1337.core.music.auto.AutoBrowseStrings
import com.danielsapps.suite1337.core.music.auto.AutoBrowseTreeEngine
import com.danielsapps.suite1337.core.music.auto.AutoCompletionMath
import com.danielsapps.suite1337.core.music.auto.AutoVideoEntry
import com.danielsapps.suite1337.core.music.auto.CarDashboardPrivacyGuard
import com.danielsapps.suite1337.core.player.PlaylistRecord
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import androidx.media3.common.MediaMetadata
import java.util.Locale

data class AutoVoiceSearchQuery(
    val rawQuery: String,
    val mediaFocus: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val title: String? = null,
    val genre: String? = null,
    val playlist: String? = null
)

sealed interface AutoVoicePlaybackMatch {
    data class ResumeActiveQueue(val record: PlaylistRecord, val resumePositionMs: Long) : AutoVoicePlaybackMatch
    data class PlayMusicTracks(val queueName: String, val tracks: List<MusicTrackEntity>, val startIndex: Int = 0) : AutoVoicePlaybackMatch
    data class PlayRadioStation(val station: RadioStationEntity) : AutoVoicePlaybackMatch
    data class PlayVideoAudio(val queueName: String, val videos: List<AutoVideoEntry>, val startIndex: Int = 0, val resumePositionMs: Long = 0L) : AutoVoicePlaybackMatch
    data class PlayBookTimeline(val bookKey: String, val title: String, val resumePositionMs: Long = 0L) : AutoVoicePlaybackMatch
    data class PlayPodcastEpisode(val episodeId: String, val title: String, val uri: String, val resumePositionMs: Long = 0L) : AutoVoicePlaybackMatch
    data object NoMatch : AutoVoicePlaybackMatch
}

data class AutoVoiceSearchResult(
    val browseResults: List<AutoBrowseNodeSpec>,
    val primaryMatch: AutoVoicePlaybackMatch
)

data class ColdResumptionCandidate(
    val playlistRecord: PlaylistRecord?,
    val mostRecentProgress: PlaybackProgressEntity?,
    val isRadio: Boolean,
    val isVideo: Boolean,
    val resumePositionMs: Long,
    val targetMediaIds: List<String>,
    val startIndex: Int
)

/**
 * Pure-Kotlin voice search matcher (`MEDIA_PLAY_FROM_SEARCH` / `onSearch` / `onGetSearchResult`)
 * and cold-start playback resumption resolver across Music, Trackers/MIDI/Chiptunes, Audiobooks,
 * Podcasts, Live Radio, and Video titles/folders (starting videos strictly in `audioOnlyMode = true`).
 */
object AutoVoiceSearchAndResumptionEngine {

    fun matchVoiceQuery(
        query: AutoVoiceSearchQuery,
        catalog: AutoBrowseCatalogSnapshot,
        settings: AppSettings,
        isPrivacyUnlocked: Boolean,
        unlockedVaultIds: Set<String> = emptySet(),
        strings: AutoBrowseStrings = AutoBrowseStrings(),
        checkDiskNomedia: Boolean = false
    ): AutoVoiceSearchResult {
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
                privateDirPaths = catalog.privateDirPaths,
                checkDiskNomedia = checkDiskNomedia
            )
        }

        val publicTracks = if (AutoBrowseTreeEngine.isMusicTabVisible(settings)) {
            catalog.musicTracks.filter { t ->
                val isRemote = !t.sourceType.equals(MusicTrackEntity.SOURCE_LOCAL, true)
                guard(t.trackUri, t.folderBucketId, t.relativePath, t.isHiddenNomedia, false, isRemote, false)
            }
        } else emptyList()

        val progressByUri = catalog.progressEntries.associateBy { it.mediaUri }
        val publicVideos = if (AutoBrowseTreeEngine.isVideosTabVisible(settings)) {
            (catalog.localVideos + catalog.jellyfinVideos + catalog.smbVideoFolders.flatMap { sf ->
                sf.videos.map { v -> v.copy(isLanItem = true, isLanTiedToHidden = sf.tieToHiddenToggle) }
            }).filter { v ->
                guard(v.uri, v.bucketId, v.relativePath, v.isHiddenNomedia, v.isHiddenFile, v.isLanItem, v.isLanTiedToHidden)
            }.map { v ->
                val p = progressByUri[v.uri]
                if (p != null) v.copy(savedPositionMs = maxOf(v.savedPositionMs, p.positionMs), updatedAtMs = maxOf(v.updatedAtMs, p.updatedAtMs)) else v
            }
        } else emptyList()

        val publicRadio = if (AutoBrowseTreeEngine.isLiveRadioTabVisible(settings)) {
            catalog.radioStations + catalog.radioTopCountryStations
        } else emptyList()

        val publicBooks = if (AutoBrowseTreeEngine.isBooksPodcastsTabVisible(settings)) {
            catalog.audiobookTimelines.filter { b ->
                guard(b.coverUri ?: b.bucketId, b.bucketId, "", false, false, b.bucketId.startsWith("abs:"), false)
            }
        } else emptyList()

        val publicEpisodes = if (settings.isFeatureVisible(AppFeature.PODCASTS)) catalog.podcastEpisodes else emptyList()

        val cleanRaw = query.rawQuery.trim().lowercase(Locale.ROOT)
        val focus = query.mediaFocus?.trim()?.lowercase(Locale.ROOT).orEmpty()

        // Blank query: resume active queue if permitted, else favorites/all music
        if (cleanRaw.isEmpty() && query.artist.isNullOrBlank() && query.album.isNullOrBlank() &&
            query.title.isNullOrBlank() && query.genre.isNullOrBlank() && query.playlist.isNullOrBlank()
        ) {
            val active = catalog.activeQueue
            if (active != null && active.currentTrackUri != null &&
                guard(active.currentTrackUri, active.sourceFolderId, "", false, false, false, false)
            ) {
                val pos = maxOf(active.currentPositionMs, progressByUri[active.currentTrackUri]?.positionMs ?: 0L)
                return AutoVoiceSearchResult(
                    browseResults = listOf(
                        AutoBrowseNodeSpec(
                            mediaId = AutoBrowseIds.NODE_RESUME_ACTIVE,
                            title = strings.nodeResumeActive,
                            subtitle = active.name,
                            isBrowsable = false,
                            isPlayable = true,
                            mediaType = MediaMetadata.MEDIA_TYPE_MUSIC,
                            resumePositionMs = pos
                        )
                    ),
                    primaryMatch = AutoVoicePlaybackMatch.ResumeActiveQueue(active, pos)
                )
            }
            val favs = publicTracks.filter { it.isFavorite || it.trackUri in settings.favoriteUris }
            val fallback = favs.ifEmpty { publicTracks }.take(50)
            return if (fallback.isNotEmpty()) {
                AutoVoiceSearchResult(
                    browseResults = fallback.map { it.toSearchNode(strings) },
                    primaryMatch = AutoVoicePlaybackMatch.PlayMusicTracks(strings.nodeFavorites, fallback)
                )
            } else {
                AutoVoiceSearchResult(emptyList(), AutoVoicePlaybackMatch.NoMatch)
            }
        }

        // Structured EXTRA_MEDIA_FOCUS matching
        if (focus.isNotEmpty()) {
            val structured = matchStructuredFocus(
                focus, query, publicTracks, publicVideos, publicRadio, publicBooks, publicEpisodes, catalog, strings
            )
            if (structured != null) return structured
        }

        // Multi-domain unstructured scoring
        data class ScoredMatch(val score: Int, val node: AutoBrowseNodeSpec, val match: AutoVoicePlaybackMatch)
        val scored = ArrayList<ScoredMatch>()
        val terms = cleanRaw.split(Regex("\\s+")).filter { it.isNotBlank() }

        fun scoreText(target: String, exactBonus: Int = 100, containsBonus: Int = 60): Int {
            val lower = target.lowercase(Locale.ROOT)
            if (lower.isBlank()) return 0
            if (lower == cleanRaw) return exactBonus
            if (cleanRaw.isNotEmpty() && lower.contains(cleanRaw)) return containsBonus
            if (terms.isNotEmpty() && terms.all { lower.contains(it) }) return 40
            return 0
        }

        // Music tracks / trackers / MIDI / chiptunes
        for (t in publicTracks) {
            val s = maxOf(
                scoreText(t.title, 110, 65),
                scoreText(t.artist, 85, 50),
                scoreText(t.album, 80, 48),
                scoreText(t.genre, 60, 35)
            )
            if (s > 0) {
                scored += ScoredMatch(
                    s,
                    t.toSearchNode(strings),
                    AutoVoicePlaybackMatch.PlayMusicTracks(t.title, listOf(t))
                )
            }
        }

        // Playlists & Smart Playlists
        for (pl in catalog.smartPlaylists + catalog.userPlaylists) {
            val s = scoreText(pl.name, 105, 62)
            if (s > 0) {
                val byUri = publicTracks.associateBy { it.trackUri }
                val tracks = pl.trackUris.mapNotNull { byUri[it] }
                if (tracks.isNotEmpty()) {
                    scored += ScoredMatch(
                        s,
                        AutoBrowseNodeSpec(
                            mediaId = "${if (pl.isSmartPlaylist) AutoBrowseIds.PREFIX_SMART else AutoBrowseIds.PREFIX_PLAYLIST}${pl.playlistId}",
                            title = pl.name,
                            isBrowsable = true,
                            isPlayable = true,
                            mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST
                        ),
                        AutoVoicePlaybackMatch.PlayMusicTracks(pl.name, tracks)
                    )
                }
            }
        }

        // Audiobooks
        for (b in publicBooks) {
            val s = maxOf(scoreText(b.displayTitle, 112, 68), scoreText(b.authorOrFolder, 82, 46))
            if (s > 0) {
                val (st, pct) = AutoCompletionMath.compute(b.globalPositionMs, b.totalDurationMs, b.statusOverride == "FINISHED")
                scored += ScoredMatch(
                    s,
                    AutoBrowseNodeSpec(
                        mediaId = "${AutoBrowseIds.PREFIX_BOOK}${b.bookKey}",
                        title = b.displayTitle,
                        subtitle = b.authorOrFolder.takeIf { it.isNotBlank() },
                        isBrowsable = false,
                        isPlayable = true,
                        mediaType = MediaMetadata.MEDIA_TYPE_AUDIO_BOOK,
                        completionStatus = st,
                        completionPercentage = pct,
                        resumePositionMs = b.globalPositionMs
                    ),
                    AutoVoicePlaybackMatch.PlayBookTimeline(b.bookKey, b.displayTitle, b.globalPositionMs)
                )
            }
        }

        // Podcasts
        for (ep in publicEpisodes) {
            val s = maxOf(scoreText(ep.title, 106, 62), scoreText(ep.author, 78, 44))
            if (s > 0) {
                val (st, pct) = AutoCompletionMath.compute(ep.playedPositionMs, ep.durationMs, ep.isPlayed)
                val uri = ep.localFilePath.takeIf { it.isNotBlank() }?.let { "file://$it" } ?: ep.enclosureUrl
                scored += ScoredMatch(
                    s,
                    AutoBrowseNodeSpec(
                        mediaId = "${AutoBrowseIds.PREFIX_PODCAST_EP}${ep.episodeId}",
                        title = ep.title,
                        subtitle = ep.author.takeIf { it.isNotBlank() },
                        playableUri = uri,
                        isBrowsable = false,
                        isPlayable = true,
                        mediaType = MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE,
                        completionStatus = st,
                        completionPercentage = pct,
                        resumePositionMs = ep.playedPositionMs
                    ),
                    AutoVoicePlaybackMatch.PlayPodcastEpisode(ep.episodeId, ep.title, uri, ep.playedPositionMs)
                )
            }
        }

        // Live Radio
        for (r in publicRadio.distinctBy { it.stationId }) {
            val s = maxOf(scoreText(r.name, 108, 66), scoreText(r.tagsCsv, 58, 32))
            if (s > 0) {
                scored += ScoredMatch(
                    s,
                    AutoBrowseNodeSpec(
                        mediaId = "${AutoBrowseIds.PREFIX_RADIO}${r.stationId}",
                        title = r.name,
                        subtitle = r.country.takeIf { it.isNotBlank() },
                        playableUri = r.effectiveStreamUrl,
                        isBrowsable = false,
                        isPlayable = true,
                        mediaType = MediaMetadata.MEDIA_TYPE_RADIO_STATION
                    ),
                    AutoVoicePlaybackMatch.PlayRadioStation(r)
                )
            }
        }

        // Video titles (audio-only mode!)
        for (v in publicVideos) {
            val titleClean = v.title.substringBeforeLast('.').ifBlank { v.title }
            val s = scoreText(titleClean, 114, 68)
            if (s > 0) {
                val (st, pct) = AutoCompletionMath.compute(v.savedPositionMs, v.durationMs)
                scored += ScoredMatch(
                    s,
                    AutoBrowseNodeSpec(
                        mediaId = "${AutoBrowseIds.PREFIX_VIDEO}${v.uri}",
                        title = titleClean,
                        subtitle = "${v.bucketName} · ${strings.subtitleAudioOnly}",
                        playableUri = v.uri,
                        isBrowsable = false,
                        isPlayable = true,
                        mediaType = MediaMetadata.MEDIA_TYPE_VIDEO,
                        completionStatus = st,
                        completionPercentage = pct,
                        isAudioOnlyVideo = true,
                        resumePositionMs = v.savedPositionMs
                    ),
                    AutoVoicePlaybackMatch.PlayVideoAudio(titleClean, listOf(v), startIndex = 0, resumePositionMs = v.savedPositionMs)
                )
            }
        }

        // Video folders (sequential audio-only folder queue!)
        for ((bucketId, vids) in publicVideos.groupBy { it.bucketId }) {
            val folderName = vids.first().bucketName
            val s = scoreText(folderName, 100, 60)
            if (s > 0) {
                scored += ScoredMatch(
                    s,
                    AutoBrowseNodeSpec(
                        mediaId = "${AutoBrowseIds.PREFIX_VIDEO_FOLDER}$bucketId",
                        title = folderName,
                        subtitle = strings.subtitleAudioOnly,
                        isBrowsable = true,
                        isPlayable = true,
                        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS,
                        isAudioOnlyVideo = true
                    ),
                    AutoVoicePlaybackMatch.PlayVideoAudio(folderName, vids, startIndex = 0, resumePositionMs = 0L)
                )
            }
        }

        if (scored.isEmpty()) return AutoVoiceSearchResult(emptyList(), AutoVoicePlaybackMatch.NoMatch)
        val sorted = scored.sortedByDescending { it.score }
        val browse = sorted.distinctBy { it.node.mediaId }.take(40).map { it.node }
        val primary = sorted.first().match
        return AutoVoiceSearchResult(browse, primary)
    }

    private fun matchStructuredFocus(
        focus: String,
        query: AutoVoiceSearchQuery,
        tracks: List<MusicTrackEntity>,
        videos: List<AutoVideoEntry>,
        radios: List<RadioStationEntity>,
        books: List<com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity>,
        episodes: List<com.danielsapps.suite1337.data.local.PodcastEpisodeEntity>,
        catalog: AutoBrowseCatalogSnapshot,
        strings: AutoBrowseStrings
    ): AutoVoiceSearchResult? {
        return when {
            focus.contains("artist") && !query.artist.isNullOrBlank() -> {
                val target = query.artist.trim().lowercase(Locale.ROOT)
                val matched = tracks.filter {
                    it.artist.lowercase(Locale.ROOT).contains(target) ||
                        it.albumArtist.lowercase(Locale.ROOT).contains(target)
                }
                if (matched.isEmpty()) null else AutoVoiceSearchResult(
                    matched.take(40).map { it.toSearchNode(strings) },
                    AutoVoicePlaybackMatch.PlayMusicTracks(query.artist, matched)
                )
            }
            focus.contains("album") && !query.album.isNullOrBlank() -> {
                val target = query.album.trim().lowercase(Locale.ROOT)
                val matched = tracks.filter { it.album.lowercase(Locale.ROOT).contains(target) }
                if (matched.isEmpty()) null else AutoVoiceSearchResult(
                    matched.take(40).map { it.toSearchNode(strings) },
                    AutoVoicePlaybackMatch.PlayMusicTracks(query.album, matched)
                )
            }
            focus.contains("playlist") && !query.playlist.isNullOrBlank() -> {
                val target = query.playlist.trim().lowercase(Locale.ROOT)
                val pl = (catalog.smartPlaylists + catalog.userPlaylists)
                    .firstOrNull { it.name.lowercase(Locale.ROOT).contains(target) }
                    ?: return null
                val byUri = tracks.associateBy { it.trackUri }
                val matched = pl.trackUris.mapNotNull { byUri[it] }
                if (matched.isEmpty()) null else AutoVoiceSearchResult(
                    matched.take(40).map { it.toSearchNode(strings) },
                    AutoVoicePlaybackMatch.PlayMusicTracks(pl.name, matched)
                )
            }
            focus.contains("genre") && !query.genre.isNullOrBlank() -> {
                val target = query.genre.trim().lowercase(Locale.ROOT)
                val matched = tracks.filter { it.genre.lowercase(Locale.ROOT).contains(target) }
                if (matched.isEmpty()) null else AutoVoiceSearchResult(
                    matched.take(40).map { it.toSearchNode(strings) },
                    AutoVoicePlaybackMatch.PlayMusicTracks(query.genre, matched)
                )
            }
            focus.contains("video") -> {
                val target = (query.title ?: query.rawQuery).trim().lowercase(Locale.ROOT)
                val matched = videos.filter { it.title.lowercase(Locale.ROOT).contains(target) }
                if (matched.isEmpty()) null else AutoVoiceSearchResult(
                    matched.take(20).map { v ->
                        AutoBrowseNodeSpec(
                            mediaId = "${AutoBrowseIds.PREFIX_VIDEO}${v.uri}",
                            title = v.title.substringBeforeLast('.'),
                            subtitle = strings.subtitleAudioOnly,
                            playableUri = v.uri,
                            isBrowsable = false,
                            isPlayable = true,
                            mediaType = MediaMetadata.MEDIA_TYPE_VIDEO,
                            isAudioOnlyVideo = true,
                            resumePositionMs = v.savedPositionMs
                        )
                    },
                    AutoVoicePlaybackMatch.PlayVideoAudio(matched.first().title.substringBeforeLast('.'), matched, 0, matched.first().savedPositionMs)
                )
            }
            focus.contains("radio") -> {
                val target = (query.title ?: query.rawQuery).trim().lowercase(Locale.ROOT)
                val matched = radios.firstOrNull { it.name.lowercase(Locale.ROOT).contains(target) } ?: return null
                AutoVoiceSearchResult(
                    listOf(
                        AutoBrowseNodeSpec(
                            mediaId = "${AutoBrowseIds.PREFIX_RADIO}${matched.stationId}",
                            title = matched.name,
                            playableUri = matched.effectiveStreamUrl,
                            isBrowsable = false,
                            isPlayable = true,
                            mediaType = MediaMetadata.MEDIA_TYPE_RADIO_STATION
                        )
                    ),
                    AutoVoicePlaybackMatch.PlayRadioStation(matched)
                )
            }
            focus.contains("audio") && !query.title.isNullOrBlank() -> {
                val target = query.title.trim().lowercase(Locale.ROOT)
                val matchedVideo = videos.firstOrNull { it.title.lowercase(Locale.ROOT).contains(target) }
                val matchedTrack = tracks.firstOrNull { it.title.lowercase(Locale.ROOT).contains(target) }
                val matchedBook = books.firstOrNull { it.displayTitle.lowercase(Locale.ROOT).contains(target) }
                val matchedEp = episodes.firstOrNull { it.title.lowercase(Locale.ROOT).contains(target) }
                when {
                    matchedTrack != null -> AutoVoiceSearchResult(
                        listOf(matchedTrack.toSearchNode(strings)),
                        AutoVoicePlaybackMatch.PlayMusicTracks(matchedTrack.title, listOf(matchedTrack))
                    )
                    matchedBook != null -> AutoVoiceSearchResult(
                        listOf(
                            AutoBrowseNodeSpec(
                                mediaId = "${AutoBrowseIds.PREFIX_BOOK}${matchedBook.bookKey}",
                                title = matchedBook.displayTitle,
                                isBrowsable = false,
                                isPlayable = true,
                                mediaType = MediaMetadata.MEDIA_TYPE_AUDIO_BOOK,
                                resumePositionMs = matchedBook.globalPositionMs
                            )
                        ),
                        AutoVoicePlaybackMatch.PlayBookTimeline(matchedBook.bookKey, matchedBook.displayTitle, matchedBook.globalPositionMs)
                    )
                    matchedEp != null -> {
                        val epUri = matchedEp.localFilePath.takeIf { it.isNotBlank() }?.let { "file://$it" } ?: matchedEp.enclosureUrl
                        AutoVoiceSearchResult(
                            listOf(
                                AutoBrowseNodeSpec(
                                    mediaId = "${AutoBrowseIds.PREFIX_PODCAST_EP}${matchedEp.episodeId}",
                                    title = matchedEp.title,
                                    playableUri = epUri,
                                    isBrowsable = false,
                                    isPlayable = true,
                                    mediaType = MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE,
                                    resumePositionMs = matchedEp.playedPositionMs
                                )
                            ),
                            AutoVoicePlaybackMatch.PlayPodcastEpisode(matchedEp.episodeId, matchedEp.title, epUri, matchedEp.playedPositionMs)
                        )
                    }
                    matchedVideo != null -> AutoVoiceSearchResult(
                        listOf(
                            AutoBrowseNodeSpec(
                                mediaId = "${AutoBrowseIds.PREFIX_VIDEO}${matchedVideo.uri}",
                                title = matchedVideo.title.substringBeforeLast('.'),
                                subtitle = strings.subtitleAudioOnly,
                                playableUri = matchedVideo.uri,
                                isBrowsable = false,
                                isPlayable = true,
                                mediaType = MediaMetadata.MEDIA_TYPE_VIDEO,
                                isAudioOnlyVideo = true,
                                resumePositionMs = matchedVideo.savedPositionMs
                            )
                        ),
                        AutoVoicePlaybackMatch.PlayVideoAudio(matchedVideo.title.substringBeforeLast('.'), listOf(matchedVideo), 0, matchedVideo.savedPositionMs)
                    )
                    else -> null
                }
            }
            else -> null
        }
    }

    fun resolveColdResumption(
        activeQueue: PlaylistRecord?,
        recentProgress: List<PlaybackProgressEntity>,
        settings: AppSettings,
        isPrivacyUnlocked: Boolean,
        unlockedVaultIds: Set<String> = emptySet(),
        privateDirPaths: Set<String> = emptySet()
    ): ColdResumptionCandidate? {
        val progressByUri = recentProgress.associateBy { it.mediaUri }
        if (activeQueue != null && activeQueue.activeTrackUris.isNotEmpty()) {
            val isRadio = activeQueue.playlistId.startsWith(AutoBrowseIds.PREFIX_RADIO)
            val isVideo = activeQueue.playlistId.startsWith("video_bg:") || activeQueue.playlistId.startsWith(AutoBrowseIds.PREFIX_VIDEO)
            if ((!isRadio || AutoBrowseTreeEngine.isLiveRadioTabVisible(settings)) &&
                (!isVideo || AutoBrowseTreeEngine.isVideosTabVisible(settings))
            ) {
                val permittedUris = activeQueue.activeTrackUris.filter { uri ->
                    isRadio || CarDashboardPrivacyGuard.isItemPermitted(
                        uriOrPath = uri,
                        bucketId = activeQueue.sourceFolderId,
                        settings = settings,
                        isPrivacyUnlocked = isPrivacyUnlocked,
                        unlockedVaultIds = unlockedVaultIds,
                        privateDirPaths = privateDirPaths
                    )
                }
                if (permittedUris.isNotEmpty()) {
                    val idx = activeQueue.currentTrackIndex.coerceIn(0, permittedUris.lastIndex)
                    val curUri = permittedUris[idx]
                    val freshestPos = if (isRadio) 0L else maxOf(
                        activeQueue.currentPositionMs.coerceAtLeast(0L),
                        progressByUri[curUri]?.positionMs?.coerceAtLeast(0L) ?: 0L
                    )
                    return ColdResumptionCandidate(
                        playlistRecord = activeQueue,
                        mostRecentProgress = progressByUri[curUri],
                        isRadio = isRadio,
                        isVideo = isVideo,
                        resumePositionMs = freshestPos,
                        targetMediaIds = permittedUris,
                        startIndex = idx
                    )
                }
            }
        }

        val fallback = recentProgress
            .sortedByDescending { it.updatedAtMs }
            .firstOrNull { p ->
                CarDashboardPrivacyGuard.isItemPermitted(
                    uriOrPath = p.mediaUri,
                    bucketId = p.bucketId,
                    settings = settings,
                    isPrivacyUnlocked = isPrivacyUnlocked,
                    unlockedVaultIds = unlockedVaultIds,
                    privateDirPaths = privateDirPaths
                )
            } ?: return null

        val lowerUri = fallback.mediaUri.lowercase(Locale.ROOT)
        val isVideo = lowerUri.endsWith(".mp4") || lowerUri.endsWith(".mkv") || lowerUri.endsWith(".avi") ||
            lowerUri.endsWith(".wmv") || lowerUri.endsWith(".mov") || lowerUri.endsWith(".webm") ||
            lowerUri.startsWith("jellyfin-video://")
        if (isVideo && !AutoBrowseTreeEngine.isVideosTabVisible(settings)) return null
        return ColdResumptionCandidate(
            playlistRecord = null,
            mostRecentProgress = fallback,
            isRadio = false,
            isVideo = isVideo,
            resumePositionMs = fallback.positionMs.coerceAtLeast(0L),
            targetMediaIds = listOf(fallback.mediaUri),
            startIndex = 0
        )
    }

    private fun MusicTrackEntity.toSearchNode(strings: AutoBrowseStrings) = AutoBrowseNodeSpec(
        mediaId = "${AutoBrowseIds.PREFIX_TRACK}$trackUri",
        title = title.ifBlank { trackUri.substringAfterLast('/') },
        subtitle = artist.ifBlank { strings.unknownArtist },
        albumTitle = album.ifBlank { strings.unknownAlbum },
        artworkSourceUri = albumArtUri?.takeIf { it.isNotBlank() } ?: trackUri,
        playableUri = trackUri,
        isBrowsable = false,
        isPlayable = true,
        mediaType = MediaMetadata.MEDIA_TYPE_MUSIC,
        durationMs = durationMs
    )
}
