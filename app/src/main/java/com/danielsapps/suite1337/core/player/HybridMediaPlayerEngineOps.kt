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
import androidx.media3.datasource.DefaultHttpDataSource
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

internal fun HybridMediaPlayer.resolveValidSoundFontPathExt(): String? {
        val path = soundFontPathProvider()?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path)
        return if (file.exists() && file.canRead() && file.length() > 64L) path else null
    }

internal fun HybridMediaPlayer.requestNonExoAudioFocusExt() {
        val am = audioManager ?: return
        val req = nonExoAudioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AndroidAudioAttributes.Builder()
                    .setUsage(AndroidAudioAttributes.USAGE_MEDIA)
                    .setContentType(AndroidAudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(nonExoFocusChangeListener, mainHandler)
            .build()
            .also { nonExoAudioFocusRequest = it }
        runCatching { am.requestAudioFocus(req) }
    }

internal fun HybridMediaPlayer.abandonNonExoAudioFocusExt() {
        val am = audioManager ?: return
        nonExoAudioFocusRequest?.let { req ->
            runCatching { am.abandonAudioFocusRequest(req) }
        }
    }

internal fun HybridMediaPlayer.switchToExoPlayerExt(uri: Uri, resumePositionMs: Long, autoPlay: Boolean) {
        releaseVlcEnginePreservingSurface()
        stopAndReleaseMidi()
        abandonNonExoAudioFocus()

        if (exoPlayer != null && currentExoRadioLoadControlMode != currentRadioStreamMode) {
            releaseExoEnginePreservingSurface()
        }
        val player = ensureExoPlayer()
        if (!isAudioOnlyModeFlag) {
            attachedExoView?.player = player
            attachedExoTextureView?.let { runCatching { player.setVideoTextureView(it) } }
        } else {
            player.clearVideoSurface()
        }
        val sessionId = player.audioSessionId
        _audioSessionId.value = sessionId
        _state.update {
            it.copy(
                activeEngine = ActivePlayerEngine.EXO_PLAYER,
                audioSessionId = sessionId,
                isBuffering = true,
                isEnded = false,
                errorMessage = null
            )
        }
        val parsedRemote = RemoteStreamUri.parse(uri.toString())
        val registeredAuth = ImmichMedia3StreamFactory.lookupAuthForUri(uri)
        val effectiveHeaders = currentHttpHeaders.ifEmpty { registeredAuth?.second.orEmpty() }
        val isHttpStream = uri.scheme.equals("http", ignoreCase = true) ||
            uri.scheme.equals("https", ignoreCase = true)
        val isRtspStream = uri.scheme.equals("rtsp", ignoreCase = true) ||
            uri.scheme.equals("rtsps", ignoreCase = true)
        val explorerMr = mountRegistryProvider?.invoke()
        if (explorerMr != null && ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(uri.toString())) {
            val dsFactory = ExplorerSeekableMediaDataSource.Factory { u ->
                ExplorerSeekableMediaDataSource.openFromMountRegistry(explorerMr, u)
            }
            val src = DefaultMediaSourceFactory(dsFactory).createMediaSource(MediaItem.fromUri(uri))
            player.setMediaSource(src)
        } else if (isRtspStream) {
            val isTls = uri.scheme.equals("rtsps", ignoreCase = true)
            val rtspFactory = RtspMediaSource.Factory().apply {
                setForceUseRtpTcp(isTls)
                if (isTls) {
                    setSocketFactory(javax.net.ssl.SSLSocketFactory.getDefault())
                }
            }
            player.setMediaSource(rtspFactory.createMediaSource(MediaItem.fromUri(uri)))
        } else if (parsedRemote != null) {
            val sessionManager = RemoteStreamResolverRegistry.resolveSessionManager(parsedRemote.mountId)
            if (sessionManager != null) {
                val mediaSource = RemoteStreamingMediaSourceFactory.build(
                    context = appContext,
                    sessionManager = sessionManager
                ).createMediaSource(MediaItem.fromUri(uri))
                player.setMediaSource(mediaSource)
            } else {
                player.setMediaItem(MediaItem.fromUri(uri))
            }
        } else if (currentRadioStreamMode && isHttpStream) {
            val radioUa = radioUserAgentProvider?.invoke()?.takeIf { it.isNotBlank() }
                ?: "1337Suite (Android)"
            val radioHeaders = buildMap<String, String> {
                put("Icy-MetaData", "1")
                putAll(effectiveHeaders)
            }
            val httpFactory = DefaultHttpDataSource.Factory()
                .setUserAgent(radioUa)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(8_000)
                .setReadTimeoutMs(12_000)
                .setDefaultRequestProperties(radioHeaders)
                .apply {
                    radioDataUsageTrackerProvider?.invoke()?.asMedia3TransferListener()?.let {
                        setTransferListener(it)
                    }
                }
            val radioSource = DefaultMediaSourceFactory(httpFactory)
                .createMediaSource(MediaItem.fromUri(uri))
            player.setMediaSource(radioSource)
        } else if (isHttpStream && effectiveHeaders.isNotEmpty()) {
            val allowedAuthority = registeredAuth?.first ?: uri.authority.orEmpty()
            val mediaSource = ImmichMedia3StreamFactory.buildMediaSourceFactory(
                context = appContext,
                uri = uri,
                headers = effectiveHeaders,
                allowedAuthority = allowedAuthority
            ).createMediaSource(MediaItem.fromUri(uri))
            player.setMediaSource(mediaSource)
        } else {
            player.setMediaItem(MediaItem.fromUri(uri))
        }
        player.setPlaybackSpeed(_state.value.playbackSpeed)
        player.prepare()
        if (resumePositionMs > 0L) {
            player.seekTo(resumePositionMs)
        }
        player.playWhenReady = autoPlay
    }

internal fun HybridMediaPlayer.switchToAndroidMidiExt(uri: Uri, resumePositionMs: Long, autoPlay: Boolean) {
        releaseExoEnginePreservingSurface()
        releaseVlcEnginePreservingSurface()
        stopAndReleaseMidi()

        _audioSessionId.value = C.AUDIO_SESSION_ID_UNSET
        _state.update {
            it.copy(
                activeEngine = ActivePlayerEngine.ANDROID_MIDI,
                audioSessionId = C.AUDIO_SESSION_ID_UNSET,
                didAutoFallback = true,
                fallbackReason = appContext.getString(R.string.player_fallback_android_midi),
                isBuffering = true,
                isEnded = false,
                errorMessage = null,
                audioTracks = emptyList(),
                subtitleTracks = emptyList()
            )
        }

        val mp = AndroidMediaPlayer()
        midiPlayer = mp
        midiPrepared = false

        try {
            mp.setAudioAttributes(
                AndroidAudioAttributes.Builder()
                    .setUsage(AndroidAudioAttributes.USAGE_MEDIA)
                    .setContentType(AndroidAudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            mp.setOnPreparedListener { preparedPlayer ->
                if (isReleased || midiPlayer !== preparedPlayer) return@setOnPreparedListener
                midiPrepared = true
                val midiSession = runCatching { preparedPlayer.audioSessionId }.getOrDefault(C.AUDIO_SESSION_ID_UNSET)
                _audioSessionId.value = midiSession
                if (resumePositionMs > 0L) {
                    runCatching { preparedPlayer.seekTo(resumePositionMs.toInt()) }
                }
                if (autoPlay) {
                    requestNonExoAudioFocus()
                    runCatching { preparedPlayer.start() }
                }
                val dur = runCatching { preparedPlayer.duration.toLong().coerceAtLeast(0L) }.getOrDefault(0L)
                _state.update {
                    it.copy(
                        audioSessionId = midiSession,
                        isBuffering = false,
                        isPlaying = autoPlay && preparedPlayer.isPlaying,
                        durationMs = dur,
                        errorMessage = null
                    )
                }
            }
            mp.setOnCompletionListener {
                abandonNonExoAudioFocus()
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        isEnded = true,
                        positionMs = it.durationMs.takeIf { d -> d > 0L } ?: it.positionMs
                    )
                }
                onTrackEnded?.invoke()
            }
            mp.setOnErrorListener { _, _, _ ->
                if (!isReleased && _state.value.preference == PlayerEnginePreference.AUTO) {
                    stopAndReleaseMidi()
                    switchToVlc(
                        uri = uri,
                        resumePositionMs = resumePositionMs,
                        autoPlay = autoPlay,
                        autoFallback = true,
                        fallbackReason = appContext.getString(R.string.player_fallback_midi_error_vlc),
                        soundFontPath = resolveValidSoundFontPath()
                    )
                } else {
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            isBuffering = false,
                            errorMessage = appContext.getString(R.string.player_error_midi_unplayable)
                        )
                    }
                }
                true
            }
            mp.setDataSource(appContext, uri)
            mp.prepareAsync()
        } catch (t: Throwable) {
            stopAndReleaseMidi()
            switchToVlc(
                uri = uri,
                resumePositionMs = resumePositionMs,
                autoPlay = autoPlay,
                autoFallback = true,
                fallbackReason = appContext.getString(
                    R.string.player_fallback_switched_vlc_reason,
                    t.localizedMessage ?: appContext.getString(R.string.player_fallback_midi_unavailable)
                ),
                soundFontPath = resolveValidSoundFontPath()
            )
        }
    }

internal fun HybridMediaPlayer.switchToVlcExt(uri: Uri, resumePositionMs: Long, autoPlay: Boolean, autoFallback: Boolean, fallbackReason: String?, soundFontPath: String?) {
        releaseExoEnginePreservingSurface()
        stopAndReleaseMidi()

        val player = ensureVlcPlayer()
        if (!isAudioOnlyModeFlag) {
            val tex = attachedVlcTextureView
            if (tex != null) {
                bindVlcToTextureView(player, tex)
            } else {
                attachedVlcLayout?.let { layout ->
                    runCatching {
                        player.detachViews()
                        player.attachViews(layout, null, true, true)
                        applyVlcScaleMode(player, _state.value.videoScaleMode)
                    }
                }
            }
        }

        pendingVlcSeekMs = resumePositionMs.coerceAtLeast(0L)
        pendingVlcPlay = autoPlay
        if (autoPlay) {
            requestNonExoAudioFocus()
        }

        _audioSessionId.value = C.AUDIO_SESSION_ID_UNSET
        _state.update {
            it.copy(
                activeEngine = ActivePlayerEngine.LIB_VLC,
                audioSessionId = C.AUDIO_SESSION_ID_UNSET,
                didAutoFallback = autoFallback,
                fallbackReason = fallbackReason,
                isBuffering = true,
                isEnded = false,
                errorMessage = null,
                audioTracks = emptyList(),
                subtitleTracks = emptyList()
            )
        }

        try {
            // Stop LibVLC playback before closing any active ParcelFileDescriptor so native
            // demuxer threads cannot read from a closed or recycled file descriptor.
            runCatching { player.stop() }
            closeActiveVlcPfd()
            val vlc = libVlc ?: error("LibVLC failed to initialize")
            val media = createVlcMedia(vlc, uri)
            try {
                media.setHWDecoderEnabled(!isAudioOnlyModeFlag, false)
                AudioOnlyTrackPolicy.computeVlcMediaOptions(isAudioOnlyModeFlag, soundFontPath).forEach { opt ->
                    media.addOption(opt)
                }
                player.media = media
            } finally {
                runCatching { media.release() }
            }
            player.play()
        } catch (t: Throwable) {
            runCatching { player.stop() }
            closeActiveVlcPfd()
            val mapped = MediaErrorMapper.map(t)
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = mapped.reason
                )
            }
        }
    }

internal fun HybridMediaPlayer.createVlcMediaExt(vlc: LibVLC, uri: Uri): Media {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return Media(vlc, uri.path!!)
        }
        val explorerMrVlc = mountRegistryProvider?.invoke()
        if (explorerMrVlc != null && ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(uri.toString())) {
            val server = ensureLoopbackServer()
            val reg = server.registerStream(
                fileName = uri.lastPathSegment ?: "stream.bin",
                mimeType = "video/mp4",
                openHandle = { ExplorerSeekableMediaDataSource.openFromMountRegistry(explorerMrVlc, uri.toString()) }
            )
            activeLoopbackToken = reg.token
            return Media(vlc, Uri.parse(reg.url))
        }
        if (RemoteStreamUri.isRemoteUriString(uri.toString())) {
            val proxyPfd = RemoteStreamResolverRegistry.openSeekableProxyPfd(appContext, uri)
                ?: throw FileNotFoundException("Unable to open seekable remote stream for LibVLC: $uri")
            activeVlcPfd = proxyPfd
            return Media(vlc, proxyPfd.fileDescriptor)
        }
        if (uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) {
            return Media(vlc, uri)
        }
        val pfd = appContext.contentResolver.openFileDescriptor(uri, "r")
            ?: throw FileNotFoundException("Unable to open media URI for LibVLC playback: $uri")
        activeVlcPfd = pfd
        return Media(vlc, pfd.fileDescriptor)
    }

internal fun HybridMediaPlayer.buildExoPlayerInstanceExt(): ExoPlayer {
        val attrs = Media3AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val processors = buildList {
            if (peqAndBs2bProcessor != null) add(peqAndBs2bProcessor)
            if (channelProcessor != null) add(channelProcessor)
            if (fftSpectrumTap != null) add(TeeAudioProcessor(fftSpectrumTap))
        }.toTypedArray()
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(processors)
                    .build()
            }

            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>
            ) {
                out.add(
                    SuiteSynthAudioRenderer(
                        context = context,
                        eventHandler = eventHandler,
                        eventListener = eventListener,
                        audioSink = audioSink,
                        soundFontPathProvider = ::resolveValidSoundFontPath
                    )
                )
                super.buildAudioRenderers(
                    context,
                    extensionRendererMode,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    audioSink,
                    eventHandler,
                    eventListener,
                    out
                )
            }
        }
        val defaultExtractors = DefaultExtractorsFactory()
        val extractorsFactory = object : ExtractorsFactory {
            override fun createExtractors(): Array<androidx.media3.extractor.Extractor> =
                defaultExtractors.createExtractors()

            override fun createExtractors(
                uri: Uri,
                responseHeaders: Map<String, List<String>>
            ): Array<androidx.media3.extractor.Extractor> {
                val base = defaultExtractors.createExtractors(uri, responseHeaders)
                val ext = HybridExtractorsPolicy.extractExtension(uri.toString(), currentExtensionHint)
                val contentType = responseHeaders.entries
                    .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                    ?.value?.firstOrNull()
                return when (HybridExtractorsPolicy.selectMode(ext, contentType)) {
                    HybridExtractorsPolicy.Mode.STANDARD_ONLY -> base
                    HybridExtractorsPolicy.Mode.SYNTH_FIRST -> arrayOf(
                        SuiteSynthExtractor(appContext, ::resolveValidSoundFontPath),
                        *base
                    )
                    HybridExtractorsPolicy.Mode.STANDARD_THEN_SYNTH -> arrayOf(
                        *base,
                        SuiteSynthExtractor(appContext, ::resolveValidSoundFontPath)
                    )
                }
            }
        }
        val builder = ExoPlayer.Builder(appContext, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(appContext, extractorsFactory))
        val maxBufferMs: Int
        val minBufferMs: Int
        val playbackBufferMs: Int
        val rebufferMs: Int
        val backBufferMs: Int
        if (currentRadioStreamMode) {
            // Fast 750ms-1000ms live radio playback watermark with zero back-buffer bloat.
            minBufferMs = 3_000
            maxBufferMs = 20_000
            playbackBufferMs = 750
            rebufferMs = 1_000
            backBufferMs = 0
        } else {
            maxBufferMs = streamReadAheadBufferSecProvider().coerceIn(10, 180) * 1000
            minBufferMs = minOf(15_000, maxBufferMs)
            playbackBufferMs = 1_500
            rebufferMs = 3_000
            backBufferMs = if (ephemeralExplorerMode) 0 else 15_000
        }
        currentExoRadioLoadControlMode = currentRadioStreamMode
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(minBufferMs, maxBufferMs, playbackBufferMs, rebufferMs)
            .setBackBuffer(backBufferMs, false)
            .build()
        return builder
            .setLoadControl(loadControl)
            .setAudioAttributes(attrs, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { created ->
                val flags = AudioOnlyTrackPolicy.computeExoTrackTypesDisabled(isAudioOnlyModeFlag)
                if (flags.disableVideo || flags.disableText) {
                    created.trackSelectionParameters = created.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, flags.disableVideo)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, flags.disableText)
                        .build()
                }
            }
    }

internal fun HybridMediaPlayer.setAudioOnlyModeExt(enabled: Boolean) {
        if (isReleased) return
        val changed = isAudioOnlyModeFlag != enabled
        isAudioOnlyModeFlag = enabled
        val flags = AudioOnlyTrackPolicy.computeExoTrackTypesDisabled(enabled)
        exoPlayer?.let { exo ->
            exo.trackSelectionParameters = exo.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, flags.disableVideo)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, flags.disableText)
                .build()
            if (enabled) {
                runCatching { exo.clearVideoSurface() }
                attachedExoView?.player = null
                attachedExoTextureView?.let { runCatching { exo.clearVideoTextureView(it) } }
                attachedExoSubtitleView?.setCues(emptyList())
            } else {
                attachedExoView?.player = exo
                attachedExoTextureView?.let { runCatching { exo.setVideoTextureView(it) } }
                attachedExoSubtitleView?.setCues(exo.currentCues.cues)
            }
        }
        if (changed && _state.value.activeEngine == ActivePlayerEngine.LIB_VLC) {
            val activeUri = _state.value.uri
            if (enabled) {
                runCatching { vlcPlayer?.vlcVout?.detachViews() }
                runCatching { vlcPlayer?.detachViews() }
            }
            if (activeUri != null) {
                val exactPosMs = currentPositionMs().coerceAtLeast(0L)
                val wasPlaying = _state.value.isPlaying
                switchToVlc(
                    uri = activeUri,
                    resumePositionMs = exactPosMs,
                    autoPlay = wasPlaying,
                    autoFallback = _state.value.didAutoFallback,
                    fallbackReason = _state.value.fallbackReason,
                    soundFontPath = resolveValidSoundFontPath()
                )
            }
        }
    }

internal fun HybridMediaPlayer.setSkipSilenceEnabledExt(enabled: Boolean) {
        skipSilenceEnabled = enabled
        runCatching { exoPlayer?.skipSilenceEnabled = enabled }
    }

internal fun HybridMediaPlayer.ensureExoPlayerExt(): ExoPlayer {
        exoPlayer?.let { return it }
        return buildExoPlayerInstance().apply {
            addListener(exoListener)
            skipSilenceEnabled = this.skipSilenceEnabled
            exoPlayer = this
            _audioSessionId.value = audioSessionId
        }
    }

internal fun HybridMediaPlayer.ensureVlcPlayerExt(): VlcMediaPlayer {
        vlcPlayer?.let { return it }
        val netCachingMs = (streamReadAheadBufferSecProvider().coerceIn(10, 180) * 1000).coerceAtMost(10_000)
        val options = arrayListOf(
            "--no-drop-late-frames",
            "--no-skip-frames",
            "--avcodec-fast",
            "--file-caching=600",
            "--network-caching=$netCachingMs"
        )
        val vlc = LibVLC(appContext, options)
        libVlc = vlc
        return VlcMediaPlayer(vlc).apply {
            setEventListener(vlcEventListener)
            vlcPlayer = this
        }
    }

internal fun HybridMediaPlayer.stopVlcPlaybackOnlyExt() {
        runCatching {
            vlcPlayer?.stop()
            vlcPlayer?.detachViews()
        }
        closeActiveVlcPfd()
    }

internal fun HybridMediaPlayer.stopAndReleaseMidiExt() {
        midiPrepared = false
        midiPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
        midiPlayer = null
    }

internal fun HybridMediaPlayer.releaseExoEnginePreservingSurfaceExt() {
        cancelCrossfade()
        attachedExoView?.player = null
        attachedExoTextureView?.let { runCatching { exoPlayer?.clearVideoTextureView(it) } }
        attachedExoSubtitleView?.setCues(emptyList())
        exoPlayer?.let { player ->
            releasePlayerQuietly(player)
        }
        exoPlayer = null
    }

internal fun HybridMediaPlayer.releaseVlcEnginePreservingSurfaceExt() {
        vlcPlayer?.let { player ->
            runCatching { player.setEventListener(null) }
            try {
                runCatching { player.stop() }
                runCatching { player.vlcVout.detachViews() }
                runCatching { player.detachViews() }
            } finally {
                runCatching { player.release() }
            }
        }
        vlcPlayer = null
        closeActiveVlcPfd()
        libVlc?.let { vlc ->
            runCatching { vlc.release() }
        }
        libVlc = null
    }

internal fun HybridMediaPlayer.stopAndReleaseExoPlayerExt() {
        attachedExoView?.player = null
        attachedExoView = null
        attachedExoTextureView?.let { runCatching { exoPlayer?.clearVideoTextureView(it) } }
        attachedExoTextureView = null
        attachedExoSubtitleView?.setCues(emptyList())
        attachedExoSubtitleView = null
        releaseExoEnginePreservingSurface()
    }

internal fun HybridMediaPlayer.stopAndReleaseVlcExt() {
        detachCurrentVlcTextureViewOnly()
        attachedVlcLayout = null
        releaseVlcEnginePreservingSurface()
    }

internal fun HybridMediaPlayer.closeActiveVlcPfdExt() {
        revokeActiveLoopbackToken()
        runCatching { activeVlcPfd?.close() }
        activeVlcPfd = null
    }

internal fun HybridMediaPlayer.updateExoTracksExt(tracks: Tracks) {
        val audio = mutableListOf<PlayerTrackOption>()
        val subs = mutableListOf<PlayerTrackOption>()
        tracks.groups.forEachIndexed { groupIndex, group ->
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (trackIndex in 0 until group.length) {
                        val format = group.getTrackFormat(trackIndex)
                        val lang = format.language?.takeIf { it.isNotBlank() && it != "und" }
                        val baseLabel = buildString {
                            append(format.label ?: appContext.getString(R.string.player_track_audio_numbered, audio.size + 1))
                            if (lang != null) append(" ($lang)")
                        }
                        val label = if (format.channelCount > 0) {
                            appContext.getString(R.string.player_track_with_channels, baseLabel, format.channelCount)
                        } else {
                            baseLabel
                        }
                        audio.add(
                            PlayerTrackOption(
                                id = "exo_a_${groupIndex}_$trackIndex",
                                label = label,
                                language = lang,
                                isSelected = group.isTrackSelected(trackIndex),
                                exoGroupIndex = groupIndex,
                                exoTrackIndex = trackIndex
                            )
                        )
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (trackIndex in 0 until group.length) {
                        val format = group.getTrackFormat(trackIndex)
                        val lang = format.language?.takeIf { it.isNotBlank() && it != "und" }
                        val label = buildString {
                            append(format.label ?: appContext.getString(R.string.player_track_subtitle_numbered, subs.size + 1))
                            if (lang != null) append(" ($lang)")
                        }
                        subs.add(
                            PlayerTrackOption(
                                id = "exo_s_${groupIndex}_$trackIndex",
                                label = label,
                                language = lang,
                                isSelected = group.isTrackSelected(trackIndex),
                                exoGroupIndex = groupIndex,
                                exoTrackIndex = trackIndex
                            )
                        )
                    }
                }
            }
        }
        _state.update { it.copy(audioTracks = audio, subtitleTracks = subs) }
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

