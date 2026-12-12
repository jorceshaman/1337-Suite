package com.danielsapps.suite1337.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.Statistics
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Pluggable runner abstraction for FFmpeg so unit tests can mock FFmpeg execution
 * without loading native libraries on the JVM host.
 */
interface FfmpegJobDelegate {
    val isAvailable: Boolean
    fun execute(job: MediaJob): Flow<MediaProgress>
}

class FfmpegEngine(
    @Volatile var delegate: FfmpegJobDelegate
) : MediaEngine {

    val isAvailable: Boolean
        get() = delegate.isAvailable

    override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
        try {
            delegate.execute(job).collect { progress ->
                emit(progress)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            emit(MediaProgress.Error(t, EngineType.FFMPEG))
        }
    }
}

/**
 * Full-GPL FFmpegKit engine (`dev.ffmpegkit-maintained:ffmpeg-kit-full-gpl:8.1.9`, GPLv3).
 *
 * - Maps per-session statistics callbacks to [MediaProgress.Running].
 * - Wires cooperative coroutine cancellation directly to [FFmpegKit.cancel].
 * - Supports `libx264` / `libx265` software encoding fallback (odd dimensions, VFR, 10-bit),
 *   `vidstabdetect` + `vidstabtransform` stabilization, `libmp3lame`, `libopus`, `libwebp`,
 *   2-pass palette GIF, `loudnorm`, `silenceremove`, `afade`, `reverse`/`areverse`,
 *   `libass` subtitle burn-in, legacy containers (AVI/WMV/FLV/MOV/TS/MKV/WebM), and
 *   fallback image formats (TIFF/BMP/HEIC/AVIF/animated GIF).
 */
class FullGplFfmpegDelegate(
    private val context: Context,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val streamInspector: MediaStreamInspector? = null,
    private val lutRepository: com.danielsapps.suite1337.core.studio.color.LutRepository? = null
) : FfmpegJobDelegate {

    override val isAvailable: Boolean = true

    private val studioExecutor: StudioFfmpegExecutor by lazy {
        StudioFfmpegExecutor(
            context = context,
            inspector = inspector,
            storage = storage,
            executeFfmpeg = { args, totalDur, status, isRemux, range, emit ->
                executeFfmpeg(args, totalDur, status, isRemux, range, emit)
            },
            lutRepository = lutRepository
        )
    }

    private val mergeExecutor: com.danielsapps.suite1337.core.studio.merge.MultiClipMergeExecutor by lazy {
        com.danielsapps.suite1337.core.studio.merge.MultiClipMergeExecutor(
            inspector = inspector,
            streamInspector = streamInspector,
            storage = storage,
            executeFfmpeg = { args, totalDur, status, isRemux, emit ->
                executeFfmpeg(args, totalDur, status, isRemux, 0..100, emit)
            }
        )
    }

    override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
        emit(MediaProgress.Queued)
        when (job) {
            is MediaJob.StudioExport -> studioExecutor.runStudioExport(job) { emit(it) }
            is MediaJob.CustomFfmpegCommand -> studioExecutor.runCustomFfmpegCommand(job) { emit(it) }
            is MediaJob.AnimatedImageExport -> runAnimatedExport(job) { emit(it) }
            is MediaJob.ExportGif -> runAnimatedExport(
                MediaJob.AnimatedImageExport(
                    inputUri = job.inputUri,
                    startMs = job.startMs,
                    endMs = job.endMs,
                    format = AnimatedFormat.GIF,
                    fps = job.fps,
                    widthPx = job.widthPx,
                    loop = job.loop,
                    explicitOutputUri = job.explicitOutputUri,
                    summaryTitle = job.summaryTitle
                )
            ) { emit(it) }
            is MediaJob.AudioEnhance -> runAudioEnhance(job) { emit(it) }
            is MediaJob.NormalizeAudio -> runAudioEnhance(
                MediaJob.AudioEnhance(
                    inputUri = job.inputUri,
                    outputCodec = job.outputCodec,
                    bitrateKbps = job.bitrateKbps,
                    normalizeLufs = true,
                    targetLufs = job.targetLufs,
                    explicitOutputUri = job.explicitOutputUri,
                    summaryTitle = job.summaryTitle
                )
            ) { emit(it) }
            is MediaJob.RemoveSilence -> runAudioEnhance(
                MediaJob.AudioEnhance(
                    inputUri = job.inputUri,
                    outputCodec = job.outputCodec,
                    bitrateKbps = job.bitrateKbps,
                    removeSilence = true,
                    silenceThresholdDb = job.silenceThresholdDb,
                    minSilenceDurationSec = job.minSilenceDurationSec,
                    explicitOutputUri = job.explicitOutputUri,
                    summaryTitle = job.summaryTitle
                )
            ) { emit(it) }
            is MediaJob.StabilizeVideo -> runStabilizeVideo(job) { emit(it) }
            is MediaJob.ReverseMedia -> runReverseMedia(job) { emit(it) }
            is MediaJob.SubtitleOperation -> runSubtitleOperation(job) { emit(it) }
            is MediaJob.BurnSubtitles -> runSubtitleOperation(
                MediaJob.SubtitleOperation(
                    inputUri = job.inputUri,
                    subtitleUri = job.subtitleUri,
                    mode = SubtitleMode.BURN_IN,
                    explicitOutputUri = job.explicitOutputUri,
                    summaryTitle = job.summaryTitle
                )
            ) { emit(it) }
            is MediaJob.EditMetadataTags -> runEditMetadataTags(job) { emit(it) }
            is MediaJob.ExtractAudio -> runExtractAudio(job) { emit(it) }
            is MediaJob.TrimConvert -> runTrimConvertFallback(job) { emit(it) }
            is MediaJob.Split -> runSplitFallback(job) { emit(it) }
            is MediaJob.Merge -> runMergeFallback(job) { emit(it) }
            is MediaJob.FrameGrab -> runFrameGrabFallback(job) { emit(it) }
            is MediaJob.ConvertImage -> runImageConvertFallback(
                inputUri = job.inputUri,
                outputFormat = job.outputFormat,
                quality = job.quality,
                maxDimensionPx = null,
                stripExif = job.stripExif,
                explicitOutputUri = job.explicitOutputUri,
                suffix = "converted"
            ) { emit(it) }
            is MediaJob.CompressImage -> runImageConvertFallback(
                inputUri = job.inputUri,
                outputFormat = job.outputFormat,
                quality = job.quality,
                maxDimensionPx = job.maxDimensionPx,
                stripExif = job.stripExif,
                explicitOutputUri = job.explicitOutputUri,
                suffix = "compressed"
            ) { emit(it) }
            is MediaJob.FrameImage -> runFrameImageFallback(job) { emit(it) }
            is MediaJob.StripExif -> runStripExifFallback(job) { emit(it) }
            is MediaJob.PhotoSlideshow -> runPhotoSlideshowFallback(job) { emit(it) }
            is MediaJob.RepairMedia -> runRepairMedia(job) { emit(it) }
            is MediaJob.StripTracks -> runStripTracks(job) { emit(it) }
            is MediaJob.ShiftAudioSync -> runShiftAudioSync(job) { emit(it) }
            is MediaJob.StitchImages,
            is MediaJob.SplitImageGrid,
            is MediaJob.WatermarkBorderImage,
            is MediaJob.RasterizeSvg,
            is MediaJob.ExtractAnimatedFrames,
            is MediaJob.LayerPhotoComposite,
            is MediaJob.CollageExport,
            is MediaJob.DevelopRaw -> emit(
                MediaProgress.Error(
                    UnsupportedOperationException("${job::class.simpleName} is executed by NativeImageEngine."),
                    EngineType.FFMPEG
                )
            )
        }
    }

    private suspend fun runStabilizeVideo(
        job: MediaJob.StabilizeVideo,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val inputScratch = storage.copyUriToScratchFile(job.inputUri, "stab_in", meta.containerExtension)
        val transformsFile = storage.createScratchFile("stab_vectors", "trf")
        val outputScratch = storage.createScratchFile("stab_out", "mp4")

        val safeShakiness = job.shakiness.coerceIn(1, 10)
        val safeSmoothing = job.smoothing.coerceIn(1, 60)
        val safeZoom = job.zoomPercent.coerceIn(0, 15)
        val escapedTrf = escapeFilterPath(transformsFile.absolutePath)

        try {
            // Pass 1: Analyze camera motion vectors via vidstabdetect
            val pass1Args = listOf(
                "-y",
                "-i", inputScratch.absolutePath,
                "-vf", "vidstabdetect=shakiness=$safeShakiness:accuracy=15:result='$escapedTrf'",
                "-f", "null",
                "-"
            )
            executeFfmpeg(
                args = pass1Args,
                totalDurationMs = meta.durationMs.coerceAtLeast(1000L),
                statusMessage = storage.getString(R.string.engine_status_ffmpeg_stab_1),
                progressRange = 0..48,
                emitProgress = emitProgress
            )

            // Pass 2: Apply motion compensation + software libx264 encode
            val pass2Args = listOf(
                "-y",
                "-i", inputScratch.absolutePath,
                "-vf", "vidstabtransform=input='$escapedTrf':smoothing=$safeSmoothing:zoom=$safeZoom:interpol=bicubic,unsharp=5:5:0.8:3:3:0.4,pad=ceil(iw/2)*2:ceil(ih/2)*2",
                "-c:v", "libx264",
                "-preset", "medium",
                "-crf", "20",
                "-pix_fmt", "yuv420p",
                "-c:a", "aac",
                "-b:a", "192k",
                "-movflags", "+faststart",
                outputScratch.absolutePath
            )
            executeFfmpeg(
                args = pass2Args,
                totalDurationMs = meta.durationMs.coerceAtLeast(1000L),
                statusMessage = storage.getString(R.string.engine_status_ffmpeg_stab_2),
                progressRange = 48..99,
                emitProgress = emitProgress
            )

            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_stabilized",
                extension = "mp4",
                mimeType = "video/mp4"
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            inputScratch.delete()
            transformsFile.delete()
            outputScratch.delete()
        }
    }

    private fun streamableMuxerForExtension(ext: String): String? = when (ext.lowercase(Locale.US).trimStart('.')) {
        "gif" -> "gif"
        "mp3" -> "mp3"
        "ogg", "opus" -> "ogg"
        "ts", "m2ts" -> "mpegts"
        else -> null
    }

    private fun isSeekableContainerExtension(ext: String): Boolean =
        ext.lowercase(Locale.US).trimStart('.') !in setOf("gif", "mp3", "ogg", "opus", "ts", "m2ts")

    private suspend fun runAnimatedExport(
        job: MediaJob.AnimatedImageExport,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val scratchInputs = mutableListOf<File>()
        val ext = job.format.extension
        val directMuxer = streamableMuxerForExtension(ext)
        var directOutputArg: String? = null
        var outputScratch: File? = null
        var exportSucceeded = false

        val clipEndMs = job.endMs ?: meta.durationMs
        val clipDurationMs = (clipEndMs - job.startMs).coerceAtLeast(500L)

        try {
            val inputArg = storage.acquireFfmpegInputArg(job.inputUri, "anim_in", meta.containerExtension, scratchInputs)
            directOutputArg = if (directMuxer != null) {
                storage.acquireFfmpegOutputArgOrNull(
                    explicitOutputUri = job.explicitOutputUri,
                    requiresSeekableContainer = isSeekableContainerExtension(ext)
                )
            } else null
            outputScratch = if (directOutputArg == null) storage.createScratchFile("anim_out", ext) else null
            val outputTarget = directOutputArg ?: outputScratch!!.absolutePath
            val args = mutableListOf("-y")
            if (job.startMs > 0L) {
                args += listOf("-ss", formatSeconds(job.startMs))
            }
            if (job.endMs != null && job.endMs > job.startMs) {
                args += listOf("-t", formatSeconds(job.endMs - job.startMs))
            }
            args += listOf("-i", inputArg)

            val safeFps = job.fps.coerceIn(5, 30)
            val safeWidth = job.widthPx.coerceIn(160, 1280)

            when (job.format) {
                AnimatedFormat.GIF -> {
                    val filter =
                        "fps=$safeFps,scale=$safeWidth:-1:flags=lanczos,split[s0][s1];" +
                            "[s0]palettegen=stats_mode=diff[p];" +
                            "[s1][p]paletteuse=dither=bayer:bayer_scale=5"
                    args += listOf("-vf", filter, "-loop", if (job.loop) "0" else "-1")
                }
                AnimatedFormat.WEBP -> {
                    val filter = "fps=$safeFps,scale=$safeWidth:-1:flags=lanczos"
                    args += listOf(
                        "-vf", filter,
                        "-vcodec", "libwebp",
                        "-lossless", "0",
                        "-compression_level", "4",
                        "-q:v", "75",
                        "-loop", if (job.loop) "0" else "1",
                        "-an",
                        "-vsync", "0"
                    )
                }
            }
            if (directOutputArg != null && directOutputArg.startsWith("saf:") && directMuxer != null) {
                args += listOf("-f", directMuxer)
            }
            args += outputTarget

            executeFfmpeg(
                args = args,
                totalDurationMs = clipDurationMs,
                statusMessage = storage.getString(
                    R.string.engine_status_ffmpeg_anim,
                    storage.getString(job.format.labelRes)
                ),
                emitProgress = emitProgress
            )
            exportSucceeded = true

            val saved = if (directOutputArg != null && job.explicitOutputUri != null) {
                job.explicitOutputUri
            } else {
                storage.commitScratchFile(
                    scratchFile = outputScratch!!,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_anim",
                    extension = ext,
                    mimeType = job.format.mimeType
                )
            }
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            if (!exportSucceeded && directOutputArg != null && job.explicitOutputUri != null) {
                storage.deletePartialOutputBestEffort(job.explicitOutputUri)
            }
            scratchInputs.forEach { runCatching { it.delete() } }
            outputScratch?.delete()
        }
    }

    private suspend fun runAudioEnhance(
        job: MediaJob.AudioEnhance,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val scratchInputs = mutableListOf<File>()
        var renderedWavScratch: File? = null
        val clipEndMs = job.endMs ?: meta.durationMs
        val clipDurationMs = (clipEndMs - job.startMs).coerceAtLeast(500L)

        val hasLeveling = job.levelingModeName != "OFF"
        val hasVoiceFocus = job.voiceFocusModeName != "OFF"

        val audioPlan = job.targetSizeBytes?.let { targetBytes ->
            TargetSizeCalculator.calculateAudioPlan(
                sourceFileSizeBytes = meta.fileSizeBytes,
                sourceDurationMs = meta.durationMs,
                selectedStartMs = job.startMs,
                selectedEndMs = job.endMs,
                targetMaxBytes = targetBytes,
                hasAudioFiltersOrFormatChange = job.normalizeLufs || job.removeSilence ||
                    hasLeveling || hasVoiceFocus ||
                    job.fadeInSec > 0.05 || job.fadeOutSec > 0.05
            )
        }
        val effectiveBitrateKbps = audioPlan?.recommendedBitrateKbps ?: job.bitrateKbps
        val effectiveSampleRateHz = job.targetSampleRateHz ?: audioPlan?.recommendedSampleRateHz

        val (ext, mime, codecArgs) = resolveAudioOutputSpec(job.outputCodec, effectiveBitrateKbps)
        val directMuxer = streamableMuxerForExtension(ext)
        var directOutputArg: String? = null
        var outputScratch: File? = null
        var exportSucceeded = false

        try {
            val effectiveInputPath = if (LibVlcAudioRenderer.requiresLibVlcPreRender(meta.containerExtension, job.inputUri)) {
                val inputFile = storage.resolveLocalFileOrNull(job.inputUri)?.takeIf { it.canRead() }
                    ?: storage.copyUriToScratchFile(job.inputUri, "aud_in", meta.containerExtension).also { scratchInputs += it }
                emitProgress(
                    MediaProgress.Running(
                        percent = 8,
                        engine = EngineType.FFMPEG,
                        statusMessage = storage.getString(R.string.engine_status_ffmpeg_tracker_plain)
                    )
                )
                val wavScratch = storage.createScratchFile("vlc_render", "wav")
                renderedWavScratch = wavScratch
                val rendered = LibVlcAudioRenderer.renderToWav(
                    context = context,
                    inputFile = inputFile,
                    outputWavFile = wavScratch,
                    soundFontPath = job.soundFontPath
                )
                if (rendered) wavScratch.absolutePath else inputFile.absolutePath
            } else {
                storage.acquireFfmpegInputArg(job.inputUri, "aud_in", meta.containerExtension, scratchInputs)
            }

            directOutputArg = if (directMuxer != null) {
                storage.acquireFfmpegOutputArgOrNull(
                    explicitOutputUri = job.explicitOutputUri,
                    requiresSeekableContainer = isSeekableContainerExtension(ext)
                )
            } else null
            outputScratch = if (directOutputArg == null) storage.createScratchFile("aud_out", ext) else null

            val filters = mutableListOf<String>()
            // 1. Voice Focus / Noise Eraser
            when (job.voiceFocusModeName) {
                "VOICE_FOCUS" -> {
                    filters += "highpass=f=90"
                    filters += "equalizer=f=1800:t=q:w=1.2:g=4.5"
                    filters += "lowpass=f=10000"
                }
                "NOISE_ERASER" -> {
                    filters += "highpass=f=110"
                    filters += "afftdn=nf=-25"
                    filters += "equalizer=f=2200:t=q:w=1.2:g=4.5"
                    filters += "lowpass=f=8500"
                }
            }
            // 2. Movie / Night Audio Leveling
            when (job.levelingModeName) {
                "GENTLE" -> {
                    filters += "dynaudnorm=f=200:g=15:p=0.90:m=5.0"
                    filters += "alimiter=limit=0.92"
                }
                "NIGHT_MODE" -> {
                    filters += "acompressor=threshold=-24dB:ratio=6:attack=6:release=140:makeup=6"
                    filters += "dynaudnorm=f=150:g=11:p=0.92:m=8.0"
                    filters += "alimiter=limit=0.90"
                }
            }
            if (job.removeSilence) {
                val dur = String.format(Locale.US, "%.2f", job.minSilenceDurationSec.coerceIn(0.1, 5.0))
                val thresh = "${job.silenceThresholdDb.coerceIn(-70, -15)}dB"
                filters += "silenceremove=start_periods=1:start_duration=$dur:start_threshold=$thresh:stop_periods=-1:stop_duration=$dur:stop_threshold=$thresh"
            }
            if (job.normalizeLufs) {
                val lufs = String.format(Locale.US, "%.1f", job.targetLufs.coerceIn(-24.0, -9.0))
                filters += "loudnorm=I=$lufs:TP=-1.5:LRA=11"
            }
            if (job.fadeInSec > 0.05) {
                val d = String.format(Locale.US, "%.2f", job.fadeInSec.coerceAtMost(30.0))
                filters += "afade=t=in:st=0:d=$d"
            }
            if (job.fadeOutSec > 0.05 && clipDurationMs > 500L) {
                val fadeOut = job.fadeOutSec.coerceAtMost((clipDurationMs / 1000.0) * 0.9)
                val startOut = ((clipDurationMs / 1000.0) - fadeOut).coerceAtLeast(0.0)
                filters += String.format(Locale.US, "afade=t=out:st=%.2f:d=%.2f", startOut, fadeOut)
            }

            val args = mutableListOf("-y")
            if (job.startMs > 0L) {
                args += listOf("-ss", formatSeconds(job.startMs))
            }
            if (job.endMs != null && job.endMs > job.startMs) {
                args += listOf("-t", formatSeconds(job.endMs - job.startMs))
            }
            args += listOf("-i", effectiveInputPath, "-vn")
            if (filters.isNotEmpty()) {
                args += listOf("-af", filters.joinToString(","))
            }
            if (effectiveSampleRateHz != null && effectiveSampleRateHz >= 8_000) {
                args += listOf("-ar", effectiveSampleRateHz.toString())
            }
            args += codecArgs
            if (directOutputArg != null && directOutputArg.startsWith("saf:") && directMuxer != null) {
                args += listOf("-f", directMuxer)
            }
            args += (directOutputArg ?: outputScratch!!.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = clipDurationMs,
                statusMessage = storage.getString(
                    R.string.engine_status_ffmpeg_audio_proc,
                    job.outputCodec.label,
                    effectiveBitrateKbps
                ),
                emitProgress = emitProgress
            )
            exportSucceeded = true

            val suffix = when {
                hasLeveling && hasVoiceFocus -> "leveled_cleaned"
                hasLeveling -> "leveled"
                hasVoiceFocus -> "cleaned"
                else -> "enhanced"
            }
            val saved = if (directOutputArg != null && job.explicitOutputUri != null) {
                job.explicitOutputUri
            } else {
                storage.commitScratchFile(
                    scratchFile = outputScratch!!,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_$suffix",
                    extension = ext,
                    mimeType = mime
                )
            }
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            if (!exportSucceeded && directOutputArg != null && job.explicitOutputUri != null) {
                storage.deletePartialOutputBestEffort(job.explicitOutputUri)
            }
            scratchInputs.forEach { runCatching { it.delete() } }
            renderedWavScratch?.delete()
            outputScratch?.delete()
        }
    }

    private suspend fun runReverseMedia(
        job: MediaJob.ReverseMedia,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val scratchInputs = mutableListOf<File>()
        val hasVideo = meta.hasVideo && job.reverseVideo
        val outputExt = if (meta.hasVideo) "mp4" else "m4a"
        val outputMime = if (meta.hasVideo) "video/mp4" else "audio/mp4"
        val outputScratch = storage.createScratchFile("rev_out", outputExt)

        try {
            val inputArg = storage.acquireFfmpegInputArg(job.inputUri, "rev_in", meta.containerExtension, scratchInputs)
            val args = mutableListOf("-y", "-i", inputArg)
            if (meta.hasVideo) {
                if (hasVideo) {
                    args += listOf(
                        "-vf", "reverse,pad=ceil(iw/2)*2:ceil(ih/2)*2",
                        "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p"
                    )
                } else {
                    args += listOf("-c:v", "copy")
                }
            } else {
                args += "-vn"
            }

            if (meta.hasAudio) {
                if (job.reverseAudio) {
                    args += listOf("-af", "areverse", "-c:a", "aac", "-b:a", "192k")
                } else {
                    args += listOf("-c:a", "copy")
                }
            } else {
                args += "-an"
            }

            args += listOf("-movflags", "+faststart", outputScratch.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = meta.durationMs.coerceAtLeast(1000L),
                statusMessage = storage.getString(R.string.engine_status_ffmpeg_reverse),
                emitProgress = emitProgress
            )

            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_reversed",
                extension = outputExt,
                mimeType = outputMime
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            scratchInputs.forEach { runCatching { it.delete() } }
            outputScratch.delete()
        }
    }

    private suspend fun runSubtitleOperation(
        job: MediaJob.SubtitleOperation,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val inputScratch = storage.copyUriToScratchFile(job.inputUri, "sub_vid", meta.containerExtension)
        var subScratch: File? = null

        val (outExt, outMime) = when (job.mode) {
            SubtitleMode.EXTRACT -> "srt" to "application/x-subrip"
            SubtitleMode.MUX -> "mkv" to "video/x-matroska"
            SubtitleMode.BURN_IN -> "mp4" to "video/mp4"
        }
        val outputScratch = storage.createScratchFile("sub_out", outExt)

        try {
            val args = mutableListOf("-y", "-i", inputScratch.absolutePath)
            val isRemux = job.mode == SubtitleMode.MUX

            when (job.mode) {
                SubtitleMode.EXTRACT -> {
                    args += listOf(
                        "-map", "0:s:${job.subtitleTrackIndex.coerceAtLeast(0)}",
                        "-c:s", "srt",
                        outputScratch.absolutePath
                    )
                }
                SubtitleMode.MUX -> {
                    val subUri = job.subtitleUri
                        ?: throw IllegalArgumentException("Please pick an .SRT, .VTT, or .ASS subtitle file to mux.")
                    subScratch = storage.copyUriToScratchFile(subUri, "sub_in", "srt")
                    args += listOf(
                        "-i", subScratch.absolutePath,
                        "-map", "0:v?",
                        "-map", "0:a?",
                        "-map", "1:0",
                        "-c", "copy",
                        outputScratch.absolutePath
                    )
                }
                SubtitleMode.BURN_IN -> {
                    val subUri = job.subtitleUri
                        ?: throw IllegalArgumentException("Please pick an .SRT or .ASS subtitle file to burn in.")
                    val subExt = storage.resolveExtension(subUri, "srt")
                    subScratch = storage.copyUriToScratchFile(subUri, "sub_in", subExt)
                    val escapedPath = escapeFilterPath(subScratch.absolutePath)
                    val subFilter = if (subExt == "ass" || subExt == "ssa") {
                        "ass='$escapedPath',pad=ceil(iw/2)*2:ceil(ih/2)*2"
                    } else {
                        "subtitles='$escapedPath',pad=ceil(iw/2)*2:ceil(ih/2)*2"
                    }
                    args += listOf(
                        "-vf", subFilter,
                        "-c:v", "libx264", "-preset", "medium", "-crf", "20", "-pix_fmt", "yuv420p",
                        "-c:a", "copy",
                        "-movflags", "+faststart",
                        outputScratch.absolutePath
                    )
                }
            }

            executeFfmpeg(
                args = args,
                totalDurationMs = meta.durationMs.coerceAtLeast(1000L),
                statusMessage = "${storage.getString(job.mode.labelRes)}…",
                isRemux = isRemux,
                emitProgress = emitProgress
            )

            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_sub",
                extension = outExt,
                mimeType = outMime
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.FFMPEG,
                    wasRemuxed = isRemux
                )
            )
        } finally {
            inputScratch.delete()
            subScratch?.delete()
            outputScratch.delete()
        }
    }

    private suspend fun runEditMetadataTags(
        job: MediaJob.EditMetadataTags,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val ext = meta.containerExtension.ifBlank { "mp4" }
        val mime = meta.containerMimeType ?: if (meta.hasVideo) "video/mp4" else "audio/mpeg"
        val scratchInputs = mutableListOf<File>()
        val directMuxer = streamableMuxerForExtension(ext)
        var directOutputArg: String? = null
        var outputScratch: File? = null
        var exportSucceeded = false

        try {
            val inputArg = storage.acquireFfmpegInputArg(job.inputUri, "tag_in", ext, scratchInputs)
            directOutputArg = if (directMuxer != null) {
                storage.acquireFfmpegOutputArgOrNull(
                    explicitOutputUri = job.explicitOutputUri,
                    requiresSeekableContainer = isSeekableContainerExtension(ext)
                )
            } else null
            outputScratch = if (directOutputArg == null) storage.createScratchFile("tag_out", ext) else null
            val args = mutableListOf(
                "-y",
                "-i", inputArg,
                "-map", "0",
                "-c", "copy",
                "-metadata", "title=${job.tags.title}",
                "-metadata", "artist=${job.tags.artist}",
                "-metadata", "album=${job.tags.album}",
                "-metadata", "date=${job.tags.year}",
                "-metadata", "genre=${job.tags.genre}",
                "-metadata", "track=${job.tags.trackNumber}",
                "-metadata", "comment=${job.tags.comment}"
            )
            if (ext == "mp3") {
                args += listOf("-id3v2_version", "3")
            }
            if (directOutputArg != null && directOutputArg.startsWith("saf:") && directMuxer != null) {
                args += listOf("-f", directMuxer)
            }
            args += (directOutputArg ?: outputScratch!!.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = meta.durationMs.coerceAtLeast(1000L),
                statusMessage = storage.getString(R.string.engine_status_ffmpeg_tags),
                isRemux = true,
                emitProgress = emitProgress
            )
            exportSucceeded = true

            val saved = if (directOutputArg != null && job.explicitOutputUri != null) {
                job.explicitOutputUri
            } else {
                storage.commitScratchFile(
                    scratchFile = outputScratch!!,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_tagged",
                    extension = ext,
                    mimeType = mime
                )
            }
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.FFMPEG,
                    wasRemuxed = true
                )
            )
        } finally {
            if (!exportSucceeded && directOutputArg != null && job.explicitOutputUri != null) {
                storage.deletePartialOutputBestEffort(job.explicitOutputUri)
            }
            scratchInputs.forEach { runCatching { it.delete() } }
            outputScratch?.delete()
        }
    }

    private suspend fun runExtractAudio(
        job: MediaJob.ExtractAudio,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val scratchInputs = mutableListOf<File>()
        val clipDurationMs = ((job.endMs ?: meta.durationMs) - job.startMs).coerceAtLeast(500L)
        val audioPlan = job.targetSizeBytes?.let { targetBytes ->
            TargetSizeCalculator.calculateAudioPlan(
                sourceFileSizeBytes = meta.fileSizeBytes,
                sourceDurationMs = meta.durationMs,
                selectedStartMs = job.startMs,
                selectedEndMs = job.endMs,
                targetMaxBytes = targetBytes,
                hasAudioFiltersOrFormatChange = true
            )
        }
        val effectiveBitrateKbps = audioPlan?.recommendedBitrateKbps ?: job.bitrateKbps
        val effectiveSampleRateHz = job.targetSampleRateHz ?: audioPlan?.recommendedSampleRateHz
        val (ext, mime, codecArgs) = resolveAudioOutputSpec(job.audioCodec, effectiveBitrateKbps)
        val directMuxer = streamableMuxerForExtension(ext)
        var directOutputArg: String? = null
        var outputScratch: File? = null
        var exportSucceeded = false

        try {
            val inputArg = storage.acquireFfmpegInputArg(job.inputUri, "extaud_in", meta.containerExtension, scratchInputs)
            directOutputArg = if (directMuxer != null) {
                storage.acquireFfmpegOutputArgOrNull(
                    explicitOutputUri = job.explicitOutputUri,
                    requiresSeekableContainer = isSeekableContainerExtension(ext)
                )
            } else null
            outputScratch = if (directOutputArg == null) storage.createScratchFile("extaud_out", ext) else null
            val args = mutableListOf("-y")
            if (job.startMs > 0L) {
                args += listOf("-ss", formatSeconds(job.startMs))
            }
            if (job.endMs != null && job.endMs > job.startMs) {
                args += listOf("-t", formatSeconds(job.endMs - job.startMs))
            }
            args += listOf("-i", inputArg, "-vn")
            if (effectiveSampleRateHz != null && effectiveSampleRateHz >= 8_000) {
                args += listOf("-ar", effectiveSampleRateHz.toString())
            }
            args += codecArgs
            if (directOutputArg != null && directOutputArg.startsWith("saf:") && directMuxer != null) {
                args += listOf("-f", directMuxer)
            }
            args += (directOutputArg ?: outputScratch!!.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = clipDurationMs,
                statusMessage = storage.getString(
                    R.string.engine_status_ffmpeg_extract_audio,
                    job.audioCodec.label,
                    effectiveBitrateKbps
                ),
                emitProgress = emitProgress
            )
            exportSucceeded = true

            val saved = if (directOutputArg != null && job.explicitOutputUri != null) {
                job.explicitOutputUri
            } else {
                storage.commitScratchFile(
                    scratchFile = outputScratch!!,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_audio",
                    extension = ext,
                    mimeType = mime
                )
            }
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            if (!exportSucceeded && directOutputArg != null && job.explicitOutputUri != null) {
                storage.deletePartialOutputBestEffort(job.explicitOutputUri)
            }
            scratchInputs.forEach { runCatching { it.delete() } }
            outputScratch?.delete()
        }
    }

    private suspend fun runTrimConvertFallback(
        job: MediaJob.TrimConvert,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val scratchInputs = mutableListOf<File>()
        var cachedInputScratch: File? = null
        var cachedReplacementAudioScratch: File? = null
        val targetContainer = job.container
        val canDirectWrite = !job.strictSizeCap &&
            streamableMuxerForExtension(targetContainer.extension) != null
        val directMuxer = streamableMuxerForExtension(targetContainer.extension)
        var directOutputArg: String? = null
        var outputScratch: File? = null
        var exportSucceeded = false
        val clipDurationMs = ((job.endMs ?: meta.durationMs) - job.startMs).coerceAtLeast(500L)

        val isVideoOutput = meta.hasVideo && targetContainer !in setOf(
            ContainerFormat.M4A, ContainerFormat.MP3, ContainerFormat.OPUS_OGG
        )
        val sourceShortSide = meta.videoStream?.let { minOf(it.width, it.height) }?.takeIf { it > 0 }
        val targetPlan = job.targetSizeBytes?.let { targetBytes ->
            if (isVideoOutput) {
                TargetSizeCalculator.calculateVideoPlan(
                    sourceFileSizeBytes = meta.fileSizeBytes,
                    sourceDurationMs = meta.durationMs,
                    selectedStartMs = job.startMs,
                    selectedEndMs = job.endMs,
                    speedFactor = job.speedFactor,
                    sourceShortSidePx = sourceShortSide,
                    targetMaxBytes = targetBytes,
                    videoCodec = if (job.videoCodec == VideoCodecOption.MATCH_SOURCE) VideoCodecOption.H264 else job.videoCodec,
                    muteAudio = job.audioCodec == AudioCodecOption.MUTE,
                    lockResolution = job.lockResolution,
                    requestedMaxShortSidePx = job.targetHeightPx,
                    hasVisualOrContainerChanges = job.crop != null || job.rotationDegrees % 360 != 0 ||
                        job.flipHorizontal || job.flipVertical || job.replacementAudioUri != null
                )
            } else null
        }

        val effectiveTargetHeight = targetPlan?.recommendedShortSidePx ?: job.targetHeightPx
        val effectiveAudioKbps = job.targetAudioBitrateKbps ?: targetPlan?.recommendedAudioBitrateKbps ?: 192

        try {
            suspend fun acquireTrimInputArg(): String {
                cachedInputScratch?.let { return it.absolutePath }
                storage.resolveFfmpegReadParameter(job.inputUri)?.let { return it }
                return storage.copyUriToScratchFile(job.inputUri, "tc_in", meta.containerExtension).also {
                    cachedInputScratch = it
                    scratchInputs += it
                }.absolutePath
            }

            suspend fun acquireReplacementAudioArg(): String? {
                val repUri = job.replacementAudioUri ?: return null
                cachedReplacementAudioScratch?.let { return it.absolutePath }
                storage.resolveFfmpegReadParameter(repUri)?.let { return it }
                return storage.copyUriToScratchFile(repUri, "rep_aud", "m4a").also {
                    cachedReplacementAudioScratch = it
                    scratchInputs += it
                }.absolutePath
            }

            suspend fun buildTrimArgs(bitrateMultiplier: Double): Pair<List<String>, Boolean> {
                val args = mutableListOf("-y")
                if (job.startMs > 0L) {
                    args += listOf("-ss", formatSeconds(job.startMs))
                }
                if (job.endMs != null && job.endMs > job.startMs) {
                    args += listOf("-t", formatSeconds(job.endMs - job.startMs))
                }
                args += listOf("-i", acquireTrimInputArg())

                val replacementAudioArg = acquireReplacementAudioArg()
                if (replacementAudioArg != null) {
                    if (job.loopReplacementAudio) {
                        args += listOf("-stream_loop", "-1")
                    }
                    args += listOf("-i", replacementAudioArg)
                    args += listOf("-map", "0:v:0", "-map", "1:a:0", "-shortest")
                }

                val vFilters = mutableListOf<String>()
                job.crop?.takeIf { !it.isIdentity }?.let { c ->
                    val wF = (c.rightFraction - c.leftFraction).coerceIn(0.05f, 1f)
                    val hF = (c.bottomFraction - c.topFraction).coerceIn(0.05f, 1f)
                    vFilters += String.format(
                        Locale.US,
                        "crop=iw*%.4f:ih*%.4f:iw*%.4f:ih*%.4f",
                        wF, hF, c.leftFraction, c.topFraction
                    )
                }
                when (((job.rotationDegrees % 360) + 360) % 360) {
                    90 -> vFilters += "transpose=1"
                    180 -> vFilters += "transpose=1,transpose=1"
                    270 -> vFilters += "transpose=2"
                }
                if (job.flipHorizontal) vFilters += "hflip"
                if (job.flipVertical) vFilters += "vflip"
                effectiveTargetHeight?.let { h ->
                    vFilters += "scale=-2:$h"
                }
                if (abs(job.speedFactor - 1.0f) > 0.001f) {
                    val ptsFactor = 1.0f / job.speedFactor.coerceIn(0.25f, 4.0f)
                    vFilters += String.format(Locale.US, "setpts=%.4f*PTS", ptsFactor)
                }

                val canCopyVideo = isVideoOutput &&
                    vFilters.isEmpty() &&
                    job.videoCodec == VideoCodecOption.MATCH_SOURCE &&
                    (job.targetSizeBytes == null || targetPlan?.alreadyFits == true) &&
                    targetContainer in setOf(ContainerFormat.MP4, ContainerFormat.MKV, ContainerFormat.MOV, ContainerFormat.TS) &&
                    meta.containerExtension !in setOf("avi", "flv", "wmv")

                if (!isVideoOutput) {
                    args += "-vn"
                } else if (canCopyVideo) {
                    args += listOf("-c:v", "copy")
                } else {
                    vFilters += "pad=ceil(iw/2)*2:ceil(ih/2)*2"
                    args += listOf("-vf", vFilters.joinToString(","))

                    when (targetContainer) {
                        ContainerFormat.WEBM -> {
                            args += listOf("-c:v", "libvpx-vp9", "-crf", "30", "-b:v", "0")
                        }
                        ContainerFormat.AVI, ContainerFormat.WMV -> {
                            args += listOf("-c:v", "mpeg4", "-q:v", "4")
                        }
                        ContainerFormat.FLV -> {
                            args += listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "23", "-pix_fmt", "yuv420p")
                        }
                        else -> {
                            when (job.videoCodec) {
                                VideoCodecOption.HEVC -> {
                                    args += listOf("-c:v", "libx265", "-preset", "medium", "-crf", "24", "-tag:v", "hvc1", "-pix_fmt", "yuv420p")
                                }
                                else -> {
                                    args += listOf("-c:v", "libx264", "-preset", "medium", "-crf", "21", "-pix_fmt", "yuv420p")
                                }
                            }
                        }
                    }
                    if (targetPlan != null && !targetPlan.alreadyFits) {
                        val targetKbps = ((targetPlan.recommendedVideoBitrateBps / 1000.0) * bitrateMultiplier)
                            .toLong().coerceIn(150L, 45_000L)
                        val maxKbps = if (job.strictSizeCap) {
                            (targetKbps * 1.05).toLong().coerceAtLeast(targetKbps)
                        } else {
                            (targetKbps * 1.2).toLong()
                        }
                        args += listOf("-b:v", "${targetKbps}k", "-maxrate", "${maxKbps}k", "-bufsize", "${targetKbps * 2}k")
                    }
                }

                if (job.audioCodec == AudioCodecOption.MUTE) {
                    args += "-an"
                } else if (meta.hasAudio || replacementAudioArg != null) {
                    if (abs(job.speedFactor - 1.0f) > 0.001f) {
                        args += listOf("-af", buildAtempoChain(job.speedFactor))
                    }
                    val (_, _, audioCodecArgs) = resolveAudioOutputSpec(
                        when {
                            targetContainer == ContainerFormat.WEBM -> AudioCodecOption.OPUS
                            targetContainer == ContainerFormat.MP3 -> AudioCodecOption.MP3
                            targetContainer == ContainerFormat.OPUS_OGG -> AudioCodecOption.OPUS
                            job.audioCodec == AudioCodecOption.MATCH_SOURCE -> AudioCodecOption.AAC
                            else -> job.audioCodec
                        },
                        effectiveAudioKbps
                    )
                    args += audioCodecArgs
                }

                if (targetContainer == ContainerFormat.MP4 || targetContainer == ContainerFormat.MOV) {
                    args += listOf("-movflags", "+faststart")
                }
                val activeDirectArg = directOutputArg
                if (activeDirectArg != null && activeDirectArg.startsWith("saf:") && directMuxer != null) {
                    args += listOf("-f", directMuxer)
                }
                args += (activeDirectArg ?: outputScratch!!.absolutePath)
                return args to canCopyVideo
            }

            directOutputArg = if (canDirectWrite) {
                storage.acquireFfmpegOutputArgOrNull(
                    explicitOutputUri = job.explicitOutputUri,
                    requiresSeekableContainer = isSeekableContainerExtension(targetContainer.extension)
                )
            } else null
            outputScratch = if (directOutputArg == null) storage.createScratchFile("tc_out", targetContainer.extension) else null

            val (firstArgs, canCopyVideo) = buildTrimArgs(1.0)
            executeFfmpeg(
                args = firstArgs,
                totalDurationMs = clipDurationMs,
                statusMessage = if (canCopyVideo) {
                    storage.getString(R.string.engine_status_remux_container, targetContainer.extension)
                } else {
                    storage.getString(R.string.engine_status_ffmpeg_sw_encode, targetContainer.extension)
                },
                isRemux = canCopyVideo,
                emitProgress = emitProgress
            )

            // Strict size cap verification pass: if output exceeded targetSizeBytes, retry once at 0.85x bitrate
            if (job.strictSizeCap &&
                job.targetSizeBytes != null &&
                targetPlan != null &&
                !targetPlan.alreadyFits &&
                outputScratch != null &&
                outputScratch.exists() &&
                outputScratch.length() > job.targetSizeBytes
            ) {
                outputScratch.delete()
                val (retryArgs, _) = buildTrimArgs(TargetSizeCalculator.STRICT_RETRY_MULTIPLIER)
                executeFfmpeg(
                    args = retryArgs,
                    totalDurationMs = clipDurationMs,
                    statusMessage = storage.getString(
                        R.string.engine_status_strict_cap_tighten,
                        MediaMetadataInfo.formatBytes(job.targetSizeBytes)
                    ),
                    isRemux = false,
                    emitProgress = emitProgress
                )
            }
            exportSucceeded = true

            val saved = if (directOutputArg != null && job.explicitOutputUri != null) {
                job.explicitOutputUri
            } else {
                storage.commitScratchFile(
                    scratchFile = outputScratch!!,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_${targetContainer.extension}",
                    extension = targetContainer.extension,
                    mimeType = targetContainer.mimeType
                )
            }
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.FFMPEG,
                    wasRemuxed = canCopyVideo
                )
            )
        } finally {
            if (!exportSucceeded && directOutputArg != null && job.explicitOutputUri != null) {
                storage.deletePartialOutputBestEffort(job.explicitOutputUri)
            }
            scratchInputs.forEach { runCatching { it.delete() } }
            outputScratch?.delete()
        }
    }

    private suspend fun runSplitFallback(
        job: MediaJob.Split,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val inputScratch = storage.copyUriToScratchFile(job.inputUri, "spl_in", meta.containerExtension)
        val outExt = if (meta.hasVideo) "mp4" else "m4a"
        val outMime = if (meta.hasVideo) "video/mp4" else "audio/mp4"
        val savedUris = mutableListOf<Uri>()

        try {
            val total = job.segments.size
            job.segments.forEachIndexed { idx, seg ->
                val outScratch = storage.createScratchFile("spl_${idx + 1}", outExt)
                try {
                    val args = listOf(
                        "-y",
                        "-ss", formatSeconds(seg.startMs),
                        "-t", formatSeconds(seg.durationMs.coerceAtLeast(250L)),
                        "-i", inputScratch.absolutePath,
                        "-c:v", "libx264", "-preset", "veryfast", "-crf", "21", "-pix_fmt", "yuv420p",
                        "-c:a", "aac", "-b:a", "192k",
                        "-movflags", "+faststart",
                        outScratch.absolutePath
                    )
                    val startPct = (idx * 100) / total
                    val endPct = (((idx + 1) * 100) / total).coerceAtMost(99)
                    executeFfmpeg(
                        args = args,
                        totalDurationMs = seg.durationMs.coerceAtLeast(500L),
                        statusMessage = storage.getString(R.string.engine_status_split_part, idx + 1, total),
                        progressRange = startPct..endPct,
                        emitProgress = emitProgress
                    )
                    savedUris += storage.commitScratchFile(
                        scratchFile = outScratch,
                        explicitTargetUri = if (total == 1) job.explicitOutputUri else null,
                        suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_part${idx + 1}",
                        extension = outExt,
                        mimeType = outMime
                    )
                } finally {
                    outScratch.delete()
                }
            }
            emitProgress(
                MediaProgress.Success(
                    outputUri = savedUris.first(),
                    additionalOutputUris = savedUris.drop(1),
                    engineUsed = EngineType.FFMPEG
                )
            )
        } finally {
            inputScratch.delete()
        }
    }

    private suspend fun runMergeFallback(
        job: MediaJob.Merge,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        mergeExecutor.execute(job, emitProgress)
    }

    private suspend fun runFrameGrabFallback(
        job: MediaJob.FrameGrab,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val scratchInputs = mutableListOf<File>()
        val ext = job.format.extension
        val mime = if (job.format == FrameImageFormat.PNG) "image/png" else "image/jpeg"
        val outputScratch = storage.createScratchFile("fg_out", ext)

        try {
            val inputArg = storage.acquireFfmpegInputArg(job.inputUri, "fg_in", meta.containerExtension, scratchInputs)
            val args = listOf(
                "-y",
                "-ss", formatSeconds(job.timestampMs),
                "-i", inputArg,
                "-frames:v", "1",
                outputScratch.absolutePath
            )
            executeFfmpeg(
                args = args,
                totalDurationMs = 1000L,
                statusMessage = storage.getString(R.string.engine_status_ffmpeg_frame_grab),
                emitProgress = emitProgress
            )
            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_frame",
                extension = ext,
                mimeType = mime
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            scratchInputs.forEach { runCatching { it.delete() } }
            outputScratch.delete()
        }
    }

    private suspend fun runImageConvertFallback(
        inputUri: Uri,
        outputFormat: ImageOutputFormat,
        quality: Int,
        maxDimensionPx: Int?,
        stripExif: Boolean,
        explicitOutputUri: Uri?,
        suffix: String,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(inputUri)
        val inputScratch = storage.copyUriToScratchFile(inputUri, "img_in", meta.containerExtension)
        val outputScratch = storage.createScratchFile("img_out", outputFormat.extension)

        try {
            val args = mutableListOf("-y", "-i", inputScratch.absolutePath)
            if (maxDimensionPx != null && maxDimensionPx > 64) {
                args += listOf(
                    "-vf",
                    "scale='min($maxDimensionPx,iw)':'min($maxDimensionPx,ih)':force_original_aspect_ratio=decrease"
                )
            }
            if (stripExif) {
                args += listOf("-map_metadata", "-1")
            }
            when (outputFormat) {
                ImageOutputFormat.JPEG -> {
                    val qScale = (31 - ((quality.coerceIn(1, 100) * 29) / 100)).coerceIn(2, 31)
                    args += listOf("-q:v", qScale.toString())
                }
                ImageOutputFormat.PNG -> {
                    args += listOf("-c:v", "png")
                }
                ImageOutputFormat.WEBP -> {
                    args += listOf("-c:v", "libwebp", "-q:v", quality.coerceIn(1, 100).toString())
                }
                ImageOutputFormat.WEBP_LOSSLESS -> {
                    args += listOf("-c:v", "libwebp", "-lossless", "1", "-q:v", "100")
                }
                ImageOutputFormat.HEIC -> {
                    val crf = (51 - ((quality.coerceIn(1, 100) * 35) / 100)).coerceIn(14, 42)
                    args += listOf("-c:v", "libx265", "-crf", crf.toString(), "-tag:v", "hvc1", "-pix_fmt", "yuv420p", "-f", "heif")
                }
                ImageOutputFormat.AVIF -> {
                    val crf = (63 - ((quality.coerceIn(1, 100) * 45) / 100)).coerceIn(16, 48)
                    args += listOf("-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2", "-c:v", "libaom-av1", "-still-picture", "1", "-cpu-used", "6", "-crf", crf.toString(), "-b:v", "0", "-pix_fmt", "yuv420p")
                }
                ImageOutputFormat.JXL -> {
                    args += listOf("-c:v", "libjxl", "-distance", ((100 - quality.coerceIn(1, 100)) * 0.1f).toString())
                }
                ImageOutputFormat.TIFF -> {
                    args += listOf("-c:v", "tiff", "-compression_algo", "lzw")
                }
                ImageOutputFormat.BMP -> {
                    args += listOf("-c:v", "bmp")
                }
            }
            args += listOf("-frames:v", "1", outputScratch.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = 1000L,
                statusMessage = storage.getString(R.string.engine_status_img_encode_fmt, outputFormat.label),
                emitProgress = emitProgress
            )

            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_$suffix",
                extension = outputFormat.extension,
                mimeType = outputFormat.mimeType
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            inputScratch.delete()
            outputScratch.delete()
        }
    }

    private suspend fun runFrameImageFallback(
        job: MediaJob.FrameImage,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val inputScratch = storage.copyUriToScratchFile(job.inputUri, "fimg_in", meta.containerExtension)
        val outputScratch = storage.createScratchFile("fimg_out", job.outputFormat.extension)

        try {
            val args = mutableListOf("-y", "-i", inputScratch.absolutePath)
            val ratio = job.aspectRatioPreset.ratioWidthToHeight
            if (ratio != null) {
                val outH = 1440
                val outW = (((outH * ratio).toInt() / 2) * 2).coerceAtLeast(16)
                val blur = job.blurBackgroundRadius.coerceIn(5, 40)
                val complex =
                    "[0:v]split=2[bg][fg];" +
                        "[bg]scale=$outW:$outH:force_original_aspect_ratio=increase,crop=$outW:$outH,boxblur=$blur:2[bgb];" +
                        "[fg]scale=$outW:$outH:force_original_aspect_ratio=decrease[fgs];" +
                        "[bgb][fgs]overlay=(W-w)/2:(H-h)/2"
                args += listOf("-filter_complex", complex)
            }
            if (job.stripExif) {
                args += listOf("-map_metadata", "-1")
            }
            args += listOf("-frames:v", "1", outputScratch.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = 1000L,
                statusMessage = storage.getString(R.string.engine_status_img_decode_frame),
                emitProgress = emitProgress
            )
            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_framed",
                extension = job.outputFormat.extension,
                mimeType = job.outputFormat.mimeType
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            inputScratch.delete()
            outputScratch.delete()
        }
    }

    private suspend fun runStripExifFallback(
        job: MediaJob.StripExif,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val ext = meta.containerExtension.ifBlank { "jpg" }
        val mime = meta.containerMimeType ?: "image/jpeg"
        val inputScratch = storage.copyUriToScratchFile(job.inputUri, "exif_in", ext)
        val outputScratch = storage.createScratchFile("exif_out", ext)
        try {
            val args = listOf(
                "-y",
                "-i", inputScratch.absolutePath,
                "-map_metadata", "-1",
                "-frames:v", "1",
                outputScratch.absolutePath
            )
            executeFfmpeg(
                args = args,
                totalDurationMs = 1000L,
                statusMessage = storage.getString(R.string.engine_status_img_strip_exif),
                emitProgress = emitProgress
            )
            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_clean",
                extension = ext,
                mimeType = mime
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            inputScratch.delete()
            outputScratch.delete()
        }
    }

    private suspend fun runPhotoSlideshowFallback(
        job: MediaJob.PhotoSlideshow,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        if (job.transition != SlideshowTransition.NONE && job.imageUris.size >= 2) {
            studioExecutor.runPhotoSlideshowWithXfade(job, emitProgress)
            return
        }
        require(job.imageUris.isNotEmpty()) { "Photo slideshow requires at least 1 photo." }
        val imageFiles = mutableListOf<File>()
        val listFile = storage.createScratchFile("slide_concat", "txt")
        var audioScratch: File? = null
        val outputScratch = storage.createScratchFile("slide_out", "mp4")

        val slideSec = (job.slideDurationMs.coerceIn(500L, 30_000L)) / 1000.0
        val totalDurationMs = job.slideDurationMs * job.imageUris.size
        val ratio = job.aspectRatioPreset.ratioWidthToHeight ?: (16f / 9f)
        val outH = (job.targetHeightPx.coerceIn(360, 2160) / 2) * 2
        val outW = (((outH * ratio).toInt() / 2) * 2).coerceAtLeast(16)

        try {
            job.imageUris.forEachIndexed { idx, uri ->
                val ext = storage.resolveExtension(uri, "jpg")
                imageFiles += storage.copyUriToScratchFile(uri, "slide_$idx", ext)
            }
            val concatLines = buildString {
                imageFiles.forEach { f ->
                    val safe = f.absolutePath.replace("'", "'\\''")
                    appendLine("file '$safe'")
                    appendLine(String.format(Locale.US, "duration %.3f", slideSec))
                }
                // FFmpeg concat demuxer requires repeating the final image entry so its duration is honored
                val lastSafe = imageFiles.last().absolutePath.replace("'", "'\\''")
                appendLine("file '$lastSafe'")
            }
            listFile.writeText(concatLines)

            val args = mutableListOf(
                "-y",
                "-f", "concat",
                "-safe", "0",
                "-i", listFile.absolutePath
            )
            if (job.audioTrackUri != null) {
                audioScratch = storage.copyUriToScratchFile(job.audioTrackUri, "slide_aud", "m4a")
                if (job.loopAudio) {
                    args += listOf("-stream_loop", "-1")
                }
                args += listOf("-i", audioScratch.absolutePath)
                args += listOf("-map", "0:v:0", "-map", "1:a:0", "-shortest")
            }
            args += listOf(
                "-vf", "scale=$outW:$outH:force_original_aspect_ratio=decrease,pad=$outW:$outH:(ow-iw)/2:(oh-ih)/2:black,fps=30,format=yuv420p",
                "-c:v", "libx264", "-preset", "medium", "-crf", "21",
                "-pix_fmt", "yuv420p"
            )
            if (job.audioTrackUri != null) {
                args += listOf("-c:a", "aac", "-b:a", "192k")
            }
            args += listOf("-movflags", "+faststart", outputScratch.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = totalDurationMs.coerceAtLeast(1000L),
                statusMessage = storage.getString(
                    R.string.engine_status_slideshow_encode,
                    job.imageUris.size
                ),
                emitProgress = emitProgress
            )
            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "slideshow_${job.imageUris.size}photos",
                extension = "mp4",
                mimeType = "video/mp4"
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            imageFiles.forEach { it.delete() }
            listFile.delete()
            audioScratch?.delete()
            outputScratch.delete()
        }
    }

    private suspend fun runRepairMedia(
        job: MediaJob.RepairMedia,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val fileName = storage.resolveDisplayName(job.inputUri).ifBlank { "damaged_media" }
        val rawExt = storage.resolveExtension(job.inputUri, "bin")
        val inputScratch = storage.copyUriToScratchFile(job.inputUri, "rep_in", rawExt)

        if (inputScratch.length() <= 0L) {
            inputScratch.delete()
            throw ZeroByteMediaException(fileName)
        }

        val sniff = MediaMagicSniffer.sniffFile(inputScratch)
        val effectiveMode = when (job.mode) {
            RepairMediaMode.AUTO_DETECT -> when {
                sniff.isImage || rawExt in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif", "bmp", "tif", "tiff") ->
                    RepairMediaMode.IMAGE_REPAIR
                sniff.detectedExtension == "mp3" || rawExt == "mp3" ->
                    RepairMediaMode.AUDIO_MP3_XING
                sniff.detectedExtension == "wav" || rawExt == "wav" ->
                    RepairMediaMode.AUDIO_UNFINALIZED_WAV
                sniff.isAudio || rawExt in setOf("m4a", "aac", "ogg", "opus", "flac") ->
                    RepairMediaMode.AUDIO_DEEP_SALVAGE
                else -> RepairMediaMode.VIDEO_QUICK_REMUX
            }
            else -> job.mode
        }

        try {
            val baseName = fileName.substringBeforeLast('.').ifBlank { "media" }
            when (effectiveMode) {
                RepairMediaMode.IMAGE_REPAIR -> {
                    val outScratch = storage.createScratchFile("rep_img", "jpg")
                    try {
                        // First try magic-byte / tolerant FFmpeg pixel extraction stripping corrupt EXIF/ICC
                        val ffmpegAttempt = try {
                            executeFfmpeg(
                                args = listOf(
                                    "-y",
                                    "-err_detect", "ignore_err",
                                    "-i", inputScratch.absolutePath,
                                    "-map_metadata", "-1",
                                    "-frames:v", "1",
                                    "-q:v", "2",
                                    outScratch.absolutePath
                                ),
                                totalDurationMs = 1000L,
                                statusMessage = storage.getString(R.string.repair_status_rescuing_photo, sniff.labelUiText.asString(context)),
                                emitProgress = emitProgress
                            )
                            Result.success(Unit)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                        if (ffmpegAttempt.isFailure || !outScratch.exists() || outScratch.length() < 64L) {
                            // Fallback: tolerant Android BitmapFactory decode (recovers partial truncated JPEGs)
                            emitProgress(
                                MediaProgress.Running(
                                    percent = 55,
                                    isRemuxing = false,
                                    engine = EngineType.FFMPEG,
                                    statusMessage = storage.getString(R.string.repair_status_salvaging_scanlines)
                                )
                            )
                            val bmp = BitmapFactory.decodeFile(inputScratch.absolutePath)
                                ?: throw IllegalStateException("Photo pixel data is too damaged to recover.")
                            try {
                                outScratch.outputStream().use { out ->
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }
                        val saved = storage.commitScratchFile(
                            scratchFile = outScratch,
                            explicitTargetUri = job.explicitOutputUri,
                            suggestedBaseName = "${baseName}_repaired",
                            extension = "jpg",
                            mimeType = "image/jpeg"
                        )
                        val note = if (sniff.detectedExtension != null &&
                            !MediaMagicSniffer.extensionsCompatible(rawExt, sniff.detectedExtension)
                        ) {
                            storage.getString(
                                R.string.repair_recovered_ext_mismatch_warning,
                                rawExt,
                                sniff.labelUiText.asString(context)
                            )
                        } else {
                            storage.getString(R.string.repair_salvaged_image_warning)
                        }
                        emitProgress(
                            MediaProgress.Success(
                                outputUri = saved,
                                engineUsed = EngineType.FFMPEG,
                                warningMessage = note
                            )
                        )
                    } finally {
                        outScratch.delete()
                    }
                }

                RepairMediaMode.VIDEO_UNFINALIZED_MP4 -> {
                    val refUri = job.referenceVideoUri
                        ?: throw IllegalArgumentException("Unfinalized MP4 recovery requires a healthy reference video from the same device.")
                    emitProgress(
                        MediaProgress.Running(
                            percent = 12,
                            isRemuxing = false,
                            engine = EngineType.FFMPEG,
                            statusMessage = storage.getString(R.string.repair_status_mp4_scan)
                        )
                    )
                    val recoverer = UnfinalizedMp4Recoverer(context, storage)
                    val extracted = recoverer.extractVideoElementaryStream(inputScratch, refUri)
                    val outScratch = storage.createScratchFile("rep_moov", "mp4")
                    try {
                        val esFormat = if (extracted.isHevc) "hevc" else "h264"
                        executeFfmpeg(
                            args = listOf(
                                "-y",
                                "-r", extracted.fps.coerceIn(10, 120).toString(),
                                "-f", esFormat,
                                "-i", extracted.elementaryFile.absolutePath,
                                "-c:v", "copy",
                                "-movflags", "+faststart",
                                outScratch.absolutePath
                            ),
                            totalDurationMs = 10_000L,
                            statusMessage = storage.getString(R.string.repair_status_mp4_moov, extracted.extractedNalCount),
                            isRemux = true,
                            progressRange = 35..99,
                            emitProgress = emitProgress
                        )
                        val saved = storage.commitScratchFile(
                            scratchFile = outScratch,
                            explicitTargetUri = job.explicitOutputUri,
                            suggestedBaseName = "${baseName}_recovered",
                            extension = "mp4",
                            mimeType = "video/mp4"
                        )
                        emitProgress(
                            MediaProgress.Success(
                                outputUri = saved,
                                engineUsed = EngineType.FFMPEG,
                                wasRemuxed = true,
                                warningMessage = context.resources.getQuantityString(
                                    R.plurals.repair_recovered_nal_warning,
                                    extracted.extractedNalCount,
                                    extracted.extractedNalCount
                                )
                            )
                        )
                    } finally {
                        extracted.elementaryFile.delete()
                        outScratch.delete()
                    }
                }

                RepairMediaMode.VIDEO_QUICK_REMUX -> {
                    val outScratch = storage.createScratchFile("rep_vquick", "mp4")
                    val durMs = runCatching { inspector.inspect(job.inputUri).durationMs }.getOrDefault(10_000L).coerceAtLeast(1000L)
                    try {
                        val quickResult = try {
                            executeFfmpeg(
                                args = listOf(
                                    "-y",
                                    "-fflags", "+genpts+igndts+discardcorrupt",
                                    "-err_detect", "ignore_err",
                                    "-i", inputScratch.absolutePath,
                                    "-map", "0:v:0?",
                                    "-map", "0:a:0?",
                                    "-c", "copy",
                                    "-movflags", "+faststart",
                                    outScratch.absolutePath
                                ),
                                totalDurationMs = durMs,
                                statusMessage = storage.getString(R.string.repair_status_quick_remux),
                                isRemux = true,
                                emitProgress = emitProgress
                            )
                            Result.success(Unit)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                        if (quickResult.isSuccess && outScratch.exists() && outScratch.length() > 1024L) {
                            val saved = storage.commitScratchFile(
                                scratchFile = outScratch,
                                explicitTargetUri = job.explicitOutputUri,
                                suggestedBaseName = "${baseName}_repaired",
                                extension = "mp4",
                                mimeType = "video/mp4"
                            )
                            emitProgress(
                                MediaProgress.Success(
                                    outputUri = saved,
                                    engineUsed = EngineType.FFMPEG,
                                    wasRemuxed = true,
                                    warningMessage = storage.getString(R.string.repair_rebuilt_index_warning)
                                )
                            )
                        } else if (job.mode == RepairMediaMode.AUTO_DETECT) {
                            // Auto-detect seamlessly escalates to deep salvage when remux fails
                            outScratch.delete()
                            runVideoDeepSalvage(inputScratch, baseName, durMs, job.explicitOutputUri, emitProgress)
                        } else {
                            throw quickResult.exceptionOrNull()
                                ?: IllegalStateException("Quick remux produced empty output; try Deep Corrupt-Stream Salvage.")
                        }
                    } finally {
                        outScratch.delete()
                    }
                }

                RepairMediaMode.VIDEO_DEEP_SALVAGE -> {
                    val durMs = runCatching { inspector.inspect(job.inputUri).durationMs }.getOrDefault(10_000L).coerceAtLeast(1000L)
                    runVideoDeepSalvage(inputScratch, baseName, durMs, job.explicitOutputUri, emitProgress)
                }

                RepairMediaMode.AUDIO_MP3_XING -> {
                    val outScratch = storage.createScratchFile("rep_mp3", "mp3")
                    val durMs = runCatching { inspector.inspect(job.inputUri).durationMs }.getOrDefault(10_000L).coerceAtLeast(1000L)
                    try {
                        val remuxAttempt = try {
                            executeFfmpeg(
                                args = listOf(
                                    "-y",
                                    "-err_detect", "ignore_err",
                                    "-i", inputScratch.absolutePath,
                                    "-vn",
                                    "-c:a", "copy",
                                    "-write_xing", "1",
                                    outScratch.absolutePath
                                ),
                                totalDurationMs = durMs,
                                statusMessage = storage.getString(R.string.repair_status_mp3_xing),
                                isRemux = true,
                                emitProgress = emitProgress
                            )
                            Result.success(Unit)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                        if (remuxAttempt.isSuccess && outScratch.exists() && outScratch.length() > 256L) {
                            val saved = storage.commitScratchFile(
                                scratchFile = outScratch,
                                explicitTargetUri = job.explicitOutputUri,
                                suggestedBaseName = "${baseName}_repaired",
                                extension = "mp3",
                                mimeType = "audio/mpeg"
                            )
                            emitProgress(
                                MediaProgress.Success(
                                    outputUri = saved,
                                    engineUsed = EngineType.FFMPEG,
                                    wasRemuxed = true,
                                    warningMessage = storage.getString(R.string.repair_rebuilt_mp3_warning)
                                )
                            )
                        } else {
                            outScratch.delete()
                            runAudioDeepSalvage(inputScratch, baseName, durMs, job.explicitOutputUri, emitProgress)
                        }
                    } finally {
                        outScratch.delete()
                    }
                }

                RepairMediaMode.AUDIO_UNFINALIZED_WAV -> {
                    val outScratch = storage.createScratchFile("rep_wav", "wav")
                    try {
                        executeFfmpeg(
                            args = listOf(
                                "-y",
                                "-ignore_length", "1",
                                "-i", inputScratch.absolutePath,
                                "-c:a", "pcm_s16le",
                                outScratch.absolutePath
                            ),
                            totalDurationMs = 10_000L,
                            statusMessage = storage.getString(R.string.repair_status_wav),
                            emitProgress = emitProgress
                        )
                        val saved = storage.commitScratchFile(
                            scratchFile = outScratch,
                            explicitTargetUri = job.explicitOutputUri,
                            suggestedBaseName = "${baseName}_repaired",
                            extension = "wav",
                            mimeType = "audio/wav"
                        )
                        emitProgress(
                            MediaProgress.Success(
                                outputUri = saved,
                                engineUsed = EngineType.FFMPEG,
                                warningMessage = storage.getString(R.string.repair_rebuilt_wav_warning)
                            )
                        )
                    } finally {
                        outScratch.delete()
                    }
                }

                RepairMediaMode.AUDIO_DEEP_SALVAGE -> {
                    val durMs = runCatching { inspector.inspect(job.inputUri).durationMs }.getOrDefault(10_000L).coerceAtLeast(1000L)
                    runAudioDeepSalvage(inputScratch, baseName, durMs, job.explicitOutputUri, emitProgress)
                }

                else -> Unit
            }
        } finally {
            inputScratch.delete()
        }
    }

    private suspend fun runVideoDeepSalvage(
        inputScratch: File,
        baseName: String,
        estimatedDurationMs: Long,
        explicitOutputUri: Uri?,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val outScratch = storage.createScratchFile("rep_vdeep", "mp4")
        try {
            executeFfmpeg(
                args = listOf(
                    "-y",
                    "-fflags", "+genpts+igndts+discardcorrupt",
                    "-err_detect", "ignore_err",
                    "-i", inputScratch.absolutePath,
                    "-map", "0:v:0?",
                    "-map", "0:a:0?",
                    "-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2",
                    "-c:v", "libx264", "-preset", "veryfast", "-crf", "22", "-pix_fmt", "yuv420p",
                    "-c:a", "aac", "-b:a", "192k",
                    "-movflags", "+faststart",
                    outScratch.absolutePath
                ),
                totalDurationMs = estimatedDurationMs,
                statusMessage = storage.getString(R.string.repair_status_video_deep),
                emitProgress = emitProgress
            )
            val saved = storage.commitScratchFile(
                scratchFile = outScratch,
                explicitTargetUri = explicitOutputUri,
                suggestedBaseName = "${baseName}_salvaged",
                extension = "mp4",
                mimeType = "video/mp4"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.FFMPEG,
                    warningMessage = storage.getString(R.string.repair_salvaged_video_warning)
                )
            )
        } finally {
            outScratch.delete()
        }
    }

    private suspend fun runAudioDeepSalvage(
        inputScratch: File,
        baseName: String,
        estimatedDurationMs: Long,
        explicitOutputUri: Uri?,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val outScratch = storage.createScratchFile("rep_adeep", "m4a")
        try {
            executeFfmpeg(
                args = listOf(
                    "-y",
                    "-fflags", "+discardcorrupt",
                    "-err_detect", "ignore_err",
                    "-i", inputScratch.absolutePath,
                    "-vn",
                    "-c:a", "aac", "-b:a", "192k",
                    "-movflags", "+faststart",
                    outScratch.absolutePath
                ),
                totalDurationMs = estimatedDurationMs,
                statusMessage = storage.getString(R.string.repair_status_audio_deep),
                emitProgress = emitProgress
            )
            val saved = storage.commitScratchFile(
                scratchFile = outScratch,
                explicitTargetUri = explicitOutputUri,
                suggestedBaseName = "${baseName}_salvaged",
                extension = "m4a",
                mimeType = "audio/mp4"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.FFMPEG,
                    warningMessage = storage.getString(R.string.repair_salvaged_audio_warning)
                )
            )
        } finally {
            outScratch.delete()
        }
    }

    private suspend fun runStripTracks(
        job: MediaJob.StripTracks,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val hasSubs = job.keepSubtitleTrackIndices.isNotEmpty()
        val outExt = when {
            !job.keepVideo && job.keepAudioTrackIndices.isNotEmpty() -> "m4a"
            hasSubs -> "mkv"
            meta.containerExtension in setOf("mp4", "mkv", "mov", "webm") -> meta.containerExtension
            else -> "mkv"
        }
        val outMime = when (outExt) {
            "m4a" -> "audio/mp4"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            else -> "video/x-matroska"
        }
        val scratchInputs = mutableListOf<File>()
        val directMuxer = streamableMuxerForExtension(outExt)
        var directOutputArg: String? = null
        var outScratch: File? = null
        var exportSucceeded = false

        try {
            val inputArg = storage.acquireFfmpegInputArg(job.inputUri, "strip_in", meta.containerExtension, scratchInputs)
            directOutputArg = if (directMuxer != null) {
                storage.acquireFfmpegOutputArgOrNull(
                    explicitOutputUri = job.explicitOutputUri,
                    requiresSeekableContainer = isSeekableContainerExtension(outExt)
                )
            } else null
            outScratch = if (directOutputArg == null) storage.createScratchFile("strip_out", outExt) else null
            val args = mutableListOf("-y", "-i", inputArg)
            if (job.keepVideo) {
                args += listOf("-map", "0:v:0?")
            }
            job.keepAudioTrackIndices.distinct().forEach { idx ->
                args += listOf("-map", "0:a:$idx?")
            }
            job.keepSubtitleTrackIndices.distinct().forEach { idx ->
                args += listOf("-map", "0:s:$idx?")
            }
            args += listOf("-c", "copy")
            if (outExt == "mp4" || outExt == "mov" || outExt == "m4a") {
                args += listOf("-movflags", "+faststart")
            }
            if (directOutputArg != null && directOutputArg.startsWith("saf:") && directMuxer != null) {
                args += listOf("-f", directMuxer)
            }
            args += (directOutputArg ?: outScratch!!.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = meta.durationMs.coerceAtLeast(1000L),
                statusMessage = storage.getString(R.string.engine_status_ffmpeg_strip_tracks),
                isRemux = true,
                emitProgress = emitProgress
            )
            exportSucceeded = true
            val saved = if (directOutputArg != null && job.explicitOutputUri != null) {
                job.explicitOutputUri
            } else {
                storage.commitScratchFile(
                    scratchFile = outScratch!!,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_tracks",
                    extension = outExt,
                    mimeType = outMime
                )
            }
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.FFMPEG,
                    wasRemuxed = true
                )
            )
        } finally {
            if (!exportSucceeded && directOutputArg != null && job.explicitOutputUri != null) {
                storage.deletePartialOutputBestEffort(job.explicitOutputUri)
            }
            scratchInputs.forEach { runCatching { it.delete() } }
            outScratch?.delete()
        }
    }

    private suspend fun runShiftAudioSync(
        job: MediaJob.ShiftAudioSync,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val outExt = if (meta.containerExtension in setOf("mp4", "mkv", "mov")) {
            meta.containerExtension
        } else "mp4"
        val outMime = when (outExt) {
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            else -> "video/mp4"
        }
        val scratchInputs = mutableListOf<File>()
        val directMuxer = streamableMuxerForExtension(outExt)
        var directOutputArg: String? = null
        var outScratch: File? = null
        var exportSucceeded = false

        try {
            val inputArg0 = storage.acquireFfmpegInputArg(job.inputUri, "sync_in", meta.containerExtension, scratchInputs)
            val inputArg1 = if (inputArg0.startsWith("saf:")) {
                storage.resolveFfmpegReadParameter(job.inputUri)
                    ?: storage.copyUriToScratchFile(job.inputUri, "sync_in_2", meta.containerExtension)
                        .also { scratchInputs += it }
                        .absolutePath
            } else {
                inputArg0
            }
            directOutputArg = if (directMuxer != null) {
                storage.acquireFfmpegOutputArgOrNull(
                    explicitOutputUri = job.explicitOutputUri,
                    requiresSeekableContainer = isSeekableContainerExtension(outExt)
                )
            } else null
            outScratch = if (directOutputArg == null) storage.createScratchFile("sync_out", outExt) else null
            val offsetSec = String.format(Locale.US, "%.3f", job.audioOffsetMs / 1000.0)
            val args = mutableListOf(
                "-y",
                "-i", inputArg0,
                "-itsoffset", offsetSec,
                "-i", inputArg1,
                "-map", "0:v?",
                "-map", "1:a?",
                "-map", "0:s?",
                "-c", "copy"
            )
            if (outExt == "mp4" || outExt == "mov") {
                args += listOf("-movflags", "+faststart")
            }
            if (directOutputArg != null && directOutputArg.startsWith("saf:") && directMuxer != null) {
                args += listOf("-f", directMuxer)
            }
            args += (directOutputArg ?: outScratch!!.absolutePath)

            executeFfmpeg(
                args = args,
                totalDurationMs = meta.durationMs.coerceAtLeast(1000L),
                statusMessage = storage.getString(
                    R.string.engine_status_ffmpeg_audio_sync,
                    if (job.audioOffsetMs >= 0) "+${job.audioOffsetMs}" else "${job.audioOffsetMs}"
                ),
                isRemux = true,
                emitProgress = emitProgress
            )
            exportSucceeded = true
            val saved = if (directOutputArg != null && job.explicitOutputUri != null) {
                job.explicitOutputUri
            } else {
                storage.commitScratchFile(
                    scratchFile = outScratch!!,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_synced",
                    extension = outExt,
                    mimeType = outMime
                )
            }
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.FFMPEG,
                    wasRemuxed = true
                )
            )
        } finally {
            if (!exportSucceeded && directOutputArg != null && job.explicitOutputUri != null) {
                storage.deletePartialOutputBestEffort(job.explicitOutputUri)
            }
            scratchInputs.forEach { runCatching { it.delete() } }
            outScratch?.delete()
        }
    }

    private fun resolveAudioOutputSpec(
        codec: AudioCodecOption,
        bitrateKbps: Int
    ): Triple<String, String, List<String>> {
        val br = "${bitrateKbps.coerceIn(64, 320)}k"
        return when (codec) {
            AudioCodecOption.MP3 -> Triple("mp3", "audio/mpeg", listOf("-c:a", "libmp3lame", "-b:a", br))
            AudioCodecOption.OPUS -> Triple("ogg", "audio/ogg", listOf("-c:a", "libopus", "-b:a", br))
            else -> Triple("m4a", "audio/mp4", listOf("-c:a", "aac", "-b:a", br))
        }
    }

    private fun buildAtempoChain(speed: Float): String {
        var remaining = speed.coerceIn(0.25f, 4.0f).toDouble()
        val filters = mutableListOf<String>()
        while (remaining > 2.0) {
            filters += "atempo=2.0"
            remaining /= 2.0
        }
        while (remaining < 0.5) {
            filters += "atempo=0.5"
            remaining /= 0.5
        }
        filters += String.format(Locale.US, "atempo=%.4f", remaining)
        return filters.joinToString(",")
    }

    private fun formatSeconds(ms: Long): String {
        return String.format(Locale.US, "%.3f", ms.coerceAtLeast(0L) / 1000.0)
    }

    private fun escapeFilterPath(path: String): String {
        return path
            .replace("\\", "\\\\")
            .replace(":", "\\:")
            .replace("'", "\\'")
    }

    private suspend fun executeFfmpeg(
        args: List<String>,
        totalDurationMs: Long,
        statusMessage: String,
        isRemux: Boolean = false,
        progressRange: IntRange = 0..99,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        runFfmpegSessionFlow(args, totalDurationMs, statusMessage, isRemux, progressRange).collect {
            emitProgress(it)
        }
    }

    private fun runFfmpegSessionFlow(
        args: List<String>,
        totalDurationMs: Long,
        statusMessage: String,
        isRemux: Boolean,
        progressRange: IntRange
    ): Flow<MediaProgress> = callbackFlow {
        trySend(
            MediaProgress.Running(
                percent = progressRange.first,
                isRemuxing = isRemux,
                engine = EngineType.FFMPEG,
                statusMessage = statusMessage
            )
        )

        var activeSessionId: Long? = null
        val recentLogs = ArrayDeque<String>(24)

        val statsListener: (Statistics) -> Unit = { stats ->
            if (totalDurationMs > 0L && stats.time > 0.0) {
                val rawFraction = (stats.time / totalDurationMs.toDouble()).coerceIn(0.0, 1.0)
                val mappedPct = progressRange.first +
                    ((progressRange.last - progressRange.first) * rawFraction).toInt()
                trySend(
                    MediaProgress.Running(
                        percent = mappedPct.coerceIn(progressRange.first, progressRange.last),
                        isRemuxing = isRemux,
                        engine = EngineType.FFMPEG,
                        statusMessage = statusMessage
                    )
                )
            }
        }

        val session: FFmpegSession = FFmpegKit.executeWithArgumentsAsync(
            args.toTypedArray(),
            { completedSession ->
                val rc = completedSession.returnCode
                when {
                    ReturnCode.isSuccess(rc) -> close()
                    ReturnCode.isCancel(rc) -> close(CancellationException("FFmpeg session cancelled"))
                    else -> {
                        val allLines = synchronized(recentLogs) { recentLogs.toList() }
                        val meaningfulLastLine = allLines
                            .asReversed()
                            .firstOrNull { line ->
                                val lower = line.lowercase(Locale.US)
                                line.isNotBlank() &&
                                    !lower.startsWith("frame=") &&
                                    !lower.startsWith("size=")
                            }
                            ?: completedSession.failStackTrace
                        val tail = allLines.takeLast(12).joinToString("\n")
                            .ifBlank { completedSession.output.orEmpty().takeLast(600) }
                        close(
                            FfmpegExecutionException(
                                returnCode = rc?.value ?: -1,
                                lastErrorLine = meaningfulLastLine,
                                fullLogTail = tail
                            )
                        )
                    }
                }
            },
            { log ->
                val line = log.message?.trim().orEmpty()
                if (line.isNotBlank()) {
                    synchronized(recentLogs) {
                        if (recentLogs.size >= 24) recentLogs.removeFirst()
                        recentLogs.addLast(line)
                    }
                }
            },
            { stats -> statsListener(stats) }
        )

        activeSessionId = session.sessionId

        awaitClose {
            activeSessionId.let { id ->
                runCatching { FFmpegKit.cancel(id) }
            }
            FfmpegCancelableRunner.awaitSessionSettlementBounded(session)
        }
    }
}
