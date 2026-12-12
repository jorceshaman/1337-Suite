package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.security.Hashing
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Tracks self-written `.1337thumbs.pack*` paths for a short window so `MediaStoreRepository`'s
 * `ContentObserver` and local watchers never reload folders recursively after pack updates.
 */
object ThumbPackSelfWriteGuard {
    const val PACK_FILE_NAME = ".1337thumbs.pack"
    const val PACK_TMP_FILE_NAME = ".1337thumbs.pack.tmp"
    const val SUPPRESSION_WINDOW_MS = 5_000L

    private val recentWrites = ConcurrentHashMap<String, Long>()

    fun recordWrite(pathOrUri: String, nowMs: Long = System.currentTimeMillis()) {
        val norm = normalizeKey(pathOrUri)
        recentWrites[norm] = nowMs
        if (recentWrites.size > 256) {
            val cutoff = nowMs - SUPPRESSION_WINDOW_MS
            recentWrites.entries.removeIf { it.value < cutoff }
        }
    }

    fun isPackFileName(pathOrName: String): Boolean {
        val clean = pathOrName.substringBefore('?').substringBefore('#').replace('\\', '/')
        val leaf = clean.substringAfterLast('/').lowercase(Locale.US)
        return leaf == PACK_FILE_NAME ||
            leaf == PACK_TMP_FILE_NAME ||
            leaf.startsWith("$PACK_FILE_NAME.") ||
            leaf == MirroredThumbDbStore.DB_FILE_NAME ||
            leaf == MirroredThumbDbStore.DB_TMP_FILE_NAME ||
            leaf == MirroredThumbDbStore.MANIFEST_FILE_NAME
    }

    fun shouldSuppressObserverEvent(pathOrUri: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (pathOrUri.isNullOrBlank()) return false
        if (isPackFileName(pathOrUri)) return true
        val norm = normalizeKey(pathOrUri)
        val writtenAt = recentWrites[norm]
        if (writtenAt != null && nowMs - writtenAt in 0L..SUPPRESSION_WINDOW_MS) return true
        val parentPack = "$norm/$PACK_FILE_NAME"
        val parentWrittenAt = recentWrites[parentPack]
        return parentWrittenAt != null && nowMs - parentWrittenAt in 0L..SUPPRESSION_WINDOW_MS
    }

    fun clearForTest() {
        recentWrites.clear()
    }

    private fun normalizeKey(raw: String): String =
        raw.substringBefore('?').substringBefore('#').replace('\\', '/').trimEnd('/').lowercase(Locale.US)
}

enum class ThumbPackFormatCode(val code: Byte, val mimeType: String) {
    WEBP(0, "image/webp"),
    JPEG(1, "image/jpeg"),
    PNG(2, "image/png");

    companion object {
        fun fromCode(code: Byte): ThumbPackFormatCode =
            entries.firstOrNull { it.code == code } ?: WEBP
    }
}

data class PackV2IndexEntry(
    val fileName: String,
    val sourceSizeBytes: Long,
    val sourceModifiedMs: Long,
    val blobOffset: Long,
    val blobLength: Int,
    val width: Int,
    val height: Int,
    val format: ThumbPackFormatCode
)

data class PackV2Footer(
    val indexOffset: Long,
    val indexLength: Int,
    val entryCount: Int,
    val deadBytes: Int,
    val crc32: Int
)

data class PackV2Index(
    val footer: PackV2Footer,
    val totalFileLength: Long,
    val entries: LinkedHashMap<String, PackV2IndexEntry>
)

data class PackWriteItem(
    val fileName: String,
    val sourceSizeBytes: Long,
    val sourceModifiedMs: Long,
    val width: Int,
    val height: Int,
    val format: ThumbPackFormatCode = ThumbPackFormatCode.WEBP,
    val encodedBytes: ByteArray
)

data class DecodedV2Entry(
    val entry: PackV2IndexEntry,
    val encodedBytes: ByteArray
)

/**
 * Pure-Kotlin codec for `.1337thumbs.pack` v2 (`"1337PK02"` 32-byte EOF footer + EOF-appendable
 * compact index), with transparent read support for legacy v1 (`"1337TPK1"` header) packs.
 */
object FolderThumbPackCodec {
    val MAGIC_V2: ByteArray = "1337PK02".toByteArray(StandardCharsets.US_ASCII)
    val MAGIC_V1: ByteArray = "1337TPK1".toByteArray(StandardCharsets.US_ASCII)
    const val FOOTER_SIZE_V2 = 32
    const val MAX_PACK_SIZE_BYTES = 128L * 1024L * 1024L
    const val MAX_INDEX_BYTES = 16 * 1024 * 1024
    const val MAX_ENTRY_COUNT = 250_000

    fun isV2Footer(footerBytes: ByteArray): Boolean {
        if (footerBytes.size < FOOTER_SIZE_V2) return false
        for (i in MAGIC_V2.indices) if (footerBytes[i] != MAGIC_V2[i]) return false
        return true
    }

    fun isV1Header(bytes: ByteArray): Boolean {
        if (bytes.size < 24) return false
        for (i in MAGIC_V1.indices) if (bytes[i] != MAGIC_V1[i]) return false
        return true
    }

    fun parseFooter(footerBytes: ByteArray, totalFileLength: Long): PackV2Footer? {
        if (!isV2Footer(footerBytes) || totalFileLength < FOOTER_SIZE_V2) return null
        return runCatching {
            val din = DataInputStream(footerBytes.inputStream())
            din.skipBytes(8)
            val indexOffset = din.readLong()
            val indexLength = din.readInt()
            val entryCount = din.readInt()
            val deadBytes = din.readInt()
            val crc32 = din.readInt()
            if (indexOffset < 0L || indexLength < 0 || indexLength > MAX_INDEX_BYTES) return null
            if (entryCount < 0 || entryCount > MAX_ENTRY_COUNT || deadBytes < 0) return null
            if (indexOffset + indexLength.toLong() + FOOTER_SIZE_V2.toLong() != totalFileLength) return null
            PackV2Footer(indexOffset, indexLength, entryCount, deadBytes, crc32)
        }.getOrNull()
    }

    fun computeIndexAndFooterCrc(indexBytes: ByteArray, footerFirst28: ByteArray): Int {
        val crc = CRC32()
        crc.update(indexBytes)
        crc.update(footerFirst28, 0, 28)
        return crc.value.toInt()
    }

    fun parseIndex(indexBytes: ByteArray, footer: PackV2Footer, totalFileLength: Long): PackV2Index? {
        if (indexBytes.size != footer.indexLength) return null
        val footerBytes = encodeFooterBytes(footer.indexOffset, footer.indexLength, footer.entryCount, footer.deadBytes, footer.crc32)
        if (computeIndexAndFooterCrc(indexBytes, footerBytes) != footer.crc32) return null
        return runCatching {
            val din = DataInputStream(indexBytes.inputStream())
            val map = LinkedHashMap<String, PackV2IndexEntry>(footer.entryCount)
            repeat(footer.entryCount) {
                val nameLen = din.readUnsignedShort()
                if (nameLen <= 0 || nameLen > 4096) return null
                val nameBytes = ByteArray(nameLen)
                din.readFully(nameBytes)
                val fileName = String(nameBytes, StandardCharsets.UTF_8)
                val sizeBytes = din.readLong()
                val modifiedMs = din.readLong()
                val blobOffset = din.readLong()
                val blobLength = din.readInt()
                val width = din.readUnsignedShort()
                val height = din.readUnsignedShort()
                val formatCode = din.readByte()
                if (blobOffset < 0L || blobLength < 0 || blobOffset + blobLength.toLong() > footer.indexOffset) {
                    return null
                }
                map[fileName] = PackV2IndexEntry(
                    fileName = fileName,
                    sourceSizeBytes = sizeBytes,
                    sourceModifiedMs = modifiedMs,
                    blobOffset = blobOffset,
                    blobLength = blobLength,
                    width = width,
                    height = height,
                    format = ThumbPackFormatCode.fromCode(formatCode)
                )
            }
            PackV2Index(footer = footer, totalFileLength = totalFileLength, entries = map)
        }.getOrNull()
    }

    fun encodeIndexAndFooter(entries: Collection<PackV2IndexEntry>, indexOffset: Long, deadBytes: Int): ByteArray {
        val indexOut = ByteArrayOutputStream(entries.size * 48 + 16)
        DataOutputStream(indexOut).use { out ->
            entries.forEach { rec ->
                val nameBytes = rec.fileName.toByteArray(StandardCharsets.UTF_8)
                require(nameBytes.size in 1..65_535) { "Invalid thumbnail entry name length: ${rec.fileName}" }
                out.writeShort(nameBytes.size)
                out.write(nameBytes)
                out.writeLong(rec.sourceSizeBytes)
                out.writeLong(rec.sourceModifiedMs)
                out.writeLong(rec.blobOffset)
                out.writeInt(rec.blobLength)
                out.writeShort(rec.width.coerceIn(0, 65_535))
                out.writeShort(rec.height.coerceIn(0, 65_535))
                out.writeByte(rec.format.code.toInt())
            }
        }
        val indexBytes = indexOut.toByteArray()
        val draftFooter = encodeFooterBytes(indexOffset, indexBytes.size, entries.size, deadBytes.coerceAtLeast(0), 0)
        val crc = computeIndexAndFooterCrc(indexBytes, draftFooter)
        val finalFooter = encodeFooterBytes(indexOffset, indexBytes.size, entries.size, deadBytes.coerceAtLeast(0), crc)
        val combined = ByteArray(indexBytes.size + FOOTER_SIZE_V2)
        System.arraycopy(indexBytes, 0, combined, 0, indexBytes.size)
        System.arraycopy(finalFooter, 0, combined, indexBytes.size, FOOTER_SIZE_V2)
        return combined
    }

    fun encodeFullV2(items: List<PackWriteItem>): ByteArray {
        val dedup = LinkedHashMap<String, PackWriteItem>(items.size)
        items.forEach { item -> dedup[item.fileName] = item }
        val blobsOut = ByteArrayOutputStream(dedup.values.sumOf { it.encodedBytes.size })
        val indexEntries = ArrayList<PackV2IndexEntry>(dedup.size)
        dedup.values.forEach { item ->
            val offset = blobsOut.size().toLong()
            blobsOut.write(item.encodedBytes)
            indexEntries += PackV2IndexEntry(
                fileName = item.fileName,
                sourceSizeBytes = item.sourceSizeBytes,
                sourceModifiedMs = item.sourceModifiedMs,
                blobOffset = offset,
                blobLength = item.encodedBytes.size,
                width = item.width,
                height = item.height,
                format = item.format
            )
        }
        val blobs = blobsOut.toByteArray()
        val tail = encodeIndexAndFooter(indexEntries, blobs.size.toLong(), deadBytes = 0)
        val result = ByteArray(blobs.size + tail.size)
        System.arraycopy(blobs, 0, result, 0, blobs.size)
        System.arraycopy(tail, 0, result, blobs.size, tail.size)
        return result
    }

    fun decodeV2All(bytes: ByteArray): List<DecodedV2Entry>? {
        if (bytes.size < FOOTER_SIZE_V2 || bytes.size.toLong() > MAX_PACK_SIZE_BYTES) return null
        val footerBytes = bytes.copyOfRange(bytes.size - FOOTER_SIZE_V2, bytes.size)
        val footer = parseFooter(footerBytes, bytes.size.toLong()) ?: return null
        val indexStart = footer.indexOffset.toInt()
        val indexEnd = indexStart + footer.indexLength
        if (indexStart < 0 || indexEnd > bytes.size - FOOTER_SIZE_V2) return null
        val index = parseIndex(bytes.copyOfRange(indexStart, indexEnd), footer, bytes.size.toLong()) ?: return null
        return index.entries.values.mapNotNull { rec ->
            val start = rec.blobOffset.toInt()
            val end = start + rec.blobLength
            if (start < 0 || end > indexStart || rec.blobLength <= 0) return@mapNotNull null
            DecodedV2Entry(rec, bytes.copyOfRange(start, end))
        }
    }

    /**
     * Pure-Kotlin image header dimension parser (WebP VP8/VP8L/VP8X, PNG IHDR, JPEG SOF, GIF)
     * so pure-JVM tests and migration filters work identically without Robolectric.
     */
    fun parseImageDimensions(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.size < 16) return null
        // PNG: 89 50 4E 47 0D 0A 1A 0A + IHDR
        if (bytes.size >= 24 && u8(bytes, 0) == 0x89 && u8(bytes, 1) == 0x50 &&
            u8(bytes, 2) == 0x4E && u8(bytes, 3) == 0x47
        ) {
            val w = readBe32(bytes, 16)
            val h = readBe32(bytes, 20)
            return if (w > 0 && h > 0) w to h else null
        }
        // GIF: GIF87a / GIF89a
        if (u8(bytes, 0) == 'G'.code && u8(bytes, 1) == 'I'.code && u8(bytes, 2) == 'F'.code) {
            val w = readLe16(bytes, 6)
            val h = readLe16(bytes, 8)
            return if (w > 0 && h > 0) w to h else null
        }
        // WebP: RIFF....WEBP
        if (bytes.size >= 30 && u8(bytes, 0) == 'R'.code && u8(bytes, 1) == 'I'.code &&
            u8(bytes, 2) == 'F'.code && u8(bytes, 3) == 'F'.code &&
            u8(bytes, 8) == 'W'.code && u8(bytes, 9) == 'E'.code &&
            u8(bytes, 10) == 'B'.code && u8(bytes, 11) == 'P'.code
        ) {
            val chunk = String(bytes, 12, 4, StandardCharsets.US_ASCII)
            return when (chunk) {
                "VP8X" -> {
                    val w = readLe24(bytes, 24) + 1
                    val h = readLe24(bytes, 27) + 1
                    if (w > 0 && h > 0) w to h else null
                }
                "VP8L" -> if (u8(bytes, 20) == 0x2F) {
                    val b0 = u8(bytes, 21); val b1 = u8(bytes, 22); val b2 = u8(bytes, 23); val b3 = u8(bytes, 24)
                    val w = (b0 or ((b1 and 0x3F) shl 8)) + 1
                    val h = (((b1 and 0xC0) shr 6) or (b2 shl 2) or ((b3 and 0x0F) shl 10)) + 1
                    if (w > 0 && h > 0) w to h else null
                } else null
                "VP8 " -> {
                    if (u8(bytes, 23) == 0x9D && u8(bytes, 24) == 0x01 && u8(bytes, 25) == 0x2A) {
                        val w = readLe16(bytes, 26) and 0x3FFF
                        val h = readLe16(bytes, 28) and 0x3FFF
                        if (w > 0 && h > 0) w to h else null
                    } else null
                }
                else -> null
            }
        }
        // JPEG: FF D8 FF ... SOF0/1/2/3/5/6/7/9/10/11/13/14/15
        if (u8(bytes, 0) == 0xFF && u8(bytes, 1) == 0xD8 && u8(bytes, 2) == 0xFF) {
            var pos = 2
            while (pos + 9 < bytes.size) {
                if (u8(bytes, pos) != 0xFF) { pos++; continue }
                while (pos < bytes.size && u8(bytes, pos) == 0xFF) pos++
                if (pos >= bytes.size) break
                val marker = u8(bytes, pos++)
                if (marker == 0xD9 || marker == 0xDA) break
                if (marker == 0x01 || marker in 0xD0..0xD7) continue
                if (pos + 2 > bytes.size) break
                val len = readBe16(bytes, pos)
                if (len < 2 || pos + len > bytes.size) break
                if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                    if (pos + 7 <= bytes.size) {
                        val h = readBe16(bytes, pos + 3)
                        val w = readBe16(bytes, pos + 5)
                        return if (w > 0 && h > 0) w to h else null
                    }
                }
                pos += len
            }
        }
        return null
    }

    fun isWebpBytes(bytes: ByteArray): Boolean =
        bytes.size >= 12 && u8(bytes, 0) == 'R'.code && u8(bytes, 1) == 'I'.code &&
            u8(bytes, 2) == 'F'.code && u8(bytes, 3) == 'F'.code &&
            u8(bytes, 8) == 'W'.code && u8(bytes, 9) == 'E'.code &&
            u8(bytes, 10) == 'B'.code && u8(bytes, 11) == 'P'.code

    private fun encodeFooterBytes(indexOffset: Long, indexLen: Int, entryCount: Int, deadBytes: Int, crc32: Int): ByteArray {
        val out = ByteArrayOutputStream(FOOTER_SIZE_V2)
        DataOutputStream(out).use { d ->
            d.write(MAGIC_V2)
            d.writeLong(indexOffset)
            d.writeInt(indexLen)
            d.writeInt(entryCount)
            d.writeInt(deadBytes)
            d.writeInt(crc32)
        }
        return out.toByteArray()
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun readLe16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun readLe24(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16)
    private fun readBe16(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun readBe32(b: ByteArray, i: Int): Int =
        (u8(b, i) shl 24) or (u8(b, i + 1) shl 16) or (u8(b, i + 2) shl 8) or u8(b, i + 3)
}

interface ThumbPackStorageBackend {
    val isReadOnlyMount: Boolean
    val supportsInPlaceWrite: Boolean
    suspend fun fileLength(): Long?
    suspend fun readRange(offset: Long, length: Int): ByteArray?
    suspend fun writeAtOffsetAndTruncate(offset: Long, bytes: ByteArray, truncateToEnd: Boolean = true): Boolean
    suspend fun writeAtomicFull(bytes: ByteArray): Boolean
}

class LocalFolderThumbPackBackend(
    private val folder: File,
    override val isReadOnlyMount: Boolean = !folder.canWrite()
) : ThumbPackStorageBackend {
    private val packFile: File get() = File(folder, ThumbPackSelfWriteGuard.PACK_FILE_NAME)
    private val tmpFile: File get() = File(folder, ThumbPackSelfWriteGuard.PACK_TMP_FILE_NAME)
    override val supportsInPlaceWrite: Boolean get() = !isReadOnlyMount

    override suspend fun fileLength(): Long? = withContext(Dispatchers.IO) {
        if (!packFile.isFile) null else packFile.length().takeIf { it >= 0L }
    }

    override suspend fun readRange(offset: Long, length: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (offset < 0L || length <= 0 || !packFile.isFile) return@withContext null
        runCatching {
            RandomAccessFile(packFile, "r").use { raf ->
                if (offset >= raf.length()) return@use null
                val want = minOf(length.toLong(), raf.length() - offset).toInt()
                val buf = ByteArray(want)
                raf.seek(offset)
                raf.readFully(buf)
                buf
            }
        }.getOrNull()
    }

    override suspend fun writeAtOffsetAndTruncate(offset: Long, bytes: ByteArray, truncateToEnd: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            if (isReadOnlyMount || offset < 0L || !folder.exists()) return@withContext false
            runCatching {
                ThumbPackSelfWriteGuard.recordWrite(packFile.absolutePath)
                RandomAccessFile(packFile, "rw").use { raf ->
                    raf.seek(offset)
                    raf.write(bytes)
                    if (truncateToEnd) raf.setLength(offset + bytes.size.toLong())
                }
                ThumbPackSelfWriteGuard.recordWrite(packFile.absolutePath)
                true
            }.getOrDefault(false)
        }

    override suspend fun writeAtomicFull(bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        if (isReadOnlyMount || !folder.exists()) return@withContext false
        runCatching {
            ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
            ThumbPackSelfWriteGuard.recordWrite(packFile.absolutePath)
            tmpFile.writeBytes(bytes)
            if (packFile.exists() && !packFile.delete()) return@withContext false
            if (!tmpFile.renameTo(packFile)) {
                packFile.writeBytes(bytes)
                tmpFile.delete()
            }
            ThumbPackSelfWriteGuard.recordWrite(packFile.absolutePath)
            true
        }.getOrDefault(false)
    }
}

class SmbFolderThumbPackBackend(
    private val smbClient: SmbStorageClient,
    private val folderVirtualPath: String,
    @Volatile private var readOnlyDetected: Boolean = false
) : ThumbPackStorageBackend {
    private val packPath: String = ExplorerPathUtils.joinPath(
        ExplorerPathUtils.normalizePath(folderVirtualPath),
        ThumbPackSelfWriteGuard.PACK_FILE_NAME
    )
    override val isReadOnlyMount: Boolean get() = readOnlyDetected
    override val supportsInPlaceWrite: Boolean get() = !readOnlyDetected

    override suspend fun fileLength(): Long? =
        runCatching { smbClient.getFileLengthOrNull(packPath) }.getOrNull()

    override suspend fun readRange(offset: Long, length: Int): ByteArray? =
        runCatching { smbClient.readRangeBytes(packPath, offset, length, isThumbnailRead = true) }.getOrNull()

    override suspend fun writeAtOffsetAndTruncate(offset: Long, bytes: ByteArray, truncateToEnd: Boolean): Boolean {
        if (readOnlyDetected) return false
        return runCatching {
            smbClient.writeAtOffsetAndTruncate(packPath, offset, bytes, truncateToEnd) {
                readOnlyDetected = true
            }
        }.getOrElse { if (it is CancellationException) throw it else false }
    }

    override suspend fun writeAtomicFull(bytes: ByteArray): Boolean {
        if (readOnlyDetected) return false
        return runCatching {
            smbClient.writeThumbPackAtomic(folderVirtualPath, bytes, onAccessDenied = { readOnlyDetected = true })
        }.getOrElse { if (it is CancellationException) throw it else false }
    }
}

class ExplorerFsThumbPackBackend(
    private val fs: ExplorerFileSystem,
    private val folderVirtualPath: String,
    @Volatile private var readOnlyDetected: Boolean = false
) : ThumbPackStorageBackend {
    private val normFolder = ExplorerPathUtils.normalizePath(folderVirtualPath)
    private val packPath = ExplorerPathUtils.joinPath(normFolder, ThumbPackSelfWriteGuard.PACK_FILE_NAME)
    private val tmpPath = ExplorerPathUtils.joinPath(normFolder, ThumbPackSelfWriteGuard.PACK_TMP_FILE_NAME)
    override val isReadOnlyMount: Boolean get() = readOnlyDetected
    override val supportsInPlaceWrite: Boolean = false

    override suspend fun fileLength(): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val st = fs.stat(packPath)
            if (st != null && !st.isDirectory) st.sizeBytes else null
        }.getOrNull()
    }

    override suspend fun readRange(offset: Long, length: Int): ByteArray? = withContext(Dispatchers.IO) {
        if (offset < 0L || length <= 0) return@withContext null
        runCatching {
            fs.openRandomAccess(packPath).use { ra ->
                if (offset >= ra.length) return@use null
                val want = minOf(length.toLong(), ra.length - offset).toInt()
                val buf = ByteArray(want)
                ra.seek(offset)
                var pos = 0
                while (pos < want) {
                    val n = ra.read(buf, pos, want - pos)
                    if (n <= 0) break
                    pos += n
                }
                if (pos == buf.size) buf else buf.copyOf(pos)
            }
        }.getOrNull()
    }

    override suspend fun writeAtOffsetAndTruncate(offset: Long, bytes: ByteArray, truncateToEnd: Boolean): Boolean = false

    override suspend fun writeAtomicFull(bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        if (readOnlyDetected) return@withContext false
        try {
            ThumbPackSelfWriteGuard.recordWrite(tmpPath)
            ThumbPackSelfWriteGuard.recordWrite(packPath)
            fs.openOutputStream(tmpPath, "application/octet-stream", false).use { out ->
                out.write(bytes)
                out.flush()
            }
            if (runCatching { fs.stat(packPath) }.getOrNull() != null) {
                runCatching { fs.delete(packPath, recursive = false) }
            }
            val renamed = runCatching { fs.rename(tmpPath, ThumbPackSelfWriteGuard.PACK_FILE_NAME) }.isSuccess
            if (!renamed) {
                fs.openOutputStream(packPath, "application/octet-stream", false).use { out ->
                    out.write(bytes)
                    out.flush()
                }
                runCatching { fs.delete(tmpPath, recursive = false) }
            }
            ThumbPackSelfWriteGuard.recordWrite(packPath)
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val msg = t.message.orEmpty().lowercase(Locale.US)
            if (msg.contains("read-only") || msg.contains("permission") || msg.contains("denied") || msg.contains("erofs")) {
                readOnlyDetected = true
            }
            runCatching { fs.delete(tmpPath, recursive = false) }
            false
        }
    }
}
