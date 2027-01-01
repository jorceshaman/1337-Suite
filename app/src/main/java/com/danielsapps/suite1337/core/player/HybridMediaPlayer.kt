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
import com.danielsapps.suite1337.core.radio.ParsedIcyTrack
import com.danielsapps.suite1337.core.radio.RadioDataUsageTracker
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

enum class PlayerEnginePreference(@param:StringRes @get:StringRes val labelRes: Int) {
    AUTO(R.string.player_engine_auto),
    EXO_PLAYER(R.string.player_engine_exo),
    LIB_VLC(R.string.player_engine_vlc)
}

enum class ActivePlayerEngine(@param:StringRes @get:StringRes val labelRes: Int) {
    EXO_PLAYER(R.string.player_active_exo),
    LIB_VLC(R.string.player_active_libvlc),
    ANDROID_MIDI(R.string.player_active_midi)
}

enum class VideoScaleMode(@param:StringRes @get:StringRes val labelRes: Int) {
    BEST_FIT(R.string.player_scale_best_fit),
    FIT(R.string.player_scale_fit),
    ZOOM_TO_FILL(R.string.player_scale_zoom_fill),
    STRETCH(R.string.player_scale_stretch),
    RATIO_16_9(R.string.player_scale_16_9),
    RATIO_4_3(R.string.player_scale_4_3),
    ORIGINAL_1_1(R.string.player_scale_original_1_1);

    fun nextMode(): VideoScaleMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

/**
 * LibVLC can only apply [setTime] once media is playing/parsed (length > 0). Before that, the seek
 * target must be stored and applied on the first Playing event; afterwards it must be applied
 * immediately and never replayed on later Playing events (pause -> resume).
 */
internal fun shouldSeekVlcImmediately(playerPresent: Boolean, lengthMs: Long): Boolean =
    playerPresent && lengthMs > 0L

data class PlayerTrackOption(
    val id: String,
    val label: String,
    val language: String? = null,
    val isSelected: Boolean = false,
    val vlcTrackId: Int? = null,
    val exoGroupIndex: Int? = null,
    val exoTrackIndex: Int? = null
)

data class HybridPlayerState(
    val uri: Uri? = null,
    val preference: PlayerEnginePreference = PlayerEnginePreference.AUTO,
    val activeEngine: ActivePlayerEngine = ActivePlayerEngine.EXO_PLAYER,
    val didAutoFallback: Boolean = false,
    val fallbackReason: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isEnded: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val pitchSemitones: Float = 0f,
    val tune432Hz: Boolean = false,
    val isMuted: Boolean = false,
    val videoScaleMode: VideoScaleMode = VideoScaleMode.FIT,
    val audioDelayMs: Long = 0L,
    val subtitleDelayMs: Long = 0L,
    val vlcVolumePercent: Int = 100,
    val audioSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE,
    val audioTracks: List<PlayerTrackOption> = emptyList(),
    val subtitleTracks: List<PlayerTrackOption> = emptyList(),
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val liveStreamTitle: String? = null,
    val liveStreamArtist: String? = null,
    val liveStreamBitrateKbps: Int? = null,
    val errorMessage: String? = null
)

/**
 * Offline universal hybrid playback controller routed through [MediaFormatRegistry] and
 * [DeviceCodecCapabilityChecker]:
 * - **Primary Engine (`Media3 ExoPlayer`):** Hardware-accelerated H.264, H.265/HEVC (8/10-bit),
 *   AV1, Android 16+ APV, VP8/VP9, AAC/HE-AAC/xHE-AAC, Opus, FLAC, MP3, Vorbis, AC-3/E-AC-3,
 *   and PCM/WAV inside MP4, MKV, WebM, MOV, MPEG-TS, and Ogg. Configured with
 *   `AudioAttributes(USAGE_MEDIA, AUDIO_CONTENT_TYPE_MOVIE)` and `handleAudioFocus = true`.
 * - **Automatic `LibVLC 3.6.3` Fallback:** Immediately hands off unsupported containers/codecs
 *   (`.avi`, `.vob`, `.flv`, `.wmv`/`.asf`, `.rmvb`, `.mxf`, MPEG-2, VC-1, Theora, DTS/DTS-HD,
 *   TrueHD, ALAC, WMA, AIFF, or any track reported unsupported by ExoPlayer `onTracksChanged` /
 *   `onPlayerError`) without user intervention.
 * - **Keygen Trackers & MIDI:** Routes tracker modules (`.xm`, `.it`, `.s3m`, `.mod`, `.mptm`,
 *   `.med`, `.669`, `.mtm`, `.okt`, `.far`, `.umx`) through `LibVLC` (`libmodplug`), and MIDI
 *   files (`.mid`, `.midi`, `.xmf`, `.mxmf`, `.rtttl`) through Android's native `MediaPlayer`
 *   (Sonivox EAS) — or `LibVLC` with `:soundfont=<path>` when the user configures an optional
 *   `.sf2` SoundFont in Settings → Playback.
 */
@OptIn(UnstableApi::class)
class HybridMediaPlayer(
    context: Context,
    internal val soundFontPathProvider: () -> String? = { null },
    initialEnginePreference: PlayerEnginePreference = PlayerEnginePreference.AUTO,
    internal val fftSpectrumTap: LazyFftSpectrumTap? = null,
    internal val channelProcessor: ChannelBalanceAndGainAudioProcessor? = null,
    internal val peqAndBs2bProcessor: ParametricEqAndBs2bAudioProcessor? = null,
    internal val streamReadAheadBufferSecProvider: () -> Int = { 30 },
    internal val navidromeStreamFactoryProvider: (() -> NavidromeMedia3StreamFactory?)? = null,
    internal val jellyfinStreamFactoryProvider: (() -> JellyfinMedia3StreamFactory?)? = null,
    internal val audiobookshelfStreamFactoryProvider: (() -> AudiobookshelfMedia3StreamFactory?)? = null,
    internal val radioDataUsageTrackerProvider: (() -> RadioDataUsageTracker?)? = null,
    internal val radioUserAgentProvider: (() -> String)? = null,
    audioOnlyMode: Boolean = false,
    initialMountRegistryProvider: (() -> MountRegistry?)? = null
) {
    internal var isAudioOnlyModeFlag: Boolean = audioOnlyMode
    val isAudioOnlyMode: Boolean get() = isAudioOnlyModeFlag

    internal val appContext = context.applicationContext
    internal val mainHandler = Handler(Looper.getMainLooper())
    internal val playerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    internal val _state = MutableStateFlow(HybridPlayerState(preference = initialEnginePreference))
    val state: StateFlow<HybridPlayerState> = _state.asStateFlow()

    internal val _audioSessionId = MutableStateFlow(C.AUDIO_SESSION_ID_UNSET)
    val audioSessionId: StateFlow<Int> = _audioSessionId.asStateFlow()

    var onTrackEnded: (() -> Unit)? = null
    var onGaplessTrackTransitioned: ((Int, Uri?) -> Unit)? = null
    var onJellyfinPlanResolved: ((JellyfinPlaybackPlan?) -> Unit)? = null
    var onLiveStreamMetadataChanged: ((ParsedIcyTrack) -> Unit)? = null

    internal var exoPlayer: ExoPlayer? = null
    internal var outgoingCrossfadePlayer: ExoPlayer? = null
    internal var crossfadeJob: Job? = null
    internal var fadeJob: Job? = null
    internal var navidromeLoadJob: Job? = null
    internal var jellyfinLoadJob: Job? = null
    internal var audiobookshelfLoadJob: Job? = null
    internal var skipSilenceEnabled: Boolean = false
    internal var activeNavidromePlan: NavidromePlaybackPlan.RemoteStream? = null
    internal var activeJellyfinPlan: JellyfinPlaybackPlan? = null
    internal var activeTranscodeBaseOffsetMs: Long = 0L
    internal var activeTranscodeTotalDurationMs: Long = 0L
    internal var attachedExoView: PlayerView? = null
    internal var attachedExoTextureView: android.view.TextureView? = null
    internal var attachedExoSubtitleView: androidx.media3.ui.SubtitleView? = null
    internal val effectiveChannelProcessor: ChannelBalanceAndGainAudioProcessor =
        channelProcessor ?: ChannelBalanceAndGainAudioProcessor().apply { softLimiterEnabled = false }
    internal var liveLevelerConfig: com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig =
        com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig()
    internal var vlcVolumePercent: Int = 100
    internal var pendingSubtitleCueRunnable: Runnable? = null

    internal var libVlc: LibVLC? = null
    internal var vlcPlayer: VlcMediaPlayer? = null
    internal var attachedVlcLayout: VLCVideoLayout? = null
    internal var attachedVlcTextureView: android.view.TextureView? = null
    internal var vlcTextureLayoutListener: android.view.View.OnLayoutChangeListener? = null
    internal var activeVlcPfd: ParcelFileDescriptor? = null

    internal var midiPlayer: AndroidMediaPlayer? = null
    internal var midiPrepared: Boolean = false

    internal var currentExtensionHint: String? = null
    internal var currentVideoMimes: List<String> = emptyList()
    internal var currentAudioMimes: List<String> = emptyList()
    internal var currentSubtitleMimes: List<String> = emptyList()
    internal var currentHttpHeaders: Map<String, String> = emptyMap()
    internal var currentRadioStreamMode: Boolean = false
    internal var currentExoRadioLoadControlMode: Boolean = false
    internal var stoppedRadioResumeUri: Uri? = null
    internal var stoppedRadioResumeExtension: String? = null
    internal var stoppedRadioResumeHeaders: Map<String, String> = emptyMap()
    internal var pendingVlcSeekMs: Long = 0L
    internal var pendingVlcPlay: Boolean = false
    internal var fallbackTriggeredForUri: Uri? = null
    internal var isReleased: Boolean = false

    // AudioFocus request for non-ExoPlayer engines (LibVLC & Android MIDI)
    internal var nonExoAudioFocusRequest: AudioFocusRequest? = null
    internal val nonExoFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (_state.value.activeEngine != ActivePlayerEngine.EXO_PLAYER && _state.value.isPlaying) {
                    pause()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!_state.value.isMuted) {
                    if (_state.value.activeEngine == ActivePlayerEngine.LIB_VLC) {
                        runCatching { vlcPlayer?.volume = 35 }
                    } else if (_state.value.activeEngine == ActivePlayerEngine.ANDROID_MIDI) {
                        runCatching { midiPlayer?.setVolume(0.35f, 0.35f) }
                    }
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (!_state.value.isMuted) {
                    if (_state.value.activeEngine == ActivePlayerEngine.LIB_VLC) {
                        runCatching { vlcPlayer?.volume = vlcVolumePercent.coerceIn(0, 200) }
                    } else if (_state.value.activeEngine == ActivePlayerEngine.ANDROID_MIDI) {
                        runCatching { midiPlayer?.setVolume(1.0f, 1.0f) }
                    }
                }
            }
        }
    }

    internal val exoListener: Player.Listener = createExoListener()
    internal val vlcEventListener: VlcMediaPlayer.EventListener = createVlcEventListener()
    internal fun checkUnsupportedExoTracksAndFallback(tracks: Tracks): Boolean = checkUnsupportedExoTracksAndFallbackExt(tracks)


    fun load(
        uri: Uri,
        extensionHint: String? = null,
        videoMimeTypes: List<String> = emptyList(),
        audioMimeTypes: List<String> = emptyList(),
        subtitleMimeTypes: List<String> = emptyList(),
        startPositionMs: Long = 0L,
        autoPlay: Boolean = false,
        httpHeaders: Map<String, String> = emptyMap(),
        radioStreamMode: Boolean = false
    ) = runOnMainImmediateOrLaunch {
        loadOnMain(
            uri = uri,
            extensionHint = extensionHint,
            videoMimeTypes = videoMimeTypes,
            audioMimeTypes = audioMimeTypes,
            subtitleMimeTypes = subtitleMimeTypes,
            startPositionMs = startPositionMs,
            autoPlay = autoPlay,
            httpHeaders = httpHeaders,
            radioStreamMode = radioStreamMode
        )
    }

    private fun loadOnMain(
        uri: Uri,
        extensionHint: String? = null,
        videoMimeTypes: List<String> = emptyList(),
        audioMimeTypes: List<String> = emptyList(),
        subtitleMimeTypes: List<String> = emptyList(),
        startPositionMs: Long = 0L,
        autoPlay: Boolean = false,
        httpHeaders: Map<String, String> = emptyMap(),
        radioStreamMode: Boolean = false
    ) {
        if (isReleased) return
        currentRadioStreamMode = radioStreamMode
        if (!radioStreamMode) {
            stoppedRadioResumeUri = null
            stoppedRadioResumeExtension = null
            stoppedRadioResumeHeaders = emptyMap()
        }
        navidromeLoadJob?.cancel()
        navidromeLoadJob = null
        jellyfinLoadJob?.cancel()
        jellyfinLoadJob = null
        audiobookshelfLoadJob?.cancel()
        audiobookshelfLoadJob = null
        activeNavidromePlan = null
        activeJellyfinPlan = null
        onJellyfinPlanResolved?.invoke(null)
        activeTranscodeBaseOffsetMs = 0L
        activeTranscodeTotalDurationMs = 0L
        currentExtensionHint = extensionHint ?: uri.lastPathSegment?.substringAfterLast('.', "")
        currentVideoMimes = videoMimeTypes
        currentAudioMimes = audioMimeTypes
        currentSubtitleMimes = subtitleMimeTypes
        currentHttpHeaders = httpHeaders
        fallbackTriggeredForUri = null

        val pref = _state.value.preference
        if (JellyfinUriCodec.isJellyfinVideoUri(uri.toString())) {
            val jfFactory = jellyfinStreamFactoryProvider?.invoke()
            if (jfFactory != null) {
                loadJellyfinInternal(
                    uri = uri,
                    factory = jfFactory,
                    startPositionMs = startPositionMs,
                    autoPlay = autoPlay
                )
                return
            }
        }
        if (AudiobookshelfUriCodec.isAudiobookshelfAudioUri(uri.toString())) {
            val factory = audiobookshelfStreamFactoryProvider?.invoke()
            if (factory != null) {
                audiobookshelfLoadJob?.cancel()
                _state.update {
                    it.copy(
                        uri = uri,
                        positionMs = startPositionMs.coerceAtLeast(0L),
                        durationMs = 0L,
                        isBuffering = true,
                        isEnded = false,
                        audioTracks = emptyList(),
                        subtitleTracks = emptyList(),
                        errorMessage = null,
                        didAutoFallback = false,
                        fallbackReason = null
                    )
                }
                audiobookshelfLoadJob = playerScope.launch {
                    runCatching { factory.preparePlaybackPlan(uri) }
                        .onSuccess { plan ->
                            if (isReleased || _state.value.uri != uri) return@onSuccess
                            when (plan) {
                                is AudiobookshelfPlaybackPlan.LocalPinnedFile -> {
                                    switchToExoPlayer(plan.fileUri, startPositionMs.coerceAtLeast(0L), autoPlay)
                                }
                                is AudiobookshelfPlaybackPlan.RemoteStream -> {
                                    releaseVlcEnginePreservingSurface()
                                    stopAndReleaseMidi()
                                    abandonNonExoAudioFocus()
                                    val exo = ensureExoPlayer()
                                    if (!isAudioOnlyModeFlag) {
                                        attachedExoView?.player = exo
                                        attachedExoTextureView?.let { exo.setVideoTextureView(it) }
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
                                    exo.setMediaSource(factory.createMediaSource(plan))
                                    exo.setPlaybackSpeed(_state.value.playbackSpeed)
                                    exo.skipSilenceEnabled = skipSilenceEnabled
                                    exo.prepare()
                                    if (startPositionMs > 0L) exo.seekTo(startPositionMs)
                                    exo.playWhenReady = autoPlay
                                }
                            }
                        }
                        .onFailure { err ->
                            if (isReleased || _state.value.uri != uri) return@onFailure
                            _state.update {
                                it.copy(
                                    isPlaying = false,
                                    isBuffering = false,
                                    errorMessage = err.message ?: appContext.getString(R.string.error_audiobookshelf_unreachable)
                                )
                            }
                        }
                }
                return
            }
        }
        if (NavidromeUriCodec.isNavidromeTrackUri(uri.toString())) {
            val factory = navidromeStreamFactoryProvider?.invoke()
            if (factory != null) {
                _state.update {
                    it.copy(
                        uri = uri,
                        positionMs = startPositionMs.coerceAtLeast(0L),
                        durationMs = 0L,
                        isBuffering = true,
                        isEnded = false,
                        audioTracks = emptyList(),
                        subtitleTracks = emptyList(),
                        errorMessage = null,
                        didAutoFallback = false,
                        fallbackReason = null
                    )
                }
                navidromeLoadJob = playerScope.launch {
                    runCatching { factory.preparePlaybackPlan(uri, startPositionMs) }
                        .onSuccess { plan ->
                            if (isReleased || _state.value.uri != uri) return@onSuccess
                            when (plan) {
                                is NavidromePlaybackPlan.LocalPinnedFile -> {
                                    activeNavidromePlan = null
                                    activeTranscodeBaseOffsetMs = 0L
                                    activeTranscodeTotalDurationMs = plan.knownDurationMs
                                    _state.update { it.copy(durationMs = plan.knownDurationMs) }
                                    currentExtensionHint = plan.format.ifBlank { currentExtensionHint }
                                    switchToExoPlayer(plan.fileUri, startPositionMs.coerceAtLeast(0L), autoPlay)
                                }
                                is NavidromePlaybackPlan.RemoteStream -> {
                                    activeNavidromePlan = plan
                                    activeTranscodeBaseOffsetMs = if (plan.spec.quality.isTranscoded) {
                                        plan.spec.timeOffsetSec * 1000L
                                    } else 0L
                                    activeTranscodeTotalDurationMs = plan.knownDurationMs
                                    releaseVlcEnginePreservingSurface()
                                    stopAndReleaseMidi()
                                    abandonNonExoAudioFocus()
                                    val exo = ensureExoPlayer()
                                    if (!isAudioOnlyModeFlag) {
                                        attachedExoView?.player = exo
                                        attachedExoTextureView?.let { exo.setVideoTextureView(it) }
                                    } else {
                                        exo.clearVideoSurface()
                                    }
                                    _audioSessionId.value = exo.audioSessionId
                                    _state.update {
                                        it.copy(
                                            activeEngine = ActivePlayerEngine.EXO_PLAYER,
                                            audioSessionId = exo.audioSessionId,
                                            durationMs = plan.knownDurationMs,
                                            isBuffering = true,
                                            isEnded = false,
                                            errorMessage = null
                                        )
                                    }
                                    exo.setMediaSource(factory.createMediaSource(plan))
                                    exo.setPlaybackSpeed(_state.value.playbackSpeed)
                                    exo.prepare()
                                    if (!plan.spec.quality.isTranscoded && startPositionMs > 0L) {
                                        exo.seekTo(startPositionMs)
                                    }
                                    exo.playWhenReady = autoPlay
                                }
                            }
                        }
                        .onFailure { err ->
                            if (isReleased || _state.value.uri != uri) return@onFailure
                            _state.update {
                                it.copy(
                                    isPlaying = false,
                                    isBuffering = false,
                                    errorMessage = err.message ?: appContext.getString(R.string.player_error_vlc_unplayable)
                                )
                            }
                        }
                }
                return
            }
        }
        val autoRoute = resolveAutoRoute(
            uri = uri,
            extensionHint = currentExtensionHint,
            videoMimeTypes = videoMimeTypes,
            audioMimeTypes = audioMimeTypes,
            subtitleMimeTypes = subtitleMimeTypes
        )

        _state.update {
            it.copy(
                uri = uri,
                positionMs = startPositionMs.coerceAtLeast(0L),
                durationMs = 0L,
                isEnded = false,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                liveStreamTitle = if (radioStreamMode) null else it.liveStreamTitle?.takeIf { false },
                liveStreamArtist = if (radioStreamMode) null else it.liveStreamArtist?.takeIf { false },
                liveStreamBitrateKbps = null,
                errorMessage = null,
                didAutoFallback = false,
                fallbackReason = null
            )
        }

        when (pref) {
            PlayerEnginePreference.LIB_VLC -> {
                switchToVlc(
                    uri = uri,
                    resumePositionMs = startPositionMs.coerceAtLeast(0L),
                    autoPlay = autoPlay,
                    autoFallback = false,
                    fallbackReason = null,
                    soundFontPath = if (MediaFormatRegistry.isMidiExtension(currentExtensionHint)) {
                        resolveValidSoundFontPath()
                    } else null
                )
            }
            PlayerEnginePreference.EXO_PLAYER -> {
                switchToExoPlayer(
                    uri = uri,
                    resumePositionMs = startPositionMs.coerceAtLeast(0L),
                    autoPlay = autoPlay
                )
            }
            PlayerEnginePreference.AUTO -> {
                when (autoRoute) {
                    PlaybackRoute.ANDROID_MIDI_PLAYER -> {
                        val sf2Path = resolveValidSoundFontPath()
                        if (sf2Path != null) {
                            switchToVlc(
                                uri = uri,
                                resumePositionMs = startPositionMs.coerceAtLeast(0L),
                                autoPlay = autoPlay,
                                autoFallback = true,
                                fallbackReason = appContext.getString(
                                    R.string.player_fallback_midi_soundfont,
                                    File(sf2Path).name
                                ),
                                soundFontPath = sf2Path
                            )
                        } else {
                            switchToAndroidMidi(
                                uri = uri,
                                resumePositionMs = startPositionMs.coerceAtLeast(0L),
                                autoPlay = autoPlay
                            )
                        }
                    }
                    PlaybackRoute.LIBVLC_MODPLUG -> {
                        switchToVlc(
                            uri = uri,
                            resumePositionMs = startPositionMs.coerceAtLeast(0L),
                            autoPlay = autoPlay,
                            autoFallback = true,
                            fallbackReason = appContext.getString(R.string.player_fallback_tracker_modplug)
                        )
                    }
                    PlaybackRoute.LIBVLC_PRIMARY -> {
                        switchToVlc(
                            uri = uri,
                            resumePositionMs = startPositionMs.coerceAtLeast(0L),
                            autoPlay = autoPlay,
                            autoFallback = true,
                            fallbackReason = appContext.getString(R.string.player_fallback_legacy_container)
                        )
                    }
                    PlaybackRoute.MEDIA3_PRIMARY,
                    PlaybackRoute.MEDIA3_SYNTH_PCM,
                    PlaybackRoute.IMAGE_VIEWER -> {
                        switchToExoPlayer(
                            uri = uri,
                            resumePositionMs = startPositionMs.coerceAtLeast(0L),
                            autoPlay = autoPlay
                        )
                    }
                }
            }
        }
    }


    internal var ephemeralExplorerMode: Boolean = false
    internal var mountRegistryProvider: (() -> MountRegistry?)? = initialMountRegistryProvider
    internal var loopbackServer: LoopbackRangeStreamServer? = null
    internal var activeLoopbackToken: String? = null

    internal fun isOnMainThread(): Boolean {
        val mainLooper = Looper.getMainLooper() ?: return true
        return Looper.myLooper() == mainLooper
    }

    internal inline fun runOnMainImmediateOrLaunch(crossinline block: () -> Unit) {
        if (isOnMainThread()) {
            block()
        } else {
            playerScope.launch(Dispatchers.Main.immediate) { block() }
        }
    }

    fun setEphemeralExplorerMode(enabled: Boolean, mountRegistryProvider: (() -> MountRegistry?)?) {
        this.ephemeralExplorerMode = enabled
        this.mountRegistryProvider = mountRegistryProvider
    }

    internal fun ensureLoopbackServer(): LoopbackRangeStreamServer =
        loopbackServer ?: LoopbackRangeStreamServer().also { loopbackServer = it }

    internal fun revokeActiveLoopbackToken() {
        val tok = activeLoopbackToken
        activeLoopbackToken = null
        if (tok != null) runCatching { loopbackServer?.revokeToken(tok) }
    }

    fun setEnginePreference(preference: PlayerEnginePreference) = runOnMainImmediateOrLaunch { setEnginePreferenceExt(preference) }
    fun attachExoTextureView( textureView: android.view.TextureView, subtitleView: androidx.media3.ui.SubtitleView? = null ) = runOnMainImmediateOrLaunch { attachExoTextureViewExt(textureView, subtitleView) }
    fun detachExoTextureView(textureView: android.view.TextureView) = runOnMainImmediateOrLaunch { detachExoTextureViewExt(textureView) }
    fun attachVlcTextureView(textureView: android.view.TextureView) = runOnMainImmediateOrLaunch { attachVlcTextureViewExt(textureView) }
    fun detachVlcTextureView(textureView: android.view.TextureView) = runOnMainImmediateOrLaunch { detachVlcTextureViewExt(textureView) }
    internal fun detachCurrentVlcTextureViewOnly() = detachCurrentVlcTextureViewOnlyExt()
    internal fun bindVlcToTextureView(player: VlcMediaPlayer, textureView: android.view.TextureView) = bindVlcToTextureViewExt(player, textureView)
    fun attachExoPlayerView(playerView: PlayerView) = runOnMainImmediateOrLaunch { attachExoPlayerViewExt(playerView) }
    fun detachExoPlayerView(playerView: PlayerView) = runOnMainImmediateOrLaunch { detachExoPlayerViewExt(playerView) }
    fun attachVlcVideoLayout(layout: VLCVideoLayout) = runOnMainImmediateOrLaunch { attachVlcVideoLayoutExt(layout) }
    fun setVideoScaleMode(mode: VideoScaleMode) = runOnMainImmediateOrLaunch { setVideoScaleModeExt(mode) }
    internal fun applyExoScaleMode(playerView: PlayerView, mode: VideoScaleMode) = applyExoScaleModeExt(playerView, mode)
    internal fun applyVlcScaleMode(player: VlcMediaPlayer, mode: VideoScaleMode) = applyVlcScaleModeExt(player, mode)
    fun detachVlcVideoLayout(layout: VLCVideoLayout) = runOnMainImmediateOrLaunch { detachVlcVideoLayoutExt(layout) }
    fun play() = runOnMainImmediateOrLaunch { playExt() }
    fun pause() = runOnMainImmediateOrLaunch { pauseExt() }
    fun stopLiveStreamForDataSavingPause() = runOnMainImmediateOrLaunch { stopLiveStreamForDataSavingPauseExt() }
    fun resumeStoppedLiveStream(): Boolean {
        if (isOnMainThread()) return resumeStoppedLiveStreamExt()
        val hasResumeTarget = stoppedRadioResumeUri != null || _state.value.uri != null
        if (hasResumeTarget) {
            playerScope.launch(Dispatchers.Main.immediate) { resumeStoppedLiveStreamExt() }
        }
        return hasResumeTarget
    }
    fun syncGaplessUpcomingTracks( tracks: List<Pair<Uri, String>>, currentIndex: Int ) = runOnMainImmediateOrLaunch { syncGaplessUpcomingTracksExt(tracks, currentIndex) }
    fun startCrossfadeToNext( nextUri: Uri, nextExtensionHint: String, durationMs: Long, onCommitted: () -> Unit ): Boolean =
        if (isOnMainThread()) startCrossfadeToNextExt(nextUri, nextExtensionHint, durationMs, onCommitted) else false
    fun playWithSmoothFade(enabled: Boolean) = runOnMainImmediateOrLaunch { playWithSmoothFadeExt(enabled) }
    fun pauseWithSmoothFade(enabled: Boolean) = runOnMainImmediateOrLaunch { pauseWithSmoothFadeExt(enabled) }
    fun togglePlayPause() = runOnMainImmediateOrLaunch { togglePlayPauseExt() }
    fun setPitchSemitones(semitones: Float) = runOnMainImmediateOrLaunch { setPitchSemitonesExt(semitones) }
    fun setTune432Hz(enabled: Boolean) = runOnMainImmediateOrLaunch { setTune432HzExt(enabled) }
    fun seekTo(positionMs: Long) = runOnMainImmediateOrLaunch { seekToExt(positionMs) }
    fun setPlaybackSpeed(speed: Float) = runOnMainImmediateOrLaunch { setPlaybackSpeedExt(speed) }
    fun setMuted(muted: Boolean) = runOnMainImmediateOrLaunch { setMutedExt(muted) }
    fun toggleMute() = runOnMainImmediateOrLaunch { setMutedExt(!_state.value.isMuted) }
    fun setLiveLevelerConfig(
        config: com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig,
        hardwareDpActive: Boolean = false
    ) = runOnMainImmediateOrLaunch { setLiveLevelerConfigExt(config, hardwareDpActive) }
    fun setVlcOverAmplifiedVolume(percent: Int) = runOnMainImmediateOrLaunch { setVlcOverAmplifiedVolumeExt(percent) }
    fun setAudioDelayMs(delayMs: Long) = runOnMainImmediateOrLaunch { setAudioDelayMsExt(delayMs) }
    fun setSubtitleDelayMs(delayMs: Long) = runOnMainImmediateOrLaunch { setSubtitleDelayMsExt(delayMs) }
    fun selectAudioTrack(option: PlayerTrackOption) = runOnMainImmediateOrLaunch { selectAudioTrackExt(option) }
    fun selectSubtitleTrack(option: PlayerTrackOption?) = runOnMainImmediateOrLaunch { selectSubtitleTrackExt(option) }
    fun currentPositionMs(): Long = currentPositionMsExt()
    fun pollPlaybackPosition(): Long = if (isOnMainThread()) pollPlaybackPositionExt() else _state.value.positionMs

    fun reloadJellyfinStream( uri: Uri, startPositionMs: Long, autoPlay: Boolean = true, forceHlsTranscode: Boolean = false, overrideMaxBitrateMbps: Int? = null, overrideMaxResolutionHeight: Int? = null, overrideAudioStreamIndex: Int? = null, overrideSubtitleStreamIndex: Int? = null, isLiveTv: Boolean = false ) = runOnMainImmediateOrLaunch { reloadJellyfinStreamExt(uri, startPositionMs, autoPlay, forceHlsTranscode, overrideMaxBitrateMbps, overrideMaxResolutionHeight, overrideAudioStreamIndex, overrideSubtitleStreamIndex, isLiveTv) }
    internal fun loadJellyfinInternal( uri: Uri, factory: JellyfinMedia3StreamFactory, startPositionMs: Long, autoPlay: Boolean, forceHlsTranscode: Boolean = false, overrideMaxBitrateMbps: Int? = null, overrideMaxResolutionHeight: Int? = null, overrideAudioStreamIndex: Int? = null, overrideSubtitleStreamIndex: Int? = null, isLiveTv: Boolean = false ) = loadJellyfinInternalExt(uri, factory, startPositionMs, autoPlay, forceHlsTranscode, overrideMaxBitrateMbps, overrideMaxResolutionHeight, overrideAudioStreamIndex, overrideSubtitleStreamIndex, isLiveTv)
    fun releaseVideoDecoderAndStop() = runOnMainImmediateOrLaunch { releaseVideoDecoderAndStopExt() }
    fun release() = runOnMainImmediateOrLaunch { releaseExt() }
    internal fun cancelCrossfade() = cancelCrossfadeExt()
    internal fun releasePlayerQuietly(target: ExoPlayer) = releasePlayerQuietlyExt(target)

    internal fun resolveValidSoundFontPath(): String? = resolveValidSoundFontPathExt()
    internal fun requestNonExoAudioFocus() = requestNonExoAudioFocusExt()
    internal fun abandonNonExoAudioFocus() = abandonNonExoAudioFocusExt()
    internal fun switchToExoPlayer(uri: Uri, resumePositionMs: Long, autoPlay: Boolean) = switchToExoPlayerExt(uri, resumePositionMs, autoPlay)
    internal fun switchToAndroidMidi(uri: Uri, resumePositionMs: Long, autoPlay: Boolean) = switchToAndroidMidiExt(uri, resumePositionMs, autoPlay)
    internal fun switchToVlc( uri: Uri, resumePositionMs: Long, autoPlay: Boolean, autoFallback: Boolean, fallbackReason: String?, soundFontPath: String? = null ) = switchToVlcExt(uri, resumePositionMs, autoPlay, autoFallback, fallbackReason, soundFontPath)
    internal fun createVlcMedia(vlc: LibVLC, uri: Uri): Media = createVlcMediaExt(vlc, uri)
    internal fun buildExoPlayerInstance(): ExoPlayer = buildExoPlayerInstanceExt()
    fun setSkipSilenceEnabled(enabled: Boolean) = setSkipSilenceEnabledExt(enabled)
    fun setAudioOnlyMode(enabled: Boolean) = setAudioOnlyModeExt(enabled)
    internal fun ensureExoPlayer(): ExoPlayer = ensureExoPlayerExt()
    internal fun ensureVlcPlayer(): VlcMediaPlayer = ensureVlcPlayerExt()
    internal fun stopVlcPlaybackOnly() = stopVlcPlaybackOnlyExt()
    internal fun stopAndReleaseMidi() = stopAndReleaseMidiExt()
    internal fun releaseExoEnginePreservingSurface() = releaseExoEnginePreservingSurfaceExt()
    internal fun releaseVlcEnginePreservingSurface() = releaseVlcEnginePreservingSurfaceExt()
    internal fun stopAndReleaseExoPlayer() = stopAndReleaseExoPlayerExt()
    internal fun stopAndReleaseVlc() = stopAndReleaseVlcExt()
    internal fun closeActiveVlcPfd() = closeActiveVlcPfdExt()
    internal fun updateExoTracks(tracks: Tracks) = updateExoTracksExt(tracks)
    internal fun refreshVlcTracks() = refreshVlcTracksExt()
    companion object {
        fun resolveAutoRoute(
            uri: Uri,
            extensionHint: String? = null,
            videoMimeTypes: List<String> = emptyList(),
            audioMimeTypes: List<String> = emptyList(),
            subtitleMimeTypes: List<String> = emptyList(),
            hasDeviceDecoderForMime: (String) -> Boolean = DeviceCodecCapabilityChecker::supportsMime
        ): PlaybackRoute {
            val ext = (extensionHint ?: uri.lastPathSegment?.substringAfterLast('.', ""))
                ?.lowercase(Locale.US)
            return MediaFormatRegistry.resolvePlaybackRoute(
                extension = ext,
                mimeType = null,
                videoMimeTypes = videoMimeTypes,
                audioMimeTypes = audioMimeTypes,
                subtitleMimeTypes = subtitleMimeTypes,
                hasDeviceDecoderForMime = hasDeviceDecoderForMime
            )
        }

        fun shouldPreferVlcForFormat(
            uri: Uri,
            extensionHint: String? = null,
            audioMimeTypes: List<String> = emptyList(),
            subtitleMimeTypes: List<String> = emptyList()
        ): Boolean {
            val route = resolveAutoRoute(
                uri = uri,
                extensionHint = extensionHint,
                audioMimeTypes = audioMimeTypes,
                subtitleMimeTypes = subtitleMimeTypes
            )
            return route == PlaybackRoute.LIBVLC_PRIMARY || route == PlaybackRoute.LIBVLC_MODPLUG
        }
    }
}
