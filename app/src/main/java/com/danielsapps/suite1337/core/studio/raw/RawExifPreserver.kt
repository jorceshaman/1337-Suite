package com.danielsapps.suite1337.core.studio.raw

import androidx.exifinterface.media.ExifInterface
import java.io.File

/**
 * Safely copies camera capture EXIF tags from a RAW source file into an exported JPEG, WebP,
 * or PNG file while normalizing orientation to `ORIENTATION_NORMAL` and updating dimensions.
 */
object RawExifPreserver {

    private val CAMERA_TAGS = arrayOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_LENS_SPECIFICATION,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_SHUTTER_SPEED_VALUE,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_COLOR_SPACE,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_USER_COMMENT
    )

    private val GPS_TAGS = arrayOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP
    )

    /**
     * Copies EXIF metadata from [sourceFile] to [targetFile]. Failures on unsupported container
     * formats are caught safely without disrupting export.
     */
    fun copyCameraExif(
        sourceFile: File,
        targetFile: File,
        outputWidth: Int,
        outputHeight: Int,
        includeGps: Boolean = true
    ): Boolean = runCatching {
        if (!sourceFile.isFile || !targetFile.isFile) return@runCatching false
        val src = ExifInterface(sourceFile)
        val dst = ExifInterface(targetFile)

        CAMERA_TAGS.forEach { tag ->
            val value = src.getAttribute(tag)
            if (!value.isNullOrBlank()) {
                dst.setAttribute(tag, value)
            }
        }
        if (includeGps) {
            GPS_TAGS.forEach { tag ->
                val value = src.getAttribute(tag)
                if (!value.isNullOrBlank()) {
                    dst.setAttribute(tag, value)
                }
            }
        }

        // Pixels exported from RawDevelopEngine already have orientation baked in.
        dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        if (outputWidth > 0) {
            dst.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, outputWidth.toString())
            dst.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, outputWidth.toString())
        }
        if (outputHeight > 0) {
            dst.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, outputHeight.toString())
            dst.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, outputHeight.toString())
        }
        dst.setAttribute(ExifInterface.TAG_SOFTWARE, "1337 Suite RAW Develop")
        dst.saveAttributes()
        true
    }.getOrDefault(false)

    /**
     * Reads a compact human-readable camera EXIF badge summary (e.g., `Sony ILCE-7M4 • f/2.8 • 1/250s • ISO 400`).
     */
    fun readBadgeSummary(sourceFile: File): String? = runCatching {
        if (!sourceFile.isFile) return@runCatching null
        val exif = ExifInterface(sourceFile)
        val parts = mutableListOf<String>()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
        if (!model.isNullOrBlank()) parts.add(model)
        val focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, -1.0)
        if (focal > 0.0) parts.add("${focal.toInt()}mm")
        val fNum = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, -1.0)
        if (fNum > 0.0) parts.add("f/${String.format(java.util.Locale.US, "%.1f", fNum)}")
        val exp = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, -1.0)
        if (exp > 0.0) {
            parts.add(if (exp < 1.0) "1/${(1.0 / exp).toInt()}s" else "${String.format(java.util.Locale.US, "%.1f", exp)}s")
        }
        val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.trim()
        if (!iso.isNullOrBlank()) parts.add("ISO $iso")
        parts.takeIf { it.isNotEmpty() }?.joinToString(" • ")
    }.getOrNull()
}
