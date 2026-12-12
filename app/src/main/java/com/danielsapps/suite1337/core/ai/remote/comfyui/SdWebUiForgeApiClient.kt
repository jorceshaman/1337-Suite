package com.danielsapps.suite1337.core.ai.remote.comfyui

import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Base64

/**
 * 2-tier **SD WebUI / Forge** (AUTOMATIC1111 compatible) REST client routed through
 * [RemoteAiClient] (`1/1` GPU host mutex, EXIF stripping, and `ServiceQuotaMonitor` VRAM cache).
 */
class SdWebUiForgeApiClient(
    private val remoteAiClient: RemoteAiClient,
    private val quotaMonitor: ServiceQuotaMonitor
) {
    suspend fun fetchModels(
        cancellationToken: RemoteAiCancellationToken? = null
    ): List<SdWebUiModelInfo> {
        val resp = remoteAiClient.getJson(
            serviceId = RemoteServiceId.SD_WEBUI_FORGE,
            path = "/sdapi/v1/sd-models",
            cancellationToken = cancellationToken
        )
        return parseModels(resp.bodyText)
    }

    suspend fun fetchMemoryStats(
        cancellationToken: RemoteAiCancellationToken? = null
    ): SdWebUiMemoryStats {
        val resp = remoteAiClient.getJson(
            serviceId = RemoteServiceId.SD_WEBUI_FORGE,
            path = "/sdapi/v1/memory",
            cancellationToken = cancellationToken
        )
        val stats = parseMemoryStats(resp.bodyText)
        if (stats.vramTotalBytes != null && stats.vramTotalBytes > 0L) {
            runCatching {
                quotaMonitor.updateRemoteQuotaCache(
                    serviceId = RemoteServiceId.SD_WEBUI_FORGE,
                    usedBytes = stats.vramUsedBytes,
                    totalBytes = stats.vramTotalBytes,
                    availableBytes = stats.vramFreeBytes,
                    note = "CUDA VRAM"
                )
            }
        }
        return stats
    }

    suspend fun txt2img(
        params: SdWebUiGenerationParams,
        cancellationToken: RemoteAiCancellationToken? = null
    ): SdWebUiGenerationResult {
        val bodyMap = LinkedHashMap<String, Any?>().apply {
            put("prompt", params.positivePrompt)
            put("negative_prompt", params.negativePrompt)
            put("steps", params.steps.coerceIn(1, 150))
            put("cfg_scale", params.cfgScale.coerceIn(0.5f, 30f).toDouble())
            put("width", params.width.coerceIn(64, 4096))
            put("height", params.height.coerceIn(64, 4096))
            put("seed", params.seed)
            put("sampler_name", params.samplerName)
            if (!params.checkpointOverride.isNullOrBlank()) {
                put("override_settings", ImmichJson.obj("sd_model_checkpoint" to params.checkpointOverride))
            }
        }
        val jsonBody = ImmichJson.stringify(ImmichJson.obj(*bodyMap.entries.map { it.key to it.value }.toTypedArray()))
        return remoteAiClient.withHostPermit(RemoteServiceId.SD_WEBUI_FORGE) {
            try {
                val resp = remoteAiClient.postJson(
                    serviceId = RemoteServiceId.SD_WEBUI_FORGE,
                    path = "/sdapi/v1/txt2img",
                    jsonBody = jsonBody,
                    cancellationToken = cancellationToken
                )
                decodeImageResult(resp.bodyText, resp.resolvedTier)
            } catch (ce: CancellationException) {
                sendInterruptBestEffort()
                throw ce
            }
        }
    }

    suspend fun img2img(
        sourceImagePngBytes: ByteArray,
        maskImagePngBytes: ByteArray?,
        params: SdWebUiGenerationParams,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        cancellationToken: RemoteAiCancellationToken? = null
    ): SdWebUiGenerationResult {
        val sanitized = remoteAiClient.privacyGuard.sanitizeEncodedBytesInMemory(sourceImagePngBytes, "image/png").bytes
        val initB64 = Base64.getEncoder().encodeToString(sanitized)
        val bodyMap = LinkedHashMap<String, Any?>().apply {
            put("init_images", ImmichJson.arr(listOf(initB64)))
            put("prompt", params.positivePrompt)
            put("negative_prompt", params.negativePrompt)
            put("steps", params.steps.coerceIn(1, 150))
            put("cfg_scale", params.cfgScale.coerceIn(0.5f, 30f).toDouble())
            put("denoising_strength", params.denoisingStrength.coerceIn(0.01f, 1.0f).toDouble())
            put("width", params.width.coerceIn(64, 4096))
            put("height", params.height.coerceIn(64, 4096))
            put("seed", params.seed)
            put("sampler_name", params.samplerName)
            if (maskImagePngBytes != null && maskImagePngBytes.isNotEmpty()) {
                put("mask", Base64.getEncoder().encodeToString(maskImagePngBytes))
                put("mask_blur", params.maskBlur.coerceIn(0, 64))
                put("inpainting_fill", params.inpaintingFill.coerceIn(0, 3))
                put("inpaint_full_res", false)
            }
            if (!params.checkpointOverride.isNullOrBlank()) {
                put("override_settings", ImmichJson.obj("sd_model_checkpoint" to params.checkpointOverride))
            }
        }
        val jsonBody = ImmichJson.stringify(ImmichJson.obj(*bodyMap.entries.map { it.key to it.value }.toTypedArray()))
        val payloadBytes = (sanitized.size + (maskImagePngBytes?.size ?: 0)).toLong()
        return remoteAiClient.withHostPermit(
            serviceId = RemoteServiceId.SD_WEBUI_FORGE,
            payloadBytes = payloadBytes
        ) {
            try {
                val resp = remoteAiClient.postJson(
                    serviceId = RemoteServiceId.SD_WEBUI_FORGE,
                    path = "/sdapi/v1/img2img",
                    jsonBody = jsonBody,
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    cancellationToken = cancellationToken
                )
                decodeImageResult(resp.bodyText, resp.resolvedTier)
            } catch (ce: CancellationException) {
                sendInterruptBestEffort()
                throw ce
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
                            serviceId = RemoteServiceId.SD_WEBUI_FORGE,
                            path = "/sdapi/v1/interrupt",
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

    companion object {
        private const val INTERRUPT_TIMEOUT_MS = 3_000L
        fun parseModels(rawJson: String): List<SdWebUiModelInfo> {
            val arr = ImmichJson.parseArrayOrNull(rawJson) ?: return emptyList()
            return arr.objects().mapNotNull { obj ->
                val title = obj.nonBlankString("title") ?: return@mapNotNull null
                SdWebUiModelInfo(
                    title = title,
                    modelName = obj.nonBlankString("model_name") ?: title
                )
            }
        }

        fun parseMemoryStats(rawJson: String): SdWebUiMemoryStats {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return SdWebUiMemoryStats()
            val cudaSys = root.obj("cuda")?.obj("system") ?: return SdWebUiMemoryStats()
            val total = cudaSys.long("total")
            val free = cudaSys.long("free")
            val used = cudaSys.long("used")
                ?: if (total != null && free != null) (total - free).coerceAtLeast(0L) else null
            return SdWebUiMemoryStats(
                vramTotalBytes = total,
                vramUsedBytes = used,
                vramFreeBytes = free
            )
        }

        private fun decodeImageResult(
            rawJson: String,
            tier: com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
        ): SdWebUiGenerationResult {
            val root = ImmichJson.parseObjectOrNull(rawJson)
                ?: throw IOException("SD WebUI / Forge returned invalid JSON.")
            val firstB64 = root.array("images")?.elements?.firstOrNull()
                ?.let { (it as? com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive)?.asString }
                ?.substringAfter("base64,")
                ?.trim()
                ?: throw IOException("SD WebUI / Forge response contained no images.")
            val bytes = Base64.getDecoder().decode(firstB64)
            return SdWebUiGenerationResult(
                imageBytes = bytes,
                infoJson = root.nonBlankString("info").orEmpty(),
                resolvedTier = tier
            )
        }
    }
}
