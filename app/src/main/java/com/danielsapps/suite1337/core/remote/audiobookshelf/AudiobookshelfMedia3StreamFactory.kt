package com.danielsapps.suite1337.core.remote.audiobookshelf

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
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

sealed interface AudiobookshelfPlaybackPlan {
    data class LocalPinnedFile(
        val fileUri: Uri,
        val serverId: String,
        val itemId: String,
        val trackIndex: Int
    ) : AudiobookshelfPlaybackPlan

    data class RemoteStream(
        val originalUri: Uri,
        val serverId: String,
        val itemId: String,
        val trackIndex: Int,
        val spec: AudiobookshelfStreamSpec
    ) : AudiobookshelfPlaybackPlan
}

/**
 * Resolves pinned local audiobook files first (100% offline), falling back to authenticated
 * `Range`-capable Media3 streaming via [AudiobookshelfApiClient].
 */
@OptIn(UnstableApi::class)
class AudiobookshelfMedia3StreamFactory(
    private val apiClient: AudiobookshelfApiClient,
    private val offlineCacheManager: AudiobookshelfOfflineCacheManager,
    private val quotaMonitor: ServiceQuotaMonitor
) {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun preparePlaybackPlan(uri: Uri): AudiobookshelfPlaybackPlan = withContext(Dispatchers.IO) {
        val parsed = AudiobookshelfUriCodec.parseAudioUri(uri.toString())
            ?: throw IOException("Invalid Audiobookshelf audio URI.")
        val pinned = offlineCacheManager.resolvePinnedTrackFile(parsed.itemId, parsed.trackIndex)
        if (pinned != null) {
            return@withContext AudiobookshelfPlaybackPlan.LocalPinnedFile(
                fileUri = Uri.fromFile(pinned),
                serverId = parsed.serverId,
                itemId = parsed.itemId,
                trackIndex = parsed.trackIndex
            )
        }
        val spec = apiClient.buildAudioStreamSpec(
            itemId = parsed.itemId,
            fileIno = parsed.fileIno
        )
        AudiobookshelfPlaybackPlan.RemoteStream(
            originalUri = uri,
            serverId = parsed.serverId,
            itemId = parsed.itemId,
            trackIndex = parsed.trackIndex,
            spec = spec
        )
    }

    fun createMediaSource(plan: AudiobookshelfPlaybackPlan.RemoteStream): MediaSource {
        val dsFactory = DataSource.Factory {
            AbsStreamDataSource(
                spec = plan.spec,
                onBytesConsumed = { bytes ->
                    if (bytes > 0L) {
                        ioScope.launch {
                            runCatching {
                                quotaMonitor.recordTransferCompleted(
                                    serviceId = RemoteServiceId.AUDIOBOOKSHELF,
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

    private class AbsStreamDataSource(
        private val spec: AudiobookshelfStreamSpec,
        private val onBytesConsumed: (Long) -> Unit
    ) : DataSource {
        private var connection: HttpURLConnection? = null
        private var inputStream: InputStream? = null
        private var bytesReadThisOpen = 0L
        private var activeUri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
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
                readTimeout = 60_000
                setRequestProperty("User-Agent", AudiobookshelfProtocol.DEFAULT_USER_AGENT)
                spec.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                if (dataSpec.position > 0L) {
                    setRequestProperty("Range", "bytes=${dataSpec.position}-")
                }
            }
            connection = conn
            val code = conn.responseCode
            if (code !in 200..299) {
                throw AudiobookshelfHttpException(code, "Stream request failed ($code).")
            }
            inputStream = conn.inputStream
            bytesReadThisOpen = 0L
            return conn.contentLengthLong.takeIf { it > 0L } ?: C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val stream = inputStream ?: return C.RESULT_END_OF_INPUT
            val read = stream.read(buffer, offset, length)
            if (read > 0) bytesReadThisOpen += read
            return if (read < 0) C.RESULT_END_OF_INPUT else read
        }

        override fun getUri(): Uri? = activeUri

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
}
