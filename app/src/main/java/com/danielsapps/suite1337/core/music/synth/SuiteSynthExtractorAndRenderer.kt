package com.danielsapps.suite1337.core.music.synth

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

const val MIME_SUITE_SYNTH_PCM = "audio/x-suite1337-synth"
private const val TICK_DURATION_US = 20_000L // 20 ms
private const val TICK_FRAMES = 960 // 48000 Hz * 0.02s
private const val TICK_PCM_BYTES = TICK_FRAMES * 4 // stereo 16-bit

/**
 * In-memory module staging registry keyed by integer ID carried in each extractor track's
 * `initializationData` so Media3's [SuiteSynthExtractor] and [SuiteSynthAudioRenderer] hand off
 * module bytes cleanly without re-reading disk or bloating IPC buffers.
 */
object SynthModulePayloadRegistry {
    private val nextId = AtomicInteger(1)
    private val payloads = HashMap<Int, ByteArray>()

    @Synchronized
    fun register(bytes: ByteArray): Int {
        val id = nextId.getAndIncrement()
        payloads[id] = bytes
        // Bound map defensively if extractors are abandoned abnormally
        if (payloads.size > 8) {
            val oldest = payloads.keys.minOrNull()
            if (oldest != null && oldest != id) payloads.remove(oldest)
        }
        return id
    }

    @Synchronized
    fun get(id: Int): ByteArray? = payloads[id]

    @Synchronized
    fun remove(id: Int) {
        payloads.remove(id)
    }
}

/**
 * Custom Media3 [Extractor] recognizing tracker modules (`.mod`, `.xm`, `.s3m`, `.it`, `.mptm`, ...),
 * SMF MIDI/Karaoke (`.mid`, `.midi`, `.kar`), and `libgme` chiptunes (`.spc`, `.nsf`, `.nsfe`,
 * `.vgm`, `.vgz`, `.gbs`, `.hes`, `.ay`, `.kss`, `.sap`).
 */
@OptIn(UnstableApi::class)
class SuiteSynthExtractor(
    private val context: Context,
    private val soundFontPathProvider: () -> String? = { null }
) : Extractor {

    private var extractorOutput: ExtractorOutput? = null
    private var trackOutput: TrackOutput? = null
    private var moduleId: Int = -1
    private var durationUs: Long = 150_000_000L
    private var currentTickIndex: Long = 0L
    private var totalTicks: Long = 7_500L
    private var isInitialized: Boolean = false
    private val tickPayload = ByteArray(8)
    private val tickParsable = ParsableByteArray(tickPayload)

    override fun sniff(input: ExtractorInput): Boolean {
        val probeLen = 1084
        val buf = ByteArray(probeLen)
        var filled = 0
        while (filled < probeLen) {
            val read = runCatching { input.peek(buf, filled, probeLen - filled) }.getOrDefault(C.RESULT_END_OF_INPUT)
            if (read == C.RESULT_END_OF_INPUT || read <= 0) break
            filled += read
        }
        if (filled < 4) return false
        if (SuiteSynthNativeBridge.isStandardMediaContainerHeader(buf, filled)) return false
        return SuiteSynthNativeBridge.isLikelySynthHeader(buf, filled)
    }

    override fun init(output: ExtractorOutput) {
        extractorOutput = output
        trackOutput = output.track(0, C.TRACK_TYPE_AUDIO)
        output.endTracks()
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!isInitialized) {
            val out = trackOutput ?: return Extractor.RESULT_END_OF_INPUT
            val bytes = readAllModuleBytes(input) ?: return Extractor.RESULT_END_OF_INPUT
            val headerEngine = SuiteSynthNativeBridge.detectPreferredEngineFromHeader(bytes, minOf(bytes.size, 64))
            val fallbackSf = SuiteSynthNativeBridge.loadFallbackSoundFont(context)
            val probeSession = SuiteSynthNativeBridge.openSession(
                moduleBytes = bytes,
                preferredEngine = headerEngine,
                soundFontPath = soundFontPathProvider(),
                fallbackSoundFontBytes = fallbackSf
            ) ?: return Extractor.RESULT_END_OF_INPUT

            val probedDurMs = probeSession.use { it.durationMs.coerceAtLeast(1_000L) }
            durationUs = probedDurMs * 1_000L
            totalTicks = ((durationUs + TICK_DURATION_US - 1L) / TICK_DURATION_US).coerceAtLeast(1L)
            moduleId = SynthModulePayloadRegistry.register(bytes)

            val initBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(moduleId)
                .putInt(headerEngine)
                .array()

            out.format(
                Format.Builder()
                    .setSampleMimeType(MIME_SUITE_SYNTH_PCM)
                    .setChannelCount(2)
                    .setSampleRate(SuiteSynthNativeBridge.OUTPUT_SAMPLE_RATE_HZ)
                    .setPcmEncoding(C.ENCODING_PCM_16BIT)
                    .setInitializationData(listOf(initBuf))
                    .build()
            )
            extractorOutput?.seekMap(SuiteSynthSeekMap(durationUs))
            isInitialized = true
            return Extractor.RESULT_CONTINUE
        }

        if (currentTickIndex >= totalTicks) {
            return Extractor.RESULT_END_OF_INPUT
        }

        val out = trackOutput ?: return Extractor.RESULT_END_OF_INPUT
        val timeUs = currentTickIndex * TICK_DURATION_US
        ByteBuffer.wrap(tickPayload).order(ByteOrder.LITTLE_ENDIAN).putLong(timeUs)
        tickParsable.reset(tickPayload, tickPayload.size)
        out.sampleData(tickParsable, tickPayload.size)
        out.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, tickPayload.size, 0, null)
        currentTickIndex++
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        currentTickIndex = (timeUs.coerceAtLeast(0L) / TICK_DURATION_US)
    }

    override fun release() {
        if (moduleId >= 0) {
            SynthModulePayloadRegistry.remove(moduleId)
            moduleId = -1
        }
    }

    private fun readAllModuleBytes(input: ExtractorInput): ByteArray? {
        val baos = ByteArrayOutputStream(64 * 1024)
        val tmp = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(tmp, 0, tmp.size)
            if (read == C.RESULT_END_OF_INPUT) break
            if (read <= 0) continue
            total += read
            if (total > SuiteSynthNativeBridge.MAX_MODULE_BYTES) return null
            baos.write(tmp, 0, read)
        }
        return baos.toByteArray().takeIf { it.isNotEmpty() }
    }
}

@OptIn(UnstableApi::class)
class SuiteSynthSeekMap(
    private val durationUsValue: Long
) : SeekMap {
    override fun isSeekable(): Boolean = true
    override fun getDurationUs(): Long = durationUsValue
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val clamped = timeUs.coerceIn(0L, durationUsValue)
        return SeekMap.SeekPoints(SeekPoint(clamped, 0L))
    }
}

@OptIn(UnstableApi::class)
class SuiteSynthDecoderException(message: String, cause: Throwable? = null) : DecoderException(message, cause)

@OptIn(UnstableApi::class)
private class SynthOutputBufferPoolOwner {
    var decoder: SuiteNativeSynthDecoder? = null
    fun release(buffer: SimpleDecoderOutputBuffer) {
        decoder?.returnOutputBuffer(buffer) ?: buffer.clear()
    }
}

@OptIn(UnstableApi::class)
class SuiteNativeSynthDecoder private constructor(
    context: Context,
    format: Format,
    soundFontPathProvider: () -> String?,
    owner: SynthOutputBufferPoolOwner
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, SuiteSynthDecoderException>(
    Array(4) { DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL) },
    Array(4) { SimpleDecoderOutputBuffer { buf -> owner.release(buf) } }
) {
    constructor(
        context: Context,
        format: Format,
        soundFontPathProvider: () -> String?
    ) : this(context, format, soundFontPathProvider, SynthOutputBufferPoolOwner().also {})

    private val session: SuiteSynthNativeBridge.SynthNativeSession?
    private val scratchShorts = ShortArray(TICK_FRAMES * 2)
    private var lastRenderedTimeUs: Long = -TICK_DURATION_US

    init {
        owner.decoder = this
        val initData = format.initializationData.firstOrNull()
        val (moduleId, preferredEngine) = if (initData != null && initData.size >= 8) {
            val bb = ByteBuffer.wrap(initData).order(ByteOrder.LITTLE_ENDIAN)
            bb.int to bb.int
        } else {
            -1 to SuiteSynthNativeBridge.ENGINE_AUTO
        }
        val bytes = if (moduleId >= 0) SynthModulePayloadRegistry.get(moduleId) else null
        session = if (bytes != null) {
            SuiteSynthNativeBridge.openSession(
                moduleBytes = bytes,
                preferredEngine = preferredEngine,
                soundFontPath = soundFontPathProvider(),
                fallbackSoundFontBytes = SuiteSynthNativeBridge.loadFallbackSoundFont(context)
            )?.also { SynthPlaybackSessionController.bindSession(it) }
        } else null
        setInitialInputBufferSize(16)
    }

    internal fun returnOutputBuffer(buffer: SimpleDecoderOutputBuffer) {
        releaseOutputBuffer(buffer)
    }

    override fun getName(): String = "Suite1337NativeSynthDecoder"

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer { outputBuffer -> releaseOutputBuffer(outputBuffer) }

    override fun createUnexpectedDecodeException(error: Throwable): SuiteSynthDecoderException =
        SuiteSynthDecoderException("Native synth decoding error", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean
    ): SuiteSynthDecoderException? {
        val active = session ?: return SuiteSynthDecoderException("Native synth session unavailable.")
        val reqTimeUs = inputBuffer.timeUs.coerceAtLeast(0L)
        if (reset || kotlin.math.abs(reqTimeUs - (lastRenderedTimeUs + TICK_DURATION_US)) > TICK_DURATION_US * 3L) {
            active.seekMs(reqTimeUs / 1_000L)
        }
        val frames = active.renderPcm16(scratchShorts, TICK_FRAMES)
        if (frames <= 0) {
            outputBuffer.init(reqTimeUs, 0)
            outputBuffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
            return null
        }
        val byteLen = frames * 4
        val outBuf = outputBuffer.init(reqTimeUs, byteLen)
        outBuf.order(ByteOrder.LITTLE_ENDIAN)
        outBuf.asShortBuffer().put(scratchShorts, 0, frames * 2)
        outBuf.position(0)
        outBuf.limit(byteLen)
        lastRenderedTimeUs = reqTimeUs
        return null
    }

    override fun release() {
        super.release()
        session?.let {
            SynthPlaybackSessionController.unbindSession(it)
            it.close()
        }
    }
}

/**
 * Custom Media3 PCM [DecoderAudioRenderer] routing synthesized audio from **libopenmpt**,
 * **TinySoundFont** (`.sf2`/`.sf3`), and **libgme** directly through `1337 Suite`'s shared
 * `AudioSink` DSP chain (PEQ, `bs2b` crossfeed, balance/preamp, and zero-permission FFT!).
 */
@OptIn(UnstableApi::class)
class SuiteSynthAudioRenderer(
    private val context: Context,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
    private val soundFontPathProvider: () -> String? = { null }
) : DecoderAudioRenderer<SuiteNativeSynthDecoder>(eventHandler, eventListener, audioSink) {

    override fun getName(): String = "SuiteSynthAudioRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        if (format.sampleMimeType != MIME_SUITE_SYNTH_PCM) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        return if (SuiteSynthNativeBridge.ensureLoaded()) {
            C.FORMAT_HANDLED
        } else {
            C.FORMAT_UNSUPPORTED_SUBTYPE
        }
    }

    override fun createDecoder(
        format: Format,
        cryptoConfig: androidx.media3.decoder.CryptoConfig?
    ): SuiteNativeSynthDecoder = SuiteNativeSynthDecoder(
        context = context,
        format = format,
        soundFontPathProvider = soundFontPathProvider
    )

    override fun getOutputFormat(decoder: SuiteNativeSynthDecoder): Format =
        Format.Builder()
            .setSampleMimeType(androidx.media3.common.MimeTypes.AUDIO_RAW)
            .setChannelCount(2)
            .setSampleRate(SuiteSynthNativeBridge.OUTPUT_SAMPLE_RATE_HZ)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build()
}
