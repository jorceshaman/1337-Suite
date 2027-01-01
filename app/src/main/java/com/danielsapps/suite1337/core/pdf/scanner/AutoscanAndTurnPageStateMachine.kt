package com.danielsapps.suite1337.core.pdf.scanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 6 specialized capture presets matching Adobe Scan Premium + CamScanner Premium parity.
 */
enum class ScannerCapturePreset {
    DOCUMENT_RECEIPT,
    BOOK_DUAL_PAGE,
    ID_PASSPORT_CARD,
    MULTI_ITEM_COLLAGE,
    WHITEBOARD_SLIDE,
    BUSINESS_CARD_VCF,
    PHOTO_PRINT_GLARE_FREE
}

/**
 * Shutter triggering strategy for live Camera2 document scanning.
 */
enum class ScannerAutoTriggerMode {
    MANUAL,
    HANDS_FREE_AUTOSCAN,
    TURN_PAGE_AUTO_CAPTURE
}

/**
 * Internal phase of [AutoscanAndTurnPageStateMachine].
 */
enum class TurnPagePhase {
    SEEKING_INITIAL_STABILITY,
    COUNTDOWN,
    AWAITING_PAGE_TURN_MOTION,
    MOTION_IN_PROGRESS
}

/**
 * Downsampled motion & focus metrics extracted from a single camera analysis frame.
 */
data class FrameMotionAndSharpness(
    val lumaGrid: FloatArray,
    val interFrameLumaDelta: Float,
    val sharpnessScore: Float
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FrameMotionAndSharpness) return false
        return interFrameLumaDelta == other.interFrameLumaDelta &&
            sharpnessScore == other.sharpnessScore &&
            lumaGrid.contentEquals(other.lumaGrid)
    }

    override fun hashCode(): Int {
        var result = lumaGrid.contentHashCode()
        result = 31 * result + interFrameLumaDelta.hashCode()
        result = 31 * result + sharpnessScore.hashCode()
        return result
    }
}

/**
 * Output of feeding one frame into [AutoscanAndTurnPageStateMachine.onFrame].
 */
data class AutoscanFrameEvaluation(
    val phase: TurnPagePhase,
    val countdownProgress: Float,
    val countdownSecondsRemaining: Float,
    val fireCapture: Boolean,
    val isQuadStable: Boolean,
    val isBlurry: Boolean,
    val captureCount: Int
)

/**
 * Pure-JVM frame-stability & *"Turn Page to Auto Capture"* state machine.
 *
 * - In [ScannerAutoTriggerMode.MANUAL], never fires automatically.
 * - In [ScannerAutoTriggerMode.HANDS_FREE_AUTOSCAN], waits for a valid quad with corner drift
 *   <= [cornerStabilityThresholdNorm], inter-frame luma delta <= [maxStableMotionDelta], and
 *   sharpness >= [minSharpnessScore] for [stabilityDurationMs], then fires.
 * - In [ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE], after firing capture #N, immediately
 *   transitions to [TurnPagePhase.AWAITING_PAGE_TURN_MOTION]. Stationary frames **never** start
 *   a countdown or fire again regardless of elapsed time. Only after observing at least
 *   [minMotionSpikeFrames] frames with `interFrameLumaDelta >= pageTurnMotionSpikeThreshold`
 *   followed by settling below [maxStableMotionDelta] and a fresh full [stabilityDurationMs]
 *   stability window does capture #(N+1) fire.
 */
class AutoscanAndTurnPageStateMachine(
    private val stabilityDurationMs: Long = DEFAULT_STABILITY_DURATION_MS,
    private val cornerStabilityThresholdNorm: Float = DEFAULT_CORNER_DRIFT_NORM,
    private val maxStableMotionDelta: Float = DEFAULT_MAX_STABLE_MOTION,
    private val pageTurnMotionSpikeThreshold: Float = DEFAULT_PAGE_TURN_SPIKE,
    private val minMotionSpikeFrames: Int = DEFAULT_MIN_SPIKE_FRAMES,
    private val minSharpnessScore: Float = DEFAULT_MIN_SHARPNESS
) {
    var mode: ScannerAutoTriggerMode = ScannerAutoTriggerMode.HANDS_FREE_AUTOSCAN
        set(value) {
            if (field != value) {
                field = value
                resetForModeChange()
            }
        }

    var phase: TurnPagePhase = TurnPagePhase.SEEKING_INITIAL_STABILITY
        private set

    var captureCount: Int = 0
        private set

    private var stabilityAnchorQuad: DocumentQuad? = null
    private var stabilityStartMs: Long = -1L
    private var motionSpikeFrameCount: Int = 0
    private var cooldownUntilMs: Long = -1L

    fun reset() {
        phase = TurnPagePhase.SEEKING_INITIAL_STABILITY
        captureCount = 0
        stabilityAnchorQuad = null
        stabilityStartMs = -1L
        motionSpikeFrameCount = 0
        cooldownUntilMs = -1L
    }

    private fun resetForModeChange() {
        phase = TurnPagePhase.SEEKING_INITIAL_STABILITY
        stabilityAnchorQuad = null
        stabilityStartMs = -1L
        motionSpikeFrameCount = 0
        cooldownUntilMs = -1L
    }

    fun onManualCaptureCompleted(timestampMs: Long) {
        captureCount++
        stabilityAnchorQuad = null
        stabilityStartMs = -1L
        motionSpikeFrameCount = 0
        if (mode == ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE) {
            phase = TurnPagePhase.AWAITING_PAGE_TURN_MOTION
        } else {
            phase = TurnPagePhase.SEEKING_INITIAL_STABILITY
            cooldownUntilMs = timestampMs + DEFAULT_POST_CAPTURE_COOLDOWN_MS
        }
    }

    fun onFrame(
        timestampMs: Long,
        detectedQuad: DocumentQuad?,
        quadValid: Boolean,
        interFrameLumaDelta: Float,
        sharpnessScore: Float
    ): AutoscanFrameEvaluation {
        val isBlurry = sharpnessScore < minSharpnessScore
        if (mode == ScannerAutoTriggerMode.MANUAL) {
            return AutoscanFrameEvaluation(
                phase = TurnPagePhase.SEEKING_INITIAL_STABILITY,
                countdownProgress = 0f,
                countdownSecondsRemaining = 0f,
                fireCapture = false,
                isQuadStable = false,
                isBlurry = isBlurry,
                captureCount = captureCount
            )
        }

        if (mode == ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE) {
            if (phase == TurnPagePhase.AWAITING_PAGE_TURN_MOTION) {
                if (interFrameLumaDelta >= pageTurnMotionSpikeThreshold) {
                    motionSpikeFrameCount++
                    if (motionSpikeFrameCount >= minMotionSpikeFrames) {
                        phase = TurnPagePhase.MOTION_IN_PROGRESS
                    }
                } else {
                    motionSpikeFrameCount = 0
                }
                return AutoscanFrameEvaluation(
                    phase = phase,
                    countdownProgress = 0f,
                    countdownSecondsRemaining = 0f,
                    fireCapture = false,
                    isQuadStable = false,
                    isBlurry = isBlurry,
                    captureCount = captureCount
                )
            }
            if (phase == TurnPagePhase.MOTION_IN_PROGRESS) {
                if (interFrameLumaDelta <= maxStableMotionDelta && quadValid && detectedQuad != null && !isBlurry) {
                    // Page turn motion has settled — begin a fresh stability window.
                    phase = TurnPagePhase.COUNTDOWN
                    stabilityAnchorQuad = detectedQuad
                    stabilityStartMs = timestampMs
                    motionSpikeFrameCount = 0
                }
                return AutoscanFrameEvaluation(
                    phase = phase,
                    countdownProgress = 0f,
                    countdownSecondsRemaining = if (phase == TurnPagePhase.COUNTDOWN) {
                        stabilityDurationMs / 1000f
                    } else 0f,
                    fireCapture = false,
                    isQuadStable = phase == TurnPagePhase.COUNTDOWN,
                    isBlurry = isBlurry,
                    captureCount = captureCount
                )
            }
        }

        // Standard hands-free stability countdown (also used after page turn settles)
        if (cooldownUntilMs > 0L && timestampMs < cooldownUntilMs) {
            return AutoscanFrameEvaluation(
                phase = TurnPagePhase.SEEKING_INITIAL_STABILITY,
                countdownProgress = 0f,
                countdownSecondsRemaining = 0f,
                fireCapture = false,
                isQuadStable = false,
                isBlurry = isBlurry,
                captureCount = captureCount
            )
        }

        val frameClearAndStill = quadValid &&
            detectedQuad != null &&
            !isBlurry &&
            interFrameLumaDelta <= maxStableMotionDelta

        if (!frameClearAndStill) {
            phase = TurnPagePhase.SEEKING_INITIAL_STABILITY
            stabilityAnchorQuad = null
            stabilityStartMs = -1L
            return AutoscanFrameEvaluation(
                phase = phase,
                countdownProgress = 0f,
                countdownSecondsRemaining = 0f,
                fireCapture = false,
                isQuadStable = false,
                isBlurry = isBlurry,
                captureCount = captureCount
            )
        }

        val anchor = stabilityAnchorQuad
        val withinDrift = anchor != null &&
            maxCornerDistance(anchor, detectedQuad) <= cornerStabilityThresholdNorm

        if (!withinDrift || stabilityStartMs < 0L) {
            stabilityAnchorQuad = detectedQuad
            stabilityStartMs = timestampMs
            phase = TurnPagePhase.COUNTDOWN
            return AutoscanFrameEvaluation(
                phase = phase,
                countdownProgress = 0f,
                countdownSecondsRemaining = stabilityDurationMs / 1000f,
                fireCapture = false,
                isQuadStable = true,
                isBlurry = false,
                captureCount = captureCount
            )
        }

        val elapsed = (timestampMs - stabilityStartMs).coerceAtLeast(0L)
        val progress = (elapsed.toFloat() / stabilityDurationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
        val remainingSec = ((stabilityDurationMs - elapsed).coerceAtLeast(0L)) / 1000f

        if (elapsed >= stabilityDurationMs) {
            captureCount++
            stabilityAnchorQuad = null
            stabilityStartMs = -1L
            motionSpikeFrameCount = 0
            if (mode == ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE) {
                phase = TurnPagePhase.AWAITING_PAGE_TURN_MOTION
            } else {
                phase = TurnPagePhase.SEEKING_INITIAL_STABILITY
                cooldownUntilMs = timestampMs + DEFAULT_POST_CAPTURE_COOLDOWN_MS
            }
            return AutoscanFrameEvaluation(
                phase = phase,
                countdownProgress = 1f,
                countdownSecondsRemaining = 0f,
                fireCapture = true,
                isQuadStable = true,
                isBlurry = false,
                captureCount = captureCount
            )
        }

        phase = TurnPagePhase.COUNTDOWN
        return AutoscanFrameEvaluation(
            phase = phase,
            countdownProgress = progress,
            countdownSecondsRemaining = remainingSec,
            fireCapture = false,
            isQuadStable = true,
            isBlurry = false,
            captureCount = captureCount
        )
    }

    companion object {
        const val GRID_SIDE = 64
        const val DEFAULT_STABILITY_DURATION_MS = 900L
        const val DEFAULT_POST_CAPTURE_COOLDOWN_MS = 1_400L
        const val DEFAULT_CORNER_DRIFT_NORM = 0.028f
        const val DEFAULT_MAX_STABLE_MOTION = 0.022f
        const val DEFAULT_PAGE_TURN_SPIKE = 0.085f
        const val DEFAULT_MIN_SPIKE_FRAMES = 2
        const val DEFAULT_MIN_SHARPNESS = 0.012f

        fun maxCornerDistance(a: DocumentQuad, b: DocumentQuad): Float {
            fun d(p: Point2D, q: Point2D): Float = hypot(p.x - q.x, p.y - q.y)
            return max(
                max(d(a.topLeft, b.topLeft), d(a.topRight, b.topRight)),
                max(d(a.bottomRight, b.bottomRight), d(a.bottomLeft, b.bottomLeft))
            )
        }

        /**
         * Downsamples an ARGB frame into a `64x64` normalized `[0f..1f]` luma grid, computing
         * mean absolute inter-frame luma delta against [prevLumaGrid] and normalized Laplacian
         * variance as a motion-blur / focus sharpness metric.
         */
        fun computeDownsampledFrameMetrics(
            argb: IntArray,
            width: Int,
            height: Int,
            prevLumaGrid: FloatArray? = null
        ): FrameMotionAndSharpness {
            val grid = FloatArray(GRID_SIDE * GRID_SIDE)
            if (width <= 0 || height <= 0 || argb.size < width * height) {
                return FrameMotionAndSharpness(grid, 0f, 0f)
            }
            for (gy in 0 until GRID_SIDE) {
                val sy = ((gy.toFloat() / (GRID_SIDE - 1)) * (height - 1)).toInt().coerceIn(0, height - 1)
                val rowOff = sy * width
                val dstOff = gy * GRID_SIDE
                for (gx in 0 until GRID_SIDE) {
                    val sx = ((gx.toFloat() / (GRID_SIDE - 1)) * (width - 1)).toInt().coerceIn(0, width - 1)
                    val px = argb[rowOff + sx]
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    grid[dstOff + gx] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                }
            }
            return computeMetricsFromLumaGrid(grid, prevLumaGrid)
        }

        /**
         * Computes motion delta and sharpness directly from a `64x64` normalized `[0f..1f]` luma
         * grid (used by Camera2 `YUV_420_888` Y-plane analysis without RGB conversion).
         */
        fun computeMetricsFromLumaGrid(
            grid: FloatArray,
            prevLumaGrid: FloatArray?
        ): FrameMotionAndSharpness {
            val count = GRID_SIDE * GRID_SIDE
            val delta = if (prevLumaGrid != null && prevLumaGrid.size == count && grid.size == count) {
                var sum = 0.0
                for (i in 0 until count) {
                    sum += abs(grid[i] - prevLumaGrid[i])
                }
                (sum / count.toDouble()).toFloat()
            } else {
                0f
            }

            // Discrete Laplacian variance on interior samples (focus/sharpness proxy).
            var sumLap = 0.0
            var sumLapSq = 0.0
            var n = 0
            for (y in 1 until GRID_SIDE - 1) {
                val row = y * GRID_SIDE
                for (x in 1 until GRID_SIDE - 1) {
                    val idx = row + x
                    val lap = (
                        grid[idx - 1] + grid[idx + 1] +
                            grid[idx - GRID_SIDE] + grid[idx + GRID_SIDE] -
                            4f * grid[idx]
                        ).toDouble()
                    sumLap += lap
                    sumLapSq += lap * lap
                    n++
                }
            }
            val meanLap = if (n > 0) sumLap / n else 0.0
            val variance = if (n > 0) (sumLapSq / n) - (meanLap * meanLap) else 0.0
            return FrameMotionAndSharpness(
                lumaGrid = grid,
                interFrameLumaDelta = delta,
                sharpnessScore = max(0.0, variance).toFloat()
            )
        }

        fun isQuadReasonableForAutoscan(quad: DocumentQuad): Boolean {
            if (!quad.isConvex()) return false
            val area = quad.area()
            if (area < 0.16 || area > 0.96) return false
            val minEdge = min(
                min(hypot(quad.topRight.x - quad.topLeft.x, quad.topRight.y - quad.topLeft.y),
                    hypot(quad.bottomRight.x - quad.topRight.x, quad.bottomRight.y - quad.topRight.y)),
                min(hypot(quad.bottomLeft.x - quad.bottomRight.x, quad.bottomLeft.y - quad.bottomRight.y),
                    hypot(quad.topLeft.x - quad.bottomLeft.x, quad.topLeft.y - quad.bottomLeft.y))
            )
            return minEdge >= 0.18f
        }
    }
}

/**
 * Optional timestamp and project-note badge stamped onto scanned receipts / field documents.
 */
data class ScanTimestampNoteStampConfig(
    val enabled: Boolean = false,
    val includeDate: Boolean = true,
    val includeTime: Boolean = true,
    val projectNoteLabel: String = "",
    val epochMillisOverride: Long? = null
) {
    fun formatStampText(zoneId: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        if (!enabled) return ""
        val epoch = epochMillisOverride ?: System.currentTimeMillis()
        val zdt = Instant.ofEpochMilli(epoch).atZone(zoneId)
        val parts = ArrayList<String>(3)
        if (includeDate) parts += DateTimeFormatter.ofPattern("yyyy-MM-dd", locale).format(zdt)
        if (includeTime) parts += DateTimeFormatter.ofPattern("HH:mm", locale).format(zdt)
        val cleanNote = projectNoteLabel.trim().take(64)
        if (cleanNote.isNotEmpty()) parts += cleanNote
        return parts.joinToString("  •  ")
    }
}

object ScanTimestampStampRenderer {

    /**
     * Returns a new mutable ARGB copy of [source] with a crisp translucent bottom-right
     * timestamp / project-note stamp badge, or returns [source] unchanged when disabled.
     */
    fun applyStampIfEnabled(
        source: Bitmap,
        config: ScanTimestampNoteStampConfig
    ): Bitmap {
        val text = config.formatStampText()
        if (!config.enabled || text.isBlank()) return source
        val out = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
        val canvas = Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val textSize = (min(w, h) * 0.024f).coerceIn(14f, 44f)
        val padH = textSize * 0.7f
        val padV = textSize * 0.42f
        val margin = textSize * 0.85f

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            isFakeBoldText = true
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 18, 22, 28)
            style = Paint.Style.FILL
        }
        val maxTextW = (w - margin * 2f - padH * 2f).coerceAtLeast(80f)
        val display = if (textPaint.measureText(text) <= maxTextW) text else {
            val count = textPaint.breakText(text, true, maxTextW - textPaint.measureText("…"), null)
            text.take(count.coerceAtLeast(1)) + "…"
        }
        val textW = textPaint.measureText(display)
        val fm = textPaint.fontMetrics
        val textH = fm.descent - fm.ascent

        val rectRight = w - margin
        val rectBottom = h - margin
        val rectLeft = (rectRight - textW - padH * 2f).coerceAtLeast(margin)
        val rectTop = (rectBottom - textH - padV * 2f).coerceAtLeast(margin)
        val radius = textSize * 0.35f
        canvas.drawRoundRect(RectF(rectLeft, rectTop, rectRight, rectBottom), radius, radius, bgPaint)
        canvas.drawText(display, rectLeft + padH, rectBottom - padV - fm.descent, textPaint)
        return out
    }
}
