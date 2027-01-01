package com.danielsapps.suite1337.core.ai.stems

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tanh

data class StemChannelStrip(
    val kind: AudioStemKind,
    val gain: Float = 1.0f,
    val muted: Boolean = false,
    val solo: Boolean = false
)

/**
 * Pure-JVM Mute/Solo gain resolver and sample-synchronous stereo PCM mixer with soft clipping.
 */
object FourStemMixMath {
    val MIXER_ORDER = listOf(
        AudioStemKind.VOCALS,
        AudioStemKind.DRUMS,
        AudioStemKind.BASS,
        AudioStemKind.OTHER
    )

    fun resolveEffectiveGains(strips: List<StemChannelStrip>): Map<AudioStemKind, Float> {
        val anySolo = strips.any { it.solo }
        return strips.associate { strip ->
            val effective = when {
                anySolo && !strip.solo -> 0f
                strip.muted -> 0f
                else -> strip.gain.coerceIn(0f, 2f)
            }
            strip.kind to effective
        }
    }

    fun mixStereoInterleaved(
        stems: List<Pair<ShortArray, Float>>,
        out: ShortArray,
        sampleCount: Int
    ) {
        val limit = min(sampleCount, out.size)
        for (i in 0 until limit) {
            var sum = 0.0
            for ((pcm, gain) in stems) {
                if (gain > 0f && i < pcm.size) {
                    sum += (pcm[i] / 32768.0) * gain
                }
            }
            val limited = if (sum > 0.95 || sum < -0.95) tanh(sum) else sum
            out[i] = (limited * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }
}

/**
 * Sample-synchronized 4-stem `AudioTrack` preview player supporting live Mute/Solo/Fader mixing,
 * seek, real-time A–B practice loop, and `positionMs` emissions for `.lrc` scrolling.
 */
class FourStemSyncPreviewPlayer(
    private val stemWavFiles: Map<AudioStemKind, File>,
    private val sampleRateHz: Int = 44_100
) : Closeable {
    private val playing = AtomicBoolean(false)
    private val gainsRef = AtomicReference<Map<AudioStemKind, Float>>(
        FourStemMixMath.MIXER_ORDER.associateWith { 1f }
    )
    private val loopStartMsRef = AtomicLong(-1L)
    private val loopEndMsRef = AtomicLong(-1L)
    private val pendingSeekMsRef = AtomicLong(-1L)
    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private var track: AudioTrack? = null
    private var renderThread: Thread? = null

    private val loadedPcms: Map<AudioStemKind, ShortArray> by lazy {
        stemWavFiles.mapNotNull { (kind, file) ->
            readWavPcm16(file)?.let { kind to it }
        }.toMap()
    }

    val durationMs: Long
        get() {
            val maxSamples = loadedPcms.values.maxOfOrNull { it.size } ?: 0
            return ((maxSamples / 2L) * 1000L) / sampleRateHz.coerceAtLeast(1)
        }

    fun updateStrips(strips: List<StemChannelStrip>) {
        gainsRef.set(FourStemMixMath.resolveEffectiveGains(strips))
    }

    fun setAbLoop(startMs: Long?, endMs: Long?) {
        loopStartMsRef.set(startMs?.coerceAtLeast(0L) ?: -1L)
        loopEndMsRef.set(endMs?.coerceAtLeast(0L) ?: -1L)
    }

    fun seekTo(ms: Long) {
        pendingSeekMsRef.set(ms.coerceIn(0L, durationMs.coerceAtLeast(0L)))
        _positionMs.value = ms.coerceIn(0L, durationMs.coerceAtLeast(0L))
    }

    fun play() {
        if (!playing.compareAndSet(false, true)) return
        val maxSamples = loadedPcms.values.maxOfOrNull { it.size } ?: run {
            playing.set(false)
            return
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)
        val audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .build()
        track = audioTrack
        audioTrack.play()
        _isPlaying.value = true

        renderThread = Thread({
            val chunkSamples = 2048 * 2 // stereo interleaved
            val mixOut = ShortArray(chunkSamples)
            val sliceBufs = loadedPcms.keys.associateWith { ShortArray(chunkSamples) }
            var samplePos = ((_positionMs.value * sampleRateHz) / 1000L * 2L).toInt()
                .coerceIn(0, (maxSamples - 2).coerceAtLeast(0))
            try {
                while (playing.get()) {
                    val seekTarget = pendingSeekMsRef.getAndSet(-1L)
                    if (seekTarget >= 0L) {
                        samplePos = ((seekTarget * sampleRateHz) / 1000L * 2L).toInt()
                            .coerceIn(0, (maxSamples - 2).coerceAtLeast(0))
                    }
                    val loopA = loopStartMsRef.get()
                    val loopB = loopEndMsRef.get()
                    if (loopA >= 0L && loopB > loopA + 200L) {
                        val loopBSamp = ((loopB * sampleRateHz) / 1000L * 2L).toInt()
                        if (samplePos >= loopBSamp) {
                            samplePos = ((loopA * sampleRateHz) / 1000L * 2L).toInt()
                                .coerceIn(0, (maxSamples - 2).coerceAtLeast(0))
                        }
                    }
                    val take = min(chunkSamples, maxSamples - samplePos)
                    if (take <= 0) {
                        samplePos = 0
                        continue
                    }
                    val gains = gainsRef.get()
                    val activePairs = ArrayList<Pair<ShortArray, Float>>(loadedPcms.size)
                    for ((kind, full) in loadedPcms) {
                        val buf = sliceBufs[kind] ?: continue
                        val copyLen = min(take, (full.size - samplePos).coerceAtLeast(0))
                        if (copyLen > 0) System.arraycopy(full, samplePos, buf, 0, copyLen)
                        if (copyLen < take) buf.fill(0, copyLen, take)
                        activePairs += buf to (gains[kind] ?: 0f)
                    }
                    FourStemMixMath.mixStereoInterleaved(activePairs, mixOut, take)
                    audioTrack.write(mixOut, 0, take)
                    samplePos += take
                    _positionMs.value = ((samplePos / 2L) * 1000L) / sampleRateHz.coerceAtLeast(1)
                }
            } finally {
                pause()
            }
        }, "FourStemSyncPreview").apply { start() }
    }

    fun pause() {
        playing.set(false)
        _isPlaying.value = false
        runCatching { track?.pause(); track?.flush(); track?.release() }
        track = null
        renderThread = null
    }

    override fun close() {
        pause()
    }

    private fun readWavPcm16(file: File): ShortArray? {
        if (!file.isFile || file.length() <= 44L) return null
        return runCatching {
            val bytes = file.readBytes()
            val sampleCount = (bytes.size - 44) / 2
            val out = ShortArray(sampleCount)
            ByteBuffer.wrap(bytes, 44, sampleCount * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
            out
        }.getOrNull()
    }
}

object FourStemMixdownExporter {
    suspend fun exportMixdown(
        context: Context,
        stemWavFiles: Map<AudioStemKind, File>,
        strips: List<StemChannelStrip>,
        displayName: String,
        outputExt: String = "m4a",
        exportDestinationManager: ExportDestinationManager,
        editConversionRegistry: UnifiedEditConversionRegistry?
    ): Uri = withContext(Dispatchers.IO) {
        val gains = FourStemMixMath.resolveEffectiveGains(strips)
        val activeInputs = stemWavFiles.entries.filter { (k, f) -> f.isFile && (gains[k] ?: 0f) > 0.005f }
        if (activeInputs.isEmpty()) throw IOException("All stems are muted; enable at least one stem.")

        val jobId = "stem_mix_${UUID.randomUUID()}"
        val base = displayName.substringBeforeLast('.').ifBlank { "karaoke_mix" }
        editConversionRegistry?.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = "4-Stem Mixdown: $base.$outputExt",
                state = EditConversionJobState.RUNNING,
                percent = 20
            )
        )
        val outFile = File(context.cacheDir, "stem_mix_${System.nanoTime()}.$outputExt")
        try {
            val args = mutableListOf("-y")
            val filterParts = mutableListOf<String>()
            val mixLabels = mutableListOf<String>()
            activeInputs.forEachIndexed { idx, (kind, file) ->
                args += listOf("-i", file.absolutePath)
                val vol = String.format(Locale.US, "%.3f", gains[kind] ?: 1f)
                filterParts += "[$idx:a]volume=$vol[s$idx]"
                mixLabels += "[s$idx]"
            }
            if (mixLabels.size == 1) {
                args += listOf("-filter_complex", "${filterParts.first()};${mixLabels.first()}alimiter=limit=0.95[aout]", "-map", "[aout]")
            } else {
                filterParts += "${mixLabels.joinToString("")}amix=inputs=${mixLabels.size}:duration=longest:dropout_transition=0:normalize=0,alimiter=limit=0.95[aout]"
                args += listOf("-filter_complex", filterParts.joinToString(";"), "-map", "[aout]")
            }
            when (outputExt.lowercase(Locale.US)) {
                "flac" -> args += listOf("-c:a", "flac")
                "wav" -> args += listOf("-c:a", "pcm_s16le")
                else -> args += listOf("-c:a", "aac", "-b:a", "256k", "-movflags", "+faststart")
            }
            args += outFile.absolutePath
            val session = FfmpegCancelableRunner.executeArguments(args.toTypedArray())
            if (!ReturnCode.isSuccess(session.returnCode) || !outFile.isFile || outFile.length() == 0L) {
                throw IOException(session.failStackTrace ?: "4-stem mixdown failed.")
            }
            val mime = when (outputExt.lowercase(Locale.US)) {
                "flac" -> "audio/flac"
                "wav" -> "audio/wav"
                else -> "audio/mp4"
            }
            val saved = exportDestinationManager.exportFile(
                sourceFile = outFile,
                extension = outputExt,
                mimeType = mime,
                filenameContext = ExportFilenameContext(originalName = "${base}_mix.$outputExt", tool = "stem_mix")
            )
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "4-Stem Mixdown: $base.$outputExt",
                    state = EditConversionJobState.COMPLETED,
                    percent = 100
                )
            )
            saved
        } catch (t: Throwable) {
            editConversionRegistry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                    rootLabel = "4-Stem Mixdown: $base.$outputExt",
                    state = EditConversionJobState.FAILED,
                    errorDetail = t.message
                )
            )
            throw t
        } finally {
            runCatching { outFile.delete() }
        }
    }
}
