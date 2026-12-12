package com.danielsapps.suite1337.ui.music.surface

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.music.library.MusicAlbumSummary
import com.danielsapps.suite1337.core.music.surface.SurfaceCameraMath
import com.danielsapps.suite1337.core.music.surface.SurfaceGroupingMode
import com.danielsapps.suite1337.core.music.surface.SurfaceSpatialLayout
import com.danielsapps.suite1337.core.music.surface.SurfaceSpatialLayoutEngine
import com.danielsapps.suite1337.core.music.surface.SurfaceZoomStage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicSurfaceCanvas(
    layout: SurfaceSpatialLayout,
    groupingMode: SurfaceGroupingMode,
    lodCache: SurfaceBitmapLodCache,
    isPopCardOpen: Boolean,
    onGroupingModeChange: (SurfaceGroupingMode) -> Unit,
    onOpenAlbumCard: (MusicAlbumSummary) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val surfaceBg = MaterialTheme.colorScheme.surface
    val surfaceContainerHigh = MaterialTheme.colorScheme.surfaceContainerHigh
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val primary = MaterialTheme.colorScheme.primary
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val onPrimaryContainer = MaterialTheme.colorScheme.onPrimaryContainer
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant

    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var cameraX by remember { mutableFloatStateOf(layout.worldBounds.centerX) }
    var cameraY by remember { mutableFloatStateOf(layout.worldBounds.centerY) }
    var zoom by remember { mutableFloatStateOf(SurfaceCameraMath.DEFAULT_INITIAL_ZOOM) }
    var isGesturing by remember { mutableStateOf(false) }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    var lastTapX by remember { mutableFloatStateOf(0f) }
    var lastTapY by remember { mutableFloatStateOf(0f) }
    var initializedBoundsKey by remember { mutableStateOf<SurfaceGroupingMode?>(null) }
    var lastAutoOpenedAlbumKey by remember { mutableStateOf<String?>(null) }

    val animX = remember { Animatable(cameraX) }
    val animY = remember { Animatable(cameraY) }
    val animZoom = remember { Animatable(zoom) }

    // Pre-allocated frame buffer & Paint objects: ZERO per-frame allocations inside Canvas draw lambda.
    val frameBuffer = remember(layout) { layout.createFrameBuffer() }
    val drawRect = remember { RectF() }
    val tileBgPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    val tileBorderPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
    }
    val bitmapPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val pillPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    val tagPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }
    }
    val headerPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.LEFT
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val captionPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.LEFT
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
    }
    val monogramPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val favPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    val typefacesByWeight = remember {
        mapOf(
            400 to Typeface.create(Typeface.DEFAULT, 400, false),
            600 to Typeface.create(Typeface.DEFAULT, 600, false),
            700 to Typeface.create(Typeface.DEFAULT, 700, false),
            800 to Typeface.create(Typeface.DEFAULT, 800, false)
        )
    }

    val paletteArgb = remember {
        intArrayOf(
            0xFF3949AB.toInt(),
            0xFF00897B.toInt(),
            0xFFD81B60.toInt(),
            0xFF5E35B1.toInt(),
            0xFF1E88E5.toInt(),
            0xFF43A047.toInt(),
            0xFFFB8C00.toInt(),
            0xFF6D4C41.toInt()
        )
    }

    fun resetCameraToOverview() {
        val fitZoom = SurfaceCameraMath.computeFitZoom(
            layout.worldBounds,
            viewportSize.width.toFloat(),
            viewportSize.height.toFloat()
        )
        val targetZoom = maxOf(SurfaceCameraMath.MIN_ZOOM, minOf(SurfaceCameraMath.DEFAULT_INITIAL_ZOOM, fitZoom.coerceAtLeast(SurfaceCameraMath.MIN_ZOOM)))
        lastAutoOpenedAlbumKey = null
        scope.launch {
            animX.snapTo(cameraX)
            animY.snapTo(cameraY)
            animZoom.snapTo(zoom)
            launch { animX.animateTo(layout.worldBounds.centerX, tween(280)) { cameraX = value } }
            launch { animY.animateTo(layout.worldBounds.centerY, tween(280)) { cameraY = value } }
            launch { animZoom.animateTo(targetZoom, tween(280)) { zoom = value } }
        }
    }

    LaunchedEffect(layout.groupingMode, viewportSize, layout.clusters.size) {
        if (viewportSize.width > 0 && viewportSize.height > 0 && !layout.isEmpty &&
            initializedBoundsKey != layout.groupingMode
        ) {
            initializedBoundsKey = layout.groupingMode
            cameraX = layout.worldBounds.centerX
            cameraY = layout.worldBounds.centerY
            zoom = maxOf(
                SurfaceCameraMath.MIN_ZOOM,
                minOf(
                    SurfaceCameraMath.DEFAULT_INITIAL_ZOOM,
                    SurfaceCameraMath.computeFitZoom(
                        layout.worldBounds,
                        viewportSize.width.toFloat(),
                        viewportSize.height.toFloat()
                    ).coerceAtLeast(SurfaceCameraMath.MIN_ZOOM)
                )
            )
        }
    }

    // Two-tier LOD loading: LOW_64 immediately during movement, upgrade to HIGH_256 180ms after settled.
    val reqBuffer = remember(layout) { layout.createFrameBuffer() }
    LaunchedEffect(cameraX, cameraY, zoom, isGesturing, viewportSize, layout) {
        if (layout.isEmpty || viewportSize.width <= 0 || viewportSize.height <= 0) return@LaunchedEffect
        val morph = SurfaceCameraMath.computeMorphProgress(zoom)
        if (morph <= 0.02f) return@LaunchedEffect

        SurfaceSpatialLayoutEngine.cullFrustumInto(
            layout = layout,
            cameraX = cameraX,
            cameraY = cameraY,
            zoom = zoom,
            viewportWidth = viewportSize.width.toFloat(),
            viewportHeight = viewportSize.height.toFloat(),
            marginPx = 120f,
            outBuffer = reqBuffer
        )
        val visibleAlbums = ArrayList<MusicAlbumSummary>(reqBuffer.visibleTileCount)
        val visibleKeys = HashSet<String>(reqBuffer.visibleTileCount * 2)
        for (i in 0 until reqBuffer.visibleTileCount) {
            val album = layout.tiles[reqBuffer.visibleTileIndices[i]].album
            visibleAlbums += album
            visibleKeys += album.albumKey
        }
        lodCache.requestVisibleTiles(visibleAlbums, SurfaceLodTier.LOW_64)

        if (!isGesturing && zoom >= 0.80f) {
            delay(180L)
            lodCache.requestVisibleTiles(visibleAlbums, SurfaceLodTier.HIGH_256)
            lodCache.evictOffScreen(visibleKeys)
        }
    }

    // Reset Stage 3 auto-open guard when user zooms back out below threshold or closes the card.
    LaunchedEffect(zoom, isPopCardOpen) {
        if (zoom <= SurfaceCameraMath.STAGE_2_MAX_ZOOM - 0.10f) {
            lastAutoOpenedAlbumKey = null
        }
    }

    val stage = SurfaceCameraMath.resolveStage(zoom)
    val lodGeneration = lodCache.generation
    val densityScale = density.density
    val fontScale = density.fontScale

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(layout, isPopCardOpen) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(requireUnconsumed = false)
                        isGesturing = true
                        var movedDistance = 0f
                        var hadMultiTouch = false
                        var lastCentroidX = firstDown.position.x
                        var lastCentroidY = firstDown.position.y
                        val velocityTracker = VelocityTracker()
                        velocityTracker.addPosition(firstDown.uptimeMillis, firstDown.position)

                        scope.launch {
                            animX.stop()
                            animY.stop()
                            animZoom.stop()
                        }

                        var upPosition = firstDown.position
                        var upTimeMs = firstDown.uptimeMillis

                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                hadMultiTouch = true
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                if (centroid != Offset.Unspecified) {
                                    lastCentroidX = centroid.x
                                    lastCentroidY = centroid.y
                                    val next = SurfaceCameraMath.applyAnchoredZoomAndPan(
                                        cameraX = cameraX,
                                        cameraY = cameraY,
                                        currentZoom = zoom,
                                        zoomChange = zoomChange,
                                        panScreenX = panChange.x,
                                        panScreenY = panChange.y,
                                        centroidScreenX = centroid.x,
                                        centroidScreenY = centroid.y,
                                        viewportWidth = size.width.toFloat(),
                                        viewportHeight = size.height.toFloat(),
                                        worldBounds = layout.worldBounds
                                    )
                                    cameraX = next.cameraX
                                    cameraY = next.cameraY
                                    zoom = next.zoom
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (pressed.size == 1 && !hadMultiTouch) {
                                val change = pressed.first()
                                val pan = event.calculatePan()
                                movedDistance += hypot(pan.x, pan.y)
                                upPosition = change.position
                                upTimeMs = change.uptimeMillis
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                if (pan.x != 0f || pan.y != 0f) {
                                    val next = SurfaceCameraMath.clampCamera(
                                        cameraX = cameraX - pan.x / zoom,
                                        cameraY = cameraY - pan.y / zoom,
                                        zoom = zoom,
                                        viewportWidth = size.width.toFloat(),
                                        viewportHeight = size.height.toFloat(),
                                        worldBounds = layout.worldBounds
                                    )
                                    cameraX = next.cameraX
                                    cameraY = next.cameraY
                                    zoom = next.zoom
                                    change.consume()
                                }
                            }
                        } while (event.changes.any { it.pressed })

                        val isTap = !hadMultiTouch && movedDistance < 14f * densityScale
                        var launchedFling = false
                        if (isTap) {
                            val now = System.currentTimeMillis()
                            val isDoubleTap = (now - lastTapMs) < 300L &&
                                hypot(upPosition.x - lastTapX, upPosition.y - lastTapY) < 48f * densityScale
                            if (isDoubleTap) {
                                lastTapMs = 0L
                                val worldX = SurfaceCameraMath.screenToWorldX(upPosition.x, cameraX, zoom, size.width.toFloat())
                                val worldY = SurfaceCameraMath.screenToWorldY(upPosition.y, cameraY, zoom, size.height.toFloat())
                                val targetZoom = when {
                                    zoom < 0.90f -> 1.25f
                                    zoom < 1.60f -> 1.90f
                                    else -> SurfaceCameraMath.DEFAULT_INITIAL_ZOOM
                                }
                                val clampedTarget = SurfaceCameraMath.clampCamera(
                                    cameraX = worldX,
                                    cameraY = worldY,
                                    zoom = targetZoom,
                                    viewportWidth = size.width.toFloat(),
                                    viewportHeight = size.height.toFloat(),
                                    worldBounds = layout.worldBounds
                                )
                                scope.launch {
                                    animX.snapTo(cameraX)
                                    animY.snapTo(cameraY)
                                    animZoom.snapTo(zoom)
                                    launch { animX.animateTo(clampedTarget.cameraX, tween(260)) { cameraX = value } }
                                    launch { animY.animateTo(clampedTarget.cameraY, tween(260)) { cameraY = value } }
                                    launch { animZoom.animateTo(clampedTarget.zoom, tween(260)) { zoom = value } }
                                }
                            } else {
                                lastTapMs = now
                                lastTapX = upPosition.x
                                lastTapY = upPosition.y
                                val worldX = SurfaceCameraMath.screenToWorldX(upPosition.x, cameraX, zoom, size.width.toFloat())
                                val worldY = SurfaceCameraMath.screenToWorldY(upPosition.y, cameraY, zoom, size.height.toFloat())
                                val tappedTile = SurfaceSpatialLayoutEngine.hitTestTile(layout, worldX, worldY)
                                if (SurfaceCameraMath.computeMorphProgress(zoom) >= 0.40f && tappedTile != null) {
                                    onOpenAlbumCard(tappedTile.album)
                                } else {
                                    val tappedCluster = SurfaceSpatialLayoutEngine.hitTestCluster(layout, worldX, worldY)
                                    if (tappedCluster != null) {
                                        val clampedTarget = SurfaceCameraMath.clampCamera(
                                            cameraX = tappedCluster.centerX,
                                            cameraY = tappedCluster.centerY,
                                            zoom = 1.20f,
                                            viewportWidth = size.width.toFloat(),
                                            viewportHeight = size.height.toFloat(),
                                            worldBounds = layout.worldBounds
                                        )
                                        scope.launch {
                                            animX.snapTo(cameraX)
                                            animY.snapTo(cameraY)
                                            animZoom.snapTo(zoom)
                                            launch { animX.animateTo(clampedTarget.cameraX, tween(260)) { cameraX = value } }
                                            launch { animY.animateTo(clampedTarget.cameraY, tween(260)) { cameraY = value } }
                                            launch { animZoom.animateTo(clampedTarget.zoom, tween(260)) { zoom = value } }
                                        }
                                    }
                                }
                            }
                        } else if (!hadMultiTouch) {
                            // 2D fling decay
                            val velocity = velocityTracker.calculateVelocity()
                            val speed = hypot(velocity.x, velocity.y)
                            if (speed > 180f) {
                                launchedFling = true
                                val decay = exponentialDecay<Float>(frictionMultiplier = 1.9f)
                                val startCamX = cameraX
                                val startCamY = cameraY
                                scope.launch {
                                    try {
                                        animX.snapTo(startCamX)
                                        animY.snapTo(startCamY)
                                        val jx = launch flingX@ {
                                            animX.animateDecay(-velocity.x / zoom, decay) {
                                                val clampedX = SurfaceCameraMath.clampCamera(
                                                    value, cameraY, zoom,
                                                    size.width.toFloat(), size.height.toFloat(),
                                                    layout.worldBounds
                                                ).cameraX
                                                cameraX = clampedX
                                                if (abs(clampedX - value) > 0.5f) {
                                                    this@flingX.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                                                }
                                            }
                                        }
                                        val jy = launch flingY@ {
                                            animY.animateDecay(-velocity.y / zoom, decay) {
                                                val clampedY = SurfaceCameraMath.clampCamera(
                                                    cameraX, value, zoom,
                                                    size.width.toFloat(), size.height.toFloat(),
                                                    layout.worldBounds
                                                ).cameraY
                                                cameraY = clampedY
                                                if (abs(clampedY - value) > 0.5f) {
                                                    this@flingY.coroutineContext[kotlinx.coroutines.Job]?.cancel()
                                                }
                                            }
                                        }
                                        jx.join()
                                        jy.join()
                                    } finally {
                                        isGesturing = false
                                    }
                                }
                            }
                        } else if (zoom > SurfaceCameraMath.STAGE_2_MAX_ZOOM && !isPopCardOpen) {
                            // Stage 3 triggered by pinching past 1.80x over an album tile.
                            val focalX = SurfaceCameraMath.screenToWorldX(lastCentroidX, cameraX, zoom, size.width.toFloat())
                            val focalY = SurfaceCameraMath.screenToWorldY(lastCentroidY, cameraY, zoom, size.height.toFloat())
                            val targetTile = SurfaceSpatialLayoutEngine.findNearestTileToCenter(layout, focalX, focalY)
                            if (targetTile != null && targetTile.album.albumKey != lastAutoOpenedAlbumKey) {
                                lastAutoOpenedAlbumKey = targetTile.album.albumKey
                                onOpenAlbumCard(targetTile.album)
                            }
                        }

                        if (!launchedFling) {
                            isGesturing = false
                        }
                        if (upTimeMs < 0L) {
                            isGesturing = false
                        }
                    }
                }
        ) {
            // Observe LOD generation so newly decoded thumbnails invalidate the Canvas.
            if (lodGeneration < 0) return@Canvas

            val vw = size.width
            val vh = size.height
            drawRect(color = surfaceBg)

            SurfaceSpatialLayoutEngine.cullFrustumInto(
                layout = layout,
                cameraX = cameraX,
                cameraY = cameraY,
                zoom = zoom,
                viewportWidth = vw,
                viewportHeight = vh,
                marginPx = 96f,
                outBuffer = frameBuffer
            )

            val morph = SurfaceCameraMath.computeMorphProgress(zoom)
            val tagAlpha = ((1f - morph) * 255f).toInt().coerceIn(0, 255)
            val wallAlpha = (morph * 255f).toInt().coerceIn(0, 255)
            val preferHighLod = !isGesturing && zoom >= 0.90f
            val nc = drawContext.canvas.nativeCanvas

            // ---- Stage 2 Layer: Spatial Album Wall + Anchored Headers ----
            if (wallAlpha > 2) {
                tileBgPaint.color = surfaceContainerHigh.toArgb()
                tileBgPaint.alpha = (wallAlpha * 0.45f).toInt()
                tileBorderPaint.color = outlineVariant.toArgb()
                tileBorderPaint.alpha = (wallAlpha * 0.55f).toInt()
                val clusterCorner = 12f * zoom

                for (i in 0 until frameBuffer.visibleClusterCount) {
                    val cluster = layout.clusters[frameBuffer.visibleClusterIndices[i]]
                    val sl = SurfaceCameraMath.worldToScreenX(cluster.left, cameraX, zoom, vw)
                    val st = SurfaceCameraMath.worldToScreenY(cluster.top, cameraY, zoom, vh)
                    val sr = SurfaceCameraMath.worldToScreenX(cluster.right, cameraX, zoom, vw)
                    val sb = SurfaceCameraMath.worldToScreenY(cluster.bottom, cameraY, zoom, vh)
                    drawRect.set(sl, st, sr, sb)
                    nc.drawRoundRect(drawRect, clusterCorner, clusterCorner, tileBgPaint)
                    nc.drawRoundRect(drawRect, clusterCorner, clusterCorner, tileBorderPaint)

                    // Anchored artist / genre header
                    headerPaint.color = onSurface.toArgb()
                    headerPaint.alpha = wallAlpha
                    headerPaint.textSize = (18f * zoom).coerceIn(11f * densityScale, 28f * densityScale)
                    val hY = SurfaceCameraMath.worldToScreenY(cluster.headerBaselineY, cameraY, zoom, vh)
                    nc.drawText(
                        ellipsizeSimple(cluster.label, headerPaint, (sr - sl - 16f * zoom).coerceAtLeast(32f)),
                        sl + 12f * zoom,
                        hY,
                        headerPaint
                    )
                }

                bitmapPaint.alpha = wallAlpha
                val tileCorner = (10f * zoom).coerceAtLeast(4f)
                captionPaint.color = onSurface.toArgb()
                captionPaint.alpha = ((morph * ((zoom - 0.95f) / 0.25f).coerceIn(0f, 1f)) * 255f).toInt()
                captionPaint.textSize = (12f * zoom).coerceIn(10f * densityScale, 18f * densityScale)
                favPaint.color = primary.toArgb()
                favPaint.alpha = wallAlpha

                for (i in 0 until frameBuffer.visibleTileCount) {
                    val tile = layout.tiles[frameBuffer.visibleTileIndices[i]]
                    val sl = SurfaceCameraMath.worldToScreenX(tile.left, cameraX, zoom, vw)
                    val st = SurfaceCameraMath.worldToScreenY(tile.top, cameraY, zoom, vh)
                    val sr = SurfaceCameraMath.worldToScreenX(tile.right, cameraX, zoom, vw)
                    val sb = SurfaceCameraMath.worldToScreenY(tile.bottom, cameraY, zoom, vh)
                    drawRect.set(sl, st, sr, sb)

                    val bmp = lodCache.getBestBitmap(tile.album.albumKey, preferHigh = preferHighLod)
                    if (bmp != null) {
                        nc.drawBitmap(bmp, null, drawRect, bitmapPaint)
                    } else {
                        val colorIdx = abs(tile.colorSeed) % paletteArgb.size
                        tileBgPaint.color = paletteArgb[colorIdx]
                        tileBgPaint.alpha = wallAlpha
                        nc.drawRoundRect(drawRect, tileCorner, tileCorner, tileBgPaint)
                        val tw = sr - sl
                        if (tw >= 28f) {
                            monogramPaint.color = 0xFFFFFFFF.toInt()
                            monogramPaint.alpha = wallAlpha
                            monogramPaint.textSize = (tw * 0.36f).coerceIn(12f, 64f)
                            val initial = tile.album.album.firstOrNull()?.uppercaseChar()?.toString() ?: "♪"
                            val baseLine = (st + sb) * 0.5f - (monogramPaint.descent() + monogramPaint.ascent()) * 0.5f
                            nc.drawText(initial, (sl + sr) * 0.5f, baseLine, monogramPaint)
                        }
                    }

                    tileBorderPaint.color = outlineVariant.toArgb()
                    tileBorderPaint.alpha = (wallAlpha * 0.5f).toInt()
                    nc.drawRoundRect(drawRect, tileCorner, tileCorner, tileBorderPaint)

                    if (tile.album.hasFavorites && (sr - sl) >= 24f) {
                        val rad = ((sr - sl) * 0.06f).coerceIn(3f, 8f)
                        nc.drawCircle(sr - rad * 2f, st + rad * 2f, rad, favPaint)
                    }

                    if (captionPaint.alpha > 12 && (sr - sl) >= 48f) {
                        val stripTop = sb - captionPaint.textSize - 10f
                        pillPaint.color = 0xAA000000.toInt()
                        pillPaint.alpha = (captionPaint.alpha * 0.65f).toInt()
                        drawRect.set(sl, stripTop, sr, sb)
                        nc.drawRect(drawRect, pillPaint)
                        captionPaint.color = 0xFFFFFFFF.toInt()
                        nc.drawText(
                            ellipsizeSimple(tile.album.album, captionPaint, (sr - sl - 10f).coerceAtLeast(24f)),
                            sl + 5f,
                            sb - 6f,
                            captionPaint
                        )
                    }
                }
            }

            // ---- Stage 1 Layer: Deterministic 2D Artist / Genre Tag Cloud ----
            if (tagAlpha > 4) {
                for (i in 0 until frameBuffer.visibleClusterCount) {
                    val cluster = layout.clusters[frameBuffer.visibleClusterIndices[i]]
                    val cx = SurfaceCameraMath.worldToScreenX(cluster.centerX, cameraX, zoom, vw)
                    val cy = SurfaceCameraMath.worldToScreenY(cluster.centerY, cameraY, zoom, vh)
                    val scaledTextPx = (cluster.tagFontSizeSp * densityScale * fontScale * (0.65f + zoom * 0.55f))
                        .coerceIn(12f * densityScale, 34f * densityScale)
                    tagPaint.textSize = scaledTextPx
                    tagPaint.typeface = typefacesByWeight[cluster.tagFontWeight] ?: Typeface.DEFAULT_BOLD
                    val labelWidth = tagPaint.measureText(cluster.label)
                    val padH = scaledTextPx * 0.58f
                    val padV = scaledTextPx * 0.36f
                    val maxPillW = (vw * 0.85f).coerceAtLeast(80f)
                    val halfPillW = (minOf(labelWidth, maxPillW) * 0.5f + padH)
                    val halfPillH = scaledTextPx * 0.52f + padV

                    val colorIdx = abs(cluster.accentSeed) % paletteArgb.size
                    val isHeavy = cluster.tagFontWeight >= 700
                    pillPaint.color = if (isHeavy) paletteArgb[colorIdx] else surfaceContainerHigh.toArgb()
                    pillPaint.alpha = (tagAlpha * if (isHeavy) 0.90f else 0.92f).toInt()
                    drawRect.set(cx - halfPillW, cy - halfPillH, cx + halfPillW, cy + halfPillH)
                    nc.drawRoundRect(drawRect, halfPillH, halfPillH, pillPaint)

                    tileBorderPaint.color = if (isHeavy) paletteArgb[colorIdx] else onSurfaceVariant.toArgb()
                    tileBorderPaint.alpha = (tagAlpha * 0.38f).toInt()
                    nc.drawRoundRect(drawRect, halfPillH, halfPillH, tileBorderPaint)

                    tagPaint.color = if (isHeavy) 0xFFFFFFFF.toInt() else onSurface.toArgb()
                    tagPaint.alpha = tagAlpha
                    val textBaseline = cy - (tagPaint.descent() + tagPaint.ascent()) * 0.5f
                    nc.drawText(
                        ellipsizeSimple(cluster.label, tagPaint, maxPillW),
                        cx,
                        textBaseline,
                        tagPaint
                    )
                }
            }
        }

        // Top HUD: Artists / Genres toggle, Zoom stage badge & Reset View
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 4.dp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            FlowRow(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = groupingMode == SurfaceGroupingMode.ARTISTS,
                    onClick = { onGroupingModeChange(SurfaceGroupingMode.ARTISTS) },
                    label = { Text(stringResource(R.string.music_cloud_artists)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = groupingMode == SurfaceGroupingMode.GENRES,
                    onClick = { onGroupingModeChange(SurfaceGroupingMode.GENRES) },
                    label = { Text(stringResource(R.string.music_cloud_genres)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                Surface(
                    color = primaryContainer,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    val stageLabel = stringResource(
                        when (stage) {
                            SurfaceZoomStage.STAGE_1_TAG_CLOUD -> R.string.music_stage_cloud
                            SurfaceZoomStage.STAGE_2_ALBUM_WALL -> R.string.music_stage_wall
                            SurfaceZoomStage.STAGE_3_POP_CARD -> R.string.music_stage_card
                        }
                    )
                    Text(
                        text = "$stageLabel • ${stringResource(R.string.music_zoom_badge, zoom)}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
                IconButton(onClick = ::resetCameraToOverview) {
                    Icon(
                        imageVector = Icons.Rounded.CenterFocusWeak,
                        contentDescription = stringResource(R.string.music_reset_camera)
                    )
                }
            }
        }

        // Subtle gesture hint on Stage 1 overview
        if (stage == SurfaceZoomStage.STAGE_1_TAG_CLOUD && !isPopCardOpen) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Text(
                    text = stringResource(R.string.music_surface_gesture_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

private fun ellipsizeSimple(text: String, paint: Paint, maxWidth: Float): String {
    if (text.isEmpty() || maxWidth <= 0f) return ""
    if (paint.measureText(text) <= maxWidth) return text
    val ellipsisWidth = paint.measureText("…")
    val avail = (maxWidth - ellipsisWidth).coerceAtLeast(0f)
    var end = text.length
    while (end > 1 && paint.measureText(text, 0, end) > avail) {
        end--
    }
    return text.substring(0, end) + "…"
}
