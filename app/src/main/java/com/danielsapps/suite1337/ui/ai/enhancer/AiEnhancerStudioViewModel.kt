package com.danielsapps.suite1337.ui.ai.enhancer

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.ai.enhancer.AiImageEnhancerEngine
import com.danielsapps.suite1337.core.ai.enhancer.AlphaUpscaleMode
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerBatchItemSpec
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerBatchJobSpec
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerContentProfile
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerExecutionBackend
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerQualityPreset
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerQualityTier
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerResolutionCalculator
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerResolutionPlan
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerRunResult
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerScalingMode
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerTileSizeOption
import com.danielsapps.suite1337.core.ai.enhancer.FixedScaleMultiplier
import com.danielsapps.suite1337.core.ai.enhancer.TargetResamplePolicy
import com.danielsapps.suite1337.core.ai.enhancer.TargetResolutionPreset
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.local.LocalAiModelState
import com.danielsapps.suite1337.core.ai.local.ModelDownloadStatus
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.local.OnnxModelDownloadScheduler
import com.danielsapps.suite1337.core.drafts.StudioDraftDomain
import com.danielsapps.suite1337.core.drafts.StudioDraftEnvelope
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.drafts.StudioDraftSummary
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.presets.AiEnhancerPreset
import com.danielsapps.suite1337.data.presets.PresetRepository
import com.danielsapps.suite1337.data.queue.BatchJobRecord
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class EnhancerQueuePreviewItem(
    val uri: Uri,
    val displayName: String,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val resolutionPlan: EnhancerResolutionPlan
)

data class AiEnhancerMissingModelInfo(
    val capability: LocalAiCapability,
    val recommendedModelId: String,
    val recommendedModelName: String
)

data class AiEnhancerStudioUiState(
    val items: List<EnhancerQueuePreviewItem> = emptyList(),
    val selectedPreviewIndex: Int = 0,
    val config: EnhancerJobConfig = EnhancerJobConfig(),
    val customMinWidthInput: String = "3840",
    val customMinHeightInput: String = "2160",
    val beforePreviewBitmap: Bitmap? = null,
    val afterPreviewBitmap: Bitmap? = null,
    val lastRunResult: EnhancerRunResult? = null,
    val isRunningSingle: Boolean = false,
    val progressPercent: Int = 0,
    val progressMessage: String = "",
    val allModels: List<LocalAiModelState> = emptyList(),
    val downloadStatuses: Map<String, ModelDownloadStatus> = emptyMap(),
    val settings: AppSettings = AppSettings(),
    val ioPaintConfigured: Boolean = false,
    val enhancerBatchJobs: List<BatchJobRecord> = emptyList(),
    val missingRequiredModel: AiEnhancerMissingModelInfo? = null,
    val isImportingModel: Boolean = false,
    val customModelDiagnostics: UiText? = null,
    val enhancerPresets: List<AiEnhancerPreset> = PresetRepository.defaultAiEnhancerStarterPresets,
    val pendingDraftSummary: StudioDraftSummary? = null
) {
    val activeItem: EnhancerQueuePreviewItem?
        get() = items.getOrNull(selectedPreviewIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)))

    val outputFolderLabel: UiText
        get() = settings.customExportDisplayName?.takeIf { it.isNotBlank() }?.let { UiText.DynamicString(it) }
            ?: if (!settings.customExportTreeUri.isNullOrBlank()) {
                UiText.StringResource(R.string.enhancer_folder_custom_default)
            } else {
                UiText.StringResource(R.string.enhancer_folder_default)
            }
}

class AiEnhancerStudioViewModel(
    private val appContext: Context,
    private val enhancerEngine: AiImageEnhancerEngine,
    private val localAiImageEngine: LocalAiImageEngine,
    private val modelRepository: LocalAiModelRepository,
    private val jobQueueRepository: JobQueueRepository,
    private val activityHistoryRepository: ActivityHistoryRepository,
    private val serverConfigRepository: ServerConfigRepository,
    private val settingsPreferences: AppSettingsPreferences,
    private val presetRepository: PresetRepository? = null,
    private val studioDraftManager: StudioDraftManager? = null,
    private val onnxSessionPool: OnnxSessionPool? = null
) : ViewModel() {

    private val screenLease: OnnxSessionLeaseManager.OnnxLease? =
        onnxSessionPool?.acquireScreenLease("AiEnhancerStudioViewModel")

    private data class RawMediaItem(
        val uri: Uri,
        val displayName: String,
        val width: Int,
        val height: Int
    )

    private val rawItemsFlow = MutableStateFlow<List<RawMediaItem>>(emptyList())
    private val selectedIndexFlow = MutableStateFlow(0)
    private val configFlow = MutableStateFlow(
        EnhancerJobConfig(
            outputFormat = when (settingsPreferences.settingsState.value.defaultImageFormat) {
                com.danielsapps.suite1337.core.media.ImageOutputFormat.JPEG -> EnhancerOutputFormat.JPEG
                com.danielsapps.suite1337.core.media.ImageOutputFormat.WEBP,
                com.danielsapps.suite1337.core.media.ImageOutputFormat.WEBP_LOSSLESS -> EnhancerOutputFormat.WEBP
                else -> EnhancerOutputFormat.PNG
            }
        )
    )
    private val customMinWFlow = MutableStateFlow("3840")
    private val customMinHFlow = MutableStateFlow("2160")
    private val beforeBmpFlow = MutableStateFlow<Bitmap?>(null)
    private val afterBmpFlow = MutableStateFlow<Bitmap?>(null)
    private val lastRunResultFlow = MutableStateFlow<EnhancerRunResult?>(null)
    private val isRunningFlow = MutableStateFlow(false)
    private val progressPctFlow = MutableStateFlow(0)
    private val progressMsgFlow = MutableStateFlow("")
    private val isImportingModelFlow = MutableStateFlow(false)
    private val customModelDiagFlow = MutableStateFlow<UiText?>(null)

    private val downloadStatusesFlow = OnnxModelDownloadScheduler
        .observeDownloadStatuses(appContext)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _events = MutableSharedFlow<UiText>(extraBufferCapacity = 24)
    val events: SharedFlow<UiText> = _events.asSharedFlow()

    private var activeSingleJob: Job? = null
    private var previewLoadJob: Job? = null
    private var suppressNextDraftCheckpoint = false

    val uiState: StateFlow<AiEnhancerStudioUiState> = combine(
        rawItemsFlow,
        selectedIndexFlow,
        configFlow,
        customMinWFlow,
        customMinHFlow,
        beforeBmpFlow,
        afterBmpFlow,
        lastRunResultFlow,
        isRunningFlow,
        progressPctFlow,
        progressMsgFlow,
        modelRepository.allModels,
        downloadStatusesFlow,
        settingsPreferences.settingsState,
        serverConfigRepository.configsFlow.map { map ->
            map[RemoteServiceId.IOPAINT]?.let { it.isEnabled && it.hasSavedCredentials } == true
        },
        jobQueueRepository.jobsFlow,
        isImportingModelFlow,
        customModelDiagFlow,
        presetRepository?.enhancerPresetsFlow ?: flowOf(PresetRepository.defaultAiEnhancerStarterPresets),
        studioDraftManager?.observeDraftSummary(StudioDraftDomain.AI_ENHANCER_STUDIO) ?: flowOf(null)
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        val rawItems = arr[0] as List<RawMediaItem>
        val selectedIdx = (arr[1] as Int).coerceIn(0, (rawItems.size - 1).coerceAtLeast(0))
        val cfg = arr[2] as EnhancerJobConfig
        val minWText = arr[3] as String
        val minHText = arr[4] as String
        val beforeBmp = arr[5] as Bitmap?
        val afterBmp = arr[6] as Bitmap?
        val lastRes = arr[7] as EnhancerRunResult?
        val running = arr[8] as Boolean
        val pct = arr[9] as Int
        val msg = arr[10] as String
        @Suppress("UNCHECKED_CAST")
        val allModels = arr[11] as List<LocalAiModelState>
        @Suppress("UNCHECKED_CAST")
        val downloads = arr[12] as Map<String, ModelDownloadStatus>
        val settings = arr[13] as AppSettings
        val rawIoPaintConfigured = arr[14] as Boolean
        val ioPaintConfigured = rawIoPaintConfigured && settings.isFeatureVisible(AppFeature.IOPAINT_STUDIO)
        val effectiveCfg = if (cfg.executionBackend == EnhancerExecutionBackend.REMOTE_2TIER_GPU && !ioPaintConfigured) {
            cfg.copy(executionBackend = EnhancerExecutionBackend.ON_DEVICE_ONNX)
        } else {
            cfg
        }
        @Suppress("UNCHECKED_CAST")
        val allJobs = arr[15] as List<BatchJobRecord>
        val importing = arr[16] as Boolean
        val diag = arr[17] as UiText?
        @Suppress("UNCHECKED_CAST")
        val presets = arr[18] as List<AiEnhancerPreset>
        val pendingDraft = arr[19] as StudioDraftSummary?

        val installedSuperResScales = allModels
            .filter { it.isInstalled && it.spec.supports(LocalAiCapability.SUPER_RES_UPSCALE) }
            .map { it.spec.scaleFactor }
            .filter { it in 2..4 }
            .toSet()
            .ifEmpty { setOf(2, 3, 4) }

        val previewItems = rawItems.map { raw ->
            val plan = EnhancerResolutionCalculator.calculate(
                sourceWidth = raw.width,
                sourceHeight = raw.height,
                config = effectiveCfg,
                availableNativeScales = if (effectiveCfg.executionBackend == EnhancerExecutionBackend.REMOTE_2TIER_GPU) {
                    setOf(2, 4)
                } else {
                    installedSuperResScales
                }
            )
            EnhancerQueuePreviewItem(
                uri = raw.uri,
                displayName = raw.displayName,
                sourceWidth = raw.width,
                sourceHeight = raw.height,
                resolutionPlan = plan
            )
        }

        val installedCaps = allModels
            .filter { it.isInstalled }
            .flatMap { it.spec.capabilities }
            .toSet()

        val missingModel = detectMissingRequiredModel(effectiveCfg, installedCaps, allModels)

        val enhancerJobs = allJobs.filter {
            it.serializedJob.startsWith(JobQueueRepository.AI_ENHANCER_JOB_PREFIX) ||
                it.serializedJob.startsWith(JobQueueRepository.AI_ENHANCER_JOB_FILE_PREFIX)
        }

        AiEnhancerStudioUiState(
            items = previewItems,
            selectedPreviewIndex = selectedIdx,
            config = effectiveCfg,
            customMinWidthInput = minWText,
            customMinHeightInput = minHText,
            beforePreviewBitmap = beforeBmp,
            afterPreviewBitmap = afterBmp,
            lastRunResult = lastRes,
            isRunningSingle = running,
            progressPercent = pct,
            progressMessage = msg,
            allModels = allModels,
            downloadStatuses = downloads,
            settings = settings,
            ioPaintConfigured = ioPaintConfigured,
            enhancerBatchJobs = enhancerJobs,
            missingRequiredModel = missingModel,
            isImportingModel = importing,
            customModelDiagnostics = diag,
            enhancerPresets = presets,
            pendingDraftSummary = pendingDraft
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AiEnhancerStudioUiState()
    )

    init {
        viewModelScope.launch {
            modelRepository.refreshInstalledModels()
        }
        viewModelScope.launch {
            var initialized = false
            combine(rawItemsFlow, configFlow) { items, cfg ->
                items.firstOrNull() to cfg
            }.collect { (firstItem, cfg) ->
                if (!initialized) {
                    initialized = true
                    return@collect
                }
                if (suppressNextDraftCheckpoint) {
                    suppressNextDraftCheckpoint = false
                    return@collect
                }
                val item = firstItem ?: return@collect
                val modeLabel = if (cfg.scalingMode == EnhancerScalingMode.FIXED_MULTIPLIER) {
                    appContext.getString(R.string.enhancer_mode_scale_label, cfg.fixedMultiplier.label)
                } else {
                    appContext.getString(R.string.enhancer_mode_target_label, cfg.targetPreset.shortLabel)
                }
                val encodedCfg = ImmichJson.stringify(EnhancerJobConfig.toImmichJson(cfg))
                studioDraftManager?.scheduleAutoCheckpoint(
                    scope = viewModelScope,
                    envelope = StudioDraftEnvelope(
                        domain = StudioDraftDomain.AI_ENHANCER_STUDIO,
                        draftId = "ai_enhancer",
                        sourceUri = item.uri.toString(),
                        sourceDisplayName = item.displayName,
                        pipelineOrModeLabel = modeLabel,
                        updatedAtEpochMs = System.currentTimeMillis(),
                        parameters = mapOf("config_json" to encodedCfg)
                    )
                )
            }
        }
    }

    fun applyEnhancerPreset(preset: AiEnhancerPreset) {
        val cfg = preset.config
        configFlow.value = cfg
        cfg.customMinWidthPx?.let { customMinWFlow.value = it.toString() }
        cfg.customMinHeightPx?.let { customMinHFlow.value = it.toString() }
        _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_preset_applied, preset.name))
    }

    fun saveCurrentAsEnhancerPreset(name: String) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) {
            _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_enter_preset_name))
            return
        }
        val repo = presetRepository ?: return
        viewModelScope.launch {
            repo.saveCustomEnhancerPreset(
                AiEnhancerPreset(
                    name = cleanName,
                    config = configFlow.value
                )
            )
            _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_preset_saved, cleanName))
        }
    }

    fun deleteCustomEnhancerPreset(presetId: String) {
        val repo = presetRepository ?: return
        viewModelScope.launch {
            repo.deleteCustomEnhancerPreset(presetId)
            _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_preset_removed))
        }
    }

    fun resumeSavedDraft() {
        val mgr = studioDraftManager ?: return
        viewModelScope.launch {
            val loaded = mgr.loadDraft(StudioDraftDomain.AI_ENHANCER_STUDIO) ?: return@launch
            suppressNextDraftCheckpoint = true
            val env = loaded.envelope
            val cfgJson = env.parameters["config_json"]
            val restoredCfg = cfgJson?.let(ImmichJson::parseObjectOrNull)?.let(EnhancerJobConfig::fromImmichJson)
            if (restoredCfg != null) {
                configFlow.value = restoredCfg
                restoredCfg.customMinWidthPx?.let { customMinWFlow.value = it.toString() }
                restoredCfg.customMinHeightPx?.let { customMinHFlow.value = it.toString() }
            }
            val uri = runCatching { Uri.parse(env.sourceUri) }.getOrNull()
            if (uri != null) {
                addImages(listOf(uri))
            }
            _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_draft_resumed))
        }
    }

    fun discardSavedDraft() {
        viewModelScope.launch {
            studioDraftManager?.clearDraft(StudioDraftDomain.AI_ENHANCER_STUDIO)
        }
    }

    fun seedInitialUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (rawItemsFlow.value.isNotEmpty()) return
        addImages(uris)
    }

    fun addImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val existingKeys = rawItemsFlow.value.map { it.uri.toString() }.toHashSet()
            val newUris = uris.filter { it.toString() !in existingKeys }
            if (newUris.isEmpty()) return@launch

            val loaded = newUris.map { uri ->
                val (w, h, name) = enhancerEngine.readOrientedBoundsAndDisplayName(uri)
                RawMediaItem(uri = uri, displayName = name, width = w, height = h)
            }
            val wasEmpty = rawItemsFlow.value.isEmpty()
            rawItemsFlow.value = rawItemsFlow.value + loaded
            if (wasEmpty && rawItemsFlow.value.isNotEmpty()) {
                selectPreviewIndex(0)
            }
        }
    }

    fun removeImage(index: Int) {
        val current = rawItemsFlow.value
        if (index !in current.indices) return
        val updated = current.toMutableList().apply { removeAt(index) }
        rawItemsFlow.value = updated
        if (updated.isEmpty()) {
            selectedIndexFlow.value = 0
            beforeBmpFlow.value = null
            afterBmpFlow.value = null
            lastRunResultFlow.value = null
        } else {
            val nextIdx = selectedIndexFlow.value.coerceIn(0, updated.lastIndex)
            selectPreviewIndex(nextIdx)
        }
    }

    fun clearAllImages() {
        rawItemsFlow.value = emptyList()
        selectedIndexFlow.value = 0
        beforeBmpFlow.value = null
        afterBmpFlow.value = null
        lastRunResultFlow.value = null
    }

    fun selectPreviewIndex(index: Int) {
        val list = rawItemsFlow.value
        if (index !in list.indices) return
        selectedIndexFlow.value = index
        afterBmpFlow.value = null
        lastRunResultFlow.value = null
        loadPreviewBitmapFor(list[index].uri)
    }

    private fun loadPreviewBitmapFor(uri: Uri) {
        previewLoadJob?.cancel()
        previewLoadJob = viewModelScope.launch {
            val bmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = 1536)
            beforeBmpFlow.value = bmp
        }
    }

    // ---- Config Mutators ----

    fun updateEnableSuperRes(enabled: Boolean) {
        configFlow.value = configFlow.value.copy(enableSuperRes = enabled)
    }

    fun updateScalingMode(mode: EnhancerScalingMode) {
        configFlow.value = configFlow.value.copy(scalingMode = mode)
    }

    fun updateFixedMultiplier(multiplier: FixedScaleMultiplier) {
        configFlow.value = configFlow.value.copy(fixedMultiplier = multiplier)
    }

    fun updateQualityTier(tier: EnhancerQualityTier) {
        configFlow.value = configFlow.value.copy(qualityTier = tier)
    }

    fun updateContentProfile(profile: EnhancerContentProfile) {
        configFlow.value = configFlow.value.copy(contentProfile = profile)
    }

    fun updateTargetPreset(preset: TargetResolutionPreset) {
        val cfg = configFlow.value
        configFlow.value = if (preset == TargetResolutionPreset.CUSTOM) {
            cfg.copy(
                targetPreset = preset,
                customMinWidthPx = customMinWFlow.value.toIntOrNull()?.coerceIn(64, 32768),
                customMinHeightPx = customMinHFlow.value.toIntOrNull()?.coerceIn(64, 32768)
            )
        } else {
            cfg.copy(targetPreset = preset)
        }
    }

    fun updateCustomMinDimensions(widthText: String, heightText: String) {
        val cleanW = widthText.filter { it.isDigit() }.take(5)
        val cleanH = heightText.filter { it.isDigit() }.take(5)
        customMinWFlow.value = cleanW
        customMinHFlow.value = cleanH
        configFlow.value = configFlow.value.copy(
            targetPreset = TargetResolutionPreset.CUSTOM,
            customMinWidthPx = cleanW.toIntOrNull()?.coerceIn(64, 32768),
            customMinHeightPx = cleanH.toIntOrNull()?.coerceIn(64, 32768)
        )
    }

    fun updateOrientationAware(enabled: Boolean) {
        configFlow.value = configFlow.value.copy(orientationAware = enabled)
    }

    fun updateResamplePolicy(policy: TargetResamplePolicy) {
        configFlow.value = configFlow.value.copy(resamplePolicy = policy)
    }

    fun updateTileSizeOption(option: EnhancerTileSizeOption) {
        configFlow.value = configFlow.value.copy(tileSizeOption = option)
    }

    fun updateAlphaMode(mode: AlphaUpscaleMode) {
        configFlow.value = configFlow.value.copy(alphaMode = mode)
    }

    fun updateSolidFillArgb(argb: Int) {
        configFlow.value = configFlow.value.copy(solidFillArgb = argb)
    }

    fun updateEnablePortraitEnhance(enabled: Boolean) {
        configFlow.value = configFlow.value.copy(enablePortraitEnhance = enabled)
    }

    fun updatePortraitBlendStrength(strength: Float) {
        configFlow.value = configFlow.value.copy(portraitBlendStrength = strength.coerceIn(0.1f, 1.0f))
    }

    fun updateEnableBwColorize(enabled: Boolean) {
        configFlow.value = configFlow.value.copy(enableBwColorize = enabled)
    }

    fun updateColorizeSaturation(sat: Float) {
        configFlow.value = configFlow.value.copy(colorizeSaturation = sat.coerceIn(0.4f, 1.8f))
    }

    fun updateEnableBgRemoval(enabled: Boolean) {
        configFlow.value = configFlow.value.copy(enableBgRemoval = enabled)
    }

    fun updateBgRemovalBackdrop(solid: Boolean, argb: Int? = null) {
        val cur = configFlow.value
        configFlow.value = cur.copy(
            bgRemovalSolidBackdrop = solid,
            bgRemovalBackdropArgb = argb ?: cur.bgRemovalBackdropArgb
        )
    }

    fun updateBgRemovalFeatherAndExpand(featherPx: Int, expandPx: Int) {
        configFlow.value = configFlow.value.copy(
            bgRemovalFeatherPx = featherPx.coerceIn(0, 12),
            bgRemovalExpandPx = expandPx.coerceIn(-12, 12)
        )
    }

    fun updateOutputFormat(format: EnhancerOutputFormat) {
        configFlow.value = configFlow.value.copy(outputFormat = format)
    }

    fun updateQualityPreset(preset: EnhancerQualityPreset) {
        configFlow.value = configFlow.value.copy(qualityPreset = preset)
    }

    fun updateCustomQuality(q: Int) {
        configFlow.value = configFlow.value.copy(
            qualityPreset = EnhancerQualityPreset.CUSTOM,
            customQuality = q.coerceIn(10, 100)
        )
    }

    fun updatePreserveExif(preserveExif: Boolean, preserveGps: Boolean) {
        configFlow.value = configFlow.value.copy(
            preserveExifMetadata = preserveExif,
            preserveGpsTags = preserveExif && preserveGps
        )
    }

    fun updateExecutionBackend(backend: EnhancerExecutionBackend) {
        configFlow.value = configFlow.value.copy(executionBackend = backend)
    }

    fun updatePreferHardwareAcceleration(enabled: Boolean) {
        configFlow.value = configFlow.value.copy(preferHardwareAcceleration = enabled)
    }

    fun selectModelOverride(capability: LocalAiCapability, modelId: String?) {
        val cur = configFlow.value
        configFlow.value = when (capability) {
            LocalAiCapability.SUPER_RES_UPSCALE -> cur.copy(superResModelOverrideId = modelId)
            LocalAiCapability.FACE_RESTORATION -> cur.copy(faceModelOverrideId = modelId)
            LocalAiCapability.PHOTO_COLORIZATION -> cur.copy(colorizeModelOverrideId = modelId)
            LocalAiCapability.BACKGROUND_REMOVAL -> cur.copy(bgRemovalModelOverrideId = modelId)
            else -> cur
        }
    }

    // ---- Custom Output Folder ----

    fun setCustomOutputFolderTree(treeUri: Uri?, displayName: String?) {
        viewModelScope.launch {
            if (treeUri != null) {
                runCatching {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    appContext.contentResolver.takePersistableUriPermission(treeUri, flags)
                }
                val friendlyName = displayName?.takeIf { it.isNotBlank() }
                    ?: runCatching {
                        DocumentsContract.getTreeDocumentId(treeUri).substringAfter(':', treeUri.lastPathSegment.orEmpty())
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: appContext.getString(R.string.enhancer_folder_custom_default)
                settingsPreferences.setCustomExportTreeUri(treeUri.toString(), friendlyName)
                _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_folder_set, friendlyName))
            } else {
                settingsPreferences.setCustomExportTreeUri(null, null)
                _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_folder_reset))
            }
        }
    }

    /**
     * Resolves a browsable local directory path when the output folder lives in primary shared
     * storage (`DCIM/1337 Suite` or a primary SAF DocumentTree), or returns an external SAF [Uri]
     * if it belongs to a third-party/removable provider.
     */
    fun resolveOutputFolderNavigationTarget(): Pair<String?, Uri?> {
        val treeStr = settingsPreferences.settingsState.value.customExportTreeUri
        if (treeStr.isNullOrBlank()) {
            val defaultDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
                "1337 Suite"
            ).apply { mkdirs() }
            return defaultDir.absolutePath to null
        }
        val treeUri = runCatching { Uri.parse(treeStr) }.getOrNull() ?: return null to null
        if (treeUri.authority == "com.android.externalstorage.documents") {
            val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
            if (docId.startsWith("primary:")) {
                val rel = docId.removePrefix("primary:").trim('/')
                val resolved = if (rel.isEmpty()) {
                    Environment.getExternalStorageDirectory()
                } else {
                    File(Environment.getExternalStorageDirectory(), rel)
                }
                return resolved.absolutePath to treeUri
            }
        }
        return null to treeUri
    }

    // ---- Execution (Interactive Single + Unlimited Batch Queue) ----

    fun runInteractiveSingle() {
        val active = uiState.value.activeItem
        if (active == null) {
            _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_select_image))
            return
        }
        if (isRunningFlow.value) return
        val cfg = configFlow.value
        if (!cfg.enableSuperRes && !cfg.enablePortraitEnhance && !cfg.enableBwColorize && !cfg.enableBgRemoval) {
            _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_enable_pass))
            return
        }

        activeSingleJob = viewModelScope.launch {
            isRunningFlow.value = true
            progressPctFlow.value = 0
            progressMsgFlow.value = appContext.getString(R.string.enhancer_prog_starting, active.displayName)
            try {
                val result = enhancerEngine.enhanceAndExport(
                    photoUri = active.uri,
                    config = cfg,
                    displayNameOverride = active.displayName,
                    createPreviewBitmap = true
                ) { pct, msg ->
                    progressPctFlow.value = pct
                    progressMsgFlow.value = msg
                }.getOrThrow()

                result.previewBitmap?.let { bmp ->
                    afterBmpFlow.value = bmp
                }
                lastRunResultFlow.value = result
                _events.tryEmit(
                    UiText.StringResource(
                        R.string.enhancer_msg_saved_result,
                        result.outputWidth,
                        result.outputHeight,
                        result.engineSummary
                    )
                )

                activityHistoryRepository.recordCompleted(
                    category = ActivityCategory.LOCAL_AI,
                    title = appContext.getString(R.string.enhancer_history_title, active.displayName),
                    subtitle = appContext.getString(
                        R.string.enhancer_history_sub,
                        result.outputWidth,
                        result.outputHeight,
                        result.engineSummary
                    ),
                    status = appContext.getString(R.string.local_ai_status_completed),
                    engineOrTierLabel = appContext.getString(cfg.executionBackend.labelRes),
                    outputUriStrings = listOf(result.exportedUri.toString()),
                    rerunType = ActivityRerunType.AI_ENHANCER_STUDIO,
                    rerunPayload = active.uri.toString(),
                    durationMs = result.elapsedMs
                )
                studioDraftManager?.clearDraft(StudioDraftDomain.AI_ENHANCER_STUDIO)
            } catch (ce: CancellationException) {
                _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_cancelled))
            } catch (mre: ModelRequiredException) {
                _events.tryEmit(
                    UiText.StringResource(
                        R.string.enhancer_msg_model_required,
                        UiText.StringResource(mre.capability.titleRes),
                        mre.suggestedModels.firstOrNull().orEmpty()
                    )
                )
            } catch (t: Throwable) {
                _events.tryEmit(UserFriendlyErrorMapper.map(t))
            } finally {
                isRunningFlow.value = false
            }
        }
    }

    fun cancelInteractiveSingle() {
        activeSingleJob?.cancel()
        activeSingleJob = null
    }

    fun enqueueUnlimitedBatch() {
        val currentItems = rawItemsFlow.value
        if (currentItems.isEmpty()) {
            _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_add_batch_photos))
            return
        }
        val cfg = configFlow.value
        if (!cfg.enableSuperRes && !cfg.enablePortraitEnhance && !cfg.enableBwColorize && !cfg.enableBgRemoval) {
            _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_enable_pass_short))
            return
        }
        val modeLabel = buildString {
            if (cfg.enableSuperRes) {
                append(
                    if (cfg.scalingMode == EnhancerScalingMode.FIXED_MULTIPLIER) {
                        cfg.fixedMultiplier.label
                    } else {
                        cfg.targetPreset.shortLabel
                    }
                )
            }
            if (cfg.enablePortraitEnhance) append(" + ${appContext.getString(R.string.enhancer_pass_portrait)}")
            if (cfg.enableBwColorize) append(" + ${appContext.getString(R.string.enhancer_pass_colorize)}")
            if (cfg.enableBgRemoval) append(" + ${appContext.getString(R.string.enhancer_pass_cutout)}")
        }.trim().trimStart('+').trim()

        val spec = EnhancerBatchJobSpec(
            summaryTitle = appContext.getString(R.string.enhancer_batch_title, modeLabel, currentItems.size),
            items = currentItems.map { raw ->
                EnhancerBatchItemSpec(
                    uriString = raw.uri.toString(),
                    displayName = raw.displayName,
                    sourceWidth = raw.width,
                    sourceHeight = raw.height
                )
            },
            config = cfg
        )
        jobQueueRepository.enqueueAiEnhancerBatchAsync(spec)
        _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_batch_queued, currentItems.size))
    }

    // ---- Batch & Model Controls ----

    fun pauseBatchJob(batchId: String) = viewModelScope.launch { jobQueueRepository.pauseJob(batchId) }
    fun resumeBatchJob(batchId: String) = viewModelScope.launch { jobQueueRepository.resumeJob(batchId) }
    fun cancelBatchJob(batchId: String) = viewModelScope.launch { jobQueueRepository.cancelJob(batchId) }
    fun retryBatchJob(batchId: String) = viewModelScope.launch { jobQueueRepository.retryFailedItems(batchId) }
    fun removeBatchJob(batchId: String) = viewModelScope.launch { jobQueueRepository.removeJob(batchId) }
    fun clearCompletedBatchJobs() = viewModelScope.launch { jobQueueRepository.clearFinishedJobs() }
    fun clearQueuedBatchJobs() = viewModelScope.launch { jobQueueRepository.clearQueuedJobs() }

    fun downloadCatalogModel(modelId: String, forceMobile: Boolean = false) {
        val allowMobile = settingsPreferences.settingsState.value.allowMobileDataTransfers
        OnnxModelDownloadScheduler.enqueueDownload(
            context = appContext,
            modelId = modelId,
            allowMobileDataSetting = allowMobile,
            forceMobileDataOverride = forceMobile
        )
        _events.tryEmit(
            UiText.StringResource(
                if (!allowMobile && !forceMobile) {
                    R.string.enhancer_msg_dl_queued_wifi
                } else {
                    R.string.enhancer_msg_dl_started
                }
            )
        )
    }

    fun cancelCatalogDownload(modelId: String) {
        OnnxModelDownloadScheduler.cancelDownload(appContext, modelId)
    }

    fun importCustomModelFile(
        uri: Uri,
        name: String,
        description: String,
        ratings: Map<LocalAiCapability, Float>,
        scaleOverride: Int?
    ) {
        viewModelScope.launch {
            isImportingModelFlow.value = true
            customModelDiagFlow.value = UiText.StringResource(R.string.enhancer_diag_probing)
            modelRepository.importCustomEnhancerModel(
                uri = uri,
                modelName = name,
                description = description,
                capabilityRatings = ratings,
                scaleFactorOverride = scaleOverride
            ).onSuccess { (state, report) ->
                customModelDiagFlow.value = UiText.StringResource(
                    R.string.enhancer_diag_loaded,
                    state.spec.name,
                    report.diagnosticsSummary
                )
                _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_imported, state.spec.name))
            }.onFailure { err ->
                val friendly = UserFriendlyErrorMapper.map(err)
                customModelDiagFlow.value = friendly
                _events.tryEmit(friendly)
            }
            isImportingModelFlow.value = false
        }
    }

    fun renameCustomModel(modelId: String, newName: String) {
        viewModelScope.launch {
            modelRepository.renameCustomModel(modelId, newName)
                .onSuccess { _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_renamed, newName)) }
                .onFailure { _events.tryEmit(UserFriendlyErrorMapper.map(it)) }
        }
    }

    fun deleteCustomModel(modelId: String, modelName: String) {
        viewModelScope.launch {
            modelRepository.deleteInstalledModel(modelId)
                .onSuccess { _events.tryEmit(UiText.StringResource(R.string.enhancer_msg_deleted, modelName)) }
                .onFailure { _events.tryEmit(UserFriendlyErrorMapper.map(it)) }
        }
    }

    private fun detectMissingRequiredModel(
        cfg: EnhancerJobConfig,
        installedCaps: Set<LocalAiCapability>,
        allModels: List<LocalAiModelState>
    ): AiEnhancerMissingModelInfo? {
        if (cfg.enableSuperRes &&
            cfg.executionBackend == EnhancerExecutionBackend.ON_DEVICE_ONNX &&
            LocalAiCapability.SUPER_RES_UPSCALE !in installedCaps
        ) {
            val recId = if (cfg.qualityTier == EnhancerQualityTier.FAST) {
                "span-4x"
            } else {
                "realesrgan-x4plus"
            }
            val modelName = allModels.firstOrNull { it.spec.id == recId }?.spec?.name ?: recId
            return AiEnhancerMissingModelInfo(
                capability = LocalAiCapability.SUPER_RES_UPSCALE,
                recommendedModelId = recId,
                recommendedModelName = modelName
            )
        }
        if (cfg.enableBwColorize && LocalAiCapability.PHOTO_COLORIZATION !in installedCaps) {
            val rec = allModels.firstOrNull { it.spec.supports(LocalAiCapability.PHOTO_COLORIZATION) }
            return AiEnhancerMissingModelInfo(
                capability = LocalAiCapability.PHOTO_COLORIZATION,
                recommendedModelId = rec?.spec?.id ?: "ddcolor-tiny",
                recommendedModelName = rec?.spec?.name ?: "DDColor (B&W Photo Colorizer)"
            )
        }
        if (cfg.enablePortraitEnhance &&
            cfg.executionBackend == EnhancerExecutionBackend.ON_DEVICE_ONNX &&
            LocalAiCapability.FACE_RESTORATION !in installedCaps
        ) {
            return AiEnhancerMissingModelInfo(
                capability = LocalAiCapability.FACE_RESTORATION,
                recommendedModelId = "gfpgan-v1.4",
                recommendedModelName = "GFPGAN v1.4"
            )
        }
        if (cfg.enableBgRemoval && LocalAiCapability.BACKGROUND_REMOVAL !in installedCaps) {
            return AiEnhancerMissingModelInfo(
                capability = LocalAiCapability.BACKGROUND_REMOVAL,
                recommendedModelId = "isnet-general-use",
                recommendedModelName = "IS-Net General"
            )
        }
        return null
    }

    override fun onCleared() {
        activeSingleJob?.cancel()
        previewLoadJob?.cancel()
        beforeBmpFlow.value = null
        afterBmpFlow.value = null
        lastRunResultFlow.value = null
        screenLease?.close()
        super.onCleared()
    }

    companion object {
        fun factory(
            context: Context,
            enhancerEngine: AiImageEnhancerEngine,
            localAiImageEngine: LocalAiImageEngine,
            modelRepository: LocalAiModelRepository,
            jobQueueRepository: JobQueueRepository,
            activityHistoryRepository: ActivityHistoryRepository,
            serverConfigRepository: ServerConfigRepository,
            settingsPreferences: AppSettingsPreferences,
            presetRepository: PresetRepository? = null,
            studioDraftManager: StudioDraftManager? = null,
            onnxSessionPool: OnnxSessionPool? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return AiEnhancerStudioViewModel(
                    appContext = context.applicationContext,
                    enhancerEngine = enhancerEngine,
                    localAiImageEngine = localAiImageEngine,
                    modelRepository = modelRepository,
                    jobQueueRepository = jobQueueRepository,
                    activityHistoryRepository = activityHistoryRepository,
                    serverConfigRepository = serverConfigRepository,
                    settingsPreferences = settingsPreferences,
                    presetRepository = presetRepository,
                    studioDraftManager = studioDraftManager,
                    onnxSessionPool = onnxSessionPool
                ) as T
            }
        }
    }
}
