package com.danielsapps.suite1337.core.ai.local.tts

import ai.onnxruntime.OnnxTensor
import com.danielsapps.suite1337.core.ai.local.LocalAiArtifact
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * Offline Kokoro-82M (`24 kHz`) & Piper Lessac (`22.05 kHz`) ONNX Neural TTS engine.
 * Routes all inference strictly sequentially through [OnnxSessionPool.withQueueLease] with
 * `evictOnDrain = true` so ONNX sessions close immediately when idle.
 */
class OnnxNeuralTtsEngine(
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool
) {
    private val kokoroTokenizerCache = ConcurrentHashMap<String, KokoroTokenizerConfig>()
    private val piperTokenizerCache = ConcurrentHashMap<String, PiperTokenizerConfig>()

    init {
        sessionPool.registerEvictionListener {
            kokoroTokenizerCache.clear()
            piperTokenizerCache.clear()
        }
    }

    suspend fun isAnyTtsModelInstalled(): Boolean {
        if (modelRepository.allModels.value.isEmpty()) {
            modelRepository.refreshInstalledModels()
        }
        return modelRepository.isCapabilityAvailable(LocalAiCapability.NEURAL_TTS)
    }

    suspend fun installedVoices(): List<NeuralTtsVoice> {
        if (modelRepository.allModels.value.isEmpty()) {
            modelRepository.refreshInstalledModels()
        }
        val installedIds = modelRepository.installedModelsForCapability(LocalAiCapability.NEURAL_TTS)
            .map { it.spec.id }
            .toSet()
        return NeuralTtsVoice.entries.filter { it.modelId in installedIds }
    }

    suspend fun synthesizeChunk(
        chunk: TtsSentenceChunk,
        voice: NeuralTtsVoice,
        speed: Float = 1.0f
    ): SynthesizedSentencePcm = withContext(Dispatchers.Default) {
        val clampedSpeed = speed.coerceIn(0.5f, 2.5f)
        val resolved = modelRepository.resolveModelForCapability(
            capability = LocalAiCapability.NEURAL_TTS,
            perJobOverrideModelId = voice.modelId
        ) ?: throw ModelRequiredException(LocalAiCapability.NEURAL_TTS)

        val isKokoro = resolved.spec.id == "kokoro-82m-v1" || voice.engineKind == NeuralTtsEngineKind.KOKORO_82M
        val effectiveSampleRate = if (isKokoro) 24_000 else resolved.spec.sampleRateHz.takeIf { it > 0 } ?: 22_050

        val pcm16 = sessionPool.withSequentialInference(consumer = "neural_tts") {
            sessionPool.withQueueLease(owner = "neural_tts_${resolved.spec.id}", evictOnDrain = true) {
                if (isKokoro) {
                    synthesizeKokoro(chunk, voice, clampedSpeed, resolved.primaryFile, resolved.auxiliaryFiles)
                } else {
                    synthesizePiper(chunk, clampedSpeed, resolved.primaryFile, resolved.auxiliaryFiles)
                }
            }
        }
        SynthesizedSentencePcm(chunk = chunk, pcm16 = pcm16, sampleRateHz = effectiveSampleRate)
    }

    private suspend fun synthesizeKokoro(
        chunk: TtsSentenceChunk,
        voice: NeuralTtsVoice,
        speed: Float,
        modelFile: java.io.File,
        auxFiles: Map<String, java.io.File>
    ): ShortArray {
        val tokFile = auxFiles[LocalAiArtifact.ROLE_TOKENIZER]
            ?: error("Missing Kokoro tokenizer JSON.")
        val voicesFile = auxFiles[LocalAiArtifact.ROLE_VOICES]
            ?: error("Missing Kokoro 6-pack voice embeddings file.")
        val tokenizer = kokoroTokenizerCache.getOrPut(tokFile.absolutePath) {
            KokoroTokenizerConfig.fromJsonFile(tokFile)
        }
        val ipa = chunk.ipaPhonemes.ifBlank { NeuralTtsTextChunkerAndPhonemizer.phonemizeEnglishToIpa(chunk.text) }
        val innerIds = tokenizer.encodeInnerIds(ipa)
        if (innerIds.isEmpty()) return ShortArray(0)
        val wrappedIds = tokenizer.wrapWithBosEos(innerIds)
        val styleVec = KokoroVoicePackReader.readStyleVector(voicesFile, voice.voiceSliceIndex, innerIds.size)

        return sessionPool.withResilientSession(modelFile, slot = OnnxSessionPool.SLOT_PRIMARY) { env, session, _ ->
            val keys = session.inputInfo.keys
            val idsName = keys.firstOrNull { it.contains("input", true) || it.contains("token", true) } ?: keys.first()
            val styleName = keys.firstOrNull { it.contains("style", true) || it.contains("voice", true) } ?: "style"
            val speedName = keys.firstOrNull { it.contains("speed", true) } ?: "speed"

            OnnxTensor.createTensor(env, LongBuffer.wrap(wrappedIds), longArrayOf(1L, wrappedIds.size.toLong())).use { idsTensor ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(styleVec), longArrayOf(1L, styleVec.size.toLong())).use { styleTensor ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(speed)), longArrayOf(1L)).use { speedTensor ->
                        val inputs = LinkedHashMap<String, OnnxTensor>(3)
                        inputs[idsName] = idsTensor
                        if (styleName in keys) inputs[styleName] = styleTensor
                        if (speedName in keys) inputs[speedName] = speedTensor
                        session.run(inputs).use { result ->
                            val outTensor = result.get(0) as? OnnxTensor ?: return@use ShortArray(0)
                            floatWaveformToPcm16(outTensor)
                        }
                    }
                }
            }
        }
    }

    private suspend fun synthesizePiper(
        chunk: TtsSentenceChunk,
        speed: Float,
        modelFile: java.io.File,
        auxFiles: Map<String, java.io.File>
    ): ShortArray {
        val cfgFile = auxFiles[LocalAiArtifact.ROLE_VOCAB]
            ?: auxFiles[LocalAiArtifact.ROLE_TOKENIZER]
            ?: error("Missing Piper config JSON.")
        val cfg = piperTokenizerCache.getOrPut(cfgFile.absolutePath) {
            PiperTokenizerConfig.fromJsonFile(cfgFile)
        }
        val ipa = chunk.ipaPhonemes.ifBlank { NeuralTtsTextChunkerAndPhonemizer.phonemizeEnglishToIpa(chunk.text) }
        val ids = cfg.encodePiperIds(ipa)
        if (ids.size <= 2) return ShortArray(0)
        val lengths = longArrayOf(ids.size.toLong())
        val effectiveLengthScale = (cfg.lengthScale / speed.coerceIn(0.5f, 2.5f)).coerceIn(0.25f, 3.0f)
        val scales = floatArrayOf(cfg.noiseScale, effectiveLengthScale, cfg.noiseW)

        return sessionPool.withResilientSession(modelFile, slot = OnnxSessionPool.SLOT_PRIMARY) { env, session, _ ->
            val keys = session.inputInfo.keys
            val inputName = keys.firstOrNull { it == "input" || it.contains("input", true) && !it.contains("length", true) } ?: "input"
            val lenName = keys.firstOrNull { it.contains("length", true) } ?: "input_lengths"
            val scaleName = keys.firstOrNull { it.contains("scale", true) } ?: "scales"
            val sidName = keys.firstOrNull { it == "sid" || it.contains("speaker", true) }

            OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1L, ids.size.toLong())).use { idsTensor ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(lengths), longArrayOf(1L)).use { lenTensor ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(scales), longArrayOf(3L)).use { scalesTensor ->
                        val inputs = LinkedHashMap<String, OnnxTensor>(4)
                        inputs[inputName] = idsTensor
                        if (lenName in keys) inputs[lenName] = lenTensor
                        if (scaleName in keys) inputs[scaleName] = scalesTensor
                        if (sidName != null && sidName in keys) {
                            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1L)).use { sidTensor ->
                                inputs[sidName] = sidTensor
                                session.run(inputs).use { result ->
                                    val outTensor = result.get(0) as? OnnxTensor ?: return@use ShortArray(0)
                                    floatWaveformToPcm16(outTensor)
                                }
                            }
                        } else {
                            session.run(inputs).use { result ->
                                val outTensor = result.get(0) as? OnnxTensor ?: return@use ShortArray(0)
                                floatWaveformToPcm16(outTensor)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun floatWaveformToPcm16(tensor: OnnxTensor): ShortArray {
        val buf = tensor.floatBuffer ?: return ShortArray(0)
        val count = buf.remaining()
        val floats = FloatArray(count)
        buf.duplicate().get(floats)
        val out = ShortArray(count)
        for (i in 0 until count) {
            val s = floats[i]
            val clamped = if (s.isFinite()) s.coerceIn(-1f, 1f) else 0f
            out[i] = (clamped * 32767f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}
