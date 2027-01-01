package com.danielsapps.suite1337.core.explorer.texteditor

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSpaceChecker
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.viewers.ChunkedTextBuffer
import java.io.Closeable
import java.io.File
import java.io.OutputStream

data class LineCol(val line: Int, val col: Int)

data class TextEditOp(
    val startOffset: Int,
    val deleteLength: Int,
    val insertText: String
)

private data class Piece(
    val isAppend: Boolean,
    val slabIndex: Int,
    val start: Int,
    val length: Int,
    val newlineOffsets: IntArray
) {
    val newlineCount: Int get() = newlineOffsets.size
}

private data class UndoTransaction(
    val piecesBefore: List<Piece>,
    val piecesAfter: List<Piece>,
    val generationBefore: Long,
    val generationAfter: Long,
    val estimatedWeightChars: Long,
    val coalesceKey: String?,
    val timestampMs: Long
)

/**
 * Pure-Kotlin line-indexed piece-table text buffer supporting:
 * - Immutable original `CharArray` slabs + chunked append slabs (`64 Ki` chars each)
 * - `O(log P)` offset & line lookup via lazy prefix sums (`pieceCharStarts` / `pieceLineStarts`)
 * - Memory-bounded undo/redo stack with coalescing & atomic edit groups
 * - Distinct **Reinterpret With Encoding** vs. **Convert To Encoding** + EOL normalization
 * - Streaming `.1337part` atomic write-back over any [ExplorerFileSystem]
 * - Automatic fast windowed **Read-Only Large-File Mode** (`> 32 MiB`) backed by [ChunkedTextBuffer]
 */
class PieceTableTextBuffer private constructor(
    initialOriginalSlabs: List<CharArray>,
    initialEncoding: NotepadEncoding,
    initialLineEnding: NotepadLineEnding,
    initialFileLengthBytes: Long,
    val isLikelyBinary: Boolean,
    private var retainedRawBytes: ByteArray?,
    private var retainedRawTempFile: File?,
    private var largeChunkedDelegate: ChunkedTextBuffer?
) : Closeable {

    private val lock = Any()

    private var originalSlabs: MutableList<CharArray> = initialOriginalSlabs.toMutableList()
    private val appendSlabs = ArrayList<CharArray>()
    private var appendWriteOffset = 0

    private var pieces = ArrayList<Piece>()
    private var indexDirty = true
    private var pieceCharStarts = IntArray(0)
    private var pieceLineStarts = IntArray(0)
    private var cachedCharLength = 0
    private var cachedNewlineCount = 0

    private val undoStack = ArrayDeque<UndoTransaction>()
    private val redoStack = ArrayDeque<UndoTransaction>()
    private var undoWeightChars = 0L

    private var atomicGroupDepth = 0
    private var atomicGroupStartPieces: List<Piece>? = null
    private var atomicGroupStartGen = 0L

    @Volatile
    var encoding: NotepadEncoding = initialEncoding
        private set

    @Volatile
    var lineEnding: NotepadLineEnding = initialLineEnding
        private set

    @Volatile
    var fileLengthBytes: Long = initialFileLengthBytes.coerceAtLeast(0L)
        private set

    @Volatile
    var mutationGeneration: Long = 0L
        private set

    @Volatile
    private var savedGeneration: Long = 0L

    @Volatile
    var isLargeFileReadOnly: Boolean = largeChunkedDelegate != null
        private set

    val isChunkedLargeFileMode: Boolean
        get() = largeChunkedDelegate != null

    val charLength: Int
        get() = synchronized(lock) {
            largeChunkedDelegate?.let { return it.fileLengthBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
            ensureIndexLocked()
            cachedCharLength
        }

    val lineCount: Int
        get() = synchronized(lock) {
            largeChunkedDelegate?.let { return it.totalVisualLineCount.coerceAtLeast(1) }
            ensureIndexLocked()
            (cachedNewlineCount + 1).coerceAtLeast(1)
        }

    val pieceCount: Int
        get() = synchronized(lock) { pieces.size }

    val isDirty: Boolean
        get() = synchronized(lock) {
            largeChunkedDelegate?.let { return it.isDirty }
            mutationGeneration != savedGeneration
        }

    val canUndo: Boolean
        get() = synchronized(lock) {
            largeChunkedDelegate?.let { return it.canUndo }
            undoStack.isNotEmpty()
        }

    val canRedo: Boolean
        get() = synchronized(lock) {
            largeChunkedDelegate?.let { return it.canRedo }
            redoStack.isNotEmpty()
        }

    init {
        if (largeChunkedDelegate == null) {
            rebuildInitialPiecesFromOriginalSlabsLocked()
        }
    }

    private fun rebuildInitialPiecesFromOriginalSlabsLocked() {
        pieces.clear()
        originalSlabs.forEachIndexed { slabIdx, slab ->
            if (slab.isNotEmpty()) {
                val nl = PieceTableStorageIo.scanNewlineOffsets(slab, 0, slab.size)
                pieces.add(Piece(isAppend = false, slabIndex = slabIdx, start = 0, length = slab.size, newlineOffsets = nl))
            }
        }
        indexDirty = true
        ensureIndexLocked()
    }

    private fun ensureIndexLocked() {
        if (!indexDirty) return
        val n = pieces.size
        pieceCharStarts = IntArray(n)
        pieceLineStarts = IntArray(n)
        var charCursor = 0
        var lineCursor = 0
        for (i in 0 until n) {
            val p = pieces[i]
            pieceCharStarts[i] = charCursor
            pieceLineStarts[i] = lineCursor
            charCursor += p.length
            lineCursor += p.newlineCount
        }
        cachedCharLength = charCursor
        cachedNewlineCount = lineCursor
        indexDirty = false
    }

    fun enableChunkedEditing() {
        if (largeChunkedDelegate != null) {
            isLargeFileReadOnly = false
        }
    }

    fun getChunkedDelegate(): ChunkedTextBuffer? = largeChunkedDelegate

    fun getLine(lineIndex: Int): String = synchronized(lock) {
        val delegate = largeChunkedDelegate
        if (delegate != null) {
            return delegate.getVisualLine(lineIndex.coerceIn(0, (delegate.totalVisualLineCount - 1).coerceAtLeast(0)))
                ?.first?.text.orEmpty()
        }
        ensureIndexLocked()
        val total = (cachedNewlineCount + 1).coerceAtLeast(1)
        val clamped = lineIndex.coerceIn(0, total - 1)
        val start = getLineStartOffsetLocked(clamped)
        val end = getLineEndOffsetLocked(clamped)
        readRangeLocked(start, end)
    }

    fun getLineStartOffset(lineIndex: Int): Int = synchronized(lock) {
        ensureIndexLocked()
        getLineStartOffsetLocked(lineIndex)
    }

    fun getLineEndOffset(lineIndex: Int): Int = synchronized(lock) {
        ensureIndexLocked()
        getLineEndOffsetLocked(lineIndex)
    }

    fun getLineRange(lineIndex: Int): IntRange = synchronized(lock) {
        ensureIndexLocked()
        val start = getLineStartOffsetLocked(lineIndex)
        val end = getLineEndOffsetLocked(lineIndex)
        start until end
    }

    fun offsetToLineCol(offset: Int): LineCol = synchronized(lock) {
        ensureIndexLocked()
        val clamped = offset.coerceIn(0, cachedCharLength)
        if (clamped == 0 || cachedNewlineCount == 0) return LineCol(0, clamped)
        val pieceIdx = findPieceIndexForCharLocked(clamped)
        val p = pieces[pieceIdx]
        val local = (clamped - pieceCharStarts[pieceIdx]).coerceIn(0, p.length)
        val precedingNlInPiece = PieceTableStorageIo.countLessThan(p.newlineOffsets, local)
        val line = pieceLineStarts[pieceIdx] + precedingNlInPiece
        val lineStart = getLineStartOffsetLocked(line)
        return LineCol(line, (clamped - lineStart).coerceAtLeast(0))
    }

    fun lineColToOffset(lineIndex: Int, column: Int): Int = synchronized(lock) {
        ensureIndexLocked()
        val total = (cachedNewlineCount + 1).coerceAtLeast(1)
        val clampedLine = lineIndex.coerceIn(0, total - 1)
        val start = getLineStartOffsetLocked(clampedLine)
        val end = getLineEndOffsetLocked(clampedLine)
        return (start + column.coerceAtLeast(0)).coerceIn(start, end)
    }

    fun readRange(startOffset: Int, endExclusive: Int): String = synchronized(lock) {
        if (largeChunkedDelegate != null) {
            return readChunkedSample(endExclusive.coerceAtLeast(0))
        }
        ensureIndexLocked()
        readRangeLocked(startOffset, endExclusive)
    }

    fun exportAllText(): String = synchronized(lock) {
        if (largeChunkedDelegate != null) return readChunkedSample(MAX_CHUNKED_SYNC_EXPORT_CHARS)
        ensureIndexLocked()
        readRangeLocked(0, cachedCharLength)
    }

    private fun readChunkedSample(maxChars: Int): String {
        val delegate = largeChunkedDelegate ?: return ""
        val sb = StringBuilder(minOf(maxChars, 16_384))
        for (c in 0 until delegate.chunkCount) {
            if (sb.length >= maxChars) break
            val chunk = delegate.getChunkEditableText(c)
            val take = minOf(chunk.length, maxChars - sb.length)
            sb.append(chunk, 0, take)
        }
        return sb.toString()
    }

    private fun getLineStartOffsetLocked(lineIndex: Int): Int {
        val total = (cachedNewlineCount + 1).coerceAtLeast(1)
        val clamped = lineIndex.coerceIn(0, total - 1)
        if (clamped == 0) return 0
        val targetNl = clamped - 1
        return findNthNewlineOffsetLocked(targetNl) + 1
    }

    private fun getLineEndOffsetLocked(lineIndex: Int): Int {
        val total = (cachedNewlineCount + 1).coerceAtLeast(1)
        val clamped = lineIndex.coerceIn(0, total - 1)
        if (clamped >= cachedNewlineCount) return cachedCharLength
        return findNthNewlineOffsetLocked(clamped)
    }

    private fun findNthNewlineOffsetLocked(nlIndex: Int): Int {
        var low = 0
        var high = pieces.lastIndex
        var candidate = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            val startNl = pieceLineStarts[mid]
            val endNl = startNl + pieces[mid].newlineCount
            when {
                nlIndex < startNl -> high = mid - 1
                nlIndex >= endNl -> low = mid + 1
                else -> {
                    candidate = mid
                    break
                }
            }
        }
        val p = pieces[candidate]
        val localIdx = (nlIndex - pieceLineStarts[candidate]).coerceIn(0, p.newlineOffsets.lastIndex)
        return pieceCharStarts[candidate] + p.newlineOffsets[localIdx]
    }

    private fun findPieceIndexForCharLocked(offset: Int): Int {
        var low = 0
        var high = pieces.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val start = pieceCharStarts[mid]
            val end = start + pieces[mid].length
            when {
                offset < start -> high = mid - 1
                offset >= end && mid < pieces.lastIndex -> low = mid + 1
                else -> return mid
            }
        }
        return pieces.lastIndex.coerceAtLeast(0)
    }

    private fun readRangeLocked(startOffset: Int, endExclusive: Int): String {
        val s = startOffset.coerceIn(0, cachedCharLength)
        val e = endExclusive.coerceIn(s, cachedCharLength)
        if (e <= s || pieces.isEmpty()) return ""
        val sb = StringBuilder(e - s)
        var idx = findPieceIndexForCharLocked(s)
        var remaining = e - s
        while (idx < pieces.size && remaining > 0) {
            val p = pieces[idx]
            val pStart = pieceCharStarts[idx]
            val relStart = (s - pStart).coerceAtLeast(0)
            val take = minOf(p.length - relStart, remaining)
            if (take > 0) {
                val slab = slabFor(p)
                sb.appendRange(slab, p.start + relStart, p.start + relStart + take)
                remaining -= take
            }
            idx++
        }
        return sb.toString()
    }

    fun insert(
        offset: Int,
        text: String,
        coalesceKey: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (text.isEmpty() || isLargeFileReadOnly || largeChunkedDelegate != null) return
        val normalized = NotepadEncodingEngine.normalizeToLf(text)
        synchronized(lock) {
            ensureIndexLocked()
            val pos = offset.coerceIn(0, cachedCharLength)
            val before = if (atomicGroupDepth == 0) snapshotPiecesLocked() else null
            val genBefore = mutationGeneration
            insertNormalizedLocked(pos, normalized)
            mutationGeneration++
            if (before != null) {
                pushUndoLocked(before, snapshotPiecesLocked(), genBefore, mutationGeneration, normalized.length.toLong(), coalesceKey, nowMs)
            }
        }
    }

    fun delete(
        startOffset: Int,
        length: Int,
        coalesceKey: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (length <= 0 || isLargeFileReadOnly || largeChunkedDelegate != null) return
        synchronized(lock) {
            ensureIndexLocked()
            val s = startOffset.coerceIn(0, cachedCharLength)
            val e = (s + length).coerceIn(s, cachedCharLength)
            if (e <= s) return
            val before = if (atomicGroupDepth == 0) snapshotPiecesLocked() else null
            val genBefore = mutationGeneration
            deleteRangeLocked(s, e)
            mutationGeneration++
            if (before != null) {
                pushUndoLocked(before, snapshotPiecesLocked(), genBefore, mutationGeneration, (e - s).toLong(), coalesceKey, nowMs)
            }
        }
    }

    fun replaceRange(startOffset: Int, length: Int, replacement: String) {
        if (isLargeFileReadOnly || largeChunkedDelegate != null) return
        val normalized = NotepadEncodingEngine.normalizeToLf(replacement)
        synchronized(lock) {
            ensureIndexLocked()
            val s = startOffset.coerceIn(0, cachedCharLength)
            val e = (s + length.coerceAtLeast(0)).coerceIn(s, cachedCharLength)
            if (e == s && normalized.isEmpty()) return
            val before = if (atomicGroupDepth == 0) snapshotPiecesLocked() else null
            val genBefore = mutationGeneration
            if (e > s) deleteRangeLocked(s, e)
            if (normalized.isNotEmpty()) insertNormalizedLocked(s, normalized)
            mutationGeneration++
            if (before != null) {
                pushUndoLocked(
                    before,
                    snapshotPiecesLocked(),
                    genBefore,
                    mutationGeneration,
                    (e - s + normalized.length).toLong(),
                    coalesceKey = null,
                    nowMs = System.currentTimeMillis()
                )
            }
        }
    }

    fun applyBatchEdits(edits: List<TextEditOp>) {
        if (edits.isEmpty() || isLargeFileReadOnly || largeChunkedDelegate != null) return
        runAtomicUndoGroup {
            val ordered = edits.sortedByDescending { it.startOffset }
            for (op in ordered) {
                replaceRange(op.startOffset, op.deleteLength, op.insertText)
            }
        }
    }

    fun runAtomicUndoGroup(block: () -> Unit) {
        if (isLargeFileReadOnly || largeChunkedDelegate != null) return
        synchronized(lock) {
            if (atomicGroupDepth == 0) {
                atomicGroupStartPieces = snapshotPiecesLocked()
                atomicGroupStartGen = mutationGeneration
            }
            atomicGroupDepth++
        }
        try {
            block()
        } finally {
            synchronized(lock) {
                atomicGroupDepth = (atomicGroupDepth - 1).coerceAtLeast(0)
                if (atomicGroupDepth == 0) {
                    val startPieces = atomicGroupStartPieces
                    val startGen = atomicGroupStartGen
                    atomicGroupStartPieces = null
                    if (startPieces != null && mutationGeneration != startGen) {
                        val afterPieces = snapshotPiecesLocked()
                        pushUndoLocked(
                            startPieces,
                            afterPieces,
                            startGen,
                            mutationGeneration,
                            weight = (startPieces.size + afterPieces.size) * 32L,
                            coalesceKey = null,
                            nowMs = System.currentTimeMillis()
                        )
                    }
                }
            }
        }
    }

    fun undo(): Boolean = synchronized(lock) {
        largeChunkedDelegate?.let { return it.undo() }
        val tx = undoStack.removeLastOrNull() ?: return false
        undoWeightChars = (undoWeightChars - tx.estimatedWeightChars).coerceAtLeast(0L)
        pieces = ArrayList(tx.piecesBefore)
        mutationGeneration = tx.generationBefore
        indexDirty = true
        ensureIndexLocked()
        redoStack.addLast(tx)
        true
    }

    fun redo(): Boolean = synchronized(lock) {
        largeChunkedDelegate?.let { return it.redo() }
        val tx = redoStack.removeLastOrNull() ?: return false
        pieces = ArrayList(tx.piecesAfter)
        mutationGeneration = tx.generationAfter
        indexDirty = true
        ensureIndexLocked()
        undoStack.addLast(tx)
        undoWeightChars += tx.estimatedWeightChars
        true
    }

    fun reinterpretEncoding(newEncoding: NotepadEncoding): Boolean {
        val delegate = largeChunkedDelegate
        if (delegate != null) {
            return runCatching {
                delegate.setCharset(newEncoding.charsetName)
                encoding = newEncoding
                true
            }.getOrDefault(false)
        }
        val raw = synchronized(lock) {
            retainedRawBytes ?: retainedRawTempFile?.takeIf { it.isFile && it.length() <= MAX_IN_MEMORY_PIECE_BYTES }
                ?.let { runCatching { it.readBytes() }.getOrNull() }
        } ?: return false
        val decoded = NotepadEncodingEngine.reinterpretBytes(raw, newEncoding)
        synchronized(lock) {
            originalSlabs = PieceTableStorageIo.splitIntoSlabs(decoded.textLfNormalized, SLAB_CHARS).toMutableList()
            appendSlabs.clear()
            appendWriteOffset = 0
            encoding = newEncoding
            lineEnding = decoded.lineEnding
            undoStack.clear()
            redoStack.clear()
            undoWeightChars = 0L
            mutationGeneration = 0L
            savedGeneration = 0L
            rebuildInitialPiecesFromOriginalSlabsLocked()
        }
        return true
    }

    fun convertEncoding(newEncoding: NotepadEncoding) {
        synchronized(lock) {
            encoding = newEncoding
            mutationGeneration++
        }
    }

    fun convertLineEnding(newLineEnding: NotepadLineEnding) {
        synchronized(lock) {
            lineEnding = newLineEnding
            mutationGeneration++
        }
    }

    fun replaceEntireText(newText: String) {
        if (isLargeFileReadOnly || largeChunkedDelegate != null) return
        val normalized = NotepadEncodingEngine.normalizeToLf(newText)
        synchronized(lock) {
            ensureIndexLocked()
            val before = if (atomicGroupDepth == 0) snapshotPiecesLocked() else null
            val genBefore = mutationGeneration
            if (cachedCharLength > 0) deleteRangeLocked(0, cachedCharLength)
            if (normalized.isNotEmpty()) insertNormalizedLocked(0, normalized)
            mutationGeneration++
            if (before != null) {
                pushUndoLocked(
                    before,
                    snapshotPiecesLocked(),
                    genBefore,
                    mutationGeneration,
                    normalized.length.toLong(),
                    coalesceKey = null,
                    nowMs = System.currentTimeMillis()
                )
            }
        }
    }

    private fun insertNormalizedLocked(pos: Int, normalized: String) {
        if (normalized.isEmpty()) return
        val newPieces = appendTextToSlabsLocked(normalized)
        if (pieces.isEmpty()) {
            pieces.addAll(newPieces)
            indexDirty = true
            ensureIndexLocked()
            return
        }
        val idx = findPieceIndexForCharLocked(pos)
        val p = pieces[idx]
        val pStart = pieceCharStarts[idx]
        val rel = (pos - pStart).coerceIn(0, p.length)
        val replacement = ArrayList<Piece>(newPieces.size + 2)
        if (rel > 0) replacement.add(slicePiece(p, 0, rel))
        replacement.addAll(newPieces)
        if (rel < p.length) replacement.add(slicePiece(p, rel, p.length))
        pieces.removeAt(idx)
        pieces.addAll(idx, replacement)
        indexDirty = true
        ensureIndexLocked()
    }

    private fun deleteRangeLocked(start: Int, endExclusive: Int) {
        if (endExclusive <= start || pieces.isEmpty()) return
        val startIdx = findPieceIndexForCharLocked(start)
        val endIdx = findPieceIndexForCharLocked((endExclusive - 1).coerceAtLeast(start))
        val firstP = pieces[startIdx]
        val lastP = pieces[endIdx]
        val firstRel = (start - pieceCharStarts[startIdx]).coerceIn(0, firstP.length)
        val lastRel = (endExclusive - pieceCharStarts[endIdx]).coerceIn(0, lastP.length)

        val replacement = ArrayList<Piece>(2)
        if (firstRel > 0) replacement.add(slicePiece(firstP, 0, firstRel))
        if (lastRel < lastP.length) replacement.add(slicePiece(lastP, lastRel, lastP.length))
        for (i in endIdx downTo startIdx) pieces.removeAt(i)
        pieces.addAll(startIdx, replacement)
        indexDirty = true
        ensureIndexLocked()
    }

    private fun appendTextToSlabsLocked(text: String): List<Piece> {
        val created = ArrayList<Piece>()
        var cursor = 0
        while (cursor < text.length) {
            if (appendSlabs.isEmpty() || appendWriteOffset >= appendSlabs.last().size) {
                appendSlabs.add(CharArray(maxOf(SLAB_CHARS, text.length - cursor).coerceAtMost(MAX_APPEND_SLAB_CHARS)))
                appendWriteOffset = 0
            }
            val slabIdx = appendSlabs.lastIndex
            val slab = appendSlabs[slabIdx]
            val space = slab.size - appendWriteOffset
            val take = minOf(space, text.length - cursor)
            text.toCharArray(slab, appendWriteOffset, cursor, cursor + take)
            val nl = PieceTableStorageIo.scanNewlineOffsets(slab, appendWriteOffset, take)
            created.add(Piece(isAppend = true, slabIndex = slabIdx, start = appendWriteOffset, length = take, newlineOffsets = nl))
            appendWriteOffset += take
            cursor += take
        }
        return created
    }

    private fun slicePiece(p: Piece, relStart: Int, relEnd: Int): Piece {
        val newLen = (relEnd - relStart).coerceAtLeast(0)
        val slicedNl = if (p.newlineOffsets.isEmpty()) {
            PieceTableStorageIo.EMPTY_INT_ARRAY
        } else {
            val out = ArrayList<Int>()
            for (nl in p.newlineOffsets) {
                if (nl >= relStart && nl < relEnd) out.add(nl - relStart)
                else if (nl >= relEnd) break
            }
            if (out.isEmpty()) PieceTableStorageIo.EMPTY_INT_ARRAY else out.toIntArray()
        }
        return Piece(p.isAppend, p.slabIndex, p.start + relStart, newLen, slicedNl)
    }

    private fun slabFor(p: Piece): CharArray = if (p.isAppend) appendSlabs[p.slabIndex] else originalSlabs[p.slabIndex]

    private fun snapshotPiecesLocked(): List<Piece> = ArrayList(pieces)

    private fun pushUndoLocked(
        before: List<Piece>,
        after: List<Piece>,
        genBefore: Long,
        genAfter: Long,
        weight: Long,
        coalesceKey: String?,
        nowMs: Long
    ) {
        redoStack.clear()
        val last = undoStack.lastOrNull()
        if (coalesceKey != null && last != null && last.coalesceKey == coalesceKey && (nowMs - last.timestampMs) <= COALESCE_WINDOW_MS) {
            undoStack[undoStack.lastIndex] = last.copy(
                piecesAfter = after,
                generationAfter = genAfter,
                estimatedWeightChars = last.estimatedWeightChars + weight,
                timestampMs = nowMs
            )
            undoWeightChars += weight
        } else {
            undoStack.addLast(UndoTransaction(before, after, genBefore, genAfter, weight, coalesceKey, nowMs))
            undoWeightChars += weight
        }
        while (undoStack.size > MAX_UNDO_ENTRIES || (undoStack.size > 1 && undoWeightChars > MAX_UNDO_CHARS)) {
            val removed = undoStack.removeFirst()
            undoWeightChars = (undoWeightChars - removed.estimatedWeightChars).coerceAtLeast(0L)
        }
    }

    internal fun forEachRawChar(consumer: (Char) -> Unit) {
        val snapshot = synchronized(lock) { ensureIndexLocked(); ArrayList<Piece>(pieces) }
        for (p in snapshot) {
            val slab = synchronized(lock) { slabFor(p) }
            var idx = p.start
            val end = p.start + p.length
            while (idx < end) consumer(slab[idx++])
        }
    }

    /**
     * Streams encoded bytes directly from piece slabs without allocating a giant full-file `String`.
     */
    fun writeToOutputStream(out: OutputStream, trimTrailingWhitespace: Boolean = false) =
        PieceTableStorageIo.writeToOutputStream(this, out, trimTrailingWhitespace)

    internal fun attachRetainedRawTempFile(tmp: File) {
        synchronized(lock) { retainedRawTempFile = tmp }
    }

    suspend fun saveAtomically(
        targetFs: ExplorerFileSystem,
        targetPath: String,
        mimeType: String = "text/plain",
        trimTrailingWhitespace: Boolean = false,
        lockToken: String? = null,
        ifMatchEtag: String? = null,
        spaceChecker: ArchiveSpaceChecker = ArchiveSpaceChecker()
    ) = PieceTableStorageIo.saveAtomically(this, targetFs, targetPath, mimeType, trimTrailingWhitespace, lockToken, ifMatchEtag, spaceChecker)

    suspend fun saveAtomicallyToUri(
        context: Context,
        targetUri: Uri,
        trimTrailingWhitespace: Boolean = false
    ) = PieceTableStorageIo.saveAtomicallyToUri(this, context, targetUri, trimTrailingWhitespace)

    fun markSaved(newFileSizeBytes: Long = fileLengthBytes) {
        synchronized(lock) {
            savedGeneration = mutationGeneration
            fileLengthBytes = newFileSizeBytes.coerceAtLeast(0L)
        }
    }

    override fun close() {
        synchronized(lock) {
            retainedRawBytes = null
            retainedRawTempFile?.let { runCatching { it.delete() } }
            retainedRawTempFile = null
            runCatching { largeChunkedDelegate?.close() }
            largeChunkedDelegate = null
        }
    }

    companion object {
        const val SLAB_CHARS = 65_536
        const val MAX_APPEND_SLAB_CHARS = 131_072
        const val MAX_IN_MEMORY_PIECE_BYTES = 32L * 1024L * 1024L
        const val LARGE_FILE_READ_ONLY_THRESHOLD_BYTES = 32L * 1024L * 1024L
        const val MAX_RETAINED_RAW_BYTES = 8L * 1024L * 1024L
        private const val MAX_CHUNKED_SYNC_EXPORT_CHARS = 2_000_000
        private const val MAX_UNDO_ENTRIES = 250
        private const val MAX_UNDO_CHARS = 8_000_000L
        private const val COALESCE_WINDOW_MS = 900L

        fun fromText(
            text: String,
            encoding: NotepadEncoding = NotepadEncoding.UTF_8,
            lineEnding: NotepadLineEnding = NotepadLineEnding.LF,
            isLikelyBinary: Boolean = false
        ): PieceTableTextBuffer {
            val lf = NotepadEncodingEngine.normalizeToLf(text)
            val raw = NotepadEncodingEngine.convertToBytes(lf, encoding, lineEnding)
            return PieceTableTextBuffer(
                PieceTableStorageIo.splitIntoSlabs(lf, SLAB_CHARS), encoding, lineEnding,
                raw.size.toLong(), isLikelyBinary,
                if (raw.size <= MAX_RETAINED_RAW_BYTES) raw else null, null, null
            )
        }

        fun fromBytes(bytes: ByteArray, forcedEncoding: NotepadEncoding? = null): PieceTableTextBuffer {
            val detection = NotepadEncodingEngine.detect(bytes, bytes.size)
            val activeEnc = forcedEncoding ?: detection.encoding
            val decoded = NotepadEncodingEngine.reinterpretBytes(bytes, activeEnc)
            return PieceTableTextBuffer(
                PieceTableStorageIo.splitIntoSlabs(decoded.textLfNormalized, SLAB_CHARS),
                activeEnc, if (forcedEncoding == null) detection.lineEnding else decoded.lineEnding,
                bytes.size.toLong(), detection.isLikelyBinary,
                if (bytes.size <= MAX_RETAINED_RAW_BYTES) bytes.copyOf() else null, null, null
            )
        }

        internal fun wrapLargeChunked(chunked: ChunkedTextBuffer): PieceTableTextBuffer {
            val enc = NotepadEncoding.fromCharsetName(chunked.charsetName, chunked.hasBom)
            val le = if (chunked.lineEnding.token == "\r\n") NotepadLineEnding.CRLF else NotepadLineEnding.LF
            return PieceTableTextBuffer(emptyList(), enc, le, chunked.fileLengthBytes, chunked.isLikelyBinary, null, null, chunked)
        }

        suspend fun openFromFileSystem(fs: ExplorerFileSystem, path: String, stagingDir: File, largeFileThresholdBytes: Long = LARGE_FILE_READ_ONLY_THRESHOLD_BYTES): PieceTableTextBuffer =
            PieceTableStorageIo.openFromFileSystem(fs, path, stagingDir, largeFileThresholdBytes)

        suspend fun openFromUri(context: Context, uri: Uri, stagingDir: File, largeFileThresholdBytes: Long = LARGE_FILE_READ_ONLY_THRESHOLD_BYTES): PieceTableTextBuffer =
            PieceTableStorageIo.openFromUri(context, uri, stagingDir, largeFileThresholdBytes)
    }
}
