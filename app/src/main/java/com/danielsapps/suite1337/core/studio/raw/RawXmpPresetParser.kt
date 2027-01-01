package com.danielsapps.suite1337.core.studio.raw

import kotlin.math.abs

/**
 * Pure-JVM Adobe Lightroom / Camera Raw `.xmp` color-preset parser supporting:
 * Exposure, Contrast, Highlights/Shadows/Whites/Blacks, Temperature/Tint, Vibrance/Saturation,
 * Dehaze, Clarity, Texture, all 24 8-channel HSL tags, 3-way Color Grading wheels,
 * ToneCurvePV2012 (Master/R/G/B), Vignette, and Lens Distortion.
 */
object RawXmpPresetParser {

    private val ATTR_REGEX = Regex("""crs:([A-Za-z0-9_]+)\s*=\s*"([^"]*)"""")
    private val ELEM_REGEX = Regex("""<crs:([A-Za-z0-9_]+)>([^<]*)</crs:\1>""")
    private val CURVE_BLOCK_REGEX = Regex("""<crs:(ToneCurvePV2012(?:Red|Green|Blue)?)\b[^>]*>(.*?)</crs:\1>""", RegexOption.DOT_MATCHES_ALL)
    private val LI_REGEX = Regex("""<rdf:li>\s*([0-9.\-]+)\s*,\s*([0-9.\-]+)\s*</rdf:li>""")

    fun parseXmp(xmpText: String): RawDevelopParams? {
        if (xmpText.isBlank() || !xmpText.contains("crs:", ignoreCase = true)) return null
        val tags = HashMap<String, String>()
        ATTR_REGEX.findAll(xmpText).forEach { m -> tags[m.groupValues[1]] = m.groupValues[2].trim() }
        ELEM_REGEX.findAll(xmpText).forEach { m -> tags[m.groupValues[1]] = m.groupValues[2].trim() }

        fun flt(name: String, default: Float = 0f): Float =
            tags[name]?.removePrefix("+")?.toFloatOrNull() ?: default

        val channels = LinkedHashMap<HslColorChannel, HslChannelAdjustment>()
        val xmpNames = mapOf(
            HslColorChannel.RED to "Red",
            HslColorChannel.ORANGE to "Orange",
            HslColorChannel.YELLOW to "Yellow",
            HslColorChannel.GREEN to "Green",
            HslColorChannel.AQUA to "Aqua",
            HslColorChannel.BLUE to "Blue",
            HslColorChannel.PURPLE to "Purple",
            HslColorChannel.MAGENTA to "Magenta"
        )
        for ((ch, suffix) in xmpNames) {
            val adj = HslChannelAdjustment(
                hue = flt("HueAdjustment$suffix") / 100f,
                saturation = flt("SaturationAdjustment$suffix") / 100f,
                luminance = flt("LuminanceAdjustment$suffix") / 100f
            ).sanitized()
            if (!adj.isIdentity) channels[ch] = adj
        }

        val wheels = ThreeWayColorGradeParams(
            shadows = ColorWheelGrade(
                hueDeg = flt("ColorGradeShadowHue", flt("SplitToningShadowHue")),
                saturation = flt("ColorGradeShadowSat", flt("SplitToningShadowSaturation")) / 100f,
                luminance = flt("ColorGradeShadowLum") / 100f
            ),
            midtones = ColorWheelGrade(
                hueDeg = flt("ColorGradeMidtoneHue"),
                saturation = flt("ColorGradeMidtoneSat") / 100f,
                luminance = flt("ColorGradeMidtoneLum") / 100f
            ),
            highlights = ColorWheelGrade(
                hueDeg = flt("ColorGradeHighlightHue", flt("SplitToningHighlightHue")),
                saturation = flt("ColorGradeHighlightSat", flt("SplitToningHighlightSaturation")) / 100f,
                luminance = flt("ColorGradeHighlightLum") / 100f
            ),
            balance = flt("ColorGradeBlending", flt("SplitToningBalance")) / 100f,
            blending = (flt("ColorGradeBlending", 50f) / 100f).coerceIn(0f, 1f)
        ).sanitized()

        var masterPts = RgbSplineCurvesParams.DEFAULT_POINTS
        var redPts = RgbSplineCurvesParams.DEFAULT_POINTS
        var greenPts = RgbSplineCurvesParams.DEFAULT_POINTS
        var bluePts = RgbSplineCurvesParams.DEFAULT_POINTS
        CURVE_BLOCK_REGEX.findAll(xmpText).forEach { match ->
            val block = match.groupValues[1]
            val pts = LI_REGEX.findAll(match.groupValues[2]).mapNotNull { li ->
                val x = li.groupValues[1].toFloatOrNull() ?: return@mapNotNull null
                val y = li.groupValues[2].toFloatOrNull() ?: return@mapNotNull null
                val nx = if (x > 1.5f) x / 255f else x
                val ny = if (y > 1.5f) y / 255f else y
                CurveControlPoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
            }.toList()
            if (pts.size >= 2) {
                when (block) {
                    "ToneCurvePV2012" -> masterPts = RgbSplineCurvesParams.sanitizePoints(pts)
                    "ToneCurvePV2012Red" -> redPts = RgbSplineCurvesParams.sanitizePoints(pts)
                    "ToneCurvePV2012Green" -> greenPts = RgbSplineCurvesParams.sanitizePoints(pts)
                    "ToneCurvePV2012Blue" -> bluePts = RgbSplineCurvesParams.sanitizePoints(pts)
                }
            }
        }

        val optics = PresenceAndOpticsParams(
            dehaze = flt("Dehaze") / 100f,
            clarity = flt("Clarity2012", flt("Clarity")) / 100f,
            texture = flt("Texture") / 100f,
            caRedCyan = flt("ChromaticAberrationR") / 100f,
            caBlueYellow = flt("ChromaticAberrationB") / 100f,
            lensDistortion = flt("LensManualDistortionAmount") / 100f,
            lensVignette = flt("PostCropVignetteAmount") / 100f,
            vignetteMidpoint = (flt("PostCropVignetteMidpoint", 50f) / 100f).coerceIn(0.15f, 0.90f)
        ).sanitized()

        val tempRaw = flt("Temperature", 6500f)
        val tempK = if (tempRaw in 2000f..12000f) tempRaw.toInt() else (6500 + (tempRaw * 25f).toInt()).coerceIn(2000, 12000)

        val hl = flt("Highlights2012")
        val sh = flt("Shadows2012")
        val result = RawDevelopParams(
            exposureEv = flt("Exposure2012"),
            wbMode = if (abs(tempK - 6500) > 10 || abs(flt("Tint")) > 0.5f) RawWhiteBalanceMode.CUSTOM else RawWhiteBalanceMode.AS_SHOT,
            tempKelvin = tempK,
            tint = flt("Tint"),
            highlightRecovery = (-hl / 100f).coerceIn(0f, 1f),
            shadowLift = sh / 100f,
            contrast = flt("Contrast2012") / 100f,
            blacks = flt("Blacks2012") / 100f,
            whites = flt("Whites2012") / 100f,
            vibrance = flt("Vibrance") / 100f,
            saturation = flt("Saturation") / 100f,
            grading = LightroomGradingBundle(
                hsl = HslColorMixerParams(channels),
                colorWheels = wheels,
                rgbCurves = RgbSplineCurvesParams(masterPts, redPts, greenPts, bluePts),
                optics = optics
            )
        ).sanitized()

        return result.takeIf { tags.isNotEmpty() || !it.isIdentity }
    }
}
