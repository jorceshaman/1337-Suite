package com.danielsapps.suite1337.core.media

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.text.iterator

/**
 * Unified FFmpeg (`full-gpl`) execution engine for [MediaJob.StudioExport],
 * [MediaJob.CustomFfmpegCommand], and `xfade` [MediaJob.PhotoSlideshow].
 */
internal class StudioFfmpegExecutor(
    private val context: Context,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val executeFfmpeg: suspend (
        args: List<String>,
        totalDurationMs: Long,
        statusMessage: String,
        isRemux: Boolean,
        progressRange: IntRange,
        emitProgress: suspend (MediaProgress) -> Unit
    ) -> Unit,
    private val lutRepository: com.danielsapps.suite1337.core.studio.color.LutRepository? = null
) {

    private fun streamableMuxerForExtension(ext: String): String? = when (ext.lowercase(Locale.US).trimStart('.')) {
        "gif" -> "gif"
        "mp3" -> "mp3"
        "ogg", "opus" -> "ogg"
        "ts", "m2ts" -> "mpegts"
        else -> null
    }

    private fun isSeekableContainerExtension(ext: String): Boolean =
        ext.lowercase(Locale.US).trimStart('.') !in setOf("gif", "mp3", "ogg", "opus", "ts", "m2ts")

    suspend fun runStudioExport(
        job: MediaJob.StudioExport,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val streamInspector = MediaStreamInspector(context, inspector)
        val meta = streamInspector.inspectStreams(job.inputUri, job.soundFontPath)
        val tempFiles = mutableListOf<File>()

        val directLocalFile = storage.resolveLocalFileOrNull(job.inputUri)?.takeIf { it.canRead() }
        var cachedInputScratch: File? = null
        suspend fun ensureInputScratch(): File {
            if (directLocalFile != null) return directLocalFile
            cachedInputScratch?.let { return it }
            return storage.copyUriToScratchFile(job.inputUri, "studio_in", meta.containerExtension).also {
                cachedInputScratch = it
                tempFiles += it
            }
        }

        val isAudioOnlyOutput = job.isAudioOnlyOutput || (!meta.hasVideo && job.coverImageToVideoUri == null)
        val outExt = job.container.extension
        val outMime = job.container.mimeType
        val directMuxer = if (!job.strictSizeCap) streamableMuxerForExtension(outExt) else null
        var directOutputArg: String? = null
        var outputScratch: File? = null
        var exportSucceeded = false

        try {
            // Step 1: Pre-render tracker modules (.xm/.it/.s3m/.mod) or MIDI (.mid) to WAV via LibVLC --sout.
            // LibVLC and libass (`subtitles=` burn-in) require a real POSIX path rather than `saf:...`.
            val needsTrackerPreRender = meta.isTrackerOrMidi ||
                LibVlcAudioRenderer.requiresLibVlcPreRender(meta.containerExtension, job.inputUri)
            val needsEmbeddedSubPosixPath = !isAudioOnlyOutput && meta.hasVideo &&
                job.subtitleAction == StudioSubtitleAction.BURN_IN && job.externalSubtitleUri == null

            val fixedPrimaryPath: String? = when {
                needsTrackerPreRender -> {
                    emitProgress(
                        MediaProgress.Running(
                            percent = 6,
                            isRemuxing = false,
                            engine = EngineType.FFMPEG,
                            statusMessage = storage.getString(
                                R.string.engine_status_ffmpeg_tracker,
                                meta.containerExtension.uppercase(Locale.US)
                            )
                        )
                    )
                    val inputFile = ensureInputScratch()
                    val renderedWav = storage.createScratchFile("vlc_studio", "wav")
                    tempFiles += renderedWav
                    val okNative = com.danielsapps.suite1337.core.music.synth.SuiteSynthNativeBridge.renderFileToWav(
                        context = context,
                        inputFile = inputFile,
                        outputWavFile = renderedWav,
                        soundFontPath = job.soundFontPath
                    )
                    val ok = if (okNative) true else LibVlcAudioRenderer.renderToWav(
                        context = context,
                        inputFile = inputFile,
                        outputWavFile = renderedWav,
                        soundFontPath = job.soundFontPath
                    )
                    if (ok) renderedWav.absolutePath else inputFile.absolutePath
                }
                directLocalFile != null -> directLocalFile.absolutePath
                needsEmbeddedSubPosixPath -> ensureInputScratch().absolutePath
                else -> null
            }

            // Acquire a fresh SAF read parameter per FFmpeg session because `saf:...` descriptors
            // close as soon as the session exits (needed for vidstab Pass 1+2 and size-cap retries).
            suspend fun acquirePrimaryInputArg(): String =
                fixedPrimaryPath
                    ?: storage.resolveFfmpegReadParameter(job.inputUri)
                    ?: ensureInputScratch().absolutePath

            // Compute active kept segments & duration
            val totalDurMs = meta.durationMs.coerceAtLeast(1000L)
            val segments = job.keptSegments
                .filter { it.endMs > it.startMs + 50L }
                .sortedBy { it.startMs }
            val hasMultiCut = segments.size > 1
            val singleCut = segments.singleOrNull()
            val rawKeptDurationMs = if (segments.isEmpty()) {
                totalDurMs
            } else {
                segments.sumOf { it.durationMs }.coerceAtLeast(500L)
            }
            val effectiveSpeed = if (isAudioOnlyOutput) job.audioTempo.coerceIn(0.5f, 2.0f) else job.speedFactor.coerceIn(0.25f, 4.0f)
            val finalDurationMs = ((rawKeptDurationMs / effectiveSpeed).toLong().coerceAtLeast(500L)) *
                if (!isAudioOnlyOutput && job.reverseMode == ReverseMode.BOOMERANG) 2L else 1L

            // Special path: Animated GIF / WebP from Studio
            if (job.container.isAnimatedImage && meta.hasVideo) {
                val animOutputScratch = storage.createScratchFile("studio_out", outExt).also { tempFiles += it }
                runAnimatedStudioExport(
                    job = job,
                    meta = meta,
                    inputPath = acquirePrimaryInputArg(),
                    outputScratch = animOutputScratch,
                    segments = segments,
                    clipDurationMs = finalDurationMs,
                    emitProgress = emitProgress
                )
                val saved = storage.commitScratchFile(
                    scratchFile = animOutputScratch,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_anim",
                    extension = outExt,
                    mimeType = outMime,
                    toolLabel = outExt
                )
                emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
                return
            }

            // Acquire direct SAF write arg only after the animated early-return branch so we never
            // leak an unused FFmpegKitConfig.getSafParameterForWrite descriptor slot.
            directOutputArg = if (directMuxer != null) {
                storage.acquireFfmpegOutputArgOrNull(
                    explicitOutputUri = job.explicitOutputUri,
                    requiresSeekableContainer = isSeekableContainerExtension(outExt)
                )
            } else null
            outputScratch = if (directOutputArg == null) {
                storage.createScratchFile("studio_out", outExt).also { tempFiles += it }
            } else {
                null
            }

            // Copy auxiliary inputs (cover-to-video, watermark image, secondary audio, external subtitles, cover art)
            val coverToVideoFile = job.coverImageToVideoUri?.let { uri ->
                storage.copyUriToScratchFile(uri, "cover_vid", storage.resolveExtension(uri, "jpg"))
                    .also { tempFiles += it }
            }
            val watermarkImageFile = job.watermarkImageUri?.let { uri ->
                storage.copyUriToScratchFile(uri, "wm_img", storage.resolveExtension(uri, "png"))
                    .also { tempFiles += it }
            }
            val secondaryAudioFile = job.secondaryAudioUri?.let { uri ->
                storage.copyUriToScratchFile(uri, "mix_aud", storage.resolveExtension(uri, "m4a"))
                    .also { tempFiles += it }
            }
            val voiceoverAudioFile = job.voiceoverAudioUri?.let { uri ->
                storage.copyUriToScratchFile(uri, "vo_in", storage.resolveExtension(uri, "wav"))
                    .also { tempFiles += it }
            }
            val externalSubFile = job.externalSubtitleUri?.let { uri ->
                storage.copyUriToScratchFile(uri, "ext_sub", storage.resolveExtension(uri, "srt"))
                    .also { tempFiles += it }
            }
            val coverArtFile = job.coverArtImageUri?.let { uri ->
                storage.copyUriToScratchFile(uri, "art_img", storage.resolveExtension(uri, "jpg"))
                    .also { tempFiles += it }
            }

            // Optional Pass 1: libvidstab motion detection
            var transformsFile: File? = null
            if (!isAudioOnlyOutput && meta.hasVideo && job.stabilizeVideo && coverToVideoFile == null) {
                val trf = storage.createScratchFile("studio_stab", "trf").also { tempFiles += it }
                transformsFile = trf
                val pass1Args = mutableListOf("-y")
                if (singleCut != null && !hasMultiCut) {
                    if (singleCut.startMs > 0L) pass1Args += listOf("-ss", formatSeconds(singleCut.startMs))
                    pass1Args += listOf("-t", formatSeconds(singleCut.durationMs))
                }
                pass1Args += listOf(
                    "-i", acquirePrimaryInputArg(),
                    "-vf", "vidstabdetect=shakiness=${job.stabilizeShakiness.coerceIn(1, 10)}:accuracy=15:result='${escapeFilterPath(trf.absolutePath)}'",
                    "-f", "null",
                    "-"
                )
                executeFfmpeg(
                    pass1Args,
                    rawKeptDurationMs,
                    "Pass 1/2: Analyzing camera motion (libvidstab)…",
                    false,
                    5..42,
                    emitProgress
                )
            }

            // Compute target-size overrides if enabled
            val sourceShortSide = meta.videoStream?.let { minOf(it.displayWidth, it.displayHeight).takeIf { d -> d > 0 } }
            val videoTargetPlan = if (!isAudioOnlyOutput && job.targetSizeBytes != null && job.targetSizeBytes > 32 * 1024L) {
                TargetSizeCalculator.calculateVideoPlan(
                    sourceFileSizeBytes = meta.fileSizeBytes,
                    sourceDurationMs = totalDurMs,
                    selectedStartMs = 0L,
                    selectedEndMs = rawKeptDurationMs,
                    speedFactor = effectiveSpeed,
                    sourceShortSidePx = sourceShortSide,
                    targetMaxBytes = job.targetSizeBytes,
                    videoCodec = job.videoCodec,
                    muteAudio = job.audioCodec == AudioCodecOption.MUTE,
                    lockResolution = job.lockResolution,
                    requestedMaxShortSidePx = job.targetHeightPx,
                    hasVisualOrContainerChanges = true
                )
            } else null

            val audioTargetPlan = if (isAudioOnlyOutput && job.targetSizeBytes != null && job.targetSizeBytes > 16 * 1024L) {
                TargetSizeCalculator.calculateAudioPlan(
                    sourceFileSizeBytes = meta.fileSizeBytes,
                    sourceDurationMs = totalDurMs,
                    selectedStartMs = 0L,
                    selectedEndMs = rawKeptDurationMs,
                    targetMaxBytes = job.targetSizeBytes,
                    hasAudioFiltersOrFormatChange = true
                )
            } else null

            val effectiveVideoBitrateBps = when {
                videoTargetPlan != null && !videoTargetPlan.alreadyFits -> videoTargetPlan.recommendedVideoBitrateBps
                job.videoBitrateBps != null -> job.videoBitrateBps
                else -> null
            }
            val effectiveTargetHeight = videoTargetPlan?.takeIf { !it.alreadyFits }?.recommendedShortSidePx
                ?: job.targetHeightPx
            val effectiveAudioBitrateKbps = audioTargetPlan?.recommendedBitrateKbps
                ?: videoTargetPlan?.recommendedAudioBitrateKbps?.takeIf { it > 0 }
                ?: job.targetAudioBitrateKbps
            val effectiveSampleRateHz = job.targetAudioSampleRateHz ?: audioTargetPlan?.recommendedSampleRateHz

            val encodeProgressRange = if (transformsFile != null) 42..98 else 8..98

            // Stage a blended `.cube` file for FFmpeg lut3d when a 3D LUT is selected
            val preparedLutFile: File? = if (!isAudioOnlyOutput && !job.lutFilePath.isNullOrBlank() && job.lutIntensity > 0.005f) {
                val srcFile = File(job.lutFilePath)
                if (srcFile.isFile) {
                    val isCube = srcFile.extension.equals("cube", ignoreCase = true)
                    if (isCube && job.lutIntensity >= 0.999f) {
                        srcFile
                    } else {
                        val table = lutRepository?.loadTable(srcFile.absolutePath)
                            ?: runCatching { com.danielsapps.suite1337.core.studio.color.Lut3dParser.parse(srcFile) }.getOrNull()
                        if (table != null) {
                            storage.createScratchFile("lut_blend", "cube").also { blended ->
                                com.danielsapps.suite1337.core.studio.color.Lut3dProcessor.writeBlendedCubeFile(
                                    lut = table,
                                    intensity = job.lutIntensity,
                                    outFile = blended
                                )
                                tempFiles += blended
                            }
                        } else null
                    }
                } else null
            } else null

            val buildAndRun: suspend (Int?, IntRange, String) -> Boolean = { videoBpsOverride, range, status ->
                val activeDirectArg = directOutputArg
                val (rawArgs, isRemux) = buildStudioCommand(
                    job = job,
                    meta = meta,
                    primaryInputPath = acquirePrimaryInputArg(),
                    outputPath = activeDirectArg ?: outputScratch!!.absolutePath,
                    isAudioOnlyOutput = isAudioOnlyOutput,
                    segments = segments,
                    rawKeptDurationMs = rawKeptDurationMs,
                    coverToVideoFile = coverToVideoFile,
                    watermarkImageFile = watermarkImageFile,
                    secondaryAudioFile = secondaryAudioFile,
                    voiceoverAudioFile = voiceoverAudioFile,
                    externalSubFile = externalSubFile,
                    coverArtFile = coverArtFile,
                    transformsFile = transformsFile,
                    preparedLutFile = preparedLutFile,
                    effectiveVideoBitrateBps = videoBpsOverride,
                    effectiveTargetHeight = effectiveTargetHeight,
                    effectiveAudioBitrateKbps = effectiveAudioBitrateKbps,
                    effectiveSampleRateHz = effectiveSampleRateHz
                )
                val args = if (activeDirectArg != null && activeDirectArg.startsWith("saf:") && directMuxer != null && rawArgs.isNotEmpty()) {
                    rawArgs.dropLast(1) + listOf("-f", directMuxer, rawArgs.last())
                } else {
                    rawArgs
                }
                executeFfmpeg(args, finalDurationMs, status, isRemux, range, emitProgress)
                isRemux
            }

            val statusLabel = when {
                coverToVideoFile != null -> "Rendering cover-art video (${job.container.label})…"
                isAudioOnlyOutput -> "Processing audio (${job.container.label})…"
                transformsFile != null -> "Pass 2/2: Stabilizing & encoding (${job.container.label})…"
                job.hasVisualFilters || job.hasAudioFilters -> "Rendering Media Studio pipeline (${job.container.label})…"
                else -> "Exporting ${job.container.label}…"
            }

            var wasRemuxed = buildAndRun(effectiveVideoBitrateBps, encodeProgressRange, statusLabel)

            // Strict size cap safety retry (0.85x bitrate)
            val maxCap = job.targetSizeBytes
            if (job.strictSizeCap && maxCap != null && effectiveVideoBitrateBps != null && outputScratch != null && outputScratch.length() > maxCap) {
                val tighter = (effectiveVideoBitrateBps * TargetSizeCalculator.STRICT_RETRY_MULTIPLIER)
                    .toInt().coerceAtLeast(150_000)
                outputScratch.delete()
                wasRemuxed = buildAndRun(tighter, 50..99, "Strict size-cap retry to fit ${MediaMetadataInfo.formatBytes(maxCap)}…")
            }
            exportSucceeded = true

            val savedUri = if (directOutputArg != null && job.explicitOutputUri != null) {
                job.explicitOutputUri
            } else {
                storage.commitScratchFile(
                    scratchFile = outputScratch!!,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = meta.fileName.substringBeforeLast('.'),
                    extension = outExt,
                    mimeType = outMime,
                    resolutionLabel = effectiveTargetHeight?.let { "${it}p" },
                    codecLabel = if (isAudioOnlyOutput) job.audioCodec.name.lowercase(Locale.US) else job.videoCodec.name.lowercase(Locale.US),
                    toolLabel = if (isAudioOnlyOutput) "audio" else "studio"
                )
            }
            emitProgress(
                MediaProgress.Success(
                    outputUri = savedUri,
                    engineUsed = EngineType.FFMPEG,
                    wasRemuxed = wasRemuxed
                )
            )
        } finally {
            if (!exportSucceeded && directOutputArg != null && job.explicitOutputUri != null) {
                storage.deletePartialOutputBestEffort(job.explicitOutputUri)
            }
            tempFiles.forEach { runCatching { it.delete() } }
        }
    }

    private fun buildStudioCommand(
        job: MediaJob.StudioExport,
        meta: MediaMetadataInfo,
        primaryInputPath: String,
        outputPath: String,
        isAudioOnlyOutput: Boolean,
        segments: List<TimeRangeMs>,
        rawKeptDurationMs: Long,
        coverToVideoFile: File?,
        watermarkImageFile: File?,
        secondaryAudioFile: File?,
        voiceoverAudioFile: File? = null,
        externalSubFile: File?,
        coverArtFile: File?,
        transformsFile: File?,
        preparedLutFile: File? = null,
        effectiveVideoBitrateBps: Int?,
        effectiveTargetHeight: Int?,
        effectiveAudioBitrateKbps: Int,
        effectiveSampleRateHz: Int?
    ): Pair<List<String>, Boolean> {
        val args = mutableListOf("-y")
        val hasMultiCut = segments.size > 1
        val singleCut = segments.singleOrNull()
        val hasVideoInOutput = !isAudioOnlyOutput && (meta.hasVideo || coverToVideoFile != null)
        val hasAudioInOutput = job.audioCodec != AudioCodecOption.MUTE &&
            (meta.hasAudio || secondaryAudioFile != null || voiceoverAudioFile != null)

        val copyPlan = StudioStreamCopyPolicy.plan(
            StreamCopyInputs(
                hasVideoInOutput = hasVideoInOutput,
                hasAudioInOutput = hasAudioInOutput,
                hasMultiCut = hasMultiCut,
                hasCoverImageToVideo = coverToVideoFile != null,
                videoCodecIsOriginal = job.videoCodec == VideoCodecOption.MATCH_SOURCE,
                hasVisualFilters = job.hasVisualFilters,
                hasExplicitVideoBitrate = effectiveVideoBitrateBps != null,
                hasVideoQualityOverride = job.explicitVideoQuality,
                hasTargetHeight = effectiveTargetHeight != null,
                audioCodecIsOriginal = job.audioCodec == AudioCodecOption.MATCH_SOURCE,
                hasAudioFilters = job.hasAudioFilters,
                isTrackerOrMidi = meta.isTrackerOrMidi,
                hasSampleRateOverride = effectiveSampleRateHz != null,
                hasChannelOverride = job.targetAudioChannels != null,
                hasAudioBitrateOverride = job.explicitAudioBitrate
            )
        )
        val videoNeedsReencode = copyPlan.videoNeedsReencode
        val audioNeedsReencode = copyPlan.audioNeedsReencode

        val isPureRemux = copyPlan.isPureRemux

        // Fast single-cut seeking before primary input
        if (singleCut != null && !hasMultiCut) {
            if (singleCut.startMs > 0L) args += listOf("-ss", formatSeconds(singleCut.startMs))
            args += listOf("-t", formatSeconds(singleCut.durationMs))
        }
        args += listOf("-i", primaryInputPath)
        var nextInputIdx = 1

        val coverVidInputIdx = coverToVideoFile?.let { f ->
            args += listOf("-loop", "1", "-i", f.absolutePath)
            nextInputIdx++
        }
        val wmInputIdx = watermarkImageFile?.let { f ->
            args += listOf("-i", f.absolutePath)
            nextInputIdx++
        }
        val secondaryAudioIdx = secondaryAudioFile?.let { f ->
            if (job.loopSecondaryAudio) args += listOf("-stream_loop", "-1")
            args += listOf("-i", f.absolutePath)
            nextInputIdx++
        }
        val voiceoverAudioIdx = voiceoverAudioFile?.let { f ->
            args += listOf("-i", f.absolutePath)
            nextInputIdx++
        }
        val extSubInputIdx = externalSubFile?.takeIf { job.subtitleAction == StudioSubtitleAction.COPY_SOFT }?.let { f ->
            args += listOf("-i", f.absolutePath)
            nextInputIdx++
        }
        val coverArtIdx = coverArtFile?.takeIf { isAudioOnlyOutput && job.container in setOf(ContainerFormat.MP3, ContainerFormat.M4A, ContainerFormat.FLAC, ContainerFormat.MKV) }?.let { f ->
            args += listOf("-i", f.absolutePath)
            nextInputIdx++
        }

        val audioTrackIdx = job.selectedAudioTrackIndex.coerceAtLeast(0)
        val filterGraph = mutableListOf<String>()
        var videoLabel: String? = null
        var audioLabel: String? = null

        // Build video filtergraph if video re-encode or multi-cut or cover-to-video is active
        if (hasVideoInOutput) {
            if (coverVidInputIdx != null) {
                val outH = (effectiveTargetHeight ?: 1080).coerceIn(360, 2160)
                val outW = ((outH * 16) / 9 / 2) * 2
                filterGraph += "[$coverVidInputIdx:v]scale=$outW:$outH:force_original_aspect_ratio=decrease,pad=$outW:$outH:(ow-iw)/2:(oh-ih)/2:black,format=yuv420p[vout]"
                videoLabel = "[vout]"
            } else if (videoNeedsReencode) {
                var currentV = "[0:v:0]"
                // 1. Multi-cut ripple delete
                if (hasMultiCut) {
                    val segLabels = segments.mapIndexed { idx, seg ->
                        val s = formatSeconds(seg.startMs)
                        val e = formatSeconds(seg.endMs)
                        filterGraph += "[0:v:0]trim=start=$s:end=$e,setpts=PTS-STARTPTS[vseg$idx]"
                        "[vseg$idx]"
                    }
                    filterGraph += "${segLabels.joinToString("")}concat=n=${segments.size}:v=1:a=0[vcut]"
                    currentV = "[vcut]"
                }

                // 2. Linear video filter chain
                val vFilters = mutableListOf<String>()
                if (transformsFile != null) {
                    vFilters += "vidstabtransform=input='${escapeFilterPath(transformsFile.absolutePath)}':smoothing=${job.stabilizeSmoothing.coerceIn(1, 60)}:zoom=${job.stabilizeZoomPercent.coerceIn(0, 15)}:interpol=bicubic,unsharp=5:5:0.8:3:3:0.4"
                }
                if (job.hdrToSdrToneMap) {
                    vFilters += "zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p"
                }
                job.crop?.takeIf { !it.isIdentity }?.let { c ->
                    val wFrac = (c.rightFraction - c.leftFraction).coerceIn(0.05f, 1f)
                    val hFrac = (c.bottomFraction - c.topFraction).coerceIn(0.05f, 1f)
                    vFilters += String.format(
                        Locale.US,
                        "crop=iw*%.4f:ih*%.4f:iw*%.4f:ih*%.4f",
                        wFrac, hFrac, c.leftFraction.coerceIn(0f, 0.95f), c.topFraction.coerceIn(0f, 0.95f)
                    )
                }
                when (((job.rotationDegrees % 360) + 360) % 360) {
                    90 -> vFilters += "transpose=1"
                    180 -> vFilters += "hflip,vflip"
                    270 -> vFilters += "transpose=2"
                }
                if (job.flipHorizontal) vFilters += "hflip"
                if (job.flipVertical) vFilters += "vflip"

                if (abs(job.speedFactor - 1.0f) > 0.001f) {
                    val safeSpeed = job.speedFactor.coerceIn(0.25f, 4.0f)
                    vFilters += String.format(Locale.US, "setpts=PTS/%.4f", safeSpeed)
                    if (job.smoothMotionInterpolate && safeSpeed < 1.0f) {
                        val interpFps = job.targetFps ?: 60
                        vFilters += "minterpolate=fps=$interpFps:mi_mode=mci:mc_mode=aobmc:me_mode=bidir:vsbmc=1"
                    }
                }
                if (job.targetFps != null) {
                    vFilters += "fps=${job.targetFps.coerceIn(10, 120)}"
                }
                if (job.timelapseDeflicker) {
                    vFilters += com.danielsapps.suite1337.core.studio.video.VideoStudioFilterBuilders.buildDeflickerFilter(job.deflickerWindowSize)
                }
                if (preparedLutFile != null) {
                    vFilters += "lut3d=file='${escapeFilterPath(preparedLutFile.absolutePath)}':interp=trilinear"
                }

                if (vFilters.isNotEmpty()) {
                    filterGraph += "$currentV${vFilters.joinToString(",")}[vpre]"
                    currentV = "[vpre]"
                }

                // 3. Aspect ratio + Blurred Padding (boxblur) or Center Crop / Letterbox
                val ratio = job.aspectRatioPreset.ratioWidthToHeight
                if (ratio != null) {
                    val outH = ((effectiveTargetHeight ?: meta.videoStream?.displayHeight ?: 1080).coerceIn(360, 2160) / 2) * 2
                    val outW = (((outH * ratio).toInt() / 2) * 2).coerceAtLeast(16)
                    when (job.aspectFitMode) {
                        AspectFitMode.BLUR_PAD -> {
                            val blur = job.blurPadRadius.coerceIn(4, 48)
                            filterGraph += "${currentV}split=2[vbg][vfg]"
                            filterGraph += "[vbg]scale=$outW:$outH:force_original_aspect_ratio=increase,crop=$outW:$outH,boxblur=$blur:2[vbgb]"
                            filterGraph += "[vfg]scale=$outW:$outH:force_original_aspect_ratio=decrease[vfgs]"
                            filterGraph += "[vbgb][vfgs]overlay=(W-w)/2:(H-h)/2[vasp]"
                            currentV = "[vasp]"
                        }
                        AspectFitMode.CENTER_CROP -> {
                            filterGraph += "${currentV}scale=$outW:$outH:force_original_aspect_ratio=increase,crop=$outW:$outH[vasp]"
                            currentV = "[vasp]"
                        }
                        AspectFitMode.LETTERBOX_PAD -> {
                            filterGraph += "${currentV}scale=$outW:$outH:force_original_aspect_ratio=decrease,pad=$outW:$outH:(ow-iw)/2:(oh-ih)/2:black[vasp]"
                            currentV = "[vasp]"
                        }
                    }
                } else if (effectiveTargetHeight != null) {
                    val safeH = (effectiveTargetHeight.coerceIn(240, 2160) / 2) * 2
                    filterGraph += "${currentV}scale=-2:$safeH[vscale]"
                    currentV = "[vscale]"
                }

                // 4. Watermark Image / PiP overlay
                if (wmInputIdx != null) {
                    val scaleFrac = job.watermarkScaleFraction.coerceIn(0.08f, 0.6f)
                    val opacity = job.watermarkOpacity.coerceIn(0.1f, 1.0f)
                    val posExpr = when (job.watermarkPosition) {
                        WatermarkPosition.TOP_LEFT -> "24:24"
                        WatermarkPosition.TOP_RIGHT -> "main_w-overlay_w-24:24"
                        WatermarkPosition.BOTTOM_LEFT -> "24:main_h-overlay_h-24"
                        WatermarkPosition.BOTTOM_RIGHT -> "main_w-overlay_w-24:main_h-overlay_h-24"
                        WatermarkPosition.CENTER -> "(main_w-overlay_w)/2:(main_h-overlay_h)/2"
                    }
                    if (job.chromaKeyEnabled) {
                        filterGraph += com.danielsapps.suite1337.core.studio.video.VideoStudioFilterBuilders.buildChromaKeyOverlayFilter(
                            wmInputIdx = wmInputIdx,
                            currentV = currentV,
                            hexColor = job.chromaKeyHexColor,
                            similarity = job.chromaKeySimilarity,
                            blend = job.chromaKeyBlend,
                            despillType = job.chromaKeyDespillType,
                            scaleFrac = scaleFrac,
                            opacity = opacity,
                            posExpr = posExpr
                        )
                    } else {
                        filterGraph += "[$wmInputIdx:v]format=rgba,colorchannelmixer=aa=${String.format(Locale.US, "%.2f", opacity)}[wmrgba]"
                        filterGraph += "[wmrgba]${currentV}scale2ref=w=main_w*${String.format(Locale.US, "%.3f", scaleFrac)}:h=-1[wmscaled][vbase]"
                        filterGraph += "[vbase][wmscaled]overlay=$posExpr[vwm]"
                    }
                    currentV = "[vwm]"
                }

                // 5. Text Watermark (drawtext)
                if (job.watermarkText.isNotBlank()) {
                    val safeText = job.watermarkText
                        .replace("\\", "\\\\")
                        .replace(":", "\\:")
                        .replace("'", "\\'")
                        .replace("%", "\\%")
                    val alpha = String.format(Locale.US, "%.2f", job.watermarkOpacity.coerceIn(0.15f, 1.0f))
                    val (xExpr, yExpr) = when (job.watermarkPosition) {
                        WatermarkPosition.TOP_LEFT -> "28" to "28"
                        WatermarkPosition.TOP_RIGHT -> "w-tw-28" to "28"
                        WatermarkPosition.BOTTOM_LEFT -> "28" to "h-th-28"
                        WatermarkPosition.BOTTOM_RIGHT -> "w-tw-28" to "h-th-28"
                        WatermarkPosition.CENTER -> "(w-tw)/2" to "(h-th)/2"
                    }
                    filterGraph += "${currentV}drawtext=text='$safeText':fontsize=36:fontcolor=white@$alpha:box=1:boxcolor=black@0.45:boxborderw=10:x=$xExpr:y=$yExpr[vtxt]"
                    currentV = "[vtxt]"
                }

                // 6. Subtitle Burn-in (external or embedded)
                if (job.subtitleAction == StudioSubtitleAction.BURN_IN) {
                    val burnSubPath = externalSubFile?.absolutePath ?: primaryInputPath
                    val subExt = externalSubFile?.extension?.lowercase(Locale.US)
                    val escaped = escapeFilterPath(burnSubPath)
                    val burnExpr = if (subExt == "ass" || subExt == "ssa") {
                        "ass='$escaped'"
                    } else if (externalSubFile != null) {
                        "subtitles='$escaped'"
                    } else {
                        "subtitles='$escaped':si=${job.selectedSubtitleTrackIndex.coerceAtLeast(0)}"
                    }
                    filterGraph += "$currentV$burnExpr[vsub]"
                    currentV = "[vsub]"
                }

                // 7. Reverse / Boomerang
                when (job.reverseMode) {
                    ReverseMode.REVERSE -> {
                        filterGraph += "${currentV}reverse[vrev]"
                        currentV = "[vrev]"
                    }
                    ReverseMode.BOOMERANG -> {
                        filterGraph += "${currentV}split=2[vfwd][vforrev]"
                        filterGraph += "[vforrev]reverse[vrevb]"
                        filterGraph += "[vfwd][vrevb]concat=n=2:v=1:a=0[vboom]"
                        currentV = "[vboom]"
                    }
                    ReverseMode.NONE -> Unit
                }

                // Final even-dimension guard
                filterGraph += "${currentV}pad=ceil(iw/2)*2:ceil(ih/2)*2[vout]"
                videoLabel = "[vout]"
            }
        }

        // Build audio filtergraph
        if (hasAudioInOutput && audioNeedsReencode) {
            var currentA: String? = if (meta.hasAudio) {
                val baseStream = "[0:a:$audioTrackIdx]"
                if (hasMultiCut) {
                    val segLabels = segments.mapIndexed { idx, seg ->
                        val s = formatSeconds(seg.startMs)
                        val e = formatSeconds(seg.endMs)
                        filterGraph += "${baseStream}atrim=start=$s:end=$e,asetpts=PTS-STARTPTS[aseg$idx]"
                        "[aseg$idx]"
                    }
                    filterGraph += "${segLabels.joinToString("")}concat=n=${segments.size}:v=0:a=1[acut]"
                    "[acut]"
                } else {
                    baseStream
                }
            } else null

            val aFilters = mutableListOf<String>()

            // Volume adjustment (0%-200%)
            if (currentA != null && job.originalAudioVolumePercent != 100) {
                val vol = (job.originalAudioVolumePercent.coerceIn(0, 200)) / 100.0
                aFilters += String.format(Locale.US, "volume=%.2f", vol)
            }

            // Voice Focus / Noise Eraser / Denoise
            when (job.voiceFocusModeName) {
                "VOICE_FOCUS", "SUBTLE" -> {
                    aFilters += "highpass=f=90"
                    aFilters += "equalizer=f=1800:t=q:w=1.2:g=4.5"
                    aFilters += "lowpass=f=10000"
                }
                "NOISE_ERASER", "CLEAR" -> {
                    aFilters += "highpass=f=110"
                    aFilters += "afftdn=nf=-25"
                    aFilters += "equalizer=f=2200:t=q:w=1.2:g=4.5"
                    aFilters += "lowpass=f=8500"
                }
            }
            if (job.denoiseAudio && job.voiceFocusModeName !in setOf("NOISE_ERASER", "CLEAR")) {
                aFilters += "afftdn=nf=-25"
            }

            // Permanent Movie / Dialogue Leveler (Gentle & Night Mode)
            when (job.levelingModeName) {
                "GENTLE" -> {
                    aFilters += "dynaudnorm=f=200:g=15:p=0.90:m=5.0"
                    aFilters += "alimiter=limit=0.92"
                }
                "NIGHT_MODE" -> {
                    aFilters += "acompressor=threshold=-24dB:ratio=6:attack=6:release=140:makeup=6"
                    aFilters += "dynaudnorm=f=150:g=11:p=0.92:m=8.0"
                    aFilters += "alimiter=limit=0.90"
                }
            }

            // EQ Preset
            job.eqPreset.ffmpegFilter?.let { aFilters += it }

            // Silence removal
            if (job.removeSilence) {
                val dur = String.format(Locale.US, "%.2f", job.minSilenceDurationSec.coerceIn(0.1, 5.0))
                val thresh = "${job.silenceThresholdDb.coerceIn(-70, -15)}dB"
                aFilters += "silenceremove=start_periods=1:start_duration=$dur:start_threshold=$thresh:stop_periods=-1:stop_duration=$dur:stop_threshold=$thresh"
            }

            // Independent Pitch Shift (-12..+12 semitones) & Tempo (0.5x..2.0x)
            val pitchSemi = job.pitchSemitones.coerceIn(-12f, 12f)
            val combinedTempo = if (isAudioOnlyOutput) {
                job.audioTempo.coerceIn(0.5f, 2.0f)
            } else {
                (job.speedFactor * job.audioTempo).coerceIn(0.25f, 4.0f)
            }
            if (abs(pitchSemi) > 0.05f) {
                val sr = effectiveSampleRateHz ?: meta.audioStream?.sampleRateHz ?: 48000
                val pitchFactor = 2.0.pow(pitchSemi.toDouble() / 12.0)
                val newRate = (sr * pitchFactor).toInt().coerceIn(8000, 192000)
                aFilters += "asetrate=$newRate,aresample=$sr"
                val tempoCompensation = (combinedTempo / pitchFactor).toFloat().coerceIn(0.25f, 4.0f)
                if (abs(tempoCompensation - 1.0f) > 0.005f) {
                    aFilters += buildAtempoChain(tempoCompensation)
                }
            } else if (abs(combinedTempo - 1.0f) > 0.005f) {
                aFilters += buildAtempoChain(combinedTempo)
            }

            // Loudness normalization (EBU R128)
            if (job.normalizeLufs) {
                val lufs = String.format(Locale.US, "%.1f", job.targetLufs.coerceIn(-24.0, -9.0))
                aFilters += "loudnorm=I=$lufs:TP=-1.5:LRA=11"
            }

            // Logarithmic Fade In & Fade Out
            val activeAudioDurSec = (rawKeptDurationMs / combinedTempo.toDouble()) / 1000.0
            if (job.fadeInSec > 0.05) {
                val d = String.format(Locale.US, "%.2f", job.fadeInSec.coerceAtMost(30.0))
                aFilters += "afade=t=in:st=0:d=$d:curve=log"
            }
            if (job.fadeOutSec > 0.05 && activeAudioDurSec > 0.5) {
                val fadeOut = job.fadeOutSec.coerceAtMost(activeAudioDurSec * 0.9)
                val st = (activeAudioDurSec - fadeOut).coerceAtLeast(0.0)
                aFilters += String.format(Locale.US, "afade=t=out:st=%.2f:d=%.2f:curve=log", st, fadeOut)
            }

            if (currentA != null && aFilters.isNotEmpty()) {
                filterGraph += "$currentA${aFilters.joinToString(",")}[amain]"
                currentA = "[amain]"
            }

            // Reverse / Boomerang audio
            if (currentA != null) {
                when (job.reverseMode) {
                    ReverseMode.REVERSE -> {
                        filterGraph += "${currentA}areverse[arev]"
                        currentA = "[arev]"
                    }
                    ReverseMode.BOOMERANG -> {
                        filterGraph += "${currentA}asplit=2[afwd][aforrev]"
                        filterGraph += "[aforrev]areverse[arevb]"
                        filterGraph += "[afwd][arevb]concat=n=2:v=0:a=1[aboom]"
                        currentA = "[aboom]"
                    }
                    ReverseMode.NONE -> Unit
                }
            }

            // Secondary Audio Track Mixer / Music Replacer
            if (secondaryAudioIdx != null) {
                val secFilters = mutableListOf<String>()
                if (job.secondaryAudioOffsetMs > 0L) {
                    secFilters += "adelay=${job.secondaryAudioOffsetMs}|${job.secondaryAudioOffsetMs}"
                }
                val secVol = (job.secondaryAudioVolumePercent.coerceIn(0, 200)) / 100.0
                secFilters += String.format(Locale.US, "volume=%.2f", secVol)
                if (job.secondaryAudioFadeInSec > 0.05) {
                    secFilters += String.format(Locale.US, "afade=t=in:st=0:d=%.2f:curve=log", job.secondaryAudioFadeInSec.coerceAtMost(30.0))
                }
                if (job.secondaryAudioFadeOutSec > 0.05 && activeAudioDurSec > 0.5) {
                    val fo = job.secondaryAudioFadeOutSec.coerceAtMost(activeAudioDurSec * 0.9)
                    val st = (activeAudioDurSec - fo).coerceAtLeast(0.0)
                    secFilters += String.format(Locale.US, "afade=t=out:st=%.2f:d=%.2f:curve=log", st, fo)
                }
                filterGraph += "[$secondaryAudioIdx:a:0]${secFilters.joinToString(",")}[asec]"

                if (currentA != null && job.originalAudioVolumePercent > 0) {
                    filterGraph += "${currentA}[asec]amix=inputs=2:duration=first:dropout_transition=2:normalize=0[aout]"
                    audioLabel = "[aout]"
                } else {
                    audioLabel = "[asec]"
                }
            } else if (currentA != null) {
                filterGraph += "${currentA}anull[aout]"
                audioLabel = "[aout]"
            }
            if (voiceoverAudioIdx != null) {
                val (voClauses, voOut) = com.danielsapps.suite1337.core.studio.audio.VoiceoverDuckingPlanner
                    .buildVoiceoverMixFilterGraph(
                        mainAudioLabel = audioLabel,
                        voiceoverInputIdx = voiceoverAudioIdx,
                        spec = com.danielsapps.suite1337.core.studio.audio.VoiceoverMixSpec(
                            offsetMs = job.voiceoverOffsetMs,
                            autoDuckBackground = job.voiceoverAutoDuckBackground,
                            neuralDenoisedAlready = false,
                            useAfftdnFallback = job.voiceoverUseGtcrnDenoise,
                            normalizeVoiceoverLufs = job.voiceoverNormalizeLufs
                        )
                    )
                filterGraph += voClauses
                audioLabel = voOut
            }
        }

        if (filterGraph.isNotEmpty()) {
            args += listOf("-filter_complex", filterGraph.joinToString(";"))
        }

        // Stream mappings
        if (hasVideoInOutput) {
            if (videoLabel != null) {
                args += listOf("-map", videoLabel)
            } else {
                args += listOf("-map", "0:v:0")
            }
        } else if (coverArtIdx != null) {
            args += listOf("-map", "$coverArtIdx:v:0")
        }

        if (hasAudioInOutput) {
            if (audioLabel != null) {
                args += listOf("-map", audioLabel)
            } else {
                args += listOf("-map", "0:a:$audioTrackIdx?")
            }
        }

        // Soft subtitle mapping
        if (hasVideoInOutput && job.subtitleAction == StudioSubtitleAction.COPY_SOFT) {
            if (extSubInputIdx != null) {
                args += listOf("-map", "$extSubInputIdx:0")
            } else if (meta.subtitleTracks.isNotEmpty()) {
                args += listOf("-map", "0:s:${job.selectedSubtitleTrackIndex.coerceAtLeast(0)}?")
            }
        }

        // Video encoder flags
        if (hasVideoInOutput) {
            if (!videoNeedsReencode) {
                args += listOf("-c:v", "copy")
            } else {
                val effectiveVCodec = if (job.videoCodec == VideoCodecOption.MATCH_SOURCE) {
                    when (job.container) {
                        ContainerFormat.WEBM -> VideoCodecOption.VP9
                        else -> VideoCodecOption.H264
                    }
                } else job.videoCodec
                val crf = job.videoCrf.coerceIn(14, 40).toString()
                val preserveTenBit = meta.videoStream?.isTenBitOrHdr == true && !job.hdrToSdrToneMap
                when (effectiveVCodec) {
                    VideoCodecOption.HEVC -> {
                        args += listOf("-c:v", "libx265", "-preset", "medium", "-tag:v", "hvc1")
                        if (effectiveVideoBitrateBps != null) {
                            args += listOf("-b:v", "${effectiveVideoBitrateBps / 1000}k")
                        } else {
                            args += listOf("-crf", crf)
                        }
                        args += listOf("-pix_fmt", if (preserveTenBit) "yuv420p10le" else "yuv420p")
                    }
                    VideoCodecOption.AV1 -> {
                        args += listOf("-c:v", "libsvtav1", "-preset", "8")
                        if (effectiveVideoBitrateBps != null) {
                            args += listOf("-b:v", "${effectiveVideoBitrateBps / 1000}k")
                        } else {
                            args += listOf("-crf", (job.videoCrf + 6).coerceIn(22, 46).toString())
                        }
                        args += listOf("-pix_fmt", if (preserveTenBit) "yuv420p10le" else "yuv420p")
                    }
                    VideoCodecOption.VP9 -> {
                        args += listOf("-c:v", "libvpx-vp9", "-deadline", "good", "-cpu-used", "3")
                        if (effectiveVideoBitrateBps != null) {
                            args += listOf("-b:v", "${effectiveVideoBitrateBps / 1000}k")
                        } else {
                            args += listOf("-crf", (job.videoCrf + 6).coerceIn(20, 45).toString(), "-b:v", "0")
                        }
                        args += listOf("-pix_fmt", if (preserveTenBit) "yuv420p10le" else "yuv420p")
                    }
                    VideoCodecOption.VP8 -> {
                        args += listOf("-c:v", "libvpx", "-b:v", "${(effectiveVideoBitrateBps ?: 2_500_000) / 1000}k")
                    }
                    VideoCodecOption.PRORES -> {
                        args += listOf("-c:v", "prores_ks", "-profile:v", "2", "-pix_fmt", "yuv422p10le")
                    }
                    else -> {
                        args += listOf("-c:v", "libx264", "-preset", "medium")
                        if (effectiveVideoBitrateBps != null) {
                            args += listOf("-b:v", "${effectiveVideoBitrateBps / 1000}k")
                        } else {
                            args += listOf("-crf", crf)
                        }
                        args += listOf("-pix_fmt", "yuv420p")
                    }
                }
            }
            if (coverVidInputIdx != null) {
                args += listOf("-tune", "stillimage", "-shortest")
            }
        } else if (coverArtIdx != null) {
            args += listOf("-c:v", "mjpeg", "-disposition:v:0", "attached_pic")
        } else {
            args += "-vn"
        }

        // Audio encoder flags
        if (hasAudioInOutput) {
            if (!audioNeedsReencode) {
                args += listOf("-c:a", "copy")
            } else {
                val effectiveACodec = if (job.audioCodec == AudioCodecOption.MATCH_SOURCE) {
                    defaultAudioCodecForContainer(job.container)
                } else job.audioCodec
                val br = "${effectiveAudioBitrateKbps.coerceIn(32, 512)}k"
                args += when (effectiveACodec) {
                    AudioCodecOption.OPUS -> listOf("-c:a", "libopus", "-b:a", br)
                    AudioCodecOption.VORBIS -> listOf("-c:a", "libvorbis", "-b:a", br)
                    AudioCodecOption.FLAC -> listOf("-c:a", "flac")
                    AudioCodecOption.ALAC -> listOf("-c:a", "alac")
                    AudioCodecOption.MP3 -> listOf("-c:a", "libmp3lame", "-b:a", br)
                    AudioCodecOption.PCM_16 -> listOf("-c:a", "pcm_s16le")
                    AudioCodecOption.PCM_24 -> listOf("-c:a", "pcm_s24le")
                    AudioCodecOption.AC3 -> listOf("-c:a", "ac3", "-b:a", br)
                    AudioCodecOption.EAC3 -> listOf("-c:a", "eac3", "-b:a", br)
                    else -> listOf("-c:a", "aac", "-b:a", br)
                }
                if (effectiveSampleRateHz != null && effectiveSampleRateHz >= 8000) {
                    args += listOf("-ar", effectiveSampleRateHz.toString())
                }
                job.targetAudioChannels?.takeIf { it in 1..8 }?.let { ch ->
                    args += listOf("-ac", ch.toString())
                }
            }
        } else {
            args += "-an"
        }

        // Subtitle codec for soft copy
        if (hasVideoInOutput && job.subtitleAction == StudioSubtitleAction.COPY_SOFT && (extSubInputIdx != null || meta.subtitleTracks.isNotEmpty())) {
            val subCodec = when (job.container) {
                ContainerFormat.MP4, ContainerFormat.M4V, ContainerFormat.MOV -> "mov_text"
                ContainerFormat.WEBM -> "webvtt"
                else -> "copy"
            }
            args += listOf("-c:s", subCodec)
        } else if (job.subtitleAction == StudioSubtitleAction.STRIP) {
            args += "-sn"
        }

        // Metadata tags
        job.editedTags?.let { t ->
            fun addTag(key: String, value: String) {
                if (value.isNotBlank()) args += listOf("-metadata", "$key=$value")
            }
            addTag("title", t.title)
            addTag("artist", t.artist)
            addTag("album", t.album)
            addTag("date", t.year)
            addTag("genre", t.genre)
            addTag("track", t.trackNumber)
            addTag("comment", t.comment)
        }

        if (job.container in setOf(ContainerFormat.MP4, ContainerFormat.M4V, ContainerFormat.M4A, ContainerFormat.MOV)) {
            args += listOf("-movflags", "+faststart")
        }
        if (job.container == ContainerFormat.MP3 && coverArtIdx != null) {
            args += listOf("-id3v2_version", "3")
        }
        if (secondaryAudioIdx != null && coverVidInputIdx == null) {
            args += "-shortest"
        }

        args += outputPath
        return args to isPureRemux
    }

    private suspend fun runAnimatedStudioExport(
        job: MediaJob.StudioExport,
        meta: MediaMetadataInfo,
        inputPath: String,
        outputScratch: File,
        segments: List<TimeRangeMs>,
        clipDurationMs: Long,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val args = mutableListOf("-y")
        val single = segments.singleOrNull()
        if (single != null) {
            if (single.startMs > 0L) args += listOf("-ss", formatSeconds(single.startMs))
            args += listOf("-t", formatSeconds(single.durationMs))
        }
        args += listOf("-i", inputPath)
        val fps = (job.targetFps ?: 15).coerceIn(5, 30)
        val width = (job.targetHeightPx ?: 480).coerceIn(160, 1080)
        val hdrPrefix = if (job.hdrToSdrToneMap) {
            "zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p,"
        } else ""
        if (job.container == ContainerFormat.GIF) {
            val filter = "${hdrPrefix}fps=$fps,scale=$width:-1:flags=lanczos,split[s0][s1];[s0]palettegen=stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=5"
            args += listOf("-vf", filter, "-loop", "0", outputScratch.absolutePath)
        } else {
            args += listOf(
                "-vf", "${hdrPrefix}fps=$fps,scale=$width:-1:flags=lanczos",
                "-vcodec", "libwebp", "-lossless", "0", "-compression_level", "4", "-q:v", "75",
                "-loop", "0", "-an", "-vsync", "0", outputScratch.absolutePath
            )
        }
        executeFfmpeg(args, clipDurationMs, "Generating ${job.container.label}…", false, 5..98, emitProgress)
    }

    suspend fun runCustomFfmpegCommand(
        job: MediaJob.CustomFfmpegCommand,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val tempInputs = mutableListOf<File>()
        val resolvedInputArgs = mutableListOf<String>()
        val ext = job.outputExtension.trimStart('.').ifBlank { "mp4" }
        val outputScratch = storage.createScratchFile("custom_ff", ext)
        try {
            var estimatedDurationMs = 10_000L
            job.inputUris.forEachIndexed { idx, uri ->
                val inExt = storage.resolveExtension(uri, "mp4")
                resolvedInputArgs += storage.acquireFfmpegInputArg(uri, "cff_in_$idx", inExt, tempInputs)
                if (idx == 0) {
                    estimatedDurationMs = runCatching { inspector.inspect(uri).durationMs }
                        .getOrDefault(10_000L).coerceAtLeast(1000L)
                }
            }

            val tokens = tokenizeCommandArguments(job.argumentsTemplate).map { tok ->
                var resolved = tok.replace("{output}", outputScratch.absolutePath)
                if (resolvedInputArgs.isNotEmpty()) {
                    resolved = resolved.replace("{input}", resolvedInputArgs[0])
                    resolvedInputArgs.forEachIndexed { idx, arg ->
                        resolved = resolved.replace("{input${idx + 1}}", arg)
                    }
                }
                resolved
            }
            require(tokens.isNotEmpty()) { "Custom FFmpeg arguments cannot be empty." }
            val finalArgs = if (tokens.first() == "-y") tokens else listOf("-y") + tokens

            executeFfmpeg(
                finalArgs,
                estimatedDurationMs,
                "Running custom FFmpeg command…",
                false,
                5..98,
                emitProgress
            )

            require(outputScratch.exists() && outputScratch.length() > 0L) {
                "Custom FFmpeg command finished but did not write to {output}."
            }
            val baseName = job.inputUris.firstOrNull()?.let { storage.resolveDisplayName(it).substringBeforeLast('.') }
                ?: "ffmpeg_custom"
            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${baseName}_custom",
                extension = ext,
                mimeType = job.outputMimeType,
                toolLabel = "ffmpeg"
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            tempInputs.forEach { runCatching { it.delete() } }
            runCatching { outputScratch.delete() }
        }
    }

    suspend fun runPhotoSlideshowWithXfade(
        job: MediaJob.PhotoSlideshow,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val uris = job.imageUris.take(50)
        require(uris.size >= 2) { "Photo slideshow xfade requires at least 2 photos." }
        val imageFiles = mutableListOf<File>()
        var audioScratch: File? = null
        val outputScratch = storage.createScratchFile("slide_xfade", "mp4")

        val slideSec = (job.slideDurationMs.coerceIn(1_000L, 30_000L)) / 1000.0
        val transSec = (job.transitionDurationMs.coerceIn(200L, (job.slideDurationMs / 2L).coerceAtLeast(250L))) / 1000.0
        val ratio = job.aspectRatioPreset.ratioWidthToHeight ?: (16f / 9f)
        val outH = (job.targetHeightPx.coerceIn(360, 2160) / 2) * 2
        val outW = (((outH * ratio).toInt() / 2) * 2).coerceAtLeast(16)
        val totalDurationMs = ((uris.size * slideSec - (uris.size - 1) * transSec) * 1000.0).toLong().coerceAtLeast(1000L)

        try {
            val args = mutableListOf("-y")
            uris.forEachIndexed { idx, uri ->
                val ext = storage.resolveExtension(uri, "jpg")
                val file = storage.copyUriToScratchFile(uri, "xfslide_$idx", ext)
                imageFiles += file
                args += listOf("-loop", "1", "-t", String.format(Locale.US, "%.3f", slideSec), "-i", file.absolutePath)
            }
            val audioInputIdx = if (job.audioTrackUri != null) {
                audioScratch = storage.copyUriToScratchFile(job.audioTrackUri, "xfslide_aud", "m4a")
                if (job.loopAudio) args += listOf("-stream_loop", "-1")
                args += listOf("-i", audioScratch.absolutePath)
                uris.size
            } else null

            val filterParts = mutableListOf<String>()
            uris.indices.forEach { idx ->
                filterParts += "[$idx:v]scale=$outW:$outH:force_original_aspect_ratio=decrease,pad=$outW:$outH:(ow-iw)/2:(oh-ih)/2:black,setsar=1,fps=30,format=yuv420p[s$idx]"
            }
            var prevLabel = "[s0]"
            val transitionName = job.transition.xfadeName.takeIf { it != "none" } ?: "fade"
            for (i in 1 until uris.size) {
                val offset = (i * (slideSec - transSec)).coerceAtLeast(0.1)
                val outLabel = if (i == uris.lastIndex) "[vout]" else "[x$i]"
                filterParts += "$prevLabel[s$i]xfade=transition=$transitionName:duration=${String.format(Locale.US, "%.3f", transSec)}:offset=${String.format(Locale.US, "%.3f", offset)}$outLabel"
                prevLabel = outLabel
            }

            args += listOf("-filter_complex", filterParts.joinToString(";"))
            args += listOf("-map", "[vout]")
            if (audioInputIdx != null) {
                args += listOf("-map", "$audioInputIdx:a:0", "-c:a", "aac", "-b:a", "192k", "-shortest")
            }
            args += listOf("-c:v", "libx264", "-preset", "medium", "-crf", "21", "-pix_fmt", "yuv420p", "-movflags", "+faststart", outputScratch.absolutePath)

            executeFfmpeg(
                args,
                totalDurationMs,
                "Rendering ${uris.size}-photo slideshow (${job.transition.label})…",
                false,
                5..98,
                emitProgress
            )
            val saved = storage.commitScratchFile(
                scratchFile = outputScratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "slideshow_${uris.size}photos",
                extension = "mp4",
                mimeType = "video/mp4",
                toolLabel = "slideshow"
            )
            emitProgress(MediaProgress.Success(outputUri = saved, engineUsed = EngineType.FFMPEG))
        } finally {
            imageFiles.forEach { runCatching { it.delete() } }
            runCatching { audioScratch?.delete() }
            runCatching { outputScratch.delete() }
        }
    }

    private fun defaultAudioCodecForContainer(container: ContainerFormat): AudioCodecOption = when (container) {
        ContainerFormat.WEBM, ContainerFormat.OPUS, ContainerFormat.OPUS_OGG -> AudioCodecOption.OPUS
        ContainerFormat.FLAC -> AudioCodecOption.FLAC
        ContainerFormat.MP3 -> AudioCodecOption.MP3
        ContainerFormat.WAV -> AudioCodecOption.PCM_16
        ContainerFormat.AC3 -> AudioCodecOption.AC3
        else -> AudioCodecOption.AAC
    }

    private fun buildAtempoChain(speed: Float): String = StudioFfmpegHelpers.buildAtempoChain(speed)
    private fun formatSeconds(ms: Long): String = StudioFfmpegHelpers.formatSeconds(ms)
    private fun escapeFilterPath(path: String): String = StudioFfmpegHelpers.escapeFilterPath(path)

    companion object {
        fun tokenizeCommandArguments(raw: String): List<String> = StudioFfmpegHelpers.tokenizeCommandArguments(raw)
    }
}
