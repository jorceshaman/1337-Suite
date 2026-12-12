package com.danielsapps.suite1337.core.ai.enhancer

import android.content.Context
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

/**
 * Extended EXIF + ICC Color Profile metadata engine for JPEG, PNG (`eXIf` / `iCCP`), and WebP (`EXIF` / `ICCP`).
 * - Copies capture timestamps, camera/lens/exposure/ISO tags, artist/copyright, and color-space tags.
 * - Optional GPS tag copying (scrubbed automatically when [preserveGps] is false).
 * - Updates pixel dimensions (`TAG_IMAGE_WIDTH`/`LENGTH` & `TAG_PIXEL_X/Y_DIMENSION`) and normalizes
 *   `TAG_ORIENTATION` to `ORIENTATION_NORMAL` since enhanced outputs are saved upright.
 */
object ExtendedExifMetadataCodec {

    fun applyExtendedMetadata(
        context: Context?,
        sourceUri: Uri?,
        targetFile: File,
        format: EnhancerOutputFormat,
        outputWidth: Int,
        outputHeight: Int,
        preserveExif: Boolean,
        preserveGps: Boolean,
        preExtractedIccProfile: ByteArray? = null
    ): Long? {
        val streamProvider: () -> InputStream? = {
            if (context != null && sourceUri != null) {
                runCatching { context.contentResolver.openInputStream(sourceUri) }.getOrNull()
            } else null
        }
        return applyExtendedMetadata(
            sourceStreamProvider = streamProvider,
            targetFile = targetFile,
            format = format,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            preserveExif = preserveExif,
            preserveGps = preserveGps,
            preExtractedIccProfile = preExtractedIccProfile
        )
    }

    fun applyExtendedMetadata(
        sourceStreamProvider: () -> InputStream?,
        targetFile: File,
        format: EnhancerOutputFormat,
        outputWidth: Int,
        outputHeight: Int,
        preserveExif: Boolean,
        preserveGps: Boolean,
        preExtractedIccProfile: ByteArray? = null
    ): Long? {
        if (!preserveExif) {
            runCatching { ImageFormatTranscoder.scrubSensitiveExifTags(targetFile) }
            return null
        }

        val iccProfile = preExtractedIccProfile ?: runCatching {
            sourceStreamProvider()?.use { extractIccProfile(it) }
        }.getOrNull()

        var dateTakenMs: Long? = null

        runCatching {
            val srcExif = sourceStreamProvider()?.use { ExifInterface(it) }
            if (srcExif != null) {
                val dstExif = ExifInterface(targetFile.absolutePath)
                for (tag in EXTENDED_EXIF_TAGS) {
                    val value = srcExif.getAttribute(tag)
                    if (!value.isNullOrBlank()) {
                        dstExif.setAttribute(tag, value)
                    }
                }
                if (preserveGps) {
                    for (tag in GPS_EXIF_TAGS) {
                        val value = srcExif.getAttribute(tag)
                        if (!value.isNullOrBlank()) {
                            dstExif.setAttribute(tag, value)
                        }
                    }
                } else {
                    for (tag in GPS_EXIF_TAGS) {
                        dstExif.setAttribute(tag, null)
                    }
                }
                dstExif.setAttribute(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL.toString()
                )
                dstExif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, outputWidth.toString())
                dstExif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, outputHeight.toString())
                dstExif.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, outputWidth.toString())
                dstExif.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, outputHeight.toString())
                dstExif.saveAttributes()

                dateTakenMs = parseExifDateMs(
                    srcExif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                        ?: srcExif.getAttribute(ExifInterface.TAG_DATETIME)
                )
            }
        }

        if (iccProfile != null && iccProfile.isNotEmpty()) {
            runCatching {
                injectIccProfileIfMissing(targetFile, format, iccProfile)
            }
        }

        return dateTakenMs
    }

    fun extractIccProfileBytes(imageBytes: ByteArray): ByteArray? {
        if (imageBytes.size < 12) return null
        return when {
            // JPEG SOI 0xFF 0xD8
            imageBytes[0] == 0xFF.toByte() && imageBytes[1] == 0xD8.toByte() ->
                extractJpegIccProfile(imageBytes)
            // PNG signature 89 50 4E 47
            imageBytes[0] == 0x89.toByte() && imageBytes[1] == 0x50.toByte() &&
                imageBytes[2] == 0x4E.toByte() && imageBytes[3] == 0x47.toByte() ->
                extractPngIccProfile(imageBytes)
            // WebP RIFF....WEBP
            imageBytes[0] == 'R'.code.toByte() && imageBytes[1] == 'I'.code.toByte() &&
                imageBytes[8] == 'W'.code.toByte() && imageBytes[9] == 'E'.code.toByte() ->
                extractWebpIccProfile(imageBytes)
            else -> null
        }
    }

    /** ICC profiles live in the container header (JPEG APP2 / PNG iCCP / WebP ICCP), so a bounded prefix is enough. */
    const val ICC_SCAN_LIMIT_BYTES: Int = 8 * 1024 * 1024
    private const val MAX_ICC_INFLATED_BYTES: Int = 16 * 1024 * 1024

    /** Extracts an embedded ICC profile by reading at most [limit] bytes of [stream] (never the whole image). */
    fun extractIccProfile(stream: InputStream, limit: Int = ICC_SCAN_LIMIT_BYTES): ByteArray? =
        extractIccProfileBytes(readPrefix(stream, limit))

    internal fun readPrefix(stream: InputStream, limit: Int): ByteArray =
        com.danielsapps.suite1337.core.storage.BoundedStreams.readPrefix(stream, limit)

    /** Replace the first [consumedBytes] of a file with [replacementHead]; the remainder is copied verbatim. */
    internal class IccSplice(val consumedBytes: Int, val replacementHead: ByteArray)

    /**
     * Injects [iccProfile] into [targetFile] when it has none. Only the header is held in memory;
     * the pixel payload is streamed into a sibling temp file and atomically swapped in.
     */
    fun injectIccProfileIfMissing(
        targetFile: File,
        format: EnhancerOutputFormat,
        iccProfile: ByteArray
    ) {
        if (iccProfile.isEmpty() || !targetFile.isFile) return
        val totalLen = targetFile.length()
        val head = targetFile.inputStream().use { readPrefix(it, ICC_SCAN_LIMIT_BYTES) }
        if (extractIccProfileBytes(head) != null) return

        val splice = when (format) {
            EnhancerOutputFormat.JPEG -> buildJpegIccSplice(head, iccProfile)
            EnhancerOutputFormat.PNG -> buildPngIccSplice(head, iccProfile)
            EnhancerOutputFormat.WEBP -> buildWebpIccSplice(head, totalLen, iccProfile)
        } ?: return

        val tmp = File(targetFile.parentFile, targetFile.name + ".icc.tmp")
        try {
            tmp.outputStream().buffered(64 * 1024).use { out ->
                out.write(splice.replacementHead)
                targetFile.inputStream().use { input ->
                    var toSkip = splice.consumedBytes.toLong()
                    while (toSkip > 0) {
                        val skipped = input.skip(toSkip)
                        if (skipped <= 0) {
                            if (input.read() < 0) break
                            toSkip--
                        } else {
                            toSkip -= skipped
                        }
                    }
                    input.copyTo(out, 64 * 1024)
                }
            }
            java.nio.file.Files.move(
                tmp.toPath(),
                targetFile.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING
            )
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun extractJpegIccProfile(bytes: ByteArray): ByteArray? {
        val segments = sortedMapOf<Int, ByteArray>()
        var pos = 2
        while (pos + 4 <= bytes.size) {
            if (bytes[pos] != 0xFF.toByte()) break
            while (pos < bytes.size && bytes[pos] == 0xFF.toByte()) pos++
            if (pos >= bytes.size) break
            val marker = bytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xDA || marker == 0xD9) break // SOS / EOI
            if (marker == 0x00 || marker in 0xD0..0xD7) continue
            if (pos + 2 > bytes.size) break
            val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            val dataStart = pos + 2
            val dataEnd = pos + segLen
            if (segLen < 2 || dataEnd > bytes.size) break
            if (marker == 0xE2 && segLen >= 16) {
                val sig = String(bytes, dataStart, 12, Charsets.US_ASCII)
                if (sig == "ICC_PROFILE\u0000") {
                    val seqNo = bytes[dataStart + 12].toInt() and 0xFF
                    segments[seqNo] = bytes.copyOfRange(dataStart + 14, dataEnd)
                }
            }
            pos = dataEnd
        }
        if (segments.isEmpty()) return null
        val out = ByteArrayOutputStream()
        segments.values.forEach { out.write(it) }
        return out.toByteArray()
    }

    internal fun buildJpegIccSplice(bytes: ByteArray, icc: ByteArray): IccSplice? {
        if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return null
        val maxChunkData = 65519
        val totalChunks = (icc.size + maxChunkData - 1) / maxChunkData
        if (totalChunks > 255) return null

        val out = ByteArrayOutputStream(icc.size + 64)
        out.write(bytes, 0, 2) // SOI

        var offset = 0
        for (chunkIdx in 1..totalChunks) {
            val chunkSize = minOf(maxChunkData, icc.size - offset)
            val segLen = 2 + 14 + chunkSize
            out.write(0xFF)
            out.write(0xE2)
            out.write((segLen ushr 8) and 0xFF)
            out.write(segLen and 0xFF)
            out.write("ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII))
            out.write(chunkIdx)
            out.write(totalChunks)
            out.write(icc, offset, chunkSize)
            offset += chunkSize
        }
        return IccSplice(consumedBytes = 2, replacementHead = out.toByteArray())
    }

    private fun extractPngIccProfile(bytes: ByteArray): ByteArray? {
        var pos = 8
        while (pos + 12 <= bytes.size) {
            val len = ByteBuffer.wrap(bytes, pos, 4).order(ByteOrder.BIG_ENDIAN).int
            val type = String(bytes, pos + 4, 4, Charsets.US_ASCII)
            val dataStart = pos + 8
            val nextPos = dataStart + len + 4
            if (len < 0 || nextPos > bytes.size) break
            if (type == "iCCP") {
                var nulIdx = dataStart
                while (nulIdx < dataStart + len && bytes[nulIdx] != 0.toByte()) nulIdx++
                val compStart = nulIdx + 2
                if (compStart < dataStart + len) {
                    val inf = Inflater()
                    try {
                        inf.setInput(bytes, compStart, (dataStart + len) - compStart)
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(4096)
                        while (!inf.finished()) {
                            val r = inf.inflate(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            // Decompression-bomb guard: real ICC profiles are far below this cap.
                            if (out.size() > MAX_ICC_INFLATED_BYTES) return null
                        }
                        return out.toByteArray().takeIf { it.isNotEmpty() }
                    } finally {
                        inf.end()
                    }
                }
            }
            pos = nextPos
        }
        return null
    }

    internal fun buildPngIccSplice(bytes: ByteArray, icc: ByteArray): IccSplice? {
        if (bytes.size < 33) return null
        val ihdrTotal = 8 + 4 + 4 + 13 + 4 // PNG sig + IHDR chunk (25 bytes)
        val iccpPayload = ByteArrayOutputStream(icc.size + 32).apply {
            write("ICC Profile".toByteArray(Charsets.ISO_8859_1))
            write(0)
            write(0)
            DeflaterOutputStream(this, Deflater(Deflater.DEFAULT_COMPRESSION)).use { it.write(icc) }
        }.toByteArray()

        val out = ByteArrayOutputStream(ihdrTotal + iccpPayload.size + 12)
        out.write(bytes, 0, ihdrTotal)

        val typeBytes = "iCCP".toByteArray(Charsets.US_ASCII)
        val lenBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(iccpPayload.size).array()
        out.write(lenBuf)
        out.write(typeBytes)
        out.write(iccpPayload)
        val crc = CRC32().apply {
            update(typeBytes)
            update(iccpPayload)
        }.value.toInt()
        out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(crc).array())

        return IccSplice(consumedBytes = ihdrTotal, replacementHead = out.toByteArray())
    }

    private fun extractWebpIccProfile(bytes: ByteArray): ByteArray? {
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val tag = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val dataStart = pos + 8
            val paddedSize = size + (size and 1)
            if (size < 0 || dataStart + size > bytes.size) break
            if (tag == "ICCP") {
                return bytes.copyOfRange(dataStart, dataStart + size)
            }
            pos = dataStart + paddedSize
        }
        return null
    }

    internal fun buildWebpIccSplice(bytes: ByteArray, totalFileLength: Long, icc: ByteArray): IccSplice? {
        if (bytes.size < 30) return null
        // Check if VP8X chunk exists as first chunk after WEBP header
        val firstTag = String(bytes, 12, 4, Charsets.US_ASCII)
        if (firstTag != "VP8X") {
            return null // Keep WebP container structurally intact if extended VP8X header wasn't generated
        }
        val iccChunkLen = 8 + icc.size + (icc.size and 1)
        val newRiffPayload = totalFileLength - 8 + iccChunkLen
        if (newRiffPayload > 0xFFFFFFFFL) return null

        val out = ByteArrayOutputStream(30 + iccChunkLen)
        out.write(bytes, 0, 30) // RIFF + WEBP + 18-byte VP8X chunk
        val headBytes = out.toByteArray()
        // Set ICC flag (bit 5 = 0x20) in VP8X flags byte at offset 20
        headBytes[20] = (headBytes[20].toInt() or 0x20).toByte()
        ByteBuffer.wrap(headBytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(newRiffPayload.toInt())

        val result = ByteArrayOutputStream(30 + iccChunkLen)
        result.write(headBytes)
        result.write("ICCP".toByteArray(Charsets.US_ASCII))
        result.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(icc.size).array())
        result.write(icc)
        if ((icc.size and 1) != 0) result.write(0)
        return IccSplice(consumedBytes = 30, replacementHead = result.toByteArray())
    }

    private fun parseExifDateMs(raw: String?): Long? {
        val clean = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val fmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getDefault()
            }
            fmt.parse(clean)?.time
        }.getOrNull()
    }

    val EXTENDED_EXIF_TAGS = listOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_LENS_SPECIFICATION,
        ExifInterface.TAG_BODY_SERIAL_NUMBER,
        ExifInterface.TAG_LENS_SERIAL_NUMBER,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_MAX_APERTURE_VALUE,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_SHUTTER_SPEED_VALUE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_EXPOSURE_MODE,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_BRIGHTNESS_VALUE,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_SCENE_CAPTURE_TYPE,
        ExifInterface.TAG_CONTRAST,
        ExifInterface.TAG_SATURATION,
        ExifInterface.TAG_SHARPNESS,
        ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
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
        ExifInterface.TAG_IMAGE_DESCRIPTION,
        ExifInterface.TAG_USER_COMMENT,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_COLOR_SPACE,
        ExifInterface.TAG_GAMMA,
        ExifInterface.TAG_WHITE_POINT,
        ExifInterface.TAG_PRIMARY_CHROMATICITIES
    )

    val GPS_EXIF_TAGS = listOf(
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
        ExifInterface.TAG_GPS_SPEED_REF
    )
}
