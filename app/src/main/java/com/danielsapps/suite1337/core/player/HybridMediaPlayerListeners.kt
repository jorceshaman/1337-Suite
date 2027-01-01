@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.danielsapps.suite1337.core.player

import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerSeekableMediaDataSource
import com.danielsapps.suite1337.core.explorer.viewer.LoopbackRangeStreamServer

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
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyHeaders
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import com.danielsapps.suite1337.core.radio.RadioIcyMetadataParser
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


internal fun HybridMediaPlayer.createExoListener(): Player.Listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            _state.update {
                it.copy(
                    isPlaying = isPlaying,
                    isEnded = if (isPlaying) false else it.isEnded
                )
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            val player = exoPlayer ?: return
            val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: _state.value.durationMs
            val ended = playbackState == Player.STATE_ENDED
            _state.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    isEnded = ended,
                    durationMs = dur,
                    positionMs = if (ended && dur > 0L) dur else it.positionMs
                )
            }
            if (ended) {
                onTrackEnded?.invoke()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                val player = exoPlayer ?: return
                val idx = player.currentMediaItemIndex
                val uri = mediaItem?.localConfiguration?.uri
                if (uri != null) {
                    _state.update {
                        it.copy(
                            uri = uri,
                            isEnded = false,
                            positionMs = 0L,
                            durationMs = player.duration.takeIf { d -> d > 0L && d != C.TIME_UNSET } ?: 0L
                        )
                    }
                }
                onGaplessTrackTransitioned?.invoke(idx, uri)
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            if (videoSize.width > 0 && videoSize.height > 0) {
                val effWidth = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
                _state.update { it.copy(videoWidth = effWidth, videoHeight = videoSize.height) }
            }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            _audioSessionId.value = audioSessionId
            _state.update { it.copy(audioSessionId = audioSessionId) }
        }

        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            dispatchExoCuesWithDelay(cueGroup.cues)
        }

        override fun onMetadata(metadata: Metadata) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            var id3Title: String? = null
            var id3Artist: String? = null
            var bitrateKbps: Int? = null
            var parsedIcy = null as com.danielsapps.suite1337.core.radio.ParsedIcyTrack?
            for (i in 0 until metadata.length()) {
                when (val entry = metadata.get(i)) {
                    is IcyHeaders -> {
                        if (entry.bitrate > 0) {
                            bitrateKbps = (entry.bitrate / 1000).coerceAtLeast(1)
                        }
                    }
                    is IcyInfo -> {
                        val candidate = entry.title?.takeIf { it.isNotBlank() }?.let {
                            RadioIcyMetadataParser.fromStreamTitle(it, streamUrl = entry.url.orEmpty())
                        } ?: RadioIcyMetadataParser.parseRawIcyBlock(entry.rawMetadata)
                        if (candidate != null) parsedIcy = candidate
                    }
                    is TextInformationFrame -> {
                        when (entry.id) {
                            "TIT2", "TT2" -> id3Title = entry.values.firstOrNull()?.takeIf { it.isNotBlank() }
                            "TPE1", "TP1" -> id3Artist = entry.values.firstOrNull()?.takeIf { it.isNotBlank() }
                        }
                    }
                }
            }
            if (bitrateKbps != null) {
                _state.update { it.copy(liveStreamBitrateKbps = bitrateKbps) }
            }
            val finalTrack = parsedIcy ?: RadioIcyMetadataParser.fromId3Frames(id3Title, id3Artist)
            if (finalTrack != null) {
                _state.update {
                    it.copy(
                        liveStreamTitle = finalTrack.title.ifBlank { finalTrack.rawStreamTitle },
                        liveStreamArtist = finalTrack.artist.takeIf { a -> a.isNotBlank() }
                    )
                }
                onLiveStreamMetadataChanged?.invoke(finalTrack)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            val switched = checkUnsupportedExoTracksAndFallback(tracks)
            if (!switched) {
                updateExoTracks(tracks)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER) return
            val currentState = _state.value
            val currentUri = currentState.uri
            val mapped = MediaErrorMapper.map(error)
            val isNavidromeStream = NavidromeUriCodec.isNavidromeTrackUri(currentUri?.toString())

            if (isNavidromeStream) {
                // Never auto-fallback to LibVLC or auto-retry navidrome-track:// URIs (protects IP lockout breaker).
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = error.cause?.message?.takeIf { m -> m.isNotBlank() } ?: mapped.reason
                    )
                }
                return
            }

            if (currentState.preference == PlayerEnginePreference.AUTO &&
                currentUri != null &&
                fallbackTriggeredForUri != currentUri
            ) {
                fallbackTriggeredForUri = currentUri
                val resumePos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: currentState.positionMs
                val shouldResumePlay = exoPlayer?.playWhenReady ?: currentState.isPlaying
                switchToVlc(
                    uri = currentUri,
                    resumePositionMs = resumePos,
                    autoPlay = shouldResumePlay,
                    autoFallback = true,
                    fallbackReason = appContext.getString(R.string.player_fallback_switched_vlc_reason, mapped.reason)
                )
            } else {
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = mapped.reason
                    )
                }
            }
        }
    }

internal fun HybridMediaPlayer.createVlcEventListener(): VlcMediaPlayer.EventListener = VlcMediaPlayer.EventListener { event ->
        if (isReleased || _state.value.activeEngine != ActivePlayerEngine.LIB_VLC) return@EventListener
        mainHandler.post {
            if (isReleased || _state.value.activeEngine != ActivePlayerEngine.LIB_VLC) return@post
            val player = vlcPlayer ?: return@post
            when (event.type) {
                VlcMediaPlayer.Event.Opening,
                VlcMediaPlayer.Event.Buffering -> {
                    _state.update {
                        it.copy(
                            isBuffering = event.type == VlcMediaPlayer.Event.Opening || event.buffering < 100f
                        )
                    }
                }

                VlcMediaPlayer.Event.Playing -> {
                    if (pendingVlcSeekMs > 0L) {
                        val target = pendingVlcSeekMs
                        pendingVlcSeekMs = 0L
                        runCatching { player.setTime(target) }
                    }
                    runCatching { player.rate = _state.value.playbackSpeed }
                    applyVlcVolumeAndDelays(player)
                    if (!pendingVlcPlay) {
                        runCatching { player.pause() }
                    }
                    val length = player.length.coerceAtLeast(0L)
                    _state.update {
                        it.copy(
                            isPlaying = pendingVlcPlay,
                            isBuffering = false,
                            isEnded = false,
                            durationMs = if (length > 0L) length else it.durationMs,
                            errorMessage = null
                        )
                    }
                    refreshVlcTracks()
                }

                VlcMediaPlayer.Event.Paused -> {
                    _state.update { it.copy(isPlaying = false, isBuffering = false) }
                }

                VlcMediaPlayer.Event.Stopped -> {
                    _state.update { it.copy(isPlaying = false, isBuffering = false) }
                }

                VlcMediaPlayer.Event.EndReached -> {
                    val dur = player.length.coerceAtLeast(_state.value.durationMs)
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            isEnded = true,
                            positionMs = if (dur > 0L) dur else it.positionMs,
                            durationMs = dur
                        )
                    }
                    abandonNonExoAudioFocus()
                    onTrackEnded?.invoke()
                }

                VlcMediaPlayer.Event.TimeChanged -> {
                    val time = event.timeChanged.coerceAtLeast(0L)
                    val length = player.length.coerceAtLeast(0L)
                    _state.update {
                        it.copy(
                            positionMs = time,
                            durationMs = if (length > 0L) length else it.durationMs
                        )
                    }
                }

                VlcMediaPlayer.Event.LengthChanged -> {
                    val length = event.lengthChanged.coerceAtLeast(0L)
                    if (length > 0L) {
                        _state.update { it.copy(durationMs = length) }
                    }
                    refreshVlcTracks()
                }

                VlcMediaPlayer.Event.EncounteredError -> {
                    val currentUri = _state.value.uri
                    val isMidiWithSf2 = MediaFormatRegistry.isMidiExtension(currentExtensionHint) &&
                        !resolveValidSoundFontPath().isNullOrBlank()
                    if (isMidiWithSf2 && currentUri != null && _state.value.preference == PlayerEnginePreference.AUTO) {
                        // Fall back cleanly from LibVLC SoundFont synth to built-in Android Sonivox EAS
                        switchToAndroidMidi(
                            uri = currentUri,
                            resumePositionMs = _state.value.positionMs,
                            autoPlay = pendingVlcPlay
                        )
                    } else {
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                errorMessage = appContext.getString(R.string.player_error_vlc_unplayable)
                            )
                        }
                    }
                }
            }
        }
    }

    internal fun HybridMediaPlayer.checkUnsupportedExoTracksAndFallbackExt(tracks: Tracks): Boolean {
        val currentState = _state.value
        val currentUri = currentState.uri ?: return false
        if (currentState.preference != PlayerEnginePreference.AUTO) return false
        if (fallbackTriggeredForUri == currentUri) return false

        val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }

        val unsupportedVideo = videoGroups.isNotEmpty() && videoGroups.none { it.isSupported }
        val unsupportedAudio = audioGroups.isNotEmpty() && audioGroups.none { it.isSupported }
        val hasStyledSubtitle = textGroups.any { group ->
            (0 until group.length).any { idx ->
                val mime = group.getTrackFormat(idx).sampleMimeType?.lowercase(Locale.US).orEmpty()
                MediaFormatRegistry.LIBVLC_PREFERRED_SUBTITLE_HINTS.any { mime.contains(it) }
            }
        }

        if (!AudioOnlyTrackPolicy.shouldFallbackToVlcForUnsupportedTracks(
                audioOnlyMode = isAudioOnlyModeFlag,
                unsupportedVideo = unsupportedVideo,
                unsupportedAudio = unsupportedAudio,
                hasStyledSubtitle = hasStyledSubtitle
            )
        ) return false

        val missingCodec = buildList {
            if (unsupportedVideo) {
                val codec = videoGroups.firstOrNull()?.getTrackFormat(0)?.sampleMimeType
                    ?: appContext.getString(R.string.player_fallback_video_generic)
                add(appContext.getString(R.string.player_fallback_unsupported_video, codec))
            }
            if (unsupportedAudio) {
                val codec = audioGroups.firstOrNull()?.getTrackFormat(0)?.sampleMimeType
                    ?: appContext.getString(R.string.player_fallback_audio_generic)
                add(appContext.getString(R.string.player_fallback_unsupported_audio, codec))
            }
            if (hasStyledSubtitle) {
                add(appContext.getString(R.string.player_fallback_styled_subs))
            }
        }.joinToString(", ")

        fallbackTriggeredForUri = currentUri
        val resumePos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: currentState.positionMs
        val shouldResumePlay = exoPlayer?.playWhenReady ?: currentState.isPlaying
        switchToVlc(
            uri = currentUri,
            resumePositionMs = resumePos,
            autoPlay = shouldResumePlay,
            autoFallback = true,
            fallbackReason = appContext.getString(R.string.player_fallback_auto_vlc_tracks, missingCodec)
        )
        return true
    }

