package com.danielsapps.suite1337.core.remote.jellyfin

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/**
 * Pure-Kotlin 2-tier Jellyfin / Emby REST API client routed through [TwoTierEndpointResolver]
 * (**Tier 1 Local IP 1.5s -> Tier 2 Hosted Web 5s**) with zero third-party SDK dependencies.
 *
 * Authentication travels strictly in the `Authorization: MediaBrowser ...` header (never `api_key`
 * query strings), and `/emby` prefix fallback is supported transparently for reverse-proxied Emby.
 */
class JellyfinApiClient(
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor? = null
) {

    data class ResolvedTarget(
        val config: RemoteServiceConfig,
        val baseUrl: String,
        val tierState: TwoTierConnectionState,
        val deviceId: String
    )

    suspend fun authenticateByName(
        rawBaseUrl: String,
        username: String,
        password: String,
        pinnedFingerprint: String = "",
        customHeadersRaw: String = "",
        deviceId: String? = null
    ): JellyfinAuthSession = withContext(Dispatchers.IO) {
        val cleanBase = JellyfinProtocol.normalizeBaseUrl(rawBaseUrl)
        val effDeviceId = JellyfinAuthHeaderBuilder.ensureDeviceId(deviceId)
        val body = """{"Username":"${ImmichJson.escapeString(username.trim())}","Pw":"${ImmichJson.escapeString(password)}"}"""
        val tempCfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.JELLYFIN,
            tier1LocalUrl = cleanBase,
            pinnedHostFingerprint = pinnedFingerprint,
            customHeadersRaw = customHeadersRaw,
            jellyfinDeviceId = effDeviceId
        )
        val responseBody = executeWithEmbyFallback(
            baseUrl = cleanBase,
            pathAndQuery = "/Users/AuthenticateByName",
            method = "POST",
            config = tempCfg,
            includeToken = false,
            deviceId = effDeviceId,
            jsonBody = body,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 15_000
        )
        JellyfinJsonParsers.parseAuthSession(responseBody)
    }

    suspend fun initiateQuickConnect(
        rawBaseUrl: String,
        pinnedFingerprint: String = "",
        customHeadersRaw: String = "",
        deviceId: String? = null
    ): JellyfinQuickConnectState = withContext(Dispatchers.IO) {
        val cleanBase = JellyfinProtocol.normalizeBaseUrl(rawBaseUrl)
        val effDeviceId = JellyfinAuthHeaderBuilder.ensureDeviceId(deviceId)
        val tempCfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.JELLYFIN,
            tier1LocalUrl = cleanBase,
            pinnedHostFingerprint = pinnedFingerprint,
            customHeadersRaw = customHeadersRaw,
            jellyfinDeviceId = effDeviceId
        )
        val response = try {
            executeWithEmbyFallback(
                baseUrl = cleanBase,
                pathAndQuery = "/QuickConnect/Initiate",
                method = "POST",
                config = tempCfg,
                includeToken = false,
                deviceId = effDeviceId,
                jsonBody = "{}",
                connectTimeoutMs = 6_000,
                readTimeoutMs = 10_000
            )
        } catch (http: JellyfinHttpException) {
            if (http.statusCode == 401 || http.statusCode == 404 || http.statusCode == 405) {
                throw JellyfinQuickConnectDisabledException()
            }
            throw http
        }
        val state = JellyfinJsonParsers.parseQuickConnectState(response)
        if (state.secret.isBlank() || state.code.isBlank()) {
            throw JellyfinQuickConnectDisabledException()
        }
        state
    }

    suspend fun pollQuickConnectState(
        rawBaseUrl: String,
        secret: String,
        pinnedFingerprint: String = "",
        customHeadersRaw: String = "",
        deviceId: String? = null
    ): JellyfinQuickConnectState = withContext(Dispatchers.IO) {
        val cleanBase = JellyfinProtocol.normalizeBaseUrl(rawBaseUrl)
        val effDeviceId = JellyfinAuthHeaderBuilder.ensureDeviceId(deviceId)
        val tempCfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.JELLYFIN,
            tier1LocalUrl = cleanBase,
            pinnedHostFingerprint = pinnedFingerprint,
            customHeadersRaw = customHeadersRaw,
            jellyfinDeviceId = effDeviceId
        )
        val raw = executeWithEmbyFallback(
            baseUrl = cleanBase,
            pathAndQuery = "/QuickConnect/Connect?secret=${JellyfinProtocol.urlEncode(secret)}",
            method = "GET",
            config = tempCfg,
            includeToken = false,
            deviceId = effDeviceId,
            connectTimeoutMs = 5_000,
            readTimeoutMs = 8_000
        )
        JellyfinJsonParsers.parseQuickConnectState(raw)
    }

    suspend fun authenticateWithQuickConnect(
        rawBaseUrl: String,
        secret: String,
        pinnedFingerprint: String = "",
        customHeadersRaw: String = "",
        deviceId: String? = null
    ): JellyfinAuthSession = withContext(Dispatchers.IO) {
        val cleanBase = JellyfinProtocol.normalizeBaseUrl(rawBaseUrl)
        val effDeviceId = JellyfinAuthHeaderBuilder.ensureDeviceId(deviceId)
        val body = """{"Secret":"${ImmichJson.escapeString(secret)}"}"""
        val tempCfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.JELLYFIN,
            tier1LocalUrl = cleanBase,
            pinnedHostFingerprint = pinnedFingerprint,
            customHeadersRaw = customHeadersRaw,
            jellyfinDeviceId = effDeviceId
        )
        val raw = executeWithEmbyFallback(
            baseUrl = cleanBase,
            pathAndQuery = "/Users/AuthenticateWithQuickConnect",
            method = "POST",
            config = tempCfg,
            includeToken = false,
            deviceId = effDeviceId,
            jsonBody = body,
            connectTimeoutMs = 6_000,
            readTimeoutMs = 12_000
        )
        JellyfinJsonParsers.parseAuthSession(raw)
    }

    suspend fun awaitQuickConnectAndSave(
        draftConfig: RemoteServiceConfig,
        initialState: JellyfinQuickConnectState,
        isCancelled: () -> Boolean,
        timeoutMs: Long = 180_000L,
        pollIntervalMs: Long = 2_000L
    ): JellyfinAuthSession {
        val rawBase = draftConfig.tier1LocalUrl.trim().ifBlank { draftConfig.tier2HostedUrl.trim() }
        val deviceId = JellyfinAuthHeaderBuilder.ensureDeviceId(draftConfig.jellyfinDeviceId)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            delay(pollIntervalMs)
            if (isCancelled()) break
            val polled = runCatching {
                pollQuickConnectState(
                    rawBaseUrl = rawBase,
                    secret = initialState.secret,
                    pinnedFingerprint = draftConfig.pinnedHostFingerprint,
                    customHeadersRaw = draftConfig.customHeadersRaw,
                    deviceId = deviceId
                )
            }.getOrNull() ?: continue
            if (polled.authenticated) {
                val session = authenticateWithQuickConnect(
                    rawBaseUrl = rawBase,
                    secret = initialState.secret,
                    pinnedFingerprint = draftConfig.pinnedHostFingerprint,
                    customHeadersRaw = draftConfig.customHeadersRaw,
                    deviceId = deviceId
                )
                val updated = draftConfig.copy(
                    isEnabled = true,
                    apiKeyOrToken = session.accessToken,
                    jellyfinUserId = session.userId,
                    jellyfinDeviceId = deviceId,
                    username = session.userName.ifBlank { draftConfig.username },
                    password = ""
                )
                configRepository.saveConfig(updated)
                endpointResolver.resolve(RemoteServiceId.JELLYFIN, configOverride = updated)
                return session
            }
        }
        throw CancellationException("Quick Connect timed out or was cancelled.")
    }

    suspend fun getSystemInfo(configOverride: RemoteServiceConfig? = null): JellyfinSystemInfo =
        withContext(Dispatchers.IO) {
            val target = resolveTarget(configOverride, requireToken = false)
            val raw = executeWithEmbyFallback(
                baseUrl = target.baseUrl,
                pathAndQuery = if (target.config.apiKeyOrToken.isNotBlank()) "/System/Info" else "/System/Info/Public",
                method = "GET",
                config = target.config,
                includeToken = target.config.apiKeyOrToken.isNotBlank(),
                deviceId = target.deviceId
            )
            JellyfinJsonParsers.parseSystemInfo(raw)
        }

    suspend fun ensureUserIdResolved(configOverride: RemoteServiceConfig? = null): String =
        withContext(Dispatchers.IO) {
            val target = resolveTarget(configOverride)
            val cached = target.config.jellyfinUserId.trim()
            if (cached.isNotEmpty()) return@withContext cached
            val raw = executeWithEmbyFallback(
                baseUrl = target.baseUrl,
                pathAndQuery = "/Users/Me",
                method = "GET",
                config = target.config,
                includeToken = true,
                deviceId = target.deviceId
            )
            val resolved = JellyfinJsonParsers.parseUserId(raw)
                ?: throw JellyfinHttpException(401, "Unable to resolve signed-in Jellyfin user profile.")
            configRepository.updateConfig(RemoteServiceId.JELLYFIN) { it.copy(jellyfinUserId = resolved) }
            resolved
        }

    suspend fun getViews(): List<JellyfinLibraryView> = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val userId = ensureUserIdResolved(target.config)
        val raw = executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = "/Users/${JellyfinProtocol.urlEncode(userId)}/Views",
            method = "GET",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId
        )
        JellyfinJsonParsers.parseViews(raw)
    }

    suspend fun getContinueWatching(limit: Int = 24): List<JellyfinMediaItem> = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val userId = ensureUserIdResolved(target.config)
        val path = "/Users/${JellyfinProtocol.urlEncode(userId)}/Items/Resume" +
            "?Limit=$limit&MediaTypes=Video&Fields=$COMMON_FIELDS&EnableImageTypes=Primary,Backdrop,Thumb"
        val raw = executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = path,
            method = "GET",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId
        )
        JellyfinJsonParsers.parseItemsEnvelope(raw)
    }

    suspend fun getNextUp(limit: Int = 24): List<JellyfinMediaItem> = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val userId = ensureUserIdResolved(target.config)
        val path = "/Shows/NextUp?UserId=${JellyfinProtocol.urlEncode(userId)}" +
            "&Limit=$limit&Fields=$COMMON_FIELDS&EnableImageTypes=Primary,Backdrop,Thumb"
        val raw = executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = path,
            method = "GET",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId
        )
        JellyfinJsonParsers.parseItemsEnvelope(raw)
    }

    suspend fun getItems(
        parentId: String? = null,
        includeItemTypes: String? = null,
        recursive: Boolean = true,
        sortBy: String = "SortName",
        sortOrder: String = "Ascending",
        limit: Int = 100
    ): List<JellyfinMediaItem> = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val userId = ensureUserIdResolved(target.config)
        val params = buildList {
            add("Recursive=$recursive")
            add("SortBy=$sortBy")
            add("SortOrder=$sortOrder")
            add("Limit=${limit.coerceIn(1, 250)}")
            add("Fields=$COMMON_FIELDS")
            add("EnableImageTypes=Primary,Backdrop,Thumb")
            if (!parentId.isNullOrBlank()) add("ParentId=${JellyfinProtocol.urlEncode(parentId)}")
            if (!includeItemTypes.isNullOrBlank()) add("IncludeItemTypes=${JellyfinProtocol.urlEncode(includeItemTypes)}")
        }.joinToString("&")
        val raw = executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = "/Users/${JellyfinProtocol.urlEncode(userId)}/Items?$params",
            method = "GET",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId
        )
        JellyfinJsonParsers.parseItemsEnvelope(raw)
    }

    suspend fun getCollections(limit: Int = 100): List<JellyfinMediaItem> =
        getItems(includeItemTypes = "BoxSet", recursive = true, limit = limit)

    suspend fun getSeasons(seriesId: String): List<JellyfinMediaItem> = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val userId = ensureUserIdResolved(target.config)
        val path = "/Shows/${JellyfinProtocol.urlEncode(seriesId)}/Seasons" +
            "?UserId=${JellyfinProtocol.urlEncode(userId)}&Fields=$COMMON_FIELDS"
        val raw = executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = path,
            method = "GET",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId
        )
        JellyfinJsonParsers.parseItemsEnvelope(raw)
    }

    suspend fun getEpisodes(seriesId: String, seasonId: String? = null): List<JellyfinMediaItem> =
        withContext(Dispatchers.IO) {
            val target = resolveTarget()
            val userId = ensureUserIdResolved(target.config)
            val params = buildList {
                add("UserId=${JellyfinProtocol.urlEncode(userId)}")
                add("Fields=$COMMON_FIELDS")
                if (!seasonId.isNullOrBlank()) add("SeasonId=${JellyfinProtocol.urlEncode(seasonId)}")
            }.joinToString("&")
            val raw = executeWithEmbyFallback(
                baseUrl = target.baseUrl,
                pathAndQuery = "/Shows/${JellyfinProtocol.urlEncode(seriesId)}/Episodes?$params",
                method = "GET",
                config = target.config,
                includeToken = true,
                deviceId = target.deviceId
            )
            JellyfinJsonParsers.parseItemsEnvelope(raw)
        }

    suspend fun searchItems(query: String, limit: Int = 60): List<JellyfinMediaItem> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext emptyList()
            val target = resolveTarget()
            val userId = ensureUserIdResolved(target.config)
            val path = "/Users/${JellyfinProtocol.urlEncode(userId)}/Items" +
                "?SearchTerm=${JellyfinProtocol.urlEncode(trimmed)}&Recursive=true" +
                "&IncludeItemTypes=Movie,Series,Episode,BoxSet,Video,TvChannel" +
                "&Limit=$limit&Fields=$COMMON_FIELDS"
            val raw = executeWithEmbyFallback(
                baseUrl = target.baseUrl,
                pathAndQuery = path,
                method = "GET",
                config = target.config,
                includeToken = true,
                deviceId = target.deviceId
            )
            JellyfinJsonParsers.parseItemsEnvelope(raw)
        }

    suspend fun getLiveTvChannels(limit: Int = 120): List<JellyfinMediaItem> =
        withContext(Dispatchers.IO) {
            val target = resolveTarget()
            val userId = ensureUserIdResolved(target.config)
            val path = "/LiveTv/Channels?UserId=${JellyfinProtocol.urlEncode(userId)}" +
                "&Limit=$limit&Fields=Overview,PrimaryImageAspectRatio,ChannelInfo&AddCurrentProgram=true"
            val raw = executeWithEmbyFallback(
                baseUrl = target.baseUrl,
                pathAndQuery = path,
                method = "GET",
                config = target.config,
                includeToken = true,
                deviceId = target.deviceId
            )
            JellyfinJsonParsers.parseItemsEnvelope(raw)
        }

    suspend fun getItemDetails(itemId: String): JellyfinMediaItem? = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val userId = ensureUserIdResolved(target.config)
        val raw = executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = "/Users/${JellyfinProtocol.urlEncode(userId)}/Items/${JellyfinProtocol.urlEncode(itemId)}",
            method = "GET",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId
        )
        val obj = ImmichJson.parse(raw) as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
            ?: return@withContext null
        JellyfinJsonParsers.parseMediaItem(obj)
    }

    suspend fun getPlaybackInfo(
        itemId: String,
        maxStreamingBitrateBps: Long,
        audioStreamIndex: Int? = null,
        subtitleStreamIndex: Int? = null,
        forceTranscode: Boolean = false
    ): Pair<ResolvedTarget, JellyfinPlaybackInfoResponse> = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val userId = ensureUserIdResolved(target.config)
        val requestJson = JellyfinPlaybackSelector.buildPlaybackInfoRequestJson(
            maxStreamingBitrateBps = maxStreamingBitrateBps,
            audioStreamIndex = audioStreamIndex,
            subtitleStreamIndex = subtitleStreamIndex,
            forceTranscode = forceTranscode
        )
        val raw = executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = "/Items/${JellyfinProtocol.urlEncode(itemId)}/PlaybackInfo?UserId=${JellyfinProtocol.urlEncode(userId)}",
            method = "POST",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId,
            jsonBody = requestJson,
            connectTimeoutMs = 6_000,
            readTimeoutMs = 15_000
        )
        target to JellyfinJsonParsers.parsePlaybackInfo(raw)
    }

    suspend fun reportPlaybackStart(
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String
    ) = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val body = buildPlaybackEventJson(itemId, mediaSourceId, playSessionId, positionTicks, playMethod, isPaused = false)
        executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = "/Sessions/Playing",
            method = "POST",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId,
            jsonBody = body
        )
    }

    suspend fun reportPlaybackProgress(
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String,
        isPaused: Boolean
    ) = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val body = buildPlaybackEventJson(itemId, mediaSourceId, playSessionId, positionTicks, playMethod, isPaused)
        executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = "/Sessions/Playing/Progress",
            method = "POST",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId,
            jsonBody = body
        )
    }

    suspend fun reportPlaybackStopped(
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String
    ) = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val body = buildPlaybackEventJson(itemId, mediaSourceId, playSessionId, positionTicks, playMethod, isPaused = true)
        executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = "/Sessions/Playing/Stopped",
            method = "POST",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId,
            jsonBody = body
        )
    }

    suspend fun stopActiveEncodings(playSessionId: String) = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        runCatching {
            executeWithEmbyFallback(
                baseUrl = target.baseUrl,
                pathAndQuery = "/Videos/ActiveEncodings?deviceId=${JellyfinProtocol.urlEncode(target.deviceId)}" +
                    "&playSessionId=${JellyfinProtocol.urlEncode(playSessionId)}",
                method = "DELETE",
                config = target.config,
                includeToken = true,
                deviceId = target.deviceId
            )
        }
    }

    suspend fun setItemPlayed(itemId: String, played: Boolean) = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val userId = ensureUserIdResolved(target.config)
        executeWithEmbyFallback(
            baseUrl = target.baseUrl,
            pathAndQuery = "/Users/${JellyfinProtocol.urlEncode(userId)}/PlayedItems/${JellyfinProtocol.urlEncode(itemId)}",
            method = if (played) "POST" else "DELETE",
            config = target.config,
            includeToken = true,
            deviceId = target.deviceId,
            jsonBody = if (played) "{}" else null
        )
    }

    suspend fun <T> fetchImageStream(
        request: ParsedJellyfinImageUri,
        block: (InputStream, String?) -> T
    ): T = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val path = when (request) {
            is ParsedJellyfinImageUri.ItemImage -> buildString {
                append("/Items/").append(JellyfinProtocol.urlEncode(request.itemId))
                append("/Images/").append(JellyfinProtocol.urlEncode(request.imageType))
                append("?maxWidth=").append(request.maxWidth)
                append("&quality=88")
                if (!request.tag.isNullOrBlank()) {
                    append("&tag=").append(JellyfinProtocol.urlEncode(request.tag))
                }
            }
            is ParsedJellyfinImageUri.TrickplaySheet -> buildString {
                append("/Videos/").append(JellyfinProtocol.urlEncode(request.itemId))
                append("/Trickplay/").append(request.width)
                append('/').append(request.sheetIndex).append(".jpg")
                if (!request.mediaSourceId.isNullOrBlank()) {
                    append("?mediaSourceId=").append(JellyfinProtocol.urlEncode(request.mediaSourceId))
                }
            }
        }
        val headers = JellyfinAuthHeaderBuilder.buildHeaders(target.config, includeToken = true, deviceIdOverride = target.deviceId)
        val conn = openConnection(
            urlStr = "${target.baseUrl}$path",
            method = "GET",
            config = target.config,
            headers = headers,
            connectTimeoutMs = if (target.tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) 3_500 else 8_000,
            readTimeoutMs = 20_000
        )
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw JellyfinHttpException(code, "Image HTTP $code")
            }
            val contentType = conn.contentType?.substringBefore(';')?.trim()
            conn.inputStream.use { stream -> block(stream, contentType) }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    suspend fun downloadDirectStream(
        itemId: String,
        mediaSourceId: String,
        container: String,
        output: OutputStream,
        offsetBytes: Long = 0L,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long = transferPolicy.withTransferPermit(
        serviceId = RemoteServiceId.JELLYFIN,
        direction = TransferDirection.DOWNLOAD,
        sessionKey = RemoteServiceId.JELLYFIN.id
    ) {
        withContext(Dispatchers.IO) {
            val target = resolveTarget()
            val safeExt = container.lowercase().replace(Regex("[^a-z0-9]"), "").ifBlank { "mp4" }
            val url = "${target.baseUrl}/Videos/${JellyfinProtocol.urlEncode(itemId)}/stream.$safeExt" +
                "?Static=true&mediaSourceId=${JellyfinProtocol.urlEncode(mediaSourceId)}"
            val headers = JellyfinAuthHeaderBuilder.buildHeaders(target.config, includeToken = true, deviceIdOverride = target.deviceId)
            val conn = openConnection(
                urlStr = url,
                method = "GET",
                config = target.config,
                headers = headers,
                connectTimeoutMs = 10_000,
                readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(RemoteServiceId.JELLYFIN, 0L).toInt()
            )
            if (offsetBytes > 0L) {
                conn.setRequestProperty("Range", "bytes=$offsetBytes-")
            }
            try {
                val code = conn.responseCode
                if (code !in setOf(200, 206)) {
                    throw JellyfinHttpException(code, "Download HTTP $code")
                }
                val contentLen = conn.contentLengthLong.coerceAtLeast(0L)
                val expectedTotal = if (code == 206 && contentLen > 0L) offsetBytes + contentLen else contentLen
                var written = if (code == 206) offsetBytes else 0L
                val buffer = ByteArray(64 * 1024)
                var lastReportMs = 0L
                conn.inputStream.use { input ->
                    while (!isCancelled()) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            output.write(buffer, 0, read)
                            written += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 250L) {
                                lastReportMs = now
                                onProgress(written, expectedTotal)
                            }
                        }
                    }
                }
                output.flush()
                onProgress(written, expectedTotal)
                val delta = (written - if (code == 206) offsetBytes else 0L).coerceAtLeast(0L)
                if (delta > 0L) {
                    runCatching {
                        quotaMonitor?.recordTransferCompleted(
                            serviceId = RemoteServiceId.JELLYFIN,
                            downloadedBytes = delta
                        )
                    }
                }
                written
            } finally {
                runCatching { conn.disconnect() }
            }
        }
    }

    suspend fun downloadSubtitleBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        val target = resolveTarget()
        val headers = JellyfinAuthHeaderBuilder.buildHeaders(target.config, includeToken = true, deviceIdOverride = target.deviceId)
        val conn = openConnection(
            urlStr = JellyfinAuthHeaderBuilder.stripApiKeyQueryParam(url),
            method = "GET",
            config = target.config,
            headers = headers,
            connectTimeoutMs = 6_000,
            readTimeoutMs = 15_000
        )
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw JellyfinHttpException(code, "Subtitle HTTP $code")
            }
            conn.inputStream.use { it.readBytes() }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    suspend fun resolveTarget(
        configOverride: RemoteServiceConfig? = null,
        requireToken: Boolean = true
    ): ResolvedTarget {
        val config = configOverride ?: configRepository.getConfig(RemoteServiceId.JELLYFIN)
        if (!config.isEnabled || !config.hasAnyEndpoint || (requireToken && config.apiKeyOrToken.isBlank())) {
            throw JellyfinNotConfiguredException()
        }
        var snap = endpointResolver.getSnapshot(RemoteServiceId.JELLYFIN)
        if (!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
            snap = endpointResolver.resolve(RemoteServiceId.JELLYFIN, configOverride = config)
        }
        val activeBase = snap.activeBaseUrl?.takeIf { snap.state.isReachable && it.isNotBlank() }
            ?.let(JellyfinProtocol::normalizeBaseUrl)
            ?: throw JellyfinUnreachableException(
                SensitiveErrorSanitizer.sanitizeMessage(snap.statusMessage).orEmpty()
                    .ifBlank { "Jellyfin / Emby server unreachable." }
            )
        val deviceId = if (config.jellyfinDeviceId.isNotBlank()) {
            config.jellyfinDeviceId
        } else {
            val generated = JellyfinAuthHeaderBuilder.ensureDeviceId(null)
            runCatching {
                configRepository.updateConfig(RemoteServiceId.JELLYFIN) { it.copy(jellyfinDeviceId = generated) }
            }
            generated
        }
        return ResolvedTarget(
            config = config.copy(jellyfinDeviceId = deviceId),
            baseUrl = activeBase,
            tierState = snap.state,
            deviceId = deviceId
        )
    }

    private fun buildPlaybackEventJson(
        itemId: String,
        mediaSourceId: String,
        playSessionId: String,
        positionTicks: Long,
        playMethod: String,
        isPaused: Boolean
    ): String = buildString {
        append('{')
        append("\"ItemId\":\"").append(ImmichJson.escapeString(itemId)).append('"')
        if (mediaSourceId.isNotBlank()) {
            append(",\"MediaSourceId\":\"").append(ImmichJson.escapeString(mediaSourceId)).append('"')
        }
        if (playSessionId.isNotBlank()) {
            append(",\"PlaySessionId\":\"").append(ImmichJson.escapeString(playSessionId)).append('"')
        }
        append(",\"PositionTicks\":").append(positionTicks.coerceAtLeast(0L))
        append(",\"PlayMethod\":\"").append(ImmichJson.escapeString(playMethod.ifBlank { "DirectPlay" })).append('"')
        append(",\"IsPaused\":").append(isPaused)
        append(",\"CanSeek\":true")
        append('}')
    }

    private fun executeWithEmbyFallback(
        baseUrl: String,
        pathAndQuery: String,
        method: String,
        config: RemoteServiceConfig,
        includeToken: Boolean,
        deviceId: String,
        jsonBody: String? = null,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 20_000
    ): String {
        val cleanBase = JellyfinProtocol.normalizeBaseUrl(baseUrl)
        val headers = JellyfinAuthHeaderBuilder.buildHeaders(
            config = config,
            includeToken = includeToken,
            deviceIdOverride = deviceId
        )
        return try {
            executeRaw("$cleanBase$pathAndQuery", method, config, headers, jsonBody, connectTimeoutMs, readTimeoutMs)
        } catch (http: JellyfinHttpException) {
            if (http.statusCode == 404 && !cleanBase.endsWith("/emby", ignoreCase = true)) {
                executeRaw("$cleanBase/emby$pathAndQuery", method, config, headers, jsonBody, connectTimeoutMs, readTimeoutMs)
            } else {
                throw http
            }
        }
    }

    private fun executeRaw(
        fullUrl: String,
        method: String,
        config: RemoteServiceConfig,
        headers: Map<String, String>,
        jsonBody: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): String {
        val conn = openConnection(fullUrl, method, config, headers, connectTimeoutMs, readTimeoutMs)
        return try {
            if (jsonBody != null && method in setOf("POST", "PUT", "PATCH")) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val safeMsg = SensitiveErrorSanitizer.sanitizeMessage(body)?.take(160).orEmpty()
                throw JellyfinHttpException(status, "HTTP $status ${safeMsg.ifBlank { "" }}".trim())
            }
            body
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun openConnection(
        urlStr: String,
        method: String,
        config: RemoteServiceConfig,
        headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): HttpURLConnection {
        return (URL(urlStr).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection) {
                RemoteTlsPinning.applyToHttpsConnection(
                    conn = this,
                    pinnedFingerprint = config.pinnedHostFingerprint,
                    useClassicalTlsFallback = config.useClassicalTlsFallback
                )
            }
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json, */*")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
    }

    companion object {
        private const val COMMON_FIELDS =
            "Overview,PrimaryImageAspectRatio,MediaSources,MediaStreams,Trickplay,Genres,RunTimeTicks,UserData"
    }
}
