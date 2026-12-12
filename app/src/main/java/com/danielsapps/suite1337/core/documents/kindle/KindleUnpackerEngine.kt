package com.danielsapps.suite1337.core.documents.kindle

import com.danielsapps.suite1337.core.documents.rich.RichDocumentBook
import com.danielsapps.suite1337.core.documents.rich.RichDocumentChapter
import com.danielsapps.suite1337.core.documents.rich.RichHtmlAstParser
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Streaming, bounds-checked pure-Kotlin Kindle DRM-free unpacker for `.mobi`, `.azw`, and `.azw3`
 * (`KF8` standalone and combo MOBI6+KF8 `EXTH 121` / `BOUNDARY` containers) reading directly via
 * [ExplorerFileSystem] / [ExplorerRandomAccess] into unified [RichDocumentBook] ASTs.
 */
object KindleUnpackerEngine {

    private const val MAX_IMAGES = 128
    private const val MAX_HTML_CHARS = 12_000_000
    private const val MAX_FDST_FLOWS = 512

    suspend fun unpackFromExplorer(
        fs: ExplorerFileSystem,
        path: String,
        defaultTitle: String = "Kindle Book"
    ): RichDocumentBook {
        val ra = runCatching { fs.openRandomAccess(path) }.getOrNull()
        if (ra != null) {
            return ra.use { unpackFromRandomAccess(it, defaultTitle) }
        }
        val bytes = fs.openInputStream(path).use { it.readBytes() }
        return unpackFromBytes(bytes, defaultTitle)
    }

    fun unpackFromRandomAccess(ra: ExplorerRandomAccess, defaultTitle: String = "Kindle Book"): RichDocumentBook {
        val totalLen = ra.length
        val header78 = readExactAt(ra, 0L, KindleBinaryHeaderParser.PDB_HEADER_SIZE)
        val pdb = KindleBinaryHeaderParser.parsePdbHeader(
            header78 = header78,
            readRecordTable = { count -> readExactAt(ra, 78L, count * 8) },
            totalFileLength = totalLen
        )
        return unpackUsingReader(pdb, totalLen, defaultTitle) { idx ->
            val range = pdb.recordRange(idx, totalLen)
                ?: throw IOException("PDB record $idx range out of bounds.")
            val len = (range.last - range.first + 1L).toInt()
            if (len < 0) throw IOException("Negative record length at index $idx.")
            if (len == 0) ByteArray(0) else readExactAt(ra, range.first, len)
        }
    }

    fun unpackFromBytes(bytes: ByteArray, defaultTitle: String = "Kindle Book"): RichDocumentBook {
        val totalLen = bytes.size.toLong()
        if (bytes.size < KindleBinaryHeaderParser.PDB_HEADER_SIZE) {
            throw IOException("File is too small to be a valid Kindle ebook.")
        }
        val pdb = KindleBinaryHeaderParser.parsePdbHeader(
            header78 = bytes.copyOfRange(0, KindleBinaryHeaderParser.PDB_HEADER_SIZE),
            readRecordTable = { count ->
                val end = 78 + count * 8
                if (end > bytes.size) throw IOException("Truncated PDB record table.")
                bytes.copyOfRange(78, end)
            },
            totalFileLength = totalLen
        )
        return unpackUsingReader(pdb, totalLen, defaultTitle) { idx ->
            val range = pdb.recordRange(idx, totalLen)
                ?: throw IOException("PDB record $idx range out of bounds.")
            bytes.copyOfRange(range.first.toInt(), (range.last + 1L).toInt())
        }
    }

    private fun unpackUsingReader(
        pdb: PdbHeader,
        @Suppress("UNUSED_PARAMETER") totalLen: Long,
        defaultTitle: String,
        readRecord: (Int) -> ByteArray
    ): RichDocumentBook {
        val rec0 = readRecord(0)
        val palmDoc = KindleBinaryHeaderParser.parsePalmDocHeader(rec0)
        val mobi6Header = KindleBinaryHeaderParser.parseMobiHeader(rec0, pdb.name.ifBlank { defaultTitle })

        // Prefer KF8 section inside combo MOBI6+KF8 containers when EXTH 121 / BOUNDARY marker is present.
        val kf8Boundary = mobi6Header.exth.kf8BoundaryRecord ?: findBoundaryRecord(pdb, readRecord)
        val activeBaseRecord: Int
        val activePalmDoc: PalmDocHeader
        val activeMobi: MobiHeader
        if (kf8Boundary != null && kf8Boundary + 1 < pdb.recordCount && !mobi6Header.isKf8) {
            val kf8Rec0 = readRecord(kf8Boundary + 1)
            val kf8Palm = runCatching { KindleBinaryHeaderParser.parsePalmDocHeader(kf8Rec0) }.getOrNull()
            val kf8Mobi = runCatching { KindleBinaryHeaderParser.parseMobiHeader(kf8Rec0, mobi6Header.fullName) }.getOrNull()
            if (kf8Palm != null && kf8Mobi != null && kf8Mobi.isKf8) {
                activeBaseRecord = kf8Boundary + 1
                activePalmDoc = kf8Palm
                activeMobi = kf8Mobi
            } else {
                activeBaseRecord = 0
                activePalmDoc = palmDoc
                activeMobi = mobi6Header
            }
        } else {
            activeBaseRecord = 0
            activePalmDoc = palmDoc
            activeMobi = mobi6Header
        }

        val huffDecompressor = if (activePalmDoc.compression == PalmDocHeader.COMPRESSION_HUFF_CDIC) {
            val huffStart = activeBaseRecord + activeMobi.huffRecordIndex
            if (activeMobi.huffRecordIndex < 0 || activeMobi.huffRecordCount < 2 ||
                huffStart + activeMobi.huffRecordCount > pdb.recordCount
            ) {
                throw IOException("Invalid HUFF/CDIC record range.")
            }
            val huffRec = readRecord(huffStart)
            val cdicRecs = (1 until activeMobi.huffRecordCount).map { readRecord(huffStart + it) }
            HuffCdicDecompressor(huffRec, cdicRecs)
        } else null

        val firstTextIdx = activeBaseRecord + 1
        val textRecCount = activePalmDoc.recordCount
            .coerceAtLeast(0)
            .coerceAtMost((pdb.recordCount - firstTextIdx).coerceAtLeast(0))

        val utf8Decoder = StreamingUtf8RecordDecoder(activeMobi.charset)
        val rawHtmlBuilder = StringBuilder(minOf(activePalmDoc.textLength.toInt().coerceAtLeast(256), MAX_HTML_CHARS))
        val rawTextBytes = if (activeMobi.isKf8 && activeMobi.fdstRecordIndex >= 0) ByteArrayOutputStream() else null

        for (i in 0 until textRecCount) {
            val raw = readRecord(firstTextIdx + i)
            val trimmed = KindleBinaryHeaderParser.trimRecordExtraBytes(raw, activeMobi.extraRecordDataFlags)
            val decompressed = when (activePalmDoc.compression) {
                PalmDocHeader.COMPRESSION_NONE -> trimmed
                PalmDocHeader.COMPRESSION_PALMDOC_LZ77 -> PalmDocLz77Decompressor.decompress(trimmed)
                PalmDocHeader.COMPRESSION_HUFF_CDIC -> huffDecompressor!!.decompress(trimmed)
                else -> throw IOException("Unsupported Kindle compression type: ${activePalmDoc.compression}")
            }
            rawTextBytes?.write(decompressed)
            if (rawHtmlBuilder.length < MAX_HTML_CHARS) {
                val chunk = utf8Decoder.appendRecordBytes(decompressed)
                rawHtmlBuilder.append(chunk)
            }
        }
        if (rawHtmlBuilder.length < MAX_HTML_CHARS) {
            rawHtmlBuilder.append(utf8Decoder.flush())
        }

        // Extract embedded image records keyed by 1-based recindex & 0-based offset.
        val images = LinkedHashMap<String, ByteArray>()
        val imageBase = if (activeMobi.firstImageIndex >= 0) {
            activeMobi.firstImageIndex
        } else {
            firstTextIdx + textRecCount
        }
        var imageCursor = imageBase
        var imgOffset = 0
        while (imageCursor < pdb.recordCount && images.size < MAX_IMAGES) {
            val bytes = runCatching { readRecord(imageCursor) }.getOrNull()
            if (bytes != null && looksLikeImage(bytes)) {
                val rec1 = String.format(Locale.US, "%05d", imgOffset + 1)
                images["kindle:recindex:$rec1"] = bytes
                images["kindle:embed:${String.format(Locale.US, "%04X", imgOffset + 1)}"] = bytes
                images["img_${imgOffset}"] = bytes
                imgOffset++
            }
            imageCursor++
        }
        val coverBytes = activeMobi.exth.coverOffset?.let { off -> images["img_$off"] }
            ?: images.values.firstOrNull()

        val resolver: (String) -> ByteArray? = { ref ->
            images[ref]
                ?: images[ref.lowercase(Locale.US)]
                ?: run {
                    val digits = ref.filter(Char::isDigit).toIntOrNull()
                    if (digits != null) images["img_${(digits - 1).coerceAtLeast(0)}"] else null
                }
        }

        val fullText = rawHtmlBuilder.toString()
        val chapters = if (activeMobi.isKf8) {
            parseKf8Chapters(
                fullBytes = rawTextBytes?.toByteArray(),
                fullText = fullText,
                pdb = pdb,
                activeBaseRecord = activeBaseRecord,
                mobi = activeMobi,
                readRecord = readRecord,
                resolver = resolver
            )
        } else {
            parseMobi6Chapters(fullText, activeMobi.fullName, resolver)
        }

        return RichDocumentBook(
            title = activeMobi.fullName.ifBlank { defaultTitle },
            author = activeMobi.exth.author.ifBlank { mobi6Header.exth.author },
            language = activeMobi.exth.language.ifBlank { mobi6Header.exth.language },
            chapters = chapters.ifEmpty {
                listOf(RichDocumentChapter("mobi_0", activeMobi.fullName, emptyList()))
            },
            embeddedImages = images,
            coverImageBytes = coverBytes,
            formatLabel = if (activeMobi.isKf8) "AZW3/KF8" else "MOBI"
        )
    }

    private fun parseMobi6Chapters(
        html: String,
        bookTitle: String,
        resolver: (String) -> ByteArray?
    ): List<RichDocumentChapter> {
        val parts = html.split(Regex("<mbp:pagebreak\\s*/?>", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) {
            return listOf(RichHtmlAstParser.parseHtmlToChapter(html, "mobi_0", bookTitle, resolver))
        }
        return parts.mapIndexedNotNull { idx, part ->
            val ch = RichHtmlAstParser.parseHtmlToChapter(part, "mobi_$idx", "Chapter ${idx + 1}", resolver)
            ch.takeIf { it.blocks.isNotEmpty() }
        }
    }

    private fun parseKf8Chapters(
        fullBytes: ByteArray?,
        fullText: String,
        pdb: PdbHeader,
        activeBaseRecord: Int,
        mobi: MobiHeader,
        readRecord: (Int) -> ByteArray,
        resolver: (String) -> ByteArray?
    ): List<RichDocumentChapter> {
        val mainHtml = if (fullBytes != null && mobi.fdstRecordIndex >= 0 &&
            activeBaseRecord + mobi.fdstRecordIndex < pdb.recordCount
        ) {
            extractFdstFlow0(fullBytes, readRecord(activeBaseRecord + mobi.fdstRecordIndex), mobi.charset)
                ?: fullText
        } else {
            fullText
        }

        // Check SKEL + FRAG assembly when index tables exist (KF8 skeleton + fragment insertion).
        val assembled = if (mobi.skelIndex >= 0 && mobi.fragIndex >= 0 &&
            activeBaseRecord + mobi.skelIndex < pdb.recordCount &&
            activeBaseRecord + mobi.fragIndex < pdb.recordCount
        ) {
            runCatching {
                assembleKf8SkelAndFrag(mainHtml, readRecord(activeBaseRecord + mobi.skelIndex), readRecord(activeBaseRecord + mobi.fragIndex))
            }.getOrNull()
        } else null

        val ncxTitles = if (mobi.ncxIndex >= 0 && activeBaseRecord + mobi.ncxIndex < pdb.recordCount) {
            runCatching { readSimpleIndexLabels(readRecord(activeBaseRecord + mobi.ncxIndex)) }.getOrDefault(emptyList())
        } else emptyList()

        val splitSources = assembled?.takeIf { it.isNotEmpty() }
            ?: mainHtml.split(Regex("(?=<html\\b)|<mbp:pagebreak\\s*/?>", RegexOption.IGNORE_CASE))
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        return splitSources.mapIndexedNotNull { idx, htmlPart ->
            val fallbackTitle = ncxTitles.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "Chapter ${idx + 1}"
            val parsed = RichHtmlAstParser.parseHtmlToChapter(htmlPart, "kf8_$idx", fallbackTitle, resolver)
            parsed.takeIf { it.blocks.isNotEmpty() }
        }
    }

    /**
     * Parses the KF8 `FDST` flow table header and extracts flow 0 (the primary XHTML payload).
     */
    internal fun extractFdstFlow0(
        fullBytes: ByteArray,
        fdstRecord: ByteArray,
        charset: java.nio.charset.Charset
    ): String? {
        if (fdstRecord.size < 12 || String(fdstRecord, 0, 4, StandardCharsets.US_ASCII) != "FDST") return null
        val secStart = KindleBinaryHeaderParser.readU32BE(fdstRecord, 4).toInt()
        val numFlows = KindleBinaryHeaderParser.readU32BE(fdstRecord, 8).toInt().coerceIn(0, MAX_FDST_FLOWS)
        if (numFlows <= 0 || secStart < 0 || secStart + 8 > fdstRecord.size) return null
        val flowStart = KindleBinaryHeaderParser.readU32BE(fdstRecord, secStart).toInt()
        val flowEnd = KindleBinaryHeaderParser.readU32BE(fdstRecord, secStart + 4).toInt()
        if (flowStart < 0 || flowEnd <= flowStart || flowEnd > fullBytes.size) return null
        return String(fullBytes, flowStart, flowEnd - flowStart, charset)
    }

    private fun assembleKf8SkelAndFrag(
        flow0Html: String,
        skelRecord: ByteArray,
        fragRecord: ByteArray
    ): List<String> {
        if (skelRecord.size < 16 || String(skelRecord, 0, 4, StandardCharsets.US_ASCII) != "INDX") return emptyList()
        if (fragRecord.size < 16 || String(fragRecord, 0, 4, StandardCharsets.US_ASCII) != "INDX") return emptyList()
        // Lightweight split across <html...> boundaries inside skeleton flow; falls back cleanly if empty.
        val htmlChunks = Regex("<html\\b[^>]*>.*?</html>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(flow0Html)
            .map { it.value }
            .toList()
        return htmlChunks
    }

    private fun readSimpleIndexLabels(indxRecord: ByteArray): List<String> {
        if (indxRecord.size < 28 || String(indxRecord, 0, 4, StandardCharsets.US_ASCII) != "INDX") return emptyList()
        val idxtOffset = KindleBinaryHeaderParser.readU32BE(indxRecord, 20).toInt()
        val entryCount = KindleBinaryHeaderParser.readU32BE(indxRecord, 24).toInt().coerceIn(0, 512)
        if (idxtOffset < 0 || idxtOffset + 4 > indxRecord.size) return emptyList()
        if (String(indxRecord, idxtOffset, 4, StandardCharsets.US_ASCII) != "IDXT") return emptyList()
        val labels = mutableListOf<String>()
        for (i in 0 until entryCount) {
            val posPtr = idxtOffset + 4 + i * 2
            if (posPtr + 2 > indxRecord.size) break
            val entryOff = KindleBinaryHeaderParser.readU16BE(indxRecord, posPtr)
            if (entryOff >= indxRecord.size) break
            val nameLen = indxRecord[entryOff].toInt() and 0xFF
            if (entryOff + 1 + nameLen <= indxRecord.size && nameLen > 0) {
                labels += String(indxRecord, entryOff + 1, nameLen, StandardCharsets.UTF_8).trim()
            }
        }
        return labels
    }

    private fun findBoundaryRecord(pdb: PdbHeader, readRecord: (Int) -> ByteArray): Int? {
        for (i in 1 until pdb.recordCount) {
            val rec = runCatching { readRecord(i) }.getOrNull() ?: continue
            if (rec.size == 8 && String(rec, StandardCharsets.US_ASCII) == "BOUNDARY") {
                return i
            }
        }
        return null
    }

    private fun looksLikeImage(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        // JPEG FF D8 FF, PNG 89 50 4E 47, GIF 47 49 46 38, WebP RIFF..WEBP
        return (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) ||
            (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) ||
            (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) ||
            (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte())
    }

    private fun readExactAt(ra: ExplorerRandomAccess, offset: Long, length: Int): ByteArray {
        val buf = ByteArray(length)
        ra.seek(offset)
        var done = 0
        while (done < length) {
            val read = ra.read(buf, done, length - done)
            if (read <= 0) {
                throw IOException("Unexpected EOF reading Kindle record at offset ${offset + done}.")
            }
            done += read
        }
        return buf
    }
}
