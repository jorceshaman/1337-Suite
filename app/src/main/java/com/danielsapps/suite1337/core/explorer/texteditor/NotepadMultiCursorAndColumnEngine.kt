package com.danielsapps.suite1337.core.explorer.texteditor

import java.util.Locale

data class NotepadCaret(
    val anchor: Int,
    val head: Int
) {
    val start: Int get() = minOf(anchor, head)
    val end: Int get() = maxOf(anchor, head)
    val hasSelection: Boolean get() = anchor != head
}

data class ColumnBlockSelection(
    val rawStartLine: Int,
    val rawEndLine: Int,
    val rawStartCol: Int,
    val rawEndCol: Int
) {
    val startLine: Int get() = minOf(rawStartLine, rawEndLine).coerceAtLeast(0)
    val endLine: Int get() = maxOf(rawStartLine, rawEndLine).coerceAtLeast(0)
    val startCol: Int get() = minOf(rawStartCol, rawEndCol).coerceAtLeast(0)
    val endCol: Int get() = maxOf(rawStartCol, rawEndCol).coerceAtLeast(0)
    val width: Int get() = (endCol - startCol).coerceAtLeast(0)
    val height: Int get() = (endLine - startLine + 1).coerceAtLeast(1)
}

enum class ColumnNumberFormat(val radix: Int, val upper: Boolean) {
    DECIMAL(10, false),
    HEX_UPPER(16, true),
    HEX_LOWER(16, false),
    OCTAL(8, false),
    BINARY(2, false);

    companion object {
        fun fromStored(raw: String?): ColumnNumberFormat =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DECIMAL
    }
}

sealed interface ColumnEditorSpec {
    data class FixedText(val text: String) : ColumnEditorSpec
    data class NumberSequence(
        val initialNumber: Long,
        val increaseBy: Long,
        val repeatCount: Int = 1,
        val leadingZeros: Boolean = false,
        val format: ColumnNumberFormat = ColumnNumberFormat.DECIMAL
    ) : ColumnEditorSpec
}

enum class CaretMoveDirection {
    LEFT,
    RIGHT,
    UP,
    DOWN,
    LINE_START,
    LINE_END
}

/**
 * Pure-Kotlin Multi-Caret editing, Rectangular Column Block Selection (with virtual-space padding),
 * and Notepad++ Column Editor (`Alt+C`) fixed-text / auto-incrementing number sequence engine.
 */
object NotepadMultiCursorAndColumnEngine {

    fun normalizeCarets(carets: List<NotepadCaret>, maxOffset: Int): List<NotepadCaret> {
        if (carets.isEmpty()) return listOf(NotepadCaret(0, 0))
        val clamped = carets
            .map { NotepadCaret(it.anchor.coerceIn(0, maxOffset), it.head.coerceIn(0, maxOffset)) }
            .sortedWith(compareBy<NotepadCaret> { it.start }.thenBy { it.end })

        val merged = ArrayList<NotepadCaret>(clamped.size)
        for (c in clamped) {
            val prev = merged.lastOrNull()
            if (prev == null) {
                merged.add(c)
            } else {
                val overlaps = c.start < prev.end || (c.start == prev.end && (!c.hasSelection || !prev.hasSelection))
                if (overlaps && (c.hasSelection || prev.hasSelection || c.start == prev.start)) {
                    val newStart = minOf(prev.start, c.start)
                    val newEnd = maxOf(prev.end, c.end)
                    merged[merged.lastIndex] = if (c.head >= c.anchor) NotepadCaret(newStart, newEnd) else NotepadCaret(newEnd, newStart)
                } else {
                    merged.add(c)
                }
            }
        }
        return merged
    }

    fun insertAtCarets(
        buffer: PieceTableTextBuffer,
        carets: List<NotepadCaret>,
        text: String
    ): List<NotepadCaret> {
        if (buffer.isLargeFileReadOnly || carets.isEmpty()) return carets
        val norm = normalizeCarets(carets, buffer.charLength)
        val normalizedInsert = NotepadEncodingEngine.normalizeToLf(text)
        val splitLines = normalizedInsert.split('\n')
        val perCaretInsert = if (norm.size > 1 && splitLines.size == norm.size) splitLines else List(norm.size) { normalizedInsert }

        val edits = norm.mapIndexed { idx, caret ->
            TextEditOp(
                startOffset = caret.start,
                deleteLength = caret.end - caret.start,
                insertText = perCaretInsert[idx]
            )
        }
        buffer.applyBatchEdits(edits)

        var delta = 0
        return norm.mapIndexed { idx, caret ->
            val inserted = perCaretInsert[idx]
            val newPos = (caret.start + delta + inserted.length).coerceIn(0, buffer.charLength)
            delta += inserted.length - (caret.end - caret.start)
            NotepadCaret(newPos, newPos)
        }
    }

    fun backspaceAtCarets(
        buffer: PieceTableTextBuffer,
        carets: List<NotepadCaret>
    ): List<NotepadCaret> {
        if (buffer.isLargeFileReadOnly || carets.isEmpty()) return carets
        val norm = normalizeCarets(carets, buffer.charLength)
        val edits = ArrayList<TextEditOp>(norm.size)
        val resultPlans = ArrayList<Pair<Int, Int>>(norm.size) // start, deletedLen
        for (c in norm) {
            if (c.hasSelection) {
                edits.add(TextEditOp(c.start, c.end - c.start, ""))
                resultPlans.add(c.start to (c.end - c.start))
            } else if (c.start > 0) {
                edits.add(TextEditOp(c.start - 1, 1, ""))
                resultPlans.add((c.start - 1) to 1)
            } else {
                resultPlans.add(0 to 0)
            }
        }
        if (edits.isNotEmpty()) buffer.applyBatchEdits(edits)
        var delta = 0
        return resultPlans.map { (start, deleted) ->
            val pos = (start + delta).coerceIn(0, buffer.charLength)
            delta -= deleted
            NotepadCaret(pos, pos)
        }
    }

    fun deleteForwardAtCarets(
        buffer: PieceTableTextBuffer,
        carets: List<NotepadCaret>
    ): List<NotepadCaret> {
        if (buffer.isLargeFileReadOnly || carets.isEmpty()) return carets
        val len = buffer.charLength
        val norm = normalizeCarets(carets, len)
        val edits = ArrayList<TextEditOp>(norm.size)
        val resultPlans = ArrayList<Pair<Int, Int>>(norm.size)
        for (c in norm) {
            if (c.hasSelection) {
                edits.add(TextEditOp(c.start, c.end - c.start, ""))
                resultPlans.add(c.start to (c.end - c.start))
            } else if (c.start < len) {
                edits.add(TextEditOp(c.start, 1, ""))
                resultPlans.add(c.start to 1)
            } else {
                resultPlans.add(c.start to 0)
            }
        }
        if (edits.isNotEmpty()) buffer.applyBatchEdits(edits)
        var delta = 0
        return resultPlans.map { (start, deleted) ->
            val pos = (start + delta).coerceIn(0, buffer.charLength)
            delta -= deleted
            NotepadCaret(pos, pos)
        }
    }

    fun moveCarets(
        buffer: PieceTableTextBuffer,
        carets: List<NotepadCaret>,
        direction: CaretMoveDirection,
        extendSelection: Boolean
    ): List<NotepadCaret> {
        val len = buffer.charLength
        val maxLine = (buffer.lineCount - 1).coerceAtLeast(0)
        val moved = normalizeCarets(carets, len).map { c ->
            val newHead = when (direction) {
                CaretMoveDirection.LEFT -> (c.head - 1).coerceAtLeast(0)
                CaretMoveDirection.RIGHT -> (c.head + 1).coerceAtMost(len)
                CaretMoveDirection.UP -> {
                    val lc = buffer.offsetToLineCol(c.head)
                    if (lc.line <= 0) 0 else buffer.lineColToOffset(lc.line - 1, lc.col)
                }
                CaretMoveDirection.DOWN -> {
                    val lc = buffer.offsetToLineCol(c.head)
                    if (lc.line >= maxLine) len else buffer.lineColToOffset(lc.line + 1, lc.col)
                }
                CaretMoveDirection.LINE_START -> {
                    val lc = buffer.offsetToLineCol(c.head)
                    buffer.getLineStartOffset(lc.line)
                }
                CaretMoveDirection.LINE_END -> {
                    val lc = buffer.offsetToLineCol(c.head)
                    buffer.getLineEndOffset(lc.line)
                }
            }
            if (extendSelection) NotepadCaret(c.anchor, newHead) else NotepadCaret(newHead, newHead)
        }
        return normalizeCarets(moved, len)
    }

    fun addCaretAbove(buffer: PieceTableTextBuffer, carets: List<NotepadCaret>): List<NotepadCaret> {
        val norm = normalizeCarets(carets, buffer.charLength)
        val top = norm.first()
        val lc = buffer.offsetToLineCol(top.head)
        if (lc.line <= 0) return norm
        val addedOffset = buffer.lineColToOffset(lc.line - 1, lc.col)
        return normalizeCarets(norm + NotepadCaret(addedOffset, addedOffset), buffer.charLength)
    }

    fun addCaretBelow(buffer: PieceTableTextBuffer, carets: List<NotepadCaret>): List<NotepadCaret> {
        val norm = normalizeCarets(carets, buffer.charLength)
        val bottom = norm.last()
        val lc = buffer.offsetToLineCol(bottom.head)
        if (lc.line >= buffer.lineCount - 1) return norm
        val addedOffset = buffer.lineColToOffset(lc.line + 1, lc.col)
        return normalizeCarets(norm + NotepadCaret(addedOffset, addedOffset), buffer.charLength)
    }

    fun selectNextOccurrence(
        buffer: PieceTableTextBuffer,
        carets: List<NotepadCaret>,
        caseSensitive: Boolean = true
    ): List<NotepadCaret> {
        val len = buffer.charLength
        if (len == 0) return carets
        val norm = normalizeCarets(carets, len)
        val primary = norm.last()
        if (!primary.hasSelection) {
            val word = wordBoundsAt(buffer, primary.head) ?: return norm
            return normalizeCarets(norm.dropLast(1) + NotepadCaret(word.first, word.last + 1), len)
        }
        val needle = buffer.readRange(primary.start, primary.end)
        if (needle.isEmpty()) return norm
        val haystack = buffer.exportAllText()
        var searchFrom = primary.end
        repeat(2) {
            var idx = haystack.indexOf(needle, searchFrom, ignoreCase = !caseSensitive)
            while (idx >= 0) {
                val candidate = NotepadCaret(idx, idx + needle.length)
                if (norm.none { it.start == candidate.start && it.end == candidate.end }) {
                    return normalizeCarets(norm + candidate, len)
                }
                idx = haystack.indexOf(needle, idx + needle.length, ignoreCase = !caseSensitive)
            }
            searchFrom = 0
        }
        return norm
    }

    fun selectAllOccurrences(
        buffer: PieceTableTextBuffer,
        carets: List<NotepadCaret>,
        caseSensitive: Boolean = true
    ): List<NotepadCaret> {
        val len = buffer.charLength
        if (len == 0) return carets
        val norm = normalizeCarets(carets, len)
        val primary = norm.first()
        val needle = if (primary.hasSelection) {
            buffer.readRange(primary.start, primary.end)
        } else {
            val word = wordBoundsAt(buffer, primary.head) ?: return norm
            buffer.readRange(word.first, word.last + 1)
        }
        if (needle.isEmpty()) return norm
        val haystack = buffer.exportAllText()
        val found = ArrayList<NotepadCaret>()
        var idx = 0
        while (found.size < MAX_AUTO_CARETS) {
            val f = haystack.indexOf(needle, idx, ignoreCase = !caseSensitive)
            if (f < 0) break
            found.add(NotepadCaret(f, f + needle.length))
            idx = f + needle.length
        }
        return if (found.isEmpty()) norm else normalizeCarets(found, len)
    }

    fun splitSelectionIntoLines(buffer: PieceTableTextBuffer, carets: List<NotepadCaret>): List<NotepadCaret> {
        val result = ArrayList<NotepadCaret>()
        for (c in normalizeCarets(carets, buffer.charLength)) {
            if (!c.hasSelection) {
                result.add(c)
                continue
            }
            val startLc = buffer.offsetToLineCol(c.start)
            val endLc = buffer.offsetToLineCol(c.end)
            for (line in startLc.line..endLc.line) {
                val ls = buffer.getLineStartOffset(line)
                val le = buffer.getLineEndOffset(line)
                val a = if (line == startLc.line) c.start else ls
                val b = if (line == endLc.line) c.end else le
                result.add(NotepadCaret(a, b))
            }
        }
        return normalizeCarets(result, buffer.charLength)
    }

    // ---- Rectangular Column Block Operations ----

    fun extractColumnBlock(buffer: PieceTableTextBuffer, block: ColumnBlockSelection): String {
        val maxLine = (buffer.lineCount - 1).coerceAtLeast(0)
        val endLine = block.endLine.coerceAtMost(maxLine)
        if (block.startLine > endLine) return ""
        return (block.startLine..endLine).joinToString("\n") { lineIdx ->
            val line = buffer.getLine(lineIdx)
            if (block.startCol >= line.length) ""
            else line.substring(block.startCol, block.endCol.coerceAtMost(line.length))
        }
    }

    fun deleteColumnBlock(buffer: PieceTableTextBuffer, block: ColumnBlockSelection) {
        if (buffer.isLargeFileReadOnly || block.startCol == block.endCol) return
        val maxLine = (buffer.lineCount - 1).coerceAtLeast(0)
        val endLine = block.endLine.coerceAtMost(maxLine)
        val edits = ArrayList<TextEditOp>()
        for (lineIdx in block.startLine..endLine) {
            val lineStart = buffer.getLineStartOffset(lineIdx)
            val lineLen = buffer.getLineEndOffset(lineIdx) - lineStart
            if (block.startCol < lineLen) {
                val delEnd = block.endCol.coerceAtMost(lineLen)
                if (delEnd > block.startCol) {
                    edits.add(TextEditOp(lineStart + block.startCol, delEnd - block.startCol, ""))
                }
            }
        }
        buffer.applyBatchEdits(edits)
    }

    fun cutColumnBlock(buffer: PieceTableTextBuffer, block: ColumnBlockSelection): String {
        val extracted = extractColumnBlock(buffer, block)
        deleteColumnBlock(buffer, block)
        return extracted
    }

    fun replaceColumnBlockWithText(
        buffer: PieceTableTextBuffer,
        block: ColumnBlockSelection,
        text: String
    ) {
        if (buffer.isLargeFileReadOnly) return
        val maxLine = (buffer.lineCount - 1).coerceAtLeast(0)
        val endLine = block.endLine.coerceAtMost(maxLine)
        val edits = ArrayList<TextEditOp>()
        for (lineIdx in block.startLine..endLine) {
            val lineStart = buffer.getLineStartOffset(lineIdx)
            val lineLen = buffer.getLineEndOffset(lineIdx) - lineStart
            if (lineLen < block.startCol) {
                val pad = " ".repeat(block.startCol - lineLen)
                edits.add(TextEditOp(lineStart + lineLen, 0, pad + text))
            } else {
                val delLen = (block.endCol.coerceAtMost(lineLen) - block.startCol).coerceAtLeast(0)
                edits.add(TextEditOp(lineStart + block.startCol, delLen, text))
            }
        }
        buffer.applyBatchEdits(edits)
    }

    fun pasteColumnWise(
        buffer: PieceTableTextBuffer,
        block: ColumnBlockSelection,
        clipboardText: String
    ) {
        if (buffer.isLargeFileReadOnly) return
        val pasteLines = NotepadEncodingEngine.normalizeToLf(clipboardText).split('\n')
        val edits = ArrayList<TextEditOp>()
        val existingLastLine = (buffer.lineCount - 1).coerceAtLeast(0)
        val targetEndLine = maxOf(block.endLine, block.startLine + pasteLines.lastIndex)

        for (i in 0..(targetEndLine - block.startLine)) {
            val lineIdx = block.startLine + i
            val insertChunk = when {
                pasteLines.size == 1 -> pasteLines[0]
                i < pasteLines.size -> pasteLines[i]
                else -> ""
            }
            if (lineIdx <= existingLastLine) {
                val lineStart = buffer.getLineStartOffset(lineIdx)
                val lineLen = buffer.getLineEndOffset(lineIdx) - lineStart
                if (lineLen < block.startCol) {
                    val pad = " ".repeat(block.startCol - lineLen)
                    edits.add(TextEditOp(lineStart + lineLen, 0, pad + insertChunk))
                } else {
                    val delLen = (block.endCol.coerceAtMost(lineLen) - block.startCol).coerceAtLeast(0)
                    edits.add(TextEditOp(lineStart + block.startCol, delLen, insertChunk))
                }
            }
        }
        buffer.runAtomicUndoGroup {
            buffer.applyBatchEdits(edits)
            if (targetEndLine > existingLastLine) {
                val sb = StringBuilder()
                for (lineIdx in (existingLastLine + 1)..targetEndLine) {
                    val i = lineIdx - block.startLine
                    val chunk = pasteLines.getOrElse(i) { "" }
                    sb.append('\n').append(" ".repeat(block.startCol)).append(chunk)
                }
                buffer.insert(buffer.charLength, sb.toString())
            }
        }
    }

    fun formatSequenceValues(spec: ColumnEditorSpec.NumberSequence, rowCount: Int): List<String> {
        val count = rowCount.coerceAtLeast(0)
        if (count == 0) return emptyList()
        val repeatEach = spec.repeatCount.coerceAtLeast(1)
        val rawNumbers = ArrayList<String>(count)
        for (row in 0 until count) {
            val step = row / repeatEach
            val value = spec.initialNumber + (step.toLong() * spec.increaseBy)
            rawNumbers.add(formatSingleNumber(value, spec.format))
        }
        if (!spec.leadingZeros) return rawNumbers
        val maxDigits = rawNumbers.maxOf { s -> if (s.startsWith('-')) s.length - 1 else s.length }
        return rawNumbers.map { s ->
            if (s.startsWith('-')) "-" + s.substring(1).padStart(maxDigits, '0')
            else s.padStart(maxDigits, '0')
        }
    }

    fun applyColumnEditor(
        buffer: PieceTableTextBuffer,
        block: ColumnBlockSelection,
        spec: ColumnEditorSpec
    ): Int {
        if (buffer.isLargeFileReadOnly) return 0
        val maxLine = (buffer.lineCount - 1).coerceAtLeast(0)
        val endLine = block.endLine.coerceAtMost(maxLine)
        if (block.startLine > endLine) return 0
        val rowCount = endLine - block.startLine + 1
        val values = when (spec) {
            is ColumnEditorSpec.FixedText -> List(rowCount) { spec.text }
            is ColumnEditorSpec.NumberSequence -> formatSequenceValues(spec, rowCount)
        }
        val edits = ArrayList<TextEditOp>(rowCount)
        for (row in 0 until rowCount) {
            val lineIdx = block.startLine + row
            val lineStart = buffer.getLineStartOffset(lineIdx)
            val lineLen = buffer.getLineEndOffset(lineIdx) - lineStart
            val payload = values[row]
            if (lineLen < block.startCol) {
                edits.add(TextEditOp(lineStart + lineLen, 0, " ".repeat(block.startCol - lineLen) + payload))
            } else {
                val delLen = (block.endCol.coerceAtMost(lineLen) - block.startCol).coerceAtLeast(0)
                edits.add(TextEditOp(lineStart + block.startCol, delLen, payload))
            }
        }
        buffer.applyBatchEdits(edits)
        return rowCount
    }

    private fun formatSingleNumber(value: Long, format: ColumnNumberFormat): String {
        val raw = if (value < 0 && format != ColumnNumberFormat.DECIMAL) {
            "-" + (-value).toString(format.radix)
        } else {
            value.toString(format.radix)
        }
        return if (format.upper) raw.uppercase(Locale.US) else raw.lowercase(Locale.US)
    }

    private fun wordBoundsAt(buffer: PieceTableTextBuffer, offset: Int): IntRange? {
        val len = buffer.charLength
        if (len == 0) return null
        val text = buffer.exportAllText()
        var p = offset.coerceIn(0, len - 1)
        if (!isWordChar(text[p]) && p > 0 && isWordChar(text[p - 1])) p--
        if (!isWordChar(text[p])) return null
        var s = p
        var e = p
        while (s > 0 && isWordChar(text[s - 1])) s--
        while (e < text.lastIndex && isWordChar(text[e + 1])) e++
        return s..e
    }

    private fun isWordChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_'

    private const val MAX_AUTO_CARETS = 1_000
}
