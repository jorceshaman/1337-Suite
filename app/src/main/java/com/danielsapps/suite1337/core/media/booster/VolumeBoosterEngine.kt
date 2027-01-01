package com.danielsapps.suite1337.core.media.booster

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.dsp.AudioOutputProfileType
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

data class VolumeBoosterConfig(
    val boostPercent: Int = 0,
    val maxAllowedBoostPercent: Int = VolumeBoosterMath.DEFAULT_MAX_BOOST_PERCENT,
    val curve: VolumeBoostCurve = VolumeBoostCurve.LINEAR_DB,
    val boostExternalApps: Boolean = false,
    val antiClipLimiterEnabled: Boolean = true,
    val autoResetOnHeadsetConnect: Boolean = true,
    val perOutputBoostMemoryEnabled: Boolean = false,
    val savedBoostByOutputRoute: Map<String, Int> = emptyMap(),
    val safetyWarningAccepted: Boolean = false,
    val highCapWarningAccepted: Boolean = false,
    val lastNonZeroBoostPercent: Int = VolumeBoosterMath.DEFAULT_QUICK_BOOST_PERCENT,
    val levelerMode: LiveLevelerMode = LiveLevelerMode.OFF,
    val lastActiveLevelerMode: LiveLevelerMode = LiveLevelerMode.MOVIE_NIGHT,
    val levelerStrengthPercent: Int = LiveAudioLevelerProfiles.DEFAULT_STRENGTH_PERCENT,
    val voiceClarityLift: Boolean = true,
    val autoEnableLevelerForInAppVideos: Boolean = false,
    val levelerExcludedPackages: Set<String> = emptySet()
)

data class VolumeBoosterRuntimeState(
    val config: VolumeBoosterConfig = VolumeBoosterConfig(),
    val effectiveGainMillibels: Int = 0,
    val inViewerBoostPercent: Int = 0,
    val activeInAppSessionIds: Set<Int> = emptySet(),
    val activeExternalSessions: Map<Int, String> = emptyMap(),
    val excludedActiveExternalSessions: Map<Int, String> = emptyMap(),
    val globalMixAttached: Boolean = false,
    val globalMixBlockedByHal: Boolean = false,
    val antiClipLimiterActive: Boolean = false,
    val hardwareDpFailedForInApp: Boolean = false,
    val activeOutputRoute: AudioOutputProfileType = AudioOutputProfileType.SPEAKER,
    val isServiceRunning: Boolean = false,
    val lastSafetyResetReason: UiText? = null
) {
    val boostPercent: Int get() = config.boostPercent
    val levelerMode: LiveLevelerMode get() = config.levelerMode
    val isLevelerActive: Boolean get() = config.levelerMode != LiveLevelerMode.OFF
    val isActive: Boolean
        get() = config.boostPercent > 0 || config.levelerMode != LiveLevelerMode.OFF || inViewerBoostPercent > 0
    val effectiveGainDb: Float get() = effectiveGainMillibels / 100f

    val scopeStatus: VolumeBoosterScopeStatus
        get() = when {
            config.boostPercent <= 0 && config.levelerMode == LiveLevelerMode.OFF -> VolumeBoosterScopeStatus.OFF
            !config.boostExternalApps -> VolumeBoosterScopeStatus.IN_APP_ONLY
            activeExternalSessions.isNotEmpty() -> VolumeBoosterScopeStatus.IN_APP_AND_EXTERNAL_SESSIONS
            globalMixAttached -> VolumeBoosterScopeStatus.GLOBAL_MIX_ACTIVE
            globalMixBlockedByHal -> VolumeBoosterScopeStatus.GLOBAL_MIX_FALLBACK_IN_APP_ONLY
            else -> VolumeBoosterScopeStatus.IN_APP_ONLY
        }
}

object VolumeBoosterMath {
    const val MAX_GAIN_MILLIBELS: Int = 1500
    const val DEFAULT_MAX_BOOST_PERCENT: Int = 60
    const val DEFAULT_QUICK_BOOST_PERCENT: Int = 25
    const val MIN_CONFIGURABLE_CAP_PERCENT: Int = 10
    const val MAX_CONFIGURABLE_CAP_PERCENT: Int = 100
    const val HIGH_CAP_WARNING_THRESHOLD: Int = 60
    val CAP_OPTIONS: List<Int> = listOf(10, 20, 30, 40, 50, 60, 70, 80, 90, 100)

    fun clampMaxCapPercent(rawCap: Int): Int =
        rawCap.coerceIn(MIN_CONFIGURABLE_CAP_PERCENT, MAX_CONFIGURABLE_CAP_PERCENT)

    fun clampBoostPercent(rawPercent: Int, maxCap: Int): Int =
        rawPercent.coerceIn(0, clampMaxCapPercent(maxCap))

    fun computeGainMillibels(boostPercent: Int, maxCap: Int, curve: VolumeBoostCurve): Int {
        val clamped = clampBoostPercent(boostPercent, maxCap)
        if (clamped <= 0) return 0
        val normalized = clamped / 100.0
        val shaped = when (curve) {
            VolumeBoostCurve.LINEAR_DB -> normalized
            VolumeBoostCurve.NON_UNIFORM -> normalized.pow(1.5)
        }
        return (shaped * MAX_GAIN_MILLIBELS).roundToInt().coerceIn(0, MAX_GAIN_MILLIBELS)
    }

    fun formatGainDb(millibels: Int): String =
        String.format(Locale.US, "+%.1f dB", millibels.coerceAtLeast(0) / 100.0)

    fun requiresFirstBoostWarning(config: VolumeBoosterConfig, requestedPercent: Int): Boolean =
        requestedPercent > 0 && !config.safetyWarningAccepted

    fun requiresHighCapWarning(config: VolumeBoosterConfig, requestedCap: Int): Boolean =
        clampMaxCapPercent(requestedCap) > HIGH_CAP_WARNING_THRESHOLD && !config.highCapWarningAccepted

    /** Service runs strictly when external coverage is enabled AND either boost or live leveler is active. */
    fun shouldRunBackgroundService(config: VolumeBoosterConfig, featureVisible: Boolean = true): Boolean =
        featureVisible && config.boostExternalApps && (config.boostPercent > 0 || config.levelerMode != LiveLevelerMode.OFF)

    fun isHeadphoneLikeRoute(route: AudioOutputProfileType): Boolean =
        route == AudioOutputProfileType.WIRED_HEADSET ||
            route == AudioOutputProfileType.BLUETOOTH ||
            route == AudioOutputProfileType.USB_DAC_CAR

    fun normalizePackageSet(packages: Set<String>): Set<String> =
        packages.mapNotNull { it.trim().lowercase(Locale.US).takeIf { p -> p.isNotEmpty() } }.toSet()

    fun serializePerOutputMap(map: Map<String, Int>): String {
        if (map.isEmpty()) return "{}"
        val pairs = map.entries
            .filter { it.key.isNotBlank() }
            .map { (k, v) -> k to v.coerceIn(0, MAX_CONFIGURABLE_CAP_PERCENT) }
            .toTypedArray()
        return ImmichJson.stringify(ImmichJson.obj(*pairs))
    }

    fun deserializePerOutputMap(rawJson: String?): Map<String, Int> {
        val obj = rawJson?.takeIf { it.isNotBlank() }?.let(ImmichJson::parseObjectOrNull) ?: return emptyMap()
        return buildMap {
            obj.fields.keys.forEach { key ->
                val value = obj.int(key) ?: return@forEach
                put(key, value.coerceIn(0, MAX_CONFIGURABLE_CAP_PERCENT))
            }
        }
    }
}

private data class InAppSessionMeta(
    val sessionId: Int,
    val isVideo: Boolean,
    val delegatedToPlaybackEffects: Boolean
)

/**
 * Unified 3-tier **Live Multi-Band Media Leveler & Volume Booster** engine:
 * 1. Tier 1 — Direct attachment to active 1337 Suite sessions (supports `delegatedToPlaybackEffects`
 *    so `PlaybackAudioEffectsController` merges leveler + boost into its single `DynamicsProcessing`
 *    graph, plus transient `inViewerBoostPercent` for right-edge `101%..200%` video gestures).
 * 2. Tier 2 — External app sessions discovered via `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION`,
 *    skipping any package in `levelerExcludedPackages`.
 * 3. Tier 3 — Global Mix `session 0` fallback when external mode is active and no explicit session
 *    (eligible OR excluded) is currently open, catching OEM HAL rejections cleanly.
 *
 * Enforces strict zero-idle teardown: the instant `boostPercent == 0 && levelerMode == OFF`
 * (and no transient in-viewer boost/auto-video-leveler session needs processing), every native
 * effect handle is released and [onSyncService] is called with `false`.
 */
class VolumeBoosterEngine(
    private val effectFactory: BoostEffectFactory = AndroidBoostEffectFactory(),
    private val ownPackageName: String = "com.danielsapps.suite1337",
    private val onPersistConfig: ((VolumeBoosterConfig) -> Unit)? = null,
    private val onSyncService: ((Boolean) -> Unit)? = null,
    private val onTileRefresh: (() -> Unit)? = null,
    private val onUnifiedStateChanged: ((VolumeBoosterRuntimeState) -> Unit)? = null
) {
    private val lock = Any()
    private var config = VolumeBoosterConfig()
    private var featureVisible = true
    private var isServiceRunning = false
    private var activeOutputRoute = AudioOutputProfileType.SPEAKER
    private var lastSafetyResetReason: UiText? = null
    private var globalMixBlockedByHal = false
    private var hardwareDpFailedForInApp = false

    private val inAppSessions = LinkedHashMap<String, InAppSessionMeta>()
    private val inViewerBoostByTag = LinkedHashMap<String, Int>()
    private val inAppHandles = LinkedHashMap<Int, BoostSessionEffectHandle>()
    private val externalSessionPackages = LinkedHashMap<Int, String>()
    private val externalHandles = LinkedHashMap<Int, BoostSessionEffectHandle>()
    private var globalMixHandle: BoostSessionEffectHandle? = null

    private val _state = MutableStateFlow(VolumeBoosterRuntimeState())
    val state: StateFlow<VolumeBoosterRuntimeState> = _state.asStateFlow()

    fun hydrateConfig(
        hydrated: VolumeBoosterConfig,
        isFeatureVisible: Boolean = true,
        resetNonZeroOnColdStart: Boolean = false
    ) {
        synchronized(lock) {
            featureVisible = isFeatureVisible
            val safeCap = VolumeBoosterMath.clampMaxCapPercent(hydrated.maxAllowedBoostPercent)
            val safeBoost = if (resetNonZeroOnColdStart) 0
            else VolumeBoosterMath.clampBoostPercent(hydrated.boostPercent, safeCap)
            val lastActive = hydrated.lastActiveLevelerMode.takeIf { it != LiveLevelerMode.OFF }
                ?: LiveLevelerMode.MOVIE_NIGHT
            config = hydrated.copy(
                boostPercent = safeBoost,
                maxAllowedBoostPercent = safeCap,
                lastNonZeroBoostPercent = hydrated.lastNonZeroBoostPercent.coerceIn(1, safeCap),
                lastActiveLevelerMode = lastActive,
                levelerStrengthPercent = LiveAudioLevelerProfiles.clampStrengthPercent(hydrated.levelerStrengthPercent),
                levelerExcludedPackages = VolumeBoosterMath.normalizePackageSet(hydrated.levelerExcludedPackages)
            )
            globalMixBlockedByHal = false
            reconcileEffectsLocked(syncService = true, notifyTile = true)
        }
    }

    fun setFeatureVisible(visible: Boolean) {
        synchronized(lock) {
            featureVisible = visible
            if (!visible && (config.boostPercent > 0 || config.levelerMode != LiveLevelerMode.OFF || inViewerBoostByTag.isNotEmpty())) {
                config = config.copy(boostPercent = 0, levelerMode = LiveLevelerMode.OFF)
                inViewerBoostByTag.clear()
                persistLocked()
            }
            reconcileEffectsLocked(syncService = true, notifyTile = true)
        }
    }

    fun acceptSafetyWarning() {
        synchronized(lock) {
            if (config.safetyWarningAccepted) return
            config = config.copy(safetyWarningAccepted = true)
            persistLocked()
            publishStateLocked()
        }
    }

    fun acceptHighCapWarning() {
        synchronized(lock) {
            if (config.highCapWarningAccepted) return
            config = config.copy(highCapWarningAccepted = true)
            persistLocked()
            publishStateLocked()
        }
    }

    fun setBoostPercent(rawPercent: Int, forceAcceptSafety: Boolean = false): Boolean {
        synchronized(lock) {
            if (rawPercent > 0 && !config.safetyWarningAccepted && !forceAcceptSafety) return false
            val nextSafetyAccepted = config.safetyWarningAccepted || (rawPercent > 0 && forceAcceptSafety)
            val safeCap = VolumeBoosterMath.clampMaxCapPercent(config.maxAllowedBoostPercent)
            val clamped = VolumeBoosterMath.clampBoostPercent(rawPercent, safeCap)
            val nextLastNonZero = if (clamped > 0) clamped else config.lastNonZeroBoostPercent
            val updatedMap = if (config.perOutputBoostMemoryEnabled) {
                config.savedBoostByOutputRoute + (activeOutputRoute.name to clamped)
            } else config.savedBoostByOutputRoute
            config = config.copy(
                boostPercent = clamped,
                safetyWarningAccepted = nextSafetyAccepted,
                lastNonZeroBoostPercent = nextLastNonZero,
                savedBoostByOutputRoute = updatedMap
            )
            if (clamped > 0) lastSafetyResetReason = null
            globalMixBlockedByHal = false
            persistLocked()
            reconcileEffectsLocked(syncService = true, notifyTile = true)
            return true
        }
    }

    fun stepBoostPercent(deltaPercent: Int): Boolean =
        setBoostPercent(_state.value.boostPercent + deltaPercent)

    fun toggleQuickBoost(): Boolean {
        synchronized(lock) {
            if (config.boostPercent > 0) return setBoostPercent(0)
            if (!config.safetyWarningAccepted) return false
            val restore = config.lastNonZeroBoostPercent
                .coerceIn(1, VolumeBoosterMath.clampMaxCapPercent(config.maxAllowedBoostPercent))
            return setBoostPercent(restore)
        }
    }

    fun setLevelerMode(mode: LiveLevelerMode) {
        synchronized(lock) {
            val nextLastActive = if (mode != LiveLevelerMode.OFF) mode else config.lastActiveLevelerMode
            if (config.levelerMode == mode && config.lastActiveLevelerMode == nextLastActive) return
            config = config.copy(levelerMode = mode, lastActiveLevelerMode = nextLastActive)
            globalMixBlockedByHal = false
            persistLocked()
            reconcileEffectsLocked(syncService = true, notifyTile = true)
        }
    }

    fun cycleLevelerMode(): LiveLevelerMode {
        synchronized(lock) {
            val next = config.levelerMode.nextCycle()
            setLevelerMode(next)
            return next
        }
    }

    fun toggleQuickLeveler(): LiveLevelerMode {
        synchronized(lock) {
            val next = if (config.levelerMode != LiveLevelerMode.OFF) {
                LiveLevelerMode.OFF
            } else {
                config.lastActiveLevelerMode.takeIf { it != LiveLevelerMode.OFF } ?: LiveLevelerMode.MOVIE_NIGHT
            }
            setLevelerMode(next)
            return next
        }
    }

    fun setLevelerStrengthPercent(percent: Int) {
        synchronized(lock) {
            val clamped = LiveAudioLevelerProfiles.clampStrengthPercent(percent)
            if (config.levelerStrengthPercent == clamped) return
            config = config.copy(levelerStrengthPercent = clamped)
            persistLocked()
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun setVoiceClarityLift(enabled: Boolean) {
        synchronized(lock) {
            if (config.voiceClarityLift == enabled) return
            config = config.copy(voiceClarityLift = enabled)
            persistLocked()
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun setAutoEnableLevelerForInAppVideos(enabled: Boolean) {
        synchronized(lock) {
            if (config.autoEnableLevelerForInAppVideos == enabled) return
            config = config.copy(autoEnableLevelerForInAppVideos = enabled)
            persistLocked()
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun setLevelerExcludedPackages(packages: Set<String>) {
        synchronized(lock) {
            val normalized = VolumeBoosterMath.normalizePackageSet(packages)
            if (config.levelerExcludedPackages == normalized) return
            config = config.copy(levelerExcludedPackages = normalized)
            persistLocked()
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun toggleExcludedPackage(packageName: String) {
        val clean = packageName.trim().lowercase(Locale.US)
        if (clean.isEmpty()) return
        synchronized(lock) {
            val updated = if (clean in config.levelerExcludedPackages) {
                config.levelerExcludedPackages - clean
            } else {
                config.levelerExcludedPackages + clean
            }
            config = config.copy(levelerExcludedPackages = updated)
            persistLocked()
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun turnOffAll() {
        synchronized(lock) {
            config = config.copy(boostPercent = 0, levelerMode = LiveLevelerMode.OFF)
            inViewerBoostByTag.clear()
            globalMixBlockedByHal = false
            persistLocked()
            reconcileEffectsLocked(syncService = true, notifyTile = true)
        }
    }

    fun resolveEffectiveInAppLevelerMode(isVideoPlayback: Boolean): LiveLevelerMode {
        synchronized(lock) {
            if (!featureVisible) return LiveLevelerMode.OFF
            if (config.levelerMode != LiveLevelerMode.OFF) return config.levelerMode
            return if (isVideoPlayback && config.autoEnableLevelerForInAppVideos) {
                config.lastActiveLevelerMode.takeIf { it != LiveLevelerMode.OFF } ?: LiveLevelerMode.MOVIE_NIGHT
            } else LiveLevelerMode.OFF
        }
    }

    fun setMaxAllowedBoostPercent(rawCap: Int, forceAcceptHighCap: Boolean = false): Boolean {
        synchronized(lock) {
            val clampedCap = VolumeBoosterMath.clampMaxCapPercent(rawCap)
            if (clampedCap > VolumeBoosterMath.HIGH_CAP_WARNING_THRESHOLD &&
                !config.highCapWarningAccepted && !forceAcceptHighCap
            ) return false
            val nextHighCapAccepted = config.highCapWarningAccepted ||
                (clampedCap > VolumeBoosterMath.HIGH_CAP_WARNING_THRESHOLD && forceAcceptHighCap)
            val clampedBoost = VolumeBoosterMath.clampBoostPercent(config.boostPercent, clampedCap)
            config = config.copy(
                maxAllowedBoostPercent = clampedCap,
                boostPercent = clampedBoost,
                highCapWarningAccepted = nextHighCapAccepted,
                lastNonZeroBoostPercent = config.lastNonZeroBoostPercent.coerceIn(1, clampedCap)
            )
            persistLocked()
            reconcileEffectsLocked(syncService = true, notifyTile = true)
            return true
        }
    }

    fun setCurve(curve: VolumeBoostCurve) {
        synchronized(lock) {
            if (config.curve == curve) return
            config = config.copy(curve = curve)
            persistLocked()
            reconcileEffectsLocked(syncService = false, notifyTile = true)
        }
    }

    fun setBoostExternalApps(enabled: Boolean) {
        synchronized(lock) {
            if (config.boostExternalApps == enabled) return
            config = config.copy(boostExternalApps = enabled)
            globalMixBlockedByHal = false
            persistLocked()
            reconcileEffectsLocked(syncService = true, notifyTile = true)
        }
    }

    fun setAntiClipLimiterEnabled(enabled: Boolean) {
        synchronized(lock) {
            if (config.antiClipLimiterEnabled == enabled) return
            config = config.copy(antiClipLimiterEnabled = enabled)
            persistLocked()
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun setAutoResetOnHeadsetConnect(enabled: Boolean) {
        synchronized(lock) {
            if (config.autoResetOnHeadsetConnect == enabled) return
            config = config.copy(autoResetOnHeadsetConnect = enabled)
            persistLocked()
            publishStateLocked()
        }
    }

    fun setPerOutputBoostMemoryEnabled(enabled: Boolean) {
        synchronized(lock) {
            if (config.perOutputBoostMemoryEnabled == enabled) return
            val map = if (enabled) {
                config.savedBoostByOutputRoute + (activeOutputRoute.name to config.boostPercent)
            } else config.savedBoostByOutputRoute
            config = config.copy(perOutputBoostMemoryEnabled = enabled, savedBoostByOutputRoute = map)
            persistLocked()
            publishStateLocked()
        }
    }

    fun attachInAppSession(
        sourceTag: String,
        sessionId: Int,
        isPlaying: Boolean,
        isVideo: Boolean = false,
        delegatedToPlaybackEffects: Boolean = false
    ) {
        synchronized(lock) {
            if (!isPlaying || sessionId <= 0) {
                inAppSessions.remove(sourceTag)
            } else {
                inAppSessions[sourceTag] = InAppSessionMeta(sessionId, isVideo, delegatedToPlaybackEffects)
            }
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun detachInAppSession(sourceTag: String) {
        synchronized(lock) {
            val removed = inAppSessions.remove(sourceTag)
            val removedBoost = inViewerBoostByTag.remove(sourceTag)
            if (removed == null && removedBoost == null) return
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    /** Transient `0..100` (`101%..200%` video gesture) boost strictly on an in-app session (never starts external service). */
    fun setInViewerSessionBoostPercent(sourceTag: String, boostPercent: Int) {
        synchronized(lock) {
            val clamped = boostPercent.coerceIn(0, 100)
            if (clamped <= 0) {
                if (inViewerBoostByTag.remove(sourceTag) == null) return
            } else {
                if (inViewerBoostByTag[sourceTag] == clamped) return
                inViewerBoostByTag[sourceTag] = clamped
            }
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun onExternalAudioSessionOpened(sessionId: Int, packageName: String) {
        synchronized(lock) {
            if (sessionId <= 0) return
            if (packageName.isNotBlank() && packageName.equals(ownPackageName, ignoreCase = true)) return
            externalSessionPackages[sessionId] = packageName.ifBlank { "external" }
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun onExternalAudioSessionClosed(sessionId: Int) {
        synchronized(lock) {
            val removedPkg = externalSessionPackages.remove(sessionId)
            val removedHandle = externalHandles.remove(sessionId)
            removedHandle?.release()
            if (removedPkg == null && removedHandle == null) return
            reconcileEffectsLocked(syncService = false, notifyTile = false)
        }
    }

    fun onOutputRouteChanged(newRoute: AudioOutputProfileType) {
        synchronized(lock) {
            val previousRoute = activeOutputRoute
            if (previousRoute == newRoute) return
            activeOutputRoute = newRoute

            val movedToHeadphone = !VolumeBoosterMath.isHeadphoneLikeRoute(previousRoute) &&
                VolumeBoosterMath.isHeadphoneLikeRoute(newRoute)
            val previousBoost = config.boostPercent
            var clearedViewerBoost = false
            if (movedToHeadphone && inViewerBoostByTag.isNotEmpty()) {
                inViewerBoostByTag.clear()
                clearedViewerBoost = true
            }

            if (config.perOutputBoostMemoryEnabled) {
                val updatedMap = config.savedBoostByOutputRoute + (previousRoute.name to previousBoost)
                val targetBoost = VolumeBoosterMath.clampBoostPercent(
                    updatedMap[newRoute.name] ?: 0,
                    config.maxAllowedBoostPercent
                )
                config = config.copy(
                    boostPercent = targetBoost,
                    savedBoostByOutputRoute = updatedMap,
                    lastNonZeroBoostPercent = if (targetBoost > 0) targetBoost else config.lastNonZeroBoostPercent
                )
                if (movedToHeadphone && (targetBoost < previousBoost || clearedViewerBoost)) {
                    lastSafetyResetReason = UiText.StringResource(R.string.booster_safety_switched_headset_msg)
                }
                persistLocked()
                reconcileEffectsLocked(syncService = true, notifyTile = true)
            } else if (movedToHeadphone && config.autoResetOnHeadsetConnect && (previousBoost > 0 || clearedViewerBoost)) {
                config = config.copy(boostPercent = 0)
                lastSafetyResetReason = UiText.StringResource(R.string.booster_safety_reset_headset_msg)
                persistLocked()
                reconcileEffectsLocked(syncService = true, notifyTile = true)
            } else if (clearedViewerBoost) {
                lastSafetyResetReason = UiText.StringResource(R.string.booster_safety_reset_headset_msg)
                reconcileEffectsLocked(syncService = false, notifyTile = false)
            } else {
                publishStateLocked()
            }
        }
    }

    fun onAudioBecomingNoisy() {
        synchronized(lock) {
            val hadViewerBoost = inViewerBoostByTag.isNotEmpty()
            inViewerBoostByTag.clear()
            if (!config.autoResetOnHeadsetConnect || (config.boostPercent <= 0 && !hadViewerBoost)) {
                if (hadViewerBoost) reconcileEffectsLocked(syncService = false, notifyTile = false)
                return
            }
            if (config.perOutputBoostMemoryEnabled) {
                val updatedMap = config.savedBoostByOutputRoute + (activeOutputRoute.name to config.boostPercent)
                activeOutputRoute = AudioOutputProfileType.SPEAKER
                val speakerBoost = VolumeBoosterMath.clampBoostPercent(
                    updatedMap[AudioOutputProfileType.SPEAKER.name] ?: 0,
                    config.maxAllowedBoostPercent
                )
                config = config.copy(boostPercent = speakerBoost, savedBoostByOutputRoute = updatedMap)
            } else {
                activeOutputRoute = AudioOutputProfileType.SPEAKER
                config = config.copy(boostPercent = 0)
                lastSafetyResetReason = UiText.StringResource(R.string.booster_safety_reset_noisy_msg)
            }
            persistLocked()
            reconcileEffectsLocked(syncService = true, notifyTile = true)
        }
    }

    fun clearSafetyResetNotice() {
        synchronized(lock) {
            if (lastSafetyResetReason == null) return
            lastSafetyResetReason = null
            publishStateLocked()
        }
    }

    fun onServiceRunningChanged(running: Boolean) {
        synchronized(lock) {
            if (isServiceRunning == running) return
            isServiceRunning = running
            publishStateLocked()
        }
    }

    fun releaseAll() {
        synchronized(lock) {
            inViewerBoostByTag.clear()
            releaseAllHandlesLocked()
            globalMixBlockedByHal = false
            isServiceRunning = false
            publishStateLocked()
        }
    }

    private fun reconcileEffectsLocked(syncService: Boolean, notifyTile: Boolean) {
        val baseGainMb = if (featureVisible) {
            VolumeBoosterMath.computeGainMillibels(config.boostPercent, config.maxAllowedBoostPercent, config.curve)
        } else 0
        val extLevelerActive = featureVisible && config.levelerMode != LiveLevelerMode.OFF
        val extNeedsProcessing = featureVisible && (baseGainMb > 0 || extLevelerActive)
        val hasAnyInAppViewerBoost = featureVisible && inViewerBoostByTag.values.any { it > 0 }
        val hasAutoVideoSession = featureVisible && config.autoEnableLevelerForInAppVideos &&
            inAppSessions.values.any { it.isVideo }

        if (!extNeedsProcessing && !hasAnyInAppViewerBoost && !hasAutoVideoSession) {
            releaseAllHandlesLocked()
            hardwareDpFailedForInApp = false
            globalMixBlockedByHal = false
            if (syncService) onSyncService?.invoke(false)
            if (notifyTile) onTileRefresh?.invoke()
            publishStateLocked()
            return
        }

        // Tier 1: Non-delegated in-app playback sessions (each session receives its single unified DynamicsProcessing graph)
        var anyInAppDpFailed = false
        val activeNonDelegated = LinkedHashMap<Int, Pair<Int, LiveLevelerMode>>()
        inAppSessions.forEach { (tag, meta) ->
            if (meta.delegatedToPlaybackEffects || meta.sessionId <= 0) return@forEach
            val viewerBoostPct = inViewerBoostByTag[tag] ?: 0
            val viewerGainMb = (viewerBoostPct / 100.0 * VolumeBoosterMath.MAX_GAIN_MILLIBELS).roundToInt()
            val effGainMb = maxOf(baseGainMb, viewerGainMb)
            val effMode = resolveEffectiveInAppLevelerMode(meta.isVideo)
            if (effGainMb > 0 || effMode != LiveLevelerMode.OFF) {
                activeNonDelegated[meta.sessionId] = effGainMb to effMode
            }
        }
        inAppHandles.keys.filter { it !in activeNonDelegated.keys }.forEach { id ->
            inAppHandles.remove(id)?.release()
        }
        activeNonDelegated.forEach { (sessionId, pair) ->
            val (effGainMb, effMode) = pair
            val spec = LiveAudioLevelerProfiles.buildGraphSpec(
                mode = effMode,
                strengthPercent = config.levelerStrengthPercent,
                voiceClarityLift = config.voiceClarityLift,
                boostGainMb = effGainMb,
                antiClipLimiterEnabled = config.antiClipLimiterEnabled
            )
            val handle = inAppHandles[sessionId] ?: effectFactory
                .createForSession(sessionId, config.antiClipLimiterEnabled || effMode != LiveLevelerMode.OFF)
                ?.also { inAppHandles[sessionId] = it }
            val ok = handle?.applyUnified(spec, effGainMb, config.antiClipLimiterEnabled || effMode != LiveLevelerMode.OFF) == true
            if (!ok || (effMode != LiveLevelerMode.OFF && handle != null && !handle.usedHardwareDp)) {
                anyInAppDpFailed = true
            }
        }
        hardwareDpFailedForInApp = anyInAppDpFailed

        // Tier 2: External app sessions (skipping any excluded package!)
        val excludedSet = config.levelerExcludedPackages
        if (!config.boostExternalApps || !extNeedsProcessing) {
            externalHandles.values.forEach { it.release() }
            externalHandles.clear()
        } else {
            val eligibleIds = externalSessionPackages.entries
                .filter { (_, pkg) -> pkg.lowercase(Locale.US) !in excludedSet }
                .map { it.key }
                .toSet()
            externalHandles.keys.filter { it !in eligibleIds }.forEach { id ->
                externalHandles.remove(id)?.release()
            }
            val extSpec = LiveAudioLevelerProfiles.buildGraphSpec(
                mode = config.levelerMode,
                strengthPercent = config.levelerStrengthPercent,
                voiceClarityLift = config.voiceClarityLift,
                boostGainMb = baseGainMb,
                antiClipLimiterEnabled = config.antiClipLimiterEnabled
            )
            eligibleIds.forEach { sessionId ->
                val handle = externalHandles[sessionId] ?: effectFactory
                    .createForSession(sessionId, config.antiClipLimiterEnabled || extLevelerActive)
                    ?.also { externalHandles[sessionId] = it }
                handle?.applyUnified(extSpec, baseGainMb, config.antiClipLimiterEnabled || extLevelerActive)
            }
        }

        // Tier 3: Global Mix session 0 fallback (strictly when no explicit in-app OR external session—including excluded—is open)
        val shouldAttachGlobalMix = config.boostExternalApps &&
            extNeedsProcessing &&
            inAppSessions.isEmpty() &&
            externalSessionPackages.isEmpty()
        if (!shouldAttachGlobalMix) {
            globalMixHandle?.release()
            globalMixHandle = null
        } else {
            val extSpec = LiveAudioLevelerProfiles.buildGraphSpec(
                mode = config.levelerMode,
                strengthPercent = config.levelerStrengthPercent,
                voiceClarityLift = config.voiceClarityLift,
                boostGainMb = baseGainMb,
                antiClipLimiterEnabled = config.antiClipLimiterEnabled
            )
            if (globalMixHandle == null && !globalMixBlockedByHal) {
                val created = runCatching {
                    effectFactory.createForSession(GLOBAL_MIX_SESSION_ID, config.antiClipLimiterEnabled || extLevelerActive)
                }.getOrNull()
                if (created == null) {
                    globalMixBlockedByHal = true
                } else {
                    val ok = runCatching {
                        created.applyUnified(extSpec, baseGainMb, config.antiClipLimiterEnabled || extLevelerActive)
                    }.getOrDefault(false)
                    if (ok) globalMixHandle = created else {
                        created.release()
                        globalMixBlockedByHal = true
                    }
                }
            } else if (globalMixHandle != null) {
                val ok = runCatching {
                    globalMixHandle?.applyUnified(extSpec, baseGainMb, config.antiClipLimiterEnabled || extLevelerActive) == true
                }.getOrDefault(false)
                if (!ok) {
                    globalMixHandle?.release()
                    globalMixHandle = null
                    globalMixBlockedByHal = true
                }
            }
        }

        if (syncService) {
            onSyncService?.invoke(VolumeBoosterMath.shouldRunBackgroundService(config, featureVisible))
        }
        if (notifyTile) onTileRefresh?.invoke()
        publishStateLocked()
    }

    private fun releaseAllHandlesLocked() {
        inAppHandles.values.forEach { it.release() }
        inAppHandles.clear()
        externalHandles.values.forEach { it.release() }
        externalHandles.clear()
        globalMixHandle?.release()
        globalMixHandle = null
    }

    private fun persistLocked() {
        onPersistConfig?.invoke(config)
    }

    private fun publishStateLocked() {
        val gainMb = if (featureVisible) {
            VolumeBoosterMath.computeGainMillibels(config.boostPercent, config.maxAllowedBoostPercent, config.curve)
        } else 0
        val excludedSet = config.levelerExcludedPackages
        val eligibleExt = LinkedHashMap<Int, String>()
        val excludedExt = LinkedHashMap<Int, String>()
        externalSessionPackages.forEach { (sid, pkg) ->
            if (pkg.lowercase(Locale.US) in excludedSet) excludedExt[sid] = pkg else eligibleExt[sid] = pkg
        }
        val anyLimiterActive = inAppHandles.values.any { it.isLimiterActive } ||
            externalHandles.values.any { it.isLimiterActive } ||
            globalMixHandle?.isLimiterActive == true
        val maxViewerBoost = inViewerBoostByTag.values.maxOrNull() ?: 0
        val next = VolumeBoosterRuntimeState(
            config = config,
            effectiveGainMillibels = gainMb,
            inViewerBoostPercent = maxViewerBoost,
            activeInAppSessionIds = inAppSessions.values.map { it.sessionId }.filter { it > 0 }.toSet(),
            activeExternalSessions = eligibleExt,
            excludedActiveExternalSessions = excludedExt,
            globalMixAttached = globalMixHandle != null,
            globalMixBlockedByHal = globalMixBlockedByHal,
            antiClipLimiterActive = anyLimiterActive,
            hardwareDpFailedForInApp = hardwareDpFailedForInApp,
            activeOutputRoute = activeOutputRoute,
            isServiceRunning = isServiceRunning,
            lastSafetyResetReason = lastSafetyResetReason
        )
        _state.value = next
        onUnifiedStateChanged?.invoke(next)
    }

    companion object {
        const val GLOBAL_MIX_SESSION_ID = 0
    }
}
