package com.danielsapps.suite1337.core.ai.providers

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.SanitizedOutboundImage
import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import java.io.IOException
import java.util.Locale

/**
 * Strictly opt-in pure-HTTP adapter for **Google Gemini Cloud BYOK** ([RemoteServiceId.GEMINI_CLOUD]):
 *
 * - Multimodal vision tagging, OCR, natural-language search descriptions, smart batch rename,
 *   and diffusion prompt refinement via `:generateContent`.
 * - Cloud image generation & masked/prompt-guided editing via Nano Banana (`gemini-2.5-flash-image`
 *   `:generateContent`) and Imagen (`imagen-3.0-*` / `imagen-4.0-*` `:predict`).
 * - Always checks [CloudAiQuotaManager.requireWithinHardCaps] and relies on [RemoteAiClient] +
 *   [CloudAiPrivacyGuard] for global opt-in/kill-switch gating, `.nomedia`/vault protection, and
 *   EXIF-stripped in-memory outbound payloads.
 */
class GeminiCloudByokAdapter(
    private val remoteAiClient: RemoteAiClient,
    private val configRepository: ServerConfigRepository,
    private val quotaManager: CloudAiQuotaManager
) {
    private val serviceId = RemoteServiceId.GEMINI_CLOUD

    suspend fun listModels(
        cancellationToken: RemoteAiCancellationToken? = null
    ): List<AiRemoteModelOption> {
        val resp = remoteAiClient.getJson(
            serviceId = serviceId,
            path = "/v1beta/models",
            cancellationToken = cancellationToken
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText) ?: return emptyList()
        return obj.array("models")?.objects().orEmpty().mapNotNull { m ->
            val rawName = m.nonBlankString("name") ?: return@mapNotNull null
            val shortId = rawName.removePrefix("models/")
            val display = m.nonBlankString("displayName") ?: shortId
            val methods = m.array("supportedGenerationMethods")?.strings().orEmpty()
                .map { it.lowercase(Locale.US) }
            val isImage = shortId.contains("image", ignoreCase = true) ||
                shortId.contains("imagen", ignoreCase = true) ||
                "predict" in methods
            AiRemoteModelOption(
                id = shortId,
                displayName = display,
                supportsVision = !shortId.startsWith("embedding", ignoreCase = true),
                supportsImageGen = isImage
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
        val model = normalizeModelId(
            modelOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: cfg.modelName.trim().ifBlank { DEFAULT_GEMINI_VISION_MODEL }
        )

        val prompt = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = SelfHostedVisionLlmAdapter.buildVisionPrompt(taskKind, customUserPrompt),
            serviceId = serviceId,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
        )
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "contents" to ImmichJson.arr(
                    listOf(
                        ImmichJson.obj(
                            "parts" to ImmichJson.arr(
                                listOf(
                                    ImmichJson.obj("text" to prompt),
                                    ImmichJson.obj(
                                        "inlineData" to ImmichJson.obj(
                                            "mimeType" to image.mimeType,
                                            "data" to Base64Codec.encode(image.bytes)
                                        )
                                    )
                                )
                            )
                        )
                    )
                ),
                "generationConfig" to ImmichJson.obj(
                    "temperature" to 0.15,
                    "responseMimeType" to "application/json"
                )
            )
        )

        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1beta/models/$model:generateContent",
            jsonBody = body,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = isBatchOrAutoUpload,
            cancellationToken = cancellationToken
        )

        val (rawText, usage) = extractGenerateContentTextAndUsage(response.bodyText)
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

        val parsed = LlmStructuredOutputParser.parseVisionOutput(rawText, taskKind)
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
        val model = normalizeModelId(
            modelOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: cfg.modelName.trim().ifBlank { DEFAULT_GEMINI_VISION_MODEL }
        )
        val prompt = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = SelfHostedVisionLlmAdapter.buildBatchRenamePrompt(items, namingStyleHint),
            serviceId = serviceId,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
        )
        val (text, usage, _) = executeJsonTextGenerateContent(
            model = model,
            prompt = prompt,
            operationType = AiVisionTaskKind.BATCH_RENAME.name,
            cancellationToken = cancellationToken
        )
        return LlmStructuredOutputParser.parseBatchRenameSuggestions(text, items) to usage
    }

    suspend fun refineDiffusionPrompt(
        draftPrompt: String,
        toolContext: String = "IOPaint inpainting / Nano Banana / Imagen",
        negativeHint: String = "",
        modelOverride: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiPromptRefinementResult {
        quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1)
        val cfg = configRepository.getConfig(serviceId)
        val model = normalizeModelId(
            modelOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: cfg.modelName.trim().ifBlank { DEFAULT_GEMINI_VISION_MODEL }
        )
        val prompt = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = SelfHostedVisionLlmAdapter.buildPromptRefineInstruction(draftPrompt, toolContext, negativeHint),
            serviceId = serviceId,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
        )
        val (text, usage, resolvedTier) = executeJsonTextGenerateContent(
            model = model,
            prompt = prompt,
            operationType = AiVisionTaskKind.PROMPT_REFINE.name,
            cancellationToken = cancellationToken
        )
        val (pos, neg, notes) = LlmStructuredOutputParser.parsePromptRefinement(text, draftPrompt)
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
        expectJsonResponse: Boolean = false,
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
        val model = normalizeModelId(
            modelOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: cfg.modelName.trim().ifBlank { DEFAULT_GEMINI_VISION_MODEL }
        )
        val safeSystem = if (systemInstruction.isNotBlank()) {
            remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
                rawText = systemInstruction,
                serviceId = serviceId,
                activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
            )
        } else ""
        val safeUser = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = userPrompt,
            serviceId = serviceId,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
        )
        val genConfig = if (expectJsonResponse) {
            ImmichJson.obj("temperature" to temperature, "responseMimeType" to "application/json")
        } else {
            ImmichJson.obj("temperature" to temperature)
        }
        val bodyObj = buildList {
            if (safeSystem.isNotBlank()) {
                add(
                    "systemInstruction" to ImmichJson.obj(
                        "parts" to ImmichJson.arr(listOf(ImmichJson.obj("text" to safeSystem)))
                    )
                )
            }
            add(
                "contents" to ImmichJson.arr(
                    listOf(
                        ImmichJson.obj(
                            "parts" to ImmichJson.arr(listOf(ImmichJson.obj("text" to safeUser)))
                        )
                    )
                )
            )
            add("generationConfig" to genConfig)
        }
        val body = ImmichJson.stringify(ImmichJson.obj(*bodyObj.toTypedArray()))
        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1beta/models/$model:generateContent",
            jsonBody = body,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = isBatchOrAutoUpload,
            cancellationToken = cancellationToken
        )
        val (text, usage) = extractGenerateContentTextAndUsage(response.bodyText)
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
            text = text,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model),
            tokenUsage = usage,
            resolvedTier = response.resolvedTier
        )
    }

    /**
     * Generates or edits an image using either Nano Banana (`gemini-2.5-flash-image` /
     * `:generateContent`) or Imagen (`imagen-3.0-*` / `:predict`), supporting optional source image
     * and binary white-on-black mask exported from [UnifiedMaskingCanvas].
     */
    suspend fun generateOrEditImage(
        prompt: String,
        sourceImage: SanitizedOutboundImage? = null,
        maskPngBytes: ByteArray? = null,
        modelOverride: String? = null,
        aspectRatio: String = "1:1",
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiImageGenerationResult {
        quotaManager.requireWithinHardCaps(
            serviceId = serviceId,
            plannedRequests = 1,
            plannedImageCalls = 1
        )
        val cfg = configRepository.getConfig(serviceId)
        val model = normalizeModelId(
            modelOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: cfg.imageModelName.trim().ifBlank { DEFAULT_GEMINI_IMAGE_MODEL }
        )
        val safePrompt = remoteAiClient.privacyGuard.sanitizePromptTextForCloud(
            rawText = prompt,
            serviceId = serviceId,
            activeConnectionState = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
        )

        val usesImagenPredict = model.contains("imagen", ignoreCase = true)
        return if (usesImagenPredict) {
            executeImagenPredict(
                model = model,
                prompt = safePrompt,
                sourceImage = sourceImage,
                maskPngBytes = maskPngBytes,
                aspectRatio = aspectRatio,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                cancellationToken = cancellationToken
            )
        } else {
            executeNanoBananaImage(
                model = model,
                prompt = safePrompt,
                sourceImage = sourceImage,
                maskPngBytes = maskPngBytes,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                cancellationToken = cancellationToken
            )
        }
    }

    private suspend fun executeNanoBananaImage(
        model: String,
        prompt: String,
        sourceImage: SanitizedOutboundImage?,
        maskPngBytes: ByteArray?,
        sourcePathOrUri: String?,
        bucketId: String?,
        protectedBucketIds: Set<String>,
        cancellationToken: RemoteAiCancellationToken?
    ): AiImageGenerationResult {
        val parts = mutableListOf<Any>()
        if (sourceImage != null) {
            parts += ImmichJson.obj(
                "inlineData" to ImmichJson.obj(
                    "mimeType" to sourceImage.mimeType,
                    "data" to Base64Codec.encode(sourceImage.bytes)
                )
            )
        }
        val effectivePrompt = if (sourceImage != null && maskPngBytes != null) {
            parts += ImmichJson.obj(
                "inlineData" to ImmichJson.obj(
                    "mimeType" to "image/png",
                    "data" to Base64Codec.encode(maskPngBytes)
                )
            )
            "Edit ONLY the white masked region indicated by the second image while preserving all unmasked pixels of the first image seamlessly: $prompt"
        } else {
            prompt
        }
        parts += ImmichJson.obj("text" to effectivePrompt)

        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "contents" to ImmichJson.arr(
                    listOf(ImmichJson.obj("parts" to ImmichJson.arr(parts)))
                ),
                "generationConfig" to ImmichJson.obj(
                    "responseModalities" to ImmichJson.arr(listOf("TEXT", "IMAGE"))
                )
            )
        )

        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1beta/models/$model:generateContent",
            jsonBody = body,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = false,
            cancellationToken = cancellationToken
        )

        val (imageBytes, mime, note, usage) = extractNanoBananaImageResponse(response.bodyText)
        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            promptTokens = usage.promptTokens,
            outputTokens = usage.outputTokens,
            totalTokensOverride = usage.totalTokens,
            requestCount = 1,
            imageCallCount = 1,
            modelName = model,
            operationType = if (sourceImage == null) AiVisionTaskKind.IMAGE_GENERATE.name else AiVisionTaskKind.IMAGE_EDIT.name
        )

        return AiImageGenerationResult(
            imageBytes = imageBytes,
            mimeType = mime,
            textNote = note,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model),
            tokenUsage = usage.copy(imageCalls = 1),
            resolvedTier = response.resolvedTier
        )
    }

    private suspend fun executeImagenPredict(
        model: String,
        prompt: String,
        sourceImage: SanitizedOutboundImage?,
        maskPngBytes: ByteArray?,
        aspectRatio: String,
        sourcePathOrUri: String?,
        bucketId: String?,
        protectedBucketIds: Set<String>,
        cancellationToken: RemoteAiCancellationToken?
    ): AiImageGenerationResult {
        val instanceObj = if (sourceImage != null) {
            val refs = mutableListOf<Any>(
                ImmichJson.obj(
                    "referenceType" to "REFERENCE_TYPE_RAW",
                    "referenceId" to 1,
                    "referenceImage" to ImmichJson.obj(
                        "bytesBase64Encoded" to Base64Codec.encode(sourceImage.bytes),
                        "mimeType" to sourceImage.mimeType
                    )
                )
            )
            if (maskPngBytes != null) {
                refs += ImmichJson.obj(
                    "referenceType" to "REFERENCE_TYPE_MASK",
                    "referenceId" to 2,
                    "referenceImage" to ImmichJson.obj(
                        "bytesBase64Encoded" to Base64Codec.encode(maskPngBytes),
                        "mimeType" to "image/png"
                    ),
                    "maskImageConfig" to ImmichJson.obj("maskMode" to "MASK_MODE_USER_PROVIDED")
                )
            }
            ImmichJson.obj(
                "prompt" to prompt,
                "referenceImages" to ImmichJson.arr(refs)
            )
        } else {
            ImmichJson.obj("prompt" to prompt)
        }

        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "instances" to ImmichJson.arr(listOf(instanceObj)),
                "parameters" to ImmichJson.obj(
                    "sampleCount" to 1,
                    "aspectRatio" to aspectRatio
                )
            )
        )

        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1beta/models/$model:predict",
            jsonBody = body,
            sourcePathOrUri = sourcePathOrUri,
            bucketId = bucketId,
            protectedBucketIds = protectedBucketIds,
            isBatchOrAutoUpload = false,
            cancellationToken = cancellationToken
        )

        val root = ImmichJson.parseObjectOrNull(response.bodyText)
            ?: throw IOException("Invalid Imagen JSON response.")
        val firstPred = root.array("predictions")?.objects()?.firstOrNull()
            ?: throw IOException("Imagen response did not contain any generated image predictions.")
        val b64 = firstPred.nonBlankString("bytesBase64Encoded")
            ?: throw IOException("Imagen response missing bytesBase64Encoded payload.")
        val mime = firstPred.nonBlankString("mimeType") ?: "image/png"
        val bytes = Base64Codec.decode(b64)

        val usage = AiTokenUsage(imageCalls = 1)
        quotaManager.recordAiCallUsage(
            serviceId = serviceId,
            requestCount = 1,
            imageCallCount = 1,
            modelName = model,
            operationType = if (sourceImage == null) AiVisionTaskKind.IMAGE_GENERATE.name else AiVisionTaskKind.IMAGE_EDIT.name
        )

        return AiImageGenerationResult(
            imageBytes = bytes,
            mimeType = mime,
            textNote = null,
            modelUsed = model,
            badge = CloudAiPrivacyGuard.badgeFor(serviceId, response.resolvedTier, model),
            tokenUsage = usage,
            resolvedTier = response.resolvedTier
        )
    }

    private suspend fun executeJsonTextGenerateContent(
        model: String,
        prompt: String,
        operationType: String,
        cancellationToken: RemoteAiCancellationToken?
    ): Triple<String, AiTokenUsage, TwoTierConnectionState> {
        val body = ImmichJson.stringify(
            ImmichJson.obj(
                "contents" to ImmichJson.arr(
                    listOf(
                        ImmichJson.obj(
                            "parts" to ImmichJson.arr(listOf(ImmichJson.obj("text" to prompt)))
                        )
                    )
                ),
                "generationConfig" to ImmichJson.obj(
                    "temperature" to 0.2,
                    "responseMimeType" to "application/json"
                )
            )
        )
        val response = remoteAiClient.postJson(
            serviceId = serviceId,
            path = "/v1beta/models/$model:generateContent",
            jsonBody = body,
            cancellationToken = cancellationToken
        )
        val (text, usage) = extractGenerateContentTextAndUsage(response.bodyText)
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
        return Triple(text, usage, response.resolvedTier)
    }

    companion object {
        const val DEFAULT_GEMINI_VISION_MODEL = "gemini-2.5-flash"
        const val DEFAULT_GEMINI_IMAGE_MODEL = "gemini-2.5-flash-image"

        fun normalizeModelId(raw: String): String =
            raw.trim().removePrefix("models/").ifBlank { DEFAULT_GEMINI_VISION_MODEL }

        fun extractUsageMetadata(root: ImmichJsonObject?): AiTokenUsage {
            val meta = root?.obj("usageMetadata") ?: return AiTokenUsage()
            val promptTok = meta.long("promptTokenCount") ?: 0L
            val outputTok = meta.long("candidatesTokenCount") ?: 0L
            val totalTok = meta.long("totalTokenCount") ?: (promptTok + outputTok)
            return AiTokenUsage(
                promptTokens = promptTok.coerceAtLeast(0L),
                outputTokens = outputTok.coerceAtLeast(0L),
                totalTokens = totalTok.coerceAtLeast(promptTok + outputTok)
            )
        }

        fun extractGenerateContentTextAndUsage(rawJson: String): Pair<String, AiTokenUsage> {
            val root = ImmichJson.parseObjectOrNull(rawJson) ?: return rawJson.trim() to AiTokenUsage()
            val usage = extractUsageMetadata(root)
            val firstCandidate = root.array("candidates")?.objects()?.firstOrNull()
            val parts = firstCandidate?.obj("content")?.array("parts")?.objects().orEmpty()
            val text = parts.mapNotNull { it.nonBlankString("text") }.joinToString("\n").trim()
            return text to usage
        }

        fun extractNanoBananaImageResponse(rawJson: String): NanoBananaDecoded {
            val root = ImmichJson.parseObjectOrNull(rawJson)
                ?: throw IOException("Invalid Gemini image response JSON.")
            val usage = extractUsageMetadata(root)
            val firstCandidate = root.array("candidates")?.objects()?.firstOrNull()
            val parts = firstCandidate?.obj("content")?.array("parts")?.objects().orEmpty()
            var foundBytes: ByteArray? = null
            var foundMime = "image/png"
            val notes = mutableListOf<String>()

            for (part in parts) {
                part.nonBlankString("text")?.let { notes += it }
                val inline = part.obj("inlineData") ?: part.obj("inline_data")
                val data = inline?.nonBlankString("data")
                if (!data.isNullOrBlank() && foundBytes == null) {
                    foundMime = inline.nonBlankString("mimeType")
                        ?: inline.nonBlankString("mime_type")
                        ?: "image/png"
                    foundBytes = Base64Codec.decode(data)
                }
            }
            val bytes = foundBytes
                ?: throw IOException(
                    notes.firstOrNull()?.let { "Gemini returned text without image: $it" }
                        ?: "Gemini response did not include inlineData image bytes."
                )
            return NanoBananaDecoded(
                bytes = bytes,
                mimeType = foundMime,
                note = notes.joinToString("\n").takeIf { it.isNotBlank() },
                usage = usage.copy(imageCalls = 1)
            )
        }
    }

    data class NanoBananaDecoded(
        val bytes: ByteArray,
        val mimeType: String,
        val note: String?,
        val usage: AiTokenUsage
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is NanoBananaDecoded) return false
            return bytes.contentEquals(other.bytes) &&
                mimeType == other.mimeType &&
                note == other.note &&
                usage == other.usage
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + mimeType.hashCode()
            result = 31 * result + (note?.hashCode() ?: 0)
            result = 31 * result + usage.hashCode()
            return result
        }
    }
}
