package com.danielsapps.suite1337.core.workflow

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import com.danielsapps.suite1337.core.ui.UiText
import java.util.UUID

enum class WorkflowRemoteFallbackPolicy(
    val id: String,
    val label: String,
    val description: String,
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val descriptionRes: Int,
) {
    PAUSE_QUEUE(
        id = "pause_queue",
        label = "Pause Queue",
        description = "Pause batch cleanly at this step when server is unreachable until reconnected",
        labelRes = R.string.workflow_fallback_pause,
        descriptionRes = R.string.workflow_fallback_pause_desc,
    ),
    FALLBACK_TO_LOCAL_ONNX(
        id = "fallback_local_onnx",
        label = "Fallback to Local ONNX",
        description = "Substitute offline on-device ONNX / AI Enhancer when remote server is unreachable",
        labelRes = R.string.workflow_fallback_local,
        descriptionRes = R.string.workflow_fallback_local_desc,
    ),
    SKIP_STEP(
        id = "skip_step",
        label = "Skip Unreachable Step",
        description = "Skip this remote step with a warning and continue remaining steps",
        labelRes = R.string.workflow_fallback_skip,
        descriptionRes = R.string.workflow_fallback_skip_desc,
    ),
    FAIL_ITEM(
        id = "fail_item",
        label = "Fail Current Item",
        description = "Mark current item failed if server is unreachable and continue batch",
        labelRes = R.string.workflow_fallback_fail,
        descriptionRes = R.string.workflow_fallback_fail_desc,
    );

    companion object {
        fun fromId(raw: String?): WorkflowRemoteFallbackPolicy =
            entries.firstOrNull { it.id == raw || it.name == raw } ?: PAUSE_QUEUE
    }
}

enum class WorkflowAutoMaskMode(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int,
) {
    SUBJECT_CUTOUT_MASK("Subject Cutout Mask", R.string.workflow_automask_subject),
    CENTER_TAP_SAM("MobileSAM Center Subject", R.string.workflow_automask_sam),
}

enum class WorkflowUploadTargetType(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int,
) {
    IMMICH("Immich Upload", R.string.workflow_upload_immich),
    SMB("SMB Share Upload", R.string.workflow_upload_smb),
    GOOGLE_DRIVE("Google Drive Upload", R.string.workflow_upload_gdrive),
    FOLDER_SYNC_PROFILE("Folder Sync Profile", R.string.workflow_upload_sync_profile),
}

sealed interface WorkflowStepSpec {
    val stepId: String
    val enabled: Boolean
    val label: String

    data class LocalAutoMaskStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "Local Auto-Mask",
        val mode: WorkflowAutoMaskMode = WorkflowAutoMaskMode.SUBJECT_CUTOUT_MASK,
        val dilationPx: Int = 4,
        val featherPx: Int = 4,
        val invertMask: Boolean = false,
    ) : WorkflowStepSpec

    data class RemoteIOPaintStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "IOPaint Cleanup / Inpaint",
        val prompt: String = "",
        val negativePrompt: String = "",
        val sdStrength: Float = 0.85f,
        val sdSteps: Int = 24,
        val guidanceScale: Float = 7.5f,
        val useActiveMask: Boolean = true,
        val fallbackPolicyOverride: WorkflowRemoteFallbackPolicy? = null,
    ) : WorkflowStepSpec

    data class RemoteSnapOtterStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "SnapOtter Pipeline",
        val pipelineId: String = "restore_photo",
        val pipelineName: String = "Photo & Face Restore",
        val categoryId: String = "restoration",
        val endpointPath: String = "/api/v1/pipelines/restore_photo/run",
        val transportId: String = "MULTIPART",
        val requiresMask: Boolean = false,
        val supportsMask: Boolean = true,
        val paramValues: Map<String, String> = emptyMap(),
        val fallbackPolicyOverride: WorkflowRemoteFallbackPolicy? = null,
    ) : WorkflowStepSpec

    data class AiEnhancerStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "AI Image Enhancer",
        val config: EnhancerJobConfig = EnhancerJobConfig(),
    ) : WorkflowStepSpec

    data class MediaTransformStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "Media Transform",
        val maxLongEdgePx: Int? = null,
        val rotationDegrees: Int = 0,
        val outputFormat: LocalAiExportFormat = LocalAiExportFormat.PNG,
        val jpegWebpQuality: Int = 94,
    ) : WorkflowStepSpec

    data class ExifSaveStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "Extended EXIF Save",
        val exportFormat: LocalAiExportFormat = LocalAiExportFormat.PNG,
        val preserveExtendedExif: Boolean = true,
        val preserveGps: Boolean = false,
        val filenameSuffix: String = "workflow",
    ) : WorkflowStepSpec

    data class RemoteUploadOrSyncStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "Remote Upload / Sync",
        val targetType: WorkflowUploadTargetType = WorkflowUploadTargetType.IMMICH,
        val syncProfileId: String? = null,
        val remoteFolderPath: String = "",
        val allowCellularOverride: Boolean = false,
        val fallbackPolicyOverride: WorkflowRemoteFallbackPolicy? = null,
    ) : WorkflowStepSpec

    data class NextcloudTaskProcessingStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "Nextcloud TaskProcessing",
        val taskTypeId: String = "core:text2text:summarize",
        val taskTypeName: String = "Nextcloud Assistant Task",
        val promptInput: String = "",
        val fallbackPolicyOverride: WorkflowRemoteFallbackPolicy? = null,
    ) : WorkflowStepSpec

    data class RemoteComfyUiStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "ComfyUI Workflow",
        val workflowTemplateJson: String = com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiWorkflowNodeBinder.DEFAULT_IMG2IMG_API_JSON,
        val templateName: String = "Built-in Image to Image",
        val positivePrompt: String = "",
        val negativePrompt: String = "",
        val steps: Int = 24,
        val cfgScale: Float = 7.0f,
        val denoiseStrength: Float = 0.70f,
        val useActiveMask: Boolean = true,
        val fallbackPolicyOverride: WorkflowRemoteFallbackPolicy? = null,
    ) : WorkflowStepSpec

    data class RemoteSdWebUiForgeStep(
        override val stepId: String = UUID.randomUUID().toString(),
        override val enabled: Boolean = true,
        override val label: String = "SD WebUI / Forge",
        val positivePrompt: String = "",
        val negativePrompt: String = "",
        val steps: Int = 24,
        val cfgScale: Float = 7.0f,
        val denoiseStrength: Float = 0.70f,
        val checkpointOverride: String = "",
        val useActiveMask: Boolean = true,
        val fallbackPolicyOverride: WorkflowRemoteFallbackPolicy? = null,
    ) : WorkflowStepSpec
}

data class WorkflowPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String = "",
    val steps: List<WorkflowStepSpec>,
    val defaultFallbackPolicy: WorkflowRemoteFallbackPolicy = WorkflowRemoteFallbackPolicy.PAUSE_QUEUE,
    val preserveIntermediateExif: Boolean = true,
    val isBuiltIn: Boolean = false,
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
    @param:StringRes @get:StringRes val descriptionRes: Int? = null,
) {
    val descriptionUiText: UiText
        get() = if (isBuiltIn && descriptionRes != null && descriptionRes != 0) {
            UiText.StringResource(descriptionRes)
        } else {
            UiText.DynamicString(description)
        }
}

data class WorkflowBatchInputItem(
    val itemId: String = UUID.randomUUID().toString(),
    val uriString: String,
    val displayName: String,
    val bucketId: String? = null,
    val startStepIndex: Int = 0,
)

data class WorkflowBatchJobSpec(
    val batchId: String = UUID.randomUUID().toString(),
    val preset: WorkflowPreset,
    val items: List<WorkflowBatchInputItem>,
) {
    val summaryTitle: String
        get() = if (items.size <= 1) {
            "Workflow: ${preset.name}"
        } else {
            "Workflow (${items.size}): ${preset.name}"
        }

    fun toJsonString(): String = WorkflowJsonCodec.encodeBatchJobSpec(this)

    companion object {
        fun fromJsonString(raw: String): WorkflowBatchJobSpec? =
            WorkflowJsonCodec.decodeBatchJobSpec(raw)
    }
}

object WorkflowJsonCodec {

    fun encodePresetsList(presets: List<WorkflowPreset>): String =
        ImmichJson.stringify(ImmichJson.arr(presets.map(::encodePresetToObj)))

    fun decodePresetsList(rawJson: String): List<WorkflowPreset> =
        ImmichJson.parseArrayOrNull(rawJson)?.objects()
            ?.mapNotNull(::decodePresetFromObj)
            .orEmpty()

    fun encodePreset(preset: WorkflowPreset): String =
        ImmichJson.stringify(encodePresetToObj(preset))

    fun decodePreset(rawJson: String): WorkflowPreset? =
        ImmichJson.parseObjectOrNull(rawJson)?.let(::decodePresetFromObj)

    fun encodeBatchJobSpec(spec: WorkflowBatchJobSpec): String =
        ImmichJson.stringify(
            ImmichJson.obj(
                "batchId" to spec.batchId,
                "preset" to encodePresetToObj(spec.preset),
                "items" to ImmichJson.arr(spec.items.map { item ->
                    ImmichJson.obj(
                        "itemId" to item.itemId,
                        "uriString" to item.uriString,
                        "displayName" to item.displayName,
                        "bucketId" to item.bucketId,
                        "startStepIndex" to item.startStepIndex,
                    )
                }),
            ),
        )

    fun decodeBatchJobSpec(rawJson: String): WorkflowBatchJobSpec? {
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val preset = root.obj("preset")?.let(::decodePresetFromObj) ?: return null
        val items = root.array("items")?.objects()?.mapNotNull { obj ->
            val uri = obj.nonBlankString("uriString") ?: return@mapNotNull null
            WorkflowBatchInputItem(
                itemId = obj.nonBlankString("itemId") ?: UUID.randomUUID().toString(),
                uriString = uri,
                displayName = obj.nonBlankString("displayName") ?: "Media item",
                bucketId = obj.nonBlankString("bucketId"),
                startStepIndex = (obj.int("startStepIndex") ?: 0).coerceAtLeast(0),
            )
        }.orEmpty()
        if (items.isEmpty()) return null
        return WorkflowBatchJobSpec(
            batchId = root.nonBlankString("batchId") ?: UUID.randomUUID().toString(),
            preset = preset,
            items = items,
        )
    }

    fun encodePresetToObj(preset: WorkflowPreset): ImmichJsonObject = ImmichJson.obj(
        "id" to preset.id,
        "name" to preset.name,
        "description" to preset.description,
        "defaultFallbackPolicy" to preset.defaultFallbackPolicy.id,
        "preserveIntermediateExif" to preset.preserveIntermediateExif,
        "isBuiltIn" to preset.isBuiltIn,
        "updatedAtEpochMs" to preset.updatedAtEpochMs,
        "steps" to ImmichJson.arr(preset.steps.map(::encodeStepToObj)),
    )

    fun decodePresetFromObj(obj: ImmichJsonObject): WorkflowPreset? {
        val id = obj.nonBlankString("id") ?: return null
        val name = obj.nonBlankString("name") ?: return null
        val steps = obj.array("steps")?.objects()?.mapNotNull(::decodeStepFromObj).orEmpty()
        return WorkflowPreset(
            id = id,
            name = name,
            description = obj.string("description").orEmpty(),
            steps = steps,
            defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.fromId(obj.string("defaultFallbackPolicy")),
            preserveIntermediateExif = obj.boolean("preserveIntermediateExif") ?: true,
            isBuiltIn = obj.boolean("isBuiltIn") ?: false,
            updatedAtEpochMs = obj.long("updatedAtEpochMs") ?: 0L,
        )
    }

    fun encodeStepToObj(step: WorkflowStepSpec): ImmichJsonObject = when (step) {
        is WorkflowStepSpec.LocalAutoMaskStep -> ImmichJson.obj(
            "type" to TYPE_LOCAL_AUTO_MASK,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "mode" to step.mode.name,
            "dilationPx" to step.dilationPx,
            "featherPx" to step.featherPx,
            "invertMask" to step.invertMask,
        )

        is WorkflowStepSpec.RemoteIOPaintStep -> ImmichJson.obj(
            "type" to TYPE_REMOTE_IOPAINT,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "prompt" to step.prompt,
            "negativePrompt" to step.negativePrompt,
            "sdStrength" to step.sdStrength.toDouble(),
            "sdSteps" to step.sdSteps,
            "guidanceScale" to step.guidanceScale.toDouble(),
            "useActiveMask" to step.useActiveMask,
            "fallbackPolicyOverride" to step.fallbackPolicyOverride?.id,
        )

        is WorkflowStepSpec.RemoteSnapOtterStep -> {
            val paramPairs = step.paramValues.entries.map { (k, v) -> k to v }.toTypedArray()
            ImmichJson.obj(
                "type" to TYPE_REMOTE_SNAPOTTER,
                "stepId" to step.stepId,
                "enabled" to step.enabled,
                "label" to step.label,
                "pipelineId" to step.pipelineId,
                "pipelineName" to step.pipelineName,
                "categoryId" to step.categoryId,
                "endpointPath" to step.endpointPath,
                "transportId" to step.transportId,
                "requiresMask" to step.requiresMask,
                "supportsMask" to step.supportsMask,
                "paramValues" to ImmichJson.obj(*paramPairs),
                "fallbackPolicyOverride" to step.fallbackPolicyOverride?.id,
            )
        }

        is WorkflowStepSpec.AiEnhancerStep -> ImmichJson.obj(
            "type" to TYPE_AI_ENHANCER,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "config" to EnhancerJobConfig.toImmichJson(step.config),
        )

        is WorkflowStepSpec.MediaTransformStep -> ImmichJson.obj(
            "type" to TYPE_MEDIA_TRANSFORM,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "maxLongEdgePx" to step.maxLongEdgePx,
            "rotationDegrees" to step.rotationDegrees,
            "outputFormat" to step.outputFormat.name,
            "jpegWebpQuality" to step.jpegWebpQuality,
        )

        is WorkflowStepSpec.ExifSaveStep -> ImmichJson.obj(
            "type" to TYPE_EXIF_SAVE,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "exportFormat" to step.exportFormat.name,
            "preserveExtendedExif" to step.preserveExtendedExif,
            "preserveGps" to step.preserveGps,
            "filenameSuffix" to step.filenameSuffix,
        )

        is WorkflowStepSpec.RemoteUploadOrSyncStep -> ImmichJson.obj(
            "type" to TYPE_REMOTE_UPLOAD_SYNC,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "targetType" to step.targetType.name,
            "syncProfileId" to step.syncProfileId,
            "remoteFolderPath" to step.remoteFolderPath,
            "allowCellularOverride" to step.allowCellularOverride,
            "fallbackPolicyOverride" to step.fallbackPolicyOverride?.id,
        )

        is WorkflowStepSpec.NextcloudTaskProcessingStep -> ImmichJson.obj(
            "type" to TYPE_NEXTCLOUD_TASKPROCESSING,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "taskTypeId" to step.taskTypeId,
            "taskTypeName" to step.taskTypeName,
            "promptInput" to step.promptInput,
            "fallbackPolicyOverride" to step.fallbackPolicyOverride?.id,
        )

        is WorkflowStepSpec.RemoteComfyUiStep -> ImmichJson.obj(
            "type" to TYPE_REMOTE_COMFYUI,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "workflowTemplateJson" to step.workflowTemplateJson,
            "templateName" to step.templateName,
            "positivePrompt" to step.positivePrompt,
            "negativePrompt" to step.negativePrompt,
            "steps" to step.steps,
            "cfgScale" to step.cfgScale.toDouble(),
            "denoiseStrength" to step.denoiseStrength.toDouble(),
            "useActiveMask" to step.useActiveMask,
            "fallbackPolicyOverride" to step.fallbackPolicyOverride?.id,
        )

        is WorkflowStepSpec.RemoteSdWebUiForgeStep -> ImmichJson.obj(
            "type" to TYPE_REMOTE_SD_FORGE,
            "stepId" to step.stepId,
            "enabled" to step.enabled,
            "label" to step.label,
            "positivePrompt" to step.positivePrompt,
            "negativePrompt" to step.negativePrompt,
            "steps" to step.steps,
            "cfgScale" to step.cfgScale.toDouble(),
            "denoiseStrength" to step.denoiseStrength.toDouble(),
            "checkpointOverride" to step.checkpointOverride,
            "useActiveMask" to step.useActiveMask,
            "fallbackPolicyOverride" to step.fallbackPolicyOverride?.id,
        )
    }

    fun decodeStepFromObj(obj: ImmichJsonObject): WorkflowStepSpec? {
        val type = obj.nonBlankString("type") ?: return null
        val stepId = obj.nonBlankString("stepId") ?: UUID.randomUUID().toString()
        val enabled = obj.boolean("enabled") ?: true
        val label = obj.nonBlankString("label")

        return when (type) {
            TYPE_LOCAL_AUTO_MASK -> WorkflowStepSpec.LocalAutoMaskStep(
                stepId = stepId,
                enabled = enabled,
                label = label ?: "Local Auto-Mask",
                mode = runCatching { WorkflowAutoMaskMode.valueOf(obj.string("mode").orEmpty()) }
                    .getOrDefault(WorkflowAutoMaskMode.SUBJECT_CUTOUT_MASK),
                dilationPx = (obj.int("dilationPx") ?: 4).coerceIn(-24, 32),
                featherPx = (obj.int("featherPx") ?: 4).coerceIn(0, 48),
                invertMask = obj.boolean("invertMask") ?: false,
            )

            TYPE_REMOTE_IOPAINT -> WorkflowStepSpec.RemoteIOPaintStep(
                stepId = stepId,
                enabled = enabled,
                label = label ?: "IOPaint Cleanup / Inpaint",
                prompt = obj.string("prompt").orEmpty(),
                negativePrompt = obj.string("negativePrompt").orEmpty(),
                sdStrength = (obj.double("sdStrength") ?: 0.85).toFloat().coerceIn(0.05f, 1.0f),
                sdSteps = (obj.int("sdSteps") ?: 24).coerceIn(5, 80),
                guidanceScale = (obj.double("guidanceScale") ?: 7.5).toFloat().coerceIn(1f, 20f),
                useActiveMask = obj.boolean("useActiveMask") ?: true,
                fallbackPolicyOverride = obj.nonBlankString("fallbackPolicyOverride")
                    ?.let(WorkflowRemoteFallbackPolicy::fromId),
            )

            TYPE_REMOTE_SNAPOTTER -> {
                val pObj = obj.obj("paramValues")
                val params = if (pObj != null) {
                    buildMap {
                        for ((k, el) in pObj.fields) {
                            el.asTextOrNull()?.let { put(k, it) }
                        }
                    }
                } else {
                    emptyMap()
                }
                WorkflowStepSpec.RemoteSnapOtterStep(
                    stepId = stepId,
                    enabled = enabled,
                    label = label ?: "SnapOtter Pipeline",
                    pipelineId = obj.nonBlankString("pipelineId") ?: "restore_photo",
                    pipelineName = obj.nonBlankString("pipelineName") ?: "Photo & Face Restore",
                    categoryId = obj.nonBlankString("categoryId") ?: "restoration",
                    endpointPath = obj.nonBlankString("endpointPath") ?: "/api/v1/pipelines/restore_photo/run",
                    transportId = obj.nonBlankString("transportId") ?: "MULTIPART",
                    requiresMask = obj.boolean("requiresMask") ?: false,
                    supportsMask = obj.boolean("supportsMask") ?: true,
                    paramValues = params,
                    fallbackPolicyOverride = obj.nonBlankString("fallbackPolicyOverride")
                        ?.let(WorkflowRemoteFallbackPolicy::fromId),
                )
            }

            TYPE_AI_ENHANCER -> {
                val cfgObj = obj.obj("config")
                val config = cfgObj?.let(EnhancerJobConfig::fromImmichJson) ?: EnhancerJobConfig()
                WorkflowStepSpec.AiEnhancerStep(
                    stepId = stepId,
                    enabled = enabled,
                    label = label ?: "AI Image Enhancer",
                    config = config,
                )
            }

            TYPE_MEDIA_TRANSFORM -> WorkflowStepSpec.MediaTransformStep(
                stepId = stepId,
                enabled = enabled,
                label = label ?: "Media Transform",
                maxLongEdgePx = obj.int("maxLongEdgePx")?.takeIf { it >= 64 },
                rotationDegrees = obj.int("rotationDegrees") ?: 0,
                outputFormat = runCatching { LocalAiExportFormat.valueOf(obj.string("outputFormat").orEmpty()) }
                    .getOrDefault(LocalAiExportFormat.PNG),
                jpegWebpQuality = (obj.int("jpegWebpQuality") ?: 94).coerceIn(10, 100),
            )

            TYPE_EXIF_SAVE -> WorkflowStepSpec.ExifSaveStep(
                stepId = stepId,
                enabled = enabled,
                label = label ?: "Extended EXIF Save",
                exportFormat = runCatching { LocalAiExportFormat.valueOf(obj.string("exportFormat").orEmpty()) }
                    .getOrDefault(LocalAiExportFormat.PNG),
                preserveExtendedExif = obj.boolean("preserveExtendedExif") ?: true,
                preserveGps = obj.boolean("preserveGps") ?: false,
                filenameSuffix = obj.nonBlankString("filenameSuffix") ?: "workflow",
            )

            TYPE_REMOTE_UPLOAD_SYNC -> WorkflowStepSpec.RemoteUploadOrSyncStep(
                stepId = stepId,
                enabled = enabled,
                label = label ?: "Remote Upload / Sync",
                targetType = runCatching { WorkflowUploadTargetType.valueOf(obj.string("targetType").orEmpty()) }
                    .getOrDefault(WorkflowUploadTargetType.IMMICH),
                syncProfileId = obj.nonBlankString("syncProfileId"),
                remoteFolderPath = obj.string("remoteFolderPath").orEmpty(),
                allowCellularOverride = obj.boolean("allowCellularOverride") ?: false,
                fallbackPolicyOverride = obj.nonBlankString("fallbackPolicyOverride")
                    ?.let(WorkflowRemoteFallbackPolicy::fromId),
            )

            TYPE_NEXTCLOUD_TASKPROCESSING -> WorkflowStepSpec.NextcloudTaskProcessingStep(
                stepId = stepId,
                enabled = enabled,
                label = label ?: "Nextcloud TaskProcessing",
                taskTypeId = obj.nonBlankString("taskTypeId") ?: "core:text2text:summarize",
                taskTypeName = obj.nonBlankString("taskTypeName") ?: "Nextcloud Assistant Task",
                promptInput = obj.string("promptInput").orEmpty(),
                fallbackPolicyOverride = obj.nonBlankString("fallbackPolicyOverride")
                    ?.let(WorkflowRemoteFallbackPolicy::fromId),
            )

            TYPE_REMOTE_COMFYUI -> WorkflowStepSpec.RemoteComfyUiStep(
                stepId = stepId,
                enabled = enabled,
                label = label ?: "ComfyUI Workflow",
                workflowTemplateJson = obj.nonBlankString("workflowTemplateJson")
                    ?: com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiWorkflowNodeBinder.DEFAULT_IMG2IMG_API_JSON,
                templateName = obj.nonBlankString("templateName") ?: "Built-in Image to Image",
                positivePrompt = obj.string("positivePrompt").orEmpty(),
                negativePrompt = obj.string("negativePrompt").orEmpty(),
                steps = (obj.int("steps") ?: 24).coerceIn(1, 150),
                cfgScale = (obj.double("cfgScale") ?: 7.0).toFloat().coerceIn(0.5f, 30f),
                denoiseStrength = (obj.double("denoiseStrength") ?: 0.70).toFloat().coerceIn(0.01f, 1.0f),
                useActiveMask = obj.boolean("useActiveMask") ?: true,
                fallbackPolicyOverride = obj.nonBlankString("fallbackPolicyOverride")
                    ?.let(WorkflowRemoteFallbackPolicy::fromId),
            )

            TYPE_REMOTE_SD_FORGE -> WorkflowStepSpec.RemoteSdWebUiForgeStep(
                stepId = stepId,
                enabled = enabled,
                label = label ?: "SD WebUI / Forge",
                positivePrompt = obj.string("positivePrompt").orEmpty(),
                negativePrompt = obj.string("negativePrompt").orEmpty(),
                steps = (obj.int("steps") ?: 24).coerceIn(1, 150),
                cfgScale = (obj.double("cfgScale") ?: 7.0).toFloat().coerceIn(0.5f, 30f),
                denoiseStrength = (obj.double("denoiseStrength") ?: 0.70).toFloat().coerceIn(0.01f, 1.0f),
                checkpointOverride = obj.string("checkpointOverride").orEmpty(),
                useActiveMask = obj.boolean("useActiveMask") ?: true,
                fallbackPolicyOverride = obj.nonBlankString("fallbackPolicyOverride")
                    ?.let(WorkflowRemoteFallbackPolicy::fromId),
            )

            else -> null
        }
    }

    private fun ImmichJsonElement.asTextOrNull(): String? = when (this) {
        is ImmichJsonPrimitive -> asString
        else -> null
    }

    private const val TYPE_LOCAL_AUTO_MASK = "local_auto_mask"
    private const val TYPE_REMOTE_IOPAINT = "remote_iopaint"
    private const val TYPE_REMOTE_SNAPOTTER = "remote_snapotter"
    private const val TYPE_AI_ENHANCER = "ai_enhancer"
    private const val TYPE_MEDIA_TRANSFORM = "media_transform"
    private const val TYPE_EXIF_SAVE = "exif_save"
    private const val TYPE_REMOTE_UPLOAD_SYNC = "remote_upload_sync"
    private const val TYPE_NEXTCLOUD_TASKPROCESSING = "nextcloud_taskprocessing"
    private const val TYPE_REMOTE_COMFYUI = "remote_comfyui"
    private const val TYPE_REMOTE_SD_FORGE = "remote_sd_forge"
}
