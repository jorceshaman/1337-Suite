package com.danielsapps.suite1337.core.remote.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Vt100TerminalEmulatorTest {

    private fun lineText(snap: TerminalScreenSnapshot, row: Int): String =
        snap.lines[row].joinToString("") { it.char.toString() }.trimEnd()

    @Test
    fun parses16Color256ColorTrueColorAndSgrFlags() {
        val term = Vt100TerminalEmulator(initialCols = 40, initialRows = 8)
        term.feedText("\u001B[1;3;4;31mRed\u001B[0m ")
        term.feedText("\u001B[38;5;196;48;5;21mX\u001B[0m ")
        term.feedText("\u001B[38;2;12;34;56;48;2;78;90;123mT\u001B[0m")

        val snap = term.snapshot()
        assertEquals("Red X T", lineText(snap, 0))

        val rCell = snap.lines[0][0]
        assertTrue(rCell.style.isBold)
        assertTrue(rCell.style.isItalic)
        assertTrue(rCell.style.isUnderline)
        assertEquals(TerminalColor.Indexed(1), rCell.style.fg)

        val xCell = snap.lines[0][4]
        assertEquals(TerminalColor.Indexed(196), xCell.style.fg)
        assertEquals(TerminalColor.Indexed(21), xCell.style.bg)

        val tCell = snap.lines[0][6]
        assertEquals(TerminalColor.TrueColor(12, 34, 56), tCell.style.fg)
        assertEquals(TerminalColor.TrueColor(78, 90, 123), tCell.style.bg)
    }

    @Test
    fun cursorMovementAndEraseSequencesWork() {
        val term = Vt100TerminalEmulator(initialCols = 20, initialRows = 6)
        term.feedText("HELLO WORLD")
        term.feedText("\u001B[1;7H") // row 1, col 7 (1-based) -> idx 6
        term.feedText("\u001B[0K") // erase to EOL
        term.feedText("1337")
        val snap = term.snapshot()
        assertEquals("HELLO 1337", lineText(snap, 0))
    }

    @Test
    fun alternateScreenBufferPreservesPrimaryScreenAndCursor() {
        val term = Vt100TerminalEmulator(initialCols = 30, initialRows = 6)
        term.feedText("PRIMARY LINE\r\n")
        val primaryColBefore = term.cursorCol
        val primaryRowBefore = term.cursorRow

        term.feedText("\u001B[?1049h\u001B[2J\u001B[1;1HALT SCREEN")
        val altSnap = term.snapshot()
        assertTrue(altSnap.isAlternateScreen)
        assertEquals("ALT SCREEN", lineText(altSnap, 0))

        term.feedText("\u001B[?1049l")
        val backSnap = term.snapshot()
        assertFalse(backSnap.isAlternateScreen)
        assertEquals("PRIMARY LINE", lineText(backSnap, 0))
        assertEquals(primaryColBefore, backSnap.cursorCol)
        assertEquals(primaryRowBefore, backSnap.cursorRow)
    }

    @Test
    fun scrollbackRingBufferRetainsOlderLinesUpToLimit() {
        val term = Vt100TerminalEmulator(initialCols = 20, initialRows = 4, maxScrollback = 5)
        for (i in 1..12) {
            term.feedText("Line $i\r\n")
        }
        val bottom = term.snapshot(scrollbackOffset = 0)
        assertEquals(5, bottom.scrollbackSize)
        val top = term.snapshot(scrollbackOffset = 5)
        assertTrue(lineText(top, 0).startsWith("Line "))
    }

    @Test
    fun encodeExtraKeyReturnsExpectedEscapeSequences() {
        assertEquals("\u001B", Vt100TerminalEmulator.encodeExtraKey(TerminalExtraKey.ESC).toString(Charsets.US_ASCII))
        assertEquals("\t", Vt100TerminalEmulator.encodeExtraKey(TerminalExtraKey.TAB).toString(Charsets.US_ASCII))
        assertEquals("\u001B[A", Vt100TerminalEmulator.encodeExtraKey(TerminalExtraKey.UP).toString(Charsets.US_ASCII))
        assertEquals("\u001B[B", Vt100TerminalEmulator.encodeExtraKey(TerminalExtraKey.DOWN).toString(Charsets.US_ASCII))
    }
}
