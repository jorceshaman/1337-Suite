@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.danielsapps.suite1337.core.player

import androidx.media3.common.util.UnstableApi
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.booster.LiveAudioLevelerProfiles
import com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import kotlinx.coroutines.flow.update
import org.videolan.libvlc.MediaPlayer as VlcMediaPlayer

internal fun HybridMediaPlayer.setLiveLevelerConfigExt(config: LiveLevelerConfig, hardwareDpActive: Boolean) {
    val normalized = config.copy(
        strengthPercent = LiveAudioLevelerProfiles.clampStrengthPercent(config.strengthPercent)
    )
    val prevParams = LiveAudioLevelerProfiles.computeVlcCompressorParams(
        mode = liveLevelerConfig.mode,
        strengthPercent = liveLevelerConfig.strengthPercent,
        voiceClarityLift = liveLevelerConfig.voiceClarityLift
    )
    val nextParams = LiveAudioLevelerProfiles.computeVlcCompressorParams(
        mode = normalized.mode,
        strengthPercent = normalized.strengthPercent,
        voiceClarityLift = normalized.voiceClarityLift
    )
    liveLevelerConfig = normalized

    // Media3 PCM Soft-AGC fallback whenever hardware DynamicsProcessing is not attached.
    if (channelProcessor == null) {
        val normStrength = ((normalized.strengthPercent - LiveAudioLevelerProfiles.MIN_STRENGTH_PERCENT).toFloat() /
            (LiveAudioLevelerProfiles.MAX_STRENGTH_PERCENT - LiveAudioLevelerProfiles.MIN_STRENGTH_PERCENT).toFloat())
            .coerceIn(0f, 1f)
        effectiveChannelProcessor.softAgcEnabled = !hardwareDpActive && normalized.mode != LiveLevelerMode.OFF
        effectiveChannelProcessor.softAgcStrength = normStrength
        effectiveChannelProcessor.softAgcVoiceLift = normalized.voiceClarityLift
        effectiveChannelProcessor.softLimiterEnabled = normalized.mode != LiveLevelerMode.OFF ||
            effectiveChannelProcessor.audioDelayMs > 0
    }

    // Real-time LibVLC compressor sync: rebuild LibVLC seamlessly at current position when params change.
    val activeUri = _state.value.uri
    if (!isReleased &&
        _state.value.activeEngine == ActivePlayerEngine.LIB_VLC &&
        activeUri != null &&
        prevParams != nextParams
    ) {
        val resumePosMs = currentPositionMs().coerceAtLeast(0L)
        val wasPlaying = _state.value.isPlaying
        val speed = _state.value.playbackSpeed
        val didFallback = _state.value.didAutoFallback
        val fallbackReason = _state.value.fallbackReason
        val sf2 = resolveValidSoundFontPath()
        releaseVlcEnginePreservingSurface()
        switchToVlc(
            uri = activeUri,
            resumePositionMs = resumePosMs,
            autoPlay = wasPlaying,
            autoFallback = didFallback,
            fallbackReason = fallbackReason,
            soundFontPath = sf2
        )
        runCatching { vlcPlayer?.rate = speed }
        applyVlcVolumeAndDelays(vlcPlayer)
    }
}

internal fun HybridMediaPlayer.setVlcOverAmplifiedVolumeExt(percent: Int) {
    if (isReleased) return
    val clamped = percent.coerceIn(0, 200)
    vlcVolumePercent = clamped
    _state.update { it.copy(vlcVolumePercent = clamped, isMuted = if (clamped > 0) false else it.isMuted) }
    if (_state.value.activeEngine == ActivePlayerEngine.LIB_VLC) {
        runCatching { vlcPlayer?.volume = if (_state.value.isMuted) 0 else clamped }
    }
}

internal fun HybridMediaPlayer.setAudioDelayMsExt(delayMs: Long) {
    if (isReleased) return
    val clamped = delayMs.coerceIn(-5_000L, 5_000L)
    _state.update { it.copy(audioDelayMs = clamped) }
    effectiveChannelProcessor.audioDelayMs = clamped.coerceIn(0L, 2_000L).toInt()
    if (_state.value.activeEngine == ActivePlayerEngine.LIB_VLC) {
        runCatching { vlcPlayer?.setAudioDelay(clamped * 1_000L) }
    }
}

internal fun HybridMediaPlayer.setSubtitleDelayMsExt(delayMs: Long) {
    if (isReleased) return
    val clamped = delayMs.coerceIn(-5_000L, 5_000L)
    _state.update { it.copy(subtitleDelayMs = clamped) }
    pendingSubtitleCueRunnable?.let { mainHandler.removeCallbacks(it) }
    pendingSubtitleCueRunnable = null
    if (_state.value.activeEngine == ActivePlayerEngine.LIB_VLC) {
        runCatching { vlcPlayer?.setSpuDelay(clamped * 1_000L) }
    }
}

internal fun HybridMediaPlayer.applyVlcVolumeAndDelays(player: VlcMediaPlayer?) {
    player ?: return
    val s = _state.value
    runCatching { player.volume = if (s.isMuted) 0 else vlcVolumePercent.coerceIn(0, 200) }
    runCatching { player.setAudioDelay(s.audioDelayMs.coerceIn(-5_000L, 5_000L) * 1_000L) }
    runCatching { player.setSpuDelay(s.subtitleDelayMs.coerceIn(-5_000L, 5_000L) * 1_000L) }
    applyVlcScaleMode(player, s.videoScaleMode)
}

internal fun HybridMediaPlayer.dispatchExoCuesWithDelay(cues: List<androidx.media3.common.text.Cue>) {
    val delayMs = _state.value.subtitleDelayMs
    pendingSubtitleCueRunnable?.let { mainHandler.removeCallbacks(it) }
    pendingSubtitleCueRunnable = null
    if (delayMs > 0L) {
        val r = Runnable {
            pendingSubtitleCueRunnable = null
            if (!isReleased) attachedExoSubtitleView?.setCues(cues)
        }
        pendingSubtitleCueRunnable = r
        mainHandler.postDelayed(r, delayMs.coerceAtMost(5_000L))
    } else {
        attachedExoSubtitleView?.setCues(cues)
    }
}

internal fun HybridMediaPlayer.refreshVlcTracksExt() {
    val player = vlcPlayer ?: return
    val currentAudioId = runCatching { player.audioTrack }.getOrDefault(-1)
    val currentSpuId = runCatching { player.spuTrack }.getOrDefault(-1)

    val audio = runCatching { player.audioTracks }.getOrNull()
        ?.filter { it.id >= 0 }
        ?.map { td ->
            PlayerTrackOption(
                id = "vlc_a_${td.id}",
                label = td.name?.takeIf { it.isNotBlank() }
                    ?: appContext.getString(R.string.player_track_audio_numbered, td.id),
                isSelected = td.id == currentAudioId,
                vlcTrackId = td.id
            )
        }
        .orEmpty()

    val subs = runCatching { player.spuTracks }.getOrNull()
        ?.filter { it.id >= 0 }
        ?.map { td ->
            PlayerTrackOption(
                id = "vlc_s_${td.id}",
                label = td.name?.takeIf { it.isNotBlank() }
                    ?: appContext.getString(R.string.player_track_subtitle_numbered, td.id),
                isSelected = td.id == currentSpuId,
                vlcTrackId = td.id
            )
        }
        .orEmpty()

    _state.update { it.copy(audioTracks = audio, subtitleTracks = subs) }
}
