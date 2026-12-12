package com.danielsapps.suite1337.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SingleColorLut
import androidx.media3.muxer.Muxer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.DefaultMuxer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.merge.MergeTransitionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class Media3Engine(
    private val context: Context,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val lutRepository: LutRepository? = null
) : MediaEngine {

    private val transformerThread = HandlerThread("Media3TransformerLooper").apply { start() }
    private val transformerLooper = transformerThread.looper
    private val transformerHandler = Handler(transformerLooper)

    override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
        emit(MediaProgress.Queued)
        try {
            when (job) {
                is MediaJob.StudioExport -> executeStudioExport(job) { emit(it) }
                is MediaJob.TrimConvert -> executeTrimConvert(job) { emit(it) }
                is MediaJob.Split -> executeSplit(job) { emit(it) }
                is MediaJob.Merge -> executeMerge(job) { emit(it) }
                is MediaJob.ExtractAudio -> executeExtractAudio(job) { emit(it) }
                is MediaJob.FrameGrab -> executeFrameGrab(job) { emit(it) }
                is MediaJob.PhotoSlideshow -> executePhotoSlideshow(job) { emit(it) }
                else -> {
                    throw UnsupportedOperationException(
                        "Job ${job.summaryTitle} requires specialized FFmpeg processing."
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            emit(MediaProgress.Error(t, EngineType.MEDIA3))
        }
    }

    private suspend fun executeStudioExport(
        job: MediaJob.StudioExport,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val muxerFactory = Media3MuxerFactoryProvider.factoryFor(job.container, job.audioCodec)
            ?: throw ExportException.createForUnexpected(
                IllegalArgumentException("No Media3 muxer for ${job.container.label} / ${job.audioCodec.label}")
            )
        val supportedVideoMimes = muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_VIDEO)
        val supportedAudioMimes = muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO)

        val isAudioOnly = job.isAudioOnlyOutput || !meta.hasVideo
        val removeAudio = job.audioCodec == AudioCodecOption.MUTE || !meta.hasAudio

        val requestedVideoMime = if (isAudioOnly) null else job.videoCodec.media3Mime
        val requestedAudioMime = when {
            removeAudio || job.audioCodec == AudioCodecOption.MATCH_SOURCE -> null
            else -> job.audioCodec.media3Mime
        }

        if (requestedVideoMime != null && !supportedVideoMimes.contains(requestedVideoMime)) {
            throw ExportException.createForUnexpected(
                IllegalArgumentException("Muxer does not support video codec $requestedVideoMime")
            )
        }
        if (requestedAudioMime != null && !supportedAudioMimes.contains(requestedAudioMime)) {
            throw ExportException.createForUnexpected(
                IllegalArgumentException("Muxer does not support audio codec $requestedAudioMime")
            )
        }

        val segments = job.keptSegments.ifEmpty {
            listOf(TimeRangeMs(0L, meta.durationMs.coerceAtLeast(1000L)))
        }
        val videoEffects = mutableListOf<Effect>()
        if (!isAudioOnly) {
            job.crop?.takeIf { !it.isIdentity }?.let { crop ->
                val leftNdc = (crop.leftFraction.coerceIn(0f, 1f) * 2f) - 1f
                val rightNdc = (crop.rightFraction.coerceIn(0f, 1f) * 2f) - 1f
                val topNdc = 1f - (crop.topFraction.coerceIn(0f, 1f) * 2f)
                val bottomNdc = 1f - (crop.bottomFraction.coerceIn(0f, 1f) * 2f)
                if (rightNdc > leftNdc && topNdc > bottomNdc) {
                    videoEffects += Crop(leftNdc, rightNdc, bottomNdc, topNdc)
                }
            }
            val normalizedClockwiseRotation = ((job.rotationDegrees % 360) + 360) % 360
            if (normalizedClockwiseRotation != 0 || job.flipHorizontal || job.flipVertical) {
                val ccwDegrees = ((360 - normalizedClockwiseRotation) % 360).toFloat()
                videoEffects += ScaleAndRotateTransformation.Builder()
                    .setScale(if (job.flipHorizontal) -1f else 1f, if (job.flipVertical) -1f else 1f)
                    .setRotationDegrees(ccwDegrees)
                    .build()
            }
            job.aspectRatioPreset.ratioWidthToHeight?.let { ratio ->
                val layout = when (job.aspectFitMode) {
                    AspectFitMode.CENTER_CROP -> Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                    AspectFitMode.LETTERBOX_PAD, AspectFitMode.BLUR_PAD -> Presentation.LAYOUT_SCALE_TO_FIT
                }
                videoEffects += Presentation.createForAspectRatio(ratio, layout)
            }
        }

        val isHdrToSdrOpenGl = job.hdrToSdrToneMap && !isAudioOnly
        val hasCubeLut = !isAudioOnly && !job.lutFilePath.isNullOrBlank() && job.lutIntensity > 0.005f
        val canApplyGlLut = hasCubeLut && (meta.videoStream?.isTenBitOrHdr != true || isHdrToSdrOpenGl)
        if (hasCubeLut && !canApplyGlLut) {
            throw ExportException.createForUnexpected(
                IllegalArgumentException("3D LUT shader requires SDR or HDR-to-SDR tone-mapped pipeline.")
            )
        }
        val glLutEffect = if (canApplyGlLut) {
            buildSingleColorLutEffect(job.lutFilePath!!, job.lutIntensity)
        } else null
        if (canApplyGlLut && glLutEffect == null) {
            throw ExportException.createForUnexpected(
                IllegalArgumentException("Unable to load 3D LUT file for OpenGL shader pass.")
            )
        }
        if (glLutEffect != null) {
            videoEffects += glLutEffect
        }

        val keptTotalMs = segments.sumOf { it.durationMs }.coerceAtLeast(500L)
        val sourceShortSide = meta.videoStream?.let { minOf(it.displayWidth, it.displayHeight).takeIf { d -> d > 0 } }
        val targetPlan = job.targetSizeBytes?.takeIf { it > 32 * 1024L && !isAudioOnly }?.let { maxBytes ->
            TargetSizeCalculator.calculateVideoPlan(
                sourceFileSizeBytes = meta.fileSizeBytes,
                sourceDurationMs = meta.durationMs,
                selectedStartMs = 0L,
                selectedEndMs = keptTotalMs,
                speedFactor = job.speedFactor,
                sourceShortSidePx = sourceShortSide,
                targetMaxBytes = maxBytes,
                videoCodec = job.videoCodec,
                muteAudio = removeAudio,
                lockResolution = job.lockResolution,
                requestedMaxShortSidePx = job.targetHeightPx,
                hasVisualOrContainerChanges = job.hasVisualFilters || job.videoCodec != VideoCodecOption.MATCH_SOURCE
            )
        }
        val effectiveShortSide = if (!isAudioOnly) {
            targetPlan?.takeIf { !it.alreadyFits }?.recommendedShortSidePx ?: job.targetHeightPx
        } else null
        effectiveShortSide?.let { videoEffects += Presentation.createForShortSide(it) }

        val editedItems = segments.map { seg ->
            val mediaItem = buildClippedMediaItem(job.inputUri, seg.startMs, seg.endMs)
            EditedMediaItem.Builder(mediaItem).apply {
                if (isAudioOnly) setRemoveVideo(true)
                if (removeAudio) setRemoveAudio(true)
                val audioProcessors = mutableListOf<AudioProcessor>()
                if (isAudioOnly && abs(job.speedFactor - 1.0f) > 0.001f) {
                    val factor = job.speedFactor.coerceIn(0.25f, 4.0f)
                    audioProcessors += SonicAudioProcessor().apply {
                        setSpeed(factor)
                        setPitch(1.0f)
                    }
                }
                if (audioProcessors.isNotEmpty() || videoEffects.isNotEmpty()) {
                    setEffects(Effects(audioProcessors, videoEffects))
                }
                if (!isAudioOnly && abs(job.speedFactor - 1.0f) > 0.001f) {
                    val factor = job.speedFactor.coerceIn(0.25f, 4.0f)
                    setSpeed(
                        object : SpeedProvider {
                            override fun getSpeed(timeUs: Long): Float = factor
                            override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
                        }
                    )
                    setFrameRate(job.targetFps ?: 60)
                }
            }.build()
        }

        val sequence = when {
            !isAudioOnly && !removeAudio -> EditedMediaItemSequence.withAudioAndVideoFrom(editedItems)
            !isAudioOnly -> EditedMediaItemSequence.withVideoFrom(editedItems)
            else -> EditedMediaItemSequence.withAudioFrom(editedItems)
        }
        val composition = Composition.Builder(sequence).apply {
            if (isHdrToSdrOpenGl) {
                setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            }
        }.build()

        val sourceVideoMime = meta.videoStream?.codecMime
        val sourceAudioMime = meta.audioStream?.codecMime
        val sourceCompatible = (isAudioOnly || sourceVideoMime == null || supportedVideoMimes.contains(sourceVideoMime)) &&
            (removeAudio || sourceAudioMime == null || supportedAudioMimes.contains(sourceAudioMime))
        val isRemuxing = !job.hasVisualFilters &&
            !job.hasAudioFilters &&
            !job.explicitVideoQuality &&
            job.videoBitrateBps == null &&
            job.targetSizeBytes == null &&
            job.videoCodec == VideoCodecOption.MATCH_SOURCE &&
            (job.audioCodec == AudioCodecOption.MATCH_SOURCE || job.audioCodec == AudioCodecOption.MUTE) &&
            segments.size == 1 &&
            sourceCompatible

        val targetVideoBitrateBps = when {
            isAudioOnly -> null
            targetPlan != null && !targetPlan.alreadyFits -> targetPlan.recommendedVideoBitrateBps
            job.videoBitrateBps != null -> job.videoBitrateBps
            else -> null
        }

        val effectiveVideoMime = when {
            isAudioOnly -> null
            requestedVideoMime != null -> requestedVideoMime
            isHdrToSdrOpenGl || glLutEffect != null -> supportedVideoMimes.firstOrNull { it == MimeTypes.VIDEO_H264 }
                ?: supportedVideoMimes.firstOrNull()
                ?: MimeTypes.VIDEO_H264
            targetVideoBitrateBps != null -> supportedVideoMimes.firstOrNull() ?: MimeTypes.VIDEO_H264
            !sourceCompatible -> supportedVideoMimes.firstOrNull() ?: MimeTypes.VIDEO_H264
            else -> null
        }
        val effectiveAudioMime = when {
            removeAudio -> null
            requestedAudioMime != null -> requestedAudioMime
            !sourceCompatible -> supportedAudioMimes.firstOrNull() ?: MimeTypes.AUDIO_AAC
            else -> null
        }

        val outExt = job.container.extension
        val outMime = job.container.mimeType
        val scratchOut = storage.createScratchFile("studio", outExt)

        try {
            runTransformerSession(
                composition = composition,
                outputFile = scratchOut,
                videoMimeType = effectiveVideoMime,
                audioMimeType = effectiveAudioMime,
                targetVideoBitrateBps = targetVideoBitrateBps,
                muxerFactory = muxerFactory,
                onProgress = { pct ->
                    emitProgress(
                        MediaProgress.Running(
                            percent = pct,
                            isRemuxing = isRemuxing,
                            engine = EngineType.MEDIA3,
                            statusMessage = if (isRemuxing) {
                                context.getString(R.string.engine_status_remux_container, job.container.extension)
                            } else {
                                context.getString(R.string.engine_status_hw_encode_container, job.container.extension)
                            }
                        )
                    )
                }
            )

            val maxCap = job.targetSizeBytes
            if (job.strictSizeCap && maxCap != null && targetVideoBitrateBps != null && scratchOut.length() > maxCap) {
                val tighter = (targetVideoBitrateBps * TargetSizeCalculator.STRICT_RETRY_MULTIPLIER)
                    .toInt().coerceAtLeast(150_000)
                scratchOut.delete()
                runTransformerSession(
                    composition = composition,
                    outputFile = scratchOut,
                    videoMimeType = effectiveVideoMime ?: MimeTypes.VIDEO_H264,
                    audioMimeType = effectiveAudioMime,
                    targetVideoBitrateBps = tighter,
                    muxerFactory = muxerFactory,
                    onProgress = { pct ->
                        emitProgress(
                            MediaProgress.Running(
                                percent = pct,
                                isRemuxing = false,
                                engine = EngineType.MEDIA3,
                                statusMessage = context.getString(R.string.engine_status_strict_cap_retry)
                            )
                        )
                    }
                )
            }

            val savedUri = storage.commitScratchFile(
                scratchFile = scratchOut,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = meta.fileName.substringBeforeLast('.'),
                extension = outExt,
                mimeType = outMime,
                resolutionLabel = effectiveShortSide?.let { "${it}p" },
                codecLabel = if (isAudioOnly) job.audioCodec.name.lowercase() else job.videoCodec.name.lowercase(),
                toolLabel = "studio"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = savedUri,
                    engineUsed = EngineType.MEDIA3,
                    wasRemuxed = isRemuxing
                )
            )
        } finally {
            scratchOut.delete()
        }
    }

    private suspend fun executeTrimConvert(
        job: MediaJob.TrimConvert,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        val muxerFactory = DefaultMuxer.Factory()
        val supportedVideoMimes = muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_VIDEO)
        val supportedAudioMimes = muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO)

        val sourceVideoMime = meta.videoStream?.codecMime
        val sourceAudioMime = meta.audioStream?.codecMime

        val requestedVideoMime = job.videoCodec.media3Mime
        val requestedAudioMime = when (job.audioCodec) {
            AudioCodecOption.MUTE, AudioCodecOption.MATCH_SOURCE -> null
            else -> job.audioCodec.media3Mime
        }

        if (requestedVideoMime != null && !supportedVideoMimes.contains(requestedVideoMime)) {
            throw ExportException.createForUnexpected(
                IllegalArgumentException("DefaultMuxer does not support video codec $requestedVideoMime")
            )
        }
        if (requestedAudioMime != null && !supportedAudioMimes.contains(requestedAudioMime)) {
            throw ExportException.createForUnexpected(
                IllegalArgumentException("DefaultMuxer does not support audio codec $requestedAudioMime")
            )
        }

        val sourceCompatibleWithMp4Muxer =
            (sourceVideoMime == null || supportedVideoMimes.contains(sourceVideoMime)) &&
                (sourceAudioMime == null || job.audioCodec == AudioCodecOption.MUTE || supportedAudioMimes.contains(sourceAudioMime))

        val isRemuxing = !job.hasVisualTransforms &&
            job.videoCodec == VideoCodecOption.MATCH_SOURCE &&
            (job.audioCodec == AudioCodecOption.MATCH_SOURCE || job.audioCodec == AudioCodecOption.MUTE) &&
            job.replacementAudioUri == null &&
            job.container == ContainerFormat.MP4 &&
            sourceCompatibleWithMp4Muxer

        val mediaItem = buildClippedMediaItem(job.inputUri, job.startMs, job.endMs)
        val videoEffects = mutableListOf<Effect>()

        job.crop?.takeIf { !it.isIdentity }?.let { crop ->
            val leftNdc = (crop.leftFraction.coerceIn(0f, 1f) * 2f) - 1f
            val rightNdc = (crop.rightFraction.coerceIn(0f, 1f) * 2f) - 1f
            val topNdc = 1f - (crop.topFraction.coerceIn(0f, 1f) * 2f)
            val bottomNdc = 1f - (crop.bottomFraction.coerceIn(0f, 1f) * 2f)
            if (rightNdc > leftNdc && topNdc > bottomNdc) {
                videoEffects += Crop(leftNdc, rightNdc, bottomNdc, topNdc)
            }
        }

        val normalizedClockwiseRotation = ((job.rotationDegrees % 360) + 360) % 360
        if (normalizedClockwiseRotation != 0 || job.flipHorizontal || job.flipVertical) {
            val ccwDegrees = ((360 - normalizedClockwiseRotation) % 360).toFloat()
            val scaleX = if (job.flipHorizontal) -1f else 1f
            val scaleY = if (job.flipVertical) -1f else 1f
            videoEffects += ScaleAndRotateTransformation.Builder()
                .setScale(scaleX, scaleY)
                .setRotationDegrees(ccwDegrees)
                .build()
        }

        job.aspectRatioPreset.ratioWidthToHeight?.let { ratio ->
            val layout = when (job.aspectFitMode) {
                AspectFitMode.LETTERBOX_PAD, AspectFitMode.BLUR_PAD -> Presentation.LAYOUT_SCALE_TO_FIT
                AspectFitMode.CENTER_CROP -> Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            }
            videoEffects += Presentation.createForAspectRatio(ratio, layout)
        }

        val removePrimaryAudio = job.audioCodec == AudioCodecOption.MUTE || job.replacementAudioUri != null

        // Unified TargetSizeCalculator planning (supports auto resolution step-down & strict size cap)
        val sourceShortSide = meta.videoStream?.let { minOf(it.displayWidth, it.displayHeight).takeIf { d -> d > 0 } }
        val targetPlan: VideoTargetPlan? = job.targetSizeBytes?.takeIf { it > 32 * 1024L && meta.hasVideo }?.let { maxBytes ->
            TargetSizeCalculator.calculateVideoPlan(
                sourceFileSizeBytes = meta.fileSizeBytes,
                sourceDurationMs = meta.durationMs,
                selectedStartMs = job.startMs,
                selectedEndMs = job.endMs,
                speedFactor = job.speedFactor,
                sourceShortSidePx = sourceShortSide,
                targetMaxBytes = maxBytes,
                videoCodec = job.videoCodec,
                muteAudio = removePrimaryAudio && job.replacementAudioUri == null,
                lockResolution = job.lockResolution,
                requestedMaxShortSidePx = job.targetHeightPx,
                hasVisualOrContainerChanges = (job.crop != null && !job.crop.isIdentity) ||
                    (job.rotationDegrees % 360 != 0) ||
                    job.flipHorizontal ||
                    job.flipVertical ||
                    job.aspectRatioPreset != AspectRatioPreset.ORIGINAL ||
                    job.videoCodec != VideoCodecOption.MATCH_SOURCE ||
                    job.container != ContainerFormat.MP4
            )
        }

        val effectiveTargetShortSide = when {
            targetPlan != null && !targetPlan.alreadyFits -> targetPlan.recommendedShortSidePx
            else -> job.targetHeightPx
        }
        effectiveTargetShortSide?.let { shortSide ->
            videoEffects += Presentation.createForShortSide(shortSide)
        }

        val itemBuilder = EditedMediaItem.Builder(mediaItem)
        if (!meta.hasVideo) {
            itemBuilder.setRemoveVideo(true)
        }
        if (removePrimaryAudio) {
            itemBuilder.setRemoveAudio(true)
        }
        if (videoEffects.isNotEmpty()) {
            itemBuilder.setEffects(Effects(emptyList<AudioProcessor>(), videoEffects))
        }
        if (abs(job.speedFactor - 1.0f) > 0.001f) {
            val factor = job.speedFactor.coerceIn(0.25f, 4.0f)
            itemBuilder.setSpeed(
                object : SpeedProvider {
                    override fun getSpeed(timeUs: Long): Float = factor
                    override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
                }
            )
            itemBuilder.setFrameRate(60)
        }
        val primaryEditedItem = itemBuilder.build()

        val composition = if (job.replacementAudioUri != null && meta.hasVideo) {
            val videoSeq = EditedMediaItemSequence.withVideoFrom(listOf(primaryEditedItem))
            val clipDurationMs = ((job.endMs ?: meta.durationMs) - job.startMs.coerceAtLeast(0L))
                .coerceAtLeast(0L)
            val speedAdjustedDurationMs = if (clipDurationMs > 0L && abs(job.speedFactor - 1.0f) > 0.001f) {
                (clipDurationMs / job.speedFactor.coerceIn(0.25f, 4.0f)).toLong().coerceAtLeast(100L)
            } else {
                clipDurationMs
            }
            val replacementMediaItem = if (!job.loopReplacementAudio && speedAdjustedDurationMs > 0L) {
                buildClippedMediaItem(job.replacementAudioUri, 0L, speedAdjustedDurationMs)
            } else {
                MediaItem.fromUri(job.replacementAudioUri)
            }
            val replacementAudioItem = EditedMediaItem.Builder(replacementMediaItem)
                .setRemoveVideo(true)
                .build()
            val audioSeq = EditedMediaItemSequence.withAudioFrom(listOf(replacementAudioItem))
                .buildUpon()
                .setIsLooping(job.loopReplacementAudio)
                .build()
            Composition.Builder(videoSeq, audioSeq).build()
        } else if (meta.hasVideo && !removePrimaryAudio && meta.hasAudio) {
            Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(listOf(primaryEditedItem))
            ).build()
        } else if (meta.hasVideo) {
            Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(listOf(primaryEditedItem))
            ).build()
        } else {
            Composition.Builder(
                EditedMediaItemSequence.withAudioFrom(listOf(primaryEditedItem))
            ).build()
        }

        val targetVideoBitrateBps: Int? = targetPlan?.takeIf { !it.alreadyFits }?.recommendedVideoBitrateBps

        val outputExt = if (meta.hasVideo) "mp4" else "m4a"
        val outputMime = if (meta.hasVideo) "video/mp4" else "audio/mp4"
        val scratchOut = storage.createScratchFile("trim", outputExt)

        try {
            val effectiveVideoMime = when {
                !meta.hasVideo -> null
                requestedVideoMime != null -> requestedVideoMime
                targetVideoBitrateBps != null -> MimeTypes.VIDEO_H264
                !sourceCompatibleWithMp4Muxer -> MimeTypes.VIDEO_H264
                else -> null
            }
            val effectiveAudioMime = when {
                removePrimaryAudio && job.replacementAudioUri == null -> null
                requestedAudioMime != null -> requestedAudioMime
                !sourceCompatibleWithMp4Muxer && meta.hasAudio -> MimeTypes.AUDIO_AAC
                else -> null
            }

            runTransformerSession(
                composition = composition,
                outputFile = scratchOut,
                videoMimeType = effectiveVideoMime,
                audioMimeType = effectiveAudioMime,
                targetVideoBitrateBps = targetVideoBitrateBps,
                onProgress = { pct ->
                    emitProgress(
                        MediaProgress.Running(
                            percent = pct,
                            isRemuxing = isRemuxing,
                            engine = EngineType.MEDIA3,
                            statusMessage = if (isRemuxing) {
                                context.getString(R.string.engine_status_remux_plain)
                            } else {
                                context.getString(R.string.engine_status_hw_transcode)
                            }
                        )
                    )
                }
            )

            // Strict size cap safety check: if VBR overshot targetSizeBytes, retry once at 0.85x bitrate
            val maxCap = job.targetSizeBytes
            if (job.strictSizeCap && maxCap != null && targetVideoBitrateBps != null && scratchOut.length() > maxCap) {
                val tighterBitrate = (targetVideoBitrateBps * TargetSizeCalculator.STRICT_RETRY_MULTIPLIER)
                    .toInt().coerceAtLeast(150_000)
                scratchOut.delete()
                emitProgress(
                    MediaProgress.Running(
                        percent = 5,
                        isRemuxing = false,
                        engine = EngineType.MEDIA3,
                        statusMessage = context.getString(
                            R.string.engine_status_strict_cap_tighten,
                            MediaMetadataInfo.formatBytes(maxCap)
                        )
                    )
                )
                runTransformerSession(
                    composition = composition,
                    outputFile = scratchOut,
                    videoMimeType = effectiveVideoMime ?: MimeTypes.VIDEO_H264,
                    audioMimeType = effectiveAudioMime,
                    targetVideoBitrateBps = tighterBitrate,
                    onProgress = { pct ->
                        emitProgress(
                            MediaProgress.Running(
                                percent = pct,
                                isRemuxing = false,
                                engine = EngineType.MEDIA3,
                                statusMessage = context.getString(R.string.engine_status_strict_cap_retry)
                            )
                        )
                    }
                )
            }

            val savedUri = storage.commitScratchFile(
                scratchFile = scratchOut,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = meta.fileName.substringBeforeLast('.'),
                extension = outputExt,
                mimeType = outputMime,
                toolLabel = "trim"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = savedUri,
                    engineUsed = EngineType.MEDIA3,
                    wasRemuxed = isRemuxing
                )
            )
        } finally {
            scratchOut.delete()
        }
    }

    private suspend fun executeSplit(
        job: MediaJob.Split,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        require(job.segments.isNotEmpty()) { "Split job requires at least one segment." }
        val meta = inspector.inspect(job.inputUri)
        val muxerFactory = DefaultMuxer.Factory()
        val canRemux = (meta.videoStream?.codecMime?.let {
            muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_VIDEO).contains(it)
        } ?: true) && (meta.audioStream?.codecMime?.let {
            muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO).contains(it)
        } ?: true)

        val outputExt = if (meta.hasVideo) "mp4" else "m4a"
        val outputMime = if (meta.hasVideo) "video/mp4" else "audio/mp4"
        val baseName = meta.fileName.substringBeforeLast('.')
        val savedUris = mutableListOf<Uri>()
        val totalSegments = job.segments.size

        job.segments.forEachIndexed { index, range ->
            val clipped = buildClippedMediaItem(job.inputUri, range.startMs, range.endMs)
            val edited = EditedMediaItem.Builder(clipped)
                .setRemoveVideo(!meta.hasVideo)
                .build()
            val sequence = when {
                meta.hasVideo && meta.hasAudio -> EditedMediaItemSequence.withAudioAndVideoFrom(listOf(edited))
                meta.hasVideo -> EditedMediaItemSequence.withVideoFrom(listOf(edited))
                else -> EditedMediaItemSequence.withAudioFrom(listOf(edited))
            }
            val composition = Composition.Builder(sequence).build()
            val scratch = storage.createScratchFile("split_${index + 1}", outputExt)
            try {
                runTransformerSession(
                    composition = composition,
                    outputFile = scratch,
                    videoMimeType = if (!canRemux && meta.hasVideo) MimeTypes.VIDEO_H264 else null,
                    audioMimeType = if (!canRemux && meta.hasAudio) MimeTypes.AUDIO_AAC else null,
                    targetVideoBitrateBps = null,
                    onProgress = { segPct ->
                        val overall = ((index * 100) + segPct) / totalSegments
                        emitProgress(
                            MediaProgress.Running(
                                percent = overall.coerceIn(0, 99),
                                isRemuxing = canRemux,
                                engine = EngineType.MEDIA3,
                                statusMessage = context.getString(
                                    R.string.engine_status_split_part,
                                    index + 1,
                                    totalSegments
                                )
                            )
                        )
                    }
                )
                val uri = storage.commitScratchFile(
                    scratchFile = scratch,
                    explicitTargetUri = if (totalSegments == 1) job.explicitOutputUri else null,
                    suggestedBaseName = "${baseName}_part${index + 1}",
                    extension = outputExt,
                    mimeType = outputMime
                )
                savedUris += uri
            } finally {
                scratch.delete()
            }
        }

        emitProgress(
            MediaProgress.Success(
                outputUri = savedUris.first(),
                additionalOutputUris = savedUris.drop(1),
                engineUsed = EngineType.MEDIA3,
                wasRemuxed = canRemux
            )
        )
    }

    private suspend fun executeMerge(
        job: MediaJob.Merge,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        require(job.inputUris.size >= 2) { "Merge requires at least 2 media files." }
        val metas = job.inputUris.map { inspector.inspect(it) }
        val allVideo = metas.all { it.hasVideo }
        val anyVideo = metas.any { it.hasVideo }
        val allHaveAudio = metas.all { it.hasAudio }

        if (anyVideo && !allVideo) {
            throw IllegalArgumentException("Cannot merge audio-only files with video files in a single track.")
        }

        if (job.transitionType != MergeTransitionType.CUT || job.normalizeLoudness) {
            throw ExportException.createForUnexpected(
                IllegalArgumentException("Transitions and loudness normalization require FFmpeg.")
            )
        }

        val muxerFactory = Media3MuxerFactoryProvider.factoryFor(job.container, job.audioCodec)
            ?: throw ExportException.createForUnexpected(
                IllegalArgumentException("No Media3 muxer for ${job.container.label} / ${job.audioCodec.label}")
            )
        val first = metas.first()
        val hasPerClipEdits = job.clipSpecs.any {
            it.trimStartMs > 0L || it.trimEndMs != null || it.hasGainChange
        }
        val sameVideoFormat = allVideo && metas.all {
            it.videoStream?.codecMime == first.videoStream?.codecMime &&
                it.videoStream?.displayWidth == first.videoStream?.displayWidth &&
                it.videoStream?.displayHeight == first.videoStream?.displayHeight
        }
        val sameAudioFormat = allHaveAudio && metas.all {
            it.audioStream?.codecMime == first.audioStream?.codecMime &&
                it.audioStream?.sampleRateHz == first.audioStream?.sampleRateHz &&
                it.audioStream?.channelCount == first.audioStream?.channelCount
        }
        val muxerSupportsCodecs = (first.videoStream?.codecMime?.let {
            muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_VIDEO).contains(it)
        } ?: true) && (first.audioStream?.codecMime?.let {
            muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO).contains(it)
        } ?: true)

        val canAttemptTransmux = !hasPerClipEdits &&
            job.videoCodec == VideoCodecOption.MATCH_SOURCE &&
            job.audioCodec == AudioCodecOption.MATCH_SOURCE &&
            job.targetHeightPx == null &&
            job.targetFps == null &&
            muxerSupportsCodecs &&
            (if (allVideo) sameVideoFormat else true) &&
            (if (allHaveAudio) sameAudioFormat else metas.none { it.hasAudio })

        val removeAudio = job.audioCodec == AudioCodecOption.MUTE
        val editedItems = metas.mapIndexed { idx, info ->
            val spec = job.clipSpecs.getOrNull(idx)
            val mediaItem = if (spec != null && (spec.trimStartMs > 0L || spec.trimEndMs != null)) {
                buildClippedMediaItem(info.uri, spec.trimStartMs, spec.trimEndMs)
            } else {
                MediaItem.fromUri(info.uri)
            }
            EditedMediaItem.Builder(mediaItem).apply {
                if (!allVideo) setRemoveVideo(true)
                if (removeAudio) setRemoveAudio(true)
                val audioProcessors = mutableListOf<AudioProcessor>()
                if (!removeAudio && spec?.hasGainChange == true) {
                    audioProcessors += com.danielsapps.suite1337.core.media.dsp.ChannelBalanceAndGainAudioProcessor().apply {
                        linearGain = Math.pow(10.0, spec.gainDb.toDouble() / 20.0).toFloat()
                    }
                }
                val videoEffects = mutableListOf<Effect>()
                if (allVideo && job.targetHeightPx != null) {
                    videoEffects += Presentation.createForShortSide(job.targetHeightPx)
                }
                if (audioProcessors.isNotEmpty() || videoEffects.isNotEmpty()) {
                    setEffects(Effects(audioProcessors, videoEffects))
                }
                if (allVideo && job.targetFps != null) {
                    setFrameRate(job.targetFps)
                }
            }.build()
        }

        val outputExt = job.container.extension
        val outputMime = job.container.mimeType

        suspend fun runMergeAttempt(transmux: Boolean): Pair<Uri, Boolean> {
            val sequence = when {
                allVideo && !removeAudio && metas.any { it.hasAudio } ->
                    EditedMediaItemSequence.withAudioAndVideoFrom(editedItems)
                allVideo ->
                    EditedMediaItemSequence.withVideoFrom(editedItems)
                else ->
                    EditedMediaItemSequence.withAudioFrom(editedItems)
            }

            val compBuilder = Composition.Builder(sequence)
            if (transmux) {
                if (allVideo) compBuilder.setTransmuxVideo(true)
                if (allHaveAudio && !removeAudio) compBuilder.setTransmuxAudio(true)
            } else if (allVideo) {
                val targetHeight = job.targetHeightPx ?: first.videoStream?.displayHeight ?: 1080
                val targetWidth = if (job.targetHeightPx != null && first.videoStream != null && first.videoStream.displayHeight > 0) {
                    val aspect = first.videoStream.displayWidth.toFloat() / first.videoStream.displayHeight.toFloat()
                    ((targetHeight * aspect).toInt() / 2) * 2
                } else {
                    first.videoStream?.displayWidth ?: 1920
                }
                compBuilder.setEffects(
                    Effects(
                        emptyList(),
                        listOf(
                            Presentation.createForWidthAndHeight(
                                targetWidth.coerceAtLeast(16),
                                targetHeight.coerceAtLeast(16),
                                Presentation.LAYOUT_SCALE_TO_FIT
                            )
                        )
                    )
                )
            }

            val scratch = storage.createScratchFile("merge", outputExt)
            try {
                val requestedVidMime = when {
                    !allVideo || transmux -> null
                    job.videoCodec != VideoCodecOption.MATCH_SOURCE -> job.videoCodec.media3Mime
                    else -> MimeTypes.VIDEO_H264
                }
                val requestedAudMime = when {
                    removeAudio || transmux -> null
                    job.audioCodec != AudioCodecOption.MATCH_SOURCE -> job.audioCodec.media3Mime
                    metas.any { it.hasAudio } -> MimeTypes.AUDIO_AAC
                    else -> null
                }

                runTransformerSession(
                    composition = compBuilder.build(),
                    outputFile = scratch,
                    videoMimeType = requestedVidMime,
                    audioMimeType = requestedAudMime,
                    targetVideoBitrateBps = null,
                    muxerFactory = muxerFactory,
                    onProgress = { pct ->
                        emitProgress(
                            MediaProgress.Running(
                                percent = pct,
                                isRemuxing = transmux,
                                engine = EngineType.MEDIA3,
                                statusMessage = if (transmux) {
                                context.getString(R.string.engine_status_merge_copy)
                            } else {
                                context.getString(R.string.engine_status_merge_encode)
                            }
                            )
                        )
                    }
                )

                val saved = storage.commitScratchFile(
                    scratchFile = scratch,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${first.fileName.substringBeforeLast('.')}_merged",
                    extension = outputExt,
                    mimeType = outputMime
                )
                return saved to transmux
            } finally {
                scratch.delete()
            }
        }

        val (resultUri, wasTransmuxed) = if (canAttemptTransmux) {
            try {
                runMergeAttempt(transmux = true)
            } catch (_: ExportException) {
                // Bitstream headers (e.g. SPS/PPS) differed across clips; seamlessly re-encode via Media3
                runMergeAttempt(transmux = false)
            }
        } else {
            runMergeAttempt(transmux = false)
        }

        emitProgress(
            MediaProgress.Success(
                outputUri = resultUri,
                engineUsed = EngineType.MEDIA3,
                wasRemuxed = wasTransmuxed
            )
        )
    }

    private suspend fun executeExtractAudio(
        job: MediaJob.ExtractAudio,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = inspector.inspect(job.inputUri)
        if (!meta.hasAudio) {
            throw IllegalArgumentException("The selected file does not contain an audio stream.")
        }

        val muxerFactory = DefaultMuxer.Factory()
        val supportedAudioMimes = muxerFactory.getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO)
        val sourceAudioMime = meta.audioStream?.codecMime

        val requestedMime = when (job.audioCodec) {
            AudioCodecOption.MATCH_SOURCE -> null
            else -> job.audioCodec.media3Mime
        }

        if (requestedMime != null && !supportedAudioMimes.contains(requestedMime)) {
            throw ExportException.createForUnexpected(
                IllegalArgumentException("DefaultMuxer does not support audio codec $requestedMime")
            )
        }

        val canRemuxAudio = job.audioCodec == AudioCodecOption.MATCH_SOURCE &&
            sourceAudioMime != null &&
            supportedAudioMimes.contains(sourceAudioMime)

        val targetAudioMime = when {
            canRemuxAudio -> null
            requestedMime != null -> requestedMime
            else -> MimeTypes.AUDIO_AAC
        }

        val clipped = buildClippedMediaItem(job.inputUri, job.startMs, job.endMs)
        val edited = EditedMediaItem.Builder(clipped)
            .setRemoveVideo(true)
            .build()
        val composition = Composition.Builder(
            EditedMediaItemSequence.withAudioFrom(listOf(edited))
        ).build()

        val scratch = storage.createScratchFile("audio", "m4a")
        try {
            runTransformerSession(
                composition = composition,
                outputFile = scratch,
                videoMimeType = null,
                audioMimeType = targetAudioMime,
                targetVideoBitrateBps = null,
                onProgress = { pct ->
                    emitProgress(
                        MediaProgress.Running(
                            percent = pct,
                            isRemuxing = canRemuxAudio,
                            engine = EngineType.MEDIA3,
                            statusMessage = if (canRemuxAudio) {
                                context.getString(R.string.engine_status_extract_copy)
                            } else {
                                context.getString(R.string.engine_status_extract_aac)
                            }
                        )
                    )
                }
            )
            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_audio",
                extension = "m4a",
                mimeType = "audio/mp4"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.MEDIA3,
                    wasRemuxed = canRemuxAudio
                )
            )
        } finally {
            scratch.delete()
        }
    }

    private suspend fun executeFrameGrab(
        job: MediaJob.FrameGrab,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        emitProgress(
            MediaProgress.Running(
                percent = 25,
                engine = EngineType.MEDIA3,
                statusMessage = context.getString(R.string.engine_status_frame_decode)
            )
        )
        val meta = inspector.inspect(job.inputUri)
        val bitmap = inspector.extractHighResFrame(job.inputUri, job.timestampMs)
        try {
            emitProgress(
                MediaProgress.Running(
                    percent = 75,
                    engine = EngineType.MEDIA3,
                    statusMessage = context.getString(
                        R.string.engine_status_frame_save,
                        job.format.extension.uppercase()
                    )
                )
            )
            val compressFormat = when (job.format) {
                FrameImageFormat.PNG -> Bitmap.CompressFormat.PNG
                FrameImageFormat.JPEG -> Bitmap.CompressFormat.JPEG
            }
            val savedUri = storage.saveBitmapToMediaStore(
                bitmap = bitmap,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${meta.fileName.substringBeforeLast('.')}_frame_${job.timestampMs}ms",
                format = compressFormat,
                quality = job.jpegQuality
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = savedUri,
                    engineUsed = EngineType.MEDIA3,
                    wasRemuxed = false
                )
            )
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun executePhotoSlideshow(
        job: MediaJob.PhotoSlideshow,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        require(job.imageUris.isNotEmpty()) { "Photo slideshow requires at least 1 photo." }

        val slideDurationMs = job.slideDurationMs.coerceIn(500L, 30_000L)
        val ratio = job.aspectRatioPreset.ratioWidthToHeight ?: (16f / 9f)
        val outH = (job.targetHeightPx.coerceIn(360, 2160) / 2) * 2
        val outW = (((outH * ratio).toInt() / 2) * 2).coerceAtLeast(16)

        val presentation = Presentation.createForWidthAndHeight(
            outW,
            outH,
            Presentation.LAYOUT_SCALE_TO_FIT
        )
        val slideEffects = Effects(emptyList(), listOf(presentation))

        val imageItems = job.imageUris.map { uri ->
            val mediaItem = MediaItem.Builder()
                .setUri(uri)
                .setImageDurationMs(slideDurationMs)
                .build()
            EditedMediaItem.Builder(mediaItem)
                .setFrameRate(30)
                .setEffects(slideEffects)
                .build()
        }

        val videoSequence = EditedMediaItemSequence.withVideoFrom(imageItems)

        val composition = if (job.audioTrackUri != null) {
            val totalVideoDurationMs = slideDurationMs * job.imageUris.size
            val audioMediaItem = MediaItem.Builder()
                .setUri(job.audioTrackUri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(0L)
                        .setEndPositionMs(totalVideoDurationMs)
                        .build()
                )
                .build()
            val audioEdited = EditedMediaItem.Builder(audioMediaItem)
                .setRemoveVideo(true)
                .build()
            val audioSequence = EditedMediaItemSequence.withAudioFrom(listOf(audioEdited))
                .buildUpon()
                .setIsLooping(job.loopAudio)
                .build()
            Composition.Builder(videoSequence, audioSequence).build()
        } else {
            Composition.Builder(videoSequence).build()
        }

        val scratchOut = storage.createScratchFile("slideshow", "mp4")
        try {
            runTransformerSession(
                composition = composition,
                outputFile = scratchOut,
                videoMimeType = MimeTypes.VIDEO_H264,
                audioMimeType = if (job.audioTrackUri != null) MimeTypes.AUDIO_AAC else null,
                targetVideoBitrateBps = null,
                onProgress = { pct ->
                    emitProgress(
                        MediaProgress.Running(
                            percent = pct,
                            isRemuxing = false,
                            engine = EngineType.MEDIA3,
                            statusMessage = context.getString(
                                R.string.engine_status_slideshow_encode,
                                job.imageUris.size
                            )
                        )
                    )
                }
            )
            val saved = storage.commitScratchFile(
                scratchFile = scratchOut,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "slideshow_${job.imageUris.size}photos",
                extension = "mp4",
                mimeType = "video/mp4"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.MEDIA3,
                    wasRemuxed = false
                )
            )
        } finally {
            scratchOut.delete()
        }
    }

    private suspend fun buildSingleColorLutEffect(lutFilePath: String, intensity: Float): SingleColorLut? {
        val table = lutRepository?.loadTable(lutFilePath) ?: return null
        val n = table.size.coerceIn(2, 65)
        val alpha = intensity.coerceIn(0f, 1f)
        val srcN = table.size
        val data = table.rgbData
        val cube = Array(n) { r ->
            val rNorm = r.toFloat() / (n - 1).toFloat()
            val sr = ((rNorm * (srcN - 1)).roundToInt()).coerceIn(0, srcN - 1)
            Array(n) { g ->
                val gNorm = g.toFloat() / (n - 1).toFloat()
                val sg = ((gNorm * (srcN - 1)).roundToInt()).coerceIn(0, srcN - 1)
                IntArray(n) { b ->
                    val bNorm = b.toFloat() / (n - 1).toFloat()
                    val sb = ((bNorm * (srcN - 1)).roundToInt()).coerceIn(0, srcN - 1)
                    val off = ((sb * srcN + sg) * srcN + sr) * 3
                    val outR = (rNorm + (data[off].coerceIn(0f, 1f) - rNorm) * alpha).coerceIn(0f, 1f)
                    val outG = (gNorm + (data[off + 1].coerceIn(0f, 1f) - gNorm) * alpha).coerceIn(0f, 1f)
                    val outB = (bNorm + (data[off + 2].coerceIn(0f, 1f) - bNorm) * alpha).coerceIn(0f, 1f)
                    Color.rgb(
                        (outR * 255f).roundToInt().coerceIn(0, 255),
                        (outG * 255f).roundToInt().coerceIn(0, 255),
                        (outB * 255f).roundToInt().coerceIn(0, 255)
                    )
                }
            }
        }
        return runCatching { SingleColorLut.createFromCube(cube) }.getOrNull()
    }

    private fun buildClippedMediaItem(uri: Uri, startMs: Long, endMs: Long?): MediaItem {
        val builder = MediaItem.Builder().setUri(uri)
        if (startMs > 0L || endMs != null) {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs.coerceAtLeast(0L))
            if (endMs != null && endMs > startMs) {
                clipBuilder.setEndPositionMs(endMs)
            }
            builder.setClippingConfiguration(clipBuilder.build())
        }
        return builder.build()
    }

    private suspend fun runTransformerSession(
        composition: Composition,
        outputFile: File,
        videoMimeType: String?,
        audioMimeType: String?,
        targetVideoBitrateBps: Int?,
        muxerFactory: Muxer.Factory? = null,
        onProgress: suspend (Int) -> Unit
    ): ExportResult {
        val completion = CompletableDeferred<ExportResult>()
        val transformerRef = AtomicReference<Transformer?>(null)
        val cancelled = AtomicBoolean(false)

        val posted = transformerHandler.post {
            if (cancelled.get()) {
                completion.completeExceptionally(CancellationException("Media3 Transformer cancelled before start"))
                return@post
            }
            try {
                val encoderFactoryBuilder = DefaultEncoderFactory.Builder(context)
                    .setEnableFallback(true)
                if (targetVideoBitrateBps != null) {
                    encoderFactoryBuilder.setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder()
                            .setBitrate(targetVideoBitrateBps)
                            .build()
                    )
                }

                val builder = Transformer.Builder(context)
                    .setLooper(transformerLooper)
                    .setUsePlatformDiagnostics(false)
                    .setEncoderFactory(encoderFactoryBuilder.build())
                    .addListener(
                        object : Transformer.Listener {
                            override fun onCompleted(
                                composition: Composition,
                                exportResult: ExportResult
                            ) {
                                completion.complete(exportResult)
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException
                            ) {
                                completion.completeExceptionally(exportException)
                            }
                        }
                    )

                if (muxerFactory != null) {
                    builder.setMuxerFactory(muxerFactory)
                }
                if (videoMimeType != null) {
                    builder.setVideoMimeType(videoMimeType)
                }
                if (audioMimeType != null) {
                    builder.setAudioMimeType(audioMimeType)
                }

                val transformer = builder.build()
                transformerRef.set(transformer)
                if (cancelled.get()) {
                    runCatching { transformer.cancel() }
                    completion.completeExceptionally(CancellationException("Media3 Transformer cancelled before start"))
                    return@post
                }
                transformer.start(composition, outputFile.absolutePath)
            } catch (t: Throwable) {
                completion.completeExceptionally(t)
            }
        }
        if (!posted) {
            completion.completeExceptionally(IllegalStateException("Media3 Transformer looper thread is not running."))
        }

        val progressHolder = ProgressHolder()
        var lastReportedPercent = -1

        try {
            while (!completion.isCompleted && currentCoroutineContext().isActive) {
                val currentPercent = pollTransformerProgress(transformerRef.get(), progressHolder)
                if (currentPercent != null && currentPercent != lastReportedPercent) {
                    lastReportedPercent = currentPercent
                    onProgress(currentPercent)
                }
                delay(180L)
            }
            return completion.await()
        } catch (ce: CancellationException) {
            cancelled.set(true)
            withContext(NonCancellable) {
                val cancelDone = CompletableDeferred<Unit>()
                val cancelPosted = transformerHandler.post {
                    try {
                        runCatching { transformerRef.get()?.cancel() }
                        runCatching { outputFile.delete() }
                    } finally {
                        cancelDone.complete(Unit)
                    }
                }
                if (cancelPosted) {
                    withTimeoutOrNull(1_500L) { cancelDone.await() }
                } else {
                    runCatching { outputFile.delete() }
                }
            }
            throw ce
        }
    }

    private suspend fun pollTransformerProgress(
        transformer: Transformer?,
        holder: ProgressHolder
    ): Int? {
        if (transformer == null) return null
        val deferred = CompletableDeferred<Int?>()
        val posted = transformerHandler.post {
            try {
                val state = transformer.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    deferred.complete(holder.progress.coerceIn(0, 99))
                } else {
                    deferred.complete(null)
                }
            } catch (_: Exception) {
                deferred.complete(null)
            }
        }
        return if (posted) deferred.await() else null
    }
}
