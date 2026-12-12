package com.danielsapps.suite1337.core.cast

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.annotation.OptIn
import androidx.media3.cast.CastPlayer
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.remote.dlna.DlnaRendererDevice
import com.danielsapps.suite1337.core.remote.dlna.DlnaTransportState
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.ui.UiText
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class CastTargetProtocol {
    CHROMECAST,
    DLNA_UPNP
}

enum class CastGmsAvailability {
    UNKNOWN,
    AVAILABLE,
    GMS_MISSING_OR_DISABLED
}

data class UnifiedCastTarget(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val protocol: CastTargetProtocol,
    val isAudioOnlyHint: Boolean = false,
    val dlnaDevice: DlnaRendererDevice? = null,
    val chromecastRouteId: String? = null
)

data class UnifiedCastUiState(
    val targets: List<UnifiedCastTarget> = emptyList(),
    val gmsAvailability: CastGmsAvailability = CastGmsAvailability.UNKNOWN,
    val isScanning: Boolean = false,
    val isConnecting: Boolean = false,
    val activeTarget: UnifiedCastTarget? = null,
    val activeMediaTitle: String = "",
    val transportState: DlnaTransportState = DlnaTransportState.STOPPED,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volumePercent: Int = 60,
    val includeSubtitles: Boolean = true,
    val hasLocalLanIp: Boolean = true,
    val errorMessage: UiText? = null
) {
    val isCasting: Boolean get() = activeTarget != null
}

fun interface CastGmsAvailabilityProbe {
    fun checkAvailability(): CastGmsAvailability
}

interface ChromecastSessionDriver {
    fun startDiscovery(onRoutesUpdated: (List<UnifiedCastTarget>) -> Unit)
    fun stopDiscovery()
    fun connectAndLoad(
        routeId: String,
        mediaUrl: String,
        mimeType: String,
        title: String,
        subtitle: String,
        subtitleVttUrl: String?,
        startPositionMs: Long,
        onConnected: () -> Unit,
        onError: (String) -> Unit
    )
    fun togglePlayPause(): Boolean
    fun seekTo(positionMs: Long)
    fun setVolume(volumePercent: Int)
    fun pollState(): Triple<DlnaTransportState, Long, Long>
    fun stop()
}

/**
 * Unified coordinator combining:
 * - Lazy Google Cast (`androidx.media3:media3-cast`, initialized **strictly** when opening the Cast
 *   sheet and only if `GoogleApiAvailability` succeeds — zero crash / startup init on de-Googled devices)
 * - Zero-SDK pure-Kotlin DLNA/UPnP (`AVTransport:1` / `RenderingControl:1`)
 * - Shared expiring single-file random-UUID HTTP `Range` + CORS WebVTT subtitle hosting via
 *   [DlnaCastSessionController] / `LocalFileServerService`.
 */
class UnifiedCastSessionController(
    context: Context,
    val dlnaController: DlnaCastSessionController,
    private val gmsProbe: CastGmsAvailabilityProbe = defaultGmsProbe(context.applicationContext),
    private val chromecastDriverFactory: () -> ChromecastSessionDriver = { AndroidGmsChromecastDriver(context.applicationContext) },
    private val lanPermissionChecker: () -> Boolean = { LocalNetworkPermissionCoordinator.isGranted(context.applicationContext) }
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(UnifiedCastUiState())
    val state: StateFlow<UnifiedCastUiState> = _state.asStateFlow()

    private var chromecastRoutes: List<UnifiedCastTarget> = emptyList()
    private var chromecastDriver: ChromecastSessionDriver? = null
    private var dlnaObserverJob: Job? = null
    private var castPollJob: Job? = null

    init {
        dlnaObserverJob = scope.launch {
            dlnaController.state.collect { dlnaState ->
                mergeDlnaState(dlnaState)
            }
        }
    }

    fun startDiscovery() {
        stopDiscovery()
        val (allowed, gms) = evaluateDiscoveryMode(lanPermissionChecker(), gmsProbe)
        if (!allowed) {
            _state.update {
                it.copy(
                    isScanning = false,
                    errorMessage = UiText.StringResource(R.string.error_local_network_permission_required)
                )
            }
            return
        }
        _state.update { it.copy(gmsAvailability = gms, isScanning = true, errorMessage = null) }

        dlnaController.startDiscovery()

        if (gms == CastGmsAvailability.AVAILABLE) {
            val driver = chromecastDriver ?: runCatching { chromecastDriverFactory() }.getOrNull()
                ?.also { chromecastDriver = it }
            if (driver != null) {
                runCatching {
                    driver.startDiscovery { routes ->
                        chromecastRoutes = routes
                        publishMergedTargets()
                    }
                }.onFailure {
                    _state.update { it.copy(gmsAvailability = CastGmsAvailability.GMS_MISSING_OR_DISABLED) }
                }
            }
        } else {
            chromecastRoutes = emptyList()
            publishMergedTargets()
        }
    }

    fun stopDiscovery() {
        dlnaController.stopDiscovery()
        runCatching { chromecastDriver?.stopDiscovery() }
        _state.update { if (it.isScanning) it.copy(isScanning = false) else it }
    }

    fun setIncludeSubtitles(enabled: Boolean) {
        dlnaController.setIncludeSubtitles(enabled)
        _state.update { it.copy(includeSubtitles = enabled) }
    }

    fun castMedia(
        spec: DlnaCastMediaSpec,
        target: UnifiedCastTarget,
        onCastStarted: () -> Unit = {}
    ) {
        if (target.protocol == CastTargetProtocol.DLNA_UPNP) {
            val device = target.dlnaDevice ?: return
            stopChromecastOnly()
            dlnaController.castMedia(spec, device, onCastStarted)
            return
        }

        val routeId = target.chromecastRouteId ?: return
        val driver = chromecastDriver ?: return
        dlnaController.stopCasting()
        _state.update {
            it.copy(
                isConnecting = true,
                activeTarget = target,
                activeMediaTitle = spec.title,
                errorMessage = null
            )
        }
        scope.launch {
            try {
                val hosted = dlnaController.prepareHostedCastStreams(
                    spec = spec,
                    includeSubtitles = _state.value.includeSubtitles,
                    convertSubtitlesToWebVtt = true,
                    receiverName = target.displayName
                )
                driver.connectAndLoad(
                    routeId = routeId,
                    mediaUrl = hosted.mediaUrl,
                    mimeType = hosted.mediaMimeType,
                    title = spec.title,
                    subtitle = spec.artistOrSubtitle,
                    subtitleVttUrl = hosted.subtitleUrl,
                    startPositionMs = spec.startPositionMs,
                    onConnected = {
                        _state.update {
                            it.copy(
                                isConnecting = false,
                                activeTarget = target,
                                transportState = DlnaTransportState.PLAYING,
                                durationMs = spec.durationMs.coerceAtLeast(0L),
                                errorMessage = null
                            )
                        }
                        onCastStarted()
                        startChromecastPolling(driver)
                    },
                    onError = { _ ->
                        dlnaController.releaseHostedCastStreams()
                        _state.update {
                            it.copy(
                                isConnecting = false,
                                activeTarget = null,
                                errorMessage = UiText.StringResource(R.string.cast_error_chromecast_failed)
                            )
                        }
                    }
                )
            } catch (_: Throwable) {
                dlnaController.releaseHostedCastStreams()
                _state.update {
                    it.copy(
                        isConnecting = false,
                        activeTarget = null,
                        errorMessage = UiText.StringResource(R.string.cast_error_chromecast_failed)
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        val active = _state.value.activeTarget ?: return
        if (active.protocol == CastTargetProtocol.DLNA_UPNP) {
            dlnaController.togglePlayPause()
        } else {
            val playing = runCatching { chromecastDriver?.togglePlayPause() == true }.getOrDefault(false)
            _state.update { it.copy(transportState = if (playing) DlnaTransportState.PLAYING else DlnaTransportState.PAUSED) }
        }
    }

    fun seekTo(positionMs: Long) {
        val active = _state.value.activeTarget ?: return
        if (active.protocol == CastTargetProtocol.DLNA_UPNP) {
            dlnaController.seekTo(positionMs)
        } else {
            runCatching { chromecastDriver?.seekTo(positionMs.coerceAtLeast(0L)) }
            _state.update { it.copy(positionMs = positionMs.coerceAtLeast(0L)) }
        }
    }

    fun seekBy(deltaMs: Long) {
        seekTo(_state.value.positionMs + deltaMs)
    }

    fun setVolume(volumePercent: Int) {
        val active = _state.value.activeTarget ?: return
        val clamped = volumePercent.coerceIn(0, 100)
        if (active.protocol == CastTargetProtocol.DLNA_UPNP) {
            dlnaController.setVolume(clamped)
        } else {
            runCatching { chromecastDriver?.setVolume(clamped) }
            _state.update { it.copy(volumePercent = clamped) }
        }
    }

    fun stopCasting() {
        stopChromecastOnly()
        dlnaController.stopCasting()
        dlnaController.releaseHostedCastStreams()
        _state.update {
            it.copy(
                activeTarget = null,
                isConnecting = false,
                activeMediaTitle = "",
                transportState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 0L
            )
        }
    }

    /**
     * Immediately revokes local HTTP cast token routes on `ON_STOP` / privacy lock so vaulted
     * or private files are never exposed after leaving the app or locking Cryptomator.
     */
    fun onAppStopped(lockPrivateStreams: Boolean) {
        stopDiscovery()
        if (lockPrivateStreams) {
            stopCasting()
        } else if (!_state.value.isCasting) {
            dlnaController.releaseHostedCastStreams()
        }
    }

    private fun stopChromecastOnly() {
        castPollJob?.cancel()
        castPollJob = null
        runCatching { chromecastDriver?.stop() }
    }

    private fun startChromecastPolling(driver: ChromecastSessionDriver) {
        castPollJob?.cancel()
        castPollJob = scope.launch {
            while (isActive && _state.value.activeTarget?.protocol == CastTargetProtocol.CHROMECAST) {
                delay(1_500L)
                val (st, pos, dur) = runCatching { driver.pollState() }
                    .getOrDefault(Triple(DlnaTransportState.STOPPED, 0L, 0L))
                _state.update {
                    it.copy(
                        transportState = st,
                        positionMs = pos.coerceAtLeast(0L),
                        durationMs = if (dur > 0L) dur else it.durationMs
                    )
                }
            }
        }
    }

    private fun mergeDlnaState(dlnaState: com.danielsapps.suite1337.core.remote.dlna.DlnaCastUiState) {
        val dlnaTargets = dlnaState.devices.map { dev ->
            UnifiedCastTarget(
                id = "dlna:${dev.udn}",
                displayName = dev.friendlyName,
                subtitle = listOfNotNull(
                    dev.manufacturer.takeIf { it.isNotBlank() },
                    dev.modelName.takeIf { it.isNotBlank() },
                    dev.host.takeIf { it.isNotBlank() }
                ).joinToString(" • "),
                protocol = CastTargetProtocol.DLNA_UPNP,
                isAudioOnlyHint = dev.modelName.contains("speaker", true) || dev.friendlyName.contains("audio", true),
                dlnaDevice = dev
            )
        }
        val merged = chromecastRoutes + dlnaTargets
        _state.update { cur ->
            val dlnaOwnsSession = cur.activeTarget?.protocol == CastTargetProtocol.DLNA_UPNP || dlnaState.isCasting
            cur.copy(
                targets = merged,
                isScanning = dlnaState.isScanning || (cur.gmsAvailability == CastGmsAvailability.AVAILABLE && cur.isScanning),
                hasLocalLanIp = dlnaState.hasLocalLanIp,
                isConnecting = if (dlnaOwnsSession) dlnaState.isConnecting else cur.isConnecting,
                activeTarget = if (dlnaState.activeDevice != null) {
                    dlnaTargets.firstOrNull { it.dlnaDevice?.udn == dlnaState.activeDevice.udn }
                        ?: UnifiedCastTarget(
                            id = "dlna:${dlnaState.activeDevice.udn}",
                            displayName = dlnaState.activeDevice.friendlyName,
                            subtitle = dlnaState.activeDevice.host,
                            protocol = CastTargetProtocol.DLNA_UPNP,
                            dlnaDevice = dlnaState.activeDevice
                        )
                } else if (cur.activeTarget?.protocol == CastTargetProtocol.DLNA_UPNP) null else cur.activeTarget,
                activeMediaTitle = if (dlnaOwnsSession) dlnaState.activeMediaTitle else cur.activeMediaTitle,
                transportState = if (dlnaOwnsSession) dlnaState.transportState else cur.transportState,
                positionMs = if (dlnaOwnsSession) dlnaState.positionMs else cur.positionMs,
                durationMs = if (dlnaOwnsSession) dlnaState.durationMs else cur.durationMs,
                volumePercent = if (dlnaOwnsSession) dlnaState.volumePercent else cur.volumePercent,
                errorMessage = dlnaState.errorMessage ?: cur.errorMessage
            )
        }
    }

    private fun publishMergedTargets() {
        val dlnaTargets = dlnaController.state.value.devices.map { dev ->
            UnifiedCastTarget(
                id = "dlna:${dev.udn}",
                displayName = dev.friendlyName,
                subtitle = listOfNotNull(
                    dev.manufacturer.takeIf { it.isNotBlank() },
                    dev.modelName.takeIf { it.isNotBlank() },
                    dev.host.takeIf { it.isNotBlank() }
                ).joinToString(" • "),
                protocol = CastTargetProtocol.DLNA_UPNP,
                isAudioOnlyHint = dev.modelName.contains("speaker", true) || dev.friendlyName.contains("audio", true),
                dlnaDevice = dev
            )
        }
        _state.update { it.copy(targets = chromecastRoutes + dlnaTargets) }
    }

    companion object {
        fun evaluateDiscoveryMode(
            lanPermissionGranted: Boolean,
            gmsProbe: CastGmsAvailabilityProbe
        ): Pair<Boolean, CastGmsAvailability> {
            if (!lanPermissionGranted) return false to CastGmsAvailability.UNKNOWN
            val gms = try {
                gmsProbe.checkAvailability()
            } catch (_: Throwable) {
                CastGmsAvailability.GMS_MISSING_OR_DISABLED
            }
            return true to gms
        }

        fun defaultGmsProbe(context: Context): CastGmsAvailabilityProbe = CastGmsAvailabilityProbe {
            try {
                val status = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
                if (status == ConnectionResult.SUCCESS) {
                    CastGmsAvailability.AVAILABLE
                } else {
                    CastGmsAvailability.GMS_MISSING_OR_DISABLED
                }
            } catch (_: Throwable) {
                CastGmsAvailability.GMS_MISSING_OR_DISABLED
            }
        }

        fun openSystemAudioOutputSwitcher(context: Context) {
            val candidates = listOf(
                Intent("com.android.settings.panel.action.MEDIA_OUTPUT"),
                Intent("android.settings.SOUND_SETTINGS"),
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            )
            for (intent in candidates) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val ok = runCatching { context.startActivity(intent); true }.getOrDefault(false)
                if (ok) return
            }
        }
    }
}

/**
 * Lazy Android GMS Chromecast backend backed by `MediaRouter` + `CastContext` + Media3 `CastPlayer`.
 * Constructed and initialized **strictly** on demand after [CastGmsAvailability.AVAILABLE].
 */
@OptIn(UnstableApi::class)
private class AndroidGmsChromecastDriver(
    private val appContext: Context
) : ChromecastSessionDriver {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaRouter: MediaRouter? = null
    private var selector: MediaRouteSelector? = null
    private var castContext: CastContext? = null
    private var castPlayer: CastPlayer? = null
    private var routerCallback: MediaRouter.Callback? = null
    private var routesCallback: ((List<UnifiedCastTarget>) -> Unit)? = null

    private fun ensureInitialized() {
        if (castContext == null) {
            castContext = CastContext.getSharedInstance(appContext)
        }
        if (mediaRouter == null) {
            mediaRouter = MediaRouter.getInstance(appContext)
        }
        if (selector == null) {
            selector = MediaRouteSelector.Builder()
                .addControlCategory(
                    CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
                )
                .build()
        }
    }

    override fun startDiscovery(onRoutesUpdated: (List<UnifiedCastTarget>) -> Unit) {
        routesCallback = onRoutesUpdated
        mainHandler.post {
            runCatching {
                ensureInitialized()
                val mr = mediaRouter ?: return@post
                val sel = selector ?: return@post
                val cb = object : MediaRouter.Callback() {
                    override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = emitRoutes(router)
                    override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = emitRoutes(router)
                    override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = emitRoutes(router)
                }
                routerCallback?.let { runCatching { mr.removeCallback(it) } }
                routerCallback = cb
                mr.addCallback(sel, cb, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
                emitRoutes(mr)
            }
        }
    }

    private fun emitRoutes(router: MediaRouter) {
        val sel = selector ?: return
        val targets = router.routes.filter { !it.isDefault && it.matchesSelector(sel) }.map { r ->
            UnifiedCastTarget(
                id = "cast:${r.id}",
                displayName = r.name,
                subtitle = r.description.orEmpty(),
                protocol = CastTargetProtocol.CHROMECAST,
                isAudioOnlyHint = r.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER,
                chromecastRouteId = r.id
            )
        }
        routesCallback?.invoke(targets)
    }

    override fun stopDiscovery() {
        mainHandler.post {
            val mr = mediaRouter
            val cb = routerCallback
            if (mr != null && cb != null) {
                runCatching { mr.removeCallback(cb) }
            }
            routerCallback = null
        }
    }

    override fun connectAndLoad(
        routeId: String,
        mediaUrl: String,
        mimeType: String,
        title: String,
        subtitle: String,
        subtitleVttUrl: String?,
        startPositionMs: Long,
        onConnected: () -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            runCatching {
                ensureInitialized()
                val mr = mediaRouter ?: error("MediaRouter unavailable")
                val route = mr.routes.firstOrNull { it.id == routeId }
                    ?: error("Cast device route disappeared")
                mr.selectRoute(route)

                val ctx = castContext ?: error("CastContext unavailable")
                val player = castPlayer ?: CastPlayer(ctx).also { castPlayer = it }
                val subConfigs = if (!subtitleVttUrl.isNullOrBlank()) {
                    listOf(
                        MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitleVttUrl))
                            .setMimeType("text/vtt")
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .setLabel("Subtitles")
                            .build()
                    )
                } else emptyList()
                val item = MediaItem.Builder()
                    .setUri(Uri.parse(mediaUrl))
                    .setMimeType(mimeType.ifBlank { "video/mp4" })
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(title)
                            .setArtist(subtitle)
                            .build()
                    )
                    .setSubtitleConfigurations(subConfigs)
                    .build()
                player.setMediaItem(item, startPositionMs.coerceAtLeast(0L))
                player.prepare()
                player.play()
                onConnected()
            }.onFailure { err ->
                onError(err.message ?: "cast_connect_failed")
            }
        }
    }

    override fun togglePlayPause(): Boolean {
        val p = castPlayer ?: return false
        val willPlay = !p.isPlaying
        mainHandler.post { if (willPlay) p.play() else p.pause() }
        return willPlay
    }

    override fun seekTo(positionMs: Long) {
        mainHandler.post { runCatching { castPlayer?.seekTo(positionMs.coerceAtLeast(0L)) } }
    }

    override fun setVolume(volumePercent: Int) {
        val vol = (volumePercent.coerceIn(0, 100) / 100f)
        mainHandler.post { runCatching { castPlayer?.volume = vol } }
    }

    override fun pollState(): Triple<DlnaTransportState, Long, Long> {
        val p = castPlayer ?: return Triple(DlnaTransportState.STOPPED, 0L, 0L)
        val st = when {
            p.playbackState == Player.STATE_BUFFERING -> DlnaTransportState.TRANSITIONING
            p.isPlaying -> DlnaTransportState.PLAYING
            p.playbackState == Player.STATE_READY -> DlnaTransportState.PAUSED
            else -> DlnaTransportState.STOPPED
        }
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
        return Triple(st, pos, dur)
    }

    override fun stop() {
        mainHandler.post {
            runCatching {
                castPlayer?.stop()
                castPlayer?.release()
            }
            castPlayer = null
            runCatching {
                castContext?.sessionManager?.endCurrentSession(true)
            }
        }
    }
}
