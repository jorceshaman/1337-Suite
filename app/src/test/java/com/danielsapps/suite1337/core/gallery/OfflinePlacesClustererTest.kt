package com.danielsapps.suite1337.core.gallery

import android.net.TestUriSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePlacesClustererTest {

    private fun item(id: String, dateMs: Long): GalleryMediaItem {
        return GalleryMediaItem(
            id = id,
            mediaStoreId = id.toLongOrNull(),
            uri = TestUriSupport.create("content://media/$id"),
            displayName = "IMG_$id.jpg",
            mimeType = "image/jpeg",
            extension = "jpg",
            sizeBytes = 1024L,
            width = 1920,
            height = 1080,
            durationMs = 0L,
            dateModifiedSec = dateMs / 1000L,
            dateTakenMs = dateMs,
            bucketId = "camera",
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
            isVideo = false
        )
    }

    @Test
    fun `clusters nearby coordinates and falls back cleanly to formatted coordinates when offline`() {
        val points = listOf(
            // Two photos in San Francisco (~3 km apart)
            GeotaggedMediaPoint(
                item("1", 1000L),
                37.7749,
                -122.4194,
                cachedPlaceLabel = "San Francisco, CA"
            ),
            GeotaggedMediaPoint(item("2", 2000L), 37.8044, -122.2712, cachedPlaceLabel = null),
            // One photo in Tokyo (no cached Geocoder label -> coordinate fallback)
            GeotaggedMediaPoint(item("3", 3000L), 35.6762, 139.6503, cachedPlaceLabel = null),
            // Invalid 0,0 point must be ignored
            GeotaggedMediaPoint(item("4", 4000L), 0.0, 0.0, cachedPlaceLabel = null)
        )

        val clusters = OfflinePlacesClusterer.clusterPoints(points, radiusKm = 25.0)
        assertEquals(2, clusters.size)

        // Largest cluster first (SF with 2 items)
        val sfCluster = clusters[0]
        assertEquals(2, sfCluster.itemCount)
        assertEquals("San Francisco, CA", sfCluster.displayLabel)

        // Tokyo cluster falls back to formatted coordinates
        val tokyoCluster = clusters[1]
        assertEquals(1, tokyoCluster.itemCount)
        assertEquals("35.68°N, 139.65°E", tokyoCluster.displayLabel)
        assertEquals(tokyoCluster.coordinateLabel, tokyoCluster.displayLabel)
    }

    @Test
    fun `haversine distance is accurate for SF to LA`() {
        val distKm = OfflinePlacesClusterer.haversineKm(37.7749, -122.4194, 34.0522, -118.2437)
        assertTrue("Expected ~559km, got $distKm", distKm in 540.0..580.0)
    }
}
