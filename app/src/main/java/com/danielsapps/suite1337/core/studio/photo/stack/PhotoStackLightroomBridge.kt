package com.danielsapps.suite1337.core.studio.photo.stack

import com.danielsapps.suite1337.core.studio.raw.HslColorMixerParams
import com.danielsapps.suite1337.core.studio.raw.NamedLocalMask
import com.danielsapps.suite1337.core.studio.raw.PresenceAndOpticsParams
import com.danielsapps.suite1337.core.studio.raw.RawDehazeAndOpticsEngine
import com.danielsapps.suite1337.core.studio.raw.RawLightroomGradingEngine
import com.danielsapps.suite1337.core.studio.raw.RawLocalMaskEngine
import com.danielsapps.suite1337.core.studio.raw.RgbSplineCurvesParams
import com.danielsapps.suite1337.core.studio.raw.ThreeWayColorGradeParams
import kotlin.math.roundToInt

/**
 * Pure-JVM bridge running Lightroom float32 color-grading, curves, dehaze/optics, and composable
 * local-mask engines over ARGB `IntArray` frames used by [PhotoEditStackReplayEngine] and
 * [com.danielsapps.suite1337.core.media.photo.LayerCompositor].
 */
object PhotoStackLightroomBridge {

    fun argbToFloatRgb(pixels: IntArray): FloatArray {
        val out = FloatArray(pixels.size * 3)
        var j = 0
        for (i in pixels.indices) {
            val px = pixels[i]
            out[j++] = ((px ushr 16) and 0xFF) / 255f
            out[j++] = ((px ushr 8) and 0xFF) / 255f
            out[j++] = (px and 0xFF) / 255f
        }
        return out
    }

    fun writeFloatRgbBackPreservingAlpha(srcPixels: IntArray, rgbFloat: FloatArray): IntArray {
        val out = IntArray(srcPixels.size)
        var j = 0
        for (i in srcPixels.indices) {
            val a = srcPixels[i] and (0xFF shl 24)
            val r = (rgbFloat[j++].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            val g = (rgbFloat[j++].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            val b = (rgbFloat[j++].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            out[i] = a or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    fun applyHslMixer(pixels: IntArray, mixer: HslColorMixerParams): IntArray {
        if (mixer.isIdentity) return pixels.copyOf()
        val rgb = argbToFloatRgb(pixels)
        RawLightroomGradingEngine.applyGradingToFloatRgbTile(rgb, pixels.size, mixer, null, null)
        return writeFloatRgbBackPreservingAlpha(pixels, rgb)
    }

    fun applyColorWheels(pixels: IntArray, wheels: ThreeWayColorGradeParams): IntArray {
        if (wheels.isIdentity) return pixels.copyOf()
        val rgb = argbToFloatRgb(pixels)
        RawLightroomGradingEngine.applyGradingToFloatRgbTile(rgb, pixels.size, null, wheels, null)
        return writeFloatRgbBackPreservingAlpha(pixels, rgb)
    }

    fun applyRgbCurves(pixels: IntArray, curves: RgbSplineCurvesParams): IntArray {
        if (curves.isIdentity) return pixels.copyOf()
        val rgb = argbToFloatRgb(pixels)
        val luts = RawLightroomGradingEngine.RgbCurvesLutSet.fromParams(curves)
        RawLightroomGradingEngine.applyGradingToFloatRgbTile(rgb, pixels.size, null, null, luts)
        return writeFloatRgbBackPreservingAlpha(pixels, rgb)
    }

    fun applyDehazeOptics(pixels: IntArray, width: Int, height: Int, optics: PresenceAndOpticsParams): IntArray {
        if (optics.isIdentity) return pixels.copyOf()
        val rgb = argbToFloatRgb(pixels)
        if (optics.hasSpatialPresence) {
            RawDehazeAndOpticsEngine.applyDehazeFloatRgb(rgb, width, height, optics.dehaze)
            RawDehazeAndOpticsEngine.applyClarityAndTextureFloatRgb(rgb, width, height, optics.clarity, optics.texture)
        }
        if (optics.hasOptics) {
            RawDehazeAndOpticsEngine.applyOpticsFloatRgb(rgb, width, height, optics)
        }
        return writeFloatRgbBackPreservingAlpha(pixels, rgb)
    }

    fun applyLocalMasks(pixels: IntArray, width: Int, height: Int, masks: List<NamedLocalMask>): IntArray {
        if (masks.isEmpty()) return pixels.copyOf()
        val rgb = argbToFloatRgb(pixels)
        RawLocalMaskEngine.applyLocalMasksFloatRgb(rgb, width, height, masks)
        return writeFloatRgbBackPreservingAlpha(pixels, rgb)
    }
}
