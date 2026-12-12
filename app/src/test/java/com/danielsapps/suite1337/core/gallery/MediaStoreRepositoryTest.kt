package com.danielsapps.suite1337.core.gallery

import android.net.TestUriSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaStoreRepositoryTest {

    private fun fakeItem(
        id: String,
        displayName: String,
        extension: String,
        mimeType: String = GalleryFormatUtils.guessMimeType(extension, isVideo = false),
        sizeBytes: Long = 1024L,
        dateModifiedSec: Long = 1_000L,
        bucketId: String = "camera",
        bucketName: String = "Camera",
        relativePath: String = "DCIM/Camera/",
        isVideo: Boolean = false,
        isHiddenFile: Boolean = false
    ): GalleryMediaItem {
        return GalleryMediaItem(
            id = id,
            mediaStoreId = if (isHiddenFile) null else 1L,
            uri = TestUriSupport.create(),
            displayName = displayName,
            mimeType = mimeType,
            extension = extension,
            sizeBytes = sizeBytes,
            width = 1920,
            height = 1080,
            durationMs = if (isVideo) 12_000L else 0L,
            dateModifiedSec = dateModifiedSec,
            dateTakenMs = dateModifiedSec * 1000L,
            bucketId = bucketId,
            bucketName = bucketName,
            relativePath = relativePath,
            isVideo = isVideo,
            isHiddenFile = isHiddenFile
        )
    }

    @Test
    fun `exclude mode hides excluded folders and shows others`() {
        val prefs = GalleryPreferencesState(
            showHiddenFolders = false,
            filterMode = FolderFilterMode.EXCLUDE_MODE,
            excludedBucketIds = setOf("whatsapp", "screenshots")
        )

        assertTrue(prefs.isFolderVisible("camera", isHiddenFolder = false))
        assertFalse(prefs.isFolderVisible("whatsapp", isHiddenFolder = false))
        assertFalse(prefs.isFolderVisible("screenshots", isHiddenFolder = false))
    }

    @Test
    fun `include only mode shows only selected folders`() {
        val prefs = GalleryPreferencesState(
            showHiddenFolders = false,
            filterMode = FolderFilterMode.INCLUDE_ONLY_MODE,
            includedBucketIds = setOf("camera", "trips")
        )

        assertTrue(prefs.isFolderVisible("camera", isHiddenFolder = false))
        assertTrue(prefs.isFolderVisible("trips", isHiddenFolder = false))
        assertFalse(prefs.isFolderVisible("downloads", isHiddenFolder = false))
    }

    @Test
    fun `include only mode with empty set shows all non-hidden folders`() {
        val prefs = GalleryPreferencesState(
            showHiddenFolders = false,
            filterMode = FolderFilterMode.INCLUDE_ONLY_MODE,
            includedBucketIds = emptySet()
        )

        assertTrue(prefs.isFolderVisible("camera", isHiddenFolder = false))
        assertTrue(prefs.isFolderVisible("downloads", isHiddenFolder = false))
        assertFalse(prefs.isFolderVisible("hidden:/storage/.secret", isHiddenFolder = true))
    }

    @Test
    fun `hidden folder visibility follows showHiddenFolders toggle`() {
        val hiddenBucket = "${MediaStoreRepository.HIDDEN_BUCKET_PREFIX}/storage/emulated/0/Private"
        val hiddenOff = GalleryPreferencesState(showHiddenFolders = false)
        val hiddenOn = GalleryPreferencesState(showHiddenFolders = true)
        val hiddenOnButExcluded = GalleryPreferencesState(
            showHiddenFolders = true,
            filterMode = FolderFilterMode.EXCLUDE_MODE,
            excludedBucketIds = setOf(hiddenBucket)
        )

        assertFalse(hiddenOff.isFolderVisible(hiddenBucket, isHiddenFolder = true))
        assertTrue(hiddenOn.isFolderVisible(hiddenBucket, isHiddenFolder = true))
        assertFalse(hiddenOnButExcluded.isFolderVisible(hiddenBucket, isHiddenFolder = true))
    }

    @Test
    fun `groupItemsIntoFolders computes counts latest timestamp and hidden flag`() {
        val items = listOf(
            fakeItem(id = "1", displayName = "a.jpg", extension = "jpg", dateModifiedSec = 100L, bucketId = "cam", bucketName = "Camera"),
            fakeItem(id = "2", displayName = "b.mp4", extension = "mp4", dateModifiedSec = 500L, bucketId = "cam", bucketName = "Camera", isVideo = true),
            fakeItem(
                id = "3",
                displayName = "c.jxl",
                extension = "jxl",
                dateModifiedSec = 300L,
                bucketId = "${MediaStoreRepository.HIDDEN_BUCKET_PREFIX}/sdcard/.vault",
                bucketName = ".vault",
                relativePath = ".vault/",
                isHiddenFile = true
            )
        )

        val folders = MediaStoreRepository.groupItemsIntoFolders(items)
        assertEquals(2, folders.size)

        val cam = folders.first { it.bucketId == "cam" }
        assertEquals(2, cam.itemCount)
        assertEquals(500L, cam.latestModifiedSec)
        assertTrue(cam.coverIsVideo)
        assertFalse(cam.isHiddenFolder)

        val vault = folders.first { it.isHiddenFolder }
        assertEquals(".vault", vault.displayName)
        assertEquals(1, vault.itemCount)
        assertTrue(vault.isHiddenFolder)
    }

    @Test
    fun `filterAndSortFolders applies hidden toggle exclude rules search and sort`() {
        val folders = listOf(
            GalleryFolder(
                "cam",
                "Camera",
                "DCIM/Camera/",
                TestUriSupport.create(),
                false,
                10,
                500L,
                isHiddenFolder = false
            ),
            GalleryFolder(
                "wa",
                "WhatsApp Images",
                "Android/media/",
                TestUriSupport.create(),
                false,
                50,
                900L,
                isHiddenFolder = false
            ),
            GalleryFolder(
                "hidden:/vault",
                ".vault",
                ".vault/",
                TestUriSupport.create(),
                false,
                3,
                700L,
                isHiddenFolder = true
            )
        )

        val prefs = GalleryPreferencesState(
            showHiddenFolders = true,
            filterMode = FolderFilterMode.EXCLUDE_MODE,
            excludedBucketIds = setOf("wa")
        )

        val result = MediaStoreRepository.filterAndSortFolders(
            folders = folders,
            prefs = prefs,
            searchQuery = "",
            sortOption = GallerySortOption.DATE_DESC
        )
        assertEquals(listOf("hidden:/vault", "cam"), result.map { it.bucketId })

        val searched = MediaStoreRepository.filterAndSortFolders(
            folders = folders,
            prefs = prefs,
            searchQuery = "cam",
            sortOption = GallerySortOption.NAME_ASC
        )
        assertEquals(listOf("cam"), searched.map { it.bucketId })
    }

    @Test
    fun `filterAndSortItems separates photos videos gif raw dng motion photos and sorts by resolution`() {
        val items = listOf(
            fakeItem("1", "photo.jpg", "jpg", sizeBytes = 500L, dateModifiedSec = 100L),
            fakeItem("2", "raw_shot.dng", "dng", sizeBytes = 8000L, dateModifiedSec = 200L),
            fakeItem("3", "loop.gif", "gif", mimeType = "image/gif", sizeBytes = 2000L, dateModifiedSec = 250L),
            fakeItem("4", "PXL_20261015_MP.jpg", "jpg", sizeBytes = 4000L, dateModifiedSec = 300L),
            fakeItem("5", "clip.mkv", "mkv", mimeType = "video/x-matroska", sizeBytes = 12000L, dateModifiedSec = 400L, isVideo = true)
        )

        assertEquals(
            listOf("5", "4", "3", "2", "1"),
            MediaStoreRepository.filterAndSortItems(items, GalleryMediaFilter.ALL, "", GallerySortOption.DATE_DESC).map { it.id }
        )
        assertEquals(
            listOf("4", "3", "2", "1"),
            MediaStoreRepository.filterAndSortItems(items, GalleryMediaFilter.PHOTOS, "", GallerySortOption.DATE_DESC).map { it.id }
        )
        assertEquals(
            listOf("5"),
            MediaStoreRepository.filterAndSortItems(items, GalleryMediaFilter.VIDEOS, "", GallerySortOption.DATE_DESC).map { it.id }
        )
        assertEquals(
            listOf("3"),
            MediaStoreRepository.filterAndSortItems(items, GalleryMediaFilter.GIF_ANIMATED, "", GallerySortOption.DATE_DESC).map { it.id }
        )
        assertEquals(
            listOf("2"),
            MediaStoreRepository.filterAndSortItems(items, GalleryMediaFilter.RAW_DNG, "", GallerySortOption.SIZE_DESC).map { it.id }
        )
        assertEquals(
            listOf("4"),
            MediaStoreRepository.filterAndSortItems(items, GalleryMediaFilter.MOTION_PHOTOS, "", GallerySortOption.DATE_DESC).map { it.id }
        )
    }

    @Test
    fun `pinned folders and virtual favorites sort ahead of regular folders and filter by media type`() {
        val folders = listOf(
            GalleryFolder(
                "cam",
                "Camera",
                "DCIM/Camera/",
                TestUriSupport.create(),
                false,
                10,
                500L,
                mediaTag = FolderMediaTag.PHOTOS,
                mediaTags = setOf(FolderMediaTag.PHOTOS)
            ),
            GalleryFolder(
                "movies",
                "Movies",
                "Movies/",
                TestUriSupport.create(),
                false,
                5,
                900L,
                mediaTag = FolderMediaTag.VIDEOS,
                mediaTags = setOf(FolderMediaTag.VIDEOS),
                isPinned = true
            ),
            GalleryFolder(
                MediaStoreRepository.FAVORITES_BUCKET_ID,
                "Favorites",
                "Favorites",
                TestUriSupport.create(),
                false,
                3,
                100L,
                mediaTag = FolderMediaTag.MIXED,
                mediaTags = setOf(FolderMediaTag.MIXED),
                isPinned = true,
                isVirtualFavorites = true
            )
        )
        val ordered = MediaStoreRepository.filterAndSortFolders(
            folders = folders,
            prefs = GalleryPreferencesState(),
            searchQuery = "",
            sortOption = GallerySortOption.DATE_DESC
        )
        assertEquals(listOf(MediaStoreRepository.FAVORITES_BUCKET_ID, "movies", "cam"), ordered.map { it.bucketId })

        val onlyVideos = MediaStoreRepository.filterAndSortFolders(
            folders = folders,
            prefs = GalleryPreferencesState(),
            searchQuery = "",
            sortOption = GallerySortOption.DATE_DESC,
            mediaTypeFilter = FolderMediaTag.VIDEOS
        )
        assertEquals(listOf("movies"), onlyVideos.map { it.bucketId })
    }

    @Test
    fun `format badges detect wide image and legacy video formats accurately`() {
        assertEquals("DNG", GalleryFormatUtils.computeFormatBadge("dng", "image/x-adobe-dng", false))
        assertEquals("RAW", GalleryFormatUtils.computeFormatBadge("cr2", "image/x-raw", false))
        assertEquals("JXL", GalleryFormatUtils.computeFormatBadge("jxl", "image/jxl", false))
        assertEquals("TIFF", GalleryFormatUtils.computeFormatBadge("tiff", "image/tiff", false))
        assertEquals("PSD", GalleryFormatUtils.computeFormatBadge("psd", "image/vnd.adobe.photoshop", false))
        assertEquals("QOI", GalleryFormatUtils.computeFormatBadge("qoi", "image/qoi", false))
        assertEquals("SVG", GalleryFormatUtils.computeFormatBadge("svg", "image/svg+xml", false))
        assertEquals("GIF", GalleryFormatUtils.computeFormatBadge("gif", "image/gif", false))
        assertEquals("AVIF", GalleryFormatUtils.computeFormatBadge("avif", "image/avif", false))
        assertEquals("HEIC", GalleryFormatUtils.computeFormatBadge("heic", "image/heic", false))
        assertNull(GalleryFormatUtils.computeFormatBadge("jpg", "image/jpeg", false))
        assertNull(GalleryFormatUtils.computeFormatBadge("png", "image/png", false))

        assertEquals("MKV", GalleryFormatUtils.computeFormatBadge("mkv", "video/x-matroska", true))
        assertEquals("AVI", GalleryFormatUtils.computeFormatBadge("avi", "video/x-msvideo", true))
        assertNull(GalleryFormatUtils.computeFormatBadge("mp4", "video/mp4", true))
    }
}
