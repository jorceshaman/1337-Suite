package com.danielsapps.suite1337.core.audiobook.readalong

import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.LocalAiPipelineKind
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.ai.speech.OnnxSpeechTranscriber
import com.danielsapps.suite1337.core.ai.speech.OpenAiCompatibleAiAdapter
import com.danielsapps.suite1337.core.ai.speech.SpeechAudioPreprocessor
import com.danielsapps.suite1337.core.ai.speech.SpeechSegmentWindow
import com.danielsapps.suite1337.core.audiobook.readalong.align.BookTranscriptSelfCorrector
import com.danielsapps.suite1337.core.audiobook.readalong.align.ChapterAlignmentResult
import com.danielsapps.suite1337.core.audiobook.readalong.align.RangeAudioPcmExtractor
import com.danielsapps.suite1337.core.audiobook.readalong.align.SileroVadSpeechGater
import com.danielsapps.suite1337.core.audiobook.readalong.align.VocabularyPromptBuilder
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.ReadAlongChapterCheckpointEntity
import com.danielsapps.suite1337.data.local.ReadAlongPersistenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Shared chapter alignment pipeline combining:
 * 1. Proper-noun / character-note `initial_prompt` priming (`<= 200` tokens).
 * 2. Bounded `16 kHz` mono PCM extraction + `silero-vad-v6` speech gating (energy-VAD fallback).
 * 3. Engine routing (`faster-whisper` -> `whisper-small` / `moonshine-base` ONNX -> opt-in Cloud BYOK),
 *    enforcing [CloudAiPrivacyGuard] on `.nomedia` and vault-protected audio.
 * 4. Windowed Myers-diff e-book self-correction and Room checkpoint persistence.
 */
class ReadAlongChapterAligner(
    private val cacheDir: File,
    private val pcmExtractor: RangeAudioPcmExtractor,
    private val vadGater: SileroVadSpeechGater,
    private val onnxTranscriber: OnnxSpeechTranscriber?,
    private val openAiAdapter: OpenAiCompatibleAiAdapter?,
    private val modelRepository: LocalAiModelRepository?,
    private val serverConfigRepository: ServerConfigRepository?,
    private val settingsPreferences: AppSettingsPreferences?,
    private val privacyGuard: CloudAiPrivacyGuard?,
    private val persistenceStore: ReadAlongPersistenceStore,
    private val selfCorrector: BookTranscriptSelfCorrector = BookTranscriptSelfCorrector()
) {
    private val workDir: File
        get() = File(cacheDir, "read_along_pcm").apply { mkdirs() }

    suspend fun resolveEffectiveEngine(
        requested: ReadAlongAsrEngineChoice,
        sourceUriOrPath: String,
        bucketId: String?,
        isHiddenNomedia: Boolean
    ): ReadAlongAsrEngineChoice {
        val settings = settingsPreferences?.settingsState?.value
        val fasterWhisperReady = serverConfigRepository != null && settings != null &&
            runCatching { serverConfigRepository?.getConfig(RemoteServiceId.FASTER_WHISPER)?.isActivelyConfigured(settings) == true }
                .getOrDefault(false) &&
            !isRemoteBlocked(RemoteServiceId.FASTER_WHISPER, sourceUriOrPath, bucketId, isHiddenNomedia)

        val whisperSmallReady = isLocalModelInstalled("whisper-small")
        val moonshineReady = isLocalModelInstalled("moonshine-base")

        return when (requested) {
            ReadAlongAsrEngineChoice.FASTER_WHISPER -> if (fasterWhisperReady) {
                ReadAlongAsrEngineChoice.FASTER_WHISPER
            } else {
                pickLocalFallback(whisperSmallReady, moonshineReady)
            }
            ReadAlongAsrEngineChoice.CLOUD_BYOK -> {
                if (isRemoteBlocked(RemoteServiceId.OPENAI_COMPATIBLE, sourceUriOrPath, bucketId, isHiddenNomedia)) {
                    pickLocalFallback(whisperSmallReady, moonshineReady)
                } else {
                    ReadAlongAsrEngineChoice.CLOUD_BYOK
                }
            }
            ReadAlongAsrEngineChoice.WHISPER_SMALL -> if (whisperSmallReady) {
                ReadAlongAsrEngineChoice.WHISPER_SMALL
            } else {
                pickLocalFallback(false, moonshineReady)
            }
            ReadAlongAsrEngineChoice.MOONSHINE_BASE -> if (moonshineReady) {
                ReadAlongAsrEngineChoice.MOONSHINE_BASE
            } else {
                pickLocalFallback(whisperSmallReady, false)
            }
            ReadAlongAsrEngineChoice.AUTO -> when {
                fasterWhisperReady -> ReadAlongAsrEngineChoice.FASTER_WHISPER
                whisperSmallReady -> ReadAlongAsrEngineChoice.WHISPER_SMALL
                moonshineReady -> ReadAlongAsrEngineChoice.MOONSHINE_BASE
                else -> ReadAlongAsrEngineChoice.AUTO
            }
        }
    }

    /**
     * Decodes a short `7.0s` lookahead slice (strictly `< 8.5s` `Moonshine-Base` window)
     * strictly for instant cold-open position locking before full chapter alignment finishes.
     */
    suspend fun transcribeLookaheadSlice(
        sourceUriOrPath: String,
        mountId: String,
        sliceStartMs: Long,
        sliceDurationMs: Long = ReadAlongTier0AndLookaheadAligner.LOOKAHEAD_WINDOW_MS,
        initialPrompt: String?,
        bucketId: String?,
        isHiddenNomedia: Boolean
    ): String? = withContext(Dispatchers.IO) {
        val engine = resolveEffectiveEngine(
            requested = if (isLocalModelInstalled("moonshine-base")) {
                ReadAlongAsrEngineChoice.MOONSHINE_BASE
            } else {
                ReadAlongAsrEngineChoice.AUTO
            },
            sourceUriOrPath = sourceUriOrPath,
            bucketId = bucketId,
            isHiddenNomedia = isHiddenNomedia
        )
        if (engine == ReadAlongAsrEngineChoice.AUTO) return@withContext null

        val safeDur = sliceDurationMs.coerceIn(2_000L, 8_000L)
        val tmpPcm = File(workDir, "ra_lookahead_${UUID.randomUUID()}.pcm")
        try {
            val actualDur = pcmExtractor.extractRangeMono16kPcm(
                sourceUriOrPath = sourceUriOrPath,
                mountId = mountId,
                startMs = sliceStartMs,
                durationMs = safeDur,
                outputFile = tmpPcm
            )
            if (actualDur < 1_000L || !tmpPcm.exists() || tmpPcm.length() < 3_200L) return@withContext null
            val totalSamples = (tmpPcm.length() / 2L).toInt()
            val window = listOf(SpeechSegmentWindow(0, totalSamples, 0L, actualDur))
            val result = runTranscription(engine, tmpPcm, window, initialPrompt, sourceUriOrPath, bucketId)
            result.cues.joinToString(" ") { it.text }.trim().takeIf { it.isNotEmpty() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmpPcm.delete() }
        }
    }

    /**
     * Aligns one narrative chapter against its audio slice, persists anchors & checkpoint in Room.
     */
    suspend fun alignAndPersistChapter(
        bookKey: String,
        companionId: String,
        chapter: ReadAlongChapterDescriptor,
        segments: List<ReadAlongSegment>,
        audioSourceUriOrPath: String,
        audioMountId: String,
        chapterAudioStartMs: Long,
        chapterAudioDurationMs: Long,
        baseGlobalOffsetMs: Long,
        characterNotes: List<AudiobookCharacterNoteEntity>,
        requestedEngine: ReadAlongAsrEngineChoice,
        bucketId: String?,
        isHiddenNomedia: Boolean,
        fallbackWpm: Float = ReadAlongUiState.DEFAULT_NARRATOR_WPM
    ): ChapterAlignmentResult = withContext(Dispatchers.IO) {
        val effectiveEngine = resolveEffectiveEngine(requestedEngine, audioSourceUriOrPath, bucketId, isHiddenNomedia)
        val prompt = VocabularyPromptBuilder.buildInitialPrompt(
            chapterTitle = chapter.title,
            segments = segments,
            characterNotes = characterNotes
        )

        val tmpPcm = File(workDir, "ra_ch${chapter.chapterIndex}_${UUID.randomUUID()}.pcm")
        try {
            val extractedMs = pcmExtractor.extractRangeMono16kPcm(
                sourceUriOrPath = audioSourceUriOrPath,
                mountId = audioMountId,
                startMs = chapterAudioStartMs,
                durationMs = chapterAudioDurationMs,
                outputFile = tmpPcm
            )
            if (extractedMs <= 0L || effectiveEngine == ReadAlongAsrEngineChoice.AUTO) {
                throw IllegalStateException("No speech recognition engine available for Read-Along sync.")
            }

            val maxWindowMs = if (effectiveEngine == ReadAlongAsrEngineChoice.MOONSHINE_BASE) {
                SpeechAudioPreprocessor.MOONSHINE_MAX_WINDOW_MS
            } else {
                SpeechAudioPreprocessor.WHISPER_MAX_WINDOW_MS
            }
            val vadResult = vadGater.detectSpeechWindows(
                pcmFile = tmpPcm,
                maxWindowMs = maxWindowMs,
                baseAudioOffsetMs = baseGlobalOffsetMs
            )

            val transcription = runTranscription(
                engine = effectiveEngine,
                pcmFile = tmpPcm,
                windows = vadResult.windows,
                initialPrompt = prompt.takeIf { it.isNotBlank() },
                sourceUriOrPath = audioSourceUriOrPath,
                bucketId = bucketId
            )

            val globalCues = transcription.cues.map { cue ->
                cue.copy(
                    startMs = baseGlobalOffsetMs + cue.startMs.coerceAtLeast(0L),
                    endMs = baseGlobalOffsetMs + cue.endMs.coerceAtLeast(cue.startMs + 100L)
                )
            }

            val result = selfCorrector.alignChapter(
                bookKey = bookKey,
                companionId = companionId,
                chapterIndex = chapter.chapterIndex,
                segments = segments,
                asrCues = globalCues,
                chapterAudioStartMs = baseGlobalOffsetMs,
                chapterAudioEndMs = baseGlobalOffsetMs + extractedMs,
                fallbackWpm = fallbackWpm
            )

            val checkpoint = ReadAlongChapterCheckpointEntity(
                bookKey = bookKey,
                companionId = companionId,
                chapterIndex = chapter.chapterIndex,
                chapterAudioStartMs = baseGlobalOffsetMs,
                chapterAudioEndMs = baseGlobalOffsetMs + extractedMs,
                anchorCount = result.anchors.size,
                matchConfidence = result.matchConfidence,
                isApproximate = result.isApproximate,
                engineId = effectiveEngine.id,
                measuredWpm = result.measuredWpm
            )
            persistenceStore.replaceChapterAnchors(
                bookKey = bookKey,
                companionId = companionId,
                chapterIndex = chapter.chapterIndex,
                anchors = result.anchors,
                checkpoint = checkpoint
            )
            result
        } finally {
            runCatching { tmpPcm.delete() }
        }
    }

    private suspend fun runTranscription(
        engine: ReadAlongAsrEngineChoice,
        pcmFile: File,
        windows: List<SpeechSegmentWindow>,
        initialPrompt: String?,
        sourceUriOrPath: String,
        bucketId: String?
    ) = when (engine) {
        ReadAlongAsrEngineChoice.FASTER_WHISPER -> {
            val adapter = openAiAdapter ?: throw IllegalStateException("faster-whisper adapter unavailable.")
            adapter.transcribePcmFile(
                pcmFile = pcmFile,
                windows = windows,
                serviceId = RemoteServiceId.FASTER_WHISPER,
                initialPrompt = initialPrompt,
                includeWordTimestamps = true,
                sourcePathOrUri = sourceUriOrPath,
                bucketId = bucketId
            )
        }
        ReadAlongAsrEngineChoice.CLOUD_BYOK -> {
            val adapter = openAiAdapter ?: throw IllegalStateException("Cloud BYOK adapter unavailable.")
            adapter.transcribePcmFile(
                pcmFile = pcmFile,
                windows = windows,
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                initialPrompt = initialPrompt,
                includeWordTimestamps = true,
                sourcePathOrUri = sourceUriOrPath,
                bucketId = bucketId
            )
        }
        ReadAlongAsrEngineChoice.MOONSHINE_BASE,
        ReadAlongAsrEngineChoice.WHISPER_SMALL,
        ReadAlongAsrEngineChoice.AUTO -> {
            val onnx = onnxTranscriber ?: throw IllegalStateException("Local ONNX speech engine unavailable.")
            onnx.transcribePcmFile(
                pcmFile = pcmFile,
                windows = windows,
                preferredModelId = if (engine == ReadAlongAsrEngineChoice.MOONSHINE_BASE) "moonshine-base" else "whisper-small",
                initialPrompt = initialPrompt
            )
        }
    }

    private suspend fun isLocalModelInstalled(modelId: String): Boolean {
        val repo = modelRepository ?: return false
        return runCatching {
            repo.resolveModelForCapability(
                capability = LocalAiCapability.SPEECH_TO_SUBTITLES,
                perJobOverrideModelId = modelId,
                requiredPipelineKind = LocalAiPipelineKind.SPEECH_TO_TEXT_ENC_DEC
            ) != null
        }.getOrDefault(false)
    }

    private fun pickLocalFallback(whisperSmallReady: Boolean, moonshineReady: Boolean): ReadAlongAsrEngineChoice = when {
        whisperSmallReady -> ReadAlongAsrEngineChoice.WHISPER_SMALL
        moonshineReady -> ReadAlongAsrEngineChoice.MOONSHINE_BASE
        else -> ReadAlongAsrEngineChoice.AUTO
    }

    private fun isRemoteBlocked(
        serviceId: RemoteServiceId,
        sourceUriOrPath: String,
        bucketId: String?,
        isHiddenNomedia: Boolean
    ): Boolean {
        if (isHiddenNomedia && serviceId.isCloudByok) return true
        val guard = privacyGuard ?: return serviceId.isCloudByok
        val decision = guard.evaluateTarget(
            serviceId = serviceId,
            activeConnectionState = null,
            localPathOrUri = sourceUriOrPath,
            bucketId = bucketId,
            protectedBucketIds = emptySet()
        )
        return decision is CloudPrivacyDecision.Blocked
    }
}
