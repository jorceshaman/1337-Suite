package com.danielsapps.suite1337.core.studio.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import androidx.core.content.ContextCompat
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.local.tts.FfmetadataAndSidecarBuilder
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.ai.speech.OnnxSpeechTranscriber
import com.danielsapps.suite1337.core.ai.speech.OpenAiCompatibleAiAdapter
import com.danielsapps.suite1337.core.ai.speech.SpeechAudioPreprocessor
import com.danielsapps.suite1337.core.audiobook.readalong.align.SileroVadSpeechGater
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

enum class VoiceMemoFormat(val extension: String, val mimeType: String, val label: String) {
    M4A("m4a", "audio/mp4", "M4A (AAC)"),
    OPUS("opus", "audio/opus", "Opus"),
    FLAC("flac", "audio/flac", "FLAC")
}

enum class DictationBackendChoice(val id: String) {
    MOONSHINE_BASE("moonshine-base"),
    WHISPER_SMALL("whisper-small"),
    FASTER_WHISPER_LAN("faster_whisper")
}

data class VoiceoverMixSpec(
    val offsetMs: Long = 0L,
    val voiceoverGainPercent: Int = 100,
    val backgroundGainPercent: Int = 100,
    val autoDuckBackground: Boolean = true,
    val duckThreshold: Float = 0.03f,
    val duckRatio: Float = 6f,
    val duckAttackMs: Int = 25,
    val duckReleaseMs: Int = 300,
    val neuralDenoisedAlready: Boolean = false,
    val useAfftdnFallback: Boolean = true,
    val normalizeVoiceoverLufs: Boolean = true,
    val targetLufs: Double = -16.0
)

/**
 * Pure-JVM math & FFmpeg filtergraph builder for timeline voiceover narration,
 * sidechain auto-ducking, speech cleanup, and EBU R128 loudness leveling.
 */
object VoiceoverDuckingPlanner {

    fun computeDuckingEnvelope(
        voiceSamples: FloatArray,
        sampleRateHz: Int,
        threshold: Float = 0.03f,
        duckLinearGain: Float = 0.25f,
        attackMs: Int = 25,
        releaseMs: Int = 300
    ): FloatArray {
        if (voiceSamples.isEmpty()) return FloatArray(0)
        val sr = sampleRateHz.coerceAtLeast(1_000)
        val attackCoeff = exp(-1.0 / max(1.0, sr * (attackMs.coerceAtLeast(1) / 1000.0))).toFloat()
        val releaseCoeff = exp(-1.0 / max(1.0, sr * (releaseMs.coerceAtLeast(1) / 1000.0))).toFloat()
        val safeThresh = threshold.coerceIn(0.001f, 0.9f)
        val safeDuck = duckLinearGain.coerceIn(0.05f, 1.0f)

        val env = FloatArray(voiceSamples.size)
        val detectorDecay = exp(-1.0 / max(1.0, sr * 0.020)).toFloat()
        var level = 0f
        var currentGain = 1.0f
        for (i in voiceSamples.indices) {
            val mag = kotlin.math.abs(voiceSamples[i])
            level = if (mag > level) mag else detectorDecay * level + (1f - detectorDecay) * mag
            val targetGain = if (level >= safeThresh) safeDuck else 1.0f
            val coeff = if (targetGain < currentGain) attackCoeff else releaseCoeff
            currentGain = coeff * currentGain + (1f - coeff) * targetGain
            env[i] = currentGain.coerceIn(safeDuck, 1.0f)
        }
        return env
    }

    fun mixVoiceoverWithDucking(
        bgSamples: FloatArray,
        voiceSamples: FloatArray,
        offsetSamples: Int = 0,
        bgGain: Float = 1.0f,
        voiceGain: Float = 1.0f,
        duckAmountDb: Float = -12f,
        sampleRateHz: Int = 16_000
    ): FloatArray {
        val safeOffset = offsetSamples.coerceAtLeast(0)
        val outLen = max(bgSamples.size, safeOffset + voiceSamples.size)
        if (outLen == 0) return FloatArray(0)
        val alignedVoice = FloatArray(outLen)
        if (voiceSamples.isNotEmpty() && safeOffset < outLen) {
            val copyLen = min(voiceSamples.size, outLen - safeOffset)
            System.arraycopy(voiceSamples, 0, alignedVoice, safeOffset, copyLen)
        }
        val duckLinear = 10.0.pow(duckAmountDb.coerceIn(-36f, 0f).toDouble() / 20.0).toFloat()
        val envelope = computeDuckingEnvelope(
            voiceSamples = alignedVoice,
            sampleRateHz = sampleRateHz,
            duckLinearGain = duckLinear
        )
        val out = FloatArray(outLen)
        for (i in 0 until outLen) {
            val bg = if (i < bgSamples.size) bgSamples[i] * bgGain * envelope[i] else 0f
            val vo = alignedVoice[i] * voiceGain
            out[i] = (bg + vo).coerceIn(-1f, 1f)
        }
        return out
    }

    fun buildVoiceoverMixFilterGraph(
        mainAudioLabel: String?,
        voiceoverInputIdx: Int,
        spec: VoiceoverMixSpec
    ): Pair<List<String>, String> {
        val clauses = mutableListOf<String>()
        val voChain = mutableListOf<String>()
        voChain += "aformat=sample_fmts=fltp:channel_layouts=stereo"
        if (!spec.neuralDenoisedAlready && spec.useAfftdnFallback) {
            voChain += "highpass=f=85"
            voChain += "afftdn=nf=-25"
        }
        if (spec.normalizeVoiceoverLufs) {
            val lufs = String.format(Locale.US, "%.1f", spec.targetLufs.coerceIn(-24.0, -9.0))
            voChain += "loudnorm=I=$lufs:TP=-1.5:LRA=11"
        }
        val voGain = (spec.voiceoverGainPercent.coerceIn(0, 200)) / 100.0
        if (kotlin.math.abs(voGain - 1.0) > 0.01) {
            voChain += String.format(Locale.US, "volume=%.2f", voGain)
        }
        val safeOffset = spec.offsetMs.coerceAtLeast(0L)
        if (safeOffset > 0L) {
            voChain += "adelay=$safeOffset|$safeOffset"
        }
        clauses += "[$voiceoverInputIdx:a]${voChain.joinToString(",")}[vo_proc]"

        if (mainAudioLabel == null) {
            return clauses to "[vo_proc]"
        }

        val bgGain = (spec.backgroundGainPercent.coerceIn(0, 200)) / 100.0
        val bgBase = if (kotlin.math.abs(bgGain - 1.0) > 0.01) {
            clauses += "${mainAudioLabel}volume=${String.format(Locale.US, "%.2f", bgGain)}[bg_vol]"
            "[bg_vol]"
        } else {
            mainAudioLabel
        }

        return if (spec.autoDuckBackground) {
            val thresh = String.format(Locale.US, "%.3f", spec.duckThreshold.coerceIn(0.001f, 0.5f))
            val ratio = String.format(Locale.US, "%.1f", spec.duckRatio.coerceIn(1.5f, 20f))
            val attack = spec.duckAttackMs.coerceIn(5, 250)
            val release = spec.duckReleaseMs.coerceIn(50, 1500)
            clauses += "[vo_proc]asplit=2[vo_key][vo_mix]"
            clauses += "$bgBase[vo_key]sidechaincompress=threshold=$thresh:ratio=$ratio:attack=$attack:release=$release:makeup=1[bg_ducked]"
            clauses += "[bg_ducked][vo_mix]amix=inputs=2:duration=first:dropout_transition=2:normalize=0[aout_vo]"
            clauses to "[aout_vo]"
        } else {
            clauses += "$bgBase[vo_proc]amix=inputs=2:duration=first:dropout_transition=2:normalize=0[aout_vo]"
            clauses to "[aout_vo]"
        }
    }

    fun normalizeDictatedText(raw: String): String {
        val collapsed = raw.trim().replace(Regex("""\s+"""), " ")
        if (collapsed.isEmpty()) return ""
        val sb = StringBuilder(collapsed.length + 1)
        var capNext = true
        for (ch in collapsed) {
            if (capNext && ch.isLetter()) {
                sb.append(ch.uppercaseChar())
                capNext = false
            } else {
                sb.append(ch)
                if (ch == '.' || ch == '!' || ch == '?') {
                    capNext = true
                } else if (!ch.isWhitespace()) {
                    capNext = false
                }
            }
        }
        val last = sb.last()
        if (last.isLetterOrDigit() || last == '"' || last == '\'') {
            sb.append('.')
        }
        return sb.toString()
    }
}

data class RecordedAudioClip(
    val pcmFile: File,
    val wavFile: File,
    val sampleRateHz: Int,
    val durationMs: Long
)

/**
 * On-demand mono PCM-16 microphone recorder built on [AudioRecord].
 * Caller MUST verify `RECORD_AUDIO` permission strictly on user tap before calling [start].
 * Releases native hardware deterministically on [stop], [close], and lifecycle `ON_STOP`.
 */
class VoiceoverAudioRecorder(
    private val context: Context
) : Closeable {
    private val recorderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var recordJob: Job? = null
    private var activePcmFile: File? = null
    private var activeWavFile: File? = null
    private var activeSampleRateHz: Int = SpeechAudioPreprocessor.SAMPLE_RATE_HZ
    private var recordedBytes: Long = 0L

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    fun hasMicrophonePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(sampleRateHz: Int = SpeechAudioPreprocessor.SAMPLE_RATE_HZ): Boolean {
        if (!hasMicrophonePermission()) return false
        if (!active.compareAndSet(false, true)) return false

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRateHz / 5 * 2)

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (_: Throwable) {
            active.set(false)
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            active.set(false)
            return false
        }

        val dir = File(context.cacheDir, "voiceover_rec").apply { mkdirs() }
        val token = UUID.randomUUID().toString()
        val pcmFile = File(dir, "rec_$token.pcm")
        val wavFile = File(dir, "rec_$token.wav")
        activePcmFile = pcmFile
        activeWavFile = wavFile
        activeSampleRateHz = sampleRateHz
        recordedBytes = 0L
        audioRecord = record
        _elapsedMs.value = 0L
        _rmsLevel.value = 0f
        _isRecording.value = true

        recordJob = recorderScope.launch {
            val readBuf = ShortArray(minBuf / 2)
            val rawBytes = ByteArray(readBuf.size * 2)
            val bb = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
            try {
                BufferedOutputStream(FileOutputStream(pcmFile), 16 * 1024).use { pcmOut ->
                    record.startRecording()
                    val startedMs = System.currentTimeMillis()
                    while (isActive && active.get()) {
                        val read = record.read(readBuf, 0, readBuf.size)
                        if (read <= 0) continue
                        var sumSq = 0.0
                        bb.clear()
                        for (i in 0 until read) {
                            val s = readBuf[i]
                            bb.putShort(s)
                            val nf = s / 32768.0
                            sumSq += nf * nf
                        }
                        pcmOut.write(rawBytes, 0, read * 2)
                        recordedBytes += read * 2L
                        val rms = sqrt(sumSq / read.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
                        _rmsLevel.value = (rms * 3.5f).coerceIn(0f, 1f)
                        _elapsedMs.value = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
                    }
                }
            } catch (_: Throwable) {
                // Hardware interrupted or stopped cleanly.
            } finally {
                runCatching { record.stop() }
                runCatching { record.release() }
                if (audioRecord === record) audioRecord = null
                _isRecording.value = false
                _rmsLevel.value = 0f
            }
        }
        return true
    }

    suspend fun stop(): RecordedAudioClip? = withContext(Dispatchers.IO) {
        if (!active.getAndSet(false)) {
            val existingPcm = activePcmFile
            val existingWav = activeWavFile
            if (existingPcm == null || !existingPcm.isFile) return@withContext null
            return@withContext finalizeWav(existingPcm, existingWav, activeSampleRateHz)
        }
        val job = recordJob
        recordJob = null
        runCatching { audioRecord?.stop() }
        job?.join()
        runCatching { audioRecord?.release() }
        audioRecord = null
        _isRecording.value = false
        _rmsLevel.value = 0f

        val pcm = activePcmFile ?: return@withContext null
        val wav = activeWavFile ?: return@withContext null
        finalizeWav(pcm, wav, activeSampleRateHz)
    }

    private fun finalizeWav(pcm: File, wav: File?, sampleRateHz: Int): RecordedAudioClip? {
        if (wav == null || !pcm.isFile || pcm.length() < 640L) return null
        val dataLen = pcm.length()
        return runCatching {
            FileOutputStream(wav).use { out ->
                out.write(ByteArray(44))
                pcm.inputStream().use { inp -> inp.copyTo(out, 16 * 1024) }
            }
            FfmetadataAndSidecarBuilder.writeMonoPcm16WavHeader(wav, sampleRateHz, dataLen)
            val durMs = (dataLen / 2L * 1000L) / sampleRateHz.coerceAtLeast(1)
            RecordedAudioClip(pcm, wav, sampleRateHz, durMs)
        }.getOrNull()
    }

    fun abortAndDelete() {
        active.set(false)
        recordJob?.cancel()
        recordJob = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        _isRecording.value = false
        _rmsLevel.value = 0f
        activePcmFile?.let { runCatching { it.delete() } }
        activeWavFile?.let { runCatching { it.delete() } }
        activePcmFile = null
        activeWavFile = null
    }

    override fun close() {
        abortAndDelete()
    }
}

/**
 * Cleans up recorded PCM/WAV memos (optional GTCRN neural speech denoiser with afftdn fallback)
 * and encodes standalone `.m4a`, `.opus`, or `.flac` voice notes tracked in Tab 2.
 */
class VoiceMemoEncoder(
    private val context: Context,
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool,
    private val exportDestinationManager: ExportDestinationManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry?
) {
    suspend fun denoiseWavIfAvailable(inputWav: File, outputWav: File): Boolean = withContext(Dispatchers.IO) {
        if (!inputWav.isFile || inputWav.length() <= 44L) return@withContext false
        val raw = inputWav.readBytes()
        val sampleCount = (raw.size - 44) / 2
        if (sampleCount <= 0) return@withContext false
        val floats = FloatArray(sampleCount)
        val bb = ByteBuffer.wrap(raw, 44, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sampleCount) floats[i] = bb.short / 32768f

        val (cleaned, usedGtcrn) = GtcrnSpeechDenoiser.denoiseMono16k(floats, modelRepository, sessionPool)
        val shorts = ShortArray(cleaned.size) { i ->
            (cleaned[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        BufferedOutputStream(FileOutputStream(outputWav), 16 * 1024).use { out ->
            out.write(ByteArray(44))
            FfmetadataAndSidecarBuilder.writePcm16Samples(out, shorts)
        }
        FfmetadataAndSidecarBuilder.writeMonoPcm16WavHeader(outputWav, GtcrnSpeechDenoiser.SAMPLE_RATE_HZ, shorts.size * 2L)
        usedGtcrn
    }

    suspend fun encodeAndSaveMemo(
        clip: RecordedAudioClip,
        format: VoiceMemoFormat,
        applyDenoise: Boolean,
        normalizeLufs: Boolean,
        baseName: String = "voice_note"
    ): Uri = withContext(Dispatchers.IO) {
        val jobId = "voice_memo_${UUID.randomUUID()}"
        editConversionRegistry?.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = "$baseName.${format.extension}",
                state = EditConversionJobState.RUNNING,
                percent = 10
            )
        )
        val workDir = File(context.cacheDir, "voiceover_enc_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            var sourceWav = clip.wavFile
            var usedGtcrn = false
            if (applyDenoise && clip.sampleRateHz == SpeechAudioPreprocessor.SAMPLE_RATE_HZ) {
                val denoised = File(workDir, "denoised.wav")
                usedGtcrn = runCatching { denoiseWavIfAvailable(clip.wavFile, denoised) }.getOrDefault(false)
                if (denoised.isFile && denoised.length() > 44L) sourceWav = denoised
            }
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "$baseName.${format.extension}",
                    state = EditConversionJobState.RUNNING,
                    percent = 45
                )
            )
            val outFile = File(workDir, "$baseName.${format.extension}")
            val filters = buildList {
                if (applyDenoise && !usedGtcrn) {
                    add("highpass=f=85")
                    add("afftdn=nf=-25")
                }
                if (normalizeLufs) {
                    add("loudnorm=I=-16.0:TP=-1.5:LRA=11")
                }
            }
            val args = buildList {
                add("-y")
                add("-i")
                add(sourceWav.absolutePath)
                if (filters.isNotEmpty()) {
                    add("-af")
                    add(filters.joinToString(","))
                }
                when (format) {
                    VoiceMemoFormat.M4A -> addAll(listOf("-c:a", "aac", "-b:a", "160k", "-movflags", "+faststart"))
                    VoiceMemoFormat.OPUS -> addAll(listOf("-c:a", "libopus", "-b:a", "96k"))
                    VoiceMemoFormat.FLAC -> addAll(listOf("-c:a", "flac"))
                }
                add(outFile.absolutePath)
            }
            val session = FfmpegCancelableRunner.executeArguments(args.toTypedArray())
            if (!ReturnCode.isSuccess(session.returnCode) || !outFile.isFile || outFile.length() == 0L) {
                throw IOException(session.failStackTrace ?: "Voice memo encoding failed.")
            }
            val saved = exportDestinationManager.exportFile(
                sourceFile = outFile,
                extension = format.extension,
                mimeType = format.mimeType,
                filenameContext = ExportFilenameContext(originalName = "$baseName.${format.extension}", tool = "voice_note")
            )
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "$baseName.${format.extension}",
                    state = EditConversionJobState.COMPLETED,
                    percent = 100
                )
            )
            saved
        } catch (ce: CancellationException) {
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "$baseName.${format.extension}",
                    state = EditConversionJobState.CANCELLED
                )
            )
            throw ce
        } catch (t: Throwable) {
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "$baseName.${format.extension}",
                    state = EditConversionJobState.FAILED,
                    errorDetail = t.message
                )
            )
            throw t
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }
}

/**
 * Offline voice-to-text dictation engine chaining `silero-vad-v6` speech gating with
 * `Moonshine-Base` / `Whisper-Small` ONNX (via [OnnxSessionPool]) or privacy-gated 2-tier
 * LAN `faster-whisper`.
 */
class OfflineVoiceDictationEngine(
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool,
    private val onnxTranscriber: OnnxSpeechTranscriber,
    private val openAiAdapter: OpenAiCompatibleAiAdapter,
    private val privacyGuard: CloudAiPrivacyGuard
) {
    private val vadGater = SileroVadSpeechGater(modelRepository, sessionPool)

    suspend fun transcribeRecordedClip(
        clip: RecordedAudioClip,
        backend: DictationBackendChoice = DictationBackendChoice.MOONSHINE_BASE,
        languageCode: String? = null,
        sourcePathOrUri: String? = null,
        isHiddenOrVault: Boolean = false
    ): String = withContext(Dispatchers.Default) {
        if (!clip.pcmFile.isFile || clip.pcmFile.length() < 640L) return@withContext ""
        val maxWindowMs = if (backend == DictationBackendChoice.MOONSHINE_BASE) {
            SpeechAudioPreprocessor.MOONSHINE_MAX_WINDOW_MS
        } else {
            SpeechAudioPreprocessor.WHISPER_MAX_WINDOW_MS
        }
        val vad = vadGater.detectSpeechWindows(
            pcmFile = clip.pcmFile,
            sampleRateHz = clip.sampleRateHz,
            maxWindowMs = maxWindowMs
        )
        if (vad.windows.isEmpty()) return@withContext ""

        val result = when (backend) {
            DictationBackendChoice.FASTER_WHISPER_LAN -> {
                if (isHiddenOrVault) {
                    throw SecurityException("Hidden or vault documents cannot be sent to remote speech servers.")
                }
                val decision = privacyGuard.evaluateTarget(
                    serviceId = RemoteServiceId.FASTER_WHISPER,
                    activeConnectionState = null,
                    localPathOrUri = sourcePathOrUri
                )
                if (decision is CloudPrivacyDecision.Blocked) {
                    throw SecurityException(decision.reason)
                }
                openAiAdapter.transcribePcmFile(
                    pcmFile = clip.pcmFile,
                    windows = vad.windows,
                    serviceId = RemoteServiceId.FASTER_WHISPER,
                    languageCode = languageCode,
                    sourcePathOrUri = sourcePathOrUri
                )
            }
            DictationBackendChoice.MOONSHINE_BASE,
            DictationBackendChoice.WHISPER_SMALL -> onnxTranscriber.transcribePcmFile(
                pcmFile = clip.pcmFile,
                windows = vad.windows,
                preferredModelId = backend.id,
                languageCode = languageCode
            )
        }
        val rawText = result.cues.joinToString(" ") { it.text }.trim()
        VoiceoverDuckingPlanner.normalizeDictatedText(rawText)
    }
}
