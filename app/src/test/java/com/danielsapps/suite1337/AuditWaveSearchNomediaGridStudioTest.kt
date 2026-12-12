package com.danielsapps.suite1337

import android.net.TestUriSupport
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.danielsapps.suite1337.core.gallery.AllFilesAccess
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderRollup
import com.danielsapps.suite1337.core.gallery.FolderRollupOptions
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.NomediaCrawler
import com.danielsapps.suite1337.core.gallery.OfflineMediaSearchEngine
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioStreamInfo
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.StreamCopyInputs
import com.danielsapps.suite1337.core.media.StudioCompatibilityInput
import com.danielsapps.suite1337.core.media.StudioOptionCompatibility
import com.danielsapps.suite1337.core.media.StudioOriginalLabels
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.media.StudioStreamCopyPolicy
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.VideoStreamInfo
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.player.EncoderCapabilitySnapshot
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppVisibilitySessionObserver
import com.danielsapps.suite1337.core.ui.XmlResourcesTestContext
import com.danielsapps.suite1337.data.local.RoomBatchChunker
import com.danielsapps.suite1337.ui.navigation.AppRoutes
import com.danielsapps.suite1337.ui.navigation.NavArgCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AuditWaveSearchNomediaGridStudioTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeLifecycleOwner : LifecycleOwner {
        override val lifecycle: Lifecycle
            get() = error("Not used by AppVisibilitySessionObserver")
    }

    private fun sampleItem(
        id: String,
        uriStr: String,
        name: String,
        bucketId: String = "cam",
        bucketName: String = "Camera",
        isHidden: Boolean = false
    ) = GalleryMediaItem(
        id = id,
        mediaStoreId = id.toLongOrNull(),
        uri = TestUriSupport.create(uriStr),
        displayName = name,
        mimeType = "image/jpeg",
        extension = "jpg",
        sizeBytes = 1024L,
        width = 1920,
        height = 1080,
        durationMs = 0L,
        dateModifiedSec = 1_760_000_000L,
        dateTakenMs = 1_760_000_000_000L,
        bucketId = bucketId,
        bucketName = bucketName,
        relativePath = if (isHidden) "DCIM/.secret/" else "DCIM/Camera/",
        isVideo = false,
        isHiddenFile = isHidden
    )

    private fun sampleFolder(
        bucketId: String,
        displayName: String,
        relativePath: String,
        isHidden: Boolean = false,
        mediaTag: FolderMediaTag = FolderMediaTag.MIXED
    ) = GalleryFolder(
        bucketId = bucketId,
        displayName = displayName,
        relativePath = relativePath,
        coverUri = TestUriSupport.create("content://media/external/images/media/1"),
        coverIsVideo = false,
        itemCount = 3,
        latestModifiedSec = 1_760_000_000L,
        isHiddenFolder = isHidden,
        mediaTag = mediaTag,
        hasNomedia = isHidden
    )

    @Test
    fun `search route parity nav arg codec round trip and hidden detection`() {
        val searchEntry = DrawerDestinationRegistry.items.first { it.id == "gallery_search" }
        assertEquals(searchEntry.navGraphRoutePattern, AppRoutes.SEARCH)
        assertEquals(AppRoutes.searchRoute(), searchEntry.route)
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("search?query=&bucketId=", AppSettings()))
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("search?query=abc&bucketId=xyz", AppSettings()))

        val samples = listOf(
            "file:///storage/emulated/0/DCIM/.vault/shot 1.dng",
            "content://com.android.externalstorage.documents/tree/primary%3A.secret",
            "hidden:/storage/emulated/0/DCIM/.vault",
            "hidden:saf:abc:doc/123"
        )
        samples.forEach { raw ->
            val encoded = NavArgCodec.encode(raw)
            assertEquals(raw, NavArgCodec.decode(encoded))
        }

        val hiddenSearchRoute = AppRoutes.searchRoute(
            query = "sunset",
            bucketId = "hidden:/storage/emulated/0/DCIM/.vault"
        )
        assertTrue(AppRoutes.routeTargetsHiddenFolder(hiddenSearchRoute))
        assertFalse(AppRoutes.routeTargetsHiddenFolder(AppRoutes.searchRoute(query = "sunset", bucketId = "cam")))

        val standaloneRoute = AppRoutes.mediaViewerStandaloneRoute(
            uri = TestUriSupport.create("content://media/external/images/media/42"),
            mimeType = "image/x-adobe-dng"
        )
        val encodedMime = standaloneRoute.substringAfter("mime=")
        assertEquals("image/x-adobe-dng", NavArgCodec.decode(encodedMime))
    }

    @Test
    fun `offline search excludes nomedia when hidden, scopes bucket, and deduplicates IDs`() {
        val visible = sampleItem("1", "content://media/1", "beach_sunset.jpg", bucketId = "cam", isHidden = false)
        val duplicateVisible = sampleItem("1", "content://media/1", "beach_sunset.jpg", bucketId = "cam", isHidden = false)
        val otherFolder = sampleItem("2", "content://media/2", "beach_trip.jpg", bucketId = "trip", isHidden = false)
        val hidden = sampleItem(
            "hidden:/sdcard/.secret/beach_secret.jpg",
            "file:///sdcard/.secret/beach_secret.jpg",
            "beach_secret.jpg",
            bucketId = "hidden:/sdcard/.secret",
            bucketName = ".secret",
            isHidden = true
        )
        assertNull(hidden.mediaStoreId)

        val hiddenExcluded = OfflineMediaSearchEngine.search(
            items = listOf(visible, duplicateVisible, otherFolder, hidden),
            rawQuery = "beach",
            includeHiddenFolders = false
        )
        assertEquals(listOf("1", "2"), hiddenExcluded.map { it.item.id })

        val hiddenIncluded = OfflineMediaSearchEngine.search(
            items = listOf(visible, duplicateVisible, otherFolder, hidden),
            rawQuery = "beach",
            includeHiddenFolders = true
        )
        assertEquals(listOf("1", "2", hidden.id), hiddenIncluded.map { it.item.id })

        val scoped = OfflineMediaSearchEngine.search(
            items = listOf(visible, duplicateVisible, otherFolder, hidden),
            rawQuery = "beach",
            includeHiddenFolders = true,
            scopedBucketId = "trip"
        )
        assertEquals(listOf("2"), scoped.map { it.item.id })
    }

    @Test
    fun `room batch chunker splits large uri sets below sqlite bind limit`() = runBlocking {
        val uris = (1..1050).map { "content://media/external/images/media/$it" }
        val chunkSizes = mutableListOf<Int>()
        val collected = RoomBatchChunker.flatMapChunks(uris) { chunk ->
            chunkSizes += chunk.size
            assertTrue(chunk.size <= RoomBatchChunker.SQLITE_SAFE_CHUNK_SIZE)
            assertTrue(chunk.size < 900)
            chunk
        }
        assertEquals(uris.size, collected.size)
        assertEquals(listOf(450, 450, 150), chunkSizes)
    }

    @Test
    fun `search screen xml strings and plurals format safely`() {
        val ctx = XmlResourcesTestContext.create()
        assertTrue(ctx.resources.getString(R.string.search_tag_count, "sunset", 12).contains("sunset"))
        assertTrue(ctx.resources.getString(R.string.search_tag_count, "sunset", 12).contains("12"))
        assertTrue(ctx.resources.getString(R.string.search_scoped_folder_chip, "Camera").contains("Camera"))
        assertTrue(ctx.resources.getString(R.string.search_badge_ai_tag, "ocean").contains("ocean"))
        assertTrue(ctx.resources.getString(R.string.search_badge_custom_tag, "work").contains("work"))
        val countText = ctx.resources.getQuantityString(R.plurals.search_results_count, 5, 5)
        assertTrue(countText.contains("5"))
        assertTrue(ctx.resources.getString(R.string.search_results_compare_hint, countText).contains("5"))
        val libOne = ctx.resources.getQuantityString(R.plurals.search_library_items_count, 1, 1)
        val libMany = ctx.resources.getQuantityString(R.plurals.search_library_items_count, 42, 42)
        assertTrue(libOne.contains("100% Offline") && libOne.contains("1"))
        assertTrue(libMany.contains("100% Offline") && libMany.contains("42"))
    }

    @Test
    fun `hidden folders default false and auto-hide on ON_STOP respecting transient launches and config changes`() {
        assertFalse(AppSettings().showHiddenFolders)
        assertTrue(AllFilesAccess.shouldPrompt(hiddenFoldersEnabled = true, sdkInt = 30, isGranted = false))
        assertFalse(AllFilesAccess.shouldPrompt(hiddenFoldersEnabled = false, sdkInt = 30, isGranted = false))
        assertFalse(AllFilesAccess.shouldPrompt(hiddenFoldersEnabled = true, sdkInt = 30, isGranted = true))

        var nowMs = 1_000L
        var resetCount = 0
        var lockCount = 0
        var bgCount = 0
        val owner = FakeLifecycleOwner()
        val observer = AppVisibilitySessionObserver(
            onResetHiddenFolders = { resetCount++ },
            onLockPrivacy = { lockCount++ },
            onAppBackgrounded = { bgCount++ },
            clockMs = { nowMs }
        )

        // Configuration change must not hide or lock
        observer.isChangingConfigurations = true
        observer.onStop(owner)
        assertEquals(0, resetCount)
        assertEquals(0, lockCount)
        assertFalse(observer.isChangingConfigurations)

        // Transient system launch (e.g. All-files permission / SAF picker) suppresses stop within window
        observer.markTransientSystemLaunch(windowMs = 60_000L)
        nowMs += 10_000L
        observer.onStop(owner)
        assertEquals(0, resetCount)
        assertEquals(0, lockCount)

        // Returning clears the transient flag so the next real backgrounding locks immediately
        observer.onResume(owner)
        observer.onStop(owner)
        assertEquals(1, resetCount)
        assertEquals(1, lockCount)
        assertEquals(1, bgCount)

        // Expired transient window also resets and locks
        observer.markTransientSystemLaunch(windowMs = 5_000L)
        nowMs += 10_000L
        observer.onStop(owner)
        assertEquals(2, resetCount)
        assertEquals(2, lockCount)
        assertEquals(2, bgCount)
    }

    @Test
    fun `nomedia crawler propagates hidden flag recursively to nested subfolders`() {
        val root = tmp.newFolder("vol")
        val parent = File(root, "SecretRoot").apply { mkdirs() }
        File(parent, ".nomedia").writeText("")
        val child = File(parent, "Level1").apply { mkdirs() }
        val grandChild = File(child, "Level2").apply { mkdirs() }
        val visible = File(root, "Visible").apply { mkdirs() }

        val results = mutableMapOf<String, Boolean>()
        NomediaCrawler.crawl(listOf(root)) { crawled ->
            results[crawled.directory.canonicalPath] = crawled.isNomediaHidden
        }
        assertEquals(true, results[parent.canonicalPath])
        assertEquals(true, results[child.canonicalPath])
        assertEquals(true, results[grandChild.canonicalPath])
        assertEquals(false, results[visible.canonicalPath])
    }

    @Test
    fun `folder rollup and expandLeafBucketIds never emit virtual rollup ids`() {
        val ringtones = sampleFolder("10", "Ringtones", "Ringtones/", mediaTag = FolderMediaTag.MUSIC)
        val notifications = sampleFolder("11", "Notifications", "Notifications/", mediaTag = FolderMediaTag.MUSIC)
        val nestedParent = sampleFolder("20", "Vacation", "Pictures/Vacation/")
        val nestedChild = sampleFolder("21", "Day1", "Pictures/Vacation/Day1/")

        val rolled = FolderRollup.apply(
            folders = listOf(ringtones, notifications, nestedParent, nestedChild),
            options = FolderRollupOptions(
                collapseSystemAudio = true,
                collapseNestedTrees = true,
                userGroups = emptyList()
            )
        )
        assertTrue(rolled.topLevel.any { FolderRollup.isRollupId(it.bucketId) })

        val leafIds = FolderRollup.expandLeafBucketIds(rolled.topLevel)
        assertTrue(leafIds.none { FolderRollup.isRollupId(it) })
        assertTrue(leafIds.containsAll(listOf("10", "11", "20", "21")))
    }

    @Test
    fun `grid sizing clamps columns steps pinch smoothly and scales coil pixel targets`() {
        assertEquals(1, GalleryGridSizing.clampFolderColumns(0))
        assertEquals(5, GalleryGridSizing.clampFolderColumns(9))
        assertEquals(1, GalleryGridSizing.clampMediaColumns(-3))
        assertEquals(8, GalleryGridSizing.clampMediaColumns(15))

        val pinchIn = GalleryGridSizing.stepColumnsFromPinch(
            currentColumns = 4,
            accumulatedZoom = 1f,
            zoomDelta = 1.25f,
            minColumns = 1,
            maxColumns = 8
        )
        assertEquals(3, pinchIn.columns)
        assertEquals(1f, pinchIn.nextAccumulator, 0.0001f)

        val pinchOut = GalleryGridSizing.stepColumnsFromPinch(
            currentColumns = 4,
            accumulatedZoom = 1f,
            zoomDelta = 0.78f,
            minColumns = 1,
            maxColumns = 8
        )
        assertEquals(5, pinchOut.columns)
        assertEquals(1f, pinchOut.nextAccumulator, 0.0001f)

        val pxZoomedIn = GalleryGridSizing.computeTargetThumbnailPx(1080, columns = 2, fitMode = ThumbnailFitMode.SQUARED_CROP)
        val pxZoomedOut = GalleryGridSizing.computeTargetThumbnailPx(1080, columns = 8, fitMode = ThumbnailFitMode.SQUARED_CROP)
        assertTrue(pxZoomedIn >= 512)
        assertTrue(pxZoomedOut <= 256)
        assertTrue(pxZoomedIn > pxZoomedOut)

        assertEquals(1f, GalleryGridSizing.resolveNoCropAspectRatio(0, 0), 0.0001f)
        assertTrue(GalleryGridSizing.resolveNoCropAspectRatio(1080, 4000) >= 0.38f)
        assertTrue(GalleryGridSizing.resolveNoCropAspectRatio(4000, 1000) <= 2.60f)
    }

    @Test
    fun `original stream copy resolution labels and compatibility guard`() {
        val ctx = XmlResourcesTestContext.create()
        val meta = MediaMetadataInfo(
            uri = TestUriSupport.create("file:///sdcard/sample.mkv"),
            fileName = "sample.mkv",
            fileSizeBytes = 50_000_000L,
            containerMimeType = "video/x-matroska",
            containerExtension = "mkv",
            durationMs = 30_000L,
            overallBitrateBps = null,
            videoStream = VideoStreamInfo(
                codecMime = "video/hevc",
                codecLabel = "HEVC",
                width = 1920,
                height = 1080,
                rotationDegrees = 0,
                frameRate = 30f,
                bitrateBps = 8_000_000L,
                profile = null,
                isHdr = false
            ),
            audioStream = AudioStreamInfo(
                codecMime = "audio/opus",
                codecLabel = "Opus",
                sampleRateHz = 48_000,
                channelCount = 2,
                bitrateBps = 128_000L
            )
        )

        assertEquals(ContainerFormat.MKV, StudioOriginalResolver.containerFromExtension(meta.containerExtension))
        assertTrue(StudioOriginalLabels.videoCodec(meta).asString(ctx).contains("HEVC"))
        assertTrue(StudioOriginalLabels.audioCodec(meta).asString(ctx).contains("Opus"))

        val copyPlan = StudioStreamCopyPolicy.plan(
            StreamCopyInputs(hasVideoInOutput = true, hasAudioInOutput = true)
        )
        assertTrue(copyPlan.videoCopy)
        assertTrue(copyPlan.audioCopy)
        assertTrue(copyPlan.isPureRemux)

        val caps = EncoderCapabilitySnapshot(
            supportedEncoderMimes = setOf("video/avc", "video/hevc"),
            hardwareEncoderMimes = setOf("video/avc", "video/hevc")
        )
        val webmWithHevc = StudioOptionCompatibility.container(
            base = StudioCompatibilityInput(
                container = ContainerFormat.WEBM,
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.OPUS,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.COPY_SOFT,
                hasExternalSubtitle = false
            ),
            source = meta,
            candidate = ContainerFormat.WEBM,
            capabilities = caps
        )
        assertFalse(webmWithHevc.compatible)
    }
}
