package com.danielsapps.suite1337.core.gallery

import android.net.TestUriSupport
import com.danielsapps.suite1337.data.local.MediaMetadataCacheEntity
import com.danielsapps.suite1337.data.local.MediaTagEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.Locale

class OfflineMediaSearchEngineTest {

    private fun sampleItem(
        id: String,
        uriStr: String,
        name: String,
        ext: String,
        folder: String,
        dateTakenMs: Long,
        isVideo: Boolean = false
    ): GalleryMediaItem {
        return GalleryMediaItem(
            id = id,
            mediaStoreId = id.toLongOrNull(),
            uri = TestUriSupport.create(uriStr),
            displayName = name,
            mimeType = GalleryFormatUtils.guessMimeType(ext, isVideo),
            extension = ext,
            sizeBytes = 2048L,
            width = 4032,
            height = 3024,
            durationMs = if (isVideo) 15_000L else 0L,
            dateModifiedSec = dateTakenMs / 1000L,
            dateTakenMs = dateTakenMs,
            bucketId = folder.lowercase(Locale.US),
            bucketName = folder,
            relativePath = "DCIM/$folder/",
            isVideo = isVideo
        )
    }

    @Test
    fun `searches across filename folder extension camera model human date and AI tags`() {
        val oct2026 = Calendar.getInstance(Locale.US).apply {
            set(2026, Calendar.OCTOBER, 15, 18, 30, 0)
        }.timeInMillis
        val jan2025 = Calendar.getInstance(Locale.US).apply {
            set(2025, Calendar.JANUARY, 5, 10, 0, 0)
        }.timeInMillis

        val photoDng = sampleItem("1", "content://media/1", "PXL_beach.dng", "dng", "Camera", oct2026)
        val photoJxl = sampleItem("2", "content://media/2", "portrait_studio.jxl", "jxl", "Portraits", jan2025)
        val clipMkv = sampleItem("3", "content://media/3", "concert_live.mkv", "mkv", "Concerts", oct2026, isVideo = true)

        val items = listOf(photoDng, photoJxl, clipMkv)
        val meta = mapOf(
            "content://media/1" to MediaMetadataCacheEntity(
                uri = "content://media/1",
                dateTakenMs = oct2026,
                cameraMake = "Google",
                cameraModel = "Pixel 9 Pro",
                placeLabel = "San Francisco, California"
            ),
            "content://media/2" to MediaMetadataCacheEntity(
                uri = "content://media/2",
                dateTakenMs = jan2025,
                cameraMake = "Sony",
                cameraModel = "A7 IV"
            )
        )
        val tags = mapOf(
            "content://media/1" to listOf(
                MediaTagEntity("content://media/1", "sunset", 0.96f, MediaTagEntity.SOURCE_AI),
                MediaTagEntity("content://media/1", "ocean", 0.88f, MediaTagEntity.SOURCE_AI)
            ),
            "content://media/3" to listOf(
                MediaTagEntity("content://media/3", "music", 1.0f, MediaTagEntity.SOURCE_USER)
            )
        )

        // Human-readable date + AI tag + camera model combined query
        val res1 = OfflineMediaSearchEngine.search(
            items = items,
            rawQuery = "October 2026 sunset Pixel",
            metadataByUri = meta,
            tagsByUri = tags
        )
        assertEquals(listOf("1"), res1.map { it.item.id })

        // Extension search (JXL)
        val resJxl = OfflineMediaSearchEngine.search(
            items = items,
            rawQuery = "JXL",
            metadataByUri = meta,
            tagsByUri = tags
        )
        assertEquals(listOf("2"), resJxl.map { it.item.id })

        // Selected AI tag chip + year filter
        val resTag = OfflineMediaSearchEngine.search(
            items = items,
            rawQuery = "2026",
            selectedTags = setOf("sunset"),
            metadataByUri = meta,
            tagsByUri = tags
        )
        assertEquals(listOf("1"), resTag.map { it.item.id })

        // Extension filter pill (MKV)
        val resMkv = OfflineMediaSearchEngine.search(
            items = items,
            rawQuery = "",
            extensionFilter = "MKV",
            metadataByUri = meta,
            tagsByUri = tags
        )
        assertEquals(listOf("3"), resMkv.map { it.item.id })
    }

    @Test
    fun `parses ISO-6709 video location strings cleanly`() {
        val sf = OfflineMediaSearchEngine.parseIso6709Location("+37.7749-122.4194/")
        assertNotNull(sf)
        assertEquals(37.7749, sf!!.first, 0.0001)
        assertEquals(-122.4194, sf.second, 0.0001)

        assertNull(OfflineMediaSearchEngine.parseIso6709Location("+0.0000+0.0000/"))
        assertNull(OfflineMediaSearchEngine.parseIso6709Location("invalid"))
    }
}
