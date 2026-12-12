package com.danielsapps.suite1337.core.ai.snapotter

import com.danielsapps.suite1337.core.ai.remote.MultipartPart
import com.danielsapps.suite1337.core.ai.remote.PreparedAiPayload
import com.danielsapps.suite1337.core.ai.remote.PreparedMultipartPayload
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpResponse
import com.danielsapps.suite1337.core.ai.remote.RemoteAiNotConfiguredException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiUnreachableException
import com.danielsapps.suite1337.core.ai.remote.ResolvedRemoteAiEndpoint
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Dynamic REST client for Self-Hosted SnapOtter instances via [RemoteAiClient].
 *
 * Discovers restoration, cleanup, upscaling, and generative editing pipelines dynamically from
 * `/api/v1/pipelines`, `/api/v1/capabilities`, or `/openapi.json`, publishes VRAM telemetry to
 * [ServiceQuotaMonitor], and supports synchronous binary/JSON responses as well as HTTP 202
 * asynchronous job polling + server cancellation.
 */
class SnapOtterApiClient(
    private val remoteAiClient: RemoteAiClient,
    private val quotaMonitor: ServiceQuotaMonitor? = null,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val maxPollDurationMs: Long = DEFAULT_MAX_POLL_DURATION_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val _capabilitiesState = MutableStateFlow<SnapOtterServerCapabilities?>(null)
    val capabilitiesState: StateFlow<SnapOtterServerCapabilities?> = _capabilitiesState.asStateFlow()

    suspend fun fetchCapabilities(
        forceRefresh: Boolean = false,
        allowTier2Failover: Boolean = true,
        cancellationToken: RemoteAiCancellationToken? = null,
    ): Result<SnapOtterServerCapabilities> {
        val cached = _capabilitiesState.value
        if (!forceRefresh && cached != null && (clockMs() - cached.fetchedAtEpochMs) < CAPABILITIES_TTL_MS) {
            return Result.success(cached)
        }

        return runCatching {
            val resolvedEndpoint = remoteAiClient.resolveEndpoint(
                serviceId = RemoteServiceId.SNAPOTTER,
                forceRefresh = forceRefresh,
            )

            var capabilitiesRaw: String? = null
            var pipelinesRaw: String? = null
            var openApiRaw: String? = null
            var anyHttpContact = false
            var lastNon404Failure: Throwable? = null

            suspend fun tryGetOptional(path: String): String? {
                return try {
                    val resp = remoteAiClient.getJson(
                        serviceId = RemoteServiceId.SNAPOTTER,
                        path = path,
                        allowTier2Failover = allowTier2Failover,
                        cancellationToken = cancellationToken,
                    )
                    anyHttpContact = true
                    resp.bodyText
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RemoteAiNotConfiguredException) {
                    throw e
                } catch (e: RemoteAiPrivacyBlockedException) {
                    throw e
                } catch (e: RemoteAiUnreachableException) {
                    throw e
                } catch (e: RemoteAiQuotaExceededException) {
                    throw e
                } catch (e: RemoteAiHttpException) {
                    anyHttpContact = true
                    if (e.statusCode != 404 && e.statusCode != 405) {
                        lastNon404Failure = e
                    }
                    null
                } catch (t: Throwable) {
                    lastNon404Failure = t
                    null
                }
            }

            pipelinesRaw = tryGetOptional(PIPELINES_PATH)
            capabilitiesRaw = tryGetOptional(CAPABILITIES_PATH)
            if (pipelinesRaw.isNullOrBlank() && capabilitiesRaw.isNullOrBlank()) {
                openApiRaw = tryGetOptional(OPENAPI_PATH)
            }

            val failure = lastNon404Failure
            if (!anyHttpContact && failure != null) {
                throw failure
            }

            val parsed = SnapOtterJsonCodec.parseCapabilitiesAndPipelines(
                capabilitiesRaw = capabilitiesRaw,
                pipelinesRaw = pipelinesRaw,
                openApiRaw = openApiRaw,
                fetchedAtEpochMs = clockMs(),
            ).copy(
                resolvedEndpointUrl = resolvedEndpoint.baseUrl,
                tierLabel = formatTierLabel(resolvedEndpoint.tierState),
            )

            _capabilitiesState.value = parsed
            publishVramQuota(parsed)
            parsed
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
    }

    suspend fun resolveMaxImageEdgePx(forceRefresh: Boolean = false): Int {
        val resolved = remoteAiClient.resolveEndpoint(
            serviceId = RemoteServiceId.SNAPOTTER,
            forceRefresh = forceRefresh,
        )
        return resolved.maxImageEdgePx
    }

    suspend fun executePipeline(
        pipeline: SnapOtterPipelineSpec,
        imageBytes: ByteArray,
        imageMimeType: String = "image/png",
        maskPngBytes: ByteArray? = null,
        paramValues: Map<String, String> = emptyMap(),
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        allowTier2Failover: Boolean = true,
        cancellationToken: RemoteAiCancellationToken? = null,
        onProgress: (SnapOtterJobStatus) -> Unit = {},
    ): SnapOtterExecutionResult = executePipelineAdaptive(
        pipeline = pipeline,
        imageMimeType = imageMimeType,
        paramValues = paramValues,
        sourcePathOrUri = sourcePathOrUri,
        bucketId = bucketId,
        protectedBucketIds = protectedBucketIds,
        isBatchOrAutoUpload = isBatchOrAutoUpload,
        allowTier2Failover = allowTier2Failover,
        cancellationToken = cancellationToken,
        onProgress = onProgress,
        encodeInputsForMaxEdge = { imageBytes to maskPngBytes },
    )

    suspend fun executePipelineAdaptive(
        pipeline: SnapOtterPipelineSpec,
        imageMimeType: String = "image/png",
        paramValues: Map<String, String> = emptyMap(),
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        allowTier2Failover: Boolean = true,
        cancellationToken: RemoteAiCancellationToken? = null,
        onProgress: (SnapOtterJobStatus) -> Unit = {},
        encodeInputsForMaxEdge: suspend (maxEdgePx: Int) -> Pair<ByteArray, ByteArray?>,
    ): SnapOtterExecutionResult {
        val startMs = clockMs()
        val coercedParams = SnapOtterJsonCodec.coerceParamValues(pipeline.parameters, paramValues)
        var usedTierLabel = ""
        var usedEndpointUrl = ""

        return remoteAiClient.withHostPermit(RemoteServiceId.SNAPOTTER) {
            val initialResponse: RemoteAiHttpResponse = if (pipeline.transport == SnapOtterTransportKind.JSON_BASE64) {
                remoteAiClient.executeJsonOrBinary(
                    serviceId = RemoteServiceId.SNAPOTTER,
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    isBatchOrAutoUpload = isBatchOrAutoUpload,
                    allowTier2Failover = allowTier2Failover,
                    cancellationToken = cancellationToken,
                ) { resolved: ResolvedRemoteAiEndpoint ->
                    usedTierLabel = formatTierLabel(resolved.tierState)
                    usedEndpointUrl = resolved.baseUrl
                    val edgeCap = effectiveEdgeCap(pipeline, resolved)
                    val (imageBytes, maskPngBytes) = encodeInputsForMaxEdge(edgeCap)
                    validateInputs(pipeline, imageBytes, maskPngBytes)
                    val json = SnapOtterJsonCodec.buildJsonExecuteBody(
                        pipeline = pipeline,
                        imageBase64 = SnapOtterJsonCodec.encodeBase64(imageBytes),
                        maskBase64 = maskPngBytes?.let(SnapOtterJsonCodec::encodeBase64),
                        paramValues = paramValues,
                    )
                    PreparedAiPayload(
                        path = pipeline.endpointPath,
                        method = pipeline.httpMethod,
                        bodyBytes = json.toByteArray(StandardCharsets.UTF_8),
                        contentType = "application/json; charset=utf-8",
                    )
                }
            } else {
                remoteAiClient.executeMultipart(
                    serviceId = RemoteServiceId.SNAPOTTER,
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    isBatchOrAutoUpload = isBatchOrAutoUpload,
                    allowTier2Failover = allowTier2Failover,
                    cancellationToken = cancellationToken,
                ) { resolved: ResolvedRemoteAiEndpoint ->
                    usedTierLabel = formatTierLabel(resolved.tierState)
                    usedEndpointUrl = resolved.baseUrl
                    val edgeCap = effectiveEdgeCap(pipeline, resolved)
                    val (imageBytes, maskPngBytes) = encodeInputsForMaxEdge(edgeCap)
                    validateInputs(pipeline, imageBytes, maskPngBytes)
                    buildMultipartPayload(
                        pipeline = pipeline,
                        imageBytes = imageBytes,
                        imageMimeType = imageMimeType,
                        maskPngBytes = maskPngBytes,
                        coercedParams = coercedParams,
                    )
                }
            }

            val contentType = initialResponse.contentType.orEmpty().lowercase(Locale.US)
            val bodyBytes = initialResponse.bodyBytes
            val bodyText = initialResponse.bodyText
            if (usedTierLabel.isBlank()) {
                usedTierLabel = formatTierLabel(initialResponse.resolvedTier)
            }
            if (usedEndpointUrl.isBlank()) {
                usedEndpointUrl = initialResponse.resolvedBaseUrl
            }

            if (isImageBinaryResponse(contentType, bodyBytes) && initialResponse.statusCode != 202) {
                return@withHostPermit SnapOtterExecutionResult(
                    pipelineId = pipeline.id,
                    pipelineName = pipeline.name,
                    outputBytes = bodyBytes,
                    outputMimeType = contentType.substringBefore(';').ifBlank { "image/png" },
                    jobId = null,
                    tierUsedLabel = usedTierLabel,
                    endpointUrl = usedEndpointUrl,
                    durationMs = (clockMs() - startMs).coerceAtLeast(0L),
                )
            }

            val inlineB64 = SnapOtterJsonCodec.decodeBase64ImageOrNull(
                ImmichJson.parseObjectOrNull(bodyText)?.let { obj ->
                    obj.nonBlankString("result_base64")
                        ?: obj.nonBlankString("image_base64")
                        ?: obj.nonBlankString("image")
                },
            )
            if (inlineB64 != null && initialResponse.statusCode != 202) {
                return@withHostPermit SnapOtterExecutionResult(
                    pipelineId = pipeline.id,
                    pipelineName = pipeline.name,
                    outputBytes = inlineB64,
                    outputMimeType = "image/png",
                    jobId = null,
                    tierUsedLabel = usedTierLabel,
                    endpointUrl = usedEndpointUrl,
                    durationMs = (clockMs() - startMs).coerceAtLeast(0L),
                )
            }

            val jobId = SnapOtterJsonCodec.extractJobIdIfSubmitted(bodyText)
                ?: throw IOException("SnapOtter returned neither an image nor a job_id (HTTP ${initialResponse.statusCode}).")

            val polledResult = pollAsyncJobUntilComplete(
                pipeline = pipeline,
                jobId = jobId,
                baseEndpointUrl = usedEndpointUrl,
                allowTier2Failover = allowTier2Failover,
                cancellationToken = cancellationToken,
                onProgress = onProgress,
            )

            SnapOtterExecutionResult(
                pipelineId = pipeline.id,
                pipelineName = pipeline.name,
                outputBytes = polledResult.first,
                outputMimeType = polledResult.second,
                jobId = jobId,
                tierUsedLabel = usedTierLabel,
                endpointUrl = usedEndpointUrl,
                durationMs = (clockMs() - startMs).coerceAtLeast(0L),
            )
        }
    }

    private fun effectiveEdgeCap(
        pipeline: SnapOtterPipelineSpec,
        resolved: ResolvedRemoteAiEndpoint,
    ): Int {
        val pipelineCap = pipeline.defaultMaxDimensionPx?.takeIf { it >= 64 }
        return if (pipelineCap != null) {
            minOf(pipelineCap, resolved.maxImageEdgePx)
        } else {
            resolved.maxImageEdgePx
        }
    }

    private fun validateInputs(
        pipeline: SnapOtterPipelineSpec,
        imageBytes: ByteArray,
        maskPngBytes: ByteArray?,
    ) {
        require(imageBytes.isNotEmpty()) { "SnapOtter input image bytes must not be empty." }
        if (pipeline.requiresMask) {
            require(maskPngBytes != null && maskPngBytes.isNotEmpty()) {
                "Pipeline '${pipeline.name}' requires a mask."
            }
        }
    }

    private fun buildMultipartPayload(
        pipeline: SnapOtterPipelineSpec,
        imageBytes: ByteArray,
        imageMimeType: String,
        maskPngBytes: ByteArray?,
        coercedParams: Map<String, Any>,
    ): PreparedMultipartPayload {
        val parts = ArrayList<MultipartPart>(coercedParams.size + 3)
        val ext = if (imageMimeType.contains("jpeg", ignoreCase = true)) "jpg" else "png"
        parts += MultipartPart.BinaryFile(
            fieldName = pipeline.imageFieldName,
            fileName = "input.$ext",
            mimeType = imageMimeType,
            bytes = imageBytes,
        )
        if (maskPngBytes != null && maskPngBytes.isNotEmpty() && pipeline.supportsMask) {
            parts += MultipartPart.BinaryFile(
                fieldName = pipeline.maskFieldName,
                fileName = "mask.png",
                mimeType = "image/png",
                bytes = maskPngBytes,
            )
        }
        parts += MultipartPart.TextField("pipeline_id", pipeline.id)
        for ((k, v) in coercedParams) {
            parts += MultipartPart.TextField(k, v.toString())
        }
        return PreparedMultipartPayload(
            path = pipeline.endpointPath,
            method = pipeline.httpMethod,
            parts = parts,
        )
    }

    private suspend fun pollAsyncJobUntilComplete(
        pipeline: SnapOtterPipelineSpec,
        jobId: String,
        baseEndpointUrl: String,
        allowTier2Failover: Boolean,
        cancellationToken: RemoteAiCancellationToken?,
        onProgress: (SnapOtterJobStatus) -> Unit,
    ): Pair<ByteArray, String> {
        val statusPath = pipeline.statusPathTemplate.replace("{jobId}", jobId)
        val deadlineMs = clockMs() + maxPollDurationMs

        try {
            onProgress(
                SnapOtterJobStatus(
                    jobId = jobId,
                    phase = SnapOtterJobPhase.QUEUED,
                    progressFraction = 0f,
                    statusMessage = "Queued on SnapOtter host",
                ),
            )

            while (true) {
                currentCoroutineContext().ensureActive()
                if (cancellationToken?.isCancelled == true) {
                    throw CancellationException("SnapOtter job $jobId cancelled by user")
                }

                val statusResp = remoteAiClient.getJson(
                    serviceId = RemoteServiceId.SNAPOTTER,
                    path = statusPath,
                    allowTier2Failover = allowTier2Failover,
                    cancellationToken = cancellationToken,
                )
                val status = SnapOtterJsonCodec.parseJobStatusPayload(statusResp.bodyText, jobId)
                onProgress(status)

                when (status.phase) {
                    SnapOtterJobPhase.SUCCEEDED -> {
                        val b64 = SnapOtterJsonCodec.decodeBase64ImageOrNull(status.resultBase64)
                        if (b64 != null && b64.isNotEmpty()) {
                            return b64 to "image/png"
                        }
                        val downloadPath = normalizeDownloadPath(
                            rawUrl = status.resultUrl ?: "/api/v1/jobs/$jobId/result",
                            baseEndpointUrl = baseEndpointUrl,
                        )
                        val resultResp = remoteAiClient.executeJsonOrBinary(
                            serviceId = RemoteServiceId.SNAPOTTER,
                            allowTier2Failover = allowTier2Failover,
                            cancellationToken = cancellationToken,
                        ) {
                            PreparedAiPayload(
                                path = downloadPath,
                                method = "GET",
                                bodyBytes = null,
                                contentType = null,
                            )
                        }
                        val mime = resultResp.contentType.orEmpty().substringBefore(';').ifBlank { "image/png" }
                        if (resultResp.bodyBytes.isEmpty()) {
                            throw IOException("SnapOtter job $jobId completed with empty result payload.")
                        }
                        return resultResp.bodyBytes to mime
                    }

                    SnapOtterJobPhase.FAILED -> {
                        throw IOException(status.errorMessage ?: "SnapOtter job $jobId failed on server.")
                    }

                    SnapOtterJobPhase.CANCELLED -> {
                        throw CancellationException(status.errorMessage ?: "SnapOtter job $jobId was cancelled on server.")
                    }

                    SnapOtterJobPhase.QUEUED,
                    SnapOtterJobPhase.RUNNING,
                    -> {
                        if (clockMs() >= deadlineMs) {
                            withContext(NonCancellable) {
                                cancelRemoteJobBestEffort(pipeline, jobId, allowTier2Failover)
                            }
                            throw IOException("SnapOtter job $jobId timed out after ${maxPollDurationMs / 1000}s.")
                        }
                        delay(pollIntervalMs)
                    }
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                cancelRemoteJobBestEffort(pipeline, jobId, allowTier2Failover)
            }
            throw e
        }
    }

    private suspend fun cancelRemoteJobBestEffort(
        pipeline: SnapOtterPipelineSpec,
        jobId: String,
        allowTier2Failover: Boolean,
    ) {
        val cancelPath = pipeline.cancelPathTemplate.replace("{jobId}", jobId)
        val cancelToken = RemoteAiCancellationToken()
        try {
            withTimeoutOrNull(CANCEL_TIMEOUT_MS) {
                runCatching {
                    remoteAiClient.postJson(
                        serviceId = RemoteServiceId.SNAPOTTER,
                        path = cancelPath,
                        jsonBody = """{"job_id":"$jobId"}""",
                        allowTier2Failover = allowTier2Failover,
                        cancellationToken = cancelToken,
                    )
                }
            } ?: cancelToken.cancel()
        } finally {
            cancelToken.cancel()
        }
    }

    private suspend fun publishVramQuota(caps: SnapOtterServerCapabilities) {
        val used = caps.vramUsedMb
        val total = caps.vramTotalMb
        if (used != null && total != null && total > 0L) {
            val deviceSuffix = caps.activeDevice?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            runCatching {
                quotaMonitor?.updateRemoteQuotaCache(
                    serviceId = RemoteServiceId.SNAPOTTER,
                    usedBytes = used * 1024L * 1024L,
                    totalBytes = total * 1024L * 1024L,
                    availableBytes = (total - used).coerceAtLeast(0L) * 1024L * 1024L,
                    note = "${used} MB / ${total} MB VRAM$deviceSuffix",
                )
            }
        }
    }

    private fun formatTierLabel(state: TwoTierConnectionState): String = when (state) {
        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> "Tier 1 Local"
        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> "Tier 2 Hosted"
        else -> state.name
    }

    private fun normalizeDownloadPath(rawUrl: String, baseEndpointUrl: String): String {
        val trimmed = rawUrl.trim()
        val cleanBase = baseEndpointUrl.trimEnd('/')
        return when {
            cleanBase.isNotBlank() && trimmed.startsWith(cleanBase) -> {
                trimmed.removePrefix(cleanBase).ifBlank { "/" }
            }
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> {
                val afterScheme = trimmed.substringAfter("://", "")
                val idx = afterScheme.indexOf('/')
                if (idx >= 0) afterScheme.substring(idx) else trimmed
            }
            trimmed.startsWith('/') -> trimmed
            else -> "/$trimmed"
        }
    }

    private fun isImageBinaryResponse(contentType: String, bodyBytes: ByteArray): Boolean {
        if (contentType.startsWith("image/") || contentType.contains("octet-stream")) return true
        if (bodyBytes.size >= 4) {
            val isPng = bodyBytes[0] == 0x89.toByte() && bodyBytes[1] == 0x50.toByte() &&
                bodyBytes[2] == 0x4E.toByte() && bodyBytes[3] == 0x47.toByte()
            val isJpeg = bodyBytes[0] == 0xFF.toByte() && bodyBytes[1] == 0xD8.toByte()
            val isRiff = bodyBytes[0] == 0x52.toByte() && bodyBytes[1] == 0x49.toByte() &&
                bodyBytes[2] == 0x46.toByte() && bodyBytes[3] == 0x46.toByte()
            if (isPng || isJpeg || isRiff) return true
        }
        return false
    }

    companion object {
        const val PIPELINES_PATH = "/api/v1/pipelines"
        const val CAPABILITIES_PATH = "/api/v1/capabilities"
        const val OPENAPI_PATH = "/openapi.json"
        const val DEFAULT_POLL_INTERVAL_MS = 650L
        const val DEFAULT_MAX_POLL_DURATION_MS = 10 * 60 * 1000L
        private const val CANCEL_TIMEOUT_MS = 3_000L
        private const val CAPABILITIES_TTL_MS = 30_000L
    }
}
