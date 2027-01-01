@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.danielsapps.suite1337.core.player

import android.content.Context
import android.media.AudioAttributes as AndroidAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer as AndroidMediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import com.danielsapps.suite1337.core.music.dsp.ParametricEqAndBs2bAudioProcessor
import com.danielsapps.suite1337.core.music.synth.SuiteSynthAudioRenderer
import com.danielsapps.suite1337.core.music.synth.SuiteSynthExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.dsp.ChannelBalanceAndGainAudioProcessor
import com.danielsapps.suite1337.core.music.dsp.LazyFftSpectrumTap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import com.danielsapps.suite1337.core.media.MediaErrorMapper
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.PlaybackRoute
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfPlaybackPlan
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfUriCodec
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinPlaybackPlan
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinResolvedPlayback
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinUriCodec
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.navidrome.NavidromePlaybackPlan
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamResolverRegistry
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamingMediaSourceFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer as VlcMediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerSeekableMediaDataSource
import com.danielsapps.suite1337.core.explorer.viewer.LoopbackRangeStreamServer

internal fun HybridMediaPlayer.setEnginePreferenceExt(preference: PlayerEnginePreference) {
        if (isReleased) return
        val prev = _state.value
        if (prev.preference == preference) return

        val resumePos = currentPositionMs()
        val wasPlaying = prev.isPlaying
        val uri = prev.uri
        fallbackTriggeredForUri = null

        _state.update {
            it.copy(
                preference = preference,
                didAutoFallback = false,
                fallbackReason = null,
                errorMessage = null
            )
        }

        if (uri == null) return

        when (preference) {
            PlayerEnginePreference.EXO_PLAYER -> {
                switchToExoPlayer(uri = uri, resumePositionMs = resumePos, autoPlay = wasPlaying)
            }
            PlayerEnginePreference.LIB_VLC -> {
                switchToVlc(
                    uri = uri,
                    resumePositionMs = resumePos,
                    autoPlay = wasPlaying,
                    autoFallback = false,
                    fallbackReason = null,
                    soundFontPath = if (MediaFormatRegistry.isMidiExtension(currentExtensionHint)) {
                        resolveValidSoundFontPath()
                    } else null
                )
            }
            PlayerEnginePreference.AUTO -> {
                when (
                    HybridMediaPlayer.resolveAutoRoute(
                        uri = uri,
                        extensionHint = currentExtensionHint,
                        videoMimeTypes = currentVideoMimes,
                        audioMimeTypes = currentAudioMimes,
                        subtitleMimeTypes = currentSubtitleMimes
                    )
                ) {
                    PlaybackRoute.ANDROID_MIDI_PLAYER -> {
                        val sf2Path = resolveValidSoundFontPath()
                        if (sf2Path != null) {
                            switchToVlc(
                                uri = uri,
                                resumePositionMs = resumePos,
                                autoPlay = wasPlaying,
                                autoFallback = true,
                                fallbackReason = appContext.getString(
                                    R.string.player_fallback_midi_soundfont,
                                    File(sf2Path).name
                                ),
                                soundFontPath = sf2Path
                            )
                        } else {
                            switchToAndroidMidi(uri, resumePos, wasPlaying)
                        }
                    }
                    PlaybackRoute.LIBVLC_MODPLUG -> switchToVlc(
                        uri = uri,
                        resumePositionMs = resumePos,
                        autoPlay = wasPlaying,
                        autoFallback = true,
                        fallbackReason = appContext.getString(R.string.player_fallback_tracker_modplug)
                    )
                    PlaybackRoute.LIBVLC_PRIMARY -> switchToVlc(
                        uri = uri,
                        resumePositionMs = resumePos,
                        autoPlay = wasPlaying,
                        autoFallback = true,
                        fallbackReason = appContext.getString(R.string.player_fallback_legacy_container)
                    )
                    PlaybackRoute.MEDIA3_PRIMARY,
                    PlaybackRoute.MEDIA3_SYNTH_PCM,
                    PlaybackRoute.IMAGE_VIEWER -> switchToExoPlayer(uri, resumePos, wasPlaying)
                }
            }
        }
    }

internal fun HybridMediaPlayer.attachExoTextureViewExt(textureView: android.view.TextureView, subtitleView: androidx.media3.ui.SubtitleView?) {
        if (isReleased || isAudioOnlyModeFlag) return
        val prev = attachedExoTextureView
        if (prev != null && prev !== textureView) {
            runCatching { exoPlayer?.clearVideoTextureView(prev) }
        }
        attachedExoTextureView = textureView
        attachedExoSubtitleView = subtitleView
        if (_state.value.activeEngine == ActivePlayerEngine.EXO_PLAYER) {
            exoPlayer?.let { player ->
                runCatching { player.setVideoTextureView(textureView) }
                subtitleView?.setCues(player.currentCues.cues)
            }
        }
    }

internal fun HybridMediaPlayer.detachExoTextureViewExt(textureView: android.view.TextureView) {
        if (attachedExoTextureView === textureView) {
            runCatching { exoPlayer?.clearVideoTextureView(textureView) }
            attachedExoTextureView = null
            attachedExoSubtitleView?.setCues(emptyList())
            attachedExoSubtitleView = null
        }
    }

internal fun HybridMediaPlayer.attachVlcTextureViewExt(textureView: android.view.TextureView) {
        if (isReleased || isAudioOnlyModeFlag) return
        if (attachedVlcTextureView === textureView) {
            val w = textureView.width
            val h = textureView.height
            if (w > 0 && h > 0) {
                runCatching { vlcPlayer?.vlcVout?.setWindowSize(w, h) }
            }
            return
        }
        detachCurrentVlcTextureViewOnly()
        attachedVlcTextureView = textureView
        val listener = android.view.View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (attachedVlcTextureView === view && view.width > 0 && view.height > 0) {
                runCatching { vlcPlayer?.vlcVout?.setWindowSize(view.width, view.height) }
            }
        }
        vlcTextureLayoutListener = listener
        textureView.addOnLayoutChangeListener(listener)
        if (_state.value.activeEngine == ActivePlayerEngine.LIB_VLC) {
            vlcPlayer?.let { bindVlcToTextureView(it, textureView) }
        }
    }

internal fun HybridMediaPlayer.detachVlcTextureViewExt(textureView: android.view.TextureView) {
        if (attachedVlcTextureView === textureView) {
            detachCurrentVlcTextureViewOnly()
            runCatching { vlcPlayer?.vlcVout?.detachViews() }
        }
    }

internal fun HybridMediaPlayer.detachCurrentVlcTextureViewOnlyExt() {
        val prev = attachedVlcTextureView
        val listener = vlcTextureLayoutListener
        if (prev != null && listener != null) {
            prev.removeOnLayoutChangeListener(listener)
        }
        vlcTextureLayoutListener = null
        attachedVlcTextureView = null
    }

internal fun HybridMediaPlayer.bindVlcToTextureViewExt(player: VlcMediaPlayer, textureView: android.view.TextureView) {
        runCatching {
            val vout = player.vlcVout
            vout.detachViews()
            vout.setVideoView(textureView)
            if (textureView.width > 0 && textureView.height > 0) {
                vout.setWindowSize(textureView.width, textureView.height)
            }
            vout.attachViews { _, width, height, visibleWidth, visibleHeight, sarNum, sarDen ->
                val effW = if (visibleWidth > 0) visibleWidth else width
                val effH = if (visibleHeight > 0) visibleHeight else height
                if (effW > 0 && effH > 0) {
                    val sar = if (sarNum > 0 && sarDen > 0) sarNum.toFloat() / sarDen.toFloat() else 1f
                    val displayW = (effW * sar).toInt().coerceAtLeast(1)
                    mainHandler.post {
                        _state.update { it.copy(videoWidth = displayW, videoHeight = effH) }
                    }
                }
            }
            applyVlcScaleMode(player, _state.value.videoScaleMode)
        }
    }

internal fun HybridMediaPlayer.attachExoPlayerViewExt(playerView: PlayerView) {
        if (isReleased || isAudioOnlyModeFlag) return
        attachedExoView = playerView
        applyExoScaleMode(playerView, _state.value.videoScaleMode)
        if (_state.value.activeEngine == ActivePlayerEngine.EXO_PLAYER) {
            exoPlayer?.let { playerView.player = it }
        }
    }

internal fun HybridMediaPlayer.detachExoPlayerViewExt(playerView: PlayerView) {
        if (attachedExoView === playerView) {
            playerView.player = null
            attachedExoView = null
        }
    }

internal fun HybridMediaPlayer.attachVlcVideoLayoutExt(layout: VLCVideoLayout) {
        if (isReleased || isAudioOnlyModeFlag) return
        if (attachedVlcLayout === layout) return
        attachedVlcLayout?.let {
            runCatching { vlcPlayer?.detachViews() }
        }
        attachedVlcLayout = layout
        if (_state.value.activeEngine == ActivePlayerEngine.LIB_VLC) {
            vlcPlayer?.let { player ->
                runCatching {
                    player.attachViews(layout, null, true, true)
                    applyVlcScaleMode(player, _state.value.videoScaleMode)
                }
            }
        }
    }

internal fun HybridMediaPlayer.setVideoScaleModeExt(mode: VideoScaleMode) {
        if (isReleased) return
        _state.update { it.copy(videoScaleMode = mode) }
        attachedExoView?.let { applyExoScaleMode(it, mode) }
        vlcPlayer?.let { applyVlcScaleMode(it, mode) }
    }

internal fun HybridMediaPlayer.applyExoScaleModeExt(playerView: PlayerView, mode: VideoScaleMode) {
        playerView.resizeMode = when (mode) {
            VideoScaleMode.BEST_FIT,
            VideoScaleMode.FIT,
            VideoScaleMode.RATIO_16_9,
            VideoScaleMode.RATIO_4_3,
            VideoScaleMode.ORIGINAL_1_1 -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            VideoScaleMode.ZOOM_TO_FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            VideoScaleMode.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        }
    }

internal fun HybridMediaPlayer.applyVlcScaleModeExt(player: VlcMediaPlayer, mode: VideoScaleMode) {
        runCatching {
            when (mode) {
                VideoScaleMode.BEST_FIT,
                VideoScaleMode.FIT -> {
                    player.aspectRatio = null
                    player.videoScale = VlcMediaPlayer.ScaleType.SURFACE_BEST_FIT
                }
                VideoScaleMode.ZOOM_TO_FILL -> {
                    player.aspectRatio = null
                    player.videoScale = VlcMediaPlayer.ScaleType.SURFACE_FILL
                }
                VideoScaleMode.STRETCH -> {
                    player.aspectRatio = null
                    player.videoScale = VlcMediaPlayer.ScaleType.SURFACE_FILL
                }
                VideoScaleMode.RATIO_16_9 -> {
                    player.aspectRatio = "16:9"
                    player.videoScale = VlcMediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                }
                VideoScaleMode.RATIO_4_3 -> {
                    player.aspectRatio = "4:3"
                    player.videoScale = VlcMediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                }
                VideoScaleMode.ORIGINAL_1_1 -> {
                    player.aspectRatio = "1:1"
                    player.videoScale = VlcMediaPlayer.ScaleType.SURFACE_ORIGINAL
                }
            }
        }
    }

internal fun HybridMediaPlayer.detachVlcVideoLayoutExt(layout: VLCVideoLayout) {
        if (attachedVlcLayout === layout) {
            runCatching { vlcPlayer?.detachViews() }
            attachedVlcLayout = null
        }
    }

internal fun HybridMediaPlayer.playExt() {
        if (isReleased) return
        when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> {
                val player = exoPlayer ?: return
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(0L)
                }
                player.play()
            }
            ActivePlayerEngine.LIB_VLC -> {
                requestNonExoAudioFocus()
                pendingVlcPlay = true
                runCatching { vlcPlayer?.play() }
                _state.update { it.copy(isPlaying = true, isEnded = false) }
            }
            ActivePlayerEngine.ANDROID_MIDI -> {
                if (midiPrepared) {
                    requestNonExoAudioFocus()
                    runCatching { midiPlayer?.start() }
                    _state.update { it.copy(isPlaying = midiPlayer?.isPlaying == true, isEnded = false) }
                }
            }
        }
    }

internal fun HybridMediaPlayer.pauseExt() {
        if (isReleased) return
        when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> {
                exoPlayer?.pause()
            }
            ActivePlayerEngine.LIB_VLC -> {
                pendingVlcPlay = false
                runCatching {
                    if (vlcPlayer?.isPlaying == true) {
                        vlcPlayer?.pause()
                    }
                }
                abandonNonExoAudioFocus()
                _state.update { it.copy(isPlaying = false) }
            }
            ActivePlayerEngine.ANDROID_MIDI -> {
                if (midiPrepared) {
                    runCatching {
                        if (midiPlayer?.isPlaying == true) {
                            midiPlayer?.pause()
                        }
                    }
                }
                abandonNonExoAudioFocus()
                _state.update { it.copy(isPlaying = false) }
            }
        }
    }

internal fun HybridMediaPlayer.syncGaplessUpcomingTracksExt(tracks: List<Pair<Uri, String>>, currentIndex: Int) {
        if (isReleased || _state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
        val player = exoPlayer ?: return
        if (tracks.isEmpty() || currentIndex !in tracks.indices) return
        // Only attach multi-item gapless queue when all tracks route to ExoPlayer (no remote/VLC/MIDI mix).
        val allExoEligible = tracks.all { (uri, ext) ->
            val raw = uri.toString()
            !RemoteStreamUri.isRemoteUriString(raw) &&
                !ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(raw) &&
                !AudiobookshelfUriCodec.isAudiobookshelfAudioUri(raw) &&
                !NavidromeUriCodec.isNavidromeTrackUri(raw) &&
                !JellyfinUriCodec.isJellyfinVideoUri(raw) &&
                !uri.scheme.equals("http", ignoreCase = true) &&
                !uri.scheme.equals("https", ignoreCase = true) &&
                HybridMediaPlayer.resolveAutoRoute(uri, ext).let { it == PlaybackRoute.MEDIA3_PRIMARY || it == PlaybackRoute.MEDIA3_SYNTH_PCM }
        }
        if (!allExoEligible) return
        val curCount = player.mediaItemCount
        if (curCount == tracks.size && player.currentMediaItemIndex == currentIndex) return
        runCatching {
            val before = tracks.subList(0, currentIndex).map { MediaItem.fromUri(it.first) }
            val after = tracks.subList(currentIndex + 1, tracks.size).map { MediaItem.fromUri(it.first) }
            val curIdx = player.currentMediaItemIndex
            if (curIdx > 0) player.removeMediaItems(0, curIdx)
            if (player.mediaItemCount > 1) player.removeMediaItems(1, player.mediaItemCount)
            if (before.isNotEmpty()) player.addMediaItems(0, before)
            if (after.isNotEmpty()) player.addMediaItems(player.mediaItemCount, after)
        }
    }

internal fun HybridMediaPlayer.startCrossfadeToNextExt(nextUri: Uri, nextExtensionHint: String, durationMs: Long, onCommitted: () -> Unit): Boolean {
        if (isReleased || _state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return false
        val outgoing = exoPlayer ?: return false
        if (HybridMediaPlayer.resolveAutoRoute(nextUri, nextExtensionHint).let { it != PlaybackRoute.MEDIA3_PRIMARY && it != PlaybackRoute.MEDIA3_SYNTH_PCM }) return false
        if (RemoteStreamUri.isRemoteUriString(nextUri.toString()) ||
            NavidromeUriCodec.isNavidromeTrackUri(nextUri.toString())
        ) return false
        val safeDuration = durationMs.coerceIn(1_000L, 12_000L)

        cancelCrossfade()
        val incoming = buildExoPlayerInstance()
        return runCatching {
            incoming.setMediaItem(MediaItem.fromUri(nextUri))
            incoming.setPlaybackParameters(
                androidx.media3.common.PlaybackParameters(
                    _state.value.playbackSpeed.coerceIn(0.25f, 4.0f),
                    PlaybackPitchMath.effectivePitchRatio(_state.value.pitchSemitones, _state.value.tune432Hz)
                )
            )
            incoming.volume = 0f
            incoming.prepare()
            incoming.playWhenReady = true
            incoming.addListener(exoListener)
            attachedExoView?.player = incoming
            attachedExoTextureView?.let { runCatching { incoming.setVideoTextureView(it) } }
            outgoing.removeListener(exoListener)
            outgoingCrossfadePlayer = outgoing
            exoPlayer = incoming
            currentExtensionHint = nextExtensionHint
            _audioSessionId.value = incoming.audioSessionId
            _state.update {
                it.copy(
                    uri = nextUri,
                    activeEngine = ActivePlayerEngine.EXO_PLAYER,
                    audioSessionId = incoming.audioSessionId,
                    isEnded = false,
                    positionMs = 0L,
                    durationMs = 0L,
                    errorMessage = null
                )
            }
            onCommitted()

            crossfadeJob = playerScope.launch {
                try {
                    val stepMs = 50L
                    val steps = (safeDuration / stepMs).toInt().coerceAtLeast(1)
                    for (i in 1..steps) {
                        if (!isActive || isReleased) break
                        val t = i.toFloat() / steps.toFloat()
                        val outVol = cos(t * PI / 2.0).toFloat().coerceIn(0f, 1f)
                        val inVol = sin(t * PI / 2.0).toFloat().coerceIn(0f, 1f)
                        runCatching { outgoing.volume = outVol }
                        runCatching { incoming.volume = inVol }
                        delay(stepMs)
                    }
                    runCatching { incoming.volume = 1f }
                } finally {
                    releasePlayerQuietly(outgoing)
                    if (outgoingCrossfadePlayer === outgoing) {
                        outgoingCrossfadePlayer = null
                    }
                }
            }
            true
        }.getOrElse {
            releasePlayerQuietly(incoming)
            false
        }
    }

internal fun HybridMediaPlayer.playWithSmoothFadeExt(enabled: Boolean) {
        if (!enabled) {
            fadeJob?.cancel()
            channelProcessor?.fadeMultiplier = 1f
            exoPlayer?.volume = 1f
            play()
            return
        }
        fadeJob?.cancel()
        channelProcessor?.fadeMultiplier = 0f
        play()
        fadeJob = playerScope.launch {
            val steps = 8
            for (i in 1..steps) {
                if (!isActive || isReleased) break
                val v = i.toFloat() / steps.toFloat()
                if (channelProcessor != null) {
                    channelProcessor.fadeMultiplier = v
                } else {
                    runCatching { exoPlayer?.volume = v }
                }
                delay(20L)
            }
            channelProcessor?.fadeMultiplier = 1f
            runCatching { exoPlayer?.volume = 1f }
        }
    }

internal fun HybridMediaPlayer.pauseWithSmoothFadeExt(enabled: Boolean) {
        if (!enabled || !_state.value.isPlaying) {
            fadeJob?.cancel()
            channelProcessor?.fadeMultiplier = 1f
            pause()
            return
        }
        fadeJob?.cancel()
        fadeJob = playerScope.launch {
            val steps = 8
            for (i in steps - 1 downTo 0) {
                if (!isActive || isReleased) break
                val v = i.toFloat() / steps.toFloat()
                if (channelProcessor != null) {
                    channelProcessor.fadeMultiplier = v
                } else {
                    runCatching { exoPlayer?.volume = v }
                }
                delay(20L)
            }
            pause()
            channelProcessor?.fadeMultiplier = 1f
            runCatching { exoPlayer?.volume = 1f }
        }
    }

internal fun HybridMediaPlayer.setVolumeGain(gain: Float) {
    val clamped = if (_state.value.isMuted) 0f else gain.coerceIn(0f, 1f)
    if (channelProcessor != null) {
        channelProcessor.fadeMultiplier = clamped
    }
    runCatching { exoPlayer?.volume = clamped }
    runCatching { vlcPlayer?.volume = (clamped * 100f).toInt().coerceIn(0, 100) }
    runCatching { midiPlayer?.setVolume(clamped, clamped) }
}

internal fun HybridMediaPlayer.setMutedExt(muted: Boolean) {
    _state.update { it.copy(isMuted = muted) }
    val target = if (muted) 0f else 1f
    if (channelProcessor != null) {
        channelProcessor.fadeMultiplier = target
    }
    runCatching { exoPlayer?.volume = target }
    runCatching { vlcPlayer?.volume = if (muted) 0 else vlcVolumePercent.coerceIn(0, 200) }
    runCatching { midiPlayer?.setVolume(target, target) }
}

internal fun HybridMediaPlayer.stopLiveStreamForDataSavingPauseExt() {
        if (isReleased) return
        val activeUri = _state.value.uri ?: return
        stoppedRadioResumeUri = activeUri
        stoppedRadioResumeExtension = currentExtensionHint
        stoppedRadioResumeHeaders = currentHttpHeaders
        when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> {
                runCatching {
                    exoPlayer?.playWhenReady = false
                    exoPlayer?.stop()
                    exoPlayer?.clearMediaItems()
                }
            }
            ActivePlayerEngine.LIB_VLC -> {
                pendingVlcPlay = false
                stopVlcPlaybackOnly()
                abandonNonExoAudioFocus()
            }
            ActivePlayerEngine.ANDROID_MIDI -> {
                stopAndReleaseMidi()
                abandonNonExoAudioFocus()
            }
        }
        radioDataUsageTrackerProvider?.invoke()?.flushPendingAsync()
        _state.update { it.copy(isPlaying = false, isBuffering = false) }
    }

internal fun HybridMediaPlayer.resumeStoppedLiveStreamExt(): Boolean {
        if (isReleased) return false
        val resumeUri = stoppedRadioResumeUri ?: return false
        val ext = stoppedRadioResumeExtension
        val headers = stoppedRadioResumeHeaders
        stoppedRadioResumeUri = null
        load(
            uri = resumeUri,
            extensionHint = ext,
            startPositionMs = 0L,
            autoPlay = true,
            httpHeaders = headers,
            radioStreamMode = true
        )
        return true
    }

internal fun HybridMediaPlayer.togglePlayPauseExt() {
        if (_state.value.isPlaying) pause() else play()
    }

internal fun HybridMediaPlayer.seekToExt(positionMs: Long) {
        if (isReleased) return
        val clamped = positionMs.coerceAtLeast(0L)
        val remoteNdPlan = activeNavidromePlan
        if (remoteNdPlan != null &&
            remoteNdPlan.spec.quality.isTranscoded &&
            remoteNdPlan.spec.supportsTranscodeOffset &&
            _state.value.activeEngine == ActivePlayerEngine.EXO_PLAYER
        ) {
            val factory = navidromeStreamFactoryProvider?.invoke()
            if (factory != null) {
                val resumePlay = _state.value.isPlaying
                val offsetSec = clamped / 1000L
                navidromeLoadJob?.cancel()
                navidromeLoadJob = playerScope.launch {
                    runCatching { factory.preparePlaybackPlan(remoteNdPlan.originalTrackUri, clamped) }
                        .onSuccess { refreshed ->
                            if (isReleased || refreshed !is NavidromePlaybackPlan.RemoteStream) return@onSuccess
                            activeNavidromePlan = refreshed
                            activeTranscodeBaseOffsetMs = offsetSec * 1000L
                            val exo = ensureExoPlayer()
                            exo.setMediaSource(factory.createMediaSource(refreshed))
                            exo.prepare()
                            exo.playWhenReady = resumePlay
                        }
                }
                _state.update { it.copy(positionMs = clamped, isEnded = false) }
                return
            }
        }
        when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> {
                exoPlayer?.seekTo(clamped)
            }
            ActivePlayerEngine.LIB_VLC -> {
                val player = vlcPlayer
                val length = if (player != null) runCatching { player.length }.getOrDefault(0L) else 0L
                if (player != null && shouldSeekVlcImmediately(true, length)) {
                    runCatching { player.setTime(clamped) }
                    pendingVlcSeekMs = 0L
                } else {
                    pendingVlcSeekMs = clamped
                }
            }
            ActivePlayerEngine.ANDROID_MIDI -> {
                if (midiPrepared) {
                    runCatching { midiPlayer?.seekTo(clamped.toInt()) }
                }
            }
        }
        _state.update { it.copy(positionMs = clamped, isEnded = false) }
    }

internal fun HybridMediaPlayer.applyExoPlaybackParametersExt() {
    val st = _state.value
    val speed = st.playbackSpeed.coerceIn(0.25f, 4.0f)
    val pitch = PlaybackPitchMath.effectivePitchRatio(st.pitchSemitones, st.tune432Hz)
    exoPlayer?.setPlaybackParameters(androidx.media3.common.PlaybackParameters(speed, pitch))
}

internal fun HybridMediaPlayer.setPitchSemitonesExt(semitones: Float) {
    if (isReleased) return
    val clamped = semitones.coerceIn(PlaybackPitchMath.MIN_SEMITONES, PlaybackPitchMath.MAX_SEMITONES)
    _state.update { it.copy(pitchSemitones = clamped) }
    if (_state.value.activeEngine == ActivePlayerEngine.EXO_PLAYER) {
        applyExoPlaybackParametersExt()
    }
}

internal fun HybridMediaPlayer.setTune432HzExt(enabled: Boolean) {
    if (isReleased) return
    _state.update { it.copy(tune432Hz = enabled) }
    if (_state.value.activeEngine == ActivePlayerEngine.EXO_PLAYER) {
        applyExoPlaybackParametersExt()
    }
}

internal fun HybridMediaPlayer.setPlaybackSpeedExt(speed: Float) {
        if (isReleased) return
        val clamped = speed.coerceIn(0.25f, 4.0f)
        _state.update { it.copy(playbackSpeed = clamped) }
        when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> applyExoPlaybackParametersExt()
            ActivePlayerEngine.LIB_VLC -> runCatching { vlcPlayer?.rate = clamped }
            ActivePlayerEngine.ANDROID_MIDI -> {
                if (midiPrepared) {
                    runCatching {
                        val mp = midiPlayer ?: return@runCatching
                        mp.playbackParams = mp.playbackParams.setSpeed(clamped)
                    }
                }
            }
        }
    }

internal fun HybridMediaPlayer.selectAudioTrackExt(option: PlayerTrackOption) {
        if (isReleased) return
        when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> {
                val player = exoPlayer ?: return
                val groupIdx = option.exoGroupIndex ?: return
                val trackIdx = option.exoTrackIndex ?: return
                val group = player.currentTracks.groups.getOrNull(groupIdx) ?: return
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIdx))
                    .build()
                updateExoTracks(player.currentTracks)
            }
            ActivePlayerEngine.LIB_VLC -> {
                val trackId = option.vlcTrackId ?: return
                runCatching { vlcPlayer?.setAudioTrack(trackId) }
                refreshVlcTracks()
            }
            ActivePlayerEngine.ANDROID_MIDI -> Unit
        }
    }

internal fun HybridMediaPlayer.selectSubtitleTrackExt(option: PlayerTrackOption?) {
        if (isReleased) return
        when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> {
                val player = exoPlayer ?: return
                val builder = player.trackSelectionParameters.buildUpon()
                if (option == null) {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                } else {
                    val groupIdx = option.exoGroupIndex ?: return
                    val trackIdx = option.exoTrackIndex ?: return
                    val group = player.currentTracks.groups.getOrNull(groupIdx) ?: return
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIdx))
                }
                player.trackSelectionParameters = builder.build()
                updateExoTracks(player.currentTracks)
            }
            ActivePlayerEngine.LIB_VLC -> {
                val trackId = option?.vlcTrackId ?: -1
                runCatching { vlcPlayer?.setSpuTrack(trackId) }
                refreshVlcTracks()
            }
            ActivePlayerEngine.ANDROID_MIDI -> Unit
        }
    }

internal fun HybridMediaPlayer.currentPositionMsExt(): Long {
        if (!isOnMainThread()) {
            return _state.value.positionMs.coerceAtLeast(0L)
        }
        return when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> runCatching { exoPlayer?.currentPosition }.getOrNull()?.coerceAtLeast(0L)
                ?.let { it + activeTranscodeBaseOffsetMs }
                ?: _state.value.positionMs
            ActivePlayerEngine.LIB_VLC -> vlcPlayer?.time?.takeIf { it >= 0L }
                ?: _state.value.positionMs
            ActivePlayerEngine.ANDROID_MIDI -> if (midiPrepared) {
                runCatching { midiPlayer?.currentPosition?.toLong()?.coerceAtLeast(0L) }.getOrNull()
                    ?: _state.value.positionMs
            } else {
                _state.value.positionMs
            }
        }
    }

internal fun HybridMediaPlayer.pollPlaybackPositionExt(): Long {
        if (isReleased) return _state.value.positionMs
        val pos = currentPositionMs()
        val dur = when (_state.value.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER ->
                activeTranscodeTotalDurationMs.takeIf { it > 0L }
                    ?: exoPlayer?.duration?.takeIf { it > 0L && it != C.TIME_UNSET }
                    ?: _state.value.durationMs
            ActivePlayerEngine.LIB_VLC ->
                vlcPlayer?.length?.takeIf { it > 0L } ?: _state.value.durationMs
            ActivePlayerEngine.ANDROID_MIDI -> if (midiPrepared) {
                runCatching { midiPlayer?.duration?.toLong()?.takeIf { it > 0L } }.getOrNull()
                    ?: _state.value.durationMs
            } else {
                _state.value.durationMs
            }
        }
        _state.update {
            if (it.positionMs != pos || it.durationMs != dur) {
                it.copy(positionMs = pos, durationMs = dur)
            } else it
        }
        return pos
    }

