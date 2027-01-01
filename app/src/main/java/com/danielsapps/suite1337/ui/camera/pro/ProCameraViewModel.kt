package com.danielsapps.suite1337.ui.camera.pro

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.camera.burst.AddMeAlignmentTelemetry
import com.danielsapps.suite1337.core.camera.burst.AddMeSessionStage
import com.danielsapps.suite1337.core.camera.burst.BurstCapturePipeline
import com.danielsapps.suite1337.core.camera.burst.MultiExposureBlendMode
import com.danielsapps.suite1337.core.camera.burst.ProComputationalMode
import com.danielsapps.suite1337.core.camera.burst.VirtualNdStrength
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanSessionCoordinator
import com.danielsapps.suite1337.core.camera.pro.FocusPeakingColor
import com.danielsapps.suite1337.core.camera.pro.FocusPeakingWorkspace
import com.danielsapps.suite1337.core.camera.pro.FramingGridMode
import com.danielsapps.suite1337.core.camera.pro.ImportedCameraShot
import com.danielsapps.suite1337.core.camera.pro.ProCameraCaptureOutcome
import com.danielsapps.suite1337.core.camera.pro.ProCameraCustomPreset
import com.danielsapps.suite1337.core.camera.pro.ProCameraExportHelper
import com.danielsapps.suite1337.core.camera.pro.ProCameraLensDiscovery
import com.danielsapps.suite1337.core.camera.pro.ProCameraMathAndPolicies
import com.danielsapps.suite1337.core.camera.pro.ProCameraMode
import com.danielsapps.suite1337.core.camera.pro.ProCameraPresetCodec
import com.danielsapps.suite1337.core.camera.pro.ProCaptureFormat
import com.danielsapps.suite1337.core.camera.pro.ProManualControlTab
import com.danielsapps.suite1337.core.camera.pro.ProResolutionTier
import com.danielsapps.suite1337.core.camera.pro.ProSaveDestinationKind
import com.danielsapps.suite1337.core.camera.pro.ProSaveTarget
import com.danielsapps.suite1337.core.camera.pro.ProVideoColorProfile
import com.danielsapps.suite1337.core.camera.pro.ProVideoFps
import com.danielsapps.suite1337.core.camera.pro.ProVideoLutOutputMode
import com.danielsapps.suite1337.core.camera.pro.ProVideoMicSource
import com.danielsapps.suite1337.core.camera.pro.ProWhiteBalancePreset
import com.danielsapps.suite1337.core.camera.pro.SelfTimerSeconds
import com.danielsapps.suite1337.core.camera.pro.SpiritLevelState
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaEngine
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.Lut3dTable
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.FolderSyncDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProCameraViewModel(
    private val appContext: Context,
    private val settingsPreferences: AppSettingsPreferences,
    val exportDestinationManager: ExportDestinationManager,
    private val lutRepository: LutRepository,
    private val mediaStoreRepository: MediaStoreRepository,
    private val folderSyncDao: FolderSyncDao,
    private val privacyLockManager: PrivacyLockManager,
    val mediaEngine: MediaEngine,
    private val editConversionRegistry: UnifiedEditConversionRegistry? = null,
    private val onnxSessionLeaseManager: OnnxSessionLeaseManager? = null,
    private val localAiImageEngine: LocalAiImageEngine? = null,
    private val localAiModelRepository: LocalAiModelRepository? = null,
    private val imageFormatTranscoder: ImageFormatTranscoder? = null
) : ViewModel() {

    val histogramWorkspace = HistogramWorkspace()
    val peakingWorkspace = FocusPeakingWorkspace()
    val exportHelper = ProCameraExportHelper(appContext, exportDestinationManager)
    val photoScanCoordinator = PhotoScanSessionCoordinator(
        context = appContext,
        scope = viewModelScope,
        settingsPreferences = settingsPreferences,
        exportHelper = exportHelper,
        editConversionRegistry = editConversionRegistry,
        onCaptureSaved = ::onCaptureSaved,
        onLockAeAfChanged = { locked -> _uiState.update { it.copy(aeAfLocked = locked) } },
        onMessage = ::emitMessage
    )

    private val _uiState = MutableStateFlow(ProCameraUiState())
    val uiState: StateFlow<ProCameraUiState> = _uiState.asStateFlow()

    private val _activeLutTable = MutableStateFlow<Lut3dTable?>(null)
    val activeLutTable: StateFlow<Lut3dTable?> = _activeLutTable.asStateFlow()

    private val _addMeGhostBitmap = MutableStateFlow<Bitmap?>(null)
    val addMeGhostBitmap: StateFlow<Bitmap?> = _addMeGhostBitmap.asStateFlow()

    private val _onionSkinBitmap = MutableStateFlow<Bitmap?>(null)
    val onionSkinBitmap: StateFlow<Bitmap?> = _onionSkinBitmap.asStateFlow()

    private val _messages = MutableSharedFlow<UiText>(extraBufferCapacity = 8)
    val messages: SharedFlow<UiText> = _messages.asSharedFlow()

    var onAddMeReferenceChanged: ((FloatArray?, FloatArray?) -> Unit)? = null

    val burstPipeline = BurstCapturePipeline(
        context = appContext,
        scope = viewModelScope,
        exportHelper = exportHelper,
        editConversionRegistry = editConversionRegistry,
        onnxSessionLeaseManager = onnxSessionLeaseManager,
        localAiImageEngine = localAiImageEngine,
        localAiModelRepository = localAiModelRepository,
        imageFormatTranscoder = imageFormatTranscoder,
        onCaptureSaved = ::onCaptureSaved,
        onBurstProgress = { done, total ->
            _uiState.update { it.copy(burstCaptureProgress = if (total > 0) done to total else null) }
        },
        onAddMeStageChanged = { stage ->
            _uiState.update {
                it.copy(
                    addMeStage = stage,
                    aeAfLocked = if (stage == AddMeSessionStage.READY_FOR_FRAME_B) true else it.aeAfLocked,
                    isCapturing = stage == AddMeSessionStage.EXTRACTING_SUBJECT_A
                )
            }
        },
        onAddMeGhostReady = { bmp, refLuma, refMask ->
            _addMeGhostBitmap.value = bmp
            onAddMeReferenceChanged?.invoke(refLuma, refMask)
        },
        onOnionSkinReady = { bmp, count ->
            _onionSkinBitmap.value = bmp
            _uiState.update { it.copy(multiExposureCapturedCount = count, isCapturing = false) }
        },
        onUnlockAeAfRequested = { _uiState.update { it.copy(aeAfLocked = false) } },
        onMessage = ::emitMessage,
        onError = { msg ->
            _uiState.update { it.copy(isCapturing = false, burstCaptureProgress = null) }
            emitMessage(UiText.StringResource(R.string.pro_camera_capture_error, msg))
        }
    )

    init {
        loadLenses()
        loadLuts()
        observePresetsAndSaveTargets()
        observeBurstMergeJobs()
    }

    private fun observeBurstMergeJobs() {
        val reg = editConversionRegistry ?: return
        viewModelScope.launch {
            reg.items.collect { list ->
                val active = list.filter {
                    (it.jobId.startsWith("procam_burst_") || it.jobId.startsWith("procam_addme_")) &&
                        it.state.isIncomplete
                }
                _uiState.update {
                    it.copy(
                        activeBackgroundMergeCount = active.size,
                        activeBackgroundMergePercent = active.firstOrNull()?.percent
                    )
                }
            }
        }
    }

    private fun loadLenses() {
        viewModelScope.launch(Dispatchers.IO) {
            val lenses = ProCameraLensDiscovery.discoverLenses(appContext)
            val defaultIdx = lenses.indexOfFirst { !it.isFrontFacing && it.zoomBadge == "1x" }
                .takeIf { it >= 0 }
                ?: lenses.indexOfFirst { !it.isFrontFacing }.takeIf { it >= 0 }
                ?: 0
            val defaultLens = lenses.getOrNull(defaultIdx)
            _uiState.update { state ->
                state.copy(
                    lenses = lenses,
                    selectedLensIndex = defaultIdx,
                    isoValue = defaultLens?.let { 100.coerceIn(it.isoRange) } ?: 100,
                    shutterNs = defaultLens?.let { 8_000_000L.coerceIn(it.exposureTimeNsRange) } ?: 8_000_000L
                )
            }
        }
    }

    private fun loadLuts() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = runCatching { lutRepository.ensureStarterLutsAndList() }.getOrDefault(emptyList())
            _uiState.update { it.copy(availableLuts = list) }
        }
    }

    private fun observePresetsAndSaveTargets() {
        viewModelScope.launch {
            combine(
                settingsPreferences.settingsFlow,
                folderSyncDao.observeProfiles(),
                privacyLockManager.isUnlocked,
                mediaStoreRepository.observeAllDiscoveredFolders()
            ) { settings, syncProfiles, privacyUnlocked, folders ->
                val presets = ProCameraPresetCodec.decodeMap(settings.proCameraPresetsJson)
                val targets = buildList {
                    add(
                        ProSaveTarget(
                            id = ProCameraUiState.DEFAULT_SAVE_TARGET_ID,
                            kind = ProSaveDestinationKind.DEFAULT_DCIM_SUITE,
                            displayLabel = appContext.getString(R.string.pro_camera_dest_default),
                            relativePath = ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH
                        )
                    )
                    if (!settings.customExportTreeUri.isNullOrBlank()) {
                        val name = settings.customExportDisplayName
                            ?: runCatching {
                                exportDestinationManager.resolveTreeDisplayName(Uri.parse(settings.customExportTreeUri))
                            }.getOrDefault("Custom Folder")
                        add(
                            ProSaveTarget(
                                id = "custom_saf",
                                kind = ProSaveDestinationKind.CUSTOM_SAF_TREE,
                                displayLabel = appContext.getString(R.string.pro_camera_dest_custom, name),
                                explicitTreeUri = settings.customExportTreeUri
                            )
                        )
                    }
                    syncProfiles.filter { it.localPath.isNotBlank() && it.localMountId == "internal" }.forEach { profile ->
                        add(
                            ProSaveTarget(
                                id = "sync:${profile.profileId}",
                                kind = ProSaveDestinationKind.FOLDER_SYNC_PAIRED_DIR,
                                displayLabel = appContext.getString(R.string.pro_camera_dest_sync, profile.name),
                                absoluteDirPath = profile.localPath
                            )
                        )
                    }
                    // Strictly expose .nomedia folders only when unlocked + Show Hidden Folders active
                    if (settings.showHiddenFolders && settings.isHiddenFoldersFeatureEnabled && privacyUnlocked) {
                        folders.filter { it.isHiddenFolder || it.hasNomedia }
                            .take(12)
                            .forEach { folder ->
                                val dirPath = folder.relativePath.takeIf { it.startsWith("/") }
                                    ?: "/storage/emulated/0/${folder.relativePath.trim('/')}"
                                add(
                                    ProSaveTarget(
                                        id = "nomedia:${folder.bucketId}",
                                        kind = ProSaveDestinationKind.UNLOCKED_NOMEDIA_DIR,
                                        displayLabel = appContext.getString(R.string.pro_camera_dest_nomedia, folder.displayName),
                                        absoluteDirPath = dirPath
                                    )
                                )
                            }
                    }
                }
                Triple(presets, targets, settings.isFeatureVisible(com.danielsapps.suite1337.core.settings.AppFeature.PHOTO_SCAN))
            }.collect { (presets, targets, photoScanEnabled) ->
                _uiState.update { state ->
                    val safeTargetId = if (targets.any { it.id == state.selectedSaveTargetId }) {
                        state.selectedSaveTargetId
                    } else {
                        ProCameraUiState.DEFAULT_SAVE_TARGET_ID
                    }
                    state.copy(
                        presets = presets,
                        saveTargets = targets,
                        selectedSaveTargetId = safeTargetId,
                        isPhotoScanFeatureEnabled = photoScanEnabled
                    )
                }
            }
        }
    }

    fun selectLens(index: Int) {
        _uiState.update { state ->
            val clamped = index.coerceIn(0, (state.lenses.size - 1).coerceAtLeast(0))
            val lens = state.lenses.getOrNull(clamped)
            state.copy(
                selectedLensIndex = clamped,
                isoValue = lens?.let { state.isoValue.coerceIn(it.isoRange) } ?: state.isoValue,
                shutterNs = lens?.let { state.shutterNs.coerceIn(it.exposureTimeNsRange) } ?: state.shutterNs,
                evStepIndex = lens?.let { state.evStepIndex.coerceIn(it.evCompensationRange) } ?: 0,
                hlgFallbackActive = false
            )
        }
    }

    fun setMode(mode: ProCameraMode) {
        _uiState.update { it.copy(mode = mode, hlgFallbackActive = false) }
    }

    fun setComputationalMode(compMode: ProComputationalMode) {
        if (_uiState.value.computationalMode == compMode) return
        if (compMode != ProComputationalMode.ADD_ME) burstPipeline.cancelAddMeSession()
        if (compMode != ProComputationalMode.MULTIPLE_EXPOSURE) burstPipeline.resetMultiExposure()
        if (compMode != ProComputationalMode.PHOTO_SCAN) photoScanCoordinator.resetSession()
        _uiState.update {
            it.copy(
                computationalMode = compMode,
                addMeStage = if (compMode == ProComputationalMode.ADD_ME) AddMeSessionStage.READY_FOR_FRAME_A else AddMeSessionStage.IDLE
            )
        }
    }

    fun setVirtualNdStrength(strength: VirtualNdStrength) {
        _uiState.update { it.copy(virtualNdStrength = strength) }
    }

    fun setMultiExposureTargetShots(shots: Int) {
        val clamped = shots.coerceIn(2, 5)
        burstPipeline.multiExposureSession.targetShots = clamped
        _uiState.update { it.copy(multiExposureTargetShots = clamped) }
    }

    fun setMultiExposureBlendMode(blendMode: MultiExposureBlendMode) {
        burstPipeline.multiExposureSession.blendMode = blendMode
        _uiState.update { it.copy(multiExposureBlendMode = blendMode) }
    }

    fun setOnionSkinAlpha(alpha: Float) {
        _uiState.update { it.copy(onionSkinAlpha = alpha.coerceIn(0.15f, 0.85f)) }
    }

    fun finishMultiExposureNow() {
        val s = _uiState.value
        burstPipeline.finishMultiExposureNow(s.captureFormat, s.activeSaveTarget)
    }

    fun resetMultiExposure() = burstPipeline.resetMultiExposure()

    fun setAstroTargetFrames(frames: Int) {
        _uiState.update { it.copy(astroTargetFrames = frames.coerceIn(8, 24)) }
    }

    fun setAddMeGhostAlpha(alpha: Float) {
        _uiState.update { it.copy(addMeGhostAlpha = alpha.coerceIn(0.15f, 0.90f)) }
    }

    fun setAddMeSaveFrameB(save: Boolean) {
        _uiState.update { it.copy(addMeSaveFrameB = save) }
    }

    fun onAddMeTelemetryUpdated(telemetry: AddMeAlignmentTelemetry) {
        _uiState.update { it.copy(addMeTelemetry = telemetry) }
    }

    fun cancelAddMeSession() = burstPipeline.cancelAddMeSession()

    fun retakeAddMeFrameA() {
        burstPipeline.cancelAddMeSession()
        _uiState.update { it.copy(addMeStage = AddMeSessionStage.READY_FOR_FRAME_A) }
    }

    fun onScreenStopped() {
        burstPipeline.abortActiveCaptureOnly()
        photoScanCoordinator.onScreenStopped()
    }

    override fun onCleared() {
        burstPipeline.abortAll()
        photoScanCoordinator.close()
        super.onCleared()
    }

    fun setCaptureFormat(format: ProCaptureFormat) {
        _uiState.update { it.copy(captureFormat = format) }
    }

    fun setResolutionTier(tier: ProResolutionTier) {
        _uiState.update { it.copy(resolutionTier = tier) }
    }

    fun setActiveControlTab(tab: ProManualControlTab) {
        _uiState.update { it.copy(activeControlTab = tab) }
    }

    fun setIso(auto: Boolean, value: Int? = null) {
        _uiState.update { state ->
            val range = state.activeLens?.isoRange ?: (50..3200)
            state.copy(
                isoAuto = auto,
                isoValue = value?.coerceIn(range) ?: state.isoValue.coerceIn(range),
                activePresetSlot = null
            )
        }
    }

    fun setShutter(auto: Boolean, shutterNs: Long? = null) {
        _uiState.update { state ->
            val range = state.activeLens?.exposureTimeNsRange ?: (ProCameraMathAndPolicies.MIN_SHUTTER_NS..1_000_000_000L)
            state.copy(
                shutterAuto = auto,
                shutterNs = shutterNs?.coerceIn(range) ?: state.shutterNs.coerceIn(range),
                activePresetSlot = null
            )
        }
    }

    fun setEvStepIndex(index: Int) {
        _uiState.update { state ->
            val range = state.activeLens?.evCompensationRange ?: (-6..6)
            state.copy(evStepIndex = index.coerceIn(range), activePresetSlot = null)
        }
    }

    fun setAeAfLocked(locked: Boolean) {
        _uiState.update { it.copy(aeAfLocked = locked) }
    }

    fun setWbPreset(preset: ProWhiteBalancePreset) {
        _uiState.update { state ->
            state.copy(
                wbPreset = preset,
                wbKelvin = if (preset == ProWhiteBalancePreset.MANUAL_KELVIN) state.wbKelvin else preset.kelvin,
                activePresetSlot = null
            )
        }
    }

    fun setWbKelvin(kelvin: Int) {
        _uiState.update {
            it.copy(
                wbPreset = ProWhiteBalancePreset.MANUAL_KELVIN,
                wbKelvin = kelvin.coerceIn(ProCameraMathAndPolicies.MIN_KELVIN, ProCameraMathAndPolicies.MAX_KELVIN),
                activePresetSlot = null
            )
        }
    }

    fun setWbTint(tint: Float) {
        _uiState.update {
            it.copy(
                wbPreset = if (it.wbPreset == ProWhiteBalancePreset.AUTO) ProWhiteBalancePreset.MANUAL_KELVIN else it.wbPreset,
                wbTint = tint.coerceIn(ProCameraMathAndPolicies.MIN_TINT, ProCameraMathAndPolicies.MAX_TINT),
                activePresetSlot = null
            )
        }
    }

    fun setFocus(auto: Boolean, diopters: Float? = null) {
        _uiState.update { state ->
            val maxD = state.activeLens?.minFocusDistanceDiopters?.takeIf { it > 0f } ?: 10f
            state.copy(
                focusAuto = auto,
                focusDistanceDiopters = diopters?.coerceIn(0f, maxD) ?: state.focusDistanceDiopters.coerceIn(0f, maxD),
                activePresetSlot = null
            )
        }
    }

    fun setPeakingColor(color: FocusPeakingColor) {
        _uiState.update { it.copy(peakingColor = color) }
    }

    fun setShowZebra(enabled: Boolean) {
        _uiState.update { it.copy(showZebra = enabled) }
    }

    fun setShowHistogram(enabled: Boolean) {
        _uiState.update { it.copy(showHistogram = enabled) }
    }

    fun setShowSpiritLevel(enabled: Boolean) {
        _uiState.update { it.copy(showSpiritLevel = enabled) }
    }

    fun setFramingGrid(mode: FramingGridMode) {
        _uiState.update { it.copy(framingGrid = mode) }
    }

    fun setSelfTimer(timer: SelfTimerSeconds) {
        _uiState.update { it.copy(selfTimer = timer) }
    }

    fun setPalmGestureEnabled(enabled: Boolean) {
        _uiState.update { it.copy(palmGestureEnabled = enabled) }
    }

    fun setVolumeShutterEnabled(enabled: Boolean) {
        _uiState.update { it.copy(volumeShutterEnabled = enabled) }
    }

    fun setVideoColorProfile(profile: ProVideoColorProfile) {
        _uiState.update { it.copy(videoColorProfile = profile, hlgFallbackActive = false) }
    }

    fun setVideoFps(fps: ProVideoFps) {
        _uiState.update { it.copy(videoFps = fps) }
    }

    fun setVideoMicSource(source: ProVideoMicSource) {
        _uiState.update { it.copy(videoMicSource = source) }
    }

    fun setVideoAudioEnabled(enabled: Boolean) {
        _uiState.update { it.copy(videoAudioEnabled = enabled) }
    }

    fun updateRecordAudioPermission(granted: Boolean, declined: Boolean) {
        _uiState.update { it.copy(hasRecordAudioPermission = granted, micPermissionDeclined = declined) }
    }

    fun setVideoLutOutputMode(mode: ProVideoLutOutputMode) {
        _uiState.update { it.copy(videoLutOutputMode = mode) }
    }

    fun selectLut(lutId: String?) {
        _uiState.update { it.copy(selectedLutId = lutId) }
        if (lutId.isNullOrBlank()) {
            _activeLutTable.value = null
            return
        }
        val entry = _uiState.value.availableLuts.firstOrNull { it.id == lutId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val table = runCatching { lutRepository.loadTable(entry.filePath) }.getOrNull()
            _activeLutTable.value = table
        }
    }

    fun importLutFromUri(uri: Uri) {
        viewModelScope.launch {
            lutRepository.importLut(uri).onSuccess { entry ->
                val list = withContext(Dispatchers.IO) { lutRepository.listLuts() }
                _uiState.update { it.copy(availableLuts = list, selectedLutId = entry.id) }
                val table = withContext(Dispatchers.IO) { runCatching { lutRepository.loadTable(entry.filePath) }.getOrNull() }
                _activeLutTable.value = table
            }.onFailure { err ->
                emitMessage(UiText.StringResource(R.string.pro_camera_capture_error, err.message ?: "LUT import failed"))
            }
        }
    }

    fun setSaveTarget(id: String) {
        _uiState.update { it.copy(selectedSaveTargetId = id) }
    }

    fun addCustomSafTarget(treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val label = exportDestinationManager.resolveTreeDisplayName(treeUri)
            settingsPreferences.setCustomExportTreeUri(treeUri.toString(), label)
            _uiState.update { it.copy(selectedSaveTargetId = "custom_saf") }
        }
    }

    fun savePresetSlot(slot: Int) {
        if (slot !in 1..3) return
        val s = _uiState.value
        val preset = ProCameraCustomPreset(
            slot = slot,
            mode = s.mode,
            computationalMode = s.computationalMode,
            captureFormat = s.captureFormat,
            resolutionTier = s.resolutionTier,
            isoAuto = s.isoAuto,
            isoValue = s.isoValue,
            shutterAuto = s.shutterAuto,
            shutterNs = s.shutterNs,
            evStepIndex = s.evStepIndex,
            wbPreset = s.wbPreset,
            wbKelvin = s.wbKelvin,
            wbTint = s.wbTint,
            focusAuto = s.focusAuto,
            focusDistanceDiopters = s.focusDistanceDiopters,
            peakingColor = s.peakingColor,
            showZebra = s.showZebra,
            showHistogram = s.showHistogram,
            showSpiritLevel = s.showSpiritLevel,
            framingGrid = s.framingGrid,
            selfTimer = s.selfTimer,
            palmGestureEnabled = s.palmGestureEnabled,
            videoColorProfile = s.videoColorProfile,
            videoFps = s.videoFps,
            videoMicSource = s.videoMicSource,
            videoLutOutputMode = s.videoLutOutputMode,
            selectedLutId = s.selectedLutId
        )
        val updated = s.presets.toMutableMap().apply { put(slot, preset) }
        _uiState.update { it.copy(presets = updated, activePresetSlot = slot) }
        viewModelScope.launch {
            settingsPreferences.setProCameraPresetsJson(ProCameraPresetCodec.encodeMap(updated))
        }
        emitMessage(UiText.StringResource(R.string.pro_camera_preset_saved, slot))
    }

    fun loadPresetSlot(slot: Int) {
        val preset = _uiState.value.presets[slot] ?: return
        _uiState.update { state ->
            state.copy(
                activePresetSlot = slot,
                mode = preset.mode,
                computationalMode = preset.computationalMode,
                captureFormat = preset.captureFormat,
                resolutionTier = preset.resolutionTier,
                isoAuto = preset.isoAuto,
                isoValue = preset.isoValue,
                shutterAuto = preset.shutterAuto,
                shutterNs = preset.shutterNs,
                evStepIndex = preset.evStepIndex,
                wbPreset = preset.wbPreset,
                wbKelvin = preset.wbKelvin,
                wbTint = preset.wbTint,
                focusAuto = preset.focusAuto,
                focusDistanceDiopters = preset.focusDistanceDiopters,
                peakingColor = preset.peakingColor,
                showZebra = preset.showZebra,
                showHistogram = preset.showHistogram,
                showSpiritLevel = preset.showSpiritLevel,
                framingGrid = preset.framingGrid,
                selfTimer = preset.selfTimer,
                palmGestureEnabled = preset.palmGestureEnabled,
                videoColorProfile = preset.videoColorProfile,
                videoFps = preset.videoFps,
                videoMicSource = preset.videoMicSource,
                videoLutOutputMode = preset.videoLutOutputMode,
                selectedLutId = preset.selectedLutId
            )
        }
        selectLut(preset.selectedLutId)
        emitMessage(UiText.StringResource(R.string.pro_camera_preset_loaded, slot))
    }

    fun onMeteringUpdated(iso: Int?, shutterNs: Long?) {
        _uiState.update { it.copy(meteredIso = iso, meteredShutterNs = shutterNs) }
    }

    fun onSpiritLevelUpdated(level: SpiritLevelState) {
        _uiState.update { it.copy(spiritLevel = level) }
        photoScanCoordinator.updateLatestOrientation(level.pitchDeg, level.rollDeg)
    }

    fun onStereoLevelUpdated(leftDb: Float, rightDb: Float) {
        _uiState.update { it.copy(stereoLeftDbfs = leftDb, stereoRightDbfs = rightDb) }
    }

    fun setRecordingState(recording: Boolean, elapsedSec: Int = 0) {
        _uiState.update { it.copy(isRecording = recording, recordingElapsedSec = elapsedSec) }
    }

    fun setLutBakePercent(percent: Int?) {
        _uiState.update { it.copy(lutBakePercent = percent) }
    }

    fun setHlgFallbackActive(active: Boolean) {
        _uiState.update { it.copy(hlgFallbackActive = active) }
    }

    fun setCountdown(seconds: Int?, fromPalm: Boolean = false) {
        _uiState.update { it.copy(countdownSeconds = seconds, palmCountdownActive = fromPalm && seconds != null) }
    }

    fun setCapturing(capturing: Boolean) {
        _uiState.update { it.copy(isCapturing = capturing) }
    }

    fun onCaptureSaved(outcome: ProCameraCaptureOutcome) {
        _uiState.update { it.copy(lastCapture = outcome, isCapturing = false) }
        mediaStoreRepository.refresh()
        emitMessage(UiText.StringResource(R.string.pro_camera_saved_snack, outcome.primaryDisplayName))
    }

    fun setIngestSessionActive(active: Boolean) {
        _uiState.update { it.copy(ingestSessionActive = active) }
    }

    fun setIngestAutoImport(enabled: Boolean) {
        _uiState.update { it.copy(ingestAutoImport = enabled) }
    }

    fun setIngestMoveOriginal(enabled: Boolean) {
        _uiState.update { it.copy(ingestMoveOriginal = enabled) }
    }

    fun appendImportedShots(shots: List<ImportedCameraShot>) {
        if (shots.isEmpty()) return
        _uiState.update { state ->
            val merged = (state.importedShots + shots).distinctBy { it.sourceMediaStoreId }
            val newest = shots.last()
            state.copy(
                importedShots = merged,
                lastCapture = ProCameraCaptureOutcome(
                    primaryUri = newest.importedUri,
                    primaryDisplayName = newest.displayName,
                    isDng = newest.isDng,
                    mimeType = newest.mimeType
                )
            )
        }
        mediaStoreRepository.refresh()
    }

    fun clearImportedShots() {
        _uiState.update { it.copy(importedShots = emptyList()) }
    }

    fun setShowSettingsSheet(show: Boolean) {
        _uiState.update { it.copy(showSettingsSheet = show) }
    }

    fun setShowIngestSheet(show: Boolean) {
        _uiState.update { it.copy(showIngestSheet = show) }
    }

    fun emitMessage(text: UiText) {
        _messages.tryEmit(text)
    }

    companion object {
        fun factory(
            appContext: Context,
            settingsPreferences: AppSettingsPreferences,
            exportDestinationManager: ExportDestinationManager,
            lutRepository: LutRepository,
            mediaStoreRepository: MediaStoreRepository,
            folderSyncDao: FolderSyncDao,
            privacyLockManager: PrivacyLockManager,
            mediaEngine: MediaEngine,
            editConversionRegistry: UnifiedEditConversionRegistry? = null,
            onnxSessionLeaseManager: OnnxSessionLeaseManager? = null,
            localAiImageEngine: LocalAiImageEngine? = null,
            localAiModelRepository: LocalAiModelRepository? = null,
            imageFormatTranscoder: ImageFormatTranscoder? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ProCameraViewModel(
                    appContext = appContext,
                    settingsPreferences = settingsPreferences,
                    exportDestinationManager = exportDestinationManager,
                    lutRepository = lutRepository,
                    mediaStoreRepository = mediaStoreRepository,
                    folderSyncDao = folderSyncDao,
                    privacyLockManager = privacyLockManager,
                    mediaEngine = mediaEngine,
                    editConversionRegistry = editConversionRegistry,
                    onnxSessionLeaseManager = onnxSessionLeaseManager,
                    localAiImageEngine = localAiImageEngine,
                    localAiModelRepository = localAiModelRepository,
                    imageFormatTranscoder = imageFormatTranscoder
                ) as T
            }
        }
    }
}
