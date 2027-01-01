package com.danielsapps.suite1337.core.ai.speech

import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.ai.remote.MultipartPart
import com.danielsapps.suite1337.core.ai.remote.PreparedMultipartPayload
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/**
 * Pure-HTTP OpenAI-compatible audio transcription adapter supporting both:
 * - **2-Tier Self-Hosted faster-whisper** ([RemoteServiceId.FASTER_WHISPER], `1/1` GPU mutex)
 * - **Opt-In Cloud BYOK OpenAI-Compatible** ([RemoteServiceId.OPENAI_COMPATIBLE], enforcing
 *   `CloudAiPrivacyGuard` + `CloudAiQuotaManager` hard caps)
 */
class OpenAiCompatibleAiAdapter(
    private val remoteAiClient: RemoteAiClient,
    private val configRepository: ServerConfigRepository,
    private val quotaManager: CloudAiQuotaManager
) {
    suspend fun transcribePcmFile(
        pcmFile: File,
        windows: List<SpeechSegmentWindow>,
        serviceId: RemoteServiceId,
        languageCode: String? = null,
        initialPrompt: String? = null,
        includeWordTimestamps: Boolean = false,
        translateToEnglish: Boolean = false,
        sourcePathOrUri: String? = null,
        bucketId: String? = null,
        protectedBucketIds: Set<String> = emptySet(),
        cancellationToken: RemoteAiCancellationToken? = null,
        onProgress: suspend (percent: Int, partialCues: List<TranscriptCue>) -> Unit = { _, _ -> }
    ): SpeechTranscriptionResult {
        require(serviceId == RemoteServiceId.FASTER_WHISPER || serviceId == RemoteServiceId.OPENAI_COMPATIBLE) {
            "Unsupported transcription service: ${serviceId.id}"
        }
        val cfg = configRepository.getConfig(serviceId)
        val model = cfg.modelName.trim().ifBlank {
            if (serviceId == RemoteServiceId.FASTER_WHISPER) DEFAULT_FASTER_WHISPER_MODEL else DEFAULT_CLOUD_WHISPER_MODEL
        }
        val totalSamples = (pcmFile.length() / 2L).toInt().coerceAtLeast(0)
        val durationMs = (totalSamples.toLong() * 1000L) / SpeechAudioPreprocessor.SAMPLE_RATE_HZ.toLong()
        val activeMs = windows.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
        val skippedMs = (durationMs - activeMs).coerceAtLeast(0L)
        val allCues = ArrayList<TranscriptCue>()
        var detectedLang: String? = languageCode?.takeIf { it.isNotBlank() }

        val backend = if (serviceId == RemoteServiceId.FASTER_WHISPER) {
            SpeechExecutionBackend.SELF_HOSTED_FASTER_WHISPER
        } else {
            SpeechExecutionBackend.CLOUD_OPENAI_BYOK
        }

        if (windows.isEmpty()) {
            return SpeechTranscriptionResult(
                cues = emptyList(),
                engineLabel = "${serviceId.displayName} ($model)",
                backend = backend,
                detectedLanguage = detectedLang,
                skippedSilenceMs = skippedMs,
                durationMs = durationMs
            )
        }

        windows.forEachIndexed { idx, window ->
            currentCoroutineContext().ensureActive()
            if (serviceId.isCloudByok) {
                quotaManager.requireWithinHardCaps(serviceId = serviceId, plannedRequests = 1)
            }
            val chunkSamples = SpeechAudioPreprocessor.readPcm16MonoAsFloats(
                file = pcmFile,
                startSample = window.startSample,
                sampleCount = window.sampleCount
            )
            val wavBytes = SpeechAudioPreprocessor.encodeWav16kMonoBytes(chunkSamples)

            val response = remoteAiClient.executeMultipart(
                serviceId = serviceId,
                sourcePathOrUri = sourcePathOrUri,
                bucketId = bucketId,
                protectedBucketIds = protectedBucketIds,
                cancellationToken = cancellationToken,
                payloadBuilder = { endpoint ->
                    val leaf = if (translateToEnglish) "/audio/translations" else "/audio/transcriptions"
                    val path = if (endpoint.baseUrl.trimEnd('/').endsWith("/v1")) {
                        leaf
                    } else {
                        "/v1$leaf"
                    }
                    val parts = buildList<MultipartPart> {
                        add(
                            MultipartPart.BinaryFile(
                                fieldName = "file",
                                fileName = "chunk_${idx + 1}.wav",
                                mimeType = "audio/wav",
                                bytes = wavBytes
                            )
                        )
                        add(MultipartPart.TextField("model", model))
                        add(MultipartPart.TextField("response_format", "verbose_json"))
                        add(MultipartPart.TextField("timestamp_granularities[]", "segment"))
                        if (includeWordTimestamps) {
                            add(MultipartPart.TextField("timestamp_granularities[]", "word"))
                        }
                        if (!initialPrompt.isNullOrBlank()) {
                            add(MultipartPart.TextField("prompt", initialPrompt.trim()))
                        }
                        if (!translateToEnglish && !languageCode.isNullOrBlank()) {
                            add(MultipartPart.TextField("language", languageCode.trim().lowercase()))
                        }
                    }
                    PreparedMultipartPayload(path = path, parts = parts)
                }
            )

            if (serviceId.isCloudByok) {
                quotaManager.recordAiCallUsage(
                    serviceId = serviceId,
                    promptTokens = 0L,
                    outputTokens = 0L,
                    requestCount = 1,
                    imageCallCount = 0,
                    modelName = model,
                    operationType = "AUDIO_TRANSCRIPTION"
                )
            }

            val parsed = parseVerboseJsonResponse(
                rawJson = response.bodyText,
                windowStartMs = window.startMs,
                windowEndMs = window.endMs,
                idPrefix = "fw_${idx + 1}"
            )
            if (detectedLang == null && !parsed.detectedLanguage.isNullOrBlank()) {
                detectedLang = parsed.detectedLanguage
            }
            allCues += parsed.cues
            val pct = (((idx + 1) * 100) / windows.size).coerceIn(1, 99)
            onProgress(pct, allCues.toList())
        }

        return SpeechTranscriptionResult(
            cues = allCues.sortedBy { it.startMs },
            engineLabel = "${serviceId.displayName} ($model)",
            backend = backend,
            detectedLanguage = detectedLang,
            skippedSilenceMs = skippedMs,
            durationMs = durationMs
        )
    }

    data class ParsedVerboseTranscript(
        val cues: List<TranscriptCue>,
        val detectedLanguage: String? = null
    )

    companion object {
        const val DEFAULT_FASTER_WHISPER_MODEL = "Systran/faster-whisper-small"
        const val DEFAULT_CLOUD_WHISPER_MODEL = "whisper-1"

        fun parseVerboseJsonResponse(
            rawJson: String,
            windowStartMs: Long,
            windowEndMs: Long,
            idPrefix: String = "seg"
        ): ParsedVerboseTranscript {
            val root = ImmichJson.parseObjectOrNull(rawJson)
                ?: return ParsedVerboseTranscript(emptyList())
            val language = root.nonBlankString("language")
            val words = root.array("words")?.objects().orEmpty()
            val segments = root.array("segments")?.objects().orEmpty()
            val cues = ArrayList<TranscriptCue>(maxOf(words.size, segments.size))

            if (words.isNotEmpty()) {
                words.forEachIndexed { idx, word ->
                    val text = word.nonBlankString("word")?.trim()
                        ?: word.nonBlankString("text")?.trim()
                        ?: return@forEachIndexed
                    if (text.isEmpty()) return@forEachIndexed
                    val startSec = word.double("start") ?: 0.0
                    val endSec = word.double("end") ?: (startSec + 0.15)
                    val absStart = windowStartMs + (startSec * 1000.0).toLong().coerceAtLeast(0L)
                    val absEnd = (windowStartMs + (endSec * 1000.0).toLong())
                        .coerceAtLeast(absStart + 40L)
                    cues += TranscriptCue(
                        id = "${idPrefix}_w_${idx + 1}",
                        startMs = absStart,
                        endMs = absEnd,
                        text = text
                    )
                }
            } else if (segments.isNotEmpty()) {
                segments.forEachIndexed { idx, seg ->
                    val text = seg.nonBlankString("text")?.trim().orEmpty()
                    if (text.isEmpty()) return@forEachIndexed
                    val startSec = seg.double("start") ?: 0.0
                    val endSec = seg.double("end") ?: ((windowEndMs - windowStartMs) / 1000.0)
                    val absStart = windowStartMs + (startSec * 1000.0).toLong().coerceAtLeast(0L)
                    val absEnd = (windowStartMs + (endSec * 1000.0).toLong())
                        .coerceAtLeast(absStart + 150L)
                    cues += TranscriptCue(
                        id = "${idPrefix}_${idx + 1}",
                        startMs = absStart,
                        endMs = absEnd,
                        text = text
                    )
                }
            } else {
                val fallbackText = root.nonBlankString("text")?.trim().orEmpty()
                if (fallbackText.isNotEmpty()) {
                    cues += TranscriptCue(
                        id = "${idPrefix}_1",
                        startMs = windowStartMs,
                        endMs = windowEndMs.coerceAtLeast(windowStartMs + 200L),
                        text = fallbackText
                    )
                }
            }
            return ParsedVerboseTranscript(cues = cues, detectedLanguage = language)
        }
    }
}
