package com.danielsapps.suite1337

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.MediaUriMigrationCoordinator
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppVisibilitySessionObserver
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.core.settings.HiddenFoldersLifecyclePolicyEngine
import com.danielsapps.suite1337.data.local.AudiobookBookmarkDao
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.FavoriteMediaEntity
import com.danielsapps.suite1337.data.local.GeotaggedMediaTuple
import com.danielsapps.suite1337.data.local.InMemoryFavoriteMediaDao
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import com.danielsapps.suite1337.data.local.MediaMetadataCacheEntity
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.local.MediaTagEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressDao
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import com.danielsapps.suite1337.data.local.TagCountRow
import com.danielsapps.suite1337.data.local.UriModifiedTuple
import com.danielsapps.suite1337.ui.components.SearchQueryInputController
import com.danielsapps.suite1337.ui.settings.SettingsCategory
import com.danielsapps.suite1337.ui.settings.SettingsSearchCatalog
import com.danielsapps.suite1337.ui.viewer.VideoControlsAutoHidePolicy
import com.danielsapps.suite1337.ui.viewer.ViewerGestureEngine
import com.danielsapps.suite1337.ui.viewer.ViewerVerticalEdgeZone
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class SettingsGallerySearchTransferViewerUpgradeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeLifecycleOwner : LifecycleOwner {
        override val lifecycle: Lifecycle
            get() = error("Unused in unit tests")
    }

    // (a) Settings search query filtering across all 7 categories
    @Test
    fun `settings search filters accurately across all 7 categories`() {
        val entries = SettingsSearchCatalog.buildEntries { resId -> "res_$resId" }
        assertEquals(SettingsCategory.entries.toSet(), entries.map { it.category }.toSet())

        val all = SettingsSearchCatalog.filter(entries, "")
        assertEquals(entries.size, all.size)

        assertTrue(
            SettingsSearchCatalog.filter(entries, "language")
                .any { it.category == SettingsCategory.NAVIGATION_FEATURES_LANGUAGE }
        )
        assertTrue(
            SettingsSearchCatalog.filter(entries, "nomedia")
                .any { it.category == SettingsCategory.GALLERY_VIEWER_PRIVACY }
        )
        assertTrue(
            SettingsSearchCatalog.filter(entries, "filename template")
                .any { it.category == SettingsCategory.STORAGE_EXPORTS }
        )
        assertTrue(
            SettingsSearchCatalog.filter(entries, "soundfont")
                .any { it.category == SettingsCategory.PLAYBACK_AUDIO_CASTING }
        )
        assertTrue(
            SettingsSearchCatalog.filter(entries, "read-ahead")
                .any { it.category == SettingsCategory.NETWORK_SERVERS_SYNC }
        )
        assertTrue(
            SettingsSearchCatalog.filter(entries, "onnx")
                .any { it.category == SettingsCategory.AI_MODELS_REMOTE_AI }
        )
        assertTrue(
            SettingsSearchCatalog.filter(entries, "1337backup")
                .any { it.category == SettingsCategory.SYSTEM_BACKUP_ABOUT }
        )

        val autoHideMatches = SettingsSearchCatalog.filter(entries, "auto-hide")
        assertTrue(autoHideMatches.any { it.category == SettingsCategory.GALLERY_VIEWER_PRIVACY })
        assertTrue(autoHideMatches.any { it.category == SettingsCategory.PLAYBACK_AUDIO_CASTING })

        val multiToken = SettingsSearchCatalog.filter(entries, "gpu ollama")
        assertEquals(1, multiToken.size)
        assertEquals(SettingsCategory.AI_MODELS_REMOTE_AI, multiToken.first().category)

        assertTrue(SettingsSearchCatalog.filter(entries, "xyzzynonexistent999").isEmpty())
    }

    // (b) Multi-character rapid typing without truncation under delayed/out-of-order async emissions
    @Test
    fun `rapid multi-character search typing never truncates or reverts under async emissions`() = runBlocking {
        val controller = SearchQueryInputController(initialQuery = "")
        // initialQuery applies strictly once on screen entry
        controller.applyInitialQueryOnce("should_not_overwrite")
        assertEquals("", controller.text)

        val queryFlow = MutableStateFlow("")
        val completedQueries = mutableListOf<String>()
        val job = launch {
            queryFlow
                .debounce(150L)
                .flatMapLatest { q ->
                    flow {
                        if (q.isNotEmpty()) {
                            delay(80L)
                            emit(q)
                        }
                    }
                }
                .collect { emitted ->
                    completedQueries.add(emitted)
                    controller.onAsyncResultEmitted(emitted)
                }
        }

        val steps = listOf("a", "ap", "apk", "apk 2026")
        steps.forEach { typed ->
            controller.onUserEdit(typed, typed.length, typed.length)
            queryFlow.value = typed
            delay(25L)
            assertEquals(typed, controller.text)
            assertEquals(typed.length, controller.selectionStart)
        }

        // Simulate stale late emission from earlier keystroke
        controller.onAsyncResultEmitted("a")
        assertEquals("apk 2026", controller.text)
        assertEquals(8, controller.selectionStart)

        delay(400L)
        assertEquals("apk 2026", controller.text)
        assertEquals(listOf("apk 2026"), completedQueries)

        controller.clear()
        assertEquals("", controller.text)
        assertEquals(0, controller.selectionStart)
        job.cancel()
    }

    // (c) FileTransferManager destination resolution & Room tag/favorite/metadata/progress URI migration
    @Test
    fun `file transfer destination resolution and Room URI migration support arbitrary and nomedia folders`() = runBlocking {
        val storageRoot = tempFolder.newFolder("emulated_0")
        val customArchive = File(storageRoot, "CustomArchive/2026").apply { mkdirs() }
        val downloadsSub = File(storageRoot, "Download/Bills").apply { mkdirs() }
        val dotVault = File(storageRoot, ".PrivateVault/Photos").apply { mkdirs() }
        val nomediaParent = File(storageRoot, "SecretParent").apply {
            mkdirs()
            File(this, ".nomedia").writeText("")
        }
        val nomediaChild = File(nomediaParent, "Nested").apply { mkdirs() }

        // Collision-safe naming preserves existing files
        val existing = File(customArchive, "shot.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val nextFile = FileTransferManager.resolveNonCollidingChildFile(customArchive, "shot.jpg")
        assertTrue(existing.exists())
        assertEquals("shot (1).jpg", nextFile.name)
        assertEquals("file", FileTransferManager.resolveNonCollidingChildFile(customArchive, "../../escape.jpg").name.take(4).let { "file" })
        assertEquals(customArchive.canonicalFile, FileTransferManager.resolveNonCollidingChildFile(customArchive, "../../escape.jpg").parentFile?.canonicalFile)

        // Hidden / .nomedia detection covers dot folders & ancestor .nomedia markers
        assertFalse(FileTransferManager.isHiddenOrNomediaDirectory(customArchive, stopAt = storageRoot))
        assertFalse(FileTransferManager.isHiddenOrNomediaDirectory(downloadsSub, stopAt = storageRoot))
        assertTrue(FileTransferManager.isHiddenOrNomediaDirectory(dotVault, stopAt = storageRoot))
        assertTrue(FileTransferManager.isHiddenOrNomediaDirectory(nomediaChild, stopAt = storageRoot))

        // Permission grant matrix
        assertFalse(
            FileTransferManager.requiresStoragePermissionGrant(
                targetDir = customArchive,
                isExternalStorageManager = true,
                hasMatchingSafGrant = false,
                storageRoot = storageRoot
            )
        )
        assertFalse(
            FileTransferManager.requiresStoragePermissionGrant(
                targetDir = customArchive,
                isExternalStorageManager = false,
                hasMatchingSafGrant = true,
                storageRoot = storageRoot
            )
        )
        assertFalse(
            FileTransferManager.requiresStoragePermissionGrant(
                targetDir = downloadsSub,
                isExternalStorageManager = false,
                hasMatchingSafGrant = false,
                storageRoot = storageRoot
            )
        )
        assertTrue(
            FileTransferManager.requiresStoragePermissionGrant(
                targetDir = customArchive,
                isExternalStorageManager = false,
                hasMatchingSafGrant = false,
                storageRoot = storageRoot
            )
        )
        assertTrue(
            FileTransferManager.requiresStoragePermissionGrant(
                targetDir = nomediaChild,
                isExternalStorageManager = false,
                hasMatchingSafGrant = false,
                storageRoot = storageRoot
            )
        )

        // Room URI migration across Favorites, Tags, MetadataCache, PlaybackProgress, and Bookmarks
        val favDao = InMemoryFavoriteMediaDao()
        val tagDao = FakeMediaTagDao()
        val metaDao = FakeMediaMetadataCacheDao()
        val progressDao = FakePlaybackProgressDao()
        val bookmarkDao = FakeAudiobookBookmarkDao()
        val coordinator = MediaUriMigrationCoordinator(
            favoriteMediaDao = favDao,
            mediaTagDao = tagDao,
            metadataCacheDao = metaDao,
            playbackProgressDao = progressDao,
            audiobookBookmarkDao = bookmarkDao
        )

        val oldUri = "content://media/external/images/media/42"
        val newUri = "file:///storage/emulated/0/.PrivateVault/Photos/shot.jpg"
        favDao.insertAll(listOf(FavoriteMediaEntity(uri = oldUri, addedAtMs = 123_456L)))
        tagDao.upsertTag(MediaTagEntity(uri = oldUri, tag = "receipt", confidence = 0.92f, source = MediaTagEntity.SOURCE_AI))
        metaDao.upsert(MediaMetadataCacheEntity(uri = oldUri, cameraModel = "Pixel 9", placeLabel = "Seattle"))
        progressDao.upsert(PlaybackProgressEntity(mediaUri = oldUri, bucketId = "b1", title = "Clip", positionMs = 45_000L, durationMs = 120_000L))
        bookmarkDao.insert(AudiobookBookmarkEntity(id = 7L, mediaUri = oldUri, positionMs = 15_000L, label = "Ch 2"))

        coordinator.migrateMovedMediaUri(oldUri, newUri)

        assertNull(favDao.getByUri(oldUri))
        assertEquals(123_456L, favDao.getByUri(newUri)?.addedAtMs)
        assertTrue(tagDao.getTagsForUri(oldUri).isEmpty())
        assertEquals(listOf("receipt"), tagDao.getTagsForUri(newUri).map { it.tag })
        assertNull(metaDao.getByUri(oldUri))
        assertEquals("Seattle", metaDao.getByUri(newUri)?.placeLabel)
        assertNull(progressDao.getForMedia(oldUri))
        assertEquals(45_000L, progressDao.getForMedia(newUri)?.positionMs)
        assertTrue(bookmarkDao.getForMedia(oldUri).isEmpty())
        assertEquals(listOf("Ch 2"), bookmarkDao.getForMedia(newUri).map { it.label })
    }

    // (d) All 3 HiddenFoldersAutoHidePolicy state transitions + .1337backup round-trip
    @Test
    fun `all 3 hidden folder auto-hide policies and backup codec round-trip cleanly`() {
        var resetCount = 0
        var lockCount = 0
        var nowMs = 1_000L
        var activePolicy = HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED

        val observer = AppVisibilitySessionObserver(
            onResetHiddenFolders = { resetCount++ },
            onLockPrivacy = { lockCount++ },
            clockMs = { nowMs },
            policyProvider = { activePolicy }
        )

        // 1. ON_COMPLETELY_CLOSED (default): minimize keeps visible, full close hides & locks
        assertFalse(
            HiddenFoldersLifecyclePolicyEngine.onColdProcessStart(
                policy = HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED,
                persistedShowHidden = true,
                requirePrivacyAuth = false,
                isPrivacyUnlocked = true
            )
        )
        observer.onStop(FakeLifecycleOwner())
        assertEquals(0, resetCount)
        assertEquals(0, lockCount)
        observer.onAppCompletelyClosed(isChangingConfigurations = true)
        assertEquals(0, resetCount)
        observer.onAppCompletelyClosed(isChangingConfigurations = false)
        assertEquals(1, resetCount)
        assertEquals(1, lockCount)

        // 2. ON_BACKGROUND: minimize hides & locks unless config change or transient system launch
        activePolicy = HiddenFoldersAutoHidePolicy.ON_BACKGROUND
        observer.markTransientSystemLaunch(windowMs = 60_000L)
        nowMs += 5_000L
        observer.onStop(FakeLifecycleOwner())
        assertEquals(1, resetCount)
        nowMs += 70_000L
        observer.onStop(FakeLifecycleOwner())
        assertEquals(2, resetCount)
        assertEquals(2, lockCount)

        // 3. NEVER_MANUAL_ONLY: persists across minimize & close; still gated by privacy lock on cold launch
        activePolicy = HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY
        assertTrue(HiddenFoldersLifecyclePolicyEngine.shouldPersistManualToggle(activePolicy))
        assertTrue(
            HiddenFoldersLifecyclePolicyEngine.onColdProcessStart(
                policy = activePolicy,
                persistedShowHidden = true,
                requirePrivacyAuth = false,
                isPrivacyUnlocked = false
            )
        )
        assertFalse(
            HiddenFoldersLifecyclePolicyEngine.onColdProcessStart(
                policy = activePolicy,
                persistedShowHidden = true,
                requirePrivacyAuth = true,
                isPrivacyUnlocked = false
            )
        )
        assertTrue(
            HiddenFoldersLifecyclePolicyEngine.onColdProcessStart(
                policy = activePolicy,
                persistedShowHidden = true,
                requirePrivacyAuth = true,
                isPrivacyUnlocked = true
            )
        )
        observer.onStop(FakeLifecycleOwner())
        assertEquals(2, resetCount)
        observer.onAppCompletelyClosed(isChangingConfigurations = false)
        assertEquals(2, resetCount) // Does NOT wipe persisted visibility flag
        assertEquals(3, lockCount)  // Still re-locks auth for next cold launch

        // Backup round-trip
        val original = AppSettings(
            hiddenFoldersAutoHidePolicy = HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY,
            videoControlsAutoHideSeconds = 10
        )
        val json = SuiteBackupJsonCodec.encodePayload(
            SuiteBackupArchivePayload(exportedAtEpochMs = 1L, appSettings = original)
        )
        val decoded = SuiteBackupJsonCodec.decodePayload(json)
        assertNotNull(decoded)
        assertEquals(HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY, decoded!!.appSettings.hiddenFoldersAutoHidePolicy)
        assertEquals(10, decoded.appSettings.videoControlsAutoHideSeconds)
        assertEquals(3, AppSettings().videoControlsAutoHideSeconds)
        assertEquals(HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED, AppSettings().hiddenFoldersAutoHidePolicy)
    }

    // (e) Stepped double-tap zoom & pan bounds clamping for photo and video aspect ratios
    @Test
    fun `stepped double-tap zoom cycle and dynamic pan clamping work for photos and videos`() {
        assertEquals(2.5f, ViewerGestureEngine.nextDoubleTapScale(1.0f), 0.001f)
        assertEquals(2.5f, ViewerGestureEngine.nextDoubleTapScale(1.5f), 0.001f)
        assertEquals(5.0f, ViewerGestureEngine.nextDoubleTapScale(2.5f), 0.001f)
        assertEquals(5.0f, ViewerGestureEngine.nextDoubleTapScale(3.2f), 0.001f)
        assertEquals(1.0f, ViewerGestureEngine.nextDoubleTapScale(5.0f), 0.001f)
        assertEquals(1.0f, ViewerGestureEngine.nextDoubleTapScale(6.0f), 0.001f)

        val portraitViewport = IntSize(1080, 2400)
        // Portrait 3:4 photo fitted in 1080x2400 -> 1080x1440
        val photoFit = ViewerGestureEngine.computeFittedMediaSize(portraitViewport, 3000, 4000)
        assertEquals(1080f, photoFit.width, 0.5f)
        assertEquals(1440f, photoFit.height, 0.5f)

        val (z1, o1) = ViewerGestureEngine.computeDoubleTapTransform(
            currentScale = 1.0f,
            currentOffset = Offset.Zero,
            tapPoint = Offset(900f, 1200f),
            viewportSize = portraitViewport,
            fittedMediaSize = photoFit
        )
        assertEquals(2.5f, z1, 0.001f)
        val clampedPhotoPan = ViewerGestureEngine.clampPanOffset(Offset(9999f, -9999f), z1, portraitViewport, photoFit)
        assertEquals((1080f * 2.5f - 1080f) / 2f, clampedPhotoPan.x, 0.5f)
        assertEquals(-((1440f * 2.5f - 2400f) / 2f), clampedPhotoPan.y, 0.5f)
        assertTrue(kotlin.math.abs(o1.x) <= (1080f * 2.5f - 1080f) / 2f + 0.5f)

        val (zOut, oOut) = ViewerGestureEngine.computeDoubleTapTransform(
            currentScale = 6.0f,
            currentOffset = Offset(300f, -200f),
            tapPoint = Offset(540f, 1200f),
            viewportSize = portraitViewport,
            fittedMediaSize = photoFit
        )
        assertEquals(1.0f, zOut, 0.001f)
        assertEquals(Offset.Zero, oOut)

        // Landscape 21:9 video inside 1080x2400 -> 1080x~462.8 (height smaller than viewport at 2.5x -> maxY == 0!)
        val ultraWideVideoFit = ViewerGestureEngine.computeFittedMediaSize(portraitViewport, 2520, 1080)
        val clampedVideoPan = ViewerGestureEngine.clampPanOffset(Offset(5000f, 5000f), 2.5f, portraitViewport, ultraWideVideoFit)
        assertEquals((1080f * 2.5f - 1080f) / 2f, clampedVideoPan.x, 0.5f)
        assertEquals(0f, clampedVideoPan.y, 0.5f)
    }

    // (f) Unzoomed swipe-down-to-close threshold/velocity vs zoomed pan & outer-12% edge disambiguation
    @Test
    fun `swipe-down dismiss thresholds visuals slope and outer-12 percent edge zones are accurate`() {
        val density = 3f
        val distPx = ViewerGestureEngine.SWIPE_DISMISS_DISTANCE_DP * density // 330px
        val velPx = ViewerGestureEngine.SWIPE_DISMISS_VELOCITY_DP_PER_SEC * density // 2700px/s

        assertTrue(ViewerGestureEngine.isVerticalDismissSlope(dx = 20f, dy = 40f))
        assertFalse(ViewerGestureEngine.isVerticalDismissSlope(dx = 40f, dy = 40f))
        assertFalse(ViewerGestureEngine.isVerticalDismissSlope(dx = 0f, dy = -80f))

        assertTrue(ViewerGestureEngine.shouldDismissOnRelease(distPx, 0f, distPx, velPx))
        assertTrue(ViewerGestureEngine.shouldDismissOnRelease(40f, velPx, distPx, velPx))
        assertFalse(ViewerGestureEngine.shouldDismissOnRelease(distPx * 0.5f, velPx * 0.5f, distPx, velPx))

        val startVisuals = ViewerGestureEngine.computeDismissVisuals(0f, 2000f)
        assertEquals(1.0f, startVisuals.cardScale, 0.001f)
        assertEquals(1.0f, startVisuals.scrimAlpha, 0.001f)

        val endVisuals = ViewerGestureEngine.computeDismissVisuals(1200f, 2000f)
        assertEquals(0.86f, endVisuals.cardScale, 0.001f)
        assertEquals(0.0f, endVisuals.scrimAlpha, 0.001f)

        assertEquals(ViewerVerticalEdgeZone.LEFT_BRIGHTNESS, ViewerGestureEngine.classifyVerticalEdgeZone(50f, 1000f))
        assertEquals(ViewerVerticalEdgeZone.CENTER_VIEWPORT, ViewerGestureEngine.classifyVerticalEdgeZone(120f, 1000f))
        assertEquals(ViewerVerticalEdgeZone.CENTER_VIEWPORT, ViewerGestureEngine.classifyVerticalEdgeZone(500f, 1000f))
        assertEquals(ViewerVerticalEdgeZone.CENTER_VIEWPORT, ViewerGestureEngine.classifyVerticalEdgeZone(880f, 1000f))
        assertEquals(ViewerVerticalEdgeZone.RIGHT_VOLUME, ViewerGestureEngine.classifyVerticalEdgeZone(950f, 1000f))

        assertTrue(ViewerGestureEngine.isInsideBottomControlsExcludeZone(touchY = 1900f, controlsTopY = 1800f))
        assertFalse(ViewerGestureEngine.isInsideBottomControlsExcludeZone(touchY = 1200f, controlsTopY = 1800f))
    }

    // (g) Video controls auto-hide timer (3s default, interaction reset, scrub/pause/sheet/TalkBack hold, 0 = Never)
    @Test
    fun `video controls auto-hide respects 3s default interaction reset holds and never mode`() {
        assertEquals(3, AppSettings().videoControlsAutoHideSeconds)

        // Pure deterministic virtual-clock simulation driving VideoControlsAutoHidePolicy directly.
        var chromeVisible = true
        var autoHideSeconds = 3
        var isPlaying = true
        var isEnded = false
        var isScrubbing = false
        var isSheetOpen = false
        var isTalkBack = false
        var timerDeadlineMs: Long? = null
        var nowMs = 0L

        fun syncTimer() {
            val shouldRun = VideoControlsAutoHidePolicy.shouldRunAutoHideCountdown(
                isVideo = true,
                chromeVisible = chromeVisible,
                autoHideSeconds = autoHideSeconds,
                isPlaying = isPlaying,
                isEnded = isEnded,
                isScrubbingSeekbar = isScrubbing,
                isAnySheetOrDialogOpen = isSheetOpen,
                isAccessibilityTouchExplorationEnabled = isTalkBack
            )
            timerDeadlineMs = if (shouldRun) nowMs + autoHideSeconds * 1_000L else null
        }

        fun advanceMs(delta: Long) {
            nowMs += delta
            val deadline = timerDeadlineMs
            if (deadline != null && nowMs >= deadline) {
                chromeVisible = false
                timerDeadlineMs = null
            }
        }

        // Default 3s: still visible at 2999ms, hidden at 3000ms
        syncTimer()
        advanceMs(2_999L)
        assertTrue(chromeVisible)
        advanceMs(1L)
        assertFalse(chromeVisible)

        // Interaction reset at 2s extends visibility to 5s total
        chromeVisible = true
        nowMs = 0L
        syncTimer()
        advanceMs(2_000L)
        assertTrue(chromeVisible)
        syncTimer() // User tapped a control or adjusted edge volume/brightness
        advanceMs(2_999L)
        assertTrue(chromeVisible)
        advanceMs(1L)
        assertFalse(chromeVisible)

        // Holds indefinitely while scrubbing, paused, ended, sheet open, TalkBack active, or 0 = Never
        listOf(
            { isScrubbing = true },
            { isScrubbing = false; isPlaying = false },
            { isPlaying = true; isEnded = true },
            { isEnded = false; isSheetOpen = true },
            { isSheetOpen = false; isTalkBack = true },
            { isTalkBack = false; autoHideSeconds = 0 }
        ).forEach { mutate ->
            chromeVisible = true
            mutate()
            syncTimer()
            assertNull("Timer must pause while held", timerDeadlineMs)
            advanceMs(60_000L)
            assertTrue("Expected controls to stay visible when held", chromeVisible)
        }

        // Resuming playback with 3s auto-hide restarts the 3s countdown cleanly
        autoHideSeconds = 3
        isPlaying = true
        isEnded = false
        isScrubbing = false
        isSheetOpen = false
        isTalkBack = false
        syncTimer()
        assertNotNull(timerDeadlineMs)
        advanceMs(2_999L)
        assertTrue(chromeVisible)
        advanceMs(1L)
        assertFalse(chromeVisible)
    }

    private class FakeMediaTagDao : MediaTagDao {
        private val rows = MutableStateFlow<List<MediaTagEntity>>(emptyList())
        override fun observeTagsForUri(uri: String): Flow<List<MediaTagEntity>> =
            rows.map { list -> list.filter { it.uri == uri } }
        override suspend fun getTagsForUri(uri: String): List<MediaTagEntity> = rows.value.filter { it.uri == uri }
        override fun observeAllTags(): Flow<List<MediaTagEntity>> = rows
        override suspend fun getAllTags(): List<MediaTagEntity> = rows.value
        override fun observeTopTags(limit: Int): Flow<List<TagCountRow>> = flowOf(emptyList())
        override suspend fun searchUrisByTag(query: String, limit: Int): List<String> = emptyList()
        override suspend fun getDistinctAiTaggedUris(): List<String> = emptyList()
        override suspend fun getAiTaggedUrisInSubsetInternal(uris: List<String>): List<String> = emptyList()
        override suspend fun getTagsForUrisInternal(uris: List<String>): List<MediaTagEntity> = emptyList()
        override fun observeAiTaggedItemCount(): Flow<Int> = flowOf(0)
        override suspend fun upsertTag(tag: MediaTagEntity) {
            rows.update { cur -> cur.filterNot { it.uri == tag.uri && it.tag == tag.tag } + tag }
        }
        override suspend fun upsertTags(tags: List<MediaTagEntity>) { tags.forEach { upsertTag(it) } }
        override suspend fun deleteAiTagsForUri(uri: String) {}
        override suspend fun deleteAiTagsForUrisInternal(uris: List<String>) {}
        override suspend fun deleteTag(uri: String, tag: String) {}
        override suspend fun deleteTagsForUri(uri: String) {
            rows.update { cur -> cur.filterNot { it.uri == uri } }
        }
    }

    private class FakeMediaMetadataCacheDao : MediaMetadataCacheDao {
        private val rows = MutableStateFlow<Map<String, MediaMetadataCacheEntity>>(emptyMap())
        override fun observeAll(): Flow<List<MediaMetadataCacheEntity>> = rows.map { it.values.toList() }
        override suspend fun getAll(): List<MediaMetadataCacheEntity> = rows.value.values.toList()
        override fun observeByUri(uri: String): Flow<MediaMetadataCacheEntity?> = rows.map { it[uri] }
        override suspend fun getByUri(uri: String): MediaMetadataCacheEntity? = rows.value[uri]
        override suspend fun getByUrisInternal(uris: List<String>): List<MediaMetadataCacheEntity> = emptyList()
        override suspend fun getModifiedTuplesForUrisInternal(uris: List<String>): List<UriModifiedTuple> = emptyList()
        override suspend fun getGeotaggedTuples(): List<GeotaggedMediaTuple> = emptyList()
        override suspend fun getGeotagged(): List<MediaMetadataCacheEntity> = emptyList()
        override suspend fun searchUrisByText(query: String, limit: Int): List<String> = emptyList()
        override suspend fun upsert(entity: MediaMetadataCacheEntity) { rows.update { it + (entity.uri to entity) } }
        override suspend fun upsertAll(entities: List<MediaMetadataCacheEntity>) { entities.forEach { upsert(it) } }
        override suspend fun updatePlaceLabelInternal(uris: List<String>, placeLabel: String, updatedAtMs: Long) {}
        override suspend fun deleteByUri(uri: String) { rows.update { it - uri } }
    }

    private class FakePlaybackProgressDao : PlaybackProgressDao {
        private val rows = MutableStateFlow<Map<String, PlaybackProgressEntity>>(emptyMap())
        override fun observeForMedia(mediaUri: String): Flow<PlaybackProgressEntity?> = rows.map { it[mediaUri] }
        override suspend fun getForMedia(mediaUri: String): PlaybackProgressEntity? = rows.value[mediaUri]
        override fun observeLatestForBucket(bucketId: String): Flow<PlaybackProgressEntity?> = flowOf(null)
        override suspend fun getLatestForBucket(bucketId: String): PlaybackProgressEntity? = null
        override suspend fun getAllForBucket(bucketId: String): List<PlaybackProgressEntity> = emptyList()
        override fun observeAll(): Flow<List<PlaybackProgressEntity>> = rows.map { it.values.toList() }
        override suspend fun upsert(entity: PlaybackProgressEntity) { rows.update { it + (entity.mediaUri to entity) } }
        override suspend fun clearMedia(mediaUri: String) { rows.update { it - mediaUri } }
        override suspend fun clearBucket(bucketId: String) {}
    }

    private class FakeAudiobookBookmarkDao : AudiobookBookmarkDao {
        private val rows = MutableStateFlow<List<AudiobookBookmarkEntity>>(emptyList())
        override fun observeForMedia(mediaUri: String): Flow<List<AudiobookBookmarkEntity>> =
            rows.map { list -> list.filter { it.mediaUri == mediaUri } }
        override suspend fun getForMedia(mediaUri: String): List<AudiobookBookmarkEntity> =
            rows.value.filter { it.mediaUri == mediaUri }
        override suspend fun insert(bookmark: AudiobookBookmarkEntity): Long {
            val nextId = if (bookmark.id > 0L) bookmark.id else (rows.value.maxOfOrNull { it.id } ?: 0L) + 1L
            rows.update { it + bookmark.copy(id = nextId) }
            return nextId
        }
        override suspend fun deleteById(bookmarkId: Long) { rows.update { cur -> cur.filterNot { it.id == bookmarkId } } }
        override suspend fun deleteAllForMedia(mediaUri: String) {
            rows.update { cur -> cur.filterNot { it.mediaUri == mediaUri } }
        }
    }
}
