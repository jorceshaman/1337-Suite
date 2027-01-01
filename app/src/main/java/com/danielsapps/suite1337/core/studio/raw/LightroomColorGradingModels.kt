package com.danielsapps.suite1337.core.studio.raw

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.abs

enum class HslColorChannel(
    val centerHueDeg: Float,
    val swatchArgb: Int,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    RED(0f, 0xFFE53935.toInt(), R.string.lr_hsl_red),
    ORANGE(30f, 0xFFFB8C00.toInt(), R.string.lr_hsl_orange),
    YELLOW(60f, 0xFFFDD835.toInt(), R.string.lr_hsl_yellow),
    GREEN(120f, 0xFF43A047.toInt(), R.string.lr_hsl_green),
    AQUA(180f, 0xFF00ACC1.toInt(), R.string.lr_hsl_aqua),
    BLUE(240f, 0xFF1E88E5.toInt(), R.string.lr_hsl_blue),
    PURPLE(275f, 0xFF8E24AA.toInt(), R.string.lr_hsl_purple),
    MAGENTA(315f, 0xFFD81B60.toInt(), R.string.lr_hsl_magenta)
}

data class HslChannelAdjustment(
    val hue: Float = 0f,
    val saturation: Float = 0f,
    val luminance: Float = 0f
) {
    val isIdentity: Boolean
        get() = abs(hue) < 0.005f && abs(saturation) < 0.005f && abs(luminance) < 0.005f

    fun sanitized(): HslChannelAdjustment = copy(
        hue = hue.coerceIn(-1f, 1f),
        saturation = saturation.coerceIn(-1f, 1f),
        luminance = luminance.coerceIn(-1f, 1f)
    )
}

data class PointColorShift(
    val targetHueDeg: Float = 0f,
    val targetSat: Float = 0.5f,
    val targetLum: Float = 0.5f,
    val hueRangeDeg: Float = 30f,
    val hueShift: Float = 0f,
    val satShift: Float = 0f,
    val lumShift: Float = 0f,
    val enabled: Boolean = false
) {
    val isIdentity: Boolean
        get() = !enabled || (abs(hueShift) < 0.005f && abs(satShift) < 0.005f && abs(lumShift) < 0.005f)

    fun sanitized(): PointColorShift = copy(
        targetHueDeg = ((targetHueDeg % 360f) + 360f) % 360f,
        targetSat = targetSat.coerceIn(0f, 1f),
        targetLum = targetLum.coerceIn(0f, 1f),
        hueRangeDeg = hueRangeDeg.coerceIn(8f, 90f),
        hueShift = hueShift.coerceIn(-1f, 1f),
        satShift = satShift.coerceIn(-1f, 1f),
        lumShift = lumShift.coerceIn(-1f, 1f)
    )
}

data class HslColorMixerParams(
    val channels: Map<HslColorChannel, HslChannelAdjustment> = emptyMap(),
    val pointColor: PointColorShift? = null
) {
    val isIdentity: Boolean
        get() = channels.values.all { it.isIdentity } && (pointColor == null || pointColor.isIdentity)

    fun adjustmentFor(channel: HslColorChannel): HslChannelAdjustment =
        channels[channel] ?: HslChannelAdjustment()

    fun withChannel(channel: HslColorChannel, adj: HslChannelAdjustment): HslColorMixerParams {
        val next = channels.toMutableMap()
        val s = adj.sanitized()
        if (s.isIdentity) next.remove(channel) else next[channel] = s
        return copy(channels = next)
    }

    fun sanitized(): HslColorMixerParams = copy(
        channels = channels.mapValues { it.value.sanitized() }.filterValues { !it.isIdentity },
        pointColor = pointColor?.sanitized()
    )
}

data class ColorWheelGrade(
    val hueDeg: Float = 0f,
    val saturation: Float = 0f,
    val luminance: Float = 0f
) {
    val isIdentity: Boolean
        get() = saturation < 0.005f && abs(luminance) < 0.005f

    fun sanitized(): ColorWheelGrade = copy(
        hueDeg = ((hueDeg % 360f) + 360f) % 360f,
        saturation = saturation.coerceIn(0f, 1f),
        luminance = luminance.coerceIn(-1f, 1f)
    )
}

data class ThreeWayColorGradeParams(
    val shadows: ColorWheelGrade = ColorWheelGrade(),
    val midtones: ColorWheelGrade = ColorWheelGrade(),
    val highlights: ColorWheelGrade = ColorWheelGrade(),
    val balance: Float = 0f,
    val blending: Float = 0.5f
) {
    val isIdentity: Boolean
        get() = shadows.isIdentity && midtones.isIdentity && highlights.isIdentity

    fun sanitized(): ThreeWayColorGradeParams = copy(
        shadows = shadows.sanitized(),
        midtones = midtones.sanitized(),
        highlights = highlights.sanitized(),
        balance = balance.coerceIn(-1f, 1f),
        blending = blending.coerceIn(0f, 1f)
    )
}

data class CurveControlPoint(val x: Float, val y: Float)

enum class RgbCurveChannel(@param:StringRes @get:StringRes val labelRes: Int) {
    MASTER(R.string.lr_curve_master),
    RED(R.string.lr_curve_red),
    GREEN(R.string.lr_curve_green),
    BLUE(R.string.lr_curve_blue)
}

data class RgbSplineCurvesParams(
    val master: List<CurveControlPoint> = DEFAULT_POINTS,
    val red: List<CurveControlPoint> = DEFAULT_POINTS,
    val green: List<CurveControlPoint> = DEFAULT_POINTS,
    val blue: List<CurveControlPoint> = DEFAULT_POINTS
) {
    val isIdentity: Boolean
        get() = isDefault(master) && isDefault(red) && isDefault(green) && isDefault(blue)

    fun pointsFor(channel: RgbCurveChannel): List<CurveControlPoint> = when (channel) {
        RgbCurveChannel.MASTER -> master
        RgbCurveChannel.RED -> red
        RgbCurveChannel.GREEN -> green
        RgbCurveChannel.BLUE -> blue
    }

    fun withChannel(channel: RgbCurveChannel, pts: List<CurveControlPoint>): RgbSplineCurvesParams {
        val clean = sanitizePoints(pts)
        return when (channel) {
            RgbCurveChannel.MASTER -> copy(master = clean)
            RgbCurveChannel.RED -> copy(red = clean)
            RgbCurveChannel.GREEN -> copy(green = clean)
            RgbCurveChannel.BLUE -> copy(blue = clean)
        }
    }

    fun sanitized(): RgbSplineCurvesParams = copy(
        master = sanitizePoints(master),
        red = sanitizePoints(red),
        green = sanitizePoints(green),
        blue = sanitizePoints(blue)
    )

    companion object {
        val DEFAULT_POINTS: List<CurveControlPoint> = listOf(
            CurveControlPoint(0f, 0f),
            CurveControlPoint(0.25f, 0.25f),
            CurveControlPoint(0.50f, 0.50f),
            CurveControlPoint(0.75f, 0.75f),
            CurveControlPoint(1f, 1f)
        )

        fun isDefault(pts: List<CurveControlPoint>): Boolean {
            if (pts.isEmpty()) return true
            return pts.all { abs(it.y - it.x) < 0.005f }
        }

        fun sanitizePoints(pts: List<CurveControlPoint>): List<CurveControlPoint> {
            if (pts.size < 2) return DEFAULT_POINTS
            val sorted = pts.map {
                CurveControlPoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f))
            }.sortedBy { it.x }.toMutableList()
            val out = mutableListOf(sorted.first())
            for (i in 1 until sorted.size) {
                val p = sorted[i]
                if (p.x - out.last().x > 0.01f) {
                    out += p
                } else {
                    out[out.lastIndex] = CurveControlPoint(out.last().x, p.y)
                }
            }
            return if (out.size >= 2) out else DEFAULT_POINTS
        }
    }
}

data class PresenceAndOpticsParams(
    val dehaze: Float = 0f,
    val clarity: Float = 0f,
    val texture: Float = 0f,
    val caRedCyan: Float = 0f,
    val caBlueYellow: Float = 0f,
    val lensDistortion: Float = 0f,
    val lensVignette: Float = 0f,
    val vignetteMidpoint: Float = 0.5f
) {
    val hasSpatialPresence: Boolean
        get() = abs(dehaze) > 0.005f || abs(clarity) > 0.005f || abs(texture) > 0.005f

    val hasOptics: Boolean
        get() = abs(caRedCyan) > 0.005f || abs(caBlueYellow) > 0.005f ||
            abs(lensDistortion) > 0.005f || abs(lensVignette) > 0.005f

    val isIdentity: Boolean get() = !hasSpatialPresence && !hasOptics

    fun sanitized(): PresenceAndOpticsParams = copy(
        dehaze = dehaze.coerceIn(-1f, 1f),
        clarity = clarity.coerceIn(-1f, 1f),
        texture = texture.coerceIn(-1f, 1f),
        caRedCyan = caRedCyan.coerceIn(-1f, 1f),
        caBlueYellow = caBlueYellow.coerceIn(-1f, 1f),
        lensDistortion = lensDistortion.coerceIn(-1f, 1f),
        lensVignette = lensVignette.coerceIn(-1f, 1f),
        vignetteMidpoint = vignetteMidpoint.coerceIn(0.15f, 0.90f)
    )
}

enum class LocalMaskSourceKind(@param:StringRes @get:StringRes val labelRes: Int) {
    AI_SUBJECT(R.string.lr_mask_ai_subject),
    AI_SKY_BACKGROUND(R.string.lr_mask_ai_sky),
    TAP_SELECT_OBJECT(R.string.lr_mask_tap_select),
    LINEAR_GRADIENT(R.string.lr_mask_linear),
    RADIAL_GRADIENT(R.string.lr_mask_radial),
    COLOR_RANGE(R.string.lr_mask_color_range),
    LUMINANCE_RANGE(R.string.lr_mask_luma_range)
}

enum class MaskBooleanOp(@param:StringRes @get:StringRes val labelRes: Int) {
    ADD(R.string.lr_mask_op_add),
    SUBTRACT(R.string.lr_mask_op_subtract),
    INTERSECT(R.string.lr_mask_op_intersect)
}

data class LocalMaskComponent(
    val id: String = UUID.randomUUID().toString().take(8),
    val kind: LocalMaskSourceKind,
    val op: MaskBooleanOp = MaskBooleanOp.ADD,
    val inverted: Boolean = false,
    // Linear gradient: normalized start (0) -> end (1)
    val startX: Float = 0.5f,
    val startY: Float = 0.0f,
    val endX: Float = 0.5f,
    val endY: Float = 0.65f,
    // Radial gradient: normalized center, radii, feather
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radiusX: Float = 0.30f,
    val radiusY: Float = 0.30f,
    val feather: Float = 0.45f,
    // Color range
    val targetHueDeg: Float = 200f,
    val hueToleranceDeg: Float = 36f,
    val satMin: Float = 0.12f,
    // Luminance range
    val lumaMin: Float = 0.0f,
    val lumaMax: Float = 1.0f,
    val lumaFeather: Float = 0.15f,
    // Optional MobileSAM / AI raster alpha (gzipped 0..255 bytes Base64)
    val tapPointX: Float = 0.5f,
    val tapPointY: Float = 0.5f,
    val rasterWidth: Int = 0,
    val rasterHeight: Int = 0,
    val compressedAlphaBase64: String = "",
    val modelLabel: String = ""
) {
    val isAiRaster: Boolean
        get() = kind == LocalMaskSourceKind.AI_SUBJECT ||
            kind == LocalMaskSourceKind.AI_SKY_BACKGROUND ||
            kind == LocalMaskSourceKind.TAP_SELECT_OBJECT

    fun decodeRasterAlpha(maxBytes: Int = 16 * 1024 * 1024): FloatArray {
        if (rasterWidth <= 0 || rasterHeight <= 0 || compressedAlphaBase64.isBlank()) return FloatArray(0)
        val expected = rasterWidth.toLong() * rasterHeight.toLong()
        if (expected <= 0L || expected > maxBytes.toLong()) return FloatArray(0)
        val raw = runCatching { Base64.getDecoder().decode(compressedAlphaBase64) }.getOrNull() ?: return FloatArray(0)
        val out = ByteArrayOutputStream(expected.toInt().coerceAtMost(131072))
        val buf = ByteArray(4096)
        var total = 0L
        runCatching {
            GZIPInputStream(ByteArrayInputStream(raw)).use { gz ->
                while (true) {
                    val n = gz.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes.toLong()) return FloatArray(0)
                    out.write(buf, 0, n)
                }
            }
        }.onFailure { return FloatArray(0) }
        val bytes = out.toByteArray()
        if (bytes.size != expected.toInt()) return FloatArray(0)
        return FloatArray(bytes.size) { (bytes[it].toInt() and 0xFF) / 255f }
    }

    companion object {
        fun encodeRasterAlpha(alpha: FloatArray, width: Int, height: Int): String {
            val bytes = ByteArray(width * height) { i ->
                ((alpha.getOrElse(i) { 0f }).coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255).toByte()
            }
            val baos = ByteArrayOutputStream((bytes.size / 4).coerceAtLeast(64))
            GZIPOutputStream(baos).use { it.write(bytes) }
            return Base64.getEncoder().encodeToString(baos.toByteArray())
        }
    }
}

data class LocalMaskAdjustments(
    val exposureEv: Float = 0f,
    val tempShift: Float = 0f,
    val tintShift: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val sharpness: Float = 0f,
    val hsl: HslColorMixerParams = HslColorMixerParams(),
    val curves: RgbSplineCurvesParams = RgbSplineCurvesParams()
) {
    val isIdentity: Boolean
        get() = abs(exposureEv) < 0.005f && abs(tempShift) < 0.005f && abs(tintShift) < 0.005f &&
            abs(contrast) < 0.005f && abs(saturation) < 0.005f && sharpness < 0.005f &&
            hsl.isIdentity && curves.isIdentity

    fun sanitized(): LocalMaskAdjustments = copy(
        exposureEv = exposureEv.coerceIn(-4f, 4f),
        tempShift = tempShift.coerceIn(-1f, 1f),
        tintShift = tintShift.coerceIn(-1f, 1f),
        contrast = contrast.coerceIn(-1f, 1f),
        saturation = saturation.coerceIn(-1f, 1f),
        sharpness = sharpness.coerceIn(0f, 1f),
        hsl = hsl.sanitized(),
        curves = curves.sanitized()
    )
}

data class NamedLocalMask(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val enabled: Boolean = true,
    val inverted: Boolean = false,
    val opacity: Float = 1f,
    val components: List<LocalMaskComponent> = emptyList(),
    val adjustments: LocalMaskAdjustments = LocalMaskAdjustments()
) {
    fun sanitized(): NamedLocalMask = copy(
        opacity = opacity.coerceIn(0f, 1f),
        adjustments = adjustments.sanitized()
    )
}

data class LightroomGradingBundle(
    val hsl: HslColorMixerParams = HslColorMixerParams(),
    val colorWheels: ThreeWayColorGradeParams = ThreeWayColorGradeParams(),
    val rgbCurves: RgbSplineCurvesParams = RgbSplineCurvesParams(),
    val optics: PresenceAndOpticsParams = PresenceAndOpticsParams(),
    val localMasks: List<NamedLocalMask> = emptyList()
) {
    val isIdentity: Boolean
        get() = hsl.isIdentity && colorWheels.isIdentity && rgbCurves.isIdentity &&
            optics.isIdentity && localMasks.none { it.enabled && it.components.isNotEmpty() && !it.adjustments.isIdentity }

    fun sanitized(): LightroomGradingBundle = copy(
        hsl = hsl.sanitized(),
        colorWheels = colorWheels.sanitized(),
        rgbCurves = rgbCurves.sanitized(),
        optics = optics.sanitized(),
        localMasks = localMasks.map { it.sanitized() }
    )

    fun stripImageSpecificMasks(): LightroomGradingBundle = copy(
        localMasks = localMasks.mapNotNull { m ->
            val kept = m.components.filterNot { it.isAiRaster }
            if (kept.isEmpty()) null else m.copy(components = kept)
        }
    )
}

object LightroomGradingJsonCodec {
    fun encodeBundle(b: LightroomGradingBundle): ImmichJsonObject = ImmichJson.obj(
        "hsl" to encodeHsl(b.hsl),
        "wheels" to encodeWheels(b.colorWheels),
        "curves" to encodeCurves(b.rgbCurves),
        "optics" to encodeOptics(b.optics),
        "masks" to ImmichJson.arr(b.localMasks.map(::encodeMask))
    )

    fun decodeBundle(obj: ImmichJsonObject?): LightroomGradingBundle {
        if (obj == null) return LightroomGradingBundle()
        return LightroomGradingBundle(
            hsl = decodeHsl(obj.obj("hsl")),
            colorWheels = decodeWheels(obj.obj("wheels")),
            rgbCurves = decodeCurves(obj.obj("curves")),
            optics = decodeOptics(obj.obj("optics")),
            localMasks = obj.array("masks")?.objects()?.mapNotNull(::decodeMask).orEmpty()
        ).sanitized()
    }

    fun encodeHsl(h: HslColorMixerParams): ImmichJsonObject = ImmichJson.obj(
        "ch" to ImmichJson.obj(*h.channels.entries.map { (ch, adj) ->
            ch.name to ImmichJson.obj("h" to adj.hue, "s" to adj.saturation, "l" to adj.luminance)
        }.toTypedArray()),
        "pt" to h.pointColor?.let {
            ImmichJson.obj(
                "th" to it.targetHueDeg, "ts" to it.targetSat, "tl" to it.targetLum,
                "r" to it.hueRangeDeg, "hs" to it.hueShift, "ss" to it.satShift, "ls" to it.lumShift, "en" to it.enabled
            )
        }
    )

    fun decodeHsl(obj: ImmichJsonObject?): HslColorMixerParams {
        if (obj == null) return HslColorMixerParams()
        val chMap = LinkedHashMap<HslColorChannel, HslChannelAdjustment>()
        obj.obj("ch")?.fields?.forEach { (k, _) ->
            val ch = HslColorChannel.entries.firstOrNull { it.name == k } ?: return@forEach
            val cObj = obj.obj("ch")?.obj(k) ?: return@forEach
            val adj = HslChannelAdjustment(
                hue = (cObj.double("h") ?: 0.0).toFloat(),
                saturation = (cObj.double("s") ?: 0.0).toFloat(),
                luminance = (cObj.double("l") ?: 0.0).toFloat()
            ).sanitized()
            if (!adj.isIdentity) chMap[ch] = adj
        }
        val pt = obj.obj("pt")?.let {
            PointColorShift(
                targetHueDeg = (it.double("th") ?: 0.0).toFloat(),
                targetSat = (it.double("ts") ?: 0.5).toFloat(),
                targetLum = (it.double("tl") ?: 0.5).toFloat(),
                hueRangeDeg = (it.double("r") ?: 30.0).toFloat(),
                hueShift = (it.double("hs") ?: 0.0).toFloat(),
                satShift = (it.double("ss") ?: 0.0).toFloat(),
                lumShift = (it.double("ls") ?: 0.0).toFloat(),
                enabled = it.boolean("en") ?: false
            ).sanitized()
        }
        return HslColorMixerParams(chMap, pt)
    }

    fun encodeWheels(w: ThreeWayColorGradeParams): ImmichJsonObject = ImmichJson.obj(
        "s" to encodeWheel(w.shadows),
        "m" to encodeWheel(w.midtones),
        "h" to encodeWheel(w.highlights),
        "bal" to w.balance,
        "bld" to w.blending
    )

    fun decodeWheels(obj: ImmichJsonObject?): ThreeWayColorGradeParams {
        if (obj == null) return ThreeWayColorGradeParams()
        return ThreeWayColorGradeParams(
            shadows = decodeWheel(obj.obj("s")),
            midtones = decodeWheel(obj.obj("m")),
            highlights = decodeWheel(obj.obj("h")),
            balance = (obj.double("bal") ?: 0.0).toFloat(),
            blending = (obj.double("bld") ?: 0.5).toFloat()
        ).sanitized()
    }

    private fun encodeWheel(w: ColorWheelGrade) = ImmichJson.obj("h" to w.hueDeg, "s" to w.saturation, "l" to w.luminance)
    private fun decodeWheel(o: ImmichJsonObject?) = ColorWheelGrade(
        hueDeg = (o?.double("h") ?: 0.0).toFloat(),
        saturation = (o?.double("s") ?: 0.0).toFloat(),
        luminance = (o?.double("l") ?: 0.0).toFloat()
    ).sanitized()

    fun encodeCurves(c: RgbSplineCurvesParams): ImmichJsonObject = ImmichJson.obj(
        "m" to encodePts(c.master), "r" to encodePts(c.red), "g" to encodePts(c.green), "b" to encodePts(c.blue)
    )

    fun decodeCurves(obj: ImmichJsonObject?): RgbSplineCurvesParams {
        if (obj == null) return RgbSplineCurvesParams()
        return RgbSplineCurvesParams(
            master = decodePts(obj, "m"), red = decodePts(obj, "r"),
            green = decodePts(obj, "g"), blue = decodePts(obj, "b")
        ).sanitized()
    }

    private fun encodePts(pts: List<CurveControlPoint>) =
        ImmichJson.arr(pts.map { ImmichJson.obj("x" to it.x, "y" to it.y) })

    private fun decodePts(parent: ImmichJsonObject, key: String): List<CurveControlPoint> {
        val list = parent.array(key)?.objects()?.map {
            CurveControlPoint((it.double("x") ?: 0.0).toFloat(), (it.double("y") ?: 0.0).toFloat())
        }.orEmpty()
        return RgbSplineCurvesParams.sanitizePoints(list)
    }

    fun encodeOptics(o: PresenceAndOpticsParams): ImmichJsonObject = ImmichJson.obj(
        "dh" to o.dehaze, "cl" to o.clarity, "tx" to o.texture,
        "cr" to o.caRedCyan, "cb" to o.caBlueYellow, "ld" to o.lensDistortion,
        "lv" to o.lensVignette, "vm" to o.vignetteMidpoint
    )

    fun decodeOptics(o: ImmichJsonObject?): PresenceAndOpticsParams {
        if (o == null) return PresenceAndOpticsParams()
        return PresenceAndOpticsParams(
            dehaze = (o.double("dh") ?: 0.0).toFloat(), clarity = (o.double("cl") ?: 0.0).toFloat(),
            texture = (o.double("tx") ?: 0.0).toFloat(), caRedCyan = (o.double("cr") ?: 0.0).toFloat(),
            caBlueYellow = (o.double("cb") ?: 0.0).toFloat(), lensDistortion = (o.double("ld") ?: 0.0).toFloat(),
            lensVignette = (o.double("lv") ?: 0.0).toFloat(), vignetteMidpoint = (o.double("vm") ?: 0.5).toFloat()
        ).sanitized()
    }

    fun encodeMask(m: NamedLocalMask): ImmichJsonObject = ImmichJson.obj(
        "id" to m.id, "n" to m.name, "en" to m.enabled, "inv" to m.inverted, "op" to m.opacity,
        "cmp" to ImmichJson.arr(m.components.map(::encodeComponent)),
        "adj" to ImmichJson.obj(
            "ev" to m.adjustments.exposureEv, "tm" to m.adjustments.tempShift, "ti" to m.adjustments.tintShift,
            "ct" to m.adjustments.contrast, "sa" to m.adjustments.saturation, "sp" to m.adjustments.sharpness,
            "hsl" to encodeHsl(m.adjustments.hsl), "cv" to encodeCurves(m.adjustments.curves)
        )
    )

    fun decodeMask(o: ImmichJsonObject): NamedLocalMask? {
        val id = o.nonBlankString("id") ?: return null
        val a = o.obj("adj")
        return NamedLocalMask(
            id = id,
            name = o.string("n").orEmpty().ifBlank { "Mask" },
            enabled = o.boolean("en") ?: true,
            inverted = o.boolean("inv") ?: false,
            opacity = (o.double("op") ?: 1.0).toFloat(),
            components = o.array("cmp")?.objects()?.mapNotNull(::decodeComponent).orEmpty(),
            adjustments = LocalMaskAdjustments(
                exposureEv = (a?.double("ev") ?: 0.0).toFloat(),
                tempShift = (a?.double("tm") ?: 0.0).toFloat(),
                tintShift = (a?.double("ti") ?: 0.0).toFloat(),
                contrast = (a?.double("ct") ?: 0.0).toFloat(),
                saturation = (a?.double("sa") ?: 0.0).toFloat(),
                sharpness = (a?.double("sp") ?: 0.0).toFloat(),
                hsl = decodeHsl(a?.obj("hsl")),
                curves = decodeCurves(a?.obj("cv"))
            )
        ).sanitized()
    }

    private fun encodeComponent(c: LocalMaskComponent) = ImmichJson.obj(
        "id" to c.id, "k" to c.kind.name, "op" to c.op.name, "inv" to c.inverted,
        "sx" to c.startX, "sy" to c.startY, "ex" to c.endX, "ey" to c.endY,
        "cx" to c.centerX, "cy" to c.centerY, "rx" to c.radiusX, "ry" to c.radiusY, "fe" to c.feather,
        "th" to c.targetHueDeg, "ht" to c.hueToleranceDeg, "sm" to c.satMin,
        "l0" to c.lumaMin, "l1" to c.lumaMax, "lf" to c.lumaFeather,
        "tx" to c.tapPointX, "ty" to c.tapPointY, "rw" to c.rasterWidth, "rh" to c.rasterHeight,
        "rd" to c.compressedAlphaBase64, "ml" to c.modelLabel
    )

    private fun decodeComponent(o: ImmichJsonObject): LocalMaskComponent? {
        val kind = LocalMaskSourceKind.entries.firstOrNull { it.name == o.string("k") } ?: return null
        val op = MaskBooleanOp.entries.firstOrNull { it.name == o.string("op") } ?: MaskBooleanOp.ADD
        return LocalMaskComponent(
            id = o.nonBlankString("id") ?: UUID.randomUUID().toString().take(8),
            kind = kind, op = op, inverted = o.boolean("inv") ?: false,
            startX = (o.double("sx") ?: 0.5).toFloat(), startY = (o.double("sy") ?: 0.0).toFloat(),
            endX = (o.double("ex") ?: 0.5).toFloat(), endY = (o.double("ey") ?: 0.65).toFloat(),
            centerX = (o.double("cx") ?: 0.5).toFloat(), centerY = (o.double("cy") ?: 0.5).toFloat(),
            radiusX = (o.double("rx") ?: 0.30).toFloat(), radiusY = (o.double("ry") ?: 0.30).toFloat(),
            feather = (o.double("fe") ?: 0.45).toFloat(),
            targetHueDeg = (o.double("th") ?: 200.0).toFloat(), hueToleranceDeg = (o.double("ht") ?: 36.0).toFloat(),
            satMin = (o.double("sm") ?: 0.12).toFloat(),
            lumaMin = (o.double("l0") ?: 0.0).toFloat(), lumaMax = (o.double("l1") ?: 1.0).toFloat(),
            lumaFeather = (o.double("lf") ?: 0.15).toFloat(),
            tapPointX = (o.double("tx") ?: 0.5).toFloat(), tapPointY = (o.double("ty") ?: 0.5).toFloat(),
            rasterWidth = o.int("rw") ?: 0, rasterHeight = o.int("rh") ?: 0,
            compressedAlphaBase64 = o.string("rd").orEmpty(), modelLabel = o.string("ml").orEmpty()
        )
    }
}
