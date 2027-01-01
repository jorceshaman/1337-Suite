package com.danielsapps.suite1337.core.studio.photo.stack

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Serializable as JavaSerializable
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToInt

/**
 * Pure-Kotlin marker annotation matching `@Serializable` semantics with zero extra Gradle deps.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Serializable

enum class StackBrushStrength(val percent: Int, val alphaByte: Int) {
    ERASE_0(0, 0),
    SOFT_25(25, 64),
    HALF_50(50, 128),
    STRONG_75(75, 191),
    FULL_100(100, 255)
}

@Serializable
data class StepBrushMask(
    val width: Int,
    val height: Int,
    val inverted: Boolean = false,
    val compressedAlphaBase64: String
) : JavaSerializable {

    fun decodeAlphaBytes(maxBytes: Int = MAX_DECOMPRESSED_BYTES): ByteArray {
        val expected = width.toLong() * height.toLong()
        if (width <= 0 || height <= 0 || expected <= 0L || expected > maxBytes.toLong()) {
            return ByteArray(0)
        }
        val compressed = runCatching { Base64.getDecoder().decode(compressedAlphaBase64) }
            .getOrNull() ?: return ByteArray(0)
        if (compressed.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream(expected.toInt().coerceAtMost(256 * 1024))
        val buf = ByteArray(8192)
        var total = 0L
        runCatching {
            GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
                while (true) {
                    val n = gzip.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes.toLong()) {
                        return ByteArray(0)
                    }
                    out.write(buf, 0, n)
                }
            }
        }.onFailure { return ByteArray(0) }
        val bytes = out.toByteArray()
        return if (bytes.size == expected.toInt()) bytes else ByteArray(0)
    }

    /** Samples bilinear mask opacity in `[0f, 1f]` at normalized `(nx, ny)`. */
    fun sampleNormalized(alphaBytes: ByteArray, nx: Float, ny: Float): Float {
        if (width <= 0 || height <= 0 || alphaBytes.size < width * height) return 1f
        val x = nx.coerceIn(0f, 1f) * (width - 1).coerceAtLeast(0)
        val y = ny.coerceIn(0f, 1f) * (height - 1).coerceAtLeast(0)
        val x0 = x.toInt().coerceIn(0, width - 1)
        val y0 = y.toInt().coerceIn(0, height - 1)
        val x1 = (x0 + 1).coerceIn(0, width - 1)
        val y1 = (y0 + 1).coerceIn(0, height - 1)
        val fx = x - x0
        val fy = y - y0
        val p00 = alphaBytes[y0 * width + x0].toInt() and 0xFF
        val p10 = alphaBytes[y0 * width + x1].toInt() and 0xFF
        val p01 = alphaBytes[y1 * width + x0].toInt() and 0xFF
        val p11 = alphaBytes[y1 * width + x1].toInt() and 0xFF
        val top = p00 + (p10 - p00) * fx
        val bot = p01 + (p11 - p01) * fx
        val v = ((top + (bot - top) * fy) / 255f).coerceIn(0f, 1f)
        return if (inverted) 1f - v else v
    }

    companion object {
        const val MAX_DECOMPRESSED_BYTES: Int = 16 * 1024 * 1024

        fun encodeAlphaBytes(
            alpha: ByteArray,
            width: Int,
            height: Int,
            inverted: Boolean = false
        ): StepBrushMask {
            require(width > 0 && height > 0 && alpha.size == width * height) {
                "Invalid mask dimensions ${width}x${height} for ${alpha.size} bytes."
            }
            val baos = ByteArrayOutputStream((alpha.size / 4).coerceAtLeast(64))
            GZIPOutputStream(baos).use { gzip -> gzip.write(alpha) }
            val b64 = Base64.getEncoder().encodeToString(baos.toByteArray())
            return StepBrushMask(width, height, inverted, b64)
        }

        fun createUniform(width: Int, height: Int, fillAlphaByte: Int, inverted: Boolean = false): StepBrushMask {
            val safe = fillAlphaByte.coerceIn(0, 255).toByte()
            return encodeAlphaBytes(ByteArray(width * height) { safe }, width, height, inverted)
        }

        fun resampleBytes(src: ByteArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int): ByteArray {
            if (srcW == dstW && srcH == dstH && src.size == srcW * srcH) return src.copyOf()
            if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return ByteArray(0)
            val out = ByteArray(dstW * dstH)
            for (y in 0 until dstH) {
                val sy = (y.toFloat() / (dstH - 1).coerceAtLeast(1)) * (srcH - 1).coerceAtLeast(0)
                val y0 = sy.toInt().coerceIn(0, srcH - 1)
                val y1 = (y0 + 1).coerceIn(0, srcH - 1)
                val fy = sy - y0
                for (x in 0 until dstW) {
                    val sx = (x.toFloat() / (dstW - 1).coerceAtLeast(1)) * (srcW - 1).coerceAtLeast(0)
                    val x0 = sx.toInt().coerceIn(0, srcW - 1)
                    val x1 = (x0 + 1).coerceIn(0, srcW - 1)
                    val fx = sx - x0
                    val p00 = src[y0 * srcW + x0].toInt() and 0xFF
                    val p10 = src[y0 * srcW + x1].toInt() and 0xFF
                    val p01 = src[y1 * srcW + x0].toInt() and 0xFF
                    val p11 = src[y1 * srcW + x1].toInt() and 0xFF
                    val top = p00 + (p10 - p00) * fx
                    val bot = p01 + (p11 - p01) * fx
                    out[y * dstW + x] = (top + (bot - top) * fy).roundToInt().coerceIn(0, 255).toByte()
                }
            }
            return out
        }
    }
}

@Serializable
data class NormPoint(
    val x: Float,
    val y: Float
) : JavaSerializable

@Serializable
data class SelectiveControlPoint(
    val id: String = UUID.randomUUID().toString().take(8),
    val normX: Float,
    val normY: Float,
    val radiusNorm: Float = 0.22f,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val structure: Float = 0f,
    val labTolerance: Float = 34f
) : JavaSerializable

@Serializable
data class HealStroke(
    val points: List<NormPoint>,
    val radiusNorm: Float = 0.035f
) : JavaSerializable

enum class PhotoToolKind {
    TUNE_IMAGE,
    DETAILS,
    WHITE_BALANCE,
    SELECTIVE_UPOINT,
    HEALING,
    PERSPECTIVE,
    EXPAND_CANVAS,
    VIGNETTE,
    LENS_BLUR,
    MOTION_BLUR,
    HDR_SCAPE,
    TONAL_CONTRAST,
    DRAMA,
    GRUNGE,
    VINTAGE,
    GRAINY_FILM,
    RETROLUX,
    NOIR,
    BW_OPTICAL,
    FRAMES,
    DOUBLE_EXPOSURE,
    HSL_MIXER,
    COLOR_WHEELS,
    RGB_CURVES,
    DEHAZE_OPTICS,
    LOCAL_MASKS
}

enum class PerspectiveMode { TILT, ROTATE, SCALE, FREE }
enum class SmartFillMode { SMART_PATCH, MIRROR, WHITE, BLACK }
enum class LensBlurShape { ELLIPTICAL, LINEAR_TILT_SHIFT }
enum class MotionBlurMode { DIRECTIONAL, RADIAL_SPIN, ZOOM_BURST }
enum class HdrScapeStyle { NATURE, PEOPLE, FINE, STRONG }
enum class CreativeLookFamily { DRAMA, GRUNGE, VINTAGE, GRAINY_FILM, RETROLUX, NOIR, BW_OPTICAL }
enum class BwOpticalFilter { NEUTRAL, RED, ORANGE, YELLOW, GREEN, BLUE }
enum class PhotoFrameStyle { CLASSIC_WHITE, DARK_MATTE, POLAROID, FILM_STRIP, TORN_PAPER, VINTAGE_BORDER }
enum class DoubleExposureBlendMode { DEFAULT, LIGHTEN, DARKEN, ADD, SUBTRACT, MULTIPLY, OVERLAY }

@Serializable
sealed interface PhotoToolPayload : JavaSerializable {
    val toolKind: PhotoToolKind

    @Serializable
    data class TuneImage(
        val brightness: Float = 0f,
        val contrast: Float = 0f,
        val saturation: Float = 0f,
        val ambiance: Float = 0f,
        val highlights: Float = 0f,
        val shadows: Float = 0f,
        val warmth: Float = 0f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.TUNE_IMAGE
    }

    @Serializable
    data class Details(
        val structure: Float = 0f,
        val sharpening: Float = 0f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.DETAILS
    }

    @Serializable
    data class WhiteBalance(
        val temperature: Float = 0f,
        val tint: Float = 0f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.WHITE_BALANCE
    }

    @Serializable
    data class SelectiveUPoint(
        val points: List<SelectiveControlPoint> = emptyList()
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.SELECTIVE_UPOINT

        companion object {
            const val MAX_CONTROL_POINTS: Int = 16
        }
    }

    @Serializable
    data class Healing(
        val strokes: List<HealStroke> = emptyList(),
        val useOnnxAiInpaint: Boolean = false
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.HEALING
    }

    @Serializable
    data class Perspective(
        val mode: PerspectiveMode = PerspectiveMode.TILT,
        val tiltX: Float = 0f,
        val tiltY: Float = 0f,
        val rotateDeg: Float = 0f,
        val scaleX: Float = 0f,
        val scaleY: Float = 0f,
        val freeTopLeftX: Float = 0f,
        val freeTopLeftY: Float = 0f,
        val freeTopRightX: Float = 0f,
        val freeTopRightY: Float = 0f,
        val freeBottomRightX: Float = 0f,
        val freeBottomRightY: Float = 0f,
        val freeBottomLeftX: Float = 0f,
        val freeBottomLeftY: Float = 0f,
        val fillMode: SmartFillMode = SmartFillMode.SMART_PATCH
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.PERSPECTIVE
    }

    @Serializable
    data class ExpandCanvas(
        val leftPercent: Float = 0f,
        val topPercent: Float = 0f,
        val rightPercent: Float = 0f,
        val bottomPercent: Float = 0f,
        val fillMode: SmartFillMode = SmartFillMode.SMART_PATCH
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.EXPAND_CANVAS
    }

    @Serializable
    data class Vignette(
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val radius: Float = 0.55f,
        val outerBrightness: Float = -35f,
        val innerBrightness: Float = 0f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.VIGNETTE
    }

    @Serializable
    data class LensBlur(
        val shape: LensBlurShape = LensBlurShape.ELLIPTICAL,
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val radius: Float = 0.28f,
        val transition: Float = 0.25f,
        val angleDeg: Float = 0f,
        val blurStrength: Float = 45f,
        val vignetteStrength: Float = 10f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.LENS_BLUR
    }

    @Serializable
    data class MotionBlur(
        val mode: MotionBlurMode = MotionBlurMode.DIRECTIONAL,
        val strength: Float = 35f,
        val angleDeg: Float = 0f,
        val centerX: Float = 0.5f,
        val centerY: Float = 0.5f,
        val clearCenterRadius: Float = 0.18f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.MOTION_BLUR
    }

    @Serializable
    data class HdrScape(
        val style: HdrScapeStyle = HdrScapeStyle.NATURE,
        val filterStrength: Float = 40f,
        val brightness: Float = 0f,
        val saturation: Float = 10f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.HDR_SCAPE
    }

    @Serializable
    data class TonalContrast(
        val highTones: Float = 20f,
        val midTones: Float = 30f,
        val lowTones: Float = 15f,
        val protectShadows: Float = 25f,
        val protectHighlights: Float = 25f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.TONAL_CONTRAST
    }

    @Serializable
    data class CreativeLook(
        val family: CreativeLookFamily,
        val styleIndex: Int = 0,
        val filterStrength: Float = 50f,
        val brightness: Float = 0f,
        val contrast: Float = 0f,
        val saturation: Float = 0f,
        val grain: Float = 0f,
        val vignette: Float = 0f,
        val warmth: Float = 0f,
        val lightLeak: Float = 0f,
        val scratches: Float = 0f,
        val bwFilter: BwOpticalFilter = BwOpticalFilter.NEUTRAL
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind
            get() = when (family) {
                CreativeLookFamily.DRAMA -> PhotoToolKind.DRAMA
                CreativeLookFamily.GRUNGE -> PhotoToolKind.GRUNGE
                CreativeLookFamily.VINTAGE -> PhotoToolKind.VINTAGE
                CreativeLookFamily.GRAINY_FILM -> PhotoToolKind.GRAINY_FILM
                CreativeLookFamily.RETROLUX -> PhotoToolKind.RETROLUX
                CreativeLookFamily.NOIR -> PhotoToolKind.NOIR
                CreativeLookFamily.BW_OPTICAL -> PhotoToolKind.BW_OPTICAL
            }
    }

    @Serializable
    data class FrameBorder(
        val style: PhotoFrameStyle = PhotoFrameStyle.CLASSIC_WHITE,
        val widthPercent: Float = 6f,
        val variation: Int = 0
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.FRAMES
    }

    @Serializable
    data class DoubleExposure(
        val overlayUri: String = "",
        val blendMode: DoubleExposureBlendMode = DoubleExposureBlendMode.OVERLAY,
        val opacity: Float = 65f,
        val offsetX: Float = 0f,
        val offsetY: Float = 0f,
        val scale: Float = 1f,
        val rotationDeg: Float = 0f
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.DOUBLE_EXPOSURE
    }

    @Serializable
    data class HslMixer(
        val mixer: com.danielsapps.suite1337.core.studio.raw.HslColorMixerParams =
            com.danielsapps.suite1337.core.studio.raw.HslColorMixerParams()
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.HSL_MIXER
    }

    @Serializable
    data class ColorWheels(
        val wheels: com.danielsapps.suite1337.core.studio.raw.ThreeWayColorGradeParams =
            com.danielsapps.suite1337.core.studio.raw.ThreeWayColorGradeParams()
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.COLOR_WHEELS
    }

    @Serializable
    data class RgbCurves(
        val curves: com.danielsapps.suite1337.core.studio.raw.RgbSplineCurvesParams =
            com.danielsapps.suite1337.core.studio.raw.RgbSplineCurvesParams()
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.RGB_CURVES
    }

    @Serializable
    data class DehazeOptics(
        val optics: com.danielsapps.suite1337.core.studio.raw.PresenceAndOpticsParams =
            com.danielsapps.suite1337.core.studio.raw.PresenceAndOpticsParams()
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.DEHAZE_OPTICS
    }

    @Serializable
    data class LocalMasks(
        val masks: List<com.danielsapps.suite1337.core.studio.raw.NamedLocalMask> = emptyList()
    ) : PhotoToolPayload {
        override val toolKind: PhotoToolKind get() = PhotoToolKind.LOCAL_MASKS
    }
}

@Serializable
data class PhotoEditStep(
    val stepId: String = UUID.randomUUID().toString().take(12),
    val enabled: Boolean = true,
    val toolPayload: PhotoToolPayload,
    val opacity: Float = 1f,
    val stepBrushMask: StepBrushMask? = null
) : JavaSerializable

@Serializable
data class PhotoEditStack(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val steps: List<PhotoEditStep> = emptyList()
) : JavaSerializable {

    fun appendStep(step: PhotoEditStep): PhotoEditStack =
        copy(steps = steps + step)

    fun insertStepAt(index: Int, step: PhotoEditStep): PhotoEditStack {
        val safe = index.coerceIn(0, steps.size)
        val next = steps.toMutableList().apply { add(safe, step) }
        return copy(steps = next)
    }

    fun updateStep(stepId: String, transform: (PhotoEditStep) -> PhotoEditStep): PhotoEditStack =
        copy(steps = steps.map { if (it.stepId == stepId) transform(it) else it })

    fun toggleStepEnabled(stepId: String): PhotoEditStack =
        updateStep(stepId) { it.copy(enabled = !it.enabled) }

    fun deleteStep(stepId: String): PhotoEditStack =
        copy(steps = steps.filterNot { it.stepId == stepId })

    fun moveStep(fromIndex: Int, toIndex: Int): PhotoEditStack {
        if (fromIndex !in steps.indices || toIndex !in steps.indices || fromIndex == toIndex) return this
        val next = steps.toMutableList()
        val item = next.removeAt(fromIndex)
        next.add(toIndex, item)
        return copy(steps = next)
    }

    fun setStepBrushMask(stepId: String, mask: StepBrushMask?): PhotoEditStack =
        updateStep(stepId) { it.copy(stepBrushMask = mask) }

    /**
     * Strips image-specific brush bitmaps, healing strokes, and bound double-exposure URIs so
     * recipes export cleanly as portable Look presets / QR payloads.
     */
    fun stripImageSpecificMasks(): PhotoEditStack = copy(
        steps = steps.mapNotNull { step ->
            when (val p = step.toolPayload) {
                is PhotoToolPayload.Healing -> null
                is PhotoToolPayload.DoubleExposure -> if (p.overlayUri.isNotBlank()) null else step.copy(stepBrushMask = null)
                is PhotoToolPayload.SelectiveUPoint -> step.copy(stepBrushMask = null)
                is PhotoToolPayload.LocalMasks -> {
                    val kept = p.masks.mapNotNull { m ->
                        val nonAi = m.components.filterNot { it.isAiRaster }
                        if (nonAi.isEmpty()) null else m.copy(components = nonAi)
                    }
                    if (kept.isEmpty()) null else step.copy(toolPayload = PhotoToolPayload.LocalMasks(kept), stepBrushMask = null)
                }
                else -> step.copy(stepBrushMask = null)
            }
        }
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1

        fun defaultPayloadFor(kind: PhotoToolKind): PhotoToolPayload = when (kind) {
            PhotoToolKind.TUNE_IMAGE -> PhotoToolPayload.TuneImage()
            PhotoToolKind.DETAILS -> PhotoToolPayload.Details(structure = 18f, sharpening = 12f)
            PhotoToolKind.WHITE_BALANCE -> PhotoToolPayload.WhiteBalance()
            PhotoToolKind.SELECTIVE_UPOINT -> PhotoToolPayload.SelectiveUPoint()
            PhotoToolKind.HEALING -> PhotoToolPayload.Healing()
            PhotoToolKind.PERSPECTIVE -> PhotoToolPayload.Perspective()
            PhotoToolKind.EXPAND_CANVAS -> PhotoToolPayload.ExpandCanvas(leftPercent = 8f, topPercent = 8f, rightPercent = 8f, bottomPercent = 8f)
            PhotoToolKind.VIGNETTE -> PhotoToolPayload.Vignette()
            PhotoToolKind.LENS_BLUR -> PhotoToolPayload.LensBlur()
            PhotoToolKind.MOTION_BLUR -> PhotoToolPayload.MotionBlur()
            PhotoToolKind.HDR_SCAPE -> PhotoToolPayload.HdrScape()
            PhotoToolKind.TONAL_CONTRAST -> PhotoToolPayload.TonalContrast()
            PhotoToolKind.DRAMA -> PhotoToolPayload.CreativeLook(CreativeLookFamily.DRAMA, filterStrength = 50f, saturation = -20f)
            PhotoToolKind.GRUNGE -> PhotoToolPayload.CreativeLook(CreativeLookFamily.GRUNGE, filterStrength = 45f, contrast = 15f, grain = 25f, vignette = 20f)
            PhotoToolKind.VINTAGE -> PhotoToolPayload.CreativeLook(CreativeLookFamily.VINTAGE, filterStrength = 55f, warmth = 25f, saturation = -15f, vignette = 25f)
            PhotoToolKind.GRAINY_FILM -> PhotoToolPayload.CreativeLook(CreativeLookFamily.GRAINY_FILM, filterStrength = 50f, grain = 35f, contrast = 10f)
            PhotoToolKind.RETROLUX -> PhotoToolPayload.CreativeLook(CreativeLookFamily.RETROLUX, filterStrength = 55f, lightLeak = 35f, scratches = 15f, vignette = 20f, contrast = 15f)
            PhotoToolKind.NOIR -> PhotoToolPayload.CreativeLook(CreativeLookFamily.NOIR, filterStrength = 60f, contrast = 30f, grain = 20f, vignette = 30f)
            PhotoToolKind.BW_OPTICAL -> PhotoToolPayload.CreativeLook(CreativeLookFamily.BW_OPTICAL, filterStrength = 100f, contrast = 15f, bwFilter = BwOpticalFilter.NEUTRAL)
            PhotoToolKind.FRAMES -> PhotoToolPayload.FrameBorder()
            PhotoToolKind.DOUBLE_EXPOSURE -> PhotoToolPayload.DoubleExposure()
            PhotoToolKind.HSL_MIXER -> PhotoToolPayload.HslMixer()
            PhotoToolKind.COLOR_WHEELS -> PhotoToolPayload.ColorWheels()
            PhotoToolKind.RGB_CURVES -> PhotoToolPayload.RgbCurves()
            PhotoToolKind.DEHAZE_OPTICS -> PhotoToolPayload.DehazeOptics()
            PhotoToolKind.LOCAL_MASKS -> PhotoToolPayload.LocalMasks()
        }
    }
}

@Serializable
data class PhotoStackSidecarDocument(
    val schemaVersion: Int = 1,
    val sourceFileName: String = "",
    val updatedAtMs: Long = 0L,
    val stack: PhotoEditStack
) : JavaSerializable

@Serializable
data class PhotoLookRecipe(
    val id: String = UUID.randomUUID().toString().take(12),
    val name: String,
    val createdAtMs: Long = 0L,
    val isBuiltIn: Boolean = false,
    val stack: PhotoEditStack
) : JavaSerializable
