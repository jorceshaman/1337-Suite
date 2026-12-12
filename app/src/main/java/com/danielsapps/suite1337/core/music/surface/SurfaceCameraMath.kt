package com.danielsapps.suite1337.core.music.surface

import kotlin.math.max

enum class SurfaceZoomStage {
    STAGE_1_TAG_CLOUD,
    STAGE_2_ALBUM_WALL,
    STAGE_3_POP_CARD
}

data class SurfaceWorldBounds(
    val minX: Float = 0f,
    val minY: Float = 0f,
    val maxX: Float = 1_000f,
    val maxY: Float = 1_000f
) {
    val width: Float get() = (maxX - minX).coerceAtLeast(1f)
    val height: Float get() = (maxY - minY).coerceAtLeast(1f)
    val centerX: Float get() = (minX + maxX) * 0.5f
    val centerY: Float get() = (minY + maxY) * 0.5f
}

data class CameraTransformResult(
    val cameraX: Float,
    val cameraY: Float,
    val zoom: Float
)

/**
 * Pure-Kotlin 2D camera coordinate math supporting centroid-anchored pinch zoom, 2D panning,
 * soft world-bound clamping, and continuous smoothstep morphing across the 3 zoom stages:
 * - Stage 1 (`0.35x–0.85x`): Deterministic Artist / Genre Tag Cloud
 * - Stage 2 (`0.85x–1.80x`): Spatial Album Cover Wall with anchored headers
 * - Stage 3 (`> 1.80x`): Floating Album Pop-Card
 */
object SurfaceCameraMath {
    const val MIN_ZOOM = 0.35f
    const val STAGE_1_MAX_ZOOM = 0.85f
    const val STAGE_2_MAX_ZOOM = 1.80f
    const val MAX_ZOOM = 2.40f
    const val DEFAULT_INITIAL_ZOOM = 0.62f

    const val MORPH_START_ZOOM = 0.72f
    const val MORPH_END_ZOOM = 1.02f

    fun clampZoom(zoom: Float): Float = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun resolveStage(zoom: Float): SurfaceZoomStage = when {
        zoom <= STAGE_1_MAX_ZOOM -> SurfaceZoomStage.STAGE_1_TAG_CLOUD
        zoom <= STAGE_2_MAX_ZOOM -> SurfaceZoomStage.STAGE_2_ALBUM_WALL
        else -> SurfaceZoomStage.STAGE_3_POP_CARD
    }

    /**
     * Smoothstep crossfade factor `0f` (pure Tag Cloud) -> `1f` (pure Album Cover Wall).
     */
    fun computeMorphProgress(zoom: Float): Float {
        val t = ((zoom - MORPH_START_ZOOM) / (MORPH_END_ZOOM - MORPH_START_ZOOM)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun screenToWorldX(screenX: Float, cameraX: Float, zoom: Float, viewportWidth: Float): Float =
        cameraX + (screenX - viewportWidth * 0.5f) / max(zoom, 0.01f)

    fun screenToWorldY(screenY: Float, cameraY: Float, zoom: Float, viewportHeight: Float): Float =
        cameraY + (screenY - viewportHeight * 0.5f) / max(zoom, 0.01f)

    fun worldToScreenX(worldX: Float, cameraX: Float, zoom: Float, viewportWidth: Float): Float =
        (worldX - cameraX) * zoom + viewportWidth * 0.5f

    fun worldToScreenY(worldY: Float, cameraY: Float, zoom: Float, viewportHeight: Float): Float =
        (worldY - cameraY) * zoom + viewportHeight * 0.5f

    /**
     * Applies pinch-zoom anchored precisely at `(centroidScreenX, centroidScreenY)` plus screen pan
     * delta `(panScreenX, panScreenY)`, keeping the world point under the fingers invariant.
     */
    fun applyAnchoredZoomAndPan(
        cameraX: Float,
        cameraY: Float,
        currentZoom: Float,
        zoomChange: Float,
        panScreenX: Float,
        panScreenY: Float,
        centroidScreenX: Float,
        centroidScreenY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        worldBounds: SurfaceWorldBounds
    ): CameraTransformResult {
        val safeOldZoom = clampZoom(currentZoom)
        val safeNewZoom = clampZoom(safeOldZoom * (if (zoomChange.isFinite() && zoomChange > 0f) zoomChange else 1f))

        val halfW = viewportWidth * 0.5f
        val halfH = viewportHeight * 0.5f

        // World coordinates currently under the pinch centroid.
        val anchorWorldX = cameraX + (centroidScreenX - halfW) / safeOldZoom
        val anchorWorldY = cameraY + (centroidScreenY - halfH) / safeOldZoom

        // New camera center keeping anchorWorld pinned under centroidScreen + finger pan delta.
        val rawCameraX = anchorWorldX - (centroidScreenX + panScreenX - halfW) / safeNewZoom
        val rawCameraY = anchorWorldY - (centroidScreenY + panScreenY - halfH) / safeNewZoom

        return clampCamera(rawCameraX, rawCameraY, safeNewZoom, viewportWidth, viewportHeight, worldBounds)
    }

    fun clampCamera(
        cameraX: Float,
        cameraY: Float,
        zoom: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        worldBounds: SurfaceWorldBounds
    ): CameraTransformResult {
        val safeZoom = clampZoom(zoom)
        val padWorldX = (viewportWidth * 0.25f) / safeZoom
        val padWorldY = (viewportHeight * 0.25f) / safeZoom
        val minCamX = worldBounds.minX - padWorldX
        val maxCamX = worldBounds.maxX + padWorldX
        val minCamY = worldBounds.minY - padWorldY
        val maxCamY = worldBounds.maxY + padWorldY

        val clampedX = if (minCamX <= maxCamX) cameraX.coerceIn(minCamX, maxCamX) else worldBounds.centerX
        val clampedY = if (minCamY <= maxCamY) cameraY.coerceIn(minCamY, maxCamY) else worldBounds.centerY
        return CameraTransformResult(clampedX, clampedY, safeZoom)
    }

    fun computeFitZoom(
        worldBounds: SurfaceWorldBounds,
        viewportWidth: Float,
        viewportHeight: Float
    ): Float {
        if (viewportWidth <= 0f || viewportHeight <= 0f) return DEFAULT_INITIAL_ZOOM
        val zoomX = viewportWidth / (worldBounds.width * 1.08f)
        val zoomY = viewportHeight / (worldBounds.height * 1.08f)
        return clampZoom(minOf(zoomX, zoomY))
    }
}
