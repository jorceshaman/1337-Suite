package com.danielsapps.suite1337.core.media

import android.net.Uri
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

data class MotionPhotoProbe(
    val isMotionPhoto: Boolean,
    val videoOffsetBytes: Long = -1L,
    val videoLengthBytes: Long = 0L,
    val stillLengthBytes: Long = 0L
)

/**
 * Detects and extracts embedded MP4 clips from Android Motion Photos / Live Photos
 * (Google Pixel `MicroVideo` / `MotionPhoto`, Samsung `MotionPhoto_Data`) without
 * re-encoding either the video stream or the JPEG still image.
 */
class MotionPhotoExtractor(
    private val storage: ScopedMediaStorage
) {

    suspend fun probe(uri: Uri): MotionPhotoProbe = withContext(Dispatchers.IO) {
        val ext = storage.resolveExtension(uri, "")
        if (ext !in setOf("jpg", "jpeg")) {
            return@withContext MotionPhotoProbe(isMotionPhoto = false)
        }
        val scratch = try {
            storage.copyUriToScratchFile(uri, "mp_probe", "jpg")
        } catch (_: Throwable) {
            return@withContext MotionPhotoProbe(isMotionPhoto = false)
        }
        try {
            probeFile(scratch)
        } finally {
            scratch.delete()
        }
    }

    suspend fun extractEmbeddedVideo(uri: Uri): Uri = withContext(Dispatchers.IO) {
        val name = storage.resolveDisplayName(uri)
        val scratchIn = storage.copyUriToScratchFile(uri, "mp_in", "jpg")
        val scratchOut = storage.createScratchFile("mp_vid", "mp4")
        try {
            val info = probeFile(scratchIn)
            if (!info.isMotionPhoto || info.videoOffsetBytes <= 0L) {
                throw IOException("This JPEG does not contain an embedded Motion Photo video clip.")
            }
            scratchIn.inputStream().use { input ->
                var skipped = 0L
                while (skipped < info.videoOffsetBytes) {
                    val s = input.skip(info.videoOffsetBytes - skipped)
                    if (s <= 0L) break
                    skipped += s
                }
                scratchOut.outputStream().use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            storage.commitScratchFile(
                scratchFile = scratchOut,
                explicitTargetUri = null,
                suggestedBaseName = "${name.substringBeforeLast('.')}_motion",
                extension = "mp4",
                mimeType = "video/mp4"
            )
        } finally {
            scratchIn.delete()
            scratchOut.delete()
        }
    }

    suspend fun saveCleanStillPhoto(uri: Uri): Uri = withContext(Dispatchers.IO) {
        val name = storage.resolveDisplayName(uri)
        val scratchIn = storage.copyUriToScratchFile(uri, "mp_still_in", "jpg")
        val scratchOut = storage.createScratchFile("mp_still_out", "jpg")
        try {
            val info = probeFile(scratchIn)
            if (!info.isMotionPhoto || info.stillLengthBytes <= 0L) {
                throw IOException("This JPEG does not have an embedded trailing video payload to strip.")
            }
            scratchIn.inputStream().use { input ->
                scratchOut.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var remaining = info.stillLengthBytes
                    while (remaining > 0L) {
                        val toRead = minOf(remaining, buf.size.toLong()).toInt()
                        val read = input.read(buf, 0, toRead)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        remaining -= read
                    }
                }
            }
            storage.commitScratchFile(
                scratchFile = scratchOut,
                explicitTargetUri = null,
                suggestedBaseName = "${name.substringBeforeLast('.')}_still",
                extension = "jpg",
                mimeType = "image/jpeg"
            )
        } finally {
            scratchIn.delete()
            scratchOut.delete()
        }
    }

    companion object {
        private val FTYP_BYTES = byteArrayOf(0x66, 0x74, 0x79, 0x70) // "ftyp"
        private val MICRO_VIDEO_REGEX = Regex("""MicroVideoOffset="(\d+)"""")
        private val ITEM_LENGTH_REGEX = Regex("""Mime="video/mp4"[^>]*?Length="(\d+)"""")
        private val ITEM_LENGTH_REV_REGEX = Regex("""Length="(\d+)"[^>]*?Mime="video/mp4"""")

        fun probeFile(file: File): MotionPhotoProbe {
            val totalLen = file.length()
            if (!file.exists() || totalLen < 4096L) {
                return MotionPhotoProbe(isMotionPhoto = false)
            }

            // 1. Check JPEG magic
            val bytes = if (totalLen <= 40L * 1024L * 1024L) {
                file.readBytes()
            } else {
                // Guard against massive files; scan header + binary ftyp search via streaming
                return probeLargeFile(file)
            }

            if (bytes.size < 16 ||
                (bytes[0].toInt() and 0xFF) != 0xFF ||
                (bytes[1].toInt() and 0xFF) != 0xD8
            ) {
                return MotionPhotoProbe(isMotionPhoto = false)
            }

            // 2. Check XMP metadata in the first 128 KB for exact Pixel / MotionPhoto V2 offset
            val headerProbeLen = minOf(bytes.size, 128 * 1024)
            val headerText = String(bytes, 0, headerProbeLen, Charsets.ISO_8859_1)
            val xmpVideoLen = MICRO_VIDEO_REGEX.find(headerText)?.groupValues?.getOrNull(1)?.toLongOrNull()
                ?: ITEM_LENGTH_REGEX.find(headerText)?.groupValues?.getOrNull(1)?.toLongOrNull()
                ?: ITEM_LENGTH_REV_REGEX.find(headerText)?.groupValues?.getOrNull(1)?.toLongOrNull()

            if (xmpVideoLen != null && xmpVideoLen in 1024L until (totalLen - 1024L)) {
                val offset = (totalLen - xmpVideoLen).toInt()
                if (offset + 8 < bytes.size && matchesFtypAt(bytes, offset + 4)) {
                    val stillEnd = findJpegEoiBefore(bytes, offset) ?: offset
                    return MotionPhotoProbe(
                        isMotionPhoto = true,
                        videoOffsetBytes = offset.toLong(),
                        videoLengthBytes = totalLen - offset,
                        stillLengthBytes = stillEnd.toLong()
                    )
                }
            }

            // 3. Fallback: scan binary payload for an MP4 `ftyp` box after offset 1024
            var i = 1024
            while (i + 8 < bytes.size) {
                if (matchesFtypAt(bytes, i + 4)) {
                    val boxSize = ((bytes[i].toInt() and 0xFF) shl 24) or
                        ((bytes[i + 1].toInt() and 0xFF) shl 16) or
                        ((bytes[i + 2].toInt() and 0xFF) shl 8) or
                        (bytes[i + 3].toInt() and 0xFF)
                    if (boxSize in 16..128) {
                        val stillEnd = findJpegEoiBefore(bytes, i) ?: i
                        return MotionPhotoProbe(
                            isMotionPhoto = true,
                            videoOffsetBytes = i.toLong(),
                            videoLengthBytes = totalLen - i,
                            stillLengthBytes = stillEnd.toLong()
                        )
                    }
                }
                i++
            }

            return MotionPhotoProbe(isMotionPhoto = false)
        }

        private fun probeLargeFile(file: File): MotionPhotoProbe {
            val totalLen = file.length()
            val buf = ByteArray(64 * 1024)
            var fileOffset = 0L
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    for (i in 0..(read - 8)) {
                        if (fileOffset + i >= 1024L && matchesFtypAt(buf, i + 4)) {
                            val boxSize = ((buf[i].toInt() and 0xFF) shl 24) or
                                ((buf[i + 1].toInt() and 0xFF) shl 16) or
                                ((buf[i + 2].toInt() and 0xFF) shl 8) or
                                (buf[i + 3].toInt() and 0xFF)
                            if (boxSize in 16..128) {
                                val mp4Offset = fileOffset + i
                                return MotionPhotoProbe(
                                    isMotionPhoto = true,
                                    videoOffsetBytes = mp4Offset,
                                    videoLengthBytes = totalLen - mp4Offset,
                                    stillLengthBytes = mp4Offset
                                )
                            }
                        }
                    }
                    fileOffset += read
                }
            }
            return MotionPhotoProbe(isMotionPhoto = false)
        }

        private fun matchesFtypAt(bytes: ByteArray, idx: Int): Boolean {
            if (idx < 0 || idx + 4 > bytes.size) return false
            return bytes[idx] == FTYP_BYTES[0] &&
                bytes[idx + 1] == FTYP_BYTES[1] &&
                bytes[idx + 2] == FTYP_BYTES[2] &&
                bytes[idx + 3] == FTYP_BYTES[3]
        }

        private fun findJpegEoiBefore(bytes: ByteArray, limitOffset: Int): Int? {
            val start = (limitOffset - 2).coerceAtMost(bytes.size - 2)
            val floor = (limitOffset - 65_536).coerceAtLeast(0)
            for (i in start downTo floor) {
                if ((bytes[i].toInt() and 0xFF) == 0xFF && (bytes[i + 1].toInt() and 0xFF) == 0xD9) {
                    return i + 2
                }
            }
            return null
        }
    }
}
