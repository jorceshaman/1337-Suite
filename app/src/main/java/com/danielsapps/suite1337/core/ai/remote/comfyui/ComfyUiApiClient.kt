package com.danielsapps.suite1337.core.ai.remote.comfyui

import com.danielsapps.suite1337.core.ai.remote.MultipartPart
import com.danielsapps.suite1337.core.ai.remote.PreparedMultipartPayload
import com.danielsapps.suite1337.core.ai.remote.RemoteAiAuthHeaders
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 2-tier **ComfyUI** remote AI client routing REST calls through [RemoteAiClient] (`1/1` GPU
 * host mutex + EXIF sanitization + `ServiceQuotaMonitor`), streaming live node/step progress over
 * OkHttp WebSocket `/ws?clientId=...` with seamless fallback to `/history/{prompt_id}` polling.
 */
class ComfyUiApiClient(
    private val remoteAiClient: RemoteAiClient,
    private val quotaMonitor: ServiceQuotaMonitor
) {

    suspend fun fetchSystemStats(
        cancellationToken: RemoteAiCancellationToken? = null
    ): ComfyUiSystemStats {
        val resp = remoteAiClient.getJson(
            serviceId = RemoteServiceId.COMFYUI,
            path = "/system_stats",
            cancellationToken = cancellationToken
        )
        val stats = parseSystemStats(resp.bodyText)
        if (stats.vramTotalBytes != null && stats.vramTotalBytes > 0L) {
            runCatching {
                quotaMonitor.updateRemoteQuotaCache(
                    serviceId = RemoteServiceId.COMFYUI,
                    usedBytes = stats.vramUsedBytes,
                    totalBytes = stats.vramTotalBytes,
                    availableBytes = stats.vramFreeBytes,
                    note = stats.deviceName
                )
            }
        }
        return stats
    }

    suspend fun uploadImage(
        imageBytes: ByteArray,
        fileName: String,
        overwrite: Boolean = true,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        cancellationToken: RemoteAiCancellationToken? = null
    ): String {
        val resp = remoteAiClient.executeMultipart(
            serviceId = RemoteServiceId.COMFYUI,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            cancellationToken = cancellationToken,
            payloadBuilder = {
                PreparedMultipartPayload(
                    path = "/upload/image",
                    parts = listOf(
                        MultipartPart.BinaryFile("image", fileName, "image/png", imageBytes),
                        MultipartPart.TextField("overwrite", overwrite.toString())
                    )
                )
            }
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText)
            ?: throw IOException("ComfyUI /upload/image returned invalid JSON.")
        return obj.nonBlankString("name")
            ?: throw IOException("ComfyUI /upload/image response missing filename.")
    }

    suspend fun executeWorkflow(
        workflowTemplateJson: String,
        sourceImagePngBytes: ByteArray?,
        maskImagePngBytes: ByteArray?,
        requestParams: ComfyUiBindRequest,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        cancellationToken: RemoteAiCancellationToken? = null,
        onProgress: suspend (ComfyUiLiveProgress) -> Unit = {}
    ): ComfyUiGenerationResult {
        val endpoint = remoteAiClient.resolveEndpoint(RemoteServiceId.COMFYUI)
        val sanitizedSource = sourceImagePngBytes?.let { bytes ->
            remoteAiClient.privacyGuard.sanitizeEncodedBytesInMemory(bytes, "image/png").bytes
        }
        val estimatedBytes = (sanitizedSource?.size ?: 0).toLong() + (maskImagePngBytes?.size ?: 0).toLong()
        remoteAiClient.validatePayloadAndPrivacy(
            endpoint = endpoint,
            payloadBytes = estimatedBytes,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds
        )

        return remoteAiClient.withHostPermit(
            serviceId = RemoteServiceId.COMFYUI,
            endpoint = endpoint,
            payloadBytes = estimatedBytes
        ) {
            onProgress(ComfyUiLiveProgress.Uploading)
            val uploadedSourceName = sanitizedSource?.let {
                uploadImage(
                    imageBytes = it,
                    fileName = "suite1337_src_${UUID.randomUUID().toString().take(8)}.png",
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    cancellationToken = cancellationToken
                )
            }
            val uploadedMaskName = maskImagePngBytes?.let {
                uploadImage(
                    imageBytes = it,
                    fileName = "suite1337_mask_${UUID.randomUUID().toString().take(8)}.png",
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    cancellationToken = cancellationToken
                )
            }

            val bound = ComfyUiWorkflowNodeBinder.bind(
                rawTemplateJson = workflowTemplateJson,
                request = requestParams.copy(
                    sourceImageName = uploadedSourceName ?: requestParams.sourceImageName,
                    maskImageName = uploadedMaskName ?: requestParams.maskImageName
                )
            )
            val clientId = UUID.randomUUID().toString()
            val promptEnvelope = """{"prompt":${bound.promptObjectJson},"client_id":"$clientId"}"""

            val progressScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val wsDone = CompletableDeferred<Boolean>()
            val wsClient = buildWebSocketClient(
                pinnedFingerprint = endpoint.config.pinnedHostFingerprint,
                useClassicalTlsFallback = endpoint.config.useClassicalTlsFallback
            )
            val webSocketRef = AtomicReference<WebSocket?>(null)
            val activePromptIdRef = AtomicReference<String?>(null)
            val wsErrorMsgRef = AtomicReference<String?>(null)
            var promptSubmitted = false
            val cancelReg = cancellationToken?.onCancel {
                runCatching { webSocketRef.get()?.cancel() }
            }
            val jobCancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) runCatching { webSocketRef.get()?.cancel() }
            }

            try {
                // Connect WebSocket `/ws?clientId=...` before submitting `/prompt` so fast/cached
                // runs never miss `"executing": {"node": null}`.
                val wsUrl = toWebSocketUrl(endpoint.baseUrl, clientId)
                val wsReqBuilder = Request.Builder().url(wsUrl)
                RemoteAiAuthHeaders.buildHeaders(endpoint.config).forEach { (k, v) ->
                    wsReqBuilder.header(k, v)
                }
                webSocketRef.set(
                    wsClient.newWebSocket(
                        wsReqBuilder.build(),
                        object : WebSocketListener() {
                            private var lastNodeId: String = ""

                            override fun onMessage(webSocket: WebSocket, text: String) {
                                val msg = ImmichJson.parseObjectOrNull(text) ?: return
                                val type = msg.nonBlankString("type").orEmpty()
                                val data = msg.obj("data") ?: return
                                val msgPrompt = data.nonBlankString("prompt_id")
                                val expectedPromptId = activePromptIdRef.get()
                                if (msgPrompt != null && expectedPromptId != null && msgPrompt != expectedPromptId) return

                                when (type) {
                                    "executing" -> {
                                        val nodeId = data.nonBlankString("node")
                                        if (nodeId == null) {
                                            if (expectedPromptId == null || msgPrompt == expectedPromptId) {
                                                wsDone.complete(true)
                                            }
                                        } else {
                                            lastNodeId = nodeId
                                            val title = bound.nodeTitles[nodeId] ?: nodeId
                                            progressScope.launch {
                                                onProgress(ComfyUiLiveProgress.ExecutingNode(nodeId, title))
                                            }
                                        }
                                    }
                                    "progress" -> {
                                        val step = data.int("value")
                                        val max = data.int("max")
                                        val nId = data.nonBlankString("node") ?: lastNodeId
                                        val title = bound.nodeTitles[nId] ?: nId
                                        progressScope.launch {
                                            onProgress(ComfyUiLiveProgress.ExecutingNode(nId, title, step, max))
                                        }
                                    }
                                    "execution_error" -> {
                                        wsErrorMsgRef.set(
                                            data.nonBlankString("exception_message")
                                                ?: data.nonBlankString("node_type")?.let { "ComfyUI node error in $it." }
                                                ?: "ComfyUI execution error."
                                        )
                                        wsDone.complete(false)
                                    }
                                }
                            }

                            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                                wsDone.complete(false)
                            }

                            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                                if (!wsDone.isCompleted) wsDone.complete(false)
                            }
                        }
                    )
                )

                val promptResp = remoteAiClient.postJson(
                    serviceId = RemoteServiceId.COMFYUI,
                    path = "/prompt",
                    jsonBody = promptEnvelope,
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    cancellationToken = cancellationToken
                )
                val promptObj = ImmichJson.parseObjectOrNull(promptResp.bodyText)
                    ?: throw IOException("ComfyUI /prompt returned invalid JSON.")
                val promptId = promptObj.nonBlankString("prompt_id")
                    ?: throw IOException("ComfyUI /prompt response missing prompt_id.")
                activePromptIdRef.set(promptId)
                promptSubmitted = true
                onProgress(ComfyUiLiveProgress.Queued(promptId))

                // Wait up to 90 s on WS, otherwise seamlessly fall back to /history/{prompt_id} polling.
                withTimeoutOrNull(90_000L) { wsDone.await() }
                wsErrorMsgRef.get()?.let { errMsg -> throw IOException(errMsg) }
                val imageRef = pollHistoryForOutputImage(promptId, cancellationToken)
                onProgress(ComfyUiLiveProgress.FetchingOutput)

                val query = buildString {
                    append("/view?filename=").append(URLEncoder.encode(imageRef.filename, StandardCharsets.UTF_8.name()))
                    if (imageRef.subfolder.isNotEmpty()) {
                        append("&subfolder=").append(URLEncoder.encode(imageRef.subfolder, StandardCharsets.UTF_8.name()))
                    }
                    append("&type=").append(URLEncoder.encode(imageRef.type, StandardCharsets.UTF_8.name()))
                }
                val viewResp = remoteAiClient.getJson(
                    serviceId = RemoteServiceId.COMFYUI,
                    path = query,
                    cancellationToken = cancellationToken
                )
                ComfyUiGenerationResult(
                    imageBytes = viewResp.bodyBytes,
                    mimeType = viewResp.contentType?.substringBefore(';') ?: "image/png",
                    promptId = promptId,
                    resolvedTier = viewResp.resolvedTier,
                    boundNodes = bound.boundSummary
                )
            } catch (ce: CancellationException) {
                runCatching { webSocketRef.get()?.cancel() }
                if (promptSubmitted) {
                    sendInterruptBestEffort()
                }
                throw ce
            } finally {
                runCatching { jobCancelHandle?.dispose() }
                runCatching { cancelReg?.close() }
                runCatching { webSocketRef.get()?.close(1000, "done") }
                progressScope.cancel()
                runCatching { wsClient.dispatcher.executorService.shutdown() }
                runCatching { wsClient.connectionPool.evictAll() }
            }
        }
    }

    private suspend fun sendInterruptBestEffort() {
        withContext(NonCancellable) {
            val interruptToken = RemoteAiCancellationToken()
            try {
                withTimeoutOrNull(INTERRUPT_TIMEOUT_MS) {
                    runCatching {
                        remoteAiClient.postJson(
                            serviceId = RemoteServiceId.COMFYUI,
                            path = "/interrupt",
                            jsonBody = "{}",
                            allowTier2Failover = false,
                            cancellationToken = interruptToken
                        )
                    }
                } ?: interruptToken.cancel()
            } finally {
                interruptToken.cancel()
            }
        }
    }

    private data class ComfyImageRef(val filename: String, val subfolder: String, val type: String)

    private suspend fun pollHistoryForOutputImage(
        promptId: String,
        cancellationToken: RemoteAiCancellationToken?
    ): ComfyImageRef {
        val deadlineMs = System.currentTimeMillis() + 180_000L
        while (System.currentTimeMillis() < deadlineMs) {
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()
            val histResp = remoteAiClient.getJson(
                serviceId = RemoteServiceId.COMFYUI,
                path = "/history/${URLEncoder.encode(promptId, StandardCharsets.UTF_8.name())}",
                cancellationToken = cancellationToken
            )
            parseHistoryError(histResp.bodyText, promptId)?.let { errMsg ->
                throw IOException(errMsg)
            }
            parseFirstOutputImage(histResp.bodyText, promptId)?.let { return it }
            delay(1_000L)
        }
        sendInterruptBestEffort()
        throw IOException("Timed out waiting for ComfyUI output image.")
    }

    private fun buildWebSocketClient(
        pinnedFingerprint: String,
        useClassicalTlsFallback: Boolean = false
    ): OkHttpClient {
        val builder = RemoteTlsPinning.configureOkHttpTls(
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS),
            pinnedFingerprint = pinnedFingerprint,
            useClassicalTlsFallback = useClassicalTlsFallback,
            allowCleartext = true
        )
        return builder.build()
    }

    companion object {
        private const val INTERRUPT_TIMEOUT_MS = 3_000L

        fun parseSystemStats(rawJson: String): ComfyUiSystemStats {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return ComfyUiSystemStats()
            val version = root.obj("system")?.nonBlankString("comfyui_version")
            val firstDevice = root.array("devices")?.objects()?.firstOrNull()
            return ComfyUiSystemStats(
                comfyVersion = version,
                deviceName = firstDevice?.nonBlankString("name"),
                vramTotalBytes = firstDevice?.long("vram_total"),
                vramFreeBytes = firstDevice?.long("vram_free")
            )
        }

        internal fun parseHistoryError(rawJson: String, promptId: String): String? {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
            val entry = root.obj(promptId)
                ?: root.fields.values.firstOrNull() as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
                ?: return null
            val status = entry.obj("status") ?: return null
            val statusStr = status.nonBlankString("status_str") ?: return null
            if (!statusStr.equals("error", ignoreCase = true)) return null
            val msgText = status.array("messages")?.elements
                ?.mapNotNull { it as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray }
                ?.firstOrNull { arr ->
                    (arr.elements.firstOrNull() as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive)
                        ?.asString.equals("execution_error", ignoreCase = true)
                }
                ?.elements?.getOrNull(1)
                ?.let { it as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject }
                ?.nonBlankString("exception_message")
            return msgText ?: "ComfyUI workflow failed with execution error."
        }

        private fun parseFirstOutputImage(rawJson: String, promptId: String): ComfyImageRef? {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
            val entry = root.obj(promptId) ?: root.fields.values.firstOrNull() as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject ?: return null
            val outputs = entry.obj("outputs") ?: return null
            outputs.fields.values.forEach { nodeOutElem ->
                val nodeOut = nodeOutElem as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject ?: return@forEach
                val img = nodeOut.array("images")?.objects()?.firstOrNull() ?: return@forEach
                val file = img.nonBlankString("filename") ?: return@forEach
                return ComfyImageRef(
                    filename = file,
                    subfolder = img.nonBlankString("subfolder").orEmpty(),
                    type = img.nonBlankString("type") ?: "output"
                )
            }
            return null
        }

        fun toWebSocketUrl(baseHttpUrl: String, clientId: String): String {
            val clean = baseHttpUrl.trimEnd('/')
            val wsBase = when {
                clean.startsWith("https://", ignoreCase = true) -> "wss://" + clean.substring(8)
                clean.startsWith("http://", ignoreCase = true) -> "ws://" + clean.substring(7)
                else -> "ws://$clean"
            }
            return "$wsBase/ws?clientId=${URLEncoder.encode(clientId, StandardCharsets.UTF_8.name())}"
        }
    }
}
