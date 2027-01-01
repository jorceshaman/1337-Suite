package com.danielsapps.suite1337.core.ai.providers

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.SanitizedOutboundImage
import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpException
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject

/**
 * Pure-HTTP 2-tier adapter for private Self-Hosted **Ollama**, **LM Studio**, and **vLLM /
 * OpenAI-compatible** LLM & Vision servers ([RemoteServiceId.SELF_HOSTED_LLM]).
 *
 * - Runs completely uncapped over Tier 1 LAN (e.g., `http://192.168.1.50:11434`) with seamless
 *   Tier 2 fallback (`https://llm.example.com`) via [RemoteAiClient].
 * - Continues operating even when external Cloud BYOK is disabled or hard-blocked.
 * - Supports both `/v1/models` + `/v1/chat/completions` (Ollama v0.1.24+, LM Studio, vLLM) AND
 *   native Ollama `/api/tags` + `/api/chat` fallback automatically on HTTP 404.
 */
class SelfHostedVisionLlmAdapter(
    private val remoteAiClient: RemoteAiClient,
    private val configRepository: ServerConfigRepository,
    private val quotaManager: CloudAiQuotaManager
) {
    private val serviceId = RemoteServiceId.SELF_HOSTED_LLM

    suspend fun listModels(
        cancellationToken: RemoteAiCancellationToken? = null
    ): List<AiRemoteModelOption> {
        val openAiResp = try {
            remoteAiClient.getJson(
                serviceId = serviceId,
                path = "/v1/models",
                cancellationToken = cancellationToken
            )
        } catch (httpEx: RemoteAiHttpException) {
            if (httpEx.statusCode == 404) {
                val ollamaResp = remoteAiClient.getJson(
                    serviceId = serviceId,
                    path = "/api/tags",
                    cancellationToken = cancellationToken
                )
                return parseOllamaTags(ollamaResp.bodyText)
            }
            throw httpEx
        }

        val parsedObj = ImmichJson.parseObjectOrNull(openAiResp.bodyText)
        val openAiModels = parsedObj?.array("data")?.objects().orEmpty().mapNotNull { obj ->
            val id = obj.nonBlankString("id") ?: return@mapNotNull null
            AiRemoteModelOption(id = id, displayName = id, supportsVision = true)
        }
        if (openAiModels.isNotEmpty()) return openAiModels
        return parseOllamaTags(openAiResp.bodyText)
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
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.modelName.trim().ifBlank { DEFAULT_SELF_HOSTED_VISION_MODEL }

        val instruction = buildVisionPrompt(taskKind, customUserPrompt)
        val b64 = Base64Codec.encode(image.bytes)
        val dataUrl = "data:${image.mimeType};base64,$b64"

        val openAiBody = ImmichJson.stringify(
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

        val response = try {
            remoteAiClient.postJson(
                serviceId = serviceId,
                path = "/v1/chat/completions",
                jsonBody = openAiBody,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                isBatchOrAutoUpload = isBatchOrAutoUpload,
                cancellationToken = cancellationToken
            )
        } catch (httpEx: RemoteAiHttpException) {
            if (httpEx.statusCode == 404) {
                val ollamaBody = ImmichJson.stringify(
                    ImmichJson.obj(
                        "model" to model,
                        "stream" to false,
                        "messages" to ImmichJson.arr(
                            listOf(
                                ImmichJson.obj(
                                    "role" to "user",
                                    "content" to instruction,
                                    "images" to ImmichJson.arr(listOf(b64))
                                )
                            )
                        )
                    )
                )
                remoteAiClient.postJson(
                    serviceId = serviceId,
                    path = "/api/chat",
                    jsonBody = ollamaBody,
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    isBatchOrAutoUpload = isBatchOrAutoUpload,
                    cancellationToken = cancellationToken
                )
            } else {
                throw httpEx
            }
        }

        val (rawContent, usage) = extractChatContentAndUsage(response.bodyText)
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
        val badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model)
        return AiVisionAnalysisResult(
            tags = parsed.tags,
            description = parsed.description,
            ocrText = parsed.ocrText,
            suggestedFilenameStem = parsed.suggestedStem,
            refinedPrompt = null,
            modelUsed = model,
            badge = badge,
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
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.modelName.trim().ifBlank { DEFAULT_SELF_HOSTED_TEXT_MODEL }

        val prompt = buildBatchRenamePrompt(items, namingStyleHint)
        val (content, usage, _) = executeTextChat(
            model = model,
            prompt = prompt,
            operationType = AiVisionTaskKind.BATCH_RENAME.name,
            cancellationToken = cancellationToken
        )
        return LlmStructuredOutputParser.parseBatchRenameSuggestions(content, items) to usage
    }

    suspend fun refineDiffusionPrompt(
        draftPrompt: String,
        toolContext: String = "IOPaint object inpainting / image generation",
        negativeHint: String = "",
        modelOverride: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiPromptRefinementResult {
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.modelName.trim().ifBlank { DEFAULT_SELF_HOSTED_TEXT_MODEL }

        val prompt = buildPromptRefineInstruction(draftPrompt, toolContext, negativeHint)
        val (content, usage, resolvedTier) = executeTextChat(
            model = model,
            prompt = prompt,
            operationType = AiVisionTaskKind.PROMPT_REFINE.name,
            cancellationToken = cancellationToken
        )
        val (pos, neg, notes) = LlmStructuredOutputParser.parsePromptRefinement(content, draftPrompt)
        return AiPromptRefinementResult(
            positivePrompt = pos,
            negativePrompt = neg,
            notes = notes,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, resolvedTier, model),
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
        val cfg = configRepository.getConfig(serviceId)
        val model = modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: cfg.modelName.trim().ifBlank { DEFAULT_SELF_HOSTED_TEXT_MODEL }
        val messages = buildList {
            if (systemInstruction.isNotBlank()) {
                add(ImmichJson.obj("role" to "system", "content" to systemInstruction.trim()))
            }
            add(ImmichJson.obj("role" to "user", "content" to userPrompt))
        }
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "model" to model,
                "temperature" to temperature,
                "messages" to ImmichJson.arr(messages)
            )
        )
        val response = try {
            remoteAiClient.postJson(
                serviceId = serviceId,
                path = "/v1/chat/completions",
                jsonBody = body,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                isBatchOrAutoUpload = isBatchOrAutoUpload,
                cancellationToken = cancellationToken
            )
        } catch (httpEx: RemoteAiHttpException) {
            if (httpEx.statusCode == 404) {
                val ollamaBody = ImmichJson.stringify(
                    ImmichJson.obj(
                        "model" to model,
                        "stream" to false,
                        "messages" to ImmichJson.arr(messages)
                    )
                )
                remoteAiClient.postJson(
                    serviceId = serviceId,
                    path = "/api/chat",
                    jsonBody = ollamaBody,
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    isBatchOrAutoUpload = isBatchOrAutoUpload,
                    cancellationToken = cancellationToken
                )
            } else {
                throw httpEx
            }
        }
        val (content, usage) = extractChatContentAndUsage(response.bodyText)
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

    private suspend fun executeTextChat(
        model: String,
        prompt: String,
        operationType: String,
        cancellationToken: RemoteAiCancellationToken?
    ): Triple<String, AiTokenUsage, com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState> {
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "model" to model,
                "temperature" to 0.2,
                "messages" to ImmichJson.arr(
                    listOf(ImmichJson.obj("role" to "user", "content" to prompt))
                )
            )
        )
        val response = try {
            remoteAiClient.postJson(
                serviceId = serviceId,
                path = "/v1/chat/completions",
                jsonBody = body,
                cancellationToken = cancellationToken
            )
        } catch (httpEx: RemoteAiHttpException) {
            if (httpEx.statusCode == 404) {
                val ollamaBody = ImmichJson.stringify(
                    ImmichJson.obj(
                        "model" to model,
                        "stream" to false,
                        "messages" to ImmichJson.arr(
                            listOf(ImmichJson.obj("role" to "user", "content" to prompt))
                        )
                    )
                )
                remoteAiClient.postJson(
                    serviceId = serviceId,
                    path = "/api/chat",
                    jsonBody = ollamaBody,
                    cancellationToken = cancellationToken
                )
            } else {
                throw httpEx
            }
        }
        val (content, usage) = extractChatContentAndUsage(response.bodyText)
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
        return Triple(content, usage, response.resolvedTier)
    }

    private fun parseOllamaTags(rawJson: String): List<AiRemoteModelOption> {
        val obj = ImmichJson.parseObjectOrNull(rawJson) ?: return emptyList()
        return obj.array("models")?.objects().orEmpty().mapNotNull { m ->
            val name = m.nonBlankString("name") ?: m.nonBlankString("model") ?: return@mapNotNull null
            AiRemoteModelOption(id = name, displayName = name, supportsVision = true)
        }
    }

    companion object {
        const val DEFAULT_SELF_HOSTED_VISION_MODEL = "qwen2.5vl:7b"
        const val DEFAULT_SELF_HOSTED_TEXT_MODEL = "qwen2.5:7b"

        fun extractChatContentAndUsage(rawJson: String): Pair<String, AiTokenUsage> {
            val obj = ImmichJson.parseObjectOrNull(rawJson)
                ?: return rawJson.trim() to AiTokenUsage()

            // OpenAI /v1/chat/completions shape
            val firstChoice = obj.array("choices")?.objects()?.firstOrNull()
            val openAiContent = firstChoice?.obj("message")?.nonBlankString("content")
                ?: obj.obj("message")?.nonBlankString("content") // Native Ollama /api/chat shape
                ?: obj.nonBlankString("response") // Native Ollama /api/generate shape
                ?: ""

            val usageObj = obj.obj("usage")
            val promptTok = usageObj?.long("prompt_tokens")
                ?: obj.long("prompt_eval_count")
                ?: 0L
            val outputTok = usageObj?.long("completion_tokens")
                ?: obj.long("eval_count")
                ?: 0L
            val totalTok = usageObj?.long("total_tokens")
                ?: (promptTok + outputTok)

            return openAiContent.trim() to AiTokenUsage(
                promptTokens = promptTok.coerceAtLeast(0L),
                outputTokens = outputTok.coerceAtLeast(0L),
                totalTokens = totalTok.coerceAtLeast(promptTok + outputTok)
            )
        }

        fun buildVisionPrompt(taskKind: AiVisionTaskKind, extraPrompt: String): String {
            val custom = extraPrompt.trim()
            val extraNote = if (custom.isNotEmpty()) "\nUser instruction: $custom" else ""
            return when (taskKind) {
                AiVisionTaskKind.AUTO_TAGS ->
                    """Analyze the image carefully. Respond ONLY with a compact JSON object: {"tags": ["tag1", "tag2", ...], "suggested_filename": "short_descriptive_stem"}. Provide 5 to 12 accurate lowercase searchable tags covering objects, scene, lighting, subject, and style.$extraNote"""
                AiVisionTaskKind.SEARCH_CAPTION ->
                    """Describe the image in 1-2 concrete natural-language sentences suitable for photo search. Respond ONLY with JSON: {"description": "...", "tags": ["..."]}.$extraNote"""
                AiVisionTaskKind.OCR_EXTRACT ->
                    """Extract all legible printed or handwritten text from this image accurately, preserving line breaks. Respond ONLY with JSON: {"ocr_text": "...", "tags": ["document", ...]}.$extraNote"""
                else ->
                    """Inspect this image thoroughly and respond ONLY with a JSON object:
{"tags": ["5 to 12 concise lowercase search tags"], "description": "1-2 sentence natural-language scene description for offline search", "ocr_text": "exact legible text seen in the image or empty string", "suggested_filename": "concise_descriptive_stem_without_extension"}.$extraNote"""
            }
        }

        fun buildBatchRenamePrompt(
            items: List<AiBatchRenameInput>,
            namingStyleHint: String
        ): String {
            val serializedItems = items.joinToString("\n") { item ->
                val metaParts = listOfNotNull(
                    item.exifDateIso?.takeIf { it.isNotBlank() }?.let { "date=$it" },
                    item.exifCamera?.takeIf { it.isNotBlank() }?.let { "camera=$it" },
                    item.existingTags.takeIf { it.isNotEmpty() }?.let { "tags=${it.joinToString(",")}" },
                    item.captionOrOcrHint?.takeIf { it.isNotBlank() }?.let { "hint=${it.take(100)}" }
                ).joinToString("; ")
                "- id=\"${item.id}\" original=\"${item.currentFileName}\" ${if (metaParts.isNotEmpty()) "($metaParts)" else ""}"
            }
            return """Suggest clean filesystem-safe filename stems (NO file extensions, only lowercase letters, digits, underscores, max 60 chars) following this style: $namingStyleHint.
Respond ONLY with a JSON array matching each input id:
[{"id":"...","suggested_stem":"...","reason":"..."}]
Files:
$serializedItems"""
        }

        fun buildPromptRefineInstruction(
            draftPrompt: String,
            toolContext: String,
            negativeHint: String
        ): String = """Refine this image diffusion / editing prompt for $toolContext so it preserves realistic lighting, texture, and composition without verbosity.
Draft prompt: "$draftPrompt"
${if (negativeHint.isNotBlank()) "Current negative prompt: \"$negativeHint\"" else ""}
Respond ONLY with JSON:
{"refined_prompt": "...", "negative_prompt": "...", "notes": "1-sentence tip"}"""
    }
}
