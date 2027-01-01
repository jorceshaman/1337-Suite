package com.danielsapps.suite1337.ui.camera.pro

import com.danielsapps.suite1337.core.camera.burst.AddMeAlignmentTelemetry
import com.danielsapps.suite1337.core.camera.burst.AddMeSessionStage
import com.danielsapps.suite1337.core.camera.burst.MultiExposureBlendMode
import com.danielsapps.suite1337.core.camera.burst.ProComputationalMode
import com.danielsapps.suite1337.core.camera.burst.VirtualNdStrength
import com.danielsapps.suite1337.core.camera.pro.FocusPeakingColor
import com.danielsapps.suite1337.core.camera.pro.FramingGridMode
import com.danielsapps.suite1337.core.camera.pro.ImportedCameraShot
import com.danielsapps.suite1337.core.camera.pro.ProCameraCaptureOutcome
import com.danielsapps.suite1337.core.camera.pro.ProCameraCustomPreset
import com.danielsapps.suite1337.core.camera.pro.ProCameraMathAndPolicies
import com.danielsapps.suite1337.core.camera.pro.ProCameraMode
import com.danielsapps.suite1337.core.camera.pro.ProCaptureFormat
import com.danielsapps.suite1337.core.camera.pro.ProCaptureRequestParams
import com.danielsapps.suite1337.core.camera.pro.ProLensInfo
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
import com.danielsapps.suite1337.core.camera.pro.VideoAudioPolicyDecision
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo

data class ProCameraUiState(
    val lenses: List<ProLensInfo> = emptyList(),
    val selectedLensIndex: Int = 0,
    val mode: ProCameraMode = ProCameraMode.PHOTO,
    val computationalMode: ProComputationalMode = ProComputationalMode.SINGLE,
    val virtualNdStrength: VirtualNdStrength = VirtualNdStrength.ND8,
    val multiExposureTargetShots: Int = 3,
    val multiExposureCapturedCount: Int = 0,
    val multiExposureBlendMode: MultiExposureBlendMode = MultiExposureBlendMode.AVERAGE,
    val onionSkinAlpha: Float = 0.48f,
    val astroTargetFrames: Int = 12,
    val burstCaptureProgress: Pair<Int, Int>? = null,
    val activeBackgroundMergePercent: Int? = null,
    val activeBackgroundMergeCount: Int = 0,
    val addMeStage: AddMeSessionStage = AddMeSessionStage.IDLE,
    val addMeTelemetry: AddMeAlignmentTelemetry = AddMeAlignmentTelemetry(),
    val addMeGhostAlpha: Float = 0.55f,
    val addMeSaveFrameB: Boolean = false,
    val isPhotoScanFeatureEnabled: Boolean = true,
    val captureFormat: ProCaptureFormat = ProCaptureFormat.RAW_PLUS_JPEG,
    val resolutionTier: ProResolutionTier = ProResolutionTier.BINNED_STANDARD,
    val activeControlTab: ProManualControlTab = ProManualControlTab.ISO,
    val isoAuto: Boolean = true,
    val isoValue: Int = 100,
    val meteredIso: Int? = null,
    val shutterAuto: Boolean = true,
    val shutterNs: Long = 8_000_000L,
    val meteredShutterNs: Long? = null,
    val evStepIndex: Int = 0,
    val aeAfLocked: Boolean = false,
    val wbPreset: ProWhiteBalancePreset = ProWhiteBalancePreset.AUTO,
    val wbKelvin: Int = 5500,
    val wbTint: Float = 0f,
    val focusAuto: Boolean = true,
    val focusDistanceDiopters: Float = 0f,
    val peakingColor: FocusPeakingColor = FocusPeakingColor.OFF,
    val showZebra: Boolean = false,
    val showHistogram: Boolean = true,
    val showSpiritLevel: Boolean = true,
    val framingGrid: FramingGridMode = FramingGridMode.RULE_OF_THIRDS,
    val selfTimer: SelfTimerSeconds = SelfTimerSeconds.OFF,
    val palmGestureEnabled: Boolean = false,
    val volumeShutterEnabled: Boolean = true,
    val presets: Map<Int, ProCameraCustomPreset> = emptyMap(),
    val activePresetSlot: Int? = null,
    val videoColorProfile: ProVideoColorProfile = ProVideoColorProfile.STANDARD_SDR,
    val videoFps: ProVideoFps = ProVideoFps.FPS_30,
    val videoMicSource: ProVideoMicSource = ProVideoMicSource.CAMCORDER,
    val videoAudioEnabled: Boolean = true,
    val hasRecordAudioPermission: Boolean = false,
    val micPermissionDeclined: Boolean = false,
    val videoLutOutputMode: ProVideoLutOutputMode = ProVideoLutOutputMode.MONITOR_ONLY_CLEAN_LOG,
    val availableLuts: List<LutEntryInfo> = emptyList(),
    val selectedLutId: String? = null,
    val lutIntensity: Float = 1.0f,
    val hlgFallbackActive: Boolean = false,
    val isRecording: Boolean = false,
    val recordingElapsedSec: Int = 0,
    val lutBakePercent: Int? = null,
    val stereoLeftDbfs: Float = ProCameraMathAndPolicies.MIN_DBFS,
    val stereoRightDbfs: Float = ProCameraMathAndPolicies.MIN_DBFS,
    val countdownSeconds: Int? = null,
    val palmCountdownActive: Boolean = false,
    val spiritLevel: SpiritLevelState = SpiritLevelState(),
    val saveTargets: List<ProSaveTarget> = emptyList(),
    val selectedSaveTargetId: String = DEFAULT_SAVE_TARGET_ID,
    val lastCapture: ProCameraCaptureOutcome? = null,
    val isCapturing: Boolean = false,
    val ingestSessionActive: Boolean = false,
    val ingestAutoImport: Boolean = true,
    val ingestMoveOriginal: Boolean = false,
    val importedShots: List<ImportedCameraShot> = emptyList(),
    val showSettingsSheet: Boolean = false,
    val showIngestSheet: Boolean = false
) {
    val activeLens: ProLensInfo? get() = lenses.getOrNull(selectedLensIndex)
    val selectedLut: LutEntryInfo? get() = availableLuts.firstOrNull { it.id == selectedLutId }
    val activeSaveTarget: ProSaveTarget
        get() = saveTargets.firstOrNull { it.id == selectedSaveTargetId }
            ?: saveTargets.firstOrNull()
            ?: ProSaveTarget(
                id = DEFAULT_SAVE_TARGET_ID,
                kind = ProSaveDestinationKind.DEFAULT_DCIM_SUITE,
                displayLabel = "DCIM/1337 Suite",
                relativePath = ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH
            )

    val resolvedFormatDecision
        get() = activeLens?.let { ProCameraMathAndPolicies.resolveEffectiveCaptureFormat(captureFormat, it) }

    val resolvedResolutionDecision
        get() = activeLens?.let { lens ->
            val fmt = resolvedFormatDecision?.effectiveFormat ?: captureFormat
            ProCameraMathAndPolicies.resolveEffectiveResolutionTier(resolutionTier, lens, fmt)
        }

    val videoAudioPolicy: VideoAudioPolicyDecision
        get() = ProCameraMathAndPolicies.resolveVideoAudioPolicy(
            mode = mode,
            audioEnabledByUser = videoAudioEnabled,
            hasRecordAudioPermission = hasRecordAudioPermission,
            permissionDeclined = micPermissionDeclined
        )

    fun toCaptureRequestParams(): ProCaptureRequestParams = ProCaptureRequestParams(
        mode = mode,
        computationalMode = computationalMode,
        captureFormat = captureFormat,
        resolutionTier = resolutionTier,
        isoAuto = isoAuto,
        isoValue = isoValue,
        shutterAuto = shutterAuto,
        shutterNs = shutterNs,
        evStepIndex = evStepIndex,
        aeAfLocked = aeAfLocked,
        wbPreset = wbPreset,
        wbKelvin = wbKelvin,
        wbTint = wbTint,
        focusAuto = focusAuto,
        focusDistanceDiopters = focusDistanceDiopters,
        videoColorProfile = videoColorProfile,
        videoFps = videoFps,
        computeHistogram = showHistogram || showZebra,
        computePeaking = peakingColor != FocusPeakingColor.OFF,
        detectPalm = palmGestureEnabled,
        exifOrientationDegrees = spiritLevel.exifOrientationDegrees
    )

    companion object {
        const val DEFAULT_SAVE_TARGET_ID = "default_dcim_suite"
    }
}
