package com.danielsapps.suite1337.ui.viewer

import android.content.Context
import android.media.AudioManager
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import com.danielsapps.suite1337.core.player.ActivePlayerEngine
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.player.HybridPlayerSurface
import com.danielsapps.suite1337.core.player.MediaChapter
import com.danielsapps.suite1337.core.player.VideoScaleMode
import com.danielsapps.suite1337.ui.gallery.viewer.OpenedMediaBrightnessPolicy
import com.danielsapps.suite1337.ui.gallery.viewer.VideoOrientationLockMode
import com.danielsapps.suite1337.ui.gallery.viewer.ViewerVolumeBoostMath
import com.danielsapps.suite1337.ui.gallery.viewer.VlcControlsLockedOverlay
import com.danielsapps.suite1337.ui.gallery.viewer.VlcGestureFeedbackHud
import com.danielsapps.suite1337.ui.gallery.viewer.VlcGestureHudState
import com.danielsapps.suite1337.ui.gallery.viewer.VlcVideoControlsOverlay
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun ViewerVideoPage(
    item: GalleryMediaItem,
    isActivePage: Boolean,
    hybridPlayer: HybridMediaPlayer,
    playerState: HybridPlayerState,
    videoScaleMode: VideoScaleMode,
    chapters: List<MediaChapter>,
    abLoop: AbLoopState,
    chromeVisible: Boolean,
    isLocked: Boolean,
    horizontalDragSeekEnabled: Boolean,
    canNavigateSiblings: Boolean,
    activeDragBrightness: Float?,
    inViewerBoostPercent: Int,
    liveLevelerMode: LiveLevelerMode,
    showLevelerControl: Boolean,
    showPipControl: Boolean,
    showBackgroundAudioControl: Boolean,
    showShareControl: Boolean,
    orientationLockMode: VideoOrientationLockMode,
    sleepTimerRemainingSec: Int?,
    sleepAtEndOfVideo: Boolean,
    bottomControlsExcludeTopY: Float? = null,
    externalHudToast: String? = null,
    onClearExternalHudToast: () -> Unit = {},
    onToggleChrome: () -> Unit,
    onUserInteraction: () -> Unit = {},
    onScrubbingChanged: (Boolean) -> Unit = {},
    onZoomChanged: (Boolean) -> Unit = {},
    resetZoomEpoch: Int = 0,
    onScaleChanged: (Float) -> Unit = {},
    onDismissDragChanged: (Float) -> Unit = {},
    onLockChanged: (Boolean) -> Unit = {},
    onBrightnessDragged: (Float) -> Unit = {},
    onInViewerBoostChanged: (Int) -> Unit = {},
    onVlcOverAmpVolumeChanged: (Int) -> Unit = {},
    onSwipeUpInfo: () -> Unit,
    onSwipeDownDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleMute: () -> Unit = {},
    onSeekTo: (Long) -> Unit,
    onSeekDeltaMs: (Long) -> Unit,
    onPrevItem: (() -> Unit)? = null,
    onNextItem: (() -> Unit)? = null,
    onCycleLevelerMode: () -> Unit = {},
    onOpenTracksAndSync: () -> Unit = {},
    onSelectSpeed: (Float) -> Unit,
    onCycleAspectRatio: () -> Unit,
    onOpenAbLoopControls: () -> Unit = {},
    onRequestPip: (() -> Unit)? = null,
    onPlayAsAudio: (() -> Unit)? = null,
    onCycleOrientationLock: () -> Unit = {},
    onOpenSleepTimer: () -> Unit = {},
    onToggleDragSeekMode: () -> Unit = {},
    onEditVideo: () -> Unit = {},
    onShareVideo: (() -> Unit)? = null,
    onDeleteVideo: () -> Unit = {},
    onMoreActions: () -> Unit = {},
    onTryRepair: (() -> Unit)? = null,
    onSurfaceContainerAvailable: ((View?) -> Unit)? = null,
    onLongPressPausedFrame: ((Offset, IntSize) -> Unit)? = null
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

    val scaleAnim = remember(item.id) { Animatable(ViewerGestureEngine.DEFAULT_ZOOM) }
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
            launch { scaleAnim.animateTo(ViewerGestureEngine.DEFAULT_ZOOM, spec) }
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

    var activeHudState by remember { mutableStateOf<VlcGestureHudState?>(null) }
    var isHoldSpeed2x by remember { mutableStateOf(false) }
    var hudEpoch by remember { mutableStateOf(0) }

    LaunchedEffect(externalHudToast) {
        val msg = externalHudToast ?: return@LaunchedEffect
        activeHudState = VlcGestureHudState.ToastMessage(msg)
        hudEpoch++
        onClearExternalHudToast()
    }
    LaunchedEffect(hudEpoch) {
        if (activeHudState != null) {
            delay(1_000L)
            activeHudState = null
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
    val ratioChangedPrefix = stringResource(R.string.viewer_hud_ratio_changed, stringResource(videoScaleMode.labelRes))
    val cycleRatioWithToast: () -> Unit = {
        onCycleAspectRatio()
    }
    var sawFirstRatio by remember(item.id) { mutableStateOf(false) }
    LaunchedEffect(videoScaleMode) {
        if (!sawFirstRatio) {
            sawFirstRatio = true
        } else {
            activeHudState = VlcGestureHudState.ToastMessage(ratioChangedPrefix)
            hudEpoch++
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewportSize = it }
            .pointerInput(item.id, viewportSize, fittedSize, isLocked, playerState.isPlaying) {
                if (isLocked) return@pointerInput
                detectTapGestures(
                    onTap = { onToggleChrome() },
                    onLongPress = { pos ->
                        if (scaleAnim.value <= ViewerGestureEngine.ZOOMED_THRESHOLD && !playerState.isPlaying) {
                            onLongPressPausedFrame?.invoke(pos, viewportSize)
                        }
                    },
                    onDoubleTap = { tapOffset ->
                        when (ViewerGestureEngine.classifyHorizontalDoubleTapZone(tapOffset.x, viewportSize.width.toFloat())) {
                            VideoDoubleTapZone.LEFT_SEEK_BACK -> {
                                onSeekDeltaMs(-10_000L)
                                activeHudState = VlcGestureHudState.DoubleTapSeek(isForward = false)
                                hudEpoch++
                                onUserInteraction()
                            }
                            VideoDoubleTapZone.RIGHT_SEEK_FORWARD -> {
                                onSeekDeltaMs(10_000L)
                                activeHudState = VlcGestureHudState.DoubleTapSeek(isForward = true)
                                hudEpoch++
                                onUserInteraction()
                            }
                            VideoDoubleTapZone.CENTER_ZOOM -> {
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
                        }
                    }
                )
            }
            // Hold-press 2.0x speed while playing (restores prior speed deterministically in finally).
            .pointerInput(item.id, isLocked, playerState.isPlaying, effectiveExcludeTopY) {
                if (isLocked || !playerState.isPlaying) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed || ViewerGestureEngine.isInsideBottomControlsExcludeZone(down.position.y, effectiveExcludeTopY)) {
                        return@awaitEachGesture
                    }
                    val touchSlop = viewConfiguration.touchSlop
                    var cancelled = false
                    val priorSpeed = playerState.playbackSpeed
                    val holdJob = scope.launch {
                        delay(420L)
                        if (!cancelled && playerState.isPlaying && scaleAnim.value <= ViewerGestureEngine.ZOOMED_THRESHOLD) {
                            isHoldSpeed2x = true
                            onSelectSpeed(2.0f)
                        }
                    }
                    try {
                        do {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.size >= 2) {
                                cancelled = true
                                holdJob.cancel()
                            } else if (pressed.size == 1 && !isHoldSpeed2x) {
                                val dist = (pressed.first().position - down.position).getDistance()
                                if (dist > touchSlop) {
                                    cancelled = true
                                    holdJob.cancel()
                                }
                            }
                        } while (ev.changes.any { it.pressed })
                    } finally {
                        cancelled = true
                        holdJob.cancel()
                        if (isHoldSpeed2x) {
                            isHoldSpeed2x = false
                            onSelectSpeed(priorSpeed)
                        }
                    }
                }
            }
            .pointerInput(item.id, viewportSize, fittedSize, effectiveExcludeTopY, isLocked, horizontalDragSeekEnabled, inViewerBoostPercent, activeDragBrightness) {
                if (isLocked) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    if (ViewerGestureEngine.isInsideBottomControlsExcludeZone(down.position.y, effectiveExcludeTopY)) {
                        return@awaitEachGesture
                    }
                    val touchSlop = viewConfiguration.touchSlop
                    val startZone = ViewerGestureEngine.classifyVerticalEdgeZone(
                        touchX = down.position.x,
                        viewportWidthPx = viewportSize.width.toFloat()
                    )
                    val maxVol = (audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
                    val startStreamVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (maxVol / 2)
                    var totalVolumePercent = ViewerVolumeBoostMath.fromHardwareAndBoost(
                        streamVol = startStreamVol,
                        maxStreamVol = maxVol,
                        boostPercent = inViewerBoostPercent
                    )
                    var localBrightness = activeDragBrightness
                        ?: activity?.window?.attributes?.screenBrightness
                        ?: OpenedMediaBrightnessPolicy.BRIGHTNESS_AUTO

                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                    var totalDx = 0f
                    var totalDy = 0f
                    var verticalDragY = 0f
                    var draggingDismiss = false
                    var draggingHorizontalSeek = false
                    val seekStartMs = playerState.positionMs
                    var seekTargetMs = seekStartMs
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
                            val nextScale = ViewerGestureEngine.clampZoomScale(scaleAnim.value * zoomChange)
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
                        } else if (!sawMultiTouch && scaleAnim.value <= ViewerGestureEngine.ZOOMED_THRESHOLD && pointerCount == 1 && !isHoldSpeed2x) {
                            val ch = pressed.first()
                            val delta = ch.position - ch.previousPosition
                            totalDx += delta.x
                            totalDy += delta.y
                            velocityTracker.addPosition(ch.uptimeMillis, ch.position)
                            val height = viewportSize.height.toFloat().coerceAtLeast(1f)
                            val width = viewportSize.width.toFloat().coerceAtLeast(1f)

                            if (horizontalDragSeekEnabled &&
                                !draggingDismiss &&
                                startZone == ViewerVerticalEdgeZone.CENTER_VIEWPORT &&
                                (draggingHorizontalSeek || (abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy) * 1.4f))
                            ) {
                                draggingHorizontalSeek = true
                                val dur = playerState.durationMs.coerceAtLeast(1L)
                                val deltaMs = ((totalDx / width) * minOf(dur.toFloat(), 120_000f)).toLong()
                                seekTargetMs = (seekStartMs + deltaMs).coerceIn(0L, dur)
                                activeHudState = VlcGestureHudState.SeekPreview(
                                    deltaMs = seekTargetMs - seekStartMs,
                                    targetMs = seekTargetMs,
                                    durationMs = dur
                                )
                                hudEpoch++
                                onUserInteraction()
                                ch.consume()
                            } else {
                                when (startZone) {
                                    ViewerVerticalEdgeZone.LEFT_BRIGHTNESS -> {
                                        if (abs(totalDy) > abs(totalDx) * 1.1f && abs(delta.y) > 0f) {
                                            val deltaFrac = -delta.y / (height * 0.65f)
                                            localBrightness = OpenedMediaBrightnessPolicy.applyLeftEdgeBrightnessDrag(
                                                currentBrightness = localBrightness,
                                                deltaFraction = deltaFrac
                                            )
                                            onBrightnessDragged(localBrightness)
                                            activeHudState = VlcGestureHudState.Brightness(localBrightness)
                                            hudEpoch++
                                            onUserInteraction()
                                            ch.consume()
                                        }
                                    }
                                    ViewerVerticalEdgeZone.RIGHT_VOLUME -> {
                                        if (abs(totalDy) > abs(totalDx) * 1.1f && abs(delta.y) > 0f) {
                                            val deltaPercent = (-delta.y / (height * 0.65f)) * 200f
                                            val step = ViewerVolumeBoostMath.applyDelta(
                                                currentTotalPercent = totalVolumePercent,
                                                deltaPercent = deltaPercent,
                                                maxStreamVol = maxVol
                                            )
                                            totalVolumePercent = step.totalPercent
                                            runCatching {
                                                audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, step.targetStreamVolume, 0)
                                            }
                                            if (playerState.activeEngine == ActivePlayerEngine.LIB_VLC) {
                                                onVlcOverAmpVolumeChanged(step.vlcVolume)
                                            } else {
                                                onInViewerBoostChanged(step.boostPercent)
                                            }
                                            activeHudState = VlcGestureHudState.Volume(
                                                totalPercent = step.totalPercent,
                                                boostPercent = step.boostPercent
                                            )
                                            hudEpoch++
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
                        }
                    } while (event.changes.any { it.pressed })

                    if (draggingHorizontalSeek) {
                        onSeekTo(seekTargetMs)
                    } else if (!sawMultiTouch &&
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
                showEngineBadge = chromeVisible && !isLocked,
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

        if (isActivePage && !isLocked) {
            VlcGestureFeedbackHud(hudState = activeHudState, isHoldSpeed2x = isHoldSpeed2x)
            VlcVideoControlsOverlay(
                visible = chromeVisible,
                playerState = playerState,
                videoScaleMode = videoScaleMode,
                chapters = chapters,
                abLoop = abLoop,
                isScrubbing = isScrubbing,
                scrubMs = scrubMs,
                canNavigateSiblings = canNavigateSiblings,
                liveLevelerMode = liveLevelerMode,
                showLevelerControl = showLevelerControl,
                showPipControl = showPipControl,
                showBackgroundAudioControl = showBackgroundAudioControl,
                showShareControl = showShareControl,
                orientationLockMode = orientationLockMode,
                sleepTimerRemainingSec = sleepTimerRemainingSec,
                sleepAtEndOfVideo = sleepAtEndOfVideo,
                horizontalDragSeekEnabled = horizontalDragSeekEnabled,
                onControlsTopYChanged = { transportCardTopY = it },
                onUserInteraction = onUserInteraction,
                onScrubChange = {
                    if (!isScrubbing) {
                        isScrubbing = true
                        onScrubbingChanged(true)
                    }
                    scrubMs = it
                },
                onScrubFinished = { targetMs ->
                    isScrubbing = false
                    onScrubbingChanged(false)
                    onSeekTo(targetMs)
                },
                onLockControls = { onLockChanged(true) },
                onTogglePlayPause = onTogglePlayPause,
                onSeekDeltaMs = onSeekDeltaMs,
                onPrevItem = onPrevItem,
                onNextItem = onNextItem,
                onCycleLevelerMode = onCycleLevelerMode,
                onOpenTracksAndSync = onOpenTracksAndSync,
                onSelectSpeed = onSelectSpeed,
                onCycleAspectRatio = cycleRatioWithToast,
                onToggleMute = onToggleMute,
                onOpenAbLoopControls = onOpenAbLoopControls,
                onRequestPip = onRequestPip,
                onPlayAsAudio = onPlayAsAudio,
                onCycleOrientationLock = onCycleOrientationLock,
                onOpenSleepTimer = onOpenSleepTimer,
                onToggleDragSeekMode = onToggleDragSeekMode,
                onEditVideo = onEditVideo,
                onShareVideo = onShareVideo,
                onDeleteVideo = onDeleteVideo,
                onMoreActions = onMoreActions,
                onTryRepair = onTryRepair
            )
        }

        if (isActivePage && isLocked) {
            VlcControlsLockedOverlay(onUnlock = { onLockChanged(false) })
        }
    }
}
