package com.danielsapps.suite1337.ui.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs

enum class ViewerVerticalEdgeZone {
    LEFT_BRIGHTNESS,
    CENTER_VIEWPORT,
    RIGHT_VOLUME
}

enum class VideoDoubleTapZone {
    LEFT_SEEK_BACK,
    CENTER_ZOOM,
    RIGHT_SEEK_FORWARD
}

data class DismissVisuals(
    val progress: Float,
    val cardScale: Float,
    val scrimAlpha: Float
)

data class ViewerZoomPanState(
    val scale: Float = ViewerGestureEngine.DEFAULT_ZOOM,
    val panOffset: Offset = Offset.Zero
)

/**
 * Pure-Kotlin gesture math & auto-hide decision engine shared by **both** photo and video pages
 * in [MediaViewerScreen] (supporting `0.25x–8.0x` zoom-out/in, focal double-tap zoom, and
 * outer-12% brightness/volume edge disambiguation).
 */
object ViewerGestureEngine {

    const val MIN_ZOOM = 0.25f
    const val DEFAULT_ZOOM = 1.0f
    const val MAX_ZOOM = 8.0f
    const val MEDIUM_DOUBLE_TAP_ZOOM = 2.5f
    const val DEEP_DOUBLE_TAP_ZOOM = 5.0f
    const val ZOOMED_THRESHOLD = 1.01f
    const val RESET_CHIP_EPSILON = 0.02f

    const val EDGE_ZONE_FRACTION = 0.12f
    const val SWIPE_DISMISS_DISTANCE_DP = 110f
    const val SWIPE_DISMISS_VELOCITY_DP_PER_SEC = 900f
    const val VERTICAL_SLOPE_RATIO = 1.2f
    const val MIN_DISMISS_SCALE = 0.86f

    fun clampZoomScale(scale: Float): Float =
        if (scale.isFinite()) scale.coerceIn(MIN_ZOOM, MAX_ZOOM) else DEFAULT_ZOOM

    fun shouldShowResetZoomChip(scale: Float): Boolean =
        abs(clampZoomScale(scale) - DEFAULT_ZOOM) > RESET_CHIP_EPSILON

    /**
     * Stepped double-tap cycle:
     * - zoomed-out (`< 0.98f`) -> `1.0x` reset
     * - `1.0x` -> `2.5x` -> `5.0x` -> `1.0x`.
     */
    fun nextDoubleTapScale(currentScale: Float): Float = when {
        currentScale < 0.98f -> DEFAULT_ZOOM
        currentScale < 1.75f -> MEDIUM_DOUBLE_TAP_ZOOM
        currentScale < 4.0f -> DEEP_DOUBLE_TAP_ZOOM
        else -> DEFAULT_ZOOM
    }

    /**
     * Computes base rendered media dimensions inside [viewportSize] respecting aspect ratio.
     */
    fun computeFittedMediaSize(
        viewportSize: IntSize,
        mediaWidth: Int,
        mediaHeight: Int,
        fillViewport: Boolean = false
    ): Size {
        val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
        val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
        if (mediaWidth <= 0 || mediaHeight <= 0) {
            return Size(vw, vh)
        }
        val mediaRatio = mediaWidth.toFloat() / mediaHeight.toFloat()
        val viewRatio = vw / vh
        val useWidthFit = if (fillViewport) mediaRatio < viewRatio else mediaRatio > viewRatio
        return if (useWidthFit) {
            Size(width = vw, height = vw / mediaRatio)
        } else {
            Size(width = vh * mediaRatio, height = vh)
        }
    }

    /**
     * Dynamically clamps 1-finger pan offsets to the scaled media bounds whenever `scale > 1.01f`;
     * returns [Offset.Zero] when `scale <= 1.01f` (including zoomed-out `0.25x..1.0x`).
     */
    fun clampPanOffset(
        offset: Offset,
        scale: Float,
        viewportSize: IntSize,
        fittedMediaSize: Size
    ): Offset {
        if (scale <= ZOOMED_THRESHOLD) return Offset.Zero
        val maxX = ((fittedMediaSize.width * scale - viewportSize.width.toFloat()).coerceAtLeast(0f)) / 2f
        val maxY = ((fittedMediaSize.height * scale - viewportSize.height.toFloat()).coerceAtLeast(0f)) / 2f
        return Offset(
            x = offset.x.coerceIn(-maxX, maxX),
            y = offset.y.coerceIn(-maxY, maxY)
        )
    }

    /**
     * Focal-anchored stepped double-tap zoom transform keeping [tapPoint] stationary under the tap,
     * and resetting cleanly to `(1.0f, Offset.Zero)` when zooming out or recovering from `< 1.0f`.
     */
    fun computeDoubleTapTransform(
        currentScale: Float,
        currentOffset: Offset,
        tapPoint: Offset,
        viewportSize: IntSize,
        fittedMediaSize: Size
    ): Pair<Float, Offset> {
        val targetScale = nextDoubleTapScale(currentScale).coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (targetScale <= ZOOMED_THRESHOLD) {
            return DEFAULT_ZOOM to Offset.Zero
        }
        val safeCurrent = currentScale.coerceAtLeast(MIN_ZOOM)
        val centerX = viewportSize.width.toFloat() / 2f
        val centerY = viewportSize.height.toFloat() / 2f
        val relX = tapPoint.x - centerX
        val relY = tapPoint.y - centerY
        val ratio = targetScale / safeCurrent
        val rawOffset = Offset(
            x = (currentOffset.x - relX) * ratio + relX,
            y = (currentOffset.y - relY) * ratio + relY
        )
        val clamped = clampPanOffset(rawOffset, targetScale, viewportSize, fittedMediaSize)
        return targetScale to clamped
    }

    fun classifyVerticalEdgeZone(touchX: Float, viewportWidthPx: Float): ViewerVerticalEdgeZone {
        val safeWidth = viewportWidthPx.coerceAtLeast(1f)
        val fraction = (touchX / safeWidth).coerceIn(0f, 1f)
        return when {
            fraction < EDGE_ZONE_FRACTION -> ViewerVerticalEdgeZone.LEFT_BRIGHTNESS
            fraction > 1f - EDGE_ZONE_FRACTION -> ViewerVerticalEdgeZone.RIGHT_VOLUME
            else -> ViewerVerticalEdgeZone.CENTER_VIEWPORT
        }
    }

    fun classifyHorizontalDoubleTapZone(touchX: Float, viewportWidthPx: Float): VideoDoubleTapZone {
        val safeWidth = viewportWidthPx.coerceAtLeast(1f)
        val fraction = (touchX / safeWidth).coerceIn(0f, 1f)
        return when {
            fraction < 0.33f -> VideoDoubleTapZone.LEFT_SEEK_BACK
            fraction > 0.67f -> VideoDoubleTapZone.RIGHT_SEEK_FORWARD
            else -> VideoDoubleTapZone.CENTER_ZOOM
        }
    }

    fun isVerticalDismissSlope(dx: Float, dy: Float): Boolean =
        dy > 0f && abs(dy) > abs(dx) * VERTICAL_SLOPE_RATIO

    fun shouldDismissOnRelease(
        dragOffsetY: Float,
        velocityY: Float,
        dismissDistancePx: Float,
        dismissVelocityPxPerSec: Float
    ): Boolean = dragOffsetY >= dismissDistancePx || (dragOffsetY > 0f && velocityY >= dismissVelocityPxPerSec)

    fun computeDismissVisuals(dragOffsetY: Float, viewportHeightPx: Float): DismissVisuals {
        val denominator = (viewportHeightPx.coerceAtLeast(1f) * 0.45f).coerceAtLeast(1f)
        val progress = (dragOffsetY.coerceAtLeast(0f) / denominator).coerceIn(0f, 1f)
        return DismissVisuals(
            progress = progress,
            cardScale = 1.0f - (1.0f - MIN_DISMISS_SCALE) * progress,
            scrimAlpha = (1.0f - progress).coerceIn(0f, 1f)
        )
    }

    fun isInsideBottomControlsExcludeZone(touchY: Float, controlsTopY: Float?): Boolean {
        val top = controlsTopY ?: return false
        return touchY >= top
    }

    fun hasExceededPanTouchSlop(displacementPx: Float, touchSlopPx: Float): Boolean =
        displacementPx > touchSlopPx.coerceAtLeast(0f)

    /**
     * Only consume pointer events for zoomed panning once pointer movement exceeds `touchSlop`
     * (or when multi-touch pinch-zoom is active), so stationary single taps toggle the overlay
     * chrome at any zoom level (`0.25x..8.0x`).
     */
    fun shouldConsumeZoomedGestureEvent(
        pointerCount: Int,
        sawMultiTouch: Boolean,
        scale: Float,
        panSlopExceeded: Boolean
    ): Boolean = pointerCount >= 2 ||
        sawMultiTouch ||
        (scale > ZOOMED_THRESHOLD && pointerCount == 1 && panSlopExceeded)

    /**
     * Toggles overlay visibility on single tap at **any** zoom level while leaving `(scale, panOffset)`
     * untouched. Returns `(nextChromeVisible, nextSlideshowActive, preservedZoomPan)`.
     */
    fun toggleOverlayOnSingleTap(
        chromeVisible: Boolean,
        slideshowActive: Boolean,
        zoomPan: ViewerZoomPanState
    ): Triple<Boolean, Boolean, ViewerZoomPanState> = if (slideshowActive) {
        Triple(true, false, zoomPan)
    } else {
        Triple(!chromeVisible, false, zoomPan)
    }
}

/**
 * Pure-Kotlin auto-hide rule for video transport controls in [MediaViewerScreen].
 */
object VideoControlsAutoHidePolicy {
    fun shouldRunAutoHideCountdown(
        isVideo: Boolean,
        chromeVisible: Boolean,
        autoHideSeconds: Int,
        isPlaying: Boolean,
        isEnded: Boolean,
        isScrubbingSeekbar: Boolean,
        isAnySheetOrDialogOpen: Boolean,
        isAccessibilityTouchExplorationEnabled: Boolean,
        isAnyMenuOpen: Boolean = false
    ): Boolean = isVideo &&
        chromeVisible &&
        autoHideSeconds > 0 &&
        isPlaying &&
        !isEnded &&
        !isScrubbingSeekbar &&
        !isAnySheetOrDialogOpen &&
        !isAnyMenuOpen &&
        !isAccessibilityTouchExplorationEnabled
}
