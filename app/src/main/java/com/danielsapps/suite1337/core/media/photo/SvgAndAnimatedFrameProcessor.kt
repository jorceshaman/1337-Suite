package com.danielsapps.suite1337.core.media.photo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.awxkee.jxlcoder.JxlAnimatedImage
import com.awxkee.jxlcoder.JxlCoder
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.EngineType
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.ui.settings.labelRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

data class AnimatedFrameThumbnail(
    val index: Int,
    val bitmap: Bitmap
)

data class AnimatedFrameInspection(
    val totalFrames: Int,
    val widthPx: Int,
    val heightPx: Int,
    val formatLabel: String,
    val previews: List<AnimatedFrameThumbnail>
)

/**
 * Handles high-resolution SVG/SVGZ vector rasterization (via Coil 3 `SvgDecoder`) and
 * frame extraction from animated GIF, WebP, APNG, and animated JXL files.
 */
class SvgAndAnimatedFrameProcessor(
    private val transcoder: ImageFormatTranscoder,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage
) {

    suspend fun executeRasterizeSvg(
        job: MediaJob.RasterizeSvg,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        emitProgress(
            MediaProgress.Running(
                percent = 20,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = storage.getString(R.string.photo_proc_svg_rasterizing, job.targetWidthPx, job.targetHeightPx)
            )
        )
        val meta = runCatching { inspector.inspect(job.inputUri) }.getOrNull()
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: "vector"
        val bitmap = transcoder.rasterizeSvg(
            uri = job.inputUri,
            targetWidthPx = job.targetWidthPx,
            targetHeightPx = job.targetHeightPx,
            backgroundColorArgb = job.backgroundColorArgb
        )
        val scratch = storage.createScratchFile("svg_rast", job.outputFormat.extension)
        try {
            emitProgress(
                MediaProgress.Running(
                    percent = 70,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = storage.getString(
                        R.string.photo_proc_encoding_format,
                        storage.getString(job.outputFormat.labelRes)
                    )
                )
            )
            transcoder.encodeBitmapToFile(bitmap, job.outputFormat, job.quality, scratch)
            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${baseName}_${bitmap.width}x${bitmap.height}",
                extension = job.outputFormat.extension,
                mimeType = job.outputFormat.mimeType,
                resolutionLabel = "${bitmap.width}x${bitmap.height}",
                codecLabel = job.outputFormat.extension,
                toolLabel = "svg_raster"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.NATIVE_IMAGE
                )
            )
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
            scratch.delete()
        }
    }

    /**
     * Inspects an animated GIF, WebP, APNG, or animated JXL file and decodes lightweight preview
     * thumbnails so the user can choose individual frames or export all frames.
     */
    suspend fun inspectAnimatedFrames(
        uri: Uri,
        maxPreviewFrames: Int = 40,
        thumbMaxPx: Int = 256
    ): AnimatedFrameInspection = withContext(Dispatchers.IO) {
        val ext = storage.resolveExtension(uri, "gif").lowercase(Locale.US)
        val formatLabel = ext.uppercase(Locale.US)

        // Direct native animated JXL inspection via ImageToolboxLibs / JxlCoder
        if (ext == "jxl") {
            val bytes = storage.openInputStream(uri)?.use { it.readBytes() }
            if (bytes != null && JxlCoder.isJXL(bytes)) {
                val inspected = runCatching {
                    JxlAnimatedImage(bytes).use { anim ->
                        val count = anim.numberOfFrames.coerceAtLeast(1)
                        val takeCount = minOf(count, maxPreviewFrames)
                        var w = 0
                        var h = 0
                        val previews = buildList {
                            for (i in 0 until takeCount) {
                                val frame = anim.getFrame(i)
                                if (i == 0) {
                                    w = frame.width
                                    h = frame.height
                                }
                                val thumb = downscaleForPreview(frame, thumbMaxPx)
                                if (thumb !== frame) frame.recycle()
                                add(AnimatedFrameThumbnail(index = i, bitmap = thumb))
                            }
                        }
                        AnimatedFrameInspection(
                            totalFrames = count,
                            widthPx = w,
                            heightPx = h,
                            formatLabel = "JXL",
                            previews = previews
                        )
                    }
                }.getOrNull()
                if (inspected != null) return@withContext inspected
            }
        }

        // Animated GIF / WebP / APNG extraction via FFmpegKit into a temporary frame directory
        val inFile = storage.copyUriToScratchFile(uri, "anim_insp", ext)
        val framesDir = File(inFile.parentFile, "anim_prev_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val escapedIn = inFile.absolutePath.replace("\"", "\\\"")
            val pattern = File(framesDir, "f_%05d.png").absolutePath.replace("\"", "\\\"")
            val cmd = "-y -i \"$escapedIn\" -vsync 0 -frames:v $maxPreviewFrames -vf \"scale='min($thumbMaxPx,iw)':'min($thumbMaxPx,ih)':force_original_aspect_ratio=decrease\" \"$pattern\""
            val session = FFmpegKit.execute(cmd)
            val extractedFiles = framesDir.listFiles { f -> f.isFile && f.name.endsWith(".png") }
                ?.sortedBy { it.name }
                .orEmpty()

            if (!ReturnCode.isSuccess(session.returnCode) || extractedFiles.isEmpty()) {
                // Single-frame fallback
                val single = transcoder.decodeBitmap(uri, maxDimensionPx = thumbMaxPx)
                return@withContext AnimatedFrameInspection(
                    totalFrames = 1,
                    widthPx = single.width,
                    heightPx = single.height,
                    formatLabel = formatLabel,
                    previews = listOf(AnimatedFrameThumbnail(0, single))
                )
            }

            val meta = runCatching { inspector.inspect(uri) }.getOrNull()
            val previews = extractedFiles.mapIndexedNotNull { idx, file ->
                val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return@mapIndexedNotNull null
                AnimatedFrameThumbnail(index = idx, bitmap = bmp)
            }
            val first = previews.firstOrNull()?.bitmap
            AnimatedFrameInspection(
                totalFrames = extractedFiles.size,
                widthPx = meta?.imageStream?.width ?: meta?.videoStream?.displayWidth ?: first?.width ?: 0,
                heightPx = meta?.imageStream?.height ?: meta?.videoStream?.displayHeight ?: first?.height ?: 0,
                formatLabel = formatLabel,
                previews = previews
            )
        } finally {
            inFile.delete()
            framesDir.deleteRecursively()
        }
    }

    suspend fun executeExtractFrames(
        job: MediaJob.ExtractAnimatedFrames,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val ext = storage.resolveExtension(job.inputUri, "gif").lowercase(Locale.US)
        val meta = runCatching { inspector.inspect(job.inputUri) }.getOrNull()
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: "animated"
        val limit = job.maxFrames.coerceIn(1, 240)
        val selectedSet = job.frameIndices.filter { it >= 0 }.toSet()

        emitProgress(
            MediaProgress.Running(
                percent = 10,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = storage.getString(R.string.photo_proc_anim_extracting)
            )
        )

        val outputs = mutableListOf<Uri>()

        // Fast native animated JXL path
        if (ext == "jxl") {
            val bytes = storage.openInputStream(job.inputUri)?.use { it.readBytes() }
            if (bytes != null && JxlCoder.isJXL(bytes)) {
                val handled = runCatching {
                    JxlAnimatedImage(bytes).use { anim ->
                        val total = anim.numberOfFrames.coerceAtLeast(1)
                        val indicesToExport = if (selectedSet.isNotEmpty()) {
                            selectedSet.filter { it < total }.sorted()
                        } else {
                            (0 until minOf(total, limit)).toList()
                        }
                        indicesToExport.forEachIndexed { pos, frameIdx ->
                            val pct = 15 + (((pos + 1) * 80) / indicesToExport.size.coerceAtLeast(1))
                            emitProgress(
                                MediaProgress.Running(
                                    percent = pct,
                                    engine = EngineType.NATIVE_IMAGE,
                                    statusMessage = storage.getString(
                                        R.string.photo_proc_anim_saving_frame,
                                        pos + 1,
                                        indicesToExport.size
                                    )
                                )
                            )
                            val frameBmp = anim.getFrame(frameIdx)
                            val scratch = storage.createScratchFile("jxl_f_$frameIdx", job.outputFormat.extension)
                            try {
                                transcoder.encodeBitmapToFile(frameBmp, job.outputFormat, job.quality, scratch)
                                outputs += storage.commitScratchFile(
                                    scratchFile = scratch,
                                    explicitTargetUri = if (pos == 0) job.explicitOutputUri else null,
                                    suggestedBaseName = "${baseName}_frame_${String.format(Locale.US, "%03d", frameIdx + 1)}",
                                    extension = job.outputFormat.extension,
                                    mimeType = job.outputFormat.mimeType,
                                    resolutionLabel = "${frameBmp.width}x${frameBmp.height}",
                                    codecLabel = job.outputFormat.extension,
                                    toolLabel = "frames"
                                )
                            } finally {
                                if (!frameBmp.isRecycled) frameBmp.recycle()
                                scratch.delete()
                            }
                        }
                    }
                    true
                }.getOrDefault(false)
                if (handled && outputs.isNotEmpty()) {
                    emitProgress(
                        MediaProgress.Success(
                            outputUri = outputs.first(),
                            engineUsed = EngineType.NATIVE_IMAGE,
                            additionalOutputUris = outputs.drop(1)
                        )
                    )
                    return
                }
            }
        }

        // GIF / WebP / APNG via FFmpegKit frame dump -> ImageFormatTranscoder encode
        val inFile = storage.copyUriToScratchFile(job.inputUri, "anim_ext", ext)
        val framesDir = File(inFile.parentFile, "anim_out_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val maxToDump = if (selectedSet.isNotEmpty()) {
                (selectedSet.max() + 1).coerceAtMost(300)
            } else {
                limit
            }
            val escapedIn = inFile.absolutePath.replace("\"", "\\\"")
            val pattern = File(framesDir, "f_%05d.png").absolutePath.replace("\"", "\\\"")
            val cmd = "-y -i \"$escapedIn\" -vsync 0 -frames:v $maxToDump \"$pattern\""
            val session = FFmpegKit.execute(cmd)
            val allFiles = framesDir.listFiles { f -> f.isFile && f.name.endsWith(".png") }
                ?.sortedBy { it.name }
                .orEmpty()

            if (!ReturnCode.isSuccess(session.returnCode) || allFiles.isEmpty()) {
                throw IOException("Failed to extract frames from animated .$ext file.")
            }

            val chosen = if (selectedSet.isNotEmpty()) {
                selectedSet.filter { it in allFiles.indices }.sorted().map { it to allFiles[it] }
            } else {
                allFiles.take(limit).mapIndexed { idx, file -> idx to file }
            }

            chosen.forEachIndexed { pos, (frameIdx, pngFile) ->
                val pct = 25 + (((pos + 1) * 70) / chosen.size.coerceAtLeast(1))
                emitProgress(
                    MediaProgress.Running(
                        percent = pct,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = storage.getString(
                            R.string.photo_proc_anim_saving_frame,
                            pos + 1,
                            chosen.size
                        )
                    )
                )
                val frameBmp = BitmapFactory.decodeFile(pngFile.absolutePath)
                    ?: throw IOException("Failed to decode extracted frame #${frameIdx + 1}")
                val scratch = storage.createScratchFile("frame_$frameIdx", job.outputFormat.extension)
                try {
                    transcoder.encodeBitmapToFile(frameBmp, job.outputFormat, job.quality, scratch)
                    outputs += storage.commitScratchFile(
                        scratchFile = scratch,
                        explicitTargetUri = if (pos == 0) job.explicitOutputUri else null,
                        suggestedBaseName = "${baseName}_frame_${String.format(Locale.US, "%03d", frameIdx + 1)}",
                        extension = job.outputFormat.extension,
                        mimeType = job.outputFormat.mimeType,
                        resolutionLabel = "${frameBmp.width}x${frameBmp.height}",
                        codecLabel = job.outputFormat.extension,
                        toolLabel = "frames"
                    )
                } finally {
                    if (!frameBmp.isRecycled) frameBmp.recycle()
                    scratch.delete()
                }
            }
        } finally {
            inFile.delete()
            framesDir.deleteRecursively()
        }

        if (outputs.isEmpty()) {
            throw IOException("No animated frames were extracted.")
        }
        emitProgress(
            MediaProgress.Success(
                outputUri = outputs.first(),
                engineUsed = EngineType.NATIVE_IMAGE,
                additionalOutputUris = outputs.drop(1)
            )
        )
    }

    private fun downscaleForPreview(src: Bitmap, maxDim: Int): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= maxDim) return src
        val scale = maxDim.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            src,
            (src.width * scale).toInt().coerceAtLeast(1),
            (src.height * scale).toInt().coerceAtLeast(1),
            true
        )
    }
}
