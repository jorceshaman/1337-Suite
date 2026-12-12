package com.danielsapps.suite1337.core.media

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Locale

data class MagicSniffResult(
    val detectedExtension: String?,
    val detectedMime: String?,
    val isImage: Boolean,
    val isVideo: Boolean,
    val isAudio: Boolean,
    val label: String,
    val labelUiText: UiText = UiText.DynamicString(label)
)

/**
 * Pure magic-byte signature sniffer and image EOF trailer verifier.
 * Used by [MediaJobRouter] salvage, [MediaRepairScreen], and [MediaHealthScanner].
 */
object MediaMagicSniffer {

    fun sniffBytes(header: ByteArray): MagicSniffResult {
        if (header.size < 4) {
            return MagicSniffResult(
                null, null, isImage = false, isVideo = false, isAudio = false,
                label = "Unknown / Truncated",
                labelUiText = UiText.StringResource(R.string.sniff_unknown_truncated)
            )
        }

        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF

        // JPEG: FF D8 FF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
            return MagicSniffResult("jpg", "image/jpeg", true, false, false, "JPEG", UiText.StringResource(R.string.sniff_jpeg))
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (header.size >= 8 && b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 &&
            (header[4].toInt() and 0xFF) == 0x0D && (header[5].toInt() and 0xFF) == 0x0A
        ) {
            return MagicSniffResult("png", "image/png", true, false, false, "PNG", UiText.StringResource(R.string.sniff_png))
        }
        // GIF87a / GIF89a
        if (header.size >= 6 && b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) {
            return MagicSniffResult("gif", "image/gif", true, false, false, "GIF", UiText.StringResource(R.string.sniff_gif))
        }
        // RIFF containers: WEBP, WAV, AVI
        if (header.size >= 12 && b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) {
            val fourCc = String(header, 8, 4, Charsets.US_ASCII)
            return when (fourCc) {
                "WEBP" -> MagicSniffResult("webp", "image/webp", true, false, false, "WebP", UiText.StringResource(R.string.sniff_webp))
                "WAVE" -> MagicSniffResult("wav", "audio/wav", false, false, true, "WAV", UiText.StringResource(R.string.sniff_wav))
                "AVI " -> MagicSniffResult("avi", "video/x-msvideo", false, true, false, "AVI", UiText.StringResource(R.string.sniff_avi))
                else -> MagicSniffResult(null, null, false, false, false, "RIFF ($fourCc)", UiText.StringResource(R.string.sniff_riff_other, fourCc))
            }
        }
        // JPEG XL: naked codestream (FF 0A) or ISOBMFF container (00 00 00 0C 4A 58 4C 20)
        if ((b0 == 0xFF && b1 == 0x0A) ||
            (header.size >= 12 && b0 == 0x00 && b1 == 0x00 && b2 == 0x00 && b3 == 0x0C &&
                header[4].toInt() == 0x4A && header[5].toInt() == 0x58 && header[6].toInt() == 0x4C && header[7].toInt() == 0x20)
        ) {
            return MagicSniffResult("jxl", "image/jxl", true, false, false, "JPEG XL", UiText.StringResource(R.string.sniff_jxl))
        }
        // TIFF: II*\0 (little endian) or MM\0* (big endian)
        if ((b0 == 0x49 && b1 == 0x49 && b2 == 0x2A && b3 == 0x00) ||
            (b0 == 0x4D && b1 == 0x4D && b2 == 0x00 && b3 == 0x2A)
        ) {
            return MagicSniffResult("tiff", "image/tiff", true, false, false, "TIFF", UiText.StringResource(R.string.sniff_tiff))
        }
        // PSD: 8BPS
        if (b0 == 0x38 && b1 == 0x42 && b2 == 0x50 && b3 == 0x53) {
            return MagicSniffResult("psd", "image/vnd.adobe.photoshop", true, false, false, "PSD", UiText.StringResource(R.string.sniff_psd))
        }
        // QOI: qoif
        if (b0 == 0x71 && b1 == 0x6F && b2 == 0x69 && b3 == 0x66) {
            return MagicSniffResult("qoi", "image/qoi", true, false, false, "QOI", UiText.StringResource(R.string.sniff_qoi))
        }
        // BMP: BM
        if (b0 == 0x42 && b1 == 0x4D) {
            return MagicSniffResult("bmp", "image/bmp", true, false, false, "BMP", UiText.StringResource(R.string.sniff_bmp))
        }
        // ISO Base Media (ftyp at offset 4): HEIC, AVIF, MP4, MOV, M4A
        if (header.size >= 12 &&
            header[4].toInt() == 0x66 && header[5].toInt() == 0x74 &&
            header[6].toInt() == 0x79 && header[7].toInt() == 0x70
        ) {
            val brand = String(header, 8, 4, Charsets.US_ASCII).lowercase(Locale.US)
            return when {
                brand in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1") ->
                    MagicSniffResult("heic", "image/heic", true, false, false, "HEIC/HEIF", UiText.StringResource(R.string.sniff_heic))
                brand in setOf("avif", "avis") ->
                    MagicSniffResult("avif", "image/avif", true, false, false, "AVIF", UiText.StringResource(R.string.sniff_avif))
                brand.startsWith("qt") ->
                    MagicSniffResult("mov", "video/quicktime", false, true, false, "QuickTime MOV", UiText.StringResource(R.string.sniff_mov))
                brand in setOf("m4a ", "m4b ", "m4p ") ->
                    MagicSniffResult("m4a", "audio/mp4", false, false, true, "M4A Audio", UiText.StringResource(R.string.sniff_m4a))
                else ->
                    MagicSniffResult("mp4", "video/mp4", false, true, false, "MP4", UiText.StringResource(R.string.sniff_mp4))
            }
        }
        // Matroska / WebM EBML header: 1A 45 DF A3
        if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) {
            val headerStr = String(header, Charsets.ISO_8859_1)
            return if (headerStr.contains("webm", ignoreCase = true)) {
                MagicSniffResult("webm", "video/webm", false, true, false, "WebM", UiText.StringResource(R.string.sniff_webm))
            } else {
                MagicSniffResult("mkv", "video/x-matroska", false, true, false, "Matroska MKV", UiText.StringResource(R.string.sniff_mkv))
            }
        }
        // FLV: FLV\x01
        if (b0 == 0x46 && b1 == 0x4C && b2 == 0x56) {
            return MagicSniffResult("flv", "video/x-flv", false, true, false, "FLV", UiText.StringResource(R.string.sniff_flv))
        }
        // ASF / WMV / WMA: 30 26 B2 75
        if (b0 == 0x30 && b1 == 0x26 && b2 == 0xB2 && b3 == 0x75) {
            return MagicSniffResult("wmv", "video/x-ms-wmv", false, true, false, "WMV/ASF", UiText.StringResource(R.string.sniff_wmv))
        }
        // FLAC: fLaC
        if (b0 == 0x66 && b1 == 0x4C && b2 == 0x61 && b3 == 0x43) {
            return MagicSniffResult("flac", "audio/flac", false, false, true, "FLAC", UiText.StringResource(R.string.sniff_flac))
        }
        // OGG / Opus: OggS
        if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) {
            return MagicSniffResult("ogg", "audio/ogg", false, false, true, "OGG / Opus", UiText.StringResource(R.string.sniff_ogg))
        }
        // MP3: ID3 tag or MPEG sync word (FF FB / FF F3 / FF F2)
        if ((b0 == 0x49 && b1 == 0x44 && b2 == 0x33) ||
            (b0 == 0xFF && (b1 and 0xE0) == 0xE0)
        ) {
            return MagicSniffResult("mp3", "audio/mpeg", false, false, true, "MP3", UiText.StringResource(R.string.sniff_mp3))
        }
        // Standard MIDI: MThd
        if (b0 == 0x4D && b1 == 0x54 && b2 == 0x68 && b3 == 0x64) {
            return MagicSniffResult("mid", "audio/midi", false, false, true, "MIDI", UiText.StringResource(R.string.sniff_midi))
        }
        // FastTracker II Extended Module (.xm): "Extended Module:"
        if (header.size >= 16 && String(header, 0, 16, Charsets.US_ASCII) == "Extended Module:") {
            return MagicSniffResult("xm", "audio/x-xm", false, false, true, "XM Tracker", UiText.StringResource(R.string.sniff_xm))
        }
        // Impulse Tracker (.it): "IMPM"
        if (b0 == 0x49 && b1 == 0x4D && b2 == 0x50 && b3 == 0x4D) {
            return MagicSniffResult("it", "audio/x-it", false, false, true, "IT Tracker", UiText.StringResource(R.string.sniff_it))
        }
        // Scream Tracker 3 (.s3m): "SCRM" at offset 44
        if (header.size >= 48 &&
            header[44].toInt() == 0x53 && header[45].toInt() == 0x43 &&
            header[46].toInt() == 0x52 && header[47].toInt() == 0x4D
        ) {
            return MagicSniffResult("s3m", "audio/x-s3m", false, false, true, "S3M Tracker", UiText.StringResource(R.string.sniff_s3m))
        }
        // Kindle / Mobipocket / PalmDOC ("BOOKMOBI" or "TEXtREAd" at offset 60..67)
        if (header.size >= 68) {
            val pdbMagic = String(header, 60, 8, Charsets.US_ASCII)
            if (pdbMagic == "BOOKMOBI" || pdbMagic == "TEXtREAd") {
                return MagicSniffResult("mobi", "application/x-mobipocket-ebook", false, false, false, "Kindle / MOBI")
            }
        }

        return MagicSniffResult(null, null, false, false, false, "Unrecognized Header", UiText.StringResource(R.string.sniff_unrecognized))
    }

    fun sniffStream(stream: InputStream): MagicSniffResult {
        val buf = ByteArray(72)
        var total = 0
        while (total < buf.size) {
            val read = stream.read(buf, total, buf.size - total)
            if (read <= 0) break
            total += read
        }
        if (total <= 0) {
            return MagicSniffResult(null, null, false, false, false, "Empty", UiText.StringResource(R.string.sniff_empty))
        }
        return sniffBytes(buf.copyOf(total))
    }

    fun sniffFile(file: File): MagicSniffResult {
        if (!file.exists() || file.length() == 0L) {
            return MagicSniffResult(null, null, false, false, false, "Empty (0 bytes)", UiText.StringResource(R.string.sniff_empty_zero_bytes))
        }
        return file.inputStream().use(::sniffStream)
    }

    /**
     * Checks whether a JPEG or PNG file contains its expected end-of-file marker
     * (`0xFFD9` anywhere near the JPEG tail — allowing Motion Photo trailing video — or `IEND` for PNG).
     */
    fun hasValidImageTrailer(file: File, detectedExt: String?): Boolean {
        if (!file.exists() || file.length() < 16L) return false
        return when (detectedExt?.lowercase(Locale.US)) {
            "jpg", "jpeg" -> {
                // Check last 64 bytes first (fast path for normal JPEGs); if absent, check if it's a Motion Photo with FFD9 before ftyp
                val len = file.length()
                val tailLen = minOf(len, 64L).toInt()
                val tail = ByteArray(tailLen)
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(len - tailLen)
                    raf.readFully(tail)
                }
                if (containsJpegEoi(tail)) return true
                // Motion photos embed MP4 after FFD9; scan first 8 MB boundary or look for ftyp box
                if (containsFourCcNearTail(file, "ftyp")) return true
                false
            }
            "png" -> {
                val len = file.length()
                val tailLen = minOf(len, 64L).toInt()
                val tail = ByteArray(tailLen)
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(len - tailLen)
                    raf.readFully(tail)
                }
                String(tail, Charsets.ISO_8859_1).contains("IEND")
            }
            else -> true
        }
    }

    fun extensionsCompatible(fileExt: String, detectedExt: String?): Boolean {
        if (detectedExt.isNullOrBlank()) return true
        val a = normalizeExt(fileExt)
        val b = normalizeExt(detectedExt)
        if (a == b) return true
        // Common compatible pairs (e.g., MP4/M4A/MOV/3GP, HEIC/HEIF, TIFF/DNG)
        val compatibleGroups = listOf(
            setOf("jpg", "jpeg"),
            setOf("heic", "heif"),
            setOf("tif", "tiff", "dng", "arw", "cr2", "nef", "orf", "rw2"),
            setOf("mp4", "m4v", "m4a", "mov", "3gp"),
            setOf("mkv", "webm"),
            setOf("ogg", "opus", "oga")
        )
        return compatibleGroups.any { a in it && b in it }
    }

    private fun normalizeExt(ext: String): String = ext.trimStart('.').lowercase(Locale.US)

    private fun containsJpegEoi(bytes: ByteArray): Boolean {
        for (i in 0 until bytes.size - 1) {
            if ((bytes[i].toInt() and 0xFF) == 0xFF && (bytes[i + 1].toInt() and 0xFF) == 0xD9) {
                return true
            }
        }
        return false
    }

    private fun containsFourCcNearTail(file: File, fourCc: String): Boolean {
        val target = fourCc.toByteArray(Charsets.US_ASCII)
        val scanLimit = minOf(file.length(), 16L * 1024L * 1024L)
        val chunk = ByteArray(64 * 1024)
        var offset = 0L
        file.inputStream().use { input ->
            while (offset < scanLimit) {
                val read = input.read(chunk)
                if (read <= 0) break
                for (i in 0..(read - target.size)) {
                    if (chunk[i] == target[0] && chunk[i + 1] == target[1] &&
                        chunk[i + 2] == target[2] && chunk[i + 3] == target[3]
                    ) {
                        return true
                    }
                }
                offset += read
            }
        }
        return false
    }
}
