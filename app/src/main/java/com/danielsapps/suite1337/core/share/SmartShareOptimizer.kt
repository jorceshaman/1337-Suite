package com.danielsapps.suite1337.core.share

import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.TargetSizeCalculator
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File
import kotlin.math.abs

data class SmartShareRequest(
    val inputUris: List<Uri>,
    val preset: SharePlatformPreset,
    val useSafeWhatsAppLimit: Boolean = false,
    val startMs: Long = 0L,
    val endMs: Long? = null,
    val speedFactor: Float = 1.0f,
    val stripMetadata: Boolean = true,
    val saveToGallery: Boolean = false,
    val strictSizeCap: Boolean = true
)

sealed interface SmartShareProgress {
    data class Running(
        val currentIndex: Int,
        val totalCount: Int,
        val percent: Int,
        val statusText: UiText
    ) : SmartShareProgress

    data class Ready(
        val shareUris: List<Uri>,
        val shareMimeType: String,
        val savedGalleryUris: List<Uri>,
        val totalOutputBytes: Long,
        val warningText: UiText? = null
    ) : SmartShareProgress

    data class Error(val messageText: UiText) : SmartShareProgress
}

/**
 * Optimizes single or multiple videos, photos, or audio clips for a target [SharePlatformPreset].
 *
 * - Writes optimized output into `cacheDir/smart_share/` and exposes it via [androidx.core.content.FileProvider]
 *   so the user's Gallery stays completely clean unless [SmartShareRequest.saveToGallery] is checked.
 * - Uses [TargetSizeCalculator] & [MediaJobRouter] so hardware Media3 / NativeImageEngine runs first
 *   with automatic FFmpeg fallback.
 */
class SmartShareOptimizer(
    private val inspector: MediaInspector,
    private val router: MediaJobRouter,
    private val storage: ScopedMediaStorage
) {

    fun optimize(request: SmartShareRequest): Flow<SmartShareProgress> = flow {
        if (request.inputUris.isEmpty()) {
            emit(SmartShareProgress.Error(UiText.StringResource(R.string.share_status_no_items)))
            return@flow
        }

        storage.cleanupStaleSmartShareFiles()

        val shareUris = mutableListOf<Uri>()
        val savedGalleryUris = mutableListOf<Uri>()
        val mimeTypes = mutableSetOf<String>()
        var totalBytes = 0L
        var combinedWarning: UiText? = null
        val total = request.inputUris.size

        request.inputUris.forEachIndexed { idx, uri ->
            val meta = inspector.inspect(uri)
            val kind = when {
                meta.isImage -> if (meta.containerExtension.equals("gif", true)) ShareMediaKind.GIF else ShareMediaKind.IMAGE
                meta.hasVideo -> ShareMediaKind.VIDEO
                else -> ShareMediaKind.AUDIO
            }
            val maxBytes = request.preset.maxBytesFor(kind, request.useSafeWhatsAppLimit)
            val baseName = meta.fileName.substringBeforeLast('.').ifBlank { "share_${idx + 1}" }

            // Check if file already fits and needs no trim/speed/metadata strip
            val needsTrim = request.startMs > 0L ||
                (request.endMs != null && meta.durationMs > 0L && request.endMs < meta.durationMs - 250L)
            val needsSpeed = abs(request.speedFactor - 1.0f) > 0.01f
            val fileSize = meta.fileSizeBytes ?: storage.resolveFileSizeBytes(uri)
            val fitsWithoutEncode = maxBytes != null &&
                fileSize != null &&
                fileSize in 1L..maxBytes &&
                !needsTrim &&
                !needsSpeed &&
                !(meta.isImage && request.stripMetadata) &&
                (!meta.hasVideo || meta.containerExtension in setOf("mp4", "m4v"))

            if (fitsWithoutEncode) {
                emit(
                    SmartShareProgress.Running(
                        currentIndex = idx + 1,
                        totalCount = total,
                        percent = (((idx + 1) * 100) / total).coerceAtMost(99),
                        statusText = UiText.StringResource(
                            R.string.share_status_passthrough,
                            meta.fileName,
                            UiText.StringResource(request.preset.shortLabelRes)
                        )
                    )
                )
                val cached = storage.createSmartShareFile(baseName, meta.containerExtension.ifBlank { "mp4" })
                storage.openInputStream(uri)?.use { src ->
                    cached.outputStream().use { dst -> src.copyTo(dst, 64 * 1024) }
                }
                val mime = meta.containerMimeType ?: if (meta.isImage) "image/jpeg" else if (meta.hasVideo) "video/mp4" else "audio/mp4"
                shareUris += storage.fileProviderUriFor(cached)
                mimeTypes += mime
                totalBytes += cached.length()
                return@forEachIndexed
            }

            val (outExt, outMime, job) = buildJobForItem(
                uri = uri,
                meta = meta,
                kind = kind,
                maxBytes = maxBytes,
                request = request,
                baseName = baseName
            )

            var finishedFile: File? = null
            val targetCacheFile = storage.createSmartShareFile(baseName, outExt)
            val jobWithTarget = attachExplicitOutput(job, Uri.fromFile(targetCacheFile))

            var failedMessage: UiText? = null
            router.execute(jobWithTarget).collect { progress ->
                when (progress) {
                    is MediaProgress.Queued -> emit(
                        SmartShareProgress.Running(
                            currentIndex = idx + 1,
                            totalCount = total,
                            percent = (idx * 100) / total,
                            statusText = UiText.StringResource(
                                R.string.share_status_preparing,
                                meta.fileName,
                                UiText.StringResource(request.preset.shortLabelRes)
                            )
                        )
                    )
                    is MediaProgress.Running -> {
                        val overallPct = ((idx * 100) + progress.percent) / total
                        emit(
                            SmartShareProgress.Running(
                                currentIndex = idx + 1,
                                totalCount = total,
                                percent = overallPct.coerceIn(0, 99),
                                statusText = progress.statusMessage
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { UiText.DynamicString(it) }
                                    ?: UiText.StringResource(R.string.share_status_optimizing, meta.fileName)
                            )
                        )
                    }
                    is MediaProgress.Success -> {
                        finishedFile = targetCacheFile
                        if (!progress.warningMessage.isNullOrBlank()) {
                            combinedWarning = UiText.DynamicString(progress.warningMessage)
                        }
                    }
                    is MediaProgress.Error -> {
                        failedMessage = UserFriendlyErrorMapper.map(progress.throwable)
                    }
                }
            }

            if (failedMessage != null) {
                targetCacheFile.delete()
                emit(SmartShareProgress.Error(failedMessage!!))
                return@flow
            }

            val finalFile = finishedFile
            if (finalFile == null || !finalFile.exists() || finalFile.length() <= 0L) {
                targetCacheFile.delete()
                emit(
                    SmartShareProgress.Error(
                        UiText.StringResource(R.string.share_status_empty_output, meta.fileName)
                    )
                )
                return@flow
            }

            shareUris += storage.fileProviderUriFor(finalFile)
            mimeTypes += outMime
            totalBytes += finalFile.length()

            if (request.saveToGallery) {
                runCatching {
                    val saved = storage.insertFileIntoMediaStore(
                        sourceFile = finalFile,
                        displayName = "${baseName}_${request.preset.id}.$outExt",
                        mimeType = outMime
                    )
                    savedGalleryUris += saved
                }
            }
        }

        val shareMime = when {
            mimeTypes.size == 1 -> mimeTypes.first()
            mimeTypes.all { it.startsWith("image/") } -> "image/*"
            mimeTypes.all { it.startsWith("video/") } -> "video/*"
            mimeTypes.all { it.startsWith("audio/") } -> "audio/*"
            else -> "*/*"
        }

        emit(
            SmartShareProgress.Ready(
                shareUris = shareUris,
                shareMimeType = shareMime,
                savedGalleryUris = savedGalleryUris,
                totalOutputBytes = totalBytes,
                warningText = combinedWarning
            )
        )
    }

    private fun buildJobForItem(
        uri: Uri,
        meta: MediaMetadataInfo,
        kind: ShareMediaKind,
        maxBytes: Long?,
        request: SmartShareRequest,
        baseName: String
    ): Triple<String, String, MediaJob> {
        val preset = request.preset
        val summaryTitle = storage.getString(
            R.string.share_job_summary_title,
            storage.getString(preset.shortLabelRes),
            baseName
        )
        return when (kind) {
            ShareMediaKind.IMAGE, ShareMediaKind.GIF -> {
                val format = preset.imageFormat
                val job = MediaJob.CompressImage(
                    inputUri = uri,
                    outputFormat = format,
                    maxDimensionPx = preset.maxImageDimensionPx,
                    targetSizeBytes = maxBytes,
                    quality = 88,
                    stripExif = request.stripMetadata,
                    summaryTitle = summaryTitle
                )
                Triple(format.extension, format.mimeType, job)
            }
            ShareMediaKind.AUDIO -> {
                val codec = if (preset.audioCodec == AudioCodecOption.MATCH_SOURCE) {
                    AudioCodecOption.AAC
                } else preset.audioCodec
                val ext = when (codec) {
                    AudioCodecOption.MP3 -> "mp3"
                    AudioCodecOption.OPUS -> "ogg"
                    else -> "m4a"
                }
                val mime = when (codec) {
                    AudioCodecOption.MP3 -> "audio/mpeg"
                    AudioCodecOption.OPUS -> "audio/ogg"
                    else -> "audio/mp4"
                }
                val job = MediaJob.AudioEnhance(
                    inputUri = uri,
                    startMs = request.startMs,
                    endMs = request.endMs,
                    outputCodec = codec,
                    targetSizeBytes = maxBytes,
                    summaryTitle = summaryTitle
                )
                Triple(ext, mime, job)
            }
            ShareMediaKind.VIDEO -> {
                val container = if (preset.containerFormat in setOf(ContainerFormat.M4A, ContainerFormat.MP3, ContainerFormat.OPUS_OGG)) {
                    ContainerFormat.MP4
                } else preset.containerFormat
                val videoCodec = if (preset.videoCodec == VideoCodecOption.MATCH_SOURCE) {
                    VideoCodecOption.H264
                } else preset.videoCodec
                val audioCodec = if (preset.audioCodec == AudioCodecOption.MATCH_SOURCE) {
                    AudioCodecOption.AAC
                } else preset.audioCodec
                val job = MediaJob.TrimConvert(
                    inputUri = uri,
                    startMs = request.startMs,
                    endMs = request.endMs,
                    videoCodec = videoCodec,
                    audioCodec = audioCodec,
                    container = container,
                    targetHeightPx = preset.maxVideoHeightPx,
                    targetSizeBytes = maxBytes,
                    lockResolution = false,
                    strictSizeCap = request.strictSizeCap,
                    aspectRatioPreset = preset.preferredAspectRatio,
                    speedFactor = request.speedFactor,
                    summaryTitle = summaryTitle
                )
                Triple(container.extension, container.mimeType, job)
            }
        }
    }

    private fun attachExplicitOutput(job: MediaJob, outputUri: Uri): MediaJob = when (job) {
        is MediaJob.TrimConvert -> job.copy(explicitOutputUri = outputUri)
        is MediaJob.CompressImage -> job.copy(explicitOutputUri = outputUri)
        is MediaJob.AudioEnhance -> job.copy(explicitOutputUri = outputUri)
        else -> job
    }
}
