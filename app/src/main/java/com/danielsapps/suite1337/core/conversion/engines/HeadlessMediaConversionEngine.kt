package com.danielsapps.suite1337.core.conversion.engines

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.danielsapps.suite1337.core.conversion.ConversionOptions
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxInitializer
import com.danielsapps.suite1337.core.media.AnimatedFormat
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaJobRouter
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.studio.raw.LibRawSensorDecoder
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * 1-tap headless media bridge driving existing `LibRawSensorDecoder`, `ImageFormatTranscoder`,
 * `PDFBox-Android`, and `MediaJobRouter` (`Media3 Transformer` -> `FFmpeg`) directly into a
 * scratch output file that the caller streams back to any `ExplorerFileSystem` or
 * `ExportDestinationManager`.
 */
class HeadlessMediaConversionEngine(
    private val context: Context,
    private val imageTranscoder: ImageFormatTranscoder?,
    private val mediaJobRouter: MediaJobRouter,
    private val fileUriResolver: (File) -> Uri = { Uri.fromFile(it) },
    private val soundFontPathProvider: () -> String? = { null }
) {
    suspend fun convertImageOrRaw(
        sourceFile: File,
        sourceExt: String,
        targetId: String,
        options: ConversionOptions,
        outputFile: File,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val transcoder = imageTranscoder ?: throw IOException("ImageFormatTranscoder unavailable")
        onProgress(10)
        val extLower = sourceExt.lowercase(Locale.US)
        val uri = fileUriResolver(sourceFile)

        val bitmap: Bitmap = try {
            when {
                extLower in FormatConversionRegistry.RAW_EXTS -> {
                    runCatching {
                        LibRawSensorDecoder.decodeDevelopedArgbBitmap(
                            rawFile = sourceFile,
                            maxDimensionPx = MAX_HEADLESS_IMAGE_DIM,
                            isPreview = false
                        )
                    }.getOrNull()
                        ?: transcoder.decodeBitmap(
                            uri = uri,
                            maxDimensionPx = MAX_HEADLESS_IMAGE_DIM
                        )
                }
                extLower in FormatConversionRegistry.SVG_EXTS -> {
                    transcoder.rasterizeSvg(
                        uri = uri,
                        targetWidthPx = 1024,
                        targetHeightPx = 1024
                    )
                }
                else -> {
                    transcoder.decodeBitmap(
                        uri = uri,
                        maxDimensionPx = MAX_HEADLESS_IMAGE_DIM
                    )
                }
            }
        } catch (t: Throwable) {
            throw IOException("Failed to decode image ($extLower): ${t.message}", t)
        }

        try {
            onProgress(50)
            outputFile.parentFile?.mkdirs()
            when (targetId) {
                FormatConversionRegistry.IMG_JPG -> transcoder.encodeBitmapToFile(
                    bitmap = bitmap,
                    format = ImageOutputFormat.JPEG,
                    quality = options.quality,
                    outFile = outputFile
                )
                FormatConversionRegistry.IMG_PNG, FormatConversionRegistry.ICON_PNG ->
                    transcoder.encodeBitmapToFile(
                        bitmap = bitmap,
                        format = ImageOutputFormat.PNG,
                        quality = 100,
                        outFile = outputFile
                    )
                FormatConversionRegistry.IMG_WEBP -> transcoder.encodeBitmapToFile(
                    bitmap = bitmap,
                    format = ImageOutputFormat.WEBP,
                    quality = options.quality,
                    outFile = outputFile
                )
                FormatConversionRegistry.IMG_AVIF -> transcoder.encodeBitmapToFile(
                    bitmap = bitmap,
                    format = ImageOutputFormat.AVIF,
                    quality = options.quality,
                    outFile = outputFile
                )
                FormatConversionRegistry.IMG_PDF -> writeSingleImagePdf(
                    bitmap = bitmap,
                    quality = options.quality,
                    outFile = outputFile
                )
                else -> throw IOException("Unsupported image conversion target: $targetId")
            }
            onProgress(100)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    suspend fun decodeBitmapForIconOrComic(
        sourceFile: File,
        sourceExt: String,
        maxDimensionPx: Int = 1024
    ): Bitmap = withContext(Dispatchers.IO) {
        val transcoder = imageTranscoder ?: throw IOException("ImageFormatTranscoder unavailable")
        val extLower = sourceExt.lowercase(Locale.US)
        val uri = fileUriResolver(sourceFile)
        when {
            extLower in FormatConversionRegistry.SVG_EXTS -> transcoder.rasterizeSvg(
                uri = uri,
                targetWidthPx = maxDimensionPx.coerceIn(64, 1024),
                targetHeightPx = maxDimensionPx.coerceIn(64, 1024)
            )
            extLower in FormatConversionRegistry.RAW_EXTS -> {
                runCatching {
                    LibRawSensorDecoder.decodeDevelopedArgbBitmap(
                        rawFile = sourceFile,
                        maxDimensionPx = maxDimensionPx,
                        isPreview = false
                    )
                }.getOrNull()
                    ?: transcoder.decodeBitmap(uri, maxDimensionPx = maxDimensionPx)
            }
            else -> transcoder.decodeBitmap(uri, maxDimensionPx = maxDimensionPx)
        }
    }

    suspend fun transcodeComicPageBytes(
        sourceFile: File,
        sourceExt: String,
        targetFormat: ImageOutputFormat,
        quality: Int,
        maxEdgePx: Int,
        tempOutFile: File
    ) = withContext(Dispatchers.IO) {
        val transcoder = imageTranscoder ?: throw IOException("ImageFormatTranscoder unavailable")
        val decoded = transcoder.decodeBitmap(
            uri = fileUriResolver(sourceFile),
            maxDimensionPx = if (maxEdgePx > 0) maxEdgePx else MAX_HEADLESS_IMAGE_DIM
        )
        val scaled = if (maxEdgePx > 0 && (decoded.width > maxEdgePx || decoded.height > maxEdgePx)) {
            val scale = maxEdgePx.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
            val nw = (decoded.width * scale).toInt().coerceAtLeast(1)
            val nh = (decoded.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, nw, nh, true).also {
                if (it !== decoded && !decoded.isRecycled) decoded.recycle()
            }
        } else {
            decoded
        }
        try {
            transcoder.encodeBitmapToFile(
                bitmap = scaled,
                format = targetFormat,
                quality = quality,
                outFile = tempOutFile
            )
        } finally {
            if (!scaled.isRecycled) {
                scaled.recycle()
            }
        }
    }

    suspend fun convertVideoOrAudio(
        sourceFile: File,
        targetId: String,
        options: ConversionOptions,
        outputFile: File,
        onProgress: (Int) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val extLower = sourceFile.extension.lowercase(Locale.US)
        var synthWavScratch: File? = null
        try {
            val effectiveSourceFile = if (extLower in FormatConversionRegistry.SYNTH_TRACKER_MIDI_EXTS) {
                onProgress(8)
                val renderedWav = File.createTempFile("synth_exp_", ".wav", context.cacheDir)
                synthWavScratch = renderedWav
                val okNative = com.danielsapps.suite1337.core.music.synth.SuiteSynthNativeBridge.renderFileToWav(
                    context = context,
                    inputFile = sourceFile,
                    outputWavFile = renderedWav,
                    soundFontPath = soundFontPathProvider()
                )
                val ok = if (okNative) true else com.danielsapps.suite1337.core.media.LibVlcAudioRenderer.renderToWav(
                    context = context,
                    inputFile = sourceFile,
                    outputWavFile = renderedWav,
                    soundFontPath = soundFontPathProvider()
                )
                if (!ok || !renderedWav.isFile || renderedWav.length() <= 44L) {
                    throw IOException("Could not render tracker/MIDI/chiptune source ($extLower) to PCM WAV.")
                }
                if (targetId == FormatConversionRegistry.AUD_WAV) {
                    outputFile.parentFile?.mkdirs()
                    renderedWav.copyTo(outputFile, overwrite = true)
                    onProgress(100)
                    return@withContext
                }
                renderedWav
            } else {
                sourceFile
            }
            val inputUri = fileUriResolver(effectiveSourceFile)
            val explicitOutUri = fileUriResolver(outputFile)
            outputFile.parentFile?.mkdirs()

        val job: MediaJob = when (targetId) {
            FormatConversionRegistry.VID_GIF -> MediaJob.AnimatedImageExport(
                inputUri = inputUri,
                format = AnimatedFormat.GIF,
                fps = 12,
                widthPx = 480,
                loop = true,
                explicitOutputUri = explicitOutUri,
                summaryTitle = "Convert to GIF"
            )
            FormatConversionRegistry.VID_WEBP -> MediaJob.AnimatedImageExport(
                inputUri = inputUri,
                format = AnimatedFormat.WEBP,
                fps = 15,
                widthPx = 640,
                loop = true,
                explicitOutputUri = explicitOutUri,
                summaryTitle = "Convert to WebP"
            )
            FormatConversionRegistry.VID_MP4_REMUX -> MediaJob.StudioExport(
                inputUri = inputUri,
                container = ContainerFormat.MP4,
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.MATCH_SOURCE,
                explicitOutputUri = explicitOutUri,
                summaryTitle = "Remux MP4"
            )
            FormatConversionRegistry.VID_MP3, FormatConversionRegistry.AUD_MP3 -> MediaJob.StudioExport(
                inputUri = inputUri,
                extractAudioOnly = true,
                container = ContainerFormat.MP3,
                audioCodec = AudioCodecOption.MP3,
                targetAudioBitrateKbps = mapAudioBitrateKbps(options.quality),
                explicitAudioBitrate = true,
                explicitOutputUri = explicitOutUri,
                summaryTitle = "Convert to MP3"
            )
            FormatConversionRegistry.VID_M4A, FormatConversionRegistry.AUD_M4A -> MediaJob.StudioExport(
                inputUri = inputUri,
                extractAudioOnly = true,
                container = ContainerFormat.M4A,
                audioCodec = AudioCodecOption.AAC,
                targetAudioBitrateKbps = mapAudioBitrateKbps(options.quality),
                explicitAudioBitrate = true,
                explicitOutputUri = explicitOutUri,
                summaryTitle = "Convert to M4A"
            )
            FormatConversionRegistry.VID_OPUS, FormatConversionRegistry.AUD_OPUS -> MediaJob.StudioExport(
                inputUri = inputUri,
                extractAudioOnly = true,
                container = ContainerFormat.OPUS,
                audioCodec = AudioCodecOption.OPUS,
                targetAudioBitrateKbps = mapOpusBitrateKbps(options.quality),
                explicitAudioBitrate = true,
                explicitOutputUri = explicitOutUri,
                summaryTitle = "Convert to Opus"
            )
            FormatConversionRegistry.VID_WAV, FormatConversionRegistry.AUD_WAV -> MediaJob.StudioExport(
                inputUri = inputUri,
                extractAudioOnly = true,
                container = ContainerFormat.WAV,
                audioCodec = AudioCodecOption.PCM_16,
                explicitOutputUri = explicitOutUri,
                summaryTitle = "Convert to WAV"
            )
            FormatConversionRegistry.VID_FLAC, FormatConversionRegistry.AUD_FLAC -> MediaJob.StudioExport(
                inputUri = inputUri,
                extractAudioOnly = true,
                container = ContainerFormat.FLAC,
                audioCodec = AudioCodecOption.FLAC,
                explicitOutputUri = explicitOutUri,
                summaryTitle = "Convert to FLAC"
            )
            else -> throw IOException("Unsupported video/audio conversion target: $targetId")
        }

        var error: Throwable? = null
        mediaJobRouter.execute(job).collect { progress ->
            when (progress) {
                is MediaProgress.Queued -> onProgress(5)
                is MediaProgress.Running -> onProgress(progress.percent.coerceIn(5, 99))
                is MediaProgress.Success -> onProgress(100)
                is MediaProgress.Error -> error = progress.throwable
            }
        }
        error?.let { throw it }
        if (!outputFile.isFile || outputFile.length() == 0L) {
            throw IOException("Media conversion produced no output bytes.")
        }
        } finally {
            synthWavScratch?.let { runCatching { it.delete() } }
        }
    }

    private fun writeSingleImagePdf(
        bitmap: Bitmap,
        quality: Int,
        outFile: File
    ) {
        PdfBoxInitializer.ensureInitialized(context)
        PDDocument().use { doc ->
            val pageW = bitmap.width.toFloat().coerceAtLeast(72f)
            val pageH = bitmap.height.toFloat().coerceAtLeast(72f)
            val scale = if (pageW > 1440f || pageH > 1440f) {
                1440f / maxOf(pageW, pageH)
            } else {
                1f
            }
            val rectW = pageW * scale
            val rectH = pageH * scale
            val page = PDPage(PDRectangle(rectW, rectH))
            doc.addPage(page)
            val pdImage = if (bitmap.hasAlpha()) {
                LosslessFactory.createFromImage(doc, bitmap)
            } else {
                val q = (quality.coerceIn(40, 100) / 100f)
                JPEGFactory.createFromImage(doc, bitmap, q)
            }
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(pdImage, 0f, 0f, rectW, rectH)
            }
            outputStreamWrite(doc, outFile)
        }
    }

    private fun outputStreamWrite(doc: PDDocument, outFile: File) {
        outFile.outputStream().buffered().use { out ->
            doc.save(out)
        }
    }

    private fun mapAudioBitrateKbps(quality: Int): Int = when {
        quality >= 90 -> 320
        quality >= 75 -> 192
        quality >= 50 -> 128
        else -> 96
    }

    private fun mapOpusBitrateKbps(quality: Int): Int = when {
        quality >= 90 -> 192
        quality >= 75 -> 128
        quality >= 50 -> 96
        else -> 64
    }

    companion object {
        private const val MAX_HEADLESS_IMAGE_DIM = 4096
    }
}
