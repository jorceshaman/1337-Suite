package com.danielsapps.suite1337.core.remote.nextcloud

import com.danielsapps.suite1337.core.storage.BoundedStreams
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.protocols.RemoteEndpointHelper
import com.danielsapps.suite1337.core.remote.protocols.ResolvedRemoteEndpoint
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Pure-Kotlin Nextcloud OCS v2, Login Flow v2, Shares, Activity, Previews, Notes REST v1 &
 * TaskProcessing client routed through [TwoTierEndpointResolver] (`1.5s` LAN -> `5s` Remote Web)
 * and [NetworkChangeMonitor].
 */
class NextcloudOcsClient(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val quotaMonitor: ServiceQuotaMonitor,
    networkChangeMonitor: NetworkChangeMonitor? = null,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val _capabilitiesFlow = MutableStateFlow<NextcloudCapabilities?>(null)
    val capabilitiesFlow: StateFlow<NextcloudCapabilities?> = _capabilitiesFlow.asStateFlow()

    private val _userQuotaFlow = MutableStateFlow<NextcloudUserQuota?>(null)
    val userQuotaFlow: StateFlow<NextcloudUserQuota?> = _userQuotaFlow.asStateFlow()

    @Volatile
    private var cachedUserId: String? = null

    init {
        networkChangeMonitor?.registerWakeQueueListener {
            // Invalidate stale cached tier metadata whenever network topology changes
            cachedUserId = null
        }
    }

    fun clearSessionCache() {
        _capabilitiesFlow.value = null
        _userQuotaFlow.value = null
        cachedUserId = null
    }

    suspend fun resolveServerEndpoint(forceRefresh: Boolean = false): ResolvedRemoteEndpoint {
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = RemoteServiceId.NEXTCLOUD,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            forceRefresh = forceRefresh
        )
        return resolved.copy(activeUrl = NextcloudUrlUtils.normalizeServerRoot(resolved.activeUrl))
    }

    suspend fun resolveUserId(forceRefresh: Boolean = false): String {
        if (!forceRefresh) {
            cachedUserId?.takeIf { it.isNotBlank() }?.let { return it }
        }
        val cfg = serverConfigRepository.getConfig(RemoteServiceId.NEXTCLOUD)
        val userFromQuota = runCatching { fetchUserAndPublishQuota().userId }.getOrNull()
        if (!userFromQuota.isNullOrBlank()) {
            cachedUserId = userFromQuota
            return userFromQuota
        }
        val fallback = cfg.username.trim()
        if (fallback.isBlank()) throw NextcloudNotConfiguredException()
        cachedUserId = fallback
        return fallback
    }

    // ---- Login Flow v2 ----

    suspend fun initiateLoginFlowV2(
        rawServerUrl: String,
        pinnedHostFingerprint: String = ""
    ): NextcloudLoginFlowSession = withContext(Dispatchers.IO) {
        val candidates = SmartEndpointNormalizer.candidateProbeUrls(
            serviceId = RemoteServiceId.NEXTCLOUD,
            rawInput = rawServerUrl,
            tier = 1
        ).map { NextcloudUrlUtils.normalizeServerRoot(it) }.filter { it.isNotBlank() }.distinct()
        if (candidates.isEmpty()) throw NextcloudNotConfiguredException("Enter a Nextcloud server URL first.")
        var lastError: Throwable? = null
        for (root in candidates) {
            try {
                val initUrl = NextcloudUrlUtils.loginFlowInitUrl(root)
                val resp = executeRequest(
                    method = "POST",
                    url = initUrl,
                    headers = mapOf(
                        "OCS-APIRequest" to "true",
                        "Accept" to "application/json"
                    ),
                    bodyBytes = ByteArray(0),
                    config = RemoteServiceConfig(
                        serviceId = RemoteServiceId.NEXTCLOUD,
                        pinnedHostFingerprint = pinnedHostFingerprint
                    ),
                    isLocalTier = isLikelyLocalUrl(root),
                    includeAuth = false
                )
                if (resp.statusCode !in 200..299) {
                    lastError = NextcloudOcsException(
                        httpStatusCode = resp.statusCode,
                        message = "Login Flow v2 init failed (${resp.statusCode})"
                    )
                    continue
                }
                val parsed = NextcloudJsonCodec.parseLoginFlowInit(root, resp.bodyText())
                if (parsed != null) return@withContext parsed
                lastError = NextcloudOcsException(500, null, "Malformed Login Flow v2 response from server.")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: NextcloudOcsException(503, null, "Could not reach Nextcloud server.")
    }

    suspend fun pollLoginFlowV2Once(
        session: NextcloudLoginFlowSession,
        pinnedHostFingerprint: String = ""
    ): NextcloudLoginFlowCredentials? = withContext(Dispatchers.IO) {
        val formBody = "token=${NextcloudUrlUtils.encodeQuery(session.pollToken)}"
            .toByteArray(StandardCharsets.UTF_8)
        val resp = executeRequest(
            method = "POST",
            url = session.pollEndpoint,
            headers = mapOf(
                "Content-Type" to "application/x-www-form-urlencoded",
                "Accept" to "application/json"
            ),
            bodyBytes = formBody,
            config = RemoteServiceConfig(
                serviceId = RemoteServiceId.NEXTCLOUD,
                pinnedHostFingerprint = pinnedHostFingerprint
            ),
            isLocalTier = isLikelyLocalUrl(session.pollEndpoint),
            includeAuth = false
        )
        when (resp.statusCode) {
            in 200..299 -> NextcloudJsonCodec.parseLoginFlowPoll(resp.bodyText())
            404 -> null // User has not finished approving in the browser yet
            410 -> throw NextcloudLoginExpiredException()
            else -> throw NextcloudOcsException(
                httpStatusCode = resp.statusCode,
                message = "Login Flow v2 poll failed (${resp.statusCode})"
            )
        }
    }

    suspend fun awaitLoginFlowV2AndSave(
        session: NextcloudLoginFlowSession,
        existingConfig: RemoteServiceConfig,
        pollIntervalMs: Long = 2_000L,
        maxWaitMs: Long = 300_000L,
        isCancelled: () -> Boolean = { false }
    ): NextcloudLoginFlowCredentials {
        val deadline = clockMs() + maxWaitMs
        while (clockMs() < deadline) {
            if (isCancelled()) throw CancellationException("Nextcloud Login Flow cancelled")
            val creds = pollLoginFlowV2Once(session, existingConfig.pinnedHostFingerprint)
            if (creds != null) {
                val root = creds.serverRootUrl.ifBlank { session.serverRootUrl }
                val isLocal = isLikelyLocalUrl(root)
                val updated = existingConfig.copy(
                    serviceId = RemoteServiceId.NEXTCLOUD,
                    isEnabled = true,
                    tier1LocalUrl = if (isLocal) root else existingConfig.tier1LocalUrl,
                    tier2HostedUrl = if (!isLocal) root else existingConfig.tier2HostedUrl,
                    username = creds.loginName,
                    password = creds.appPassword,
                    apiKeyOrToken = "",
                    updatedAtMs = clockMs()
                )
                serverConfigRepository.saveConfig(updated)
                cachedUserId = creds.loginName
                runCatching { endpointResolver.resolve(RemoteServiceId.NEXTCLOUD, configOverride = updated) }
                runCatching { fetchCapabilities(forceRefresh = true) }
                runCatching { fetchUserAndPublishQuota() }
                return creds
            }
            delay(pollIntervalMs)
        }
        throw NextcloudLoginExpiredException()
    }

    fun launchBrowserOrCustomTab(context: Context, loginUrl: String): Result<Unit> = runCatching {
        val uri = Uri.parse(loginUrl)
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        require(scheme == "https" || scheme == "http") { "Refused non-HTTP Nextcloud login URL." }
        val customTabIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtras(
                android.os.Bundle().apply {
                    putBinder("android.support.customtabs.extra.SESSION", null)
                }
            )
            putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
        }
        context.startActivity(customTabIntent)
    }

    /**
     * Calls `DELETE /ocs/v2.php/core/apppassword` when disconnecting/removing the Nextcloud account.
     * Returns `true` if the server revoked the app password, `false` if offline/unreachable.
     */
    suspend fun revokeAppPasswordOnDisconnect(): Boolean {
        val cfg = serverConfigRepository.getConfig(RemoteServiceId.NEXTCLOUD)
        if (!cfg.hasSavedCredentials) {
            clearSessionCache()
            return false
        }
        return try {
            val resolved = resolveServerEndpoint(forceRefresh = false)
            val resp = executeRequest(
                method = "DELETE",
                url = NextcloudUrlUtils.deleteAppPasswordUrl(resolved.activeUrl),
                headers = defaultOcsHeaders(),
                bodyBytes = null,
                config = resolved.config,
                isLocalTier = resolved.isLocalTier,
                includeAuth = true
            )
            clearSessionCache()
            resp.statusCode in 200..299
        } catch (_: Throwable) {
            clearSessionCache()
            false
        }
    }

    // ---- Capabilities & User Quota ----

    suspend fun fetchCapabilities(forceRefresh: Boolean = false): NextcloudCapabilities {
        val cached = _capabilitiesFlow.value
        val now = clockMs()
        if (!forceRefresh && cached != null && (now - cached.fetchedAtMs) < CAPABILITIES_CACHE_TTL_MS) {
            return cached
        }
        val resp = executeOcsWithFailover("GET", { root -> NextcloudUrlUtils.capabilitiesUrl(root) })
        val parsed = NextcloudJsonCodec.parseCapabilitiesResponse(resp.bodyText(), nowMs = now)
        val caps = parsed.ocs.data ?: throw NextcloudOcsException(
            httpStatusCode = resp.statusCode,
            ocsStatusCode = parsed.ocs.meta.statuscode,
            message = parsed.ocs.meta.message.ifBlank { "Unable to load Nextcloud capabilities." }
        )
        _capabilitiesFlow.value = caps
        return caps
    }

    suspend fun fetchUserAndPublishQuota(): NextcloudUserQuota {
        val resp = executeOcsWithFailover("GET", { root -> NextcloudUrlUtils.userInfoUrl(root) })
        val parsed = NextcloudJsonCodec.parseUserQuotaResponse(resp.bodyText())
        val quota = parsed.ocs.data ?: throw NextcloudOcsException(
            httpStatusCode = resp.statusCode,
            ocsStatusCode = parsed.ocs.meta.statuscode,
            message = parsed.ocs.meta.message.ifBlank { "Unable to load Nextcloud user quota." }
        )
        if (quota.userId.isNotBlank()) cachedUserId = quota.userId
        _userQuotaFlow.value = quota
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = RemoteServiceId.NEXTCLOUD,
            usedBytes = quota.usedBytes,
            totalBytes = if (quota.isUnlimited) null else quota.totalBytes,
            availableBytes = if (quota.isUnlimited) null else quota.freeBytes,
            note = if (quota.isUnlimited) "Unlimited" else "Nextcloud"
        )
        return quota
    }

    // ---- OCS File Sharing & Activity ----

    suspend fun listSharesForPath(path: String, reshares: Boolean = true): List<NextcloudShare> {
        val resp = executeOcsWithFailover("GET", { root ->
            NextcloudUrlUtils.sharesUrl(root, path = path, reshares = reshares)
        })
        return NextcloudJsonCodec.parseSharesListResponse(resp.bodyText()).ocs.data.orEmpty()
    }

    suspend fun searchSharees(query: String, itemType: String = "file"): List<NextcloudSharee> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val resp = executeOcsWithFailover("GET", { root ->
            NextcloudUrlUtils.shareesUrl(root, search = clean, itemType = itemType)
        })
        return NextcloudJsonCodec.parseShareesResponse(resp.bodyText()).ocs.data.orEmpty()
    }

    suspend fun createShare(request: NextcloudCreateShareRequest): NextcloudShare {
        val body = NextcloudJsonCodec.buildCreateShareFormBody(request)
            .toByteArray(StandardCharsets.UTF_8)
        val resp = executeOcsWithFailover(
            method = "POST",
            urlBuilder = { root -> NextcloudUrlUtils.sharesUrl(root, path = null, reshares = true) },
            bodyBytes = body,
            extraHeaders = mapOf("Content-Type" to "application/x-www-form-urlencoded")
        )
        val parsed = NextcloudJsonCodec.parseSingleShareResponse(resp.bodyText())
        return parsed.ocs.data ?: throw NextcloudOcsException(
            httpStatusCode = resp.statusCode,
            ocsStatusCode = parsed.ocs.meta.statuscode,
            message = parsed.ocs.meta.message.ifBlank { "Unable to create Nextcloud share." }
        )
    }

    suspend fun updateShare(request: NextcloudUpdateShareRequest): NextcloudShare {
        val body = NextcloudJsonCodec.buildUpdateShareFormBody(request)
            .toByteArray(StandardCharsets.UTF_8)
        val resp = executeOcsWithFailover(
            method = "PUT",
            urlBuilder = { root -> NextcloudUrlUtils.shareByIdUrl(root, request.shareId) },
            bodyBytes = body,
            extraHeaders = mapOf("Content-Type" to "application/x-www-form-urlencoded")
        )
        val parsed = NextcloudJsonCodec.parseSingleShareResponse(resp.bodyText())
        return parsed.ocs.data ?: throw NextcloudOcsException(
            httpStatusCode = resp.statusCode,
            ocsStatusCode = parsed.ocs.meta.statuscode,
            message = parsed.ocs.meta.message.ifBlank { "Unable to update Nextcloud share." }
        )
    }

    suspend fun deleteShare(shareId: String): Boolean {
        val resp = executeOcsWithFailover("DELETE", { root ->
            NextcloudUrlUtils.shareByIdUrl(root, shareId)
        })
        return resp.statusCode in 200..299
    }

    suspend fun listActivities(objectId: String? = null, limit: Int = 40): List<NextcloudActivityItem> {
        val resp = executeOcsWithFailover("GET", { root ->
            NextcloudUrlUtils.activityUrl(root, objectId = objectId, limit = limit)
        })
        if (resp.statusCode == 304) return emptyList()
        return NextcloudJsonCodec.parseActivityListResponse(resp.bodyText()).ocs.data.orEmpty()
    }

    // ---- Previews (strictly for remote Coil ImageLoader) ----

    suspend fun <T> fetchPreviewStream(
        fileId: String,
        width: Int = 256,
        height: Int = 256,
        aspectMaintain: Boolean = true,
        consumer: (stream: InputStream, contentType: String?) -> T
    ): T = withContext(Dispatchers.IO) {
        val resolved = resolveServerEndpoint(forceRefresh = false)
        val url = NextcloudUrlUtils.previewUrl(
            rootUrl = resolved.activeUrl,
            fileId = fileId,
            width = width,
            height = height,
            aspectMaintain = aspectMaintain
        )
        val conn = openConnection(
            method = "GET",
            url = url,
            headers = mapOf(
                "OCS-APIRequest" to "true",
                "Accept" to "image/*"
            ),
            config = resolved.config,
            isLocalTier = resolved.isLocalTier,
            includeAuth = true
        )
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw NextcloudOcsException(code, null, "Preview fetch failed ($code)")
            }
            val contentType = conn.contentType?.substringBefore(';')?.trim()
            conn.inputStream.use { stream -> consumer(stream, contentType) }
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    // ---- Nextcloud Notes REST API v1 ----

    suspend fun listNotes(): List<NextcloudNote> {
        val resp = executeOcsWithFailover("GET", { root -> NextcloudUrlUtils.notesBaseUrl(root) })
        return NextcloudJsonCodec.parseNotesList(resp.bodyText())
    }

    suspend fun getNote(noteId: Long): NextcloudNote {
        val resp = executeOcsWithFailover("GET", { root -> "${NextcloudUrlUtils.notesBaseUrl(root)}/$noteId" })
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
            ?: throw NextcloudOcsException(500, null, "Malformed Nextcloud Note response.")
        return NextcloudJsonCodec.parseNoteObject(obj)
            ?: throw NextcloudOcsException(500, null, "Invalid Nextcloud Note payload.")
    }

    suspend fun createNote(title: String, content: String, category: String = "", favorite: Boolean = false): NextcloudNote {
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "title" to title,
                "content" to content,
                "category" to category,
                "favorite" to favorite
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val resp = executeOcsWithFailover(
            method = "POST",
            urlBuilder = { root -> NextcloudUrlUtils.notesBaseUrl(root) },
            bodyBytes = body,
            extraHeaders = mapOf("Content-Type" to "application/json")
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
            ?: throw NextcloudOcsException(500, null, "Malformed created Note response.")
        return NextcloudJsonCodec.parseNoteObject(obj)
            ?: throw NextcloudOcsException(500, null, "Invalid created Note payload.")
    }

    suspend fun updateNote(
        noteId: Long,
        title: String,
        content: String,
        category: String,
        favorite: Boolean,
        ifMatchEtag: String?
    ): NextcloudNote {
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "title" to title,
                "content" to content,
                "category" to category,
                "favorite" to favorite
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json"
        if (!ifMatchEtag.isNullOrBlank()) {
            val cleanEtag = ifMatchEtag.trim()
            headers["If-Match"] = if (cleanEtag.startsWith("\"")) cleanEtag else "\"$cleanEtag\""
        }
        val resp = executeOcsWithFailover(
            method = "PUT",
            urlBuilder = { root -> "${NextcloudUrlUtils.notesBaseUrl(root)}/$noteId" },
            bodyBytes = body,
            extraHeaders = headers,
            acceptedStatuses = emptySet()
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
            ?: throw NextcloudOcsException(500, null, "Malformed updated Note response.")
        return NextcloudJsonCodec.parseNoteObject(obj)
            ?: throw NextcloudOcsException(500, null, "Invalid updated Note payload.")
    }

    suspend fun deleteNote(noteId: Long): Boolean {
        val resp = executeOcsWithFailover("DELETE", { root -> "${NextcloudUrlUtils.notesBaseUrl(root)}/$noteId" })
        return resp.statusCode in 200..299
    }

    // ---- TaskProcessing OCS ----

    suspend fun fetchTaskTypes(): List<NextcloudTaskTypeSpec> {
        val resp = executeOcsWithFailover("GET", { root -> NextcloudUrlUtils.taskProcessingTypesUrl(root) })
        return NextcloudJsonCodec.parseTaskTypesResponse(resp.bodyText()).ocs.data.orEmpty()
    }

    suspend fun scheduleTask(taskTypeId: String, input: Map<String, Any?>): NextcloudScheduledTask {
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "type" to taskTypeId,
                "appId" to "suite1337",
                "input" to input
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val resp = executeOcsWithFailover(
            method = "POST",
            urlBuilder = { root -> NextcloudUrlUtils.taskProcessingScheduleUrl(root) },
            bodyBytes = body,
            extraHeaders = mapOf("Content-Type" to "application/json")
        )
        return NextcloudJsonCodec.parseScheduledTaskResponse(resp.bodyText()).ocs.data
            ?: throw NextcloudOcsException(resp.statusCode, null, "Unable to schedule Nextcloud task.")
    }

    suspend fun getTaskStatus(taskId: Long): NextcloudScheduledTask {
        val resp = executeOcsWithFailover("GET", { root -> NextcloudUrlUtils.taskProcessingTaskUrl(root, taskId) })
        return NextcloudJsonCodec.parseScheduledTaskResponse(resp.bodyText()).ocs.data
            ?: throw NextcloudOcsException(resp.statusCode, null, "Unable to read Nextcloud task status.")
    }

    // ---- Internal HTTP / Failover ----

    data class OcsRawResponse(
        val statusCode: Int,
        val headers: Map<String, List<String>>,
        val bodyBytes: ByteArray
    ) {
        fun bodyText(): String = bodyBytes.toString(StandardCharsets.UTF_8)
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    }

    private suspend fun executeOcsWithFailover(
        method: String,
        urlBuilder: (rootUrl: String) -> String,
        bodyBytes: ByteArray? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        acceptedStatuses: Set<Int> = setOf(304)
    ): OcsRawResponse {
        val resolved = resolveServerEndpoint(forceRefresh = false)
        val headers = defaultOcsHeaders() + extraHeaders
        val firstResp = try {
            withContext(Dispatchers.IO) {
                executeRequest(
                    method = method,
                    url = urlBuilder(resolved.activeUrl),
                    headers = headers,
                    bodyBytes = bodyBytes,
                    config = resolved.config,
                    isLocalTier = resolved.isLocalTier,
                    includeAuth = true
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val refreshed = resolveServerEndpoint(forceRefresh = true)
            withContext(Dispatchers.IO) {
                executeRequest(
                    method = method,
                    url = urlBuilder(refreshed.activeUrl),
                    headers = headers,
                    bodyBytes = bodyBytes,
                    config = refreshed.config,
                    isLocalTier = refreshed.isLocalTier,
                    includeAuth = true
                )
            }
        }
        throwForHttpErrorIfNeeded(firstResp, acceptedStatuses)
        return firstResp
    }

    private fun throwForHttpErrorIfNeeded(resp: OcsRawResponse, acceptedStatuses: Set<Int>) {
        if (resp.statusCode in 200..299 || resp.statusCode in acceptedStatuses) return
        val safeMsg = SensitiveErrorSanitizer.sanitizeMessage(resp.bodyText()).orEmpty().take(300)
        when (resp.statusCode) {
            412 -> throw NextcloudEtagConflictException(
                remoteEtag = resp.header("ETag")?.trim('"'),
                message = "Resource changed on Nextcloud (HTTP 412)"
            )
            423 -> throw NextcloudLockedException("Resource is locked on Nextcloud (HTTP 423)")
            507 -> throw NextcloudQuotaExceededException("Nextcloud storage full (HTTP 507)")
            else -> throw NextcloudOcsException(
                httpStatusCode = resp.statusCode,
                message = "Nextcloud request failed (${resp.statusCode}): $safeMsg"
            )
        }
    }

    private fun executeRequest(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        includeAuth: Boolean,
        redirectsRemaining: Int = 3
    ): OcsRawResponse {
        val uri = URI(url)
        val conn = openConnection(method, url, headers, config, isLocalTier, includeAuth)
        try {
            if (bodyBytes != null && (method == "POST" || method == "PUT" || method == "PATCH")) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(bodyBytes.size)
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 307, 308) && redirectsRemaining > 0) {
                val location = conn.getHeaderField("Location")
                if (!location.isNullOrBlank()) {
                    val redirectUri = uri.resolve(location)
                    if (uri.scheme.equals("https", ignoreCase = true) &&
                        !redirectUri.scheme.equals("https", ignoreCase = true)
                    ) {
                        throw IOException("Blocked unsafe HTTPS to HTTP redirect on Nextcloud.")
                    }
                    val sameOrigin = uri.scheme.equals(redirectUri.scheme, ignoreCase = true) &&
                        uri.host.equals(redirectUri.host, ignoreCase = true) &&
                        effectivePort(uri) == effectivePort(redirectUri)
                    val safeHeaders = if (sameOrigin) {
                        headers
                    } else {
                        headers.filterKeys {
                            !it.equals("Authorization", ignoreCase = true) &&
                                !it.equals("Cookie", ignoreCase = true)
                        }
                    }
                    runCatching { conn.disconnect() }
                    return executeRequest(
                        method = method,
                        url = redirectUri.toString(),
                        headers = safeHeaders,
                        bodyBytes = bodyBytes,
                        config = config,
                        isLocalTier = isLocalTier,
                        includeAuth = includeAuth && sameOrigin,
                        redirectsRemaining = redirectsRemaining - 1
                    )
                }
            }
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { readBounded(it, MAX_OCS_BODY_BYTES) } ?: ByteArray(0)
            val respHeaders = LinkedHashMap<String, List<String>>()
            conn.headerFields?.forEach { (k, v) ->
                if (k != null && v != null) respHeaders[k] = v
            }
            return OcsRawResponse(statusCode = code, headers = respHeaders, bodyBytes = bytes)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun openConnection(
        method: String,
        url: String,
        headers: Map<String, String>,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        includeAuth: Boolean
    ): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) {
            RemoteTlsPinning.applyToHttpsConnection(
                conn = conn,
                pinnedFingerprint = config.pinnedHostFingerprint,
                useClassicalTlsFallback = config.useClassicalTlsFallback
            )
        }
        conn.requestMethod = method
        conn.instanceFollowRedirects = false
        conn.connectTimeout = if (isLocalTier) 1_500 else 5_000
        conn.readTimeout = if (isLocalTier) 20_000 else 35_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        if (includeAuth) {
            val secret = config.effectiveNextcloudSecret
            if (config.username.isNotBlank() && secret.isNotEmpty()) {
                val creds = "${config.username}:$secret".toByteArray(StandardCharsets.UTF_8)
                conn.setRequestProperty("Authorization", "Basic ${Base64.getEncoder().encodeToString(creds)}")
            }
        }
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        return conn
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray =
        BoundedStreams.readOrThrow(input, maxBytes.toLong()) {
            IOException("Nextcloud OCS response exceeded $maxBytes bytes")
        }

    private fun defaultOcsHeaders(): Map<String, String> = mapOf(
        "OCS-APIRequest" to "true",
        "Accept" to "application/json"
    )

    private fun effectivePort(uri: URI): Int =
        if (uri.port > 0) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80

    private fun isLikelyLocalUrl(rawUrl: String): Boolean {
        val host = RemoteEndpointHelper.extractUriHost(rawUrl)?.lowercase(Locale.US).orEmpty()
        return host == "localhost" ||
            host == "127.0.0.1" ||
            host == "::1" ||
            host.startsWith("10.") ||
            host.startsWith("192.168.") ||
            host.endsWith(".local") ||
            Regex("""^172\.(1[6-9]|2\d|3[0-1])\.""").containsMatchIn(host)
    }

    companion object {
        private const val MAX_OCS_BODY_BYTES = 8 * 1024 * 1024
        private const val CAPABILITIES_CACHE_TTL_MS = 10L * 60L * 1000L
        private const val USER_AGENT = "Suite1337-Nextcloud/1.0"
    }
}
