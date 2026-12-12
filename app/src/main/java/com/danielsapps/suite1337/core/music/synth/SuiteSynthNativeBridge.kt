package com.danielsapps.suite1337.core.music.synth

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class SynthChannelState(
    val index: Int,
    val name: String,
    val muted: Boolean = false
)

data class ActiveSynthModuleInfo(
    val engineName: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val activeSubSongIndex: Int,
    val subSongNames: List<String>,
    val channels: List<SynthChannelState>,
    val soundFontName: String? = null
)

/**
 * JNI wrapper around 16 KB page-aligned `libsuite1337_synth.so` bundling:
 * - **libopenmpt 0.7.13** (`.mod`, `.xm`, `.s3m`, `.it`, `.mptm`, `.med`, `.669`, `.mtm`, `.okt`, `.far`, `.umx`)
 * - **TinySoundFont + TinyMidiLoader + stb_vorbis** (`.mid`, `.midi`, `.kar` with `.sf2`/`.sf3`)
 * - **libgme 0.6.4** (`.spc`, `.nsf`, `.nsfe`, `.vgm`, `.vgz`, `.gbs`, `.hes`, `.ay`, `.kss`, `.sap`)
 */
object SuiteSynthNativeBridge {
    const val OUTPUT_SAMPLE_RATE_HZ = 48_000
    const val ENGINE_AUTO = 0
    const val ENGINE_OPENMPT = 1
    const val ENGINE_TINYSOUNDFONT = 2
    const val ENGINE_GME = 3

    private val loadAttempted = AtomicBoolean(false)

    @Volatile
    var isAvailable: Boolean = false
        private set

    fun ensureLoaded(): Boolean {
        if (loadAttempted.compareAndSet(false, true)) {
            isAvailable = runCatching {
                System.loadLibrary("suite1337_synth")
                true
            }.getOrDefault(false)
        }
        return isAvailable
    }

    fun openSession(
        moduleBytes: ByteArray,
        preferredEngine: Int = ENGINE_AUTO,
        soundFontPath: String? = null,
        fallbackSoundFontBytes: ByteArray? = null
    ): SynthNativeSession? {
        if (!ensureLoaded() || moduleBytes.isEmpty()) return null
        val sfArg = soundFontPath?.takeIf { it.isNotBlank() && File(it).isFile }
        val handle = runCatching {
            nativeOpen(moduleBytes, preferredEngine, sfArg, fallbackSoundFontBytes)
        }.getOrDefault(0L)
        return if (handle != 0L) {
            SynthNativeSession(handle = handle, soundFontName = sfArg?.let { File(it).name })
        } else {
            null
        }
    }

    fun renderFileToWav(
        context: Context,
        inputFile: File,
        outputWavFile: File,
        soundFontPath: String? = null,
        preferredEngine: Int = ENGINE_AUTO
    ): Boolean {
        if (!inputFile.isFile || inputFile.length() <= 0L || inputFile.length() > MAX_MODULE_BYTES) {
            return false
        }
        val bytes = runCatching { inputFile.readBytes() }.getOrNull() ?: return false
        val fallbackSf = loadFallbackSoundFont(context)
        val session = openSession(bytes, preferredEngine, soundFontPath, fallbackSf) ?: return false
        return session.use { s ->
            val maxFrames = (OUTPUT_SAMPLE_RATE_HZ * 600L).toInt() // Safety cap: 10 minutes
            val blockFrames = 2048
            val pcmShorts = ShortArray(blockFrames * 2)
            val byteBuf = ByteBuffer.allocate(blockFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
            var totalDataBytes = 0L
            try {
                FileOutputStream(outputWavFile).use { out ->
                    // Placeholder 44-byte RIFF WAV header
                    out.write(ByteArray(44))
                    var framesWritten = 0
                    while (framesWritten < maxFrames) {
                        val rendered = s.renderPcm16(pcmShorts, blockFrames)
                        if (rendered <= 0) break
                        byteBuf.clear()
                        byteBuf.asShortBuffer().put(pcmShorts, 0, rendered * 2)
                        val bytesToWrite = rendered * 4
                        out.write(byteBuf.array(), 0, bytesToWrite)
                        totalDataBytes += bytesToWrite
                        framesWritten += rendered
                    }
                }
                if (totalDataBytes <= 0L) {
                    outputWavFile.delete()
                    return@use false
                }
                java.io.RandomAccessFile(outputWavFile, "rw").use { raf ->
                    raf.seek(0)
                    val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                        put("RIFF".toByteArray(Charsets.US_ASCII))
                        putInt((36L + totalDataBytes).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                        put("WAVE".toByteArray(Charsets.US_ASCII))
                        put("fmt ".toByteArray(Charsets.US_ASCII))
                        putInt(16)
                        putShort(1) // PCM
                        putShort(2) // Stereo
                        putInt(OUTPUT_SAMPLE_RATE_HZ)
                        putInt(OUTPUT_SAMPLE_RATE_HZ * 4)
                        putShort(4)
                        putShort(16)
                        put("data".toByteArray(Charsets.US_ASCII))
                        putInt(totalDataBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    }
                    raf.write(hdr.array())
                }
                true
            } catch (_: Throwable) {
                runCatching { outputWavFile.delete() }
                false
            }
        }
    }

    @Volatile
    private var cachedFallbackSf2: ByteArray? = null

    fun loadFallbackSoundFont(context: Context): ByteArray? {
        cachedFallbackSf2?.let { return it }
        val loaded = runCatching {
            context.assets.open("soundfonts/gm_micro_fallback.sf2").use { it.readBytes() }
        }.getOrNull()
        if (loaded != null && loaded.size > 64) {
            cachedFallbackSf2 = loaded
        }
        return loaded
    }

    fun isStandardMediaContainerHeader(header: ByteArray, length: Int): Boolean {
        if (length < 4) return false
        // ID3v2 (MP3), FLAC, Ogg/Opus/Vorbis, Matroska/WebM EBML
        if (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) return true
        if (header[0] == 'f'.code.toByte() && header[1] == 'L'.code.toByte() &&
            header[2] == 'a'.code.toByte() && header[3] == 'C'.code.toByte()
        ) return true
        if (header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
            header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte()
        ) return true
        if (header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()
        ) return true
        // ISO BMFF / MP4 / M4B / M4A ("ftyp" at offset 4..7)
        if (length >= 8 &&
            header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
        ) return true
        // RIFF WAVE (distinct from RIFF RMID)
        if (length >= 12 &&
            header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'W'.code.toByte() && header[9] == 'A'.code.toByte() &&
            header[10] == 'V'.code.toByte() && header[11] == 'E'.code.toByte()
        ) return true
        return false
    }

    fun detectPreferredEngineFromHeader(header: ByteArray, length: Int): Int {
        if (length < 4 || isStandardMediaContainerHeader(header, length)) return ENGINE_AUTO
        // SMF MIDI ("MThd") or RMID ("RIFF....RMID")
        if (header[0] == 'M'.code.toByte() && header[1] == 'T'.code.toByte() &&
            header[2] == 'h'.code.toByte() && header[3] == 'd'.code.toByte()
        ) return ENGINE_TINYSOUNDFONT
        if (length >= 12 &&
            header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
            header[8] == 'R'.code.toByte() && header[9] == 'M'.code.toByte() &&
            header[10] == 'I'.code.toByte() && header[11] == 'D'.code.toByte()
        ) return ENGINE_TINYSOUNDFONT

        val ascii = String(header, 0, minOf(length, 32), Charsets.US_ASCII)
        // libgme formats
        if (ascii.startsWith("SNES-SPC700") ||
            ascii.startsWith("NESM") ||
            ascii.startsWith("NSFE") ||
            ascii.startsWith("Vgm ") ||
            ascii.startsWith("GBS") ||
            ascii.startsWith("HESM") ||
            ascii.startsWith("ZXAYEMUL") ||
            ascii.startsWith("KSCC") ||
            ascii.startsWith("KSSX") ||
            ascii.startsWith("SAP") ||
            (header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte())
        ) return ENGINE_GME

        // libopenmpt tracker modules
        if (ascii.startsWith("Extended Module:") ||
            ascii.startsWith("IMPM") ||
            ascii.startsWith("OKT") ||
            ascii.startsWith("MTM") ||
            ascii.startsWith("MMD") ||
            ascii.startsWith("FAR")
        ) return ENGINE_OPENMPT
        if (length >= 48) {
            val s3m = String(header, 44, 4, Charsets.US_ASCII)
            if (s3m == "SCRM") return ENGINE_OPENMPT
        }
        return ENGINE_AUTO
    }

    fun isLikelySynthHeader(header: ByteArray, length: Int): Boolean {
        if (length < 4 || isStandardMediaContainerHeader(header, length)) return false
        if (header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte()) {
            // Confirm gzip payload is a .vgz Sega Genesis/Arcade stream ("Vgm ") to avoid matching .svgz
            return runCatching {
                java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(header, 0, length)).use { gz ->
                    val magic = ByteArray(4)
                    var readTotal = 0
                    while (readTotal < 4) {
                        val n = gz.read(magic, readTotal, 4 - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                    readTotal == 4 && String(magic, Charsets.US_ASCII) == "Vgm "
                }
            }.getOrDefault(false)
        }
        if (detectPreferredEngineFromHeader(header, length) != ENGINE_AUTO) {
            return true
        }
        // Check ProTracker / SoundTracker 4-char signature at offset 1080 if caller probed >= 1084 bytes
        if (length >= 1084) {
            val sig = String(header, 1080, 4, Charsets.US_ASCII)
            if (sig in setOf("M.K.", "M!K!", "FLT4", "FLT8", "4CHN", "6CHN", "8CHN", "CD81")) {
                return true
            }
        }
        return false
    }

    fun isLikelySynthExtension(ext: String?): Boolean {
        val clean = ext?.trim()?.trimStart('.')?.lowercase(Locale.US).orEmpty()
        return clean in com.danielsapps.suite1337.core.media.MediaFormatRegistry.TRACKER_EXTENSIONS ||
            clean in com.danielsapps.suite1337.core.media.MediaFormatRegistry.CHIPTUNE_EXTENSIONS ||
            clean in setOf("mid", "midi", "kar")
    }

    const val MAX_MODULE_BYTES = 64L * 1024L * 1024L

    @JvmStatic
    private external fun nativeOpen(
        moduleBytes: ByteArray,
        preferredEngine: Int,
        soundFontPath: String?,
        fallbackSoundFontBytes: ByteArray?
    ): Long

    @JvmStatic
    private external fun nativeClose(handle: Long)

    @JvmStatic
    private external fun nativeGetEngineName(handle: Long): String

    @JvmStatic
    private external fun nativeGetDurationMs(handle: Long): Long

    @JvmStatic
    private external fun nativeGetSubSongCount(handle: Long): Int

    @JvmStatic
    private external fun nativeGetSubSongName(handle: Long, index: Int): String

    @JvmStatic
    private external fun nativeSelectSubSong(handle: Long, index: Int): Boolean

    @JvmStatic
    private external fun nativeGetChannelCount(handle: Long): Int

    @JvmStatic
    private external fun nativeGetChannelName(handle: Long, index: Int): String

    @JvmStatic
    private external fun nativeSetChannelMuted(handle: Long, index: Int, muted: Boolean): Boolean

    @JvmStatic
    private external fun nativeSeekMs(handle: Long, positionMs: Long): Boolean

    @JvmStatic
    private external fun nativeRenderPcm16(handle: Long, outStereoBuffer: ShortArray, maxFrames: Int): Int

    @JvmStatic
    private external fun nativeGetTitle(handle: Long): String

    @JvmStatic
    private external fun nativeGetArtist(handle: Long): String

    class SynthNativeSession internal constructor(
        private var handle: Long,
        private val soundFontName: String?
    ) : Closeable {
        private val closed = AtomicBoolean(false)

        val engineName: String get() = if (closed.get() || handle == 0L) "" else nativeGetEngineName(handle)
        val durationMs: Long get() = if (closed.get() || handle == 0L) 0L else nativeGetDurationMs(handle)
        val title: String get() = if (closed.get() || handle == 0L) "" else nativeGetTitle(handle)
        val artist: String get() = if (closed.get() || handle == 0L) "" else nativeGetArtist(handle)

        fun readModuleInfo(activeSubSong: Int = 0, mutedIndices: Set<Int> = emptySet()): ActiveSynthModuleInfo {
            if (closed.get() || handle == 0L) {
                return ActiveSynthModuleInfo("", "", "", 0L, 0, emptyList(), emptyList(), soundFontName)
            }
            val subCount = nativeGetSubSongCount(handle).coerceAtLeast(1)
            val subNames = List(subCount) { idx -> nativeGetSubSongName(handle, idx) }
            val chCount = nativeGetChannelCount(handle).coerceIn(0, 128)
            val channels = List(chCount) { idx ->
                SynthChannelState(
                    index = idx,
                    name = nativeGetChannelName(handle, idx),
                    muted = idx in mutedIndices
                )
            }
            return ActiveSynthModuleInfo(
                engineName = nativeGetEngineName(handle),
                title = nativeGetTitle(handle),
                artist = nativeGetArtist(handle),
                durationMs = nativeGetDurationMs(handle),
                activeSubSongIndex = activeSubSong.coerceIn(0, subCount - 1),
                subSongNames = subNames,
                channels = channels,
                soundFontName = soundFontName
            )
        }

        fun selectSubSong(index: Int): Boolean =
            if (closed.get() || handle == 0L) false else nativeSelectSubSong(handle, index)

        fun setChannelMuted(index: Int, muted: Boolean): Boolean =
            if (closed.get() || handle == 0L) false else nativeSetChannelMuted(handle, index, muted)

        fun seekMs(positionMs: Long): Boolean =
            if (closed.get() || handle == 0L) false else nativeSeekMs(handle, positionMs)

        fun renderPcm16(outStereo: ShortArray, maxFrames: Int): Int =
            if (closed.get() || handle == 0L) 0 else nativeRenderPcm16(handle, outStereo, maxFrames)

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                val h = handle
                handle = 0L
                if (h != 0L) nativeClose(h)
            }
        }
    }
}

/**
 * Shared live session controller allowing `MusicEqualizerPanel` / Now Playing sheets to switch
 * sub-songs and toggle per-channel mutes in real time while Media3's [SuiteSynthAudioRenderer]
 * streams PCM straight through PEQ, `bs2b` crossfeed, and `TeeAudioProcessor` FFT.
 */
object SynthPlaybackSessionController {
    private val activeSessionRef = AtomicReference<SuiteSynthNativeBridge.SynthNativeSession?>(null)
    private val mutedChannels = LinkedHashSet<Int>()

    @Volatile
    private var activeSubSongIndex: Int = 0

    private val _activeModule = MutableStateFlow<ActiveSynthModuleInfo?>(null)
    val activeModule: StateFlow<ActiveSynthModuleInfo?> = _activeModule.asStateFlow()

    @Synchronized
    fun bindSession(session: SuiteSynthNativeBridge.SynthNativeSession) {
        activeSessionRef.set(session)
        mutedChannels.clear()
        activeSubSongIndex = 0
        _activeModule.value = session.readModuleInfo(activeSubSongIndex, mutedChannels)
    }

    @Synchronized
    fun unbindSession(session: SuiteSynthNativeBridge.SynthNativeSession) {
        if (activeSessionRef.compareAndSet(session, null)) {
            mutedChannels.clear()
            activeSubSongIndex = 0
            _activeModule.value = null
        }
    }

    @Synchronized
    fun selectSubSong(index: Int) {
        val s = activeSessionRef.get() ?: return
        if (s.selectSubSong(index)) {
            activeSubSongIndex = index
            _activeModule.value = s.readModuleInfo(activeSubSongIndex, mutedChannels)
        }
    }

    @Synchronized
    fun setChannelMuted(channelIndex: Int, muted: Boolean) {
        val s = activeSessionRef.get() ?: return
        if (s.setChannelMuted(channelIndex, muted)) {
            if (muted) mutedChannels.add(channelIndex) else mutedChannels.remove(channelIndex)
            _activeModule.value = s.readModuleInfo(activeSubSongIndex, mutedChannels)
        }
    }

    @Synchronized
    fun resetAllChannelMutes() {
        val s = activeSessionRef.get() ?: return
        for (ch in mutedChannels.toList()) {
            s.setChannelMuted(ch, false)
        }
        mutedChannels.clear()
        _activeModule.value = s.readModuleInfo(activeSubSongIndex, mutedChannels)
    }
}
