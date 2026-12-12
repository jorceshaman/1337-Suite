package com.danielsapps.suite1337.core.ai.providers

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.privacy.AiProviderBadgeInfo
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudByokPolicySnapshot
import com.danielsapps.suite1337.core.ai.privacy.SanitizedOutboundImage
import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.ai.quota.CloudQuotaPreflightResult
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.local.MediaTagEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Unified orchestrator coordinating On-Device vs. 2-Tier Self-Hosted Ollama/vLLM/LM Studio vs.
 * Strictly Opt-In Cloud BYOK (Gemini / OpenAI-Compatible), along with privacy badges, pre-flight
 * budget checks, in-memory EXIF-stripped image sanitization, and Room tag/caption/OCR persistence.
 */
class AiVisionAndCloudCoordinator(
    private val localAiImageEngine: LocalAiImageEngine,
    private val settingsPreferences: AppSettingsPreferences,
    private val configRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    val privacyGuard: CloudAiPrivacyGuard,
    val quotaManager: CloudAiQuotaManager,
    val selfHostedAdapter: SelfHostedVisionLlmAdapter,
    val geminiAdapter: GeminiCloudByokAdapter,
    val openAiByokAdapter: OpenAiCompatibleByokAdapter,
    private val mediaTagDao: MediaTagDao,
    private val metadataCacheDao: MediaMetadataCacheDao
) {

    fun observeAvailableTargets(): Flow<List<AiExecutionTarget>> = combine(
        settingsPreferences.settingsFlow,
        configRepository.configsFlow
    ) { settings, configs ->
        buildAvailableTargets(
            policy = CloudByokPolicySnapshot(
                allowByokCloudAi = settings.allowByokCloudAi,
                hardBlockCloudAi = settings.hardBlockCloudAi
            ),
            configs = configs,
            isVisionStudioVisible = settings.isFeatureVisible(com.danielsapps.suite1337.core.settings.AppFeature.AI_VISION_LLM_STUDIO)
        )
    }

    suspend fun getAvailableTargets(): List<AiExecutionTarget> {
        val settings = settingsPreferences.settingsFlow.first()
        val configs = configRepository.awaitLoadedConfigs()
        return buildAvailableTargets(
            policy = CloudByokPolicySnapshot(
                allowByokCloudAi = settings.allowByokCloudAi,
                hardBlockCloudAi = settings.hardBlockCloudAi
            ),
            configs = configs,
            isVisionStudioVisible = settings.isFeatureVisible(com.danielsapps.suite1337.core.settings.AppFeature.AI_VISION_LLM_STUDIO)
        )
    }

    suspend fun protectedBucketIds(): Set<String> =
        runCatching { settingsPreferences.awaitLoadedSettings().protectedBucketIds }.getOrDefault(emptySet())

    fun badgeForTarget(target: AiExecutionTarget, modelOverride: String? = null): AiProviderBadgeInfo {
        val serviceId = target.serviceId ?: return CloudAiPrivacyGuard.badgeFor(null, null, "On-Device ONNX")
        val snap = endpointResolver.getSnapshot(serviceId)
        val cfgModel = configRepository.configsFlow.value[serviceId]?.modelName.orEmpty()
        return CloudAiPrivacyGuard.badgeFor(
            serviceId = serviceId,
            tierState = snap.state,
            modelName = modelOverride?.takeIf { it.isNotBlank() } ?: cfgModel
        )
    }

    suspend fun preflightTarget(
        target: AiExecutionTarget,
        plannedRequests: Int = 1,
        plannedImageCalls: Int = 0,
        strictBatchCheck: Boolean = false
    ): CloudQuotaPreflightResult? {
        val serviceId = target.serviceId ?: return null
        return quotaManager.checkHardCaps(
            serviceId = serviceId,
            plannedRequests = plannedRequests,
            plannedImageCalls = plannedImageCalls,
            strictBatchCheck = strictBatchCheck
        )
    }

    suspend fun prepareSanitizedImageFromUri(
        uri: Uri,
        preferPng: Boolean = false,
        maxEdgePx: Int = CloudAiPrivacyGuard.DEFAULT_CLOUD_MAX_EDGE_PX
    ): SanitizedOutboundImage? = withContext(Dispatchers.IO) {
        val bmp = localAiImageEngine.loadBitmapFromUri(uri, maxEdgePx = maxEdgePx)
            ?: return@withContext null
        try {
            privacyGuard.sanitizeBitmapInMemory(
                bitmap = bmp,
                preferPng = preferPng,
                maxEdgePx = maxEdgePx,
                maxPayloadBytes = CloudAiPrivacyGuard.DEFAULT_CLOUD_MAX_IMAGE_BYTES
            )
        } finally {
            bmp.recycle()
        }
    }

    fun prepareSanitizedBitmap(
        bitmap: Bitmap,
        preferPng: Boolean = false,
        maxEdgePx: Int = CloudAiPrivacyGuard.DEFAULT_CLOUD_MAX_EDGE_PX
    ): SanitizedOutboundImage =
        privacyGuard.sanitizeBitmapInMemory(
            bitmap = bitmap,
            preferPng = preferPng,
            maxEdgePx = maxEdgePx,
            maxPayloadBytes = CloudAiPrivacyGuard.DEFAULT_CLOUD_MAX_IMAGE_BYTES
        )

    suspend fun listModels(
        target: AiExecutionTarget,
        cancellationToken: RemoteAiCancellationToken? = null
    ): List<AiRemoteModelOption> = when (target) {
        AiExecutionTarget.ON_DEVICE -> emptyList()
        AiExecutionTarget.SELF_HOSTED_LLM -> selfHostedAdapter.listModels(cancellationToken)
        AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD -> openAiByokAdapter.listModels(cancellationToken)
        AiExecutionTarget.GEMINI_CLOUD -> geminiAdapter.listModels(cancellationToken)
    }

    suspend fun analyzeImage(
        target: AiExecutionTarget,
        image: SanitizedOutboundImage,
        taskKind: AiVisionTaskKind = AiVisionTaskKind.FULL_ENRICHMENT,
        modelOverride: String? = null,
        customUserPrompt: String = "",
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        isBatchOrAutoUpload: Boolean = false,
        persistToGalleryDb: Boolean = true,
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiVisionAnalysisResult {
        val result = when (target) {
            AiExecutionTarget.ON_DEVICE ->
                throw IllegalArgumentException("Use LocalAiAutoTagger / On-Device ONNX for ON_DEVICE execution.")
            AiExecutionTarget.SELF_HOSTED_LLM -> selfHostedAdapter.analyzeImage(
                image = image,
                taskKind = taskKind,
                modelOverride = modelOverride,
                customUserPrompt = customUserPrompt,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                isBatchOrAutoUpload = isBatchOrAutoUpload,
                cancellationToken = cancellationToken
            )
            AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD -> openAiByokAdapter.analyzeImage(
                image = image,
                taskKind = taskKind,
                modelOverride = modelOverride,
                customUserPrompt = customUserPrompt,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                isBatchOrAutoUpload = isBatchOrAutoUpload,
                cancellationToken = cancellationToken
            )
            AiExecutionTarget.GEMINI_CLOUD -> geminiAdapter.analyzeImage(
                image = image,
                taskKind = taskKind,
                modelOverride = modelOverride,
                customUserPrompt = customUserPrompt,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                isBatchOrAutoUpload = isBatchOrAutoUpload,
                cancellationToken = cancellationToken
            )
        }

        if (persistToGalleryDb && !sourcePathOrUri.isNullOrBlank()) {
            persistAnalysisResult(sourcePathOrUri, result)
        }
        return result
    }

    suspend fun persistAnalysisResult(uriString: String, result: AiVisionAnalysisResult) {
        if (result.tags.isNotEmpty()) {
            val tagEntities = result.tags.map { tag ->
                MediaTagEntity(
                    uri = uriString,
                    tag = tag,
                    source = MediaTagEntity.SOURCE_AI,
                    confidence = 0.92f
                )
            }
            mediaTagDao.replaceAiTagsForUri(uriString, tagEntities)
        }
        if (result.description.isNotBlank() || result.ocrText.isNotBlank()) {
            metadataCacheDao.mergeAiEnrichment(
                uri = uriString,
                aiCaption = result.description.takeIf { it.isNotBlank() },
                aiOcrText = result.ocrText.takeIf { it.isNotBlank() }
            )
        }
    }

    suspend fun suggestBatchRename(
        target: AiExecutionTarget,
        items: List<AiBatchRenameInput>,
        namingStyleHint: String,
        modelOverride: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null
    ): Pair<List<AiBatchRenameSuggestion>, AiTokenUsage> = when (target) {
        AiExecutionTarget.ON_DEVICE ->
            throw IllegalArgumentException("Batch rename LLM requires Self-Hosted LLM or Opt-In BYOK Cloud.")
        AiExecutionTarget.SELF_HOSTED_LLM ->
            selfHostedAdapter.suggestBatchRename(items, namingStyleHint, modelOverride, cancellationToken)
        AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD ->
            openAiByokAdapter.suggestBatchRename(items, namingStyleHint, modelOverride, cancellationToken)
        AiExecutionTarget.GEMINI_CLOUD ->
            geminiAdapter.suggestBatchRename(items, namingStyleHint, modelOverride, cancellationToken)
    }

    suspend fun refineDiffusionPrompt(
        target: AiExecutionTarget,
        draftPrompt: String,
        toolContext: String,
        negativeHint: String = "",
        modelOverride: String? = null,
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiPromptRefinementResult = when (target) {
        AiExecutionTarget.ON_DEVICE ->
            throw IllegalArgumentException("Prompt refinement requires Self-Hosted LLM or Opt-In BYOK Cloud.")
        AiExecutionTarget.SELF_HOSTED_LLM ->
            selfHostedAdapter.refineDiffusionPrompt(draftPrompt, toolContext, negativeHint, modelOverride, cancellationToken)
        AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD ->
            openAiByokAdapter.refineDiffusionPrompt(draftPrompt, toolContext, negativeHint, modelOverride, cancellationToken)
        AiExecutionTarget.GEMINI_CLOUD ->
            geminiAdapter.refineDiffusionPrompt(draftPrompt, toolContext, negativeHint, modelOverride, cancellationToken)
    }

    suspend fun generateOrEditCloudImage(
        target: AiExecutionTarget,
        prompt: String,
        sourceImage: SanitizedOutboundImage? = null,
        maskAlpha: FloatArray? = null,
        maskWidth: Int = 0,
        maskHeight: Int = 0,
        modelOverride: String? = null,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        cancellationToken: RemoteAiCancellationToken? = null
    ): AiImageGenerationResult {
        val hasMask = maskAlpha != null && maskWidth > 0 && maskHeight > 0 && maskAlpha.any { it > 0.05f }
        return when (target) {
            AiExecutionTarget.GEMINI_CLOUD -> {
                val maskPng = if (hasMask) {
                    OpenAiMaskPngEncoder.encodeOpaqueMaskPng(maskAlpha, maskWidth, maskHeight)
                } else null
                geminiAdapter.generateOrEditImage(
                    prompt = prompt,
                    sourceImage = sourceImage,
                    maskPngBytes = maskPng,
                    modelOverride = modelOverride,
                    sourcePathOrUri = sourcePathOrUri,
                    bucketId = bucketId,
                    protectedBucketIds = protectedBucketIds,
                    cancellationToken = cancellationToken
                )
            }
            AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD -> {
                if (sourceImage == null) {
                    openAiByokAdapter.generateImage(
                        prompt = prompt,
                        modelOverride = modelOverride,
                        cancellationToken = cancellationToken
                    )
                } else {
                    val maskPng = if (hasMask) {
                        OpenAiMaskPngEncoder.encodeOpenAiInpaintMaskPng(maskAlpha, maskWidth, maskHeight)
                    } else null
                    openAiByokAdapter.editImage(
                        prompt = prompt,
                        sourcePngOrImage = sourceImage,
                        openAiMaskPngBytes = maskPng,
                        modelOverride = modelOverride,
                        sourcePathOrUri = sourcePathOrUri,
                        bucketId = bucketId,
                        protectedBucketIds = protectedBucketIds,
                        cancellationToken = cancellationToken
                    )
                }
            }
            else -> throw IllegalArgumentException("Cloud image generation/editing is only supported for Opt-In BYOK Cloud targets.")
        }
    }

    companion object {
        fun buildAvailableTargets(
            policy: CloudByokPolicySnapshot,
            configs: Map<RemoteServiceId, RemoteServiceConfig>,
            isVisionStudioVisible: Boolean = true
        ): List<AiExecutionTarget> {
            val targets = mutableListOf(AiExecutionTarget.ON_DEVICE)
            if (!isVisionStudioVisible) return targets
            val selfHosted = configs[RemoteServiceId.SELF_HOSTED_LLM]
            if (selfHosted != null && selfHosted.isEnabled && selfHosted.hasSavedCredentials && selfHosted.hasAnyEndpoint) {
                targets += AiExecutionTarget.SELF_HOSTED_LLM
            }
            if (policy.isExternalCloudPermitted) {
                val openAi = configs[RemoteServiceId.OPENAI_COMPATIBLE]
                if (openAi != null && openAi.isEnabled && openAi.hasSavedCredentials && openAi.hasAnyEndpoint) {
                    targets += AiExecutionTarget.OPENAI_COMPATIBLE_CLOUD
                }
                val gemini = configs[RemoteServiceId.GEMINI_CLOUD]
                if (gemini != null && gemini.isEnabled && gemini.hasSavedCredentials && gemini.hasAnyEndpoint) {
                    targets += AiExecutionTarget.GEMINI_CLOUD
                }
            }
            return targets
        }
    }
}
