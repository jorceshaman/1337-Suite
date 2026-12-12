package com.danielsapps.suite1337.core.remote.audiobookshelf

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeCustomHeaders
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

data class AudiobookshelfStreamSpec(
    val url: String,
    val headers: Map<String, String>,
    val pinnedHostFingerprint: String,
    val tierState: TwoTierConnectionState
)

/**
 * Pure-Kotlin 2-tier Audiobookshelf REST client routing through [TwoTierEndpointResolver],
 * [RemoteTlsPinning], [ServiceTransferPolicy], and [ServiceQuotaMonitor].
 */
class AudiobookshelfApiClient(
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor
) {

    suspend fun login(
        rawBaseUrl: String,
        username: String,
        password: String,
        pinnedFingerprint: String = "",
        customHeadersRaw: String = ""
    ): AudiobookshelfAuthSession = withContext(Dispatchers.IO) {
        val root = AudiobookshelfProtocol.normalizeBaseRoot(rawBaseUrl)
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "username" to username.trim(),
                "password" to password
            )
        )
        val headers = LinkedHashMap<String, String>().apply {
            putAll(NavidromeCustomHeaders.parse(customHeadersRaw))
            put("Content-Type", "application/json")
            put("Accept", "application/json")
        }
        val body = executeRawRequest(
            url = "$root/login",
            method = "POST",
            headers = headers,
            jsonBody = payload,
            pinnedFingerprint = pinnedFingerprint,
            connectTimeoutMs = 5_000,
            readTimeoutMs = 15_000
        )
        AudiobookshelfJsonCodec.parseLoginSession(body)
            ?: throw AudiobookshelfHttpException(500, "Audiobookshelf login response missing token.")
    }

    suspend fun fetchMe(): AudiobookshelfMeSnapshot = withContext(Dispatchers.IO) {
        val body = requestJson(path = "/api/me", method = "GET")
        AudiobookshelfJsonCodec.parseMeSnapshot(body)
            ?: throw AudiobookshelfHttpException(500, "Could not parse Audiobookshelf profile.")
    }

    suspend fun fetchLibraries(): List<AudiobookshelfLibrary> = withContext(Dispatchers.IO) {
        val body = requestJson(path = "/api/libraries", method = "GET")
        AudiobookshelfJsonCodec.parseLibraries(body)
    }

    suspend fun fetchItemsInProgress(): List<AudiobookshelfBookItem> = withContext(Dispatchers.IO) {
        val body = requestJson(path = "/api/me/items-in-progress", method = "GET")
        AudiobookshelfJsonCodec.parseItemsInProgress(body)
    }

    suspend fun fetchLibraryItems(
        libraryId: String,
        limit: Int = 50,
        page: Int = 0
    ): List<AudiobookshelfBookItem> = withContext(Dispatchers.IO) {
        val body = requestJson(
            path = "/api/libraries/${AudiobookshelfProtocol.urlEncode(libraryId)}/items?limit=$limit&page=$page&sort=media.metadata.title",
            method = "GET"
        )
        AudiobookshelfJsonCodec.parseLibraryItems(body)
    }

    suspend fun searchLibrary(
        libraryId: String,
        query: String
    ): List<AudiobookshelfBookItem> = withContext(Dispatchers.IO) {
        val body = requestJson(
            path = "/api/libraries/${AudiobookshelfProtocol.urlEncode(libraryId)}/search?q=${AudiobookshelfProtocol.urlEncode(query.trim())}",
            method = "GET"
        )
        AudiobookshelfJsonCodec.parseSearchBooks(body)
    }

    suspend fun fetchSeries(libraryId: String, limit: Int = 50): List<AudiobookshelfSeriesSummary> =
        withContext(Dispatchers.IO) {
            val body = requestJson(
                path = "/api/libraries/${AudiobookshelfProtocol.urlEncode(libraryId)}/series?limit=$limit&page=0",
                method = "GET"
            )
            AudiobookshelfJsonCodec.parseSeriesList(body)
        }

    suspend fun fetchAuthors(libraryId: String): List<AudiobookshelfAuthorSummary> =
        withContext(Dispatchers.IO) {
            val body = requestJson(
                path = "/api/libraries/${AudiobookshelfProtocol.urlEncode(libraryId)}/authors",
                method = "GET"
            )
            AudiobookshelfJsonCodec.parseAuthorsList(body)
        }

    suspend fun fetchBookDetail(itemId: String): AudiobookshelfBookItem = withContext(Dispatchers.IO) {
        val body = requestJson(
            path = "/api/items/${AudiobookshelfProtocol.urlEncode(itemId)}?expanded=1&include=progress",
            method = "GET"
        )
        AudiobookshelfJsonCodec.parseSingleBookItem(body)
            ?: throw AudiobookshelfHttpException(404, "Audiobook details not found.")
    }

    suspend fun startPlaybackSession(
        itemId: String,
        forceDirectPlay: Boolean = true
    ): AudiobookshelfPlaybackSession = withContext(Dispatchers.IO) {
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "deviceInfo" to ImmichJson.obj(
                    "clientName" to "1337 Suite",
                    "clientVersion" to "1.0"
                ),
                "forceDirectPlay" to forceDirectPlay,
                "forceTranscode" to false,
                "mediaPlayer" to "ExoPlayer"
            )
        )
        val body = requestJson(
            path = "/api/items/${AudiobookshelfProtocol.urlEncode(itemId)}/play",
            method = "POST",
            jsonBody = payload
        )
        AudiobookshelfJsonCodec.parsePlaybackSession(body)
            ?: throw AudiobookshelfHttpException(500, "Could not open Audiobookshelf playback session.")
    }

    suspend fun syncSession(
        sessionId: String,
        currentTimeMs: Long,
        durationMs: Long,
        timeListenedMs: Long
    ) = withContext(Dispatchers.IO) {
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "currentTime" to (currentTimeMs.coerceAtLeast(0L) / 1000.0),
                "duration" to (durationMs.coerceAtLeast(0L) / 1000.0),
                "timeListened" to (timeListenedMs.coerceAtLeast(0L) / 1000.0)
            )
        )
        requestJson(
            path = "/api/session/${AudiobookshelfProtocol.urlEncode(sessionId)}/sync",
            method = "POST",
            jsonBody = payload
        )
    }

    suspend fun closeSession(
        sessionId: String,
        currentTimeMs: Long,
        durationMs: Long,
        timeListenedMs: Long
    ) = withContext(Dispatchers.IO) {
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "currentTime" to (currentTimeMs.coerceAtLeast(0L) / 1000.0),
                "duration" to (durationMs.coerceAtLeast(0L) / 1000.0),
                "timeListened" to (timeListenedMs.coerceAtLeast(0L) / 1000.0)
            )
        )
        requestJson(
            path = "/api/session/${AudiobookshelfProtocol.urlEncode(sessionId)}/close",
            method = "POST",
            jsonBody = payload
        )
    }

    suspend fun patchProgress(
        itemId: String,
        currentTimeMs: Long,
        durationMs: Long,
        isFinished: Boolean
    ) = withContext(Dispatchers.IO) {
        val progress = if (isFinished) {
            1.0
        } else if (durationMs > 0L) {
            (currentTimeMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "currentTime" to (currentTimeMs.coerceAtLeast(0L) / 1000.0),
                "duration" to (durationMs.coerceAtLeast(0L) / 1000.0),
                "progress" to progress,
                "isFinished" to isFinished
            )
        )
        requestJson(
            path = "/api/me/progress/${AudiobookshelfProtocol.urlEncode(itemId)}",
            method = "PATCH",
            jsonBody = payload
        )
    }

    suspend fun upsertBookmark(
        itemId: String,
        timeSec: Double,
        title: String
    ) = withContext(Dispatchers.IO) {
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "time" to timeSec.coerceAtLeast(0.0),
                "title" to title.trim()
            )
        )
        requestJson(
            path = "/api/me/item/${AudiobookshelfProtocol.urlEncode(itemId)}/bookmark",
            method = "POST",
            jsonBody = payload
        )
    }

    suspend fun deleteBookmark(
        itemId: String,
        timeSec: Double
    ) = withContext(Dispatchers.IO) {
        val timeParam = String.format(java.util.Locale.US, "%.2f", timeSec.coerceAtLeast(0.0))
        requestJson(
            path = "/api/me/item/${AudiobookshelfProtocol.urlEncode(itemId)}/bookmark/$timeParam",
            method = "DELETE"
        )
    }

    suspend fun buildAudioStreamSpec(
        itemId: String,
        fileIno: String,
        contentUrl: String = ""
    ): AudiobookshelfStreamSpec = withContext(Dispatchers.IO) {
        val (config, root, tierState) = resolveActiveEndpoint()
        val path = if (contentUrl.isNotBlank() && contentUrl.startsWith("/")) {
            contentUrl
        } else {
            "/api/items/${AudiobookshelfProtocol.urlEncode(itemId)}/file/${AudiobookshelfProtocol.urlEncode(fileIno)}"
        }
        AudiobookshelfStreamSpec(
            url = "$root$path",
            headers = buildAuthHeaders(config),
            pinnedHostFingerprint = config.pinnedHostFingerprint,
            tierState = tierState
        )
    }

    suspend fun <T> fetchImageStream(
        parsed: ParsedAbsImageUri,
        consumer: (stream: InputStream, contentType: String?) -> T
    ): T = withContext(Dispatchers.IO) {
        val (config, root, tierState) = resolveActiveEndpoint()
        val path = when (parsed) {
            is ParsedAbsImageUri.ItemCover ->
                "/api/items/${AudiobookshelfProtocol.urlEncode(parsed.itemId)}/cover?width=${parsed.width}&format=jpeg"
            is ParsedAbsImageUri.AuthorImage ->
                "/api/authors/${AudiobookshelfProtocol.urlEncode(parsed.authorId)}/image?width=${parsed.width}"
        }
        val conn = openConnection(
            url = "$root$path",
            method = "GET",
            headers = buildAuthHeaders(config),
            pinnedFingerprint = config.pinnedHostFingerprint,
            connectTimeoutMs = if (tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 1_500 else 5_000,
            readTimeoutMs = 20_000
        )
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw AudiobookshelfHttpException(code, "Cover fetch failed ($code).")
            }
            val contentType = conn.contentType
            conn.inputStream.use { stream ->
                consumer(stream, contentType)
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    suspend fun downloadAudioFile(
        itemId: String,
        fileIno: String,
        offsetBytes: Long = 0L,
        onStream: suspend (stream: InputStream, totalBytesHint: Long, isResumed: Boolean) -> Unit
    ) = transferPolicy.withTransferPermit(
        serviceId = RemoteServiceId.AUDIOBOOKSHELF,
        direction = TransferDirection.DOWNLOAD,
        sessionKey = RemoteServiceId.AUDIOBOOKSHELF.id
    ) {
        withContext(Dispatchers.IO) {
            val (config, root, tierState) = resolveActiveEndpoint()
            val path = "/api/items/${AudiobookshelfProtocol.urlEncode(itemId)}/file/${AudiobookshelfProtocol.urlEncode(fileIno)}/download"
            val headers = buildAuthHeaders(config).toMutableMap()
            if (offsetBytes > 0L) {
                headers["Range"] = "bytes=$offsetBytes-"
            }
            val conn = openConnection(
                url = "$root$path",
                method = "GET",
                headers = headers,
                pinnedFingerprint = config.pinnedHostFingerprint,
                connectTimeoutMs = if (tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 1_500 else 5_000,
                readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(RemoteServiceId.AUDIOBOOKSHELF, 0L).toInt(),
                useClassicalTlsFallback = config.useClassicalTlsFallback
            )
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw AudiobookshelfHttpException(code, "Download failed ($code).")
                }
                val isResumed = code == 206 && offsetBytes > 0L
                val totalHint = conn.contentLengthLong.takeIf { it > 0L }?.let { len ->
                    if (isResumed) len + offsetBytes else len
                } ?: -1L
                conn.inputStream.use { stream ->
                    onStream(stream, totalHint, isResumed)
                }
                if (totalHint > 0L) {
                    runCatching {
                        quotaMonitor.recordTransferCompleted(
                            serviceId = RemoteServiceId.AUDIOBOOKSHELF,
                            downloadedBytes = if (isResumed) (totalHint - offsetBytes).coerceAtLeast(0L) else totalHint
                        )
                    }
                }
            } finally {
                runCatching { conn.disconnect() }
            }
        }
    }

    private suspend fun requestJson(
        path: String,
        method: String,
        jsonBody: String? = null
    ): String = transferPolicy.withTransferPermit(
        serviceId = RemoteServiceId.AUDIOBOOKSHELF,
        direction = TransferDirection.DOWNLOAD,
        sessionKey = RemoteServiceId.AUDIOBOOKSHELF.id
    ) {
        val (config, root, tierState) = resolveActiveEndpoint()
        val headers = buildAuthHeaders(config).toMutableMap().apply {
            put("Accept", "application/json")
            if (jsonBody != null) put("Content-Type", "application/json")
        }
        executeRawRequest(
            url = "$root$path",
            method = method,
            headers = headers,
            jsonBody = jsonBody,
            pinnedFingerprint = config.pinnedHostFingerprint,
            connectTimeoutMs = if (tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 1_500 else 5_000,
            readTimeoutMs = 30_000
        )
    }

    private suspend fun resolveActiveEndpoint(): Triple<RemoteServiceConfig, String, TwoTierConnectionState> {
        val config = configRepository.getConfig(RemoteServiceId.AUDIOBOOKSHELF)
        if (!config.isEnabled || !config.hasSavedCredentials) {
            throw AudiobookshelfNotConfiguredException()
        }
        var snap = endpointResolver.getSnapshot(RemoteServiceId.AUDIOBOOKSHELF)
        if (!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
            snap = endpointResolver.resolve(RemoteServiceId.AUDIOBOOKSHELF, configOverride = config)
        }
        val base = snap.activeBaseUrl?.takeIf { it.isNotBlank() }
            ?: throw AudiobookshelfUnreachableException()
        return Triple(config, AudiobookshelfProtocol.normalizeBaseRoot(base), snap.state)
    }

    private fun buildAuthHeaders(config: RemoteServiceConfig): Map<String, String> = buildMap {
        putAll(NavidromeCustomHeaders.parse(config.customHeadersRaw))
        if (config.apiKeyOrToken.isNotBlank()) {
            put("Authorization", "Bearer ${config.apiKeyOrToken.trim()}")
        }
    }

    private fun executeRawRequest(
        url: String,
        method: String,
        headers: Map<String, String>,
        jsonBody: String?,
        pinnedFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): String {
        val conn = openConnection(url, method, headers, pinnedFingerprint, connectTimeoutMs, readTimeoutMs)
        return try {
            if (jsonBody != null) {
                conn.doOutput = true
                val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val safeMsg = SensitiveErrorSanitizer.sanitizeMessage(body).orEmpty().take(180)
                throw AudiobookshelfHttpException(code, safeMsg.ifBlank { "HTTP $code" })
            }
            body
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun openConnection(
        url: String,
        method: String,
        headers: Map<String, String>,
        pinnedFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        useClassicalTlsFallback: Boolean = false
    ): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        if (this is HttpsURLConnection) {
            RemoteTlsPinning.applyToHttpsConnection(
                conn = this,
                pinnedFingerprint = pinnedFingerprint,
                useClassicalTlsFallback = useClassicalTlsFallback
            )
        }
        requestMethod = method
        instanceFollowRedirects = false
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        setRequestProperty("User-Agent", AudiobookshelfProtocol.DEFAULT_USER_AGENT)
        headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }
}
