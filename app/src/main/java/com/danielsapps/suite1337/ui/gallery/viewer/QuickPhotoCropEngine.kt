package com.danielsapps.suite1337.ui.gallery.viewer

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.NormalizedCrop
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

enum class CropAspectPreset(
    @param:StringRes @get:StringRes val labelRes: Int,
    val labelText: String,
    val ratioW: Float? = null,
    val ratioH: Float? = null
) {
    FREE(R.string.crop_aspect_free, "Free"),
    ORIGINAL(R.string.crop_aspect_original, "Original"),
    RATIO_1_1(0, "1:1", 1f, 1f),
    RATIO_4_5(0, "4:5", 4f, 5f),
    RATIO_3_4(0, "3:4", 3f, 4f),
    RATIO_4_3(0, "4:3", 4f, 3f),
    RATIO_16_9(0, "16:9", 16f, 9f),
    RATIO_9_16(0, "9:16", 9f, 16f),
    RATIO_3_2(0, "3:2", 3f, 2f)
}

enum class CropDragHandle {
    NONE,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    LEFT,
    TOP,
    RIGHT,
    BOTTOM,
    MOVE
}

enum class QuickCropSaveMode {
    SAVE_COPY,
    REPLACE_ORIGINAL
}

data class PixelCropBounds(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val outputWidth: Int,
    val outputHeight: Int
)

data class QuickPhotoCropState(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
    val aspectPreset: CropAspectPreset = CropAspectPreset.FREE,
    val rotationQuarterTurns: Int = 0,
    val flipHorizontal: Boolean = false,
    val flipVertical: Boolean = false,
    val straightenDegrees: Float = 0f
) {
    val rotationDegrees: Int get() = ((rotationQuarterTurns % 4) + 4) % 4 * 90
    val widthFraction: Float get() = (right - left).coerceIn(0f, 1f)
    val heightFraction: Float get() = (bottom - top).coerceIn(0f, 1f)

    val isIdentity: Boolean
        get() = rotationQuarterTurns % 4 == 0 &&
            !flipHorizontal &&
            !flipVertical &&
            abs(straightenDegrees) < 0.05f &&
            left <= 0.001f &&
            top <= 0.001f &&
            right >= 0.999f &&
            bottom >= 0.999f

    fun toNormalizedCrop(): NormalizedCrop = NormalizedCrop(
        leftFraction = left.coerceIn(0f, 0.99f),
        topFraction = top.coerceIn(0f, 0.99f),
        rightFraction = right.coerceIn((left + 0.01f).coerceAtMost(1f), 1f),
        bottomFraction = bottom.coerceIn((top + 0.01f).coerceAtMost(1f), 1f)
    )
}

/** Pure-JVM interactive crop, rotation, flip, straighten & aspect-ratio math. */
object QuickPhotoCropMath {
    const val MIN_CROP_FRACTION = 0.08f
    const val MAX_STRAIGHTEN_DEGREES = 45f

    fun rotatedDimensions(srcW: Int, srcH: Int, rotationQuarterTurns: Int): Pair<Int, Int> {
        val safeW = srcW.coerceAtLeast(1)
        val safeH = srcH.coerceAtLeast(1)
        return if (((rotationQuarterTurns % 4) + 4) % 4 % 2 == 1) safeH to safeW else safeW to safeH
    }

    fun effectiveTargetRatio(
        preset: CropAspectPreset,
        srcW: Int,
        srcH: Int,
        rotationQuarterTurns: Int
    ): Float? = when (preset) {
        CropAspectPreset.FREE -> null
        CropAspectPreset.ORIGINAL -> {
            val (rw, rh) = rotatedDimensions(srcW, srcH, rotationQuarterTurns)
            rw.toFloat() / rh.toFloat().coerceAtLeast(1f)
        }
        else -> {
            val rw = preset.ratioW ?: return null
            val rh = preset.ratioH ?: return null
            if (rh <= 0f) null else rw / rh
        }
    }

    fun fitAspectCrop(
        preset: CropAspectPreset,
        srcW: Int,
        srcH: Int,
        rotationQuarterTurns: Int,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f
    ): QuickPhotoCropState {
        val targetRatio = effectiveTargetRatio(preset, srcW, srcH, rotationQuarterTurns)
            ?: return QuickPhotoCropState(aspectPreset = preset, rotationQuarterTurns = ((rotationQuarterTurns % 4) + 4) % 4)
        val (rotW, rotH) = rotatedDimensions(srcW, srcH, rotationQuarterTurns)
        val imageRatio = rotW.toFloat() / rotH.toFloat().coerceAtLeast(1f)
        val cropW: Float
        val cropH: Float
        if (targetRatio > imageRatio) {
            cropW = 1f
            cropH = (imageRatio / targetRatio).coerceIn(MIN_CROP_FRACTION, 1f)
        } else {
            cropH = 1f
            cropW = (targetRatio / imageRatio).coerceIn(MIN_CROP_FRACTION, 1f)
        }
        val l = (centerX - cropW / 2f).coerceIn(0f, 1f - cropW)
        val t = (centerY - cropH / 2f).coerceIn(0f, 1f - cropH)
        return QuickPhotoCropState(
            left = l,
            top = t,
            right = (l + cropW).coerceIn(l + MIN_CROP_FRACTION, 1f),
            bottom = (t + cropH).coerceIn(t + MIN_CROP_FRACTION, 1f),
            aspectPreset = preset,
            rotationQuarterTurns = ((rotationQuarterTurns % 4) + 4) % 4
        )
    }

    fun applyAspectPreset(state: QuickPhotoCropState, preset: CropAspectPreset, srcW: Int, srcH: Int): QuickPhotoCropState {
        val cx = (state.left + state.right) * 0.5f
        val cy = (state.top + state.bottom) * 0.5f
        val fitted = fitAspectCrop(preset, srcW, srcH, state.rotationQuarterTurns, cx, cy)
        return state.copy(
            left = fitted.left,
            top = fitted.top,
            right = fitted.right,
            bottom = fitted.bottom,
            aspectPreset = preset
        )
    }

    fun rotateClockwise90(state: QuickPhotoCropState): QuickPhotoCropState {
        val nextTurns = (((state.rotationQuarterTurns + 1) % 4) + 4) % 4
        // Rotating image 90° CW maps normalized point (x, y) -> (1 - y, x)
        val newLeft = (1f - state.bottom).coerceIn(0f, 1f - MIN_CROP_FRACTION)
        val newRight = (1f - state.top).coerceIn(newLeft + MIN_CROP_FRACTION, 1f)
        val newTop = state.left.coerceIn(0f, 1f - MIN_CROP_FRACTION)
        val newBottom = state.right.coerceIn(newTop + MIN_CROP_FRACTION, 1f)
        return state.copy(
            left = newLeft,
            top = newTop,
            right = newRight,
            bottom = newBottom,
            rotationQuarterTurns = nextTurns
        )
    }

    fun toggleFlipHorizontal(state: QuickPhotoCropState): QuickPhotoCropState = state.copy(
        left = (1f - state.right).coerceIn(0f, 1f - MIN_CROP_FRACTION),
        right = (1f - state.left).coerceIn(MIN_CROP_FRACTION, 1f),
        flipHorizontal = !state.flipHorizontal
    )

    fun toggleFlipVertical(state: QuickPhotoCropState): QuickPhotoCropState = state.copy(
        top = (1f - state.bottom).coerceIn(0f, 1f - MIN_CROP_FRACTION),
        bottom = (1f - state.top).coerceIn(MIN_CROP_FRACTION, 1f),
        flipVertical = !state.flipVertical
    )

    /** Minimum zoom scale that guarantees rotated image corners completely fill `(cropW, cropH)`. */
    fun straightenSafeScale(width: Float, height: Float, straightenDegrees: Float): Float {
        val clamped = straightenDegrees.coerceIn(-MAX_STRAIGHTEN_DEGREES, MAX_STRAIGHTEN_DEGREES)
        val rad = Math.toRadians(abs(clamped).toDouble())
        if (rad < 1e-4) return 1f
        val w = width.coerceAtLeast(1f).toDouble()
        val h = height.coerceAtLeast(1f).toDouble()
        val c = cos(rad)
        val s = sin(rad)
        val reqX = (w * c + h * s) / w
        val reqY = (w * s + h * c) / h
        return max(reqX, reqY).toFloat().coerceAtLeast(1f)
    }

    fun dragHandle(
        state: QuickPhotoCropState,
        handle: CropDragHandle,
        dxNorm: Float,
        dyNorm: Float,
        srcW: Int,
        srcH: Int
    ): QuickPhotoCropState {
        if (handle == CropDragHandle.NONE) return state
        if (handle == CropDragHandle.MOVE) {
            val w = state.right - state.left
            val h = state.bottom - state.top
            val nl = (state.left + dxNorm).coerceIn(0f, (1f - w).coerceAtLeast(0f))
            val nt = (state.top + dyNorm).coerceIn(0f, (1f - h).coerceAtLeast(0f))
            return state.copy(left = nl, top = nt, right = (nl + w).coerceAtMost(1f), bottom = (nt + h).coerceAtMost(1f))
        }

        val (rotW, rotH) = rotatedDimensions(srcW, srcH, state.rotationQuarterTurns)
        val imgRatio = rotW.toFloat() / rotH.toFloat().coerceAtLeast(1f)
        val lockedRatio = effectiveTargetRatio(state.aspectPreset, srcW, srcH, state.rotationQuarterTurns)

        var l = state.left
        var t = state.top
        var r = state.right
        var b = state.bottom
        when (handle) {
            CropDragHandle.LEFT -> l = (l + dxNorm).coerceIn(0f, r - MIN_CROP_FRACTION)
            CropDragHandle.RIGHT -> r = (r + dxNorm).coerceIn(l + MIN_CROP_FRACTION, 1f)
            CropDragHandle.TOP -> t = (t + dyNorm).coerceIn(0f, b - MIN_CROP_FRACTION)
            CropDragHandle.BOTTOM -> b = (b + dyNorm).coerceIn(t + MIN_CROP_FRACTION, 1f)
            CropDragHandle.TOP_LEFT -> {
                l = (l + dxNorm).coerceIn(0f, r - MIN_CROP_FRACTION)
                t = (t + dyNorm).coerceIn(0f, b - MIN_CROP_FRACTION)
            }
            CropDragHandle.TOP_RIGHT -> {
                r = (r + dxNorm).coerceIn(l + MIN_CROP_FRACTION, 1f)
                t = (t + dyNorm).coerceIn(0f, b - MIN_CROP_FRACTION)
            }
            CropDragHandle.BOTTOM_LEFT -> {
                l = (l + dxNorm).coerceIn(0f, r - MIN_CROP_FRACTION)
                b = (b + dyNorm).coerceIn(t + MIN_CROP_FRACTION, 1f)
            }
            CropDragHandle.BOTTOM_RIGHT -> {
                r = (r + dxNorm).coerceIn(l + MIN_CROP_FRACTION, 1f)
                b = (b + dyNorm).coerceIn(t + MIN_CROP_FRACTION, 1f)
            }
            CropDragHandle.NONE, CropDragHandle.MOVE -> return state
        }

        if (lockedRatio != null) {
            val normRatio = lockedRatio / imgRatio // wNorm / hNorm
            val anchorLeft = handle == CropDragHandle.RIGHT || handle == CropDragHandle.TOP_RIGHT || handle == CropDragHandle.BOTTOM_RIGHT || handle == CropDragHandle.TOP || handle == CropDragHandle.BOTTOM
            val anchorTop = handle == CropDragHandle.BOTTOM || handle == CropDragHandle.BOTTOM_LEFT || handle == CropDragHandle.BOTTOM_RIGHT || handle == CropDragHandle.LEFT || handle == CropDragHandle.RIGHT

            var w = (r - l).coerceAtLeast(MIN_CROP_FRACTION)
            var h = (b - t).coerceAtLeast(MIN_CROP_FRACTION)
            when (handle) {
                CropDragHandle.LEFT, CropDragHandle.RIGHT -> h = w / normRatio
                CropDragHandle.TOP, CropDragHandle.BOTTOM -> w = h * normRatio
                else -> {
                    val driveByWidth = abs(dxNorm) >= abs(dyNorm)
                    if (driveByWidth) h = w / normRatio else w = h * normRatio
                }
            }
            val maxW = if (anchorLeft) 1f - l else r
            val maxH = if (anchorTop) 1f - t else b
            if (w > maxW) {
                w = maxW
                h = w / normRatio
            }
            if (h > maxH) {
                h = maxH
                w = h * normRatio
            }
            if (w < MIN_CROP_FRACTION) {
                w = MIN_CROP_FRACTION
                h = (w / normRatio).coerceIn(MIN_CROP_FRACTION, maxH)
            }
            if (h < MIN_CROP_FRACTION) {
                h = MIN_CROP_FRACTION
                w = (h * normRatio).coerceIn(MIN_CROP_FRACTION, maxW)
            }
            if (handle == CropDragHandle.TOP || handle == CropDragHandle.BOTTOM) {
                val cx = (state.left + state.right) * 0.5f
                l = (cx - w * 0.5f).coerceIn(0f, (1f - w).coerceAtLeast(0f))
                r = (l + w).coerceAtMost(1f)
                if (handle == CropDragHandle.TOP) t = (b - h).coerceIn(0f, 1f) else b = (t + h).coerceIn(0f, 1f)
            } else if (handle == CropDragHandle.LEFT || handle == CropDragHandle.RIGHT) {
                val cy = (state.top + state.bottom) * 0.5f
                t = (cy - h * 0.5f).coerceIn(0f, (1f - h).coerceAtLeast(0f))
                b = (t + h).coerceAtMost(1f)
                if (handle == CropDragHandle.LEFT) l = (r - w).coerceIn(0f, 1f) else r = (l + w).coerceIn(0f, 1f)
            } else {
                if (anchorLeft) r = (l + w).coerceIn(l + MIN_CROP_FRACTION.coerceAtMost(1f - l), 1f)
                else l = (r - w).coerceIn(0f, (r - MIN_CROP_FRACTION).coerceAtLeast(0f))
                if (anchorTop) b = (t + h).coerceIn(t + MIN_CROP_FRACTION.coerceAtMost(1f - t), 1f)
                else t = (b - h).coerceIn(0f, (b - MIN_CROP_FRACTION).coerceAtLeast(0f))
            }
        }
        return state.copy(
            left = l.coerceIn(0f, 1f),
            top = t.coerceIn(0f, 1f),
            right = r.coerceIn(min(1f, l + 0.001f), 1f),
            bottom = b.coerceIn(min(1f, t + 0.001f), 1f)
        )
    }

    fun computeTargetPixelBounds(state: QuickPhotoCropState, srcW: Int, srcH: Int): PixelCropBounds {
        val (rotW, rotH) = rotatedDimensions(srcW, srcH, state.rotationQuarterTurns)
        val rawLeft = (state.left.coerceIn(0f, 1f) * rotW).roundToInt().coerceIn(0, (rotW - 1).coerceAtLeast(0))
        val rawTop = (state.top.coerceIn(0f, 1f) * rotH).roundToInt().coerceIn(0, (rotH - 1).coerceAtLeast(0))
        val rawRight = (state.right.coerceIn(0f, 1f) * rotW).roundToInt().coerceIn(rawLeft + 1, rotW)
        val rawBottom = (state.bottom.coerceIn(0f, 1f) * rotH).roundToInt().coerceIn(rawTop + 1, rotH)
        val w = (rawRight - rawLeft).coerceIn(1, rotW - rawLeft)
        val h = (rawBottom - rawTop).coerceIn(1, rotH - rawTop)
        return PixelCropBounds(
            left = rawLeft,
            top = rawTop,
            width = w,
            height = h,
            outputWidth = w,
            outputHeight = h
        )
    }
}
