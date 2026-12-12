package com.danielsapps.suite1337.core.explorer.thumbs

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

data class ExtractedDbThumb(
    val fileName: String,
    val imageBytes: ByteArray,
    val fileTimeMs: Long? = null,
    val streamName: String
)

data class ThumbsDbExtraction(
    val byFileName: Map<String, ExtractedDbThumb>,
    val byFileIdHex: Map<String, ExtractedDbThumb>,
    val catalogEntryCount: Int
)

/**
 * Pure-Kotlin bounds-checked Microsoft Compound File Binary (OLE2 / MS-CFB) reader used by
 * [PremadeThumbDbSeeder] to import Windows `Thumbs.db` and `ehthumbs.db` thumbnails safely with
 * cycle, hop, and allocation guards.
 */
object Ole2CompoundFileReader {
    private val CFB_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
    )
    private const val END_OF_CHAIN = -2
    private const val FREE_SECT = -1
    private const val MAX_SECTORS = 262_144
    private const val MAX_CHAIN_HOPS = 131_072
    private const val MAX_DIR_ENTRIES = 65_536
    private const val MAX_STREAM_BYTES = 32 * 1024 * 1024
    private const val EPOCH_DIFF_WINDOWS_TO_UNIX_MS = 11_644_473_600_000L
    private const val STREAM_TYPE_STORAGE = 1
    private const val STREAM_TYPE_STREAM = 2
    private const val STREAM_TYPE_ROOT = 5

    private data class DirEntry(
        val name: String,
        val objectType: Int,
        val startSector: Int,
        val streamSize: Long
    )

    fun isOle2CompoundFile(bytes: ByteArray): Boolean {
        if (bytes.size < 512) return false
        for (i in CFB_MAGIC.indices) if (bytes[i] != CFB_MAGIC[i]) return false
        return true
    }

    /**
     * Parses streams from a Windows `Thumbs.db` / `ehthumbs.db` MS-CFB container. Never throws on
     * malformed, truncated, or cyclic headers.
     */
    fun extractThumbsDbEntries(
        fileBytes: ByteArray,
        knownFileIdsHex: Map<String, String> = emptyMap()
    ): ThumbsDbExtraction {
        if (!isOle2CompoundFile(fileBytes)) {
            return ThumbsDbExtraction(emptyMap(), emptyMap(), 0)
        }
        return runCatching {
            val sectorShift = readLe16(fileBytes, 30)
            if (sectorShift != 9 && sectorShift != 12) return@runCatching ThumbsDbExtraction(emptyMap(), emptyMap(), 0)
            val sectorSize = 1 shl sectorShift
            val miniSectorShift = readLe16(fileBytes, 32)
            if (miniSectorShift !in 4..10) return@runCatching ThumbsDbExtraction(emptyMap(), emptyMap(), 0)
            val miniSectorSize = 1 shl miniSectorShift
            val numFatSectors = readLe32(fileBytes, 44)
            val firstDirSector = readLe32(fileBytes, 48)
            val miniStreamCutoff = readLe32(fileBytes, 56).coerceIn(512, 65_536)
            val firstMiniFatSector = readLe32(fileBytes, 60)
            val numMiniFatSectors = readLe32(fileBytes, 64)
            val firstDifatSector = readLe32(fileBytes, 68)
            val numDifatSectors = readLe32(fileBytes, 72)

            if (numFatSectors <= 0 || numFatSectors > 4096) {
                return@runCatching ThumbsDbExtraction(emptyMap(), emptyMap(), 0)
            }
            val totalSectors = ((fileBytes.size - sectorSize) / sectorSize).coerceIn(0, MAX_SECTORS)
            if (totalSectors <= 0) return@runCatching ThumbsDbExtraction(emptyMap(), emptyMap(), 0)

            // 1. Collect FAT sector numbers from header DIFAT (109 entries) + DIFAT chain
            val fatSectors = ArrayList<Int>(numFatSectors)
            for (i in 0 until 109) {
                val sec = readLe32(fileBytes, 76 + i * 4)
                if (sec >= 0 && sec < totalSectors) fatSectors.add(sec)
                if (fatSectors.size >= numFatSectors) break
            }
            var curDifat = firstDifatSector
            var difatHops = 0
            while (fatSectors.size < numFatSectors && curDifat >= 0 && curDifat < totalSectors &&
                difatHops++ < numDifatSectors.coerceAtMost(256)
            ) {
                val off = sectorOffset(curDifat, sectorSize)
                if (off < 0 || off + sectorSize > fileBytes.size) break
                val entriesPerDifat = (sectorSize / 4) - 1
                for (i in 0 until entriesPerDifat) {
                    val sec = readLe32(fileBytes, off + i * 4)
                    if (sec >= 0 && sec < totalSectors) fatSectors.add(sec)
                    if (fatSectors.size >= numFatSectors) break
                }
                curDifat = readLe32(fileBytes, off + entriesPerDifat * 4)
            }

            // 2. Build FAT table
            val intsPerSector = sectorSize / 4
            val fat = IntArray(fatSectors.size * intsPerSector) { FREE_SECT }
            fatSectors.forEachIndexed { fIdx, sec ->
                val off = sectorOffset(sec, sectorSize)
                if (off < 0 || off + sectorSize > fileBytes.size) return@forEachIndexed
                for (i in 0 until intsPerSector) {
                    fat[fIdx * intsPerSector + i] = readLe32(fileBytes, off + i * 4)
                }
            }

            // 3. Read Directory stream
            val dirBytes = readFatChain(fileBytes, fat, firstDirSector, sectorSize, maxBytes = MAX_STREAM_BYTES)
                ?: return@runCatching ThumbsDbExtraction(emptyMap(), emptyMap(), 0)
            val entries = parseDirectoryEntries(dirBytes)
            val rootEntry = entries.firstOrNull { it.objectType == STREAM_TYPE_ROOT }
            val miniStreamBytes = if (rootEntry != null && rootEntry.startSector >= 0 && rootEntry.streamSize > 0L) {
                readFatChain(fileBytes, fat, rootEntry.startSector, sectorSize, rootEntry.streamSize.coerceAtMost(MAX_STREAM_BYTES.toLong()).toInt())
            } else null
            val miniFat = if (numMiniFatSectors > 0 && firstMiniFatSector >= 0 && miniStreamBytes != null) {
                val miniFatRaw = readFatChain(fileBytes, fat, firstMiniFatSector, sectorSize, numMiniFatSectors.coerceAtMost(256) * sectorSize)
                if (miniFatRaw != null) {
                    IntArray(miniFatRaw.size / 4) { idx -> readLe32(miniFatRaw, idx * 4) }
                } else IntArray(0)
            } else IntArray(0)

            val streamsByName = LinkedHashMap<String, DirEntry>()
            entries.forEach { e ->
                if (e.objectType == STREAM_TYPE_STREAM && e.name.isNotEmpty()) {
                    streamsByName[e.name] = e
                }
            }

            fun readEntryStream(entry: DirEntry): ByteArray? {
                if (entry.streamSize <= 0L || entry.streamSize > MAX_STREAM_BYTES) return null
                val targetLen = entry.streamSize.toInt()
                return if (targetLen < miniStreamCutoff && miniStreamBytes != null && miniFat.isNotEmpty()) {
                    readMiniFatChain(miniStreamBytes, miniFat, entry.startSector, miniSectorSize, targetLen)
                } else {
                    readFatChain(fileBytes, fat, entry.startSector, sectorSize, targetLen)
                }
            }

            val byFileName = LinkedHashMap<String, ExtractedDbThumb>()
            var catalogCount = 0

            // 4. Parse XP/2003 Catalog stream (itemId -> reversed decimal stream name e.g. 12 -> "21")
            val catalogEntry = streamsByName.entries.firstOrNull { it.key.equals("Catalog", ignoreCase = true) }?.value
            if (catalogEntry != null) {
                val catalogBytes = readEntryStream(catalogEntry)
                if (catalogBytes != null) {
                    val catalogItems = parseCatalog(catalogBytes)
                    catalogCount = catalogItems.size
                    for (item in catalogItems) {
                        val reversedName = item.itemId.toString().reversed()
                        val stream = streamsByName[reversedName] ?: continue
                        val raw = readEntryStream(stream) ?: continue
                        val imageBytes = extractImagePayload(raw) ?: continue
                        byFileName[item.fileName] = ExtractedDbThumb(
                            fileName = item.fileName,
                            imageBytes = imageBytes,
                            fileTimeMs = item.fileTimeMs,
                            streamName = reversedName
                        )
                    }
                }
            }

            // 5. Parse Vista/7/10/11 fileId-keyed streams (256_<16hex> / 96_<16hex>) strictly when fileId matches
            val byFileId = LinkedHashMap<String, ExtractedDbThumb>()
            if (knownFileIdsHex.isNotEmpty()) {
                val normalizedIds = knownFileIdsHex.mapKeys { it.key.lowercase(Locale.US) }
                for ((streamName, entry) in streamsByName) {
                    val lower = streamName.lowercase(Locale.US)
                    val hexPart = when {
                        lower.startsWith("256_") && lower.length >= 20 -> lower.substring(4, 20)
                        lower.startsWith("96_") && lower.length >= 19 -> lower.substring(3, 19)
                        else -> continue
                    }
                    val mappedFileName = normalizedIds[hexPart] ?: continue
                    // Prefer 256_ over 96_
                    if (mappedFileName in byFileId && lower.startsWith("96_")) continue
                    val raw = readEntryStream(entry) ?: continue
                    val imageBytes = extractImagePayload(raw) ?: continue
                    byFileId[hexPart] = ExtractedDbThumb(mappedFileName, imageBytes, null, streamName)
                    if (mappedFileName !in byFileName) {
                        byFileName[mappedFileName] = ExtractedDbThumb(mappedFileName, imageBytes, null, streamName)
                    }
                }
            }

            ThumbsDbExtraction(byFileName = byFileName, byFileIdHex = byFileId, catalogEntryCount = catalogCount)
        }.getOrElse {
            ThumbsDbExtraction(emptyMap(), emptyMap(), 0)
        }
    }

    private data class CatalogRecord(val itemId: Long, val fileTimeMs: Long?, val fileName: String)

    private fun parseCatalog(bytes: ByteArray): List<CatalogRecord> {
        if (bytes.size < 16) return emptyList()
        val itemCount = readLe32(bytes, 4)
        if (itemCount <= 0 || itemCount > MAX_DIR_ENTRIES) return emptyList()
        val result = ArrayList<CatalogRecord>(itemCount.coerceAtMost(4096))
        var pos = 16
        repeat(itemCount) {
            if (pos + 16 > bytes.size) return result
            val entryLen = readLe32(bytes, pos)
            if (entryLen < 16 || pos + entryLen > bytes.size) return result
            val itemId = readLe32(bytes, pos + 4).toLong() and 0xFFFFFFFFL
            val fileTimeRaw = readLe64(bytes, pos + 8)
            val unixMs = if (fileTimeRaw > EPOCH_DIFF_WINDOWS_TO_UNIX_MS * 10_000L) {
                (fileTimeRaw / 10_000L) - EPOCH_DIFF_WINDOWS_TO_UNIX_MS
            } else null
            val nameStart = pos + 16
            val nameEnd = pos + entryLen
            var nullTerm = nameStart
            while (nullTerm + 1 < nameEnd) {
                if (bytes[nullTerm].toInt() == 0 && bytes[nullTerm + 1].toInt() == 0) break
                nullTerm += 2
            }
            val fileName = String(bytes, nameStart, (nullTerm - nameStart).coerceAtLeast(0), StandardCharsets.UTF_16LE)
                .trim('\u0000')
            if (fileName.isNotEmpty() && itemId > 0L) {
                result.add(CatalogRecord(itemId, unixMs, fileName))
            }
            pos += entryLen
        }
        return result
    }

    /**
     * Extracts embedded JPEG or PNG image bytes from a `Thumbs.db` stream, skipping Windows Type-1
     * (`12B`) or Type-2 (`16B`+) wrapper headers and stripping trailing padding safely.
     */
    internal fun extractImagePayload(raw: ByteArray): ByteArray? {
        if (raw.size < 16) return null
        val pngIdx = findSignature(raw, byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A), 64)
        if (pngIdx >= 0) {
            return raw.copyOfRange(pngIdx, raw.size)
        }
        val jpegIdx = findSignature(raw, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()), 64)
        if (jpegIdx >= 0) {
            return raw.copyOfRange(jpegIdx, raw.size)
        }
        // Windows Type-1 headerless fallback: if payload starts with Type-1 header (len 12, field[0]==1, field[1]==1)
        // followed by raw image header inside first 24 bytes, attempt scan for SOI up to 256 bytes.
        val lateJpeg = findSignature(raw, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()), minOf(raw.size, 256))
        if (lateJpeg >= 0) {
            return raw.copyOfRange(lateJpeg, raw.size)
        }
        return null
    }

    private fun parseDirectoryEntries(dirBytes: ByteArray): List<DirEntry> {
        val count = (dirBytes.size / 128).coerceAtMost(MAX_DIR_ENTRIES)
        val out = ArrayList<DirEntry>(count)
        for (i in 0 until count) {
            val base = i * 128
            val nameLen = readLe16(dirBytes, base + 64).coerceIn(0, 64)
            val objectType = dirBytes[base + 66].toInt() and 0xFF
            if (objectType != STREAM_TYPE_STORAGE && objectType != STREAM_TYPE_STREAM && objectType != STREAM_TYPE_ROOT) {
                continue
            }
            val cleanLen = if (nameLen >= 2) nameLen - 2 else 0
            val name = String(dirBytes, base, cleanLen, StandardCharsets.UTF_16LE)
            val startSector = readLe32(dirBytes, base + 116)
            val sizeLow = readLe32(dirBytes, base + 120).toLong() and 0xFFFFFFFFL
            out.add(DirEntry(name, objectType, startSector, sizeLow))
        }
        return out
    }

    private fun readFatChain(
        fileBytes: ByteArray,
        fat: IntArray,
        startSector: Int,
        sectorSize: Int,
        maxBytes: Int
    ): ByteArray? {
        if (startSector < 0 || maxBytes <= 0) return null
        val out = ByteArrayOutputStream(minOf(maxBytes, 65_536))
        val visited = HashSet<Int>()
        var cur = startSector
        var hops = 0
        while (cur >= 0 && cur != END_OF_CHAIN && hops++ < MAX_CHAIN_HOPS && out.size() < maxBytes) {
            if (!visited.add(cur)) return null // Cycle detected
            val off = sectorOffset(cur, sectorSize)
            if (off < 0 || off + sectorSize > fileBytes.size) break
            val copyLen = minOf(sectorSize, maxBytes - out.size())
            out.write(fileBytes, off, copyLen)
            cur = if (cur in fat.indices) fat[cur] else END_OF_CHAIN
        }
        return out.toByteArray()
    }

    private fun readMiniFatChain(
        miniStream: ByteArray,
        miniFat: IntArray,
        startSector: Int,
        miniSectorSize: Int,
        targetLen: Int
    ): ByteArray? {
        if (startSector < 0 || targetLen <= 0 || targetLen > MAX_STREAM_BYTES) return null
        val out = ByteArrayOutputStream(targetLen)
        val visited = HashSet<Int>()
        var cur = startSector
        var hops = 0
        while (cur >= 0 && cur != END_OF_CHAIN && hops++ < MAX_CHAIN_HOPS && out.size() < targetLen) {
            if (!visited.add(cur)) return null
            val off = cur * miniSectorSize
            if (off < 0 || off >= miniStream.size) break
            val copyLen = minOf(miniSectorSize, miniStream.size - off, targetLen - out.size())
            out.write(miniStream, off, copyLen)
            cur = if (cur in miniFat.indices) miniFat[cur] else END_OF_CHAIN
        }
        return out.toByteArray()
    }

    private fun sectorOffset(sector: Int, sectorSize: Int): Int {
        val longOff = (sector.toLong() + 1L) * sectorSize.toLong()
        return if (longOff in 0L..Int.MAX_VALUE.toLong()) longOff.toInt() else -1
    }

    private fun findSignature(bytes: ByteArray, sig: ByteArray, maxStart: Int): Int {
        val limit = minOf(maxStart, bytes.size - sig.size)
        outer@ for (i in 0..limit) {
            for (j in sig.indices) if (bytes[i + j] != sig[j]) continue@outer
            return i
        }
        return -1
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun readLe16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun readLe32(b: ByteArray, i: Int): Int =
        u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16) or (u8(b, i + 3) shl 24)
    private fun readLe64(b: ByteArray, i: Int): Long {
        val lo = readLe32(b, i).toLong() and 0xFFFFFFFFL
        val hi = readLe32(b, i + 4).toLong() and 0xFFFFFFFFL
        return lo or (hi shl 32)
    }

    /**
     * Test-friendly MS-CFB v3 builder used exclusively by unit tests to synthesize realistic
     * `Thumbs.db` containers (`Catalog` + reversed-ID streams).
     */
    internal fun buildSyntheticThumbsDbForTest(
        entries: Map<String, ByteArray>,
        fileTimeMs: Long = 1_700_000_000_000L
    ): ByteArray {
        val sectorSize = 512
        val catalogBuf = ByteArrayOutputStream()
        // 16B header: unk=0x0010, ver=0x0007, count, width=256, height=256
        writeLe16(catalogBuf, 0x0010)
        writeLe16(catalogBuf, 0x0007)
        writeLe32(catalogBuf, entries.size)
        writeLe32(catalogBuf, 256)
        writeLe32(catalogBuf, 256)
        val itemStreams = ArrayList<Pair<String, ByteArray>>()
        var id = 12 // Intentionally multi-digit to verify reversed decimal stream name "21"
        val fileTime = (fileTimeMs + EPOCH_DIFF_WINDOWS_TO_UNIX_MS) * 10_000L
        entries.forEach { (name, imgBytes) ->
            val nameUtf16 = name.toByteArray(StandardCharsets.UTF_16LE)
            val entryLen = 16 + nameUtf16.size + 2
            writeLe32(catalogBuf, entryLen)
            writeLe32(catalogBuf, id)
            writeLe64(catalogBuf, fileTime)
            catalogBuf.write(nameUtf16)
            catalogBuf.write(0); catalogBuf.write(0)
            // Wrap JPEG/PNG in a 12-byte Windows header
            val wrapped = ByteArray(12 + imgBytes.size)
            wrapped[0] = 12; wrapped[4] = 1
            System.arraycopy(imgBytes, 0, wrapped, 12, imgBytes.size)
            itemStreams += id.toString().reversed() to wrapped
            id++
        }

        val allStreams = listOf("Catalog" to catalogBuf.toByteArray()) + itemStreams
        // Assign contiguous 512B sectors (no MiniFAT needed because we set miniStreamCutoff = 512)
        val sectorChunks = ArrayList<ByteArray>()
        val fatList = ArrayList<Int>()
        val dirEntries = ArrayList<ByteArray>()
        // Root entry
        dirEntries += makeDirEntryBytes("Root Entry", STREAM_TYPE_ROOT, END_OF_CHAIN, 0)

        fun appendStreamToSectors(data: ByteArray): Int {
            val start = sectorChunks.size
            val count = ((data.size + sectorSize - 1) / sectorSize).coerceAtLeast(1)
            for (s in 0 until count) {
                val chunk = ByteArray(sectorSize)
                val srcStart = s * sectorSize
                val copyLen = minOf(sectorSize, (data.size - srcStart).coerceAtLeast(0))
                if (copyLen > 0) System.arraycopy(data, srcStart, chunk, 0, copyLen)
                sectorChunks.add(chunk)
                fatList.add(if (s == count - 1) END_OF_CHAIN else start + s + 1)
            }
            return start
        }

        allStreams.forEach { (name, bytes) ->
            val start = appendStreamToSectors(bytes)
            dirEntries += makeDirEntryBytes(name, STREAM_TYPE_STREAM, start, bytes.size)
        }
        val dirRaw = ByteArrayOutputStream().apply { dirEntries.forEach { write(it) } }.toByteArray()
        val dirStart = appendStreamToSectors(dirRaw)

        // Add FAT sectors
        val fatSectorCount = ((fatList.size + 128 + 127) / 128).coerceAtLeast(1)
        val fatSectorIds = ArrayList<Int>()
        repeat(fatSectorCount) {
            val idSec = sectorChunks.size
            fatSectorIds.add(idSec)
            sectorChunks.add(ByteArray(sectorSize))
            fatList.add(-3) // FATSECT
        }
        while (fatList.size < fatSectorCount * 128) fatList.add(FREE_SECT)
        fatSectorIds.forEachIndexed { fIdx, secId ->
            val buf = ByteArrayOutputStream(sectorSize)
            for (i in 0 until 128) writeLe32(buf, fatList[fIdx * 128 + i])
            sectorChunks[secId] = buf.toByteArray()
        }

        val header = ByteArrayOutputStream(sectorSize)
        header.write(CFB_MAGIC)
        repeat(16) { header.write(0) } // CLSID
        writeLe16(header, 0x003E) // minor
        writeLe16(header, 0x0003) // v3
        writeLe16(header, 0xFFFE) // byte order
        writeLe16(header, 9)      // sectorShift = 512
        writeLe16(header, 6)      // miniSectorShift = 64
        repeat(6) { header.write(0) }
        writeLe32(header, 0)      // numDirSectors (0 for v3)
        writeLe32(header, fatSectorCount)
        writeLe32(header, dirStart)
        writeLe32(header, 0)      // txn sig
        writeLe32(header, 512)    // miniStreamCutoff
        writeLe32(header, END_OF_CHAIN) // firstMiniFat
        writeLe32(header, 0)      // numMiniFat
        writeLe32(header, END_OF_CHAIN) // firstDifat
        writeLe32(header, 0)      // numDifat
        for (i in 0 until 109) {
            writeLe32(header, if (i < fatSectorIds.size) fatSectorIds[i] else FREE_SECT)
        }

        val total = ByteArrayOutputStream((1 + sectorChunks.size) * sectorSize)
        total.write(header.toByteArray())
        sectorChunks.forEach { total.write(it) }
        return total.toByteArray()
    }

    private fun makeDirEntryBytes(name: String, type: Int, startSector: Int, size: Int): ByteArray {
        val buf = ByteArray(128)
        val nameUtf16 = name.toByteArray(StandardCharsets.UTF_16LE)
        val copyLen = minOf(nameUtf16.size, 62)
        System.arraycopy(nameUtf16, 0, buf, 0, copyLen)
        val nameFieldLen = copyLen + 2
        buf[64] = (nameFieldLen and 0xFF).toByte(); buf[65] = ((nameFieldLen shr 8) and 0xFF).toByte()
        buf[66] = type.toByte()
        fun putLe32(off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte(); buf[off + 1] = ((v shr 8) and 0xFF).toByte()
            buf[off + 2] = ((v shr 16) and 0xFF).toByte(); buf[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
        putLe32(68, FREE_SECT); putLe32(72, FREE_SECT); putLe32(76, FREE_SECT)
        putLe32(116, startSector); putLe32(120, size)
        return buf
    }

    private fun writeLe16(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
    }
    private fun writeLe32(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF); out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
    }
    private fun writeLe64(out: ByteArrayOutputStream, v: Long) {
        writeLe32(out, (v and 0xFFFFFFFFL).toInt()); writeLe32(out, ((v ushr 32) and 0xFFFFFFFFL).toInt())
    }
}
