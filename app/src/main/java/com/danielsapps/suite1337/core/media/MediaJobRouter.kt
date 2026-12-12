package com.danielsapps.suite1337.core.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportException
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.DeviceCodecCapabilityChecker
import com.danielsapps.suite1337.core.player.EncoderCapabilitySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import java.io.FileNotFoundException
import java.util.Locale

enum class VideoExecutionTier {
    STREAM_COPY_REMUX,
    MEDIA3_TRANSFORMER_HW,
    FFMPEG_SOFTWARE
}

/**
 * Single entry point for all video, audio, photo, track, and repair operations across
 * UI ViewModels and background WorkManager batch workers.
 *
 * Routing & Self-Healing Strategy:
 * 0. 0-byte guard: immediately rejects empty files with [ZeroByteMediaException].
 * 1. Standard video/audio jobs & [MediaJob.PhotoSlideshow] -> [Media3Engine] (with automatic
 *    software-encoding fallback to [FfmpegEngine] if [Media3Engine] throws an [ExportException]).
 * 2. Photo jobs ([MediaJob.ConvertImage], [MediaJob.CompressImage], [MediaJob.FrameImage],
 *    [MediaJob.StripExif]) -> [NativeImageEngine] (with automatic fallback to [FfmpegEngine]
 *    for unsupported formats such as TIFF, BMP, HEIC/AVIF encoding, or animated GIF).
 * 3. Specialized filters, legacy containers, track stripping, audio sync, and repair -> [FfmpegEngine].
 * 4. Tier 3 Auto-Salvage: if standard engines fail on a non-empty file (excluding explicit repair
 *    jobs or permission/storage errors), automatically runs a corrupt-stream salvage pass via
 *    [MediaJob.RepairMedia] and tags success with `warningMessage = "Recovered from damaged stream"`.
 */
class MediaJobRouter(
    private val media3Engine: MediaEngine,
    private val nativeImageEngine: MediaEngine,
    private val ffmpegEngine: FfmpegEngine,
    private val containerExtensionResolver: suspend (Uri) -> String?,
    private val fileSizeResolver: suspend (Uri) -> Long? = { null },
    private val encoderCapabilitiesProvider: () -> EncoderCapabilitySnapshot = {
        DeviceCodecCapabilityChecker.encoderCapabilities
    },
    private val metadataResolver: suspend (Uri) -> MediaMetadataInfo? = { null },
    private val stringResolver: ((Int) -> String)? = null
) : MediaEngine {

    constructor(
        inspector: MediaInspector,
        media3Engine: MediaEngine,
        nativeImageEngine: MediaEngine,
        ffmpegEngine: FfmpegEngine,
        streamInspector: MediaStreamInspector? = null,
        stringResolver: ((Int) -> String)? = null
    ) : this(
        media3Engine = media3Engine,
        nativeImageEngine = nativeImageEngine,
        ffmpegEngine = ffmpegEngine,
        containerExtensionResolver = { uri ->
            try {
                inspector.inspect(uri).containerExtension
            } catch (_: Throwable) {
                null
            }
        },
        fileSizeResolver = { uri ->
            try {
                inspector.inspect(uri).fileSizeBytes
            } catch (_: Throwable) {
                null
            }
        },
        metadataResolver = { uri ->
            runCatching {
                streamInspector?.inspectStreams(uri) ?: inspector.inspect(uri)
            }.getOrNull()
        },
        stringResolver = stringResolver
    )

    @OptIn(UnstableApi::class)
    override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
        // Guard 0: Short-circuit 0-byte files immediately with an unrecoverable error
        val primaryUri = extractPrimaryInputUri(job)
        if (primaryUri != null) {
            val size = runCatching { fileSizeResolver(primaryUri) }.getOrNull()
            if (size != null && size == 0L) {
                emit(
                    MediaProgress.Error(
                        throwable = ZeroByteMediaException(primaryUri.lastPathSegment ?: "media"),
                        engineAttempted = if (isImageJob(job)) EngineType.NATIVE_IMAGE else EngineType.MEDIA3
                    )
                )
                return@flow
            }
        }

        if (isImageJob(job)) {
            executeWithImageRouting(job) { emit(it) }
            return@flow
        }

        if (requiresFfmpegDirectly(job)) {
            executeFfmpegWithOptionalSalvage(job) { emit(it) }
            return@flow
        }

        var media3Failure: Throwable? = null
        var media3Succeeded = false

        try {
            media3Engine.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Error -> media3Failure = progress.throwable
                    is MediaProgress.Success -> {
                        media3Succeeded = true
                        emit(progress)
                    }
                    else -> emit(progress)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            media3Failure = t
        }

        if (media3Succeeded) return@flow

        val failure = media3Failure ?: return@flow
        if (!currentCoroutineContext().isActive) return@flow

        val canFallbackToFfmpeg = ffmpegEngine.isAvailable &&
            (failure is ExportException || isRecoverableCorruptionError(failure))

        if (canFallbackToFfmpeg) {
            emit(
                MediaProgress.Running(
                    percent = 0,
                    isRemuxing = false,
                    engine = EngineType.FFMPEG,
                    statusMessage = stringResolver?.invoke(R.string.engine_status_router_ffmpeg_fallback)
                        ?: "Retrying with universal encoder for better compatibility…"
                )
            )
            executeFfmpegWithOptionalSalvage(job) { emit(it) }
        } else {
            emit(MediaProgress.Error(failure, EngineType.MEDIA3))
        }
    }

    private suspend fun executeWithImageRouting(
        job: MediaJob,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        if (requiresFfmpegForImage(job)) {
            executeFfmpegWithOptionalSalvage(job, isImage = true, emitProgress = emitProgress)
            return
        }

        var nativeError: Throwable? = null
        var succeeded = false
        try {
            nativeImageEngine.execute(job).collect { progress ->
                when (progress) {
                    is MediaProgress.Error -> nativeError = progress.throwable
                    is MediaProgress.Success -> {
                        succeeded = true
                        emitProgress(progress)
                    }
                    else -> emitProgress(progress)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            nativeError = t
        }

        if (succeeded) return
        val cause = nativeError ?: return
        if (!currentCoroutineContext().isActive) return

        if (ffmpegEngine.isAvailable && (cause is UnsupportedOperationException || isRecoverableCorruptionError(cause))) {
            emitProgress(
                MediaProgress.Running(
                    percent = 5,
                    isRemuxing = false,
                    engine = EngineType.FFMPEG,
                    statusMessage = if (cause is UnsupportedOperationException) {
                        stringResolver?.invoke(R.string.engine_status_router_img_special)
                            ?: "Converting image format…"
                    } else {
                        stringResolver?.invoke(R.string.engine_status_router_img_salvage)
                            ?: "Recovering damaged image…"
                    }
                )
            )
            executeFfmpegWithOptionalSalvage(job, isImage = true, emitProgress = emitProgress)
        } else {
            emitProgress(MediaProgress.Error(cause, EngineType.NATIVE_IMAGE))
        }
    }

    private suspend fun executeFfmpegWithOptionalSalvage(
        job: MediaJob,
        isImage: Boolean = false,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        var ffmpegError: Throwable? = null
        var succeeded = false
        ffmpegEngine.execute(job).collect { progress ->
            when (progress) {
                is MediaProgress.Error -> ffmpegError = progress.throwable
                is MediaProgress.Success -> {
                    succeeded = true
                    emitProgress(progress)
                }
                else -> emitProgress(progress)
            }
        }
        if (succeeded) return
        val error = ffmpegError ?: return
        if (!currentCoroutineContext().isActive) return

        // Tier 3 Auto-Salvage: ONLY for eligible full-duration non-destructive convert/image jobs
        // (never overwrite failed trims, crops, muted clips, audio extractions, GIFs, or Smart Share).
        val inputUri = extractPrimaryInputUri(job)
        val shouldAttemptSalvage = isEligibleForAutoSalvage(job) &&
            inputUri != null &&
            ffmpegEngine.isAvailable &&
            isRecoverableCorruptionError(error)

        if (!shouldAttemptSalvage) {
            emitProgress(MediaProgress.Error(error, EngineType.FFMPEG))
            return
        }

        val repairMode = if (isImage) RepairMediaMode.IMAGE_REPAIR else RepairMediaMode.VIDEO_DEEP_SALVAGE
        emitProgress(
            MediaProgress.Running(
                percent = 8,
                isRemuxing = false,
                engine = EngineType.FFMPEG,
                statusMessage = stringResolver?.invoke(R.string.repair_status_auto_salvage)
                    ?: "Damaged stream detected — attempting automatic rescue…"
            )
        )
        val salvageJob = MediaJob.RepairMedia(
            inputUri = inputUri,
            mode = repairMode,
            explicitOutputUri = job.explicitOutputUri,
            summaryTitle = stringResolver?.invoke(R.string.studio_job_salvage_title)
                ?: "Damaged File Rescue"
        )
        var salvageDone = false
        ffmpegEngine.execute(salvageJob).collect { progress ->
            when (progress) {
                is MediaProgress.Success -> {
                    salvageDone = true
                    val fallbackWarning = if (isImage) {
                        stringResolver?.invoke(R.string.repair_salvaged_image_warning)
                            ?: "Recovered playable image from a damaged file"
                    } else {
                        stringResolver?.invoke(R.string.repair_salvaged_video_warning)
                            ?: "Recovered playable video from a damaged file"
                    }
                    emitProgress(
                        progress.copy(
                            warningMessage = progress.warningMessage ?: fallbackWarning
                        )
                    )
                }
                is MediaProgress.Error -> {
                    salvageDone = true
                    emitProgress(MediaProgress.Error(error, EngineType.FFMPEG))
                }
                else -> emitProgress(progress)
            }
        }
        if (!salvageDone) {
            emitProgress(MediaProgress.Error(error, EngineType.FFMPEG))
        }
    }

    /**
     * Restricts Tier-3 full-file salvage strictly to un-trimmed, un-cropped, non-muted,
     * single-input video/image conversions so failed trims, Smart Share clips, GIFs, or
     * audio extractions can never silently export the full untrimmed source video.
     */
    internal fun isEligibleForAutoSalvage(job: MediaJob): Boolean = when (job) {
        is MediaJob.TrimConvert -> {
            job.startMs <= 0L &&
                job.endMs == null &&
                (job.crop == null || job.crop.isIdentity) &&
                job.audioCodec != AudioCodecOption.MUTE &&
                job.replacementAudioUri == null &&
                job.explicitOutputUri == null &&
                !job.container.isAudioOnly &&
                !job.container.isAnimatedImage &&
                job.targetSizeBytes == null
        }
        is MediaJob.StudioExport -> {
            !job.isAudioOnlyOutput &&
                job.keptSegments.isEmpty() &&
                (job.crop == null || job.crop.isIdentity) &&
                job.audioCodec != AudioCodecOption.MUTE &&
                job.originalAudioVolumePercent > 0 &&
                job.secondaryAudioUri == null &&
                job.subtitleAction != StudioSubtitleAction.BURN_IN &&
                job.aspectRatioPreset == AspectRatioPreset.ORIGINAL &&
                job.reverseMode == ReverseMode.NONE &&
                job.watermarkText.isBlank() &&
                job.watermarkImageUri == null &&
                job.coverImageToVideoUri == null &&
                job.explicitOutputUri == null &&
                job.targetSizeBytes == null &&
                !job.container.isAnimatedImage
        }
        is MediaJob.ConvertImage,
        is MediaJob.CompressImage,
        is MediaJob.FrameImage -> job.explicitOutputUri == null
        else -> false
    }

    private fun isRecoverableCorruptionError(throwable: Throwable): Boolean {
        if (throwable is SecurityException ||
            throwable is FileNotFoundException ||
            throwable is OutOfMemoryError ||
            throwable is ZeroByteMediaException ||
            throwable is IllegalArgumentException
        ) {
            return false
        }
        val msg = throwable.message.orEmpty().lowercase(Locale.US)
        if (msg.contains("no space left") ||
            msg.contains("enospc") ||
            msg.contains("permission denied") ||
            msg.contains("cancelled") ||
            msg.contains("canceled") ||
            msg.contains("no such filter") ||
            msg.contains("unrecognized option")
        ) {
            return false
        }
        return true
    }

    private fun extractPrimaryInputUri(job: MediaJob): Uri? = when (job) {
        is MediaJob.StudioExport -> job.inputUri
        is MediaJob.CustomFfmpegCommand -> job.inputUris.firstOrNull()
        is MediaJob.TrimConvert -> job.inputUri
        is MediaJob.Split -> job.inputUri
        is MediaJob.Merge -> job.inputUris.firstOrNull()
        is MediaJob.ExtractAudio -> job.inputUri
        is MediaJob.FrameGrab -> job.inputUri
        is MediaJob.AnimatedImageExport -> job.inputUri
        is MediaJob.ExportGif -> job.inputUri
        is MediaJob.AudioEnhance -> job.inputUri
        is MediaJob.NormalizeAudio -> job.inputUri
        is MediaJob.RemoveSilence -> job.inputUri
        is MediaJob.StabilizeVideo -> job.inputUri
        is MediaJob.ReverseMedia -> job.inputUri
        is MediaJob.SubtitleOperation -> job.inputUri
        is MediaJob.BurnSubtitles -> job.inputUri
        is MediaJob.EditMetadataTags -> job.inputUri
        is MediaJob.ConvertImage -> job.inputUri
        is MediaJob.CompressImage -> job.inputUri
        is MediaJob.DevelopRaw -> job.inputUri
        is MediaJob.FrameImage -> job.inputUri
        is MediaJob.StripExif -> job.inputUri
        is MediaJob.StitchImages -> job.inputUris.firstOrNull()
        is MediaJob.SplitImageGrid -> job.inputUri
        is MediaJob.WatermarkBorderImage -> job.inputUri
        is MediaJob.RasterizeSvg -> job.inputUri
        is MediaJob.ExtractAnimatedFrames -> job.inputUri
        is MediaJob.LayerPhotoComposite -> job.basePhotoUri
        is MediaJob.CollageExport -> null
        is MediaJob.PhotoSlideshow -> job.imageUris.firstOrNull()
        is MediaJob.RepairMedia -> job.inputUri
        is MediaJob.StripTracks -> job.inputUri
        is MediaJob.ShiftAudioSync -> job.inputUri
    }

    private fun isImageJob(job: MediaJob): Boolean = when (job) {
        is MediaJob.ConvertImage,
        is MediaJob.CompressImage,
        is MediaJob.DevelopRaw,
        is MediaJob.FrameImage,
        is MediaJob.StripExif,
        is MediaJob.StitchImages,
        is MediaJob.SplitImageGrid,
        is MediaJob.WatermarkBorderImage,
        is MediaJob.RasterizeSvg,
        is MediaJob.ExtractAnimatedFrames,
        is MediaJob.LayerPhotoComposite,
        is MediaJob.CollageExport -> true
        else -> false
    }

    private suspend fun requiresFfmpegForImage(job: MediaJob): Boolean {
        // Canvas / Stitch / Split / Watermark / SVG / Animated Frames / Layer Studio / Collage
        // always run through NativeImageEngine + ImageFormatTranscoder (which internally falls back to FFmpeg).
        if (job is MediaJob.StitchImages ||
            job is MediaJob.SplitImageGrid ||
            job is MediaJob.WatermarkBorderImage ||
            job is MediaJob.RasterizeSvg ||
            job is MediaJob.ExtractAnimatedFrames ||
            job is MediaJob.LayerPhotoComposite ||
            job is MediaJob.CollageExport ||
            job is MediaJob.DevelopRaw
        ) {
            return false
        }
        val (uri, outputFmt) = when (job) {
            is MediaJob.ConvertImage -> job.inputUri to job.outputFormat
            is MediaJob.CompressImage -> job.inputUri to job.outputFormat
            is MediaJob.FrameImage -> job.inputUri to job.outputFormat
            is MediaJob.StripExif -> job.inputUri to null
            else -> return false
        }
        // AVIF still routes to FFmpeg directly (libaom-av1) when doing plain single-photo conversion;
        // HEIC/JXL/TIFF/BMP/RAW/PSD/QOI/SVG are handled directly by NativeImageEngine + ImageFormatTranscoder!
        if (outputFmt == ImageOutputFormat.AVIF) {
            val ext = runCatching { containerExtensionResolver(uri)?.lowercase(Locale.US) }.getOrNull()
            // If input is RAW/JXL/PSD/QOI/SVG, decode via NativeImageEngine -> ImageFormatTranscoder -> FFmpeg AVIF!
            if (ext != null && (MediaFormatRegistry.isRawOrExoticImage(ext) || ext == "jxl" || ext == "svg" || ext == "svgz")) {
                return false
            }
            return true
        }
        return false
    }

    internal suspend fun requiresFfmpegDirectly(job: MediaJob): Boolean {
        return when (job) {
            is MediaJob.CustomFfmpegCommand,
            is MediaJob.AnimatedImageExport,
            is MediaJob.ExportGif,
            is MediaJob.AudioEnhance,
            is MediaJob.NormalizeAudio,
            is MediaJob.RemoveSilence,
            is MediaJob.StabilizeVideo,
            is MediaJob.ReverseMedia,
            is MediaJob.SubtitleOperation,
            is MediaJob.BurnSubtitles,
            is MediaJob.EditMetadataTags,
            is MediaJob.RepairMedia,
            is MediaJob.StripTracks,
            is MediaJob.ShiftAudioSync -> true

            is MediaJob.StudioExport -> requiresFfmpegForStudioExport(job)

            is MediaJob.PhotoSlideshow -> {
                job.transition != SlideshowTransition.NONE && job.imageUris.size >= 2
            }

            is MediaJob.FrameGrab,
            is MediaJob.ConvertImage,
            is MediaJob.CompressImage,
            is MediaJob.DevelopRaw,
            is MediaJob.FrameImage,
            is MediaJob.StripExif,
            is MediaJob.StitchImages,
            is MediaJob.SplitImageGrid,
            is MediaJob.WatermarkBorderImage,
            is MediaJob.RasterizeSvg,
            is MediaJob.ExtractAnimatedFrames,
            is MediaJob.LayerPhotoComposite,
            is MediaJob.CollageExport -> false

            is MediaJob.ExtractAudio -> {
                if (job.audioCodec !in setOf(AudioCodecOption.MATCH_SOURCE, AudioCodecOption.AAC) ||
                    job.targetSizeBytes != null ||
                    job.targetSampleRateHz != null
                ) {
                    true
                } else {
                    hasLegacyInputContainer(listOf(job.inputUri))
                }
            }

            is MediaJob.TrimConvert -> {
                job.container.requiresFfmpeg ||
                    job.aspectFitMode == AspectFitMode.BLUR_PAD ||
                    job.audioCodec !in setOf(AudioCodecOption.MATCH_SOURCE, AudioCodecOption.AAC, AudioCodecOption.MUTE) ||
                    hasLegacyInputContainer(listOf(job.inputUri))
            }

            is MediaJob.Split -> hasLegacyInputContainer(listOf(job.inputUri))

            is MediaJob.Merge -> {
                job.container.requiresFfmpeg ||
                    job.transitionType != com.danielsapps.suite1337.core.studio.merge.MergeTransitionType.CUT ||
                    job.normalizeLoudness ||
                    job.audioCodec !in setOf(AudioCodecOption.MATCH_SOURCE, AudioCodecOption.AAC, AudioCodecOption.OPUS, AudioCodecOption.MUTE) ||
                    hasLegacyInputContainer(job.inputUris)
            }
        }
    }

    /**
     * Classifies [job] into the exact execution tier: untouched stream-copy remux, hardware
     * `Media3 Transformer` + OpenGL ES 3.0 fast-path, or software NDK `FFmpeg` fallback.
     */
    suspend fun classifyVideoRouting(job: MediaJob): VideoExecutionTier {
        if (requiresFfmpegDirectly(job)) {
            return VideoExecutionTier.FFMPEG_SOFTWARE
        }
        return when (job) {
            is MediaJob.StudioExport -> {
                val untouchedOriginal = !job.hasVisualFilters &&
                    !job.hasAudioFilters &&
                    !job.explicitVideoQuality &&
                    !job.explicitAudioBitrate &&
                    job.videoBitrateBps == null &&
                    job.targetSizeBytes == null &&
                    job.videoCodec == VideoCodecOption.MATCH_SOURCE &&
                    (job.audioCodec == AudioCodecOption.MATCH_SOURCE || job.audioCodec == AudioCodecOption.MUTE) &&
                    job.keptSegments.size <= 1
                if (untouchedOriginal) VideoExecutionTier.STREAM_COPY_REMUX
                else VideoExecutionTier.MEDIA3_TRANSFORMER_HW
            }
            is MediaJob.TrimConvert -> {
                val untouchedOriginal = !job.hasVisualTransforms &&
                    job.videoCodec == VideoCodecOption.MATCH_SOURCE &&
                    (job.audioCodec == AudioCodecOption.MATCH_SOURCE || job.audioCodec == AudioCodecOption.MUTE) &&
                    job.replacementAudioUri == null &&
                    job.container == ContainerFormat.MP4
                if (untouchedOriginal) VideoExecutionTier.STREAM_COPY_REMUX
                else VideoExecutionTier.MEDIA3_TRANSFORMER_HW
            }
            is MediaJob.Split -> VideoExecutionTier.STREAM_COPY_REMUX
            is MediaJob.Merge -> {
                val hasClipEdits = job.clipSpecs.any {
                    it.trimStartMs > 0L || it.trimEndMs != null || it.hasGainChange
                }
                val isCleanCopy = !hasClipEdits &&
                    job.videoCodec == VideoCodecOption.MATCH_SOURCE &&
                    job.audioCodec == AudioCodecOption.MATCH_SOURCE &&
                    job.targetHeightPx == null &&
                    job.targetFps == null
                if (isCleanCopy) VideoExecutionTier.STREAM_COPY_REMUX
                else VideoExecutionTier.MEDIA3_TRANSFORMER_HW
            }
            else -> VideoExecutionTier.MEDIA3_TRANSFORMER_HW
        }
    }

    private suspend fun requiresFfmpegForStudioExport(job: MediaJob.StudioExport): Boolean {
        if (hasLegacyInputContainer(listOf(job.inputUri))) return true
        val ext = runCatching { containerExtensionResolver(job.inputUri)?.lowercase(Locale.US) }.getOrNull()
        if (LibVlcAudioRenderer.requiresLibVlcPreRender(ext, job.inputUri)) return true

        val sourceMeta = runCatching { metadataResolver(job.inputUri) }.getOrNull()
        val hasCubeLut = !job.lutFilePath.isNullOrBlank() && job.lutIntensity > 0.005f
        // Media3 SingleColorLut OpenGL shader operates in SDR (supports HDR sources when hdrToSdrToneMap = true).
        val lutRequiresFfmpeg = hasCubeLut && sourceMeta?.videoStream?.isTenBitOrHdr == true && !job.hdrToSdrToneMap

        val hasComplexFilters = job.stabilizeVideo ||
            job.smoothMotionInterpolate ||
            job.reverseMode != ReverseMode.NONE ||
            job.watermarkText.isNotBlank() ||
            job.watermarkImageUri != null ||
            (job.aspectFitMode == AspectFitMode.BLUR_PAD && job.aspectRatioPreset != AspectRatioPreset.ORIGINAL) ||
            job.hasAudioFilters ||
            job.editedTags != null ||
            job.coverArtImageUri != null ||
            job.coverImageToVideoUri != null ||
            job.subtitleAction == StudioSubtitleAction.BURN_IN ||
            job.externalSubtitleUri != null ||
            job.selectedAudioTrackIndex > 0 ||
            job.targetFps != null ||
            job.targetAudioChannels != null ||
            job.targetAudioSampleRateHz != null ||
            lutRequiresFfmpeg

        val report = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = job.container,
                videoCodec = job.videoCodec,
                audioCodec = job.audioCodec,
                extractAudioOnly = job.extractAudioOnly,
                hasCoverImageToVideo = job.coverImageToVideoUri != null,
                hdrToSdrToneMap = job.hdrToSdrToneMap,
                subtitleAction = job.subtitleAction,
                hasExternalSubtitle = job.externalSubtitleUri != null,
                selectedAudioTrackIndex = job.selectedAudioTrackIndex,
                selectedSubtitleTrackIndex = job.selectedSubtitleTrackIndex,
                hasComplexFfmpegFilters = hasComplexFilters,
                hasMultiCutRipple = job.keptSegments.size > 1
            ),
            source = sourceMeta,
            capabilities = encoderCapabilitiesProvider()
        )
        return report.routing.target == ExportEngineTarget.FFMPEG_GPL
    }

    private suspend fun hasLegacyInputContainer(uris: List<Uri>): Boolean {
        val legacyExts = setOf("avi", "flv", "wmv", "asf", "rmvb", "vob", "ts", "mts", "m2ts", "mpg", "mpeg")
        for (uri in uris) {
            val ext = runCatching { containerExtensionResolver(uri)?.lowercase(Locale.US) }
                .getOrNull()
            if (ext != null && ext in legacyExts) {
                return true
            }
        }
        return false
    }
}
