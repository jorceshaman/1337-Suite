package com.danielsapps.suite1337.core.music.auto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.player.AudioOnlyTrackPolicy
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.player.VideoAudioProgressSync
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMediaSource
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMediaStream
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinPlaybackInfoResponse
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinPlaybackSelector
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinStreamMode
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinStreamType
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.AudiobookBookmarkDao
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressDao
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AndroidAutoAudioOnlyProgressAndArtworkTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun audioOnlyModePolicy_disablesVideoAndTextTracksPassesNoVideo_andRestoresWhenParked() {
        val disabled = AudioOnlyTrackPolicy.computeExoTrackTypesDisabled(audioOnlyMode = true)
        assertTrue(disabled.disableVideo)
        assertTrue(disabled.disableText)
        assertTrue(AudioOnlyTrackPolicy.computeVlcMediaOptions(true, "/sf/gm.sf2").contains(":no-video"))
        assertTrue(AudioOnlyTrackPolicy.computeVlcMediaOptions(true, "/sf/gm.sf2").contains(":soundfont=/sf/gm.sf2"))
        assertFalse(AudioOnlyTrackPolicy.shouldFallbackToVlcForUnsupportedTracks(true, unsupportedVideo = true, unsupportedAudio = false, hasStyledSubtitle = true))
        assertTrue(AudioOnlyTrackPolicy.shouldFallbackToVlcForUnsupportedTracks(true, unsupportedVideo = false, unsupportedAudio = true, hasStyledSubtitle = false))

        val restored = AudioOnlyTrackPolicy.computeExoTrackTypesDisabled(audioOnlyMode = false)
        assertFalse(restored.disableVideo)
        assertFalse(restored.disableText)
        assertFalse(AudioOnlyTrackPolicy.computeVlcMediaOptions(false, null).contains(":no-video"))
        assertTrue(AudioOnlyTrackPolicy.shouldFallbackToVlcForUnsupportedTracks(false, unsupportedVideo = true, unsupportedAudio = false, hasStyledSubtitle = false))
    }

    @Test
    fun jellyfinPlaybackSelector_usesAudioOnlyHlsSaverOnTier2OrCellular() {
        val info = JellyfinPlaybackInfoResponse(
            playSessionId = "ps1",
            mediaSources = listOf(
                JellyfinMediaSource(
                    id = "ms1",
                    container = "mkv",
                    supportsDirectPlay = true,
                    bitrateBps = 20_000_000L,
                    mediaStreams = listOf(
                        JellyfinMediaStream(index = 0, type = JellyfinStreamType.VIDEO, codec = "h264", height = 1080),
                        JellyfinMediaStream(index = 1, type = JellyfinStreamType.AUDIO, codec = "aac", isDefault = true),
                        JellyfinMediaStream(index = 2, type = JellyfinStreamType.SUBTITLE, codec = "srt", language = "eng")
                    )
                )
            )
        )

        val shouldSave = AudioOnlyTrackPolicy.shouldPreferJellyfinAudioOnlyTranscode(
            audioOnlyMode = true,
            tierState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            isMeteredOrCellular = false
        )
        assertTrue(shouldSave)
        assertFalse(
            AudioOnlyTrackPolicy.shouldPreferJellyfinAudioOnlyTranscode(
                audioOnlyMode = true,
                tierState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                isMeteredOrCellular = false
            )
        )

        val audioSaverPlan = JellyfinPlaybackSelector.selectPlaybackPlan(
            baseUrl = "https://media.example.invalid",
            itemId = "vid1",
            deviceId = "dev1",
            tierState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            playbackInfo = info,
            headers = emptyMap(),
            preferAudioOnlyTranscode = true
        )
        assertEquals(JellyfinStreamMode.HLS_TRANSCODE, audioSaverPlan.mode)
        assertTrue(audioSaverPlan.streamUrl.contains("AudioBitrate=160000"))
        assertTrue(audioSaverPlan.externalSubtitles.isEmpty())
        assertEquals(AudioOnlyTrackPolicy.AUDIO_ONLY_MAX_BITRATE_BPS, audioSaverPlan.maxBitrateBps)
    }

    @Test
    fun twoWayVideoProgressSync_persistsAndResumesAcrossCarAndViewer() = runBlocking {
        val store = PlaybackProgressStore(FakeProgressDao(), FakeBookmarkDao())
        val uri = "file:///storage/emulated/0/Movies/lecture.mp4"

        // Car saves progress at 02:15
        VideoAudioProgressSync.recordProgress(store, uri, "vid_lectures", "lecture.mp4", 135_000L, 600_000L, 1.5f)
        val viewerSaved = store.getProgress(uri)
        assertEquals(135_000L, VideoAudioProgressSync.resolveResumePositionMs(viewerSaved))
        assertEquals(1.5f, viewerSaved?.playbackSpeed ?: 0f, 0.001f)

        // Viewer advances to 05:00 and pauses
        VideoAudioProgressSync.recordProgress(store, uri, "vid_lectures", "lecture.mp4", 300_000L, 600_000L, 1.0f, markPausedNow = true)
        assertEquals(300_000L, VideoAudioProgressSync.resolveResumePositionMs(store.getProgress(uri)))

        // Cryptomator paths are never written to Room
        VideoAudioProgressSync.recordProgress(store, "remote://cryptomator_abc/secret.mp4", "cryptomator_abc", "secret.mp4", 50_000L, 200_000L)
        assertEquals(null, store.getProgress("remote://cryptomator_abc/secret.mp4"))

        // Near-end videos restart at 0ms
        VideoAudioProgressSync.recordProgress(store, uri, "vid_lectures", "lecture.mp4", 599_500L, 600_000L)
        assertEquals(0L, VideoAudioProgressSync.resolveResumePositionMs(store.getProgress(uri)))
    }

    @Test
    fun autoArtworkValidator_rejectsTraversalWritePrivateAndLocked_andHitsMirroredThumbDb() = runBlocking {
        val settings = AppSettings(excludedBucketIds = setOf("excluded_b"))
        val pkg = "com.danielsapps.suite1337"
        val validUri = AutoArtworkUriCodecAndValidator.buildUriString(pkg, "album", "/storage/emulated/0/Music/cover.jpg", "music_b")
        val validPath = "/art/" + validUri.substringAfter("/art/")

        val decoded = AutoArtworkUriCodecAndValidator.validateRequest(validPath, "r", settings, isPrivacyUnlocked = false)
        assertEquals("album", decoded.kind)

        // Reject write modes
        assertThrows(SecurityException::class.java) {
            AutoArtworkUriCodecAndValidator.validateRequest(validPath, "rw", settings, isPrivacyUnlocked = false)
        }

        // Reject path traversal
        val travToken = AutoArtworkUriCodecAndValidator.encodePayload("/storage/emulated/0/Music/../../etc/passwd")
        assertThrows(SecurityException::class.java) {
            AutoArtworkUriCodecAndValidator.validateRequest("/art/album/$travToken", "r", settings, isPrivacyUnlocked = false)
        }

        // Reject app-private / recycle_bin paths
        val privToken = AutoArtworkUriCodecAndValidator.encodePayload("/data/data/com.danielsapps.suite1337/databases/app.db")
        assertThrows(SecurityException::class.java) {
            AutoArtworkUriCodecAndValidator.validateRequest("/art/album/$privToken", "r", settings, isPrivacyUnlocked = false)
        }

        // Reject excluded bucket
        val excToken = AutoArtworkUriCodecAndValidator.encodePayload("/storage/emulated/0/Music/x.mp3", "excluded_b")
        assertThrows(SecurityException::class.java) {
            AutoArtworkUriCodecAndValidator.validateRequest("/art/album/$excToken", "r", settings, isPrivacyUnlocked = false)
        }

        // Reject invalid kind
        assertThrows(FileNotFoundException::class.java) {
            AutoArtworkUriCodecAndValidator.validateRequest("/art/unknown/$travToken", "r", settings, isPrivacyUnlocked = false)
        }

        // Reject .nomedia on disk when privacy hidden toggle is off
        val hiddenDir = tempFolder.newFolder("hidden_album").apply { File(this, ".nomedia").writeText("") }
        val hiddenFile = File(hiddenDir, "song.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val hiddenToken = AutoArtworkUriCodecAndValidator.encodePayload(hiddenFile.absolutePath)
        assertThrows(SecurityException::class.java) {
            AutoArtworkUriCodecAndValidator.validateRequest("/art/album/$hiddenToken", "r", settings, isPrivacyUnlocked = false)
        }

        // MirroredThumbDbStore hit FIRST
        val thumbRoot = tempFolder.newFolder("thumbs_root")
        val mediaDir = tempFolder.newFolder("public_videos")
        val mediaFile = File(mediaDir, "clip.mp4").apply { writeBytes(byteArrayOf(9, 8, 7)) }
        val store = MirroredThumbDbStore(configuredRootProvider = { thumbRoot.absolutePath })
        val expectedWebp = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x01, 0x02, 0x03, 0x04)
        val spec = MirroredThumbFolderSpec(
            mountId = "local_primary",
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            folderPath = mediaDir.absolutePath
        )
        store.upsertEntries(
            spec,
            listOf(
                PackWriteItem(
                    fileName = mediaFile.name,
                    sourceSizeBytes = mediaFile.length(),
                    sourceModifiedMs = mediaFile.lastModified(),
                    width = 256,
                    height = 256,
                    encodedBytes = expectedWebp
                )
            )
        )
        val hit = AutoArtworkThumbResolver.lookupMirroredThumbWebp(store, mediaFile.absolutePath)
        assertArrayEquals(expectedWebp, hit)
    }

    private class FakeProgressDao : PlaybackProgressDao {
        private val rows = MutableStateFlow<Map<String, PlaybackProgressEntity>>(emptyMap())
        override fun observeForMedia(mediaUri: String): Flow<PlaybackProgressEntity?> = rows.map { it[mediaUri] }
        override suspend fun getForMedia(mediaUri: String): PlaybackProgressEntity? = rows.value[mediaUri]
        override fun observeLatestForBucket(bucketId: String): Flow<PlaybackProgressEntity?> =
            rows.map { m -> m.values.filter { it.bucketId == bucketId }.maxByOrNull { it.updatedAtMs } }
        override suspend fun getLatestForBucket(bucketId: String): PlaybackProgressEntity? =
            rows.value.values.filter { it.bucketId == bucketId }.maxByOrNull { it.updatedAtMs }
        override suspend fun getAllForBucket(bucketId: String): List<PlaybackProgressEntity> =
            rows.value.values.filter { it.bucketId == bucketId }.sortedByDescending { it.updatedAtMs }
        override fun observeAll(): Flow<List<PlaybackProgressEntity>> = rows.map { it.values.toList() }
        override suspend fun upsert(entity: PlaybackProgressEntity) {
            rows.value = rows.value + (entity.mediaUri to entity)
        }
        override suspend fun clearMedia(mediaUri: String) { rows.value = rows.value - mediaUri }
        override suspend fun clearBucket(bucketId: String) {
            rows.value = rows.value.filterValues { it.bucketId != bucketId }
        }
    }

    private class FakeBookmarkDao : AudiobookBookmarkDao {
        override fun observeForMedia(mediaUri: String): Flow<List<AudiobookBookmarkEntity>> = MutableStateFlow(emptyList())
        override suspend fun getForMedia(mediaUri: String): List<AudiobookBookmarkEntity> = emptyList()
        override suspend fun insert(bookmark: AudiobookBookmarkEntity): Long = 1L
        override suspend fun deleteById(bookmarkId: Long) = Unit
        override suspend fun deleteAllForMedia(mediaUri: String) = Unit
    }
}
