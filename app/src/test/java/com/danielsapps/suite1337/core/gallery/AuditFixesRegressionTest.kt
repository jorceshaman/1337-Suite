package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.data.local.AudiobookBookmarkDao
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressDao
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AuditFixesRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `renameLocalFileSafely preserves exact bytes on case-only rename`() {
        val dir = tempFolder.newFolder("case_rename")
        val payload = "1337-test-payload-bytes-0123456789".toByteArray()
        val src = File(dir, "Photo.JPG").apply { writeBytes(payload) }

        val renamed = BatchRenameDateFixer.renameLocalFileSafely(src, "photo.jpg")

        assertTrue("Renamed file must exist", renamed.exists())
        assertEquals(payload.size.toLong(), renamed.length())
        assertArrayEquals(payload, renamed.readBytes())
        assertEquals(1, dir.listFiles()?.size)
    }

    @Test
    fun `saveProgress clears stale lastPausedAtEpochMs during active playback`() = runBlocking {
        val fakeProgressDao = InMemoryPlaybackProgressDao()
        val fakeBookmarkDao = InMemoryBookmarkDao()
        val store = PlaybackProgressStore(fakeProgressDao, fakeBookmarkDao)

        // 1. User pauses at t = 1_000_000 ms
        store.saveProgress(
            mediaUri = "content://book/1",
            bucketId = "b1",
            title = "Chapter 1",
            positionMs = 120_000L,
            durationMs = 3_600_000L,
            playbackSpeed = 1.25f,
            isAudiobookMode = true,
            markPausedNow = true,
            nowEpochMs = 1_000_000L
        )
        assertEquals(1_000_000L, fakeProgressDao.getForMedia("content://book/1")?.lastPausedAtEpochMs)

        // 2. User resumes playback 20 minutes later; periodic save with markPausedNow = false
        val activeSaveTime = 1_000_000L + 20L * 60L * 1000L
        store.saveProgress(
            mediaUri = "content://book/1",
            bucketId = "b1",
            title = "Chapter 1",
            positionMs = 180_000L,
            durationMs = 3_600_000L,
            playbackSpeed = 1.25f,
            isAudiobookMode = true,
            markPausedNow = false,
            nowEpochMs = activeSaveTime
        )

        // Stale pause timestamp must be cleared so an immediate resume doesn't falsely trigger Smart Rewind
        assertEquals(0L, fakeProgressDao.getForMedia("content://book/1")?.lastPausedAtEpochMs)
        val resume = store.resolveResumePosition("content://book/1", nowEpochMs = activeSaveTime + 5_000L)
        assertFalse(resume.appliedSmartRewind)
        assertEquals(180_000L, resume.resumePositionMs)
    }

    @Test
    fun `implementedEntries includes SnapOtter and Workflow Builder and excludes unimplemented entries`() {
        val implemented = AppFeature.implementedEntries
        assertTrue(AppFeature.IMMICH_SMB_MEDIA in implemented)
        assertTrue(AppFeature.SFTP_STORAGE in implemented)
        assertTrue(AppFeature.FTPS_STORAGE in implemented)
        assertTrue(AppFeature.WEBDAV_STORAGE in implemented)
        assertTrue(AppFeature.IOPAINT_SNAPOTTER in implemented)
        assertTrue(AppFeature.WORKFLOW_BUILDER in implemented)
        assertTrue(AppFeature.LOCAL_AI_BG_REMOVER in implemented)
        assertTrue(AppFeature.entries.filter { !it.isImplemented }.none { it in implemented })
    }

    private class InMemoryPlaybackProgressDao : PlaybackProgressDao {
        private val map = MutableStateFlow<Map<String, PlaybackProgressEntity>>(emptyMap())

        override fun observeForMedia(mediaUri: String): Flow<PlaybackProgressEntity?> =
            map.map { it[mediaUri] }

        override suspend fun getForMedia(mediaUri: String): PlaybackProgressEntity? =
            map.value[mediaUri]

        override suspend fun getLatestForBucket(bucketId: String): PlaybackProgressEntity? =
            map.value.values.filter { it.bucketId == bucketId }.maxByOrNull { it.updatedAtMs }

        override fun observeLatestForBucket(bucketId: String): Flow<PlaybackProgressEntity?> =
            map.map { it.values.filter { e -> e.bucketId == bucketId }.maxByOrNull { e -> e.updatedAtMs } }

        override suspend fun getAllForBucket(bucketId: String): List<PlaybackProgressEntity> =
            map.value.values.filter { it.bucketId == bucketId }

        override fun observeAll(): Flow<List<PlaybackProgressEntity>> =
            map.map { it.values.toList() }

        override suspend fun upsert(entity: PlaybackProgressEntity) {
            map.value = map.value + (entity.mediaUri to entity)
        }

        override suspend fun clearMedia(mediaUri: String) {
            map.value = map.value - mediaUri
        }

        override suspend fun clearBucket(bucketId: String) {
            map.value = map.value.filterValues { it.bucketId != bucketId }
        }
    }

    private class InMemoryBookmarkDao : AudiobookBookmarkDao {
        private val items = MutableStateFlow<List<AudiobookBookmarkEntity>>(emptyList())
        private var nextId = 1L

        override fun observeForMedia(mediaUri: String): Flow<List<AudiobookBookmarkEntity>> =
            items.map { list -> list.filter { it.mediaUri == mediaUri } }

        override suspend fun getForMedia(mediaUri: String): List<AudiobookBookmarkEntity> =
            items.value.filter { it.mediaUri == mediaUri }

        override suspend fun insert(bookmark: AudiobookBookmarkEntity): Long {
            val id = nextId++
            items.value = items.value + bookmark.copy(id = id)
            return id
        }

        override suspend fun deleteById(bookmarkId: Long) {
            items.value = items.value.filterNot { it.id == bookmarkId }
        }

        override suspend fun deleteAllForMedia(mediaUri: String) {
            items.value = items.value.filterNot { it.mediaUri == mediaUri }
        }
    }
}
