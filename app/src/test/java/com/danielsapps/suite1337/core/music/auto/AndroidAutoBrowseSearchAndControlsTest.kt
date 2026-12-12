package com.danielsapps.suite1337.core.music.auto

import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.music.service.AutoVoicePlaybackMatch
import com.danielsapps.suite1337.core.music.service.AutoVoiceSearchAndResumptionEngine
import com.danielsapps.suite1337.core.music.service.AutoVoiceSearchQuery
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.player.VoiceFocusMode
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.danielsapps.suite1337.data.local.PodcastEpisodeEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.ui.settings.SettingsCategory
import com.danielsapps.suite1337.ui.settings.SettingsSearchCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidAutoBrowseSearchAndControlsTest {

    private fun sampleSnapshot(): AutoBrowseCatalogSnapshot {
        val publicTrack = MusicTrackEntity(
            trackUri = "file:///storage/emulated/0/Music/Rock/song1.flac",
            title = "Highway Star",
            artist = "Deep Purple",
            albumArtist = "Deep Purple",
            album = "Machine Head",
            genre = "Rock",
            format = "FLAC",
            durationMs = 360_000L,
            folderBucketId = "bucket_rock",
            folderBucketName = "Rock",
            isFavorite = true,
            lastPlayedAtMs = 5_000L
        )
        val trackerTrack = MusicTrackEntity(
            trackUri = "file:///storage/emulated/0/Trackers/keygen.xm",
            title = "Razor Keygen",
            artist = "Dubmood",
            albumArtist = "Dubmood",
            album = "Chiptunes",
            format = "XM",
            durationMs = 150_000L,
            folderBucketId = "bucket_trackers",
            folderBucketName = "Trackers"
        )
        val hiddenTrack = MusicTrackEntity(
            trackUri = "file:///storage/emulated/0/.secret/private.mp3",
            title = "Secret Track",
            artist = "Hidden",
            albumArtist = "Hidden",
            album = "Vault",
            format = "MP3",
            folderBucketId = "bucket_hidden",
            folderBucketName = ".secret",
            isHiddenNomedia = true
        )
        val excludedTrack = publicTrack.copy(
            trackUri = "file:///storage/emulated/0/Excluded/skip.mp3",
            title = "Excluded Song",
            folderBucketId = "bucket_excluded",
            folderBucketName = "Excluded"
        )
        val publicVideo = AutoVideoEntry(
            uri = "file:///storage/emulated/0/Movies/Podcasts/road_trip_ep1.mp4",
            title = "Road Trip Episode 1.mp4",
            bucketId = "vid_podcasts",
            bucketName = "Video Podcasts",
            durationMs = 1_000_000L,
            dateModifiedSec = 100L,
            isFavorite = true
        )
        val hiddenVideo = AutoVideoEntry(
            uri = "file:///storage/emulated/0/Movies/.private/secret_vid.mkv",
            title = "Secret Clip.mkv",
            bucketId = "vid_private",
            bucketName = ".private",
            isHiddenNomedia = true,
            isHiddenFile = true
        )
        val jellyfinVideo = AutoVideoEntry(
            uri = "jellyfin-video://default/item42",
            title = "SciFi Documentary.mkv",
            bucketId = "jellyfin:default",
            bucketName = "Jellyfin",
            durationMs = 2_400_000L,
            isLanItem = true,
            savedPositionMs = 600_000L,
            updatedAtMs = 9_999L
        )
        val smbFolder = AutoSmbVideoFolder(
            folderId = "smb_f1",
            mountId = "smb_nas",
            remotePath = "/videos/Lectures",
            displayName = "Lectures",
            serverDisplayName = "KESTREL04",
            tieToHiddenToggle = false,
            videos = listOf(
                AutoVideoEntry(
                    uri = "smb://smb_nas/videos/Lectures/cs101.mp4",
                    title = "CS101 Lecture.mp4",
                    bucketId = "lan:smb_f1",
                    bucketName = "Lectures",
                    relativePath = "/videos/Lectures/cs101.mp4",
                    isLanItem = true
                )
            )
        )
        val book = AudiobookBookTimelineEntity(
            bookKey = "book:dune",
            displayTitle = "Dune",
            bucketId = "bucket_books",
            authorOrFolder = "Frank Herbert",
            trackUrisJson = "[\"file:///storage/emulated/0/Audiobooks/dune.m4b\"]",
            totalDurationMs = 10_000_000L,
            globalPositionMs = 2_500_000L,
            updatedAtMs = 8_000L
        )
        val episode = PodcastEpisodeEntity(
            episodeId = "ep1",
            feedUrl = "https://example.invalid/feed.xml",
            guid = "g1",
            title = "Android Auto Deep Dive",
            author = "Dev Cast",
            enclosureUrl = "https://example.invalid/ep1.mp3",
            durationMs = 1_800_000L,
            playedPositionMs = 300_000L,
            lastPlayedAtMs = 7_000L
        )
        val radio = RadioStationEntity(
            stationId = "st1",
            name = "KEXP Live",
            streamUrl = "https://example.invalid/kexp.mp3",
            country = "US",
            codec = "MP3",
            folderName = "Seattle",
            isFavorite = true,
            lastPlayedAtMs = 6_000L
        )
        return AutoBrowseCatalogSnapshot(
            musicTracks = listOf(publicTrack, trackerTrack, hiddenTrack, excludedTrack),
            smartPlaylists = listOf(AutoPlaylistSummary("sp_fav", "Top Favorites", listOf(publicTrack.trackUri), isSmartPlaylist = true)),
            localVideos = listOf(publicVideo, hiddenVideo),
            progressEntries = listOf(
                PlaybackProgressEntity(
                    mediaUri = publicVideo.uri,
                    bucketId = publicVideo.bucketId,
                    title = publicVideo.title,
                    positionMs = 250_000L,
                    durationMs = 1_000_000L,
                    updatedAtMs = 10_000L
                )
            ),
            jellyfinVideos = listOf(jellyfinVideo),
            smbVideoFolders = listOf(smbFolder),
            audiobookTimelines = listOf(book),
            podcastEpisodes = listOf(episode),
            radioStations = listOf(radio),
            configuredRemoteServices = setOf(RemoteServiceId.JELLYFIN)
        )
    }

    @Test
    fun fiveTabBrowseTree_generatesAllTabsCompletionBars_andPrunesDisabledFeaturesAndNomedia() {
        val snap = sampleSnapshot()
        val defaultSettings = AppSettings(excludedBucketIds = setOf("bucket_excluded"))

        val tabs = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.NODE_ROOT, snap, defaultSettings, isPrivacyUnlocked = false)
        assertEquals(
            listOf(
                AutoBrowseIds.TAB_FOR_YOU,
                AutoBrowseIds.TAB_MUSIC,
                AutoBrowseIds.TAB_VIDEOS_AUDIO,
                AutoBrowseIds.TAB_AUDIOBOOKS_PODCASTS,
                AutoBrowseIds.TAB_LIVE_RADIO
            ),
            tabs.map { it.mediaId }
        )

        // Videos (Audio) sub-tree includes Continue Listening, Video Folders, Recent, Favorites, Remote (Jellyfin + SMB)
        val videoMenu = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.TAB_VIDEOS_AUDIO, snap, defaultSettings, isPrivacyUnlocked = false)
        assertTrue(videoMenu.any { it.mediaId == AutoBrowseIds.NODE_VIDEOS_CONTINUE })
        assertTrue(videoMenu.any { it.mediaId == AutoBrowseIds.NODE_VIDEO_FOLDERS })
        assertTrue(videoMenu.any { it.mediaId == AutoBrowseIds.NODE_VIDEOS_RECENT })
        assertTrue(videoMenu.any { it.mediaId == AutoBrowseIds.NODE_VIDEOS_FAVORITES })
        assertTrue(videoMenu.any { it.mediaId == AutoBrowseIds.NODE_VIDEOS_REMOTE })

        // Continue Listening marks partially played percentage and audioOnlyVideo=true, excludes .nomedia
        val continueVids = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.NODE_VIDEOS_CONTINUE, snap, defaultSettings, isPrivacyUnlocked = false)
        assertEquals(2, continueVids.size) // local road_trip + jellyfin doc
        assertTrue(continueVids.all { it.isAudioOnlyVideo })
        val roadTrip = continueVids.first { it.title == "Road Trip Episode 1" }
        assertEquals(AutoCompletionStatus.PARTIALLY_PLAYED, roadTrip.completionStatus)
        assertEquals(0.25, roadTrip.completionPercentage ?: 0.0, 0.01)

        // Music Favorites excludes hidden .nomedia & excludedBucketIds
        val favMusic = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.NODE_FAVORITES, snap, defaultSettings, isPrivacyUnlocked = false)
        assertEquals(listOf("Highway Star"), favMusic.map { it.title })

        // Trackers, MIDI & Chiptunes filters accurately
        val trackers = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.NODE_TRACKERS_MIDI, snap, defaultSettings, isPrivacyUnlocked = false)
        assertEquals(listOf("Razor Keygen"), trackers.map { it.title })

        // Live Radio sub-nodes & folder prefix
        val radioFavs = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.NODE_RADIO_FAV_FOLDERS, snap, defaultSettings, isPrivacyUnlocked = false)
        assertTrue(radioFavs.any { it.mediaId == "${AutoBrowseIds.PREFIX_RADIO_FOLDER}Seattle" })
        assertTrue(radioFavs.any { it.mediaId == "${AutoBrowseIds.PREFIX_RADIO}st1" })

        // Disabling showVideosInAndroidAuto and INTERNET_RADIO prunes those tabs cleanly
        val prunedSettings = defaultSettings.copy(
            showAllFeatures = false,
            hiddenFeatureIds = setOf(AppFeature.INTERNET_RADIO.id),
            showVideosInAndroidAuto = false
        )
        val prunedTabs = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.NODE_ROOT, snap, prunedSettings, isPrivacyUnlocked = false)
        assertFalse(prunedTabs.any { it.mediaId == AutoBrowseIds.TAB_VIDEOS_AUDIO })
        assertFalse(prunedTabs.any { it.mediaId == AutoBrowseIds.TAB_LIVE_RADIO })

        // Hidden .nomedia video excluded even when unlocked if includeUnlockedHiddenInAndroidAuto is false
        val unlockedWithoutToggle = AutoBrowseTreeEngine.getChildren(
            AutoBrowseIds.NODE_VIDEOS_RECENT,
            snap,
            defaultSettings.copy(showHiddenFolders = true, includeUnlockedHiddenInAndroidAuto = false),
            isPrivacyUnlocked = true
        )
        assertFalse(unlockedWithoutToggle.any { it.title.contains("Secret Clip") })

        // Included ONLY when both includeUnlockedHiddenInAndroidAuto AND isPrivacyUnlocked are true
        val unlockedWithToggle = AutoBrowseTreeEngine.getChildren(
            AutoBrowseIds.NODE_VIDEOS_RECENT,
            snap,
            defaultSettings.copy(showHiddenFolders = true, includeUnlockedHiddenInAndroidAuto = true),
            isPrivacyUnlocked = true
        )
        assertTrue(unlockedWithToggle.any { it.title.contains("Secret Clip") })

        // Unconfigured Jellyfin omits Jellyfin node inside Remote Video Audio
        val noJf = snap.copy(configuredRemoteServices = emptySet())
        val remoteNodes = AutoBrowseTreeEngine.getChildren(AutoBrowseIds.NODE_VIDEOS_REMOTE, noJf, defaultSettings, isPrivacyUnlocked = false)
        assertFalse(remoteNodes.any { it.mediaId == AutoBrowseIds.NODE_VIDEOS_JELLYFIN })
        assertTrue(remoteNodes.any { it.mediaId == AutoBrowseIds.NODE_VIDEOS_SMB_FOLDERS })
    }

    @Test
    fun voiceSearch_matchesMusicBooksRadioAndVideoTitlesInAudioOnlyMode() {
        val snap = sampleSnapshot()
        val settings = AppSettings()

        // Structured artist search
        val artistRes = AutoVoiceSearchAndResumptionEngine.matchVoiceQuery(
            AutoVoiceSearchQuery(rawQuery = "deep purple", mediaFocus = "vnd.android.cursor.item/artist", artist = "Deep Purple"),
            snap, settings, isPrivacyUnlocked = false
        )
        assertTrue(artistRes.primaryMatch is AutoVoicePlaybackMatch.PlayMusicTracks)
        assertEquals("Highway Star", (artistRes.primaryMatch as AutoVoicePlaybackMatch.PlayMusicTracks).tracks.first().title)

        // Unstructured audiobook search
        val bookRes = AutoVoiceSearchAndResumptionEngine.matchVoiceQuery(
            AutoVoiceSearchQuery(rawQuery = "dune"), snap, settings, isPrivacyUnlocked = false
        )
        assertTrue(bookRes.primaryMatch is AutoVoicePlaybackMatch.PlayBookTimeline)

        // Unstructured radio search
        val radioRes = AutoVoiceSearchAndResumptionEngine.matchVoiceQuery(
            AutoVoiceSearchQuery(rawQuery = "kexp"), snap, settings, isPrivacyUnlocked = false
        )
        assertTrue(radioRes.primaryMatch is AutoVoicePlaybackMatch.PlayRadioStation)

        // Unstructured video title search returns audioOnlyMode node & preserves saved resume position
        val vidRes = AutoVoiceSearchAndResumptionEngine.matchVoiceQuery(
            AutoVoiceSearchQuery(rawQuery = "road trip episode 1"), snap, settings, isPrivacyUnlocked = false
        )
        assertTrue(vidRes.primaryMatch is AutoVoicePlaybackMatch.PlayVideoAudio)
        val vidMatch = vidRes.primaryMatch as AutoVoicePlaybackMatch.PlayVideoAudio
        assertEquals(250_000L, vidMatch.resumePositionMs)
        assertTrue(vidRes.browseResults.first().isAudioOnlyVideo)

        // Hidden .nomedia clip never returned from voice search by default
        val hiddenRes = AutoVoiceSearchAndResumptionEngine.matchVoiceQuery(
            AutoVoiceSearchQuery(rawQuery = "secret clip"), snap, settings, isPrivacyUnlocked = false
        )
        assertTrue(hiddenRes.primaryMatch is AutoVoicePlaybackMatch.NoMatch)
    }

    @Test
    fun cabinControlsPlanner_switchesButtonsByContextAndCyclesSpeed() {
        val musicCtx = AutoCabinControlsPlanner.resolveContext(FolderAudioSessionState())
        assertEquals(AutoPlaybackContext.MUSIC_OR_TRACKER, musicCtx)
        assertEquals(
            listOf(AutoCabinButtonAction.TOGGLE_SHUFFLE, AutoCabinButtonAction.CYCLE_REPEAT, AutoCabinButtonAction.TOGGLE_FAVORITE),
            AutoCabinControlsPlanner.planButtons(musicCtx, shuffleEnabled = true, repeatMode = PlaylistEntity.REPEAT_ONE).map { it.action }
        )

        val radioCtx = AutoCabinControlsPlanner.resolveContext(FolderAudioSessionState(isLiveRadio = true))
        assertEquals(AutoPlaybackContext.LIVE_RADIO, radioCtx)
        val radioButtons = AutoCabinControlsPlanner.planButtons(radioCtx, isCurrentFavorite = true, isRadioRecordingDvr = true)
        assertEquals(listOf(AutoCabinButtonAction.TOGGLE_RADIO_FAVORITE, AutoCabinButtonAction.TOGGLE_RADIO_DVR), radioButtons.map { it.action })
        assertTrue(radioButtons.last().isActive)

        val videoCtx = AutoCabinControlsPlanner.resolveContext(FolderAudioSessionState(isVideoAudioHandoff = true))
        assertEquals(AutoPlaybackContext.VIDEO_AUDIOBOOK_PODCAST, videoCtx)
        val videoButtons = AutoCabinControlsPlanner.planButtons(videoCtx, playbackSpeed = 1.5f, voiceFocusMode = VoiceFocusMode.VOICE_FOCUS)
        assertEquals(
            listOf(
                AutoCabinButtonAction.REWIND_15S,
                AutoCabinButtonAction.FAST_FORWARD_30S,
                AutoCabinButtonAction.CYCLE_SPEED,
                AutoCabinButtonAction.TOGGLE_CABIN_VOICE_FOCUS
            ),
            videoButtons.map { it.action }
        )
        assertTrue(videoButtons.last().isActive)

        assertEquals(1.25f, AutoCabinControlsPlanner.nextCarPlaybackSpeed(1.0f), 0.001f)
        assertEquals(1.5f, AutoCabinControlsPlanner.nextCarPlaybackSpeed(1.25f), 0.001f)
        assertEquals(2.0f, AutoCabinControlsPlanner.nextCarPlaybackSpeed(1.5f), 0.001f)
        assertEquals(1.0f, AutoCabinControlsPlanner.nextCarPlaybackSpeed(2.0f), 0.001f)
    }

    @Test
    fun backupCodecAndSettingsSearch_includeAndroidAutoPreferences() {
        val original = AppSettings(
            showVideosInAndroidAuto = false,
            autoVoiceFocusInCar = true,
            includeUnlockedHiddenInAndroidAuto = true
        )
        val encoded = SuiteBackupJsonCodec.encodePayload(SuiteBackupArchivePayload(exportedAtEpochMs = 123L, appSettings = original))
        val decoded = SuiteBackupJsonCodec.decodePayload(encoded)!!.appSettings
        assertFalse(decoded.showVideosInAndroidAuto)
        assertTrue(decoded.autoVoiceFocusInCar)
        assertTrue(decoded.includeUnlockedHiddenInAndroidAuto)

        val entries = SettingsSearchCatalog.buildEntries { "res_$it" }
        val matches = SettingsSearchCatalog.filter(entries, "android auto")
        assertTrue(matches.any { it.category == SettingsCategory.PLAYBACK_AUDIO_CASTING && it.id == "android_auto_car_playback" })
    }
}
