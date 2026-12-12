package com.danielsapps.suite1337.core.ai.iopaint

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import java.util.Locale

enum class IOPaintModelFamily(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    ERASE_INPAINT("Object Erase", R.string.iopaint_family_erase),
    POWERPAINT("PowerPaint", R.string.iopaint_family_powerpaint),
    DIFFUSION_SD("Stable Diffusion", R.string.iopaint_family_sd),
    DIFFUSION_SDXL("SDXL", R.string.iopaint_family_sdxl),
    DIFFUSION_FLUX("Flux", R.string.iopaint_family_flux),
    OTHER_DIFFUSION("Diffusion", R.string.iopaint_family_other);

    companion object {
        fun classify(
            name: String,
            modelType: String = "",
            needPrompt: Boolean = false,
            supportPowerpaintV2: Boolean = false
        ): IOPaintModelFamily {
            val lower = name.trim().lowercase(Locale.US)
            val typeLower = modelType.trim().lowercase(Locale.US)
            return when {
                supportPowerpaintV2 || "powerpaint" in lower -> POWERPAINT
                "flux" in lower || "flux" in typeLower -> DIFFUSION_FLUX
                "sdxl" in lower || "sdxl" in typeLower || "xl" in typeLower -> DIFFUSION_SDXL
                lower in ERASE_MODEL_NAMES ||
                    typeLower == "inpaint" && !needPrompt ||
                    lower.startsWith("lama") ||
                    lower.startsWith("mat") ||
                    lower.startsWith("cv2") ||
                    lower.startsWith("fcf") ||
                    lower.startsWith("zits") ||
                    lower.startsWith("ldm") ||
                    lower.startsWith("manga") -> ERASE_INPAINT
                "sd" in lower || "stable-diffusion" in lower || "diffusers_sd" in typeLower -> DIFFUSION_SD
                needPrompt -> OTHER_DIFFUSION
                else -> ERASE_INPAINT
            }
        }

        private val ERASE_MODEL_NAMES = setOf(
            "lama",
            "anime-lama",
            "mat",
            "cv2",
            "fcf",
            "zits",
            "ldm",
            "manga",
            "migan"
        )
    }
}

data class IOPaintModelInfo(
    val name: String,
    val path: String = name,
    val modelType: String = "",
    val family: IOPaintModelFamily = IOPaintModelFamily.classify(name, modelType),
    val isEraseModel: Boolean = family == IOPaintModelFamily.ERASE_INPAINT,
    val needPrompt: Boolean = family != IOPaintModelFamily.ERASE_INPAINT,
    val supportStrength: Boolean = family != IOPaintModelFamily.ERASE_INPAINT,
    val supportOutpainting: Boolean = family != IOPaintModelFamily.ERASE_INPAINT,
    val supportControlnet: Boolean = false,
    val supportBrushnet: Boolean = false,
    val supportPowerpaintV2: Boolean = family == IOPaintModelFamily.POWERPAINT,
    val supportLcmLora: Boolean = false
) {
    val supportsPromptGuidance: Boolean
        get() = needPrompt ||
            family == IOPaintModelFamily.POWERPAINT ||
            family == IOPaintModelFamily.DIFFUSION_SD ||
            family == IOPaintModelFamily.DIFFUSION_SDXL ||
            family == IOPaintModelFamily.DIFFUSION_FLUX ||
            family == IOPaintModelFamily.OTHER_DIFFUSION

    val supportsOutpainting: Boolean
        get() = supportOutpainting ||
            family == IOPaintModelFamily.POWERPAINT ||
            family == IOPaintModelFamily.DIFFUSION_SD ||
            family == IOPaintModelFamily.DIFFUSION_SDXL ||
            family == IOPaintModelFamily.DIFFUSION_FLUX
}

enum class IOPaintPluginKind(
    val defaultApiName: String,
    val displayLabel: String,
    @param:StringRes @get:StringRes val displayLabelRes: Int
) {
    REMOVE_BG("RemoveBG", "Remove Background", R.string.iopaint_plugin_remove_bg),
    REALESRGAN("RealESRGAN", "RealESRGAN Upscale", R.string.iopaint_plugin_realesrgan),
    GFPGAN("GFPGAN", "GFPGAN Face Restore", R.string.iopaint_plugin_gfpgan),
    RESTOREFORMER("RestoreFormer", "RestoreFormer Face", R.string.iopaint_plugin_restoreformer),
    INTERACTIVE_SEG("InteractiveSeg", "Interactive SAM Seg", R.string.iopaint_plugin_interactive_seg),
    OTHER("", "Plugin", R.string.iopaint_plugin_other);

    companion object {
        fun fromServerName(raw: String): IOPaintPluginKind {
            val lower = raw.trim().lowercase(Locale.US).replace("-", "").replace("_", "")
            return when {
                "removebg" in lower -> REMOVE_BG
                "realesrgan" in lower -> REALESRGAN
                "gfpgan" in lower -> GFPGAN
                "restoreformer" in lower -> RESTOREFORMER
                "interactiveseg" in lower || lower == "sam" -> INTERACTIVE_SEG
                else -> OTHER
            }
        }
    }
}

data class IOPaintPluginInfo(
    val name: String,
    val kind: IOPaintPluginKind,
    val supportGenImage: Boolean,
    val supportGenMask: Boolean
)

data class IOPaintServerCapabilities(
    val activeModel: IOPaintModelInfo? = null,
    val availableModels: List<IOPaintModelInfo> = emptyList(),
    val plugins: List<IOPaintPluginInfo> = emptyList(),
    val samplers: List<String> = emptyList(),
    val removeBgModel: String? = null,
    val removeBgModels: List<String> = emptyList(),
    val realesrganModel: String? = null,
    val realesrganModels: List<String> = emptyList(),
    val interactiveSegModel: String? = null,
    val interactiveSegModels: List<String> = emptyList(),
    val disableModelSwitch: Boolean = false,
    val device: String? = null,
    val vramUsedBytes: Long? = null,
    val vramTotalBytes: Long? = null,
    val resolvedTier: TwoTierConnectionState = TwoTierConnectionState.UNREACHABLE,
    val fetchedAtMs: Long = 0L
) {
    fun pluginFor(kind: IOPaintPluginKind): IOPaintPluginInfo? =
        plugins.firstOrNull { it.kind == kind }

    val hasRemoveBg: Boolean
        get() = pluginFor(IOPaintPluginKind.REMOVE_BG) != null

    val hasRealEsrgan: Boolean
        get() = pluginFor(IOPaintPluginKind.REALESRGAN) != null

    val hasGfpgan: Boolean
        get() = pluginFor(IOPaintPluginKind.GFPGAN) != null

    val hasRestoreFormer: Boolean
        get() = pluginFor(IOPaintPluginKind.RESTOREFORMER) != null

    val hasInteractiveSeg: Boolean
        get() = pluginFor(IOPaintPluginKind.INTERACTIVE_SEG) != null
}

enum class IOPaintHdStrategy(
    val apiValue: String,
    val label: String
) {
    ORIGINAL("Original", "Original"),
    RESIZE("Resize", "Resize"),
    CROP("Crop", "Crop")
}

enum class IOPaintPowerPaintTask(
    val apiValue: String,
    val label: String
) {
    OBJECT_REMOVE("object-remove", "Object Remove"),
    TEXT_GUIDED("text-guided", "Text Guided"),
    CONTEXT_AWARE("context-aware", "Context Aware"),
    SHAPE_GUIDED("shape-guided", "Shape Guided"),
    OUTPAINT("outpaint", "Outpaint")
}

data class OutpaintPadding(
    val topPx: Int = 0,
    val bottomPx: Int = 0,
    val leftPx: Int = 0,
    val rightPx: Int = 0
) {
    val hasAnyExpansion: Boolean
        get() = topPx > 0 || bottomPx > 0 || leftPx > 0 || rightPx > 0

    fun toExtenderGeometry(sourceWidth: Int, sourceHeight: Int): ExtenderGeometry {
        val safeL = leftPx.coerceAtLeast(0)
        val safeT = topPx.coerceAtLeast(0)
        val safeR = rightPx.coerceAtLeast(0)
        val safeB = bottomPx.coerceAtLeast(0)
        return ExtenderGeometry(
            extenderX = -safeL,
            extenderY = -safeT,
            extenderWidth = sourceWidth.coerceAtLeast(1) + safeL + safeR,
            extenderHeight = sourceHeight.coerceAtLeast(1) + safeT + safeB
        )
    }

    fun scaled(scaleFactor: Float): OutpaintPadding {
        val s = scaleFactor.coerceIn(0.05f, 1f)
        return OutpaintPadding(
            topPx = (topPx * s).toInt(),
            bottomPx = (bottomPx * s).toInt(),
            leftPx = (leftPx * s).toInt(),
            rightPx = (rightPx * s).toInt()
        )
    }
}

data class ExtenderGeometry(
    val extenderX: Int,
    val extenderY: Int,
    val extenderWidth: Int,
    val extenderHeight: Int
)

data class IOPaintInpaintParams(
    val prompt: String = "",
    val negativePrompt: String = "",
    val seed: Long = -1L,
    val steps: Int = 28,
    val guidanceScale: Float = 7.5f,
    val sdStrength: Float = 0.85f,
    val sampler: String = "DPM++ 2M Karras",
    val hdStrategy: IOPaintHdStrategy = IOPaintHdStrategy.CROP,
    val hdResizeLimit: Int = 1280,
    val hdCropMargin: Int = 128,
    val hdCropTriggerSize: Int = 800,
    val maskBlurPx: Int = 4,
    val keepUnmaskedArea: Boolean = true,
    val matchHistograms: Boolean = false,
    val powerPaintTask: IOPaintPowerPaintTask = IOPaintPowerPaintTask.TEXT_GUIDED,
    val useExtender: Boolean = false,
    val extenderX: Int = 0,
    val extenderY: Int = 0,
    val extenderWidth: Int = 0,
    val extenderHeight: Int = 0
)

data class IOPaintInteractiveClick(
    val xPx: Int,
    val yPx: Int,
    val isPositive: Boolean = true
)

data class IOPaintImageResponse(
    val imageBytes: ByteArray,
    val mimeType: String,
    val usedSeed: Long?,
    val resolvedTier: TwoTierConnectionState,
    val elapsedMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is IOPaintImageResponse) return false
        return imageBytes.contentEquals(other.imageBytes) &&
            mimeType == other.mimeType &&
            usedSeed == other.usedSeed &&
            resolvedTier == other.resolvedTier &&
            elapsedMs == other.elapsedMs
    }

    override fun hashCode(): Int {
        var result = imageBytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + (usedSeed?.hashCode() ?: 0)
        result = 31 * result + resolvedTier.hashCode()
        result = 31 * result + elapsedMs.hashCode()
        return result
    }
}

enum class IOPaintStudioMode(val label: String) {
    OBJECT_REMOVAL("Object Erase"),
    GUIDED_INPAINT("Guided Inpaint"),
    OUTPAINT("Outpaint"),
    PLUGINS("Plugins"),
    BATCH_QUEUE("Batch Queue")
}

enum class IOPaintBatchOperation(val label: String) {
    OBJECT_REMOVAL("Batch Object Removal"),
    UPSCALE_REALESRGAN("Batch RealESRGAN Upscale"),
    REMOVE_BG("Batch RemoveBG"),
    FACE_RESTORE("Batch Face Restore");

    companion object {
        fun fromName(raw: String?): IOPaintBatchOperation =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: UPSCALE_REALESRGAN
    }
}

data class IOPaintBatchItemSpec(
    val uriString: String,
    val displayName: String
)

data class IOPaintBatchJobSpec(
    val items: List<IOPaintBatchItemSpec>,
    val operation: IOPaintBatchOperation,
    val modelName: String? = null,
    val pluginName: String? = null,
    val upscaleFactor: Float = 2.0f,
    val templateMaskFilePath: String? = null,
    val hdStrategy: IOPaintHdStrategy = IOPaintHdStrategy.CROP,
    val hdResizeLimit: Int = 1280,
    val hdCropMargin: Int = 128,
    val hdCropTriggerSize: Int = 800,
    val exportFormatName: String = "PNG",
    val preserveExifMetadata: Boolean = true
) {
    val summaryTitle: String
        get() = if (items.size > 1) {
            "IOPaint ${operation.label} (${items.size} items)"
        } else {
            "IOPaint ${operation.label}: ${items.firstOrNull()?.displayName ?: "Image"}"
        }

    fun toJsonString(): String {
        val root = ImmichJson.obj(
            "operation" to operation.name,
            "modelName" to modelName,
            "pluginName" to pluginName,
            "upscaleFactor" to upscaleFactor.toDouble(),
            "templateMaskFilePath" to templateMaskFilePath,
            "hdStrategy" to hdStrategy.name,
            "hdResizeLimit" to hdResizeLimit,
            "hdCropMargin" to hdCropMargin,
            "hdCropTriggerSize" to hdCropTriggerSize,
            "exportFormatName" to exportFormatName,
            "preserveExifMetadata" to preserveExifMetadata,
            "items" to items.map { item ->
                mapOf(
                    "uri" to item.uriString,
                    "name" to item.displayName
                )
            }
        )
        return ImmichJson.stringify(root)
    }

    companion object {
        fun fromJsonString(raw: String): IOPaintBatchJobSpec {
            val obj = ImmichJson.parseObjectOrNull(raw)
                ?: throw IllegalArgumentException("Malformed IOPaint batch job JSON")
            val op = IOPaintBatchOperation.fromName(obj.nonBlankString("operation"))
            val hd = obj.nonBlankString("hdStrategy")?.let { name ->
                runCatching { IOPaintHdStrategy.valueOf(name) }.getOrNull()
            } ?: IOPaintHdStrategy.CROP
            val itemsList = obj.array("items")?.objects()?.mapNotNull { itemObj ->
                val uri = itemObj.nonBlankString("uri") ?: return@mapNotNull null
                val name = itemObj.nonBlankString("name") ?: "photo"
                IOPaintBatchItemSpec(uriString = uri, displayName = name)
            }.orEmpty()

            return IOPaintBatchJobSpec(
                items = itemsList,
                operation = op,
                modelName = obj.nonBlankString("modelName"),
                pluginName = obj.nonBlankString("pluginName"),
                upscaleFactor = (obj.double("upscaleFactor")?.toFloat() ?: 2.0f).coerceIn(1f, 4f),
                templateMaskFilePath = obj.nonBlankString("templateMaskFilePath"),
                hdStrategy = hd,
                hdResizeLimit = (obj.int("hdResizeLimit") ?: 1280).coerceIn(256, 4096),
                hdCropMargin = (obj.int("hdCropMargin") ?: 128).coerceIn(32, 512),
                hdCropTriggerSize = (obj.int("hdCropTriggerSize") ?: 800).coerceIn(256, 4096),
                exportFormatName = obj.nonBlankString("exportFormatName") ?: "PNG",
                preserveExifMetadata = obj.boolean("preserveExifMetadata") ?: true
            )
        }
    }
}
