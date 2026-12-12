package com.danielsapps.suite1337.core.gallery

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateSelectionStrategyTest {

    private fun makeItem(
        id: String,
        displayName: String = "$id.jpg",
        extension: String = "jpg",
        mimeType: String = "image/jpeg",
        sizeBytes: Long = 1_000_000L,
        width: Int = 1920,
        height: Int = 1080,
        dateTakenMs: Long = 1_700_000_000_000L,
        bucketId: String = "bucket_camera",
        bucketName: String = "Camera"
    ): GalleryMediaItem = GalleryMediaItem(
        id = id,
        mediaStoreId = id.hashCode().toLong(),
        uri = TestUriSupport.create(),
        displayName = displayName,
        mimeType = mimeType,
        extension = extension,
        sizeBytes = sizeBytes,
        width = width,
        height = height,
        durationMs = 0L,
        dateModifiedSec = dateTakenMs / 1000L,
        dateTakenMs = dateTakenMs,
        bucketId = bucketId,
        bucketName = bucketName,
        relativePath = "DCIM/$bucketName/",
        isVideo = false
    )

    @Test
    fun keepHighestQualityAndKeepLowestResolutionPickOppositeKeepers() {
        val hiRes = makeItem(id = "hi", width = 4000, height = 3000, sizeBytes = 4_000_000L)
        val loRes = makeItem(id = "lo", width = 1280, height = 720, sizeBytes = 500_000L)
        val group = DuplicateGroup(
            "g1",
            isExact = false,
            items = listOf(loRes, hiRes),
            reasonText = UiText.DynamicString("Similar")
        )

        val toDeleteKeepHigh = DuplicateSelectionEngine.selectIdsToDelete(
            listOf(group),
            DuplicateSelectionStrategy.KEEP_HIGHEST_QUALITY
        )
        assertEquals(setOf("lo"), toDeleteKeepHigh)

        val toDeleteKeepLow = DuplicateSelectionEngine.selectIdsToDelete(
            listOf(group),
            DuplicateSelectionStrategy.KEEP_LOWEST_RESOLUTION
        )
        assertEquals(setOf("hi"), toDeleteKeepLow)
    }

    @Test
    fun keepOldestAndKeepNewestRespectTimestamps() {
        val oldest = makeItem(id = "old", dateTakenMs = 1_600_000_000_000L)
        val mid = makeItem(id = "mid", dateTakenMs = 1_650_000_000_000L)
        val newest = makeItem(id = "new", dateTakenMs = 1_700_000_000_000L)
        val group = DuplicateGroup(
            "g2",
            isExact = true,
            items = listOf(mid, newest, oldest),
            reasonText = UiText.DynamicString("Exact")
        )

        assertEquals(
            setOf("mid", "new"),
            DuplicateSelectionEngine.selectIdsToDelete(listOf(group), DuplicateSelectionStrategy.KEEP_OLDEST)
        )
        assertEquals(
            setOf("old", "mid"),
            DuplicateSelectionEngine.selectIdsToDelete(listOf(group), DuplicateSelectionStrategy.KEEP_NEWEST)
        )
    }

    @Test
    fun keepLargestCleanFilenameRawMasterAndManualNoneWorkAsExpected() {
        val smallCopy = makeItem(
            id = "copy",
            displayName = "IMG_20250101_001 (1).jpg",
            extension = "jpg",
            sizeBytes = 800_000L,
            width = 4000,
            height = 3000
        )
        val whatsappForward = makeItem(
            id = "wa",
            displayName = "IMG-20250101-WA0042.jpg",
            extension = "jpg",
            sizeBytes = 300_000L,
            width = 1600,
            height = 1200
        )
        val cleanOrig = makeItem(
            id = "orig",
            displayName = "IMG_20250101_001.jpg",
            extension = "jpg",
            sizeBytes = 2_500_000L,
            width = 4000,
            height = 3000
        )
        val rawMaster = makeItem(
            id = "raw",
            displayName = "IMG_20250101_001_master.dng",
            extension = "dng",
            mimeType = "image/x-adobe-dng",
            sizeBytes = 18_000_000L,
            width = 4000,
            height = 3000
        )

        val nameGroup = DuplicateGroup(
            "g3",
            isExact = false,
            items = listOf(smallCopy, whatsappForward, cleanOrig),
            reasonText = UiText.DynamicString("Similar")
        )
        assertEquals(
            setOf("copy", "wa"),
            DuplicateSelectionEngine.selectIdsToDelete(listOf(nameGroup), DuplicateSelectionStrategy.KEEP_CLEAN_FILENAME)
        )
        assertEquals(
            setOf("copy", "wa"),
            DuplicateSelectionEngine.selectIdsToDelete(listOf(nameGroup), DuplicateSelectionStrategy.KEEP_LARGEST_FILE)
        )

        val rawGroup = DuplicateGroup(
            "g4",
            isExact = false,
            items = listOf(cleanOrig, rawMaster),
            reasonText = UiText.DynamicString("Similar")
        )
        assertEquals(
            setOf("orig"),
            DuplicateSelectionEngine.selectIdsToDelete(listOf(rawGroup), DuplicateSelectionStrategy.KEEP_RAW_LOSSLESS_MASTER)
        )

        assertTrue(
            DuplicateSelectionEngine.selectIdsToDelete(listOf(rawGroup), DuplicateSelectionStrategy.MANUAL_NONE).isEmpty()
        )
    }

    @Test
    fun protectedFoldersAreNeverSelectedForDeletion() {
        val protectedOlderSmaller = makeItem(
            id = "protected_item",
            sizeBytes = 500_000L,
            width = 1280,
            height = 720,
            bucketId = "bucket_dcim_camera",
            bucketName = "Camera"
        )
        val unprotectedLarger = makeItem(
            id = "unprotected_item",
            sizeBytes = 5_000_000L,
            width = 4000,
            height = 3000,
            bucketId = "bucket_downloads",
            bucketName = "Downloads"
        )

        val mixedGroup = DuplicateGroup(
            "g_mixed",
            isExact = true,
            items = listOf(protectedOlderSmaller, unprotectedLarger),
            reasonText = UiText.DynamicString("Exact")
        )
        val selected = DuplicateSelectionEngine.selectIdsToDelete(
            groups = listOf(mixedGroup),
            strategy = DuplicateSelectionStrategy.KEEP_HIGHEST_QUALITY,
            protectedBucketIds = setOf("bucket_dcim_camera")
        )
        assertFalse("protected_item" in selected)
        assertEquals(setOf("unprotected_item"), selected)

        // If every item in the group is inside protected folders, 0 items are selected
        val allProtectedGroup = DuplicateGroup(
            "g_all_protected",
            isExact = true,
            items = listOf(
                protectedOlderSmaller,
                makeItem(id = "protected_item_2", bucketId = "bucket_dcim_camera")
            ),
            reasonText = UiText.DynamicString("Exact")
        )
        val selectedAllProtected = DuplicateSelectionEngine.selectIdsToDelete(
            groups = listOf(allProtectedGroup),
            strategy = DuplicateSelectionStrategy.KEEP_OLDEST,
            protectedBucketIds = setOf("bucket_dcim_camera")
        )
        assertTrue(selectedAllProtected.isEmpty())
    }
}
