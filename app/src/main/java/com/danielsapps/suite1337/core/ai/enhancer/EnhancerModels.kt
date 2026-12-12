package com.danielsapps.suite1337.core.ai.enhancer

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import org.json.JSONArray
import org.json.JSONObject

enum class EnhancerScalingMode(
    val label: String,
    val subtitle: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int
) {
    FIXED_MULTIPLIER(
        label = "Fixed Multiplier",
        subtitle = "Upscale by 2×, 3×, 4×, 8×, 9×, or 16×",
        labelRes = R.string.enhancer_mode_fixed,
        subtitleRes = R.string.enhancer_mode_fixed_sub
    ),
    TARGET_MIN_RESOLUTION(
        label = "Target Min Resolution",
        subtitle = "Aspect-locked 1080p–8K or custom min dimensions",
        labelRes = R.string.enhancer_mode_target,
        subtitleRes = R.string.enhancer_mode_target_sub
    )
}

enum class FixedScaleMultiplier(val factor: Int, val label: String) {
    X2(2, "2×"),
    X3(3, "3×"),
    X4(4, "4×"),
    X8(8, "8×"),
    X9(9, "9×"),
    X16(16, "16×");

    companion object {
        fun fromFactor(factor: Int): FixedScaleMultiplier =
            entries.firstOrNull { it.factor == factor } ?: X4
    }
}

enum class EnhancerQualityTier(
    val id: String,
    val label: String,
    val subtitle: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int
) {
    FAST("fast", "Fast", "SRVGGNetCompact / SPAN", R.string.enhancer_tier_fast, R.string.enhancer_tier_fast_sub),
    HIGH_DETAIL("high_detail", "High Detail", "Real-ESRGAN / RRDBNet", R.string.enhancer_tier_high_detail, R.string.enhancer_tier_high_detail_sub)
}

enum class EnhancerContentProfile(
    val id: String,
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    GENERAL_PHOTOS("general", "General Photos", R.string.enhancer_profile_general),
    ANIME_WALLPAPERS("anime", "Anime & Wallpapers", R.string.enhancer_profile_anime),
    PORTRAITS("portrait", "Portraits", R.string.enhancer_profile_portrait)
}

enum class TargetResolutionPreset(
    val label: String,
    val shortLabel: String,
    val minWidthPx: Int?,
    val minHeightPx: Int?,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    FHD_1080P("1080p FHD [1920×1080]", "1080p", 1920, 1080, R.string.enhancer_res_1080p),
    QHD_1440P("1440p QHD [2560×1440]", "1440p", 2560, 1440, R.string.enhancer_res_1440p),
    UHD_4K("4K UHD [3840×2160]", "4K", 3840, 2160, R.string.enhancer_res_4k),
    UHD_5K("5K [5120×2880]", "5K", 5120, 2880, R.string.enhancer_res_5k),
    UHD_8K("8K UHD [7680×4320]", "8K", 7680, 4320, R.string.enhancer_res_8k),
    CUSTOM("Custom Min W × H", "Custom", null, null, R.string.enhancer_res_custom)
}

enum class TargetResamplePolicy(
    val label: String,
    val subtitle: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val subtitleRes: Int
) {
    EXACT_MINIMUM_FIT(
        label = "Exact Minimum Fit",
        subtitle = "Smallest AI chain ≥ target + high-precision Lanczos-3",
        labelRes = R.string.enhancer_resample_exact,
        subtitleRes = R.string.enhancer_resample_exact_sub
    ),
    NEAREST_AI_CEILING(
        label = "Nearest AI Multiplier Ceiling",
        subtitle = "Keep smallest integer 2×–16× AI output ≥ target (zero downsample)",
        labelRes = R.string.enhancer_resample_ceiling,
        subtitleRes = R.string.enhancer_resample_ceiling_sub
    )
}

enum class EnhancerTileSizeOption(val tilePx: Int?, val label: String) {
    AUTO(null, "Auto (RAM Probe)"),
    TILE_128(128, "128 px"),
    TILE_192(192, "192 px"),
    TILE_256(256, "256 px"),
    TILE_384(384, "384 px"),
    TILE_512(512, "512 px");

    @get:StringRes val labelRes: Int?
        get() = if (this == AUTO) R.string.enhancer_tile_auto else null
}

enum class AlphaUpscaleMode(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    PRESERVE_ALPHA("Preserve Alpha Transparency", R.string.enhancer_alpha_preserve),
    SOLID_FILL("Solid Background Fill Color", R.string.enhancer_alpha_solid)
}

enum class EnhancerOutputFormat(
    val label: String,
    val extension: String,
    val mimeType: String,
    val supportsQuality: Boolean,
    val supportsAlpha: Boolean
) {
    PNG("PNG", "png", "image/png", supportsQuality = false, supportsAlpha = true),
    WEBP("WebP", "webp", "image/webp", supportsQuality = true, supportsAlpha = true),
    JPEG("JPEG", "jpg", "image/jpeg", supportsQuality = true, supportsAlpha = false)
}

enum class EnhancerQualityPreset(val label: String, val fixedQuality: Int?) {
    HIGH_98("High Quality [98]", 98),
    BALANCED_88("Balanced [88]", 88),
    LOSSLESS_100("Lossless [100]", 100),
    CUSTOM("Custom", null)
}

enum class EnhancerExecutionBackend(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    ON_DEVICE_ONNX("On-Device ONNX (Offline)", R.string.enhancer_backend_local),
    REMOTE_2TIER_GPU("2-Tier Remote GPU Offload", R.string.enhancer_backend_remote)
}

data class EnhancerJobConfig(
    val enableSuperRes: Boolean = true,
    val scalingMode: EnhancerScalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
    val fixedMultiplier: FixedScaleMultiplier = FixedScaleMultiplier.X4,
    val qualityTier: EnhancerQualityTier = EnhancerQualityTier.HIGH_DETAIL,
    val contentProfile: EnhancerContentProfile = EnhancerContentProfile.GENERAL_PHOTOS,
    val targetPreset: TargetResolutionPreset = TargetResolutionPreset.UHD_4K,
    val customMinWidthPx: Int? = null,
    val customMinHeightPx: Int? = null,
    val orientationAware: Boolean = true,
    val resamplePolicy: TargetResamplePolicy = TargetResamplePolicy.EXACT_MINIMUM_FIT,
    val tileSizeOption: EnhancerTileSizeOption = EnhancerTileSizeOption.AUTO,
    val tileOverlapPx: Int = 32,
    val alphaMode: AlphaUpscaleMode = AlphaUpscaleMode.PRESERVE_ALPHA,
    val solidFillArgb: Int = 0xFFFFFFFF.toInt(),
    val enablePortraitEnhance: Boolean = false,
    val portraitBlendStrength: Float = 0.85f,
    val enableBwColorize: Boolean = false,
    val colorizeSaturation: Float = 1.0f,
    val enableBgRemoval: Boolean = false,
    val bgRemovalSolidBackdrop: Boolean = false,
    val bgRemovalBackdropArgb: Int = 0xFFFFFFFF.toInt(),
    val bgRemovalFeatherPx: Int = 2,
    val bgRemovalExpandPx: Int = 0,
    val outputFormat: EnhancerOutputFormat = EnhancerOutputFormat.PNG,
    val qualityPreset: EnhancerQualityPreset = EnhancerQualityPreset.HIGH_98,
    val customQuality: Int = 92,
    val preserveExifMetadata: Boolean = true,
    val preserveGpsTags: Boolean = false,
    val executionBackend: EnhancerExecutionBackend = EnhancerExecutionBackend.ON_DEVICE_ONNX,
    val superResModelOverrideId: String? = null,
    val faceModelOverrideId: String? = null,
    val colorizeModelOverrideId: String? = null,
    val bgRemovalModelOverrideId: String? = null,
    val preferHardwareAcceleration: Boolean = true
) {
    val effectiveEncodingQuality: Int
        get() = (qualityPreset.fixedQuality ?: customQuality).coerceIn(10, 100)

    fun toJson(): JSONObject = JSONObject().apply {
        put("enableSuperRes", enableSuperRes)
        put("scalingMode", scalingMode.name)
        put("fixedMultiplier", fixedMultiplier.factor)
        put("qualityTier", qualityTier.name)
        put("contentProfile", contentProfile.name)
        put("targetPreset", targetPreset.name)
        customMinWidthPx?.let { put("customMinWidthPx", it) }
        customMinHeightPx?.let { put("customMinHeightPx", it) }
        put("orientationAware", orientationAware)
        put("resamplePolicy", resamplePolicy.name)
        put("tileSizeOption", tileSizeOption.name)
        put("tileOverlapPx", tileOverlapPx)
        put("alphaMode", alphaMode.name)
        put("solidFillArgb", solidFillArgb)
        put("enablePortraitEnhance", enablePortraitEnhance)
        put("portraitBlendStrength", portraitBlendStrength.toDouble())
        put("enableBwColorize", enableBwColorize)
        put("colorizeSaturation", colorizeSaturation.toDouble())
        put("enableBgRemoval", enableBgRemoval)
        put("bgRemovalSolidBackdrop", bgRemovalSolidBackdrop)
        put("bgRemovalBackdropArgb", bgRemovalBackdropArgb)
        put("bgRemovalFeatherPx", bgRemovalFeatherPx)
        put("bgRemovalExpandPx", bgRemovalExpandPx)
        put("outputFormat", outputFormat.name)
        put("qualityPreset", qualityPreset.name)
        put("customQuality", customQuality)
        put("preserveExifMetadata", preserveExifMetadata)
        put("preserveGpsTags", preserveGpsTags)
        put("executionBackend", executionBackend.name)
        superResModelOverrideId?.let { put("superResModelOverrideId", it) }
        faceModelOverrideId?.let { put("faceModelOverrideId", it) }
        colorizeModelOverrideId?.let { put("colorizeModelOverrideId", it) }
        bgRemovalModelOverrideId?.let { put("bgRemovalModelOverrideId", it) }
        put("preferHardwareAcceleration", preferHardwareAcceleration)
    }

    companion object {
        fun fromJson(obj: JSONObject): EnhancerJobConfig = EnhancerJobConfig(
            enableSuperRes = obj.optBoolean("enableSuperRes", true),
            scalingMode = runCatching {
                EnhancerScalingMode.valueOf(obj.optString("scalingMode"))
            }.getOrDefault(EnhancerScalingMode.FIXED_MULTIPLIER),
            fixedMultiplier = FixedScaleMultiplier.fromFactor(obj.optInt("fixedMultiplier", 4)),
            qualityTier = runCatching {
                EnhancerQualityTier.valueOf(obj.optString("qualityTier"))
            }.getOrDefault(EnhancerQualityTier.HIGH_DETAIL),
            contentProfile = runCatching {
                EnhancerContentProfile.valueOf(obj.optString("contentProfile"))
            }.getOrDefault(EnhancerContentProfile.GENERAL_PHOTOS),
            targetPreset = runCatching {
                TargetResolutionPreset.valueOf(obj.optString("targetPreset"))
            }.getOrDefault(TargetResolutionPreset.UHD_4K),
            customMinWidthPx = obj.optInt("customMinWidthPx", 0).takeIf { it > 0 },
            customMinHeightPx = obj.optInt("customMinHeightPx", 0).takeIf { it > 0 },
            orientationAware = obj.optBoolean("orientationAware", true),
            resamplePolicy = runCatching {
                TargetResamplePolicy.valueOf(obj.optString("resamplePolicy"))
            }.getOrDefault(TargetResamplePolicy.EXACT_MINIMUM_FIT),
            tileSizeOption = runCatching {
                EnhancerTileSizeOption.valueOf(obj.optString("tileSizeOption"))
            }.getOrDefault(EnhancerTileSizeOption.AUTO),
            tileOverlapPx = obj.optInt("tileOverlapPx", 32).coerceIn(16, 64),
            alphaMode = runCatching {
                AlphaUpscaleMode.valueOf(obj.optString("alphaMode"))
            }.getOrDefault(AlphaUpscaleMode.PRESERVE_ALPHA),
            solidFillArgb = obj.optInt("solidFillArgb", 0xFFFFFFFF.toInt()),
            enablePortraitEnhance = obj.optBoolean("enablePortraitEnhance", false),
            portraitBlendStrength = obj.optDouble("portraitBlendStrength", 0.85).toFloat().coerceIn(0.1f, 1.0f),
            enableBwColorize = obj.optBoolean("enableBwColorize", false),
            colorizeSaturation = obj.optDouble("colorizeSaturation", 1.0).toFloat().coerceIn(0.5f, 1.5f),
            enableBgRemoval = obj.optBoolean("enableBgRemoval", false),
            bgRemovalSolidBackdrop = obj.optBoolean("bgRemovalSolidBackdrop", false),
            bgRemovalBackdropArgb = obj.optInt("bgRemovalBackdropArgb", 0xFFFFFFFF.toInt()),
            bgRemovalFeatherPx = obj.optInt("bgRemovalFeatherPx", 2).coerceIn(0, 24),
            bgRemovalExpandPx = obj.optInt("bgRemovalExpandPx", 0).coerceIn(-16, 16),
            outputFormat = runCatching {
                EnhancerOutputFormat.valueOf(obj.optString("outputFormat"))
            }.getOrDefault(EnhancerOutputFormat.PNG),
            qualityPreset = runCatching {
                EnhancerQualityPreset.valueOf(obj.optString("qualityPreset"))
            }.getOrDefault(EnhancerQualityPreset.HIGH_98),
            customQuality = obj.optInt("customQuality", 92).coerceIn(10, 100),
            preserveExifMetadata = obj.optBoolean("preserveExifMetadata", true),
            preserveGpsTags = obj.optBoolean("preserveGpsTags", false),
            executionBackend = runCatching {
                EnhancerExecutionBackend.valueOf(obj.optString("executionBackend"))
            }.getOrDefault(EnhancerExecutionBackend.ON_DEVICE_ONNX),
            superResModelOverrideId = obj.optString("superResModelOverrideId", "").takeIf { it.isNotBlank() },
            faceModelOverrideId = obj.optString("faceModelOverrideId", "").takeIf { it.isNotBlank() },
            colorizeModelOverrideId = obj.optString("colorizeModelOverrideId", "").takeIf { it.isNotBlank() },
            bgRemovalModelOverrideId = obj.optString("bgRemovalModelOverrideId", "").takeIf { it.isNotBlank() },
            preferHardwareAcceleration = obj.optBoolean("preferHardwareAcceleration", true)
        )

        fun toImmichJson(config: EnhancerJobConfig): ImmichJsonObject = ImmichJson.obj(
            "enableSuperRes" to config.enableSuperRes,
            "scalingMode" to config.scalingMode.name,
            "fixedMultiplier" to config.fixedMultiplier.factor,
            "qualityTier" to config.qualityTier.name,
            "contentProfile" to config.contentProfile.name,
            "targetPreset" to config.targetPreset.name,
            "customMinWidthPx" to config.customMinWidthPx,
            "customMinHeightPx" to config.customMinHeightPx,
            "orientationAware" to config.orientationAware,
            "resamplePolicy" to config.resamplePolicy.name,
            "tileSizeOption" to config.tileSizeOption.name,
            "tileOverlapPx" to config.tileOverlapPx,
            "alphaMode" to config.alphaMode.name,
            "solidFillArgb" to config.solidFillArgb,
            "enablePortraitEnhance" to config.enablePortraitEnhance,
            "portraitBlendStrength" to config.portraitBlendStrength.toDouble(),
            "enableBwColorize" to config.enableBwColorize,
            "colorizeSaturation" to config.colorizeSaturation.toDouble(),
            "enableBgRemoval" to config.enableBgRemoval,
            "bgRemovalSolidBackdrop" to config.bgRemovalSolidBackdrop,
            "bgRemovalBackdropArgb" to config.bgRemovalBackdropArgb,
            "bgRemovalFeatherPx" to config.bgRemovalFeatherPx,
            "bgRemovalExpandPx" to config.bgRemovalExpandPx,
            "outputFormat" to config.outputFormat.name,
            "qualityPreset" to config.qualityPreset.name,
            "customQuality" to config.customQuality,
            "preserveExifMetadata" to config.preserveExifMetadata,
            "preserveGpsTags" to config.preserveGpsTags,
            "executionBackend" to config.executionBackend.name,
            "superResModelOverrideId" to config.superResModelOverrideId,
            "faceModelOverrideId" to config.faceModelOverrideId,
            "colorizeModelOverrideId" to config.colorizeModelOverrideId,
            "bgRemovalModelOverrideId" to config.bgRemovalModelOverrideId,
            "preferHardwareAcceleration" to config.preferHardwareAcceleration
        )

        fun fromImmichJson(obj: ImmichJsonObject): EnhancerJobConfig = EnhancerJobConfig(
            enableSuperRes = obj.boolean("enableSuperRes") ?: true,
            scalingMode = runCatching {
                EnhancerScalingMode.valueOf(obj.string("scalingMode").orEmpty())
            }.getOrDefault(EnhancerScalingMode.FIXED_MULTIPLIER),
            fixedMultiplier = FixedScaleMultiplier.fromFactor(obj.int("fixedMultiplier") ?: 4),
            qualityTier = runCatching {
                EnhancerQualityTier.valueOf(obj.string("qualityTier").orEmpty())
            }.getOrDefault(EnhancerQualityTier.HIGH_DETAIL),
            contentProfile = runCatching {
                EnhancerContentProfile.valueOf(obj.string("contentProfile").orEmpty())
            }.getOrDefault(EnhancerContentProfile.GENERAL_PHOTOS),
            targetPreset = runCatching {
                TargetResolutionPreset.valueOf(obj.string("targetPreset").orEmpty())
            }.getOrDefault(TargetResolutionPreset.UHD_4K),
            customMinWidthPx = obj.int("customMinWidthPx")?.takeIf { it > 0 },
            customMinHeightPx = obj.int("customMinHeightPx")?.takeIf { it > 0 },
            orientationAware = obj.boolean("orientationAware") ?: true,
            resamplePolicy = runCatching {
                TargetResamplePolicy.valueOf(obj.string("resamplePolicy").orEmpty())
            }.getOrDefault(TargetResamplePolicy.EXACT_MINIMUM_FIT),
            tileSizeOption = runCatching {
                EnhancerTileSizeOption.valueOf(obj.string("tileSizeOption").orEmpty())
            }.getOrDefault(EnhancerTileSizeOption.AUTO),
            tileOverlapPx = (obj.int("tileOverlapPx") ?: 32).coerceIn(16, 64),
            alphaMode = runCatching {
                AlphaUpscaleMode.valueOf(obj.string("alphaMode").orEmpty())
            }.getOrDefault(AlphaUpscaleMode.PRESERVE_ALPHA),
            solidFillArgb = obj.long("solidFillArgb")?.toInt() ?: 0xFFFFFFFF.toInt(),
            enablePortraitEnhance = obj.boolean("enablePortraitEnhance") ?: false,
            portraitBlendStrength = (obj.double("portraitBlendStrength") ?: 0.85).toFloat().coerceIn(0.1f, 1.0f),
            enableBwColorize = obj.boolean("enableBwColorize") ?: false,
            colorizeSaturation = (obj.double("colorizeSaturation") ?: 1.0).toFloat().coerceIn(0.5f, 1.5f),
            enableBgRemoval = obj.boolean("enableBgRemoval") ?: false,
            bgRemovalSolidBackdrop = obj.boolean("bgRemovalSolidBackdrop") ?: false,
            bgRemovalBackdropArgb = obj.long("bgRemovalBackdropArgb")?.toInt() ?: 0xFFFFFFFF.toInt(),
            bgRemovalFeatherPx = (obj.int("bgRemovalFeatherPx") ?: 2).coerceIn(0, 24),
            bgRemovalExpandPx = (obj.int("bgRemovalExpandPx") ?: 0).coerceIn(-16, 16),
            outputFormat = runCatching {
                EnhancerOutputFormat.valueOf(obj.string("outputFormat").orEmpty())
            }.getOrDefault(EnhancerOutputFormat.PNG),
            qualityPreset = runCatching {
                EnhancerQualityPreset.valueOf(obj.string("qualityPreset").orEmpty())
            }.getOrDefault(EnhancerQualityPreset.HIGH_98),
            customQuality = (obj.int("customQuality") ?: 92).coerceIn(10, 100),
            preserveExifMetadata = obj.boolean("preserveExifMetadata") ?: true,
            preserveGpsTags = obj.boolean("preserveGpsTags") ?: false,
            executionBackend = runCatching {
                EnhancerExecutionBackend.valueOf(obj.string("executionBackend").orEmpty())
            }.getOrDefault(EnhancerExecutionBackend.ON_DEVICE_ONNX),
            superResModelOverrideId = obj.nonBlankString("superResModelOverrideId"),
            faceModelOverrideId = obj.nonBlankString("faceModelOverrideId"),
            colorizeModelOverrideId = obj.nonBlankString("colorizeModelOverrideId"),
            bgRemovalModelOverrideId = obj.nonBlankString("bgRemovalModelOverrideId"),
            preferHardwareAcceleration = obj.boolean("preferHardwareAcceleration") ?: true
        )
    }
}

data class EnhancerResolutionPlan(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val requiredScale: Double,
    val aiPassScales: List<Int>,
    val aiTotalScale: Int,
    val usesLanczosResample: Boolean,
    val skipUpscale: Boolean,
    val usesStreamedPipeline: Boolean,
    val previewSummary: String
)

data class EnhancerBatchItemSpec(
    val uriString: String,
    val displayName: String,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0
)

data class EnhancerBatchJobSpec(
    val summaryTitle: String,
    val items: List<EnhancerBatchItemSpec>,
    val config: EnhancerJobConfig
) {
    fun toJsonString(): String = JSONObject().apply {
        put("summaryTitle", summaryTitle)
        put("config", config.toJson())
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("uri", item.uriString)
                    put("name", item.displayName)
                    put("w", item.sourceWidth)
                    put("h", item.sourceHeight)
                }
            )
        }
        put("items", arr)
    }.toString()

    companion object {
        fun fromJsonString(raw: String): EnhancerBatchJobSpec {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("items") ?: JSONArray()
            val items = buildList {
                for (i in 0 until arr.length()) {
                    val itemObj = arr.optJSONObject(i) ?: continue
                    val uri = itemObj.optString("uri").takeIf { it.isNotBlank() } ?: continue
                    add(
                        EnhancerBatchItemSpec(
                            uriString = uri,
                            displayName = itemObj.optString("name", "image.png"),
                            sourceWidth = itemObj.optInt("w", 0),
                            sourceHeight = itemObj.optInt("h", 0)
                        )
                    )
                }
            }
            val cfgObj = obj.optJSONObject("config") ?: JSONObject()
            return EnhancerBatchJobSpec(
                summaryTitle = obj.optString("summaryTitle", "AI Image Enhancer Batch"),
                items = items,
                config = EnhancerJobConfig.fromJson(cfgObj)
            )
        }
    }
}

data class EnhancerRunResult(
    val exportedUri: Uri,
    val previewBitmap: Bitmap?,
    val outputWidth: Int,
    val outputHeight: Int,
    val resolutionPlan: EnhancerResolutionPlan,
    val engineSummary: String,
    val facesRestored: Int,
    val elapsedMs: Long
)
