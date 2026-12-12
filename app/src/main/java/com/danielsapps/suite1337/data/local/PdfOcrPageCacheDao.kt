package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/**
 * Cached OCR line / bubble polygon entry for a scanned PDF page or comic/manga page.
 * Inserted in chunks of `80` rows (`80 * 8 = 640 < 900` SQLite bind parameters).
 * A sentinel row with `lineIndex == EMPTY_PAGE_SENTINEL_INDEX` (`-1`) records that OCR
 * completed with zero text lines so blank/illustration pages are never re-OCRed.
 */
@Entity(
    tableName = "pdf_ocr_page_cache",
    primaryKeys = ["docContentHash", "pageIndex", "lineIndex"],
    indices = [
        Index(value = ["docContentHash", "pageIndex"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class PdfOcrPageCacheEntity(
    val docContentHash: String,
    val pageIndex: Int,
    val lineIndex: Int,
    val text: String,
    val quadBoundsJson: String,
    val confidence: Float = 1f,
    val scriptId: String = "paddleocr-mobile",
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val isEmptySentinel: Boolean get() = lineIndex == EMPTY_PAGE_SENTINEL_INDEX

    companion object {
        const val EMPTY_PAGE_SENTINEL_INDEX = -1
    }
}

/**
 * Compact JSON codec for normalized 8-float quad bounds `[x0, y0, x1, y1, x2, y2, x3, y3]`.
 * Coordinates are clamped into `[0f..1f]` relative to full page dimensions.
 */
object OcrQuadJsonCodec {

    fun encodeRectNorm(left: Float, top: Float, right: Float, bottom: Float): String {
        val l = min(left, right).coerceIn(0f, 1f)
        val t = min(top, bottom).coerceIn(0f, 1f)
        val r = max(left, right).coerceIn(l, 1f)
        val b = max(top, bottom).coerceIn(t, 1f)
        return encodeQuad(floatArrayOf(l, t, r, t, r, b, l, b))
    }

    fun encodeQuad(pointsNorm: FloatArray): String {
        if (pointsNorm.size < 8) return "[]"
        val sb = StringBuilder(80).append('[')
        for (i in 0 until 8) {
            if (i > 0) sb.append(',')
            val v = pointsNorm[i].coerceIn(0f, 1f)
            // Keep compact 5-decimal precision to stay well within Room CursorWindow limits.
            sb.append(formatCompactFloat(v))
        }
        return sb.append(']').toString()
    }

    fun decodeQuad(quadBoundsJson: String): FloatArray? {
        val trimmed = quadBoundsJson.trim()
        if (trimmed.isEmpty() || trimmed == "[]") return null
        val arr = ImmichJson.parseArrayOrNull(trimmed) ?: run {
            // Fast fallback parser for plain numeric JSON arrays `[0.1,0.2,...]`.
            if (!trimmed.startsWith('[') || !trimmed.endsWith(']')) return null
            val parts = trimmed.substring(1, trimmed.length - 1).split(',')
            if (parts.size < 8) return null
            val out = FloatArray(8)
            for (i in 0 until 8) {
                val parsed = parts[i].trim().toFloatOrNull() ?: return null
                out[i] = parsed.coerceIn(0f, 1f)
            }
            return out
        }
        if (arr.size < 8) return null
        val out = FloatArray(8)
        for (i in 0 until 8) {
            val v = (arr.getOrNull(i) as? ImmichJsonPrimitive)?.asDouble?.toFloat() ?: return null
            out[i] = v.coerceIn(0f, 1f)
        }
        return out
    }

    /** Returns `[left, top, right, bottom]` envelope from an 8-float quad JSON string. */
    fun decodeBoundsArray(quadBoundsJson: String): FloatArray? {
        val q = decodeQuad(quadBoundsJson) ?: return null
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = 0f
        var maxY = 0f
        var i = 0
        while (i < 8) {
            val x = q[i]
            val y = q[i + 1]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            i += 2
        }
        return floatArrayOf(
            minX.coerceIn(0f, 1f),
            minY.coerceIn(0f, 1f),
            maxX.coerceIn(minX, 1f),
            maxY.coerceIn(minY, 1f)
        )
    }

    private fun formatCompactFloat(v: Float): String {
        val scaled = Math.round(v * 100_000f)
        val whole = scaled / 100_000
        val frac = Math.abs(scaled % 100_000)
        if (frac == 0) return whole.toString()
        val fracStr = frac.toString().padStart(5, '0').trimEnd('0')
        return "$whole.$fracStr"
    }
}

/**
 * Deterministic fast SHA-256 content fingerprint for PDFs, comic archives, and image folders.
 * Reads at most 192 KiB (first 64 KiB + middle 64 KiB + last 64 KiB + byte length).
 */
object PdfContentHasher {
    private const val SAMPLE_CHUNK_BYTES = 64 * 1024

    fun hashFileFast(file: File): String {
        if (!file.isFile) return hashStringFallback(file.absolutePath)
        val len = file.length()
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(len.toString().toByteArray(Charsets.UTF_8))
        digest.update(0)
        val buf = ByteArray(SAMPLE_CHUNK_BYTES)
        runCatching {
            RandomAccessFile(file, "r").use { raf ->
                if (len <= SAMPLE_CHUNK_BYTES * 3L) {
                    var offset = 0L
                    while (offset < len) {
                        val read = raf.read(buf)
                        if (read <= 0) break
                        digest.update(buf, 0, read)
                        offset += read
                    }
                } else {
                    val positions = longArrayOf(
                        0L,
                        (len / 2L) - (SAMPLE_CHUNK_BYTES / 2L),
                        len - SAMPLE_CHUNK_BYTES
                    )
                    for (pos in positions) {
                        raf.seek(pos.coerceAtLeast(0L))
                        val read = raf.read(buf)
                        if (read > 0) digest.update(buf, 0, read)
                    }
                }
            }
        }
        return bytesToHex(digest.digest())
    }

    fun hashBytesFast(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val len = bytes.size
        digest.update(len.toString().toByteArray(Charsets.UTF_8))
        digest.update(0)
        if (len <= SAMPLE_CHUNK_BYTES * 3) {
            digest.update(bytes, 0, len)
        } else {
            digest.update(bytes, 0, SAMPLE_CHUNK_BYTES)
            digest.update(bytes, (len / 2) - (SAMPLE_CHUNK_BYTES / 2), SAMPLE_CHUNK_BYTES)
            digest.update(bytes, len - SAMPLE_CHUNK_BYTES, SAMPLE_CHUNK_BYTES)
        }
        return bytesToHex(digest.digest())
    }

    fun hashManifest(entries: List<Pair<String, Long>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        entries.sortedBy { it.first }.forEach { (name, size) ->
            digest.update(name.toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(size.toString().toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        return bytesToHex(digest.digest())
    }

    fun hashStringFallback(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(key.toByteArray(Charsets.UTF_8))
        return bytesToHex(digest.digest())
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hex = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }
}

@Dao
interface PdfOcrPageCacheDao {

    @Query(
        "SELECT * FROM pdf_ocr_page_cache WHERE docContentHash = :docContentHash AND pageIndex = :pageIndex ORDER BY lineIndex ASC"
    )
    suspend fun getLinesForPage(docContentHash: String, pageIndex: Int): List<PdfOcrPageCacheEntity>

    @Query(
        "SELECT * FROM pdf_ocr_page_cache WHERE docContentHash = :docContentHash ORDER BY pageIndex ASC, lineIndex ASC"
    )
    suspend fun getAllLinesForDoc(docContentHash: String): List<PdfOcrPageCacheEntity>

    @Query(
        "SELECT DISTINCT pageIndex FROM pdf_ocr_page_cache WHERE docContentHash = :docContentHash ORDER BY pageIndex ASC"
    )
    suspend fun getCachedPageIndices(docContentHash: String): List<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLines(lines: List<PdfOcrPageCacheEntity>)

    @Query("DELETE FROM pdf_ocr_page_cache WHERE docContentHash = :docContentHash AND pageIndex = :pageIndex")
    suspend fun deletePage(docContentHash: String, pageIndex: Int)

    @Query("DELETE FROM pdf_ocr_page_cache WHERE docContentHash = :docContentHash")
    suspend fun deleteDoc(docContentHash: String)

    @Query("DELETE FROM pdf_ocr_page_cache WHERE updatedAtMs < :cutoffMs")
    suspend fun pruneOlderThan(cutoffMs: Long): Int

    /**
     * Atomically replaces all cached OCR rows for a single page using SQLite-safe batches of `80`
     * rows (`80 * 8 = 640 < 900` bind parameters).
     */
    @Transaction
    suspend fun replacePageLinesChunked(
        docContentHash: String,
        pageIndex: Int,
        lines: List<PdfOcrPageCacheEntity>,
        scriptId: String = "paddleocr-mobile"
    ) {
        deletePage(docContentHash, pageIndex)
        val effectiveLines = if (lines.isNotEmpty()) {
            lines
        } else {
            listOf(
                PdfOcrPageCacheEntity(
                    docContentHash = docContentHash,
                    pageIndex = pageIndex,
                    lineIndex = PdfOcrPageCacheEntity.EMPTY_PAGE_SENTINEL_INDEX,
                    text = "",
                    quadBoundsJson = "[]",
                    confidence = 1f,
                    scriptId = scriptId,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
        }
        RoomBatchChunker.forEachChunk(effectiveLines, chunkSize = OCR_BATCH_SIZE) { chunk ->
            upsertLines(chunk)
        }
    }

    companion object {
        const val OCR_BATCH_SIZE = 80
    }
}

/**
 * Pure-JVM abstraction over [PdfOcrPageCacheDao] enabling Robolectric-free unit testing.
 */
interface PdfOcrPageCacheStore {
    suspend fun getLinesForPage(docContentHash: String, pageIndex: Int): List<PdfOcrPageCacheEntity>
    suspend fun getAllLinesForDoc(docContentHash: String): List<PdfOcrPageCacheEntity>
    suspend fun getCachedPageIndices(docContentHash: String): Set<Int>
    suspend fun replacePageLines(
        docContentHash: String,
        pageIndex: Int,
        lines: List<PdfOcrPageCacheEntity>,
        scriptId: String = "paddleocr-mobile"
    )
    suspend fun deleteDoc(docContentHash: String)
}

class RoomPdfOcrPageCacheStore(
    private val dao: PdfOcrPageCacheDao
) : PdfOcrPageCacheStore {
    override suspend fun getLinesForPage(docContentHash: String, pageIndex: Int): List<PdfOcrPageCacheEntity> =
        dao.getLinesForPage(docContentHash, pageIndex)

    override suspend fun getAllLinesForDoc(docContentHash: String): List<PdfOcrPageCacheEntity> =
        dao.getAllLinesForDoc(docContentHash)

    override suspend fun getCachedPageIndices(docContentHash: String): Set<Int> =
        dao.getCachedPageIndices(docContentHash).toSet()

    override suspend fun replacePageLines(
        docContentHash: String,
        pageIndex: Int,
        lines: List<PdfOcrPageCacheEntity>,
        scriptId: String
    ) = dao.replacePageLinesChunked(docContentHash, pageIndex, lines, scriptId)

    override suspend fun deleteDoc(docContentHash: String) = dao.deleteDoc(docContentHash)
}

class InMemoryPdfOcrPageCacheStore : PdfOcrPageCacheStore {
    private val lock = Any()
    private val rowsByPage = LinkedHashMap<Pair<String, Int>, List<PdfOcrPageCacheEntity>>()

    override suspend fun getLinesForPage(docContentHash: String, pageIndex: Int): List<PdfOcrPageCacheEntity> =
        synchronized(lock) { rowsByPage[docContentHash to pageIndex].orEmpty() }

    override suspend fun getAllLinesForDoc(docContentHash: String): List<PdfOcrPageCacheEntity> =
        synchronized(lock) {
            rowsByPage.entries
                .filter { it.key.first == docContentHash }
                .sortedBy { it.key.second }
                .flatMap { it.value }
        }

    override suspend fun getCachedPageIndices(docContentHash: String): Set<Int> =
        synchronized(lock) {
            rowsByPage.keys.filter { it.first == docContentHash }.map { it.second }.toSet()
        }

    override suspend fun replacePageLines(
        docContentHash: String,
        pageIndex: Int,
        lines: List<PdfOcrPageCacheEntity>,
        scriptId: String
    ) {
        synchronized(lock) {
            val effective = if (lines.isNotEmpty()) {
                lines.sortedBy { it.lineIndex }
            } else {
                listOf(
                    PdfOcrPageCacheEntity(
                        docContentHash = docContentHash,
                        pageIndex = pageIndex,
                        lineIndex = PdfOcrPageCacheEntity.EMPTY_PAGE_SENTINEL_INDEX,
                        text = "",
                        quadBoundsJson = "[]",
                        confidence = 1f,
                        scriptId = scriptId
                    )
                )
            }
            rowsByPage[docContentHash to pageIndex] = effective
        }
    }

    override suspend fun deleteDoc(docContentHash: String) {
        synchronized(lock) {
            rowsByPage.keys.removeAll { it.first == docContentHash }
        }
    }
}
