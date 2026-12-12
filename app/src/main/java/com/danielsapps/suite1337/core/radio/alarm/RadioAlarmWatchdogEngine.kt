package com.danielsapps.suite1337.core.radio.alarm

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class AlarmPlaybackMode {
    IDLE,
    CONNECTING_LIVE,
    LIVE_RADIO_ACTIVE,
    FALLBACK_TONE_ACTIVE,
    STOPPED
}

data class RadioAlarmWatchdogState(
    val mode: AlarmPlaybackMode = AlarmPlaybackMode.IDLE,
    val fallbackReason: String? = null,
    val decodedPcmReceived: Boolean = false
)

interface AlarmAudioBackend {
    fun startLiveStream(streamUrl: String)
    fun stopLiveStream()
    fun startFallbackTone(fallbackAudioUri: String)
    fun stopFallbackTone()
    fun applyVolume(volumeFraction: Float)
}

/**
 * Pure-JVM progressive wake-up volume ramp calculator.
 */
object AlarmVolumeRampCalculator {
    fun computeVolume(
        elapsedMs: Long,
        fadeInSeconds: Int,
        targetVolumePercent: Int
    ): Float {
        val target = (targetVolumePercent.coerceIn(5, 100) / 100f)
        if (fadeInSeconds <= 0) return target
        val fadeMs = fadeInSeconds * 1_000L
        val progress = (elapsedMs.coerceAtLeast(0L).toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
        // Smooth gentle ease-in curve starting from 8% of target so fade-in wakes smoothly.
        val floorFraction = 0.08f
        return (target * (floorFraction + (1f - floorFraction) * progress)).coerceIn(0f, target)
    }
}

/**
 * Pure-JVM mandatory **`6s` (`6_000 ms`) fail-safe wake-up alarm watchdog**:
 * - Immediately (`0 ms`) launches fallback audio when network is offline or `streamUrl` is blank.
 * - Starts live radio on `USAGE_ALARM` and arms a `6_000 ms` watchdog timer.
 * - Only genuine decoded PCM output (`onDecodedPcmAudioEmitted(byteCount > 0)`) cancels the
 *   initial watchdog and switches state to [AlarmPlaybackMode.LIVE_RADIO_ACTIVE].
 * - If `6_000 ms` passes with zero PCM audio, on live stream error, or on a mid-stream rebuffer
 *   stall exceeding `6_000 ms`, stops the live player and switches seamlessly to local fallback
 *   audio so an outage never causes a missed alarm.
 */
class RadioAlarmWatchdogController(
    private val scope: CoroutineScope,
    private val backend: AlarmAudioBackend,
    private val isNetworkAvailable: () -> Boolean,
    val watchdogTimeoutMs: Long = FAIL_SAFE_WATCHDOG_TIMEOUT_MS
) {
    private val _state = MutableStateFlow(RadioAlarmWatchdogState())
    val state: StateFlow<RadioAlarmWatchdogState> = _state.asStateFlow()

    @Volatile
    private var activeFallbackUri: String = ""

    @Volatile
    private var stopped: Boolean = false

    private var watchdogJob: Job? = null

    fun start(streamUrl: String, fallbackAudioUri: String) {
        stopped = false
        activeFallbackUri = fallbackAudioUri.trim()
        watchdogJob?.cancel()

        if (streamUrl.isBlank()) {
            triggerFallback("empty_stream_url")
            return
        }
        if (!runCatching { isNetworkAvailable() }.getOrDefault(false)) {
            triggerFallback("network_offline")
            return
        }

        _state.value = RadioAlarmWatchdogState(
            mode = AlarmPlaybackMode.CONNECTING_LIVE,
            fallbackReason = null,
            decodedPcmReceived = false
        )
        runCatching { backend.startLiveStream(streamUrl.trim()) }
            .onFailure { err ->
                triggerFallback(err.message ?: "stream_start_failed")
                return
            }
        armWatchdog("pcm_timeout_6s")
    }

    /**
     * Called strictly when the alarm `ExoPlayer`'s `TeeAudioProcessor` emits decoded PCM frames.
     */
    fun onDecodedPcmAudioEmitted(pcmByteCount: Int) {
        if (stopped || pcmByteCount <= 0) return
        val cur = _state.value
        if (cur.mode == AlarmPlaybackMode.FALLBACK_TONE_ACTIVE || cur.mode == AlarmPlaybackMode.STOPPED) {
            return
        }
        if (cur.mode != AlarmPlaybackMode.LIVE_RADIO_ACTIVE || watchdogJob?.isActive == true) {
            watchdogJob?.cancel()
            watchdogJob = null
            _state.value = cur.copy(
                mode = AlarmPlaybackMode.LIVE_RADIO_ACTIVE,
                decodedPcmReceived = true
            )
        }
    }

    fun onLiveStreamBuffering() {
        if (stopped) return
        val cur = _state.value
        if (cur.mode == AlarmPlaybackMode.LIVE_RADIO_ACTIVE && watchdogJob?.isActive != true) {
            armWatchdog("mid_stream_stall_6s")
        }
    }

    fun onLiveStreamError(reason: String) {
        if (stopped) return
        val cur = _state.value
        if (cur.mode == AlarmPlaybackMode.FALLBACK_TONE_ACTIVE || cur.mode == AlarmPlaybackMode.STOPPED) return
        triggerFallback(reason.ifBlank { "stream_error" })
    }

    fun stop() {
        stopped = true
        watchdogJob?.cancel()
        watchdogJob = null
        runCatching { backend.stopLiveStream() }
        runCatching { backend.stopFallbackTone() }
        _state.value = RadioAlarmWatchdogState(mode = AlarmPlaybackMode.STOPPED)
    }

    private fun armWatchdog(reason: String) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            delay(watchdogTimeoutMs)
            if (!stopped && _state.value.mode != AlarmPlaybackMode.FALLBACK_TONE_ACTIVE) {
                triggerFallback(reason)
            }
        }
    }

    @Synchronized
    private fun triggerFallback(reason: String) {
        if (stopped || _state.value.mode == AlarmPlaybackMode.FALLBACK_TONE_ACTIVE) return
        watchdogJob?.cancel()
        watchdogJob = null
        runCatching { backend.stopLiveStream() }
        _state.value = _state.value.copy(
            mode = AlarmPlaybackMode.FALLBACK_TONE_ACTIVE,
            fallbackReason = reason
        )
        runCatching { backend.startFallbackTone(activeFallbackUri) }
    }

    companion object {
        const val FAIL_SAFE_WATCHDOG_TIMEOUT_MS = 6_000L
    }
}
