package com.danielsapps.suite1337.core.ai.remote

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.RemoteCapacityCheckResult
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.StandardCharsets

data class PreparedAiPayload(
    val path: String,
    val method: String = "POST",
    val bodyBytes: ByteArray? = null,
    val contentType: String? = null,
    val extraHeaders: Map<String, String> = emptyMap()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PreparedAiPayload) return false
        return path == other.path &&
            method == other.method &&
            (bodyBytes?.contentEquals(other.bodyBytes) ?: (other.bodyBytes == null)) &&
            contentType == other.contentType &&
            extraHeaders == other.extraHeaders
    }

    override fun hashCode(): Int {
        var result = path.hashCode()
        result = 31 * result + method.hashCode()
        result = 31 * result + (bodyBytes?.contentHashCode() ?: 0)
        result = 31 * result + (contentType?.hashCode() ?: 0)
        result = 31 * result + extraHeaders.hashCode()
        return result
    }
}

data class PreparedMultipartPayload(
    val path: String,
    val method: String = "POST",
    val parts: List<MultipartPart>,
    val extraHeaders: Map<String, String> = emptyMap()
)

/**
 * Shared 2-tier HTTP/multipart/JSON remote AI client backed by [ServerConfigRepository],
 * [TwoTierEndpointResolver], [ServiceTransferPolicy], [ServiceQuotaMonitor], and [CloudAiPrivacyGuard].
 *
 * - Always resolves Tier 1 Local LAN first (4096px edge / 64 MiB ceiling for GPU hosts) and
 *   fails over cleanly to Tier 2 Hosted Web (2048px edge / 20 MiB ceiling), rebuilding tier-clamped
 *   payloads automatically on failover.
 * - Honors [ServiceTransferPolicy] concurrency semaphores (e.g., 1/1 GPU mutex for IOPaint/SnapOtter,
 *   2 concurrent slots + RPM pacing for BYOK) and updates [ServiceQuotaMonitor] live slot gauges.
 * - Supports cooperative + immediate socket cancellation via [RemoteAiCancellationToken] and
 *   jittered `429`/`503` `Retry-After` backoff.
 */
class RemoteAiClient(
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    val privacyGuard: CloudAiPrivacyGuard = CloudAiPrivacyGuard(),
    private val transport: RemoteAiHttpTransport = HttpUrlConnectionRemoteAiTransport(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) {

    suspend fun resolveEndpoint(
        serviceId: RemoteServiceId,
        forceRefresh: Boolean = false
    ): ResolvedRemoteAiEndpoint {
        val config = configRepository.getConfig(serviceId)
        if (!config.isEnabled || !config.hasSavedCredentials) {
            throw RemoteAiNotConfiguredException(
                serviceId = serviceId,
                message = "${serviceId.displayName} is disabled or missing saved credentials."
            )
        }
        val tier2Policy = privacyGuard.evaluateServicePolicy(
            serviceId = serviceId,
            config = config,
            activeConnectionState = if (config.hasTier1Endpoint) null else TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            resolvedUrl = if (config.hasTier1Endpoint) null else config.effectiveTier2Url
        )
        if (!config.hasTier1Endpoint && tier2Policy is CloudPrivacyDecision.Blocked) {
            throw RemoteAiPrivacyBlockedException(
                serviceId = serviceId,
                message = tier2Policy.reason,
                requiresUnlock = tier2Policy.requiresUnlock,
                isGlobalPolicyBlocked = tier2Policy.isGlobalPolicyBlocked
            )
        }
        val effectiveResolveConfig = if (tier2Policy is CloudPrivacyDecision.Blocked) {
            config.copy(tier2HostedUrl = "")
        } else {
            config
        }
        var snap = endpointResolver.getSnapshot(serviceId)
        if (forceRefresh || !snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) {
            snap = endpointResolver.resolve(serviceId, configOverride = effectiveResolveConfig)
        }
        if ((!snap.state.isReachable || snap.activeBaseUrl.isNullOrBlank()) &&
            config.wolAutoWakeBeforeJobs &&
            config.hasWolMacAddress
        ) {
            val woke = endpointResolver.ensureAwakeIfConfigured(serviceId, effectiveResolveConfig)
            if (woke) {
                snap = endpointResolver.getSnapshot(serviceId)
            }
        }
        val baseUrl = snap.activeBaseUrl?.takeIf { it.isNotBlank() && snap.state.isReachable }
            ?: run {
                if (tier2Policy is CloudPrivacyDecision.Blocked) {
                    throw RemoteAiPrivacyBlockedException(
                        serviceId = serviceId,
                        message = tier2Policy.reason,
                        requiresUnlock = tier2Policy.requiresUnlock,
                        isGlobalPolicyBlocked = tier2Policy.isGlobalPolicyBlocked
                    )
                }
                throw RemoteAiUnreachableException(
                    serviceId = serviceId,
                    message = snap.statusMessage ?: "${serviceId.displayName} server unreachable"
                )
            }
        val postResolvePolicy = privacyGuard.evaluateServicePolicy(
            serviceId = serviceId,
            config = config,
            activeConnectionState = snap.state,
            resolvedUrl = baseUrl
        )
        if (postResolvePolicy is CloudPrivacyDecision.Blocked) {
            throw RemoteAiPrivacyBlockedException(
                serviceId = serviceId,
                message = postResolvePolicy.reason,
                requiresUnlock = postResolvePolicy.requiresUnlock,
                isGlobalPolicyBlocked = postResolvePolicy.isGlobalPolicyBlocked
            )
        }
        return buildResolvedEndpoint(serviceId, config, baseUrl, snap.state, snap.activeLatencyMs)
    }

    suspend fun validatePayloadAndPrivacy(
        endpoint: ResolvedRemoteAiEndpoint,
        payloadBytes: Long,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false
    ): ResolvedRemoteAiEndpoint {
        when (
            val privacy = privacyGuard.evaluateTarget(
                serviceId = endpoint.serviceId,
                activeConnectionState = endpoint.tierState,
                localPathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                isBatchOrAutoUpload = isBatchOrAutoUpload,
                resolvedUrl = endpoint.baseUrl,
                config = endpoint.config
            )
        ) {
            CloudPrivacyDecision.Allowed -> Unit
            is CloudPrivacyDecision.Blocked -> {
                throw RemoteAiPrivacyBlockedException(
                    serviceId = endpoint.serviceId,
                    message = privacy.reason,
                    requiresUnlock = privacy.requiresUnlock,
                    isGlobalPolicyBlocked = privacy.isGlobalPolicyBlocked
                )
            }
        }

        var activeEndpoint = endpoint
        val activeCeiling = activeEndpoint.maxPayloadBytes
        if (activeEndpoint.tierState == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED &&
            activeCeiling != null &&
            payloadBytes > activeCeiling &&
            activeEndpoint.config.hasTier1Endpoint
        ) {
            val upgraded = endpointResolver.recheckLocalTier1(activeEndpoint.serviceId)
            val upgradedUrl = upgraded.activeBaseUrl
            if (upgraded.state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL && !upgradedUrl.isNullOrBlank()) {
                activeEndpoint = buildResolvedEndpoint(
                    serviceId = activeEndpoint.serviceId,
                    config = activeEndpoint.config,
                    rawBaseUrl = upgradedUrl,
                    tierState = upgraded.state,
                    latencyMs = upgraded.activeLatencyMs
                )
            }
        }

        val currentCeiling = activeEndpoint.maxPayloadBytes
        when (
            val capacity = quotaMonitor.validateRemoteCapacity(
                serviceId = activeEndpoint.serviceId,
                transferBytes = payloadBytes.coerceAtLeast(0L),
                isUpload = payloadBytes > 0L,
                nowMs = clockMs()
            )
        ) {
            RemoteCapacityCheckResult.Allowed -> Unit
            is RemoteCapacityCheckResult.DeferUntilTier1 -> {
                throw RemoteAiPayloadTooLargeException(
                    serviceId = activeEndpoint.serviceId,
                    payloadBytes = payloadBytes,
                    ceilingBytes = currentCeiling ?: 0L,
                    deferredForTier1 = true,
                    message = capacity.reason
                )
            }
            is RemoteCapacityCheckResult.Rejected -> {
                if (currentCeiling != null && payloadBytes > currentCeiling) {
                    throw RemoteAiPayloadTooLargeException(
                        serviceId = activeEndpoint.serviceId,
                        payloadBytes = payloadBytes,
                        ceilingBytes = currentCeiling,
                        deferredForTier1 = false,
                        message = capacity.reason
                    )
                }
                throw RemoteAiQuotaExceededException(
                    serviceId = activeEndpoint.serviceId,
                    message = capacity.reason
                )
            }
        }

        return activeEndpoint
    }

    suspend fun <T> withHostPermit(
        serviceId: RemoteServiceId,
        endpoint: ResolvedRemoteAiEndpoint? = null,
        payloadBytes: Long = 0L,
        block: suspend (ResolvedRemoteAiEndpoint) -> T
    ): T {
        val resolved = endpoint ?: resolveEndpoint(serviceId)
        return transferPolicy.withTransferPermit(
            serviceId = serviceId,
            direction = TransferDirection.AI_REQUEST,
            sizeBytes = payloadBytes.coerceAtLeast(0L),
            sessionKey = "${serviceId.id}:${resolved.baseUrl}",
            rpmLimit = resolved.config.rpmLimit
        ) {
            block(resolved)
        }
    }

    suspend fun getJson(
        serviceId: RemoteServiceId,
        path: String,
        extraHeaders: Map<String, String> = emptyMap(),
        allowTier2Failover: Boolean = true,
        cancellationToken: RemoteAiCancellationToken? = null
    ): RemoteAiHttpResponse = executeJsonOrBinary(
        serviceId = serviceId,
        allowTier2Failover = allowTier2Failover,
        cancellationToken = cancellationToken,
        payloadBuilder = {
            PreparedAiPayload(
                path = path,
                method = "GET",
                bodyBytes = null,
                contentType = null,
                extraHeaders = extraHeaders
            )
        }
    )

    suspend fun postJson(
        serviceId: RemoteServiceId,
        path: String,
        jsonBody: String,
        extraHeaders: Map<String, String> = emptyMap(),
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        allowTier2Failover: Boolean = true,
        cancellationToken: RemoteAiCancellationToken? = null
    ): RemoteAiHttpResponse = executeJsonOrBinary(
        serviceId = serviceId,
        sourcePathOrUri = sourcePathOrUri,
        bucketId = bucketId,
        protectedBucketIds = protectedBucketIds,
        isBatchOrAutoUpload = isBatchOrAutoUpload,
        allowTier2Failover = allowTier2Failover,
        cancellationToken = cancellationToken,
        payloadBuilder = {
            PreparedAiPayload(
                path = path,
                method = "POST",
                bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8),
                contentType = "application/json; charset=utf-8",
                extraHeaders = extraHeaders
            )
        }
    )

    suspend fun executeJsonOrBinary(
        serviceId: RemoteServiceId,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        allowTier2Failover: Boolean = true,
        maxRateLimitRetries: Int = 2,
        cancellationToken: RemoteAiCancellationToken? = null,
        payloadBuilder: suspend (ResolvedRemoteAiEndpoint) -> PreparedAiPayload
    ): RemoteAiHttpResponse = withContext(ioDispatcher) {
        executeWithTierFailover(
            serviceId = serviceId,
            allowTier2Failover = allowTier2Failover,
            cancellationToken = cancellationToken
        ) { endpoint ->
            val payload = payloadBuilder(endpoint)
            val sentBytes = payload.bodyBytes?.size?.toLong() ?: 0L
            val validatedEndpoint = validatePayloadAndPrivacy(
                endpoint = endpoint,
                payloadBytes = sentBytes,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                isBatchOrAutoUpload = isBatchOrAutoUpload
            )

            val fullUrl = buildTargetUrl(validatedEndpoint.baseUrl, payload.path)
            val mergedHeaders = mergeHeaders(validatedEndpoint, payload.extraHeaders)
            val readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, sentBytes)
                .coerceAtLeast(validatedEndpoint.readTimeoutMs.toLong())
                .toInt()

            executeWithPermitAndBackoff(
                endpoint = validatedEndpoint,
                payloadBytes = sentBytes,
                maxRateLimitRetries = maxRateLimitRetries,
                cancellationToken = cancellationToken
            ) {
                val startedNs = System.nanoTime()
                val raw = transport.executeRequest(
                    method = payload.method,
                    url = fullUrl,
                    headers = mergedHeaders,
                    bodyBytes = payload.bodyBytes,
                    contentType = payload.contentType,
                    pinnedHostFingerprint = validatedEndpoint.config.pinnedHostFingerprint,
                    connectTimeoutMs = validatedEndpoint.connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    bufferSizeBytes = validatedEndpoint.streamBufferBytes,
                    cancellationToken = cancellationToken
                )
                val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                raw to elapsedMs
            }
        }
    }

    suspend fun executeMultipart(
        serviceId: RemoteServiceId,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        allowTier2Failover: Boolean = true,
        maxRateLimitRetries: Int = 2,
        cancellationToken: RemoteAiCancellationToken? = null,
        onProgressBytes: suspend (sentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        payloadBuilder: suspend (ResolvedRemoteAiEndpoint) -> PreparedMultipartPayload
    ): RemoteAiHttpResponse = withContext(ioDispatcher) {
        executeWithTierFailover(
            serviceId = serviceId,
            allowTier2Failover = allowTier2Failover,
            cancellationToken = cancellationToken
        ) { endpoint ->
            val payload = payloadBuilder(endpoint)
            val payloadBytes = estimateMultipartBytes(payload.parts)
            val validatedEndpoint = validatePayloadAndPrivacy(
                endpoint = endpoint,
                payloadBytes = payloadBytes,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                isBatchOrAutoUpload = isBatchOrAutoUpload
            )

            val fullUrl = buildTargetUrl(validatedEndpoint.baseUrl, payload.path)
            val mergedHeaders = mergeHeaders(validatedEndpoint, payload.extraHeaders)
            val readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, payloadBytes)
                .coerceAtLeast(validatedEndpoint.readTimeoutMs.toLong())
                .toInt()

            executeWithPermitAndBackoff(
                endpoint = validatedEndpoint,
                payloadBytes = payloadBytes,
                maxRateLimitRetries = maxRateLimitRetries,
                cancellationToken = cancellationToken
            ) {
                val startedNs = System.nanoTime()
                val raw = transport.executeMultipart(
                    method = payload.method,
                    url = fullUrl,
                    headers = mergedHeaders,
                    parts = payload.parts,
                    pinnedHostFingerprint = validatedEndpoint.config.pinnedHostFingerprint,
                    connectTimeoutMs = validatedEndpoint.connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    bufferSizeBytes = validatedEndpoint.streamBufferBytes,
                    cancellationToken = cancellationToken,
                    onProgressBytes = onProgressBytes
                )
                val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                raw to elapsedMs
            }
        }
    }

    private suspend fun executeWithPermitAndBackoff(
        endpoint: ResolvedRemoteAiEndpoint,
        payloadBytes: Long,
        maxRateLimitRetries: Int,
        cancellationToken: RemoteAiCancellationToken?,
        callBlock: suspend () -> Pair<RawAiTransportResponse, Long>
    ): RemoteAiHttpResponse {
        val safeMaxRetries = maxRateLimitRetries.coerceIn(0, 4)
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()

            val (raw, elapsedMs) = transferPolicy.withTransferPermit(
                serviceId = endpoint.serviceId,
                direction = TransferDirection.AI_REQUEST,
                sizeBytes = payloadBytes.coerceAtLeast(0L),
                sessionKey = "${endpoint.serviceId.id}:${endpoint.baseUrl}",
                rpmLimit = endpoint.config.rpmLimit
            ) {
                currentCoroutineContext().ensureActive()
                cancellationToken?.throwIfCancelled()
                callBlock()
            }

            if (raw.statusCode in 200..299) {
                if (payloadBytes > 0L || raw.bodyBytes.isNotEmpty()) {
                    runCatching {
                        quotaMonitor.recordTransferCompleted(
                            serviceId = endpoint.serviceId,
                            uploadedBytes = payloadBytes.coerceAtLeast(0L),
                            downloadedBytes = raw.bodyBytes.size.toLong(),
                            timestampMs = clockMs()
                        )
                    }
                }
                return RemoteAiHttpResponse(
                    statusCode = raw.statusCode,
                    headers = raw.headers,
                    contentType = raw.contentType,
                    bodyBytes = raw.bodyBytes,
                    resolvedTier = endpoint.tierState,
                    resolvedBaseUrl = endpoint.baseUrl,
                    elapsedMs = elapsedMs
                )
            }

            val httpEx = buildHttpException(endpoint.serviceId, raw)
            if ((raw.statusCode == 429 || raw.statusCode == 503) && attempt < safeMaxRetries) {
                val delayMs = ServiceTransferPolicy.computeBackoffDelayMs(
                    serviceId = endpoint.serviceId,
                    attempt = attempt,
                    httpStatusCode = raw.statusCode,
                    retryAfterSeconds = httpEx.retryAfterSeconds
                )
                attempt++
                delayWithCancellation(delayMs, cancellationToken)
                continue
            }
            throw httpEx
        }
    }

    private suspend fun <T> executeWithTierFailover(
        serviceId: RemoteServiceId,
        allowTier2Failover: Boolean,
        cancellationToken: RemoteAiCancellationToken?,
        block: suspend (ResolvedRemoteAiEndpoint) -> T
    ): T {
        cancellationToken?.throwIfCancelled()
        val primary = resolveEndpoint(serviceId)
        return try {
            block(primary)
        } catch (ce: CancellationException) {
            throw ce
        } catch (httpEx: RemoteAiHttpException) {
            throw httpEx
        } catch (tooLarge: RemoteAiPayloadTooLargeException) {
            throw tooLarge
        } catch (privacy: RemoteAiPrivacyBlockedException) {
            throw privacy
        } catch (notCfg: RemoteAiNotConfiguredException) {
            throw notCfg
        } catch (io: IOException) {
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()
            if (!allowTier2Failover ||
                primary.tierState != TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ||
                !primary.config.hasTier2Endpoint ||
                cancellationToken?.isCancelled == true
            ) {
                throw io
            }
            val tier2Policy = privacyGuard.evaluateServicePolicy(
                serviceId = serviceId,
                config = primary.config,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                resolvedUrl = primary.config.effectiveTier2Url
            )
            if (tier2Policy is CloudPrivacyDecision.Blocked) {
                throw RemoteAiPrivacyBlockedException(
                    serviceId = serviceId,
                    message = tier2Policy.reason,
                    requiresUnlock = tier2Policy.requiresUnlock,
                    isGlobalPolicyBlocked = tier2Policy.isGlobalPolicyBlocked
                )
            }
            val reResolved = endpointResolver.resolve(serviceId, configOverride = primary.config)
            val fallbackUrl = reResolved.activeBaseUrl?.takeIf {
                reResolved.state == TwoTierConnectionState.ACTIVE_TIER_2_HOSTED && it.isNotBlank()
            } ?: throw io
            val fallbackEndpoint = buildResolvedEndpoint(
                serviceId = serviceId,
                config = primary.config,
                rawBaseUrl = fallbackUrl,
                tierState = reResolved.state,
                latencyMs = reResolved.activeLatencyMs
            )
            block(fallbackEndpoint)
        }
    }

    private suspend fun delayWithCancellation(
        delayMs: Long,
        cancellationToken: RemoteAiCancellationToken?
    ) {
        if (delayMs <= 0L) return
        var remaining = delayMs
        while (remaining > 0L) {
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()
            val slice = minOf(remaining, 100L)
            delay(slice)
            remaining -= slice
        }
    }

    private fun buildResolvedEndpoint(
        serviceId: RemoteServiceId,
        config: com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig,
        rawBaseUrl: String,
        tierState: TwoTierConnectionState,
        latencyMs: Long?
    ): ResolvedRemoteAiEndpoint {
        val cleanBase = rawBaseUrl.trim().trimEnd('/')
        val isTier1 = tierState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL
        return ResolvedRemoteAiEndpoint(
            serviceId = serviceId,
            config = config,
            baseUrl = cleanBase,
            tierState = tierState,
            latencyMs = latencyMs,
            maxPayloadBytes = RemoteAiTierLimits.maxPayloadBytesFor(serviceId, tierState),
            maxImageEdgePx = RemoteAiTierLimits.maxImageEdgeForTier(tierState),
            connectTimeoutMs = if (isTier1) 3_000 else 8_000,
            readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, 0L).toInt(),
            streamBufferBytes = if (isTier1) 128 * 1024 else 32 * 1024
        )
    }

    private fun mergeHeaders(
        endpoint: ResolvedRemoteAiEndpoint,
        extraHeaders: Map<String, String>
    ): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        merged.putAll(RemoteAiAuthHeaders.buildHeaders(endpoint.config))
        merged.putAll(extraHeaders)
        return merged
    }

    private fun buildTargetUrl(baseUrl: String, path: String): String {
        val cleanBase = baseUrl.trimEnd('/')
        val cleanPath = path.trim()
        if (cleanPath.isEmpty()) return cleanBase
        if (cleanPath.startsWith("http://", ignoreCase = true) ||
            cleanPath.startsWith("https://", ignoreCase = true)
        ) {
            return cleanPath
        }
        return if (cleanPath.startsWith("/")) "$cleanBase$cleanPath" else "$cleanBase/$cleanPath"
    }

    private fun estimateMultipartBytes(parts: List<MultipartPart>): Long {
        var total = 0L
        for (part in parts) {
            total += when (part) {
                is MultipartPart.TextField -> part.value.toByteArray(StandardCharsets.UTF_8).size.toLong() + 64L
                is MultipartPart.BinaryFile -> part.bytes.size.toLong() + 128L
                is MultipartPart.StreamFile -> part.contentLength.coerceAtLeast(0L) + 128L
            }
        }
        return total
    }

    private fun buildHttpException(
        serviceId: RemoteServiceId,
        response: RawAiTransportResponse
    ): RemoteAiHttpException {
        val bodyText = String(response.bodyBytes, StandardCharsets.UTF_8)
        val retryAfter = response.headers["retry-after"]?.trim()?.toLongOrNull()
        val parsedObj = ImmichJson.parseObjectOrNull(bodyText)
        val parsedMsg = parsedObj?.nonBlankString("detail")
            ?: parsedObj?.nonBlankString("message")
            ?: parsedObj?.obj("error")?.nonBlankString("message")
            ?: bodyText.trim().take(240).ifBlank { "HTTP ${response.statusCode}" }
        val safeMsg = SensitiveErrorSanitizer.sanitizeMessage(parsedMsg) ?: "HTTP ${response.statusCode}"
        return RemoteAiHttpException(
            serviceId = serviceId,
            statusCode = response.statusCode,
            message = "${serviceId.displayName} HTTP ${response.statusCode}: $safeMsg",
            responseBody = "",
            isRetryable = response.statusCode == 408 || response.statusCode == 429 || response.statusCode >= 500,
            retryAfterSeconds = retryAfter
        )
    }

    /**
     * Discovers Nextcloud Assistant / TaskProcessing task types (`/ocs/v2.php/taskprocessing/tasktypes`)
     * routed through `RemoteServiceId.NEXTCLOUD` under the `1/1` GPU host mutex.
     */
    suspend fun fetchNextcloudTaskTypes(
        cancellationToken: RemoteAiCancellationToken? = null
    ): List<com.danielsapps.suite1337.core.remote.nextcloud.NextcloudTaskTypeSpec> {
        val resp = executeJsonOrBinary(
            serviceId = RemoteServiceId.NEXTCLOUD,
            payloadBuilder = {
                PreparedAiPayload(
                    path = "/ocs/v2.php/taskprocessing/tasktypes?format=json",
                    method = "GET",
                    extraHeaders = mapOf(
                        "OCS-APIRequest" to "true",
                        "Accept" to "application/json"
                    )
                )
            },
            cancellationToken = cancellationToken
        )
        return com.danielsapps.suite1337.core.remote.nextcloud.NextcloudJsonCodec
            .parseTaskTypesResponse(resp.bodyBytes.toString(StandardCharsets.UTF_8))
            .ocs.data.orEmpty()
    }

    /**
     * Schedules a Nextcloud Assistant / TaskProcessing job under the `1/1` host mutex.
     */
    suspend fun runNextcloudTaskProcessing(
        taskTypeId: String,
        inputMap: Map<String, Any?>,
        cancellationToken: RemoteAiCancellationToken? = null
    ): com.danielsapps.suite1337.core.remote.nextcloud.NextcloudScheduledTask {
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "type" to taskTypeId,
                "appId" to "suite1337",
                "input" to inputMap
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val resp = executeJsonOrBinary(
            serviceId = RemoteServiceId.NEXTCLOUD,
            payloadBuilder = {
                PreparedAiPayload(
                    path = "/ocs/v2.php/taskprocessing/schedule?format=json",
                    method = "POST",
                    bodyBytes = body,
                    contentType = "application/json",
                    extraHeaders = mapOf(
                        "OCS-APIRequest" to "true",
                        "Accept" to "application/json"
                    )
                )
            },
            cancellationToken = cancellationToken
        )
        return com.danielsapps.suite1337.core.remote.nextcloud.NextcloudJsonCodec
            .parseScheduledTaskResponse(resp.bodyBytes.toString(StandardCharsets.UTF_8))
            .ocs.data ?: throw RemoteAiHttpException(
                serviceId = RemoteServiceId.NEXTCLOUD,
                statusCode = resp.statusCode,
                message = "Nextcloud TaskProcessing did not return a task descriptor."
            )
    }
}
