package com.danielsapps.suite1337.ui.camera.photoscan

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanSessionCoordinator
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanSessionState
import com.danielsapps.suite1337.core.camera.pro.ProSaveTarget
import kotlinx.coroutines.launch

/**
 * Thin Compose host bridging [PhotoScanSessionCoordinator] to `ProCameraScreen`:
 * - Triggers haptic feedback (`✓`) when each quadrant dot finishes capturing.
 * - Auto-fires `onTriggerAutoCapture()` when the ~300 ms dwell completes.
 * - Renders [PhotoScanCaptureOverlay] and [PhotoScanReviewSheet].
 */
@Composable
fun PhotoScanProCameraHost(
    coordinator: PhotoScanSessionCoordinator,
    state: PhotoScanSessionState,
    saveTargets: List<ProSaveTarget>,
    selectedSaveTargetId: String,
    onSelectSaveTarget: (String) -> Unit,
    onTriggerAutoCapture: () -> Unit,
    onOpenAiEnhancer: ((Uri) -> Unit)?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(state.dotCompletedTick) {
        if (state.dotCompletedTick > 0L) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    LaunchedEffect(state.guideUpdate.triggerAutoCaptureDotIndex) {
        val dotIdx = state.guideUpdate.triggerAutoCaptureDotIndex ?: return@LaunchedEffect
        coordinator.markAutoCaptureDispatched(dotIdx)
        onTriggerAutoCapture()
    }

    PhotoScanCaptureOverlay(
        state = state,
        onCancel = { coordinator.resetSession() },
        modifier = modifier
    )

    state.reviewSession?.let { review ->
        val activeTarget = saveTargets.firstOrNull { it.id == selectedSaveTargetId } ?: saveTargets.firstOrNull()
        PhotoScanReviewSheet(
            review = review,
            stickyArchivalDate = state.stickyArchivalDate,
            saveTargets = saveTargets,
            selectedSaveTargetId = selectedSaveTargetId,
            isSaving = state.isSaving,
            onSelectSaveTarget = onSelectSaveTarget,
            onToggleCropToPhoto = coordinator::setCropToInnerPhoto,
            onToggleAdjustCorners = coordinator::setAdjustingCorners,
            onCornerChanged = coordinator::updateReviewCorner,
            onCommitCorners = coordinator::commitCornerAdjustment,
            onRotate90 = coordinator::rotateReview90Clockwise,
            onToggleRestoreVintageColors = coordinator::toggleRestoreVintageColors,
            onStickyDateChange = coordinator::setStickyArchivalDate,
            onSaveAndScanNext = {
                if (activeTarget != null) {
                    coordinator.saveReviewedPrint(activeTarget, scanAnother = true)
                }
            },
            onSaveAndDone = {
                if (activeTarget != null) {
                    coordinator.saveReviewedPrint(activeTarget, scanAnother = false, onSavedDone = onBack)
                }
            },
            onRetake = { coordinator.resetSession() },
            onDismiss = { coordinator.resetSession() },
            onHandoffToAiEnhancer = onOpenAiEnhancer?.let { openAi ->
                { preset ->
                    scope.launch {
                        val uri = coordinator.stageForAiHandoff(preset)
                        if (uri != null) {
                            coordinator.resetSession()
                            openAi(uri)
                        }
                    }
                }
            }
        )
    }
}
