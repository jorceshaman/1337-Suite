package com.danielsapps.suite1337.core.studio.portrait

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Pure-JVM data models for Portrait 3D Relighting, Optical Depth Lens Bokeh,
 * 2.5D Live Parallax export, YuNet 5-point landmarks, and natural frequency-separation retouch.
 */
data class VirtualLightSource(
    val id: Int,
    /** Normalized horizontal position in `[0f..1f]` (0 = left, 1 = right). */
    val x: Float,
    /** Normalized vertical position in `[0f..1f]` (0 = top, 1 = bottom). */
    val y: Float,
    /** Normalized depth offset in `[0.15f..1.8f]` relative to the image plane (`z = 0..1`). */
    val z: Float = 0.75f,
    /** ARGB sRGB light color (`0xAARRGGBB`, alpha ignored). */
    val colorArgb: Int = 0xFFFFFFFF.toInt(),
    /** Multiplicative radiance intensity in `[0f..3.0f]`. */
    val intensity: Float = 1.0f,
    /** Inverse-square distance attenuation factor (`>= 0f`). */
    val falloff: Float = 1.2f,
    /** Blinn-Phong specular highlight weight in `[0f..1.5f]`. */
    val specularStrength: Float = 0.35f,
    /** Grazing-angle rim illumination multiplier in `[0f..2.0f]`. */
    val rimWeight: Float = 0.45f
)

enum class RelightPreset(@param:StringRes @get:StringRes val labelRes: Int) {
    NONE(R.string.portrait_preset_original),
    STUDIO(R.string.portrait_preset_studio),
    CONTOUR(R.string.portrait_preset_contour),
    STAGE(R.string.portrait_preset_stage),
    NEON_RIM(R.string.portrait_preset_neon_rim),
    GOLDEN_HOUR(R.string.portrait_preset_golden_hour);

    companion object {
        fun defaultLightsFor(preset: RelightPreset): List<VirtualLightSource> = when (preset) {
            NONE -> emptyList()
            STUDIO -> listOf(
                VirtualLightSource(
                    id = 1, x = 0.25f, y = 0.22f, z = 0.85f,
                    colorArgb = 0xFFFFF4E6.toInt(), intensity = 1.15f,
                    falloff = 0.9f, specularStrength = 0.30f, rimWeight = 0.25f
                ),
                VirtualLightSource(
                    id = 2, x = 0.78f, y = 0.38f, z = 0.95f,
                    colorArgb = 0xFFE6F0FF.toInt(), intensity = 0.55f,
                    falloff = 1.1f, specularStrength = 0.15f, rimWeight = 0.35f
                )
            )
            CONTOUR -> listOf(
                VirtualLightSource(
                    id = 1, x = 0.12f, y = 0.32f, z = 0.55f,
                    colorArgb = 0xFFFFEAD1.toInt(), intensity = 1.35f,
                    falloff = 1.4f, specularStrength = 0.42f, rimWeight = 0.75f
                ),
                VirtualLightSource(
                    id = 2, x = 0.88f, y = 0.36f, z = 0.50f,
                    colorArgb = 0xFFD9E9FF.toInt(), intensity = 1.10f,
                    falloff = 1.5f, specularStrength = 0.32f, rimWeight = 0.85f
                )
            )
            STAGE -> listOf(
                VirtualLightSource(
                    id = 1, x = 0.50f, y = 0.14f, z = 0.65f,
                    colorArgb = 0xFFFFF1DC.toInt(), intensity = 1.55f,
                    falloff = 1.8f, specularStrength = 0.48f, rimWeight = 0.90f
                )
            )
            NEON_RIM -> listOf(
                VirtualLightSource(
                    id = 1, x = 0.08f, y = 0.35f, z = 0.42f,
                    colorArgb = 0xFF00E5FF.toInt(), intensity = 1.65f,
                    falloff = 1.2f, specularStrength = 0.55f, rimWeight = 1.45f
                ),
                VirtualLightSource(
                    id = 2, x = 0.92f, y = 0.40f, z = 0.42f,
                    colorArgb = 0xFFFF2EC4.toInt(), intensity = 1.60f,
                    falloff = 1.2f, specularStrength = 0.55f, rimWeight = 1.45f
                )
            )
            GOLDEN_HOUR -> listOf(
                VirtualLightSource(
                    id = 1, x = 0.82f, y = 0.24f, z = 0.58f,
                    colorArgb = 0xFFFFB25E.toInt(), intensity = 1.55f,
                    falloff = 0.85f, specularStrength = 0.40f, rimWeight = 1.20f
                ),
                VirtualLightSource(
                    id = 2, x = 0.20f, y = 0.45f, z = 1.05f,
                    colorArgb = 0xFF9AC5FF.toInt(), intensity = 0.40f,
                    falloff = 1.0f, specularStrength = 0.10f, rimWeight = 0.25f
                )
            )
        }

        fun ambientFillFor(preset: RelightPreset): Float = when (preset) {
            NONE -> 1.0f
            STUDIO -> 0.58f
            CONTOUR -> 0.36f
            STAGE -> 0.28f
            NEON_RIM -> 0.32f
            GOLDEN_HOUR -> 0.48f
        }

        fun backgroundDimFor(preset: RelightPreset): Float = when (preset) {
            NONE -> 0.0f
            STUDIO -> 0.08f
            CONTOUR -> 0.32f
            STAGE -> 0.72f
            NEON_RIM -> 0.48f
            GOLDEN_HOUR -> 0.12f
        }
    }
}

enum class BokehApertureShape(@param:StringRes @get:StringRes val labelRes: Int) {
    CIRCULAR(R.string.portrait_bokeh_shape_circular),
    HEXAGONAL(R.string.portrait_bokeh_shape_hexagonal),
    OCTAGONAL(R.string.portrait_bokeh_shape_octagonal),
    ANAMORPHIC(R.string.portrait_bokeh_shape_anamorphic)
}

data class OpticalBokehParams(
    val enabled: Boolean = false,
    /** Normalized tap-to-focus coordinates `[0f..1f]`. */
    val focusX: Float = 0.5f,
    val focusY: Float = 0.38f,
    /** Target focus depth `[0f..1f]` (0 = far, 1 = near). */
    val focusDepth: Float = 0.78f,
    /** Simulated lens aperture stop in `[1.4f..16f]`. */
    val fStop: Float = 2.8f,
    /** Maximum circle-of-confusion radius as fraction of image shortest edge. */
    val maxBlurFraction: Float = 0.028f,
    /** Specular highlight bloom multiplier `[0f..1f]`. */
    val highlightBloom: Float = 0.35f,
    val apertureShape: BokehApertureShape = BokehApertureShape.CIRCULAR,
    /** Protects crisp subject/hair silhouettes using the portrait matte `[0f..1f]`. */
    val hairProtection: Float = 0.75f
)

enum class ParallaxMotionPreset(@param:StringRes @get:StringRes val labelRes: Int) {
    HORIZONTAL_DRIFT(R.string.portrait_parallax_horizontal),
    VERTICAL_ARC(R.string.portrait_parallax_vertical),
    CIRCULAR_ORBIT(R.string.portrait_parallax_orbit),
    DOLLY_ZOOM(R.string.portrait_parallax_dolly)
}

data class ParallaxExportConfig(
    val motionPreset: ParallaxMotionPreset = ParallaxMotionPreset.HORIZONTAL_DRIFT,
    val durationSec: Float = 3.0f,
    val fps: Int = 30,
    /** Maximum foreground-to-background displacement as fraction of width. */
    val amplitudeFraction: Float = 0.045f,
    val maxLongEdgePx: Int = 1080
)

/**
 * 5-point facial landmarks matching YuNet ordering (image pixel space):
 * right eye (viewer's left), left eye (viewer's right), nose tip, right mouth corner, left mouth corner.
 */
data class FaceLandmarks5(
    val rightEyeX: Float,
    val rightEyeY: Float,
    val leftEyeX: Float,
    val leftEyeY: Float,
    val noseX: Float,
    val noseY: Float,
    val rightMouthX: Float,
    val rightMouthY: Float,
    val leftMouthX: Float,
    val leftMouthY: Float
) {
    val eyeMidX: Float get() = (rightEyeX + leftEyeX) * 0.5f
    val eyeMidY: Float get() = (rightEyeY + leftEyeY) * 0.5f
    val mouthMidX: Float get() = (rightMouthX + leftMouthX) * 0.5f
    val mouthMidY: Float get() = (rightMouthY + leftMouthY) * 0.5f
    val eyeDistance: Float get() = hypot(leftEyeX - rightEyeX, leftEyeY - rightEyeY).coerceAtLeast(1f)
    val rollRadians: Float get() = atan2(leftEyeY - rightEyeY, leftEyeX - rightEyeX)

    fun asPoints(): Array<Pair<Float, Float>> = arrayOf(
        rightEyeX to rightEyeY,
        leftEyeX to leftEyeY,
        noseX to noseY,
        rightMouthX to rightMouthY,
        leftMouthX to leftMouthY
    )

    fun scaled(sx: Float, sy: Float): FaceLandmarks5 = FaceLandmarks5(
        rightEyeX = rightEyeX * sx, rightEyeY = rightEyeY * sy,
        leftEyeX = leftEyeX * sx, leftEyeY = leftEyeY * sy,
        noseX = noseX * sx, noseY = noseY * sy,
        rightMouthX = rightMouthX * sx, rightMouthY = rightMouthY * sy,
        leftMouthX = leftMouthX * sx, leftMouthY = leftMouthY * sy
    )
}

data class DetectedFace5(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val confidence: Float,
    val landmarks: FaceLandmarks5
) {
    val centerX: Float get() = x + width * 0.5f
    val centerY: Float get() = y + height * 0.5f
    val right: Float get() = x + width
    val bottom: Float get() = y + height

    fun scaled(sx: Float, sy: Float): DetectedFace5 = DetectedFace5(
        x = x * sx, y = y * sy, width = width * sx, height = height * sy,
        confidence = confidence, landmarks = landmarks.scaled(sx, sy)
    )
}

data class BlemishTapPoint(
    val xNorm: Float,
    val yNorm: Float,
    val radiusNorm: Float = 0.022f
)

enum class RedEyeFixMode(@param:StringRes @get:StringRes val labelRes: Int) {
    OFF(R.string.portrait_retouch_redeye_off),
    HUMAN_RED(R.string.portrait_retouch_redeye_human),
    PET_EYE(R.string.portrait_retouch_redeye_pet)
}

data class LiquifyWarpStroke(
    val startXNorm: Float,
    val startYNorm: Float,
    val endXNorm: Float,
    val endYNorm: Float,
    val radiusNorm: Float = 0.08f,
    val strength: Float = 0.65f
)

data class FreezeMaskStroke(
    val xNorm: Float,
    val yNorm: Float,
    val radiusNorm: Float = 0.065f
)

data class PortraitRetouchParams(
    /** Pore-preserving low-pass skin smoothing `[0f..1f]`. */
    val skinSmoothing: Float = 0f,
    /** Specular oily shine attenuation on skin highlights `[0f..1f]`. */
    val shineControl: Float = 0f,
    val blemishTaps: List<BlemishTapPoint> = emptyList(),
    /** Under-eye dark-circle Lab luminance & warmth lift `[0f..1f]`. */
    val underEyeBrighten: Float = 0f,
    /** Crisp dual corneal specular catchlight dots `[0f..1f]`. */
    val eyeCatchlight: Float = 0f,
    /** Iris micro-contrast clarity boost `[0f..1f]`. */
    val irisClarity: Float = 0f,
    val redEyeMode: RedEyeFixMode = RedEyeFixMode.OFF,
    /** Natural CIE Lab +b* yellow desaturation on teeth `[0f..1f]`. */
    val teethWhitening: Float = 0f,
    /** Landmark-anchored jawline contour slimming `[0f..1f]`. */
    val jawRefine: Float = 0f,
    /** Landmark-anchored gentle mouth-corner smile lift `[0f..1f]`. */
    val smileLift: Float = 0f,
    val liquifyStrokes: List<LiquifyWarpStroke> = emptyList(),
    val freezeMaskStrokes: List<FreezeMaskStroke> = emptyList(),
    /** Blend strength against cached GFPGAN v1.4 restoration `[0f..1f]`. */
    val gfpganBlend: Float = 0f
) {
    val hasPixelEdits: Boolean
        get() = skinSmoothing > 0.001f || shineControl > 0.001f || blemishTaps.isNotEmpty() ||
            underEyeBrighten > 0.001f || eyeCatchlight > 0.001f || irisClarity > 0.001f ||
            redEyeMode != RedEyeFixMode.OFF || teethWhitening > 0.001f ||
            jawRefine > 0.001f || smileLift > 0.001f || liquifyStrokes.isNotEmpty()
}

data class PortraitEditState(
    val relightPreset: RelightPreset = RelightPreset.NONE,
    val lights: List<VirtualLightSource> = emptyList(),
    val ambientFill: Float = 1.0f,
    val backgroundDim: Float = 0.0f,
    val bokeh: OpticalBokehParams = OpticalBokehParams(),
    val parallax: ParallaxExportConfig = ParallaxExportConfig(),
    val retouch: PortraitRetouchParams = PortraitRetouchParams()
)
