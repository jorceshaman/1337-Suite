package com.danielsapps.suite1337.core.ai.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.danielsapps.suite1337.core.ai.local.LocalAiArtifact
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.LocalAiPipelineKind
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * On-demand offline ONNX speech-to-text transcriber supporting **Moonshine-Base** (variable-length
 * raw waveform encoder) and **Whisper-Small** (80-band log-mel encoder + merged autoregressive decoder).
 *
 * Leases sessions strictly by file path through [OnnxSessionPool.withQueueLease] with
 * `evictOnDrain = true` so sessions, decoder tensors, and tokenizer tables are closed immediately
 * upon completion, cancellation, idle timeout, or `TRIM_MEMORY_UI_HIDDEN`.
 */
class OnnxSpeechTranscriber(
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool
) {
    private val tokenizerCache = ConcurrentHashMap<String, SpeechTokenizerCodec>()

    init {
        sessionPool.registerEvictionListener {
            tokenizerCache.clear()
        }
    }

    suspend fun transcribePcmFile(
        pcmFile: File,
        windows: List<SpeechSegmentWindow>,
        preferredModelId: String? = null,
        languageCode: String? = null,
        initialPrompt: String? = null,
        translateToEnglish: Boolean = false,
        onProgress: suspend (percent: Int, partialCues: List<TranscriptCue>) -> Unit = { _, _ -> }
    ): SpeechTranscriptionResult = withContext(Dispatchers.Default) {
        val model = modelRepository.resolveModelForCapability(
            capability = LocalAiCapability.SPEECH_TO_SUBTITLES,
            perJobOverrideModelId = preferredModelId,
            requiredPipelineKind = LocalAiPipelineKind.SPEECH_TO_TEXT_ENC_DEC
        ) ?: throw ModelRequiredException(LocalAiCapability.SPEECH_TO_SUBTITLES)

        val encoderFile = model.fileForRole(LocalAiArtifact.ROLE_ENCODER, LocalAiArtifact.ROLE_PRIMARY)
            ?: throw ModelRequiredException(LocalAiCapability.SPEECH_TO_SUBTITLES)
        val decoderFile = model.fileForRole(LocalAiArtifact.ROLE_DECODER, LocalAiArtifact.ROLE_SECONDARY)
            ?: throw ModelRequiredException(LocalAiCapability.SPEECH_TO_SUBTITLES)
        val tokenizerFile = model.fileForRole(LocalAiArtifact.ROLE_TOKENIZER, LocalAiArtifact.ROLE_VOCAB)
            ?: throw ModelRequiredException(LocalAiCapability.SPEECH_TO_SUBTITLES)

        val isMoonshine = model.spec.architectureFamily.contains("moonshine", ignoreCase = true) ||
            model.spec.id.contains("moonshine", ignoreCase = true)

        val tokenizer = tokenizerCache.getOrPut(tokenizerFile.absolutePath) {
            SpeechTokenizerCodec.fromFile(tokenizerFile)
        }

        val allCues = ArrayList<TranscriptCue>()
        val totalSamples = (pcmFile.length() / 2L).toInt().coerceAtLeast(0)
        val durationMs = (totalSamples.toLong() * 1000L) / SpeechAudioPreprocessor.SAMPLE_RATE_HZ.toLong()
        val activeMs = windows.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) }
        val skippedMs = (durationMs - activeMs).coerceAtLeast(0L)

        if (windows.isEmpty()) {
            return@withContext SpeechTranscriptionResult(
                cues = emptyList(),
                engineLabel = model.spec.name,
                backend = SpeechExecutionBackend.ON_DEVICE_ONNX,
                detectedLanguage = languageCode,
                skippedSilenceMs = skippedMs,
                durationMs = durationMs
            )
        }

        try {
            sessionPool.withSequentialInference(consumer = "speech_asr_${model.spec.id}") {
                sessionPool.withQueueLease(owner = "speech_asr_${model.spec.id}", evictOnDrain = true) {
                    sessionPool.withDualResilientSessions(
                        primaryModelFile = encoderFile,
                        secondaryModelFile = decoderFile,
                        primarySlot = OnnxSessionPool.SLOT_PRIMARY,
                        secondarySlot = OnnxSessionPool.SLOT_SECONDARY
                    ) { env, encoderSession, providerLabel, decoderSession, _ ->
                        windows.forEachIndexed { idx, window ->
                            currentCoroutineContext().ensureActive()
                            val chunk = SpeechAudioPreprocessor.readPcm16MonoAsFloats(
                                file = pcmFile,
                                startSample = window.startSample,
                                sampleCount = window.sampleCount
                            )
                            val cues = if (isMoonshine) {
                                decodeMoonshineWindow(
                                    env = env,
                                    encoder = encoderSession,
                                    decoder = decoderSession,
                                    tokenizer = tokenizer,
                                    samples = chunk,
                                    window = window,
                                    idx = idx
                                )
                            } else {
                                decodeWhisperWindow(
                                    env = env,
                                    encoder = encoderSession,
                                    decoder = decoderSession,
                                    tokenizer = tokenizer,
                                    samples = chunk,
                                    window = window,
                                    languageCode = languageCode,
                                    initialPrompt = initialPrompt,
                                    translateToEnglish = translateToEnglish,
                                    idx = idx
                                )
                            }
                            allCues += cues
                            val pct = (((idx + 1) * 100) / windows.size).coerceIn(1, 99)
                            onProgress(pct, allCues.toList())
                        }
                        SpeechTranscriptionResult(
                            cues = allCues.sortedBy { it.startMs },
                            engineLabel = "${model.spec.name} ($providerLabel)",
                            backend = SpeechExecutionBackend.ON_DEVICE_ONNX,
                            detectedLanguage = languageCode,
                            skippedSilenceMs = skippedMs,
                            durationMs = durationMs
                        )
                    }
                }
            }
        } finally {
            tokenizerCache.clear()
        }
    }

    private fun decodeWhisperWindow(
        env: OrtEnvironment,
        encoder: OrtSession,
        decoder: OrtSession,
        tokenizer: SpeechTokenizerCodec,
        samples: FloatArray,
        window: SpeechSegmentWindow,
        languageCode: String?,
        initialPrompt: String?,
        translateToEnglish: Boolean = false,
        idx: Int
    ): List<TranscriptCue> {
        val logMel = WhisperMelSpectrogramExtractor.extractLogMel(samples)
        val encInputName = encoder.inputNames.firstOrNull() ?: "input_features"
        val encInputTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(logMel),
            longArrayOf(1L, WhisperMelSpectrogramExtractor.N_MELS.toLong(), WhisperMelSpectrogramExtractor.N_FRAMES.toLong())
        )
        return encInputTensor.use { melTensor ->
            encoder.run(mapOf(encInputName to melTensor)).use { encOut ->
                val hiddenTensor = encOut[0] as? OnnxTensor ?: return emptyList()
                val hiddenShape = (hiddenTensor.info as TensorInfo).shape
                val hiddenData = extractFloatArray(hiddenTensor)
                val prompt = buildList {
                    val prevTok = tokenizer.startOfPrevTokenId
                    if (!initialPrompt.isNullOrBlank() && prevTok != null) {
                        val promptIds = tokenizer.encodePromptTokenIds(initialPrompt, maxTokens = 200)
                        if (promptIds.isNotEmpty()) {
                            add(prevTok)
                            addAll(promptIds)
                        }
                    }
                    add(tokenizer.bosTokenId)
                    val cleanLang = languageCode?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                    val langId = cleanLang?.let { tokenizer.languageTokenIds[it] }
                        ?: tokenizer.languageTokenIds["en"]
                    if (langId != null) add(langId)
                    if (translateToEnglish && tokenizer.translateTokenId != null) {
                        add(tokenizer.translateTokenId)
                    } else {
                        tokenizer.transcribeTokenId?.let { add(it) }
                    }
                }
                val generated = runGreedyAutoregressiveDecoder(
                    env = env,
                    decoder = decoder,
                    tokenizer = tokenizer,
                    encoderHidden = hiddenData,
                    encoderShape = hiddenShape,
                    initialTokens = prompt,
                    maxNewTokens = 180
                )
                val extracted = tokenizer.extractCuesFromTokens(
                    tokenIds = generated,
                    windowStartMs = window.startMs,
                    windowEndMs = window.endMs,
                    idPrefix = "w_${idx + 1}"
                )
                if (extracted.isNotEmpty()) {
                    extracted
                } else {
                    val plain = tokenizer.decode(generated)
                    if (plain.isBlank()) emptyList() else listOf(
                        TranscriptCue(
                            id = "w_${idx + 1}_1",
                            startMs = window.startMs,
                            endMs = window.endMs.coerceAtLeast(window.startMs + 200L),
                            text = plain
                        )
                    )
                }
            }
        }
    }

    private fun decodeMoonshineWindow(
        env: OrtEnvironment,
        encoder: OrtSession,
        decoder: OrtSession,
        tokenizer: SpeechTokenizerCodec,
        samples: FloatArray,
        window: SpeechSegmentWindow,
        idx: Int
    ): List<TranscriptCue> {
        val encInputName = encoder.inputNames.firstOrNull() ?: "input_values"
        val encInputTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(samples),
            longArrayOf(1L, samples.size.toLong())
        )
        return encInputTensor.use { wavTensor ->
            encoder.run(mapOf(encInputName to wavTensor)).use { encOut ->
                val hiddenTensor = encOut[0] as? OnnxTensor ?: return emptyList()
                val hiddenShape = (hiddenTensor.info as TensorInfo).shape
                val hiddenData = extractFloatArray(hiddenTensor)
                val generated = runGreedyAutoregressiveDecoder(
                    env = env,
                    decoder = decoder,
                    tokenizer = tokenizer,
                    encoderHidden = hiddenData,
                    encoderShape = hiddenShape,
                    initialTokens = listOf(tokenizer.bosTokenId),
                    maxNewTokens = 128
                )
                val text = tokenizer.decode(generated)
                if (text.isBlank()) {
                    emptyList()
                } else {
                    listOf(
                        TranscriptCue(
                            id = "m_${idx + 1}",
                            startMs = window.startMs,
                            endMs = window.endMs.coerceAtLeast(window.startMs + 200L),
                            text = text
                        )
                    )
                }
            }
        }
    }

    private fun runGreedyAutoregressiveDecoder(
        env: OrtEnvironment,
        decoder: OrtSession,
        tokenizer: SpeechTokenizerCodec,
        encoderHidden: FloatArray,
        encoderShape: LongArray,
        initialTokens: List<Int>,
        maxNewTokens: Int
    ): List<Int> {
        val decInputs = decoder.inputInfo
        val tokenInputName = decInputs.keys.firstOrNull {
            it.contains("input_id", ignoreCase = true) || it.contains("token", ignoreCase = true)
        } ?: decInputs.keys.first()
        val hiddenInputName = decInputs.keys.firstOrNull {
            it.contains("encoder_hidden", ignoreCase = true) || it.contains("hidden", ignoreCase = true)
        }
        val useCacheBranchName = decInputs.keys.firstOrNull {
            it.contains("use_cache_branch", ignoreCase = true)
        }
        val pastKeys = decInputs.keys.filter { it.startsWith("past_key_values", ignoreCase = true) }

        val tokenSeq = ArrayList<Int>(initialTokens)
        val generated = ArrayList<Int>()
        val hiddenTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(encoderHidden), encoderShape)

        return hiddenTensor.use { encTensor ->
            // Pre-create zero-length dummy tensors for merged-decoder KV cache inputs when running stateless step mode.
            val dummyTensors = ArrayList<OnnxTensor>()
            try {
                val staticFeed = LinkedHashMap<String, OnnxTensor>()
                if (hiddenInputName != null) {
                    staticFeed[hiddenInputName] = encTensor
                }
                if (useCacheBranchName != null) {
                    val branch = OnnxTensor.createTensor(env, booleanArrayOf(false))
                    dummyTensors += branch
                    staticFeed[useCacheBranchName] = branch
                }
                for (pk in pastKeys) {
                    val info = decInputs[pk]?.info as? TensorInfo ?: continue
                    val shape = info.shape.map { if (it <= 0L) 1L else it }.toLongArray()
                    val count = shape.fold(1L) { acc, d -> (acc * d).coerceAtMost(4_096_000L) }.toInt()
                    val zero = OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(count)), shape)
                    dummyTensors += zero
                    staticFeed[pk] = zero
                }

                var repeatCount = 0
                var lastTok = -1
                repeat(maxNewTokens) {
                    val feed = LinkedHashMap(staticFeed)
                    val idsLong = LongArray(tokenSeq.size) { tokenSeq[it].toLong() }
                    val idTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(idsLong), longArrayOf(1L, idsLong.size.toLong()))
                    val nextToken = idTensor.use { ids ->
                        feed[tokenInputName] = ids
                        decoder.run(feed).use { out ->
                            val logitsTensor = out[0] as? OnnxTensor ?: return@use tokenizer.eosTokenId
                            argmaxLastToken(logitsTensor)
                        }
                    }
                    if (nextToken == tokenizer.eosTokenId) return@use generated
                    if (nextToken == lastTok) {
                        repeatCount++
                        if (repeatCount >= 5) return@use generated
                    } else {
                        lastTok = nextToken
                        repeatCount = 0
                    }
                    tokenSeq += nextToken
                    generated += nextToken
                }
                generated
            } finally {
                dummyTensors.forEach { runCatching { it.close() } }
            }
        }
    }

    private fun extractFloatArray(tensor: OnnxTensor): FloatArray {
        val fb = tensor.floatBuffer
        val copy = FloatArray(fb.remaining())
        fb.duplicate().get(copy)
        return copy
    }

    private fun argmaxLastToken(logitsTensor: OnnxTensor): Int {
        val shape = (logitsTensor.info as TensorInfo).shape
        val fb = logitsTensor.floatBuffer.duplicate()
        val vocabSize = shape.lastOrNull()?.toInt()?.coerceAtLeast(1) ?: fb.remaining()
        val total = fb.remaining()
        if (total <= 0) return 0
        val startOffset = (total - vocabSize).coerceAtLeast(0)
        var bestIdx = 0
        var bestVal = Float.NEGATIVE_INFINITY
        val limit = min(vocabSize, total - startOffset)
        for (i in 0 until limit) {
            val v = fb.get(startOffset + i)
            if (v > bestVal) {
                bestVal = v
                bestIdx = i
            }
        }
        return bestIdx
    }
}
