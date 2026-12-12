package com.danielsapps.suite1337.core.remote.navidrome

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.SubsonicApiException
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

sealed interface NavidromePlaybackPlan {
    data class LocalPinnedFile(
        val fileUri: Uri,
        val format: String,
        val knownDurationMs: Long
    ) : NavidromePlaybackPlan

    data class RemoteStream(
        val originalTrackUri: Uri,
        val serverId: String,
        val songId: String,
        val spec: NavidromeResolvedStreamSpec,
        val knownDurationMs: Long
    ) : NavidromePlaybackPlan
}

/**
 * Resolves local-first offline-pinned playback vs. tier-aware `/rest/stream` Media3 playback
 * (independent **Local Wi-Fi / Unmetered** vs. **Remote Web / Mobile Data** quality rules and
 * OpenSubsonic `transcodeOffset` seeking).
 */
@OptIn(UnstableApi::class)
class NavidromeMedia3StreamFactory(
    private val context: Context,
    private val apiClient: NavidromeApiClient,
    private val endpointResolver: TwoTierEndpointResolver,
    private val offlineCacheManager: NavidromeOfflineCacheManager,
    private val musicLibraryDao: MusicLibraryDao,
    private val settingsPreferences: AppSettingsPreferences,
    private val quotaMonitor: ServiceQuotaMonitor
) {
    private val appContext = context.applicationContext
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun preparePlaybackPlan(
        trackUri: Uri,
        startPositionMs: Long = 0L
    ): NavidromePlaybackPlan = withContext(Dispatchers.IO) {
        val raw = trackUri.toString()
        val (serverId, songId) = NavidromeUriCodec.parseTrackUri(raw)
            ?: throw IOException("Invalid Navidrome track URI.")
        val dbRow = runCatching { musicLibraryDao.getTrackByUri(raw) }.getOrNull()
        val knownDurationMs = dbRow?.durationMs?.coerceAtLeast(0L) ?: 0L

        // 1. Always prefer pinned local audio copy (zero network usage).
        val pinnedFile = offlineCacheManager.resolvePinnedFile(serverId, songId)
        if (pinnedFile != null) {
            return@withContext NavidromePlaybackPlan.LocalPinnedFile(
                fileUri = Uri.fromFile(pinnedFile),
                format = dbRow?.format.orEmpty(),
                knownDurationMs = knownDurationMs
            )
        }

        // 2. Choose independent quality profile: Local Wi-Fi / Unmetered vs Remote Web / Mobile Data.
        val settings = settingsPreferences.awaitLoadedSettings()
        val tierState = endpointResolver.getSnapshot(RemoteServiceId.NAVIDROME).state
        val quality = selectStreamQuality(
            tierState = tierState,
            isUnmetered = isDeviceUnmetered(appContext),
            wifiQualityKey = settings.navidromeWifiStreamQuality,
            remoteQualityKey = settings.navidromeRemoteStreamQuality
        )
        val offsetSec = if (quality.isTranscoded && apiClient.currentCapabilities().transcodeOffset) {
            (startPositionMs.coerceAtLeast(0L) / 1000L)
        } else {
            0L
        }
        val spec = apiClient.buildStreamHttpSpec(
            songId = songId,
            quality = quality,
            timeOffsetSec = offsetSec
        )
        NavidromePlaybackPlan.RemoteStream(
            originalTrackUri = trackUri,
            serverId = serverId,
            songId = songId,
            spec = spec,
            knownDurationMs = knownDurationMs
        )
    }

    fun createMediaSource(plan: NavidromePlaybackPlan.RemoteStream): MediaSource {
        val dsFactory = DataSource.Factory {
            NavidromeStreamDataSource(
                spec = plan.spec,
                apiClient = apiClient,
                onBytesConsumed = { bytes ->
                    if (bytes > 0L) {
                        ioScope.launch {
                            runCatching {
                                quotaMonitor.recordTransferCompleted(
                                    serviceId = RemoteServiceId.NAVIDROME,
                                    downloadedBytes = bytes
                                )
                            }
                        }
                    }
                }
            )
        }
        return DefaultMediaSourceFactory(dsFactory)
            .createMediaSource(MediaItem.fromUri(Uri.parse(plan.spec.url)))
    }

    private class NavidromeStreamDataSource(
        private val spec: NavidromeResolvedStreamSpec,
        private val apiClient: NavidromeApiClient,
        private val onBytesConsumed: (Long) -> Unit
    ) : DataSource {
        private var connection: HttpURLConnection? = null
        private var inputStream: InputStream? = null
        private var bytesReadThisOpen: Long = 0L
        private var activeUri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            apiClient.circuitBreaker.ensurePermitted()
            activeUri = dataSpec.uri
            val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
                if (this is HttpsURLConnection && spec.pinnedHostFingerprint.isNotBlank()) {
                    sslSocketFactory = RemoteTlsPinning.buildSslContext(spec.pinnedHostFingerprint).socketFactory
                    RemoteTlsPinning.buildHostnameVerifier(spec.pinnedHostFingerprint)?.let {
                        hostnameVerifier = it
                    }
                }
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = if (spec.tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 1_500 else 5_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", NavidromeProtocol.DEFAULT_USER_AGENT)
                spec.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (!spec.quality.isTranscoded && dataSpec.position > 0L) {
                    setRequestProperty("Range", "bytes=${dataSpec.position}-")
                }
            }
            connection = conn
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = runCatching {
                    conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                throw NavidromeApiClient.buildHttpException(code, errBody, emptyMap())
            }
            val ct = conn.contentType?.lowercase(Locale.US).orEmpty()
            if (ct.contains("application/json") || ct.contains("text/xml") || ct.contains("application/xml")) {
                val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                apiClient.parseSubsonicResponseCheckingHttpFirst(
                    NavidromeHttpResponse(code, ct, emptyMap(), body)
                )
                throw SubsonicApiException(0, "Server returned structured error instead of audio stream")
            }
            inputStream = conn.inputStream
            bytesReadThisOpen = 0L
            val contentLen = conn.contentLengthLong
            return if (contentLen >= 0L && !spec.quality.isTranscoded) contentLen else C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val stream = inputStream ?: return C.RESULT_END_OF_INPUT
            val read = stream.read(buffer, offset, length)
            if (read > 0) bytesReadThisOpen += read
            return read
        }

        override fun getUri(): Uri? = activeUri

        override fun getResponseHeaders(): Map<String, List<String>> =
            connection?.headerFields ?: emptyMap()

        override fun close() {
            val consumed = bytesReadThisOpen
            bytesReadThisOpen = 0L
            runCatching { inputStream?.close() }
            inputStream = null
            runCatching { connection?.disconnect() }
            connection = null
            if (consumed > 0L) onBytesConsumed(consumed)
        }
    }

    companion object {
        fun selectStreamQuality(
            tierState: TwoTierConnectionState,
            isUnmetered: Boolean,
            wifiQualityKey: String,
            remoteQualityKey: String
        ): NavidromeStreamQuality {
            val useWifiProfile = tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL && isUnmetered
            return if (useWifiProfile) {
                NavidromeStreamQuality.fromKey(wifiQualityKey, NavidromeStreamQuality.ORIGINAL)
            } else {
                NavidromeStreamQuality.fromKey(remoteQualityKey, NavidromeStreamQuality.OPUS_192K)
            }
        }

        fun isDeviceUnmetered(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
    }
}
