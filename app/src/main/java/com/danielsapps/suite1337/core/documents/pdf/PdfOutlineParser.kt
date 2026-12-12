package com.danielsapps.suite1337.core.documents.pdf

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.zip.InflaterInputStream

/**
 * Pure-Kotlin PDF outline / bookmark tree parser.
 *
 * Supports both classic PDF xref tables and PDF 1.5+ FlateDecode `/Type /XRef` / `/ObjStm`
 * compressed object streams, resolves `/Pages` `/Kids` object-ID-to-page-index mappings, and
 * traverses `/Outlines` (`/First`, `/Next`, `/Title`, `/Dest`, `/A << /S /GoTo /D ... >>`)
 * safely with cycle guards and bounded memory limits.
 */
object PdfOutlineParser {

    private const val MAX_FILE_BYTES_IN_MEMORY = 16 * 1024 * 1024
    private const val MAX_OUTLINE_NODES = 1000
    private const val MAX_DEPTH = 12

    fun parseFromFile(file: File): List<PdfOutlineNode> {
        if (!file.isFile || file.length() <= 0L) return emptyList()
        return runCatching {
            val bytes = if (file.length() <= MAX_FILE_BYTES_IN_MEMORY) {
                file.readBytes()
            } else {
                // Sample head + tail? Skip full load for huge PDFs to preserve RAM.
                val head = ByteArray(1024 * 1024)
                val tail = ByteArray(2 * 1024 * 1024)
                RandomAccessFile(file, "r").use { raf ->
                    raf.readFully(head)
                    raf.seek((file.length() - tail.size).coerceAtLeast(0L))
                    raf.readFully(tail)
                }
                head + tail
            }
            parseFromBytes(bytes)
        }.getOrDefault(emptyList())
    }

    fun parseFromBytes(pdfBytes: ByteArray): List<PdfOutlineNode> {
        if (pdfBytes.size < 32) return emptyList()
        val text = String(pdfBytes, StandardCharsets.ISO_8859_1)
        val objects = HashMap<Int, String>(256)

        // 1. Collect classic indirect objects (`N G obj ... endobj`)
        extractClassicObjects(pdfBytes, text, objects)

        // 2. Find Root catalog object ID from trailer or XRef stream
        val rootObjId = findRootObjectId(text, objects) ?: return emptyList()
        val catalog = objects[rootObjId] ?: return emptyList()

        // 3. Collect ordered page object IDs from /Pages /Kids tree
        val pagesRootId = extractRef(catalog, "/Pages")
        val pageIdToIndex = HashMap<Int, Int>()
        if (pagesRootId != null) {
            val visitedPages = HashSet<Int>()
            collectPageIds(pagesRootId, objects, visitedPages, pageIdToIndex)
        }

        // 4. Find /Outlines dictionary
        val outlinesId = extractRef(catalog, "/Outlines") ?: return emptyList()
        val outlinesDict = objects[outlinesId] ?: return emptyList()
        val firstId = extractRef(outlinesDict, "/First") ?: return emptyList()

        val visited = HashSet<Int>()
        val counter = intArrayOf(0)
        return walkOutlineSiblings(firstId, depth = 0, objects, pageIdToIndex, visited, counter)
    }

    private fun extractClassicObjects(
        pdfBytes: ByteArray,
        latin1: String,
        out: MutableMap<Int, String>
    ) {
        val objPattern = Regex("""(?<!\d)(\d+)\s+\d+\s+obj\b""")
        val matches = objPattern.findAll(latin1)
        val objStreamCandidates = ArrayList<Pair<Int, Int>>()

        for (match in matches) {
            val objId = match.groupValues[1].toIntOrNull() ?: continue
            val contentStart = match.range.last + 1
            val endObjIdx = latin1.indexOf("endobj", startIndex = contentStart)
            if (endObjIdx < 0) continue
            val body = latin1.substring(contentStart, endObjIdx)
            out[objId] = body
            if (body.contains("/Type") && body.contains("/ObjStm") && body.contains("/FlateDecode")) {
                val streamKw = body.indexOf("stream")
                if (streamKw >= 0) {
                    var dataStart = contentStart + streamKw + 6
                    if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\r'.code.toByte()) dataStart++
                    if (dataStart < pdfBytes.size && pdfBytes[dataStart] == '\n'.code.toByte()) dataStart++
                    val endStreamIdx = latin1.indexOf("endstream", startIndex = dataStart)
                    if (endStreamIdx > dataStart) {
                        val firstOffset = extractInt(body, "/First") ?: 0
                        val nCount = extractInt(body, "/N") ?: 0
                        if (nCount in 1..500 && firstOffset > 0) {
                            runCatching {
                                val raw = inflateStream(pdfBytes, dataStart, endStreamIdx)
                                if (raw != null) {
                                    unpackObjectStream(raw, firstOffset, nCount, out)
                                }
                            }
                        }
                    }
                }
            }
            if (objStreamCandidates.size > 200) break
        }
    }

    private fun inflateStream(pdfBytes: ByteArray, start: Int, endExclusive: Int): String? {
        var end = endExclusive
        while (end > start && (pdfBytes[end - 1] == '\n'.code.toByte() || pdfBytes[end - 1] == '\r'.code.toByte())) {
            end--
        }
        val slice = pdfBytes.copyOfRange(start, end)
        if (slice.isEmpty()) return null
        return runCatching {
            InflaterInputStream(slice.inputStream()).use { inf ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (total < 4 * 1024 * 1024) {
                    val r = inf.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    total += r
                }
                String(out.toByteArray(), StandardCharsets.ISO_8859_1)
            }
        }.getOrNull()
    }

    private fun unpackObjectStream(
        inflated: String,
        firstOffset: Int,
        nCount: Int,
        out: MutableMap<Int, String>
    ) {
        if (firstOffset >= inflated.length) return
        val headerTokens = inflated.substring(0, firstOffset).trim().split(Regex("\\s+"))
        val pairs = ArrayList<Pair<Int, Int>>(nCount)
        var i = 0
        while (i + 1 < headerTokens.size && pairs.size < nCount) {
            val id = headerTokens[i].toIntOrNull()
            val relOffset = headerTokens[i + 1].toIntOrNull()
            if (id != null && relOffset != null) {
                pairs.add(id to (firstOffset + relOffset))
            }
            i += 2
        }
        for (idx in pairs.indices) {
            val (id, start) = pairs[idx]
            val end = if (idx + 1 < pairs.size) pairs[idx + 1].second else inflated.length
            if (start in 0 until end && end <= inflated.length) {
                out.putIfAbsent(id, inflated.substring(start, end))
            }
        }
    }

    private fun findRootObjectId(latin1: String, objects: Map<Int, String>): Int? {
        val rootMatches = Regex("""/Root\s+(\d+)\s+\d+\s+R""").findAll(latin1).toList()
        rootMatches.lastOrNull()?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return objects.entries.firstOrNull { (_, body) ->
            Regex("""/Type\s*/Catalog\b""").containsMatchIn(body)
        }?.key
    }

    private fun collectPageIds(
        nodeId: Int,
        objects: Map<Int, String>,
        visited: MutableSet<Int>,
        out: MutableMap<Int, Int>
    ) {
        if (!visited.add(nodeId) || out.size > 10_000) return
        val dict = objects[nodeId] ?: return
        val kidsMatch = Regex("""/Kids\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(dict)
        if (kidsMatch != null) {
            val refPattern = Regex("""(\d+)\s+\d+\s+R""")
            for (m in refPattern.findAll(kidsMatch.groupValues[1])) {
                val childId = m.groupValues[1].toIntOrNull() ?: continue
                collectPageIds(childId, objects, visited, out)
            }
        } else if (Regex("""/Type\s*/Page\b""").containsMatchIn(dict)) {
            out.putIfAbsent(nodeId, out.size)
        }
    }

    private fun walkOutlineSiblings(
        startId: Int,
        depth: Int,
        objects: Map<Int, String>,
        pageIdToIndex: Map<Int, Int>,
        visited: MutableSet<Int>,
        counter: IntArray
    ): List<PdfOutlineNode> {
        if (depth > MAX_DEPTH) return emptyList()
        val nodes = mutableListOf<PdfOutlineNode>()
        var currentId: Int? = startId
        while (currentId != null && counter[0] < MAX_OUTLINE_NODES) {
            if (!visited.add(currentId)) break
            val dict = objects[currentId] ?: break
            val title = extractTitle(dict).ifBlank { "Section" }
            val pageIndex = resolveDestinationPageIndex(dict, objects, pageIdToIndex)
            counter[0]++

            val firstChildId = extractRef(dict, "/First")
            val children = if (firstChildId != null) {
                walkOutlineSiblings(firstChildId, depth + 1, objects, pageIdToIndex, visited, counter)
            } else {
                emptyList()
            }
            if (pageIndex != null || children.isNotEmpty()) {
                nodes.add(
                    PdfOutlineNode(
                        title = title,
                        pageIndex = pageIndex ?: children.firstOrNull()?.pageIndex ?: 0,
                        depth = depth,
                        children = children
                    )
                )
            }
            currentId = extractRef(dict, "/Next")
        }
        return nodes
    }

    private fun resolveDestinationPageIndex(
        dict: String,
        objects: Map<Int, String>,
        pageIdToIndex: Map<Int, Int>
    ): Int? {
        // Direct /Dest [ 12 0 R /XYZ ... ]
        Regex("""/Dest\s*\[\s*(\d+)\s+\d+\s+R""").find(dict)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { pageId ->
            pageIdToIndex[pageId]?.let { return it }
        }
        // /A << /S /GoTo /D [ 12 0 R ... ] >>
        Regex("""/D\s*\[\s*(\d+)\s+\d+\s+R""").find(dict)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { pageId ->
            pageIdToIndex[pageId]?.let { return it }
        }
        // Indirect action dictionary /A 15 0 R
        extractRef(dict, "/A")?.let { actionId ->
            val actionDict = objects[actionId]
            if (actionDict != null) {
                Regex("""/D\s*\[\s*(\d+)\s+\d+\s+R""").find(actionDict)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { pageId ->
                    pageIdToIndex[pageId]?.let { return it }
                }
            }
        }
        return null
    }

    private fun extractRef(dict: String, key: String): Int? =
        Regex("""${Regex.escape(key)}\s+(\d+)\s+\d+\s+R""").find(dict)?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun extractInt(dict: String, key: String): Int? =
        Regex("""${Regex.escape(key)}\s+(-?\d+)\b""").find(dict)?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun extractTitle(dict: String): String {
        val idx = dict.indexOf("/Title")
        if (idx < 0) return ""
        var p = idx + 6
        while (p < dict.length && dict[p].isWhitespace()) p++
        if (p >= dict.length) return ""
        return when (dict[p]) {
            '(' -> decodeLiteralString(dict, p)
            '<' -> decodeHexString(dict, p)
            else -> ""
        }
    }

    private fun decodeLiteralString(src: String, openParenIndex: Int): String {
        val bytes = ByteArrayOutputStream()
        var p = openParenIndex + 1
        var depth = 1
        while (p < src.length && depth > 0) {
            val c = src[p++]
            when (c) {
                '\\' -> {
                    if (p >= src.length) break
                    when (val esc = src[p++]) {
                        'n' -> bytes.write('\n'.code)
                        'r' -> bytes.write('\r'.code)
                        't' -> bytes.write('\t'.code)
                        'b' -> bytes.write('\b'.code)
                        'f' -> bytes.write(0x0C)
                        '(', ')', '\\' -> bytes.write(esc.code)
                        '\r' -> if (p < src.length && src[p] == '\n') p++
                        '\n' -> Unit
                        in '0'..'7' -> {
                            var oct = esc - '0'
                            repeat(2) {
                                if (p < src.length && src[p] in '0'..'7') {
                                    oct = (oct shl 3) + (src[p++] - '0')
                                }
                            }
                            bytes.write(oct and 0xFF)
                        }
                        else -> bytes.write(esc.code)
                    }
                }
                '(' -> {
                    depth++
                    bytes.write('('.code)
                }
                ')' -> {
                    depth--
                    if (depth > 0) bytes.write(')'.code)
                }
                else -> bytes.write(c.code and 0xFF)
            }
        }
        return decodePdfTextBytes(bytes.toByteArray())
    }

    private fun decodeHexString(src: String, openAngleIndex: Int): String {
        val end = src.indexOf('>', startIndex = openAngleIndex + 1)
        if (end < 0) return ""
        val hex = src.substring(openAngleIndex + 1, end).filter { !it.isWhitespace() }
        val padded = if (hex.length % 2 == 1) "${hex}0" else hex
        val out = ByteArray(padded.length / 2)
        for (i in out.indices) {
            out[i] = padded.substring(i * 2, i * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
        return decodePdfTextBytes(out)
    }

    private fun decodePdfTextBytes(raw: ByteArray): String {
        if (raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()) {
            return String(raw, 2, raw.size - 2, StandardCharsets.UTF_16BE).trim()
        }
        if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) {
            return String(raw, 3, raw.size - 3, StandardCharsets.UTF_8).trim()
        }
        return String(raw, StandardCharsets.ISO_8859_1).trim()
    }
}
