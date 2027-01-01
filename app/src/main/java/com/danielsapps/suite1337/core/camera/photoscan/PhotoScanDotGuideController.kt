package com.danielsapps.suite1337.core.camera.photoscan

import com.danielsapps.suite1337.core.camera.burst.TilePyramidAligner
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-JVM guided `1 + 4`-dot multi-angle PhotoScan state machine:
 *
 * - **Glare Removal `Off` (Fast 1-Shot Mode):** Immediately transitions `IDLE -> COMPLETE` on base
 *   capture with `fastSingleShotBypassed = true`.
 * - **Glare Removal `On` (4-Dot Multi-Angle Mode):**
 *   1. `onBaseFrameCaptured`: locks `quad0`, baseline pitch/roll, and places 4 target dots at the
 *      bilinear quadrant centers `(0.25, 0.25)`, `(0.75, 0.25)`, `(0.75, 0.75)`, `(0.25, 0.75)`.
 *   2. `onPreviewLumaFrame` / `onTrackingTelemetry`: shifts the 4 dots onto the live preview using
 *      glare-trimmed translation tracking, points a directional arrow toward the nearest uncaptured
 *      dot, guards against excessive tilt (**Keep Phone Level**), motion jitter, and blurry focus,
 *      and triggers auto-capture once the viewfinder center dwells inside a dot for [requiredDwellMs].
 *   3. `onDotFrameCaptured`: marks that dot complete (`✓`), stores its coarse `(dx, dy)` hint for
 *      downstream homography registration, and advances `DOT_1 -> DOT_2 -> DOT_3 -> DOT_4 -> COMPLETE`.
 */
class PhotoScanDotGuideController(
    glareRemovalEnabled: Boolean = true,
    private val requiredDwellMs: Long = DEFAULT_REQUIRED_DWELL_MS,
    private val dotCaptureRadiusNorm: Float = DEFAULT_DOT_RADIUS_NORM,
    private val maxJitterNorm: Float = DEFAULT_MAX_JITTER_NORM,
    private val maxTiltDeltaDeg: Float = DEFAULT_MAX_TILT_DELTA_DEG,
    private val minSharpnessScore: Float = DEFAULT_MIN_SHARPNESS_SCORE,
    private val postDotCooldownMs: Long = DEFAULT_POST_DOT_COOLDOWN_MS
) {
    var glareRemovalEnabled: Boolean = glareRemovalEnabled
        private set

    var stage: PhotoScanGuideStage = PhotoScanGuideStage.IDLE
        private set

    private var baseQuad: DocumentQuad? = null
    private var baseLuma: FloatArray? = null
    private var baseWidth: Int = 0
    private var baseHeight: Int = 0
    private var basePitchDeg: Float = 0f
    private var baseRollDeg: Float = 0f

    private var baseDots: Array<Point2D> = emptyArray()
    private val capturedFlags = BooleanArray(DOT_COUNT)
    private val capturedHints = arrayOfNulls<Pair<Float, Float>>(DOT_COUNT)

    private var prevDxNorm: Float = 0f
    private var prevDyNorm: Float = 0f
    private var hasPrevTelemetry: Boolean = false
    private var dwellDotIndex: Int = -1
    private var dwellStartMs: Long = -1L
    private var awaitingCaptureAck: Boolean = false
    private var cooldownUntilMs: Long = -1L

    fun setGlareRemovalEnabled(enabled: Boolean): PhotoScanGuideUpdate {
        if (glareRemovalEnabled != enabled) {
            glareRemovalEnabled = enabled
            if (stage != PhotoScanGuideStage.IDLE) {
                reset()
            }
        }
        return snapshot()
    }

    fun reset(): PhotoScanGuideUpdate {
        stage = PhotoScanGuideStage.IDLE
        baseQuad = null
        baseLuma = null
        baseWidth = 0
        baseHeight = 0
        basePitchDeg = 0f
        baseRollDeg = 0f
        baseDots = emptyArray()
        capturedFlags.fill(false)
        capturedHints.fill(null)
        prevDxNorm = 0f
        prevDyNorm = 0f
        hasPrevTelemetry = false
        dwellDotIndex = -1
        dwellStartMs = -1L
        awaitingCaptureAck = false
        cooldownUntilMs = -1L
        return snapshot()
    }

    fun capturedHintOffsetsNorm(): List<Pair<Float, Float>> =
        (0 until DOT_COUNT).map { capturedHints[it] ?: (0f to 0f) }

    fun onBaseFrameCaptured(
        baseQuadNorm: DocumentQuad,
        baseLuma: FloatArray? = null,
        width: Int = 0,
        height: Int = 0,
        timestampMs: Long = 0L,
        pitchDeg: Float = 0f,
        rollDeg: Float = 0f
    ): PhotoScanGuideUpdate {
        baseQuad = baseQuadNorm
        this.basePitchDeg = pitchDeg
        this.baseRollDeg = rollDeg
        capturedFlags.fill(false)
        capturedHints.fill(null)
        prevDxNorm = 0f
        prevDyNorm = 0f
        hasPrevTelemetry = false
        dwellDotIndex = -1
        dwellStartMs = -1L
        awaitingCaptureAck = false
        cooldownUntilMs = timestampMs + 180L

        if (!glareRemovalEnabled) {
            this.baseLuma = null
            baseDots = emptyArray()
            stage = PhotoScanGuideStage.COMPLETE
            return PhotoScanGuideUpdate(
                stage = PhotoScanGuideStage.COMPLETE,
                glareRemovalEnabled = false,
                baseQuad = baseQuadNorm,
                fastSingleShotBypassed = true,
                completedDotCount = 0
            )
        }

        if (baseLuma != null && width >= 16 && height >= 16 && baseLuma.size >= width * height) {
            this.baseLuma = baseLuma.copyOf(width * height)
            this.baseWidth = width
            this.baseHeight = height
        } else {
            this.baseLuma = null
            this.baseWidth = 0
            this.baseHeight = 0
        }

        baseDots = computeQuadrantTargetDots(baseQuadNorm)
        stage = PhotoScanGuideStage.BASE_CAPTURED
        return buildUpdate(
            dxNorm = 0f,
            dyNorm = 0f,
            dwellProgress = 0f,
            isTiltExcessive = false,
            tiltDeltaDeg = 0f,
            isBlurry = false,
            isJittering = false,
            triggerDotIndex = null
        )
    }

    /**
     * Tracks live camera translation relative to Frame 0 on a downsampled normalized `[0..1]` luma
     * frame (using trimmed SSD resistant to moving glare hotspots) and feeds [onTrackingTelemetry].
     */
    fun onPreviewLumaFrame(
        liveLuma: FloatArray,
        width: Int,
        height: Int,
        timestampMs: Long,
        pitchDeg: Float,
        rollDeg: Float
    ): PhotoScanGuideUpdate {
        if (stage == PhotoScanGuideStage.IDLE || stage == PhotoScanGuideStage.COMPLETE) {
            return snapshot()
        }
        val ref = baseLuma
        val sharpness = TilePyramidAligner.computeLaplacianSharpness(liveLuma, width, height)
        val (dxNorm, dyNorm) = if (ref != null && width == baseWidth && height == baseHeight && liveLuma.size >= width * height) {
            estimateTrimmedTranslationNorm(ref, liveLuma, width, height, prevDxNorm, prevDyNorm)
        } else {
            prevDxNorm to prevDyNorm
        }
        return onTrackingTelemetry(
            dxNorm = dxNorm,
            dyNorm = dyNorm,
            sharpnessScore = sharpness,
            pitchDeg = pitchDeg,
            rollDeg = rollDeg,
            timestampMs = timestampMs,
            motionJitterNorm = null
        )
    }

    fun onTrackingTelemetry(
        dxNorm: Float,
        dyNorm: Float,
        sharpnessScore: Float,
        pitchDeg: Float,
        rollDeg: Float,
        timestampMs: Long,
        motionJitterNorm: Float? = null
    ): PhotoScanGuideUpdate {
        if (stage == PhotoScanGuideStage.IDLE || stage == PhotoScanGuideStage.COMPLETE || baseDots.isEmpty()) {
            return snapshot()
        }

        if (stage == PhotoScanGuideStage.BASE_CAPTURED) {
            stage = PhotoScanGuideStage.DOT_1
        }

        val tiltDelta = max(abs(pitchDeg - basePitchDeg), abs(rollDeg - baseRollDeg))
        val isTiltExcessive = tiltDelta > maxTiltDeltaDeg
        val jitter = motionJitterNorm ?: if (hasPrevTelemetry) {
            hypot(dxNorm - prevDxNorm, dyNorm - prevDyNorm)
        } else 0f
        val isJittering = jitter > maxJitterNorm
        val isBlurry = sharpnessScore < minSharpnessScore

        prevDxNorm = dxNorm
        prevDyNorm = dyNorm
        hasPrevTelemetry = true

        val liveDots = buildLiveDots(dxNorm, dyNorm)
        val nearest = liveDots.filter { !it.captured }
            .minByOrNull { hypot(it.liveX - CENTER_X, it.liveY - CENTER_Y) }

        if (nearest == null) {
            stage = PhotoScanGuideStage.COMPLETE
            resetDwell()
            return buildUpdate(dxNorm, dyNorm, 0f, isTiltExcessive, tiltDelta, isBlurry, isJittering, null)
        }

        val dist = hypot(nearest.liveX - CENTER_X, nearest.liveY - CENTER_Y)
        val insideDot = dist <= dotCaptureRadiusNorm
        val readyForDwell = !awaitingCaptureAck &&
            timestampMs >= cooldownUntilMs &&
            insideDot &&
            !isTiltExcessive &&
            !isJittering &&
            !isBlurry

        var triggerDot: Int? = null
        val dwellProgress: Float
        if (!readyForDwell) {
            resetDwell()
            dwellProgress = 0f
        } else {
            if (dwellDotIndex != nearest.index || dwellStartMs < 0L) {
                dwellDotIndex = nearest.index
                dwellStartMs = timestampMs
                dwellProgress = 0f
            } else {
                val elapsed = (timestampMs - dwellStartMs).coerceAtLeast(0L)
                dwellProgress = (elapsed.toFloat() / requiredDwellMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                if (elapsed >= requiredDwellMs) {
                    awaitingCaptureAck = true
                    triggerDot = nearest.index
                    resetDwell()
                }
            }
        }

        return buildUpdate(
            dxNorm = dxNorm,
            dyNorm = dyNorm,
            dwellProgress = dwellProgress,
            isTiltExcessive = isTiltExcessive,
            tiltDeltaDeg = tiltDelta,
            isBlurry = isBlurry,
            isJittering = isJittering,
            triggerDotIndex = triggerDot
        )
    }

    fun onDotFrameCaptured(dotIndex: Int, timestampMs: Long): PhotoScanGuideUpdate {
        if (dotIndex !in 0 until DOT_COUNT || baseDots.isEmpty()) return snapshot()
        capturedFlags[dotIndex] = true
        capturedHints[dotIndex] = prevDxNorm to prevDyNorm
        awaitingCaptureAck = false
        cooldownUntilMs = timestampMs + postDotCooldownMs
        resetDwell()

        val done = capturedFlags.count { it }
        stage = when (done) {
            0 -> PhotoScanGuideStage.DOT_1
            1 -> PhotoScanGuideStage.DOT_2
            2 -> PhotoScanGuideStage.DOT_3
            3 -> PhotoScanGuideStage.DOT_4
            else -> PhotoScanGuideStage.COMPLETE
        }
        return buildUpdate(
            dxNorm = prevDxNorm,
            dyNorm = prevDyNorm,
            dwellProgress = 0f,
            isTiltExcessive = false,
            tiltDeltaDeg = 0f,
            isBlurry = false,
            isJittering = false,
            triggerDotIndex = null
        )
    }

    fun onDotCaptureFailed(): PhotoScanGuideUpdate {
        awaitingCaptureAck = false
        resetDwell()
        return buildUpdate(
            dxNorm = prevDxNorm,
            dyNorm = prevDyNorm,
            dwellProgress = 0f,
            isTiltExcessive = false,
            tiltDeltaDeg = 0f,
            isBlurry = false,
            isJittering = false,
            triggerDotIndex = null
        )
    }

    fun snapshot(): PhotoScanGuideUpdate = buildUpdate(
        dxNorm = prevDxNorm,
        dyNorm = prevDyNorm,
        dwellProgress = 0f,
        isTiltExcessive = false,
        tiltDeltaDeg = 0f,
        isBlurry = false,
        isJittering = false,
        triggerDotIndex = null
    )

    private fun resetDwell() {
        dwellDotIndex = -1
        dwellStartMs = -1L
    }

    private fun buildLiveDots(dxNorm: Float, dyNorm: Float): List<PhotoScanTargetDot> =
        baseDots.mapIndexed { idx, pt ->
            PhotoScanTargetDot(
                index = idx,
                baseX = pt.x,
                baseY = pt.y,
                liveX = pt.x + dxNorm,
                liveY = pt.y + dyNorm,
                captured = capturedFlags[idx]
            )
        }

    private fun buildUpdate(
        dxNorm: Float,
        dyNorm: Float,
        dwellProgress: Float,
        isTiltExcessive: Boolean,
        tiltDeltaDeg: Float,
        isBlurry: Boolean,
        isJittering: Boolean,
        triggerDotIndex: Int?
    ): PhotoScanGuideUpdate {
        val liveDots = buildLiveDots(dxNorm, dyNorm)
        val nearest = liveDots.filter { !it.captured }
            .minByOrNull { hypot(it.liveX - CENTER_X, it.liveY - CENTER_Y) }
        return PhotoScanGuideUpdate(
            stage = stage,
            glareRemovalEnabled = glareRemovalEnabled,
            baseQuad = baseQuad,
            dots = liveDots,
            activeDotIndex = nearest?.index,
            arrowDx = if (nearest != null) nearest.liveX - CENTER_X else 0f,
            arrowDy = if (nearest != null) nearest.liveY - CENTER_Y else 0f,
            dwellProgress = dwellProgress,
            isTiltExcessive = isTiltExcessive,
            tiltDeltaDeg = tiltDeltaDeg,
            isBlurry = isBlurry,
            isJittering = isJittering,
            triggerAutoCaptureDotIndex = triggerDotIndex,
            fastSingleShotBypassed = !glareRemovalEnabled && stage == PhotoScanGuideStage.COMPLETE,
            completedDotCount = capturedFlags.count { it }
        )
    }

    companion object {
        const val DOT_COUNT = 4
        const val CENTER_X = 0.5f
        const val CENTER_Y = 0.5f
        const val DEFAULT_REQUIRED_DWELL_MS = 300L
        const val DEFAULT_DOT_RADIUS_NORM = 0.065f
        const val DEFAULT_MAX_JITTER_NORM = 0.014f
        const val DEFAULT_MAX_TILT_DELTA_DEG = 12.0f
        const val DEFAULT_MIN_SHARPNESS_SCORE = 0.0025f
        const val DEFAULT_POST_DOT_COOLDOWN_MS = 350L

        /**
         * Computes 4 target dots inset at the bilinear quadrant centers `(0.25, 0.25)`,
         * `(0.75, 0.25)`, `(0.75, 0.75)`, `(0.25, 0.75)` inside [quad].
         */
        fun computeQuadrantTargetDots(quad: DocumentQuad): Array<Point2D> {
            fun bilerp(u: Float, v: Float): Point2D {
                val topX = quad.topLeft.x + (quad.topRight.x - quad.topLeft.x) * u
                val topY = quad.topLeft.y + (quad.topRight.y - quad.topLeft.y) * u
                val botX = quad.bottomLeft.x + (quad.bottomRight.x - quad.bottomLeft.x) * u
                val botY = quad.bottomLeft.y + (quad.bottomRight.y - quad.bottomLeft.y) * u
                return Point2D(
                    x = (topX + (botX - topX) * v).coerceIn(0.08f, 0.92f),
                    y = (topY + (botY - topY) * v).coerceIn(0.08f, 0.92f)
                )
            }
            return arrayOf(
                bilerp(0.25f, 0.25f),
                bilerp(0.75f, 0.25f),
                bilerp(0.75f, 0.75f),
                bilerp(0.25f, 0.75f)
            )
        }

        /**
         * Robust glare-trimmed coarse-to-fine translation search returning `(dxNorm, dyNorm)` such
         * that a print point at `base(x, y)` appears at `live(x + dx, y + dy)`.
         */
        internal fun estimateTrimmedTranslationNorm(
            base: FloatArray,
            live: FloatArray,
            width: Int,
            height: Int,
            seedDxNorm: Float,
            seedDyNorm: Float
        ): Pair<Float, Float> {
            val seedPxX = (seedDxNorm * width).toInt()
            val seedPxY = (seedDyNorm * height).toInt()
            val maxShiftX = (width * 0.42f).toInt().coerceAtLeast(4)
            val maxShiftY = (height * 0.42f).toInt().coerceAtLeast(4)

            // Coarse pass (step 2) over a broad window around (0,0) and previous shift
            var bestDx = seedPxX.coerceIn(-maxShiftX, maxShiftX)
            var bestDy = seedPxY.coerceIn(-maxShiftY, maxShiftY)
            var bestCost = trimmedSad(base, live, width, height, bestDx, bestDy, sampleStep = 4)

            val radX = min(14, maxShiftX)
            val radY = min(14, maxShiftY)
            for (oy in -radY..radY step 2) {
                val dy = (seedPxY + oy).coerceIn(-maxShiftY, maxShiftY)
                for (ox in -radX..radX step 2) {
                    val dx = (seedPxX + ox).coerceIn(-maxShiftX, maxShiftX)
                    val cost = trimmedSad(base, live, width, height, dx, dy, sampleStep = 4)
                    if (cost < bestCost) {
                        bestCost = cost
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }

            // Fine 1-px polish pass
            val coarseX = bestDx
            val coarseY = bestDy
            for (oy in -2..2) {
                val dy = (coarseY + oy).coerceIn(-maxShiftY, maxShiftY)
                for (ox in -2..2) {
                    val dx = (coarseX + ox).coerceIn(-maxShiftX, maxShiftX)
                    val cost = trimmedSad(base, live, width, height, dx, dy, sampleStep = 2)
                    if (cost < bestCost) {
                        bestCost = cost
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
            return (bestDx.toFloat() / width.toFloat()) to (bestDy.toFloat() / height.toFloat())
        }

        private fun trimmedSad(
            base: FloatArray,
            live: FloatArray,
            width: Int,
            height: Int,
            dx: Int,
            dy: Int,
            sampleStep: Int
        ): Float {
            val x0 = max(2, -dx + 2)
            val x1 = min(width - 2, width - dx - 2)
            val y0 = max(2, -dy + 2)
            val y1 = min(height - 2, height - dy - 2)
            if (x1 - x0 < width / 4 || y1 - y0 < height / 4) return Float.MAX_VALUE

            var sum = 0f
            var cnt = 0
            // Huber-like cap suppresses moving specular glare hotspots while tracking edges cleanly
            val cap = 0.18f
            var y = y0
            while (y < y1) {
                val bRow = y * width
                val lRow = (y + dy) * width
                var x = x0
                while (x < x1) {
                    val bv = base[bRow + x]
                    val lv = live[lRow + x + dx]
                    if (bv < 0.94f && lv < 0.94f) {
                        val diff = abs(lv - bv)
                        sum += if (diff > cap) cap else diff
                        cnt++
                    }
                    x += sampleStep
                }
                y += sampleStep
            }
            return if (cnt >= 16) sum / cnt.toFloat() else Float.MAX_VALUE
        }
    }
}
