package com.danielsapps.suite1337.core.share

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Strips GPS coordinates, camera/lens serial numbers, maker notes, owner names, and unique IDs
 * from temporary external-share copies without re-encoding image pixels or Ultra HDR gainmaps.
 */
object ShareExifScrubber {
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
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_BODY_SERIAL_NUMBER,
        ExifInterface.TAG_LENS_SERIAL_NUMBER,
        ExifInterface.TAG_CAMERA_OWNER_NAME,
        ExifInterface.TAG_MAKER_NOTE,
        ExifInterface.TAG_IMAGE_UNIQUE_ID,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT
    )

    suspend fun scrubCopyForShare(
        context: Context,
        sourceUri: Uri,
        displayName: String,
        mimeType: String
    ): Uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "smart_share").apply { mkdirs() }
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US).ifBlank {
            when {
                mimeType.startsWith("video/") -> "mp4"
                mimeType.contains("png") -> "png"
                mimeType.contains("webp") -> "webp"
                else -> "jpg"
            }
        }
        val cleanBase = displayName.substringBeforeLast('.').ifBlank { "shared" }
        val outFile = File(dir, "${cleanBase}_clean_${System.nanoTime()}.$ext")
        try {
            if (mimeType.startsWith("video/")) {
                val srcTemp = File(dir, "scrub_vid_in_${System.nanoTime()}.$ext")
                try {
                    context.contentResolver.openInputStream(sourceUri)?.use { inp ->
                        srcTemp.outputStream().use { out -> inp.copyTo(out) }
                    } ?: return@withContext sourceUri
                    val args = arrayOf(
                        "-y", "-i", srcTemp.absolutePath,
                        "-map", "0", "-map_metadata", "-1", "-c", "copy",
                        outFile.absolutePath
                    )
                    val sess = FfmpegCancelableRunner.executeArguments(args)
                    if (!ReturnCode.isSuccess(sess.returnCode) || !outFile.isFile || outFile.length() == 0L) {
                        return@withContext sourceUri
                    }
                } finally {
                    runCatching { srcTemp.delete() }
                }
            } else if (mimeType.startsWith("image/")) {
                context.contentResolver.openInputStream(sourceUri)?.use { inp ->
                    outFile.outputStream().use { out -> inp.copyTo(out) }
                } ?: return@withContext sourceUri
                runCatching {
                    val exif = ExifInterface(outFile.absolutePath)
                    SENSITIVE_EXIF_TAGS.forEach { tag -> exif.setAttribute(tag, null) }
                    exif.saveAttributes()
                }
            } else {
                return@withContext sourceUri
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        } catch (_: Throwable) {
            runCatching { outFile.delete() }
            sourceUri
        }
    }
}
