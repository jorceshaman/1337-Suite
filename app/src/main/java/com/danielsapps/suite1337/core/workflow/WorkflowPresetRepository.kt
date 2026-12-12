package com.danielsapps.suite1337.core.workflow

import android.content.Context
import com.danielsapps.suite1337.R
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerContentProfile
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerExecutionBackend
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerQualityTier
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerScalingMode
import com.danielsapps.suite1337.core.ai.enhancer.FixedScaleMultiplier
import com.danielsapps.suite1337.core.ai.enhancer.TargetResolutionPreset
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.workflowPresetsDataStore by preferencesDataStore(
    name = "workflow_presets_store",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

/**
 * DataStore-backed repository for Multi-Tier Workflow Presets, combining curated built-in chains
 * with user-saved custom workflows and pure-Kotlin [ImmichJson] backup export/import helpers.
 */
class WorkflowPresetRepository(private val context: Context) {

    private val customPresetsKey = stringPreferencesKey("custom_workflow_presets_json")

    private val safeDataFlow = context.workflowPresetsDataStore.data.catch { err ->
        if (err is IOException) emit(emptyPreferences()) else throw err
    }

    val presetsFlow: Flow<List<WorkflowPreset>> = safeDataFlow.map { prefs ->
        val raw = prefs[customPresetsKey]
        val custom = if (raw.isNullOrBlank()) emptyList() else WorkflowJsonCodec.decodePresetsList(raw)
        defaultStarterPresets + custom
    }

    suspend fun getAllPresets(): List<WorkflowPreset> = presetsFlow.first()

    suspend fun getPresetById(id: String): WorkflowPreset? =
        getAllPresets().firstOrNull { it.id == id }

    suspend fun saveCustomPreset(preset: WorkflowPreset): WorkflowPreset {
        val clean = preset.copy(
            isBuiltIn = false,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        context.workflowPresetsDataStore.edit { prefs ->
            val current = prefs[customPresetsKey]?.let(WorkflowJsonCodec::decodePresetsList).orEmpty()
            val updated = current.filterNot { it.id == clean.id } + clean
            prefs[customPresetsKey] = WorkflowJsonCodec.encodePresetsList(updated)
        }
        return clean
    }

    suspend fun deleteCustomPreset(presetId: String) {
        context.workflowPresetsDataStore.edit { prefs ->
            val current = prefs[customPresetsKey]?.let(WorkflowJsonCodec::decodePresetsList).orEmpty()
            val updated = current.filterNot { it.id == presetId }
            prefs[customPresetsKey] = WorkflowJsonCodec.encodePresetsList(updated)
        }
    }

    suspend fun exportCustomPresetsImmichArray(): ImmichJsonArray {
        val prefs = safeDataFlow.first()
        val custom = prefs[customPresetsKey]?.let(WorkflowJsonCodec::decodePresetsList).orEmpty()
        return ImmichJson.arr(custom.map(WorkflowJsonCodec::encodePresetToObj))
    }

    suspend fun importCustomPresetsImmichArray(array: ImmichJsonArray, merge: Boolean): Int {
        val incoming = array.objects()
            .mapNotNull(WorkflowJsonCodec::decodePresetFromObj)
            .map { it.copy(isBuiltIn = false) }
        context.workflowPresetsDataStore.edit { prefs ->
            val existing = if (merge) {
                prefs[customPresetsKey]?.let(WorkflowJsonCodec::decodePresetsList).orEmpty()
            } else {
                emptyList()
            }
            val merged = existing.filterNot { ex -> incoming.any { it.id == ex.id } } + incoming
            prefs[customPresetsKey] = WorkflowJsonCodec.encodePresetsList(merged)
        }
        return incoming.size
    }

    companion object {
        val defaultStarterPresets: List<WorkflowPreset> = listOf(
            WorkflowPreset(
                id = "wf_builtin_sam_iopaint_enhancer_4k_exif",
                name = "Auto-Mask → IOPaint Cleanup → 4K Restore → EXIF Save",
                description = "Generates local subject mask, removes/cleans overlays via Tier 1/2 IOPaint, restores portraits & upscales to min 4K UHD, then saves with extended EXIF.",
                descriptionRes = R.string.workflow_preset_sam_iopaint_desc,
                defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX,
                preserveIntermediateExif = true,
                isBuiltIn = true,
                steps = listOf(
                    WorkflowStepSpec.LocalAutoMaskStep(
                        stepId = "step_sam",
                        label = "MobileSAM Auto-Mask",
                        mode = WorkflowAutoMaskMode.CENTER_TAP_SAM,
                        dilationPx = 6,
                        featherPx = 4,
                    ),
                    WorkflowStepSpec.RemoteIOPaintStep(
                        stepId = "step_iopaint",
                        label = "Tier 1/2 IOPaint Cleanup",
                        sdStrength = 0.85f,
                        sdSteps = 24,
                        useActiveMask = true,
                    ),
                    WorkflowStepSpec.AiEnhancerStep(
                        stepId = "step_enhancer_4k",
                        label = "Portrait Restore + Min 4K UHD",
                        config = EnhancerJobConfig(
                            enableSuperRes = true,
                            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
                            targetPreset = TargetResolutionPreset.UHD_4K,
                            qualityTier = EnhancerQualityTier.HIGH_DETAIL,
                            contentProfile = EnhancerContentProfile.GENERAL_PHOTOS,
                            enablePortraitEnhance = true,
                            portraitBlendStrength = 0.85f,
                            preserveExifMetadata = true,
                            executionBackend = EnhancerExecutionBackend.ON_DEVICE_ONNX,
                        ),
                    ),
                    WorkflowStepSpec.ExifSaveStep(
                        stepId = "step_exif_save",
                        label = "Save PNG + Extended EXIF",
                        exportFormat = LocalAiExportFormat.PNG,
                        preserveExtendedExif = true,
                        preserveGps = false,
                        filenameSuffix = "wf4k",
                    ),
                ),
            ),
            WorkflowPreset(
                id = "wf_builtin_snapotter_colorize_1440p",
                name = "SnapOtter Restore → Colorize + Portrait → Min 1440p QHD",
                description = "Runs SnapOtter restoration first, then offline CIE LAB colorization, face restore & aspect-locked 1440p upscale.",
                descriptionRes = R.string.workflow_preset_snapotter_colorize_desc,
                defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX,
                preserveIntermediateExif = true,
                isBuiltIn = true,
                steps = listOf(
                    WorkflowStepSpec.RemoteSnapOtterStep(
                        stepId = "step_snapotter_restore",
                        label = "SnapOtter Photo Restore",
                        pipelineId = "restore_photo",
                        pipelineName = "Photo & Face Restore",
                        categoryId = "restoration",
                        endpointPath = "/api/v1/pipelines/restore_photo/run",
                        supportsMask = false,
                        paramValues = mapOf("face_enhance" to "true", "denoise_strength" to "0.45"),
                    ),
                    WorkflowStepSpec.AiEnhancerStep(
                        stepId = "step_colorize_1440p",
                        label = "Colorize & Min 1440p QHD",
                        config = EnhancerJobConfig(
                            enableSuperRes = true,
                            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
                            targetPreset = TargetResolutionPreset.QHD_1440P,
                            enableBwColorize = true,
                            colorizeSaturation = 1.05f,
                            enablePortraitEnhance = true,
                            outputFormat = EnhancerOutputFormat.PNG,
                        ),
                    ),
                    WorkflowStepSpec.ExifSaveStep(
                        stepId = "step_exif_save",
                        label = "Extended EXIF Export",
                        exportFormat = LocalAiExportFormat.PNG,
                        preserveExtendedExif = true,
                        preserveGps = false,
                        filenameSuffix = "color1440",
                    ),
                ),
            ),
            WorkflowPreset(
                id = "wf_builtin_offline_portrait_4k",
                name = "Offline Portrait Restore & Min 4K UHD",
                description = "100% offline ONNX face restoration and aspect-locked 4K UHD upscaling with full camera EXIF preservation.",
                descriptionRes = R.string.workflow_preset_offline_portrait_desc,
                defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.FALLBACK_TO_LOCAL_ONNX,
                preserveIntermediateExif = true,
                isBuiltIn = true,
                steps = listOf(
                    WorkflowStepSpec.AiEnhancerStep(
                        stepId = "step_offline_4k",
                        label = "Offline Portrait + Min 4K UHD",
                        config = EnhancerJobConfig(
                            enableSuperRes = true,
                            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
                            targetPreset = TargetResolutionPreset.UHD_4K,
                            qualityTier = EnhancerQualityTier.HIGH_DETAIL,
                            enablePortraitEnhance = true,
                            portraitBlendStrength = 0.85f,
                            preserveExifMetadata = true,
                            executionBackend = EnhancerExecutionBackend.ON_DEVICE_ONNX,
                        ),
                    ),
                    WorkflowStepSpec.ExifSaveStep(
                        stepId = "step_save",
                        label = "Extended EXIF Save (JPEG)",
                        exportFormat = LocalAiExportFormat.JPEG,
                        preserveExtendedExif = true,
                        preserveGps = false,
                        filenameSuffix = "portrait4k",
                    ),
                ),
            ),
            WorkflowPreset(
                id = "wf_builtin_enhance_2x_strip_gps_immich",
                name = "Fast 2× Upscale → Strip GPS → Immich Upload",
                description = "Upscales 2× locally, saves clean EXIF copy with GPS stripped, and queues private upload to Immich.",
                descriptionRes = R.string.workflow_preset_enhance_immich_desc,
                defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.PAUSE_QUEUE,
                preserveIntermediateExif = true,
                isBuiltIn = true,
                steps = listOf(
                    WorkflowStepSpec.AiEnhancerStep(
                        stepId = "step_fast_2x",
                        label = "Fast 2× Upscale",
                        config = EnhancerJobConfig(
                            enableSuperRes = true,
                            scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                            fixedMultiplier = FixedScaleMultiplier.X2,
                            qualityTier = EnhancerQualityTier.FAST,
                            preserveExifMetadata = true,
                            preserveGpsTags = false,
                        ),
                    ),
                    WorkflowStepSpec.ExifSaveStep(
                        stepId = "step_save_strip_gps",
                        label = "Save Copy (GPS Stripped)",
                        exportFormat = LocalAiExportFormat.JPEG,
                        preserveExtendedExif = true,
                        preserveGps = false,
                        filenameSuffix = "share2x",
                    ),
                    WorkflowStepSpec.RemoteUploadOrSyncStep(
                        stepId = "step_immich_upload",
                        label = "Queue Immich Upload",
                        targetType = WorkflowUploadTargetType.IMMICH,
                    ),
                ),
            ),
        )
    }
}
