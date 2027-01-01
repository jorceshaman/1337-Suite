package com.danielsapps.suite1337.core.studio.raw

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

enum class RawWhiteBalanceMode(
    @param:StringRes @get:StringRes val labelRes: Int
) {
    AS_SHOT(R.string.raw_wb_as_shot),
    AUTO(R.string.raw_wb_auto),
    DAYLIGHT(R.string.raw_wb_daylight),
    CLOUDY(R.string.raw_wb_cloudy),
    TUNGSTEN(R.string.raw_wb_tungsten),
    CUSTOM(R.string.raw_wb_custom);

    val defaultTempKelvin: Int
        get() = when (this) {
            AS_SHOT -> 6500
            AUTO -> 6500
            DAYLIGHT -> 5500
            CLOUDY -> 6800
            TUNGSTEN -> 3200
            CUSTOM -> 6500
        }
}

enum class RawToneCurvePreset(
    @param:StringRes @get:StringRes val labelRes: Int,
    val anchors: List<Float>
) {
    LINEAR(R.string.raw_curve_linear, listOf(0f, 0.25f, 0.5f, 0.75f, 1f)),
    MEDIUM_CONTRAST(R.string.raw_curve_medium_contrast, listOf(0f, 0.20f, 0.50f, 0.80f, 1f)),
    FILMIC_S(R.string.raw_curve_film_contrast, listOf(0.03f, 0.19f, 0.50f, 0.82f, 0.97f)),
    MATTE_FADE(R.string.raw_curve_matte_lift, listOf(0.08f, 0.27f, 0.52f, 0.77f, 0.94f))
}

enum class RawExportFormat(
    @param:StringRes @get:StringRes val labelRes: Int,
    val extension: String,
    val mimeType: String,
    val supportsQuality: Boolean,
    val is16Bit: Boolean
) {
    PNG_16BIT(R.string.raw_fmt_png16, "png", "image/png", supportsQuality = false, is16Bit = true),
    WEBP_LOSSLESS(R.string.raw_fmt_webp_lossless, "webp", "image/webp", supportsQuality = false, is16Bit = false),
    WEBP_LOSSY(R.string.raw_fmt_webp_lossy, "webp", "image/webp", supportsQuality = true, is16Bit = false),
    JPEG(R.string.raw_fmt_jpeg, "jpg", "image/jpeg", supportsQuality = true, is16Bit = false),
    ULTRA_HDR_JPEG(R.string.raw_fmt_ultra_hdr_jpeg, "jpg", "image/jpeg", supportsQuality = true, is16Bit = true);

    companion object {
        fun fromName(name: String?): RawExportFormat =
            entries.firstOrNull { it.name == name } ?: PNG_16BIT
    }
}

/**
 * Full 16-bit camera RAW develop parameter snapshot serialized safely into [MediaJob.DevelopRaw].
 */
data class RawDevelopParams(
    val exposureEv: Float = 0f,
    val wbMode: RawWhiteBalanceMode = RawWhiteBalanceMode.AS_SHOT,
    val tempKelvin: Int = 6500,
    val tint: Float = 0f,
    val highlightRecovery: Float = 0f,
    val shadowLift: Float = 0f,
    val contrast: Float = 0f,
    val blacks: Float = 0f,
    val whites: Float = 0f,
    val vibrance: Float = 0f,
    val saturation: Float = 0f,
    val toneCurveAnchors: List<Float> = DEFAULT_CURVE_ANCHORS,
    val lutFilePath: String? = null,
    val lutIntensity: Float = 1f,
    val preserveExif: Boolean = true,
    val grading: LightroomGradingBundle = LightroomGradingBundle()
) {
    val hasActiveLut: Boolean
        get() = !lutFilePath.isNullOrBlank() && lutIntensity > 0.005f

    val hasNonDefaultCurve: Boolean
        get() = toneCurveAnchors.size == 5 &&
            toneCurveAnchors.indices.any { i -> abs(toneCurveAnchors[i] - DEFAULT_CURVE_ANCHORS[i]) > 0.005f }

    val isIdentity: Boolean
        get() = abs(exposureEv) < 0.005f &&
            wbMode == RawWhiteBalanceMode.AS_SHOT &&
            tempKelvin == 6500 &&
            abs(tint) < 0.5f &&
            highlightRecovery < 0.005f &&
            abs(shadowLift) < 0.005f &&
            abs(contrast) < 0.005f &&
            abs(blacks) < 0.005f &&
            abs(whites) < 0.005f &&
            abs(vibrance) < 0.005f &&
            abs(saturation) < 0.005f &&
            !hasNonDefaultCurve &&
            !hasActiveLut &&
            grading.isIdentity

    fun sanitized(): RawDevelopParams {
        val curve = if (toneCurveAnchors.size == 5) {
            toneCurveAnchors.map { it.coerceIn(0f, 1f) }
        } else {
            DEFAULT_CURVE_ANCHORS
        }
        return copy(
            exposureEv = exposureEv.coerceIn(-4f, 4f),
            tempKelvin = tempKelvin.coerceIn(2000, 12000),
            tint = tint.coerceIn(-100f, 100f),
            highlightRecovery = highlightRecovery.coerceIn(0f, 1f),
            shadowLift = shadowLift.coerceIn(-1f, 1f),
            contrast = contrast.coerceIn(-1f, 1f),
            blacks = blacks.coerceIn(-1f, 1f),
            whites = whites.coerceIn(-1f, 1f),
            vibrance = vibrance.coerceIn(-1f, 1f),
            saturation = saturation.coerceIn(-1f, 1f),
            toneCurveAnchors = curve,
            lutIntensity = lutIntensity.coerceIn(0f, 1f),
            grading = grading.sanitized()
        )
    }

    fun toJson(): String {
        val s = sanitized()
        return JSONObject().apply {
            put("exposureEv", s.exposureEv.toDouble())
            put("wbMode", s.wbMode.name)
            put("tempKelvin", s.tempKelvin)
            put("tint", s.tint.toDouble())
            put("highlightRecovery", s.highlightRecovery.toDouble())
            put("shadowLift", s.shadowLift.toDouble())
            put("contrast", s.contrast.toDouble())
            put("blacks", s.blacks.toDouble())
            put("whites", s.whites.toDouble())
            put("vibrance", s.vibrance.toDouble())
            put("saturation", s.saturation.toDouble())
            put("curve", JSONArray().apply { s.toneCurveAnchors.forEach { put(it.toDouble()) } })
            if (!s.lutFilePath.isNullOrBlank()) put("lutFilePath", s.lutFilePath)
            put("lutIntensity", s.lutIntensity.toDouble())
            put("preserveExif", s.preserveExif)
            if (!s.grading.isIdentity) {
                put("gradingJson", ImmichJson.stringify(LightroomGradingJsonCodec.encodeBundle(s.grading)))
            }
        }.toString()
    }

    companion object {
        val DEFAULT_CURVE_ANCHORS: List<Float> = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)

        fun fromJson(raw: String?): RawDevelopParams {
            if (raw.isNullOrBlank()) return RawDevelopParams()
            return runCatching {
                val obj = JSONObject(raw)
                val curveArr = obj.optJSONArray("curve")
                val curve = if (curveArr != null && curveArr.length() == 5) {
                    List(5) { idx -> curveArr.optDouble(idx, DEFAULT_CURVE_ANCHORS[idx].toDouble()).toFloat() }
                } else {
                    DEFAULT_CURVE_ANCHORS
                }
                val gradingRaw = obj.optString("gradingJson", "")
                val grading = if (gradingRaw.isNotBlank()) {
                    LightroomGradingJsonCodec.decodeBundle(ImmichJson.parseObjectOrNull(gradingRaw))
                } else {
                    LightroomGradingBundle()
                }
                RawDevelopParams(
                    exposureEv = obj.optDouble("exposureEv", 0.0).toFloat(),
                    wbMode = RawWhiteBalanceMode.entries.firstOrNull { it.name == obj.optString("wbMode") }
                        ?: RawWhiteBalanceMode.AS_SHOT,
                    tempKelvin = obj.optInt("tempKelvin", 6500),
                    tint = obj.optDouble("tint", 0.0).toFloat(),
                    highlightRecovery = obj.optDouble("highlightRecovery", 0.0).toFloat(),
                    shadowLift = obj.optDouble("shadowLift", 0.0).toFloat(),
                    contrast = obj.optDouble("contrast", 0.0).toFloat(),
                    blacks = obj.optDouble("blacks", 0.0).toFloat(),
                    whites = obj.optDouble("whites", 0.0).toFloat(),
                    vibrance = obj.optDouble("vibrance", 0.0).toFloat(),
                    saturation = obj.optDouble("saturation", 0.0).toFloat(),
                    toneCurveAnchors = curve,
                    lutFilePath = obj.optString("lutFilePath", "").ifBlank { null },
                    lutIntensity = obj.optDouble("lutIntensity", 1.0).toFloat(),
                    preserveExif = obj.optBoolean("preserveExif", true),
                    grading = grading
                ).sanitized()
            }.getOrDefault(RawDevelopParams())
        }
    }
}
