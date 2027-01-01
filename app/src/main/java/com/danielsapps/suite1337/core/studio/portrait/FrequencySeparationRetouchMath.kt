package com.danielsapps.suite1337.core.studio.portrait

import com.danielsapps.suite1337.core.studio.photo.stack.PatchMatchAndBlurEngine
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM frequency-separation skin retouch (exact `low + high == original` reconstruction identity),
 * 1-tap PatchMatch blemish heal, under-eye brightener, red-eye/pet-eye fix, iris clarity,
 * catchlights, CIE Lab teeth whitening, and freeze-masked liquify/jaw/smile mesh deformation.
 */
object FrequencySeparationRetouchMath {

    data class FrequencyBands(
        val lowR: FloatArray,
        val lowG: FloatArray,
        val lowB: FloatArray,
        val highR: FloatArray,
        val highG: FloatArray,
        val highB: FloatArray,
        val width: Int,
        val height: Int
    )

    fun decomposeFrequencyBands(
        pixels: IntArray,
        width: Int,
        height: Int,
        sigmaPx: Float = 3.0f
    ): FrequencyBands {
        val count = width * height
        val srcR = FloatArray(count)
        val srcG = FloatArray(count)
        val srcB = FloatArray(count)
        for (i in 0 until count) {
            val c = pixels[i]
            srcR[i] = ((c ushr 16) and 0xFF).toFloat()
            srcG[i] = ((c ushr 8) and 0xFF).toFloat()
            srcB[i] = (c and 0xFF).toFloat()
        }
        val kernel = buildGaussianKernel1D(sigmaPx.coerceIn(0.6f, 12f))
        val lowR = gaussianBlurSeparable(srcR, width, height, kernel)
        val lowG = gaussianBlurSeparable(srcG, width, height, kernel)
        val lowB = gaussianBlurSeparable(srcB, width, height, kernel)
        val highR = FloatArray(count) { srcR[it] - lowR[it] }
        val highG = FloatArray(count) { srcG[it] - lowG[it] }
        val highB = FloatArray(count) { srcB[it] - lowB[it] }
        return FrequencyBands(lowR, lowG, lowB, highR, highG, highB, width, height)
    }

    /**
     * Reconstructs ARGB pixels from [bands]. When `bands.low*` is unmodified and
     * `highPassRetention == 1.0f`, reconstruction matches the original pixels bit-for-bit.
     */
    fun reconstructFrequencyBands(
        bands: FrequencyBands,
        originalPixels: IntArray,
        highPassRetention: Float = 1.0f
    ): IntArray {
        val count = bands.width * bands.height
        val out = IntArray(count)
        val hp = highPassRetention.coerceIn(0f, 1.5f)
        for (i in 0 until count) {
            val a = originalPixels[i] and 0xFF000000.toInt()
            val r = (bands.lowR[i] + bands.highR[i] * hp).roundToInt().coerceIn(0, 255)
            val g = (bands.lowG[i] + bands.highG[i] * hp).roundToInt().coerceIn(0, 255)
            val b = (bands.lowB[i] + bands.highB[i] * hp).roundToInt().coerceIn(0, 255)
            out[i] = a or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    fun applyPortraitRetouch(
        pixels: IntArray,
        width: Int,
        height: Int,
        faces: List<DetectedFace5>,
        params: PortraitRetouchParams
    ): IntArray {
        if (!params.hasPixelEdits || width <= 0 || height <= 0 || pixels.size < width * height) {
            return pixels.copyOf()
        }
        var cur = pixels.copyOf()

        // 1. 1-Tap Blemish Heal via PatchMatch exemplar texture fill
        if (params.blemishTaps.isNotEmpty()) {
            cur = applyBlemishTaps(cur, width, height, params.blemishTaps)
        }

        // 2. Frequency-separation skin smoothing & shine control (keeps high-frequency pores intact)
        if (faces.isNotEmpty() && (params.skinSmoothing > 0.001f || params.shineControl > 0.001f)) {
            cur = applyFrequencySkinAndShine(cur, width, height, faces, params.skinSmoothing, params.shineControl)
        }

        // 3. Under-eye brightener, red-eye/pet-eye fix, iris clarity, catchlights, teeth whitening
        if (faces.isNotEmpty() && (
                params.underEyeBrighten > 0.001f || params.redEyeMode != RedEyeFixMode.OFF ||
                    params.irisClarity > 0.001f || params.eyeCatchlight > 0.001f ||
                    params.teethWhitening > 0.001f
                )
        ) {
            val lab = FloatArray(3)
            for (face in faces) {
                if (params.underEyeBrighten > 0.001f) {
                    applyUnderEyeBrighten(cur, width, height, face.landmarks, params.underEyeBrighten, lab)
                }
                if (params.redEyeMode != RedEyeFixMode.OFF) {
                    applyRedOrPetEyeFix(cur, width, height, face.landmarks, params.redEyeMode)
                }
                if (params.irisClarity > 0.001f) {
                    applyIrisClarity(cur, width, height, face.landmarks, params.irisClarity)
                }
                if (params.eyeCatchlight > 0.001f) {
                    applyEyeCatchlights(cur, width, height, face.landmarks, params.eyeCatchlight)
                }
                if (params.teethWhitening > 0.001f) {
                    applyTeethWhiteningLab(cur, width, height, face.landmarks, params.teethWhitening, lab)
                }
            }
        }

        // 4. Freeze-masked Liquify / Jaw Refine / Smile Lift mesh warp
        if (params.liquifyStrokes.isNotEmpty() ||
            (faces.isNotEmpty() && (params.jawRefine > 0.001f || params.smileLift > 0.001f))
        ) {
            cur = applyFreezeMaskedWarp(cur, width, height, faces, params)
        }
        return cur
    }

    private fun applyBlemishTaps(
        src: IntArray,
        w: Int,
        h: Int,
        taps: List<BlemishTapPoint>
    ): IntArray {
        val mask = BooleanArray(w * h)
        val diag = hypot(w.toFloat(), h.toFloat())
        for (tap in taps) {
            val cx = tap.xNorm.coerceIn(0f, 1f) * (w - 1)
            val cy = tap.yNorm.coerceIn(0f, 1f) * (h - 1)
            val r = (tap.radiusNorm.coerceIn(0.008f, 0.08f) * diag * 0.5f).coerceAtLeast(3f)
            val rSq = r * r
            val x0 = (cx - r).toInt().coerceAtLeast(0)
            val x1 = (cx + r).toInt().coerceAtMost(w - 1)
            val y0 = (cy - r).toInt().coerceAtLeast(0)
            val y1 = (cy + r).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                val dy = y - cy
                val row = y * w
                for (x in x0..x1) {
                    val dx = x - cx
                    if (dx * dx + dy * dy <= rSq) mask[row + x] = true
                }
            }
        }
        return PatchMatchAndBlurEngine.inpaintPatchMatch(src, w, h, mask, maxWorkSide = 256)
    }

    private fun applyFrequencySkinAndShine(
        src: IntArray,
        w: Int,
        h: Int,
        faces: List<DetectedFace5>,
        smoothAmount: Float,
        shineAmount: Float
    ): IntArray {
        val bands = decomposeFrequencyBands(src, w, h, sigmaPx = (min(w, h) * 0.0065f).coerceIn(1.8f, 6.0f))
        val skinMask = buildSkinMask(w, h, faces)
        val extraKernel = buildGaussianKernel1D((min(w, h) * 0.015f).coerceIn(3.0f, 10.0f))
        val smoothLowR = if (smoothAmount > 0.001f) gaussianBlurSeparable(bands.lowR, w, h, extraKernel) else bands.lowR
        val smoothLowG = if (smoothAmount > 0.001f) gaussianBlurSeparable(bands.lowG, w, h, extraKernel) else bands.lowG
        val smoothLowB = if (smoothAmount > 0.001f) gaussianBlurSeparable(bands.lowB, w, h, extraKernel) else bands.lowB

        val modLowR = FloatArray(w * h)
        val modLowG = FloatArray(w * h)
        val modLowB = FloatArray(w * h)
        val s = smoothAmount.coerceIn(0f, 1f)
        val sh = shineAmount.coerceIn(0f, 1f)

        for (i in 0 until w * h) {
            val mask = skinMask[i]
            var lr = bands.lowR[i]
            var lg = bands.lowG[i]
            var lb = bands.lowB[i]
            if (mask > 0.001f && s > 0.001f) {
                val blend = mask * s * 0.85f
                lr = lr * (1f - blend) + smoothLowR[i] * blend
                lg = lg * (1f - blend) + smoothLowG[i] * blend
                lb = lb * (1f - blend) + smoothLowB[i] * blend
            }
            if (mask > 0.001f && sh > 0.001f) {
                val luma = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
                if (luma > 188f) {
                    val excess = ((luma - 188f) / 67f).coerceIn(0f, 1f)
                    val damp = 1f - excess * sh * mask * 0.28f
                    lr *= damp; lg *= damp; lb *= damp
                }
            }
            modLowR[i] = lr; modLowG[i] = lg; modLowB[i] = lb
        }
        return reconstructFrequencyBands(
            FrequencyBands(modLowR, modLowG, modLowB, bands.highR, bands.highG, bands.highB, w, h),
            src,
            highPassRetention = 1.0f
        )
    }

    private fun buildSkinMask(w: Int, h: Int, faces: List<DetectedFace5>): FloatArray {
        val mask = FloatArray(w * h)
        for (face in faces) {
            val lm = face.landmarks
            val cx = face.centerX
            val cy = face.centerY
            val rx = max(face.width * 0.48f, lm.eyeDistance * 0.95f)
            val ry = max(face.height * 0.56f, lm.eyeDistance * 1.25f)
            val cosR = cos(-lm.rollRadians)
            val sinR = sin(-lm.rollRadians)
            val eyeExclR = lm.eyeDistance * 0.24f
            val mouthExclRx = lm.eyeDistance * 0.46f
            val mouthExclRy = lm.eyeDistance * 0.24f

            val x0 = (cx - rx).toInt().coerceAtLeast(0)
            val x1 = (cx + rx).toInt().coerceAtMost(w - 1)
            val y0 = (cy - ry).toInt().coerceAtLeast(0)
            val y1 = (cy + ry).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                val dy = y - cy
                val row = y * w
                for (x in x0..x1) {
                    val dx = x - cx
                    val lx = (dx * cosR - dy * sinR) / rx
                    val ly = (dx * sinR + dy * cosR) / ry
                    val d = hypot(lx, ly)
                    if (d >= 1f) continue
                    var weight = raisedCosine(1f - d)
                    // Exclude eyes and mouth so skin smoothing never softens lashes or lips
                    val dRE = hypot(x - lm.rightEyeX, y - lm.rightEyeY)
                    val dLE = hypot(x - lm.leftEyeX, y - lm.leftEyeY)
                    if (dRE < eyeExclR) weight *= (dRE / eyeExclR).pow(2f)
                    if (dLE < eyeExclR) weight *= (dLE / eyeExclR).pow(2f)
                    val dMx = (x - lm.mouthMidX) / mouthExclRx
                    val dMy = (y - lm.mouthMidY) / mouthExclRy
                    val dM = hypot(dMx, dMy)
                    if (dM < 1f) weight *= dM * dM
                    if (weight > mask[row + x]) mask[row + x] = weight
                }
            }
        }
        return mask
    }

    private fun applyUnderEyeBrighten(
        buf: IntArray, w: Int, h: Int, lm: FaceLandmarks5, amount: Float, lab: FloatArray
    ) {
        val strength = amount.coerceIn(0f, 1f)
        val rX = lm.eyeDistance * 0.28f
        val rY = lm.eyeDistance * 0.14f
        val offY = lm.eyeDistance * 0.22f
        val centers = listOf(lm.rightEyeX to (lm.rightEyeY + offY), lm.leftEyeX to (lm.leftEyeY + offY))
        for ((cx, cy) in centers) {
            val x0 = (cx - rX).toInt().coerceAtLeast(0); val x1 = (cx + rX).toInt().coerceAtMost(w - 1)
            val y0 = (cy - rY).toInt().coerceAtLeast(0); val y1 = (cy + rY).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val d = hypot((x - cx) / rX, (y - cy) / rY)
                    if (d >= 1f) continue
                    val wt = raisedCosine(1f - d) * strength
                    val idx = y * w + x
                    val c = buf[idx]
                    rgbToLab((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, lab)
                    lab[0] = (lab[0] + 11f * wt).coerceAtMost(96f)
                    lab[1] = lab[1] + 1.5f * wt
                    lab[2] = lab[2] + 2.0f * wt
                    buf[idx] = (c and 0xFF000000.toInt()) or (labToRgb(lab[0], lab[1], lab[2]) and 0x00FFFFFF)
                }
            }
        }
    }

    private fun applyRedOrPetEyeFix(
        buf: IntArray, w: Int, h: Int, lm: FaceLandmarks5, mode: RedEyeFixMode
    ) {
        val radius = (lm.eyeDistance * 0.11f).coerceAtLeast(3f)
        val eyes = listOf(lm.rightEyeX to lm.rightEyeY, lm.leftEyeX to lm.leftEyeY)
        for ((cx, cy) in eyes) {
            val x0 = (cx - radius).toInt().coerceAtLeast(0); val x1 = (cx + radius).toInt().coerceAtMost(w - 1)
            val y0 = (cy - radius).toInt().coerceAtLeast(0); val y1 = (cy + radius).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    if (hypot(x - cx, y - cy) > radius) continue
                    val idx = y * w + x
                    val c = buf[idx]
                    val a = c and 0xFF000000.toInt()
                    val r = (c ushr 16) and 0xFF; val g = (c ushr 8) and 0xFF; val b = c and 0xFF
                    val avgGB = (g + b) * 0.5f
                    if (mode == RedEyeFixMode.HUMAN_RED && r > 70 && r > avgGB * 1.48f) {
                        val neu = (avgGB * 0.55f).roundToInt().coerceIn(0, 255)
                        buf[idx] = a or (neu shl 16) or (neu shl 8) or neu
                    } else if (mode == RedEyeFixMode.PET_EYE && (g > 110 || b > 110) && g > r * 1.15f) {
                        val dark = ((r + g + b) * 0.16f).roundToInt().coerceIn(0, 64)
                        buf[idx] = a or (dark shl 16) or (dark shl 8) or dark
                    }
                }
            }
        }
    }

    private fun applyIrisClarity(buf: IntArray, w: Int, h: Int, lm: FaceLandmarks5, amount: Float) {
        val radius = (lm.eyeDistance * 0.14f).coerceAtLeast(3f)
        val gain = 1f + amount.coerceIn(0f, 1f) * 0.55f
        val eyes = listOf(lm.rightEyeX to lm.rightEyeY, lm.leftEyeX to lm.leftEyeY)
        for ((cx, cy) in eyes) {
            val x0 = (cx - radius).toInt().coerceAtLeast(0); val x1 = (cx + radius).toInt().coerceAtMost(w - 1)
            val y0 = (cy - radius).toInt().coerceAtLeast(0); val y1 = (cy + radius).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val d = hypot(x - cx, y - cy)
                    if (d > radius) continue
                    val idx = y * w + x
                    val c = buf[idx]
                    val a = c and 0xFF000000.toInt()
                    val r = (c ushr 16) and 0xFF; val g = (c ushr 8) and 0xFF; val b = c and 0xFF
                    val t = 1f - d / radius
                    val blend = 1f + (gain - 1f) * t
                    val nr = (128f + (r - 128f) * blend).roundToInt().coerceIn(0, 255)
                    val ng = (128f + (g - 128f) * blend).roundToInt().coerceIn(0, 255)
                    val nb = (128f + (b - 128f) * blend).roundToInt().coerceIn(0, 255)
                    buf[idx] = a or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }
    }

    private fun applyEyeCatchlights(buf: IntArray, w: Int, h: Int, lm: FaceLandmarks5, amount: Float) {
        val alpha = amount.coerceIn(0f, 1f) * 0.85f
        val rDot = (lm.eyeDistance * 0.032f).coerceAtLeast(1.2f)
        val offX = -lm.eyeDistance * 0.04f
        val offY = -lm.eyeDistance * 0.04f
        val eyes = listOf(lm.rightEyeX to lm.rightEyeY, lm.leftEyeX to lm.leftEyeY)
        for ((ex, ey) in eyes) {
            val cx = ex + offX; val cy = ey + offY
            val x0 = (cx - rDot).toInt().coerceAtLeast(0); val x1 = (cx + rDot).toInt().coerceAtMost(w - 1)
            val y0 = (cy - rDot).toInt().coerceAtLeast(0); val y1 = (cy + rDot).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val d = hypot(x - cx, y - cy)
                    if (d > rDot) continue
                    val wt = (1f - d / rDot) * alpha
                    val idx = y * w + x
                    val c = buf[idx]
                    val nr = (((c ushr 16) and 0xFF) * (1f - wt) + 255f * wt).roundToInt().coerceIn(0, 255)
                    val ng = (((c ushr 8) and 0xFF) * (1f - wt) + 252f * wt).roundToInt().coerceIn(0, 255)
                    val nb = ((c and 0xFF) * (1f - wt) + 248f * wt).roundToInt().coerceIn(0, 255)
                    buf[idx] = (c and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }
    }

    /**
     * Desaturates positive yellow CIE Lab `b*` inside the mouth ROI while softly lifting `L*`
     * (capped `< 96`) so teeth brighten naturally without turning gray or clipping detail.
     */
    fun applyTeethWhiteningLab(
        buf: IntArray, w: Int, h: Int, lm: FaceLandmarks5, amount: Float, lab: FloatArray = FloatArray(3)
    ) {
        val strength = amount.coerceIn(0f, 1f)
        if (strength <= 0.001f) return
        val rx = max(6f, hypot(lm.leftMouthX - lm.rightMouthX, lm.leftMouthY - lm.rightMouthY) * 0.45f)
        val ry = max(4f, rx * 0.55f)
        val cx = lm.mouthMidX
        val cy = lm.mouthMidY
        val x0 = (cx - rx).toInt().coerceAtLeast(0); val x1 = (cx + rx).toInt().coerceAtMost(w - 1)
        val y0 = (cy - ry).toInt().coerceAtLeast(0); val y1 = (cy + ry).toInt().coerceAtMost(h - 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val d = hypot((x - cx) / rx, (y - cy) / ry)
                if (d >= 1f) continue
                val idx = y * w + x
                val c = buf[idx]
                rgbToLab((c ushr 16) and 0xFF, (c ushr 8) and 0xFF, c and 0xFF, lab)
                // Select bright, low-redness yellowish tooth enamel pixels
                if (lab[0] > 42f && lab[1] < 14f && lab[2] > 2f) {
                    val spatialW = raisedCosine(1f - d)
                    val yellowW = ((lab[2] - 2f) / 14f).coerceIn(0f, 1f)
                    val wt = spatialW * yellowW * strength
                    lab[2] = lab[2] * (1f - 0.80f * wt)
                    lab[0] = (lab[0] + 6.5f * wt).coerceAtMost(96f)
                    buf[idx] = (c and 0xFF000000.toInt()) or (labToRgb(lab[0], lab[1], lab[2]) and 0x00FFFFFF)
                }
            }
        }
    }

    private fun applyFreezeMaskedWarp(
        src: IntArray, w: Int, h: Int, faces: List<DetectedFace5>, params: PortraitRetouchParams
    ): IntArray {
        val freeze = FloatArray(w * h)
        val diag = hypot(w.toFloat(), h.toFloat())
        for (f in params.freezeMaskStrokes) {
            val fx = f.xNorm.coerceIn(0f, 1f) * (w - 1)
            val fy = f.yNorm.coerceIn(0f, 1f) * (h - 1)
            val r = (f.radiusNorm.coerceIn(0.01f, 0.25f) * diag * 0.5f).coerceAtLeast(4f)
            val x0 = (fx - r).toInt().coerceAtLeast(0); val x1 = (fx + r).toInt().coerceAtMost(w - 1)
            val y0 = (fy - r).toInt().coerceAtLeast(0); val y1 = (fy + r).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val d = hypot(x - fx, y - fy) / r
                    if (d < 1f) {
                        val v = if (d <= 0.5f) 1f else raisedCosine(((1f - d) / 0.5f).coerceIn(0f, 1f))
                        val idx = y * w + x
                        if (v > freeze[idx]) freeze[idx] = v
                    }
                }
            }
        }

        val out = IntArray(w * h)
        val jawAmt = params.jawRefine.coerceIn(0f, 1f)
        val smileAmt = params.smileLift.coerceIn(0f, 1f)

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                val mobility = 1f - freeze[idx]
                if (mobility <= 0.001f) {
                    out[idx] = src[idx]
                    continue
                }
                var dispX = 0f
                var dispY = 0f

                for (s in params.liquifyStrokes) {
                    val sx = s.startXNorm * (w - 1); val sy = s.startYNorm * (h - 1)
                    val ex = s.endXNorm * (w - 1); val ey = s.endYNorm * (h - 1)
                    val r = (s.radiusNorm.coerceIn(0.02f, 0.35f) * diag * 0.5f).coerceAtLeast(6f)
                    val d = hypot(x - sx, y - sy)
                    if (d < r) {
                        val fall = (1f - d / r).pow(2f) * s.strength.coerceIn(0f, 1f)
                        dispX += (ex - sx) * fall
                        dispY += (ey - sy) * fall
                    }
                }
                for (face in faces) {
                    val lm = face.landmarks
                    if (jawAmt > 0.001f) {
                        val r = lm.eyeDistance * 0.72f
                        val lJawX = lm.rightMouthX - lm.eyeDistance * 0.38f
                        val rJawX = lm.leftMouthX + lm.eyeDistance * 0.38f
                        val jawY = lm.mouthMidY + lm.eyeDistance * 0.10f
                        val dL = hypot(x - lJawX, y - jawY)
                        if (dL < r) dispX -= (1f - dL / r).pow(2f) * jawAmt * lm.eyeDistance * 0.12f
                        val dR = hypot(x - rJawX, y - jawY)
                        if (dR < r) dispX += (1f - dR / r).pow(2f) * jawAmt * lm.eyeDistance * 0.12f
                    }
                    if (smileAmt > 0.001f) {
                        val r = lm.eyeDistance * 0.36f
                        val d1 = hypot(x - lm.rightMouthX, y - lm.rightMouthY)
                        if (d1 < r) dispY += (1f - d1 / r).pow(2f) * smileAmt * lm.eyeDistance * 0.10f
                        val d2 = hypot(x - lm.leftMouthX, y - lm.leftMouthY)
                        if (d2 < r) dispY += (1f - d2 / r).pow(2f) * smileAmt * lm.eyeDistance * 0.10f
                    }
                }

                val srcX = (x - dispX * mobility).coerceIn(0f, (w - 1).toFloat())
                val srcY = (y - dispY * mobility).coerceIn(0f, (h - 1).toFloat())
                out[idx] = bilinearSample(src, w, h, srcX, srcY)
            }
        }
        return out
    }

    private fun buildGaussianKernel1D(sigma: Float): FloatArray {
        val radius = max(1, ceil(sigma * 2.5f).toInt())
        val k = FloatArray(radius * 2 + 1)
        var sum = 0f
        val invTwoSigmaSq = 1f / (2f * sigma * sigma)
        for (i in -radius..radius) {
            val v = exp(-(i * i) * invTwoSigmaSq)
            k[i + radius] = v; sum += v
        }
        for (i in k.indices) k[i] /= sum
        return k
    }

    private fun gaussianBlurSeparable(src: FloatArray, w: Int, h: Int, kernel: FloatArray): FloatArray {
        val radius = kernel.size / 2
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (k in -radius..radius) {
                    sum += src[row + (x + k).coerceIn(0, w - 1)] * kernel[k + radius]
                }
                tmp[row + x] = sum
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                for (k in -radius..radius) {
                    sum += tmp[(y + k).coerceIn(0, h - 1) * w + x] * kernel[k + radius]
                }
                out[y * w + x] = sum
            }
        }
        return out
    }

    fun bilinearSample(pixels: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
        val x0 = floor(fx).toInt().coerceIn(0, w - 1)
        val y0 = floor(fy).toInt().coerceIn(0, h - 1)
        val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1)
        val tx = fx - x0; val ty = fy - y0
        val p00 = pixels[y0 * w + x0]; val p10 = pixels[y0 * w + x1]
        val p01 = pixels[y1 * w + x0]; val p11 = pixels[y1 * w + x1]
        val a = lerpChannel(p00, p10, p01, p11, 24, tx, ty)
        val r = lerpChannel(p00, p10, p01, p11, 16, tx, ty)
        val g = lerpChannel(p00, p10, p01, p11, 8, tx, ty)
        val b = lerpChannel(p00, p10, p01, p11, 0, tx, ty)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun lerpChannel(p00: Int, p10: Int, p01: Int, p11: Int, shift: Int, tx: Float, ty: Float): Int {
        val c00 = (p00 ushr shift) and 0xFF; val c10 = (p10 ushr shift) and 0xFF
        val c01 = (p01 ushr shift) and 0xFF; val c11 = (p11 ushr shift) and 0xFF
        val top = c00 + (c10 - c00) * tx
        val bot = c01 + (c11 - c01) * tx
        return (top + (bot - top) * ty).roundToInt().coerceIn(0, 255)
    }

    private fun raisedCosine(t: Float): Float = (0.5f - 0.5f * cos(PI_F * t.coerceIn(0f, 1f)))

    fun rgbToLab(r: Int, g: Int, b: Int, out: FloatArray) {
        fun lin(c: Float) = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
        val lr = lin(r / 255f); val lg = lin(g / 255f); val lb = lin(b / 255f)
        val x = (lr * 0.4124564f + lg * 0.3575761f + lb * 0.1804375f) / 0.95047f
        val y = lr * 0.2126729f + lg * 0.7151522f + lb * 0.0721750f
        val z = (lr * 0.0193339f + lg * 0.1191920f + lb * 0.9503041f) / 1.08883f
        fun f(t: Float) = if (t > 0.008856f) t.pow(1f / 3f) else (7.787f * t) + 16f / 116f
        val fx = f(x); val fy = f(y); val fz = f(z)
        out[0] = 116f * fy - 16f
        out[1] = 500f * (fx - fy)
        out[2] = 200f * (fy - fz)
    }

    fun labToRgb(lStar: Float, aStar: Float, bStar: Float): Int {
        val fy = (lStar + 16f) / 116f
        val fx = fy + aStar / 500f
        val fz = fy - bStar / 200f
        fun fInv(t: Float): Float {
            val t3 = t * t * t
            return if (t3 > 0.008856f) t3 else (t - 16f / 116f) / 7.787f
        }
        val x = fInv(fx) * 0.95047f
        val y = fInv(fy)
        val z = fInv(fz) * 1.08883f
        val lr = x * 3.2404542f - y * 1.5371385f - z * 0.4985314f
        val lg = -x * 0.9692660f + y * 1.8760108f + z * 0.0415560f
        val lb = x * 0.0556434f - y * 0.2040259f + z * 1.0572252f
        fun gamma(c: Float): Int {
            val s = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f
            return (s.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        }
        return 0xFF000000.toInt() or (gamma(lr) shl 16) or (gamma(lg) shl 8) or gamma(lb)
    }

    private const val PI_F = 3.14159265f
}
