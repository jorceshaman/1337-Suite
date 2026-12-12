package com.danielsapps.suite1337.ui.workflow

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerScalingMode
import com.danielsapps.suite1337.core.ai.enhancer.TargetResolutionPreset
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterApiClient
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterJsonCodec
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterPipelineSpec
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.workflow.WorkflowBatchInputItem
import com.danielsapps.suite1337.core.workflow.WorkflowBatchJobSpec
import com.danielsapps.suite1337.core.workflow.WorkflowExecutionEngine
import com.danielsapps.suite1337.core.workflow.WorkflowItemOutcome
import com.danielsapps.suite1337.core.workflow.WorkflowPreset
import com.danielsapps.suite1337.core.workflow.WorkflowPresetRepository
import com.danielsapps.suite1337.core.workflow.WorkflowRemoteFallbackPolicy
import com.danielsapps.suite1337.core.workflow.WorkflowStepSpec
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class WorkflowStepAddKind(
    val title: String,
    val subtitle: String,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
) {
    LOCAL_AUTO_MASK(
        "Local Auto-Mask (ONNX)",
        "Subject or MobileSAM object mask",
        R.string.workflow_add_mask_title,
        R.string.workflow_add_mask_sub,
    ),
    REMOTE_IOPAINT(
        "IOPaint Cleanup / Inpaint",
        "Tier 1/2 GPU object cleanup or edit",
        R.string.workflow_add_iopaint_title,
        R.string.workflow_add_iopaint_sub,
    ),
    REMOTE_SNAPOTTER(
        "SnapOtter Pipeline",
        "Discovered restore/cleanup/upscale/generative",
        R.string.workflow_add_snapotter_title,
        R.string.workflow_add_snapotter_sub,
    ),
    AI_ENHANCER_FIXED(
        "AI Enhancer (Fixed 2×–16×)",
        "Scale multiplier + portrait/colorize/BG",
        R.string.workflow_add_enhancer_fixed_title,
        R.string.workflow_add_enhancer_fixed_sub,
    ),
    AI_ENHANCER_TARGET_MIN(
        "AI Enhancer (Target Min Res)",
        "Aspect-locked 1080p–8K or custom min",
        R.string.workflow_add_enhancer_target_title,
        R.string.workflow_add_enhancer_target_sub,
    ),
    MEDIA_TRANSFORM(
        "Media Transform",
        "Downscale, rotate & re-encode",
        R.string.workflow_add_transform_title,
        R.string.workflow_add_transform_sub,
    ),
    EXIF_SAVE(
        "Extended EXIF Save",
        "Export PNG/WebP/JPEG + EXIF/GPS rules",
        R.string.workflow_add_exif_save_title,
        R.string.workflow_add_exif_save_sub,
    ),
    REMOTE_UPLOAD(
        "Remote Upload / Sync",
        "Queue Immich, SMB, Drive, or Folder Sync",
        R.string.workflow_add_upload_title,
        R.string.workflow_add_upload_sub,
    ),
    NEXTCLOUD_TASKPROCESSING(
        "Nextcloud TaskProcessing",
        "Run a discovered Nextcloud Assistant AI task",
        R.string.workflow_add_nextcloud_task_title,
        R.string.workflow_add_nextcloud_task_sub,
    ),
    REMOTE_COMFYUI(
        "ComfyUI Workflow",
        "Run API-format ComfyUI diffusion templates with live progress",
        R.string.workflow_step_comfyui_title,
        R.string.service_comfyui_sub,
    ),
    REMOTE_SD_FORGE(
        "SD WebUI / Forge",
        "Run AUTOMATIC1111 or Forge img2img / masked inpaint",
        R.string.workflow_step_sd_forge_title,
        R.string.service_sd_forge_sub,
    ),
}

data class WorkflowQueuedPhoto(
    val uri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
)

data class WorkflowBuilderUiState(
    val presets: List<WorkflowPreset> = WorkflowPresetRepository.defaultStarterPresets,
    val selectedPresetId: String = WorkflowPresetRepository.defaultStarterPresets.first().id,
    val editingPresetName: String = WorkflowPresetRepository.defaultStarterPresets.first().name,
    val editingPresetDescription: String = WorkflowPresetRepository.defaultStarterPresets.first().description,
    val editingSteps: List<WorkflowStepSpec> = WorkflowPresetRepository.defaultStarterPresets.first().steps,
    val defaultFallbackPolicy: WorkflowRemoteFallbackPolicy = WorkflowPresetRepository.defaultStarterPresets.first().defaultFallbackPolicy,
    val preserveIntermediateExif: Boolean = true,
    val isSelectedBuiltIn: Boolean = true,
    val hasUnsavedChanges: Boolean = false,
    val discoveredSnapOtterPipelines: List<SnapOtterPipelineSpec> = SnapOtterJsonCodec.builtInDefaultPipelines(),
    val discoveredNextcloudTaskTypes: List<com.danielsapps.suite1337.core.remote.nextcloud.NextcloudTaskTypeSpec> = emptyList(),
    val availableSyncProfiles: List<SyncProfileEntity> = emptyList(),
    val queuedPhotos: List<WorkflowQueuedPhoto> = emptyList(),
    val selectedPhotoIndex: Int = 0,
    val beforeBitmap: Bitmap? = null,
    val afterBitmap: Bitmap? = null,
    val isRunningSingle: Boolean = false,
    val activeStepIndex: Int = -1,
    val activeStepTotal: Int = 0,
    val activeStepLabel: String = "",
    val lastRunSummary: String? = null,
    val lastRunWarnings: List<String> = emptyList(),
    val lastExportedUri: Uri? = null,
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null,
    val settings: AppSettings = AppSettings(),
    val configuredRemoteServices: Set<RemoteServiceId> = emptySet(),
) {
    val activePhoto: WorkflowQueuedPhoto?
        get() = queuedPhotos.getOrNull(selectedPhotoIndex.coerceIn(0, (queuedPhotos.size - 1).coerceAtLeast(0)))
}

class WorkflowBuilderViewModel(
    application: Application,
    private val workflowPresetRepository: WorkflowPresetRepository,
    private val workflowExecutionEngine: WorkflowExecutionEngine,
    private val snapOtterApiClient: SnapOtterApiClient,
    private val localAiImageEngine: LocalAiImageEngine,
    private val jobQueueRepository: JobQueueRepository,
    private val activityHistoryRepository: ActivityHistoryRepository,
    private val folderSyncDao: FolderSyncDao,
    initialUriStrings: List<String> = emptyList(),
    private val settingsPreferences: AppSettingsPreferences? = null,
    private val serverConfigRepository: ServerConfigRepository? = null,
    private val remoteAiClient: com.danielsapps.suite1337.core.ai.remote.RemoteAiClient? = null,
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(WorkflowBuilderUiState())
    val uiState: StateFlow<WorkflowBuilderUiState> = _uiState.asStateFlow()

    private var activeSingleToken: RemoteAiCancellationToken? = null

    init {
        observePresetsAndDependencies()
        if (initialUriStrings.isNotEmpty()) {
            addPhotos(initialUriStrings.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() })
        }
    }

    private fun observePresetsAndDependencies() {
        viewModelScope.launch {
            workflowPresetRepository.presetsFlow.collectLatest { list ->
                _uiState.update { cur ->
                    val currentPreset = list.firstOrNull { it.id == cur.selectedPresetId } ?: list.first()
                    if (!cur.hasUnsavedChanges) {
                        cur.copy(
                            presets = list,
                            selectedPresetId = currentPreset.id,
                            editingPresetName = currentPreset.name,
                            editingPresetDescription = currentPreset.description,
                            editingSteps = currentPreset.steps,
                            defaultFallbackPolicy = currentPreset.defaultFallbackPolicy,
                            preserveIntermediateExif = currentPreset.preserveIntermediateExif,
                            isSelectedBuiltIn = currentPreset.isBuiltIn,
                        )
                    } else {
                        cur.copy(presets = list)
                    }
                }
            }
        }
        viewModelScope.launch {
            folderSyncDao.observeProfiles().collectLatest { profiles ->
                _uiState.update { it.copy(availableSyncProfiles = profiles) }
            }
        }
        viewModelScope.launch {
            snapOtterApiClient.capabilitiesState.collectLatest { caps ->
                if (caps != null && caps.pipelines.isNotEmpty()) {
                    _uiState.update { it.copy(discoveredSnapOtterPipelines = caps.pipelines) }
                }
            }
        }
        if (settingsPreferences != null && serverConfigRepository != null) {
            viewModelScope.launch {
                kotlinx.coroutines.flow.combine(
                    settingsPreferences.settingsFlow,
                    serverConfigRepository.configsFlow
                ) { settings, configs ->
                    settings to configs
                }.collectLatest { (settings, configs) ->
                    val configured = configs.values
                        .filter { it.isActivelyConfigured(settings) }
                        .map { it.serviceId }
                        .toSet()
                    _uiState.update {
                        it.copy(
                            settings = settings,
                            configuredRemoteServices = configured
                        )
                    }
                    if (RemoteServiceId.SNAPOTTER in configured &&
                        snapOtterApiClient.capabilitiesState.value == null
                    ) {
                        snapOtterApiClient.fetchCapabilities(forceRefresh = false)
                    }
                }
            }
        }
    }

    fun selectPreset(presetId: String) {
        val target = _uiState.value.presets.firstOrNull { it.id == presetId } ?: return
        _uiState.update {
            it.copy(
                selectedPresetId = target.id,
                editingPresetName = target.name,
                editingPresetDescription = target.description,
                editingSteps = target.steps,
                defaultFallbackPolicy = target.defaultFallbackPolicy,
                preserveIntermediateExif = target.preserveIntermediateExif,
                isSelectedBuiltIn = target.isBuiltIn,
                hasUnsavedChanges = false,
                errorMessage = null,
            )
        }
    }

    fun startNewBlankPreset() {
        val newId = UUID.randomUUID().toString()
        _uiState.update {
            it.copy(
                selectedPresetId = newId,
                editingPresetName = getApplication<Application>().getString(R.string.workflow_default_custom_name),
                editingPresetDescription = "",
                editingSteps = listOf(
                    WorkflowStepSpec.AiEnhancerStep(
                        config = EnhancerJobConfig(
                            enableSuperRes = true,
                            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
                            targetPreset = TargetResolutionPreset.UHD_4K,
                        ),
                    ),
                    WorkflowStepSpec.ExifSaveStep(exportFormat = LocalAiExportFormat.PNG),
                ),
                defaultFallbackPolicy = WorkflowRemoteFallbackPolicy.PAUSE_QUEUE,
                preserveIntermediateExif = true,
                isSelectedBuiltIn = false,
                hasUnsavedChanges = true,
            )
        }
    }

    fun updatePresetName(name: String) {
        _uiState.update { it.copy(editingPresetName = name, hasUnsavedChanges = true) }
    }

    fun updatePresetDescription(desc: String) {
        _uiState.update { it.copy(editingPresetDescription = desc, hasUnsavedChanges = true) }
    }

    fun setDefaultFallbackPolicy(policy: WorkflowRemoteFallbackPolicy) {
        _uiState.update { it.copy(defaultFallbackPolicy = policy, hasUnsavedChanges = true) }
    }

    fun setPreserveIntermediateExif(preserve: Boolean) {
        _uiState.update { it.copy(preserveIntermediateExif = preserve, hasUnsavedChanges = true) }
    }

    fun savePreset(saveAsName: String? = null) {
        val state = _uiState.value
        val targetName = (saveAsName ?: state.editingPresetName).trim().ifBlank {
            getApplication<Application>().getString(R.string.workflow_default_custom_name)
        }
        val targetId = if (saveAsName != null || state.isSelectedBuiltIn) {
            UUID.randomUUID().toString()
        } else {
            state.selectedPresetId
        }
        val toSave = WorkflowPreset(
            id = targetId,
            name = targetName,
            description = state.editingPresetDescription.trim(),
            steps = state.editingSteps,
            defaultFallbackPolicy = state.defaultFallbackPolicy,
            preserveIntermediateExif = state.preserveIntermediateExif,
            isBuiltIn = false,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        viewModelScope.launch {
            val saved = workflowPresetRepository.saveCustomPreset(toSave)
            _uiState.update {
                it.copy(
                    selectedPresetId = saved.id,
                    editingPresetName = saved.name,
                    isSelectedBuiltIn = false,
                    hasUnsavedChanges = false,
                    statusMessage = UiText.StringResource(R.string.workflow_msg_preset_saved, saved.name),
                )
            }
        }
    }

    fun deleteCurrentCustomPreset() {
        val state = _uiState.value
        if (state.isSelectedBuiltIn) return
        viewModelScope.launch {
            workflowPresetRepository.deleteCustomPreset(state.selectedPresetId)
            val fallback = _uiState.value.presets.firstOrNull { it.id != state.selectedPresetId }
                ?: WorkflowPresetRepository.defaultStarterPresets.first()
            selectPreset(fallback.id)
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.workflow_msg_preset_deleted)) }
        }
    }

    fun addStep(kind: WorkflowStepAddKind) {
        val pipelines = _uiState.value.discoveredSnapOtterPipelines
        val firstSnap = pipelines.firstOrNull()
        val syncId = _uiState.value.availableSyncProfiles.firstOrNull()?.profileId
        val newStep: WorkflowStepSpec = when (kind) {
            WorkflowStepAddKind.LOCAL_AUTO_MASK -> WorkflowStepSpec.LocalAutoMaskStep()
            WorkflowStepAddKind.REMOTE_IOPAINT -> WorkflowStepSpec.RemoteIOPaintStep()
            WorkflowStepAddKind.REMOTE_SNAPOTTER -> WorkflowStepSpec.RemoteSnapOtterStep(
                pipelineId = firstSnap?.id ?: "restore_photo",
                pipelineName = firstSnap?.name ?: "Photo & Face Restore",
                categoryId = firstSnap?.category?.id ?: "restoration",
                endpointPath = firstSnap?.endpointPath ?: "/api/v1/pipelines/restore_photo/run",
                transportId = firstSnap?.transport?.name ?: "MULTIPART",
                requiresMask = firstSnap?.requiresMask == true,
                supportsMask = firstSnap?.supportsMask != false,
                paramValues = firstSnap?.parameters?.associate { it.key to it.defaultValue }.orEmpty(),
            )
            WorkflowStepAddKind.AI_ENHANCER_FIXED -> WorkflowStepSpec.AiEnhancerStep(
                label = "AI Enhancer (Fixed Scale)",
                config = EnhancerJobConfig(
                    enableSuperRes = true,
                    scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                ),
            )
            WorkflowStepAddKind.AI_ENHANCER_TARGET_MIN -> WorkflowStepSpec.AiEnhancerStep(
                label = "AI Enhancer (Target Min Res)",
                config = EnhancerJobConfig(
                    enableSuperRes = true,
                    scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
                    targetPreset = TargetResolutionPreset.UHD_4K,
                ),
            )
            WorkflowStepAddKind.MEDIA_TRANSFORM -> WorkflowStepSpec.MediaTransformStep()
            WorkflowStepAddKind.EXIF_SAVE -> WorkflowStepSpec.ExifSaveStep()
            WorkflowStepAddKind.REMOTE_UPLOAD -> WorkflowStepSpec.RemoteUploadOrSyncStep(
                syncProfileId = syncId,
            )
            WorkflowStepAddKind.NEXTCLOUD_TASKPROCESSING -> {
                val firstTask = _uiState.value.discoveredNextcloudTaskTypes.firstOrNull()
                WorkflowStepSpec.NextcloudTaskProcessingStep(
                    taskTypeId = firstTask?.id ?: "core:text2text:summarize",
                    taskTypeName = firstTask?.name ?: "Nextcloud Assistant Task",
                )
            }
            WorkflowStepAddKind.REMOTE_COMFYUI -> WorkflowStepSpec.RemoteComfyUiStep()
            WorkflowStepAddKind.REMOTE_SD_FORGE -> WorkflowStepSpec.RemoteSdWebUiForgeStep()
        }
        _uiState.update {
            it.copy(
                editingSteps = it.editingSteps + newStep,
                hasUnsavedChanges = true,
            )
        }
    }

    fun updateStep(stepId: String, transform: (WorkflowStepSpec) -> WorkflowStepSpec) {
        _uiState.update { cur ->
            cur.copy(
                editingSteps = cur.editingSteps.map { step ->
                    if (step.stepId == stepId) transform(step) else step
                },
                hasUnsavedChanges = true,
            )
        }
    }

    fun toggleStepEnabled(stepId: String, enabled: Boolean) {
        updateStep(stepId) { step ->
            when (step) {
                is WorkflowStepSpec.LocalAutoMaskStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.RemoteIOPaintStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.RemoteSnapOtterStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.AiEnhancerStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.MediaTransformStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.ExifSaveStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.RemoteUploadOrSyncStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.NextcloudTaskProcessingStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.RemoteComfyUiStep -> step.copy(enabled = enabled)
                is WorkflowStepSpec.RemoteSdWebUiForgeStep -> step.copy(enabled = enabled)
            }
        }
    }

    fun moveStep(index: Int, delta: Int) {
        val steps = _uiState.value.editingSteps.toMutableList()
        val targetIdx = index + delta
        if (index !in steps.indices || targetIdx !in steps.indices) return
        val removed = steps.removeAt(index)
        steps.add(targetIdx, removed)
        _uiState.update { it.copy(editingSteps = steps, hasUnsavedChanges = true) }
    }

    fun removeStep(stepId: String) {
        _uiState.update { cur ->
            cur.copy(
                editingSteps = cur.editingSteps.filterNot { it.stepId == stepId },
                hasUnsavedChanges = true,
            )
        }
    }

    fun addPhotos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val existingSet = _uiState.value.queuedPhotos.map { it.uri }.toSet()
            val toLoad = uris.filterNot { it in existingSet }
            if (toLoad.isEmpty()) return@launch
            val loaded = withContext(Dispatchers.IO) {
                toLoad.map { uri ->
                    val name = resolveDisplayName(uri)
                    val bounds = localAiImageEngine.readOrientedImageBounds(uri)
                    WorkflowQueuedPhoto(uri, name, bounds.first.coerceAtLeast(1), bounds.second.coerceAtLeast(1))
                }
            }
            _uiState.update { cur ->
                val merged = cur.queuedPhotos + loaded
                cur.copy(
                    queuedPhotos = merged,
                    selectedPhotoIndex = cur.selectedPhotoIndex.coerceIn(0, (merged.size - 1).coerceAtLeast(0)),
                    errorMessage = null,
                )
            }
            refreshPreviewForSelectedPhoto()
        }
    }

    fun selectPhoto(index: Int) {
        if (index !in _uiState.value.queuedPhotos.indices) return
        _uiState.update { it.copy(selectedPhotoIndex = index, afterBitmap = null, lastExportedUri = null) }
        refreshPreviewForSelectedPhoto()
    }

    fun removePhoto(index: Int) {
        _uiState.update { cur ->
            val next = cur.queuedPhotos.filterIndexed { i, _ -> i != index }
            val nextIdx = if (next.isEmpty()) 0 else cur.selectedPhotoIndex.coerceIn(0, next.lastIndex)
            cur.copy(queuedPhotos = next, selectedPhotoIndex = nextIdx)
        }
        refreshPreviewForSelectedPhoto()
    }

    fun clearPhotos() {
        _uiState.update { cur ->
            val oldBefore = cur.beforeBitmap
            val oldAfter = cur.afterBitmap
            cur.copy(
                queuedPhotos = emptyList(),
                selectedPhotoIndex = 0,
                beforeBitmap = null,
                afterBitmap = null,
                lastExportedUri = null,
            ).also {
                if (oldBefore != null && !oldBefore.isRecycled) oldBefore.recycle()
                if (oldAfter != null && oldAfter !== oldBefore && !oldAfter.isRecycled) oldAfter.recycle()
            }
        }
    }

    private fun refreshPreviewForSelectedPhoto() {
        val active = _uiState.value.activePhoto
        if (active == null) {
            clearPhotos()
            return
        }
        viewModelScope.launch {
            val bmp = localAiImageEngine.loadBitmapFromUri(active.uri, maxEdgePx = 2048)
            _uiState.update { cur ->
                val oldBefore = cur.beforeBitmap
                cur.copy(beforeBitmap = bmp).also {
                    if (oldBefore != null && oldBefore !== bmp && !oldBefore.isRecycled) {
                        oldBefore.recycle()
                    }
                }
            }
        }
    }

    fun runSinglePreview() {
        val state = _uiState.value
        val active = state.activePhoto ?: run {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.workflow_msg_select_image)) }
            return
        }
        val preset = buildWorkingPresetSnapshot(state)
        if (preset.steps.none { it.enabled }) {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.workflow_msg_enable_step)) }
            return
        }

        activeSingleToken?.cancel()
        val token = RemoteAiCancellationToken()
        activeSingleToken = token

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRunningSingle = true,
                    activeStepIndex = 0,
                    activeStepTotal = preset.steps.count { s -> s.enabled },
                    activeStepLabel = getApplication<Application>().getString(R.string.workflow_prog_init),
                    errorMessage = null,
                    lastRunWarnings = emptyList(),
                    lastExportedUri = null,
                )
            }
            try {
                val runId = "preview_${UUID.randomUUID().toString().take(8)}"
                val outcome = workflowExecutionEngine.executeItem(
                    runId = runId,
                    preset = preset,
                    item = WorkflowBatchInputItem(
                        itemId = UUID.randomUUID().toString(),
                        uriString = active.uri.toString(),
                        displayName = active.displayName,
                    ),
                    cancellationToken = token,
                ) { stepIdx, total, label ->
                    _uiState.update {
                        it.copy(
                            activeStepIndex = stepIdx + 1,
                            activeStepTotal = total,
                            activeStepLabel = label,
                        )
                    }
                }

                when (outcome) {
                    is WorkflowItemOutcome.Succeeded -> {
                        val outUri = Uri.parse(outcome.primaryOutputUriString)
                        val afterBmp = localAiImageEngine.loadBitmapFromUri(outUri, maxEdgePx = 2048)
                        val app = getApplication<Application>()
                        activityHistoryRepository.recordCompleted(
                            category = ActivityCategory.LOCAL_AI,
                            title = app.getString(R.string.workflow_history_title, preset.name),
                            subtitle = app.getString(
                                R.string.workflow_history_sub,
                                active.displayName,
                                outcome.engineSummary
                            ),
                            status = app.getString(R.string.snapotter_status_succeeded),
                            engineOrTierLabel = outcome.engineSummary,
                            outputUriStrings = outcome.allOutputUris,
                            rerunType = ActivityRerunType.WORKFLOW_BUILDER,
                            rerunPayload = active.uri.toString(),
                            durationMs = outcome.durationMs,
                        )
                        _uiState.update { cur ->
                            val oldAfter = cur.afterBitmap
                            cur.copy(
                                isRunningSingle = false,
                                afterBitmap = afterBmp,
                                lastExportedUri = outUri,
                                lastRunSummary = outcome.engineSummary,
                                lastRunWarnings = outcome.warnings,
                                statusMessage = UiText.StringResource(
                                    R.string.workflow_msg_complete,
                                    outcome.durationMs,
                                    outcome.engineSummary
                                ),
                            ).also {
                                if (oldAfter != null && oldAfter !== cur.beforeBitmap && oldAfter !== afterBmp && !oldAfter.isRecycled) {
                                    oldAfter.recycle()
                                }
                            }
                        }
                    }

                    is WorkflowItemOutcome.PausedQueue -> {
                        _uiState.update {
                            it.copy(
                                isRunningSingle = false,
                                errorMessage = UiText.StringResource(
                                    R.string.workflow_msg_paused_at,
                                    outcome.failedStepLabel,
                                    outcome.reason
                                ),
                            )
                        }
                    }

                    is WorkflowItemOutcome.Failed -> {
                        _uiState.update {
                            it.copy(
                                isRunningSingle = false,
                                errorMessage = UiText.DynamicString(outcome.reason),
                            )
                        }
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        isRunningSingle = false,
                        statusMessage = UiText.StringResource(R.string.workflow_msg_cancelled)
                    )
                }
            } finally {
                if (activeSingleToken === token) {
                    activeSingleToken = null
                }
            }
        }
    }

    fun cancelSingleRun() {
        activeSingleToken?.cancel()
    }

    fun enqueueBatchToQueue(onQueued: () -> Unit = {}) {
        val state = _uiState.value
        if (state.queuedPhotos.isEmpty()) {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.workflow_msg_select_batch)) }
            return
        }
        val preset = buildWorkingPresetSnapshot(state)
        if (preset.steps.none { it.enabled }) {
            _uiState.update { it.copy(errorMessage = UiText.StringResource(R.string.workflow_msg_enable_step_first)) }
            return
        }
        viewModelScope.launch {
            runCatching {
                val spec = WorkflowBatchJobSpec(
                    preset = preset,
                    items = state.queuedPhotos.map { photo ->
                        WorkflowBatchInputItem(
                            uriString = photo.uri.toString(),
                            displayName = photo.displayName,
                        )
                    },
                )
                jobQueueRepository.enqueueWorkflowBatch(spec)
            }.onSuccess {
                _uiState.update {
                    it.copy(
                        statusMessage = UiText.StringResource(
                            R.string.workflow_msg_queued,
                            state.queuedPhotos.size,
                            preset.name
                        ),
                        errorMessage = null,
                    )
                }
                onQueued()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(errorMessage = UserFriendlyErrorMapper.map(err))
                }
            }
        }
    }

    private fun buildWorkingPresetSnapshot(state: WorkflowBuilderUiState): WorkflowPreset =
        WorkflowPreset(
            id = state.selectedPresetId,
            name = state.editingPresetName.trim().ifBlank {
                getApplication<Application>().getString(R.string.workflow_default_name)
            },
            description = state.editingPresetDescription.trim(),
            steps = state.editingSteps,
            defaultFallbackPolicy = state.defaultFallbackPolicy,
            preserveIntermediateExif = state.preserveIntermediateExif,
            isBuiltIn = state.isSelectedBuiltIn,
        )

    private suspend fun resolveDisplayName(uri: Uri): String = withContext(Dispatchers.IO) {
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: "workflow_image.png"
    }

    fun refreshNextcloudTaskTypes() {
        val aiClient = remoteAiClient ?: return
        viewModelScope.launch {
            runCatching { aiClient.fetchNextcloudTaskTypes() }
                .onSuccess { types ->
                    _uiState.update {
                        it.copy(
                            discoveredNextcloudTaskTypes = types,
                            statusMessage = UiText.StringResource(
                                R.string.workflow_nc_task_loaded,
                                types.size
                            )
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
        }
    }

    override fun onCleared() {
        activeSingleToken?.cancel()
        val st = _uiState.value
        val b = st.beforeBitmap
        val a = st.afterBitmap
        if (b != null && !b.isRecycled) b.recycle()
        if (a != null && a !== b && !a.isRecycled) a.recycle()
        super.onCleared()
    }

    companion object {
        fun factory(
            application: Application,
            workflowPresetRepository: WorkflowPresetRepository,
            workflowExecutionEngine: WorkflowExecutionEngine,
            snapOtterApiClient: SnapOtterApiClient,
            localAiImageEngine: LocalAiImageEngine,
            jobQueueRepository: JobQueueRepository,
            activityHistoryRepository: ActivityHistoryRepository,
            folderSyncDao: FolderSyncDao,
            initialUriStrings: List<String> = emptyList(),
            settingsPreferences: AppSettingsPreferences? = null,
            serverConfigRepository: ServerConfigRepository? = null,
            remoteAiClient: com.danielsapps.suite1337.core.ai.remote.RemoteAiClient? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return WorkflowBuilderViewModel(
                    application = application,
                    workflowPresetRepository = workflowPresetRepository,
                    workflowExecutionEngine = workflowExecutionEngine,
                    snapOtterApiClient = snapOtterApiClient,
                    localAiImageEngine = localAiImageEngine,
                    jobQueueRepository = jobQueueRepository,
                    activityHistoryRepository = activityHistoryRepository,
                    folderSyncDao = folderSyncDao,
                    initialUriStrings = initialUriStrings,
                    settingsPreferences = settingsPreferences,
                    serverConfigRepository = serverConfigRepository,
                    remoteAiClient = remoteAiClient,
                ) as T
            }
        }
    }
}
