package com.danielsapps.suite1337.core.ai.speech

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

interface AudioPcmExtractor {
    suspend fun extractMono16kPcm(sourceUri: Uri, outputFile: File): Long
}

class FfmpegAudioPcmExtractor(
    private val context: Context
) : AudioPcmExtractor {

    override suspend fun extractMono16kPcm(sourceUri: Uri, outputFile: File): Long =
        withContext(Dispatchers.IO) {
            outputFile.parentFile?.mkdirs()
            val inputPath = when (sourceUri.scheme) {
                "file" -> sourceUri.path ?: sourceUri.toString()
                "content" -> FFmpegKitConfig.getSafParameterForRead(context, sourceUri)
                    ?: throw IllegalStateException("Unable to open audio stream for transcription.")
                else -> sourceUri.toString()
            }
            val cmd = listOf(
                "-y",
                "-i", inputPath,
                "-vn",
                "-ac", "1",
                "-ar", SpeechAudioPreprocessor.SAMPLE_RATE_HZ.toString(),
                "-f", "s16le",
                "-acodec", "pcm_s16le",
                outputFile.absolutePath
            )
            val session = try {
                FfmpegCancelableRunner.executeArguments(cmd.toTypedArray())
            } catch (ce: CancellationException) {
                runCatching { outputFile.delete() }
                throw ce
            }
            val rc = session.returnCode
            if (!ReturnCode.isSuccess(rc)) {
                runCatching { outputFile.delete() }
                if (ReturnCode.isCancel(rc)) {
                    throw CancellationException("Audio extraction cancelled")
                }
                throw IllegalStateException("Could not decode audio track for transcription.")
            }
            val samples = outputFile.length() / 2L
            (samples * 1000L) / SpeechAudioPreprocessor.SAMPLE_RATE_HZ.toLong()
        }
}

object SpeechAudioPreprocessor {
    const val SAMPLE_RATE_HZ = 16_000
    const val WHISPER_MAX_WINDOW_MS = 28_000L
    const val MOONSHINE_MAX_WINDOW_MS = 15_000L

    fun readPcm16MonoAsFloats(file: File, startSample: Int = 0, sampleCount: Int = Int.MAX_VALUE): FloatArray {
        val totalSamples = (file.length() / 2L).toInt().coerceAtLeast(0)
        val safeStart = startSample.coerceIn(0, totalSamples)
        val count = min(sampleCount, totalSamples - safeStart).coerceAtLeast(0)
        if (count == 0) return FloatArray(0)
        val bytes = ByteArray(count * 2)
        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(safeStart.toLong() * 2L)
            raf.readFully(bytes)
        }
        val out = FloatArray(count)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            out[i] = buf.short.toFloat() / 32768f
        }
        return out
    }

    /**
     * Wraps a mono 16 kHz `FloatArray` into a standard RIFF WAVE (`pcm_s16le`) byte array for
     * multipart upload to `/v1/audio/transcriptions` without requiring external encoders.
     */
    fun encodeWav16kMonoBytes(samples: FloatArray, sampleRateHz: Int = SAMPLE_RATE_HZ): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
        header.putInt(36 + dataBytes)
        header.put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())
        header.put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
        header.putInt(16) // PCM chunk size
        header.putShort(1) // AudioFormat = PCM
        header.putShort(1) // NumChannels = 1
        header.putInt(sampleRateHz)
        header.putInt(sampleRateHz * 2) // ByteRate
        header.putShort(2) // BlockAlign
        header.putShort(16) // BitsPerSample
        header.put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
        header.putInt(dataBytes)
        out.write(header.array())
        val pcmBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val v = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            pcmBuf.putShort(v)
        }
        out.write(pcmBuf.array())
        return out.toByteArray()
    }

    fun writeWavSliceFromPcmFile(pcmFile: File, startSample: Int, endSample: Int, targetWav: File): Long {
        val samples = readPcm16MonoAsFloats(pcmFile, startSample, endSample - startSample)
        targetWav.parentFile?.mkdirs()
        FileOutputStream(targetWav).use { it.write(encodeWav16kMonoBytes(samples)) }
        return targetWav.length()
    }
}

/**
 * Pure-Kotlin energy-based RMS dBFS silence detector (*Skip Silent Pauses*) splitting long audio
 * into timestamp-aligned active speech windows while skipping quiet gaps.
 */
object SilenceActivityDetector {

    fun detectSpeechWindows(
        samples: FloatArray,
        sampleRateHz: Int = SpeechAudioPreprocessor.SAMPLE_RATE_HZ,
        skipSilentPauses: Boolean = true,
        thresholdDbFs: Double = -38.0,
        frameMs: Int = 30,
        minSilenceGapMs: Int = 450,
        padMs: Int = 180,
        maxWindowMs: Long = SpeechAudioPreprocessor.WHISPER_MAX_WINDOW_MS
    ): List<SpeechSegmentWindow> {
        if (samples.isEmpty()) return emptyList()
        val maxWindowSamples = ((maxWindowMs * sampleRateHz) / 1000L).toInt().coerceAtLeast(sampleRateHz)
        if (!skipSilentPauses) {
            return splitRange(0, samples.size, maxWindowSamples, sampleRateHz)
        }

        val frameSamples = ((frameMs * sampleRateHz) / 1000).coerceAtLeast(160)
        val numFrames = (samples.size + frameSamples - 1) / frameSamples
        val active = BooleanArray(numFrames)
        for (f in 0 until numFrames) {
            val s0 = f * frameSamples
            val s1 = min(samples.size, s0 + frameSamples)
            var sumSq = 0.0
            for (i in s0 until s1) {
                val v = samples[i].toDouble()
                sumSq += v * v
            }
            val rms = sqrt(sumSq / max(1, s1 - s0))
            val db = if (rms <= 1e-8) -120.0 else 20.0 * log10(rms)
            active[f] = db >= thresholdDbFs
        }

        val bridgeFrames = (minSilenceGapMs / frameMs).coerceAtLeast(1)
        val padFrames = (padMs / frameMs).coerceAtLeast(0)

        // Collect contiguous active regions, bridging short intra-sentence pauses.
        val regions = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < numFrames) {
            if (!active[i]) {
                i++
                continue
            }
            val startF = i
            var lastActive = i
            var j = i + 1
            while (j < numFrames) {
                if (active[j]) {
                    lastActive = j
                } else if (j - lastActive > bridgeFrames) {
                    break
                }
                j++
            }
            val paddedStart = max(0, startF - padFrames) * frameSamples
            val paddedEnd = min(samples.size, (lastActive + 1 + padFrames) * frameSamples)
            if (regions.isNotEmpty() && paddedStart <= regions.last().second) {
                val prev = regions.removeAt(regions.lastIndex)
                regions += prev.first to max(prev.second, paddedEnd)
            } else {
                regions += paddedStart to paddedEnd
            }
            i = j
        }

        if (regions.isEmpty()) return emptyList()
        return regions.flatMap { (s0, s1) -> splitRange(s0, s1, maxWindowSamples, sampleRateHz) }
    }

    fun detectSpeechWindowsFromPcmFile(
        pcmFile: File,
        sampleRateHz: Int = SpeechAudioPreprocessor.SAMPLE_RATE_HZ,
        skipSilentPauses: Boolean = true,
        thresholdDbFs: Double = -38.0,
        maxWindowMs: Long = SpeechAudioPreprocessor.WHISPER_MAX_WINDOW_MS
    ): List<SpeechSegmentWindow> {
        val totalSamples = (pcmFile.length() / 2L).toInt().coerceAtLeast(0)
        if (totalSamples == 0) return emptyList()
        val maxWindowSamples = ((maxWindowMs * sampleRateHz) / 1000L).toInt().coerceAtLeast(sampleRateHz)
        if (!skipSilentPauses) {
            return splitRange(0, totalSamples, maxWindowSamples, sampleRateHz)
        }

        val frameMs = 30
        val frameSamples = ((frameMs * sampleRateHz) / 1000).coerceAtLeast(160)
        val chunkFrames = 1000
        val readBuf = ByteArray(frameSamples * chunkFrames * 2)
        val numFrames = (totalSamples + frameSamples - 1) / frameSamples
        val active = BooleanArray(numFrames)
        var globalFrame = 0

        pcmFile.inputStream().use { ins ->
            while (globalFrame < numFrames) {
                val n = ins.read(readBuf)
                if (n <= 0) break
                val sampleCount = n / 2
                val bb = ByteBuffer.wrap(readBuf, 0, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN)
                var offset = 0
                while (offset < sampleCount && globalFrame < numFrames) {
                    val take = min(frameSamples, sampleCount - offset)
                    var sumSq = 0.0
                    for (k in 0 until take) {
                        val s = bb.short.toDouble() / 32768.0
                        sumSq += s * s
                    }
                    val rms = sqrt(sumSq / max(1, take))
                    val db = if (rms <= 1e-8) -120.0 else 20.0 * log10(rms)
                    active[globalFrame] = db >= thresholdDbFs
                    globalFrame++
                    offset += take
                }
            }
        }

        val bridgeFrames = (450 / frameMs).coerceAtLeast(1)
        val padFrames = (180 / frameMs).coerceAtLeast(0)
        val regions = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < numFrames) {
            if (!active[i]) {
                i++
                continue
            }
            val startF = i
            var lastActive = i
            var j = i + 1
            while (j < numFrames) {
                if (active[j]) {
                    lastActive = j
                } else if (j - lastActive > bridgeFrames) {
                    break
                }
                j++
            }
            val s0 = max(0, startF - padFrames) * frameSamples
            val s1 = min(totalSamples, (lastActive + 1 + padFrames) * frameSamples)
            if (regions.isNotEmpty() && s0 <= regions.last().second) {
                val prev = regions.removeAt(regions.lastIndex)
                regions += prev.first to max(prev.second, s1)
            } else {
                regions += s0 to s1
            }
            i = j
        }

        if (regions.isEmpty()) return emptyList()
        return regions.flatMap { (s0, s1) -> splitRange(s0, s1, maxWindowSamples, sampleRateHz) }
    }

    private fun splitRange(
        startSample: Int,
        endSample: Int,
        maxWindowSamples: Int,
        sampleRateHz: Int
    ): List<SpeechSegmentWindow> {
        val out = ArrayList<SpeechSegmentWindow>()
        var cursor = startSample
        while (cursor < endSample) {
            val stop = min(endSample, cursor + maxWindowSamples)
            out += SpeechSegmentWindow(
                startSample = cursor,
                endSample = stop,
                startMs = (cursor.toLong() * 1000L) / sampleRateHz.toLong(),
                endMs = (stop.toLong() * 1000L) / sampleRateHz.toLong()
            )
            cursor = stop
        }
        return out
    }
}

/**
 * Pure-Kotlin Whisper log-mel spectrogram extractor producing `[1, 80, 3000]` FP32 features
 * (16 kHz sample rate, 400-sample Hann window, 160-sample hop, 80 Slaney mel bands).
 */
object WhisperMelSpectrogramExtractor {
    const val N_FFT = 400
    const val FFT_SIZE = 512
    const val HOP_LENGTH = 160
    const val N_MELS = 80
    const val N_FRAMES = 3000
    const val CHUNK_SAMPLES = N_FRAMES * HOP_LENGTH // 480,000 samples (30s)

    private val hannWindow: FloatArray by lazy {
        FloatArray(N_FFT) { n ->
            (0.5 * (1.0 - cos((2.0 * PI * n) / N_FFT))).toFloat()
        }
    }

    private val melFilterBank: Array<FloatArray> by lazy {
        buildMelFilterBank(
            sampleRate = SpeechAudioPreprocessor.SAMPLE_RATE_HZ,
            nFreqs = FFT_SIZE / 2 + 1,
            nMels = N_MELS
        )
    }

    fun extractLogMel(samples: FloatArray): FloatArray {
        val out = FloatArray(N_MELS * N_FRAMES)
        val padded = FloatArray(CHUNK_SAMPLES)
        val copyCount = min(samples.size, CHUNK_SAMPLES)
        if (copyCount > 0) {
            System.arraycopy(samples, 0, padded, 0, copyCount)
        }

        val re = DoubleArray(FFT_SIZE)
        val im = DoubleArray(FFT_SIZE)
        val power = FloatArray(FFT_SIZE / 2 + 1)
        val window = hannWindow
        val filters = melFilterBank
        var globalMax = Float.NEGATIVE_INFINITY

        for (frame in 0 until N_FRAMES) {
            val base = frame * HOP_LENGTH - N_FFT / 2
            for (k in 0 until FFT_SIZE) {
                if (k < N_FFT) {
                    val idx = base + k
                    val sample = if (idx in padded.indices) padded[idx] else 0f
                    re[k] = (sample * window[k]).toDouble()
                } else {
                    re[k] = 0.0
                }
                im[k] = 0.0
            }
            fftRadix2(re, im)
            val bins = FFT_SIZE / 2 + 1
            for (b in 0 until bins) {
                val r = re[b]
                val ii = im[b]
                power[b] = (r * r + ii * ii).toFloat()
            }
            for (m in 0 until N_MELS) {
                val row = filters[m]
                var sum = 0f
                for (b in 0 until bins) {
                    val w = row[b]
                    if (w != 0f) sum += w * power[b]
                }
                val logVal = log10(max(sum, 1e-10f))
                out[m * N_FRAMES + frame] = logVal
                if (logVal > globalMax) globalMax = logVal
            }
        }

        val floor = globalMax - 8.0f
        for (i in out.indices) {
            val clamped = max(out[i], floor)
            out[i] = (clamped + 4.0f) / 4.0f
        }
        return out
    }

    internal fun fftRadix2(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (Math.pow(10.0, mel / 2595.0) - 1.0)

    private fun buildMelFilterBank(sampleRate: Int, nFreqs: Int, nMels: Int): Array<FloatArray> {
        val melMin = hzToMel(0.0)
        val melMax = hzToMel(sampleRate / 2.0)
        val melPoints = DoubleArray(nMels + 2) { i -> melMin + (melMax - melMin) * i / (nMels + 1) }
        val hzPoints = DoubleArray(nMels + 2) { i -> melToHz(melPoints[i]) }
        val binFreqs = DoubleArray(nFreqs) { i -> (sampleRate.toDouble() / 2.0) * i / (nFreqs - 1) }
        return Array(nMels) { m ->
            val left = hzPoints[m]
            val center = hzPoints[m + 1]
            val right = hzPoints[m + 2]
            val norm = 2.0 / max(1e-6, right - left)
            FloatArray(nFreqs) { b ->
                val f = binFreqs[b]
                val v = when {
                    f <= left || f >= right -> 0.0
                    f <= center -> (f - left) / max(1e-6, center - left)
                    else -> (right - f) / max(1e-6, right - center)
                }
                (v * norm).toFloat()
            }
        }
    }
}
