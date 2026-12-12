package com.danielsapps.suite1337.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.HeifWriter
import coil3.ImageLoader
import coil3.decode.ImageSource
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Dimension
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.svg.SvgDecoder
import coil3.toBitmap
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.awxkee.jxlcoder.JxlChannelsConfiguration
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.JxlCompressionOption
import com.awxkee.jxlcoder.JxlEffort
import com.awxkee.jxlcoder.PreferredColorConfig
import com.awxkee.jxlcoder.ScaleMode
import com.danielsapps.suite1337.core.gallery.TiffPageHelper
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.beyka.tiffbitmapfactory.CompressionScheme
import org.beyka.tiffbitmapfactory.TiffSaver
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-codec offline photo decoder & multi-format encoder supporting every format registered in
 * [MediaFormatRegistry]:
 *
 * Decoding pipeline:
 * 1. Android [ImageDecoder] (preserves ICC [android.graphics.ColorSpace] and API 34+ [Bitmap.getGainmap])
 * 2. ImageToolboxLibs / Coil 3 native decoders ([JxlCoder], [TiffPageHelper], [SvgDecoder] with `.svgz`
 *    gzip inflation, `RawDecoder`, `PsdDecoder`, `QoiDecoder`)
 * 3. Full-GPL `FFmpegKit` RGBA PNG fallback for exotic/legacy/damaged streams (JP2/J2K, TGA, RAW fallback, etc.)
 *
 * Exporting targets ([ImageOutputFormat]):
 * JPEG (with API 34+ Gainmap), PNG, WebP (Lossy & Lossless), AVIF, HEIC (`HeifWriter` + FFmpeg fallback),
 * JPEG XL (`.jxl` via `JxlCoder` preserving ICC/DataSpace), TIFF (`TiffSaver` LZW + FFmpeg fallback),
 * and BMP (fast native 24/32-bit writer + FFmpeg fallback).
 */
class ImageFormatTranscoder(
    private val context: Context,
    private val storage: ScopedMediaStorage,
    private val imageLoader: ImageLoader
) {

    /**
     * Decodes any photo, vector, animated first frame, exotic image, or Camera RAW file into a
     * software [Bitmap] capped at [maxDimensionPx] on the longest side.
     * Preserves ICC color profiles and API 34+ Ultra HDR [Bitmap.getGainmap] whenever supported.
     */
    suspend fun decodeBitmap(
        uri: Uri,
        maxDimensionPx: Int = MAX_SAFE_DIMENSION_PX,
        requireMutable: Boolean = false
    ): Bitmap = withContext(Dispatchers.IO) {
        val cappedMax = maxDimensionPx.coerceIn(64, MAX_SAFE_DIMENSION_PX)
        val ext = storage.resolveExtension(uri, "").lowercase(Locale.US)
        val mime = context.contentResolver.getType(uri)?.lowercase(Locale.US)
        val spec = MediaFormatRegistry.resolve(extension = ext, mimeType = mime)
        val resolvedExt = spec?.extension ?: ext

        // Vector SVG / SVGZ
        if (resolvedExt == "svg" || resolvedExt == "svgz" || mime == "image/svg+xml") {
            val svgBmp = rasterizeSvg(
                uri = uri,
                targetWidthPx = cappedMax,
                targetHeightPx = cappedMax,
                backgroundColorArgb = 0x00000000
            )
            return@withContext finalizeBitmapMutability(svgBmp, requireMutable)
        }

        // JPEG XL (.jxl) direct native decode (preserves color space)
        if (resolvedExt == "jxl" || mime == "image/jxl") {
            val jxl = runCatching { decodeJxl(uri, cappedMax) }.getOrNull()
            if (jxl != null) return@withContext finalizeBitmapMutability(jxl, requireMutable)
        }

        // Multi-page TIFF (.tif / .tiff) direct native decode
        if (resolvedExt == "tif" || resolvedExt == "tiff" || mime == "image/tiff") {
            val tiff = runCatching { TiffPageHelper.decodePage(context, uri, 0, cappedMax) }.getOrNull()
            if (tiff != null) return@withContext finalizeBitmapMutability(tiff, requireMutable)
        }

        // Tier 1: Android ImageDecoder for native formats (preserves ICC & API 34+ Gainmap)
        val preferImageDecoder = resolvedExt in NATIVE_IMAGE_DECODER_EXTENSIONS ||
            (spec != null && spec.imageCategory in setOf(ImageCategory.STANDARD, ImageCategory.ANIMATED)) ||
            resolvedExt in setOf("heic", "heif", "avci", "avif")

        if (preferImageDecoder) {
            val nativeBmp = runCatching { decodeViaImageDecoder(uri, cappedMax, requireMutable) }.getOrNull()
            if (nativeBmp != null) return@withContext nativeBmp
        }

        // Camera RAW: true 16-bit linear sensor demosaicing via native LibRaw 0.21.4 (editors/export)
        if (resolvedExt in MediaFormatRegistry.RAW_EXTENSIONS) {
            val nativeRawBmp = runCatching { decodeNativeLibRaw(uri, resolvedExt, cappedMax) }.getOrNull()
            if (nativeRawBmp != null) return@withContext finalizeBitmapMutability(nativeRawBmp, requireMutable)
        }

        // Tier 2: Coil 3 + ImageToolboxLibs (RAW/DNG fallback, PSD, QOI, TIFF, JXL, SVG, Animated)
        val coilBmp = runCatching { decodeViaCoilPipeline(uri, cappedMax) }.getOrNull()
        if (coilBmp != null) {
            return@withContext finalizeBitmapMutability(coilBmp, requireMutable)
        }

        // Secondary ImageDecoder attempt (e.g., mismatched extension with valid JPEG/PNG/HEIC header)
        if (!preferImageDecoder) {
            val fallbackNative = runCatching { decodeViaImageDecoder(uri, cappedMax, requireMutable) }.getOrNull()
            if (fallbackNative != null) return@withContext fallbackNative
        }

        // Tier 3: Full-GPL FFmpegKit universal fallback (JP2/J2K, TGA, CUR, exotic RAW, damaged streams)
        val ffmpegBmp = decodeViaFfmpegFallback(uri, resolvedExt.ifBlank { "bin" }, cappedMax)
            ?: throw IOException("Unable to decode image ($resolvedExt) via ImageDecoder, ImageToolboxLibs, or FFmpeg.")
        finalizeBitmapMutability(ffmpegBmp, requireMutable)
    }

    /**
     * Rasterizes an `.svg` or gzip-compressed `.svgz` vector file to an exact transparent (or solid-filled)
     * [Bitmap] using Coil 3's [SvgDecoder].
     */
    suspend fun rasterizeSvg(
        uri: Uri,
        targetWidthPx: Int,
        targetHeightPx: Int,
        backgroundColorArgb: Int = 0x00000000
    ): Bitmap = withContext(Dispatchers.IO) {
        val outW = targetWidthPx.coerceIn(32, MAX_SAFE_DIMENSION_PX)
        val outH = targetHeightPx.coerceIn(32, MAX_SAFE_DIMENSION_PX)
        val rawScratch = storage.copyUriToScratchFile(uri, "svg_in", "svg")
        var unpackedSvg: File? = null
        try {
            val xmlFile = if (isGzippedFile(rawScratch)) {
                val unzipped = storage.createScratchFile("svg_unzip", "svg")
                GZIPInputStream(rawScratch.inputStream().buffered()).use { gzIn ->
                    unzipped.outputStream().buffered().use { out ->
                        gzIn.copyTo(out, bufferSize = 32 * 1024)
                    }
                }
                unpackedSvg = unzipped
                unzipped
            } else {
                rawScratch
            }

            val options = Options(
                context = context,
                size = Size(Dimension.Pixels(outW), Dimension.Pixels(outH)),
                scale = Scale.FIT,
                precision = Precision.EXACT
            )
            val decoded = ImageSource(
                file = xmlFile.toOkioPath(),
                fileSystem = FileSystem.SYSTEM
            ).use { imageSource ->
                val decoder = SvgDecoder(
                    source = imageSource,
                    options = options,
                    useViewBoundsAsIntrinsicSize = true,
                    renderToBitmap = true
                )
                decoder.decode()?.image?.toBitmap()
            } ?: throw IOException("Failed to parse SVG vector file.")

            // Composite onto exact requested canvas (transparent or solid color)
            if (backgroundColorArgb == 0x00000000 && decoded.width == outW && decoded.height == outH) {
                return@withContext ensureSoftwareArgb8888(decoded)
            }

            val canvasBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(canvasBmp)
            if ((backgroundColorArgb ushr 24) != 0) {
                canvas.drawColor(backgroundColorArgb)
            }
            val fitScale = min(outW.toFloat() / decoded.width.coerceAtLeast(1), outH.toFloat() / decoded.height.coerceAtLeast(1))
            val drawW = (decoded.width * fitScale).roundToInt().coerceAtLeast(1)
            val drawH = (decoded.height * fitScale).roundToInt().coerceAtLeast(1)
            val left = (outW - drawW) / 2
            val top = (outH - drawH) / 2
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(decoded, null, Rect(left, top, left + drawW, top + drawH), paint)
            if (decoded !== canvasBmp) decoded.recycle()
            canvasBmp
        } finally {
            rawScratch.delete()
            unpackedSvg?.delete()
        }
    }

    /**
     * Encodes [bitmap] into [outFile] in any of the 9 supported [ImageOutputFormat] formats.
     * Automatically preserves ICC color spaces (JPEG/PNG/WebP/JXL) and API 34+ Ultra HDR
     * [Bitmap.getGainmap] (JPEG).
     */
    suspend fun encodeBitmapToFile(
        bitmap: Bitmap,
        format: ImageOutputFormat,
        quality: Int,
        outFile: File
    ) = withContext(Dispatchers.IO) {
        val q = quality.coerceIn(1, 100)
        when (format) {
            ImageOutputFormat.JPEG -> {
                outFile.outputStream().use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, q, out)) {
                        throw IOException("Failed to encode JPEG.")
                    }
                }
            }
            ImageOutputFormat.PNG -> {
                outFile.outputStream().use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw IOException("Failed to encode PNG.")
                    }
                }
            }
            ImageOutputFormat.WEBP -> {
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                outFile.outputStream().use { out ->
                    if (!bitmap.compress(fmt, q, out)) {
                        throw IOException("Failed to encode WebP (Lossy).")
                    }
                }
            }
            ImageOutputFormat.WEBP_LOSSLESS -> {
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSLESS
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                outFile.outputStream().use { out ->
                    if (!bitmap.compress(fmt, 100, out)) {
                        throw IOException("Failed to encode WebP (Lossless).")
                    }
                }
            }
            ImageOutputFormat.JXL -> {
                encodeJxl(bitmap, q, outFile)
            }
            ImageOutputFormat.TIFF -> {
                encodeTiff(bitmap, outFile)
            }
            ImageOutputFormat.BMP -> {
                encodeBmp(bitmap, outFile)
            }
            ImageOutputFormat.HEIC -> {
                encodeHeic(bitmap, q, outFile)
            }
            ImageOutputFormat.AVIF -> {
                encodeAvifViaFfmpeg(bitmap, q, outFile)
            }
        }
        if (!outFile.exists() || outFile.length() == 0L) {
            throw IOException("Encoded ${format.label} output file was empty.")
        }
    }

    private fun decodeViaImageDecoder(
        uri: Uri,
        maxDimensionPx: Int,
        requireMutable: Boolean
    ): Bitmap {
        val source = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            ImageDecoder.createSource(File(uri.path!!))
        } else {
            ImageDecoder.createSource(context.contentResolver, uri)
        }
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val srcW = info.size.width.coerceAtLeast(1)
            val srcH = info.size.height.coerceAtLeast(1)
            val longest = max(srcW, srcH)
            if (longest > maxDimensionPx) {
                val scale = maxDimensionPx.toFloat() / longest.toFloat()
                val targetW = (srcW * scale).roundToInt().coerceAtLeast(1)
                val targetH = (srcH * scale).roundToInt().coerceAtLeast(1)
                decoder.setTargetSize(targetW, targetH)
            }
            // Software allocator preserves ColorSpace/ICC and API 34+ Gainmap while allowing Canvas/pixel ops
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = requireMutable
        }
    }

    private suspend fun decodeJxl(uri: Uri, maxDimensionPx: Int): Bitmap? {
        val bytes = storage.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.isEmpty() || !JxlCoder.isJXL(bytes)) return null
        val size = JxlCoder.getSize(bytes)
        return if (size != null && max(size.width, size.height) > maxDimensionPx) {
            val scale = maxDimensionPx.toFloat() / max(size.width, size.height).toFloat()
            val targetW = (size.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (size.height * scale).roundToInt().coerceAtLeast(1)
            JxlCoder.decodeSampled(
                byteArray = bytes,
                width = targetW,
                height = targetH,
                preferredColorConfig = PreferredColorConfig.RGBA_8888,
                scaleMode = ScaleMode.FIT
            )
        } else {
            JxlCoder.decode(
                byteArray = bytes,
                preferredColorConfig = PreferredColorConfig.RGBA_8888
            )
        }
    }

    private suspend fun decodeNativeLibRaw(uri: Uri, ext: String, maxDimensionPx: Int): Bitmap? {
        val local = storage.resolveLocalFileOrNull(uri)
        val scratch = if (local == null || !local.isFile) {
            storage.copyUriToScratchFile(uri, "raw_edit_in", ext.ifBlank { "dng" })
        } else null
        return try {
            val file = local?.takeIf { it.isFile } ?: scratch ?: return null
            com.danielsapps.suite1337.core.studio.raw.LibRawSensorDecoder.decodeDevelopedArgbBitmap(
                rawFile = file,
                maxDimensionPx = maxDimensionPx,
                isPreview = false
            )
        } finally {
            scratch?.delete()
        }
    }

    private suspend fun decodeViaCoilPipeline(uri: Uri, maxDimensionPx: Int): Bitmap? {
        // Stage content:// files to scratch when RAW/PSD/QOI coders require direct java.io.File access
        val ext = storage.resolveExtension(uri, "")
        val needsScratchFile = uri.scheme != "file" && ext in (MediaFormatRegistry.RAW_EXTENSIONS + setOf("psd", "qoi", "tif", "tiff"))
        val scratch = if (needsScratchFile) {
            storage.copyUriToScratchFile(uri, "coil_dec", ext.ifBlank { "bin" })
        } else {
            null
        }
        try {
            val requestData: Any = scratch ?: uri
            val request = ImageRequest.Builder(context)
                .data(requestData)
                .size(maxDimensionPx, maxDimensionPx)
                .scale(Scale.FIT)
                .allowHardware(false)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
            val result = imageLoader.execute(request)
            val img = (result as? SuccessResult)?.image ?: return null
            val bmp = img.toBitmap()
            return ensureSoftwareArgb8888(bmp)
        } finally {
            scratch?.delete()
        }
    }

    private suspend fun decodeViaFfmpegFallback(
        uri: Uri,
        extension: String,
        maxDimensionPx: Int
    ): Bitmap? {
        val inFile = storage.copyUriToScratchFile(uri, "ff_dec_in", extension)
        val outPng = storage.createScratchFile("ff_dec_out", "png")
        try {
            val escapedIn = inFile.absolutePath.replace("\"", "\\\"")
            val escapedOut = outPng.absolutePath.replace("\"", "\\\"")
            val cmd = "-y -i \"$escapedIn\" -frames:v 1 -vf \"scale='min($maxDimensionPx,iw)':'min($maxDimensionPx,ih)':force_original_aspect_ratio=decrease\" -pix_fmt rgba \"$escapedOut\""
            val session = FFmpegKit.execute(cmd)
            if (ReturnCode.isSuccess(session.returnCode) && outPng.exists() && outPng.length() > 0L) {
                return BitmapFactory.decodeFile(outPng.absolutePath)
            }
            return null
        } finally {
            inFile.delete()
            outPng.delete()
        }
    }

    private fun encodeJxl(bitmap: Bitmap, quality: Int, outFile: File) {
        val sw = ensureSoftwareArgb8888(bitmap)
        try {
            val hasAlpha = sw.hasAlpha()
            val channels = if (hasAlpha) JxlChannelsConfiguration.RGBA else JxlChannelsConfiguration.RGB
            val compression = if (quality >= 100) JxlCompressionOption.LOSSLESS else JxlCompressionOption.LOSSY
            val encodedBytes = JxlCoder.encode(
                bitmap = sw,
                channelsConfiguration = channels,
                compressionOption = compression,
                effort = JxlEffort.SQUIRREL,
                quality = quality.coerceIn(1, 100)
            )
            outFile.writeBytes(encodedBytes)
        } finally {
            if (sw !== bitmap) sw.recycle()
        }
    }

    private fun encodeTiff(bitmap: Bitmap, outFile: File) {
        val sw = ensureSoftwareArgb8888(bitmap)
        try {
            val savedNative = runCatching {
                val opts = TiffSaver.SaveOptions().apply {
                    compressionScheme = CompressionScheme.LZW
                    inThrowException = true
                }
                TiffSaver.saveBitmap(outFile, sw, opts) && outFile.exists() && outFile.length() > 0L
            }.getOrDefault(false)

            if (!savedNative) {
                encodeBitmapViaFfmpeg(sw, outFile, listOf("-c:v", "tiff", "-compression_algo", "lzw"))
            }
        } finally {
            if (sw !== bitmap) sw.recycle()
        }
    }

    private fun encodeHeic(bitmap: Bitmap, quality: Int, outFile: File) {
        val sw = ensureSoftwareArgb8888(bitmap)
        var paddedForHeif: Bitmap? = null
        try {
            // HeifWriter prefers even dimensions on many hardware HEVC encoders
            val evenW = (sw.width / 2 * 2).coerceAtLeast(2)
            val evenH = (sw.height / 2 * 2).coerceAtLeast(2)
            val target = if (evenW != sw.width || evenH != sw.height) {
                Bitmap.createScaledBitmap(sw, evenW, evenH, true).also { paddedForHeif = it }
            } else {
                sw
            }

            val nativeOk = runCatching {
                val writer = HeifWriter.Builder(
                    outFile.absolutePath,
                    target.width,
                    target.height,
                    HeifWriter.INPUT_MODE_BITMAP
                )
                    .setQuality(quality.coerceIn(1, 100))
                    .setMaxImages(1)
                    .setGridEnabled(target.width > 512 || target.height > 512)
                    .build()
                try {
                    writer.start()
                    writer.addBitmap(target)
                    writer.stop(15_000L)
                } finally {
                    runCatching { (writer as AutoCloseable).close() }
                }
                outFile.exists() && outFile.length() > 0L
            }.getOrDefault(false)

            if (!nativeOk) {
                outFile.delete()
                val crf = (51 - ((quality.coerceIn(1, 100) * 35) / 100)).coerceIn(14, 42)
                encodeBitmapViaFfmpeg(
                    bitmap = target,
                    outFile = outFile,
                    encoderArgs = listOf(
                        "-c:v", "libx265",
                        "-crf", crf.toString(),
                        "-tag:v", "hvc1",
                        "-pix_fmt", "yuv420p",
                        "-f", "heif"
                    )
                )
            }
        } finally {
            paddedForHeif?.recycle()
            if (sw !== bitmap) sw.recycle()
        }
    }

    private fun encodeAvifViaFfmpeg(bitmap: Bitmap, quality: Int, outFile: File) {
        val sw = ensureSoftwareArgb8888(bitmap)
        try {
            val crf = (63 - ((quality.coerceIn(1, 100) * 45) / 100)).coerceIn(16, 48)
            encodeBitmapViaFfmpeg(
                bitmap = sw,
                outFile = outFile,
                encoderArgs = listOf(
                    "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2",
                    "-c:v", "libaom-av1",
                    "-still-picture", "1",
                    "-cpu-used", "6",
                    "-crf", crf.toString(),
                    "-b:v", "0",
                    "-pix_fmt", "yuv420p"
                )
            )
        } finally {
            if (sw !== bitmap) sw.recycle()
        }
    }

    private fun encodeBmp(bitmap: Bitmap, outFile: File) {
        val sw = ensureSoftwareArgb8888(bitmap)
        try {
            val ok = runCatching {
                writeBmp32(sw, outFile)
                outFile.exists() && outFile.length() > 54L
            }.getOrDefault(false)
            if (!ok) {
                encodeBitmapViaFfmpeg(sw, outFile, listOf("-c:v", "bmp"))
            }
        } finally {
            if (sw !== bitmap) sw.recycle()
        }
    }

    private fun encodeBitmapViaFfmpeg(
        bitmap: Bitmap,
        outFile: File,
        encoderArgs: List<String>
    ) {
        val tempPng = storage.createScratchFile("enc_src", "png")
        try {
            tempPng.outputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IOException("Failed to stage temporary PNG for FFmpeg encoding.")
                }
            }
            val args = buildList {
                add("-y")
                add("-i")
                add(tempPng.absolutePath)
                addAll(encoderArgs)
                add("-frames:v")
                add("1")
                add(outFile.absolutePath)
            }
            val cmd = args.joinToString(" ") { arg ->
                if (arg.contains(' ') || arg.contains('"') || arg.contains(':')) {
                    "\"${arg.replace("\"", "\\\"")}\""
                } else {
                    arg
                }
            }
            val session = FFmpegKit.execute(cmd)
            if (!ReturnCode.isSuccess(session.returnCode) || !outFile.exists() || outFile.length() == 0L) {
                val tail = session.allLogsAsString.orEmpty().takeLast(300)
                throw IOException("FFmpeg image encoding failed: $tail")
            }
        } finally {
            tempPng.delete()
        }
    }

    private fun isGzippedFile(file: File): Boolean {
        if (!file.exists() || file.length() < 2L) return false
        return file.inputStream().use { input ->
            val b0 = input.read()
            val b1 = input.read()
            b0 == 0x1F && b1 == 0x8B
        }
    }

    private fun finalizeBitmapMutability(bitmap: Bitmap, requireMutable: Boolean): Bitmap {
        if (!requireMutable && bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        if (requireMutable && bitmap.isMutable && bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, requireMutable)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && bitmap.hasGainmap()) {
            bitmap.gainmap?.let { gm ->
                val gmCopy = gm.gainmapContents.copy(gm.gainmapContents.config ?: Bitmap.Config.ALPHA_8, false)
                copy.gainmap = cloneGainmapWithContents(gm, gmCopy)
            }
        }
        if (copy !== bitmap) bitmap.recycle()
        return copy
    }

    companion object {
        const val MAX_SAFE_DIMENSION_PX = 4096

        private val NATIVE_IMAGE_DECODER_EXTENSIONS = setOf(
            "jpg", "jpeg", "jpe", "jfif", "png", "apng", "webp", "gif",
            "bmp", "dib", "ico", "cur", "wbmp", "heic", "heif", "avci", "avif"
        )

        fun isHeicHardwareEncoderAvailable(): Boolean = runCatching {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            codecs.any { info ->
                info.isEncoder && info.supportedTypes.any {
                    it.equals("video/hevc", ignoreCase = true) ||
                        it.equals("image/vnd.android.heic", ignoreCase = true)
                }
            }
        }.getOrDefault(false)

        fun ensureSoftwareArgb8888(bitmap: Bitmap): Bitmap {
            if (bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
            return bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }

        /**
         * Pure-Kotlin little-endian 32-bit BGRA Windows BMP writer (handles full alpha & zero padding math).
         */
        fun writeBmp32(bitmap: Bitmap, outFile: File) {
            val w = bitmap.width
            val h = bitmap.height
            val pixelDataSize = w * h * 4
            val fileSize = 54 + pixelDataSize
            val rowPixels = IntArray(w)
            val rowBytes = ByteArray(w * 4)

            BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
                fun writeIntLe(v: Int) {
                    out.write(v and 0xFF)
                    out.write((v ushr 8) and 0xFF)
                    out.write((v ushr 16) and 0xFF)
                    out.write((v ushr 24) and 0xFF)
                }
                fun writeShortLe(v: Int) {
                    out.write(v and 0xFF)
                    out.write((v ushr 8) and 0xFF)
                }
                // BITMAPFILEHEADER (14 bytes)
                out.write('B'.code)
                out.write('M'.code)
                writeIntLe(fileSize)
                writeShortLe(0)
                writeShortLe(0)
                writeIntLe(54)

                // BITMAPINFOHEADER (40 bytes)
                writeIntLe(40)
                writeIntLe(w)
                writeIntLe(-h) // top-down scanline order
                writeShortLe(1) // planes
                writeShortLe(32) // 32 bpp BGRA
                writeIntLe(0) // BI_RGB uncompressed
                writeIntLe(pixelDataSize)
                writeIntLe(2835) // 72 DPI
                writeIntLe(2835)
                writeIntLe(0)
                writeIntLe(0)

                for (y in 0 until h) {
                    bitmap.getPixels(rowPixels, 0, w, 0, y, w, 1)
                    var idx = 0
                    for (x in 0 until w) {
                        val argb = rowPixels[x]
                        rowBytes[idx++] = (argb and 0xFF).toByte() // B
                        rowBytes[idx++] = ((argb ushr 8) and 0xFF).toByte() // G
                        rowBytes[idx++] = ((argb ushr 16) and 0xFF).toByte() // R
                        rowBytes[idx++] = ((argb ushr 24) and 0xFF).toByte() // A
                    }
                    out.write(rowBytes)
                }
            }
        }

        fun cropBitmapPreservingGainmap(source: Bitmap, crop: NormalizedCrop): Bitmap {
            val left = (crop.leftFraction.coerceIn(0f, 0.99f) * source.width).roundToInt()
            val top = (crop.topFraction.coerceIn(0f, 0.99f) * source.height).roundToInt()
            val right = (crop.rightFraction.coerceIn(0.01f, 1f) * source.width).roundToInt()
            val bottom = (crop.bottomFraction.coerceIn(0.01f, 1f) * source.height).roundToInt()
            val w = (right - left).coerceAtLeast(1).coerceAtMost(source.width - left)
            val h = (bottom - top).coerceAtLeast(1).coerceAtMost(source.height - top)

            val cropped = Bitmap.createBitmap(source, left, top, w, h)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && source.hasGainmap()) {
                source.gainmap?.let { srcGainmap ->
                    val gmBmp = srcGainmap.gainmapContents
                    val gmLeft = (crop.leftFraction.coerceIn(0f, 0.99f) * gmBmp.width).roundToInt()
                    val gmTop = (crop.topFraction.coerceIn(0f, 0.99f) * gmBmp.height).roundToInt()
                    val gmRight = (crop.rightFraction.coerceIn(0.01f, 1f) * gmBmp.width).roundToInt()
                    val gmBottom = (crop.bottomFraction.coerceIn(0.01f, 1f) * gmBmp.height).roundToInt()
                    val gmW = (gmRight - gmLeft).coerceAtLeast(1).coerceAtMost(gmBmp.width - gmLeft)
                    val gmH = (gmBottom - gmTop).coerceAtLeast(1).coerceAtMost(gmBmp.height - gmTop)
                    val croppedGm = Bitmap.createBitmap(gmBmp, gmLeft, gmTop, gmW, gmH)
                    cropped.gainmap = cloneGainmapWithContents(srcGainmap, croppedGm)
                }
            }
            return cropped
        }

        fun rotateBitmapPreservingGainmap(source: Bitmap, degreesClockwise: Int): Bitmap {
            val matrix = Matrix().apply { postRotate(degreesClockwise.toFloat()) }
            val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && source.hasGainmap()) {
                source.gainmap?.let { srcGainmap ->
                    val gmBmp = srcGainmap.gainmapContents
                    val rotatedGm = Bitmap.createBitmap(gmBmp, 0, 0, gmBmp.width, gmBmp.height, matrix, true)
                    rotated.gainmap = cloneGainmapWithContents(srcGainmap, rotatedGm)
                }
            }
            return rotated
        }

        fun flipBitmapPreservingGainmap(
            source: Bitmap,
            flipHorizontal: Boolean,
            flipVertical: Boolean
        ): Bitmap {
            if (!flipHorizontal && !flipVertical) return source
            val matrix = Matrix().apply {
                postScale(if (flipHorizontal) -1f else 1f, if (flipVertical) -1f else 1f)
            }
            val flipped = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && source.hasGainmap()) {
                source.gainmap?.let { srcGainmap ->
                    val gmBmp = srcGainmap.gainmapContents
                    val flippedGm = Bitmap.createBitmap(gmBmp, 0, 0, gmBmp.width, gmBmp.height, matrix, true)
                    flipped.gainmap = cloneGainmapWithContents(srcGainmap, flippedGm)
                }
            }
            return flipped
        }

        fun scaleBitmapPreservingGainmap(source: Bitmap, targetW: Int, targetH: Int): Bitmap {
            val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && source.hasGainmap()) {
                source.gainmap?.let { srcGainmap ->
                    val gmBmp = srcGainmap.gainmapContents
                    val scaleRatioX = targetW.toFloat() / source.width.coerceAtLeast(1)
                    val scaleRatioY = targetH.toFloat() / source.height.coerceAtLeast(1)
                    val gmW = (gmBmp.width * scaleRatioX).roundToInt().coerceAtLeast(1)
                    val gmH = (gmBmp.height * scaleRatioY).roundToInt().coerceAtLeast(1)
                    val scaledGm = Bitmap.createScaledBitmap(gmBmp, gmW, gmH, true)
                    scaled.gainmap = cloneGainmapWithContents(srcGainmap, scaledGm)
                }
            }
            return scaled
        }

        fun copyGainmapIfPresent(source: Bitmap, destination: Bitmap) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && source.hasGainmap()) {
                source.gainmap?.let { srcGainmap ->
                    val gmBmp = srcGainmap.gainmapContents
                    val gmCopy = if (source.width == destination.width && source.height == destination.height) {
                        gmBmp.copy(gmBmp.config ?: Bitmap.Config.ALPHA_8, false)
                    } else {
                        val rx = destination.width.toFloat() / source.width.coerceAtLeast(1)
                        val ry = destination.height.toFloat() / source.height.coerceAtLeast(1)
                        Bitmap.createScaledBitmap(
                            gmBmp,
                            (gmBmp.width * rx).roundToInt().coerceAtLeast(1),
                            (gmBmp.height * ry).roundToInt().coerceAtLeast(1),
                            true
                        )
                    }
                    destination.gainmap = cloneGainmapWithContents(srcGainmap, gmCopy)
                }
            }
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        fun cloneGainmapWithContents(original: Gainmap, newContents: Bitmap): Gainmap {
            return Gainmap(newContents).apply {
                val rMin = original.ratioMin
                val rMax = original.ratioMax
                val gamma = original.gamma
                val epsSdr = original.epsilonSdr
                val epsHdr = original.epsilonHdr
                setRatioMin(rMin[0], rMin[1], rMin[2])
                setRatioMax(rMax[0], rMax[1], rMax[2])
                setGamma(gamma[0], gamma[1], gamma[2])
                setEpsilonSdr(epsSdr[0], epsSdr[1], epsSdr[2])
                setEpsilonHdr(epsHdr[0], epsHdr[1], epsHdr[2])
                displayRatioForFullHdr = original.displayRatioForFullHdr
                minDisplayRatioForHdrTransition = original.minDisplayRatioForHdrTransition
            }
        }

        /**
         * Fast separable 2-pass box blur on a bitmap (O(W*H) independent of radius).
         */
        fun fastBoxBlur(src: Bitmap, radius: Int): Bitmap {
            val w = src.width
            val h = src.height
            val r = radius.coerceIn(1, max(1, min(w, h) / 2))
            val pixels = IntArray(w * h)
            src.getPixels(pixels, 0, w, 0, 0, w, h)
            val temp = IntArray(w * h)

            repeat(2) {
                for (y in 0 until h) {
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    val row = y * w
                    for (dx in -r..r) {
                        val px = pixels[row + dx.coerceIn(0, w - 1)]
                        rSum += (px shr 16) and 0xFF
                        gSum += (px shr 8) and 0xFF
                        bSum += px and 0xFF
                    }
                    val div = r * 2 + 1
                    for (x in 0 until w) {
                        temp[row + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                        val outIdx = row + (x - r).coerceIn(0, w - 1)
                        val inIdx = row + (x + r + 1).coerceIn(0, w - 1)
                        val pOut = pixels[outIdx]
                        val pIn = pixels[inIdx]
                        rSum += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                        gSum += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                        bSum += (pIn and 0xFF) - (pOut and 0xFF)
                    }
                }
                for (x in 0 until w) {
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    for (dy in -r..r) {
                        val px = temp[dy.coerceIn(0, h - 1) * w + x]
                        rSum += (px shr 16) and 0xFF
                        gSum += (px shr 8) and 0xFF
                        bSum += px and 0xFF
                    }
                    val div = r * 2 + 1
                    for (y in 0 until h) {
                        pixels[y * w + x] = (0xFF shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                        val outIdx = (y - r).coerceIn(0, h - 1) * w + x
                        val inIdx = (y + r + 1).coerceIn(0, h - 1) * w + x
                        val pOut = temp[outIdx]
                        val pIn = temp[inIdx]
                        rSum += ((pIn shr 16) and 0xFF) - ((pOut shr 16) and 0xFF)
                        gSum += ((pIn shr 8) and 0xFF) - ((pOut shr 8) and 0xFF)
                        bSum += (pIn and 0xFF) - (pOut and 0xFF)
                    }
                }
            }

            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        }

        fun scrubSensitiveExifTags(file: File) {
            try {
                val exif = ExifInterface(file.absolutePath)
                SENSITIVE_EXIF_TAGS.forEach { tag ->
                    exif.setAttribute(tag, null)
                }
                exif.saveAttributes()
            } catch (_: Exception) {
                // Formats without EXIF chunks (PNG/BMP/JXL/etc.) safely no-op
            }
        }

        private val SENSITIVE_EXIF_TAGS = listOf(
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP,
            ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_GPS_PROCESSING_METHOD,
            ExifInterface.TAG_GPS_AREA_INFORMATION,
            ExifInterface.TAG_GPS_SPEED,
            ExifInterface.TAG_GPS_IMG_DIRECTION,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_SOFTWARE,
            ExifInterface.TAG_ARTIST,
            ExifInterface.TAG_COPYRIGHT,
            ExifInterface.TAG_USER_COMMENT,
            ExifInterface.TAG_IMAGE_DESCRIPTION,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
            ExifInterface.TAG_CAMERA_OWNER_NAME,
            ExifInterface.TAG_BODY_SERIAL_NUMBER,
            ExifInterface.TAG_LENS_MAKE,
            ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_LENS_SERIAL_NUMBER,
            ExifInterface.TAG_IMAGE_UNIQUE_ID,
            ExifInterface.TAG_MAKER_NOTE
        )
    }
}
