package com.danielsapps.suite1337.core.gallery

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.ui.gallery.formatCompactFileSize
import com.danielsapps.suite1337.ui.gallery.formatShortDuration
import com.danielsapps.suite1337.ui.gallery.formatVideoResolutionBadge
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderMediaClassifierTest {

    private fun item(
        id: String,
        ext: String,
        durationMs: Long = 0L
    ): GalleryMediaItem {
        val spec = MediaFormatRegistry.fromExtension(ext)
        val isVideo = spec?.isVideo == true
        return GalleryMediaItem(
            id = id,
            mediaStoreId = null,
            uri = TestUriSupport.create(),
            displayName = "$id.$ext",
            mimeType = spec?.canonicalMime ?: "application/octet-stream",
            extension = ext,
            sizeBytes = 1024L,
            width = if (isVideo) 1920 else 0,
            height = if (isVideo) 1080 else 0,
            durationMs = durationMs,
            dateModifiedSec = 1_000L,
            dateTakenMs = 1_000_000L,
            bucketId = "bucket",
            bucketName = "Bucket",
            relativePath = "Bucket/",
            isVideo = isVideo,
            mediaFamily = spec?.family ?: MediaFamily.IMAGE
        )
    }

    @Test
    fun `classifies photos videos music keygen trackers audiobooks and mixed folders`() {
        val photos = listOf(item("1", "jpg"), item("2", "png"), item("3", "jxl"), item("4", "dng"), item("5", "heic"))
        assertEquals(FolderMediaTag.PHOTOS, FolderMediaClassifier.classifyItems(photos).tag)

        val videos = listOf(item("1", "mp4", 10_000L), item("2", "mkv", 20_000L), item("3", "mov", 5_000L))
        assertEquals(FolderMediaTag.VIDEOS, FolderMediaClassifier.classifyItems(videos).tag)

        val music = listOf(
            item("1", "mp3", 210_000L),
            item("2", "flac", 240_000L),
            item("3", "opus", 180_000L)
        )
        assertEquals(FolderMediaTag.MUSIC, FolderMediaClassifier.classifyItems(music).tag)

        val trackers = listOf(item("1", "xm"), item("2", "it"), item("3", "s3m"), item("4", "mid"))
        assertEquals(FolderMediaTag.KEYGEN_TRACKERS, FolderMediaClassifier.classifyItems(trackers).tag)

        val m4bAudiobooks = listOf(item("1", "m4b", 3_600_000L), item("2", "m4b", 2_400_000L))
        assertEquals(FolderMediaTag.AUDIOBOOKS, FolderMediaClassifier.classifyItems(m4bAudiobooks).tag)

        val longMp3Audiobooks = listOf(
            item("1", "mp3", 25L * 60L * 1000L),
            item("2", "mp3", 35L * 60L * 1000L)
        )
        assertEquals(FolderMediaTag.AUDIOBOOKS, FolderMediaClassifier.classifyItems(longMp3Audiobooks).tag)

        val mixed = listOf(item("1", "jpg"), item("2", "jpg"), item("3", "mp4", 10_000L), item("4", "mp4", 10_000L))
        val mixedResult = FolderMediaClassifier.classifyItems(mixed)
        assertEquals(FolderMediaTag.MIXED, mixedResult.tag)
        assertFalse(mixedResult.isManualOverride)
    }

    @Test
    fun `manual folder tag override always takes precedence over automatic classification`() {
        val photos = listOf(item("1", "jpg"), item("2", "png"))
        val overridden = FolderMediaClassifier.classifyItems(
            items = photos,
            manualOverride = FolderMediaTag.AUDIOBOOKS
        )
        assertEquals(FolderMediaTag.AUDIOBOOKS, overridden.tag)
        assertTrue(overridden.isManualOverride)
        assertEquals(FolderLaunchMode.AUDIOBOOK_RESUME, FolderMediaClassifier.resolveLaunchMode(overridden.tags))
    }

    @Test
    fun `multi-tag overrides combine tags and resolve launch mode deterministically`() {
        assertEquals(R.string.folder_tag_keygen_trackers, FolderMediaTag.KEYGEN_TRACKERS.labelRes)

        val photos = listOf(item("1", "jpg"), item("2", "png"))
        val combined = FolderMediaClassifier.classifyItems(
            items = photos,
            manualOverrides = setOf(FolderMediaTag.MUSIC, FolderMediaTag.KEYGEN_TRACKERS)
        )
        assertTrue(combined.isManualOverride)
        assertEquals(setOf(FolderMediaTag.MUSIC, FolderMediaTag.KEYGEN_TRACKERS), combined.tags)
        assertEquals(FolderLaunchMode.MUSIC_PLAYLIST, FolderMediaClassifier.resolveLaunchMode(combined.tags))

        val audiobookCombined = FolderMediaClassifier.classifyItems(
            items = photos,
            manualOverrides = setOf(FolderMediaTag.AUDIOBOOKS, FolderMediaTag.MUSIC)
        )
        assertEquals(FolderLaunchMode.AUDIOBOOK_RESUME, FolderMediaClassifier.resolveLaunchMode(audiobookCombined.tags))
    }

    @Test
    fun `video short-edge resolution badge and compact formatters match thresholds`() {
        assertEquals("16K", formatVideoResolutionBadge(15360, 8640))
        assertEquals("8K", formatVideoResolutionBadge(7680, 4320))
        assertEquals("4K", formatVideoResolutionBadge(3840, 2160))
        assertEquals("4K", formatVideoResolutionBadge(2160, 3840)) // Portrait 4K
        assertEquals("2K", formatVideoResolutionBadge(2560, 1440))
        assertEquals("1080p", formatVideoResolutionBadge(1920, 1080))
        assertEquals("720p", formatVideoResolutionBadge(1280, 720))
        assertEquals("480p", formatVideoResolutionBadge(854, 480))
        assertEquals("360p", formatVideoResolutionBadge(640, 360))
        assertNull(formatVideoResolutionBadge(0, 0))

        assertEquals("24.5 MB", formatCompactFileSize((24.5 * 1024 * 1024).toLong()))
        assertEquals("512 KB", formatCompactFileSize(512 * 1024L))
        assertEquals("1:05", formatShortDuration(65_000L))
        assertEquals("1:02:03", formatShortDuration((3600 + 120 + 3) * 1000L))
    }
}
