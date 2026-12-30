package com.danielsapps.suite1337.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableIntStateOf

import android.content.Context
import android.media.AudioManager
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.player.HybridPlayerSurface
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.player.VideoScaleMode
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.positionInParent
import com.danielsapps.suite1337.ui.gallery.formatShortDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt


internal enum class GestureHudType { BRIGHTNESS, VOLUME }

@Composable
internal fun ViewerVideoPage(
    item: GalleryMediaItem,
    isActivePage: Boolean,
    hybridPlayer: HybridMediaPlayer,
    playerState: HybridPlayerState,
    videoScaleMode: VideoScaleMode,
    abLoop: AbLoopState,
    chromeVisible: Boolean,
    bottomControlsExcludeTopY: Float? = null,
    showManualDecoderSwitch: Boolean,
    onToggleChrome: () -> Unit,
    onUserInteraction: () -> Unit = {},
    onScrubbingChanged: (Boolean) -> Unit = {},
    onZoomChanged: (Boolean) -> Unit = {},
    resetZoomEpoch: Int = 0,
    onScaleChanged: (Float) -> Unit = {},
    onDismissDragChanged: (Float) -> Unit = {},
    onSwipeUpInfo: () -> Unit,
    onSwipeDownDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleMute: () -> Unit = {},
    onOpenAbLoopControls: () -> Unit = {},
    onSeekTo: (Long) -> Unit,
    onSelectEngine: (PlayerEnginePreference) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onToggleScaleMode: () -> Unit,
    onOpenTracks: () -> Unit,
    onSetAbStart: () -> Unit,
    onSetAbEnd: () -> Unit,
    onToggleAbLoop: () -> Unit,
    onClearAbLoop: () -> Unit,
    onTryRepair: (() -> Unit)? = null,
    onSurfaceContainerAvailable: ((View?) -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val dismissDistancePx = with(density) { ViewerGestureEngine.SWIPE_DISMISS_DISTANCE_DP.dp.toPx() }
    val dismissVelocityPx = with(density) { ViewerGestureEngine.SWIPE_DISMISS_VELOCITY_DP_PER_SEC.dp.toPx() }
    val infoThresholdPx = with(density) { 100.dp.toPx() }

    val activity = remember(context) { context.findActivity() }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    var isScrubbing by remember(item.id) { mutableStateOf(false) }
    var scrubMs by remember(item.id) { mutableFloatStateOf(0f) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var transportCardTopY by remember { mutableStateOf<Float?>(null) }

    val scaleAnim = remember(item.id) { Animatable(1f) }
    val offsetXAnim = remember(item.id) { Animatable(0f) }
    val offsetYAnim = remember(item.id) { Animatable(0f) }
    val dismissYAnim = remember(item.id) { Animatable(0f) }

    val mediaW = playerState.videoWidth.takeIf { it > 0 } ?: item.width
    val mediaH = playerState.videoHeight.takeIf { it > 0 } ?: item.height
    val fittedSize = remember(viewportSize, mediaW, mediaH, videoScaleMode) {
        ViewerGestureEngine.computeFittedMediaSize(
            viewportSize = viewportSize,
            mediaWidth = mediaW,
            mediaHeight = mediaH,
            fillViewport = videoScaleMode == VideoScaleMode.ZOOM_TO_FILL
        )
    }

    LaunchedEffect(resetZoomEpoch) {
        if (resetZoomEpoch > 0) {
            val spec = tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing)
            launch { scaleAnim.animateTo(ViewerGestureEngine.MIN_ZOOM, spec) }
            launch { offsetXAnim.animateTo(0f, spec) }
            launch { offsetYAnim.animateTo(0f, spec) }
        }
    }
    LaunchedEffect(scaleAnim.value) {
        onZoomChanged(scaleAnim.value > ViewerGestureEngine.ZOOMED_THRESHOLD)
        onScaleChanged(scaleAnim.value)
    }
    LaunchedEffect(dismissYAnim.value) {
        onDismissDragChanged(dismissYAnim.value.coerceAtLeast(0f))
    }

    // Brightness / Volume edge-swipe HUD state
    var activeHudType by remember { mutableStateOf<GestureHudType?>(null) }
    var activeHudFraction by remember { mutableFloatStateOf(0.5f) }
    var currentBrightness by remember {
        mutableFloatStateOf(
            activity?.window?.attributes?.screenBrightness?.takeIf { it in 0.05f..1f } ?: 0.5f
        )
    }

    // Restore window brightness when leaving video playback
    DisposableEffect(activity) {
        val originalBrightness = activity?.window?.attributes?.screenBrightness
            ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        onDispose {
            activity?.window?.let { win ->
                val lp = win.attributes
                lp.screenBrightness = originalBrightness
                win.attributes = lp
            }
        }
    }

    // Auto-hide gesture HUD pill after brief idle
    LaunchedEffect(activeHudType, activeHudFraction) {
        if (activeHudType != null) {
            delay(900L)
            activeHudType = null
        }
    }

    val effectiveExcludeTopY = listOfNotNull(
        if (chromeVisible) transportCardTopY else null,
        if (chromeVisible) bottomControlsExcludeTopY else null
    ).minOrNull()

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
                    onTap = { onToggleChrome() },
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
            .pointerInput(item.id, viewportSize, fittedSize, effectiveExcludeTopY) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    val excludeTop = effectiveExcludeTopY
                    if (ViewerGestureEngine.isInsideBottomControlsExcludeZone(down.position.y, excludeTop)) {
                        return@awaitEachGesture
                    }
                    val touchSlop = viewConfiguration.touchSlop
                    val startZone = ViewerGestureEngine.classifyVerticalEdgeZone(
                        touchX = down.position.x,
                        viewportWidthPx = viewportSize.width.toFloat()
                    )
                    val maxVol = (audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
                    var volumeFloat = (audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (maxVol / 2))
                        .toFloat() / maxVol.toFloat()
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                    var totalDx = 0f
                    var totalDy = 0f
                    var verticalDragY = 0f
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
                            val height = viewportSize.height.toFloat().coerceAtLeast(1f)
                            when (startZone) {
                                ViewerVerticalEdgeZone.LEFT_BRIGHTNESS -> {
                                    if (abs(totalDy) > abs(totalDx) * 1.1f && abs(delta.y) > 0f) {
                                        val deltaFrac = -delta.y / (height * 0.65f)
                                        val next = (currentBrightness + deltaFrac).coerceIn(0.05f, 1.0f)
                                        currentBrightness = next
                                        activity?.window?.let { win ->
                                            val lp = win.attributes
                                            lp.screenBrightness = next
                                            win.attributes = lp
                                        }
                                        activeHudType = GestureHudType.BRIGHTNESS
                                        activeHudFraction = next
                                        onUserInteraction()
                                        ch.consume()
                                    }
                                }
                                ViewerVerticalEdgeZone.RIGHT_VOLUME -> {
                                    if (abs(totalDy) > abs(totalDx) * 1.1f && abs(delta.y) > 0f) {
                                        val deltaFrac = -delta.y / (height * 0.65f)
                                        val next = (volumeFloat + deltaFrac).coerceIn(0f, 1f)
                                        volumeFloat = next
                                        val targetInt = (next * maxVol).roundToInt().coerceIn(0, maxVol)
                                        runCatching {
                                            audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetInt, 0)
                                        }
                                        activeHudType = GestureHudType.VOLUME
                                        activeHudFraction = next
                                        onUserInteraction()
                                        ch.consume()
                                    }
                                }
                                ViewerVerticalEdgeZone.CENTER_VIEWPORT -> {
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
                            }
                        }
                    } while (event.changes.any { it.pressed })

                    if (!sawMultiTouch &&
                        scaleAnim.value <= ViewerGestureEngine.ZOOMED_THRESHOLD &&
                        startZone == ViewerVerticalEdgeZone.CENTER_VIEWPORT
                    ) {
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
        val effScale = scaleAnim.value * dismissVisuals.cardScale
        val videoTransformModifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = effScale
                scaleY = effScale
                translationX = offsetXAnim.value
                translationY = offsetYAnim.value +
                    (if (scaleAnim.value <= ViewerGestureEngine.ZOOMED_THRESHOLD) dismissYAnim.value.coerceAtLeast(0f) else 0f)
            }
        if (isActivePage) {
            HybridPlayerSurface(
                player = hybridPlayer,
                modifier = videoTransformModifier,
                showEngineBadge = chromeVisible,
                videoScaleMode = videoScaleMode,
                onSurfaceContainerAvailable = onSurfaceContainerAvailable
            )
        } else {
            AsyncImage(
                model = item.coilModel,
                contentDescription = item.displayName,
                contentScale = ContentScale.Fit,
                modifier = videoTransformModifier
            )
        }

        // Transient Brightness / Volume HUD
        AnimatedVisibility(
            visible = activeHudType != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val hudType = activeHudType ?: GestureHudType.BRIGHTNESS
            Surface(
                color = Color.Black.copy(alpha = 0.80f),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (hudType == GestureHudType.BRIGHTNESS) {
                            Icons.Default.BrightnessHigh
                        } else {
                            Icons.AutoMirrored.Filled.VolumeUp
                        },
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = stringResource(
                            if (hudType == GestureHudType.BRIGHTNESS) {
                                R.string.viewer_hud_brightness
                            } else {
                                R.string.viewer_hud_volume
                            },
                            (activeHudFraction * 100f).roundToInt()
                        ),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    LinearProgressIndicator(
                        progress = { activeHudFraction.coerceIn(0f, 1f) },
                        modifier = Modifier.size(width = 120.dp, height = 6.dp)
                    )
                }
            }
        }

        // Video Transport Overlay (above bottom edit bar) — fades out cleanly with zero idle animations
        AnimatedVisibility(
            visible = isActivePage && chromeVisible,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(180)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(bottom = 96.dp)
                .onGloballyPositioned { coords ->
                    transportCardTopY = coords.positionInParent().y
                }
        ) {
            val duration = playerState.durationMs.coerceAtLeast(1L)
            val currentPos = if (isScrubbing) scrubMs.toLong() else playerState.positionMs.coerceIn(0L, duration)

            Surface(
                color = Color.Black.copy(alpha = 0.76f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    playerState.errorMessage?.let { err ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = err,
                                color = Color(0xFFFF8A80),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.weight(1f)
                            )
                            if (onTryRepair != null) {
                                TextButton(onClick = onTryRepair) {
                                    Text(stringResource(R.string.viewer_try_repair), color = Color(0xFFFFD54F))
                                }
                            }
                        }
                    }

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            IconButton(onClick = onTogglePlayPause) {
                                Icon(
                                    imageVector = if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = stringResource(
                                        if (playerState.isPlaying) {
                                            R.string.player_action_pause
                                        } else {
                                            R.string.player_action_play
                                        }
                                    ),
                                    tint = Color.White
                                )
                            }
                            Text(
                                text = formatShortDuration(currentPos),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall
                            )
                            SuiteSlider(
                                value = currentPos.toFloat().coerceIn(0f, duration.toFloat()),
                                onValueChange = {
                                    if (!isScrubbing) {
                                        isScrubbing = true
                                        onScrubbingChanged(true)
                                    }
                                    scrubMs = it
                                    onUserInteraction()
                                },
                                onValueChangeFinished = {
                                    isScrubbing = false
                                    onScrubbingChanged(false)
                                    onSeekTo(scrubMs.toLong())
                                },
                                valueRange = 0f..duration.toFloat(),
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = formatShortDuration(playerState.durationMs),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }

                    // Clean Row 2: Mute, Audio/Subtitles Tracks, compact Speed dropdown, Fit/Fill, active A-B indicator only
                    var showSpeedMenu by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = playerState.isMuted,
                            onClick = {
                                onToggleMute()
                                onUserInteraction()
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (playerState.isMuted) {
                                        Icons.AutoMirrored.Filled.VolumeOff
                                    } else {
                                        Icons.AutoMirrored.Filled.VolumeUp
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    stringResource(
                                        if (playerState.isMuted) R.string.viewer_action_unmute else R.string.viewer_action_mute
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )

                        val trackCount = playerState.audioTracks.size + playerState.subtitleTracks.size
                        FilterChip(
                            selected = playerState.subtitleTracks.any { it.isSelected },
                            onClick = onOpenTracks,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Audiotrack,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    if (trackCount > 0) {
                                        stringResource(R.string.viewer_tracks_button_count, trackCount)
                                    } else {
                                        stringResource(R.string.viewer_tracks_button_default)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )

                        Box {
                            FilterChip(
                                selected = abs(playerState.playbackSpeed - 1.0f) >= 0.05f,
                                onClick = {
                                    showSpeedMenu = true
                                    onUserInteraction()
                                },
                                label = {
                                    Text(
                                        stringResource(R.string.player_speed_chip, playerState.playbackSpeed),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                            DropdownMenu(
                                expanded = showSpeedMenu,
                                onDismissRequest = { showSpeedMenu = false }
                            ) {
                                listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.player_speed_chip, spd)) },
                                        onClick = {
                                            showSpeedMenu = false
                                            onSelectSpeed(spd)
                                        }
                                    )
                                }
                            }
                        }

                        FilterChip(
                            selected = videoScaleMode == VideoScaleMode.ZOOM_TO_FILL,
                            onClick = onToggleScaleMode,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.AspectRatio,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    stringResource(videoScaleMode.labelRes),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )

                        if (abLoop.startMs != null || abLoop.endMs != null || abLoop.isEnabled) {
                            FilterChip(
                                selected = abLoop.isEnabled,
                                onClick = {
                                    onOpenAbLoopControls()
                                    onUserInteraction()
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Loop,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = {
                                    val text = when {
                                        abLoop.isEnabled && abLoop.startMs != null && abLoop.endMs != null ->
                                            stringResource(
                                                R.string.viewer_ab_range,
                                                formatShortDuration(abLoop.startMs),
                                                formatShortDuration(abLoop.endMs)
                                            )
                                        abLoop.startMs != null ->
                                            stringResource(
                                                R.string.viewer_ab_start_only,
                                                formatShortDuration(abLoop.startMs)
                                            )
                                        else -> stringResource(R.string.viewer_ab_loop)
                                    }
                                    Text(
                                        text,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
