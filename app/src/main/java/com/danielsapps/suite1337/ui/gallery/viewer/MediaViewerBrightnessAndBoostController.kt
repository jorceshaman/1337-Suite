package com.danielsapps.suite1337.ui.gallery.viewer

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danielsapps.suite1337.LocalHardwareShutterController
import com.danielsapps.suite1337.PipHostController
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterMath
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterRuntimeState
import com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode
import com.danielsapps.suite1337.ui.viewer.MediaViewerOverlayUiState
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Pure-JVM per-window brightness policy (`activity.window.attributes.screenBrightness`)
 * requiring zero `WRITE_SETTINGS` permission and restoring `BRIGHTNESS_OVERRIDE_NONE` (`-1f`)
 * deterministically on `ON_STOP` / exit.
 */
object OpenedMediaBrightnessPolicy {
    const val BRIGHTNESS_AUTO = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    const val MIN_MANUAL_BRIGHTNESS = 0.05f
    const val MAX_MANUAL_BRIGHTNESS = 1.0f
    const val AUTO_SNAP_THRESHOLD = 0.03f

    fun resolveInitialWindowBrightness(
        mode: OpenedMediaBrightnessMode,
        customPercent: Int,
        rememberedPercent: Int
    ): Float = when (mode) {
        OpenedMediaBrightnessMode.SYSTEM_DEFAULT -> BRIGHTNESS_AUTO
        OpenedMediaBrightnessMode.ALWAYS_100_PERCENT -> MAX_MANUAL_BRIGHTNESS
        OpenedMediaBrightnessMode.CUSTOM_FIXED_LEVEL ->
            (customPercent.coerceIn(5, 100) / 100f).coerceIn(MIN_MANUAL_BRIGHTNESS, MAX_MANUAL_BRIGHTNESS)
        OpenedMediaBrightnessMode.REMEMBER_LAST_VIEWER_LEVEL ->
            if (rememberedPercent in 5..100) {
                (rememberedPercent / 100f).coerceIn(MIN_MANUAL_BRIGHTNESS, MAX_MANUAL_BRIGHTNESS)
            } else BRIGHTNESS_AUTO
    }

    fun isAutoBrightness(windowBrightness: Float): Boolean = windowBrightness < 0f

    /**
     * Left-edge drag mapping (`0%–100%` + bottom `Auto` snap when dragged below `AUTO_SNAP_THRESHOLD`).
     */
    fun applyLeftEdgeBrightnessDrag(currentBrightness: Float, deltaFraction: Float): Float {
        val base = if (currentBrightness < 0f) {
            if (deltaFraction > 0f) MIN_MANUAL_BRIGHTNESS else 0f
        } else currentBrightness
        val candidate = base + deltaFraction
        return when {
            candidate < AUTO_SNAP_THRESHOLD -> BRIGHTNESS_AUTO
            else -> candidate.coerceIn(MIN_MANUAL_BRIGHTNESS, MAX_MANUAL_BRIGHTNESS)
        }
    }

    fun toRememberedPercent(windowBrightness: Float): Int =
        if (windowBrightness < 0f) -1
        else (windowBrightness * 100f).roundToInt().coerceIn(5, 100)
}

data class ViewerVolumeBoostStep(
    val totalPercent: Float,
    val targetStreamVolume: Int,
    val boostPercent: Int,
    val boostMillibels: Int,
    val vlcVolume: Int
)

data class ViewerVolumeKeyResult(
    val handled: Boolean,
    val nextStep: ViewerVolumeBoostStep?
)

/**
 * Pure-JVM math for VLC-style `0%..200%` right-edge volume + over-amplification gestures:
 * - `0%..100%`: maps directly to `AudioManager.STREAM_MUSIC` (`0..maxStreamVol`), boost = `0`.
 * - `101%..200%`: holds `STREAM_MUSIC` at `maxStreamVol` and applies `0..1500 mB` in-viewer boost
 *   (or `vlcVolume = 101..200` on `LibVLC`).
 * - Downward drags ramp boost down (`200% -> 100%`) **first** before lowering hardware volume.
 */
object ViewerVolumeBoostMath {
    const val MIN_TOTAL_PERCENT = 0f
    const val HARDWARE_MAX_PERCENT = 100f
    const val OVER_AMP_MAX_PERCENT = 200f
    const val HARDWARE_KEY_BOOST_STEP = 10f

    fun fromHardwareAndBoost(
        streamVol: Int,
        maxStreamVol: Int,
        boostPercent: Int
    ): Float {
        val safeMax = maxStreamVol.coerceAtLeast(1)
        val clampedBoost = boostPercent.coerceIn(0, 100)
        return if (clampedBoost > 0 && streamVol >= safeMax) {
            HARDWARE_MAX_PERCENT + clampedBoost.toFloat()
        } else {
            ((streamVol.coerceIn(0, safeMax).toFloat() / safeMax.toFloat()) * HARDWARE_MAX_PERCENT)
                .coerceIn(MIN_TOTAL_PERCENT, HARDWARE_MAX_PERCENT)
        }
    }

    fun resolveStep(totalPercent: Float, maxStreamVol: Int): ViewerVolumeBoostStep {
        val safeMax = maxStreamVol.coerceAtLeast(1)
        val clampedTotal = totalPercent.coerceIn(MIN_TOTAL_PERCENT, OVER_AMP_MAX_PERCENT)
        val roundedTotal = clampedTotal.roundToInt()
        return if (clampedTotal <= HARDWARE_MAX_PERCENT) {
            val streamVol = ((clampedTotal / HARDWARE_MAX_PERCENT) * safeMax).roundToInt().coerceIn(0, safeMax)
            ViewerVolumeBoostStep(
                totalPercent = clampedTotal,
                targetStreamVolume = streamVol,
                boostPercent = 0,
                boostMillibels = 0,
                vlcVolume = roundedTotal.coerceIn(0, 100)
            )
        } else {
            val boostPct = (clampedTotal - HARDWARE_MAX_PERCENT).roundToInt().coerceIn(1, 100)
            val gainMb = ((boostPct / 100.0) * VolumeBoosterMath.MAX_GAIN_MILLIBELS)
                .roundToInt()
                .coerceIn(0, VolumeBoosterMath.MAX_GAIN_MILLIBELS)
            ViewerVolumeBoostStep(
                totalPercent = clampedTotal,
                targetStreamVolume = safeMax,
                boostPercent = boostPct,
                boostMillibels = gainMb,
                vlcVolume = (100 + boostPct).coerceIn(101, 200)
            )
        }
    }

    fun applyDelta(
        currentTotalPercent: Float,
        deltaPercent: Float,
        maxStreamVol: Int
    ): ViewerVolumeBoostStep {
        val nextTotal = (currentTotalPercent + deltaPercent).coerceIn(MIN_TOTAL_PERCENT, OVER_AMP_MAX_PERCENT)
        return resolveStep(nextTotal, maxStreamVol)
    }

    fun stepHardwareVolumeKey(
        isVolumeUp: Boolean,
        currentStreamVol: Int,
        maxStreamVol: Int,
        currentBoostPercent: Int,
        allowBoostOver100: Boolean
    ): ViewerVolumeKeyResult {
        if (!allowBoostOver100) return ViewerVolumeKeyResult(handled = false, nextStep = null)
        val safeMax = maxStreamVol.coerceAtLeast(1)
        val currentTotal = fromHardwareAndBoost(currentStreamVol, safeMax, currentBoostPercent)
        return if (isVolumeUp) {
            if (currentStreamVol >= safeMax || currentBoostPercent > 0) {
                val next = (currentTotal + HARDWARE_KEY_BOOST_STEP).coerceAtMost(OVER_AMP_MAX_PERCENT)
                ViewerVolumeKeyResult(handled = true, nextStep = resolveStep(next, safeMax))
            } else {
                ViewerVolumeKeyResult(handled = false, nextStep = null)
            }
        } else {
            if (currentBoostPercent > 0) {
                val next = (currentTotal - HARDWARE_KEY_BOOST_STEP).coerceAtLeast(HARDWARE_MAX_PERCENT)
                ViewerVolumeKeyResult(handled = true, nextStep = resolveStep(next, safeMax))
            } else {
                ViewerVolumeKeyResult(handled = false, nextStep = null)
            }
        }
    }

    fun onHeadphonesConnected(
        currentTotalPercent: Float,
        maxStreamVol: Int
    ): ViewerVolumeBoostStep {
        val capped = currentTotalPercent.coerceIn(MIN_TOTAL_PERCENT, HARDWARE_MAX_PERCENT)
        return resolveStep(capped, maxStreamVol)
    }
}

/**
 * Applies the global [OpenedMediaBrightnessMode] (or active dragged override) to the host
 * Activity window for every opened photo, RAW, and video in `MediaViewerScreen`, restoring
 * `BRIGHTNESS_OVERRIDE_NONE` (`-1f`) deterministically on `ON_STOP` and `onDispose`.
 */
@Composable
fun MediaViewerOpenedBrightnessEffect(
    activity: Activity?,
    mode: OpenedMediaBrightnessMode,
    customPercent: Int,
    rememberedPercent: Int,
    activeDragBrightness: Float?
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val resolvedTarget = activeDragBrightness
        ?: OpenedMediaBrightnessPolicy.resolveInitialWindowBrightness(mode, customPercent, rememberedPercent)

    fun applyBrightness(target: Float) {
        activity?.window?.let { win ->
            val lp = win.attributes
            if (lp.screenBrightness != target) {
                lp.screenBrightness = target
                win.attributes = lp
            }
        }
    }

    LaunchedEffect(activity, resolvedTarget) {
        applyBrightness(resolvedTarget)
    }

    DisposableEffect(lifecycleOwner, activity, resolvedTarget) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> applyBrightness(resolvedTarget)
                Lifecycle.Event.ON_STOP -> applyBrightness(OpenedMediaBrightnessPolicy.BRIGHTNESS_AUTO)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            applyBrightness(OpenedMediaBrightnessPolicy.BRIGHTNESS_AUTO)
        }
    }
}

/**
 * Intercepts hardware Volume-Up / Volume-Down keys strictly when viewing an unlocked video with
 * `allowVolumeKeyBoostOver100 == true`, stepping in-viewer boost in `+10%` / `-10%` increments.
 */
@Composable
fun ViewerVolumeKeyBoostEffect(
    enabled: Boolean,
    currentBoostPercent: Int,
    onApplyStep: (ViewerVolumeBoostStep) -> Unit
) {
    val context = LocalContext.current
    val controller = LocalHardwareShutterController.current
    DisposableEffect(controller, enabled, currentBoostPercent, onApplyStep) {
        if (!enabled || controller == null) {
            return@DisposableEffect onDispose {}
        }
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val listener: (Int) -> Boolean = { keyCode ->
            val isUp = keyCode == KeyEvent.KEYCODE_VOLUME_UP
            val isDown = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
            if ((!isUp && !isDown) || audioManager == null) {
                false
            } else {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                val result = ViewerVolumeBoostMath.stepHardwareVolumeKey(
                    isVolumeUp = isUp,
                    currentStreamVol = curVol,
                    maxStreamVol = maxVol,
                    currentBoostPercent = currentBoostPercent,
                    allowBoostOver100 = true
                )
                if (result.handled && result.nextStep != null) {
                    runCatching {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, result.nextStep.targetStreamVolume, 0)
                    }
                    onApplyStep(result.nextStep)
                    true
                } else {
                    false
                }
            }
        }
        controller.onVolumeKey = listener
        onDispose {
            if (controller.onVolumeKey === listener) {
                controller.onVolumeKey = null
            }
        }
    }
}

/**
 * Bundled lifecycle-safe effects for `MediaViewerScreen` (brightness override, live leveler sync,
 * hardware Volume-Up boost key, headphone connect safety reset, orientation lock, and sleep timer).
 */
@Composable
fun MediaViewerRuntimeEffects(
    activity: Activity?,
    isVideo: Boolean,
    isControlsLocked: Boolean,
    showVolumeBooster: Boolean,
    brightnessMode: OpenedMediaBrightnessMode,
    customBrightnessPercent: Int,
    rememberedBrightnessPercent: Int,
    activeDragBrightness: Float?,
    allowVolumeKeyBoostOver100: Boolean,
    isLibVlcEngine: Boolean,
    vlcVolumePercent: Int,
    isPlaying: Boolean,
    isEnded: Boolean,
    boosterState: com.danielsapps.suite1337.core.media.booster.VolumeBoosterRuntimeState,
    effectiveLevelerMode: com.danielsapps.suite1337.core.media.booster.LiveLevelerMode,
    orientationLockMode: VideoOrientationLockMode,
    sleepTimerRemainingSec: Int?,
    sleepAtEndOfVideo: Boolean,
    headsetResetMsg: String,
    onSyncLeveler: (com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig, Boolean) -> Unit,
    onApplyVlcOverAmp: (Int) -> Unit,
    onApplyInViewerBoost: (Int) -> Unit,
    onHeadsetResetToast: (String) -> Unit,
    onSleepRemainingChanged: (Int?) -> Unit,
    onSleepAtEndTriggered: () -> Unit,
    onPauseVideo: () -> Unit,
    onSleepMessage: () -> Unit
) {
    MediaViewerOpenedBrightnessEffect(
        activity = activity,
        mode = brightnessMode,
        customPercent = customBrightnessPercent,
        rememberedPercent = rememberedBrightnessPercent,
        activeDragBrightness = activeDragBrightness
    )

    LaunchedEffect(
        showVolumeBooster,
        effectiveLevelerMode,
        boosterState.config.levelerStrengthPercent,
        boosterState.config.voiceClarityLift,
        boosterState.hardwareDpFailedForInApp
    ) {
        onSyncLeveler(
            com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig(
                mode = effectiveLevelerMode,
                strengthPercent = boosterState.config.levelerStrengthPercent,
                voiceClarityLift = boosterState.config.voiceClarityLift
            ),
            effectiveLevelerMode != com.danielsapps.suite1337.core.media.booster.LiveLevelerMode.OFF &&
                !boosterState.hardwareDpFailedForInApp
        )
    }

    ViewerVolumeKeyBoostEffect(
        enabled = isVideo && !isControlsLocked && allowVolumeKeyBoostOver100,
        currentBoostPercent = if (isLibVlcEngine) (vlcVolumePercent - 100).coerceAtLeast(0)
        else boosterState.inViewerBoostPercent,
        onApplyStep = { step ->
            if (isLibVlcEngine) onApplyVlcOverAmp(step.vlcVolume)
            else onApplyInViewerBoost(step.boostPercent)
        }
    )

    var prevRoute by remember { mutableStateOf(boosterState.activeOutputRoute) }
    var prevViewerBoost by remember { mutableIntStateOf(boosterState.inViewerBoostPercent) }
    LaunchedEffect(boosterState.activeOutputRoute, boosterState.inViewerBoostPercent, vlcVolumePercent) {
        val route = boosterState.activeOutputRoute
        val movedToHeadphones = !VolumeBoosterMath.isHeadphoneLikeRoute(prevRoute) &&
            VolumeBoosterMath.isHeadphoneLikeRoute(route)
        if (movedToHeadphones) {
            var didReset = false
            if (vlcVolumePercent > 100) {
                onApplyVlcOverAmp(100)
                didReset = true
            }
            if (boosterState.inViewerBoostPercent > 0) {
                onApplyInViewerBoost(0)
                didReset = true
            } else if (prevViewerBoost > 0) {
                didReset = true
            }
            if (didReset) onHeadsetResetToast(headsetResetMsg)
        } else if (VolumeBoosterMath.isHeadphoneLikeRoute(route)) {
            if (vlcVolumePercent > 100) {
                onApplyVlcOverAmp(100)
                onHeadsetResetToast(headsetResetMsg)
            }
            if (boosterState.inViewerBoostPercent > 0) {
                onApplyInViewerBoost(0)
                onHeadsetResetToast(headsetResetMsg)
            }
        }
        prevRoute = route
        prevViewerBoost = boosterState.inViewerBoostPercent
    }

    DisposableEffect(activity, orientationLockMode) {
        val targetOrient = when (orientationLockMode) {
            VideoOrientationLockMode.AUTO -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            VideoOrientationLockMode.LANDSCAPE -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            VideoOrientationLockMode.PORTRAIT -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        activity?.requestedOrientation = targetOrient
        onDispose {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(sleepTimerRemainingSec, isPlaying) {
        val rem = sleepTimerRemainingSec ?: return@LaunchedEffect
        if (rem <= 0) {
            onPauseVideo()
            onSleepRemainingChanged(null)
            onSleepMessage()
        } else if (isPlaying) {
            kotlinx.coroutines.delay(1_000L)
            onSleepRemainingChanged(rem - 1)
        }
    }

    LaunchedEffect(sleepAtEndOfVideo, isEnded) {
        if (sleepAtEndOfVideo && isEnded) {
            onPauseVideo()
            onSleepAtEndTriggered()
            onSleepMessage()
        }
    }
}

fun resolveEffectiveViewerLevelerMode(
    isVideo: Boolean,
    showVolumeBooster: Boolean,
    boosterState: VolumeBoosterRuntimeState
): LiveLevelerMode = when {
    !showVolumeBooster -> LiveLevelerMode.OFF
    boosterState.levelerMode != LiveLevelerMode.OFF -> boosterState.levelerMode
    isVideo && boosterState.config.autoEnableLevelerForInAppVideos ->
        boosterState.config.lastActiveLevelerMode.takeIf { it != LiveLevelerMode.OFF }
            ?: LiveLevelerMode.MOVIE_NIGHT
    else -> LiveLevelerMode.OFF
}

@Composable
internal fun MediaViewerSlideshowAndPipEffects(
    activity: Activity?,
    lifecycleOwner: LifecycleOwner,
    pipHost: PipHostController?,
    pagerState: PagerState,
    itemCount: Int,
    currentItem: GalleryMediaItem?,
    isInPip: Boolean,
    isPlaying: Boolean,
    videoWidth: Int,
    videoHeight: Int,
    videoBoundsRect: android.graphics.Rect?,
    ui: MediaViewerOverlayUiState,
    onTogglePlayPause: () -> Unit,
    onSeekDeltaMs: (Long) -> Unit,
    onPauseVideo: () -> Unit
) {
    // Keep screen awake during active slideshow and always clear on stop/dispose
    DisposableEffect(activity, ui.slideshowActive) {
        if (ui.slideshowActive) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Slideshow auto-advance loop
    LaunchedEffect(
        ui.slideshowActive,
        ui.slideshowIntervalSec,
        ui.slideshowLoop,
        ui.slideshowShuffle,
        pagerState.currentPage,
        itemCount
    ) {
        if (!ui.slideshowActive || itemCount <= 1) return@LaunchedEffect
        kotlinx.coroutines.delay(ui.slideshowIntervalSec * 1000L)
        if (!ui.slideshowActive) return@LaunchedEffect
        val nextPage = if (ui.slideshowShuffle) {
            var candidate = Random.nextInt(itemCount)
            if (candidate == pagerState.currentPage) candidate = (candidate + 1) % itemCount
            candidate
        } else {
            val linear = pagerState.currentPage + 1
            if (linear < itemCount) linear
            else if (ui.slideshowLoop) 0
            else {
                ui.slideshowActive = false
                return@LaunchedEffect
            }
        }
        pagerState.animateScrollToPage(nextPage)
    }

    DisposableEffect(pipHost, currentItem?.isVideo) {
        if (currentItem?.isVideo == true && pipHost != null) {
            pipHost.attachTransportCallbacks(
                togglePlayPause = onTogglePlayPause,
                seekDeltaMs = onSeekDeltaMs
            )
        }
        onDispose {
            pipHost?.attachTransportCallbacks(null, null)
        }
    }

    LaunchedEffect(currentItem?.id, currentItem?.isVideo, isPlaying, videoWidth, videoHeight, videoBoundsRect) {
        val effW = videoWidth.takeIf { it > 0 } ?: (currentItem?.width?.takeIf { it > 0 } ?: 16)
        val effH = videoHeight.takeIf { it > 0 } ?: (currentItem?.height?.takeIf { it > 0 } ?: 9)
        pipHost?.updatePlaybackState(
            isPlaying = (currentItem?.isVideo == true) && isPlaying,
            width = effW,
            height = effH,
            isVideoScreenVisible = currentItem?.isVideo == true,
            rectHint = videoBoundsRect
        )
    }

    DisposableEffect(lifecycleOwner, isInPip) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !isInPip) {
                onPauseVideo()
                ui.slideshowActive = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            pipHost?.updatePlaybackState(isPlaying = false, isVideoScreenVisible = false, rectHint = null)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
}
