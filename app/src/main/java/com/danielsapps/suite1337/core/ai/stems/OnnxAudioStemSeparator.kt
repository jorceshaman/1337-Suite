package com.danielsapps.suite1337.core.ai.stems

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.TensorInfo
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.min

/**
 * Constant-peak-RAM offline ONNX stem separator streaming overlapping windows directly from a
 * `44.1 kHz` stereo `s16le` PCM file on disk and accumulating stems back into disk WAV files.
 */
class OnnxAudioStemSeparator(
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool
) {
    data class StemFileBundle(
        val stemWavFiles: Map<AudioStemKind, File>,
        val engineLabel: String,
        val sampleRateHz: Int = StemOverlapWindowMath.DEFAULT_SAMPLE_RATE
    )

    suspend fun separatePcmFile(
        pcmStereoFile: File,
        outputDir: File,
        preferredModelId: String? = null,
        fourStemRequested: Boolean = false,
        onChunkProgress: suspend (chunkIndex: Int, totalChunks: Int) -> Unit = { _, _ -> }
    ): StemFileBundle = withContext(Dispatchers.Default) {
        val model = modelRepository.resolveModelForCapability(
            capability = LocalAiCapability.AUDIO_STEM_SEPARATION,
            perJobOverrideModelId = preferredModelId
        ) ?: throw ModelRequiredException(LocalAiCapability.AUDIO_STEM_SEPARATION)

        val totalFrames = (pcmStereoFile.length() / 4L).toInt().coerceAtLeast(0)
        if (totalFrames == 0) {
            throw IllegalStateException("Audio file contained zero readable samples.")
        }

        val isFourStemModel = model.spec.audioStems.size >= 4 ||
            model.spec.architectureFamily.contains("demucs", ignoreCase = true) ||
            model.spec.id.contains("demucs", ignoreCase = true)

        val targetStems = if (isFourStemModel && fourStemRequested) {
            listOf(AudioStemKind.VOCALS, AudioStemKind.DRUMS, AudioStemKind.BASS, AudioStemKind.OTHER)
        } else {
            listOf(AudioStemKind.VOCALS, AudioStemKind.INSTRUMENTAL)
        }

        outputDir.mkdirs()
        val stemRawFiles = LinkedHashMap<AudioStemKind, File>()
        val stemAccumRaws = LinkedHashMap<AudioStemKind, RandomAccessFile>()
        val sampleRate = if (model.spec.sampleRateHz > 0) model.spec.sampleRateHz else StemOverlapWindowMath.DEFAULT_SAMPLE_RATE
        val windows = StemOverlapWindowMath.planChunks(totalFrames)
        val totalChunks = windows.size

        try {
            targetStems.forEach { kind ->
                val raw = File(outputDir, "${kind.id}.pcm")
                raw.outputStream().use { /* truncate */ }
                stemRawFiles[kind] = raw
                stemAccumRaws[kind] = RandomAccessFile(raw, "rw")
            }

            val engineLabel = sessionPool.withQueueLease(owner = "audio_stems_${model.spec.id}", evictOnDrain = true) {
                sessionPool.withResilientSession(model.primaryFile, slot = OnnxSessionPool.SLOT_PRIMARY) { env, session, provider ->
                    val inputName = model.spec.inputTensorHint
                        ?.takeIf { it in session.inputNames }
                        ?: session.inputNames.firstOrNull()
                        ?: "input"
                    val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
                    val inputRank = inputInfo?.shape?.size ?: 3

                    windows.forEach { window ->
                        currentCoroutineContext().ensureActive()
                        onChunkProgress(window.chunkIndex + 1, totalChunks)

                        val (leftIn, rightIn) = readStereoChunk(pcmStereoFile, window.startSample, window.validSamples)
                        val chunkLen = window.validSamples
                        val weights = StemOverlapWindowMath.buildWindowWeights(window)

                        val separatedByStem: Map<AudioStemKind, Pair<FloatArray, FloatArray>> =
                            if (inputRank == 4) {
                                // MDX-Net STFT `[1, 4, dimF, dimT]`
                                val shape = inputInfo!!.shape
                                val dimF = shape.getOrNull(2)?.toInt()?.takeIf { it > 0 } ?: 1024
                                val nFft = dimF * 2
                                val hop = (nFft / 4).coerceAtLeast(256)
                                val (spec, dimT) = MdxStftProcessor.computePlanarSpectrogram(
                                    left = leftIn,
                                    right = rightIn,
                                    nFft = nFft,
                                    hop = hop,
                                    dimF = dimF
                                )
                                val inTensor = OnnxTensor.createTensor(
                                    env,
                                    FloatBuffer.wrap(spec),
                                    longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())
                                )
                                val (instL, instR) = inTensor.use { t ->
                                    session.run(mapOf(inputName to t)).use { res ->
                                        val outTensor = res[0] as? OnnxTensor
                                            ?: throw IllegalStateException("Stem model returned invalid output.")
                                        val outSpec = extractFloatArray(outTensor)
                                        MdxStftProcessor.invertPlanarSpectrogram(
                                            spec = outSpec,
                                            dimF = dimF,
                                            dimT = dimT,
                                            outputLength = chunkLen,
                                            nFft = nFft,
                                            hop = hop
                                        )
                                    }
                                }
                                val vocL = FloatArray(chunkLen) { i -> (leftIn[i] - instL[i]).coerceIn(-1f, 1f) }
                                val vocR = FloatArray(chunkLen) { i -> (rightIn[i] - instR[i]).coerceIn(-1f, 1f) }
                                mapOf(
                                    AudioStemKind.VOCALS to (vocL to vocR),
                                    AudioStemKind.INSTRUMENTAL to (instL to instR)
                                )
                            } else {
                                // Waveform HTDemucs v4 `[1, 2, N]` -> `[1, 4, 2, N]`
                                val paddedLen = window.paddedSamples
                                val planar = FloatArray(2 * paddedLen)
                                System.arraycopy(leftIn, 0, planar, 0, chunkLen)
                                System.arraycopy(rightIn, 0, planar, paddedLen, chunkLen)
                                val inTensor = OnnxTensor.createTensor(
                                    env,
                                    FloatBuffer.wrap(planar),
                                    longArrayOf(1L, 2L, paddedLen.toLong())
                                )
                                inTensor.use { t ->
                                    session.run(mapOf(inputName to t)).use { res ->
                                        val outTensor = res[0] as? OnnxTensor
                                            ?: throw IllegalStateException("Stem model returned invalid output.")
                                        val outShape = (outTensor.info as TensorInfo).shape
                                        val outData = extractFloatArray(outTensor)
                                        val stemCount = outShape.getOrNull(1)?.toInt()?.coerceAtLeast(1) ?: 4
                                        val strideT = outShape.lastOrNull()?.toInt()?.coerceAtLeast(1) ?: paddedLen
                                        val takeT = min(chunkLen, strideT)
                                        val stemStride = 2 * strideT

                                        if (stemCount >= 4) {
                                            // Standard Demucs order: 0=drums, 1=bass, 2=other, 3=vocals
                                            val drums = sliceStereo(outData, 0 * stemStride, strideT, takeT)
                                            val bass = sliceStereo(outData, 1 * stemStride, strideT, takeT)
                                            val other = sliceStereo(outData, 2 * stemStride, strideT, takeT)
                                            val vocals = sliceStereo(outData, 3 * stemStride, strideT, takeT)
                                            if (fourStemRequested) {
                                                mapOf(
                                                    AudioStemKind.DRUMS to drums,
                                                    AudioStemKind.BASS to bass,
                                                    AudioStemKind.OTHER to other,
                                                    AudioStemKind.VOCALS to vocals
                                                )
                                            } else {
                                                val instL = FloatArray(takeT) { i ->
                                                    (drums.first[i] + bass.first[i] + other.first[i]).coerceIn(-1f, 1f)
                                                }
                                                val instR = FloatArray(takeT) { i ->
                                                    (drums.second[i] + bass.second[i] + other.second[i]).coerceIn(-1f, 1f)
                                                }
                                                mapOf(
                                                    AudioStemKind.VOCALS to vocals,
                                                    AudioStemKind.INSTRUMENTAL to (instL to instR)
                                                )
                                            }
                                        } else {
                                            val vocals = sliceStereo(outData, 0, strideT, takeT)
                                            val instL = FloatArray(takeT) { i -> (leftIn[i] - vocals.first[i]).coerceIn(-1f, 1f) }
                                            val instR = FloatArray(takeT) { i -> (rightIn[i] - vocals.second[i]).coerceIn(-1f, 1f) }
                                            mapOf(
                                                AudioStemKind.VOCALS to vocals,
                                                AudioStemKind.INSTRUMENTAL to (instL to instR)
                                            )
                                        }
                                    }
                                }
                            }

                        targetStems.forEach { kind ->
                            val pair = separatedByStem[kind] ?: return@forEach
                            val raf = stemAccumRaws[kind] ?: return@forEach
                            accumulateStereoChunk(
                                raf = raf,
                                startFrame = window.startSample,
                                left = pair.first,
                                right = pair.second,
                                weights = weights,
                                hasFadeIn = window.fadeInSamples > 0
                            )
                        }
                    }
                    "${model.spec.name} ($provider)"
                }
            }

            stemAccumRaws.values.forEach { runCatching { it.close() } }
            stemAccumRaws.clear()

            val stemWavFiles = LinkedHashMap<AudioStemKind, File>()
            stemRawFiles.forEach { (kind, rawFile) ->
                val wavFile = File(outputDir, "${kind.id}.wav")
                wrapRawStereoPcmAsWav(rawFile, wavFile, sampleRate)
                runCatching { rawFile.delete() }
                stemWavFiles[kind] = wavFile
            }
            StemFileBundle(
                stemWavFiles = stemWavFiles,
                engineLabel = engineLabel,
                sampleRateHz = sampleRate
            )
        } finally {
            stemAccumRaws.values.forEach { runCatching { it.close() } }
            stemRawFiles.values.forEach { runCatching { it.delete() } }
        }
    }

    private fun readStereoChunk(pcmFile: File, startFrame: Int, frameCount: Int): Pair<FloatArray, FloatArray> {
        val bytes = ByteArray(frameCount * 4)
        RandomAccessFile(pcmFile, "r").use { raf ->
            raf.seek(startFrame.toLong() * 4L)
            raf.readFully(bytes)
        }
        val left = FloatArray(frameCount)
        val right = FloatArray(frameCount)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frameCount) {
            left[i] = bb.short.toFloat() / 32768f
            right[i] = bb.short.toFloat() / 32768f
        }
        return left to right
    }

    private fun sliceStereo(
        data: FloatArray,
        baseOffset: Int,
        strideT: Int,
        takeT: Int
    ): Pair<FloatArray, FloatArray> {
        val l = FloatArray(takeT)
        val r = FloatArray(takeT)
        for (i in 0 until takeT) {
            val lIdx = baseOffset + i
            val rIdx = baseOffset + strideT + i
            l[i] = if (lIdx in data.indices) data[lIdx].coerceIn(-1f, 1f) else 0f
            r[i] = if (rIdx in data.indices) data[rIdx].coerceIn(-1f, 1f) else 0f
        }
        return l to r
    }

    private fun accumulateStereoChunk(
        raf: RandomAccessFile,
        startFrame: Int,
        left: FloatArray,
        right: FloatArray,
        weights: FloatArray,
        hasFadeIn: Boolean
    ) {
        val count = min(weights.size, min(left.size, right.size))
        val byteLen = count * 4
        val buf = ByteArray(byteLen)
        val existing = ByteArray(byteLen)
        val seekPos = startFrame.toLong() * 4L

        if (hasFadeIn && raf.length() > seekPos) {
            val readable = min(byteLen.toLong(), raf.length() - seekPos).toInt()
            if (readable > 0) {
                raf.seek(seekPos)
                raf.readFully(existing, 0, readable)
            }
        }
        val exBb = ByteBuffer.wrap(existing).order(ByteOrder.LITTLE_ENDIAN)
        val outBb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            val w = weights[i]
            val prevL = if (hasFadeIn) exBb.short.toFloat() / 32768f else 0f
            val prevR = if (hasFadeIn) exBb.short.toFloat() / 32768f else 0f
            val nextL = (prevL + left[i] * w).coerceIn(-1f, 1f)
            val nextR = (prevR + right[i] * w).coerceIn(-1f, 1f)
            outBb.putShort((nextL * 32767f).toInt().toShort())
            outBb.putShort((nextR * 32767f).toInt().toShort())
        }
        raf.seek(seekPos)
        raf.write(buf)
    }

    private fun wrapRawStereoPcmAsWav(rawFile: File, wavFile: File, sampleRate: Int) {
        val dataBytes = rawFile.length().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
            putInt(36 + dataBytes)
            put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())
            put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
            putInt(16)
            putShort(1) // PCM
            putShort(2) // Stereo
            putInt(sampleRate)
            putInt(sampleRate * 4)
            putShort(4)
            putShort(16)
            put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
            putInt(dataBytes)
        }
        wavFile.outputStream().use { out ->
            out.write(header.array())
            rawFile.inputStream().use { ins ->
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val n = ins.read(chunk)
                    if (n <= 0) break
                    out.write(chunk, 0, n)
                }
            }
        }
    }

    private fun extractFloatArray(tensor: OnnxTensor): FloatArray {
        val fb = tensor.floatBuffer
        val copy = FloatArray(fb.remaining())
        fb.duplicate().get(copy)
        return copy
    }
}
