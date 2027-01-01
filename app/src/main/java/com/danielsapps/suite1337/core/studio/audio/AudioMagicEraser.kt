package com.danielsapps.suite1337.core.studio.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import androidx.annotation.StringRes
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.OnnxSessionPool
import com.danielsapps.suite1337.core.ai.stems.AudioStemKind
import com.danielsapps.suite1337.core.ai.stems.OnnxAudioStemSeparator
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-JVM Audio Magic Eraser models, dB gain summing, soft-clipping headroom limiter, and
 * FFmpeg `-c:v copy` remux command builder.
 */
data class AudioMagicEraserGains(
    val speechDb: Float = 0f,
    val musicDb: Float = 0f,
    val ambientDb: Float = 0f
) {
    companion object {
        const val MUTE_DB = -60f
        const val MAX_BOOST_DB = 6f
    }
}

enum class AudioMagicEraserPreset(
    @param:StringRes @get:StringRes val labelRes: Int,
    val gains: AudioMagicEraserGains
) {
    ORIGINAL(R.string.audio_magic_eraser_preset_original, AudioMagicEraserGains(0f, 0f, 0f)),
    ISOLATE_VOICES(
        R.string.audio_magic_eraser_preset_isolate_voices,
        AudioMagicEraserGains(speechDb = 3f, musicDb = -60f, ambientDb = -60f)
    ),
    REMOVE_WIND_HUM(
        R.string.audio_magic_eraser_preset_remove_wind,
        AudioMagicEraserGains(speechDb = 1.5f, musicDb = 0f, ambientDb = -60f)
    ),
    DIALOGUE_CLARITY(
        R.string.audio_magic_eraser_preset_dialogue_clarity,
        AudioMagicEraserGains(speechDb = 4f, musicDb = -10f, ambientDb = -24f)
    )
}

enum class AudioMagicEraserOutputCodec(
    @param:StringRes @get:StringRes val labelRes: Int,
    val ffmpegName: String,
    val videoExtension: String,
    val videoMime: String,
    val audioExtension: String,
    val audioMime: String
) {
    AAC(
        labelRes = R.string.audio_magic_eraser_codec_aac,
        ffmpegName = "aac",
        videoExtension = "mp4",
        videoMime = "video/mp4",
        audioExtension = "m4a",
        audioMime = "audio/mp4"
    ),
    OPUS(
        labelRes = R.string.audio_magic_eraser_codec_opus,
        ffmpegName = "libopus",
        videoExtension = "mkv",
        videoMime = "video/x-matroska",
        audioExtension = "opus",
        audioMime = "audio/ogg"
    )
}

object AudioMagicEraserMixer {

    fun dbToLinearGain(db: Float): Float {
        if (!db.isFinite() || db <= -59.5f) return 0f
        val clamped = db.coerceIn(AudioMagicEraserGains.MUTE_DB, AudioMagicEraserGains.MAX_BOOST_DB)
        return 10.0.pow(clamped / 20.0).toFloat()
    }

    /**
     * Transparent linear pass-through below [kneeStart], smooth `tanh` soft-saturation limiting
     * strictly below [ceiling] (`< 1.0f`) above the knee so summed `+6 dB` stems never hard-clip.
     */
    fun softClipLimit(sample: Float, kneeStart: Float = 0.80f, ceiling: Float = 0.985f): Float {
        if (!sample.isFinite()) return 0f
        val mag = abs(sample)
        if (mag <= kneeStart) return sample
        val headroom = (ceiling - kneeStart).coerceAtLeast(1e-3f)
        val compressed = kneeStart + headroom * tanh((mag - kneeStart) / headroom)
        val limited = min(compressed, ceiling)
        return if (sample >= 0f) limited else -limited
    }

    fun mixStems(
        speech: FloatArray,
        music: FloatArray,
        ambient: FloatArray,
        gains: AudioMagicEraserGains
    ): FloatArray {
        val len = minOf(speech.size, music.size, ambient.size)
        if (len <= 0) return FloatArray(0)
        val gS = dbToLinearGain(gains.speechDb)
        val gM = dbToLinearGain(gains.musicDb)
        val gA = dbToLinearGain(gains.ambientDb)
        return FloatArray(len) { i ->
            val sum = speech[i] * gS + music[i] * gM + ambient[i] * gA
            softClipLimit(sum)
        }
    }

    fun formatGainLabel(db: Float): String =
        if (db <= -59.5f) "-∞" else String.format(Locale.US, "%+.1f", db)
}

object AudioMagicEraserRemuxPlan {

    /**
     * Builds lossless `-c:v copy` remux arguments when [isVideoSource] and
     * [videoParametersAreOriginal]; otherwise routes strictly to audio-only encoding.
     */
    fun buildFfmpegArgs(
        inputPath: String,
        mixedWavPath: String,
        outputPath: String,
        isVideoSource: Boolean,
        videoParametersAreOriginal: Boolean,
        outputCodec: AudioMagicEraserOutputCodec,
        audioBitrateKbps: Int = 192
    ): List<String> {
        val bitrate = "${audioBitrateKbps.coerceIn(64, 320)}k"
        return if (isVideoSource && videoParametersAreOriginal) {
            buildList {
                add("-y")
                add("-i"); add(inputPath)
                add("-i"); add(mixedWavPath)
                add("-map"); add("0:v:0")
                add("-map"); add("1:a:0")
                add("-c:v"); add("copy")
                add("-c:a"); add(outputCodec.ffmpegName)
                add("-b:a"); add(bitrate)
                add("-shortest")
                if (outputCodec == AudioMagicEraserOutputCodec.AAC) {
                    add("-movflags"); add("+faststart")
                }
                add(outputPath)
            }
        } else {
            buildList {
                add("-y")
                add("-i"); add(mixedWavPath)
                add("-vn")
                add("-c:a"); add(outputCodec.ffmpegName)
                add("-b:a"); add(bitrate)
                if (outputCodec == AudioMagicEraserOutputCodec.AAC) {
                    add("-movflags"); add("+faststart")
                }
                add(outputPath)
            }
        }
    }
}

/**
 * Runs `gtcrn-speech-denoiser` (`16 kHz`, 512 FFT / 256 hop) through [OnnxSessionPool] with
 * dynamic recurrent-cache discovery, falling back gracefully to pure-Kotlin Wiener spectral
 * subtraction when the model pack is not yet downloaded.
 */
object GtcrnSpeechDenoiser {

    const val SAMPLE_RATE_HZ = 16_000
    private const val N_FFT = 512
    private const val HOP = 256
    private const val BINS = N_FFT / 2 + 1

    suspend fun denoiseMono16k(
        input: FloatArray,
        modelRepository: LocalAiModelRepository,
        sessionPool: OnnxSessionPool
    ): Pair<FloatArray, Boolean> = withContext(Dispatchers.Default) {
        if (input.isEmpty()) return@withContext FloatArray(0) to false
        val resolved = runCatching {
            modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.SPEECH_DENOISING,
                perJobOverrideModelId = "gtcrn-speech-denoiser"
            )
        }.getOrNull()?.takeIf { it.spec.id == "gtcrn-speech-denoiser" && it.primaryFile.isFile }

        if (resolved != null) {
            val viaOnnx = runCatching {
                runGtcrnSession(resolved.primaryFile, input, sessionPool)
            }.getOrNull()
            if (viaOnnx != null && viaOnnx.size == input.size) {
                return@withContext viaOnnx to true
            }
        }
        spectralSubtractionFallback(input) to false
    }

    private suspend fun runGtcrnSession(
        modelFile: File,
        input: FloatArray,
        sessionPool: OnnxSessionPool
    ): FloatArray = sessionPool.withQueueLease("gtcrn_denoiser") {
        sessionPool.withSequentialInference("gtcrn_speech_denoise") {
            sessionPool.withResilientSession(modelFile, slot = OnnxSessionPool.SLOT_SECONDARY) { env, session, _ ->
                val window = FloatArray(N_FFT) { n -> sqrt(0.5 * (1.0 - cos(2.0 * PI * n / N_FFT))).toFloat() }
                val out = FloatArray(input.size)
                val norm = FloatArray(input.size)
                val re = FloatArray(N_FFT); val im = FloatArray(N_FFT)
                val cacheState = initZeroCaches(session)
                val specName = session.inputNames.firstOrNull { !it.contains("cache", ignoreCase = true) }
                    ?: session.inputNames.first()
                var pos = 0
                while (pos < input.size) {
                    currentCoroutineContext().ensureActive()
                    for (i in 0 until N_FFT) {
                        val s = if (pos + i < input.size) input[pos + i] else 0f
                        re[i] = s * window[i]; im[i] = 0f
                    }
                    fftInPlace(re, im, inverse = false)
                    val packed = FloatArray(BINS * 2)
                    for (k in 0 until BINS) { packed[k * 2] = re[k]; packed[k * 2 + 1] = im[k] }
                    val feeds = LinkedHashMap<String, OnnxTensor>()
                    val created = ArrayList<OnnxTensor>()
                    try {
                        val specShape = (session.inputInfo[specName]?.info as? TensorInfo)?.shape
                            ?.map { if (it <= 0L) 1L else it }?.toLongArray()
                            ?: longArrayOf(1L, BINS.toLong(), 1L, 2L)
                        val specTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(packed), specShape)
                        created += specTensor; feeds[specName] = specTensor
                        cacheState.forEach { (name, pair) ->
                            val ct = OnnxTensor.createTensor(env, FloatBuffer.wrap(pair.first), pair.second)
                            created += ct; feeds[name] = ct
                        }
                        session.run(feeds).use { res ->
                            val outSpec = res[0] as? OnnxTensor ?: return@use
                            val fb = outSpec.floatBuffer; fb.rewind()
                            val arr = FloatArray(min(fb.remaining(), BINS * 2)); fb.get(arr)
                            for (k in 0 until BINS) {
                                re[k] = arr.getOrElse(k * 2) { re[k] }
                                im[k] = arr.getOrElse(k * 2 + 1) { im[k] }
                                if (k in 1 until N_FFT / 2) { re[N_FFT - k] = re[k]; im[N_FFT - k] = -im[k] }
                            }
                            // Update recurrent caches for subsequent hops
                            for (i in 1 until res.size()) {
                                val outName = session.outputNames.elementAtOrNull(i) ?: continue
                                val matchingIn = cacheState.keys.firstOrNull {
                                    it.replace("_in", "", true) == outName.replace("_out", "", true)
                                } ?: continue
                                val ct = res[i].value as? OnnxTensor ?: continue
                                val cfb = ct.floatBuffer ?: continue; cfb.rewind()
                                val buf = cacheState[matchingIn]!!.first
                                cfb.get(buf, 0, min(buf.size, cfb.remaining()))
                            }
                        }
                    } finally {
                        created.forEach { runCatching { it.close() } }
                    }
                    fftInPlace(re, im, inverse = true)
                    for (i in 0 until N_FFT) {
                        val dst = pos + i
                        if (dst < out.size) {
                            val w = window[i]
                            out[dst] += re[i] * w; norm[dst] += w * w
                        }
                    }
                    pos += HOP
                }
                for (i in out.indices) {
                    val d = norm[i]
                    out[i] = if (d > 1e-4f) (out[i] / d).coerceIn(-1f, 1f) else input[i]
                }
                out
            }
        }
    }

    private fun initZeroCaches(session: OrtSession): LinkedHashMap<String, Pair<FloatArray, LongArray>> {
        val map = LinkedHashMap<String, Pair<FloatArray, LongArray>>()
        session.inputNames.filter { it.contains("cache", ignoreCase = true) }.forEach { name ->
            val shape = (session.inputInfo[name]?.info as? TensorInfo)?.shape
                ?.map { if (it <= 0L) 1L else it }?.toLongArray() ?: return@forEach
            val count = shape.fold(1L) { a, d -> a * d }.toInt().coerceIn(1, 200_000)
            map[name] = FloatArray(count) to shape
        }
        return map
    }

    /** Clean offline Wiener-style spectral-subtraction fallback when GTCRN isn't installed. */
    fun spectralSubtractionFallback(input: FloatArray): FloatArray {
        if (input.size < N_FFT) return input.copyOf()
        val window = FloatArray(N_FFT) { n -> (0.5 * (1.0 - cos(2.0 * PI * n / N_FFT))).toFloat() }
        val noiseFloor = FloatArray(BINS)
        val re = FloatArray(N_FFT); val im = FloatArray(N_FFT)
        val framesEst = min(8, (input.size - N_FFT) / HOP + 1)
        for (f in 0 until framesEst) {
            val base = f * HOP
            for (i in 0 until N_FFT) { re[i] = input[base + i] * window[i]; im[i] = 0f }
            fftInPlace(re, im, inverse = false)
            for (k in 0 until BINS) noiseFloor[k] += hypotSq(re[k], im[k]) / max(1, framesEst)
        }
        val out = FloatArray(input.size); val norm = FloatArray(input.size)
        var pos = 0
        while (pos < input.size) {
            for (i in 0 until N_FFT) { re[i] = (if (pos + i < input.size) input[pos + i] else 0f) * window[i]; im[i] = 0f }
            fftInPlace(re, im, inverse = false)
            for (k in 0 until BINS) {
                val pwr = hypotSq(re[k], im[k])
                val gain = ((pwr - noiseFloor[k] * 1.35f) / (pwr + 1e-6f)).coerceIn(0.08f, 1.0f)
                re[k] *= gain; im[k] *= gain
                if (k in 1 until N_FFT / 2) { re[N_FFT - k] = re[k]; im[N_FFT - k] = -im[k] }
            }
            fftInPlace(re, im, inverse = true)
            for (i in 0 until N_FFT) {
                val d = pos + i
                if (d < out.size) { out[d] += re[i] * window[i]; norm[d] += window[i] * window[i] }
            }
            pos += HOP
        }
        for (i in out.indices) out[i] = if (norm[i] > 1e-4f) (out[i] / norm[i]).coerceIn(-1f, 1f) else input[i]
        return out
    }

    private fun hypotSq(a: Float, b: Float): Float = a * a + b * b

    private fun fftInPlace(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        val sign = if (inverse) 2.0 * PI else -2.0 * PI
        while (len <= n) {
            val ang = sign / len
            val wLenR = cos(ang).toFloat(); val wLenI = sin(ang).toFloat()
            val half = len shr 1
            var i = 0
            while (i < n) {
                var wR = 1f; var wI = 0f
                for (k in 0 until half) {
                    val uR = re[i + k]; val uI = im[i + k]
                    val vR = re[i + k + half] * wR - im[i + k + half] * wI
                    val vI = re[i + k + half] * wI + im[i + k + half] * wR
                    re[i + k] = uR + vR; im[i + k] = uI + vI
                    re[i + k + half] = uR - vR; im[i + k + half] = uI - vI
                    val nwR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR; wR = nwR
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1f / n
            for (i in 0 until n) { re[i] *= invN; im[i] *= invN }
        }
    }
}

class AudioMagicEraserSession(
    val sourceUri: Uri,
    val displayName: String,
    val isVideoSource: Boolean,
    val sampleRateHz: Int,
    val workDir: File,
    val speechPcmFile: File,
    val musicPcmFile: File,
    val ambientPcmFile: File,
    val previewSpeech: FloatArray,
    val previewMusic: FloatArray,
    val previewAmbient: FloatArray,
    val usedGtcrn: Boolean,
    val usedStemSeparator: Boolean,
    val engineLabel: String
) : Closeable {
    override fun close() {
        runCatching { workDir.deleteRecursively() }
    }
}

/** Real-time `AudioTrack` preview player mixing the 3 bounded stems with atomic gain updates. */
class LiveStemPreviewPlayer(
    private val session: AudioMagicEraserSession
) : Closeable {
    private val playing = AtomicBoolean(false)
    private val liveGains = AtomicReference(AudioMagicEraserGains())
    private var thread: Thread? = null
    private var track: AudioTrack? = null

    fun updateGains(gains: AudioMagicEraserGains) { liveGains.set(gains) }

    fun start(onStopped: () -> Unit = {}) {
        if (!playing.compareAndSet(false, true)) return
        val sr = session.sampleRateHz
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(minBuf * 2)
            .build()
        track = audioTrack
        audioTrack.play()
        thread = Thread({
            try {
                val len = minOf(session.previewSpeech.size, session.previewMusic.size, session.previewAmbient.size)
                val chunk = 1024
                val sp = FloatArray(chunk); val mu = FloatArray(chunk); val am = FloatArray(chunk)
                val pcmOut = ShortArray(chunk)
                var pos = 0
                while (playing.get() && len > 0) {
                    val take = min(chunk, len - pos)
                    System.arraycopy(session.previewSpeech, pos, sp, 0, take)
                    System.arraycopy(session.previewMusic, pos, mu, 0, take)
                    System.arraycopy(session.previewAmbient, pos, am, 0, take)
                    val mixed = AudioMagicEraserMixer.mixStems(sp.copyOf(take), mu.copyOf(take), am.copyOf(take), liveGains.get())
                    for (i in 0 until take) pcmOut[i] = (mixed[i] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    audioTrack.write(pcmOut, 0, take)
                    pos += take
                    if (pos >= len) pos = 0
                }
            } finally {
                stop()
                onStopped()
            }
        }, "AudioMagicEraserPreview").apply { start() }
    }

    fun stop() {
        playing.set(false)
        runCatching { track?.pause(); track?.flush(); track?.release() }
        track = null
        thread = null
    }

    override fun close() = stop()
}

class AudioMagicEraserEngine(
    private val context: Context,
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool,
    private val exportDestinationManager: ExportDestinationManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry?
) {
    private val stemSeparator = OnnxAudioStemSeparator(modelRepository, sessionPool)

    suspend fun hasGtcrnModel(): Boolean = runCatching {
        modelRepository.resolveModelForCapability(LocalAiCapability.SPEECH_DENOISING, perJobOverrideModelId = "gtcrn-speech-denoiser")
            ?.spec?.id == "gtcrn-speech-denoiser"
    }.getOrDefault(false)

    suspend fun hasStemModel(): Boolean = runCatching {
        modelRepository.resolveModelForCapability(LocalAiCapability.AUDIO_STEM_SEPARATION) != null
    }.getOrDefault(false)

    suspend fun analyzeMedia(
        sourceUri: Uri,
        displayName: String,
        isVideoSource: Boolean,
        onStatusRes: (Int, Int) -> Unit = { _, _ -> }
    ): AudioMagicEraserSession = withContext(Dispatchers.IO) {
        val workDir = File(context.cacheDir, "magic_eraser_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            onStatusRes(R.string.audio_magic_eraser_status_extracting, 15)
            val inputPath = resolveFfmpegInput(sourceUri)
            val stereoPcm = File(workDir, "orig_stereo_44k.pcm")
            val exRc = FfmpegCancelableRunner.executeArguments(
                arrayOf("-y", "-i", inputPath, "-vn", "-ac", "2", "-ar", "44100", "-f", "s16le", "-acodec", "pcm_s16le", stereoPcm.absolutePath)
            ).returnCode
            if (!ReturnCode.isSuccess(exRc) || !stereoPcm.isFile || stereoPcm.length() == 0L) {
                throw IllegalStateException("Could not decode audio track.")
            }

            onStatusRes(R.string.audio_magic_eraser_status_separating, 40)
            var usedStems = false
            val monoOrig = readStereoAsMonoFloat(stereoPcm)
            val musicArr: FloatArray
            val vocalRawArr: FloatArray
            val stemRes = runCatching {
                stemSeparator.separatePcmFile(stereoPcm, File(workDir, "stems"))
            }.getOrNull()
            if (stemRes != null) {
                usedStems = true
                val vFile = stemRes.stemWavFiles[AudioStemKind.VOCALS]
                val iFile = stemRes.stemWavFiles[AudioStemKind.INSTRUMENTAL] ?: stemRes.stemWavFiles[AudioStemKind.OTHER]
                vocalRawArr = vFile?.let(::readWavAsMonoFloat) ?: monoOrig
                musicArr = iFile?.let(::readWavAsMonoFloat) ?: FloatArray(monoOrig.size)
            } else {
                // Lightweight mid/side fallback separating center-panned dialogue from wide music/ambience
                val (mid, side) = readMidSideMono(stereoPcm)
                vocalRawArr = mid
                musicArr = side
            }

            onStatusRes(R.string.audio_magic_eraser_status_denoising, 72)
            val vocal16k = resampleLinear(vocalRawArr, 44_100, GtcrnSpeechDenoiser.SAMPLE_RATE_HZ)
            val (speech16k, usedGtcrn) = GtcrnSpeechDenoiser.denoiseMono16k(vocal16k, modelRepository, sessionPool)
            val speech44k = resampleLinear(speech16k, GtcrnSpeechDenoiser.SAMPLE_RATE_HZ, 44_100)
            val len = minOf(monoOrig.size, musicArr.size, speech44k.size)
            val ambient44k = FloatArray(len) { i -> (monoOrig[i] - speech44k[i] - musicArr[i]).coerceIn(-1f, 1f) }
            val speechFinal = speech44k.copyOf(len)
            val musicFinal = musicArr.copyOf(len)

            val speechPcm = File(workDir, "speech.pcm").also { writeMonoPcm16(it, speechFinal) }
            val musicPcm = File(workDir, "music.pcm").also { writeMonoPcm16(it, musicFinal) }
            val ambientPcm = File(workDir, "ambient.pcm").also { writeMonoPcm16(it, ambient44k) }
            runCatching { stereoPcm.delete() }

            val prevLen = min(len, 44_100 * 15)
            val label = buildString {
                append(if (usedGtcrn) "GTCRN" else "Wiener")
                append(" + ")
                append(if (usedStems) stemRes?.engineLabel ?: "MDX-Net" else "Mid/Side")
            }
            onStatusRes(R.string.audio_magic_eraser_status_ready, 100)
            AudioMagicEraserSession(
                sourceUri, displayName, isVideoSource, 44_100, workDir,
                speechPcm, musicPcm, ambientPcm,
                speechFinal.copyOf(prevLen), musicFinal.copyOf(prevLen), ambient44k.copyOf(prevLen),
                usedGtcrn, usedStems, label
            )
        } catch (t: Throwable) {
            runCatching { workDir.deleteRecursively() }
            throw t
        }
    }

    suspend fun exportRemixed(
        session: AudioMagicEraserSession,
        gains: AudioMagicEraserGains,
        outputCodec: AudioMagicEraserOutputCodec,
        videoParametersAreOriginal: Boolean = true
    ): Uri = withContext(Dispatchers.IO) {
        val jobId = "magic_eraser_${UUID.randomUUID().toString().take(8)}"
        val title = "Audio Magic Eraser: ${session.displayName}"
        editConversionRegistry?.register(
            EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, state = EditConversionJobState.RUNNING, percent = 15),
            object : EditConversionJobActions {
                override fun pause() {}
                override fun resume() {}
                override fun cancel() {}
                override fun retry() {}
            }
        )
        val mixedWav = File(session.workDir, "mixed_out.wav")
        val ext = if (session.isVideoSource && videoParametersAreOriginal) outputCodec.videoExtension else outputCodec.audioExtension
        val mime = if (session.isVideoSource && videoParametersAreOriginal) outputCodec.videoMime else outputCodec.audioMime
        val remuxOut = File(session.workDir, "remux_out.$ext")
        try {
            val sp = readMonoPcm16(session.speechPcmFile)
            val mu = readMonoPcm16(session.musicPcmFile)
            val am = readMonoPcm16(session.ambientPcmFile)
            val mixed = AudioMagicEraserMixer.mixStems(sp, mu, am, gains)
            writeMonoWav(mixedWav, mixed, session.sampleRateHz)

            editConversionRegistry?.publish(EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, state = EditConversionJobState.RUNNING, percent = 65))
            val args = AudioMagicEraserRemuxPlan.buildFfmpegArgs(
                inputPath = resolveFfmpegInput(session.sourceUri),
                mixedWavPath = mixedWav.absolutePath,
                outputPath = remuxOut.absolutePath,
                isVideoSource = session.isVideoSource,
                videoParametersAreOriginal = videoParametersAreOriginal,
                outputCodec = outputCodec
            )
            val res = FfmpegCancelableRunner.executeArguments(args.toTypedArray())
            if (!ReturnCode.isSuccess(res.returnCode) || !remuxOut.isFile || remuxOut.length() == 0L) {
                throw IllegalStateException("FFmpeg remux failed.")
            }
            val stem = session.displayName.substringBeforeLast('.').ifBlank { "media" }
            val exported = exportDestinationManager.exportFile(
                sourceFile = remuxOut, extension = ext, mimeType = mime,
                filenameContext = ExportFilenameContext(originalName = session.displayName, tool = "audio_magic_eraser"),
                useDirectDisplayName = "${stem}_clean.$ext"
            )
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, activePath = exported.toString(), state = EditConversionJobState.COMPLETED, percent = 100)
            )
            exported
        } catch (t: Throwable) {
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, title, state = EditConversionJobState.FAILED, errorDetail = t.message)
            )
            throw t
        } finally {
            runCatching { mixedWav.delete() }
            runCatching { remuxOut.delete() }
        }
    }

    private fun resolveFfmpegInput(uri: Uri): String = when (uri.scheme) {
        "file" -> uri.path ?: uri.toString()
        "content" -> FFmpegKitConfig.getSafParameterForRead(context, uri)
            ?: throw IllegalStateException("Unable to open input stream.")
        else -> uri.toString()
    }

    private fun readStereoAsMonoFloat(file: File): FloatArray {
        val frames = (file.length() / 4L).toInt().coerceAtLeast(0)
        val out = FloatArray(frames)
        val bb = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) out[i] = ((bb.short + bb.short) * 0.5f) / 32768f
        return out
    }

    private fun readMidSideMono(file: File): Pair<FloatArray, FloatArray> {
        val frames = (file.length() / 4L).toInt().coerceAtLeast(0)
        val mid = FloatArray(frames); val side = FloatArray(frames)
        val bb = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val l = bb.short / 32768f; val r = bb.short / 32768f
            mid[i] = (l + r) * 0.5f; side[i] = (l - r) * 0.5f
        }
        return mid to side
    }

    private fun readWavAsMonoFloat(file: File): FloatArray {
        val bytes = file.readBytes()
        if (bytes.size <= 44) return FloatArray(0)
        val frames = (bytes.size - 44) / 4
        val bb = ByteBuffer.wrap(bytes, 44, frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(frames) { ((bb.short + bb.short) * 0.5f) / 32768f }
    }

    private fun readMonoPcm16(file: File): FloatArray {
        val bytes = file.readBytes()
        val count = bytes.size / 2
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count) { bb.short / 32768f }
    }

    private fun writeMonoPcm16(file: File, samples: FloatArray) {
        val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) buf.putShort((s.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
        FileOutputStream(file).use { it.write(buf.array()) }
    }

    private fun writeMonoWav(file: File, samples: FloatArray, sampleRateHz: Int) {
        val dataBytes = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
            putInt(36 + dataBytes)
            put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())
            put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
            putInt(16); putShort(1); putShort(1); putInt(sampleRateHz)
            putInt(sampleRateHz * 2); putShort(2); putShort(16)
            put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
            putInt(dataBytes)
        }
        FileOutputStream(file).use { out ->
            out.write(header.array())
            val buf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) buf.putShort((s.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
            out.write(buf.array())
        }
    }

    private fun resampleLinear(src: FloatArray, fromHz: Int, toHz: Int): FloatArray {
        if (src.isEmpty() || fromHz == toHz) return src
        val ratio = fromHz.toDouble() / toHz.toDouble()
        val outLen = max(1, (src.size / ratio).roundToInt())
        return FloatArray(outLen) { i ->
            val pos = (i * ratio).coerceIn(0.0, (src.size - 1).toDouble())
            val idx = pos.toInt(); val next = min(src.size - 1, idx + 1)
            val frac = (pos - idx).toFloat()
            src[idx] * (1f - frac) + src[next] * frac
        }
    }
}
