package com.danielsapps.suite1337.core.explorer.tools

enum class DiffRowKind {
    UNCHANGED,
    ADDED,
    DELETED,
    MODIFIED
}

data class InlineDiffSpan(
    val start: Int,
    val endExclusive: Int
)

data class DiffAlignedRow(
    val rowIndex: Int,
    val kind: DiffRowKind,
    val leftLineNumber: Int?,
    val rightLineNumber: Int?,
    val leftText: String,
    val rightText: String,
    val leftHighlights: List<InlineDiffSpan> = emptyList(),
    val rightHighlights: List<InlineDiffSpan> = emptyList()
)

data class MyersDiffResult(
    val rows: List<DiffAlignedRow>,
    val addedCount: Int,
    val deletedCount: Int,
    val modifiedCount: Int,
    val hunkRowIndices: List<Int>
) {
    val hasChanges: Boolean
        get() = addedCount > 0 || deletedCount > 0 || modifiedCount > 0
}

/**
 * Pure-Kotlin **Eugene Myers O((N+M)D)** shortest-edit-script line diff engine with common
 * prefix/suffix trimming, whitespace-ignore mode, paired `MODIFIED` inline character highlights,
 * and hunk start indices for Previous/Next Change navigation.
 */
object MyersLineDiffEngine {

    private sealed interface EditOp {
        data class Equal(val leftIdx: Int, val rightIdx: Int) : EditOp
        data class Delete(val leftIdx: Int) : EditOp
        data class Insert(val rightIdx: Int) : EditOp
    }

    fun diffTexts(
        leftText: String,
        rightText: String,
        ignoreWhitespace: Boolean = false
    ): MyersDiffResult = diffLines(
        leftLines = splitLines(leftText),
        rightLines = splitLines(rightText),
        ignoreWhitespace = ignoreWhitespace
    )

    fun splitLines(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        return text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    }

    fun diffLines(
        leftLines: List<String>,
        rightLines: List<String>,
        ignoreWhitespace: Boolean = false
    ): MyersDiffResult {
        val normLeft = if (ignoreWhitespace) leftLines.map(::normalizeWs) else leftLines
        val normRight = if (ignoreWhitespace) rightLines.map(::normalizeWs) else rightLines

        // Common prefix & suffix fast path
        var prefix = 0
        val minLen = minOf(normLeft.size, normRight.size)
        while (prefix < minLen && normLeft[prefix] == normRight[prefix]) {
            prefix++
        }
        var suffix = 0
        while (suffix < minLen - prefix &&
            normLeft[normLeft.lastIndex - suffix] == normRight[normRight.lastIndex - suffix]
        ) {
            suffix++
        }

        val ops = ArrayList<EditOp>(leftLines.size + rightLines.size)
        for (i in 0 until prefix) {
            ops += EditOp.Equal(i, i)
        }

        val midLeft = normLeft.subList(prefix, normLeft.size - suffix)
        val midRight = normRight.subList(prefix, normRight.size - suffix)
        val midOps = computeMyersOps(midLeft, midRight, leftOffset = prefix, rightOffset = prefix)
        ops.addAll(midOps)

        for (i in 0 until suffix) {
            ops += EditOp.Equal(
                leftIdx = normLeft.size - suffix + i,
                rightIdx = normRight.size - suffix + i
            )
        }

        return alignSideBySide(ops, leftLines, rightLines)
    }

    private fun computeMyersOps(
        left: List<String>,
        right: List<String>,
        leftOffset: Int,
        rightOffset: Int
    ): List<EditOp> {
        val n = left.size
        val m = right.size
        if (n == 0) return List(m) { EditOp.Insert(rightOffset + it) }
        if (m == 0) return List(n) { EditOp.Delete(leftOffset + it) }

        val maxD = n + m
        // Guard against extreme pathological files with > 40k edits by falling back to clean block replace
        if (maxD > 20_000) {
            return buildList {
                for (i in 0 until n) add(EditOp.Delete(leftOffset + i))
                for (j in 0 until m) add(EditOp.Insert(rightOffset + j))
            }
        }

        val offset = maxD
        val v = IntArray(2 * maxD + 1)
        val trace = ArrayList<IntArray>()

        outer@ for (d in 0..maxD) {
            trace += v.copyOf()
            var k = -d
            while (k <= d) {
                var x = if (k == -d || (k != d && v[offset + k - 1] < v[offset + k + 1])) {
                    v[offset + k + 1]
                } else {
                    v[offset + k - 1] + 1
                }
                var y = x - k
                while (x < n && y < m && left[x] == right[y]) {
                    x++
                    y++
                }
                v[offset + k] = x
                if (x >= n && y >= m) {
                    break@outer
                }
                k += 2
            }
        }

        // Backtrack shortest edit script
        val reversed = ArrayList<EditOp>(n + m)
        var x = n
        var y = m
        for (d in trace.lastIndex downTo 0) {
            val snap = trace[d]
            val k = x - y
            val prevK = if (d == 0) {
                0
            } else if (k == -d || (k != d && snap[offset + k - 1] < snap[offset + k + 1])) {
                k + 1
            } else {
                k - 1
            }
            val prevX = if (d == 0) 0 else snap[offset + prevK]
            val prevY = prevX - prevK

            while (x > prevX && y > prevY) {
                x--
                y--
                reversed += EditOp.Equal(leftOffset + x, rightOffset + y)
            }
            if (d > 0) {
                if (x == prevX) {
                    y--
                    reversed += EditOp.Insert(rightOffset + y)
                } else {
                    x--
                    reversed += EditOp.Delete(leftOffset + x)
                }
            }
        }
        reversed.reverse()
        return reversed
    }

    private fun alignSideBySide(
        ops: List<EditOp>,
        leftLines: List<String>,
        rightLines: List<String>
    ): MyersDiffResult {
        val rows = ArrayList<DiffAlignedRow>(ops.size)
        var added = 0
        var deleted = 0
        var modified = 0
        var i = 0
        while (i < ops.size) {
            val op = ops[i]
            if (op is EditOp.Equal) {
                rows += DiffAlignedRow(
                    rowIndex = rows.size,
                    kind = DiffRowKind.UNCHANGED,
                    leftLineNumber = op.leftIdx + 1,
                    rightLineNumber = op.rightIdx + 1,
                    leftText = leftLines[op.leftIdx],
                    rightText = rightLines[op.rightIdx]
                )
                i++
                continue
            }

            val delBuf = ArrayList<Int>()
            val insBuf = ArrayList<Int>()
            while (i < ops.size && ops[i] !is EditOp.Equal) {
                when (val cur = ops[i]) {
                    is EditOp.Delete -> delBuf += cur.leftIdx
                    is EditOp.Insert -> insBuf += cur.rightIdx
                    is EditOp.Equal -> Unit
                }
                i++
            }
            val paired = minOf(delBuf.size, insBuf.size)
            for (p in 0 until paired) {
                val lIdx = delBuf[p]
                val rIdx = insBuf[p]
                val lText = leftLines[lIdx]
                val rText = rightLines[rIdx]
                val (lSpan, rSpan) = computeInlineHighlightSpans(lText, rText)
                rows += DiffAlignedRow(
                    rowIndex = rows.size,
                    kind = DiffRowKind.MODIFIED,
                    leftLineNumber = lIdx + 1,
                    rightLineNumber = rIdx + 1,
                    leftText = lText,
                    rightText = rText,
                    leftHighlights = lSpan,
                    rightHighlights = rSpan
                )
                modified++
            }
            for (d in paired until delBuf.size) {
                val lIdx = delBuf[d]
                rows += DiffAlignedRow(
                    rowIndex = rows.size,
                    kind = DiffRowKind.DELETED,
                    leftLineNumber = lIdx + 1,
                    rightLineNumber = null,
                    leftText = leftLines[lIdx],
                    rightText = ""
                )
                deleted++
            }
            for (ins in paired until insBuf.size) {
                val rIdx = insBuf[ins]
                rows += DiffAlignedRow(
                    rowIndex = rows.size,
                    kind = DiffRowKind.ADDED,
                    leftLineNumber = null,
                    rightLineNumber = rIdx + 1,
                    leftText = "",
                    rightText = rightLines[rIdx]
                )
                added++
            }
        }

        val hunks = ArrayList<Int>()
        var inChange = false
        for (row in rows) {
            val changed = row.kind != DiffRowKind.UNCHANGED
            if (changed && !inChange) {
                hunks += row.rowIndex
            }
            inChange = changed
        }

        return MyersDiffResult(
            rows = rows,
            addedCount = added,
            deletedCount = deleted,
            modifiedCount = modified,
            hunkRowIndices = hunks
        )
    }

    internal fun computeInlineHighlightSpans(
        left: String,
        right: String
    ): Pair<List<InlineDiffSpan>, List<InlineDiffSpan>> {
        if (left == right) return emptyList<InlineDiffSpan>() to emptyList()
        var prefix = 0
        val minLen = minOf(left.length, right.length)
        while (prefix < minLen && left[prefix] == right[prefix]) {
            prefix++
        }
        var suffix = 0
        while (suffix < minLen - prefix &&
            left[left.length - 1 - suffix] == right[right.length - 1 - suffix]
        ) {
            suffix++
        }
        val lEnd = (left.length - suffix).coerceAtLeast(prefix)
        val rEnd = (right.length - suffix).coerceAtLeast(prefix)
        val lSpans = if (lEnd > prefix) listOf(InlineDiffSpan(prefix, lEnd)) else emptyList()
        val rSpans = if (rEnd > prefix) listOf(InlineDiffSpan(prefix, rEnd)) else emptyList()
        return lSpans to rSpans
    }

    private fun normalizeWs(line: String): String =
        line.trim().replace(Regex("\\s+"), " ")
}
