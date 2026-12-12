package com.danielsapps.suite1337.core.remote.dlna

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.cast.CastSubtitleVttConverter
import com.danielsapps.suite1337.core.cast.UnifiedCastSessionController
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.explorer.host.LocalFileServerController
import com.danielsapps.suite1337.core.explorer.host.LocalFileServerService
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerSeekableMediaDataSource
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinApiClient
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinAuthHeaderBuilder
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinOfflineDownloadManager
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinPlaybackSelector
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinProtocol
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinUriCodec
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.navidrome.NavidromePlaybackPlan
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeUriCodec
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionRequiredException
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CancellationException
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
import java.io.File
import java.util.Locale

data class DlnaCastUiState(
    val devices: List<DlnaRendererDevice> = emptyList(),
    val isScanning: Boolean = false,
    val isConnecting: Boolean = false,
    val activeDevice: DlnaRendererDevice? = null,
    val activeMediaTitle: String = "",
    val transportState: DlnaTransportState = DlnaTransportState.STOPPED,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volumePercent: Int = 60,
    val includeSubtitles: Boolean = true,
    val hasLocalLanIp: Boolean = true,
    val errorMessage: UiText? = null
) {
    val isCasting: Boolean get() = activeDevice != null
}

/**
 * Pure-Kotlin coordinator for zero-SDK DLNA / UPnP SSDP discovery, single-file random-UUID HTTP
 * `Range` token hosting on [LocalFileServerController.dlnaHttpRangeServer], and SOAP
 * `AVTransport:1` / `RenderingControl:1` playback control.
 *
 * SSDP sockets and `MulticastLock` stay stopped except during [startDiscovery] (while the Cast
 * sheet is open). The HTTP `Range` server stays stopped except while actively casting.
 */
class DlnaCastSessionController(
    private val context: Context,
    private val localFileServerController: LocalFileServerController,
    private val settingsPreferences: AppSettingsPreferences,
    private val endpointResolver: TwoTierEndpointResolver,
    private val jellyfinApiClientProvider: () -> JellyfinApiClient,
    private val jellyfinOfflineManagerProvider: () -> JellyfinOfflineDownloadManager,
    private val immichStreamFactoryProvider: () -> ImmichMedia3StreamFactory,
    private val navidromeStreamFactoryProvider: () -> NavidromeMedia3StreamFactory,
    private val ensureRemoteStreamRegistryReady: () -> Any?,
    private val mountRegistryProvider: (() -> MountRegistry?)? = null
) {
    var unifiedCastControllerProvider: (() -> UnifiedCastSessionController?)? = null

    data class HostedCastStreams(
        val mediaUrl: String,
        val mediaMimeType: String,
        val totalLengthBytes: Long,
        val subtitleUrl: String?,
        val subtitleExtension: String
    )
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val discoveryClient = DlnaSsdpDiscoveryClient(appContext)
    private val soapClient = DlnaSoapClient()

    private val _state = MutableStateFlow(DlnaCastUiState())
    val state: StateFlow<DlnaCastUiState> = _state.asStateFlow()

    private var discoveryJob: Job? = null
    private var pollJob: Job? = null
    private var commandJob: Job? = null
    private var activeMediaTokenUuid: String? = null
    private var activeSubtitleTokenUuid: String? = null

    fun startDiscovery() {
        stopDiscovery()
        if (!LocalNetworkPermissionCoordinator.isGranted(appContext)) {
            _state.update {
                it.copy(
                    hasLocalLanIp = true,
                    isScanning = false,
                    errorMessage = UiText.StringResource(R.string.error_local_network_permission_required)
                )
            }
            return
        }
        val hasLan = LanNetworkInspector.discoverLanInterfaces().isNotEmpty()
        _state.update {
            it.copy(
                hasLocalLanIp = hasLan,
                isScanning = hasLan,
                errorMessage = if (hasLan) null else UiText.StringResource(R.string.error_dlna_no_local_ip)
            )
        }
        if (!hasLan) return

        discoveryJob = scope.launch {
            val foundByUdn = LinkedHashMap<String, DlnaRendererDevice>()
            try {
                discoveryClient.discoverRenderers(
                    timeoutMs = 4_000L,
                    onDeviceFound = { device ->
                        synchronized(foundByUdn) {
                            foundByUdn[device.udn] = device
                            val snapshot = foundByUdn.values.toList()
                            _state.update { it.copy(devices = snapshot) }
                        }
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _state.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            } finally {
                _state.update { it.copy(isScanning = false) }
            }
        }
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        _state.update { if (it.isScanning) it.copy(isScanning = false) else it }
    }

    fun setIncludeSubtitles(enabled: Boolean) {
        _state.update { it.copy(includeSubtitles = enabled) }
    }

    fun clearError() {
        _state.update { it.copy(errorMessage = null) }
    }

    suspend fun prepareHostedCastStreams(
        spec: DlnaCastMediaSpec,
        includeSubtitles: Boolean,
        convertSubtitlesToWebVtt: Boolean,
        receiverName: String
    ): HostedCastStreams {
        val lanIface = LanNetworkInspector.discoverLanInterfaces().firstOrNull()
            ?: throw IllegalStateException("No local LAN interface available.")
        val (mediaSource, autoSubtitle) = resolveMediaAndOptionalSubtitle(spec, includeSubtitles)
        val rangeServer = localFileServerController.dlnaHttpRangeServer
        revokeActiveTokens()
        val mediaUrl: String
        if (mediaSource == null && !spec.directHttpUrlIfUnauthenticated.isNullOrBlank()) {
            mediaUrl = spec.directHttpUrlIfUnauthenticated
        } else {
            val src = mediaSource ?: throw IllegalStateException("Unable to prepare media stream for casting.")
            rangeServer.start(lanIface.address)
            LocalFileServerService.startDlnaCast(appContext, receiverName, spec.title)
            val token = rangeServer.tokenRegistry.register(src)
            activeMediaTokenUuid = token.tokenUuid
            mediaUrl = rangeServer.urlFor(token)
        }
        var subUrl: String? = null
        var subExt = spec.subtitleExtension
        if (includeSubtitles && autoSubtitle != null) {
            val rawSubSrc = autoSubtitle.first
            val rawSubExt = autoSubtitle.second
            val finalSubSrc = if (convertSubtitlesToWebVtt) {
                CastSubtitleVttConverter.convertRangeSourceToWebVtt(rawSubSrc, rawSubExt) ?: rawSubSrc
            } else rawSubSrc
            subExt = if (convertSubtitlesToWebVtt && finalSubSrc !== rawSubSrc) "vtt" else rawSubExt
            rangeServer.start(lanIface.address)
            val subToken = rangeServer.tokenRegistry.register(finalSubSrc)
            activeSubtitleTokenUuid = subToken.tokenUuid
            subUrl = rangeServer.urlFor(subToken)
        }
        return HostedCastStreams(
            mediaUrl = mediaUrl,
            mediaMimeType = mediaSource?.contentType ?: spec.mimeType,
            totalLengthBytes = mediaSource?.totalLengthBytes ?: spec.sizeBytes,
            subtitleUrl = subUrl,
            subtitleExtension = subExt
        )
    }

    fun releaseHostedCastStreams() {
        revokeActiveTokens()
        localFileServerController.stopDlnaCastRangeServer()
        LocalFileServerService.stopDlnaCast(appContext)
    }

    fun castMedia(
        spec: DlnaCastMediaSpec,
        device: DlnaRendererDevice,
        onCastStarted: () -> Unit = {}
    ) {
        commandJob?.cancel()
        commandJob = scope.launch {
            _state.update {
                it.copy(
                    isConnecting = true,
                    errorMessage = null,
                    activeMediaTitle = spec.title
                )
            }
            try {
                val lanIface = LanNetworkInspector.discoverLanInterfaces().firstOrNull()
                    ?: run {
                        _state.update {
                            it.copy(
                                isConnecting = false,
                                hasLocalLanIp = false,
                                errorMessage = UiText.StringResource(R.string.error_dlna_no_local_ip)
                            )
                        }
                        return@launch
                    }

                // Resolve media source (never leaks credentials/tokens into renderer URLs).
                val includeSubs = _state.value.includeSubtitles
                val (mediaSource, autoSubtitle) = resolveMediaAndOptionalSubtitle(spec, includeSubs)
                val rangeServer = localFileServerController.dlnaHttpRangeServer

                revokeActiveTokens()
                val mediaUrl: String
                if (mediaSource == null && !spec.directHttpUrlIfUnauthenticated.isNullOrBlank()) {
                    mediaUrl = spec.directHttpUrlIfUnauthenticated
                } else {
                    val src = mediaSource
                        ?: throw IllegalStateException("Unable to prepare media stream for casting.")
                    rangeServer.start(lanIface.address)
                    LocalFileServerService.startDlnaCast(appContext, device.friendlyName, spec.title)
                    val token = rangeServer.tokenRegistry.register(src)
                    activeMediaTokenUuid = token.tokenUuid
                    mediaUrl = rangeServer.urlFor(token)
                }

                var subUrl: String? = null
                var subExt = spec.subtitleExtension
                if (includeSubs && autoSubtitle != null) {
                    val subSrc = autoSubtitle.first
                    subExt = autoSubtitle.second
                    rangeServer.start(lanIface.address)
                    val subToken = rangeServer.tokenRegistry.register(subSrc)
                    activeSubtitleTokenUuid = subToken.tokenUuid
                    subUrl = rangeServer.urlFor(subToken)
                }

                val didl = DlnaSoapCodec.buildDidlLiteXml(
                    title = spec.title,
                    mediaUrl = mediaUrl,
                    mimeType = mediaSource?.contentType ?: spec.mimeType,
                    isVideo = spec.isVideo,
                    durationMs = spec.durationMs,
                    sizeBytes = mediaSource?.totalLengthBytes ?: spec.sizeBytes,
                    artistOrSubtitle = spec.artistOrSubtitle,
                    subtitleUrl = subUrl,
                    subtitleExtension = subExt
                )

                soapClient.setAvTransportUri(device, mediaUrl, didl)
                soapClient.play(device)
                if (spec.startPositionMs > 2_000L) {
                    runCatching { soapClient.seek(device, spec.startPositionMs) }
                }
                val initialVolume = runCatching { soapClient.getVolume(device) }.getOrNull()

                _state.update {
                    it.copy(
                        isConnecting = false,
                        activeDevice = device,
                        activeMediaTitle = spec.title,
                        transportState = DlnaTransportState.PLAYING,
                        positionMs = spec.startPositionMs.coerceAtLeast(0L),
                        durationMs = spec.durationMs.coerceAtLeast(0L),
                        volumePercent = initialVolume ?: it.volumePercent,
                        hasLocalLanIp = true,
                        errorMessage = null
                    )
                }
                onCastStarted()
                startPolling(device)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                revokeActiveTokens()
                localFileServerController.stopDlnaCastRangeServer()
                LocalFileServerService.stopDlnaCast(appContext)
                _state.update {
                    it.copy(
                        isConnecting = false,
                        activeDevice = null,
                        errorMessage = UiText.StringResource(R.string.error_dlna_cast_failed)
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        val device = _state.value.activeDevice ?: return
        val currentlyPlaying = _state.value.transportState == DlnaTransportState.PLAYING ||
            _state.value.transportState == DlnaTransportState.TRANSITIONING
        scope.launch {
            runCatching {
                if (currentlyPlaying) {
                    soapClient.pause(device)
                    _state.update { it.copy(transportState = DlnaTransportState.PAUSED) }
                } else {
                    soapClient.play(device)
                    _state.update { it.copy(transportState = DlnaTransportState.PLAYING) }
                }
            }.onFailure {
                _state.update { it.copy(errorMessage = UiText.StringResource(R.string.error_dlna_cast_failed)) }
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val device = _state.value.activeDevice ?: return
        val clamped = positionMs.coerceAtLeast(0L).let { pos ->
            val dur = _state.value.durationMs
            if (dur > 0L) pos.coerceAtMost(dur) else pos
        }
        _state.update { it.copy(positionMs = clamped) }
        scope.launch {
            runCatching { soapClient.seek(device, clamped) }
        }
    }

    fun seekBy(deltaMs: Long) {
        seekTo(_state.value.positionMs + deltaMs)
    }

    fun setVolume(volumePercent: Int) {
        val device = _state.value.activeDevice ?: return
        val clamped = volumePercent.coerceIn(0, 100)
        _state.update { it.copy(volumePercent = clamped) }
        scope.launch {
            runCatching { soapClient.setVolume(device, clamped) }
        }
    }

    fun stopCasting() {
        stopCastingInternal(fromService = false)
    }

    internal fun onServiceRequestedStop() {
        stopCastingInternal(fromService = true)
    }

    private fun stopCastingInternal(fromService: Boolean) {
        pollJob?.cancel()
        pollJob = null
        commandJob?.cancel()
        commandJob = null
        val device = _state.value.activeDevice
        _state.update {
            it.copy(
                activeDevice = null,
                isConnecting = false,
                activeMediaTitle = "",
                transportState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 0L
            )
        }
        scope.launch {
            if (device != null) {
                runCatching { soapClient.stop(device) }
            }
            revokeActiveTokens()
            localFileServerController.stopDlnaCastRangeServer()
            if (!fromService) {
                LocalFileServerService.stopDlnaCast(appContext)
            }
        }
    }

    private fun revokeActiveTokens() {
        val reg = localFileServerController.dlnaHttpRangeServer.tokenRegistry
        activeMediaTokenUuid?.let { reg.revoke(it) }
        activeSubtitleTokenUuid?.let { reg.revoke(it) }
        activeMediaTokenUuid = null
        activeSubtitleTokenUuid = null
    }

    private fun startPolling(device: DlnaRendererDevice) {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive && _state.value.activeDevice?.udn == device.udn) {
                delay(2_000L)
                val pos = runCatching { soapClient.getPositionInfo(device) }.getOrNull()
                val transport = runCatching { soapClient.getTransportState(device) }.getOrNull()
                _state.update { cur ->
                    if (cur.activeDevice?.udn != device.udn) cur
                    else cur.copy(
                        positionMs = pos?.relTimeMs?.takeIf { it >= 0L } ?: cur.positionMs,
                        durationMs = pos?.trackDurationMs?.takeIf { it > 0L } ?: cur.durationMs,
                        transportState = transport ?: cur.transportState
                    )
                }
                if (transport == DlnaTransportState.STOPPED && _state.value.positionMs > 0L) {
                    // Keep controls visible until user explicitly disconnects or chooses another device.
                    continue
                }
            }
        }
    }

    private suspend fun resolveMediaAndOptionalSubtitle(
        spec: DlnaCastMediaSpec,
        includeSubtitles: Boolean
    ): Pair<DlnaByteRangeSource?, Pair<DlnaByteRangeSource, String>?> {
        val raw = spec.sourceUri.trim()
        val parsedUri = runCatching { Uri.parse(raw) }.getOrNull()
        val explicitSub = if (includeSubtitles) resolveSubtitleSource(spec) else null

        // 1. Jellyfin video URI (`jellyfin-video://...`)
        if (JellyfinUriCodec.isJellyfinVideoUri(raw)) {
            val jf = JellyfinUriCodec.parseVideoUri(raw)
                ?: throw IllegalArgumentException("Invalid Jellyfin video URI.")
            val offlineEntry = jellyfinOfflineManagerProvider().resolvePinnedEntry(jf.serverId, jf.itemId)
            if (offlineEntry != null) {
                val pinnedFile = File(offlineEntry.localFilePath)
                if (pinnedFile.isFile) {
                    val mime = guessMime(pinnedFile.name, spec.mimeType.ifBlank { "video/mp4" })
                    val subPair = explicitSub ?: if (includeSubtitles) {
                        jellyfinOfflineManagerProvider().parseSubtitleFiles(offlineEntry.subtitlePathsSerialized)
                            .firstOrNull { (ext, f) ->
                                (ext.equals("srt", true) || ext.equals("vtt", true)) && f.isFile
                            }?.let { (ext, f) ->
                                val sMime = if (ext.equals("vtt", true)) "text/vtt" else "text/srt"
                                FileRangeSource(f, sMime, f.name) to ext.lowercase(Locale.US)
                            }
                    } else null
                    return FileRangeSource(pinnedFile, mime, pinnedFile.name) to subPair
                }
            }
            val (target, playbackInfo) = jellyfinApiClientProvider().getPlaybackInfo(
                itemId = jf.itemId,
                maxStreamingBitrateBps = 120_000_000L,
                audioStreamIndex = jf.audioStreamIndex,
                subtitleStreamIndex = jf.subtitleStreamIndex,
                forceTranscode = false
            )
            val plan = JellyfinPlaybackSelector.selectPlaybackPlan(
                baseUrl = target.baseUrl,
                itemId = jf.itemId,
                deviceId = target.deviceId,
                tierState = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                playbackInfo = playbackInfo,
                headers = JellyfinAuthHeaderBuilder.buildHeaders(target.config, includeToken = true, deviceIdOverride = target.deviceId),
                preferredMediaSourceId = jf.mediaSourceId,
                selectedAudioStreamIndex = jf.audioStreamIndex,
                selectedSubtitleStreamIndex = jf.subtitleStreamIndex,
                remoteMaxBitrateMbps = 120,
                remoteMaxResolutionHeight = 2160,
                forceHlsTranscode = false,
                isLiveTv = false
            )
            val directSrc = AuthenticatedHttpProxyRangeSource(
                remoteUrl = plan.streamUrl,
                headers = plan.headers,
                contentType = guessMime(spec.displayFileName, spec.mimeType.ifBlank { "video/mp4" }),
                displayFileName = spec.displayFileName.ifBlank { "${jf.itemId}.${plan.container.ifBlank { "mp4" }}" },
                knownSizeBytes = spec.sizeBytes.takeIf { it > 0L } ?: -1L
            )
            val discoveredSub = explicitSub ?: if (includeSubtitles) {
                plan.externalSubtitles.firstOrNull {
                    it.extension.equals("srt", true) || it.extension.equals("vtt", true)
                }?.let { sub ->
                    AuthenticatedHttpProxyRangeSource(
                        remoteUrl = sub.url,
                        headers = plan.headers,
                        contentType = if (sub.extension.equals("vtt", true)) "text/vtt" else "text/srt",
                        displayFileName = "subtitle.${sub.extension}",
                        knownSizeBytes = -1L
                    ) to sub.extension.lowercase(Locale.US)
                }
            } else null
            return directSrc to discoveredSub
        }

        // 2. Navidrome track URI (`navidrome-track://...`)
        if (NavidromeUriCodec.parseTrackUri(raw) != null && parsedUri != null) {
            return when (val plan = navidromeStreamFactoryProvider().preparePlaybackPlan(parsedUri)) {
                is NavidromePlaybackPlan.LocalPinnedFile -> {
                    val file = File(plan.fileUri.path.orEmpty())
                    FileRangeSource(file, guessMime(file.name, spec.mimeType), file.name) to null
                }
                is NavidromePlaybackPlan.RemoteStream -> {
                    AuthenticatedHttpProxyRangeSource(
                        remoteUrl = plan.spec.url,
                        headers = plan.spec.headers,
                        contentType = spec.mimeType.ifBlank { "audio/mpeg" },
                        displayFileName = spec.displayFileName.ifBlank { "track.mp3" },
                        knownSizeBytes = spec.sizeBytes.takeIf { it > 0L } ?: -1L
                    ) to null
                }
            }
        }

        // 3. Immich asset URI (`immich://asset/<id>`)
        if (raw.startsWith("immich://asset/", ignoreCase = true)) {
            val assetId = raw.removePrefix("immich://asset/").substringBefore('?')
            val cfg = immichStreamFactoryProvider().resolveVideoStreamConfig(assetId)
            return AuthenticatedHttpProxyRangeSource(
                remoteUrl = cfg.playbackUri.toString(),
                headers = cfg.headers,
                contentType = spec.mimeType.ifBlank { "video/mp4" },
                displayFileName = spec.displayFileName.ifBlank { "$assetId.mp4" },
                knownSizeBytes = spec.sizeBytes.takeIf { it > 0L } ?: -1L
            ) to explicitSub
        }

        // 3b. Explorer custom random-access URI (SMB/NAS, Nextcloud, unlocked Cryptomator vaults)
        val explorerMr = mountRegistryProvider?.invoke()
        if (explorerMr != null && ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(raw)) {
            return ExplorerRandomAccessRangeSource(
                openHandle = { ExplorerSeekableMediaDataSource.openFromMountRegistry(explorerMr, raw) },
                contentType = guessMime(spec.displayFileName, spec.mimeType.ifBlank { if (spec.isVideo) "video/mp4" else "audio/mpeg" }),
                displayFileName = spec.displayFileName.ifBlank { raw.substringAfterLast('/') },
                knownSizeBytes = spec.sizeBytes.takeIf { it > 0L } ?: -1L
            ) to explicitSub
        }

        // 4. Explorer virtual remote mounts (SMB, SFTP, FTPS, WebDAV, Nextcloud, Cloud)
        if (RemoteStreamUri.isRemoteUriString(raw)) {
            ensureRemoteStreamRegistryReady()
            return RemoteMountRangeSource(
                remoteUri = raw,
                contentType = spec.mimeType.ifBlank { if (spec.isVideo) "video/mp4" else "audio/mpeg" },
                displayFileName = spec.displayFileName.ifBlank { raw.substringAfterLast('/') },
                totalLengthBytes = spec.sizeBytes.takeIf { it > 0L } ?: -1L
            ) to explicitSub
        }

        // 5. Local `file://` or raw absolute filesystem path
        if (raw.startsWith("file://", ignoreCase = true) || raw.startsWith("/")) {
            val file = if (raw.startsWith("file://", ignoreCase = true)) {
                File(Uri.parse(raw).path.orEmpty())
            } else {
                File(raw)
            }
            if (file.isFile) {
                return FileRangeSource(
                    file = file,
                    contentType = guessMime(file.name, spec.mimeType),
                    displayFileName = spec.displayFileName.ifBlank { file.name }
                ) to explicitSub
            }
        }

        // 6. Local `content://` URI
        if (raw.startsWith("content://", ignoreCase = true) && parsedUri != null) {
            return ContentUriRangeSource(
                context = appContext,
                uri = parsedUri,
                contentType = spec.mimeType.ifBlank { if (spec.isVideo) "video/mp4" else "audio/mpeg" },
                displayFileName = spec.displayFileName.ifBlank { "media.bin" },
                knownSizeBytes = spec.sizeBytes.takeIf { it > 0L } ?: -1L
            ) to explicitSub
        }

        // 7. Authenticated HTTP/HTTPS stream (check registered Immich/Jellyfin origin headers too)
        if ((raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) && parsedUri != null) {
            val registered = ImmichMedia3StreamFactory.lookupAuthForUri(parsedUri)?.second.orEmpty()
            val mergedHeaders = if (spec.httpHeaders.isNotEmpty()) spec.httpHeaders else registered
            if (mergedHeaders.isEmpty() && !spec.directHttpUrlIfUnauthenticated.isNullOrBlank()) {
                return null to explicitSub
            }
            return AuthenticatedHttpProxyRangeSource(
                remoteUrl = raw,
                headers = mergedHeaders,
                contentType = spec.mimeType.ifBlank { if (spec.isVideo) "video/mp4" else "audio/mpeg" },
                displayFileName = spec.displayFileName.ifBlank { "stream.mp4" },
                knownSizeBytes = spec.sizeBytes.takeIf { it > 0L } ?: -1L
            ) to explicitSub
        }

        return null to explicitSub
    }

    private fun resolveSubtitleSource(spec: DlnaCastMediaSpec): Pair<DlnaByteRangeSource, String>? {
        val rawSub = spec.subtitleUrlOrUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val ext = spec.subtitleExtension.lowercase(Locale.US).ifBlank { "srt" }
        val mime = when (ext) {
            "vtt" -> "text/vtt"
            "ass", "ssa" -> "text/x-ssa"
            else -> "text/srt"
        }
        return when {
            rawSub.startsWith("file://", true) || rawSub.startsWith("/") -> {
                val f = if (rawSub.startsWith("file://", true)) File(Uri.parse(rawSub).path.orEmpty()) else File(rawSub)
                if (f.isFile) FileRangeSource(f, mime, f.name) to ext else null
            }
            rawSub.startsWith("content://", true) -> {
                ContentUriRangeSource(appContext, Uri.parse(rawSub), mime, "subtitle.$ext", -1L) to ext
            }
            rawSub.startsWith("http://", true) || rawSub.startsWith("https://", true) -> {
                AuthenticatedHttpProxyRangeSource(rawSub, spec.subtitleHeaders, mime, "subtitle.$ext", -1L) to ext
            }
            else -> null
        }
    }

    private fun guessMime(fileName: String, fallback: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "ts", "m2ts" -> "video/mp2t"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            else -> fallback.ifBlank { "application/octet-stream" }
        }
    }
}
