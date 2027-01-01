package com.danielsapps.suite1337.core.remote.ssh

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

sealed interface TerminalColor {
    data object Default : TerminalColor
    data class Indexed(val index: Int) : TerminalColor
    data class TrueColor(val r: Int, val g: Int, val b: Int) : TerminalColor

    fun toArgb(isForeground: Boolean): Int = when (this) {
        Default -> if (isForeground) DEFAULT_FG_ARGB else DEFAULT_BG_ARGB
        is Indexed -> indexedToArgb(index.coerceIn(0, 255))
        is TrueColor -> (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }

    companion object {
        const val DEFAULT_FG_ARGB: Int = 0xFFE6EDF3.toInt()
        const val DEFAULT_BG_ARGB: Int = 0xFF0B0E14.toInt()

        private val ANSI_16: IntArray = intArrayOf(
            0xFF0B0E14.toInt(), 0xFFE06C75.toInt(), 0xFF98C379.toInt(), 0xFFE5C07B.toInt(),
            0xFF61AFEF.toInt(), 0xFFC678DD.toInt(), 0xFF56B6C2.toInt(), 0xFFABB2BF.toInt(),
            0xFF5C6370.toInt(), 0xFFFF7A85.toInt(), 0xFFB5E890.toInt(), 0xFFFFD88E.toInt(),
            0xFF7BC4FF.toInt(), 0xFFD994F0.toInt(), 0xFF70D3E0.toInt(), 0xFFFFFFFF.toInt()
        )

        private fun indexedToArgb(idx: Int): Int {
            if (idx in 0..15) return ANSI_16[idx]
            if (idx in 16..231) {
                val c = idx - 16
                val r = cubeComponent(c / 36)
                val g = cubeComponent((c % 36) / 6)
                val b = cubeComponent(c % 6)
                return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val gray = 8 + (idx - 232) * 10
            val v = gray.coerceIn(0, 255)
            return (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        private fun cubeComponent(level: Int): Int = if (level <= 0) 0 else 55 + level * 40
    }
}

data class TerminalCellStyle(
    val fg: TerminalColor = TerminalColor.Default,
    val bg: TerminalColor = TerminalColor.Default,
    val flags: Int = 0
) {
    val isBold: Boolean get() = (flags and FLAG_BOLD) != 0
    val isDim: Boolean get() = (flags and FLAG_DIM) != 0
    val isItalic: Boolean get() = (flags and FLAG_ITALIC) != 0
    val isUnderline: Boolean get() = (flags and FLAG_UNDERLINE) != 0
    val isInverse: Boolean get() = (flags and FLAG_INVERSE) != 0
    val isStrikethrough: Boolean get() = (flags and FLAG_STRIKETHROUGH) != 0

    companion object {
        const val FLAG_BOLD: Int = 1 shl 0
        const val FLAG_DIM: Int = 1 shl 1
        const val FLAG_ITALIC: Int = 1 shl 2
        const val FLAG_UNDERLINE: Int = 1 shl 3
        const val FLAG_INVERSE: Int = 1 shl 4
        const val FLAG_STRIKETHROUGH: Int = 1 shl 5
        val DEFAULT = TerminalCellStyle()
    }
}

data class TerminalCell(
    val char: Char = ' ',
    val style: TerminalCellStyle = TerminalCellStyle.DEFAULT
)

data class TerminalScreenSnapshot(
    val cols: Int,
    val rows: Int,
    val cursorCol: Int,
    val cursorRow: Int,
    val cursorVisible: Boolean,
    val isAlternateScreen: Boolean,
    val windowTitle: String,
    val applicationCursorKeys: Boolean,
    val lines: List<List<TerminalCell>>,
    val scrollbackSize: Int,
    val totalLines: Int
)

enum class TerminalExtraKey {
    ESC, TAB, SLASH, DASH, PIPE, TILDE,
    UP, DOWN, LEFT, RIGHT,
    HOME, END, PAGE_UP, PAGE_DOWN
}

/**
 * Pure-Kotlin `VT100` / `xterm-256color` terminal emulator with:
 * - ANSI SGR 16-color, 256-color (`38;5;n` / `48;5;n`), and 24-bit TrueColor (`38;2;r;g;b` / `48;2;r;g;b`)
 * - Bold / Dim / Italic / Underline / Inverse / Strikethrough flags
 * - Alternate screen buffer (`?1049h`/`l`, `?47h`/`l`, `?1047h`/`l`) preserving primary scrollback & cursor
 * - Scroll regions (`DECSTBM`), erase (`ED`/`EL`/`ECH`), insert/delete/scroll lines & chars
 * - Bounded scrollback ring buffer (default `2,000` rows)
 * - Incremental UTF-8 decoder safe across arbitrary PTY chunk boundaries
 */
class Vt100TerminalEmulator(
    initialCols: Int = 80,
    initialRows: Int = 24,
    private val maxScrollback: Int = DEFAULT_MAX_SCROLLBACK
) {
    private enum class ParserState { GROUND, ESCAPE, CSI, OSC, OSC_ESC, DCS, CHARSET }

    var cols: Int = initialCols.coerceIn(10, 400)
        private set
    var rows: Int = initialRows.coerceIn(4, 200)
        private set

    private var primaryGrid: Array<Array<TerminalCell>> = blankGrid(cols, rows)
    private var altGrid: Array<Array<TerminalCell>> = blankGrid(cols, rows)
    private var usingAltScreen: Boolean = false

    private val scrollback = ArrayDeque<Array<TerminalCell>>()

    var cursorCol: Int = 0
        private set
    var cursorRow: Int = 0
        private set
    private var savedPrimaryCol: Int = 0
    private var savedPrimaryRow: Int = 0
    private var savedPrimaryStyle: TerminalCellStyle = TerminalCellStyle.DEFAULT
    private var savedCol: Int = 0
    private var savedRow: Int = 0
    private var savedStyle: TerminalCellStyle = TerminalCellStyle.DEFAULT

    private var scrollTop: Int = 0
    private var scrollBottom: Int = rows - 1
    private var wrapPending: Boolean = false
    var cursorVisible: Boolean = true
        private set
    var applicationCursorKeys: Boolean = false
        private set
    var windowTitle: String = ""
        private set

    private var currentStyle: TerminalCellStyle = TerminalCellStyle.DEFAULT
    private var state: ParserState = ParserState.GROUND
    private val csiBuf = StringBuilder(32)
    private val oscBuf = StringBuilder(64)

    private val utf8Decoder: CharsetDecoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var pendingUtf8Bytes: ByteArray = ByteArray(0)
    private val lock = Any()

    private fun activeGrid(): Array<Array<TerminalCell>> = if (usingAltScreen) altGrid else primaryGrid

    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        if (length <= 0) return
        synchronized(lock) {
            val combined = if (pendingUtf8Bytes.isEmpty()) {
                ByteBuffer.wrap(bytes, offset, length)
            } else {
                val merged = ByteArray(pendingUtf8Bytes.size + length)
                System.arraycopy(pendingUtf8Bytes, 0, merged, 0, pendingUtf8Bytes.size)
                System.arraycopy(bytes, offset, merged, pendingUtf8Bytes.size, length)
                pendingUtf8Bytes = ByteArray(0)
                ByteBuffer.wrap(merged)
            }
            val outChars = CharBuffer.allocate((combined.remaining() * 2).coerceAtLeast(16))
            utf8Decoder.decode(combined, outChars, false)
            if (combined.hasRemaining()) {
                val rem = ByteArray(combined.remaining())
                combined.get(rem)
                pendingUtf8Bytes = rem
            }
            outChars.flip()
            while (outChars.hasRemaining()) {
                processChar(outChars.get())
            }
        }
    }

    fun feedText(text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        feed(bytes, 0, bytes.size)
    }

    fun resize(newCols: Int, newRows: Int) {
        val c = newCols.coerceIn(10, 400)
        val r = newRows.coerceIn(4, 200)
        synchronized(lock) {
            if (c == cols && r == rows) return
            primaryGrid = resizeGrid(primaryGrid, cols, rows, c, r)
            altGrid = resizeGrid(altGrid, cols, rows, c, r)
            cols = c
            rows = r
            scrollTop = 0
            scrollBottom = r - 1
            cursorCol = cursorCol.coerceIn(0, c - 1)
            cursorRow = cursorRow.coerceIn(0, r - 1)
            savedCol = savedCol.coerceIn(0, c - 1)
            savedRow = savedRow.coerceIn(0, r - 1)
            savedPrimaryCol = savedPrimaryCol.coerceIn(0, c - 1)
            savedPrimaryRow = savedPrimaryRow.coerceIn(0, r - 1)
            wrapPending = false
        }
    }

    fun clearScreenAndScrollback() = synchronized(lock) {
        scrollback.clear()
        val grid = activeGrid()
        for (r in 0 until rows) {
            grid[r] = blankRow(cols)
        }
        cursorCol = 0
        cursorRow = 0
        wrapPending = false
    }

    fun snapshot(scrollbackOffset: Int = 0): TerminalScreenSnapshot = synchronized(lock) {
        val grid = activeGrid()
        if (usingAltScreen) {
            val copy = List(rows) { r -> grid[r].toList() }
            return TerminalScreenSnapshot(
                cols = cols,
                rows = rows,
                cursorCol = cursorCol,
                cursorRow = cursorRow,
                cursorVisible = cursorVisible,
                isAlternateScreen = true,
                windowTitle = windowTitle,
                applicationCursorKeys = applicationCursorKeys,
                lines = copy,
                scrollbackSize = 0,
                totalLines = rows
            )
        }
        val sbSize = scrollback.size
        val clampedOffset = scrollbackOffset.coerceIn(0, sbSize)
        val outLines = ArrayList<List<TerminalCell>>(rows)
        val startIdx = (sbSize - clampedOffset).coerceAtLeast(0)
        for (i in 0 until rows) {
            val logical = startIdx + i
            val rowArr = if (logical < sbSize) {
                scrollback[logical]
            } else {
                val activeRow = logical - sbSize
                if (activeRow in 0 until rows) grid[activeRow] else blankRow(cols)
            }
            outLines.add(rowArr.toList())
        }
        val adjustedCursorRow = cursorRow + clampedOffset
        TerminalScreenSnapshot(
            cols = cols,
            rows = rows,
            cursorCol = cursorCol,
            cursorRow = adjustedCursorRow,
            cursorVisible = cursorVisible && adjustedCursorRow in 0 until rows,
            isAlternateScreen = false,
            windowTitle = windowTitle,
            applicationCursorKeys = applicationCursorKeys,
            lines = outLines,
            scrollbackSize = sbSize,
            totalLines = sbSize + rows
        )
    }

    fun getAllText(includeScrollback: Boolean = true): String = synchronized(lock) {
        val sb = StringBuilder()
        if (includeScrollback && !usingAltScreen) {
            for (row in scrollback) {
                sb.appendLine(rowToTrimmedString(row))
            }
        }
        val grid = activeGrid()
        for (r in 0 until rows) {
            val line = rowToTrimmedString(grid[r])
            if (r < rows - 1) sb.appendLine(line) else sb.append(line)
        }
        sb.toString().trimEnd('\r', '\n')
    }

    private fun processChar(ch: Char) {
        when (state) {
            ParserState.GROUND -> handleGroundChar(ch)
            ParserState.ESCAPE -> handleEscapeChar(ch)
            ParserState.CSI -> handleCsiChar(ch)
            ParserState.OSC -> handleOscChar(ch)
            ParserState.OSC_ESC -> {
                if (ch == '\\') {
                    finishOsc()
                } else {
                    oscBuf.append('\u001B').append(ch)
                    state = ParserState.OSC
                }
            }
            ParserState.DCS -> {
                if (ch == '\u0007' || ch == '\\') state = ParserState.GROUND
            }
            ParserState.CHARSET -> state = ParserState.GROUND
        }
    }

    private fun handleGroundChar(ch: Char) {
        when (ch) {
            '\u001B' -> state = ParserState.ESCAPE
            '\r' -> { cursorCol = 0; wrapPending = false }
            '\n', '\u000B', '\u000C' -> { lineFeed(); wrapPending = false }
            '\b' -> { if (cursorCol > 0) cursorCol--; wrapPending = false }
            '\t' -> {
                val nextTab = ((cursorCol / 8) + 1) * 8
                cursorCol = nextTab.coerceAtMost(cols - 1)
                wrapPending = false
            }
            '\u0007', '\u0000' -> Unit
            else -> if (ch.code >= 0x20 && ch.code != 0x7F) putChar(ch)
        }
    }

    private fun handleEscapeChar(ch: Char) {
        when (ch) {
            '[' -> { csiBuf.setLength(0); state = ParserState.CSI }
            ']' -> { oscBuf.setLength(0); state = ParserState.OSC }
            'P' -> state = ParserState.DCS
            '(', ')', '*', '+' -> state = ParserState.CHARSET
            '7' -> { saveCursor(); state = ParserState.GROUND }
            '8' -> { restoreCursor(); state = ParserState.GROUND }
            'M' -> { reverseIndex(); state = ParserState.GROUND }
            'D' -> { lineFeed(); state = ParserState.GROUND }
            'E' -> { cursorCol = 0; lineFeed(); state = ParserState.GROUND }
            'c' -> {
                currentStyle = TerminalCellStyle.DEFAULT
                cursorVisible = true
                applicationCursorKeys = false
                scrollTop = 0
                scrollBottom = rows - 1
                clearScreenAndScrollback()
                state = ParserState.GROUND
            }
            else -> state = ParserState.GROUND
        }
    }

    private fun handleCsiChar(ch: Char) {
        if (ch.code in 0x40..0x7E) {
            val sequence = csiBuf.toString()
            state = ParserState.GROUND
            dispatchCsi(sequence, ch)
        } else if (csiBuf.length < 128) {
            csiBuf.append(ch)
        } else {
            state = ParserState.GROUND
        }
    }

    private fun handleOscChar(ch: Char) {
        when (ch) {
            '\u0007' -> finishOsc()
            '\u001B' -> state = ParserState.OSC_ESC
            else -> if (oscBuf.length < 512) oscBuf.append(ch)
        }
    }

    private fun finishOsc() {
        val raw = oscBuf.toString()
        state = ParserState.GROUND
        val semi = raw.indexOf(';')
        if (semi > 0) {
            val code = raw.substring(0, semi)
            val payload = raw.substring(semi + 1)
            if (code == "0" || code == "2") {
                windowTitle = payload
            }
        }
    }

    private fun dispatchCsi(rawParams: String, finalChar: Char) {
        val isPrivate = rawParams.startsWith("?")
        val clean = if (isPrivate) rawParams.substring(1) else rawParams
        val params = if (clean.isEmpty()) emptyList() else clean.split(';').map { it.trim().toIntOrNull() }
        fun p(index: Int, default: Int): Int = params.getOrNull(index)?.takeIf { it > 0 } ?: default
        fun pRaw(index: Int, default: Int): Int = params.getOrNull(index) ?: default

        if (isPrivate) {
            when (finalChar) {
                'h' -> params.filterNotNull().forEach { setPrivateMode(it, true) }
                'l' -> params.filterNotNull().forEach { setPrivateMode(it, false) }
            }
            return
        }

        when (finalChar) {
            'A' -> { cursorRow = (cursorRow - p(0, 1)).coerceAtLeast(0); wrapPending = false }
            'B' -> { cursorRow = (cursorRow + p(0, 1)).coerceAtMost(rows - 1); wrapPending = false }
            'C' -> { cursorCol = (cursorCol + p(0, 1)).coerceAtMost(cols - 1); wrapPending = false }
            'D' -> { cursorCol = (cursorCol - p(0, 1)).coerceAtLeast(0); wrapPending = false }
            'E' -> { cursorRow = (cursorRow + p(0, 1)).coerceAtMost(rows - 1); cursorCol = 0; wrapPending = false }
            'F' -> { cursorRow = (cursorRow - p(0, 1)).coerceAtLeast(0); cursorCol = 0; wrapPending = false }
            'G' -> { cursorCol = (p(0, 1) - 1).coerceIn(0, cols - 1); wrapPending = false }
            'H', 'f' -> {
                cursorRow = (p(0, 1) - 1).coerceIn(0, rows - 1)
                cursorCol = (p(1, 1) - 1).coerceIn(0, cols - 1)
                wrapPending = false
            }
            'd' -> { cursorRow = (p(0, 1) - 1).coerceIn(0, rows - 1); wrapPending = false }
            'J' -> eraseDisplay(pRaw(0, 0))
            'K' -> eraseLine(pRaw(0, 0))
            'X' -> eraseChars(p(0, 1))
            'L' -> insertLines(p(0, 1))
            'M' -> deleteLines(p(0, 1))
            'P' -> deleteChars(p(0, 1))
            '@' -> insertChars(p(0, 1))
            'S' -> scrollUp(p(0, 1), scrollTop, scrollBottom, recordScrollback = false)
            'T' -> scrollDown(p(0, 1), scrollTop, scrollBottom)
            'r' -> {
                val top = (p(0, 1) - 1).coerceIn(0, rows - 1)
                val bot = (p(1, rows) - 1).coerceIn(0, rows - 1)
                if (top < bot) {
                    scrollTop = top
                    scrollBottom = bot
                } else {
                    scrollTop = 0
                    scrollBottom = rows - 1
                }
                cursorRow = 0
                cursorCol = 0
                wrapPending = false
            }
            's' -> saveCursor()
            'u' -> restoreCursor()
            'm' -> applySgr(params)
        }
    }

    private fun setPrivateMode(mode: Int, enabled: Boolean) {
        when (mode) {
            1 -> applicationCursorKeys = enabled
            25 -> cursorVisible = enabled
            47, 1047 -> switchAlternateScreen(enabled, saveRestoreCursor = false)
            1049 -> switchAlternateScreen(enabled, saveRestoreCursor = true)
        }
    }

    private fun switchAlternateScreen(enableAlt: Boolean, saveRestoreCursor: Boolean) {
        if (enableAlt == usingAltScreen) return
        if (enableAlt) {
            if (saveRestoreCursor) {
                savedPrimaryCol = cursorCol
                savedPrimaryRow = cursorRow
                savedPrimaryStyle = currentStyle
            }
            usingAltScreen = true
            for (r in 0 until rows) altGrid[r] = blankRow(cols)
            cursorCol = 0
            cursorRow = 0
        } else {
            usingAltScreen = false
            if (saveRestoreCursor) {
                cursorCol = savedPrimaryCol.coerceIn(0, cols - 1)
                cursorRow = savedPrimaryRow.coerceIn(0, rows - 1)
                currentStyle = savedPrimaryStyle
            }
        }
        scrollTop = 0
        scrollBottom = rows - 1
        wrapPending = false
    }

    private fun applySgr(rawParams: List<Int?>) {
        if (rawParams.isEmpty()) {
            currentStyle = TerminalCellStyle.DEFAULT
            return
        }
        var fg = currentStyle.fg
        var bg = currentStyle.bg
        var flags = currentStyle.flags
        var i = 0
        while (i < rawParams.size) {
            val code = rawParams[i] ?: 0
            when (code) {
                0 -> { fg = TerminalColor.Default; bg = TerminalColor.Default; flags = 0 }
                1 -> flags = flags or TerminalCellStyle.FLAG_BOLD
                2 -> flags = flags or TerminalCellStyle.FLAG_DIM
                3 -> flags = flags or TerminalCellStyle.FLAG_ITALIC
                4 -> flags = flags or TerminalCellStyle.FLAG_UNDERLINE
                7 -> flags = flags or TerminalCellStyle.FLAG_INVERSE
                9 -> flags = flags or TerminalCellStyle.FLAG_STRIKETHROUGH
                21, 22 -> flags = flags and (TerminalCellStyle.FLAG_BOLD or TerminalCellStyle.FLAG_DIM).inv()
                23 -> flags = flags and TerminalCellStyle.FLAG_ITALIC.inv()
                24 -> flags = flags and TerminalCellStyle.FLAG_UNDERLINE.inv()
                27 -> flags = flags and TerminalCellStyle.FLAG_INVERSE.inv()
                29 -> flags = flags and TerminalCellStyle.FLAG_STRIKETHROUGH.inv()
                in 30..37 -> fg = TerminalColor.Indexed(code - 30)
                38 -> {
                    val parsed = parseExtendedColor(rawParams, i + 1)
                    if (parsed != null) { fg = parsed.first; i = parsed.second }
                }
                39 -> fg = TerminalColor.Default
                in 40..47 -> bg = TerminalColor.Indexed(code - 40)
                48 -> {
                    val parsed = parseExtendedColor(rawParams, i + 1)
                    if (parsed != null) { bg = parsed.first; i = parsed.second }
                }
                49 -> bg = TerminalColor.Default
                in 90..97 -> fg = TerminalColor.Indexed(code - 90 + 8)
                in 100..107 -> bg = TerminalColor.Indexed(code - 100 + 8)
            }
            i++
        }
        currentStyle = TerminalCellStyle(fg = fg, bg = bg, flags = flags)
    }

    private fun parseExtendedColor(params: List<Int?>, idx: Int): Pair<TerminalColor, Int>? {
        return when (params.getOrNull(idx)) {
            5 -> {
                val colorIdx = (params.getOrNull(idx + 1) ?: return null).coerceIn(0, 255)
                TerminalColor.Indexed(colorIdx) to (idx + 1)
            }
            2 -> {
                val r = (params.getOrNull(idx + 1) ?: return null).coerceIn(0, 255)
                val g = (params.getOrNull(idx + 2) ?: return null).coerceIn(0, 255)
                val b = (params.getOrNull(idx + 3) ?: return null).coerceIn(0, 255)
                TerminalColor.TrueColor(r, g, b) to (idx + 3)
            }
            else -> null
        }
    }

    private fun putChar(ch: Char) {
        if (wrapPending) {
            cursorCol = 0
            lineFeed()
            wrapPending = false
        }
        val grid = activeGrid()
        grid[cursorRow][cursorCol] = TerminalCell(ch, currentStyle)
        if (cursorCol >= cols - 1) {
            wrapPending = true
        } else {
            cursorCol++
        }
    }

    private fun lineFeed() {
        if (cursorRow == scrollBottom) {
            scrollUp(1, scrollTop, scrollBottom, recordScrollback = !usingAltScreen && scrollTop == 0)
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    private fun reverseIndex() {
        if (cursorRow == scrollTop) {
            scrollDown(1, scrollTop, scrollBottom)
        } else if (cursorRow > 0) {
            cursorRow--
        }
        wrapPending = false
    }

    private fun scrollUp(count: Int, top: Int, bottom: Int, recordScrollback: Boolean) {
        val grid = activeGrid()
        val n = count.coerceIn(1, (bottom - top + 1).coerceAtLeast(1))
        repeat(n) {
            if (recordScrollback && maxScrollback > 0) {
                scrollback.addLast(grid[top])
                while (scrollback.size > maxScrollback) scrollback.removeFirst()
            }
            for (r in top until bottom) grid[r] = grid[r + 1]
            grid[bottom] = blankRow(cols)
        }
    }

    private fun scrollDown(count: Int, top: Int, bottom: Int) {
        val grid = activeGrid()
        val n = count.coerceIn(1, (bottom - top + 1).coerceAtLeast(1))
        repeat(n) {
            for (r in bottom downTo top + 1) grid[r] = grid[r - 1]
            grid[top] = blankRow(cols)
        }
    }

    private fun eraseDisplay(mode: Int) {
        val grid = activeGrid()
        when (mode) {
            0 -> {
                for (c in cursorCol until cols) grid[cursorRow][c] = blankCell()
                for (r in (cursorRow + 1) until rows) grid[r] = blankRow(cols)
            }
            1 -> {
                for (r in 0 until cursorRow) grid[r] = blankRow(cols)
                for (c in 0..cursorCol) grid[cursorRow][c] = blankCell()
            }
            2, 3 -> {
                for (r in 0 until rows) grid[r] = blankRow(cols)
                if (mode == 3 && !usingAltScreen) scrollback.clear()
            }
        }
    }

    private fun eraseLine(mode: Int) {
        val row = activeGrid()[cursorRow]
        when (mode) {
            0 -> for (c in cursorCol until cols) row[c] = blankCell()
            1 -> for (c in 0..cursorCol) row[c] = blankCell()
            2 -> for (c in 0 until cols) row[c] = blankCell()
        }
    }

    private fun eraseChars(count: Int) {
        val row = activeGrid()[cursorRow]
        val end = (cursorCol + count).coerceAtMost(cols)
        for (c in cursorCol until end) row[c] = blankCell()
    }

    private fun insertLines(count: Int) {
        if (cursorRow in scrollTop..scrollBottom) scrollDown(count, cursorRow, scrollBottom)
    }

    private fun deleteLines(count: Int) {
        if (cursorRow in scrollTop..scrollBottom) scrollUp(count, cursorRow, scrollBottom, recordScrollback = false)
    }

    private fun insertChars(count: Int) {
        val row = activeGrid()[cursorRow]
        val n = count.coerceIn(1, cols - cursorCol)
        for (c in (cols - 1) downTo (cursorCol + n)) row[c] = row[c - n]
        for (c in cursorCol until (cursorCol + n).coerceAtMost(cols)) row[c] = blankCell()
    }

    private fun deleteChars(count: Int) {
        val row = activeGrid()[cursorRow]
        val n = count.coerceIn(1, cols - cursorCol)
        for (c in cursorCol until (cols - n)) row[c] = row[c + n]
        for (c in (cols - n) until cols) row[c] = blankCell()
    }

    private fun saveCursor() { savedCol = cursorCol; savedRow = cursorRow; savedStyle = currentStyle }

    private fun restoreCursor() {
        cursorCol = savedCol.coerceIn(0, cols - 1)
        cursorRow = savedRow.coerceIn(0, rows - 1)
        currentStyle = savedStyle
        wrapPending = false
    }

    private fun blankCell(): TerminalCell = TerminalCell(' ', TerminalCellStyle(currentStyle.fg, currentStyle.bg, 0))
    private fun blankRow(width: Int): Array<TerminalCell> = Array(width) { TerminalCell(' ', TerminalCellStyle.DEFAULT) }
    private fun blankGrid(width: Int, height: Int): Array<Array<TerminalCell>> = Array(height) { blankRow(width) }

    private fun resizeGrid(
        old: Array<Array<TerminalCell>>,
        oldCols: Int,
        oldRows: Int,
        newCols: Int,
        newRows: Int
    ): Array<Array<TerminalCell>> {
        val next = blankGrid(newCols, newRows)
        val copyRows = minOf(oldRows, newRows)
        val copyCols = minOf(oldCols, newCols)
        for (r in 0 until copyRows) {
            System.arraycopy(old[r], 0, next[r], 0, copyCols)
        }
        return next
    }

    private fun rowToTrimmedString(row: Array<TerminalCell>): String {
        var end = row.size
        while (end > 0 && row[end - 1].char == ' ') end--
        val chars = CharArray(end) { row[it].char }
        return String(chars)
    }

    companion object {
        const val DEFAULT_MAX_SCROLLBACK: Int = 2_000

        fun encodeExtraKey(
            key: TerminalExtraKey,
            applicationCursorKeys: Boolean = false
        ): ByteArray = when (key) {
            TerminalExtraKey.ESC -> byteArrayOf(0x1B)
            TerminalExtraKey.TAB -> byteArrayOf('\t'.code.toByte())
            TerminalExtraKey.SLASH -> byteArrayOf('/'.code.toByte())
            TerminalExtraKey.DASH -> byteArrayOf('-'.code.toByte())
            TerminalExtraKey.PIPE -> byteArrayOf('|'.code.toByte())
            TerminalExtraKey.TILDE -> byteArrayOf('~'.code.toByte())
            TerminalExtraKey.UP -> (if (applicationCursorKeys) "\u001BOA" else "\u001B[A").toByteArray(StandardCharsets.US_ASCII)
            TerminalExtraKey.DOWN -> (if (applicationCursorKeys) "\u001BOB" else "\u001B[B").toByteArray(StandardCharsets.US_ASCII)
            TerminalExtraKey.RIGHT -> (if (applicationCursorKeys) "\u001BOC" else "\u001B[C").toByteArray(StandardCharsets.US_ASCII)
            TerminalExtraKey.LEFT -> (if (applicationCursorKeys) "\u001BOD" else "\u001B[D").toByteArray(StandardCharsets.US_ASCII)
            TerminalExtraKey.HOME -> "\u001B[H".toByteArray(StandardCharsets.US_ASCII)
            TerminalExtraKey.END -> "\u001B[F".toByteArray(StandardCharsets.US_ASCII)
            TerminalExtraKey.PAGE_UP -> "\u001B[5~".toByteArray(StandardCharsets.US_ASCII)
            TerminalExtraKey.PAGE_DOWN -> "\u001B[6~".toByteArray(StandardCharsets.US_ASCII)
        }

        fun encodeModifiedChar(ch: Char, ctrlActive: Boolean, altActive: Boolean): ByteArray {
            val baseBytes = if (ctrlActive) {
                when {
                    ch in 'a'..'z' -> byteArrayOf((ch.code - 'a'.code + 1).toByte())
                    ch in 'A'..'Z' -> byteArrayOf((ch.code - 'A'.code + 1).toByte())
                    ch == ' ' || ch == '@' -> byteArrayOf(0x00)
                    ch == '[' -> byteArrayOf(0x1B)
                    ch == '\\' -> byteArrayOf(0x1C)
                    ch == ']' -> byteArrayOf(0x1D)
                    else -> ch.toString().toByteArray(StandardCharsets.UTF_8)
                }
            } else {
                ch.toString().toByteArray(StandardCharsets.UTF_8)
            }
            return if (altActive) byteArrayOf(0x1B) + baseBytes else baseBytes
        }
    }
}
