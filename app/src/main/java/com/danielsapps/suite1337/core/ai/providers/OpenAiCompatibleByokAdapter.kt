package com.danielsapps.suite1337.core.ai.providers

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.SanitizedOutboundImage
import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.ai.remote.MultipartPart
import com.danielsapps.suite1337.core.ai.remote.PreparedMultipartPayload
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import java.io.IOException

/**
 * Pure-HTTP adapter for **OpenAI-Compatible Cloud BYOK** ([RemoteServiceId.OPENAI_COMPATIBLE]):
 *
 * - Supports `/v1/models`, `/v1/chat/completions` (vision tagging/OCR/caption/rename/prompt refine),
 *   `/v1/images/generations`, and `/v1/images/edits` (multipart PNG + transparent-mask PNG from
 *   [UnifiedMaskingCanvas]).
 * - Enforces hard daily/monthly token, request, and image caps via [CloudAiQuotaManager] and routes
 *   all payloads through [RemoteAiClient] + [CloudAiPrivacyGuard].
 */
class OpenAiCompatibleByokAdapter(
    private val remoteAiClient: RemoteAiClient,
    private val configRepository: ServerConfigRepository,
    private val quotaManager: CloudAiQuotaManager
) {
    private val serviceId = RemoteServiceId.OPENAI_COMPATIBLE

    suspend fun listModels(
        cancellationToken: RemoteAiCancellationToken? = null
    ): List<AiRemoteModelOption> {
        val resp = remoteAiClient.getJson(
            serviceId = serviceId,
            path = "/v1/models",
            cancellationToken = cancellationToken
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText) ?: return emptyList()
        return obj.array("data")?.objects().orEmpty().mapNotNull { m ->
            val id = m.nonBlankString("id") ?: return@mapNotNull null
            AiRemoteModelOption(
                id = id,
                displayName = id,
                supportsVision = true,
                supportsImageGen = id.contains("image", ignoreCase = true) || id.contains("dall", ignoreCase = true)
            )
        }
    }

    suspend fun analyzeImage(
        image: SanitizedOutboundImage,
        taskKind: AiVisionTaskKind = AiVisionTaskKind.FULL_ENRICHMENT,
        modelOverride: String? = null,
        customUserPrompt: String = "",
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiVisionAnalysisResult {
        quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1)
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.modelName.trim().ifBlank { DEFAULT_OPENAI_VISION_MODEL }

        val instruction = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = SelfHostedVisionLlmAdapter.buildVisionPrompt(taskKind, customUserPrompt),
            serviceId = serviceId,
            resolvedUrl = cfg.effectiveTier2Url
        )
        val dataUrl = "data:${image.mimeType};base64,${Base64Codec.encode(image.bytes)}"
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "model" to model,
                "temperature" to 0.15,
                "messages" to ImmichJson.arr(
                    listOf(
                        ImmichJson.obj(
                            "role" to "user",
                            "content" to ImmichJson.arr(
                                listOf(
                                    ImmichJson.obj("type" to "text", "text" to instruction),
                                    ImmichJson.obj(
                                        "type" to "image_url",
                                        "image_url" to ImmichJson.obj("url" to dataUrl)
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )

        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1/chat/completions",
            jsonBody = body,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = isBatchOrAutoUpload,
            cancellationToken = cancellationToken
        )

        val (rawContent, usage) = SelfHostedVisionLlmAdapter.extractChatContentAndUsage(response.bodyText)
        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            promptTokens = usage.promptTokens,
            outputTokens = usage.outputTokens,
            totalTokensOverride = usage.totalTokens,
            requestCount = 1,
            imageCallCount = 0,
            modelName = model,
            operationType = taskKind.name
        )

        val parsed = LlmStructuredOutputParser.parseVisionOutput(rawContent, taskKind)
        return AiVisionAnalysisResult(
            tags = parsed.tags,
            description = parsed.description,
            ocrText = parsed.ocrText,
            suggestedFilenameStem = parsed.suggestedStem,
            refinedPrompt = null,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model),
            tokenUsage = usage,
            resolvedTier = response.resolvedTier
        )
    }

    suspend fun suggestBatchRename(
        items: List<AiBatchRenameInput>,
        namingStyleHint: String = "concise descriptive snake_case with subject and date if known",
        modelOverride: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null
    ): Pair<List<AiBatchRenameSuggestion>, AiTokenUsage> {
        quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1)
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.modelName.trim().ifBlank { DEFAULT_OPENAI_VISION_MODEL }

        val prompt = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = SelfHostedVisionLlmAdapter.buildBatchRenamePrompt(items, namingStyleHint),
            serviceId = serviceId,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
        )
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "model" to model,
                "temperature" to 0.2,
                "messages" to ImmichJson.arr(
                    listOf(ImmichJson.obj("role" to "user", "content" to prompt))
                )
            )
        )
        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1/chat/completions",
            jsonBody = body,
            cancellationToken = cancellationToken
        )
        val (content, usage) = SelfHostedVisionLlmAdapter.extractChatContentAndUsage(response.bodyText)
        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            promptTokens = usage.promptTokens,
            outputTokens = usage.outputTokens,
            totalTokensOverride = usage.totalTokens,
            requestCount = 1,
            imageCallCount = 0,
            modelName = model,
            operationType = AiVisionTaskKind.BATCH_RENAME.name
        )
        return LlmStructuredOutputParser.parseBatchRenameSuggestions(content, items) to usage
    }

    suspend fun refineDiffusionPrompt(
        draftPrompt: String,
        toolContext: String = "IOPaint / Cloud Image Edit",
        negativeHint: String = "",
        modelOverride: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiPromptRefinementResult {
        quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1)
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.modelName.trim().ifBlank { DEFAULT_OPENAI_VISION_MODEL }

        val prompt = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = SelfHostedVisionLlmAdapter.buildPromptRefineInstruction(draftPrompt, toolContext, negativeHint),
            serviceId = serviceId,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
        )
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "model" to model,
                "temperature" to 0.2,
                "messages" to ImmichJson.arr(
                    listOf(ImmichJson.obj("role" to "user", "content" to prompt))
                )
            )
        )
        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1/chat/completions",
            jsonBody = body,
            cancellationToken = cancellationToken
        )
        val (content, usage) = SelfHostedVisionLlmAdapter.extractChatContentAndUsage(response.bodyText)
        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            promptTokens = usage.promptTokens,
            outputTokens = usage.outputTokens,
            totalTokensOverride = usage.totalTokens,
            requestCount = 1,
            imageCallCount = 0,
            modelName = model,
            operationType = AiVisionTaskKind.PROMPT_REFINE.name
        )
        val (pos, neg, notes) = LlmStructuredOutputParser.parsePromptRefinement(content, draftPrompt)
        return AiPromptRefinementResult(
            positivePrompt = pos,
            negativePrompt = neg,
            notes = notes,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model),
            tokenUsage = usage
        )
    }

    suspend fun completeTextPrompt(
        systemInstruction: String,
        userPrompt: String,
        temperature: Double = 0.2,
        operationType: String = "TEXT_ASSISTANT",
        modelOverride: String? = null,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiTextCompletionResult {
        quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1)
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.modelName.trim().ifBlank { DEFAULT_OPENAI_VISION_MODEL }

        val safeSystem = if (systemInstruction.isNotBlank()) {
            remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
                rawText = systemInstruction,
                serviceId = serviceId,
                resolvedUrl = cfg.effectiveTier2Url
            )
        } else ""
        val safeUser = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = userPrompt,
            serviceId = serviceId,
            resolvedUrl = cfg.effectiveTier2Url
        )
        val messages = buildList {
            if (safeSystem.isNotBlank()) {
                add(ImmichJson.obj("role" to "system", "content" to safeSystem))
            }
            add(ImmichJson.obj("role" to "user", "content" to safeUser))
        }
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "model" to model,
                "temperature" to temperature,
                "messages" to ImmichJson.arr(messages)
            )
        )
        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1/chat/completions",
            jsonBody = body,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = isBatchOrAutoUpload,
            cancellationToken = cancellationToken
        )
        val (content, usage) = SelfHostedVisionLlmAdapter.extractChatContentAndUsage(response.bodyText)
        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            promptTokens = usage.promptTokens,
            outputTokens = usage.outputTokens,
            totalTokensOverride = usage.totalTokens,
            requestCount = 1,
            imageCallCount = 0,
            modelName = model,
            operationType = operationType
        )
        return AiTextCompletionResult(
            text = content,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model),
            tokenUsage = usage,
            resolvedTier = response.resolvedTier
        )
    }

    suspend fun generateImage(
        prompt: String,
        modelOverride: String? = null,
        size: String = "1024x1024",
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiImageGenerationResult {
        quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1, plannedImageCalls = 1)
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.imageModelName.trim().ifBlank { DEFAULT_OPENAI_IMAGE_MODEL }
        val safePrompt = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = prompt,
            serviceId = serviceId,
            resolvedUrl = cfg.effectiveTier2Url
        )

        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "model" to model,
                "prompt" to safePrompt,
                "n" to 1,
                "size" to size,
                "response_format" to "b64_json"
            )
        )
        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1/images/generations",
            jsonBody = body,
            cancellationToken = cancellationToken
        )
        val (bytes, revisedPrompt, usage) = parseImageResponse(response.bodyText)
        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            promptTokens = usage.promptTokens,
            outputTokens = usage.outputTokens,
            totalTokensOverride = usage.totalTokens,
            requestCount = 1,
            imageCallCount = 1,
            modelName = model,
            operationType = AiVisionTaskKind.IMAGE_GENERATE.name
        )
        return AiImageGenerationResult(
            imageBytes = bytes,
            mimeType = "image/png",
            textNote = revisedPrompt,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model),
            tokenUsage = usage,
            resolvedTier = response.resolvedTier
        )
    }

    suspend fun editImage(
        prompt: String,
        sourcePngOrImage: SanitizedOutboundImage,
        openAiMaskPngBytes: ByteArray?,
        modelOverride: String? = null,
        size: String = "1024x1024",
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiImageGenerationResult {
        quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1, plannedImageCalls = 1)
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.imageModelName.trim().ifBlank { DEFAULT_OPENAI_IMAGE_MODEL }
        val safePrompt = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = prompt,
            serviceId = serviceId,
            resolvedUrl = cfg.effectiveTier2Url
        )

        val ext = if (sourcePngOrImage.mimeType.contains("png", ignoreCase = true)) "png" else "jpg"
        val parts = mutableListOf<MultipartPart>(
            MultipartPart.TextField("model", model),
            MultipartPart.TextField("prompt", safePrompt),
            MultipartPart.TextField("n", "1"),
            MultipartPart.TextField("size", size),
            MultipartPart.BinaryFile(
                fieldName = "image",
                fileName = "source.$ext",
                mimeType = sourcePngOrImage.mimeType,
                bytes = sourcePngOrImage.bytes
            )
        )
        if (openAiMaskPngBytes != null) {
            parts += MultipartPart.BinaryFile(
                fieldName = "mask",
                fileName = "mask.png",
                mimeType = "image/png",
                bytes = openAiMaskPngBytes
            )
        }

        val response = remoteAiClient.executeMultipart(
            serviceId = serviceId,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = false,
            cancellationToken = cancellationToken
        ) {
            PreparedMultipartPayload(
                path = "/v1/images/edits",
                parts = parts
            )
        }
        val (bytes, revisedPrompt, usage) = parseImageResponse(response.bodyText)
        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            promptTokens = usage.promptTokens,
            outputTokens = usage.outputTokens,
            totalTokensOverride = usage.totalTokens,
            requestCount = 1,
            imageCallCount = 1,
            modelName = model,
            operationType = AiVisionTaskKind.IMAGE_EDIT.name
        )
        return AiImageGenerationResult(
            imageBytes = bytes,
            mimeType = "image/png",
            textNote = revisedPrompt,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model),
            tokenUsage = usage,
            resolvedTier = response.resolvedTier
        )
    }

    companion object {
        const val DEFAULT_OPENAI_VISION_MODEL = "gpt-4o-mini"
        const val DEFAULT_OPENAI_IMAGE_MODEL = "gpt-image-1"

        fun parseImageResponse(rawJson: String): Triple<ByteArray, String?, AiTokenUsage> {
            val root = ImmichJson.parseObjectOrNull(rawJson)
                ?: throw IOException("Invalid OpenAI-compatible image response JSON.")
            val firstData = root.array("data")?.objects()?.firstOrNull()
                ?: throw IOException("Image response missing data array.")
            val b64 = firstData.nonBlankString("b64_json")
                ?: throw IOException("OpenAI-compatible image endpoint did not return b64_json bytes.")
            val revised = firstData.nonBlankString("revised_prompt")
            val usageObj = root.obj("usage")
            val inputTok = usageObj?.long("input_tokens") ?: usageObj?.long("prompt_tokens") ?: 0L
            val outputTok = usageObj?.long("output_tokens") ?: usageObj?.long("completion_tokens") ?: 0L
            val totalTok = usageObj?.long("total_tokens") ?: (inputTok + outputTok)
            return Triple(
                Base64Codec.decode(b64),
                revised,
                AiTokenUsage(
                    promptTokens = inputTok,
                    outputTokens = outputTok,
                    totalTokens = totalTok,
                    imageCalls = 1
                )
            )
        }
    }
}
