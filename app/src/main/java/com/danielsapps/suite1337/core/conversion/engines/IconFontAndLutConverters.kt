package com.danielsapps.suite1337.core.conversion.engines

import com.danielsapps.suite1337.core.studio.color.Lut3dParser
import com.danielsapps.suite1337.core.studio.color.Lut3dTable
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.cbrt
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-JVM binary codecs for:
 * - Multi-size `.ico` (`16`–`256px` PNG-in-ICO `ICONDIR` + `ICONDIRENTRY`) & macOS `.icns` (`icp4`..`ic08`)
 * - `.ttf` / `.otf` <-> `.woff` v1 (44-byte header, zlib per-table compression, SFNT checksum/padding) + `.ttc` collection unpacker
 * - `.cube` <-> `.3dl` <-> HaldCLUT `.png` (pure-Kotlin 24-bit RGB PNG encoder/decoder).
 */
object IconFontAndLutConverters {

    // ---- Multi-size ICO & ICNS ----

    fun buildIcoFromPngFrames(frames: List<Pair<Int, ByteArray>>): ByteArray {
        val sorted = frames
            .filter { (size, data) -> size in 1..256 && data.isNotEmpty() }
            .sortedBy { it.first }
        if (sorted.isEmpty()) throw IOException("No valid icon frames to write into ICO.")

        val headerSize = 6 + sorted.size * 16
        val bos = ByteArrayOutputStream(headerSize + sorted.sumOf { it.second.size })
        val header = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN)
        header.putShort(0) // Reserved
        header.putShort(1) // Type = 1 (ICO)
        header.putShort(sorted.size.toShort())

        var offset = headerSize
        for ((size, png) in sorted) {
            val dimByte = if (size >= 256) 0 else size
            header.put(dimByte.toByte()) // Width
            header.put(dimByte.toByte()) // Height
            header.put(0) // Color palette count
            header.put(0) // Reserved
            header.putShort(1) // Color planes
            header.putShort(32) // Bits per pixel
            header.putInt(png.size)
            header.putInt(offset)
            offset += png.size
        }
        bos.write(header.array())
        for ((_, png) in sorted) bos.write(png)
        return bos.toByteArray()
    }

    fun extractLargestImageFromIco(icoBytes: ByteArray): ByteArray {
        if (icoBytes.size < 22) throw IOException("ICO file is truncated.")
        val bb = ByteBuffer.wrap(icoBytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = bb.getShort(2).toInt() and 0xFFFF
        val count = bb.getShort(4).toInt() and 0xFFFF
        if (type != 1 || count <= 0) throw IOException("Invalid ICO header.")

        var bestOffset = 0
        var bestSize = 0
        var bestDim = -1
        for (i in 0 until count) {
            val base = 6 + i * 16
            if (base + 16 > icoBytes.size) break
            val w = bb.get(base).toInt() and 0xFF
            val dim = if (w == 0) 256 else w
            val size = bb.getInt(base + 8)
            val offset = bb.getInt(base + 12)
            if (offset >= 0 && size > 0 && offset + size <= icoBytes.size && dim > bestDim) {
                bestDim = dim; bestOffset = offset; bestSize = size
            }
        }
        if (bestSize <= 0) throw IOException("No icon payload found in ICO.")
        return icoBytes.copyOfRange(bestOffset, bestOffset + bestSize)
    }

    fun buildIcnsFromPngFrames(frames: List<Pair<Int, ByteArray>>): ByteArray {
        val typeBySize = mapOf(16 to "icp4", 32 to "icp5", 64 to "icp6", 128 to "ic07", 256 to "ic08", 512 to "ic09")
        val chunks = frames.mapNotNull { (size, data) ->
            val tag = typeBySize[size] ?: return@mapNotNull null
            tag to data
        }
        if (chunks.isEmpty()) throw IOException("No matching ICNS sizes (16/32/64/128/256/512).")
        val totalLen = 8 + chunks.sumOf { 8 + it.second.size }
        val bb = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)
        bb.put("icns".toByteArray(StandardCharsets.US_ASCII))
        bb.putInt(totalLen)
        for ((tag, data) in chunks) {
            bb.put(tag.toByteArray(StandardCharsets.US_ASCII))
            bb.putInt(8 + data.size)
            bb.put(data)
        }
        return bb.array()
    }

    fun extractLargestImageFromIcns(icnsBytes: ByteArray): ByteArray {
        if (icnsBytes.size < 16 || String(icnsBytes, 0, 4, StandardCharsets.US_ASCII) != "icns") {
            throw IOException("Invalid ICNS header.")
        }
        val bb = ByteBuffer.wrap(icnsBytes).order(ByteOrder.BIG_ENDIAN)
        var pos = 8
        var best: ByteArray? = null
        while (pos + 8 <= icnsBytes.size) {
            val tag = String(icnsBytes, pos, 4, StandardCharsets.US_ASCII)
            val len = bb.getInt(pos + 4)
            if (len < 8 || pos + len > icnsBytes.size) break
            if (tag in setOf("icp4", "icp5", "icp6", "ic07", "ic08", "ic09", "ic10")) {
                val payload = icnsBytes.copyOfRange(pos + 8, pos + len)
                if (best == null || payload.size > best.size) best = payload
            }
            pos += len
        }
        return best ?: throw IOException("No PNG payload found inside ICNS.")
    }

    // ---- SFNT (TTF/OTF) <-> WOFF v1 + TTC unpacker ----

    private data class SfntTable(
        val tag: Int,
        val checksum: Int,
        val data: ByteArray
    )

    fun sfntToWoff(sfntBytes: ByteArray): ByteArray {
        if (sfntBytes.size < 12) throw IOException("Font file is too short.")
        val bb = ByteBuffer.wrap(sfntBytes).order(ByteOrder.BIG_ENDIAN)
        val flavor = bb.getInt(0)
        val numTables = bb.getShort(4).toInt() and 0xFFFF
        if (12 + numTables * 16 > sfntBytes.size) throw IOException("Invalid SFNT table directory.")

        val tables = (0 until numTables).map { i ->
            val dir = 12 + i * 16
            val tag = bb.getInt(dir)
            val checksum = bb.getInt(dir + 4)
            val offset = bb.getInt(dir + 8)
            val length = bb.getInt(dir + 12)
            if (offset < 0 || length < 0 || offset + length > sfntBytes.size) {
                throw IOException("Corrupt SFNT table bounds.")
            }
            SfntTable(tag, checksum, sfntBytes.copyOfRange(offset, offset + length))
        }

        val compressedBlobs = mutableListOf<Triple<SfntTable, ByteArray, Int>>()
        for (tbl in tables) {
            val comp = zlibCompress(tbl.data)
            val chosen = if (comp.size < tbl.data.size) comp else tbl.data
            compressedBlobs += Triple(tbl, chosen, tbl.data.size)
        }

        val dataStart = 44 + tables.size * 20
        var cursor = dataStart
        val dirBuf = ByteBuffer.allocate(tables.size * 20).order(ByteOrder.BIG_ENDIAN)
        val dataStream = ByteArrayOutputStream()
        for ((tbl, payload, origLen) in compressedBlobs) {
            val pad = (4 - (payload.size % 4)) % 4
            dirBuf.putInt(tbl.tag)
            dirBuf.putInt(cursor)
            dirBuf.putInt(payload.size)
            dirBuf.putInt(origLen)
            dirBuf.putInt(tbl.checksum)
            dataStream.write(payload)
            if (pad > 0) dataStream.write(ByteArray(pad))
            cursor += payload.size + pad
        }

        val totalSfntSize = 12 + tables.size * 16 + tables.sumOf { pad4(it.data.size) }
        val totalWoffSize = dataStart + dataStream.size()
        val out = ByteBuffer.allocate(totalWoffSize).order(ByteOrder.BIG_ENDIAN)
        out.putInt(0x774F4646) // 'wOFF'
        out.putInt(flavor)
        out.putInt(totalWoffSize)
        out.putShort(tables.size.toShort())
        out.putShort(0) // reserved
        out.putInt(totalSfntSize)
        out.putShort(1) // majorVersion
        out.putShort(0) // minorVersion
        out.putInt(0) // metaOffset
        out.putInt(0) // metaLength
        out.putInt(0) // metaOrigLength
        out.putInt(0) // privOffset
        out.putInt(0) // privLength
        out.put(dirBuf.array())
        out.put(dataStream.toByteArray())
        return out.array()
    }

    fun woffToSfnt(woffBytes: ByteArray): ByteArray {
        if (woffBytes.size < 44) throw IOException("WOFF file is truncated.")
        val bb = ByteBuffer.wrap(woffBytes).order(ByteOrder.BIG_ENDIAN)
        val sig = bb.getInt(0)
        if (sig != 0x774F4646) throw IOException("Not a valid WOFF v1 font.")
        val flavor = bb.getInt(4)
        val numTables = bb.getShort(12).toInt() and 0xFFFF
        if (44 + numTables * 20 > woffBytes.size) throw IOException("Truncated WOFF table directory.")

        val tables = (0 until numTables).map { i ->
            val dir = 44 + i * 20
            val tag = bb.getInt(dir)
            val offset = bb.getInt(dir + 4)
            val compLen = bb.getInt(dir + 8)
            val origLen = bb.getInt(dir + 12)
            val origChecksum = bb.getInt(dir + 16)
            if (offset < 0 || compLen < 0 || offset + compLen > woffBytes.size) {
                throw IOException("Corrupt WOFF table bounds.")
            }
            val rawSlice = woffBytes.copyOfRange(offset, offset + compLen)
            val data = if (compLen < origLen) zlibDecompress(rawSlice, origLen) else rawSlice
            SfntTable(tag, origChecksum, data)
        }
        return assembleSfnt(flavor, tables)
    }

    fun unpackTtcCollection(ttcBytes: ByteArray, baseName: String): List<Pair<String, ByteArray>> {
        if (ttcBytes.size < 16 || String(ttcBytes, 0, 4, StandardCharsets.US_ASCII) != "ttcf") {
            throw IOException("Not a valid TrueType Collection (.ttc).")
        }
        val bb = ByteBuffer.wrap(ttcBytes).order(ByteOrder.BIG_ENDIAN)
        val numFonts = bb.getInt(8)
        if (numFonts <= 0 || 12 + numFonts * 4 > ttcBytes.size) {
            throw IOException("Invalid TTC font count.")
        }
        return (0 until numFonts).map { fontIdx ->
            val headerOffset = bb.getInt(12 + fontIdx * 4)
            val flavor = bb.getInt(headerOffset)
            val numTables = bb.getShort(headerOffset + 4).toInt() and 0xFFFF
            val tables = (0 until numTables).map { i ->
                val dir = headerOffset + 12 + i * 16
                val tag = bb.getInt(dir)
                val checksum = bb.getInt(dir + 4)
                val offset = bb.getInt(dir + 8)
                val length = bb.getInt(dir + 12)
                SfntTable(tag, checksum, ttcBytes.copyOfRange(offset, offset + length))
            }
            val ext = if (flavor == 0x4F54544F) "otf" else "ttf"
            val fontName = extractSfntFamilyName(tables)
                ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                ?.takeIf { it.isNotBlank() }
                ?: "${baseName}_${fontIdx + 1}"
            "$fontName.$ext" to assembleSfnt(flavor, tables)
        }
    }

    private fun assembleSfnt(flavor: Int, tables: List<SfntTable>): ByteArray {
        val sorted = tables.sortedBy { it.tag.toUInt() }
        val numTables = sorted.size
        var entrySelector = 0
        var searchRange = 16
        while (searchRange * 2 <= numTables * 16) {
            searchRange *= 2
            entrySelector++
        }
        val rangeShift = numTables * 16 - searchRange

        val headerSize = 12 + numTables * 16
        val dataBytes = ByteArrayOutputStream()
        val dir = ByteBuffer.allocate(numTables * 16).order(ByteOrder.BIG_ENDIAN)
        var offset = headerSize
        for (tbl in sorted) {
            val pad = (4 - (tbl.data.size % 4)) % 4
            dir.putInt(tbl.tag)
            dir.putInt(tbl.checksum)
            dir.putInt(offset)
            dir.putInt(tbl.data.size)
            dataBytes.write(tbl.data)
            if (pad > 0) dataBytes.write(ByteArray(pad))
            offset += tbl.data.size + pad
        }
        val out = ByteBuffer.allocate(headerSize + dataBytes.size()).order(ByteOrder.BIG_ENDIAN)
        out.putInt(flavor)
        out.putShort(numTables.toShort())
        out.putShort(searchRange.toShort())
        out.putShort(entrySelector.toShort())
        out.putShort(rangeShift.toShort())
        out.put(dir.array())
        out.put(dataBytes.toByteArray())
        return out.array()
    }

    private fun extractSfntFamilyName(tables: List<SfntTable>): String? {
        val nameTag = 0x6E616D65 // 'name'
        val nameTbl = tables.firstOrNull { it.tag == nameTag }?.data ?: return null
        if (nameTbl.size < 6) return null
        val bb = ByteBuffer.wrap(nameTbl).order(ByteOrder.BIG_ENDIAN)
        val count = bb.getShort(2).toInt() and 0xFFFF
        val strOffset = bb.getShort(4).toInt() and 0xFFFF
        for (i in 0 until count) {
            val rec = 6 + i * 12
            if (rec + 12 > nameTbl.size) break
            val platformId = bb.getShort(rec).toInt() and 0xFFFF
            val nameId = bb.getShort(rec + 6).toInt() and 0xFFFF
            val len = bb.getShort(rec + 8).toInt() and 0xFFFF
            val off = bb.getShort(rec + 10).toInt() and 0xFFFF
            if ((nameId == 4 || nameId == 1) && strOffset + off + len <= nameTbl.size) {
                val slice = nameTbl.copyOfRange(strOffset + off, strOffset + off + len)
                val decoded = if (platformId == 3 || platformId == 0) {
                    String(slice, StandardCharsets.UTF_16BE)
                } else {
                    String(slice, StandardCharsets.ISO_8859_1)
                }
                if (decoded.isNotBlank()) return decoded.trim()
            }
        }
        return null
    }

    // ---- Color LUTs: .cube <-> .3dl <-> HaldCLUT .png ----

    fun parseLut(text: String, sourceExt: String, fallbackTitle: String): Lut3dTable =
        BufferedReader(StringReader(text)).use { reader ->
            Lut3dParser.parse(reader, sourceExt, fallbackTitle)
        }

    fun formatCube(table: Lut3dTable): String = buildString {
        appendLine("TITLE \"${table.title.ifBlank { "LUT" }}\"")
        appendLine("LUT_3D_SIZE ${table.size}")
        appendLine(String.format(Locale.US, "DOMAIN_MIN %.6f %.6f %.6f", table.domainMinR, table.domainMinG, table.domainMinB))
        appendLine(String.format(Locale.US, "DOMAIN_MAX %.6f %.6f %.6f", table.domainMaxR, table.domainMaxG, table.domainMaxB))
        var i = 0
        while (i + 2 < table.rgbData.size) {
            appendLine(String.format(Locale.US, "%.6f %.6f %.6f", table.rgbData[i], table.rgbData[i + 1], table.rgbData[i + 2]))
            i += 3
        }
    }

    fun format3dl(table: Lut3dTable): String = buildString {
        val n = table.size
        val stepLine = (0 until n).joinToString(" ") { idx ->
            ((idx.toDouble() / (n - 1).coerceAtLeast(1)) * 1023.0).roundToInt().toString()
        }
        appendLine(stepLine)
        // Autodesk .3dl stores blue fastest inside green inside red (opposite of .cube red-fastest).
        for (r in 0 until n) {
            for (g in 0 until n) {
                for (b in 0 until n) {
                    val cubeIdx = ((b * n + g) * n + r) * 3
                    val ri = (table.rgbData[cubeIdx].coerceIn(0f, 1f) * 4095f).roundToInt()
                    val gi = (table.rgbData[cubeIdx + 1].coerceIn(0f, 1f) * 4095f).roundToInt()
                    val bi = (table.rgbData[cubeIdx + 2].coerceIn(0f, 1f) * 4095f).roundToInt()
                    appendLine("$ri $gi $bi")
                }
            }
        }
    }

    fun encodeHaldClutPng(table: Lut3dTable): ByteArray {
        val n = table.size
        val totalPixels = n * n * n
        val side = sqrt(totalPixels.toDouble()).roundToInt()
        if (side * side != totalPixels) {
            throw IOException("HaldCLUT PNG requires cube size whose N^3 is a perfect square (e.g., 4, 9, 16, 25, 36, 64).")
        }
        val rgb = ByteArray(side * side * 3)
        for (p in 0 until totalPixels) {
            val base = p * 3
            rgb[base] = (table.rgbData[base].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            rgb[base + 1] = (table.rgbData[base + 1].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
            rgb[base + 2] = (table.rgbData[base + 2].coerceIn(0f, 1f) * 255f).roundToInt().toByte()
        }
        return encodeRgb24Png(side, side, rgb)
    }

    fun decodeHaldClutPngToLut(pngBytes: ByteArray, title: String = "HaldCLUT"): Lut3dTable {
        val (w, h, rgb) = decodeRgb24Png(pngBytes)
        if (w != h) throw IOException("HaldCLUT PNG must be square (got ${w}x${h}).")
        val totalPixels = w * h
        val n = cbrt(totalPixels.toDouble()).roundToInt()
        if (n * n * n != totalPixels || n < 2) {
            throw IOException("Image dimensions ${w}x${h} do not match a valid HaldCLUT cube.")
        }
        val floats = FloatArray(totalPixels * 3) { i ->
            (rgb[i].toInt() and 0xFF) / 255f
        }
        return Lut3dTable(title = title, size = n, rgbData = floats)
    }

    fun resampleLutToSquareHaldSize(table: Lut3dTable, targetSize: Int = 16): Lut3dTable {
        if (table.size == targetSize) return table
        val out = FloatArray(targetSize * targetSize * targetSize * 3)
        val srcN = table.size
        val denom = (targetSize - 1).coerceAtLeast(1).toFloat()
        var ptr = 0
        for (b in 0 until targetSize) {
            val bf = b / denom * (srcN - 1)
            val b0 = bf.toInt().coerceIn(0, srcN - 1)
            for (g in 0 until targetSize) {
                val gf = g / denom * (srcN - 1)
                val g0 = gf.toInt().coerceIn(0, srcN - 1)
                for (r in 0 until targetSize) {
                    val rf = r / denom * (srcN - 1)
                    val r0 = rf.toInt().coerceIn(0, srcN - 1)
                    val srcIdx = ((b0 * srcN + g0) * srcN + r0) * 3
                    out[ptr++] = table.rgbData[srcIdx]
                    out[ptr++] = table.rgbData[srcIdx + 1]
                    out[ptr++] = table.rgbData[srcIdx + 2]
                }
            }
        }
        return Lut3dTable(title = table.title, size = targetSize, rgbData = out)
    }

    // ---- Pure-Kotlin 24-bit RGB PNG Codec ----

    internal fun encodeRgb24Png(width: Int, height: Int, rgb: ByteArray): ByteArray {
        val raw = ByteArray((width * 3 + 1) * height)
        for (y in 0 until height) {
            val rowStart = y * (width * 3 + 1)
            raw[rowStart] = 0 // Filter type None
            System.arraycopy(rgb, y * width * 3, raw, rowStart + 1, width * 3)
        }
        val idat = zlibCompress(raw)
        val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(width)
            putInt(height)
            put(8) // bit depth
            put(2) // color type: RGB
            put(0); put(0); put(0)
        }.array()
        return ByteArrayOutputStream().use { out ->
            out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            writePngChunk(out, "IHDR", ihdr)
            writePngChunk(out, "IDAT", idat)
            writePngChunk(out, "IEND", ByteArray(0))
            out.toByteArray()
        }
    }

    private fun decodeRgb24Png(png: ByteArray): Triple<Int, Int, ByteArray> {
        if (png.size < 33 || png[0] != 0x89.toByte() || png[1] != 0x50.toByte()) {
            throw IOException("Invalid PNG signature.")
        }
        val bb = ByteBuffer.wrap(png).order(ByteOrder.BIG_ENDIAN)
        var pos = 8
        var w = 0; var h = 0; var colorType = 2
        val idatBuf = ByteArrayOutputStream()
        while (pos + 12 <= png.size) {
            val len = bb.getInt(pos)
            val type = String(png, pos + 4, 4, StandardCharsets.US_ASCII)
            val dataStart = pos + 8
            if (dataStart + len + 4 > png.size) break
            when (type) {
                "IHDR" -> {
                    w = bb.getInt(dataStart)
                    h = bb.getInt(dataStart + 4)
                    colorType = png[dataStart + 9].toInt() and 0xFF
                }
                "IDAT" -> idatBuf.write(png, dataStart, len)
                "IEND" -> break
            }
            pos = dataStart + len + 4
        }
        val bpp = if (colorType == 6) 4 else 3
        val stride = w * bpp
        val raw = zlibDecompress(idatBuf.toByteArray(), (stride + 1) * h)
        val out = ByteArray(w * h * 3)
        for (y in 0 until h) {
            val rowOff = y * (stride + 1)
            for (x in 0 until w) {
                val src = rowOff + 1 + x * bpp
                val dst = (y * w + x) * 3
                out[dst] = raw[src]
                out[dst + 1] = raw[src + 1]
                out[dst + 2] = raw[src + 2]
            }
        }
        return Triple(w, h, out)
    }

    private fun writePngChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        val lenBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array()
        val crc = CRC32().apply { update(typeBytes); update(data) }.value.toInt()
        val crcBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(crc).array()
        out.write(lenBuf); out.write(typeBytes); out.write(data); out.write(crcBuf)
    }

    private fun zlibCompress(input: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            deflater.setInput(input)
            deflater.finish()
            val bos = ByteArrayOutputStream(input.size)
            val buf = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) bos.write(buf, 0, n)
            }
            return bos.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun zlibDecompress(input: ByteArray, expectedHint: Int): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(input)
            val bos = ByteArrayOutputStream(expectedHint.coerceAtLeast(1024))
            val buf = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n > 0) bos.write(buf, 0, n) else if (inflater.needsInput()) break
            }
            return bos.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private fun pad4(size: Int): Int = (size + 3) and 3.inv()
}
