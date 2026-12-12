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

internal fun HybridMediaPlayer.reloadJellyfinStreamExt(uri: Uri, startPositionMs: Long, autoPlay: Boolean, forceHlsTranscode: Boolean, overrideMaxBitrateMbps: Int?, overrideMaxResolutionHeight: Int?, overrideAudioStreamIndex: Int?, overrideSubtitleStreamIndex: Int?, isLiveTv: Boolean) {
        if (isReleased) return
        val factory = jellyfinStreamFactoryProvider?.invoke() ?: return
        loadJellyfinInternal(
            uri = uri,
            factory = factory,
            startPositionMs = startPositionMs,
            autoPlay = autoPlay,
            forceHlsTranscode = forceHlsTranscode,
            overrideMaxBitrateMbps = overrideMaxBitrateMbps,
            overrideMaxResolutionHeight = overrideMaxResolutionHeight,
            overrideAudioStreamIndex = overrideAudioStreamIndex,
            overrideSubtitleStreamIndex = overrideSubtitleStreamIndex,
            isLiveTv = isLiveTv
        )
    }

internal fun HybridMediaPlayer.loadJellyfinInternalExt(uri: Uri, factory: JellyfinMedia3StreamFactory, startPositionMs: Long, autoPlay: Boolean, forceHlsTranscode: Boolean, overrideMaxBitrateMbps: Int?, overrideMaxResolutionHeight: Int?, overrideAudioStreamIndex: Int?, overrideSubtitleStreamIndex: Int?, isLiveTv: Boolean) {
        jellyfinLoadJob?.cancel()
        _state.update {
            it.copy(
                uri = uri,
                positionMs = startPositionMs.coerceAtLeast(0L),
                isBuffering = true,
                isEnded = false,
                errorMessage = null,
                didAutoFallback = false,
                fallbackReason = null
            )
        }
        jellyfinLoadJob = playerScope.launch {
            runCatching {
                factory.preparePlayback(
                    rawJellyfinUri = uri,
                    forceHlsTranscode = forceHlsTranscode,
                    overrideMaxBitrateMbps = overrideMaxBitrateMbps,
                    overrideMaxResolutionHeight = overrideMaxResolutionHeight,
                    overrideAudioStreamIndex = overrideAudioStreamIndex,
                    overrideSubtitleStreamIndex = overrideSubtitleStreamIndex,
                    isLiveTv = isLiveTv,
                    audioOnlyMode = isAudioOnlyModeFlag
                )
            }.onSuccess { resolved ->
                if (isReleased || _state.value.uri != uri) return@onSuccess
                when (resolved) {
                    is JellyfinResolvedPlayback.LocalPinned -> {
                        activeJellyfinPlan = null
                        onJellyfinPlanResolved?.invoke(null)
                        releaseVlcEnginePreservingSurface()
                        stopAndReleaseMidi()
                        abandonNonExoAudioFocus()
                        val exo = ensureExoPlayer()
                        if (!isAudioOnlyModeFlag) {
                            attachedExoView?.player = exo
                        } else {
                            exo.clearVideoSurface()
                        }
                        _audioSessionId.value = exo.audioSessionId
                        _state.update {
                            it.copy(
                                activeEngine = ActivePlayerEngine.EXO_PLAYER,
                                audioSessionId = exo.audioSessionId,
                                durationMs = resolved.durationMs,
                                isBuffering = true,
                                isEnded = false,
                                errorMessage = null
                            )
                        }
                        exo.setMediaItem(factory.createLocalPinnedMediaSource(resolved))
                        exo.setPlaybackSpeed(_state.value.playbackSpeed)
                        exo.prepare()
                        if (startPositionMs > 0L) exo.seekTo(startPositionMs)
                        exo.playWhenReady = autoPlay
                    }
                    is JellyfinResolvedPlayback.RemoteStream -> {
                        activeJellyfinPlan = resolved.plan
                        onJellyfinPlanResolved?.invoke(resolved.plan)
                        currentHttpHeaders = resolved.plan.headers
                        releaseVlcEnginePreservingSurface()
                        stopAndReleaseMidi()
                        abandonNonExoAudioFocus()
                        val exo = ensureExoPlayer()
                        if (!isAudioOnlyModeFlag) {
                            attachedExoView?.player = exo
                        } else {
                            exo.clearVideoSurface()
                        }
                        _audioSessionId.value = exo.audioSessionId
                        _state.update {
                            it.copy(
                                activeEngine = ActivePlayerEngine.EXO_PLAYER,
                                audioSessionId = exo.audioSessionId,
                                isBuffering = true,
                                isEnded = false,
                                errorMessage = null
                            )
                        }
                        exo.setMediaSource(factory.createMediaSource(resolved))
                        exo.setPlaybackSpeed(_state.value.playbackSpeed)
                        exo.prepare()
                        if (!resolved.plan.isLiveStream && startPositionMs > 0L) {
                            exo.seekTo(startPositionMs)
                        }
                        exo.playWhenReady = autoPlay
                    }
                }
            }.onFailure { err ->
                if (isReleased || _state.value.uri != uri) return@onFailure
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper.map(err).asString(appContext)
                    )
                }
            }
        }
    }

internal fun HybridMediaPlayer.releaseVideoDecoderAndStopExt() {
        if (isReleased) return
        navidromeLoadJob?.cancel()
        navidromeLoadJob = null
        jellyfinLoadJob?.cancel()
        jellyfinLoadJob = null
        audiobookshelfLoadJob?.cancel()
        audiobookshelfLoadJob = null
        fadeJob?.cancel()
        cancelCrossfade()
        abandonNonExoAudioFocus()
        stopAndReleaseExoPlayer()
        stopAndReleaseVlc()
        if (isReleased) runCatching { loopbackServer?.close(); loopbackServer = null }
        stopAndReleaseMidi()
        activeJellyfinPlan = null
        onJellyfinPlanResolved?.invoke(null)
        _audioSessionId.value = C.AUDIO_SESSION_ID_UNSET
        _state.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                audioSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE,
                videoWidth = 0,
                videoHeight = 0
            )
        }
    }

internal fun HybridMediaPlayer.releaseExt() {
        if (isReleased) return
        isReleased = true
        navidromeLoadJob?.cancel()
        jellyfinLoadJob?.cancel()
        audiobookshelfLoadJob?.cancel()
        audiobookshelfLoadJob = null
        fadeJob?.cancel()
        cancelCrossfade()
        playerScope.cancel()
        abandonNonExoAudioFocus()
        stopAndReleaseExoPlayer()
        stopAndReleaseVlc()
        stopAndReleaseMidi()
        _audioSessionId.value = C.AUDIO_SESSION_ID_UNSET
    }

internal fun HybridMediaPlayer.cancelCrossfadeExt() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        outgoingCrossfadePlayer?.let { releasePlayerQuietly(it) }
        outgoingCrossfadePlayer = null
    }

internal fun HybridMediaPlayer.releasePlayerQuietlyExt(target: ExoPlayer) {
        runCatching { target.removeListener(exoListener) }
        try {
            runCatching { target.stop() }
            runCatching { target.clearMediaItems() }
        } finally {
            runCatching { target.release() }
        }
    }

