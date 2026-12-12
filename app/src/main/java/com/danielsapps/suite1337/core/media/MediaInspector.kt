package com.danielsapps.suite1337.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale

class MediaInspector(private val context: Context) {

    suspend fun inspect(uri: Uri): MediaMetadataInfo = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var fileName = uri.lastPathSegment?.substringAfterLast('/') ?: "Unknown"
        var fileSizeBytes: Long? = null

        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            fileName = f.name
            if (f.exists()) {
                fileSizeBytes = f.length()
            }
        } else {
            try {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            fileName = cursor.getString(nameIdx) ?: fileName
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            fileSizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val containerMime = if (uri.scheme == "file") {
            val extFromFile = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extFromFile)
        } else {
            resolver.getType(uri)
        }
        val extension = fileName.substringAfterLast('.', "")
            .takeIf { it.isNotBlank() && it.length <= 5 }
            ?.lowercase(Locale.US)
            ?: containerMime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            ?: "mp4"

        if (isImageMedia(containerMime, extension)) {
            return@withContext inspectImage(
                uri = uri,
                fileName = fileName,
                fileSizeBytes = fileSizeBytes,
                containerMime = containerMime,
                extension = extension
            )
        }

        var durationMs = 0L
        var overallBitrateBps: Long? = null
        var retrieverWidth: Int? = null
        var retrieverHeight: Int? = null
        var retrieverRotation = 0
        var retrieverFps: Float? = null
        var retrieverMime: String? = null
        var tags = EmbeddedMediaTags()

        fun openPfd(): ParcelFileDescriptor? {
            return if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val f = File(uri.path!!)
                if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else null
            } else {
                resolver.openFileDescriptor(uri, "r")
            }
        }

        val retriever = MediaMetadataRetriever()
        try {
            openPfd()?.use { pfd ->
                retriever.setDataSource(pfd.fileDescriptor)
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                overallBitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toLongOrNull()
                retrieverWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull()
                retrieverHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull()
                retrieverRotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                retrieverFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                    ?.toFloatOrNull()
                retrieverMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                tags = EmbeddedMediaTags(
                    title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty(),
                    artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                    album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                    year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR).orEmpty(),
                    genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE).orEmpty(),
                    trackNumber = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).orEmpty()
                )
            } ?: throw IOException("Unable to open file descriptor for $uri")
        } catch (_: Exception) {
            // Legacy containers (AVI, WMV, FLV, TS) may fail MediaMetadataRetriever; continue gracefully.
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }

        var videoStream: VideoStreamInfo? = null
        val audioStreams = mutableListOf<AudioStreamInfo>()
        val subtitleTracks = mutableListOf<SubtitleTrackInfo>()

        val extractor = MediaExtractor()
        try {
            openPfd()?.use { pfd ->
                extractor.setDataSource(pfd.fileDescriptor)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()

                    if (durationMs <= 0L && format.containsKey(MediaFormat.KEY_DURATION)) {
                        durationMs = (format.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(durationMs)
                    }

                    when {
                        mime.startsWith("video/") && videoStream == null -> {
                            val width = format.getIntOrNull(MediaFormat.KEY_WIDTH) ?: retrieverWidth ?: 0
                            val height = format.getIntOrNull(MediaFormat.KEY_HEIGHT) ?: retrieverHeight ?: 0
                            val rotation = format.getIntOrNull(MediaFormat.KEY_ROTATION) ?: retrieverRotation
                            val fps = format.getNumberAsFloatOrNull(MediaFormat.KEY_FRAME_RATE) ?: retrieverFps
                            val bitrate = format.getNumberAsLongOrNull(MediaFormat.KEY_BIT_RATE)
                            val profile = format.getIntOrNull(MediaFormat.KEY_PROFILE)
                            val colorTransfer = format.getIntOrNull(MediaFormat.KEY_COLOR_TRANSFER)
                            val isHdr = colorTransfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                                colorTransfer == MediaFormat.COLOR_TRANSFER_HLG

                            videoStream = VideoStreamInfo(
                                codecMime = mime,
                                codecLabel = friendlyCodecName(mime),
                                width = width,
                                height = height,
                                rotationDegrees = rotation,
                                frameRate = fps,
                                bitrateBps = bitrate,
                                profile = profile,
                                isHdr = isHdr
                            )
                        }
                        mime.startsWith("audio/") -> {
                            val sampleRate = format.getIntOrNull(MediaFormat.KEY_SAMPLE_RATE) ?: 44100
                            val channels = format.getIntOrNull(MediaFormat.KEY_CHANNEL_COUNT) ?: 2
                            val bitrate = format.getNumberAsLongOrNull(MediaFormat.KEY_BIT_RATE)
                            val language = format.getString(MediaFormat.KEY_LANGUAGE)

                            audioStreams += AudioStreamInfo(
                                codecMime = mime,
                                codecLabel = friendlyCodecName(mime),
                                sampleRateHz = sampleRate,
                                channelCount = channels,
                                bitrateBps = bitrate,
                                trackIndex = audioStreams.size,
                                language = language
                            )
                        }
                        mime.startsWith("text/") ||
                            mime.contains("subrip") ||
                            mime.contains("vtt") ||
                            mime.contains("ssa") ||
                            mime.contains("ass") ||
                            mime.contains("subtitle") -> {
                            subtitleTracks += SubtitleTrackInfo(
                                trackIndex = subtitleTracks.size,
                                mimeType = mime,
                                language = format.getString(MediaFormat.KEY_LANGUAGE)
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            if (videoStream == null && retrieverWidth != null && retrieverHeight != null) {
                val fallbackMime = retrieverMime ?: containerMime ?: "video/unknown"
                videoStream = VideoStreamInfo(
                    codecMime = fallbackMime,
                    codecLabel = friendlyCodecName(fallbackMime),
                    width = retrieverWidth ?: 0,
                    height = retrieverHeight ?: 0,
                    rotationDegrees = retrieverRotation,
                    frameRate = retrieverFps,
                    bitrateBps = overallBitrateBps,
                    profile = null,
                    isHdr = false
                )
            }
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }

        if (overallBitrateBps == null && fileSizeBytes != null && durationMs > 0L) {
            overallBitrateBps = (fileSizeBytes!! * 8L * 1000L) / durationMs
        }

        MediaMetadataInfo(
            uri = uri,
            fileName = fileName,
            fileSizeBytes = fileSizeBytes,
            containerMimeType = retrieverMime ?: containerMime,
            containerExtension = extension,
            durationMs = durationMs,
            overallBitrateBps = overallBitrateBps,
            videoStream = videoStream,
            audioStream = audioStreams.firstOrNull(),
            audioStreams = audioStreams,
            subtitleTracks = subtitleTracks,
            tags = tags
        )
    }

    private fun inspectImage(
        uri: Uri,
        fileName: String,
        fileSizeBytes: Long?,
        containerMime: String?,
        extension: String
    ): MediaMetadataInfo {
        val resolver = context.contentResolver

        var width = 0
        var height = 0
        var colorSpaceName: String? = null
        var isAnimated = false
        var hasUltraHdrGainmap = false
        var detectedMime = containerMime

        // Step 1: O(1) memory bounds probe via BitmapFactory.Options
        try {
            openUriInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(stream, null, opts)
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    width = opts.outWidth
                    height = opts.outHeight
                }
                if (!opts.outMimeType.isNullOrBlank()) {
                    detectedMime = opts.outMimeType
                }
                colorSpaceName = opts.outColorSpace?.name
            }
        } catch (_: Exception) {
        }

        // Step 2: ImageDecoder header inspection + tiny 64px probe for API 34+ Ultra HDR Gainmap
        try {
            val source = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                ImageDecoder.createSource(File(uri.path!!))
            } else {
                ImageDecoder.createSource(resolver, uri)
            }
            val probeBitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                if (info.size.width > 0 && info.size.height > 0) {
                    width = info.size.width
                    height = info.size.height
                }
                if (info.mimeType.isNotBlank()) {
                    detectedMime = info.mimeType
                }
                info.colorSpace?.name?.let { colorSpaceName = it }
                isAnimated = info.isAnimated
                // Decode at tiny thumbnail size to safely inspect Ultra HDR gainmap without OOM
                val maxProbe = 64
                val scale = minOf(
                    maxProbe.toFloat() / info.size.width.coerceAtLeast(1),
                    maxProbe.toFloat() / info.size.height.coerceAtLeast(1),
                    1f
                )
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1)
                )
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    hasUltraHdrGainmap = probeBitmap.hasGainmap()
                }
            } finally {
                probeBitmap.recycle()
            }
        } catch (_: Throwable) {
            // Formats like TIFF/BMP may not decode via ImageDecoder; rely on BitmapFactory + EXIF.
        }

        // Step 3: EXIF metadata extraction
        val exifInfo = readExifMetadata(uri)
        if (exifInfo != null && (exifInfo.orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                exifInfo.orientation == ExifInterface.ORIENTATION_ROTATE_270)
        ) {
            // BitmapFactory reports unrotated pixel dims; ImageDecoder already applies orientation.
            if (width > 0 && height > 0 && colorSpaceName == null) {
                val tmp = width
                width = height
                height = tmp
            }
        }

        val formatLabel = when {
            detectedMime?.contains("jpeg", true) == true || extension in setOf("jpg", "jpeg") ->
                if (hasUltraHdrGainmap) "JPEG (Ultra HDR)" else "JPEG"
            detectedMime?.contains("png", true) == true || extension == "png" -> "PNG"
            detectedMime?.contains("webp", true) == true || extension == "webp" ->
                if (isAnimated) "Animated WebP" else "WebP"
            detectedMime?.contains("heic", true) == true ||
                detectedMime?.contains("heif", true) == true ||
                extension in setOf("heic", "heif") ->
                if (hasUltraHdrGainmap) "HEIC (Ultra HDR)" else "HEIC / HEIF"
            detectedMime?.contains("avif", true) == true || extension == "avif" ->
                if (hasUltraHdrGainmap) "AVIF (Ultra HDR)" else "AVIF"
            detectedMime?.contains("gif", true) == true || extension == "gif" ->
                if (isAnimated) "Animated GIF" else "GIF"
            extension in setOf("tif", "tiff") -> "TIFF"
            extension == "bmp" -> "BMP"
            else -> extension.uppercase(Locale.US)
        }

        return MediaMetadataInfo(
            uri = uri,
            fileName = fileName,
            fileSizeBytes = fileSizeBytes,
            containerMimeType = detectedMime ?: containerMime,
            containerExtension = extension,
            durationMs = 0L,
            overallBitrateBps = null,
            videoStream = null,
            audioStream = null,
            audioStreams = emptyList(),
            subtitleTracks = emptyList(),
            tags = EmbeddedMediaTags(),
            imageStream = ImageStreamInfo(
                formatLabel = formatLabel,
                width = width,
                height = height,
                colorSpaceName = colorSpaceName,
                hasUltraHdrGainmap = hasUltraHdrGainmap,
                isAnimated = isAnimated,
                exif = exifInfo
            )
        )
    }

    private fun openUriInputStream(uri: Uri): InputStream? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            return if (f.exists()) f.inputStream() else null
        }
        return context.contentResolver.openInputStream(uri)
    }

    private fun readExifMetadata(uri: Uri): ExifMetadataInfo? {
        return try {
            openUriInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val latLong = exif.latLong
                val serialOrOwner = !exif.getAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER).isNullOrBlank() ||
                    !exif.getAttribute(ExifInterface.TAG_CAMERA_OWNER_NAME).isNullOrBlank() ||
                    !exif.getAttribute(ExifInterface.TAG_LENS_SERIAL_NUMBER).isNullOrBlank() ||
                    !exif.getAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID).isNullOrBlank()

                ExifMetadataInfo(
                    cameraMake = exif.getAttribute(ExifInterface.TAG_MAKE),
                    cameraModel = exif.getAttribute(ExifInterface.TAG_MODEL),
                    lensModel = exif.getAttribute(ExifInterface.TAG_LENS_MODEL),
                    dateTimeOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                        ?: exif.getAttribute(ExifInterface.TAG_DATETIME),
                    exposureTime = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME),
                    fNumber = exif.getAttribute(ExifInterface.TAG_F_NUMBER),
                    iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY),
                    focalLength = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH),
                    gpsLatitude = latLong?.getOrNull(0),
                    gpsLongitude = latLong?.getOrNull(1),
                    software = exif.getAttribute(ExifInterface.TAG_SOFTWARE),
                    orientation = exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    ),
                    hasDeviceSerialOrOwner = serialOrOwner
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun extractHighResFrame(uri: Uri, timestampMs: Long): Bitmap = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            val pfd = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val f = File(uri.path!!)
                if (f.exists()) ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY) else null
            } else {
                context.contentResolver.openFileDescriptor(uri, "r")
            } ?: throw IOException("Unable to open file descriptor for $uri")
            pfd.use {
                retriever.setDataSource(it.fileDescriptor)
                val timeUs = (timestampMs.coerceAtLeast(0L)) * 1000L
                val bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                bitmap ?: throw IOException("Unable to decode video frame at ${timestampMs}ms")
            }
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private val IMAGE_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "gif", "bmp", "tif", "tiff", "dng"
        )

        fun isImageMedia(mimeType: String?, extension: String): Boolean {
            if (mimeType?.startsWith("image/", ignoreCase = true) == true) return true
            return extension.lowercase(Locale.US) in IMAGE_EXTENSIONS
        }

        fun friendlyCodecName(mime: String): String = when (mime.lowercase(Locale.US)) {
            "video/avc" -> "H.264 / AVC"
            "video/hevc" -> "H.265 / HEVC"
            "video/av01" -> "AV1"
            "video/x-vnd.on2.vp9" -> "VP9"
            "video/x-vnd.on2.vp8" -> "VP8"
            "video/mp4v-es" -> "MPEG-4 Part 2"
            "video/mpeg2" -> "MPEG-2"
            "video/3gpp" -> "H.263"
            "audio/mp4a-latm" -> "AAC"
            "audio/opus" -> "Opus"
            "audio/mpeg" -> "MP3"
            "audio/flac" -> "FLAC"
            "audio/vorbis" -> "Vorbis"
            "audio/raw" -> "PCM / WAV"
            "audio/ac3" -> "Dolby AC-3"
            "audio/eac3" -> "Dolby E-AC-3"
            "audio/true-hd" -> "Dolby TrueHD"
            "audio/vnd.dts", "audio/vnd.dts.hd" -> "DTS"
            else -> mime.substringAfter('/').uppercase(Locale.US)
        }
    }
}

private fun MediaFormat.getIntOrNull(key: String): Int? =
    if (containsKey(key)) runCatching { getInteger(key) }.getOrNull() else null

private fun MediaFormat.getNumberAsLongOrNull(key: String): Long? =
    if (containsKey(key)) {
        runCatching { getLong(key) }.getOrNull()
            ?: runCatching { getInteger(key).toLong() }.getOrNull()
    } else null

private fun MediaFormat.getNumberAsFloatOrNull(key: String): Float? =
    if (containsKey(key)) {
        runCatching { getFloat(key) }.getOrNull()
            ?: runCatching { getInteger(key).toFloat() }.getOrNull()
    } else null
