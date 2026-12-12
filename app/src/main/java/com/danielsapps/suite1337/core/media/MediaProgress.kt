package com.danielsapps.suite1337.core.media

import android.net.Uri

enum class EngineType(val displayName: String) {
    MEDIA3("Media3 Hardware"),
    NATIVE_IMAGE("Android Native Image"),
    FFMPEG("FFmpeg (GPLv3)"),
    ONNX_LOCAL_AI("ONNX Runtime (On-Device AI)")
}

sealed interface MediaProgress {
    data object Queued : MediaProgress

    data class Running(
        val percent: Int,
        val isRemuxing: Boolean = false,
        val engine: EngineType = EngineType.MEDIA3,
        val statusMessage: String? = null
    ) : MediaProgress

    data class Success(
        val outputUri: Uri,
        val additionalOutputUris: List<Uri> = emptyList(),
        val engineUsed: EngineType = EngineType.MEDIA3,
        val wasRemuxed: Boolean = false,
        val warningMessage: String? = null
    ) : MediaProgress {
        val allOutputs: List<Uri>
            get() = buildList {
                add(outputUri)
                addAll(additionalOutputUris)
            }
    }

    data class Error(
        val throwable: Throwable,
        val engineAttempted: EngineType = EngineType.MEDIA3
    ) : MediaProgress
}
