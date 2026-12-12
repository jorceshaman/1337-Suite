package com.danielsapps.suite1337.core.media

import com.danielsapps.suite1337.core.security.Hashing
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.gallery.AllFilesAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.interfaces.IMedia
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stream-aware unified inspector combining:
 * 1. Fast Android `MediaInspector` baseline (SAF metadata, size, EXIF/image bounds).
 * 2. `FFprobeKit.getMediaInformation(...)` for complete stream-level discovery across MKV,
 *    WebM, MOV, AVI, TS, FLAC, Opus, AC-3/DTS/TrueHD, 10-bit HDR pixel/transfer metadata,
 *    `attached_pic` cover art disambiguation, and subtitle tracks (SRT, ASS/SSA, PGS, VobSub).
 * 3. `LibVLC` parse fallback for Keygen Tracker modules (`.xm`, `.it`, `.s3m`, `.mod`, etc.)
 *    and MIDI (`.mid`, `.midi`) duration & title discovery.
 * 4. Cached 120-bar normalized waveform peak extractor stored in `cacheDir/waveforms/`.
 */
class MediaStreamInspector(
    private val context: Context,
    private val baseInspector: MediaInspector
) {
    private val waveformCacheDir: File by lazy {
        File(context.cacheDir, "waveforms").apply { mkdirs() }
    }

    suspend fun inspectStreams(
        uri: Uri,
        soundFontPath: String? = null
    ): MediaMetadataInfo = withContext(Dispatchers.IO) {
        val base = baseInspector.inspect(uri)
        if (base.isImage) return@withContext base

        val isTrackerOrMidi = LibVlcAudioRenderer.requiresLibVlcPreRender(base.containerExtension, uri)
        if (isTrackerOrMidi) {
            return@withContext inspectTrackerOrMidi(base, uri, soundFontPath)
        }

        val probeInput = resolveProbePath(uri) ?: return@withContext base
        val session = runCatching { FFprobeKit.getMediaInformation(probeInput) }.getOrNull()
        val info = session?.mediaInformation ?: return@withContext base

        val durationMs = info.duration?.toDoubleOrNull()?.let { (it * 1000.0).toLong() }
            ?.takeIf { it > 0L } ?: base.durationMs
        val overallBitrate = info.bitrate?.toLongOrNull()?.takeIf { it > 0L } ?: base.overallBitrateBps
        val formatTags = info.tags

        var detectedVideo: VideoStreamInfo? = null
        var hasCoverArt = base.hasEmbeddedCoverArt
        val detectedAudio = mutableListOf<AudioStreamInfo>()
        val detectedSubtitles = mutableListOf<SubtitleTrackInfo>()

        val streams = info.streams.orEmpty()
        streams.forEach { stream ->
            val rawProps: JSONObject? = stream.allProperties
            val streamType = stream.type?.lowercase(Locale.US).orEmpty()
            val codecName = stream.codec?.lowercase(Locale.US).orEmpty()
            val disposition = rawProps?.optJSONObject("disposition")
            val isAttachedPic = (disposition?.optInt("attached_pic", 0) ?: 0) == 1
            val streamTags = stream.tags
            val language = streamTags?.optString("language")?.takeIf { it.isNotBlank() && it != "und" }
            val streamTitle = streamTags?.optString("title")?.takeIf { it.isNotBlank() }

            when (streamType) {
                "video" -> {
                    if (isAttachedPic || codecName in setOf("mjpeg", "png", "bmp") && streams.any { it.type == "audio" } && stream.averageFrameRate?.startsWith("90000") == true) {
                        hasCoverArt = true
                    } else if (detectedVideo == null) {
                        val width = stream.width?.toInt() ?: base.videoStream?.width ?: 0
                        val height = stream.height?.toInt() ?: base.videoStream?.height ?: 0
                        val pixFmt = rawProps?.optString("pix_fmt")?.takeIf { it.isNotBlank() }
                        val colorTransfer = rawProps?.optString("color_transfer")?.takeIf { it.isNotBlank() }
                        val bitsPerRaw = rawProps?.optString("bits_per_raw_sample")?.toIntOrNull()
                        val bitDepth = inferBitDepth(bitsPerRaw, pixFmt)
                        val isHdr = colorTransfer?.lowercase(Locale.US) in setOf("smpte2084", "arib-std-b67") ||
                            (bitDepth >= 10 && rawProps?.optString("color_primaries")?.equals("bt2020", ignoreCase = true) == true) ||
                            (base.videoStream?.isHdr == true)
                        val rotation = extractRotationDegrees(rawProps) ?: base.videoStream?.rotationDegrees ?: 0
                        val fps = parseFraction(stream.averageFrameRate)
                            ?: parseFraction(stream.realFrameRate)
                            ?: base.videoStream?.frameRate
                        val vBitrate = stream.bitrate?.toLongOrNull()?.takeIf { it > 0L }
                            ?: base.videoStream?.bitrateBps
                        val mime = ffprobeCodecToMime(codecName, isVideo = true)

                        detectedVideo = VideoStreamInfo(
                            codecMime = mime,
                            codecLabel = friendlyFfprobeCodecLabel(codecName, mime),
                            width = width,
                            height = height,
                            rotationDegrees = rotation,
                            frameRate = fps,
                            bitrateBps = vBitrate,
                            profile = base.videoStream?.profile,
                            isHdr = isHdr,
                            bitDepth = bitDepth,
                            colorTransferName = colorTransfer,
                            pixelFormat = pixFmt,
                            isAttachedPic = false,
                            codecNameRaw = codecName,
                            profileName = rawProps?.optString("profile")?.takeIf { it.isNotBlank() }
                        )
                    }
                }
                "audio" -> {
                    val sampleRate = stream.sampleRate?.toIntOrNull()?.takeIf { it > 0 } ?: 48000
                    val channels = rawProps?.optInt("channels", 2)?.takeIf { it > 0 } ?: 2
                    val bitrate = stream.bitrate?.toLongOrNull()?.takeIf { it > 0L }
                    val mime = ffprobeCodecToMime(codecName, isVideo = false)
                    detectedAudio += AudioStreamInfo(
                        codecMime = mime,
                        codecLabel = friendlyFfprobeCodecLabel(codecName, mime),
                        sampleRateHz = sampleRate,
                        channelCount = channels,
                        bitrateBps = bitrate,
                        trackIndex = detectedAudio.size,
                        language = language,
                        codecNameRaw = codecName,
                        title = streamTitle,
                        channelLayout = rawProps?.optString("channel_layout")?.takeIf { it.isNotBlank() }
                    )
                }
                "subtitle" -> {
                    val isBitmap = codecName in BITMAP_SUBTITLE_CODECS
                    val mime = ffprobeSubtitleToMime(codecName)
                    detectedSubtitles += SubtitleTrackInfo(
                        trackIndex = detectedSubtitles.size,
                        mimeType = mime,
                        language = language,
                        codecNameRaw = codecName,
                        title = streamTitle,
                        isBitmapSubtitle = isBitmap
                    )
                }
            }
        }

        val mergedTags = mergeTags(base.tags, formatTags, hasCoverArt)
        val finalVideo = detectedVideo ?: base.videoStream?.takeIf { !hasCoverArt || base.containerMimeType?.startsWith("video/") == true }
        val finalAudio = detectedAudio.ifEmpty { base.audioStreams }
        val finalSubtitles = detectedSubtitles.ifEmpty { base.subtitleTracks }

        base.copy(
            durationMs = durationMs,
            overallBitrateBps = overallBitrate,
            videoStream = finalVideo,
            audioStream = finalAudio.firstOrNull(),
            audioStreams = finalAudio,
            subtitleTracks = finalSubtitles,
            tags = mergedTags,
            isTrackerOrMidi = false,
            hasEmbeddedCoverArt = hasCoverArt,
            inspectionBackend = "FFprobeKit"
        )
    }

    private suspend fun inspectTrackerOrMidi(
        base: MediaMetadataInfo,
        uri: Uri,
        soundFontPath: String?
    ): MediaMetadataInfo {
        var durationMs = base.durationMs
        var title = base.tags.title
        var artist = base.tags.artist

        val tempFile = copyUriToTempFile(uri, base.containerExtension)
        if (tempFile != null) {
            var libVlc: LibVLC? = null
            var media: Media? = null
            try {
                val options = arrayListOf("--intf=dummy", "--no-video")
                if (!soundFontPath.isNullOrBlank() && File(soundFontPath).exists()) {
                    options.add("--soundfont=$soundFontPath")
                }
                libVlc = LibVLC(context.applicationContext, options)
                media = Media(libVlc, tempFile.absolutePath)
                val parsed = CompletableDeferred<Boolean>()
                media.setEventListener { ev ->
                    if (ev.type == IMedia.Event.ParsedChanged && !parsed.isCompleted) {
                        parsed.complete(true)
                    }
                }
                media.parseAsync(IMedia.Parse.ParseLocal, 3000)
                withTimeoutOrNull(3500L) { parsed.await() }

                val vlcDur = media.duration
                if (vlcDur > 0L) durationMs = vlcDur
                if (title.isBlank()) {
                    title = media.getMeta(IMedia.Meta.Title).orEmpty()
                }
                if (artist.isBlank()) {
                    artist = media.getMeta(IMedia.Meta.Artist).orEmpty()
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { media?.setEventListener(null) }
                runCatching { media?.release() }
                runCatching { libVlc?.release() }
                runCatching { tempFile.delete() }
            }
        }

        val synthCodecLabel = if (MediaFormatRegistry.isMidiExtension(base.containerExtension)) {
            "MIDI Sequence"
        } else {
            "Tracker Module (${base.containerExtension.uppercase(Locale.US)})"
        }
        val audioStream = AudioStreamInfo(
            codecMime = MediaFormatRegistry.guessMimeType(base.containerExtension, MediaFamily.AUDIO),
            codecLabel = synthCodecLabel,
            sampleRateHz = 44100,
            channelCount = 2,
            bitrateBps = null,
            trackIndex = 0,
            codecNameRaw = base.containerExtension
        )

        return base.copy(
            durationMs = durationMs.coerceAtLeast(1000L),
            videoStream = null,
            audioStream = audioStream,
            audioStreams = listOf(audioStream),
            subtitleTracks = emptyList(),
            tags = base.tags.copy(title = title, artist = artist),
            isTrackerOrMidi = true,
            inspectionBackend = "LibVLC"
        )
    }

    /**
     * Extracts [barCount] normalized waveform peaks (`0f..1f`) for visual timeline scrubbing,
     * cached on disk under `cacheDir/waveforms/` keyed by URI + size + duration.
     */
    suspend fun extractWaveformPeaks(
        uri: Uri,
        metadata: MediaMetadataInfo?,
        barCount: Int = 120,
        soundFontPath: String? = null
    ): List<Float> = withContext(Dispatchers.IO) {
        val safeBars = barCount.coerceIn(24, 300)
        val cacheKey = Hashing.sha256Hex("${uri}|${metadata?.fileSizeBytes}|${metadata?.durationMs}|$safeBars", 16)
        val cacheFile = File(waveformCacheDir, "$cacheKey.peaks")
        if (cacheFile.exists() && cacheFile.length() >= safeBars * 4L) {
            runCatching {
                val bytes = cacheFile.readBytes()
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                return@withContext List(safeBars) { buf.float.coerceIn(0.05f, 1f) }
            }
        }

        val pcmFile = File(waveformCacheDir, "tmp_${System.nanoTime()}.pcm")
        var renderedWav: File? = null
        var copiedTracker: File? = null
        try {
            val isTracker = metadata?.isTrackerOrMidi == true ||
                LibVlcAudioRenderer.requiresLibVlcPreRender(metadata?.containerExtension, uri)

            val inputPath = if (isTracker) {
                val ext = metadata?.containerExtension?.ifBlank { "xm" } ?: "xm"
                copiedTracker = copyUriToTempFile(uri, ext)
                val wav = File(waveformCacheDir, "tmp_vlc_${System.nanoTime()}.wav")
                renderedWav = wav
                if (copiedTracker != null && LibVlcAudioRenderer.renderToWav(context, copiedTracker, wav, soundFontPath, 45_000L)) {
                    wav.absolutePath
                } else {
                    null
                }
            } else {
                resolveProbePath(uri)
            }

            if (inputPath.isNullOrBlank()) {
                return@withContext fallbackFlatPeaks(safeBars)
            }

            val cmd = listOf(
                "-y",
                "-v", "error",
                "-i", inputPath,
                "-vn",
                "-ac", "1",
                "-ar", "2000",
                "-f", "s16le",
                pcmFile.absolutePath
            )
            val session = FfmpegCancelableRunner.executeArguments(cmd.toTypedArray())
            if (!ReturnCode.isSuccess(session.returnCode) || !pcmFile.exists() || pcmFile.length() < 4L) {
                if (ReturnCode.isCancel(session.returnCode)) {
                    throw CancellationException("Waveform extraction cancelled")
                }
                return@withContext fallbackFlatPeaks(safeBars)
            }

            val peaks = computePeaksFromPcm16(pcmFile, safeBars)
            runCatching {
                val outBuf = ByteBuffer.allocate(peaks.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                peaks.forEach { outBuf.putFloat(it) }
                cacheFile.writeBytes(outBuf.array())
            }
            peaks
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            fallbackFlatPeaks(safeBars)
        } finally {
            runCatching { pcmFile.delete() }
            runCatching { renderedWav?.delete() }
            runCatching { copiedTracker?.delete() }
        }
    }

    private fun computePeaksFromPcm16(pcmFile: File, barCount: Int): List<Float> {
        val totalSamples = (pcmFile.length() / 2L).coerceAtLeast(1L)
        val samplesPerBar = (totalSamples / barCount).coerceAtLeast(1L)
        val rawRms = FloatArray(barCount)
        var maxRms = 0.0001f

        pcmFile.inputStream().buffered().use { input ->
            val chunkBytes = ByteArray(8192)
            var currentBar = 0
            var sampleCountInBar = 0L
            var sumSq = 0.0

            while (true) {
                val read = input.read(chunkBytes)
                if (read <= 0) break
                val limit = read - (read % 2)
                var i = 0
                while (i < limit && currentBar < barCount) {
                    val lo = chunkBytes[i].toInt() and 0xFF
                    val hi = chunkBytes[i + 1].toInt()
                    val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
                    sumSq += sample * sample
                    sampleCountInBar++
                    if (sampleCountInBar >= samplesPerBar && currentBar < barCount - 1) {
                        val rms = sqrt(sumSq / sampleCountInBar).toFloat()
                        rawRms[currentBar] = rms
                        if (rms > maxRms) maxRms = rms
                        currentBar++
                        sampleCountInBar = 0L
                        sumSq = 0.0
                    }
                    i += 2
                }
            }
            if (currentBar < barCount && sampleCountInBar > 0L) {
                val rms = sqrt(sumSq / sampleCountInBar).toFloat()
                rawRms[currentBar] = rms
                if (rms > maxRms) maxRms = rms
            }
        }

        return rawRms.map { value ->
            (value / maxRms).coerceIn(0.06f, 1f)
        }
    }

    private fun fallbackFlatPeaks(barCount: Int): List<Float> =
        List(barCount) { idx ->
            val wave = sin(idx * 0.35).toFloat()
            (0.28f + 0.14f * abs(wave)).coerceIn(0.1f, 0.6f)
        }

    private fun resolveProbePath(uri: Uri): String? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists()) return f.absolutePath
        }
        // With All-files access a MediaStore row resolves to a direct path; otherwise use the SAF
        // protocol so FFprobe never receives a raw `content://` string.
        directPathIfAllFilesGranted(uri)?.let { return it }
        return runCatching { FFmpegKitConfig.getSafParameterForRead(context, uri) }.getOrNull()
    }

    private fun directPathIfAllFilesGranted(uri: Uri): String? {
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return null
        if (!AllFilesAccess.isGranted() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATA),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() && File(it).canRead() }
    }

    private fun copyUriToTempFile(uri: Uri, ext: String): File? {
        val out = File(waveformCacheDir, "probe_${System.nanoTime()}.${ext.ifBlank { "bin" }}")
        return try {
            val input = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                File(uri.path!!).inputStream()
            } else {
                context.contentResolver.openInputStream(uri)
            } ?: return null
            input.use { src ->
                out.outputStream().use { dst -> src.copyTo(dst) }
            }
            out
        } catch (_: Throwable) {
            runCatching { out.delete() }
            null
        }
    }

    private fun mergeTags(
        base: EmbeddedMediaTags,
        formatTags: JSONObject?,
        hasCoverArt: Boolean
    ): EmbeddedMediaTags {
        if (formatTags == null) return base.copy(hasEmbeddedCoverArt = hasCoverArt)
        fun pick(vararg keys: String, fallback: String): String {
            for (k in keys) {
                val direct = formatTags.optString(k, "")
                if (direct.isNotBlank()) return direct
                val upper = formatTags.optString(k.uppercase(Locale.US), "")
                if (upper.isNotBlank()) return upper
            }
            return fallback
        }
        return EmbeddedMediaTags(
            title = pick("title", fallback = base.title),
            artist = pick("artist", "album_artist", fallback = base.artist),
            album = pick("album", fallback = base.album),
            year = pick("date", "year", fallback = base.year),
            genre = pick("genre", fallback = base.genre),
            trackNumber = pick("track", fallback = base.trackNumber),
            comment = pick("comment", "description", fallback = base.comment),
            hasEmbeddedCoverArt = hasCoverArt
        )
    }

    private fun inferBitDepth(bitsPerRaw: Int?, pixFmt: String?): Int {
        if (bitsPerRaw != null && bitsPerRaw in 8..16) return bitsPerRaw
        val fmt = pixFmt?.lowercase(Locale.US).orEmpty()
        return when {
            fmt.contains("12le") || fmt.contains("12be") || fmt.contains("p012") -> 12
            fmt.contains("10le") || fmt.contains("10be") || fmt.contains("p010") -> 10
            else -> 8
        }
    }

    private fun extractRotationDegrees(rawProps: JSONObject?): Int? {
        if (rawProps == null) return null
        val tagsRot = rawProps.optJSONObject("tags")?.optString("rotate")?.toIntOrNull()
        if (tagsRot != null) return ((tagsRot % 360) + 360) % 360
        val sideData = rawProps.optJSONArray("side_data_list") ?: return null
        for (i in 0 until sideData.length()) {
            val item = sideData.optJSONObject(i) ?: continue
            if (item.has("rotation")) {
                val rot = item.optInt("rotation", 0)
                return ((rot % 360) + 360) % 360
            }
        }
        return null
    }

    private fun parseFraction(raw: String?): Float? {
        if (raw.isNullOrBlank() || raw == "0/0") return null
        val parts = raw.split('/')
        return if (parts.size == 2) {
            val num = parts[0].toFloatOrNull() ?: return null
            val den = parts[1].toFloatOrNull()?.takeIf { it > 0f } ?: return null
            (num / den).takeIf { it in 1f..240f }
        } else {
            raw.toFloatOrNull()?.takeIf { it in 1f..240f }
        }
    }

    private fun ffprobeCodecToMime(codec: String, isVideo: Boolean): String {
        val c = codec.lowercase(Locale.US)
        return if (isVideo) {
            when (c) {
                "h264", "avc", "avc1" -> "video/avc"
                "hevc", "h265", "hev1", "hvc1" -> "video/hevc"
                "av1", "av01" -> "video/av01"
                "vp9" -> "video/x-vnd.on2.vp9"
                "vp8" -> "video/x-vnd.on2.vp8"
                "apv" -> "video/apv"
                "prores" -> "video/prores"
                "mpeg4" -> "video/mp4v-es"
                "mpeg2video" -> "video/mpeg2"
                else -> "video/$c"
            }
        } else {
            when {
                c == "aac" -> "audio/mp4a-latm"
                c == "opus" -> "audio/opus"
                c == "vorbis" -> "audio/vorbis"
                c == "flac" -> "audio/flac"
                c == "alac" -> "audio/alac"
                c == "mp3" -> "audio/mpeg"
                c == "ac3" -> "audio/ac3"
                c == "eac3" -> "audio/eac3"
                c.startsWith("dts") || c == "dca" -> "audio/vnd.dts"
                c == "truehd" || c == "mlp" -> "audio/true-hd"
                c.startsWith("pcm_") -> "audio/raw"
                else -> "audio/$c"
            }
        }
    }

    private fun ffprobeSubtitleToMime(codec: String): String = when (codec.lowercase(Locale.US)) {
        "subrip", "srt" -> "application/x-subrip"
        "webvtt", "vtt" -> "text/vtt"
        "ass", "ssa" -> "text/x-ssa"
        "mov_text", "tx3g" -> "application/mp4"
        "hdmv_pgs_subtitle", "pgssub" -> "application/pgs"
        "dvd_subtitle", "vobsub" -> "application/vobsub"
        else -> "text/$codec"
    }

    private fun friendlyFfprobeCodecLabel(codec: String, mime: String): String = when (codec.lowercase(Locale.US)) {
        "h264" -> "H.264 / AVC"
        "hevc", "h265" -> "H.265 / HEVC"
        "av1" -> "AV1"
        "vp9" -> "VP9"
        "vp8" -> "VP8"
        "apv" -> "APV"
        "prores" -> "Apple ProRes"
        "aac" -> "AAC"
        "opus" -> "Opus"
        "vorbis" -> "Vorbis"
        "flac" -> "FLAC"
        "alac" -> "ALAC"
        "mp3" -> "MP3"
        "ac3" -> "Dolby AC-3"
        "eac3" -> "Dolby E-AC-3"
        "dts", "dca" -> "DTS"
        "truehd" -> "Dolby TrueHD"
        else -> if (codec.startsWith("pcm_")) "PCM (${codec.uppercase(Locale.US)})" else MediaInspector.friendlyCodecName(mime)
    }

    companion object {
        private val BITMAP_SUBTITLE_CODECS = setOf(
            "hdmv_pgs_subtitle", "pgssub", "dvd_subtitle", "vobsub", "dvb_subtitle", "xsub"
        )
    }
}
