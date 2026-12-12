package com.danielsapps.suite1337.core.gallery

import android.content.ContextWrapper
import android.net.TestUriSupport
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.registerAppSettingsDataStoreForTest
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ColdStartGalleryFastPathAndThumbExclusionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `GalleryFolderSummaryCache persists top-level buckets skips hidden and merges unchanged references`() {
        val snapshotFile = File(tempFolder.root, GalleryFolderSummaryCache.DEFAULT_FILE_NAME)
        val cache = GalleryFolderSummaryCache(snapshotFile, uriParser = TestUriSupport::parse)

        val camera = GalleryFolder(
            bucketId = "b_cam",
            displayName = "Camera",
            relativePath = "DCIM/Camera/",
            coverUri = TestUriSupport.parse("content://media/external/images/media/101"),
            coverIsVideo = false,
            itemCount = 42,
            latestModifiedSec = 1_760_000_100L,
            mediaTag = FolderMediaTag.PHOTOS
        )
        val videos = GalleryFolder(
            bucketId = "b_vid",
            displayName = "Movies & Clips",
            relativePath = "Movies/Clips/",
            coverUri = TestUriSupport.parse("content://media/external/video/media/202"),
            coverIsVideo = true,
            itemCount = 7,
            latestModifiedSec = 1_760_000_200L,
            mediaTag = FolderMediaTag.VIDEOS,
            isPinned = true
        )
        val hidden = GalleryFolder(
            bucketId = "${MediaStoreRepository.HIDDEN_BUCKET_PREFIX}/storage/emulated/0/.secret",
            displayName = ".secret",
            relativePath = ".secret/",
            coverUri = TestUriSupport.fileUri("/storage/emulated/0/.secret/a.jpg"),
            coverIsVideo = false,
            itemCount = 3,
            latestModifiedSec = 1_760_000_300L,
            isHiddenFolder = true
        )
        val favs = GalleryFolder(
            bucketId = MediaStoreRepository.FAVORITES_BUCKET_ID,
            displayName = "Favorites",
            relativePath = "virtual",
            coverUri = TestUriSupport.parse("content://media/external/images/media/101"),
            coverIsVideo = false,
            itemCount = 2,
            latestModifiedSec = 1_760_000_400L,
            isVirtualFavorites = true
        )

        cache.save(listOf(camera, videos, hidden, favs))
        val reloaded = cache.load()
        assertEquals(2, reloaded.size)
        assertEquals(listOf("b_cam", "b_vid"), reloaded.map { it.bucketId })
        assertEquals("Movies & Clips", reloaded[1].displayName)
        assertTrue(reloaded[1].isPinned)
        assertTrue(reloaded[1].coverIsVideo)
        assertEquals(FolderMediaTag.VIDEOS, reloaded[1].mediaTag)
        assertEquals(1_760_000_200L, reloaded[1].latestModifiedSec)

        // Merge keeps exact reference for unchanged bucket, replaces changed bucket.
        val updatedVideos = videos.copy(itemCount = 8, latestModifiedSec = 1_760_000_999L)
        val merged = GalleryFolderSummaryCache.mergeUnchangedBuckets(
            previous = reloaded,
            fresh = listOf(camera.copy(), updatedVideos)
        )
        assertSame(reloaded[0], merged[0])
        assertEquals(8, merged[1].itemCount)
    }

    @Test
    fun `NomediaCrawler permanently excludes Thumbnails trash and NAS cache directories before descending`() {
        val root = tempFolder.newFolder("storage_root")
        val thumbRoot = File(root, "1337 Suite/Thumbnails").apply { mkdirs() }
        File(thumbRoot, "SMB/KESTREL04/Movies/thumbs.1337db").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        File(thumbRoot, "nested_hidden/a.jpg").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }

        val trashDir = File(root, ".1337trash/old_album").apply { mkdirs() }
        File(trashDir, "deleted.jpg").writeBytes(byteArrayOf(1, 2, 3))

        val eaDir = File(root, "Photos/@eaDir/sub").apply { mkdirs() }
        File(eaDir, "thumb.jpg").writeBytes(byteArrayOf(1, 2, 3))

        val qnapDir = File(root, "Photos/.@__thumb").apply { mkdirs() }
        File(qnapDir, "thumb.jpg").writeBytes(byteArrayOf(1, 2, 3))

        val recycleDir = File(root, "\$RECYCLE.BIN").apply { mkdirs() }
        File(recycleDir, "bin.jpg").writeBytes(byteArrayOf(1, 2, 3))

        val validHidden = File(root, "Secret/.nomedia").apply { parentFile?.mkdirs(); writeText("") }
        File(validHidden.parentFile, "kept.jpg").writeBytes(byteArrayOf(1, 2, 3, 4))

        val visited = mutableListOf<String>()
        NomediaCrawler.resetDiagnosticCountersForTest()
        NomediaCrawler.crawl(
            volumeRoots = listOf(root),
            excludedAbsoluteRoots = setOf(thumbRoot.absolutePath)
        ) { crawled ->
            visited += crawled.directory.absolutePath
        }

        assertEquals(1L, NomediaCrawler.crawlCallCount)
        assertTrue(visited.any { it.endsWith("Secret") })
        assertFalse("Thumbnails root must never be entered", visited.any { it.contains("Thumbnails") })
        assertFalse(".1337trash must never be entered", visited.any { it.contains(".1337trash") })
        assertFalse("@eaDir must never be entered", visited.any { it.contains("@eaDir") })
        assertFalse(".@__thumb must never be entered", visited.any { it.contains(".@__thumb") })
        assertFalse("\$RECYCLE.BIN must never be entered", visited.any { it.contains("RECYCLE.BIN") })
        assertTrue(NomediaCrawler.isSkippedDirectory(".1337trash/files"))
        assertTrue(NomediaCrawler.isSkippedDirectory("Media/@eaDir/pic.jpg"))
        assertTrue(NomediaCrawler.isSkippedDirectory("Media/.@__thumb"))
        assertTrue(NomediaCrawler.isSkippedDirectory("\$RECYCLE.BIN/S-1-5"))
        assertTrue(
            NomediaCrawler.isSkippedDirectory(
                relativeFromVolumeRoot = "1337 Suite/Thumbnails/SMB",
                absolutePath = thumbRoot.absolutePath + "/SMB",
                excludedAbsoluteRoots = setOf(thumbRoot.absolutePath)
            )
        )
    }

    @Test
    fun `showHiddenFolders false performs zero NomediaCrawler filesystem walks`() {
        NomediaCrawler.resetDiagnosticCountersForTest()
        val items = MediaStoreScanHelpers.collectAllMediaItems(
            context = object : android.content.ContextWrapper(null) {
                override fun getContentResolver(): android.content.ContentResolver? = null
            },
            appSettingsPreferences = null,
            safScanner = SafNomediaScanner(object : android.content.ContextWrapper(null) {}),
            includeHiddenFolders = false,
            onEvictStaleUri = { _, _ -> }
        )
        assertTrue(items.isEmpty())
        assertEquals(0L, NomediaCrawler.crawlCallCount)
        assertEquals(0L, NomediaCrawler.walkedDirectoryCount)
    }

    @Test
    fun `MediaStoreRepository emits cached buckets immediately before slow live loader completes`() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dsDir = tempFolder.newFolder("ds_two_stage")
        val testContext = object : ContextWrapper(null) {
            override fun getFilesDir(): File = dsDir
            override fun getCacheDir(): File = dsDir
            override fun getApplicationContext(): android.content.Context = this
            override fun getContentResolver(): android.content.ContentResolver? = null
        }
        try {
            val ds = PreferenceDataStoreFactory.create(scope = testScope) {
                File(dsDir, "gallery_prefs.preferences_pb")
            }
            registerAppSettingsDataStoreForTest(testContext, ds)
            val appSettings = AppSettingsPreferences(testContext)
            val filterPrefs = GalleryFilterPreferences(appSettings)

            val snapshotFile = File(dsDir, GalleryFolderSummaryCache.DEFAULT_FILE_NAME)
            val cache = GalleryFolderSummaryCache(snapshotFile, uriParser = TestUriSupport::parse)
            cache.save(
                listOf(
                    GalleryFolder(
                        bucketId = "b_cam",
                        displayName = "Camera",
                        relativePath = "DCIM/Camera/",
                        coverUri = TestUriSupport.parse("content://media/external/images/media/1"),
                        coverIsVideo = false,
                        itemCount = 10,
                        latestModifiedSec = 1_760_000_000L,
                        mediaTag = FolderMediaTag.PHOTOS
                    )
                )
            )

            val liveGate = CompletableDeferred<List<GalleryMediaItem>>()
            val repo = MediaStoreRepository(
                context = testContext,
                preferences = filterPrefs,
                appSettingsPreferences = appSettings,
                folderSummaryCache = cache,
                mediaItemsLoaderOverride = {
                    runBlocking { liveGate.await() }
                }
            )

            val firstEmission = withTimeout(2_000L) {
                repo.observeFolders().first { it.isNotEmpty() }
            }
            assertFalse("Cached emission must arrive before live loader completes", liveGate.isCompleted)
            assertEquals(1, firstEmission.size)
            assertEquals("b_cam", firstEmission.first().bucketId)
            assertEquals(10, firstEmission.first().itemCount)

            // Release slow live loader with 11 items.
            val eleven = (1..11).map { idx ->
                GalleryMediaItem(
                    id = "img_$idx",
                    mediaStoreId = idx.toLong(),
                    uri = TestUriSupport.parse("content://media/external/images/media/$idx"),
                    displayName = "p_$idx.jpg",
                    mimeType = "image/jpeg",
                    extension = "jpg",
                    sizeBytes = 2048L,
                    width = 1920,
                    height = 1080,
                    durationMs = 0L,
                    dateModifiedSec = 1_760_000_100L + idx,
                    dateTakenMs = (1_760_000_100L + idx) * 1000L,
                    bucketId = "b_cam",
                    bucketName = "Camera",
                    relativePath = "DCIM/Camera/",
                    isVideo = false,
                    isHiddenFile = false
                )
            }
            liveGate.complete(eleven)
            val secondEmission = withTimeout(3_000L) {
                repo.observeFolders().first { it.firstOrNull()?.itemCount == 11 }
            }
            assertEquals(1, secondEmission.size)
            assertEquals("b_cam", secondEmission.first().bucketId)
            assertEquals(11, secondEmission.first().itemCount)
        } finally {
            testScope.cancel()
        }
    }
}
