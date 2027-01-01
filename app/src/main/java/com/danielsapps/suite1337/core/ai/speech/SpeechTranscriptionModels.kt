package com.danielsapps.suite1337.core.ai.speech

import java.util.UUID

enum class SpeechExecutionBackend(val id: String) {
    ON_DEVICE_ONNX("onnx"),
    SELF_HOSTED_FASTER_WHISPER("faster_whisper"),
    CLOUD_OPENAI_BYOK("cloud_byok");

    companion object {
        fun fromId(raw: String?): SpeechExecutionBackend =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) }
                ?: ON_DEVICE_ONNX
    }
}

enum class SubtitleExportFormat(
    val extension: String,
    val mimeType: String
) {
    SRT("srt", "application/x-subrip"),
    VTT("vtt", "text/vtt"),
    LRC("lrc", "text/plain");

    companion object {
        fun fromExtension(ext: String?): SubtitleExportFormat =
            entries.firstOrNull { it.extension.equals(ext?.trimStart('.'), ignoreCase = true) } ?: SRT
    }
}

data class TranscriptCue(
    val id: String = UUID.randomUUID().toString(),
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class SpeechSegmentWindow(
    val startSample: Int,
    val endSample: Int,
    val startMs: Long,
    val endMs: Long
) {
    val sampleCount: Int get() = (endSample - startSample).coerceAtLeast(0)
}

data class SpeechTranscriptionRequest(
    val sourceUriString: String,
    val displayName: String,
    val backend: SpeechExecutionBackend = SpeechExecutionBackend.ON_DEVICE_ONNX,
    val skipSilentPauses: Boolean = true,
    val languageCode: String? = null,
    val translateToEnglish: Boolean = false,
    val preferredModelId: String? = null,
    val initialPrompt: String? = null,
    val bucketId: String? = null,
    val protectedBucketIds: Set<String> = emptySet(),
    val isHiddenNomedia: Boolean = false
)

data class SpeechTranscriptionResult(
    val cues: List<TranscriptCue>,
    val engineLabel: String,
    val backend: SpeechExecutionBackend,
    val detectedLanguage: String? = null,
    val skippedSilenceMs: Long = 0L,
    val durationMs: Long = 0L
)

sealed interface SpeechTranscriptionProgress {
    data object ExtractingAudio : SpeechTranscriptionProgress
    data class Transcribing(
        val percent: Int,
        val partialCues: List<TranscriptCue> = emptyList()
    ) : SpeechTranscriptionProgress

    data class Completed(val result: SpeechTranscriptionResult) : SpeechTranscriptionProgress
}
