package com.danielsapps.suite1337.core.music.surface

import com.danielsapps.suite1337.core.music.library.MusicAlbumSummary
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SurfaceSpatialLayoutAndFrustumTest {

    private fun sampleAlbum(
        artist: String,
        album: String,
        genre: String = "Electronic",
        year: Int = 2022,
        trackCount: Int = 10
    ) = MusicAlbumSummary(
        albumKey = "$artist\u001F$album",
        album = album,
        artist = artist,
        albumArtist = artist,
        year = year,
        genre = genre,
        artworkUri = "content://media/external/audio/albumart/${abs(album.hashCode())}",
        sourceType = MusicTrackEntity.SOURCE_LOCAL,
        trackCount = trackCount,
        totalDurationMs = trackCount * 180_000L,
        averageRating = 4f,
        hasFavorites = false,
        isLossless = false,
        tracks = emptyList()
    )

    @Test
    fun `layout coordinates are strictly deterministic regardless of input ordering`() {
        val ordered = listOf(
            sampleAlbum("Aphex Twin", "Selected Ambient Works 85-92", "Ambient", 1992, 13),
            sampleAlbum("Boards of Canada", "Music Has the Right to Children", "IDM", 1998, 17),
            sampleAlbum("Daft Punk", "Discovery", "Electronic", 2001, 14),
            sampleAlbum("Daft Punk", "Random Access Memories", "Electronic", 2013, 13),
            sampleAlbum("Tycho", "Dive", "Ambient", 2011, 10)
        )
        val shuffled = listOf(ordered[3], ordered[0], ordered[4], ordered[2], ordered[1])

        val layoutA = SurfaceSpatialLayoutEngine.buildLayout(ordered, SurfaceGroupingMode.ARTISTS)
        val layoutB = SurfaceSpatialLayoutEngine.buildLayout(shuffled, SurfaceGroupingMode.ARTISTS)

        assertEquals(layoutA.clusters.size, layoutB.clusters.size)
        assertEquals(layoutA.tiles.size, layoutB.tiles.size)
        layoutA.clusters.zip(layoutB.clusters).forEach { (a, b) ->
            assertEquals(a.label, b.label)
            assertEquals(a.left, b.left, 0.001f)
            assertEquals(a.top, b.top, 0.001f)
            assertEquals(a.right, b.right, 0.001f)
            assertEquals(a.bottom, b.bottom, 0.001f)
            assertEquals(a.tagFontSizeSp, b.tagFontSizeSp, 0.001f)
            assertEquals(a.tagFontWeight, b.tagFontWeight)
        }
        layoutA.tiles.zip(layoutB.tiles).forEach { (a, b) ->
            assertEquals(a.album.albumKey, b.album.albumKey)
            assertEquals(a.left, b.left, 0.001f)
            assertEquals(a.top, b.top, 0.001f)
        }
    }

    @Test
    fun `clusters and tiles never overlap in either Artist or Genre grouping mode`() {
        val albums = (1..24).map { idx ->
            sampleAlbum(
                artist = "Artist ${(idx % 7) + 1}",
                album = "Album $idx",
                genre = if (idx % 3 == 0) "Rock" else if (idx % 3 == 1) "Jazz" else "Ambient",
                year = 2000 + idx,
                trackCount = 5 + idx
            )
        }

        for (mode in SurfaceGroupingMode.entries) {
            val layout = SurfaceSpatialLayoutEngine.buildLayout(albums, mode)
            for (i in layout.clusters.indices) {
                val a = layout.clusters[i]
                for (j in i + 1 until layout.clusters.size) {
                    val b = layout.clusters[j]
                    val overlaps = a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
                    assertFalse("Clusters ${a.label} and ${b.label} overlap in $mode", overlaps)
                }
            }
            for (i in layout.tiles.indices) {
                val a = layout.tiles[i]
                for (j in i + 1 until layout.tiles.size) {
                    val b = layout.tiles[j]
                    val overlaps = a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
                    assertFalse("Tiles ${a.album.albumKey} and ${b.album.albumKey} overlap in $mode", overlaps)
                }
            }
        }
    }

    @Test
    fun `stage 1 tag font size and weight scale monotonically with track count`() {
        val albums = listOf(
            sampleAlbum("Small Band", "EP", trackCount = 2),
            sampleAlbum("Medium Band", "LP", trackCount = 25),
            sampleAlbum("Huge Artist", "Anthology", trackCount = 150)
        )
        val layout = SurfaceSpatialLayoutEngine.buildLayout(albums, SurfaceGroupingMode.ARTISTS)
        val small = layout.clusters.first { it.label == "Small Band" }
        val med = layout.clusters.first { it.label == "Medium Band" }
        val huge = layout.clusters.first { it.label == "Huge Artist" }

        assertTrue(small.tagFontSizeSp < med.tagFontSizeSp)
        assertTrue(med.tagFontSizeSp < huge.tagFontSizeSp)
        assertTrue(small.tagFontWeight <= med.tagFontWeight)
        assertTrue(med.tagFontWeight <= huge.tagFontWeight)
    }

    @Test
    fun `camera math pins pinch centroid world coordinate, clamps zoom, and smoothsteps morph`() {
        val bounds = SurfaceWorldBounds(0f, 0f, 10_000f, 8_000f)
        val camX = 3_500f
        val camY = 2_400f
        val oldZoom = 0.75f
        val viewportW = 1080f
        val viewportH = 2200f
        val centroidX = 760f
        val centroidY = 920f

        val worldBeforeX = SurfaceCameraMath.screenToWorldX(centroidX, camX, oldZoom, viewportW)
        val worldBeforeY = SurfaceCameraMath.screenToWorldY(centroidY, camY, oldZoom, viewportH)

        val zoomed = SurfaceCameraMath.applyAnchoredZoomAndPan(
            cameraX = camX,
            cameraY = camY,
            currentZoom = oldZoom,
            zoomChange = 1.6f,
            panScreenX = 0f,
            panScreenY = 0f,
            centroidScreenX = centroidX,
            centroidScreenY = centroidY,
            viewportWidth = viewportW,
            viewportHeight = viewportH,
            worldBounds = bounds
        )

        val worldAfterX = SurfaceCameraMath.screenToWorldX(centroidX, zoomed.cameraX, zoomed.zoom, viewportW)
        val worldAfterY = SurfaceCameraMath.screenToWorldY(centroidY, zoomed.cameraY, zoomed.zoom, viewportH)
        assertEquals(worldBeforeX, worldAfterX, 0.01f)
        assertEquals(worldBeforeY, worldAfterY, 0.01f)

        // Clamping checks
        assertEquals(SurfaceCameraMath.MIN_ZOOM, SurfaceCameraMath.clampZoom(0.05f), 0.0001f)
        assertEquals(SurfaceCameraMath.MAX_ZOOM, SurfaceCameraMath.clampZoom(9.0f), 0.0001f)

        // Stage thresholds
        assertEquals(SurfaceZoomStage.STAGE_1_TAG_CLOUD, SurfaceCameraMath.resolveStage(0.60f))
        assertEquals(SurfaceZoomStage.STAGE_2_ALBUM_WALL, SurfaceCameraMath.resolveStage(1.25f))
        assertEquals(SurfaceZoomStage.STAGE_3_POP_CARD, SurfaceCameraMath.resolveStage(1.95f))

        // Morph smoothstep continuity
        assertEquals(0f, SurfaceCameraMath.computeMorphProgress(0.50f), 0.0001f)
        assertEquals(1f, SurfaceCameraMath.computeMorphProgress(1.10f), 0.0001f)
        val midMorph = SurfaceCameraMath.computeMorphProgress(0.87f)
        assertTrue(midMorph in 0.4f..0.6f)
    }

    @Test
    fun `frustum culling handles 5000 albums with strict culling, buffer reuse, and accurate hit testing`() {
        val albums = (0 until 5_000).map { i ->
            sampleAlbum(
                artist = "Artist_${i / 5}",
                album = "Album_$i",
                genre = "Genre_${i % 12}",
                trackCount = 10
            )
        }
        val layout = SurfaceSpatialLayoutEngine.buildLayout(albums, SurfaceGroupingMode.ARTISTS)
        assertEquals(1_000, layout.clusters.size)
        assertEquals(5_000, layout.tiles.size)

        val buffer = layout.createFrameBuffer()

        // Stage 1 overview excludes album tiles to keep draw work minimal.
        SurfaceSpatialLayoutEngine.cullFrustumInto(
            layout = layout,
            cameraX = layout.worldBounds.centerX,
            cameraY = layout.worldBounds.centerY,
            zoom = 0.55f,
            viewportWidth = 1080f,
            viewportHeight = 2000f,
            marginPx = 64f,
            outBuffer = buffer
        )
        assertTrue(buffer.visibleClusterCount in 1..layout.clusters.size)
        assertTrue(buffer.visibleClusterCount < layout.clusters.size)
        assertEquals(0, buffer.visibleTileCount)

        // Stage 2 zoomed onto a single tile returns only a small frustum subset & reuses buffer cleanly.
        val targetTile = layout.tiles[2_500]
        var lastTileCount = 0
        repeat(100) {
            SurfaceSpatialLayoutEngine.cullFrustumInto(
                layout = layout,
                cameraX = targetTile.centerX,
                cameraY = targetTile.centerY,
                zoom = 1.35f,
                viewportWidth = 1080f,
                viewportHeight = 1920f,
                marginPx = 0f,
                outBuffer = buffer
            )
            lastTileCount = buffer.visibleTileCount
        }
        assertTrue("Expected strict culling (< 150 tiles), got $lastTileCount", lastTileCount in 1..150)

        val visibleIds = (0 until buffer.visibleTileCount).map { buffer.visibleTileIndices[it] }.toSet()
        assertTrue(targetTile.index in visibleIds)

        // Off-world viewport returns zero clusters and zero tiles.
        SurfaceSpatialLayoutEngine.cullFrustumInto(
            layout = layout,
            cameraX = layout.worldBounds.maxX + 50_000f,
            cameraY = layout.worldBounds.maxY + 50_000f,
            zoom = 1.2f,
            viewportWidth = 1080f,
            viewportHeight = 1920f,
            marginPx = 0f,
            outBuffer = buffer
        )
        assertEquals(0, buffer.visibleClusterCount)
        assertEquals(0, buffer.visibleTileCount)

        // Hit testing resolves exact tile and cluster.
        val hitTile = SurfaceSpatialLayoutEngine.hitTestTile(layout, targetTile.centerX, targetTile.centerY)
        assertNotNull(hitTile)
        assertEquals(targetTile.album.albumKey, hitTile!!.album.albumKey)

        val hitCluster = SurfaceSpatialLayoutEngine.hitTestCluster(layout, targetTile.centerX, targetTile.centerY)
        assertNotNull(hitCluster)
        assertEquals(targetTile.clusterIndex, hitCluster!!.index)

        assertNull(SurfaceSpatialLayoutEngine.hitTestTile(layout, -9999f, -9999f))
    }
}
