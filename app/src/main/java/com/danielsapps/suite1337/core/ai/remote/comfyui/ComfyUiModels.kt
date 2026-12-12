package com.danielsapps.suite1337.core.ai.remote.comfyui

import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState

data class ComfyUiSystemStats(
    val comfyVersion: String? = null,
    val deviceName: String? = null,
    val vramTotalBytes: Long? = null,
    val vramFreeBytes: Long? = null
) {
    val vramUsedBytes: Long?
        get() = if (vramTotalBytes != null && vramFreeBytes != null) {
            (vramTotalBytes - vramFreeBytes).coerceAtLeast(0L)
        } else null
}

data class ComfyUiBindRequest(
    val sourceImageName: String? = null,
    val maskImageName: String? = null,
    val positivePrompt: String = "",
    val negativePrompt: String = "",
    val steps: Int? = null,
    val cfgScale: Float? = null,
    val denoiseStrength: Float? = null,
    val seed: Long? = null,
    val samplerName: String? = null,
    val schedulerName: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val checkpointName: String? = null
)

data class ComfyUiBoundWorkflow(
    val promptObjectJson: String,
    val boundSummary: List<String>,
    val nodeTitles: Map<String, String>
)

sealed interface ComfyUiLiveProgress {
    data object Uploading : ComfyUiLiveProgress
    data class Queued(val promptId: String) : ComfyUiLiveProgress
    data class ExecutingNode(
        val nodeId: String,
        val nodeTitle: String,
        val step: Int? = null,
        val maxSteps: Int? = null
    ) : ComfyUiLiveProgress
    data object FetchingOutput : ComfyUiLiveProgress
}

data class ComfyUiGenerationResult(
    val imageBytes: ByteArray,
    val mimeType: String,
    val promptId: String,
    val resolvedTier: TwoTierConnectionState,
    val boundNodes: List<String>
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ComfyUiGenerationResult) return false
        return imageBytes.contentEquals(other.imageBytes) &&
            mimeType == other.mimeType &&
            promptId == other.promptId &&
            resolvedTier == other.resolvedTier &&
            boundNodes == other.boundNodes
    }

    override fun hashCode(): Int {
        var r = imageBytes.contentHashCode()
        r = 31 * r + mimeType.hashCode()
        r = 31 * r + promptId.hashCode()
        r = 31 * r + resolvedTier.hashCode()
        r = 31 * r + boundNodes.hashCode()
        return r
    }
}

data class SdWebUiModelInfo(
    val title: String,
    val modelName: String
)

data class SdWebUiMemoryStats(
    val vramTotalBytes: Long? = null,
    val vramUsedBytes: Long? = null,
    val vramFreeBytes: Long? = null
)

data class SdWebUiGenerationParams(
    val positivePrompt: String,
    val negativePrompt: String = "",
    val steps: Int = 24,
    val cfgScale: Float = 7.0f,
    val denoisingStrength: Float = 0.75f,
    val width: Int = 1024,
    val height: Int = 1024,
    val seed: Long = -1L,
    val samplerName: String = "Euler a",
    val checkpointOverride: String? = null,
    val maskBlur: Int = 4,
    val inpaintingFill: Int = 1
)

data class SdWebUiGenerationResult(
    val imageBytes: ByteArray,
    val infoJson: String,
    val resolvedTier: TwoTierConnectionState
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SdWebUiGenerationResult) return false
        return imageBytes.contentEquals(other.imageBytes) &&
            infoJson == other.infoJson &&
            resolvedTier == other.resolvedTier
    }

    override fun hashCode(): Int {
        var r = imageBytes.contentHashCode()
        r = 31 * r + infoJson.hashCode()
        r = 31 * r + resolvedTier.hashCode()
        return r
    }
}
