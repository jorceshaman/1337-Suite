package com.danielsapps.suite1337.core.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

data class ReferenceCodecHeaders(
    val mimeType: String,
    val isHevc: Boolean,
    val fps: Int,
    val parameterSetsAnnexB: ByteArray
)

data class ElementaryStreamExtractionResult(
    val elementaryFile: File,
    val isHevc: Boolean,
    val fps: Int,
    val extractedNalCount: Int
)

/**
 * Recovers unfinalized / missing-`moov` MP4 or MOV recordings (e.g. camera crash or battery
 * death mid-recording) by:
 * 1. Reading codec parameter sets (`csd-0`, `csd-1`, `csd-2` — H.264 SPS/PPS or HEVC VPS/SPS/PPS)
 *    and frame rate from a healthy reference video shot on the same device.
 * 2. Locating the `mdat` payload inside the broken file and walking length-prefixed AVCC/HVCC
 *    NAL units (or raw Annex-B start codes), filtering valid video slices.
 * 3. Writing a clean Annex-B `.h264` / `.h265` elementary stream to scratch storage so
 *    [FfmpegEngine] can mux it into a clean, seekable `.mp4` container.
 */
class UnfinalizedMp4Recoverer(
    private val context: Context,
    private val storage: ScopedMediaStorage
) {

    suspend fun extractVideoElementaryStream(
        brokenFile: File,
        referenceVideoUri: Uri
    ): ElementaryStreamExtractionResult = withContext(Dispatchers.IO) {
        val headers = extractReferenceHeaders(referenceVideoUri)
        val ext = if (headers.isHevc) "h265" else "h264"
        val outFile = storage.createScratchFile("recovered_es", ext)

        try {
            val (mdatStart, mdatEnd) = findMdatRange(brokenFile)
            val nalCount = scanMdatToAnnexB(
                brokenFile = brokenFile,
                mdatStart = mdatStart,
                mdatEnd = mdatEnd,
                headers = headers,
                outputFile = outFile
            )
            if (nalCount < 2 || outFile.length() < 512L) {
                throw IOException(
                    "Could not locate valid ${if (headers.isHevc) "HEVC" else "H.264"} video frames inside mdat. " +
                        "Ensure the reference video was recorded with the same camera app and resolution."
                )
            }
            ElementaryStreamExtractionResult(
                elementaryFile = outFile,
                isHevc = headers.isHevc,
                fps = headers.fps,
                extractedNalCount = nalCount
            )
        } catch (t: Throwable) {
            outFile.delete()
            throw t
        }
    }

    private fun extractReferenceHeaders(referenceVideoUri: Uri): ReferenceCodecHeaders {
        val extractor = MediaExtractor()
        try {
            storage.openReadPfd(referenceVideoUri)?.use { pfd ->
                extractor.setDataSource(pfd.fileDescriptor)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime == MediaFormat.MIMETYPE_VIDEO_AVC || mime == MediaFormat.MIMETYPE_VIDEO_HEVC) {
                        val isHevc = mime == MediaFormat.MIMETYPE_VIDEO_HEVC
                        val fps = runCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE) }
                            .getOrNull()?.takeIf { it in 10..120 } ?: 30
                        val csdBytes = buildList {
                            listOf("csd-0", "csd-1", "csd-2").forEach { key ->
                                if (format.containsKey(key)) {
                                    format.getByteBuffer(key)?.let { buf ->
                                        val dup = buf.duplicate()
                                        dup.rewind()
                                        val arr = ByteArray(dup.remaining())
                                        dup.get(arr)
                                        if (arr.isNotEmpty()) add(arr)
                                    }
                                }
                            }
                        }
                        val annexB = normalizeCsdToAnnexB(csdBytes)
                        if (annexB.isEmpty()) {
                            throw IOException("Reference video did not expose codec parameter sets (SPS/PPS).")
                        }
                        return ReferenceCodecHeaders(
                            mimeType = mime,
                            isHevc = isHevc,
                            fps = fps,
                            parameterSetsAnnexB = annexB
                        )
                    }
                }
            } ?: throw IOException("Unable to open reference video.")
            throw IOException("Reference video must contain an H.264 (AVC) or H.265 (HEVC) video track.")
        } finally {
            runCatching { extractor.release() }
        }
    }

    companion object {
        private val ANNEX_B_START_CODE = byteArrayOf(0x00, 0x00, 0x00, 0x01)
        private const val MAX_REASONABLE_NAL_BYTES = 8 * 1024 * 1024 // 8 MB max single NAL unit

        internal fun normalizeCsdToAnnexB(buffers: List<ByteArray>): ByteArray {
            val out = ByteArrayOutputStream()
            for (buf in buffers) {
                if (hasStartCodePrefix(buf)) {
                    out.write(buf)
                } else {
                    out.write(ANNEX_B_START_CODE)
                    out.write(buf)
                }
            }
            return out.toByteArray()
        }

        private fun hasStartCodePrefix(data: ByteArray): Boolean {
            if (data.size >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() &&
                data[2] == 0.toByte() && data[3] == 1.toByte()
            ) return true
            if (data.size >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() &&
                data[2] == 1.toByte()
            ) return true
            return false
        }

        internal fun findMdatRange(file: File): Pair<Long, Long> {
            val fileLen = file.length()
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                val header = ByteArray(16)
                while (pos + 8L <= fileLen) {
                    raf.seek(pos)
                    val read = raf.read(header, 0, 8)
                    if (read < 8) break
                    val size32 = ByteBuffer.wrap(header, 0, 4).int.toLong() and 0xFFFFFFFFL
                    val type = String(header, 4, 4, Charsets.US_ASCII)

                    val (boxSize, headerLen) = when (size32) {
                        0L -> (fileLen - pos) to 8L // Unfinalized box extending to EOF!
                        1L -> {
                            if (pos + 16L > fileLen) break
                            raf.readFully(header, 8, 8)
                            val size64 = ByteBuffer.wrap(header, 8, 8).long
                            (if (size64 <= 0L) fileLen - pos else size64) to 16L
                        }
                        else -> size32 to 8L
                    }

                    if (type == "mdat") {
                        val dataStart = pos + headerLen
                        val dataEnd = if (size32 == 0L || pos + boxSize > fileLen) fileLen else pos + boxSize
                        return dataStart to dataEnd
                    }
                    if (boxSize < 8L) break
                    pos += boxSize
                }
            }
            // Fallback: scan entire file after typical 32-byte ftyp header
            return minOf(32L, fileLen) to fileLen
        }

        internal fun isValidVideoNalHeader(firstByte: Int, isHevc: Boolean): Boolean {
            return if (!isHevc) {
                // H.264: forbidden_zero_bit == 0, nal_unit_type in 1..12 (1=non-IDR, 5=IDR, 6=SEI, 7=SPS, 8=PPS, 9=AUD)
                val forbidden = (firstByte and 0x80) != 0
                val nalType = firstByte and 0x1F
                !forbidden && nalType in setOf(1, 5, 6, 7, 8, 9)
            } else {
                // HEVC: forbidden_zero_bit == 0, nal_unit_type = (b0 >> 1) & 0x3F
                val forbidden = (firstByte and 0x80) != 0
                val nalType = (firstByte shr 1) and 0x3F
                !forbidden && (nalType in 0..9 || nalType in 16..21 || nalType in 32..35 || nalType in 39..40)
            }
        }

        internal fun isKeyframeNal(firstByte: Int, isHevc: Boolean): Boolean {
            return if (!isHevc) {
                (firstByte and 0x1F) == 5 // IDR slice
            } else {
                val nalType = (firstByte shr 1) and 0x3F
                nalType in 16..21 // BLA / IDR / CRA IRAP pictures
            }
        }

        internal fun scanMdatToAnnexB(
            brokenFile: File,
            mdatStart: Long,
            mdatEnd: Long,
            headers: ReferenceCodecHeaders,
            outputFile: File
        ): Int {
            var nalCount = 0
            var wroteInitialHeaders = false
            val copyBuf = ByteArray(64 * 1024)

            RandomAccessFile(brokenFile, "r").use { raf ->
                BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
                    var pos = mdatStart
                    val prefix = ByteArray(5)

                    while (pos + 5L < mdatEnd) {
                        raf.seek(pos)
                        val r = raf.read(prefix, 0, 5)
                        if (r < 5) break

                        val nalLen = ((prefix[0].toInt() and 0xFF) shl 24) or
                            ((prefix[1].toInt() and 0xFF) shl 16) or
                            ((prefix[2].toInt() and 0xFF) shl 8) or
                            (prefix[3].toInt() and 0xFF)
                        val nalHeader = prefix[4].toInt() and 0xFF

                        if (nalLen in 2..MAX_REASONABLE_NAL_BYTES &&
                            pos + 4L + nalLen <= mdatEnd &&
                            isValidVideoNalHeader(nalHeader, headers.isHevc)
                        ) {
                            // Inject reference SPS/PPS (and VPS) before the first NAL and before every keyframe
                            if (!wroteInitialHeaders || isKeyframeNal(nalHeader, headers.isHevc)) {
                                out.write(headers.parameterSetsAnnexB)
                                wroteInitialHeaders = true
                            }
                            out.write(ANNEX_B_START_CODE)
                            raf.seek(pos + 4L)
                            var remaining = nalLen
                            while (remaining > 0) {
                                val toRead = minOf(remaining, copyBuf.size)
                                val got = raf.read(copyBuf, 0, toRead)
                                if (got <= 0) break
                                out.write(copyBuf, 0, got)
                                remaining -= got
                            }
                            nalCount++
                            pos += 4L + nalLen
                        } else {
                            // Interleaved audio packet (e.g. AAC/PCM) or corrupt gap: advance byte-by-byte / small step
                            pos += 1L
                        }
                    }
                    out.flush()
                }
            }
            return nalCount
        }
    }
}
