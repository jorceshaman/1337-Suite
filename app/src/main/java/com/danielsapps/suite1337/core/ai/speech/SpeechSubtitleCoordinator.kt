package com.danielsapps.suite1337.core.ai.speech

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.util.UUID

/**
 * Coordinates `16 kHz` mono PCM extraction via [AudioPcmExtractor], RMS energy-based silence skipping
 * via [SilenceActivityDetector], and live-progress dispatch to [OnnxSpeechTranscriber] or
 * [OpenAiCompatibleAiAdapter].
 */
class SpeechSubtitleCoordinator(
    private val context: Context,
    private val onnxTranscriber: OnnxSpeechTranscriber,
    private val openAiAdapter: OpenAiCompatibleAiAdapter,
    private val privacyGuard: CloudAiPrivacyGuard,
    private val pcmExtractor: AudioPcmExtractor = FfmpegAudioPcmExtractor(context)
) {
    private val workDir: File
        get() = File(context.cacheDir, "speech_pcm").apply { mkdirs() }

    fun transcribe(
        request: SpeechTranscriptionRequest,
        cancellationToken: RemoteAiCancellationToken? = null
    ): Flow<SpeechTranscriptionProgress> = channelFlow {
        if (request.backend == SpeechExecutionBackend.CLOUD_OPENAI_BYOK) {
            if (request.isHiddenNomedia) {
                throw RemoteAiPrivacyBlockedException(
                    serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                    message = "Hidden (.nomedia) files cannot be sent to Cloud BYOK."
                )
            }
            val decision = privacyGuard.evaluateTarget(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                activeConnectionState = null,
                localPathOrUri = request.sourceUriString,
                bucketId = request.bucketId,
                protectedBucketIds = request.protectedBucketIds
            )
            if (decision is CloudPrivacyDecision.Blocked) {
                throw RemoteAiPrivacyBlockedException(
                    serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                    message = decision.reason,
                    requiresUnlock = decision.requiresUnlock,
                    isGlobalPolicyBlocked = decision.isGlobalPolicyBlocked
                )
            }
        }

        val tempPcm = File(workDir, "asr_${UUID.randomUUID()}.pcm")
        try {
            send(SpeechTranscriptionProgress.ExtractingAudio)
            val uri = Uri.parse(request.sourceUriString)
            pcmExtractor.extractMono16kPcm(uri, tempPcm)

            val maxWindowMs = if (request.backend == SpeechExecutionBackend.ON_DEVICE_ONNX &&
                request.preferredModelId?.contains("moonshine", ignoreCase = true) == true
            ) {
                SpeechAudioPreprocessor.MOONSHINE_MAX_WINDOW_MS
            } else {
                SpeechAudioPreprocessor.WHISPER_MAX_WINDOW_MS
            }

            val windows = SilenceActivityDetector.detectSpeechWindowsFromPcmFile(
                pcmFile = tempPcm,
                skipSilentPauses = request.skipSilentPauses,
                maxWindowMs = maxWindowMs
            )

            send(SpeechTranscriptionProgress.Transcribing(percent = 5))
            val result = when (request.backend) {
                SpeechExecutionBackend.ON_DEVICE_ONNX -> onnxTranscriber.transcribePcmFile(
                    pcmFile = tempPcm,
                    windows = windows,
                    preferredModelId = request.preferredModelId,
                    languageCode = request.languageCode,
                    initialPrompt = request.initialPrompt,
                    translateToEnglish = request.translateToEnglish,
                    onProgress = { pct, partial ->
                        send(SpeechTranscriptionProgress.Transcribing(percent = pct, partialCues = partial))
                    }
                )
                SpeechExecutionBackend.SELF_HOSTED_FASTER_WHISPER -> openAiAdapter.transcribePcmFile(
                    pcmFile = tempPcm,
                    windows = windows,
                    serviceId = RemoteServiceId.FASTER_WHISPER,
                    languageCode = request.languageCode,
                    initialPrompt = request.initialPrompt,
                    translateToEnglish = request.translateToEnglish,
                    sourcePathOrUri = request.sourceUriString,
                    bucketId = request.bucketId,
                    protectedBucketIds = request.protectedBucketIds,
                    cancellationToken = cancellationToken,
                    onProgress = { pct, partial ->
                        send(SpeechTranscriptionProgress.Transcribing(percent = pct, partialCues = partial))
                    }
                )
                SpeechExecutionBackend.CLOUD_OPENAI_BYOK -> openAiAdapter.transcribePcmFile(
                    pcmFile = tempPcm,
                    windows = windows,
                    serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                    languageCode = request.languageCode,
                    initialPrompt = request.initialPrompt,
                    translateToEnglish = request.translateToEnglish,
                    sourcePathOrUri = request.sourceUriString,
                    bucketId = request.bucketId,
                    protectedBucketIds = request.protectedBucketIds,
                    cancellationToken = cancellationToken,
                    onProgress = { pct, partial ->
                        send(SpeechTranscriptionProgress.Transcribing(percent = pct, partialCues = partial))
                    }
                )
            }
            send(SpeechTranscriptionProgress.Completed(result))
        } finally {
            runCatching { tempPcm.delete() }
        }
    }.flowOn(Dispatchers.IO)
}
