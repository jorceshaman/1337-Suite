package com.danielsapps.suite1337.core.explorer.viewers

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSpaceChecker
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.mozilla.universalchardet.UniversalDetector
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.coroutines.coroutineContext

enum class TextLineEnding(
    val token: String,
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    LF("\n", "LF", R.string.doc_line_ending_lf),
    CRLF("\r\n", "CRLF", R.string.doc_line_ending_crlf)
}

data class TextEncodingDetectionResult(
    val charset: Charset,
    val charsetName: String,
    val bomBytes: ByteArray,
    val lineEnding: TextLineEnding,
    val isLikelyBinary: Boolean
) {
    val bomLengthBytes: Int get() = bomBytes.size
}

/**
 * Offline BOM, strict UTF-8, `juniversalchardet`, CRLF/LF, and binary-file detector.
 */
object TextEncodingDetector {

    val SUPPORTED_CHARSETS: List<String> = listOf(
        "UTF-8",
        "UTF-16LE",
        "UTF-16BE",
        "ISO-8859-1",
        "Windows-1252",
        "US-ASCII",
        "Shift_JIS",
        "GB18030",
        "EUC-KR"
    )

    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val UTF16_BE_BOM = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
    private val UTF16_LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())

    fun detectFromSample(sample: ByteArray, length: Int = sample.size): TextEncodingDetectionResult {
        val len = length.coerceIn(0, sample.size)
        val bomBytes = detectBom(sample, len)
        val lineEnding = detectLineEnding(sample, len, bomBytes)

        if (bomBytes.isNotEmpty()) {
            val charsetName = when {
                bomBytes.contentEquals(UTF8_BOM) -> "UTF-8"
                bomBytes.contentEquals(UTF16_BE_BOM) -> "UTF-16BE"
                bomBytes.contentEquals(UTF16_LE_BOM) -> "UTF-16LE"
                else -> "UTF-8"
            }
            return TextEncodingDetectionResult(
                charset = Charset.forName(charsetName),
                charsetName = charsetName,
                bomBytes = bomBytes,
                lineEnding = lineEnding,
                isLikelyBinary = false
            )
        }

        // Check for NUL bytes (likely binary unless UTF-16 BOM matched above)
        var nulCount = 0
        for (i in 0 until len) {
            if (sample[i].toInt() == 0) nulCount++
        }
        val likelyBinary = len > 0 && nulCount > 0

        if (isValidStrictUtf8(sample, len)) {
            return TextEncodingDetectionResult(
                charset = Charsets.UTF_8,
                charsetName = "UTF-8",
                bomBytes = ByteArray(0),
                lineEnding = lineEnding,
                isLikelyBinary = likelyBinary
            )
        }

        val detector = UniversalDetector(null)
        detector.handleData(sample, 0, len)
        detector.dataEnd()
        val detectedName = detector.detectedCharset?.trim()?.takeIf { it.isNotBlank() }
        detector.reset()

        val resolvedCharset = detectedName?.let { runCatching { Charset.forName(it) }.getOrNull() }
            ?: runCatching { Charset.forName("Windows-1252") }.getOrDefault(Charsets.ISO_8859_1)

        return TextEncodingDetectionResult(
            charset = resolvedCharset,
            charsetName = resolvedCharset.name(),
            bomBytes = ByteArray(0),
            lineEnding = lineEnding,
            isLikelyBinary = likelyBinary
        )
    }

    fun bomForCharset(charsetName: String): ByteArray = when (charsetName.uppercase()) {
        "UTF-8" -> UTF8_BOM
        "UTF-16BE" -> UTF16_BE_BOM
        "UTF-16LE" -> UTF16_LE_BOM
        else -> ByteArray(0)
    }

    private fun detectBom(bytes: ByteArray, len: Int): ByteArray {
        if (len >= 3 && bytes[0] == UTF8_BOM[0] && bytes[1] == UTF8_BOM[1] && bytes[2] == UTF8_BOM[2]) {
            return UTF8_BOM
        }
        if (len >= 2 && bytes[0] == UTF16_BE_BOM[0] && bytes[1] == UTF16_BE_BOM[1]) {
            return UTF16_BE_BOM
        }
        if (len >= 2 && bytes[0] == UTF16_LE_BOM[0] && bytes[1] == UTF16_LE_BOM[1]) {
            return UTF16_LE_BOM
        }
        return ByteArray(0)
    }

    private fun detectLineEnding(bytes: ByteArray, len: Int, bom: ByteArray): TextLineEnding {
        var crlf = 0
        var lf = 0
        val start = bom.size
        for (i in start until len) {
            if (bytes[i] == '\n'.code.toByte()) {
                if (i > start && bytes[i - 1] == '\r'.code.toByte()) {
                    crlf++
                } else {
                    lf++
                }
            }
        }
        return if (crlf > lf) TextLineEnding.CRLF else TextLineEnding.LF
    }

    private fun isValidStrictUtf8(bytes: ByteArray, len: Int): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching {
            decoder.decode(ByteBuffer.wrap(bytes, 0, len))
            true
        }.getOrDefault(false)
    }
}

data class TextVisualLine(
    val text: String,
    val hasTrailingNewline: Boolean,
    val isContinuation: Boolean = false
)

data class TextChunkIndex(
    val chunkIndex: Int,
    val startByteOffset: Long,
    val endByteOffset: Long,
    val startVisualLine: Int,
    val visualLineCount: Int,
    val startLogicalLine: Int,
    val logicalLineCount: Int
)

data class TextSearchMatch(
    val chunkIndex: Int,
    val lineInChunk: Int,
    val globalVisualLine: Int,
    val startCharInLine: Int,
    val endCharInLine: Int,
    val previewText: String
)

private data class ChunkEditUndoEntry(
    val changes: Map<Int, Pair<List<TextVisualLine>, List<TextVisualLine>>>
)

/**
 * Memory-bounded, byte-offset chunked text document buffer capable of opening multi-megabyte
 * logs, source files, and single-line minified JSON files without OOM, with LRU caching,
 * dirty-chunk editing, undo/redo, cross-chunk search & replace, and atomic temp-file save.
 */
class ChunkedTextBuffer private constructor(
    private var raf: ExplorerRandomAccess,
    private val backingTempFile: File?,
    initialDetection: TextEncodingDetectionResult,
    initialChunks: List<TextChunkIndex>
) : Closeable {

    @Volatile
    var fileLengthBytes: Long = raf.length.coerceAtLeast(0L)
        private set

    private val rafLock = Any()

    @Volatile
    var charset: Charset = initialDetection.charset
        private set

    @Volatile
    var charsetName: String = initialDetection.charsetName
        private set

    @Volatile
    var lineEnding: TextLineEnding = initialDetection.lineEnding

    @Volatile
    var hasBom: Boolean = initialDetection.bomLengthBytes > 0
        private set

    private var bomBytes: ByteArray = initialDetection.bomBytes
    val isLikelyBinary: Boolean = initialDetection.isLikelyBinary

    private var chunks: MutableList<TextChunkIndex> = initialChunks.toMutableList()
    private val chunkLock = Any()

    private val cleanCache = object : LinkedHashMap<Int, List<TextVisualLine>>(MAX_CACHED_CHUNKS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<TextVisualLine>>?): Boolean =
            size > MAX_CACHED_CHUNKS
    }
    private val dirtyChunks = LinkedHashMap<Int, List<TextVisualLine>>()
    private val undoStack = ArrayDeque<ChunkEditUndoEntry>()
    private val redoStack = ArrayDeque<ChunkEditUndoEntry>()

    val chunkCount: Int
        get() = synchronized(chunkLock) { chunks.size }

    val totalVisualLineCount: Int
        get() = synchronized(chunkLock) {
            chunks.sumOf { it.visualLineCount }.coerceAtLeast(1)
        }

    val isDirty: Boolean
        get() = synchronized(chunkLock) { dirtyChunks.isNotEmpty() }

    val canUndo: Boolean
        get() = synchronized(chunkLock) { undoStack.isNotEmpty() }

    val canRedo: Boolean
        get() = synchronized(chunkLock) { redoStack.isNotEmpty() }

    fun setCharset(newCharsetName: String) {
        val next = Charset.forName(newCharsetName)
        synchronized(chunkLock) {
            charset = next
            charsetName = next.name()
            cleanCache.clear()
        }
    }

    fun getChunkMeta(chunkIndex: Int): TextChunkIndex? = synchronized(chunkLock) {
        chunks.getOrNull(chunkIndex)
    }

    fun getChunkIndexForVisualLine(globalVisualLine: Int): Int = synchronized(chunkLock) {
        if (chunks.isEmpty()) return 0
        val clamped = globalVisualLine.coerceIn(0, (totalVisualLineCount - 1).coerceAtLeast(0))
        var low = 0
        var high = chunks.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val c = chunks[mid]
            val endLine = c.startVisualLine + c.visualLineCount
            when {
                clamped < c.startVisualLine -> high = mid - 1
                clamped >= endLine -> low = mid + 1
                else -> return mid
            }
        }
        return chunks.lastIndex
    }

    fun getVisualLine(globalVisualLine: Int): Pair<TextVisualLine, Int>? {
        val meta = synchronized(chunkLock) {
            val idx = getChunkIndexForVisualLine(globalVisualLine)
            chunks.getOrNull(idx)
        } ?: return null
        val lines = getChunkLines(meta.chunkIndex)
        val localIdx = (globalVisualLine - meta.startVisualLine).coerceIn(0, (lines.size - 1).coerceAtLeast(0))
        val line = lines.getOrNull(localIdx) ?: TextVisualLine("", hasTrailingNewline = false)
        val logicalLineNum = meta.startLogicalLine + lines.take(localIdx).count { it.hasTrailingNewline } + 1
        return line to logicalLineNum
    }

    fun getChunkLines(chunkIndex: Int): List<TextVisualLine> = synchronized(chunkLock) {
        dirtyChunks[chunkIndex]?.let { return it }
        cleanCache[chunkIndex]?.let { return it }
        val meta = chunks.getOrNull(chunkIndex) ?: return emptyList()
        val decoded = readAndDecodeChunk(meta)
        cleanCache[chunkIndex] = decoded
        decoded
    }

    fun getChunkEditableText(chunkIndex: Int): String {
        val lines = getChunkLines(chunkIndex)
        if (lines.isEmpty()) return ""
        return buildString {
            lines.forEach { line ->
                append(line.text)
                if (line.hasTrailingNewline) append('\n')
            }
        }
    }

    fun updateChunkText(chunkIndex: Int, newText: String) {
        synchronized(chunkLock) {
            if (chunkIndex !in chunks.indices) return
            val oldLines = getChunkLines(chunkIndex)
            val newLines = splitTextIntoVisualLines(newText)
            if (oldLines == newLines) return
            undoStack.addLast(ChunkEditUndoEntry(mapOf(chunkIndex to (oldLines to newLines))))
            if (undoStack.size > MAX_UNDO_STEPS) undoStack.removeFirst()
            redoStack.clear()
            dirtyChunks[chunkIndex] = newLines
            recomputeChunkLineOffsets()
        }
    }

    fun undo(): Boolean = synchronized(chunkLock) {
        val entry = undoStack.removeLastOrNull() ?: return false
        entry.changes.forEach { (idx, pair) ->
            dirtyChunks[idx] = pair.first
        }
        redoStack.addLast(entry)
        recomputeChunkLineOffsets()
        true
    }

    fun redo(): Boolean = synchronized(chunkLock) {
        val entry = redoStack.removeLastOrNull() ?: return false
        entry.changes.forEach { (idx, pair) ->
            dirtyChunks[idx] = pair.second
        }
        undoStack.addLast(entry)
        recomputeChunkLineOffsets()
        true
    }

    suspend fun findMatches(
        query: String,
        caseSensitive: Boolean = false,
        useRegex: Boolean = false,
        maxMatches: Int = 2000
    ): List<TextSearchMatch> = withContext(Dispatchers.IO) {
        if (query.isEmpty()) return@withContext emptyList()
        val regex = if (useRegex) {
            val opts = if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
            runCatching { Regex(query, opts) }.getOrNull() ?: return@withContext emptyList()
        } else {
            null
        }
        val results = mutableListOf<TextSearchMatch>()
        val total = chunkCount
        for (cIdx in 0 until total) {
            coroutineContext.ensureActive()
            val meta = getChunkMeta(cIdx) ?: continue
            val lines = getChunkLines(cIdx)
            for (lIdx in lines.indices) {
                val text = lines[lIdx].text
                if (regex != null) {
                    regex.findAll(text).forEach { m ->
                        if (results.size >= maxMatches) return@withContext results
                        results += TextSearchMatch(
                            chunkIndex = cIdx,
                            lineInChunk = lIdx,
                            globalVisualLine = meta.startVisualLine + lIdx,
                            startCharInLine = m.range.first,
                            endCharInLine = m.range.last + 1,
                            previewText = text.take(120)
                        )
                    }
                } else {
                    var fromIdx = 0
                    while (true) {
                        val found = text.indexOf(query, startIndex = fromIdx, ignoreCase = !caseSensitive)
                        if (found < 0) break
                        if (results.size >= maxMatches) return@withContext results
                        results += TextSearchMatch(
                            chunkIndex = cIdx,
                            lineInChunk = lIdx,
                            globalVisualLine = meta.startVisualLine + lIdx,
                            startCharInLine = found,
                            endCharInLine = found + query.length,
                            previewText = text.take(120)
                        )
                        fromIdx = (found + query.length.coerceAtLeast(1))
                    }
                }
            }
        }
        results
    }

    fun replaceSingleMatch(match: TextSearchMatch, replacement: String): Boolean = synchronized(chunkLock) {
        val lines = getChunkLines(match.chunkIndex).toMutableList()
        val target = lines.getOrNull(match.lineInChunk) ?: return false
        if (match.startCharInLine < 0 || match.endCharInLine > target.text.length) return false
        val updatedLineText = buildString {
            append(target.text, 0, match.startCharInLine)
            append(replacement)
            append(target.text, match.endCharInLine, target.text.length)
        }
        val oldCopy = lines.toList()
        lines[match.lineInChunk] = target.copy(text = updatedLineText)
        val reSplit = splitSingleVisualLineIfNeeded(lines)
        undoStack.addLast(ChunkEditUndoEntry(mapOf(match.chunkIndex to (oldCopy to reSplit))))
        if (undoStack.size > MAX_UNDO_STEPS) undoStack.removeFirst()
        redoStack.clear()
        dirtyChunks[match.chunkIndex] = reSplit
        recomputeChunkLineOffsets()
        true
    }

    suspend fun replaceAll(
        query: String,
        replacement: String,
        caseSensitive: Boolean = false,
        useRegex: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        if (query.isEmpty()) return@withContext 0
        val regex = if (useRegex) {
            val opts = if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
            Regex(query, opts)
        } else {
            null
        }
        var totalReplacements = 0
        val undoChanges = LinkedHashMap<Int, Pair<List<TextVisualLine>, List<TextVisualLine>>>()
        val total = chunkCount
        for (cIdx in 0 until total) {
            coroutineContext.ensureActive()
            val lines = getChunkLines(cIdx)
            var chunkChanged = false
            val updated = ArrayList<TextVisualLine>(lines.size)
            for (line in lines) {
                if (regex != null) {
                    val count = regex.findAll(line.text).count()
                    if (count > 0) {
                        totalReplacements += count
                        chunkChanged = true
                        updated += line.copy(text = regex.replace(line.text, replacement))
                    } else {
                        updated += line
                    }
                } else {
                    val occurrences = countOccurrences(line.text, query, !caseSensitive)
                    if (occurrences > 0) {
                        totalReplacements += occurrences
                        chunkChanged = true
                        updated += line.copy(
                            text = line.text.replace(query, replacement, ignoreCase = !caseSensitive)
                        )
                    } else {
                        updated += line
                    }
                }
            }
            if (chunkChanged) {
                undoChanges[cIdx] = lines to splitSingleVisualLineIfNeeded(updated)
            }
        }
        if (undoChanges.isNotEmpty()) {
            synchronized(chunkLock) {
                undoChanges.forEach { (idx, pair) ->
                    dirtyChunks[idx] = pair.second
                }
                undoStack.addLast(ChunkEditUndoEntry(undoChanges))
                if (undoStack.size > MAX_UNDO_STEPS) undoStack.removeFirst()
                redoStack.clear()
                recomputeChunkLineOffsets()
            }
        }
        totalReplacements
    }

    /**
     * Atomically commits the edited document back to [targetFs] at [targetPath] using a sibling
     * temp file + `fd.sync()` + `Files.move(..., REPLACE_EXISTING)` on local filesystems, or
     * verified staging before writing on SAF trees.
     */
    suspend fun exportFullText(): String = withContext(Dispatchers.IO) {
        val baos = java.io.ByteArrayOutputStream()
        writeDocumentBytesToStream(baos)
        baos.toString(charset.name())
    }

    suspend fun saveWithRemoteLockAndEtag(
        targetFs: ExplorerFileSystem,
        targetPath: String,
        mimeType: String = "text/plain",
        lockToken: String? = null,
        ifMatchEtag: String? = null
    ) = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val staged = File.createTempFile("text_dav_save_", ".tmp")
        var rafClosed = false
        try {
            FileOutputStream(staged).use { fos ->
                writeDocumentBytesToStream(fos)
                fos.flush()
            }
            synchronized(rafLock) {
                rafClosed = true
                runCatching { raf.close() }
            }
            staged.inputStream().buffered().use { input ->
                targetFs.saveWithLockAndEtag(
                    path = targetPath,
                    mimeType = mimeType,
                    totalBytes = staged.length(),
                    input = input,
                    lockToken = lockToken,
                    ifMatchEtag = ifMatchEtag
                )
            }
            runCatching { targetFs.openRandomAccess(targetPath) }.getOrNull()?.let { reopened ->
                resetStateAfterLocalSave(reopened)
            }
        } catch (t: Throwable) {
            if (rafClosed) {
                runCatching { targetFs.openRandomAccess(targetPath) }.getOrNull()?.let { reopened ->
                    synchronized(rafLock) { raf = reopened }
                }
            }
            throw t
        } finally {
            runCatching { staged.delete() }
        }
    }

    suspend fun saveAtomically(
        targetFs: ExplorerFileSystem,
        targetPath: String,
        mimeType: String = "text/plain",
        spaceChecker: ArchiveSpaceChecker = ArchiveSpaceChecker()
    ) = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val estimatedBytes = estimateTotalSaveBytes()
        spaceChecker.ensureSufficientSpace(targetFs, targetPath, estimatedBytes)

        if (targetFs.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            val destFile = File(ExplorerPathUtils.normalizePath(targetPath))
            val parentDir = destFile.parentFile ?: throw IOException("Missing parent directory for $targetPath")
            if (!parentDir.exists()) parentDir.mkdirs()
            val tempSibling = File(parentDir, ".save_${UUID.randomUUID().toString().take(8)}_${destFile.name}")
            try {
                FileOutputStream(tempSibling).use { fos ->
                    writeDocumentBytesToStream(fos)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                synchronized(rafLock) {
                    runCatching { raf.close() }
                }
                Files.move(
                    tempSibling.toPath(),
                    destFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
                val reopened = targetFs.openRandomAccess(targetPath)
                resetStateAfterLocalSave(reopened)
            } catch (t: Throwable) {
                runCatching { tempSibling.delete() }
                if (destFile.exists()) {
                    runCatching { targetFs.openRandomAccess(targetPath) }.getOrNull()?.let { reopened ->
                        synchronized(rafLock) { raf = reopened }
                    }
                }
                throw t
            }
        } else {
            val staged = File.createTempFile("text_save_", ".tmp")
            val parentDir = ExplorerPathUtils.parentPath(targetPath, targetFs.rootPath) ?: targetFs.rootPath
            val destName = targetPath.trimEnd('/').substringAfterLast('/').ifBlank { "document.txt" }
            val tempPath = ExplorerPathUtils.joinPath(
                parentDir,
                ".tmp_${UUID.randomUUID().toString().take(8)}_$destName"
            )
            var rafClosedForCommit = false
            var commitSucceeded = false
            try {
                FileOutputStream(staged).use { fos ->
                    writeDocumentBytesToStream(fos)
                    fos.flush()
                }
                // Keep raf open and targetPath untouched until the complete edited file finishes uploading.
                targetFs.openOutputStream(tempPath, mimeType = mimeType, append = false).use { out ->
                    staged.inputStream().use { input ->
                        input.copyTo(out, 64 * 1024)
                    }
                    out.flush()
                }

                synchronized(rafLock) {
                    rafClosedForCommit = true
                    runCatching { raf.close() }
                }
                commitNonLocalTempFile(
                    targetFs = targetFs,
                    tempPath = tempPath,
                    destPath = targetPath,
                    destName = destName,
                    parentDir = parentDir
                )
                commitSucceeded = true

                runCatching { targetFs.openRandomAccess(targetPath) }.getOrNull()?.let { reopened ->
                    resetStateAfterLocalSave(reopened)
                }
            } finally {
                if (!commitSucceeded) {
                    withContext(NonCancellable) {
                        runCatching { targetFs.delete(tempPath, recursive = false) }
                        if (rafClosedForCommit) {
                            runCatching { targetFs.openRandomAccess(targetPath) }.getOrNull()?.let { reopened ->
                                synchronized(rafLock) { raf = reopened }
                            }
                        }
                    }
                }
                runCatching { staged.delete() }
            }
        }
    }

    internal suspend fun commitNonLocalTempFile(
        targetFs: ExplorerFileSystem,
        tempPath: String,
        destPath: String,
        destName: String,
        parentDir: String
    ) {
        val existing = runCatching { targetFs.stat(destPath) }.getOrNull()
        if (existing == null) {
            targetFs.rename(tempPath, destName)
            return
        }
        val backupName = ".bak_${UUID.randomUUID().toString().take(8)}_$destName"
        val backupPath = ExplorerPathUtils.joinPath(parentDir, backupName)
        val backedUp = runCatching {
            targetFs.rename(destPath, backupName)
            true
        }.getOrDefault(false)
        if (backedUp) {
            try {
                targetFs.rename(tempPath, destName)
                withContext(NonCancellable) {
                    runCatching { targetFs.delete(backupPath, recursive = false) }
                }
            } catch (t: Throwable) {
                withContext(NonCancellable) {
                    runCatching { targetFs.rename(backupPath, destName) }
                }
                throw t
            }
            return
        }
        val directMoved = runCatching {
            targetFs.rename(tempPath, destName)
            true
        }.getOrDefault(false)
        if (!directMoved) {
            // Only replace once tempPath upload is verified complete on remote storage.
            targetFs.delete(destPath, recursive = false)
            targetFs.rename(tempPath, destName)
        }
    }

    suspend fun saveAtomicallyToUri(
        context: Context,
        targetUri: Uri
    ) = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        if (targetUri.scheme == "file" && !targetUri.path.isNullOrBlank()) {
            val destFile = File(targetUri.path!!)
            val parentDir = destFile.parentFile ?: throw IOException("Missing parent directory")
            if (!parentDir.exists()) parentDir.mkdirs()
            val tempSibling = File(parentDir, ".save_${UUID.randomUUID().toString().take(8)}_${destFile.name}")
            try {
                FileOutputStream(tempSibling).use { fos ->
                    writeDocumentBytesToStream(fos)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                synchronized(rafLock) {
                    runCatching { raf.close() }
                }
                Files.move(tempSibling.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                val javaRaf = RandomAccessFile(destFile, "r")
                val reopened = object : ExplorerRandomAccess {
                    override val length: Long = destFile.length()
                    override fun seek(position: Long) = javaRaf.seek(position)
                    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                        javaRaf.read(buffer, offset, byteCount)
                    override fun close() = javaRaf.close()
                }
                resetStateAfterLocalSave(reopened)
            } catch (t: Throwable) {
                runCatching { tempSibling.delete() }
                throw t
            }
        } else {
            val staged = File.createTempFile("text_uri_save_", ".tmp")
            try {
                FileOutputStream(staged).use { fos ->
                    writeDocumentBytesToStream(fos)
                    fos.flush()
                }
                val out = context.contentResolver.openOutputStream(targetUri, "wt")
                    ?: context.contentResolver.openOutputStream(targetUri)
                    ?: throw IOException("Unable to open output stream for $targetUri")
                out.use { stream ->
                    staged.inputStream().use { input -> input.copyTo(stream, 64 * 1024) }
                    stream.flush()
                }
            } finally {
                runCatching { staged.delete() }
            }
        }
    }

    private suspend fun writeDocumentBytesToStream(out: java.io.OutputStream) {
        if (hasBom && bomBytes.isNotEmpty()) {
            out.write(bomBytes)
        }
        val activeCharset = charset
        val leToken = lineEnding.token
        val totalChunks = chunkCount
        val rawBuf = ByteArray(64 * 1024)

        for (cIdx in 0 until totalChunks) {
            coroutineContext.ensureActive()
            val dirtyLines = synchronized(chunkLock) { dirtyChunks[cIdx] }
            if (dirtyLines != null) {
                val text = buildString {
                    dirtyLines.forEach { line ->
                        append(line.text)
                        if (line.hasTrailingNewline) append(leToken)
                    }
                }
                out.write(text.toByteArray(activeCharset))
            } else {
                val meta = getChunkMeta(cIdx) ?: continue
                var remaining = (meta.endByteOffset - meta.startByteOffset).coerceAtLeast(0L)
                var pos = meta.startByteOffset
                while (remaining > 0L) {
                    coroutineContext.ensureActive()
                    val toRead = minOf(remaining, rawBuf.size.toLong()).toInt()
                    val r = synchronized(rafLock) {
                        raf.seek(pos)
                        raf.read(rawBuf, 0, toRead)
                    }
                    if (r <= 0) break
                    out.write(rawBuf, 0, r)
                    pos += r
                    remaining -= r
                }
            }
        }
    }

    private fun estimateTotalSaveBytes(): Long {
        var total = bomBytes.size.toLong()
        synchronized(chunkLock) {
            chunks.forEachIndexed { idx, meta ->
                val dirty = dirtyChunks[idx]
                total += if (dirty != null) {
                    dirty.sumOf { it.text.length.toLong() + 2L } * 2L
                } else {
                    (meta.endByteOffset - meta.startByteOffset).coerceAtLeast(0L)
                }
            }
        }
        return total
    }

    private fun readAndDecodeChunk(meta: TextChunkIndex): List<TextVisualLine> {
        val byteCount = (meta.endByteOffset - meta.startByteOffset).toInt().coerceAtLeast(0)
        if (byteCount == 0) return listOf(TextVisualLine("", hasTrailingNewline = false))
        val bytes = ByteArray(byteCount)
        var offset = 0
        synchronized(rafLock) {
            raf.seek(meta.startByteOffset)
            while (offset < byteCount) {
                val r = raf.read(bytes, offset, byteCount - offset)
                if (r <= 0) break
                offset += r
            }
        }
        val decoded = String(bytes, 0, offset, charset)
        return splitTextIntoVisualLines(decoded)
    }

    private fun splitTextIntoVisualLines(rawText: String): List<TextVisualLine> {
        if (rawText.isEmpty()) return listOf(TextVisualLine("", hasTrailingNewline = false))
        val out = mutableListOf<TextVisualLine>()
        var lineStart = 0
        val len = rawText.length
        while (lineStart < len) {
            val lfIdx = rawText.indexOf('\n', lineStart)
            val lineEnd = if (lfIdx >= 0) lfIdx else len
            val hasNewline = lfIdx >= 0
            val stripCrEnd = if (lineEnd > lineStart && rawText[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
            val logicalLine = rawText.substring(lineStart, stripCrEnd)

            if (logicalLine.length <= MAX_VISUAL_SEGMENT_CHARS) {
                out += TextVisualLine(
                    text = logicalLine,
                    hasTrailingNewline = hasNewline,
                    isContinuation = false
                )
            } else {
                var segStart = 0
                var first = true
                while (segStart < logicalLine.length) {
                    val segEnd = (segStart + MAX_VISUAL_SEGMENT_CHARS).coerceAtMost(logicalLine.length)
                    val isLastSeg = segEnd == logicalLine.length
                    out += TextVisualLine(
                        text = logicalLine.substring(segStart, segEnd),
                        hasTrailingNewline = isLastSeg && hasNewline,
                        isContinuation = !first
                    )
                    first = false
                    segStart = segEnd
                }
            }
            if (!hasNewline) break
            lineStart = lfIdx + 1
        }
        return if (out.isEmpty()) listOf(TextVisualLine("", hasTrailingNewline = false)) else out
    }

    private fun splitSingleVisualLineIfNeeded(lines: List<TextVisualLine>): List<TextVisualLine> {
        val raw = buildString {
            lines.forEach { l ->
                append(l.text)
                if (l.hasTrailingNewline) append('\n')
            }
        }
        return splitTextIntoVisualLines(raw)
    }

    private fun recomputeChunkLineOffsets() {
        var visualCursor = 0
        var logicalCursor = 0
        for (i in chunks.indices) {
            val lines = dirtyChunks[i] ?: cleanCache[i]
            val visCount = lines?.size ?: chunks[i].visualLineCount
            val logCount = lines?.count { it.hasTrailingNewline } ?: chunks[i].logicalLineCount
            chunks[i] = chunks[i].copy(
                startVisualLine = visualCursor,
                visualLineCount = visCount.coerceAtLeast(1),
                startLogicalLine = logicalCursor,
                logicalLineCount = logCount
            )
            visualCursor += visCount.coerceAtLeast(1)
            logicalCursor += logCount
        }
    }

    private fun countOccurrences(haystack: String, needle: String, ignoreCase: Boolean): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = 0
        while (true) {
            val f = haystack.indexOf(needle, idx, ignoreCase)
            if (f < 0) break
            count++
            idx = f + needle.length
        }
        return count
    }

    private suspend fun resetStateAfterLocalSave(newRaf: ExplorerRandomAccess) {
        val activeDetection = TextEncodingDetectionResult(
            charset = charset,
            charsetName = charsetName,
            bomBytes = if (hasBom) bomBytes else ByteArray(0),
            lineEnding = lineEnding,
            isLikelyBinary = isLikelyBinary
        )
        val newChunks = indexChunks(newRaf, activeDetection)
        synchronized(rafLock) {
            raf = newRaf
            fileLengthBytes = newRaf.length.coerceAtLeast(0L)
        }
        synchronized(chunkLock) {
            dirtyChunks.clear()
            cleanCache.clear()
            undoStack.clear()
            redoStack.clear()
            chunks.clear()
            chunks.addAll(newChunks)
        }
    }

    override fun close() {
        synchronized(rafLock) {
            runCatching { raf.close() }
        }
        backingTempFile?.let { runCatching { it.delete() } }
    }

    companion object {
        private const val MAX_CACHED_CHUNKS = 12
        private const val TARGET_CHUNK_BYTES = 32 * 1024
        private const val TARGET_LINES_PER_CHUNK = 200
        private const val MAX_VISUAL_SEGMENT_CHARS = 4096
        private const val MAX_BYTES_BEFORE_SOFT_SPLIT = 16 * 1024
        private const val MAX_UNDO_STEPS = 40

        suspend fun openFromText(
            text: String,
            stagingDir: File
        ): ChunkedTextBuffer = withContext(Dispatchers.IO) {
            val baseDir = stagingDir.apply { mkdirs() }
            val temp = File.createTempFile("nc_note_", ".md", baseDir)
            val bytes = text.toByteArray(Charsets.UTF_8)
            temp.writeBytes(bytes)
            val javaRaf = RandomAccessFile(temp, "r")
            val raf = object : ExplorerRandomAccess {
                override val length: Long = temp.length()
                override fun seek(position: Long) = javaRaf.seek(position)
                override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                    javaRaf.read(buffer, offset, byteCount)
                override fun close() = javaRaf.close()
            }
            try {
                val sampleSize = minOf(bytes.size, 64 * 1024)
                val detection = TextEncodingDetector.detectFromSample(bytes, sampleSize)
                val chunks = indexChunks(raf, detection)
                ChunkedTextBuffer(
                    raf = raf,
                    backingTempFile = temp,
                    initialDetection = detection,
                    initialChunks = chunks
                )
            } catch (t: Throwable) {
                runCatching { raf.close() }
                runCatching { temp.delete() }
                throw t
            }
        }

        suspend fun openUri(
            context: Context,
            uri: Uri,
            stagingDir: File? = null
        ): ChunkedTextBuffer = withContext(Dispatchers.IO) {
            var stagedTemp: File? = null
            val raf: ExplorerRandomAccess = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val file = File(uri.path!!)
                val javaRaf = RandomAccessFile(file, "r")
                object : ExplorerRandomAccess {
                    override val length: Long = runCatching { javaRaf.length() }.getOrDefault(file.length())
                    override fun seek(position: Long) = javaRaf.seek(position)
                    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                        javaRaf.read(buffer, offset, byteCount)

                    override fun close() = javaRaf.close()
                }
            } else {
                val baseDir = (stagingDir ?: File(context.cacheDir, "explorer_staging")).apply { mkdirs() }
                val temp = File.createTempFile("text_uri_", ".bin", baseDir)
                stagedTemp = temp
                val inStream = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to open text file: $uri")
                inStream.use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output, 64 * 1024)
                    }
                }
                val javaRaf = RandomAccessFile(temp, "r")
                object : ExplorerRandomAccess {
                    override val length: Long = temp.length()
                    override fun seek(position: Long) = javaRaf.seek(position)
                    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                        javaRaf.read(buffer, offset, byteCount)

                    override fun close() = javaRaf.close()
                }
            }

            try {
                val sampleSize = minOf(raf.length, 64L * 1024L).toInt().coerceAtLeast(0)
                val sample = ByteArray(sampleSize)
                var readSoFar = 0
                raf.seek(0L)
                while (readSoFar < sampleSize) {
                    val r = raf.read(sample, readSoFar, sampleSize - readSoFar)
                    if (r <= 0) break
                    readSoFar += r
                }
                val detection = TextEncodingDetector.detectFromSample(sample, readSoFar)
                val chunks = indexChunks(raf, detection)
                ChunkedTextBuffer(
                    raf = raf,
                    backingTempFile = stagedTemp,
                    initialDetection = detection,
                    initialChunks = chunks
                )
            } catch (t: Throwable) {
                runCatching { raf.close() }
                stagedTemp?.let { runCatching { it.delete() } }
                throw t
            }
        }

        suspend fun open(
            fs: ExplorerFileSystem,
            path: String,
            stagingDir: File? = null
        ): ChunkedTextBuffer = withContext(Dispatchers.IO) {
            var stagedTemp: File? = null
            val raf: ExplorerRandomAccess = try {
                fs.openRandomAccess(path)
            } catch (_: Throwable) {
                val baseDir = (stagingDir ?: File(System.getProperty("java.io.tmpdir") ?: ".")).apply { mkdirs() }
                val temp = File.createTempFile("text_stage_", ".bin", baseDir)
                stagedTemp = temp
                fs.openInputStream(path).use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output, 64 * 1024)
                    }
                }
                val javaRaf = RandomAccessFile(temp, "r")
                object : ExplorerRandomAccess {
                    override val length: Long = temp.length()
                    override fun seek(position: Long) = javaRaf.seek(position)
                    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int =
                        javaRaf.read(buffer, offset, byteCount)

                    override fun close() = javaRaf.close()
                }
            }

            try {
                val sampleSize = minOf(raf.length, 64L * 1024L).toInt().coerceAtLeast(0)
                val sample = ByteArray(sampleSize)
                var readSoFar = 0
                raf.seek(0L)
                while (readSoFar < sampleSize) {
                    val r = raf.read(sample, readSoFar, sampleSize - readSoFar)
                    if (r <= 0) break
                    readSoFar += r
                }
                val detection = TextEncodingDetector.detectFromSample(sample, readSoFar)
                val chunks = indexChunks(raf, detection)
                ChunkedTextBuffer(
                    raf = raf,
                    backingTempFile = stagedTemp,
                    initialDetection = detection,
                    initialChunks = chunks
                )
            } catch (t: Throwable) {
                runCatching { raf.close() }
                stagedTemp?.let { runCatching { it.delete() } }
                throw t
            }
        }

        private suspend fun indexChunks(
            raf: ExplorerRandomAccess,
            detection: TextEncodingDetectionResult
        ): List<TextChunkIndex> {
            val totalLen = raf.length.coerceAtLeast(0L)
            val startOffset = detection.bomLengthBytes.toLong().coerceAtMost(totalLen)
            if (totalLen <= startOffset) {
                return listOf(
                    TextChunkIndex(
                        chunkIndex = 0,
                        startByteOffset = startOffset,
                        endByteOffset = startOffset,
                        startVisualLine = 0,
                        visualLineCount = 1,
                        startLogicalLine = 0,
                        logicalLineCount = 0
                    )
                )
            }

            val isUtf16 = detection.charsetName.startsWith("UTF-16", ignoreCase = true)
            val isUtf8 = detection.charsetName.equals("UTF-8", ignoreCase = true)
            val chunks = mutableListOf<TextChunkIndex>()
            val buf = ByteArray(64 * 1024)

            var pos = startOffset
            var chunkStart = startOffset
            var chunkVisualLines = 0
            var chunkLogicalLines = 0
            var totalVisual = 0
            var totalLogical = 0
            var currentLineBytes = 0L

            raf.seek(startOffset)
            while (pos < totalLen) {
                coroutineContext.ensureActive()
                val read = raf.read(buf, 0, buf.size)
                if (read <= 0) break

                var i = 0
                while (i < read) {
                    val b = buf[i]
                    val absBytePos = pos + i + 1
                    val isNewline = if (isUtf16) {
                        val nextByte = if (i + 1 < read) buf[i + 1].toInt() and 0xFF else -1
                        if (detection.charsetName.equals("UTF-16LE", ignoreCase = true)) {
                            b == '\n'.code.toByte() && nextByte == 0
                        } else {
                            b == 0.toByte() && nextByte == '\n'.code
                        }
                    } else {
                        b == '\n'.code.toByte()
                    }

                    currentLineBytes++

                    if (isNewline) {
                        val advance = if (isUtf16 && i + 1 < read) 2 else 1
                        val newlineEndOffset = pos + i + advance
                        val extraVisualForLongLine = ((currentLineBytes - 1) / MAX_VISUAL_SEGMENT_CHARS)
                            .toInt()
                            .coerceAtLeast(0)
                        chunkVisualLines += 1 + extraVisualForLongLine
                        chunkLogicalLines++
                        currentLineBytes = 0L

                        val chunkByteLen = newlineEndOffset - chunkStart
                        if (chunkByteLen >= TARGET_CHUNK_BYTES || chunkVisualLines >= TARGET_LINES_PER_CHUNK) {
                            chunks += TextChunkIndex(
                                chunkIndex = chunks.size,
                                startByteOffset = chunkStart,
                                endByteOffset = newlineEndOffset,
                                startVisualLine = totalVisual,
                                visualLineCount = chunkVisualLines.coerceAtLeast(1),
                                startLogicalLine = totalLogical,
                                logicalLineCount = chunkLogicalLines
                            )
                            totalVisual += chunkVisualLines.coerceAtLeast(1)
                            totalLogical += chunkLogicalLines
                            chunkStart = newlineEndOffset
                            chunkVisualLines = 0
                            chunkLogicalLines = 0
                        }
                        i += advance
                        continue
                    }

                    // Soft-split huge single-line files (e.g. multi-MB minified JSON)
                    val safeBoundary = when {
                        isUtf16 -> (absBytePos - startOffset) % 2L == 0L
                        isUtf8 -> {
                            val nextIdx = i + 1
                            nextIdx >= read || (buf[nextIdx].toInt() and 0xC0) != 0x80
                        }
                        else -> true
                    }
                    if (currentLineBytes >= MAX_BYTES_BEFORE_SOFT_SPLIT && safeBoundary) {
                        val softVisual = ((currentLineBytes + MAX_VISUAL_SEGMENT_CHARS - 1) / MAX_VISUAL_SEGMENT_CHARS)
                            .toInt()
                            .coerceAtLeast(1)
                        chunkVisualLines += softVisual
                        currentLineBytes = 0L
                        if ((absBytePos - chunkStart) >= TARGET_CHUNK_BYTES || chunkVisualLines >= TARGET_LINES_PER_CHUNK) {
                            chunks += TextChunkIndex(
                                chunkIndex = chunks.size,
                                startByteOffset = chunkStart,
                                endByteOffset = absBytePos,
                                startVisualLine = totalVisual,
                                visualLineCount = chunkVisualLines.coerceAtLeast(1),
                                startLogicalLine = totalLogical,
                                logicalLineCount = chunkLogicalLines
                            )
                            totalVisual += chunkVisualLines.coerceAtLeast(1)
                            totalLogical += chunkLogicalLines
                            chunkStart = absBytePos
                            chunkVisualLines = 0
                            chunkLogicalLines = 0
                        }
                    }
                    i++
                }
                pos += read
            }

            if (chunkStart < totalLen || chunks.isEmpty()) {
                val tailVisual = if (currentLineBytes > 0L) {
                    chunkVisualLines + ((currentLineBytes + MAX_VISUAL_SEGMENT_CHARS - 1) / MAX_VISUAL_SEGMENT_CHARS)
                        .toInt()
                        .coerceAtLeast(1)
                } else {
                    chunkVisualLines.coerceAtLeast(1)
                }
                chunks += TextChunkIndex(
                    chunkIndex = chunks.size,
                    startByteOffset = chunkStart,
                    endByteOffset = totalLen,
                    startVisualLine = totalVisual,
                    visualLineCount = tailVisual.coerceAtLeast(1),
                    startLogicalLine = totalLogical,
                    logicalLineCount = chunkLogicalLines
                )
            }
            return chunks
        }
    }
}
