package com.danielsapps.suite1337.core.music.surface

import com.danielsapps.suite1337.core.music.library.MusicAlbumSummary
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

enum class SurfaceGroupingMode {
    ARTISTS,
    GENRES
}

data class SurfaceAlbumTileNode(
    val index: Int,
    val clusterIndex: Int,
    val album: MusicAlbumSummary,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val colorSeed: Int
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

data class SurfaceClusterNode(
    val index: Int,
    val label: String,
    val trackCount: Int,
    val albumCount: Int,
    val tagFontSizeSp: Float,
    val tagFontWeight: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val headerBaselineY: Float,
    val firstTileIndex: Int,
    val tileCount: Int,
    val accentSeed: Int
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

/**
 * Pre-allocated primitive frame output buffer reused across Canvas draw frames for
 * zero per-frame allocations during 60/120 Hz pan, zoom, and fling gestures.
 */
class VisibleSurfaceFrameBuffer(
    maxClusters: Int,
    maxTiles: Int
) {
    var visibleClusterIndices: IntArray = IntArray(maxClusters.coerceAtLeast(1))
        private set
    var visibleClusterCount: Int = 0
        internal set

    var visibleTileIndices: IntArray = IntArray(maxTiles.coerceAtLeast(1))
        private set
    var visibleTileCount: Int = 0
        internal set

    internal var clusterSeenStamp: IntArray = IntArray(maxClusters.coerceAtLeast(1))
        private set
    internal var currentStamp: Int = 1

    fun ensureCapacity(clusterCount: Int, tileCount: Int) {
        if (visibleClusterIndices.size < clusterCount) {
            visibleClusterIndices = IntArray(clusterCount)
            clusterSeenStamp = IntArray(clusterCount)
            currentStamp = 1
        }
        if (visibleTileIndices.size < tileCount) {
            visibleTileIndices = IntArray(tileCount)
        }
    }

    internal fun beginFrame() {
        visibleClusterCount = 0
        visibleTileCount = 0
        currentStamp++
        if (currentStamp == Int.MAX_VALUE) {
            clusterSeenStamp.fill(0)
            currentStamp = 1
        }
    }

    internal fun addClusterIfUnseen(clusterIndex: Int): Boolean {
        if (clusterSeenStamp[clusterIndex] == currentStamp) return false
        clusterSeenStamp[clusterIndex] = currentStamp
        if (visibleClusterCount < visibleClusterIndices.size) {
            visibleClusterIndices[visibleClusterCount++] = clusterIndex
        }
        return true
    }

    internal fun addTile(tileIndex: Int) {
        if (visibleTileCount < visibleTileIndices.size) {
            visibleTileIndices[visibleTileCount++] = tileIndex
        }
    }
}

class SurfaceSpatialLayout(
    val groupingMode: SurfaceGroupingMode,
    val clusters: List<SurfaceClusterNode>,
    val tiles: List<SurfaceAlbumTileNode>,
    val worldBounds: SurfaceWorldBounds,
    internal val cellSize: Float,
    internal val gridMinX: Float,
    internal val gridMinY: Float,
    internal val gridCols: Int,
    internal val gridRows: Int,
    /** Flattened spatial grid buckets indexed by `row * gridCols + col`. */
    internal val cellClusterBuckets: Array<IntArray>
) {
    val isEmpty: Boolean get() = tiles.isEmpty()

    fun createFrameBuffer(): VisibleSurfaceFrameBuffer =
        VisibleSurfaceFrameBuffer(maxClusters = clusters.size, maxTiles = tiles.size)
}

/**
 * Pure-Kotlin deterministic 2D shelf-packed spatial layout & spatial-hash frustum culler.
 *
 * Guarantees identical coordinates across app launches regardless of query/list order so user
 * spatial muscle memory persists. Designed to handle 50,000+ tracks / 5,000+ albums smoothly.
 */
object SurfaceSpatialLayoutEngine {

    const val TILE_SIZE = 156f
    const val TILE_GAP = 12f
    const val HEADER_HEIGHT = 34f
    const val CLUSTER_PADDING = 14f
    const val CLUSTER_GAP = 44f
    const val CELL_SIZE = 1_024f
    const val WORLD_ASPECT_RATIO = 1.35f

    private data class DraftCluster(
        val label: String,
        val albums: List<MusicAlbumSummary>,
        val trackCount: Int,
        val cols: Int,
        val rows: Int,
        val width: Float,
        val height: Float
    )

    fun buildLayout(
        albums: List<MusicAlbumSummary>,
        groupingMode: SurfaceGroupingMode,
        unknownArtistLabel: String = "Unknown Artist",
        unknownGenreLabel: String = "Unclassified"
    ): SurfaceSpatialLayout {
        if (albums.isEmpty()) {
            return SurfaceSpatialLayout(
                groupingMode = groupingMode,
                clusters = emptyList(),
                tiles = emptyList(),
                worldBounds = SurfaceWorldBounds(0f, 0f, 1_000f, 700f),
                cellSize = CELL_SIZE,
                gridMinX = 0f,
                gridMinY = 0f,
                gridCols = 1,
                gridRows = 1,
                cellClusterBuckets = arrayOf(IntArray(0))
            )
        }

        val grouped = albums.groupBy { album ->
            when (groupingMode) {
                SurfaceGroupingMode.ARTISTS -> album.artist.ifBlank { unknownArtistLabel }
                SurfaceGroupingMode.GENRES -> album.genre.ifBlank { unknownGenreLabel }
            }
        }

        // Canonical alphabetical order keeps artist/genre neighborhoods stable across sessions.
        val drafts = grouped.entries
            .sortedBy { it.key.lowercase(Locale.ROOT) }
            .map { (label, groupAlbums) ->
                val sortedAlbums = groupAlbums.sortedWith(
                    compareBy<MusicAlbumSummary>(
                        { if (it.year > 0) -it.year else 0 },
                        { it.album.lowercase(Locale.ROOT) },
                        { it.albumKey.lowercase(Locale.ROOT) }
                    )
                )
                val cols = ceil(sqrt(sortedAlbums.size.toDouble())).toInt().coerceAtLeast(1)
                val rows = ceil(sortedAlbums.size.toDouble() / cols).toInt().coerceAtLeast(1)
                val contentW = cols * TILE_SIZE + (cols - 1) * TILE_GAP
                val contentH = rows * TILE_SIZE + (rows - 1) * TILE_GAP
                val totalW = contentW + CLUSTER_PADDING * 2f
                val totalH = HEADER_HEIGHT + contentH + CLUSTER_PADDING * 2f
                DraftCluster(
                    label = label,
                    albums = sortedAlbums,
                    trackCount = sortedAlbums.sumOf { it.trackCount },
                    cols = cols,
                    rows = rows,
                    width = totalW,
                    height = totalH
                )
            }

        val maxClusterW = drafts.maxOf { it.width }
        val totalArea = drafts.sumOf { ((it.width + CLUSTER_GAP) * (it.height + CLUSTER_GAP)).toDouble() }
        val targetRowWidth = max(maxClusterW + CLUSTER_GAP, sqrt(totalArea * WORLD_ASPECT_RATIO).toFloat())

        val clusters = ArrayList<SurfaceClusterNode>(drafts.size)
        val tiles = ArrayList<SurfaceAlbumTileNode>(albums.size)

        val maxTracks = drafts.maxOf { it.trackCount }.coerceAtLeast(1)
        val maxLnTracks = ln(1.0 + maxTracks).toFloat().coerceAtLeast(1f)

        var cursorX = CLUSTER_GAP
        var cursorY = CLUSTER_GAP
        var shelfHeight = 0f
        var maxWorldX = targetRowWidth
        var minWorldX = Float.MAX_VALUE
        var minWorldY = Float.MAX_VALUE
        var maxWorldY = Float.MIN_VALUE

        for ((clusterIdx, draft) in drafts.withIndex()) {
            if (cursorX > CLUSTER_GAP && cursorX + draft.width + CLUSTER_GAP > targetRowWidth) {
                cursorX = CLUSTER_GAP
                cursorY += shelfHeight + CLUSTER_GAP
                shelfHeight = 0f
            }

            val left = cursorX
            val top = cursorY
            val right = left + draft.width
            val bottom = top + draft.height

            val firstTileIdx = tiles.size
            for ((aIdx, album) in draft.albums.withIndex()) {
                val col = aIdx % draft.cols
                val row = aIdx / draft.cols
                val tLeft = left + CLUSTER_PADDING + col * (TILE_SIZE + TILE_GAP)
                val tTop = top + HEADER_HEIGHT + CLUSTER_PADDING + row * (TILE_SIZE + TILE_GAP)
                tiles += SurfaceAlbumTileNode(
                    index = tiles.size,
                    clusterIndex = clusterIdx,
                    album = album,
                    left = tLeft,
                    top = tTop,
                    right = tLeft + TILE_SIZE,
                    bottom = tTop + TILE_SIZE,
                    colorSeed = stableHash(album.albumKey)
                )
            }

            val normScore = (ln(1.0 + draft.trackCount).toFloat() / maxLnTracks).coerceIn(0f, 1f)
            val fontSizeSp = 14f + 16f * normScore
            val fontWeight = when {
                normScore >= 0.80f -> 800
                normScore >= 0.55f -> 700
                normScore >= 0.30f -> 600
                else -> 400
            }

            clusters += SurfaceClusterNode(
                index = clusterIdx,
                label = draft.label,
                trackCount = draft.trackCount,
                albumCount = draft.albums.size,
                tagFontSizeSp = fontSizeSp,
                tagFontWeight = fontWeight,
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                headerBaselineY = top + HEADER_HEIGHT - 8f,
                firstTileIndex = firstTileIdx,
                tileCount = draft.albums.size,
                accentSeed = stableHash(draft.label)
            )

            minWorldX = minOf(minWorldX, left)
            minWorldY = minOf(minWorldY, top)
            maxWorldX = maxOf(maxWorldX, right)
            maxWorldY = maxOf(maxWorldY, bottom)

            cursorX += draft.width + CLUSTER_GAP
            shelfHeight = maxOf(shelfHeight, draft.height)
        }

        val worldBounds = SurfaceWorldBounds(
            minX = (minWorldX - CLUSTER_GAP).coerceAtLeast(0f),
            minY = (minWorldY - CLUSTER_GAP).coerceAtLeast(0f),
            maxX = maxWorldX + CLUSTER_GAP,
            maxY = maxWorldY + CLUSTER_GAP
        )

        val gridMinX = worldBounds.minX
        val gridMinY = worldBounds.minY
        val gridCols = ceil(worldBounds.width / CELL_SIZE).toInt().coerceAtLeast(1)
        val gridRows = ceil(worldBounds.height / CELL_SIZE).toInt().coerceAtLeast(1)
        val tempBuckets = Array(gridCols * gridRows) { ArrayList<Int>() }

        for (cluster in clusters) {
            val c0 = floor((cluster.left - gridMinX) / CELL_SIZE).toInt().coerceIn(0, gridCols - 1)
            val c1 = floor((cluster.right - gridMinX) / CELL_SIZE).toInt().coerceIn(0, gridCols - 1)
            val r0 = floor((cluster.top - gridMinY) / CELL_SIZE).toInt().coerceIn(0, gridRows - 1)
            val r1 = floor((cluster.bottom - gridMinY) / CELL_SIZE).toInt().coerceIn(0, gridRows - 1)
            for (r in r0..r1) {
                val rowOffset = r * gridCols
                for (c in c0..c1) {
                    tempBuckets[rowOffset + c].add(cluster.index)
                }
            }
        }

        val packedBuckets = Array(tempBuckets.size) { idx ->
            val list = tempBuckets[idx]
            IntArray(list.size) { j -> list[j] }
        }

        return SurfaceSpatialLayout(
            groupingMode = groupingMode,
            clusters = clusters,
            tiles = tiles,
            worldBounds = worldBounds,
            cellSize = CELL_SIZE,
            gridMinX = gridMinX,
            gridMinY = gridMinY,
            gridCols = gridCols,
            gridRows = gridRows,
            cellClusterBuckets = packedBuckets
        )
    }

    /**
     * Zero-allocation viewport frustum culling writing visible cluster indices (and visible album
     * tile indices whenever `morphProgress > 0.01f`) directly into [outBuffer].
     */
    fun cullFrustumInto(
        layout: SurfaceSpatialLayout,
        cameraX: Float,
        cameraY: Float,
        zoom: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        marginPx: Float = 96f,
        outBuffer: VisibleSurfaceFrameBuffer
    ) {
        outBuffer.ensureCapacity(layout.clusters.size, layout.tiles.size)
        outBuffer.beginFrame()
        if (layout.clusters.isEmpty() || viewportWidth <= 0f || viewportHeight <= 0f) return

        val safeZoom = SurfaceCameraMath.clampZoom(zoom)
        val halfWorldW = (viewportWidth * 0.5f + marginPx) / safeZoom
        val halfWorldH = (viewportHeight * 0.5f + marginPx) / safeZoom
        val viewLeft = cameraX - halfWorldW
        val viewRight = cameraX + halfWorldW
        val viewTop = cameraY - halfWorldH
        val viewBottom = cameraY + halfWorldH

        val c0 = floor((viewLeft - layout.gridMinX) / layout.cellSize).toInt().coerceIn(0, layout.gridCols - 1)
        val c1 = floor((viewRight - layout.gridMinX) / layout.cellSize).toInt().coerceIn(0, layout.gridCols - 1)
        val r0 = floor((viewTop - layout.gridMinY) / layout.cellSize).toInt().coerceIn(0, layout.gridRows - 1)
        val r1 = floor((viewBottom - layout.gridMinY) / layout.cellSize).toInt().coerceIn(0, layout.gridRows - 1)

        val includeTiles = SurfaceCameraMath.computeMorphProgress(safeZoom) > 0.01f

        for (r in r0..r1) {
            val rowOffset = r * layout.gridCols
            for (c in c0..c1) {
                val bucket = layout.cellClusterBuckets[rowOffset + c]
                for (i in bucket.indices) {
                    val clusterIdx = bucket[i]
                    if (!outBuffer.addClusterIfUnseen(clusterIdx)) continue
                    val cluster = layout.clusters[clusterIdx]
                    if (cluster.right < viewLeft || cluster.left > viewRight ||
                        cluster.bottom < viewTop || cluster.top > viewBottom
                    ) {
                        outBuffer.visibleClusterCount--
                        continue
                    }
                    if (includeTiles) {
                        val start = cluster.firstTileIndex
                        val end = start + cluster.tileCount
                        for (tIdx in start until end) {
                            val tile = layout.tiles[tIdx]
                            if (tile.right >= viewLeft && tile.left <= viewRight &&
                                tile.bottom >= viewTop && tile.top <= viewBottom
                            ) {
                                outBuffer.addTile(tIdx)
                            }
                        }
                    }
                }
            }
        }
    }

    fun hitTestTile(layout: SurfaceSpatialLayout, worldX: Float, worldY: Float): SurfaceAlbumTileNode? {
        if (layout.clusters.isEmpty()) return null
        val c = floor((worldX - layout.gridMinX) / layout.cellSize).toInt()
        val r = floor((worldY - layout.gridMinY) / layout.cellSize).toInt()
        if (c !in 0 until layout.gridCols || r !in 0 until layout.gridRows) return null
        val bucket = layout.cellClusterBuckets[r * layout.gridCols + c]
        for (i in bucket.indices) {
            val cluster = layout.clusters[bucket[i]]
            if (worldX < cluster.left || worldX > cluster.right ||
                worldY < cluster.top || worldY > cluster.bottom
            ) continue
            val end = cluster.firstTileIndex + cluster.tileCount
            for (tIdx in cluster.firstTileIndex until end) {
                val tile = layout.tiles[tIdx]
                if (worldX in tile.left..tile.right && worldY in tile.top..tile.bottom) {
                    return tile
                }
            }
        }
        return null
    }

    fun hitTestCluster(layout: SurfaceSpatialLayout, worldX: Float, worldY: Float): SurfaceClusterNode? {
        if (layout.clusters.isEmpty()) return null
        val c = floor((worldX - layout.gridMinX) / layout.cellSize).toInt()
        val r = floor((worldY - layout.gridMinY) / layout.cellSize).toInt()
        if (c !in 0 until layout.gridCols || r !in 0 until layout.gridRows) return null
        val bucket = layout.cellClusterBuckets[r * layout.gridCols + c]
        for (i in bucket.indices) {
            val cluster = layout.clusters[bucket[i]]
            if (worldX in cluster.left..cluster.right && worldY in cluster.top..cluster.bottom) {
                return cluster
            }
        }
        return null
    }

    fun findNearestTileToCenter(
        layout: SurfaceSpatialLayout,
        worldX: Float,
        worldY: Float
    ): SurfaceAlbumTileNode? {
        hitTestTile(layout, worldX, worldY)?.let { return it }
        val cluster = hitTestCluster(layout, worldX, worldY) ?: return null
        var best: SurfaceAlbumTileNode? = null
        var bestDistSq = Float.MAX_VALUE
        val end = cluster.firstTileIndex + cluster.tileCount
        for (tIdx in cluster.firstTileIndex until end) {
            val tile = layout.tiles[tIdx]
            val dx = tile.centerX - worldX
            val dy = tile.centerY - worldY
            val dSq = dx * dx + dy * dy
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                best = tile
            }
        }
        return best
    }

    /** Deterministic FNV-1a 32-bit hash avoiding JVM String.hashCode drift across runtimes. */
    fun stableHash(input: String): Int {
        var hash = -0x7ee3623b // 0x811c9dc5
        for (i in input.indices) {
            hash = hash xor input[i].code
            hash *= 0x01000193
        }
        return hash
    }
}
