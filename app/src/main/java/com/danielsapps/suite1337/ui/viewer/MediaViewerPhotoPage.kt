package com.danielsapps.suite1337.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlinx.coroutines.launch
import kotlin.math.abs


@Composable
internal fun TrackOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
internal fun ViewerPhotoPage(
    item: GalleryMediaItem,
    tiffState: TiffPageState?,
    rotationDegrees: Int,
    mirrorHorizontal: Boolean,
    onSelectTiffPage: (Int) -> Unit,
    onTap: () -> Unit,
    onSwipeUpInfo: () -> Unit,
    onSwipeDownDismiss: () -> Unit,
    onDismissDragChanged: (Float) -> Unit = {},
    resetZoomEpoch: Int = 0,
    onScaleChanged: (Float) -> Unit = {},
    isExplorerSession: Boolean = false,
    cropRefreshEpoch: Int = 0,
    onTrackMemoryKey: (coil3.memory.MemoryCache.Key) -> Unit = {},
    pageIndex: Int = 0,
    ephemeralPhotoLoader: com.danielsapps.suite1337.core.explorer.viewer.EphemeralViewerPhotoLoader? = null,
    mountRegistry: com.danielsapps.suite1337.core.explorer.fs.MountRegistry? = null,
    onActivePhotoBitmapReady: ((bitmap: android.graphics.Bitmap?, sourceWidth: Int, sourceHeight: Int) -> Unit)? = null,
    onActivePhotoHasGainmapChanged: ((Boolean) -> Unit)? = null,
    onLongPressSubject: ((Offset, IntSize) -> Unit)? = null,
    onZoomChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val dismissDistancePx = with(density) { ViewerGestureEngine.SWIPE_DISMISS_DISTANCE_DP.dp.toPx() }
    val dismissVelocityPx = with(density) { ViewerGestureEngine.SWIPE_DISMISS_VELOCITY_DP_PER_SEC.dp.toPx() }
    val infoThresholdPx = with(density) { 100.dp.toPx() }

    val scaleAnim = remember(item.id) { Animatable(1f) }
    val offsetXAnim = remember(item.id) { Animatable(0f) }
    val offsetYAnim = remember(item.id) { Animatable(0f) }
    val dismissYAnim = remember(item.id) { Animatable(0f) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    val scale = scaleAnim.value
    val fittedSize = remember(viewportSize, item.width, item.height) {
        ViewerGestureEngine.computeFittedMediaSize(viewportSize, item.width, item.height, fillViewport = false)
    }

    LaunchedEffect(resetZoomEpoch) {
        if (resetZoomEpoch > 0) {
            val spec = tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing)
            launch { scaleAnim.animateTo(ViewerGestureEngine.DEFAULT_ZOOM, spec) }
            launch { offsetXAnim.animateTo(0f, spec) }
            launch { offsetYAnim.animateTo(0f, spec) }
        }
    }
    LaunchedEffect(scale) {
        onZoomChanged(scale > ViewerGestureEngine.ZOOMED_THRESHOLD)
        onScaleChanged(scale)
    }
    LaunchedEffect(dismissYAnim.value) {
        onDismissDragChanged(dismissYAnim.value.coerceAtLeast(0f))
    }

    var ephemeralPayload by remember(item.uri, item.dateModifiedSec, cropRefreshEpoch) {
        mutableStateOf<com.danielsapps.suite1337.core.explorer.viewer.EphemeralViewerPhotoLoader.EphemeralPhotoPayload?>(null)
    }
    // Every Explorer-session photo/RAW/GIF (local file:// and smb/sftp/webdav/cloud/s3/Cryptomator URIs)
    // decodes strictly into RAM via EphemeralViewerPhotoLoader; the network-free local Gallery
    // ImageLoader is never handed a remote URI.
    val useRamRandomAccess = remember(isExplorerSession, ephemeralPhotoLoader, mountRegistry, item.uri) {
        val uriStr = item.uri.toString()
        ephemeralPhotoLoader != null && (
            (isExplorerSession && com.danielsapps.suite1337.core.explorer.viewer.ExplorerSeekableMediaDataSource.isLocalFileUri(uriStr)) ||
                (mountRegistry != null &&
                    com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
                        .isExplorerCustomStreamUri(uriStr))
            )
    }
    var ephemeralFinished by remember(item.uri, item.dateModifiedSec, cropRefreshEpoch) { mutableStateOf(false) }
    LaunchedEffect(useRamRandomAccess, item.uri, item.dateModifiedSec, pageIndex, cropRefreshEpoch) {
        if (!useRamRandomAccess || ephemeralPhotoLoader == null) {
            ephemeralPayload = null
            return@LaunchedEffect
        }
        val uriStr = item.uri.toString()
        ephemeralPayload = runCatching {
            ephemeralPhotoLoader.loadFromRandomAccessRamOnly(pageIndex, item.displayName) {
                com.danielsapps.suite1337.core.explorer.viewer.ExplorerSeekableMediaDataSource
                    .openFromMountRegistry(mountRegistry, uriStr)
            }
        }.getOrNull()
        ephemeralFinished = true
    }
    DisposableEffect(item.uri) {
        onDispose { ephemeralPayload = null }
    }

    var coilBitmap by remember(item.uri, item.dateModifiedSec, cropRefreshEpoch) {
        mutableStateOf<android.graphics.Bitmap?>(null)
    }
    val request = remember(item.uri, item.dateModifiedSec, useRamRandomAccess, cropRefreshEpoch) {
        if (useRamRandomAccess) null else {
            ImageRequest.Builder(context)
                .data(item.coilModel)
                .apply {
                    if (isExplorerSession || cropRefreshEpoch > 0) diskCachePolicy(coil3.request.CachePolicy.DISABLED)
                    if (cropRefreshEpoch > 0) memoryCacheKey("${item.uri}#crop$cropRefreshEpoch")
                }
                .listener(onSuccess = { _, result ->
                    if (isExplorerSession) result.memoryCacheKey?.let(onTrackMemoryKey)
                    coilBitmap = (result.image as? coil3.BitmapImage)?.bitmap
                })
                .build()
        }
    }
    val isActivePage = onActivePhotoBitmapReady != null
    LaunchedEffect(isActivePage, tiffState?.decodedBitmap, ephemeralPayload, coilBitmap, item.id) {
        val cb = onActivePhotoBitmapReady ?: return@LaunchedEffect
        val multi = tiffState?.decodedBitmap
        val ephemPayload = ephemeralPayload
        val ephem = ephemPayload?.bitmap
        val coilBmp = coilBitmap
        val activeBmp = multi ?: ephem ?: coilBmp
        if (onActivePhotoHasGainmapChanged != null) {
            val hasGainmap = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                activeBmp != null && !activeBmp.isRecycled && activeBmp.hasGainmap()
            onActivePhotoHasGainmapChanged(hasGainmap)
        }
        when {
            multi != null -> cb(multi, multi.width, multi.height)
            ephem != null -> cb(
                ephem,
                ephemPayload.originalUprightWidth.takeIf { it > 0 } ?: ephem.width,
                ephemPayload.originalUprightHeight.takeIf { it > 0 } ?: ephem.height
            )
            coilBmp != null -> cb(
                coilBmp,
                item.width.takeIf { it > 0 } ?: coilBmp.width,
                item.height.takeIf { it > 0 } ?: coilBmp.height
            )
        }
    }

    val dismissVisuals = ViewerGestureEngine.computeDismissVisuals(
        dragOffsetY = dismissYAnim.value,
        viewportHeightPx = viewportSize.height.toFloat()
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewportSize = it }
            .pointerInput(item.id, viewportSize, fittedSize) {
                detectTapGestures(
                    onTap = { onTap() },
                    onLongPress = { pos ->
                        if (scaleAnim.value <= 1.01f) {
                            onLongPressSubject?.invoke(pos, viewportSize)
                        }
                    },
                    onDoubleTap = { tapOffset ->
                        val (targetScale, targetOffset) = ViewerGestureEngine.computeDoubleTapTransform(
                            currentScale = scaleAnim.value,
                            currentOffset = Offset(offsetXAnim.value, offsetYAnim.value),
                            tapPoint = tapOffset,
                            viewportSize = viewportSize,
                            fittedMediaSize = fittedSize
                        )
                        val spec = tween<Float>(durationMillis = 220, easing = FastOutSlowInEasing)
                        scope.launch {
                            launch { scaleAnim.animateTo(targetScale, spec) }
                            launch { offsetXAnim.animateTo(targetOffset.x, spec) }
                            launch { offsetYAnim.animateTo(targetOffset.y, spec) }
                        }
                    }
                )
            }
            .pointerInput(item.id, viewportSize, fittedSize) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    val touchSlop = viewConfiguration.touchSlop
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                    var verticalDragY = 0f
                    var totalDx = 0f
                    var totalDy = 0f
                    var draggingDismiss = false
                    var sawMultiTouch = false
                    var panSlopExceeded = false
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        val pointerCount = pressed.size
                        if (pointerCount >= 2) sawMultiTouch = true

                        if (!panSlopExceeded && pointerCount == 1) {
                            val distFromDown = (pressed.first().position - down.position).getDistance()
                            if (ViewerGestureEngine.hasExceededPanTouchSlop(distFromDown, touchSlop)) {
                                panSlopExceeded = true
                            }
                        }

                        if (ViewerGestureEngine.shouldConsumeZoomedGestureEvent(
                                pointerCount = pointerCount,
                                sawMultiTouch = sawMultiTouch,
                                scale = scaleAnim.value,
                                panSlopExceeded = panSlopExceeded
                            )
                        ) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val nextScale = (scaleAnim.value * zoomChange)
                                .coerceIn(ViewerGestureEngine.MIN_ZOOM, ViewerGestureEngine.MAX_ZOOM)
                            val clamped = ViewerGestureEngine.clampPanOffset(
                                offset = Offset(offsetXAnim.value + panChange.x, offsetYAnim.value + panChange.y),
                                scale = nextScale,
                                viewportSize = size,
                                fittedMediaSize = fittedSize
                            )
                            scope.launch {
                                scaleAnim.snapTo(nextScale)
                                offsetXAnim.snapTo(clamped.x)
                                offsetYAnim.snapTo(clamped.y)
                                if (dismissYAnim.value != 0f) dismissYAnim.snapTo(0f)
                            }
                            event.changes.forEach { it.consume() }
                        } else if (!sawMultiTouch && scaleAnim.value <= ViewerGestureEngine.ZOOMED_THRESHOLD && pointerCount == 1) {
                            val ch = pressed.first()
                            val delta = ch.position - ch.previousPosition
                            totalDx += delta.x
                            totalDy += delta.y
                            velocityTracker.addPosition(ch.uptimeMillis, ch.position)
                            if (!draggingDismiss && ViewerGestureEngine.isVerticalDismissSlope(totalDx, totalDy)) {
                                draggingDismiss = true
                            }
                            if (draggingDismiss || (abs(totalDy) > abs(totalDx) * 1.2f && totalDy < -12f)) {
                                verticalDragY = (verticalDragY + delta.y).coerceIn(-260f, 900f)
                                if (verticalDragY > 0f) {
                                    scope.launch { dismissYAnim.snapTo(verticalDragY) }
                                }
                                ch.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (!sawMultiTouch && scaleAnim.value <= ViewerGestureEngine.ZOOMED_THRESHOLD) {
                        val velY = runCatching { velocityTracker.calculateVelocity().y }.getOrDefault(0f)
                        when {
                            ViewerGestureEngine.shouldDismissOnRelease(
                                dragOffsetY = verticalDragY,
                                velocityY = velY,
                                dismissDistancePx = dismissDistancePx,
                                dismissVelocityPxPerSec = dismissVelocityPx
                            ) -> {
                                scope.launch { dismissYAnim.snapTo(0f) }
                                onDismissDragChanged(0f)
                                onSwipeDownDismiss()
                            }
                            verticalDragY < -infoThresholdPx -> {
                                scope.launch { dismissYAnim.snapTo(0f) }
                                onDismissDragChanged(0f)
                                onSwipeUpInfo()
                            }
                            dismissYAnim.value != 0f -> {
                                scope.launch {
                                    dismissYAnim.animateTo(0f, tween(200, easing = FastOutSlowInEasing))
                                }
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val effScale = scale * dismissVisuals.cardScale
        val transformModifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = if (mirrorHorizontal) -effScale else effScale
                scaleY = effScale
                rotationZ = rotationDegrees.toFloat()
                translationX = offsetXAnim.value
                translationY = offsetYAnim.value + (if (scale <= ViewerGestureEngine.ZOOMED_THRESHOLD) dismissYAnim.value.coerceAtLeast(0f) else 0f)
            }

        val multiPageBitmap = tiffState?.decodedBitmap
        val ramBitmap = ephemeralPayload?.bitmap
        val ramBytes = ephemeralPayload?.animatedOrRawBytes
        if (multiPageBitmap != null) {
            Image(
                bitmap = multiPageBitmap.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                modifier = transformModifier
            )
        } else if (ramBitmap != null) {
            Image(
                bitmap = ramBitmap.asImageBitmap(),
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                modifier = transformModifier
            )
        } else if (ramBytes != null) {
            val ramBytesRequest = remember(ramBytes) {
                ImageRequest.Builder(context)
                    .data(ramBytes)
                    .diskCachePolicy(coil3.request.CachePolicy.DISABLED)
                    .memoryCachePolicy(coil3.request.CachePolicy.ENABLED)
                    .listener(onSuccess = { _, result ->
                        result.memoryCacheKey?.let(onTrackMemoryKey)
                        coilBitmap = (result.image as? coil3.BitmapImage)?.bitmap
                    })
                    .build()
            }
            AsyncImage(
                model = ramBytesRequest,
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                modifier = transformModifier
            )
        } else if (useRamRandomAccess) {
            // RAM-only Explorer session: never fall back to the network-free local Gallery ImageLoader.
            if (!ephemeralFinished) {
                CircularProgressIndicator(color = Color.White)
            }
        } else {
            AsyncImage(
                model = request,
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                modifier = transformModifier
            )
        }

        // Multi-page TIFF switcher overlay
        if (tiffState != null && tiffState.pageCount > 1) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 102.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    IconButton(
                        onClick = { onSelectTiffPage(tiffState.currentPage - 1) },
                        enabled = tiffState.currentPage > 0 && !tiffState.isLoadingPage
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.NavigateBefore,
                            contentDescription = stringResource(R.string.viewer_tiff_prev_desc),
                            tint = Color.White
                        )
                    }
                    if (tiffState.isLoadingPage) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                    } else {
                        Text(
                            text = stringResource(
                                R.string.viewer_tiff_page_counter,
                                tiffState.currentPage + 1,
                                tiffState.pageCount
                            ),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    IconButton(
                        onClick = { onSelectTiffPage(tiffState.currentPage + 1) },
                        enabled = tiffState.currentPage < tiffState.pageCount - 1 && !tiffState.isLoadingPage
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.NavigateNext,
                            contentDescription = stringResource(R.string.viewer_tiff_next_desc),
                            tint = Color.White
                        )
                    }
                }
            }
        }
    }
}

